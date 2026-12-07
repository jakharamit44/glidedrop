package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GlideDropDocumentsProviderTest {

    @Test
    fun resolveSafeChildAllowsRootAndNestedFilesAndRejectsEscapes() {
        val sandbox = Files.createTempDirectory("gd-docs-test").toFile()
        val baseDir = File(sandbox, "GlideDrop").apply { mkdirs() }
        val nestedDir = File(baseDir, "movies/sub").apply { mkdirs() }
        val nestedFile = File(nestedDir, "clip.txt").apply { writeText("ok") }
        val outsideFile = File(sandbox, "secret.txt").apply { writeText("no") }
        val symlinkEscape = File(baseDir, "escape_link")
        try {
            Files.createSymbolicLink(symlinkEscape.toPath(), outsideFile.toPath())

            val resolvedRoot = GlideDropDocumentsProvider.resolveSafeChild(baseDir, GlideDropDocumentsProvider.ROOT_DOC_ID)
            assertEquals(baseDir.canonicalFile, resolvedRoot)

            val resolvedNested = GlideDropDocumentsProvider.resolveSafeChild(baseDir, "movies/sub/clip.txt")
            assertNotNull(resolvedNested)
            assertEquals(nestedFile.canonicalFile, resolvedNested)

            assertNull(GlideDropDocumentsProvider.resolveSafeChild(baseDir, ""))
            assertNull(GlideDropDocumentsProvider.resolveSafeChild(baseDir, "../secret.txt"))
            assertNull(GlideDropDocumentsProvider.resolveSafeChild(baseDir, "movies/../../secret.txt"))
            assertNull(GlideDropDocumentsProvider.resolveSafeChild(baseDir, "/etc/passwd"))
            assertNull(GlideDropDocumentsProvider.resolveSafeChild(baseDir, "\\etc\\passwd"))
            assertNull(GlideDropDocumentsProvider.resolveSafeChild(baseDir, "movies/clip\u0000.txt"))
            assertNull(GlideDropDocumentsProvider.resolveSafeChild(baseDir, "escape_link"))
            assertNull(GlideDropDocumentsProvider.resolveSafeChild(baseDir, "missing.txt"))
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun fastTreeStorageThresholdBoundary() {
        assertFalse(GlideDropNode.shouldUseFastTreeStorage(0L))
        assertFalse(GlideDropNode.shouldUseFastTreeStorage(1L))
        assertFalse(GlideDropNode.shouldUseFastTreeStorage(1_000L))
        assertTrue(GlideDropNode.shouldUseFastTreeStorage(1_001L))
        assertTrue(GlideDropNode.shouldUseFastTreeStorage(84_575L))
    }

    @Test
    fun summarizeReceivedFolderItemsPreservesExistingFolderSummary() {
        val alreadySummarized = ReceivedItem(
            title = "movies/ (84575 files)",
            pathOrUrl = "content://io.github.jakharamit44.glidedrop.documents/document/movies",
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
            listOf(alreadySummarized, rawFolderChild, rawFolderChild2)
        )
        assertEquals(2, result.size)
        assertEquals("movies/ (84575 files)", result[0].title)
        assertEquals(9_241_222_000L, result[0].sizeBytes)
        assertEquals("photos/ (2 files)", result[1].title)
        assertEquals(6144L, result[1].sizeBytes)
    }
}
