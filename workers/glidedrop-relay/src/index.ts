import { DurableObject } from "cloudflare:workers";
import {
  AdmissionPolicy,
  consumeRateWindow,
  emptyAdmissionState,
  isLeaseExpired,
  isUsableLeaseExpiry,
  nextLeaseExpiry,
  type AdmissionRequest,
  type AdmissionState,
  type RateWindowState,
} from "./admission-policy";

export interface Env {
  RELAY_ROOM: DurableObjectNamespace<RelayRoom>;
  RELAY_ADMISSION: DurableObjectNamespace<RelayAdmission>;
}

const ROOM_ID_RE = /^[a-fA-F0-9]{16,64}$/;
const TOKEN_RE = /^[a-fA-F0-9]{16,128}$/;
const MAX_FRAME_BYTES = 2 * 1024 * 1024; // 2 MiB safety ceiling per WS message
const MAX_SENDER_BINARY_BYTES = 1024 * 1024; // 1 MiB cap for encrypted chunk frames
const MAX_RECEIVER_TEXT_BYTES = 4096;
const LEASE_RENEWAL_THRESHOLD_MS = 5 * 60 * 1000;
const MAX_RECEIVERS_PER_ROOM = 8;
const ADMISSION_PATH = "/admission";

const textEncoder = new TextEncoder();

interface RoomAttachment {
  role: "sender" | "receiver";
  clientId: string;
  leaseId: string;
  expiresAt: number;
  authorized?: boolean;
  rate?: RateWindowState;
}

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
  "X-Content-Type-Options": "nosniff",
  "Cache-Control": "no-store",
};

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
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    if (url.pathname === "/health" || url.pathname === "/") {
      return Response.json(
        { ok: true, service: "glidedrop-relay", mode: "blind-e2ee-ws", maxFrameBytes: MAX_FRAME_BYTES },
        { status: 200, headers: CORS_HEADERS }
      );
    }

    const match = url.pathname.match(/^\/ws\/([a-fA-F0-9]{16,64})$/);
    if (!match) {
      return new Response("Invalid room path", { status: 400, headers: CORS_HEADERS });
    }

    const roomId = match[1].toLowerCase();
    if (!ROOM_ID_RE.test(roomId)) {
      return new Response("Invalid room ID", { status: 400, headers: CORS_HEADERS });
    }

    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return new Response("Expected WebSocket Upgrade", { status: 426, headers: CORS_HEADERS });
    }

    const role = url.searchParams.get("role");
    if (role !== "sender" && role !== "receiver") {
      return new Response("Missing or invalid role", { status: 400, headers: CORS_HEADERS });
    }

    // Cloudflare must be the only ingress: CF-Connecting-IP is edge-supplied there,
    // but a directly reachable Worker origin could forge it and evade per-source caps.
    const sourceAddress = request.headers.get("CF-Connecting-IP")?.trim();
    if (!sourceAddress) {
      return new Response("Missing source address", { status: 400, headers: CORS_HEADERS });
    }
    const leaseId = crypto.randomUUID();
    const admission = env.RELAY_ADMISSION.get(env.RELAY_ADMISSION.idFromName("global"));
    const admissionResponse = await admission.fetch(new Request(new URL(ADMISSION_PATH, request.url), {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ leaseId, roomId, role, sourceAddress }),
    }));
    if (!admissionResponse.ok) return new Response(await admissionResponse.text(), { status: admissionResponse.status, headers: CORS_HEADERS });

    let expiresAt: unknown;
    try {
      expiresAt = (await admissionResponse.json<{ expiresAt?: unknown }>()).expiresAt;
    } catch {
      await releaseAdmission(env, request, leaseId);
      return new Response("Invalid admission response", { status: 502, headers: CORS_HEADERS });
    }
    if (!isUsableLeaseExpiry(expiresAt)) {
      await releaseAdmission(env, request, leaseId);
      return new Response("Invalid admission expiry", { status: 502, headers: CORS_HEADERS });
    }

    const roomUrl = new URL(request.url);
    roomUrl.searchParams.set("lease", leaseId);
    roomUrl.searchParams.set("expiresAt", String(expiresAt));
    const stub = env.RELAY_ROOM.get(env.RELAY_ROOM.idFromName(roomId));
    try {
      const roomResponse = await stub.fetch(new Request(roomUrl, request));
      if (roomResponse.status !== 101) await releaseAdmission(env, request, leaseId);
      return roomResponse;
    } catch {
      await releaseAdmission(env, request, leaseId);
      return new Response("Room dispatch failed", { status: 502, headers: CORS_HEADERS });
    }
  },
};

/**
 * Admission-only Durable Object. It never accepts or forwards payload frames.
 */
export class RelayAdmission extends DurableObject<Env> {
  private readonly policy = new AdmissionPolicy();

  async fetch(request: Request): Promise<Response> {
    if (request.method !== "POST" && request.method !== "DELETE" && request.method !== "PATCH") {
      return new Response("Method not allowed", { status: 405 });
    }
    let body: Partial<AdmissionRequest>;
    try {
      body = await request.json<Partial<AdmissionRequest>>();
    } catch {
      return new Response("Malformed admission", { status: 400 });
    }
    if (typeof body.leaseId !== "string") return new Response("Malformed admission", { status: 400 });

    if (request.method === "DELETE") {
      await this.ctx.storage.transaction(async (txn) => {
        const state = (await txn.get<AdmissionState>("state")) ?? emptyAdmissionState();
        this.policy.release(state, body.leaseId!);
        await txn.put("state", state);
      });
      return Response.json({ ok: true });
    }

    if (request.method === "PATCH") {
      const result = await this.ctx.storage.transaction(async (txn) => {
        const state = (await txn.get<AdmissionState>("state")) ?? emptyAdmissionState();
        const lease = this.policy.renew(state, body.leaseId!);
        await txn.put("state", state);
        const nextExpiry = nextLeaseExpiry(state);
        if (nextExpiry !== undefined) await txn.setAlarm(nextExpiry);
        return { lease };
      });
      if (!result.lease) return new Response("Admission lease expired", { status: 410 });
      return Response.json({ expiresAt: result.lease.expiresAt });
    }

    if (typeof body.roomId !== "string" || typeof body.role !== "string" || typeof body.sourceAddress !== "string") {
      return new Response("Malformed admission", { status: 400 });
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
      return Response.json({ leaseId: result.lease.leaseId, expiresAt: result.lease.expiresAt });
    } catch (error) {
      const message = error instanceof Error ? error.message : "Admission rejected";
      const status = message.includes("capacity") ? 429 : 400;
      return new Response(message, { status });
    }
  }

  async alarm(): Promise<void> {
    await this.ctx.storage.transaction(async (txn) => {
      const state = (await txn.get<AdmissionState>("state")) ?? emptyAdmissionState();
      this.policy.expire(state);
      await txn.put("state", state);
      const nextExpiry = nextLeaseExpiry(state);
      if (nextExpiry !== undefined) await txn.setAlarm(nextExpiry);
    });
  }
}

/**
 * Hibernatable SQLite-backed Durable Object room pairing one sender socket
 * with browser receiver sockets while blindly forwarding encrypted frames.
 */
export class RelayRoom extends DurableObject<Env> {
  private senderToken: string | null = null;
  private rxCounter = 0;
  private authorizedReceivers = new Set<string>();

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.ctx.blockConcurrencyWhile(async () => {
      this.senderToken = (await this.ctx.storage.get<string>("senderToken")) ?? null;
      this.rxCounter = (await this.ctx.storage.get<number>("rxCounter")) ?? 0;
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
    if (!leaseId) return new Response("Missing admission lease", { status: 400, headers: CORS_HEADERS });
    const expiresAtValue = url.searchParams.get("expiresAt");
    const expiresAt = expiresAtValue === null || !/^\d+$/.test(expiresAtValue) ? NaN : Number(expiresAtValue);
    if (!isUsableLeaseExpiry(expiresAt)) {
      return new Response("Missing or expired admission lease", { status: 400, headers: CORS_HEADERS });
    }
    const role = url.searchParams.get("role");

    if (role !== "sender" && role !== "receiver") {
      return new Response("Missing or invalid role", { status: 400, headers: CORS_HEADERS });
    }

    if (role === "sender") {
      const token = url.searchParams.get("token")?.trim().toLowerCase() ?? "";
      if (!TOKEN_RE.test(token)) {
        return new Response("Missing or invalid sender token", { status: 401, headers: CORS_HEADERS });
      }
      if (this.senderToken && this.senderToken !== token) {
        return new Response("Room already claimed by another sender", { status: 403, headers: CORS_HEADERS });
      }
      this.senderToken = token;
      await this.ctx.storage.put("senderToken", token);

      // Replace previous stale sender socket if reconnecting with same secret.
      // Detach and release its lease BEFORE closing so a delayed webSocketClose(old)
      // cannot leak the lease or emit sender_left for the newly connected sender.
      for (const old of this.ctx.getWebSockets("sender")) {
        const oldAtt = old.deserializeAttachment() as RoomAttachment | null;
        old.serializeAttachment(null);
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
      const attachment: RoomAttachment = { role: "sender", clientId: "sender", leaseId, expiresAt };
      this.ctx.acceptWebSocket(server, ["sender"]);
      server.serializeAttachment(attachment);
      await this.scheduleLeaseAlarm();

      const receivers = this.ctx.getWebSockets("receiver");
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

    const existingReceivers = this.ctx.getWebSockets("receiver");
    if (existingReceivers.length >= MAX_RECEIVERS_PER_ROOM) {
      return new Response("Room receiver capacity reached", { status: 429, headers: CORS_HEADERS });
    }
    const senders = this.ctx.getWebSockets("sender");
    this.rxCounter += 1;
    await this.ctx.storage.put("rxCounter", this.rxCounter);
    const clientId = `rx-${this.rxCounter}`;

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    const attachment: RoomAttachment = { role: "receiver", clientId, leaseId, expiresAt, authorized: false };
    this.ctx.acceptWebSocket(server, ["receiver", clientId]);
    server.serializeAttachment(attachment);
    await this.scheduleLeaseAlarm();

    try {
      server.send(JSON.stringify({ type: "room_state", senderOnline: senders.length > 0, clientId }));
    } catch {
      // Ignore
    }
    for (const s of senders) {
      try {
        s.send(JSON.stringify({ type: "peer_joined", clientId, receivers: this.ctx.getWebSockets("receiver").length }));
      } catch {
        // Ignore
      }
    }
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws: WebSocket, message: string | ArrayBuffer): Promise<void> {
    const byteLen = typeof message === "string" ? textEncoder.encode(message).byteLength : message.byteLength;
    if (byteLen > MAX_FRAME_BYTES) {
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
    if (isLeaseExpired(att.expiresAt)) {
      await this.handleDisconnect(ws);
      try { ws.close(1000, "Lease expired"); } catch { /* Ignore */ }
      return;
    }
    const nextRate = consumeRateWindow(att.rate);
    if (!nextRate) {
      await this.handleDisconnect(ws);
      try { ws.close(1008, "Message rate exceeded"); } catch { /* Ignore */ }
      return;
    }
    let nextAtt: RoomAttachment = { ...att, rate: nextRate };
    if (nextAtt.expiresAt - Date.now() <= LEASE_RENEWAL_THRESHOLD_MS) {
      const expiresAt = await this.renewAdmissionLease(nextAtt.leaseId);
      if (expiresAt === null) {
        await this.handleDisconnect(ws);
        try { ws.close(1011, "Admission lease renewal failed"); } catch { /* Ignore */ }
        return;
      }
      nextAtt = { ...nextAtt, expiresAt };
      ws.serializeAttachment(nextAtt);
      await this.scheduleLeaseAlarm();
    } else {
      ws.serializeAttachment(nextAtt);
    }
    if (nextAtt.role === "sender") {
      this.handleSenderMessage(ws, message);
      return;
    }

    this.handleReceiverMessage(ws, nextAtt, message, byteLen);
  }

  async webSocketClose(ws: WebSocket): Promise<void> {
    await this.handleDisconnect(ws);
  }

  async webSocketError(ws: WebSocket): Promise<void> {
    await this.handleDisconnect(ws);
  }

  async alarm(): Promise<void> {
    const now = Date.now();
    for (const ws of this.ctx.getWebSockets()) {
      const att = ws.deserializeAttachment() as RoomAttachment | null;
      if (att?.expiresAt !== undefined && att.expiresAt <= now) {
        await this.handleDisconnect(ws);
        try { ws.close(1000, "Lease expired"); } catch { /* Ignore */ }
      }
    }
    if (this.ctx.getWebSockets().length === 0) {
      await this.ctx.storage.deleteAll();
      this.senderToken = null;
      this.rxCounter = 0;
      this.authorizedReceivers.clear();
    } else {
      await this.scheduleLeaseAlarm(now);
    }
  }

  private async scheduleLeaseAlarm(now = Date.now()): Promise<void> {
    const nextExpiry = this.ctx.getWebSockets()
      .map((ws) => (ws.deserializeAttachment() as RoomAttachment | null)?.expiresAt)
      .filter((expiresAt): expiresAt is number => typeof expiresAt === "number" && expiresAt > now)
      .sort((a, b) => a - b)[0];
    if (nextExpiry) await this.ctx.storage.setAlarm(nextExpiry);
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

  private markReceiverAuthorized(clientId: string): void {
    this.authorizedReceivers.add(clientId);
    for (const rx of this.ctx.getWebSockets(clientId)) {
      const rxAtt = rx.deserializeAttachment() as RoomAttachment | null;
      if (rxAtt && rxAtt.role === "receiver" && !rxAtt.authorized) {
        rx.serializeAttachment({ ...rxAtt, authorized: true });
      }
    }
  }

  private handleSenderMessage(ws: WebSocket, message: string | ArrayBuffer): void {
    if (typeof message === "string") {
      if (message === '{"type":"ping"}') {
        try {
          ws.send('{"type":"pong"}');
        } catch {
          // Ignore
        }
        return;
      }

      let targetClientId: string | undefined;
      try {
        const parsed: unknown = JSON.parse(message);
        if (isPlainObject(parsed)) {
          if (typeof parsed.to === "string" && parsed.to.length > 0) {
            targetClientId = parsed.to;
          }
          if (parsed.type === "manifest_enc" && typeof parsed.to === "string" && parsed.to.length > 0) {
            this.markReceiverAuthorized(parsed.to);
          }
        }
      } catch {
        // Forward non-JSON text untouched from authenticated sender
      }

      const targets = targetClientId
        ? this.ctx.getWebSockets(targetClientId)
        : this.ctx.getWebSockets("receiver");
      for (const rx of targets) {
        try {
          rx.send(message);
        } catch {
          // Ignore dropped receiver
        }
      }
      return;
    }

    if (message.byteLength > MAX_SENDER_BINARY_BYTES) {
      return;
    }

    for (const rx of this.ctx.getWebSockets("receiver")) {
      const rxAtt = rx.deserializeAttachment() as RoomAttachment | null;
      if (!rxAtt?.clientId || !this.authorizedReceivers.has(rxAtt.clientId)) continue;
      try {
        rx.send(message);
      } catch {
        // Ignore dropped receiver
      }
    }
  }

  private handleReceiverMessage(
    ws: WebSocket,
    att: RoomAttachment,
    message: string | ArrayBuffer,
    byteLen: number
  ): void {
    if (typeof message !== "string" || byteLen > MAX_RECEIVER_TEXT_BYTES) {
      return;
    }

    let parsed: unknown;
    try {
      parsed = JSON.parse(message);
    } catch {
      return;
    }
    if (!isPlainObject(parsed) || typeof parsed.type !== "string") {
      return;
    }

    let outboundObj: Record<string, unknown> | null = null;
    switch (parsed.type) {
      case "ping":
        try {
          ws.send('{"type":"pong"}');
        } catch {
          // Ignore
        }
        return;
      case "hello":
        outboundObj = { from: att.clientId, type: "hello" };
        break;
      case "auth":
        if (!isNonEmptyBoundedString(parsed.nonce, 1, 128) || !isNonEmptyBoundedString(parsed.proof, 1, 128)) {
          return;
        }
        outboundObj = {
          from: att.clientId,
          type: "auth",
          nonce: parsed.nonce,
          proof: parsed.proof,
        };
        break;
      case "pull":
        if (!this.authorizedReceivers.has(att.clientId)) return;
        if (
          !isSafeIntRange(parsed.fileIndex, 0, Number.MAX_SAFE_INTEGER) ||
          !isSafeIntRange(parsed.startChunk, 0, Number.MAX_SAFE_INTEGER) ||
          !isSafeIntRange(parsed.count, 1, 64)
        ) {
          return;
        }
        outboundObj = {
          from: att.clientId,
          type: "pull",
          fileIndex: parsed.fileIndex,
          startChunk: parsed.startChunk,
          count: parsed.count,
        };
        break;
      case "file_done":
        if (!this.authorizedReceivers.has(att.clientId)) return;
        if (!isSafeIntRange(parsed.fileIndex, 0, Number.MAX_SAFE_INTEGER)) {
          return;
        }
        outboundObj = {
          from: att.clientId,
          type: "file_done",
          fileIndex: parsed.fileIndex,
        };
        break;
      default:
        return;
    }

    const outbound = JSON.stringify(outboundObj);
    for (const s of this.ctx.getWebSockets("sender")) {
      try {
        s.send(outbound);
      } catch {
        // Ignore dropped sender
      }
    }
  }

  private async handleDisconnect(ws: WebSocket): Promise<void> {
    const att = ws.deserializeAttachment() as RoomAttachment | null;
    if (!att) return;
    // Detach immediately before any await so concurrent close/error/alarm calls are idempotent.
    ws.serializeAttachment(null);
    await this.releaseAdmissionLease(att.leaseId);
    if (att.role === "sender") {
      const remainingSenders = this.ctx.getWebSockets("sender").filter((s) => {
        if (s === ws) return false;
        const sAtt = s.deserializeAttachment() as RoomAttachment | null;
        return sAtt?.role === "sender";
      });
      if (remainingSenders.length === 0) {
        this.resetAuthorizedReceivers();
        for (const rx of this.ctx.getWebSockets("receiver")) {
          try {
            rx.send(JSON.stringify({ type: "sender_left" }));
          } catch {
            // Ignore
          }
        }
      }
    } else if (att.role === "receiver") {
      this.authorizedReceivers.delete(att.clientId);
      for (const s of this.ctx.getWebSockets("sender")) {
        try {
          s.send(JSON.stringify({ type: "peer_left", clientId: att.clientId }));
        } catch {
          // Ignore
        }
      }
    }
  }
}
