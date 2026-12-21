package io.github.jakharamit44.glidedrop

import android.content.Context
import android.os.StatFs
import android.os.storage.StorageManager
import java.io.File

actual fun platformAvailableStorageBytes(destDir: File, context: Any?): Long? {
    val statBytes = runCatching { StatFs(destDir.absolutePath).availableBytes }
        .getOrNull()
        ?.takeIf { it >= 0L }
    if (statBytes != null) return statBytes
    val ctx = context as? Context
    if (ctx != null) {
        return runCatching {
            val sm = ctx.getSystemService(StorageManager::class.java) ?: return@runCatching null
            val uuid = sm.getUuidForPath(destDir)
            sm.getAllocatableBytes(uuid)
        }.getOrNull()
    }
    return null
}
