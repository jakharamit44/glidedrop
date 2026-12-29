package io.github.jakharamit44.glidedrop

import androidx.compose.runtime.Immutable

const val USB_LOOPBACK_MTLS_PORT = 52389
const val USB_REVERSE_MTLS_PORT = 52390
const val GLIDEDROP_MDNS_SERVICE_TYPE = "_glidedrop._tcp."
const val BLE_MAX_PAYLOAD_BYTES = 16L * 1024L * 1024L

enum class TransferProtocol(
    val wireId: String,
    val displayName: String,
    val shortLabel: String
) {
    USB_CABLE("usb", "USB Cable", "USB"),
    SAME_WIFI_LAN("lan", "Same Wi-Fi", "Same Wi-Fi"),
    WIFI_DIRECT_5GHZ("p2p", "5 GHz Wi-Fi Direct", "5 GHz Direct"),
    BLE_L2CAP("ble", "Bluetooth LE", "Bluetooth"),
    LOCALSEND_HTTPS("localsend", "LocalSend", "LocalSend"),
    QUICK_SHARE_LAN("quickshare", "Quick Share", "Quick Share")
}

enum class ProtocolStatus { AVAILABLE, PROBING, UNAVAILABLE }

@Immutable
data class ProtocolAvailability(
    val protocol: TransferProtocol,
    val status: ProtocolStatus,
    val recommended: Boolean = false,
    val speedBadge: String = "",
    val detail: String = "",
    val unavailableReason: String? = null
)

@Immutable
data class PeerRouteSnapshot(
    val peerId: String,
    val peerName: String,
    val usbHost: String? = null,
    val usbPort: Int = 0,
    val usbSerial: String? = null,
    val usbInterface: String? = null,
    val lanHost: String? = null,
    val lanPort: Int = 0,
    val lanDiscoveredVia: String = "",
    val tlsFingerprint: String? = null,
    val p2pCapable: Boolean = false,
    val blePsm: Int = 0,
    val bleRssi: Int = -127,
    val mobileHotspotBlockingP2p: Boolean = false,
    val onSameLanSubnet: Boolean = false,
    val localWifiConnected: Boolean = false,
    val payloadBytes: Long = 0L,
    val localSendPort: Int = 0,
    val localSendHttps: Boolean = false,
    val localSendFingerprint: String? = null,
    val quickSharePort: Int = 0,
    val quickShareBtMac: String? = null,
    val protocolFamily: PeerProtocolFamily = PeerProtocolFamily.GLIDEDROP,
    val hasFolderItem: Boolean = false,
    val isTextOnlyPayload: Boolean = false
)

internal fun TransferProtocol.defaultSpeedBadge(): String = when (this) {
    TransferProtocol.USB_CABLE -> "Wired · Up to 5 Gbps"
    TransferProtocol.SAME_WIFI_LAN -> "5 GHz LAN · Up to 1 Gbps"
    TransferProtocol.WIFI_DIRECT_5GHZ -> "Direct 5 GHz · ~800 Mbps"
    TransferProtocol.BLE_L2CAP -> "Short Range · Small Files"
    TransferProtocol.LOCALSEND_HTTPS -> "LAN HTTPS · Cross-App"
    TransferProtocol.QUICK_SHARE_LAN -> "LAN / Bluetooth · Cross-App"
}

private fun ProtocolStatus.sortOrder(): Int = when (this) {
    ProtocolStatus.AVAILABLE -> 0
    ProtocolStatus.PROBING -> 1
    ProtocolStatus.UNAVAILABLE -> 2
}

fun rankProtocolAvailability(items: List<ProtocolAvailability>): List<ProtocolAvailability> {
    if (items.isEmpty()) return emptyList()
    val sorted = items.sortedWith(
        compareBy<ProtocolAvailability> { it.status.sortOrder() }
            .thenBy { it.protocol.ordinal }
    )
    return sorted.mapIndexed { index, item ->
        val isRecommended = index == 0 && item.status == ProtocolStatus.AVAILABLE
        if (item.recommended == isRecommended) item else item.copy(recommended = isRecommended)
    }
}

fun defaultProbingAvailability(
    protocolFamily: PeerProtocolFamily = PeerProtocolFamily.GLIDEDROP
): List<ProtocolAvailability> {
    val protocols = when (protocolFamily) {
        PeerProtocolFamily.GLIDEDROP -> listOf(
            TransferProtocol.USB_CABLE,
            TransferProtocol.SAME_WIFI_LAN,
            TransferProtocol.WIFI_DIRECT_5GHZ,
            TransferProtocol.BLE_L2CAP
        )
        PeerProtocolFamily.LOCALSEND_V2 -> listOf(TransferProtocol.LOCALSEND_HTTPS)
        PeerProtocolFamily.QUICK_SHARE -> listOf(TransferProtocol.QUICK_SHARE_LAN)
    }
    return protocols.map { protocol ->
        ProtocolAvailability(
            protocol = protocol,
            status = ProtocolStatus.PROBING,
            recommended = false,
            speedBadge = protocol.defaultSpeedBadge()
        )
    }
}
