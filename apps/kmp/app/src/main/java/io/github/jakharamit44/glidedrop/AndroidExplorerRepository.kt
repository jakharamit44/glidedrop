package io.github.jakharamit44.glidedrop

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 3-tier Android storage repository backing the shared KMP Files Explorer:
 * - Tier 1 (`Environment.isExternalStorageManager()` == true): delegates to Rust JNI
 *   `NativeFileExplorerEngine` with Quick Access + removable volume roots and MediaScanner sync.
 * - Tier 2 (`isExternalStorageManager()` == false): queries MediaStore (Images, Video, Audio,
 *   own Downloads) plus direct `Download/GlideDrop` listing so the screen never dead-ends.
 * - Tier 3 (SAF): handled by `MainActivity` (`OpenMultipleStorageDocuments` / `OpenDocumentTree`).
 */
class AndroidExplorerRepository(
    context: Context
) : ExplorerRepository {

    private val appContext: Context = context.applicationContext

    override val supportsTrash: Boolean = false

    fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

    fun hasAnyMediaPermission(): Boolean = hasMediaPermissions(appContext)

    fun currentPermissionBannerMessage(): String? {
        if (hasAllFilesAccess()) return null
        return if (hasAnyMediaPermission()) {
            "Grant All Files Access to browse every folder, rename, create folders, and delete files directly."
        } else {
            "Grant media or All Files Access to browse device files. You can also use System Picker."
        }
    }

    override suspend fun getRoots(): ExplorerResult<List<ExplorerRoot>> {
        return if (hasAllFilesAccess()) {
            ExplorerResult.Ok(buildTier1Roots())
        } else {
            ExplorerResult.Ok(buildTier2Roots())
        }
    }

    override suspend fun listDir(request: ExplorerListRequest): ExplorerResult<ExplorerListResponse> {
        val rawPath = request.path.trim()
        if (rawPath.startsWith(TIER2_PREFIX)) {
            return listTier2VirtualRoot(rawPath, request)
        }
        val pathErr = validateAccessibleLocalPath(rawPath)
        if (pathErr != null) return pathErr

        val inGlideDrop = isInsideGlideDropDir(rawPath)
        if (!hasAllFilesAccess() && !inGlideDrop) {
            return ExplorerResult.Err(
                "permission_denied",
                "Grant All Files Access to browse this folder."
            )
        }

        val forbidden = collectForbiddenRoots(appContext)
        val nativeReq = NativeFileExplorerEngine.FsListRequest(
            path = rawPath,
            showHidden = request.showHidden,
            category = request.category.toFsCategory(),
            extensions = request.extensions,
            sortBy = request.sortBy.toFsSortField(),
            sortOrder = request.sortOrder.toFsSortOrder(),
            dirsFirst = request.dirsFirst,
            offset = request.offset,
            limit = request.limit
        )
        return when (val res = NativeFileExplorerEngine.listDir(nativeReq)) {
            is NativeFileExplorerEngine.FsResult.Ok -> {
                val data = res.data
                val filteredEntries = data.entries
                    .filterNot { isForbiddenSystemOrPrivatePath(it.path, forbidden) }
                    .map { it.toExplorerEntry() }
                ExplorerResult.Ok(
                    ExplorerListResponse(
                        path = data.path,
                        parentPath = data.parentPath?.takeUnless {
                            isForbiddenSystemOrPrivatePath(it, forbidden) ||
                                (!hasAllFilesAccess() && !isInsideGlideDropDir(it))
                        },
                        entries = filteredEntries,
                        totalCount = filteredEntries.size.takeIf { it != data.entries.size && !data.truncated }
                            ?: data.totalCount,
                        offset = data.offset,
                        limit = data.limit,
                        truncated = data.truncated,
                        skippedUnreadable = data.skippedUnreadable
                    )
                )
            }
            is NativeFileExplorerEngine.FsResult.Err -> {
                ExplorerResult.Err(
                    res.code,
                    mapNativeErrorMessage(res.code, res.message, rawPath)
                )
            }
        }
    }

    override suspend fun search(
        request: ExplorerSearchRequest,
        onCancelToken: (ExplorerCancelToken) -> Unit,
        onBatch: (hits: List<ExplorerSearchHit>, scanned: Long) -> Unit
    ): ExplorerResult<ExplorerSearchSummary> {
        val allTier2 = request.roots.all { it.startsWith(TIER2_PREFIX) }
        if (!hasAllFilesAccess() && allTier2) {
            return searchTier2(request, onCancelToken, onBatch)
        }

        val forbidden = collectForbiddenRoots(appContext)
        val safeRoots = ArrayList<String>(request.roots.size)
        for (root in request.roots) {
            if (root.startsWith(TIER2_PREFIX)) continue
            if (!isForbiddenSystemOrPrivatePath(root, forbidden) &&
                !isRestrictedAndroidPath(root) &&
                (hasAllFilesAccess() || isInsideGlideDropDir(root))
            ) {
                safeRoots.add(root)
            }
        }
        if (safeRoots.isEmpty()) {
            return if (!hasAllFilesAccess()) {
                searchTier2(request, onCancelToken, onBatch)
            } else {
                ExplorerResult.Err("permission_denied", "No searchable storage roots available.")
            }
        }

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
            val nativeReq = NativeFileExplorerEngine.FsSearchRequest(
                roots = safeRoots,
                query = request.query,
                showHidden = request.showHidden,
                category = request.category.toFsCategory(),
                extensions = request.extensions,
                maxResults = request.maxResults,
                maxDepth = request.maxDepth,
                followSymlinks = false
            )
            when (val res = NativeFileExplorerEngine.search(
                request = nativeReq,
                cancel = handle,
                onBatch = { hits, scanned ->
                    val safeHits = hits
                        .filterNot { isForbiddenSystemOrPrivatePath(it.entry.path, forbidden) }
                        .map { it.toExplorerSearchHit() }
                    if (safeHits.isNotEmpty()) {
                        onBatch(safeHits, scanned)
                    }
                }
            )) {
                is NativeFileExplorerEngine.FsResult.Ok -> {
                    val s = res.data
                    val safeHits = s.hits
                        .filterNot { isForbiddenSystemOrPrivatePath(it.entry.path, forbidden) }
                        .map { it.toExplorerSearchHit() }
                    ExplorerResult.Ok(
                        ExplorerSearchSummary(
                            hits = safeHits,
                            totalHits = safeHits.size,
                            scanned = s.scanned,
                            skippedUnreadable = s.skippedUnreadable,
                            elapsedMs = s.elapsedMs,
                            truncated = s.truncated,
                            cancelled = s.cancelled
                        )
                    )
                }
                is NativeFileExplorerEngine.FsResult.Err -> {
                    ExplorerResult.Err(res.code, mapNativeErrorMessage(res.code, res.message, safeRoots.first()))
                }
            }
        } finally {
            synchronized(handleLock) {
                closed = true
                handle.close()
            }
        }
    }

    override suspend fun fileDetails(path: String): ExplorerResult<ExplorerDetails> {
        if (path.startsWith("content://", ignoreCase = true)) {
            return queryContentUriDetails(path)
        }
        val pathErr = validateAccessibleLocalPath(path)
        if (pathErr != null) return pathErr
        if (!hasAllFilesAccess() && !isInsideGlideDropDir(path)) {
            return ExplorerResult.Err("permission_denied", "Grant All Files Access to inspect this file.")
        }
        return when (val res = NativeFileExplorerEngine.fileDetails(path)) {
            is NativeFileExplorerEngine.FsResult.Ok -> ExplorerResult.Ok(res.data.toExplorerDetails())
            is NativeFileExplorerEngine.FsResult.Err -> ExplorerResult.Err(
                res.code,
                mapNativeErrorMessage(res.code, res.message, path)
            )
        }
    }

    override suspend fun folderSize(
        path: String,
        onCancelToken: (ExplorerCancelToken) -> Unit,
        onProgress: (bytes: Long, files: Long, dirs: Long) -> Unit
    ): ExplorerResult<ExplorerDirSizeProgress> {
        if (path.startsWith(TIER2_PREFIX) || path.startsWith("content://", ignoreCase = true)) {
            return ExplorerResult.Err("unsupported", "Folder size calculation requires All Files Access.")
        }
        val pathErr = validateAccessibleLocalPath(path)
        if (pathErr != null) return pathErr
        if (!hasAllFilesAccess() && !isInsideGlideDropDir(path)) {
            return ExplorerResult.Err("permission_denied", "Grant All Files Access to calculate folder size.")
        }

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
            when (val res = NativeFileExplorerEngine.folderSize(path, handle, onProgress)) {
                is NativeFileExplorerEngine.FsResult.Ok -> {
                    val d = res.data
                    ExplorerResult.Ok(
                        ExplorerDirSizeProgress(
                            path = d.path,
                            bytes = d.totalBytes,
                            files = d.fileCount,
                            dirs = d.dirCount,
                            done = true,
                            skippedUnreadable = d.skippedUnreadable,
                            elapsedMs = d.elapsedMs,
                            cancelled = d.cancelled
                        )
                    )
                }
                is NativeFileExplorerEngine.FsResult.Err -> ExplorerResult.Err(
                    res.code,
                    mapNativeErrorMessage(res.code, res.message, path)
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
        if (path.startsWith(TIER2_PREFIX) || path.startsWith("content://", ignoreCase = true)) {
            return ExplorerResult.Err("permission_denied", "Grant All Files Access to create folders here.")
        }
        val pathErr = validateAccessibleLocalPath(path)
        if (pathErr != null) return pathErr
        if (!hasAllFilesAccess() && !isInsideGlideDropDir(path)) {
            return ExplorerResult.Err("permission_denied", "Grant All Files Access to create folders here.")
        }
        return when (val res = NativeFileExplorerEngine.mkdir(path)) {
            is NativeFileExplorerEngine.FsResult.Ok -> {
                scanMediaPaths(listOf(res.data.path))
                ExplorerResult.Ok(res.data.toExplorerEntry())
            }
            is NativeFileExplorerEngine.FsResult.Err -> ExplorerResult.Err(
                res.code,
                mapNativeErrorMessage(res.code, res.message, path)
            )
        }
    }

    override suspend fun rename(
        fromPath: String,
        toPath: String,
        overwrite: Boolean
    ): ExplorerResult<ExplorerEntry> {
        if (fromPath.startsWith(TIER2_PREFIX) || fromPath.startsWith("content://", ignoreCase = true) ||
            toPath.startsWith(TIER2_PREFIX) || toPath.startsWith("content://", ignoreCase = true)
        ) {
            return ExplorerResult.Err("permission_denied", "Grant All Files Access to rename files here.")
        }
        validateAccessibleLocalPath(fromPath)?.let { return it }
        validateAccessibleLocalPath(toPath)?.let { return it }
        if (!hasAllFilesAccess() && (!isInsideGlideDropDir(fromPath) || !isInsideGlideDropDir(toPath))) {
            return ExplorerResult.Err("permission_denied", "Grant All Files Access to rename files here.")
        }
        if (runCatching { Files.isSymbolicLink(File(fromPath).toPath()) }.getOrDefault(false)) {
            return ExplorerResult.Err("permission_denied", "Refusing to rename symbolic link.")
        }
        if (overwrite && runCatching { Files.isSymbolicLink(File(toPath).toPath()) }.getOrDefault(false)) {
            return ExplorerResult.Err("permission_denied", "Refusing to overwrite symbolic link.")
        }
        return when (val res = NativeFileExplorerEngine.rename(fromPath, toPath, overwrite)) {
            is NativeFileExplorerEngine.FsResult.Ok -> {
                scanMediaPaths(listOf(fromPath, res.data.path))
                ExplorerResult.Ok(res.data.toExplorerEntry())
            }
            is NativeFileExplorerEngine.FsResult.Err -> ExplorerResult.Err(
                res.code,
                mapNativeErrorMessage(res.code, res.message, fromPath)
            )
        }
    }

    override suspend fun delete(
        path: String,
        useTrash: Boolean
    ): ExplorerResult<ExplorerDeleteResult> {
        if (path.startsWith(TIER2_PREFIX) || path.startsWith("content://", ignoreCase = true)) {
            return ExplorerResult.Err("permission_denied", "Grant All Files Access to delete files here.")
        }
        val pathErr = validateAccessibleLocalPath(path)
        if (pathErr != null) return pathErr
        if (!hasAllFilesAccess() && !isInsideGlideDropDir(path)) {
            return ExplorerResult.Err("permission_denied", "Grant All Files Access to delete files here.")
        }
        val rawFile = File(path)
        if (runCatching { Files.isSymbolicLink(rawFile.toPath()) }.getOrDefault(false)) {
            return ExplorerResult.Err("permission_denied", "Refusing to delete symbolic link.")
        }
        val uri = Uri.fromFile(rawFile)
        if (!UriSecurity.isSafeShareUri(appContext, uri)) {
            return ExplorerResult.Err("protected_root", "Refusing to delete protected path.")
        }
        return when (val res = NativeFileExplorerEngine.delete(path, useTrash = false)) {
            is NativeFileExplorerEngine.FsResult.Ok -> {
                scanMediaPaths(listOf(path))
                ExplorerResult.Ok(
                    ExplorerDeleteResult(
                        path = res.data.path,
                        trashed = res.data.trashed,
                        trashPath = res.data.trashPath
                    )
                )
            }
            is NativeFileExplorerEngine.FsResult.Err -> ExplorerResult.Err(
                res.code,
                mapNativeErrorMessage(res.code, res.message, path)
            )
        }
    }

    // ------------------------------------------------------------------------
    // Roots (Tier 1 & Tier 2)
    // ------------------------------------------------------------------------

    private fun buildTier1Roots(): List<ExplorerRoot> {
        val out = ArrayList<ExplorerRoot>()
        val primary = Environment.getExternalStorageDirectory()
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val glideDrop = File(downloads, "GlideDrop")

        addDirRoot(out, "downloads", "Download", downloads, "quick_access")
        addDirRoot(out, "glidedrop", "GlideDrop", glideDrop, "quick_access")

        val oneDmInDownloads = File(downloads, "1DM")
        val oneDmAtRoot = File(primary, "1DM")
        when {
            oneDmInDownloads.isDirectory -> addDirRoot(out, "1dm", "1DM", oneDmInDownloads, "quick_access")
            oneDmAtRoot.isDirectory -> addDirRoot(out, "1dm", "1DM", oneDmAtRoot, "quick_access")
        }

        addDirRoot(out, "dcim", "DCIM", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM), "quick_access")
        addDirRoot(out, "documents", "Documents", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "quick_access")
        addDirRoot(out, "pictures", "Pictures", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "quick_access")
        addDirRoot(out, "movies", "Movies", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "quick_access")

        val (total, free) = readStatFs(primary)
        out.add(
            ExplorerRoot(
                id = "internal",
                label = "Internal Storage",
                path = primary.absolutePath,
                kind = "storage",
                totalBytes = total,
                freeBytes = free,
                permissionRequired = false,
                available = primary.canRead()
            )
        )

        // Discover removable SD/USB volumes mounted under /storage/*
        val storageDir = File("/storage")
        storageDir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) }?.forEach { vol ->
            val name = vol.name
            if (name.equals("emulated", ignoreCase = true) ||
                name.equals("self", ignoreCase = true) ||
                name.startsWith("knox", ignoreCase = true)
            ) {
                return@forEach
            }
            if (!vol.isDirectory || !vol.canRead()) return@forEach
            val (vt, vf) = readStatFs(vol)
            out.add(
                ExplorerRoot(
                    id = "vol:$name",
                    label = name,
                    path = vol.absolutePath,
                    kind = "volume",
                    totalBytes = vt,
                    freeBytes = vf,
                    permissionRequired = false,
                    available = true
                )
            )
        }
        return out
    }

    private fun buildTier2Roots(): List<ExplorerRoot> {
        val out = ArrayList<ExplorerRoot>()
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val glideDrop = File(downloads, "GlideDrop")
        val hasImages = hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val hasVideo = hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE)
        val hasAudio = hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE)

        out.add(
            ExplorerRoot(
                id = "downloads",
                label = "Downloads",
                path = TIER2_DOWNLOADS,
                kind = "quick_access",
                permissionRequired = true,
                available = true
            )
        )
        out.add(
            ExplorerRoot(
                id = "glidedrop",
                label = "GlideDrop",
                path = glideDrop.absolutePath,
                kind = "quick_access",
                permissionRequired = false,
                available = glideDrop.isDirectory || runCatching { glideDrop.mkdirs() }.getOrDefault(false)
            )
        )
        out.add(
            ExplorerRoot(
                id = "images",
                label = "Images",
                path = TIER2_IMAGES,
                kind = "quick_access",
                permissionRequired = !hasImages,
                available = hasImages
            )
        )
        out.add(
            ExplorerRoot(
                id = "videos",
                label = "Videos",
                path = TIER2_VIDEOS,
                kind = "quick_access",
                permissionRequired = !hasVideo,
                available = hasVideo
            )
        )
        out.add(
            ExplorerRoot(
                id = "audio",
                label = "Audio",
                path = TIER2_AUDIO,
                kind = "quick_access",
                permissionRequired = !hasAudio,
                available = hasAudio
            )
        )
        return out
    }

    private fun addDirRoot(out: MutableList<ExplorerRoot>, id: String, label: String, dir: File, kind: String) {
        if (!dir.exists()) return
        val (total, free) = readStatFs(dir)
        out.add(
            ExplorerRoot(
                id = id,
                label = label,
                path = dir.absolutePath,
                kind = kind,
                totalBytes = total,
                freeBytes = free,
                permissionRequired = false,
                available = dir.canRead()
            )
        )
    }

    private fun readStatFs(dir: File): Pair<Long?, Long?> = runCatching {
        val sf = StatFs(dir.absolutePath)
        val total = sf.totalBytes.takeIf { it > 0L }
        val free = sf.availableBytes.takeIf { it >= 0L }
        total to free
    }.getOrDefault(null to null)

    // ------------------------------------------------------------------------
    // Tier 2 MediaStore queries
    // ------------------------------------------------------------------------

    private fun listTier2VirtualRoot(
        virtualPath: String,
        request: ExplorerListRequest
    ): ExplorerResult<ExplorerListResponse> {
        val entries = when (virtualPath) {
            TIER2_DOWNLOADS -> queryTier2Downloads()
            TIER2_IMAGES -> {
                if (!hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    return ExplorerResult.Err("permission_denied", "Grant photo access or All Files Access to browse images.")
                }
                queryMediaStoreCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ExplorerCategory.IMAGES)
            }
            TIER2_VIDEOS -> {
                if (!hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    return ExplorerResult.Err("permission_denied", "Grant video access or All Files Access to browse videos.")
                }
                queryMediaStoreCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ExplorerCategory.VIDEOS)
            }
            TIER2_AUDIO -> {
                if (!hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    return ExplorerResult.Err("permission_denied", "Grant audio access or All Files Access to browse audio.")
                }
                queryMediaStoreCollection(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ExplorerCategory.AUDIO)
            }
            else -> return ExplorerResult.Err("permission_denied", "Grant All Files Access to browse this folder.")
        }

        val exts = request.extensions.map { it.trim().trimStart('.').lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
        val filtered = entries
            .filter { request.showHidden || !it.isHidden }
            .filter { entry ->
                when (request.category) {
                    ExplorerCategory.ALL -> true
                    ExplorerCategory.FOLDERS -> entry.isDir
                    else -> !entry.isDir && entry.category == request.category
                }
            }
            .filter { exts.isEmpty() || (!it.isDir && it.extension in exts) }
            .sortedWith { a, b ->
                if (request.dirsFirst && a.isDir != b.isDir) return@sortedWith if (a.isDir) -1 else 1
                val cmp = when (request.sortBy) {
                    ExplorerSortField.NAME -> a.name.lowercase(Locale.US).compareTo(b.name.lowercase(Locale.US))
                    ExplorerSortField.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
                    ExplorerSortField.MODIFIED -> (a.modifiedMs ?: 0L).compareTo(b.modifiedMs ?: 0L)
                    ExplorerSortField.TYPE -> a.extension.compareTo(b.extension)
                }
                if (request.sortOrder == ExplorerSortOrder.ASC) cmp else -cmp
            }

        val total = filtered.size
        val limit = request.limit.coerceIn(1, NativeFileExplorerEngine.MAX_LIST_LIMIT)
        val offset = request.offset.coerceIn(0, total)
        val end = (offset + limit).coerceAtMost(total)
        return ExplorerResult.Ok(
            ExplorerListResponse(
                path = virtualPath,
                parentPath = null,
                entries = filtered.subList(offset, end).toList(),
                totalCount = total,
                offset = offset,
                limit = limit,
                truncated = end < total,
                skippedUnreadable = 0
            )
        )
    }

    private fun queryTier2Downloads(): List<ExplorerEntry> {
        val byPath = LinkedHashMap<String, ExplorerEntry>()
        val glideDropDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "GlideDrop"
        )
        if (glideDropDir.isDirectory && glideDropDir.canRead()) {
            glideDropDir.listFiles()?.forEach { child ->
                if (runCatching { Files.isSymbolicLink(child.toPath()) }.getOrDefault(false)) return@forEach
                val isDir = child.isDirectory
                val ext = if (isDir) "" else child.extension.lowercase(Locale.US)
                byPath[child.absolutePath] = ExplorerEntry(
                    name = child.name,
                    path = child.absolutePath,
                    isDir = isDir,
                    isSymlink = false,
                    isHidden = child.name.startsWith('.'),
                    sizeBytes = if (isDir) 0L else child.length().coerceAtLeast(0L),
                    modifiedMs = child.lastModified().takeIf { it > 0L },
                    extension = ext,
                    category = classifyCategory(ext, isDir),
                    readonly = !child.canWrite()
                )
            }
        }
        val mediaDownloads = queryMediaStoreCollection(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            null
        )
        for (item in mediaDownloads) {
            if (item.path !in byPath && byPath.values.none { it.name == item.name && it.sizeBytes == item.sizeBytes }) {
                byPath[item.path] = item
            }
        }
        return byPath.values.toList()
    }

    private fun queryMediaStoreCollection(
        collection: Uri,
        forcedCategory: ExplorerCategory?
    ): List<ExplorerEntry> {
        val out = ArrayList<ExplorerEntry>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        runCatching {
            appContext.contentResolver.query(
                collection,
                projection,
                null,
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                while (cursor.moveToNext() && out.size < NativeFileExplorerEngine.MAX_LIST_LIMIT) {
                    if (idIdx < 0 || cursor.isNull(idIdx)) continue
                    val id = cursor.getLong(idIdx)
                    val name = if (nameIdx >= 0 && !cursor.isNull(nameIdx)) cursor.getString(nameIdx) else "file-$id"
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx).coerceAtLeast(0L) else 0L
                    val modSec = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                    val uri = ContentUris.withAppendedId(collection, id)
                    out.add(
                        ExplorerEntry(
                            name = name,
                            path = uri.toString(),
                            isDir = false,
                            isSymlink = false,
                            isHidden = name.startsWith('.'),
                            sizeBytes = size,
                            modifiedMs = (modSec * 1000L).takeIf { modSec > 0L },
                            extension = ext,
                            category = forcedCategory ?: classifyCategory(ext, isDir = false),
                            readonly = true
                        )
                    )
                }
            }
        }
        return out
    }

    private fun searchTier2(
        request: ExplorerSearchRequest,
        onCancelToken: (ExplorerCancelToken) -> Unit,
        onBatch: (hits: List<ExplorerSearchHit>, scanned: Long) -> Unit
    ): ExplorerResult<ExplorerSearchSummary> {
        val t0 = System.currentTimeMillis()
        val cancelled = AtomicBoolean(false)
        onCancelToken(object : ExplorerCancelToken {
            override fun cancel() {
                cancelled.set(true)
            }
        })
        val q = request.query.trim().lowercase(Locale.US)
        val pool = ArrayList<ExplorerEntry>()
        val targetRoots = request.roots.ifEmpty { listOf(TIER2_DOWNLOADS, TIER2_IMAGES, TIER2_VIDEOS, TIER2_AUDIO) }
        for (root in targetRoots) {
            if (cancelled.get()) break
            when (root) {
                TIER2_DOWNLOADS -> pool.addAll(queryTier2Downloads())
                TIER2_IMAGES -> if (hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    pool.addAll(queryMediaStoreCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ExplorerCategory.IMAGES))
                }
                TIER2_VIDEOS -> if (hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    pool.addAll(queryMediaStoreCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ExplorerCategory.VIDEOS))
                }
                TIER2_AUDIO -> if (hasPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    pool.addAll(queryMediaStoreCollection(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ExplorerCategory.AUDIO))
                }
            }
        }
        val hits = ArrayList<ExplorerSearchHit>()
        for (entry in pool) {
            if (cancelled.get()) break
            if (!request.showHidden && entry.isHidden) continue
            if (request.category != ExplorerCategory.ALL) {
                if (request.category == ExplorerCategory.FOLDERS && !entry.isDir) continue
                if (request.category != ExplorerCategory.FOLDERS && entry.category != request.category) continue
            }
            val nameLower = entry.name.lowercase(Locale.US)
            val idx = if (q.isEmpty()) 0 else nameLower.indexOf(q)
            if (idx >= 0) {
                val score = when {
                    q.isEmpty() -> 1
                    nameLower == q -> 1000
                    idx == 0 -> 800
                    else -> 500
                }
                val matchIndices = if (q.isEmpty()) emptyList() else (idx until (idx + q.length)).toList()
                hits.add(ExplorerSearchHit(entry = entry, score = score, matchIndices = matchIndices))
                if (hits.size >= request.maxResults) break
            }
        }
        hits.sortByDescending { it.score }
        if (hits.isNotEmpty() && !cancelled.get()) {
            onBatch(hits.toList(), pool.size.toLong())
        }
        return ExplorerResult.Ok(
            ExplorerSearchSummary(
                hits = hits,
                totalHits = hits.size,
                scanned = pool.size.toLong(),
                skippedUnreadable = 0L,
                elapsedMs = (System.currentTimeMillis() - t0).coerceAtLeast(0L),
                truncated = hits.size >= request.maxResults,
                cancelled = cancelled.get()
            )
        )
    }

    private fun queryContentUriDetails(rawUri: String): ExplorerResult<ExplorerDetails> {
        val uri = runCatching { Uri.parse(rawUri) }.getOrNull()
            ?: return ExplorerResult.Err("invalid_path", "Invalid content URI")
        if (!UriSecurity.isSafeShareUri(appContext, uri)) {
            return ExplorerResult.Err("permission_denied", "Blocked unsafe content URI")
        }
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        var size = 0L
        var modMs: Long? = null
        val mime = appContext.contentResolver.getType(uri) ?: "application/octet-stream"
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED
                ),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1).coerceAtLeast(0L)
                    if (!c.isNull(2)) modMs = (c.getLong(2) * 1000L).takeIf { it > 0L }
                }
            }
        }
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        val entry = ExplorerEntry(
            name = name,
            path = rawUri,
            isDir = false,
            isSymlink = false,
            isHidden = name.startsWith('.'),
            sizeBytes = size,
            modifiedMs = modMs,
            extension = ext,
            category = classifyCategory(ext, isDir = false),
            readonly = true
        )
        return ExplorerResult.Ok(
            ExplorerDetails(
                entry = entry,
                mimeHint = mime
            )
        )
    }

    // ------------------------------------------------------------------------
    // Helpers & Security Guards
    // ------------------------------------------------------------------------

    private fun validateAccessibleLocalPath(rawPath: String): ExplorerResult.Err? {
        if (rawPath.isBlank()) return ExplorerResult.Err("invalid_path", "Path must not be empty")
        if (isRestrictedAndroidPath(rawPath)) {
            return ExplorerResult.Err("permission_denied", RESTRICTED_BY_ANDROID_MSG)
        }
        val forbidden = collectForbiddenRoots(appContext)
        if (isForbiddenSystemOrPrivatePath(rawPath, forbidden)) {
            return ExplorerResult.Err("permission_denied", "Access to system or private app directories is blocked.")
        }
        return null
    }

    private fun isInsideGlideDropDir(rawPath: String): Boolean {
        val gd = runCatching {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "GlideDrop").canonicalPath
        }.getOrNull() ?: return false
        val canonical = runCatching { File(rawPath).canonicalPath }.getOrNull() ?: return false
        return UriSecurity.isPathInsideAnyRoot(canonical, listOf(gd))
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun scanMediaPaths(paths: List<String>) {
        if (paths.isEmpty()) return
        runCatching {
            MediaScannerConnection.scanFile(appContext, paths.toTypedArray(), null, null)
        }
    }

    companion object {
        const val RESTRICTED_BY_ANDROID_MSG = "Restricted by Android"
        const val TIER2_PREFIX = "tier2://"
        const val TIER2_DOWNLOADS = "tier2://downloads"
        const val TIER2_IMAGES = "tier2://images"
        const val TIER2_VIDEOS = "tier2://videos"
        const val TIER2_AUDIO = "tier2://audio"

        private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "tiff", "tif", "svg", "ico", "avif")
        private val VIDEO_EXTS = setOf("mp4", "mov", "mkv", "avi", "webm", "wmv", "flv", "m4v", "3gp", "mpg", "mpeg", "ts", "mts")
        private val DOC_EXTS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "rtf", "csv", "tsv", "odt", "ods", "odp", "json", "xml", "html", "htm", "epub", "log")
        private val AUDIO_EXTS = setOf("mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "wma", "aiff", "mid", "amr")
        private val ARCHIVE_EXTS = setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "zst", "dmg", "iso", "apk", "xapk")

        fun hasMediaPermissions(context: Context): Boolean {
            val perms = if (Build.VERSION.SDK_INT >= 33) {
                listOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_AUDIO
                )
            } else {
                listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            return perms.any {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        }

        fun collectForbiddenRoots(context: Context): Set<String> {
            val forbidden = linkedSetOf("/proc", "/sys", "/dev")
            runCatching { File(context.applicationInfo.dataDir).canonicalPath }.getOrNull()?.let { forbidden += it }
            runCatching { context.filesDir.canonicalPath }.getOrNull()?.let { forbidden += it }
            runCatching { context.cacheDir.canonicalPath }.getOrNull()?.let { forbidden += it }
            runCatching { context.codeCacheDir.canonicalPath }.getOrNull()?.let { forbidden += it }
            runCatching { context.noBackupFilesDir.canonicalPath }.getOrNull()?.let { forbidden += it }
            runCatching { context.dataDir.canonicalPath }.getOrNull()?.let { forbidden += it }
            runCatching { context.createDeviceProtectedStorageContext().dataDir.canonicalPath }.getOrNull()?.let { forbidden += it }
            return forbidden
        }

        /**
         * Returns true for `/Android/data` and `/Android/obb` (and descendants) on primary or removable storage.
         */
        internal fun isRestrictedAndroidPath(rawPath: String): Boolean {
            fun matches(p: String): Boolean {
                val norm = p.replace('\\', '/').trimEnd('/').lowercase(Locale.US)
                return norm.contains("/android/data/") ||
                    norm.endsWith("/android/data") ||
                    norm.contains("/android/obb/") ||
                    norm.endsWith("/android/obb")
            }
            if (matches(rawPath)) return true
            val canonical = runCatching { File(rawPath).canonicalPath }.getOrNull()
            return canonical != null && matches(canonical)
        }

        /**
         * Returns true if `rawPath` (or its canonical target) sits inside `/proc`, `/sys`, or any app private root.
         */
        internal fun isForbiddenSystemOrPrivatePath(
            rawPath: String,
            forbiddenCanonicalRoots: Collection<String>
        ): Boolean {
            if (rawPath.isBlank()) return true
            val normRaw = rawPath.replace('\\', '/').trimEnd('/')
            if (UriSecurity.isPathInsideAnyRoot(normRaw, forbiddenCanonicalRoots)) return true
            val canonical = runCatching { File(rawPath).canonicalPath }.getOrNull() ?: return true
            return UriSecurity.isPathInsideAnyRoot(canonical, forbiddenCanonicalRoots)
        }

        internal fun mapNativeErrorMessage(code: String, message: String, path: String): String {
            if (code == "permission_denied" && isRestrictedAndroidPath(path)) {
                return RESTRICTED_BY_ANDROID_MSG
            }
            if (code == "permission_denied" && message.contains("Permission denied", ignoreCase = true) && isRestrictedAndroidPath(message)) {
                return RESTRICTED_BY_ANDROID_MSG
            }
            return message
        }

        private fun classifyCategory(ext: String, isDir: Boolean): ExplorerCategory = when {
            isDir -> ExplorerCategory.FOLDERS
            ext in IMAGE_EXTS -> ExplorerCategory.IMAGES
            ext in VIDEO_EXTS -> ExplorerCategory.VIDEOS
            ext in DOC_EXTS -> ExplorerCategory.DOCUMENTS
            ext in AUDIO_EXTS -> ExplorerCategory.AUDIO
            ext in ARCHIVE_EXTS -> ExplorerCategory.ARCHIVES
            else -> ExplorerCategory.ALL
        }

        private fun ExplorerCategory.toFsCategory(): NativeFileExplorerEngine.FsCategory = when (this) {
            ExplorerCategory.ALL -> NativeFileExplorerEngine.FsCategory.ALL
            ExplorerCategory.IMAGES -> NativeFileExplorerEngine.FsCategory.IMAGES
            ExplorerCategory.VIDEOS -> NativeFileExplorerEngine.FsCategory.VIDEOS
            ExplorerCategory.DOCUMENTS -> NativeFileExplorerEngine.FsCategory.DOCUMENTS
            ExplorerCategory.AUDIO -> NativeFileExplorerEngine.FsCategory.AUDIO
            ExplorerCategory.ARCHIVES -> NativeFileExplorerEngine.FsCategory.ARCHIVES
            ExplorerCategory.FOLDERS -> NativeFileExplorerEngine.FsCategory.FOLDERS
        }

        private fun ExplorerSortField.toFsSortField(): NativeFileExplorerEngine.FsSortField = when (this) {
            ExplorerSortField.NAME -> NativeFileExplorerEngine.FsSortField.NAME
            ExplorerSortField.SIZE -> NativeFileExplorerEngine.FsSortField.SIZE
            ExplorerSortField.MODIFIED -> NativeFileExplorerEngine.FsSortField.MODIFIED
            ExplorerSortField.TYPE -> NativeFileExplorerEngine.FsSortField.TYPE
        }

        private fun ExplorerSortOrder.toFsSortOrder(): NativeFileExplorerEngine.FsSortOrder = when (this) {
            ExplorerSortOrder.ASC -> NativeFileExplorerEngine.FsSortOrder.ASC
            ExplorerSortOrder.DESC -> NativeFileExplorerEngine.FsSortOrder.DESC
        }

        private fun NativeFileExplorerEngine.FsCategory.toExplorerCategory(): ExplorerCategory = when (this) {
            NativeFileExplorerEngine.FsCategory.ALL -> ExplorerCategory.ALL
            NativeFileExplorerEngine.FsCategory.IMAGES -> ExplorerCategory.IMAGES
            NativeFileExplorerEngine.FsCategory.VIDEOS -> ExplorerCategory.VIDEOS
            NativeFileExplorerEngine.FsCategory.DOCUMENTS -> ExplorerCategory.DOCUMENTS
            NativeFileExplorerEngine.FsCategory.AUDIO -> ExplorerCategory.AUDIO
            NativeFileExplorerEngine.FsCategory.ARCHIVES -> ExplorerCategory.ARCHIVES
            NativeFileExplorerEngine.FsCategory.FOLDERS -> ExplorerCategory.FOLDERS
        }

        private fun NativeFileExplorerEngine.FsEntry.toExplorerEntry(): ExplorerEntry = ExplorerEntry(
            name = name,
            path = path,
            isDir = isDir,
            isSymlink = isSymlink,
            isHidden = isHidden,
            sizeBytes = sizeBytes,
            modifiedMs = modifiedMs,
            extension = extension,
            category = category.toExplorerCategory(),
            readonly = readonly
        )

        private fun NativeFileExplorerEngine.FsSearchHit.toExplorerSearchHit(): ExplorerSearchHit =
            ExplorerSearchHit(
                entry = entry.toExplorerEntry(),
                score = score,
                matchIndices = matchIndices
            )

        private fun NativeFileExplorerEngine.FsDetails.toExplorerDetails(): ExplorerDetails =
            ExplorerDetails(
                entry = entry.toExplorerEntry(),
                canonicalPath = canonicalPath,
                symlinkTarget = symlinkTarget,
                createdMs = createdMs,
                accessedMs = accessedMs,
                itemCount = itemCount,
                permissionsMode = permissionsMode,
                mimeHint = mimeHint
            )
    }
}
