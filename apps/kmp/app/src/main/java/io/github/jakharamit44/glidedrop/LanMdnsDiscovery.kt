package io.github.jakharamit44.glidedrop

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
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

/**
 * Android `NsdManager` `_glidedrop._tcp.` registration and discovery helper with safe lifecycle,
 * duplicate/self-echo filtering, sequential resolve fallback, and TXT attribute parsing.
 */
class LanMdnsDiscovery(
    context: Context,
    private val localServiceId: String,
    private val listener: Listener? = null
) : Closeable {

    interface Listener {
        fun onPeerDiscovered(peer: LanMdnsPeer)
        fun onPeerLost(peerId: String, instanceName: String) {}
    }

    companion object {
        const val SERVICE_TYPE = "_glidedrop._tcp."
        const val SERVICE_TYPE_LOCAL = "_glidedrop._tcp.local."
        const val PROTOCOL_VERSION = "3"

        const val TXT_KEY_ID = "id"
        const val TXT_KEY_NAME = "name"
        const val TXT_KEY_PLATFORM = "platform"
        const val TXT_KEY_FP = "fp"
        const val TXT_KEY_PORT = "port"
        const val TXT_KEY_VER = "ver"

        fun isMatchingServiceType(rawType: String?): Boolean {
            val clean = rawType?.trim()?.trimEnd('.')?.lowercase(Locale.US) ?: return false
            return clean == "_glidedrop._tcp" || clean == "_glidedrop._tcp.local"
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
    }

    private val nsdManager: NsdManager? =
        context.applicationContext.getSystemService(NsdManager::class.java)
    private val callbackExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "glidedrop-nsd").apply { isDaemon = true }
    }

    private val lock = Any()
    private val generation = AtomicInteger(0)
    private val advertisingActive = AtomicBoolean(false)
    private val discoveryActive = AtomicBoolean(false)

    @Volatile
    private var advertisedInstanceName: String? = null

    @Volatile
    private var registeredServiceName: String? = null

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private val peersById = ConcurrentHashMap<String, LanMdnsPeer>()
    private val instanceToPeerId = ConcurrentHashMap<String, String>()
    private val serviceInfoCallbacks = ConcurrentHashMap<String, Any>()

    // Sequential resolution queue for API < 34 where NsdManager rejects concurrent resolveService calls.
    private val pendingResolveQueue = ArrayDeque<NsdServiceInfo>()
    private val pendingResolveNames = HashSet<String>()
    private var isResolvingLegacy = false

    fun startAdvertising(
        deviceName: String,
        port: Int,
        tlsFingerprint: String,
        platform: String = "Android",
        ver: String = PROTOCOL_VERSION
    ) {
        val manager = nsdManager ?: return
        if (port !in 1..65535) return
        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(tlsFingerprint)
        if (!GlideDropProtocolCore.isValidSha256Fingerprint(normFp)) return

        stopAdvertising()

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

        val gen = generation.get()
        val regListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                if (generation.get() != gen) return
                registeredServiceName = serviceInfo.serviceName
                advertisingActive.set(true)
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                advertisingActive.set(false)
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                advertisingActive.set(false)
                registeredServiceName = null
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                advertisingActive.set(false)
            }
        }

        synchronized(lock) {
            advertisedInstanceName = instanceName
            registrationListener = regListener
            advertisingActive.set(true)
            runCatching {
                manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener)
            }.onFailure {
                advertisingActive.set(false)
                registrationListener = null
            }
        }
    }

    fun stopAdvertising() {
        val manager = nsdManager
        val listenerToUnregister: NsdManager.RegistrationListener?
        synchronized(lock) {
            listenerToUnregister = registrationListener
            registrationListener = null
            advertisingActive.set(false)
            advertisedInstanceName = null
            registeredServiceName = null
        }
        if (manager != null && listenerToUnregister != null) {
            runCatching { manager.unregisterService(listenerToUnregister) }
        }
    }

    fun startDiscovery() {
        val manager = nsdManager ?: return
        synchronized(lock) {
            if (discoveryActive.get()) return
            val gen = generation.incrementAndGet()
            val discListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    if (generation.get() == gen) {
                        discoveryActive.set(true)
                    }
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (generation.get() != gen || !discoveryActive.get()) return
                    if (!isMatchingServiceType(serviceInfo.serviceType)) return
                    if (isSelfServiceName(serviceInfo.serviceName)) return
                    resolveDiscoveredService(serviceInfo, gen)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    if (generation.get() != gen) return
                    handleServiceLost(serviceInfo.serviceName)
                }

                override fun onDiscoveryStopped(serviceType: String) {
                    discoveryActive.set(false)
                }

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    discoveryActive.set(false)
                    runCatching { manager.stopServiceDiscovery(this) }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    discoveryActive.set(false)
                }
            }
            discoveryListener = discListener
            discoveryActive.set(true)
            runCatching {
                manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener)
            }.onFailure {
                discoveryActive.set(false)
                discoveryListener = null
            }
        }
    }

    fun stopDiscovery() {
        val manager = nsdManager
        val discToStop: NsdManager.DiscoveryListener?
        synchronized(lock) {
            generation.incrementAndGet()
            discToStop = discoveryListener
            discoveryListener = null
            discoveryActive.set(false)
            pendingResolveQueue.clear()
            pendingResolveNames.clear()
            isResolvingLegacy = false
        }
        if (manager != null && discToStop != null) {
            runCatching { manager.stopServiceDiscovery(discToStop) }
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
    }

    fun getDiscoveredPeers(): List<LanMdnsPeer> =
        peersById.values.sortedWith(compareBy<LanMdnsPeer> { it.name.lowercase(Locale.US) }.thenBy { it.id })

    fun stop() {
        stopDiscovery()
        stopAdvertising()
    }

    override fun close() {
        stop()
        callbackExecutor.shutdownNow()
    }

    private fun isSelfServiceName(name: String?): Boolean {
        val n = name?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return n.equals(registeredServiceName, ignoreCase = true) ||
            n.equals(advertisedInstanceName, ignoreCase = true)
    }

    private fun resolveDiscoveredService(serviceInfo: NsdServiceInfo, gen: Int) {
        val manager = nsdManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val key = serviceInfo.serviceName ?: return
            if (serviceInfoCallbacks.containsKey(key)) return
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    serviceInfoCallbacks.remove(key)
                }

                override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                    if (generation.get() != gen || !discoveryActive.get()) return
                    handleResolvedService(updatedInfo)
                }

                override fun onServiceLost() {
                    if (generation.get() != gen) return
                    handleServiceLost(key)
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
            val key = serviceInfo.serviceName ?: return
            if (!pendingResolveNames.add(key)) return
            pendingResolveQueue.addLast(serviceInfo)
            drainLegacyResolveQueueLocked(gen)
        }
    }

    private fun drainLegacyResolveQueueLocked(gen: Int) {
        val manager = nsdManager ?: return
        if (isResolvingLegacy || generation.get() != gen || !discoveryActive.get()) return
        val next = pendingResolveQueue.pollFirst() ?: return
        val nextName = next.serviceName.orEmpty()
        pendingResolveNames.remove(nextName)
        isResolvingLegacy = true

        @Suppress("DEPRECATION")
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                synchronized(lock) {
                    isResolvingLegacy = false
                    drainLegacyResolveQueueLocked(gen)
                }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                if (generation.get() == gen && discoveryActive.get()) {
                    handleResolvedService(serviceInfo)
                }
                synchronized(lock) {
                    isResolvingLegacy = false
                    drainLegacyResolveQueueLocked(gen)
                }
            }
        }
        runCatching {
            @Suppress("DEPRECATION")
            manager.resolveService(next, resolveListener)
        }.onFailure {
            isResolvingLegacy = false
            drainLegacyResolveQueueLocked(gen)
        }
    }

    private fun handleResolvedService(serviceInfo: NsdServiceInfo) {
        val instanceName = serviceInfo.serviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (isSelfServiceName(instanceName)) return

        val txt = parseTxtAttributes(serviceInfo.attributes)
        val txtId = txt[TXT_KEY_ID]?.trim().orEmpty()
        val peerIdKey = txtId.ifEmpty { instanceName }
        if (localServiceId.isNotEmpty() && txtId == localServiceId) return

        val rawFp = txt[TXT_KEY_FP].orEmpty()
        if (!GlideDropProtocolCore.isValidSha256Fingerprint(rawFp)) return
        val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(rawFp)

        val resolvedPort = serviceInfo.port.takeIf { it in 1..65535 }
            ?: txt[TXT_KEY_PORT]?.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: return

        val hostAddr = selectHostAddress(serviceInfo) ?: return
        val hostStr = hostAddr.hostAddress?.substringBefore('%') ?: return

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

    private fun handleServiceLost(rawInstanceName: String?) {
        val instanceName = rawInstanceName?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cb = serviceInfoCallbacks.remove(instanceName) as? NsdManager.ServiceInfoCallback
            if (cb != null) {
                runCatching { nsdManager?.unregisterServiceInfoCallback(cb) }
            }
        }
        val peerId = instanceToPeerId.remove(instanceName) ?: return
        val removed = peersById.remove(peerId)
        if (removed != null) {
            listener?.onPeerLost(peerId, instanceName)
        }
    }

    private fun selectHostAddress(serviceInfo: NsdServiceInfo): InetAddress? {
        val candidates: List<InetAddress> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            serviceInfo.hostAddresses
        } else {
            @Suppress("DEPRECATION")
            listOfNotNull(serviceInfo.host)
        }
        val usable = candidates.filter {
            !it.isLoopbackAddress && !it.isAnyLocalAddress && !it.isMulticastAddress
        }
        return usable.firstOrNull { it is Inet4Address } ?: usable.firstOrNull()
    }
}
