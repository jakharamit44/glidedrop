import '../styles/tokens.css';

interface SharedFileMeta {
  index: number;
  name: string;
  size: number;
  chunkSize: number;
  chunkCount: number;
}

interface ManifestPayload {
  senderName: string;
  files: SharedFileMeta[];
}

const CHUNK_PULL_WINDOW = 4;

const statusPill = document.getElementById('status-pill') as HTMLElement;
const statusText = document.getElementById('status-text') as HTMLElement;
const senderLabel = document.getElementById('sender-label') as HTMLElement;
const fileListEl = document.getElementById('file-list') as HTMLElement;
const progressWrap = document.getElementById('progress-wrap') as HTMLElement;
const progressBar = document.getElementById('progress-bar') as HTMLElement;
const progressLabel = document.getElementById('progress-label') as HTMLElement;
const progressSpeed = document.getElementById('progress-speed') as HTMLElement;
const downloadAllBtn = document.getElementById('download-all-btn') as HTMLButtonElement;
const errorBanner = document.getElementById('error-banner') as HTMLElement;

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B';
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let v = bytes / 1024;
  let u = 0;
  while (v >= 1024 && u < units.length - 1) {
    v /= 1024;
    u++;
  }
  return `${v.toFixed(v >= 100 ? 0 : 1)} ${units[u]}`;
}

function b64UrlToBytes(b64u: string): Uint8Array<ArrayBuffer> {
  const padded = b64u.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((b64u.length + 3) % 4);
  const bin = atob(padded);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function bytesToB64Url(bytes: Uint8Array): string {
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function hexToBytes(hex: string): Uint8Array<ArrayBuffer> {
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) {
    out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  }
  return out;
}

function setStatus(label: string, tone: 'neutral' | 'ok' | 'err' = 'neutral') {
  statusText.textContent = label;
  statusPill.dataset.tone = tone;
}

function showError(msg: string) {
  errorBanner.textContent = msg;
  errorBanner.hidden = false;
  setStatus('Error', 'err');
}

function safeDownloadFilename(raw: string): string {
  const base = raw.split('/').pop()?.split('\\').pop() || 'glidedrop_file';
  const cleaned = base.replace(/[\x00-\x1f\x7f<>:"/\\|?*]/g, '_').trim();
  return cleaned || 'glidedrop_file';
}

function sanitizeRelayWsUrl(raw: string): string | null {
  try {
    const u = new URL(raw);
    if (u.protocol === 'wss:') return `${u.origin}${u.pathname.replace(/\/+$/, '')}`;
    if (u.protocol === 'https:') return `wss://${u.host}${u.pathname.replace(/\/+$/, '')}`;
    if ((u.protocol === 'ws:' || u.protocol === 'http:') && (u.hostname === 'localhost' || u.hostname === '127.0.0.1')) {
      return `ws://${u.host}${u.pathname.replace(/\/+$/, '')}`;
    }
    return null;
  } catch {
    return null;
  }
}

async function deriveSubkeys(rawKey: Uint8Array): Promise<{ encKey: CryptoKey; authKey: CryptoKey }> {
  const te = new TextEncoder();
  const encInput = new Uint8Array([...te.encode('glidedrop-enc-v1:'), ...rawKey]);
  const authInput = new Uint8Array([...te.encode('glidedrop-auth-v1:'), ...rawKey]);
  const [encRaw, authRaw] = await Promise.all([
    crypto.subtle.digest('SHA-256', encInput),
    crypto.subtle.digest('SHA-256', authInput),
  ]);
  const [encKey, authKey] = await Promise.all([
    crypto.subtle.importKey('raw', encRaw, { name: 'AES-GCM' }, false, ['decrypt']),
    crypto.subtle.importKey('raw', authRaw, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']),
  ]);
  return { encKey, authKey };
}

function buildChunkAad(roomPrefix8: Uint8Array, fileIdx: number, chunkIdx: number, chunkCount: number): Uint8Array<ArrayBuffer> {
  const aad = new Uint8Array(20);
  aad.set(roomPrefix8.subarray(0, 8), 0);
  const view = new DataView(aad.buffer);
  view.setUint32(8, fileIdx >>> 0, false);
  view.setUint32(12, chunkIdx >>> 0, false);
  view.setUint32(16, chunkCount >>> 0, false);
  return aad;
}

interface ActiveDownloadState {
  file: SharedFileMeta;
  nextChunk: number;
  inFlight: number;
  doneBytes: number;
  startedAt: number;
  bufferedChunks: Map<number, Uint8Array<ArrayBuffer>>;
  expectedWriteChunk: number;
  writer: FileSystemWritableFileStream | null;
  blobParts: Uint8Array<ArrayBuffer>[] | null;
  resolve: () => void;
  reject: (err: Error) => void;
}

async function init() {
  const rawHash = window.location.hash.startsWith('#') ? window.location.hash.slice(1) : '';
  const params = new URLSearchParams(rawHash);
  const roomId = (params.get('r') || '').trim().toLowerCase();
  const keyB64 = (params.get('k') || '').trim();
  const rawRelay = (params.get('w') || '').trim();

  if (!/^[a-f0-9]{16,64}$/.test(roomId) || !keyB64 || !rawRelay) {
    showError('Missing or invalid share link parameters. Ask the sender for a fresh link.');
    return;
  }
  const relayBase = sanitizeRelayWsUrl(rawRelay);
  if (!relayBase) {
    showError('Unsupported relay URL protocol. Only secure wss:// Cloudflare Workers are allowed.');
    return;
  }

  let encKey: CryptoKey;
  let authKey: CryptoKey;
  try {
    const rawKey = b64UrlToBytes(keyB64);
    if (rawKey.length !== 32) {
      showError('Invalid end-to-end encryption key length.');
      return;
    }
    const keys = await deriveSubkeys(rawKey);
    encKey = keys.encKey;
    authKey = keys.authKey;
  } catch {
    showError('Failed to initialize WebCrypto E2EE keys.');
    return;
  }

  const roomBytes = hexToBytes(roomId);
  const roomPrefix8 = roomBytes.slice(0, 8);
  const manifestAad = new Uint8Array(new TextEncoder().encode(`manifest:${roomId}`));

  setStatus('Connecting encrypted relay…');
  const wsUrl = `${relayBase}/ws/${roomId}?role=receiver`;
  const ws = new WebSocket(wsUrl);
  ws.binaryType = 'arraybuffer';

  let manifest: ManifestPayload | null = null;
  let activeDownload: ActiveDownloadState | null = null;
  let busyDownloading = false;
  let helloSent = false;
  let senderOnlineSeen = false;

  const pingTimer = window.setInterval(() => {
    if (ws.readyState === WebSocket.OPEN) {
      ws.send('{"type":"ping"}');
    }
  }, 25_000);

  const handshakeRetryTimer = window.setInterval(() => {
    if (!manifest && senderOnlineSeen && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({ type: 'hello' }));
    }
  }, 4_500);

  async function respondToChallenge(nonce: string) {
    try {
      const msgBytes = new TextEncoder().encode(`rx-proof|${roomId}|${nonce}`);
      const sig = await crypto.subtle.sign('HMAC', authKey, msgBytes);
      if (ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'auth', nonce, proof: bytesToB64Url(new Uint8Array(sig)) }));
      }
    } catch {
      showError('Browser could not compute E2EE handshake proof.');
    }
  }

  async function flushOrderedChunks(dl: ActiveDownloadState) {
    while (dl.bufferedChunks.has(dl.expectedWriteChunk)) {
      const chunk = dl.bufferedChunks.get(dl.expectedWriteChunk)!;
      dl.bufferedChunks.delete(dl.expectedWriteChunk);
      if (dl.writer) {
        await dl.writer.write(chunk);
      } else if (dl.blobParts) {
        dl.blobParts.push(chunk);
      }
      dl.doneBytes += chunk.byteLength;
      dl.expectedWriteChunk++;

      const pct = dl.file.size > 0 ? Math.min(100, Math.round((dl.doneBytes * 100) / dl.file.size)) : 100;
      const elapsedSec = Math.max(0.1, (performance.now() - dl.startedAt) / 1000);
      const bps = dl.doneBytes / elapsedSec;
      const mbps = (bps * 8) / 1_000_000;
      progressBar.style.width = `${pct}%`;
      progressLabel.textContent = `${safeDownloadFilename(dl.file.name)} · ${pct}% (${formatBytes(dl.doneBytes)} / ${formatBytes(dl.file.size)})`;
      progressSpeed.textContent = `${mbps.toFixed(1)} Mbps`;
    }
  }

  function pumpPullWindow(dl: ActiveDownloadState) {
    if (ws.readyState !== WebSocket.OPEN) return;
    while (dl.inFlight < CHUNK_PULL_WINDOW && dl.nextChunk < dl.file.chunkCount) {
      const count = Math.min(CHUNK_PULL_WINDOW - dl.inFlight, dl.file.chunkCount - dl.nextChunk);
      ws.send(JSON.stringify({
        type: 'pull',
        fileIndex: dl.file.index,
        startChunk: dl.nextChunk,
        count,
      }));
      dl.nextChunk += count;
      dl.inFlight += count;
    }
  }

  async function downloadSingleFile(file: SharedFileMeta) {
    if (busyDownloading) return;
    busyDownloading = true;
    downloadAllBtn.disabled = true;
    const cleanName = safeDownloadFilename(file.name);

    let writer: FileSystemWritableFileStream | null = null;
    let blobParts: Uint8Array<ArrayBuffer>[] | null = null;
    const pickFn = (window as unknown as { showSaveFilePicker?: (opts: unknown) => Promise<FileSystemFileHandle> }).showSaveFilePicker;
    if (typeof pickFn === 'function' && file.size > 0) {
      try {
        const handle = await pickFn({ suggestedName: cleanName });
        writer = await handle.createWritable();
      } catch (err) {
        if ((err as DOMException)?.name === 'AbortError') {
          busyDownloading = false;
          downloadAllBtn.disabled = false;
          return;
        }
        blobParts = [];
      }
    } else {
      blobParts = [];
    }

    progressWrap.hidden = false;
    progressBar.style.width = '0%';
    progressLabel.textContent = `Receiving ${cleanName}…`;
    progressSpeed.textContent = '0.0 Mbps';
    setStatus('Receiving E2EE stream', 'ok');

    try {
      await new Promise<void>((resolve, reject) => {
        if (file.chunkCount === 0 || file.size === 0) {
          resolve();
          return;
        }
        activeDownload = {
          file,
          nextChunk: 0,
          inFlight: 0,
          doneBytes: 0,
          startedAt: performance.now(),
          bufferedChunks: new Map(),
          expectedWriteChunk: 0,
          writer,
          blobParts,
          resolve,
          reject,
        };
        pumpPullWindow(activeDownload);
      });

      if (writer) {
        await writer.close();
      } else if (blobParts) {
        const blob = new Blob(blobParts, { type: 'application/octet-stream' });
        const blobUrl = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = blobUrl;
        a.download = cleanName;
        document.body.appendChild(a);
        a.click();
        a.remove();
        window.setTimeout(() => URL.revokeObjectURL(blobUrl), 30_000);
      }

      if (ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'file_done', fileIndex: file.index }));
      }
      progressBar.style.width = '100%';
      progressLabel.textContent = `Saved ${cleanName} (${formatBytes(file.size)})`;
      setStatus('E2EE transfer complete', 'ok');
    } catch (err) {
      if (writer) await writer.abort().catch(() => {});
      showError((err as Error).message || 'Download interrupted');
    } finally {
      activeDownload = null;
      busyDownloading = false;
      downloadAllBtn.disabled = false;
    }
  }

  function renderManifest(m: ManifestPayload) {
    manifest = m;
    senderLabel.textContent = `From ${m.senderName} · End-to-End Encrypted (AES-256-GCM + HMAC Verified)`;
    fileListEl.innerHTML = '';

    for (const file of m.files) {
      const row = document.createElement('div');
      row.className = 'file-row';

      const info = document.createElement('div');
      info.className = 'file-info';
      const title = document.createElement('div');
      title.className = 'file-name';
      title.textContent = safeDownloadFilename(file.name);
      const sub = document.createElement('div');
      sub.className = 'file-size';
      sub.textContent = formatBytes(file.size);
      info.append(title, sub);

      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'row-btn';
      btn.textContent = 'Save';
      btn.addEventListener('click', () => {
        void downloadSingleFile(file);
      });

      row.append(info, btn);
      fileListEl.appendChild(row);
    }

    const totalSize = m.files.reduce((acc, f) => acc + f.size, 0);
    downloadAllBtn.textContent = m.files.length === 1
      ? `Download (${formatBytes(totalSize)})`
      : `Download all ${m.files.length} files (${formatBytes(totalSize)})`;
    downloadAllBtn.hidden = m.files.length === 0;
    downloadAllBtn.disabled = false;
    downloadAllBtn.onclick = async () => {
      if (!manifest) return;
      for (const f of manifest.files) {
        await downloadSingleFile(f);
      }
    };
    setStatus('E2EE verified · Ready', 'ok');
  }

  ws.addEventListener('open', () => {
    setStatus('Waiting for sender…');
    // Wait briefly for room_state before sending hello so we avoid duplicate nonces.
    window.setTimeout(() => {
      if (!helloSent && !manifest && ws.readyState === WebSocket.OPEN) {
        helloSent = true;
        setStatus('Authenticating QR key…');
        ws.send(JSON.stringify({ type: 'hello' }));
      }
    }, 350);
  });

  ws.addEventListener('message', async (ev) => {
    if (typeof ev.data === 'string') {
      let msg: Record<string, unknown>;
      try {
        msg = JSON.parse(ev.data) as Record<string, unknown>;
      } catch {
        return;
      }
      if (msg.type === 'room_state') {
        senderOnlineSeen = Boolean(msg.senderOnline);
        if (senderOnlineSeen) {
          if (!helloSent && !manifest) {
            helloSent = true;
            setStatus('Authenticating QR key…');
            ws.send(JSON.stringify({ type: 'hello' }));
          }
        } else {
          helloSent = false;
          setStatus('Waiting for sender device…');
        }
      } else if (msg.type === 'challenge' && typeof msg.nonce === 'string') {
        senderOnlineSeen = true;
        if (!manifest) {
          setStatus('Verifying E2EE handshake…');
        }
        await respondToChallenge(msg.nonce);
      } else if (msg.type === 'sender_left') {
        if (activeDownload) {
          activeDownload.reject(new Error('Sender disconnected before finishing.'));
        } else {
          setStatus('Sender closed share session', 'err');
        }
      } else if (msg.type === 'manifest_enc') {
        try {
          const iv = b64UrlToBytes(String(msg.iv || ''));
          const data = b64UrlToBytes(String(msg.data || ''));
          const plain = await crypto.subtle.decrypt(
            { name: 'AES-GCM', iv, additionalData: manifestAad },
            encKey,
            data
          );
          const decoded = JSON.parse(new TextDecoder().decode(plain)) as ManifestPayload;
          if (!decoded || !Array.isArray(decoded.files)) throw new Error('Invalid manifest');
          renderManifest(decoded);
        } catch {
          showError('Could not verify encrypted manifest — invalid QR link.');
        }
      }
      return;
    }

    // Binary encrypted chunk: [u32_be fileIndex][u32_be chunkIndex][12B iv][ciphertext + tag]
    const dl = activeDownload;
    if (!dl || !(ev.data instanceof ArrayBuffer) || ev.data.byteLength <= 20) return;

    try {
      const frame = new Uint8Array(ev.data);
      const view = new DataView(ev.data);
      const fileIdx = view.getUint32(0, false);
      const chunkIdx = view.getUint32(4, false);
      if (fileIdx !== dl.file.index) return;

      const aad = buildChunkAad(roomPrefix8, fileIdx, chunkIdx, dl.file.chunkCount);
      const iv = frame.slice(8, 20);
      const cipher = frame.slice(20);
      const plainBuf = await crypto.subtle.decrypt(
        { name: 'AES-GCM', iv, additionalData: aad },
        encKey,
        cipher
      );
      dl.bufferedChunks.set(chunkIdx, new Uint8Array(plainBuf));
      dl.inFlight = Math.max(0, dl.inFlight - 1);
      await flushOrderedChunks(dl);

      if (dl.expectedWriteChunk >= dl.file.chunkCount) {
        dl.resolve();
      } else {
        pumpPullWindow(dl);
      }
    } catch {
      dl.reject(new Error('Encrypted chunk integrity check failed.'));
    }
  });

  ws.addEventListener('close', () => {
    window.clearInterval(pingTimer);
    window.clearInterval(handshakeRetryTimer);
    if (activeDownload) {
      activeDownload.reject(new Error('Relay connection closed.'));
    } else if (!manifest && errorBanner.hidden) {
      setStatus('Disconnected', 'err');
    }
  });

  ws.addEventListener('error', () => {
    if (!manifest) {
      showError('Cannot reach Cloudflare Relay server.');
    }
  });
}

void init();
