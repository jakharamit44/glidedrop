import assert from "node:assert/strict";
import { spawn, type ChildProcess } from "node:child_process";
import crypto from "node:crypto";
import net from "node:net";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { once } from "node:events";
import test from "node:test";

const PORT = 18788;
const STARTUP_TIMEOUT_MS = 15_000;
const SOCKET_TIMEOUT_MS = 5_000;

test("local Wrangler relay enforces room capacity and releases it on close", { timeout: 120_000 }, async () => {
  const wrangler = spawn(process.execPath, ["node_modules/wrangler/bin/wrangler.js", "dev", "--local", "--port", String(PORT), "--ip", "127.0.0.1", "--log-level", "info"], {
    cwd: new URL("..", import.meta.url),
    stdio: ["ignore", "pipe", "pipe"],
  });
  const output: string[] = [];
  wrangler.stdout?.on("data", (chunk) => output.push(String(chunk)));
  wrangler.stderr?.on("data", (chunk) => output.push(String(chunk)));

  const sockets: net.Socket[] = [];
  let stage = "startup";
  const roomId = Date.now().toString(16).padStart(16, "0");
  try {
    await waitForWorker(wrangler, output);
    stage = "room capacity";
    for (let i = 0; i < 8; i += 1) {
      sockets.push(await openReceiverSocket(roomId, "198.51.100.10"));
    }

    assert.equal(await rejectedHandshakeStatus(roomId, "198.51.100.10"), 429);

    stage = "replacement release";
    sockets[0].end();
    await waitForClosed(sockets[0]);
    const replacement = await waitForReplacement(roomId, "198.51.100.10");
    replacement.end();
    replacement.destroy();
    await waitForClosed(replacement);

    stage = "malformed input";
    assert.equal(await rejectedHandshakeStatus(roomId, undefined, false), 400);

    stage = "concurrent source cap";
    const concurrentSourceSockets = await Promise.all(
      Array.from({ length: 32 }, (_, index) => openReceiverSocket(`${Date.now().toString(16).slice(0, 8)}${index.toString(16).padStart(8, "0")}`, "198.51.100.11"))
    );
    sockets.push(...concurrentSourceSockets);
    assert.equal(await rejectedHandshakeStatus(`${Date.now().toString(16)}00000000`, "198.51.100.11"), 429);
    for (const socket of concurrentSourceSockets) socket.end();
    await Promise.all(concurrentSourceSockets.map(waitForClosed));

    stage = "message rate";
    const rateSocket = await openReceiverSocket(`${Date.now().toString(16)}00000001`, "198.51.100.12");
    sockets.push(rateSocket);
    for (let index = 0; index < 6_001; index += 1) sendMaskedText(rateSocket, "{\"type\":\"ping\"}");
    await waitForRateLimitClose(rateSocket, SOCKET_TIMEOUT_MS);
    const rateReplacement = await waitForReplacement(`${Date.now().toString(16)}00000002`, "198.51.100.12");

    rateReplacement.end();
    await waitForClosed(rateReplacement);

    stage = "oversize close without client close reply";
    const oversizeSocket = await openReceiverSocket(`${Date.now().toString(16)}00000003`, "198.51.100.13");
    sockets.push(oversizeSocket);
    sendMaskedOversizeBinary(oversizeSocket, 2 * 1024 * 1024 + 64);
    await waitForCloseFrameWithoutReply(oversizeSocket, SOCKET_TIMEOUT_MS);
    const postOversize = await Promise.all(
      Array.from({ length: 32 }, (_, i) =>
        openReceiverSocket(`${Date.now().toString(16).slice(-8)}${(i + 200).toString(16).padStart(8, "0")}`, "198.51.100.13")
      )
    );
    sockets.push(...postOversize);
    assert.equal(postOversize.length, 32);
    for (const s of postOversize) s.end();
    await Promise.all(postOversize.map(waitForClosed));
  } catch (error) {
    throw new Error(`[${stage}] ${error instanceof Error ? error.message : String(error)}\nWrangler output:\n${output.join("")}`);
  } finally {
    for (const socket of sockets) socket.destroy();
    await stopProcess(wrangler);
  }
});

test("local Wrangler admission coordinator rejects a concurrent same-source over-cap burst", { timeout: 120_000 }, async () => {
  const port = 18790;
  const persistTo = mkdtempSync(join(tmpdir(), "glidedrop-relay-source-race-"));
  const wrangler = spawn(process.execPath, ["node_modules/wrangler/bin/wrangler.js", "dev", "--local", "--persist-to", persistTo, "--port", String(port), "--ip", "127.0.0.1", "--log-level", "info"], {
    cwd: new URL("..", import.meta.url),
    stdio: ["ignore", "pipe", "pipe"],
  });
  const output: string[] = [];
  wrangler.stdout?.on("data", (chunk) => output.push(String(chunk)));
  wrangler.stderr?.on("data", (chunk) => output.push(String(chunk)));
  const sockets: net.Socket[] = [];
  const sourceAddress = "198.51.100.42";
  const roomPrefix = `${Date.now().toString(16).slice(-8)}`;
  try {
    await waitForWorker(wrangler, output);
    const attempts = await Promise.allSettled(
      Array.from({ length: 40 }, (_, index) => openReceiverSocket(`${roomPrefix}${index.toString(16).padStart(8, "0")}`, sourceAddress, port))
    );
    const admitted = attempts.filter((attempt): attempt is PromiseFulfilledResult<net.Socket> => attempt.status === "fulfilled");
    const rejected = attempts.filter((attempt): attempt is PromiseRejectedResult => attempt.status === "rejected");
    sockets.push(...admitted.map((attempt) => attempt.value));
    assert.equal(admitted.length, 32);
    assert.equal(rejected.length, 8);
    for (const attempt of rejected) {
      assert.ok(attempt.reason instanceof Error);
      assert.equal(attempt.reason.message, "Expected WebSocket 101, received 429");
    }
  } catch (error) {
    throw new Error(`${error instanceof Error ? error.message : String(error)}\nWrangler output:\n${output.join("")}`);
  } finally {
    for (const socket of sockets) socket.destroy();
    await stopProcess(wrangler);
    rmSync(persistTo, { recursive: true, force: true });
  }
});

test("local Wrangler admission coordinator enforces the 512 global socket cap", { timeout: 120_000 }, async () => {
  const port = 18789;
  const persistTo = mkdtempSync(join(tmpdir(), "glidedrop-relay-"));
  const wrangler = spawn(process.execPath, ["node_modules/wrangler/bin/wrangler.js", "dev", "--local", "--persist-to", persistTo, "--port", String(port), "--ip", "127.0.0.1", "--log-level", "info"], {
    cwd: new URL("..", import.meta.url),
    stdio: ["ignore", "pipe", "pipe"],
  });
  const output: string[] = [];
  wrangler.stdout?.on("data", (chunk) => output.push(String(chunk)));
  wrangler.stderr?.on("data", (chunk) => output.push(String(chunk)));
  const sockets: net.Socket[] = [];
  const roomPrefix = `${Date.now().toString(16).slice(-8)}`;
  try {
    await waitForWorker(wrangler, output);
    for (let batchStart = 0; batchStart < 512; batchStart += 32) {
      const batch = await Promise.all(
        Array.from({ length: 32 }, (_, offset) => {
          const index = batchStart + offset;
          return openReceiverSocket(`${roomPrefix}${index.toString(16).padStart(8, "0")}`, `203.0.113.${(index % 16) + 1}`, port);
        })
      );
      sockets.push(...batch);
    }
    assert.equal(await rejectedHandshakeStatus(`${roomPrefix}ffffffff`, "203.0.113.250", true, port), 429);
  } catch (error) {
    throw new Error(`${error instanceof Error ? error.message : String(error)}\nWrangler output:\n${output.join("")}`);
  } finally {
    for (const socket of sockets) socket.destroy();
    await stopProcess(wrangler);
    rmSync(persistTo, { recursive: true, force: true });
  }
});

test("sender reconnect releases old lease without broadcasting sender_left", { timeout: 120_000 }, async () => {
  const port = 18791;
  const persistTo = mkdtempSync(join(tmpdir(), "glidedrop-relay-reconnect-"));
  const wrangler = spawn(process.execPath, ["node_modules/wrangler/bin/wrangler.js", "dev", "--local", "--persist-to", persistTo, "--port", String(port), "--ip", "127.0.0.1", "--log-level", "info"], {
    cwd: new URL("..", import.meta.url),
    stdio: ["ignore", "pipe", "pipe"],
  });
  const output: string[] = [];
  wrangler.stdout?.on("data", (chunk) => output.push(String(chunk)));
  wrangler.stderr?.on("data", (chunk) => output.push(String(chunk)));
  const sockets: net.Socket[] = [];
  const roomId = `${Date.now().toString(16).slice(-8)}abcdef01`;
  const token = "0123456789abcdef0123456789abcdef";
  try {
    await waitForWorker(wrangler, output);
    const rx = await openReceiverSocket(roomId, "198.51.100.50", port);
    sockets.push(rx);
    const rxFrames: string[] = [];
    rx.on("data", (chunk) => rxFrames.push(chunk.toString("utf8")));

    const s1 = await openRoleSocket(roomId, "sender", "198.51.100.51", port, token);
    sockets.push(s1);
    const s2 = await openRoleSocket(roomId, "sender", "198.51.100.51", port, token);
    sockets.push(s2);
    await new Promise((resolve) => setTimeout(resolve, 400));
    assert.equal(rxFrames.join("").includes("sender_left"), false);

    const filler = await Promise.all(
      Array.from({ length: 31 }, (_, i) =>
        openReceiverSocket(`${Date.now().toString(16).slice(-8)}${(i + 100).toString(16).padStart(8, "0")}`, "198.51.100.51", port)
      )
    );
    sockets.push(...filler);
    assert.equal(filler.length, 31);
  } catch (error) {
    throw new Error(`${error instanceof Error ? error.message : String(error)}\nWrangler output:\n${output.join("")}`);
  } finally {
    for (const socket of sockets) socket.destroy();
    await stopProcess(wrangler);
    rmSync(persistTo, { recursive: true, force: true });
  }
});

test("edge validation, security headers, sender token headers, file_cancel, to-injection, auth rate limit, nested JSON, and >1 MiB sender binary", { timeout: 120_000 }, async () => {
  const port = 18792;
  const persistTo = mkdtempSync(join(tmpdir(), "glidedrop-relay-sec-"));
  const wrangler = spawn(process.execPath, ["node_modules/wrangler/bin/wrangler.js", "dev", "--local", "--persist-to", persistTo, "--port", String(port), "--ip", "127.0.0.1", "--log-level", "info"], {
    cwd: new URL("..", import.meta.url),
    stdio: ["ignore", "pipe", "pipe"],
  });
  const output: string[] = [];
  wrangler.stdout?.on("data", (chunk) => output.push(String(chunk)));
  wrangler.stderr?.on("data", (chunk) => output.push(String(chunk)));
  const sockets: net.Socket[] = [];
  const roomId = `${Date.now().toString(16).slice(-8)}deadbeef`;
  const token = "abcdef0123456789abcdef0123456789";

  try {
    await waitForWorker(wrangler, output);

    // 1. POST /ws/* -> 405 with security headers and no wildcard CORS
    const postRes = await rawHttpRequest(port, `POST /ws/${roomId}?role=receiver HTTP/1.1\r\nHost: 127.0.0.1:${port}\r\nConnection: close\r\n\r\n`);
    assert.match(postRes, /^HTTP\/1\.1 405 /);
    assert.match(postRes, /x-content-type-options:\s*nosniff/i);
    assert.match(postRes, /cache-control:\s*no-store/i);
    assert.match(postRes, /referrer-policy:\s*no-referrer/i);
    assert.doesNotMatch(postRes, /access-control-allow-origin:\s*\*/i);

    // 2. Origin policy: browser Origin rejected on sender, disallowed Origin rejected on receiver
    const badSenderOrigin = await rawHandshake(roomId, "sender", "198.51.100.70", port, {
      token,
      extraHeaders: ["Origin: https://evil.example"],
    });
    assert.equal(badSenderOrigin.status, 403);
    const badRxOrigin = await rawHandshake(roomId, "receiver", "198.51.100.70", port, {
      extraHeaders: ["Origin: https://evil.example"],
    });
    assert.equal(badRxOrigin.status, 403);
    const ghPagesRxOrigin = await rawHandshake(roomId, "receiver", "198.51.100.70", port, {
      extraHeaders: ["Origin: https://jakharamit44.github.io"],
    });
    assert.equal(ghPagesRxOrigin.status, 403);

    // 2b. Non-local host without SOURCE_HASH_KEY fails closed with 503
    const missingKeyRes = await rawHandshake(roomId, "receiver", "198.51.100.70", port, {
      hostHeader: "relay.example.com",
    });
    assert.equal(missingKeyRes.status, 503);

    // 3. Invalid WS handshake / duplicate query / long URL / missing sender token rejected pre-admission
    const dupQuery = await rawHandshake(roomId, "receiver", "198.51.100.70", port, {
      pathOverride: `/ws/${roomId}?role=receiver&role=sender`,
    });
    assert.equal(dupQuery.status, 400);
    const longUrl = await rawHandshake(roomId, "receiver", "198.51.100.70", port, {
      pathOverride: `/ws/${roomId}?role=receiver&pad=${"a".repeat(520)}`,
    });
    assert.equal(longUrl.status, 414);
    const noUpgrade = await rawHttpRequest(port, [
      `GET /ws/${roomId}?role=receiver HTTP/1.1`,
      `Host: 127.0.0.1:${port}`,
      "CF-Connecting-IP: 198.51.100.70",
      "Connection: close",
      "",
      "",
    ].join("\r\n"));
    assert.match(noUpgrade, /^HTTP\/1\.1 426 /);
    const badSenderTok = await rawHandshake(roomId, "sender", "198.51.100.70", port, {
      token: "short",
    });
    assert.equal(badSenderTok.status, 401);

    // 4. Sender token accepted via X-GlideDrop-Sender-Token header and Sec-WebSocket-Protocol
    const sHeader = await openRoleSocketWithHeaders(roomId, "sender", "198.51.100.71", port, [
      `X-GlideDrop-Sender-Token: ${token}`,
    ]);
    sockets.push(sHeader);
    const sProto = await openRoleSocketWithHeaders(roomId, "sender", "198.51.100.71", port, [
      `Sec-WebSocket-Protocol: glidedrop-token.${token}`,
    ]);
    sockets.push(sProto);
    const sender = sProto;
    const senderInbox: string[] = [];
    sender.on("data", (chunk) => senderInbox.push(chunk.toString("latin1")));

    // 5. Receiver joins; verify unauth file_cancel dropped, authorized file_cancel forwarded, `to` injection rejected
    const rx = await openRoleSocketWithHeaders(roomId, "receiver", "198.51.100.72", port, [
      "Origin: https://glidedrop.vercel.app",
    ]);
    sockets.push(rx);
    const rxInbox: string[] = [];
    rx.on("data", (chunk) => rxInbox.push(chunk.toString("latin1")));
    await new Promise((r) => setTimeout(r, 150));

    // Unauth file_cancel must be dropped
    sendMaskedText(rx, JSON.stringify({ type: "file_cancel", fileIndex: 0 }));
    await new Promise((r) => setTimeout(r, 150));
    assert.equal(senderInbox.join("").includes("file_cancel"), false);

    // Sender tries `to: "sender"` and `to: "receiver"` — must NOT reflect or authorize
    sendMaskedText(sender, JSON.stringify({ type: "manifest_enc", to: "sender", iv: "aaa", data: "bbb" }));
    sendMaskedText(sender, JSON.stringify({ type: "manifest_enc", to: "receiver", iv: "aaa", data: "bbb" }));
    // Malformed non-JSON and non-object JSON sender text must be dropped instead of broadcast
    sendMaskedText(sender, "not-valid-json-payload");
    sendMaskedText(sender, JSON.stringify(["unexpected", "array"]));
    await new Promise((r) => setTimeout(r, 150));
    assert.equal(senderInbox.join("").includes("manifest_enc"), false);
    assert.equal(rxInbox.join("").includes("manifest_enc"), false);
    assert.equal(rxInbox.join("").includes("not-valid-json-payload"), false);
    assert.equal(rxInbox.join("").includes("unexpected"), false);

    // Still unauthorized — file_cancel still dropped
    sendMaskedText(rx, JSON.stringify({ type: "file_cancel", fileIndex: 0 }));
    await new Promise((r) => setTimeout(r, 150));
    assert.equal(senderInbox.join("").includes("file_cancel"), false);

    // Proper manifest_enc to actual rx clientId authorizes it; file_cancel is then forwarded
    const rxIdMatch = rxInbox.join("").match(/"clientId":"(rx-\d+)"/);
    assert.ok(rxIdMatch, `Expected rx clientId in room_state, got: ${rxInbox.join("")}`);
    const rxClientId = rxIdMatch[1];
    sendMaskedText(sender, JSON.stringify({ type: "manifest_enc", to: rxClientId, iv: "iv123", data: "data123" }));
    await new Promise((r) => setTimeout(r, 150));
    sendMaskedText(rx, JSON.stringify({ type: "file_cancel", fileIndex: 3 }));
    await new Promise((r) => setTimeout(r, 200));
    assert.equal(senderInbox.join("").includes('"type":"file_cancel"'), true);

    // 6. Per-socket hello/auth rate limit (10/min) closes socket with 1008
    const authSpamRx = await openReceiverSocket(roomId, "198.51.100.73", port);
    sockets.push(authSpamRx);
    for (let i = 0; i < 11; i += 1) {
      sendMaskedText(authSpamRx, JSON.stringify({ type: "hello" }));
    }
    const authCloseCode = await waitForCloseCode(authSpamRx, SOCKET_TIMEOUT_MS);
    assert.equal(authCloseCode, 1008);

    // 7. Deeply nested JSON closes socket with 1008
    const nestRx = await openReceiverSocket(roomId, "198.51.100.74", port);
    sockets.push(nestRx);
    sendMaskedText(nestRx, `${"{".repeat(12)}${"}".repeat(12)}`);
    const nestCloseCode = await waitForCloseCode(nestRx, SOCKET_TIMEOUT_MS);
    assert.equal(nestCloseCode, 1008);

    // 8. Sender binary > 1 MiB closes socket with 1009
    sendMaskedOversizeBinary(sender, 1024 * 1024 + 1);
    const binCloseCode = await waitForCloseCode(sender, SOCKET_TIMEOUT_MS);
    assert.equal(binCloseCode, 1009);
  } catch (error) {
    throw new Error(`${error instanceof Error ? error.message : String(error)}\nWrangler output:\n${output.join("")}`);
  } finally {
    for (const socket of sockets) socket.destroy();
    await stopProcess(wrangler);
    rmSync(persistTo, { recursive: true, force: true });
  }
});

async function waitForWorker(process: ChildProcess, output: string[]): Promise<void> {
  const deadline = Date.now() + STARTUP_TIMEOUT_MS;
  while (Date.now() < deadline) {
    if (output.join("").includes("Ready on")) return;
    if (process.exitCode !== null) throw new Error(`Wrangler exited with code ${process.exitCode}`);
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  throw new Error("Timed out waiting for Wrangler dev server");
}

async function waitForReplacement(roomId: string, sourceAddress: string, port = PORT): Promise<net.Socket> {
  const deadline = Date.now() + SOCKET_TIMEOUT_MS;
  let lastError: unknown;
  while (Date.now() < deadline) {
    try {
      return await openReceiverSocket(roomId, sourceAddress, port);
    } catch (error) {
      lastError = error;
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
  }
  throw new Error(`Timed out waiting for replacement admission: ${lastError instanceof Error ? lastError.message : String(lastError)}`);
}

function openReceiverSocket(roomId: string, sourceAddress: string, port = PORT): Promise<net.Socket> {
  return openRoleSocket(roomId, "receiver", sourceAddress, port);
}

function openRoleSocket(roomId: string, role: "sender" | "receiver", sourceAddress: string, port = PORT, token?: string): Promise<net.Socket> {
  const extra = token ? [`X-GlideDrop-Sender-Token: ${token}`] : [];
  return openRoleSocketWithHeaders(roomId, role, sourceAddress, port, extra);
}

function openRoleSocketWithHeaders(roomId: string, role: "sender" | "receiver", sourceAddress: string, port = PORT, extraHeaders: string[] = []): Promise<net.Socket> {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection(port, "127.0.0.1");
    socket.on("error", () => { /* Expected when the Worker closes an upgraded socket. */ });
    const key = crypto.randomBytes(16).toString("base64");
    let response = "";
    socket.setTimeout(SOCKET_TIMEOUT_MS);
    socket.once("connect", () => {
      socket.write([
        `GET /ws/${roomId}?role=${role} HTTP/1.1`,
        `Host: 127.0.0.1:${port}`,
        "Upgrade: websocket",
        "Connection: Upgrade",
        `Sec-WebSocket-Key: ${key}`,
        "Sec-WebSocket-Version: 13",
        ...(sourceAddress ? [`CF-Connecting-IP: ${sourceAddress}`] : []),
        ...extraHeaders,
        "",
        "",
      ].join("\r\n"));
    });
    const onTimeout = () => {
      socket.destroy();
      reject(new Error("Timed out opening WebSocket"));
    };
    const onData = (chunk: Buffer) => {
      response += chunk.toString();
      if (!response.includes("\r\n\r\n")) return;
      socket.off("data", onData);
      socket.off("timeout", onTimeout);
      socket.setTimeout(0);
      const match = /^HTTP\/1\.1 (\d+)/.exec(response);
      if (!match || Number(match[1]) !== 101) {
        socket.destroy();
        reject(new Error(`Expected WebSocket 101, received ${match?.[1] ?? "invalid"}`));
        return;
      }
      resolve(socket);
    };
    socket.on("data", onData);
    socket.once("timeout", onTimeout);
    socket.once("error", reject);
  });
}

function rawHandshake(
  roomId: string,
  role: "sender" | "receiver",
  sourceAddress: string,
  port: number,
  opts: { token?: string; extraHeaders?: string[]; pathOverride?: string; wsKeyOverride?: string; hostHeader?: string } = {}
): Promise<{ status: number; raw: string }> {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection(port, "127.0.0.1");
    socket.on("error", () => { /* Expected */ });
    const key = opts.wsKeyOverride ?? crypto.randomBytes(16).toString("base64");
    const tokenQuery = opts.token ? `&token=${opts.token}` : "";
    const reqPath = opts.pathOverride ?? `/ws/${roomId}?role=${role}${tokenQuery}`;
    let response = "";
    socket.setTimeout(SOCKET_TIMEOUT_MS);
    socket.once("connect", () => {
      socket.write([
        `GET ${reqPath} HTTP/1.1`,
        `Host: ${opts.hostHeader ?? `127.0.0.1:${port}`}`,
        "Upgrade: websocket",
        "Connection: Upgrade",
        `Sec-WebSocket-Key: ${key}`,
        "Sec-WebSocket-Version: 13",
        ...(sourceAddress ? [`CF-Connecting-IP: ${sourceAddress}`] : []),
        ...(opts.extraHeaders ?? []),
        "",
        "",
      ].join("\r\n"));
    });
    socket.once("data", (chunk) => {
      response += chunk.toString();
      socket.destroy();
      const match = /^HTTP\/1\.1 (\d+)/.exec(response);
      if (!match) reject(new Error(`Invalid handshake response: ${response}`));
      else resolve({ status: Number(match[1]), raw: response });
    });
    socket.once("timeout", () => {
      socket.destroy();
      reject(new Error("Timed out waiting for handshake"));
    });
    socket.once("error", reject);
  });
}

function rawHttpRequest(port: number, raw: string): Promise<string> {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection(port, "127.0.0.1");
    let response = "";
    socket.setTimeout(SOCKET_TIMEOUT_MS);
    socket.once("connect", () => socket.write(raw));
    socket.on("data", (chunk) => { response += chunk.toString(); });
    socket.once("end", () => resolve(response));
    socket.once("close", () => resolve(response));
    socket.once("timeout", () => {
      socket.destroy();
      reject(new Error("Timed out waiting for HTTP response"));
    });
    socket.once("error", reject);
  });
}

function rejectedHandshakeStatus(roomId: string, sourceAddress?: string, includeRole = true, port = PORT): Promise<number> {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection(port, "127.0.0.1");
    socket.on("error", () => { /* Expected for rejected/closed handshakes. */ });
    const key = "dGhlIHNhbXBsZSBub25jZQ==";
    let response = "";
    socket.setTimeout(SOCKET_TIMEOUT_MS);
    socket.once("connect", () => {
      socket.write([
        `GET /ws/${roomId}${includeRole ? "?role=receiver" : ""} HTTP/1.1`,
        `Host: 127.0.0.1:${port}`,
        "Upgrade: websocket",
        "Connection: Upgrade",
        `Sec-WebSocket-Key: ${key}`,
        "Sec-WebSocket-Version: 13",
        ...(sourceAddress ? [`CF-Connecting-IP: ${sourceAddress}`] : []),
        "",
        "",
      ].join("\r\n"));
    });
    socket.once("data", (chunk) => {
      response += chunk.toString();
      socket.destroy();
      const match = /^HTTP\/1\.1 (\d+)/.exec(response);
      if (!match) reject(new Error(`Invalid handshake response: ${response}`));
      else resolve(Number(match[1]));
    });
    socket.once("timeout", () => {
      socket.destroy();
      reject(new Error("Timed out waiting for rejected handshake"));
    });
    socket.once("error", reject);
  });
}

function sendMaskedText(socket: net.Socket, text: string): void {
  const payload = Buffer.from(text);
  const mask = Buffer.from([0x13, 0x37, 0xc0, 0xde]);
  let header: Buffer;
  if (payload.length < 126) {
    header = Buffer.alloc(2 + 4);
    header[0] = 0x81;
    header[1] = 0x80 | payload.length;
    mask.copy(header, 2);
  } else {
    header = Buffer.alloc(4 + 4);
    header[0] = 0x81;
    header[1] = 0x80 | 126;
    header.writeUInt16BE(payload.length, 2);
    mask.copy(header, 4);
  }
  const masked = Buffer.alloc(payload.length);
  for (let index = 0; index < payload.length; index += 1) masked[index] = payload[index] ^ mask[index % 4];
  socket.write(header);
  socket.write(masked);
}

function sendMaskedOversizeBinary(socket: net.Socket, byteLength: number): void {
  const mask = Buffer.from([0xde, 0xad, 0xbe, 0xef]);
  const header = Buffer.alloc(14);
  header[0] = 0x82;
  header[1] = 0x80 | 127;
  header.writeBigUInt64BE(BigInt(byteLength), 2);
  mask.copy(header, 10);
  socket.write(header);
  socket.write(Buffer.alloc(byteLength, 0xaa));
}

function waitForCloseCode(socket: net.Socket, timeoutMs: number): Promise<number> {
  return new Promise((resolve, reject) => {
    let buf = Buffer.alloc(0);
    const timer = setTimeout(() => {
      reject(new Error(`Timed out waiting for close code; buf=${buf.toString("hex").slice(0, 80)}`));
    }, timeoutMs);
    const onData = (chunk: Buffer) => {
      buf = Buffer.concat([buf, chunk]);
      let offset = 0;
      while (offset + 2 <= buf.length) {
        const opcode = buf[offset] & 0x0f;
        let payloadLen = buf[offset + 1] & 0x7f;
        let headerLen = 2;
        if (payloadLen === 126) {
          if (offset + 4 > buf.length) break;
          payloadLen = buf.readUInt16BE(offset + 2);
          headerLen = 4;
        } else if (payloadLen === 127) {
          if (offset + 10 > buf.length) break;
          payloadLen = Number(buf.readBigUInt64BE(offset + 2));
          headerLen = 10;
        }
        if (offset + headerLen + payloadLen > buf.length) break;
        if (opcode === 0x08 && payloadLen >= 2) {
          const code = buf.readUInt16BE(offset + headerLen);
          clearTimeout(timer);
          socket.off("data", onData);
          socket.end(Buffer.from([0x88, 0x00]));
          socket.destroy();
          resolve(code);
          return;
        }
        offset += headerLen + payloadLen;
      }
      if (offset > 0) buf = buf.subarray(offset);
    };
    socket.on("data", onData);
  });
}

function waitForCloseFrameWithoutReply(socket: net.Socket, timeoutMs: number): Promise<void> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      reject(new Error("Timed out waiting for server-initiated close frame"));
    }, timeoutMs);
    const onData = (chunk: Buffer) => {
      if ((chunk[0] & 0x0f) !== 0x08) return;
      clearTimeout(timer);
      socket.off("data", onData);
      resolve();
    };
    socket.on("data", onData);
  });
}

function waitForRateLimitClose(socket: net.Socket, timeoutMs: number): Promise<void> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      socket.destroy();
      reject(new Error("Timed out waiting for rate-limited socket close"));
    }, timeoutMs);
    const onData = (chunk: Buffer) => {
      if ((chunk[0] & 0x0f) !== 0x08) return;
      clearTimeout(timer);
      socket.off("data", onData);
      socket.end(Buffer.from([0x88, 0x00]));
      socket.destroy();
      resolve();
    };
    socket.on("data", onData);
  });
}

function waitForClosed(socket: net.Socket): Promise<void> {
  if (socket.destroyed) return Promise.resolve();
  return new Promise((resolve) => {
    socket.once("close", () => resolve());
    socket.once("error", () => resolve());
  });
}

async function stopProcess(process: ChildProcess): Promise<void> {
  if (process.exitCode !== null) return;
  process.kill("SIGTERM");
  await Promise.race([
    once(process, "exit"),
    new Promise((resolve) => setTimeout(() => {
      if (process.exitCode === null) process.kill("SIGKILL");
      resolve(undefined);
    }, 3_000)),
  ]);
}
