# Security Policy

## Overview

GlideDrop is built for direct, local-first peer-to-peer transfers, with an optional zero-knowledge encrypted relay mode for cross-network browser sharing. Security controls focus on protecting nearby wireless discovery, authenticating peer connections, keeping browser-share encryption keys client-side only, and defending receiving devices against malformed or unsafe inputs.

> [!NOTE]
> Avoid transferring regulated or high-sensitivity material in untrusted public RF environments without confirming both peers first. Always verify the 6-digit pairing/confirmation code shown on both devices before accepting a first-time connection.

## Supported Versions

| Version | Supported | Status |
| :--- | :--- | :--- |
| **1.1.x** | Yes | Current Production Release |
| **1.0.x** | Security Fixes | Previous Release |
| **< 1.0.0** | No | Unsupported |

## High-Level Security Guarantees

* **Local-First & Zero-Knowledge Browser Share**: Direct transfers flow straight between your devices over 5 GHz Wi-Fi Direct, LAN, BLE, or USB. When using **Share via Browser Link**, files are encrypted end-to-end with domain-separated **WebCrypto AES-256-GCM** and HMAC verification where decryption keys live strictly in the URL fragment (`#k=`) and never reach the relay.
* **Ephemeral Encryption & Mutual Pinning**: Direct peer discovery uses ephemeral key agreement, per-session credentials, and mutually verified TLS certificate fingerprints. Unrecognized peers fail closed until explicitly approved.
* **Verification Codes & Trust Control**: First-time direct connections display a 6-digit verification code so you can confirm the intended device before data is exchanged. Network switches never happen silently without user approval.
* **Safe Download Handling**: Incoming transfers enforce approved file manifests, size and disk-space checks, collision-safe naming, symlink protection, and safe URL confirmation before opening links.
* **Verify Official Downloads**: Always verify downloaded release installers against [`SHA256SUMS.txt`](https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt) before running. The current macOS bundle is self-signed and uses standard macOS Gatekeeper handling.

## Reporting a Vulnerability

Please report security issues privately rather than opening a public GitHub issue:

1. **GitHub Private Reporting**: Open an advisory at [GitHub Security Advisories](https://github.com/jakharamit44/glidedrop/security/advisories/new).
2. **Email**: Contact `jakharamit44@gmail.com`.

Target response times: initial acknowledgment within 48 hours, triage within 5 business days, and prioritized fixes for confirmed vulnerabilities. Please include reproduction steps, affected platform(s), and version information.
