import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import {
  KEY_B64URL_LENGTH,
  MAX_MANIFEST_BYTES,
  b64UrlToBytes,
  clampRemainingAttempts,
  isBlockedRelayHostname,
  isStrictBase64Url,
  isTrustedReleaseUrl,
  isValidChallengeNonce,
  isValidChunkFrameLength,
  isValidManifest,
  isValidManifestCiphertext,
  normalizeThemeMode,
  safeDownloadFilename,
  sanitizeSenderName,
} from '../src/scripts/receive-security.ts';

const repoRoot = path.resolve(import.meta.dirname, '../../..');
const rootVercel = JSON.parse(fs.readFileSync(path.join(repoRoot, 'vercel.json'), 'utf8'));
const webVercel = JSON.parse(fs.readFileSync(path.join(repoRoot, 'apps/web/vercel.json'), 'utf8'));
const layout = fs.readFileSync(new URL('../src/layouts/Layout.astro', import.meta.url), 'utf8');
const receivePage = fs.readFileSync(new URL('../src/pages/receive.astro', import.meta.url), 'utf8');
const receiveScript = fs.readFileSync(new URL('../src/scripts/receive.ts', import.meta.url), 'utf8');
const themeScript = fs.readFileSync(new URL('../src/scripts/theme.ts', import.meta.url), 'utf8');
const downloadsScript = fs.readFileSync(new URL('../src/scripts/downloads.ts', import.meta.url), 'utf8');

function headerMap(config, source) {
  const entry = config.headers.find((h) => h.source === source);
  assert.ok(entry, `Missing header block for ${source}`);
  return Object.fromEntries(entry.headers.map((h) => [h.key, h.value]));
}

test('vercel.json and apps/web/vercel.json emit complete HTTP security headers without unsafe-inline script-src', () => {
  for (const [label, cfg] of [
    ['root vercel.json', rootVercel],
    ['apps/web/vercel.json', webVercel],
  ]) {
    const global = headerMap(cfg, '/(.*)');
    assert.equal(global['Strict-Transport-Security'], 'max-age=63072000; includeSubDomains; preload', label);
    assert.equal(global['Referrer-Policy'], 'strict-origin-when-cross-origin', label);
    assert.match(global['Permissions-Policy'], /camera=\(\)/, label);
    assert.equal(global['X-Content-Type-Options'], 'nosniff', label);
    assert.equal(global['X-Frame-Options'], 'DENY', label);
    assert.equal(global['X-Permitted-Cross-Domain-Policies'], 'none', label);
    assert.equal(global['Cross-Origin-Opener-Policy'], 'same-origin', label);
    assert.equal(global['Cross-Origin-Resource-Policy'], 'same-origin', label);
    const globalCsp = global['Content-Security-Policy'];
    const globalScriptSrc = globalCsp.match(/script-src ([^;]+)/)?.[1] ?? '';
    assert.doesNotMatch(globalScriptSrc, /unsafe-inline/, label);
    assert.match(globalScriptSrc, /'sha256-[A-Za-z0-9+/=]{44}'/, label);
    assert.match(globalCsp, /frame-ancestors 'none'/, label);
    assert.match(globalCsp, /upgrade-insecure-requests/, label);

    for (const asset of ['/og-image.png', '/icon-512.png', '/favicon.svg']) {
      assert.equal(headerMap(cfg, asset)['Cross-Origin-Resource-Policy'], 'cross-origin', `${label} ${asset}`);
    }

    const receive = headerMap(cfg, '/receive(.*)');
    assert.equal(receive['Referrer-Policy'], 'no-referrer', label);
    assert.equal(receive['Cache-Control'], 'no-store', label);
    assert.equal(receive['X-Robots-Tag'], 'noindex, nofollow', label);
    assert.equal(receive['X-DNS-Prefetch-Control'], 'off', label);
    const receiveCsp = receive['Content-Security-Policy'];
    const rxScriptSrc = receiveCsp.match(/script-src ([^;]+)/)?.[1] ?? '';
    const rxStyleSrc = receiveCsp.match(/style-src ([^;]+)/)?.[1] ?? '';
    assert.doesNotMatch(rxScriptSrc, /unsafe-inline/, label);
    assert.doesNotMatch(rxStyleSrc, /unsafe-inline/, label);
    assert.match(rxStyleSrc, /^'self'$/, label);
    assert.equal(rxScriptSrc, globalScriptSrc, `${label} script-src hash mismatch`);

    const globalIdx = cfg.headers.findIndex((h) => h.source === '/(.*)');
    const receiveIdx = cfg.headers.findIndex((h) => h.source === '/receive(.*)');
    assert.ok(globalIdx < receiveIdx, `${label}: /receive(.*) must come after /(.*) to override headers`);
  }
});

test('inline script SHA-256 hash matches built dist/*.html when present', () => {
  const distDir = path.join(repoRoot, 'apps/web/dist');
  if (!fs.existsSync(distDir)) return;
  const globalCsp = headerMap(rootVercel, '/(.*)')['Content-Security-Policy'];
  const expectedHash = globalCsp.match(/'(sha256-[A-Za-z0-9+/=]{44})'/)?.[1];
  assert.ok(expectedHash);

  for (const file of fs.readdirSync(distDir).filter((f) => f.endsWith('.html'))) {
    const html = fs.readFileSync(path.join(distDir, file), 'utf8');
    const scripts = [...html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/gi)];
    const executableInline = scripts.filter(
      (m) => !/type=["']application\/ld\+json["']/i.test(m[1]) && !/\bsrc=/.test(m[1]),
    );
    assert.equal(executableInline.length, 1, `${file} should have exactly 1 executable inline script`);
    const actualHash = `sha256-${crypto.createHash('sha256').update(executableInline[0][2], 'utf8').digest('base64')}`;
    assert.equal(actualHash, expectedHash, `${file} CSP hash drift`);
    assert.match(html, new RegExp(expectedHash.replace(/[+/=]/g, '\\$&')), `${file} meta CSP hash mismatch`);
  }
});

test('safeDownloadFilename strips BiDi controls, prefixes reserved/dot names, trims dots, caps 255 UTF-8 bytes', () => {
  assert.equal(safeDownloadFilename('invoice\u202Egpj.exe'), 'invoicegpj.exe');
  assert.equal(safeDownloadFilename('\u2066secret\u2069.pdf'), 'secret.pdf');
  assert.equal(safeDownloadFilename('CON'), '_CON');
  assert.equal(safeDownloadFilename('nul.txt'), '_nul.txt');
  assert.equal(safeDownloadFilename('COM1.log'), '_COM1.log');
  assert.equal(safeDownloadFilename('LPT9'), '_LPT9');
  assert.equal(safeDownloadFilename('.env'), '_.env');
  assert.equal(safeDownloadFilename('file.txt...  '), 'file.txt');
  assert.equal(safeDownloadFilename('..', 3), 'download-3.bin');
  assert.equal(safeDownloadFilename('../../../etc/passwd'), 'passwd');
  const emojiName = `${'😀'.repeat(100)}.bin`;
  const truncated = safeDownloadFilename(emojiName);
  assert.ok(new TextEncoder().encode(truncated).byteLength <= 255);
  assert.ok(!truncated.includes('\uFFFD'));
});

test('sanitizeSenderName removes BiDi/controls and caps to 128 chars', () => {
  assert.equal(sanitizeSenderName('Alice\u202E\x00Bob'), 'AliceBob');
  assert.equal(Array.from(sanitizeSenderName('x'.repeat(200))).length, 128);
  assert.equal(sanitizeSenderName('\u200E\u200F  '), 'GlideDrop Sender');
});

test('isBlockedRelayHostname blocks trailing dots, expanded IPv4/IPv6 private/reserved/NAT64/6to4 ranges', () => {
  const blocked = [
    '',
    'localhost',
    'localhost.',
    'router.local.',
    'svc.internal.',
    '127.0.0.1',
    '10.0.0.1',
    '172.16.5.4',
    '192.168.1.1',
    '169.254.169.254',
    '100.64.0.1',
    '198.18.0.1',
    '198.19.255.254',
    '224.0.0.1',
    '240.0.0.1',
    '[::1]',
    '[::]',
    '[fe80::1]',
    '[fe90::1]',
    '[febf::1234]',
    '[fc00::1]',
    '[fd12:3456::1]',
    '[::7f00:1]',
    '[::127.0.0.1]',
    '[::ffff:127.0.0.1]',
    '[64:ff9b::127.0.0.1]',
    '[64:ff9b:1::1]',
    '[64:ff9b:1:abcd::42]',
    '[2001:0000:4136:e378:8000:63bf:3fff:fdd2]',
    '[2001::1]',
    '[2002:7f00:0001::]',
    '[fec0::1]',
    '[fed0::1234]',
    '[feff::1]',
    '[ff02::1]',
  ];
  for (const host of blocked) {
    assert.equal(isBlockedRelayHostname(host), true, `Expected blocked: ${host}`);
  }
  for (const host of [
    'glidedrop-relay.ajak4405.workers.dev',
    'relay.example.com',
    '8.8.8.8',
    '[2606:4700:4700::1111]',
    '[64:ff9b:2::1]',
    '[2001:1::1]',
    '[2001:4860:4860::8888]',
  ]) {
    assert.equal(isBlockedRelayHostname(host), false, `Expected allowed: ${host}`);
  }
});

test('isValidManifest enforces senderName, filename, chunkCount, and total size caps', () => {
  assert.equal(
    isValidManifest({
      senderName: 'Alice',
      files: [{ index: 0, name: 'photo.jpg', size: 2048, chunkSize: 1024, chunkCount: 2 }],
    }),
    true,
  );
  assert.equal(
    isValidManifest({
      senderName: 'A'.repeat(513),
      files: [{ index: 0, name: 'photo.jpg', size: 1024, chunkSize: 1024, chunkCount: 1 }],
    }),
    false,
  );
  assert.equal(
    isValidManifest({
      senderName: 'Alice',
      files: [{ index: 0, name: 'a'.repeat(1025), size: 1024, chunkSize: 1024, chunkCount: 1 }],
    }),
    false,
  );
  assert.equal(
    isValidManifest({
      senderName: 'Alice',
      files: [{ index: 0, name: 'huge.bin', size: 2 * 1024 ** 4, chunkSize: 2_097_152, chunkCount: Math.ceil((2 * 1024 ** 4) / 2_097_152) }],
    }),
    false,
  );
});

test('base64url, nonce, manifest ciphertext, chunk frame bounds, and remaining clamps', () => {
  const key = 'A'.repeat(KEY_B64URL_LENGTH);
  assert.equal(isStrictBase64Url(key), true);
  assert.equal(b64UrlToBytes(key).length, 32);
  assert.equal(isStrictBase64Url('bad+chars/here='), false);
  assert.throws(() => b64UrlToBytes('bad+chars='));

  assert.equal(isValidChallengeNonce('nonce_0123456789-abcdef'), true);
  assert.equal(isValidChallengeNonce('short'), false);
  assert.equal(isValidChallengeNonce('bad nonce spaces!!!!'), false);

  assert.equal(isValidManifestCiphertext(12, 16), true);
  assert.equal(isValidManifestCiphertext(11, 16), false);
  assert.equal(isValidManifestCiphertext(12, 15), false);
  assert.equal(isValidManifestCiphertext(12, MAX_MANIFEST_BYTES + 1), false);

  assert.equal(isValidChunkFrameLength(36, 1024), true);
  assert.equal(isValidChunkFrameLength(35, 1024), false);
  assert.equal(isValidChunkFrameLength(1060, 1024), true);
  assert.equal(isValidChunkFrameLength(1061, 1024), false);

  assert.equal(clampRemainingAttempts(-3), 0);
  assert.equal(clampRemainingAttempts(99), 5);
  assert.equal(clampRemainingAttempts(3.9), 3);
  assert.equal(clampRemainingAttempts('bad'), 0);
});

test('isTrustedReleaseUrl rejects traversal, wrong origin, credentials, and query strings', () => {
  assert.equal(
    isTrustedReleaseUrl('https://github.com/jakharamit44/glidedrop/releases/download/v1.2.3/GlideDrop-v1.2.3.apk'),
    true,
  );
  assert.equal(
    isTrustedReleaseUrl('https://github.com/jakharamit44/glidedrop/releases/download/v1.2.3/../../evil/file.apk'),
    false,
  );
  assert.equal(
    isTrustedReleaseUrl('https://github.com/jakharamit44/glidedrop/releases/download/v1.2.3/%2e%2e/evil.apk'),
    false,
  );
  assert.equal(
    isTrustedReleaseUrl('https://evil.github.com/jakharamit44/glidedrop/releases/download/v1.2.3/a.apk'),
    false,
  );
  assert.equal(
    isTrustedReleaseUrl('https://user:pass@github.com/jakharamit44/glidedrop/releases/download/v1.2.3/a.apk'),
    false,
  );
  assert.equal(
    isTrustedReleaseUrl('https://github.com/jakharamit44/glidedrop/releases/download/v1.2.3/a.apk?x=1'),
    false,
  );
});

test('normalizeThemeMode allowlists light, dark, system only', () => {
  assert.equal(normalizeThemeMode('light'), 'light');
  assert.equal(normalizeThemeMode('dark'), 'dark');
  assert.equal(normalizeThemeMode('system'), 'system');
  assert.equal(normalizeThemeMode('xss" onclick="alert(1)'), 'system');
  assert.equal(normalizeThemeMode(null), 'system');
});

test('receive.ts and templates enforce fragment scrub, challenge/manifest latches, inFlightChunks, theme allowlist, and no dynamic style', () => {
  assert.match(receiveScript, /window\.history\.replaceState\(null, '', window\.location\.pathname\)/);
  assert.match(receiveScript, /if \(manifest \|\| authLocked\) return;/);
  assert.match(receiveScript, /if \(!encKey \|\| manifest\) return;/);
  assert.match(receiveScript, /inFlightChunks\.has\(chunkIdx\)/);
  assert.match(receiveScript, /a\.rel = 'noopener noreferrer';/);
  assert.match(receiveScript, /BLOB_MEMORY_WARN_BYTES/);
  assert.match(receivePage, /id="relay-cancel-btn"/);
  assert.match(receivePage, /inParams\.get\('theme'\)/);
  assert.doesNotMatch(receivePage, /receiveUrl \+ window\.location\.search \+ window\.location\.hash/);
  assert.match(layout, /storedMode === 'light' \|\| storedMode === 'dark' \|\| storedMode === 'system'/);
  assert.match(receivePage, /storedMode === 'light' \|\| storedMode === 'dark' \|\| storedMode === 'system'/);
  assert.doesNotMatch(themeScript, /createElement\('style'\)/);
  assert.match(themeScript, /gd-no-transition/);
  assert.match(downloadsScript, /RELEASE_TAG_RE = \/\^v\?\\d\+\\\.\\d\+\\\.\\d\+\$\//);
  assert.match(downloadsScript, /isValidCachedRelease/);
});

test('receive.ts registers DOM control listeners once outside connectSession and clears secrets on terminal states', () => {
  const connectIdx = receiveScript.indexOf('function connectSession(');
  assert.ok(connectIdx > 0);
  const beforeConnect = receiveScript.slice(0, connectIdx);
  const insideConnect = receiveScript.slice(connectIdx);

  for (const control of ['pinToggleBtn', 'pinSubmitBtn', 'pinInput', 'cancelDownloadBtn']) {
    assert.match(beforeConnect, new RegExp(`${control}\\.addEventListener\\(`), `${control} listener must be registered outside connectSession`);
    assert.doesNotMatch(insideConnect, new RegExp(`${control}\\.addEventListener\\(`), `${control} listener must not be re-registered inside connectSession`);
  }

  for (const blockPattern of [
    /msg\.type === 'auth_locked'[\s\S]*?shareParams\.keyB64 = '';[\s\S]*?activeRetryHandler = null;/,
    /renderManifest\(decoded\)/,
    /showError\('Could not verify encrypted manifest/,
  ]) {
    assert.match(insideConnect, blockPattern);
  }
  assert.equal((insideConnect.match(/shareParams\.keyB64 = '';/g) ?? []).length >= 3, true);
  assert.equal((insideConnect.match(/activeRetryHandler = null;/g) ?? []).length >= 3, true);

  const closeBlock = insideConnect.match(/ws\.addEventListener\('close', \(\) => \{([\s\S]*?)\n  \}\);/)?.[1] ?? '';
  const errorBlock = insideConnect.match(/ws\.addEventListener\('error', \(\) => \{([\s\S]*?)\n  \}\);/)?.[1] ?? '';
  assert.match(closeBlock, /pinInput\.value = '';/);
  assert.match(errorBlock, /pinInput\.value = '';/);

  assert.doesNotMatch(receivePage, /<script[^>]*define:vars=/);
  assert.equal((receivePage.match(/<script[^>]*is:inline/g) ?? []).length, 1);
});
