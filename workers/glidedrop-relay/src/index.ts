import { DurableObject } from "cloudflare:workers";
import {
  AdmissionPolicy,
  IDLE_TIMEOUT_MS,
  MAX_AUTH_MESSAGES_PER_MINUTE_ROOM,
  MAX_AUTH_MESSAGES_PER_MINUTE_SOCKET,
  MAX_LEASE_LIFETIME_MS,
  MAX_RECEIVER_JOINS_PER_MINUTE_ROOM,
  MAX_RECEIVERS_PER_ROOM,
  MAX_ROOM_BYTES_PER_MINUTE,
  MAX_ROOM_BYTES_TOTAL,
  UNAUTH_RECEIVER_IDLE_TIMEOUT_MS,
  bucketIpForSocketCap,
  constantTimeEqualHex,
  consumeRateWindow,
  consumeWeightedRateWindow,
  emptyAdmissionState,
  hashSenderToken,
  isLeaseExpired,
  isUsableLeaseExpiry,
  isValidLeaseId,
  nextConnectRateExpiry,
  nextLeaseExpiry,
  type AdmissionRequest,
  type AdmissionState,
  type RateWindowState,
} from "./admission-policy";

interface RateLimitBinding {
  limit(options: { key: string }): Promise<{ success: boolean }>;
}

export interface Env {
  RELAY_ROOM: DurableObjectNamespace<RelayRoom>;
  RELAY_ADMISSION: DurableObjectNamespace<RelayAdmission>;
  SOURCE_HASH_KEY?: string;
  RELAY_RATE_LIMITER?: RateLimitBinding;
}

const ROOM_ID_RE = /^[a-fA-F0-9]{16,64}$/;
const TOKEN_RE = /^[a-fA-F0-9]{16,128}$/;
const RECEIVER_CLIENT_ID_RE = /^rx-[1-9]\d{0,9}$/;
const WS_KEY_RE = /^[A-Za-z0-9+/]{22}==$/;
const WS_PROTOCOL_TOKEN_PREFIX = "glidedrop-token.";

const MAX_URL_LENGTH = 512;
const MAX_ADMISSION_BODY_BYTES = 1024;
const MAX_FRAME_BYTES = 2 * 1024 * 1024; // 2 MiB safety ceiling per WS message
const MAX_SENDER_BINARY_BYTES = 1024 * 1024; // 1 MiB cap for encrypted chunk frames
const MAX_RECEIVER_TEXT_BYTES = 4096;
const MAX_JSON_DEPTH = 8;
const LEASE_RENEWAL_THRESHOLD_MS = 5 * 60 * 1000;
const EMPTY_ROOM_CLEANUP_ALARM_MS = 10 * 1000;
const ATTACHMENT_PERSIST_INTERVAL_MS = 2_000;
const ATTACHMENT_PERSIST_FRAMES = 32;
const ADMISSION_PATH = "/admission";

const ALLOWED_WS_QUERY_PARAMS = new Set(["role", "token"]);
const ALLOWED_ORIGINS = new Set([
  "https://glidedrop.vercel.app",
]);

const MIN_SOURCE_HASH_KEY_BYTES = 32;

const textEncoder = new TextEncoder();

function exceedsUtf8ByteLimit(message: string, limit: number): boolean {
  if (message.length > limit) return true;
  if (message.length * 3 <= limit) return false;
  return textEncoder.encode(message).byteLength > limit;
}

function exceedsJsonDepth(text: string, maxDepth: number): boolean {
  let depth = 0;
  let inString = false;
  let escaped = false;
  for (let i = 0; i < text.length; i += 1) {
    const ch = text.charCodeAt(i);
    if (inString) {
      if (escaped) {
        escaped = false;
      } else if (ch === 92 /* \ */) {
        escaped = true;
      } else if (ch === 34 /* " */) {
        inString = false;
      }
      continue;
    }
    if (ch === 34 /* " */) {
      inString = true;
    } else if (ch === 123 /* { */ || ch === 91 /* [ */) {
      depth += 1;
      if (depth > maxDepth) return true;
    } else if (ch === 125 /* } */ || ch === 93 /* ] */) {
      if (depth > 0) depth -= 1;
    }
  }
  return false;
}

interface RoomAttachment {
  role: "sender" | "receiver";
  clientId: string;
  leaseId: string;
  expiresAt: number;
  createdAt?: number;
  lastActivityAt?: number;
  authorized?: boolean;
  rate?: RateWindowState;
  authRate?: RateWindowState;
}

const SECURITY_HEADERS: Record<string, string> = {
  "X-Content-Type-Options": "nosniff",
  "Cache-Control": "no-store",
  "Referrer-Policy": "no-referrer",
  "Vary": "Origin",
};

function isDevHostname(hostname: string): boolean {
  const lower = hostname.toLowerCase();
  return lower === "localhost" || lower === "127.0.0.1";
}

function hasValidSourceHashKey(env: Env): boolean {
  return (
    typeof env.SOURCE_HASH_KEY === "string" &&
    textEncoder.encode(env.SOURCE_HASH_KEY.trim()).byteLength >= MIN_SOURCE_HASH_KEY_BYTES
  );
}

function isAllowedOrigin(origin: string, requestUrl: URL): boolean {
  let parsed: URL;
  try {
    parsed = new URL(origin);
  } catch {
    return false;
  }
  const normalized = parsed.origin;
  if (ALLOWED_ORIGINS.has(normalized)) return true;
  if (
    isDevHostname(requestUrl.hostname) &&
    (parsed.protocol === "http:" || parsed.protocol === "https:") &&
    isDevHostname(parsed.hostname)
  ) {
    return true;
  }
  return false;
}

function healthHeadersFor(request: Request, url: URL): Record<string, string> {
  const headers: Record<string, string> = { ...SECURITY_HEADERS };
  const origin = request.headers.get("Origin");
  if (origin && isAllowedOrigin(origin, url)) {
    headers["Access-Control-Allow-Origin"] = new URL(origin).origin;
    headers["Access-Control-Allow-Methods"] = "GET, OPTIONS";
    headers["Access-Control-Allow-Headers"] = "Content-Type";
  }
  return headers;
}

function extractSenderToken(request: Request, url: URL): string {
  const headerToken = request.headers.get("X-GlideDrop-Sender-Token")?.trim().toLowerCase();
  if (headerToken) return headerToken;

  const protoHeader = request.headers.get("Sec-WebSocket-Protocol");
  if (protoHeader) {
    for (const rawEntry of protoHeader.split(",")) {
      const entry = rawEntry.trim();
      if (entry.toLowerCase().startsWith(WS_PROTOCOL_TOKEN_PREFIX)) {
        return entry.slice(WS_PROTOCOL_TOKEN_PREFIX.length).trim().toLowerCase();
      }
    }
  }

  // Backward-compatible query string fallback.
  return url.searchParams.get("token")?.trim().toLowerCase() ?? "";
}

function hasValidWsUpgradeHeaders(request: Request): { ok: true } | { ok: false; status: number; message: string } {
  if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
    return { ok: false, status: 426, message: "Expected WebSocket Upgrade" };
  }
  const connection = request.headers.get("Connection") ?? "";
  const hasUpgradeToken = connection.split(",").some((part) => part.trim().toLowerCase() === "upgrade");
  if (!hasUpgradeToken) {
    return { ok: false, status: 400, message: "Invalid Connection header" };
  }
  if (request.headers.get("Sec-WebSocket-Version") !== "13") {
    return { ok: false, status: 426, message: "Unsupported WebSocket version" };
  }
  const wsKey = request.headers.get("Sec-WebSocket-Key") ?? "";
  if (!WS_KEY_RE.test(wsKey)) {
    return { ok: false, status: 400, message: "Invalid Sec-WebSocket-Key" };
  }
  return { ok: true };
}

function hasValidWsQueryParams(url: URL): boolean {
  const seen = new Set<string>();
  for (const key of url.searchParams.keys()) {
    if (!ALLOWED_WS_QUERY_PARAMS.has(key)) return false;
    if (seen.has(key)) return false;
    seen.add(key);
  }
  return true;
}

function isPlainObject(val: unknown): val is Record<string, unknown> {
  return typeof val === "object" && val !== null && !Array.isArray(val);
}

function isNonEmptyBoundedString(val: unknown, min: number, max: number): val is string {
  return typeof val === "string" && val.length >= min && val.length <= max;
}

function isSafeIntRange(val: unknown, min: number, max: number): val is number {
  return typeof val === "number" && Number.isSafeInteger(val) && val >= min && val <= max;
}

async function releaseAdmission(env: Env, request: Request, leaseId: string): Promise<void> {
  const admission = env.RELAY_ADMISSION.get(env.RELAY_ADMISSION.idFromName("global"));
  await admission.fetch(new Request(new URL(ADMISSION_PATH, request.url), {
    method: "DELETE",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ leaseId }),
  }));
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.url.length > MAX_URL_LENGTH) {
      return new Response("URI too long", { status: 414, headers: SECURITY_HEADERS });
    }

    let url: URL;
    try {
      url = new URL(request.url);
    } catch {
      return new Response("Bad request", { status: 400, headers: SECURITY_HEADERS });
    }

    if (url.pathname === "/health" || url.pathname === "/") {
      const headers = healthHeadersFor(request, url);
      if (request.method === "OPTIONS") {
        return new Response(null, { status: 204, headers });
      }
      if (request.method !== "GET") {
        return new Response("Method not allowed", { status: 405, headers: { ...headers, Allow: "GET, OPTIONS" } });
      }
      const sourceAddress = request.headers.get("CF-Connecting-IP")?.trim();
      if (env.RELAY_RATE_LIMITER && sourceAddress) {
        const key = `health:${bucketIpForSocketCap(sourceAddress)}`;
        const limited = await env.RELAY_RATE_LIMITER.limit({ key });
        if (!limited.success) {
          return new Response("Rate limit exceeded", { status: 429, headers });
        }
      }
      return Response.json(
        { ok: true, service: "glidedrop-relay", mode: "blind-e2ee-ws", maxFrameBytes: MAX_FRAME_BYTES },
        { status: 200, headers }
      );
    }

    const match = url.pathname.match(/^\/ws\/([a-fA-F0-9]{16,64})$/);
    if (!match) {
      if (request.method !== "GET") {
        return new Response("Method not allowed", { status: 405, headers: { ...SECURITY_HEADERS, Allow: "GET" } });
      }
      return new Response("Invalid room path", { status: 400, headers: SECURITY_HEADERS });
    }

    if (request.method !== "GET") {
      return new Response("Method not allowed", { status: 405, headers: { ...SECURITY_HEADERS, Allow: "GET" } });
    }

    const roomId = match[1].toLowerCase();
    if (!ROOM_ID_RE.test(roomId)) {
      return new Response("Invalid room ID", { status: 400, headers: SECURITY_HEADERS });
    }

    if (!hasValidWsQueryParams(url)) {
      return new Response("Invalid query parameters", { status: 400, headers: SECURITY_HEADERS });
    }

    const upgradeCheck = hasValidWsUpgradeHeaders(request);
    if (!upgradeCheck.ok) {
      return new Response(upgradeCheck.message, { status: upgradeCheck.status, headers: SECURITY_HEADERS });
    }

    const role = url.searchParams.get("role");
    if (role !== "sender" && role !== "receiver") {
      return new Response("Missing or invalid role", { status: 400, headers: SECURITY_HEADERS });
    }

    const origin = request.headers.get("Origin");
    if (role === "sender") {
      if (origin !== null || request.headers.get("Sec-Fetch-Site")?.toLowerCase() === "cross-site") {
        return new Response("Browser origin not allowed for sender", { status: 403, headers: SECURITY_HEADERS });
      }
    } else if (origin !== null && !isAllowedOrigin(origin, url)) {
      return new Response("Origin not allowed", { status: 403, headers: SECURITY_HEADERS });
    }

    let senderToken: string | null = null;
    if (role === "sender") {
      const token = extractSenderToken(request, url);
      if (!TOKEN_RE.test(token)) {
        return new Response("Missing or invalid sender token", { status: 401, headers: SECURITY_HEADERS });
      }
      senderToken = token;
    }

    // Cloudflare must be the only ingress: CF-Connecting-IP is edge-supplied there,
    // but a directly reachable Worker origin could forge it and evade per-source caps.
    const sourceAddress = request.headers.get("CF-Connecting-IP")?.trim();
    if (!sourceAddress) {
      return new Response("Missing source address", { status: 400, headers: SECURITY_HEADERS });
    }

    if (!isDevHostname(url.hostname) && !hasValidSourceHashKey(env)) {
      return new Response("Relay source hash key not configured", { status: 503, headers: SECURITY_HEADERS });
    }

    if (env.RELAY_RATE_LIMITER) {
      const key = `ws:${bucketIpForSocketCap(sourceAddress)}`;
      const limited = await env.RELAY_RATE_LIMITER.limit({ key });
      if (!limited.success) {
        return new Response("Rate limit exceeded", { status: 429, headers: SECURITY_HEADERS });
      }
    }

    const leaseId = crypto.randomUUID();
    const admission = env.RELAY_ADMISSION.get(env.RELAY_ADMISSION.idFromName("global"));
    const admissionResponse = await admission.fetch(new Request(new URL(ADMISSION_PATH, request.url), {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ leaseId, roomId, role, sourceAddress }),
    }));
    if (!admissionResponse.ok) {
      const status = admissionResponse.status === 429 ? 429 : 400;
      const body = status === 429 ? "Admission capacity reached" : "Admission rejected";
      return new Response(body, { status, headers: SECURITY_HEADERS });
    }

    let expiresAt: unknown;
    let createdAt: unknown;
    try {
      const payload = await admissionResponse.json<{ expiresAt?: unknown; createdAt?: unknown }>();
      expiresAt = payload.expiresAt;
      createdAt = payload.createdAt;
    } catch {
      await releaseAdmission(env, request, leaseId);
      return new Response("Invalid admission response", { status: 502, headers: SECURITY_HEADERS });
    }
    if (!isUsableLeaseExpiry(expiresAt)) {
      await releaseAdmission(env, request, leaseId);
      return new Response("Invalid admission expiry", { status: 502, headers: SECURITY_HEADERS });
    }

    const roomUrl = new URL(request.url);
    roomUrl.searchParams.delete("token");
    roomUrl.searchParams.set("lease", leaseId);
    roomUrl.searchParams.set("expiresAt", String(expiresAt));
    if (typeof createdAt === "number" && Number.isSafeInteger(createdAt) && createdAt > 0) {
      roomUrl.searchParams.set("createdAt", String(createdAt));
    }

    const forwardedHeaders = new Headers(request.headers);
    if (senderToken !== null) {
      forwardedHeaders.set("X-GlideDrop-Sender-Token", senderToken);
    }

    const stub = env.RELAY_ROOM.get(env.RELAY_ROOM.idFromName(roomId));
    try {
      const roomResponse = await stub.fetch(new Request(roomUrl, { method: "GET", headers: forwardedHeaders }));
      if (roomResponse.status !== 101) await releaseAdmission(env, request, leaseId);
      return roomResponse;
    } catch {
      await releaseAdmission(env, request, leaseId);
      return new Response("Room dispatch failed", { status: 502, headers: SECURITY_HEADERS });
    }
  },
};

/**
 * Admission-only Durable Object. It never accepts or forwards payload frames.
 */
export class RelayAdmission extends DurableObject<Env> {
  private readonly policy: AdmissionPolicy;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.policy = new AdmissionPolicy(Date.now, env.SOURCE_HASH_KEY);
  }

  async fetch(request: Request): Promise<Response> {
    if (request.method !== "POST" && request.method !== "DELETE" && request.method !== "PATCH") {
      return new Response("Method not allowed", { status: 405, headers: SECURITY_HEADERS });
    }

    const admissionUrl = new URL(request.url);
    if (request.method === "POST" && !isDevHostname(admissionUrl.hostname) && !hasValidSourceHashKey(this.env)) {
      return new Response("Relay source hash key not configured", { status: 503, headers: SECURITY_HEADERS });
    }

    const contentLengthHeader = request.headers.get("Content-Length");
    if (contentLengthHeader !== null) {
      const parsedLength = Number(contentLengthHeader);
      if (!Number.isInteger(parsedLength) || parsedLength < 0 || parsedLength > MAX_ADMISSION_BODY_BYTES) {
        return new Response("Malformed admission", { status: 400, headers: SECURITY_HEADERS });
      }
    }

    let rawBody: string;
    try {
      rawBody = await request.text();
    } catch {
      return new Response("Malformed admission", { status: 400, headers: SECURITY_HEADERS });
    }
    if (exceedsUtf8ByteLimit(rawBody, MAX_ADMISSION_BODY_BYTES) || exceedsJsonDepth(rawBody, 4)) {
      return new Response("Malformed admission", { status: 400, headers: SECURITY_HEADERS });
    }

    let body: Partial<AdmissionRequest>;
    try {
      const parsed: unknown = JSON.parse(rawBody);
      if (!isPlainObject(parsed)) {
        return new Response("Malformed admission", { status: 400, headers: SECURITY_HEADERS });
      }
      body = parsed as Partial<AdmissionRequest>;
    } catch {
      return new Response("Malformed admission", { status: 400, headers: SECURITY_HEADERS });
    }
    if (!isValidLeaseId(body.leaseId)) {
      return new Response("Malformed admission", { status: 400, headers: SECURITY_HEADERS });
    }
    const leaseId = body.leaseId;

    if (request.method === "DELETE") {
      await this.ctx.storage.transaction(async (txn) => {
        const state = (await txn.get<AdmissionState>("state")) ?? emptyAdmissionState();
        if (this.policy.release(state, leaseId)) {
          await txn.put("state", state);
        }
      });
      return Response.json({ ok: true }, { headers: SECURITY_HEADERS });
    }

    if (request.method === "PATCH") {
      const result = await this.ctx.storage.transaction(async (txn) => {
        const state = (await txn.get<AdmissionState>("state")) ?? emptyAdmissionState();
        const lease = this.policy.renew(state, leaseId);
        await txn.put("state", state);
        const nextExpiry = nextLeaseExpiry(state);
        if (nextExpiry !== undefined) await txn.setAlarm(nextExpiry);
        return { lease };
      });
      if (!result.lease) {
        return new Response("Admission lease expired", { status: 410, headers: SECURITY_HEADERS });
      }
      return Response.json(
        { expiresAt: result.lease.expiresAt, maxExpiresAt: result.lease.maxExpiresAt },
        { headers: SECURITY_HEADERS }
      );
    }

    if (typeof body.roomId !== "string" || typeof body.role !== "string" || typeof body.sourceAddress !== "string") {
      return new Response("Malformed admission", { status: 400, headers: SECURITY_HEADERS });
    }
    try {
      const result = await this.ctx.storage.transaction(async (txn) => {
        const state = (await txn.get<AdmissionState>("state")) ?? emptyAdmissionState();
        const lease = await this.policy.reserve(state, body as AdmissionRequest);
        await txn.put("state", state);
        const nextExpiry = nextLeaseExpiry(state);
        if (nextExpiry !== undefined) await txn.setAlarm(nextExpiry);
        return { lease };
      });
      return Response.json(
        { leaseId: result.lease.leaseId, expiresAt: result.lease.expiresAt, createdAt: result.lease.createdAt },
        { headers: SECURITY_HEADERS }
      );
    } catch (error) {
      const message = error instanceof Error ? error.message : "";
      if (message.includes("capacity")) {
        return new Response("Capacity reached", { status: 429, headers: SECURITY_HEADERS });
      }
      if (message.includes("connect rate")) {
        return new Response("Rate limit exceeded", { status: 429, headers: SECURITY_HEADERS });
      }
      return new Response("Malformed admission", { status: 400, headers: SECURITY_HEADERS });
    }
  }

  async alarm(): Promise<void> {
    await this.ctx.storage.transaction(async (txn) => {
      const now = Date.now();
      const state = (await txn.get<AdmissionState>("state")) ?? emptyAdmissionState();
      this.policy.expire(state, now);
      await txn.put("state", state);
      const nextLease = nextLeaseExpiry(state);
      const nextRate = nextConnectRateExpiry(state);
      const nextAlarm = nextLease !== undefined && nextRate !== undefined
        ? Math.min(nextLease, nextRate)
        : nextLease ?? nextRate;
      if (nextAlarm !== undefined) await txn.setAlarm(nextAlarm);
    });
  }
}

/**
 * Hibernatable SQLite-backed Durable Object room pairing one sender socket
 * with browser receiver sockets while blindly forwarding encrypted frames.
 */
export class RelayRoom extends DurableObject<Env> {
  private senderTokenHash: string | null = null;
  private rxCounter = 0;
  private authorizedReceivers = new Set<string>();
  private roomAuthRate: RateWindowState | undefined;
  private receiverJoinRate: RateWindowState | undefined;
  private roomBytesTotal = 0;
  private roomByteRate: RateWindowState | undefined;
  private roomBytesUnpersisted = 0;
  private roomBytesLastPersistedAt = 0;
  private readonly rateCache = new WeakMap<WebSocket, { rate: RateWindowState; lastPersistedAt: number; unpersistedFrames: number }>();

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.ctx.blockConcurrencyWhile(async () => {
      const storedHash = await this.ctx.storage.get<string>("senderTokenHash");
      if (storedHash) {
        this.senderTokenHash = storedHash;
      } else {
        const legacyToken = await this.ctx.storage.get<string>("senderToken");
        if (legacyToken) {
          this.senderTokenHash = await hashSenderToken(legacyToken);
          await this.ctx.storage.put("senderTokenHash", this.senderTokenHash);
          await this.ctx.storage.delete("senderToken");
        } else {
          this.senderTokenHash = null;
        }
      }
      this.rxCounter = (await this.ctx.storage.get<number>("rxCounter")) ?? 0;
      this.roomAuthRate = await this.ctx.storage.get<RateWindowState>("roomAuthRate");
      this.receiverJoinRate = await this.ctx.storage.get<RateWindowState>("receiverJoinRate");
      this.roomBytesTotal = (await this.ctx.storage.get<number>("roomBytesTotal")) ?? 0;
      this.roomByteRate = await this.ctx.storage.get<RateWindowState>("roomByteRate");
      for (const rx of this.ctx.getWebSockets("receiver")) {
        const att = rx.deserializeAttachment() as RoomAttachment | null;
        if (att?.role === "receiver" && att.authorized && att.clientId) {
          this.authorizedReceivers.add(att.clientId);
        }
      }
    });
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const leaseId = url.searchParams.get("lease");
    if (!isValidLeaseId(leaseId)) {
      return new Response("Missing admission lease", { status: 400, headers: SECURITY_HEADERS });
    }
    const expiresAtValue = url.searchParams.get("expiresAt");
    const expiresAt = expiresAtValue === null || !/^\d+$/.test(expiresAtValue) ? NaN : Number(expiresAtValue);
    if (!isUsableLeaseExpiry(expiresAt)) {
      return new Response("Missing or expired admission lease", { status: 400, headers: SECURITY_HEADERS });
    }
    const now = Date.now();
    const createdAtValue = url.searchParams.get("createdAt");
    const parsedCreatedAt = createdAtValue !== null && /^\d+$/.test(createdAtValue) ? Number(createdAtValue) : now;
    const createdAt = Number.isSafeInteger(parsedCreatedAt) && parsedCreatedAt > 0 && parsedCreatedAt <= now
      ? parsedCreatedAt
      : now;

    const role = url.searchParams.get("role");
    if (role !== "sender" && role !== "receiver") {
      return new Response("Missing or invalid role", { status: 400, headers: SECURITY_HEADERS });
    }

    if (role === "sender") {
      const token = (request.headers.get("X-GlideDrop-Sender-Token") ?? url.searchParams.get("token") ?? "")
        .trim()
        .toLowerCase();
      if (!TOKEN_RE.test(token)) {
        return new Response("Missing or invalid sender token", { status: 401, headers: SECURITY_HEADERS });
      }
      const tokenHash = await hashSenderToken(token);
      const claimResult = await this.ctx.blockConcurrencyWhile(async (): Promise<
        { ok: false; response: Response } | { ok: true; client: WebSocket; server: WebSocket }
      > => {
        if (this.senderTokenHash && !constantTimeEqualHex(this.senderTokenHash, tokenHash)) {
          return {
            ok: false,
            response: new Response("Room already claimed by another sender", { status: 403, headers: SECURITY_HEADERS }),
          };
        }
        if (!this.senderTokenHash) {
          this.senderTokenHash = tokenHash;
          await this.ctx.storage.put("senderTokenHash", tokenHash);
        }

        // Replace previous stale sender socket if reconnecting with same secret.
        // Detach and release its lease BEFORE closing so a delayed webSocketClose(old)
        // cannot leak the lease or emit sender_left for the newly connected sender.
        for (const old of this.ctx.getWebSockets("sender")) {
          const oldAtt = old.deserializeAttachment() as RoomAttachment | null;
          old.serializeAttachment(null);
          this.rateCache.delete(old);
          if (oldAtt?.leaseId) {
            await this.releaseAdmissionLease(oldAtt.leaseId);
          }
          try {
            old.close(1000, "Sender reconnected");
          } catch {
            // Ignore closed socket
          }
        }
        this.resetAuthorizedReceivers();

        const pair = new WebSocketPair();
        const [client, server] = Object.values(pair);
        const attachment: RoomAttachment = {
          role: "sender",
          clientId: "sender",
          leaseId,
          expiresAt,
          createdAt,
          lastActivityAt: now,
        };
        this.ctx.acceptWebSocket(server, ["sender"]);
        server.serializeAttachment(attachment);
        await this.scheduleLeaseAlarm(now);
        return { ok: true, client, server };
      });
      if (!claimResult.ok) return claimResult.response;
      const { client, server } = claimResult;

      const receivers = this.getActiveSockets("receiver");
      for (const rx of receivers) {
        const rxAtt = rx.deserializeAttachment() as RoomAttachment | null;
        if (!rxAtt?.clientId) continue;
        try {
          rx.send(JSON.stringify({ type: "room_state", senderOnline: true, clientId: rxAtt.clientId }));
        } catch {
          // Ignore stale receiver
        }
        try {
          server.send(JSON.stringify({ type: "peer_joined", clientId: rxAtt.clientId, receivers: receivers.length }));
        } catch {
          // Ignore send failure on fresh socket
        }
      }
      return new Response(null, { status: 101, webSocket: client });
    }

    const joinResult = await this.ctx.blockConcurrencyWhile(async (): Promise<
      { ok: false; response: Response } | { ok: true; client: WebSocket; clientId: string }
    > => {
      const nextJoinRate = consumeRateWindow(this.receiverJoinRate, now, MAX_RECEIVER_JOINS_PER_MINUTE_ROOM);
      if (!nextJoinRate) {
        return {
          ok: false,
          response: new Response("Room join rate exceeded", { status: 429, headers: SECURITY_HEADERS }),
        };
      }
      const existingReceivers = this.getActiveSockets("receiver");
      if (existingReceivers.length >= MAX_RECEIVERS_PER_ROOM) {
        return {
          ok: false,
          response: new Response("Room receiver capacity reached", { status: 429, headers: SECURITY_HEADERS }),
        };
      }
      this.receiverJoinRate = nextJoinRate;
      this.rxCounter += 1;
      await this.ctx.storage.put({
        rxCounter: this.rxCounter,
        receiverJoinRate: nextJoinRate,
      });
      const clientId = `rx-${this.rxCounter}`;
      const senders = this.getActiveSockets("sender");

      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      const attachment: RoomAttachment = {
        role: "receiver",
        clientId,
        leaseId,
        expiresAt,
        createdAt,
        lastActivityAt: now,
        authorized: false,
      };
      this.ctx.acceptWebSocket(server, ["receiver", clientId]);
      server.serializeAttachment(attachment);
      await this.scheduleLeaseAlarm(now);

      try {
        server.send(JSON.stringify({ type: "room_state", senderOnline: senders.length > 0, clientId }));
      } catch {
        // Ignore
      }
      return { ok: true, client, clientId };
    });
    if (!joinResult.ok) return joinResult.response;

    const receiverCount = this.getActiveSockets("receiver").length;
    for (const s of this.getActiveSockets("sender")) {
      try {
        s.send(JSON.stringify({ type: "peer_joined", clientId: joinResult.clientId, receivers: receiverCount }));
      } catch {
        // Ignore
      }
    }
    return new Response(null, { status: 101, webSocket: joinResult.client });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const oversized = typeof message === "string"
      ? exceedsUtf8ByteLimit(message, MAX_FRAME_BYTES)
      : message.byteLength > MAX_FRAME_BYTES;
    if (oversized) {
      await this.handleDisconnect(ws);
      try {
        ws.close(1009, "Message exceeds 2 MiB relay limit");
      } catch {
        // Ignore
      }
      return;
    }

    const att = ws.deserializeAttachment() as RoomAttachment | null;
    if (!att) return;
    const now = Date.now();
    const createdAt = att.createdAt ?? now;
    const lastActivityAt = att.lastActivityAt ?? now;

    if (this.isSocketExpired(att, now)) {
      await this.handleDisconnect(ws);
      try { ws.close(1000, this.expiryCloseReason(att, now)); } catch { /* Ignore */ }
      return;
    }

    const cached = this.rateCache.get(ws);
    const nextRate = consumeRateWindow(cached?.rate ?? att.rate, now);
    if (!nextRate) {
      await this.handleDisconnect(ws);
      try { ws.close(1008, "Message rate exceeded"); } catch { /* Ignore */ }
      return;
    }

    const unpersistedFrames = (cached?.unpersistedFrames ?? 0) + 1;
    const lastPersistedAt = cached?.lastPersistedAt ?? 0;
    const shouldPersistRate =
      !cached ||
      cached.rate.windowStart !== nextRate.windowStart ||
      unpersistedFrames >= ATTACHMENT_PERSIST_FRAMES ||
      now - lastPersistedAt >= ATTACHMENT_PERSIST_INTERVAL_MS;

    let nextAtt: RoomAttachment = {
      ...att,
      createdAt,
      lastActivityAt,
      rate: nextRate,
    };

    if (nextAtt.role === "sender") {
      const result = await this.handleSenderMessage(ws, nextAtt, message, now);
      if (result === "closed") return;
      if (result === "activity") {
        const updated = await this.applyTransferActivity(ws, nextAtt, now);
        if (!updated) return;
        nextAtt = updated;
      }
    } else {
      const result = await this.handleReceiverMessage(ws, nextAtt, message, now);
      if (result === "closed") return;
      if (result === "auth_updated") {
        ws.serializeAttachment(nextAtt);
        this.rateCache.set(ws, { rate: nextRate, lastPersistedAt: now, unpersistedFrames: 0 });
        return;
      }
      if (result === "activity") {
        const updated = await this.applyTransferActivity(ws, nextAtt, now);
        if (!updated) return;
        nextAtt = updated;
      }
    }

    if (shouldPersistRate || nextAtt.lastActivityAt !== lastActivityAt || nextAtt.expiresAt !== att.expiresAt) {
      ws.serializeAttachment(nextAtt);
      this.rateCache.set(ws, { rate: nextRate, lastPersistedAt: now, unpersistedFrames: 0 });
    } else {
      this.rateCache.set(ws, { rate: nextRate, lastPersistedAt, unpersistedFrames });
    }
  }

  private async applyTransferActivity(
    ws: WebSocket,
    att: RoomAttachment,
    now: number
  ): Promise<RoomAttachment | null> {
    const createdAt = att.createdAt ?? now;
    const maxExpiresAt = createdAt + MAX_LEASE_LIFETIME_MS;
    let nextAtt: RoomAttachment = { ...att, lastActivityAt: now };

    if (nextAtt.expiresAt - now <= LEASE_RENEWAL_THRESHOLD_MS && now < maxExpiresAt) {
      const renewedExpiry = await this.renewAdmissionLease(nextAtt.leaseId);
      if (renewedExpiry === null) {
        await this.handleDisconnect(ws);
        try { ws.close(1011, "Admission lease renewal failed"); } catch { /* Ignore */ }
        return null;
      }
      nextAtt = { ...nextAtt, expiresAt: Math.min(renewedExpiry, maxExpiresAt) };
      ws.serializeAttachment(nextAtt);
      await this.scheduleLeaseAlarm(now);
    } else if (now - (att.lastActivityAt ?? now) >= 30_000) {
      await this.scheduleLeaseAlarm(now);
    }
    return nextAtt;
  }

  async webSocketClose(ws: WebSocket): Promise<void> {
    await this.handleDisconnect(ws);
  }

  async webSocketError(ws: WebSocket): Promise<void> {
    await this.handleDisconnect(ws);
  }

  async alarm(): Promise<void> {
    await this.ctx.blockConcurrencyWhile(async () => {
      const now = Date.now();
      for (const ws of this.ctx.getWebSockets()) {
        const att = ws.deserializeAttachment() as RoomAttachment | null;
        if (!att) continue;
        if (this.isSocketExpired(att, now)) {
          await this.handleDisconnect(ws, false);
          try { ws.close(1000, this.expiryCloseReason(att, now)); } catch { /* Ignore */ }
        }
      }
      if (this.getActiveSockets().length === 0) {
        await this.ctx.storage.deleteAll();
        this.senderTokenHash = null;
        this.rxCounter = 0;
        this.authorizedReceivers.clear();
        this.roomAuthRate = undefined;
        this.receiverJoinRate = undefined;
        this.roomBytesTotal = 0;
        this.roomByteRate = undefined;
        this.roomBytesUnpersisted = 0;
        this.roomBytesLastPersistedAt = 0;
      } else {
        await this.scheduleLeaseAlarm(now);
      }
    });
  }

  private getActiveSockets(tag?: string): WebSocket[] {
    const sockets = tag ? this.ctx.getWebSockets(tag) : this.ctx.getWebSockets();
    return sockets.filter((ws) => ws.deserializeAttachment() !== null);
  }

  private isSocketExpired(att: RoomAttachment, now: number): boolean {
    if (isLeaseExpired(att.expiresAt, now)) return true;
    const createdAt = att.createdAt ?? now;
    if (now - createdAt >= MAX_LEASE_LIFETIME_MS) return true;
    const lastActivityAt = att.lastActivityAt ?? createdAt;
    if (now - lastActivityAt >= IDLE_TIMEOUT_MS) return true;
    if (att.role === "receiver" && !this.authorizedReceivers.has(att.clientId)) {
      if (now - createdAt >= UNAUTH_RECEIVER_IDLE_TIMEOUT_MS) return true;
    }
    return false;
  }

  private expiryCloseReason(att: RoomAttachment, now: number): string {
    const createdAt = att.createdAt ?? now;
    const lastActivityAt = att.lastActivityAt ?? createdAt;
    if (att.role === "receiver" && !this.authorizedReceivers.has(att.clientId) && now - createdAt >= UNAUTH_RECEIVER_IDLE_TIMEOUT_MS) {
      return "Unauthenticated receiver timeout";
    }
    if (now - lastActivityAt >= IDLE_TIMEOUT_MS) {
      return "Idle timeout";
    }
    return "Lease expired";
  }

  private nextSocketExpiry(att: RoomAttachment, now: number): number | null {
    const createdAt = att.createdAt ?? now;
    const lastActivityAt = att.lastActivityAt ?? createdAt;
    const candidates = [
      att.expiresAt,
      createdAt + MAX_LEASE_LIFETIME_MS,
      lastActivityAt + IDLE_TIMEOUT_MS,
    ];
    if (att.role === "receiver" && !this.authorizedReceivers.has(att.clientId)) {
      candidates.push(createdAt + UNAUTH_RECEIVER_IDLE_TIMEOUT_MS);
    }
    const future = candidates.filter((ts) => typeof ts === "number" && ts > now);
    if (future.length === 0) return null;
    return Math.min(...future);
  }

  private async scheduleLeaseAlarm(now = Date.now()): Promise<void> {
    const nextExpiry = this.getActiveSockets()
      .map((ws) => {
        const att = ws.deserializeAttachment() as RoomAttachment | null;
        return att ? this.nextSocketExpiry(att, now) : null;
      })
      .filter((ts): ts is number => ts !== null)
      .sort((a, b) => a - b)[0];
    if (nextExpiry !== undefined) {
      await this.ctx.storage.setAlarm(nextExpiry);
    }
  }

  private async releaseAdmissionLease(leaseId: string): Promise<void> {
    try {
      await this.env.RELAY_ADMISSION.get(this.env.RELAY_ADMISSION.idFromName("global")).fetch(new Request("https://relay.invalid/admission", {
        method: "DELETE",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ leaseId }),
      }));
    } catch {
      // Best-effort release; admission lease expires via alarm if unreachable.
    }
  }

  private async renewAdmissionLease(leaseId: string): Promise<number | null> {
    try {
      const admission = this.env.RELAY_ADMISSION.get(this.env.RELAY_ADMISSION.idFromName("global"));
      const response = await admission.fetch(new Request("https://relay.invalid/admission", {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ leaseId }),
      }));
      if (!response.ok) return null;
      const expiresAt = (await response.json<{ expiresAt?: unknown }>()).expiresAt;
      return isUsableLeaseExpiry(expiresAt) ? expiresAt : null;
    } catch {
      return null;
    }
  }

  private resetAuthorizedReceivers(): void {
    this.authorizedReceivers.clear();
    for (const rx of this.ctx.getWebSockets("receiver")) {
      const rxAtt = rx.deserializeAttachment() as RoomAttachment | null;
      if (rxAtt?.authorized) {
        rx.serializeAttachment({ ...rxAtt, authorized: false });
      }
    }
  }

  private markReceiverAuthorized(clientId: string): boolean {
    if (!RECEIVER_CLIENT_ID_RE.test(clientId)) return false;
    let found = false;
    for (const rx of this.ctx.getWebSockets(clientId)) {
      const rxAtt = rx.deserializeAttachment() as RoomAttachment | null;
      if (rxAtt && rxAtt.role === "receiver") {
        found = true;
        if (!rxAtt.authorized) {
          rx.serializeAttachment({ ...rxAtt, authorized: true });
        }
      }
    }
    if (found) this.authorizedReceivers.add(clientId);
    return found;
  }

  private async consumeRoomBytes(ws: WebSocket, byteCount: number, now: number): Promise<boolean> {
    if (this.roomBytesTotal + byteCount > MAX_ROOM_BYTES_TOTAL) {
      await this.handleDisconnect(ws);
      try { ws.close(1008, "Room byte quota exceeded"); } catch { /* Ignore */ }
      return false;
    }
    const nextByteRate = consumeWeightedRateWindow(this.roomByteRate, byteCount, now, MAX_ROOM_BYTES_PER_MINUTE);
    if (!nextByteRate) {
      await this.handleDisconnect(ws);
      try { ws.close(1008, "Room bandwidth limit exceeded"); } catch { /* Ignore */ }
      return false;
    }
    this.roomBytesTotal += byteCount;
    this.roomByteRate = nextByteRate;
    this.roomBytesUnpersisted += byteCount;
    if (
      this.roomBytesUnpersisted >= 16 * 1024 * 1024 ||
      now - this.roomBytesLastPersistedAt >= ATTACHMENT_PERSIST_INTERVAL_MS
    ) {
      this.roomBytesUnpersisted = 0;
      this.roomBytesLastPersistedAt = now;
      await this.ctx.storage.put({
        roomBytesTotal: this.roomBytesTotal,
        roomByteRate: this.roomByteRate,
      });
    }
    return true;
  }

  private async handleSenderMessage(
    ws: WebSocket,
    _att: RoomAttachment,
    message: string | ArrayBuffer,
    now: number
  ): Promise<"ping" | "dropped" | "activity" | "closed"> {
    if (typeof message === "string") {
      if (message === '{"type":"ping"}') {
        try {
          ws.send('{"type":"pong"}');
        } catch {
          // Ignore
        }
        return "ping";
      }

      if (exceedsJsonDepth(message, MAX_JSON_DEPTH)) {
        await this.handleDisconnect(ws);
        try { ws.close(1008, "JSON nesting too deep"); } catch { /* Ignore */ }
        return "closed";
      }

      let targetClientId: string | undefined;
      let isManifest = false;
      try {
        const parsed: unknown = JSON.parse(message);
        if (!isPlainObject(parsed)) {
          return "dropped";
        }
        if (parsed.type === "ping") {
          try {
            ws.send('{"type":"pong"}');
          } catch {
            // Ignore
          }
          return "ping";
        }
        if (parsed.to !== undefined) {
          if (typeof parsed.to !== "string" || !RECEIVER_CLIENT_ID_RE.test(parsed.to)) {
            return "dropped";
          }
          targetClientId = parsed.to;
        }
        if (parsed.type === "manifest_enc" && targetClientId) {
          isManifest = true;
        }
      } catch {
        return "dropped";
      }

      const targets = targetClientId
        ? this.getActiveSockets(targetClientId).filter((rx) => {
            const rxAtt = rx.deserializeAttachment() as RoomAttachment | null;
            return rxAtt?.role === "receiver";
          })
        : this.getActiveSockets("receiver");

      if (targets.length === 0) {
        return "dropped";
      }

      const encodedBytes = textEncoder.encode(message).byteLength;
      if (!(await this.consumeRoomBytes(ws, encodedBytes * targets.length, now))) {
        return "closed";
      }

      if (isManifest && targetClientId) {
        if (!this.markReceiverAuthorized(targetClientId)) {
          return "dropped";
        }
      }

      for (const rx of targets) {
        try {
          rx.send(message);
        } catch {
          // Ignore dropped receiver
        }
      }
      return isManifest ? "activity" : "dropped";
    }

    if (message.byteLength > MAX_SENDER_BINARY_BYTES) {
      await this.handleDisconnect(ws);
      try {
        ws.close(1009, "Binary frame exceeds 1 MiB limit");
      } catch {
        // Ignore
      }
      return "closed";
    }

    const authorizedTargets = this.getActiveSockets("receiver").filter((rx) => {
      const rxAtt = rx.deserializeAttachment() as RoomAttachment | null;
      return Boolean(rxAtt?.clientId && this.authorizedReceivers.has(rxAtt.clientId));
    });
    if (authorizedTargets.length === 0) {
      return "dropped";
    }

    if (!(await this.consumeRoomBytes(ws, message.byteLength * authorizedTargets.length, now))) {
      return "closed";
    }

    for (const rx of authorizedTargets) {
      try {
        rx.send(message);
      } catch {
        // Ignore dropped receiver
      }
    }
    return "activity";
  }

  private async handleReceiverMessage(
    ws: WebSocket,
    att: RoomAttachment,
    message: string | ArrayBuffer,
    now: number
  ): Promise<"ping" | "dropped" | "auth_updated" | "activity" | "closed"> {
    if (typeof message !== "string") {
      return "dropped";
    }
    if (exceedsUtf8ByteLimit(message, MAX_RECEIVER_TEXT_BYTES)) {
      await this.handleDisconnect(ws);
      try {
        ws.close(1009, "Receiver message exceeds 4 KiB limit");
      } catch {
        // Ignore
      }
      return "closed";
    }
    if (exceedsJsonDepth(message, MAX_JSON_DEPTH)) {
      await this.handleDisconnect(ws);
      try {
        ws.close(1008, "JSON nesting too deep");
      } catch {
        // Ignore
      }
      return "closed";
    }

    let parsed: unknown;
    try {
      parsed = JSON.parse(message);
    } catch {
      return "dropped";
    }
    if (!isPlainObject(parsed) || typeof parsed.type !== "string") {
      return "dropped";
    }

    let outboundObj: Record<string, unknown> | null = null;
    let outcome: "ping" | "dropped" | "auth_updated" | "activity" = "dropped";

    switch (parsed.type) {
      case "ping":
        try {
          ws.send('{"type":"pong"}');
        } catch {
          // Ignore
        }
        return "ping";
      case "hello":
      case "auth": {
        const nextSocketAuth = consumeRateWindow(att.authRate, now, MAX_AUTH_MESSAGES_PER_MINUTE_SOCKET);
        const nextRoomAuth = consumeRateWindow(this.roomAuthRate, now, MAX_AUTH_MESSAGES_PER_MINUTE_ROOM);
        if (!nextSocketAuth || !nextRoomAuth) {
          await this.handleDisconnect(ws);
          try {
            ws.close(1008, "Auth rate exceeded");
          } catch {
            // Ignore
          }
          return "closed";
        }
        att.authRate = nextSocketAuth;
        this.roomAuthRate = nextRoomAuth;
        await this.ctx.storage.put("roomAuthRate", nextRoomAuth);
        if (parsed.type === "hello") {
          outboundObj = { from: att.clientId, type: "hello" };
        } else {
          if (!isNonEmptyBoundedString(parsed.nonce, 1, 128) || !isNonEmptyBoundedString(parsed.proof, 1, 128)) {
            return "auth_updated";
          }
          outboundObj = {
            from: att.clientId,
            type: "auth",
            nonce: parsed.nonce,
            proof: parsed.proof,
          };
        }
        outcome = "auth_updated";
        break;
      }
      case "pull":
        if (!this.authorizedReceivers.has(att.clientId)) return "dropped";
        if (
          !isSafeIntRange(parsed.fileIndex, 0, Number.MAX_SAFE_INTEGER) ||
          !isSafeIntRange(parsed.startChunk, 0, Number.MAX_SAFE_INTEGER) ||
          !isSafeIntRange(parsed.count, 1, 64)
        ) {
          return "dropped";
        }
        outboundObj = {
          from: att.clientId,
          type: "pull",
          fileIndex: parsed.fileIndex,
          startChunk: parsed.startChunk,
          count: parsed.count,
        };
        outcome = "activity";
        break;
      case "file_done":
        if (!this.authorizedReceivers.has(att.clientId)) return "dropped";
        if (!isSafeIntRange(parsed.fileIndex, 0, Number.MAX_SAFE_INTEGER)) {
          return "dropped";
        }
        outboundObj = {
          from: att.clientId,
          type: "file_done",
          fileIndex: parsed.fileIndex,
        };
        outcome = "activity";
        break;
      case "file_cancel":
        if (!this.authorizedReceivers.has(att.clientId)) return "dropped";
        if (!isSafeIntRange(parsed.fileIndex, 0, Number.MAX_SAFE_INTEGER)) {
          return "dropped";
        }
        outboundObj = {
          from: att.clientId,
          type: "file_cancel",
          fileIndex: parsed.fileIndex,
        };
        outcome = "activity";
        break;
      default:
        return "dropped";
    }

    const outbound = JSON.stringify(outboundObj);
    for (const s of this.getActiveSockets("sender")) {
      try {
        s.send(outbound);
      } catch {
        // Ignore dropped sender
      }
    }
    return outcome;
  }

  private async handleDisconnect(ws: WebSocket, scheduleCleanup = true): Promise<void> {
    const att = ws.deserializeAttachment() as RoomAttachment | null;
    if (!att) return;
    // Detach immediately before any await so concurrent close/error/alarm calls are idempotent.
    ws.serializeAttachment(null);
    this.rateCache.delete(ws);
    await this.releaseAdmissionLease(att.leaseId);
    if (att.role === "sender") {
      const remainingSenders = this.getActiveSockets("sender").filter((s) => {
        if (s === ws) return false;
        const sAtt = s.deserializeAttachment() as RoomAttachment | null;
        return sAtt?.role === "sender";
      });
      if (remainingSenders.length === 0) {
        this.resetAuthorizedReceivers();
        for (const rx of this.getActiveSockets("receiver")) {
          try {
            rx.send(JSON.stringify({ type: "sender_left" }));
          } catch {
            // Ignore
          }
        }
      }
    } else if (att.role === "receiver") {
      this.authorizedReceivers.delete(att.clientId);
      for (const s of this.getActiveSockets("sender")) {
        try {
          s.send(JSON.stringify({ type: "peer_left", clientId: att.clientId }));
        } catch {
          // Ignore
        }
      }
    }
    if (scheduleCleanup && this.getActiveSockets().length === 0) {
      try {
        await this.ctx.storage.setAlarm(Date.now() + EMPTY_ROOM_CLEANUP_ALARM_MS);
      } catch {
        // Ignore alarm scheduling failure during teardown
      }
    }
  }
}
