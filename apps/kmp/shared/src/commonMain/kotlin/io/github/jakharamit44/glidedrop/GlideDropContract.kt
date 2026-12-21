package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable

object GlideDropStrings {
    const val APP_NAME = "GlideDrop"
    const val CATEGORIES_TITLE = "Categories"
    const val CATEGORIES_SUBTITLE = "Select files to review before sending"
    const val SCANNING_NEARBY_TOAST = "Scanning nearby BLE + 5GHz P2P\u2026"
    const val STORAGE_UNAVAILABLE = "Storage unavailable"
    const val INVALID_URL_TOAST = "Blocked unsupported URL scheme"
}

@Immutable
data class SharedStagedItem(
    val id: String,
    val localPathOrUri: String? = null,
    val textOrUrl: String? = null,
    val name: String,
    val sizeBytes: Long,
    val category: String,
    val isFolder: Boolean = false,
    val fileCount: Int = 1,
    val subfolderCount: Int = 0
)

@Immutable
data class StorageBreakdown(
    val totalBytes: Long,
    val freeBytes: Long,
    val usedBytes: Long
)

sealed interface StorageState {
    data object Loading : StorageState
    data class Available(val breakdown: StorageBreakdown) : StorageState
    data object Unavailable : StorageState
}

enum class PeerProtocolFamily {
    GLIDEDROP,
    LOCALSEND_V2,
    QUICK_SHARE
}

@Immutable
data class GlideDropPeer(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val rssi: Int = -48,
    val transport: String = "5GHz P2P • BLE",
    val lastSeenMs: Long = currentTimeMillis(),
    val routes: PeerRouteSnapshot? = null,
    val protocolFamily: PeerProtocolFamily = PeerProtocolFamily.GLIDEDROP,
    val badgeLabel: String? = null,
    val httpUnencrypted: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GlideDropPeer) return false
        return id == other.id &&
            name == other.name &&
            host == other.host &&
            port == other.port &&
            rssi == other.rssi &&
            transport == other.transport &&
            routes == other.routes &&
            protocolFamily == other.protocolFamily &&
            badgeLabel == other.badgeLabel &&
            httpUnencrypted == other.httpUnencrypted
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + host.hashCode()
        result = 31 * result + port
        result = 31 * result + rssi
        result = 31 * result + transport.hashCode()
        result = 31 * result + (routes?.hashCode() ?: 0)
        result = 31 * result + protocolFamily.hashCode()
        result = 31 * result + (badgeLabel?.hashCode() ?: 0)
        result = 31 * result + httpUnencrypted.hashCode()
        return result
    }
}

@Immutable
data class ReceivedItem(
    val title: String,
    val pathOrUrl: String,
    val isUrl: Boolean,
    val sizeBytes: Long = 0L,
    val isOutgoing: Boolean = false,
    val peerName: String = "Nearby Peer",
    val timestampMs: Long = currentTimeMillis(),
    val textContent: String? = null
)

@Immutable
data class TransferProgress(
    val label: String,
    val percent: Int,
    val doneBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = 0L,
    val fileCount: Int = 1,
    val isSending: Boolean = false,
    val isConnecting: Boolean = false,
    val phase: String = "",
    val peerName: String = "",
    val verificationCode: String? = null,
    val verificationHint: String? = null
)

data class SharedIncomingAsk(
    val senderName: String,
    val summary: String,
    val fileNames: List<String> = emptyList(),
    val totalBytes: Long = 0L,
    val verificationCode: String? = null,
    val canRememberPeer: Boolean = false,
    val detailHint: String? = null,
    val isQuickShare: Boolean = false,
    val onRespond: (accepted: Boolean, rememberPeer: Boolean) -> Unit
)

expect fun currentTimeMillis(): Long
expect fun platformHourOfDay(): Int
expect fun formatTransferTimestamp(timestampMs: Long): String
expect fun startOfLocalDayMillis(nowMs: Long = currentTimeMillis()): Long

enum class GlideWindowClass {
    COMPACT,
    MEDIUM,
    EXPANDED
}

fun resolveWindowClass(widthDp: Float): GlideWindowClass = when {
    widthDp < 600f -> GlideWindowClass.COMPACT
    widthDp < 840f -> GlideWindowClass.MEDIUM
    else -> GlideWindowClass.EXPANDED
}

fun historyDateBucketShared(timestampMs: Long, startOfTodayMs: Long): String {
    val startOfYesterdayMs = startOfTodayMs - 86_400_000L
    return when {
        timestampMs >= startOfTodayMs -> "Today"
        timestampMs >= startOfYesterdayMs -> "Yesterday"
        else -> "Earlier"
    }
}

@Composable
expect fun rememberPlatformAnimatorsEnabled(): Boolean

private fun safePrefix(text: String, maxChars: Int): String {
    var end = maxChars.coerceIn(0, text.length)
    if (end > 0 && end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) {
        end -= 1
    }
    return text.substring(0, end)
}

private fun safeSuffix(text: String, maxChars: Int): String {
    var start = (text.length - maxChars.coerceAtLeast(0)).coerceIn(0, text.length)
    if (start > 0 && start < text.length && text[start - 1].isHighSurrogate() && text[start].isLowSurrogate()) {
        start += 1
    }
    return text.substring(start)
}

fun middleTruncateShared(text: String, maxChars: Int = 34): String {
    if (text.length <= maxChars) return text
    val dotIdx = text.lastIndexOf('.')
    if (dotIdx in 2 until text.length - 1 && (text.length - dotIdx) <= 10) {
        val ext = text.substring(dotIdx)
        val stemBudget = (maxChars - ext.length - 1).coerceAtLeast(6)
        val head = (stemBudget * 2 / 3).coerceAtLeast(4)
        val tail = (stemBudget - head).coerceAtLeast(2)
        val stem = text.substring(0, dotIdx)
        return safePrefix(stem, head) + "\u2026" + safeSuffix(stem, tail) + ext
    }
    val keepStart = (maxChars * 3 / 5).coerceAtLeast(6)
    val keepEnd = (maxChars - 1 - keepStart).coerceAtLeast(4)
    return safePrefix(text, keepStart) + "\u2026" + safeSuffix(text, keepEnd)
}

fun timeOfDayGreetingShared(hour: Int = platformHourOfDay()): String {
    return when (hour) {
        in 5..11 -> "Good Morning"
        in 12..16 -> "Good Afternoon"
        in 17..21 -> "Good Evening"
        else -> "Ready to Share"
    }
}

fun classifyFileCategoryShared(name: String, isUrl: Boolean = false): String {
    if (isUrl) return "Link"
    return when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp", "svg" -> "Image"
        "mp4", "mkv", "mov", "avi", "webm", "m4v", "ts" -> "Video"
        "mp3", "m4a", "flac", "wav", "aac", "ogg", "opus" -> "Audio"
        "pdf", "doc", "docx", "txt", "md", "rtf", "xls", "xlsx", "ppt", "pptx", "csv", "json" -> "Doc"
        else -> "File"
    }
}

private fun formatFixedDecimals(value: Double, decimals: Int): String {
    if (decimals <= 0) {
        return kotlin.math.round(value).toLong().toString()
    }
    var factor = 1L
    repeat(decimals) { factor *= 10L }
    val scaled = kotlin.math.round(value * factor.toDouble()).toLong()
    val whole = scaled / factor
    val frac = kotlin.math.abs(scaled % factor).toString().padStart(decimals, '0')
    return "$whole.$frac"
}

fun formatBytesShared(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> "${formatFixedDecimals(bytes / gb, 2)} GB"
        bytes >= mb -> "${formatFixedDecimals(bytes / mb, 1)} MB"
        bytes >= kb -> "${formatFixedDecimals(bytes / kb, 1)} KB"
        else -> "$bytes B"
    }
}

fun formatSpeedShared(bps: Long): String {
    if (bps <= 0L) return "0 Mbps"
    val bitsPerSec = bps.toDouble() * 8.0
    val kbps = 1_000.0
    val mbps = 1_000_000.0
    val gbps = 1_000_000_000.0
    return when {
        bitsPerSec >= gbps -> "${formatFixedDecimals(bitsPerSec / gbps, 2)} Gbps"
        bitsPerSec >= mbps -> "${formatFixedDecimals(bitsPerSec / mbps, 1)} Mbps"
        bitsPerSec >= kbps -> "${formatFixedDecimals(bitsPerSec / kbps, 1)} Kbps"
        else -> "${bitsPerSec.toLong()} bps"
    }
}

fun formatDurationShared(seconds: Long): String {
    if (seconds <= 0L) return ""
    return when {
        seconds < 60L -> "${seconds}s"
        seconds < 3600L -> {
            val m = seconds / 60L
            val s = seconds % 60L
            if (s == 0L) "${m}m" else "${m}m ${s}s"
        }
        else -> {
            val h = seconds / 3600L
            val m = (seconds % 3600L) / 60L
            if (m == 0L) "${h}h" else "${h}h ${m}m"
        }
    }
}

fun formatGigabytes1Decimal(gb: Double): String = "${formatFixedDecimals(gb, 1)} GB"
fun formatGigabytes0Decimal(gb: Double): String = "${formatFixedDecimals(gb, 0)} GB"

@Immutable
data class SharedBrowserShareState(
    val active: Boolean = false,
    val roomId: String = "",
    val localUrl: String = "",
    val localCertPin: String = "",
    val wanUrl: String = "",
    val relayConfigured: Boolean = false,
    val relayStatus: String = "",
    val statusText: String = "",
    val errorText: String? = null,
    val fileCount: Int = 0,
    val totalBytes: Long = 0L,
    val bytesSent: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val connectedBrowsers: Int = 0,
    val pinProtected: Boolean = false
)

@Immutable
data class SharedAvailableUpdate(
    val latestVersion: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val assetName: String,
    val assetSizeBytes: Long
)

@Immutable
data class SharedAppUpdateUiState(
    val checking: Boolean = false,
    val autoCheckEnabled: Boolean = true,
    val statusMessage: String? = null,
    val availableUpdate: SharedAvailableUpdate? = null,
    val downloadPercent: Int? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val verifying: Boolean = false,
    val readyToInstall: Boolean = false,
    val errorMessage: String? = null
)

enum class SharedQrReceivePhase {
    IDLE,
    CONFIRM_CUSTOM_RELAY,
    CONNECTING,
    PIN_REQUIRED,
    VERIFYING_PIN,
    READY,
    DOWNLOADING,
    COMPLETED,
    ERROR
}

private val HTTP_UNENCRYPTED_TOKEN_REGEX = Regex("""\bHTTP\b""")

fun isUnencryptedLocalSendPeer(peer: GlideDropPeer): Boolean {
    if (peer.httpUnencrypted) return true
    if (peer.protocolFamily != PeerProtocolFamily.LOCALSEND_V2) return false
    val routes = peer.routes
    if (routes != null && routes.localSendPort > 0 && !routes.localSendHttps) return true
    return HTTP_UNENCRYPTED_TOKEN_REGEX.containsMatchIn(peer.transport.uppercase())
}

fun incomingConsentBodyText(ask: SharedIncomingAsk): String {
    if (ask.isQuickShare) {
        return "Verify this 4-digit Quick Share PIN matches the sender."
    }
    val customHint = ask.detailHint?.trim()?.takeIf { it.isNotEmpty() }
    if (customHint != null) {
        return customHint
    }
    return "${ask.senderName} wants to open a verified 5 GHz Wi-Fi Direct link. Allow only if this code matches ${ask.senderName}."
}

fun receivedItemCopyPayload(item: ReceivedItem): String {
    return item.textContent?.takeIf { it.isNotBlank() }
        ?: if (item.isUrl && item.pathOrUrl.isNotBlank()) item.pathOrUrl else item.title
}

@Immutable
data class SharedQrReceiveFile(
    val index: Int,
    val name: String,
    val sizeBytes: Long
)

@Immutable
data class SharedQrReceiveState(
    val active: Boolean = false,
    val phase: SharedQrReceivePhase = SharedQrReceivePhase.IDLE,
    val mode: String = "wan",
    val senderName: String = "",
    val customRelayHost: String = "",
    val files: List<SharedQrReceiveFile> = emptyList(),
    val downloadedIndices: Set<Int> = emptySet(),
    val activeFileIndex: Int? = null,
    val bytesReceived: Long = 0L,
    val totalTargetBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val statusText: String = "",
    val errorText: String? = null,
    val remainingPinAttempts: Int? = null
)
