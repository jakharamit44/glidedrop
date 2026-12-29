package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class ResumeBitmapTransferTest {

    @Test
    fun askAndResponseNegotiationRoundTripsViaBplist() {
        val size = 5L * TransferResumeBitmap.RESUME_CHUNK_BYTES + 2048L
        val entry = GlideDropCodec.OutgoingEntry(
            name = "clip.mp4",
            size = size,
            mtimeSec = 0L,
            sourceUriOrPath = "content://media/external/video/media/99"
        )
        val prepared = GlideDropProtocolCore.prepareOutgoingFiles(listOf(entry))
        val askExtra = TransferResumeBitmap.askResumeFields("android-sender", prepared, emptyList())
        assertNotNull(askExtra)
        val askExtra2 = TransferResumeBitmap.askResumeFields("android-sender", prepared, emptyList())
        assertEquals(askExtra!!["ResumeTransferID"], askExtra2!!["ResumeTransferID"])

        val askPayload = GlideDropCodec.encodeBplist(
            mapOf(
                "SenderComputerName" to "Pixel",
                "Items" to emptyList<String>(),
                "Files" to prepared.metadata
            ) + askExtra
        )
        val decodedAsk = GlideDropCodec.decodeBplistDict(askPayload)
        val manifest = GlideDropProtocolCore.approvedReceiveFiles(decodedAsk, requireFileSize = true)
        val parsedTid = TransferResumeBitmap.parseRequestedResumeTransferId(decodedAsk, manifest, urlItemsEmpty = true)
        assertEquals(askExtra["ResumeTransferID"], parsedTid)

        val partialDir = Files.createTempDirectory("android-resume-ask").toFile()
        try {
            val (_, _, bm) = TransferResumeBitmap.loadOrInitResumeState(partialDir, parsedTid!!, size)
            bm.set(0)
            bm.set(2)
            val respPayload = GlideDropCodec.encodeBplist(
                mapOf(
                    "ResumeMode" to TransferResumeBitmap.RESUME_MODE_V1,
                    "ResumeChunkBytes" to TransferResumeBitmap.RESUME_CHUNK_BYTES,
                    "ResumeBitmap" to bm.bitsetCopy()
                )
            )
            val decodedResp = GlideDropCodec.decodeBplistDict(respPayload)
            val negotiated = TransferResumeBitmap.parseNegotiatedResumeBitmap(decodedResp, size)
            assertNotNull(negotiated)
            assertEquals(2, negotiated!!.countSet())
            assertTrue(negotiated.get(0))
            assertFalse(negotiated.get(1))
            assertTrue(negotiated.get(2))
        } finally {
            partialDir.deleteRecursively()
        }
    }

    @Test
    fun askFieldsSkipSmallFilesUrlsAndMultiFileBatches() {
        val smallEntry = GlideDropCodec.OutgoingEntry(name = "small.bin", size = 1024L, mtimeSec = 10L)
        val smallPrep = GlideDropProtocolCore.prepareOutgoingFiles(listOf(smallEntry))
        assertNull(TransferResumeBitmap.askResumeFields("id", smallPrep, emptyList()))

        val largeEntry = GlideDropCodec.OutgoingEntry(
            name = "large.bin",
            size = TransferResumeBitmap.RESUME_MIN_FILE_BYTES,
            mtimeSec = 10L
        )
        val largePrep = GlideDropProtocolCore.prepareOutgoingFiles(listOf(largeEntry))
        assertNotNull(TransferResumeBitmap.askResumeFields("id", largePrep, emptyList()))
        assertNull(TransferResumeBitmap.askResumeFields("id", largePrep, listOf("https://example.com")))

        val twoPrep = GlideDropProtocolCore.prepareOutgoingFiles(listOf(largeEntry, largeEntry))
        assertNull(TransferResumeBitmap.askResumeFields("id", twoPrep, emptyList()))
    }

    @Test
    fun resumeReceivesRemainingChunksAfterPartialDisconnect() {
        val dir = Files.createTempDirectory("android-resume-io").toFile()
        try {
            val partialDir = File(dir, "partial")
            val destDir = File(dir, "downloads").apply { mkdirs() }
            val total = 4L * TransferResumeBitmap.RESUME_CHUNK_BYTES + 777L
            val data = ByteArray(total.toInt()) { i -> ((i * 37) and 0xFF).toByte() }
            val src = File(dir, "backup.tar")
            src.writeBytes(data)

            val entry = GlideDropCodec.OutgoingEntry(
                name = "backup.tar",
                size = total,
                mtimeSec = 123456L,
                sourceUriOrPath = src.absolutePath,
                openStream = { src.inputStream() }
            )
            val tid = TransferResumeBitmap.computeTransferId("android-node", entry)
            val allWire = ByteArrayOutputStream()
            TransferResumeBitmap.writeMissingResumeChunks(entry, TransferResumeBitmap.ResumeBitmap(total), allWire)

            val halfCut = 2 * (8 + TransferResumeBitmap.RESUME_CHUNK_BYTES)
            val firstWire = allWire.toByteArray().copyOfRange(0, halfCut)
            val (_, _, initBm) = TransferResumeBitmap.loadOrInitResumeState(partialDir, tid, total)
            var interrupted = false
            try {
                TransferResumeBitmap.receiveChunksIntoPartialFile(
                    rawIn = ByteArrayInputStream(firstWire),
                    partialDir = partialDir,
                    session = TransferResumeBitmap.ApprovedResumeSession(tid, "backup.tar", total, initBm.remainingWireBytes())
                )
            } catch (_: IOException) {
                interrupted = true
            }
            assertTrue(interrupted)

            val (_, _, savedBm) = TransferResumeBitmap.loadOrInitResumeState(partialDir, tid, total)
            assertEquals(2, savedBm.countSet())
            val restWire = ByteArrayOutputStream()
            TransferResumeBitmap.writeMissingResumeChunks(entry, savedBm, restWire)
            assertEquals(restWire.size().toLong(), savedBm.remainingWireBytes())

            val part = TransferResumeBitmap.receiveChunksIntoPartialFile(
                rawIn = ByteArrayInputStream(restWire.toByteArray()),
                partialDir = partialDir,
                session = TransferResumeBitmap.ApprovedResumeSession(tid, "backup.tar", total, savedBm.remainingWireBytes())
            )
            val outFile = TransferResumeBitmap.resolveUniqueDownloadFile(destDir, "backup.tar")
            TransferResumeBitmap.moveCompletedPartialToDestination(part, outFile)
            assertArrayEquals(data, outFile.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }
}
