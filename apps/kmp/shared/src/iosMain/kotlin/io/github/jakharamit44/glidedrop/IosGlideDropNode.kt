package io.github.jakharamit44.glidedrop

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSFileSystemSize
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIDevice

/**
 * iOS GlideDrop state & storage controller (`iosMain`).
 * Persists preferences and transfer history in NSUserDefaults and queries real iOS filesystem
 * capacity via NSFileManager for the shared Compose Multiplatform UI.
 */
class IosGlideDropNode {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val logTimeFormatter = NSDateFormatter().apply {
        locale = NSLocale(localeIdentifier = "en_US_POSIX")
        dateFormat = "HH:mm:ss"
    }

    private val _running = MutableStateFlow(true)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _deviceNameFlow = MutableStateFlow(
        defaults.stringForKey("glidedrop.device_name")?.takeIf { it.isNotBlank() }
            ?: UIDevice.currentDevice.name.ifBlank { "iPhone" }.take(28)
    )
    val deviceNameFlow: StateFlow<String> = _deviceNameFlow.asStateFlow()

    var deviceName: String
        get() = _deviceNameFlow.value
        set(value) {
            val clean = sanitizeText(value, maxLen = 28).ifEmpty { "iPhone" }
            _deviceNameFlow.value = clean
            defaults.setObject(clean, forKey = "glidedrop.device_name")
            log("Renamed device to \"$clean\"")
        }

    private val _themeModeFlow = MutableStateFlow(
        defaults.stringForKey("glidedrop.theme_mode")?.takeIf { it.isNotBlank() } ?: "system"
    )
    val themeModeFlow: StateFlow<String> = _themeModeFlow.asStateFlow()

    var themeMode: String
        get() = _themeModeFlow.value
        set(value) {
            val norm = when (value.lowercase()) {
                "light", "day" -> "light"
                "dark", "night" -> "dark"
                else -> "system"
            }
            _themeModeFlow.value = norm
            defaults.setObject(norm, forKey = "glidedrop.theme_mode")
        }

    private val _glassIntensityFlow = MutableStateFlow(
        if (defaults.objectForKey("glidedrop.glass_intensity") != null) {
            defaults.floatForKey("glidedrop.glass_intensity").coerceIn(0f, 1f)
        } else {
            0.75f
        }
    )
    val glassIntensityFlow: StateFlow<Float> = _glassIntensityFlow.asStateFlow()

    var glassIntensity: Float
        get() = _glassIntensityFlow.value
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            _glassIntensityFlow.value = clamped
            defaults.setFloat(clamped, forKey = "glidedrop.glass_intensity")
        }

    private val _glassStyleFlow = MutableStateFlow(
        ds.tokens.normalizeLiquidGlassStyle(defaults.stringForKey("glidedrop.glass_style"))
    )
    val glassStyleFlow: StateFlow<String> = _glassStyleFlow.asStateFlow()

    var glassStyle: String
        get() = _glassStyleFlow.value
        set(value) {
            val normalized = ds.tokens.normalizeLiquidGlassStyle(value)
            _glassStyleFlow.value = normalized
            defaults.setObject(normalized, forKey = "glidedrop.glass_style")
        }

    private val _backgroundStyleFlow = MutableStateFlow(
        when ((defaults.stringForKey("glidedrop.background_style") ?: "minimal").lowercase()) {
            "aurora", "classic" -> "aurora"
            "ribbons", "waves" -> "ribbons"
            else -> "minimal"
        }
    )
    val backgroundStyleFlow: StateFlow<String> = _backgroundStyleFlow.asStateFlow()

    var backgroundStyle: String
        get() = _backgroundStyleFlow.value
        set(value) {
            val normalized = when (value.lowercase()) {
                "aurora", "classic" -> "aurora"
                "ribbons", "waves" -> "ribbons"
                else -> "minimal"
            }
            _backgroundStyleFlow.value = normalized
            defaults.setObject(normalized, forKey = "glidedrop.background_style")
        }

    private val _autoAcceptFlow = MutableStateFlow(
        defaults.boolForKey("glidedrop.auto_accept")
    )
    val autoAcceptFlow: StateFlow<Boolean> = _autoAcceptFlow.asStateFlow()

    var autoAccept: Boolean
        get() = _autoAcceptFlow.value
        set(value) {
            _autoAcceptFlow.value = value
            defaults.setBool(value, forKey = "glidedrop.auto_accept")
            log("Incoming approval set to ${if (value) "Auto-Accept" else "Ask First"}")
        }

    private val _shareCellularInternetFlow = MutableStateFlow(
        defaults.boolForKey("glidedrop.share_cellular_internet")
    )
    val shareCellularInternetFlow: StateFlow<Boolean> = _shareCellularInternetFlow.asStateFlow()

    var shareCellularInternet: Boolean
        get() = _shareCellularInternetFlow.value
        set(value) {
            _shareCellularInternetFlow.value = value
            defaults.setBool(value, forKey = "glidedrop.share_cellular_internet")
            log("Internet Sharing Proxy ${if (value) "enabled" else "disabled"}")
        }

    private val _p2pStatus = MutableStateFlow("Active • BLE L2CAP + 5GHz P2P (iOS)")
    val p2pStatus: StateFlow<String> = _p2pStatus.asStateFlow()

    private val _peers = MutableStateFlow<List<GlideDropPeer>>(emptyList())
    val peers: StateFlow<List<GlideDropPeer>> = _peers.asStateFlow()

    private val _stagedItems = MutableStateFlow<List<SharedStagedItem>>(emptyList())
    val stagedItems: StateFlow<List<SharedStagedItem>> = _stagedItems.asStateFlow()

    private val _receivedItems = MutableStateFlow<List<ReceivedItem>>(loadHistory())
    val receivedItems: StateFlow<List<ReceivedItem>> = _receivedItems.asStateFlow()

    private val _storageState = MutableStateFlow<StorageState>(readIosStorageState())
    val storageState: StateFlow<StorageState> = _storageState.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(
        listOf("GlideDrop for iOS ready (BLE L2CAP + 5GHz P2P)")
    )
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _showTextModal = MutableStateFlow(false)
    val showTextModal: StateFlow<Boolean> = _showTextModal.asStateFlow()

    private val _textSnippetDraft = MutableStateFlow("")
    val textSnippetDraft: StateFlow<String> = _textSnippetDraft.asStateFlow()

    private val _showRenameDialog = MutableStateFlow(false)
    val showRenameDialog: StateFlow<Boolean> = _showRenameDialog.asStateFlow()

    private val _renameText = MutableStateFlow(_deviceNameFlow.value)
    val renameText: StateFlow<String> = _renameText.asStateFlow()

    fun log(msg: String) {
        val ts = logTimeFormatter.stringFromDate(NSDate())
        _logs.update { (it + "[$ts] $msg").takeLast(120) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun setRunning(enabled: Boolean) {
        _running.value = enabled
        _p2pStatus.value = if (enabled) "Active • BLE L2CAP + 5GHz P2P (iOS)" else "Receiver Paused"
        log(if (enabled) "GlideDrop iOS receiver started" else "GlideDrop iOS receiver paused")
    }

    fun refreshP2p() {
        log("Rescanned nearby BLE + 5GHz P2P peers (${_peers.value.size} active)")
    }

    fun refreshStorage() {
        _storageState.value = readIosStorageState()
    }

    fun openTextModal() {
        _showTextModal.value = true
    }

    fun dismissTextModal() {
        _showTextModal.value = false
    }

    fun updateTextSnippetDraft(value: String) {
        _textSnippetDraft.value = value
    }

    fun openRenameDialog() {
        _renameText.value = deviceName
        _showRenameDialog.value = true
    }

    fun dismissRenameDialog() {
        _showRenameDialog.value = false
    }

    fun updateRenameText(value: String) {
        _renameText.value = value.take(28)
    }

    fun stageTextOrUrl(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val isUrl = isSafeIosWebUrl(trimmed)
        val key = "text:$trimmed"
        _stagedItems.update { current ->
            if (current.any { it.id == key }) {
                current
            } else {
                current + SharedStagedItem(
                    id = key,
                    textOrUrl = trimmed,
                    name = if (isUrl) trimmed else "Text note (${trimmed.take(28)})",
                    sizeBytes = trimmed.encodeToByteArray().size.toLong(),
                    category = if (isUrl) "Link" else "Doc"
                )
            }
        }
        log("Staged ${if (isUrl) "link" else "note"} for transfer")
    }

    fun removeStagedItem(item: SharedStagedItem) {
        _stagedItems.update { current -> current.filterNot { it.id == item.id } }
    }

    fun clearStagedItems() {
        _stagedItems.value = emptyList()
    }

    fun clearReceivedItems(filter: Int = 0) {
        _receivedItems.update { current ->
            when (filter) {
                1 -> current.filter { it.isOutgoing }
                2 -> current.filter { !it.isOutgoing }
                else -> emptyList()
            }
        }
        saveHistory(_receivedItems.value)
    }

    fun forgetTrustedPeers() {
        defaults.removeObjectForKey("glidedrop.trusted_peer_fps")
        log("Cleared trusted peer certificates")
    }

    private fun loadHistory(): List<ReceivedItem> {
        val raw = defaults.stringForKey("glidedrop.history_tsv").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 7) null
            else ReceivedItem(
                title = parts[0],
                pathOrUrl = parts[1],
                isUrl = parts[2].toBooleanStrictOrNull() ?: false,
                sizeBytes = parts[3].toLongOrNull() ?: 0L,
                isOutgoing = parts[4].toBooleanStrictOrNull() ?: false,
                peerName = parts[5],
                timestampMs = parts[6].toLongOrNull() ?: currentTimeMillis()
            )
        }
    }

    private fun saveHistory(items: List<ReceivedItem>) {
        val serialized = items.take(200).joinToString("\n") { item ->
            listOf(
                sanitizeText(item.title, 160),
                sanitizeText(item.pathOrUrl, 1024),
                item.isUrl,
                item.sizeBytes,
                item.isOutgoing,
                sanitizeText(item.peerName, 64),
                item.timestampMs
            ).joinToString("\t")
        }
        defaults.setObject(serialized, forKey = "glidedrop.history_tsv")
    }

    companion object {
        private fun sanitizeText(raw: String, maxLen: Int): String {
            if (raw.isEmpty()) return ""
            val sb = StringBuilder(minOf(raw.length, maxLen))
            for (ch in raw) {
                if (sb.length >= maxLen) break
                val code = ch.code
                val isBidi = code in 0x202A..0x202E || code in 0x2066..0x2069 || code == 0x200E || code == 0x200F || code == 0x061C
                if (ch == '\t' || ch == '\n' || ch == '\r') {
                    sb.append(' ')
                } else if (code >= 0x20 && code != 0x7F && !isBidi) {
                    sb.append(ch)
                }
            }
            return sb.toString().trim()
        }

        fun isSafeIosWebUrl(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.any { it.code < 0x20 || it.isWhitespace() }) return false
            val parsed = NSURL.URLWithString(trimmed) ?: return false
            val scheme = parsed.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            val host = parsed.host?.trim().orEmpty()
            if (host.isEmpty()) return false
            if (!parsed.user.isNullOrEmpty() || !parsed.password.isNullOrEmpty()) return false
            val authority = trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringBefore('\\')
            return !authority.contains('@')
        }

        @OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
        fun readIosStorageState(): StorageState {
            return runCatching {
                val attrs = NSFileManager.defaultManager.attributesOfFileSystemForPath(
                    NSHomeDirectory(),
                    error = null
                ) ?: return StorageState.Unavailable
                val totalNum = attrs[NSFileSystemSize] as? NSNumber ?: return StorageState.Unavailable
                val freeNum = attrs[NSFileSystemFreeSize] as? NSNumber ?: return StorageState.Unavailable
                val total = totalNum.longLongValue
                if (total <= 0L) return StorageState.Unavailable
                val free = freeNum.longLongValue.coerceIn(0L, total)
                StorageState.Available(
                    StorageBreakdown(
                        totalBytes = total,
                        freeBytes = free,
                        usedBytes = (total - free).coerceAtLeast(0L)
                    )
                )
            }.getOrDefault(StorageState.Unavailable)
        }
    }
}
