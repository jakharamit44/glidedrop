package io.github.jakharamit44.glidedrop

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class LanMdnsPeer(
    val id: String,
    val instanceName: String,
    val name: String,
    val platform: String,
    val fp: String,
    val host: String,
    val port: Int,
    val ver: String = LanMdnsDiscovery.PROTOCOL_VERSION,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class QuickShareMdnsPeer(
    val id: String,
    val instanceName: String,
    val endpointId: String,
    val name: String,
    val deviceType: QuickShareMdns.DeviceType,
    val host: String,
    val port: Int,
    val visible: Boolean = true,
    val bluetoothMac: String? = null,
    val lastSeenMs: Long = System.currentTimeMillis()
)

/**
 * Android `NsdManager` multi-service registration and discovery helper for:
 * - `_glidedrop._tcp.`
 * - `_localsend._tcp.`
 * - `_FC9F5ED42C8A._tcp.` (Google Quick Share)
 * with safe lifecycle, duplicate/self-echo filtering, serial legacy resolve queue,
 * and raw `ByteArray` TXT attribute parsing.
 */
class LanMdnsDiscovery(
    context: Context,
    private val localServiceId: String,
    private val listener: Listener? = null,
    private val logger: ((String) -> Unit)? = null
) : Closeable {

    enum class ServiceKind(val serviceType: String) {
        GLIDEDROP(SERVICE_TYPE),
        LOCALSEND(LOCALSEND_SERVICE_TYPE),
        QUICK_SHARE(QUICK_SHARE_SERVICE_TYPE)
    }

    interface Listener {
        fun onPeerDiscovered(peer: LanMdnsPeer)
        fun onPeerLost(peerId: String, instanceName: String) {}
        fun onLocalSendPeerDiscovered(peer: LocalSendPeer) {}
        fun onLocalSendPeerLost(peerKey: String, instanceName: String) {}
        fun onQuickSharePeerDiscovered(peer: QuickShareMdnsPeer) {}
        fun onQuickSharePeerLost(peerKey: String, instanceName: String) {}
    }

    companion object {
        const val SERVICE_TYPE = "_glidedrop._tcp."
        const val SERVICE_TYPE_LOCAL = "_glidedrop._tcp.local."
        const val LOCALSEND_SERVICE_TYPE = LocalSendConstants.MDNS_SERVICE_TYPE
        const val LOCALSEND_SERVICE_TYPE_LOCAL = LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL
        const val QUICK_SHARE_SERVICE_TYPE = QuickShareMdns.SERVICE_TYPE
        const val QUICK_SHARE_SERVICE_TYPE_LOCAL = QuickShareMdns.SERVICE_TYPE_LOCAL
        const val PROTOCOL_VERSION = "3"
        private const val DISCOVERY_RETRY_DELAY_MS = 400L

        const val TXT_KEY_ID = "id"
        const val TXT_KEY_NAME = "name"
        const val TXT_KEY_PLATFORM = "platform"
        const val TXT_KEY_FP = "fp"
        const val TXT_KEY_PORT = "port"
        const val TXT_KEY_VER = "ver"

        fun normalizeServiceType(rawType: String?): String? {
            val clean = rawType?.trim()?.trim('.')?.lowercase(Locale.US)
                ?.removeSuffix(".local")
                ?.trim('.')
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            return clean
        }

        fun classifyServiceType(rawType: String?): ServiceKind? {
            return when (normalizeServiceType(rawType)) {
                "_glidedrop._tcp" -> ServiceKind.GLIDEDROP
                "_localsend._tcp" -> ServiceKind.LOCALSEND
                "_fc9f5ed42c8a._tcp" -> ServiceKind.QUICK_SHARE
                else -> null
            }
        }

        fun isMatchingServiceType(rawType: String?): Boolean = classifyServiceType(rawType) != null

        /**
         * Preserves raw TXT attribute bytes (lowercase trimmed keys, defensive byte copy).
         * Binary TXT values such as Quick Share's `n` EndpointInfo record must not be UTF-8 decoded/trimmed.
         */
        fun parseRawTxtAttributes(attributes: Map<String, ByteArray>?): Map<String, ByteArray> {
            if (attributes.isNullOrEmpty()) return emptyMap()
            val out = LinkedHashMap<String, ByteArray>(attributes.size)
            for ((rawKey, rawVal) in attributes) {
                val key = rawKey.trim().lowercase(Locale.US)
                if (key.isEmpty()) continue
                out[key] = rawVal.copyOf()
            }
            return out
        }

        fun parseTxtAttributes(attributes: Map<String, ByteArray>?): Map<String, String> {
            if (attributes.isNullOrEmpty()) return emptyMap()
            val out = LinkedHashMap<String, String>(attributes.size)
            for ((rawKey, rawVal) in attributes) {
                val key = rawKey.trim().lowercase(Locale.US)
                if (key.isEmpty()) continue
                val value = String(rawVal, StandardCharsets.UTF_8).trim()
                out[key] = value
            }
            return out
        }

        fun parseLocalSendService(
            rawAttributes: Map<String, ByteArray>?,
            host: String,
            port: Int,
            nowMs: Long = System.currentTimeMillis()
        ): LocalSendPeer? {
            val txt = parseTxtAttributes(rawAttributes)
            return LocalSendEngine.parseMdnsTxtAttributes(
                txt = txt,
                host = host,
                fallbackPort = port.takeIf { it in 1..65535 },
                nowMs = nowMs
            )
        }

        fun parseQuickShareEndpointInfo(rawAttributes: Map<String, ByteArray>?): QuickShareMdns.EndpointInfo? {
            if (rawAttributes.isNullOrEmpty()) return null
            val rawN = rawAttributes[QuickShareMdns.TXT_KEY_ENDPOINT_INFO]
                ?: rawAttributes.entries.firstOrNull {
                    it.key.trim().equals(QuickShareMdns.TXT_KEY_ENDPOINT_INFO, ignoreCase = true)
                }?.value
                ?: return null
            if (rawN.isEmpty()) return null
            if (isAsciiBase64UrlBlob(rawN)) {
                val asAscii = String(rawN, StandardCharsets.US_ASCII)
                QuickShareMdns.decodeTxtN(asAscii)?.let { return it }
            }
            return QuickShareMdns.decodeEndpointInfo(rawN)
        }

        fun parseQuickShareService(
            instanceName: String,
            rawAttributes: Map<String, ByteArray>?,
            host: String,
            port: Int,
            nowMs: Long = System.currentTimeMillis()
        ): QuickShareMdnsPeer? {
            val cleanInstance = instanceName.trim().takeIf { it.isNotEmpty() } ?: return null
            val cleanHost = host.trim().takeIf { it.isNotEmpty() } ?: return null
            val normAttrs = parseRawTxtAttributes(rawAttributes)
            val endpointInfo = parseQuickShareEndpointInfo(normAttrs) ?: return null
            val txtPort = normAttrs["port"]?.let { bytes ->
                String(bytes, StandardCharsets.UTF_8).trim().toIntOrNull()
            }?.takeIf { it in 1..65535 }
            val txtBtMac = parseQuickShareTxtBluetoothMac(normAttrs)
            val resolvedPort = port.takeIf { it in 1..65535 } ?: txtPort ?: QuickShareMdns.DEFAULT_PORT
            val endpointId = QuickShareMdns.decodeInstanceName(cleanInstance)
                ?: cleanInstance.substringBefore('.').take(16)
            return QuickShareMdnsPeer(
                id = "quickshare-$endpointId",
                instanceName = cleanInstance,
                endpointId = endpointId,
                name = endpointInfo.deviceName,
                deviceType = endpointInfo.deviceType,
                host = cleanHost,
                port = resolvedPort,
                visible = endpointInfo.visible,
                bluetoothMac = txtBtMac,
                lastSeenMs = nowMs
            )
        }

        fun parseQuickShareTxtBluetoothMac(normAttrs: Map<String, ByteArray>): String? {
            val rawB = normAttrs["b"] ?: return null
            if (rawB.size == 6) {
                return rawB.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
            }
            val asText = String(rawB, StandardCharsets.UTF_8).trim()
            if (asText.isEmpty()) return null
            NearbyBleProto.parseMacStringToBytes(asText)?.let {
                return it.joinToString(":") { b -> "%02X".format(b.toInt() and 0xFF) }
            }
            val decoded = runCatching {
                val b64 = asText.replace('-', '+').replace('_', '/')
                val pad = when (b64.length % 4) {
                    2 -> "$b64=="
                    3 -> "$b64="
                    else -> b64
                }
                java.util.Base64.getDecoder().decode(pad)
            }.getOrNull() ?: return null
            if (decoded.size == 6 && decoded.any { it.toInt() != 0 }) {
                return decoded.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
            }
            val innerText = String(decoded, StandardCharsets.UTF_8).trim()
            val innerBytes = NearbyBleProto.parseMacStringToBytes(innerText) ?: return null
            return innerBytes.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        }

        private fun isAsciiBase64UrlBlob(bytes: ByteArray): Boolean {
            var seenPayload = false
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                val isB64Url = c in 'A'.code..'Z'.code ||
                    c in 'a'.code..'z'.code ||
                    c in '0'.code..'9'.code ||
                    c == '-'.code ||
                    c == '_'.code ||
                    c == '='.code
                if (isB64Url) {
                    seenPayload = true
                } else if (c != ' '.code && c != '\t'.code && c != '\r'.code && c != '\n'.code) {
                    return false
                }
            }
            return seenPayload
        }

        internal fun collectLocalInterfaceAddresses(): Set<String> {
            val out = HashSet<String>()
            out.add("127.0.0.1")
            out.add("::1")
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        addr.hostAddress?.substringBefore('%')?.trim()?.takeIf { it.isNotEmpty() }?.let {
                            out.add(it.lowercase(Locale.US))
                        }
                    }
                }
            }
            return out
        }

        internal fun isRfc1918Ipv4(addr: Inet4Address): Boolean {
            val b = addr.address
            if (b.size != 4) return false
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            return b0 == 10 ||
                (b0 == 172 && b1 in 16..31) ||
                (b0 == 192 && b1 == 168)
        }

        internal fun selectUsableHostAddress(
            candidates: List<InetAddress>,
            localAddresses: Set<String> = collectLocalInterfaceAddresses()
        ): InetAddress? {
            val usable = candidates.filter { addr ->
                if (addr.isLoopbackAddress ||
                    addr.isAnyLocalAddress ||
                    addr.isMulticastAddress ||
                    addr.isLinkLocalAddress
                ) return@filter false
                val hostStr = addr.hostAddress?.substringBefore('%')?.trim()?.lowercase(Locale.US) ?: return@filter false
                if (hostStr == "169.254.169.254") return@filter false
                hostStr !in localAddresses
            }
            return usable.firstOrNull { it is Inet4Address } ?: usable.firstOrNull()
        }

        internal fun resolveHostString(
            candidates: List<InetAddress>,
            rawAttributes: Map<String, ByteArray>,
            localAddresses: Set<String> = collectLocalInterfaceAddresses()
        ): String? {
            val addr = selectUsableHostAddress(candidates, localAddresses)
            if (addr is Inet4Address) {
                return addr.hostAddress?.substringBefore('%')
            }
            val txtIpv4 = rawAttributes.entries.firstOrNull {
                it.key.equals("ipv4", ignoreCase = true)
            }?.value?.let { String(it, StandardCharsets.UTF_8).trim() }
            if (!txtIpv4.isNullOrEmpty() && isValidNumericIpv4(txtIpv4)) {
                val parsed = runCatching { InetAddress.getByName(txtIpv4) }.getOrNull()
                if (parsed is Inet4Address &&
                    !parsed.isLoopbackAddress &&
                    !parsed.isLinkLocalAddress &&
                    !parsed.isAnyLocalAddress &&
                    !parsed.isMulticastAddress &&
                    txtIpv4 != "169.254.169.254" &&
                    isRfc1918Ipv4(parsed) &&
                    txtIpv4.lowercase(Locale.US) !in localAddresses
                ) {
                    return txtIpv4
                }
            }
            return addr?.hostAddress?.substringBefore('%')
        }

        private fun isValidNumericIpv4(ip: String): Boolean {
            val parts = ip.split('.')
            if (parts.size != 4) return false
            return parts.all { part ->
                val v = part.toIntOrNull()
                v != null && v in 0..255
            }
        }
    }

    private data class PendingResolve(
        val kind: ServiceKind,
        val serviceInfo: NsdServiceInfo
    )

    private val nsdManager: NsdManager? =
        context.applicationContext.getSystemService(NsdManager::class.java)
    private val callbackExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "glidedrop-nsd").apply { isDaemon = true }
    }

    private val lock = Any()
    private val isClosed = AtomicBoolean(false)
    private val generation = AtomicInteger(0)
    private val kindGenerations = ConcurrentHashMap<ServiceKind, Int>()

    private val advertisedInstanceNames = ConcurrentHashMap<ServiceKind, String>()
    private val registeredServiceNames = ConcurrentHashMap<ServiceKind, String>()
    private val registrationListeners = ConcurrentHashMap<ServiceKind, NsdManager.RegistrationListener>()
    private val discoveryListeners = ConcurrentHashMap<ServiceKind, NsdManager.DiscoveryListener>()
    private val activeDiscoveryKinds = ConcurrentHashMap.newKeySet<ServiceKind>()
    private val stoppingListenersByKind = ConcurrentHashMap<ServiceKind, MutableSet<NsdManager.DiscoveryListener>>()
    private val pendingStartKinds = ConcurrentHashMap.newKeySet<ServiceKind>()
    private val retriedFailureKinds = ConcurrentHashMap.newKeySet<ServiceKind>()

    private fun logNsd(msg: String) {
        logger?.invoke(msg)
        runCatching { android.util.Log.w("LanMdnsDiscovery", msg) }
    }

    @Volatile
    private var localSendFingerprint: String? = null

    @Volatile
    private var localQuickShareEndpointId: String? = null

    private val peersById = ConcurrentHashMap<String, LanMdnsPeer>()
    private val instanceToPeerId = ConcurrentHashMap<String, String>()
    private val localSendPeersByKey = ConcurrentHashMap<String, LocalSendPeer>()
    private val localSendInstanceToKey = ConcurrentHashMap<String, String>()
    private val quickSharePeersByKey = ConcurrentHashMap<String, QuickShareMdnsPeer>()
    private val quickShareInstanceToKey = ConcurrentHashMap<String, String>()
    private val serviceInfoCallbacks = ConcurrentHashMap<String, Any>()

    // Sequential resolution queue for API < 34 where NsdManager rejects concurrent resolveService calls.
    private val pendingResolveQueue = ArrayDeque<PendingResolve>()
    private val pendingResolveNames = HashSet<String>()
    private var isResolvingLegacy = false

    fun startAdvertising(
        deviceName: String,
        port: Int,
        tlsFingerprint: String,
        platform: String = "Android",
        ver: String = PROTOCOL_VERSION
    ) {
        if (port !in 1..65535) return
        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(tlsFingerprint)
        if (!GlideDropProtocolCore.isValidSha256Fingerprint(normFp)) return

        val instanceName = "GlideDrop-${localServiceId.trim().take(16).ifEmpty { "android" }}"
        val cleanName = GlideDropProtocolCore.sanitizeUiText(deviceName, 64, "Android Device")
        val cleanPlatform = GlideDropProtocolCore.sanitizeUiText(platform, 24, "Android")

        val info = NsdServiceInfo().apply {
            serviceName = instanceName
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute(TXT_KEY_ID, localServiceId)
            setAttribute(TXT_KEY_NAME, cleanName)
            setAttribute(TXT_KEY_PLATFORM, cleanPlatform)
            setAttribute(TXT_KEY_FP, normFp)
            setAttribute(TXT_KEY_PORT, port.toString())
            setAttribute(TXT_KEY_VER, ver.trim().ifEmpty { PROTOCOL_VERSION })
        }
        registerServiceForKind(ServiceKind.GLIDEDROP, instanceName, info)
    }

    fun stopAdvertising() {
        unregisterServiceForKind(ServiceKind.GLIDEDROP)
    }

    fun startLocalSendAdvertising(info: LocalSendDeviceInfo) {
        if (info.port !in 1..65535) return
        localSendFingerprint = GlideDropProtocolCore.normalizeTlsFingerprint(info.fingerprint)
        val cleanAlias = GlideDropProtocolCore.sanitizeUiText(info.alias, 63, "GlideDrop")
        val txt = LocalSendEngine.buildMdnsTxtAttributes(info)
        val nsdInfo = NsdServiceInfo().apply {
            serviceName = cleanAlias
            serviceType = LOCALSEND_SERVICE_TYPE
            setPort(info.port)
            for ((k, v) in txt) {
                setAttribute(k, v)
            }
        }
        registerServiceForKind(ServiceKind.LOCALSEND, cleanAlias, nsdInfo)
    }

    fun stopLocalSendAdvertising() {
        localSendFingerprint = null
        unregisterServiceForKind(ServiceKind.LOCALSEND)
    }

    fun startQuickShareAdvertising(
        endpointId: String,
        deviceName: String,
        port: Int,
        deviceType: QuickShareMdns.DeviceType = QuickShareMdns.DeviceType.PHONE
    ) {
        if (port !in 1..65535) return
        localQuickShareEndpointId = endpointId
        val instanceName = QuickShareMdns.encodeInstanceName(endpointId)
        val txt = QuickShareMdns.buildTxtRecords(
            deviceName = deviceName,
            deviceType = deviceType,
            port = port
        )
        val nsdInfo = NsdServiceInfo().apply {
            serviceName = instanceName
            serviceType = QUICK_SHARE_SERVICE_TYPE
            setPort(port)
            for ((k, v) in txt) {
                setAttribute(k, v)
            }
        }
        registerServiceForKind(ServiceKind.QUICK_SHARE, instanceName, nsdInfo)
    }

    fun stopQuickShareAdvertising() {
        localQuickShareEndpointId = null
        unregisterServiceForKind(ServiceKind.QUICK_SHARE)
    }

    private fun registerServiceForKind(kind: ServiceKind, instanceName: String, info: NsdServiceInfo) {
        val manager = nsdManager ?: return
        unregisterServiceForKind(kind)

        val gen = generation.get()
        val regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                if (generation.get() != gen || registrationListeners[kind] !== this) return
                registeredServiceNames[kind] = serviceInfo.serviceName
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                logNsd("NsdManager onRegistrationFailed($kind, code=$errorCode)")
                if (registrationListeners.remove(kind, this)) {
                    advertisedInstanceNames.remove(kind)
                    registeredServiceNames.remove(kind)
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                if (registrationListeners.remove(kind, this)) {
                    registeredServiceNames.remove(kind)
                }
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                logNsd("NsdManager onUnregistrationFailed($kind, code=$errorCode)")
                if (registrationListeners.remove(kind, this)) {
                    registeredServiceNames.remove(kind)
                }
            }
        }

        synchronized(lock) {
            advertisedInstanceNames[kind] = instanceName
            registrationListeners[kind] = regListener
            runCatching {
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener)
            }.onFailure { err ->
                logNsd("NsdManager registerService($kind) threw: ${err.message ?: err.javaClass.simpleName}")
                registrationListeners.remove(kind, regListener)
            }
        }
    }

    private fun unregisterServiceForKind(kind: ServiceKind) {
        val manager = nsdManager
        val listenerToUnregister: NsdManager.RegistrationListener?
        synchronized(lock) {
            listenerToUnregister = registrationListeners.remove(kind)
            advertisedInstanceNames.remove(kind)
            registeredServiceNames.remove(kind)
        }
        if (manager != null && listenerToUnregister != null) {
            runCatching { manager.unregisterService(listenerToUnregister) }
        }
    }

    fun startDiscovery(
        includeLocalSend: Boolean = true,
        includeQuickShare: Boolean = true
    ) {
        startDiscoveryForKind(ServiceKind.GLIDEDROP)
        if (includeLocalSend) {
            startDiscoveryForKind(ServiceKind.LOCALSEND)
        } else {
            stopDiscoveryForKind(ServiceKind.LOCALSEND)
        }
        if (includeQuickShare) {
            startDiscoveryForKind(ServiceKind.QUICK_SHARE)
        } else {
            stopDiscoveryForKind(ServiceKind.QUICK_SHARE)
        }
    }

    fun ensureDiscoveryRunning(
        includeLocalSend: Boolean = true,
        includeQuickShare: Boolean = true
    ) {
        startDiscovery(
            includeLocalSend = includeLocalSend,
            includeQuickShare = includeQuickShare
        )
    }

    fun startLocalSendDiscovery() {
        startDiscoveryForKind(ServiceKind.LOCALSEND)
    }

    fun stopLocalSendDiscovery() {
        stopDiscoveryForKind(ServiceKind.LOCALSEND)
    }

    fun startQuickShareDiscovery() {
        startDiscoveryForKind(ServiceKind.QUICK_SHARE)
    }

    fun stopQuickShareDiscovery() {
        stopDiscoveryForKind(ServiceKind.QUICK_SHARE)
    }

    private fun isRetryableDiscoveryError(errorCode: Int): Boolean =
        errorCode == NsdManager.FAILURE_ALREADY_ACTIVE ||
            errorCode == NsdManager.FAILURE_INTERNAL_ERROR ||
            errorCode == NsdManager.FAILURE_MAX_LIMIT

    private fun scheduleDiscoveryRetry(
        kind: ServiceKind,
        expectedRootGen: Int,
        expectedKindGen: Int
    ) {
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull() ?: return
        Handler(mainLooper).postDelayed({
            val canRun = synchronized(lock) {
                !isClosed.get() &&
                    generation.get() == expectedRootGen &&
                    kindGenerations[kind] == expectedKindGen &&
                    !activeDiscoveryKinds.contains(kind) &&
                    !discoveryListeners.containsKey(kind) &&
                    stoppingListenersByKind[kind].isNullOrEmpty()
            }
            if (canRun) {
                startDiscoveryForKind(kind, resetRetryBudget = false)
            }
        }, DISCOVERY_RETRY_DELAY_MS)
    }

    private fun onStoppingListenerFinished(kind: ServiceKind, listener: NsdManager.DiscoveryListener) {
        var shouldStartPending = false
        synchronized(lock) {
            if (discoveryListeners.remove(kind, listener)) {
                activeDiscoveryKinds.remove(kind)
            }
            val stopping = stoppingListenersByKind[kind]
            if (stopping != null) {
                stopping.remove(listener)
                if (stopping.isEmpty()) {
                    stoppingListenersByKind.remove(kind)
                }
            }
            val stillStopping = !stoppingListenersByKind[kind].isNullOrEmpty()
            if (!stillStopping && !isClosed.get() && pendingStartKinds.remove(kind)) {
                shouldStartPending = true
            }
        }
        if (shouldStartPending) {
            startDiscoveryForKind(kind)
        }
    }

    private fun startDiscoveryForKind(kind: ServiceKind, resetRetryBudget: Boolean = true) {
        val manager = nsdManager ?: return
        synchronized(lock) {
            if (isClosed.get()) return
            if (resetRetryBudget) {
                retriedFailureKinds.remove(kind)
            }
            if (activeDiscoveryKinds.contains(kind) || discoveryListeners.containsKey(kind)) return
            if (!stoppingListenersByKind[kind].isNullOrEmpty()) {
                pendingStartKinds.add(kind)
                return
            }
            val rootGen = generation.get()
            val kindGen = (kindGenerations[kind] ?: 0) + 1
            kindGenerations[kind] = kindGen
            val discListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    synchronized(lock) {
                        if (generation.get() == rootGen &&
                            kindGenerations[kind] == kindGen &&
                            discoveryListeners[kind] === this
                        ) {
                            activeDiscoveryKinds.add(kind)
                            retriedFailureKinds.remove(kind)
                        }
                    }
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (generation.get() != rootGen ||
                        kindGenerations[kind] != kindGen ||
                        discoveryListeners[kind] !== this ||
                        !activeDiscoveryKinds.contains(kind)
                    ) return
                    val resolvedKind = classifyServiceType(serviceInfo.serviceType) ?: kind
                    if (isSelfServiceName(resolvedKind, serviceInfo.serviceName)) return
                    resolveDiscoveredService(resolvedKind, serviceInfo, rootGen, kindGen)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    if (generation.get() != rootGen ||
                        kindGenerations[kind] != kindGen ||
                        discoveryListeners[kind] !== this
                    ) return
                    val resolvedKind = classifyServiceType(serviceInfo.serviceType) ?: kind
                    handleServiceLost(resolvedKind, serviceInfo.serviceName)
                }

                override fun onDiscoveryStopped(serviceType: String) {
                    onStoppingListenerFinished(kind, this)
                }

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    val shouldRetry: Boolean
                    synchronized(lock) {
                        if (discoveryListeners.remove(kind, this)) {
                            activeDiscoveryKinds.remove(kind)
                        }
                        val isCurrentGen = generation.get() == rootGen && kindGenerations[kind] == kindGen
                        shouldRetry = !isClosed.get() &&
                            isCurrentGen &&
                            !activeDiscoveryKinds.contains(kind) &&
                            !discoveryListeners.containsKey(kind) &&
                            stoppingListenersByKind[kind].isNullOrEmpty() &&
                            isRetryableDiscoveryError(errorCode) &&
                            retriedFailureKinds.add(kind)
                    }
                    logNsd("NsdManager onStartDiscoveryFailed($kind, type=$serviceType, code=$errorCode, retry=$shouldRetry)")
                    if (shouldRetry) {
                        scheduleDiscoveryRetry(kind, rootGen, kindGen)
                    }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    logNsd("NsdManager onStopDiscoveryFailed($kind, type=$serviceType, code=$errorCode)")
                    onStoppingListenerFinished(kind, this)
                }
            }
            discoveryListeners[kind] = discListener
            activeDiscoveryKinds.add(kind)
            runCatching {
                manager.discoverServices(kind.serviceType, NsdManager.PROTOCOL_DNS_SD, discListener)
            }.onFailure { err ->
                val shouldRetry: Boolean
                synchronized(lock) {
                    activeDiscoveryKinds.remove(kind)
                    discoveryListeners.remove(kind, discListener)
                    val isCurrentGen = generation.get() == rootGen && kindGenerations[kind] == kindGen
                    shouldRetry = !isClosed.get() && isCurrentGen && retriedFailureKinds.add(kind)
                }
                logNsd("NsdManager discoverServices($kind) threw: ${err.message ?: err.javaClass.simpleName} (retry=$shouldRetry)")
                if (shouldRetry) {
                    scheduleDiscoveryRetry(kind, rootGen, kindGen)
                }
            }
        }
    }

    private fun stopDiscoveryForKind(kind: ServiceKind) {
        val manager = nsdManager
        val discToStop: NsdManager.DiscoveryListener?
        synchronized(lock) {
            kindGenerations[kind] = (kindGenerations[kind] ?: 0) + 1
            pendingStartKinds.remove(kind)
            retriedFailureKinds.remove(kind)
            discToStop = discoveryListeners.remove(kind)
            activeDiscoveryKinds.remove(kind)
            if (manager != null && discToStop != null) {
                stoppingListenersByKind.getOrPut(kind) { HashSet() }.add(discToStop)
            }
            val it = pendingResolveQueue.iterator()
            while (it.hasNext()) {
                val next = it.next()
                if (next.kind == kind) {
                    it.remove()
                    pendingResolveNames.remove(resolveKey(kind, next.serviceInfo.serviceName))
                }
            }
        }
        if (manager != null && discToStop != null) {
            runCatching { manager.stopServiceDiscovery(discToStop) }
                .onFailure { err ->
                    logNsd("NsdManager stopServiceDiscovery($kind) threw: ${err.message ?: err.javaClass.simpleName}")
                    onStoppingListenerFinished(kind, discToStop)
                }
        }
        val prefix = "${kind.name}|"
        val cbKeys = serviceInfoCallbacks.keys.filter { it.startsWith(prefix) }
        for (k in cbKeys) {
            val cb = serviceInfoCallbacks.remove(k)
            if (manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val typed = cb as? NsdManager.ServiceInfoCallback ?: continue
                runCatching { manager.unregisterServiceInfoCallback(typed) }
            }
        }
        when (kind) {
            ServiceKind.GLIDEDROP -> {
                peersById.clear()
                instanceToPeerId.clear()
            }
            ServiceKind.LOCALSEND -> {
                localSendPeersByKey.clear()
                localSendInstanceToKey.clear()
            }
            ServiceKind.QUICK_SHARE -> {
                quickSharePeersByKey.clear()
                quickShareInstanceToKey.clear()
            }
        }
    }

    fun stopDiscovery() {
        val manager = nsdManager
        val listenersToStop: List<Pair<ServiceKind, NsdManager.DiscoveryListener>>
        synchronized(lock) {
            generation.incrementAndGet()
            pendingStartKinds.clear()
            retriedFailureKinds.clear()
            for (kind in ServiceKind.entries) {
                kindGenerations[kind] = (kindGenerations[kind] ?: 0) + 1
            }
            listenersToStop = discoveryListeners.entries.map { it.key to it.value }
            discoveryListeners.clear()
            activeDiscoveryKinds.clear()
            if (manager != null) {
                for ((kind, disc) in listenersToStop) {
                    stoppingListenersByKind.getOrPut(kind) { HashSet() }.add(disc)
                }
            }
            pendingResolveQueue.clear()
            pendingResolveNames.clear()
            isResolvingLegacy = false
        }
        if (manager != null) {
            for ((kind, disc) in listenersToStop) {
                runCatching { manager.stopServiceDiscovery(disc) }
                    .onFailure { err ->
                        logNsd("NsdManager stopServiceDiscovery($kind) threw: ${err.message ?: err.javaClass.simpleName}")
                        onStoppingListenerFinished(kind, disc)
                    }
            }
        }
        if (manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val callbacks = serviceInfoCallbacks.values.toList()
            serviceInfoCallbacks.clear()
            for (cb in callbacks) {
                val typed = cb as? NsdManager.ServiceInfoCallback ?: continue
                runCatching { manager.unregisterServiceInfoCallback(typed) }
            }
        } else {
            serviceInfoCallbacks.clear()
        }
        peersById.clear()
        instanceToPeerId.clear()
        localSendPeersByKey.clear()
        localSendInstanceToKey.clear()
        quickSharePeersByKey.clear()
        quickShareInstanceToKey.clear()
    }

    fun getDiscoveredPeers(): List<LanMdnsPeer> =
        peersById.values.sortedWith(compareBy<LanMdnsPeer> { it.name.lowercase(Locale.US) }.thenBy { it.id })

    fun stop() {
        stopDiscovery()
        stopAdvertising()
        stopLocalSendAdvertising()
        stopQuickShareAdvertising()
    }

    override fun close() {
        isClosed.set(true)
        stop()
        callbackExecutor.shutdownNow()
    }

    private fun resolveKey(kind: ServiceKind, serviceName: String?): String =
        "${kind.name}|${serviceName.orEmpty()}"

    private fun isSelfServiceName(kind: ServiceKind, name: String?): Boolean {
        val n = name?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (n.equals(registeredServiceNames[kind], ignoreCase = true) ||
            n.equals(advertisedInstanceNames[kind], ignoreCase = true)
        ) {
            return true
        }
        if (kind == ServiceKind.QUICK_SHARE) {
            val selfEp = localQuickShareEndpointId
            val decodedEp = QuickShareMdns.decodeInstanceName(n)
            if (!selfEp.isNullOrEmpty() && decodedEp == selfEp) {
                return true
            }
        }
        return false
    }

    private fun resolveDiscoveredService(
        kind: ServiceKind,
        serviceInfo: NsdServiceInfo,
        rootGen: Int,
        kindGen: Int
    ) {
        val manager = nsdManager ?: return
        val name = serviceInfo.serviceName ?: return
        val key = resolveKey(kind, name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (serviceInfoCallbacks.containsKey(key)) return
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    logNsd("NsdManager onServiceInfoCallbackRegistrationFailed($kind, name=$name, code=$errorCode)")
                    serviceInfoCallbacks.remove(key)
                }

                override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                    if (generation.get() != rootGen || kindGenerations[kind] != kindGen || !activeDiscoveryKinds.contains(kind)) return
                    handleResolvedService(kind, updatedInfo)
                }

                override fun onServiceLost() {
                    if (generation.get() != rootGen || kindGenerations[kind] != kindGen) return
                    handleServiceLost(kind, name)
                }

                override fun onServiceInfoCallbackUnregistered() {
                    serviceInfoCallbacks.remove(key)
                }
            }
            if (serviceInfoCallbacks.putIfAbsent(key, cb) == null) {
                runCatching {
                    manager.registerServiceInfoCallback(serviceInfo, callbackExecutor, cb)
                }.onFailure {
                    serviceInfoCallbacks.remove(key)
                }
            }
            return
        }

        synchronized(lock) {
            if (!pendingResolveNames.add(key)) return
            pendingResolveQueue.addLast(PendingResolve(kind, serviceInfo))
            drainLegacyResolveQueueLocked(rootGen)
        }
    }

    private fun drainLegacyResolveQueueLocked(rootGen: Int) {
        val manager = nsdManager ?: return
        if (isResolvingLegacy || generation.get() != rootGen || activeDiscoveryKinds.isEmpty()) return
        var next: PendingResolve? = pendingResolveQueue.pollFirst()
        while (next != null && !activeDiscoveryKinds.contains(next.kind)) {
            pendingResolveNames.remove(resolveKey(next.kind, next.serviceInfo.serviceName))
            next = pendingResolveQueue.pollFirst()
        }
        val item = next ?: return
        val nextKey = resolveKey(item.kind, item.serviceInfo.serviceName)
        pendingResolveNames.remove(nextKey)
        isResolvingLegacy = true
        val itemKindGen = kindGenerations[item.kind] ?: 0

        @Suppress("DEPRECATION")
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                logNsd("NsdManager onResolveFailed(${item.kind}, name=${serviceInfo.serviceName}, code=$errorCode)")
                synchronized(lock) {
                    isResolvingLegacy = false
                    drainLegacyResolveQueueLocked(rootGen)
                }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                if (generation.get() == rootGen &&
                    kindGenerations[item.kind] == itemKindGen &&
                    activeDiscoveryKinds.contains(item.kind)
                ) {
                    handleResolvedService(item.kind, serviceInfo)
                }
                synchronized(lock) {
                    isResolvingLegacy = false
                    drainLegacyResolveQueueLocked(rootGen)
                }
            }
        }
        runCatching {
            @Suppress("DEPRECATION")
            manager.resolveService(item.serviceInfo, resolveListener)
        }.onFailure {
            isResolvingLegacy = false
            drainLegacyResolveQueueLocked(rootGen)
        }
    }

    private fun handleResolvedService(kind: ServiceKind, serviceInfo: NsdServiceInfo) {
        val instanceName = serviceInfo.serviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (isSelfServiceName(kind, instanceName)) return

        val rawAttrs = parseRawTxtAttributes(serviceInfo.attributes)
        val candidates: List<InetAddress> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            serviceInfo.hostAddresses
        } else {
            @Suppress("DEPRECATION")
            listOfNotNull(serviceInfo.host)
        }
        val hostStr = resolveHostString(candidates, rawAttrs) ?: return

        when (kind) {
            ServiceKind.GLIDEDROP -> {
                val txt = parseTxtAttributes(rawAttrs)
                val txtId = txt[TXT_KEY_ID]?.trim().orEmpty()
                val peerIdKey = txtId.ifEmpty { instanceName }
                if (localServiceId.isNotEmpty() && txtId == localServiceId) return

                val rawFp = txt[TXT_KEY_FP].orEmpty()
                if (!GlideDropProtocolCore.isValidSha256Fingerprint(rawFp)) return
                val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(rawFp)

                val resolvedPort = serviceInfo.port.takeIf { it in 1..65535 }
                    ?: txt[TXT_KEY_PORT]?.toIntOrNull()?.takeIf { it in 1..65535 }
                    ?: return

                val displayName = GlideDropProtocolCore.sanitizeUiText(
                    txt[TXT_KEY_NAME]?.takeIf { it.isNotEmpty() } ?: instanceName,
                    64,
                    "Nearby Peer"
                )
                val platform = GlideDropProtocolCore.sanitizeUiText(txt[TXT_KEY_PLATFORM], 24, "Desktop")
                val ver = txt[TXT_KEY_VER]?.takeIf { it.isNotEmpty() } ?: PROTOCOL_VERSION

                val peer = LanMdnsPeer(
                    id = peerIdKey,
                    instanceName = instanceName,
                    name = displayName,
                    platform = platform,
                    fp = normFp,
                    host = hostStr,
                    port = resolvedPort,
                    ver = ver,
                    lastSeenMs = System.currentTimeMillis()
                )
                instanceToPeerId[instanceName] = peerIdKey
                val prev = peersById.put(peerIdKey, peer)
                if (prev == null || prev.host != peer.host || prev.port != peer.port || prev.fp != peer.fp || prev.name != peer.name) {
                    listener?.onPeerDiscovered(peer)
                }
            }
            ServiceKind.LOCALSEND -> {
                val peer = parseLocalSendService(
                    rawAttributes = rawAttrs,
                    host = hostStr,
                    port = serviceInfo.port
                ) ?: return
                val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(peer.fingerprint)
                val selfFp = localSendFingerprint
                if (!selfFp.isNullOrEmpty() && normFp.equals(selfFp, ignoreCase = true)) {
                    return
                }
                val peerKey = normFp.ifEmpty { "${peer.host}:${peer.port}" }
                localSendInstanceToKey[instanceName] = peerKey
                val prev = localSendPeersByKey.put(peerKey, peer)
                if (prev == null || prev.copy(lastSeenMs = 0L) != peer.copy(lastSeenMs = 0L)) {
                    listener?.onLocalSendPeerDiscovered(peer)
                }
            }
            ServiceKind.QUICK_SHARE -> {
                val peer = parseQuickShareService(
                    instanceName = instanceName,
                    rawAttributes = rawAttrs,
                    host = hostStr,
                    port = serviceInfo.port
                ) ?: return
                val selfEp = localQuickShareEndpointId
                if (!selfEp.isNullOrEmpty() && peer.endpointId == selfEp) {
                    return
                }
                if (!peer.visible) return
                quickShareInstanceToKey[instanceName] = peer.id
                val prev = quickSharePeersByKey.put(peer.id, peer)
                if (prev == null || prev.copy(lastSeenMs = 0L) != peer.copy(lastSeenMs = 0L)) {
                    listener?.onQuickSharePeerDiscovered(peer)
                }
            }
        }
    }

    private fun handleServiceLost(kind: ServiceKind, rawInstanceName: String?) {
        val instanceName = rawInstanceName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cb = serviceInfoCallbacks.remove(resolveKey(kind, instanceName)) as? NsdManager.ServiceInfoCallback
            if (cb != null) {
                runCatching { nsdManager?.unregisterServiceInfoCallback(cb) }
            }
        }
        when (kind) {
            ServiceKind.GLIDEDROP -> {
                val peerId = instanceToPeerId.remove(instanceName) ?: return
                val removed = peersById.remove(peerId)
                if (removed != null) {
                    listener?.onPeerLost(peerId, instanceName)
                }
            }
            ServiceKind.LOCALSEND -> {
                val peerKey = localSendInstanceToKey.remove(instanceName) ?: return
                val removed = localSendPeersByKey.remove(peerKey)
                if (removed != null) {
                    listener?.onLocalSendPeerLost(peerKey, instanceName)
                }
            }
            ServiceKind.QUICK_SHARE -> {
                val peerKey = quickShareInstanceToKey.remove(instanceName) ?: return
                val removed = quickSharePeersByKey.remove(peerKey)
                if (removed != null) {
                    listener?.onQuickSharePeerLost(peerKey, instanceName)
                }
            }
        }
    }

}
