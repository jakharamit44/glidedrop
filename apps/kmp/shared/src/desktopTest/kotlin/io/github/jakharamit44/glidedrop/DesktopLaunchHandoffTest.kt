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

            val resolved = DesktopLaunchHandoff.resolveLaunchStageFiles(
                arrayOf(
                    "--launch",
                    "/silent",
                    "\"${fileA.absolutePath}\"",
                    fileA.absolutePath,
                    subDir.absolutePath,
                    linkFile.absolutePath,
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
}
