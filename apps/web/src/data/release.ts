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
  const versionFile = candidates.find((candidate) => fs.existsSync(candidate));
  if (!versionFile) throw new Error(`VERSION file not found (checked: ${candidates.join(', ')})`);

  const value = fs.readFileSync(versionFile, 'utf8').trim();
  if (!/^(?:0|[1-9]\d{0,5})\.(?:0|[1-9]\d?)\.(?:0|[1-9]\d?)$/.test(value)) {
    throw new Error(`VERSION must match MAJOR.MINOR.PATCH (minor/patch 0..99): ${value}`);
  }
  if (Number(value.split('.')[0]) > 209999) {
    throw new Error(`VERSION major must be at most 209999 for Android versionCode encoding: ${value}`);
  }
  return value;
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
  siteBaseUrl: string = 'https://glidedrop.vercel.app',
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
          'Direct peer-to-peer file and folder transfer with a built-in Rust File Explorer across Android, macOS, and Windows (plus Quick Share and LocalSend v2.2+ mutual-TLS interop) over 5 GHz Wi-Fi Direct, Same Wi-Fi, USB cable with Android auto-launch, BLE, and hardened end-to-end encrypted browser links.',
        applicationCategory: 'UtilitiesApplication',
        applicationSubCategory: 'Peer-to-Peer File Transfer',
        operatingSystem: 'Android 12+, macOS 13+, Windows 10/11 x64',
        softwareVersion: version,
        datePublished: '2027-01-01',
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
          'Built-in Rust File Explorer & instant fuzzy search across Android, macOS, and Windows: parallel shallow-first streaming search with match highlighting, instant cancellation, This folder / All roots toggle with overlapping-root pruning, natural sort, List and Grid views, QuickLook/external open, folder creation, atomic no-clobber rename, safe Trash/delete, multi-select Send/Queue/Browser Link sharing, and 3-tier Android storage access with persistent mobile search focus',
          'Five transports with a Live 3D Protocol Picker: Direct 5 GHz P2P (including Windows Wi-Fi Direct), Same Wi-Fi (mDNS + /24 unicast sweep), USB Cable (NCM/RNDIS + ADB loopback ports 52389/52390 with automatic Android app launch), Bluetooth LE, and Browser QR & Link Share',
          'Quick Share and LocalSend v2.1 / v2.2+ interoperability across Android, macOS, and Windows: UKEY2 encryption + 4-digit pairing PIN (plus Android BLE GATT 0xFEF3, RFCOMM, and Hotspot BWU), LocalSend mutual TLS client-certificate auth + server fingerprint pinning + optional PIN + instant cross-platform cancellation, protocol badges, and peer deduplication',
          'Browser QR & Link Share over Same Wi-Fi HTTPS (TLS 1.3 with #c= leaf cert pinning) or bounded Cloudflare Zero-Knowledge E2EE Relay (512 global / 32 per-source / 8 per-room, O(1) 6,000 msgs/min rate limit, 30-min auto-renewing leases) with built-in QR scanner, direct in-app encrypted download, Cancel Download, live download speed, optional PBKDF2-HMAC-SHA256 PIN (100,000 iterations, 5-attempt lockout), and a background-safe Browser Link Active banner',
          '1:1 folder and subfolder trees up to 1,000,000 files and 64 nested levels (including empty subfolders) saved directly in Downloads/GlideDrop',
          'Chunk-level 2 MiB resume across Android, macOS, and Windows for interrupted transfers',
          'Pinned favorite peer, Cmd+V / Ctrl+V clipboard image and text paste staging, inline text/URL staging, History clipboard copy, and optional Auto-Relay fallback',
          'Native OS integrations: macOS Finder Share Extension, Windows Explorer Send To, and Android Share Sheet plus live Download storage picker',
          'Cellular-first Mac Internet Sharing Proxy with 3-second Wi-Fi failover and automatic network/proxy restoration',
          'Redesigned 5-tab Settings panel (General, Sharing, Security, Storage, About) with Frosted & Crystal refractive Liquid Glass styles, adaptive Day/Night studio backdrops, adjustable intensity (0% to 100%), selectable Background Styles (Waves, Classic, Clean), OS-aware reduced motion, VoiceOver/TalkBack labels, and full Unicode filename preservation',
          'Compact packages powered by a shared native Rust core engine (JNI + macOS C-FFI): ~11.1 MB universal APK, ~7.0 MB macOS .pkg / ~8.4 MB .dmg (ad-hoc / self-signed community builds), and ~32.3 MB self-contained Win64 Setup & Portable .exe with native Win32 DPI-aware wizard and jlink Java 21 runtime',
          'End-to-end encrypted sessions with pinned device certificates, 6-digit verification codes, strict archive validation before publish, and cancellable SHA-256-verified in-app updates against SHA256SUMS.txt',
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
            name: 'How do I send files between Android, Mac, and Windows without cloud uploads?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Install GlideDrop on both devices and open it. Nearby devices discover each other over BLE, mDNS, /24 unicast sweeps, or USB cable (NCM/RNDIS and ADB loopback ports 52389/52390), and the Live 3D Protocol Picker selects the fastest available route across 5 GHz P2P, Same Wi-Fi, USB, or BLE.',
            },
          },
          {
            '@type': 'Question',
            name: 'Does GlideDrop work in all directions across Android, macOS, and Windows?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Yes. Every platform can send and receive 1:1 folder trees, files, photos, videos, links, and text notes with live multi-device discovery and destination selection.',
            },
          },
          {
            '@type': 'Question',
            name: 'Is there a file size limit or cloud upload?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'There is no file size limit and zero cloud upload. Multi-gigabyte files and 4K videos stream directly from device to device with chunk-level 2 MiB resume.',
            },
          },
          {
            '@type': 'Question',
            name: 'Can I send files directly to Quick Share or LocalSend devices?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Yes. GlideDrop supports native Quick Share (UKEY2 encryption + 4-digit pairing PIN over Same Wi-Fi mDNS across Android, macOS, and Windows, plus BLE GATT 0xFEF3, Bluetooth RFCOMM, and Hotspot BWU on Android) and LocalSend v2.1 / v2.2+ (mutual TLS client-certificate auth, server fingerprint pinning, optional PIN, and instant cancellation).',
            },
          },
          {
            '@type': 'Question',
            name: 'Can I share files to a phone or laptop that does not have GlideDrop installed?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Yes. Tap Share via Browser Link to generate a QR code or link over Same Wi-Fi HTTPS (TLS 1.3) or the Cloudflare Zero-Knowledge E2EE Relay. Keys stay in the URL fragment, decrypt inside the browser via WebCrypto AES-256-GCM with domain-separated SHA-256 subkeys, support an optional PBKDF2-HMAC-SHA256 PIN (100,000 iterations, 5-attempt lockout), and stay active in a background-safe banner.',
            },
          },
          {
            '@type': 'Question',
            name: 'Will my Mac lose internet during direct wireless transfers?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'When Android internet sharing is enabled in Settings, the cellular-first Mac Internet Sharing Proxy routes web traffic through your phone with 3-second Wi-Fi failover and restores your previous network and proxy configuration afterward.',
            },
          },
          {
            '@type': 'Question',
            name: 'How are transfers encrypted and protected against spoofing?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Every direct session uses ephemeral encryption keys, pinned device certificates, and a 6-digit verification code shown on both screens before accepting an unknown peer. Wi-Fi group joins always prompt for user confirmation.',
            },
          },
          {
            '@type': 'Question',
            name: 'Can I send entire folders and subfolders directly?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Yes. Pick or drag-and-drop full folders on Android, macOS, or Windows. GlideDrop streams up to 1,000,000 nested files across 64 subfolder levels (including empty subfolders) and saves directly to Downloads/GlideDrop (unpacked 1:1 folders up to 5,000 files, or a zero-compression archive above 5,000 files on Android).',
            },
          },
          {
            '@type': 'Question',
            name: 'How should I handle macOS Gatekeeper when installing GlideDrop?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: `Verify your downloaded GlideDrop-v${version}.pkg or GlideDrop-v${version}.dmg against SHA256SUMS.txt from the official GitHub Release first. Community macOS builds are ad-hoc (self-signed); open via System Settings -> Privacy & Security -> Open Anyway.`,
            },
          },
          {
            '@type': 'Question',
            name: 'How does the built-in Rust File Explorer work across platforms?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'Open the Files tab on Android, macOS, or Windows to browse local folders and drives, run parallel streaming fuzzy search with This folder or All roots (overlapping roots are pruned automatically), preview or open files, create folders, rename or delete safely, and send selected items over nearby transports or Browser Links. On Android, granting All Files Access unlocks native Rust browsing; otherwise it falls back to MediaStore and the System Picker.',
            },
          },
          {
            '@type': 'Question',
            name: 'How do in-app updates verify downloaded packages?',
            acceptedAnswer: {
              '@type': 'Answer',
              text: 'When auto-check is enabled in Settings, GlideDrop checks GitHub Releases for newer versions and verifies downloaded installers and packages against SHA256SUMS.txt before installing.',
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
