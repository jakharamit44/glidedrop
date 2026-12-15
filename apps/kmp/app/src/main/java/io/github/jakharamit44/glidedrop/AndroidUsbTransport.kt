package io.github.jakharamit44.glidedrop

import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android USB Cable transport helpers:
 * - Local USB NCM / RNDIS / Ethernet interface detection with peer gateway heuristic
 * - Loopback-only `127.0.0.1:52389` TCP acceptor for `adb forward` mTLS sessions
 * - Reverse-tunnel reachability probe on `127.0.0.1:52390` for `adb reverse`
 * - USB mid-transfer disconnect classification
 */
object AndroidUsbTransport {
    const val USB_LOOPBACK_MTLS_PORT = UsbTransportBridge.USB_LOOPBACK_MTLS_PORT
    const val USB_REVERSE_MTLS_PORT = UsbTransportBridge.USB_REVERSE_MTLS_PORT

    private val LOOPBACK_V4_BYTES = byteArrayOf(127, 0, 0, 1)

    data class AndroidUsbInterface(
        val name: String,
        val ipv4Address: String,
        val prefixLength: Int?,
        val likelyPeerGatewayIpv4: String?
    )

    internal fun loopbackInetAddress(): InetAddress = InetAddress.getByAddress(LOOPBACK_V4_BYTES)

    fun detectLocalUsbInterfaces(): List<AndroidUsbInterface> {
        val rawIfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty()
        }.getOrDefault(emptyList())

        val results = ArrayList<AndroidUsbInterface>()
        for (nif in rawIfaces) {
            val name = nif.name?.trim().orEmpty()
            if (!isAndroidUsbInterfaceName(name)) continue
            val isUp = runCatching { nif.isUp }.getOrDefault(false)
            val isLoopback = runCatching { nif.isLoopback }.getOrDefault(false)
            if (!isUp || isLoopback) continue

            val ifaceAddrs = runCatching { nif.interfaceAddresses.orEmpty() }.getOrDefault(emptyList())
            for (ifaceAddr in ifaceAddrs) {
                val addr = ifaceAddr.address as? Inet4Address ?: continue
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) continue
                val ip = addr.hostAddress?.substringBefore('%')?.trim().orEmpty()
                if (ip.isEmpty()) continue
                val prefix = ifaceAddr.networkPrefixLength.toInt().takeIf { it in 1..32 }
                results.add(
                    AndroidUsbInterface(
                        name = name,
                        ipv4Address = ip,
                        prefixLength = prefix,
                        likelyPeerGatewayIpv4 = guessPeerGatewayIpv4(ip, prefix)
                    )
                )
            }
        }
        return results
    }

    internal fun isAndroidUsbInterfaceName(name: String): Boolean {
        val lower = name.trim().lowercase(Locale.US)
        return lower.startsWith("rndis") ||
            lower.startsWith("ncm") ||
            lower.startsWith("usb") ||
            lower.startsWith("eth")
    }

    internal fun guessPeerGatewayIpv4(localIpv4: String, prefixLength: Int?): String? {
        val parts = localIpv4.split('.')
        if (parts.size != 4) return null
        val octets = parts.map { it.toIntOrNull() ?: return null }
        if (octets.any { it !in 0..255 }) return null

        val prefix = prefixLength ?: 24
        if (prefix >= 31) {
            val last = octets[3] xor 1
            return "${octets[0]}.${octets[1]}.${octets[2]}.$last"
        }
        if (prefix == 30) {
            val base = octets[3] and 0xFC
            val candidate = if (octets[3] == base + 1) base + 2 else base + 1
            return "${octets[0]}.${octets[1]}.${octets[2]}.$candidate"
        }
        val hostOctet = if (octets[3] != 1) 1 else 2
        return "${octets[0]}.${octets[1]}.${octets[2]}.$hostOctet"
    }

    fun isReverseUsbTunnelReachable(
        port: Int = USB_REVERSE_MTLS_PORT,
        timeoutMs: Int = 150
    ): Boolean {
        if (port !in 1..65535) return false
        val clampedTimeoutMs = timeoutMs.coerceIn(20, 5_000)
        return runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(loopbackInetAddress(), port), clampedTimeoutMs)
            }
            true
        }.getOrDefault(false)
    }

    fun isUsbDisconnectError(t: Throwable): Boolean = UsbTransportBridge.isUsbDisconnectError(t)
}

internal val HIGH_THROUGHPUT_SOCKET_BUFFER_LADDER = intArrayOf(
    8 * 1024 * 1024,
    4 * 1024 * 1024,
    2 * 1024 * 1024
)

internal fun configureHighThroughputSocketLadder(socket: Socket, soTimeoutMs: Int = 60_000) {
    GlideDropProtocolCore.configureHighThroughputSocket(socket, soTimeoutMs)
    runCatching { socket.tcpNoDelay = true }
    for (bytes in HIGH_THROUGHPUT_SOCKET_BUFFER_LADDER) {
        val okSend = runCatching {
            socket.sendBufferSize = bytes
            socket.sendBufferSize >= bytes / 2
        }.getOrDefault(false)
        if (okSend) break
    }
    for (bytes in HIGH_THROUGHPUT_SOCKET_BUFFER_LADDER) {
        val okRecv = runCatching {
            socket.receiveBufferSize = bytes
            socket.receiveBufferSize >= bytes / 2
        }.getOrDefault(false)
        if (okRecv) break
    }
}

internal fun configureHighThroughputServerSocketLadder(serverSocket: ServerSocket) {
    for (bytes in HIGH_THROUGHPUT_SOCKET_BUFFER_LADDER) {
        val okRecv = runCatching {
            serverSocket.receiveBufferSize = bytes
            serverSocket.receiveBufferSize >= bytes / 2
        }.getOrDefault(false)
        if (okRecv) break
    }
}

/**
 * Loopback-only (`127.0.0.1:52389`) acceptor for `adb forward` USB mTLS sessions.
 * Never binds `0.0.0.0` or any external interface; accepted sockets are tuned for high
 * throughput and delegated to [onClientAccepted] (which upgrades them to TLS 1.3 + mTLS).
 */
class LoopbackUsbMtlsAcceptor(
    val port: Int = AndroidUsbTransport.USB_LOOPBACK_MTLS_PORT,
    private val maxConcurrentClients: Int = 8,
    private val logger: ((String) -> Unit)? = null,
    private val onClientAccepted: (Socket) -> Unit
) : Closeable {

    init {
        require(port in 1..65535) { "Invalid loopback USB mTLS port: $port" }
        require(maxConcurrentClients in 1..64) { "Invalid maxConcurrentClients: $maxConcurrentClients" }
    }

    private val running = AtomicBoolean(false)
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptThread: Thread? = null
    @Volatile
    private var workerPool: ExecutorService? = null

    val isRunning: Boolean
        get() = running.get()

    val boundPort: Int
        get() = serverSocket?.localPort?.takeIf { it > 0 } ?: -1

    @Synchronized
    fun start(): Boolean {
        if (running.get()) return true

        val loopback = AndroidUsbTransport.loopbackInetAddress()
        require(loopback.isLoopbackAddress && !loopback.isAnyLocalAddress) {
            "Refusing non-loopback bind address: ${loopback.hostAddress}"
        }

        var bound: ServerSocket? = null
        try {
            val srv = ServerSocket()
            bound = srv
            srv.reuseAddress = true
            configureHighThroughputServerSocketLadder(srv)
            srv.bind(InetSocketAddress(loopback, port), 32)
            val actualAddr = srv.inetAddress
            if (actualAddr == null || actualAddr.isAnyLocalAddress || !actualAddr.isLoopbackAddress) {
                throw SecurityException("Refusing non-loopback USB mTLS bind: ${actualAddr?.hostAddress}")
            }

            val pool = ThreadPoolExecutor(
                1,
                maxConcurrentClients,
                30L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(maxConcurrentClients * 2),
                { runnable ->
                    Thread(runnable, "glidedrop-usb-client").apply { isDaemon = true }
                },
                ThreadPoolExecutor.AbortPolicy()
            )
            serverSocket = srv
            workerPool = pool
            running.set(true)

            val thread = Thread({
                acceptLoop(srv, pool)
            }, "glidedrop-usb-accept").apply {
                isDaemon = true
                start()
            }
            acceptThread = thread
            logger?.invoke("USB loopback mTLS acceptor listening on 127.0.0.1:${srv.localPort}")
            return true
        } catch (t: Throwable) {
            running.set(false)
            runCatching { bound?.close() }
            serverSocket = null
            workerPool?.shutdownNow()
            workerPool = null
            logger?.invoke("Failed to start USB loopback acceptor on 127.0.0.1:$port: ${t.message}")
            return false
        }
    }

    private fun acceptLoop(srv: ServerSocket, pool: ExecutorService) {
        while (running.get() && !srv.isClosed) {
            val client = try {
                srv.accept()
            } catch (_: Throwable) {
                if (!running.get() || srv.isClosed) break
                continue
            }

            val remoteAddr = client.inetAddress
            if (remoteAddr == null || !remoteAddr.isLoopbackAddress || remoteAddr.isAnyLocalAddress) {
                runCatching { client.close() }
                continue
            }

            configureHighThroughputSocketLadder(client, soTimeoutMs = 30_000)
            val submitted = runCatching {
                pool.execute {
                    try {
                        onClientAccepted(client)
                    } catch (t: Throwable) {
                        logger?.invoke("USB loopback client handler failed: ${t.message}")
                        runCatching { client.close() }
                    }
                }
                true
            }.getOrDefault(false)

            if (!submitted) {
                runCatching { client.close() }
            }
        }
    }

    @Synchronized
    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        workerPool?.shutdownNow()
        workerPool = null
    }

    override fun close() {
        stop()
    }
}
