package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AndroidExplorerStagingTest {

    @Test
    fun restrictedAndroidDataAndObbPathsAreBlocked() {
        assertTrue(AndroidExplorerRepository.isRestrictedAndroidPath("/storage/emulated/0/Android/data"))
        assertTrue(AndroidExplorerRepository.isRestrictedAndroidPath("/storage/emulated/0/Android/data/com.example/files"))
        assertTrue(AndroidExplorerRepository.isRestrictedAndroidPath("/storage/emulated/0/Android/obb"))
        assertTrue(AndroidExplorerRepository.isRestrictedAndroidPath("/storage/ABCD-1234/Android/obb/com.game"))
        assertTrue(AndroidExplorerRepository.isRestrictedAndroidPath("/sdcard/Android/data/"))
        assertTrue(AndroidExplorerRepository.isRestrictedAndroidPath("/sdcard/Download/../Android/data"))

        assertFalse(AndroidExplorerRepository.isRestrictedAndroidPath("/storage/emulated/0/Download"))
        assertFalse(AndroidExplorerRepository.isRestrictedAndroidPath("/storage/emulated/0/Download/GlideDrop"))
        assertFalse(AndroidExplorerRepository.isRestrictedAndroidPath("/storage/emulated/0/Android/media"))
        assertFalse(AndroidExplorerRepository.isRestrictedAndroidPath("/storage/emulated/0/Documents/android_data.txt"))

        assertEquals(
            AndroidExplorerRepository.RESTRICTED_BY_ANDROID_MSG,
            AndroidExplorerRepository.mapNativeErrorMessage(
                code = "permission_denied",
                message = "Permission denied: /storage/emulated/0/Android/data",
                path = "/storage/emulated/0/Android/data"
            )
        )
    }

    @Test
    fun forbiddenSystemAndPrivateAppPathsAreBlocked() {
        val tmpRoot = Files.createTempDirectory("gd-private-test").toFile()
        try {
            val privateDir = File(tmpRoot, "data/user/0/io.github.jakharamit44.glidedrop").apply { mkdirs() }
            val privateFile = File(privateDir, "secret.key").apply { writeText("secret") }
            val publicFile = File(tmpRoot, "Download/hello.txt").apply {
                parentFile?.mkdirs()
                writeText("hello")
            }
            val forbidden = setOf("/proc", "/sys", privateDir.canonicalPath)

            assertTrue(AndroidExplorerRepository.isForbiddenSystemOrPrivatePath("/proc", forbidden))
            assertTrue(AndroidExplorerRepository.isForbiddenSystemOrPrivatePath("/proc/1/maps", forbidden))
            assertTrue(AndroidExplorerRepository.isForbiddenSystemOrPrivatePath("/sys", forbidden))
            assertTrue(AndroidExplorerRepository.isForbiddenSystemOrPrivatePath("/sys/class/net", forbidden))
            assertTrue(AndroidExplorerRepository.isForbiddenSystemOrPrivatePath(privateDir.path, forbidden))
            assertTrue(AndroidExplorerRepository.isForbiddenSystemOrPrivatePath(privateFile.path, forbidden))
            assertTrue(AndroidExplorerRepository.isForbiddenSystemOrPrivatePath("/tmp/bad\u0000path", forbidden))
            assertFalse(AndroidExplorerRepository.isForbiddenSystemOrPrivatePath(publicFile.path, forbidden))
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun copyActionTokenRejectsMissingAndMismatchedTokens() {
        assertTrue(GlideDropService.isValidCopyToken(GlideDropService.COPY_ACTION_TOKEN))
        assertFalse(GlideDropService.isValidCopyToken(null))
        assertFalse(GlideDropService.isValidCopyToken(""))
        assertFalse(GlideDropService.isValidCopyToken("forged-token"))
        assertFalse(GlideDropService.isValidCopyToken(GlideDropService.COPY_ACTION_TOKEN + "x"))
    }

    @Test
    fun collectLocalFolderTreeWalksRecursivelyPreservesEmptyDirsAndSkipsSymlinksAndJunk() {
        val tmpRoot = Files.createTempDirectory("gd-stage-tree").toFile()
        try {
            val rootDir = File(tmpRoot, "MyPhotos").apply { mkdirs() }
            val nested = File(rootDir, "trip/day1").apply { mkdirs() }
            val emptyDir = File(rootDir, "empty-sub").apply { mkdirs() }
            val outsideFile = File(tmpRoot, "outside.txt").apply { writeText("nope") }

            File(rootDir, "cover.jpg").writeBytes(ByteArray(12))
            File(nested, "a.png").writeBytes(ByteArray(30))
            File(rootDir, ".DS_Store").writeText("junk")
            File(rootDir, "Thumbs.db").writeText("junk")
            File(rootDir, "desktop.ini").writeText("junk")

            val symlinkPath = rootDir.toPath().resolve("leak.txt")
            val createdSymlink = runCatching {
                Files.createSymbolicLink(symlinkPath, outsideFile.toPath())
                true
            }.getOrDefault(false)

            val res = GlideDropViewModel.collectLocalFolderTree(
                rootDir = rootDir,
                forbiddenCanonicalRoots = setOf("/proc", "/sys")
            )
            assertTrue(res.isSuccess)
            val walk = res.getOrThrow()

            assertEquals("MyPhotos", walk.rootName)
            assertEquals(2, walk.fileCount)
            assertEquals(3, walk.subfolderCount) // trip, trip/day1, empty-sub
            assertEquals(42L, walk.totalBytes)
            assertEquals(if (createdSymlink) 1 else 0, walk.skippedCount)

            val relPaths = walk.entries.map { it.relativePath }.toSet()
            assertTrue(relPaths.contains("MyPhotos/cover.jpg"))
            assertTrue(relPaths.contains("MyPhotos/trip/day1/a.png"))
            assertTrue(relPaths.contains("MyPhotos/${emptyDir.name}"))
            assertFalse(relPaths.any { it.contains("leak.txt") })
            assertFalse(relPaths.any { it.contains(".DS_Store") || it.contains("Thumbs.db") || it.contains("desktop.ini") })
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun collectLocalFolderTreeRejectsSymlinkRootMaxItemsAndMaxDepth() {
        val tmpRoot = Files.createTempDirectory("gd-stage-limits").toFile()
        try {
            val realDir = File(tmpRoot, "real").apply { mkdirs() }
            File(realDir, "1.txt").writeText("a")
            File(realDir, "2.txt").writeText("b")
            File(realDir, "3.txt").writeText("c")

            val overItems = GlideDropViewModel.collectLocalFolderTree(
                rootDir = realDir,
                forbiddenCanonicalRoots = emptyList(),
                maxItems = 2
            )
            assertTrue(overItems.isFailure)
            assertTrue(overItems.exceptionOrNull()?.message?.contains("max limit") == true)

            val deepRoot = File(tmpRoot, "deep").apply { mkdirs() }
            var cursor = deepRoot
            repeat(4) { idx ->
                cursor = File(cursor, "lvl$idx").apply { mkdirs() }
            }
            File(cursor, "leaf.txt").writeText("x")

            val overDepth = GlideDropViewModel.collectLocalFolderTree(
                rootDir = deepRoot,
                forbiddenCanonicalRoots = emptyList(),
                maxDepth = 3
            )
            assertTrue(overDepth.isFailure)
            assertTrue(overDepth.exceptionOrNull()?.message?.contains("max subfolder depth") == true)

            val linkRoot = tmpRoot.toPath().resolve("link-root")
            val linkCreated = runCatching {
                Files.createSymbolicLink(linkRoot, realDir.toPath())
                true
            }.getOrDefault(false)
            if (linkCreated) {
                val symlinkRootRes = GlideDropViewModel.collectLocalFolderTree(
                    rootDir = linkRoot.toFile(),
                    forbiddenCanonicalRoots = emptyList()
                )
                assertTrue(symlinkRootRes.isFailure)
                assertTrue(symlinkRootRes.exceptionOrNull() is SecurityException)
            }
        } finally {
            tmpRoot.deleteRecursively()
        }
    }
}
