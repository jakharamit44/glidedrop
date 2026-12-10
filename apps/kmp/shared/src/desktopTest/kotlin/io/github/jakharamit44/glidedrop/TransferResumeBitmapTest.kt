package io.github.jakharamit44.glidedrop

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransferResumeBitmapTest {

    @Test
    fun bitmapRoundTripMasksTrailingBitsAndValidatesLengths() {
        val total = 5L * TransferResumeBitmap.RESUME_CHUNK_BYTES + 123_456L
        val bm = TransferResumeBitmap.ResumeBitmap(total)
        assertEquals(6, bm.chunkCount)
        assertEquals(1, bm.bitsetCopy().size)
        bm.set(0)
        bm.set(2)
        bm.set(5)
        assertFalse(bm.allSet())
        assertEquals(3, bm.countSet())
        assertEquals(2L * TransferResumeBitmap.RESUME_CHUNK_BYTES + 123_456L, bm.completedBytes())

        val decoded = TransferResumeBitmap.ResumeBitmap.decodeFileBytes(
            bm.encodeFileBytes(),
            total
        )
        assertNotNull(decoded)
        assertEquals(3, decoded.countSet())
        assertTrue(decoded.get(0))
        assertFalse(decoded.get(1))
        assertTrue(decoded.get(5))

        // Different total rejects cached bitmap
        assertNull(TransferResumeBitmap.ResumeBitmap.decodeFileBytes(bm.encodeFileBytes(), total + 1L))

        // Trailing unused bits above chunkCount get masked cleanly
        val noisy = TransferResumeBitmap.ResumeBitmap.fromBitsetBytes(
            total,
            TransferResumeBitmap.RESUME_CHUNK_BYTES,
            byteArrayOf(0xFF.toByte())
        )
        assertTrue(noisy.allSet())
        assertEquals(6, noisy.countSet())
        assertEquals(0x3F.toByte(), noisy.bitsetCopy()[0])
    }

    @Test
    fun partialPathsRejectInvalidOrTraversalIds() {
        val tmpDir = createTempDirectory("gd-resume-id").toFile()
        try {
            assertFailsWith<IllegalArgumentException> {
                TransferResumeBitmap.partialPaths(tmpDir, "../etc/passwd")
            }
            assertFailsWith<IllegalArgumentException> {
                TransferResumeBitmap.partialPaths(tmpDir, "abc123")
            }
            val validId = "a".repeat(64)
            val (part, bmp) = TransferResumeBitmap.partialPaths(tmpDir, validId)
            assertEquals(tmpDir, part.parentFile)
            assertEquals(tmpDir, bmp.parentFile)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun midTransferInterruptSavesPartialAndResumesRemainingChunksToExactBytes() {
        val tempRoot = createTempDirectory("gd-resume-flow").toFile()
        try {
            val partialDir = File(tempRoot, ".glidedrop-partial")
            val destDir = File(tempRoot, "Downloads")
            destDir.mkdirs()

            val total = 5L * TransferResumeBitmap.RESUME_CHUNK_BYTES + 4321L
            val srcBytes = ByteArray(total.toInt()) { i -> ((i * 131 + i / 251) and 0xFF).toByte() }
            val srcFile = File(tempRoot, "movie_part.bin")
            srcFile.writeBytes(srcBytes)

            val entry = GlideDropCodec.OutgoingEntry(
                name = "movie_part.bin",
                size = total,
                mtimeSec = 1_700_000_123L,
                sourceUriOrPath = srcFile.absolutePath,
                openStream = { srcFile.inputStream() }
            )
            val tid = TransferResumeBitmap.computeTransferId("sender-1", entry)
            assertTrue(TransferResumeBitmap.isValidTransferId(tid))

            // 1. Stream chunks 0, 1, 2 only, then simulate abrupt EOF without end sentinel
            val firstWire = ByteArrayOutputStream()
            val fullWireAll = ByteArrayOutputStream()
            TransferResumeBitmap.writeMissingResumeChunks(
                entry,
                TransferResumeBitmap.ResumeBitmap(total),
                fullWireAll
            )
            val cutLen = 3 * (8 + TransferResumeBitmap.RESUME_CHUNK_BYTES)
            firstWire.write(fullWireAll.toByteArray(), 0, cutLen)

            val (_, _, initialBm) = TransferResumeBitmap.loadOrInitResumeState(partialDir, tid, total)
            val session1 = TransferResumeBitmap.ApprovedResumeSession(
                transferId = tid,
                fileName = entry.name,
                totalBytes = total,
                expectedWireBytes = initialBm.remainingWireBytes()
            )
            val err = assertFailsWith<IOException> {
                TransferResumeBitmap.receiveChunksIntoPartialFile(
                    rawIn = ByteArrayInputStream(firstWire.toByteArray()),
                    partialDir = partialDir,
                    session = session1
                )
            }
            assertTrue(err.message?.contains("3/6 chunks saved") == true, "Got: ${err.message}")

            // 2. Re-negotiate resume bitmap -> chunks 0, 1, 2 are already synced
            val (_, bitmapFile, resumedBm) = TransferResumeBitmap.loadOrInitResumeState(partialDir, tid, total)
            assertEquals(3, resumedBm.countSet())
            assertTrue(bitmapFile.exists())

            val remainingWire = ByteArrayOutputStream()
            val sentSecondPass = ArrayList<Int>()
            TransferResumeBitmap.writeMissingResumeChunks(
                entry = entry,
                bitmap = resumedBm,
                out = remainingWire,
                onChunkSent = { sz -> sentSecondPass.add(sz) }
            )
            assertEquals(3, sentSecondPass.size)
            assertEquals(remainingWire.size().toLong(), resumedBm.remainingWireBytes())

            // Make sure second pass also handles trailing-garbage EOF guard vs end sentinel
            val session2 = TransferResumeBitmap.ApprovedResumeSession(
                transferId = tid,
                fileName = entry.name,
                totalBytes = total,
                expectedWireBytes = resumedBm.remainingWireBytes()
            )
            val completedPart = TransferResumeBitmap.receiveChunksIntoPartialFile(
                rawIn = SequenceInputStream(
                    ByteArrayInputStream(remainingWire.toByteArray()),
                    ByteArrayInputStream(ByteArray(0))
                ),
                partialDir = partialDir,
                session = session2
            )
            assertFalse(bitmapFile.exists())
            val finalFile = TransferResumeBitmap.resolveUniqueDownloadFile(destDir, entry.name)
            TransferResumeBitmap.moveCompletedPartialToDestination(completedPart, finalFile)
            assertTrue(finalFile.exists())
            assertContentEquals(srcBytes, finalFile.readBytes())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
