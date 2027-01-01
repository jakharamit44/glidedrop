package io.github.jakharamit44.glidedrop

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

class ProtocolAvailabilityResolver(
    private val tcpReachableProbe: (host: String, port: Int, timeoutMs: Int) -> Boolean = ::defaultTcpReachableProbe,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val usbProbeTimeoutMs: Int = DEFAULT_USB_PROBE_TIMEOUT_MS,
    private val lanProbeTimeoutMs: Int = DEFAULT_LAN_PROBE_TIMEOUT_MS,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val probeDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    companion object {
        const val DEFAULT_USB_PROBE_TIMEOUT_MS = 150
        const val DEFAULT_LAN_PROBE_TIMEOUT_MS = 200
        const val DEFAULT_CACHE_TTL_MS = 3_000L
        private const val MIN_USABLE_BLE_RSSI = -104
        private const val UNKNOWN_BLE_RSSI = -127
        private const val MAX_CACHE_ENTRIES = 256

        fun defaultTcpReachableProbe(host: String, port: Int, timeoutMs: Int): Boolean {
            if (host.isBlank() || port !in 1..65535 || timeoutMs <= 0) return false
            return try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host.trim(), port), timeoutMs)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    private data class CachedAvailability(
        val snapshot: PeerRouteSnapshot,
        val timestampMs: Long,
        val results: List<ProtocolAvailability>
    )

    private val cache = ConcurrentHashMap<String, CachedAvailability>()

    suspend fun resolve(
        snapshot: PeerRouteSnapshot,
        forceRefresh: Boolean = false
    ): List<ProtocolAvailability> {
        val nowMs = clockMs()
        if (!forceRefresh) {
            val cached = cache[snapshot.peerId]
            if (cached != null && cached.snapshot == snapshot) {
                val ageMs = nowMs - cached.timestampMs
                if (ageMs in 0L until cacheTtlMs) {
                    return cached.results
                }
            }
        }

        val probed = when (snapshot.protocolFamily) {
            PeerProtocolFamily.LOCALSEND_V2 -> listOf(
                withContext(probeDispatcher) { probeLocalSend(snapshot) }
            )
            PeerProtocolFamily.QUICK_SHARE -> listOf(
                withContext(probeDispatcher) { probeQuickShare(snapshot) }
            )
            PeerProtocolFamily.GLIDEDROP -> coroutineScope {
                val usb = async(probeDispatcher) { probeUsb(snapshot) }
                val lan = async(probeDispatcher) { probeLan(snapshot) }
                val p2p = async(probeDispatcher) { probeWifiDirect(snapshot) }
                val ble = async(probeDispatcher) { probeBle(snapshot) }
                listOf(usb.await(), lan.await(), p2p.await(), ble.await())
            }
        }
        val ranked = rankProtocolAvailability(probed)
        if (cache.size >= MAX_CACHE_ENTRIES) {
            pruneExpiredOrExcess(nowMs)
        }
        cache[snapshot.peerId] = CachedAvailability(
            snapshot = snapshot,
            timestampMs = clockMs(),
            results = ranked
        )
        return ranked
    }

    fun clearCache(peerId: String? = null) {
        if (peerId == null) {
            cache.clear()
        } else {
            cache.remove(peerId)
        }
    }

    private fun pruneExpiredOrExcess(nowMs: Long) {
        val it = cache.entries.iterator()
        while (it.hasNext()) {
            val ageMs = nowMs - it.next().value.timestampMs
            if (ageMs < 0L || ageMs >= cacheTtlMs) {
                it.remove()
            }
        }
        if (cache.size >= MAX_CACHE_ENTRIES) {
            cache.clear()
        }
    }

    private fun probeUsb(snapshot: PeerRouteSnapshot): ProtocolAvailability {
        val host = snapshot.usbHost?.trim().orEmpty()
        val port = snapshot.usbPort
        if (host.isNotEmpty() && port in 1..65535) {
            val reachable = tcpReachableProbe(host, port, usbProbeTimeoutMs)
            return if (reachable) {
                val detail = when {
                    !snapshot.usbInterface.isNullOrBlank() -> "USB link (${snapshot.usbInterface.trim()})"
                    !snapshot.usbSerial.isNullOrBlank() -> "ADB tunnel (${snapshot.usbSerial.trim()})"
                    else -> "$host:$port"
                }
                available(TransferProtocol.USB_CABLE, detail)
            } else {
                unavailable(TransferProtocol.USB_CABLE, "USB endpoint unreachable")
            }
        }
        val hasCableSignal = !snapshot.usbSerial.isNullOrBlank() ||
            !snapshot.usbInterface.isNullOrBlank() ||
            host.isNotEmpty()
        val reason = if (hasCableSignal) {
            "Enable USB debugging or USB tethering"
        } else {
            "No USB cable detected"
        }
        return unavailable(TransferProtocol.USB_CABLE, reason)
    }

    private fun probeLan(snapshot: PeerRouteSnapshot): ProtocolAvailability {
        if (!snapshot.localWifiConnected) {
            return unavailable(TransferProtocol.SAME_WIFI_LAN, "Wi-Fi disconnected")
        }
        if (!snapshot.onSameLanSubnet) {
            return unavailable(TransferProtocol.SAME_WIFI_LAN, "Different Wi-Fi network")
        }
        val host = snapshot.lanHost?.trim().orEmpty()
        val port = snapshot.lanPort
        if (host.isEmpty() || port !in 1..65535) {
            return unavailable(TransferProtocol.SAME_WIFI_LAN, "Device unreachable on local network")
        }
        return if (tcpReachableProbe(host, port, lanProbeTimeoutMs)) {
            val via = snapshot.lanDiscoveredVia.trim()
            val detail = if (via.isNotEmpty()) "$via · $host:$port" else "$host:$port"
            available(TransferProtocol.SAME_WIFI_LAN, detail)
        } else {
            unavailable(TransferProtocol.SAME_WIFI_LAN, "Device unreachable on local network")
        }
    }

    private fun probeWifiDirect(snapshot: PeerRouteSnapshot): ProtocolAvailability {
        if (snapshot.mobileHotspotBlockingP2p) {
            return unavailable(TransferProtocol.WIFI_DIRECT_5GHZ, "Turn off Mobile Hotspot for Direct 5 GHz")
        }
        if (!snapshot.p2pCapable) {
            return unavailable(TransferProtocol.WIFI_DIRECT_5GHZ, "Not supported between these devices")
        }
        if (!isInBluetoothRange(snapshot)) {
            return unavailable(TransferProtocol.WIFI_DIRECT_5GHZ, "Device out of Bluetooth range")
        }
        val detail = if (snapshot.bleRssi > UNKNOWN_BLE_RSSI) {
            "5 GHz Direct · ${snapshot.bleRssi} dBm"
        } else {
            "BLE-assisted 5 GHz Direct"
        }
        return available(TransferProtocol.WIFI_DIRECT_5GHZ, detail)
    }

    private fun probeBle(snapshot: PeerRouteSnapshot): ProtocolAvailability {
        if (snapshot.payloadBytes > BLE_MAX_PAYLOAD_BYTES) {
            return unavailable(TransferProtocol.BLE_L2CAP, "Files too large for Bluetooth")
        }
        val rssiOk = snapshot.bleRssi >= MIN_USABLE_BLE_RSSI || snapshot.bleRssi == UNKNOWN_BLE_RSSI
        if (snapshot.blePsm <= 0 || !rssiOk) {
            return unavailable(TransferProtocol.BLE_L2CAP, "Bluetooth off or out of range")
        }
        val detail = if (snapshot.bleRssi > UNKNOWN_BLE_RSSI) {
            "PSM ${snapshot.blePsm} · ${snapshot.bleRssi} dBm"
        } else {
            "PSM ${snapshot.blePsm}"
        }
        return available(TransferProtocol.BLE_L2CAP, detail)
    }

    private fun probeLocalSend(snapshot: PeerRouteSnapshot): ProtocolAvailability {
        if (snapshot.hasFolderItem) {
            return unavailable(TransferProtocol.LOCALSEND_HTTPS, "Nested folders unsupported by LocalSend")
        }
        if (!snapshot.localWifiConnected) {
            return unavailable(TransferProtocol.LOCALSEND_HTTPS, "Wi-Fi disconnected")
        }
        if (!snapshot.onSameLanSubnet) {
            return unavailable(TransferProtocol.LOCALSEND_HTTPS, "Different Wi-Fi network")
        }
        val host = snapshot.lanHost?.trim().orEmpty()
        val port = snapshot.localSendPort.takeIf { it in 1..65535 } ?: snapshot.lanPort
        if (host.isEmpty() || port !in 1..65535) {
            return unavailable(TransferProtocol.LOCALSEND_HTTPS, "LocalSend endpoint unreachable")
        }
        return if (tcpReachableProbe(host, port, lanProbeTimeoutMs)) {
            val scheme = if (snapshot.localSendHttps) "HTTPS" else "HTTP"
            available(TransferProtocol.LOCALSEND_HTTPS, "$scheme · $host:$port")
        } else {
            unavailable(TransferProtocol.LOCALSEND_HTTPS, "LocalSend device unreachable on local network")
        }
    }

    private fun probeQuickShare(snapshot: PeerRouteSnapshot): ProtocolAvailability {
        if (snapshot.hasFolderItem) {
            return unavailable(TransferProtocol.QUICK_SHARE_LAN, "Nested folders unsupported by Quick Share")
        }
        val host = snapshot.lanHost?.trim().orEmpty()
        val port = snapshot.quickSharePort.takeIf { it in 1..65535 } ?: snapshot.lanPort
        val hasLanTarget = snapshot.localWifiConnected &&
            snapshot.onSameLanSubnet &&
            host.isNotEmpty() &&
            port in 1..65535
        if (hasLanTarget && tcpReachableProbe(host, port, lanProbeTimeoutMs)) {
            return available(TransferProtocol.QUICK_SHARE_LAN, "$host:$port · 4-digit PIN verification")
        }
        val btMac = snapshot.quickShareBtMac?.trim().orEmpty()
        if (btMac.isNotEmpty()) {
            return available(TransferProtocol.QUICK_SHARE_LAN, "Bluetooth + Wi-Fi upgrade · 4-digit PIN")
        }
        if (!snapshot.localWifiConnected) {
            return unavailable(TransferProtocol.QUICK_SHARE_LAN, "Wi-Fi or Bluetooth Quick Share needed")
        }
        if (!snapshot.onSameLanSubnet) {
            return unavailable(TransferProtocol.QUICK_SHARE_LAN, "Different Wi-Fi network")
        }
        if (host.isEmpty() || port !in 1..65535) {
            return unavailable(TransferProtocol.QUICK_SHARE_LAN, "Quick Share endpoint unreachable")
        }
        return unavailable(TransferProtocol.QUICK_SHARE_LAN, "Quick Share device unreachable on local network")
    }

    private fun isInBluetoothRange(snapshot: PeerRouteSnapshot): Boolean {
        if (snapshot.bleRssi >= MIN_USABLE_BLE_RSSI) return true
        return snapshot.bleRssi == UNKNOWN_BLE_RSSI && snapshot.blePsm > 0
    }

    private fun available(protocol: TransferProtocol, detail: String): ProtocolAvailability =
        ProtocolAvailability(
            protocol = protocol,
            status = ProtocolStatus.AVAILABLE,
            speedBadge = protocol.defaultSpeedBadge(),
            detail = detail
        )

    private fun unavailable(protocol: TransferProtocol, reason: String): ProtocolAvailability =
        ProtocolAvailability(
            protocol = protocol,
            status = ProtocolStatus.UNAVAILABLE,
            speedBadge = protocol.defaultSpeedBadge(),
            unavailableReason = reason
        )
}
