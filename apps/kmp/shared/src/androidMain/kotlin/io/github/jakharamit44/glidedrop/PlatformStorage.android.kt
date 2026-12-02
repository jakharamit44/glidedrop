package io.github.jakharamit44.glidedrop

import android.content.Context
import android.os.StatFs
import android.os.storage.StorageManager
import java.io.File

actual fun platformAvailableStorageBytes(destDir: File, context: Any?): Long? {
    val ctx = context as? Context
    if (ctx != null) {
        val allocatable = runCatching {
            val sm = ctx.getSystemService(StorageManager::class.java) ?: return@runCatching null
            val uuid = sm.getUuidForPath(destDir)
            sm.getAllocatableBytes(uuid)
        }.getOrNull()
        if (allocatable != null) return allocatable
    }
    return runCatching { StatFs(destDir.absolutePath).availableBytes }.getOrNull()
}
