package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

    @Test
    fun asyncWriteBehindPreservesExactDataAndJoinsWriterThread() {
        val totalSize = 8 * 1024 * 1024 + 13_579
        val expected = ByteArray(totalSize) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val sink = ByteArrayOutputStream(totalSize)
        val flushedCount = AtomicInteger(0)
        val delegateClosed = AtomicBoolean(false)
        val delegate = object : OutputStream() {
            override fun write(b: Int) {
                sink.write(b)
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                sink.write(b, off, len)
            }
            override fun flush() {
                flushedCount.incrementAndGet()
                sink.flush()
            }
            override fun close() {
                delegateClosed.set(true)
                sink.close()
            }
        }

        val stream = AsyncWriteBehindOutputStream(
            delegate = delegate,
            bufferSize = 1_048_576,
            maxInFlightBuffers = 6
        )
        stream.use { out ->
            // Mix single-byte writes, unaligned chunks, mid-stream flush, and large slices.
            out.write(expected[0].toInt() and 0xFF)
            var offset = 1
            val firstChunk = 300_000
            out.write(expected, offset, firstChunk)
            offset += firstChunk
            out.flush()
            assertEquals(offset, sink.size())

            while (offset < expected.size) {
                val chunk = minOf(786_432, expected.size - offset)
                out.write(expected, offset, chunk)
                offset += chunk
            }
        }

        assertFalse(stream.isWriterThreadAlive())
        assertTrue(delegateClosed.get())
        assertTrue(flushedCount.get() >= 2)
        assertArrayEquals(expected, sink.toByteArray())
    }

    @Test
    fun asyncWriteBehindPropagatesBackgroundErrorOnWrite() {
        val bytesWritten = AtomicInteger(0)
        val delegateClosed = AtomicBoolean(false)
        val failingDelegate = object : OutputStream() {
            override fun write(b: Int) {
                if (bytesWritten.addAndGet(1) > 2 * 1024 * 1024) {
                    throw IOException("simulated disk full")
                }
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (bytesWritten.addAndGet(len) > 2 * 1024 * 1024) {
                    throw IOException("simulated disk full")
                }
            }
            override fun close() {
                delegateClosed.set(true)
            }
        }

        val stream = AsyncWriteBehindOutputStream(
            delegate = failingDelegate,
            bufferSize = 524_288,
            maxInFlightBuffers = 4
        )
        val block = ByteArray(524_288) { 0x5A }
        var caught: IOException? = null
        try {
            stream.use { out ->
                repeat(20) {
                    out.write(block)
                }
            }
            fail("Expected IOException from background writer")
        } catch (e: IOException) {
            caught = e
        }

        assertNotNull(caught)
        assertTrue(caught!!.message?.contains("simulated disk full") == true)
        assertTrue(delegateClosed.get())
        assertFalse(stream.isWriterThreadAlive())
    }

    @Test
    fun asyncWriteBehindPropagatesBackgroundErrorOnCloseAndJoinsThread() {
        val written = AtomicInteger(0)
        val closeErrorDelegate = object : OutputStream() {
            override fun write(b: Int) {
                written.incrementAndGet()
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                written.addAndGet(len)
            }
            override fun close() {
                throw IOException("simulated close failure")
            }
        }

        val stream = AsyncWriteBehindOutputStream(
            delegate = closeErrorDelegate,
            bufferSize = 524_288,
            maxInFlightBuffers = 4
        )
        val payload = ByteArray(65_536) { 0x33 }
        stream.write(payload)

        var caught: IOException? = null
        try {
            stream.close()
            fail("Expected IOException on close")
        } catch (e: IOException) {
            caught = e
        }

        assertNotNull(caught)
        assertTrue(caught!!.message?.contains("simulated close failure") == true)
        assertEquals(payload.size, written.get())
        assertFalse(stream.isWriterThreadAlive())
    }
}
