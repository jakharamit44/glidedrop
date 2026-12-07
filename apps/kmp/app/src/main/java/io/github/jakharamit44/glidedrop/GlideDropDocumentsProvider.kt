package io.github.jakharamit44.glidedrop

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

class GlideDropDocumentsProvider : DocumentsProvider() {

    companion object {
        const val ROOT_ID = "glidedrop_folders"
        const val ROOT_DOC_ID = "."

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_AVAILABLE_BYTES
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )

        fun authority(packageName: String): String = "$packageName.documents"

        internal fun resolveSafeChild(baseDir: File, documentId: String): File? {
            if (documentId.isBlank() || documentId.indexOf('\u0000') >= 0) return null
            val baseCanonical = runCatching { baseDir.canonicalFile }.getOrNull() ?: return null
            if (documentId == ROOT_DOC_ID) {
                return baseCanonical.takeIf { it.exists() } ?: baseCanonical
            }
            if (documentId.startsWith("/") || documentId.startsWith("\\")) return null
            val segments = documentId.split('/', '\\')
            if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
            val targetCanonical = runCatching { File(baseCanonical, documentId).canonicalFile }.getOrNull() ?: return null
            val isSameOrChild = targetCanonical.path == baseCanonical.path ||
                targetCanonical.path.startsWith(baseCanonical.path + File.separator)
            if (!isSameOrChild || !targetCanonical.exists()) return null
            return targetCanonical
        }
    }

    private fun getBaseDir(): File {
        val ctx = requireNotNull(context) { "Provider context missing" }
        val base = ctx.getExternalFilesDir("GlideDrop") ?: File(ctx.filesDir, "GlideDrop")
        if (!base.exists()) base.mkdirs()
        return base
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val baseDir = getBaseDir()
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        result.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC_ID)
            add(Root.COLUMN_TITLE, "GlideDrop")
            add(Root.COLUMN_SUMMARY, "Received folders")
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_IS_CHILD)
            add(Root.COLUMN_AVAILABLE_BYTES, baseDir.usableSpace)
            add(Root.COLUMN_MIME_TYPES, "*/*")
        }
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val file = resolveSafeChild(getBaseDir(), documentId) ?: throw FileNotFoundException(documentId)
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        includeFile(result, documentId, file)
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val parent = resolveSafeChild(getBaseDir(), parentDocumentId)
            ?: throw FileNotFoundException(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException("Not a directory: $parentDocumentId")
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val children = parent.listFiles()
            ?.filter { it.name != ".nomedia" && it.name != ".glidedrop_write_probe" }
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase(Locale.US) }))
            ?: emptyList()
        for (child in children) {
            val childDocId = if (parentDocumentId == ROOT_DOC_ID) {
                child.name
            } else {
                "$parentDocumentId/${child.name}"
            }
            includeFile(result, childDocId, child)
        }
        return result
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        if (mode != "r") throw UnsupportedOperationException("Read-only provider")
        val file = resolveSafeChild(getBaseDir(), documentId) ?: throw FileNotFoundException(documentId)
        if (!file.isFile) throw FileNotFoundException("Not a regular file: $documentId")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun deleteDocument(documentId: String) {
        if (documentId == ROOT_DOC_ID) throw FileNotFoundException("Cannot delete root directory")
        val target = resolveSafeChild(getBaseDir(), documentId) ?: throw FileNotFoundException(documentId)
        if (!target.deleteRecursively()) {
            throw FileNotFoundException("Failed to delete $documentId")
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val base = getBaseDir()
        if (parentDocumentId == ROOT_DOC_ID) {
            return resolveSafeChild(base, documentId) != null
        }
        val parent = resolveSafeChild(base, parentDocumentId) ?: return false
        val child = resolveSafeChild(base, documentId) ?: return false
        return child.path.startsWith(parent.path + File.separator)
    }

    private fun includeFile(cursor: MatrixCursor, docId: String, file: File) {
        val isDir = file.isDirectory
        val mime = if (isDir) {
            Document.MIME_TYPE_DIR
        } else {
            val ext = file.extension.lowercase(Locale.US)
            if (ext.isNotEmpty()) {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            } else {
                "application/octet-stream"
            }
        }
        val flags = if (isDir && docId == ROOT_DOC_ID) 0 else Document.FLAG_SUPPORTS_DELETE
        val displayName = if (docId == ROOT_DOC_ID) "GlideDrop" else file.name
        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, docId)
            add(Document.COLUMN_MIME_TYPE, mime)
            add(Document.COLUMN_DISPLAY_NAME, displayName)
            add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(Document.COLUMN_FLAGS, flags)
            add(Document.COLUMN_SIZE, if (isDir) 0L else file.length())
        }
    }
}
