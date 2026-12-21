import assert from "node:assert/strict";
import { spawn, type ChildProcess } from "node:child_process";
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
    // All 32/32 slots must be free immediately even though the client never sent 0x88 0x00.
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
  const persistTo = mkdtempSync(join(tmpdir(), "glidedrop-relay-") );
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
    // Allow delayed close processing to run
    await new Promise((resolve) => setTimeout(resolve, 400));
    assert.equal(rxFrames.join("").includes("sender_left"), false);

    // Fill remaining 30/32 slots from 198.51.100.51; if s1's lease leaked, slot 31 would return 429.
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
  return new Promise((resolve, reject) => {
    const socket = net.createConnection(port, "127.0.0.1");
    socket.on("error", () => { /* Expected when the Worker closes an upgraded socket. */ });
    const key = Buffer.from(`${Date.now()}-${Math.random()}`).toString("base64");
    let response = "";
    socket.setTimeout(SOCKET_TIMEOUT_MS);
    const tokenQuery = token ? `&token=${token}` : "";
    socket.once("connect", () => {
      socket.write([
        `GET /ws/${roomId}?role=${role}${tokenQuery} HTTP/1.1`,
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
    const onData = (chunk: Buffer) => {
      response += chunk.toString();
      if (!response.includes("\r\n\r\n")) return;
      socket.off("data", onData);
      const match = /^HTTP\/1\.1 (\d+)/.exec(response);
      if (!match || Number(match[1]) !== 101) {
        socket.destroy();
        reject(new Error(`Expected WebSocket 101, received ${match?.[1] ?? "invalid"}`));
        return;
      }
      resolve(socket);
    };
    socket.on("data", onData);
    socket.once("timeout", () => {
      socket.destroy();
      reject(new Error("Timed out opening WebSocket"));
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
  const frame = Buffer.alloc(2 + 4 + payload.length);
  frame[0] = 0x81;
  frame[1] = 0x80 | payload.length;
  mask.copy(frame, 2);
  for (let index = 0; index < payload.length; index += 1) frame[6 + index] = payload[index] ^ mask[index % 4];
  socket.write(frame);
}

function sendMaskedOversizeBinary(socket: net.Socket, byteLength: number): void {
  const mask = Buffer.from([0xde, 0xad, 0xbe, 0xef]);
  const header = Buffer.alloc(14);
  header[0] = 0x82; // FIN + binary
  header[1] = 0x80 | 127; // MASK + 64-bit length
  header.writeBigUInt64BE(BigInt(byteLength), 2);
  mask.copy(header, 10);
  socket.write(header);
  socket.write(Buffer.alloc(byteLength, 0xaa));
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
      // Intentionally do NOT reply with 0x88 0x00.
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
