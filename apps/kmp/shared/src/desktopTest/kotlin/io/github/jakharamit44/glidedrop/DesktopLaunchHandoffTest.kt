package io.github.jakharamit44.glidedrop

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopLaunchHandoffTest {
    @Test
    fun resolveLaunchStageFilesFiltersFlagsSymlinksAndDedupes() {
        val tmpDir = Files.createTempDirectory("gd-handoff-args").toFile()
        try {
            val fileA = File(tmpDir, "report.pdf").apply { writeText("pdf") }
            val subDir = File(tmpDir, "Folder").apply { mkdirs() }
            val linkFile = File(tmpDir, "link.pdf")
            Files.createSymbolicLink(linkFile.toPath(), fileA.toPath())
            val brokenLink = File(tmpDir, "broken.pdf")
            Files.createSymbolicLink(brokenLink.toPath(), File(tmpDir, "nonexistent.pdf").toPath())
            val dirLink = File(tmpDir, "dir-link")
            Files.createSymbolicLink(dirLink.toPath(), subDir.toPath())

            val resolved = DesktopLaunchHandoff.resolveLaunchStageFiles(
                arrayOf(
                    "--launch",
                    "/silent",
                    "\"${fileA.absolutePath}\"",
                    fileA.absolutePath,
                    subDir.absolutePath,
                    linkFile.absolutePath,
                    brokenLink.absolutePath,
                    dirLink.absolutePath,
                    File(tmpDir, "missing.txt").absolutePath
                )
            )
            assertEquals(listOf(fileA.canonicalFile, subDir.canonicalFile), resolved)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun ipcHandoffForwardsUnicodePathsAndRejectsWrongToken() {
        val tmpDir = Files.createTempDirectory("gd-handoff-ipc").toFile()
        val ipcDir = File(tmpDir, "ipc").apply { mkdirs() }
        val sampleFile = File(tmpDir, "日本語 file & space.txt").apply { writeText("hi") }
        val received = ArrayList<List<File>>()
        val latch = CountDownLatch(1)

        val server = DesktopLaunchHandoff.startServer(ipcDir) { files ->
            received.add(files)
            latch.countDown()
        }
        try {
            assertTrue(DesktopLaunchHandoff.tryForwardToRunningInstance(listOf(sampleFile), ipcDir))
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            assertEquals(1, received.size)
            assertEquals(listOf(sampleFile.canonicalFile), received[0])

            val wrongIpcDir = File(tmpDir, "wrong-ipc").apply { mkdirs() }
            File(wrongIpcDir, "desktop_ipc_port").writeText(File(ipcDir, "desktop_ipc_port").readText())
            File(wrongIpcDir, "desktop_ipc_token").writeText("00000000000000000000000000000000")
            assertFalse(DesktopLaunchHandoff.tryForwardToRunningInstance(listOf(sampleFile), wrongIpcDir))
        } finally {
            server?.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun isSupportedLaunchUrlAllowlistsGlidedropActions() {
        assertTrue(DesktopLaunchHandoff.isSupportedLaunchUrl("glidedrop://send/token-123"))
        assertTrue(DesktopLaunchHandoff.isSupportedLaunchUrl("glidedrop://receive?room=abc"))
        assertTrue(DesktopLaunchHandoff.isSupportedLaunchUrl("glidedrop://open/item"))
        assertTrue(DesktopLaunchHandoff.isSupportedLaunchUrl("https://example.com/file"))
        assertFalse(DesktopLaunchHandoff.isSupportedLaunchUrl("glidedrop://exec/cmd"))
        assertFalse(DesktopLaunchHandoff.isSupportedLaunchUrl("glidedrop://evil-action/payload"))
        assertFalse(DesktopLaunchHandoff.isSupportedLaunchUrl("glidedrop://"))
        assertFalse(DesktopLaunchHandoff.isSupportedLaunchUrl("javascript:alert(1)"))
    }

    @Test
    fun windowsWifiDirectHelpersDrainLargeStdoutAndWriteOwnerOnlyTempFile() {
        val tmpDir = Files.createTempDirectory("gd-wfd-sec").toFile()
        try {
            val secretFile = File(tmpDir, "profile.xml")
            val payload = "<WLANProfile>secret-passphrase</WLANProfile>".toByteArray(Charsets.UTF_8)
            assertTrue(WindowsWifiDirectManager.writeOwnerOnlyTempFile(secretFile, payload))
            assertTrue(secretFile.isFile)
            WindowsWifiDirectManager.zeroAndDeleteFile(secretFile)
            assertFalse(secretFile.exists())

            if (!WindowsWifiDirectManager.isWindows()) {
                val (rc, out) = WindowsWifiDirectManager.runCommandCapture(
                    listOf("sh", "-c", "dd if=/dev/zero bs=1024 count=128 2>/dev/null | tr '\\0' 'A'"),
                    timeoutMs = 5_000L
                )
                assertEquals(0, rc)
                assertEquals(128 * 1024, out.length)
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
