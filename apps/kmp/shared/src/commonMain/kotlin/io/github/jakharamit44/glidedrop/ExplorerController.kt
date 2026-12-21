package io.github.jakharamit44.glidedrop

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared state controller driving `FilesExplorerTab` across Desktop and Android.
 * Handles debounced streaming search with immediate cancellation, directory navigation
 * with back/forward history, multi-selection (including shift-range), details + streaming
 * folder size calculation, and validated create/rename/delete mutations.
 */
class ExplorerController(
    private val repository: ExplorerRepository,
    private val scope: CoroutineScope,
    private val searchDebounceMs: Long = 260L,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxHistoryDepth: Int = 64,
    private val maxSearchUiHits: Int = 2000
) {
    private val _state = MutableStateFlow(
        ExplorerUiState(canUseTrash = repository.supportsTrash)
    )
    val state: StateFlow<ExplorerUiState> = _state.asStateFlow()

    private var listJob: Job? = null
    private var searchJob: Job? = null
    private var activeSearchCancel: ExplorerCancelToken? = null
    private var detailsJob: Job? = null
    private var folderSizeJob: Job? = null
    private var activeFolderSizeCancel: ExplorerCancelToken? = null
    private var initialized = false
    private var listSeq = 0L
    private var searchSeq = 0L

    fun initialize(initialPath: String? = null) {
        if (initialized && _state.value.roots.isNotEmpty() && _state.value.currentPath.isNotBlank()) {
            return
        }
        initialized = true
        scope.launch {
            _state.update { it.copy(isLoading = true, errorMessage = null, errorCode = null) }
            val result = withContext(ioDispatcher) { repository.getRoots() }
            when (result) {
                is ExplorerResult.Ok -> {
                    val roots = result.data
                    val targetRoot = roots.firstOrNull { root ->
                        initialPath != null && root.path == initialPath
                    } ?: roots.firstOrNull { it.available && it.id == "downloads" }
                        ?: roots.firstOrNull { it.available && it.id == "home" }
                        ?: roots.firstOrNull { it.available }
                        ?: roots.firstOrNull()
                    val targetPath = initialPath?.takeIf { it.isNotBlank() } ?: targetRoot?.path.orEmpty()
                    _state.update {
                        it.copy(
                            roots = roots,
                            activeRootId = targetRoot?.id,
                            canUseTrash = repository.supportsTrash,
                            isLoading = targetPath.isNotBlank(),
                            permissionBannerMessage = if (targetRoot?.permissionRequired == true && !targetRoot.available) {
                                "Grant storage access to browse folders directly."
                            } else {
                                it.permissionBannerMessage
                            }
                        )
                    }
                    if (targetPath.isNotBlank()) {
                        loadDirectory(targetPath, pushHistory = false)
                    }
                }
                is ExplorerResult.Err -> {
                    _state.update {
                        it.copy(
                            isLoading = false,
                            errorCode = result.code,
                            errorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun setPermissionBannerMessage(message: String?) {
        _state.update { it.copy(permissionBannerMessage = message) }
    }

    fun refreshRoots(navigateIfEmpty: Boolean = false) {
        scope.launch {
            val result = withContext(ioDispatcher) { repository.getRoots() }
            if (result is ExplorerResult.Ok) {
                val roots = result.data
                var targetToOpen: String? = null
                _state.update { st ->
                    val currentValid = st.currentPath.isNotBlank()
                    val matchedRoot = if (currentValid) findBestRoot(st.currentPath, roots) else null
                    val fallback = roots.firstOrNull { it.available && it.id == "downloads" }
                        ?: roots.firstOrNull { it.available && it.id == "home" }
                        ?: roots.firstOrNull { it.available }
                    if (!currentValid && navigateIfEmpty && fallback != null) {
                        targetToOpen = fallback.path
                    }
                    st.copy(
                        roots = roots,
                        activeRootId = matchedRoot?.id ?: st.activeRootId ?: fallback?.id
                    )
                }
                targetToOpen?.let { loadDirectory(it, pushHistory = false) }
            }
        }
    }

    fun refresh() {
        val st = _state.value
        if (st.isSearchActive) {
            triggerSearch(st.searchQuery, immediate = true)
        } else if (st.currentPath.isNotBlank()) {
            loadDirectory(st.currentPath, pushHistory = false)
        } else {
            refreshRoots(navigateIfEmpty = true)
        }
    }

    fun selectRoot(root: ExplorerRoot) {
        clearSearchInternal()
        _state.update { it.copy(activeRootId = root.id) }
        if (root.path.isNotBlank()) {
            openDirectory(root.path, pushHistory = true)
        }
    }

    fun openDirectory(path: String, pushHistory: Boolean = true) {
        if (path.isBlank()) return
        if (_state.value.isSearchActive) {
            clearSearchInternal()
        }
        loadDirectory(path, pushHistory = pushHistory)
    }

    fun navigateUp() {
        val parent = _state.value.parentPath ?: return
        openDirectory(parent, pushHistory = true)
    }

    fun navigateBack() {
        val st = _state.value
        val prev = st.historyBack.lastOrNull() ?: return
        val newBack = st.historyBack.dropLast(1)
        val newForward = (st.historyForward + st.currentPath).filter { it.isNotBlank() }.takeLast(maxHistoryDepth)
        clearSearchInternal()
        _state.update { it.copy(historyBack = newBack, historyForward = newForward) }
        loadDirectory(prev, pushHistory = false)
    }

    fun navigateForward() {
        val st = _state.value
        val next = st.historyForward.lastOrNull() ?: return
        val newForward = st.historyForward.dropLast(1)
        val newBack = (st.historyBack + st.currentPath).filter { it.isNotBlank() }.takeLast(maxHistoryDepth)
        clearSearchInternal()
        _state.update { it.copy(historyBack = newBack, historyForward = newForward) }
        loadDirectory(next, pushHistory = false)
    }

    fun setCategory(category: ExplorerCategory) {
        val st = _state.value
        if (st.category == category) return
        _state.update { it.copy(category = category, selectedPaths = emptySet(), lastSelectedPath = null) }
        if (st.isSearchActive) {
            triggerSearch(st.searchQuery, immediate = true)
        } else if (st.currentPath.isNotBlank()) {
            loadDirectory(st.currentPath, pushHistory = false)
        }
    }

    fun setSort(field: ExplorerSortField, order: ExplorerSortOrder? = null) {
        val st = _state.value
        val nextOrder = order ?: if (st.sortBy == field) {
            if (st.sortOrder == ExplorerSortOrder.ASC) ExplorerSortOrder.DESC else ExplorerSortOrder.ASC
        } else {
            if (field == ExplorerSortField.MODIFIED || field == ExplorerSortField.SIZE) {
                ExplorerSortOrder.DESC
            } else {
                ExplorerSortOrder.ASC
            }
        }
        _state.update { it.copy(sortBy = field, sortOrder = nextOrder) }
        if (!st.isSearchActive && st.currentPath.isNotBlank()) {
            loadDirectory(st.currentPath, pushHistory = false)
        }
    }

    fun toggleShowHidden() {
        val st = _state.value
        _state.update { it.copy(showHidden = !st.showHidden, selectedPaths = emptySet(), lastSelectedPath = null) }
        if (st.isSearchActive) {
            triggerSearch(_state.value.searchQuery, immediate = true)
        } else if (st.currentPath.isNotBlank()) {
            loadDirectory(st.currentPath, pushHistory = false)
        }
    }

    fun setViewMode(mode: ExplorerViewMode) {
        _state.update { it.copy(viewMode = mode) }
    }

    fun setSearchAllRoots(allRoots: Boolean) {
        val st = _state.value
        if (st.searchAllRoots == allRoots) return
        _state.update { it.copy(searchAllRoots = allRoots) }
        if (st.isSearchActive) {
            triggerSearch(st.searchQuery, immediate = true)
        }
    }

    fun updateSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query, selectedPaths = emptySet(), lastSelectedPath = null) }
        if (query.isBlank()) {
            cancelSearch()
            _state.update {
                it.copy(
                    isSearching = false,
                    searchHits = emptyList(),
                    searchScanned = 0L,
                    searchTruncated = false,
                    searchElapsedMs = null
                )
            }
            return
        }
        triggerSearch(query, immediate = false)
    }

    fun clearSearch() {
        clearSearchInternal()
    }

    fun requestSearchFocus() {
        _state.update { it.copy(searchFocusRequestNonce = it.searchFocusRequestNonce + 1) }
    }

    fun toggleSelection(path: String, rangeSelect: Boolean = false, multiSelect: Boolean = true) {
        _state.update { st ->
            val orderedPaths = st.displayEntries.map { it.path }
            if (rangeSelect && st.lastSelectedPath != null) {
                val anchorIdx = orderedPaths.indexOf(st.lastSelectedPath)
                val targetIdx = orderedPaths.indexOf(path)
                if (anchorIdx >= 0 && targetIdx >= 0) {
                    val start = minOf(anchorIdx, targetIdx)
                    val end = maxOf(anchorIdx, targetIdx)
                    val slice = orderedPaths.subList(start, end + 1).toSet()
                    val merged = if (multiSelect) st.selectedPaths + slice else slice
                    return@update st.copy(
                        selectedPaths = merged,
                        lastSelectedPath = path,
                        focusedPath = path
                    )
                }
            }
            val next = if (multiSelect) {
                if (path in st.selectedPaths) st.selectedPaths - path else st.selectedPaths + path
            } else {
                if (st.selectedPaths == setOf(path)) emptySet() else setOf(path)
            }
            st.copy(
                selectedPaths = next,
                lastSelectedPath = path,
                focusedPath = path
            )
        }
    }

    fun setSingleSelection(path: String) {
        _state.update {
            it.copy(
                selectedPaths = setOf(path),
                lastSelectedPath = path,
                focusedPath = path
            )
        }
    }

    fun selectAll() {
        _state.update { st ->
            val allPaths = st.displayEntries.mapTo(LinkedHashSet()) { it.path }
            st.copy(
                selectedPaths = allPaths,
                lastSelectedPath = allPaths.lastOrNull()
            )
        }
    }

    fun clearSelection() {
        _state.update { it.copy(selectedPaths = emptySet(), lastSelectedPath = null) }
    }

    fun setFocusedPath(path: String?) {
        _state.update { it.copy(focusedPath = path) }
    }

    fun openDetails(entry: ExplorerEntry) {
        detailsJob?.cancel()
        cancelFolderSize()
        _state.update {
            it.copy(
                details = ExplorerDetails(entry = entry),
                detailsLoading = true,
                detailsError = null,
                folderSizeProgress = if (entry.isDir) {
                    ExplorerDirSizeProgress(path = entry.path, bytes = 0L, files = 0L, dirs = 0L, done = false)
                } else {
                    null
                }
            )
        }
        detailsJob = scope.launch {
            val res = withContext(ioDispatcher) { repository.fileDetails(entry.path) }
            when (res) {
                is ExplorerResult.Ok -> {
                    _state.update { it.copy(details = res.data, detailsLoading = false, detailsError = null) }
                }
                is ExplorerResult.Err -> {
                    _state.update { it.copy(detailsLoading = false, detailsError = res.message) }
                }
            }
        }
        if (entry.isDir) {
            folderSizeJob = scope.launch {
                val res = withContext(ioDispatcher) {
                    repository.folderSize(
                        path = entry.path,
                        onCancelToken = { token -> activeFolderSizeCancel = token },
                        onProgress = { bytes, files, dirs ->
                            _state.update { st ->
                                if (st.details?.entry?.path == entry.path) {
                                    st.copy(
                                        folderSizeProgress = ExplorerDirSizeProgress(
                                            path = entry.path,
                                            bytes = bytes,
                                            files = files,
                                            dirs = dirs,
                                            done = false
                                        )
                                    )
                                } else {
                                    st
                                }
                            }
                        }
                    )
                }
                activeFolderSizeCancel = null
                if (res is ExplorerResult.Ok) {
                    _state.update { st ->
                        if (st.details?.entry?.path == entry.path) {
                            st.copy(folderSizeProgress = res.data.copy(done = true))
                        } else {
                            st
                        }
                    }
                }
            }
        }
    }

    fun closeDetails() {
        detailsJob?.cancel()
        detailsJob = null
        cancelFolderSize()
        _state.update {
            it.copy(
                details = null,
                detailsLoading = false,
                detailsError = null,
                folderSizeProgress = null
            )
        }
    }

    fun openNewFolderDialog() {
        _state.update { it.copy(showNewFolderDialog = true, mutationError = null) }
    }

    fun dismissNewFolderDialog() {
        _state.update { it.copy(showNewFolderDialog = false, mutationError = null) }
    }

    fun createFolder(
        rawName: String,
        onSuccess: ((ExplorerEntry) -> Unit)? = null,
        onError: ((String) -> Unit)? = null
    ) {
        val name = rawName.trim()
        val parent = _state.value.currentPath
        if (name.isEmpty() || parent.isBlank()) {
            val msg = "Enter a folder name"
            _state.update { it.copy(mutationError = msg) }
            onError?.invoke(msg)
            return
        }
        val targetPath = repository.joinPath(parent, name)
        _state.update { it.copy(mutationInProgress = true, mutationError = null) }
        scope.launch {
            val res = withContext(ioDispatcher) { repository.mkdir(targetPath) }
            when (res) {
                is ExplorerResult.Ok -> {
                    _state.update {
                        it.copy(
                            mutationInProgress = false,
                            showNewFolderDialog = false,
                            mutationError = null,
                            selectedPaths = setOf(res.data.path),
                            lastSelectedPath = res.data.path
                        )
                    }
                    refresh()
                    onSuccess?.invoke(res.data)
                }
                is ExplorerResult.Err -> {
                    _state.update { it.copy(mutationInProgress = false, mutationError = res.message) }
                    onError?.invoke(res.message)
                }
            }
        }
    }

    fun openRenameDialog(entry: ExplorerEntry) {
        _state.update { it.copy(renameTarget = entry, mutationError = null) }
    }

    fun dismissRenameDialog() {
        _state.update { it.copy(renameTarget = null, mutationError = null) }
    }

    fun renameEntry(
        entry: ExplorerEntry,
        rawNewName: String,
        onSuccess: ((ExplorerEntry) -> Unit)? = null,
        onError: ((String) -> Unit)? = null
    ) {
        val newName = rawNewName.trim()
        if (newName.isEmpty() || newName == entry.name) {
            dismissRenameDialog()
            return
        }
        val parent = repository.parentOf(entry.path) ?: _state.value.currentPath
        val destPath = repository.joinPath(parent, newName)
        _state.update { it.copy(mutationInProgress = true, mutationError = null) }
        scope.launch {
            val res = withContext(ioDispatcher) {
                repository.rename(entry.path, destPath, overwrite = false)
            }
            when (res) {
                is ExplorerResult.Ok -> {
                    _state.update { st ->
                        val nextSelected = if (entry.path in st.selectedPaths) {
                            (st.selectedPaths - entry.path) + res.data.path
                        } else {
                            st.selectedPaths
                        }
                        st.copy(
                            mutationInProgress = false,
                            renameTarget = null,
                            mutationError = null,
                            selectedPaths = nextSelected,
                            lastSelectedPath = res.data.path,
                            details = st.details?.takeIf { it.entry.path == entry.path }?.copy(entry = res.data)
                                ?: st.details
                        )
                    }
                    refresh()
                    onSuccess?.invoke(res.data)
                }
                is ExplorerResult.Err -> {
                    _state.update { it.copy(mutationInProgress = false, mutationError = res.message) }
                    onError?.invoke(res.message)
                }
            }
        }
    }

    fun openDeleteDialog(targets: List<ExplorerEntry>) {
        if (targets.isEmpty()) return
        _state.update { it.copy(deleteTargets = targets, mutationError = null) }
    }

    fun dismissDeleteDialog() {
        _state.update { it.copy(deleteTargets = emptyList(), mutationError = null) }
    }

    fun confirmDelete(
        useTrash: Boolean = repository.supportsTrash,
        onComplete: ((deletedCount: Int, errorMessage: String?) -> Unit)? = null
    ) {
        val targets = _state.value.deleteTargets
        if (targets.isEmpty()) return
        _state.update { it.copy(mutationInProgress = true, mutationError = null) }
        scope.launch {
            var deletedCount = 0
            var firstError: String? = null
            val deletedPaths = HashSet<String>()
            withContext(ioDispatcher) {
                for (entry in targets) {
                    when (val res = repository.delete(entry.path, useTrash = useTrash)) {
                        is ExplorerResult.Ok -> {
                            deletedCount++
                            deletedPaths.add(entry.path)
                        }
                        is ExplorerResult.Err -> {
                            if (firstError == null) {
                                firstError = "${entry.name}: ${res.message}"
                            }
                        }
                    }
                }
            }
            _state.update { st ->
                val remainingSelection = st.selectedPaths - deletedPaths
                st.copy(
                    mutationInProgress = false,
                    deleteTargets = if (firstError != null && deletedCount == 0) st.deleteTargets else emptyList(),
                    mutationError = firstError,
                    selectedPaths = remainingSelection,
                    lastSelectedPath = st.lastSelectedPath?.takeIf { it in remainingSelection },
                    details = st.details?.takeUnless { it.entry.path in deletedPaths }
                )
            }
            if (deletedCount > 0) {
                refresh()
            }
            onComplete?.invoke(deletedCount, firstError)
        }
    }

    fun close() {
        listJob?.cancel()
        cancelSearch()
        detailsJob?.cancel()
        cancelFolderSize()
    }

    private fun loadDirectory(path: String, pushHistory: Boolean) {
        listJob?.cancel()
        val seq = ++listSeq
        val prevState = _state.value
        val nextHistoryBack = if (pushHistory && prevState.currentPath.isNotBlank() && prevState.currentPath != path) {
            (prevState.historyBack + prevState.currentPath).takeLast(maxHistoryDepth)
        } else {
            prevState.historyBack
        }
        val nextHistoryForward = if (pushHistory) emptyList() else prevState.historyForward
        val matchedRoot = findBestRoot(path, prevState.roots)
        _state.update {
            it.copy(
                currentPath = path,
                activeRootId = matchedRoot?.id ?: it.activeRootId,
                historyBack = nextHistoryBack,
                historyForward = nextHistoryForward,
                isLoading = true,
                errorMessage = null,
                errorCode = null,
                selectedPaths = emptySet(),
                lastSelectedPath = null
            )
        }
        listJob = scope.launch {
            val st = _state.value
            val req = ExplorerListRequest(
                path = path,
                showHidden = st.showHidden,
                category = st.category,
                sortBy = st.sortBy,
                sortOrder = st.sortOrder
            )
            val res = withContext(ioDispatcher) { repository.listDir(req) }
            if (seq != listSeq) return@launch
            when (res) {
                is ExplorerResult.Ok -> {
                    val data = res.data
                    _state.update {
                        it.copy(
                            currentPath = data.path,
                            parentPath = data.parentPath,
                            entries = data.entries.distinctBy { it.path },
                            totalCount = data.totalCount,
                            truncated = data.truncated,
                            skippedUnreadable = data.skippedUnreadable,
                            isLoading = false,
                            errorMessage = null,
                            errorCode = null,
                            activeRootId = findBestRoot(data.path, it.roots)?.id ?: it.activeRootId
                        )
                    }
                }
                is ExplorerResult.Err -> {
                    _state.update {
                        it.copy(
                            isLoading = false,
                            entries = emptyList(),
                            totalCount = 0,
                            truncated = false,
                            errorCode = res.code,
                            errorMessage = res.message
                        )
                    }
                }
            }
        }
    }

    private fun triggerSearch(rawQuery: String, immediate: Boolean) {
        cancelSearch()
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            _state.update {
                it.copy(isSearching = false, searchHits = emptyList(), searchScanned = 0L, searchTruncated = false)
            }
            return
        }
        val seq = ++searchSeq
        _state.update {
            it.copy(
                isSearching = true,
                searchHits = emptyList(),
                searchScanned = 0L,
                searchTruncated = false,
                searchElapsedMs = null,
                errorMessage = null,
                errorCode = null
            )
        }
        searchJob = scope.launch {
            try {
                if (!immediate && searchDebounceMs > 0L) {
                    delay(searchDebounceMs)
                }
                val st = _state.value
                if (seq != searchSeq) return@launch
                val searchRoots = if (st.searchAllRoots) {
                    pruneOverlappingRoots(
                        st.roots.filter { it.available && it.path.isNotBlank() }
                            .filter { it.kind == "drive" || it.kind == "volume" || it.kind == "quick_access" || it.kind == "storage" }
                            .map { it.path }
                    ).ifEmpty { listOfNotNull(st.currentPath.takeIf { it.isNotBlank() }) }
                } else {
                    listOfNotNull(st.currentPath.takeIf { it.isNotBlank() })
                }
                if (searchRoots.isEmpty()) {
                    _state.update { it.copy(isSearching = false) }
                    return@launch
                }
                val req = ExplorerSearchRequest(
                    roots = searchRoots,
                    query = query,
                    showHidden = st.showHidden,
                    category = st.category,
                    maxResults = maxSearchUiHits
                )
                val res = withContext(ioDispatcher) {
                    repository.search(
                        request = req,
                        onCancelToken = { token ->
                            if (seq == searchSeq) {
                                activeSearchCancel = token
                            } else {
                                token.cancel()
                            }
                        },
                        onBatch = { batch, scanned ->
                            if (seq == searchSeq) {
                                _state.update { current ->
                                    if (seq != searchSeq) {
                                        current
                                    } else if (batch.isEmpty()) {
                                        current.copy(searchScanned = scanned)
                                    } else {
                                        current.copy(
                                            searchHits = mergeUniqueSearchHits(
                                                current.searchHits,
                                                batch,
                                                maxSearchUiHits
                                            ),
                                            searchScanned = scanned
                                        )
                                    }
                                }
                            }
                        }
                    )
                }
                if (seq != searchSeq) return@launch
                activeSearchCancel = null
                when (res) {
                    is ExplorerResult.Ok -> {
                        val summary = res.data
                        if (!summary.cancelled) {
                            _state.update {
                                it.copy(
                                    isSearching = false,
                                    searchHits = mergeUniqueSearchHits(emptyList(), summary.hits, maxSearchUiHits),
                                    searchScanned = summary.scanned,
                                    searchTruncated = summary.truncated,
                                    searchElapsedMs = summary.elapsedMs
                                )
                            }
                        } else {
                            _state.update { it.copy(isSearching = false) }
                        }
                    }
                    is ExplorerResult.Err -> {
                        if (res.code != "cancelled") {
                            _state.update {
                                it.copy(
                                    isSearching = false,
                                    errorCode = res.code,
                                    errorMessage = res.message
                                )
                            }
                        } else {
                            _state.update { it.copy(isSearching = false) }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    private fun clearSearchInternal() {
        cancelSearch()
        _state.update {
            it.copy(
                searchQuery = "",
                isSearching = false,
                searchHits = emptyList(),
                searchScanned = 0L,
                searchTruncated = false,
                searchElapsedMs = null,
                selectedPaths = emptySet(),
                lastSelectedPath = null
            )
        }
    }

    private fun cancelSearch() {
        searchSeq++
        activeSearchCancel?.cancel()
        activeSearchCancel = null
        searchJob?.cancel()
        searchJob = null
    }

    private fun cancelFolderSize() {
        activeFolderSizeCancel?.cancel()
        activeFolderSizeCancel = null
        folderSizeJob?.cancel()
        folderSizeJob = null
    }

    private fun findBestRoot(path: String, roots: List<ExplorerRoot>): ExplorerRoot? {
        val norm = path.replace('\\', '/').trimEnd('/')
        return roots
            .filter { it.path.isNotBlank() }
            .sortedByDescending { it.path.replace('\\', '/').trimEnd('/').length }
            .firstOrNull { root ->
                val nr = root.path.replace('\\', '/').trimEnd('/')
                if (nr.isEmpty()) norm.startsWith("/") || norm.isEmpty()
                else norm == nr || norm.startsWith("$nr/")
            }
    }
}

private fun normalizeRootForPrefixCheck(raw: String): String {
    var s = raw.trim().replace('\\', '/')
    val isWinDrive = s.length >= 2 && s[0].isLetter() && s[1] == ':'
    while (s.length > 1 && s.endsWith('/') && !(isWinDrive && s.length == 3)) {
        s = s.dropLast(1)
    }
    return if (isWinDrive) s.lowercase() else s
}

internal fun pruneOverlappingRoots(paths: List<String>): List<String> {
    val entries = paths
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .mapIndexed { idx, original -> Triple(idx, original, normalizeRootForPrefixCheck(original)) }
    val kept = ArrayList<Triple<Int, String, String>>()
    for (candidate in entries.sortedBy { it.third.length }) {
        val norm = candidate.third
        val covered = kept.any { (_, _, anc) ->
            norm == anc ||
                (anc == "/" && norm.startsWith("/")) ||
                (anc.endsWith("/") && norm.startsWith(anc)) ||
                norm.startsWith("$anc/")
        }
        if (!covered) {
            kept.add(candidate)
        }
    }
    return kept.sortedBy { it.first }.map { it.second }
}

private fun mergeUniqueSearchHits(
    existing: List<ExplorerSearchHit>,
    incoming: List<ExplorerSearchHit>,
    limit: Int
): List<ExplorerSearchHit> {
    val byPath = LinkedHashMap<String, ExplorerSearchHit>(existing.size + incoming.size)
    for (hit in existing) {
        val prev = byPath[hit.entry.path]
        if (prev == null || hit.score > prev.score) {
            byPath[hit.entry.path] = hit
        }
    }
    for (hit in incoming) {
        val prev = byPath[hit.entry.path]
        if (prev == null || hit.score > prev.score) {
            byPath[hit.entry.path] = hit
        }
    }
    return byPath.values
        .sortedByDescending { it.score }
        .take(limit)
}
