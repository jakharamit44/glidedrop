package io.github.jakharamit44.glidedrop

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import ds.tokens.DsLightColors
import ds.tokens.LocalDsColors
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilesExplorerUiTest {

    private class FakeExplorerRepository(
        private val roots: List<ExplorerRoot>,
        private val tree: Map<String, List<ExplorerEntry>>
    ) : ExplorerRepository {
        override val supportsTrash: Boolean = true
        var lastSearchQuery: String? = null
        var lastSearchRoots: List<String> = emptyList()
        var duplicateHitsOnSearch: Boolean = false
        var searchCancelCount: Int = 0
        var lastMkdirPath: String? = null
        var lastRename: Pair<String, String>? = null
        var lastDelete: Pair<String, Boolean>? = null

        override suspend fun getRoots(): ExplorerResult<List<ExplorerRoot>> = ExplorerResult.Ok(roots)

        override suspend fun listDir(request: ExplorerListRequest): ExplorerResult<ExplorerListResponse> {
            val all = tree[request.path] ?: return ExplorerResult.Err("not_found", "Missing ${request.path}")
            val filtered = all.filter { entry ->
                (request.showHidden || !entry.isHidden) &&
                    (request.category == ExplorerCategory.ALL ||
                        (request.category == ExplorerCategory.FOLDERS && entry.isDir) ||
                        (!entry.isDir && entry.category == request.category))
            }
            return ExplorerResult.Ok(
                ExplorerListResponse(
                    path = request.path,
                    parentPath = parentOf(request.path),
                    entries = filtered,
                    totalCount = filtered.size
                )
            )
        }

        override suspend fun search(
            request: ExplorerSearchRequest,
            onCancelToken: (ExplorerCancelToken) -> Unit,
            onBatch: (hits: List<ExplorerSearchHit>, scanned: Long) -> Unit
        ): ExplorerResult<ExplorerSearchSummary> {
            lastSearchQuery = request.query
            lastSearchRoots = request.roots
            onCancelToken(object : ExplorerCancelToken {
                override fun cancel() {
                    searchCancelCount++
                }
            })
            val q = request.query.lowercase()
            val hits = tree.values.flatten()
                .filter { it.name.lowercase().contains(q) }
                .map { entry ->
                    val idx = entry.name.lowercase().indexOf(q)
                    ExplorerSearchHit(
                        entry = entry,
                        score = 800,
                        matchIndices = (idx until (idx + q.length)).toList()
                    )
                }
            val emittedHits = if (duplicateHitsOnSearch) {
                hits + hits.map { it.copy(score = it.score + 50) }
            } else {
                hits
            }
            onBatch(emittedHits, tree.values.sumOf { it.size }.toLong())
            return ExplorerResult.Ok(
                ExplorerSearchSummary(
                    hits = emittedHits,
                    totalHits = emittedHits.size,
                    scanned = tree.values.sumOf { it.size }.toLong(),
                    skippedUnreadable = 0L,
                    elapsedMs = 4L,
                    truncated = false,
                    cancelled = false
                )
            )
        }

        override suspend fun fileDetails(path: String): ExplorerResult<ExplorerDetails> {
            val entry = tree.values.flatten().firstOrNull { it.path == path }
                ?: return ExplorerResult.Err("not_found", "Missing $path")
            return ExplorerResult.Ok(
                ExplorerDetails(entry = entry, canonicalPath = path, mimeHint = "text/plain")
            )
        }

        override suspend fun folderSize(
            path: String,
            onCancelToken: (ExplorerCancelToken) -> Unit,
            onProgress: (bytes: Long, files: Long, dirs: Long) -> Unit
        ): ExplorerResult<ExplorerDirSizeProgress> {
            onProgress(4096L, 2L, 1L)
            return ExplorerResult.Ok(
                ExplorerDirSizeProgress(path = path, bytes = 8192L, files = 4L, dirs = 1L, done = true)
            )
        }

        override suspend fun mkdir(path: String): ExplorerResult<ExplorerEntry> {
            lastMkdirPath = path
            return ExplorerResult.Ok(
                ExplorerEntry(
                    name = displayNameOf(path),
                    path = path,
                    isDir = true,
                    category = ExplorerCategory.FOLDERS
                )
            )
        }

        override suspend fun rename(
            fromPath: String,
            toPath: String,
            overwrite: Boolean
        ): ExplorerResult<ExplorerEntry> {
            lastRename = fromPath to toPath
            return ExplorerResult.Ok(
                ExplorerEntry(
                    name = displayNameOf(toPath),
                    path = toPath,
                    isDir = false,
                    category = ExplorerCategory.DOCUMENTS
                )
            )
        }

        override suspend fun delete(path: String, useTrash: Boolean): ExplorerResult<ExplorerDeleteResult> {
            lastDelete = path to useTrash
            return ExplorerResult.Ok(ExplorerDeleteResult(path = path, trashed = useTrash))
        }
    }

    @Test
    fun breadcrumbsUseMatchingRootAndRelativeSegments() {
        val roots = listOf(
            ExplorerRoot(id = "home", label = "Home", path = "/Users/test", kind = "quick_access"),
            ExplorerRoot(id = "downloads", label = "Downloads", path = "/Users/test/Downloads", kind = "quick_access")
        )
        val crumbs = buildExplorerBreadcrumbs("/Users/test/Downloads/Projects/App", roots)
        assertEquals(
            listOf("Downloads", "Projects", "App"),
            crumbs.map { it.label }
        )
        assertEquals("/Users/test/Downloads/Projects", crumbs[1].path)
        assertEquals("/Users/test/Downloads/Projects/App", crumbs[2].path)
    }

    @Test
    fun controllerNavigatesSearchesAndMutatesWithHistory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val home = ExplorerRoot(id = "home", label = "Home", path = "/home", kind = "quick_access")
        val docs = ExplorerEntry("Docs", "/home/Docs", isDir = true, category = ExplorerCategory.FOLDERS)
        val report = ExplorerEntry("quarterly-report.pdf", "/home/Docs/quarterly-report.pdf", isDir = false, sizeBytes = 1024L, category = ExplorerCategory.DOCUMENTS)
        val photo = ExplorerEntry("vacation.png", "/home/vacation.png", isDir = false, sizeBytes = 2048L, category = ExplorerCategory.IMAGES)
        val hidden = ExplorerEntry(".secret", "/home/.secret", isDir = false, isHidden = true, sizeBytes = 12L)
        val repo = FakeExplorerRepository(
            roots = listOf(home),
            tree = mapOf(
                "/home" to listOf(docs, photo, hidden),
                "/home/Docs" to listOf(report)
            )
        )
        val controller = ExplorerController(
            repository = repo,
            scope = this,
            searchDebounceMs = 100L,
            ioDispatcher = dispatcher
        )

        controller.initialize("/home")
        advanceUntilIdle()
        assertEquals(listOf("Docs", "vacation.png"), controller.state.value.entries.map { it.name })

        controller.toggleShowHidden()
        advanceUntilIdle()
        assertEquals(3, controller.state.value.entries.size)

        controller.openDirectory("/home/Docs")
        advanceUntilIdle()
        assertEquals("/home/Docs", controller.state.value.currentPath)
        assertTrue(controller.state.value.canNavigateBack)

        controller.navigateBack()
        advanceUntilIdle()
        assertEquals("/home", controller.state.value.currentPath)
        assertTrue(controller.state.value.canNavigateForward)

        controller.updateSearchQuery("report")
        advanceTimeBy(150L)
        advanceUntilIdle()
        assertEquals("report", repo.lastSearchQuery)
        assertEquals(listOf("quarterly-report.pdf"), controller.state.value.searchHits.map { it.entry.name })

        controller.createFolder("Archive")
        advanceUntilIdle()
        assertEquals("/home/Archive", repo.lastMkdirPath)

        controller.openDeleteDialog(listOf(photo))
        controller.confirmDelete(useTrash = true)
        advanceUntilIdle()
        assertEquals("/home/vacation.png" to true, repo.lastDelete)
        assertFalse(isExplorerOverlayOpen(controller.state.value))
    }

    @Test
    fun jvmExplorerRepositoryRoundTripsTempDirectory() = runTest {
        val tempDir: File = Files.createTempDirectory("glidedrop-explorer-test").toFile()
        try {
            val repo = JvmExplorerRepository()
            val subPath = repo.joinPath(tempDir.absolutePath, "nested")
            val mkdirRes = repo.mkdir(subPath)
            assertTrue(mkdirRes is ExplorerResult.Ok)

            val file = File(subPath, "hello-explorer.txt")
            file.writeText("glide-drop explorer payload")

            val listRes = repo.listDir(ExplorerListRequest(path = subPath))
            assertTrue(listRes is ExplorerResult.Ok)
            assertEquals(listOf("hello-explorer.txt"), (listRes as ExplorerResult.Ok).data.entries.map { it.name })

            val renamedPath = repo.joinPath(subPath, "renamed.txt")
            val renameRes = repo.rename(file.absolutePath, renamedPath)
            assertTrue(renameRes is ExplorerResult.Ok)
            assertTrue(File(renamedPath).isFile)

            val searchRes = repo.search(
                ExplorerSearchRequest(roots = listOf(tempDir.absolutePath), query = "renamed")
            )
            assertTrue(searchRes is ExplorerResult.Ok)
            assertTrue((searchRes as ExplorerResult.Ok).data.hits.any { it.entry.name == "renamed.txt" })

            val sizeRes = repo.folderSize(tempDir.absolutePath)
            assertTrue(sizeRes is ExplorerResult.Ok)
            assertEquals(1L, (sizeRes as ExplorerResult.Ok).data.files)
            assertTrue(sizeRes.data.bytes >= 27L)

            val delRes = repo.delete(renamedPath, useTrash = false)
            assertTrue(delRes is ExplorerResult.Ok)
            assertFalse(File(renamedPath).exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun fiveTabBottomBarExposesFilesDestination() = runComposeUiTest {
        var selectedTab = GlideTab.SEND
        setContent {
            CompositionLocalProvider(LocalDsColors provides DsLightColors) {
                QuickShareBottomBar(
                    activeTab = GlideTab.FILES,
                    stagedCount = 2,
                    peerCount = 1,
                    historyCount = 5,
                    onSelectTab = { selectedTab = it }
                )
            }
        }

        val tabMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        onNode(tabMatcher and hasText("Files"))
            .assertIsSelected()
        onNode(tabMatcher and hasText("Send")).assertIsDisplayed()
        onNode(tabMatcher and hasText("Receive")).assertIsDisplayed()
        onNode(tabMatcher and hasText("History")).assertIsDisplayed()
        onNode(tabMatcher and hasText("Settings")).assertIsDisplayed()
        onNode(tabMatcher and hasText("History")).performClick()
        assertEquals(GlideTab.HISTORY, selectedTab)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun filesExplorerTabRendersEntriesSelectionBarAndPermissionBanner() = runComposeUiTest {
        val sample = ExplorerEntry(
            name = "architecture-notes.pdf",
            path = "/Users/test/Downloads/architecture-notes.pdf",
            isDir = false,
            sizeBytes = 2048L,
            category = ExplorerCategory.DOCUMENTS
        )
        var sendTriggered = false
        var allFilesClicked = false
        setContent {
            CompositionLocalProvider(LocalDsColors provides DsLightColors) {
                FilesExplorerTab(
                    state = ExplorerUiState(
                        roots = listOf(
                            ExplorerRoot("downloads", "Downloads", "/Users/test/Downloads", "quick_access")
                        ),
                        currentPath = "/Users/test/Downloads",
                        activeRootId = "downloads",
                        entries = listOf(sample),
                        selectedPaths = setOf(sample.path),
                        permissionBannerMessage = "Grant storage access to browse folders directly."
                    ),
                    actions = ExplorerActions(
                        onSendToNearby = { if (it.singleOrNull()?.path == sample.path) sendTriggered = true },
                        onRequestAllFilesAccess = { allFilesClicked = true }
                    ),
                    windowClass = GlideWindowClass.COMPACT
                )
            }
        }

        onNodeWithText("Grant Access").performClick()
        assertTrue(allFilesClicked)
        onNodeWithText("Send").performClick()
        assertTrue(sendTriggered)
        onNodeWithContentDescription("Clear selection").assertIsDisplayed()
    }

    @Test
    fun pruneOverlappingRootsRemovesChildAndDuplicateRootsSafely() {
        assertEquals(
            listOf("/storage/emulated/0", "/storage/emulated/00", "/storage/1234-5678"),
            pruneOverlappingRoots(
                listOf(
                    "/storage/emulated/0/Download",
                    "/storage/emulated/0/Download/GlideDrop",
                    "/storage/emulated/0",
                    "/storage/emulated/00",
                    "/storage/1234-5678"
                )
            )
        )
        assertEquals(
            listOf("C:\\", "D:\\"),
            pruneOverlappingRoots(listOf("C:\\Users\\a\\Downloads", "C:\\", "D:\\"))
        )
    }

    @Test
    fun controllerAllRootsSearchPrunesRootsAndDeduplicatesHits() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val download = ExplorerRoot("download", "Download", "/storage/emulated/0/Download", "quick_access")
        val internal = ExplorerRoot("internal", "Internal Storage", "/storage/emulated/0", "storage")
        val sibling = ExplorerRoot("sd", "SD Card", "/storage/1234-5678", "volume")
        val apk = ExplorerEntry("app-release.apk", "/storage/emulated/0/Download/app-release.apk", isDir = false, sizeBytes = 100L)
        val repo = FakeExplorerRepository(
            roots = listOf(download, internal, sibling),
            tree = mapOf("/storage/emulated/0/Download" to listOf(apk))
        ).apply {
            duplicateHitsOnSearch = true
        }
        val controller = ExplorerController(
            repository = repo,
            scope = this,
            searchDebounceMs = 0L,
            ioDispatcher = dispatcher
        )
        controller.initialize("/storage/emulated/0/Download")
        advanceUntilIdle()
        controller.setSearchAllRoots(true)
        controller.updateSearchQuery("apk")
        advanceUntilIdle()

        assertEquals(
            listOf("/storage/emulated/0", "/storage/1234-5678"),
            repo.lastSearchRoots
        )
        val hits = controller.state.value.searchHits
        assertEquals(1, hits.size)
        assertEquals(apk.path, hits.single().entry.path)
        assertEquals(850, hits.single().score)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun filesExplorerTabDeduplicatesDuplicateSearchHitsAndSelectsCleanly() = runComposeUiTest {
        val entry = ExplorerEntry(
            name = "app-release.apk",
            path = "/storage/emulated/0/Download/app-release.apk",
            isDir = false,
            sizeBytes = 512L,
            category = ExplorerCategory.ARCHIVES
        )
        var selectedPath: String? = null
        setContent {
            CompositionLocalProvider(LocalDsColors provides DsLightColors) {
                FilesExplorerTab(
                    state = ExplorerUiState(
                        roots = listOf(
                            ExplorerRoot("internal", "Internal Storage", "/storage/emulated/0", "storage")
                        ),
                        currentPath = "/storage/emulated/0/Download",
                        searchQuery = "apk",
                        searchAllRoots = true,
                        searchHits = listOf(
                            ExplorerSearchHit(entry = entry, score = 800, matchIndices = listOf(12, 13, 14)),
                            ExplorerSearchHit(entry = entry, score = 850, matchIndices = listOf(12, 13, 14))
                        ),
                        selectedPaths = if (selectedPath != null) setOf(selectedPath!!) else emptySet()
                    ),
                    actions = ExplorerActions(
                        onToggleSelection = { path, _, _ -> selectedPath = path }
                    ),
                    windowClass = GlideWindowClass.COMPACT
                )
            }
        }

        onNodeWithContentDescription("Select app-release.apk").performClick()
        assertEquals(entry.path, selectedPath)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun compactSearchBarKeepsFocusAcrossFirstCharacterFromHome() = runComposeUiTest {
        var latestQuery = ""
        setContent {
            var state by remember {
                mutableStateOf(
                    ExplorerUiState(
                        roots = listOf(
                            ExplorerRoot("downloads", "Download", "/storage/emulated/0/Download", "quick_access")
                        ),
                        currentPath = "/storage/emulated/0/Download",
                        activeRootId = "downloads"
                    )
                )
            }
            CompositionLocalProvider(LocalDsColors provides DsLightColors) {
                FilesExplorerTab(
                    state = state,
                    actions = ExplorerActions(
                        onSearchQueryChange = { q ->
                            latestQuery = q
                            state = state.copy(searchQuery = q)
                        },
                        onClearSearch = {
                            latestQuery = ""
                            state = state.copy(searchQuery = "")
                        }
                    ),
                    windowClass = GlideWindowClass.COMPACT
                )
            }
        }

        val searchNode = onNodeWithContentDescription("Search files")
        searchNode.performClick()
        searchNode.assertIsFocused()
        searchNode.performTextInput("a")
        searchNode.assertIsFocused()
        searchNode.performTextInput("mit")
        searchNode.assertIsFocused()
        assertEquals("amit", latestQuery)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun compactSelectionBarUsesIconButtonsAndOverflowMenu() = runComposeUiTest {
        val sample = ExplorerEntry(
            name = "architecture-notes.pdf",
            path = "/Users/test/Downloads/architecture-notes.pdf",
            isDir = false,
            sizeBytes = 2048L,
            category = ExplorerCategory.DOCUMENTS
        )
        var queued = false
        var sharedLink = false
        var renameOpened = false
        setContent {
            CompositionLocalProvider(LocalDsColors provides DsLightColors) {
                FilesExplorerTab(
                    state = ExplorerUiState(
                        roots = listOf(
                            ExplorerRoot("downloads", "Downloads", "/Users/test/Downloads", "quick_access")
                        ),
                        currentPath = "/Users/test/Downloads",
                        activeRootId = "downloads",
                        entries = listOf(sample),
                        selectedPaths = setOf(sample.path)
                    ),
                    actions = ExplorerActions(
                        onAddToQueue = { queued = true },
                        onShareViaLink = { sharedLink = true },
                        onOpenRenameDialog = { renameOpened = true }
                    ),
                    windowClass = GlideWindowClass.COMPACT
                )
            }
        }

        onNodeWithText("1").assertIsDisplayed()
        onNodeWithContentDescription("1 selected").assertIsDisplayed()
        onNodeWithText("Send").assertIsDisplayed()
        onNodeWithContentDescription("Add to Queue").assertIsDisplayed().performClick()
        assertTrue(queued)
        onNodeWithContentDescription("Share via Link / QR").assertIsDisplayed().performClick()
        assertTrue(sharedLink)
        onNodeWithContentDescription("More selection actions").assertIsDisplayed().performClick()
        onNodeWithText("Rename").assertIsDisplayed().performClick()
        assertTrue(renameOpened)
        onNodeWithContentDescription("Clear selection").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun searchScopePillAndGridCheckboxExposeToggleableSemantics() = runComposeUiTest {
        val sample = ExplorerEntry(
            name = "photo.jpg",
            path = "/Users/test/Downloads/photo.jpg",
            isDir = false,
            sizeBytes = 1024L,
            category = ExplorerCategory.IMAGES
        )
        setContent {
            CompositionLocalProvider(LocalDsColors provides DsLightColors) {
                FilesExplorerTab(
                    state = ExplorerUiState(
                        roots = listOf(
                            ExplorerRoot("downloads", "Downloads", "/Users/test/Downloads", "quick_access")
                        ),
                        currentPath = "/Users/test/Downloads",
                        activeRootId = "downloads",
                        searchQuery = "photo",
                        searchAllRoots = true,
                        searchHits = listOf(
                            ExplorerSearchHit(entry = sample, score = 800, matchIndices = listOf(0, 1, 2, 3, 4))
                        ),
                        viewMode = ExplorerViewMode.GRID,
                        entries = listOf(sample),
                        selectedPaths = setOf(sample.path)
                    ),
                    actions = ExplorerActions(),
                    windowClass = GlideWindowClass.COMPACT
                )
            }
        }

        val scopePill = onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch) and hasText("All roots")
        )
        scopePill.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
        )

        val gridCheckbox = onNodeWithContentDescription("Select photo.jpg")
        gridCheckbox.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        )
        gridCheckbox.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
        )
    }
}
