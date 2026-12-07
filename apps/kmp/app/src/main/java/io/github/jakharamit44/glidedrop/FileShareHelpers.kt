package io.github.jakharamit44.glidedrop

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
        if (!UriSecurity.isPathInsideAnyRoot(localPath, listOf(root)) && !localPath.startsWith("/")) {
            return false
        }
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

internal fun openFileWithProviderAsync(
    scope: CoroutineScope,
    context: Context,
    path: String,
    fallback: () -> Unit
) {
    val appContext = context.applicationContext
    scope.launch {
        val resolved = withContext(Dispatchers.IO) {
            runCatching {
                val contentUri = path.toUri().takeIf { it.scheme == "content" }
                val uri = contentUri ?: run {
                    val localPath = resolveLocalFilePath(path) ?: return@runCatching null
                    val file = File(localPath)
                    if (!file.exists()) return@runCatching null
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
                }
                val ext = File(path.substringBefore('?')).extension.lowercase(Locale.US)
                val mime = appContext.contentResolver.getType(uri)
                    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    ?: "*/*"
                uri to mime
            }.getOrNull()
        }
        if (resolved == null) {
            fallback()
            return@launch
        }
        val (uri, mime) = resolved
        val docAuthority = GlideDropDocumentsProvider.authority(appContext.packageName)
        if (uri.authority == docAuthority || mime == DocumentsContract.Document.MIME_TYPE_DIR) {
            val openedDir = runCatching {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
                context.startActivity(intent)
            }.isSuccess || runCatching {
                val rootUri = DocumentsContract.buildRootUri(docAuthority, GlideDropDocumentsProvider.ROOT_ID)
                val intent = Intent(Intent.ACTION_VIEW, rootUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.isSuccess
            if (!openedDir) fallback()
            return@launch
        }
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
        val resolved = withContext(Dispatchers.IO) {
            runCatching {
                val uri = item.pathOrUrl.toUri().takeIf { it.scheme == "content" } ?: run {
                    val localPath = resolveLocalFilePath(item.pathOrUrl) ?: return@runCatching null
                    val file = File(localPath)
                    if (!file.exists()) return@runCatching null
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
                }
                val mime = appContext.contentResolver.getType(uri)
                    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                        File(item.title).extension.lowercase(Locale.US)
                    ) ?: "*/*"
                uri to mime
            }.getOrNull()
        }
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
