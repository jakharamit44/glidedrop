# GlideDrop — Fast, Direct File Sharing Across Android, macOS, and Windows

GlideDrop transfers files, **entire folders with nested subfolders**, photos, videos, links, and notes directly between **Android**, **macOS**, and **Windows** without cloud uploads, USB cables, or file size limits.

**Website:** [jakharamit44.github.io/glidedrop](https://jakharamit44.github.io/glidedrop/)

[![Release: v1.1.4](https://img.shields.io/badge/Release-v1.1.4-5360F5.svg)](https://github.com/jakharamit44/glidedrop/releases/latest)
[![Platform: Android 12+](https://img.shields.io/badge/Android-12%2B%20%28API%2031%2B%29-16A34A.svg)](https://github.com/jakharamit44/glidedrop/releases/latest)
[![Platform: macOS 13+](https://img.shields.io/badge/macOS-13%2B%20%28Apple%20Silicon%20%26%20Intel%29-0284C7.svg)](https://github.com/jakharamit44/glidedrop/releases/latest)
[![Platform: Windows x64](https://img.shields.io/badge/Windows-10%2F11%20x64-0078D4.svg)](https://github.com/jakharamit44/glidedrop/releases/latest)
[![License: Open-Core Dual License](https://img.shields.io/badge/License-Open--Core%20Dual-334155.svg)](LICENSE)

## Downloads (v1.1.4)

Official release packages and SHA-256 verification checksums are published on [GitHub Releases](https://github.com/jakharamit44/glidedrop/releases/latest).

| Platform | Package | Target Requirements | Notes |
| :--- | :--- | :--- | :--- |
| **Android** | [`GlideDrop-v1.1.4.apk`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-v1.1.4.apk) | Android 12+ (API 31+) | Universal APK for Android phones and tablets |
| **Windows (Installer)** | [`GlideDrop-Setup-v1.1.4.exe`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-Setup-v1.1.4.exe) | Windows 10/11 x64 | Self-contained installer (no separate Java install required) |
| **Windows (Portable)** | [`GlideDrop-v1.1.4.exe`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-v1.1.4.exe) | Windows 10/11 x64 | Standalone portable executable |
| **macOS (PKG)** | [`GlideDrop-v1.1.4.pkg`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-v1.1.4.pkg) | macOS 13+ (Universal `arm64` + `x86_64`) | Installs GlideDrop to `/Applications` |
| **macOS (DMG)** | [`GlideDrop-v1.1.4.dmg`](https://github.com/jakharamit44/glidedrop/releases/latest/download/GlideDrop-v1.1.4.dmg) | macOS 13+ (Universal `arm64` + `x86_64`) | Drag-and-drop image |
| **Checksums** | [`SHA256SUMS.txt`](https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt) | All | SHA-256 checksums for package verification |

## Flagship Feature: 1:1 Folder & Subfolder Transfers

Send an entire project, photo library, or nested directory directly between **Android**, **macOS**, and **Windows** — **zero zipping, zero flattening, zero manual extraction**. GlideDrop recreates the exact folder tree and every nested subfolder (including empty subfolders) 1:1 on the receiving device, built to handle up to **1,000,000 files** and **64 subfolder levels**.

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

* **High-Scale Streaming & Low RAM**: Coalesced 1 MiB streaming blocks and bounded write pools transfer tens of thousands of small files without ballooning memory.
* **Visible Directly in `Downloads/GlideDrop` on Android**: Every received file and folder is saved directly inside `Downloads/GlideDrop` (visible immediately in Samsung My Files, Google Files, and any Android file manager). Folders up to 5,000 files extract directly as 1:1 folders, and massive folders over 5,000 files stream at full speed into a zero-compression `Downloads/GlideDrop/<folder>.zip` preserving every nested and empty subfolder (1 tap to browse or extract right in your file manager).
* **Live File Progress & Instant Cancel**: Tracks live file counts during tiny-file bursts and cleans up partial folders cleanly in the background if cancelled.
* **One-Tap Folder Picker Everywhere**: Use **Send Folder & Subfolders** on Android, macOS (`NSOpenPanel` / Finder), or Windows Desktop (drag-and-drop or tray).

## Highlights

* **Encrypted Browser Link & QR Share (No App Required for Receiver)**: Share staged files to any phone, tablet, or computer via QR code or link over **Same Wi-Fi HTTPS (TLS 1.3)** or a **zero-knowledge Cloudflare Worker relay**. Browser downloads decrypt locally using **WebCrypto AES-256-GCM** with domain-separated keys kept strictly in the URL fragment (`#k=`).
* **Chunk-Level Transfer Resume**: Automatically tracks completed chunks across Android, macOS, and Windows so interrupted large transfers resume cleanly without re-sending finished data.
* **Native OS Share Integrations**: Send files directly from the macOS **Finder Share Extension**, Windows Explorer **Send to GlideDrop**, or Android's system **Share Sheet**, plus live ExternalStorage browsing in Android's **Files** picker for un-indexed downloads and archives.
* **USB Cable, Same Wi-Fi (LAN) & Live Protocol Selector**: Choose **USB Cable** (wired USB Ethernet/NCM or ADB tunnel with end-to-end certificate pinning), **Same Wi-Fi** (zero-config mDNS discovery + direct LAN streaming without dropping Wi-Fi), **5 GHz Wi-Fi Direct**, or **Bluetooth LE** from an interactive 3D Choose Protocol sheet with live per-device availability probing and automatic recommendation.
* **Full Folder & Subfolder Trees (1:1)**: Pick or drop entire folders on Android, macOS, and Windows to recreate the exact folder and subfolder hierarchy on the receiving device — including empty subfolders — up to **1,000,000 files** and **64 subfolder levels**.
* **Cross-Platform Ecosystem**: Share directly between Android, macOS, and Windows with live device discovery and multi-device target selection.
* **No Shared Router Required (Android ↔ Mac)**: Nearby discovery connects Android and macOS over a direct 5 GHz wireless link when no shared Wi-Fi network is available, with automatic fallback for small items.
* **High-Speed Desktop & LAN Transfers**: Fast local transfers between macOS, Windows, and Android devices on the same Wi-Fi or wired network (~800 Mbps on 5 GHz links).
* **No File Size Limit**: Stream single photos, multi-gigabyte 4K videos, APKs, archives, links, or text notes directly from device to device.
* **End-to-End Encrypted & Verified**: Ephemeral session keys, encrypted connections, and interactive 6-digit verification codes prevent silent spoofing or unauthorized transfers.
* **Responsive Desktop & Mobile UI**: Tokenized Liquid Glass Send, Receive, History, and Settings views tuned consistently for both Day and Night modes across phones, laptops, and monitors.

## Quick Start

1. Install GlideDrop on at least two devices (**Android**, **macOS**, or **Windows**) from [GitHub Releases](https://github.com/jakharamit44/glidedrop/releases/latest).
2. Always verify your downloaded file against [`SHA256SUMS.txt`](https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt) before launching.
   * **macOS note**: The current macOS build is self-signed. After verifying the checksum, open it via **System Settings > Privacy & Security > Open Anyway** if Gatekeeper prompts. Allow Bluetooth, Local Network, and Location Services (used by macOS solely to read Wi-Fi network names during direct transfers; your location is never stored or transmitted).
   * **Android note**: Allow nearby device, Wi-Fi, and notification permissions when prompted so background transfers and Share Sheet integration work reliably.
3. Open GlideDrop on both devices, select your files (or share from Android's Share Sheet / drag-and-drop on Desktop), pick the destination device, and confirm the 6-digit verification code on first connection.

## Comparison

| Method | Same Wi-Fi Needed? | USB Cable? | Typical Speed | File Size Cap |
| :--- | :--- | :--- | :--- | :--- |
| **GlideDrop** | Optional (Direct BLE/Wi-Fi or LAN) | No | ~800 Mbps (5 GHz) | None |
| **USB / MTP** | No | Yes | 160–320 Mbps | None |
| **Cloud Drives / Chat** | Internet on both | No | Upload speed bound | 2–15 GB |

## FAQ

**Where do received files get saved?**
macOS saves files to `~/Downloads`. Windows saves files to your user `Downloads` directory. On Android, everything saves directly to `Downloads/GlideDrop` (visible immediately in Samsung My Files, Google Files, and any file manager): single files and folders up to 5,000 files extract as 1:1 folders with automatic media indexing, while massive folders over 5,000 files stream directly into a zero-compression `<folder>.zip` ready to browse or extract with one tap.

**Can I transfer folders directly?**
Yes. Select or drag-and-drop entire folders on Android, macOS, or Windows and GlideDrop streams all nested files and subfolders (including empty subfolders, up to 1,000,000 files / 64 levels) directly while recreating the exact 1:1 folder hierarchy on the receiving device.

**How do I keep internet access on Mac during direct Android ↔ Mac transfers?**
Enable internet sharing during direct transfers in Android **Settings**; macOS automatically applies temporary routing during the transfer and restores your previous settings afterward.

**Can I send files to a device that does not have GlideDrop installed?**
Yes. Stage your files and choose **Share via Browser Link** to generate a QR code and link for **Same Wi-Fi HTTPS** or the **zero-knowledge Cloudflare Worker relay**. Encryption keys stay inside the `#k=` URL fragment and decryption runs inside the receiver's browser via WebCrypto AES-256-GCM.

**Can I enable optional AI summaries on macOS?**
Yes. On-device OCR / local summary generation is off by default and can be toggled inside GlideDrop Settings on macOS. Private keys, `.env*` files, and token-bearing documents are automatically blocked from cloud upload.

## Security & Support

* **Security Policy**: Read [SECURITY.md](SECURITY.md) before transferring sensitive data and to report vulnerabilities privately.
* **Release Notes**: See [CHANGELOG.md](CHANGELOG.md).
* **Contributing**: Read [CONTRIBUTING.md](CONTRIBUTING.md) for UI/documentation contributions and issue guidelines.

## Architecture & Licensing (Open-Core)

GlideDrop uses an **Open-Core Dual License** model:

* **UI Shells & Documentation (MIT)**: The platform UI modules and user-facing documentation are open under the MIT License ([LICENSE](LICENSE)).
* **GlideDrop Core (Proprietary)**: The high-speed transport engine, wire protocol, cryptography, and packaged core runtime binaries are proprietary software licensed under [`CORE_LICENSE`](CORE_LICENSE). All rights reserved.

When building the macOS, Android, or Windows UI shells from this public repository, fetch and verify the prebuilt GlideDrop Core package first:

```sh
./scripts/fetch-core.sh   # or: make fetch-core
GLIDEDROP_USE_PREBUILT_CORE=1 ./apps/macos/Scripts/build.sh
```

---

*AirDrop and macOS are trademarks of Apple Inc. Android and Quick Share are trademarks of Google LLC. Windows is a trademark of Microsoft Corporation. GlideDrop is an independent project and is not affiliated with, endorsed by, or sponsored by Apple Inc., Google LLC, or Microsoft Corporation.*
