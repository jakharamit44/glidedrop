# Security Policy

## Overview

GlideDrop is built for direct, local-only peer-to-peer transfers with zero remote relay servers or cloud accounts. Security controls focus on protecting nearby wireless discovery, authenticating peer connections, and defending receiving devices against malformed or unsafe inputs.

> [!NOTE]
> Avoid transferring regulated or high-sensitivity material in untrusted public RF environments without confirming both peers first. Always verify the 6-digit pairing/confirmation code shown on both devices before accepting a first-time connection.

## Supported Versions

| Version | Supported | Status |
| :--- | :--- | :--- |
| **1.0.x** | Yes | Current Production Release |
| **< 1.0.0** | No | Unsupported |

## High-Level Security Guarantees

* **Local-Only Transfers**: Files, links, and notes flow directly between your devices over direct wireless links or your local network. Nothing is uploaded to GlideDrop servers.
* **Ephemeral Encryption & Mutual Pinning**: Direct peer discovery uses ephemeral key agreement, per-session credentials, and mutually verified TLS certificate fingerprints. Unrecognized peers fail closed until explicitly approved.
* **Verification Codes & Trust Control**: First-time direct connections display a 6-digit verification code so you can confirm the intended device before data is exchanged. Network switches never happen silently without user approval.
* **Safe Download Handling**: Incoming transfers enforce approved file manifests, size and disk-space checks, collision-safe naming, symlink protection, and safe URL confirmation before opening links.
* **Verify Official Downloads**: Always verify downloaded release installers against [`SHA256SUMS.txt`](https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt) before running. The current macOS bundle is self-signed and uses standard macOS Gatekeeper handling.

## Reporting a Vulnerability

Please report security issues privately rather than opening a public GitHub issue:

1. **GitHub Private Reporting**: Open an advisory at [GitHub Security Advisories](https://github.com/jakharamit44/glidedrop/security/advisories/new).
2. **Email**: Contact `jakharamit44@gmail.com`.

Target response times: initial acknowledgment within 48 hours, triage within 5 business days, and prioritized fixes for confirmed vulnerabilities. Please include reproduction steps, affected platform(s), and version information.
