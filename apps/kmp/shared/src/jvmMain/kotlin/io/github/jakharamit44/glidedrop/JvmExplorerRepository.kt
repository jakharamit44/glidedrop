package io.github.jakharamit44.glidedrop

import java.util.Locale

/**
 * JVM/Desktop [ExplorerRepository] backed by [NativeFileExplorerEngine]
 * (Rust `glidedrop_core::explorer` with pure-JVM `java.nio.file` fallback).
 */
class JvmExplorerRepository : ExplorerRepository {

    override val supportsTrash: Boolean by lazy {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
        os.contains("mac") || os.contains("darwin") || os.contains("win")
    }

    override suspend fun getRoots(): ExplorerResult<List<ExplorerRoot>> {
        return NativeFileExplorerEngine.getRoots().toExplorerResult { roots ->
            roots.map(::toExplorerRoot)
        }
    }

    override suspend fun listDir(request: ExplorerListRequest): ExplorerResult<ExplorerListResponse> {
        val nativeReq = NativeFileExplorerEngine.FsListRequest(
            path = request.path,
            showHidden = request.showHidden,
            category = request.category.toNative(),
            extensions = request.extensions,
            sortBy = request.sortBy.toNative(),
            sortOrder = request.sortOrder.toNative(),
            dirsFirst = request.dirsFirst,
            offset = request.offset,
            limit = request.limit
        )
        return NativeFileExplorerEngine.listDir(nativeReq).toExplorerResult { resp ->
            ExplorerListResponse(
                path = resp.path,
                parentPath = resp.parentPath,
                entries = resp.entries.map(::toExplorerEntry),
                totalCount = resp.totalCount,
                offset = resp.offset,
                limit = resp.limit,
                truncated = resp.truncated,
                skippedUnreadable = resp.skippedUnreadable
            )
        }
    }

    override suspend fun search(
        request: ExplorerSearchRequest,
        onCancelToken: (ExplorerCancelToken) -> Unit,
        onBatch: (hits: List<ExplorerSearchHit>, scanned: Long) -> Unit
    ): ExplorerResult<ExplorerSearchSummary> {
        val nativeReq = NativeFileExplorerEngine.FsSearchRequest(
            roots = request.roots,
            query = request.query,
            showHidden = request.showHidden,
            category = request.category.toNative(),
            extensions = request.extensions,
            maxResults = request.maxResults,
            maxDepth = request.maxDepth,
            followSymlinks = request.followSymlinks
        )
        val handle = NativeFileExplorerEngine.CancelHandle()
        val handleLock = Any()
        var closed = false
        onCancelToken(object : ExplorerCancelToken {
            override fun cancel() {
                synchronized(handleLock) {
                    if (!closed) handle.cancel()
                }
            }
        })
        return try {
            NativeFileExplorerEngine.search(
                request = nativeReq,
                cancel = handle,
                onBatch = { hits, scanned ->
                    onBatch(hits.map(::toExplorerSearchHit), scanned)
                }
            ).toExplorerResult { summary ->
                ExplorerSearchSummary(
                    hits = summary.hits.map(::toExplorerSearchHit),
                    totalHits = summary.totalHits,
                    scanned = summary.scanned,
                    skippedUnreadable = summary.skippedUnreadable,
                    elapsedMs = summary.elapsedMs,
                    truncated = summary.truncated,
                    cancelled = summary.cancelled
                )
            }
        } finally {
            synchronized(handleLock) {
                closed = true
                handle.close()
            }
        }
    }

    override suspend fun fileDetails(path: String): ExplorerResult<ExplorerDetails> {
        return NativeFileExplorerEngine.fileDetails(path).toExplorerResult { details ->
            ExplorerDetails(
                entry = toExplorerEntry(details.entry),
                canonicalPath = details.canonicalPath,
                symlinkTarget = details.symlinkTarget,
                createdMs = details.createdMs,
                accessedMs = details.accessedMs,
                itemCount = details.itemCount,
                permissionsMode = details.permissionsMode,
                mimeHint = details.mimeHint
            )
        }
    }

    override suspend fun folderSize(
        path: String,
        onCancelToken: (ExplorerCancelToken) -> Unit,
        onProgress: (bytes: Long, files: Long, dirs: Long) -> Unit
    ): ExplorerResult<ExplorerDirSizeProgress> {
        val handle = NativeFileExplorerEngine.CancelHandle()
        val handleLock = Any()
        var closed = false
        onCancelToken(object : ExplorerCancelToken {
            override fun cancel() {
                synchronized(handleLock) {
                    if (!closed) handle.cancel()
                }
            }
        })
        return try {
            NativeFileExplorerEngine.folderSize(
                path = path,
                cancel = handle,
                onProgress = onProgress
            ).toExplorerResult { res ->
                ExplorerDirSizeProgress(
                    path = res.path,
                    bytes = res.totalBytes,
                    files = res.fileCount,
                    dirs = res.dirCount,
                    done = true,
                    skippedUnreadable = res.skippedUnreadable,
                    elapsedMs = res.elapsedMs,
                    cancelled = res.cancelled
                )
            }
        } finally {
            synchronized(handleLock) {
                closed = true
                handle.close()
            }
        }
    }

    override suspend fun mkdir(path: String): ExplorerResult<ExplorerEntry> {
        return NativeFileExplorerEngine.mkdir(path).toExplorerResult(::toExplorerEntry)
    }

    override suspend fun rename(
        fromPath: String,
        toPath: String,
        overwrite: Boolean
    ): ExplorerResult<ExplorerEntry> {
        return NativeFileExplorerEngine.rename(fromPath, toPath, overwrite).toExplorerResult(::toExplorerEntry)
    }

    override suspend fun delete(path: String, useTrash: Boolean): ExplorerResult<ExplorerDeleteResult> {
        return NativeFileExplorerEngine.delete(path, useTrash).toExplorerResult { res ->
            ExplorerDeleteResult(
                path = res.path,
                trashed = res.trashed,
                trashPath = res.trashPath
            )
        }
    }

    private fun <A, B> NativeFileExplorerEngine.FsResult<A>.toExplorerResult(
        transform: (A) -> B
    ): ExplorerResult<B> = when (this) {
        is NativeFileExplorerEngine.FsResult.Ok -> ExplorerResult.Ok(transform(data))
        is NativeFileExplorerEngine.FsResult.Err -> ExplorerResult.Err(code, message)
    }

    private fun ExplorerCategory.toNative(): NativeFileExplorerEngine.FsCategory = when (this) {
        ExplorerCategory.ALL -> NativeFileExplorerEngine.FsCategory.ALL
        ExplorerCategory.IMAGES -> NativeFileExplorerEngine.FsCategory.IMAGES
        ExplorerCategory.VIDEOS -> NativeFileExplorerEngine.FsCategory.VIDEOS
        ExplorerCategory.DOCUMENTS -> NativeFileExplorerEngine.FsCategory.DOCUMENTS
        ExplorerCategory.AUDIO -> NativeFileExplorerEngine.FsCategory.AUDIO
        ExplorerCategory.ARCHIVES -> NativeFileExplorerEngine.FsCategory.ARCHIVES
        ExplorerCategory.FOLDERS -> NativeFileExplorerEngine.FsCategory.FOLDERS
    }

    private fun NativeFileExplorerEngine.FsCategory.toExplorer(): ExplorerCategory = when (this) {
        NativeFileExplorerEngine.FsCategory.ALL -> ExplorerCategory.ALL
        NativeFileExplorerEngine.FsCategory.IMAGES -> ExplorerCategory.IMAGES
        NativeFileExplorerEngine.FsCategory.VIDEOS -> ExplorerCategory.VIDEOS
        NativeFileExplorerEngine.FsCategory.DOCUMENTS -> ExplorerCategory.DOCUMENTS
        NativeFileExplorerEngine.FsCategory.AUDIO -> ExplorerCategory.AUDIO
        NativeFileExplorerEngine.FsCategory.ARCHIVES -> ExplorerCategory.ARCHIVES
        NativeFileExplorerEngine.FsCategory.FOLDERS -> ExplorerCategory.FOLDERS
    }

    private fun ExplorerSortField.toNative(): NativeFileExplorerEngine.FsSortField = when (this) {
        ExplorerSortField.NAME -> NativeFileExplorerEngine.FsSortField.NAME
        ExplorerSortField.SIZE -> NativeFileExplorerEngine.FsSortField.SIZE
        ExplorerSortField.MODIFIED -> NativeFileExplorerEngine.FsSortField.MODIFIED
        ExplorerSortField.TYPE -> NativeFileExplorerEngine.FsSortField.TYPE
    }

    private fun ExplorerSortOrder.toNative(): NativeFileExplorerEngine.FsSortOrder = when (this) {
        ExplorerSortOrder.ASC -> NativeFileExplorerEngine.FsSortOrder.ASC
        ExplorerSortOrder.DESC -> NativeFileExplorerEngine.FsSortOrder.DESC
    }

    private fun toExplorerRoot(r: NativeFileExplorerEngine.FsRoot): ExplorerRoot = ExplorerRoot(
        id = r.id,
        label = r.label,
        path = r.path,
        kind = r.kind,
        totalBytes = r.totalBytes,
        freeBytes = r.freeBytes,
        permissionRequired = r.permissionRequired,
        available = r.available
    )

    private fun toExplorerEntry(e: NativeFileExplorerEngine.FsEntry): ExplorerEntry = ExplorerEntry(
        name = e.name,
        path = e.path,
        isDir = e.isDir,
        isSymlink = e.isSymlink,
        isHidden = e.isHidden,
        sizeBytes = e.sizeBytes,
        modifiedMs = e.modifiedMs,
        extension = e.extension,
        category = e.category.toExplorer(),
        readonly = e.readonly
    )

    private fun toExplorerSearchHit(h: NativeFileExplorerEngine.FsSearchHit): ExplorerSearchHit =
        ExplorerSearchHit(
            entry = toExplorerEntry(h.entry),
            score = h.score,
            matchIndices = h.matchIndices
        )
}
