export const MAX_ACTIVE_SOCKETS = 512;
export const MAX_SOCKETS_PER_SOURCE = 32;
export const MAX_RECEIVERS_PER_ROOM = 8;
export const MAX_MESSAGES_PER_MINUTE = 6_000;
export const MAX_AUTH_MESSAGES_PER_MINUTE_SOCKET = 10;
export const MAX_AUTH_MESSAGES_PER_MINUTE_ROOM = 30;
export const MAX_RECEIVER_JOINS_PER_MINUTE_ROOM = 20;
export const MAX_CONNECTS_PER_MINUTE = 60;
export const MAX_ROOM_BYTES_TOTAL = 2 * 1024 * 1024 * 1024; // 2 GiB per room
export const MAX_ROOM_BYTES_PER_MINUTE = 500 * 1024 * 1024; // 500 MiB/min per room
export const LEASE_TTL_MS = 30 * 60 * 1000;
export const MAX_LEASE_LIFETIME_MS = 2 * 60 * 60 * 1000; // 2h absolute cap
export const UNAUTH_RECEIVER_IDLE_TIMEOUT_MS = 90 * 1000; // 90s unauth receiver timeout
export const IDLE_TIMEOUT_MS = 5 * 60 * 1000; // 5 min idle timeout

const MESSAGE_WINDOW_MS = 60 * 1000;
const LEASE_ID_RE = /^[A-Za-z0-9_-]{16,128}$/;
const textEncoder = new TextEncoder();

// Ephemeral per-isolate CSPRNG fallback key when SOURCE_HASH_KEY is unset (e.g. local dev).
const hmacKeyCache = new Map<string, Promise<CryptoKey>>();
let ephemeralHmacKeyPromise: Promise<CryptoKey> | null = null;

function getEphemeralHmacKey(): Promise<CryptoKey> {
  if (!ephemeralHmacKeyPromise) {
    const ephemeralHashKeyBytes = new Uint8Array(32);
    crypto.getRandomValues(ephemeralHashKeyBytes);
    ephemeralHmacKeyPromise = crypto.subtle.importKey(
      "raw",
      ephemeralHashKeyBytes,
      { name: "HMAC", hash: "SHA-256" },
      false,
      ["sign"]
    );
  }
  return ephemeralHmacKeyPromise;
}

function getHmacKey(secret?: string): Promise<CryptoKey> {
  if (!secret || secret.length === 0) return getEphemeralHmacKey();
  let cached = hmacKeyCache.get(secret);
  if (!cached) {
    cached = crypto.subtle.importKey(
      "raw",
      textEncoder.encode(secret),
      { name: "HMAC", hash: "SHA-256" },
      false,
      ["sign"]
    );
    hmacKeyCache.set(secret, cached);
  }
  return cached;
}

type AdmissionRole = "sender" | "receiver";

export interface RateWindowState {
  windowStart: number;
  prevCount: number;
  curCount: number;
}

interface LeaseRecord {
  leaseId: string;
  roomId: string;
  role: AdmissionRole;
  sourceHash: string;
  createdAt?: number;
  expiresAt: number;
  maxExpiresAt?: number;
}

export interface AdmissionState {
  activeSockets: number;
  sourceCounts: Record<string, number>;
  roomReceiverCounts: Record<string, number>;
  connectRates?: Record<string, RateWindowState>;
  leases: Record<string, LeaseRecord>;
}

export interface AdmissionRequest {
  leaseId: string;
  roomId: string;
  role: AdmissionRole;
  sourceAddress: string;
}

export function emptyAdmissionState(): AdmissionState {
  return {
    activeSockets: 0,
    sourceCounts: {},
    roomReceiverCounts: {},
    connectRates: {},
    leases: {},
  };
}

export function isValidLeaseId(value: unknown): value is string {
  return typeof value === "string" && LEASE_ID_RE.test(value);
}

function parseIpv4(raw: string): string | null {
  const parts = raw.split(".");
  if (parts.length !== 4) return null;
  const nums: number[] = [];
  for (const part of parts) {
    if (!/^\d{1,3}$/.test(part)) return null;
    const n = Number(part);
    if (!Number.isInteger(n) || n < 0 || n > 255) return null;
    nums.push(n);
  }
  return nums.join(".");
}

function expandIpv6(raw: string): number[] | null {
  const doubleColonParts = raw.split("::");
  if (doubleColonParts.length > 2) return null;

  const parseSide = (side: string): number[] | null => {
    if (side === "") return [];
    const segments = side.split(":");
    const out: number[] = [];
    for (let i = 0; i < segments.length; i += 1) {
      const seg = segments[i];
      if (seg.includes(".")) {
        if (i !== segments.length - 1) return null;
        const ipv4 = parseIpv4(seg);
        if (!ipv4) return null;
        const octets = ipv4.split(".").map(Number);
        out.push((octets[0] << 8) | octets[1], (octets[2] << 8) | octets[3]);
      } else {
        if (!/^[0-9a-f]{1,4}$/.test(seg)) return null;
        out.push(parseInt(seg, 16));
      }
    }
    return out;
  };

  const left = parseSide(doubleColonParts[0]);
  if (!left) return null;
  if (doubleColonParts.length === 1) {
    return left.length === 8 ? left : null;
  }
  const right = parseSide(doubleColonParts[1]);
  if (!right) return null;
  const missing = 8 - left.length - right.length;
  if (missing < 1) return null;
  return [...left, ...new Array<number>(missing).fill(0), ...right];
}

function formatHextet(n: number): string {
  return n.toString(16).padStart(4, "0");
}

function isIpv4Mapped(groups: number[]): boolean {
  return (
    groups[0] === 0 &&
    groups[1] === 0 &&
    groups[2] === 0 &&
    groups[3] === 0 &&
    groups[4] === 0 &&
    groups[5] === 0xffff
  );
}

/**
 * Canonicalizes an IPv4 or IPv6 address (strips brackets, zone ID, lowercases,
 * unwraps IPv4-mapped IPv6 addresses to canonical IPv4).
 */
export function canonicalizeIp(sourceAddress: string): string {
  let cleaned = sourceAddress.trim().toLowerCase();
  if (cleaned.startsWith("[")) {
    const closeIdx = cleaned.indexOf("]");
    if (closeIdx !== -1) cleaned = cleaned.slice(1, closeIdx);
  }
  const zoneIdx = cleaned.indexOf("%");
  if (zoneIdx !== -1) cleaned = cleaned.slice(0, zoneIdx);

  const v4 = parseIpv4(cleaned);
  if (v4) return v4;

  const v6 = expandIpv6(cleaned);
  if (v6) {
    if (isIpv4Mapped(v6)) {
      return `${v6[6] >> 8}.${v6[6] & 0xff}.${v6[7] >> 8}.${v6[7] & 0xff}`;
    }
    return v6.map(formatHextet).join(":");
  }
  return cleaned;
}

/**
 * Buckets source IP for per-source socket caps: IPv4 /32, IPv6 /64.
 */
export function bucketIpForSocketCap(sourceAddress: string): string {
  const canonical = canonicalizeIp(sourceAddress);
  const v6 = expandIpv6(canonical);
  if (v6) {
    return `${v6.slice(0, 4).map(formatHextet).join(":")}::/64`;
  }
  return canonical;
}

/**
 * Buckets source IP for connect-churn rate limits: IPv4 /32, IPv6 /48.
 */
export function bucketIpForChurnCap(sourceAddress: string): string {
  const canonical = canonicalizeIp(sourceAddress);
  const v6 = expandIpv6(canonical);
  if (v6) {
    return `${v6.slice(0, 3).map(formatHextet).join(":")}::/48`;
  }
  return canonical;
}

export function nextLeaseExpiry(state: AdmissionState): number | undefined {
  return Object.values(state.leases).reduce<number | undefined>(
    (earliest, lease) => earliest === undefined || lease.expiresAt < earliest ? lease.expiresAt : earliest,
    undefined
  );
}

export function nextConnectRateExpiry(state: AdmissionState): number | undefined {
  if (!state.connectRates) return undefined;
  let earliest: number | undefined;
  for (const win of Object.values(state.connectRates)) {
    const expiry = win.windowStart + MESSAGE_WINDOW_MS * 2;
    if (earliest === undefined || expiry < earliest) earliest = expiry;
  }
  return earliest;
}

export function isLeaseExpired(expiresAt: number, at = Date.now()): boolean {
  return expiresAt <= at;
}

export function isUsableLeaseExpiry(expiresAt: unknown, at = Date.now()): expiresAt is number {
  return typeof expiresAt === "number" && Number.isSafeInteger(expiresAt) && expiresAt > at;
}

function bytesToHex(bytes: Uint8Array): string {
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
}

async function sha256Hex(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", textEncoder.encode(value));
  return bytesToHex(new Uint8Array(digest));
}

async function hmacSha256Hex(bucket: string, sourceHashKey?: string): Promise<string> {
  const key = await getHmacKey(sourceHashKey);
  const mac = await crypto.subtle.sign("HMAC", key, textEncoder.encode(bucket));
  return bytesToHex(new Uint8Array(mac));
}

export async function hashSourceAddress(
  sourceAddress: string,
  sourceHashKey?: string,
  mode: "socket" | "churn" = "socket"
): Promise<string> {
  const bucket = mode === "churn"
    ? bucketIpForChurnCap(sourceAddress)
    : bucketIpForSocketCap(sourceAddress);
  return hmacSha256Hex(`${mode}:${bucket}`, sourceHashKey);
}

export async function hashSenderToken(token: string): Promise<string> {
  return sha256Hex(token);
}

export function constantTimeEqualHex(a: string, b: string): boolean {
  const ab = textEncoder.encode(a.toLowerCase());
  const bb = textEncoder.encode(b.toLowerCase());
  let diff = ab.length ^ bb.length;
  const len = Math.max(ab.length, bb.length);
  for (let i = 0; i < len; i += 1) {
    diff |= (ab[i] ?? 0) ^ (bb[i] ?? 0);
  }
  return diff === 0;
}

export function consumeWeightedRateWindow(
  prev: RateWindowState | undefined,
  weightToAdd: number,
  at = Date.now(),
  limit = MAX_MESSAGES_PER_MINUTE
): RateWindowState | null {
  if (!Number.isFinite(weightToAdd) || weightToAdd < 0) return null;
  let state: RateWindowState = prev
    ? { windowStart: prev.windowStart, prevCount: prev.prevCount, curCount: prev.curCount }
    : { windowStart: at, prevCount: 0, curCount: 0 };

  const elapsed = at - state.windowStart;
  if (elapsed >= MESSAGE_WINDOW_MS * 2 || elapsed < 0) {
    state = { windowStart: at, prevCount: 0, curCount: 0 };
  } else if (elapsed >= MESSAGE_WINDOW_MS) {
    state = {
      windowStart: state.windowStart + MESSAGE_WINDOW_MS,
      prevCount: state.curCount,
      curCount: 0,
    };
  }

  const decay = Math.max(0, 1 - (at - state.windowStart) / MESSAGE_WINDOW_MS);
  const estimated = state.prevCount * decay + state.curCount;
  if (estimated + weightToAdd > limit) return null;
  state.curCount += weightToAdd;
  return state;
}

export function consumeRateWindow(
  prev: RateWindowState | undefined,
  at = Date.now(),
  limit = MAX_MESSAGES_PER_MINUTE
): RateWindowState | null {
  return consumeWeightedRateWindow(prev, 1, at, limit);
}

export class AdmissionPolicy {
  private readonly clock: () => number;
  private readonly sourceHashKey?: string;
  private readonly connectLimitPerMinute: number;

  constructor(
    clock: () => number = Date.now,
    sourceHashKey?: string,
    connectLimitPerMinute = MAX_CONNECTS_PER_MINUTE
  ) {
    this.clock = clock;
    this.sourceHashKey = sourceHashKey;
    this.connectLimitPerMinute = connectLimitPerMinute;
  }

  async reserve(state: AdmissionState, request: AdmissionRequest): Promise<LeaseRecord> {
    const sourceAddress = this.validate(request);
    const [sourceHash, churnHash] = await Promise.all([
      hashSourceAddress(sourceAddress, this.sourceHashKey, "socket"),
      hashSourceAddress(sourceAddress, this.sourceHashKey, "churn"),
    ]);
    const now = this.clock();
    this.expire(state, now);

    if (!state.connectRates) state.connectRates = {};
    const nextConnectRate = consumeRateWindow(state.connectRates[churnHash], now, this.connectLimitPerMinute);
    if (!nextConnectRate) throw new Error("connect rate exceeded");
    state.connectRates[churnHash] = nextConnectRate;

    if (state.leases[request.leaseId]) throw new Error("malformed admission: duplicate lease");
    if (state.activeSockets >= MAX_ACTIVE_SOCKETS) throw new Error("global capacity reached");
    if ((state.sourceCounts[sourceHash] ?? 0) >= MAX_SOCKETS_PER_SOURCE) throw new Error("source capacity reached");
    if (request.role === "receiver" && (state.roomReceiverCounts[request.roomId] ?? 0) >= MAX_RECEIVERS_PER_ROOM) {
      throw new Error("room receiver capacity reached");
    }

    const lease: LeaseRecord = {
      leaseId: request.leaseId,
      roomId: request.roomId,
      role: request.role,
      sourceHash,
      createdAt: now,
      expiresAt: now + LEASE_TTL_MS,
      maxExpiresAt: now + MAX_LEASE_LIFETIME_MS,
    };
    state.leases[lease.leaseId] = lease;
    state.activeSockets += 1;
    state.sourceCounts[sourceHash] = (state.sourceCounts[sourceHash] ?? 0) + 1;
    if (lease.role === "receiver") {
      state.roomReceiverCounts[lease.roomId] = (state.roomReceiverCounts[lease.roomId] ?? 0) + 1;
    }
    return lease;
  }

  async tryReserve(state: AdmissionState, request: AdmissionRequest): Promise<LeaseRecord | false> {
    try {
      return await this.reserve(state, request);
    } catch {
      return false;
    }
  }

  release(state: AdmissionState, leaseId: string): boolean {
    const lease = state.leases[leaseId];
    if (!lease) return false;
    delete state.leases[leaseId];
    state.activeSockets = Math.max(0, state.activeSockets - 1);
    this.decrement(state.sourceCounts, lease.sourceHash);
    if (lease.role === "receiver") this.decrement(state.roomReceiverCounts, lease.roomId);
    return true;
  }

  renew(state: AdmissionState, leaseId: string, at = this.clock()): LeaseRecord | false {
    this.expire(state, at);
    const lease = state.leases[leaseId];
    if (!lease) return false;
    const createdAt = lease.createdAt ?? (lease.expiresAt - LEASE_TTL_MS);
    const maxExpiresAt = lease.maxExpiresAt ?? (createdAt + MAX_LEASE_LIFETIME_MS);
    if (at >= maxExpiresAt) {
      this.release(state, leaseId);
      return false;
    }
    lease.createdAt = createdAt;
    lease.maxExpiresAt = maxExpiresAt;
    lease.expiresAt = Math.min(at + LEASE_TTL_MS, maxExpiresAt);
    return lease;
  }

  expire(state: AdmissionState, at = this.clock()): number {
    let expired = 0;
    for (const lease of Object.values(state.leases)) {
      const createdAt = lease.createdAt ?? (lease.expiresAt - LEASE_TTL_MS);
      const maxExpiresAt = lease.maxExpiresAt ?? (createdAt + MAX_LEASE_LIFETIME_MS);
      if ((lease.expiresAt <= at || maxExpiresAt <= at) && this.release(state, lease.leaseId)) {
        expired += 1;
      }
    }
    if (state.connectRates) {
      for (const [key, win] of Object.entries(state.connectRates)) {
        if (at - win.windowStart >= MESSAGE_WINDOW_MS * 2) {
          delete state.connectRates[key];
        }
      }
    }
    return expired;
  }

  private validate(request: AdmissionRequest): string {
    if (
      !request ||
      !isValidLeaseId(request.leaseId) ||
      typeof request.roomId !== "string" || !/^[a-fA-F0-9]{16,64}$/.test(request.roomId) ||
      (request.role !== "sender" && request.role !== "receiver") ||
      typeof request.sourceAddress !== "string" || request.sourceAddress.trim().length === 0 || request.sourceAddress.length > 256
    ) throw new Error("malformed admission");
    return request.sourceAddress;
  }

  private decrement(counts: Record<string, number>, key: string): void {
    const next = (counts[key] ?? 0) - 1;
    if (next <= 0) delete counts[key];
    else counts[key] = next;
  }
}
