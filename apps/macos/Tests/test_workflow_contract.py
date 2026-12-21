import json
import re
import unittest
from pathlib import Path

ROOT_DIR = Path(__file__).resolve().parents[3]
WORKFLOWS_DIR = ROOT_DIR / ".github" / "workflows"
WEB_DIR = ROOT_DIR / "apps" / "web"


class WorkflowContractTests(unittest.TestCase):
    def test_pages_dispatch_and_write_permissions_are_main_only(self):
        pages = (WORKFLOWS_DIR / "pages.yml").read_text(encoding="utf-8")
        main_ref_guard = "github.ref == 'refs/heads/main'"
        self.assertIn('branches: ["main"]', pages, "Pages must push-deploy from main")
        self.assertGreaterEqual(pages.count(main_ref_guard), 2, "both build and deploy must reject non-main dispatch")

        global_permissions = re.search(
            r"(?ms)^permissions:\n(.*?)(?=^concurrency:)", pages
        )
        self.assertIsNotNone(global_permissions)
        self.assertIn("contents: read", global_permissions.group(1))
        self.assertNotIn("pages:", global_permissions.group(1))
        self.assertNotIn("id-token:", global_permissions.group(1))

        build_job = re.search(r"(?ms)^  build:\n(.*?)(?=^  deploy:\n)", pages)
        deploy_job = re.search(r"(?ms)^  deploy:\n(.*)\Z", pages)
        self.assertIsNotNone(build_job)
        self.assertIsNotNone(deploy_job)
        self.assertIn("contents: read", build_job.group(1))
        self.assertNotIn("pages: write", build_job.group(1))
        self.assertIn("pages: write", deploy_job.group(1))
        self.assertIn("id-token: write", deploy_job.group(1))

    def test_codeql_runs_for_main_changes_pull_requests_and_schedule(self):
        codeql = (WORKFLOWS_DIR / "codeql.yml").read_text(encoding="utf-8")
        self.assertTrue(re.search(r"(?m)^  push:\n    branches: \[main\]", codeql), "CodeQL must scan pushes to main")
        self.assertTrue(re.search(r"(?m)^  pull_request:\n    branches: \[main\]", codeql), "CodeQL must scan pull requests")
        self.assertTrue(re.search(r"(?m)^  schedule:\n    - cron:", codeql), "CodeQL must run on a schedule")

    def test_pull_request_quality_workflow_covers_supported_projects(self):
        quality_path = WORKFLOWS_DIR / "quality.yml"
        quality = quality_path.read_text(encoding="utf-8") if quality_path.is_file() else ""
        self.assertTrue(re.search(r"(?m)^  pull_request:", quality), "quality workflow must run on pull requests")
        self.assertTrue(re.search(r"(?m)^permissions:\n  contents: read$", quality), "quality workflow must be read-only")
        for job in ("web", "relay", "rust", "windows-jni", "kmp", "macos"):
            self.assertTrue(re.search(rf"(?m)^  {job}:\n", quality), f"missing {job} quality job")

        for command in (
            "npm test",
            "npm run check",
            "npm run typecheck",
            "cargo test --locked --workspace",
            ":app:testDebugUnitTest",
            ":core-jvm:jvmTest",
            ":shared:desktopTest",
            "cargo build --release --locked -p glidedrop-jni",
            "GLIDEDROP_JNI_LIB",
            "libglidedrop_jni.so",
            "glidedrop_jni.dll",
            "make test-macos",
        ):
            self.assertIn(command, quality, f"quality workflow must run {command}")
        self.assertIn("needs: detect", quality, "core-dependent jobs must be gated when core is stripped")
        self.assertIn("needs.detect.outputs.has_core == 'true'", quality)

    def test_pages_receive_redirect_preserves_share_parameters(self):
        receive = (WEB_DIR / "src" / "pages" / "receive.astro").read_text(encoding="utf-8")
        for contract in (
            "process.env.GITHUB_PAGES === 'true'",
            "https://glidedrop.vercel.app/receive",
            "window.location.search + window.location.hash",
            "window.location.replace",
        ):
            self.assertIn(contract, receive, f"receive page is missing redirect behavior: {contract}")

    def test_vercel_receive_headers_cover_private_share_responses(self):
        for cfg_path in (WEB_DIR / "vercel.json", ROOT_DIR / "vercel.json"):
            config = json.loads(cfg_path.read_text(encoding="utf-8"))
            receive_rule = next(rule for rule in config["headers"] if rule["source"] == "/receive(.*)")
            receive_headers = {item["key"].lower(): item["value"] for item in receive_rule["headers"]}
            self.assertEqual(receive_headers["referrer-policy"], "no-referrer", str(cfg_path))
            self.assertEqual(receive_headers["x-robots-tag"], "noindex, nofollow", str(cfg_path))
            self.assertEqual(receive_headers["cache-control"], "no-store", str(cfg_path))
            root_rule = next(rule for rule in config["headers"] if rule["source"] == "/(.*)")
            root_headers = {item["key"].lower(): item["value"] for item in root_rule["headers"]}
            self.assertEqual(root_headers["x-content-type-options"], "nosniff", str(cfg_path))
            self.assertEqual(root_headers["x-frame-options"], "DENY", str(cfg_path))
            self.assertEqual(root_headers["cross-origin-opener-policy"], "same-origin", str(cfg_path))

    def test_sync_public_excludes_superpowers_docs(self):
        sync = (ROOT_DIR / "scripts" / "sync-public.sh").read_text(encoding="utf-8")
        self.assertGreaterEqual(sync.count("docs/superpowers"), 2, "sync-public.sh must remove and fail-closed check docs/superpowers")

    def test_security_docs_distinguish_pages_redirect_from_vercel_headers(self):
        security = (ROOT_DIR / "SECURITY.md").read_text(encoding="utf-8")
        for claim in (
            "GitHub Pages only redirects",
            "Vercel-hosted `/receive`",
            "does not apply these response headers",
        ):
            self.assertIn(claim, security, f"SECURITY.md is missing host-specific claim: {claim}")


if __name__ == "__main__":
    unittest.main()
