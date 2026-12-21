export const MAX_ACTIVE_SOCKETS = 512;
export const MAX_SOCKETS_PER_SOURCE = 32;
export const MAX_RECEIVERS_PER_ROOM = 8;
export const MAX_MESSAGES_PER_MINUTE = 6_000;
export const LEASE_TTL_MS = 30 * 60 * 1000;
const MESSAGE_WINDOW_MS = 60 * 1000;

export type AdmissionRole = "sender" | "receiver";

export interface LeaseRecord {
  leaseId: string;
  roomId: string;
  role: AdmissionRole;
  sourceHash: string;
  expiresAt: number;
}

export interface AdmissionState {
  activeSockets: number;
  sourceCounts: Record<string, number>;
  roomReceiverCounts: Record<string, number>;
  leases: Record<string, LeaseRecord>;
}

export interface AdmissionRequest {
  leaseId: string;
  roomId: string;
  role: AdmissionRole;
  sourceAddress: string;
}

export function emptyAdmissionState(): AdmissionState {
  return { activeSockets: 0, sourceCounts: {}, roomReceiverCounts: {}, leases: {} };
}

export function nextLeaseExpiry(state: AdmissionState): number | undefined {
  return Object.values(state.leases).reduce<number | undefined>(
    (earliest, lease) => earliest === undefined || lease.expiresAt < earliest ? lease.expiresAt : earliest,
    undefined
  );
}

export function isLeaseExpired(expiresAt: number, at = Date.now()): boolean {
  return expiresAt <= at;
}

export function isUsableLeaseExpiry(expiresAt: unknown, at = Date.now()): expiresAt is number {
  return typeof expiresAt === "number" && Number.isSafeInteger(expiresAt) && expiresAt > at;
}

export async function hashSourceAddress(sourceAddress: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(sourceAddress));
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export interface RateWindowState {
  windowStart: number;
  prevCount: number;
  curCount: number;
}

export function consumeRateWindow(
  prev: RateWindowState | undefined,
  at = Date.now(),
  limit = MAX_MESSAGES_PER_MINUTE
): RateWindowState | null {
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

  const weight = Math.max(0, 1 - (at - state.windowStart) / MESSAGE_WINDOW_MS);
  const estimated = state.prevCount * weight + state.curCount;
  if (estimated >= limit) return null;
  state.curCount += 1;
  return state;
}

export class AdmissionPolicy {
  private readonly clock: () => number;

  constructor(clock: () => number = Date.now) {
    this.clock = clock;
  }

  async reserve(state: AdmissionState, request: AdmissionRequest): Promise<LeaseRecord> {
    const sourceHash = await hashSourceAddress(this.validate(request));
    this.expire(state, this.clock());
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
      expiresAt: this.clock() + LEASE_TTL_MS,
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
    lease.expiresAt = at + LEASE_TTL_MS;
    return lease;
  }

  expire(state: AdmissionState, at = this.clock()): number {
    let expired = 0;
    for (const lease of Object.values(state.leases)) {
      if (lease.expiresAt <= at && this.release(state, lease.leaseId)) expired += 1;
    }
    return expired;
  }

  consumeMessage(timestamps: number[], at = this.clock()): number[] {
    const active = timestamps.filter((timestamp) => timestamp > at - MESSAGE_WINDOW_MS);
    if (active.length >= MAX_MESSAGES_PER_MINUTE) throw new Error("message rate exceeded");
    active.push(at);
    return active;
  }

  private validate(request: AdmissionRequest): string {
    if (
      !request ||
      typeof request.leaseId !== "string" || request.leaseId.length < 16 || request.leaseId.length > 128 ||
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
