package io.github.jakharamit44.glidedrop

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Environment
import android.provider.MediaStore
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
import android.net.Uri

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
    val roots = ArrayList<String>(3)
    cachedGlideDropRoot?.let { roots += it }
    runCatching { File(appContext.cacheDir, "updates").canonicalPath }.getOrNull()?.let { roots += it }
    runCatching { File(appContext.cacheDir, "qr").canonicalPath }.getOrNull()?.let { roots += it }
    return roots
}

internal fun clearCachedQrShareImage(context: Context) {
    runCatching {
        val qrFile = File(File(context.applicationContext.cacheDir, "qr"), "glidedrop-qr.png")
        if (qrFile.exists()) qrFile.delete()
    }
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

internal fun openExternalFileAsync(
    scope: CoroutineScope,
    context: Context,
    rawPath: String,
    onError: (String) -> Unit = {}
) {
    val appContext = context.applicationContext
    scope.launch {
        val resolved = withContext(Dispatchers.IO) {
            runCatching {
                val parsed = rawPath.toUri()
                val uri: Uri
                val extSource: String
                if (parsed.scheme.equals("content", ignoreCase = true)) {
                    if (!UriSecurity.isSafeShareUri(appContext, parsed)) {
                        return@runCatching Result.failure<Pair<Uri, String>>(
                            SecurityException("Blocked unsafe content URI")
                        )
                    }
                    uri = parsed
                    extSource = parsed.lastPathSegment.orEmpty()
                } else {
                    val localPath = resolveLocalFilePath(rawPath)
                        ?: return@runCatching Result.failure(IllegalArgumentException("Invalid file path"))
                    val rawFile = File(localPath)
                    if (Files.isSymbolicLink(rawFile.toPath())) {
                        return@runCatching Result.failure(SecurityException("Refusing to open symbolic link"))
                    }
                    val canonical = rawFile.canonicalFile
                    if (Files.isSymbolicLink(canonical.toPath())) {
                        return@runCatching Result.failure(SecurityException("Refusing to open symbolic link"))
                    }
                    if (!canonical.isFile) {
                        return@runCatching Result.failure(IllegalArgumentException("File does not exist"))
                    }
                    val forbidden = AndroidExplorerRepository.collectForbiddenRoots(appContext)
                    if (UriSecurity.isPathInsideAnyRoot(canonical.path, forbidden) ||
                        !UriSecurity.isSafeShareUri(appContext, Uri.fromFile(canonical))
                    ) {
                        return@runCatching Result.failure(SecurityException("Blocked restricted path"))
                    }
                    uri = FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.fileprovider",
                        canonical
                    )
                    extSource = canonical.name
                }
                val ext = File(extSource.substringBefore('?')).extension.lowercase(Locale.US)
                val mime = appContext.contentResolver.getType(uri)
                    ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                    ?: "*/*"
                Result.success(uri to mime)
            }.getOrElse { err ->
                Result.failure(err)
            }
        }
        resolved.onSuccess { (uri, mime) ->
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(Intent.createChooser(intent, "Open file"))
            }.onFailure { err ->
                onError(err.message ?: "No app available to open this file")
            }
        }.onFailure { err ->
            onError(err.message ?: "Unable to open file")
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

private fun renderQrShareBitmap(url: String): Bitmap {
    val matrix = QrCodeMatrix.encode(url)
    val size = 840
    val qrArea = 660
    val topPad = 76
    val sidePad = (size - qrArea) / 2
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(Color.WHITE)

    val darkPaint = Paint().apply {
        color = Color.parseColor("#0A0F1D")
        style = Paint.Style.FILL
        isAntiAlias = false
    }
    val cell = qrArea.toFloat() / matrix.size.toFloat()
    for (r in 0 until matrix.size) {
        for (c in 0 until matrix.size) {
            if (matrix.isDark(r, c)) {
                val left = sidePad + c * cell
                val top = topPad + r * cell
                canvas.drawRect(left, top, left + cell + 0.5f, top + cell + 0.5f, darkPaint)
            }
        }
    }

    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#006CE0")
        textSize = 30f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("GlideDrop Encrypted Share", size / 2f, 48f, titlePaint)

    val footPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#525866")
        textSize = 24f
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("Scan in GlideDrop or browser · Key stays local", size / 2f, size - 40f, footPaint)
    return bmp
}

internal fun shareQrCodeImageAsync(
    scope: CoroutineScope,
    context: Context,
    url: String
) {
    val appContext = context.applicationContext
    scope.launch {
        val uri = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = renderQrShareBitmap(url)
                val qrDir = File(appContext.cacheDir, "qr").apply { mkdirs() }
                val outFile = File(qrDir, "glidedrop-qr.png")
                outFile.outputStream().buffered().use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                bmp.recycle()
                FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", outFile)
            }.getOrNull()
        }
        if (uri == null) {
            Toast.makeText(context, "Unable to generate QR image", Toast.LENGTH_SHORT).show()
            return@launch
        }
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, url)
                clipData = ClipData.newRawUri("GlideDrop QR", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share GlideDrop QR Code"))
        }.onFailure {
            Toast.makeText(context, "Unable to share QR code", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun saveQrCodeImageToDownloadsAsync(
    scope: CoroutineScope,
    context: Context,
    url: String
) {
    val appContext = context.applicationContext
    scope.launch {
        val saved = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = renderQrShareBitmap(url)
                val resolver = appContext.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "glidedrop-qr-${System.currentTimeMillis() / 1000}.png")
                    put(MediaStore.Downloads.MIME_TYPE, "image/png")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: run {
                        bmp.recycle()
                        return@runCatching false
                    }
                try {
                    val compressed = resolver.openOutputStream(uri, "w")?.buffered()?.use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    } ?: false
                    if (!compressed) throw IllegalStateException("Cannot encode QR image")
                    val updated = resolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                        null,
                        null
                    )
                    if (updated != 1) throw IllegalStateException("Cannot publish QR image")
                    true
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                } finally {
                    bmp.recycle()
                }
            }.getOrDefault(false)
        }
        Toast.makeText(
            context,
            if (saved) "Saved QR image to Downloads/GlideDrop" else "Unable to save QR image",
            Toast.LENGTH_SHORT
        ).show()
    }
}
