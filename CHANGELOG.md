# Changelog

All notable user-facing changes to GlideDrop are documented in this file.

## [v1.2.2] - 2027-01-01

Full-stack **end-to-end security hardening**, comprehensive **UI, Liquid Glass, accessibility, and motion polish** across Android, macOS, Windows, and Web, and GPU pass optimization for macOS Crystal droplet rims.

### Highlights
* **Security Hardening Across All Stacks**: Enforced TLS 1.3 and stricter fail-closed mTLS/pin checks across Rust, KMP/JVM, and macOS; hardened Unix IPC UID validation and Browser Share secret scrubbing; tightened Cloudflare relay quotas, origin checks, and secret handling; hardened Web `/receive` CSP, event-listener lifecycle, and IPv6/reserved relay filtering; and strengthened script/updater safety checks.
* **UI, Accessibility & Reduced-Motion Overhaul**: Added outer WCAG 1.4.11 focus rings and `>= 3:1` control/track/icon contrast across Day/Night Frosted & Crystal themes on KMP, macOS, and Web. Completed Escape modal dismissal across 9 macOS sheets/ShareExtension, keyboard navigation on `crystalGlassSlider` and File Explorer rows, VoiceOver/TalkBack labels/hints/live regions/announcements, `role="radiogroup"` mode pickers with Arrow key wrapping on Web, `320px` and `200%` zoom reflow guards, `forced-colors`/`prefers-contrast` support, and full OS reduced-motion gating.
* **Performance & Rendering Polish**: Hoisted `LocalAnimatorsEnabled` + cached desktop animator reads, migrated KMP press modifiers to `ModifierNodeElement`, deferred animated reads into draw/graphicsLayer phases, added `Lazy*` `contentType` reuse, bumped `DsType.labelSm` to `12.sp` with a shared `TextStyle.tnum()` helper, fixed nested double-glass in the macOS dock, throttled hidden-window macOS timers/`TimelineView`, and removed offscreen `.blur`/`.mask` passes from `MacCrystalDropletRimOverlay`.

## [v1.2.1] - 2026-12-29

Added **Frosted & Crystal** refractive Liquid Glass styles with adaptive studio backdrops across all platforms, **LocalSend v2.2+** mutual-TLS compatibility with instant cross-platform cancellation, **USB ADB auto-launch** on Android, and cross-stack security, performance, and dependency hardening.

### Highlights
* **Frosted & Crystal Liquid Glass with Adaptive Studio Backdrops**: Added selectable **Frosted** and **Crystal** refractive droplet Liquid Glass styles across **Android**, **macOS** (macOS 26 `.clear` optics), **Windows**, and **Web** (landing page and `/receive`), paired with adaptive Day/Night studio backdrops, WCAG AA contrast tokens, Safari `-webkit-backdrop-filter` support, mobile drawer focus restoration, and dead UI cleanup.
* **LocalSend v2.2+ Mutual TLS & Instant Cross-Platform Cancel**: Added cached self-signed EC P-256 client TLS certificate authentication in both Rust and JVM engines so sends succeed against Official LocalSend v2.2+ peers (which require client certificates), accepted `2xx` upload responses, fixed macOS FFI outcome parsing (`status: "success"`) with live outgoing speed/ETA, wired instant receiver-side cancellation across Rust, Android, Windows/Desktop, and macOS, eliminated ~20s cancel lag via immediate TCP RST (`setSoLinger`), replaced raw TLS `close_notify` errors with clean cancellation messages, stopped macOS UI flicker, and deduplicated Android Mac peers.
* **USB Cable Auto-Launch on Android**: Sending over USB from macOS automatically launches GlideDrop on connected Android devices when closed while preserving full pinned TLS verification, and filters out non-GlideDrop ADB devices.
* **Security, Performance & Dependency Hardening**: Hardened the Cloudflare Worker relay (Workers Free-plan compatible), Web E2EE receiver, Rust Browser Share LAN CSP nonces and strict `Host` header validation, macOS/KMP/Rust security boundaries, and release/CI gates (GitHub Actions now run exclusively in the private monorepo). Upgraded `serde_json` and web overrides (`domutils@4.1.2`, `css-select@7.0.0`) to resolve all npm audit and Dependabot alerts (0 vulnerabilities), and optimized Rust explorer, crypto/WebSocket hot paths, I/O buffers, and KMP control streams.

## [v1.2.0] - 2026-12-21

Added a built-in **Rust File Explorer & Instant Fuzzy Search**, redesigned the **5-Tab Settings Panel** across **Android**, **macOS**, and **Windows**, and expanded the **native Rust core engine** across shared transports and file operations.

### Highlights
* **Built-in Rust File Explorer & Instant Fuzzy Search**: Browse device folders and removable volumes across Android, macOS, and Windows with parallel shallow-first streaming search, match-span highlighting, instant cancellation, `This folder` / `All roots` toggle (with overlapping-root pruning and hit deduplication), natural sorting, List and Grid views, multi-select send/queue/Browser Link sharing, QuickLook and external open, folder creation, atomic no-clobber rename, and safe Trash/delete. On Android, uses a 3-tier access model (All Files Access, MediaStore fallback, and System Picker) with a two-mode mobile Home/Browse layout, persistent search-bar keyboard focus with `ImeAction.Search`, and `Restricted by Android` labeling for `/Android/data` and `/Android/obb`.
* **Redesigned 5-Tab Settings Panel**: Reorganized Settings into **General**, **Sharing**, **Security**, **Storage**, and **About** across Android, macOS, and Windows, featuring a unified 5-slot segmented bar on mobile (all 5 tabs visible with zero clipping), high-contrast Day and Dark styling, and keyboard/accessibility semantics.
* **Expanded Native Rust Core Engine**: Consolidated protocol framing, streaming codecs, resume bitmaps, Quick Share UKEY2 and LocalSend v2.1 interop, Browser Share E2EE crypto/relay framing, and desktop mutual-TLS transport behind shared JNI and macOS C-FFI libraries for faster, more consistent cross-platform behavior.

## [v1.1.8] - 2026-12-20

Added **Quick Share** and **LocalSend v2.1** cross-platform interoperability, productivity upgrades, end-to-end security and transfer reliability hardening, OS-aware reduced motion and accessibility improvements, and stricter CI/release verification.

### Highlights
* **Quick Share & LocalSend v2.1 Interoperability**: Discover, send to, and receive from native Google/Samsung Quick Share devices (UKEY2 encryption + 4-digit pairing PIN, Same Wi-Fi mDNS across Android/macOS/Windows, plus Android BLE GATT `0xFEF3`, Bluetooth RFCOMM, and Wi-Fi Hotspot BWU) and LocalSend v2.1 apps (HTTPS + TLS certificate fingerprint verification + optional PIN + multicast/mDNS). Added protocol badges, peer deduplication, and self-echo filtering.
* **Productivity & UX Upgrades**: Added pinned favorite peer support, `Cmd+V` / `Ctrl+V` clipboard image and text paste staging, inline text/URL staging, History clipboard copy, optional auto-relay fallback, non-RFC1918 same-subnet Wi-Fi support, macOS Finder Share Extension empty-state recovery and layout constraints, full Unicode filename preservation (including surrogate-pair-safe truncation), and cancellable update downloads with explicit non-cancellable SHA-256 verification state.
* **Security & Transfer Reliability Hardening**: Added `#c=` leaf TLS certificate SHA-256 pinning for native Same Wi-Fi QR/Link receivers (failing closed before sending requests or file bytes). Hardened the Cloudflare Worker relay with global (512), per-source (32), and per-room (8) admission limits, hashed source addresses, 30-minute expiring/auto-renewing leases, O(1) two-window 6,000 msgs/min rate limiting, idempotent disconnect/lease release on `1008`/`1009`/reconnect, and safe alarm rescheduling. Replaced unbounded JVM worker pools with bounded `ThreadPoolExecutor`s (`allowCoreThreadTimeOut`), serialized LocalSend cancel vs. final publish on both Rust and JVM, fixed colliding 240-byte filename handling in Rust publication, validated gzip/CPIO archives before publishing, enforced 100 GiB aggregate caps + atomic staged publish/rollback + Windows handle cleanup on Quick Share, and rejected boolean/float/overflowing sizes on manifests and BLE metadata.
* **Accessibility, Hosting & Release Gates**: Improved Compose, macOS VoiceOver, and web `/receive` labels, progress semantics, disclosure states, and terminal-vs-retryable error recovery (fixing the Compose QR `ERROR` retry loop and web `ws.close`/`ws.error` overwrites). Added OS-aware desktop reduced-motion detection. Restricted GitHub Pages deployment to `main` redirecting `/receive` to Vercel with `Cache-Control: no-store`, `X-Frame-Options: DENY`, `Cross-Origin-Opener-Policy: same-origin`, and `Referrer-Policy: no-referrer` synced across both Vercel configs. Added CodeQL (JDK 21, Swift + Share Extension, JS/TS, Python) and PR quality workflows (with core-presence gating), strict `VERSION` validation, Android post-build signing certificate checks, and optional Apple Developer ID + notarization release gates (with clean ad-hoc signed community builds and zero quarantine-clearing bypasses).

## [v1.1.7] - 2026-12-14

Added in-transfer **Cancel Download** controls and continuous live **Download Speed** indicators across the web `/receive` page, local Same Wi-Fi HTTPS receive page, and **Android**, **macOS**, and **Windows** apps.

### Highlights
* **Link Share Cancel Download**: Added **Cancel Download** actions on `/receive`, the local Same Wi-Fi TLS 1.3 page, and in-app QR Receive sheets across Android, macOS, and Windows. Cancelling aborts active streams/writers immediately, notifies the relay sender via `file_cancel`, stops multi-file batch queues, and returns cleanly to the verified file list without closing the session.
* **Live Download Speed Across App & Web**: Displays real-time formatted transfer speed (`bps` / `Kbps` / `Mbps` / `Gbps`) during Cloudflare Relay and Same Wi-Fi link transfers on both the web receive pages and in-app sheets (including minimized `Browser Link Active` banners), retaining average completion speed when finished.

## [v1.1.6] - 2026-12-14

Added direct in-app encrypted QR and share link downloading without redirecting out to a web browser across **Android**, **macOS**, and **Windows**, unified 1:1 QR scan/share/save feature parity across all desktop and mobile apps, and upgraded the responsive `/receive` web page.

### Highlights
* **Direct In-App QR & Share Link Downloading (No Browser Redirect)**: Scanning or pasting any GlideDrop QR code or share link—whether **Cloudflare Zero-Knowledge E2EE Relay** (`/receive#r=...&k=...`) or **Same Wi-Fi HTTPS (TLS 1.3)** (`https://<lan-ip>:<port>/s/<room>#k=...`)—now verifies keys, unlocks optional PBKDF2-HMAC-SHA256 PINs, decrypts AES-256-GCM chunks, and streams files directly into GlideDrop's Downloads folder and Transfer History inside the app on **Android**, **macOS**, and **Windows** without opening an external browser or showing self-signed certificate warnings.
* **1:1 Cross-Platform QR Scan, Share & Save Parity**: Unified QR scanning and sharing across **Android**, **macOS**, and **Windows** with top-bar/sidebar and Receive-tab **Scan QR** entry points, live camera scanning (Android Camera2 + flashlight, macOS AVFoundation/Vision), **Pick QR Image**, **From Clipboard** (QR image or link), manual link paste, **Share QR / Copy QR**, **Save QR PNG**, and optional PIN add/change/remove controls.
* **Responsive Liquid Glass Web Receive Page**: Rebuilt `/receive` and the embedded Same Wi-Fi receive page to match the website's Liquid Glass theme with responsive mobile/desktop layouts, accessible PIN Show/Hide controls, live `Mbps` transfer metrics, and safe custom-relay confirmation.

## [v1.1.5] - 2026-12-14

Added optional PIN protection for Browser/QR Link sharing, Clear Cache controls, SHA-256 verified auto-update downloads and installs, cross-stack security hardening, dead-code cleanup, and primary web deployment on Vercel.

### Highlights
* **Optional PIN for Browser & QR Link Share**: Added an optional PIN field when creating a browser share link across Android, macOS, Windows, and `/receive`. When set, both the relay handshake and AES-256-GCM encryption keys derive through PBKDF2-HMAC-SHA256 (`100,000` iterations) with 5-attempt lockout protection; when left empty, links open with zero prompt.
* **Clear Cache in Settings**: Added live temporary cache size calculation and one-tap **Clear Cache** across Android, macOS, and Windows to clean temporary staging data, cached update installers, and idle resume partial files without removing pairing keys or preferences.
* **App Update Checker, Auto-Check & In-App Installer**: Added **Auto-check for updates** and **Check for updates** controls in Settings across Android, macOS, and Windows. When an update is available, a popup displays release notes alongside a **Download & Install** action that checks HTTPS redirects, verifies SHA-256 digests against `SHA256SUMS.txt`, and launches the APK, macOS `.pkg`, or Windows Setup installer.
* **Security & Stability Audit**: Hardened relay authorization gating, flat control JSON parsing, chunk window bounds, local HTTPS security headers and filename sanitization, Finder Share Extension manifest checks, Desktop loopback IPC tokens, Android FileProvider checks, and constant-time digest verification; removed dead code across Rust, JVM/KMP, macOS, and Web.
* **Vercel Production Web Deployment**: Set [`glidedrop.vercel.app`](https://glidedrop.vercel.app/) as the primary web and `/receive` host while keeping GitHub Pages builds intact.

## [v1.1.4] - 2026-12-10

Fixed the Windows JVM startup crash (`Error: Could not create the Java Virtual Machine`) on both the Setup Installer and Portable executable, and rebuilt the Windows installer and launcher UI as a modern native 64-bit setup experience.

### Highlights
* **Fixed Windows JVM Creation Error**: Corrected the AppCDS JVM flag (`-XX:+AutoCreateSharedArchive` instead of malformed `-XX:AutoCreateSharedArchive`) across both `GlideDrop-Setup-v1.1.4.exe` and `GlideDrop-v1.1.4.exe`, with automatic verified startup fallback if any local system blocks shared archive creation.
* **Native 64-bit Windows Setup Wizard & DPI-Crisp UI**: Replaced legacy Win95 `MessageBoxW` and un-themed `STATIC` popups with a DPI-aware (`PerMonitorV2` + Common Controls v6) 64-bit native PE wizard featuring multi-resolution icons (`16px`–`256px`), `Segoe UI` ClearType typography, live Zstd runtime/app progress bar (`msctls_progress32`), **Launch GlideDrop now** completion toggle, and clean uninstaller wizard.

## [v1.1.3] - 2026-12-10

Fixed Cloudflare Relay E2EE browser handshake hangs and keep-in-background popup behavior across **Android**, **macOS**, **Windows**, and the web receiver.

### Highlights
* **Reliable Cloudflare Relay E2EE Handshake**: Fixed a race where simultaneous join/hello control messages rotated the challenge nonce before the browser's HMAC proof arrived (leaving receivers stuck at `Verifying E2EE handshake...`). Both Android/Desktop and macOS senders now reuse in-flight challenge nonces cleanly, the Cloudflare Durable Object notifies waiting receivers with exact client IDs when the sender connects, and macOS automatically reconnects dropped relay sockets.
* **Background-Safe Browser Share Popup**: Tapping outside or closing the **Share via Browser Link** popup no longer cancels the active transfer or closes the share session. Instead, the modal minimizes cleanly into a live **Browser Link Active** banner with one-tap **Show QR / Link**, **Copy**, and **Stop** actions across Android, Windows Desktop, and macOS.
* **One-Tap System Share on Android**: Added a **Share link** button inside the Android browser-share popup to send the encrypted link directly to messaging apps.

## [v1.1.2] - 2026-12-10

End-to-end encrypted **Browser Link & QR Share** across any device, **chunk-level resume**, **native OS share integrations**, bidirectional **5 GHz P2P** reliability, Android storage-picker fixes, and unified **Day/Night design tokens** across **Android**, **macOS**, and **Windows**.

### Highlights
* **End-to-End Encrypted Browser Link & QR Share (Same Wi-Fi + Zero-Knowledge Relay)**: Send files from Android, macOS, or Windows to any device browser (iOS, Linux, ChromeOS, laptops) via QR code or shareable link without installing GlideDrop. Works locally over Same Wi-Fi HTTPS (TLS 1.3 with X.509 IP SAN) or across networks via a zero-knowledge Cloudflare Worker relay with WebCrypto AES-256-GCM encryption and HMAC challenge verification (keys stay solely in the URL `#k=` fragment).
* **Chunk-Level Transfer Resume**: Resumes interrupted large transfers across Rust core, Desktop/Windows, and Android using bitmap state tracking so completed chunks are skipped automatically.
* **Native OS Share Integrations**: Added a macOS Finder Share Extension (`GlideDropShare.appex`) with `glidedrop://` handoff, Windows Explorer **Send to GlideDrop** context-menu staging into the running instance, and single-bundle macOS deduplication.
* **5 GHz Wi-Fi Direct, BLE & Firewall Reliability**: Added in-process macOS BLE transfers over a private Unix socket (`ble_send.sock`), automatic retry on transient TLS handshake resets during Android-to-macOS 5 GHz transfers, and automatic stopping of old background transport daemons after app updates.
* **Android Live Files Browser Fix**: Updated the **Files** picker on Android to open the live ExternalStorage `Download` view directly so un-indexed downloads and archives (such as `1DM/Compressed/*.zip`) are always visible and selectable.
* **Tokenized Day/Night Folder Card UI**: Unified the **Send Folder & Subfolders** card across Android, Windows, and macOS (and the web hero preview) to use consistent Liquid Glass surfaces, gradient squircle icons, and Day/Night color tokens.

## [v1.1.1] - 2026-12-09

Ultra-compact cross-platform packages, faster startup, zero-fork macOS runtime, and faster core throughput across **Android**, **macOS**, and **Windows**.

### Highlights
* **Dramatically Smaller App Downloads**: Shrank the signed Android APK by **93%** (`43.2 MiB -> 2.91 MiB`), Windows Portable & Setup installers by **69%** (`97.3 MiB -> 29.68 MiB` via minimal `jlink` runtime, ProGuard shrinking, and Zstd compression), macOS installers by **57–59%** (`3.57 MiB` ULMO `.dmg` / `2.83 MiB` PBZX `.pkg`), and `glidedrop-core` by **15%** (`4.00 MiB`).
* **Faster Startup & Lower Overhead**: Replaced heavy third-party icon packs with 51 lightweight lazy-cached `ImageVector` icons, deferred non-critical Android background warmups until after first frame, added Windows AppCDS warm-launch tuning, and eliminated hot macOS subprocess forks using in-process zlib compression, native `NSSound`, and `sysctl` lookups.
* **Hybrid Core Speedup**: Combined size optimization with `opt-level = 3` + fat LTO on hot compression, TLS, and SHA-256 assembly paths, boosting loopback transfer throughput to **804 MB/s**.

## [v1.1.0] - 2026-12-08

High-speed **Same Wi-Fi (LAN)**, **USB Cable** wired transfers, live protocol availability probing, and an interactive **3D Choose Protocol UI** across **Android**, **macOS**, and **Windows**.

### Highlights
* **USB Cable Wired Transfers**: Automatic USB detection across macOS, Windows, and Android (USB NCM/RNDIS Ethernet + loopback-authenticated ADB forward/reverse tunnel) with end-to-end TLS 1.3 certificate pinning, 6-digit verification codes for untrusted peers, and clean mid-transfer unplug handling with fallback prompts.
* **Same Wi-Fi (LAN) Discovery & Direct Streaming**: Added zero-config mDNS (`_glidedrop._tcp.`) alongside UDP broadcast/unicast fallback, direct LAN streaming without forcing Wi-Fi Direct handoffs, `8 MiB -> 4 MiB -> 2 MiB` socket buffer tuning with `TCP_NODELAY`, and strict same-subnet validation.
* **Live Protocol Availability Prober**: Concurrent sub-250ms per-device probing across USB Cable, Same Wi-Fi, 5 GHz Wi-Fi Direct, and Bluetooth LE, auto-recommending the fastest reachable route with one-line reasons for unavailable options.
* **Interactive 3D Choose Protocol UI**: Restrained, 60fps protocol picker across Android, Desktop, and macOS with animated 3D transfer-path preview, subtle perspective card tilt, clearly separated available vs. disabled unavailable options, and reduced-motion support.
* **Faster LAN, USB & 5 GHz P2P Throughput**: Added pipelined sender/receiver I/O, zero-copy chunk framing, 16/8 MiB socket buffer tuning, async write-behind disk writes with 1 MiB buffers and low-latency Wi-Fi locking on Android, and coalesced 1 MiB streaming blocks on Desktop.
* **Android-to-Mac USB Transfer Reliability**: Fixed USB peer self-deletion during live protocol probing, eliminated the initial USB reverse-tunnel authentication race, enabled auto-accept for active ADB-probed USB connections, and kept active transfer progress intact during periodic peer discovery probes.

## [v1.0.9] - 2026-12-07

Full recursive folder and subfolder transfers (1:1 hierarchy preservation) across **Android**, **macOS**, **Windows**, and **iOS**.

### Highlights
* **1:1 Recursive Folder & Subfolder Transfers**: Select or drag-and-drop entire folders with deeply nested subfolders and empty directories on Android, macOS, and Windows and recreate the exact folder hierarchy on the receiving device with zero zipping or manual extraction.
* **Built for Massive Folders (Up to 1,000,000 Files / 64 Subfolder Levels)**: Coalesced 1 MiB streaming blocks keep throughput fast even across tens of thousands of small files, paired with single upfront storage checks, bounded low-RAM write buffers, live file-count progress (`Receiving X / Y files`), and summarized queue/history cards.
* **Direct `Downloads/GlideDrop` Access on Android**: Every received file and folder lands directly in `Downloads/GlideDrop` (visible immediately in Samsung My Files, Google Files, and any file manager): folders up to 5,000 files extract as 1:1 directories, while massive folders over 5,000 files stream at full speed into a zero-compression `Downloads/GlideDrop/<folder>.zip` preserving all nested and empty subfolders.
* **Instant Cancel & Cleanup**: Cancelling a large folder transfer aborts sockets immediately and cleans up partial folders cleanly in the background without blocking the UI.
* **Featured Send Folder Picker**: Highlighted `Send Folder & Subfolders` action across Android, macOS, and Windows.
* **Compact 3D Transfer Progress UI & Tab Badge Fix**: Redesigned the file-sharing progress card into a compact 3-row transfer bridge with reduced-motion-safe 3D card tilt and animated packet motion across Android, Desktop, and macOS; fixed active-tab notification counts turning into solid dots under the Liquid Glass lens; upgraded dark-mode primary action contrast and keyboard/screen-reader accessibility.
* **Security, Speed & Stability Hardening**: Gated LAN hotspot/group control endpoints behind trusted-peer verification or user confirmation + rate limiting, enforced explicit consent for untrusted BLE/auto-accept requests and declared file sizes, hardened macOS Privacy Guard UTF-16 detection and private lock permissions, reduced hot-path memory copies/allocations (`TCP_NODELAY`, hoisted stream buffers, cached UDP discovery sockets), and removed dead code.
* **Live Speed Display in Mbps / Gbps**: Switched transfer speed readouts across Android, Desktop, macOS, and the website to standard networking bits-per-second units (auto-scaling `bps`, `Kbps`, `Mbps`, and `Gbps`).
* **Reliable Mac Internet Sharing Proxy During 5 GHz Transfers**: Prioritized Android's independent cellular modem over Wi-Fi-Direct-contended Wi-Fi for Mac internet sharing, added bidirectional cellular/Wi-Fi fallback, and introduced fast 3-second failover with 30-second demotion of stalled upstreams.

## [v1.0.8] - 2026-12-03

Customizable Liquid Glass UI, selectable background styles, smoother tab switching, and refreshed website release for **Android**, **macOS**, **iOS**, and **Windows**.

### Highlights
* **Adjustable Liquid Glass Intensity (`0%–100%`)**: Added a dedicated Liquid Glass slider and **Off / Balanced / Max** presets in Settings across Android, Windows Desktop, iOS, and macOS (powered by Kyant0 Backdrop `2.0.1` + Shapes `1.2.1` refraction on KMP and native SwiftUI `.glassEffect` / material scaling on macOS).
* **Selectable Background Styles (`Waves`, `Classic`, `Clean`)**: Added persistent background theme switching in Settings across all four platforms, bringing curved color waves alongside the original Classic soft aurora orbs and a Clean studio option.
* **Smoother Tab Switching & Refreshed Website**: Replaced tab content teardown with zero-teardown keep-alive tab state and spring-damped capsule controls for responsive transitions, alongside the updated GlideDrop website in `docs/index.html`.

## [v1.0.7] - 2026-12-02

Peer list stability and anti-flicker release for **Android**, **macOS**, and **Windows**.

### Highlights
* **Eliminated Rapid Mac Peer Flickering on Android & Windows**: Isolated macOS BLE peer naming from incoming desktop mTLS sessions, scoped BLE-vs-LAN deduplication strictly to macOS peers, increased BLE keep-alive TTL and overflow verification grace, stabilized compose peer lists with keyed rows and diff-checked state emissions, and raised unicast discovery reply cooldowns to eliminate repetitive UDP ping-pong and UI re-layout churn.

## [v1.0.6] - 2026-12-02

Unicast-resilient LAN device discovery release for **Android**, **macOS**, and **Windows**.

### Highlights
* **Reliable Peer Discovery on Broadcast-Filtering Wi-Fi Routers**: Added automatic local subnet unicast discovery sweeps, direct unicast replies, and unicast keep-alives for known devices across macOS, Windows, and Android (skipping VPN and virtual adapters) so Windows, Mac, and Android stay reliably visible to one another even when routers or client-isolation settings drop UDP broadcasts.

## [v1.0.5] - 2026-12-02

Direct 5 GHz Windows transfer speed upgrade and instant macOS cancel propagation release for **Android**, **macOS**, and **Windows**.

### Highlights
* **Direct 5 GHz Upgrade for Windows ↔ Android & Windows ↔ macOS**: When devices sit on a crowded 2.4 GHz or low-rate router link, transfers of 4 MiB or larger automatically negotiate a temporary direct 5 GHz Wi-Fi Direct or Windows Mobile Hotspot link with mutual TLS pinning, seamless LAN fallback, and automatic Wi-Fi restoration once finished.
* **Instant macOS Transfer Cancel Fix**: Cancelling a transfer on macOS now immediately aborts active sockets and honors fresh cancel timestamps on Android so declined or aborted transfers close cleanly right away instead of retrying or lingering on screen.

## [v1.0.4] - 2026-12-02

Cross-platform Windows/Android discovery, Android-to-Windows transfer reliability, and Windows I/O throughput release for **Android**, **macOS**, and **Windows**.

### Highlights
* **Android ↔ Windows Discovery Fix**: Bound Android LAN discovery beacons to the active Wi-Fi interface with directed IPv4 subnet broadcasts, triggered immediate discovery refreshes on bind and app resume, extended desktop peer TTL to 30 s, and added per-interface Windows adapter broadcasting so devices behind WSL, Hyper-V, or VPN virtual adapters stay visible.
* **Android → Windows Transfer & Prompt Fix**: Fixed Android-to-Windows mutual TLS client-certificate authentication against Java 21, preserved pinned desktop fingerprints across file-picker pauses, added active Wi-Fi socket binding fallback, surfaced actionable failure messages on Android, brought the Windows receiver window and tray notification forward on incoming transfer prompts, and fixed a first-launch desktop settings initialization race.
* **Windows ↔ Mac I/O Optimizations**: Upgraded Windows receive and send streaming pipelines to 1 MiB buffered I/O, reduced per-block allocation and progress-timer overhead, and wired proper desktop build version metadata.

## [v1.0.3] - 2026-12-02

Windows bundled runtime compatibility release for **Android**, **macOS**, and **Windows**.

### Highlights
* **Windows Java 21 Runtime Fix**: Upgraded the self-contained Windows x64 runtime bundled in `GlideDrop-Setup-v1.0.3.exe` and `GlideDrop-v1.0.3.exe` from Temurin 17 (class version 61.0) to **Temurin 21 LTS** (class version 65.0), resolving the startup/install `UnsupportedClassVersionError` on `com/kyant/backdrop` (compiled with Java 21 bytecode).
* **Build-Time Bytecode Gate**: Added automated verification during Windows `.exe` packaging and desktop unit tests to assert that every bundled JVM class file is compatible with the embedded JRE (`<= 65.0`) before release.

## [v1.0.2] - 2026-12-02

Transport speed, Android-to-Mac 5 GHz connectivity, and website Liquid Glass upgrade release for **Android**, **macOS**, and **Windows**.

### Highlights
* **High-Speed 5 GHz Transfers (Zero Startup Stall)**: Eliminated the 2.7–4 s per-file Android storage-check stall on incoming transfers (`StatFs` fast path), restored 4 MiB TCP socket buffers across Android and macOS receivers, increased TLS streaming buffers, and prioritized hardware-accelerated TLS 1.3 AES-128-GCM (verified 500 MB in 5.39 s / up to 95.5 MB/s over 5 GHz Wi-Fi Direct).
* **Android-to-Mac 5 GHz Connection Fix**: Fixed Android 5 GHz Wi-Fi Direct outgoing client socket binding when Android routes direct peer interfaces through local network tables without a `ConnectivityManager` `Network` object, restoring reliable bidirectional Android-to-Mac transfers while staying fail-closed off-subnet.
* **WebGL Liquid Glass Website**: Upgraded the GlideDrop website with real WebGL shader glass refraction, chromatic aberration, Fresnel rim lighting, and interactive glass surfaces powered by `@ybouane/liquidglass`.

## [v1.0.1] - 2026-12-02

Visual, usability, and reliability polish release for **Android**, **macOS**, and **Windows**.

### Highlights
* **iOS 26/27 Liquid Glass UI**: Upgraded Android, Windows Desktop, and macOS apps to translucent Liquid Glass cards, floating navigation capsules, and luminous Day/Dark aurora backdrops powered by Kyant0 Backdrop, Compose Cupertino, and native macOS SwiftUI glass materials.
* **Authentic SF Symbols & Controls**: Replaced custom icon vector paths with unified Cupertino SF Symbols across tabs and cards, switched toggles to native-styled Cupertino switches, and refreshed action squircles.
* **Redesigned History Tab**: Floating glass search bar, glass filter pills, direction badges, and improved empty-state presentation in both Day and Dark themes.
* **Accessibility, Contrast & Motion**: Tuned WCAG AA contrast on Day/Dark glass surfaces and destructive actions, removed duplicate switch accessibility nodes, and refined reduce-motion transitions.
* **Security & Transport Stability**: Hardened transfer handling, proxy protections, concurrency guards, and cross-platform layout responsiveness.

## [v1.0.0] - 2026-11-29

First unified cross-platform `v1.0.0` release for **Android**, **macOS**, and **Windows**.

### Highlights
* **Cross-Platform Ecosystem**: Full bidirectional file, link, and text note sharing across Android 12+, macOS 13+ (Apple Silicon & Intel), and Windows 10/11 x64.
* **High-Speed Core Engine**: Compiled native core transport on macOS alongside Kotlin Multiplatform shared UI and transfer support on Android and Windows.
* **Multi-Device Discovery & Target Picker**: Simultaneous discovery across Android, macOS, and Windows devices with deterministic sorting and explicit destination selection when sending.
* **Adaptive Desktop & Mobile UI**: Responsive widescreen two-pane layouts for macOS and Windows alongside streamlined mobile Send, Receive, History, and Settings screens.
* **Windows Installers Included**: Added self-contained Windows Setup installer (`GlideDrop-Setup-v1.0.0.exe`) and standalone portable executable (`GlideDrop-v1.0.0.exe`) with bundled JRE 17 runtime.
* **Direct Security & Reliability**: Ephemeral encryption, mutually pinned TLS connections, 6-digit verification codes, strict download safety checks, and automatic network restoration on macOS after direct transfers.
