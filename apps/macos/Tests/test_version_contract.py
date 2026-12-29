#!/usr/bin/env python3
"""Regressions for the repository-wide VERSION contract."""

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parents[3]
VERSION = "9.8.7"
INVALID_VERSIONS = (None, "", "v1.2.3", "1.2", "210000.0.0", "1.100.0", "1.0.100")


class VersionContractTests(unittest.TestCase):
    def run_builder(self, script_relative_path, version):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            script = root / script_relative_path
            script.parent.mkdir(parents=True)
            script.write_text((ROOT_DIR / script_relative_path).read_text(encoding="utf-8"), encoding="utf-8")
            (root / "apps" / "kmp").mkdir(parents=True)
            home = root / "home"
            temp_dir = root / "tmp"
            temp_dir.mkdir()
            if version is not None:
                (root / "VERSION").write_text(version, encoding="utf-8")

            result = subprocess.run(
                ["bash", str(script)],
                env={
                    "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
                    "HOME": str(home),
                    "TMPDIR": str(temp_dir),
                },
                capture_output=True,
                text=True,
                check=False,
            )
            state = {
                "release_staged": (root / "release").exists(),
                "mac_state_created": (home / ".glidedrop").exists(),
            }
        return result, state

    def run_package_core(self, version):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            script = root / "scripts" / "package-core.sh"
            script.parent.mkdir(parents=True)
            script.write_text((ROOT_DIR / "scripts" / "package-core.sh").read_text(encoding="utf-8"), encoding="utf-8")
            (root / "Cargo.toml").write_text("", encoding="utf-8")
            (root / "core" / "jvm").mkdir(parents=True)
            (root / "core" / "jvm" / "build.gradle.kts").write_text("", encoding="utf-8")
            (root / "CORE_LICENSE").write_text("test license", encoding="utf-8")
            fake_bin = root / "bin"
            fake_bin.mkdir()
            (fake_bin / "rustup").write_text("#!/bin/sh" + chr(10) + "exit 0" + chr(10), encoding="utf-8")
            (fake_bin / "cargo").write_text("#!/bin/sh" + chr(10) + "echo 'native build blocked by test' >&2" + chr(10) + "exit 97" + chr(10), encoding="utf-8")
            (fake_bin / "rustup").chmod(0o755)
            (fake_bin / "cargo").chmod(0o755)
            if version is not None:
                (root / "VERSION").write_text(version, encoding="utf-8")

            result = subprocess.run(
                ["bash", str(script)],
                env={
                    "PATH": f"{fake_bin}:{os.environ.get('PATH', '/usr/bin:/bin')}",
                    "HOME": str(root / "home"),
                },
                capture_output=True,
                text=True,
                check=False,
            )
            state = {
                "release_staged": (root / "release").exists(),
                "package_staged": (root / "packages" / "glidedrop-core").exists(),
            }
        return result, state

    def run_script_with_blocked_tool(self, script_relative_path, version, tool_name, args=(), extra_env=None):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            script = root / script_relative_path
            script.parent.mkdir(parents=True, exist_ok=True)
            script.write_text((ROOT_DIR / script_relative_path).read_text(encoding="utf-8"), encoding="utf-8")
            temp_dir = root / "tmp"
            temp_dir.mkdir()
            fake_bin = root / "bin"
            fake_bin.mkdir()
            marker = root / "tool-called"
            stub = fake_bin / tool_name
            stub.write_text(
                "#!/bin/sh" + chr(10) + ': > "$TEST_TOOL_MARKER"' + chr(10)
                + "echo 'blocked by test' >&2" + chr(10) + "exit 97" + chr(10),
                encoding="utf-8",
            )
            stub.chmod(0o755)
            if version is not None:
                (root / "VERSION").write_text(version, encoding="utf-8")
            env = {
                "PATH": f"{fake_bin}:{os.environ.get('PATH', '/usr/bin:/bin')}",
                "HOME": str(root / "home"),
                "TMPDIR": str(temp_dir),
                "TEST_TOOL_MARKER": str(marker),
            }
            env.update(extra_env or {})

            result = subprocess.run(
                ["bash", str(script), *args],
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            tool_called = marker.exists()
        return result, tool_called

    def test_release_builder_rejects_missing_blank_and_malformed_versions_before_staging(self):
        for version in INVALID_VERSIONS:
            with self.subTest(version=version):
                result, state = self.run_builder(Path("scripts/build-release.sh"), version)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("VERSION", result.stderr)
                self.assertFalse(state["release_staged"])

    def test_macos_builder_rejects_missing_blank_and_malformed_versions_before_state_changes(self):
        for version in INVALID_VERSIONS:
            with self.subTest(version=version):
                result, state = self.run_builder(Path("apps/macos/Scripts/build.sh"), version)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("VERSION", result.stderr)
                self.assertFalse(state["mac_state_created"])

    def test_valid_version_is_used_by_both_build_entry_points(self):
        release_result, release_state = self.run_builder(Path("scripts/build-release.sh"), VERSION)
        self.assertIn(f"Building GlideDrop Release v{VERSION}", release_result.stdout)
        self.assertIn("GLIDEDROP_ANDROID_CERT_SHA256", release_result.stderr)
        self.assertFalse(release_state["release_staged"])

        mac_result, mac_state = self.run_builder(Path("apps/macos/Scripts/build.sh"), VERSION)
        self.assertIn(f"Building GlideDrop macOS daemon (v{VERSION})", mac_result.stdout)
        self.assertIn("GlideDrop Core binary", mac_result.stderr)
        self.assertTrue(mac_state["mac_state_created"])

    def test_package_core_rejects_missing_blank_and_malformed_versions_before_staging(self):
        for version in INVALID_VERSIONS:
            with self.subTest(version=version):
                result, state = self.run_package_core(version)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("VERSION", result.stderr)
                self.assertFalse(state["release_staged"])
                self.assertFalse(state["package_staged"])

    def test_package_core_uses_valid_version_before_native_build(self):
        result, state = self.run_package_core(VERSION)
        self.assertIn(f"Packaging GlideDrop Core v{VERSION}", result.stdout)
        self.assertIn("native build blocked by test", result.stderr)
        self.assertTrue(state["release_staged"])

    def test_fetch_core_rejects_invalid_versions_before_network_access(self):
        for version in INVALID_VERSIONS:
            with self.subTest(version=version):
                result, tool_called = self.run_script_with_blocked_tool(
                    Path("scripts/fetch-core.sh"), version, "curl"
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("VERSION", result.stderr)
                self.assertFalse(tool_called)

    def test_fetch_core_accepts_an_explicit_version_override(self):
        result, tool_called = self.run_script_with_blocked_tool(
            Path("scripts/fetch-core.sh"), None, "curl", args=("--version", VERSION)
        )
        self.assertIn(f"Downloading glidedrop-core-v{VERSION}", result.stdout)
        self.assertIn("blocked by test", result.stderr)
        self.assertTrue(tool_called)

    def test_sync_public_rejects_invalid_versions_before_git_access(self):
        for version in INVALID_VERSIONS:
            with self.subTest(version=version):
                result, tool_called = self.run_script_with_blocked_tool(
                    Path("scripts/sync-public.sh"), version, "git"
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("VERSION", result.stderr)
                self.assertFalse(tool_called)

    def test_sync_public_accepts_a_valid_version_before_archive(self):
        result, tool_called = self.run_script_with_blocked_tool(
            Path("scripts/sync-public.sh"), VERSION, "git"
        )
        self.assertIn("Exporting clean snapshot", result.stdout)
        self.assertIn("blocked by test", result.stderr)
        self.assertTrue(tool_called)

    def test_make_gradle_and_web_have_no_stale_version_fallbacks(self):
        fetch_core = (ROOT_DIR / "scripts" / "fetch-core.sh").read_text(encoding="utf-8")
        sync_public = (ROOT_DIR / "scripts" / "sync-public.sh").read_text(encoding="utf-8")
        shared_gradle = (ROOT_DIR / "apps" / "kmp" / "shared" / "build.gradle.kts").read_text(encoding="utf-8")
        package_core = (ROOT_DIR / "scripts" / "package-core.sh").read_text(encoding="utf-8")
        makefile = (ROOT_DIR / "Makefile").read_text(encoding="utf-8")
        gradle = (ROOT_DIR / "apps" / "kmp" / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        web_release = (ROOT_DIR / "apps" / "web" / "src" / "data" / "release.ts").read_text(encoding="utf-8")
        mac_build = (ROOT_DIR / "apps" / "macos" / "Scripts" / "build.sh").read_text(encoding="utf-8")

        self.assertNotIn("echo 1.0.0", makefile)
        self.assertNotIn('echo "$ROOT_DIR/VERSION" 2>/dev/null || echo "1.0.0"', package_core)
        self.assertIn("VERSION file not found", package_core)
        self.assertNotIn('echo "$ROOT_DIR/VERSION" 2>/dev/null || echo "1.0.0"', fetch_core)
        self.assertIn("VERSION must match", fetch_core)
        self.assertNotIn('echo "$ROOT_DIR/VERSION" 2>/dev/null || echo "1.0.0"', sync_public)
        self.assertIn("VERSION must match", sync_public)
        self.assertNotIn('else "1.0.0"', shared_gradle)
        self.assertIn("VERSION file not found", shared_gradle)
        self.assertIn("VERSION must match", shared_gradle)
        self.assertNotIn('else "1.0.0"', gradle)
        self.assertNotIn("return '1.1.6'", web_release)
        self.assertIn("VERSION file not found", gradle)
        self.assertIn("VERSION must match", web_release)
        self.assertIn('versionName = appVersionName', gradle)
        self.assertIn('packageVersion = appVersionName', shared_gradle)
        self.assertIn('appVersion.set(appVersionName)', shared_gradle)
        self.assertIn('python3 - "$PKG_DIR/manifest.json" "$VERSION"', package_core)
        self.assertIn('"version": version', package_core)
        self.assertIn('<string>${VERSION}</string>', mac_build)
        self.assertIn("pkgName: `GlideDrop-v${APP_VERSION}.pkg`", web_release)


if __name__ == "__main__":
    unittest.main()
