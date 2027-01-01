package io.github.jakharamit44.glidedrop

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ContentValues
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import java.util.Base64
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pGroup
import android.os.Build
import android.os.Environment
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import java.security.cert.CertificateException
import javax.security.auth.x500.X500Principal

data class OutgoingUriSpec(
    val uri: Uri?,
    val relativePath: String? = null,
    val sizeBytes: Long = 0L,
    val isDirectory: Boolean = false
)

data class IncomingAskPrompt(
    val senderName: String,
    val summary: String,
    val fileNames: List<String> = emptyList(),
    val totalBytes: Long = 0L,
    val decision: CompletableDeferred<Boolean>,
    /** Non-null for Wi-Fi Direct connection requests: the code to compare with the sender's screen. */
    val verificationCode: String? = null,
    /** Set by the dialog's "Always allow this device" checkbox; only used for connection requests. */
    val rememberPeer: java.util.concurrent.atomic.AtomicBoolean? = null,
    val detailHint: String? = null,
    val isQuickShare: Boolean = false
)

/**
 * Pure P2P zero-router GlideDrop engine for Android <-> macOS:
 * - Direct BLE L2CAP CoC server & client (works with zero Wi-Fi / different networks)
 * - 5 GHz Wi-Fi Direct Autonomous Group (dynamic GO IP/prefix + HTTPS receiver)
 * - Zero Same-IP / LAN router mDNS dependency
 */
class GlideDropNode(private val context: Context) {

    typealias PinnedTlsTrustManager = GlideDropProtocolCore.PinnedTlsTrustManager

    internal typealias P2pSelfSignedClientTrustManager = GlideDropProtocolCore.SelfSignedClientTrustManager

    internal typealias HttpFramingException = GlideDropProtocolCore.HttpFramingException

    internal typealias HttpRequestHead = GlideDropProtocolCore.HttpRequestHead

    internal typealias PreparedOutgoingFiles = GlideDropProtocolCore.PreparedOutgoingFiles

    typealias EphemeralEcdhKeyPair = GlideDropProtocolCore.EphemeralEcdhKeyPair

    internal typealias W2p2SessionMaterial = GlideDropProtocolCore.W2p2SessionMaterial

    init {
        GlideDropCodec.platformStorageBytesProvider = ::platformAvailableStorageBytes
    }

    internal enum class WifiDirectPostTransferAction {
        PRESERVE_FOR_REUSE_AND_SCHEDULE_TEARDOWN,
        CLEAR_AND_STOP_GROUP_NOW,
        CLEAR_ONLY
    }

    companion object {
        private val LOG_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
        const val INCOMING_SESSION_TOKEN_TTL_MS = 300_000L
        const val MAX_INCOMING_SESSION_TOKENS = 4
        const val PEER_TTL_MS = 12_000L
        const val DESKTOP_DISCOVERY_UDP_PORT = 52388
        const val DESKTOP_PEER_TTL_MS = 30_000L
        private const val KEYSTORE_ALIAS = "glidedrop_ec_v2"
        val MAC_BLE_SERVICE_UUID: UUID = UUID.fromString("52300001-a12d-4000-8000-523a12d00001")
        val MAC_BLE_PSM_CHAR_UUID: UUID = UUID.fromString("52300002-a12d-4000-8000-523a12d00002")
        val P2P_BLE_SERVICE_UUID: UUID = UUID.fromString("52300003-a12d-4000-8000-523a12d00003")
        val P2P_BLE_PSM_CHAR_UUID: UUID = UUID.fromString("52300004-a12d-4000-8000-523a12d00004")
        val P2P_BLE_DATA_UUID: ParcelUuid by lazy { ParcelUuid.fromString("0000cafe-0000-1000-8000-00805f9b34fb") }
        val MAC_BLE_DATA_UUID: ParcelUuid by lazy { ParcelUuid.fromString("0000caff-0000-1000-8000-00805f9b34fb") }
        private val BLUETOOTH_BASE_UUID: UUID = UUID.fromString("00000000-0000-1000-8000-00805f9b34fb")
        const val MAX_ENCRYPTED_BLE_ARCHIVE_BYTES = 30_000_000L
        const val MAX_EXPANDED_BLE_ARCHIVE_BYTES = 100_000_000L
        const val MAX_BLE_AUTO_FALLBACK_BYTES = 5_000_000L
        const val MAX_UNENCRYPTED_BLE_ARCHIVE_BYTES = 1_800_000_000L
        const val MAX_BLE_META_BYTES = 1_048_576
        const val W2P2_JOIN_REPLY_TIMEOUT_MS = 100_000L
        /** Protocol: Android signals group readiness (OK) or PENDING within this time; the Mac waits longer (25 s). */
        const val WIFI_GROUP_READY_TIMEOUT_MS = 20_000
        /** Protocol: `PENDING\t<ms>` asks the Mac to resend W2P2 on the same channel after this delay. */
        const val W2P2_PENDING_RETRY_AFTER_MS = 2_000L
        const val MAX_W2P2_PENDING_REPLIES = 4
        const val ADRE_ACK_TIMEOUT_MS = 65_000L
        const val RECEIVER_CONFIRMATION_TIMEOUT_MS = 300_000
        const val MAX_HTTP_LINE_BYTES = 8_192
        const val MAX_HTTP_HEADER_LINES = 64
        const val MAX_HTTP_HEADER_BYTES = 16_384
        const val MAX_HTTP_META_BODY_BYTES = 1_048_576
        const val P2P_UPGRADE_MIN_BYTES = 4_194_304L
        internal const val TREE_ZIP_ARCHIVE_THRESHOLD = 5_000L
        internal const val ASYNC_WRITE_BEHIND_MIN_BYTES = 2_097_152L // 2 MiB

        internal fun shouldArchiveLargeTreeToZip(declaredTreeFiles: Long): Boolean =
            declaredTreeFiles > TREE_ZIP_ARCHIVE_THRESHOLD

        internal fun openZeroCompressionZipStream(out: OutputStream): ZipOutputStream =
            ZipOutputStream(BufferedOutputStream(out, 1_048_576)).apply {
                setMethod(ZipOutputStream.DEFLATED)
                setLevel(Deflater.NO_COMPRESSION)
            }

        internal fun summarizeReceivedFolderItems(received: List<ReceivedItem>): List<ReceivedItem> {
            if (received.size <= 25 && received.none { '/' in it.title }) return received
            val folders = LinkedHashMap<String, MutableList<ReceivedItem>>()
            val out = ArrayList<ReceivedItem>()
            for (item in received) {
                if (item.title.contains("/ (")) {
                    out.add(item)
                    continue
                }
                val slash = item.title.indexOf('/')
                if (slash > 0) {
                    folders.getOrPut(item.title.substring(0, slash)) { ArrayList() }.add(item)
                } else {
                    out.add(item)
                }
            }
            for ((folder, children) in folders) {
                val first = children.first()
                out.add(
                    first.copy(
                        title = "$folder/ (${children.size} files)",
                        sizeBytes = children.sumOf { it.sizeBytes }
                    )
                )
            }
            return out
        }

        internal fun shouldAllowBleAutoFallback(totalRawBytes: Long, hasEntries: Boolean): Boolean {
            return !hasEntries || totalRawBytes <= MAX_BLE_AUTO_FALLBACK_BYTES
        }

        internal fun shouldRetryMacTransferAfterFailure(
            failedClosed: Boolean,
            transferCancelled: Boolean
        ): Boolean = !failedClosed && !transferCancelled

        internal fun shouldSuppressLanPeerForLiveBle(
            isMacPlatform: Boolean,
            hasLiveBleMacPeer: Boolean
        ): Boolean = isMacPlatform && hasLiveBleMacPeer

        internal fun shouldRemoveDesktopPeerOnLiveBle(
            peerId: String,
            peerName: String
        ): Boolean = peerId.startsWith("desktop-") && peerName.endsWith("(macOS)", ignoreCase = true)

        internal fun hasOtherMatchingPeerForUsbReverse(
            discoveredPeers: Collection<GlideDropPeer>,
            peerFingerprints: Map<String, String>,
            lanRoutePeerIdForFp: String?,
            fp: String,
            remoteModel: String
        ): Boolean = discoveredPeers.any { p ->
            if (p.id == "usb-reverse") return@any false
            val pFp = peerFingerprints[p.id] ?: peerFingerprints[p.host]
            pFp.equals(fp, ignoreCase = true) ||
                (lanRoutePeerIdForFp != null && lanRoutePeerIdForFp == p.id) ||
                ((p.id.startsWith("ble-") || p.id.startsWith("ping-")) && remoteModel.contains("mac", ignoreCase = true))
        }

        internal fun resolveEffectiveDesktopTransportMode(
            peerId: String,
            requestedProtocol: TransferProtocol?
        ): TransferProtocol? = requestedProtocol ?: if (peerId == "usb-reverse") TransferProtocol.USB_CABLE else null

        internal fun isAllowedDesktopTransferTarget(
            targetHost: String,
            peerId: String,
            transportMode: TransferProtocol?,
            activeP2pSubnets: List<Pair<ByteArray, Int>> = emptyList(),
            isUsbNcmHost: Boolean = false,
            localSubnets: List<Pair<ByteArray, Int>> = emptyList()
        ): Boolean {
            val effectiveMode = resolveEffectiveDesktopTransportMode(peerId, transportMode)
            val isUsbMode = effectiveMode == TransferProtocol.USB_CABLE
            val isLoopbackUsb = isUsbMode && targetHost == "127.0.0.1"
            return isLoopbackUsb ||
                (isUsbMode && isUsbNcmHost) ||
                isValidPeerTransferIp(targetHost, activeP2pSubnets) ||
                isValidLanSubnetTransferIp(targetHost, localSubnets)
        }

        internal fun computeUnicastSubnetSweepTargets(localSubnets: List<Pair<ByteArray, Int>>): List<InetAddress> {
            data class Candidate(
                val prio: Int,
                val base24: Int,
                val selfIp: Int,
                val prefix: Int,
                val isP2pGo: Boolean
            )
            val rawCandidates = ArrayList<Candidate>()
            for ((bytes, prefix) in localSubnets) {
                if (bytes.size != 4 || prefix !in 8..30) continue
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                val b3 = bytes[3].toInt() and 0xFF
                if (b0 == 0 || b0 == 127 || b0 >= 224) continue
                if (b0 == 169 && b1 == 254) continue
                val isP2pGo = (b0 == 192 && b1 == 168 && b2 == 49)
                val prio = when {
                    b0 == 192 && b1 == 168 -> 0
                    b0 == 10 -> 1
                    b0 == 172 && b1 in 16..31 -> 2
                    else -> 3
                }
                val ipInt = (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
                val base24 = ipInt and 0xFFFFFF00.toInt()
                rawCandidates.add(Candidate(prio, base24, ipInt, prefix, isP2pGo))
            }
            val hasNonP2pLan = rawCandidates.any { !it.isP2pGo }
            val filtered = if (hasNonP2pLan) rawCandidates.filter { !it.isP2pGo } else rawCandidates
            val sorted = filtered.sortedWith(compareBy({ it.prio }, { it.base24 }, { it.selfIp }))

            val seenBlocks = HashSet<Int>()
            val result = ArrayList<InetAddress>(256)
            for (cand in sorted) {
                if (!seenBlocks.add(cand.base24)) continue
                if (seenBlocks.size > 2) break
                val (start, endExcl) = if (cand.prefix >= 24) {
                    val mask = -1 shl (32 - cand.prefix)
                    val net = cand.selfIp and mask
                    val bcast = cand.selfIp or mask.inv()
                    (net + 1) to bcast
                } else {
                    (cand.base24 + 1) to (cand.base24 + 255)
                }
                var host = start
                while (host < endExcl) {
                    if (host != cand.selfIp) {
                        val b = byteArrayOf(
                            ((host ushr 24) and 0xFF).toByte(),
                            ((host ushr 16) and 0xFF).toByte(),
                            ((host ushr 8) and 0xFF).toByte(),
                            (host and 0xFF).toByte()
                        )
                        runCatching { InetAddress.getByAddress(b) }.getOrNull()?.let { result.add(it) }
                    }
                    host++
                }
            }
            return result
        }

        internal fun resolveWifiDirectPostTransferAction(
            txSuccess: Boolean,
            transferCancelled: Boolean,
            isP2pHost: Boolean,
            hasWifiDirectCreds: Boolean
        ): WifiDirectPostTransferAction {
            return when {
                txSuccess && !transferCancelled && isP2pHost ->
                    WifiDirectPostTransferAction.PRESERVE_FOR_REUSE_AND_SCHEDULE_TEARDOWN
                isP2pHost || hasWifiDirectCreds ->
                    WifiDirectPostTransferAction.CLEAR_AND_STOP_GROUP_NOW
                else ->
                    WifiDirectPostTransferAction.CLEAR_ONLY
            }
        }

        internal data class W2P2JoinReplyParsed(
            val macIp: String,
            val macRxPort: Int,
            val udpKeepalivePort: Int
        )

        internal data class MacBleAdvParsed(
            val hasMacService: Boolean,
            val psm: Int,
            val displayName: String
        )

        internal fun parseStrictIpv4Bytes(raw: String): ByteArray? {
            val parts = raw.split('.')
            if (parts.size != 4) return null
            val out = ByteArray(4)
            for (i in 0 until 4) {
                val tok = parts[i]
                if (tok.isEmpty() || tok.length > 3 || !tok.all { it in '0'..'9' }) return null
                val v = tok.toIntOrNull() ?: return null
                if (v !in 0..255) return null
                out[i] = v.toByte()
            }
            return out
        }

        internal fun parseNumericIpBytes(rawIp: String): ByteArray? {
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
                EmbeddedProxyServer.parseIpv6Literal(zoneStripped)
            } else {
                parseStrictIpv4Bytes(zoneStripped)
            }
        }

        internal fun computeNetworkCidr(ip: String, prefixLen: Int): String? {
            if (prefixLen <= 0) return null
            val raw = parseNumericIpBytes(ip) ?: return null
            val addr = EmbeddedProxyServer.unwrapMappedIpv4Bytes(raw)
            val maxBits = addr.size * 8
            if (prefixLen > maxBits) return null
            val masked = addr.copyOf()
            for (i in masked.indices) {
                val bitStart = i * 8
                val keepBits = (prefixLen - bitStart).coerceIn(0, 8)
                val mask = if (keepBits == 0) 0 else (0xFF shl (8 - keepBits)) and 0xFF
                masked[i] = (masked[i].toInt() and mask).toByte()
            }
            val netStr = runCatching { InetAddress.getByAddress(masked).hostAddress }.getOrNull()
                ?: return null
            return "$netStr/$prefixLen"
        }

        internal fun computeIpv4BroadcastAddress(ipBytes: ByteArray, prefixLen: Int): InetAddress? {
            val addr = EmbeddedProxyServer.unwrapMappedIpv4Bytes(ipBytes)
            if (addr.size != 4 || prefixLen !in 1..30) return null
            val ipInt = ((addr[0].toInt() and 0xFF) shl 24) or
                ((addr[1].toInt() and 0xFF) shl 16) or
                ((addr[2].toInt() and 0xFF) shl 8) or
                (addr[3].toInt() and 0xFF)
            val mask = -1 shl (32 - prefixLen)
            val bcastInt = ipInt or mask.inv()
            val out = byteArrayOf(
                ((bcastInt ushr 24) and 0xFF).toByte(),
                ((bcastInt ushr 16) and 0xFF).toByte(),
                ((bcastInt ushr 8) and 0xFF).toByte(),
                (bcastInt and 0xFF).toByte()
            )
            return runCatching {
                InetAddress.getByAddress(out).takeIf { !it.isLoopbackAddress && !it.isAnyLocalAddress }
            }.getOrNull()
        }

        internal fun parseCidr(cidr: String): Pair<ByteArray, Int>? {
            val parts = cidr.trim().split('/')
            if (parts.size != 2) return null
            val ipBytes = parseNumericIpBytes(parts[0]) ?: return null
            val addr = EmbeddedProxyServer.unwrapMappedIpv4Bytes(ipBytes)
            val prefix = parts[1].toIntOrNull() ?: return null
            if (prefix !in 1..(addr.size * 8)) return null
            return addr to prefix
        }

        internal fun isIpInCidrList(ip: String, cidrs: List<Pair<ByteArray, Int>>): Boolean {
            val raw = parseNumericIpBytes(ip) ?: return false
            return cidrs.any { (net, prefix) -> EmbeddedProxyServer.matchesCidr(raw, net, prefix) }
        }

        fun isValidPeerTransferIp(
            ip: String,
            activeP2pSubnets: List<Pair<ByteArray, Int>> = emptyList()
        ): Boolean {
            val raw = parseNumericIpBytes(ip) ?: return false
            val bytes = EmbeddedProxyServer.unwrapMappedIpv4Bytes(raw)
            if (EmbeddedProxyServer.isLoopbackBytes(bytes)) return false
            if (bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                if (b0 == 0 || b0 == 127 || b0 >= 224) return false
                if (activeP2pSubnets.any { (net, prefix) -> EmbeddedProxyServer.matchesCidr(bytes, net, prefix) }) {
                    return true
                }
                if (b0 == 169 && b1 == 254) return false
                if (b0 == 10) return true
                if (b0 == 172 && b1 in 16..31) return true
                if (b0 == 192 && b1 == 168) return true
                return false
            }
            if (bytes.size == 16) {
                if (bytes.all { it == 0.toByte() }) return false
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                if (b0 == 0xFF) return false // multicast
                if (activeP2pSubnets.any { (net, prefix) -> EmbeddedProxyServer.matchesCidr(bytes, net, prefix) }) {
                    return true
                }
                if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // fe80::/10 link-local
                if ((b0 and 0xFE) == 0xFC) return true // fc00::/7 ULA
                return false
            }
            return false
        }

        /**
         * Validates a non-zero, non-loopback, non-link-local, non-multicast/reserved unicast IP
         * against an explicit list of locally attached subnets (e.g. non-RFC1918 Wi-Fi or active P2P).
         */
        fun isValidLanSubnetTransferIp(
            ip: String,
            allowedSubnets: List<Pair<ByteArray, Int>> = emptyList()
        ): Boolean {
            if (allowedSubnets.isEmpty()) return false
            val raw = parseNumericIpBytes(ip) ?: return false
            val bytes = EmbeddedProxyServer.unwrapMappedIpv4Bytes(raw)
            if (EmbeddedProxyServer.isLoopbackBytes(bytes)) return false
            if (bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                if (b0 == 0 || b0 == 127 || b0 >= 224) return false
                if (b0 == 169 && b1 == 254) return false
                return isIpInCidrList(ip, allowedSubnets) ||
                    allowedSubnets.any { (net, prefix) -> EmbeddedProxyServer.matchesCidr(bytes, net, prefix) }
            }
            if (bytes.size == 16) {
                if (bytes.all { it == 0.toByte() }) return false
                val b0 = bytes[0].toInt() and 0xFF
                if (b0 == 0xFF) return false
                return isIpInCidrList(ip, allowedSubnets)
            }
            return false
        }

        fun isReceiverClientAllowed(
            remoteIp: String,
            activeP2pSubnets: List<Pair<ByteArray, Int>> = emptyList(),
            allowLoopback: Boolean = false
        ): Boolean {
            val raw = parseNumericIpBytes(remoteIp) ?: return false
            val addr = runCatching { InetAddress.getByAddress(raw) }.getOrNull() ?: return false
            return EmbeddedProxyServer.isClientAllowed(addr, activeP2pSubnets, allowLoopback)
        }

        @Suppress("UNUSED_PARAMETER")
        fun isReceiverRequestClientAllowed(
            remoteIp: String,
            activeP2pSubnets: List<Pair<ByteArray, Int>> = emptyList(),
            hasActiveSessionToken: Boolean = false,
            allowLoopback: Boolean = false
        ): Boolean {
            // A bearer token authenticates the peer, never a non-P2P route.
            return isReceiverClientAllowed(remoteIp, activeP2pSubnets, allowLoopback)
        }

        internal fun isReceiverEndpointAllowed(
            remoteIp: String,
            localIp: String,
            groupOwnerIp: String,
            subnets: List<Pair<ByteArray, Int>>
        ): Boolean {
            val owner = parseNumericIpBytes(groupOwnerIp) ?: return false
            val local = parseNumericIpBytes(localIp) ?: return false
            return owner.contentEquals(local) && isReceiverRequestClientAllowed(remoteIp, subnets)
        }

        internal fun connectWithP2pBinding(socket: Socket, target: InetSocketAddress, bind: (Socket) -> Unit) {
            bind(socket)
            socket.connect(target, 2500)
        }

        internal fun resolveP2pBindLocalAddress(
            goIp: String,
            prefixLen: Int,
            targetHost: String
        ): InetAddress? {
            val cleanGoIp = goIp.trim().substringBefore('%')
            if (cleanGoIp.isEmpty() || prefixLen <= 0) return null
            val raw = parseNumericIpBytes(cleanGoIp) ?: return null
            val addrBytes = EmbeddedProxyServer.unwrapMappedIpv4Bytes(raw)
            if (addrBytes.size != 4 && addrBytes.size != 16) return null
            if (addrBytes.all { it == 0.toByte() }) return null
            if (EmbeddedProxyServer.isLoopbackBytes(addrBytes)) return null
            if (addrBytes.size == 4) {
                val b0 = addrBytes[0].toInt() and 0xFF
                val b1 = addrBytes[1].toInt() and 0xFF
                if (b0 == 0 || b0 == 127 || b0 >= 224 || (b0 == 169 && b1 == 254)) return null
            }
            val cidr = computeNetworkCidr(cleanGoIp, prefixLen)?.let { parseCidr(it) } ?: return null
            if (!isIpInCidrList(targetHost, listOf(cidr))) return null
            return runCatching {
                val addr = InetAddress.getByAddress(addrBytes)
                if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress) null else addr
            }.getOrNull()
        }

        internal fun prepareOutgoingFiles(entries: List<GlideDropCodec.OutgoingEntry>) =
            GlideDropProtocolCore.prepareOutgoingFiles(entries)

        internal fun copyForPublication(
            input: InputStream,
            output: OutputStream,
            checkActive: () -> Unit,
            onProgress: (Long) -> Unit = {}
        ) {
            val buffer = ByteArray(1_048_576)
            var copied = 0L
            while (true) {
                checkActive()
                val n = input.read(buffer)
                checkActive()
                if (n < 0) return
                output.write(buffer, 0, n)
                copied += n
                checkActive()
                onProgress(copied)
            }
        }

        internal fun approvedReceiveFiles(metadata: Map<String, Any?>): List<GlideDropCodec.ApprovedFile> {
            val approved = GlideDropProtocolCore.approvedReceiveFiles(metadata)
            for (f in approved) {
                if (!f.isDirectory && !f.isTreeRoot && f.size == null) {
                    throw IOException("Missing file size for ${f.name}")
                }
            }
            return approved
        }

        internal fun parseJoinReply(replyLine: String): W2P2JoinReplyParsed? {
            if (!replyLine.startsWith("OK ") && !replyLine.startsWith("OK\t")) return null
            val tokens = replyLine.drop(3).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val macIp = tokens.getOrNull(0) ?: return null
            // Ports are runtime-assigned by the Mac and must be present; no compiled-in fallback.
            val macRxPort = tokens.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val udpKeepalivePort = tokens.getOrNull(2)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return W2P2JoinReplyParsed(macIp, macRxPort, udpKeepalivePort)
        }

        internal fun parseMacBleAdvertisement(
            serviceUuids: List<UUID>,
            macDataBytes: ByteArray?,
            deviceName: String
        ): MacBleAdvParsed {
            val hasMacServiceUuid = serviceUuids.any { it == MAC_BLE_SERVICE_UUID }
            val hasMacData = macDataBytes != null && macDataBytes.size >= 2
            if (!hasMacServiceUuid && !hasMacData) {
                return MacBleAdvParsed(hasMacService = false, psm = 0, displayName = "MacBook Pro")
            }

            var parsedPsm = 0
            var remoteDisplayName = "MacBook Pro"
            if (macDataBytes != null && macDataBytes.size >= 2) {
                val p = (macDataBytes[0].toInt() and 0xFF) or ((macDataBytes[1].toInt() and 0xFF) shl 8)
                if (p > 0) parsedPsm = p
                if (macDataBytes.size > 2) {
                    val decoded = String(macDataBytes, 2, macDataBytes.size - 2, StandardCharsets.UTF_8).trim()
                    if (decoded.isNotEmpty()) remoteDisplayName = decoded
                }
            }
            if (deviceName.startsWith("AD-")) {
                val rest = deviceName.removePrefix("AD-").trim()
                val psmPart = rest.substringBefore('-')
                if (parsedPsm <= 0) {
                    parsedPsm = psmPart.toIntOrNull()?.takeIf { it > 0 } ?: 0
                }
                val customLabel = rest.substringAfter('-', "").trim()
                if (customLabel.isNotEmpty() && remoteDisplayName == "MacBook Pro") {
                    remoteDisplayName = customLabel
                }
            }
            if (parsedPsm <= 0) {
                for (uuid in serviceUuids) {
                    val isSig16Bit = uuid.leastSignificantBits == BLUETOOTH_BASE_UUID.leastSignificantBits &&
                        (uuid.mostSignificantBits and 0xFFFF_0000_FFFF_FFFFuL.toLong()) == BLUETOOTH_BASE_UUID.mostSignificantBits
                    if (!isSig16Bit) continue
                    val u16 = ((uuid.mostSignificantBits ushr 32) and 0xFFFFL).toInt()
                    if ((u16 and 0xFF00) == 0xAD00 && (u16 and 0xFF) > 0) {
                        parsedPsm = u16 and 0xFF
                        break
                    }
                }
            }
            return MacBleAdvParsed(hasMacService = true, psm = parsedPsm, displayName = remoteDisplayName)
        }

        internal data class IncomingSessionTokenState(
            val expiresAtMs: Long,
            var preApprovedTransfer: Boolean = false,
            val peerTlsFingerprint: String? = null
        )

        internal fun shouldRefreshMacPeerWithoutGatt(parsedPsm: Int): Boolean {
            return parsedPsm > 0
        }

        internal fun isValidSessionBearerTokenState(
            presented: String?,
            activeTokens: Map<String, IncomingSessionTokenState>,
            verifiedClientTlsFingerprint: String? = null,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            val clean = presented?.trim()?.lowercase(java.util.Locale.US).orEmpty()
            if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return false
            val presentedBytes = clean.toByteArray(StandardCharsets.US_ASCII)
            var matchedEntry: IncomingSessionTokenState? = null
            for ((tok, state) in activeTokens) {
                if (state.expiresAtMs > nowMs && tok.length == 64) {
                    if (MessageDigest.isEqual(presentedBytes, tok.toByteArray(StandardCharsets.US_ASCII))) {
                        matchedEntry = state
                    }
                }
            }
            val entry = matchedEntry ?: return false
            val expectedFp = entry.peerTlsFingerprint?.takeIf { it.isNotBlank() }
                ?.let { normalizeTlsFingerprint(it) }
            if (expectedFp != null) {
                val actualFp = verifiedClientTlsFingerprint?.takeIf { isValidSha256Fingerprint(it) }
                    ?.let { normalizeTlsFingerprint(it) }
                    ?: return false
                return MessageDigest.isEqual(
                    actualFp.toByteArray(StandardCharsets.US_ASCII),
                    expectedFp.toByteArray(StandardCharsets.US_ASCII)
                )
            }
            return true
        }

        internal fun isValidSessionBearerToken(
            presented: String?,
            activeTokens: Map<String, Long>,
            nowMs: Long = System.currentTimeMillis()
        ): Boolean {
            val clean = presented?.trim()?.lowercase(java.util.Locale.US).orEmpty()
            if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return false
            val presentedBytes = clean.toByteArray(StandardCharsets.US_ASCII)
            var matched = false
            for ((tok, expiresAtMs) in activeTokens) {
                if (expiresAtMs > nowMs && tok.length == 64) {
                    if (MessageDigest.isEqual(presentedBytes, tok.toByteArray(StandardCharsets.US_ASCII))) {
                        matched = true
                    }
                }
            }
            return matched
        }

        internal fun isOrConsumePreApprovedSessionBearerToken(
            presented: String?,
            activeTokens: Map<String, IncomingSessionTokenState>,
            trustedPeerFingerprints: Set<String> = emptySet(),
            nowMs: Long = System.currentTimeMillis(),
            verifiedClientTlsFingerprint: String? = null
        ): Boolean {
            val clean = presented?.trim()?.lowercase(java.util.Locale.US).orEmpty()
            if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return false
            val presentedBytes = clean.toByteArray(StandardCharsets.US_ASCII)
            var matchedEntry: IncomingSessionTokenState? = null
            for ((tok, state) in activeTokens) {
                if (state.expiresAtMs > nowMs && tok.length == 64) {
                    if (MessageDigest.isEqual(presentedBytes, tok.toByteArray(StandardCharsets.US_ASCII))) {
                        matchedEntry = state
                    }
                }
            }
            val entry = matchedEntry ?: return false
            val expectedFp = entry.peerTlsFingerprint?.let { normalizeTlsFingerprint(it) }.orEmpty()
            val verifiedClientFp = verifiedClientTlsFingerprint?.takeIf { isValidSha256Fingerprint(it) }
                ?.let { normalizeTlsFingerprint(it) }.orEmpty()
            val isTrusted = expectedFp.isNotEmpty() &&
                verifiedClientFp.isNotEmpty() &&
                MessageDigest.isEqual(
                    verifiedClientFp.toByteArray(StandardCharsets.US_ASCII),
                    expectedFp.toByteArray(StandardCharsets.US_ASCII)
                ) &&
                expectedFp in trustedPeerFingerprints
            if (isTrusted) return true
            if (entry.preApprovedTransfer) {
                entry.preApprovedTransfer = false
                return true
            }
            return false
        }

        fun isValidBleFrameBounds(metaLen: Int, archiveLen: Int, isEncryptedBle: Boolean): Boolean {
            if (metaLen <= 0 || metaLen > MAX_BLE_META_BYTES) return false
            if (archiveLen < 0) return false
            if (isEncryptedBle && archiveLen.toLong() > MAX_ENCRYPTED_BLE_ARCHIVE_BYTES) return false
            if (!isEncryptedBle && archiveLen.toLong() > MAX_UNENCRYPTED_BLE_ARCHIVE_BYTES) return false
            return true
        }

        fun calculateAggregateStagedBytes(sizes: Iterable<Long>): Long {
            return sizes.sumOf { it.coerceAtLeast(0L) }
        }

        fun formatMultiFileDisplayLabel(firstFileName: String, totalCount: Int): String {
            return if (totalCount > 1) "$firstFileName (+${totalCount - 1} more)" else firstFileName
        }

        fun defaultHardwareName(): String {
            val mfr = Build.MANUFACTURER?.trim().orEmpty().replaceFirstChar { it.uppercase() }
            val mod = Build.MODEL?.trim().orEmpty()
            val combined = if (mod.startsWith(mfr, ignoreCase = true)) mod else "$mfr $mod".trim()
            return combined.ifEmpty { "Android Device" }
        }

        fun generateEphemeralEcdhKeyPair() = GlideDropProtocolCore.generateEphemeralEcdhKeyPair()

        fun deriveEcdhRawSecret(privateKey: PrivateKey, peerPublicKeyDer: ByteArray): ByteArray =
            GlideDropProtocolCore.deriveEcdhRawSecret(privateKey, peerPublicKeyDer)

        fun deriveBleFrameKey(privateKey: PrivateKey, peerPublicKeyDer: ByteArray): ByteArray {
            val rawSecret = deriveEcdhRawSecret(privateKey, peerPublicKeyDer)
            try {
                val md = MessageDigest.getInstance("SHA-256")
                md.update(rawSecret)
                md.update("GlideDrop-v2-BleFrameKey".toByteArray(StandardCharsets.UTF_8))
                return md.digest()
            } finally {
                rawSecret.fill(0)
            }
        }

        // ---- W2P2 protocol v3: HKDF-SHA256 bound to both keys, both TLS fingerprints and a session id ----

        /**
         * v3 request: `W2P2\t3\t<initiatorPub>\t<initiatorTlsFp>\t<sessionIdHex>`.
         * v3 reply:   `OK\t<responderPub>\t<responderTlsFp>[\t<encryptedCreds>]`.
         * Peers speaking an older version are refused with `NO\tUPDATE\t3` (no silent downgrade).
         */
        const val W2P2_PROTOCOL_VERSION = 3
        const val W2P2_SESSION_ID_BYTES = 16

        internal class W2p2Request(
            val version: Int,
            val pubB64: String,
            val tlsFingerprint: String?,
            val sessionId: ByteArray?,
            val certDerB64: String? = null,
            val identitySigB64: String? = null
        )

        /** Parses the tab-separated body that follows the `W2P2` magic. */
        internal fun parseW2p2Request(line: String): W2p2Request {
            val parts = line.trim().split('\t').map { it.trim() }.filter { it.isNotEmpty() }
            val v = parts.firstOrNull()?.toIntOrNull()
            return when {
                parts.size >= 4 && v != null && v >= 3 ->
                    W2p2Request(v, parts[1], parts[2], hexToBytesOrNull(parts[3]), parts.getOrNull(4), parts.getOrNull(5))
                parts.size >= 3 && (v == 1 || v == 2) -> W2p2Request(v, parts[1], parts[2], null)
                parts.size >= 2 -> W2p2Request(1, parts[0], parts[1], null)
                else -> W2p2Request(1, parts.firstOrNull().orEmpty(), null, null)
            }
        }

        const val W2P2_ID_PROOF_DOMAIN = "GlideDrop-W2P2-IdProof"
        const val W2P2_REPLY_PROOF_DOMAIN = "GlideDrop-W2P2-ReplyProof"

        internal enum class W2p2ReplyAuthOutcome {
            TRUSTED_VERIFIED,
            PROMPT_REQUIRED_VERIFIED,
            REJECT_INVALID_PROOF
        }

        internal fun verifyW2p2IdentityProof(
            req: W2p2Request,
            expectedDomain: String = W2P2_ID_PROOF_DOMAIN
        ): Boolean = GlideDropProtocolCore.verifyW2p2IdentityProof(
            version = req.version,
            pubB64 = req.pubB64,
            tlsFingerprint = req.tlsFingerprint,
            sessionId = req.sessionId,
            certDerB64 = req.certDerB64,
            identitySigB64 = req.identitySigB64,
            expectedDomain = expectedDomain
        )

        internal fun verifyW2p2ReplyIdentityProof(
            macPubB64: String,
            rawPin: String,
            sessionId: ByteArray,
            certDerB64: String?,
            sigB64: String?
        ): Boolean {
            val req = W2p2Request(
                version = W2P2_PROTOCOL_VERSION,
                pubB64 = macPubB64,
                tlsFingerprint = rawPin,
                sessionId = sessionId,
                certDerB64 = certDerB64,
                identitySigB64 = sigB64
            )
            return verifyW2p2IdentityProof(req, expectedDomain = W2P2_REPLY_PROOF_DOMAIN)
        }

        internal fun evaluateW2p2OutgoingReply(
            macPubB64: String,
            rawPin: String,
            sessionId: ByteArray,
            certDerB64: String?,
            sigB64: String?,
            isTrustedPeerFn: (String?) -> Boolean,
            autoAccept: Boolean
        ): W2p2ReplyAuthOutcome {
            if (macPubB64.isBlank() || !isValidSha256Fingerprint(rawPin) || sessionId.size != W2P2_SESSION_ID_BYTES) {
                return W2p2ReplyAuthOutcome.REJECT_INVALID_PROOF
            }
            val cleanCert = certDerB64?.trim()?.takeIf { it.isNotEmpty() }
            val cleanSig = sigB64?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanCert == null || cleanSig == null ||
                !verifyW2p2ReplyIdentityProof(macPubB64, rawPin, sessionId, cleanCert, cleanSig)
            ) {
                return W2p2ReplyAuthOutcome.REJECT_INVALID_PROOF
            }
            return if (autoAccept || isTrustedPeerFn(rawPin)) {
                W2p2ReplyAuthOutcome.TRUSTED_VERIFIED
            } else {
                W2p2ReplyAuthOutcome.PROMPT_REQUIRED_VERIFIED
            }
        }

        internal fun sanitizeUiText(raw: String?, maxLen: Int = 120, fallback: String = ""): String =
            GlideDropProtocolCore.sanitizeUiText(raw, maxLen, fallback)

        internal fun isTrustedPeerAutoAccept(
            autoAccept: Boolean,
            fingerprint: String?,
            isTrustedPeerFn: (String?) -> Boolean
        ): Boolean = autoAccept && isTrustedPeerFn(fingerprint)

        internal fun sanitizeHistoryField(raw: String?): String =
            sanitizeUiText(raw, maxLen = 512, fallback = "")

        internal fun canClaimPendingMacTx(
            targetPeerAddress: String?,
            remoteAddress: String?,
            transferCancelled: Boolean
        ): Boolean {
            if (transferCancelled) return false
            val target = targetPeerAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val remote = remoteAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            return target.equals(remote, ignoreCase = true)
        }

        internal fun buildServerTrustManagers(): Array<TrustManager> =
            arrayOf(P2pSelfSignedClientTrustManager())

        internal fun hexToBytesOrNull(hex: String): ByteArray? = GlideDropProtocolCore.hexToBytesOrNull(hex)

        internal fun bytesToHex(b: ByteArray): String = GlideDropProtocolCore.bytesToHex(b)

        internal fun newW2p2SessionId(): ByteArray = ByteArray(W2P2_SESSION_ID_BYTES).also { SecureRandom().nextBytes(it) }

        internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray =
            GlideDropProtocolCore.hkdfSha256(ikm, salt, info, length)

        internal fun w2p2HkdfInfo(
            label: String,
            initiatorPubDer: ByteArray,
            responderPubDer: ByteArray,
            initiatorFp: ByteArray,
            responderFp: ByteArray
        ): ByteArray = GlideDropProtocolCore.w2p2HkdfInfo(label, initiatorPubDer, responderPubDer, initiatorFp, responderFp)

        internal fun formatW2p2VerificationCode(value: Long): String =
            GlideDropProtocolCore.formatW2p2VerificationCode(value)

        internal fun deriveW2p2SessionMaterial(
            privateKey: PrivateKey,
            peerPublicKeyDer: ByteArray,
            sessionId: ByteArray,
            initiatorPubDer: ByteArray,
            responderPubDer: ByteArray,
            initiatorFingerprint: String,
            responderFingerprint: String
        ) = GlideDropProtocolCore.deriveW2p2SessionMaterial(
            privateKey, peerPublicKeyDer, sessionId, initiatorPubDer, responderPubDer,
            initiatorFingerprint, responderFingerprint
        )

        /** True for the peer's `NO\tUPDATE\t<v>` / `ERR\tUPDATE\t<v>` upgrade-required reply. */
        internal fun isW2p2UpdateRequiredReply(line: String): Boolean {
            val parts = line.trim().split('\t')
            return parts.size >= 2 && (parts[0] == "NO" || parts[0] == "ERR") && parts[1] == "UPDATE"
        }

        /** Sliding-window limiter: at most [max] events per [windowMs]. Pure for unit tests. */
        internal class SlidingWindowLimiter(private val max: Int, private val windowMs: Long) {
            private val events = ArrayDeque<Long>()
            @Synchronized
            fun tryAcquire(nowMs: Long): Boolean {
                while (events.isNotEmpty() && nowMs - events.first() >= windowMs) events.removeFirst()
                if (events.size >= max) return false
                events.addLast(nowMs)
                return true
            }
        }

        /** Slice of a GATT characteristic value for a read at [offset]; null means GATT_INVALID_OFFSET. */
        internal fun gattReadSlice(value: ByteArray, offset: Int): ByteArray? {
            if (offset < 0 || offset > value.size) return null
            return value.copyOfRange(offset, value.size)
        }

        const val MAX_CONCURRENT_L2CAP_CONNECTIONS = 4
        /** Unauthenticated L2CAP connections that go quiet for this long are closed. */
        const val L2CAP_PREAUTH_IDLE_TIMEOUT_MS = 30_000L
        /** How long one W2P2 request waits for the user's decision before replying PENDING. */
        const val W2P2_CONSENT_WINDOW_MS = 20_000L
        const val MAX_CONSENT_PENDING_REPLIES = 3
        const val W2P2_RATE_LIMIT_PER_PEER = 6
        const val W2P2_RATE_LIMIT_GLOBAL = 12
        const val W2P2_RATE_WINDOW_MS = 60_000L

        fun encryptAesGcm(plain: ByteArray, sessionKeyBytes: ByteArray): ByteArray =
            GlideDropProtocolCore.encryptAesGcm(plain, sessionKeyBytes)

        fun normalizeTlsFingerprint(raw: String): String =
            GlideDropProtocolCore.normalizeTlsFingerprint(raw)

        fun isValidSha256Fingerprint(raw: String?): Boolean =
            GlideDropProtocolCore.isValidSha256Fingerprint(raw)

        fun parseSha256FingerprintBytes(raw: String): ByteArray =
            GlideDropProtocolCore.parseSha256FingerprintBytes(raw)

        fun sha256FingerprintHex(cert: X509Certificate): String =
            GlideDropProtocolCore.sha256FingerprintHex(cert)

        fun configureHighThroughputTls(tls: SSLSocket, isServer: Boolean = false) =
            GlideDropProtocolCore.configureHighThroughputTls(tls, isServer = isServer)

        fun configureClientTlsSocket(tls: SSLSocket, isPinned: Boolean) {
            configureHighThroughputTls(tls)
            if (!isPinned) {
                tls.sslParameters = tls.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
            }
        }

        fun buildPinnedClientSslContext(
            pinnedFingerprint: String,
            secureRandom: SecureRandom = SecureRandom()
        ): SSLContext = GlideDropProtocolCore.buildPinnedClientSslContext(pinnedFingerprint, null, secureRandom)

        fun buildDefaultClientSslContext(
            secureRandom: SecureRandom = SecureRandom()
        ): SSLContext {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(null as KeyStore?)
            }
            return SSLContext.getInstance("TLS").apply {
                init(null, tmf.trustManagers, secureRandom)
            }
        }

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 B"
            val kb = 1024.0
            val mb = kb * 1024.0
            val gb = mb * 1024.0
            return when {
                bytes >= gb -> String.format(java.util.Locale.US, "%.2f GB", bytes / gb)
                bytes >= mb -> String.format(java.util.Locale.US, "%.1f MB", bytes / mb)
                bytes >= kb -> String.format(java.util.Locale.US, "%.1f KB", bytes / kb)
                else -> "$bytes B"
            }
        }

        fun formatSpeed(bps: Long): String = formatSpeedShared(bps)

        fun formatDuration(seconds: Long): String {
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

        // UNII-1 and UNII-3 non-DFS 5 GHz frequencies valid for P2P GO / SoftAP.
        private val NON_DFS_5GHZ_FREQUENCIES = setOf(
            5180, 5200, 5220, 5240,
            5745, 5765, 5785, 5805, 5825
        )

        fun selectPreferred5GhzP2pFrequencyMhz(staFreqMhz: Int): Int? {
            return staFreqMhz.takeIf { it in NON_DFS_5GHZ_FREQUENCIES }
        }

        internal fun isHttpTokenChar(ch: Char): Boolean = GlideDropProtocolCore.isHttpTokenChar(ch)

        internal fun readHttpLineBounded(
            inp: InputStream,
            maxLineBytes: Int = MAX_HTTP_LINE_BYTES,
            requireCrlf: Boolean = false
        ): String? = GlideDropProtocolCore.readHttpLineBounded(inp, maxLineBytes, requireCrlf)

        internal fun parseNonNegativeHeaderInt(raw: String?, fieldName: String): Long? =
            GlideDropProtocolCore.parseNonNegativeHeaderInt(raw, fieldName)

        internal fun readHttpRequestHead(
            inp: InputStream,
            maxHeaderLines: Int = MAX_HTTP_HEADER_LINES,
            maxHeaderBytes: Int = MAX_HTTP_HEADER_BYTES,
            maxLineBytes: Int = MAX_HTTP_LINE_BYTES
        ): HttpRequestHead? = GlideDropProtocolCore.readHttpRequestHead(inp, maxHeaderLines, maxHeaderBytes, maxLineBytes)

        internal fun parseChunkSizeLine(sizeLine: String): Long = GlideDropProtocolCore.parseChunkSizeLine(sizeLine)

        internal fun openHttpBodyStream(inp: InputStream, headers: Map<String, String>): InputStream =
            GlideDropProtocolCore.openHttpBodyStream(inp, headers)

        internal fun readHttpBodyBytesBounded(
            inp: InputStream,
            headers: Map<String, String>,
            maxBytes: Int = MAX_HTTP_META_BODY_BYTES
        ): ByteArray = GlideDropProtocolCore.readHttpBodyBytesBounded(inp, headers, maxBytes)

        internal enum class OutgoingTransportRoute {
            GLIDEDROP_USB,
            GLIDEDROP_LAN,
            GLIDEDROP_WIFI_DIRECT,
            GLIDEDROP_BLE,
            GLIDEDROP_AUTO,
            LOCALSEND_HTTPS,
            QUICK_SHARE_LAN
        }

        internal fun resolveOutgoingTransportRoute(
            peer: GlideDropPeer,
            protocol: TransferProtocol?
        ): OutgoingTransportRoute = when (protocol) {
            TransferProtocol.USB_CABLE -> OutgoingTransportRoute.GLIDEDROP_USB
            TransferProtocol.SAME_WIFI_LAN -> OutgoingTransportRoute.GLIDEDROP_LAN
            TransferProtocol.WIFI_DIRECT_5GHZ -> OutgoingTransportRoute.GLIDEDROP_WIFI_DIRECT
            TransferProtocol.BLE_L2CAP -> OutgoingTransportRoute.GLIDEDROP_BLE
            TransferProtocol.LOCALSEND_HTTPS -> OutgoingTransportRoute.LOCALSEND_HTTPS
            TransferProtocol.QUICK_SHARE_LAN -> OutgoingTransportRoute.QUICK_SHARE_LAN
            null -> when (peer.protocolFamily) {
                PeerProtocolFamily.LOCALSEND_V2 -> OutgoingTransportRoute.LOCALSEND_HTTPS
                PeerProtocolFamily.QUICK_SHARE -> OutgoingTransportRoute.QUICK_SHARE_LAN
                PeerProtocolFamily.GLIDEDROP -> OutgoingTransportRoute.GLIDEDROP_AUTO
            }
        }

        internal data class LanRouteMeta(
            val id: String,
            val name: String,
            val platform: String,
            val fp: String,
            val host: String,
            val port: Int,
            val discoveredVia: String,
            val lastSeenMs: Long
        )

        private val INTEROP_PLATFORM_TAG_REGEX =
            Regex("""\s*\((?:Android|macOS|Windows|Linux|Desktop|USB|PSM\s+[^)]*)\)\s*""", RegexOption.IGNORE_CASE)

        private val CURLY_APOSTROPHE_REGEX =
            Regex("""[\u2018\u2019\u201B\u02BC\u0060]""")

        private val APPLE_HARDWARE_DEFAULT_NAMES = setOf(
            "macbook pro",
            "macbook air",
            "macbook",
            "imac",
            "mac mini",
            "mac studio"
        )

        private val GENERIC_INTEROP_DEVICE_NAMES = setOf(
            "android peer",
            "nearby peer",
            "desktop peer",
            "localsend device",
            "quick share device",
            "quick share",
            "localsend",
            "glidedrop",
            "glidedrop device",
            "android",
            "android device",
            "usb host",
            "peer",
            "unknown"
        )

        internal fun isNonLoopbackLanIpv4(raw: String?): Boolean {
            val clean = raw?.trim()?.substringBefore('%')?.takeIf { it.isNotEmpty() } ?: return false
            val bytes = parseNumericIpBytes(clean)?.let { EmbeddedProxyServer.unwrapMappedIpv4Bytes(it) } ?: return false
            if (bytes.size != 4) return false
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0 || b0 == 127 || b0 >= 224) return false
            if (b0 == 169 && b1 == 254) return false
            return true
        }

        internal fun collectLocalInterfaceIpv4s(): Set<String> {
            val out = HashSet<String>()
            out.add("127.0.0.1")
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        val rawBytes = EmbeddedProxyServer.unwrapMappedIpv4Bytes(addr.address)
                        if (rawBytes.size == 4) {
                            val v4 = "${rawBytes[0].toInt() and 0xFF}.${rawBytes[1].toInt() and 0xFF}.${rawBytes[2].toInt() and 0xFF}.${rawBytes[3].toInt() and 0xFF}"
                            out.add(v4)
                        } else {
                            addr.hostAddress?.substringBefore('%')?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                out.add(it.lowercase(Locale.US))
                            }
                        }
                    }
                }
            }
            return out
        }

        internal fun isValidLanInteropHost(
            host: String,
            localInterfaceIps: Set<String>,
            activeP2pSubnets: List<Pair<ByteArray, Int>> = emptyList(),
            onSameSubnet: Boolean = true,
            localSubnets: List<Pair<ByteArray, Int>> = emptyList()
        ): Boolean {
            val clean = host.trim().substringBefore('%')
            if (clean.isEmpty()) return false
            if (clean == "127.0.0.1" || clean == "::1") return false
            if (clean.lowercase(Locale.US) in localInterfaceIps) return false
            val raw = parseNumericIpBytes(clean)
            if (raw != null) {
                val unwrapped = EmbeddedProxyServer.unwrapMappedIpv4Bytes(raw)
                if (unwrapped.size == 4) {
                    val v4 = "${unwrapped[0].toInt() and 0xFF}.${unwrapped[1].toInt() and 0xFF}.${unwrapped[2].toInt() and 0xFF}.${unwrapped[3].toInt() and 0xFF}"
                    if (v4 == "127.0.0.1" || v4 in localInterfaceIps) return false
                }
            }
            return (isValidPeerTransferIp(clean, activeP2pSubnets) || isValidLanSubnetTransferIp(clean, localSubnets)) && onSameSubnet
        }

        internal fun normalizeDeviceNameForInteropMatch(raw: String?): String {
            var current = raw?.trim().orEmpty()
            if (current.isEmpty()) return ""
            current = java.text.Normalizer.normalize(current, java.text.Normalizer.Form.NFKC)
                .replace(CURLY_APOSTROPHE_REGEX, "'")
            while (true) {
                val stripped = INTEROP_PLATFORM_TAG_REGEX.replace(current, " ").trim()
                if (stripped == current) break
                current = stripped
            }
            return current.replace(Regex("""\s+"""), " ").lowercase(Locale.US)
        }

        internal fun isGenericInteropDeviceName(normName: String): Boolean {
            val clean = normName.trim().lowercase(Locale.US)
            return clean.length < 3 || clean in GENERIC_INTEROP_DEVICE_NAMES
        }

        internal fun inferNativePlatform(peer: GlideDropPeer, lanRoute: LanRouteMeta? = null): String? {
            val routePlatform = lanRoute?.platform?.trim().orEmpty()
            if (routePlatform.equals("macOS", ignoreCase = true)) return "macos"
            if (routePlatform.equals("Windows", ignoreCase = true)) return "windows"
            if (routePlatform.equals("Linux", ignoreCase = true)) return "linux"
            if (routePlatform.equals("Android", ignoreCase = true)) return "android"
            val name = peer.name
            return when {
                name.contains("(macOS)", ignoreCase = true) ||
                    peer.id.startsWith("ble-") ||
                    peer.id.startsWith("ping-") -> "macos"
                name.contains("(Windows)", ignoreCase = true) -> "windows"
                name.contains("(Linux)", ignoreCase = true) -> "linux"
                name.contains("(Android)", ignoreCase = true) -> "android"
                else -> null
            }
        }

        internal fun inferLocalSendPlatform(peer: LocalSendPeer): String? {
            val model = peer.deviceModel?.trim().orEmpty()
            if (model.contains("mac", ignoreCase = true)) return "macos"
            if (model.contains("windows", ignoreCase = true)) return "windows"
            if (model.contains("linux", ignoreCase = true) || model.contains("ubuntu", ignoreCase = true)) return "linux"
            if (model.contains("android", ignoreCase = true) ||
                model.contains("pixel", ignoreCase = true) ||
                model.contains("galaxy", ignoreCase = true)
            ) return "android"
            if (model.contains("iphone", ignoreCase = true) || model.contains("ipad", ignoreCase = true)) return "ios"
            return when (peer.deviceType) {
                LocalSendDeviceType.MOBILE -> "mobile"
                LocalSendDeviceType.DESKTOP -> "desktop"
                else -> null
            }
        }

        internal fun inferQuickSharePlatform(peer: QuickShareMdnsPeer): String? {
            return when (peer.deviceType) {
                QuickShareMdns.DeviceType.PHONE,
                QuickShareMdns.DeviceType.TABLET -> "mobile"
                QuickShareMdns.DeviceType.LAPTOP -> "desktop"
                QuickShareMdns.DeviceType.UNKNOWN -> null
            }
        }

        internal fun isInteropPlatformMismatch(nativePlatform: String?, interopPlatform: String?): Boolean {
            if (nativePlatform == null || interopPlatform == null) return false
            val nativeIsDesktop = nativePlatform in setOf("macos", "windows", "linux", "desktop")
            val nativeIsMobile = nativePlatform in setOf("android", "ios", "mobile")
            val interopIsDesktop = interopPlatform in setOf("macos", "windows", "linux", "desktop")
            val interopIsMobile = interopPlatform in setOf("android", "ios", "mobile")
            if (nativeIsDesktop && interopIsMobile) return true
            if (nativeIsMobile && interopIsDesktop) return true
            if (nativePlatform in setOf("macos", "windows", "linux", "android", "ios") &&
                interopPlatform in setOf("macos", "windows", "linux", "android", "ios") &&
                nativePlatform != interopPlatform
            ) {
                return true
            }
            return false
        }

        internal fun buildLocalSendPeerId(peer: LocalSendPeer): String {
            val normFp = GlideDropProtocolCore.normalizeTlsFingerprint(peer.fingerprint)
            val key = normFp.ifEmpty {
                val cleanAlias = normalizeDeviceNameForInteropMatch(peer.alias)
                if (!isGenericInteropDeviceName(cleanAlias)) {
                    "alias-${cleanAlias.replace(' ', '_')}"
                } else {
                    "${peer.host}:${peer.port}"
                }
            }
            return "localsend-$key"
        }

        internal fun toGlideDropPeer(
            peer: LocalSendPeer,
            nowMs: Long = System.currentTimeMillis()
        ): GlideDropPeer {
            val schemeLabel = if (peer.protocol == LocalSendProtocol.HTTPS) "HTTPS" else "HTTP"
            return GlideDropPeer(
                id = buildLocalSendPeerId(peer),
                name = GlideDropProtocolCore.sanitizeUiText(peer.alias, 64, "LocalSend Device"),
                host = peer.host,
                port = peer.port,
                rssi = -46,
                transport = "Same Wi-Fi • LocalSend $schemeLabel",
                lastSeenMs = nowMs,
                protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
                badgeLabel = "LocalSend",
                httpUnencrypted = peer.protocol != LocalSendProtocol.HTTPS
            )
        }

        internal fun toGlideDropPeer(
            peer: QuickShareMdnsPeer,
            nowMs: Long = System.currentTimeMillis(),
            rssi: Int = -46
        ): GlideDropPeer {
            val hasLan = isNonLoopbackLanIpv4(peer.host) && peer.port in 1..65535
            val hasBt = !peer.bluetoothMac.isNullOrBlank()
            val transportLabel = when {
                hasLan && hasBt -> "Same Wi-Fi • Quick Share & BT"
                hasBt -> "Quick Share • Bluetooth"
                else -> "Same Wi-Fi • Quick Share LAN"
            }
            return GlideDropPeer(
                id = peer.id,
                name = GlideDropProtocolCore.sanitizeUiText(peer.name, 64, "Quick Share Device"),
                host = if (hasLan) peer.host else peer.bluetoothMac.orEmpty(),
                port = peer.port,
                rssi = rssi,
                transport = transportLabel,
                lastSeenMs = nowMs,
                protocolFamily = PeerProtocolFamily.QUICK_SHARE,
                badgeLabel = "Quick Share",
                httpUnencrypted = false
            )
        }

        private fun shouldPreferLocalSendPeer(candidate: LocalSendPeer, existing: LocalSendPeer): Boolean {
            val candHttps = candidate.protocol == LocalSendProtocol.HTTPS
            val existHttps = existing.protocol == LocalSendProtocol.HTTPS
            if (candHttps != existHttps) return candHttps

            val candHasFp = GlideDropProtocolCore.normalizeTlsFingerprint(candidate.fingerprint).isNotEmpty()
            val existHasFp = GlideDropProtocolCore.normalizeTlsFingerprint(existing.fingerprint).isNotEmpty()
            if (candHasFp != existHasFp) return candHasFp

            val candHasAlias = !isGenericInteropDeviceName(normalizeDeviceNameForInteropMatch(candidate.alias))
            val existHasAlias = !isGenericInteropDeviceName(normalizeDeviceNameForInteropMatch(existing.alias))
            if (candHasAlias != existHasAlias) return candHasAlias

            return false
        }

        internal fun deduplicateLocalSendPeers(peers: Collection<LocalSendPeer>): List<LocalSendPeer> {
            val slots = ArrayList<LocalSendPeer?>(peers.size)
            val byAddr = HashMap<String, Int>()
            val byFp = HashMap<String, Int>()
            for (peer in peers) {
                val addrKey = "${peer.host.trim()}:${peer.port}"
                val fpKey = GlideDropProtocolCore.normalizeTlsFingerprint(peer.fingerprint)
                val addrIdx = byAddr[addrKey]
                val fpIdx = if (fpKey.isNotEmpty()) byFp[fpKey] else null
                if (addrIdx == null && fpIdx == null) {
                    val idx = slots.size
                    slots.add(peer)
                    byAddr[addrKey] = idx
                    if (fpKey.isNotEmpty()) byFp[fpKey] = idx
                } else {
                    val targetIdx = fpIdx ?: addrIdx!!
                    var winner = slots[targetIdx]!!
                    if (addrIdx != null && fpIdx != null && addrIdx != fpIdx) {
                        val other = slots[addrIdx]!!
                        if (shouldPreferLocalSendPeer(other, winner)) winner = other
                        slots[addrIdx] = null
                        byAddr.entries.forEach { if (it.value == addrIdx) it.setValue(targetIdx) }
                        byFp.entries.forEach { if (it.value == addrIdx) it.setValue(targetIdx) }
                    }
                    if (shouldPreferLocalSendPeer(peer, winner)) {
                        winner = peer
                    }
                    slots[targetIdx] = winner
                    byAddr[addrKey] = targetIdx
                    if (fpKey.isNotEmpty()) byFp[fpKey] = targetIdx
                }
            }
            return slots.filterNotNull()
        }

        internal fun mergeInteropPeersIntoNativePeers(
            nativePeers: List<GlideDropPeer>,
            lanRoutesByPeerId: Map<String, LanRouteMeta>,
            localSendPeers: Collection<LocalSendPeer>,
            quickSharePeers: Collection<QuickShareMdnsPeer>,
            buildInteropRoutes: (GlideDropPeer) -> PeerRouteSnapshot = { p ->
                buildInteropRouteSnapshot(
                    peer = p,
                    localWifiConnected = true,
                    onSameLanSubnet = isNonLoopbackLanIpv4(p.host)
                )
            },
            nowMs: Long = System.currentTimeMillis()
        ): List<GlideDropPeer> {
            val mutableNative = nativePeers.toMutableList()
            val nativeKnownIps = ArrayList<LinkedHashSet<String>>(mutableNative.size)
            val nativeMatchedRoute = arrayOfNulls<LanRouteMeta>(mutableNative.size)

            for (idx in mutableNative.indices) {
                val p = mutableNative[idx]
                val ips = LinkedHashSet<String>()
                if (isNonLoopbackLanIpv4(p.host)) {
                    ips.add(p.host.trim())
                }
                p.routes?.lanHost?.trim()?.takeIf { isNonLoopbackLanIpv4(it) }?.let { ips.add(it) }
                lanRoutesByPeerId[p.id]?.let { route ->
                    nativeMatchedRoute[idx] = route
                    if (isNonLoopbackLanIpv4(route.host)) ips.add(route.host.trim())
                }
                nativeKnownIps.add(ips)
            }

            // Attach lanRoutesByPeerId entries from suppressed desktop-* peers (e.g. live BLE Mac peer).
            val macRoutes = lanRoutesByPeerId.values.filter { it.platform.equals("macOS", ignoreCase = true) }
            for (route in lanRoutesByPeerId.values) {
                val routeHost = route.host.trim()
                if (!isNonLoopbackLanIpv4(routeHost)) continue
                var targetIdx = mutableNative.indexOfFirst { it.id == route.id }
                if (targetIdx < 0) {
                    targetIdx = mutableNative.indexOfFirst { p ->
                        val pFp = p.routes?.tlsFingerprint
                        !pFp.isNullOrBlank() && pFp.equals(route.fp, ignoreCase = true)
                    }
                }
                if (targetIdx < 0) {
                    val routeNorm = normalizeDeviceNameForInteropMatch(route.name)
                    if (!isGenericInteropDeviceName(routeNorm)) {
                        targetIdx = mutableNative.indexOfFirst { p ->
                            val pNorm = normalizeDeviceNameForInteropMatch(p.name)
                            !isGenericInteropDeviceName(pNorm) && pNorm == routeNorm
                        }
                    }
                }
                val targetIndices: List<Int> = if (targetIdx >= 0) {
                    listOf(targetIdx)
                } else if (route.platform.equals("macOS", ignoreCase = true) && macRoutes.size == 1) {
                    mutableNative.indices.filter { idx ->
                        val p = mutableNative[idx]
                        (p.id.startsWith("ble-") || p.id.startsWith("ping-") || p.id == "usb-reverse") &&
                            !isInteropPlatformMismatch(inferNativePlatform(p, nativeMatchedRoute[idx]), "macos")
                    }
                } else {
                    emptyList()
                }
                for (idx in targetIndices) {
                    nativeKnownIps[idx].add(routeHost)
                    if (nativeMatchedRoute[idx] == null) {
                        nativeMatchedRoute[idx] = route
                    }
                }
            }

            fun nativePriority(p: GlideDropPeer): Int = when {
                p.id.startsWith("ble-") || p.id.startsWith("ping-") -> 0
                p.id.startsWith("desktop-") -> 1
                p.id.startsWith("p2p-") -> 2
                p.id == "usb-reverse" -> 3
                else -> 4
            }

            fun findNativeMatch(
                interopHost: String,
                interopName: String,
                interopPlatform: String?
            ): Int? {
                val cleanHost = interopHost.trim()
                if (isNonLoopbackLanIpv4(cleanHost)) {
                    val ipMatchIndices = mutableNative.indices.filter { idx -> cleanHost in nativeKnownIps[idx] }
                    if (ipMatchIndices.isNotEmpty()) {
                        return ipMatchIndices.minByOrNull { nativePriority(mutableNative[it]) }
                    }
                }
                val normInteropName = normalizeDeviceNameForInteropMatch(interopName)
                if (isGenericInteropDeviceName(normInteropName)) return null
                val nameMatchIndices = mutableNative.indices.filter { idx ->
                    if (nativeKnownIps[idx].isNotEmpty()) return@filter false
                    val peer = mutableNative[idx]
                    val nativePlat = inferNativePlatform(peer, nativeMatchedRoute[idx])
                    if (isInteropPlatformMismatch(nativePlat, interopPlatform)) return@filter false
                    val peerNorm = normalizeDeviceNameForInteropMatch(peer.name)
                    !isGenericInteropDeviceName(peerNorm) && peerNorm == normInteropName
                }
                if (nameMatchIndices.isNotEmpty()) {
                    return nameMatchIndices.minByOrNull { nativePriority(mutableNative[it]) }
                }
                if (interopPlatform == "macos") {
                    val defaultMacCandidates = mutableNative.indices.filter { idx ->
                        if (nativeKnownIps[idx].isNotEmpty()) return@filter false
                        val peer = mutableNative[idx]
                        if (!peer.id.startsWith("ble-") && !peer.id.startsWith("ping-") && peer.id != "usb-reverse") {
                            return@filter false
                        }
                        if (inferNativePlatform(peer, nativeMatchedRoute[idx]) != "macos") return@filter false
                        normalizeDeviceNameForInteropMatch(peer.name) in APPLE_HARDWARE_DEFAULT_NAMES
                    }
                    if (defaultMacCandidates.size == 1) {
                        val candidateIdx = defaultMacCandidates.first()
                        val modelPhrase = normalizeDeviceNameForInteropMatch(mutableNative[candidateIdx].name)
                        if (normInteropName.contains(modelPhrase)) {
                            return candidateIdx
                        }
                    }
                }
                return null
            }

            val mergedOut = ArrayList<GlideDropPeer>(mutableNative.size + localSendPeers.size + quickSharePeers.size)

            for (ls in localSendPeers) {
                val matchIdx = findNativeMatch(ls.host, ls.alias, inferLocalSendPlatform(ls))
                if (matchIdx != null) {
                    val target = mutableNative[matchIdx]
                    val baseRoutes = target.routes ?: PeerRouteSnapshot(
                        peerId = target.id,
                        peerName = target.name
                    )
                    val lsHostClean = ls.host.trim().takeIf { isNonLoopbackLanIpv4(it) }
                    lsHostClean?.let { nativeKnownIps[matchIdx].add(it) }
                    val updatedRoutes = baseRoutes.copy(
                        lanHost = baseRoutes.lanHost ?: lsHostClean,
                        localSendPort = ls.port,
                        localSendHttps = ls.protocol == LocalSendProtocol.HTTPS,
                        localSendFingerprint = ls.fingerprint.takeIf { it.isNotBlank() } ?: baseRoutes.localSendFingerprint
                    )
                    mutableNative[matchIdx] = target.copy(
                        routes = updatedRoutes,
                        protocolFamily = PeerProtocolFamily.GLIDEDROP,
                        badgeLabel = null,
                        httpUnencrypted = false
                    )
                } else {
                    val rawPeer = toGlideDropPeer(ls, nowMs)
                    val routes = buildInteropRoutes(rawPeer)
                    val unencrypted = (routes.localSendPort > 0 && !routes.localSendHttps) ||
                        (routes.localSendPort <= 0 && ls.protocol != LocalSendProtocol.HTTPS)
                    mergedOut.add(rawPeer.copy(routes = routes, httpUnencrypted = unencrypted))
                }
            }

            for (qs in quickSharePeers) {
                val matchIdx = findNativeMatch(qs.host, qs.name, inferQuickSharePlatform(qs))
                if (matchIdx != null) {
                    val target = mutableNative[matchIdx]
                    val baseRoutes = target.routes ?: PeerRouteSnapshot(
                        peerId = target.id,
                        peerName = target.name
                    )
                    val qsHostClean = qs.host.trim().takeIf { isNonLoopbackLanIpv4(it) }
                    val updatedRoutes = baseRoutes.copy(
                        lanHost = baseRoutes.lanHost ?: qsHostClean,
                        quickSharePort = if (qs.port in 1..65535) qs.port else baseRoutes.quickSharePort,
                        quickShareBtMac = qs.bluetoothMac ?: baseRoutes.quickShareBtMac
                    )
                    mutableNative[matchIdx] = target.copy(
                        routes = updatedRoutes,
                        protocolFamily = PeerProtocolFamily.GLIDEDROP,
                        badgeLabel = null,
                        httpUnencrypted = false
                    )
                } else {
                    val rawPeer = toGlideDropPeer(qs, nowMs)
                    val routes = buildInteropRoutes(rawPeer)
                    mergedOut.add(rawPeer.copy(routes = routes, httpUnencrypted = false))
                }
            }

            mergedOut.addAll(mutableNative)
            return mergedOut
        }

        internal fun resolvePinnedRelayTargetPeer(
            peers: Collection<GlideDropPeer>,
            pinnedPeerId: String?
        ): GlideDropPeer? {
            val cleanId = pinnedPeerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return peers.firstOrNull {
                it.id == cleanId && it.protocolFamily == PeerProtocolFamily.GLIDEDROP
            }
        }

        internal fun buildInteropRouteSnapshot(
            peer: GlideDropPeer,
            payloadBytes: Long = 0L,
            localWifiConnected: Boolean,
            onSameLanSubnet: Boolean,
            localSendPeer: LocalSendPeer? = null,
            quickSharePeer: QuickShareMdnsPeer? = null,
            hasFolderItem: Boolean = false,
            isTextOnlyPayload: Boolean = false
        ): PeerRouteSnapshot {
            return when (peer.protocolFamily) {
                PeerProtocolFamily.LOCALSEND_V2 -> {
                    val host = localSendPeer?.host ?: peer.host
                    val port = localSendPeer?.port ?: peer.port
                    val https = if (localSendPeer != null) {
                        localSendPeer.protocol == LocalSendProtocol.HTTPS
                    } else {
                        peer.routes?.localSendHttps ?: !peer.httpUnencrypted
                    }
                    val fp = localSendPeer?.fingerprint ?: peer.routes?.localSendFingerprint
                    PeerRouteSnapshot(
                        peerId = peer.id,
                        peerName = peer.name,
                        lanHost = host,
                        lanPort = port,
                        lanDiscoveredVia = if (localSendPeer != null) "LocalSend" else "mDNS",
                        onSameLanSubnet = onSameLanSubnet,
                        localWifiConnected = localWifiConnected,
                        payloadBytes = payloadBytes,
                        localSendPort = port,
                        localSendHttps = https,
                        localSendFingerprint = fp,
                        protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
                        hasFolderItem = hasFolderItem,
                        isTextOnlyPayload = isTextOnlyPayload
                    )
                }
                PeerProtocolFamily.QUICK_SHARE -> {
                    val host = quickSharePeer?.host ?: peer.host.takeIf { isNonLoopbackLanIpv4(it) }.orEmpty()
                    val port = quickSharePeer?.port ?: peer.port
                    val btMac = quickSharePeer?.bluetoothMac ?: peer.routes?.quickShareBtMac
                    PeerRouteSnapshot(
                        peerId = peer.id,
                        peerName = peer.name,
                        lanHost = host.takeIf { it.isNotBlank() },
                        lanPort = port,
                        lanDiscoveredVia = if (host.isNotBlank()) "mDNS" else "Bluetooth",
                        onSameLanSubnet = onSameLanSubnet,
                        localWifiConnected = localWifiConnected,
                        payloadBytes = payloadBytes,
                        quickSharePort = port,
                        quickShareBtMac = btMac,
                        protocolFamily = PeerProtocolFamily.QUICK_SHARE,
                        hasFolderItem = hasFolderItem,
                        isTextOnlyPayload = isTextOnlyPayload
                    )
                }
                PeerProtocolFamily.GLIDEDROP -> PeerRouteSnapshot(
                    peerId = peer.id,
                    peerName = peer.name,
                    lanHost = peer.host,
                    lanPort = peer.port,
                    onSameLanSubnet = onSameLanSubnet,
                    localWifiConnected = localWifiConnected,
                    payloadBytes = payloadBytes,
                    protocolFamily = PeerProtocolFamily.GLIDEDROP,
                    hasFolderItem = hasFolderItem,
                    isTextOnlyPayload = isTextOnlyPayload
                )
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nodeGeneration = AtomicLong(0L)
    private val random = SecureRandom()
    private val transferMutex = Mutex()
    private val prefs = context.getSharedPreferences("glidedrop_prefs", Context.MODE_PRIVATE)
    val serviceId: String = prefs.getString("service_id", null)
        ?: ByteArray(6)
            .also { random.nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
            .also { prefs.edit { putString("service_id", it) } }

    private val initialDeviceName: String = run {
        val saved = prefs.getString("device_name", null)
        if (saved.isNullOrBlank()) {
            defaultHardwareName()
        } else {
            saved
        }
    }

    private val _deviceNameFlow = MutableStateFlow(initialDeviceName)
    val deviceNameFlow: StateFlow<String> = _deviceNameFlow.asStateFlow()

    var deviceName: String
        get() = _deviceNameFlow.value
        set(value) {
            val clean = sanitizeUiText(value, maxLen = 64, fallback = "").ifEmpty { defaultHardwareName() }
            _deviceNameFlow.value = clean
            prefs.edit { putString("device_name", clean) }
            scope.launch(Dispatchers.IO) {
                restartBleAdvertisingOnly()
                val port = actualHttpsPort
                val fp = getLocalTlsFingerprint()
                if (_running.value && port in 1..65535 && isValidSha256Fingerprint(fp)) {
                    lanMdnsDiscovery?.startAdvertising(
                        deviceName = clean,
                        port = port,
                        tlsFingerprint = fp,
                        platform = "Android"
                    )
                }
                if (_running.value) {
                    if (localSendInteropEnabled) startLocalSendInterop()
                    if (quickShareInteropEnabled) startQuickShareInterop()
                }
            }
        }

    var deviceModel: String = Build.MODEL ?: "Android"

    private val _autoAcceptFlow = MutableStateFlow(prefs.getBoolean("auto_accept", false))
    val autoAcceptFlow: StateFlow<Boolean> = _autoAcceptFlow.asStateFlow()

    var autoAccept: Boolean
        get() = _autoAcceptFlow.value
        set(value) {
            _autoAcceptFlow.value = value
            prefs.edit { putBoolean("auto_accept", value) }
        }

    private val _themeModeFlow = MutableStateFlow(prefs.getString("theme_mode", "system") ?: "system")
    val themeModeFlow: StateFlow<String> = _themeModeFlow.asStateFlow()

    var themeMode: String
        get() = _themeModeFlow.value
        set(value) {
            val normalized = when (value.lowercase(java.util.Locale.US)) {
                "light", "day" -> "light"
                "dark", "night" -> "dark"
                else -> "system"
            }
            _themeModeFlow.value = normalized
            prefs.edit { putString("theme_mode", normalized) }
        }

    private val _glassIntensityFlow = MutableStateFlow(prefs.getFloat("glass_intensity", 0.75f).coerceIn(0f, 1f))
    val glassIntensityFlow: StateFlow<Float> = _glassIntensityFlow.asStateFlow()

    var glassIntensity: Float
        get() = _glassIntensityFlow.value
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            _glassIntensityFlow.value = clamped
            prefs.edit { putFloat("glass_intensity", clamped) }
        }

    private val _glassStyleFlow = MutableStateFlow(
        ds.tokens.normalizeLiquidGlassStyle(prefs.getString("glass_style", "frosted"))
    )
    val glassStyleFlow: StateFlow<String> = _glassStyleFlow.asStateFlow()

    var glassStyle: String
        get() = _glassStyleFlow.value
        set(value) {
            val normalized = ds.tokens.normalizeLiquidGlassStyle(value)
            _glassStyleFlow.value = normalized
            prefs.edit { putString("glass_style", normalized) }
        }

    private val _backgroundStyleFlow = MutableStateFlow(
        when ((prefs.getString("background_style", "minimal") ?: "minimal").lowercase(java.util.Locale.US)) {
            "aurora", "classic" -> "aurora"
            "ribbons", "waves" -> "ribbons"
            else -> "minimal"
        }
    )
    val backgroundStyleFlow: StateFlow<String> = _backgroundStyleFlow.asStateFlow()

    var backgroundStyle: String
        get() = _backgroundStyleFlow.value
        set(value) {
            val normalized = when (value.lowercase(java.util.Locale.US)) {
                "aurora", "classic" -> "aurora"
                "ribbons", "waves" -> "ribbons"
                else -> "minimal"
            }
            _backgroundStyleFlow.value = normalized
            prefs.edit { putString("background_style", normalized) }
        }

    private var embeddedProxyServer: EmbeddedProxyServer? = null

    private val _proxyActualPortFlow = MutableStateFlow(0)
    val proxyActualPortFlow: StateFlow<Int> = _proxyActualPortFlow.asStateFlow()

    private val _shareCellularInternetFlow = MutableStateFlow(prefs.getBoolean("share_cellular_internet", false))
    val shareCellularInternetFlow: StateFlow<Boolean> = _shareCellularInternetFlow.asStateFlow()

    var shareCellularInternet: Boolean
        get() = _shareCellularInternetFlow.value
        set(value) {
            _shareCellularInternetFlow.value = value
            prefs.edit { putBoolean("share_cellular_internet", value) }
            if (value) {
                if (wifiDirectCreds.isNotEmpty()) {
                    scope.launch(Dispatchers.IO) {
                        if (shareCellularInternet && wifiDirectCreds.isNotEmpty()) startEmbeddedProxy()
                    }
                }
            } else {
                scope.launch(Dispatchers.IO) {
                    if (!shareCellularInternet) stopEmbeddedProxy()
                }
            }
        }

    private val _relayWorkerUrlFlow = MutableStateFlow(
        (prefs.getString("relay_worker_url", BrowserShareEngine.DEFAULT_RELAY_WORKER_URL) ?: "").trim()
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
            prefs.edit { putString("relay_worker_url", clean) }
        }

    private val _browserShareStateFlow = MutableStateFlow<SharedBrowserShareState?>(null)
    val browserShareStateFlow: StateFlow<SharedBrowserShareState?> = _browserShareStateFlow.asStateFlow()

    private val _qrReceiveStateFlow = MutableStateFlow<SharedQrReceiveState?>(null)
    val qrReceiveStateFlow: StateFlow<SharedQrReceiveState?> = _qrReceiveStateFlow.asStateFlow()

    private val _cacheSizeBytesFlow = MutableStateFlow(0L)
    val cacheSizeBytesFlow: StateFlow<Long> = _cacheSizeBytesFlow.asStateFlow()

    private val _autoCheckUpdatesFlow = MutableStateFlow(prefs.getBoolean("auto_check_updates", true))

    private val _localSendInteropEnabledFlow = MutableStateFlow(prefs.getBoolean("localsend_interop_enabled", true))
    val localSendInteropEnabledFlow: StateFlow<Boolean> = _localSendInteropEnabledFlow.asStateFlow()

    var localSendInteropEnabled: Boolean
        get() = _localSendInteropEnabledFlow.value
        set(value) {
            if (_localSendInteropEnabledFlow.value == value) return
            _localSendInteropEnabledFlow.value = value
            prefs.edit { putBoolean("localsend_interop_enabled", value) }
            scope.launch(Dispatchers.IO) {
                if (_running.value) {
                    if (value) startLocalSendInterop() else stopLocalSendInterop()
                }
            }
        }

    private val _quickShareInteropEnabledFlow = MutableStateFlow(prefs.getBoolean("quickshare_interop_enabled", true))
    val quickShareInteropEnabledFlow: StateFlow<Boolean> = _quickShareInteropEnabledFlow.asStateFlow()

    var quickShareInteropEnabled: Boolean
        get() = _quickShareInteropEnabledFlow.value
        set(value) {
            if (_quickShareInteropEnabledFlow.value == value) return
            _quickShareInteropEnabledFlow.value = value
            prefs.edit { putBoolean("quickshare_interop_enabled", value) }
            scope.launch(Dispatchers.IO) {
                if (_running.value) {
                    if (value) startQuickShareInterop() else stopQuickShareInterop()
                }
            }
        }

    private val _pinnedPeerIdFlow = MutableStateFlow<String?>(
        prefs.getString("pinned_peer_id", null)?.takeIf { it.isNotBlank() }
    )
    val pinnedPeerIdFlow: StateFlow<String?> = _pinnedPeerIdFlow.asStateFlow()

    var pinnedPeerId: String?
        get() = _pinnedPeerIdFlow.value
        set(value) {
            val clean = value?.trim()?.takeIf { it.isNotEmpty() }
            _pinnedPeerIdFlow.value = clean
            prefs.edit {
                if (clean == null) remove("pinned_peer_id") else putString("pinned_peer_id", clean)
            }
        }

    fun togglePinPeer(peerId: String) {
        val clean = peerId.trim().takeIf { it.isNotEmpty() } ?: return
        pinnedPeerId = if (_pinnedPeerIdFlow.value == clean) null else clean
    }

    private val _incomingLocalSendPinFlow = MutableStateFlow(
        prefs.getString("incoming_localsend_pin", "")?.trim().orEmpty()
    )
    val incomingLocalSendPinFlow: StateFlow<String> = _incomingLocalSendPinFlow.asStateFlow()

    var incomingLocalSendPin: String
        get() = _incomingLocalSendPinFlow.value
        set(value) {
            val clean = value.trim().take(32)
            if (_incomingLocalSendPinFlow.value == clean) return
            _incomingLocalSendPinFlow.value = clean
            prefs.edit {
                if (clean.isEmpty()) remove("incoming_localsend_pin") else putString("incoming_localsend_pin", clean)
            }
            scope.launch(Dispatchers.IO) {
                if (_running.value && localSendInteropEnabled) {
                    startLocalSendInterop()
                }
            }
        }

    private val _autoRelayToPinnedEnabledFlow = MutableStateFlow(
        prefs.getBoolean("auto_relay_to_pinned_enabled", false)
    )
    val autoRelayToPinnedEnabledFlow: StateFlow<Boolean> = _autoRelayToPinnedEnabledFlow.asStateFlow()

    var autoRelayToPinnedEnabled: Boolean
        get() = _autoRelayToPinnedEnabledFlow.value
        set(value) {
            if (_autoRelayToPinnedEnabledFlow.value == value) return
            _autoRelayToPinnedEnabledFlow.value = value
            prefs.edit { putBoolean("auto_relay_to_pinned_enabled", value) }
        }

    private val _localSendPinRequiredHostFlow = MutableStateFlow<String?>(null)
    val localSendPinRequiredHostFlow: StateFlow<String?> = _localSendPinRequiredHostFlow.asStateFlow()

    @Volatile
    private var pendingLocalSendPinDeferred: CompletableDeferred<String?>? = null

    fun submitLocalSendPin(pin: String) {
        val deferred = pendingLocalSendPinDeferred
        pendingLocalSendPinDeferred = null
        _localSendPinRequiredHostFlow.value = null
        deferred?.complete(pin.trim())
    }

    fun dismissLocalSendPin() {
        val deferred = pendingLocalSendPinDeferred
        pendingLocalSendPinDeferred = null
        _localSendPinRequiredHostFlow.value = null
        deferred?.complete(null)
    }

    private suspend fun requestOutgoingLocalSendPin(hostLabel: String): String? {
        val deferred = CompletableDeferred<String?>()
        pendingLocalSendPinDeferred?.complete(null)
        pendingLocalSendPinDeferred = deferred
        _localSendPinRequiredHostFlow.value = hostLabel
        return try {
            withTimeoutOrNull(120_000L) { deferred.await() }
        } finally {
            if (pendingLocalSendPinDeferred === deferred) {
                pendingLocalSendPinDeferred = null
            }
            _localSendPinRequiredHostFlow.compareAndSet(hostLabel, null)
        }
    }
    var autoCheckUpdates: Boolean
        get() = _autoCheckUpdatesFlow.value
        set(value) {
            val wasEnabled = _autoCheckUpdatesFlow.value
            _autoCheckUpdatesFlow.value = value
            prefs.edit { putBoolean("auto_check_updates", value) }
            _appUpdateStateFlow.update { it.copy(autoCheckEnabled = value) }
            if (!wasEnabled && value && _appUpdateStateFlow.value.availableUpdate == null) {
                checkForUpdatesAsync(manual = false)
            }
        }

    private val _appUpdateStateFlow = MutableStateFlow(
        SharedAppUpdateUiState(autoCheckEnabled = prefs.getBoolean("auto_check_updates", true))
    )
    val appUpdateStateFlow: StateFlow<SharedAppUpdateUiState> = _appUpdateStateFlow.asStateFlow()

    private val autoUpdateCheckedOnStart = AtomicBoolean(false)
    private val updateCheckInFlight = AtomicBoolean(false)
    private val updateDownloadInFlight = AtomicBoolean(false)
    @Volatile
    private var latestUpdateCheckResult: UpdateCheckResult? = null
    @Volatile
    private var downloadedUpdateApkFile: File? = null
    @Volatile
    private var downloadedUpdateExpectedSha256: String? = null

    internal fun cachedUpdateExpectedSha256(): String? = downloadedUpdateExpectedSha256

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
        !transferMutex.isLocked &&
            activeTransferSocket == null &&
            _transferProgress.value == null &&
            _qrReceiveStateFlow.value?.phase != SharedQrReceivePhase.DOWNLOADING

    private fun cacheTargetDirs(): List<File> = buildList {
        add(context.cacheDir)
        context.externalCacheDir?.let { add(it) }
        if (isTransferIdle()) {
            add(File(context.filesDir, "partial"))
        }
    }

    private fun resolveInstalledAppVersion(): String {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            info.versionName?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: "1.1.8"
    }

    fun refreshCacheSizeAsync() {
        scope.launch(Dispatchers.IO) {
            _cacheSizeBytesFlow.value = AppUpdateManager.computeDirectoryBytes(cacheTargetDirs())
        }
    }

    fun clearCacheAsync(onDone: (Long) -> Unit = {}) {
        scope.launch(Dispatchers.IO) {
            val dirs = cacheTargetDirs()
            val freed = AppUpdateManager.clearDirectoryContents(dirs)
            downloadedUpdateApkFile = null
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
                val currentVersion = resolveInstalledAppVersion()
                val res = AppUpdateManager.checkLatestRelease(
                    currentVersion = currentVersion,
                    target = UpdatePlatformTarget.ANDROID_APK
                )
                latestUpdateCheckResult = res
                val asset = res.installerAsset
                if (!res.upToDate && asset != null) {
                    val updatesDir = File(context.cacheDir, "updates")
                    val cached = downloadedUpdateApkFile
                    val alreadyVerified = cached != null &&
                        cached.name == asset.name &&
                        AppUpdateManager.verifyCachedInstaller(cached, updatesDir, downloadedUpdateExpectedSha256)
                    if (!alreadyVerified && cached != null) {
                        downloadedUpdateApkFile = null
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
                    downloadedUpdateApkFile = null
                    downloadedUpdateExpectedSha256 = null
                    _appUpdateStateFlow.update {
                        it.copy(
                            checking = false,
                            availableUpdate = null,
                            readyToInstall = false,
                            statusMessage = if (res.upToDate) {
                                "Up to date (v${res.currentVersion})"
                            } else {
                                "No Android APK asset found in v${res.latestVersion}"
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

    fun downloadUpdateApkAsync(onReadyToInstall: (File) -> Unit) {
        val check = latestUpdateCheckResult ?: return
        val installer = check.installerAsset ?: return
        val updatesDir = File(context.cacheDir, "updates")
        val existingCached = downloadedUpdateApkFile?.takeIf { it.name == installer.name }
        val existingSha = downloadedUpdateExpectedSha256
        if (existingCached != null) {
            scope.launch(Dispatchers.IO) {
                val ok = AppUpdateManager.verifyCachedInstaller(existingCached, updatesDir, existingSha)
                if (ok) {
                    withContext(Dispatchers.Main) { onReadyToInstall(existingCached) }
                } else {
                    downloadedUpdateApkFile = null
                    downloadedUpdateExpectedSha256 = null
                    _appUpdateStateFlow.update {
                        it.copy(
                            readyToInstall = false,
                            errorMessage = "Cached update failed integrity verification; please retry download."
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
                val apkFile = AppUpdateManager.downloadVerifiedInstaller(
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
                downloadedUpdateApkFile = apkFile
                downloadedUpdateExpectedSha256 = AppUpdateManager.computeSha256Hex(apkFile)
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
                withContext(Dispatchers.Main) {
                    onReadyToInstall(apkFile)
                }
            } catch (t: Throwable) {
                log("APK update download failed: ${t.message}")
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

    /**
     * Called with (title, body) to show a heads-up consent notification for a Wi-Fi Direct
     * connection request, and with (null, null) to remove it.
     */
    var onConsentNotification: ((String?, String?) -> Unit)? = null

    internal class W2p2ConsentState(
        val key: String,
        val ecdhPair: EphemeralEcdhKeyPair,
        val material: W2p2SessionMaterial
    ) {
        @Volatile var approved: Boolean = false
        @Volatile var deferred: CompletableDeferred<Boolean>? = null
        val remember = AtomicBoolean(false)
    }

    private fun trustedPeerFingerprints(): Set<String> =
        prefs.getStringSet("trusted_peer_fps", emptySet())?.toSet().orEmpty()

    /** True when the user chose "Always allow" for this Mac's TLS certificate fingerprint. */
    internal fun isTrustedPeer(fingerprint: String?): Boolean {
        if (!isValidSha256Fingerprint(fingerprint)) return false
        return normalizeTlsFingerprint(fingerprint!!) in trustedPeerFingerprints()
    }

    fun trustPeer(fingerprint: String) {
        if (!isValidSha256Fingerprint(fingerprint)) return
        val norm = normalizeTlsFingerprint(fingerprint)
        val current = trustedPeerFingerprints()
        if (norm in current || current.size >= 128) return
        val updated = current + norm
        prefs.edit { putStringSet("trusted_peer_fps", updated) }
    }

    fun forgetTrustedPeers() {
        prefs.edit { remove("trusted_peer_fps") }
    }

    private fun allowW2p2Request(peerKey: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(w2p2PeerLimiters) {
            if (w2p2PeerLimiters.size >= 64 && !w2p2PeerLimiters.containsKey(peerKey)) {
                val oldestKey = w2p2PeerLimiters.keys.firstOrNull()
                if (oldestKey != null) w2p2PeerLimiters.remove(oldestKey)
            }
            val perPeer = w2p2PeerLimiters.getOrPut(peerKey) { SlidingWindowLimiter(W2P2_RATE_LIMIT_PER_PEER, W2P2_RATE_WINDOW_MS) }
            return perPeer.tryAcquire(now) && w2p2GlobalLimiter.tryAcquire(now)
        }
    }

    private fun clearW2p2ConsentPrompt(cs: W2p2ConsentState) {
        val d = cs.deferred ?: return
        _incomingAsk.value?.takeIf { it.decision === d }?.let { _incomingAsk.compareAndSet(it, null) }
        if (!d.isCompleted) d.complete(false)
        onConsentNotification?.invoke(null, null)
    }

    var onItemReceived: ((ReceivedItem) -> Unit)? = null
    var onTransferProgress: ((String, Int, Long, Long, Long, Boolean, Boolean, String) -> Unit)? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _localEndpoints = MutableStateFlow<List<String>>(emptyList())
    val localEndpoints: StateFlow<List<String>> = _localEndpoints.asStateFlow()

    // Strict live P2P discovery: only actively advertising BLE peers within PEER_TTL_MS
    private val _peers = MutableStateFlow<List<GlideDropPeer>>(emptyList())
    val peers: StateFlow<List<GlideDropPeer>> = _peers.asStateFlow()

    private val _incomingAsk = MutableStateFlow<IncomingAskPrompt?>(null)
    val incomingAsk: StateFlow<IncomingAskPrompt?> = _incomingAsk.asStateFlow()

    private val _receivedItems = MutableStateFlow<List<ReceivedItem>>(loadHistory())
    val receivedItems: StateFlow<List<ReceivedItem>> = _receivedItems.asStateFlow()

    private val _transferProgress = MutableStateFlow<TransferProgress?>(null)
    val transferProgress: StateFlow<TransferProgress?> = _transferProgress.asStateFlow()

    private val _p2pStatus = MutableStateFlow("Starting BLE + 5GHz Wi-Fi Direct P2P\u2026")
    val p2pStatus: StateFlow<String> = _p2pStatus.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _bluetoothEnabled = MutableStateFlow(true)
    val bluetoothEnabled: StateFlow<Boolean> = _bluetoothEnabled.asStateFlow()

    private val _wifiEnabled = MutableStateFlow(true)
    val wifiEnabled: StateFlow<Boolean> = _wifiEnabled.asStateFlow()

    private val _permissionsGranted = MutableStateFlow(true)
    val permissionsGranted: StateFlow<Boolean> = _permissionsGranted.asStateFlow()

    @Volatile
    private var transferCancelled = false
    @Volatile
    private var activeTransferSocket: java.io.Closeable? = null
    @Volatile
    private var activeTransferIsP2p = false
    @Volatile
    private var activePublicationStream: OutputStream? = null
    @Volatile
    private var radioReceiverRegistered = false

    private var transferWakeLock: PowerManager.WakeLock? = null
    private var transferWifiLock: WifiManager.WifiLock? = null
    private val transferLockStateLock = Any()
    private var transferLockRefCount = 0

    private fun acquireTransferLocks() {
        synchronized(transferLockStateLock) {
            transferLockRefCount++
            if (transferLockRefCount > 1 && transferWakeLock?.isHeld == true && transferWifiLock?.isHeld == true) {
                return
            }
            runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (transferWakeLock == null) {
                    transferWakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "glidedrop:transfer_node_lock")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (transferWakeLock?.isHeld != true) {
                    transferWakeLock?.acquire(60 * 60 * 1000L) // 1 hour max
                }
            }
            runCatching {
                val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (transferWifiLock == null && wm != null) {
                    @Suppress("DEPRECATION")
                    val preferredMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    transferWifiLock = (runCatching {
                        wm.createWifiLock(preferredMode, "glidedrop:transfer_wifi_lock")
                    }.getOrNull() ?: runCatching {
                        @Suppress("DEPRECATION")
                        wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "glidedrop:transfer_wifi_lock")
                    }.getOrNull())?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (transferWifiLock?.isHeld != true) {
                    transferWifiLock?.acquire()
                }
            }
        }
    }

    private fun releaseTransferLocks() {
        synchronized(transferLockStateLock) {
            if (transferLockRefCount > 0) {
                transferLockRefCount--
            }
            if (transferLockRefCount > 0) {
                return
            }
            runCatching {
                if (transferWakeLock?.isHeld == true) transferWakeLock?.release()
            }
            runCatching {
                if (transferWifiLock?.isHeld == true) transferWifiLock?.release()
            }
        }
    }

    private val radioStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action
            scope.launch(Dispatchers.IO) {
                refreshSystemReadiness()
                if (action == WifiManager.WIFI_STATE_CHANGED_ACTION && !_wifiEnabled.value) {
                    stopWifiDirectGroup()
                } else if (action == WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) {
                    val generation = wifiGroupGeneration.get()
                    val mgr = wifiP2pManager ?: return@launch
                    val ch = wifiP2pChannel ?: return@launch
                    runCatching {
                        requestWifiDirectGroupInfo(mgr, ch) { group ->
                            if (generation == wifiGroupGeneration.get()) {
                                val peerDisconnected = group == null || (group.isGroupOwner && group.clientList.isNullOrEmpty())
                                if (peerDisconnected && activeTransferIsP2p) {
                                    log("5GHz Wi-Fi Direct peer disconnected during active transfer — aborting transfer state")
                                    runCatching { activeTransferSocket?.close() }
                                    _incomingAsk.value?.let { ask ->
                                        if (_incomingAsk.compareAndSet(ask, null)) {
                                            ask.decision.complete(false)
                                        }
                                    }
                                    onConsentNotification?.invoke(null, null)
                                }
                                if (group == null && wifiDirectCreds.isNotEmpty()) {
                                    stopWifiDirectGroup()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun hasWifiDirectPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun requestWifiDirectGroupInfo(
        mgr: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        onDenied: (() -> Unit)? = null,
        onResult: (WifiP2pGroup?) -> Unit,
    ) {
        if (!hasWifiDirectPermission()) {
            onDenied?.invoke()
            return
        }
        mgr.requestGroupInfo(ch, onResult)
    }

    fun refreshSystemReadiness() {
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val bluetoothGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
        }
        val btOn = bluetoothGranted && runCatching { bm?.adapter?.isEnabled == true }.getOrDefault(false)
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wfOn = wm?.isWifiEnabled == true
        val localNetOk = Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(context, "android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED
        val btScanAdvGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED
        }
        val permsOk = bluetoothGranted && btScanAdvGranted && localNetOk && hasWifiDirectPermission()
        val prevBt = _bluetoothEnabled.value
        val prevWifi = _wifiEnabled.value
        _bluetoothEnabled.value = btOn
        _wifiEnabled.value = wfOn
        _permissionsGranted.value = permsOk
        if (_running.value && !permsOk) {
            scope.launch(Dispatchers.IO) { stop() }
            return
        }
        if (btOn && (!prevBt || localBlePsm <= 0) && _running.value && permsOk) {
            scope.launch(Dispatchers.IO) { startBleWake() }
            if (quickShareInteropEnabled) {
                scope.launch(Dispatchers.IO) {
                    quickShareServer?.let { srv ->
                        nearbyQuickShareController.startRfcommServer { conn ->
                            srv.acceptExternalConnection(conn)
                        }
                    }
                }
            }
        }
        if (!btOn && prevBt) {
            nearbyQuickShareController.stopRfcommServer()
        }
        if (_running.value && permsOk && wfOn && !prevWifi) {
            scope.launch(Dispatchers.IO) { nudgeLanDiscoveryAfterNetworkChange() }
        }
    }

    fun cancelActiveTransfer() {
        val cancelledTx = synchronized(pendingTxLock) {
            transferCancelled = true
            activeInteropCancelSignal?.set(true)
            val tx = pendingMacTx
            pendingMacTx = null
            tx
        }
        val pullIt = pendingP2pPulls.entries.iterator()
        while (pullIt.hasNext()) {
            val e = pullIt.next()
            e.value.pullCompleted.complete(false)
            pullIt.remove()
        }
        pendingDesktopP2pPeers.clear()
        dismissLocalSendPin()
        _transferProgress.value = null
        clearProgressNotification()
        _incomingAsk.value?.let { ask ->
            _incomingAsk.value = null
            ask.decision.complete(false)
        }
        onTransferProgress?.invoke("Transfer cancelled", -1, 0L, 0L, 0L, false, false, "")
        cancelledTx?.let { tx ->
            tx.tryClaim()
            tx.result.complete(false)
        }
        val sockToClose = activeTransferSocket
        activeTransferSocket = null
        val pubToClose = activePublicationStream
        activePublicationStream = null
        clearLastMacSessionState()
        clearIncomingSessionTokens()
        scope.launch(Dispatchers.IO) {
            runCatching { (sockToClose as? java.net.Socket)?.setSoLinger(true, 0) }
            runCatching { sockToClose?.close() }
            runCatching { pubToClose?.close() }
            runCatching { localSendEngine?.cancelActiveIncomingSessions() }
            runCatching { quickShareServer?.cancelActiveIncomingSessions() }
            if (sockToClose != null || pubToClose != null) {
                delay(150L)
            }
            stopWifiDirectGroup()
        }
        log("Transfer cancelled by user")
    }

    private fun loadHistory(): List<ReceivedItem> {
        val raw = prefs.getString("history_v2", null) ?: return emptyList()
        return raw.lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val p = line.split('\t')
                if (p.size >= 7) {
                    val isUrl = p[2].toBoolean()
                    val cleanTarget = sanitizeHistoryField(p[1])
                    if (isUrl && !UriSecurity.isSafeWebUrl(cleanTarget)) {
                        return@mapNotNull null
                    }
                    val decodedText = p.getOrNull(7)
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { enc ->
                            runCatching {
                                String(Base64.getUrlDecoder().decode(enc), StandardCharsets.UTF_8)
                            }.getOrNull()
                        }
                    ReceivedItem(
                        title = sanitizeHistoryField(p[0]).ifEmpty { "GlideDrop item" },
                        pathOrUrl = cleanTarget,
                        isUrl = isUrl,
                        sizeBytes = (p[3].toLongOrNull() ?: 0L).coerceAtLeast(0L),
                        isOutgoing = p[4].toBoolean(),
                        peerName = sanitizeHistoryField(p[5]).ifEmpty { "Nearby Peer" },
                        timestampMs = p[6].toLongOrNull() ?: System.currentTimeMillis(),
                        textContent = decodedText
                    )
                } else null
            }
            .toList()
    }

    private fun serializeHistory(items: List<ReceivedItem>): String = items.joinToString("\n") {
        val cleanTitle = sanitizeHistoryField(it.title)
        val cleanTarget = sanitizeHistoryField(it.pathOrUrl)
        val cleanPeer = sanitizeHistoryField(it.peerName)
        val encodedText = it.textContent
            ?.takeIf { txt -> txt.isNotEmpty() }
            ?.take(16_384)
            ?.let { txt -> Base64.getUrlEncoder().withoutPadding().encodeToString(txt.toByteArray(StandardCharsets.UTF_8)) }
            .orEmpty()
        "$cleanTitle\t$cleanTarget\t${it.isUrl}\t${it.sizeBytes}\t${it.isOutgoing}\t$cleanPeer\t${it.timestampMs}\t$encodedText"
    }

    private val historyStateLock = Any()

    private fun recordHistoryItem(item: ReceivedItem) {
        recordHistoryItems(listOf(item))
    }

    private fun recordHistoryItems(items: List<ReceivedItem>) {
        if (items.isEmpty()) return
        val cleaned = items.mapNotNull { item ->
            val cleanTarget = sanitizeHistoryField(item.pathOrUrl)
            if (item.isUrl && !UriSecurity.isSafeWebUrl(cleanTarget)) return@mapNotNull null
            item.copy(
                title = sanitizeHistoryField(item.title).ifEmpty { "GlideDrop item" },
                pathOrUrl = cleanTarget,
                peerName = sanitizeHistoryField(item.peerName).ifEmpty { "Nearby Peer" }
            )
        }
        if (cleaned.isEmpty()) return
        val next = synchronized(historyStateLock) {
            val updated = (cleaned.reversed() + _receivedItems.value).take(60)
            _receivedItems.value = updated
            updated
        }
        scope.launch(Dispatchers.IO) {
            historyPersistMutex.withLock {
                val serialized = serializeHistory(next)
                prefs.edit { putString("history_v2", serialized) }
            }
        }
    }

    /**
     * Removes entries from the in-app history list only. It never deletes, moves or revokes access to
     * the received files themselves (Downloads/GlideDrop stays untouched).
     * [filter]: 0 = all entries, 1 = received only, 2 = sent only (matches the History tab chips).
     */
    fun clearReceivedItems(filter: Int = 0) {
        val next = synchronized(historyStateLock) {
            val updated = when (filter) {
                1 -> _receivedItems.value.filter { it.isOutgoing }
                2 -> _receivedItems.value.filter { !it.isOutgoing }
                else -> emptyList()
            }
            _receivedItems.value = updated
            updated
        }
        scope.launch(Dispatchers.IO) {
            historyPersistMutex.withLock {
                if (next.isEmpty()) prefs.edit { remove("history_v2") }
                else prefs.edit { putString("history_v2", serializeHistory(next)) }
            }
        }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    /**
     * Refreshes BLE scanning and advertisement without closing the active L2CAP server socket,
     * preventing duplicate PSM / RPA advertisements on the Mac radar.
     */
    fun refreshP2p() {
        refreshSystemReadiness()
        scope.launch(Dispatchers.IO) {
            if (!_running.value) {
                start()
                return@launch
            }
            if (!transferMutex.isLocked && activeTransferSocket == null) {
                restartBleScanOnly()
                restartBleAdvertisingOnly()
            }
            broadcastDesktopDiscoveryBeacon()
            lanMdnsDiscovery?.let { mdns ->
                mdns.ensureDiscoveryRunning(
                    includeLocalSend = localSendInteropEnabled,
                    includeQuickShare = quickShareInteropEnabled
                )
                if (localSendInteropEnabled) {
                    localSendEngine?.currentDeviceInfo()?.let { mdns.startLocalSendAdvertising(it) }
                }
                if (quickShareInteropEnabled) {
                    quickShareServer?.let { srv ->
                        mdns.startQuickShareAdvertising(
                            endpointId = srv.endpointId,
                            deviceName = deviceName,
                            port = srv.boundPort,
                            deviceType = QuickShareMdns.DeviceType.PHONE
                        )
                    }
                }
            }
            if (localSendInteropEnabled) {
                localSendEngine?.announceMulticast(announce = true)
            }
            refreshLocalAddresses()
        }
    }

    private fun clearProgressNotification() {
        _transferProgress.value = null
        onTransferProgress?.invoke("", -1, 0L, 0L, 0L, true, false, "")
    }

    private fun beginIncomingTransfer(owner: Any, wifiHandoff: Boolean = false): Boolean {
        if (!_running.value || (incomingWifiHandshakePending && !wifiHandoff) || !transferMutex.tryLock(owner)) return false
        transferCancelled = false
        wifiTeardownJob?.cancel()
        acquireTransferLocks()
        return true
    }

    private fun scheduleWifiDirectIdleTeardown(delayMs: Long = 65_000L) {
        wifiTeardownJob?.cancel()
        val generation = wifiGroupGeneration.get()
        wifiTeardownJob = scope.launch {
            kotlinx.coroutines.delay(delayMs)
            if (generation != wifiGroupGeneration.get()) return@launch
            val owner = Any()
            if (!transferMutex.tryLock(owner)) return@launch
            try {
                if (activeTransferSocket == null && pendingMacTx == null) {
                    incomingWifiHandshakePending = false
                    clearProgressNotification()
                    stopWifiDirectGroup()
                }
            } finally {
                transferMutex.unlock(owner)
            }
        }
    }

    @Volatile private var cachedProgressPeer: Pair<String, String>? = null
    @Volatile private var cachedProgressLabel: Pair<String, String>? = null

    private fun sanitizeProgressPeer(peerName: String): String {
        val raw = peerName.substringBefore(" (PSM")
        cachedProgressPeer?.let { if (it.first == raw) return it.second }
        return sanitizeUiText(raw, maxLen = 64, fallback = "Nearby Peer").also {
            cachedProgressPeer = raw to it
        }
    }

    private fun sanitizeProgressLabel(label: String): String {
        cachedProgressLabel?.let { if (it.first == label) return it.second }
        return sanitizeUiText(label, maxLen = 160, fallback = "Transfer").also {
            cachedProgressLabel = label to it
        }
    }

    private fun reportConnecting(
        label: String,
        total: Long,
        fileCount: Int,
        isSending: Boolean,
        phase: String,
        peerName: String = learnedMacName ?: "Nearby Peer",
        verificationCode: String? = null,
        verificationHint: String? = null
    ) {
        if (transferCancelled) return
        val cleanPeer = sanitizeProgressPeer(peerName)
        val cleanLabel = sanitizeProgressLabel(label)
        val cleanPhase = sanitizeUiText(phase, maxLen = 160, fallback = "")
        _transferProgress.value = TransferProgress(
            label = cleanLabel,
            percent = 0,
            doneBytes = 0L,
            totalBytes = total,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            fileCount = fileCount.coerceAtLeast(1),
            isSending = isSending,
            isConnecting = true,
            phase = cleanPhase,
            peerName = cleanPeer,
            verificationCode = verificationCode,
            verificationHint = verificationHint
        )
        onTransferProgress?.invoke(cleanLabel, 0, 0L, total, 0L, isSending, true, cleanPhase)
    }

    private fun reportFinalizing(
        label: String,
        total: Long,
        fileCount: Int,
        isSending: Boolean,
        phase: String,
        peerName: String = learnedMacName ?: "Nearby Peer"
    ) {
        if (transferCancelled) return
        val cleanPeer = sanitizeProgressPeer(peerName)
        val cleanLabel = sanitizeProgressLabel(label)
        val cleanPhase = sanitizeUiText(phase, maxLen = 160, fallback = "")
        _transferProgress.value = TransferProgress(
            label = cleanLabel,
            percent = 99,
            doneBytes = total,
            totalBytes = total,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            fileCount = fileCount.coerceAtLeast(1),
            isSending = isSending,
            isConnecting = false,
            phase = cleanPhase,
            peerName = cleanPeer
        )
        onTransferProgress?.invoke(cleanLabel, 99, total, total, 0L, isSending, false, cleanPhase)
    }

    private fun isValidPeerTransferIp(ip: String): Boolean {
        return isAddressInActiveP2pSubnet(ip) && isValidPeerTransferIp(ip, activeP2pSubnets())
    }

    private fun readBleLineBounded(sock: BluetoothSocket, inp: InputStream, timeoutMs: Long): String? {
        val timer = scope.launch(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (isActive) {
                if (transferCancelled) {
                    runCatching { sock.close() }
                    break
                }
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0L) {
                    runCatching { sock.close() }
                    break
                }
                kotlinx.coroutines.delay(minOf(200L, rem))
            }
        }
        return try {
            readHttpLine(inp)
        } finally {
            timer.cancel()
        }
    }

    private fun reportProgress(
        label: String,
        pct: Int,
        done: Long,
        total: Long,
        startedAtMs: Long,
        fileCount: Int,
        isSending: Boolean,
        peerName: String = learnedMacName ?: "Nearby Peer",
        phaseOverride: String? = null,
        initialDoneBytes: Long = 0L,
        verificationCode: String? = null,
        verificationHint: String? = null
    ) {
        if (pct >= 100) {
            _transferProgress.value = null
            onTransferProgress?.invoke(label, 100, total, total, 0L, isSending, false, "")
            return
        }
        val cleanPeer = sanitizeProgressPeer(peerName)
        val cleanLabel = sanitizeProgressLabel(label)
        val phaseLabel = phaseOverride?.takeIf { it.isNotBlank() } ?: if (isSending) "Sending files" else "Receiving files"
        val elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(120L)
        val transferredBytes = (done - initialDoneBytes).coerceAtLeast(0L)
        val speedBps = (transferredBytes * 1000L) / elapsedMs
        val remBytes = (total - done).coerceAtLeast(0L)
        val etaSec = if (speedBps > 0L && elapsedMs >= 500L && transferredBytes >= 65_536L) remBytes / speedBps else 0L
        _transferProgress.value = TransferProgress(
            label = cleanLabel,
            percent = pct.coerceIn(0, 99),
            doneBytes = done,
            totalBytes = total,
            speedBytesPerSec = speedBps,
            etaSeconds = etaSec,
            fileCount = fileCount,
            isSending = isSending,
            isConnecting = false,
            phase = phaseLabel,
            peerName = cleanPeer,
            verificationCode = verificationCode,
            verificationHint = verificationHint
        )
        onTransferProgress?.invoke(cleanLabel, pct, done, total, speedBps, isSending, false, phaseLabel)
    }

    private val serverSslContext: SSLContext by lazy { buildServerSslContext() }
    private var serverSocket: java.net.ServerSocket? = null
    private var bleAdvertiser: BluetoothLeAdvertiser? = null
    private val activeAdvertiseCallbacks = Collections.synchronizedList(mutableListOf<AdvertiseCallback>())
    private var bleScanner: BluetoothLeScanner? = null
    private var bleScanCallback: ScanCallback? = null
    @Volatile private var bleScanLastStartedMs: Long = 0L
    @Volatile private var bleScanCurrentLowLatency: Boolean = false
    @Volatile private var lastAdvertisedPsm: Int = 0
    private var l2capServer: BluetoothServerSocket? = null
    private val activeL2capConnections = java.util.concurrent.atomic.AtomicInteger(0)
    private val w2p2GlobalLimiter = SlidingWindowLimiter(W2P2_RATE_LIMIT_GLOBAL, W2P2_RATE_WINDOW_MS)
    private val w2p2PeerLimiters = LinkedHashMap<String, SlidingWindowLimiter>(64, 0.75f, true)
    private val historyPersistMutex = Mutex()
    private val bleScanBurstGen = java.util.concurrent.atomic.AtomicInteger(0)
    private val bleAdvRetryGen = java.util.concurrent.atomic.AtomicInteger(0)
    private var gattServer: BluetoothGattServer? = null
    private var wifiP2pManager: WifiP2pManager? = null
    private var wifiP2pChannel: WifiP2pManager.Channel? = null
    @Volatile
    private var wifiDirectCreds: String = ""
    @Volatile
    private var bleMacDevice: BluetoothDevice? = null
    @Volatile
    private var bleMacPsm: Int = 0
    @Volatile
    private var localBlePsm: Int = 0
    @Volatile
    private var learnedMacName: String? = null
    @Volatile
    private var lastMacP2pIp: String = ""
    @Volatile
    private var lastMacP2pPort: Int = 0
    @Volatile
    private var lastMacUdpKeepalivePort: Int = 0
    @Volatile
    private var lastMacTlsFingerprint: String = ""
    @Volatile
    private var lastMacSessionToken: String = ""
    @Volatile
    private var activeWifiDirectGoIp: String = ""
    @Volatile
    private var activeWifiDirectPrefixLen: Int = 0
    @Volatile
    private var activeP2pNetworkCidr: String = ""
    @Volatile
    private var activeP2pInterfaceName: String? = null
    @Volatile
    private var hasResolvedActualGoIp: Boolean = false
    @Volatile
    private var actualHttpsPort: Int = 0
    @Volatile
    private var activeGroupSsid: String = ""
    @Volatile
    private var activeGroupPassphrase: String = ""
    private val discoveredPeersMap = ConcurrentHashMap<String, GlideDropPeer>()
    private val bleDevicesByAddress = ConcurrentHashMap<String, BluetoothDevice>()
    private val pingDevicesByAddress = ConcurrentHashMap<String, BluetoothDevice>()
    private val desktopPeerTlsFingerprints = ConcurrentHashMap<String, String>()
    private val desktopPeerLastSeenByIp = ConcurrentHashMap<String, Long>()
    private val desktopServiceIdToPeerId = ConcurrentHashMap<String, String>()
    private data class PendingP2pPull(
        val token: String,
        val expectedClientFp: String,
        val entries: List<GlideDropCodec.OutgoingEntry>,
        val totalBytes: Long,
        val label: String,
        val fileCount: Int,
        val peerName: String,
        val pullStarted: AtomicBoolean = AtomicBoolean(false),
        val pullCompleted: CompletableDeferred<Boolean> = CompletableDeferred(),
        val expiresAtMs: Long
    )

    private val protocolAvailabilityResolver = ProtocolAvailabilityResolver()
    @Volatile
    private var lanMdnsDiscovery: LanMdnsDiscovery? = null
    @Volatile
    private var usbLoopbackAcceptor: LoopbackUsbMtlsAcceptor? = null
    private val interopLifecycleLock = Any()
    @Volatile
    private var localSendEngine: LocalSendEngine? = null
    @Volatile
    private var quickShareServer: QuickShareEngine.QuickShareServer? = null
    @Volatile
    private var activeInteropCancelSignal: AtomicBoolean? = null
    private val localSendMdnsPeersById = ConcurrentHashMap<String, LocalSendPeer>()
    private val localSendMulticastPeersById = ConcurrentHashMap<String, LocalSendPeer>()
    private val localSendMdnsKeyToPeerId = ConcurrentHashMap<String, String>()
    private val quickShareMdnsPeersById = ConcurrentHashMap<String, QuickShareMdnsPeer>()
    private val quickShareMdnsKeyToPeerId = ConcurrentHashMap<String, String>()
    private val quickShareBlePeersById = ConcurrentHashMap<String, NearbyQuickShareBlePeer>()
    private val nearbyQuickShareController: NearbyQuickShareController by lazy {
        NearbyQuickShareController(
            context = context,
            scope = scope,
            logger = { msg -> log(msg) },
            onPeerDiscovered = { blePeer ->
                if (_running.value && quickShareInteropEnabled) {
                    quickShareBlePeersById[blePeer.id] = blePeer
                    syncDiscoveredPeersFlow()
                }
            },
            onPeerExpired = { id ->
                if (quickShareBlePeersById.remove(id) != null) {
                    discoveredPeersMap.remove(id)
                    syncDiscoveredPeersFlow()
                }
            }
        )
    }
    private val localSendSessionItems = ConcurrentHashMap<String, MutableList<ReceivedItem>>()
    private val interopInboxDir: File by lazy {
        File(context.cacheDir, "interop_inbox").apply { mkdirs() }
    }
    private val quickShareOutgoingStageDir: File by lazy {
        File(context.cacheDir, "qs_outgoing_stage").apply { mkdirs() }
    }
    private data class UsbReversePeerInfo(
        val name: String,
        val platform: String,
        val fp: String,
        val lastSeenMs: Long
    )
    private val lanMdnsPeersById = ConcurrentHashMap<String, LanMdnsPeer>()
    private val lanRoutesByPeerId = ConcurrentHashMap<String, LanRouteMeta>()
    private val lanRoutesByFp = ConcurrentHashMap<String, LanRouteMeta>()
    private val lanRoutesByBaseName = ConcurrentHashMap<String, LanRouteMeta>()
    private val usbPinnedLoopbackFps = ConcurrentHashMap<String, String>()
    @Volatile
    private var cachedUsbReversePeer: UsbReversePeerInfo? = null
    @Volatile
    private var lastUsbReverseProbeMs: Long = 0L
    private val usbReverseProbing = AtomicBoolean(false)

    private val desktopServicePinnedFps = ConcurrentHashMap<String, String>()
    private val pendingDesktopP2pPeers = ConcurrentHashMap<String, Long>()
    private val pendingP2pPulls = ConcurrentHashMap<String, PendingP2pPull>()
    private val knownDesktopPeerIps = ConcurrentHashMap<String, Long>()
    private val desktopUnicastSweepInFlight = AtomicBoolean(false)
    private val lastDesktopUnicastReplyMs = ConcurrentHashMap<String, Long>()
    private val desktopAskLimiters = LinkedHashMap<String, SlidingWindowLimiter>()
    private val askPromptMutex = Mutex()
    private val activeHttpsConnections = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile var lastTransferError: String? = null
    @Volatile private var lastBeaconSendErrorAtMs: Long = 0L
    @Volatile private var cachedLocalTlsFingerprint: String? = null
    @Volatile private var cachedLocalNetAtMs: Long = 0L
    @Volatile private var cachedLocalBroadcasts: List<InetAddress> = emptyList()
    @Volatile private var cachedLocalSubnets: List<Pair<ByteArray, Int>> = emptyList()
    private val localNetCacheLock = Any()
    private val pinnedClientSslContextCache = object : LinkedHashMap<String, SSLContext>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SSLContext>?): Boolean = size > 16
    }

    private fun resolveActiveStaWifiNetwork(targetIp: String? = null): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        fun matchesTargetOrHasIpv4(net: Network): Boolean {
            val lp = cm.getLinkProperties(net) ?: return false
            val v4Cidrs = lp.linkAddresses.mapNotNull { la ->
                val v4 = la.address as? Inet4Address ?: return@mapNotNull null
                if (v4.isLoopbackAddress) return@mapNotNull null
                val host = v4.hostAddress?.substringBefore('%') ?: return@mapNotNull null
                computeNetworkCidr(host, la.prefixLength)?.let { parseCidr(it) }
            }
            if (v4Cidrs.isEmpty()) return false
            return targetIp == null || isIpInCidrList(targetIp, v4Cidrs)
        }
        val tracked = trackedStaWifiNetwork
        if (tracked != null && !isP2pNetwork(cm, tracked)) {
            val caps = cm.getNetworkCapabilities(tracked)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true && matchesTargetOrHasIpv4(tracked)) {
                return tracked
            }
        }
        @Suppress("DEPRECATION")
        val allNets = runCatching { cm.allNetworks }.getOrNull().orEmpty()
        var firstWifi: Network? = null
        for (net in allNets) {
            if (isP2pNetwork(cm, net)) continue
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            if (matchesTargetOrHasIpv4(net)) return net
            if (firstWifi == null && targetIp == null) {
                firstWifi = net
            }
        }
        if (targetIp != null) {
            for (net in allNets) {
                if (isP2pNetwork(cm, net)) continue
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                val lp = cm.getLinkProperties(net) ?: continue
                if (lp.linkAddresses.any { (it.address as? Inet4Address)?.isLoopbackAddress == false }) {
                    return net
                }
            }
        }
        return firstWifi
    }

    private fun allowDesktopAsk(remoteIp: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(desktopAskLimiters) {
            if (desktopAskLimiters.size >= 64 && !desktopAskLimiters.containsKey(remoteIp)) {
                val oldestIp = desktopAskLimiters.keys.firstOrNull()
                if (oldestIp != null) desktopAskLimiters.remove(oldestIp)
            }
            val limiter = desktopAskLimiters.getOrPut(remoteIp) { SlidingWindowLimiter(4, 60_000L) }
            return limiter.tryAcquire(now)
        }
    }

    private fun refreshLocalNetCacheIfNeeded(force: Boolean = false): Pair<List<InetAddress>, List<Pair<ByteArray, Int>>> {
        val now = System.currentTimeMillis()
        if (!force && (now - cachedLocalNetAtMs) < 10_000L && cachedLocalSubnets.isNotEmpty()) {
            return cachedLocalBroadcasts to cachedLocalSubnets
        }
        synchronized(localNetCacheLock) {
            val nowLocked = System.currentTimeMillis()
            if (!force && (nowLocked - cachedLocalNetAtMs) < 10_000L && cachedLocalSubnets.isNotEmpty()) {
                return cachedLocalBroadcasts to cachedLocalSubnets
            }
            val broadcasts = LinkedHashSet<InetAddress>()
            val subnets = ArrayList<Pair<ByteArray, Int>>()
            fun recordIpv4(addr: Inet4Address, prefixRaw: Int, ifaceBroadcast: InetAddress? = null) {
                if (addr.isLoopbackAddress) return
                val prefix = prefixRaw.coerceIn(1, 32)
                subnets.add(addr.address to prefix)
                computeIpv4BroadcastAddress(addr.address, prefix)?.let { broadcasts.add(it) }
                if (ifaceBroadcast is Inet4Address && !ifaceBroadcast.isLoopbackAddress && !ifaceBroadcast.isAnyLocalAddress) {
                    broadcasts.add(ifaceBroadcast)
                }
            }
            runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val wifiNet = resolveActiveStaWifiNetwork()
                if (wifiNet != null && cm != null) {
                    cm.getLinkProperties(wifiNet)?.linkAddresses?.forEach { la ->
                        val addr = la.address
                        if (addr is Inet4Address) {
                            recordIpv4(addr, la.prefixLength)
                        }
                    }
                }
            }
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    for (ifAddr in nif.interfaceAddresses) {
                        val addr = ifAddr.address
                        if (addr is Inet4Address) {
                            recordIpv4(addr, ifAddr.networkPrefixLength.toInt(), ifAddr.broadcast)
                        }
                    }
                }
            }
            runCatching { broadcasts.add(InetAddress.getByName("255.255.255.255")) }
            val bList = broadcasts.toList()
            val sList = subnets.toList()
            cachedLocalBroadcasts = bList
            cachedLocalSubnets = sList
            cachedLocalNetAtMs = System.currentTimeMillis()
            return bList to sList
        }
    }

    private fun isAllowedLanOrP2pPeerIp(remoteIp: String): Boolean {
        val (_, localSubnets) = refreshLocalNetCacheIfNeeded()
        if (isSameLocalSubnet(remoteIp) && isValidLanSubnetTransferIp(remoteIp, localSubnets)) {
            return true
        }
        return isAddressInActiveP2pSubnet(remoteIp) && isValidPeerTransferIp(remoteIp, activeP2pSubnets())
    }

    private fun isValidLanOrP2pPeerIp(remoteIp: String): Boolean {
        if (isValidPeerTransferIp(remoteIp, activeP2pSubnets())) return true
        val (_, localSubnets) = refreshLocalNetCacheIfNeeded()
        return isSameLocalSubnet(remoteIp) && isValidLanSubnetTransferIp(remoteIp, localSubnets)
    }

    private fun isSameLocalSubnet(remoteIp: String): Boolean {
        val raw = parseNumericIpBytes(remoteIp) ?: return false
        val bytes = EmbeddedProxyServer.unwrapMappedIpv4Bytes(raw)
        if (bytes.size != 4) return false
        val (_, localSubnets) = refreshLocalNetCacheIfNeeded()
        return localSubnets.any { (net, prefix) -> EmbeddedProxyServer.matchesCidr(bytes, net, prefix) }
    }
    @Volatile
    private var desktopDiscoveryUdpSocket: DatagramSocket? = null
    private var desktopDiscoveryMulticastLock: WifiManager.MulticastLock? = null

    private fun acquireDesktopDiscoveryMulticastLock() {
        runCatching {
            if (desktopDiscoveryMulticastLock?.isHeld == true) return
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val lock = desktopDiscoveryMulticastLock ?: wm.createMulticastLock("glidedrop:desktop_udp_discovery")?.apply {
                setReferenceCounted(false)
            }
            desktopDiscoveryMulticastLock = lock
            lock?.acquire()
        }
    }

    private fun releaseDesktopDiscoveryMulticastLock() {
        runCatching {
            if (desktopDiscoveryMulticastLock?.isHeld == true) {
                desktopDiscoveryMulticastLock?.release()
            }
        }
    }

    private fun syncDiscoveredPeersFlow() {
        val nativePeers = discoveredPeersMap.values
            .filter { it.protocolFamily == PeerProtocolFamily.GLIDEDROP }
            .map { peer -> peer.copy(routes = buildRouteSnapshotForPeer(peer, payloadBytes = 0L)) }

        val dedupedLocalSend = deduplicateLocalSendPeers(
            localSendMdnsPeersById.values + localSendMulticastPeersById.values
        )

        val mergedQuickShare = buildEffectiveQuickSharePeers()
        val next = mergeInteropPeersIntoNativePeers(
            nativePeers = nativePeers,
            lanRoutesByPeerId = lanRoutesByPeerId,
            localSendPeers = dedupedLocalSend,
            quickSharePeers = mergedQuickShare,
            buildInteropRoutes = { peer -> buildRouteSnapshotForPeer(peer, payloadBytes = 0L) }
        ).sortedWith(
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
                (a.rssi / 3) == (b.rssi / 3) &&
                a.routes == b.routes &&
                a.protocolFamily == b.protocolFamily &&
                a.badgeLabel == b.badgeLabel &&
                a.httpUnencrypted == b.httpUnencrypted
        }
        if (!unchanged) {
            _peers.value = next
        }
    }

    private fun isMobileHotspotActive(): Boolean {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wm != null) {
            val apEnabled = runCatching {
                wm.javaClass.getMethod("isWifiApEnabled").invoke(wm) as? Boolean
            }.getOrNull()
            if (apEnabled == true) return true
            val apState = runCatching {
                wm.javaClass.getMethod("getWifiApState").invoke(wm) as? Int
            }.getOrNull()
            if (apState == 13) return true
        }
        return runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching false
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name?.lowercase(Locale.US).orEmpty()
                if (name.startsWith("p2p")) continue
                if (name.startsWith("ap") || name.startsWith("softap") || name.startsWith("swlan")) {
                    val hasV4 = nif.interfaceAddresses.any { (it.address as? Inet4Address)?.isLoopbackAddress == false }
                    if (hasV4) return@runCatching true
                }
            }
            false
        }.getOrDefault(false)
    }

    private fun isUsbNcmPeerIp(remoteIp: String): Boolean {
        val raw = parseNumericIpBytes(remoteIp) ?: return false
        val bytes = EmbeddedProxyServer.unwrapMappedIpv4Bytes(raw)
        if (bytes.size != 4) return false
        val ifaces = AndroidUsbTransport.detectLocalUsbInterfaces()
        return ifaces.any { iface ->
            val cidr = computeNetworkCidr(iface.ipv4Address, iface.prefixLength ?: 24)?.let { parseCidr(it) }
                ?: return@any false
            EmbeddedProxyServer.matchesCidr(bytes, cidr.first, cidr.second)
        }
    }

    private fun resolveBleMacPeerForTarget(peer: GlideDropPeer): GlideDropPeer? {
        if (peer.id.startsWith("ble-") || peer.id.startsWith("ping-")) {
            val addr = peer.host.removePrefix("ble://")
            return if (peer.port > 0 || bleDevicesByAddress.containsKey(addr) || pingDevicesByAddress.containsKey(addr)) peer else null
        }
        val lanMeta = matchLanRouteForPeer(peer)
        val isMac = peer.id == "usb-reverse" ||
            lanMeta?.platform.equals("macOS", ignoreCase = true) ||
            peer.name.contains("mac", ignoreCase = true)
        if (!isMac) return null
        val cleanTarget = peer.name.substringBefore(" (PSM").removeSuffix("(macOS)").trim().lowercase(Locale.US)
        val nowMs = System.currentTimeMillis()
        val liveBle = discoveredPeersMap.values.filter {
            (it.id.startsWith("ble-") || it.id.startsWith("ping-")) &&
                (nowMs - it.lastSeenMs) <= PEER_TTL_MS &&
                it.port > 0
        }
        liveBle.firstOrNull { cand ->
            val candName = cand.name.substringBefore(" (PSM").trim().lowercase(Locale.US)
            cleanTarget.isNotEmpty() && (candName == cleanTarget || candName.contains(cleanTarget) || cleanTarget.contains(candName))
        }?.let { return it }
        if (liveBle.size == 1) return liveBle.first()
        val dev = bleMacDevice
        val psm = bleMacPsm
        if (dev != null && psm > 0) {
            return GlideDropPeer(
                id = "ble-${dev.address.lowercase(Locale.US)}",
                name = learnedMacName ?: peer.name,
                host = "ble://${dev.address}",
                port = psm,
                rssi = -55,
                transport = "5GHz P2P • BLE",
                lastSeenMs = nowMs
            )
        }
        return null
    }

    private fun matchLanRouteForPeer(peer: GlideDropPeer): LanRouteMeta? {
        lanRoutesByPeerId[peer.id]?.let { return it }
        val fp = desktopPeerTlsFingerprints[peer.id] ?: desktopPeerTlsFingerprints[peer.host]
        if (!fp.isNullOrBlank()) {
            lanRoutesByFp[normalizeTlsFingerprint(fp)]?.let { return it }
        }
        if (peer.id.startsWith("ble-") || peer.id.startsWith("ping-")) {
            val cleanBase = peer.name.substringBefore(" (PSM").removeSuffix("(macOS)").trim().lowercase(Locale.US)
            if (cleanBase.isNotEmpty()) {
                lanRoutesByBaseName[cleanBase]?.let { return it }
            }
            val macRoutes = lanRoutesByPeerId.values.filter { it.platform.equals("macOS", ignoreCase = true) }
            if (macRoutes.size == 1) {
                return macRoutes.first()
            }
        }
        return null
    }

    private fun buildEffectiveQuickSharePeers(): List<QuickShareMdnsPeer> {
        val combined = LinkedHashMap<String, QuickShareMdnsPeer>()
        for (mdns in quickShareMdnsPeersById.values) {
            combined[mdns.id] = mdns
        }
        for (ble in quickShareBlePeersById.values) {
            val matchKey = combined.entries.firstOrNull { (_, existing) ->
                existing.id == ble.id ||
                    (!existing.bluetoothMac.isNullOrBlank() &&
                        existing.bluetoothMac.equals(ble.bluetoothMac, ignoreCase = true)) ||
                    (!isGenericInteropDeviceName(normalizeDeviceNameForInteropMatch(existing.name)) &&
                        normalizeDeviceNameForInteropMatch(existing.name) == normalizeDeviceNameForInteropMatch(ble.name) &&
                        existing.deviceType == ble.deviceType)
            }?.key
            if (matchKey != null) {
                val cur = combined[matchKey]!!
                combined[matchKey] = cur.copy(
                    bluetoothMac = ble.bluetoothMac ?: cur.bluetoothMac,
                    lastSeenMs = maxOf(cur.lastSeenMs, ble.seenAtMs)
                )
            } else {
                combined[ble.id] = QuickShareMdnsPeer(
                    id = ble.id,
                    instanceName = ble.endpointId,
                    endpointId = ble.endpointId,
                    name = ble.name,
                    deviceType = ble.deviceType,
                    host = "",
                    port = 0,
                    visible = true,
                    bluetoothMac = ble.bluetoothMac,
                    lastSeenMs = ble.seenAtMs
                )
            }
        }
        return combined.values.toList()
    }

    private fun resolveEffectiveQuickSharePeer(peer: GlideDropPeer): QuickShareMdnsPeer? {
        val list = buildEffectiveQuickSharePeers()
        list.firstOrNull { it.id == peer.id }?.let { return it }
        val peerBtMac = peer.routes?.quickShareBtMac?.takeIf { it.isNotBlank() }
        if (peerBtMac != null) {
            list.firstOrNull { it.bluetoothMac.equals(peerBtMac, ignoreCase = true) }?.let { return it }
        }
        val normPeerName = normalizeDeviceNameForInteropMatch(peer.name)
        if (!isGenericInteropDeviceName(normPeerName)) {
            list.firstOrNull { normalizeDeviceNameForInteropMatch(it.name) == normPeerName }?.let { return it }
        }
        return null
    }

    private fun buildRouteSnapshotForPeer(
        peer: GlideDropPeer,
        payloadBytes: Long,
        reverseReachableOverride: Boolean? = null,
        usbInterfacesOverride: List<AndroidUsbTransport.AndroidUsbInterface>? = null,
        hasFolderItem: Boolean = false,
        isTextOnlyPayload: Boolean = false
    ): PeerRouteSnapshot {
        val mobileHotspot = isMobileHotspotActive()
        val localWifiConnected = resolveActiveStaWifiNetwork() != null || mobileHotspot
        if (peer.protocolFamily != PeerProtocolFamily.GLIDEDROP) {
            val lsPeer = localSendMdnsPeersById[peer.id] ?: localSendMulticastPeersById[peer.id]
            val qsPeer = resolveEffectiveQuickSharePeer(peer)
            val interopHost = when (peer.protocolFamily) {
                PeerProtocolFamily.LOCALSEND_V2 -> lsPeer?.host ?: peer.host
                PeerProtocolFamily.QUICK_SHARE -> qsPeer?.host?.takeIf { isNonLoopbackLanIpv4(it) }.orEmpty()
                PeerProtocolFamily.GLIDEDROP -> peer.host
            }
            val onSameLan = localWifiConnected && interopHost.isNotBlank() && isSameLocalSubnet(interopHost)
            return buildInteropRouteSnapshot(
                peer = peer,
                payloadBytes = payloadBytes,
                localWifiConnected = localWifiConnected,
                onSameLanSubnet = onSameLan,
                localSendPeer = lsPeer,
                quickSharePeer = qsPeer,
                hasFolderItem = hasFolderItem,
                isTextOnlyPayload = isTextOnlyPayload
            )
        }
        val lanMeta = matchLanRouteForPeer(peer)

        val lanHost = when {
            lanMeta != null -> lanMeta.host
            peer.id.startsWith("desktop-") -> peer.host
            else -> null
        }
        val lanPort = when {
            lanMeta != null -> lanMeta.port
            peer.id.startsWith("desktop-") -> peer.port
            else -> 0
        }
        val lanDiscoveredVia = when {
            lanMeta != null -> lanMeta.discoveredVia
            peer.id.startsWith("desktop-") -> "UDP"
            else -> ""
        }
        var tlsFp = lanMeta?.fp
            ?: desktopPeerTlsFingerprints[peer.id]
            ?: desktopPeerTlsFingerprints[peer.host]

        val reverseInfo = cachedUsbReversePeer
        val reverseReachable = reverseReachableOverride
            ?: (reverseInfo != null && (System.currentTimeMillis() - reverseInfo.lastSeenMs) < 15_000L)
        val usbIfaces = usbInterfacesOverride ?: AndroidUsbTransport.detectLocalUsbInterfaces()

        var usbHost: String? = null
        var usbPort = 0
        var usbInterface: String? = null

        if (reverseReachable) {
            val matchesPeer = peer.id == "usb-reverse" ||
                reverseInfo == null ||
                tlsFp == null ||
                reverseInfo.fp.equals(tlsFp, ignoreCase = true)
            if (matchesPeer) {
                usbHost = "127.0.0.1"
                usbPort = AndroidUsbTransport.USB_REVERSE_MTLS_PORT
                if (tlsFp == null && reverseInfo != null) {
                    tlsFp = reverseInfo.fp
                }
            }
        }

        if (usbHost == null && usbIfaces.isNotEmpty()) {
            val matchingUsbIface = if (!lanHost.isNullOrBlank()) {
                val lanBytes = parseNumericIpBytes(lanHost)?.let { EmbeddedProxyServer.unwrapMappedIpv4Bytes(it) }
                usbIfaces.firstOrNull { iface ->
                    val cidr = computeNetworkCidr(iface.ipv4Address, iface.prefixLength ?: 24)?.let { parseCidr(it) }
                    lanBytes != null && lanBytes.size == 4 && cidr != null &&
                        EmbeddedProxyServer.matchesCidr(lanBytes, cidr.first, cidr.second)
                }
            } else {
                null
            }
            if (matchingUsbIface != null && lanHost != null && lanPort in 1..65535) {
                usbHost = lanHost
                usbPort = lanPort
                usbInterface = matchingUsbIface.name
            } else if (usbIfaces.size == 1 && !lanHost.isNullOrBlank() && lanPort in 1..65535 && isUsbNcmPeerIp(lanHost)) {
                usbHost = lanHost
                usbPort = lanPort
                usbInterface = usbIfaces.first().name
            } else if (peer.id == "usb-reverse" && usbIfaces.isNotEmpty()) {
                usbInterface = usbIfaces.first().name
            }
        }

        val onSameLan = localWifiConnected && !lanHost.isNullOrBlank() && isSameLocalSubnet(lanHost)
        val matchedBle = resolveBleMacPeerForTarget(peer)
        val isBlePeer = matchedBle != null
        val blePsm = matchedBle?.port ?: 0
        val isMacTarget = lanMeta?.platform.equals("macOS", ignoreCase = true) ||
            peer.id == "usb-reverse" ||
            peer.name.contains("mac", ignoreCase = true)
        val bleRssi = when {
            isBlePeer -> matchedBle.rssi
            onSameLan && !isMacTarget -> peer.rssi
            else -> -127
        }
        val p2pCapable = isBlePeer || (!isMacTarget && hasWifiDirectPermission() && onSameLan)

        return PeerRouteSnapshot(
            peerId = peer.id,
            peerName = peer.name.substringBefore(" (PSM"),
            usbHost = usbHost,
            usbPort = usbPort,
            usbInterface = usbInterface,
            lanHost = lanHost,
            lanPort = lanPort,
            lanDiscoveredVia = lanDiscoveredVia,
            tlsFingerprint = tlsFp,
            p2pCapable = p2pCapable,
            blePsm = blePsm,
            bleRssi = bleRssi,
            mobileHotspotBlockingP2p = mobileHotspot,
            onSameLanSubnet = onSameLan,
            localWifiConnected = localWifiConnected,
            payloadBytes = payloadBytes,
            localSendPort = peer.routes?.localSendPort ?: 0,
            localSendHttps = peer.routes?.localSendHttps ?: false,
            localSendFingerprint = peer.routes?.localSendFingerprint,
            quickSharePort = peer.routes?.quickSharePort ?: 0
        )
    }

    suspend fun probeProtocols(
        peerId: String,
        payloadBytes: Long,
        forceRefresh: Boolean = false,
        hasFolderItem: Boolean = false,
        isTextOnlyPayload: Boolean = false
    ): List<ProtocolAvailability> = withContext(Dispatchers.IO) {
        val peer = _peers.value.firstOrNull { it.id == peerId }
            ?: discoveredPeersMap[peerId]
            ?: return@withContext emptyList()
        if (peer.protocolFamily != PeerProtocolFamily.GLIDEDROP) {
            val snapshot = buildRouteSnapshotForPeer(
                peer = peer,
                payloadBytes = payloadBytes,
                hasFolderItem = hasFolderItem,
                isTextOnlyPayload = isTextOnlyPayload
            )
            return@withContext protocolAvailabilityResolver.resolve(snapshot, forceRefresh = forceRefresh)
        }
        val reverseReachable = AndroidUsbTransport.isReverseUsbTunnelReachable(
            port = AndroidUsbTransport.USB_REVERSE_MTLS_PORT,
            timeoutMs = 150
        )
        if (reverseReachable) {
            probeUsbReversePeerIdentityIfNeeded(force = forceRefresh)
        } else if (cachedUsbReversePeer != null) {
            cachedUsbReversePeer = null
        }
        val usbIfaces = AndroidUsbTransport.detectLocalUsbInterfaces()
        val snapshot = buildRouteSnapshotForPeer(
            peer = peer,
            payloadBytes = payloadBytes,
            reverseReachableOverride = reverseReachable,
            usbInterfacesOverride = usbIfaces,
            hasFolderItem = hasFolderItem,
            isTextOnlyPayload = isTextOnlyPayload
        )
        protocolAvailabilityResolver.resolve(snapshot, forceRefresh = forceRefresh)
    }

    private fun recordLanRoute(
        remoteServiceId: String,
        name: String,
        platform: String,
        fp: String,
        host: String,
        port: Int,
        sourceTag: String
    ) {
        val peerId = "desktop-$remoteServiceId"
        val normFp = normalizeTlsFingerprint(fp)
        val existing = lanRoutesByPeerId[peerId]
        val via = when {
            existing == null -> sourceTag
            existing.discoveredVia.contains(sourceTag) -> existing.discoveredVia
            else -> "mDNS + UDP"
        }
        val meta = LanRouteMeta(
            id = peerId,
            name = name,
            platform = platform,
            fp = normFp,
            host = host,
            port = port,
            discoveredVia = via,
            lastSeenMs = System.currentTimeMillis()
        )
        lanRoutesByPeerId[peerId] = meta
        lanRoutesByFp[normFp] = meta
        val baseName = name.removeSuffix("($platform)").removeSuffix("(macOS)").trim().lowercase(Locale.US)
        if (baseName.isNotEmpty()) {
            lanRoutesByBaseName[baseName] = meta
        }
    }

    private fun refreshDefaultBleMacPeerNames(realName: String) {
        val cleanName = realName.trim()
        if (cleanName.isEmpty()) return
        for ((id, peer) in discoveredPeersMap) {
            if (!id.startsWith("ble-") && !id.startsWith("ping-")) continue
            val currentName = peer.name
            val isDefault = currentName.startsWith("MacBook Pro", ignoreCase = true) ||
                currentName.startsWith("Nearby Peer", ignoreCase = true)
            if (!isDefault) continue
            val psmIdx = currentName.indexOf(" (PSM")
            val updatedName = if (psmIdx >= 0) "$cleanName${currentName.substring(psmIdx)}" else cleanName
            if (updatedName != currentName) {
                discoveredPeersMap[id] = peer.copy(name = updatedName)
            }
        }
    }

    private fun handleLanMdnsPeerDiscovered(mdnsPeer: LanMdnsPeer) {
        val remoteServiceId = mdnsPeer.id.trim()
        if (remoteServiceId.isEmpty() || remoteServiceId == serviceId) return
        if (!isValidSha256Fingerprint(mdnsPeer.fp)) return
        val remoteIp = mdnsPeer.host.trim()
        val isUsbNcm = isUsbNcmPeerIp(remoteIp)
        if (!isUsbNcm && !isAllowedLanOrP2pPeerIp(remoteIp)) {
            return
        }
        val normFp = normalizeTlsFingerprint(mdnsPeer.fp)
        val pinnedServiceFp = if (desktopServicePinnedFps.size < 64 || desktopServicePinnedFps.containsKey(remoteServiceId)) {
            desktopServicePinnedFps.putIfAbsent(remoteServiceId, normFp)
        } else null
        if (pinnedServiceFp != null && !pinnedServiceFp.equals(normFp, ignoreCase = true)) {
            return
        }
        val peerId = "desktop-$remoteServiceId"
        val rawName = sanitizeUiText(mdnsPeer.name, 64, "Desktop Peer")
        val remotePlatform = sanitizeUiText(mdnsPeer.platform, 24, "")
        val isMacPlatform = remotePlatform.equals("macOS", ignoreCase = true) ||
            rawName.endsWith("(macOS)", ignoreCase = true)
        val cleanBaseName = rawName.removeSuffix("(macOS)").trim().ifEmpty { rawName }
        val remoteName = if (remotePlatform.isNotEmpty() && !rawName.contains("($remotePlatform)", ignoreCase = true)) {
            "$rawName ($remotePlatform)"
        } else {
            rawName
        }

        lanMdnsPeersById[peerId] = mdnsPeer
        recordLanRoute(remoteServiceId, remoteName, remotePlatform.ifEmpty { if (isMacPlatform) "macOS" else "Desktop" }, normFp, remoteIp, mdnsPeer.port, "mDNS")

        if (desktopPeerTlsFingerprints.size < 64 || desktopPeerTlsFingerprints.containsKey(peerId)) {
            desktopPeerTlsFingerprints[peerId] = normFp
        }
        if (desktopPeerTlsFingerprints.size < 64 || desktopPeerTlsFingerprints.containsKey(remoteIp)) {
            desktopPeerTlsFingerprints[remoteIp] = normFp
        }
        val nowMs = System.currentTimeMillis()
        if (desktopPeerLastSeenByIp.size < 64 || desktopPeerLastSeenByIp.containsKey(remoteIp)) {
            desktopPeerLastSeenByIp[remoteIp] = nowMs
        }
        if (knownDesktopPeerIps.size < 64 || knownDesktopPeerIps.containsKey(remoteIp)) {
            knownDesktopPeerIps[remoteIp] = nowMs
        }

        val hasLiveBleMacPeer = discoveredPeersMap.values.any { p ->
            (p.id.startsWith("ble-") || p.id.startsWith("ping-")) &&
                (nowMs - p.lastSeenMs) <= PEER_TTL_MS
        }
        if (isMacPlatform && cleanBaseName.isNotBlank() &&
            !cleanBaseName.equals("MacBook Pro", ignoreCase = true) &&
            !cleanBaseName.equals("Nearby Peer", ignoreCase = true) &&
            learnedMacName.isNullOrBlank()
        ) {
            learnedMacName = cleanBaseName
        }
        if (isMacPlatform) {
            learnedMacName?.takeIf {
                it.isNotBlank() &&
                    !it.equals("MacBook Pro", ignoreCase = true) &&
                    !it.equals("Nearby Peer", ignoreCase = true)
            }?.let { refreshDefaultBleMacPeerNames(it) }
        }
        if (shouldSuppressLanPeerForLiveBle(isMacPlatform, hasLiveBleMacPeer)) {
            discoveredPeersMap.remove(peerId)
            syncDiscoveredPeersFlow()
            return
        }
        if (discoveredPeersMap.size < 32 || discoveredPeersMap.containsKey(peerId)) {
            val isNew = !discoveredPeersMap.containsKey(peerId)
            discoveredPeersMap[peerId] = GlideDropPeer(
                id = peerId,
                name = remoteName,
                host = remoteIp,
                port = mdnsPeer.port,
                rssi = -44,
                transport = if (isMacPlatform) "Same Wi-Fi • mDNS" else "5GHz P2P • mDNS",
                lastSeenMs = nowMs
            )
            syncDiscoveredPeersFlow()
            if (isNew) {
                log("mDNS discovered peer: $remoteName at $remoteIp:${mdnsPeer.port}")
            }
        }
    }

    private fun handleLanMdnsPeerLost(rawPeerId: String) {
        val peerId = if (rawPeerId.startsWith("desktop-")) rawPeerId else "desktop-$rawPeerId"
        lanMdnsPeersById.remove(peerId)
        val removedRoute = lanRoutesByPeerId[peerId]
        if (removedRoute != null && removedRoute.discoveredVia == "mDNS") {
            lanRoutesByPeerId.remove(peerId)
            lanRoutesByFp.remove(removedRoute.fp)
        }
        syncDiscoveredPeersFlow()
    }

    private fun startUsbLoopbackAcceptor() {
        usbLoopbackAcceptor?.stop()
        val acceptor = LoopbackUsbMtlsAcceptor(
            port = AndroidUsbTransport.USB_LOOPBACK_MTLS_PORT,
            logger = { log(it) },
            onClientAccepted = { rawClient ->
                if (!_running.value) {
                    runCatching { rawClient.close() }
                    return@LoopbackUsbMtlsAcceptor
                }
                if (activeHttpsConnections.get() >= 8) {
                    runCatching { rawClient.close() }
                    return@LoopbackUsbMtlsAcceptor
                }
                activeHttpsConnections.incrementAndGet()
                try {
                    runBlocking(Dispatchers.IO) {
                        handleReceiverConnection(rawClient, isUsbLoopback = true)
                    }
                } finally {
                    activeHttpsConnections.decrementAndGet()
                }
            }
        )
        if (acceptor.start()) {
            usbLoopbackAcceptor = acceptor
        }
    }

    private fun startLanMdnsDiscovery() {
        runCatching { lanMdnsDiscovery?.close() }
        val mdns = LanMdnsDiscovery(
            context = context,
            localServiceId = serviceId,
            logger = { log(it) },
            listener = object : LanMdnsDiscovery.Listener {
                override fun onPeerDiscovered(peer: LanMdnsPeer) {
                    handleLanMdnsPeerDiscovered(peer)
                }

                override fun onPeerLost(peerId: String, instanceName: String) {
                    handleLanMdnsPeerLost(peerId)
                }

                override fun onLocalSendPeerDiscovered(peer: LocalSendPeer) {
                    handleLocalSendPeerDiscovered(peer, fromMdns = true)
                }

                override fun onLocalSendPeerLost(peerKey: String, instanceName: String) {
                    handleLocalSendMdnsPeerLost(peerKey)
                }

                override fun onQuickSharePeerDiscovered(peer: QuickShareMdnsPeer) {
                    handleQuickSharePeerDiscovered(peer)
                }

                override fun onQuickSharePeerLost(peerKey: String, instanceName: String) {
                    handleQuickSharePeerLost(peerKey)
                }
            }
        )
        lanMdnsDiscovery = mdns
        mdns.startDiscovery(
            includeLocalSend = localSendInteropEnabled,
            includeQuickShare = quickShareInteropEnabled
        )
        val port = actualHttpsPort
        val fp = getLocalTlsFingerprint()
        if (port in 1..65535 && isValidSha256Fingerprint(fp)) {
            mdns.startAdvertising(
                deviceName = deviceName,
                port = port,
                tlsFingerprint = fp,
                platform = "Android"
            )
        }
    }

    private fun isValidLanInteropHost(host: String): Boolean {
        val clean = host.trim()
        if (clean.isEmpty()) return false
        val subnets = activeP2pSubnets()
        val (_, localSubnets) = refreshLocalNetCacheIfNeeded()
        val onSame = isSameLocalSubnet(clean) || isAddressInActiveP2pSubnet(clean)
        return isValidLanInteropHost(
            host = clean,
            localInterfaceIps = collectLocalInterfaceIpv4s(),
            activeP2pSubnets = subnets,
            onSameSubnet = onSame,
            localSubnets = localSubnets
        )
    }

    private fun handleLocalSendPeerDiscovered(peer: LocalSendPeer, fromMdns: Boolean) {
        if (!localSendInteropEnabled || !_running.value) return
        val cleanHost = peer.host.trim()
        if (!isValidLanInteropHost(cleanHost) || peer.port !in 1..65535) return
        val selfFp = localSendEngine?.currentDeviceInfo()?.fingerprint
        if (!selfFp.isNullOrBlank() && selfFp.equals(peer.fingerprint, ignoreCase = true)) return

        val normalized = peer.copy(host = cleanHost)
        val peerId = buildLocalSendPeerId(normalized)
        val normKey = GlideDropProtocolCore.normalizeTlsFingerprint(normalized.fingerprint)
            .ifEmpty { "${normalized.host}:${normalized.port}" }
        val isNew = !localSendMdnsPeersById.containsKey(peerId) &&
            !localSendMulticastPeersById.containsKey(peerId)
        if (fromMdns) {
            if (localSendMdnsPeersById.size < 48 || localSendMdnsPeersById.containsKey(peerId)) {
                localSendMdnsPeersById[peerId] = normalized
                localSendMdnsKeyToPeerId[normKey] = peerId
            }
        } else {
            if (localSendMulticastPeersById.size < 48 || localSendMulticastPeersById.containsKey(peerId)) {
                localSendMulticastPeersById[peerId] = normalized
            }
        }
        val effective = localSendMdnsPeersById[peerId] ?: normalized
        syncDiscoveredPeersFlow()
        if (isNew) {
            log("LocalSend discovered peer: ${effective.alias} at $cleanHost:${effective.port} (${effective.protocol.wireValue})")
        }
    }

    private fun handleLocalSendMdnsPeerLost(peerKey: String) {
        val peerId = localSendMdnsKeyToPeerId.remove(peerKey) ?: "localsend-$peerKey"
        localSendMdnsPeersById.remove(peerId)
        discoveredPeersMap.remove(peerId)
        syncDiscoveredPeersFlow()
    }

    private fun handleLocalSendMulticastPeerLost(fingerprint: String, peer: LocalSendPeer?) {
        val normKey = GlideDropProtocolCore.normalizeTlsFingerprint(fingerprint)
            .ifEmpty { peer?.let { "${it.host}:${it.port}" }.orEmpty() }
        if (normKey.isEmpty()) return
        val peerId = "localsend-$normKey"
        localSendMulticastPeersById.remove(peerId)
        discoveredPeersMap.remove(peerId)
        syncDiscoveredPeersFlow()
    }

    private fun handleQuickSharePeerDiscovered(peer: QuickShareMdnsPeer) {
        if (!quickShareInteropEnabled || !_running.value || !peer.visible) return
        val cleanHost = peer.host.trim()
        if (!isValidLanInteropHost(cleanHost) || peer.port !in 1..65535) return
        val selfEp = quickShareServer?.endpointId
        if (!selfEp.isNullOrEmpty() && peer.endpointId == selfEp) return

        val normalized = peer.copy(host = cleanHost)
        val isNew = !quickShareMdnsPeersById.containsKey(normalized.id)
        if (quickShareMdnsPeersById.size < 48 || !isNew) {
            quickShareMdnsPeersById[normalized.id] = normalized
            quickShareMdnsKeyToPeerId[normalized.id] = normalized.id
            syncDiscoveredPeersFlow()
            if (isNew) {
                log("Quick Share discovered peer: ${normalized.name} at $cleanHost:${normalized.port}")
            }
        }
    }

    private fun handleQuickSharePeerLost(peerKey: String) {
        val peerId = quickShareMdnsKeyToPeerId.remove(peerKey) ?: peerKey
        quickShareMdnsPeersById.remove(peerId)
        discoveredPeersMap.remove(peerId)
        syncDiscoveredPeersFlow()
    }

    private fun startLocalSendInterop() {
        synchronized(interopLifecycleLock) {
            if (!localSendInteropEnabled || !_running.value) return
            runCatching { localSendEngine?.stop() }
            localSendEngine = null
            localSendSessionItems.clear()

            val engine = LocalSendEngine(
                listener = object : LocalSendListener {
                    override fun onPeerDiscovered(peer: LocalSendPeer) {
                        handleLocalSendPeerDiscovered(peer, fromMdns = false)
                    }

                    override fun onPeerUpdated(peer: LocalSendPeer) {
                        handleLocalSendPeerDiscovered(peer, fromMdns = false)
                    }

                    override fun onPeerLost(fingerprint: String, peer: LocalSendPeer?) {
                        handleLocalSendMulticastPeerLost(fingerprint, peer)
                    }

                    override fun onIncomingRequest(request: LocalSendIncomingRequest): LocalSendIncomingDecision {
                        if (!_running.value || !localSendInteropEnabled) return LocalSendIncomingDecision.Decline
                        if (autoAccept) return LocalSendIncomingDecision.Accept()
                        if (isTransferInProgress || askPromptMutex.isLocked) return LocalSendIncomingDecision.Busy

                        val safeSender = sanitizeUiText(request.sender.alias, 64, "LocalSend Peer")
                        val fileNames = request.files.map { sanitizeUiText(it.fileName, 120, "file") }
                        val summary = when {
                            request.isTextOnly -> request.files.firstOrNull()?.preview?.take(140)
                                ?: "Shared text message"
                            fileNames.size == 1 -> fileNames.first()
                            else -> "${fileNames.size} files (${formatBytes(request.totalBytes)})"
                        }
                        val accepted = runBlocking {
                            requestUserConsent(
                                senderName = safeSender,
                                summary = summary,
                                notifTitle = "LocalSend from $safeSender",
                                fileNames = fileNames,
                                totalBytes = request.totalBytes,
                                verificationCode = null,
                                detailHint = "LocalSend over Wi-Fi",
                                isQuickShare = false
                            )
                        }
                        return if (accepted) LocalSendIncomingDecision.Accept() else LocalSendIncomingDecision.Decline
                    }

                    override fun onTransferProgress(progress: LocalSendProgress) {
                        if (transferMutex.isLocked) return
                        val total = progress.sessionTotalBytes.coerceAtLeast(1L)
                        val done = progress.sessionBytesTransferred.coerceIn(0L, total)
                        val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
                        _transferProgress.value = TransferProgress(
                            label = sanitizeProgressLabel(progress.fileName),
                            percent = pct,
                            doneBytes = done,
                            totalBytes = total,
                            fileCount = progress.totalFiles.coerceAtLeast(1),
                            isSending = false,
                            isConnecting = false,
                            phase = "Receiving via LocalSend (${progress.filesCompleted}/${progress.totalFiles})",
                            peerName = "LocalSend"
                        )
                    }

                    override fun onFileReceived(received: LocalSendReceivedFile) {
                        val safeSender = "LocalSend"
                        val textBody = received.textContent?.trim()?.takeIf { it.isNotEmpty() }
                        val safeUrl = textBody?.let { UriSecurity.parseSafeWebUri(it)?.toString() }
                        if (safeUrl != null) {
                            runCatching { received.savedFile.delete() }
                            val rec = ReceivedItem(
                                title = sanitizeUiText("Shared Link via LocalSend", maxLen = 120, fallback = "Shared Link"),
                                pathOrUrl = safeUrl,
                                isUrl = true,
                                sizeBytes = safeUrl.length.toLong(),
                                isOutgoing = false,
                                peerName = safeSender,
                                textContent = safeUrl
                            )
                            recordHistoryItem(rec)
                            onItemReceived?.invoke(rec)
                            localSendSessionItems.computeIfAbsent(received.sessionId) {
                                Collections.synchronizedList(ArrayList())
                            }.add(rec)
                            log("LocalSend received link: $safeUrl")
                            return
                        }
                        runCatching {
                            publishInteropFileToDownloads(
                                sourceFile = received.savedFile,
                                fileName = received.originalFileName,
                                sender = safeSender,
                                textContent = textBody
                            )
                        }.onSuccess { rec ->
                            recordHistoryItem(rec)
                            onItemReceived?.invoke(rec)
                            localSendSessionItems.computeIfAbsent(received.sessionId) {
                                Collections.synchronizedList(ArrayList())
                            }.add(rec)
                            log("LocalSend saved ${rec.title} to Downloads/GlideDrop")
                        }.onFailure { err ->
                            runCatching { received.savedFile.delete() }
                            log("LocalSend MediaStore publish failed: ${err.message}")
                        }
                    }

                    override fun onTextReceived(
                        sessionId: String,
                        sender: LocalSendDeviceInfo,
                        text: String,
                        savedFile: File?
                    ) {
                        // File-backed texts are already published in onFileReceived().
                        if (savedFile != null) return
                        val safeSender = sanitizeUiText(sender.alias, 64, "LocalSend")
                        val trimmed = text.trim()
                        if (trimmed.isEmpty()) return
                        val safeUrl = UriSecurity.parseSafeWebUri(trimmed)?.toString()
                        val rec = if (safeUrl != null) {
                            ReceivedItem(
                                title = sanitizeUiText("Shared Link from $safeSender", maxLen = 120, fallback = "Shared Link"),
                                pathOrUrl = safeUrl,
                                isUrl = true,
                                sizeBytes = safeUrl.length.toLong(),
                                isOutgoing = false,
                                peerName = safeSender,
                                textContent = safeUrl
                            )
                        } else {
                            val bytes = trimmed.toByteArray(StandardCharsets.UTF_8)
                            val stamp = java.text.SimpleDateFormat("HHmmss", Locale.US).format(Date())
                            runCatching {
                                publishInteropBytesToDownloads(
                                    bytes = bytes,
                                    fileName = "LocalSend-$stamp.txt",
                                    sender = safeSender,
                                    textContent = trimmed
                                )
                            }.getOrElse {
                                return
                            }
                        }
                        recordHistoryItem(rec)
                        onItemReceived?.invoke(rec)
                        localSendSessionItems.computeIfAbsent(sessionId) {
                            Collections.synchronizedList(ArrayList())
                        }.add(rec)
                    }

                    override fun onSessionCompleted(sessionId: String, files: List<LocalSendReceivedFile>) {
                        if (!transferMutex.isLocked) clearProgressNotification()
                        val relayed = localSendSessionItems.remove(sessionId)?.toList().orEmpty()
                        if (relayed.isNotEmpty()) {
                            maybeAutoRelayInteropItemsToPinned(relayed, "LocalSend")
                        }
                    }

                    override fun onSessionCancelled(sessionId: String) {
                        localSendSessionItems.remove(sessionId)
                        if (!transferMutex.isLocked) clearProgressNotification()
                    }
                },
                onLog = { msg -> log(msg) },
                stateDir = context.filesDir
            )

            val devInfo = runCatching {
                engine.start(
                    LocalSendServerConfig(
                        alias = deviceName,
                        deviceModel = deviceModel,
                        deviceType = LocalSendDeviceType.MOBILE,
                        preferredPort = LocalSendConstants.DEFAULT_PORT,
                        allowEphemeralFallback = true,
                        useHttps = true,
                        downloadsDir = interopInboxDir,
                        requiredPin = incomingLocalSendPin.takeIf { it.isNotEmpty() },
                        enableMulticast = true
                    )
                )
            }.onFailure { err ->
                log("LocalSend server failed to start: ${err.message}")
            }.getOrNull() ?: return

            localSendEngine = engine
            lanMdnsDiscovery?.let { mdns ->
                mdns.startLocalSendDiscovery()
                mdns.startLocalSendAdvertising(devInfo)
            }
            engine.announceMulticast(announce = true)
        }
    }

    private fun stopLocalSendInterop() {
        synchronized(interopLifecycleLock) {
            runCatching { localSendEngine?.stop() }
            localSendEngine = null
            localSendSessionItems.clear()
            lanMdnsDiscovery?.stopLocalSendAdvertising()
            lanMdnsDiscovery?.stopLocalSendDiscovery()
            localSendMdnsPeersById.clear()
            localSendMulticastPeersById.clear()
            localSendMdnsKeyToPeerId.clear()
            val removed = discoveredPeersMap.keys.filter { it.startsWith("localsend-") }
            for (k in removed) discoveredPeersMap.remove(k)
            syncDiscoveredPeersFlow()
        }
    }

    private fun startQuickShareInterop() {
        synchronized(interopLifecycleLock) {
            if (!quickShareInteropEnabled || !_running.value) return
            runCatching { quickShareServer?.close() }
            quickShareServer = null

            val server = runCatching {
                QuickShareEngine.QuickShareServer(
                    deviceName = deviceName,
                    downloadsDir = interopInboxDir,
                    requestedPort = QuickShareEngine.DEFAULT_PORT,
                    allowEphemeralFallback = true,
                    osType = QuickShareWireProto.OsType.ANDROID,
                    listener = object : QuickShareEngine.ServerListener {
                        override fun onIncomingOffer(offer: QuickShareEngine.IncomingTransferOffer): Boolean {
                            if (!_running.value || !quickShareInteropEnabled) return false
                            if (autoAccept) return true
                            if (isTransferInProgress || askPromptMutex.isLocked) return false

                            val safeSender = sanitizeUiText(offer.peerName, 64, "Quick Share")
                            val names = offer.files.map { it.sanitizedFileName } + offer.texts.map { it.title }
                            val summary = when {
                                names.size == 1 -> names.first()
                                offer.files.isNotEmpty() -> "${offer.files.size} file(s) (${formatBytes(offer.totalBytes)})"
                                else -> "${offer.texts.size} text item(s)"
                            }
                            return runBlocking {
                                requestUserConsent(
                                    senderName = safeSender,
                                    summary = summary,
                                    notifTitle = "Quick Share from $safeSender (PIN ${offer.pinCode})",
                                    fileNames = names,
                                    totalBytes = offer.totalBytes,
                                    verificationCode = offer.pinCode,
                                    detailHint = "Quick Share over Wi-Fi LAN · ${offer.files.size + offer.texts.size} item(s)",
                                    isQuickShare = true
                                )
                            }
                        }

                        override fun onProgress(sessionId: String, progress: QuickShareEngine.TransferProgress) {
                            if (transferMutex.isLocked) return
                            val total = progress.totalBytes.coerceAtLeast(1L)
                            val done = progress.bytesTransferred.coerceIn(0L, total)
                            val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
                            _transferProgress.value = TransferProgress(
                                label = sanitizeProgressLabel(progress.currentItemName),
                                percent = pct,
                                doneBytes = done,
                                totalBytes = total,
                                fileCount = 1,
                                isSending = false,
                                isConnecting = false,
                                phase = "Receiving via Quick Share",
                                peerName = "Quick Share"
                            )
                        }

                        override fun onSessionCompleted(result: QuickShareEngine.ServerSessionResult) {
                            if (!transferMutex.isLocked) clearProgressNotification()
                            val safeSender = sanitizeUiText(result.peerName, 64, "Quick Share")
                            try {
                                if (result.status != QuickShareEngine.TransferStatus.COMPLETED) {
                                    log("Quick Share session ${result.sessionId} ended (${result.status}): ${result.errorMessage.orEmpty()}")
                                    return
                                }
                                val batch = ArrayList<ReceivedItem>(result.receivedFiles.size + result.receivedTexts.size)
                                for (rf in result.receivedFiles) {
                                    runCatching {
                                        publishInteropFileToDownloads(
                                            sourceFile = rf.savedFile,
                                            fileName = rf.originalName,
                                            sender = safeSender
                                        )
                                    }.onSuccess { rec ->
                                        batch.add(rec)
                                    }.onFailure { err ->
                                        log("Quick Share MediaStore publish failed for ${rf.originalName}: ${err.message}")
                                    }
                                }
                                for (rt in result.receivedTexts) {
                                    val trimmed = rt.text.trim()
                                    if (trimmed.isEmpty()) continue
                                    val safeUrl = UriSecurity.parseSafeWebUri(trimmed)?.toString()
                                    if (safeUrl != null) {
                                        batch.add(
                                            ReceivedItem(
                                                title = sanitizeUiText("Shared Link from $safeSender", maxLen = 120, fallback = "Shared Link"),
                                                pathOrUrl = safeUrl,
                                                isUrl = true,
                                                sizeBytes = safeUrl.length.toLong(),
                                                isOutgoing = false,
                                                peerName = safeSender,
                                                textContent = safeUrl
                                            )
                                        )
                                    } else {
                                        val stamp = java.text.SimpleDateFormat("HHmmss", Locale.US).format(Date())
                                        val txtName = GlideDropCodec.safeFileName("${rt.title.ifBlank { "QuickShare-$stamp" }}.txt")
                                        runCatching {
                                            publishInteropBytesToDownloads(
                                                bytes = trimmed.toByteArray(StandardCharsets.UTF_8),
                                                fileName = txtName,
                                                sender = safeSender,
                                                textContent = trimmed
                                            )
                                        }.onSuccess { rec ->
                                            batch.add(rec)
                                        }
                                    }
                                }
                                if (batch.isNotEmpty()) {
                                    recordHistoryItems(batch)
                                    for (rec in batch) {
                                        onItemReceived?.invoke(rec)
                                    }
                                    log("Quick Share saved ${batch.size} item(s) to Downloads/GlideDrop from $safeSender")
                                    maybeAutoRelayInteropItemsToPinned(batch, "Quick Share")
                                }
                            } finally {
                                for (rf in result.receivedFiles) {
                                    runCatching { rf.savedFile.delete() }
                                }
                            }
                        }
                    }
                )
            }.onFailure { err ->
                log("Quick Share server failed to start: ${err.message}")
            }.getOrNull() ?: return

            quickShareServer = server
            nearbyQuickShareController.startRfcommServer { conn ->
                server.acceptExternalConnection(conn)
            }
            lanMdnsDiscovery?.let { mdns ->
                mdns.startQuickShareDiscovery()
                mdns.startQuickShareAdvertising(
                    endpointId = server.endpointId,
                    deviceName = deviceName,
                    port = server.boundPort,
                    deviceType = QuickShareMdns.DeviceType.PHONE
                )
            }
            log("Quick Share LAN listening on port ${server.boundPort} (endpoint ${server.endpointId})")
        }
    }

    private fun stopQuickShareInterop() {
        synchronized(interopLifecycleLock) {
            nearbyQuickShareController.stopRfcommServer()
            nearbyQuickShareController.clearDiscoveredPeers()
            quickShareBlePeersById.clear()
            runCatching { quickShareServer?.close() }
            quickShareServer = null
            lanMdnsDiscovery?.stopQuickShareAdvertising()
            lanMdnsDiscovery?.stopQuickShareDiscovery()
            quickShareMdnsPeersById.clear()
            quickShareMdnsKeyToPeerId.clear()
            val removed = discoveredPeersMap.keys.filter { it.startsWith("quickshare-") }
            for (k in removed) discoveredPeersMap.remove(k)
            syncDiscoveredPeersFlow()
        }
    }

    private fun maybeAutoRelayInteropItemsToPinned(items: List<ReceivedItem>, sourceLabel: String) {
        if (!autoRelayToPinnedEnabled || !_running.value || items.isEmpty()) return
        val targetPeer = resolvePinnedRelayTargetPeer(_peers.value, pinnedPeerId)
            ?: resolvePinnedRelayTargetPeer(discoveredPeersMap.values, pinnedPeerId)
            ?: return
        val specs = ArrayList<OutgoingUriSpec>()
        val texts = ArrayList<String>()
        for (item in items) {
            val txt = item.textContent?.trim()?.takeIf { it.isNotEmpty() }
            if (item.isUrl) {
                if (UriSecurity.isSafeWebUrl(item.pathOrUrl)) {
                    texts.add(item.pathOrUrl)
                }
            } else if (txt != null) {
                texts.add(txt)
            } else if (item.pathOrUrl.isNotBlank()) {
                val uri = runCatching { Uri.parse(item.pathOrUrl) }.getOrNull()
                if (uri != null && UriSecurity.isSafeShareUri(context, uri)) {
                    specs.add(OutgoingUriSpec(uri = uri))
                }
            }
        }
        if (specs.isEmpty() && texts.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            if (!autoRelayToPinnedEnabled || !_running.value) return@launch
            var relayedOk = true
            if (specs.isNotEmpty()) {
                relayedOk = sendSpecsToPeer(targetPeer, specs)
            }
            if (relayedOk && texts.isNotEmpty()) {
                for (t in texts) {
                    if (!sendTextSnippetToPeer(targetPeer, t)) {
                        relayedOk = false
                    }
                }
            }
            if (relayedOk) {
                log("Auto-relayed ${items.size} $sourceLabel item(s) to ${targetPeer.name}")
            } else {
                log("Auto-relay of $sourceLabel item(s) to ${targetPeer.name} failed: ${lastTransferError.orEmpty()}")
            }
        }
    }

    private fun publishInteropFileToDownloads(
        sourceFile: File,
        fileName: String,
        sender: String,
        textContent: String? = null
    ): ReceivedItem {
        val fileSize = sourceFile.length().coerceAtLeast(0L)
        return try {
            publishInteropStreamToDownloads(fileSize, fileName, sender, textContent) { outStream ->
                sourceFile.inputStream().use { inStream ->
                    val buf = ByteArray(262_144)
                    while (true) {
                        val n = inStream.read(buf)
                        if (n < 0) break
                        outStream.write(buf, 0, n)
                    }
                }
            }
        } finally {
            runCatching { sourceFile.delete() }
        }
    }

    private fun publishInteropBytesToDownloads(
        bytes: ByteArray,
        fileName: String,
        sender: String,
        textContent: String? = null
    ): ReceivedItem {
        return publishInteropStreamToDownloads(bytes.size.toLong(), fileName, sender, textContent) { outStream ->
            outStream.write(bytes)
        }
    }

    private fun publishInteropStreamToDownloads(
        sizeBytes: Long,
        fileName: String,
        sender: String,
        textContent: String? = null,
        writeBody: (OutputStream) -> Unit
    ): ReceivedItem {
        val resolver = context.contentResolver
        val leafName = GlideDropCodec.safeFileName(fileName)
        val ext = leafName.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        } else {
            "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, leafName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create Downloads item for $leafName")
        try {
            val rawOut = resolver.openOutputStream(uri, "w")
                ?: throw IOException("Cannot open Downloads item for $leafName")
            rawOut.use { outStream ->
                writeBody(outStream)
                outStream.flush()
            }
            val updated = resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null,
                null
            )
            if (updated != 1) throw IOException("Cannot publish Downloads item $leafName")
            return ReceivedItem(
                title = leafName,
                pathOrUrl = uri.toString(),
                isUrl = false,
                sizeBytes = sizeBytes,
                isOutgoing = false,
                peerName = sender,
                textContent = textContent
            )
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun buildUsbLoopbackTofuSslContext(capturedFpRef: AtomicReference<String?>): SSLContext {
        val kms = buildIdentityKeyManagers()
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client auth not supported")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("Missing USB peer certificate")
                leaf.checkValidity()
                val fp = normalizeTlsFingerprint(bytesToHex(MessageDigest.getInstance("SHA-256").digest(leaf.encoded)))
                val pinned = usbPinnedLoopbackFps["usb-reverse"]
                if (pinned != null && !pinned.equals(fp, ignoreCase = true)) {
                    throw CertificateException("USB loopback peer certificate changed ($fp != $pinned)")
                }
                capturedFpRef.set(fp)
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply {
            init(kms, arrayOf<TrustManager>(tm), random)
        }
    }

    private fun probeUsbReversePeerIdentityIfNeeded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastUsbReverseProbeMs) < 5_000L && cachedUsbReversePeer != null) {
            return
        }
        if (!usbReverseProbing.compareAndSet(false, true)) return
        try {
            lastUsbReverseProbeMs = now
            val capturedFp = AtomicReference<String?>(null)
            val sslCtx = buildUsbLoopbackTofuSslContext(capturedFp)
            val rawSock = Socket()
            try {
                rawSock.tcpNoDelay = true
                rawSock.soTimeout = 1_500
                rawSock.connect(
                    InetSocketAddress(AndroidUsbTransport.loopbackInetAddress(), AndroidUsbTransport.USB_REVERSE_MTLS_PORT),
                    250
                )
                val tls = sslCtx.socketFactory.createSocket(
                    rawSock,
                    "127.0.0.1",
                    AndroidUsbTransport.USB_REVERSE_MTLS_PORT,
                    true
                ) as SSLSocket
                tls.use { sock ->
                    GlideDropProtocolCore.configureHighThroughputTls(sock)
                    sock.startHandshake()
                    val fp = capturedFp.get()?.takeIf { isValidSha256Fingerprint(it) } ?: return
                    val discBytes = GlideDropCodec.encodeBplist(mapOf("SenderComputerName" to deviceName))
                    val out = BufferedOutputStream(sock.outputStream, 4096)
                    val inp = BufferedInputStream(sock.inputStream, 8192)
                    val hdr = "POST /Discover HTTP/1.1\r\nHost: 127.0.0.1:${AndroidUsbTransport.USB_REVERSE_MTLS_PORT}\r\nContent-Type: application/octet-stream\r\nContent-Length: ${discBytes.size}\r\nConnection: close\r\n\r\n"
                    out.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                    out.write(discBytes)
                    out.flush()
                    val (status, headers) = readHttpResponseHead(inp)
                    val body = readHttpBodyBytesBounded(inp, headers, MAX_HTTP_META_BODY_BYTES)
                    if (!status.contains("200")) {
                        log("USB reverse /Discover rejected ($status)")
                        return
                    }
                    val dict = runCatching { GlideDropCodec.decodeBplistDict(body) }.getOrDefault(emptyMap())
                    val remoteName = sanitizeUiText(dict["ReceiverComputerName"] as? String, 64, "USB Host")
                    val remoteModel = sanitizeUiText(dict["ReceiverModelName"] as? String, 24, "Desktop")
                    usbPinnedLoopbackFps["usb-reverse"] = fp
                    cachedUsbReversePeer = UsbReversePeerInfo(
                        name = remoteName,
                        platform = remoteModel,
                        fp = fp,
                        lastSeenMs = System.currentTimeMillis()
                    )
                    val hasMatchingPeer = hasOtherMatchingPeerForUsbReverse(
                        discoveredPeers = discoveredPeersMap.values,
                        peerFingerprints = desktopPeerTlsFingerprints,
                        lanRoutePeerIdForFp = lanRoutesByFp[fp]?.id,
                        fp = fp,
                        remoteModel = remoteModel
                    )
                    if (!hasMatchingPeer) {
                        val display = if (remoteModel.isNotBlank() && !remoteName.contains(remoteModel, ignoreCase = true)) {
                            "$remoteName ($remoteModel)"
                        } else {
                            remoteName
                        }
                        desktopPeerTlsFingerprints["usb-reverse"] = fp
                        discoveredPeersMap["usb-reverse"] = GlideDropPeer(
                            id = "usb-reverse",
                            name = display,
                            host = "127.0.0.1",
                            port = AndroidUsbTransport.USB_REVERSE_MTLS_PORT,
                            rssi = -30,
                            transport = "USB Cable • ADB mTLS",
                            lastSeenMs = System.currentTimeMillis()
                        )
                        syncDiscoveredPeersFlow()
                    } else {
                        discoveredPeersMap.remove("usb-reverse")
                        syncDiscoveredPeersFlow()
                    }
                }
            } finally {
                runCatching { rawSock.close() }
            }
        } catch (t: Throwable) {
            val reason = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            log("USB reverse peer probe failed: $reason")
        } finally {
            usbReverseProbing.set(false)
        }
    }

    private val incomingSessionTokensLock = Any()
    private val incomingSessionTokens = LinkedHashMap<String, IncomingSessionTokenState>()
    private val p2pStateLock = Any()
    private val gattPsmResolveInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var lastExplicitBleMacAdvAtMs: Long = 0L
    @Volatile
    private var lastGattProbeAtMs: Long = 0L
    private var wifiTeardownJob: Job? = null
    private val wifiGroupGeneration = AtomicLong(0L)
    private val wifiGroupStarting = AtomicBoolean(false)
    @Volatile
    private var incomingWifiHandshakePending = false
    @Volatile
    private var trackedP2pNetwork: Network? = null
    @Volatile
    private var trackedStaWifiNetwork: Network? = null
    @Volatile
    private var trackedStaWifiFrequencyMhz: Int = 0
    private var p2pNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var lastMacPeerAddr: String = ""

    private fun clearLastMacSessionState() {
        lastMacP2pIp = ""
        lastMacP2pPort = 0
        lastMacUdpKeepalivePort = 0
        lastMacTlsFingerprint = ""
        lastMacSessionToken = ""
        lastMacPeerAddr = ""
    }

    private fun registerIncomingSessionToken(
        token: String,
        preApprovedTransfer: Boolean = false,
        peerTlsFingerprint: String? = null
    ) {
        val clean = token.trim().lowercase(java.util.Locale.US)
        if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' }) return
        val cleanFp = peerTlsFingerprint?.takeIf { isValidSha256Fingerprint(it) }?.let { normalizeTlsFingerprint(it) }
        val now = System.currentTimeMillis()
        synchronized(incomingSessionTokensLock) {
            val it = incomingSessionTokens.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.expiresAtMs <= now) it.remove()
            }
            val existing = incomingSessionTokens.remove(clean)
            incomingSessionTokens[clean] = IncomingSessionTokenState(
                expiresAtMs = now + INCOMING_SESSION_TOKEN_TTL_MS,
                preApprovedTransfer = preApprovedTransfer || (existing?.preApprovedTransfer == true),
                peerTlsFingerprint = cleanFp ?: existing?.peerTlsFingerprint
            )
            while (incomingSessionTokens.size > MAX_INCOMING_SESSION_TOKENS) {
                val eldest = incomingSessionTokens.keys.firstOrNull() ?: break
                incomingSessionTokens.remove(eldest)
            }
        }
    }

    private fun isValidIncomingSessionToken(
        presented: String?,
        verifiedClientTlsFingerprint: String? = null
    ): Boolean {
        val snapshot: Map<String, IncomingSessionTokenState> = synchronized(incomingSessionTokensLock) {
            val now = System.currentTimeMillis()
            val it = incomingSessionTokens.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.expiresAtMs <= now) it.remove()
            }
            incomingSessionTokens.toMap()
        }
        return isValidSessionBearerTokenState(presented, snapshot, verifiedClientTlsFingerprint)
    }

    private fun consumePreApprovedIncomingSessionToken(
        presented: String?,
        verifiedClientTlsFingerprint: String? = null
    ): Boolean {
        val trusted = trustedPeerFingerprints()
        synchronized(incomingSessionTokensLock) {
            val now = System.currentTimeMillis()
            val it = incomingSessionTokens.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.expiresAtMs <= now) it.remove()
            }
            return isOrConsumePreApprovedSessionBearerToken(
                presented = presented,
                activeTokens = incomingSessionTokens,
                trustedPeerFingerprints = trusted,
                nowMs = now,
                verifiedClientTlsFingerprint = verifiedClientTlsFingerprint
            )
        }
    }

    private fun clearIncomingSessionTokens() {
        synchronized(incomingSessionTokensLock) {
            incomingSessionTokens.clear()
        }
    }

    internal fun activeP2pSubnets(): List<Pair<ByteArray, Int>> {
        val list = ArrayList<Pair<ByteArray, Int>>(4)
        val seen = HashSet<String>()
        fun addCidr(cidr: String?) {
            if (cidr.isNullOrBlank()) return
            val parsed = parseCidr(cidr) ?: return
            val key = "${parsed.first.joinToString(".") { (it.toInt() and 0xFF).toString() }}/${parsed.second}"
            if (seen.add(key)) {
                list.add(parsed)
            }
        }

        if (activeP2pNetworkCidr.isNotBlank()) {
            addCidr(activeP2pNetworkCidr)
        }

        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            trackedP2pNetwork?.let { net ->
                cm?.getLinkProperties(net)?.linkAddresses?.forEach { la ->
                    val addr = la.address
                    if (!addr.isLoopbackAddress && !addr.isLinkLocalAddress && la.prefixLength > 0) {
                        val host = addr.hostAddress?.substringBefore('%')
                        if (!host.isNullOrBlank()) {
                            addCidr(computeNetworkCidr(host, la.prefixLength))
                        }
                    }
                }
            }
        }

        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            if (ifaces != null) {
                for (nif in Collections.list(ifaces)) {
                    if (!nif.isUp || nif.isLoopback) continue
                    val isP2pIface = !activeP2pInterfaceName.isNullOrBlank() && nif.name == activeP2pInterfaceName
                    if (!isP2pIface) continue
                    for (ia in nif.interfaceAddresses) {
                        val addr = ia.address ?: continue
                        if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                        val prefix = ia.networkPrefixLength.toInt()
                        if (prefix <= 0) continue
                        val host = addr.hostAddress?.substringBefore('%') ?: continue
                        addCidr(computeNetworkCidr(host, prefix))
                    }
                }
            }
        }

        return list
    }

    private fun isAddressInActiveP2pSubnet(ip: String): Boolean {
        return isIpInCidrList(ip, activeP2pSubnets())
    }

    private fun currentHttpsPort(): Int {
        val bound = serverSocket?.localPort ?: 0
        return if (bound > 0) bound else actualHttpsPort
    }

    private fun activeProxyPortOr0(): Int {
        if (!shareCellularInternet) return 0
        val proxy = embeddedProxyServer ?: return 0
        return if (proxy.running && proxy.actualPort > 0) proxy.actualPort else 0
    }

    internal class PendingMacTx(
        val metaBytes: ByteArray,
        val archiveBytes: ByteArray,
        val entries: List<GlideDropCodec.OutgoingEntry>,
        val url: String?,
        val label: String,
        val fileCount: Int,
        val totalRawBytes: Long,
        val result: CompletableDeferred<Boolean>,
        val targetPeerAddress: String? = null,
        val forceBleOnly: Boolean = false
    ) {
        private val claimedFlag = AtomicBoolean(false)
        @Volatile
        var failedClosed: Boolean = false
        val isClaimed: Boolean
            get() = claimedFlag.get()

        fun tryClaim(): Boolean = claimedFlag.compareAndSet(false, true)
    }

    private val pendingTxLock = Any()
    @Volatile
    private var pendingMacTx: PendingMacTx? = null
    private val activeIncomingL2capCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val bleWakeLock = Any()

    private fun saveDirectSharePeer(remoteName: String) {
        val safeName = sanitizeUiText(remoteName, maxLen = 40, fallback = "Nearby Mac")
        runCatching {
            val sm = context.getSystemService(ShortcutManager::class.java) ?: return@runCatching
            val shareIntent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_SEND
            }
            val shortcut = ShortcutInfo.Builder(context, "mac_glidedrop_direct")
                .setShortLabel(safeName)
                .setLongLabel("Send to $safeName")
                .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher_round))
                .setCategories(setOf("io.github.jakharamit44.glidedrop.DIRECT_SHARE"))
                .setIntent(shareIntent)
                .setLongLived(true)
                .setRank(0)
                .build()
            sm.pushDynamicShortcut(shortcut)
        }
    }

    fun log(msg: String) {
        val time = LocalTime.now().format(LOG_TIME_FORMATTER)
        _logs.update { (it + "[$time] $msg").takeLast(80) }
    }

    private fun updateActiveP2pInterfaceState(
        goIp: String,
        prefixLen: Int,
        ifaceName: String? = null,
        resolvedFromOs: Boolean = false
    ) {
        if (!_running.value || activeGroupSsid.isEmpty()) return
        val cleanIp = goIp.trim()
        val rawBytes = parseNumericIpBytes(cleanIp) ?: return
        val unwrapped = EmbeddedProxyServer.unwrapMappedIpv4Bytes(rawBytes)
        val maxBits = unwrapped.size * 8
        if (prefixLen !in 1..maxBits) return
        val cidr = computeNetworkCidr(cleanIp, prefixLen) ?: return
        val changed = synchronized(p2pStateLock) {
            val diff = (activeWifiDirectGoIp != cleanIp || activeWifiDirectPrefixLen != prefixLen || activeP2pNetworkCidr != cidr || (ifaceName != null && activeP2pInterfaceName != ifaceName))
            activeWifiDirectGoIp = cleanIp
            activeWifiDirectPrefixLen = prefixLen
            activeP2pNetworkCidr = cidr
            if (resolvedFromOs) {
                hasResolvedActualGoIp = true
            }
            if (!ifaceName.isNullOrBlank()) {
                activeP2pInterfaceName = ifaceName
            }
            if (hasResolvedActualGoIp && activeGroupSsid.isNotEmpty() && activeGroupPassphrase.isNotEmpty()) {
                wifiDirectCreds = "$activeGroupSsid\t$activeGroupPassphrase\t$cleanIp\t${currentHttpsPort()}"
            }
            diff
        }
        if (changed) {
            refreshLocalAddresses()
        }
    }

    private fun extractP2pAddressFromLinkProperties(lp: LinkProperties?): Triple<String, Int, String?>? {
        if (lp == null) return null
        val v4 = lp.linkAddresses.firstOrNull { la ->
            val addr = la.address
            addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && la.prefixLength > 0
        }
        val chosen = v4 ?: lp.linkAddresses.firstOrNull { la ->
            !la.address.isLoopbackAddress && !la.address.isLinkLocalAddress && la.prefixLength > 0
        } ?: return null
        val host = chosen.address.hostAddress?.substringBefore('%') ?: return null
        return Triple(host, chosen.prefixLength, lp.interfaceName)
    }

    private fun findP2pInterfaceAddress(preferredIfaceName: String? = null, targetHostIp: String? = null): Triple<String, Int, String>? {
        runCatching {
            val ifaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            if (!targetHostIp.isNullOrBlank()) {
                for (nif in ifaces) {
                    if (!nif.isUp || nif.isLoopback) continue
                    if (!preferredIfaceName.isNullOrBlank() && nif.name != preferredIfaceName) continue
                    if (preferredIfaceName.isNullOrBlank() && nif.name != activeP2pInterfaceName && !nif.name.startsWith("p2p", ignoreCase = true)) continue
                    for (ia in nif.interfaceAddresses) {
                        if (ia.address.isLoopbackAddress || ia.address.isLinkLocalAddress) continue
                        val host = ia.address.hostAddress?.substringBefore('%') ?: continue
                        val prefix = ia.networkPrefixLength.toInt()
                        if (host == targetHostIp && prefix > 0) {
                            return Triple(host, prefix, nif.name)
                        }
                    }
                }
            }
            val ordered = ifaces.filter { it.isUp && !it.isLoopback }.sortedByDescending { nif ->
                when {
                    !preferredIfaceName.isNullOrBlank() && nif.name == preferredIfaceName -> 3
                    !activeP2pInterfaceName.isNullOrBlank() && nif.name == activeP2pInterfaceName -> 2
                    nif.name.startsWith("p2p", ignoreCase = true) -> 1
                    else -> 0
                }
            }
            for (nif in ordered) {
                val isCandidateP2p = (!preferredIfaceName.isNullOrBlank() && nif.name == preferredIfaceName) ||
                    (!activeP2pInterfaceName.isNullOrBlank() && nif.name == activeP2pInterfaceName) ||
                    nif.name.startsWith("p2p", ignoreCase = true)
                if (!isCandidateP2p) continue
                val v4 = nif.interfaceAddresses.firstOrNull { ia ->
                    ia.address is Inet4Address && !ia.address.isLoopbackAddress && !ia.address.isLinkLocalAddress && ia.networkPrefixLength.toInt() > 0
                }
                val chosen = v4 ?: nif.interfaceAddresses.firstOrNull {
                    !it.address.isLoopbackAddress && !it.address.isLinkLocalAddress && it.networkPrefixLength.toInt() > 0
                }
                if (chosen != null) {
                    val host = chosen.address.hostAddress?.substringBefore('%') ?: continue
                    val prefix = chosen.networkPrefixLength.toInt()
                    return Triple(host, prefix, nif.name)
                }
            }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun resolveWifiDirectGoInterface(
        mgr: WifiP2pManager? = wifiP2pManager,
        ch: WifiP2pManager.Channel? = wifiP2pChannel,
        groupInterface: String? = null,
        onResolved: ((String, Int) -> Unit)? = null
    ): Pair<String, Int>? {
        val generation = wifiGroupGeneration.get()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val expectedInterface = groupInterface ?: activeP2pInterfaceName
        if (!expectedInterface.isNullOrBlank() && cm != null) {
            @Suppress("DEPRECATION")
            val nets = cm.allNetworks
            trackedP2pNetwork = nets.firstOrNull { cm.getLinkProperties(it)?.interfaceName == expectedInterface }
        }
        val netTriple = trackedP2pNetwork?.let { net ->
            extractP2pAddressFromLinkProperties(cm?.getLinkProperties(net))
        } ?: findP2pInterfaceAddress(preferredIfaceName = groupInterface)

        if (netTriple != null) {
            updateActiveP2pInterfaceState(netTriple.first, netTriple.second, netTriple.third, resolvedFromOs = true)
        }

        if (mgr != null && ch != null) {
            runCatching {
                mgr.requestConnectionInfo(ch) { info ->
                    if (generation != wifiGroupGeneration.get() || activeGroupSsid.isEmpty() ||
                        info?.groupFormed != true || !info.isGroupOwner) return@requestConnectionInfo
                    val goAddr = info.groupOwnerAddress
                    val goIp = goAddr?.hostAddress?.substringBefore('%')
                    if (!goIp.isNullOrBlank() && !goAddr.isAnyLocalAddress && !goAddr.isLoopbackAddress && !goAddr.isLinkLocalAddress) {
                        var resolvedPrefix: Int? = null
                        var resolvedIface: String? = null
                        val lp = trackedP2pNetwork?.let { cm?.getLinkProperties(it) }
                        val matchingLa = lp?.linkAddresses?.firstOrNull { la ->
                            la.address?.hostAddress?.substringBefore('%') == goIp && la.prefixLength > 0
                        }
                        if (matchingLa != null) {
                            resolvedPrefix = matchingLa.prefixLength
                            resolvedIface = lp.interfaceName
                        } else {
                            val ifaceInfo = findP2pInterfaceAddress(preferredIfaceName = groupInterface, targetHostIp = goIp)
                            if (ifaceInfo != null && ifaceInfo.second > 0) {
                                resolvedPrefix = ifaceInfo.second
                                resolvedIface = ifaceInfo.third
                            }
                        }
                        if (resolvedPrefix != null && resolvedPrefix > 0) {
                            val ifName = resolvedIface ?: groupInterface
                            updateActiveP2pInterfaceState(goIp, resolvedPrefix, ifName, resolvedFromOs = true)
                            onResolved?.invoke(goIp, resolvedPrefix)
                        }
                    }
                }
            }
        }

        return if (netTriple != null) {
            netTriple.first to netTriple.second
        } else if (hasResolvedActualGoIp && activeWifiDirectGoIp.isNotBlank() && activeWifiDirectPrefixLen > 0) {
            activeWifiDirectGoIp to activeWifiDirectPrefixLen
        } else {
            null
        }
    }

    private fun isP2pNetwork(
        cm: ConnectivityManager,
        network: Network,
        caps: NetworkCapabilities? = null,
        lp: LinkProperties? = null
    ): Boolean {
        val resolvedCaps = caps ?: cm.getNetworkCapabilities(network) ?: return false
        if (resolvedCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_WIFI_P2P)) return true
        val resolvedLp = lp ?: cm.getLinkProperties(network)
        if (resolvedLp?.interfaceName?.startsWith("p2p", ignoreCase = true) == true) return true
        return !activeP2pInterfaceName.isNullOrBlank() && resolvedLp?.interfaceName == activeP2pInterfaceName
    }

    private fun registerP2pNetworkCallback() {
        if (p2pNetworkCallback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (isP2pNetwork(cm, network)) {
                    trackedP2pNetwork = network
                    extractP2pAddressFromLinkProperties(cm.getLinkProperties(network))?.let { (ip, prefix, ifName) ->
                        updateActiveP2pInterfaceState(ip, prefix, ifName, resolvedFromOs = true)
                    }
                } else {
                    val caps = cm.getNetworkCapabilities(network)
                    if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                        trackedStaWifiNetwork = network
                        val freq = (caps.transportInfo as? WifiInfo)?.frequency ?: 0
                        if (freq > 0) {
                            trackedStaWifiFrequencyMhz = freq
                        }
                        refreshLocalNetCacheIfNeeded(force = true)
                        if (_running.value && actualHttpsPort > 0) {
                            scope.launch(Dispatchers.IO) { nudgeLanDiscoveryAfterNetworkChange() }
                        }
                    }
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (isP2pNetwork(cm, network, caps = networkCapabilities)) {
                    trackedP2pNetwork = network
                    extractP2pAddressFromLinkProperties(cm.getLinkProperties(network))?.let { (ip, prefix, ifName) ->
                        updateActiveP2pInterfaceState(ip, prefix, ifName, resolvedFromOs = true)
                    }
                } else {
                    if (trackedP2pNetwork == network) {
                        trackedP2pNetwork = null
                    }
                    if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        trackedStaWifiNetwork = network
                        val freq = (networkCapabilities.transportInfo as? WifiInfo)?.frequency ?: 0
                        if (freq > 0) {
                            trackedStaWifiFrequencyMhz = freq
                        }
                    } else if (trackedStaWifiNetwork == network) {
                        trackedStaWifiNetwork = null
                        trackedStaWifiFrequencyMhz = 0
                    }
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (isP2pNetwork(cm, network, lp = linkProperties)) {
                    trackedP2pNetwork = network
                    extractP2pAddressFromLinkProperties(linkProperties)?.let { (ip, prefix, ifName) ->
                        updateActiveP2pInterfaceState(ip, prefix, ifName, resolvedFromOs = true)
                    }
                } else if (trackedP2pNetwork == network &&
                    cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_WIFI_P2P) != true
                ) {
                    trackedP2pNetwork = null
                } else if (cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    refreshLocalNetCacheIfNeeded(force = true)
                    if (_running.value && actualHttpsPort > 0) {
                        scope.launch(Dispatchers.IO) { nudgeLanDiscoveryAfterNetworkChange() }
                    }
                }
            }

            override fun onLost(network: Network) {
                if (trackedStaWifiNetwork == network) {
                    trackedStaWifiNetwork = null
                    trackedStaWifiFrequencyMhz = 0
                }
                if (trackedP2pNetwork == network) {
                    trackedP2pNetwork = null
                    stopWifiDirectGroup()
                }
            }
        }
        runCatching {
            val request = NetworkRequest.Builder()
                .clearCapabilities()
                .build()
            cm.registerNetworkCallback(request, cb)
            p2pNetworkCallback = cb
        }
    }

    private fun unregisterP2pNetworkCallback() {
        val cb = p2pNetworkCallback ?: return
        p2pNetworkCallback = null
        trackedP2pNetwork = null
        trackedStaWifiNetwork = null
        trackedStaWifiFrequencyMhz = 0
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    private fun resolveCurrentStaWifiFrequencyMhz(): Int {
        val cached = trackedStaWifiFrequencyMhz
        if (cached > 0) return cached
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeFreq = cm?.activeNetwork?.let { net ->
            val caps = cm.getNetworkCapabilities(net)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                (caps.transportInfo as? WifiInfo)?.frequency ?: 0
            } else {
                0
            }
        } ?: 0
        if (activeFreq > 0) return activeFreq
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        return wm?.connectionInfo?.frequency ?: 0
    }

    @Synchronized
    fun start() {
        refreshSystemReadiness()
        if (_running.value || !_permissionsGranted.value) return
        if (transferMutex.isLocked) {
            log("Previous transfer is still closing; retry starting the receiver shortly")
            return
        }
        transferCancelled = false
        nodeGeneration.incrementAndGet()
        _running.value = true
        registerP2pNetworkCallback()
        if (!radioReceiverRegistered) {
            runCatching {
                val filter = IntentFilter().apply {
                    addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                    addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                    addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                }
                context.registerReceiver(radioStateReceiver, filter)
                radioReceiverRegistered = true
            }
        }
        // Tear down any lingering persistent Wi-Fi Direct group from previous sessions;
        // 5GHz Wi-Fi Direct is now created strictly on-demand during file transfers >= 64 KB
        // and removed immediately after so the Mac never loses its Internet Wi-Fi!
        stopWifiDirectGroup()
        startHttpsReceiver()
        startUsbLoopbackAcceptor()
        startLanMdnsDiscovery()
        val startGen = nodeGeneration.get()
        scope.launch(Dispatchers.IO) {
            if (_running.value && startGen == nodeGeneration.get()) {
                if (localSendInteropEnabled) startLocalSendInterop()
                if (quickShareInteropEnabled) startQuickShareInterop()
            }
        }
        startBleWake()
        startDesktopDiscoveryLoop()
        refreshLocalAddresses()
        startPeerPruningLoop()
        refreshCacheSizeAsync()
        if (autoCheckUpdates && autoUpdateCheckedOnStart.compareAndSet(false, true)) {
            scope.launch(Dispatchers.IO) {
                delay(2_000L)
                if (autoCheckUpdates) {
                    checkForUpdatesAsync(manual = false)
                }
            }
        }
    }

    private fun startDesktopDiscoveryLoop() {
        val generation = nodeGeneration.get()
        runCatching { desktopDiscoveryUdpSocket?.close() }
        desktopDiscoveryUdpSocket = null
        closeCachedStaUdpSocket()
        acquireDesktopDiscoveryMulticastLock()
        scope.launch(Dispatchers.IO) {
            if (!_running.value || generation != nodeGeneration.get()) return@launch
            val udp = runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DESKTOP_DISCOVERY_UDP_PORT))
                }
            }.getOrElse {
                runCatching { DatagramSocket(0).apply { broadcast = true } }.getOrNull()
            } ?: return@launch
            desktopDiscoveryUdpSocket = udp
            try {
                if (!_running.value || generation != nodeGeneration.get()) return@launch

                launch {
                    val buf = ByteArray(1024)
                    while (_running.value && generation == nodeGeneration.get() && !udp.isClosed) {
                        val pkt = DatagramPacket(buf, buf.size)
                        try {
                            udp.receive(pkt)
                            val msg = String(pkt.data, 0, pkt.length, StandardCharsets.UTF_8).trim()
                            // Format: GLIDEDROP_V3\t<serviceId>\t<httpsPort>\t<tlsFp>\t<deviceName>[\t<platform>]
                            val parts = msg.split('\t')
                            if (parts.size >= 5 && parts[0] == "GLIDEDROP_V3") {
                                val remoteServiceId = parts[1].trim()
                                if (remoteServiceId.isNotEmpty() && remoteServiceId != serviceId) {
                                    val remotePort = parts[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
                                    val remoteFp = parts[3].trim()
                                    if (!isValidSha256Fingerprint(remoteFp)) continue
                                    val remoteIp = pkt.address?.hostAddress?.substringBefore('%') ?: continue
                                    if (!isAllowedLanOrP2pPeerIp(remoteIp)) continue
                                    val normFp = normalizeTlsFingerprint(remoteFp)
                                    val pinnedServiceFp = if (desktopServicePinnedFps.size < 64 || desktopServicePinnedFps.containsKey(remoteServiceId)) {
                                        desktopServicePinnedFps.putIfAbsent(remoteServiceId, normFp)
                                    } else null
                                    if (pinnedServiceFp != null && !pinnedServiceFp.equals(normFp, ignoreCase = true)) {
                                        continue
                                    }
                                    val rawName = sanitizeUiText(parts[4], 64, "Desktop Peer")
                                    val remotePlatform = sanitizeUiText(parts.getOrNull(5), 24, "")
                                    val isMacPlatform = remotePlatform.equals("macOS", ignoreCase = true) ||
                                        rawName.endsWith("(macOS)", ignoreCase = true)
                                    val cleanBaseName = rawName.removeSuffix("(macOS)").trim().ifEmpty { rawName }
                                    val remoteName = if (remotePlatform.isNotEmpty() && !rawName.contains("($remotePlatform)", ignoreCase = true)) {
                                        "$rawName ($remotePlatform)"
                                    } else {
                                        rawName
                                    }
                                    val peerId = "desktop-$remoteServiceId"
                                    val prevPeerId = if (desktopServiceIdToPeerId.size < 64 || desktopServiceIdToPeerId.containsKey(remoteServiceId)) {
                                        desktopServiceIdToPeerId.put(remoteServiceId, peerId)
                                    } else null
                                    if (prevPeerId != null && prevPeerId != peerId) {
                                        discoveredPeersMap.remove(prevPeerId)
                                    }
                                    if (desktopPeerTlsFingerprints.size < 64 || desktopPeerTlsFingerprints.containsKey(peerId)) {
                                        desktopPeerTlsFingerprints[peerId] = normFp
                                    }
                                    if (desktopPeerTlsFingerprints.size < 64 || desktopPeerTlsFingerprints.containsKey(remoteIp)) {
                                        desktopPeerTlsFingerprints[remoteIp] = normFp
                                    }
                                    val nowMs = System.currentTimeMillis()
                                    if (desktopPeerLastSeenByIp.size < 64 || desktopPeerLastSeenByIp.containsKey(remoteIp)) {
                                        desktopPeerLastSeenByIp[remoteIp] = nowMs
                                    }
                                    if (knownDesktopPeerIps.size >= 64 && !knownDesktopPeerIps.containsKey(remoteIp)) {
                                        knownDesktopPeerIps.entries.removeIf { (nowMs - it.value) > 600_000L }
                                    }
                                    if (knownDesktopPeerIps.size < 64 || knownDesktopPeerIps.containsKey(remoteIp)) {
                                        knownDesktopPeerIps[remoteIp] = nowMs
                                    }
                                    val isNewPeer = !discoveredPeersMap.containsKey(peerId)
                                    // Avoid duplicating a Mac that is already actively discovered over BLE
                                    val hasLiveBleMacPeer = discoveredPeersMap.values.any { p ->
                                        (p.id.startsWith("ble-") || p.id.startsWith("ping-")) &&
                                            (nowMs - p.lastSeenMs) <= PEER_TTL_MS
                                    }
                                    if (isMacPlatform && cleanBaseName.isNotBlank() &&
                                        !cleanBaseName.equals("MacBook Pro", ignoreCase = true) &&
                                        !cleanBaseName.equals("Nearby Peer", ignoreCase = true) &&
                                        learnedMacName.isNullOrBlank()
                                    ) {
                                        learnedMacName = cleanBaseName
                                    }
                                    if (isMacPlatform) {
                                        learnedMacName?.takeIf {
                                            it.isNotBlank() &&
                                                !it.equals("MacBook Pro", ignoreCase = true) &&
                                                !it.equals("Nearby Peer", ignoreCase = true)
                                        }?.let { refreshDefaultBleMacPeerNames(it) }
                                    }
                                    recordLanRoute(
                                        remoteServiceId = remoteServiceId,
                                        name = remoteName,
                                        platform = remotePlatform.ifEmpty { if (isMacPlatform) "macOS" else "Desktop" },
                                        fp = normFp,
                                        host = remoteIp,
                                        port = remotePort,
                                        sourceTag = "UDP"
                                    )
                                    if (shouldSuppressLanPeerForLiveBle(isMacPlatform, hasLiveBleMacPeer)) {
                                        discoveredPeersMap.remove(peerId)
                                        syncDiscoveredPeersFlow()
                                    } else if (discoveredPeersMap.size < 32 || discoveredPeersMap.containsKey(peerId)) {
                                        discoveredPeersMap[peerId] = GlideDropPeer(
                                            id = peerId,
                                            name = remoteName,
                                            host = remoteIp,
                                            port = remotePort,
                                            rssi = -44,
                                            transport = "5GHz P2P • W2P2 v3",
                                            lastSeenMs = nowMs
                                        )
                                        syncDiscoveredPeersFlow()
                                    }
                                    val lastReply = lastDesktopUnicastReplyMs[remoteIp] ?: 0L
                                    if (isNewPeer || nowMs - lastReply >= 10_000L) {
                                        if (lastDesktopUnicastReplyMs.size < 64 || lastDesktopUnicastReplyMs.containsKey(remoteIp)) {
                                            lastDesktopUnicastReplyMs[remoteIp] = nowMs
                                        }
                                        pkt.address?.let { sendDesktopDiscoveryBeaconTo(it, pkt.port) }
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                            if (!_running.value || generation != nodeGeneration.get() || udp.isClosed) break
                        }
                    }
                }

                var lastSweepAtMs = 0L
                while (_running.value && generation == nodeGeneration.get() && !udp.isClosed) {
                    broadcastDesktopDiscoveryBeacon()
                    val nowLoopMs = System.currentTimeMillis()
                    val desktopPeerCount = discoveredPeersMap.keys.count { it.startsWith("desktop-") }
                    val sweepIntervalMs = if (desktopPeerCount < 2) 8_000L else 25_000L
                    if (lastSweepAtMs == 0L || (nowLoopMs - lastSweepAtMs) >= sweepIntervalMs) {
                        lastSweepAtMs = nowLoopMs
                        launch(Dispatchers.IO) { sweepDesktopDiscoverySubnets() }
                    }
                    nearbyQuickShareController.pruneExpired(nowLoopMs)
                    kotlinx.coroutines.delay(1_500L)
                }
            } finally {
                runCatching { udp.close() }
                if (desktopDiscoveryUdpSocket === udp) desktopDiscoveryUdpSocket = null
                releaseDesktopDiscoveryMulticastLock()
            }
        }
    }

    private fun desktopDiscoveryBroadcastTargets(force: Boolean = false): List<InetAddress> =
        refreshLocalNetCacheIfNeeded(force = force).first

    fun refreshDesktopDiscoveryAsync() {
        scope.launch(Dispatchers.IO) {
            if (_running.value && actualHttpsPort > 0) {
                refreshLocalNetCacheIfNeeded(force = true)
                broadcastDesktopDiscoveryBeacon()
                launch(Dispatchers.IO) { sweepDesktopDiscoverySubnets() }
            }
        }
    }

    private val staUdpSocketLock = Any()
    private var cachedStaUdpNetwork: Network? = null
    private var cachedStaUdpSocket: DatagramSocket? = null

    private fun closeCachedStaUdpSocket() {
        synchronized(staUdpSocketLock) {
            runCatching { cachedStaUdpSocket?.close() }
            cachedStaUdpSocket = null
            cachedStaUdpNetwork = null
        }
    }

    private fun sendUdpOverWifiOrFallback(payload: ByteArray, targets: List<Pair<InetAddress, Int>>) {
        if (targets.isEmpty()) return
        var anySent = false
        var lastErr: Throwable? = null
        val staNet = resolveActiveStaWifiNetwork()
        if (staNet != null) {
            synchronized(staUdpSocketLock) {
                runCatching {
                    var txSock = cachedStaUdpSocket
                    if (cachedStaUdpNetwork != staNet || txSock == null || txSock.isClosed) {
                        runCatching { txSock?.close() }
                        txSock = DatagramSocket().apply {
                            broadcast = true
                            staNet.bindSocket(this)
                        }
                        cachedStaUdpNetwork = staNet
                        cachedStaUdpSocket = txSock
                    }
                    for ((addr, port) in targets) {
                        try {
                            txSock.send(DatagramPacket(payload, payload.size, addr, port))
                            anySent = true
                        } catch (t: Throwable) {
                            lastErr = t
                        }
                    }
                }.onFailure { err ->
                    lastErr = err
                    runCatching { cachedStaUdpSocket?.close() }
                    cachedStaUdpSocket = null
                    cachedStaUdpNetwork = null
                }
            }
        }
        val udp = desktopDiscoveryUdpSocket
        if (udp != null && !udp.isClosed) {
            for ((addr, port) in targets) {
                try {
                    udp.send(DatagramPacket(payload, payload.size, addr, port))
                    anySent = true
                } catch (t: Throwable) {
                    lastErr = t
                }
            }
        }
        val err = lastErr
        if (!anySent && err != null) {
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastBeaconSendErrorAtMs >= 10_000L) {
                lastBeaconSendErrorAtMs = nowMs
                log("LAN discovery broadcast warning: ${err.message}")
            }
        }
    }

    private fun sendDesktopDiscoveryBeaconTo(target: InetAddress, senderPort: Int = DESKTOP_DISCOVERY_UDP_PORT) {
        val port = actualHttpsPort
        if (port <= 0) return
        val fp = getLocalTlsFingerprint()
        if (fp.isEmpty()) return
        val payload = "GLIDEDROP_V3\t$serviceId\t$port\t$fp\t$deviceName\tAndroid".toByteArray(StandardCharsets.UTF_8)
        val targets = ArrayList<Pair<InetAddress, Int>>(2)
        targets.add(target to DESKTOP_DISCOVERY_UDP_PORT)
        if (senderPort in 1..65535 && senderPort != DESKTOP_DISCOVERY_UDP_PORT) {
            targets.add(target to senderPort)
        }
        sendUdpOverWifiOrFallback(payload, targets)
    }

    private fun broadcastDesktopDiscoveryBeacon() {
        val port = actualHttpsPort
        if (port <= 0) return
        val fp = getLocalTlsFingerprint()
        if (fp.isEmpty()) return
        val payload = "GLIDEDROP_V3\t$serviceId\t$port\t$fp\t$deviceName\tAndroid".toByteArray(StandardCharsets.UTF_8)
        val targets = LinkedHashSet<InetAddress>(desktopDiscoveryBroadcastTargets())
        val nowMs = System.currentTimeMillis()
        knownDesktopPeerIps.entries.removeIf { (nowMs - it.value) > 600_000L }
        for (p in discoveredPeersMap.values) {
            if (p.id.startsWith("desktop-") && p.host.contains('.')) {
                runCatching { InetAddress.getByName(p.host) }.getOrNull()?.let { targets.add(it) }
            }
        }
        for (ipStr in knownDesktopPeerIps.keys) {
            runCatching { InetAddress.getByName(ipStr) }.getOrNull()?.let { targets.add(it) }
        }
        sendUdpOverWifiOrFallback(payload, targets.map { it to DESKTOP_DISCOVERY_UDP_PORT })
    }

    private suspend fun sweepDesktopDiscoverySubnets() {
        val port = actualHttpsPort
        if (port <= 0 || !_running.value) return
        val fp = getLocalTlsFingerprint()
        if (fp.isEmpty()) return
        if (!desktopUnicastSweepInFlight.compareAndSet(false, true)) return
        try {
            val (_, subnets) = refreshLocalNetCacheIfNeeded()
            val targets = computeUnicastSubnetSweepTargets(subnets)
            if (targets.isEmpty()) return
            val payload = "GLIDEDROP_V3\t$serviceId\t$port\t$fp\t$deviceName\tAndroid".toByteArray(StandardCharsets.UTF_8)
            val staNet = resolveActiveStaWifiNetwork()
            val boundSock = if (staNet != null) {
                runCatching {
                    DatagramSocket().apply { staNet.bindSocket(this) }
                }.getOrNull()
            } else {
                null
            }
            val fallbackUdp = desktopDiscoveryUdpSocket?.takeIf { !it.isClosed }
            val sendSock = boundSock ?: fallbackUdp ?: return
            try {
                for ((idx, addr) in targets.withIndex()) {
                    if (!_running.value) break
                    if (idx > 0 && idx % 24 == 0) {
                        kotlinx.coroutines.delay(15L)
                    }
                    runCatching {
                        sendSock.send(DatagramPacket(payload, payload.size, addr, DESKTOP_DISCOVERY_UDP_PORT))
                    }
                }
            } finally {
                if (boundSock != null) {
                    runCatching { boundSock.close() }
                }
            }
        } finally {
            desktopUnicastSweepInFlight.set(false)
        }
    }

    internal fun isDesktopKmpPeer(peer: GlideDropPeer?): Boolean {
        if (peer == null) return false
        return peer.id.startsWith("desktop-") || desktopPeerTlsFingerprints.containsKey(peer.id)
    }

    private fun isDiscoveredDesktopPeerIp(remoteIp: String): Boolean {
        if (remoteIp.isBlank() || !isValidLanOrP2pPeerIp(remoteIp)) return false
        val fp = desktopPeerTlsFingerprints[remoteIp] ?: return false
        if (!isValidSha256Fingerprint(fp)) return false
        val nowMs = System.currentTimeMillis()
        val lastSeenByIp = desktopPeerLastSeenByIp[remoteIp]
        if (lastSeenByIp != null && (nowMs - lastSeenByIp) <= DESKTOP_PEER_TTL_MS * 2) {
            return true
        }
        return discoveredPeersMap.values.any { peer ->
            peer.id.startsWith("desktop-") &&
                peer.host == remoteIp &&
                (nowMs - peer.lastSeenMs) <= DESKTOP_PEER_TTL_MS * 2
        }
    }

    private fun isPendingDesktopP2pPeer(normalizedFp: String?): Boolean {
        val norm = normalizedFp?.takeIf { isValidSha256Fingerprint(it) }?.let { normalizeTlsFingerprint(it) } ?: return false
        val now = System.currentTimeMillis()
        pendingDesktopP2pPeers.entries.removeIf { it.value < now }
        val exp = pendingDesktopP2pPeers[norm] ?: return false
        return exp >= now
    }

    private fun isVerifiedDesktopMtlsPeer(remoteIp: String, verifiedClientTlsFp: String?): Boolean {
        val actualFp = verifiedClientTlsFp?.takeIf { isValidSha256Fingerprint(it) }
            ?.let { normalizeTlsFingerprint(it) }.orEmpty()
        if (actualFp.isEmpty()) return false
        if (isPendingDesktopP2pPeer(actualFp) && isValidLanOrP2pPeerIp(remoteIp)) {
            return true
        }
        if (!isDiscoveredDesktopPeerIp(remoteIp)) return false
        val expectedFp = desktopPeerTlsFingerprints[remoteIp]?.let { normalizeTlsFingerprint(it) }.orEmpty()
        if (expectedFp.isEmpty()) return false
        return MessageDigest.isEqual(
            actualFp.toByteArray(StandardCharsets.US_ASCII),
            expectedFp.toByteArray(StandardCharsets.US_ASCII)
        )
    }

    private fun startPeerPruningLoop() {
        val generation = nodeGeneration.get()
        scope.launch {
            var tick = 0
            while (_running.value && generation == nodeGeneration.get()) {
                kotlinx.coroutines.delay(1_000)
                if (!_running.value || generation != nodeGeneration.get()) return@launch
                tick++
                if (tick % 2 == 1) {
                    val revUp = withContext(Dispatchers.IO) {
                        AndroidUsbTransport.isReverseUsbTunnelReachable(
                            port = AndroidUsbTransport.USB_REVERSE_MTLS_PORT,
                            timeoutMs = 100
                        )
                    }
                    if (revUp) {
                        withContext(Dispatchers.IO) { probeUsbReversePeerIdentityIfNeeded() }
                    } else if (
                        cachedUsbReversePeer != null ||
                        usbPinnedLoopbackFps.containsKey("usb-reverse") ||
                        desktopPeerTlsFingerprints.containsKey("usb-reverse") ||
                        discoveredPeersMap.containsKey("usb-reverse")
                    ) {
                        cachedUsbReversePeer = null
                        usbPinnedLoopbackFps.remove("usb-reverse")
                        desktopPeerTlsFingerprints.remove("usb-reverse")
                        discoveredPeersMap.remove("usb-reverse")
                        syncDiscoveredPeersFlow()
                    }
                }
                val now = System.currentTimeMillis()
                val it = discoveredPeersMap.entries.iterator()
                var changed = false
                while (it.hasNext()) {
                    val entry = it.next()
                    if (entry.key == "usb-reverse") {
                        val rev = cachedUsbReversePeer
                        if (rev == null || (now - rev.lastSeenMs) > 15_000L) {
                            it.remove()
                            usbPinnedLoopbackFps.remove("usb-reverse")
                            desktopPeerTlsFingerprints.remove("usb-reverse")
                            changed = true
                        }
                        continue
                    }
                    if (entry.key.startsWith("quickshare-")) {
                        continue
                    }
                    if (entry.key.startsWith("localsend-")) {
                        if (!localSendMdnsPeersById.containsKey(entry.key) &&
                            (now - entry.value.lastSeenMs) > LocalSendConstants.DEFAULT_PEER_TTL_MS
                        ) {
                            it.remove()
                            localSendMulticastPeersById.remove(entry.key)
                            changed = true
                        }
                        continue
                    }
                    val ttl = if (entry.key.startsWith("desktop-")) DESKTOP_PEER_TTL_MS else PEER_TTL_MS
                    if ((now - entry.value.lastSeenMs) > ttl) {
                        val expiredAddr = entry.value.host.removePrefix("ble://")
                        val expiredIp = entry.value.host
                        it.remove()
                        bleDevicesByAddress.remove(expiredAddr)
                        pingDevicesByAddress.remove(expiredAddr)
                        desktopPeerTlsFingerprints.remove(entry.key)
                        lanRoutesByPeerId.remove(entry.key)
                        if (entry.key.startsWith("desktop-") &&
                            discoveredPeersMap.values.none { p -> p.id.startsWith("desktop-") && p.host == expiredIp }
                        ) {
                            desktopPeerTlsFingerprints.remove(expiredIp)
                            desktopPeerLastSeenByIp.remove(expiredIp)
                            lastDesktopUnicastReplyMs.remove(expiredIp)
                        }
                        changed = true
                    }
                }
                val lsExpiredIt = localSendMulticastPeersById.entries.iterator()
                while (lsExpiredIt.hasNext()) {
                    val lsEntry = lsExpiredIt.next()
                    if (!localSendMdnsPeersById.containsKey(lsEntry.key) &&
                        (now - lsEntry.value.lastSeenMs) > LocalSendConstants.DEFAULT_PEER_TTL_MS
                    ) {
                        lsExpiredIt.remove()
                        changed = true
                    }
                }
                if (changed) {
                    val staleServiceIds = desktopServiceIdToPeerId.entries
                        .filter { (_, pid) -> !discoveredPeersMap.containsKey(pid) }
                        .map { it.key }
                    for (sid in staleServiceIds) {
                        desktopServiceIdToPeerId.remove(sid)
                    }
                    if (discoveredPeersMap.keys.none { it.startsWith("ble-") }) {
                        bleMacDevice = null
                        bleMacPsm = 0
                    }
                    syncDiscoveredPeersFlow()
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        browserShareEngine.stop()
        clearCachedQrShareImage(context)
        browserShareReceiver.close()
        if (!_running.value) return
        wifiTeardownJob?.cancel()
        _running.value = false
        nodeGeneration.incrementAndGet()
        cancelActiveTransfer()
        if (radioReceiverRegistered) {
            runCatching { context.unregisterReceiver(radioStateReceiver) }
            radioReceiverRegistered = false
        }
        runCatching { usbLoopbackAcceptor?.close() }
        usbLoopbackAcceptor = null
        stopLocalSendInterop()
        stopQuickShareInterop()
        runCatching { interopInboxDir.listFiles()?.forEach { it.deleteRecursively() } }
        runCatching { quickShareOutgoingStageDir.listFiles()?.forEach { it.deleteRecursively() } }
        runCatching { lanMdnsDiscovery?.close() }
        lanMdnsDiscovery = null
        lanMdnsPeersById.clear()
        lanRoutesByPeerId.clear()
        lanRoutesByFp.clear()
        lanRoutesByBaseName.clear()
        usbPinnedLoopbackFps.clear()
        cachedUsbReversePeer = null
        runCatching { desktopDiscoveryUdpSocket?.close() }
        desktopDiscoveryUdpSocket = null
        closeCachedStaUdpSocket()
        releaseDesktopDiscoveryMulticastLock()
        discoveredPeersMap.clear()
        bleDevicesByAddress.clear()
        pingDevicesByAddress.clear()
        desktopPeerTlsFingerprints.clear()
        desktopPeerLastSeenByIp.clear()
        desktopServiceIdToPeerId.clear()
        desktopServicePinnedFps.clear()
        lastDesktopUnicastReplyMs.clear()
        synchronized(desktopAskLimiters) { desktopAskLimiters.clear() }
        synchronized(transferLockStateLock) {
            transferLockRefCount = 0
            runCatching { if (transferWakeLock?.isHeld == true) transferWakeLock?.release() }
            runCatching { if (transferWifiLock?.isHeld == true) transferWifiLock?.release() }
        }
        _peers.value = emptyList()
        bleMacDevice = null
        bleMacPsm = 0
        unregisterP2pNetworkCallback()
        stopBleWake()
        stopWifiDirectGroup()
        stopEmbeddedProxy()
        try {
            serverSocket?.close()
        } catch (_: Throwable) {
        }
        serverSocket = null
        actualHttpsPort = 0
        log("GlideDrop node stopped")
    }

    /**
     * Lists only Pure P2P endpoints (Direct BLE L2CAP + active 5GHz Wi-Fi Direct interface).
     * Never exposes or uses shared-router LAN IPs.
     */
    fun refreshLocalAddresses() {
        val list = ArrayList<String>()
        if (localBlePsm > 0) {
            list.add("BLE L2CAP PSM $localBlePsm (Zero-Router P2P)")
        }
        try {
            val activeSubnets = activeP2pSubnets()
            val httpsPort = currentHttpsPort()
            for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp || nif.isLoopback) continue
                val isP2pIface = nif.name.startsWith("p2p", ignoreCase = true) ||
                    (!activeP2pInterfaceName.isNullOrBlank() && nif.name == activeP2pInterfaceName)
                for (addr in Collections.list(nif.inetAddresses)) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val host = addr.hostAddress ?: continue
                    if (isP2pIface || (!nif.name.startsWith("wlan", ignoreCase = true) && isIpInCidrList(host, activeSubnets))) {
                        list.add("$host:$httpsPort (5GHz Wi-Fi Direct)")
                    }
                }
            }
            if (embeddedProxyServer?.running == true) {
                val proxyPort = embeddedProxyServer?.actualPort ?: 0
                if (proxyPort > 0) {
                    list.add("0.0.0.0:$proxyPort (Dual SOCKS5/HTTP Proxy)")
                }
            }
        } catch (_: Throwable) {
        }
        _localEndpoints.value = list
    }

    // =========================================================================
    // Pure P2P Direct BLE L2CAP CoC Server, Advertiser & Scanner
    // =========================================================================

    @SuppressLint("MissingPermission")
    fun startBleWake() {
        synchronized(bleWakeLock) {
        if (!_running.value || !_permissionsGranted.value) return
        try {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bm?.adapter
            if (adapter == null) {
                log("Bluetooth adapter unavailable")
                return
            }

            // 1. Open Direct BLE L2CAP CoC Server Socket once and reuse across refreshes
            if (l2capServer == null || localBlePsm <= 0) {
                try {
                    val srv = adapter.listenUsingInsecureL2capChannel()
                    l2capServer = srv
                    localBlePsm = srv.psm
                    log("BLE L2CAP receiver listening on PSM $localBlePsm")
                    scope.launch { acceptBleL2capLoop(srv) }
                } catch (t: Throwable) {
                    log("BLE L2CAP server warning: ${t.message}")
                }
            }
            val peerPsm = localBlePsm

            // 2. Open GATT Server so Mac can read PSM + Full Device Name if needed
            if (peerPsm > 0 && gattServer == null) {
                try {
                    val gattCb = object : BluetoothGattServerCallback() {
                        override fun onCharacteristicReadRequest(
                            device: BluetoothDevice,
                            requestId: Int,
                            offset: Int,
                            characteristic: BluetoothGattCharacteristic
                        ) {
                            val fullNameBytes = utf8PrefixBytes(deviceName, 24)
                            val psmBytes = ByteArray(2 + fullNameBytes.size).also { buf ->
                                buf[0] = (localBlePsm and 0xFF).toByte()
                                buf[1] = ((localBlePsm ushr 8) and 0xFF).toByte()
                                System.arraycopy(fullNameBytes, 0, buf, 2, fullNameBytes.size)
                            }
                            val slice = gattReadSlice(psmBytes, offset)
                            if (slice == null) {
                                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                            } else {
                                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
                            }
                        }
                    }
                    val gs = bm.openGattServer(context, gattCb)
                    val svc = BluetoothGattService(
                        P2P_BLE_SERVICE_UUID,
                        BluetoothGattService.SERVICE_TYPE_PRIMARY
                    )
                    val ch = BluetoothGattCharacteristic(
                        P2P_BLE_PSM_CHAR_UUID,
                        BluetoothGattCharacteristic.PROPERTY_READ,
                        BluetoothGattCharacteristic.PERMISSION_READ
                    )
                    svc.addCharacteristic(ch)
                    gs?.addService(svc)
                    gattServer = gs
                } catch (_: Throwable) {
                }
            }

            // 3. Start single tracked BLE advertisement (25B Primary + 18B Scan Response <= 31B BLE limit)
            if (!transferMutex.isLocked && activeTransferSocket == null) {
                restartBleAdvertisingOnly()

                // 4. Start BLE Scanner for Mac BLE L2CAP service
                restartBleScanOnly()
            }
        } catch (t: Throwable) {
            log("BLE init warning: ${t.message}")
        }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBleAdvertisingOnly(): Boolean {
        val adv = bleAdvertiser
        var stoppedAny = false
        synchronized(activeAdvertiseCallbacks) {
            for (cb in activeAdvertiseCallbacks) {
                stoppedAny = true
                try {
                    adv?.stopAdvertising(cb)
                } catch (_: Throwable) {
                }
            }
            activeAdvertiseCallbacks.clear()
        }
        return stoppedAny
    }

    private fun utf8PrefixBytes(input: String, maxBytes: Int): ByteArray {
        val raw = input.toByteArray(StandardCharsets.UTF_8)
        if (raw.size <= maxBytes) return raw
        var len = maxBytes
        while (len > 0 && (raw[len].toInt() and 0xC0) == 0x80) {
            len--
        }
        return raw.copyOf(len)
    }

    @SuppressLint("MissingPermission")
    private fun restartBleAdvertisingOnly(retryAttempt: Int = 0) {
        val gen = if (retryAttempt == 0) bleAdvRetryGen.incrementAndGet() else bleAdvRetryGen.get()
        synchronized(bleWakeLock) {
            // Advertise only while receiving is enabled.
            if (!_running.value || !_bluetoothEnabled.value) {
                bleAdvRetryGen.incrementAndGet()
                stopBleAdvertisingOnly()
                return
            }
            try {
                val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val advertiser = bm?.adapter?.bluetoothLeAdvertiser ?: return
                bleAdvertiser = advertiser
                val peerPsm = localBlePsm
                if (peerPsm <= 0) return
                if (retryAttempt == 0 && activeAdvertiseCallbacks.isNotEmpty() && lastAdvertisedPsm == peerPsm) {
                    return
                }
                val stoppedPrev = stopBleAdvertisingOnly()
                if (stoppedPrev && retryAttempt == 0) {
                    // Let the Android Bluetooth stack finish tearing down the prior slot before re-registering.
                    scope.launch(Dispatchers.IO) {
                        kotlinx.coroutines.delay(150L)
                        if (bleAdvRetryGen.get() == gen && _running.value && _bluetoothEnabled.value && !transferMutex.isLocked) {
                            restartBleAdvertisingOnly(retryAttempt = 1)
                        }
                    }
                    return
                }

                val settings = AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                    .setConnectable(true)
                    .build()

                // Primary AdvertiseData: 0xCAFE ServiceData carries only the 2-byte PSM. The device
                // name is deliberately NOT advertised; the Mac learns it after connecting (PONG / GATT).
                val svcPayload = ByteArray(2).also { buf ->
                    buf[0] = (peerPsm and 0xFF).toByte()
                    buf[1] = ((peerPsm ushr 8) and 0xFF).toByte()
                }
                val data = AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .addServiceData(P2P_BLE_DATA_UUID, svcPayload)
                    .build()

                // Scan Response: 128-bit P2P_BLE_SERVICE_UUID (18B <= 31B!)
                val scanResponse = AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .addServiceUuid(ParcelUuid(P2P_BLE_SERVICE_UUID))
                    .build()

                lateinit var cb: AdvertiseCallback
                cb = object : AdvertiseCallback() {
                    override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                        lastAdvertisedPsm = peerPsm
                        log("BLE P2P active (psm=$peerPsm, name=$deviceName)")
                        val p2pSsid = wifiDirectCreds.substringBefore('\t').ifEmpty { "5GHz P2P Ready" }
                        _p2pStatus.value = "BLE PSM $peerPsm • $p2pSsid"
                        refreshLocalAddresses()
                    }

                    override fun onStartFailure(errorCode: Int) {
                        synchronized(activeAdvertiseCallbacks) {
                            activeAdvertiseCallbacks.remove(cb)
                        }
                        if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return
                        log("BLE advertise warning (code $errorCode)")
                        if (retryAttempt < 4 && bleAdvRetryGen.get() == gen && _running.value && _bluetoothEnabled.value && !transferMutex.isLocked) {
                            val delayMs = when (retryAttempt) {
                                0, 1 -> 450L
                                2 -> 1200L
                                3 -> 2500L
                                else -> 5000L
                            }
                            scope.launch(Dispatchers.IO) {
                                kotlinx.coroutines.delay(delayMs)
                                if (bleAdvRetryGen.get() == gen && _running.value && _bluetoothEnabled.value && !transferMutex.isLocked) {
                                    restartBleAdvertisingOnly(retryAttempt = retryAttempt + 1)
                                }
                            }
                        }
                    }
                }
                activeAdvertiseCallbacks.add(cb)
                advertiser.startAdvertising(settings, data, scanResponse, cb)
            } catch (t: Throwable) {
                log("BLE advertise error: ${t.message}")
            }
        }
    }

    private fun nudgeLanDiscoveryAfterNetworkChange() {
        if (!_running.value) return
        refreshLocalNetCacheIfNeeded(force = true)
        if (actualHttpsPort > 0) {
            broadcastDesktopDiscoveryBeacon()
        }
        lanMdnsDiscovery?.let { mdns ->
            mdns.ensureDiscoveryRunning(
                includeLocalSend = localSendInteropEnabled,
                includeQuickShare = quickShareInteropEnabled
            )
            if (localSendInteropEnabled) {
                localSendEngine?.currentDeviceInfo()?.let { mdns.startLocalSendAdvertising(it) }
            }
            if (quickShareInteropEnabled) {
                quickShareServer?.let { srv ->
                    mdns.startQuickShareAdvertising(
                        endpointId = srv.endpointId,
                        deviceName = deviceName,
                        port = srv.boundPort,
                        deviceType = QuickShareMdns.DeviceType.PHONE
                    )
                }
            }
        }
        if (localSendInteropEnabled) {
            localSendEngine?.announceMulticast(announce = true)
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScanOnly() {
        try {
            val sc = bleScanner
            val scb = bleScanCallback
            if (sc != null && scb != null) {
                sc.stopScan(scb)
            }
        } catch (_: Throwable) {
        }
        bleScanCallback = null
    }

    @SuppressLint("MissingPermission")
    private fun restartBleScanOnly(lowLatencyBurst: Boolean = true) {
        synchronized(bleWakeLock) {
            if (!_running.value) {
                stopBleScanOnly()
                return
            }
            val nowMs = System.currentTimeMillis()
            if (bleScanCallback != null &&
                ((lowLatencyBurst == bleScanCurrentLowLatency && (nowMs - bleScanLastStartedMs) < 12_000L) ||
                    (lowLatencyBurst && (nowMs - bleScanLastStartedMs) < 7_000L))
            ) {
                return
            }
            try {
                val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val scanner = bm?.adapter?.bluetoothLeScanner ?: return
                bleScanner = scanner
                stopBleScanOnly()

                val filters = listOf(
                    ScanFilter.Builder()
                        .setServiceUuid(ParcelUuid(MAC_BLE_SERVICE_UUID))
                        .build(),
                    ScanFilter.Builder()
                        .setServiceData(MAC_BLE_DATA_UUID, ByteArray(0), ByteArray(0))
                        .build(),
                    ScanFilter.Builder()
                        .setServiceUuid(NearbyQuickShareController.COPRESENCE_PARCEL_UUID)
                        .build(),
                    ScanFilter.Builder()
                        .setServiceData(NearbyQuickShareController.COPRESENCE_PARCEL_UUID, ByteArray(0), ByteArray(0))
                        .build()
                )
                val scanMode = if (lowLatencyBurst) {
                    ScanSettings.SCAN_MODE_LOW_LATENCY
                } else {
                    ScanSettings.SCAN_MODE_BALANCED
                }
                val scanSettings = ScanSettings.Builder()
                    .setScanMode(scanMode)
                    .build()
                val scb = object : ScanCallback() {
                    override fun onScanResult(callbackType: Int, result: ScanResult) {
                        try {
                            if (_running.value) {
                                handleMacBleScanResult(result)
                                if (quickShareInteropEnabled) {
                                    nearbyQuickShareController.handleScanResult(result)
                                }
                            }
                        } catch (_: SecurityException) {
                            refreshSystemReadiness()
                        }
                    }

                    override fun onBatchScanResults(results: MutableList<ScanResult>) {
                        for (r in results) onScanResult(0, r)
                    }

                    override fun onScanFailed(errorCode: Int) {
                        log("BLE scan failed (code $errorCode)")
                        synchronized(bleWakeLock) {
                            if (bleScanCallback === this) {
                                bleScanCallback = null
                            }
                        }
                    }
                }
                scanner.startScan(filters, scanSettings, scb)
                bleScanCallback = scb
                bleScanLastStartedMs = nowMs
                bleScanCurrentLowLatency = lowLatencyBurst
                if (lowLatencyBurst) {
                    val burstId = bleScanBurstGen.incrementAndGet()
                    scope.launch(Dispatchers.IO) {
                        kotlinx.coroutines.delay(15_000L)
                        if (_running.value && bleScanBurstGen.get() == burstId) {
                            restartBleScanOnly(lowLatencyBurst = false)
                        }
                    }
                }
            } catch (t: Throwable) {
                log("BLE scan warning: ${t.message}")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun resolveMacGattPsm(dev: BluetoothDevice, timeoutMs: Long = 4_000L): Int {
        val result = CompletableDeferred<Int>()
        var gatt: BluetoothGatt? = null
        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    result.complete(0)
                    runCatching { g.close() }
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    if (!runCatching { g.discoverServices() }.getOrDefault(false)) {
                        result.complete(0)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    result.complete(0)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    result.complete(0)
                    return
                }
                val svc = g.getService(MAC_BLE_SERVICE_UUID)
                val ch = svc?.getCharacteristic(MAC_BLE_PSM_CHAR_UUID)
                if (ch == null || !runCatching { g.readCharacteristic(ch) }.getOrDefault(false)) {
                    result.complete(0)
                }
            }

            @Deprecated("Deprecated in Java")
            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS && characteristic.uuid == MAC_BLE_PSM_CHAR_UUID) {
                    val v = characteristic.value
                    val psm = if (v != null && v.size >= 2) {
                        (v[0].toInt() and 0xFF) or ((v[1].toInt() and 0xFF) shl 8)
                    } else 0
                    result.complete(psm)
                } else {
                    result.complete(0)
                }
            }

            override fun onCharacteristicRead(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                if (status == BluetoothGatt.GATT_SUCCESS && characteristic.uuid == MAC_BLE_PSM_CHAR_UUID && value.size >= 2) {
                    val psm = (value[0].toInt() and 0xFF) or ((value[1].toInt() and 0xFF) shl 8)
                    result.complete(psm)
                } else {
                    result.complete(0)
                }
            }
        }
        return try {
            @Suppress("DEPRECATION")
            val connectedGatt = dev.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE)
            gatt = connectedGatt
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { result.await() } ?: 0
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun upsertLiveBleMacPeer(
        dev: BluetoothDevice,
        displayMacName: String,
        psm: Int,
        rssi: Int,
        now: Long
    ) {
        val addrKey = dev.address.lowercase(Locale.US)
        val peerId = "ble-$addrKey"
        val peerDisplayLabel = if (psm > 0) "$displayMacName (PSM $psm)" else displayMacName
        val existing = discoveredPeersMap[peerId]
        val peerChanged = existing == null || existing.host != "ble://${dev.address}" || existing.port != psm
        val blePeer = GlideDropPeer(
            id = peerId,
            name = peerDisplayLabel,
            host = "ble://${dev.address}",
            port = psm,
            rssi = rssi,
            transport = "5GHz P2P • BLE",
            lastSeenMs = now
        )
        bleDevicesByAddress[dev.address] = dev
        discoveredPeersMap.remove("ping-$addrKey")
        discoveredPeersMap.entries.removeIf { (k, p) ->
            ((k.startsWith("ble-") || k.startsWith("ping-")) && k != peerId) ||
                shouldRemoveDesktopPeerOnLiveBle(k, p.name)
        }
        discoveredPeersMap[peerId] = blePeer
        syncDiscoveredPeersFlow()
        if (peerChanged) {
            log("Discovered live peer over BLE: $displayMacName (${dev.address}, psm=$psm, rssi=$rssi dBm)")
            saveDirectSharePeer(displayMacName)
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleMacBleScanResult(result: ScanResult) {
        val dev = result.device ?: return
        val record = result.scanRecord ?: return
        val name = record.deviceName ?: dev.name ?: ""
        val uuids = record.serviceUuids.orEmpty().map { it.uuid }
        val macDataBytes = record.getServiceData(MAC_BLE_DATA_UUID)
        val parsed = parseMacBleAdvertisement(uuids, macDataBytes, name)
        if (!parsed.hasMacService) return

        val displayMacName = learnedMacName ?: parsed.displayName
        val now = System.currentTimeMillis()

        if (shouldRefreshMacPeerWithoutGatt(parsed.psm)) {
            bleMacDevice = dev
            bleMacPsm = parsed.psm
            lastExplicitBleMacAdvAtMs = now
            upsertLiveBleMacPeer(dev, displayMacName, parsed.psm, result.rssi, now)
            return
        }

        // Ignore cached / macOS Overflow Area advertisements (psm == 0) unless GATT confirms
        // the Mac's primary GATT service is actively published right now.
        if ((now - lastGattProbeAtMs) >= 2_500L && gattPsmResolveInFlight.compareAndSet(false, true)) {
            lastGattProbeAtMs = now
            scope.launch(Dispatchers.IO) {
                try {
                    val gattPsm = resolveMacGattPsm(dev, timeoutMs = 3_500L)
                    val probeNow = System.currentTimeMillis()
                    if (gattPsm > 0 && _running.value) {
                        bleMacDevice = dev
                        bleMacPsm = gattPsm
                        lastExplicitBleMacAdvAtMs = probeNow
                        upsertLiveBleMacPeer(dev, displayMacName, gattPsm, result.rssi, probeNow)
                    } else if ((probeNow - lastExplicitBleMacAdvAtMs) > 8_000L) {
                        val addrKey = dev.address.lowercase(Locale.US)
                        if (bleMacDevice?.address == dev.address) {
                            bleMacPsm = 0
                            bleMacDevice = null
                        }
                        bleDevicesByAddress.remove(dev.address)
                        val removed = discoveredPeersMap.remove("ble-$addrKey") != null
                        if (removed) {
                            syncDiscoveredPeersFlow()
                            log("Mac BLE service unpublished (overflow scan only, GATT PSM=0) — removed offline peer")
                        }
                    }
                } catch (_: SecurityException) {
                    refreshSystemReadiness()
                } finally {
                    gattPsmResolveInFlight.set(false)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun acceptBleL2capLoop(srv: BluetoothServerSocket) = withContext(Dispatchers.IO) {
        while (_running.value) {
            val sock = try {
                srv.accept()
            } catch (_: Throwable) {
                break
            }
            if (activeL2capConnections.incrementAndGet() > MAX_CONCURRENT_L2CAP_CONNECTIONS) {
                activeL2capConnections.decrementAndGet()
                log("BLE L2CAP connection cap reached ($MAX_CONCURRENT_L2CAP_CONNECTIONS) — closing new connection")
                runCatching { sock.close() }
                continue
            }
            scope.launch {
                try {
                    handleBleL2capConnection(sock)
                } finally {
                    activeL2capConnections.decrementAndGet()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startWifiDirectGroup() {
        if (!_running.value || !_permissionsGranted.value || !wifiGroupStarting.compareAndSet(false, true)) return
        val generation = wifiGroupGeneration.get()
        try {
            val mgr = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
                ?: throw IOException("Wi-Fi Direct manager unavailable")
            val ch = wifiP2pChannel ?: mgr.initialize(context, Looper.getMainLooper(), null)
                ?: throw IOException("Wi-Fi Direct channel unavailable")
            wifiP2pManager = mgr
            wifiP2pChannel = ch

            fun publishGroupReady(group: WifiP2pGroup) {
                if (!_running.value || generation != wifiGroupGeneration.get()) return
                val ssid = group.networkName ?: return
                val pass = group.passphrase ?: return
                if (ssid.isEmpty() || pass.isEmpty()) return
                activeGroupSsid = ssid
                activeGroupPassphrase = pass
                val groupIface = runCatching { group.`interface` }.getOrNull()
                if (!groupIface.isNullOrBlank()) {
                    activeP2pInterfaceName = groupIface
                }
                startEmbeddedProxy()
                val groupFreq = runCatching { group.frequency }.getOrDefault(0)
                val resolved = resolveWifiDirectGoInterface(mgr, ch, groupInterface = groupIface) { resolvedIp, _ ->
                    if (generation != wifiGroupGeneration.get()) return@resolveWifiDirectGoInterface
                    val httpsPort = currentHttpsPort()
                    val creds = "$ssid\t$pass\t$resolvedIp\t$httpsPort"
                    if (wifiDirectCreds != creds) {
                        wifiDirectCreds = creds
                        val psm = localBlePsm
                        _p2pStatus.value = "5GHz P2P ($ssid) • BLE PSM $psm"
                        log("5GHz Wi-Fi Direct P2P Ready (port=$httpsPort, freq=${groupFreq}MHz, cidr=$activeP2pNetworkCidr)")
                        refreshLocalAddresses()
                    }
                }
                if (resolved != null && hasResolvedActualGoIp && generation == wifiGroupGeneration.get()) {
                    val (goIp, _) = resolved
                    val httpsPort = currentHttpsPort()
                    val creds = "$ssid\t$pass\t$goIp\t$httpsPort"
                    if (wifiDirectCreds != creds) {
                        wifiDirectCreds = creds
                        val psm = localBlePsm
                        _p2pStatus.value = "5GHz P2P ($ssid) • BLE PSM $psm"
                        log("5GHz Wi-Fi Direct P2P Ready (port=$httpsPort, freq=${groupFreq}MHz, cidr=$activeP2pNetworkCidr)")
                        refreshLocalAddresses()
                    }
                }
            }

            fun pollGroupInfo() {
                scope.launch {
                    repeat(WIFI_GROUP_READY_TIMEOUT_MS / 150) {
                        kotlinx.coroutines.delay(150)
                        if (generation != wifiGroupGeneration.get()) return@launch
                        try {
                            mgr.requestGroupInfo(ch) { group ->
                                if (group != null && group.isGroupOwner) {
                                    publishGroupReady(group)
                                }
                            }
                        } catch (_: SecurityException) {
                            if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false)
                            refreshSystemReadiness()
                            return@launch
                        }
                        if (wifiDirectCreds.isNotEmpty() && hasResolvedActualGoIp) {
                            if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false)
                            return@launch
                        }
                    }
                    if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false)
                }
            }

            mgr.requestGroupInfo(ch) { existing ->
                if (generation != wifiGroupGeneration.get()) return@requestGroupInfo
                try {
                    val preferredFreq = selectPreferred5GhzP2pFrequencyMhz(resolveCurrentStaWifiFrequencyMhz())

                    fun makeLegacyListener(): WifiP2pManager.ActionListener = object : WifiP2pManager.ActionListener {
                        override fun onSuccess() { if (generation == wifiGroupGeneration.get()) pollGroupInfo() }
                        override fun onFailure(r2: Int) {
                            if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false)
                            log("Wi-Fi Direct createGroup status: $r2")
                        }
                    }

                    fun createBandFallbackGroup(reason: String? = null) {
                        if (generation != wifiGroupGeneration.get()) return
                        val bandMsg = if (reason != null) " ($reason)" else ""
                        log("Creating 5GHz Wi-Fi Direct group (band=5GHz)$bandMsg")
                        val listener = object : WifiP2pManager.ActionListener {
                            override fun onSuccess() {
                                if (generation == wifiGroupGeneration.get()) pollGroupInfo()
                            }
                            override fun onFailure(r: Int) {
                                if (generation != wifiGroupGeneration.get()) return
                                runCatching { mgr.createGroup(ch, makeLegacyListener()) }
                                    .onFailure { if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false) }
                            }
                        }
                        val bandCfg = WifiP2pConfig.Builder()
                            .setNetworkName("DIRECT-" + randomAlphanumeric(2) + "-" + randomAlphanumeric(8))
                            .setPassphrase(randomAlphanumeric(16))
                            .enablePersistentMode(false)
                            .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                            .build()
                        runCatching { mgr.createGroup(ch, bandCfg, listener) }
                            .onFailure { if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false) }
                    }

                    fun createNewGroup() {
                        if (generation != wifiGroupGeneration.get()) return
                        if (preferredFreq != null) {
                            log("Creating 5GHz Wi-Fi Direct group (SCC freq=${preferredFreq}MHz)")
                            val sccListener = object : WifiP2pManager.ActionListener {
                                override fun onSuccess() {
                                    if (generation == wifiGroupGeneration.get()) pollGroupInfo()
                                }
                                override fun onFailure(reason: Int) {
                                    if (generation != wifiGroupGeneration.get()) return
                                    createBandFallbackGroup("SCC freq=${preferredFreq}MHz failed: $reason")
                                }
                            }
                            // setGroupOperatingBand and setGroupOperatingFrequency are mutually exclusive on WifiP2pConfig.Builder.
                            val sccCfg = WifiP2pConfig.Builder()
                                .setNetworkName("DIRECT-" + randomAlphanumeric(2) + "-" + randomAlphanumeric(8))
                                .setPassphrase(randomAlphanumeric(16))
                                .enablePersistentMode(false)
                                .setGroupOperatingFrequency(preferredFreq)
                                .build()
                            runCatching { mgr.createGroup(ch, sccCfg, sccListener) }
                                .onFailure { if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false) }
                        } else {
                            createBandFallbackGroup()
                        }
                    }

                    if (existing != null && existing.isGroupOwner && !existing.networkName.isNullOrEmpty() && !existing.passphrase.isNullOrEmpty()) {
                        val existingFreq = runCatching { existing.frequency }.getOrDefault(0)
                        if (!isTransferInProgress && preferredFreq != null && existingFreq > 0 && existingFreq != preferredFreq) {
                            log("Removing stale MCC Wi-Fi Direct group (${existing.networkName} at ${existingFreq}MHz != STA ${preferredFreq}MHz) to recreate SCC group")
                            runCatching {
                                mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                                    override fun onSuccess() { createNewGroup() }
                                    override fun onFailure(reason: Int) { createNewGroup() }
                                })
                            }.onFailure { createNewGroup() }
                        } else {
                            publishGroupReady(existing)
                            wifiGroupStarting.set(false)
                        }
                    } else {
                        createNewGroup()
                    }
                } catch (t: Throwable) {
                    if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false)
                    log("Wi-Fi Direct group setup fallback: ${t.message}")
                }
            }
        } catch (t: Throwable) {
            if (generation == wifiGroupGeneration.get()) wifiGroupStarting.set(false)
            log("Wi-Fi Direct init warning: ${t.message}")
        }
    }

    private fun randomAlphanumeric(length: Int): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        return buildString(length) { repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) } }
    }

    @SuppressLint("MissingPermission")
    private fun stopWifiDirectGroup() {
        wifiGroupGeneration.incrementAndGet()
        wifiGroupStarting.set(false)
        incomingWifiHandshakePending = false
        trackedP2pNetwork = null
        stopEmbeddedProxy()
        try {
            val mgr = wifiP2pManager ?: (context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager)
            val ch = wifiP2pChannel ?: mgr?.initialize(context, Looper.getMainLooper(), null)
            if (mgr != null && ch != null) {
                wifiP2pManager = mgr
                wifiP2pChannel = ch
                mgr.removeGroup(ch, null)
            }
        } catch (_: Throwable) {
        }
        synchronized(p2pStateLock) {
            wifiDirectCreds = ""
            activeGroupSsid = ""
            activeGroupPassphrase = ""
            activeWifiDirectGoIp = ""
            activeWifiDirectPrefixLen = 0
            activeP2pNetworkCidr = ""
            activeP2pInterfaceName = null
            hasResolvedActualGoIp = false
        }
        clearLastMacSessionState()
        clearIncomingSessionTokens()
        if (localBlePsm > 0) {
            _p2pStatus.value = "BLE PSM $localBlePsm • 5GHz On-Demand Ready"
        }
        refreshLocalAddresses()
    }

    private fun startEmbeddedProxy() {
        if (!shareCellularInternet) return
        if (embeddedProxyServer?.running == true) return
        try {
            val proxy = EmbeddedProxyServer(
                context = context,
                port = 0,
                logger = { msg -> log(msg) },
                allowedP2pSubnetsProvider = { activeP2pSubnets() },
                allowLoopbackClients = false
            )
            if (proxy.start()) {
                embeddedProxyServer = proxy
                _proxyActualPortFlow.value = proxy.actualPort
                log("5GHz Wi-Fi Direct Dual-Protocol Proxy active (0.0.0.0:${proxy.actualPort})")
                refreshLocalAddresses()
            }
        } catch (t: Throwable) {
            log("EmbeddedProxyServer error: ${t.message}")
        }
    }

    private fun stopEmbeddedProxy() {
        try {
            embeddedProxyServer?.stop()
        } catch (_: Throwable) {
        }
        embeddedProxyServer = null
        _proxyActualPortFlow.value = 0
        refreshLocalAddresses()
    }

    private suspend fun ensureWifiDirectCreds(): String {
        wifiTeardownJob?.cancel()
        if (wifiDirectCreds.isNotEmpty()) {
            val generation = wifiGroupGeneration.get()
            val currentGroup = withTimeoutOrNull(2_000L) {
                suspendCancellableCoroutine<WifiP2pGroup?> { continuation ->
                    val mgr = wifiP2pManager
                    val ch = wifiP2pChannel
                    if (mgr == null || ch == null) {
                        continuation.resume(null)
                    } else {
                        try {
                            requestWifiDirectGroupInfo(
                                mgr = mgr,
                                ch = ch,
                                onDenied = {
                                    if (continuation.isActive) continuation.resume(null)
                                }
                            ) { group ->
                                if (continuation.isActive) continuation.resume(group)
                            }
                        } catch (_: Exception) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                }
            }
            val groupStillActive = generation == wifiGroupGeneration.get() && currentGroup?.isGroupOwner == true &&
                currentGroup.networkName == activeGroupSsid && currentGroup.passphrase == activeGroupPassphrase &&
                currentGroup.`interface` == activeP2pInterfaceName &&
                findP2pInterfaceAddress(preferredIfaceName = currentGroup.`interface`)?.first == activeWifiDirectGoIp
            if (!groupStillActive) {
                stopWifiDirectGroup()
                kotlinx.coroutines.delay(450)
            }
        }
        if (wifiDirectCreds.isNotEmpty() && hasResolvedActualGoIp && activeWifiDirectGoIp.isNotBlank()) {
            if (shareCellularInternet && embeddedProxyServer?.running != true) {
                startEmbeddedProxy()
            }
            return wifiDirectCreds
        }
        // One group-ready budget (WIFI_GROUP_READY_TIMEOUT_MS) shared by every start attempt.
        // A group that is still starting is never stopped here; the caller replies PENDING instead.
        var waited = 0
        for (attempt in 1..2) {
            if (transferCancelled) return ""
            // startWifiDirectGroup is a no-op while a start is already in flight.
            startWifiDirectGroup()
            while ((activeGroupSsid.isEmpty() || activeGroupPassphrase.isEmpty()) &&
                (wifiGroupStarting.get() || waited == 0) && waited < 20_000
            ) {
                if (transferCancelled) return ""
                kotlinx.coroutines.delay(200)
                waited += 200
            }
            if (activeGroupSsid.isNotEmpty() && activeGroupPassphrase.isNotEmpty()) break
            if (waited >= 20_000) break
        }
        if (activeGroupSsid.isNotEmpty() && activeGroupPassphrase.isNotEmpty() && !hasResolvedActualGoIp) {
            var goWait = 0
            while (!hasResolvedActualGoIp && goWait < 2_000) {
                if (transferCancelled) return ""
                val resolved = resolveWifiDirectGoInterface()
                if (resolved != null && hasResolvedActualGoIp) break
                kotlinx.coroutines.delay(150)
                goWait += 150
            }
        }
        if (!hasResolvedActualGoIp || activeWifiDirectGoIp.isBlank() || activeGroupSsid.isEmpty() || activeGroupPassphrase.isEmpty()) {
            return ""
        }
        val expectedCreds = "$activeGroupSsid\t$activeGroupPassphrase\t$activeWifiDirectGoIp\t${currentHttpsPort()}"
        if (wifiDirectCreds != expectedCreds) {
            wifiDirectCreds = expectedCreds
        }
        if (shareCellularInternet && embeddedProxyServer?.running != true) {
            startEmbeddedProxy()
        }
        return wifiDirectCreds
    }

    fun getLocalTlsFingerprint(): String {
        cachedLocalTlsFingerprint?.let { if (it.isNotEmpty()) return it }
        return try {
            val ks = getOrCreateIdentityKeyStore()
            val cert = ks.getCertificate(KEYSTORE_ALIAS) as? X509Certificate ?: return ""
            sha256FingerprintHex(cert).also { cachedLocalTlsFingerprint = it }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun signW2p2IdentityProofLocal(
        version: Int,
        pubB64: String,
        tlsFp: String,
        sessionIdHex: String,
        domain: String = W2P2_ID_PROOF_DOMAIN
    ): Pair<String, String>? {
        return runCatching {
            val ks = getOrCreateIdentityKeyStore()
            val privKey = ks.getKey(KEYSTORE_ALIAS, null) as? PrivateKey ?: return null
            val cert = ks.getCertificate(KEYSTORE_ALIAS) as? X509Certificate ?: return null
            val msg = "$domain\n$version\n$pubB64\n${normalizeTlsFingerprint(tlsFp)}\n${sessionIdHex.lowercase(Locale.US)}"
            val sigBytes = Signature.getInstance("SHA256withECDSA").run {
                initSign(privKey)
                update(msg.toByteArray(StandardCharsets.UTF_8))
                sign()
            }
            Base64.getEncoder().encodeToString(cert.encoded) to Base64.getEncoder().encodeToString(sigBytes)
        }.getOrNull()
    }

    private fun encryptBlePayload(plain: ByteArray, sessionKey: ByteArray): ByteArray {
        require(sessionKey.size == 32) { "BLE E2EE requires a 256-bit ephemeral session key" }
        return GlideDropProtocolCore.encryptAesGcm(plain, sessionKey)
    }

    private suspend fun receiveArchiveToDownloads(
        input: InputStream,
        sender: String,
        approvedFiles: List<GlideDropCodec.ApprovedFile>,
        maxExpandedBytes: Long = Long.MAX_VALUE,
        publicationTimeoutMs: Long = 240_000L,
        onFileExtracted: ((Int) -> Unit)? = null
    ): List<ReceivedItem> {
        val resolver = context.contentResolver
        val inserted = Collections.synchronizedList(ArrayList<Uri>())
        val items = ArrayList<ReceivedItem>()
        val publicationJob = currentCoroutineContext()[Job]
        val sessionSocket = activeTransferSocket
        var heartbeat: Job? = null
        fun checkStreamActive() {
            publicationJob?.ensureActive()
            if (transferCancelled) throw IOException("Transfer cancelled")
        }
        fun wrapIncomingFileOutputStream(
            rawOut: OutputStream,
            sizeBytes: Long,
            minBufferBytes: Int
        ): OutputStream {
            val onClosed = {
                if (activePublicationStream === rawOut) activePublicationStream = null
            }
            if (sizeBytes >= ASYNC_WRITE_BEHIND_MIN_BYTES) {
                return AsyncWriteBehindOutputStream(rawOut, onCloseFinally = onClosed)
            }
            val bufCap = minOf(1_048_576, sizeBytes.coerceAtLeast(minBufferBytes.toLong()).toInt())
            return object : BufferedOutputStream(rawOut, bufCap) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        onClosed()
                    }
                }
            }
        }
        val downloadsVolumeProbe = runCatching {
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        }.getOrNull()
        val hasTreeRoot = approvedFiles.any { it.isTreeRoot }
        val declaredTreeFiles = approvedFiles.sumOf { if (it.isTreeRoot) (it.treeFileCount ?: 1L) else 0L }
        val useLargeTreeZip = hasTreeRoot && shouldArchiveLargeTreeToZip(declaredTreeFiles)
        val glideDropDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "GlideDrop")
        if (useLargeTreeZip) {
            runCatching { glideDropDir.mkdirs() }
            val distinctBases = approvedFiles.filter { it.isTreeRoot }
                .map { GlideDropCodec.safeFileName(it.name) }
                .distinct()
            val zipStem = if (distinctBases.size == 1) distinctBases.first() else "GlideDrop_Folders"
            var suffix = 0
            var zipFileName: String
            while (true) {
                val candidate = if (suffix == 0) "$zipStem.zip" else "$zipStem ($suffix).zip"
                val relPrefix = "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop"
                val mediaExists = runCatching {
                    resolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Downloads._ID),
                        "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                        arrayOf(candidate, "$relPrefix%"),
                        null
                    )?.use { it.moveToFirst() } ?: false
                }.getOrDefault(false)
                if (!File(glideDropDir, candidate).exists() && !mediaExists) {
                    zipFileName = candidate
                    break
                }
                suffix++
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, zipFileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val zipUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Cannot create Downloads archive for $zipFileName")
            inserted.add(zipUri)
            var rawZipOut: OutputStream? = null
            var zipOut: ZipOutputStream? = null
            val emittedZipDirs = HashSet<String>()
            val usedZipEntryNames = HashSet<String>()
            var totalFiles = 0
            var totalBytes = 0L
            val totalExtractedFiles = AtomicInteger(0)
            try {
                rawZipOut = resolver.openOutputStream(zipUri, "w")
                    ?: throw IOException("Cannot open Downloads archive for $zipFileName")
                activePublicationStream = rawZipOut
                zipOut = openZeroCompressionZipStream(AsyncWriteBehindOutputStream(rawZipOut))
                val zos = zipOut
                GlideDropCodec.extractDvzipCpioStreaming(
                    rawIn = input,
                    maxExpandedBytes = maxExpandedBytes,
                    availableStorageBytes = {
                        val dir = downloadsVolumeProbe ?: context.filesDir
                        GlideDropCodec.availableStorageBytes(dir, context)
                    },
                    approvedFiles = approvedFiles,
                    checkCancelled = ::checkStreamActive,
                    trackHandlesForRollback = false,
                    onDirectory = { relDir ->
                        val dirEntry = relDir.trim('/')
                        if (dirEntry.isNotEmpty() && emittedZipDirs.add(dirEntry)) {
                            val dirZipPath = "$dirEntry/"
                            if (usedZipEntryNames.add(dirZipPath)) {
                                zos.putNextEntry(ZipEntry(dirZipPath))
                                zos.closeEntry()
                            }
                        }
                    },
                    openEntryOutput = { spec ->
                        checkStreamActive()
                        val rawEntry = spec.name.trimStart('/')
                        val entryPath = if (usedZipEntryNames.add(rawEntry)) {
                            rawEntry
                        } else {
                            val dot = rawEntry.lastIndexOf('.')
                            val slash = rawEntry.lastIndexOf('/')
                            val dedup = if (dot > slash + 1) {
                                "${rawEntry.substring(0, dot)}_$totalFiles${rawEntry.substring(dot)}"
                            } else {
                                "${rawEntry}_$totalFiles"
                            }
                            usedZipEntryNames.add(dedup)
                            dedup
                        }
                        try {
                            zos.putNextEntry(ZipEntry(entryPath))
                        } catch (_: ZipException) {
                            val alt = "${entryPath}_dup$totalFiles"
                            usedZipEntryNames.add(alt)
                            zos.putNextEntry(ZipEntry(alt))
                        }
                        totalFiles++
                        totalBytes += spec.sizeBytes
                        onFileExtracted?.invoke(totalExtractedFiles.incrementAndGet())
                        val entryClosed = AtomicBoolean(false)
                        val entryOut = object : OutputStream() {
                            override fun write(b: Int) {
                                zos.write(b)
                            }
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                if (len > 0) zos.write(b, off, len)
                            }
                            override fun flush() {}
                            override fun close() {
                                if (entryClosed.compareAndSet(false, true)) {
                                    zos.closeEntry()
                                }
                            }
                        }
                        zipUri to entryOut
                    }
                )
                val drainBuffer = ByteArray(65_536)
                while (input.read(drainBuffer) != -1) {
                    checkStreamActive()
                }
                zos.finish()
                zos.close()
                zipOut = null
                rawZipOut = null
                activePublicationStream = null
                checkStreamActive()
                val updated = resolver.update(
                    zipUri,
                    ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                    null,
                    null
                )
                if (updated != 1) throw IOException("Cannot publish Downloads archive $zipFileName")
                inserted.remove(zipUri)
                log("Saved large folder archive to Downloads/GlideDrop/$zipFileName ($totalFiles files, ${formatBytes(totalBytes)})")
                return listOf(
                    ReceivedItem(
                        title = "$zipFileName ($totalFiles files)",
                        pathOrUrl = zipUri.toString(),
                        isUrl = false,
                        sizeBytes = totalBytes,
                        isOutgoing = false,
                        peerName = sender
                    )
                )
            } catch (t: Throwable) {
                runCatching { zipOut?.close() }
                runCatching { rawZipOut?.close() }
                activePublicationStream = null
                clearProgressNotification()
                scope.launch(Dispatchers.IO) {
                    runCatching { resolver.delete(zipUri, null, null) }
                }
                throw t
            } finally {
                withContext(NonCancellable) {
                    if (activePublicationStream === rawZipOut) activePublicationStream = null
                }
            }
        }
        val uniqueRootMap = LinkedHashMap<String, String>()
        val treeRootCounts = LinkedHashMap<String, Int>()
        val treeRootBytes = LinkedHashMap<String, Long>()
        val treeRootFirstUri = LinkedHashMap<String, Uri>()
        var useDirectTreeIo = false
        var directWriterPool: ExecutorService? = null
        val firstDirectFile = AtomicReference<File?>(null)
        if (hasTreeRoot) {
            // Probe direct POSIX file writes first: avoids Binder/SQLite per-file stalls on tiny files.
            runCatching { glideDropDir.mkdirs() }
            for (f in approvedFiles) {
                if (!f.isTreeRoot) continue
                val baseRoot = GlideDropCodec.safeFileName(f.name)
                if (uniqueRootMap.containsKey(baseRoot)) continue
                var suffix = 0
                while (true) {
                    val candidate = if (suffix == 0) baseRoot else "$baseRoot ($suffix)"
                    val candidateDir = File(glideDropDir, candidate)
                    val prefix = "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop/$candidate/"
                    val mediaExists = runCatching {
                        resolver.query(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            arrayOf(MediaStore.Downloads._ID),
                            "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                            arrayOf("$prefix%"),
                            null
                        )?.use { it.moveToFirst() } ?: false
                    }.getOrDefault(false)
                    if (!candidateDir.exists() && !mediaExists) {
                        uniqueRootMap[baseRoot] = candidate
                        break
                    }
                    suffix++
                }
            }
            val firstRoot = uniqueRootMap.values.firstOrNull()
            if (firstRoot != null) {
                useDirectTreeIo = runCatching {
                    val testRootDir = File(glideDropDir, firstRoot)
                    testRootDir.mkdirs()
                    val probe = File(testRootDir, ".glidedrop_write_probe")
                    FileOutputStream(probe).use { it.write(1) }
                    probe.delete()
                    testRootDir.isDirectory
                }.getOrDefault(false)
            }
        }
        val createdDirectDirs = ConcurrentHashMap<String, File>()
        val smallFileWritePermits = Semaphore(4_096) // 4 MiB cap in 1 KiB units
        val writerError = AtomicReference<Throwable?>(null)
        val tempNomediaFiles = ArrayList<File>()
        val totalExtractedFiles = AtomicInteger(0)
        if (useDirectTreeIo) {
            directWriterPool = Executors.newFixedThreadPool(4)
            for (uRoot in uniqueRootMap.values.distinct()) {
                val rootDir = File(glideDropDir, uRoot)
                val nomedia = File(rootDir, ".nomedia")
                if (!nomedia.exists()) {
                    runCatching {
                        rootDir.mkdirs()
                        if (nomedia.createNewFile()) tempNomediaFiles.add(nomedia)
                    }
                }
            }
        }
        try {
            GlideDropCodec.extractDvzipCpioStreaming(
                rawIn = input,
                maxExpandedBytes = maxExpandedBytes,
                availableStorageBytes = {
                    val dir = downloadsVolumeProbe ?: context.filesDir
                    GlideDropCodec.availableStorageBytes(dir, context)
                },
                approvedFiles = approvedFiles,
                checkCancelled = ::checkStreamActive,
                trackHandlesForRollback = !hasTreeRoot,
                onDirectory = { relDir ->
                    if (useDirectTreeIo) {
                        val rootSeg = relDir.substringBefore('/')
                        val uRoot = uniqueRootMap[rootSeg]
                        if (uRoot != null) {
                            val mappedDir = if ('/' in relDir) "$uRoot/${relDir.substringAfter('/')}" else uRoot
                            GlideDropCodec.ensureSafeSubdir(glideDropDir, mappedDir, createdDirectDirs)
                        }
                    }
                },
                openEntryOutput = { spec ->
                    checkStreamActive()
                    val mappedName = if (hasTreeRoot && '/' in spec.name) {
                        val rootSeg = spec.name.substringBefore('/')
                        val rest = spec.name.substringAfter('/')
                        val uniqueRoot = uniqueRootMap[rootSeg] ?: rootSeg
                        "$uniqueRoot/$rest"
                    } else {
                        spec.name
                    }
                    if (useDirectTreeIo && '/' in mappedName) {
                        writerError.get()?.let { err -> throw IOException("File write failed: ${err.message}", err) }
                        val slash = mappedName.lastIndexOf('/')
                        val parentRel = mappedName.substring(0, slash)
                        val leafName = mappedName.substring(slash + 1)
                        val parentDir = GlideDropCodec.ensureSafeSubdir(glideDropDir, parentRel, createdDirectDirs)
                        val targetFile = File(parentDir, leafName)
                        val uRoot = mappedName.substringBefore('/')
                        treeRootCounts[uRoot] = (treeRootCounts[uRoot] ?: 0) + 1
                        treeRootBytes[uRoot] = (treeRootBytes[uRoot] ?: 0L) + spec.sizeBytes
                        firstDirectFile.compareAndSet(null, targetFile)
                        onFileExtracted?.invoke(totalExtractedFiles.incrementAndGet())
                        if (spec.sizeBytes <= 262_144L) {
                            val permits = if (spec.sizeBytes <= 0L) {
                                1
                            } else {
                                ((spec.sizeBytes.toInt() + 1023) / 1024).coerceAtLeast(1)
                            }
                            while (!smallFileWritePermits.tryAcquire(permits, 250L, TimeUnit.MILLISECONDS)) {
                                checkStreamActive()
                                writerError.get()?.let { err -> throw IOException("File write failed: ${err.message}", err) }
                            }
                            val closedOnce = AtomicBoolean(false)
                            val initialCap = if (spec.sizeBytes <= 0L) 0 else spec.sizeBytes.toInt().coerceAtLeast(64)
                            val memOut = object : ByteArrayOutputStream(initialCap) {
                                override fun close() {
                                    if (!closedOnce.compareAndSet(false, true)) return
                                    val pool = directWriterPool
                                    if (pool == null || writerError.get() != null) {
                                        smallFileWritePermits.release(permits)
                                        super.close()
                                        return
                                    }
                                    val rawBuf = this.buf
                                    val len = this.count
                                    try {
                                        pool.execute {
                                            try {
                                                FileOutputStream(targetFile).use { fos ->
                                                    if (len > 0) fos.write(rawBuf, 0, len)
                                                }
                                            } catch (t: Throwable) {
                                                writerError.compareAndSet(null, t)
                                            } finally {
                                                smallFileWritePermits.release(permits)
                                            }
                                        }
                                    } catch (t: Throwable) {
                                        smallFileWritePermits.release(permits)
                                        writerError.compareAndSet(null, t)
                                    }
                                    super.close()
                                }
                            }
                            Uri.fromFile(targetFile) to memOut
                        } else {
                            val rawFileOut = FileOutputStream(targetFile)
                            activePublicationStream = rawFileOut
                            val bufferedFileOut = wrapIncomingFileOutputStream(
                                rawOut = rawFileOut,
                                sizeBytes = spec.sizeBytes,
                                minBufferBytes = 65_536
                            )
                            Uri.fromFile(targetFile) to bufferedFileOut
                        }
                    } else {
                        val slash = mappedName.lastIndexOf('/')
                        val parentRel = if (slash > 0) mappedName.substring(0, slash) else ""
                        val leafName = if (slash >= 0) mappedName.substring(slash + 1) else mappedName
                        val mediaRelPath = if (parentRel.isEmpty()) {
                            "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop"
                        } else {
                            "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop/$parentRel"
                        }
                        val ext = leafName.substringAfterLast('.', "").lowercase(java.util.Locale.US)
                        val mime = if (ext.isNotEmpty()) {
                            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                        } else {
                            "application/octet-stream"
                        }
                        val values = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, leafName)
                            put(MediaStore.Downloads.MIME_TYPE, mime)
                            put(MediaStore.Downloads.RELATIVE_PATH, mediaRelPath)
                            if (!hasTreeRoot) {
                                put(MediaStore.Downloads.IS_PENDING, 1)
                            }
                        }
                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: throw IOException("Cannot create Downloads item for $mappedName")
                        if (!hasTreeRoot) {
                            inserted.add(uri)
                        }
                        val rawOut = resolver.openOutputStream(uri, "w")
                            ?: throw IOException("Cannot open Downloads item for $mappedName")
                        activePublicationStream = rawOut
                        val bufferedOut = wrapIncomingFileOutputStream(
                            rawOut = rawOut,
                            sizeBytes = spec.sizeBytes,
                            minBufferBytes = 8_192
                        )
                        onFileExtracted?.invoke(totalExtractedFiles.incrementAndGet())
                        if (hasTreeRoot && '/' in mappedName) {
                            val uRoot = mappedName.substringBefore('/')
                            treeRootCounts[uRoot] = (treeRootCounts[uRoot] ?: 0) + 1
                            treeRootBytes[uRoot] = (treeRootBytes[uRoot] ?: 0L) + spec.sizeBytes
                            treeRootFirstUri.putIfAbsent(uRoot, uri)
                        } else {
                            items.add(
                                ReceivedItem(
                                    title = mappedName,
                                    pathOrUrl = uri.toString(),
                                    isUrl = false,
                                    sizeBytes = spec.sizeBytes,
                                    isOutgoing = false,
                                    peerName = sender
                                )
                            )
                        }
                        uri to bufferedOut
                    }
                },
                onRollbackEntry = { uri ->
                    inserted.remove(uri)
                    runCatching { resolver.delete(uri, null, null) }
                }
            )
            // Validate the transport terminator before publishing; CPIO ends before HTTP chunk framing does.
            val drainBuffer = ByteArray(65_536)
            while (input.read(drainBuffer) != -1) {
                checkStreamActive()
            }
            if (useDirectTreeIo && directWriterPool != null) {
                directWriterPool.shutdown()
                val drainDeadline = System.nanoTime() + 120_000_000_000L
                while (!directWriterPool.awaitTermination(250L, TimeUnit.MILLISECONDS)) {
                    checkStreamActive()
                    writerError.get()?.let { err -> throw IOException("File write failed: ${err.message}", err) }
                    if (System.nanoTime() >= drainDeadline) throw IOException("Timed out flushing received folder files")
                }
                writerError.get()?.let { err -> throw IOException("File write failed: ${err.message}", err) }
            }
            if (useDirectTreeIo && tempNomediaFiles.isNotEmpty()) {
                for (nf in tempNomediaFiles) {
                    runCatching { nf.delete() }
                }
            }
            if (hasTreeRoot) {
                if (useDirectTreeIo) {
                    val scanTarget = firstDirectFile.get()?.absolutePath
                        ?: uniqueRootMap.values.firstOrNull()?.let { File(glideDropDir, it).absolutePath }
                    if (scanTarget != null) {
                        runCatching { MediaScannerConnection.scanFile(context, arrayOf(scanTarget), null, null) }
                    }
                }
                for (uRoot in uniqueRootMap.values.distinct()) {
                    val cnt = treeRootCounts[uRoot] ?: 0
                    val tot = treeRootBytes[uRoot] ?: 0L
                    val repUri = treeRootFirstUri[uRoot]
                    val pathStr = if (useDirectTreeIo) {
                        File(glideDropDir, uRoot).canonicalPath
                    } else {
                        repUri?.toString() ?: "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop/$uRoot"
                    }
                    items.add(
                        ReceivedItem(
                            title = if (cnt > 0) "$uRoot/ ($cnt files)" else "$uRoot/ (folder)",
                            pathOrUrl = pathStr,
                            isUrl = false,
                            sizeBytes = tot,
                            isOutgoing = false,
                            peerName = sender
                        )
                    )
                }
                return items
            }
            val deadline = System.nanoTime() + publicationTimeoutMs * 1_000_000L
            val totalBytes = items.sumOf { it.sizeBytes }
            val label = items.firstOrNull()?.title ?: "Incoming files"
            fun checkPublicationActive() {
                publicationJob?.ensureActive()
                if (transferCancelled) throw IOException("Transfer cancelled")
                if (System.nanoTime() >= deadline) throw IOException("Downloads publication timed out")
            }
            checkPublicationActive()
            reportFinalizing(
                label = label,
                total = totalBytes,
                fileCount = maxOf(1, items.size),
                isSending = false,
                phase = "Finalizing in Downloads…",
                peerName = sender
            )
            heartbeat = scope.launch {
                while (isActive) {
                    kotlinx.coroutines.delay(1_000L)
                    if (transferCancelled || System.nanoTime() >= deadline) {
                        runCatching { sessionSocket?.close() }
                        runCatching { activePublicationStream?.close() }
                        break
                    }
                }
            }
            val urisToPublish = synchronized(inserted) { inserted.toList() }
            for (uri in urisToPublish) {
                checkPublicationActive()
                val updated = resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                if (updated != 1) throw IOException("Cannot publish Downloads item")
            }
            checkPublicationActive()
            return items
        } catch (t: Throwable) {
            runCatching { directWriterPool?.shutdownNow() }
            runCatching { activePublicationStream?.close() }
            clearProgressNotification()
            val toDelete = synchronized(inserted) { inserted.toList() }
            if (toDelete.isNotEmpty() || hasTreeRoot) {
                val rootCleanup = uniqueRootMap.values.distinct()
                val directMode = useDirectTreeIo
                scope.launch(Dispatchers.IO) {
                    for (uri in toDelete) runCatching { resolver.delete(uri, null, null) }
                    if (hasTreeRoot) {
                        for (uRoot in rootCleanup) {
                            if (directMode) {
                                runCatching { File(glideDropDir, uRoot).deleteRecursively() }
                            } else {
                                val prefix = "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop/$uRoot/"
                                runCatching {
                                    resolver.delete(
                                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                        "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                                        arrayOf("$prefix%")
                                    )
                                }
                            }
                        }
                    }
                }
            }
            throw t
        } finally {
            withContext(NonCancellable) {
                runCatching { directWriterPool?.shutdownNow() }
                heartbeat?.cancelAndJoin()
                runCatching { activePublicationStream?.close() }
                activePublicationStream = null
            }
        }
    }

    private fun publishCompletedPartialToDownloads(
        partFile: File,
        fileName: String,
        sender: String,
        sessionSocket: Socket? = null
    ): ReceivedItem {
        val resolver = context.contentResolver
        val leafName = GlideDropCodec.safeFileName(fileName)
        val ext = leafName.substringAfterLast('.', "").lowercase(java.util.Locale.US)
        val mime = if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        } else {
            "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, leafName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create Downloads item for $leafName")
        val fileSize = partFile.length()
        try {
            val rawOut = resolver.openOutputStream(uri, "w")
                ?: throw IOException("Cannot open Downloads item for $leafName")
            activePublicationStream = rawOut
            rawOut.use { outStream ->
                partFile.inputStream().use { inStream ->
                    val buf = ByteArray(262_144)
                    while (true) {
                        if (transferCancelled) {
                            runCatching { sessionSocket?.close() }
                            throw IOException("Transfer cancelled")
                        }
                        val n = inStream.read(buf)
                        if (n < 0) break
                        outStream.write(buf, 0, n)
                    }
                    outStream.flush()
                }
            }
            activePublicationStream = null
            if (transferCancelled) throw IOException("Transfer cancelled")
            val updated = resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null,
                null
            )
            if (updated != 1) throw IOException("Cannot publish Downloads item $leafName")
            runCatching { partFile.delete() }
            return ReceivedItem(
                title = leafName,
                pathOrUrl = uri.toString(),
                isUrl = false,
                sizeBytes = fileSize,
                isOutgoing = false,
                peerName = sender
            )
        } catch (t: Throwable) {
            activePublicationStream = null
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun decryptBlePayload(packet: ByteArray, sessionKey: ByteArray): ByteArray {
        require(sessionKey.size == 32) { "BLE E2EE requires a 256-bit ephemeral session key" }
        return GlideDropProtocolCore.decryptAesGcm(packet, sessionKey)
    }

    private fun buildBoundedBleFallbackArchive(
        cachedArchive: ByteArray,
        entries: List<GlideDropCodec.OutgoingEntry>,
        totalRawBytes: Long
    ): ByteArray? {
        if (entries.isEmpty()) return ByteArray(0)
        if (!shouldAllowBleAutoFallback(totalRawBytes, hasEntries = true)) {
            log("5GHz Wi-Fi Direct unavailable — refusing slow Bluetooth LE fallback for large file (${formatBytes(totalRawBytes)})")
            return null
        }
        val maxRawBleArchiveBytes = MAX_ENCRYPTED_BLE_ARCHIVE_BYTES - 28L
        val rawArchBytes = if (cachedArchive.isNotEmpty() && cachedArchive.size.toLong() <= maxRawBleArchiveBytes) {
            cachedArchive
        } else {
            ByteArrayOutputStream().also { GlideDropCodec.writeDvzipCpio(entries, it) }.toByteArray()
        }
        if (rawArchBytes.isEmpty() || rawArchBytes.size.toLong() > maxRawBleArchiveBytes) {
            log("5GHz Wi-Fi Direct connection failed — file (${formatBytes(totalRawBytes)}) exceeds BLE fallback limit")
            return null
        }
        return rawArchBytes
    }

    private enum class W2p2TransferState {
        NOT_ATTEMPTED,
        RETRYABLE_BLE_DROP,
        FAILED_CLOSED,
        SUCCEEDED
    }

    private suspend fun negotiateW2p2AndTransfer(
        sock: BluetoothSocket,
        inp: InputStream,
        out: OutputStream,
        framedW2p2: Boolean,
        metaBytes: ByteArray,
        archiveBytes: ByteArray,
        entries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        label: String,
        fileCount: Int,
        totalRawBytes: Long,
        peerDisplayName: String,
        sendPhasePrefix: String
    ): W2p2TransferState {
        if (totalRawBytes < 65_536L || entries.isEmpty()) {
            return W2p2TransferState.NOT_ATTEMPTED
        }
        reportConnecting(label, totalRawBytes, fileCount, isSending = true, phase = "Starting 5GHz Wi-Fi Direct…", peerName = peerDisplayName)
        val creds = ensureWifiDirectCreds()
        val credParts = if (creds.isNotEmpty()) creds.split('\t') else emptyList()
        val goIp = credParts.getOrNull(2)?.trim().orEmpty()
        val validCreds = creds.isNotEmpty() &&
            credParts.size >= 3 &&
            credParts[0].isNotEmpty() &&
            credParts[1].isNotEmpty() &&
            goIp.isNotEmpty() &&
            parseNumericIpBytes(goIp) != null
        if (!validCreds) {
            if (!shouldAllowBleAutoFallback(totalRawBytes, hasEntries = true)) {
                log("${sendPhasePrefix}5GHz Wi-Fi Direct group failed to initialize for large file (${formatBytes(totalRawBytes)}) — refusing slow Bluetooth LE fallback")
                return W2p2TransferState.FAILED_CLOSED
            }
            return W2p2TransferState.NOT_ATTEMPTED
        }

        var pinnedPeerFingerprint: String? = null
        var w2p2PinRejected = false
        var w2p2JoinSent = false
        var wp2pJoined = false
        var txOk = false

        try {
            val ecdhPair = generateEphemeralEcdhKeyPair()
            val localPubB64 = Base64.getEncoder().encodeToString(ecdhPair.publicKey.encoded)
            val localTlsFp = getLocalTlsFingerprint()
            val w2p2SessionId = newW2p2SessionId()
            val w2p2SessionIdHex = bytesToHex(w2p2SessionId)
            val reqProof = signW2p2IdentityProofLocal(W2P2_PROTOCOL_VERSION, localPubB64, localTlsFp, w2p2SessionIdHex)
            val reqBody = buildString {
                append("$W2P2_PROTOCOL_VERSION\t$localPubB64\t$localTlsFp\t$w2p2SessionIdHex")
                if (reqProof != null) {
                    append("\t${reqProof.first}\t${reqProof.second}")
                }
            }
            if (framedW2p2) {
                val dos = out as? DataOutputStream ?: DataOutputStream(out)
                val w2p2Payload = reqBody.toByteArray(StandardCharsets.UTF_8)
                dos.write("W2P2".toByteArray(StandardCharsets.US_ASCII))
                dos.writeInt(w2p2Payload.size)
                dos.writeInt(0)
                dos.write(w2p2Payload)
                dos.flush()
            } else {
                out.write("W2P2\t$reqBody\n".toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
            reportConnecting(label, totalRawBytes, fileCount, isSending = true, phase = "Waiting for $peerDisplayName to join 5GHz link…", peerName = peerDisplayName)
            val ecdhReply = readBleLineBounded(sock, inp, 22_000L).orEmpty()
            if (ecdhReply.startsWith("OK\t")) {
                val replyParts = ecdhReply.removePrefix("OK\t").split('\t')
                if (replyParts.isNotEmpty()) {
                    val macPubB64 = replyParts.getOrNull(0)?.trim().orEmpty()
                    val rawPin = replyParts.getOrNull(1)?.trim().orEmpty()
                    val replyCertB64 = replyParts.getOrNull(2)
                    val replySigB64 = replyParts.getOrNull(3)
                    val authOutcome = evaluateW2p2OutgoingReply(
                        macPubB64 = macPubB64,
                        rawPin = rawPin,
                        sessionId = w2p2SessionId,
                        certDerB64 = replyCertB64,
                        sigB64 = replySigB64,
                        isTrustedPeerFn = ::isTrustedPeer,
                        autoAccept = autoAccept
                    )
                    if (authOutcome == W2p2ReplyAuthOutcome.REJECT_INVALID_PROOF || macPubB64.isEmpty() || !isValidSha256Fingerprint(rawPin)) {
                        w2p2PinRejected = true
                        log("${sendPhasePrefix}W2P2 reply missing or invalid peer TLS fingerprint / identity proof — failing closed")
                        runCatching {
                            out.write("NO\n".toByteArray(StandardCharsets.US_ASCII))
                            out.flush()
                        }
                        return W2p2TransferState.FAILED_CLOSED
                    } else {
                        val macPubBytes = Base64.getDecoder().decode(macPubB64)
                        pinnedPeerFingerprint = normalizeTlsFingerprint(rawPin)
                        val material = deriveW2p2SessionMaterial(
                            privateKey = ecdhPair.privateKey,
                            peerPublicKeyDer = macPubBytes,
                            sessionId = w2p2SessionId,
                            initiatorPubDer = ecdhPair.publicKey.encoded,
                            responderPubDer = macPubBytes,
                            initiatorFingerprint = localTlsFp,
                            responderFingerprint = rawPin
                        )
                        val sessionKey = material.sessionKey
                        val sessionToken = material.token
                        try {
                        val idVerified = authOutcome == W2p2ReplyAuthOutcome.TRUSTED_VERIFIED ||
                            authOutcome == W2p2ReplyAuthOutcome.PROMPT_REQUIRED_VERIFIED
                        log("${sendPhasePrefix}W2P2 v$W2P2_PROTOCOL_VERSION SAS derived (idVerified=$idVerified)")
                        if (authOutcome == W2p2ReplyAuthOutcome.PROMPT_REQUIRED_VERIFIED) {
                            val deferred = CompletableDeferred<Boolean>()
                            val rememberChoice = AtomicBoolean(false)
                            val safePeerName = sanitizeUiText(peerDisplayName, maxLen = 64, fallback = "Nearby Mac")
                            val safeLabel = sanitizeUiText(label, maxLen = 120, fallback = "files")
                            val prompt = IncomingAskPrompt(
                                senderName = safePeerName,
                                summary = "Confirm code matches $safePeerName before sharing 5 GHz Wi-Fi credentials and sending $safeLabel.",
                                fileNames = emptyList(),
                                totalBytes = totalRawBytes,
                                decision = deferred,
                                verificationCode = material.verificationCode,
                                rememberPeer = if (idVerified) rememberChoice else null
                            )
                            val acquired = askPromptMutex.withLock {
                                !transferCancelled && _incomingAsk.compareAndSet(null, prompt)
                            }
                            if (!acquired) {
                                w2p2PinRejected = true
                                return W2p2TransferState.FAILED_CLOSED
                            }
                            val approved = try {
                                kotlinx.coroutines.withTimeoutOrNull(W2P2_CONSENT_WINDOW_MS) { deferred.await() } == true
                            } finally {
                                _incomingAsk.compareAndSet(prompt, null)
                            }
                            if (!approved || transferCancelled) {
                                w2p2PinRejected = true
                                runCatching {
                                    out.write("NO\n".toByteArray(StandardCharsets.US_ASCII))
                                    out.flush()
                                }
                                log("${sendPhasePrefix}Outgoing W2P2 verification code declined/timed out")
                                return W2p2TransferState.FAILED_CLOSED
                            }
                            if (rememberChoice.get() && idVerified) {
                                trustPeer(rawPin)
                            }
                        }
                        reportConnecting(label, totalRawBytes, fileCount, isSending = true, phase = "Waiting for $peerDisplayName to join 5GHz link… (code ${material.verificationCode})", peerName = peerDisplayName)
                        registerIncomingSessionToken(sessionToken, preApprovedTransfer = false, peerTlsFingerprint = rawPin)
                        val proxyPort = activeProxyPortOr0()
                        val localHttpsPort = currentHttpsPort()
                        if (localHttpsPort !in 1..65535) {
                            throw IOException("HTTPS receiver has no OS-assigned port yet")
                        }
                        val joinPayload = "${credParts[0]}\t${credParts[1]}\t$goIp\t$proxyPort\t$localHttpsPort"
                        val encCreds = encryptAesGcm(joinPayload.toByteArray(StandardCharsets.UTF_8), sessionKey)
                        val encB64 = Base64.getEncoder().encodeToString(encCreds)
                        out.write("JOIN\t$encB64\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                        w2p2JoinSent = true
                        } finally {
                            sessionKey.fill(0)
                        }

                        val joinReply = readBleLineBounded(sock, inp, W2P2_JOIN_REPLY_TIMEOUT_MS).orEmpty()
                        val parsedJoin = parseJoinReply(joinReply)
                        if (parsedJoin != null && isValidPeerTransferIp(parsedJoin.macIp)) {
                            wp2pJoined = true
                            val macIp = parsedJoin.macIp
                            val macRxPort = parsedJoin.macRxPort
                            val udpKeepalivePort = parsedJoin.udpKeepalivePort
                            if (isAddressInActiveP2pSubnet(macIp)) {
                                lastMacP2pIp = macIp
                                lastMacP2pPort = macRxPort
                                lastMacUdpKeepalivePort = udpKeepalivePort
                                lastMacTlsFingerprint = pinnedPeerFingerprint.orEmpty()
                                lastMacSessionToken = sessionToken
                                lastMacPeerAddr = runCatching { sock.remoteDevice?.address.orEmpty() }.getOrDefault("")
                            }
                            log("Mac ready at $macIp:$macRxPort (TLS pinned: $pinnedPeerFingerprint) — streaming over 5GHz Wi-Fi…")
                            txOk = sendOverWifiDirectHttps(
                                host = macIp,
                                port = macRxPort,
                                metaBytes = metaBytes,
                                archiveBytes = archiveBytes,
                                entries = entries,
                                url = url,
                                label = label,
                                fileCount = fileCount,
                                pinnedFingerprint = pinnedPeerFingerprint,
                                authToken = sessionToken,
                                requireSessionAuth = true,
                                udpKeepalivePort = udpKeepalivePort
                            )
                            runCatching {
                                out.write("DONE".toByteArray(StandardCharsets.US_ASCII))
                                out.flush()
                            }
                        }
                    }
                }
            } else if (ecdhReply.isNotEmpty()) {
                w2p2PinRejected = true
                if (isW2p2UpdateRequiredReply(ecdhReply)) {
                    log("${sendPhasePrefix}Peer runs an incompatible GlideDrop version (secure handshake v$W2P2_PROTOCOL_VERSION required) — update GlideDrop on $peerDisplayName")
                    reportConnecting(label, totalRawBytes, fileCount, isSending = true, phase = "Update GlideDrop on $peerDisplayName", peerName = peerDisplayName)
                } else {
                    log("${sendPhasePrefix}W2P2 rejected by peer ($ecdhReply) — refusing unpinned downgrade")
                }
            }
        } catch (t: Throwable) {
            log("${sendPhasePrefix}W2P2 ECDH negotiation failed: ${t.message}")
        }

        val isRetryableDrop = !wp2pJoined && !w2p2PinRejected && !transferCancelled
        if (!wp2pJoined && !isRetryableDrop) {
            stopWifiDirectGroup()
        }
        return when {
            wp2pJoined -> if (txOk) W2p2TransferState.SUCCEEDED else W2p2TransferState.FAILED_CLOSED
            isRetryableDrop -> W2p2TransferState.RETRYABLE_BLE_DROP
            else -> W2p2TransferState.FAILED_CLOSED
        }
    }

    private suspend fun requestUserConsent(
        senderName: String,
        summary: String,
        notifTitle: String,
        fileNames: List<String> = emptyList(),
        totalBytes: Long = 0L,
        verificationCode: String? = null,
        rememberPeer: AtomicBoolean? = null,
        detailHint: String? = null,
        isQuickShare: Boolean = false
    ): Boolean {
        return askPromptMutex.withLock {
            val deferred = CompletableDeferred<Boolean>()
            val prompt = IncomingAskPrompt(
                senderName = senderName,
                summary = summary,
                fileNames = fileNames,
                totalBytes = totalBytes,
                decision = deferred,
                verificationCode = verificationCode,
                rememberPeer = rememberPeer,
                detailHint = detailHint,
                isQuickShare = isQuickShare
            )
            if (transferCancelled || !_incomingAsk.compareAndSet(null, prompt)) {
                false
            } else {
                onConsentNotification?.invoke(notifTitle, summary)
                try {
                    kotlinx.coroutines.withTimeoutOrNull(45_000L) { deferred.await() } ?: false
                } finally {
                    _incomingAsk.compareAndSet(prompt, null)
                    onConsentNotification?.invoke(null, null)
                }
            }
        }
    }

    private fun readHttpResponseHead(inp: InputStream): Pair<String, Map<String, String>> {
        val status = readHttpLineBounded(inp).orEmpty()
        val headers = LinkedHashMap<String, String>()
        var hdrCount = 0
        var hdrBytes = status.length + 2
        while (true) {
            val l = readHttpLineBounded(inp) ?: break
            if (l.isEmpty()) break
            hdrCount++
            hdrBytes += l.length + 2
            if (hdrCount > MAX_HTTP_HEADER_LINES || hdrBytes > MAX_HTTP_HEADER_BYTES) {
                throw HttpFramingException(431, "Request Header Fields Too Large", "Response headers too large")
            }
            val c = l.indexOf(':')
            if (c > 0) headers[l.substring(0, c).trim().lowercase(Locale.US)] = l.substring(c + 1).trim()
        }
        return status to headers
    }

    private fun sendEncryptedBleFrame(
        sock: BluetoothSocket,
        inp: InputStream,
        dos: DataOutputStream,
        rawOut: OutputStream,
        lineFramed: Boolean,
        metaBytes: ByteArray,
        rawArchBytes: ByteArray,
        entries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        label: String,
        fileCount: Int
    ): Boolean {
        val startedAt = System.currentTimeMillis()
        val bleEcdh = generateEphemeralEcdhKeyPair()
        val blePubBytes = Base64.getEncoder().encodeToString(bleEcdh.publicKey.encoded).toByteArray(StandardCharsets.UTF_8)
        if (lineFramed) {
            rawOut.write("BLEK\t".toByteArray(StandardCharsets.US_ASCII))
            rawOut.write(blePubBytes)
            rawOut.write('\n'.code)
            rawOut.flush()
        } else {
            dos.write("BLEK".toByteArray(StandardCharsets.US_ASCII))
            dos.writeInt(blePubBytes.size)
            dos.writeInt(0)
            dos.write(blePubBytes)
            dos.flush()
        }
        val blekReply = readBleLineBounded(sock, inp, 15_000L).orEmpty()
        if (!blekReply.startsWith("OK\t")) {
            throw IOException("BLEK ephemeral key exchange failed (reply='$blekReply')")
        }
        val peerBlePubBytes = Base64.getDecoder().decode(blekReply.removePrefix("OK\t").trim())
        val ephemeralBleKey = deriveBleFrameKey(bleEcdh.privateKey, peerBlePubBytes)
        try {
            val encMeta = encryptBlePayload(metaBytes, ephemeralBleKey)
            val encArch = if (rawArchBytes.isNotEmpty()) encryptBlePayload(rawArchBytes, ephemeralBleKey) else ByteArray(0)
            if (!isValidBleFrameBounds(encMeta.size, encArch.size, isEncryptedBle = true)) {
                throw IOException("Encrypted BLE frame exceeds cap (meta=${encMeta.size}, arch=${encArch.size})")
            }
            val encTotal = encArch.size.toLong().coerceAtLeast(1L)
            if (lineFramed) {
                rawOut.write("ADRE\n".toByteArray(StandardCharsets.US_ASCII))
            } else {
                dos.write("ADRE".toByteArray(StandardCharsets.US_ASCII))
            }
            dos.writeInt(encMeta.size)
            dos.writeInt(encArch.size)
            dos.write(encMeta)
            if (encArch.isNotEmpty()) {
                reportProgress(label, 0, 0L, encTotal, startedAt, fileCount, isSending = true)
                var off = 0
                var lastUpdate = 0L
                while (off < encArch.size) {
                    if (transferCancelled) throw IOException("Transfer cancelled")
                    val step = minOf(16384, encArch.size - off)
                    dos.write(encArch, off, step)
                    off += step
                    val now = System.currentTimeMillis()
                    if (now - lastUpdate >= 100L || off == encArch.size) {
                        lastUpdate = now
                        val pct = ((off.toLong() * 100L) / encTotal).toInt().coerceIn(0, 99)
                        reportProgress(label, pct, off.toLong(), encTotal, startedAt, fileCount, isSending = true)
                    }
                }
            }
            dos.flush()
            val ackStr = readBleLineBounded(sock, inp, ADRE_ACK_TIMEOUT_MS).orEmpty().trim()
            reportProgress(label, 100, encTotal, encTotal, startedAt, fileCount, isSending = true)
            val ok = ackStr == "OK" && !transferCancelled
            if (ok) {
                recordDesktopOutgoingHistory(entries, url, learnedMacName ?: "MacBook Pro")
            }
            log("BLE L2CAP E2EE TX complete (${formatBytes(rawArchBytes.size.toLong())}, ack=$ackStr, ok=$ok)")
            return ok
        } finally {
            ephemeralBleKey.fill(0)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun handleBleL2capConnection(sock: BluetoothSocket) = withContext(Dispatchers.IO) {
        activeIncomingL2capCount.incrementAndGet()
        val remoteAddr = runCatching { sock.remoteDevice?.address }.getOrNull() ?: "BLE"
        val receiveOwner = Any()
        var ownsReceiveTransfer = false
        var bleSessionKey: ByteArray? = null
        var credsIssuedGeneration = -1L
        var socketW2p2ApprovedAtMs = 0L
        var pendingReplies = 0
        var w2p2Consent: W2p2ConsentState? = null
        // Read timeout: until a consented W2P2 completes, a connection that stays silent is closed.
        val lastActivity = AtomicLong(System.currentTimeMillis())
        val preAuth = AtomicBoolean(true)
        val busy = AtomicBoolean(false)
        val watchdog = scope.launch(Dispatchers.IO) {
            while (true) {
                kotlinx.coroutines.delay(1_000L)
                if (preAuth.get() && !busy.get() &&
                    System.currentTimeMillis() - lastActivity.get() > L2CAP_PREAUTH_IDLE_TIMEOUT_MS
                ) {
                    log("BLE L2CAP idle/partial connection from $remoteAddr timed out — closing")
                    runCatching { sock.close() }
                    break
                }
            }
        }
        try {
            val rawIn = sock.inputStream
            val activityIn = object : java.io.FilterInputStream(rawIn) {
                override fun read(): Int = super.read().also { if (it >= 0) lastActivity.set(System.currentTimeMillis()) }
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) lastActivity.set(System.currentTimeMillis()) }
            }
            val dis = DataInputStream(BufferedInputStream(activityIn, 65536))
            val out = BufferedOutputStream(sock.outputStream, 16384)
            while (true) {
                busy.set(false)
                lastActivity.set(System.currentTimeMillis())
                val magic = ByteArray(4)
                try {
                    dis.readFully(magic)
                } catch (_: EOFException) {
                    break
                }
                val magicStr = String(magic, StandardCharsets.US_ASCII)
                if (magicStr == "PING") {
                    val metaLen = dis.readInt()
                    val archLen = dis.readInt()
                    if (metaLen in 1..4096 && archLen == 0) {
                        val pingBytes = ByteArray(metaLen)
                        dis.readFully(pingBytes)
                        val pingStr = String(pingBytes, StandardCharsets.UTF_8)
                        val parts = pingStr.split('\t')
                        val macName = sanitizeUiText(parts.getOrNull(0), maxLen = 64, fallback = "MacBook Pro")
                        val macPsm = parts.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 0
                        val macRssi = parts.getOrNull(2)?.trim()?.toIntOrNull() ?: -48
                        val addrKey = remoteAddr.lowercase(Locale.US)
                        val verifiedScanPeer = discoveredPeersMap["ble-$addrKey"]
                        if (verifiedScanPeer == null) {
                            sock.remoteDevice?.let { pingDevicesByAddress[remoteAddr] = it }
                            val psmSuffix = if (macPsm > 0) " (PSM $macPsm)" else ""
                            val now = System.currentTimeMillis()
                            val pingId = "ping-$addrKey"
                            val wasEmpty = !discoveredPeersMap.containsKey(pingId)
                            val pingPeer = GlideDropPeer(
                                id = pingId,
                                name = "$macName$psmSuffix",
                                host = "ble://$remoteAddr",
                                port = macPsm,
                                rssi = macRssi,
                                transport = "5GHz P2P • BLE",
                                lastSeenMs = now
                            )
                            discoveredPeersMap[pingId] = pingPeer
                            syncDiscoveredPeersFlow()
                            if (wasEmpty) {
                                log("Discovered unverified peer via BLE PING: $macName ($remoteAddr, psm=$macPsm, rssi=$macRssi dBm)")
                            }
                        }

                        busy.set(true)
                        val tx = synchronized(pendingTxLock) {
                            val cand = pendingMacTx
                            if (cand == null ||
                                !canClaimPendingMacTx(cand.targetPeerAddress, remoteAddr, transferCancelled) ||
                                !cand.tryClaim()
                            ) {
                                null
                            } else {
                                pendingMacTx = null
                                cand
                            }
                        }
                        if (tx == null) {
                            val pong = "PONG\t$deviceName\t$localBlePsm\n"
                            out.write(pong.toByteArray(StandardCharsets.UTF_8))
                            out.flush()
                            break
                        } else {
                            activeTransferSocket = sock
                            var txOk = false
                            var wp2pJoined = false
                            try {
                                val dos = DataOutputStream(out)
                                when (
                                    if (tx.forceBleOnly) {
                                        W2p2TransferState.NOT_ATTEMPTED
                                    } else {
                                        negotiateW2p2AndTransfer(
                                            sock = sock,
                                            inp = dis,
                                            out = out,
                                            framedW2p2 = false,
                                            metaBytes = tx.metaBytes,
                                            archiveBytes = tx.archiveBytes,
                                            entries = tx.entries,
                                            url = tx.url,
                                            label = tx.label,
                                            fileCount = tx.fileCount,
                                            totalRawBytes = tx.totalRawBytes,
                                            peerDisplayName = macName,
                                            sendPhasePrefix = "Piggyback "
                                        )
                                    }
                                ) {
                                    W2p2TransferState.SUCCEEDED -> {
                                        txOk = true
                                        wp2pJoined = true
                                    }
                                    W2p2TransferState.FAILED_CLOSED -> {
                                        tx.failedClosed = true
                                        txOk = false
                                        wp2pJoined = true
                                    }
                                    W2p2TransferState.RETRYABLE_BLE_DROP -> {
                                        txOk = false
                                        wp2pJoined = true
                                    }
                                    W2p2TransferState.NOT_ATTEMPTED -> {
                                        wp2pJoined = false
                                    }
                                }
                                if (!wp2pJoined && !txOk && !transferCancelled) {
                                    val rawArchBytes = buildBoundedBleFallbackArchive(tx.archiveBytes, tx.entries, tx.totalRawBytes)
                                    if (rawArchBytes != null) {
                                        txOk = sendEncryptedBleFrame(
                                            sock = sock,
                                            inp = dis,
                                            dos = dos,
                                            rawOut = out,
                                            lineFramed = true,
                                            metaBytes = tx.metaBytes,
                                            rawArchBytes = rawArchBytes,
                                            entries = tx.entries,
                                            url = tx.url,
                                            label = tx.label,
                                            fileCount = tx.fileCount
                                        )
                                    }
                                }
                            } catch (t: Throwable) {
                                log("BLE piggyback TX warning: ${t.message}")
                            } finally {
                                activeTransferSocket = null
                                _transferProgress.value = null
                                clearProgressNotification()
                                tx.result.complete(txOk)
                            }
                            break
                        }
                    }
                    break
                }
                if (magicStr == "W2P2") {
                    val reqLine = readHttpLine(dis).orEmpty()
                    val w2p2Req = parseW2p2Request(reqLine)
                    if (w2p2Req.version < W2P2_PROTOCOL_VERSION) {
                        log("BLE W2P2 v${w2p2Req.version} from $remoteAddr refused: peer must update GlideDrop (v$W2P2_PROTOCOL_VERSION required)")
                        out.write("NO\tUPDATE\t$W2P2_PROTOCOL_VERSION\n".toByteArray(StandardCharsets.US_ASCII))
                        out.flush()
                        break
                    }
                    val macPubB64 = w2p2Req.pubB64
                    val macCertFingerprint = w2p2Req.tlsFingerprint
                    val w2p2SessionId = w2p2Req.sessionId
                    val localFpForW2p2 = getLocalTlsFingerprint()
                    if (macPubB64.isNotEmpty() && isValidSha256Fingerprint(macCertFingerprint) &&
                        w2p2SessionId != null && w2p2SessionId.size == W2P2_SESSION_ID_BYTES &&
                        isValidSha256Fingerprint(localFpForW2p2)
                    ) {
                        try {
                            val macPubBytes = Base64.getDecoder().decode(macPubB64)
                            val reqKey = "$macPubB64|${normalizeTlsFingerprint(macCertFingerprint!!)}|${bytesToHex(w2p2SessionId)}"
                            var cs = w2p2Consent
                            if (cs == null || cs.key != reqKey) {
                                if (!allowW2p2Request(remoteAddr)) {
                                    log("BLE W2P2 from $remoteAddr rate-limited")
                                    out.write("BUSY\n".toByteArray(StandardCharsets.US_ASCII))
                                    out.flush()
                                    break
                                }
                                val pair = generateEphemeralEcdhKeyPair()
                                val localPubDer = pair.publicKey.encoded
                                val material = deriveW2p2SessionMaterial(
                                    privateKey = pair.privateKey,
                                    peerPublicKeyDer = macPubBytes,
                                    sessionId = w2p2SessionId,
                                    initiatorPubDer = macPubBytes,
                                    responderPubDer = localPubDer,
                                    initiatorFingerprint = macCertFingerprint,
                                    responderFingerprint = localFpForW2p2
                                )
                                cs = W2p2ConsentState(reqKey, pair, material)
                                w2p2Consent = cs
                            }
                            val w2p2IdVerified = verifyW2p2IdentityProof(w2p2Req)
                            if (!w2p2IdVerified) {
                                log("BLE W2P2 rejected from $remoteAddr: mandatory cryptographic identity proof verification failed")
                                out.write("NO\n".toByteArray(StandardCharsets.US_ASCII))
                                out.flush()
                                break
                            }
                            if (!cs.approved) {
                                if (w2p2IdVerified && isTrustedPeerAutoAccept(autoAccept, macCertFingerprint, ::isTrustedPeer)) {
                                    cs.approved = true
                                    log("BLE W2P2: auto-accepted verified trusted peer")
                                } else if (w2p2IdVerified && isTrustedPeer(macCertFingerprint)) {
                                    cs.approved = true
                                    log("BLE W2P2: verified trusted peer")
                                } else {
                                    busy.set(true)
                                    var deferred = cs.deferred
                                    if (deferred == null) {
                                        deferred = CompletableDeferred()
                                        val peerLabel = sanitizeUiText(learnedMacName, maxLen = 64, fallback = "MacBook Pro")
                                        val prompt = IncomingAskPrompt(
                                            senderName = peerLabel,
                                            summary = "Allow a secure 5 GHz Wi-Fi Direct link so $peerLabel can send files.",
                                            decision = deferred,
                                            verificationCode = cs.material.verificationCode,
                                            rememberPeer = if (w2p2IdVerified) cs.remember else null
                                        )
                                        val acquired = askPromptMutex.withLock {
                                            _incomingAsk.compareAndSet(null, prompt)
                                        }
                                        if (!acquired) {
                                            out.write("BUSY\n".toByteArray(StandardCharsets.US_ASCII))
                                            out.flush()
                                            break
                                        }
                                        cs.deferred = deferred
                                        onConsentNotification?.invoke(
                                            "Allow $peerLabel to send files?",
                                            "Verification code ${cs.material.verificationCode}. Tap to review."
                                        )
                                        log("BLE W2P2 awaiting user consent (idVerified=$w2p2IdVerified)")
                                    }
                                    val decision = kotlinx.coroutines.withTimeoutOrNull(W2P2_CONSENT_WINDOW_MS) { deferred.await() }
                                    if (decision == null && !transferCancelled && pendingReplies < MAX_CONSENT_PENDING_REPLIES) {
                                        pendingReplies++
                                        out.write("PENDING\t$W2P2_PENDING_RETRY_AFTER_MS\n".toByteArray(StandardCharsets.US_ASCII))
                                        out.flush()
                                        continue
                                    }
                                    clearW2p2ConsentPrompt(cs)
                                    if (decision != true || transferCancelled) {
                                        log("BLE W2P2 from $remoteAddr declined or timed out")
                                        cs.material.sessionKey.fill(0)
                                        w2p2Consent = null
                                        out.write("NO\n".toByteArray(StandardCharsets.US_ASCII))
                                        out.flush()
                                        break
                                    }
                                    cs.approved = true
                                    if (cs.remember.get() && w2p2IdVerified) trustPeer(macCertFingerprint)
                                }
                            }
                            busy.set(true)
                            if (incomingWifiHandshakePending || ownsReceiveTransfer || !beginIncomingTransfer(receiveOwner)) {
                                out.write("BUSY\n".toByteArray(StandardCharsets.US_ASCII))
                                out.flush()
                                break
                            }
                            ownsReceiveTransfer = true
                            activeTransferSocket = sock
                            reportConnecting(
                                label = "Incoming transfer",
                                total = 0L,
                                fileCount = 1,
                                isSending = false,
                                phase = "Opening 5GHz Wi-Fi Direct link… (code ${cs.material.verificationCode})",
                                peerName = learnedMacName ?: "MacBook Pro"
                            )
                            val creds = ensureWifiDirectCreds()
                            if (creds.isEmpty() && wifiGroupStarting.get() && !transferCancelled && pendingReplies < MAX_W2P2_PENDING_REPLIES) {
                                // Group still coming up: keep it alive and let the peer resend W2P2 on this channel.
                                pendingReplies++
                                out.write("PENDING\t$W2P2_PENDING_RETRY_AFTER_MS\n".toByteArray(StandardCharsets.US_ASCII))
                                out.flush()
                                if (activeTransferSocket === sock) activeTransferSocket = null
                                releaseTransferLocks()
                                ownsReceiveTransfer = false
                                transferMutex.unlock(receiveOwner)
                                log("BLE W2P2 from $remoteAddr: group still starting, replied PENDING ${W2P2_PENDING_RETRY_AFTER_MS}ms")
                                continue
                            }
                            if (creds.isNotEmpty()) {
                                val credFields = creds.split('\t')
                                val ssidOut = credFields.getOrNull(0).orEmpty()
                                val passOut = credFields.getOrNull(1).orEmpty()
                                val goIpOut = credFields.getOrNull(2)?.trim().orEmpty()
                                val httpsPortOut = credFields.getOrNull(3)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: currentHttpsPort()
                                val proxyPortOut = activeProxyPortOr0()
                                if (ssidOut.isNotEmpty() && passOut.isNotEmpty() && parseNumericIpBytes(goIpOut) != null && httpsPortOut in 1..65535) {
                                    val material = cs.material
                                    val localTlsFp = normalizeTlsFingerprint(localFpForW2p2)
                                    val fullCreds = "$ssidOut\t$passOut\t$goIpOut\t$httpsPortOut\t$localTlsFp\t$proxyPortOut"
                                    val encCreds = encryptAesGcm(fullCreds.toByteArray(StandardCharsets.UTF_8), material.sessionKey)
                                    val androidPubB64 = Base64.getEncoder().encodeToString(cs.ecdhPair.publicKey.encoded)
                                    val encCredsB64 = Base64.getEncoder().encodeToString(encCreds)
                                    val replyProof = signW2p2IdentityProofLocal(
                                        version = W2P2_PROTOCOL_VERSION,
                                        pubB64 = androidPubB64,
                                        tlsFp = localTlsFp,
                                        sessionIdHex = bytesToHex(w2p2SessionId),
                                        domain = W2P2_REPLY_PROOF_DOMAIN
                                    )
                                    if (replyProof == null) {
                                        log("BLE W2P2 failed: could not sign responder ECDSA identity proof")
                                        if (activeTransferSocket === sock) activeTransferSocket = null
                                        releaseTransferLocks()
                                        ownsReceiveTransfer = false
                                        transferMutex.unlock(receiveOwner)
                                        out.write("NO\n".toByteArray(StandardCharsets.US_ASCII))
                                        out.flush()
                                        break
                                    }
                                    socketW2p2ApprovedAtMs = System.currentTimeMillis()
                                    registerIncomingSessionToken(
                                        material.token,
                                        preApprovedTransfer = true,
                                        peerTlsFingerprint = macCertFingerprint
                                    )
                                    out.write("OK\t$androidPubB64\t$localTlsFp\t$encCredsB64\t${replyProof.first}\t${replyProof.second}\n".toByteArray(StandardCharsets.UTF_8))
                                    out.flush()
                                    preAuth.set(false)
                                    val verificationCodeForUi = material.verificationCode
                                    cs.material.sessionKey.fill(0)
                                    w2p2Consent = null
                                    clearLastMacSessionState()
                                    lastMacTlsFingerprint = normalizeTlsFingerprint(macCertFingerprint)
                                    reportConnecting(
                                        label = "Incoming transfer",
                                        total = 0L,
                                        fileCount = 1,
                                        isSending = false,
                                        phase = "Waiting for peer to join 5GHz link… (code $verificationCodeForUi)",
                                        peerName = learnedMacName ?: "MacBook Pro"
                                    )
                                    incomingWifiHandshakePending = true
                                    credsIssuedGeneration = wifiGroupGeneration.get()
                                    if (activeTransferSocket === sock) activeTransferSocket = null
                                    releaseTransferLocks()
                                    ownsReceiveTransfer = false
                                    scheduleWifiDirectIdleTeardown()
                                    transferMutex.unlock(receiveOwner)
                                    log("BLE W2P2 v3 handshake complete -> 5GHz P2P Ready (TLS pinned)")
                                    continue
                                }
                            }
                        } catch (t: Throwable) {
                            log("BLE W2P2 error with $remoteAddr: ${t.message}")
                        }
                    } else {
                        log("BLE W2P2 rejected from $remoteAddr: missing or invalid peer key, session id or TLS fingerprint")
                    }
                    out.write("NO\n".toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                    break
                }
                if (magicStr == "WP2P") {
                    log("Rejected unpinned legacy WP2P downgrade attempt from $remoteAddr")
                    out.write("NO\n".toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                    break
                }
                if (magicStr == "BLEK") {
                    val metaLen = dis.readInt()
                    val archLen = dis.readInt()
                    if (bleSessionKey != null || metaLen !in 1..4096 || archLen != 0) {
                        log("BLE L2CAP rejected invalid BLEK frame from $remoteAddr (meta=$metaLen, arch=$archLen)")
                        out.write("NO\n".toByteArray(StandardCharsets.US_ASCII))
                        out.flush()
                        break
                    }
                    val pubBytesRaw = ByteArray(metaLen)
                    dis.readFully(pubBytesRaw)
                    try {
                        val macPubB64 = String(pubBytesRaw, StandardCharsets.UTF_8).trim()
                        val macPubBytes = Base64.getDecoder().decode(macPubB64)
                        val ecdhPair = generateEphemeralEcdhKeyPair()
                        bleSessionKey = deriveBleFrameKey(ecdhPair.privateKey, macPubBytes)
                        val androidPubB64 = Base64.getEncoder().encodeToString(ecdhPair.publicKey.encoded)
                        out.write("OK\t$androidPubB64\n".toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                        continue
                    } catch (t: Throwable) {
                        log("BLEK ECDH key agreement failed from $remoteAddr: ${t.message}")
                        out.write("NO\n".toByteArray(StandardCharsets.US_ASCII))
                        out.flush()
                        break
                    }
                }
                val isEncryptedBle = (magicStr == "ADRE")
                if (!isEncryptedBle) {
                    if (magicStr == "ADRP") {
                        log("BLE L2CAP rejected plaintext ADRP frame from $remoteAddr — ephemeral E2EE required")
                        out.write("NO\r\n".toByteArray(StandardCharsets.US_ASCII))
                        out.flush()
                    } else {
                        log("BLE L2CAP unknown magic from $remoteAddr: $magicStr")
                    }
                    break
                }
                val activeBleKey = bleSessionKey
                if (activeBleKey == null) {
                    log("BLE L2CAP rejected ADRE frame without prior BLEK ephemeral ECDH from $remoteAddr")
                    out.write("NO\r\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                    break
                }
                val isSameSocketW2p2Fallback = (credsIssuedGeneration >= 0L && credsIssuedGeneration == wifiGroupGeneration.get())
                if (!beginIncomingTransfer(receiveOwner, wifiHandoff = isSameSocketW2p2Fallback)) {
                    out.write("BUSY\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                    break
                }
                if (isSameSocketW2p2Fallback) {
                    incomingWifiHandshakePending = false
                    credsIssuedGeneration = -1L
                    stopWifiDirectGroup()
                }
                ownsReceiveTransfer = true
                activeTransferSocket = sock
                val metaLen = dis.readInt()
                val archiveLen = dis.readInt()
                if (!isValidBleFrameBounds(metaLen, archiveLen, isEncryptedBle)) {
                    log("BLE L2CAP rejected invalid frame bounds from $remoteAddr (meta=$metaLen, arch=$archiveLen, e2ee=$isEncryptedBle)")
                    break
                }
                log("BLE L2CAP RX from $remoteAddr (meta=$metaLen B, archive=$archiveLen B, e2ee=true)")

                val rawMetaBytes = ByteArray(metaLen)
                dis.readFully(rawMetaBytes)
                val metaBytes = decryptBlePayload(rawMetaBytes, activeBleKey)
                val askDict = GlideDropCodec.decodeBplistDict(metaBytes)
                val approvedFiles = approvedReceiveFiles(askDict)
                if (archiveLen == 0 && approvedFiles.isNotEmpty()) throw IOException("Missing BLE archive for approved files")
                val sender = sanitizeUiText(askDict["SenderComputerName"]?.toString(), maxLen = 64, fallback = "MacBook Pro")
                @Suppress("UNCHECKED_CAST")
                val items = (askDict["Items"] as? List<Any?>).orEmpty()
                val safeItems = items.mapNotNull { item ->
                    val clean = sanitizeUiText(item?.toString(), maxLen = 512, fallback = "")
                    clean.takeIf { it.isNotEmpty() }
                }
                @Suppress("UNCHECKED_CAST")
                val files = (askDict["Files"] as? List<Map<String, Any?>>).orEmpty()
                val summarizedNames = GlideDropProtocolCore.summarizeManifestForDisplay(approvedFiles, maxLabels = 6)
                val fileNames = if (summarizedNames.isNotEmpty()) {
                    summarizedNames
                } else {
                    files.mapNotNull { f ->
                        val clean = sanitizeUiText(f["FileName"]?.toString(), maxLen = 160, fallback = "")
                        clean.takeIf { it.isNotEmpty() }
                    }
                }
                val totalAskBytes = files.sumOf { (it["FileSize"] as? Number)?.toLong() ?: 0L }.let {
                    if (it > 0L) it else archiveLen.toLong()
                }
                val summary = if (fileNames.isNotEmpty()) {
                    "${fileNames.joinToString(", ")} (${formatBytes(totalAskBytes)})"
                } else if (safeItems.isNotEmpty()) {
                    safeItems.joinToString(", ") { sanitizeUiText(it, maxLen = 120) }
                } else {
                    "GlideDrop transfer (${formatBytes(archiveLen.toLong())})"
                }

                busy.set(true)
                val sameSocketFallbackApproved = socketW2p2ApprovedAtMs > 0L &&
                    (System.currentTimeMillis() - socketW2p2ApprovedAtMs) in 0L..60_000L
                socketW2p2ApprovedAtMs = 0L
                val accepted = if (sameSocketFallbackApproved) {
                    onConsentNotification?.invoke(null, null)
                    true
                } else {
                    requestUserConsent(
                        senderName = sender,
                        summary = summary,
                        notifTitle = "Incoming GlideDrop from $sender",
                        fileNames = fileNames,
                        totalBytes = totalAskBytes
                    )
                }

                if (!accepted || transferCancelled) {
                    log("Declined/cancelled BLE transfer from $sender")
                    out.write("NO\r\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                    break
                }
                if (sender.isNotBlank() && sender != "Mac" && sender != "MacBook Pro") {
                    learnedMacName = sender
                }

                for (rawItem in safeItems) {
                    val safeUrl = UriSecurity.parseSafeWebUri(rawItem)?.toString() ?: continue
                    val rec = ReceivedItem(
                        title = sanitizeUiText("Shared Link from $sender", maxLen = 120, fallback = "Shared Link"),
                        pathOrUrl = safeUrl,
                        isUrl = true,
                        sizeBytes = safeUrl.length.toLong(),
                        isOutgoing = false,
                        peerName = sender,
                        textContent = safeUrl
                    )
                    recordHistoryItem(rec)
                    onItemReceived?.invoke(rec)
                    log("Saved BLE link from $sender: $safeUrl")
                }

                val fileLabel = fileNames.firstOrNull() ?: "GlideDrop file"
                val fileCount = maxOf(1, fileNames.size)

                if (archiveLen > 0) {
                    if (archiveLen.toLong() > MAX_ENCRYPTED_BLE_ARCHIVE_BYTES) {
                        throw IOException("Encrypted BLE archive exceeds 30 MB safe limit: $archiveLen bytes")
                    }
                    val startedAt = System.currentTimeMillis()
                    reportProgress(fileLabel, 0, 0L, archiveLen.toLong(), startedAt, fileCount, isSending = false)
                    val encBytes = ByteArray(archiveLen)
                    var readOff = 0
                    var lastUpdateMs = 0L
                    while (readOff < archiveLen) {
                        if (transferCancelled) throw IOException("Transfer cancelled")
                        val n = dis.read(encBytes, readOff, minOf(65_536, archiveLen - readOff))
                        if (n <= 0) throw EOFException("Truncated encrypted BLE archive ($readOff/$archiveLen bytes)")
                        readOff += n
                        val now = System.currentTimeMillis()
                        if (now - lastUpdateMs >= 120L || readOff == archiveLen) {
                            lastUpdateMs = now
                            val pct = ((readOff.toLong() * 100L) / archiveLen).toInt().coerceIn(0, 99)
                            reportProgress(fileLabel, pct, readOff.toLong(), archiveLen.toLong(), startedAt, fileCount, isSending = false)
                        }
                    }
                    val decArch = decryptBlePayload(encBytes, activeBleKey)
                    busy.set(true)
                    val received = receiveArchiveToDownloads(
                        decArch.inputStream(), sender, approvedFiles, MAX_EXPANDED_BLE_ARCHIVE_BYTES,
                        publicationTimeoutMs = 45_000L // Leave time for the legacy Mac BLE sender's 60s ACK deadline.
                    )
                    reportProgress(fileLabel, 100, archiveLen.toLong(), archiveLen.toLong(), startedAt, fileCount, isSending = false)
                    val summarizedHistory = summarizeReceivedFolderHistory(received)
                    recordHistoryItems(summarizedHistory)
                    for (rec in summarizedHistory) {
                        onItemReceived?.invoke(rec)
                        log("Saved via BLE to Downloads/GlideDrop/${rec.title} (${formatBytes(rec.sizeBytes)})")
                    }
                }

                out.write("OK\r\n".toByteArray(StandardCharsets.US_ASCII))
                out.flush()
                break
            }
        } catch (t: Throwable) {
            log("BLE L2CAP RX error ($remoteAddr): ${t.message}")
        } finally {
            watchdog.cancel()
            w2p2Consent?.let {
                clearW2p2ConsentPrompt(it)
                it.material.sessionKey.fill(0)
            }
            // EOF/error after W2P2 credentials were issued but before HTTPS began: release the
            // pending state, tear the group down and drop tokens so a retry gets fresh credentials.
            if (credsIssuedGeneration >= 0L && credsIssuedGeneration == wifiGroupGeneration.get() &&
                incomingWifiHandshakePending
            ) {
                incomingWifiHandshakePending = false
                stopWifiDirectGroup()
            }
            bleSessionKey?.fill(0)
            bleSessionKey = null
            if (ownsReceiveTransfer) {
                if (activeTransferSocket === sock) activeTransferSocket = null
                clearProgressNotification()
                releaseTransferLocks()
                scheduleWifiDirectIdleTeardown(5_000L)
                transferMutex.unlock(receiveOwner)
            }
            try {
                sock.close()
            } catch (_: Throwable) {
            } finally {
                activeIncomingL2capCount.decrementAndGet()
            }
        }
    }

    /**
     * Sends files or URLs from Android -> Mac over Direct BLE L2CAP CoC.
     * Pauses BLE scanning during the L2CAP socket connection to prevent HCI LE connection collisions,
     * and retries up to 3 times if the BLE peripheral address rotated.
     */
    @SuppressLint("MissingPermission")
    private suspend fun sendOverBleL2cap(
        rawEntries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        targetPeer: GlideDropPeer? = null,
        forceBleOnly: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val prepared = prepareOutgoingFiles(rawEntries)
        val entries = prepared.entries
        transferMutex.withLock {
            if (incomingWifiHandshakePending) {
                log("Incoming Wi-Fi Direct session is awaiting the peer; outgoing transfer refused while busy")
                return@withLock false
            }
            acquireTransferLocks()
            synchronized(pendingTxLock) {
                transferCancelled = false
            }
            try {
                val fileDicts = prepared.metadata
                val metaBytes = GlideDropCodec.encodeBplist(
                    mapOf(
                        "SenderComputerName" to deviceName,
                        "SenderModelName" to deviceModel,
                        "SenderID" to serviceId,
                        "Items" to if (url != null) listOf(url) else emptyList<Any>(),
                        "Files" to fileDicts
                    )
                )
                val totalRawBytes = entries.sumOf { it.size }
                val archiveBytes = if (entries.isNotEmpty() && totalRawBytes < 65_536L) {
                    val bos = ByteArrayOutputStream()
                    GlideDropCodec.writeDvzipCpio(entries, bos)
                    bos.toByteArray()
                } else {
                    ByteArray(0)
                }

                val label = if (entries.isNotEmpty()) {
                    formatMultiFileDisplayLabel(entries.first().name, entries.size)
                } else {
                    url ?: "BLE Transfer"
                }
                val fileCount = maxOf(1, entries.size)
                val selectedAddr = targetPeer?.host
                    ?.removePrefix("ble://")
                    ?.takeIf { it.isNotBlank() && it != "mac" }
                val targetPeerLabel = targetPeer?.name
                    ?.substringBefore(" (PSM")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: learnedMacName
                    ?: "MacBook Pro"

                val directDev = selectedAddr?.let { bleDevicesByAddress[it] ?: pingDevicesByAddress[it] }
                    ?: if (selectedAddr == null) bleMacDevice else null
                val targetAddr = selectedAddr ?: directDev?.address
                val cachedIp = lastMacP2pIp
                val cachedPort = lastMacP2pPort
                val cachedUdpPort = lastMacUdpKeepalivePort
                val cachedFp = lastMacTlsFingerprint
                val cachedToken = lastMacSessionToken
                val cachedPeerMatches = selectedAddr == null || lastMacPeerAddr.isEmpty() || lastMacPeerAddr.equals(selectedAddr, ignoreCase = true)
                val canTryCachedFastPath = !forceBleOnly && cachedPeerMatches && cachedPort in 1..65535 && cachedUdpPort in 1..65535 &&
                    isAddressInActiveP2pSubnet(cachedIp) && isValidSha256Fingerprint(cachedFp) && cachedToken.isNotBlank()
                if (!canTryCachedFastPath && targetAddr.isNullOrBlank()) {
                    log("Refusing to queue transfer without a targeted/verified peer BLE address")
                    return@withLock false
                }

                // Pre-warm 5GHz Wi-Fi Direct group concurrently with BLE handshake so SSID/passphrase are ready immediately
                if (!forceBleOnly && totalRawBytes >= 65_536L && entries.isNotEmpty() && wifiDirectCreds.isEmpty()) {
                    wifiTeardownJob?.cancel()
                    startWifiDirectGroup()
                }

                // 1. Fast path: if Mac is already joined to our 5GHz Wi-Fi Direct group with a pinned fingerprint + session token, stream directly at 5GHz speed!
                if (canTryCachedFastPath) {
                    reportConnecting(label, totalRawBytes, fileCount, isSending = true, phase = "Connecting over 5GHz Wi-Fi Direct…", peerName = targetPeerLabel)
                    log("Streaming directly over active 5GHz Wi-Fi Direct link ($cachedIp:$cachedPort)…")
                    val fastPathReachedPeer = java.util.concurrent.atomic.AtomicBoolean(false)
                    if (
                        sendOverWifiDirectHttps(
                            host = cachedIp,
                            port = cachedPort,
                            metaBytes = metaBytes,
                            archiveBytes = archiveBytes,
                            entries = entries,
                            url = url,
                            label = label,
                            fileCount = fileCount,
                            pinnedFingerprint = cachedFp,
                            authToken = cachedToken,
                            requireSessionAuth = true,
                            udpKeepalivePort = cachedUdpPort,
                            reachedPeerTransfer = fastPathReachedPeer
                        )
                    ) {
                        return@withLock true
                    }
                    clearLastMacSessionState()
                    if (!shouldRetryMacTransferAfterFailure(fastPathReachedPeer.get(), transferCancelled)) {
                        log("5GHz P2P transfer cancelled or declined by peer — not retrying")
                        return@withLock false
                    }
                }

                if (targetAddr.isNullOrBlank()) {
                    log("Refusing to queue transfer without a targeted/verified peer BLE address")
                    return@withLock false
                }

                // 2. Pre-warm 5GHz Wi-Fi Direct group before queueing so credentials are ready when Mac PING arrives,
                // then queue transfer for Mac's 1.8s BLE L2CAP heartbeat (works even when Android BLE scan is blocked by OS Location toggle).
                if (!forceBleOnly && totalRawBytes >= 65_536L && entries.isNotEmpty() && wifiDirectCreds.isEmpty()) {
                    reportConnecting(label, totalRawBytes, fileCount, isSending = true, phase = "Starting 5GHz Wi-Fi Direct…", peerName = targetPeerLabel)
                    ensureWifiDirectCreds()
                    if (transferCancelled) return@withLock false
                }
                val initialConnectPhase = if (!forceBleOnly && totalRawBytes >= 65_536L && entries.isNotEmpty()) {
                    "Preparing 5GHz Wi-Fi Direct…"
                } else {
                    "Connecting via Bluetooth LE…"
                }
                reportConnecting(label, totalRawBytes, fileCount, isSending = true, phase = initialConnectPhase, peerName = targetPeerLabel)
                val deferred = CompletableDeferred<Boolean>()
                val tx = PendingMacTx(
                    metaBytes = metaBytes,
                    archiveBytes = archiveBytes,
                    entries = entries,
                    url = url,
                    label = label,
                    fileCount = fileCount,
                    totalRawBytes = totalRawBytes,
                    result = deferred,
                    targetPeerAddress = targetAddr,
                    forceBleOnly = forceBleOnly
                )
                synchronized(pendingTxLock) {
                    if (transferCancelled) {
                        tx.tryClaim()
                        deferred.complete(false)
                        return@withLock false
                    }
                    pendingMacTx = tx
                }
                log("Queued transfer for Mac BLE L2CAP P2P channel\u2026")

                // Wait briefly (600ms) if we already scanned the peer's PSM so we can connect directly without delay;
                // if an incoming heartbeat L2CAP socket is currently active, allow up to 1.5s extra for it to claim pendingMacTx.
                var psm = targetPeer?.port?.takeIf { it > 0 } ?: if (selectedAddr == null) bleMacPsm else 0
                val initialHeartbeatWaitMs = if (directDev != null && psm > 0) 600L else 12_000L
                val queueStartNs = System.nanoTime()
                val initialHeartbeatDeadlineNs = queueStartNs + initialHeartbeatWaitMs * 1_000_000L
                val maxExtraHeartbeatDeadlineNs = initialHeartbeatDeadlineNs + 1_500L * 1_000_000L
                val totalHeartbeatDeadlineNs = queueStartNs + 14_000L * 1_000_000L
                while (!deferred.isCompleted && !tx.isClaimed && !transferCancelled) {
                    val nowNs = System.nanoTime()
                    if (nowNs >= initialHeartbeatDeadlineNs) {
                        val heartbeatInFlight = activeIncomingL2capCount.get() > 0
                        if (!heartbeatInFlight || nowNs >= minOf(maxExtraHeartbeatDeadlineNs, totalHeartbeatDeadlineNs)) {
                            break
                        }
                    }
                    kotlinx.coroutines.delay(100)
                }
                val cancelWhileWaiting = synchronized(pendingTxLock) {
                    if (transferCancelled) {
                        if (pendingMacTx === tx) pendingMacTx = null
                        val claimedByCancel = tx.tryClaim()
                        true to claimedByCancel
                    } else {
                        false to false
                    }
                }
                if (cancelWhileWaiting.first) {
                    if (!cancelWhileWaiting.second) {
                        withTimeoutOrNull(5_000L) { deferred.await() }
                    }
                    return@withLock false
                }
                if (deferred.isCompleted || tx.isClaimed) {
                    val heartbeatOk = deferred.await()
                    if (heartbeatOk) {
                        return@withLock true
                    }
                    if (!shouldRetryMacTransferAfterFailure(tx.failedClosed, transferCancelled)) {
                        log("Transfer cancelled or declined by peer — not retrying")
                        return@withLock false
                    }
                    log("Heartbeat piggyback did not complete; retrying via Direct BLE L2CAP\u2026")
                }

                // 4. Fallback: if Mac heartbeat did not arrive or did not complete and we have a scanned BLE peripheral, try direct L2CAP
                val dev = directDev
                if (dev != null && psm <= 0) {
                    val resolved = resolveMacGattPsm(dev)
                    if (resolved > 0) {
                        if (bleMacDevice?.address == dev.address || selectedAddr == null) bleMacPsm = resolved
                        psm = resolved
                    }
                }
                val claimedDirect = dev != null && synchronized(pendingTxLock) {
                    if (transferCancelled) {
                        false
                    } else if (tx.tryClaim() || deferred.isCompleted) {
                        if (pendingMacTx === tx) pendingMacTx = null
                        true
                    } else {
                        false
                    }
                }
                if (claimedDirect) {
                    var lastErr: Throwable? = null
                    for (attempt in 1..2) {
                        if (transferCancelled) return@withLock false
                        val targetDev = dev
                        var targetPsm = if (selectedAddr == null && bleMacPsm > 0) bleMacPsm else psm
                        if (targetPsm <= 0 || attempt > 1) {
                            val resolved = resolveMacGattPsm(targetDev)
                            if (resolved > 0) {
                                if (bleMacDevice?.address == targetDev.address || selectedAddr == null) bleMacPsm = resolved
                                psm = resolved
                                targetPsm = resolved
                            }
                        }
                        if (targetPsm <= 0) {
                            lastErr = IOException("BLE L2CAP PSM unavailable for peer ${targetDev.address}")
                            break
                        }
                        stopBleScanOnly()
                        kotlinx.coroutines.delay(80)
                        try {
                            reportConnecting(label, totalRawBytes, fileCount, isSending = true, phase = initialConnectPhase, peerName = targetPeerLabel)
                            log("Connecting to Mac via Direct BLE L2CAP (${targetDev.address} PSM $targetPsm, attempt $attempt)\u2026")
                            targetDev.createInsecureL2capChannel(targetPsm).use { sock ->
                                activeTransferSocket = sock
                                sock.connect()
                                val dos = DataOutputStream(BufferedOutputStream(sock.outputStream, 65536))
                                val inp = sock.inputStream

                                when (
                                    if (forceBleOnly) {
                                        W2p2TransferState.NOT_ATTEMPTED
                                    } else {
                                        negotiateW2p2AndTransfer(
                                            sock = sock,
                                            inp = inp,
                                            out = dos,
                                            framedW2p2 = true,
                                            metaBytes = metaBytes,
                                            archiveBytes = archiveBytes,
                                            entries = entries,
                                            url = url,
                                            label = label,
                                            fileCount = fileCount,
                                            totalRawBytes = totalRawBytes,
                                            peerDisplayName = targetPeerLabel,
                                            sendPhasePrefix = "Direct "
                                        )
                                    }
                                ) {
                                    W2p2TransferState.SUCCEEDED -> return@withLock true
                                    W2p2TransferState.FAILED_CLOSED -> return@withLock false
                                    W2p2TransferState.RETRYABLE_BLE_DROP -> {
                                        if (attempt < 2 && !transferCancelled) {
                                            log("Direct BLE L2CAP dropped during W2P2 handshake; retrying (attempt ${attempt + 1})…")
                                            restartBleScanOnly()
                                            kotlinx.coroutines.delay(350)
                                            continue
                                        }
                                        stopWifiDirectGroup()
                                        return@withLock false
                                    }
                                    W2p2TransferState.NOT_ATTEMPTED -> Unit
                                }

                                val rawArchBytes = buildBoundedBleFallbackArchive(archiveBytes, entries, totalRawBytes)
                                    ?: return@withLock false
                                return@withLock sendEncryptedBleFrame(
                                    sock = sock,
                                    inp = inp,
                                    dos = dos,
                                    rawOut = dos,
                                    lineFramed = false,
                                    metaBytes = metaBytes,
                                    rawArchBytes = rawArchBytes,
                                    entries = entries,
                                    url = url,
                                    label = label,
                                    fileCount = fileCount
                                )
                            }
                        } catch (t: Throwable) {
                            lastErr = t
                            _transferProgress.value = null
                            log("BLE L2CAP attempt $attempt warning: ${t.message}")
                            if (attempt < 2 && !transferCancelled) {
                                restartBleScanOnly()
                                kotlinx.coroutines.delay(350)
                            }
                        } finally {
                            activeTransferSocket = null
                        }
                    }
                    log("BLE L2CAP direct warning: ${lastErr?.message}")
                } else if (deferred.isCompleted || tx.isClaimed) {
                    return@withLock deferred.await()
                }

                // Wait remaining window for Mac BLE L2CAP heartbeat pickup using a fresh unclaimed PendingMacTx if direct L2CAP failed
                val activeWaitTx = synchronized(pendingTxLock) {
                    if (transferCancelled) {
                        null
                    } else if (!tx.isClaimed && !deferred.isCompleted) {
                        pendingMacTx = tx
                        tx
                    } else if (System.nanoTime() < totalHeartbeatDeadlineNs) {
                        val retryDeferred = CompletableDeferred<Boolean>()
                        PendingMacTx(
                            metaBytes = metaBytes,
                            archiveBytes = archiveBytes,
                            entries = entries,
                            url = url,
                            label = label,
                            fileCount = fileCount,
                            totalRawBytes = totalRawBytes,
                            result = retryDeferred,
                            targetPeerAddress = targetAddr,
                            forceBleOnly = forceBleOnly
                        ).also { pendingMacTx = it }
                    } else {
                        null
                    }
                }
                if (activeWaitTx != null) {
                    while (System.nanoTime() < totalHeartbeatDeadlineNs && !activeWaitTx.result.isCompleted && !activeWaitTx.isClaimed && !transferCancelled) {
                        kotlinx.coroutines.delay(150)
                    }
                    synchronized(pendingTxLock) {
                        if (pendingMacTx === activeWaitTx && !activeWaitTx.isClaimed) {
                            pendingMacTx = null
                        }
                    }
                    if (transferCancelled) return@withLock false
                    if (activeWaitTx.result.isCompleted || activeWaitTx.isClaimed) {
                        return@withLock activeWaitTx.result.await()
                    }
                }
                if (transferCancelled) return@withLock false
                log("BLE L2CAP: Mac peer did not respond in time")
                return@withLock false
            } catch (t: Throwable) {
                log("Send error: ${t.message}")
                return@withLock false
            } finally {
                releaseTransferLocks()
                activeTransferSocket = null
                _transferProgress.value = null
                clearProgressNotification()
                if (wifiDirectCreds.isNotEmpty() || wifiGroupStarting.get()) scheduleWifiDirectIdleTeardown(5_000L)
                if (_running.value && bleScanCallback == null) {
                    restartBleScanOnly()
                }
            }
        }
    }

    private suspend fun sendOverWifiDirectHttps(
        host: String,
        port: Int,
        metaBytes: ByteArray,
        archiveBytes: ByteArray,
        entries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        label: String,
        fileCount: Int,
        pinnedFingerprint: String? = null,
        authToken: String = "",
        requireSessionAuth: Boolean = true,
        udpKeepalivePort: Int,
        reachedPeerTransfer: java.util.concurrent.atomic.AtomicBoolean? = null
    ): Boolean {
        acquireTransferLocks()
        wifiTeardownJob?.cancel()
        var keepAliveJob: Job? = null
        var writeWatchdogJob: Job? = null
        var txSuccess = false
        return try {
            val normalizedPin = pinnedFingerprint?.let { normalizeTlsFingerprint(it) }.orEmpty()
            if (!isValidSha256Fingerprint(normalizedPin)) {
                log("FATAL: Refusing unpinned 5GHz Wi-Fi Direct HTTPS connection to $host:$port")
                return false
            }
            if (requireSessionAuth && authToken.isBlank()) {
                log("FATAL: Missing W2P2 ECDH session bearer token for $host:$port")
                return false
            }
            val sslCtx = buildPinnedClientSslContext(normalizedPin, random)
            var connectedTls: SSLSocket? = null
            var lastConnErr: Throwable? = null
            val isP2pTarget = isValidPeerTransferIp(host)
            if (!isP2pTarget) throw IOException("Refusing HTTPS target outside the active Wi-Fi Direct subnet")
            val p2pNetwork = trackedP2pNetwork
            var fallbackBindAddr: InetAddress? = null
            var fallbackGoIp = ""
            var fallbackIfaceName = ""
            if (p2pNetwork == null) {
                val ifaceInfo = findP2pInterfaceAddress(
                    preferredIfaceName = activeP2pInterfaceName,
                    targetHostIp = activeWifiDirectGoIp.takeIf { it.isNotBlank() }
                )
                if (ifaceInfo != null &&
                    (ifaceInfo.third == activeP2pInterfaceName || ifaceInfo.third.startsWith("p2p", ignoreCase = true))
                ) {
                    val resolvedAddr = resolveP2pBindLocalAddress(ifaceInfo.first, ifaceInfo.second, host)
                    if (resolvedAddr != null) {
                        fallbackBindAddr = resolvedAddr
                        fallbackGoIp = ifaceInfo.first
                        fallbackIfaceName = ifaceInfo.third
                    }
                }
                if (fallbackBindAddr == null) {
                    throw IOException("No OS-resolved Wi-Fi Direct Network or active P2P interface; refusing default-route fallback")
                }
                log("Binding 5GHz Wi-Fi Direct socket via verified P2P interface $fallbackIfaceName ($fallbackGoIp)")
            } else {
                log("Binding 5GHz Wi-Fi Direct socket via OS Network")
            }
            val totalPlannedBytes = entries.sumOf { it.size }
            reportConnecting(
                label = label,
                total = totalPlannedBytes,
                fileCount = fileCount,
                isSending = true,
                phase = "Opening 5GHz TLS channel…",
                peerName = learnedMacName ?: "MacBook Pro"
            )
            for (attempt in 1..14) {
                if (transferCancelled) return false
                val candidate = Socket()
                var tlsCandidate: SSLSocket? = null
                try {
                    configureHighThroughputSocketLadder(candidate, soTimeoutMs = 60_000)
                    if (p2pNetwork != null) {
                        if (trackedP2pNetwork != p2pNetwork || !isAddressInActiveP2pSubnet(host)) {
                            throw IOException("Wi-Fi Direct network changed during connection")
                        }
                    } else if (!isAddressInActiveP2pSubnet(host) ||
                        (activeWifiDirectGoIp.isNotBlank() && !activeWifiDirectGoIp.equals(fallbackGoIp, ignoreCase = true))
                    ) {
                        throw IOException("Wi-Fi Direct interface changed during connection")
                    }
                    connectWithP2pBinding(candidate, InetSocketAddress(host, port)) { sock ->
                        if (p2pNetwork != null) {
                            p2pNetwork.bindSocket(sock)
                        } else {
                            sock.bind(InetSocketAddress(fallbackBindAddr!!, 0))
                        }
                    }
                    if (isAddressInActiveP2pSubnet(host)) {
                        activeTransferIsP2p = true
                    }
                    activeTransferSocket = candidate
                    val tls = sslCtx.socketFactory.createSocket(candidate, host, port, true) as SSLSocket
                    tlsCandidate = tls
                    activeTransferSocket = tls
                    configureHighThroughputSocketLadder(tls, soTimeoutMs = 60_000)
                    configureClientTlsSocket(tls, isPinned = normalizedPin.isNotEmpty())
                    tls.startHandshake()
                    log("TX TLS ready to $host:$port (${tls.session.protocol} / ${tls.session.cipherSuite})")
                    if (normalizedPin.isNotEmpty()) {
                        val peerCerts = tls.session.peerCertificates
                        val serverCert = peerCerts.firstOrNull() as? X509Certificate
                            ?: throw SSLPeerUnverifiedException("No server certificate presented by $host:$port")
                        val actualFp = sha256FingerprintHex(serverCert)
                        if (!MessageDigest.isEqual(
                                actualFp.toByteArray(StandardCharsets.US_ASCII),
                                normalizedPin.toByteArray(StandardCharsets.US_ASCII)
                            )
                        ) {
                            log("FATAL: TLS certificate fingerprint pinning mismatch!")
                            throw SSLPeerUnverifiedException("Certificate fingerprint pinning failed! Expected $normalizedPin, got $actualFp")
                        }
                        log("TLS certificate fingerprint pinned and verified")
                    }
                    connectedTls = tls
                    break
                } catch (e: SSLPeerUnverifiedException) {
                    runCatching { tlsCandidate?.close() }
                    runCatching { candidate.close() }
                    throw e
                } catch (e: Throwable) {
                    if (activeTransferSocket === tlsCandidate || activeTransferSocket === candidate) {
                        activeTransferSocket = null
                    }
                    runCatching { tlsCandidate?.close() }
                    runCatching { candidate.close() }
                    lastConnErr = e
                    log("5GHz P2P attempt $attempt/14 failed (${e.message ?: e.javaClass.simpleName})")
                    if (attempt < 14 && !transferCancelled) {
                        kotlinx.coroutines.delay(250)
                    }
                }
            }
            val tlsSocket = connectedTls ?: throw (lastConnErr ?: IOException("Could not connect to $host:$port"))
            tlsSocket.use { tls ->
                activeTransferSocket = tls
                if (isAddressInActiveP2pSubnet(host)) {
                    activeTransferIsP2p = true
                }

                // Launch active ARP keepalive coroutine during 5GHz Wi-Fi Direct transfers
                // Bound to trackedP2pNetwork or verified local P2P IP so pulses egress on p2p-wlan0-* rather than wlan0
                if (isP2pTarget) {
                    keepAliveJob = scope.launch(Dispatchers.IO) {
                        val udpSock = if (p2pNetwork != null) DatagramSocket() else DatagramSocket(null)
                        udpSock.use { sock ->
                            try {
                                if (p2pNetwork != null) {
                                    p2pNetwork.bindSocket(sock)
                                } else {
                                    sock.reuseAddress = true
                                    sock.bind(InetSocketAddress(fallbackBindAddr!!, 0))
                                }
                            } catch (e: IOException) {
                                log("Wi-Fi Direct keepalive binding failed: ${e.message}")
                                return@launch
                            }
                            val dummy = byteArrayOf(0xAD.toByte())
                            val targetAddr = InetAddress.getByName(host)
                            val keepaliveTargetPort = udpKeepalivePort.takeIf { it in 1..65535 } ?: run {
                                log("Wi-Fi Direct keepalive port missing from handshake; keepalive disabled")
                                return@launch
                            }
                            while (isActive &&
                                (p2pNetwork == null || trackedP2pNetwork == p2pNetwork) &&
                                isAddressInActiveP2pSubnet(host) &&
                                activeTransferSocket != null &&
                                !transferCancelled
                            ) {
                                runCatching { sock.send(DatagramPacket(dummy, 1, targetAddr, keepaliveTargetPort)) }
                                kotlinx.coroutines.delay(2000)
                            }
                        }
                    }
                }
                run {
                    val inp = BufferedInputStream(tls.inputStream, 1_048_576)
                    val rawOut = tls.outputStream
                    val cleanHostHdr = host.trim().removeSurrounding("[", "]").substringBefore('%')
                    val hostHeader = if (cleanHostHdr.contains(':')) "[$cleanHostHdr]:$port" else "$cleanHostHdr:$port"

                    // 1. /Ask
                    reportConnecting(
                        label = label,
                        total = totalPlannedBytes,
                        fileCount = fileCount,
                        isSending = true,
                        phase = "Waiting for receiver approval…",
                        peerName = learnedMacName ?: "MacBook Pro"
                    )
                    val askHdr = buildString {
                        append("POST /Ask HTTP/1.1\r\n")
                        append("Host: $hostHeader\r\n")
                        if (authToken.isNotBlank()) {
                            append("X-GlideDrop-Token: $authToken\r\n")
                        }
                        append("Content-Type: application/octet-stream\r\n")
                        append("Content-Length: ${metaBytes.size}\r\n")
                        append("Connection: keep-alive\r\n\r\n")
                    }
                    rawOut.write(askHdr.toByteArray(StandardCharsets.US_ASCII))
                    rawOut.write(metaBytes)
                    rawOut.flush()
                    reachedPeerTransfer?.set(true)

                    val (askStatus, askHeaders) = readHttpResponseHead(inp)
                    readHttpBodyBytesBounded(inp, askHeaders, MAX_HTTP_META_BODY_BYTES)
                    if (!askStatus.contains("200") || transferCancelled) return false

                    // 2. /Upload — Stream directly from source files over HTTP chunked encoding (zero OOM even for multi-GB files)
                    if (entries.isNotEmpty()) {
                        tls.soTimeout = 30_000
                        val lastWriteActivityMs = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
                        writeWatchdogJob = scope.launch(Dispatchers.IO) {
                            while (isActive) {
                                kotlinx.coroutines.delay(1000)
                                val idleMs = System.currentTimeMillis() - lastWriteActivityMs.get()
                                if (transferCancelled || idleMs > 10_000L) {
                                    if (!transferCancelled) {
                                        log("5GHz P2P write stall timeout (${idleMs / 1000}s) — aborting stuck socket")
                                    }
                                    runCatching { tls.close() }
                                    break
                                }
                            }
                        }

                        val startedAt = System.currentTimeMillis()
                        val total = entries.sumOf { it.size }.coerceAtLeast(1L)
                        val upHdr = buildString {
                            append("POST /Upload HTTP/1.1\r\n")
                            append("Host: $hostHeader\r\n")
                            if (authToken.isNotBlank()) {
                                append("X-GlideDrop-Token: $authToken\r\n")
                            }
                            append("Content-Type: application/x-dvzip\r\n")
                            append("TotalBytes: $total\r\n")
                            append("Transfer-Encoding: chunked\r\n")
                            append("Connection: keep-alive\r\n\r\n")
                        }
                        rawOut.write(upHdr.toByteArray(StandardCharsets.US_ASCII))
                        rawOut.flush()
                        lastWriteActivityMs.set(System.currentTimeMillis())
                        reportProgress(label, 0, 0L, total, startedAt, fileCount, isSending = true)
                        var lastUpdate = 0L

                        lastWriteActivityMs.set(System.currentTimeMillis())
                        GlideDropProtocolCore.createChunkedHttpOutputStream(
                            rawOut = rawOut,
                            chunkCap = GlideDropProtocolCore.DEFAULT_HTTP_CHUNK_CAP_BYTES,
                            flushThreshold = GlideDropProtocolCore.DEFAULT_HTTP_FLUSH_THRESHOLD_BYTES,
                            checkCancelled = { transferCancelled }
                        ).use { chunkedOut ->
                            GlideDropCodec.writeDvzipCpio(entries, chunkedOut) { doneBytes ->
                                lastWriteActivityMs.set(System.currentTimeMillis())
                                if (transferCancelled) throw IOException("Transfer cancelled")
                                val now = System.currentTimeMillis()
                                if (now - lastUpdate >= 350L || doneBytes >= total) {
                                    lastUpdate = now
                                    val pct = ((doneBytes * 100L) / total).toInt().coerceIn(0, 99)
                                    reportProgress(label, pct, minOf(doneBytes, total), total, startedAt, fileCount, isSending = true)
                                }
                            }
                        }
                        lastWriteActivityMs.set(System.currentTimeMillis())
                        writeWatchdogJob.cancel()
                        tls.soTimeout = RECEIVER_CONFIRMATION_TIMEOUT_MS
                        reportFinalizing(label, total, fileCount, isSending = true, phase = "Finalizing transfer on receiver…")
                        val upStatus = readHttpLine(inp).orEmpty()
                        if (!upStatus.contains("200") || transferCancelled) return false
                        reportProgress(label, 100, total, total, startedAt, fileCount, isSending = true)
                    }

                    recordDesktopOutgoingHistory(entries, url, learnedMacName ?: "MacBook Pro")
                    txSuccess = true
                    true
                }
            }
        } catch (t: Throwable) {
            log("5GHz Wi-Fi Direct HTTPS fallback: ${t.message}")
            false
        } finally {
            writeWatchdogJob?.cancel()
            keepAliveJob?.cancel()
            activeTransferIsP2p = false
            _transferProgress.value = null
            clearProgressNotification()
            releaseTransferLocks()
            activeTransferSocket = null
            when (
                resolveWifiDirectPostTransferAction(
                    txSuccess = txSuccess,
                    transferCancelled = transferCancelled,
                    isP2pHost = isAddressInActiveP2pSubnet(host),
                    hasWifiDirectCreds = wifiDirectCreds.isNotEmpty()
                )
            ) {
                WifiDirectPostTransferAction.PRESERVE_FOR_REUSE_AND_SCHEDULE_TEARDOWN -> {
                    scheduleWifiDirectIdleTeardown(5_000L)
                }
                WifiDirectPostTransferAction.CLEAR_AND_STOP_GROUP_NOW -> {
                    clearLastMacSessionState()
                    wifiTeardownJob?.cancel()
                    stopWifiDirectGroup()
                }
                WifiDirectPostTransferAction.CLEAR_ONLY -> {
                    clearLastMacSessionState()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBleWake() {
        synchronized(bleWakeLock) {
            stopBleAdvertisingOnly()
            stopBleScanOnly()
            try {
                l2capServer?.close()
            } catch (_: Throwable) {
            }
            try {
                gattServer?.close()
            } catch (_: Throwable) {
            }
            bleAdvertiser = null
            bleScanner = null
            l2capServer = null
            localBlePsm = 0
            gattServer = null
        }
    }

    // =========================================================================
    // 5 GHz Wi-Fi Direct P2P HTTPS Receiver (/Discover, /Ask, /Upload) on an OS-assigned port
    // =========================================================================

    private fun startHttpsReceiver() {
        val generation = nodeGeneration.get()
        scope.launch {
            if (!_running.value || generation != nodeGeneration.get()) return@launch
            var srv: java.net.ServerSocket? = null
            try {
                // Accept on a standard ServerSocket without oversized pre-bind SO_RCVBUF so
                // SYN-ACK window scaling stays compatible and unauthorized TCP peers fail fast.
                // OS-assigned port (0); the real port is sent to the Mac inside the encrypted credentials.
                val boundSocket = java.net.ServerSocket()
                srv = boundSocket
                boundSocket.reuseAddress = true
                configureHighThroughputServerSocketLadder(boundSocket)
                boundSocket.bind(InetSocketAddress(0), 32)
                if (!_running.value || generation != nodeGeneration.get()) {
                    return@launch
                }
                val boundPort = boundSocket.localPort.takeIf { it > 0 } ?: throw IOException("HTTPS receiver was not assigned a port")
                actualHttpsPort = boundPort
                if (hasResolvedActualGoIp && activeWifiDirectGoIp.isNotBlank() && activeGroupSsid.isNotEmpty() && activeGroupPassphrase.isNotEmpty()) {
                    wifiDirectCreds = "$activeGroupSsid\t$activeGroupPassphrase\t$activeWifiDirectGoIp\t$boundPort"
                }
                serverSocket = boundSocket
                val localFp = getLocalTlsFingerprint()
                if (isValidSha256Fingerprint(localFp)) {
                    lanMdnsDiscovery?.startAdvertising(
                        deviceName = deviceName,
                        port = boundPort,
                        tlsFingerprint = localFp,
                        platform = "Android"
                    )
                }
                refreshLocalAddresses()
                refreshDesktopDiscoveryAsync()
                log("5GHz P2P HTTPS receiver listening on port $boundPort")
                while (_running.value && generation == nodeGeneration.get()) {
                    val client = try {
                        boundSocket.accept()
                    } catch (e: Throwable) {
                        if (boundSocket.isClosed || !_running.value) break
                        log("Receiver accept error (recovering): ${e.message}")
                        kotlinx.coroutines.delay(100)
                        continue
                    }
                    if (generation != nodeGeneration.get()) {
                        client.close()
                        break
                    }
                    if (activeHttpsConnections.get() >= 8) {
                        runCatching { client.close() }
                        continue
                    }
                    activeHttpsConnections.incrementAndGet()
                    scope.launch {
                        try {
                            handleReceiverConnection(client)
                        } finally {
                            activeHttpsConnections.decrementAndGet()
                        }
                    }
                }
            } catch (t: Throwable) {
                log("Receiver error: ${t.message}")
            } finally {
                runCatching { srv?.close() }
                if (serverSocket === srv) {
                    serverSocket = null
                }
            }
        }
    }

    private suspend fun handleReceiverConnection(
        rawClient: Socket,
        isUsbLoopback: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val remoteIp = rawClient.inetAddress?.hostAddress.orEmpty().substringBefore('%')
        val localIp = rawClient.localAddress?.hostAddress.orEmpty().substringBefore('%')
        val isUsbNcm = !isUsbLoopback && isUsbNcmPeerIp(remoteIp)
        val isLoopbackValid = isUsbLoopback &&
            rawClient.inetAddress?.isLoopbackAddress == true &&
            rawClient.localAddress?.isLoopbackAddress == true
        val isP2pLink = !isUsbLoopback && isReceiverEndpointAllowed(remoteIp, localIp, activeWifiDirectGoIp, activeP2pSubnets())
        val isDesktopPeerIp = !isUsbLoopback && isDiscoveredDesktopPeerIp(remoteIp)
        if (!isLoopbackValid && !isUsbNcm && !isDesktopPeerIp && !isP2pLink) {
            log("Rejecting non-P2P incoming connection from $remoteIp")
            runCatching { rawClient.close() }
            return@withContext
        }
        val remote = if (isUsbLoopback) "usb-loopback:${rawClient.port}" else "$remoteIp:${rawClient.port}"
        val receiveOwner = Any()
        var ownsReceiveTransfer = false
        var tlsSockRef: SSLSocket? = null
        try {
            configureHighThroughputSocketLadder(rawClient, soTimeoutMs = 30_000)
            val sock = (serverSslContext.socketFactory.createSocket(
                rawClient,
                remoteIp,
                rawClient.port,
                true
            ) as SSLSocket).apply {
                useClientMode = false
                // Note: setting needClientAuth = false AFTER wantClientAuth = true clears wantClientAuth per JSSE spec.
                if (isUsbLoopback || isUsbNcm) {
                    needClientAuth = true
                } else {
                    wantClientAuth = true
                }
                soTimeout = 30_000
            }
            tlsSockRef = sock
            configureHighThroughputTls(sock, isServer = true)
            sock.startHandshake()
            log("RX TLS ready from $remote (${sock.session.protocol} / ${sock.session.cipherSuite})")
            val verifiedClientTlsFp: String? = runCatching {
                val peerCert = sock.session.peerCertificates.firstOrNull() ?: return@runCatching null
                bytesToHex(MessageDigest.getInstance("SHA-256").digest(peerCert.encoded))
            }.getOrNull()
            if ((isUsbLoopback || isUsbNcm) && !isValidSha256Fingerprint(verifiedClientTlsFp)) {
                log("Rejected unauthenticated USB connection from $remote (missing client certificate)")
                return@withContext
            }
            val verifiedUsbMtls = (isUsbLoopback || isUsbNcm) && isValidSha256Fingerprint(verifiedClientTlsFp)
            var connectionVerifiedDesktopMtls = verifiedUsbMtls || isVerifiedDesktopMtlsPeer(remoteIp, verifiedClientTlsFp)
            val inp = BufferedInputStream(sock.inputStream, 1_048_576)
            val out = BufferedOutputStream(sock.outputStream, 16_384)
            var lastSenderName = "MacBook Pro"
            var lastAskLabel = "Incoming Transfer"
            var lastAskFileCount = 1
            var lastAskTotalBytes = 0L
            var lastApprovedFiles = emptyList<GlideDropCodec.ApprovedFile>()
            var approvedResumeSession: TransferResumeBitmap.ApprovedResumeSession? = null
            var connectionAskApproved = false

            while (_running.value) {
                val head = try {
                    readHttpRequestHead(inp)
                } catch (e: HttpFramingException) {
                    log("Rejected malformed/oversized HTTP request from $remote: ${e.message}")
                    writeHttpResponse(out, e.statusCode, e.reason, ByteArray(0), close = true)
                    break
                } ?: break
                val method = head.method
                val path = head.path
                val headers = head.headers

                val verifiedDesktopMtls = connectionVerifiedDesktopMtls || verifiedUsbMtls || isVerifiedDesktopMtlsPeer(remoteIp, verifiedClientTlsFp)
                if (verifiedDesktopMtls) {
                    connectionVerifiedDesktopMtls = true
                }
                if (!verifiedDesktopMtls && !isValidIncomingSessionToken(headers["x-glidedrop-token"], verifiedClientTlsFp)) {
                    log("Rejecting unauthenticated $method $path from $remote (missing/invalid X-GlideDrop-Token)")
                    writeHttpResponse(out, 401, "Unauthorized", "Unauthorized\n".toByteArray(StandardCharsets.US_ASCII), close = true)
                    break
                }
                if (isAddressInActiveP2pSubnet(remoteIp)) {
                    lastMacP2pIp = remoteIp
                }

                if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                    out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                }

                log("RX $method $path from $remote")
                when {
                    method == "GET" || method == "HEAD" -> {
                        writeHttpResponse(out, 200, "OK", ByteArray(0))
                    }
                    method == "POST" && path == "/Discover" -> {
                        val discBytes = try {
                            readHttpBodyBytesBounded(inp, headers, MAX_HTTP_META_BODY_BYTES)
                        } catch (e: HttpFramingException) {
                            writeHttpResponse(out, e.statusCode, e.reason, ByteArray(0), close = true)
                            break
                        }
                        val discDict = runCatching { GlideDropCodec.decodeBplistDict(discBytes) }.getOrDefault(emptyMap())
                        (discDict["SenderComputerName"] as? String)?.takeIf { it.isNotBlank() }?.let {
                            lastSenderName = sanitizeUiText(it, maxLen = 64, fallback = lastSenderName)
                        }
                        if (!transferMutex.isLocked && isP2pLink) {
                            reportConnecting(
                                label = "Incoming transfer",
                                total = 0L,
                                fileCount = 1,
                                isSending = false,
                                phase = "Handshaking over 5GHz Wi-Fi Direct…",
                                peerName = if (lastSenderName != "MacBook Pro") lastSenderName else (learnedMacName ?: "MacBook Pro")
                            )
                            scheduleWifiDirectIdleTeardown()
                        }
                        val resp = GlideDropCodec.encodeBplist(
                            mapOf(
                                "ReceiverComputerName" to deviceName,
                                "ReceiverModelName" to deviceModel,
                                "ReceiverMediaCapabilities" to GlideDropCodec.MEDIA_CAPABILITIES_BYTES,
                                "IsAirDropable" to true, // Apple AWDL Discover wire-protocol bplist key
                                "SupportsP2pUpgrade" to (!isUsbLoopback && !isUsbNcm)
                            )
                        )
                        writeHttpResponse(out, 200, "OK", resp)
                    }
                    method == "POST" && path == "/P2pUpgrade" -> {
                        try {
                            readHttpBodyBytesBounded(inp, headers, MAX_HTTP_META_BODY_BYTES)
                        } catch (e: HttpFramingException) {
                            writeHttpResponse(out, e.statusCode, e.reason, ByteArray(0), close = true)
                            break
                        }
                        if (!verifiedDesktopMtls || !isValidSha256Fingerprint(verifiedClientTlsFp)) {
                            writeHttpResponse(out, 403, "Forbidden", ByteArray(0), close = true)
                            break
                        }
                        val normClientFp = normalizeTlsFingerprint(verifiedClientTlsFp!!)
                        if (!isTrustedPeer(normClientFp)) {
                            if (!allowDesktopAsk(remoteIp)) {
                                log("Rate-limited /P2pUpgrade from untrusted desktop peer $remoteIp")
                                writeHttpResponse(out, 429, "Too Many Requests", ByteArray(0), close = true)
                                break
                            }
                            if (!transferMutex.isLocked) {
                                transferCancelled = false
                            }
                            val localFp = getLocalTlsFingerprint()
                            val sasCode = if (localFp.isNotBlank()) {
                                GlideDropProtocolCore.computeSasVerificationCode(normClientFp, localFp)
                            } else {
                                null
                            }
                            val rememberAtomic = AtomicBoolean(false)
                            val peerLabel = sanitizeUiText(lastSenderName, maxLen = 64, fallback = "Desktop Peer")
                            val approved = requestUserConsent(
                                senderName = peerLabel,
                                summary = "Allow $peerLabel to start a 5 GHz Wi-Fi Direct link?",
                                notifTitle = "Allow $peerLabel to connect via 5GHz?",
                                verificationCode = sasCode,
                                rememberPeer = rememberAtomic
                            )
                            if (!approved || transferCancelled) {
                                log("Declined /P2pUpgrade from untrusted desktop peer $remoteIp")
                                writeHttpResponse(out, 403, "Forbidden", ByteArray(0), close = true)
                                break
                            }
                            if (rememberAtomic.get()) {
                                trustPeer(normClientFp)
                            }
                        }
                        val creds = ensureWifiDirectCreds()
                        val credFields = if (creds.isNotEmpty()) creds.split('\t') else emptyList()
                        val p2pSsid = credFields.getOrNull(0).orEmpty()
                        val p2pPass = credFields.getOrNull(1).orEmpty()
                        val p2pHost = credFields.getOrNull(2).orEmpty().ifBlank { activeWifiDirectGoIp }
                        val p2pPort = credFields.getOrNull(3)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: currentHttpsPort()
                        if (p2pSsid.isBlank() || p2pPass.isBlank() || p2pHost.isBlank() || p2pPort !in 1..65535) {
                            writeHttpResponse(out, 503, "Service Unavailable", ByteArray(0), close = true)
                            break
                        }
                        pendingDesktopP2pPeers[normClientFp] = System.currentTimeMillis() + 90_000L
                        scheduleWifiDirectIdleTeardown(60_000L)
                        val resp = GlideDropCodec.encodeBplist(
                            mapOf(
                                "P2pSsid" to p2pSsid,
                                "P2pPassphrase" to p2pPass,
                                "P2pHost" to p2pHost,
                                "P2pPort" to p2pPort
                            )
                        )
                        log("Provisioned 5GHz Wi-Fi Direct upgrade for desktop peer ($p2pHost:$p2pPort)")
                        writeHttpResponse(out, 200, "OK", resp)
                    }
                    method == "POST" && path == "/P2pPull" -> {
                        try {
                            readHttpBodyBytesBounded(inp, headers, MAX_HTTP_META_BODY_BYTES)
                        } catch (e: HttpFramingException) {
                            writeHttpResponse(out, e.statusCode, e.reason, ByteArray(0), close = true)
                            break
                        }
                        val actualFp = verifiedClientTlsFp?.takeIf { isValidSha256Fingerprint(it) }
                            ?.let { normalizeTlsFingerprint(it) }.orEmpty()
                        val tok = headers["x-glidedrop-token"].orEmpty().trim()
                        val nowMs = System.currentTimeMillis()
                        val candidate = if (tok.isNotEmpty()) pendingP2pPulls[tok] else null
                        if (candidate == null ||
                            !verifiedDesktopMtls ||
                            nowMs >= candidate.expiresAtMs ||
                            actualFp.isEmpty() ||
                            !MessageDigest.isEqual(
                                candidate.expectedClientFp.toByteArray(StandardCharsets.US_ASCII),
                                actualFp.toByteArray(StandardCharsets.US_ASCII)
                            ) ||
                            !candidate.pullStarted.compareAndSet(false, true)
                        ) {
                            if (candidate != null && nowMs >= candidate.expiresAtMs) {
                                pendingP2pPulls.remove(tok, candidate)
                            }
                            writeHttpResponse(out, 403, "Forbidden", ByteArray(0), close = true)
                            break
                        }
                        pendingP2pPulls.remove(tok)
                        stopBleScanOnly()
                        stopBleAdvertisingOnly()
                        activeTransferSocket = sock
                        if (isP2pLink) {
                            activeTransferIsP2p = true
                        }
                        wifiTeardownJob?.cancel()
                        var pullOk = false
                        try {
                            sock.soTimeout = 30_000
                            val total = candidate.totalBytes.coerceAtLeast(1L)
                            val hdr = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Type: application/x-dvzip\r\n")
                                append("TotalBytes: $total\r\n")
                                append("Transfer-Encoding: chunked\r\n")
                                append("Connection: keep-alive\r\n\r\n")
                            }
                            val directOut = sock.outputStream
                            directOut.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                            directOut.flush()
                            val startedAt = System.currentTimeMillis()
                            var lastUpdate = 0L
                            reportProgress(candidate.label, 0, 0L, total, startedAt, candidate.fileCount, isSending = true, peerName = candidate.peerName)
                            GlideDropProtocolCore.createChunkedHttpOutputStream(
                                rawOut = directOut,
                                chunkCap = GlideDropProtocolCore.DEFAULT_HTTP_CHUNK_CAP_BYTES,
                                flushThreshold = GlideDropProtocolCore.DEFAULT_HTTP_FLUSH_THRESHOLD_BYTES,
                                checkCancelled = { transferCancelled }
                            ).use { chunkedOut ->
                                GlideDropCodec.writeDvzipCpio(candidate.entries, chunkedOut) { doneBytes ->
                                    if (transferCancelled) throw IOException("Transfer cancelled")
                                    val now = System.currentTimeMillis()
                                    if (now - lastUpdate >= 200L || doneBytes >= total) {
                                        lastUpdate = now
                                        val pct = ((doneBytes * 100L) / total).toInt().coerceIn(0, 99)
                                        reportProgress(candidate.label, pct, minOf(doneBytes, total), total, startedAt, candidate.fileCount, isSending = true, peerName = candidate.peerName)
                                    }
                                }
                            }
                            sock.soTimeout = RECEIVER_CONFIRMATION_TIMEOUT_MS
                            reportFinalizing(candidate.label, total, candidate.fileCount, isSending = true, phase = "Finalizing transfer on ${candidate.peerName}…")
                            val ackHead = readHttpRequestHead(inp)
                            if (ackHead != null && ackHead.method == "POST" && ackHead.path == "/P2pPullAck") {
                                readHttpBodyBytesBounded(inp, ackHead.headers, MAX_HTTP_META_BODY_BYTES)
                                writeHttpResponse(out, 200, "OK", ByteArray(0), close = true)
                                pullOk = !transferCancelled
                                if (pullOk) {
                                    reportProgress(candidate.label, 100, total, total, startedAt, candidate.fileCount, isSending = true, peerName = candidate.peerName)
                                }
                            } else {
                                writeHttpResponse(out, 400, "Bad Request", ByteArray(0), close = true)
                            }
                        } catch (t: Throwable) {
                            log("5GHz /P2pPull stream error from $remote: ${t.message}")
                        } finally {
                            candidate.pullCompleted.complete(pullOk)
                            pendingDesktopP2pPeers.remove(actualFp)
                            if (activeTransferSocket === tlsSockRef) activeTransferSocket = null
                            if (isP2pLink) {
                                activeTransferIsP2p = false
                                scheduleWifiDirectIdleTeardown(5_000L)
                            }
                            clearProgressNotification()
                        }
                        break
                    }
                    method == "POST" && path == "/Ask" -> {
                        if (verifiedDesktopMtls && !isTrustedPeer(verifiedClientTlsFp) && !allowDesktopAsk(remoteIp)) {
                            log("Rate-limited /Ask from untrusted desktop peer $remoteIp")
                            writeHttpResponse(out, 429, "Too Many Requests", ByteArray(0), close = true)
                            break
                        }
                        if (!ownsReceiveTransfer && !beginIncomingTransfer(receiveOwner, wifiHandoff = isP2pLink)) {
                            writeHttpResponse(out, 409, "Conflict", ByteArray(0), close = true)
                            break
                        }
                        ownsReceiveTransfer = true
                        if (isP2pLink) {
                            incomingWifiHandshakePending = false
                            activeTransferIsP2p = true
                        }
                        connectionAskApproved = false
                        approvedResumeSession = null
                        activeTransferSocket = sock
                        val bodyBytes = try {
                            readHttpBodyBytesBounded(inp, headers, MAX_HTTP_META_BODY_BYTES)
                        } catch (e: HttpFramingException) {
                            writeHttpResponse(out, e.statusCode, e.reason, ByteArray(0), close = true)
                            break
                        }
                        val askDict = runCatching { GlideDropCodec.decodeBplistDict(bodyBytes) }.getOrNull()
                        if (askDict == null) {
                            log("Rejected malformed bplist /Ask from $remote")
                            writeHttpResponse(out, 400, "Bad Request", ByteArray(0), close = true)
                            break
                        }
                        lastApprovedFiles = approvedReceiveFiles(askDict)
                        val sender = sanitizeUiText(askDict["SenderComputerName"]?.toString(), maxLen = 64, fallback = "MacBook Pro")
                        lastSenderName = sender
                        @Suppress("UNCHECKED_CAST")
                        val files = (askDict["Files"] as? List<Map<String, Any?>>).orEmpty()
                        @Suppress("UNCHECKED_CAST")
                        val items = (askDict["Items"] as? List<Any?>).orEmpty()
                        val safeItems = items.mapNotNull { item ->
                            sanitizeUiText(item?.toString(), maxLen = 512, fallback = "").takeIf { it.isNotEmpty() }
                        }

                        val summarizedNames = GlideDropProtocolCore.summarizeManifestForDisplay(lastApprovedFiles, maxLabels = 6)
                        val fileNames = if (summarizedNames.isNotEmpty()) {
                            summarizedNames
                        } else {
                            files.mapNotNull { f ->
                                sanitizeUiText(f["FileName"]?.toString(), maxLen = 160, fallback = "").takeIf { it.isNotEmpty() }
                            }
                        }
                        val totalAskBytes = files.sumOf { (it["FileSize"] as? Number)?.toLong() ?: 0L }
                        lastAskLabel = fileNames.firstOrNull() ?: "Incoming Transfer"
                        val countedFiles = lastApprovedFiles.sumOf {
                            when {
                                it.isTreeRoot -> (it.treeFileCount ?: 1L).toInt()
                                it.isDirectory -> 0
                                else -> 1
                            }
                        }
                        lastAskFileCount = maxOf(1, if (countedFiles > 0) countedFiles else fileNames.size)
                        lastAskTotalBytes = totalAskBytes

                        val summary = if (fileNames.isNotEmpty()) {
                            "${fileNames.joinToString(", ")} (${formatBytes(totalAskBytes)})"
                        } else if (safeItems.isNotEmpty()) {
                            safeItems.joinToString(", ") { sanitizeUiText(it, maxLen = 120) }
                        } else {
                            "GlideDrop item"
                        }

                        log("ASK from $sender: $summary")
                        val sessionToken = headers["x-glidedrop-token"]
                        val preApprovedAsk = isTrustedPeerAutoAccept(autoAccept, verifiedClientTlsFp, ::isTrustedPeer) ||
                            consumePreApprovedIncomingSessionToken(sessionToken, verifiedClientTlsFp)
                        reportConnecting(
                            label = lastAskLabel,
                            total = totalAskBytes,
                            fileCount = lastAskFileCount,
                            isSending = false,
                            phase = if (preApprovedAsk) "Starting incoming stream…" else "Waiting for your approval…",
                            peerName = sender
                        )
                        var rememberedTrust = false
                        val accepted = if (preApprovedAsk) {
                            onConsentNotification?.invoke(null, null)
                            true
                        } else {
                            val sasCode = if (verifiedDesktopMtls && isValidSha256Fingerprint(verifiedClientTlsFp)) {
                                val localFp = getLocalTlsFingerprint()
                                if (localFp.isNotBlank()) GlideDropProtocolCore.computeSasVerificationCode(verifiedClientTlsFp!!, localFp) else null
                            } else null
                            val rememberAtomic = if (verifiedDesktopMtls && isValidSha256Fingerprint(verifiedClientTlsFp)) {
                                AtomicBoolean(false)
                            } else null
                            val okDecision = requestUserConsent(
                                senderName = sender,
                                summary = summary,
                                notifTitle = "Incoming GlideDrop from $sender",
                                fileNames = fileNames,
                                totalBytes = totalAskBytes,
                                verificationCode = sasCode,
                                rememberPeer = rememberAtomic
                            )
                            rememberedTrust = okDecision && (rememberAtomic?.get() == true)
                            okDecision
                        }

                        if (!accepted || transferCancelled) {
                            log("Declined transfer from $sender")
                            writeHttpResponse(out, 403, "Forbidden", ByteArray(0), close = true)
                            break
                        }
                        if (rememberedTrust && isValidSha256Fingerprint(verifiedClientTlsFp)) {
                            trustPeer(verifiedClientTlsFp!!)
                        }
                        if (isP2pLink && !verifiedDesktopMtls && sender.isNotBlank() && sender != "MacBook Pro") {
                            learnedMacName = sender
                        }
                        connectionAskApproved = true

                        val requestedResumeTid = TransferResumeBitmap.parseRequestedResumeTransferId(
                            askDict = askDict,
                            manifest = lastApprovedFiles,
                            urlItemsEmpty = safeItems.isEmpty()
                        )
                        val resumeBitmap = if (requestedResumeTid != null && lastApprovedFiles.isNotEmpty()) {
                            val target = lastApprovedFiles[0]
                            val targetSize = (target.size ?: 0L).coerceAtLeast(0L)
                            val partialDir = File(context.filesDir, "partial")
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

                        val rxLinkBatch = ArrayList<ReceivedItem>(safeItems.size)
                        for (rawItem in safeItems) {
                            val safeUrl = UriSecurity.parseSafeWebUri(rawItem)?.toString() ?: continue
                            val rec = ReceivedItem(
                                title = sanitizeUiText("Shared Link from $sender", maxLen = 120, fallback = "Shared Link"),
                                pathOrUrl = safeUrl,
                                isUrl = true,
                                sizeBytes = safeUrl.length.toLong(),
                                isOutgoing = false,
                                peerName = sender,
                                textContent = safeUrl
                            )
                            rxLinkBatch.add(rec)
                            onItemReceived?.invoke(rec)
                            log("Stored link from $sender: $safeUrl")
                        }
                        recordHistoryItems(rxLinkBatch)

                        val respMap = LinkedHashMap<String, Any>(
                            mapOf(
                                "ReceiverComputerName" to deviceName,
                                "ReceiverModelName" to deviceModel,
                                "ReceiverMediaCapabilities" to GlideDropCodec.MEDIA_CAPABILITIES_BYTES,
                                "IsAirDropable" to true // Apple AWDL Discover wire-protocol bplist key
                            )
                        )
                        if (resumeBitmap != null) {
                            respMap["ResumeMode"] = TransferResumeBitmap.RESUME_MODE_V1
                            respMap["ResumeChunkBytes"] = TransferResumeBitmap.RESUME_CHUNK_BYTES
                            respMap["ResumeBitmap"] = resumeBitmap.bitsetCopy()
                        }
                        val resp = GlideDropCodec.encodeBplist(respMap)
                        writeHttpResponse(out, 200, "OK", resp)
                        sock.soTimeout = 60_000
                    }
                    method == "POST" && path == "/Upload" -> {
                        if (!connectionAskApproved) {
                            log("Rejected unauthorized /Upload from $remote without approved /Ask")
                            writeHttpResponse(out, 403, "Forbidden", ByteArray(0), close = true)
                            break
                        }
                        connectionAskApproved = false
                        val resumeSession = approvedResumeSession
                        approvedResumeSession = null
                        val isResumeUpload = TransferResumeBitmap.isResumeUploadContentType(headers)
                        if (isResumeUpload && resumeSession == null) {
                            writeHttpResponse(out, 400, "Bad Request", ByteArray(0), close = true)
                            break
                        }
                        val claimedTotal = headers["totalbytes"]?.toLongOrNull()
                        if (isResumeUpload && resumeSession != null && claimedTotal != null &&
                            claimedTotal != resumeSession.expectedWireBytes && claimedTotal != resumeSession.totalBytes
                        ) {
                            writeHttpResponse(out, 400, "Bad Request", ByteArray(0), close = true)
                            break
                        }
                        stopBleScanOnly()
                        stopBleAdvertisingOnly()
                        activeTransferSocket = sock
                        sock.soTimeout = 15_000
                        val expectedBytes = if (isResumeUpload && resumeSession != null) {
                            resumeSession.totalBytes
                        } else {
                            (headers["totalbytes"]?.toLongOrNull() ?: 0L).let {
                                if (it > 0L) it else lastAskTotalBytes
                            }
                        }
                        val label = if (isResumeUpload && resumeSession != null) resumeSession.fileName else lastAskLabel
                        val fileCount = if (isResumeUpload) 1 else lastAskFileCount
                        val rawBody = openHttpBodyStream(inp, headers)
                        val startedAt = System.currentTimeMillis()
                        val extractedCounter = AtomicInteger(0)
                        val lastProgressMs = AtomicLong(0L)
                        val doneBytesRef = AtomicLong(0L)
                        val received = if (isResumeUpload && resumeSession != null) {
                            var initialDone = -1L
                            val completedPart = TransferResumeBitmap.receiveChunksIntoPartialFile(
                                rawIn = rawBody,
                                partialDir = File(context.filesDir, "partial"),
                                session = resumeSession,
                                checkCancelled = { transferCancelled }
                            ) { doneBytes, total ->
                                if (initialDone < 0L) {
                                    initialDone = doneBytes
                                }
                                val now = System.currentTimeMillis()
                                val prev = lastProgressMs.get()
                                if ((prev == 0L || now - prev >= 250L || doneBytes >= total) &&
                                    lastProgressMs.compareAndSet(prev, now)
                                ) {
                                    val pct = ((doneBytes * 100L) / total.coerceAtLeast(1L)).toInt().coerceIn(0, 99)
                                    val phase = if (initialDone > 0L) "Resuming file" else null
                                    reportProgress(
                                        label = label,
                                        pct = pct,
                                        done = minOf(doneBytes, total),
                                        total = total,
                                        startedAtMs = startedAt,
                                        fileCount = 1,
                                        isSending = false,
                                        peerName = lastSenderName,
                                        phaseOverride = phase,
                                        initialDoneBytes = initialDone.coerceAtLeast(0L)
                                    )
                                }
                            }
                            reportFinalizing(
                                label = label,
                                total = resumeSession.totalBytes,
                                fileCount = 1,
                                isSending = false,
                                phase = "Finalizing in Downloads…",
                                peerName = lastSenderName
                            )
                            listOf(
                                publishCompletedPartialToDownloads(
                                    partFile = completedPart,
                                    fileName = resumeSession.fileName,
                                    sender = lastSenderName,
                                    sessionSocket = sock
                                )
                            )
                        } else {
                            val bodyStream = if (expectedBytes > 0L) {
                                reportProgress(label, 0, 0L, expectedBytes, startedAt, fileCount, isSending = false, peerName = lastSenderName)
                                object : InputStream() {
                                    override fun read(): Int {
                                        if (transferCancelled) throw IOException("Transfer cancelled")
                                        return rawBody.read().also { if (it >= 0) doneBytesRef.incrementAndGet() }
                                    }
                                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                                        if (transferCancelled) throw IOException("Transfer cancelled")
                                        val n = rawBody.read(b, off, len)
                                        if (n > 0) {
                                            val done = doneBytesRef.addAndGet(n.toLong())
                                            val now = System.currentTimeMillis()
                                            val prev = lastProgressMs.get()
                                            if ((now - prev >= 350L || done >= expectedBytes) &&
                                                lastProgressMs.compareAndSet(prev, now)
                                            ) {
                                                val pct = ((done * 100L) / expectedBytes).toInt().coerceIn(0, 99)
                                                val count = extractedCounter.get()
                                                val phase = if (fileCount > 1 && count > 0) "Receiving $count / $fileCount files" else null
                                                reportProgress(label, pct, minOf(done, expectedBytes), expectedBytes, startedAt, fileCount, isSending = false, peerName = lastSenderName, phaseOverride = phase)
                                            }
                                        }
                                        return n
                                    }
                                }
                            } else {
                                rawBody
                            }
                            receiveArchiveToDownloads(
                                input = bodyStream,
                                sender = lastSenderName,
                                approvedFiles = lastApprovedFiles,
                                onFileExtracted = { count ->
                                    extractedCounter.set(count)
                                    val now = System.currentTimeMillis()
                                    val prev = lastProgressMs.get()
                                    if (now - prev >= 350L && lastProgressMs.compareAndSet(prev, now)) {
                                        val done = doneBytesRef.get()
                                        val totalForPct = if (expectedBytes > 0L) expectedBytes else 1L
                                        val pct = if (expectedBytes > 0L) ((done * 100L) / totalForPct).toInt().coerceIn(0, 99) else 0
                                        val phase = if (fileCount > 1) "Receiving $count / $fileCount files" else null
                                        reportProgress(label, pct, minOf(done, totalForPct), totalForPct, startedAt, fileCount, isSending = false, peerName = lastSenderName, phaseOverride = phase)
                                    }
                                }
                            )
                        }
                        reportProgress(label, 100, expectedBytes, expectedBytes, startedAt, fileCount, isSending = false, peerName = lastSenderName)
                        val summarizedHistory = summarizeReceivedFolderHistory(received)
                        recordHistoryItems(summarizedHistory)
                        for (rec in summarizedHistory) {
                            onItemReceived?.invoke(rec)
                            log("Saved to Downloads/GlideDrop/${rec.title} (${formatBytes(rec.sizeBytes)})")
                        }
                        writeHttpResponse(out, 200, "OK", ByteArray(0))
                        break
                    }
                    else -> {
                        writeHttpResponse(out, 400, "Bad Request", ByteArray(0), close = true)
                        break
                    }
                }
            }
        } catch (t: Throwable) {
            if ((isUsbLoopback || isUsbNcm) && AndroidUsbTransport.isUsbDisconnectError(t)) {
                val msg = "USB cable disconnected — transfer stopped cleanly. Retry or use Same Wi-Fi / 5 GHz Direct."
                lastTransferError = msg
                log(msg)
            } else {
                log("RX session ($remote) ended: ${t.message}")
            }
        } finally {
            if (ownsReceiveTransfer) {
                releaseTransferLocks()
                if (activeTransferSocket === tlsSockRef) activeTransferSocket = null
                clearProgressNotification()
                if (isP2pLink) {
                    activeTransferIsP2p = false
                    clearLastMacSessionState()
                    scheduleWifiDirectIdleTeardown(5_000L)
                }
                transferMutex.unlock(receiveOwner)
            } else if (isP2pLink && !transferMutex.isLocked) {
                clearProgressNotification()
            }
            if (_running.value) {
                if (bleScanCallback == null) {
                    restartBleScanOnly()
                }
                if (activeAdvertiseCallbacks.isEmpty()) {
                    restartBleAdvertisingOnly()
                }
            }
            runCatching { tlsSockRef?.close() }
            runCatching { rawClient.close() }
        }
    }

    // =========================================================================
    // Pure P2P Outgoing Transfers (Direct BLE L2CAP)
    // =========================================================================

    val isTransferInProgress: Boolean
        get() = incomingWifiHandshakePending || transferMutex.isLocked || _transferProgress.value != null || pendingMacTx != null || activeTransferSocket != null

    fun sendSpecsAsync(
        peer: GlideDropPeer,
        specs: List<OutgoingUriSpec>,
        protocol: TransferProtocol? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ): Job = scope.launch {
        val ok = sendSpecsToPeer(peer, specs, protocol)
        onComplete?.let { cb ->
            withContext(Dispatchers.Main) { cb(ok) }
        }
    }

    fun sendTextSnippetAsync(
        peer: GlideDropPeer,
        text: String,
        protocol: TransferProtocol? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ): Job = scope.launch {
        val ok = sendTextSnippetToPeer(peer, text, protocol)
        onComplete?.let { cb ->
            withContext(Dispatchers.Main) { cb(ok) }
        }
    }

    private fun buildOutgoingEntriesForSpecs(specs: List<OutgoingUriSpec>): List<GlideDropCodec.OutgoingEntry> {
        return specs.mapNotNull { spec ->
            if (spec.isDirectory && spec.relativePath != null) {
                val cleanRel = GlideDropCodec.safeRelativePath(spec.relativePath)
                GlideDropCodec.OutgoingEntry(
                    name = cleanRel,
                    size = 0L,
                    isDirectory = true,
                    relativePath = cleanRel
                )
            } else {
                spec.uri?.let { uri ->
                    resolveUriEntry(
                        uri = uri,
                        relativePath = spec.relativePath,
                        knownSize = if (spec.relativePath != null && spec.sizeBytes >= 0L) spec.sizeBytes else null
                    )
                }
            }
        }
    }

    fun startBrowserShareAsync(
        specs: List<OutgoingUriSpec>,
        texts: List<String> = emptyList(),
        pin: String? = null,
        onError: (String) -> Unit = {}
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val entries = ArrayList<GlideDropCodec.OutgoingEntry>(buildOutgoingEntriesForSpecs(specs))
                texts.forEachIndexed { idx, txt ->
                    val clean = txt.trim()
                    if (clean.isNotEmpty()) {
                        val b = clean.toByteArray(StandardCharsets.UTF_8)
                        entries.add(
                            GlideDropCodec.OutgoingEntry(
                                name = "Note-${idx + 1}.txt",
                                size = b.size.toLong(),
                                mtimeSec = 0L,
                                sourceUriOrPath = clean,
                                openStream = { java.io.ByteArrayInputStream(b) }
                            )
                        )
                    }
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
        clearCachedQrShareImage(context)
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

    private fun createAndroidQrFileSink(remote: RemoteShareFile): ShareFileSink {
        val resolver = context.contentResolver
        val leafName = GlideDropCodec.safeFileName(remote.name)
        val ext = leafName.substringAfterLast('.', "").lowercase(java.util.Locale.US)
        val mime = if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        } else {
            "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, leafName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GlideDrop")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Cannot create Downloads item for $leafName")
        val rawOut = try {
            (resolver.openOutputStream(uri, "w")
                ?: throw IOException("Cannot open Downloads stream for $leafName")).buffered(131_072)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        val sinkState = AtomicInteger(0) // 0 = open, 1 = committed, 2 = aborted
        return object : ShareFileSink {
            override val outputStream = rawOut
            override fun commit(): String {
                if (!sinkState.compareAndSet(0, 1)) {
                    throw IOException("Download cancelled")
                }
                rawOut.close()
                val updated = resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                    null,
                    null
                )
                if (updated != 1) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw IOException("Cannot finalize Downloads item $leafName")
                }
                val sender = browserShareReceiver.snapshot()?.senderName?.ifBlank { "QR Share" } ?: "QR Share"
                recordHistoryItem(
                    ReceivedItem(
                        title = leafName,
                        pathOrUrl = uri.toString(),
                        isUrl = false,
                        sizeBytes = remote.size,
                        isOutgoing = false,
                        peerName = sender
                    )
                )
                log("Saved encrypted QR file $leafName into Downloads/GlideDrop")
                return uri.toString()
            }
            override fun abort() {
                if (sinkState.compareAndSet(0, 2)) {
                    runCatching { rawOut.close() }
                    runCatching { resolver.delete(uri, null, null) }
                }
            }
        }
    }

    fun downloadQrFile(fileIndex: Int) {
        browserShareReceiver.downloadFile(
            fileIndex = fileIndex,
            sinkFactory = { remote -> createAndroidQrFileSink(remote) }
        )
    }

    fun downloadAllQrFiles() {
        browserShareReceiver.downloadAll(
            sinkFactory = { remote -> createAndroidQrFileSink(remote) }
        )
    }

    suspend fun sendSpecsToPeer(
        peer: GlideDropPeer,
        specs: List<OutgoingUriSpec>,
        protocol: TransferProtocol? = null
    ): Boolean =
        withContext(Dispatchers.IO) {
            if (specs.isEmpty()) return@withContext false
            val peerClean = peer.name.substringBefore(" (PSM").trim().ifEmpty { learnedMacName ?: "MacBook Pro" }
            val entries = buildOutgoingEntriesForSpecs(specs)
            if (entries.isEmpty()) {
                clearProgressNotification()
                log("No readable files selected")
                return@withContext false
            }
            val fileOnlyCount = entries.count { !it.isDirectory }.coerceAtLeast(1)
            val totalStagedBytes = calculateAggregateStagedBytes(entries.filterNot { it.isDirectory }.map { it.size })
            val summaryLabels = GlideDropCodec.summarizeRelativePaths(
                entries.map { (it.relativePath ?: it.name) to it.isDirectory },
                maxLabels = 2
            )
            val displayLabel = summaryLabels.firstOrNull()
                ?: formatMultiFileDisplayLabel(entries.first().name, fileOnlyCount)
            reportConnecting(
                label = displayLabel,
                total = totalStagedBytes,
                fileCount = fileOnlyCount,
                isSending = true,
                phase = "Preparing $fileOnlyCount item(s)…",
                peerName = peerClean
            )
            return@withContext dispatchOutgoingTransfer(peer, entries, null, protocol)
        }

    fun inspectUriMeta(uri: Uri): Pair<String, Long> {
        if (!UriSecurity.isSafeShareUri(context, uri)) {
            return "shared_file" to 0L
        }
        if (uri.scheme == "file") {
            val f = File(uri.path ?: return "shared_file" to 0L)
            return (f.name.ifEmpty { "shared_file" }) to f.length().coerceAtLeast(0L)
        }
        val cr = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "shared_file"
        var size = -1L
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                        if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                    }
                }
        }
        if (size < 0L) {
            runCatching {
                cr.openFileDescriptor(uri, "r")?.use { pfd ->
                    if (pfd.statSize >= 0L) size = pfd.statSize
                }
            }
        }
        return name to size.coerceAtLeast(0L)
    }

    suspend fun sendTextSnippetToPeer(
        peer: GlideDropPeer,
        text: String,
        protocol: TransferProtocol? = null
    ): Boolean =
        withContext(Dispatchers.IO) {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return@withContext false
            if (UriSecurity.isSafeWebUrl(trimmed)) {
                return@withContext sendUrlToPeer(peer, trimmed, protocol)
            }
            when (resolveOutgoingTransportRoute(peer, protocol)) {
                OutgoingTransportRoute.LOCALSEND_HTTPS ->
                    return@withContext sendViaLocalSend(peer, emptyList(), url = null, textSnippets = listOf(trimmed))
                OutgoingTransportRoute.QUICK_SHARE_LAN ->
                    return@withContext sendViaQuickShare(peer, emptyList(), url = null, textSnippets = listOf(trimmed))
                else -> Unit
            }
            val bytes = trimmed.toByteArray(StandardCharsets.UTF_8)
            val stamp = java.text.SimpleDateFormat("HHmmss", java.util.Locale.US).format(Date())
            val entry = GlideDropCodec.OutgoingEntry(
                name = "Note-$stamp.txt",
                size = bytes.size.toLong(),
                openStream = { bytes.inputStream() }
            )
            return@withContext dispatchOutgoingTransfer(peer, listOf(entry), null, protocol)
        }

    suspend fun sendUrlToPeer(
        peer: GlideDropPeer,
        url: String,
        protocol: TransferProtocol? = null
    ): Boolean =
        withContext(Dispatchers.IO) {
            return@withContext dispatchOutgoingTransfer(peer, emptyList(), url, protocol)
        }

    private suspend fun dispatchOutgoingTransfer(
        peer: GlideDropPeer,
        entries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        protocol: TransferProtocol?
    ): Boolean {
        val payloadBytes = entries.sumOf { it.size.coerceAtLeast(0L) }
        return when (resolveOutgoingTransportRoute(peer, protocol)) {
            OutgoingTransportRoute.GLIDEDROP_USB -> {
                val reverseReachable = AndroidUsbTransport.isReverseUsbTunnelReachable(
                    port = AndroidUsbTransport.USB_REVERSE_MTLS_PORT,
                    timeoutMs = 150
                )
                if (reverseReachable && cachedUsbReversePeer == null) {
                    probeUsbReversePeerIdentityIfNeeded(force = true)
                }
                val snapshot = buildRouteSnapshotForPeer(
                    peer = peer,
                    payloadBytes = payloadBytes,
                    reverseReachableOverride = reverseReachable
                )
                val usbHost = snapshot.usbHost?.takeIf { it.isNotBlank() }
                val usbPort = snapshot.usbPort.takeIf { it in 1..65535 }
                if (usbHost == null || usbPort == null) {
                    lastTransferError = "USB endpoint unreachable — reconnect cable or use Same Wi-Fi"
                    log("USB send aborted for ${peer.id}: endpoint unreachable (reverseReachable=$reverseReachable)")
                    clearProgressNotification()
                    return false
                }
                val fp = snapshot.tlsFingerprint
                    ?: desktopPeerTlsFingerprints[peer.id]
                    ?: desktopPeerTlsFingerprints[peer.host]
                    ?: cachedUsbReversePeer?.fp
                sendOverDesktopMtlsHttps(
                    peer = peer,
                    rawEntries = entries,
                    url = url,
                    targetHostOverride = usbHost,
                    targetPortOverride = usbPort,
                    tlsFingerprintOverride = fp,
                    transportMode = TransferProtocol.USB_CABLE
                )
            }
            OutgoingTransportRoute.GLIDEDROP_LAN -> {
                val snapshot = buildRouteSnapshotForPeer(peer = peer, payloadBytes = payloadBytes)
                val lanHost = snapshot.lanHost?.takeIf { it.isNotBlank() }
                    ?: peer.host.takeIf { !it.startsWith("ble://") }
                val lanPort = snapshot.lanPort.takeIf { it in 1..65535 }
                    ?: peer.port.takeIf { it in 1..65535 }
                if (lanHost == null || lanPort == null) {
                    lastTransferError = "Same Wi-Fi endpoint unavailable for ${peer.name}"
                    log("Same Wi-Fi send aborted for ${peer.id}: endpoint unavailable")
                    clearProgressNotification()
                    return false
                }
                val fp = snapshot.tlsFingerprint
                    ?: desktopPeerTlsFingerprints[peer.id]
                    ?: desktopPeerTlsFingerprints[peer.host]
                sendOverDesktopMtlsHttps(
                    peer = peer,
                    rawEntries = entries,
                    url = url,
                    targetHostOverride = lanHost,
                    targetPortOverride = lanPort,
                    tlsFingerprintOverride = fp,
                    transportMode = TransferProtocol.SAME_WIFI_LAN
                )
            }
            OutgoingTransportRoute.GLIDEDROP_WIFI_DIRECT -> {
                val targetBlePeer = resolveBleMacPeerForTarget(peer)
                if (targetBlePeer != null) {
                    sendOverBleL2cap(entries, url, targetBlePeer, forceBleOnly = false)
                } else if (peer.id == "usb-reverse" || matchLanRouteForPeer(peer)?.platform.equals("macOS", ignoreCase = true)) {
                    lastTransferError = "Bluetooth LE peer out of range for 5 GHz Direct"
                    log("5GHz Wi-Fi Direct aborted for ${peer.id}: Mac Bluetooth LE peer not in range")
                    clearProgressNotification()
                    false
                } else {
                    sendOverDesktopMtlsHttps(
                        peer = peer,
                        rawEntries = entries,
                        url = url,
                        transportMode = TransferProtocol.WIFI_DIRECT_5GHZ
                    )
                }
            }
            OutgoingTransportRoute.GLIDEDROP_BLE -> {
                sendOverBleL2cap(entries, url, peer, forceBleOnly = true)
            }
            OutgoingTransportRoute.LOCALSEND_HTTPS -> {
                sendViaLocalSend(peer, entries, url)
            }
            OutgoingTransportRoute.QUICK_SHARE_LAN -> {
                sendViaQuickShare(peer, entries, url)
            }
            OutgoingTransportRoute.GLIDEDROP_AUTO -> {
                when {
                    peer.id == "usb-reverse" -> dispatchOutgoingTransfer(peer, entries, url, TransferProtocol.USB_CABLE)
                    isDesktopKmpPeer(peer) -> sendOverDesktopMtlsHttps(peer, entries, url)
                    else -> sendOverBleL2cap(entries, url, peer)
                }
            }
        }
    }

    private suspend fun sendViaLocalSend(
        peer: GlideDropPeer,
        entries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        textSnippets: List<String> = emptyList()
    ): Boolean = withContext(Dispatchers.IO) {
        lastTransferError = null
        if (entries.any { it.isDirectory }) {
            lastTransferError = "LocalSend does not support nested folders"
            clearProgressNotification()
            return@withContext false
        }
        val fileEntries = entries.filterNot { it.isDirectory }
        val resolvedHost = peer.routes?.lanHost?.trim()?.takeIf { isNonLoopbackLanIpv4(it) }
            ?: peer.host.trim()
        val targetPeer = localSendMdnsPeersById[peer.id]
            ?: localSendMulticastPeersById[peer.id]
            ?: LocalSendPeer(
                host = resolvedHost,
                port = peer.routes?.localSendPort?.takeIf { it in 1..65535 } ?: peer.port,
                protocol = if (peer.routes?.localSendHttps != false) LocalSendProtocol.HTTPS else LocalSendProtocol.HTTP,
                alias = peer.name,
                fingerprint = peer.routes?.localSendFingerprint.orEmpty()
            )
        if (targetPeer.host.isBlank() || targetPeer.port !in 1..65535) {
            lastTransferError = "LocalSend endpoint unavailable for ${peer.name}"
            clearProgressNotification()
            return@withContext false
        }

        val items = ArrayList<LocalSendOutgoingItem>(fileEntries.size + textSnippets.size + (if (url != null) 1 else 0))
        for (entry in fileEntries) {
            val safeName = GlideDropCodec.safeFileName(entry.name)
            val directFile = entry.sourceUriOrPath.takeIf { it.isNotBlank() && !it.contains("://") }
                ?.let { File(it) }
                ?.takeIf { it.isFile && it.canRead() }
            items.add(
                LocalSendOutgoingItem(
                    id = UUID.randomUUID().toString(),
                    fileName = safeName,
                    size = entry.size.coerceAtLeast(0L),
                    fileType = LocalSendOutgoingItem.guessMimeType(safeName),
                    openStream = entry.openStream,
                    sourceFile = directFile
                )
            )
        }
        if (!url.isNullOrBlank()) {
            items.add(LocalSendOutgoingItem.fromText(url, fileName = "link.txt", includePreview = true))
        }
        for (snippet in textSnippets) {
            if (snippet.isNotBlank()) {
                items.add(LocalSendOutgoingItem.fromText(snippet, fileName = "message.txt", includePreview = true))
            }
        }
        if (items.isEmpty()) {
            clearProgressNotification()
            return@withContext false
        }

        transferMutex.withLock {
            acquireTransferLocks()
            val cancelSignal = AtomicBoolean(false)
            synchronized(pendingTxLock) {
                transferCancelled = false
                activeInteropCancelSignal = cancelSignal
            }
            var ephemeralEngine: LocalSendEngine? = null
            try {
                val engine = localSendEngine ?: LocalSendEngine(
                    onLog = { log(it) },
                    stateDir = context.filesDir
                ).also { ephemeralEngine = it }
                val senderInfo = engine.currentDeviceInfo() ?: LocalSendDeviceInfo(
                    alias = deviceName,
                    deviceModel = deviceModel,
                    deviceType = LocalSendDeviceType.MOBILE,
                    fingerprint = getLocalTlsFingerprint().ifEmpty { serviceId.padEnd(64, '0').take(64) },
                    port = LocalSendConstants.DEFAULT_PORT,
                    protocol = targetPeer.protocol
                )
                val peerLabel = sanitizeUiText(peer.name, 64, "LocalSend Peer")
                val totalBytes = items.sumOf { it.size.coerceAtLeast(0L) }
                val label = items.first().fileName
                val startedAt = System.currentTimeMillis()
                var currentPin: String? = null
                var attempt = 0
                while (attempt < 5) {
                    attempt++
                    reportConnecting(
                        label = label,
                        total = totalBytes,
                        fileCount = items.size,
                        isSending = true,
                        phase = if (currentPin == null) "Connecting via LocalSend…" else "Verifying LocalSend PIN…",
                        peerName = peerLabel
                    )
                    val result = engine.sendToPeer(
                        peer = targetPeer,
                        items = items,
                        senderInfo = senderInfo,
                        pin = currentPin,
                        isCancelled = { transferCancelled || cancelSignal.get() },
                        onProgress = { p ->
                            val total = p.sessionTotalBytes.coerceAtLeast(1L)
                            val done = p.sessionBytesTransferred.coerceIn(0L, total)
                            val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
                            reportProgress(
                                label = p.fileName,
                                pct = pct,
                                done = done,
                                total = total,
                                startedAtMs = startedAt,
                                fileCount = p.totalFiles.coerceAtLeast(1),
                                isSending = true,
                                peerName = peerLabel,
                                phaseOverride = "Sending via LocalSend"
                            )
                        }
                    )
                    when (result) {
                        is LocalSendSendResult.Success -> {
                            reportProgress(label, 100, totalBytes, totalBytes, startedAt, items.size, isSending = true, peerName = peerLabel)
                            if (fileEntries.isNotEmpty() || url != null) {
                                recordDesktopOutgoingHistory(fileEntries, url, peerLabel)
                            }
                            if (textSnippets.isNotEmpty()) {
                                recordHistoryItems(
                                    textSnippets.map { txt ->
                                        ReceivedItem(
                                            title = sanitizeUiText(txt, 120, "Sent text"),
                                            pathOrUrl = txt,
                                            isUrl = false,
                                            sizeBytes = txt.toByteArray(StandardCharsets.UTF_8).size.toLong(),
                                            isOutgoing = true,
                                            peerName = peerLabel,
                                            textContent = txt
                                        )
                                    }
                                )
                            }
                            return@withLock true
                        }
                        is LocalSendSendResult.PinRequired -> {
                            if (transferCancelled || cancelSignal.get()) {
                                lastTransferError = "Transfer cancelled"
                                return@withLock false
                            }
                            _transferProgress.value = null
                            clearProgressNotification()
                            val entered = requestOutgoingLocalSendPin(peerLabel)
                            if (entered.isNullOrBlank()) {
                                lastTransferError = "LocalSend PIN required or cancelled"
                                return@withLock false
                            }
                            currentPin = entered
                        }
                        is LocalSendSendResult.Declined -> {
                            lastTransferError = "Transfer declined by $peerLabel"
                            return@withLock false
                        }
                        is LocalSendSendResult.Busy -> {
                            lastTransferError = "$peerLabel is busy with another transfer"
                            return@withLock false
                        }
                        is LocalSendSendResult.Cancelled -> {
                            lastTransferError = "Transfer cancelled"
                            return@withLock false
                        }
                        is LocalSendSendResult.Failed -> {
                            lastTransferError = result.message
                            return@withLock false
                        }
                    }
                }
                lastTransferError = "PIN required or invalid"
                return@withLock false
            } finally {
                dismissLocalSendPin()
                synchronized(pendingTxLock) {
                    if (activeInteropCancelSignal === cancelSignal) activeInteropCancelSignal = null
                }
                runCatching { ephemeralEngine?.close() }
                clearProgressNotification()
                releaseTransferLocks()
            }
        }
    }

    private suspend fun sendViaQuickShare(
        peer: GlideDropPeer,
        entries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        textSnippets: List<String> = emptyList()
    ): Boolean = withContext(Dispatchers.IO) {
        lastTransferError = null
        if (entries.any { it.isDirectory }) {
            lastTransferError = "Quick Share does not support nested folders"
            clearProgressNotification()
            return@withContext false
        }
        val fileEntries = entries.filterNot { it.isDirectory }
        val qsPeer = resolveEffectiveQuickSharePeer(peer)
        val lanHost = (qsPeer?.host?.takeIf { isNonLoopbackLanIpv4(it) }
            ?: peer.routes?.lanHost?.takeIf { isNonLoopbackLanIpv4(it) }
            ?: peer.host.takeIf { isNonLoopbackLanIpv4(it) }).orEmpty().trim()
        val lanPort = qsPeer?.port?.takeIf { it in 1..65535 }
            ?: peer.routes?.quickSharePort?.takeIf { it in 1..65535 }
            ?: peer.port.takeIf { it in 1..65535 }
            ?: 0
        val btMac = (qsPeer?.bluetoothMac ?: peer.routes?.quickShareBtMac)?.trim().orEmpty()
        val lanUsable = lanHost.isNotEmpty() && lanPort in 1..65535 &&
            (resolveActiveStaWifiNetwork() != null || isMobileHotspotActive()) &&
            isSameLocalSubnet(lanHost) &&
            ProtocolAvailabilityResolver.defaultTcpReachableProbe(lanHost, lanPort, 650)
        if (!lanUsable && btMac.isEmpty()) {
            lastTransferError = "Quick Share endpoint unavailable for ${peer.name} (turn on Bluetooth or connect to same Wi-Fi)"
            clearProgressNotification()
            return@withContext false
        }
        val routeLogTarget = if (lanUsable) "$lanHost:$lanPort (LAN TCP)" else "BT RFCOMM $btMac"

        val tempStageFiles = ArrayList<File>()
        transferMutex.withLock {
            acquireTransferLocks()
            val cancelSignal = AtomicBoolean(false)
            synchronized(pendingTxLock) {
                transferCancelled = false
                activeInteropCancelSignal = cancelSignal
            }
            try {
                val peerLabel = sanitizeUiText(peer.name, 64, "Quick Share Peer")
                val outgoingFiles = ArrayList<QuickShareEngine.OutgoingFileItem>(fileEntries.size)
                val totalPlannedFileBytes = fileEntries.sumOf { it.size.coerceAtLeast(0L) }
                if (fileEntries.isNotEmpty()) {
                    reportConnecting(
                        label = fileEntries.first().name,
                        total = totalPlannedFileBytes,
                        fileCount = fileEntries.size,
                        isSending = true,
                        phase = "Preparing files for Quick Share…",
                        peerName = peerLabel
                    )
                }
                val copyBuf = ByteArray(65_536)
                for (entry in fileEntries) {
                    if (transferCancelled || cancelSignal.get()) {
                        lastTransferError = "Transfer cancelled"
                        return@withLock false
                    }
                    val safeName = GlideDropCodec.safeFileName(entry.name)
                    val directFile = entry.sourceUriOrPath.takeIf { it.isNotBlank() && !it.contains("://") }
                        ?.let { File(it) }
                        ?.takeIf { it.isFile && it.canRead() }
                    val fileForSend = if (directFile != null) {
                        directFile
                    } else {
                        quickShareOutgoingStageDir.mkdirs()
                        val staged = File.createTempFile("qs-send-", ".tmp", quickShareOutgoingStageDir)
                        tempStageFiles.add(staged)
                        entry.openStream().use { inp ->
                            FileOutputStream(staged).use { fos ->
                                BufferedOutputStream(fos, 65_536).use { bos ->
                                    while (true) {
                                        if (transferCancelled || cancelSignal.get()) {
                                            throw IOException("Transfer cancelled")
                                        }
                                        val n = inp.read(copyBuf)
                                        if (n < 0) break
                                        bos.write(copyBuf, 0, n)
                                    }
                                    bos.flush()
                                }
                            }
                        }
                        staged
                    }
                    outgoingFiles.add(
                        QuickShareEngine.OutgoingFileItem(
                            file = fileForSend,
                            displayName = safeName
                        )
                    )
                }

                val outgoingTexts = ArrayList<QuickShareEngine.OutgoingTextItem>()
                if (!url.isNullOrBlank()) {
                    outgoingTexts.add(
                        QuickShareEngine.OutgoingTextItem(
                            text = url,
                            textType = QuickShareWireProto.TextType.URL
                        )
                    )
                }
                for (snippet in textSnippets) {
                    if (snippet.isNotBlank()) {
                        outgoingTexts.add(QuickShareEngine.OutgoingTextItem(text = snippet))
                    }
                }
                if (outgoingFiles.isEmpty() && outgoingTexts.isEmpty()) {
                    return@withLock false
                }

                val totalBytes = outgoingFiles.sumOf { it.file.length() } +
                    outgoingTexts.sumOf { it.text.toByteArray(StandardCharsets.UTF_8).size.toLong() }
                val itemCount = outgoingFiles.size + outgoingTexts.size
                val label = outgoingFiles.firstOrNull()?.displayName
                    ?: outgoingTexts.firstOrNull()?.title
                    ?: "Transfer"
                val startedAt = System.currentTimeMillis()
                val lastUiMs = AtomicLong(0L)

                reportConnecting(
                    label = label,
                    total = totalBytes,
                    fileCount = itemCount,
                    isSending = true,
                    phase = "Opening Quick Share UKEY2 session…",
                    peerName = peerLabel
                )

                log("Quick Share send started to $peerLabel via $routeLogTarget (items=$itemCount, bytes=$totalBytes)")
                val activeQuickSharePin = AtomicReference<String?>(null)
                val qsListener = object : QuickShareEngine.ClientListener {
                    override fun onPinReady(pinCode: String) {
                        val cleanPin = pinCode.trim().takeIf { it.isNotEmpty() }
                        activeQuickSharePin.set(cleanPin)
                        reportConnecting(
                            label = label,
                            total = totalBytes,
                            fileCount = itemCount,
                            isSending = true,
                            phase = "Waiting for $peerLabel to accept…",
                            peerName = peerLabel,
                            verificationCode = cleanPin,
                            verificationHint = cleanPin?.let { "Verify this 4-digit PIN matches $peerLabel" }
                        )
                    }

                    override fun onProgress(progress: QuickShareEngine.TransferProgress) {
                        val total = progress.totalBytes.coerceAtLeast(1L)
                        val done = progress.bytesTransferred.coerceIn(0L, total)
                        val now = System.currentTimeMillis()
                        val prev = lastUiMs.get()
                        if ((now - prev >= 150L || done >= total) && lastUiMs.compareAndSet(prev, now)) {
                            val pct = ((done * 100L) / total).toInt().coerceIn(0, 99)
                            val pin = activeQuickSharePin.get()
                            reportProgress(
                                label = progress.currentItemName,
                                pct = pct,
                                done = done,
                                total = total,
                                startedAtMs = startedAt,
                                fileCount = itemCount.coerceAtLeast(1),
                                isSending = true,
                                peerName = peerLabel,
                                phaseOverride = "Sending via Quick Share",
                                verificationCode = pin,
                                verificationHint = pin?.let { "Verify this 4-digit PIN matches $peerLabel" }
                            )
                        }
                    }
                }
                val result = if (lanUsable) {
                    QuickShareEngine.send(
                        host = lanHost,
                        port = lanPort,
                        senderName = deviceName,
                        files = outgoingFiles,
                        texts = outgoingTexts,
                        osType = QuickShareWireProto.OsType.ANDROID,
                        cancelSignal = cancelSignal,
                        listener = qsListener
                    )
                } else {
                    val rfcommConn = nearbyQuickShareController.openRfcommConnection(btMac)
                    QuickShareEngine.sendOverConnection(
                        connection = rfcommConn,
                        senderName = deviceName,
                        files = outgoingFiles,
                        texts = outgoingTexts,
                        osType = QuickShareWireProto.OsType.ANDROID,
                        offeredMediums = listOf(
                            NearbyConnectionsProto.Medium.WIFI_HOTSPOT.code,
                            NearbyConnectionsProto.Medium.WIFI_LAN.code,
                            NearbyConnectionsProto.Medium.WIFI_DIRECT.code,
                            NearbyConnectionsProto.Medium.BLUETOOTH.code
                        ),
                        upgradeHandler = nearbyQuickShareController.createBandwidthUpgradeHandler(),
                        cancelSignal = cancelSignal,
                        listener = qsListener
                    )
                }

                return@withLock when (result.status) {
                    QuickShareEngine.TransferStatus.COMPLETED -> {
                        log("Quick Share send completed to $peerLabel ($itemCount item(s), $totalBytes B)")
                        reportProgress(label, 100, totalBytes, totalBytes, startedAt, itemCount, isSending = true, peerName = peerLabel)
                        if (fileEntries.isNotEmpty() || url != null) {
                            recordDesktopOutgoingHistory(fileEntries, url, peerLabel)
                        }
                        if (textSnippets.isNotEmpty()) {
                            recordHistoryItems(
                                textSnippets.map { txt ->
                                    ReceivedItem(
                                        title = sanitizeUiText(txt, 120, "Sent text"),
                                        pathOrUrl = txt,
                                        isUrl = false,
                                        sizeBytes = txt.toByteArray(StandardCharsets.UTF_8).size.toLong(),
                                        isOutgoing = true,
                                        peerName = peerLabel
                                    )
                                }
                            )
                        }
                        true
                    }
                    QuickShareEngine.TransferStatus.DECLINED -> {
                        lastTransferError = "Transfer declined by $peerLabel"
                        log("Quick Share send declined by $peerLabel")
                        false
                    }
                    QuickShareEngine.TransferStatus.CANCELLED -> {
                        lastTransferError = "Transfer cancelled"
                        log("Quick Share send cancelled to $peerLabel")
                        false
                    }
                    QuickShareEngine.TransferStatus.FAILED -> {
                        val rawErr = result.errorMessage.orEmpty()
                        lastTransferError = if (rawErr.contains("No route to host", ignoreCase = true) ||
                            rawErr.contains("EHOSTUNREACH", ignoreCase = true) ||
                            rawErr.contains("Connection refused", ignoreCase = true) ||
                            rawErr.contains("timed out", ignoreCase = true)
                        ) {
                            "Could not reach $peerLabel ($routeLogTarget) — check Bluetooth / Wi-Fi and keep Quick Share set to Everyone ($rawErr)"
                        } else {
                            rawErr.ifBlank { "Quick Share transfer failed" }
                        }
                        log("Quick Share send failed to $peerLabel ($routeLogTarget): $rawErr")
                        false
                    }
                }
            } catch (t: Throwable) {
                lastTransferError = t.message ?: "Quick Share transfer failed"
                log("Quick Share send exception ($routeLogTarget): ${t.message}")
                return@withLock false
            } finally {
                for (f in tempStageFiles) {
                    runCatching { f.delete() }
                }
                synchronized(pendingTxLock) {
                    if (activeInteropCancelSignal === cancelSignal) activeInteropCancelSignal = null
                }
                clearProgressNotification()
                releaseTransferLocks()
            }
        }
    }

    private suspend fun sendOverDesktopMtlsHttps(
        peer: GlideDropPeer,
        rawEntries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        targetHostOverride: String? = null,
        targetPortOverride: Int? = null,
        tlsFingerprintOverride: String? = null,
        transportMode: TransferProtocol? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val prepared = prepareOutgoingFiles(rawEntries)
        val entries = prepared.entries
        lastTransferError = null
        transferMutex.withLock {
            acquireTransferLocks()
            stopBleScanOnly()
            stopBleAdvertisingOnly()
            synchronized(pendingTxLock) {
                transferCancelled = false
            }
            val effectiveTransportMode = resolveEffectiveDesktopTransportMode(peer.id, transportMode)
            try {
                val targetHost = targetHostOverride?.trim()?.takeIf { it.isNotEmpty() } ?: peer.host
                val targetPort = targetPortOverride?.takeIf { it in 1..65535 } ?: peer.port
                val isUsbMode = effectiveTransportMode == TransferProtocol.USB_CABLE
                val isLanOnlyMode = effectiveTransportMode == TransferProtocol.SAME_WIFI_LAN
                val serviceKey = peer.id.removePrefix("desktop-")
                val pinnedFp = (tlsFingerprintOverride
                    ?: desktopPeerTlsFingerprints[peer.id]
                    ?: desktopPeerTlsFingerprints[targetHost]
                    ?: desktopPeerTlsFingerprints[peer.host]
                    ?: desktopServicePinnedFps[serviceKey])
                    ?.let { normalizeTlsFingerprint(it) }.orEmpty()
                if (!isValidSha256Fingerprint(pinnedFp)) {
                    lastTransferError = "Missing TLS pin for ${peer.name} — tap Rescan"
                    log("FATAL: Refusing unpinned Desktop mTLS connection to $targetHost:$targetPort")
                    return@withLock false
                }
                val isLoopbackUsb = isUsbMode && targetHost == "127.0.0.1"
                val isUsbNcmHost = isUsbMode && isUsbNcmPeerIp(targetHost)
                val (_, localSubnets) = refreshLocalNetCacheIfNeeded()
                if (!isAllowedDesktopTransferTarget(targetHost, peer.id, effectiveTransportMode, activeP2pSubnets(), isUsbNcmHost, localSubnets)) {
                    lastTransferError = "Invalid peer address $targetHost"
                    log("FATAL: Refusing invalid Desktop peer IP $targetHost")
                    return@withLock false
                }
                if (!isUsbMode) {
                    // Ensure the target desktop receiver has our latest UDP discovery beacon before opening mTLS
                    runCatching { sendDesktopDiscoveryBeaconTo(InetAddress.getByName(targetHost)) }
                }
                val sslCtx = synchronized(pinnedClientSslContextCache) {
                    pinnedClientSslContextCache[pinnedFp] ?: run {
                        val kms = buildIdentityKeyManagers()
                        SSLContext.getInstance("TLS").apply {
                            init(kms, arrayOf<TrustManager>(PinnedTlsTrustManager(pinnedFp)), random)
                        }.also { pinnedClientSslContextCache[pinnedFp] = it }
                    }
                }
                val totalPlannedBytes = entries.sumOf { it.size }
                val label = if (entries.isNotEmpty()) {
                    formatMultiFileDisplayLabel(entries.first().name, entries.size)
                } else {
                    url ?: "Transfer"
                }
                val fileCount = maxOf(1, entries.size)
                val peerLabel = peer.name.substringBefore(" (PSM").ifBlank { "Desktop Peer" }
                val connectPhase = when (effectiveTransportMode) {
                    TransferProtocol.USB_CABLE -> "Opening USB mTLS channel…"
                    TransferProtocol.SAME_WIFI_LAN -> "Opening Same Wi-Fi mTLS channel…"
                    else -> "Opening 5GHz mTLS channel…"
                }
                reportConnecting(
                    label = label,
                    total = totalPlannedBytes,
                    fileCount = fileCount,
                    isSending = true,
                    phase = connectPhase,
                    peerName = peerLabel
                )

                var connectedSocket: SSLSocket? = null
                var lastConnErr: Throwable? = null
                var writeWatchdogJob: kotlinx.coroutines.Job? = null
                for (attempt in 1..4) {
                    if (transferCancelled) return@withLock false
                    val rawSock = Socket()
                    var candidate: SSLSocket? = null
                    try {
                        configureHighThroughputSocketLadder(rawSock, soTimeoutMs = 60_000)
                        if (!isUsbMode && attempt <= 3) {
                            resolveActiveStaWifiNetwork(targetHost)?.let { staNet ->
                                runCatching { staNet.bindSocket(rawSock) }
                            }
                        }
                        activeTransferSocket = rawSock
                        val connectAddr = if (isLoopbackUsb) {
                            InetSocketAddress(AndroidUsbTransport.loopbackInetAddress(), targetPort)
                        } else {
                            InetSocketAddress(targetHost, targetPort)
                        }
                        rawSock.connect(connectAddr, 5_000)
                        val tls = sslCtx.socketFactory.createSocket(rawSock, targetHost, targetPort, true) as SSLSocket
                        candidate = tls
                        activeTransferSocket = tls
                        configureHighThroughputSocketLadder(tls, soTimeoutMs = 60_000)
                        GlideDropProtocolCore.configureHighThroughputTls(tls)
                        tls.startHandshake()
                        connectedSocket = tls
                        break
                    } catch (e: Throwable) {
                        if (activeTransferSocket === candidate || activeTransferSocket === rawSock) {
                            activeTransferSocket = null
                        }
                        runCatching { candidate?.close() }
                        runCatching { rawSock.close() }
                        lastConnErr = e
                        if (attempt < 4 && !transferCancelled) {
                            kotlinx.coroutines.delay(250L * attempt)
                        }
                    }
                }
                val tlsSocket = connectedSocket ?: throw (lastConnErr ?: IOException("Could not connect to $targetHost:$targetPort"))
                try {
                tlsSocket.use { tls ->
                    activeTransferSocket = tls
                    val inp = BufferedInputStream(tls.inputStream, 1_048_576)
                    val ctrlOut = BufferedOutputStream(tls.outputStream, 16_384)
                    val hostHeader = "$targetHost:$targetPort"

                    // 1. /Discover
                    val discBytes = GlideDropCodec.encodeBplist(mapOf("SenderComputerName" to deviceName))
                    val discHdr = "POST /Discover HTTP/1.1\r\nHost: $hostHeader\r\nContent-Type: application/octet-stream\r\nContent-Length: ${discBytes.size}\r\nConnection: keep-alive\r\n\r\n"
                    ctrlOut.write(discHdr.toByteArray(StandardCharsets.US_ASCII))
                    ctrlOut.write(discBytes)
                    ctrlOut.flush()
                    val (discStatus, discHeaders) = readHttpResponseHead(inp)
                    val discRespBytes = readHttpBodyBytesBounded(inp, discHeaders, MAX_HTTP_META_BODY_BYTES)
                    if (!discStatus.contains("200") || transferCancelled) {
                        if (!transferCancelled) {
                            lastTransferError = "Discover rejected ($discStatus)"
                            log("Desktop mTLS /Discover to $targetHost:$targetPort failed ($discStatus)")
                        }
                        return@withLock false
                    }
                    val discDict = runCatching { GlideDropCodec.decodeBplistDict(discRespBytes) }.getOrDefault(emptyMap())
                    val supportsWifiDirectJoin = !isUsbMode && !isLanOnlyMode && discDict["SupportsWifiDirectJoin"] == true

                    var activePullToken: String? = null
                    var pendingPull: PendingP2pPull? = null
                    val askMap = LinkedHashMap<String, Any>(
                        mapOf(
                            "SenderComputerName" to deviceName,
                            "SenderModelName" to deviceModel,
                            "SenderID" to serviceId,
                            "Items" to if (url != null) listOf(url) else emptyList<Any>(),
                            "Files" to prepared.metadata
                        )
                    )
                    TransferResumeBitmap.askResumeFields(
                        senderId = serviceId,
                        prepared = prepared,
                        urlItems = if (url != null) listOf(url) else emptyList()
                    )?.let { askMap.putAll(it) }
                    if (entries.isNotEmpty() && totalPlannedBytes >= P2P_UPGRADE_MIN_BYTES && supportsWifiDirectJoin && !transferCancelled) {
                        reportConnecting(
                            label = label,
                            total = totalPlannedBytes,
                            fileCount = fileCount,
                            isSending = true,
                            phase = "Preparing 5GHz Wi-Fi Direct…",
                            peerName = peerLabel
                        )
                        val creds = ensureWifiDirectCreds()
                        val credFields = if (creds.isNotEmpty()) creds.split('\t') else emptyList()
                        val p2pSsid = credFields.getOrNull(0).orEmpty()
                        val p2pPass = credFields.getOrNull(1).orEmpty()
                        val p2pHost = credFields.getOrNull(2).orEmpty().ifBlank { activeWifiDirectGoIp }
                        val p2pPort = credFields.getOrNull(3)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: currentHttpsPort()
                        if (p2pSsid.isNotBlank() && p2pPass.isNotBlank() && p2pHost.isNotBlank() && p2pPort in 1..65535) {
                            val tok = ByteArray(32).also { random.nextBytes(it) }.let { bytesToHex(it) }
                            val pullObj = PendingP2pPull(
                                token = tok,
                                expectedClientFp = pinnedFp,
                                entries = entries,
                                totalBytes = totalPlannedBytes,
                                label = label,
                                fileCount = fileCount,
                                peerName = peerLabel,
                                expiresAtMs = System.currentTimeMillis() + 75_000L
                            )
                            pendingP2pPulls[tok] = pullObj
                            pendingDesktopP2pPeers[pinnedFp] = System.currentTimeMillis() + 90_000L
                            activePullToken = tok
                            pendingPull = pullObj
                            askMap["P2pSsid"] = p2pSsid
                            askMap["P2pPassphrase"] = p2pPass
                            askMap["P2pHost"] = p2pHost
                            askMap["P2pPort"] = p2pPort
                            askMap["P2pToken"] = tok
                        }
                    }

                    // 2. /Ask
                    reportConnecting(
                        label = label,
                        total = totalPlannedBytes,
                        fileCount = fileCount,
                        isSending = true,
                        phase = "Waiting for $peerLabel to accept…",
                        peerName = peerLabel
                    )
                    runCatching { tls.soTimeout = 75_000 }
                    val metaBytes = GlideDropCodec.encodeBplist(askMap)
                    val askHdr = "POST /Ask HTTP/1.1\r\nHost: $hostHeader\r\nContent-Type: application/octet-stream\r\nContent-Length: ${metaBytes.size}\r\nConnection: keep-alive\r\n\r\n"
                    ctrlOut.write(askHdr.toByteArray(StandardCharsets.US_ASCII))
                    ctrlOut.write(metaBytes)
                    ctrlOut.flush()
                    val (askStatus, askHeaders) = readHttpResponseHead(inp)
                    val askRespBytes = readHttpBodyBytesBounded(inp, askHeaders, MAX_HTTP_META_BODY_BYTES)
                    if (!askStatus.contains("200") || transferCancelled) {
                        activePullToken?.let { pendingP2pPulls.remove(it) }
                        if (!transferCancelled) {
                            lastTransferError = when {
                                askStatus.contains("403") -> "Declined by $peerLabel"
                                askStatus.contains("409") -> "$peerLabel is busy with another prompt"
                                askStatus.isBlank() -> "No response from $peerLabel"
                                else -> "Ask rejected ($askStatus)"
                            }
                            log("Desktop mTLS /Ask to $targetHost:$targetPort failed: $lastTransferError")
                        }
                        return@withLock false
                    }
                    runCatching { tls.soTimeout = 60_000 }

                    val askRespDict = runCatching { GlideDropCodec.decodeBplistDict(askRespBytes) }.getOrDefault(emptyMap())
                    if (askRespDict["P2pPullAccepted"] == true && pendingPull != null) {
                        runCatching { tls.close() }
                        activeTransferSocket = null
                        reportConnecting(
                            label = label,
                            total = totalPlannedBytes,
                            fileCount = fileCount,
                            isSending = true,
                            phase = "Waiting for $peerLabel on 5GHz Wi-Fi Direct…",
                            peerName = peerLabel
                        )
                        try {
                            val waitStartDeadline = System.currentTimeMillis() + 35_000L
                            while (!pendingPull.pullStarted.get() && !pendingPull.pullCompleted.isCompleted && !transferCancelled) {
                                if (System.currentTimeMillis() >= waitStartDeadline) {
                                    if (pendingPull.pullStarted.compareAndSet(false, true)) {
                                        lastTransferError = "$peerLabel did not connect for P2P pull"
                                        return@withLock false
                                    }
                                    break
                                }
                                kotlinx.coroutines.delay(150L)
                            }
                            if (transferCancelled) return@withLock false
                            val pullOk = pendingPull.pullCompleted.await()
                            if (!pullOk) {
                                if (!transferCancelled && lastTransferError == null) {
                                    lastTransferError = "5GHz P2P transfer with $peerLabel failed"
                                }
                                return@withLock false
                            }
                            recordDesktopOutgoingHistory(entries, url, peerLabel)
                            return@withLock true
                        } finally {
                            activePullToken?.let { tok -> pendingP2pPulls.remove(tok) }
                        }
                    }
                    activePullToken?.let { pendingP2pPulls.remove(it) }

                    // 3. /Upload
                    if (entries.isNotEmpty()) {
                        val lastWriteActivityMs = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
                        writeWatchdogJob = scope.launch(Dispatchers.IO) {
                            while (isActive) {
                                kotlinx.coroutines.delay(1000)
                                val idleMs = System.currentTimeMillis() - lastWriteActivityMs.get()
                                if (transferCancelled || idleMs > 10_000L) {
                                    if (!transferCancelled) {
                                        log("Desktop mTLS write stall timeout (${idleMs / 1000}s) — aborting stuck socket")
                                    }
                                    runCatching { tls.close() }
                                    break
                                }
                            }
                        }
                        val startedAt = System.currentTimeMillis()
                        val total = entries.sumOf { it.size }.coerceAtLeast(1L)
                        val negotiatedResume = if (url == null &&
                            entries.size == 1 &&
                            !entries[0].isDirectory &&
                            entries[0].size >= TransferResumeBitmap.RESUME_MIN_FILE_BYTES
                        ) {
                            TransferResumeBitmap.parseNegotiatedResumeBitmap(askRespDict, entries[0].size)
                        } else {
                            null
                        }
                        val uploadContentType = if (negotiatedResume != null) {
                            TransferResumeBitmap.RESUME_CONTENT_TYPE
                        } else {
                            "application/x-dvzip"
                        }
                        val wireTotal = negotiatedResume?.remainingWireBytes() ?: total
                        val upHdr = "POST /Upload HTTP/1.1\r\nHost: $hostHeader\r\nContent-Type: $uploadContentType\r\nTotalBytes: $wireTotal\r\nTransfer-Encoding: chunked\r\nConnection: keep-alive\r\n\r\n"
                        ctrlOut.write(upHdr.toByteArray(StandardCharsets.US_ASCII))
                        ctrlOut.flush()
                        val initialDone = negotiatedResume?.completedBytes()?.coerceIn(0L, total) ?: 0L
                        val sendPhase = if (initialDone > 0L) "Resuming file" else null
                        if (negotiatedResume != null) {
                            log(
                                "Desktop mTLS streaming resumable chunks (${negotiatedResume.countSet()}/${negotiatedResume.chunkCount} synced) to $peerLabel"
                            )
                        }
                        reportProgress(
                            label = label,
                            pct = ((initialDone * 100L) / total).toInt().coerceIn(0, 99),
                            done = initialDone,
                            total = total,
                            startedAtMs = startedAt,
                            fileCount = fileCount,
                            isSending = true,
                            peerName = peerLabel,
                            phaseOverride = sendPhase,
                            initialDoneBytes = initialDone
                        )
                        var lastUpdate = 0L
                        GlideDropProtocolCore.createChunkedHttpOutputStream(
                            rawOut = tls.outputStream,
                            chunkCap = GlideDropProtocolCore.DEFAULT_HTTP_CHUNK_CAP_BYTES,
                            flushThreshold = GlideDropProtocolCore.DEFAULT_HTTP_FLUSH_THRESHOLD_BYTES,
                            checkCancelled = { transferCancelled }
                        ).use { chunkedOut ->
                            fun onProgressUpdate(doneBytes: Long) {
                                lastWriteActivityMs.set(System.currentTimeMillis())
                                if (transferCancelled) throw IOException("Transfer cancelled")
                                val now = System.currentTimeMillis()
                                if (now - lastUpdate >= 200L || doneBytes >= total) {
                                    lastUpdate = now
                                    val pct = ((doneBytes * 100L) / total).toInt().coerceIn(0, 99)
                                    reportProgress(
                                        label = label,
                                        pct = pct,
                                        done = minOf(doneBytes, total),
                                        total = total,
                                        startedAtMs = startedAt,
                                        fileCount = fileCount,
                                        isSending = true,
                                        peerName = peerLabel,
                                        phaseOverride = sendPhase,
                                        initialDoneBytes = initialDone
                                    )
                                }
                            }
                            if (negotiatedResume != null) {
                                var sentCumulative = initialDone
                                TransferResumeBitmap.writeMissingResumeChunks(
                                    entry = entries[0],
                                    bitmap = negotiatedResume,
                                    out = chunkedOut,
                                    checkCancelled = { transferCancelled },
                                    onChunkSent = { delta ->
                                        sentCumulative += delta.toLong()
                                        onProgressUpdate(sentCumulative)
                                    }
                                )
                            } else {
                                GlideDropCodec.writeDvzipCpio(entries, chunkedOut) { doneBytes ->
                                    onProgressUpdate(doneBytes)
                                }
                            }
                        }
                        writeWatchdogJob.cancel()
                        runCatching { tls.soTimeout = RECEIVER_CONFIRMATION_TIMEOUT_MS }
                        reportFinalizing(label, total, fileCount, isSending = true, phase = "Finalizing transfer on $peerLabel…")
                        val upStatus = readHttpLineBounded(inp).orEmpty()
                        if (!upStatus.contains("200") || transferCancelled) {
                            if (!transferCancelled) {
                                lastTransferError = "Upload failed ($upStatus)"
                                log("Desktop mTLS /Upload to $targetHost:$targetPort failed ($upStatus)")
                            }
                            return@withLock false
                        }
                        reportProgress(label, 100, total, total, startedAt, fileCount, isSending = true, peerName = peerLabel)
                    }

                    recordDesktopOutgoingHistory(entries, url, peerLabel)
                    return@withLock true
                }
                } finally {
                    writeWatchdogJob?.cancel()
                }
            } catch (t: Throwable) {
                if (effectiveTransportMode == TransferProtocol.USB_CABLE && AndroidUsbTransport.isUsbDisconnectError(t)) {
                    lastTransferError = "USB cable disconnected — transfer stopped cleanly. Retry or use Same Wi-Fi / 5 GHz Direct."
                    log("USB transfer stopped cleanly after cable disconnect: ${t.message}")
                    runCatching { activeTransferSocket?.close() }
                } else {
                    lastTransferError = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
                    log("Desktop mTLS transfer to ${peer.name} failed: $lastTransferError")
                }
                return@withLock false
            } finally {
                activeTransferSocket = null
                _transferProgress.value = null
                clearProgressNotification()
                releaseTransferLocks()
                if (_running.value) {
                    if (bleScanCallback == null) {
                        restartBleScanOnly()
                    }
                    if (activeAdvertiseCallbacks.isEmpty()) {
                        restartBleAdvertisingOnly()
                    }
                }
            }
        }
    }

    private fun summarizeReceivedFolderHistory(received: List<ReceivedItem>): List<ReceivedItem> =
        summarizeReceivedFolderItems(received)

    private fun recordDesktopOutgoingHistory(
        entries: List<GlideDropCodec.OutgoingEntry>,
        url: String?,
        peerLabel: String
    ) {
        val txHistoryBatch = ArrayList<ReceivedItem>()
        val folderGroups = LinkedHashMap<String, MutableList<GlideDropCodec.OutgoingEntry>>()
        for (e in entries) {
            if (e.relativePath != null || e.isDirectory) {
                val rel = (e.relativePath ?: e.name).removePrefix("./").trimEnd('/')
                val top = rel.substringBefore('/')
                if (top.isNotEmpty()) {
                    folderGroups.getOrPut(top) { ArrayList() }.add(e)
                    continue
                }
            }
            txHistoryBatch.add(
                ReceivedItem(
                    title = e.name,
                    pathOrUrl = e.sourceUriOrPath,
                    isUrl = false,
                    sizeBytes = e.size,
                    isOutgoing = true,
                    peerName = peerLabel
                )
            )
        }
        for ((folder, children) in folderGroups) {
            val fileChildren = children.filterNot { it.isDirectory }
            val rep = fileChildren.firstOrNull() ?: children.first()
            val label = if (fileChildren.isNotEmpty()) "$folder/ (${fileChildren.size} files)" else "$folder/ (folder)"
            txHistoryBatch.add(
                ReceivedItem(
                    title = label,
                    pathOrUrl = rep.sourceUriOrPath,
                    isUrl = false,
                    sizeBytes = fileChildren.sumOf { it.size },
                    isOutgoing = true,
                    peerName = peerLabel
                )
            )
        }
        if (url != null) {
            txHistoryBatch.add(
                ReceivedItem(
                    title = "Sent Link to $peerLabel",
                    pathOrUrl = url,
                    isUrl = true,
                    sizeBytes = url.length.toLong(),
                    isOutgoing = true,
                    peerName = peerLabel
                )
            )
        }
        recordHistoryItems(txHistoryBatch)
    }

    private fun resolveUriEntry(
        uri: Uri,
        relativePath: String? = null,
        knownSize: Long? = null
    ): GlideDropCodec.OutgoingEntry? {
        if (!UriSecurity.isSafeShareUri(context, uri)) {
            log("Blocked unsafe share URI: $uri")
            return null
        }
        val normalizedRel = relativePath?.let { GlideDropCodec.safeRelativePath(it) }
        if (uri.scheme == "file") {
            val f = File(uri.path ?: return null)
            if (!f.isFile) return null
            return GlideDropCodec.OutgoingEntry(
                name = normalizedRel ?: f.name,
                size = f.length(),
                mtimeSec = f.lastModified() / 1000L,
                sourceUriOrPath = f.absolutePath,
                relativePath = normalizedRel,
                openStream = { f.inputStream() }
            )
        }
        val cr = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "shared_file"
        var size = knownSize ?: -1L
        if (normalizedRel == null || size < 0L) {
            try {
                cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { c ->
                        if (c.moveToFirst()) {
                            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                            if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                            if (size < 0L && sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                        }
                    }
            } catch (t: Throwable) {
                log("Querying URI $uri failed: ${t.message}")
            }
        }
        if (size < 0) {
            try {
                cr.openFileDescriptor(uri, "r")?.use { pfd ->
                    if (pfd.statSize >= 0) size = pfd.statSize
                }
            } catch (_: Throwable) {
            }
        }
        if (size < 0) {
            try {
                val stream = cr.openInputStream(uri) ?: return null
                var counted = 0L
                stream.use { inp ->
                    val buf = ByteArray(65_536)
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        counted += n
                    }
                }
                size = counted
            } catch (t: Throwable) {
                log("Counting bytes for $uri failed: ${t.message}")
                return null
            }
        }
        return GlideDropCodec.OutgoingEntry(
            name = normalizedRel ?: name,
            size = size,
            mtimeSec = 0L,
            sourceUriOrPath = uri.toString(),
            relativePath = normalizedRel,
            openStream = {
                cr.openInputStream(uri) ?: throw EOFException("Cannot open $uri")
            }
        )
    }

    // =========================================================================
    // TLS 1.2/1.3 & HTTP/1.1 Chunked Framing Helpers
    // =========================================================================

    @Synchronized
    private fun getOrCreateIdentityKeyStore(): KeyStore {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KEYSTORE_ALIAS)) {
            val kpg = KeyPairGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_EC,
                "AndroidKeyStore"
            )
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(
                    KeyProperties.DIGEST_NONE,
                    KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384,
                    KeyProperties.DIGEST_SHA512
                )
                .setCertificateSubject(X500Principal("CN=glidedrop"))
                .setCertificateSerialNumber(BigInteger.ONE)
                .setCertificateNotBefore(Date(System.currentTimeMillis() - 86_400_000L))
                .setCertificateNotAfter(Date(System.currentTimeMillis() + 315_360_000_000L))
                .build()
            kpg.initialize(spec)
            kpg.generateKeyPair()
        }
        return ks
    }

    internal fun buildIdentityKeyManagers(): Array<KeyManager> {
        val ks = getOrCreateIdentityKeyStore()
        return GlideDropProtocolCore.buildSingleAliasIdentityKeyManagers(ks, KEYSTORE_ALIAS, null)
    }

    private fun buildServerSslContext(): SSLContext {
        return SSLContext.getInstance("TLS").apply {
            init(buildIdentityKeyManagers(), buildServerTrustManagers(), random)
        }
    }

    private fun readHttpLine(inp: InputStream): String? = readHttpLineBounded(inp)

    private fun writeHttpResponse(
        out: OutputStream,
        status: Int,
        reason: String,
        body: ByteArray,
        close: Boolean = false
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $status $reason\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        if (close) sb.append("Connection: close\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }
}

/**
 * Bounded async write-behind stream backed by an [ArrayBlockingQueue] of recycled buffers
 * (capped at <= 6 MiB in-flight RAM). Overlaps slow UFS/FUSE/MediaStore writes with
 * concurrent TLS decryption and TCP ACKs, while guaranteeing complete drain and synchronous
 * propagation of any background [IOException] on [write], [flush], and [close].
 */
internal class AsyncWriteBehindOutputStream(
    private val delegate: OutputStream,
    private val bufferSize: Int = DEFAULT_BUFFER_BYTES,
    private val maxInFlightBuffers: Int = DEFAULT_MAX_IN_FLIGHT_BUFFERS,
    private val onCloseFinally: (() -> Unit)? = null
) : OutputStream() {

    companion object {
        const val DEFAULT_BUFFER_BYTES = 1_048_576
        const val DEFAULT_MAX_IN_FLIGHT_BUFFERS = 6
        const val MAX_IN_FLIGHT_RAM_BYTES = 6L * 1024L * 1024L
    }

    private class WriteTask(
        val buf: ByteArray?,
        val len: Int,
        val flushLatch: CountDownLatch? = null,
        val isClose: Boolean = false
    ) {
        companion object {
            val CLOSE = WriteTask(buf = null, len = 0, isClose = true)
        }
    }

    init {
        require(bufferSize > 0) { "bufferSize must be positive: $bufferSize" }
        require(maxInFlightBuffers >= 2) { "maxInFlightBuffers must be >= 2: $maxInFlightBuffers" }
        require(bufferSize.toLong() * maxInFlightBuffers.toLong() <= MAX_IN_FLIGHT_RAM_BYTES) {
            "In-flight RAM exceeds 6 MiB cap: ${bufferSize.toLong() * maxInFlightBuffers.toLong()}"
        }
    }

    private val writeQueue = ArrayBlockingQueue<WriteTask>(maxInFlightBuffers + 4)
    private val recycleQueue = ArrayBlockingQueue<ByteArray>(maxInFlightBuffers)
    private val backgroundError = AtomicReference<Throwable?>(null)
    private val reportedPrimaryError = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val writerFinished = AtomicBoolean(false)

    private var allocatedBuffers = 0
    private var currentBuf: ByteArray? = null
    private var currentPos = 0

    private val writerThread = Thread({
        writerLoop()
    }, "glidedrop-async-writer").apply {
        isDaemon = true
        start()
    }

    internal fun isWriterThreadAlive(): Boolean = writerThread.isAlive

    private fun writerLoop() {
        var activeTask: WriteTask? = null
        try {
            while (true) {
                val task = writeQueue.take()
                activeTask = task
                if (task.isClose) {
                    activeTask = null
                    break
                }
                val buf = task.buf
                if (buf != null && task.len > 0) {
                    try {
                        delegate.write(buf, 0, task.len)
                    } finally {
                        recycleQueue.offer(buf)
                    }
                }
                if (task.flushLatch != null) {
                    delegate.flush()
                    task.flushLatch.countDown()
                }
                activeTask = null
            }
            delegate.flush()
        } catch (t: Throwable) {
            backgroundError.compareAndSet(null, t)
        } finally {
            writerFinished.set(true)
            activeTask?.flushLatch?.countDown()
            while (true) {
                val pending = writeQueue.poll() ?: break
                pending.buf?.let { recycleQueue.offer(it) }
                pending.flushLatch?.countDown()
            }
            try {
                delegate.close()
            } catch (closeErr: Throwable) {
                backgroundError.compareAndSet(null, closeErr)
            }
        }
    }

    private fun throwIfBackgroundError() {
        val err = backgroundError.get() ?: return
        if (err is IOException && reportedPrimaryError.compareAndSet(false, true)) {
            throw err
        }
        throw IOException(err.message ?: "Async write failed", err)
    }

    private fun acquireBuffer(): ByteArray {
        recycleQueue.poll()?.let { return it }
        if (allocatedBuffers < maxInFlightBuffers) {
            allocatedBuffers++
            return ByteArray(bufferSize)
        }
        while (true) {
            throwIfBackgroundError()
            if (writerFinished.get()) {
                throwIfBackgroundError()
                throw IOException("Async writer terminated before buffer became available")
            }
            val recycled = try {
                recycleQueue.poll(50L, TimeUnit.MILLISECONDS)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted waiting for write buffer", ie)
            }
            if (recycled != null) return recycled
        }
    }

    private fun enqueueTask(task: WriteTask) {
        while (true) {
            throwIfBackgroundError()
            if (writerFinished.get()) {
                throwIfBackgroundError()
                throw IOException("Async writer terminated unexpectedly")
            }
            val offered = try {
                writeQueue.offer(task, 50L, TimeUnit.MILLISECONDS)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted queuing async write", ie)
            }
            if (offered) return
        }
    }

    override fun write(b: Int) {
        if (closed.get()) throw IOException("Stream closed")
        throwIfBackgroundError()
        val buf = currentBuf ?: acquireBuffer().also {
            currentBuf = it
            currentPos = 0
        }
        buf[currentPos++] = b.toByte()
        if (currentPos == bufferSize) {
            enqueueTask(WriteTask(buf = buf, len = currentPos))
            currentBuf = null
            currentPos = 0
        }
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (off < 0 || len < 0 || off + len > b.size) {
            throw IndexOutOfBoundsException("off=$off len=$len size=${b.size}")
        }
        if (closed.get()) throw IOException("Stream closed")
        throwIfBackgroundError()
        if (len == 0) return

        var srcOff = off
        var remaining = len
        while (remaining > 0) {
            val buf = currentBuf ?: acquireBuffer().also {
                currentBuf = it
                currentPos = 0
            }
            val space = bufferSize - currentPos
            val toCopy = minOf(remaining, space)
            System.arraycopy(b, srcOff, buf, currentPos, toCopy)
            currentPos += toCopy
            srcOff += toCopy
            remaining -= toCopy
            if (currentPos == bufferSize) {
                enqueueTask(WriteTask(buf = buf, len = currentPos))
                currentBuf = null
                currentPos = 0
            }
        }
    }

    override fun flush() {
        if (closed.get()) throw IOException("Stream closed")
        throwIfBackgroundError()
        val buf = currentBuf
        val pos = currentPos
        val latch = CountDownLatch(1)
        if (buf != null && pos > 0) {
            currentBuf = null
            currentPos = 0
            enqueueTask(WriteTask(buf = buf, len = pos, flushLatch = latch))
        } else {
            enqueueTask(WriteTask(buf = null, len = 0, flushLatch = latch))
        }
        while (true) {
            val done = try {
                latch.await(50L, TimeUnit.MILLISECONDS)
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted flushing async write stream", ie)
            }
            throwIfBackgroundError()
            if (done || writerFinished.get()) {
                throwIfBackgroundError()
                return
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            joinWriterQuietly()
            return
        }
        try {
            val buf = currentBuf
            val pos = currentPos
            currentBuf = null
            currentPos = 0
            if (buf != null && pos > 0 && backgroundError.get() == null && !writerFinished.get()) {
                while (!writerFinished.get() && backgroundError.get() == null) {
                    if (writeQueue.offer(WriteTask(buf = buf, len = pos), 50L, TimeUnit.MILLISECONDS)) {
                        break
                    }
                }
            }
            while (!writerFinished.get()) {
                if (writeQueue.offer(WriteTask.CLOSE, 50L, TimeUnit.MILLISECONDS)) {
                    break
                }
            }
            joinWriterQuietly()
            throwIfBackgroundError()
        } finally {
            onCloseFinally?.invoke()
        }
    }

    private fun joinWriterQuietly() {
        var interrupted = false
        while (writerThread.isAlive) {
            try {
                writerThread.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
        }
    }
}
