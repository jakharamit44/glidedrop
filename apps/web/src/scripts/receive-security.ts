export interface SharedFileMeta {
  index: number;
  name: string;
  size: number;
  chunkSize: number;
  chunkCount: number;
}

export interface ManifestPayload {
  senderName: string;
  files: SharedFileMeta[];
}

export const MAX_MANIFEST_BYTES = 2 * 1024 * 1024;
const MAX_TOTAL_MANIFEST_SIZE = 1024 * 1024 * 1024 * 1024; // 1 TiB
const MAX_SENDER_NAME_LENGTH = 128;
const MAX_FILENAME_UTF8_BYTES = 255;
export const BLOB_MEMORY_WARN_BYTES = 512 * 1024 * 1024; // 512 MiB
export const KEY_B64URL_LENGTH = 43; // 32 bytes unpadded base64url
const NONCE_RE = /^[A-Za-z0-9_-]{16,128}$/;

const BASE64URL_RE = /^[A-Za-z0-9_-]+$/;
const WINDOWS_RESERVED_RE = /^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\..*)?$/i;
const utf8Encoder = new TextEncoder();

export function isStrictBase64Url(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    value.length > 0 &&
    value.length % 4 !== 1 &&
    BASE64URL_RE.test(value)
  );
}

export function b64UrlToBytes(b64u: string): Uint8Array<ArrayBuffer> {
  if (!isStrictBase64Url(b64u)) {
    throw new Error('Invalid base64url encoding');
  }
  const padded = b64u.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((b64u.length + 3) % 4);
  const bin = atob(padded);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export function isValidChallengeNonce(nonce: unknown): nonce is string {
  return typeof nonce === 'string' && NONCE_RE.test(nonce);
}

export function isValidManifestCiphertext(ivLen: number, dataLen: number): boolean {
  return ivLen === 12 && dataLen >= 16 && dataLen <= MAX_MANIFEST_BYTES;
}

export function isValidChunkFrameLength(byteLength: number, chunkSize: number): boolean {
  return byteLength >= 36 && byteLength <= chunkSize + 36;
}

export function clampRemainingAttempts(value: unknown): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) return 0;
  return Math.max(0, Math.min(5, Math.floor(value)));
}

export function sanitizeSenderName(raw: string): string {
  const cleaned = raw
    .replace(/[\x00-\x1f\x7f]/g, '')
    .replace(/\p{Cf}/gu, '')
    .trim();
  const sliced = Array.from(cleaned).slice(0, MAX_SENDER_NAME_LENGTH).join('');
  return sliced || 'GlideDrop Sender';
}

function truncateUtf8Bytes(str: string, maxBytes: number): string {
  if (utf8Encoder.encode(str).byteLength <= maxBytes) return str;
  let out = '';
  let used = 0;
  for (const ch of str) {
    const chBytes = utf8Encoder.encode(ch).byteLength;
    if (used + chBytes > maxBytes) break;
    out += ch;
    used += chBytes;
  }
  return out;
}

export function safeDownloadFilename(raw: string, idx = 0): string {
  const base = raw.split('/').pop()?.split('\\').pop() ?? '';
  let cleaned = base
    .replace(/[\x00-\x1f\x7f/\\]/g, '')
    .replace(/\p{Cf}/gu, '')
    .replace(/[<>:"|?*]/g, '_')
    .trim()
    .replace(/[. ]+$/g, '');

  if (!cleaned || cleaned === '.' || cleaned === '..') {
    return `download-${idx}.bin`;
  }
  if (cleaned.startsWith('.')) {
    cleaned = `_${cleaned}`;
  }
  if (WINDOWS_RESERVED_RE.test(cleaned)) {
    cleaned = `_${cleaned}`;
  }
  cleaned = truncateUtf8Bytes(cleaned, MAX_FILENAME_UTF8_BYTES).replace(/[. ]+$/g, '');
  if (!cleaned || cleaned === '.' || cleaned === '..') {
    return `download-${idx}.bin`;
  }
  return cleaned;
}

function parseIpv4Octets(raw: string): number[] | null {
  const match = raw.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if (!match) return null;
  const octets = [Number(match[1]), Number(match[2]), Number(match[3]), Number(match[4])];
  if (octets.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return null;
  return octets;
}

function isBlockedIpv4Octets(o: number[]): boolean {
  const [a, b] = o;
  return (
    a === 0 ||
    a === 10 ||
    a === 127 ||
    (a === 100 && b >= 64 && b <= 127) ||
    (a === 169 && b === 254) ||
    (a === 172 && b >= 16 && b <= 31) ||
    (a === 192 && b === 168) ||
    (a === 198 && (b === 18 || b === 19)) ||
    a >= 224
  );
}

function expandIpv6Hextets(raw: string): number[] | null {
  const halves = raw.split('::');
  if (halves.length > 2) return null;
  const parsePart = (part: string): number[] | null => {
    if (!part) return [];
    const segs = part.split(':');
    const out: number[] = [];
    for (let i = 0; i < segs.length; i++) {
      const seg = segs[i];
      if (seg.includes('.')) {
        if (i !== segs.length - 1) return null;
        const v4 = parseIpv4Octets(seg);
        if (!v4) return null;
        out.push((v4[0] << 8) | v4[1], (v4[2] << 8) | v4[3]);
      } else {
        if (!/^[0-9a-f]{1,4}$/.test(seg)) return null;
        out.push(parseInt(seg, 16));
      }
    }
    return out;
  };
  const left = parsePart(halves[0]);
  if (!left) return null;
  if (halves.length === 1) return left.length === 8 ? left : null;
  const right = parsePart(halves[1]);
  if (!right) return null;
  const missing = 8 - left.length - right.length;
  if (missing < 1) return null;
  return [...left, ...new Array<number>(missing).fill(0), ...right];
}

export function isBlockedRelayHostname(rawHost: string): boolean {
  const host = rawHost.trim().toLowerCase().replace(/\.+$/, '');
  if (!host) return true;
  if (
    host === 'localhost' ||
    host === '0.0.0.0' ||
    host === '[::1]' ||
    host === '::1' ||
    host === '[::]' ||
    host === '::' ||
    host.endsWith('.local') ||
    host.endsWith('.internal') ||
    host.endsWith('.localhost') ||
    host.endsWith('.home.arpa')
  ) {
    return true;
  }

  const ipv4 = parseIpv4Octets(host);
  if (ipv4) return isBlockedIpv4Octets(ipv4);

  const v6Candidate = host.startsWith('[') && host.endsWith(']') ? host.slice(1, -1) : host;
  if (v6Candidate.includes(':')) {
    const groups = expandIpv6Hextets(v6Candidate);
    if (!groups) return true;
    // ::/96 (includes ::, ::1, and IPv4-compatible addresses such as ::7f00:1 / ::127.0.0.1)
    if (
      groups[0] === 0 &&
      groups[1] === 0 &&
      groups[2] === 0 &&
      groups[3] === 0 &&
      groups[4] === 0 &&
      groups[5] === 0
    ) {
      return true;
    }
    // ::ffff:0:0/96 (IPv4-mapped)
    if (
      groups[0] === 0 &&
      groups[1] === 0 &&
      groups[2] === 0 &&
      groups[3] === 0 &&
      groups[4] === 0 &&
      groups[5] === 0xffff
    ) {
      return true;
    }
    // 64:ff9b::/96 (NAT64)
    if (
      groups[0] === 0x0064 &&
      groups[1] === 0xff9b &&
      groups[2] === 0 &&
      groups[3] === 0 &&
      groups[4] === 0 &&
      groups[5] === 0
    ) {
      return true;
    }
    // 64:ff9b:1::/48 (local-use IPv4/IPv6 translation)
    if (
      groups[0] === 0x0064 &&
      groups[1] === 0xff9b &&
      groups[2] === 0x0001
    ) {
      return true;
    }
    // 2001:0000::/32 (Teredo)
    if (groups[0] === 0x2001 && groups[1] === 0x0000) return true;
    // 2002::/16 (6to4)
    if (groups[0] === 0x2002) return true;
    // fc00::/7 (ULA)
    if ((groups[0] & 0xfe00) === 0xfc00) return true;
    // fe80::/10 (link-local: fe80:: - febf::)
    if ((groups[0] & 0xffc0) === 0xfe80) return true;
    // fec0::/10 (deprecated site-local: fec0:: - feff::)
    if ((groups[0] & 0xffc0) === 0xfec0) return true;
    // ff00::/8 (multicast)
    if ((groups[0] & 0xff00) === 0xff00) return true;
  }

  return false;
}

export function isValidManifest(m: unknown): m is ManifestPayload {
  if (!m || typeof m !== 'object' || Array.isArray(m)) return false;
  const obj = m as Record<string, unknown>;
  if (typeof obj.senderName !== 'string' || obj.senderName.length > 512) return false;
  if (!Array.isArray(obj.files)) return false;
  if (obj.files.length < 1 || obj.files.length > 10_000) return false;

  let totalSize = 0;
  for (let idx = 0; idx < obj.files.length; idx++) {
    const f = obj.files[idx] as Record<string, unknown> | null;
    if (!f || typeof f !== 'object' || Array.isArray(f)) return false;
    if (f.index !== idx) return false;
    if (typeof f.name !== 'string' || f.name.length > 1024) return false;
    if (typeof f.size !== 'number' || !Number.isSafeInteger(f.size) || f.size < 0) return false;
    if (
      typeof f.chunkSize !== 'number' ||
      !Number.isSafeInteger(f.chunkSize) ||
      f.chunkSize < 1024 ||
      f.chunkSize > 2_097_152
    ) {
      return false;
    }
    const expectedChunks = f.size === 0 ? 0 : Math.ceil(f.size / f.chunkSize);
    if (f.chunkCount !== expectedChunks) return false;
    totalSize += f.size;
    if (!Number.isSafeInteger(totalSize) || totalSize > MAX_TOTAL_MANIFEST_SIZE) return false;
  }
  return true;
}

export function normalizeThemeMode(raw: unknown): 'light' | 'dark' | 'system' {
  if (raw === 'light' || raw === 'dark' || raw === 'system') return raw;
  return 'system';
}

export function isTrustedReleaseUrl(url: unknown, repo = 'jakharamit44/glidedrop'): url is string {
  if (typeof url !== 'string') return false;
  if (url.includes('..') || /%2e/i.test(url) || url.includes('\\')) return false;
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    return false;
  }
  if (parsed.origin !== 'https://github.com') return false;
  if (parsed.username || parsed.password || parsed.search || parsed.hash) return false;
  const prefix = `/${repo}/releases/download/`;
  if (!parsed.pathname.startsWith(prefix)) return false;
  if (parsed.pathname.includes('..')) return false;
  try {
    const decoded = decodeURIComponent(parsed.pathname);
    if (!decoded.startsWith(prefix) || decoded.includes('..') || decoded.includes('\\')) return false;
  } catch {
    return false;
  }
  return true;
}
