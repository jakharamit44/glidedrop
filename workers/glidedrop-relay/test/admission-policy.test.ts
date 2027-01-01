import assert from "node:assert/strict";
import test from "node:test";
import {
  AdmissionPolicy,
  LEASE_TTL_MS,
  MAX_ACTIVE_SOCKETS,
  MAX_CONNECTS_PER_MINUTE,
  MAX_LEASE_LIFETIME_MS,
  MAX_MESSAGES_PER_MINUTE,
  MAX_RECEIVERS_PER_ROOM,
  MAX_SOCKETS_PER_SOURCE,
  bucketIpForChurnCap,
  bucketIpForSocketCap,
  canonicalizeIp,
  constantTimeEqualHex,
  consumeRateWindow,
  consumeWeightedRateWindow,
  emptyAdmissionState,
  hashSenderToken,
  hashSourceAddress,
  isLeaseExpired,
  isUsableLeaseExpiry,
  isValidLeaseId,
  nextConnectRateExpiry,
  nextLeaseExpiry,
  type AdmissionState,
  type RateWindowState,
} from "../src/admission-policy.ts";

const now = 1_000_000;
const TEST_SECRET = "unit-test-hmac-secret-key-0123456789";
const policy = new AdmissionPolicy(() => now, TEST_SECRET);

function state(): AdmissionState {
  return emptyAdmissionState();
}

test("hashes source addresses with salted HMAC-SHA256 instead of raw or unsalted SHA-256", async () => {
  const hashedA = await hashSourceAddress("203.0.113.9", TEST_SECRET);
  const hashedB = await hashSourceAddress("203.0.113.9", "different-secret-key-9876543210");
  assert.match(hashedA, /^[0-9a-f]{64}$/);
  assert.notEqual(hashedA, "203.0.113.9");
  // Must NOT equal unsalted SHA-256("203.0.113.9")
  assert.notEqual(hashedA, "d861b7e91033ebc1c1e8e7af3929010158b3241b54ca87ef73e79c32f26400ec");
  assert.notEqual(hashedA, hashedB);
  // Ephemeral fallback key must also not equal unsalted SHA-256
  const ephemeral = await hashSourceAddress("203.0.113.9");
  assert.match(ephemeral, /^[0-9a-f]{64}$/);
  assert.notEqual(ephemeral, "d861b7e91033ebc1c1e8e7af3929010158b3241b54ca87ef73e79c32f26400ec");
});

test("canonicalizes IPs and buckets IPv6 to /64 (socket) and /48 (churn)", async () => {
  assert.equal(canonicalizeIp(" [::FFFF:198.51.100.7]%en0 "), "198.51.100.7");
  assert.equal(canonicalizeIp("2001:DB8:1:2::1"), "2001:0db8:0001:0002:0000:0000:0000:0001");
  assert.equal(bucketIpForSocketCap("2001:db8:1:2:aaaa::1"), "2001:0db8:0001:0002::/64");
  assert.equal(bucketIpForSocketCap("2001:db8:1:2:bbbb::99"), "2001:0db8:0001:0002::/64");
  assert.equal(bucketIpForChurnCap("2001:db8:1:aaaa::1"), "2001:0db8:0001::/48");
  assert.equal(bucketIpForChurnCap("2001:db8:1:bbbb::1"), "2001:0db8:0001::/48");
  assert.equal(bucketIpForSocketCap("::ffff:203.0.113.9"), "203.0.113.9");

  const current = state();
  for (let i = 0; i < MAX_SOCKETS_PER_SOURCE; i += 1) {
    assert.ok(
      await policy.reserve(current, {
        leaseId: `v6-lease-${i.toString().padStart(16, "0")}`,
        roomId: i.toString(16).padStart(16, "0"),
        role: "sender",
        sourceAddress: `2001:db8:abcd:0001::${(i + 1).toString(16)}`,
      })
    );
  }
  await assert.rejects(
    policy.reserve(current, {
      leaseId: "v6-lease-over-0000000",
      roomId: "ffffffffffffffff",
      role: "sender",
      sourceAddress: "2001:db8:abcd:0001:dead:beef::99",
    }),
    /source capacity/
  );
});

test("enforces connect-churn rate limit per IPv6 /48 subnet", async () => {
  let currentTime = now;
  const strictPolicy = new AdmissionPolicy(() => currentTime, TEST_SECRET, 4);
  const current = state();
  for (let i = 0; i < 4; i += 1) {
    const lease = await strictPolicy.reserve(current, {
      leaseId: `churn-lease-${i.toString().padStart(12, "0")}`,
      roomId: i.toString(16).padStart(16, "0"),
      role: "sender",
      sourceAddress: `2001:db8:9999:${i.toString(16)}::1`,
    });
    strictPolicy.release(current, lease.leaseId);
  }
  await assert.rejects(
    strictPolicy.reserve(current, {
      leaseId: "churn-lease-over-00000",
      roomId: "aaaaaaaaaaaaaaaa",
      role: "sender",
      sourceAddress: "2001:db8:9999:ffff::1",
    }),
    /connect rate exceeded/
  );
  assert.ok(MAX_CONNECTS_PER_MINUTE >= 40);
  // Two full windows later (sliding window decayed completely), connects succeed again.
  currentTime += 120_000;
  assert.ok(
    await strictPolicy.reserve(current, {
      leaseId: "churn-lease-next-00000",
      roomId: "bbbbbbbbbbbbbbbb",
      role: "sender",
      sourceAddress: "2001:db8:9999:ffff::2",
    })
  );
});

test("hashes sender tokens and compares digests in constant time", async () => {
  const token = "0123456789abcdef0123456789abcdef";
  const digest = await hashSenderToken(token);
  assert.match(digest, /^[0-9a-f]{64}$/);
  assert.notEqual(digest, token);
  assert.equal(constantTimeEqualHex(digest, digest), true);
  assert.equal(constantTimeEqualHex(digest, digest.toUpperCase()), true);
  const otherDigest = await hashSenderToken("fedcba9876543210fedcba9876543210");
  assert.equal(constantTimeEqualHex(digest, otherDigest), false);
  assert.equal(constantTimeEqualHex(digest, digest.slice(0, -1)), false);
  assert.equal(constantTimeEqualHex(digest, ""), false);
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

test("renews active leases up to MAX_LEASE_LIFETIME_MS and caps expiry", async () => {
  let currentTime = now;
  const timedPolicy = new AdmissionPolicy(() => currentTime, TEST_SECRET);
  const current = state();
  const leaseId = "active-000000000000";
  const lease = await timedPolicy.reserve(current, {
    leaseId,
    roomId: "aaaaaaaaaaaaaaaa",
    role: "sender",
    sourceAddress: "203.0.113.21",
  });
  assert.equal(lease.createdAt, now);
  assert.equal(lease.maxExpiresAt, now + MAX_LEASE_LIFETIME_MS);

  // Renew near 30 min boundary
  currentTime += LEASE_TTL_MS - 60_000;
  const renewed = timedPolicy.renew(current, leaseId);
  assert.ok(renewed);
  assert.equal(renewed.expiresAt, currentTime + LEASE_TTL_MS);

  // Advance repeatedly within 2h cap
  while (currentTime + 25 * 60_000 < now + MAX_LEASE_LIFETIME_MS) {
    currentTime += 25 * 60_000;
    const step = timedPolicy.renew(current, leaseId);
    assert.ok(step);
    assert.ok(step.expiresAt <= now + MAX_LEASE_LIFETIME_MS);
  }

  // At exact 2h cap, renew must release and fail
  currentTime = now + MAX_LEASE_LIFETIME_MS;
  assert.equal(timedPolicy.renew(current, leaseId), false);
  assert.equal(current.activeSockets, 0);
});

test("rejects malformed admissions and invalid leaseId formats before mutating state", async () => {
  const current = state();
  assert.equal(isValidLeaseId("valid-lease-id-123456"), true);
  assert.equal(isValidLeaseId("bad lease id with spaces"), false);
  assert.equal(isValidLeaseId("../escape-attempt-0000"), false);
  await assert.rejects(
    policy.reserve(current, { leaseId: "", roomId: "aaaaaaaaaaaaaaaa", role: "sender", sourceAddress: "203.0.113.1" }),
    /malformed/
  );
  await assert.rejects(
    policy.reserve(current, { leaseId: "bad/lease/id/0000000", roomId: "aaaaaaaaaaaaaaaa", role: "sender", sourceAddress: "203.0.113.1" }),
    /malformed/
  );
  await assert.rejects(
    policy.reserve(current, { leaseId: "lease-000000000000", roomId: "aaaaaaaaaaaaaaaa", role: "sender", sourceAddress: "" }),
    /malformed/
  );
  assert.equal(current.activeSockets, 0);
  assert.equal(Object.keys(current.leases).length, 0);
});

test("schedules the earliest outstanding lease expiry", () => {
  const current = state();
  current.leases = {
    late: { leaseId: "late-000000000000", roomId: "aaaaaaaaaaaaaaaa", role: "sender", sourceHash: "late", expiresAt: now + 20_000 },
    early: { leaseId: "early-000000000000", roomId: "bbbbbbbbbbbbbbbb", role: "receiver", sourceHash: "early", expiresAt: now + 5_000 },
  };
  assert.equal(nextLeaseExpiry(current), now + 5_000);
});

test("schedules earliest connectRates cleanup expiry when leases are empty", () => {
  const current = state();
  assert.equal(nextConnectRateExpiry(current), undefined);
  current.connectRates = {
    later: { windowStart: now + 10_000, prevCount: 0, curCount: 1 },
    earlier: { windowStart: now + 2_000, prevCount: 0, curCount: 1 },
  };
  assert.equal(nextConnectRateExpiry(current), now + 2_000 + 120_000);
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

test("sliding two-window rate limiter enforces 6,000 msgs/min and weighted byte quotas", () => {
  let windowState: RateWindowState | undefined;
  for (let i = 0; i < MAX_MESSAGES_PER_MINUTE; i += 1) {
    const next = consumeRateWindow(windowState, now);
    assert.ok(next);
    windowState = next;
  }
  assert.equal(consumeRateWindow(windowState, now), null);
  const halfNext = consumeRateWindow(windowState, now + 90_000);
  assert.ok(halfNext);
  const reset = consumeRateWindow(halfNext, now + 240_000);
  assert.ok(reset);
  assert.equal(reset.prevCount, 0);
  assert.equal(reset.curCount, 1);

  const b1 = consumeWeightedRateWindow(undefined, 600, now, 1000);
  assert.ok(b1);
  assert.equal(consumeWeightedRateWindow(b1, 500, now, 1000), null);
  const b2 = consumeWeightedRateWindow(b1, 400, now, 1000);
  assert.ok(b2);
  assert.equal(consumeWeightedRateWindow(b2, 1, now, 1000), null);
});
