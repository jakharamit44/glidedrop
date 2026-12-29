import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";

const indexSource = readFileSync(new URL("../src/index.ts", import.meta.url), "utf8");
const wranglerToml = readFileSync(new URL("../wrangler.toml", import.meta.url), "utf8");

test("RelayRoom.alarm wraps expiry, active attachment check, and storage.deleteAll in blockConcurrencyWhile", () => {
  const roomClass = indexSource.slice(indexSource.indexOf("export class RelayRoom"));
  const alarmBlock = roomClass.match(/async alarm\(\): Promise<void> \{([\s\S]*?)\n  \}/)?.[1] ?? "";
  assert.match(alarmBlock, /this\.ctx\.blockConcurrencyWhile\(async \(\) =>/);
  assert.match(alarmBlock, /this\.getActiveSockets\(\)\.length === 0/);
  assert.match(alarmBlock, /await this\.ctx\.storage\.deleteAll\(\)/);
  assert.match(alarmBlock, /this\.senderTokenHash = null/);
  assert.match(indexSource, /if \(scheduleCleanup && this\.getActiveSockets\(\)\.length === 0\)/);
  assert.match(indexSource, /EMPTY_ROOM_CLEANUP_ALARM_MS = 10 \* 1000/);
});

test("ping cannot renew admission lease or update lastActivityAt, and unauth receiver timeout is enforced", () => {
  assert.match(indexSource, /if \(parsed\.type === "ping"\)[\s\S]*?return "ping";/);
  assert.match(indexSource, /case "ping":[\s\S]*?return "ping";/);
  assert.match(indexSource, /if \(result === "activity"\) \{\s*const updated = await this\.applyTransferActivity/);
  assert.match(indexSource, /UNAUTH_RECEIVER_IDLE_TIMEOUT_MS/);
  assert.match(indexSource, /IDLE_TIMEOUT_MS/);
  assert.match(indexSource, /MAX_LEASE_LIFETIME_MS/);
  assert.match(indexSource, /"Unauthenticated receiver timeout"/);
});

test("Worker validates WS key, Origin, method, query allowlist, and rate limiter before calling RELAY_ADMISSION", () => {
  const fetchBlock = indexSource.match(/export default \{([\s\S]*?)\n\};/)?.[1] ?? "";
  const admissionIdx = fetchBlock.indexOf("env.RELAY_ADMISSION.get");
  assert.ok(admissionIdx > 0);
  for (const check of [
    "MAX_URL_LENGTH",
    "hasValidWsQueryParams(url)",
    "hasValidWsUpgradeHeaders(request)",
    "isAllowedOrigin(origin, url)",
    "TOKEN_RE.test(token)",
    "env.RELAY_RATE_LIMITER",
  ]) {
    const idx = fetchBlock.indexOf(check);
    assert.ok(idx > 0 && idx < admissionIdx, `${check} must execute before RELAY_ADMISSION`);
  }
  assert.match(indexSource, /WS_KEY_RE = \/\^\[A-Za-z0-9\+\/\]\{22\}==\$\//);
  assert.match(indexSource, /exceedsUtf8ByteLimit\(rawBody, MAX_ADMISSION_BODY_BYTES\)/);
  assert.doesNotMatch(indexSource, /console\.(log|info|warn|error)/);
});

test("wrangler.toml sets hardened compatibility_date, cpu_ms limit guidance, observability, and documents secrets", () => {
  assert.match(wranglerToml, /compatibility_date = "2026-\d{2}-\d{2}"/);
  assert.match(wranglerToml, /\[limits\][\s#]*cpu_ms = 10/);
  assert.match(wranglerToml, /\[observability\]\s*enabled = false/);
  assert.match(wranglerToml, /SOURCE_HASH_KEY/);
  assert.match(wranglerToml, /workers_dev = false/);
  assert.match(wranglerToml, /RELAY_RATE_LIMITER/);
});
