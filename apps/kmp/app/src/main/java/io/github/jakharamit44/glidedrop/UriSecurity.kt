package io.github.jakharamit44.glidedrop

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import java.util.Locale

/**
 * Validates peer-supplied URLs and incoming share URIs before acting on them.
 */
object UriSecurity {
    private val ALLOWED_WEB_SCHEMES = setOf("http", "https")

    fun isSafeWebUrl(raw: String): Boolean = GlideDropProtocolCore.isSafeWebUrl(raw)

    fun parseSafeWebUri(raw: String): Uri? {
        val trimmed = raw.trim()
        if (!isSafeWebUrl(trimmed)) return null
        val uri = runCatching { trimmed.toUri() }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme !in ALLOWED_WEB_SCHEMES) return null
        if (!uri.userInfo.isNullOrEmpty() || uri.encodedAuthority?.contains('@') == true) return null
        if (uri.host.isNullOrBlank()) return null
        return uri
    }

    internal fun isPathInsideAnyRoot(
        canonicalPath: String,
        forbiddenCanonicalRoots: Collection<String>
    ): Boolean = GlideDropProtocolCore.isPathInsideAnyRoot(canonicalPath, forbiddenCanonicalRoots)

    internal fun isSafeContentAuthority(packageName: String, authority: String?): Boolean {
        val selfAuthority = "$packageName.fileprovider"
        val auth = authority.orEmpty()
        if (auth.isEmpty() || auth.contains('@')) return false
        return !auth.equals(selfAuthority, ignoreCase = true)
    }

    internal fun collectForbiddenCanonicalRoots(context: Context): Set<String> {
        val forbidden = linkedSetOf("/proc", "/dev")
        runCatching { File(context.applicationInfo.dataDir).canonicalPath }.getOrNull()?.let { forbidden += it }
        runCatching { context.filesDir.canonicalPath }.getOrNull()?.let { forbidden += it }
        runCatching { context.cacheDir.canonicalPath }.getOrNull()?.let { forbidden += it }
        runCatching { context.codeCacheDir.canonicalPath }.getOrNull()?.let { forbidden += it }
        runCatching { context.noBackupFilesDir.canonicalPath }.getOrNull()?.let { forbidden += it }
        runCatching { context.dataDir.canonicalPath }.getOrNull()?.let { forbidden += it }
        runCatching { context.createDeviceProtectedStorageContext().dataDir.canonicalPath }.getOrNull()?.let { forbidden += it }
        return forbidden
    }

    fun isSafeShareUri(context: Context, uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        if (scheme == "content") {
            return isSafeContentAuthority(context.packageName, uri.authority)
        }
        if (scheme == "file") {
            val rawPath = uri.path ?: return false
            val canonical = runCatching { File(rawPath).canonicalPath }.getOrNull() ?: return false
            return !isPathInsideAnyRoot(canonical, collectForbiddenCanonicalRoots(context))
        }
        return false
    }
}
