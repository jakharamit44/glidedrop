import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

function readRepoVersion(): string {
  const currentDir = path.dirname(fileURLToPath(import.meta.url));
  const candidates = [
    path.resolve(process.cwd(), '../../VERSION'),
    path.resolve(process.cwd(), 'VERSION'),
    path.resolve(currentDir, '../../../../VERSION'),
  ];
  for (const candidate of candidates) {
    if (fs.existsSync(candidate)) {
      const value = fs.readFileSync(candidate, 'utf8').trim();
      if (value) return value;
    }
  }
  return '1.1.4';
}

export const APP_VERSION = readRepoVersion();

const BASE_DOWNLOAD_URL = 'https://github.com/jakharamit44/glidedrop/releases/latest/download';

export const DOWNLOADS = {
  pkgName: `GlideDrop-v${APP_VERSION}.pkg`,
  pkgUrl: `${BASE_DOWNLOAD_URL}/GlideDrop-v${APP_VERSION}.pkg`,
  dmgName: `GlideDrop-v${APP_VERSION}.dmg`,
  dmgUrl: `${BASE_DOWNLOAD_URL}/GlideDrop-v${APP_VERSION}.dmg`,
  apkName: `GlideDrop-v${APP_VERSION}.apk`,
  apkUrl: `${BASE_DOWNLOAD_URL}/GlideDrop-v${APP_VERSION}.apk`,
  winSetupName: `GlideDrop-Setup-v${APP_VERSION}.exe`,
  winSetupUrl: `${BASE_DOWNLOAD_URL}/GlideDrop-Setup-v${APP_VERSION}.exe`,
  winPortableName: `GlideDrop-v${APP_VERSION}.exe`,
  winPortableUrl: `${BASE_DOWNLOAD_URL}/GlideDrop-v${APP_VERSION}.exe`,
  checksumsUrl: `${BASE_DOWNLOAD_URL}/SHA256SUMS.txt`,
};

export function buildJsonLd(
  version: string = APP_VERSION,
  siteBaseUrl: string = 'https://jakharamit44.github.io/glidedrop',
) {
  const cleanBase = siteBaseUrl.replace(/\/$/, '');
  return {
    '@context': 'https://schema.org',
    '@graph': [
      {
        '@type': 'SoftwareApplication',
        '@id': `${cleanBase}/#software`,
        name: 'GlideDrop',
        alternateName: 'GlideDrop for Android, macOS, and Windows',
        description:
          'Direct peer-to-peer file sharing across Android, macOS, and Windows with encrypted direct wireless links, 6-digit verification codes, and unlimited file sizes.',
        applicationCategory: 'UtilitiesApplication',
        applicationSubCategory: 'Peer-to-Peer File Transfer',
        operatingSystem: 'Android 12+, macOS 13+, Windows 10/11 x64',
        softwareVersion: version,
        datePublished: '2026-12-10',
        license: 'https://github.com/jakharamit44/glidedrop/blob/main/LICENSE',
        isAccessibleForFree: true,
        url: `${cleanBase}/`,
        image: `${cleanBase}/og-image.png`,
        downloadUrl: [
          `${BASE_DOWNLOAD_URL}/GlideDrop-v${version}.apk`,
          `${BASE_DOWNLOAD_URL}/GlideDrop-Setup-v${version}.exe`,
          `${BASE_DOWNLOAD_URL}/GlideDrop-v${version}.exe`,
          `${BASE_DOWNLOAD_URL}/GlideDrop-v${version}.pkg`,
          `${BASE_DOWNLOAD_URL}/GlideDrop-v${version}.dmg`,
        ],
        installUrl: 'https://github.com/jakharamit44/glidedrop/releases/latest',
        releaseNotes: 'https://github.com/jakharamit44/glidedrop/blob/main/CHANGELOG.md',
        softwareRequirements:
          'Android 12 (API 31) or newer; macOS 13 Ventura or newer on Apple Silicon or Intel; Windows 10/11 x64.',
        featureList: [
          'End-to-end encrypted Browser Link & QR Share over Same Wi-Fi HTTPS (TLS 1.3) or a zero-knowledge Cloudflare Worker relay with WebCrypto AES-256-GCM',
          'Chunk-level resume across Android, macOS, and Windows for interrupted multi-gigabyte transfers',
          'Native OS integrations: macOS Finder Share Extension, Windows Explorer Send To shortcut, and Android Share Sheet & live Download storage picker',
          'USB Cable wired transfers, Same Wi-Fi (LAN) mDNS discovery, live protocol availability probing, and an interactive 3D protocol selector',
          'Bidirectional 1:1 folder and subfolder trees (up to 1,000,000 files and 64 nested levels, including empty subfolders), files, photos, videos, links, and text notes across Android, macOS, and Windows',
          'Direct 5 GHz peer-to-peer wireless transfers (~800 Mbps) without a shared Wi-Fi router',
          'No file size limits or cloud storage accounts for large 4K videos and archives',
          'End-to-end encrypted sessions with 6-digit verification codes',
          'Optional internet connection sharing on Android to keep macOS online during direct transfers',
          'Optional on-device macOS summary sidecars with Privacy Guard filtering',
        ],
        offers: {
          '@type': 'Offer',
          price: '0',
          priceCurrency: 'USD',
        },
        author: {
          '@type': 'Person',
          name: 'Amit Jakhar',
          url: 'https://github.com/jakharamit44',
        },
      },
      {
        '@type': 'FAQPage',
        '@id': `${cleanBase}/#faq`,
        mainEntity: [
          {
            '@type': 'Question',
            name: 'How do I send files between Android, Mac, and Windows without USB or cloud uploads?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Install GlideDrop on both devices and open it. Nearby Android and macOS devices discover each other directly over Bluetooth Low Energy and negotiate an encrypted high-speed 5 GHz wireless link, while devices on the same network transfer directly over encrypted local connections.',
            },
          },
          {
            '@type': 'Question',
            name: 'Does GlideDrop work in all directions across Android, macOS, and Windows?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Yes. Every platform can send and receive files, photos, videos, links, and text notes with live multi-device discovery and destination selection.',
            },
          },
          {
            '@type': 'Question',
            name: 'Is there a file size limit or cloud upload?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'There is no file size limit and zero cloud upload. Multi-gigabyte files and 4K videos stream directly from device to device.',
            },
          },
          {
            '@type': 'Question',
            name: 'Can I share files to a phone or laptop that does not have GlideDrop installed?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Yes. Tap Share via Browser Link to generate a QR code or link over Same Wi-Fi HTTPS or the zero-knowledge Cloudflare Worker relay. Your file keys remain strictly in the URL fragment and decrypt inside the browser with WebCrypto AES-256-GCM.',
            },
          },
          {
            '@type': 'Question',
            name: 'Will my Mac lose internet during direct wireless transfers?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'When Android internet sharing is enabled in Settings, macOS temporarily routes web traffic through your phone during the direct transfer and automatically restores your previous network and proxy configuration afterward.',
            },
          },
          {
            '@type': 'Question',
            name: 'How are transfers encrypted and protected against spoofing?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Every direct session uses ephemeral encryption keys, pinned device certificates, and a 6-digit confirmation code shown on both screens before accepting an unknown peer. Even when Auto-Accept is enabled on macOS for file payloads, Wi-Fi group joins still prompt for user confirmation.',
            },
          },
          {
            '@type': 'Question',
            name: 'Can I send entire folders and subfolders directly?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Yes. Pick or drag-and-drop full folders on Android, macOS, or Windows, and GlideDrop streams up to 1,000,000 nested files across 64 subfolder levels (including empty subfolders) while saving directly in Downloads/GlideDrop (unpacked 1:1 folders up to 5,000 files, or a zero-compression archive for huge 5,000+ file folders visible right in your Android file manager).',
            },
          },
          {
            '@type': 'Question',
            name: 'How should I handle macOS Gatekeeper when installing GlideDrop?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: `First verify your downloaded GlideDrop-v${version}.pkg or GlideDrop-v${version}.dmg against SHA256SUMS.txt from the official GitHub Release. Since the macOS bundle is self-signed, use System Settings -> Privacy & Security -> Open Anyway for verified builds.`,
            },
          },
          {
            '@type': 'Question',
            name: 'Does the optional macOS summary feature send private keys to the cloud?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'No. Optional file summaries are disabled by default. When enabled, a local Privacy Guard blocks .pem, .key, .env* files, SSH keys, and API tokens from cloud upload, and local mode runs offline via Apple Vision OCR and Ollama.',
            },
          },
        ],
      },
    ],
  };
}
