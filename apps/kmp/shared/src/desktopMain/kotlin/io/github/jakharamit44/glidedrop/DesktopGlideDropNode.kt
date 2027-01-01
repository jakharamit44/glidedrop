package io.github.jakharamit44.glidedrop

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.awt.Desktop

/**
 * Cross-platform Desktop GlideDrop Engine for Windows, macOS, and Linux.
 * Implements the GlideDrop wire protocol (W2P2 v3 ECDH P-256 + HKDF-SHA256,
 * mTLS SHA-256 certificate pinning, Apple bplist00 + 64-bit 070764/070707 CPIO/DVZip streaming,
 * UDP P2P discovery & keepalive, and macOS glidedrop-daemon bridge).
 */
class DesktopGlideDropNode(
    val stateDir: File = File(System.getProperty("user.home") ?: ".", ".glidedrop"),
    val downloadsDir: File = File(File(System.getProperty("user.home") ?: ".", "Downloads"), "GlideDrop")
) : Closeable {

    companion object {
        private val LOG_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
        const val DISCOVERY_UDP_PORT = 52388
        const val PEER_TTL_MS = 30_000L
        const val P2P_UPGRADE_MIN_BYTES = 4_194_304L
        private const val PROGRESS_EMIT_INTERVAL_NS = 150_000_000L
        private const val CONTROL_STREAM_BUFFER_BYTES = 16_384
        private const val UPLOAD_STREAM_BUFFER_BYTES = 1_048_576
        private const val MAX_DISCOVERED_PEERS = 32
        private const val MAX_UNICAST_REPLY_CACHE = 64
        private const val MAX_SERVER_CLIENT_SLOTS = 16
        private const val MAX_SSL_CTX_CACHE = 32
        private const val MAX_PINNED_SERVICES = 128
        private const val NET_IFACE_CACHE_TTL_MS = 10_000L
        private val propsFileLocks = ConcurrentHashMap<String, Any>()

        private fun propsLockFor(file: File): Any {
            val key = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
            return propsFileLocks.computeIfAbsent(key) { Any() }
        }

        private val PEER_OBJECT_REGEX = Regex("\\{[^{}]+\\}")
        private val PEER_ID_REGEX = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"")
        private val PEER_NAME_REGEX = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"")
        private val PEER_ENDPOINT_REGEX = Regex("\"endpoint\"\\s*:\\s*\"([^\"]*)\"")
        private val PEER_TRANSPORT_REGEX = Regex("\"transport\"\\s*:\\s*\"([^\"]*)\"")
        private val PEER_RSSI_REGEX = Regex("\"rssi\"\\s*:\\s*(-?\\d+)")
        private val PEER_TLS_FP_REGEX = Regex("\"tlsFp\"\\s*:\\s*\"([^\"]*)\"")
        private val PEER_UPDATED_AT_REGEX = Regex("\"updatedAt\"\\s*:\\s*([0-9.]+)")

        private fun setPrivateOwnerOnlyAcl(file: File, isDirectory: Boolean) {
            runCatching {
                val path = file.toPath()
                val aclView = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return@runCatching
                val owner = aclView.owner ?: return@runCatching
                val builder = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(AclEntryPermission.entries.toSet())
                if (isDirectory) {
                    builder.setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                }
                aclView.acl = listOf(builder.build())
            }
        }

        private fun setPrivateDirPermissions(dir: File) {
            val posixOk = runCatching {
                Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
            }.isSuccess
            if (!posixOk) setPrivateOwnerOnlyAcl(dir, isDirectory = true)
        }

        private fun setPrivateFilePermissions(file: File) {
            val posixOk = runCatching {
                Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
            }.isSuccess
            if (!posixOk) setPrivateOwnerOnlyAcl(file, isDirectory = false)
        }

        fun detectPlatformName(): String {
            val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
            return when {
                os.contains("win") -> "Windows"
                os.contains("mac") || os.contains("darwin") -> "macOS"
                os.contains("nux") || os.contains("nix") -> "Linux"
                else -> "Desktop"
            }
        }

        fun defaultDesktopDeviceName(): String {
            val host = runCatching { InetAddress.getLocalHost().hostName }
                .getOrNull()
                ?.substringBefore(".local")
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("localhost", ignoreCase = true) }
            if (host != null) return host.take(28)
            return "GlideDrop ${detectPlatformName()}"
        }

        fun readDesktopStorageState(targetDir: File = File(System.getProperty("user.home") ?: ".")): StorageState {
            return try {
                val probe = if (targetDir.exists()) targetDir else File(System.getProperty("user.home") ?: ".")
                val store = Files.getFileStore(probe.toPath())
                val total = store.totalSpace
                if (total <= 0L) return StorageState.Unavailable
                val free = store.usableSpace.coerceIn(0L, total)
                StorageState.Available(
                    StorageBreakdown(
                        totalBytes = total,
                        freeBytes = free,
                        usedBytes = (total - free).coerceAtLeast(0L)
                    )
                )
            } catch (_: Throwable) {
                StorageState.Unavailable
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()
    private val settingsFile = File(stateDir, "kmp_settings.properties")
    private val historyFile = File(stateDir, "kmp_history.tsv")
    private val keystoreFile = File(stateDir, "kmp_identity.p12")
    private val keystorePassFile = File(stateDir, "kmp_identity.key")
    private val propsFileLock = propsLockFor(settingsFile)
    private val propsSaveJob = AtomicReference<Job?>(null)
    private val closed = AtomicBoolean(false)
    private val historyFileLock = Any()

    private val props = Properties().apply {
        synchronized(propsFileLock) {
            runCatching {
                if (settingsFile.isFile) {
                    settingsFile.inputStream().use { load(it) }
                }
            }
        }
    }

    val serviceId: String = props.getProperty("service_id")?.takeIf { it.isNotBlank() }
        ?: ByteArray(6).also { random.nextBytes(it) }
            .joinToString("") { "%02x".format(Locale.US, it) }
            .also {
                props.setProperty("service_id", it)
                saveProps()
            }

    private val _deviceNameFlow = MutableStateFlow(
        props.getProperty("device_name")?.takeIf { it.isNotBlank() } ?: defaultDesktopDeviceName()
    )
    val deviceNameFlow: StateFlow<String> = _deviceNameFlow.asStateFlow()

    var deviceName: String
        get() = _deviceNameFlow.value
        set(value) {
            val clean = GlideDropProtocolCore.sanitizeUiText(value, maxLen = 28, fallback = defaultDesktopDeviceName())
            _deviceNameFlow.value = clean
            props.setProperty("device_name", clean)
            saveProps()
            if (_running.value && httpsPort in 1..65535 && tlsCertificateFingerprint.isNotEmpty()) {
                mdnsDiscovery?.updateAdvertisedService(buildLocalMdnsServiceInfo())
                if (localSendInteropEnabled) {
                    if (isTransferIdle()) {
                        stopLocalSendEngine()
                        startLocalSendEngine()
                    } else {
                        localSendEngine?.currentDeviceInfo()?.let { info ->
                            mdnsDiscovery?.registerService(buildLocalSendMdnsServiceInfo(info.copy(alias = clean)))
                        }
                    }
                }
                if (quickShareInteropEnabled) {
                    if (isTransferIdle()) {
                        stopQuickShareServer()
                        startQuickShareServer()
                    } else {
                        quickShareServer?.let { srv ->
                            mdnsDiscovery?.registerService(buildQuickShareMdnsServiceInfo(srv))
                        }
                    }
                }
            }
            log("Renamed device to \"$clean\"")
        }

    private val _themeModeFlow = MutableStateFlow(
        props.getProperty("theme_mode")?.takeIf { it.isNotBlank() } ?: "system"
    )
    val themeModeFlow: StateFlow<String> = _themeModeFlow.asStateFlow()

    var themeMode: String
        get() = _themeModeFlow.value
        set(value) {
            val norm = when (value.lowercase(Locale.US)) {
                "light", "day" -> "light"
                "dark", "night" -> "dark"
                else -> "system"
            }
            _themeModeFlow.value = norm
            props.setProperty("theme_mode", norm)
            saveProps()
        }

    private val _glassIntensityFlow = MutableStateFlow(
        props.getProperty("glass_intensity")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.75f
    )
    val glassIntensityFlow: StateFlow<Float> = _glassIntensityFlow.asStateFlow()

    var glassIntensity: Float
        get() = _glassIntensityFlow.value
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            _glassIntensityFlow.value = clamped
            props.setProperty("glass_intensity", clamped.toString())
            saveProps()
        }

    private val _glassStyleFlow = MutableStateFlow(
        ds.tokens.normalizeLiquidGlassStyle(props.getProperty("glass_style"))
    )
    val glassStyleFlow: StateFlow<String> = _glassStyleFlow.asStateFlow()

    var glassStyle: String
        get() = _glassStyleFlow.value
        set(value) {
            val normalized = ds.tokens.normalizeLiquidGlassStyle(value)
            _glassStyleFlow.value = normalized
            props.setProperty("glass_style", normalized)
            saveProps()
        }

    private val _backgroundStyleFlow = MutableStateFlow(
        when ((props.getProperty("background_style") ?: "minimal").lowercase(Locale.US)) {
            "aurora", "classic" -> "aurora"
            "ribbons", "waves" -> "ribbons"
            else -> "minimal"
        }
    )
    val backgroundStyleFlow: StateFlow<String> = _backgroundStyleFlow.asStateFlow()

    var backgroundStyle: String
        get() = _backgroundStyleFlow.value
        set(value) {
            val normalized = when (value.lowercase(Locale.US)) {
                "aurora", "classic" -> "aurora"
                "ribbons", "waves" -> "ribbons"
                else -> "minimal"
            }
            _backgroundStyleFlow.value = normalized
            props.setProperty("background_style", normalized)
            saveProps()
        }

    private val _autoAcceptFlow = MutableStateFlow(
        props.getProperty("auto_accept")?.toBooleanStrictOrNull() ?: false
    )
    val autoAcceptFlow: StateFlow<Boolean> = _autoAcceptFlow.asStateFlow()

    var autoAccept: Boolean
        get() = _autoAcceptFlow.value
        set(value) {
            _autoAcceptFlow.value = value
            props.setProperty("auto_accept", value.toString())
            saveProps()
            log("Incoming approval set to ${if (value) "Auto-Accept" else "Ask First"}")
        }

    private val _localSendInteropEnabledFlow = MutableStateFlow(
        props.getProperty("localsend_interop_enabled")?.toBooleanStrictOrNull() ?: true
    )
    val localSendInteropEnabledFlow: StateFlow<Boolean> = _localSendInteropEnabledFlow.asStateFlow()

    var localSendInteropEnabled: Boolean
        get() = _localSendInteropEnabledFlow.value
        set(value) {
            if (_localSendInteropEnabledFlow.value == value) return
            _localSendInteropEnabledFlow.value = value
            props.setProperty("localsend_interop_enabled", value.toString())
            saveProps()
            if (_running.value) {
                mdnsDiscovery?.setBrowsedServiceTypes(activeMdnsBrowseTypes())
                if (value) {
                    startLocalSendEngine()
                } else {
                    stopLocalSendEngine()
                    removePeersByFamily(PeerProtocolFamily.LOCALSEND_V2)
                }
                updateLocalEndpoints()
            } else if (!value) {
                removePeersByFamily(PeerProtocolFamily.LOCALSEND_V2)
            }
            log("LocalSend discovery ${if (value) "enabled" else "paused"}")
        }

    private val _quickShareInteropEnabledFlow = MutableStateFlow(
        props.getProperty("quickshare_interop_enabled")?.toBooleanStrictOrNull() ?: true
    )
    val quickShareInteropEnabledFlow: StateFlow<Boolean> = _quickShareInteropEnabledFlow.asStateFlow()

    var quickShareInteropEnabled: Boolean
        get() = _quickShareInteropEnabledFlow.value
        set(value) {
            if (_quickShareInteropEnabledFlow.value == value) return
            _quickShareInteropEnabledFlow.value = value
            props.setProperty("quickshare_interop_enabled", value.toString())
            saveProps()
            if (_running.value) {
                mdnsDiscovery?.setBrowsedServiceTypes(activeMdnsBrowseTypes())
                if (value) {
                    startQuickShareServer()
                } else {
                    stopQuickShareServer()
                    removePeersByFamily(PeerProtocolFamily.QUICK_SHARE)
                }
                updateLocalEndpoints()
            } else if (!value) {
                removePeersByFamily(PeerProtocolFamily.QUICK_SHARE)
            }
            log("Quick Share discovery ${if (value) "enabled" else "paused"}")
        }

    private val _pinnedPeerIdFlow = MutableStateFlow(
        props.getProperty("pinned_peer_id")?.trim()?.takeIf { it.isNotEmpty() }
    )
    val pinnedPeerIdFlow: StateFlow<String?> = _pinnedPeerIdFlow.asStateFlow()

    var pinnedPeerId: String?
        get() = _pinnedPeerIdFlow.value
        set(value) {
            val clean = value?.trim()?.takeIf { it.isNotEmpty() }
            if (_pinnedPeerIdFlow.value == clean) return
            _pinnedPeerIdFlow.value = clean
            if (clean != null) {
                props.setProperty("pinned_peer_id", clean)
            } else {
                props.remove("pinned_peer_id")
            }
            saveProps()
        }

    private val _incomingLocalSendPinFlow = MutableStateFlow(
        props.getProperty("localsend_incoming_pin")?.trim().orEmpty()
    )
    val incomingLocalSendPinFlow: StateFlow<String> = _incomingLocalSendPinFlow.asStateFlow()

    var incomingLocalSendPin: String
        get() = _incomingLocalSendPinFlow.value
        set(value) {
            val clean = value.trim().take(32)
            if (_incomingLocalSendPinFlow.value == clean) return
            _incomingLocalSendPinFlow.value = clean
            if (clean.isNotEmpty()) {
                props.setProperty("localsend_incoming_pin", clean)
            } else {
                props.remove("localsend_incoming_pin")
            }
            saveProps()
            localSendEngine?.updateRequiredPin(clean.takeIf { it.isNotEmpty() })
            log(if (clean.isEmpty()) "LocalSend incoming PIN disabled" else "LocalSend incoming PIN enabled")
        }

    private val _autoRelayToPinnedEnabledFlow = MutableStateFlow(
        props.getProperty("auto_relay_to_pinned")?.toBooleanStrictOrNull() ?: false
    )
    val autoRelayToPinnedEnabledFlow: StateFlow<Boolean> = _autoRelayToPinnedEnabledFlow.asStateFlow()

    var autoRelayToPinnedEnabled: Boolean
        get() = _autoRelayToPinnedEnabledFlow.value
        set(value) {
            if (_autoRelayToPinnedEnabledFlow.value == value) return
            _autoRelayToPinnedEnabledFlow.value = value
            props.setProperty("auto_relay_to_pinned", value.toString())
            saveProps()
            log("Auto-relay to pinned peer ${if (value) "enabled" else "disabled"}")
        }

    private val _shareCellularInternetFlow = MutableStateFlow(
        props.getProperty("share_cellular_internet")?.toBooleanStrictOrNull() ?: false
    )
    val shareCellularInternetFlow: StateFlow<Boolean> = _shareCellularInternetFlow.asStateFlow()

    private val _proxyActualPortFlow = MutableStateFlow(0)
    val proxyActualPortFlow: StateFlow<Int> = _proxyActualPortFlow.asStateFlow()

    private var proxyServer: HardenedProxyServer<Unit>? = null

    var shareCellularInternet: Boolean
        get() = _shareCellularInternetFlow.value
        set(value) {
            _shareCellularInternetFlow.value = value
            props.setProperty("share_cellular_internet", value.toString())
            saveProps()
            if (value) startDesktopProxy() else stopDesktopProxy()
        }

    private val _relayWorkerUrlFlow = MutableStateFlow(
        (props.getProperty("relay_worker_url") ?: BrowserShareEngine.DEFAULT_RELAY_WORKER_URL).trim()
    )
    val relayWorkerUrlFlow: StateFlow<String> = _relayWorkerUrlFlow.asStateFlow()

    var relayWorkerUrl: String
        get() = _relayWorkerUrlFlow.value
        set(value) {
            val clean = if (value.isBlank()) {
                ""
            } else {
                BrowserShareEngine.normalizeRelayUrl(value) ?: return
            }
            _relayWorkerUrlFlow.value = clean
            props.setProperty("relay_worker_url", clean)
            saveProps()
        }

    private val _browserShareStateFlow = MutableStateFlow<SharedBrowserShareState?>(null)
    val browserShareStateFlow: StateFlow<SharedBrowserShareState?> = _browserShareStateFlow.asStateFlow()

    private val _qrReceiveStateFlow = MutableStateFlow<SharedQrReceiveState?>(null)
    val qrReceiveStateFlow: StateFlow<SharedQrReceiveState?> = _qrReceiveStateFlow.asStateFlow()

    private val _cacheSizeBytesFlow = MutableStateFlow(0L)
    val cacheSizeBytesFlow: StateFlow<Long> = _cacheSizeBytesFlow.asStateFlow()

    private val _autoCheckUpdatesFlow = MutableStateFlow(
        props.getProperty("auto_check_updates")?.toBooleanStrictOrNull() ?: true
    )
    var autoCheckUpdates: Boolean
        get() = _autoCheckUpdatesFlow.value
        set(value) {
            val wasEnabled = _autoCheckUpdatesFlow.value
            _autoCheckUpdatesFlow.value = value
            props.setProperty("auto_check_updates", value.toString())
            saveProps()
            _appUpdateStateFlow.update { it.copy(autoCheckEnabled = value) }
            if (!wasEnabled && value && _appUpdateStateFlow.value.availableUpdate == null) {
                checkForUpdatesAsync(manual = false)
            }
        }

    private val _appUpdateStateFlow = MutableStateFlow(
        SharedAppUpdateUiState(
            autoCheckEnabled = props.getProperty("auto_check_updates")?.toBooleanStrictOrNull() ?: true
        )
    )
    val appUpdateStateFlow: StateFlow<SharedAppUpdateUiState> = _appUpdateStateFlow.asStateFlow()

    private val autoUpdateCheckedOnStart = AtomicBoolean(false)
    private val updateCheckInFlight = AtomicBoolean(false)
    private val updateDownloadInFlight = AtomicBoolean(false)
    @Volatile
    private var latestUpdateCheckResult: UpdateCheckResult? = null
    @Volatile
    private var downloadedUpdateFile: File? = null
    @Volatile
    private var downloadedUpdateExpectedSha256: String? = null

    private val browserShareEngine = BrowserShareEngine(
        onStateChanged = { snap ->
            _browserShareStateFlow.value = snap?.let {
                SharedBrowserShareState(
                    active = it.active,
                    roomId = it.roomId,
                    localUrl = it.localUrl,
                    localCertPin = it.localCertPin,
                    wanUrl = it.wanUrl,
                    relayConfigured = it.relayConfigured,
                    relayStatus = it.relayStatus,
                    statusText = it.statusText,
                    errorText = it.errorText,
                    fileCount = it.fileCount,
                    totalBytes = it.totalBytes,
                    bytesSent = it.bytesSent,
                    speedBytesPerSec = it.speedBytesPerSec,
                    connectedBrowsers = it.connectedBrowsers,
                    pinProtected = it.pinProtected
                )
            }
        },
        onLog = { msg -> log(msg) }
    )

    private val browserShareReceiver = BrowserShareReceiver(
        onStateChanged = { snap ->
            _qrReceiveStateFlow.value = snap?.toSharedQrReceiveState()
        },
        onLog = { msg -> log(msg) }
    )

    private fun BrowserReceiveSnapshot.toSharedQrReceiveState(): SharedQrReceiveState {
        val mappedPhase = when (phase) {
            BrowserReceivePhase.IDLE -> SharedQrReceivePhase.IDLE
            BrowserReceivePhase.CONFIRM_CUSTOM_RELAY -> SharedQrReceivePhase.CONFIRM_CUSTOM_RELAY
            BrowserReceivePhase.CONNECTING -> SharedQrReceivePhase.CONNECTING
            BrowserReceivePhase.PIN_REQUIRED -> SharedQrReceivePhase.PIN_REQUIRED
            BrowserReceivePhase.VERIFYING_PIN -> SharedQrReceivePhase.VERIFYING_PIN
            BrowserReceivePhase.READY -> SharedQrReceivePhase.READY
            BrowserReceivePhase.DOWNLOADING -> SharedQrReceivePhase.DOWNLOADING
            BrowserReceivePhase.COMPLETED -> SharedQrReceivePhase.COMPLETED
            BrowserReceivePhase.ERROR -> SharedQrReceivePhase.ERROR
        }
        return SharedQrReceiveState(
            active = active,
            phase = mappedPhase,
            mode = mode,
            senderName = senderName,
            customRelayHost = customRelayHost,
            files = files.map { SharedQrReceiveFile(it.index, it.name, it.size) },
            downloadedIndices = downloadedIndices,
            activeFileIndex = activeFileIndex,
            bytesReceived = bytesReceived,
            totalTargetBytes = totalTargetBytes,
            speedBytesPerSec = speedBytesPerSec,
            statusText = statusText,
            errorText = errorText,
            remainingPinAttempts = remainingPinAttempts
        )
    }

    private fun isTransferIdle(): Boolean =
        _transferProgress.value == null &&
            !askPromptMutex.isLocked &&
            _qrReceiveStateFlow.value?.phase != SharedQrReceivePhase.DOWNLOADING

    private fun cacheTargetDirs(): List<File> = buildList {
        add(File(stateDir, "cache"))
        add(File(stateDir, "updates"))
        if (isTransferIdle()) {
            add(File(stateDir, "resume"))
            add(File(downloadsDir, ".glidedrop-partial"))
        }
    }

    private fun isWindowsOs(): Boolean =
        System.getProperty("os.name").orEmpty().lowercase(Locale.US).contains("win")

    private fun updatePlatformTarget(): UpdatePlatformTarget =
        if (isWindowsOs()) UpdatePlatformTarget.WINDOWS_SETUP_EXE else UpdatePlatformTarget.MACOS_PKG

    fun resolveAppVersion(): String =
        DesktopGlideDropNode::class.java.`package`?.implementationVersion?.takeIf { it.isNotBlank() } ?: "1.1.8"

    fun refreshCacheSizeAsync() {
        scope.launch(Dispatchers.IO) {
            _cacheSizeBytesFlow.value = AppUpdateManager.computeDirectoryBytes(cacheTargetDirs())
        }
    }

    fun clearCacheAsync(onDone: (Long) -> Unit = {}) {
        scope.launch(Dispatchers.IO) {
            val dirs = cacheTargetDirs()
            val freed = AppUpdateManager.clearDirectoryContents(dirs)
            downloadedUpdateFile = null
            downloadedUpdateExpectedSha256 = null
            _appUpdateStateFlow.update { it.copy(readyToInstall = false) }
            _cacheSizeBytesFlow.value = AppUpdateManager.computeDirectoryBytes(dirs)
            withContext(Dispatchers.Main) {
                onDone(freed)
            }
        }
    }

    fun checkForUpdatesAsync(manual: Boolean) {
        if (!updateCheckInFlight.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                _appUpdateStateFlow.update {
                    it.copy(
                        checking = true,
                        errorMessage = null,
                        statusMessage = if (manual) "Checking for updates\u2026" else it.statusMessage
                    )
                }
                val res = AppUpdateManager.checkLatestRelease(
                    currentVersion = resolveAppVersion(),
                    target = updatePlatformTarget()
                )
                latestUpdateCheckResult = res
                val asset = res.installerAsset
                if (!res.upToDate && asset != null) {
                    val updatesDir = File(stateDir, "updates")
                    val cached = downloadedUpdateFile
                    val alreadyVerified = cached != null &&
                        cached.name == asset.name &&
                        AppUpdateManager.verifyCachedInstaller(cached, updatesDir, downloadedUpdateExpectedSha256)
                    if (!alreadyVerified && cached != null) {
                        downloadedUpdateFile = null
                        downloadedUpdateExpectedSha256 = null
                    }
                    _appUpdateStateFlow.update {
                        it.copy(
                            checking = false,
                            availableUpdate = SharedAvailableUpdate(
                                latestVersion = res.latestVersion,
                                releaseNotes = res.releaseNotes,
                                htmlUrl = res.htmlUrl,
                                assetName = asset.name,
                                assetSizeBytes = asset.sizeBytes
                            ),
                            statusMessage = "Update available: v${res.latestVersion}",
                            readyToInstall = alreadyVerified,
                            errorMessage = null
                        )
                    }
                } else {
                    downloadedUpdateFile = null
                    downloadedUpdateExpectedSha256 = null
                    _appUpdateStateFlow.update {
                        it.copy(
                            checking = false,
                            availableUpdate = null,
                            readyToInstall = false,
                            statusMessage = if (res.upToDate) {
                                "Up to date (v${res.currentVersion})"
                            } else {
                                "No installer asset found in v${res.latestVersion}"
                            },
                            errorMessage = null
                        )
                    }
                }
            } catch (t: Throwable) {
                log("Update check failed: ${t.message}")
                _appUpdateStateFlow.update {
                    it.copy(
                        checking = false,
                        statusMessage = if (manual) "Update check failed" else it.statusMessage,
                        errorMessage = if (manual) (t.message ?: "Update check failed") else it.errorMessage
                    )
                }
            } finally {
                updateCheckInFlight.set(false)
            }
        }
    }

    private fun resolveSafeInstallerWorkingDir(): File {
        val sysRoot = System.getenv("SystemRoot")?.trim()?.takeIf { it.isNotEmpty() }
        if (sysRoot != null) {
            val sys32 = File(sysRoot, "System32")
            if (sys32.isDirectory) return sys32
        }
        val defaultSys32 = File("C:\\Windows\\System32")
        if (defaultSys32.isDirectory) return defaultSys32
        return File(System.getProperty("java.home") ?: System.getProperty("user.home") ?: ".")
    }

    private fun launchVerifiedDesktopInstaller(file: File, updatesDir: File, expectedSha256Hex: String?) {
        if (!AppUpdateManager.verifyCachedInstaller(file, updatesDir, expectedSha256Hex)) {
            throw SecurityException("Cached installer failed integrity verification; please re-download.")
        }
        if (isWindowsOs()) {
            ProcessBuilder(file.absolutePath)
                .directory(resolveSafeInstallerWorkingDir())
                .start()
        } else {
            Desktop.getDesktop().open(file)
        }
    }

    fun downloadAndInstallUpdateAsync(onExitForInstall: () -> Unit) {
        val check = latestUpdateCheckResult ?: return
        val installer = check.installerAsset ?: return
        val updatesDir = File(stateDir, "updates")
        val existingCached = downloadedUpdateFile?.takeIf { it.name == installer.name }
        val existingSha = downloadedUpdateExpectedSha256
        if (existingCached != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    launchVerifiedDesktopInstaller(existingCached, updatesDir, existingSha)
                    withContext(Dispatchers.Main) { onExitForInstall() }
                }.onFailure { err ->
                    downloadedUpdateFile = null
                    downloadedUpdateExpectedSha256 = null
                    _appUpdateStateFlow.update {
                        it.copy(
                            readyToInstall = false,
                            errorMessage = err.message ?: "Failed to launch installer"
                        )
                    }
                }
            }
            return
        }
        if (!updateDownloadInFlight.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                _appUpdateStateFlow.update {
                    it.copy(
                        downloadPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = installer.sizeBytes,
                        verifying = false,
                        readyToInstall = false,
                        errorMessage = null
                    )
                }
                updatesDir.mkdirs()
                setPrivateDirPermissions(updatesDir)
                val installerFile = AppUpdateManager.downloadVerifiedInstaller(
                    installer = installer,
                    checksums = check.checksumsAsset,
                    destDir = updatesDir,
                    onProgress = { prog ->
                        _appUpdateStateFlow.update {
                            it.copy(
                                downloadPercent = prog.percent,
                                downloadedBytes = prog.downloadedBytes,
                                totalBytes = prog.totalBytes,
                                verifying = prog.verifying
                            )
                        }
                    }
                )
                val verifiedSha = AppUpdateManager.computeSha256Hex(installerFile)
                downloadedUpdateFile = installerFile
                downloadedUpdateExpectedSha256 = verifiedSha
                _appUpdateStateFlow.update {
                    it.copy(
                        downloadPercent = null,
                        verifying = false,
                        readyToInstall = true,
                        statusMessage = "Verified v${check.latestVersion} ready to install",
                        errorMessage = null
                    )
                }
                _cacheSizeBytesFlow.value = AppUpdateManager.computeDirectoryBytes(cacheTargetDirs())
                launchVerifiedDesktopInstaller(installerFile, updatesDir, verifiedSha)
                withContext(Dispatchers.Main) {
                    onExitForInstall()
                }
            } catch (t: Throwable) {
                log("Desktop update download failed: ${t.message}")
                _appUpdateStateFlow.update {
                    it.copy(
                        downloadPercent = null,
                        verifying = false,
                        readyToInstall = false,
                        errorMessage = t.message ?: "Download failed"
                    )
                }
                _cacheSizeBytesFlow.value = AppUpdateManager.computeDirectoryBytes(cacheTargetDirs())
            } finally {
                updateDownloadInFlight.set(false)
            }
        }
    }

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _localEndpoints = MutableStateFlow<List<String>>(emptyList())
    val localEndpoints: StateFlow<List<String>> = _localEndpoints.asStateFlow()

    private val _peers = MutableStateFlow<List<GlideDropPeer>>(emptyList())
    val peers: StateFlow<List<GlideDropPeer>> = _peers.asStateFlow()

    private val _incomingAsk = MutableStateFlow<SharedIncomingAsk?>(null)
    val incomingAsk: StateFlow<SharedIncomingAsk?> = _incomingAsk.asStateFlow()

    private val _receivedItems = MutableStateFlow<List<ReceivedItem>>(loadHistory())
    val receivedItems: StateFlow<List<ReceivedItem>> = _receivedItems.asStateFlow()

    private val _transferProgress = MutableStateFlow<TransferProgress?>(null)
    val transferProgress: StateFlow<TransferProgress?> = _transferProgress.asStateFlow()

    private val _p2pStatus = MutableStateFlow("Ready • 5GHz Wi-Fi Direct & BLE P2P")
    val p2pStatus: StateFlow<String> = _p2pStatus.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _stagedItems = MutableStateFlow<List<SharedStagedItem>>(emptyList())
    val stagedItems: StateFlow<List<SharedStagedItem>> = _stagedItems.asStateFlow()

    private val _showTextModal = MutableStateFlow(false)
    val showTextModal: StateFlow<Boolean> = _showTextModal.asStateFlow()

    private val _textSnippetDraft = MutableStateFlow("")
    val textSnippetDraft: StateFlow<String> = _textSnippetDraft.asStateFlow()

    private val _showRenameDialog = MutableStateFlow(false)
    val showRenameDialog: StateFlow<Boolean> = _showRenameDialog.asStateFlow()

    private val _renameText = MutableStateFlow(_deviceNameFlow.value)
    val renameText: StateFlow<String> = _renameText.asStateFlow()

    private val _storageState = MutableStateFlow<StorageState>(StorageState.Loading)
    val storageState: StateFlow<StorageState> = _storageState.asStateFlow()

    private val _localSendPinRequiredHostFlow = MutableStateFlow<String?>(null)
    val localSendPinRequiredHostFlow: StateFlow<String?> = _localSendPinRequiredHostFlow.asStateFlow()
    private val pendingLocalSendPinRef = AtomicReference<CompletableDeferred<String?>?>(null)

    fun submitLocalSendPin(pin: String) {
        val clean = pin.trim()
        _localSendPinRequiredHostFlow.value = null
        pendingLocalSendPinRef.getAndSet(null)?.complete(clean)
    }

    fun dismissLocalSendPin() {
        _localSendPinRequiredHostFlow.value = null
        pendingLocalSendPinRef.getAndSet(null)?.complete(null)
    }

    private val askPromptMutex = Mutex()
    private val serverClientSlots = Semaphore(MAX_SERVER_CLIENT_SLOTS)
    private val transferInFlight = AtomicBoolean(false)
    private val discoveredPeers = ConcurrentHashMap<String, GlideDropPeer>()
    private val peerTlsFingerprints = ConcurrentHashMap<String, String>()
    private val serviceIdToPeerId = ConcurrentHashMap<String, String>()
    private val lastUnicastReplyMs = ConcurrentHashMap<String, Long>()
    private val sslContextCache = ConcurrentHashMap<String, SSLContext>()
    private val pinnedServiceFp = ConcurrentHashMap<String, String>().apply {
        props.getProperty("pinned_service_fps").orEmpty()
            .split(',')
            .mapNotNull { entry ->
                val parts = entry.split('=', limit = 2)
                if (parts.size == 2 && GlideDropProtocolCore.isValidSha256Fingerprint(parts[1])) {
                    parts[0].trim() to GlideDropProtocolCore.normalizeTlsFingerprint(parts[1])
                } else {
                    null
                }
            }
            .forEach { (sid, fp) -> put(sid, fp) }
    }
    private val cancelRequested = AtomicBoolean(false)
    private val fileExistsCache = ConcurrentHashMap<String, Boolean>()
    private val pendingHotspotClientFps = ConcurrentHashMap<String, Long>()
    private val recentKnownPeerIps = ConcurrentHashMap<String, Long>()
    private val unicastSweepInFlight = AtomicBoolean(false)

    private val protocolAvailabilityResolver = ProtocolAvailabilityResolver()
    @Volatile
    private var mdnsDiscovery: MdnsDiscovery? = null
    @Volatile
    private var localSendEngine: LocalSendEngine? = null
    @Volatile
    private var quickShareServer: QuickShareEngine.QuickShareServer? = null
    private var usbScanJob: Job? = null

    val localSendPort: Int
        get() = localSendEngine?.currentPort() ?: 0

    val quickSharePort: Int
        get() = quickShareServer?.boundPort ?: 0

    private data class LocalSendRouteInfo(
        val peerId: String,
        val lsPeer: LocalSendPeer,
        val discoveredVia: String,
        val lastSeenMs: Long
    )

    private data class QuickShareRouteInfo(
        val peerId: String,
        val endpointId: String,
        val deviceName: String,
        val host: String,
        val port: Int,
        val lastSeenMs: Long,
        val deviceType: QuickShareMdns.DeviceType = QuickShareMdns.DeviceType.UNKNOWN
    )

    private data class MatchedInteropRoutes(
        val localSendPeerId: String? = null,
        val localSendPort: Int = 0,
        val localSendHttps: Boolean = false,
        val localSendFingerprint: String? = null,
        val quickSharePeerId: String? = null,
        val quickSharePort: Int = 0
    )

    private val localSendPeersById = ConcurrentHashMap<String, LocalSendRouteInfo>()
    private val quickSharePeersById = ConcurrentHashMap<String, QuickShareRouteInfo>()
    private val matchedInteropByNativeId = ConcurrentHashMap<String, MatchedInteropRoutes>()
    private val localSendIncomingSenderNames = ConcurrentHashMap<String, String>()
    private val quickShareIncomingSenderNames = ConcurrentHashMap<String, String>()

    private data class LanMdnsRoute(
        val id: String,
        val name: String,
        val platform: String,
        val fp: String,
        val host: String,
        val port: Int,
        val discoveredVia: String,
        val lastSeenMs: Long
    )

    private data class UsbAdbIdentity(
        val serial: String,
        val name: String,
        val fp: String?,
        val model: String?,
        val lastCheckedMs: Long
    )

    private val lanRoutesByPeerId = ConcurrentHashMap<String, LanMdnsRoute>()
    private val lanRoutesByFp = ConcurrentHashMap<String, LanMdnsRoute>()
    private val directLoopbackPeerIds = ConcurrentHashMap.newKeySet<String>()
    private val usbIdentitiesBySerial = ConcurrentHashMap<String, UsbAdbIdentity>()
    private val usbSerialByFp = ConcurrentHashMap<String, String>()
    private val activeAdbReverseGuards = ConcurrentHashMap<String, UsbTransportBridge.AdbReverseGuard>()
    @Volatile
    private var lastUsbBlockedHint: String? = null

    @Volatile
    private var activeSoftApSession: WindowsWifiDirectManager.SoftApSession? = null

    private var softApIdleJob: Job? = null

    @Volatile
    private var cachedLocalIpv4Addresses: List<String> = emptyList()

    @Volatile
    private var cachedLocalIpv4Subnets: List<Pair<Int, Int>> = emptyList()

    @Volatile
    private var cachedLocalInterfaceSubnets: List<Triple<Inet4Address, Int, String>> = emptyList()

    @Volatile
    private var cachedBroadcastTargets: List<InetAddress> = emptyList()

    @Volatile
    private var cachedBroadcastPairs: List<Pair<InetAddress, InetAddress>> = emptyList()

    @Volatile
    private var cachedLocalNetAtMs: Long = 0L

    private val activeTransferSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val nativeSendCancelLock = Any()
    private var activeNativeSendCancelHandle: Long = 0L
    private val ifaceBroadcastSockets = ConcurrentHashMap<InetAddress, DatagramSocket>()
    private val softApRateLimitWindowMs = ConcurrentHashMap<String, MutableList<Long>>()
    private val askRateLimitWindowMs = ConcurrentHashMap<String, MutableList<Long>>()
    @Volatile private var lastActivePeersMtimeMs: Long = -1L
    @Volatile private var lastActivePeersLength: Long = -1L

    private var httpsServerSocket: SSLServerSocket? = null
    private var discoveryUdpSocket: DatagramSocket? = null
    private var serverJob: Job? = null
    private var discoveryJob: Job? = null

    @Volatile
    var httpsPort: Int = 0
        private set

    @Volatile
    var tlsCertificateFingerprint: String = ""
        private set

    @Volatile
    private var cachedKeyStore: KeyStore? = null

    init {
        stateDir.mkdirs()
        setPrivateDirPermissions(stateDir)
        downloadsDir.mkdirs()
        refreshStorage()
    }

    private fun savePropsSync(skipIfClosed: Boolean = false) {
        synchronized(propsFileLock) {
            if (skipIfClosed && closed.get()) return
            runCatching {
                stateDir.mkdirs()
                setPrivateDirPermissions(stateDir)
                val tmp = File(stateDir, "${settingsFile.name}.tmp")
                tmp.outputStream().use { props.store(it, "GlideDrop KMP Settings") }
                setPrivateFilePermissions(tmp)
                Files.move(tmp.toPath(), settingsFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                setPrivateFilePermissions(settingsFile)
            }.onFailure {
                runCatching {
                    settingsFile.outputStream().use { props.store(it, "GlideDrop KMP Settings") }
                    setPrivateFilePermissions(settingsFile)
                }
            }
        }
    }

    private fun saveProps() {
        if (closed.get()) return
        val job = scope.launch {
            if (!isActive || closed.get()) return@launch
            savePropsSync(skipIfClosed = true)
        }
        propsSaveJob.getAndSet(job)?.cancel()
    }

    fun log(msg: String) {
        val ts = LocalTime.now().format(LOG_TIME_FORMATTER)
        val line = "[$ts] $msg"
        _logs.update { (it + line).takeLast(120) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun refreshStorage() {
        scope.launch {
            _storageState.value = withContext(Dispatchers.IO) {
                readDesktopStorageState(downloadsDir)
            }
        }
    }

    private fun shouldSkipWalkFileName(name: String): Boolean {
        return name == ".DS_Store" || name == "Thumbs.db" || name == "desktop.ini"
    }

    private data class DesktopFolderStats(
        val fileCount: Int,
        val subfolderCount: Int,
        val totalBytes: Long
    )

    private fun inspectFolderTree(rootDir: File): DesktopFolderStats {
        var fileCount = 0
        var subfolderCount = 0
        var totalBytes = 0L
        var itemCount = 0
        val stack = ArrayDeque<Pair<File, Int>>()
        stack.addLast(rootDir to 1)
        while (stack.isNotEmpty()) {
            val (dir, depth) = stack.removeLast()
            if (depth > GlideDropCodec.MAX_RELATIVE_PATH_DEPTH) {
                throw IOException("Folder exceeds max depth (${GlideDropCodec.MAX_RELATIVE_PATH_DEPTH})")
            }
            val children = dir.listFiles()?.sortedBy { it.name } ?: continue
            for (child in children) {
                if (shouldSkipWalkFileName(child.name)) continue
                val childPath = child.toPath()
                if (Files.isSymbolicLink(childPath)) continue
                if (Files.isDirectory(childPath)) {
                    subfolderCount++
                    if (depth + 1 > GlideDropCodec.MAX_RELATIVE_PATH_DEPTH) {
                        throw IOException("Folder exceeds max depth (${GlideDropCodec.MAX_RELATIVE_PATH_DEPTH})")
                    }
                    stack.addLast(child to depth + 1)
                } else if (Files.isRegularFile(childPath) && child.canRead()) {
                    fileCount++
                    totalBytes += child.length().coerceAtLeast(0L)
                    itemCount++
                    if (itemCount > GlideDropCodec.MAX_TREE_ITEMS) {
                        throw IOException("Folder exceeds maximum limit (${GlideDropCodec.MAX_TREE_ITEMS} items)")
                    }
                }
            }
        }
        return DesktopFolderStats(fileCount, subfolderCount, totalBytes)
    }

    private fun collectFolderOutgoingEntries(
        rootDir: File,
        out: MutableList<GlideDropCodec.OutgoingEntry>
    ) {
        val rootSeg = GlideDropCodec.safeFileName(rootDir.name)
        val stack = ArrayDeque<Triple<File, String, Int>>()
        stack.addLast(Triple(rootDir, rootSeg, 1))
        var anyAddedForRoot = false
        while (stack.isNotEmpty()) {
            val (dir, relPrefix, depth) = stack.removeLast()
            if (depth > GlideDropCodec.MAX_RELATIVE_PATH_DEPTH) {
                throw IOException("Folder exceeds max depth (${GlideDropCodec.MAX_RELATIVE_PATH_DEPTH})")
            }
            val children = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
            var hasEmittedChild = false
            for (child in children) {
                if (shouldSkipWalkFileName(child.name)) continue
                val childPath = child.toPath()
                if (Files.isSymbolicLink(childPath)) continue
                val childRel = GlideDropCodec.safeRelativePath("$relPrefix/${GlideDropCodec.safeFileName(child.name)}")
                if (Files.isDirectory(childPath)) {
                    hasEmittedChild = true
                    anyAddedForRoot = true
                    stack.addLast(Triple(child, childRel, depth + 1))
                } else if (Files.isRegularFile(childPath) && child.canRead()) {
                    if (out.size >= GlideDropCodec.MAX_TREE_ITEMS) {
                        throw IOException("Selection exceeds maximum limit (${GlideDropCodec.MAX_TREE_ITEMS} items)")
                    }
                    hasEmittedChild = true
                    anyAddedForRoot = true
                    val sz = child.length().coerceAtLeast(0L)
                    out.add(
                        GlideDropCodec.OutgoingEntry(
                            name = childRel,
                            size = sz,
                            mtimeSec = child.lastModified() / 1000L,
                            sourceUriOrPath = child.canonicalPath,
                            relativePath = childRel,
                            openStream = { child.inputStream() }
                        )
                    )
                }
            }
            if (!hasEmittedChild && (relPrefix != rootSeg || !anyAddedForRoot)) {
                if (out.size >= GlideDropCodec.MAX_TREE_ITEMS) {
                    throw IOException("Selection exceeds maximum limit (${GlideDropCodec.MAX_TREE_ITEMS} items)")
                }
                out.add(
                    GlideDropCodec.OutgoingEntry(
                        name = relPrefix,
                        size = 0L,
                        mtimeSec = dir.lastModified() / 1000L,
                        sourceUriOrPath = dir.canonicalPath,
                        isDirectory = true,
                        relativePath = relPrefix
                    )
                )
            }
        }
    }

    private fun buildDesktopReceivedHistoryItems(
        savedFiles: List<File>,
        destRoot: File,
        senderName: String
    ): List<ReceivedItem> {
        val now = System.currentTimeMillis()
        val rootPath = destRoot.canonicalFile.toPath()
        val relEntries = savedFiles.map { saved ->
            val canon = saved.canonicalFile
            val rel = runCatching {
                rootPath.relativize(canon.toPath()).toString().replace('\\', '/')
            }.getOrDefault(saved.name)
            saved to rel
        }
        if (relEntries.size <= 25 && relEntries.none { '/' in it.second } && relEntries.none { it.first.isDirectory }) {
            return relEntries.map { (saved, rel) ->
                ReceivedItem(
                    title = rel,
                    pathOrUrl = saved.canonicalPath,
                    isUrl = false,
                    sizeBytes = saved.length(),
                    isOutgoing = false,
                    peerName = senderName,
                    timestampMs = now
                )
            }
        }
        val groupedFolders = LinkedHashMap<String, MutableList<Pair<File, String>>>()
        val out = ArrayList<ReceivedItem>()
        for (pair in relEntries) {
            val saved = pair.first
            val rel = pair.second
            if (saved.isDirectory) {
                var cnt = 0
                var tot = 0L
                saved.walkTopDown().forEach { f ->
                    if (f.isFile) {
                        cnt++
                        tot += f.length().coerceAtLeast(0L)
                    }
                }
                val title = if (cnt > 0) "$rel/ ($cnt files)" else "$rel/ (folder)"
                out.add(
                    ReceivedItem(
                        title = title,
                        pathOrUrl = saved.canonicalPath,
                        isUrl = false,
                        sizeBytes = tot,
                        isOutgoing = false,
                        peerName = senderName,
                        timestampMs = now
                    )
                )
                continue
            }
            val slash = rel.indexOf('/')
            if (slash > 0) {
                groupedFolders.getOrPut(rel.substring(0, slash)) { ArrayList() }.add(pair)
            } else {
                out.add(
                    ReceivedItem(
                        title = rel,
                        pathOrUrl = pair.first.canonicalPath,
                        isUrl = false,
                        sizeBytes = pair.first.length(),
                        isOutgoing = false,
                        peerName = senderName,
                        timestampMs = now
                    )
                )
            }
        }
        for ((folder, children) in groupedFolders) {
            val folderDir = File(destRoot, folder).canonicalFile
            out.add(
                ReceivedItem(
                    title = "$folder/ (${children.size} files)",
                    pathOrUrl = folderDir.absolutePath,
                    isUrl = false,
                    sizeBytes = children.sumOf { it.first.length() },
                    isOutgoing = false,
                    peerName = senderName,
                    timestampMs = now
                )
            )
        }
        return out
    }

    fun stageFiles(files: List<File>) {
        if (files.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            stageFilesNow(files)
        }
    }

    suspend fun stageFilesNow(files: List<File>, replaceExisting: Boolean = false): Int {
        if (files.isEmpty()) return 0
        return withContext(Dispatchers.IO) {
            val validEntries = files.filter { !Files.isSymbolicLink(it.toPath()) && (it.isFile || it.isDirectory) && it.canRead() }
            if (validEntries.isEmpty()) return@withContext 0
            val stagedNew = ArrayList<SharedStagedItem>()
            for (entry in validEntries) {
                val id = entry.canonicalPath
                if (entry.isDirectory) {
                    val stats = runCatching { inspectFolderTree(entry) }.onFailure { err ->
                        log("Skipping folder ${entry.name}: ${err.message}")
                    }.getOrNull() ?: continue
                    stagedNew.add(
                        SharedStagedItem(
                            id = id,
                            localPathOrUri = id,
                            name = entry.name,
                            sizeBytes = stats.totalBytes,
                            category = "Folder",
                            isFolder = true,
                            fileCount = stats.fileCount,
                            subfolderCount = stats.subfolderCount
                        )
                    )
                } else {
                    stagedNew.add(
                        SharedStagedItem(
                            id = id,
                            localPathOrUri = id,
                            name = entry.name,
                            sizeBytes = entry.length().coerceAtLeast(0L),
                            category = classifyFileCategoryShared(entry.name)
                        )
                    )
                }
            }
            if (stagedNew.isEmpty()) return@withContext 0
            var addedCount = 0
            _stagedItems.update { current ->
                val base = if (replaceExisting) emptyList() else current
                val seen = base.mapTo(HashSet()) { it.id }
                val updated = ArrayList(base)
                for (item in stagedNew) {
                    if (seen.add(item.id)) {
                        updated.add(item)
                        addedCount++
                    }
                }
                updated
            }
            if (addedCount > 0) {
                log("Staged $addedCount item(s) for transfer")
            }
            addedCount
        }
    }

    fun stageTextOrUrl(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val isLink = GlideDropProtocolCore.isSafeWebUrl(trimmed)
        val key = "text:$trimmed"
        _stagedItems.update { current ->
            if (current.any { it.id == key }) {
                current
            } else {
                current + SharedStagedItem(
                    id = key,
                    textOrUrl = trimmed,
                    name = if (isLink) trimmed else "Text note (${trimmed.take(28)})",
                    sizeBytes = trimmed.toByteArray(StandardCharsets.UTF_8).size.toLong(),
                    category = if (isLink) "Link" else "Doc"
                )
            }
        }
    }

    fun removeStagedItem(item: SharedStagedItem) {
        _stagedItems.update { current -> current.filterNot { it.id == item.id } }
    }

    fun clearStagedItems() {
        _stagedItems.value = emptyList()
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

    private fun trustedFingerprints(): Set<String> =
        props.getProperty("trusted_peer_fps").orEmpty()
            .split(',')
            .map { it.trim().lowercase(Locale.US) }
            .filter { GlideDropProtocolCore.isValidSha256Fingerprint(it) }
            .toSet()

    private fun isTrustedPeer(fp: String?): Boolean {
        if (fp == null || !GlideDropProtocolCore.isValidSha256Fingerprint(fp)) return false
        val norm = GlideDropProtocolCore.normalizeTlsFingerprint(fp)
        return norm in trustedFingerprints()
    }

    fun trustPeerFingerprint(fp: String) {
        if (!GlideDropProtocolCore.isValidSha256Fingerprint(fp)) return
        val updated = trustedFingerprints() + GlideDropProtocolCore.normalizeTlsFingerprint(fp)
        props.setProperty("trusted_peer_fps", updated.joinToString(","))
        saveProps()
    }

    fun forgetTrustedPeers() {
        props.remove("trusted_peer_fps")
        props.remove("pinned_service_fps")
        pinnedServiceFp.clear()
        saveProps()
        log("Cleared trusted peer certificates")
    }

    private fun generateRandomKeystorePassword(): CharArray {
        val rnd = ByteArray(24).also { random.nextBytes(it) }
        return try {
            rnd.joinToString("") { "%02x".format(Locale.US, it) }.toCharArray()
        } finally {
            rnd.fill(0)
        }
    }

    private fun readStoredKeystorePassword(): CharArray? {
        if (!keystorePassFile.isFile) return null
        setPrivateFilePermissions(keystorePassFile)
        return runCatching { keystorePassFile.readText(StandardCharsets.UTF_8).trim() }
            .getOrNull()
            ?.takeIf { it.length >= 16 }
            ?.toCharArray()
    }

    private fun persistKeystorePassword(password: CharArray) {
        stateDir.mkdirs()
        setPrivateDirPermissions(stateDir)
        keystorePassFile.writeText(String(password), StandardCharsets.UTF_8)
        setPrivateFilePermissions(keystorePassFile)
    }

    private fun <T> withKeystorePassword(block: (CharArray) -> T): T {
        val pass = readStoredKeystorePassword() ?: generateRandomKeystorePassword().also {
            runCatching { persistKeystorePassword(it) }
        }
        return try {
            block(pass)
        } finally {
            pass.fill('\u0000')
        }
    }

    private fun generateAndStoreIdentityKeyStore(): KeyStore {
        val pass = generateRandomKeystorePassword()
        return try {
            GlideDropProtocolCore.generateSelfSignedEcKeyStore(
                commonName = "GlideDrop-$serviceId",
                alias = "glidedrop",
                password = pass
            ).also { generated ->
                runCatching {
                    persistKeystorePassword(pass)
                    keystoreFile.outputStream().use { generated.store(it, pass) }
                    setPrivateFilePermissions(keystoreFile)
                }
            }
        } finally {
            pass.fill('\u0000')
        }
    }

    @Synchronized
    private fun ensureIdentityKeyStore(): KeyStore {
        cachedKeyStore?.let { return it }
        stateDir.mkdirs()
        setPrivateDirPermissions(stateDir)
        val ks = if (keystoreFile.isFile) {
            setPrivateFilePermissions(keystoreFile)
            val storedPass = readStoredKeystorePassword()
            if (storedPass != null) {
                try {
                    runCatching {
                        KeyStore.getInstance("PKCS12").apply {
                            keystoreFile.inputStream().use { load(it, storedPass) }
                        }
                    }.getOrElse {
                        generateAndStoreIdentityKeyStore()
                    }
                } finally {
                    storedPass.fill('\u0000')
                }
            } else {
                // One-time migration for pre-existing keystores created with the legacy password.
                val legacyPass = "glidedrop-kmp-local-identity".toCharArray()
                try {
                    val migrated = runCatching {
                        val legacyKs = KeyStore.getInstance("PKCS12").apply {
                            keystoreFile.inputStream().use { load(it, legacyPass) }
                        }
                        val privKey = legacyKs.getKey("glidedrop", legacyPass)
                        val chain = legacyKs.getCertificateChain("glidedrop")
                        if (privKey != null && !chain.isNullOrEmpty()) {
                            val newPass = generateRandomKeystorePassword()
                            val tmpFile = File(stateDir, ".kmp_identity.p12.tmp")
                            try {
                                legacyKs.setKeyEntry("glidedrop", privKey, newPass, chain)
                                tmpFile.outputStream().use { legacyKs.store(it, newPass) }
                                setPrivateFilePermissions(tmpFile)
                                persistKeystorePassword(newPass)
                                try {
                                    java.nio.file.Files.move(
                                        tmpFile.toPath(),
                                        keystoreFile.toPath(),
                                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                                        java.nio.file.StandardCopyOption.ATOMIC_MOVE
                                    )
                                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                                    java.nio.file.Files.move(
                                        tmpFile.toPath(),
                                        keystoreFile.toPath(),
                                        java.nio.file.StandardCopyOption.REPLACE_EXISTING
                                    )
                                }
                                setPrivateFilePermissions(keystoreFile)
                                legacyKs
                            } finally {
                                newPass.fill('\u0000')
                                runCatching { tmpFile.delete() }
                            }
                        } else {
                            null
                        }
                    }.getOrNull()
                    migrated ?: generateAndStoreIdentityKeyStore()
                } finally {
                    legacyPass.fill('\u0000')
                }
            }
        } else {
            generateAndStoreIdentityKeyStore()
        }
        val cert = ks.getCertificate("glidedrop") as X509Certificate
        tlsCertificateFingerprint = GlideDropProtocolCore.sha256FingerprintHex(cert)
        cachedKeyStore = ks
        return ks
    }

    private fun buildServerSslContext(): SSLContext {
        val ks = ensureIdentityKeyStore()
        val kms = withKeystorePassword { pass ->
            GlideDropProtocolCore.buildSingleAliasIdentityKeyManagers(ks, "glidedrop", pass)
        }
        val tms = arrayOf<TrustManager>(GlideDropProtocolCore.SelfSignedClientTrustManager())
        return SSLContext.getInstance("TLS").apply {
            init(kms, tms, random)
        }
    }

    @Synchronized
    fun start() {
        if (_running.value) return
        try {
            val sslCtx = buildServerSslContext()
            val srv = (sslCtx.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
                needClientAuth = true
                GlideDropProtocolCore.configureHighThroughputServerSocket(this)
                bind(InetSocketAddress(0), 64)
            }
            httpsServerSocket = srv
            httpsPort = srv.localPort
            _running.value = true
            updateLocalEndpoints()
            _p2pStatus.value = "Active • mTLS P2P port $httpsPort (${detectPlatformName()})"
            log("GlideDrop ${detectPlatformName()} receiver listening on mTLS port $httpsPort (FP ${tlsCertificateFingerprint.take(12)}…)")

            serverJob = scope.launch {
                while (isActive && _running.value) {
                    val client = try {
                        srv.accept() as SSLSocket
                    } catch (_: Throwable) {
                        break
                    }
                    if (!serverClientSlots.tryAcquire()) {
                        runCatching { client.close() }
                        continue
                    }
                    scope.launch {
                        try {
                            handleIncomingTlsClient(client)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            log("Receiver client error: ${t.message}")
                        } finally {
                            serverClientSlots.release()
                        }
                    }
                }
            }

            startDiscoveryLoop()
            startMdnsDiscovery()
            if (localSendInteropEnabled) {
                startLocalSendEngine()
            }
            if (quickShareInteropEnabled) {
                startQuickShareServer()
            }
            updateLocalEndpoints()
            startUsbScanLoop()
            if (shareCellularInternet) {
                startDesktopProxy()
            }
            refreshCacheSizeAsync()
            if (autoCheckUpdates && autoUpdateCheckedOnStart.compareAndSet(false, true)) {
                scope.launch(Dispatchers.IO) {
                    delay(2_000L)
                    if (autoCheckUpdates) {
                        checkForUpdatesAsync(manual = false)
                    }
                }
            }
        } catch (e: Exception) {
            log("Failed to start receiver: ${e.message}")
            _p2pStatus.value = "Error starting P2P receiver: ${e.message}"
        }
    }

    @Synchronized
    fun stop() {
        if (!_running.compareAndSet(true, false)) return
        for (sock in activeTransferSockets) {
            runCatching { sock.close() }
        }
        activeTransferSockets.clear()
        runCatching { httpsServerSocket?.close() }
        httpsServerSocket = null
        runCatching { discoveryUdpSocket?.close() }
        discoveryUdpSocket = null
        for (sock in ifaceBroadcastSockets.values) {
            runCatching { sock.close() }
        }
        ifaceBroadcastSockets.clear()
        serverJob?.cancel()
        discoveryJob?.cancel()
        usbScanJob?.cancel()
        usbScanJob = null
        runCatching { mdnsDiscovery?.close() }
        mdnsDiscovery = null
        stopLocalSendEngine()
        stopQuickShareServer()
        localSendPeersById.clear()
        quickSharePeersById.clear()
        matchedInteropByNativeId.clear()
        localSendIncomingSenderNames.clear()
        quickShareIncomingSenderNames.clear()
        dismissLocalSendPin()
        discoveredPeers.entries.removeIf {
            it.value.protocolFamily == PeerProtocolFamily.LOCALSEND_V2 ||
                it.value.protocolFamily == PeerProtocolFamily.QUICK_SHARE
        }
        syncPeersFlow()
        for (guard in activeAdbReverseGuards.values) {
            runCatching { guard.close() }
        }
        activeAdbReverseGuards.clear()
        lanRoutesByPeerId.clear()
        lanRoutesByFp.clear()
        usbIdentitiesBySerial.clear()
        usbSerialByFp.clear()
        lastUsbBlockedHint = null
        softApIdleJob?.cancel()
        softApIdleJob = null
        activeSoftApSession?.let { ap ->
            activeSoftApSession = null
            runCatching { WindowsWifiDirectManager.stopSoftAp(ap) }
        }
        browserShareEngine.stop()
        browserShareReceiver.close()
        stopDesktopProxy()
        _transferProgress.value = null
        _incomingAsk.value = null
        _p2pStatus.value = "Receiver Paused"
        log("GlideDrop receiver stopped")
    }

    override fun close() {
        closed.set(true)
        propsSaveJob.getAndSet(null)?.cancel()
        stop()
        savePropsSync(skipIfClosed = false)
        scope.cancel()
    }

    private fun startDesktopProxy() {
        if (proxyServer != null) return
        val srv = HardenedProxyServer.createDefaultJvm(
            port = 0,
            allowLoopbackClients = true,
            logger = { log(it) },
            bindHost = "127.0.0.1"
        )
        if (srv.start()) {
            proxyServer = srv
            _proxyActualPortFlow.value = srv.actualPort
        } else {
            _proxyActualPortFlow.value = 0
        }
    }

    private fun stopDesktopProxy() {
        runCatching { proxyServer?.close() }
        proxyServer = null
        _proxyActualPortFlow.value = 0
    }

    private fun refreshLocalNetworkCacheIfNeeded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - cachedLocalNetAtMs < NET_IFACE_CACHE_TTL_MS && cachedLocalIpv4Addresses.isNotEmpty()) {
            return
        }
        val ips = ArrayList<String>()
        val subnets = ArrayList<Pair<Int, Int>>()
        val ifaceSubnets = ArrayList<Triple<Inet4Address, Int, String>>()
        val broadcasts = LinkedHashSet<InetAddress>()
        val broadcastPairs = ArrayList<Pair<InetAddress, InetAddress>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val ifaceLabel = "${nif.name.orEmpty()} ${nif.displayName.orEmpty()}".lowercase(Locale.US)
                for (ifAddr in nif.interfaceAddresses) {
                    val addr = ifAddr.address
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val bytes = addr.address
                        val b0 = bytes[0].toInt() and 0xFF
                        ips.add(addr.hostAddress)
                        val prefixLen = ifAddr.networkPrefixLength.toInt().coerceIn(0, 32)
                        ifaceSubnets.add(Triple(addr, prefixLen, ifaceLabel))
                        val mask = if (prefixLen == 0) 0 else (-1 shl (32 - prefixLen))
                        val ipInt = (b0 shl 24) or
                            ((bytes[1].toInt() and 0xFF) shl 16) or
                            ((bytes[2].toInt() and 0xFF) shl 8) or
                            (bytes[3].toInt() and 0xFF)
                        if (prefixLen in 1..32 && !addr.isAnyLocalAddress && !addr.isMulticastAddress && b0 != 0 && b0 < 224) {
                            subnets.add((ipInt and mask) to mask)
                        }
                        var dirBcast: InetAddress? = null
                        if (prefixLen in 1..30) {
                            val bcastInt = ipInt or mask.inv()
                            val bcastBytes = byteArrayOf(
                                ((bcastInt ushr 24) and 0xFF).toByte(),
                                ((bcastInt ushr 16) and 0xFF).toByte(),
                                ((bcastInt ushr 8) and 0xFF).toByte(),
                                (bcastInt and 0xFF).toByte()
                            )
                            dirBcast = runCatching {
                                InetAddress.getByAddress(bcastBytes).takeIf { !it.isLoopbackAddress && !it.isAnyLocalAddress }
                            }.getOrNull()
                            if (dirBcast != null) {
                                broadcasts.add(dirBcast)
                                broadcastPairs.add(addr to dirBcast)
                            }
                        }
                        val osBcast = ifAddr.broadcast
                        if (osBcast is Inet4Address && !osBcast.isLoopbackAddress && !osBcast.isAnyLocalAddress) {
                            broadcasts.add(osBcast)
                            if (dirBcast == null || osBcast != dirBcast) {
                                broadcastPairs.add(addr to osBcast)
                            }
                        }
                    }
                }
            }
        }
        runCatching { broadcasts.add(InetAddress.getByName("255.255.255.255")) }
        if (ips.isEmpty()) ips.add("127.0.0.1")
        cachedLocalIpv4Addresses = ips
        cachedLocalIpv4Subnets = subnets
        cachedLocalInterfaceSubnets = ifaceSubnets
        cachedBroadcastTargets = broadcasts.toList()
        cachedBroadcastPairs = broadcastPairs
        cachedLocalNetAtMs = now
    }

    internal fun computeUnicastSweepTargets(
        localSubnets: List<Triple<Inet4Address, Int, String>> = cachedLocalInterfaceSubnets
    ): List<InetAddress> {
        val virtualTokens = listOf(
            "vethernet", "wsl", "docker", "hyper-v", "vmware", "virtualbox",
            "tailscale", "wireguard", "zerotier", "utun", "awdl", "llw", "anpi", "bridge"
        )
        val eligible = ArrayList<Triple<Inet4Address, Int, Boolean>>()
        for ((addr, prefixLen, label) in localSubnets) {
            val raw = addr.address
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) continue
            if (b0 == 0 || b0 == 127 || (b0 == 169 && b1 == 254) || b0 >= 224) continue
            if (prefixLen !in 8..30) continue
            val normLabel = label.lowercase(Locale.US)
            val isVirtual = virtualTokens.any { tok -> normLabel.contains(tok) }
            eligible.add(Triple(addr, prefixLen, isVirtual))
        }
        val hasPhysical = eligible.any { !it.third }
        val filtered = if (hasPhysical) eligible.filter { !it.third } else eligible

        data class SweepCandidate(val prio: Int, val base24: Int, val selfIp: Int, val prefixLen: Int)
        val cands = filtered.map { (addr, prefixLen, _) ->
            val raw = addr.address
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            val prio = when {
                b0 == 192 && b1 == 168 -> 0
                b0 == 10 -> 1
                b0 == 172 && b1 in 16..31 -> 2
                else -> 3
            }
            val ipInt = (b0 shl 24) or (b1 shl 16) or ((raw[2].toInt() and 0xFF) shl 8) or (raw[3].toInt() and 0xFF)
            val base24 = ipInt and 0xFFFFFF00.toInt()
            SweepCandidate(prio, base24, ipInt, prefixLen)
        }.sortedWith(compareBy({ it.prio }, { it.base24 }, { it.selfIp }))

        val seenBlocks = HashSet<Int>()
        val result = ArrayList<InetAddress>(256)
        for (cand in cands) {
            if (!seenBlocks.add(cand.base24)) continue
            if (seenBlocks.size > 3) break
            val (start, endExcl) = if (cand.prefixLen >= 24) {
                val mask = -1 shl (32 - cand.prefixLen)
                val net = cand.selfIp and mask
                val bcast = cand.selfIp or mask.inv()
                (net + 1) to bcast
            } else {
                (cand.base24 + 1) to (cand.base24 + 255)
            }
            var host = start
            while (host < endExcl) {
                if (host != cand.selfIp) {
                    val bytes = byteArrayOf(
                        ((host ushr 24) and 0xFF).toByte(),
                        ((host ushr 16) and 0xFF).toByte(),
                        ((host ushr 8) and 0xFF).toByte(),
                        (host and 0xFF).toByte()
                    )
                    runCatching { InetAddress.getByAddress(bytes) }.getOrNull()?.let { result.add(it) }
                }
                host++
            }
        }
        return result
    }

    private fun localIpv4Addresses(): List<String> {
        refreshLocalNetworkCacheIfNeeded()
        return cachedLocalIpv4Addresses
    }

    internal fun isSameLocalSubnet(
        remoteAddr: InetAddress,
        localSubnets: List<Pair<Int, Int>>? = null
    ): Boolean {
        val remoteIp = remoteAddr.hostAddress?.substringBefore('%') ?: return false
        if (remoteIp == "127.0.0.1") return true
        val raw = remoteAddr.address ?: return false
        if (raw.size != 4) return false
        val subnets = if (localSubnets != null) {
            localSubnets
        } else {
            refreshLocalNetworkCacheIfNeeded()
            cachedLocalIpv4Subnets
        }
        if (subnets.isEmpty()) return false
        val ipInt = ((raw[0].toInt() and 0xFF) shl 24) or
            ((raw[1].toInt() and 0xFF) shl 16) or
            ((raw[2].toInt() and 0xFF) shl 8) or
            (raw[3].toInt() and 0xFF)
        return subnets.any { (net, mask) -> mask != 0 && (ipInt and mask) == net }
    }

    private fun parseStrictIpv4Bytes(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' }) return null
            if (p.length > 1 && p[0] == '0') return null
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v.toByte()
        }
        return out
    }

    private fun parseNumericIpBytes(rawIp: String): ByteArray? {
        val trimmed = rawIp.trim()
        if (trimmed.isEmpty()) return null
        val unwrapped = if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        val zoneStripped = unwrapped.substringBefore('%')
        if (zoneStripped.isEmpty()) return null
        return if (zoneStripped.contains(':')) {
            HardenedProxyServer.parseIpv6Literal(zoneStripped)
        } else {
            parseStrictIpv4Bytes(zoneStripped)
        }
    }

    internal fun isValidLanTransferIp(
        ip: String,
        localSubnets: List<Pair<Int, Int>>? = null
    ): Boolean {
        val raw = parseNumericIpBytes(ip) ?: return false
        val bytes = HardenedProxyServer.unwrapMappedIpv4Bytes(raw)
        if (HardenedProxyServer.isLoopbackBytes(bytes)) return false
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        if (b0 == 0 || b0 == 127 || b0 >= 224) return false
        if (b0 == 169 && b1 == 254) return false
        val addr = runCatching { InetAddress.getByAddress(bytes) }.getOrNull() ?: return false
        return isSameLocalSubnet(addr, localSubnets)
    }

    internal fun isUsbNcmPeerIp(ip: String): Boolean {
        val raw = parseNumericIpBytes(ip) ?: return false
        val bytes = HardenedProxyServer.unwrapMappedIpv4Bytes(raw)
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        if (b0 == 0 || b0 == 127 || b0 >= 224) return false
        if (b0 == 169 && b1 == 254 && b2 == 169 && b3 == 254) return false
        val isPrivateOrLinkLocal = b0 == 10 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 169 && b1 == 254)
        if (!isPrivateOrLinkLocal) return false
        val usbIfaces = UsbTransportBridge.detectUsbNetworkInterfaces()
        if (usbIfaces.isEmpty()) return false
        refreshLocalNetworkCacheIfNeeded()
        val prefixByIp = cachedLocalInterfaceSubnets.associate { (addr, prefixLen, _) ->
            (addr.hostAddress?.substringBefore('%') ?: "") to prefixLen
        }
        val ipInt = (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        return usbIfaces.any { iface ->
            iface.addresses.any { localIp ->
                if (localIp == ip) return@any false
                val localBytes = parseStrictIpv4Bytes(localIp) ?: return@any false
                val prefixLen = prefixByIp[localIp]?.takeIf { it in 1..30 } ?: 24
                val mask = -1 shl (32 - prefixLen)
                val localInt = ((localBytes[0].toInt() and 0xFF) shl 24) or
                    ((localBytes[1].toInt() and 0xFF) shl 16) or
                    ((localBytes[2].toInt() and 0xFF) shl 8) or
                    (localBytes[3].toInt() and 0xFF)
                (ipInt and mask) == (localInt and mask)
            }
        }
    }

    internal fun isValidHttpsTransferTarget(
        targetHost: String,
        isUsbMode: Boolean,
        hasActiveUsbLoopbackForward: Boolean,
        allowDirectLoopbackTest: Boolean = false,
        localSubnets: List<Pair<Int, Int>>? = null
    ): Boolean {
        val raw = parseNumericIpBytes(targetHost) ?: return false
        val bytes = HardenedProxyServer.unwrapMappedIpv4Bytes(raw)
        if (HardenedProxyServer.isLoopbackBytes(bytes)) {
            return (isUsbMode && hasActiveUsbLoopbackForward) || allowDirectLoopbackTest
        }
        if (isUsbNcmPeerIp(targetHost)) return true
        return isValidLanTransferIp(targetHost, localSubnets)
    }

    private fun updateLocalEndpoints() {
        refreshLocalNetworkCacheIfNeeded(force = true)
        val ips = cachedLocalIpv4Addresses
        val list = ArrayList<String>(ips.size + 2)
        ips.forEach { ip -> list.add("https://$ip:$httpsPort (W2P2 v3 • mTLS)") }
        localSendEngine?.currentPort()?.takeIf { it in 1..65535 }?.let { lsPort ->
            val scheme = if (localSendEngine?.currentDeviceInfo()?.protocol == LocalSendProtocol.HTTP) "http" else "https"
            ips.firstOrNull()?.let { ip -> list.add("$scheme://$ip:$lsPort (LocalSend v2.1)") }
        }
        quickShareServer?.boundPort?.takeIf { it in 1..65535 }?.let { qsPort ->
            ips.firstOrNull()?.let { ip -> list.add("tcp://$ip:$qsPort (Quick Share LAN)") }
        }
        _localEndpoints.value = list
    }

    private fun persistPinnedServiceFps() {
        val serialized = pinnedServiceFp.entries.joinToString(",") { "${it.key}=${it.value}" }
        props.setProperty("pinned_service_fps", serialized)
        saveProps()
    }

    internal fun processDiscoveryDatagram(msg: String, remoteAddress: InetAddress): Boolean {
        // Format: GLIDEDROP_V3\t<serviceId>\t<httpsPort>\t<tlsFp>\t<deviceName>[\t<platform>]
        val parts = msg.split('\t')
        if (parts.size < 5 || parts[0] != "GLIDEDROP_V3") return false
        val remoteServiceId = parts[1].trim()
        if (remoteServiceId.isEmpty() || remoteServiceId == serviceId) return false
        val remotePort = parts[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return false
        val remoteFp = parts[3].trim()
        if (!GlideDropProtocolCore.isValidSha256Fingerprint(remoteFp)) return false
        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(remoteFp)
        val remoteIp = remoteAddress.hostAddress?.substringBefore('%') ?: return false
        if (remoteIp != "127.0.0.1" && remoteIp in localIpv4Addresses()) return false
        if (!isSameLocalSubnet(remoteAddress)) {
            log("Discovery: ignored beacon for $remoteServiceId from off-subnet IP $remoteIp")
            return false
        }
        val existingPinnedFp = pinnedServiceFp[remoteServiceId]
        if (existingPinnedFp != null && existingPinnedFp != normFp) {
            log("Security: ignored conflicting TLS fingerprint for $remoteServiceId from $remoteIp")
            return false
        }
        val rawName = GlideDropProtocolCore.sanitizeUiText(parts[4], 64, "Nearby Peer")
        val remotePlatform = if (parts.size >= 6) {
            GlideDropProtocolCore.sanitizeUiText(parts[5], 24, "")
        } else {
            ""
        }
        val remoteName = if (remotePlatform.isNotEmpty() && !rawName.contains(remotePlatform, ignoreCase = true)) {
            "$rawName ($remotePlatform)"
        } else {
            rawName
        }
        val peerId = "desktop-$remoteServiceId"
        if (discoveredPeers.size >= MAX_DISCOVERED_PEERS && !discoveredPeers.containsKey(peerId)) {
            return false
        }
        if (existingPinnedFp == null) {
            if (pinnedServiceFp.size >= MAX_PINNED_SERVICES) {
                log("Security: pinned service store full ($MAX_PINNED_SERVICES); ignoring new TOFU peer $remoteServiceId")
                return false
            }
            val prev = pinnedServiceFp.putIfAbsent(remoteServiceId, normFp)
            if (prev == null) persistPinnedServiceFps()
        }
        val prevPeerId = serviceIdToPeerId.put(remoteServiceId, peerId)
        if (prevPeerId != null && prevPeerId != peerId) {
            discoveredPeers.remove(prevPeerId)
            peerTlsFingerprints.remove(prevPeerId)
        }
        peerTlsFingerprints[peerId] = normFp
        peerTlsFingerprints[remoteIp] = normFp
        val nowMs = System.currentTimeMillis()
        if (recentKnownPeerIps.size >= 64 && !recentKnownPeerIps.containsKey(remoteIp)) {
            recentKnownPeerIps.entries.removeIf { (nowMs - it.value) > 600_000L }
        }
        if (recentKnownPeerIps.size < 64 || recentKnownPeerIps.containsKey(remoteIp)) {
            recentKnownPeerIps[remoteIp] = nowMs
        }
        val isNewPeer = !discoveredPeers.containsKey(peerId)
        recordLanRoute(
            peerId = peerId,
            name = remoteName,
            platform = remotePlatform.ifEmpty { "Desktop" },
            fp = normFp,
            host = remoteIp,
            port = remotePort,
            sourceTag = "UDP"
        )
        usbSerialByFp[normFp]?.let { serial ->
            discoveredPeers.remove("usb-$serial")
        }
        discoveredPeers[peerId] = GlideDropPeer(
            id = peerId,
            name = remoteName,
            host = remoteIp,
            port = remotePort,
            rssi = -46,
            transport = "5GHz P2P • W2P2 v3",
            lastSeenMs = nowMs
        )
        syncPeersFlow()
        if (isNewPeer) {
            log("Discovered nearby peer: $remoteName at $remoteIp:$remotePort")
        }
        val lastReply = lastUnicastReplyMs[remoteIp] ?: 0L
        val shouldReply = isNewPeer || nowMs - lastReply >= 10_000L
        if (shouldReply && (lastUnicastReplyMs.size < MAX_UNICAST_REPLY_CACHE || lastUnicastReplyMs.containsKey(remoteIp))) {
            lastUnicastReplyMs[remoteIp] = nowMs
        }
        return shouldReply
    }

    private fun startDiscoveryLoop() {
        discoveryJob?.cancel()
        discoveryJob = scope.launch {
            val udp = runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DISCOVERY_UDP_PORT))
                }
            }.getOrElse {
                runCatching { DatagramSocket(0).apply { broadcast = true } }.getOrNull()
            }
            discoveryUdpSocket = udp
            try {
                // Listener coroutine
                if (udp != null) {
                    launch {
                        val buf = ByteArray(1024)
                        while (isActive && _running.value) {
                            val pkt = DatagramPacket(buf, buf.size)
                            try {
                                udp.receive(pkt)
                                val msg = String(pkt.data, 0, pkt.length, StandardCharsets.UTF_8).trim()
                                val remoteIp = pkt.address.hostAddress?.substringBefore('%') ?: continue
                                if (processDiscoveryDatagram(msg, pkt.address) &&
                                    (lastUnicastReplyMs.size < MAX_UNICAST_REPLY_CACHE || lastUnicastReplyMs.containsKey(remoteIp))
                                ) {
                                    lastUnicastReplyMs[remoteIp] = System.currentTimeMillis()
                                    sendDiscoveryBeaconTo(pkt.address, pkt.port)
                                }
                            } catch (_: Throwable) {
                                if (!_running.value) break
                            }
                        }
                    }
                }

                // Periodic broadcaster + macOS daemon active_peers.json bridge + unicast subnet sweep
                var lastSweepAtMs = 0L
                while (isActive && _running.value) {
                    broadcastDiscoveryBeacon()
                    val nowLoopMs = System.currentTimeMillis()
                    val sweepIntervalMs = if (discoveredPeers.size < 2) 8_000L else 25_000L
                    if (lastSweepAtMs == 0L || (nowLoopMs - lastSweepAtMs) >= sweepIntervalMs) {
                        lastSweepAtMs = nowLoopMs
                        launch(Dispatchers.IO) { sweepUnicastDiscoverySubnets() }
                    }
                    importMacDaemonPeersIfPresent()
                    pruneExpiredPeers()
                    delay(1_500L)
                }
            } finally {
                runCatching { udp?.close() }
                if (discoveryUdpSocket === udp) discoveryUdpSocket = null
            }
        }
    }

    private fun discoveryBroadcastTargets(): List<InetAddress> {
        refreshLocalNetworkCacheIfNeeded()
        return cachedBroadcastTargets
    }

    private fun sendDiscoveryBeaconTo(target: InetAddress, senderPort: Int = DISCOVERY_UDP_PORT) {
        val udp = discoveryUdpSocket ?: return
        if (httpsPort <= 0 || tlsCertificateFingerprint.isEmpty()) return
        val payload = "GLIDEDROP_V3\t$serviceId\t$httpsPort\t$tlsCertificateFingerprint\t$deviceName\t${detectPlatformName()}"
            .toByteArray(StandardCharsets.UTF_8)
        runCatching {
            val pkt = DatagramPacket(payload, payload.size, target, DISCOVERY_UDP_PORT)
            udp.send(pkt)
        }
        if (senderPort in 1..65535 && senderPort != DISCOVERY_UDP_PORT) {
            runCatching {
                val pkt2 = DatagramPacket(payload, payload.size, target, senderPort)
                udp.send(pkt2)
            }
        }
    }

    private fun broadcastDiscoveryBeacon() {
        val udp = discoveryUdpSocket ?: return
        if (httpsPort <= 0 || tlsCertificateFingerprint.isEmpty()) return
        val payload = "GLIDEDROP_V3\t$serviceId\t$httpsPort\t$tlsCertificateFingerprint\t$deviceName\t${detectPlatformName()}"
            .toByteArray(StandardCharsets.UTF_8)
        for (target in discoveryBroadcastTargets()) {
            runCatching {
                val pkt = DatagramPacket(payload, payload.size, target, DISCOVERY_UDP_PORT)
                udp.send(pkt)
            }
        }
        // On multi-homed hosts (Windows Hyper-V/WSL/VPN), also send from each IPv4 interface directly
        val pairs = cachedBroadcastPairs
        for ((localAddr, bcastAddr) in pairs) {
            runCatching {
                val ifSock = ifaceBroadcastSockets[localAddr]?.takeIf { !it.isClosed }
                    ?: DatagramSocket(0, localAddr).apply { broadcast = true }.also { created ->
                        ifaceBroadcastSockets.putIfAbsent(localAddr, created)?.let { existing ->
                            if (existing !== created && !existing.isClosed) {
                                runCatching { created.close() }
                            }
                        }
                    }
                ifSock.send(DatagramPacket(payload, payload.size, bcastAddr, DISCOVERY_UDP_PORT))
            }.onFailure {
                ifaceBroadcastSockets.remove(localAddr)?.let { dead -> runCatching { dead.close() } }
            }
        }
        // Direct unicast keep-alive for discovered / recently seen LAN peers (works when router blocks broadcasts)
        val nowMs = System.currentTimeMillis()
        recentKnownPeerIps.entries.removeIf { (nowMs - it.value) > 600_000L }
        val knownIps = LinkedHashSet<String>()
        for (p in discoveredPeers.values) {
            val h = p.host.trim()
            if (h.contains('.') && !h.startsWith("ble-") && !h.startsWith("desktop-")) {
                knownIps.add(h)
            }
        }
        knownIps.addAll(recentKnownPeerIps.keys)
        for (peerIp in knownIps) {
            runCatching {
                val addr = InetAddress.getByName(peerIp)
                udp.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_UDP_PORT))
            }
        }
    }

    private suspend fun sweepUnicastDiscoverySubnets() {
        val udp = discoveryUdpSocket ?: return
        if (httpsPort <= 0 || tlsCertificateFingerprint.isEmpty()) return
        if (!unicastSweepInFlight.compareAndSet(false, true)) return
        try {
            refreshLocalNetworkCacheIfNeeded()
            val targets = computeUnicastSweepTargets()
            if (targets.isEmpty()) return
            val payload = "GLIDEDROP_V3\t$serviceId\t$httpsPort\t$tlsCertificateFingerprint\t$deviceName\t${detectPlatformName()}"
                .toByteArray(StandardCharsets.UTF_8)
            val localIfacesBy24 = HashMap<Int, Inet4Address>()
            for ((addr, _, _) in cachedLocalInterfaceSubnets) {
                val raw = addr.address
                val base24 = ((raw[0].toInt() and 0xFF) shl 24) or
                    ((raw[1].toInt() and 0xFF) shl 16) or
                    ((raw[2].toInt() and 0xFF) shl 8)
                localIfacesBy24.putIfAbsent(base24, addr)
            }
            val ifSockets = HashMap<Inet4Address, DatagramSocket>()
            try {
                for ((idx, target) in targets.withIndex()) {
                    if (!_running.value) break
                    if (idx > 0 && idx % 24 == 0) {
                        delay(15L)
                    }
                    runCatching { udp.send(DatagramPacket(payload, payload.size, target, DISCOVERY_UDP_PORT)) }
                    if (localIfacesBy24.size > 1) {
                        val raw = target.address
                        if (raw.size == 4) {
                            val base24 = ((raw[0].toInt() and 0xFF) shl 24) or
                                ((raw[1].toInt() and 0xFF) shl 16) or
                                ((raw[2].toInt() and 0xFF) shl 8)
                            localIfacesBy24[base24]?.let { localAddr ->
                                runCatching {
                                    val sock = ifSockets.getOrPut(localAddr) { DatagramSocket(0, localAddr) }
                                    sock.send(DatagramPacket(payload, payload.size, target, DISCOVERY_UDP_PORT))
                                }
                            }
                        }
                    }
                }
            } finally {
                for (s in ifSockets.values) {
                    runCatching { s.close() }
                }
            }
        } finally {
            unicastSweepInFlight.set(false)
        }
    }

    private fun importMacDaemonPeersIfPresent() {
        val activePeersJson = File(stateDir, "active_peers.json")
        if (!activePeersJson.isFile) return
        var modified = false
        runCatching {
            val mtime = activePeersJson.lastModified()
            val len = activePeersJson.length()
            if (mtime == lastActivePeersMtimeMs && len == lastActivePeersLength) {
                return
            }
            lastActivePeersMtimeMs = mtime
            lastActivePeersLength = len
            val raw = activePeersJson.readText(StandardCharsets.UTF_8)
            val nowSec = System.currentTimeMillis() / 1000.0
            for (match in PEER_OBJECT_REGEX.findAll(raw)) {
                val obj = match.value
                val id = PEER_ID_REGEX.find(obj)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: continue
                if (id == "desktop-$serviceId") continue
                if (discoveredPeers.size >= MAX_DISCOVERED_PEERS && !discoveredPeers.containsKey(id)) continue
                val updatedAt = PEER_UPDATED_AT_REGEX.find(obj)?.groupValues?.get(1)?.toDoubleOrNull()
                if (updatedAt != null && nowSec - updatedAt > 15.0) continue
                val rawName = PEER_NAME_REGEX.find(obj)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: continue
                val name = GlideDropProtocolCore.sanitizeUiText(rawName, 64, "Nearby Peer")
                val endpoint = PEER_ENDPOINT_REGEX.find(obj)?.groupValues?.get(1).orEmpty().trim()
                val transport = PEER_TRANSPORT_REGEX.find(obj)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
                    ?: "5GHz P2P • BLE"
                val rssi = PEER_RSSI_REGEX.find(obj)?.groupValues?.get(1)?.toIntOrNull() ?: -52
                val tlsFp = PEER_TLS_FP_REGEX.find(obj)?.groupValues?.get(1).orEmpty().trim()
                // If already discovered directly over UDP with a live host/port, keep the direct socket entry
                val existing = discoveredPeers[id]
                if (existing != null && !existing.host.startsWith("ble-") && !existing.host.startsWith("desktop-")) {
                    continue
                }
                val (parsedHost, parsedPort) = if (endpoint.isNotEmpty()) {
                    val (h, p) = HardenedProxyServer.parseAuthority(endpoint, httpsPort)
                    (h.ifEmpty { id }) to (if (p in 1..65535) p else httpsPort)
                } else {
                    id to httpsPort
                }
                if (GlideDropProtocolCore.isValidSha256Fingerprint(tlsFp)) {
                    val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(tlsFp)
                    peerTlsFingerprints[id] = normFp
                    peerTlsFingerprints[parsedHost] = normFp
                }
                discoveredPeers[id] = GlideDropPeer(
                    id = id,
                    name = name,
                    host = parsedHost,
                    port = parsedPort,
                    rssi = rssi,
                    transport = transport,
                    lastSeenMs = System.currentTimeMillis()
                )
                modified = true
            }
        }
        if (modified) {
            syncPeersFlow()
        }
    }

    private fun pruneExpiredPeers() {
        val now = System.currentTimeMillis()
        val removedIds = ArrayList<String>()
        val removedHosts = ArrayList<String>()
        val it = discoveredPeers.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (now - entry.value.lastSeenMs > PEER_TTL_MS) {
                removedIds.add(entry.key)
                removedHosts.add(entry.value.host)
                it.remove()
            }
        }
        for (pid in removedIds) {
            peerTlsFingerprints.remove(pid)
            lanRoutesByPeerId.remove(pid)
            localSendPeersById.remove(pid)
            quickSharePeersById.remove(pid)
            serviceIdToPeerId.entries.removeIf { it.value == pid }
        }
        for (host in removedHosts) {
            if (discoveredPeers.values.none { it.host == host }) {
                peerTlsFingerprints.remove(host)
                lastUnicastReplyMs.remove(host)
            }
        }
        lastUnicastReplyMs.entries.removeIf { (_, ts) -> now - ts > PEER_TTL_MS * 2 }
        if (removedIds.isNotEmpty()) {
            syncPeersFlow()
        }
    }

    private fun configureHighThroughputSocketLadder(socket: Socket, soTimeoutMs: Int = 60_000) {
        GlideDropProtocolCore.configureHighThroughputSocket(socket, soTimeoutMs)
    }

    private fun buildLocalMdnsServiceInfo(): MdnsServiceInfo {
        val instanceName = "GlideDrop-${serviceId.take(16)}"
        val txt = MdnsServiceInfo.buildTxt(
            id = serviceId,
            name = deviceName,
            platform = detectPlatformName(),
            fp = tlsCertificateFingerprint,
            port = httpsPort
        )
        return MdnsServiceInfo(
            instanceName = instanceName,
            serviceType = MdnsConstants.SERVICE_TYPE_LOCAL,
            port = httpsPort,
            txt = txt
        )
    }

    private fun recordLanRoute(
        peerId: String,
        name: String,
        platform: String,
        fp: String,
        host: String,
        port: Int,
        sourceTag: String
    ) {
        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(fp)
        val existing = lanRoutesByPeerId[peerId]
        val via = when {
            existing == null -> sourceTag
            existing.discoveredVia.contains(sourceTag) -> existing.discoveredVia
            else -> "mDNS + UDP"
        }
        val route = LanMdnsRoute(
            id = peerId,
            name = name,
            platform = platform,
            fp = normFp,
            host = host,
            port = port,
            discoveredVia = via,
            lastSeenMs = System.currentTimeMillis()
        )
        lanRoutesByPeerId[peerId] = route
        lanRoutesByFp[normFp] = route
    }

    private fun activeMdnsBrowseTypes(): List<String> = buildList {
        add(MdnsConstants.SERVICE_TYPE_LOCAL)
        if (localSendInteropEnabled) add(LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL)
        if (quickShareInteropEnabled) add(QuickShareMdns.SERVICE_TYPE_LOCAL)
    }

    private fun buildLocalSendMdnsServiceInfo(info: LocalSendDeviceInfo): MdnsServiceInfo {
        val instName = GlideDropProtocolCore.sanitizeUiText(info.alias, 48, "GlideDrop")
        return MdnsServiceInfo(
            instanceName = instName,
            serviceType = LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL,
            port = info.port,
            txt = LocalSendEngine.buildMdnsTxtAttributes(info)
        )
    }

    private fun buildQuickShareMdnsServiceInfo(srv: QuickShareEngine.QuickShareServer): MdnsServiceInfo {
        val instName = QuickShareMdns.encodeInstanceName(srv.endpointId)
        val txt = QuickShareMdns.buildTxtRecords(
            deviceName = deviceName,
            deviceType = QuickShareMdns.DeviceType.LAPTOP,
            port = srv.boundPort
        )
        return MdnsServiceInfo(
            instanceName = instName,
            serviceType = QuickShareMdns.SERVICE_TYPE_LOCAL,
            port = srv.boundPort,
            txt = txt
        )
    }

    private fun removePeersByFamily(family: PeerProtocolFamily) {
        val removed = discoveredPeers.entries.filter { it.value.protocolFamily == family }.map { it.key }
        for (pid in removed) {
            discoveredPeers.remove(pid)
            localSendPeersById.remove(pid)
            quickSharePeersById.remove(pid)
        }
        if (family == PeerProtocolFamily.LOCALSEND_V2) localSendPeersById.clear()
        if (family == PeerProtocolFamily.QUICK_SHARE) quickSharePeersById.clear()
        if (removed.isNotEmpty()) syncPeersFlow()
    }

    private fun startMdnsDiscovery() {
        runCatching { mdnsDiscovery?.close() }
        val mdns = MdnsDiscovery(
            serviceTypes = activeMdnsBrowseTypes(),
            listener = object : MdnsDiscovery.Listener {
                override fun onServiceDiscovered(service: MdnsServiceInfo) {
                    dispatchMdnsServiceUp(service)
                }

                override fun onServiceUpdated(service: MdnsServiceInfo) {
                    dispatchMdnsServiceUp(service)
                }

                override fun onServiceLost(instanceName: String, service: MdnsServiceInfo?) {
                    dispatchMdnsServiceLost(instanceName, service)
                }
            }
        )
        mdnsDiscovery = mdns
        val adv = if (httpsPort in 1..65535 && GlideDropProtocolCore.isValidSha256Fingerprint(tlsCertificateFingerprint)) {
            buildLocalMdnsServiceInfo()
        } else {
            null
        }
        localSendEngine?.currentDeviceInfo()?.let { lsInfo ->
            if (localSendInteropEnabled) {
                mdns.registerService(buildLocalSendMdnsServiceInfo(lsInfo))
            }
        }
        quickShareServer?.let { qsSrv ->
            if (quickShareInteropEnabled) {
                mdns.registerService(buildQuickShareMdnsServiceInfo(qsSrv))
            }
        }
        runCatching { mdns.start(advertise = adv, browse = true) }.onFailure { err ->
            log("mDNS startup warning: ${err.message}")
        }
    }

    private fun dispatchMdnsServiceUp(service: MdnsServiceInfo) {
        when (MdnsCodec.normalizeServiceType(service.serviceType).lowercase(Locale.US)) {
            LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL.lowercase(Locale.US) -> handleLocalSendMdnsServiceUp(service)
            QuickShareMdns.SERVICE_TYPE_LOCAL.lowercase(Locale.US) -> handleQuickShareMdnsServiceUp(service)
            else -> handleMdnsServiceUp(service)
        }
    }

    private fun dispatchMdnsServiceLost(instanceName: String, service: MdnsServiceInfo?) {
        val rawType = service?.serviceType?.takeIf { it.isNotBlank() } ?: MdnsConstants.SERVICE_TYPE_LOCAL
        when (MdnsCodec.normalizeServiceType(rawType).lowercase(Locale.US)) {
            LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL.lowercase(Locale.US) -> handleLocalSendMdnsServiceLost(instanceName, service)
            QuickShareMdns.SERVICE_TYPE_LOCAL.lowercase(Locale.US) -> handleQuickShareMdnsServiceLost(instanceName, service)
            else -> handleMdnsServiceLost(instanceName, service)
        }
    }

    private fun isSelfLocalIpv4(rawHost: String?): Boolean {
        val ip = rawHost?.trim()?.substringBefore('%').orEmpty()
        if (ip.isEmpty()) return false
        if (ip == "127.0.0.1" || ip == "::1" || ip == "0.0.0.0") return true
        refreshLocalNetworkCacheIfNeeded()
        return ip in cachedLocalIpv4Addresses
    }

    private fun stripBonjourSuffix(raw: String): String =
        raw.trim().replace(Regex("\\s*\\(\\d+\\)$"), "")

    private fun selectValidLanAddress(addresses: List<InetAddress>): String? {
        val usableAddrs = addresses.filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isAnyLocalAddress && !it.isMulticastAddress }
        refreshLocalNetworkCacheIfNeeded()
        val localIps = cachedLocalIpv4Addresses
        val chosenAddr = usableAddrs.firstOrNull { addr ->
            val ip = addr.hostAddress?.substringBefore('%') ?: return@firstOrNull false
            if (ip == "127.0.0.1" || ip in localIps) return@firstOrNull false
            isUsbNcmPeerIp(ip) || (isValidLanTransferIp(ip) && isSameLocalSubnet(addr))
        } ?: return null
        return chosenAddr.hostAddress?.substringBefore('%')
    }

    private fun localSendPeerId(lsPeer: LocalSendPeer): String {
        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(lsPeer.fingerprint)
        return if (normFp.isNotEmpty()) {
            "localsend-${normFp.take(16)}"
        } else {
            "localsend-${lsPeer.host}-${lsPeer.port}"
        }
    }

    private fun startLocalSendEngine() {
        if (!localSendInteropEnabled || !_running.value) return
        if (localSendEngine?.isRunning() == true) return
        val engine = LocalSendEngine(
            listener = object : LocalSendListener {
                override fun onPeerDiscovered(peer: LocalSendPeer) {
                    handleLocalSendMulticastPeer(peer)
                }

                override fun onPeerUpdated(peer: LocalSendPeer) {
                    handleLocalSendMulticastPeer(peer)
                }

                override fun onPeerLost(fingerprint: String, peer: LocalSendPeer?) {
                    val peerId = peer?.let { localSendPeerId(it) } ?: return
                    val existing = localSendPeersById[peerId]
                    if (existing != null && existing.discoveredVia == "Multicast") {
                        localSendPeersById.remove(peerId)
                        discoveredPeers.remove(peerId)
                        syncPeersFlow()
                    }
                }

                override fun onIncomingRequest(request: LocalSendIncomingRequest): LocalSendIncomingDecision {
                    return handleLocalSendIncomingRequest(request)
                }

                override fun onTransferProgress(progress: LocalSendProgress) {
                    handleLocalSendIncomingProgress(progress)
                }

                override fun onTextReceived(sessionId: String, sender: LocalSendDeviceInfo, text: String, savedFile: File?) {
                    handleLocalSendTextReceived(sessionId, sender, text, savedFile)
                }

                override fun onSessionCompleted(sessionId: String, files: List<LocalSendReceivedFile>) {
                    handleLocalSendSessionCompleted(sessionId, files)
                }

                override fun onSessionCancelled(sessionId: String) {
                    localSendIncomingSenderNames.remove(sessionId)
                    _transferProgress.value = null
                }
            },
            onLog = { msg -> log(msg) },
            stateDir = stateDir
        )
        val devInfo = runCatching {
            engine.start(
                LocalSendServerConfig(
                    alias = deviceName,
                    deviceModel = detectPlatformName(),
                    deviceType = LocalSendDeviceType.DESKTOP,
                    preferredPort = LocalSendConstants.DEFAULT_PORT,
                    allowEphemeralFallback = true,
                    bindHost = "0.0.0.0",
                    useHttps = true,
                    downloadsDir = downloadsDir,
                    requiredPin = incomingLocalSendPin.takeIf { it.isNotEmpty() },
                    enableMulticast = true,
                    multicastGroup = LocalSendConstants.MULTICAST_GROUP,
                    multicastPort = LocalSendConstants.MULTICAST_PORT,
                    registerOnMulticastAnnounce = true
                )
            )
        }.onFailure { err ->
            log("LocalSend startup warning: ${err.message}")
        }.getOrNull() ?: return
        localSendEngine = engine
        mdnsDiscovery?.registerService(buildLocalSendMdnsServiceInfo(devInfo))
        runCatching { engine.announceMulticast(announce = true) }
    }

    private fun stopLocalSendEngine() {
        val engine = localSendEngine
        localSendEngine = null
        if (engine != null) {
            runCatching { engine.announceMulticast(announce = false) }
            runCatching { engine.stop() }
        }
        mdnsDiscovery?.unregisterService(LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL)
    }

    private fun startQuickShareServer() {
        if (!quickShareInteropEnabled || !_running.value) return
        if (quickShareServer != null) return
        val srv = runCatching {
            QuickShareEngine.QuickShareServer(
                deviceName = deviceName,
                downloadsDir = downloadsDir,
                requestedPort = QuickShareEngine.DEFAULT_PORT,
                allowEphemeralFallback = true,
                listener = object : QuickShareEngine.ServerListener {
                    override fun onIncomingOffer(offer: QuickShareEngine.IncomingTransferOffer): Boolean {
                        return handleQuickShareIncomingOffer(offer)
                    }

                    override fun onProgress(sessionId: String, progress: QuickShareEngine.TransferProgress) {
                        handleQuickShareIncomingProgress(sessionId, progress)
                    }

                    override fun onSessionCompleted(result: QuickShareEngine.ServerSessionResult) {
                        handleQuickShareSessionCompleted(result)
                    }
                }
            )
        }.onFailure { err ->
            log("Quick Share startup warning: ${err.message}")
        }.getOrNull() ?: return
        quickShareServer = srv
        log("Quick Share LAN listening on port ${srv.boundPort} (endpoint ${srv.endpointId})")
        mdnsDiscovery?.registerService(buildQuickShareMdnsServiceInfo(srv))
    }

    private fun stopQuickShareServer() {
        val srv = quickShareServer
        quickShareServer = null
        runCatching { srv?.close() }
        mdnsDiscovery?.unregisterService(QuickShareMdns.SERVICE_TYPE_LOCAL)
    }

    internal fun handleLocalSendMulticastPeer(lsPeer: LocalSendPeer) {
        if (!localSendInteropEnabled) return
        val selfFp = localSendEngine?.currentDeviceInfo()?.fingerprint
        if (!selfFp.isNullOrBlank() && selfFp.equals(lsPeer.fingerprint, ignoreCase = true)) return
        val host = lsPeer.host.trim()
        if (host.isEmpty() || isSelfLocalIpv4(host)) return
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return
        if (!isUsbNcmPeerIp(host) && !(isValidLanTransferIp(host) && isSameLocalSubnet(addr))) {
            return
        }
        upsertLocalSendPeer(lsPeer, sourceTag = "Multicast")
    }

    internal fun handleLocalSendMdnsServiceUp(service: MdnsServiceInfo) {
        if (!localSendInteropEnabled) return
        val remoteIp = selectValidLanAddress(service.addresses) ?: return
        if (isSelfLocalIpv4(remoteIp)) return
        val fallbackPort = service.port.takeIf { it in 1..65535 }
        val lsPeer = LocalSendEngine.parseMdnsTxtAttributes(
            txt = service.txt,
            host = remoteIp,
            fallbackPort = fallbackPort
        ) ?: return
        val selfFp = localSendEngine?.currentDeviceInfo()?.fingerprint
        if (!selfFp.isNullOrBlank() && selfFp.equals(lsPeer.fingerprint, ignoreCase = true)) return
        upsertLocalSendPeer(lsPeer, sourceTag = "mDNS")
    }

    private fun handleLocalSendMdnsServiceLost(instanceName: String, service: MdnsServiceInfo?) {
        val fp = service?.txt?.get(LocalSendConstants.TXT_KEY_FINGERPRINT)?.trim().orEmpty()
        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(fp)
        val cleanInst = stripBonjourSuffix(instanceName)
        val matched = if (normFp.isNotEmpty()) {
            localSendPeersById.values.firstOrNull {
                GlideDropProtocolCore.normalizeTlsFingerprint(it.lsPeer.fingerprint) == normFp
            }
        } else {
            localSendPeersById.values.firstOrNull {
                it.lsPeer.alias.equals(cleanInst, ignoreCase = true)
            }
        } ?: return
        if (matched.discoveredVia == "mDNS") {
            localSendPeersById.remove(matched.peerId)
            discoveredPeers.remove(matched.peerId)
            syncPeersFlow()
        }
    }

    private fun upsertLocalSendPeer(lsPeer: LocalSendPeer, sourceTag: String) {
        val peerId = localSendPeerId(lsPeer)
        if (discoveredPeers.size >= MAX_DISCOVERED_PEERS && !discoveredPeers.containsKey(peerId)) return
        val existing = localSendPeersById[peerId]
        val via = when {
            existing == null -> sourceTag
            existing.discoveredVia.contains(sourceTag) -> existing.discoveredVia
            else -> "mDNS + Multicast"
        }
        val nowMs = System.currentTimeMillis()
        localSendPeersById[peerId] = LocalSendRouteInfo(
            peerId = peerId,
            lsPeer = lsPeer,
            discoveredVia = via,
            lastSeenMs = nowMs
        )
        val displayName = GlideDropProtocolCore.sanitizeUiText(lsPeer.alias, 64, "LocalSend Device")
        val isNew = !discoveredPeers.containsKey(peerId)
        discoveredPeers[peerId] = GlideDropPeer(
            id = peerId,
            name = displayName,
            host = lsPeer.host,
            port = lsPeer.port,
            rssi = -45,
            transport = if (lsPeer.protocol == LocalSendProtocol.HTTPS) "LocalSend • HTTPS" else "LocalSend • HTTP",
            lastSeenMs = nowMs,
            protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
            badgeLabel = "LocalSend"
        )
        syncPeersFlow()
        if (isNew) {
            log("Discovered LocalSend peer: $displayName at ${lsPeer.host}:${lsPeer.port}")
        }
    }

    internal fun decodeQuickShareEndpointInfo(service: MdnsServiceInfo): QuickShareMdns.EndpointInfo? {
        val rawN = service.rawTxt[QuickShareMdns.TXT_KEY_ENDPOINT_INFO]
            ?: service.rawTxt.entries.firstOrNull {
                it.key.equals(QuickShareMdns.TXT_KEY_ENDPOINT_INFO, ignoreCase = true)
            }?.value
        if (rawN != null && rawN.isNotEmpty()) {
            val looksBase64Url = rawN.all { b ->
                val c = b.toInt() and 0xFF
                c in 'A'.code..'Z'.code ||
                    c in 'a'.code..'z'.code ||
                    c in '0'.code..'9'.code ||
                    c == '-'.code ||
                    c == '_'.code ||
                    c == '='.code
            }
            if (looksBase64Url) {
                QuickShareMdns.decodeTxtN(String(rawN, StandardCharsets.US_ASCII))?.let { return it }
            }
            QuickShareMdns.decodeEndpointInfo(rawN)?.let { return it }
        }
        return QuickShareMdns.parseService(service)
    }

    internal fun handleQuickShareMdnsServiceUp(service: MdnsServiceInfo) {
        if (!quickShareInteropEnabled) return
        val endpointInfo = decodeQuickShareEndpointInfo(service) ?: return
        if (!endpointInfo.visible) return
        val cleanInst = stripBonjourSuffix(service.instanceName)
        val endpointId = QuickShareMdns.decodeInstanceName(cleanInst)
            ?: cleanInst.take(24).ifEmpty { return }
        if (quickShareServer?.endpointId?.equals(endpointId, ignoreCase = true) == true) return
        val remoteIp = selectValidLanAddress(service.addresses) ?: return
        if (isSelfLocalIpv4(remoteIp)) return
        val qsPort = QuickShareMdns.parsePort(service)
        if (qsPort !in 1..65535) return
        val peerId = "quickshare-$endpointId"
        if (discoveredPeers.size >= MAX_DISCOVERED_PEERS && !discoveredPeers.containsKey(peerId)) return
        val displayName = GlideDropProtocolCore.sanitizeUiText(
            endpointInfo.deviceName,
            64,
            "Quick Share Device"
        )
        val nowMs = System.currentTimeMillis()
        quickSharePeersById[peerId] = QuickShareRouteInfo(
            peerId = peerId,
            endpointId = endpointId,
            deviceName = displayName,
            host = remoteIp,
            port = qsPort,
            lastSeenMs = nowMs,
            deviceType = endpointInfo.deviceType
        )
        val isNew = !discoveredPeers.containsKey(peerId)
        discoveredPeers[peerId] = GlideDropPeer(
            id = peerId,
            name = displayName,
            host = remoteIp,
            port = qsPort,
            rssi = -45,
            transport = "Quick Share • LAN",
            lastSeenMs = nowMs,
            protocolFamily = PeerProtocolFamily.QUICK_SHARE,
            badgeLabel = "Quick Share"
        )
        syncPeersFlow()
        if (isNew) {
            log("Discovered Quick Share peer: $displayName at $remoteIp:$qsPort")
        }
    }

    private fun handleQuickShareMdnsServiceLost(instanceName: String, service: MdnsServiceInfo?) {
        val rawName = stripBonjourSuffix(service?.instanceName ?: instanceName)
        val endpointId = QuickShareMdns.decodeInstanceName(rawName) ?: rawName.take(24)
        val peerId = "quickshare-$endpointId"
        if (quickSharePeersById.remove(peerId) != null) {
            discoveredPeers.remove(peerId)
            syncPeersFlow()
        }
    }

    private fun promptIncomingAskBlocking(
        senderName: String,
        summary: String,
        fileNames: List<String>,
        totalBytes: Long,
        verificationCode: String? = null,
        detailHint: String? = null,
        isQuickShare: Boolean = false
    ): Boolean? {
        if (!askPromptMutex.tryLock()) return null
        return try {
            val latch = CountDownLatch(1)
            val decision = AtomicBoolean(false)
            val prompt = SharedIncomingAsk(
                senderName = senderName,
                summary = summary,
                fileNames = fileNames,
                totalBytes = totalBytes,
                verificationCode = verificationCode,
                canRememberPeer = false,
                detailHint = detailHint,
                isQuickShare = isQuickShare,
                onRespond = { ok, _ ->
                    decision.set(ok)
                    latch.countDown()
                }
            )
            _incomingAsk.value = prompt
            try {
                val responded = latch.await(60_000L, TimeUnit.MILLISECONDS)
                responded && decision.get()
            } finally {
                if (_incomingAsk.value === prompt) {
                    _incomingAsk.value = null
                }
            }
        } finally {
            askPromptMutex.unlock()
        }
    }

    private fun handleLocalSendIncomingRequest(request: LocalSendIncomingRequest): LocalSendIncomingDecision {
        val senderLabel = GlideDropProtocolCore.sanitizeUiText(request.sender.alias, 64, "LocalSend Peer")
        localSendIncomingSenderNames[request.sessionId] = senderLabel
        val displayNames = request.files.map { GlideDropProtocolCore.sanitizeUiText(it.fileName, 120, "File") }.take(6)
        val summary = when {
            request.isTextOnly -> request.files.firstOrNull()?.preview?.let {
                GlideDropProtocolCore.sanitizeUiText(it, 120, "Shared text")
            } ?: displayNames.joinToString(", ").ifEmpty { "Shared text" }
            displayNames.isNotEmpty() -> displayNames.joinToString(", ")
            else -> "LocalSend transfer"
        }
        if (autoAccept) {
            return LocalSendIncomingDecision.Accept()
        }
        val decision = promptIncomingAskBlocking(
            senderName = "$senderLabel (LocalSend)",
            summary = summary,
            fileNames = displayNames,
            totalBytes = request.totalBytes,
            verificationCode = null
        )
        return when (decision) {
            null -> {
                localSendIncomingSenderNames.remove(request.sessionId)
                LocalSendIncomingDecision.Busy
            }
            true -> LocalSendIncomingDecision.Accept()
            false -> {
                localSendIncomingSenderNames.remove(request.sessionId)
                LocalSendIncomingDecision.Decline
            }
        }
    }

    private fun handleLocalSendIncomingProgress(progress: LocalSendProgress) {
        val sender = localSendIncomingSenderNames[progress.sessionId] ?: "LocalSend Peer"
        val total = progress.sessionTotalBytes.coerceAtLeast(progress.fileSize).coerceAtLeast(1L)
        val done = progress.sessionBytesTransferred.coerceIn(0L, total)
        val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
        _transferProgress.value = TransferProgress(
            label = progress.fileName,
            percent = pct,
            doneBytes = done,
            totalBytes = total,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            fileCount = progress.totalFiles.coerceAtLeast(1),
            isSending = false,
            isConnecting = false,
            phase = "Receiving via LocalSend",
            peerName = sender
        )
    }

    private fun saveIncomingTextFile(titleHint: String, text: String): File {
        downloadsDir.mkdirs()
        val safeStem = QuickShareEngine.sanitizeFilename(titleHint).take(64).ifEmpty { "shared_text" }
        val fileName = if (safeStem.endsWith(".txt", ignoreCase = true)) safeStem else "$safeStem.txt"
        val dest = TransferResumeBitmap.resolveUniqueDownloadFile(downloadsDir, fileName)
        dest.writeText(text, StandardCharsets.UTF_8)
        return dest
    }

    private fun handleLocalSendTextReceived(
        sessionId: String,
        sender: LocalSendDeviceInfo,
        text: String,
        savedFile: File?
    ) {
        if (savedFile != null) return
        val senderName = GlideDropProtocolCore.sanitizeUiText(sender.alias, 64, "LocalSend Peer")
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (GlideDropProtocolCore.isSafeWebUrl(trimmed)) {
            recordHistoryItem(
                ReceivedItem(
                    title = "Shared Link from $senderName",
                    pathOrUrl = trimmed,
                    isUrl = true,
                    sizeBytes = trimmed.toByteArray(StandardCharsets.UTF_8).size.toLong(),
                    isOutgoing = false,
                    peerName = senderName,
                    timestampMs = System.currentTimeMillis(),
                    textContent = trimmed
                )
            )
        } else {
            val saved = saveIncomingTextFile("localsend-message", trimmed)
            val items = buildDesktopReceivedHistoryItems(listOf(saved), downloadsDir, senderName)
                .map { it.copy(textContent = trimmed) }
            recordHistoryItems(items)
            refreshStorage()
        }
    }

    private fun handleLocalSendSessionCompleted(sessionId: String, files: List<LocalSendReceivedFile>) {
        val senderName = localSendIncomingSenderNames.remove(sessionId) ?: "LocalSend Peer"
        _transferProgress.value = null
        if (files.isEmpty()) return
        val savedList = ArrayList<File>()
        val urlItems = ArrayList<ReceivedItem>()
        val textByPath = HashMap<String, String>()
        val now = System.currentTimeMillis()
        for (rf in files) {
            val txt = rf.textContent?.trim()?.takeIf { it.isNotEmpty() }
            if (txt != null && GlideDropProtocolCore.isSafeWebUrl(txt)) {
                urlItems.add(
                    ReceivedItem(
                        title = "Shared Link from $senderName",
                        pathOrUrl = txt,
                        isUrl = true,
                        sizeBytes = txt.toByteArray(StandardCharsets.UTF_8).size.toLong(),
                        isOutgoing = false,
                        peerName = senderName,
                        timestampMs = now,
                        textContent = txt
                    )
                )
            } else if (txt != null) {
                textByPath[rf.savedFile.canonicalPath] = txt
            }
            savedList.add(rf.savedFile)
        }
        val fileHistory = if (savedList.isNotEmpty()) {
            buildDesktopReceivedHistoryItems(savedList, downloadsDir, senderName).map { item ->
                val textBody = textByPath[item.pathOrUrl]
                if (textBody != null) item.copy(textContent = textBody) else item
            }
        } else {
            emptyList()
        }
        recordHistoryItems(urlItems + fileHistory)
        log("Received ${files.size} LocalSend item(s) from $senderName")
        refreshStorage()
        maybeAutoRelayIncomingFiles(savedList, "LocalSend")
    }

    private fun handleQuickShareIncomingOffer(offer: QuickShareEngine.IncomingTransferOffer): Boolean {
        val senderLabel = GlideDropProtocolCore.sanitizeUiText(offer.peerName, 64, "Quick Share Peer")
        quickShareIncomingSenderNames[offer.sessionId] = senderLabel
        if (autoAccept) return true
        val displayNames = (offer.files.map { it.sanitizedFileName } + offer.texts.map { it.title }).take(6)
        val summary = displayNames.joinToString(", ").ifEmpty { "Quick Share transfer" }
        val itemTotalCount = offer.files.size + offer.texts.size
        val detailHint = if (itemTotalCount > 0) {
            "Quick Share LAN · $itemTotalCount item${if (itemTotalCount == 1) "" else "s"}"
        } else {
            "Quick Share LAN transfer"
        }
        val accepted = promptIncomingAskBlocking(
            senderName = senderLabel,
            summary = summary,
            fileNames = displayNames,
            totalBytes = offer.totalBytes,
            verificationCode = offer.pinCode.takeIf { it.isNotBlank() },
            detailHint = detailHint,
            isQuickShare = true
        ) ?: false
        if (!accepted) {
            quickShareIncomingSenderNames.remove(offer.sessionId)
        }
        return accepted
    }

    private fun handleQuickShareIncomingProgress(sessionId: String, progress: QuickShareEngine.TransferProgress) {
        val sender = quickShareIncomingSenderNames[sessionId] ?: "Quick Share Peer"
        val total = progress.totalBytes.coerceAtLeast(1L)
        val done = progress.bytesTransferred.coerceIn(0L, total)
        val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
        _transferProgress.value = TransferProgress(
            label = progress.currentItemName.ifBlank { "Quick Share" },
            percent = pct,
            doneBytes = done,
            totalBytes = total,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            fileCount = 1,
            isSending = false,
            isConnecting = false,
            phase = "Receiving via Quick Share",
            peerName = sender
        )
    }

    private fun handleQuickShareSessionCompleted(result: QuickShareEngine.ServerSessionResult) {
        quickShareIncomingSenderNames.remove(result.sessionId)
        _transferProgress.value = null
        if (result.status != QuickShareEngine.TransferStatus.COMPLETED) return
        val senderName = GlideDropProtocolCore.sanitizeUiText(result.peerName, 64, "Quick Share Peer")
        val now = System.currentTimeMillis()
        val savedFiles = result.receivedFiles.map { it.savedFile }.toMutableList()
        val urlItems = ArrayList<ReceivedItem>()
        val textByPath = HashMap<String, String>()
        for (rt in result.receivedTexts) {
            val trimmed = rt.text.trim()
            if (trimmed.isEmpty()) continue
            if (GlideDropProtocolCore.isSafeWebUrl(trimmed)) {
                urlItems.add(
                    ReceivedItem(
                        title = "Shared Link from $senderName",
                        pathOrUrl = trimmed,
                        isUrl = true,
                        sizeBytes = trimmed.toByteArray(StandardCharsets.UTF_8).size.toLong(),
                        isOutgoing = false,
                        peerName = senderName,
                        timestampMs = now,
                        textContent = trimmed
                    )
                )
            } else {
                val saved = saveIncomingTextFile(rt.title, trimmed)
                textByPath[saved.canonicalPath] = trimmed
                savedFiles.add(saved)
            }
        }
        val fileHistory = if (savedFiles.isNotEmpty()) {
            buildDesktopReceivedHistoryItems(savedFiles, downloadsDir, senderName).map { item ->
                val textBody = textByPath[item.pathOrUrl]
                if (textBody != null) item.copy(textContent = textBody) else item
            }
        } else {
            emptyList()
        }
        recordHistoryItems(urlItems + fileHistory)
        log("Received Quick Share transfer (${result.receivedFiles.size} file(s), ${result.receivedTexts.size} text(s)) from $senderName")
        refreshStorage()
        maybeAutoRelayIncomingFiles(savedFiles, "Quick Share")
    }

    private fun maybeAutoRelayIncomingFiles(files: List<File>, sourceLabel: String) {
        if (!autoRelayToPinnedEnabled || !_running.value) return
        val pinId = pinnedPeerId ?: return
        val targetPeer = _peers.value.firstOrNull { it.id == pinId } ?: return
        if (targetPeer.protocolFamily != PeerProtocolFamily.GLIDEDROP) return
        if (System.currentTimeMillis() - targetPeer.lastSeenMs > PEER_TTL_MS) return

        val relayItems = files.filter { !Files.isSymbolicLink(it.toPath()) && it.isFile && it.canRead() }
            .map { file ->
                val path = file.canonicalPath
                SharedStagedItem(
                    id = "relay:$path",
                    localPathOrUri = path,
                    name = file.name,
                    sizeBytes = file.length().coerceAtLeast(0L),
                    category = classifyFileCategoryShared(file.name)
                )
            }
        if (relayItems.isEmpty()) return

        log("Auto-relaying ${relayItems.size} $sourceLabel file(s) to pinned peer ${targetPeer.name}")
        scope.launch(Dispatchers.IO) {
            var waited = 0
            while (transferInFlight.get() && waited < 100 && _running.value && !closed.get()) {
                delay(100L)
                waited++
            }
            if (!_running.value || closed.get()) return@launch
            val currentTarget = _peers.value.firstOrNull { it.id == pinId && it.protocolFamily == PeerProtocolFamily.GLIDEDROP }
                ?: return@launch
            sendToPeerAsync(currentTarget, relayItems) { ok, msg ->
                if (ok) {
                    log("Auto-relayed ${relayItems.size} $sourceLabel file(s) to ${currentTarget.name}")
                } else {
                    log("Auto-relay to ${currentTarget.name} did not complete: $msg")
                }
            }
        }
    }

    internal fun registerDirectLocalSendPeer(lsPeer: LocalSendPeer): GlideDropPeer {
        val peerId = localSendPeerId(lsPeer)
        if (lsPeer.host.trim() in setOf("127.0.0.1", "::1")) {
            directLoopbackPeerIds.add(peerId)
        }
        upsertLocalSendPeer(lsPeer, sourceTag = "Direct")
        return _peers.value.firstOrNull { it.id == peerId } ?: discoveredPeers[peerId]!!
    }

    internal fun registerDirectQuickSharePeer(
        id: String,
        name: String,
        host: String,
        port: Int
    ): GlideDropPeer {
        val peerId = if (id.startsWith("quickshare-")) id else "quickshare-$id"
        if (host.trim() in setOf("127.0.0.1", "::1")) {
            directLoopbackPeerIds.add(peerId)
        }
        val cleanName = GlideDropProtocolCore.sanitizeUiText(name, 64, "Quick Share Device")
        val nowMs = System.currentTimeMillis()
        quickSharePeersById[peerId] = QuickShareRouteInfo(
            peerId = peerId,
            endpointId = id,
            deviceName = cleanName,
            host = host,
            port = port,
            lastSeenMs = nowMs
        )
        val peer = GlideDropPeer(
            id = peerId,
            name = cleanName,
            host = host,
            port = port,
            rssi = -45,
            transport = "Quick Share • LAN",
            lastSeenMs = nowMs,
            protocolFamily = PeerProtocolFamily.QUICK_SHARE,
            badgeLabel = "Quick Share"
        )
        discoveredPeers[peerId] = peer
        syncPeersFlow()
        return _peers.value.firstOrNull { it.id == peerId } ?: peer
    }

    internal fun handleMdnsServiceUp(service: MdnsServiceInfo) {
        val remoteServiceId = service.id.trim().ifEmpty { service.instanceName.trim() }
        if (remoteServiceId.isEmpty() || remoteServiceId == serviceId) return
        val rawFp = service.fp.trim()
        if (!GlideDropProtocolCore.isValidSha256Fingerprint(rawFp)) return
        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(rawFp)

        val remotePort = service.port.takeIf { it in 1..65535 }
            ?: service.txtPort?.takeIf { it in 1..65535 }
            ?: return

        val usableAddrs = service.addresses.filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isAnyLocalAddress && !it.isMulticastAddress }
        val localIps = localIpv4Addresses()
        val chosenAddr = usableAddrs.firstOrNull { addr ->
            val ip = addr.hostAddress?.substringBefore('%') ?: return@firstOrNull false
            if (ip in localIps) return@firstOrNull false
            isUsbNcmPeerIp(ip) || (isValidLanTransferIp(ip) && isSameLocalSubnet(addr))
        }
        if (chosenAddr == null) {
            val candidateAddrs = service.addresses.mapNotNull { it.hostAddress?.substringBefore('%') }.joinToString(",")
            if (candidateAddrs.isNotEmpty()) {
                log("mDNS: skipped off-subnet or invalid peer announcement for $remoteServiceId ($candidateAddrs)")
            }
            return
        }
        val remoteIp = chosenAddr.hostAddress?.substringBefore('%') ?: return

        val existingPinnedFp = pinnedServiceFp[remoteServiceId]
        if (existingPinnedFp != null && existingPinnedFp != normFp) {
            log("Security: ignored conflicting mDNS TLS fingerprint for $remoteServiceId from $remoteIp")
            return
        }
        if (existingPinnedFp == null) {
            if (pinnedServiceFp.size >= MAX_PINNED_SERVICES) return
            val prev = pinnedServiceFp.putIfAbsent(remoteServiceId, normFp)
            if (prev == null) persistPinnedServiceFps()
        }

        val rawName = GlideDropProtocolCore.sanitizeUiText(
            service.name.ifBlank { service.instanceName },
            64,
            "Nearby Peer"
        )
        val remotePlatform = GlideDropProtocolCore.sanitizeUiText(service.platform, 24, "")
        val remoteName = if (remotePlatform.isNotEmpty() && !rawName.contains(remotePlatform, ignoreCase = true)) {
            "$rawName ($remotePlatform)"
        } else {
            rawName
        }

        val peerId = "desktop-$remoteServiceId"
        if (discoveredPeers.size >= MAX_DISCOVERED_PEERS && !discoveredPeers.containsKey(peerId)) {
            return
        }
        serviceIdToPeerId[remoteServiceId] = peerId
        peerTlsFingerprints[peerId] = normFp
        peerTlsFingerprints[remoteIp] = normFp
        val nowMs = System.currentTimeMillis()
        recentKnownPeerIps[remoteIp] = nowMs
        recordLanRoute(
            peerId = peerId,
            name = remoteName,
            platform = remotePlatform.ifEmpty { "Desktop" },
            fp = normFp,
            host = remoteIp,
            port = remotePort,
            sourceTag = "mDNS"
        )
        usbSerialByFp[normFp]?.let { serial ->
            discoveredPeers.remove("usb-$serial")
        }
        val isNewPeer = !discoveredPeers.containsKey(peerId)
        discoveredPeers[peerId] = GlideDropPeer(
            id = peerId,
            name = remoteName,
            host = remoteIp,
            port = remotePort,
            rssi = -44,
            transport = "Same Wi-Fi • mDNS",
            lastSeenMs = nowMs
        )
        syncPeersFlow()
        if (isNewPeer) {
            log("mDNS discovered peer: $remoteName at $remoteIp:$remotePort")
        }
    }

    private fun handleMdnsServiceLost(instanceName: String, service: MdnsServiceInfo?) {
        val sid = service?.id?.trim()?.takeIf { it.isNotEmpty() } ?: instanceName
        val peerId = "desktop-$sid"
        val existingRoute = lanRoutesByPeerId[peerId]
        if (existingRoute != null && existingRoute.discoveredVia == "mDNS") {
            lanRoutesByPeerId.remove(peerId)
            lanRoutesByFp.remove(existingRoute.fp)
        }
        syncPeersFlow()
    }

    private fun startUsbScanLoop() {
        usbScanJob?.cancel()
        usbScanJob = scope.launch {
            while (isActive && _running.value) {
                runCatching { scanUsbDevicesOnce(forceProbeNew = false) }
                delay(2_500L)
            }
        }
    }

    private fun buildUsbLoopbackTofuSslContext(
        serial: String,
        capturedFpRef: AtomicReference<String?>
    ): SSLContext {
        val ks = ensureIdentityKeyStore()
        val kms = withKeystorePassword { pass ->
            GlideDropProtocolCore.buildSingleAliasIdentityKeyManagers(ks, "glidedrop", pass)
        }
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client auth not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("Missing USB peer certificate")
                leaf.checkValidity()
                val fp = GlideDropProtocolCore.normalizeTlsFingerprint(GlideDropProtocolCore.sha256FingerprintHex(leaf))
                val existingFp = usbIdentitiesBySerial[serial]?.fp
                if (existingFp != null && !existingFp.equals(fp, ignoreCase = true)) {
                    throw CertificateException("USB peer certificate mismatch for $serial")
                }
                capturedFpRef.set(fp)
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply {
            init(kms, arrayOf<TrustManager>(tm), random)
        }
    }

    private fun probeUsbAdbIdentity(device: UsbTransportBridge.AdbUsbDevice): UsbAdbIdentity? {
        val serial = device.serial
        val modelLabel = device.model?.replace('_', ' ')?.trim()?.takeIf { it.isNotEmpty() } ?: "Android Device"
        return runCatching {
            UsbTransportBridge.setupAdbForward(
                serial = serial,
                remotePort = UsbTransportBridge.USB_LOOPBACK_MTLS_PORT,
                localPort = 0
            ).use { guard ->
                val capturedFp = AtomicReference<String?>(null)
                val sslCtx = buildUsbLoopbackTofuSslContext(serial, capturedFp)
                val rawSock = Socket()
                try {
                    rawSock.tcpNoDelay = true
                    rawSock.soTimeout = 1_500
                    rawSock.connect(InetSocketAddress("127.0.0.1", guard.localPort), 400)
                    val tls = sslCtx.socketFactory.createSocket(rawSock, "127.0.0.1", guard.localPort, true) as SSLSocket
                    tls.use { sock ->
                        GlideDropProtocolCore.configureHighThroughputTls(sock)
                        sock.startHandshake()
                        val fp = capturedFp.get()?.takeIf { GlideDropProtocolCore.isValidSha256Fingerprint(it) }
                        val out = BufferedOutputStream(sock.outputStream, 4096)
                        val inp = BufferedInputStream(sock.inputStream, 8192)
                        val discBody = GlideDropCodec.encodeBplist(mapOf("SenderComputerName" to deviceName))
                        writeHttpRequest(out, "POST", "/Discover", "127.0.0.1:${guard.localPort}", discBody)
                        val (code, respBytes) = readHttpResponseWithBody(inp)
                        val remoteName = if (code == 200) {
                            val dict = runCatching { GlideDropCodec.decodeBplistDict(respBytes) }.getOrDefault(emptyMap())
                            GlideDropProtocolCore.sanitizeUiText(
                                dict["ReceiverComputerName"] as? String,
                                64,
                                modelLabel
                            )
                        } else {
                            modelLabel
                        }
                        UsbAdbIdentity(
                            serial = serial,
                            name = remoteName,
                            fp = fp,
                            model = modelLabel,
                            lastCheckedMs = System.currentTimeMillis()
                        )
                    }
                } finally {
                    runCatching { rawSock.close() }
                }
            }
        }.getOrNull()
    }

    private fun scanUsbDevicesOnce(forceProbeNew: Boolean = false) {
        val report = UsbTransportBridge.listAdbDevices()
        val hint = report.statusHint
        if (hint != null && hint != lastUsbBlockedHint) {
            lastUsbBlockedHint = hint
            log("USB: $hint")
        } else if (hint == null) {
            lastUsbBlockedHint = null
        }

        val readySerials = report.readyDevices.mapTo(HashSet()) { it.serial }
        val staleGuardKeys = activeAdbReverseGuards.keys.filterNot { it in readySerials }
        for (staleSerial in staleGuardKeys) {
            activeAdbReverseGuards.remove(staleSerial)?.let { guard ->
                runCatching { guard.close() }
            }
        }
        val staleUsbPeerKeys = discoveredPeers.keys.filter { it.startsWith("usb-") && it.removePrefix("usb-") !in readySerials }
        for (k in staleUsbPeerKeys) {
            discoveredPeers.remove(k)
        }
        val staleIdentities = usbIdentitiesBySerial.keys.filterNot { it in readySerials }
        for (s in staleIdentities) {
            usbIdentitiesBySerial.remove(s)?.fp?.let { fp -> usbSerialByFp.remove(fp, s) }
        }

        for (dev in report.readyDevices) {
            val serial = dev.serial
            if (httpsPort in 1..65535 && !activeAdbReverseGuards.containsKey(serial)) {
                runCatching {
                    UsbTransportBridge.setupAdbReverse(
                        serial = serial,
                        localHttpsPort = httpsPort,
                        remotePort = UsbTransportBridge.USB_REVERSE_MTLS_PORT
                    )
                }.getOrNull()?.let { guard ->
                    activeAdbReverseGuards[serial] = guard
                }
            }

            val existingIdentity = usbIdentitiesBySerial[serial]
            val shouldProbe = existingIdentity == null || (forceProbeNew && existingIdentity.fp == null)
            val identity = if (shouldProbe) {
                probeUsbAdbIdentity(dev)?.also { probed ->
                    usbIdentitiesBySerial[serial] = probed
                    probed.fp?.let { fp ->
                        usbSerialByFp[fp] = serial
                        peerTlsFingerprints["usb-$serial"] = fp
                    }
                } ?: UsbAdbIdentity(
                    serial = serial,
                    name = dev.model?.replace('_', ' ')?.trim()?.takeIf { it.isNotEmpty() } ?: "Android Device",
                    fp = existingIdentity?.fp,
                    model = dev.model,
                    lastCheckedMs = System.currentTimeMillis()
                ).also { usbIdentitiesBySerial.putIfAbsent(serial, it) }
            } else {
                existingIdentity
            }

            val fp = identity.fp
            val matchedLanPeer = if (fp != null) {
                discoveredPeers.values.firstOrNull { p ->
                    !p.id.startsWith("usb-") &&
                        (peerTlsFingerprints[p.id]?.equals(fp, ignoreCase = true) == true ||
                            peerTlsFingerprints[p.host]?.equals(fp, ignoreCase = true) == true)
                }
            } else {
                null
            }

            val usbPeerId = "usb-$serial"
            if (matchedLanPeer != null) {
                discoveredPeers.remove(usbPeerId)
            } else {
                val baseName = identity.name
                val displayName = if (baseName.contains("(USB)", ignoreCase = true)) baseName else "$baseName (USB)"
                if (fp != null) {
                    peerTlsFingerprints[usbPeerId] = fp
                }
                discoveredPeers[usbPeerId] = GlideDropPeer(
                    id = usbPeerId,
                    name = displayName,
                    host = "127.0.0.1",
                    port = UsbTransportBridge.USB_LOOPBACK_MTLS_PORT,
                    rssi = -30,
                    transport = "USB Cable • ADB mTLS",
                    lastSeenMs = System.currentTimeMillis()
                )
            }
        }
        syncPeersFlow()
    }

    private fun buildRouteSnapshotForPeer(
        peer: GlideDropPeer,
        payloadBytes: Long,
        usbHostOverride: String? = null,
        usbPortOverride: Int = 0,
        usbInterfaceOverride: String? = null,
        usbSerialOverride: String? = null
    ): PeerRouteSnapshot {
        refreshLocalNetworkCacheIfNeeded()
        val localWifiConnected = cachedLocalInterfaceSubnets.any { (addr, _, _) ->
            !addr.isLoopbackAddress && !addr.isLinkLocalAddress
        }
        val stagedSnapshot = _stagedItems.value
        val hasFolderItem = stagedSnapshot.any { it.isFolder }
        val isTextOnlyPayload = stagedSnapshot.isNotEmpty() &&
            stagedSnapshot.all { it.localPathOrUri == null && !it.textOrUrl.isNullOrBlank() }

        if (peer.protocolFamily == PeerProtocolFamily.LOCALSEND_V2) {
            val lsRoute = localSendPeersById[peer.id]
            val lsPeer = lsRoute?.lsPeer
            val lanHost = lsPeer?.host ?: peer.host
            val lsPort = lsPeer?.port ?: peer.routes?.localSendPort?.takeIf { it in 1..65535 } ?: peer.port
            val lsHttps = lsPeer?.protocol?.let { it == LocalSendProtocol.HTTPS } ?: peer.routes?.localSendHttps ?: true
            val lsFp = lsPeer?.fingerprint ?: peer.routes?.localSendFingerprint
            val via = lsRoute?.discoveredVia ?: peer.routes?.lanDiscoveredVia ?: "Multicast"
            val onSameLan = directLoopbackPeerIds.contains(peer.id) ||
                (localWifiConnected && lanHost.isNotBlank() &&
                    runCatching { isSameLocalSubnet(InetAddress.getByName(lanHost)) }.getOrDefault(false))
            return PeerRouteSnapshot(
                peerId = peer.id,
                peerName = peer.name.substringBefore(" (PSM"),
                lanHost = lanHost,
                lanPort = lsPort,
                lanDiscoveredVia = via,
                onSameLanSubnet = onSameLan,
                localWifiConnected = localWifiConnected,
                payloadBytes = payloadBytes,
                localSendPort = lsPort,
                localSendHttps = lsHttps,
                localSendFingerprint = lsFp,
                protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
                hasFolderItem = hasFolderItem,
                isTextOnlyPayload = isTextOnlyPayload
            )
        }

        if (peer.protocolFamily == PeerProtocolFamily.QUICK_SHARE) {
            val qsRoute = quickSharePeersById[peer.id]
            val lanHost = qsRoute?.host ?: peer.host
            val qsPort = qsRoute?.port ?: peer.routes?.quickSharePort?.takeIf { it in 1..65535 } ?: peer.port
            val onSameLan = directLoopbackPeerIds.contains(peer.id) ||
                (localWifiConnected && lanHost.isNotBlank() &&
                    runCatching { isSameLocalSubnet(InetAddress.getByName(lanHost)) }.getOrDefault(false))
            return PeerRouteSnapshot(
                peerId = peer.id,
                peerName = peer.name.substringBefore(" (PSM"),
                lanHost = lanHost,
                lanPort = qsPort,
                lanDiscoveredVia = "mDNS",
                onSameLanSubnet = onSameLan,
                localWifiConnected = localWifiConnected,
                payloadBytes = payloadBytes,
                quickSharePort = qsPort,
                protocolFamily = PeerProtocolFamily.QUICK_SHARE,
                hasFolderItem = hasFolderItem,
                isTextOnlyPayload = isTextOnlyPayload
            )
        }

        val lanRoute = lanRoutesByPeerId[peer.id]
        val isStandaloneUsb = peer.id.startsWith("usb-")
        val lanHost = lanRoute?.host ?: peer.host.takeIf {
            !isStandaloneUsb && it.contains('.') && it != "127.0.0.1" && !it.startsWith("ble-") && !it.startsWith("desktop-")
        }
        val lanPort = lanRoute?.port ?: if (lanHost != null) peer.port else 0
        val lanDiscoveredVia = lanRoute?.discoveredVia ?: if (lanHost != null) "UDP" else ""
        val fp = lanRoute?.fp
            ?: peerTlsFingerprints[peer.id]
            ?: lanHost?.let { peerTlsFingerprints[it] }

        val onSameLan = localWifiConnected &&
            !lanHost.isNullOrBlank() &&
            runCatching { isSameLocalSubnet(InetAddress.getByName(lanHost)) }.getOrDefault(false)

        val usbSerial = usbSerialOverride ?: when {
            isStandaloneUsb -> peer.id.removePrefix("usb-")
            fp != null -> usbSerialByFp[fp]
            else -> null
        }

        var usbHost = usbHostOverride
        var usbPort = usbPortOverride
        var usbInterface = usbInterfaceOverride

        if (usbHost == null) {
            val usbIfaces = UsbTransportBridge.detectUsbNetworkInterfaces()
            if (usbIfaces.isNotEmpty() && !lanHost.isNullOrBlank() && lanPort in 1..65535) {
                val lanPrefix24 = lanHost.substringBeforeLast('.', "")
                val matchedIface = usbIfaces.firstOrNull { iface ->
                    iface.addresses.any { addr ->
                        addr == lanHost || (lanPrefix24.isNotEmpty() && addr.startsWith("$lanPrefix24."))
                    }
                }
                if (matchedIface != null) {
                    usbHost = lanHost
                    usbPort = lanPort
                    usbInterface = matchedIface.name
                }
            }
        }

        val isBlePeer = peer.id.startsWith("ble-")
        val blePsm = if (isBlePeer) peer.port else 0
        val p2pCapable = isBlePeer || (WindowsWifiDirectManager.shouldOfferWifiDirectUpgrade() && onSameLan)
        val bleRssi = when {
            isBlePeer -> peer.rssi
            p2pCapable -> peer.rssi
            else -> -127
        }
        val matchedInterop = matchedInteropByNativeId[peer.id]

        return PeerRouteSnapshot(
            peerId = peer.id,
            peerName = peer.name.substringBefore(" (PSM"),
            usbHost = usbHost,
            usbPort = usbPort,
            usbSerial = usbSerial,
            usbInterface = usbInterface,
            lanHost = lanHost,
            lanPort = lanPort,
            lanDiscoveredVia = lanDiscoveredVia,
            tlsFingerprint = fp,
            p2pCapable = p2pCapable,
            blePsm = blePsm,
            bleRssi = bleRssi,
            onSameLanSubnet = onSameLan,
            localWifiConnected = localWifiConnected,
            payloadBytes = payloadBytes,
            localSendPort = matchedInterop?.localSendPort ?: 0,
            localSendHttps = matchedInterop?.localSendHttps ?: false,
            localSendFingerprint = matchedInterop?.localSendFingerprint,
            quickSharePort = matchedInterop?.quickSharePort ?: 0,
            hasFolderItem = hasFolderItem,
            isTextOnlyPayload = isTextOnlyPayload
        )
    }

    suspend fun probeProtocols(
        peerId: String,
        payloadBytes: Long,
        forceRefresh: Boolean = false
    ): List<ProtocolAvailability> = withContext(Dispatchers.IO) {
        val peer = discoveredPeers[peerId]
            ?: _peers.value.firstOrNull { it.id == peerId }
            ?: return@withContext emptyList()

        val initialSnapshot = buildRouteSnapshotForPeer(peer, payloadBytes)
        val serial = initialSnapshot.usbSerial
        var forwardGuard: UsbTransportBridge.AdbForwardGuard? = null
        try {
            val snapshot = if (initialSnapshot.usbHost.isNullOrBlank() && !serial.isNullOrBlank()) {
                forwardGuard = runCatching {
                    UsbTransportBridge.setupAdbForward(
                        serial = serial,
                        remotePort = UsbTransportBridge.USB_LOOPBACK_MTLS_PORT,
                        localPort = 0
                    )
                }.getOrNull()
                val guard = forwardGuard
                if (guard != null) {
                    initialSnapshot.copy(
                        usbHost = "127.0.0.1",
                        usbPort = guard.localPort
                    )
                } else {
                    initialSnapshot
                }
            } else {
                initialSnapshot
            }
            protocolAvailabilityResolver.resolve(snapshot, forceRefresh = forceRefresh)
        } finally {
            runCatching { forwardGuard?.close() }
        }
    }

    private fun extractNonLoopbackLanIpv4(rawHost: String?): String? {
        val clean = rawHost?.trim()?.substringBefore('%').orEmpty()
        if (clean.isEmpty()) return null
        if (clean.startsWith("ble-", ignoreCase = true) || clean.startsWith("desktop-", ignoreCase = true)) return null
        val bytes = parseStrictIpv4Bytes(clean) ?: return null
        val b0 = bytes[0].toInt() and 0xFF
        if (b0 == 0 || b0 == 127 || b0 >= 224) return null
        return clean
    }

    private fun normalizePeerNameForDedup(rawName: String): String {
        var s = rawName.trim()
        if (s.isEmpty()) return ""
        s = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
            .replace(Regex("[\\u2018\\u2019\\u201B\\u02BC\\u0060]"), "'")
        val tagRegex = Regex("\\s*\\((?:Android|macOS|Windows|Linux|Desktop|USB|PSM\\s+[^)]+)\\)\\s*$", RegexOption.IGNORE_CASE)
        while (true) {
            val next = s.replace(tagRegex, "").trim()
            if (next == s) break
            s = next
        }
        return s.replace(Regex("\\s+"), " ").trim().lowercase(Locale.US)
    }

    private fun isGenericPeerNameForDedup(normName: String): Boolean {
        if (normName.isEmpty()) return true
        return normName in setOf(
            "android peer",
            "nearby peer",
            "desktop peer",
            "localsend device",
            "quick share device",
            "android usb device",
            "localsend peer",
            "quick share peer",
            "android device"
        )
    }

    private enum class DedupPlatformFamily {
        ANDROID,
        IOS,
        MACOS,
        WINDOWS,
        LINUX,
        DESKTOP_GENERIC
    }

    private fun parsePlatformToken(raw: String?): DedupPlatformFamily? {
        val low = raw?.trim()?.lowercase(Locale.US).orEmpty()
        if (low.isEmpty()) return null
        return when {
            "android" in low -> DedupPlatformFamily.ANDROID
            "iphone" in low || "ipad" in low || "ios" in low -> DedupPlatformFamily.IOS
            "macos" in low || "darwin" in low || "mac" in low -> DedupPlatformFamily.MACOS
            "windows" in low || "win32" in low -> DedupPlatformFamily.WINDOWS
            "linux" in low -> DedupPlatformFamily.LINUX
            "desktop" in low || "laptop" in low -> DedupPlatformFamily.DESKTOP_GENERIC
            else -> null
        }
    }

    private fun inferNativePlatform(peer: GlideDropPeer, route: LanMdnsRoute?): DedupPlatformFamily? {
        parsePlatformToken(route?.platform)?.let { return it }
        if (peer.id.startsWith("usb-")) return DedupPlatformFamily.ANDROID
        val name = peer.name
        return when {
            name.contains("(Android)", ignoreCase = true) -> DedupPlatformFamily.ANDROID
            name.contains("(macOS)", ignoreCase = true) -> DedupPlatformFamily.MACOS
            name.contains("(Windows)", ignoreCase = true) -> DedupPlatformFamily.WINDOWS
            name.contains("(Linux)", ignoreCase = true) -> DedupPlatformFamily.LINUX
            name.contains("(Desktop)", ignoreCase = true) -> DedupPlatformFamily.DESKTOP_GENERIC
            else -> null
        }
    }

    private fun inferInteropPlatform(peer: GlideDropPeer): DedupPlatformFamily? {
        if (peer.protocolFamily == PeerProtocolFamily.LOCALSEND_V2) {
            val ls = localSendPeersById[peer.id]?.lsPeer
            if (ls != null) {
                parsePlatformToken(ls.deviceModel)?.let { return it }
                return when (ls.deviceType) {
                    LocalSendDeviceType.MOBILE -> DedupPlatformFamily.ANDROID
                    LocalSendDeviceType.DESKTOP -> DedupPlatformFamily.DESKTOP_GENERIC
                    else -> null
                }
            }
        } else if (peer.protocolFamily == PeerProtocolFamily.QUICK_SHARE) {
            val qs = quickSharePeersById[peer.id]
            if (qs != null) {
                return when (qs.deviceType) {
                    QuickShareMdns.DeviceType.PHONE,
                    QuickShareMdns.DeviceType.TABLET -> DedupPlatformFamily.ANDROID
                    QuickShareMdns.DeviceType.LAPTOP -> DedupPlatformFamily.DESKTOP_GENERIC
                    QuickShareMdns.DeviceType.UNKNOWN -> null
                }
            }
        }
        return parsePlatformToken(peer.name)
    }

    private fun platformsConflict(nativePlat: DedupPlatformFamily?, interopPlat: DedupPlatformFamily?): Boolean {
        if (nativePlat == null || interopPlat == null) return false
        val nativeDesktop = nativePlat in setOf(
            DedupPlatformFamily.MACOS,
            DedupPlatformFamily.WINDOWS,
            DedupPlatformFamily.LINUX,
            DedupPlatformFamily.DESKTOP_GENERIC
        )
        val interopDesktop = interopPlat in setOf(
            DedupPlatformFamily.MACOS,
            DedupPlatformFamily.WINDOWS,
            DedupPlatformFamily.LINUX,
            DedupPlatformFamily.DESKTOP_GENERIC
        )
        if (nativeDesktop != interopDesktop) return true
        if (nativePlat != DedupPlatformFamily.DESKTOP_GENERIC &&
            interopPlat != DedupPlatformFamily.DESKTOP_GENERIC &&
            nativePlat != interopPlat
        ) {
            return true
        }
        return false
    }

    private fun syncPeersFlow() {
        val snapshotPeers = discoveredPeers.values.toList()
        val nativePeers = snapshotPeers.filter { it.protocolFamily == PeerProtocolFamily.GLIDEDROP }
        val interopPeers = snapshotPeers.filter { it.protocolFamily != PeerProtocolFamily.GLIDEDROP }

        val nativeLanIpsById = HashMap<String, Set<String>>(nativePeers.size)
        val nativeNormNamesById = HashMap<String, String>(nativePeers.size)
        val nativePlatformById = HashMap<String, DedupPlatformFamily?>(nativePeers.size)
        for (nat in nativePeers) {
            val route = lanRoutesByPeerId[nat.id]
            val hostIp = extractNonLoopbackLanIpv4(nat.host)
            val routeIp = extractNonLoopbackLanIpv4(route?.host)
            val ips = LinkedHashSet<String>()
            if (hostIp != null) ips.add(hostIp)
            if (routeIp != null) ips.add(routeIp)
            nativeLanIpsById[nat.id] = ips
            nativeNormNamesById[nat.id] = normalizePeerNameForDedup(nat.name)
            nativePlatformById[nat.id] = inferNativePlatform(nat, route)
        }

        val mergedMap = HashMap<String, MatchedInteropRoutes>()
        val suppressedInteropIds = HashSet<String>()
        val orderedNative = nativePeers.sortedBy { it.id }

        for (interop in interopPeers) {
            val interopIp = when (interop.protocolFamily) {
                PeerProtocolFamily.LOCALSEND_V2 -> extractNonLoopbackLanIpv4(
                    localSendPeersById[interop.id]?.lsPeer?.host ?: interop.host
                )
                PeerProtocolFamily.QUICK_SHARE -> extractNonLoopbackLanIpv4(
                    quickSharePeersById[interop.id]?.host ?: interop.host
                )
                PeerProtocolFamily.GLIDEDROP -> null
            }

            // Rule 1 (authoritative): exact non-loopback LAN IPv4 match
            var matchedNative: GlideDropPeer? = if (interopIp != null) {
                orderedNative.firstOrNull { nat -> interopIp in nativeLanIpsById[nat.id].orEmpty() }
            } else {
                null
            }

            // Rule 2 (fallback only when native peer has no known LAN IPv4, e.g. BLE-only / USB-only)
            if (matchedNative == null) {
                val normInteropName = normalizePeerNameForDedup(interop.name)
                if (!isGenericPeerNameForDedup(normInteropName)) {
                    val interopPlatform = inferInteropPlatform(interop)
                    matchedNative = orderedNative.firstOrNull { nat ->
                        nativeLanIpsById[nat.id].orEmpty().isEmpty() &&
                            nativeNormNamesById[nat.id] == normInteropName &&
                            !platformsConflict(nativePlatformById[nat.id], interopPlatform)
                    }
                }
            }

            if (matchedNative != null) {
                suppressedInteropIds.add(interop.id)
                val prev = mergedMap[matchedNative.id] ?: MatchedInteropRoutes()
                val updated = when (interop.protocolFamily) {
                    PeerProtocolFamily.LOCALSEND_V2 -> {
                        val lsPeer = localSendPeersById[interop.id]?.lsPeer
                        prev.copy(
                            localSendPeerId = interop.id,
                            localSendPort = lsPeer?.port ?: interop.port,
                            localSendHttps = lsPeer?.protocol?.let { it == LocalSendProtocol.HTTPS } ?: true,
                            localSendFingerprint = lsPeer?.fingerprint
                        )
                    }
                    PeerProtocolFamily.QUICK_SHARE -> {
                        val qsRoute = quickSharePeersById[interop.id]
                        prev.copy(
                            quickSharePeerId = interop.id,
                            quickSharePort = qsRoute?.port ?: interop.port
                        )
                    }
                    PeerProtocolFamily.GLIDEDROP -> prev
                }
                mergedMap[matchedNative.id] = updated
            }
        }

        matchedInteropByNativeId.keys.retainAll(mergedMap.keys)
        matchedInteropByNativeId.putAll(mergedMap)

        val next = snapshotPeers
            .filter { it.protocolFamily == PeerProtocolFamily.GLIDEDROP || it.id !in suppressedInteropIds }
            .map { peer ->
                val routes = buildRouteSnapshotForPeer(peer, payloadBytes = 0L)
                val isHttpUnencrypted = peer.protocolFamily == PeerProtocolFamily.LOCALSEND_V2 &&
                    routes.localSendPort > 0 &&
                    !routes.localSendHttps
                peer.copy(
                    routes = routes,
                    httpUnencrypted = isHttpUnencrypted
                )
            }
            .sortedWith(
                compareBy<GlideDropPeer>(
                    { it.name.substringBefore(" (PSM").lowercase(Locale.US) },
                    { it.id }
                )
            )
        val prev = _peers.value
        val unchanged = prev.size == next.size && prev.indices.all { i ->
            val a = prev[i]
            val b = next[i]
            a.id == b.id &&
                a.name == b.name &&
                a.host == b.host &&
                a.port == b.port &&
                a.transport == b.transport &&
                a.rssi == b.rssi &&
                a.routes == b.routes &&
                a.protocolFamily == b.protocolFamily &&
                a.badgeLabel == b.badgeLabel &&
                a.httpUnencrypted == b.httpUnencrypted
        }
        if (!unchanged) {
            _peers.value = next
        }
    }

    fun refreshP2p() {
        updateLocalEndpoints()
        scope.launch {
            broadcastDiscoveryBeacon()
            if (localSendInteropEnabled) {
                localSendEngine?.announceMulticast(announce = true)
            }
            mdnsDiscovery?.sendAnnouncementNow()
            mdnsDiscovery?.sendBrowseQuery()
            launch(Dispatchers.IO) { sweepUnicastDiscoverySubnets() }
            launch(Dispatchers.IO) { scanUsbDevicesOnce(forceProbeNew = true) }
            importMacDaemonPeersIfPresent()
            syncPeersFlow()
            log("Rescanned nearby BLE + 5GHz P2P peers (${_peers.value.size} active)")
        }
    }

    fun registerDirectPeer(
        id: String,
        name: String,
        host: String,
        port: Int,
        tlsFingerprint: String? = null
    ): GlideDropPeer {
        val normFp = tlsFingerprint?.takeIf { GlideDropProtocolCore.isValidSha256Fingerprint(it) }
            ?.let { GlideDropProtocolCore.normalizeTlsFingerprint(it) }
        if (normFp != null) {
            peerTlsFingerprints[id] = normFp
        }
        if (host.trim() in setOf("127.0.0.1", "::1")) {
            directLoopbackPeerIds.add(id)
        } else {
            directLoopbackPeerIds.remove(id)
        }
        val peer = GlideDropPeer(
            id = id,
            name = name,
            host = host,
            port = port,
            rssi = -42,
            transport = "5GHz P2P • W2P2 v3",
            lastSeenMs = System.currentTimeMillis(),
            routes = PeerRouteSnapshot(
                peerId = id,
                peerName = name,
                lanHost = host,
                lanPort = port,
                lanDiscoveredVia = "Direct",
                tlsFingerprint = normFp,
                onSameLanSubnet = true,
                localWifiConnected = true
            )
        )
        discoveredPeers[id] = peer
        syncPeersFlow()
        return peer
    }

    fun cancelActiveTransfer() {
        cancelRequested.set(true)
        synchronized(nativeSendCancelLock) {
            val nativeCancel = activeNativeSendCancelHandle
            if (nativeCancel > 0L && NativeCoreBridge.isNativeLoaded) {
                runCatching { NativeCoreBridge.nativeSetCancelToken(nativeCancel) }
            }
        }
        dismissLocalSendPin()
        val ask = _incomingAsk.value
        _incomingAsk.value = null
        ask?.onRespond?.invoke(false, false)
        _transferProgress.value = null
        val socketsToClose = activeTransferSockets.toList()
        activeTransferSockets.clear()
        scope.launch(Dispatchers.IO) {
            for (sock in socketsToClose) {
                runCatching { sock.setSoLinger(true, 0) }
                runCatching { sock.close() }
            }
            runCatching { localSendEngine?.cancelActiveIncomingSessions() }
            runCatching { quickShareServer?.cancelActiveIncomingSessions() }
        }
        log("Cancelled active transfer")
    }

    private fun acquireSoftApRateSlot(remoteIp: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(softApRateLimitWindowMs) {
            if (softApRateLimitWindowMs.size >= 64 && !softApRateLimitWindowMs.containsKey(remoteIp)) {
                softApRateLimitWindowMs.entries.removeIf { (_, ts) ->
                    ts.removeIf { now - it >= 60_000L }
                    ts.isEmpty()
                }
                if (softApRateLimitWindowMs.size >= 64) {
                    return false
                }
            }
            val list = softApRateLimitWindowMs.getOrPut(remoteIp) { ArrayList(4) }
            list.removeIf { now - it >= 60_000L }
            if (list.size >= 4) return false
            list.add(now)
            return true
        }
    }

    private fun acquireAskRateSlot(remoteIp: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(askRateLimitWindowMs) {
            if (askRateLimitWindowMs.size >= 128 && !askRateLimitWindowMs.containsKey(remoteIp)) {
                askRateLimitWindowMs.entries.removeIf { (_, ts) ->
                    ts.removeIf { now - it >= 60_000L }
                    ts.isEmpty()
                }
                if (askRateLimitWindowMs.size >= 128) {
                    return false
                }
            }
            val list = askRateLimitWindowMs.getOrPut(remoteIp) { ArrayList(10) }
            list.removeIf { now - it >= 60_000L }
            if (list.size >= 10) return false
            list.add(now)
            return true
        }
    }

    private suspend fun handleIncomingTlsClient(client: SSLSocket) {
        val remoteHost = client.inetAddress?.hostAddress ?: "unknown"
        client.use { tls ->
            configureHighThroughputSocketLadder(tls, soTimeoutMs = 60_000)
            GlideDropProtocolCore.configureHighThroughputTls(tls, isServer = true)
            runCatching { tls.startHandshake() }.onFailure { err ->
                log("Incoming TLS handshake failed from $remoteHost: ${err.message}")
                return
            }
            val verifiedClientFp = runCatching {
                val cert = tls.session.peerCertificates.firstOrNull() as? X509Certificate ?: return@runCatching null
                GlideDropProtocolCore.sha256FingerprintHex(cert)
            }.getOrNull()
            if (verifiedClientFp == null || !GlideDropProtocolCore.isValidSha256Fingerprint(verifiedClientFp)) {
                log("Rejected incoming TLS client without certificate from $remoteHost")
                return
            }
            val inp = BufferedInputStream(tls.inputStream, UPLOAD_STREAM_BUFFER_BYTES)
            val out = BufferedOutputStream(tls.outputStream, CONTROL_STREAM_BUFFER_BYTES)
            var approvedManifest: List<GlideDropCodec.ApprovedFile>? = null
            var approvedResumeSession: TransferResumeBitmap.ApprovedResumeSession? = null
            var connectionAskApproved = false
            var remoteSenderName = "Nearby Peer"

            while (_running.value) {
                val head = try {
                    GlideDropProtocolCore.readHttpRequestHead(inp) ?: break
                } catch (e: GlideDropProtocolCore.HttpFramingException) {
                    runCatching { writeHttpResponse(out, e.statusCode, e.reason, "text/plain", ByteArray(0)) }
                    break
                } catch (_: Throwable) {
                    break
                }
                val method = head.method
                val path = head.path
                val headers = head.headers

                when {
                    method == "GET" || method == "HEAD" -> {
                        writeHttpResponse(out, 200, "OK", "text/plain", ByteArray(0))
                    }
                    method == "POST" && path == "/Discover" -> {
                        val bodyBytes = try {
                            GlideDropProtocolCore.readHttpBodyBytesBounded(inp, headers)
                        } catch (e: GlideDropProtocolCore.HttpFramingException) {
                            writeHttpResponse(out, e.statusCode, e.reason, "text/plain", ByteArray(0))
                            break
                        }
                        val dict = runCatching { GlideDropCodec.decodeBplistDict(bodyBytes) }.getOrDefault(emptyMap())
                        (dict["SenderComputerName"] as? String)?.takeIf { it.isNotBlank() }?.let {
                            remoteSenderName = GlideDropProtocolCore.sanitizeUiText(it, 64, "Nearby Peer")
                        }
                        val upgradeFlags = remoteHost != "127.0.0.1" && WindowsWifiDirectManager.shouldOfferWifiDirectUpgrade()
                        val respPayload = GlideDropCodec.encodeBplist(
                            mapOf(
                                "ReceiverComputerName" to deviceName,
                                "ReceiverModelName" to detectPlatformName(),
                                "ReceiverMediaCapabilities" to GlideDropCodec.MEDIA_CAPABILITIES_BYTES,
                                "IsAirDropable" to true,
                                "SupportsWifiDirectJoin" to upgradeFlags,
                                "SupportsSoftApUpgrade" to upgradeFlags
                            )
                        )
                        log("Incoming /Discover from $remoteSenderName ($remoteHost)")
                        writeHttpResponse(out, 200, "OK", "application/octet-stream", respPayload)
                    }
                    method == "POST" && path == "/P2pSoftApStart" -> {
                        try {
                            GlideDropProtocolCore.readHttpBodyBytesBounded(inp, headers)
                        } catch (e: GlideDropProtocolCore.HttpFramingException) {
                            writeHttpResponse(out, e.statusCode, e.reason, "text/plain", ByteArray(0))
                            break
                        }
                        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(verifiedClientFp)
                        val nowMs = System.currentTimeMillis()
                        pendingHotspotClientFps.entries.removeIf { it.value < nowMs }
                        val isTrusted = isTrustedPeer(normFp)
                        val isKnown = isTrusted ||
                            peerTlsFingerprints.values.any { it.equals(normFp, ignoreCase = true) }
                        if (!isKnown || !WindowsWifiDirectManager.isWindows()) {
                            writeHttpResponse(out, 403, "Forbidden", "text/plain", ByteArray(0))
                            break
                        }
                        if (!isTrusted) {
                            if (!acquireSoftApRateSlot(remoteHost)) {
                                log("Rate-limited /P2pSoftApStart from untrusted peer $remoteHost")
                                writeHttpResponse(out, 429, "Too Many Requests", "text/plain", ByteArray(0))
                                break
                            }
                            val sasCode = if (tlsCertificateFingerprint.isNotEmpty()) {
                                GlideDropProtocolCore.computeSasVerificationCode(tlsCertificateFingerprint, verifiedClientFp)
                            } else {
                                null
                            }
                            if (!askPromptMutex.tryLock()) {
                                writeHttpResponse(out, 409, "Conflict", "text/plain", "Another transfer prompt is active".toByteArray())
                                break
                            }
                            val consented = try {
                                runCatching { tls.soTimeout = 75_000 }
                                val decision = CompletableDeferred<Pair<Boolean, Boolean>>()
                                val prompt = SharedIncomingAsk(
                                    senderName = remoteSenderName,
                                    summary = "Allow 5GHz Direct Hotspot upgrade?",
                                    fileNames = listOf("5GHz Direct Hotspot Upgrade"),
                                    totalBytes = 0L,
                                    verificationCode = sasCode,
                                    canRememberPeer = true,
                                    onRespond = { ok, rememberPeer ->
                                        decision.complete(ok to rememberPeer)
                                    }
                                )
                                _incomingAsk.value = prompt
                                val res = try {
                                    withTimeoutOrNull(60_000L) { decision.await() } ?: (false to false)
                                } finally {
                                    if (_incomingAsk.value === prompt) {
                                        _incomingAsk.value = null
                                    }
                                }
                                if (res.first && res.second) {
                                    trustPeerFingerprint(verifiedClientFp)
                                }
                                res.first
                            } finally {
                                runCatching { tls.soTimeout = 60_000 }
                                askPromptMutex.unlock()
                            }
                            if (!consented) {
                                log("Rejected unapproved /P2pSoftApStart from untrusted peer $remoteSenderName ($remoteHost)")
                                writeHttpResponse(out, 403, "Forbidden", "text/plain", ByteArray(0))
                                break
                            }
                        }
                        val ap = WindowsWifiDirectManager.startSoftAp()
                        if (ap == null) {
                            writeHttpResponse(out, 503, "Service Unavailable", "text/plain", ByteArray(0))
                        } else {
                            activeSoftApSession = ap
                            pendingHotspotClientFps[normFp] = System.currentTimeMillis() + 90_000L
                            softApIdleJob?.cancel()
                            softApIdleJob = scope.launch {
                                delay(60_000L)
                                if (activeTransferSockets.isEmpty()) {
                                    val currentAp = activeSoftApSession
                                    if (currentAp === ap) {
                                        activeSoftApSession = null
                                        runCatching { WindowsWifiDirectManager.stopSoftAp(currentAp) }
                                    }
                                }
                            }
                            val respPayload = GlideDropCodec.encodeBplist(
                                mapOf(
                                    "Ssid" to ap.ssid,
                                    "Passphrase" to ap.passphrase,
                                    "Host" to ap.hostIp,
                                    "Port" to httpsPort,
                                    "Band" to ap.band
                                )
                            )
                            log("Started 5GHz Mobile Hotspot SoftAP '${ap.ssid}' (${ap.band}) at ${ap.hostIp}:$httpsPort")
                            writeHttpResponse(out, 200, "OK", "application/octet-stream", respPayload)
                        }
                    }
                    method == "POST" && path == "/Ask" -> {
                        if (!acquireAskRateSlot(remoteHost)) {
                            log("Rate-limited /Ask from $remoteHost")
                            writeHttpResponse(out, 429, "Too Many Requests", "text/plain", ByteArray(0))
                            break
                        }
                        connectionAskApproved = false
                        approvedManifest = null
                        approvedResumeSession = null
                        val bodyBytes = try {
                            GlideDropProtocolCore.readHttpBodyBytesBounded(inp, headers)
                        } catch (e: GlideDropProtocolCore.HttpFramingException) {
                            writeHttpResponse(out, e.statusCode, e.reason, "text/plain", ByteArray(0))
                            break
                        }
                        val dict = try {
                            GlideDropCodec.decodeBplistDict(bodyBytes)
                        } catch (_: Exception) {
                            writeHttpResponse(out, 400, "Bad Request", "text/plain", ByteArray(0))
                            break
                        }
                        val files = try {
                            GlideDropProtocolCore.approvedReceiveFiles(dict, requireFileSize = true)
                        } catch (_: Exception) {
                            writeHttpResponse(out, 400, "Bad Request", "text/plain", ByteArray(0))
                            break
                        }
                        remoteSenderName = GlideDropProtocolCore.sanitizeUiText(
                            dict["SenderComputerName"] as? String,
                            64,
                            remoteSenderName
                        )
                        @Suppress("UNCHECKED_CAST")
                        val rawItems = (dict["Items"] as? List<Any?>).orEmpty()
                        val safeItems = rawItems.mapNotNull { item ->
                            GlideDropProtocolCore.sanitizeUiText(item?.toString(), maxLen = 512, fallback = "")
                                .takeIf { it.isNotEmpty() }
                        }
                        val totalBytes = files.sumOf { (it.size ?: 0L).coerceAtLeast(0L) }
                        val displayNames = GlideDropProtocolCore.summarizeManifestForDisplay(files, maxLabels = 6)
                        val summary = when {
                            displayNames.isNotEmpty() -> displayNames.joinToString(", ")
                            safeItems.isNotEmpty() -> safeItems.joinToString(", ") { GlideDropProtocolCore.sanitizeUiText(it, 120) }
                            else -> "Shared link or note"
                        }
                        log("Incoming transfer request from $remoteSenderName: $summary")

                        runCatching { tls.soTimeout = 75_000 }
                        val accepted = if (autoAccept && isTrustedPeer(verifiedClientFp)) {
                            true
                        } else {
                            val sasCode = if (tlsCertificateFingerprint.isNotEmpty()) {
                                GlideDropProtocolCore.computeSasVerificationCode(tlsCertificateFingerprint, verifiedClientFp)
                            } else {
                                null
                            }
                            if (!askPromptMutex.tryLock()) {
                                writeHttpResponse(out, 409, "Conflict", "text/plain", "Another transfer prompt is active".toByteArray())
                                break
                            }
                            try {
                                val decision = CompletableDeferred<Pair<Boolean, Boolean>>()
                                val prompt = SharedIncomingAsk(
                                    senderName = remoteSenderName,
                                    summary = summary,
                                    fileNames = displayNames,
                                    totalBytes = totalBytes,
                                    verificationCode = sasCode,
                                    canRememberPeer = true,
                                    onRespond = { ok, rememberPeer ->
                                        decision.complete(ok to rememberPeer)
                                    }
                                )
                                _incomingAsk.value = prompt
                                val res = try {
                                    withTimeoutOrNull(60_000L) { decision.await() } ?: (false to false)
                                } finally {
                                    if (_incomingAsk.value === prompt) {
                                        _incomingAsk.value = null
                                    }
                                }
                                if (res.first && res.second) {
                                    trustPeerFingerprint(verifiedClientFp)
                                }
                                res.first
                            } finally {
                                askPromptMutex.unlock()
                            }
                        }
                        runCatching { tls.soTimeout = 60_000 }

                        if (accepted) {
                            val p2pSsid = (dict["P2pSsid"] as? String).orEmpty()
                            val p2pPass = (dict["P2pPassphrase"] as? String).orEmpty()
                            val p2pHost = (dict["P2pHost"] as? String).orEmpty()
                            val p2pPort = (dict["P2pPort"] as? Number)?.toInt() ?: 0
                            val p2pToken = (dict["P2pToken"] as? String).orEmpty()
                            val hasP2pPullOffer = files.isNotEmpty() &&
                                p2pSsid.isNotBlank() &&
                                p2pPass.isNotBlank() &&
                                p2pHost.isNotBlank() &&
                                p2pPort in 1..65535 &&
                                p2pToken.isNotBlank() &&
                                WindowsWifiDirectManager.shouldOfferWifiDirectUpgrade()

                            for (rawItem in safeItems) {
                                if (GlideDropProtocolCore.isSafeWebUrl(rawItem)) {
                                    val cleanUrl = rawItem.trim()
                                    recordHistoryItem(
                                        ReceivedItem(
                                            title = GlideDropProtocolCore.sanitizeUiText(
                                                "Shared Link from $remoteSenderName",
                                                maxLen = 120,
                                                fallback = "Shared Link"
                                            ),
                                            pathOrUrl = cleanUrl,
                                            isUrl = true,
                                            sizeBytes = cleanUrl.toByteArray(StandardCharsets.UTF_8).size.toLong(),
                                            isOutgoing = false,
                                            peerName = remoteSenderName,
                                            timestampMs = System.currentTimeMillis()
                                        )
                                    )
                                    log("Received shared link from $remoteSenderName: $cleanUrl")
                                }
                            }
                            if (hasP2pPullOffer) {
                                val respPayload = GlideDropCodec.encodeBplist(
                                    mapOf(
                                        "ReceiverComputerName" to deviceName,
                                        "ReceiverModelName" to detectPlatformName(),
                                        "ReceiverMediaCapabilities" to GlideDropCodec.MEDIA_CAPABILITIES_BYTES,
                                        "IsAirDropable" to true,
                                        "P2pPullAccepted" to true
                                    )
                                )
                                writeHttpResponse(out, 200, "OK", "application/octet-stream", respPayload)
                                executeP2pPullFromAndroid(
                                    lanHost = remoteHost,
                                    pinnedPeerFp = verifiedClientFp,
                                    senderName = remoteSenderName,
                                    approvedFiles = files,
                                    totalBytes = totalBytes,
                                    p2pSsid = p2pSsid,
                                    p2pPass = p2pPass,
                                    p2pHost = p2pHost,
                                    p2pPort = p2pPort,
                                    p2pToken = p2pToken
                                )
                                break
                            }
                            approvedManifest = files
                            connectionAskApproved = true
                            val requestedResumeTid = TransferResumeBitmap.parseRequestedResumeTransferId(
                                askDict = dict,
                                manifest = files,
                                urlItemsEmpty = safeItems.isEmpty()
                            )
                            val resumeBitmap = if (requestedResumeTid != null) {
                                val target = files[0]
                                val targetSize = (target.size ?: 0L).coerceAtLeast(0L)
                                val partialDir = File(downloadsDir, ".glidedrop-partial")
                                runCatching {
                                    val (_, _, bm) = TransferResumeBitmap.loadOrInitResumeState(
                                        partialDir = partialDir,
                                        transferId = requestedResumeTid,
                                        totalBytes = targetSize
                                    )
                                    approvedResumeSession = TransferResumeBitmap.ApprovedResumeSession(
                                        transferId = requestedResumeTid,
                                        fileName = target.name,
                                        totalBytes = targetSize,
                                        expectedWireBytes = bm.remainingWireBytes()
                                    )
                                    bm
                                }.getOrElse { err ->
                                    log("Resume state unavailable, falling back to DVZip: ${err.message}")
                                    null
                                }
                            } else {
                                null
                            }
                            val respMap = LinkedHashMap<String, Any>(
                                mapOf(
                                    "ReceiverComputerName" to deviceName,
                                    "ReceiverModelName" to detectPlatformName(),
                                    "ReceiverMediaCapabilities" to GlideDropCodec.MEDIA_CAPABILITIES_BYTES,
                                    "IsAirDropable" to true
                                )
                            )
                            if (resumeBitmap != null) {
                                respMap["ResumeMode"] = TransferResumeBitmap.RESUME_MODE_V1
                                respMap["ResumeChunkBytes"] = TransferResumeBitmap.RESUME_CHUNK_BYTES
                                respMap["ResumeBitmap"] = resumeBitmap.bitsetCopy()
                            }
                            val respPayload = GlideDropCodec.encodeBplist(respMap)
                            writeHttpResponse(out, 200, "OK", "application/octet-stream", respPayload)
                        } else {
                            writeHttpResponse(out, 403, "Forbidden", "text/plain", "Declined".toByteArray())
                            break
                        }
                    }
                    method == "POST" && path == "/Upload" -> {
                        if (!connectionAskApproved) {
                            log("Rejected unauthorized /Upload without approved /Ask")
                            writeHttpResponse(out, 403, "Forbidden", "text/plain", "Forbidden".toByteArray())
                            break
                        }
                        connectionAskApproved = false
                        val resumeSession = approvedResumeSession
                        approvedResumeSession = null
                        val isResumeUpload = TransferResumeBitmap.isResumeUploadContentType(headers)
                        if (isResumeUpload && resumeSession == null) {
                            writeHttpResponse(out, 400, "Bad Request", "text/plain", "Missing resume session".toByteArray())
                            break
                        }
                        val claimedTotalBytes = headers["totalbytes"]?.toLongOrNull()
                        if (isResumeUpload && resumeSession != null && claimedTotalBytes != null &&
                            claimedTotalBytes != resumeSession.expectedWireBytes && claimedTotalBytes != resumeSession.totalBytes
                        ) {
                            writeHttpResponse(out, 400, "Bad Request", "text/plain", "TotalBytes mismatch".toByteArray())
                            break
                        }
                        cancelRequested.set(false)
                        activeTransferSockets.add(tls)
                        val totalBytes = if (isResumeUpload && resumeSession != null) {
                            resumeSession.totalBytes
                        } else {
                            headers["totalbytes"]?.toLongOrNull()
                                ?: approvedManifest?.sumOf { it.size ?: 0L }
                                ?: headers["content-length"]?.toLongOrNull()
                                ?: 0L
                        }
                        val fileCount = if (isResumeUpload) 1 else (approvedManifest?.size?.coerceAtLeast(1) ?: 1)
                        val firstLabel = if (isResumeUpload && resumeSession != null) {
                            resumeSession.fileName
                        } else {
                            approvedManifest?.firstOrNull()?.name ?: "Incoming transfer"
                        }
                        val bodyStream = try {
                            GlideDropProtocolCore.openHttpBodyStream(inp, headers)
                        } catch (e: GlideDropProtocolCore.HttpFramingException) {
                            writeHttpResponse(out, e.statusCode, e.reason, "text/plain", ByteArray(0))
                            break
                        }

                        try {
                            downloadsDir.mkdirs()
                            val savedFiles = if (isResumeUpload && resumeSession != null) {
                                val startNs = System.nanoTime()
                                var lastProgressEmitNs = 0L
                                var initialDone = -1L
                                val phasePrefix = "Receiving from $remoteSenderName"
                                val completedPart = TransferResumeBitmap.receiveChunksIntoPartialFile(
                                    rawIn = bodyStream,
                                    partialDir = File(downloadsDir, ".glidedrop-partial"),
                                    session = resumeSession,
                                    checkCancelled = { cancelRequested.get() }
                                ) { doneBytes, total ->
                                    if (initialDone < 0L) {
                                        initialDone = doneBytes
                                    }
                                    val nowNs = System.nanoTime()
                                    if (lastProgressEmitNs == 0L ||
                                        nowNs - lastProgressEmitNs >= PROGRESS_EMIT_INTERVAL_NS ||
                                        doneBytes >= total
                                    ) {
                                        lastProgressEmitNs = nowNs
                                        val newlyDone = (doneBytes - initialDone).coerceAtLeast(0L)
                                        val elapsedSec = ((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                                        val speed = (newlyDone / elapsedSec).toLong()
                                        val pct = ((doneBytes * 100L) / total.coerceAtLeast(1L)).toInt().coerceIn(0, 99)
                                        val eta = if (speed > 0L && total > doneBytes) (total - doneBytes) / speed else 0L
                                        val phase = if (initialDone > 0L) "Resuming from $remoteSenderName" else phasePrefix
                                        _transferProgress.value = TransferProgress(
                                            label = firstLabel,
                                            percent = pct,
                                            doneBytes = doneBytes.coerceIn(0L, total),
                                            totalBytes = total,
                                            speedBytesPerSec = speed,
                                            etaSeconds = eta,
                                            fileCount = 1,
                                            isSending = false,
                                            isConnecting = false,
                                            phase = phase,
                                            peerName = remoteSenderName
                                        )
                                    }
                                }
                                val finalDest = TransferResumeBitmap.resolveUniqueDownloadFile(
                                    destDir = downloadsDir,
                                    fileName = resumeSession.fileName
                                )
                                TransferResumeBitmap.moveCompletedPartialToDestination(completedPart, finalDest)
                                listOf(finalDest)
                            } else {
                                val progressInput = buildProgressTrackingInputStream(
                                    bodyStream = bodyStream,
                                    firstLabel = firstLabel,
                                    totalBytes = totalBytes,
                                    fileCount = fileCount,
                                    peerName = remoteSenderName
                                )
                                GlideDropCodec.extractDvzipCpio(
                                    rawIn = progressInput,
                                    destDir = downloadsDir,
                                    approvedFiles = approvedManifest
                                )
                            }
                            val rxItems = buildDesktopReceivedHistoryItems(savedFiles, downloadsDir, remoteSenderName)
                            recordHistoryItems(rxItems)
                            log("Received ${savedFiles.size} file(s) into ${downloadsDir.absolutePath}")
                            writeHttpResponse(out, 200, "OK", "text/plain", "OK".toByteArray())
                        } catch (e: GlideDropProtocolCore.HttpFramingException) {
                            log("Receive framing error: ${e.message}")
                            writeHttpResponse(out, e.statusCode, e.reason, "text/plain", (e.message ?: "Error").toByteArray())
                        } catch (e: Exception) {
                            log("Receive error: ${e.message}")
                            runCatching { writeHttpResponse(out, 400, "Bad Request", "text/plain", (e.message ?: "Error").toByteArray()) }
                        } finally {
                            activeTransferSockets.remove(tls)
                            _transferProgress.value = null
                            refreshStorage()
                            softApIdleJob?.cancel()
                            softApIdleJob = null
                            activeSoftApSession?.let { ap ->
                                activeSoftApSession = null
                                runCatching { WindowsWifiDirectManager.stopSoftAp(ap) }
                            }
                        }
                        break
                    }
                    else -> {
                        writeHttpResponse(out, 404, "Not Found", "text/plain", "Not Found".toByteArray())
                        break
                    }
                }
            }
        }
    }

    fun sendStagedAsync(
        selectedPeerId: String?,
        protocol: TransferProtocol? = null,
        onComplete: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        val currentStaged = _stagedItems.value
        if (currentStaged.isEmpty() || _transferProgress.value != null) return
        val currentPeers = _peers.value
        val peer = when {
            !selectedPeerId.isNullOrBlank() -> currentPeers.firstOrNull { it.id == selectedPeerId }
            currentPeers.size == 1 -> currentPeers.firstOrNull()
            else -> null
        }
        if (peer == null) {
            refreshP2p()
            val msg = when {
                !selectedPeerId.isNullOrBlank() && currentPeers.isNotEmpty() ->
                    "Selected destination device is no longer nearby — please choose a device"
                currentPeers.size > 1 ->
                    "Multiple nearby devices found — please choose a destination device"
                else ->
                    "No nearby device discovered yet — wait or tap Rescan"
            }
            onComplete(false, msg)
            return
        }
        sendToPeerAsync(peer, currentStaged, protocol, onComplete)
    }

    fun sendToPeerAsync(
        peer: GlideDropPeer,
        itemsToSend: List<SharedStagedItem>,
        protocol: TransferProtocol? = null,
        onComplete: (Boolean, String) -> Unit = { _, _ -> }
    ) {
        if (!transferInFlight.compareAndSet(false, true)) {
            onComplete(false, "Another transfer is already in progress")
            return
        }
        cancelRequested.set(false)
        scope.launch {
            try {
                val totalBytes = itemsToSend.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                val totalFileCount = itemsToSend.sumOf { if (it.isFolder) it.fileCount.coerceAtLeast(1) else 1 }
                val firstLabel = itemsToSend.firstOrNull()?.let { item ->
                    if (item.isFolder) "${item.name}/ (${item.fileCount} files)" else item.name
                } ?: "Files"
                val effectiveProtocol = protocol ?: when (peer.protocolFamily) {
                    PeerProtocolFamily.LOCALSEND_V2 -> TransferProtocol.LOCALSEND_HTTPS
                    PeerProtocolFamily.QUICK_SHARE -> TransferProtocol.QUICK_SHARE_LAN
                    PeerProtocolFamily.GLIDEDROP -> null
                }
                val initialPhase = when (effectiveProtocol) {
                    TransferProtocol.USB_CABLE -> "Establishing USB cable link\u2026"
                    TransferProtocol.SAME_WIFI_LAN -> "Connecting over Same Wi-Fi\u2026"
                    TransferProtocol.LOCALSEND_HTTPS -> "Connecting via LocalSend\u2026"
                    TransferProtocol.QUICK_SHARE_LAN -> "Connecting via Quick Share\u2026"
                    else -> "Establishing 5GHz P2P link\u2026"
                }
                _transferProgress.value = TransferProgress(
                    label = firstLabel,
                    percent = 0,
                    doneBytes = 0L,
                    totalBytes = totalBytes,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    fileCount = totalFileCount,
                    isSending = true,
                    isConnecting = true,
                    phase = initialPhase,
                    peerName = peer.name
                )

                var failureMessage = "Transfer did not complete — items kept in selection"
                val ok = try {
                    when (effectiveProtocol) {
                        TransferProtocol.LOCALSEND_HTTPS -> performLocalSendUploadToPeer(
                            peer = peer,
                            itemsToSend = itemsToSend,
                            totalBytes = totalBytes,
                            firstLabel = firstLabel,
                            onFailureMessage = { failureMessage = it }
                        )
                        TransferProtocol.QUICK_SHARE_LAN -> performQuickShareUploadToPeer(
                            peer = peer,
                            itemsToSend = itemsToSend,
                            totalBytes = totalBytes,
                            firstLabel = firstLabel,
                            onFailureMessage = { failureMessage = it }
                        )
                        else -> performHttpsUploadToPeer(peer, itemsToSend, totalBytes, firstLabel, effectiveProtocol)
                    }
                } catch (e: Exception) {
                    if (effectiveProtocol == TransferProtocol.USB_CABLE && UsbTransportBridge.isUsbDisconnectError(e)) {
                        failureMessage = "USB cable disconnected — transfer stopped cleanly. Retry or use Same Wi-Fi / 5 GHz Direct."
                        log("USB transfer to ${peer.name} stopped cleanly on cable disconnect: ${e.message}")
                    } else {
                        if (!e.message.isNullOrBlank()) failureMessage = e.message!!
                        log("Transfer to ${peer.name} failed: ${e.message}")
                    }
                    false
                } finally {
                    _transferProgress.value = null
                }

                if (ok) {
                    val sentIds = itemsToSend.mapTo(HashSet()) { it.id }
                    _stagedItems.update { list -> list.filterNot { it.id in sentIds } }
                    val txItems = itemsToSend.map { item ->
                        ReceivedItem(
                            title = if (item.isFolder) "${item.name}/ (${item.fileCount} files)" else item.name,
                            pathOrUrl = item.localPathOrUri ?: item.textOrUrl.orEmpty(),
                            isUrl = item.textOrUrl != null && GlideDropProtocolCore.isSafeWebUrl(item.textOrUrl),
                            sizeBytes = item.sizeBytes,
                            isOutgoing = true,
                            peerName = peer.name,
                            timestampMs = System.currentTimeMillis(),
                            textContent = item.textOrUrl
                        )
                    }
                    recordHistoryItems(txItems)
                    onComplete(true, "Sent $totalFileCount item(s) to ${peer.name}")
                } else {
                    onComplete(false, failureMessage)
                }
            } finally {
                transferInFlight.set(false)
            }
        }
    }

    private fun collectStagedOutgoingEntries(
        itemsToSend: List<SharedStagedItem>
    ): Pair<List<String>, List<GlideDropCodec.OutgoingEntry>> {
        val urlItems = ArrayList<String>()
        val rawEntries = ArrayList<GlideDropCodec.OutgoingEntry>()
        itemsToSend.forEachIndexed { idx, item ->
            if (item.localPathOrUri != null) {
                val f = File(item.localPathOrUri)
                if (f.isDirectory) {
                    collectFolderOutgoingEntries(f, rawEntries)
                } else if (f.isFile) {
                    rawEntries.add(
                        GlideDropCodec.OutgoingEntry(
                            name = f.name,
                            size = f.length(),
                            mtimeSec = f.lastModified() / 1000L,
                            sourceUriOrPath = f.canonicalPath,
                            openStream = { f.inputStream() }
                        )
                    )
                }
            } else {
                val rawText = item.textOrUrl.orEmpty().trim()
                if (GlideDropProtocolCore.isSafeWebUrl(rawText)) {
                    urlItems.add(rawText)
                } else if (rawText.isNotEmpty()) {
                    val textBytes = rawText.toByteArray(StandardCharsets.UTF_8)
                    rawEntries.add(
                        GlideDropCodec.OutgoingEntry(
                            name = "Note-${idx + 1}.txt",
                            size = textBytes.size.toLong(),
                            sourceUriOrPath = rawText,
                            openStream = { ByteArrayInputStream(textBytes) }
                        )
                    )
                }
            }
        }
        return urlItems to rawEntries
    }

    fun startBrowserShareAsync(pin: String? = null, onError: (String) -> Unit = {}) {
        val items = _stagedItems.value
        if (items.isEmpty()) {
            onError("Select at least one file to share via browser")
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val (urlItems, rawEntries) = collectStagedOutgoingEntries(items)
                val entries = ArrayList<GlideDropCodec.OutgoingEntry>(rawEntries)
                urlItems.forEachIndexed { idx, linkText ->
                    val b = linkText.toByteArray(StandardCharsets.UTF_8)
                    entries.add(
                        GlideDropCodec.OutgoingEntry(
                            name = "Link-${idx + 1}.txt",
                            size = b.size.toLong(),
                            sourceUriOrPath = linkText,
                            openStream = { ByteArrayInputStream(b) }
                        )
                    )
                }
                if (entries.none { !it.isDirectory }) {
                    withContext(Dispatchers.Main) { onError("Select at least one file to share via browser") }
                    return@launch
                }
                browserShareEngine.start(
                    entries = entries,
                    senderName = deviceName,
                    lanHostProvider = { BrowserShareEngine.detectPrimaryLanIpv4() },
                    relayWorkerUrl = relayWorkerUrl,
                    pin = pin
                )
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    onError(t.message ?: "Failed to start browser share")
                }
            }
        }
    }

    fun stopBrowserShare() {
        browserShareEngine.stop()
    }

    fun openQrShareLink(rawUrl: String): Boolean {
        return browserShareReceiver.openLink(rawUrl, relayWorkerUrl)
    }

    fun confirmQrCustomRelay() {
        browserShareReceiver.confirmCustomRelay()
    }

    fun submitQrReceivePin(pin: String) {
        browserShareReceiver.submitPin(pin)
    }

    fun cancelQrDownload() {
        browserShareReceiver.cancelDownload()
    }

    fun closeQrReceive() {
        browserShareReceiver.close()
    }

    private fun createDesktopQrFileSink(remote: RemoteShareFile): ShareFileSink {
        downloadsDir.mkdirs()
        val partialDir = File(downloadsDir, ".glidedrop-partial").apply { mkdirs() }
        val partFile = File(partialDir, "qr-${java.util.UUID.randomUUID()}.part")
        val rawOut = partFile.outputStream().buffered(131_072)
        val sinkState = AtomicInteger(0) // 0 = open, 1 = committed, 2 = aborted
        return object : ShareFileSink {
            override val outputStream = rawOut
            override fun commit(): String {
                if (!sinkState.compareAndSet(0, 1)) {
                    throw IOException("Download cancelled")
                }
                rawOut.close()
                val dest = TransferResumeBitmap.resolveUniqueDownloadFile(downloadsDir, remote.name)
                TransferResumeBitmap.moveCompletedPartialToDestination(partFile, dest)
                return dest.absolutePath
            }
            override fun abort() {
                if (sinkState.compareAndSet(0, 2)) {
                    runCatching { rawOut.close() }
                    runCatching { partFile.delete() }
                }
            }
        }
    }

    private fun recordDesktopQrSavedFile(savedPath: String) {
        val file = File(savedPath)
        if (!file.exists()) return
        val sender = browserShareReceiver.snapshot()?.senderName?.ifBlank { "QR Share" } ?: "QR Share"
        val rxItems = buildDesktopReceivedHistoryItems(listOf(file), downloadsDir, sender)
        recordHistoryItems(rxItems)
        log("Saved encrypted QR file ${file.name} into ${downloadsDir.absolutePath}")
        refreshStorage()
    }

    fun downloadQrFile(fileIndex: Int) {
        browserShareReceiver.downloadFile(
            fileIndex = fileIndex,
            sinkFactory = { remote -> createDesktopQrFileSink(remote) },
            onFileSaved = { _, savedPath -> recordDesktopQrSavedFile(savedPath) }
        )
    }

    fun downloadAllQrFiles() {
        browserShareReceiver.downloadAll(
            sinkFactory = { remote -> createDesktopQrFileSink(remote) },
            onFileSaved = { _, savedPath -> recordDesktopQrSavedFile(savedPath) }
        )
    }

    private fun isValidInteropLanOrLoopbackTarget(targetHost: String, peerId: String): Boolean {
        val allowLoopback = directLoopbackPeerIds.contains(peerId)
        return isValidHttpsTransferTarget(
            targetHost = targetHost,
            isUsbMode = false,
            hasActiveUsbLoopbackForward = false,
            allowDirectLoopbackTest = allowLoopback
        )
    }

    private suspend fun performLocalSendUploadToPeer(
        peer: GlideDropPeer,
        itemsToSend: List<SharedStagedItem>,
        totalBytes: Long,
        firstLabel: String,
        onFailureMessage: (String) -> Unit
    ): Boolean {
        if (itemsToSend.any { it.isFolder }) {
            onFailureMessage("Nested folders are unsupported by LocalSend")
            return false
        }
        val routeSnapshot = buildRouteSnapshotForPeer(peer, totalBytes)
        val matchedLsId = matchedInteropByNativeId[peer.id]?.localSendPeerId
        val lsRoute = localSendPeersById[peer.id]?.lsPeer
            ?: matchedLsId?.let { localSendPeersById[it]?.lsPeer }
        val effectivePeerId = matchedLsId ?: peer.id
        val targetHost = lsRoute?.host ?: routeSnapshot.lanHost?.takeIf { it.isNotBlank() } ?: peer.host
        val targetPort = lsRoute?.port
            ?: routeSnapshot.localSendPort.takeIf { it in 1..65535 }
            ?: peer.port
        if (targetPort !in 1..65535) {
            onFailureMessage("Invalid LocalSend port $targetPort for ${peer.name}")
            return false
        }
        if (!isValidInteropLanOrLoopbackTarget(targetHost, effectivePeerId)) {
            log("Security: refused LocalSend transfer to off-subnet or invalid peer target $targetHost:$targetPort (${peer.id})")
            onFailureMessage("Refused LocalSend transfer to invalid or off-subnet host $targetHost")
            return false
        }

        val outgoingItems = ArrayList<LocalSendOutgoingItem>(itemsToSend.size)
        for (item in itemsToSend) {
            val path = item.localPathOrUri
            if (path != null) {
                val f = File(path)
                if (f.isFile && f.canRead()) {
                    outgoingItems.add(LocalSendOutgoingItem.fromFile(f))
                }
            } else {
                val text = item.textOrUrl?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    outgoingItems.add(LocalSendOutgoingItem.fromText(text))
                }
            }
        }
        if (outgoingItems.isEmpty()) {
            onFailureMessage("No sendable items for LocalSend")
            return false
        }

        val rawTargetPeer = lsRoute ?: LocalSendPeer(
            host = targetHost,
            port = targetPort,
            protocol = if (routeSnapshot.localSendHttps) LocalSendProtocol.HTTPS else LocalSendProtocol.HTTP,
            alias = peer.name,
            fingerprint = routeSnapshot.localSendFingerprint.orEmpty()
        )
        val engine = localSendEngine ?: LocalSendEngine(onLog = { log(it) }, stateDir = stateDir)
        val targetPeer = if (rawTargetPeer.protocol == LocalSendProtocol.HTTPS && rawTargetPeer.fingerprint.isBlank()) {
            val probed = withContext(Dispatchers.IO) {
                runCatching {
                    engine.probePeerInfo(
                        host = rawTargetPeer.host,
                        port = rawTargetPeer.port,
                        protocol = rawTargetPeer.protocol
                    )
                }.getOrNull()
            }
            if (probed == null || !GlideDropProtocolCore.isValidSha256Fingerprint(probed.fingerprint)) {
                onFailureMessage("Could not verify LocalSend peer TLS fingerprint")
                return false
            }
            rawTargetPeer.copy(fingerprint = probed.fingerprint)
        } else {
            rawTargetPeer
        }
        val senderInfo = engine.currentDeviceInfo() ?: LocalSendDeviceInfo(
            alias = deviceName,
            deviceModel = detectPlatformName(),
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = serviceId,
            port = LocalSendConstants.DEFAULT_PORT,
            protocol = targetPeer.protocol
        )

        var currentPin: String? = null
        var attempts = 0
        while (attempts < 5) {
            attempts++
            val startNs = System.nanoTime()
            var lastEmitNs = 0L
            val result = withContext(Dispatchers.IO) {
                engine.sendToPeer(
                    peer = targetPeer,
                    items = outgoingItems,
                    senderInfo = senderInfo,
                    pin = currentPin,
                    isCancelled = { cancelRequested.get() },
                    onProgress = { prog ->
                        val nowNs = System.nanoTime()
                        val total = prog.sessionTotalBytes.coerceAtLeast(1L)
                        val done = prog.sessionBytesTransferred.coerceIn(0L, total)
                        if (lastEmitNs == 0L || nowNs - lastEmitNs >= PROGRESS_EMIT_INTERVAL_NS || done >= total) {
                            lastEmitNs = nowNs
                            val elapsedSec = ((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                            val speed = (done / elapsedSec).toLong()
                            val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
                            val eta = if (speed > 0L && total > done) (total - done) / speed else 0L
                            _transferProgress.value = TransferProgress(
                                label = prog.fileName.ifBlank { firstLabel },
                                percent = pct,
                                doneBytes = done,
                                totalBytes = total,
                                speedBytesPerSec = speed,
                                etaSeconds = eta,
                                fileCount = prog.totalFiles.coerceAtLeast(1),
                                isSending = true,
                                isConnecting = false,
                                phase = "Sending via LocalSend",
                                peerName = peer.name
                            )
                        }
                    }
                )
            }

            when (result) {
                is LocalSendSendResult.Success -> return true
                is LocalSendSendResult.Cancelled -> {
                    onFailureMessage(result.reason)
                    return false
                }
                is LocalSendSendResult.Declined -> {
                    onFailureMessage("${peer.name} declined the LocalSend transfer")
                    return false
                }
                is LocalSendSendResult.Busy -> {
                    onFailureMessage("${peer.name} is busy with another transfer")
                    return false
                }
                is LocalSendSendResult.PinRequired -> {
                    if (cancelRequested.get() || attempts >= 5) {
                        onFailureMessage(result.message)
                        return false
                    }
                    _transferProgress.value = _transferProgress.value?.copy(
                        isConnecting = true,
                        phase = "PIN required by ${peer.name}\u2026"
                    )
                    val deferred = CompletableDeferred<String?>()
                    pendingLocalSendPinRef.getAndSet(deferred)?.complete(null)
                    val promptHost = peer.name.ifBlank { targetHost }
                    _localSendPinRequiredHostFlow.value = promptHost
                    val submitted = try {
                        withTimeoutOrNull(120_000L) { deferred.await() }
                    } finally {
                        pendingLocalSendPinRef.compareAndSet(deferred, null)
                        if (_localSendPinRequiredHostFlow.value == promptHost) {
                            _localSendPinRequiredHostFlow.value = null
                        }
                    }
                    if (submitted.isNullOrBlank() || cancelRequested.get()) {
                        onFailureMessage("LocalSend PIN required")
                        return false
                    }
                    currentPin = submitted
                    _transferProgress.value = _transferProgress.value?.copy(
                        isConnecting = true,
                        phase = "Retrying LocalSend with PIN\u2026"
                    )
                }
                is LocalSendSendResult.Failed -> {
                    onFailureMessage(result.message)
                    return false
                }
            }
        }
        onFailureMessage("LocalSend PIN verification failed")
        return false
    }

    private fun performQuickShareUploadToPeer(
        peer: GlideDropPeer,
        itemsToSend: List<SharedStagedItem>,
        totalBytes: Long,
        firstLabel: String,
        onFailureMessage: (String) -> Unit
    ): Boolean {
        if (itemsToSend.any { it.isFolder }) {
            onFailureMessage("Nested folders are unsupported by Quick Share")
            return false
        }
        val routeSnapshot = buildRouteSnapshotForPeer(peer, totalBytes)
        val matchedQsId = matchedInteropByNativeId[peer.id]?.quickSharePeerId
        val qsRoute = quickSharePeersById[peer.id]
            ?: matchedQsId?.let { quickSharePeersById[it] }
        val effectivePeerId = matchedQsId ?: peer.id
        val targetHost = qsRoute?.host ?: routeSnapshot.lanHost?.takeIf { it.isNotBlank() } ?: peer.host
        val targetPort = qsRoute?.port
            ?: routeSnapshot.quickSharePort.takeIf { it in 1..65535 }
            ?: peer.port
        if (targetPort !in 1..65535) {
            onFailureMessage("Invalid Quick Share port $targetPort for ${peer.name}")
            return false
        }
        if (!isValidInteropLanOrLoopbackTarget(targetHost, effectivePeerId)) {
            log("Security: refused Quick Share transfer to off-subnet or invalid peer target $targetHost:$targetPort (${peer.id})")
            onFailureMessage("Refused Quick Share transfer to invalid or off-subnet host $targetHost")
            return false
        }

        val files = ArrayList<QuickShareEngine.OutgoingFileItem>()
        val texts = ArrayList<QuickShareEngine.OutgoingTextItem>()
        for (item in itemsToSend) {
            val path = item.localPathOrUri
            if (path != null) {
                val f = File(path)
                if (f.isFile && f.canRead()) {
                    files.add(QuickShareEngine.OutgoingFileItem(file = f))
                }
            } else {
                val text = item.textOrUrl?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    texts.add(QuickShareEngine.OutgoingTextItem(text = text))
                }
            }
        }
        if (files.isEmpty() && texts.isEmpty()) {
            onFailureMessage("No sendable items for Quick Share")
            return false
        }

        val startNs = System.nanoTime()
        var lastEmitNs = 0L
        val totalFileCount = (files.size + texts.size).coerceAtLeast(1)
        val activePinRef = AtomicReference<String?>(null)
        val result = QuickShareEngine.send(
            host = targetHost,
            port = targetPort,
            senderName = deviceName,
            files = files,
            texts = texts,
            cancelSignal = cancelRequested,
            listener = object : QuickShareEngine.ClientListener {
                override fun onPinReady(pinCode: String) {
                    val cleanPin = pinCode.trim().takeIf { it.isNotEmpty() }
                    activePinRef.set(cleanPin)
                    _transferProgress.value = _transferProgress.value?.copy(
                        isConnecting = true,
                        phase = "Waiting for ${peer.name} to accept\u2026",
                        verificationCode = cleanPin,
                        verificationHint = if (cleanPin != null) {
                            "Verify this 4-digit PIN matches ${peer.name}"
                        } else {
                            null
                        }
                    )
                }

                override fun onProgress(progress: QuickShareEngine.TransferProgress) {
                    val nowNs = System.nanoTime()
                    val total = progress.totalBytes.coerceAtLeast(1L)
                    val done = progress.bytesTransferred.coerceIn(0L, total)
                    val pin = progress.pinCode?.takeIf { it.isNotBlank() } ?: activePinRef.get()
                    if (lastEmitNs == 0L || nowNs - lastEmitNs >= PROGRESS_EMIT_INTERVAL_NS || done >= total) {
                        lastEmitNs = nowNs
                        val elapsedSec = ((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                        val speed = (done / elapsedSec).toLong()
                        val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
                        val eta = if (speed > 0L && total > done) (total - done) / speed else 0L
                        _transferProgress.value = TransferProgress(
                            label = progress.currentItemName.ifBlank { firstLabel },
                            percent = pct,
                            doneBytes = done,
                            totalBytes = total,
                            speedBytesPerSec = speed,
                            etaSeconds = eta,
                            fileCount = totalFileCount,
                            isSending = true,
                            isConnecting = false,
                            phase = "Sending via Quick Share",
                            peerName = peer.name,
                            verificationCode = pin,
                            verificationHint = if (!pin.isNullOrBlank()) {
                                "Verify this 4-digit PIN matches ${peer.name}"
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        )

        return when (result.status) {
            QuickShareEngine.TransferStatus.COMPLETED -> true
            QuickShareEngine.TransferStatus.DECLINED -> {
                onFailureMessage("${peer.name} declined the Quick Share transfer")
                false
            }
            QuickShareEngine.TransferStatus.CANCELLED -> {
                onFailureMessage("Quick Share transfer cancelled")
                false
            }
            QuickShareEngine.TransferStatus.FAILED -> {
                onFailureMessage(result.errorMessage ?: "Quick Share transfer failed")
                false
            }
        }
    }

    private suspend fun performHttpsUploadToPeer(
        peer: GlideDropPeer,
        itemsToSend: List<SharedStagedItem>,
        totalBytes: Long,
        firstLabel: String,
        protocol: TransferProtocol? = null
    ): Boolean {
        val (urlItems, rawEntries) = collectStagedOutgoingEntries(itemsToSend)
        val prepared = GlideDropProtocolCore.prepareOutgoingFiles(rawEntries)
        val routeSnapshot = buildRouteSnapshotForPeer(peer, totalBytes)
        val isUsbMode = protocol == TransferProtocol.USB_CABLE
        val isLanOnlyMode = protocol == TransferProtocol.SAME_WIFI_LAN

        var forwardGuard: UsbTransportBridge.AdbForwardGuard? = null
        try {
            val targetHost: String
            val targetPort: Int
            if (isUsbMode) {
                val directUsbHost = routeSnapshot.usbHost?.takeIf { it.isNotBlank() && it != "127.0.0.1" }
                val directUsbPort = routeSnapshot.usbPort.takeIf { it in 1..65535 }
                if (directUsbHost != null && directUsbPort != null) {
                    targetHost = directUsbHost
                    targetPort = directUsbPort
                } else {
                    val serial = routeSnapshot.usbSerial
                        ?: throw IOException("No ready USB ADB device or USB network link for ${peer.name}")
                    val guard = UsbTransportBridge.setupAdbForward(
                        serial = serial,
                        remotePort = UsbTransportBridge.USB_LOOPBACK_MTLS_PORT,
                        localPort = 0
                    )
                    forwardGuard = guard
                    targetHost = "127.0.0.1"
                    targetPort = guard.localPort
                }
            } else {
                targetHost = routeSnapshot.lanHost?.takeIf { it.isNotBlank() } ?: peer.host
                targetPort = routeSnapshot.lanPort.takeIf { it in 1..65535 } ?: peer.port
            }

            if (targetPort !in 1..65535) {
                throw IOException("Invalid target port $targetPort for ${peer.name}")
            }
            val allowDirectLoopback = protocol == null && directLoopbackPeerIds.contains(peer.id)
            if (!isValidHttpsTransferTarget(
                    targetHost = targetHost,
                    isUsbMode = isUsbMode,
                    hasActiveUsbLoopbackForward = forwardGuard != null,
                    allowDirectLoopbackTest = allowDirectLoopback
                )
            ) {
                log("Security: refused transfer to off-subnet or invalid peer target $targetHost:$targetPort (${peer.id})")
                throw IOException("Refused transfer to invalid or off-subnet host $targetHost")
            }

            val pinnedFp = (routeSnapshot.tlsFingerprint
                ?: peerTlsFingerprints[peer.id]
                ?: peerTlsFingerprints[targetHost]
                ?: peerTlsFingerprints[peer.host])
                ?.takeIf { GlideDropProtocolCore.isValidSha256Fingerprint(it) }
                ?: throw IOException("Missing verified TLS fingerprint for ${peer.name}")
            val normPinnedFp = GlideDropProtocolCore.normalizeTlsFingerprint(pinnedFp)
            val sslCtx = sslContextCache.getOrPut(normPinnedFp) {
                if (sslContextCache.size >= MAX_SSL_CTX_CACHE) sslContextCache.clear()
                val ks = ensureIdentityKeyStore()
                val kms = withKeystorePassword { pass ->
                    GlideDropProtocolCore.buildSingleAliasIdentityKeyManagers(ks, "glidedrop", pass)
                }
                GlideDropProtocolCore.buildPinnedClientSslContext(normPinnedFp, kms, random)
            }

            if (!isUsbMode) {
                // Ensure the target receiver's discovery fingerprint table has our latest beacon before mTLS handshake
                runCatching { sendDiscoveryBeaconTo(InetAddress.getByName(targetHost)) }
            }

            val allLocalReadable = NativeCoreBridge.isNativeLoaded &&
                (isLanOnlyMode || isUsbMode || allowDirectLoopback) &&
                urlItems.isEmpty() &&
                prepared.entries.isNotEmpty() &&
                prepared.entries.all { entry ->
                    entry.isDirectory || run {
                        val f = File(entry.sourceUriOrPath)
                        f.isFile && f.canRead() && f.length() == entry.size
                    }
                }
            if (allLocalReadable) {
                val ks = ensureIdentityKeyStore()
                val certDer = (ks.getCertificate("glidedrop") as? X509Certificate)?.encoded
                val keyDer = withKeystorePassword { pass ->
                    (ks.getKey("glidedrop", pass) as? java.security.PrivateKey)?.encoded
                }
                if (certDer != null && keyDer != null) {
                    return performNativeCoreMtlsSend(
                        targetHost = targetHost,
                        targetPort = targetPort,
                        pinnedFp = normPinnedFp,
                        peerName = peer.name,
                        firstLabel = firstLabel,
                        prepared = prepared,
                        certDer = certDer,
                        keyDer = keyDer
                    )
                }
            }

            val tlsSocket = connectPinnedMtlsSocket(targetHost, targetPort, sslCtx, attempts = 3)
            var closeLanEarly = false
            try {
                activeTransferSockets.add(tlsSocket)
                val inp = BufferedInputStream(tlsSocket.inputStream, CONTROL_STREAM_BUFFER_BYTES)
                val out = BufferedOutputStream(tlsSocket.outputStream, CONTROL_STREAM_BUFFER_BYTES)

                // 1. /Discover
                val discoverBody = GlideDropCodec.encodeBplist(mapOf("SenderComputerName" to deviceName))
                writeHttpRequest(out, "POST", "/Discover", targetHost, discoverBody)
                val (discStatus, discBytes) = readHttpResponseWithBody(inp)
                if (discStatus != 200) return false
                val discDict = runCatching { GlideDropCodec.decodeBplistDict(discBytes) }.getOrDefault(emptyMap())
                val uploadFileBytes = prepared.entries.sumOf { it.size }
                val canOfferWifiDirect = !isUsbMode &&
                    !isLanOnlyMode &&
                    uploadFileBytes >= P2P_UPGRADE_MIN_BYTES &&
                    !cancelRequested.get() &&
                    WindowsWifiDirectManager.shouldOfferWifiDirectUpgrade()

                // Optional 5 GHz Direct Upgrade (Windows -> Android Wi-Fi Direct GO)
                if (canOfferWifiDirect && discDict["SupportsP2pUpgrade"] == true) {
                    writeHttpRequest(out, "POST", "/P2pUpgrade", targetHost, ByteArray(0))
                    val (upgCode, upgBytes) = readHttpResponseWithBody(inp)
                    if (upgCode == 200) {
                        val upgDict = runCatching { GlideDropCodec.decodeBplistDict(upgBytes) }.getOrDefault(emptyMap())
                        val p2pSsid = (upgDict["P2pSsid"] as? String).orEmpty()
                        val p2pPass = (upgDict["P2pPassphrase"] as? String).orEmpty()
                        val p2pHost = (upgDict["P2pHost"] as? String).orEmpty()
                        val p2pPort = (upgDict["P2pPort"] as? Number)?.toInt() ?: 0
                        if (WindowsWifiDirectManager.isSafePrintableCredential(p2pSsid, 1, 64) &&
                            WindowsWifiDirectManager.isSafePrintableCredential(p2pPass, 8, 63) &&
                            WindowsWifiDirectManager.parseRfc1918Ipv4(p2pHost) != null &&
                            p2pPort in 1..65535
                        ) {
                            _transferProgress.value = _transferProgress.value?.copy(phase = "Joining 5GHz Wi-Fi Direct…")
                            val joined = WindowsWifiDirectManager.joinDirectAp(stateDir, p2pSsid, p2pPass, p2pHost)
                            if (joined != null) {
                                log("Joined Android 5GHz Wi-Fi Direct at ${joined.localIp} -> $p2pHost:$p2pPort")
                                closeLanEarly = true
                                activeTransferSockets.remove(tlsSocket)
                                runCatching { tlsSocket.close() }
                                try {
                                    val directTls = connectPinnedMtlsSocket(p2pHost, p2pPort, sslCtx, attempts = 3)
                                    return directTls.use { dtls ->
                                        activeTransferSockets.add(dtls)
                                        try {
                                            val dinp = BufferedInputStream(dtls.inputStream, CONTROL_STREAM_BUFFER_BYTES)
                                            val dout = BufferedOutputStream(dtls.outputStream, CONTROL_STREAM_BUFFER_BYTES)
                                            writeHttpRequest(dout, "POST", "/Discover", p2pHost, discoverBody)
                                            if (readHttpStatusCode(dinp) != 200) return false
                                            sendAskAndUploadOnSocket(dtls, dinp, dout, p2pHost, peer.name, firstLabel, prepared, urlItems)
                                        } finally {
                                            activeTransferSockets.remove(dtls)
                                        }
                                    }
                                } finally {
                                    WindowsWifiDirectManager.restoreWifiAfterJoin(joined)
                                }
                            } else {
                                log("5GHz Wi-Fi Direct join unavailable; continuing over LAN")
                            }
                        }
                    }
                }

                // Optional 5 GHz Direct Upgrade (Windows -> Mac via Windows Mobile Hotspot SoftAP)
                if (canOfferWifiDirect && discDict["SupportsHotspotJoin"] == true) {
                    _transferProgress.value = _transferProgress.value?.copy(phase = "Starting 5GHz direct hotspot…")
                    val softAp = WindowsWifiDirectManager.startSoftAp()
                    if (softAp != null) {
                        var keepSoftApForDirectSend = false
                        try {
                            val joinReq = GlideDropCodec.encodeBplist(
                                mapOf(
                                    "Ssid" to softAp.ssid,
                                    "Passphrase" to softAp.passphrase,
                                    "GatewayIp" to softAp.hostIp
                                )
                            )
                            writeHttpRequest(out, "POST", "/P2pJoinHotspot", targetHost, joinReq)
                            val (joinCode, joinBytes) = readHttpResponseWithBody(inp)
                            val joinDict = if (joinCode == 200) {
                                runCatching { GlideDropCodec.decodeBplistDict(joinBytes) }.getOrDefault(emptyMap())
                            } else {
                                emptyMap()
                            }
                            if (joinCode == 200 && joinDict["Joining"] == true) {
                                val fallbackPort = (joinDict["MacRxPort"] as? Number)?.toInt() ?: targetPort
                                _transferProgress.value = _transferProgress.value?.copy(
                                    phase = "Waiting for ${peer.name} on 5GHz direct link…"
                                )
                                val deadline = System.currentTimeMillis() + 15_000L
                                var macHotspotPeer: GlideDropPeer? = null
                                while (System.currentTimeMillis() < deadline && !cancelRequested.get()) {
                                    val cand = discoveredPeers.values.firstOrNull { p ->
                                        val pFp = peerTlsFingerprints[p.id] ?: peerTlsFingerprints[p.host]
                                        pFp.equals(normPinnedFp, ignoreCase = true) &&
                                            WindowsWifiDirectManager.isPrivateIpv4InSubnet24(p.host, softAp.hostIp)
                                    }
                                    if (cand != null) {
                                        macHotspotPeer = cand
                                        break
                                    }
                                    delay(200L)
                                }
                                if (macHotspotPeer != null) {
                                    val hotspotPort = macHotspotPeer.port.takeIf { it in 1..65535 } ?: fallbackPort
                                    log("Peer ${peer.name} joined 5GHz hotspot (${softAp.band}) at ${macHotspotPeer.host}:$hotspotPort")
                                    closeLanEarly = true
                                    activeTransferSockets.remove(tlsSocket)
                                    runCatching { tlsSocket.close() }
                                    keepSoftApForDirectSend = true
                                    val directTls = connectPinnedMtlsSocket(macHotspotPeer.host, hotspotPort, sslCtx, attempts = 3)
                                    return directTls.use { dtls ->
                                        activeTransferSockets.add(dtls)
                                        try {
                                            val dinp = BufferedInputStream(dtls.inputStream, CONTROL_STREAM_BUFFER_BYTES)
                                            val dout = BufferedOutputStream(dtls.outputStream, CONTROL_STREAM_BUFFER_BYTES)
                                            writeHttpRequest(dout, "POST", "/Discover", macHotspotPeer.host, discoverBody)
                                            if (readHttpStatusCode(dinp) != 200) return false
                                            sendAskAndUploadOnSocket(dtls, dinp, dout, macHotspotPeer.host, peer.name, firstLabel, prepared, urlItems)
                                        } finally {
                                            activeTransferSockets.remove(dtls)
                                        }
                                    }
                                } else {
                                    log("${peer.name} did not join SoftAP within 15s; continuing over LAN")
                                }
                            }
                        } finally {
                            WindowsWifiDirectManager.stopSoftAp(softAp)
                            if (!keepSoftApForDirectSend) {
                                log("Stopped temporary SoftAP after LAN fallback")
                            }
                        }
                    }
                }

                return sendAskAndUploadOnSocket(tlsSocket, inp, out, targetHost, peer.name, firstLabel, prepared, urlItems)
            } finally {
                activeTransferSockets.remove(tlsSocket)
                if (!closeLanEarly) {
                    runCatching { tlsSocket.close() }
                }
            }
        } finally {
            runCatching { forwardGuard?.close() }
        }
    }

    private suspend fun connectPinnedMtlsSocket(
        host: String,
        port: Int,
        sslCtx: SSLContext,
        attempts: Int = 3
    ): SSLSocket {
        var lastConnErr: Exception? = null
        for (attempt in 1..attempts) {
            if (cancelRequested.get()) throw IOException("Transfer cancelled by user")
            val rawSock = Socket()
            var candidate: SSLSocket? = null
            try {
                configureHighThroughputSocketLadder(rawSock, soTimeoutMs = 60_000)
                rawSock.connect(InetSocketAddress(host, port), 6_000)
                val tls = sslCtx.socketFactory.createSocket(rawSock, host, port, true) as SSLSocket
                candidate = tls
                configureHighThroughputSocketLadder(tls, soTimeoutMs = 60_000)
                GlideDropProtocolCore.configureHighThroughputTls(tls)
                tls.startHandshake()
                return tls
            } catch (e: Exception) {
                runCatching { candidate?.close() }
                runCatching { rawSock.close() }
                lastConnErr = e
                if (attempt < attempts && !cancelRequested.get()) {
                    delay(250L * attempt)
                }
            }
        }
        throw (lastConnErr ?: IOException("Unable to connect to $host:$port"))
    }

    private fun buildProgressTrackingInputStream(
        bodyStream: InputStream,
        firstLabel: String,
        totalBytes: Long,
        fileCount: Int,
        peerName: String
    ): InputStream {
        val startNs = System.nanoTime()
        var receivedSoFar = 0L
        var lastProgressEmitNs = 0L

        _transferProgress.value = TransferProgress(
            label = firstLabel,
            percent = 0,
            doneBytes = 0L,
            totalBytes = totalBytes,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            fileCount = fileCount,
            isSending = false,
            isConnecting = false,
            phase = "Receiving from $peerName",
            peerName = peerName
        )

        return object : InputStream() {
            private var bytesSinceTimeCheck = 0L

            override fun read(): Int {
                if (cancelRequested.get()) throw IOException("Transfer cancelled by user")
                val b = bodyStream.read()
                if (b >= 0) onBytes(1)
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (cancelRequested.get()) throw IOException("Transfer cancelled by user")
                val n = bodyStream.read(b, off, len)
                if (n > 0) onBytes(n)
                return n
            }

            private fun onBytes(n: Int) {
                if (cancelRequested.get()) throw IOException("Transfer cancelled by user")
                receivedSoFar += n
                bytesSinceTimeCheck += n
                if (bytesSinceTimeCheck < 262_144L && (totalBytes <= 0L || receivedSoFar < totalBytes)) {
                    return
                }
                bytesSinceTimeCheck = 0L
                val nowNs = System.nanoTime()
                if (nowNs - lastProgressEmitNs >= PROGRESS_EMIT_INTERVAL_NS ||
                    (totalBytes > 0L && receivedSoFar >= totalBytes)
                ) {
                    lastProgressEmitNs = nowNs
                    val elapsedSec = ((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                    val speed = (receivedSoFar / elapsedSec).toLong()
                    val pct = if (totalBytes > 0L) {
                        ((receivedSoFar * 100L) / totalBytes).toInt().coerceIn(0, 99)
                    } else {
                        50
                    }
                    val eta = if (speed > 0L && totalBytes > receivedSoFar) {
                        (totalBytes - receivedSoFar) / speed
                    } else {
                        0L
                    }
                    _transferProgress.value = TransferProgress(
                        label = firstLabel,
                        percent = pct,
                        doneBytes = receivedSoFar,
                        totalBytes = totalBytes,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        fileCount = fileCount,
                        isSending = false,
                        isConnecting = false,
                        phase = "Receiving files",
                        peerName = peerName
                    )
                }
            }
        }
    }

    private suspend fun executeP2pPullFromAndroid(
        lanHost: String,
        pinnedPeerFp: String,
        senderName: String,
        approvedFiles: List<GlideDropCodec.ApprovedFile>,
        totalBytes: Long,
        p2pSsid: String,
        p2pPass: String,
        p2pHost: String,
        p2pPort: Int,
        p2pToken: String
    ) {
        val normPinnedFp = GlideDropProtocolCore.normalizeTlsFingerprint(pinnedPeerFp)
        val firstLabel = GlideDropProtocolCore.summarizeManifestForDisplay(approvedFiles, maxLabels = 2).firstOrNull()
            ?: approvedFiles.firstOrNull()?.name
            ?: "Incoming transfer"
        _transferProgress.value = TransferProgress(
            label = firstLabel,
            percent = 0,
            doneBytes = 0L,
            totalBytes = totalBytes,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            fileCount = approvedFiles.sumOf {
                when {
                    it.isTreeRoot -> (it.treeFileCount ?: 1L).toInt()
                    it.isDirectory -> 0
                    else -> 1
                }
            }.coerceAtLeast(1),
            isSending = false,
            isConnecting = true,
            phase = "Joining 5GHz Wi-Fi Direct…",
            peerName = senderName
        )
        var joined: WindowsWifiDirectManager.JoinedWifiSession? = null
        try {
            joined = WindowsWifiDirectManager.joinDirectAp(stateDir, p2pSsid, p2pPass, p2pHost)
            val targetHost = if (joined != null) {
                log("Joined Android 5GHz Wi-Fi Direct (${joined.localIp}) — pulling from $p2pHost:$p2pPort")
                p2pHost
            } else {
                log("5GHz Wi-Fi Direct join unavailable; pulling over LAN ($lanHost:$p2pPort)")
                lanHost
            }
            val sslCtx = sslContextCache.getOrPut(normPinnedFp) {
                if (sslContextCache.size >= MAX_SSL_CTX_CACHE) sslContextCache.clear()
                val ks = ensureIdentityKeyStore()
                val kms = withKeystorePassword { pass ->
                    GlideDropProtocolCore.buildSingleAliasIdentityKeyManagers(ks, "glidedrop", pass)
                }
                GlideDropProtocolCore.buildPinnedClientSslContext(normPinnedFp, kms, random)
            }
            val tlsSocket = connectPinnedMtlsSocket(targetHost, p2pPort, sslCtx, attempts = 4)
            tlsSocket.use { tls ->
                activeTransferSockets.add(tls)
                try {
                    val inp = BufferedInputStream(tls.inputStream, UPLOAD_STREAM_BUFFER_BYTES)
                    val out = BufferedOutputStream(tls.outputStream, CONTROL_STREAM_BUFFER_BYTES)
                    writeHttpRequest(
                        out = out,
                        method = "POST",
                        path = "/P2pPull",
                        host = targetHost,
                        body = ByteArray(0),
                        extraHeaders = mapOf("X-GlideDrop-Token" to p2pToken)
                    )
                    val statusLine = GlideDropProtocolCore.readHttpLineBounded(inp) ?: throw IOException("EOF on /P2pPull")
                    val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
                    val respHeaders = LinkedHashMap<String, String>()
                    var hdrLines = 0
                    var hdrBytes = statusLine.length + 2
                    while (true) {
                        val h = GlideDropProtocolCore.readHttpLineBounded(inp) ?: break
                        if (h.isEmpty()) break
                        hdrLines++
                        hdrBytes += h.length + 2
                        if (hdrLines > GlideDropProtocolCore.MAX_HTTP_HEADER_LINES ||
                            hdrBytes > GlideDropProtocolCore.MAX_HTTP_HEADER_BYTES
                        ) {
                            throw GlideDropProtocolCore.HttpFramingException(431, "Request Header Fields Too Large", "Headers too large")
                        }
                        val c = h.indexOf(':')
                        if (c > 0) respHeaders[h.substring(0, c).trim().lowercase(Locale.US)] = h.substring(c + 1).trim()
                    }
                    if (code != 200) throw IOException("/P2pPull rejected with HTTP $code")
                    val bodyStream = GlideDropProtocolCore.openHttpBodyStream(inp, respHeaders)
                    val totalFromHdr = respHeaders["totalbytes"]?.toLongOrNull() ?: totalBytes
                    val progressInput = buildProgressTrackingInputStream(
                        bodyStream = bodyStream,
                        firstLabel = firstLabel,
                        totalBytes = totalFromHdr,
                        fileCount = approvedFiles.size.coerceAtLeast(1),
                        peerName = senderName
                    )
                    downloadsDir.mkdirs()
                    val savedFiles = GlideDropCodec.extractDvzipCpio(
                        rawIn = progressInput,
                        destDir = downloadsDir,
                        approvedFiles = approvedFiles
                    )
                    val rxItems = buildDesktopReceivedHistoryItems(savedFiles, downloadsDir, senderName)
                    recordHistoryItems(rxItems)
                    writeHttpRequest(out, "POST", "/P2pPullAck", targetHost, ByteArray(0))
                    readHttpStatusCode(inp)
                    log("Received ${savedFiles.size} file(s) via P2P pull into ${downloadsDir.absolutePath}")
                } finally {
                    activeTransferSockets.remove(tls)
                }
            }
        } catch (t: Throwable) {
            log("P2P pull receive failed: ${t.message}")
        } finally {
            joined?.let { runCatching { WindowsWifiDirectManager.restoreWifiAfterJoin(it) } }
            _transferProgress.value = null
            refreshStorage()
        }
    }

    private fun sendAskAndUploadOnSocket(
        tls: SSLSocket,
        inp: BufferedInputStream,
        out: BufferedOutputStream,
        targetHost: String,
        peerName: String,
        firstLabel: String,
        prepared: GlideDropProtocolCore.PreparedOutgoingFiles,
        urlItems: List<String>
    ): Boolean {
        _transferProgress.value = _transferProgress.value?.copy(
            phase = "Waiting for $peerName to accept\u2026"
        )
        runCatching { tls.soTimeout = 75_000 }
        val askMap = LinkedHashMap<String, Any>(
            mapOf(
                "SenderComputerName" to deviceName,
                "SenderModelName" to detectPlatformName(),
                "SenderID" to serviceId,
                "BundleID" to "io.github.jakharamit44.glidedrop",
                "Items" to urlItems,
                "Files" to prepared.metadata
            )
        )
        TransferResumeBitmap.askResumeFields(serviceId, prepared, urlItems)?.let { askMap.putAll(it) }
        val askBody = GlideDropCodec.encodeBplist(askMap)
        writeHttpRequest(out, "POST", "/Ask", targetHost, askBody)
        val (askCode, askRespBody) = readHttpResponseWithBody(inp)
        if (askCode != 200) return false
        runCatching { tls.soTimeout = 60_000 }

        if (prepared.entries.isEmpty()) {
            return true
        }

        val negotiatedResume = if (urlItems.isEmpty() &&
            prepared.entries.size == 1 &&
            !prepared.entries[0].isDirectory &&
            prepared.entries[0].size >= TransferResumeBitmap.RESUME_MIN_FILE_BYTES
        ) {
            val askRespDict = runCatching { GlideDropCodec.decodeBplistDict(askRespBody) }.getOrDefault(emptyMap())
            TransferResumeBitmap.parseNegotiatedResumeBitmap(askRespDict, prepared.entries[0].size)
        } else {
            null
        }

        val uploadFileBytes = prepared.entries.sumOf { it.size }.coerceAtLeast(1L)
        val uploadContentType = if (negotiatedResume != null) {
            TransferResumeBitmap.RESUME_CONTENT_TYPE
        } else {
            "application/x-dvzip"
        }
        val wireTotalBytes = negotiatedResume?.remainingWireBytes() ?: uploadFileBytes
        val upHdr = buildString {
            append("POST /Upload HTTP/1.1\r\n")
            append("Host: $targetHost\r\n")
            append("Content-Type: $uploadContentType\r\n")
            append("TotalBytes: $wireTotalBytes\r\n")
            append("Transfer-Encoding: chunked\r\n")
            append("Connection: keep-alive\r\n\r\n")
        }
        val directOut = tls.outputStream
        directOut.write(upHdr.toByteArray(StandardCharsets.ISO_8859_1))
        directOut.flush()

        val startNs = System.nanoTime()
        var lastProgressEmitNs = 0L
        val initialDone = negotiatedResume?.completedBytes()?.coerceIn(0L, uploadFileBytes) ?: 0L
        val sendPhase = if (initialDone > 0L) "Resuming file" else "Sending files"
        if (negotiatedResume != null) {
            log(
                "Streaming resumable chunks (${negotiatedResume.countSet()}/${negotiatedResume.chunkCount} already synced) to $peerName"
            )
            _transferProgress.value = TransferProgress(
                label = firstLabel,
                percent = ((initialDone * 100L) / uploadFileBytes).toInt().coerceIn(0, 99),
                doneBytes = initialDone,
                totalBytes = uploadFileBytes,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                fileCount = 1,
                isSending = true,
                isConnecting = false,
                phase = sendPhase,
                peerName = peerName
            )
        }

        fun emitSendProgress(cumulative: Long) {
            if (cancelRequested.get()) throw IOException("Transfer cancelled by user")
            val nowNs = System.nanoTime()
            if (nowNs - lastProgressEmitNs >= PROGRESS_EMIT_INTERVAL_NS || cumulative >= uploadFileBytes) {
                lastProgressEmitNs = nowNs
                val newlySent = (cumulative - initialDone).coerceAtLeast(0L)
                val elapsedSec = ((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                val speed = (newlySent / elapsedSec).toLong()
                val pct = ((cumulative * 100L) / uploadFileBytes).toInt().coerceIn(0, 99)
                val eta = if (speed > 0L && uploadFileBytes > cumulative) (uploadFileBytes - cumulative) / speed else 0L
                _transferProgress.value = TransferProgress(
                    label = firstLabel,
                    percent = pct,
                    doneBytes = cumulative.coerceIn(0L, uploadFileBytes),
                    totalBytes = uploadFileBytes,
                    speedBytesPerSec = speed,
                    etaSeconds = eta,
                    fileCount = prepared.entries.size,
                    isSending = true,
                    isConnecting = false,
                    phase = sendPhase,
                    peerName = peerName
                )
            }
        }

        GlideDropProtocolCore.createChunkedHttpOutputStream(
            rawOut = directOut,
            chunkCap = GlideDropProtocolCore.DEFAULT_HTTP_CHUNK_CAP_BYTES,
            flushThreshold = GlideDropProtocolCore.DEFAULT_HTTP_FLUSH_THRESHOLD_BYTES,
            checkCancelled = { cancelRequested.get() }
        ).use { chunkedOut ->
            if (negotiatedResume != null) {
                var cumulative = initialDone
                TransferResumeBitmap.writeMissingResumeChunks(
                    entry = prepared.entries[0],
                    bitmap = negotiatedResume,
                    out = chunkedOut,
                    checkCancelled = { cancelRequested.get() },
                    onChunkSent = { chunkBytes ->
                        cumulative += chunkBytes.toLong()
                        emitSendProgress(cumulative)
                    }
                )
            } else {
                GlideDropCodec.writeDvzipCpio(prepared.entries, chunkedOut) { cumulative ->
                    emitSendProgress(cumulative)
                }
            }
        }
        runCatching { tls.soTimeout = 120_000 }
        _transferProgress.value = _transferProgress.value?.copy(
            percent = 99,
            doneBytes = uploadFileBytes,
            phase = "Finalizing transfer on $peerName\u2026"
        )
        return readHttpStatusCode(inp) == 200
    }

    private fun performNativeCoreMtlsSend(
        targetHost: String,
        targetPort: Int,
        pinnedFp: String,
        peerName: String,
        firstLabel: String,
        prepared: GlideDropProtocolCore.PreparedOutgoingFiles,
        certDer: ByteArray,
        keyDer: ByteArray
    ): Boolean {
        fun esc(s: String): String = buildString(s.length) {
            for (ch in s) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) append("\\u%04x".format(Locale.US, ch.code)) else append(ch)
                }
            }
        }
        fun jsonStr(json: String, key: String): String? {
            val m = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""").find(json) ?: return null
            val raw = m.groupValues[1]
            return buildString(raw.length) {
                var i = 0
                while (i < raw.length) {
                    val c = raw[i]
                    if (c == '\\' && i + 1 < raw.length) {
                        val n = raw[i + 1]
                        when (n) {
                            '"' -> append('"')
                            '\\' -> append('\\')
                            '/' -> append('/')
                            'b' -> append('\b')
                            'f' -> append('\u000C')
                            'n' -> append('\n')
                            'r' -> append('\r')
                            't' -> append('\t')
                            'u' -> if (i + 5 < raw.length) {
                                raw.substring(i + 2, i + 6).toIntOrNull(16)?.let { append(it.toChar()) }
                                i += 4
                            }
                            else -> append(n)
                        }
                        i += 2
                    } else {
                        append(c)
                        i++
                    }
                }
            }
        }
        fun jsonLong(json: String, key: String): Long? =
            Regex(""""${Regex.escape(key)}"\s*:\s*(-?\d+)""").find(json)?.groupValues?.get(1)?.toLongOrNull()
        fun jsonBool(json: String, key: String): Boolean? =
            Regex(""""${Regex.escape(key)}"\s*:\s*(true|false)""").find(json)?.groupValues?.get(1)?.toBooleanStrictOrNull()

        val filesJson = buildString {
            append('[')
            prepared.entries.forEachIndexed { idx, entry ->
                if (idx > 0) append(',')
                append('{')
                if (!entry.isDirectory) {
                    append("\"path\":\"")
                    append(esc(File(entry.sourceUriOrPath).absolutePath))
                    append("\",")
                }
                append("\"relPath\":\"")
                append(esc(entry.relativePath ?: entry.name))
                append("\",\"size\":")
                append(entry.size)
                append(",\"isDir\":")
                append(entry.isDirectory)
                append(",\"mtimeSecs\":")
                append(entry.mtimeSec)
                append('}')
            }
            append(']')
        }
        val cfgJson = buildString {
            append('{')
            append("\"host\":\"").append(esc(targetHost)).append("\",")
            append("\"port\":").append(targetPort).append(',')
            append("\"pinnedFp\":\"").append(esc(pinnedFp)).append("\",")
            append("\"senderName\":\"").append(esc(deviceName)).append("\",")
            append("\"senderModel\":\"").append(esc(detectPlatformName())).append("\",")
            append("\"senderId\":\"").append(esc(serviceId)).append("\",")
            append("\"peerName\":\"").append(esc(peerName)).append("\",")
            append("\"files\":").append(filesJson)
            append('}')
        }

        val cancelHandle = NativeCoreBridge.nativeCreateCancelToken()
        synchronized(nativeSendCancelLock) {
            activeNativeSendCancelHandle = cancelHandle
            if (cancelRequested.get()) {
                runCatching { NativeCoreBridge.nativeSetCancelToken(cancelHandle) }
            }
        }
        val totalPlanned = prepared.entries.sumOf { it.size }.coerceAtLeast(1L)
        val fileCount = prepared.entries.size.coerceAtLeast(1)
        try {
            val resJson = NativeCoreBridge.nativeCoreMtlsSend(
                configJson = cfgJson,
                clientCertDer = certDer,
                clientKeyPkcs8Der = keyDer,
                cancelHandle = cancelHandle,
                callback = NativeCoreBridge.NativeEventCallback { evJson ->
                    val ev = jsonStr(evJson, "event")
                    val resolvedPeer = jsonStr(evJson, "peerName") ?: peerName
                    when (ev) {
                        "phase" -> {
                            val phase = jsonStr(evJson, "phase") ?: return@NativeEventCallback
                            _transferProgress.value = (_transferProgress.value ?: TransferProgress(
                                label = firstLabel,
                                percent = 0,
                                doneBytes = 0L,
                                totalBytes = totalPlanned,
                                speedBytesPerSec = 0L,
                                etaSeconds = 0L,
                                fileCount = fileCount,
                                isSending = true,
                                isConnecting = true,
                                phase = phase,
                                peerName = resolvedPeer
                            )).copy(phase = phase, peerName = resolvedPeer)
                        }
                        "progress" -> {
                            val done = jsonLong(evJson, "doneBytes") ?: 0L
                            val total = jsonLong(evJson, "totalBytes") ?: totalPlanned
                            val speed = jsonLong(evJson, "speedBps") ?: 0L
                            val eta = jsonLong(evJson, "etaSeconds") ?: 0L
                            val pct = (jsonLong(evJson, "percent") ?: 0L).toInt().coerceIn(0, 100)
                            val phase = jsonStr(evJson, "phase") ?: "Sending files"
                            _transferProgress.value = TransferProgress(
                                label = firstLabel,
                                percent = pct,
                                doneBytes = done,
                                totalBytes = total,
                                speedBytesPerSec = speed,
                                etaSeconds = eta,
                                fileCount = fileCount,
                                isSending = true,
                                isConnecting = false,
                                phase = phase,
                                peerName = resolvedPeer
                            )
                        }
                    }
                }
            )
            val ok = jsonBool(resJson, "ok") == true
            val statusCode = (jsonLong(resJson, "statusCode") ?: 0L).toInt()
            val err = jsonStr(resJson, "error")
            if (ok) return true
            if (cancelRequested.get()) {
                throw IOException("Transfer cancelled by user")
            }
            if (statusCode == 403 || statusCode == 409) {
                if (!err.isNullOrBlank()) log("Native mTLS send rejected ($statusCode): $err")
                return false
            }
            throw IOException(err ?: "Native mTLS transfer failed (status $statusCode)")
        } finally {
            synchronized(nativeSendCancelLock) {
                activeNativeSendCancelHandle = 0L
                runCatching { NativeCoreBridge.nativeDestroyCancelToken(cancelHandle) }
            }
        }
    }

    private fun writeHttpResponse(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray
    ) {
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\n\r\n"
        out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun writeHttpRequest(
        out: OutputStream,
        method: String,
        path: String,
        host: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val sb = StringBuilder()
        sb.append("$method $path HTTP/1.1\r\n")
        sb.append("Host: $host\r\n")
        sb.append("Content-Type: application/octet-stream\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        for ((k, v) in extraHeaders) {
            sb.append("$k: $v\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun readHttpResponseWithBody(inp: InputStream): Pair<Int, ByteArray> {
        val statusLine = GlideDropProtocolCore.readHttpLineBounded(inp) ?: return -1 to ByteArray(0)
        val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        val headers = LinkedHashMap<String, String>()
        var headerLines = 0
        var headerBytes = 0
        while (true) {
            val h = GlideDropProtocolCore.readHttpLineBounded(inp) ?: break
            if (h.isEmpty()) break
            headerLines++
            headerBytes += h.length + 2
            if (headerLines > GlideDropProtocolCore.MAX_HTTP_HEADER_LINES ||
                headerBytes > GlideDropProtocolCore.MAX_HTTP_HEADER_BYTES
            ) {
                throw GlideDropProtocolCore.HttpFramingException(
                    431,
                    "Request Header Fields Too Large",
                    "HTTP response headers exceeded bounds"
                )
            }
            val c = h.indexOf(':')
            if (c > 0) headers[h.substring(0, c).trim().lowercase(Locale.US)] = h.substring(c + 1).trim()
        }
        val body = GlideDropProtocolCore.readHttpBodyBytesBounded(inp, headers)
        return code to body
    }

    private fun readHttpStatusCode(inp: InputStream): Int = readHttpResponseWithBody(inp).first

    fun warmHistoryOpenableCache(items: List<ReceivedItem>) {
        scope.launch {
            val activeKeys = HashSet<String>(items.size)
            for (item in items) {
                if (!item.isUrl && item.pathOrUrl.isNotEmpty()) {
                    activeKeys.add(item.pathOrUrl)
                    fileExistsCache[item.pathOrUrl] = File(item.pathOrUrl).exists()
                }
            }
            fileExistsCache.keys.retainAll(activeKeys)
        }
    }

    fun canOpenOrShareHistoryItem(item: ReceivedItem): Boolean {
        if (item.isUrl) return GlideDropProtocolCore.isSafeWebUrl(item.pathOrUrl)
        if (item.pathOrUrl.isEmpty()) return false
        return fileExistsCache[item.pathOrUrl] ?: false
    }

    private fun recordHistoryItem(item: ReceivedItem) {
        recordHistoryItems(listOf(item))
    }

    private fun recordHistoryItems(newItems: List<ReceivedItem>) {
        if (newItems.isEmpty()) return
        for (item in newItems) {
            if (!item.isUrl && item.pathOrUrl.isNotEmpty()) {
                fileExistsCache[item.pathOrUrl] = File(item.pathOrUrl).exists()
            }
        }
        val snapshot = _receivedItems.updateAndGet { current -> (newItems.reversed() + current).take(200) }
        val activeKeys = snapshot.mapNotNullTo(HashSet()) { it.pathOrUrl.takeIf { p -> !it.isUrl && p.isNotEmpty() } }
        fileExistsCache.keys.retainAll(activeKeys)
        scope.launch { saveHistorySync(snapshot) }
    }

    fun clearReceivedItems(filter: Int = 0) {
        val snapshot = _receivedItems.updateAndGet { current ->
            when (filter) {
                1 -> current.filter { it.isOutgoing }
                2 -> current.filter { !it.isOutgoing }
                else -> emptyList()
            }
        }
        val activeKeys = snapshot.mapNotNullTo(HashSet()) { it.pathOrUrl.takeIf { p -> !it.isUrl && p.isNotEmpty() } }
        fileExistsCache.keys.retainAll(activeKeys)
        scope.launch { saveHistorySync(snapshot) }
    }

    private fun loadHistory(): List<ReceivedItem> {
        if (!historyFile.isFile) return emptyList()
        return runCatching {
            historyFile.readLines(StandardCharsets.UTF_8).mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 7) {
                    null
                } else {
                    val isUrl = parts[2].toBooleanStrictOrNull() ?: false
                    val pathOrUrl = parts[1].trim()
                    if (isUrl && !GlideDropProtocolCore.isSafeWebUrl(pathOrUrl)) {
                        null
                    } else if (!isUrl && (pathOrUrl.isEmpty() || pathOrUrl.any { it.code < 0x20 || it.code == 0x7F })) {
                        null
                    } else {
                        val decodedText = if (parts.size >= 8 && parts[7].isNotBlank()) {
                            runCatching {
                                String(Base64.getDecoder().decode(parts[7].trim()), StandardCharsets.UTF_8)
                            }.getOrNull()
                        } else {
                            null
                        }
                        ReceivedItem(
                            title = GlideDropProtocolCore.sanitizeUiText(parts[0], 256, "File"),
                            pathOrUrl = pathOrUrl,
                            isUrl = isUrl,
                            sizeBytes = (parts[3].toLongOrNull() ?: 0L).coerceAtLeast(0L),
                            isOutgoing = parts[4].toBooleanStrictOrNull() ?: false,
                            peerName = GlideDropProtocolCore.sanitizeUiText(parts[5], 64, "Nearby Peer"),
                            timestampMs = parts[6].toLongOrNull() ?: System.currentTimeMillis(),
                            textContent = decodedText
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHistorySync(items: List<ReceivedItem>) {
        synchronized(historyFileLock) {
            runCatching {
                stateDir.mkdirs()
                val encoder = Base64.getEncoder()
                val lines = items.take(200).map { item ->
                    val encodedText = item.textContent?.takeIf { it.isNotBlank() }?.let {
                        encoder.encodeToString(it.toByteArray(StandardCharsets.UTF_8))
                    }.orEmpty()
                    listOf(
                        GlideDropProtocolCore.sanitizeUiText(item.title, 256, "File").replace('\t', ' '),
                        item.pathOrUrl.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '),
                        item.isUrl,
                        item.sizeBytes,
                        item.isOutgoing,
                        GlideDropProtocolCore.sanitizeUiText(item.peerName, 64, "Nearby Peer").replace('\t', ' '),
                        item.timestampMs,
                        encodedText
                    ).joinToString("\t")
                }
                val tmp = File(stateDir, "${historyFile.name}.tmp")
                tmp.writeText(lines.joinToString("\n"), StandardCharsets.UTF_8)
                setPrivateFilePermissions(tmp)
                Files.move(tmp.toPath(), historyFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                setPrivateFilePermissions(historyFile)
            }.onFailure {
                runCatching {
                    val encoder = Base64.getEncoder()
                    val lines = items.take(200).map { item ->
                        val encodedText = item.textContent?.takeIf { it.isNotBlank() }?.let {
                            encoder.encodeToString(it.toByteArray(StandardCharsets.UTF_8))
                        }.orEmpty()
                        listOf(
                            item.title.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '),
                            item.pathOrUrl.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '),
                            item.isUrl,
                            item.sizeBytes,
                            item.isOutgoing,
                            item.peerName.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '),
                            item.timestampMs,
                            encodedText
                        ).joinToString("\t")
                    }
                    historyFile.writeText(lines.joinToString("\n"), StandardCharsets.UTF_8)
                }
            }
        }
    }
}
