#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MACOS_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$MACOS_DIR/../.." && pwd)"
VERSION_FILE="$ROOT_DIR/VERSION"
if [ ! -f "$VERSION_FILE" ]; then
  echo "[-] ERROR: VERSION file not found: $VERSION_FILE" >&2
  exit 1
fi
VERSION="$(cat "$VERSION_FILE")"
if ! [[ "$VERSION" =~ ^(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)$ ]]; then
  echo "[-] ERROR: VERSION must match MAJOR.MINOR.PATCH (minor/patch 0..99)." >&2
  exit 1
fi
if [ "${BASH_REMATCH[1]}" -gt 209999 ]; then
  echo "[-] ERROR: VERSION major must be at most 209999 for Android versionCode encoding." >&2
  exit 1
fi
export MACOSX_DEPLOYMENT_TARGET="${MACOSX_DEPLOYMENT_TARGET:-13.0}"

echo "[+] Building GlideDrop macOS daemon (v${VERSION})..."
mkdir -p -m 700 "$HOME/.glidedrop"
chmod 700 "$HOME/.glidedrop" 2>/dev/null || true
DAEMON_OUT="$HOME/.glidedrop/glidedrop-daemon"
RUST_OUT="$HOME/.glidedrop/glidedrop-transport"
BUILD_TMP="$(mktemp -d "${TMPDIR:-/tmp}/glidedrop-build.XXXXXX")"
chmod 700 "$BUILD_TMP"

RUST_MANIFEST="$ROOT_DIR/Cargo.toml"
PREBUILT_CORE_BIN="${GLIDEDROP_CORE_BIN:-$ROOT_DIR/packages/glidedrop-core/bin/macos-universal/glidedrop-transport}"
PREBUILT_CORE_MANIFEST="$ROOT_DIR/packages/glidedrop-core/manifest.json"
HAS_RUST_BIN=0

if [ "${GLIDEDROP_USE_PREBUILT_CORE:-0}" = "1" ] || [ ! -f "$RUST_MANIFEST" ] || [ ! -d "$ROOT_DIR/crates" ]; then
  if [ -x "$PREBUILT_CORE_BIN" ]; then
    if [ ! -f "$PREBUILT_CORE_MANIFEST" ]; then
      echo "[-] ERROR: Prebuilt GlideDrop Core manifest missing: $PREBUILT_CORE_MANIFEST" >&2
      exit 1
    fi
    if ! EXPECTED_SHA="$(python3 -c 'import json,re,sys; d=json.load(open(sys.argv[1])); sha=str(d.get("artifacts",{}).get("macos-universal",{}).get("sha256","")).strip().lower(); sys.exit(1) if not re.fullmatch(r"[0-9a-f]{64}", sha) else print(sha)' "$PREBUILT_CORE_MANIFEST" 2>/dev/null)"; then
      echo "[-] ERROR: Prebuilt GlideDrop Core manifest invalid or missing valid macos-universal.sha256: $PREBUILT_CORE_MANIFEST" >&2
      exit 1
    fi
    ACTUAL_SHA="$(shasum -a 256 "$PREBUILT_CORE_BIN" | awk '{print tolower($1)}')"
    if [ "$EXPECTED_SHA" != "$ACTUAL_SHA" ]; then
      echo "[-] ERROR: Prebuilt GlideDrop Core SHA-256 mismatch ($ACTUAL_SHA != $EXPECTED_SHA)." >&2
      exit 1
    fi
    cp -f "$PREBUILT_CORE_BIN" "$RUST_OUT"
    chmod 700 "$RUST_OUT"
    HAS_RUST_BIN=1
    echo "[+] Using verified prebuilt GlideDrop Core binary ($PREBUILT_CORE_BIN)."
  fi
fi

if [ "$HAS_RUST_BIN" -eq 0 ] && command -v cargo >/dev/null 2>&1 && [ -f "$RUST_MANIFEST" ]; then
  echo "[+] Building native Rust transport core (glidedrop-transport)..."
  RUST_ARM="$ROOT_DIR/target/aarch64-apple-darwin/release/glidedrop-transport"
  RUST_X86="$ROOT_DIR/target/x86_64-apple-darwin/release/glidedrop-transport"
  if rustup target list --installed 2>/dev/null | grep -q "aarch64-apple-darwin" && \
     rustup target list --installed 2>/dev/null | grep -q "x86_64-apple-darwin"; then
    if cargo build --manifest-path "$RUST_MANIFEST" --release -p glidedrop-transport --target aarch64-apple-darwin && \
       cargo build --manifest-path "$RUST_MANIFEST" --release -p glidedrop-transport --target x86_64-apple-darwin; then
      lipo -create "$RUST_ARM" "$RUST_X86" -output "$RUST_OUT"
      chmod 700 "$RUST_OUT"
      HAS_RUST_BIN=1
      echo "[+] Built universal Rust binary (arm64 + x86_64)."
    fi
  fi
  if [ "$HAS_RUST_BIN" -eq 0 ]; then
    cargo build --manifest-path "$RUST_MANIFEST" --release -p glidedrop-transport
    cp -f "$ROOT_DIR/target/release/glidedrop-transport" "$RUST_OUT"
    chmod 700 "$RUST_OUT"
    HAS_RUST_BIN=1
    echo "[+] Built host-arch Rust binary (glidedrop-transport)."
  fi
fi

if [ "$HAS_RUST_BIN" -eq 0 ]; then
  echo "[-] ERROR: GlideDrop Core binary (glidedrop-transport) unavailable. Run './scripts/fetch-core.sh' (public Open-Core) or 'make package-core' (private) or supply GLIDEDROP_CORE_BIN." >&2
  exit 1
fi
ARM64_BIN="$BUILD_TMP/glidedrop-arm64"
X86_64_BIN="$BUILD_TMP/glidedrop-x86_64"
trap 'rm -rf "$BUILD_TMP"' EXIT INT TERM
SWIFT_SRCS=(
  "$MACOS_DIR/Sources/glidedrop-daemon.swift"
  "$MACOS_DIR/Sources/ProtocolPickerSheet.swift"
  "$MACOS_DIR/Sources/BrowserShareMac.swift"
  "$MACOS_DIR/Sources/AppUpdateMac.swift"
  "$MACOS_DIR/Sources/FileExplorerMac.swift"
  "$MACOS_DIR/Sources/SettingsMac.swift"
)
if xcrun swiftc -Osize -whole-module-optimization -Xlinker -dead_strip -framework Quartz -target arm64-apple-macos13.0 "${SWIFT_SRCS[@]}" -o "$ARM64_BIN" && \
   xcrun swiftc -Osize -whole-module-optimization -Xlinker -dead_strip -framework Quartz -target x86_64-apple-macos13.0 "${SWIFT_SRCS[@]}" -o "$X86_64_BIN"; then
  strip -x "$ARM64_BIN"
  strip -x "$X86_64_BIN"
  lipo -create "$ARM64_BIN" "$X86_64_BIN" -output "$DAEMON_OUT"
  echo "[+] Built universal binary (arm64 + x86_64)."
else
  echo "[!] Universal cross-compile unavailable; falling back to host architecture." >&2
  xcrun swiftc -Osize -whole-module-optimization -Xlinker -dead_strip -framework Quartz "${SWIFT_SRCS[@]}" -o "$DAEMON_OUT"
  strip -x "$DAEMON_OUT"
fi

LSREGISTER="/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister"
unregister_duplicate_apps() {
  local p
  for p in "$ROOT_DIR/GlideDrop.app" "$MACOS_DIR/Scripts/GlideDrop.app" "$MACOS_DIR/Scripts/GlideDrop.app/Contents/PlugIns/GlideDropShare.appex" "$ROOT_DIR/GlideDrop.app/Contents/PlugIns/GlideDropShare.appex"; do
    if [ -x "$LSREGISTER" ]; then
      "$LSREGISTER" -u "$p" >/dev/null 2>&1 || true
    fi
  done
}

# Build inside a temporary staging directory first so repo root does not accumulate
# duplicate LaunchServices / Spotlight GlideDrop.app registrations when /Applications is writable.
APP_DIR="$BUILD_TMP/GlideDrop.app"
APP_MACOS="$APP_DIR/Contents/MacOS"
APP_RES="$APP_DIR/Contents/Resources"
APP_PLUGINS="$APP_DIR/Contents/PlugIns"
SHARE_EXT_SRC="$MACOS_DIR/ShareExtension"
SHARE_APPEX="$APP_PLUGINS/GlideDropShare.appex"
SHARE_APPEX_MACOS="$SHARE_APPEX/Contents/MacOS"
rm -rf "$APP_PLUGINS"
mkdir -p "$APP_MACOS" "$APP_RES" "$APP_PLUGINS"

cp -f "$HOME/.glidedrop/glidedrop-daemon" "$APP_MACOS/GlideDrop"

if [ -f "$SHARE_EXT_SRC/ShareViewController.swift" ] && [ -f "$SHARE_EXT_SRC/Info.plist" ]; then
  echo "[+] Building macOS Finder Share Extension (GlideDropShare.appex)..."
  mkdir -p "$SHARE_APPEX_MACOS"
  SHARE_ARM="$BUILD_TMP/GlideDropShare-arm64"
  SHARE_X86="$BUILD_TMP/GlideDropShare-x86_64"
  SHARE_SWIFT_FLAGS=(-application-extension -Osize -whole-module-optimization -module-name GlideDropShare -Xlinker -dead_strip -Xlinker -e -Xlinker _NSExtensionMain -framework AppKit -framework Foundation -framework UniformTypeIdentifiers)
  if xcrun swiftc "${SHARE_SWIFT_FLAGS[@]}" -target arm64-apple-macos13.0 "$SHARE_EXT_SRC/ShareViewController.swift" -o "$SHARE_ARM" && \
     xcrun swiftc "${SHARE_SWIFT_FLAGS[@]}" -target x86_64-apple-macos13.0 "$SHARE_EXT_SRC/ShareViewController.swift" -o "$SHARE_X86"; then
    strip -x "$SHARE_ARM" "$SHARE_X86"
    lipo -create "$SHARE_ARM" "$SHARE_X86" -output "$SHARE_APPEX_MACOS/GlideDropShare"
  else
    echo "[!] Universal ShareExtension cross-compile unavailable; falling back to host architecture." >&2
    xcrun swiftc "${SHARE_SWIFT_FLAGS[@]}" "$SHARE_EXT_SRC/ShareViewController.swift" -o "$SHARE_APPEX_MACOS/GlideDropShare"
    strip -x "$SHARE_APPEX_MACOS/GlideDropShare"
  fi
  chmod +x "$SHARE_APPEX_MACOS/GlideDropShare"
  sed "s/__VERSION__/${VERSION}/g" "$SHARE_EXT_SRC/Info.plist" > "$SHARE_APPEX/Contents/Info.plist"
fi
if [ "$HAS_RUST_BIN" -eq 1 ] && [ -x "$RUST_OUT" ]; then
  cp -f "$RUST_OUT" "$APP_RES/glidedrop-transport"
  chmod +x "$APP_RES/glidedrop-transport"
fi
HAS_FFI_DYLIB=0
PREBUILT_FFI_DYLIB="$ROOT_DIR/packages/glidedrop-core/jni/darwin/libglidedrop_jni.dylib"
if [ "${GLIDEDROP_USE_PREBUILT_CORE:-0}" != "1" ] && command -v cargo >/dev/null 2>&1 && [ -f "$RUST_MANIFEST" ] && [ -d "$ROOT_DIR/crates" ]; then
  FFI_ARM="$ROOT_DIR/target/aarch64-apple-darwin/release/libglidedrop_jni.dylib"
  FFI_X86="$ROOT_DIR/target/x86_64-apple-darwin/release/libglidedrop_jni.dylib"
  if rustup target list --installed 2>/dev/null | grep -q "aarch64-apple-darwin" && \
     rustup target list --installed 2>/dev/null | grep -q "x86_64-apple-darwin"; then
    if cargo build --manifest-path "$RUST_MANIFEST" --release -p glidedrop-jni --target aarch64-apple-darwin && \
       cargo build --manifest-path "$RUST_MANIFEST" --release -p glidedrop-jni --target x86_64-apple-darwin; then
      lipo -create "$FFI_ARM" "$FFI_X86" -output "$APP_RES/libglidedrop_core.dylib"
      chmod 0755 "$APP_RES/libglidedrop_core.dylib"
      HAS_FFI_DYLIB=1
      echo "[+] Built universal Rust FFI library (arm64 + x86_64)."
    fi
  fi
fi
if [ "$HAS_FFI_DYLIB" -eq 0 ]; then
  for FFI_CAND in \
    "$PREBUILT_FFI_DYLIB" \
    "$ROOT_DIR/target/release/libglidedrop_jni.dylib"; do
    if [ -f "$FFI_CAND" ]; then
      if [ "$FFI_CAND" = "$PREBUILT_FFI_DYLIB" ]; then
        if [ ! -f "$PREBUILT_CORE_MANIFEST" ]; then
          echo "[-] ERROR: Prebuilt FFI manifest missing: $PREBUILT_CORE_MANIFEST" >&2
          exit 1
        fi
        if ! EXPECTED_FFI_SHA="$(python3 -c 'import json,re,sys; d=json.load(open(sys.argv[1])); sha=str(d.get("artifacts",{}).get("jni-darwin",{}).get("sha256","")).strip().lower(); sys.exit(1) if not re.fullmatch(r"[0-9a-f]{64}", sha) else print(sha)' "$PREBUILT_CORE_MANIFEST" 2>/dev/null)"; then
          echo "[-] ERROR: Prebuilt FFI manifest invalid or missing valid jni-darwin.sha256: $PREBUILT_CORE_MANIFEST" >&2
          exit 1
        fi
        ACTUAL_FFI_SHA="$(shasum -a 256 "$FFI_CAND" | awk '{print tolower($1)}')"
        if [ "$EXPECTED_FFI_SHA" != "$ACTUAL_FFI_SHA" ]; then
          echo "[-] ERROR: Prebuilt Rust FFI library SHA-256 mismatch ($ACTUAL_FFI_SHA != $EXPECTED_FFI_SHA)." >&2
          exit 1
        fi
      fi
      cp -f "$FFI_CAND" "$APP_RES/libglidedrop_core.dylib"
      chmod 0755 "$APP_RES/libglidedrop_core.dylib"
      HAS_FFI_DYLIB=1
      echo "[+] Bundled Rust FFI library ($FFI_CAND)."
      break
    fi
  done
fi
cp -f "$MACOS_DIR/Scripts/glidedrop.sh" "$APP_RES/glidedrop.sh"
cp -f "$MACOS_DIR/Scripts/claude_processor.py" "$APP_RES/claude_processor.py"
cp -f "$MACOS_DIR/Scripts/glidedrop.sh" "$HOME/.glidedrop/glidedrop.sh"
cp -f "$MACOS_DIR/Scripts/claude_processor.py" "$HOME/.glidedrop/claude_processor.py"
if [ ! -f "$MACOS_DIR/Resources/AppIcon.icns" ]; then
  echo "[+] Generating AppIcon.icns..."
  swift "$MACOS_DIR/Scripts/generate-icon.swift" "$MACOS_DIR/Resources/AppIcon.icns"
fi
if [ -f "$MACOS_DIR/Resources/AppIcon.icns" ]; then
  cp -f "$MACOS_DIR/Resources/AppIcon.icns" "$APP_RES/AppIcon.icns"
  cp -f "$MACOS_DIR/Resources/AppIcon.icns" "$HOME/.glidedrop/AppIcon.icns"
fi
chmod 755 "$APP_RES/glidedrop.sh" "$APP_RES/claude_processor.py"
chmod 700 "$HOME/.glidedrop/glidedrop.sh" "$HOME/.glidedrop/claude_processor.py"

cat > "$APP_DIR/Contents/Info.plist" << PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleExecutable</key>
  <string>GlideDrop</string>
  <key>CFBundleIconFile</key>
  <string>AppIcon</string>
  <key>CFBundleIdentifier</key>
  <string>io.github.jakharamit44.glidedrop.mac</string>
  <key>CFBundleName</key>
  <string>GlideDrop</string>
  <key>CFBundleDisplayName</key>
  <string>GlideDrop</string>
  <key>CFBundlePackageType</key>
  <string>APPL</string>
  <key>CFBundleShortVersionString</key>
  <string>${VERSION}</string>
  <key>CFBundleVersion</key>
  <string>${VERSION}</string>
  <key>CFBundleURLTypes</key>
  <array>
    <dict>
      <key>CFBundleURLName</key>
      <string>io.github.jakharamit44.glidedrop.share</string>
      <key>CFBundleURLSchemes</key>
      <array>
        <string>glidedrop</string>
      </array>
    </dict>
  </array>
  <key>LSMinimumSystemVersion</key>
  <string>13.0</string>
  <key>NSHighResolutionCapable</key>
  <true/>
  <key>NSBluetoothAlwaysUsageDescription</key>
  <string>GlideDrop uses Bluetooth LE L2CAP to discover and transfer files with Android devices.</string>
  <key>NSCameraUsageDescription</key>
  <string>GlideDrop uses your camera to scan encrypted GlideDrop QR share links.</string>
  <key>NSLocationUsageDescription</key>
  <string>GlideDrop needs Location access so macOS lets it see Wi-Fi network names when joining a nearby phone's Wi-Fi Direct group and returning to your home Wi-Fi. Your location is never read or stored.</string>
  <key>NSLocationWhenInUseUsageDescription</key>
  <string>GlideDrop needs Location access so macOS lets it see Wi-Fi network names when joining a nearby phone's Wi-Fi Direct group and returning to your home Wi-Fi. Your location is never read or stored.</string>
  <key>NSLocalNetworkUsageDescription</key>
  <string>GlideDrop requires local network access to discover nearby devices and transfer files over high-speed Wi-Fi Direct and local sockets.</string>
</dict>
</plist>
PLIST

# Seal the fresh app bundle with a deep code signature.
# For Developer ID builds (GLIDEDROP_CODESIGN_IDENTITY set), use Hardened Runtime and a secure timestamp.
# For ad-hoc builds (`-`), use the default cdhash designated requirement instead of an unconstrained identifier rule
# so unrelated local binaries claiming the bundle identifier cannot inherit TCC grants.
APP_ID="io.github.jakharamit44.glidedrop.mac"
SHARE_ENTITLEMENTS="$SHARE_EXT_SRC/entitlements.share.plist"
SIGN_IDENTITY="${GLIDEDROP_CODESIGN_IDENTITY:--}"
sign_app() {
  if [ -f "$1/Contents/Resources/glidedrop-transport" ]; then
    if [ "$SIGN_IDENTITY" != "-" ]; then
      codesign --force --options runtime --timestamp --sign "$SIGN_IDENTITY" "$1/Contents/Resources/glidedrop-transport"
    else
      codesign --force --sign - "$1/Contents/Resources/glidedrop-transport"
    fi
  fi
  if [ -f "$1/Contents/Resources/libglidedrop_core.dylib" ]; then
    if [ "$SIGN_IDENTITY" != "-" ]; then
      codesign --force --options runtime --timestamp --sign "$SIGN_IDENTITY" "$1/Contents/Resources/libglidedrop_core.dylib"
    else
      codesign --force --sign - "$1/Contents/Resources/libglidedrop_core.dylib"
    fi
  fi
  if [ -d "$1/Contents/PlugIns/GlideDropShare.appex" ]; then
    if [ "$SIGN_IDENTITY" != "-" ]; then
      codesign --force --options runtime --timestamp --entitlements "$SHARE_ENTITLEMENTS" --sign "$SIGN_IDENTITY" "$1/Contents/PlugIns/GlideDropShare.appex"
    else
      codesign --force --entitlements "$SHARE_ENTITLEMENTS" --sign - "$1/Contents/PlugIns/GlideDropShare.appex"
    fi
  fi
  if [ "$SIGN_IDENTITY" != "-" ]; then
    codesign --force --options runtime --timestamp --sign "$SIGN_IDENTITY" --identifier "$APP_ID" "$1"
  else
    codesign --force --sign - --identifier "$APP_ID" "$1"
  fi
}
sign_app "$APP_DIR"
codesign --verify --deep --strict "$APP_DIR"

INSTALLED_APP=""
if [ -w "/Applications" ] || [ -w "/Applications/GlideDrop.app" ]; then
  echo "[+] Updating /Applications/GlideDrop.app..."
  STAGE_APP="$BUILD_TMP/GlideDrop.install.app"
  BACKUP_DIR="$(mktemp -d /Applications/.GlideDrop.old.XXXXXX)"
  BACKUP_APP="$BACKUP_DIR/GlideDrop.app"
  cp -R "$APP_DIR" "$STAGE_APP"
  sign_app "$STAGE_APP"
  codesign --verify --deep --strict "$STAGE_APP"
  if [ -e "/Applications/GlideDrop.app" ]; then
    mv "/Applications/GlideDrop.app" "$BACKUP_APP"
  fi
  if mv "$STAGE_APP" "/Applications/GlideDrop.app"; then
    rm -rf "$BACKUP_DIR"
    INSTALLED_APP="/Applications/GlideDrop.app"
    # Stop any stale glidedrop-transport serve still running from the replaced .old bundle
    # so macOS firewall and port files never stay bound to an unlinked deleted binary.
    if [ -x "/Applications/GlideDrop.app/Contents/Resources/glidedrop.sh" ]; then
      "/Applications/GlideDrop.app/Contents/Resources/glidedrop.sh" off >/dev/null 2>&1 || true
    fi
  else
    [ -e "$BACKUP_APP" ] && mv "$BACKUP_APP" "/Applications/GlideDrop.app" || true
    rm -rf "$BACKUP_DIR"
    exit 1
  fi
fi

# Keep repo clean so Spotlight and LaunchServices only list /Applications/GlideDrop.app.
unregister_duplicate_apps
rm -rf "$MACOS_DIR/Scripts/GlideDrop.app"
if [ "${GLIDEDROP_KEEP_BUILD_APP:-0}" = "1" ] || [ -z "$INSTALLED_APP" ]; then
  rm -rf "$ROOT_DIR/GlideDrop.app"
  cp -R "$APP_DIR" "$ROOT_DIR/GlideDrop.app"
  sign_app "$ROOT_DIR/GlideDrop.app"
  codesign --verify --deep --strict "$ROOT_DIR/GlideDrop.app"
  echo "[+] GlideDrop.app bundle created at: $ROOT_DIR/GlideDrop.app"
else
  rm -rf "$ROOT_DIR/GlideDrop.app"
  echo "[+] GlideDrop.app installed at: $INSTALLED_APP"
fi

