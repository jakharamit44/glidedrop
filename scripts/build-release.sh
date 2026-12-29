#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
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
RELEASE_DIR="$ROOT_DIR/release"
DMG_TMP=""
APP_NOTARY_ZIP=""

if [ "$#" -gt 0 ]; then
    echo "[-] Unknown argument: $1" >&2
    exit 2
fi

cleanup_staging() {
    [ -n "${APP_NOTARY_ZIP:-}" ] && rm -f "$APP_NOTARY_ZIP"
    [ -n "${DMG_TMP:-}" ] && rm -rf "$DMG_TMP"
    if [ -d "/Applications/GlideDrop.app" ] && [ -d "$ROOT_DIR/GlideDrop.app" ]; then
        /System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -u "$ROOT_DIR/GlideDrop.app" >/dev/null 2>&1 || true
        rm -rf "$ROOT_DIR/GlideDrop.app"
    fi
}

echo "====================================================="
echo " Building GlideDrop Release v${VERSION}"
echo "====================================================="

if [ -z "${GLIDEDROP_KEYSTORE_PATH:-}" ] && [ -e "$HOME/.glidedrop/release-signing.env" ]; then
    ENV_FILE="$HOME/.glidedrop/release-signing.env"
    if [ -L "$ENV_FILE" ] || [ ! -f "$ENV_FILE" ]; then
        echo "[-] ERROR: $ENV_FILE must be a regular non-symlink file." >&2
        exit 1
    fi
    ENV_UID="$(stat -f '%u' "$ENV_FILE" 2>/dev/null || stat -c '%u' "$ENV_FILE" 2>/dev/null || true)"
    ENV_PERM="$(stat -f '%Lp' "$ENV_FILE" 2>/dev/null || stat -c '%a' "$ENV_FILE" 2>/dev/null || true)"
    if [ -z "$ENV_UID" ] || [ "$ENV_UID" != "$(id -u)" ]; then
        echo "[-] ERROR: $ENV_FILE must be owned by current user (uid $(id -u))." >&2
        exit 1
    fi
    if [ "$ENV_PERM" != "600" ] && [ "$ENV_PERM" != "400" ]; then
        echo "[-] ERROR: $ENV_FILE has unsafe permissions $ENV_PERM (required: 0600 or 0400)." >&2
        exit 1
    fi
    while IFS= read -r -d '' _env_key && IFS= read -r -d '' _env_val; do
        export "${_env_key}=${_env_val}"
    done < <(python3 - "$ENV_FILE" << 'PYENV'
import os, re, shlex, stat, sys
from pathlib import Path

env_path = Path(sys.argv[1])
fd = os.open(env_path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0))
try:
    st = os.fstat(fd)
    if not stat.S_ISREG(st.st_mode) or st.st_uid != os.getuid() or (st.st_mode & 0o077) != 0:
        raise SystemExit("[-] ERROR: release-signing.env failed ownership/mode check.")
    text = os.read(fd, 65536).decode("utf-8")
finally:
    os.close(fd)

allowed = {
    "GLIDEDROP_ANDROID_CERT_SHA256",
    "GLIDEDROP_KEYSTORE_PATH",
    "GLIDEDROP_KEYSTORE_PASSWORD",
    "GLIDEDROP_KEY_ALIAS",
    "GLIDEDROP_KEY_PASSWORD",
    "GLIDEDROP_CODESIGN_IDENTITY",
    "GLIDEDROP_INSTALLER_IDENTITY",
    "GLIDEDROP_NOTARY_PROFILE",
}
for lineno, raw in enumerate(text.splitlines(), 1):
    line = raw.strip()
    if not line or line.startswith("#"):
        continue
    if line.startswith("export "):
        line = line[7:].strip()
    if "=" not in line:
        raise SystemExit(f"[-] ERROR: Malformed line {lineno} in release-signing.env.")
    key, raw_val = line.split("=", 1)
    key = key.strip()
    if not re.fullmatch(r"[A-Z0-9_]+", key) or key not in allowed:
        raise SystemExit(f"[-] ERROR: Disallowed key {key!r} on line {lineno} in release-signing.env.")
    raw_val = raw_val.strip()
    if len(raw_val) >= 2 and raw_val[0] == raw_val[-1] and raw_val[0] in ("'", '"'):
        if raw_val[0] == "'":
            val = raw_val[1:-1]
        else:
            parsed = shlex.split(raw_val, posix=True)
            if len(parsed) != 1:
                raise SystemExit(f"[-] ERROR: Invalid quoted value for {key} on line {lineno}.")
            val = parsed[0]
    elif any(ch in raw_val for ch in (chr(96), chr(36) + "(", ";", "|", "&", "\n", "\r")):
        raise SystemExit(f"[-] ERROR: Unsafe shell syntax in value for {key} on line {lineno}.")
    else:
        val = raw_val
    sys.stdout.buffer.write(key.encode("utf-8") + b"\0" + val.encode("utf-8") + b"\0")
PYENV
    )
fi


if [ -z "${GLIDEDROP_ANDROID_CERT_SHA256:-}" ]; then
    echo "[-] ERROR: GLIDEDROP_ANDROID_CERT_SHA256 is required for Android release builds." >&2
    exit 1
fi
if ! [[ "$GLIDEDROP_ANDROID_CERT_SHA256" =~ ^([[:xdigit:]]{64}|([[:xdigit:]]{2}:){31}[[:xdigit:]]{2})$ ]]; then
    echo "[-] ERROR: GLIDEDROP_ANDROID_CERT_SHA256 must be a 64-digit SHA-256 fingerprint, optionally colon-delimited." >&2
    exit 1
fi

if [ -n "${GLIDEDROP_KEYSTORE_PATH:-}" ] && [ ! -f "$GLIDEDROP_KEYSTORE_PATH" ] && [ -f "$ROOT_DIR/$GLIDEDROP_KEYSTORE_PATH" ]; then
    GLIDEDROP_KEYSTORE_PATH="$ROOT_DIR/$GLIDEDROP_KEYSTORE_PATH"
fi
if [ -z "${GLIDEDROP_KEYSTORE_PATH:-}" ] || [ -z "${GLIDEDROP_KEYSTORE_PASSWORD:-}" ] || [ -z "${GLIDEDROP_KEY_ALIAS:-}" ]; then
    echo "[-] ERROR: GLIDEDROP_KEYSTORE_PATH, GLIDEDROP_KEYSTORE_PASSWORD, and GLIDEDROP_KEY_ALIAS are required for Android release builds." >&2
    exit 1
fi
if [ ! -f "$GLIDEDROP_KEYSTORE_PATH" ]; then
    echo "[-] ERROR: GLIDEDROP_KEYSTORE_PATH does not exist: $GLIDEDROP_KEYSTORE_PATH" >&2
    exit 1
fi

MACOS_SIGN_MODE="adhoc"
if [ -n "${GLIDEDROP_CODESIGN_IDENTITY:-}" ] || [ -n "${GLIDEDROP_INSTALLER_IDENTITY:-}" ] || [ -n "${GLIDEDROP_NOTARY_PROFILE:-}" ]; then
    MACOS_SIGN_MODE="developer-id"
    if [ -z "${GLIDEDROP_CODESIGN_IDENTITY:-}" ]; then
        echo "[-] ERROR: GLIDEDROP_CODESIGN_IDENTITY is required for macOS release builds." >&2
        exit 1
    fi
    if [ -z "${GLIDEDROP_INSTALLER_IDENTITY:-}" ]; then
        echo "[-] ERROR: GLIDEDROP_INSTALLER_IDENTITY is required for signed PKG releases." >&2
        exit 1
    fi
    if [ -z "${GLIDEDROP_NOTARY_PROFILE:-}" ]; then
        echo "[-] ERROR: GLIDEDROP_NOTARY_PROFILE is required for notarization." >&2
        exit 1
    fi
    case "$GLIDEDROP_CODESIGN_IDENTITY" in
        "Developer ID Application:"*) ;;
        *) echo "[-] ERROR: GLIDEDROP_CODESIGN_IDENTITY must name a Developer ID Application identity." >&2; exit 1 ;;
    esac
    case "$GLIDEDROP_INSTALLER_IDENTITY" in
        "Developer ID Installer:"*) ;;
        *) echo "[-] ERROR: GLIDEDROP_INSTALLER_IDENTITY must name a Developer ID Installer identity." >&2; exit 1 ;;
    esac
fi

for tool in codesign pkgbuild hdiutil; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "[-] ERROR: Required macOS release tool not found: $tool" >&2
        exit 1
    fi
done
if [ "$MACOS_SIGN_MODE" = "developer-id" ]; then
    for tool in security pkgutil xcrun ditto; do
        if ! command -v "$tool" >/dev/null 2>&1; then
            echo "[-] ERROR: Required macOS release tool not found: $tool" >&2
            exit 1
        fi
    done
    if ! xcrun --find notarytool >/dev/null 2>&1 || ! xcrun --find stapler >/dev/null 2>&1; then
        echo "[-] ERROR: Xcode notarytool and stapler are required for macOS releases." >&2
        exit 1
    fi
    if ! IDENTITIES="$(security find-identity -v 2>&1)"; then
        echo "[-] ERROR: Could not inspect available Developer ID signing identities." >&2
        exit 1
    fi
    if ! grep -Fq "\"$GLIDEDROP_CODESIGN_IDENTITY\"" <<< "$IDENTITIES"; then
        echo "[-] ERROR: GLIDEDROP_CODESIGN_IDENTITY is not available in the keychain." >&2
        exit 1
    fi
    if ! grep -Fq "\"$GLIDEDROP_INSTALLER_IDENTITY\"" <<< "$IDENTITIES"; then
        echo "[-] ERROR: GLIDEDROP_INSTALLER_IDENTITY is not available in the keychain." >&2
        exit 1
    fi
    export GLIDEDROP_CODESIGN_IDENTITY GLIDEDROP_INSTALLER_IDENTITY GLIDEDROP_NOTARY_PROFILE
else
    echo "[!] macOS Developer ID credentials not configured; building ad-hoc signed community release."
fi

export GLIDEDROP_KEYSTORE_PATH="$(cd "$(dirname "$GLIDEDROP_KEYSTORE_PATH")" && pwd)/$(basename "$GLIDEDROP_KEYSTORE_PATH")"
export GLIDEDROP_KEYSTORE_PASSWORD GLIDEDROP_KEY_ALIAS GLIDEDROP_KEY_PASSWORD GLIDEDROP_ANDROID_CERT_SHA256

trap cleanup_staging EXIT
mkdir -p "$RELEASE_DIR"

# 1. Build Android APK
echo "[1/4] Building Android APK..."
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
echo "  -> Building signed non-debuggable release APK..."
./gradlew assembleRelease --no-daemon
APK_SRC="$ROOT_DIR/apps/kmp/app/build/outputs/apk/release/app-release.apk"
if [ ! -f "$APK_SRC" ]; then
    echo "[-] ERROR: Expected signed release APK not found at $APK_SRC" >&2
    exit 1
fi
APK_DEST="$RELEASE_DIR/GlideDrop-v${VERSION}.apk"
cp -f "$APK_SRC" "$APK_DEST"
APKSIGNER="$(command -v apksigner || true)"
if [ -z "$APKSIGNER" ] && [ -n "${ANDROID_HOME:-}" ]; then
    APKSIGNER="$(find "$ANDROID_HOME/build-tools" -name apksigner -type f 2>/dev/null | sort -V | tail -n 1 || true)"
fi
if [ -z "$APKSIGNER" ] || [ ! -x "$APKSIGNER" ]; then
    echo "[-] ERROR: apksigner is required to verify the built APK signing certificate." >&2
    exit 1
fi
EXPECTED_CERT_HEX="$(printf '%s' "$GLIDEDROP_ANDROID_CERT_SHA256" | tr -d ':' | tr '[:upper:]' '[:lower:]')"
ACTUAL_CERTS="$("$APKSIGNER" verify --print-certs "$APK_DEST" | awk '/SHA-256 digest:/{print tolower($NF)}')"
if [ "$(printf '%s\n' "$ACTUAL_CERTS" | grep -c '^[0-9a-f]\{64\}$' || true)" -ne 1 ] || [ "$ACTUAL_CERTS" != "$EXPECTED_CERT_HEX" ]; then
    echo "[-] ERROR: Built APK signing certificate does not match GLIDEDROP_ANDROID_CERT_SHA256." >&2
    exit 1
fi
echo "  -> Created and verified cert: $APK_DEST ($(du -h "$APK_DEST" | cut -f1))"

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

# Notarize and staple the app bundle itself when Developer ID signing is configured.
if [ "$MACOS_SIGN_MODE" = "developer-id" ]; then
    APP_NOTARY_ZIP="$(mktemp "${TMPDIR:-/tmp}/glidedrop_app_XXXXXX.zip")"
    chmod 600 "$APP_NOTARY_ZIP"
    ditto -c -k --keepParent "$ROOT_DIR/GlideDrop.app" "$APP_NOTARY_ZIP"
    xcrun notarytool submit "$APP_NOTARY_ZIP" --keychain-profile "$GLIDEDROP_NOTARY_PROFILE" --wait
    rm -f "$APP_NOTARY_ZIP"
    APP_NOTARY_ZIP=""
    xcrun stapler staple "$ROOT_DIR/GlideDrop.app"
    xcrun stapler validate "$ROOT_DIR/GlideDrop.app"
fi

# 3. Create macOS DMG Package
echo "[4/5] Creating macOS DMG installer..."
DMG_DEST="$RELEASE_DIR/GlideDrop-v${VERSION}.dmg"
DMG_TMP="$(mktemp -d "${TMPDIR:-/tmp}/glidedrop_dmg_XXXXXX")"
chmod 700 "$DMG_TMP"
cp -R "$ROOT_DIR/GlideDrop.app" "$DMG_TMP/"
ln -s /Applications "$DMG_TMP/Applications"

# Set custom volume icon
if [ -f "$ROOT_DIR/apps/macos/Resources/AppIcon.icns" ]; then
  cp -f "$ROOT_DIR/apps/macos/Resources/AppIcon.icns" "$DMG_TMP/.VolumeIcon.icns"
  if command -v SetFile >/dev/null 2>&1; then
    SetFile -a C "$DMG_TMP" 2>/dev/null || true
  fi
fi

# Provide installation guidance without weakening Gatekeeper.
if [ "$MACOS_SIGN_MODE" = "developer-id" ]; then
cat > "$DMG_TMP/READ ME - HOW TO OPEN.txt" << EOF
===========================================================
  GlideDrop v${VERSION} - Installation & First Launch Guide
===========================================================

1. Drag "GlideDrop.app" into the "Applications" folder.
2. Open GlideDrop normally. macOS validates its Developer ID signature and notarization.
3. If macOS blocks the app, do not remove quarantine or bypass Gatekeeper; contact support.

===========================================================
EOF
else
cat > "$DMG_TMP/READ ME - HOW TO OPEN.txt" << EOF
===========================================================
  GlideDrop v${VERSION} - Installation & First Launch Guide
===========================================================

1. Verify this download against SHA256SUMS.txt from the official GitHub Release.
2. Drag "GlideDrop.app" into the "Applications" folder.
3. This community build is ad-hoc (self-signed). On first launch, open System Settings -> Privacy & Security -> Open Anyway.

===========================================================
EOF
fi
rm -f "$DMG_DEST"
hdiutil create -volname "GlideDrop v${VERSION}" -srcfolder "$DMG_TMP" -ov -format ULMO "$DMG_DEST"
rm -rf "$DMG_TMP"
echo "  -> Created: $DMG_DEST ($(du -h "$DMG_DEST" | cut -f1))"

PKG_DEST="$RELEASE_DIR/GlideDrop-v${VERSION}.pkg"
if [ "$MACOS_SIGN_MODE" = "developer-id" ]; then
    # Sign, notarize, and staple the DMG.
    codesign --force --timestamp --sign "$GLIDEDROP_CODESIGN_IDENTITY" "$DMG_DEST"
    codesign --verify --strict "$DMG_DEST"
    xcrun notarytool submit "$DMG_DEST" --keychain-profile "$GLIDEDROP_NOTARY_PROFILE" --wait
    xcrun stapler staple "$DMG_DEST"
    xcrun stapler validate "$DMG_DEST"
    echo "  -> Created and notarized: $DMG_DEST ($(du -h "$DMG_DEST" | cut -f1))"

    # Create a signed PKG without an installer script that alters quarantine.
    echo "[+] Creating signed macOS PKG installer..."
    pkgbuild --component "$ROOT_DIR/GlideDrop.app" \
             --install-location "/Applications" \
             --sign "$GLIDEDROP_INSTALLER_IDENTITY" \
             --compression latest \
             --min-os-version 13.0 \
             "$PKG_DEST"
    pkgutil --check-signature "$PKG_DEST"
    xcrun notarytool submit "$PKG_DEST" --keychain-profile "$GLIDEDROP_NOTARY_PROFILE" --wait
    xcrun stapler staple "$PKG_DEST"
    xcrun stapler validate "$PKG_DEST"
    echo "  -> Created and notarized: $PKG_DEST ($(du -h "$PKG_DEST" | cut -f1))"
else
    echo "[+] Creating ad-hoc macOS PKG installer..."
    pkgbuild --component "$ROOT_DIR/GlideDrop.app" \
             --install-location "/Applications" \
             --compression latest \
             --min-os-version 13.0 \
             "$PKG_DEST"
    echo "  -> Created ad-hoc PKG: $PKG_DEST ($(du -h "$PKG_DEST" | cut -f1))"
fi

# 4. Generate SHA256 Checksums
echo "[6/6] Calculating SHA-256 Checksums..."
cd "$RELEASE_DIR"
FILES_TO_SUM=("GlideDrop-v${VERSION}.apk" "GlideDrop-v${VERSION}.exe" "GlideDrop-Setup-v${VERSION}.exe" "GlideDrop-v${VERSION}.dmg" "GlideDrop-v${VERSION}.pkg")
shasum -a 256 "${FILES_TO_SUM[@]}" > "$RELEASE_DIR/SHA256SUMS.txt"
cat "$RELEASE_DIR/SHA256SUMS.txt"

echo "====================================================="
echo " Release v${VERSION} build complete in $RELEASE_DIR"
echo "====================================================="

