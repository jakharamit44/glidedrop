#!/usr/bin/env python3
"""Black-box regressions for glidedrop-transport core CLI and glidedrop.sh launcher.

Run: PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s apps/macos/Tests -p "test_glidedrop_transport.py" -v
"""
import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

MACOS_DIR = Path(__file__).resolve().parent.parent
ROOT_DIR = MACOS_DIR.parent.parent
SH_PATH = MACOS_DIR / "Scripts" / "glidedrop.sh"


def find_transport_binary() -> Path | None:
    candidates = [
        ROOT_DIR / "packages" / "glidedrop-core" / "bin" / "macos-universal" / "glidedrop-transport",
        ROOT_DIR / "target" / "debug" / "glidedrop-transport",
        ROOT_DIR / "target" / "release" / "glidedrop-transport",
        ROOT_DIR / "target" / "aarch64-apple-darwin" / "release" / "glidedrop-transport",
        ROOT_DIR / "target" / "x86_64-apple-darwin" / "release" / "glidedrop-transport",
    ]
    for cand in candidates:
        if cand.is_file() and os.access(cand, os.X_OK):
            return cand
    return None


def cpio_odc_entry(name: str, data: bytes = b"", mode: int = 0o100644) -> bytes:
    nb = name.encode("utf-8") + b"\0"
    hdr = (
        f"070707{0:06o}{2:06o}{mode:06o}{0:06o}{0:06o}{1:06o}{0:06o}"
        f"{0:011o}{len(nb):06o}{len(data):011o}"
    ).encode("ascii")
    return hdr + nb + data


def cpio_archive(*files: tuple[str, bytes, int]) -> bytes:
    out = bytearray()
    for name, data, mode in files:
        out.extend(cpio_odc_entry(name, data, mode))
    out.extend(cpio_odc_entry("TRAILER!!!", b"", 0))
    return bytes(out)


class TransportCoreTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="gdt-core-")
        self.root = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def _require_bin(self) -> Path:
        bin_path = find_transport_binary()
        if bin_path is None and (ROOT_DIR / "Cargo.toml").is_file():
            subprocess.run(
                ["cargo", "build", "--manifest-path", str(ROOT_DIR / "Cargo.toml"), "-p", "glidedrop-transport"],
                check=True,
                capture_output=True,
                text=True,
            )
            bin_path = find_transport_binary()
        if bin_path is None:
            self.skipTest("Prebuilt GlideDrop Core binary not present; run ./scripts/fetch-core.sh")
        return bin_path

    def test_version_matches_repo_version_file(self):
        bin_path = self._require_bin()
        expected = (ROOT_DIR / "VERSION").read_text(encoding="utf-8").strip()
        res = subprocess.run([str(bin_path), "--version"], capture_output=True, text=True, check=True)
        self.assertEqual(res.stdout.strip(), f"glidedrop-transport {expected}")

    def test_extract_valid_cpio_with_manifest(self):
        bin_path = self._require_bin()
        archive = self.root / "payload.cpio"
        dest = self.root / "out"
        payload = b"hello open-core rust extract"
        archive.write_bytes(cpio_archive(("./hello.txt", payload, 0o100644)))
        manifest = json.dumps([{"name": "hello.txt", "size": len(payload)}])
        res = subprocess.run(
            [str(bin_path), "extract", "--archive", str(archive), "--dest", str(dest), "--manifest-json", manifest],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertEqual((dest / "hello.txt").read_bytes(), payload)

    def test_extract_blocks_unapproved_traversal_and_symlink_payload(self):
        bin_path = self._require_bin()
        dest = self.root / "out"
        # Unapproved traversal name against manifest must fail
        trav_archive = self.root / "trav.cpio"
        trav_archive.write_bytes(cpio_archive(("../escape.txt", b"bad", 0o100644)))
        manifest = json.dumps([{"name": "expected.txt", "size": 3}])
        res = subprocess.run(
            [str(bin_path), "extract", "--archive", str(trav_archive), "--dest", str(dest), "--manifest-json", manifest],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res.returncode, 0)
        self.assertFalse((self.root / "escape.txt").exists())

        # Non-regular symlink with nonzero payload must fail
        sym_archive = self.root / "sym.cpio"
        sym_archive.write_bytes(cpio_archive(("./sym", b"/etc/passwd", 0o120777)))
        res2 = subprocess.run(
            [str(bin_path), "extract", "--archive", str(sym_archive), "--dest", str(dest), "--manifest-json", "[]"],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res2.returncode, 0)

    def test_glidedrop_sh_fails_closed_without_transport_binary(self):
        sample = self.root / "file.txt"
        sample.write_text("hi", encoding="utf-8")
        res = subprocess.run(
            ["bash", str(SH_PATH), "send", str(sample)],
            env={
                **os.environ,
                "HOME": str(self.root),
                "GLIDEDROP_STATE_DIR": str(self.root / "state"),
                "GLIDEDROP_TRANSPORT_BIN": "/nonexistent/glidedrop-transport",
            },
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertNotEqual(res.returncode, 0)
        self.assertIn("GlideDrop Core binary", res.stderr)

    def test_launcher_preserves_successful_transport_exit_when_signal_is_handled(self):
        sample = self.root / "file.txt"
        sample.write_text("hi", encoding="utf-8")
        state_dir = self.root / "state"
        state_dir.mkdir()
        fake_daemon = state_dir / "glidedrop-daemon"
        fake_daemon.write_text("#!/bin/bash\nexit 0\n", encoding="utf-8")
        fake_daemon.chmod(0o700)
        fake_transport = self.root / "glidedrop-transport"
        fake_transport.write_text("#!/bin/bash\ntrap 'exit 0' TERM\nkill -TERM \"$PPID\"\nexit 0\n", encoding="utf-8")
        fake_transport.chmod(0o700)

        res = subprocess.run(
            ["bash", str(SH_PATH), "send", "--protocol", "lan", str(sample)],
            env={
                **os.environ,
                "HOME": str(self.root),
                "GLIDEDROP_STATE_DIR": str(state_dir),
                "GLIDEDROP_TRANSPORT_BIN": str(fake_transport),
            },
            capture_output=True,
            text=True,
            check=False,
        )

        self.assertEqual(res.returncode, 0, res.stderr)

    def test_launcher_does_not_fallback_after_transport_is_signalled(self):
        sample = self.root / "file.txt"
        sample.write_text("hi", encoding="utf-8")
        state_dir = self.root / "state"
        state_dir.mkdir()
        fallback_log = self.root / "ble-fallback.log"
        fake_daemon = state_dir / "glidedrop-daemon"
        fake_daemon.write_text(
            '#!/bin/bash\nprintf invoked > "$GLIDEDROP_TEST_BLE_LOG"\nexit 0\n',
            encoding="utf-8",
        )
        fake_daemon.chmod(0o700)
        fake_transport = self.root / "glidedrop-transport"
        fake_transport.write_text('#!/bin/bash\nkill -TERM "$$"\n', encoding="utf-8")
        fake_transport.chmod(0o700)
        launcher_source = SH_PATH.read_text(encoding="utf-8")
        ble_resolution = (
            'if [[ -x "/Applications/GlideDrop.app/Contents/MacOS/GlideDrop" ]]; then\n'
            '  BLE_BIN="/Applications/GlideDrop.app/Contents/MacOS/GlideDrop"\n'
            'elif [[ -x "$SCRIPT_DIR/GlideDrop.app/Contents/MacOS/GlideDrop" ]]; then\n'
            '  BLE_BIN="$SCRIPT_DIR/GlideDrop.app/Contents/MacOS/GlideDrop"\n'
            'else\n'
            '  BLE_BIN="$STATE_DIR/glidedrop-daemon"\n'
            'fi'
        )
        self.assertIn(ble_resolution, launcher_source)
        launcher = self.root / "glidedrop.sh"
        launcher.write_text(
            launcher_source.replace(ble_resolution, 'BLE_BIN="$STATE_DIR/glidedrop-daemon"', 1),
            encoding="utf-8",
        )
        launcher.chmod(0o700)

        res = subprocess.run(
            ["bash", str(launcher), "send", str(sample)],
            env={
                **os.environ,
                "HOME": str(self.root),
                "GLIDEDROP_STATE_DIR": str(state_dir),
                "GLIDEDROP_TRANSPORT_BIN": str(fake_transport),
                "GLIDEDROP_PROTOCOL": "",
                "GLIDEDROP_TEST_BLE_LOG": str(fallback_log),
            },
            capture_output=True,
            text=True,
            check=False,
        )

        self.assertEqual(res.returncode, 44, res.stderr)
        self.assertFalse(fallback_log.exists(), "a signal-terminated transport must not fall back to BLE")

    def test_launcher_does_not_unlink_shared_cancel_or_receive_markers(self):
        source = SH_PATH.read_text(encoding="utf-8")
        shared_markers = ("$STATE_DIR/cancel_transfer.flag", "$STATE_DIR/rx_in_progress.lock")
        unsafe_unlinks = [
            line.strip()
            for line in source.splitlines()
            if "rm " in line and any(marker in line for marker in shared_markers)
        ]
        self.assertEqual(unsafe_unlinks, [], "shared cancellation/RX state must only be cleared under its owner/lock contract")

    def test_extract_nested_folder_and_empty_subfolder_hierarchy(self):
        bin_path = self._require_bin()
        archive = self.root / "folder.cpio"
        dest = self.root / "out_folder"
        payload = b"nested-asset"
        archive.write_bytes(
            cpio_archive(
                ("./Project/Sub/asset.bin", payload, 0o100644),
                ("./Project/EmptySub", b"", 0o040755),
            )
        )
        manifest = json.dumps(
            [
                {"name": "Project/Sub/asset.bin", "size": len(payload), "is_dir": False},
                {"name": "Project/EmptySub", "size": 0, "is_dir": True},
            ]
        )
        res = subprocess.run(
            [str(bin_path), "extract", "--archive", str(archive), "--dest", str(dest), "--manifest-json", manifest],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, res.stderr)
        self.assertEqual((dest / "Project" / "Sub" / "asset.bin").read_bytes(), payload)
        self.assertTrue((dest / "Project" / "EmptySub").is_dir())


if __name__ == "__main__":
    unittest.main()
