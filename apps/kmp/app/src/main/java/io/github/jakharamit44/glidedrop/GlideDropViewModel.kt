package io.github.jakharamit44.glidedrop

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.Locale

/**
 * Survives configuration changes (rotation, dark-mode toggle) so staged files,
 * modal drafts, and URI metadata staging coroutines are never lost mid-edit.
 */
class GlideDropViewModel : ViewModel() {

    private val _stagedItems = MutableStateFlow<List<StagedFileItem>>(emptyList())
    val stagedItems: StateFlow<List<StagedFileItem>> = _stagedItems.asStateFlow()

    private val _showTextModal = MutableStateFlow(false)
    val showTextModal: StateFlow<Boolean> = _showTextModal.asStateFlow()

    private val _textSnippetDraft = MutableStateFlow("")
    val textSnippetDraft: StateFlow<String> = _textSnippetDraft.asStateFlow()

    private val _showRenameDialog = MutableStateFlow(false)
    val showRenameDialog: StateFlow<Boolean> = _showRenameDialog.asStateFlow()

    private val _renameText = MutableStateFlow("")
    val renameText: StateFlow<String> = _renameText.asStateFlow()

    private val _storageState = MutableStateFlow<StorageState>(StorageState.Loading)
    val storageState: StateFlow<StorageState> = _storageState.asStateFlow()

    private var explorerRepository: AndroidExplorerRepository? = null
    private var _explorerController: ExplorerController? = null
    private var lastAllFilesAccess: Boolean? = null
    private var lastMediaPermission: Boolean? = null

    val explorerController: ExplorerController?
        get() = _explorerController

    fun ensureExplorer(context: Context): ExplorerController {
        _explorerController?.let { return it }
        val appContext = context.applicationContext
        val repo = AndroidExplorerRepository(appContext)
        val controller = ExplorerController(repository = repo, scope = viewModelScope)
        explorerRepository = repo
        _explorerController = controller
        lastAllFilesAccess = repo.hasAllFilesAccess()
        lastMediaPermission = repo.hasAnyMediaPermission()
        controller.setPermissionBannerMessage(repo.currentPermissionBannerMessage())
        controller.initialize()
        return controller
    }

    fun refreshExplorerAccess(context: Context) {
        val repo = explorerRepository ?: run {
            ensureExplorer(context)
            return
        }
        val controller = _explorerController ?: return
        val nowAllFiles = repo.hasAllFilesAccess()
        val nowMedia = repo.hasAnyMediaPermission()
        val changed = (lastAllFilesAccess != nowAllFiles) || (lastMediaPermission != nowMedia)
        val allFilesFlipped = lastAllFilesAccess != null && lastAllFilesAccess != nowAllFiles
        lastAllFilesAccess = nowAllFiles
        lastMediaPermission = nowMedia
        controller.setPermissionBannerMessage(repo.currentPermissionBannerMessage())
        if (allFilesFlipped) {
            controller.refreshRoots(navigateIfEmpty = true)
            val current = controller.state.value.currentPath
            val needsJump = (nowAllFiles && current.startsWith(AndroidExplorerRepository.TIER2_PREFIX)) ||
                (!nowAllFiles && current.isNotBlank() && !current.startsWith(AndroidExplorerRepository.TIER2_PREFIX))
            if (needsJump) {
                viewModelScope.launch {
                    val roots = withContext(Dispatchers.IO) { repo.getRoots() }
                    if (roots is ExplorerResult.Ok) {
                        val target = roots.data.firstOrNull { it.available && it.id == "downloads" }
                            ?: roots.data.firstOrNull { it.available }
                        if (target != null) {
                            controller.selectRoot(target)
                        }
                    }
                }
            } else {
                controller.refresh()
            }
        } else if (changed) {
            controller.refreshRoots(navigateIfEmpty = true)
            controller.refresh()
        } else if (controller.state.value.currentPath.isNotBlank()) {
            controller.refresh()
        }
    }

    override fun onCleared() {
        _explorerController?.close()
        super.onCleared()
    }

    fun stageUris(
        context: Context,
        node: GlideDropNode,
        uris: List<Uri>,
        onStaged: (addedCount: Int, totalCount: Int) -> Unit = { _, _ -> }
    ) {
        if (uris.isEmpty()) return
        val existingIds = _stagedItems.value.mapTo(HashSet()) { it.id }
        val toResolve = uris.filter { it.toString() !in existingIds }
        if (toResolve.isEmpty()) return
        val appContext = context.applicationContext
        viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                toResolve.mapNotNull { uri ->
                    if (!UriSecurity.isSafeShareUri(appContext, uri)) return@mapNotNull null
                    runCatching {
                        appContext.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    val (name, size) = node.inspectUriMeta(uri)
                    StagedFileItem(
                        id = uri.toString(),
                        uri = uri,
                        name = name,
                        sizeBytes = size,
                        category = classifyFileCategory(name)
                    )
                }
            }
            var added = 0
            _stagedItems.update { current ->
                val seen = current.mapTo(HashSet()) { it.id }
                val next = ArrayList(current)
                for (item in resolved) {
                    if (seen.add(item.id)) {
                        next.add(item)
                        added++
                    }
                }
                next
            }
            if (added > 0) {
                onStaged(added, _stagedItems.value.size)
            }
        }
    }

    fun stageFolderTree(
        context: Context,
        treeUri: Uri,
        onStaged: (folderName: String, fileCount: Int, subfolderCount: Int) -> Unit = { _, _, _ -> },
        onError: (String) -> Unit = {}
    ) {
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: run {
            onError("Unsupported folder URI")
            return
        }
        val key = "folder:$treeUri"
        if (_stagedItems.value.any { it.id == key }) {
            val existing = _stagedItems.value.first { it.id == key }
            onStaged(existing.name, existing.fileCount, existing.subfolderCount)
            return
        }
        val appContext = context.applicationContext
        val cr = appContext.contentResolver
        runCatching {
            cr.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val rootUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId)
                var rawRootName = treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: "Folder"
                runCatching {
                    cr.query(rootUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst() && !c.isNull(0)) {
                            rawRootName = c.getString(0)
                        }
                    }
                }
                val rootName = GlideDropCodec.safeFileName(rawRootName)
                val specs = ArrayList<OutgoingUriSpec>()
                var fileCount = 0
                var subfolderCount = 0
                var totalBytes = 0L
                val queue = ArrayDeque<Triple<String, String, Int>>()
                queue.add(Triple(treeId, rootName, 1))
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE
                )
                while (queue.isNotEmpty()) {
                    val (dirId, relPrefix, depth) = queue.removeFirst()
                    if (depth > GlideDropCodec.MAX_RELATIVE_PATH_DEPTH) {
                        return@withContext Result.failure<StagedFileItem>(
                            IllegalArgumentException("Folder exceeds max subfolder depth (${GlideDropCodec.MAX_RELATIVE_PATH_DEPTH})")
                        )
                    }
                    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
                    var hadChildren = false
                    runCatching {
                        cr.query(childrenUri, projection, null, null, null)?.use { c ->
                            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                            while (c.moveToNext()) {
                                val childId = if (idIdx >= 0 && !c.isNull(idIdx)) c.getString(idIdx) else continue
                                val rawChildName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx) else continue
                                if (rawChildName == ".DS_Store" || rawChildName == "Thumbs.db" || rawChildName == "desktop.ini") continue
                                val childMime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else ""
                                val childSize = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                                val childRel = GlideDropCodec.safeRelativePath("$relPrefix/${GlideDropCodec.safeFileName(rawChildName)}")
                                hadChildren = true
                                if (specs.size >= GlideDropCodec.MAX_TREE_ITEMS) {
                                    throw IllegalArgumentException("Folder exceeds max limit (${GlideDropCodec.MAX_TREE_ITEMS} items)")
                                }
                                if (childMime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                    subfolderCount++
                                    queue.add(Triple(childId, childRel, depth + 1))
                                } else {
                                    val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                                    specs.add(
                                        OutgoingUriSpec(
                                            uri = childUri,
                                            relativePath = childRel,
                                            sizeBytes = childSize,
                                            isDirectory = false
                                        )
                                    )
                                    fileCount++
                                    totalBytes += childSize
                                }
                            }
                        }
                    }.onFailure { err ->
                        return@withContext Result.failure<StagedFileItem>(err)
                    }
                    if (!hadChildren) {
                        if (specs.size >= GlideDropCodec.MAX_TREE_ITEMS) {
                            return@withContext Result.failure<StagedFileItem>(
                                IllegalArgumentException("Folder exceeds max limit (${GlideDropCodec.MAX_TREE_ITEMS} items)")
                            )
                        }
                        specs.add(
                            OutgoingUriSpec(
                                uri = null,
                                relativePath = relPrefix,
                                sizeBytes = 0L,
                                isDirectory = true
                            )
                        )
                    }
                }
                Result.success(
                    StagedFileItem(
                        id = key,
                        uri = treeUri,
                        name = rootName,
                        sizeBytes = totalBytes,
                        category = "Folder",
                        isFolder = true,
                        fileCount = fileCount,
                        subfolderCount = subfolderCount,
                        folderSpecs = specs
                    )
                )
            }
            result.onSuccess { folderItem ->
                _stagedItems.update { current ->
                    if (current.any { it.id == folderItem.id }) current else current + folderItem
                }
                onStaged(folderItem.name, folderItem.fileCount, folderItem.subfolderCount)
            }.onFailure { err ->
                onError(err.message ?: "Failed to read folder")
            }
        }
    }

    fun stageLocalPaths(
        context: Context,
        node: GlideDropNode,
        paths: List<String>,
        replaceExisting: Boolean = false,
        onStaged: (addedCount: Int, totalCount: Int, skippedCount: Int) -> Unit = { _, _, _ -> },
        onError: (String) -> Unit = {}
    ) {
        if (paths.isEmpty()) return
        val appContext = context.applicationContext
        val existingIds = if (replaceExisting) emptySet() else _stagedItems.value.mapTo(HashSet()) { it.id }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                resolveLocalPathsToStagedItems(appContext, node, paths, existingIds)
            }
            outcome.onSuccess { (items, skipped) ->
                var added = 0
                if (replaceExisting) {
                    if (items.isNotEmpty()) {
                        _stagedItems.value = items
                        added = items.size
                    }
                } else {
                    _stagedItems.update { current ->
                        val seen = current.mapTo(HashSet()) { it.id }
                        val next = ArrayList(current)
                        for (item in items) {
                            if (seen.add(item.id)) {
                                next.add(item)
                                added++
                            }
                        }
                        next
                    }
                }
                if (added > 0 || skipped > 0) {
                    onStaged(added, _stagedItems.value.size, skipped)
                } else {
                    onError("No eligible files selected")
                }
            }.onFailure { err ->
                onError(err.message ?: "Failed to stage selected items")
            }
        }
    }

    private fun resolveLocalPathsToStagedItems(
        appContext: Context,
        node: GlideDropNode,
        paths: List<String>,
        existingIds: Set<String>
    ): Result<Pair<List<StagedFileItem>, Int>> {
        val forbidden = AndroidExplorerRepository.collectForbiddenRoots(appContext)
        val out = ArrayList<StagedFileItem>()
        var skipped = 0
        for (raw in paths) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(AndroidExplorerRepository.TIER2_PREFIX)) {
                skipped++
                continue
            }
            if (trimmed.startsWith("content://", ignoreCase = true)) {
                val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
                if (uri == null || !UriSecurity.isSafeShareUri(appContext, uri)) {
                    skipped++
                    continue
                }
                val id = uri.toString()
                if (id in existingIds) continue
                runCatching {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val (name, size) = node.inspectUriMeta(uri)
                out.add(
                    StagedFileItem(
                        id = id,
                        uri = uri,
                        name = name,
                        sizeBytes = size,
                        category = classifyFileCategory(name)
                    )
                )
                continue
            }
            val localPath = resolveLocalFilePath(trimmed) ?: run {
                skipped++
                continue
            }
            val rawFile = File(localPath)
            if (runCatching { Files.isSymbolicLink(rawFile.toPath()) }.getOrDefault(true)) {
                skipped++
                continue
            }
            val rawUri = Uri.fromFile(rawFile)
            if (AndroidExplorerRepository.isRestrictedAndroidPath(localPath) ||
                AndroidExplorerRepository.isForbiddenSystemOrPrivatePath(localPath, forbidden) ||
                !UriSecurity.isSafeShareUri(appContext, rawUri)
            ) {
                skipped++
                continue
            }
            val canonical = runCatching { rawFile.canonicalFile }.getOrNull() ?: run {
                skipped++
                continue
            }
            if (runCatching { Files.isSymbolicLink(canonical.toPath()) }.getOrDefault(true)) {
                skipped++
                continue
            }
            val canonicalUri = Uri.fromFile(canonical)
            if (!UriSecurity.isSafeShareUri(appContext, canonicalUri)) {
                skipped++
                continue
            }
            if (canonical.isFile) {
                val id = canonicalUri.toString()
                if (id in existingIds) continue
                out.add(
                    StagedFileItem(
                        id = id,
                        uri = canonicalUri,
                        name = canonical.name,
                        sizeBytes = canonical.length().coerceAtLeast(0L),
                        category = classifyFileCategory(canonical.name)
                    )
                )
            } else if (canonical.isDirectory) {
                val id = "folder:$canonicalUri"
                if (id in existingIds) continue
                val walkRes = collectLocalFolderTree(canonical, forbidden)
                if (walkRes.isFailure) {
                    return Result.failure(walkRes.exceptionOrNull()!!)
                }
                val walk = walkRes.getOrThrow()
                skipped += walk.skippedCount
                val specs = walk.entries.map { entry ->
                    OutgoingUriSpec(
                        uri = if (entry.isDirectory) null else Uri.fromFile(entry.file),
                        relativePath = entry.relativePath,
                        sizeBytes = entry.sizeBytes,
                        isDirectory = entry.isDirectory
                    )
                }
                out.add(
                    StagedFileItem(
                        id = id,
                        uri = canonicalUri,
                        name = walk.rootName,
                        sizeBytes = walk.totalBytes,
                        category = "Folder",
                        isFolder = true,
                        fileCount = walk.fileCount,
                        subfolderCount = walk.subfolderCount,
                        folderSpecs = specs
                    )
                )
            } else {
                skipped++
            }
        }
        return Result.success(out to skipped)
    }

    fun stageTextOrUrl(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val isLink = UriSecurity.isSafeWebUrl(trimmed)
        val key = "text:$trimmed"
        _stagedItems.update { current ->
            if (current.any { it.id == key }) {
                current
            } else {
                current + StagedFileItem(
                    id = key,
                    textOrUrl = trimmed,
                    name = if (isLink) trimmed else "Text note (${trimmed.take(28)})",
                    sizeBytes = trimmed.toByteArray().size.toLong(),
                    category = if (isLink) "Link" else "Doc"
                )
            }
        }
    }

    fun removeStagedItem(item: StagedFileItem) {
        _stagedItems.update { current -> current.filterNot { it.id == item.id } }
    }

    fun removeStagedItemIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        _stagedItems.update { current -> current.filterNot { it.id in ids } }
    }

    fun clearStagedItems() {
        _stagedItems.value = emptyList()
    }

    fun openTextModal() {
        _showTextModal.value = true
    }

    fun dismissTextModal() {
        _showTextModal.value = false
    }

    fun updateTextSnippetDraft(value: String) {
        _textSnippetDraft.value = value
    }

    fun openRenameDialog(currentDeviceName: String) {
        _renameText.value = currentDeviceName
        _showRenameDialog.value = true
    }

    fun dismissRenameDialog() {
        _showRenameDialog.value = false
    }

    fun updateRenameText(value: String) {
        _renameText.value = value.take(28)
    }

    fun syncDeviceNameIfClosed(deviceName: String) {
        if (!_showRenameDialog.value) {
            _renameText.value = deviceName
        }
    }

    fun refreshStorage() {
        viewModelScope.launch {
            val state = withContext(Dispatchers.IO) {
                readInternalStorageState()
            }
            _storageState.value = state
        }
    }

    companion object {
        internal data class LocalFolderEntry(
            val file: File?,
            val relativePath: String,
            val sizeBytes: Long,
            val isDirectory: Boolean
        )

        internal data class LocalFolderWalkResult(
            val rootName: String,
            val entries: List<LocalFolderEntry>,
            val fileCount: Int,
            val subfolderCount: Int,
            val totalBytes: Long,
            val skippedCount: Int
        )

        /**
         * Recursively collects local folder contents using BFS while enforcing symlink rejection,
         * forbidden-root isolation, `GlideDropCodec.MAX_RELATIVE_PATH_DEPTH`, and
         * `GlideDropCodec.MAX_TREE_ITEMS`. Pure-JVM for direct unit testing.
         */
        internal fun collectLocalFolderTree(
            rootDir: File,
            forbiddenCanonicalRoots: Collection<String>,
            maxItems: Int = GlideDropCodec.MAX_TREE_ITEMS,
            maxDepth: Int = GlideDropCodec.MAX_RELATIVE_PATH_DEPTH
        ): Result<LocalFolderWalkResult> {
            if (runCatching { Files.isSymbolicLink(rootDir.toPath()) }.getOrDefault(true)) {
                return Result.failure(SecurityException("Refusing to stage symbolic link folder"))
            }
            val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid folder path"))
            if (!canonicalRoot.isDirectory) {
                return Result.failure(IllegalArgumentException("Not a directory: ${rootDir.name}"))
            }
            if (AndroidExplorerRepository.isRestrictedAndroidPath(canonicalRoot.path) ||
                AndroidExplorerRepository.isForbiddenSystemOrPrivatePath(canonicalRoot.path, forbiddenCanonicalRoots)
            ) {
                return Result.failure(SecurityException("Blocked restricted directory"))
            }
            val rootName = GlideDropCodec.safeFileName(canonicalRoot.name.ifEmpty { "Folder" })
            val entries = ArrayList<LocalFolderEntry>()
            var fileCount = 0
            var subfolderCount = 0
            var totalBytes = 0L
            var skippedCount = 0
            val queue = ArrayDeque<Triple<File, String, Int>>()
            queue.add(Triple(canonicalRoot, rootName, 1))
            while (queue.isNotEmpty()) {
                val (dir, relPrefix, depth) = queue.removeFirst()
                if (depth > maxDepth) {
                    return Result.failure(
                        IllegalArgumentException("Folder exceeds max subfolder depth ($maxDepth)")
                    )
                }
                val children = dir.listFiles()
                if (children == null) {
                    skippedCount++
                    continue
                }
                var hadChildren = false
                for (child in children) {
                    val rawName = child.name
                    if (rawName == ".DS_Store" || rawName == "Thumbs.db" || rawName == "desktop.ini") continue
                    if (runCatching { Files.isSymbolicLink(child.toPath()) }.getOrDefault(true)) {
                        skippedCount++
                        continue
                    }
                    val childCanonical = runCatching { child.canonicalFile }.getOrNull() ?: run {
                        skippedCount++
                        continue
                    }
                    if (AndroidExplorerRepository.isRestrictedAndroidPath(childCanonical.path) ||
                        AndroidExplorerRepository.isForbiddenSystemOrPrivatePath(childCanonical.path, forbiddenCanonicalRoots)
                    ) {
                        skippedCount++
                        continue
                    }
                    val childRel = GlideDropCodec.safeRelativePath("$relPrefix/${GlideDropCodec.safeFileName(rawName)}")
                    if (entries.size >= maxItems) {
                        return Result.failure(
                            IllegalArgumentException("Folder exceeds max limit ($maxItems items)")
                        )
                    }
                    hadChildren = true
                    if (childCanonical.isDirectory) {
                        if (depth + 1 > maxDepth) {
                            return Result.failure(
                                IllegalArgumentException("Folder exceeds max subfolder depth ($maxDepth)")
                            )
                        }
                        subfolderCount++
                        queue.add(Triple(childCanonical, childRel, depth + 1))
                    } else if (childCanonical.isFile) {
                        val size = childCanonical.length().coerceAtLeast(0L)
                        entries.add(
                            LocalFolderEntry(
                                file = childCanonical,
                                relativePath = childRel,
                                sizeBytes = size,
                                isDirectory = false
                            )
                        )
                        fileCount++
                        totalBytes += size
                    } else {
                        skippedCount++
                    }
                }
                if (!hadChildren) {
                    if (entries.size >= maxItems) {
                        return Result.failure(
                            IllegalArgumentException("Folder exceeds max limit ($maxItems items)")
                        )
                    }
                    entries.add(
                        LocalFolderEntry(
                            file = null,
                            relativePath = relPrefix,
                            sizeBytes = 0L,
                            isDirectory = true
                        )
                    )
                }
            }
            return Result.success(
                LocalFolderWalkResult(
                    rootName = rootName,
                    entries = entries,
                    fileCount = fileCount,
                    subfolderCount = subfolderCount,
                    totalBytes = totalBytes,
                    skippedCount = skippedCount
                )
            )
        }

        internal fun readInternalStorageState(): StorageState {
            return try {
                val stat = StatFs(Environment.getDataDirectory().path)
                val total = stat.totalBytes
                if (total <= 0L) return StorageState.Unavailable
                val free = stat.availableBytes.coerceIn(0L, total)
                StorageState.Available(
                    StorageBreakdown(
                        totalBytes = total,
                        freeBytes = free,
                        usedBytes = (total - free).coerceAtLeast(0L)
                    )
                )
            } catch (_: Throwable) {
                StorageState.Unavailable
            }
        }

        internal fun classifyFileCategory(name: String, isUrl: Boolean = false): String {
            if (isUrl) return "Link"
            return when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
                "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "svg" -> "Image"
                "mp4", "mkv", "mov", "avi", "webm", "m4v", "ts" -> "Video"
                "mp3", "m4a", "flac", "wav", "aac", "ogg", "opus" -> "Audio"
                "pdf", "doc", "docx", "txt", "md", "rtf", "xls", "xlsx", "ppt", "pptx", "csv", "json" -> "Doc"
                else -> "File"
            }
        }
    }
}
