#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
VERSION="${GLIDEDROP_CORE_VERSION:-}"

while [ "$#" -gt 0 ]; do
  case "$1" in
    --version)
      shift
      if [ "$#" -eq 0 ] || [ -z "${1:-}" ]; then
        echo "[-] ERROR: --version requires a value" >&2
        exit 1
      fi
      VERSION="$1"
      ;;
    -h|--help)
      cat << 'USAGE'
Usage: ./scripts/fetch-core.sh [--version <version>]

Downloads the compiled GlideDrop Core package (macOS Universal CLI + JNI,
Android arm64/x86_64 JNI .so, and JVM Core JAR) from GitHub Releases, verifies
archive and manifest SHA-256 digests, and installs it under packages/glidedrop-core/.
USAGE
      exit 0
      ;;
    *)
      echo "[-] ERROR: Unknown argument: $1" >&2
      exit 1
      ;;
  esac
  shift
done

if [ -z "$VERSION" ]; then
  VERSION_FILE="$ROOT_DIR/VERSION"
  if [ ! -f "$VERSION_FILE" ]; then
    echo "[-] ERROR: VERSION file not found: $VERSION_FILE" >&2
    exit 1
  fi
  VERSION="$(cat "$VERSION_FILE")"
fi
if ! [[ "$VERSION" =~ ^(0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)$ ]]; then
  echo "[-] ERROR: VERSION must match MAJOR.MINOR.PATCH (minor/patch 0..99)." >&2
  exit 1
fi
if [ "${BASH_REMATCH[1]}" -gt 209999 ]; then
  echo "[-] ERROR: VERSION major must be at most 209999 for Android versionCode encoding." >&2
  exit 1
fi

ARCHIVE_NAME="glidedrop-core-v${VERSION}-macos-universal.tar.gz"
SHA_NAME="${ARCHIVE_NAME}.sha256"
BASE_URL="${GLIDEDROP_CORE_BASE_URL:-https://github.com/jakharamit44/glidedrop/releases/download/v${VERSION}}"
if [ "${GLIDEDROP_ALLOW_CUSTOM_CORE_URL:-0}" != "1" ]; then
  if ! [[ "$BASE_URL" =~ ^https://github\.com/jakharamit44/glidedrop/releases/ ]] || [[ "$BASE_URL" == *".."* ]]; then
    echo "[-] ERROR: GLIDEDROP_CORE_BASE_URL must start with https://github.com/jakharamit44/glidedrop/releases/ (set GLIDEDROP_ALLOW_CUSTOM_CORE_URL=1 to override)." >&2
    exit 1
  fi
fi

PKG_DIR="$ROOT_DIR/packages/glidedrop-core"
OUT_BIN="$PKG_DIR/bin/macos-universal/glidedrop-transport"

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/glidedrop-fetch-core.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT INT TERM

echo "[+] Downloading ${ARCHIVE_NAME} from ${BASE_URL}..."
curl -fsSL --proto '=https' --tlsv1.2 "${BASE_URL}/${ARCHIVE_NAME}" -o "${TMP_DIR}/${ARCHIVE_NAME}"
curl -fsSL --proto '=https' --tlsv1.2 "${BASE_URL}/${SHA_NAME}" -o "${TMP_DIR}/${SHA_NAME}"

echo "[+] Verifying archive SHA-256..."
(cd "$TMP_DIR" && shasum -a 256 -c "$SHA_NAME")

EXTRACT_DIR="${TMP_DIR}/extract"
mkdir -p "$EXTRACT_DIR"
python3 - "${TMP_DIR}/${ARCHIVE_NAME}" "$EXTRACT_DIR" << 'PYEOF'
import sys
import tarfile
from pathlib import Path

archive_path = Path(sys.argv[1])
dest_root = Path(sys.argv[2]).resolve()

MAX_MEMBER_BYTES = 256 * 1024 * 1024
MAX_TOTAL_BYTES = 512 * 1024 * 1024
total_extracted = 0
CHUNK_SIZE = 1024 * 1024

with tarfile.open(archive_path, "r:gz") as tf:
    for member in tf.getmembers():
        if member.issym() or member.islnk() or member.ischr() or member.isblk() or member.isfifo() or member.isdev():
            raise SystemExit(f"[-] ERROR: Unsafe archive member type rejected: {member.name}")
        member_path = Path(member.name)
        if member_path.is_absolute() or ".." in member_path.parts:
            raise SystemExit(f"[-] ERROR: Path traversal rejected in archive: {member.name}")
        resolved = (dest_root / member_path).resolve()
        if not resolved.is_relative_to(dest_root):
            raise SystemExit(f"[-] ERROR: Escaping path rejected in archive: {member.name}")
        if member.isdir():
            resolved.mkdir(parents=True, exist_ok=True)
        elif member.isfile():
            if member.size < 0 or member.size > MAX_MEMBER_BYTES:
                raise SystemExit(f"[-] ERROR: Archive member exceeds size cap ({member.size} bytes): {member.name}")
            resolved.parent.mkdir(parents=True, exist_ok=True)
            src_f = tf.extractfile(member)
            if src_f is None:
                raise SystemExit(f"[-] ERROR: Cannot read archive member: {member.name}")
            written = 0
            with src_f, open(resolved, "wb") as out_f:
                while True:
                    chunk = src_f.read(CHUNK_SIZE)
                    if not chunk:
                        break
                    written += len(chunk)
                    total_extracted += len(chunk)
                    if written > MAX_MEMBER_BYTES or total_extracted > MAX_TOTAL_BYTES:
                        raise SystemExit(f"[-] ERROR: Extracted archive exceeded byte cap at {member.name}")
                    out_f.write(chunk)
PYEOF

STAGED_MANIFEST="${EXTRACT_DIR}/manifest.json"
if [ ! -f "$STAGED_MANIFEST" ]; then
  echo "[-] ERROR: Core archive is missing manifest.json." >&2
  exit 1
fi

python3 - "$STAGED_MANIFEST" "$EXTRACT_DIR" "$PKG_DIR" << 'PYEOF'
import hashlib
import json
import os
import shutil
import sys
from pathlib import Path

manifest_path, extract_dir_s, pkg_dir_s = sys.argv[1:4]
extract_dir = Path(extract_dir_s).resolve()
pkg_dir = Path(pkg_dir_s).resolve()
data = json.loads(Path(manifest_path).read_text(encoding="utf-8"))
artifacts = data.get("artifacts", {})
if "macos-universal" not in artifacts:
    raise SystemExit("[-] ERROR: manifest.json missing macos-universal artifact.")

for key, meta in artifacts.items():
    rel = meta.get("path", "")
    expected_sha = (meta.get("sha256") or "").lower()
    if not rel or not expected_sha or Path(rel).is_absolute() or ".." in Path(rel).parts:
        raise SystemExit(f"[-] ERROR: Invalid artifact entry {key}: {meta}")
    src = (extract_dir / rel).resolve()
    if not src.is_relative_to(extract_dir) or not src.is_file():
        raise SystemExit(f"[-] ERROR: Missing or escaping staged artifact {rel} for {key}")
    actual_sha = hashlib.sha256(src.read_bytes()).hexdigest().lower()
    if actual_sha != expected_sha:
        raise SystemExit(f"[-] ERROR: SHA-256 mismatch for {key}: {actual_sha} != {expected_sha}")
    dest = (pkg_dir / rel).resolve()
    if not dest.is_relative_to(pkg_dir):
        raise SystemExit(f"[-] ERROR: Escaping destination path rejected for {key}: {rel}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, dest)
    mode = 0o755 if rel.startswith(("bin/", "jni/")) else 0o644
    os.chmod(dest, mode)
    print(f"[+] Installed {key}: {dest} (sha256={actual_sha})")
PYEOF

cp -f "$STAGED_MANIFEST" "$PKG_DIR/manifest.json"
[ -f "${EXTRACT_DIR}/CORE_LICENSE" ] && cp -f "${EXTRACT_DIR}/CORE_LICENSE" "$PKG_DIR/CORE_LICENSE"
[ -f "${EXTRACT_DIR}/README.md" ] && cp -f "${EXTRACT_DIR}/README.md" "$PKG_DIR/README.md"

if [ "$(uname -s)" = "Darwin" ] && [ -x "$OUT_BIN" ]; then
  "$OUT_BIN" --version
fi
