package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.Immutable

/**
 * Canonical 5-tab destination indices across shared KMP UI (Desktop & Android).
 */
object GlideTab {
    const val SEND = 0
    const val FILES = 1
    const val RECEIVE = 2
    const val HISTORY = 3
    const val SETTINGS = 4
    const val COUNT = 5
}

enum class ExplorerCategory(val wire: String, val label: String) {
    ALL("all", "All"),
    IMAGES("images", "Images"),
    VIDEOS("videos", "Videos"),
    DOCUMENTS("documents", "Docs"),
    AUDIO("audio", "Audio"),
    ARCHIVES("archives", "Archives"),
    FOLDERS("folders", "Folders");

    companion object {
        fun fromWire(raw: String?): ExplorerCategory =
            entries.firstOrNull { it.wire.equals(raw, ignoreCase = true) } ?: ALL
    }
}

enum class ExplorerSortField(val wire: String, val label: String) {
    NAME("name", "Name"),
    SIZE("size", "Size"),
    MODIFIED("modified", "Modified"),
    TYPE("type", "Type")
}

enum class ExplorerSortOrder(val wire: String) {
    ASC("asc"),
    DESC("desc")
}

enum class ExplorerViewMode {
    LIST,
    GRID
}

@Immutable
data class ExplorerRoot(
    val id: String,
    val label: String,
    val path: String,
    val kind: String,
    val totalBytes: Long? = null,
    val freeBytes: Long? = null,
    val permissionRequired: Boolean = false,
    val available: Boolean = true
)

@Immutable
data class ExplorerEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val isSymlink: Boolean = false,
    val isHidden: Boolean = false,
    val sizeBytes: Long = 0L,
    val modifiedMs: Long? = null,
    val extension: String = "",
    val category: ExplorerCategory = ExplorerCategory.ALL,
    val readonly: Boolean = false
)

@Immutable
data class ExplorerListRequest(
    val path: String,
    val showHidden: Boolean = false,
    val category: ExplorerCategory = ExplorerCategory.ALL,
    val extensions: List<String> = emptyList(),
    val sortBy: ExplorerSortField = ExplorerSortField.NAME,
    val sortOrder: ExplorerSortOrder = ExplorerSortOrder.ASC,
    val dirsFirst: Boolean = true,
    val offset: Int = 0,
    val limit: Int = 500
)

@Immutable
data class ExplorerListResponse(
    val path: String,
    val parentPath: String?,
    val entries: List<ExplorerEntry>,
    val totalCount: Int,
    val offset: Int = 0,
    val limit: Int = 500,
    val truncated: Boolean = false,
    val skippedUnreadable: Int = 0
)

@Immutable
data class ExplorerSearchRequest(
    val roots: List<String>,
    val query: String,
    val showHidden: Boolean = false,
    val category: ExplorerCategory = ExplorerCategory.ALL,
    val extensions: List<String> = emptyList(),
    val maxResults: Int = 2000,
    val maxDepth: Int = 64,
    val followSymlinks: Boolean = false
)

@Immutable
data class ExplorerSearchHit(
    val entry: ExplorerEntry,
    val score: Int,
    val matchIndices: List<Int> = emptyList()
)

@Immutable
data class ExplorerSearchSummary(
    val hits: List<ExplorerSearchHit>,
    val totalHits: Int,
    val scanned: Long,
    val skippedUnreadable: Long,
    val elapsedMs: Long,
    val truncated: Boolean,
    val cancelled: Boolean
)

@Immutable
data class ExplorerDetails(
    val entry: ExplorerEntry,
    val canonicalPath: String? = null,
    val symlinkTarget: String? = null,
    val createdMs: Long? = null,
    val accessedMs: Long? = null,
    val itemCount: Long? = null,
    val permissionsMode: Int? = null,
    val mimeHint: String = "application/octet-stream"
)

@Immutable
data class ExplorerDirSizeProgress(
    val path: String,
    val bytes: Long,
    val files: Long,
    val dirs: Long,
    val done: Boolean = false,
    val skippedUnreadable: Long = 0L,
    val elapsedMs: Long = 0L,
    val cancelled: Boolean = false
)

@Immutable
data class ExplorerDeleteResult(
    val path: String,
    val trashed: Boolean,
    val trashPath: String? = null
)

sealed class ExplorerResult<out T> {
    data class Ok<T>(val data: T) : ExplorerResult<T>()
    data class Err(val code: String, val message: String) : ExplorerResult<Nothing>()

    fun getOrNull(): T? = (this as? Ok)?.data
}

interface ExplorerCancelToken {
    fun cancel()
}

interface ExplorerRepository {
    val supportsTrash: Boolean get() = false

    suspend fun getRoots(): ExplorerResult<List<ExplorerRoot>>

    suspend fun listDir(request: ExplorerListRequest): ExplorerResult<ExplorerListResponse>

    suspend fun search(
        request: ExplorerSearchRequest,
        onCancelToken: (ExplorerCancelToken) -> Unit = {},
        onBatch: (hits: List<ExplorerSearchHit>, scanned: Long) -> Unit = { _, _ -> }
    ): ExplorerResult<ExplorerSearchSummary>

    suspend fun fileDetails(path: String): ExplorerResult<ExplorerDetails>

    suspend fun folderSize(
        path: String,
        onCancelToken: (ExplorerCancelToken) -> Unit = {},
        onProgress: (bytes: Long, files: Long, dirs: Long) -> Unit = { _, _, _ -> }
    ): ExplorerResult<ExplorerDirSizeProgress>

    suspend fun mkdir(path: String): ExplorerResult<ExplorerEntry>

    suspend fun rename(
        fromPath: String,
        toPath: String,
        overwrite: Boolean = false
    ): ExplorerResult<ExplorerEntry>

    suspend fun delete(
        path: String,
        useTrash: Boolean = supportsTrash
    ): ExplorerResult<ExplorerDeleteResult>

    fun joinPath(parent: String, childName: String): String {
        val sep = if (parent.contains('\\') && !parent.contains('/')) "\\" else "/"
        val cleanParent = parent.trimEnd('/', '\\')
        val cleanChild = childName.trimStart('/', '\\')
        return if (cleanParent.isEmpty()) "$sep$cleanChild" else "$cleanParent$sep$cleanChild"
    }

    fun parentOf(path: String): String? {
        val sep = if (path.contains('\\') && !path.contains('/')) '\\' else '/'
        val trimmed = path.trimEnd('/', '\\')
        if (trimmed.isEmpty()) return null
        if (trimmed.length == 2 && trimmed[1] == ':') return null
        val idx = trimmed.lastIndexOf(sep)
        return when {
            idx < 0 -> null
            idx == 0 -> "/"
            idx == 2 && trimmed[1] == ':' -> "${trimmed.substring(0, 2)}$sep"
            else -> trimmed.substring(0, idx)
        }
    }

    fun displayNameOf(path: String): String {
        val trimmed = path.trimEnd('/', '\\')
        if (trimmed.isEmpty()) return "/"
        val slash = trimmed.lastIndexOf('/')
        val backslash = trimmed.lastIndexOf('\\')
        val idx = maxOf(slash, backslash)
        return if (idx >= 0 && idx < trimmed.lastIndex) trimmed.substring(idx + 1) else trimmed
    }
}

@Immutable
data class ExplorerBreadcrumbSegment(
    val label: String,
    val path: String
)

fun buildExplorerBreadcrumbs(
    path: String,
    roots: List<ExplorerRoot>
): List<ExplorerBreadcrumbSegment> {
    if (path.isBlank()) return emptyList()
    val normPath = path.replace('\\', '/').trimEnd('/')
    val matchingRoot = roots
        .filter { it.path.isNotBlank() }
        .sortedByDescending { it.path.replace('\\', '/').trimEnd('/').length }
        .firstOrNull { root ->
            val nr = root.path.replace('\\', '/').trimEnd('/')
            if (nr.isEmpty()) normPath.startsWith("/") || normPath.isEmpty()
            else normPath == nr || normPath.startsWith("$nr/")
        }

    val segments = ArrayList<ExplorerBreadcrumbSegment>()
    val sep = if (path.contains('\\') && !path.contains('/')) "\\" else "/"
    if (matchingRoot != null) {
        val rootClean = matchingRoot.path.trimEnd('/', '\\')
        val rootNorm = rootClean.replace('\\', '/')
        segments.add(ExplorerBreadcrumbSegment(matchingRoot.label, matchingRoot.path))
        val rel = if (rootNorm.isEmpty()) {
            normPath.trimStart('/')
        } else {
            normPath.removePrefix(rootNorm).trimStart('/')
        }
        if (rel.isNotEmpty()) {
            var acc = rootClean
            for (part in rel.split('/')) {
                if (part.isEmpty()) continue
                acc = if (acc.isEmpty()) "$sep$part" else "$acc$sep$part"
                segments.add(ExplorerBreadcrumbSegment(part, acc))
            }
        }
        return segments
    }

    val parts = normPath.split('/').filter { it.isNotEmpty() }
    if (normPath.startsWith("/") || normPath.isEmpty()) {
        segments.add(ExplorerBreadcrumbSegment("/", "/"))
        var acc = ""
        for (part in parts) {
            acc = "$acc/$part"
            segments.add(ExplorerBreadcrumbSegment(part, acc))
        }
    } else if (parts.isNotEmpty()) {
        var acc = ""
        for ((index, part) in parts.withIndex()) {
            acc = if (index == 0) {
                if (part.length == 2 && part[1] == ':') "$part$sep" else part
            } else {
                val base = acc.trimEnd('/', '\\')
                "$base$sep$part"
            }
            segments.add(ExplorerBreadcrumbSegment(part, acc))
        }
    }
    return segments
}

@Immutable
data class ExplorerUiState(
    val roots: List<ExplorerRoot> = emptyList(),
    val currentPath: String = "",
    val parentPath: String? = null,
    val activeRootId: String? = null,
    val entries: List<ExplorerEntry> = emptyList(),
    val totalCount: Int = 0,
    val truncated: Boolean = false,
    val skippedUnreadable: Int = 0,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val errorCode: String? = null,
    val historyBack: List<String> = emptyList(),
    val historyForward: List<String> = emptyList(),
    val showHidden: Boolean = false,
    val category: ExplorerCategory = ExplorerCategory.ALL,
    val sortBy: ExplorerSortField = ExplorerSortField.NAME,
    val sortOrder: ExplorerSortOrder = ExplorerSortOrder.ASC,
    val viewMode: ExplorerViewMode = ExplorerViewMode.LIST,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchHits: List<ExplorerSearchHit> = emptyList(),
    val searchScanned: Long = 0L,
    val searchTruncated: Boolean = false,
    val searchElapsedMs: Long? = null,
    val searchAllRoots: Boolean = false,
    val selectedPaths: Set<String> = emptySet(),
    val lastSelectedPath: String? = null,
    val focusedPath: String? = null,
    val details: ExplorerDetails? = null,
    val detailsLoading: Boolean = false,
    val detailsError: String? = null,
    val folderSizeProgress: ExplorerDirSizeProgress? = null,
    val showNewFolderDialog: Boolean = false,
    val renameTarget: ExplorerEntry? = null,
    val deleteTargets: List<ExplorerEntry> = emptyList(),
    val mutationInProgress: Boolean = false,
    val mutationError: String? = null,
    val canUseTrash: Boolean = false,
    val searchFocusRequestNonce: Int = 0,
    val permissionBannerMessage: String? = null
) {
    val isSearchActive: Boolean
        get() = searchQuery.isNotBlank()

    val canNavigateBack: Boolean
        get() = historyBack.isNotEmpty()

    val canNavigateForward: Boolean
        get() = historyForward.isNotEmpty()

    val canNavigateUp: Boolean
        get() = !parentPath.isNullOrBlank()

    val displayEntries: List<ExplorerEntry>
        get() = if (isSearchActive) searchHits.map { it.entry } else entries

    val selectedEntries: List<ExplorerEntry>
        get() {
            if (selectedPaths.isEmpty()) return emptyList()
            val byPath = HashMap<String, ExplorerEntry>(entries.size + searchHits.size)
            for (e in entries) byPath[e.path] = e
            for (h in searchHits) byPath[h.entry.path] = h.entry
            return selectedPaths.mapNotNull { byPath[it] }
        }
}

@Immutable
data class ExplorerActions(
    val onOpenDirectory: (path: String) -> Unit = {},
    val onSelectRoot: (ExplorerRoot) -> Unit = {},
    val onNavigateUp: () -> Unit = {},
    val onNavigateBack: () -> Unit = {},
    val onNavigateForward: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onSelectCategory: (ExplorerCategory) -> Unit = {},
    val onSelectSort: (field: ExplorerSortField, order: ExplorerSortOrder?) -> Unit = { _, _ -> },
    val onToggleShowHidden: () -> Unit = {},
    val onSetViewMode: (ExplorerViewMode) -> Unit = {},
    val onSearchQueryChange: (String) -> Unit = {},
    val onClearSearch: () -> Unit = {},
    val onToggleSearchAllRoots: (Boolean) -> Unit = {},
    val onToggleSelection: (path: String, rangeSelect: Boolean, multiSelect: Boolean) -> Unit = { _, _, _ -> },
    val onSetSingleSelection: (path: String) -> Unit = {},
    val onSelectAll: () -> Unit = {},
    val onClearSelection: () -> Unit = {},
    val onSendToNearby: (List<ExplorerEntry>) -> Unit = {},
    val onAddToQueue: (List<ExplorerEntry>) -> Unit = {},
    val onShareViaLink: (List<ExplorerEntry>) -> Unit = {},
    val onOpenExternal: (ExplorerEntry) -> Unit = {},
    val onRevealInFileManager: (ExplorerEntry) -> Unit = {},
    val onOpenDetails: (ExplorerEntry) -> Unit = {},
    val onCloseDetails: () -> Unit = {},
    val onOpenNewFolderDialog: () -> Unit = {},
    val onDismissNewFolderDialog: () -> Unit = {},
    val onCreateFolder: (String) -> Unit = {},
    val onOpenRenameDialog: (ExplorerEntry) -> Unit = {},
    val onDismissRenameDialog: () -> Unit = {},
    val onRenameEntry: (ExplorerEntry, String) -> Unit = { _, _ -> },
    val onOpenDeleteDialog: (List<ExplorerEntry>) -> Unit = {},
    val onDismissDeleteDialog: () -> Unit = {},
    val onConfirmDelete: (useTrash: Boolean) -> Unit = {},
    val onRequestAllFilesAccess: (() -> Unit)? = null,
    val onOpenSystemPicker: (() -> Unit)? = null,
    val onPickFolderSaf: (() -> Unit)? = null
)

fun isExplorerOverlayOpen(state: ExplorerUiState?): Boolean {
    if (state == null) return false
    return state.details != null ||
        state.detailsLoading ||
        state.showNewFolderDialog ||
        state.renameTarget != null ||
        state.deleteTargets.isNotEmpty()
}
