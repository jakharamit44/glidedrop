# GlideDrop: Direct File and Folder Sharing for Android, macOS, and Windows

GlideDrop transfers files, 1:1 folder trees, photos, videos, links, and notes directly between **Android**, **macOS**, and **Windows** without cloud servers or file size caps.

**Website:** [glidedrop.vercel.app](https://glidedrop.vercel.app/)

[![Release: v1.2.2](https://img.shields.io/badge/Release-v1.2.2-5360F5.svg)](https://github.com/jakharamit44/glidedrop/releases/latest)
[![Platform: Android 12+](https://img.shields.io/badge/Android-12%2B%20%28API%2031%2B%29-16A34A.svg)](https://github.com/jakharamit44/glidedrop/releases/latest)
[![Platform: macOS 13+](https://img.shields.io/badge/macOS-13%2B%20%28Apple%20Silicon%20%26%20Intel%29-0284C7.svg)](https://github.com/jakharamit44/glidedrop/releases/latest)
[![Platform: Windows x64](https://img.shields.io/badge/Windows-10%2F11%20x64-0078D4.svg)](https://github.com/jakharamit44/glidedrop/releases/latest)
[![License: Open-Core Dual License](https://img.shields.io/badge/License-Open--Core%20Dual-334155.svg)](LICENSE)

## Downloads (v1.2.2)

Release packages and SHA-256 verification checksums are published on [GitHub Releases](https://github.com/jakharamit44/glidedrop/releases/latest).

| Platform | Package | Size | Target Requirements | Notes |
| :--- | :--- | :--- | :--- | :--- |
| **Android** | [`GlideDrop-v1.2.2.apk`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-v1.2.2.apk) | ~11.1 MB | Android 12+ (API 31+) | Universal APK with Crystal Liquid Glass, Rust File Explorer, 5-tab Settings, LocalSend v2.2+ mTLS, and Quick Share BLE/Hotspot |
| **Windows (Installer)** | [`GlideDrop-Setup-v1.2.2.exe`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-Setup-v1.2.2.exe) | ~32.3 MB | Windows 10/11 x64 | Self-contained native Win32 DPI-aware wizard (`PerMonitorV2`, `Segoe UI`) and `jlink` Java 21 runtime |
| **Windows (Portable)** | [`GlideDrop-v1.2.2.exe`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-v1.2.2.exe) | ~32.3 MB | Windows 10/11 x64 | Standalone portable executable with bundled `jlink` Java 21 runtime |
| **macOS (PKG)** | [`GlideDrop-v1.2.2.pkg`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-v1.2.2.pkg) | ~7.0 MB | macOS 13+ (`arm64` + `x86_64`) | Ad-hoc / self-signed; installs app, Rust core library, and Finder Share Extension to `/Applications` |
| **macOS (DMG)** | [`GlideDrop-v1.2.2.dmg`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-v1.2.2.dmg) | ~8.4 MB | macOS 13+ (`arm64` + `x86_64`) | Ad-hoc / self-signed drag-and-drop disk image |
| **Checksums** | [`SHA256SUMS.txt`](https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt) | Text | All | SHA-256 checksums for package verification |

## Five Transports and Live 3D Protocol Picker

GlideDrop probes reachable transports concurrently in under 250 ms and ranks the fastest path in an interactive 3D Protocol Picker:

1. **Direct 5 GHz P2P**: Creates a direct 5 GHz Wi-Fi Direct or hotspot link across Android, macOS, and Windows (including Windows Wi-Fi Direct) without a shared router, reaching ~764–790 Mbps.
2. **Same Wi-Fi (LAN)**: Zero-config mDNS discovery (`_glidedrop._tcp.`) paired with `/24` unicast subnet sweeps so peers remain reachable even when routers filter UDP broadcasts.
3. **USB Cable**: Wired transfers over USB NCM/RNDIS Ethernet and loopback-authenticated ADB tunnels (`127.0.0.1:52389` / `52390`) with pinned mTLS certificates and automatic Android app launch when GlideDrop is closed.
4. **Bluetooth LE (BLE)**: Nearby discovery, P2P group bootstrap, and direct fallback for small items.
5. **QR & Browser Link Share (In-App or Any Browser)**: Sends staged files via QR code or share link over **Same Wi-Fi HTTPS (TLS 1.3 with `#c=` leaf certificate pinning)** or the **Cloudflare Zero-Knowledge E2EE Relay**, with keys kept in the `#k=` URL fragment, optional **PBKDF2-HMAC-SHA256** PIN protection (100,000 iterations, 5-attempt lockout), QR PNG sharing/saving, live download speed, Cancel Download controls, and a background-safe `Browser Link Active` banner. Scan a QR code or paste a share link inside GlideDrop on Android, macOS, or Windows to decrypt and save files directly in-app without opening a browser—or open the link in any web browser on devices without GlideDrop installed.

## Quick Share & LocalSend v2.2+ Interop

GlideDrop discovers and exchanges files and text directly with nearby third-party sharing apps across **Android**, **macOS**, and **Windows**:

* **Quick Share Interoperability**: Send and receive files and text with Google and Samsung Quick Share devices using UKEY2 encryption and 4-digit pairing PIN verification. Works over Same Wi-Fi (mDNS) across all platforms, and on Android also adds BLE GATT discovery (`0xFEF3`), Bluetooth RFCOMM, and Wi-Fi Hotspot Bandwidth Upgrade (BWU). Incoming transfers enforce a 100 GiB aggregate cap and atomic staged publishing with rollback on failure.
* **LocalSend v2.1 / v2.2+ Interoperability**: Discover, send to, and receive from Official LocalSend apps over HTTPS with mutual TLS client-certificate auth and server fingerprint verification, optional PIN support, multicast/mDNS discovery, instant cross-platform receiver/sender cancellation, and cancellation-safe file publishing.
* **Protocol Badges & Deduplication**: Interop peers display clear protocol badges, deduplicate across discovery paths, and support pinning a favorite peer for fast repeat sends.

## 1:1 Folder and Subfolder Transfers

Pick or drop entire directory trees on Android, macOS, and Windows. GlideDrop streams up to **1,000,000 files** across **64 nested subfolder levels** (including empty subfolders) and recreates the exact structure on arrival without zipping or flattening paths.

```text
Sender (macOS / Windows / Android)       Receiver (Exact 1:1 Mirror)
Project_Assets/                          Project_Assets/
├── design/                              ├── design/
│   └── hero.fig                         │   └── hero.fig
├── builds/                              ├── builds/
│   └── android/                         │   └── android/
│       └── app-release.apk              │       └── app-release.apk
├── media/raw/                           ├── media/raw/
│   └── clip_01.mov                      │   └── clip_01.mov
└── empty_exports/  ───────────────────▶ └── empty_exports/
```

* **Direct `Downloads/GlideDrop` storage on Android**: Folders up to 5,000 files unpack 1:1 directly inside `Downloads/GlideDrop` (with `.nomedia` media control). Folders above 5,000 files stream at full speed into a zero-compression `Downloads/GlideDrop/<folder>.zip` so Android file managers display the entire tree right away.
* **Coalesced 1 MiB streaming & low RAM**: Bounded write pools sustain throughput during bursts of small files and clean up partial trees in the background on cancel.

## Built-in Rust File Explorer & Instant Fuzzy Search

Open the **Files** tab on **Android**, **macOS**, and **Windows** to browse, search, organize, and share directly from GlideDrop:

* **Parallel streaming fuzzy search**: Shallow-first multi-threaded traversal with match-span highlighting, instant cancellation, and a `This folder` / `All roots` toggle (with overlapping-root pruning and hit deduplication).
* **Full file management & direct sharing**: Natural sorting, List and Grid views, multi-select **Send**, **Queue**, and **Share via Browser Link**, QuickLook/external open, folder creation, atomic no-clobber rename, and safe Trash/delete.
* **3-tier Android storage access**: Uses the native Rust engine when All Files Access is granted, falls back cleanly to MediaStore and System Picker otherwise, labels `/Android/data` and `/Android/obb` as restricted, and pairs a two-mode mobile Home/Browse layout with persistent keyboard focus (`ImeAction.Search`).

## Key Capabilities

* **Redesigned 5-Tab Settings Panel**: Organized into **General**, **Sharing**, **Security**, **Storage**, and **About** across Android, macOS, and Windows with a unified 5-slot mobile bar, Day/Dark contrast, and keyboard/accessibility semantics.
* **Shared Native Rust Core Engine**: Consolidates protocol framing, streaming codecs, resume bitmaps, Quick Share UKEY2 and LocalSend v2.1 / v2.2+ interop, Browser Share E2EE framing, and desktop mutual-TLS transport behind shared JNI and macOS C-FFI libraries.
* **Chunk-Level 2 MiB Resume**: Tracks completed 2 MiB chunks across Android, macOS, and Windows so interrupted multi-gigabyte transfers resume from the last verified offset.
* **Native OS Share Integrations**: Send directly from the macOS **Finder Share Extension** (`GlideDropShare.appex` via `glidedrop://`), Windows Explorer **Send to GlideDrop**, or Android's **Share Sheet**.
* **Android Live `Download` Picker**: Opens Android ExternalStorage `Download` directories directly so un-indexed downloads and archives appear without waiting for MediaStore scans.
* **Cellular-First Mac Internet Sharing Proxy**: Keeps macOS online over Android cellular data during direct 5 GHz transfers with 3-second Wi-Fi failover, then restores prior Wi-Fi and proxy settings afterward.
* **Pinned Favorite Peer & Productivity**: Pin a favorite nearby peer, paste clipboard images or text directly with `Cmd+V` / `Ctrl+V`, stage inline text or URLs, copy received items from History, and enable optional **Auto-Relay** fallback when direct paths are unavailable.
* **Customizable Liquid Glass UI (Frosted & Crystal) & Accessibility**: Switch between **Frosted** and **Crystal** refractive droplet Liquid Glass styles with adaptive Day/Night studio backdrops, adjust intensity (`0%–100%`, or `Off` / `Balanced` / `Max`), and choose Background Styles (`Waves`, `Classic`, `Clean`), with OS-aware reduced motion, VoiceOver/TalkBack labels, progress semantics, and full Unicode filename preservation.
* **Verified Cryptography**: Direct peer sessions use ephemeral key agreement, pinned TLS certificates, and 6-digit confirmation codes. Native Same Wi-Fi QR/Link receivers pin the leaf TLS certificate SHA-256 (`#c=`) before any request or file data is sent. Browser Share derives domain-separated SHA-256 subkeys (`glidedrop-enc-v1:` / `glidedrop-auth-v1:`) for WebCrypto AES-256-GCM and HMAC-SHA256 verification, with optional PBKDF2-HMAC-SHA256 PIN hardening (100,000 iterations, 5-attempt lockout).
* **SHA-256-Verified In-App Updates**: Optional auto-check in Settings checks GitHub Releases for newer builds, supports cancellable downloads with clear non-cancellable SHA-256 verification state, and verifies downloaded packages against `SHA256SUMS.txt` before installation.
* **Clear Cache in Settings**: Removes temporary staging and resume cache files directly from Settings.

## Quick Start

1. Install GlideDrop on at least two devices (**Android**, **macOS**, or **Windows**) from [GitHub Releases](https://github.com/jakharamit44/glidedrop/releases/latest).
2. Verify each downloaded file against [`SHA256SUMS.txt`](https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt) before running:
   * **macOS**: Community macOS builds are ad-hoc / self-signed. Verify `SHA256SUMS.txt` first, then open via **System Settings > Privacy & Security > Open Anyway**. Allow Bluetooth, Local Network, and Location Services (used by macOS solely to read Wi-Fi SSIDs during direct transfers; location is never stored or sent).
   * **Android**: Allow nearby devices, Wi-Fi, and notification permissions when prompted.
3. Open GlideDrop on both devices, pick files or folders (or share from Finder / Explorer / Android Share Sheet), select a peer or transport in the Protocol Picker, and confirm the 6-digit verification code on first pairing.

## Comparison

| Method | Same Wi-Fi Needed? | USB Cable? | Typical Speed | File Size Cap |
| :--- | :--- | :--- | :--- | :--- |
| **GlideDrop** | Optional (Direct P2P, LAN, or Relay) | Optional (Wireless or wired USB mode) | ~800 Mbps (5 GHz) | None (100 GiB Quick Share cap) |
| **USB / MTP** | No | Yes | 160–320 Mbps | None |
| **Cloud Drives / Chat** | Internet on both | No | Upload speed bound | 2–15 GB |

## FAQ

**Where do received files get saved?**
macOS saves files to `~/Downloads`. Windows saves files to your user `Downloads` directory. On Android, everything saves directly to `Downloads/GlideDrop`: single files and folders up to 5,000 files extract 1:1, while folders above 5,000 files stream into a zero-compression `Downloads/GlideDrop/<folder>.zip`.

**Can I send files directly to Quick Share or LocalSend devices?**
Yes. GlideDrop supports native Quick Share (UKEY2 + 4-digit pairing PIN over Same Wi-Fi, plus BLE GATT `0xFEF3`, RFCOMM, and Hotspot BWU on Android) and LocalSend v2.1 / v2.2+ (mutual TLS client-certificate auth, server fingerprint pinning, optional PIN, and instant cancellation) across Android, macOS, and Windows.

**Can I send files to a device that does not have GlideDrop installed?**
Yes. Stage your files and select **Share via Browser Link** to open a QR code and link over **Same Wi-Fi HTTPS (TLS 1.3)** or the **Cloudflare Zero-Knowledge E2EE Relay**, with an optional **PBKDF2-HMAC-SHA256** PIN (100,000 iterations, 5-attempt lockout). The session stays live in a background-safe `Browser Link Active` banner.

**Can I enable optional AI summaries on macOS?**
Yes. Summary sidecar generation is off by default in macOS Settings. Privacy Guard blocks `.pem`, `.key`, `.env*`, SSH keys, and API tokens from cloud upload, and local mode runs offline via Apple Vision OCR and Ollama.

## Security and Support

* **Security Policy**: Read [SECURITY.md](SECURITY.md) before transferring sensitive data or to report vulnerabilities privately.
* **Release Notes**: See [CHANGELOG.md](CHANGELOG.md).
* **Contributing**: Read [CONTRIBUTING.md](CONTRIBUTING.md) for UI/documentation contributions and issue guidelines.

## Architecture and Licensing (Open-Core)

GlideDrop uses an **Open-Core Dual License** model:

* **UI Shells and Documentation (MIT)**: Platform UI modules and user-facing documentation are licensed under the MIT License ([LICENSE](LICENSE)).
* **GlideDrop Core (Proprietary)**: The high-speed transport engine, wire protocol, cryptography, and packaged core runtime binaries are proprietary software licensed under [`CORE_LICENSE`](CORE_LICENSE). All rights reserved.

When building the macOS, Android, or Windows UI shells from this repository, fetch and verify the prebuilt GlideDrop Core package first:

```sh
./scripts/fetch-core.sh   # or: make fetch-core
GLIDEDROP_USE_PREBUILT_CORE=1 ./apps/macos/Scripts/build.sh
```

---

*AirDrop and macOS are trademarks of Apple Inc. Android and Quick Share are trademarks of Google LLC. Windows is a trademark of Microsoft Corporation. GlideDrop is an independent project and is not affiliated with, endorsed by, or sponsored by Apple Inc., Google LLC, or Microsoft Corporation.*
