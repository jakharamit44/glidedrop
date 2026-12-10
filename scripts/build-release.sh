#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
VERSION="$(cat "$ROOT_DIR/VERSION" 2>/dev/null || echo "1.0.0")"
RELEASE_DIR="$ROOT_DIR/release"
ALLOW_DEBUG=0
DMG_TMP=""
PKG_SCRIPTS=""

for arg in "$@"; do
    case "$arg" in
        --allow-debug)
            ALLOW_DEBUG=1
            ;;
        *)
            echo "[-] Unknown argument: $arg (supported: --allow-debug)" >&2
            exit 1
            ;;
    esac
done

cleanup_staging() {
    [ -n "${DMG_TMP:-}" ] && rm -rf "$DMG_TMP"
    [ -n "${PKG_SCRIPTS:-}" ] && rm -rf "$PKG_SCRIPTS"
    if [ -d "/Applications/GlideDrop.app" ] && [ -d "$ROOT_DIR/GlideDrop.app" ]; then
        /System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -u "$ROOT_DIR/GlideDrop.app" >/dev/null 2>&1 || true
        rm -rf "$ROOT_DIR/GlideDrop.app"
    fi
}
trap cleanup_staging EXIT

echo "====================================================="
echo " Building GlideDrop Release v${VERSION}"
echo "====================================================="

mkdir -p "$RELEASE_DIR"

# 1. Build Android APK
echo "[1/4] Building Android APK..."
if [ -z "${GLIDEDROP_KEYSTORE_PATH:-}" ] && [ -f "$HOME/.glidedrop/release-signing.env" ]; then
    # shellcheck disable=SC1091
    . "$HOME/.glidedrop/release-signing.env"
fi
if [ -n "${GLIDEDROP_KEYSTORE_PATH:-}" ]; then
    if [ ! -f "$GLIDEDROP_KEYSTORE_PATH" ] && [ -f "$ROOT_DIR/$GLIDEDROP_KEYSTORE_PATH" ]; then
        GLIDEDROP_KEYSTORE_PATH="$ROOT_DIR/$GLIDEDROP_KEYSTORE_PATH"
    fi
    if [ -f "$GLIDEDROP_KEYSTORE_PATH" ]; then
        export GLIDEDROP_KEYSTORE_PATH="$(cd "$(dirname "$GLIDEDROP_KEYSTORE_PATH")" && pwd)/$(basename "$GLIDEDROP_KEYSTORE_PATH")"
    fi
fi
cd "$ROOT_DIR/apps/kmp"
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ] || [[ "$("${JAVA_HOME}/bin/java" -version 2>&1)" =~ "1.8." ]]; then
    if [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]; then
        export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
    elif [ -d "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home" ]; then
        export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
    elif [ -d "/opt/homebrew/opt/openjdk@17" ]; then
        export JAVA_HOME="/opt/homebrew/opt/openjdk@17"
    elif [ -d "/usr/local/opt/openjdk@17" ]; then
        export JAVA_HOME="/usr/local/opt/openjdk@17"
    fi
fi
if [ -n "${GLIDEDROP_KEYSTORE_PATH:-}" ] && [ -n "${GLIDEDROP_KEYSTORE_PASSWORD:-}" ] && [ -n "${GLIDEDROP_KEY_ALIAS:-}" ]; then
    if [ ! -f "$GLIDEDROP_KEYSTORE_PATH" ]; then
        echo "[-] ERROR: GLIDEDROP_KEYSTORE_PATH does not exist: $GLIDEDROP_KEYSTORE_PATH" >&2
        exit 1
    fi
    echo "  -> Building signed non-debuggable release APK..."
    ./gradlew assembleRelease --no-daemon
    APK_SRC="$ROOT_DIR/apps/kmp/app/build/outputs/apk/release/app-release.apk"
    if [ ! -f "$APK_SRC" ]; then
        echo "[-] ERROR: Expected signed release APK not found at $APK_SRC" >&2
        exit 1
    fi
elif [ "${GLIDEDROP_REQUIRE_RELEASE_SIGNING:-0}" = "1" ] || [ "$ALLOW_DEBUG" != "1" ]; then
    echo "[-] ERROR: Android release signing env vars (GLIDEDROP_KEYSTORE_PATH / GLIDEDROP_KEYSTORE_PASSWORD / GLIDEDROP_KEY_ALIAS) are required. Pass --allow-debug only for local non-release testing." >&2
    exit 1
else
    echo "  -> [WARN] --allow-debug specified without release signing env vars; building R8-minified release APK with debug signing..."
    ./gradlew assembleRelease -PglidedropDebugSignRelease=true --no-daemon
    APK_SRC="$ROOT_DIR/apps/kmp/app/build/outputs/apk/release/app-release.apk"
    if [ ! -f "$APK_SRC" ]; then
        echo "[-] ERROR: Expected release APK not found at $APK_SRC" >&2
        exit 1
    fi
fi
APK_DEST="$RELEASE_DIR/GlideDrop-v${VERSION}.apk"
cp -f "$APK_SRC" "$APK_DEST"
echo "  -> Created: $APK_DEST ($(du -h "$APK_DEST" | cut -f1))"

# 1b. Build Windows KMP Executable & Setup Installer (.exe)
echo "[2/5] Building Windows KMP Portable & Setup Installer (.exe)..."
./gradlew :shared:packageWindowsExe --no-daemon
EXE_DEST="$RELEASE_DIR/GlideDrop-v${VERSION}.exe"
SETUP_EXE_DEST="$RELEASE_DIR/GlideDrop-Setup-v${VERSION}.exe"
if [ ! -f "$EXE_DEST" ]; then
    echo "[-] ERROR: Expected Windows executable not found at $EXE_DEST" >&2
    exit 1
fi
if [ ! -f "$SETUP_EXE_DEST" ]; then
    echo "[-] ERROR: Expected Windows setup installer not found at $SETUP_EXE_DEST" >&2
    exit 1
fi
echo "  -> Created: $EXE_DEST ($(du -h "$EXE_DEST" | cut -f1))"
echo "  -> Created: $SETUP_EXE_DEST ($(du -h "$SETUP_EXE_DEST" | cut -f1))"

# 2. Build macOS Application Bundle
echo "[3/5] Building macOS Application..."
cd "$ROOT_DIR"
MACOSX_DEPLOYMENT_TARGET=13.0 GLIDEDROP_REQUIRE_RUST=1 GLIDEDROP_KEEP_BUILD_APP=1 "$ROOT_DIR/apps/macos/Scripts/build.sh"

# 3. Create macOS DMG Package
echo "[4/5] Creating macOS DMG installer..."
DMG_DEST="$RELEASE_DIR/GlideDrop-v${VERSION}.dmg"
DMG_TMP="$(mktemp -d /tmp/glidedrop_dmg_XXXXXX)"
cp -R "$ROOT_DIR/GlideDrop.app" "$DMG_TMP/"
ln -s /Applications "$DMG_TMP/Applications"
if [ -f "$ROOT_DIR/apps/macos/Scripts/open-app.command" ]; then
  cp -f "$ROOT_DIR/apps/macos/Scripts/open-app.command" "$DMG_TMP/Open GlideDrop (Bypass Gatekeeper).command"
  chmod +x "$DMG_TMP/Open GlideDrop (Bypass Gatekeeper).command"
fi

# Set custom volume icon
if [ -f "$ROOT_DIR/apps/macos/Resources/AppIcon.icns" ]; then
  cp -f "$ROOT_DIR/apps/macos/Resources/AppIcon.icns" "$DMG_TMP/.VolumeIcon.icns"
  if command -v SetFile >/dev/null 2>&1; then
    SetFile -a C "$DMG_TMP" 2>/dev/null || true
  fi
fi

# Provide first-time user guidance for Gatekeeper bypass
cat > "$DMG_TMP/READ ME - HOW TO OPEN.txt" << EOF
===========================================================
  GlideDrop v${VERSION} - Installation & First Launch Guide
===========================================================

1. INSTALLATION:
   Drag "GlideDrop.app" into the "Applications" folder.

2. FIRST TIME OPENING (macOS Gatekeeper):
   If macOS shows:
   "GlideDrop.app is damaged and can't be opened"
   This is macOS Gatekeeper blocking unsigned open-source apps downloaded via Safari.

   To open it instantly:
   Option A (Easiest):
   Double-click: "Open GlideDrop (Bypass Gatekeeper).command"

   Option B (Terminal):
   Open Terminal and paste:
   xattr -cr "/Applications/GlideDrop.app"

   Option C (System Settings):
   Go to System Settings -> Privacy & Security, scroll down and click "Open Anyway".

3. Once opened, GlideDrop will live in your menu bar and radar window!
===========================================================
EOF

xattr -cr "$DMG_TMP"
rm -f "$DMG_DEST"
hdiutil create -volname "GlideDrop v${VERSION}" -srcfolder "$DMG_TMP" -ov -format ULMO "$DMG_DEST"
rm -rf "$DMG_TMP"
echo "  -> Created: $DMG_DEST ($(du -h "$DMG_DEST" | cut -f1))"

# 3b. Create macOS Native PKG installer (auto-unquarantines during install)
PKG_DEST="$RELEASE_DIR/GlideDrop-v${VERSION}.pkg"
if command -v pkgbuild >/dev/null 2>&1; then
  echo "[+] Creating macOS PKG installer..."
  PKG_SCRIPTS="$(mktemp -d /tmp/glidedrop_pkg_scripts_XXXXXX)"
  cat > "$PKG_SCRIPTS/postinstall" << 'EOF'
#!/bin/bash
xattr -crs "/Applications/GlideDrop.app" 2>/dev/null || true
exit 0
EOF
  chmod +x "$PKG_SCRIPTS/postinstall"
  pkgbuild --component "$ROOT_DIR/GlideDrop.app" \
           --install-location "/Applications" \
           --scripts "$PKG_SCRIPTS" \
           --compression latest \
           --min-os-version 13.0 \
           "$PKG_DEST"
  rm -rf "$PKG_SCRIPTS"
  echo "  -> Created: $PKG_DEST ($(du -h "$PKG_DEST" | cut -f1))"
fi

# 4. Generate SHA256 Checksums
echo "[5/5] Calculating SHA-256 Checksums..."
cd "$RELEASE_DIR"
FILES_TO_SUM=("GlideDrop-v${VERSION}.apk" "GlideDrop-v${VERSION}.exe" "GlideDrop-Setup-v${VERSION}.exe" "GlideDrop-v${VERSION}.dmg")
if [ -f "$PKG_DEST" ]; then
  FILES_TO_SUM+=("GlideDrop-v${VERSION}.pkg")
fi
shasum -a 256 "${FILES_TO_SUM[@]}" > "$RELEASE_DIR/SHA256SUMS.txt"
cat "$RELEASE_DIR/SHA256SUMS.txt"

echo "====================================================="
echo " Release v${VERSION} build complete in $RELEASE_DIR"
echo "====================================================="

