import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const page = readFileSync(new URL('../src/pages/receive.astro', import.meta.url), 'utf8');
const script = readFileSync(new URL('../src/scripts/receive.ts', import.meta.url), 'utf8');
const receiveStyles = readFileSync(new URL('../src/styles/receive.css', import.meta.url), 'utf8');
const headerStyles = readFileSync(new URL('../src/styles/header.css', import.meta.url), 'utf8');

test('PIN input has a visible label and persistent accessible name', () => {
  assert.match(page, /<label for="pin-input" class="pin-label">PIN<\/label>/);
  assert.match(page, /id="pin-input"[\s\S]*?aria-label="PIN"/);
});

test('PIN visibility control names the action in each state', () => {
  assert.match(page, /<button id="pin-toggle-btn"[^>]*>Show PIN<\/button>/);
  assert.match(script, /pinToggleBtn\.textContent = showing \? 'Show PIN' : 'Hide PIN'/);
  assert.doesNotMatch(page, /id="pin-toggle-btn"[^>]*aria-pressed=/);
  assert.doesNotMatch(script, /pinToggleBtn\.setAttribute\('aria-pressed'/);
});

test('download progress exposes a range and updates its current value', () => {
  assert.match(page, /id="download-progress"[^>]*role="progressbar"[^>]*aria-valuemin="0"[^>]*aria-valuemax="100"[^>]*aria-valuenow="0"/);
  assert.match(script, /progressTrack\.setAttribute\('aria-valuenow', String\(pct\)\)/);
  assert.doesNotMatch(page, /id="progress-label"[^>]*aria-live=/);
});

test('relay failures offer an in-memory retry while invalid links explain the next step', () => {
  assert.match(page, /id="retry-btn"[^>]*hidden[^>]*>Retry connection<\/button>/);
  assert.match(script, /retryBtn\.addEventListener\('click', \(\) => \{\s*if \(activeRetryHandler\) activeRetryHandler\(\);\s*\}\)/);
  assert.doesNotMatch(script, /window\.location\.reload\(\)/);
  assert.match(script, /showError\('Cannot reach the relay server\. Check your internet connection and retry\.', true\)/);
  assert.match(script, /showError\('Relay connection closed\. Retry the page to reconnect\.', true\)/);
  assert.match(script, /Missing or invalid share link parameters\. Ask the sender for a fresh link\./);
});

test('relay closure after PIN failure offers retry and disables stale PIN controls', () => {
  assert.match(script, /msg\.type === 'auth_failed'[\s\S]*?pinRequired = true;/);
  const unavailableHandler = script.match(/function markRelayUnavailable\(\) \{([\s\S]*?)\n  \}/)?.[1] ?? '';
  assert.match(unavailableHandler, /pinSubmitBtn\.disabled = true;/);
  assert.match(unavailableHandler, /pinInput\.disabled = true;/);
  assert.match(script, /if \(withPin && !authLocked && !relayClosed\)/);
  assert.match(script, /!authLocked && !terminalError && !relayErrorShown/);
  assert.match(script, /!authLocked && !terminalError/);
});

test('relay closure after manifest disables downloads and rejects in-flight work', () => {
  assert.match(script, /let relayClosed = false;/);
  assert.match(script, /function markRelayUnavailable\(\)[\s\S]*?relayClosed = true;[\s\S]*?downloadAllBtn\.disabled = true;[\s\S]*?setRowButtonsDisabled\(true\)/);
  assert.match(script, /if \(busyDownloading \|\| relayClosed \|\| ws\.readyState !== WebSocket\.OPEN\) return false;/);
  assert.match(script, /if \(relayClosed \|\| ws\.readyState !== WebSocket\.OPEN\) \{[\s\S]*?await writer\.abort\(\)\.catch\(\(\) => \{\}\)/);
  assert.match(script, /btn\.disabled = relayClosed;/);
  assert.match(script, /downloadAllBtn\.disabled = relayClosed;/);
});

test('receive page disables nonessential motion when reduced motion is requested', () => {
  assert.match(receiveStyles, /@media \(prefers-reduced-motion: reduce\)[\s\S]*?transition:\s*none\s*!important/);
  assert.match(receiveStyles, /@media \(prefers-reduced-motion: reduce\)[\s\S]*?html \{\s*scroll-behavior: auto !important;/);
});

test('header transitions honor reduced motion', () => {
  assert.match(headerStyles, /@media \(prefers-reduced-motion: reduce\)[\s\S]*?\.site-header[\s\S]*?transition:\s*none\s*!important/);
});

test('relay frame decryption uses zero-copy subarray views', () => {
  assert.match(script, /const iv = frame\.subarray\(8, 20\);/);
  assert.match(script, /const cipher = frame\.subarray\(20\);/);
  assert.doesNotMatch(script, /frame\.slice\(8, 20\)/);
  assert.doesNotMatch(script, /frame\.slice\(20\)/);
});

test('PIN failure marks the input invalid and associates the error alert', () => {
  assert.match(script, /pinInput\.setAttribute\('aria-invalid', 'true'\)/);
  assert.match(script, /pinInput\.setAttribute\('aria-describedby', 'error-banner'\)/);
});

test('download progress animates via GPU transform scaleX', () => {
  assert.match(receiveStyles, /transform:\s*scaleX\(var\(--pct,\s*0\)\)/);
  assert.match(script, /progressBar\.style\.setProperty\('--pct', String\(pct \/ 100\)\)/);
});
