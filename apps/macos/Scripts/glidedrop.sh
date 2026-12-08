#!/usr/bin/env bash
set -euo pipefail

# GlideDrop macOS Daemon & Open-Core Transport Launcher
# Orchestrates the native Swift BLE/UI daemon and the compiled GlideDrop Core engine (glidedrop-transport).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
STATE_DIR="${GLIDEDROP_STATE_DIR:-$HOME/.glidedrop}"
mkdir -p "$STATE_DIR"
chmod 700 "$STATE_DIR"

PID_FILE="$STATE_DIR/daemon.pid"
AWDL_MDNS_PID_FILE="$STATE_DIR/awdl-mdns.pid"
BLE_PID_FILE="$STATE_DIR/ble-daemon.pid"
LOG_FILE="$STATE_DIR/daemon.log"
BLE_LOG_FILE="$STATE_DIR/ble-daemon.log"

if [[ -x "/Applications/GlideDrop.app/Contents/MacOS/GlideDrop" ]]; then
  BLE_BIN="/Applications/GlideDrop.app/Contents/MacOS/GlideDrop"
elif [[ -x "$SCRIPT_DIR/GlideDrop.app/Contents/MacOS/GlideDrop" ]]; then
  BLE_BIN="$SCRIPT_DIR/GlideDrop.app/Contents/MacOS/GlideDrop"
else
  BLE_BIN="$STATE_DIR/glidedrop-daemon"
fi

# Ports are always OS-assigned (bind to 0); the bound values are published via port files in $STATE_DIR.
PORT=0

PYTHON_BIN="${GLIDEDROP_PYTHON_BIN:-$(command -v python3 2>/dev/null || echo /usr/bin/python3)}"

resolve_transport_bin() {
  if [[ -n "${GLIDEDROP_TRANSPORT_BIN:-}" ]]; then
    if [[ -x "${GLIDEDROP_TRANSPORT_BIN}" ]]; then
      printf '%s\n' "$GLIDEDROP_TRANSPORT_BIN"
      return 0
    fi
    return 1
  fi
  local cand
  for cand in \
    "$SCRIPT_DIR/glidedrop-transport" \
    "$SCRIPT_DIR/../MacOS/glidedrop-transport" \
    "$STATE_DIR/glidedrop-transport" \
    "$SCRIPT_DIR/../../../packages/glidedrop-core/bin/macos-universal/glidedrop-transport" \
    "$SCRIPT_DIR/../../../target/release/glidedrop-transport" \
    "$SCRIPT_DIR/../../../target/aarch64-apple-darwin/release/glidedrop-transport" \
    "$SCRIPT_DIR/../../../target/x86_64-apple-darwin/release/glidedrop-transport"
  do
    if [[ -x "$cand" ]]; then
      printf '%s\n' "$cand"
      return 0
    fi
  done
  return 1
}

ensure_cert() {
  if [[ ! -f "$STATE_DIR/cert.pem" || ! -f "$STATE_DIR/key.pem" ]]; then
    (
      umask 077
      openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:prime256v1 \
        -pkeyopt ec_param_enc:named_curve \
        -keyout "$STATE_DIR/key.pem" -out "$STATE_DIR/cert.pem" \
        -days 3650 -nodes -subj "/CN=glidedrop" >/dev/null 2>&1
    )
  fi
  chmod 600 "$STATE_DIR/key.pem"
}

ensure_ble_bin() {
  local swift_src=""
  local picker_src=""
  if [[ -f "$SCRIPT_DIR/../Sources/glidedrop-daemon.swift" ]]; then
    swift_src="$SCRIPT_DIR/../Sources/glidedrop-daemon.swift"
    if [[ -f "$SCRIPT_DIR/../Sources/ProtocolPickerSheet.swift" ]]; then
      picker_src="$SCRIPT_DIR/../Sources/ProtocolPickerSheet.swift"
    fi
  elif [[ -f "$SCRIPT_DIR/glidedrop-daemon.swift" ]]; then
    swift_src="$SCRIPT_DIR/glidedrop-daemon.swift"
    if [[ -f "$SCRIPT_DIR/ProtocolPickerSheet.swift" ]]; then
      picker_src="$SCRIPT_DIR/ProtocolPickerSheet.swift"
    fi
  fi
  if [[ -n "$swift_src" ]] && [[ ! -x "$BLE_BIN" || "$swift_src" -nt "$BLE_BIN" || ( -n "$picker_src" && "$picker_src" -nt "$BLE_BIN" ) ]]; then
    local target_bin="$STATE_DIR/glidedrop-daemon"
    local swift_srcs=("$swift_src")
    if [[ -n "$picker_src" ]]; then
      swift_srcs+=("$picker_src")
    fi
    if xcrun swiftc -O "${swift_srcs[@]}" -o "$target_bin" >/dev/null 2>&1 && [[ -x "$target_bin" ]]; then
      chmod 700 "$target_bin" 2>/dev/null || true
      BLE_BIN="$target_bin"
    fi
    if [[ ! -d "$SCRIPT_DIR/GlideDrop.app" ]]; then
      APP_MACOS="$SCRIPT_DIR/GlideDrop.app/Contents/MacOS"
      APP_RES="$SCRIPT_DIR/GlideDrop.app/Contents/Resources"
      mkdir -p "$APP_MACOS" "$APP_RES"
      cp -f "$BLE_BIN" "$APP_MACOS/GlideDrop" 2>/dev/null || true
      cp -f "$SCRIPT_DIR/glidedrop.sh" "$APP_RES/glidedrop.sh" 2>/dev/null || true
      if [[ -f "$SCRIPT_DIR/../Resources/AppIcon.icns" ]]; then
        cp -f "$SCRIPT_DIR/../Resources/AppIcon.icns" "$APP_RES/AppIcon.icns" 2>/dev/null || true
      elif [[ -f "$SCRIPT_DIR/AppIcon.icns" ]]; then
        cp -f "$SCRIPT_DIR/AppIcon.icns" "$APP_RES/AppIcon.icns" 2>/dev/null || true
      fi
      chmod +x "$APP_RES/glidedrop.sh" 2>/dev/null || true
      APP_VER="$(cat "$SCRIPT_DIR/../../../VERSION" 2>/dev/null || cat "$SCRIPT_DIR/../VERSION" 2>/dev/null || echo "1.0.0")"
      cat > "$SCRIPT_DIR/GlideDrop.app/Contents/Info.plist" << PLIST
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
  <string>${APP_VER}</string>
  <key>CFBundleVersion</key>
  <string>${APP_VER}</string>
  <key>LSMinimumSystemVersion</key>
  <string>13.0</string>
  <key>NSHighResolutionCapable</key>
  <true/>
  <key>NSBluetoothAlwaysUsageDescription</key>
  <string>GlideDrop uses Bluetooth LE to discover and transfer files with nearby devices.</string>
  <key>NSLocationUsageDescription</key>
  <string>GlideDrop needs Location access so macOS lets it see Wi-Fi network names when joining a nearby device's peer-to-peer group and returning to your home Wi-Fi. Your location is never read or stored.</string>
  <key>NSLocationWhenInUseUsageDescription</key>
  <string>GlideDrop needs Location access so macOS lets it see Wi-Fi network names when joining a nearby device's peer-to-peer group and returning to your home Wi-Fi. Your location is never read or stored.</string>
  <key>NSLocalNetworkUsageDescription</key>
  <string>GlideDrop requires local network access to discover nearby devices and transfer files securely.</string>
</dict>
</plist>
PLIST
    fi
  fi
}

snapshot_macos_defaults() {
  local snap_file="$STATE_DIR/prev_defaults.json"
  if [[ -f "$snap_file" ]]; then
    return 0
  fi
  "${PYTHON_BIN:-python3}" - "$snap_file" << 'PYDEF' >/dev/null 2>&1 || true
import json, subprocess, sys
from pathlib import Path

snap_path = Path(sys.argv[1])
targets = [
    ("com.apple.NetworkBrowser", "BrowseAllInterfaces"),
    ("com.apple.Sharing", "BrowseAllInterfaces"),
    ("com.apple.Sharing", "DisableAWDL"),
]
snapshot = {}
for domain, key in targets:
    res = subprocess.run(["defaults", "read", domain, key], capture_output=True, text=True)
    entry_key = f"{domain}:{key}"
    if res.returncode == 0:
        snapshot[entry_key] = {"present": True, "raw": res.stdout.strip()}
    else:
        snapshot[entry_key] = {"present": False}
tmp = snap_path.with_name(f"{snap_path.name}.tmp")
tmp.write_text(json.dumps(snapshot), encoding="utf-8")
tmp.replace(snap_path)
PYDEF
}

restore_macos_defaults() {
  local snap_file="$STATE_DIR/prev_defaults.json"
  if [[ -f "$snap_file" ]]; then
    "${PYTHON_BIN:-python3}" - "$snap_file" << 'PYDEF' >/dev/null 2>&1 || true
import json, subprocess, sys
from pathlib import Path

snap_path = Path(sys.argv[1])
try:
    snapshot = json.loads(snap_path.read_text(encoding="utf-8"))
except Exception:
    snapshot = {}
targets = [
    ("com.apple.NetworkBrowser", "BrowseAllInterfaces"),
    ("com.apple.Sharing", "BrowseAllInterfaces"),
    ("com.apple.Sharing", "DisableAWDL"),
]
for domain, key in targets:
    info = snapshot.get(f"{domain}:{key}", {})
    if isinstance(info, dict) and info.get("present"):
        raw = str(info.get("raw") or "").strip().lower()
        if raw in ("1", "true", "yes"):
            subprocess.run(["defaults", "write", domain, key, "-bool", "true"], check=False)
        elif raw in ("0", "false", "no"):
            subprocess.run(["defaults", "write", domain, key, "-bool", "false"], check=False)
        else:
            subprocess.run(["defaults", "write", domain, key, str(info.get("raw") or "")], check=False)
    else:
        subprocess.run(["defaults", "delete", domain, key], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)
snap_path.unlink(missing_ok=True)
PYDEF
  fi
}

pid_matches_file() {
  local pf="$1"
  local regex="$2"
  [[ -f "$pf" ]] || return 1
  local _p
  _p="$(cat "$pf" 2>/dev/null || true)"
  [[ "$_p" =~ ^[0-9]+$ ]] && [[ "$_p" -gt 1 ]] || return 1
  local _cmd
  _cmd="$(ps -p "$_p" -o command= 2>/dev/null || true)"
  [[ -n "$_cmd" ]] && printf '%s\n' "$_cmd" | grep -Eq "$regex"
}

kill_pid_if_matches() {
  local pf="$1"
  local regex="$2"
  if [[ -f "$pf" ]]; then
    if pid_matches_file "$pf" "$regex"; then
      local _p
      _p="$(cat "$pf" 2>/dev/null || true)"
      kill "$_p" 2>/dev/null || true
    fi
    rm -f "$pf"
  fi
}

stop_http_daemons() {
  kill_pid_if_matches "$PID_FILE" "glidedrop-transport.*serve|glidedrop\\.sh"
  local _stale_pids
  _stale_pids="$(ps -eo pid=,command= 2>/dev/null | grep -F "$STATE_DIR/cert.pem" | grep -F "glidedrop-transport" | awk '{print $1}' || true)"
  if [[ -n "$_stale_pids" ]]; then
    for _sp in $_stale_pids; do
      kill "$_sp" 2>/dev/null || true
    done
  fi
  kill_pid_if_matches "$AWDL_MDNS_PID_FILE" "dns-sd.*_airdrop\\._tcp"
  kill_pid_if_matches "$STATE_DIR/lan-mdns.pid" "dns-sd.*_glidedrop\\._tcp"
  rm -f "$STATE_DIR/mac_rx_port" "$STATE_DIR/finder_proxy_port" "$STATE_DIR/finder_proxy.sock" "$STATE_DIR/finder_proxy_sock" "$STATE_DIR/usb_peers.json" 2>/dev/null || true
}

stop_daemons() {
  stop_http_daemons
  local ble_pid=""
  if pid_matches_file "$BLE_PID_FILE" "glidedrop-daemon|GlideDrop"; then
    ble_pid="$(cat "$BLE_PID_FILE" 2>/dev/null || true)"
  fi
  kill_pid_if_matches "$BLE_PID_FILE" "glidedrop-daemon|GlideDrop"
  pkill -x "glidedrop-daemon" 2>/dev/null || true
  pkill -x "GlideDrop" 2>/dev/null || true
  local _wait=0
  while [[ $_wait -lt 30 ]]; do
    if [[ -n "$ble_pid" ]] && kill -0 "$ble_pid" 2>/dev/null; then
      sleep 0.1
      _wait=$((_wait + 1))
      continue
    fi
    if pgrep -x "GlideDrop" >/dev/null 2>&1 || pgrep -x "glidedrop-daemon" >/dev/null 2>&1; then
      sleep 0.1
      _wait=$((_wait + 1))
      continue
    fi
    break
  done
  rm -f "$STATE_DIR/tx_in_progress.lock" "$STATE_DIR/rx_in_progress.lock" "$STATE_DIR/transfer_progress.json" "$STATE_DIR/cancel_transfer.flag" "$STATE_DIR/lan_fallback_active.flag" "$STATE_DIR/pending_ask.json" "$STATE_DIR/wp2p_authorized_session.json" "$STATE_DIR/p2p_session_token.json" "$STATE_DIR/p2p_outgoing_token.json" "$STATE_DIR/active_p2p_session.json" "$STATE_DIR/awdl_bridge_port" "$STATE_DIR/pinned_peer_tls_fingerprint.txt" 2>/dev/null || true
}

acquire_start_lock() {
  local lock_dir="$STATE_DIR/.start_daemons.lock"
  local waited=0
  while ! mkdir "$lock_dir" 2>/dev/null; do
    local holder_pid
    holder_pid=$(cat "$lock_dir/pid" 2>/dev/null || true)
    if [[ -n "$holder_pid" ]] && ! kill -0 "$holder_pid" 2>/dev/null; then
      rm -rf "$lock_dir" 2>/dev/null || true
      continue
    fi
    waited=$((waited + 1))
    if (( waited > 100 )); then
      rm -rf "$lock_dir" 2>/dev/null || true
      waited=0
      continue
    fi
    sleep 0.05
  done
  echo $$ >"$lock_dir/pid" 2>/dev/null || true
}

release_start_lock() {
  rm -rf "$STATE_DIR/.start_daemons.lock" 2>/dev/null || true
}

start_daemons() {
  acquire_start_lock
  trap release_start_lock EXIT INT TERM
  if [[ "${SKIP_BLE_RESTART:-0}" == "1" ]]; then
    stop_http_daemons
  else
    stop_daemons
    rm -f "$STATE_DIR/active_peers.json" "$STATE_DIR/p2p_status"
  fi
  ensure_cert
  ensure_ble_bin

  TRANSPORT_BIN="$(resolve_transport_bin || true)"
  if [[ -z "$TRANSPORT_BIN" ]]; then
    release_start_lock
    trap - EXIT INT TERM
    echo "[-] GlideDrop Core binary (glidedrop-transport) not found. Install GlideDrop Core package or run 'make package-core'." >&2
    exit 1
  fi

  snapshot_macos_defaults
  defaults write com.apple.NetworkBrowser BrowseAllInterfaces -bool true
  defaults write com.apple.Sharing BrowseAllInterfaces -bool true
  defaults delete com.apple.Sharing DisableAWDL 2>/dev/null || true

  if [[ "${SKIP_BLE_RESTART:-0}" != "1" ]] && ! pgrep -f "GlideDrop.app" >/dev/null 2>&1 && ! pgrep -x "GlideDrop" >/dev/null 2>&1; then
    if ! pid_matches_file "$BLE_PID_FILE" "glidedrop-daemon|GlideDrop"; then
      if [[ -x "$BLE_BIN" ]]; then
        nohup "$BLE_BIN" daemon >"$BLE_LOG_FILE" 2>&1 < /dev/null &
        echo $! >"$BLE_PID_FILE"
      fi
    fi
  fi

  nohup env GLIDEDROP_STATE_DIR="$STATE_DIR" GLIDEDROP_CLAUDE_PYTHON="$PYTHON_BIN" "$TRANSPORT_BIN" serve \
    --cert "$STATE_DIR/cert.pem" \
    --key "$STATE_DIR/key.pem" \
    --port "$PORT" \
    --downloads "$HOME/Downloads" \
    --script-path "$SCRIPT_DIR/glidedrop.sh" >"$LOG_FILE" 2>&1 < /dev/null &
  echo $! >"$PID_FILE"

  release_start_lock
  trap - EXIT INT TERM
  echo "[+] GlideDrop P2P Receiver (OS-assigned port, see $STATE_DIR/mac_rx_port) running."
}

MODE="${1:-status}"

case "$MODE" in
  on)
    start_daemons
    ;;
  restart-receiver|restart|restart-lan)
    SKIP_BLE_RESTART=1 start_daemons
    ;;
  off)
    stop_daemons
    restore_macos_defaults
    echo "[+] Stopped GlideDrop daemons and restored defaults."
    ;;
  status)
    echo "=== GlideDrop Status ==="
    _rx_port="$(cat "$STATE_DIR/mac_rx_port" 2>/dev/null || echo "unassigned")"
    _fp_sock="$(cat "$STATE_DIR/finder_proxy_sock" 2>/dev/null || echo "$STATE_DIR/finder_proxy.sock")"
    _awdl_port="$(cat "$STATE_DIR/awdl_bridge_port" 2>/dev/null || echo "unassigned")"
    _awdl_id="$(cat "$STATE_DIR/awdl_instance_id" 2>/dev/null || echo "unregistered")"
    if pid_matches_file "$PID_FILE" "glidedrop-transport.*serve|glidedrop\\.sh"; then
      echo "Core Receiver: RUNNING (PID $(cat "$PID_FILE"), port $_rx_port -> ~/Downloads, Unix Proxy $_fp_sock)"
    else
      echo "Core Receiver: STOPPED"
    fi
    if pid_matches_file "$AWDL_MDNS_PID_FILE" "dns-sd.*_airdrop\\._tcp"; then
      echo "Finder Bridge: ADVERTISING (${_awdl_id}._airdrop._tcp.local.:${_awdl_port})"
    else
      echo "Finder Bridge: STOPPED"
    fi
    if pid_matches_file "$BLE_PID_FILE" "glidedrop-daemon|GlideDrop"; then
      echo "UI / BLE Daemon: RUNNING (PID $(cat "$BLE_PID_FILE") -> ~/Downloads)"
    else
      echo "UI / BLE Daemon: STOPPED"
    fi
    ;;
  send)
    shift
    if [[ $# -lt 1 ]]; then
      SELECTED="$(osascript -e 'tell application "Finder"
        if (count of selection) > 0 then
          return POSIX path of (item 1 of (get selection) as alias)
        end if
      end tell' 2>/dev/null || true)"
      if [[ -z "$SELECTED" || ! -e "$SELECTED" ]]; then
        SELECTED="$(osascript -e 'POSIX path of (choose file with prompt "Select a file to send via GlideDrop:")' 2>/dev/null || true)"
      fi
      if [[ -z "$SELECTED" ]]; then
        exit 0
      fi
      set -- "$SELECTED"
    fi
    ensure_ble_bin
    HAS_PEER_ARG=0
    CLI_PROTOCOL=""
    _scan_args=("$@")
    _idx=0
    while [[ $_idx -lt ${#_scan_args[@]} ]]; do
      _cur="${_scan_args[$_idx]}"
      if [[ "$_cur" == "--" ]]; then
        break
      elif [[ "$_cur" == "--peer" ]]; then
        HAS_PEER_ARG=1
        _idx=$((_idx + 2))
      elif [[ "$_cur" == --peer=* ]]; then
        HAS_PEER_ARG=1
        _idx=$((_idx + 1))
      elif [[ "$_cur" == "--pin" || "$_cur" == "--serial" ]]; then
        _idx=$((_idx + 2))
      elif [[ "$_cur" == --pin=* || "$_cur" == --serial=* ]]; then
        _idx=$((_idx + 1))
      elif [[ "$_cur" == "--protocol" ]]; then
        CLI_PROTOCOL="${_scan_args[$((_idx + 1))]:-}"
        _idx=$((_idx + 2))
      elif [[ "$_cur" == --protocol=* ]]; then
        CLI_PROTOCOL="${_cur#--protocol=}"
        _idx=$((_idx + 1))
      else
        break
      fi
    done

    REQ_PROTOCOL="$(printf '%s' "${CLI_PROTOCOL:-${GLIDEDROP_PROTOCOL:-}}" | tr '[:upper:]' '[:lower:]' | xargs)"

    if [[ "$REQ_PROTOCOL" == "ble" ]]; then
      if [[ -x "$BLE_BIN" ]]; then
        if GLIDEDROP_PROTOCOL="ble" "$BLE_BIN" send "$@"; then
          osascript -e "display notification \"Sent to nearby device\" with title \"GlideDrop Complete\"" 2>/dev/null || true
          exit 0
        else
          ble_rc=$?
          rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
          exit "$ble_rc"
        fi
      else
        rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
        echo "[-] GlideDrop BLE binary not found at $BLE_BIN" >&2
        exit 1
      fi
    fi

    TRANSPORT_BIN="$(resolve_transport_bin || true)"
    if [[ -z "$TRANSPORT_BIN" ]]; then
      echo "[-] GlideDrop Core binary (glidedrop-transport) not found. Install GlideDrop Core package or run 'make package-core'." >&2
      exit 1
    fi

    if [[ "$REQ_PROTOCOL" == "p2p" && "$HAS_PEER_ARG" -ne 1 && "${GLIDEDROP_TARGET_PEER_ID:-}" != desktop-* ]]; then
      if [[ -x "$BLE_BIN" ]]; then
        if GLIDEDROP_PROTOCOL="p2p" "$BLE_BIN" send "$@"; then
          osascript -e "display notification \"Sent to nearby device\" with title \"GlideDrop Complete\"" 2>/dev/null || true
          exit 0
        else
          ble_rc=$?
          rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
          exit "$ble_rc"
        fi
      else
        rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
        echo "[-] GlideDrop BLE binary not found at $BLE_BIN" >&2
        exit 1
      fi
    fi

    TX_PID=""
    SIGNAL_CANCELLED=0
    cleanup_send_tx() {
      SIGNAL_CANCELLED=1
      if [[ -n "$TX_PID" ]]; then
        kill -TERM "$TX_PID" 2>/dev/null || true
      fi
    }
    trap cleanup_send_tx TERM INT
    rc=0
    GLIDEDROP_STATE_DIR="$STATE_DIR" GLIDEDROP_PROTOCOL="$REQ_PROTOCOL" "$TRANSPORT_BIN" send "$@" &
    TX_PID=$!
    wait "$TX_PID" || rc=$?
    if [[ "$SIGNAL_CANCELLED" -eq 1 ]]; then
      wait "$TX_PID" 2>/dev/null || true
      rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
      rc=44
    fi
    trap - TERM INT
    if [[ "$rc" -ne 0 ]]; then
      if [[ "$rc" -eq 45 ]]; then
        exit 1
      fi
      if [[ "$REQ_PROTOCOL" == "usb" || "$REQ_PROTOCOL" == "lan" ]]; then
        if [[ "$HAS_PEER_ARG" -ne 1 ]]; then
          rm -f "$STATE_DIR/cancel_transfer.flag"
        fi
        exit "$rc"
      fi
      if [[ "$REQ_PROTOCOL" == "p2p" ]]; then
        if [[ "$rc" -eq 48 || ( "$rc" -eq 1 && "$HAS_PEER_ARG" -ne 1 ) ]]; then
          echo "[*] Launching direct 5GHz Wi-Fi Direct P2P..."
          if [[ -x "$BLE_BIN" ]]; then
            if GLIDEDROP_TARGET_PEER_ID="" GLIDEDROP_PROTOCOL="p2p" "$BLE_BIN" send "$@"; then
              osascript -e "display notification \"Sent to nearby device\" with title \"GlideDrop Complete\"" 2>/dev/null || true
              exit 0
            else
              ble_rc=$?
              rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
              exit "$ble_rc"
            fi
          fi
        fi
        if [[ "$HAS_PEER_ARG" -ne 1 ]]; then
          rm -f "$STATE_DIR/cancel_transfer.flag"
        fi
        exit "$rc"
      fi
      if [[ "$rc" -eq 48 ]]; then
        echo "[*] Upgrading Android transfer to direct 5GHz Wi-Fi Direct P2P..."
        if [[ -x "$BLE_BIN" ]]; then
          if GLIDEDROP_TARGET_PEER_ID="" "$BLE_BIN" send "$@"; then
            osascript -e "display notification \"Sent to nearby device\" with title \"GlideDrop Complete\"" 2>/dev/null || true
            exit 0
          else
            ble_rc=$?
            rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
            if [[ "$ble_rc" -eq 43 || "$ble_rc" -eq 44 || "$ble_rc" -eq 46 || "$ble_rc" -eq 47 ]]; then
              rm -f "$STATE_DIR/cancel_transfer.flag"
              exit "$ble_rc"
            fi
          fi
        fi
        echo "[!] Direct 5GHz Wi-Fi Direct unavailable; falling back to LAN..."
        lan_rc=0
        GLIDEDROP_STATE_DIR="$STATE_DIR" GLIDEDROP_FORCE_LAN=1 "$TRANSPORT_BIN" send "$@" || lan_rc=$?
        if [[ "$lan_rc" -ne 0 && "$HAS_PEER_ARG" -ne 1 ]]; then
          rm -f "$STATE_DIR/cancel_transfer.flag"
        fi
        exit "$lan_rc"
      fi
      if [[ "$rc" -eq 43 || "$rc" -eq 44 || "$rc" -eq 46 || "$rc" -eq 47 || "$rc" -eq 49 || "$HAS_PEER_ARG" -eq 1 || "${GLIDEDROP_TARGET_PEER_ID:-}" == desktop-* ]]; then
        if [[ "$HAS_PEER_ARG" -ne 1 ]]; then
          rm -f "$STATE_DIR/cancel_transfer.flag"
        fi
        exit "$rc"
      fi
      echo "[*] Launching GlideDrop P2P engine..."
      if [[ -x "$BLE_BIN" ]]; then
        if "$BLE_BIN" send "$@"; then
          osascript -e "display notification \"Sent to nearby device\" with title \"GlideDrop Complete\"" 2>/dev/null || true
        else
          ble_rc=$?
          rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
          exit "$ble_rc"
        fi
      else
        rm -f "$STATE_DIR/transfer_progress.json" "$STATE_DIR/tx_in_progress.lock"
        echo "[-] GlideDrop BLE binary not found at $BLE_BIN" >&2
        exit 1
      fi
    fi
    ;;
  ui)
    SKIP_BLE_RESTART=1 start_daemons
    if pgrep -x "GlideDrop" >/dev/null 2>&1; then
      if pid_matches_file "$BLE_PID_FILE" "glidedrop-daemon|GlideDrop"; then
        "$BLE_BIN" >/dev/null 2>&1 || true
      else
        if ! open -b io.github.jakharamit44.glidedrop.mac >/dev/null 2>&1; then
          if [[ -d "$SCRIPT_DIR/../GlideDrop.app" ]]; then
            open -a "$SCRIPT_DIR/../GlideDrop.app" >/dev/null 2>&1 || true
          elif [[ -d "/Applications/GlideDrop.app" ]]; then
            open -a "/Applications/GlideDrop.app" >/dev/null 2>&1 || true
          fi
        fi
      fi
      echo "[+] Brought existing GlideDrop macOS UI window to front."
    elif pid_matches_file "$BLE_PID_FILE" "glidedrop-daemon|GlideDrop"; then
      "$BLE_BIN" >/dev/null 2>&1 || true
      echo "[+] Brought existing GlideDrop macOS UI window to front."
    else
      nohup "$BLE_BIN" >"$BLE_LOG_FILE" 2>&1 < /dev/null &
      echo $! >"$BLE_PID_FILE"
      echo "[+] Opened GlideDrop macOS UI window (PID $!)."
    fi
    ;;
  *)
    echo "Usage: $0 {on|off|status|ui|send [files_or_urls...]}"
    exit 1
    ;;
esac
