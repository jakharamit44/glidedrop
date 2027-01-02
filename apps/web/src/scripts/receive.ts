import { initGlassStyle, initTheme } from './theme';
import {
  BLOB_MEMORY_WARN_BYTES,
  KEY_B64URL_LENGTH,
  b64UrlToBytes,
  clampRemainingAttempts,
  isBlockedRelayHostname,
  isStrictBase64Url,
  isValidChallengeNonce,
  isValidChunkFrameLength,
  isValidManifest,
  isValidManifestCiphertext,
  safeDownloadFilename,
  sanitizeSenderName,
  type ManifestPayload,
  type SharedFileMeta,
} from './receive-security';

const DEFAULT_RELAY_WS = 'wss://glidedrop-relay.ajak4405.workers.dev';
const CHUNK_PULL_WINDOW = 4;
const AUTH_RETRY_COOLDOWN_MS = 1_500;
const MAX_SEEN_NONCES = 64;

const statusPill = document.getElementById('status-pill') as HTMLElement;
const statusText = document.getElementById('status-text') as HTMLElement;
const senderLabel = document.getElementById('sender-label') as HTMLElement;
const fileListEl = document.getElementById('file-list') as HTMLElement;
const progressWrap = document.getElementById('progress-wrap') as HTMLElement;
const progressBar = document.getElementById('progress-bar') as HTMLElement;
const progressTrack = document.getElementById('download-progress') as HTMLElement;
const progressLabel = document.getElementById('progress-label') as HTMLElement;
const progressSpeed = document.getElementById('progress-speed') as HTMLElement;
const downloadAllBtn = document.getElementById('download-all-btn') as HTMLButtonElement;
const progressActions = document.getElementById('progress-actions') as HTMLElement;
const cancelDownloadBtn = document.getElementById('cancel-download-btn') as HTMLButtonElement;
const errorBanner = document.getElementById('error-banner') as HTMLElement;
const retryBtn = document.getElementById('retry-btn') as HTMLButtonElement;
const relayConfirmBox = document.getElementById('relay-confirm-box') as HTMLElement;
const relayConfirmHost = document.getElementById('relay-confirm-host') as HTMLElement;
const relayConfirmBtn = document.getElementById('relay-confirm-btn') as HTMLButtonElement;
const relayCancelBtn = document.getElementById('relay-cancel-btn') as HTMLButtonElement;
const pinBox = document.getElementById('pin-box') as HTMLElement;
const pinInput = document.getElementById('pin-input') as HTMLInputElement;
const pinToggleBtn = document.getElementById('pin-toggle-btn') as HTMLButtonElement;
const pinSubmitBtn = document.getElementById('pin-submit-btn') as HTMLButtonElement;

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

function formatSpeed(bps: number): string {
  if (!Number.isFinite(bps) || bps <= 0) return '0 Mbps';
  const bitsPerSec = bps * 8;
  if (bitsPerSec >= 1_000_000_000) return `${(bitsPerSec / 1_000_000_000).toFixed(2)} Gbps`;
  if (bitsPerSec >= 1_000_000) return `${(bitsPerSec / 1_000_000).toFixed(1)} Mbps`;
  if (bitsPerSec >= 1_000) return `${(bitsPerSec / 1_000).toFixed(1)} Kbps`;
  return `${Math.round(bitsPerSec)} bps`;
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

const receiveLockDot = document.querySelector('.receive-lock-dot') as HTMLElement | null;

function setStatus(label: string, tone: 'neutral' | 'ok' | 'err' | 'warn' = 'neutral') {
  statusText.textContent = label;
  statusPill.dataset.tone = tone;
  if (receiveLockDot) receiveLockDot.dataset.tone = tone;
}

class DownloadCancelledError extends Error {
  constructor() {
    super('Download cancelled');
  }
}

function showError(msg: string, retryable = false) {
  errorBanner.textContent = msg;
  errorBanner.hidden = false;
  retryBtn.hidden = !retryable;
  if (senderLabel.textContent?.includes('Verifying share link')) {
    senderLabel.textContent = 'This share link could not be opened.';
  }
  setStatus('Error', 'err');
}

let activeRetryHandler: (() => void) | null = null;
let activePinSubmitHandler: (() => Promise<void> | void) | null = null;
let activeCancelDownloadHandler: (() => void) | null = null;

retryBtn.addEventListener('click', () => {
  if (activeRetryHandler) activeRetryHandler();
});

pinToggleBtn.addEventListener('click', () => {
  const showing = pinInput.type === 'text';
  pinInput.type = showing ? 'password' : 'text';
  pinToggleBtn.textContent = showing ? 'Show PIN' : 'Hide PIN';
});

pinSubmitBtn.addEventListener('click', () => {
  void activePinSubmitHandler?.();
});

pinInput.addEventListener('keydown', (ev) => {
  if (ev.key === 'Enter') {
    ev.preventDefault();
    void activePinSubmitHandler?.();
  }
});

cancelDownloadBtn.addEventListener('click', () => {
  activeCancelDownloadHandler?.();
});

function isLocalDevHost(): boolean {
  const h = window.location.hostname.toLowerCase();
  return h === 'localhost' || h === '127.0.0.1';
}

function sanitizeRelayWsUrl(raw: string): string | null {
  try {
    const u = new URL(raw);
    if (u.username || u.password || u.search || u.hash) return null;
    const host = u.hostname.toLowerCase();
    const cleanPath = u.pathname.replace(/\/+$/, '');

    if (u.protocol === 'ws:' || u.protocol === 'http:') {
      if (isLocalDevHost() && (host === 'localhost' || host === '127.0.0.1')) {
        return `ws://${u.host}${cleanPath}`;
      }
      return null;
    }

    if (u.protocol === 'wss:' || u.protocol === 'https:') {
      if (isBlockedRelayHostname(host)) return null;
      return `wss://${u.host}${cleanPath}`;
    }

    return null;
  } catch {
    return null;
  }
}

function requiresCustomRelayConfirmation(relayBase: string): boolean {
  const defaultParsed = new URL(DEFAULT_RELAY_WS);
  const parsed = new URL(relayBase);
  const relayHost = parsed.hostname.toLowerCase();
  const isOfficial =
    parsed.protocol === 'wss:' &&
    parsed.host.toLowerCase() === defaultParsed.host.toLowerCase() &&
    (parsed.pathname === '' || parsed.pathname === '/');
  if (isOfficial) return false;
  if (isLocalDevHost() && (relayHost === 'localhost' || relayHost === '127.0.0.1')) {
    return false;
  }
  return true;
}

function confirmCustomRelay(relayBase: string): Promise<boolean> {
  const parsed = new URL(relayBase);
  const prevFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  relayConfirmHost.textContent = parsed.host;
  relayConfirmBox.hidden = false;
  setStatus('Confirm custom relay');
  relayConfirmBtn.focus();
  return new Promise<boolean>((resolve) => {
    const finish = (accepted: boolean) => {
      relayConfirmBox.hidden = true;
      relayConfirmBtn.removeEventListener('click', onConfirm);
      relayCancelBtn.removeEventListener('click', onCancel);
      document.removeEventListener('keydown', onKeyDown);
      if (prevFocus && prevFocus.isConnected) prevFocus.focus();
      resolve(accepted);
    };
    const onConfirm = () => finish(true);
    const onCancel = () => finish(false);
    const onKeyDown = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') {
        ev.preventDefault();
        finish(false);
      }
    };
    relayConfirmBtn.addEventListener('click', onConfirm);
    relayCancelBtn.addEventListener('click', onCancel);
    document.addEventListener('keydown', onKeyDown);
  });
}

function normalizePin(pin?: string): string {
  return (pin ?? '')
    .trim()
    .replace(/[\x00-\x1f\x7f]/g, '')
    .normalize('NFC')
    .slice(0, 32);
}

async function deriveSubkeys(
  rawKey: Uint8Array,
  pin?: string
): Promise<{ encKey: CryptoKey; authKey: CryptoKey }> {
  const te = new TextEncoder();
  const normalizedPin = normalizePin(pin);
  let pinBytes: Uint8Array<ArrayBuffer> | null = null;
  let salt: Uint8Array<ArrayBuffer> | null = null;
  let master: Uint8Array<ArrayBuffer> | null = null;
  let encInput: Uint8Array<ArrayBuffer> | null = null;
  let authInput: Uint8Array<ArrayBuffer> | null = null;
  let encBits: Uint8Array<ArrayBuffer> | null = null;
  let authBits: Uint8Array<ArrayBuffer> | null = null;

  try {
    let baseKey: Uint8Array;
    if (normalizedPin.length > 0) {
      pinBytes = new Uint8Array(te.encode(normalizedPin));
      const saltPrefix = te.encode('glidedrop-pin-v1:');
      salt = new Uint8Array(saltPrefix.length + rawKey.length);
      salt.set(saltPrefix, 0);
      salt.set(rawKey, saltPrefix.length);

      const pbkdf2Key = await crypto.subtle.importKey('raw', pinBytes, 'PBKDF2', false, ['deriveBits']);
      const masterBits = await crypto.subtle.deriveBits(
        { name: 'PBKDF2', hash: 'SHA-256', iterations: 100_000, salt },
        pbkdf2Key,
        256
      );
      master = new Uint8Array(masterBits);
      baseKey = master;
    } else {
      baseKey = rawKey;
    }

    const encPrefix = te.encode('glidedrop-enc-v1:');
    const authPrefix = te.encode('glidedrop-auth-v1:');
    encInput = new Uint8Array(encPrefix.length + baseKey.length);
    encInput.set(encPrefix, 0);
    encInput.set(baseKey, encPrefix.length);
    authInput = new Uint8Array(authPrefix.length + baseKey.length);
    authInput.set(authPrefix, 0);
    authInput.set(baseKey, authPrefix.length);

    const [encRaw, authRaw] = await Promise.all([
      crypto.subtle.digest('SHA-256', encInput),
      crypto.subtle.digest('SHA-256', authInput),
    ]);
    encBits = new Uint8Array(encRaw);
    authBits = new Uint8Array(authRaw);
    const [encKey, authKey] = await Promise.all([
      crypto.subtle.importKey('raw', encBits, { name: 'AES-GCM' }, false, ['decrypt']),
      crypto.subtle.importKey('raw', authBits, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']),
    ]);
    return { encKey, authKey };
  } finally {
    pinBytes?.fill(0);
    salt?.fill(0);
    master?.fill(0);
    encInput?.fill(0);
    authInput?.fill(0);
    encBits?.fill(0);
    authBits?.fill(0);
  }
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
  inFlightChunks: Set<number>;
  receivedWireBytes: number;
  doneBytes: number;
  startedAt: number;
  bufferedChunks: Map<number, Uint8Array<ArrayBuffer>>;
  flushChain: Promise<void>;
  expectedWriteChunk: number;
  writer: FileSystemWritableFileStream | null;
  blobParts: Uint8Array<ArrayBuffer>[] | null;
  cancelled: boolean;
  speedTimer: number | null;
  resolve: () => void;
  reject: (err: Error) => void;
}

interface ParsedShareParams {
  roomId: string;
  keyB64: string;
  relayBase: string;
  pinRequired: boolean;
}

async function init() {
  const rawHash = window.location.hash.startsWith('#') ? window.location.hash.slice(1) : '';
  const params = new URLSearchParams(rawHash);
  const roomId = (params.get('r') || '').trim().toLowerCase();
  const keyB64 = (params.get('k') || '').trim();
  const rawRelay = (params.get('w') || '').trim();
  const pinRequired = params.get('p') === '1';

  // Immediately scrub the #fragment key from the URL bar and history.
  if (window.location.hash) {
    window.history.replaceState(null, '', window.location.pathname);
  }

  if (!/^[a-f0-9]{16,64}$/.test(roomId) || !keyB64 || !rawRelay) {
    showError('Missing or invalid share link parameters. Ask the sender for a fresh link.');
    return;
  }
  if (!isStrictBase64Url(keyB64) || keyB64.length !== KEY_B64URL_LENGTH) {
    showError('Invalid end-to-end encryption key length.');
    return;
  }
  const relayBase = sanitizeRelayWsUrl(rawRelay);
  if (!relayBase) {
    showError('Unsupported or disallowed relay URL. Only public wss:// relays are allowed.');
    return;
  }

  let initialKey: Uint8Array<ArrayBuffer>;
  try {
    initialKey = b64UrlToBytes(keyB64);
    if (initialKey.length !== 32) {
      initialKey.fill(0);
      showError('Invalid end-to-end encryption key length.');
      return;
    }
  } catch {
    showError('Failed to initialize WebCrypto E2EE keys.');
    return;
  }

  if (requiresCustomRelayConfirmation(relayBase)) {
    const accepted = await confirmCustomRelay(relayBase);
    if (!accepted) {
      initialKey.fill(0);
      showError('Connection to custom relay cancelled.');
      return;
    }
  }

  const shareParams: ParsedShareParams = { roomId, keyB64, relayBase, pinRequired };
  connectSession(shareParams, initialKey);
}

function connectSession(shareParams: ParsedShareParams, initialKey?: Uint8Array<ArrayBuffer>) {
  const { roomId, keyB64, relayBase } = shareParams;
  let pinRequired = shareParams.pinRequired;
  let rawKey: Uint8Array<ArrayBuffer>;
  if (initialKey) {
    rawKey = initialKey;
  } else {
    try {
      rawKey = b64UrlToBytes(keyB64);
      if (rawKey.length !== 32) {
        rawKey.fill(0);
        showError('Invalid end-to-end encryption key length.');
        return;
      }
    } catch {
      showError('Failed to initialize WebCrypto E2EE keys.');
      return;
    }
  }

  errorBanner.hidden = true;
  retryBtn.hidden = true;

  const roomBytes = hexToBytes(roomId);
  const roomPrefix8 = roomBytes.slice(0, 8);
  const manifestAad = new Uint8Array(new TextEncoder().encode(`manifest:${roomId}`));

  setStatus('Connecting encrypted relay…');
  const wsUrl = `${relayBase}/ws/${roomId}?role=receiver`;
  const ws = new WebSocket(wsUrl);
  ws.binaryType = 'arraybuffer';

  let encKey: CryptoKey | null = null;
  let authKey: CryptoKey | null = null;
  let manifest: ManifestPayload | null = null;
  let activeDownload: ActiveDownloadState | null = null;
  let busyDownloading = false;
  let batchCancelled = false;
  let relayClosed = false;
  let terminalError = false;
  let relayErrorShown = false;
  let helloSent = false;
  let senderOnlineSeen = false;
  let pendingChallengeNonce: string | null = null;
  let authInFlight = false;
  let authLocked = false;
  const seenNonces = new Set<string>();
  let authCooldownTimer: number | null = null;

  activeRetryHandler = () => {
    if (authLocked || terminalError || !shareParams.keyB64) return;
    shareParams.pinRequired = pinRequired;
    connectSession(shareParams);
  };

  const pingTimer = window.setInterval(() => {
    if (ws.readyState === WebSocket.OPEN) {
      ws.send('{"type":"ping"}');
    }
  }, 25_000);

  const handshakeRetryTimer = window.setInterval(() => {
    if (!manifest && !pendingChallengeNonce && !authLocked && senderOnlineSeen && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({ type: 'hello' }));
    }
  }, 4_500);

  async function respondToChallenge(nonce: string, pin?: string) {
    authInFlight = true;
    const withPin = pin !== undefined;
    if (withPin) {
      pinSubmitBtn.disabled = true;
      pinInput.disabled = true;
      setStatus('Deriving PIN key…');
    }
    try {
      const derived = await deriveSubkeys(rawKey, pin);
      encKey = derived.encKey;
      authKey = derived.authKey;
      const msgBytes = new TextEncoder().encode(`rx-proof|${roomId}|${nonce}`);
      const sig = await crypto.subtle.sign('HMAC', authKey, msgBytes);
      if (ws.readyState === WebSocket.OPEN) {
        if (withPin) setStatus('Verifying PIN…');
        ws.send(JSON.stringify({ type: 'auth', nonce, proof: bytesToB64Url(new Uint8Array(sig)) }));
      } else {
        authInFlight = false;
      }
    } catch {
      authInFlight = false;
      if (withPin && !authLocked && !relayClosed) {
        pinSubmitBtn.disabled = false;
        pinInput.disabled = false;
      }
      showError('Browser could not compute E2EE handshake proof. Try a modern browser or reload.');
    }
  }

  async function submitPin() {
    if (authLocked || authInFlight || manifest) return;
    const normalized = normalizePin(pinInput.value);
    if (!normalized) {
      pinInput.setAttribute('aria-invalid', 'true');
      pinInput.setAttribute('aria-describedby', 'error-banner');
      showError('Enter the PIN shared by the sender.');
      pinInput.focus();
      return;
    }
    if (!pendingChallengeNonce || ws.readyState !== WebSocket.OPEN) {
      return;
    }
    pinInput.removeAttribute('aria-invalid');
    pinInput.removeAttribute('aria-describedby');
    errorBanner.hidden = true;
    await respondToChallenge(pendingChallengeNonce, normalized);
  }

  activePinSubmitHandler = submitPin;

  function setRowButtonsDisabled(disabled: boolean) {
    const buttons = fileListEl.querySelectorAll<HTMLButtonElement>('.row-btn');
    for (const btn of buttons) {
      btn.disabled = disabled;
    }
  }

  function markRelayUnavailable() {
    if (relayClosed) return;
    relayClosed = true;
    downloadAllBtn.disabled = true;
    setRowButtonsDisabled(true);
    pinSubmitBtn.disabled = true;
    pinInput.disabled = true;
    pinToggleBtn.disabled = true;
    activeDownload?.reject(new Error('Relay connection closed.'));
  }

  function updateDownloadProgressUi(dl: ActiveDownloadState) {
    if (dl.cancelled) return;
    const displayBytes = Math.min(dl.file.size, Math.max(dl.doneBytes, dl.receivedWireBytes));
    const pct = dl.file.size > 0 ? Math.min(100, Math.round((displayBytes * 100) / dl.file.size)) : 100;
    const elapsedSec = Math.max(0.15, (performance.now() - dl.startedAt) / 1000);
    const bps = displayBytes / elapsedSec;
    progressBar.style.setProperty('--pct', String(pct / 100));
    progressTrack.setAttribute('aria-valuenow', String(pct));
    const label = `${safeDownloadFilename(dl.file.name, dl.file.index)} · ${pct}% (${formatBytes(displayBytes)} / ${formatBytes(dl.file.size)})`;
    progressLabel.textContent = label;
    progressLabel.title = label;
    progressSpeed.textContent = formatSpeed(bps);
  }

  function cancelActiveDownload() {
    batchCancelled = true;
    const dl = activeDownload;
    if (!dl || dl.cancelled) return;
    dl.cancelled = true;
    cancelDownloadBtn.disabled = true;
    if (ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({ type: 'file_cancel', fileIndex: dl.file.index }));
    }
    dl.reject(new DownloadCancelledError());
  }

  activeCancelDownloadHandler = cancelActiveDownload;

  function flushOrderedChunks(dl: ActiveDownloadState): Promise<void> {
    dl.flushChain = dl.flushChain.then(async () => {
      while (!dl.cancelled && dl.bufferedChunks.has(dl.expectedWriteChunk)) {
        const chunk = dl.bufferedChunks.get(dl.expectedWriteChunk)!;
        dl.bufferedChunks.delete(dl.expectedWriteChunk);
        if (dl.writer) {
          await dl.writer.write(chunk);
        } else if (dl.blobParts) {
          dl.blobParts.push(chunk);
        }
        dl.doneBytes += chunk.byteLength;
        dl.expectedWriteChunk++;
        updateDownloadProgressUi(dl);
      }
    });
    return dl.flushChain;
  }

  function pumpPullWindow(dl: ActiveDownloadState) {
    if (dl.cancelled || ws.readyState !== WebSocket.OPEN) return;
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

  async function downloadSingleFile(file: SharedFileMeta): Promise<boolean> {
    if (busyDownloading || relayClosed || ws.readyState !== WebSocket.OPEN) return false;
    const triggerEl = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    busyDownloading = true;
    downloadAllBtn.disabled = true;
    setRowButtonsDisabled(true);
    errorBanner.hidden = true;
    const cleanName = safeDownloadFilename(file.name, file.index);
    const restoreTriggerFocus = () => {
      if (
        !relayClosed &&
        triggerEl &&
        triggerEl.isConnected &&
        !triggerEl.hasAttribute('disabled') &&
        (document.activeElement === document.body || document.activeElement === cancelDownloadBtn)
      ) {
        triggerEl.focus();
      }
    };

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
          if (!relayClosed) {
            downloadAllBtn.disabled = false;
            setRowButtonsDisabled(false);
            restoreTriggerFocus();
          }
          return false;
        }
        blobParts = [];
      }
    } else {
      blobParts = [];
    }

    if (blobParts && file.size > BLOB_MEMORY_WARN_BYTES) {
      const proceed = window.confirm(
        `This browser cannot stream "${cleanName}" (${formatBytes(file.size)}) directly to disk and will buffer it in memory. Continue?`
      );
      if (!proceed) {
        busyDownloading = false;
        if (!relayClosed) {
          downloadAllBtn.disabled = false;
          setRowButtonsDisabled(false);
          restoreTriggerFocus();
        }
        return false;
      }
    }

    if (relayClosed || ws.readyState !== WebSocket.OPEN) {
      if (!relayClosed) markRelayUnavailable();
      if (writer) await writer.abort().catch(() => {});
      busyDownloading = false;
      return false;
    }

    progressWrap.hidden = false;
    progressActions.hidden = false;
    cancelDownloadBtn.disabled = false;
    cancelDownloadBtn.focus();
    progressBar.style.setProperty('--pct', '0');
    progressTrack.setAttribute('aria-valuenow', '0');
    const receivingLabel = `Receiving ${cleanName}…`;
    progressLabel.textContent = receivingLabel;
    progressLabel.title = receivingLabel;
    progressSpeed.textContent = '0 Mbps';
    setStatus('Receiving E2EE stream', 'ok');

    let dlRef: ActiveDownloadState | null = null;
    try {
      let resolveDl!: () => void;
      let rejectDl!: (err: Error) => void;
      const donePromise = new Promise<void>((resolve, reject) => {
        resolveDl = resolve;
        rejectDl = reject;
      });
      const dl: ActiveDownloadState = {
        file,
        nextChunk: 0,
        inFlight: 0,
        inFlightChunks: new Set(),
        receivedWireBytes: 0,
        doneBytes: 0,
        startedAt: performance.now(),
        bufferedChunks: new Map(),
        flushChain: Promise.resolve(),
        expectedWriteChunk: 0,
        writer,
        blobParts,
        cancelled: false,
        speedTimer: null,
        resolve: resolveDl,
        reject: rejectDl,
      };
      dlRef = dl;
      dl.speedTimer = window.setInterval(() => updateDownloadProgressUi(dl), 250);
      if (file.chunkCount === 0 || file.size === 0) {
        resolveDl();
      } else {
        activeDownload = dl;
        pumpPullWindow(dl);
      }
      await donePromise;

      if (dl.cancelled) {
        throw new DownloadCancelledError();
      }
      if (relayClosed || ws.readyState !== WebSocket.OPEN) {
        throw new Error('Relay connection closed.');
      }
      if (dl.expectedWriteChunk !== file.chunkCount || dl.doneBytes !== file.size) {
        throw new Error('Transfer verification failed: incomplete file.');
      }

      if (writer) {
        await writer.close();
      } else if (blobParts) {
        const blob = new Blob(blobParts, { type: 'application/octet-stream' });
        const blobUrl = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = blobUrl;
        a.download = cleanName;
        a.rel = 'noopener noreferrer';
        document.body.appendChild(a);
        a.click();
        a.remove();
        window.setTimeout(() => URL.revokeObjectURL(blobUrl), 5_000);
      }

      if (ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'file_done', fileIndex: file.index }));
      }
      const totalElapsedSec = Math.max(0.1, (performance.now() - dl.startedAt) / 1000);
      const avgSpeed = file.size > 0 ? formatSpeed(file.size / totalElapsedSec) : '0 Mbps';
      progressBar.style.setProperty('--pct', '1');
      progressTrack.setAttribute('aria-valuenow', '100');
      const savedLabel = `Saved ${cleanName} (${formatBytes(file.size)})`;
      progressLabel.textContent = savedLabel;
      progressLabel.title = savedLabel;
      progressSpeed.textContent = avgSpeed;
      setStatus('E2EE transfer complete', 'ok');
      return true;
    } catch (err) {
      if (dlRef) {
        dlRef.bufferedChunks.clear();
        dlRef.blobParts = null;
      }
      if (writer) await writer.abort().catch(() => {});
      if (err instanceof DownloadCancelledError) {
        progressBar.style.setProperty('--pct', '0');
        progressTrack.setAttribute('aria-valuenow', '0');
        const cancelledLabel = `Cancelled ${cleanName}`;
        progressLabel.textContent = cancelledLabel;
        progressLabel.title = cancelledLabel;
        progressSpeed.textContent = '0 Mbps';
        setStatus('Download cancelled', 'warn');
        return false;
      }
      const message = (err as Error).message || 'Download interrupted';
      if (!relayClosed) showError(message, message === 'Relay connection closed.');
      return false;
    } finally {
      if (dlRef?.speedTimer !== null && dlRef?.speedTimer !== undefined) {
        window.clearInterval(dlRef.speedTimer);
        dlRef.speedTimer = null;
      }
      activeDownload = null;
      busyDownloading = false;
      progressActions.hidden = true;
      cancelDownloadBtn.disabled = relayClosed;
      downloadAllBtn.disabled = relayClosed;
      setRowButtonsDisabled(relayClosed);
      restoreTriggerFocus();
    }
  }

  function renderManifest(m: ManifestPayload) {
    manifest = m;
    senderLabel.textContent = `From ${sanitizeSenderName(m.senderName)} · End-to-End Encrypted (AES-256-GCM + HMAC Verified)`;
    fileListEl.innerHTML = '';

    for (const file of m.files) {
      const row = document.createElement('div');
      row.className = 'file-row';

      const cleanName = safeDownloadFilename(file.name, file.index);
      const info = document.createElement('div');
      info.className = 'file-info';
      const title = document.createElement('div');
      title.className = 'file-name';
      title.textContent = cleanName;
      title.title = cleanName;
      const sub = document.createElement('div');
      sub.className = 'file-size';
      sub.textContent = formatBytes(file.size);
      info.append(title, sub);

      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'row-btn';
      btn.textContent = 'Save';
      btn.setAttribute('aria-label', `Save ${cleanName}`);
      btn.disabled = relayClosed;
      btn.addEventListener('click', () => {
        batchCancelled = false;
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
    downloadAllBtn.disabled = relayClosed;
    downloadAllBtn.onclick = async () => {
      if (!manifest || relayClosed || ws.readyState !== WebSocket.OPEN) return;
      batchCancelled = false;
      for (const f of manifest.files) {
        if (batchCancelled) break;
        const ok = await downloadSingleFile(f);
        if (!ok || batchCancelled) break;
      }
    };
    if (relayClosed) {
      setStatus('Relay unavailable', 'err');
    } else {
      setStatus('E2EE verified · Ready', 'ok');
    }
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
          pendingChallengeNonce = null;
          authInFlight = false;
          setStatus('Waiting for sender device…');
        }
      } else if (msg.type === 'challenge' && typeof msg.nonce === 'string') {
        if (manifest || authLocked) return;
        if (!isValidChallengeNonce(msg.nonce) || seenNonces.has(msg.nonce) || seenNonces.size >= MAX_SEEN_NONCES) {
          return;
        }
        seenNonces.add(msg.nonce);
        senderOnlineSeen = true;
        pendingChallengeNonce = msg.nonce;
        if (!pinRequired) {
          setStatus('Verifying E2EE handshake…');
          await respondToChallenge(msg.nonce);
        } else {
          authInFlight = false;
          pinBox.hidden = false;
          pinSubmitBtn.disabled = false;
          pinInput.disabled = false;
          pinToggleBtn.disabled = false;
          setStatus('Waiting for PIN…');
          pinInput.focus();
        }
      } else if (msg.type === 'auth_failed') {
        authInFlight = false;
        if (isValidChallengeNonce(msg.nonce) && !seenNonces.has(msg.nonce) && seenNonces.size < MAX_SEEN_NONCES) {
          seenNonces.add(msg.nonce);
          pendingChallengeNonce = msg.nonce;
        }
        pinRequired = true;
        pinBox.hidden = false;
        pinSubmitBtn.disabled = true;
        pinInput.disabled = false;
        pinInput.setAttribute('aria-invalid', 'true');
        pinInput.setAttribute('aria-describedby', 'error-banner');
        pinInput.focus();
        if (authCooldownTimer !== null) window.clearTimeout(authCooldownTimer);
        authCooldownTimer = window.setTimeout(() => {
          authCooldownTimer = null;
          if (!authLocked && !relayClosed && !manifest) {
            pinSubmitBtn.disabled = false;
          }
        }, AUTH_RETRY_COOLDOWN_MS);
        const remaining = clampRemainingAttempts(msg.remaining);
        const attemptsText = remaining === 1 ? '1 attempt remaining' : `${remaining} attempts remaining`;
        showError(`Incorrect PIN (${attemptsText}).`);
      } else if (msg.type === 'auth_locked') {
        authLocked = true;
        terminalError = true;
        authInFlight = false;
        pendingChallengeNonce = null;
        if (authCooldownTimer !== null) {
          window.clearTimeout(authCooldownTimer);
          authCooldownTimer = null;
        }
        rawKey.fill(0);
        shareParams.keyB64 = '';
        activeRetryHandler = null;
        activePinSubmitHandler = null;
        activeCancelDownloadHandler = null;
        pinBox.hidden = true;
        pinSubmitBtn.disabled = true;
        pinInput.disabled = true;
        pinInput.value = '';
        pinInput.removeAttribute('aria-invalid');
        pinInput.removeAttribute('aria-describedby');
        showError('Too many incorrect PIN attempts. Ask the sender for a new link.');
        ws.close();
      } else if (msg.type === 'sender_left') {
        terminalError = true;
        if (activeDownload) {
          activeDownload.reject(new Error('Sender disconnected before finishing.'));
        } else {
          markRelayUnavailable();
          setStatus('Sender closed share session', 'err');
          showError('Sender closed the share session. Ask the sender for a new link.', false);
        }
      } else if (msg.type === 'manifest_enc') {
        if (!encKey || manifest) return;
        try {
          if (!isStrictBase64Url(msg.iv) || !isStrictBase64Url(msg.data)) {
            throw new Error('Invalid manifest encoding');
          }
          const iv = b64UrlToBytes(msg.iv);
          const data = b64UrlToBytes(msg.data);
          if (!isValidManifestCiphertext(iv.byteLength, data.byteLength)) {
            throw new Error('Invalid manifest bounds');
          }
          const plain = await crypto.subtle.decrypt(
            { name: 'AES-GCM', iv, additionalData: manifestAad },
            encKey,
            data
          );
          const decoded: unknown = JSON.parse(new TextDecoder().decode(plain));
          if (!isValidManifest(decoded)) throw new Error('Invalid manifest');
          rawKey.fill(0);
          shareParams.keyB64 = '';
          activeRetryHandler = null;
          activePinSubmitHandler = null;
          authInFlight = false;
          pendingChallengeNonce = null;
          pinBox.hidden = true;
          pinInput.value = '';
          pinInput.removeAttribute('aria-invalid');
          pinInput.removeAttribute('aria-describedby');
          errorBanner.hidden = true;
          renderManifest(decoded);
        } catch {
          terminalError = true;
          rawKey.fill(0);
          shareParams.keyB64 = '';
          activeRetryHandler = null;
          activePinSubmitHandler = null;
          activeCancelDownloadHandler = null;
          pinInput.value = '';
          authInFlight = false;
          showError('Could not verify encrypted manifest — invalid QR link. Ask the sender for a fresh link.');
        }
      } else if (msg.type === 'file_eof' && activeDownload && msg.fileIndex === activeDownload.file.index) {
        const dl = activeDownload;
        if (dl.expectedWriteChunk === dl.file.chunkCount && dl.doneBytes === dl.file.size) {
          dl.resolve();
        } else {
          dl.reject(new Error('Transfer ended before all file chunks arrived.'));
        }
      }
      return;
    }

    // Binary encrypted chunk: [u32_be fileIndex][u32_be chunkIndex][12B iv][ciphertext + tag]
    const dl = activeDownload;
    if (
      !dl ||
      dl.cancelled ||
      !encKey ||
      !(ev.data instanceof ArrayBuffer) ||
      !isValidChunkFrameLength(ev.data.byteLength, dl.file.chunkSize)
    ) {
      return;
    }

    const frame = new Uint8Array(ev.data);
    const view = new DataView(ev.data);
    const fileIdx = view.getUint32(0, false);
    const chunkIdx = view.getUint32(4, false);
    if (
      fileIdx !== dl.file.index ||
      chunkIdx < dl.expectedWriteChunk ||
      chunkIdx >= dl.file.chunkCount ||
      chunkIdx >= dl.nextChunk ||
      dl.bufferedChunks.has(chunkIdx) ||
      dl.inFlightChunks.has(chunkIdx) ||
      dl.bufferedChunks.size >= CHUNK_PULL_WINDOW * 2
    ) {
      return;
    }

    dl.inFlightChunks.add(chunkIdx);
    try {
      const aad = buildChunkAad(roomPrefix8, fileIdx, chunkIdx, dl.file.chunkCount);
      const iv = frame.subarray(8, 20);
      const cipher = frame.subarray(20);
      const plainBuf = await crypto.subtle.decrypt(
        { name: 'AES-GCM', iv, additionalData: aad },
        encKey,
        cipher
      );
      if (dl.cancelled) return;
      const expectedBytes = Math.min(dl.file.chunkSize, dl.file.size - chunkIdx * dl.file.chunkSize);
      if (plainBuf.byteLength !== expectedBytes) {
        dl.reject(new Error('Decrypted chunk size mismatch.'));
        return;
      }
      if (dl.bufferedChunks.has(chunkIdx) || dl.bufferedChunks.size >= CHUNK_PULL_WINDOW * 2) {
        return;
      }
      dl.receivedWireBytes += plainBuf.byteLength;
      dl.bufferedChunks.set(chunkIdx, new Uint8Array(plainBuf));
      dl.inFlight = Math.max(0, dl.inFlight - 1);
      updateDownloadProgressUi(dl);
      await flushOrderedChunks(dl);
      if (dl.cancelled) return;

      if (dl.expectedWriteChunk === dl.file.chunkCount && dl.doneBytes === dl.file.size) {
        dl.resolve();
      } else if (dl.expectedWriteChunk >= dl.file.chunkCount) {
        dl.reject(new Error('Transfer verification failed: byte count mismatch.'));
      } else {
        pumpPullWindow(dl);
      }
    } catch {
      dl.reject(new Error('Encrypted chunk integrity check failed.'));
    } finally {
      dl.inFlightChunks.delete(chunkIdx);
    }
  });

  ws.addEventListener('close', () => {
    window.clearInterval(pingTimer);
    window.clearInterval(handshakeRetryTimer);
    if (authCooldownTimer !== null) {
      window.clearTimeout(authCooldownTimer);
      authCooldownTimer = null;
    }
    rawKey.fill(0);
    pinInput.value = '';
    const showRetry = Boolean(activeRetryHandler) && Boolean(manifest || activeDownload || errorBanner.hidden || pinRequired) && !authLocked && !terminalError && !relayErrorShown;
    markRelayUnavailable();
    if (showRetry) showError('Relay connection closed. Retry the page to reconnect.', true);
  });

  ws.addEventListener('error', () => {
    rawKey.fill(0);
    pinInput.value = '';
    const showRetry = Boolean(activeRetryHandler) && Boolean(manifest || activeDownload || errorBanner.hidden || pinRequired) && !authLocked && !terminalError;
    markRelayUnavailable();
    if (!manifest && errorBanner.hidden && !terminalError) {
      relayErrorShown = true;
      showError('Cannot reach the relay server. Check your internet connection and retry.', true);
    } else if (showRetry && !relayErrorShown) {
      relayErrorShown = true;
      showError('Relay connection closed. Retry the page to reconnect.', true);
    }
  });
}

initTheme();
initGlassStyle();
void init();
