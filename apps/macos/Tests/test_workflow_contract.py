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
        private_main_guard = "github.event.repository.private == true && github.ref == 'refs/heads/main'"
        self.assertIn("workflow_dispatch:", pages, "Pages must allow manual workflow_dispatch")
        self.assertNotIn("push:", pages, "Pages must not push-deploy automatically")
        self.assertGreaterEqual(
            pages.count(private_main_guard),
            2,
            "both build and deploy must be private-only and reject non-main dispatch",
        )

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

    def test_codeql_is_manual_dispatch_with_concurrency_and_no_setup_android(self):
        codeql = (WORKFLOWS_DIR / "codeql.yml").read_text(encoding="utf-8")
        self.assertIn("workflow_dispatch:", codeql)
        self.assertNotIn("push:", codeql, "CodeQL must not auto-run on push")
        self.assertNotIn("pull_request:", codeql, "CodeQL must not auto-run on pull_request")
        self.assertNotIn("schedule:", codeql, "CodeQL must not auto-run on schedule")
        self.assertIn("cancel-in-progress: true", codeql)
        self.assertNotIn("android-actions/setup-android", codeql)

    def test_quality_workflow_is_manual_dispatch_and_covers_supported_projects(self):
        quality_path = WORKFLOWS_DIR / "quality.yml"
        quality = quality_path.read_text(encoding="utf-8") if quality_path.is_file() else ""
        self.assertIn("workflow_dispatch:", quality)
        self.assertNotIn("push:", quality, "quality workflow must not auto-run on push")
        self.assertNotIn("pull_request:", quality, "quality workflow must not auto-run on pull_request")
        self.assertIn("cancel-in-progress: true", quality)
        self.assertNotIn("android-actions/setup-android", quality)
        self.assertIn("runs-on: macos-15", quality)
        self.assertNotIn("runs-on: macos-14", quality)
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
            "new URLSearchParams(window.location.search)",
            "if (theme === 'light' || theme === 'dark') outParams.set('theme', theme)",
            "if (glass === 'frosted' || glass === 'crystal') outParams.set('glass', glass)",
            "+ window.location.hash",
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
        self.assertGreaterEqual(sync.count(".github/workflows"), 2, "sync-public.sh must remove and fail-closed check .github/workflows")

    def test_all_workflow_jobs_are_private_only(self):
        guard = "github.event.repository.private == true"
        for wf in sorted(WORKFLOWS_DIR.glob("*.yml")):
            text = wf.read_text(encoding="utf-8")
            jobs_match = re.search(r"(?ms)^jobs:\n(.*)\Z", text)
            self.assertIsNotNone(jobs_match, f"{wf.name} is missing jobs block")
            job_blocks = re.split(r"(?m)^  (?=[A-Za-z0-9_-]+:\n)", jobs_match.group(1))
            found_jobs = 0
            for block in job_blocks:
                header = re.match(r"^([A-Za-z0-9_-]+):\n", block)
                if not header:
                    continue
                found_jobs += 1
                self.assertIn(guard, block, f"{wf.name} job '{header.group(1)}' must guard on {guard}")
            self.assertGreater(found_jobs, 0, f"{wf.name} must define at least one job")

    def test_security_docs_distinguish_pages_redirect_from_vercel_headers(self):
        security = (ROOT_DIR / "SECURITY.md").read_text(encoding="utf-8")
        for claim in (
            "GitHub Pages only redirects",
            "Vercel-hosted `/receive`",
            "does not apply these response headers",
            "exclusively in the private monorepo (`jakharamit44/glidedrop-core`)",
            "not in the public Open-Core repository",
        ):
            self.assertIn(claim, security, f"SECURITY.md is missing host-specific claim: {claim}")

    def test_all_workflow_actions_are_pinned_to_full_commit_sha(self):
        sha_re = re.compile(r"^[A-Za-z0-9_.\-]+/[A-Za-z0-9_.\-/]+@[0-9a-f]{40}$")
        found = 0
        for wf in sorted(WORKFLOWS_DIR.glob("*.yml")):
            text = wf.read_text(encoding="utf-8")
            for lineno, line in enumerate(text.splitlines(), 1):
                m = re.match(r"^\s*(?:-\s*)?uses:\s*([^\s#]+)", line)
                if not m:
                    continue
                found += 1
                ref = m.group(1).strip("'\"")
                self.assertRegex(ref, sha_re, f"{wf.name}:{lineno} action not pinned to 40-char SHA: {ref}")
        self.assertGreaterEqual(found, 34)

    def test_quality_audits_npm_and_codeql_covers_actions_and_desktop(self):
        quality = (WORKFLOWS_DIR / "quality.yml").read_text(encoding="utf-8")
        self.assertGreaterEqual(quality.count("npm audit --omit=dev --audit-level=high"), 2)
        codeql = (WORKFLOWS_DIR / "codeql.yml").read_text(encoding="utf-8")
        self.assertIn("language: actions", codeql)
        self.assertIn(":shared:compileKotlinDesktop", codeql)


if __name__ == "__main__":
    unittest.main()
