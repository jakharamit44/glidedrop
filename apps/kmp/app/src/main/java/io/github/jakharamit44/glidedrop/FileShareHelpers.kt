package io.github.jakharamit44.glidedrop

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private val cachedGlideDropRoot: String? by lazy {
    runCatching {
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "GlideDrop").canonicalPath
    }.getOrNull()
}
private val historyPathValidCache = ConcurrentHashMap<String, Pair<Boolean, Long>>()

internal fun resolveLocalFilePath(rawPath: String): String? {
    val trimmed = rawPath.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("file://", ignoreCase = true)) {
        return runCatching { trimmed.toUri().path }.getOrNull()?.takeIf { it.isNotEmpty() }
    }
    return trimmed
}

internal fun canOpenOrShareHistoryItem(item: ReceivedItem): Boolean {
    if (item.isUrl) return UriSecurity.isSafeWebUrl(item.pathOrUrl)
    if (item.pathOrUrl.startsWith("content://")) return true
    if (item.pathOrUrl.startsWith("file://") || item.pathOrUrl.startsWith("/")) {
        val localPath = resolveLocalFilePath(item.pathOrUrl) ?: return false
        val root = cachedGlideDropRoot ?: return false
        if (!localPath.startsWith("/")) return false
        val now = android.os.SystemClock.elapsedRealtime()
        historyPathValidCache[localPath]?.let { (valid, ts) ->
            if (now - ts < 2_500L) return valid
        }
        val canonicalFile = runCatching { File(localPath).canonicalFile }.getOrNull() ?: return false
        val valid = canonicalFile.exists() && UriSecurity.isPathInsideAnyRoot(canonicalFile.path, listOf(root))
        if (historyPathValidCache.size > 256) historyPathValidCache.clear()
        historyPathValidCache[localPath] = valid to now
        return valid
    }
    return false
}

private fun buildAllowedShareRoots(appContext: Context): List<String> {
    val roots = ArrayList<String>(4)
    cachedGlideDropRoot?.let { roots += it }
    runCatching { appContext.filesDir.canonicalPath }.getOrNull()?.let { roots += it }
    runCatching { appContext.cacheDir.canonicalPath }.getOrNull()?.let { roots += it }
    runCatching { appContext.getExternalFilesDir(null)?.canonicalPath }.getOrNull()?.let { roots += it }
    return roots
}

private suspend fun resolveShareUriAndMime(
    appContext: Context,
    rawPath: String,
    fallbackExtSource: String
) = withContext(Dispatchers.IO) {
    runCatching {
        val parsed = rawPath.toUri()
        val uri = if (parsed.scheme == "content") {
            if (!UriSecurity.isSafeContentAuthority(appContext.packageName, parsed.authority)) {
                return@runCatching null
            }
            parsed
        } else {
            val localPath = resolveLocalFilePath(rawPath) ?: return@runCatching null
            val rawFile = File(localPath)
            if (Files.isSymbolicLink(rawFile.toPath())) return@runCatching null
            val canonical = rawFile.canonicalFile
            if (Files.isSymbolicLink(canonical.toPath())) return@runCatching null
            if (!canonical.exists()) return@runCatching null
            if (!UriSecurity.isPathInsideAnyRoot(canonical.path, buildAllowedShareRoots(appContext))) {
                return@runCatching null
            }
            FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", canonical)
        }
        val ext = File(fallbackExtSource.substringBefore('?')).extension.lowercase(Locale.US)
        val mime = appContext.contentResolver.getType(uri)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "*/*"
        uri to mime
    }.getOrNull()
}

internal fun openFileWithProviderAsync(
    scope: CoroutineScope,
    context: Context,
    path: String,
    fallback: () -> Unit
) {
    val appContext = context.applicationContext
    scope.launch {
        val resolved = resolveShareUriAndMime(appContext, path, path)
        if (resolved == null) {
            fallback()
            return@launch
        }
        val (uri, mime) = resolved
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Open received file"))
        }.onFailure {
            fallback()
        }
    }
}

internal fun shareFileOrUrlAsync(
    scope: CoroutineScope,
    context: Context,
    item: ReceivedItem
) {
    if (item.isUrl) {
        if (!UriSecurity.isSafeWebUrl(item.pathOrUrl)) {
            Toast.makeText(context, "Unable to share link", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, item.pathOrUrl)
            }
            context.startActivity(Intent.createChooser(intent, "Share link"))
        }.onFailure {
            Toast.makeText(context, "Unable to share link", Toast.LENGTH_SHORT).show()
        }
        return
    }
    val appContext = context.applicationContext
    scope.launch {
        val resolved = resolveShareUriAndMime(appContext, item.pathOrUrl, item.title)
        if (resolved == null) {
            Toast.makeText(context, "Unable to share file", Toast.LENGTH_SHORT).show()
            return@launch
        }
        val (uri, mime) = resolved
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("GlideDrop file", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share ${item.title}"))
        }.onFailure {
            Toast.makeText(context, "Unable to share file", Toast.LENGTH_SHORT).show()
        }
    }
}
