package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class LargeTreeZipArchiveTest {

    @Test
    fun largeTreeZipThresholdBoundary() {
        assertFalse(GlideDropNode.shouldArchiveLargeTreeToZip(0L))
        assertFalse(GlideDropNode.shouldArchiveLargeTreeToZip(1L))
        assertFalse(GlideDropNode.shouldArchiveLargeTreeToZip(1_000L))
        assertFalse(GlideDropNode.shouldArchiveLargeTreeToZip(5_000L))
        assertTrue(GlideDropNode.shouldArchiveLargeTreeToZip(5_001L))
        assertTrue(GlideDropNode.shouldArchiveLargeTreeToZip(84_575L))
    }

    @Test
    fun zeroCompressionZipStreamSupports66kEntriesAndEmptySubdirs() {
        val tempZip = Files.createTempFile("gd-zip64-test", ".zip").toFile()
        try {
            val totalFiles = 66_000
            FileOutputStream(tempZip).use { fos ->
                GlideDropNode.openZeroCompressionZipStream(fos).use { zos ->
                    zos.putNextEntry(ZipEntry("root/empty_sub/"))
                    zos.closeEntry()

                    for (i in 0 until totalFiles) {
                        val entryName = "root/sub_${i / 1000}/f_$i.txt"
                        zos.putNextEntry(ZipEntry(entryName))
                        if (i == 0 || i == totalFiles - 1) {
                            zos.write("payload-$i".toByteArray(StandardCharsets.UTF_8))
                        } else {
                            zos.write("x".toByteArray(StandardCharsets.UTF_8))
                        }
                        zos.closeEntry()
                    }
                    zos.finish()
                }
            }

            ZipFile(tempZip).use { zf ->
                assertEquals(totalFiles + 1, zf.size())
                val emptyDir = zf.getEntry("root/empty_sub/")
                assertNotNull(emptyDir)
                assertTrue(emptyDir!!.isDirectory)

                val first = zf.getEntry("root/sub_0/f_0.txt")
                assertNotNull(first)
                val firstText = zf.getInputStream(first).bufferedReader().readText()
                assertEquals("payload-0", firstText)

                val last = zf.getEntry("root/sub_65/f_65999.txt")
                assertNotNull(last)
                val lastText = zf.getInputStream(last).bufferedReader().readText()
                assertEquals("payload-65999", lastText)
            }
        } finally {
            tempZip.delete()
        }
    }

    @Test
    fun summarizeReceivedFolderItemsPreservesFolderAndLargeZipTitles() {
        val dirSummary = ReceivedItem(
            title = "movies/ (84575 files)",
            pathOrUrl = "/storage/emulated/0/Download/GlideDrop/movies",
            isUrl = false,
            sizeBytes = 9_241_222_000L,
            isOutgoing = false,
            peerName = "MacBook Pro",
            timestampMs = 1_000L
        )
        val zipSummary = ReceivedItem(
            title = "movies.zip (84575 files)",
            pathOrUrl = "content://media/external/downloads/999",
            isUrl = false,
            sizeBytes = 9_241_222_000L,
            isOutgoing = false,
            peerName = "MacBook Pro",
            timestampMs = 1_000L
        )
        val rawFolderChild = ReceivedItem(
            title = "photos/a.jpg",
            pathOrUrl = "content://media/external/downloads/1",
            isUrl = false,
            sizeBytes = 2048L,
            isOutgoing = false,
            peerName = "MacBook Pro",
            timestampMs = 1_000L
        )
        val rawFolderChild2 = ReceivedItem(
            title = "photos/b.jpg",
            pathOrUrl = "content://media/external/downloads/2",
            isUrl = false,
            sizeBytes = 4096L,
            isOutgoing = false,
            peerName = "MacBook Pro",
            timestampMs = 1_000L
        )

        val result = GlideDropNode.summarizeReceivedFolderItems(
            listOf(dirSummary, zipSummary, rawFolderChild, rawFolderChild2)
        )
        assertEquals(3, result.size)
        assertEquals("movies/ (84575 files)", result[0].title)
        assertEquals("movies.zip (84575 files)", result[1].title)
        assertEquals("photos/ (2 files)", result[2].title)
        assertEquals(6144L, result[2].sizeBytes)
    }
}
