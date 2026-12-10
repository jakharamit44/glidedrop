# GlideDrop Core Package

This directory holds the **proprietary compiled GlideDrop Core artifacts** (`abi_version: 2`, macOS Universal binary + JVM Core JAR) consumed by the macOS, Android, and Windows UI shells when building in Open-Core mode (`GLIDEDROP_USE_PREBUILT_CORE=1`).

## License
All binaries, libraries, manifests, and archives under `packages/glidedrop-core/` are proprietary software governed by [`CORE_LICENSE`](./CORE_LICENSE). They are **not** licensed under MIT.

## Usage
Fetch and verify the prebuilt macOS Universal binary and JVM Core JAR from GitHub Releases (public Open-Core checkouts):

```sh
./scripts/fetch-core.sh
# or: make fetch-core
```

Or generate them locally from the private Core workspace:

```sh
make package-core
```

Verify and build using only the prebuilt core package:

```sh
GLIDEDROP_USE_PREBUILT_CORE=1 ./apps/macos/Scripts/build.sh
```
