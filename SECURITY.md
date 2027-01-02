# Security Policy

## Overview

GlideDrop transfers files directly over local radios, LAN, or USB cables, with an optional zero-knowledge encrypted WebSocket relay for cross-network browser sharing. Security controls protect nearby wireless discovery, authenticate peer connections, keep browser-share keys on client devices, and validate untrusted network inputs.

> [!NOTE]
> Confirm both peers via the 6-digit verification code before accepting a first-time connection in untrusted public RF environments.

## Supported Versions

| Version | Supported | Status |
| :--- | :--- | :--- |
| **1.2.x** | Yes | Current Production Release |
| **1.1.x** | Security Fixes | Previous Release |
| **< 1.1.0** | No | Unsupported |

## Security Controls

* **Zero-Knowledge Browser Share (Domain-Separated SHA-256 + AES-256-GCM + Optional PIN)**: The 32-byte share key stays strictly in the URL `#k=` fragment and never leaves sender or receiver devices. When an optional sender PIN is set, both Same Wi-Fi HTTPS and Relay modes derive an intermediate master secret using `PBKDF2-HMAC-SHA256` (100,000 iterations, salt `"glidedrop-pin-v1:" || rawKey`) and lock out the session after 5 failed attempts (`auth_locked` / `HTTP 429`). Encryption and authentication subkeys are derived via `SHA-256("glidedrop-enc-v1:" || keyMaterial)` and `SHA-256("glidedrop-auth-v1:" || keyMaterial)` to authenticate receivers with HMAC-SHA256 nonces, encrypt manifests and chunks with AES-256-GCM bound to room/file/chunk AAD, and zero intermediate key byte arrays after import.
* **Hardened Cloudflare Worker Relay (`workers/glidedrop-relay`)**: Enforces global (512), per-source (32, hashed source address), and per-room (8 receivers) admission limits via a dedicated admission Durable Object, 30-minute expiring and auto-renewing leases, O(1) two-window rate limiting (6,000 messages/minute per socket), idempotent disconnect and lease release on `1008`/`1009` closes and sender reconnects, drops binary frames from receivers, caps receiver control messages at 4,096 bytes with strict JSON allowlisting (`hello`, `auth`, `pull`, `file_done`, `ping`), caps sender binary frames at 1 MiB, and forwards binary chunk streams only to receivers explicitly authorized by a sender `manifest_enc` message.
* **Browser Receiver Protections (`/receive`)**: Blocks private, loopback, link-local, metadata, and `.local`/`.internal` relay URLs over `wss://`, prompts for explicit user confirmation before connecting to any non-default custom relay host, validates manifest counts (`1..10,000`), chunk sizes, and chunk counts, sanitizes downloaded filenames, and verifies exact decrypted byte and chunk counts before closing file sinks. The Vercel-hosted `/receive` is served with `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, `X-Frame-Options: DENY`, `Cross-Origin-Opener-Policy: same-origin`, and a strict CSP meta policy. GitHub Pages only redirects `/glidedrop/receive` to Vercel and does not apply these response headers.
* **Local Same-Wi-Fi HTTPS Server**: Uses TLS 1.3 with X.509 IP SAN certificates and emits a `#c=` leaf certificate SHA-256 fingerprint verified by native GlideDrop receivers before sending requests or file data. Rejects `Sec-Fetch-Site: cross-site` auth requests, validates `Host` headers strictly (rejecting control characters before trimming), locks out repeated failed auth attempts (`HTTP 429`), bounds active session tables, escapes HTML/RFC 5987 `Content-Disposition` filenames, and sets `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Cross-Origin-Resource-Policy: same-origin`, `Referrer-Policy: no-referrer`, and nonce-based strict CSP.
* **Quick Share & LocalSend v2.1 / v2.2+ Interop Security**: Quick Share sessions use UKEY2 encryption, 4-digit pairing PIN confirmation, a 100 GiB checked aggregate byte limit, duplicate `payload_id` rejection, lazy temp staging, and atomic publish with rollback on error or disconnect. LocalSend v2.1 / v2.2+ sessions present cached EC P-256 client TLS certificates for mutual TLS compatibility, verify peer TLS certificate fingerprints, support optional PINs, and serialize instant cancel against final publish so cancelled transfers never publish partial files.
* **Archive Validation & Release Verification**: Extracted archives validate gzip trailers and path/symlink constraints before publishing files, preventing partial or escaped outputs. Release publishing enforces matching Android signing certificate SHA-256 fingerprints, removes debug publishing bypasses, and supports optional Apple Developer ID signing and notarization (with stapled `.app`, `.dmg`, and `.pkg` tickets) when credentials are configured.
* **Ephemeral Direct Peer Pinning & Pairing Codes**: Direct 5 GHz P2P, Same Wi-Fi, BLE, and USB (`127.0.0.1:52389` / `52390`) sessions use ephemeral key agreement, mutually pinned TLS certificates, and 6-digit verification codes. Wi-Fi group joins always prompt for user confirmation.
* **Safe Path, File Explorer, Share, and Privacy Guard Controls**: Enforces protected system-root guards, traversal and symlink-loop checks, atomic no-clobber renames, Android `/Android/data` and `/Android/obb` restriction handling, disk-space checks, collision-safe naming, symlink and allowed-root verification before sharing local files, safe HTTP/HTTPS URL checks, and macOS Privacy Guard filtering that blocks `.pem`, `.key`, `.env*`, SSH keys, and API tokens from optional cloud summary uploads.
* **SHA-256-Verified In-App Updates**: Optional automatic update checks query official GitHub Release metadata and verify downloaded installers and packages against [`SHA256SUMS.txt`](https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt) before installation.
* **Verify Official Downloads**: Always verify downloaded packages against [`SHA256SUMS.txt`](https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt) before running. Community macOS builds are ad-hoc (self-signed) without paid Apple Developer notarization; open via **System Settings → Privacy & Security → Open Anyway** after checksum verification. Optional Developer ID signing and notarization are supported when credentials are provided.
* **CI Static Analysis Coverage**: GitHub Actions CI and CodeQL (`actions`, `java-kotlin` including Android and desktop targets, `javascript-typescript`, `python`, `rust`, and `swift`) run exclusively in the private monorepo (`jakharamit44/glidedrop-core`), not in the public Open-Core repository.

## Reporting a Vulnerability

Report security issues privately instead of opening a public GitHub issue:

1. **GitHub Private Reporting**: Open an advisory at [GitHub Security Advisories](https://github.com/jakharamit44/glidedrop/security/advisories/new).
2. **Email**: Contact `jakharamit44@gmail.com`.

Target response times: initial acknowledgment within 48 hours, triage within 5 business days, and prioritized fixes for confirmed vulnerabilities. Include reproduction steps, affected platform(s), and version information.
