package io.github.jakharamit44.glidedrop

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdateManagerTest {

    @Test
    fun compareSemverHandlesCorePreReleaseAndVPrefix() {
        assertEquals(0, AppUpdateManager.compareSemver("1.1.4", "v1.1.4"))
        assertTrue(AppUpdateManager.compareSemver("1.1.4", "1.1.5") < 0)
        assertTrue(AppUpdateManager.compareSemver("1.1.4", "1.1.10") < 0)
        assertTrue(AppUpdateManager.compareSemver("1.1.4", "1.2.0") < 0)
        assertTrue(AppUpdateManager.compareSemver("2.0.0", "1.9.9") > 0)
        assertTrue(AppUpdateManager.compareSemver("1.2.0-beta.1", "1.2.0-beta.2") < 0)
        assertTrue(AppUpdateManager.compareSemver("1.2.0-beta.2", "1.2.0") < 0)
        assertTrue(AppUpdateManager.compareSemver("1.2.0", "1.2.0-rc.1") > 0)
        assertEquals(0, AppUpdateManager.compareSemver("v1.1.4+build.9", "1.1.4"))
    }

    @Test
    fun parseSha256SumsHandlesStandardFormatsAndIgnoresComments() {
        val digestA = "a".repeat(64)
        val digestB = "B".repeat(64)
        val raw = """
            # Release checksums
            
            $digestA  GlideDrop-v1.1.5.apk
            $digestB *dist/GlideDrop-Setup-v1.1.5.exe
            not-a-valid-line
            ${"c".repeat(63)}  short-hash.pkg
        """.trimIndent()

        val parsed = AppUpdateManager.parseSha256Sums(raw)
        assertEquals(2, parsed.size)
        assertEquals(digestA, parsed["GlideDrop-v1.1.5.apk"])
        assertEquals(digestB.lowercase(), parsed["GlideDrop-Setup-v1.1.5.exe"])
        assertNull(parsed["short-hash.pkg"])
    }

    @Test
    fun isTrustedGithubAssetUrlEnforcesAllowlistAndHttps() {
        assertTrue(AppUpdateManager.isTrustedGithubAssetUrl("https://github.com/jakharamit44/glidedrop/releases/download/v1.1.5/GlideDrop.apk"))
        assertTrue(AppUpdateManager.isTrustedGithubAssetUrl("https://api.github.com/repos/jakharamit44/glidedrop/releases/latest"))
        assertTrue(AppUpdateManager.isTrustedGithubAssetUrl("https://objects.githubusercontent.com/github-production-release-asset/123"))
        assertTrue(AppUpdateManager.isTrustedGithubAssetUrl("https://release-assets.githubusercontent.com/file.exe"))

        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("http://github.com/jakharamit44/glidedrop/releases/latest"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://github.com:8443/jakharamit44/glidedrop/releases/latest"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://user:pass@github.com/jakharamit44/glidedrop/releases/latest"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://github.com.evil.com/GlideDrop.apk"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://127.0.0.1/GlideDrop.apk"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://github.com/bad url"))
        // Strict repo/path & subdomain checks
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://raw.githubusercontent.com/jakharamit44/glidedrop/main/GlideDrop.apk"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://gist.githubusercontent.com/user/id/raw/GlideDrop.apk"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://github.com/other/repo/releases/download/v1.0/app.apk"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://github.com/jakharamit44/glidedrop/raw/main/app.apk"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://github.com/jakharamit44/glidedrop/releases/../../other/repo/releases/download/v1/a.apk"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://api.github.com/repos/other/repo/releases/latest"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://githubusercontent.com/file.exe"))
        assertFalse(AppUpdateManager.isTrustedGithubAssetUrl("https://evil.githubusercontent.com/file.exe"))
    }

    @Test
    fun verifyCachedInstallerRejectsTamperedSymlinkAndEscapedFiles() {
        val root = Files.createTempDirectory("gd-verify-cache").toFile()
        val updatesDir = File(root, "updates").apply { mkdirs() }
        val outsideDir = File(root, "outside").apply { mkdirs() }
        try {
            val payload = "genuine-installer-bytes".toByteArray(StandardCharsets.UTF_8)
            val installer = File(updatesDir, "GlideDrop-v1.2.0.apk").apply { writeBytes(payload) }
            val expectedSha = AppUpdateManager.computeSha256Hex(installer)

            assertTrue(AppUpdateManager.verifyCachedInstaller(installer, updatesDir, expectedSha))
            assertFalse(AppUpdateManager.verifyCachedInstaller(installer, updatesDir, null))
            assertFalse(AppUpdateManager.verifyCachedInstaller(installer, updatesDir, "0".repeat(64)))

            // Outside file must be rejected even with matching SHA-256
            val outsideFile = File(outsideDir, "GlideDrop-v1.2.0.apk").apply { writeBytes(payload) }
            assertFalse(AppUpdateManager.verifyCachedInstaller(outsideFile, updatesDir, expectedSha))

            // Symlink inside updatesDir pointing to valid file must be rejected
            val linkFile = File(updatesDir, "linked.apk")
            runCatching { Files.createSymbolicLink(linkFile.toPath(), outsideFile.toPath()) }
            if (Files.isSymbolicLink(linkFile.toPath())) {
                assertFalse(AppUpdateManager.verifyCachedInstaller(linkFile, updatesDir, expectedSha))
            }

            // Tampered file fails re-hash
            installer.writeBytes("tampered-bytes".toByteArray(StandardCharsets.UTF_8))
            assertFalse(AppUpdateManager.verifyCachedInstaller(installer, updatesDir, expectedSha))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun checkLatestReleaseParsesLocalHttpReleaseAndDownloadFailsClosedOnUntrustedOrMissingSums() {
        val server = ServerSocket(0, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val port = server.localPort
        val jsonPayload = """
            {
              "tag_name": "v1.2.0",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/jakharamit44/glidedrop/releases/tag/v1.2.0",
              "body": "Release 1.2.0 notes",
              "assets": [
                {
                  "name": "GlideDrop-v1.2.0.apk",
                  "browser_download_url": "https://github.com/jakharamit44/glidedrop/releases/download/v1.2.0/GlideDrop-v1.2.0.apk",
                  "size": 3145728
                },
                {
                  "name": "GlideDrop-Setup-v1.2.0.exe",
                  "browser_download_url": "https://evil.example.com/GlideDrop-Setup-v1.2.0.exe",
                  "size": 1000
                },
                {
                  "name": "SHA256SUMS.txt",
                  "browser_download_url": "https://objects.githubusercontent.com/sha256sums.txt",
                  "size": 128
                }
              ]
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val serverThread = thread(isDaemon = true) {
            server.use { srv ->
                val sock = srv.accept()
                sock.use { s ->
                    s.soTimeout = 3000
                    val inp = BufferedInputStream(s.inputStream)
                    val buf = ByteArrayOutputStream()
                    while (true) {
                        val b = inp.read()
                        if (b < 0) break
                        buf.write(b)
                        val str = buf.toString("ISO-8859-1")
                        if (str.endsWith("\r\n\r\n")) break
                    }
                    val respHeaders = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${jsonPayload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    s.outputStream.write(respHeaders.toByteArray(StandardCharsets.US_ASCII))
                    s.outputStream.write(jsonPayload)
                    s.outputStream.flush()
                }
            }
        }

        val tmpDir = Files.createTempDirectory("gd-update-test").toFile()
        try {
            assertFailsWith<SecurityException> {
                AppUpdateManager.checkLatestRelease(
                    currentVersion = "1.1.4",
                    target = UpdatePlatformTarget.ANDROID_APK,
                    apiUrl = "http://127.0.0.1:$port/releases/latest"
                )
            }
            val res = AppUpdateManager.checkLatestRelease(
                currentVersion = "1.1.4",
                target = UpdatePlatformTarget.ANDROID_APK,
                apiUrl = "http://127.0.0.1:$port/releases/latest",
                allowLoopbackApi = true
            )
            assertFalse(res.upToDate)
            assertEquals("1.2.0", res.latestVersion)
            assertEquals("Release 1.2.0 notes", res.releaseNotes)
            assertNotNull(res.installerAsset)
            assertEquals("GlideDrop-v1.2.0.apk", res.installerAsset?.name)
            assertNotNull(res.checksumsAsset)

            // Untrusted installer asset (evil.example.com) must be filtered out during checkLatestRelease
            // and downloadVerifiedInstaller must fail closed on missing SHA256SUMS.txt or untrusted URLs.
            assertFailsWith<SecurityException> {
                AppUpdateManager.downloadVerifiedInstaller(
                    installer = res.installerAsset!!,
                    checksums = null,
                    destDir = tmpDir
                )
            }
            assertFailsWith<SecurityException> {
                AppUpdateManager.downloadVerifiedInstaller(
                    installer = ReleaseAssetInfo(
                        name = "GlideDrop-v1.2.0.apk",
                        downloadUrl = "http://127.0.0.1:$port/GlideDrop-v1.2.0.apk",
                        sizeBytes = 100L
                    ),
                    checksums = res.checksumsAsset,
                    destDir = tmpDir
                )
            }
            assertFailsWith<SecurityException> {
                AppUpdateManager.downloadVerifiedInstaller(
                    installer = res.installerAsset!!,
                    checksums = ReleaseAssetInfo(
                        name = "SHA256SUMS.txt",
                        downloadUrl = "https://evil.example.com/SHA256SUMS.txt",
                        sizeBytes = 64L
                    ),
                    destDir = tmpDir
                )
            }
            assertEquals(0, tmpDir.listFiles()?.size ?: 0)
        } finally {
            runCatching { server.close() }
            serverThread.join(2000)
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun clearDirectoryContentsPreservesNamedFilesAndSkipsSymlinks() {
        val root = Files.createTempDirectory("gd-cache-test").toFile()
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val outsideDir = File(root, "outside").apply { mkdirs() }
        try {
            val tempA = File(cacheDir, "temp.bin").apply { writeBytes(ByteArray(100)) }
            val subDir = File(cacheDir, "sub").apply { mkdirs() }
            val tempB = File(subDir, "nested.part").apply { writeBytes(ByteArray(250)) }
            val keepFile = File(cacheDir, "keep.lock").apply { writeBytes(ByteArray(64)) }
            val outsideSecret = File(outsideDir, "important.txt").apply { writeBytes(ByteArray(500)) }
            val symLink = File(cacheDir, "link_to_outside").toPath()
            runCatching { Files.createSymbolicLink(symLink, outsideDir.toPath()) }

            assertEquals(350L + 64L, AppUpdateManager.computeDirectoryBytes(listOf(cacheDir)))
            val freed = AppUpdateManager.clearDirectoryContents(listOf(cacheDir), preserveNames = setOf("keep.lock"))
            assertEquals(350L, freed)
            assertFalse(tempA.exists())
            assertFalse(tempB.exists())
            assertFalse(subDir.exists())
            assertTrue(keepFile.exists())
            assertTrue(outsideSecret.exists())
            assertEquals(64L, AppUpdateManager.computeDirectoryBytes(listOf(cacheDir)))
        } finally {
            root.deleteRecursively()
        }
    }
}
