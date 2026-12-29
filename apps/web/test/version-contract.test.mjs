import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath, pathToFileURL } from 'node:url';

const sourceModule = fileURLToPath(new URL('../src/data/release.ts', import.meta.url));

async function loadWithVersion(version) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'glidedrop-version-'));
  const webRoot = path.join(root, 'apps', 'web');
  const modulePath = path.join(webRoot, 'src', 'data', 'release.ts');
  fs.mkdirSync(path.dirname(modulePath), { recursive: true });
  fs.copyFileSync(sourceModule, modulePath);
  if (version !== null) fs.writeFileSync(path.join(root, 'VERSION'), version, 'utf8');

  const previousCwd = process.cwd();
  process.chdir(webRoot);
  try {
    return await import(`${pathToFileURL(modulePath).href}?case=${Math.random()}`);
  } finally {
    process.chdir(previousCwd);
    fs.rmSync(root, { recursive: true, force: true });
  }
}

test('web release metadata rejects a missing VERSION', async () => {
  await assert.rejects(loadWithVersion(null), /VERSION file not found/);
});

test('web release metadata rejects a blank VERSION', async () => {
  await assert.rejects(loadWithVersion(''), /VERSION must match/);
});

test('web release metadata rejects malformed VERSION values', async () => {
  for (const version of ['1.2', 'v1.2.3', '1.2.3-rc.1', '210000.0.0', '1.100.0', '1.0.100']) {
    await assert.rejects(loadWithVersion(version), /VERSION/);
  }
});

test('web download metadata uses the validated repository VERSION', async () => {
  const release = await loadWithVersion('9.8.7\n');
  assert.equal(release.APP_VERSION, '9.8.7');
  assert.equal(release.DOWNLOADS.pkgName, 'GlideDrop-v9.8.7.pkg');
  assert.equal(release.DOWNLOADS.apkName, 'GlideDrop-v9.8.7.apk');
});
