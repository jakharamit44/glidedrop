import assert from "node:assert/strict";
import test from "node:test";
import {
  AdmissionPolicy,
  MAX_ACTIVE_SOCKETS,
  MAX_MESSAGES_PER_MINUTE,
  MAX_RECEIVERS_PER_ROOM,
  MAX_SOCKETS_PER_SOURCE,
  LEASE_TTL_MS,
  consumeRateWindow,
  emptyAdmissionState,
  hashSourceAddress,
  isLeaseExpired,
  isUsableLeaseExpiry,
  nextLeaseExpiry,
  type AdmissionState,
  type RateWindowState,
} from "../src/admission-policy.ts";

const now = 1_000_000;
const policy = new AdmissionPolicy(() => now);

function state(): AdmissionState {
  return emptyAdmissionState();
}

test("hashes source addresses before they become persistence keys", async () => {
  const hashed = await hashSourceAddress("203.0.113.9");
  assert.equal(hashed, "d861b7e91033ebc1c1e8e7af3929010158b3241b54ca87ef73e79c32f26400ec");
  assert.notEqual(hashed, "203.0.113.9");
});

test("enforces global, per-source, and per-room receiver caps", async () => {
  const current = state();
  for (let i = 0; i < MAX_SOCKETS_PER_SOURCE; i += 1) {
    assert.ok(await policy.reserve(current, { leaseId: `source-${i.toString().padStart(16, "0")}`, roomId: i.toString(16).padStart(16, "0"), role: "sender", sourceAddress: "198.51.100.1" }));
  }
  await assert.rejects(
    policy.reserve(current, { leaseId: "source-over-00000000", roomId: "ffffffffffffffff", role: "sender", sourceAddress: "198.51.100.1" }),
    /source capacity/
  );

  const roomState = state();
  for (let i = 0; i < MAX_RECEIVERS_PER_ROOM; i += 1) {
    assert.ok(await policy.reserve(roomState, { leaseId: `receiver-${i.toString().padStart(16, "0")}`, roomId: "aaaaaaaaaaaaaaaa", role: "receiver", sourceAddress: `192.0.2.${i}` }));
  }
  await assert.rejects(
    policy.reserve(roomState, { leaseId: "receiver-over-000000", roomId: "aaaaaaaaaaaaaaaa", role: "receiver", sourceAddress: "192.0.2.99" }),
    /room receiver capacity/
  );

  const globalState = state();
  for (let i = 0; i < MAX_ACTIVE_SOCKETS; i += 1) {
    globalState.leases[`lease-${i.toString().padStart(16, "0")}`] = { leaseId: `lease-${i.toString().padStart(16, "0")}`, roomId: i.toString(16).padStart(16, "0"), role: "sender", sourceHash: `hash-${i}`, expiresAt: now + LEASE_TTL_MS };
  }
  globalState.activeSockets = MAX_ACTIVE_SOCKETS;
  await assert.rejects(
    policy.reserve(globalState, { leaseId: "global-over-0000000", roomId: "aaaaaaaaaaaaaaaa", role: "sender", sourceAddress: "203.0.113.10" }),
    /global capacity/
  );
});

test("reserve is safe for concurrent calls and release is idempotent", async () => {
  const current = state();
  const results = await Promise.all(
    Array.from({ length: MAX_SOCKETS_PER_SOURCE + 1 }, (_, i) =>
      policy.tryReserve(current, { leaseId: `lease-${i.toString().padStart(16, "0")}`, roomId: i.toString(16).padStart(16, "0"), role: "sender", sourceAddress: "198.51.100.5" })
    )
  );
  assert.equal(results.filter(Boolean).length, MAX_SOCKETS_PER_SOURCE);
  assert.equal(current.activeSockets, MAX_SOCKETS_PER_SOURCE);
  assert.equal(policy.release(current, "lease-0000000000000000"), true);
  assert.equal(policy.release(current, "lease-0000000000000000"), false);
  assert.equal(current.activeSockets, MAX_SOCKETS_PER_SOURCE - 1);
});

test("expires idle leases after exactly 30 minutes and frees all counters", async () => {
  const current = state();
  await policy.reserve(current, { leaseId: "expiring-000000000000", roomId: "aaaaaaaaaaaaaaaa", role: "receiver", sourceAddress: "203.0.113.20" });
  assert.equal(policy.expire(current, now + LEASE_TTL_MS - 1), 0);
  assert.equal(policy.expire(current, now + LEASE_TTL_MS), 1);
  assert.equal(current.activeSockets, 0);
  assert.equal(Object.keys(current.leases).length, 0);
});

test("renews active leases and releases them at the renewed idle boundary", async () => {
  let currentTime = now;
  const timedPolicy = new AdmissionPolicy(() => currentTime);
  const current = state();
  const leaseId = "active-000000000000";
  const lease = await timedPolicy.reserve(current, {
    leaseId,
    roomId: "aaaaaaaaaaaaaaaa",
    role: "sender",
    sourceAddress: "203.0.113.21",
  });
  const originalExpiry = lease.expiresAt;
  currentTime += LEASE_TTL_MS - 60_000;

  const renewed = timedPolicy.renew(current, leaseId);

  assert.ok(renewed);
  assert.equal(renewed.expiresAt, currentTime + LEASE_TTL_MS);
  assert.equal(current.activeSockets, 1);
  assert.equal(timedPolicy.expire(current, originalExpiry), 0);
  currentTime = renewed.expiresAt;
  assert.equal(timedPolicy.renew(current, leaseId), false);
  assert.equal(current.activeSockets, 0);
});

test("rejects malformed admissions before mutating state", async () => {
  const current = state();
  await assert.rejects(
    policy.reserve(current, { leaseId: "", roomId: "aaaaaaaaaaaaaaaa", role: "sender", sourceAddress: "203.0.113.1" }),
    /malformed/
  );
  await assert.rejects(
    policy.reserve(current, { leaseId: "lease-000000000000", roomId: "aaaaaaaaaaaaaaaa", role: "sender", sourceAddress: "" }),
    /malformed/
  );
  assert.deepEqual(current, emptyAdmissionState());
});

test("allows 6,000 messages in a rolling minute but rejects the 6,001st", () => {
  let timestamps: number[] = [];
  for (let i = 0; i < MAX_MESSAGES_PER_MINUTE; i += 1) {
    timestamps = policy.consumeMessage(timestamps, now);
  }
  assert.equal(timestamps.length, MAX_MESSAGES_PER_MINUTE);
  assert.throws(() => policy.consumeMessage(timestamps, now), /message rate/);
  timestamps = policy.consumeMessage(timestamps, now + 60_000);
  assert.equal(timestamps.length, 1);
});


test("schedules the earliest outstanding lease expiry", () => {
  const current = state();
  current.leases = {
    late: { leaseId: "late-000000000000", roomId: "aaaaaaaaaaaaaaaa", role: "sender", sourceHash: "late", expiresAt: now + 20_000 },
    early: { leaseId: "early-000000000000", roomId: "bbbbbbbbbbbbbbbb", role: "receiver", sourceHash: "early", expiresAt: now + 5_000 },
  };
  assert.equal(nextLeaseExpiry(current), now + 5_000);
});

test("treats the lease boundary as expired for frame handling", () => {
  assert.equal(isLeaseExpired(now + LEASE_TTL_MS, now + LEASE_TTL_MS), true);
  assert.equal(isLeaseExpired(now + LEASE_TTL_MS, now + LEASE_TTL_MS - 1), false);
});

test("accepts only a finite future canonical lease expiry", () => {
  assert.equal(isUsableLeaseExpiry(now + 1, now), true);
  assert.equal(isUsableLeaseExpiry(now, now), false);
  assert.equal(isUsableLeaseExpiry(now - 1, now), false);
  assert.equal(isUsableLeaseExpiry(Number.NaN, now), false);
  assert.equal(isUsableLeaseExpiry(Infinity, now), false);
  assert.equal(isUsableLeaseExpiry("later", now), false);
});

test("sliding two-window rate limiter enforces 6,000 msgs/min in O(1) state", () => {
  let windowState: RateWindowState | undefined;
  for (let i = 0; i < MAX_MESSAGES_PER_MINUTE; i += 1) {
    const next = consumeRateWindow(windowState, now);
    assert.ok(next);
    windowState = next;
  }
  assert.equal(consumeRateWindow(windowState, now), null);
  // Halfway through the next minute, previous weight is 0.5 (3,000 carried over)
  const halfNext = consumeRateWindow(windowState, now + 90_000);
  assert.ok(halfNext);
  // After two full windows, counter resets completely
  const reset = consumeRateWindow(halfNext, now + 240_000);
  assert.ok(reset);
  assert.equal(reset.prevCount, 0);
  assert.equal(reset.curCount, 1);
});
