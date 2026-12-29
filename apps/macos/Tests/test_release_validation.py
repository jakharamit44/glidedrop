import hashlib
import importlib.util
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT_DIR = Path(__file__).resolve().parents[3]
PUBLISHER_PATH = ROOT_DIR / "scripts" / "publish-release.py"


def load_publisher():
    spec = importlib.util.spec_from_file_location("glidedrop_release_publisher", PUBLISHER_PATH)
    if spec is None or spec.loader is None:
        return None, RuntimeError("could not load publisher module")
    module = importlib.util.module_from_spec(spec)
    try:
        with mock.patch("subprocess.run", side_effect=RuntimeError("blocked subprocess")), \
             mock.patch("subprocess.Popen", side_effect=RuntimeError("blocked credential lookup")), \
             mock.patch("subprocess.check_output", side_effect=RuntimeError("blocked git command")), \
             mock.patch("urllib.request.urlopen", side_effect=RuntimeError("blocked network")):
            spec.loader.exec_module(module)
    except BaseException as error:
        return None, error
    return module, None


class ReleasePublisherImportTests(unittest.TestCase):
    def test_import_does_not_validate_assets_or_start_a_release(self):
        module, error = load_publisher()
        self.assertIsNone(error, f"publisher import executed release work: {error}")
        self.assertIsNotNone(module)


class AndroidReleaseValidationTests(unittest.TestCase):
    certificate = "ab" * 32
    apk_name = "GlideDrop-v9.8.7.apk"

    def setUp(self):
        self.publisher, error = load_publisher()
        self.assertIsNone(error, f"publisher import executed release work: {error}")
        self.temp_dir = tempfile.TemporaryDirectory()
        self.release_dir = Path(self.temp_dir.name)
        self.publisher.RELEASE_DIR = self.release_dir
        self.publisher.VERSION = "9.8.7"
        asset_names = (
            self.apk_name,
            "GlideDrop-Setup-v9.8.7.exe",
            "GlideDrop-v9.8.7.exe",
            "GlideDrop-v9.8.7.dmg",
            "GlideDrop-v9.8.7.pkg",
        )
        checksum_lines = []
        self.assets = []
        for name in asset_names:
            path = self.release_dir / name
            content = name.encode("utf-8")
            path.write_bytes(content)
            checksum_lines.append(f"{hashlib.sha256(content).hexdigest()}  {name}")
            self.assets.append((path, "application/octet-stream"))
        sums_path = self.release_dir / "SHA256SUMS.txt"
        sums_path.write_text("\n".join(checksum_lines) + "\n", encoding="utf-8")
        self.assets.append((sums_path, "text/plain"))

    def tearDown(self):
        self.temp_dir.cleanup()

    def verify(self, fingerprint=certificate, signer_result=None, badging_result=None, missing_tool=None):
        signer_result = signer_result or subprocess.CompletedProcess(
            ["apksigner"], 0, f"Signer #1 certificate SHA-256 digest: {self.certificate}\n", ""
        )
        badging_result = badging_result or subprocess.CompletedProcess(
            ["aapt2"], 0, "package: name='io.github.glidedrop'\n", ""
        )
        tools = {
            "apksigner": "apksigner" if missing_tool != "apksigner" else "",
            "aapt2": "aapt2" if missing_tool != "aapt2" else "",
        }
        with mock.patch.dict(os.environ, {"GLIDEDROP_ANDROID_CERT_SHA256": fingerprint or ""}):
            if fingerprint is None:
                os.environ.pop("GLIDEDROP_ANDROID_CERT_SHA256", None)
            with mock.patch.object(self.publisher, "_find_android_tool", side_effect=lambda name: tools[name]), \
                 mock.patch.object(self.publisher, "verify_macos_release_assets"), \
                 mock.patch.object(
                     self.publisher.subprocess,
                     "run",
                     side_effect=[signer_result, badging_result],
                 ):
                self.publisher.verify_local_release_assets(self.assets)

    def test_missing_apksigner_or_aapt2_fails_closed(self):
        for tool in ("apksigner", "aapt2"):
            with self.subTest(tool=tool), self.assertRaises(SystemExit):
                self.verify(missing_tool=tool)

    def test_apksigner_failure_blocks_release(self):
        failed = subprocess.CompletedProcess(["apksigner"], 1, "", "invalid signature")
        with self.assertRaisesRegex(SystemExit, "signature verification failed"):
            self.verify(signer_result=failed)

    def test_debuggable_apk_blocks_release(self):
        debug_apk = subprocess.CompletedProcess(
            ["aapt2"], 0, "package: name='io.github.glidedrop'\napplication-debuggable\n", ""
        )
        with self.assertRaisesRegex(SystemExit, "debuggable APK"):
            self.verify(badging_result=debug_apk)

    def test_debug_signing_certificate_blocks_release_even_if_fingerprint_matches(self):
        debug_signer = subprocess.CompletedProcess(
            ["apksigner"],
            0,
            f"Signer #1 certificate DN: CN=Android Debug, O=Android, C=US\n"
            f"Signer #1 certificate SHA-256 digest: {self.certificate}\n",
            "",
        )
        with self.assertRaisesRegex(SystemExit, "debug signing certificate"):
            self.verify(signer_result=debug_signer)

    def test_missing_or_mismatched_certificate_fingerprint_blocks_release(self):
        for fingerprint in (None, "cd" * 32):
            with self.subTest(fingerprint=fingerprint), self.assertRaises(SystemExit):
                self.verify(fingerprint=fingerprint)

    def test_malformed_certificate_fingerprint_blocks_release(self):
        for fingerprint in ("not-a-digest", "ab" * 31, "ab:" * 32):
            with self.subTest(fingerprint=fingerprint), self.assertRaises(SystemExit):
                self.verify(fingerprint=fingerprint)

    def test_missing_signer_digest_blocks_release(self):
        missing_digest = subprocess.CompletedProcess(
            ["apksigner"], 0, "Verifies\nVerified using v1 scheme (JAR signing): true\n", ""
        )
        with self.assertRaisesRegex(SystemExit, "certificate SHA-256 digest"):
            self.verify(signer_result=missing_digest)

    def test_aapt2_failure_blocks_release(self):
        failed = subprocess.CompletedProcess(["aapt2"], 1, "", "badging failed")
        with self.assertRaisesRegex(SystemExit, "aapt2 verification failed"):
            self.verify(badging_result=failed)

    def test_matching_certificate_fingerprint_allows_release(self):
        self.verify(fingerprint=":".join(self.certificate[index:index + 2] for index in range(0, 64, 2)))

    def test_debug_bypass_is_not_supported_by_publisher_or_release_targets(self):
        with mock.patch.object(self.publisher.sys, "argv", [str(PUBLISHER_PATH), "--allow-debug"]), \
             mock.patch.object(self.publisher, "verify_local_release_assets") as verify_assets, \
             mock.patch.object(self.publisher.subprocess, "Popen", side_effect=RuntimeError("blocked credential lookup")), \
             mock.patch.object(self.publisher.urllib.request, "urlopen", side_effect=RuntimeError("blocked network")):
            with self.assertRaises(SystemExit) as result:
                self.publisher.main()
            self.assertEqual(result.exception.code, 2)
            verify_assets.assert_not_called()

        publisher_source = PUBLISHER_PATH.read_text(encoding="utf-8")
        build_source = (ROOT_DIR / "scripts" / "build-release.sh").read_text(encoding="utf-8")
        makefile = (ROOT_DIR / "Makefile").read_text(encoding="utf-8")
        gradle = (ROOT_DIR / "apps" / "kmp" / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertNotIn("--allow-debug", publisher_source)
        self.assertNotIn("--allow-debug", build_source)
        self.assertNotIn("release-debug", makefile)
        self.assertNotIn("glidedropDebugSignRelease", gradle)

    def verify_with_macos_tools(self, run, require_notarization=True):
        tools = {"codesign": "codesign", "pkgutil": "pkgutil", "xcrun": "xcrun"}
        env = {"GLIDEDROP_ANDROID_CERT_SHA256": self.certificate}
        if require_notarization:
            env["GLIDEDROP_REQUIRE_MACOS_NOTARIZATION"] = "1"
        else:
            env["GLIDEDROP_CODESIGN_IDENTITY"] = ""
            env["GLIDEDROP_INSTALLER_IDENTITY"] = ""
            env["GLIDEDROP_NOTARY_PROFILE"] = ""
        with mock.patch.dict(os.environ, env), \
             mock.patch.object(self.publisher, "_find_android_tool", side_effect=lambda name: name), \
             mock.patch.object(self.publisher, "_find_macos_tool", side_effect=lambda name: tools.get(name, ""), create=True), \
             mock.patch.object(self.publisher.subprocess, "run", side_effect=run):
            self.publisher.verify_local_release_assets(self.assets)

    def test_publisher_allows_adhoc_macos_when_signing_not_configured(self):
        def run(command, **kwargs):
            if command[0] == "apksigner":
                return subprocess.CompletedProcess(command, 0, f"Signer #1 certificate SHA-256 digest: {self.certificate}\n", "")
            if command[0] == "aapt2":
                return subprocess.CompletedProcess(command, 0, "package: name='io.github.glidedrop'\n", "")
            raise AssertionError(f"unexpected macOS signing check in ad-hoc mode: {command}")

        self.verify_with_macos_tools(run, require_notarization=False)

    def test_publisher_rejects_malformed_version_before_asset_or_network_work(self):
        with mock.patch.object(self.publisher, "VERSION", "1.100.0"), \
             mock.patch.object(self.publisher.sys, "argv", [str(PUBLISHER_PATH)]), \
             mock.patch.object(self.publisher, "verify_local_release_assets") as verify_assets, \
             mock.patch.object(self.publisher.subprocess, "Popen", side_effect=RuntimeError("blocked credential lookup")), \
             mock.patch.object(self.publisher.urllib.request, "urlopen", side_effect=RuntimeError("blocked network")) as urlopen:
            with self.assertRaisesRegex(SystemExit, "VERSION must match"):
                self.publisher.main()
        verify_assets.assert_not_called()
        urlopen.assert_not_called()

    def test_publisher_rejects_invalid_dmg_signature(self):
        def run(command, **kwargs):
            if command[0] == "apksigner":
                return subprocess.CompletedProcess(command, 0, f"Signer #1 certificate SHA-256 digest: {self.certificate}\n", "")
            if command[0] == "aapt2":
                return subprocess.CompletedProcess(command, 0, "package: name='io.github.glidedrop'\n", "")
            if command[0] == "codesign" and command[1] == "--verify":
                return subprocess.CompletedProcess(command, 1, "", "invalid signature")
            return subprocess.CompletedProcess(command, 0, "Authority=Developer ID Application: Test (TEAMID)\\n", "")

        with self.assertRaisesRegex(SystemExit, "DMG signature verification for GlideDrop"):
            self.verify_with_macos_tools(run)

    def test_publisher_rejects_missing_developer_id_and_invalid_notary_ticket(self):
        def run(command, **kwargs):
            if command[0] == "apksigner":
                return subprocess.CompletedProcess(command, 0, f"Signer #1 certificate SHA-256 digest: {self.certificate}\n", "")
            if command[0] == "aapt2":
                return subprocess.CompletedProcess(command, 0, "package: name='io.github.glidedrop'\n", "")
            if command[0] == "codesign" and command[1] == "--display":
                return subprocess.CompletedProcess(command, 0, "Authority=Ad Hoc Signature\\n", "")
            if command[0] == "pkgutil":
                return subprocess.CompletedProcess(command, 0, "Status: signed\\nDeveloper ID Installer: Test (TEAMID)\\n", "")
            return subprocess.CompletedProcess(command, 0, "", "")

        with self.assertRaisesRegex(SystemExit, "Developer ID Application"):
            self.verify_with_macos_tools(run)

        def invalid_notary_ticket(command, **kwargs):
            if command[0] == "apksigner":
                return subprocess.CompletedProcess(command, 0, f"Signer #1 certificate SHA-256 digest: {self.certificate}\n", "")
            if command[0] == "aapt2":
                return subprocess.CompletedProcess(command, 0, "package: name='io.github.glidedrop'\\n", "")
            if command[0] == "codesign" and command[1] == "--display":
                return subprocess.CompletedProcess(command, 0, "Authority=Developer ID Application: Test (TEAMID)\\n", "")
            if command[0] == "pkgutil":
                return subprocess.CompletedProcess(command, 0, "Status: signed\\nDeveloper ID Installer: Test (TEAMID)\\n", "")
            if command[0] == "xcrun":
                return subprocess.CompletedProcess(command, 1, "", "ticket not found")
            return subprocess.CompletedProcess(command, 0, "", "")

        with self.assertRaisesRegex(SystemExit, "macOS notarization validation for GlideDrop"):
            self.verify_with_macos_tools(invalid_notary_ticket)

    def test_publisher_rejects_pkg_without_developer_id_installer_signature(self):
        def run(command, **kwargs):
            if command[0] == "apksigner":
                return subprocess.CompletedProcess(command, 0, f"Signer #1 certificate SHA-256 digest: {self.certificate}\n", "")
            if command[0] == "aapt2":
                return subprocess.CompletedProcess(command, 0, "package: name='io.github.glidedrop'\n", "")
            if command[0] == "codesign" and command[1] == "--display":
                return subprocess.CompletedProcess(command, 0, "Authority=Developer ID Application: Test (TEAMID)\n", "")
            if command[0] == "pkgutil":
                return subprocess.CompletedProcess(command, 0, "Status: signed by a certificate trusted by Mac OS X\\nDeveloper ID Application: Test (TEAMID)", "")
            return subprocess.CompletedProcess(command, 0, "", "")

        with self.assertRaisesRegex(SystemExit, "Developer ID Installer"):
            self.verify_with_macos_tools(run)

    def test_release_builder_requires_fingerprint_and_signing_credentials_before_staging(self):
        for environment, expected_error in (
            ({}, "GLIDEDROP_ANDROID_CERT_SHA256"),
            ({"GLIDEDROP_ANDROID_CERT_SHA256": self.certificate}, "GLIDEDROP_KEYSTORE_PATH"),
        ):
            with self.subTest(expected_error=expected_error), tempfile.TemporaryDirectory() as tmp:
                isolated_root = Path(tmp)
                scripts_dir = isolated_root / "scripts"
                scripts_dir.mkdir()
                (scripts_dir / "build-release.sh").write_text(
                    (ROOT_DIR / "scripts" / "build-release.sh").read_text(encoding="utf-8"),
                    encoding="utf-8",
                )
                (isolated_root / "VERSION").write_text("9.8.7\n", encoding="utf-8")
                (isolated_root / "apps" / "kmp").mkdir(parents=True)
                result = subprocess.run(
                    ["bash", str(scripts_dir / "build-release.sh")],
                    env={
                        "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
                        "HOME": str(isolated_root / "home"),
                        **environment,
                    },
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected_error, result.stderr)
                self.assertFalse((isolated_root / "release").exists())

    def test_release_builder_rejects_debug_bypass_argument(self):
        with tempfile.TemporaryDirectory() as tmp:
            isolated_root = Path(tmp)
            scripts_dir = isolated_root / "scripts"
            scripts_dir.mkdir()
            builder = scripts_dir / "build-release.sh"
            builder.write_text((ROOT_DIR / "scripts" / "build-release.sh").read_text(encoding="utf-8"), encoding="utf-8")
            (isolated_root / "VERSION").write_text("9.8.7\n", encoding="utf-8")
            result = subprocess.run(
                ["bash", str(builder), "--allow-debug"],
                env={"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(isolated_root / "home")},
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("Unknown argument", result.stderr)


class MacOSReleaseValidationTests(unittest.TestCase):
    def run_release_builder(self, overrides):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scripts_dir = root / "scripts"
            scripts_dir.mkdir()
            (scripts_dir / "build-release.sh").write_text(
                (ROOT_DIR / "scripts" / "build-release.sh").read_text(encoding="utf-8"),
                encoding="utf-8",
            )
            (root / "VERSION").write_text("9.8.7\n", encoding="utf-8")
            (root / "apps" / "kmp").mkdir(parents=True)
            keystore = root / "test.keystore"
            keystore.write_bytes(b"not a real keystore; builder must stop before use")
            environment = {
                "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
                "HOME": str(root / "home"),
                "GLIDEDROP_ANDROID_CERT_SHA256": "ab" * 32,
                "GLIDEDROP_KEYSTORE_PATH": str(keystore),
                "GLIDEDROP_KEYSTORE_PASSWORD": "test-only",
                "GLIDEDROP_KEY_ALIAS": "test-only",
                "GLIDEDROP_CODESIGN_IDENTITY": "Developer ID Application: Test (TEAMID)",
                "GLIDEDROP_INSTALLER_IDENTITY": "Developer ID Installer: Test (TEAMID)",
                "GLIDEDROP_NOTARY_PROFILE": "test-notary-profile",
                **overrides,
            }
            result = subprocess.run(
                ["bash", str(scripts_dir / "build-release.sh")],
                env=environment,
                capture_output=True,
                text=True,
                check=False,
            )
            release_staged = (root / "release").exists()
        return result, release_staged

    def test_missing_application_identity_fails_before_release_staging(self):
        result, release_staged = self.run_release_builder({"GLIDEDROP_CODESIGN_IDENTITY": ""})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("GLIDEDROP_CODESIGN_IDENTITY", result.stderr)
        self.assertFalse(release_staged)

    def test_missing_installer_identity_fails_before_release_staging(self):
        result, release_staged = self.run_release_builder({"GLIDEDROP_INSTALLER_IDENTITY": ""})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("GLIDEDROP_INSTALLER_IDENTITY", result.stderr)
        self.assertFalse(release_staged)

    def test_missing_notary_profile_fails_before_release_staging(self):
        result, release_staged = self.run_release_builder({"GLIDEDROP_NOTARY_PROFILE": ""})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("GLIDEDROP_NOTARY_PROFILE", result.stderr)
        self.assertFalse(release_staged)

    def test_release_scripts_do_not_clear_quarantine_or_package_a_bypass_launcher(self):
        release_script = (ROOT_DIR / "scripts" / "build-release.sh").read_text(encoding="utf-8")
        mac_build_script = (ROOT_DIR / "apps" / "macos" / "Scripts" / "build.sh").read_text(encoding="utf-8")
        launcher = ROOT_DIR / "apps" / "macos" / "Scripts" / "open-app.command"
        self.assertNotIn("xattr -cr", release_script)
        self.assertNotIn("xattr -crs", release_script)
        self.assertNotRegex(mac_build_script, r"\bxattr\s+-cr")
        self.assertNotIn("Bypass Gatekeeper", release_script)
        self.assertFalse(launcher.exists())

    def test_installed_app_is_staged_signed_and_verified_before_replacing_old_bundle(self):
        build_script = (ROOT_DIR / "apps" / "macos" / "Scripts" / "build.sh").read_text(encoding="utf-8")
        stage = build_script.index('cp -R "$APP_DIR" "$STAGE_APP"')
        signed = build_script.index('sign_app "$STAGE_APP"', stage)
        verified = build_script.index('codesign --verify --deep --strict "$STAGE_APP"', signed)
        backup = build_script.index('mv "/Applications/GlideDrop.app" "$BACKUP_APP"', verified)
        install = build_script.index('mv "$STAGE_APP" "/Applications/GlideDrop.app"', backup)
        self.assertLess(stage, signed)
        self.assertLess(signed, verified)
        self.assertLess(verified, backup)
        self.assertLess(backup, install)

    def test_build_sh_fails_closed_on_missing_manifest_or_mismatched_core_and_ffi_sha(self):
        build_src = (ROOT_DIR / "apps" / "macos" / "Scripts" / "build.sh").read_text(encoding="utf-8")
        self.assertIn("Prebuilt GlideDrop Core manifest missing", build_src)
        self.assertIn("macos-universal.sha256", build_src)
        self.assertIn("Prebuilt FFI manifest missing", build_src)
        self.assertIn("jni-darwin.sha256", build_src)

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "VERSION").write_text("9.8.7\n", encoding="utf-8")
            scripts_dir = root / "apps" / "macos" / "Scripts"
            scripts_dir.mkdir(parents=True)
            build_sh = scripts_dir / "build.sh"
            build_sh.write_text(build_src, encoding="utf-8")
            bin_path = root / "packages" / "glidedrop-core" / "bin" / "macos-universal" / "glidedrop-transport"
            bin_path.parent.mkdir(parents=True)
            bin_path.write_text("#!/bin/sh\nexit 0\n", encoding="utf-8")
            bin_path.chmod(0o755)
            # 1. Missing manifest.json must fail closed
            r_missing = subprocess.run(
                ["bash", str(build_sh)],
                env={"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(root / "home"), "GLIDEDROP_USE_PREBUILT_CORE": "1"},
                capture_output=True, text=True, check=False,
            )
            self.assertNotEqual(r_missing.returncode, 0)
            self.assertIn("manifest missing", r_missing.stderr)
            # 2. Manifest lacking macos-universal.sha256 must fail closed
            manifest = root / "packages" / "glidedrop-core" / "manifest.json"
            manifest.write_text('{"artifacts": {}}', encoding="utf-8")
            r_empty = subprocess.run(
                ["bash", str(build_sh)],
                env={"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(root / "home"), "GLIDEDROP_USE_PREBUILT_CORE": "1"},
                capture_output=True, text=True, check=False,
            )
            self.assertNotEqual(r_empty.returncode, 0)
            self.assertIn("macos-universal.sha256", r_empty.stderr)

    def test_build_release_refuses_unsafe_release_signing_env(self):
        build_release_src = (ROOT_DIR / "scripts" / "build-release.sh").read_text(encoding="utf-8")
        self.assertNotIn('. "$ENV_FILE"', build_release_src)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            home = root / "home"
            gd = home / ".glidedrop"
            gd.mkdir(parents=True)
            scripts_dir = root / "scripts"
            scripts_dir.mkdir()
            builder = scripts_dir / "build-release.sh"
            builder.write_text(build_release_src, encoding="utf-8")
            (root / "VERSION").write_text("9.8.7\n", encoding="utf-8")

            env_file = gd / "release-signing.env"
            env_file.write_text('GLIDEDROP_ANDROID_CERT_SHA256="' + ("ab" * 32) + '"\n', encoding="utf-8")
            env_file.chmod(0o644)
            r_perm = subprocess.run(
                ["bash", str(builder)],
                env={"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(home)},
                capture_output=True, text=True, check=False,
            )
            self.assertNotEqual(r_perm.returncode, 0)
            self.assertIn("unsafe permissions", r_perm.stderr)

            # Symlink must be refused even when target is 0600
            target = root / "real.env"
            target.write_text('GLIDEDROP_ANDROID_CERT_SHA256="' + ("ab" * 32) + '"\n', encoding="utf-8")
            target.chmod(0o600)
            env_file.unlink()
            env_file.symlink_to(target)
            r_sym = subprocess.run(
                ["bash", str(builder)],
                env={"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(home)},
                capture_output=True, text=True, check=False,
            )
            self.assertNotEqual(r_sym.returncode, 0)
            self.assertIn("non-symlink", r_sym.stderr)

            # Arbitrary shell key must be refused
            env_file.unlink()
            env_file.write_text("PATH=/evil\n", encoding="utf-8")
            env_file.chmod(0o600)
            r_bad_key = subprocess.run(
                ["bash", str(builder)],
                env={"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(home)},
                capture_output=True, text=True, check=False,
            )
            self.assertNotEqual(r_bad_key.returncode, 0)
            self.assertIn("Disallowed key", r_bad_key.stderr)

    def test_package_core_requires_allow_stale_jni_flag(self):
        pkg_src = (ROOT_DIR / "scripts" / "package-core.sh").read_text(encoding="utf-8")
        self.assertIn("--allow-stale-jni", pkg_src)
        self.assertIn("refusing to reuse pre-existing $OUT_WIN_DLL without --allow-stale-jni", pkg_src)
        self.assertIn("refusing to reuse pre-existing $OUT_LINUX_SO without --allow-stale-jni", pkg_src)

    def test_publisher_no_redirect_handler_blocks_302(self):
        publisher, err = load_publisher()
        self.assertIsNone(err)
        handler = publisher.NoRedirectHandler()
        import urllib.request
        import urllib.error
        req = urllib.request.Request("https://api.github.com/repos/jakharamit44/glidedrop/releases/latest")
        with self.assertRaises(urllib.error.HTTPError) as cm:
            handler.redirect_request(req, None, 302, "Found", {}, "https://evil.example.com/steal")
        self.assertEqual(cm.exception.code, 302)


if __name__ == "__main__":
    unittest.main()
