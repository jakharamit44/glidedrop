# Changelog

All notable user-facing changes to GlideDrop are documented in this file.

## [v1.0.0] - 2026-11-29

First unified cross-platform `v1.0.0` release for **Android**, **macOS**, and **Windows**.

### Highlights
* **Cross-Platform Ecosystem**: Full bidirectional file, link, and text note sharing across Android 12+, macOS 13+ (Apple Silicon & Intel), and Windows 10/11 x64.
* **High-Speed Core Engine**: Compiled native core transport on macOS alongside Kotlin Multiplatform shared UI and transfer support on Android and Windows.
* **Multi-Device Discovery & Target Picker**: Simultaneous discovery across Android, macOS, and Windows devices with deterministic sorting and explicit destination selection when sending.
* **Adaptive Desktop & Mobile UI**: Responsive widescreen two-pane layouts for macOS and Windows alongside streamlined mobile Send, Receive, History, and Settings screens.
* **Windows Installers Included**: Added self-contained Windows Setup installer (`GlideDrop-Setup-v1.0.0.exe`) and standalone portable executable (`GlideDrop-v1.0.0.exe`) with bundled JRE 17 runtime.
* **Direct Security & Reliability**: Ephemeral encryption, mutually pinned TLS connections, 6-digit verification codes, strict download safety checks, and automatic network restoration on macOS after direct transfers.
