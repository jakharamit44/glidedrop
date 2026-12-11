import { DurableObject } from "cloudflare:workers";

export interface Env {
  RELAY_ROOM: DurableObjectNamespace<RelayRoom>;
}

const ROOM_ID_RE = /^[a-fA-F0-9]{16,64}$/;
const TOKEN_RE = /^[a-fA-F0-9]{16,128}$/;
const MAX_FRAME_BYTES = 2 * 1024 * 1024; // 2 MiB safety ceiling per WS message
const ROOM_IDLE_TTL_MS = 30 * 60 * 1000;
const MAX_RECEIVERS_PER_ROOM = 8;

interface RoomAttachment {
  role: "sender" | "receiver";
  clientId: string;
}

const CORS_HEADERS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
};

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

    const stub = env.RELAY_ROOM.get(env.RELAY_ROOM.idFromName(roomId));
    return stub.fetch(request);
  },
};

/**
 * Hibernatable SQLite-backed Durable Object room pairing one sender socket
 * with browser receiver sockets while blindly forwarding encrypted frames.
 */
export class RelayRoom extends DurableObject<Env> {
  private senderToken: string | null = null;
  private rxCounter = 0;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.ctx.blockConcurrencyWhile(async () => {
      this.senderToken = (await this.ctx.storage.get<string>("senderToken")) ?? null;
      this.rxCounter = (await this.ctx.storage.get<number>("rxCounter")) ?? 0;
    });
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const role = url.searchParams.get("role");

    if (role !== "sender" && role !== "receiver") {
      return new Response("Missing or invalid role", { status: 400 });
    }

    if (role === "sender") {
      const token = url.searchParams.get("token")?.trim().toLowerCase() ?? "";
      if (!TOKEN_RE.test(token)) {
        return new Response("Missing or invalid sender token", { status: 401 });
      }
      if (this.senderToken && this.senderToken !== token) {
        return new Response("Room already claimed by another sender", { status: 403 });
      }
      this.senderToken = token;
      await this.ctx.storage.put("senderToken", token);

      // Replace previous stale sender socket if reconnecting with same secret.
      for (const old of this.ctx.getWebSockets("sender")) {
        try {
          old.close(1000, "Sender reconnected");
        } catch {
          // Ignore closed socket
        }
      }

      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      const attachment: RoomAttachment = { role: "sender", clientId: "sender" };
      this.ctx.acceptWebSocket(server, ["sender"]);
      server.serializeAttachment(attachment);
      await this.ctx.storage.setAlarm(Date.now() + ROOM_IDLE_TTL_MS);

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

    // role === "receiver"
    const existingReceivers = this.ctx.getWebSockets("receiver");
    if (existingReceivers.length >= MAX_RECEIVERS_PER_ROOM) {
      return new Response("Room receiver capacity reached", { status: 429 });
    }
    const senders = this.ctx.getWebSockets("sender");
    this.rxCounter += 1;
    await this.ctx.storage.put("rxCounter", this.rxCounter);
    const clientId = `rx-${this.rxCounter}`;

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    const attachment: RoomAttachment = { role: "receiver", clientId };
    this.ctx.acceptWebSocket(server, ["receiver", clientId]);
    server.serializeAttachment(attachment);
    await this.ctx.storage.setAlarm(Date.now() + ROOM_IDLE_TTL_MS);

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
    const byteLen = typeof message === "string" ? message.length * 2 : message.byteLength;
    if (byteLen > MAX_FRAME_BYTES) {
      try {
        ws.close(1009, "Message exceeds 2 MiB relay limit");
      } catch {
        // Ignore
      }
      return;
    }

    await this.ctx.storage.setAlarm(Date.now() + ROOM_IDLE_TTL_MS);
    const att = ws.deserializeAttachment() as RoomAttachment | null;
    if (!att) return;

    if (typeof message === "string") {
      if (message === "{\"type\":\"ping\"}") {
        try {
          ws.send("{\"type\":\"pong\"}");
        } catch {
          // Ignore
        }
        return;
      }
    }

    if (att.role === "sender") {
      if (typeof message === "string") {
        let targetClientId: string | undefined;
        try {
          const parsed = JSON.parse(message) as { to?: string };
          if (typeof parsed.to === "string" && parsed.to.length > 0) {
            targetClientId = parsed.to;
          }
        } catch {
          // Forward non-JSON text untouched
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
      } else {
        // Binary frames carry [4B clientTag? No: encrypted chunk streamed to active receivers]
        for (const rx of this.ctx.getWebSockets("receiver")) {
          try {
            rx.send(message);
          } catch {
            // Ignore dropped receiver
          }
        }
      }
      return;
    }

    // Forward receiver control messages tagged with clientId to sender.
    if (typeof message === "string") {
      let outbound = message;
      try {
        const parsed = JSON.parse(message) as Record<string, unknown>;
        parsed.from = att.clientId;
        outbound = JSON.stringify(parsed);
      } catch {
        // Leave non-JSON untouched
      }
      for (const s of this.ctx.getWebSockets("sender")) {
        try {
          s.send(outbound);
        } catch {
          // Ignore dropped sender
        }
      }
    } else {
      for (const s of this.ctx.getWebSockets("sender")) {
        try {
          s.send(message);
        } catch {
          // Ignore
        }
      }
    }
  }

  async webSocketClose(ws: WebSocket): Promise<void> {
    const att = ws.deserializeAttachment() as RoomAttachment | null;
    if (att?.role === "sender") {
      for (const rx of this.ctx.getWebSockets("receiver")) {
        try {
          rx.send(JSON.stringify({ type: "sender_left" }));
        } catch {
          // Ignore
        }
      }
    } else if (att?.role === "receiver") {
      for (const s of this.ctx.getWebSockets("sender")) {
        try {
          s.send(JSON.stringify({ type: "peer_left", clientId: att.clientId }));
        } catch {
          // Ignore
        }
      }
    }
  }

  async alarm(): Promise<void> {
    if (this.ctx.getWebSockets().length === 0) {
      await this.ctx.storage.deleteAll();
      this.senderToken = null;
      this.rxCounter = 0;
    } else {
      await this.ctx.storage.setAlarm(Date.now() + ROOM_IDLE_TTL_MS);
    }
  }
}
