package io.github.jakharamit44.glidedrop

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanResult
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class NearbyQuickShareBlePeer(
    val id: String,
    val endpointId: String,
    val name: String,
    val deviceType: QuickShareMdns.DeviceType,
    val bluetoothMac: String?,
    val rssi: Int,
    val seenAtMs: Long = System.currentTimeMillis()
)

/**
 * Handles Google Nearby Connections / Quick Share BLE v2 (`0xFEF3`) discovery via GATT slots,
 * Bluetooth Classic RFCOMM (`UUID.nameUUIDFromBytes("NearbySharing")`), and Android 10+
 * `WifiNetworkSpecifier` Bandwidth Upgrades (`WIFI_HOTSPOT` / `WIFI_DIRECT` / `WIFI_LAN`).
 */
class NearbyQuickShareController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val logger: (String) -> Unit,
    private val onPeerDiscovered: (NearbyQuickShareBlePeer) -> Unit,
    private val onPeerExpired: (String) -> Unit
) : Closeable {

    companion object {
        val COPRESENCE_PARCEL_UUID: ParcelUuid = ParcelUuid(NearbyBleProto.COPRESENCE_SERVICE_UUID)
        private const val PEER_STALE_MS = 35_000L
        private const val POSITIVE_CACHE_TTL_MS = 25_000L
        private const val NEGATIVE_CACHE_TTL_MS = 5_000L
        private const val GATT_READ_TIMEOUT_MS = 3_800L
        private const val RFCOMM_CONNECT_TIMEOUT_MS = 9_000L
        private const val HOTSPOT_JOIN_TIMEOUT_MS = 18_000L
        private const val MAX_CONCURRENT_RFCOMM = 4
        private const val RFCOMM_MAC_COOLDOWN_MS = 2_000L
        private const val MAX_RFCOMM_COOLDOWN_ENTRIES = 128

        internal fun isAllowedUpgradeAddress(addr: InetAddress): Boolean {
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isMulticastAddress) return false
            if (addr is Inet4Address) {
                val b = addr.address
                if (b.size != 4) return false
                val b0 = b[0].toInt() and 0xFF
                val b1 = b[1].toInt() and 0xFF
                val isRfc1918 = b0 == 10 ||
                    (b0 == 172 && b1 in 16..31) ||
                    (b0 == 192 && b1 == 168)
                val isLinkLocalNonMetadata = b0 == 169 && b1 == 254 &&
                    !(b[2].toInt() and 0xFF == 169 && b[3].toInt() and 0xFF == 254)
                return isRfc1918 || isLinkLocalNonMetadata
            }
            return addr.isSiteLocalAddress
        }
    }

    private data class CachedHeaderResult(
        val advHashHex: String,
        val peer: NearbyQuickShareBlePeer?,
        val fetchedAtMs: Long
    )

    private val gattSemaphore = Semaphore(1)
    private val rfcommSemaphore = Semaphore(MAX_CONCURRENT_RFCOMM)
    private val rfcommLastConnectByMac = ConcurrentHashMap<String, Long>()
    private val inFlightDevices = ConcurrentHashMap.newKeySet<String>()
    private val cachedByAddress = ConcurrentHashMap<String, CachedHeaderResult>()
    private val peersById = ConcurrentHashMap<String, NearbyQuickShareBlePeer>()

    @Volatile private var rfcommServerSocket: BluetoothServerSocket? = null
    @Volatile private var rfcommAcceptJob: Job? = null

    fun currentPeers(): Collection<NearbyQuickShareBlePeer> = peersById.values

    fun clearDiscoveredPeers() {
        val keys = peersById.keys.toList()
        peersById.clear()
        cachedByAddress.clear()
        for (k in keys) {
            onPeerExpired(k)
        }
    }

    fun pruneExpired(nowMs: Long = System.currentTimeMillis()) {
        val it = peersById.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if ((nowMs - e.value.seenAtMs) > PEER_STALE_MS) {
                it.remove()
                onPeerExpired(e.key)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun handleScanResult(result: ScanResult) {
        val dev = result.device ?: return
        val record = result.scanRecord ?: return
        val svcData = record.getServiceData(COPRESENCE_PARCEL_UUID) ?: return
        if (svcData.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        val addrKey = dev.address?.uppercase(Locale.US) ?: return

        // Fast/inline wire advertisement path (when embedded directly inside ServiceData)
        val directDecoded = NearbyBleProto.decodeNearbyShareBle(svcData)
        if (directDecoded != null) {
            handleDecodedPeer(addrKey, directDecoded, result.rssi, nowMs)
            return
        }

        // Standard BLE v2 BleAdvertisementHeader (requires GATT read on 0xFEF3 slot characteristics)
        val header = NearbyBleProto.decodeHeader(svcData) ?: return
        if (header.numSlots <= 0) return
        if (!NearbyBleProto.bloomPossiblyContains(
                header.serviceIdBloomFilter,
                NearbyBleProto.NEARBY_SHARING_SERVICE_ID
            )
        ) {
            return
        }

        val advHashHex = header.advertisementHash.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val cached = cachedByAddress[addrKey]
        if (cached != null && cached.advHashHex == advHashHex) {
            val ttl = if (cached.peer != null) POSITIVE_CACHE_TTL_MS else NEGATIVE_CACHE_TTL_MS
            if ((nowMs - cached.fetchedAtMs) < ttl) {
                cached.peer?.let { prev ->
                    val updated = prev.copy(rssi = result.rssi, seenAtMs = nowMs)
                    val isNew = !peersById.containsKey(updated.id)
                    peersById[updated.id] = updated
                    if (isNew || (nowMs - prev.seenAtMs) >= 1_500L) {
                        onPeerDiscovered(updated)
                    }
                }
                return
            }
        }

        if (!inFlightDevices.add(addrKey)) return
        scope.launch(Dispatchers.IO) {
            try {
                gattSemaphore.acquire()
                try {
                    val decoded = readNearbyGattSlots(dev, header.numSlots)
                    val doneAt = System.currentTimeMillis()
                    if (decoded != null) {
                        val peer = handleDecodedPeer(addrKey, decoded, result.rssi, doneAt)
                        cachedByAddress[addrKey] = CachedHeaderResult(advHashHex, peer, doneAt)
                    } else {
                        cachedByAddress[addrKey] = CachedHeaderResult(advHashHex, null, doneAt)
                    }
                } finally {
                    gattSemaphore.release()
                }
            } catch (_: SecurityException) {
                // Bluetooth permission revoked
            } catch (t: Throwable) {
                cachedByAddress[addrKey] = CachedHeaderResult(advHashHex, null, System.currentTimeMillis())
                logger("Quick Share BLE GATT probe warning ($addrKey): ${t.message}")
            } finally {
                inFlightDevices.remove(addrKey)
            }
        }
    }

    private fun handleDecodedPeer(
        advAddrKey: String,
        decoded: NearbyBleProto.DecodedNearbyShareBle,
        rssi: Int,
        nowMs: Long
    ): NearbyQuickShareBlePeer? {
        if (!decoded.endpointInfo.visible) return null
        val cleanName = GlideDropProtocolCore.sanitizeUiText(decoded.endpointInfo.deviceName, 64, "")
        if (cleanName.isBlank() || cleanName == "Quick Share Device") return null
        val btMac = decoded.bluetoothMac ?: advAddrKey.takeIf { NearbyBleProto.parseMacStringToBytes(it) != null }
        val peer = NearbyQuickShareBlePeer(
            id = "quickshare-${decoded.endpointId}",
            endpointId = decoded.endpointId,
            name = cleanName,
            deviceType = decoded.endpointInfo.deviceType,
            bluetoothMac = btMac,
            rssi = rssi,
            seenAtMs = nowMs
        )
        val isNew = !peersById.containsKey(peer.id)
        peersById[peer.id] = peer
        if (isNew) {
            logger("Quick Share BLE discovered peer: ${peer.name} (ep=${peer.endpointId}, mac=${btMac ?: "none"}, rssi=$rssi dBm)")
        }
        onPeerDiscovered(peer)
        return peer
    }

    @SuppressLint("MissingPermission")
    private suspend fun readNearbyGattSlots(
        dev: BluetoothDevice,
        numSlots: Int
    ): NearbyBleProto.DecodedNearbyShareBle? {
        val result = CompletableDeferred<NearbyBleProto.DecodedNearbyShareBle?>()
        var gatt: BluetoothGatt? = null
        val slotsToRead = ArrayDeque((0 until minOf(numSlots, 6)).toList())

        fun finishWith(gattObj: BluetoothGatt, value: NearbyBleProto.DecodedNearbyShareBle?) {
            result.complete(value)
        }

        fun readNextSlot(g: BluetoothGatt, svc: android.bluetooth.BluetoothGattService) {
            while (slotsToRead.isNotEmpty()) {
                val slot = slotsToRead.removeFirst()
                val charUuid = NearbyBleProto.slotCharacteristicUuid(slot)
                val ch = svc.getCharacteristic(charUuid) ?: continue
                if (runCatching { g.readCharacteristic(ch) }.getOrDefault(false)) {
                    return
                }
            }
            finishWith(g, null)
        }

        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    finishWith(g, null)
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    if (!runCatching { g.discoverServices() }.getOrDefault(false)) {
                        finishWith(g, null)
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    finishWith(g, null)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    finishWith(g, null)
                    return
                }
                val svc = g.getService(NearbyBleProto.COPRESENCE_SERVICE_UUID)
                if (svc == null) {
                    finishWith(g, null)
                    return
                }
                readNextSlot(g, svc)
            }

            @Deprecated("Deprecated in Java")
            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                handleCharacteristicBytes(g, status, characteristic.value)
            }

            override fun onCharacteristicRead(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int
            ) {
                handleCharacteristicBytes(g, status, value)
            }

            private fun handleCharacteristicBytes(g: BluetoothGatt, status: Int, bytes: ByteArray?) {
                if (status == BluetoothGatt.GATT_SUCCESS && bytes != null && bytes.isNotEmpty()) {
                    val decoded = NearbyBleProto.decodeNearbyShareBle(bytes)
                    if (decoded != null) {
                        finishWith(g, decoded)
                        return
                    }
                }
                val svc = g.getService(NearbyBleProto.COPRESENCE_SERVICE_UUID)
                if (svc != null && !result.isCompleted) {
                    readNextSlot(g, svc)
                } else {
                    finishWith(g, null)
                }
            }
        }

        return try {
            @Suppress("DEPRECATION")
            gatt = dev.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE)
            withTimeoutOrNull(GATT_READ_TIMEOUT_MS) { result.await() }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
        }
    }

    @SuppressLint("MissingPermission")
    fun startRfcommServer(onIncomingConnection: (QuickShareEngine.TransportConnection) -> Unit) {
        stopRfcommServer()
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = bm.adapter ?: return
        if (!adapter.isEnabled) return
        val srv = try {
            adapter.listenUsingInsecureRfcommWithServiceRecord(
                NearbyBleProto.NEARBY_SHARING_SERVICE_ID,
                NearbyBleProto.RFCOMM_UUID
            )
        } catch (t: Throwable) {
            logger("Quick Share RFCOMM listener skipped: ${t.message}")
            return
        }
        rfcommServerSocket = srv
        logger("Quick Share BT RFCOMM listening (${NearbyBleProto.RFCOMM_UUID})")
        rfcommAcceptJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val btSock = try {
                    srv.accept()
                } catch (_: Throwable) {
                    break
                }
                val macKey = runCatching { btSock.remoteDevice?.address?.uppercase(Locale.US) }.getOrNull().orEmpty()
                val nowMs = System.currentTimeMillis()
                if (macKey.isNotEmpty()) {
                    val prev = rfcommLastConnectByMac[macKey]
                    if (prev != null && (nowMs - prev) < RFCOMM_MAC_COOLDOWN_MS) {
                        runCatching { btSock.close() }
                        continue
                    }
                    if (rfcommLastConnectByMac.size >= MAX_RFCOMM_COOLDOWN_ENTRIES) {
                        rfcommLastConnectByMac.entries.removeIf { (nowMs - it.value) > RFCOMM_MAC_COOLDOWN_MS * 10L }
                    }
                    if (rfcommLastConnectByMac.size >= MAX_RFCOMM_COOLDOWN_ENTRIES) {
                        rfcommLastConnectByMac.keys().asSequence().firstOrNull()?.let { rfcommLastConnectByMac.remove(it) }
                    }
                    rfcommLastConnectByMac[macKey] = nowMs
                }
                if (!rfcommSemaphore.tryAcquire()) {
                    runCatching { btSock.close() }
                    continue
                }
                val conn = BluetoothTransportConnection(btSock) { rfcommSemaphore.release() }
                try {
                    onIncomingConnection(conn)
                } catch (_: Throwable) {
                    conn.close()
                }
            }
        }
    }

    fun stopRfcommServer() {
        rfcommAcceptJob?.cancel()
        rfcommAcceptJob = null
        runCatching { rfcommServerSocket?.close() }
        rfcommServerSocket = null
    }

    @SuppressLint("MissingPermission")
    fun openRfcommConnection(bluetoothMac: String): QuickShareEngine.TransportConnection {
        val cleanMac = bluetoothMac.trim().uppercase(Locale.US)
        if (NearbyBleProto.parseMacStringToBytes(cleanMac) == null) {
            throw IOException("Invalid Quick Share Bluetooth MAC: $bluetoothMac")
        }
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: throw IOException("Bluetooth unavailable")
        val adapter: BluetoothAdapter = bm.adapter?.takeIf { it.isEnabled }
            ?: throw IOException("Bluetooth is turned off")
        runCatching { adapter.cancelDiscovery() }

        val device = adapter.getRemoteDevice(cleanMac)
        val socket = device.createInsecureRfcommSocketToServiceRecord(NearbyBleProto.RFCOMM_UUID)
        val watchdog = scope.launch(Dispatchers.IO) {
            delay(RFCOMM_CONNECT_TIMEOUT_MS)
            if (!socket.isConnected) {
                runCatching { socket.close() }
            }
        }
        try {
            socket.connect()
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw IOException("Bluetooth RFCOMM connect to $cleanMac failed: ${e.message}", e)
        } finally {
            watchdog.cancel()
        }
        return BluetoothTransportConnection(socket)
    }

    fun createBandwidthUpgradeHandler(): QuickShareEngine.BandwidthUpgradeHandler =
        QuickShareEngine.BandwidthUpgradeHandler { pathInfo ->
            connectUpgrade(pathInfo)
        }

    private fun connectUpgrade(pathInfo: NearbyConnectionsProto.UpgradePathInfo): QuickShareEngine.TransportConnection? {
        return when (pathInfo.medium) {
            NearbyConnectionsProto.Medium.WIFI_LAN.code -> connectLanUpgrade(pathInfo.wifiLanSocket)
            NearbyConnectionsProto.Medium.WIFI_HOTSPOT.code -> connectHotspotOrDirectUpgrade(
                pathInfo.wifiHotspotCredentials,
                label = "WIFI_HOTSPOT"
            )
            NearbyConnectionsProto.Medium.WIFI_DIRECT.code -> connectHotspotOrDirectUpgrade(
                pathInfo.wifiDirectCredentials,
                label = "WIFI_DIRECT"
            )
            else -> null
        }
    }

    private fun connectLanUpgrade(lan: NearbyConnectionsProto.WifiLanSocketInfo?): QuickShareEngine.TransportConnection? {
        if (lan == null) return null
        val targets = ArrayList<Pair<InetAddress, Int>>()
        for (cand in lan.addressCandidates) {
            if (cand.port in 1..65535) {
                runCatching { InetAddress.getByAddress(cand.ipAddress) }.getOrNull()?.let {
                    if (isAllowedUpgradeAddress(it)) {
                        targets.add(it to cand.port)
                    }
                }
            }
        }
        if ((lan.ipAddress.size == 4 || lan.ipAddress.size == 16) && lan.port in 1..65535) {
            runCatching { InetAddress.getByAddress(lan.ipAddress) }.getOrNull()?.let {
                if (isAllowedUpgradeAddress(it)) {
                    targets.add(it to lan.port)
                }
            }
        }
        for ((addr, port) in targets) {
            val sock = Socket()
            try {
                sock.connect(InetSocketAddress(addr, port), 3_000)
                sock.soTimeout = QuickShareEngine.DEFAULT_SO_TIMEOUT_MS
                sock.tcpNoDelay = true
                logger("Quick Share BWU connected over WIFI_LAN (${addr.hostAddress}:$port)")
                return SocketTransportConnection(sock, onClose = null)
            } catch (_: Throwable) {
                runCatching { sock.close() }
            }
        }
        return null
    }

    private fun connectHotspotOrDirectUpgrade(
        creds: NearbyConnectionsProto.WifiCredentials?,
        label: String
    ): QuickShareEngine.TransportConnection? {
        if (creds == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val ssid = creds.ssid.trim()
        val password = creds.password
        if (ssid.isEmpty() || ssid.length > 64 || password.length < 8) return null
        if (!ssid.all { it.code in 0x20..0x7E }) return null

        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(password)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val networkDeferred = CompletableDeferred<Network?>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networkDeferred.complete(network)
            }

            override fun onUnavailable() {
                networkDeferred.complete(null)
            }
        }

        val network: Network = try {
            cm.requestNetwork(request, callback, HOTSPOT_JOIN_TIMEOUT_MS.toInt())
            kotlinx.coroutines.runBlocking {
                withTimeoutOrNull(HOTSPOT_JOIN_TIMEOUT_MS) { networkDeferred.await() }
            } ?: run {
                runCatching { cm.unregisterNetworkCallback(callback) }
                logger("Quick Share $label upgrade timed out joining temporary Wi-Fi ($ssid)")
                return null
            }
        } catch (t: Throwable) {
            runCatching { cm.unregisterNetworkCallback(callback) }
            logger("Quick Share $label requestNetwork error: ${t.message}")
            return null
        }

        val targets = ArrayList<Pair<InetAddress, Int>>()
        val ipv4Cands = creds.addressCandidates.filter { it.ipAddress.size == 4 && it.port in 1..65535 }
        val otherCands = creds.addressCandidates.filter { it.ipAddress.size == 16 && it.port in 1..65535 }
        for (c in ipv4Cands + otherCands) {
            runCatching { InetAddress.getByAddress(c.ipAddress) }.getOrNull()?.let { addr ->
                if (isAllowedUpgradeAddress(addr)) targets.add(addr to c.port)
            }
        }
        val gw = creds.gateway.trim()
        if (gw.isNotEmpty() && gw != "0.0.0.0" && creds.port in 1..65535) {
            runCatching { InetAddress.getByName(gw) }.getOrNull()?.let { addr ->
                if (isAllowedUpgradeAddress(addr)) targets.add(addr to creds.port)
            }
        }

        for ((addr, port) in targets) {
            var attempt = 0
            while (attempt < 3) {
                attempt++
                val sock = try {
                    network.socketFactory.createSocket()
                } catch (_: Throwable) {
                    null
                }
                if (sock != null) {
                    try {
                        sock.connect(InetSocketAddress(addr, port), 4_000)
                        sock.soTimeout = QuickShareEngine.DEFAULT_SO_TIMEOUT_MS
                        sock.tcpNoDelay = true
                        logger("Quick Share BWU upgraded via $label ($ssid -> ${addr.hostAddress}:$port)")
                        return SocketTransportConnection(sock) {
                            runCatching { cm.unregisterNetworkCallback(callback) }
                        }
                    } catch (_: Throwable) {
                        runCatching { sock.close() }
                    }
                }
                try {
                    Thread.sleep(350L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        runCatching { cm.unregisterNetworkCallback(callback) }
        logger("Quick Share $label joined $ssid but could not connect to peer socket")
        return null
    }

    override fun close() {
        stopRfcommServer()
        clearDiscoveredPeers()
    }

    private class BluetoothTransportConnection(
        private val socket: BluetoothSocket,
        private val onClose: (() -> Unit)? = null
    ) : QuickShareEngine.TransportConnection {
        private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        override val input: DataInputStream = DataInputStream(socket.inputStream)
        override val output: DataOutputStream = DataOutputStream(socket.outputStream)
        override fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { socket.close() }
                runCatching { onClose?.invoke() }
            }
        }
    }

    private class SocketTransportConnection(
        private val socket: Socket,
        private val onClose: (() -> Unit)?
    ) : QuickShareEngine.TransportConnection {
        override val input: DataInputStream = DataInputStream(socket.getInputStream())
        override val output: DataOutputStream = DataOutputStream(socket.getOutputStream())
        override fun close() {
            runCatching { socket.close() }
            runCatching { onClose?.invoke() }
        }
    }
}
