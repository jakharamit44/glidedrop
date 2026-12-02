# Contributing to GlideDrop

Bug reports, UI polish, documentation updates, and localization improvements are welcome. GlideDrop follows an **Open-Core** model:

* **MIT-Licensed Layers (`LICENSE`)**: Platform UI views, theme/design tokens, and public website/user documentation.
* **Proprietary Core (`CORE_LICENSE`)**: Core transport, wire framing, codec, and cryptographic engines are proprietary software distributed in compiled form (`packages/glidedrop-core/`). Do not submit PRs attempting to extract, bypass, or reimplement proprietary core components.

## What You Can Contribute

1. **Issue Reports**: Report crashes, UI layout issues, platform compatibility gaps, or documentation mistakes using the GitHub issue templates.
2. **UI & Docs PRs**: Improve Compose Multiplatform / SwiftUI views, responsive layouts, accessibility labels, and user-facing documentation under `README.md` or `docs/index.html`.

## UI & Docs Hygiene

* Never commit personal Wi-Fi names (SSIDs), device serial numbers, local LAN IP addresses, screenshots containing private files, or API keys.
* Keep public documentation focused on user workflows and features without exposing proprietary protocol internals.
* Follow Conventional Commits (`feat:`, `fix:`, `docs:`, `ui:`, `chore:`) in PR titles and commit messages.

## Pull Request Process

1. Fork or create a branch (`fix/...` or `docs/...`).
2. Test UI or documentation changes locally before submitting.
3. Describe the user-visible change and platforms verified in your PR description.
