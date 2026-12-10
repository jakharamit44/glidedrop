package io.github.jakharamit44.glidedrop

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Android ConnectivityManager upstream wrapper around the shared JVM [HardenedProxyServer].
 * All SOCKS5, HTTP CONNECT/Forward parsing, SSRF validation, and bidirectional relay logic
 * live in [HardenedProxyServer].
 */
class EmbeddedProxyServer internal constructor(
    private val context: Context? = null,
    val port: Int = 0,
    private val logger: ((String) -> Unit)? = null,
    private val outboundAddressResolver: ((Network?, String) -> Array<InetAddress>)? = null,
    private val outboundSocketConnectHook: ((Socket, InetAddress, Int, Int) -> Unit)? = null,
    private val allowedP2pSubnetsProvider: () -> List<Pair<ByteArray, Int>> = { emptyList() },
    private val allowLoopbackClients: Boolean = false
) : Closeable {

    constructor(
        context: Context? = null,
        port: Int = 0,
        logger: ((String) -> Unit)? = null
    ) : this(context, port, logger, null, null, { emptyList() }, false)

    companion object {
        internal fun unwrapMappedIpv4Bytes(raw: ByteArray): ByteArray =
            HardenedProxyServer.unwrapMappedIpv4Bytes(raw)

        internal fun matchesCidr(addrBytes: ByteArray, networkBytes: ByteArray, prefixLen: Int): Boolean =
            HardenedProxyServer.matchesCidr(addrBytes, networkBytes, prefixLen)

        internal fun isLoopbackBytes(raw: ByteArray): Boolean =
            HardenedProxyServer.isLoopbackBytes(raw)

        fun isClientAllowed(
            addr: InetAddress?,
            allowedSubnets: List<Pair<ByteArray, Int>> = emptyList(),
            allowLoopbackClients: Boolean = false
        ): Boolean = HardenedProxyServer.isClientAllowed(addr, allowedSubnets, allowLoopbackClients)

        fun isP2pSubnetAddress(
            addr: InetAddress?,
            allowedSubnets: List<Pair<ByteArray, Int>> = emptyList()
        ): Boolean = HardenedProxyServer.isP2pSubnetAddress(addr, allowedSubnets)

        internal fun parseIpv4Literal(host: String): ByteArray? =
            HardenedProxyServer.parseIpv4Literal(host)

        internal fun parseIpv6Literal(host: String): ByteArray? =
            HardenedProxyServer.parseIpv6Literal(host)

        internal fun isBlockedIpv4Bytes(b: ByteArray): Boolean =
            HardenedProxyServer.isBlockedIpv4Bytes(b)

        internal fun isBlockedIpv6Bytes(b: ByteArray): Boolean =
            HardenedProxyServer.isBlockedIpv6Bytes(b)

        fun isBlockedInetAddress(
            addr: InetAddress?,
            allowedP2pSubnets: List<Pair<ByteArray, Int>> = emptyList()
        ): Boolean = HardenedProxyServer.isBlockedInetAddress(addr, allowedP2pSubnets)

        fun isTargetSafe(
            host: String,
            port: Int,
            allowedP2pSubnets: List<Pair<ByteArray, Int>> = emptyList()
        ): Boolean = HardenedProxyServer.isTargetSafe(host, port, allowedP2pSubnets)

        internal fun hasInvalidHttpHeaderSyntax(rawHeaderBlock: String): Boolean =
            HardenedProxyServer.hasInvalidHttpHeaderSyntax(rawHeaderBlock)

        internal fun hasConflictingFramingHeaders(rawHeaderBlock: String): Boolean =
            HardenedProxyServer.hasConflictingFramingHeaders(rawHeaderBlock)

        internal fun hasUpgradeHeader(rawHeaderBlock: String): Boolean =
            HardenedProxyServer.hasUpgradeHeader(rawHeaderBlock)

        internal fun <T> selectBestUpstreamNetwork(
            active: NetworkCandidate<T>?,
            requestedCellular: NetworkCandidate<T>?,
            allNetworks: List<NetworkCandidate<T>>
        ): T? = HardenedProxyServer.selectBestUpstreamNetwork(
            active?.let { HardenedProxyServer.Companion.NetworkCandidate(it.network, it.hasInternet, it.isValidated, it.isCellular) },
            requestedCellular?.let { HardenedProxyServer.Companion.NetworkCandidate(it.network, it.hasInternet, it.isValidated, it.isCellular) },
            allNetworks.map { HardenedProxyServer.Companion.NetworkCandidate(it.network, it.hasInternet, it.isValidated, it.isCellular) }
        )

        internal fun rewriteForwardHttpHeaders(
            method: String,
            rewrittenUri: String,
            httpVersion: String,
            rawHeaderBlock: String
        ): String = HardenedProxyServer.rewriteForwardHttpHeaders(method, rewrittenUri, httpVersion, rawHeaderBlock)
    }

    internal data class NetworkCandidate<T>(
        val network: T,
        val hasInternet: Boolean,
        val isValidated: Boolean,
        val isCellular: Boolean
    )

    private val isActive = AtomicBoolean(false)
    private val cellularNetworkRef = AtomicReference<Network?>(null)
    @Volatile
    private var cellularNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var cellularReadyLatch: CountDownLatch? = null
    @Volatile
    private var cellularRequestDeadlineMs: Long = 0L

    private val connector = object : ProxyUpstreamConnector<Network> {
        override fun onStart() {
            isActive.set(true)
            requestCellularUpstreamNetwork()
        }

        override fun onStop() {
            isActive.set(false)
            releaseCellularUpstreamNetwork()
        }

        override fun currentUpstream(): Network? = getUpstreamNetwork()

        override fun resolveAddresses(upstream: Network?, cleanHost: String): Array<InetAddress> =
            outboundAddressResolver?.invoke(upstream, cleanHost)
                ?: upstream?.getAllByName(cleanHost)
                ?: InetAddress.getAllByName(cleanHost)

        override fun createSocket(upstream: Network?): Socket =
            upstream?.socketFactory?.createSocket() ?: Socket()

        override fun fallbackUpstreams(primary: Network?): List<Network?> =
            getFallbackNetworks(exclude = primary)
    }

    private val delegate = HardenedProxyServer(
        port = port,
        upstreamConnector = connector,
        logger = logger,
        outboundSocketConnectHook = outboundSocketConnectHook,
        allowedP2pSubnetsProvider = allowedP2pSubnetsProvider,
        allowLoopbackClients = allowLoopbackClients
    )

    private val isRunning = delegate.isRunningState
    private val activeSockets = delegate.activeSocketsState
    private val clientCount = delegate.clientCountState

    val actualPort: Int
        get() = delegate.actualPort

    val running: Boolean
        get() = delegate.running

    @Synchronized
    fun start(): Boolean = delegate.start()

    @Synchronized
    fun stop() = delegate.stop()

    override fun close() = delegate.close()

    private fun handleSocks5(client: Socket, input: InputStream, upstreamNetwork: Network?) =
        delegate.handleSocks5(client, input, upstreamNetwork)

    private fun handleHttpRequest(client: Socket, input: InputStream, upstreamNetwork: Network?) =
        delegate.handleHttpRequest(client, input, upstreamNetwork)

    private fun pipeStream(
        input: InputStream,
        output: OutputStream,
        lastActivityNs: java.util.concurrent.atomic.AtomicLong,
        idleTimeoutNs: Long
    ) = delegate.pipeStream(input, output, lastActivityNs, idleTimeoutNs)

    internal fun parseForwardHttpTarget(uriStr: String, fullHeaders: String): Triple<String, Int, String> =
        HardenedProxyServer.parseForwardHttpTarget(uriStr, fullHeaders)

    internal fun parseAuthority(authority: String, defaultPort: Int = 443): Pair<String, Int> =
        HardenedProxyServer.parseAuthority(authority, defaultPort)

    private fun requestCellularUpstreamNetwork() {
        val ctx = context ?: return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        if (cellularNetworkCallback != null) return

        val latch = CountDownLatch(1)
        cellularReadyLatch = latch
        cellularRequestDeadlineMs = System.currentTimeMillis() + 2_000L

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!isActive.get()) return
                cellularNetworkRef.set(network)
                latch.countDown()
                logger?.invoke("EmbeddedProxyServer: cellular upstream network available ($network)")
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (!isActive.get()) return
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                ) {
                    cellularNetworkRef.set(network)
                    if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        latch.countDown()
                    }
                }
            }

            override fun onLost(network: Network) {
                if (cellularNetworkRef.compareAndSet(network, null) && isActive.get()) {
                    logger?.invoke("EmbeddedProxyServer: cellular upstream network lost ($network)")
                }
            }

            override fun onUnavailable() {
                latch.countDown()
            }
        }

        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.requestNetwork(request, callback, 5_000)
            cellularNetworkCallback = callback
        } catch (t: Throwable) {
            cellularReadyLatch = null
            cellularNetworkCallback = null
            logger?.invoke("EmbeddedProxyServer: cellular requestNetwork unavailable (${t.message})")
        }
    }

    private fun releaseCellularUpstreamNetwork() {
        val callback = cellularNetworkCallback
        cellularNetworkCallback = null
        cellularReadyLatch?.countDown()
        cellularReadyLatch = null
        cellularNetworkRef.set(null)
        val ctx = context
        if (callback != null && ctx != null) {
            runCatching {
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(callback)
            }
        }
    }

    private fun toCandidate(cm: ConnectivityManager, net: Network?): NetworkCandidate<Network>? {
        if (net == null) return null
        val caps = cm.getNetworkCapabilities(net) ?: return null
        val usableInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        return NetworkCandidate(
            network = net,
            hasInternet = usableInternet,
            isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        )
    }

    @Suppress("DEPRECATION")
    private fun getUpstreamNetwork(): Network? {
        val ctx = context ?: return null
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null

        val activeCandidate = toCandidate(cm, cm.activeNetwork)
        var cellularCandidate = toCandidate(cm, cellularNetworkRef.get())
        var allCandidates = cm.allNetworks.mapNotNull { toCandidate(cm, it) }

        val hasCellular = (cellularCandidate != null && cellularCandidate.hasInternet) ||
            allCandidates.any { it.hasInternet && it.isCellular }

        if (!hasCellular && cellularNetworkCallback != null) {
            val remainingMs = cellularRequestDeadlineMs - System.currentTimeMillis()
            if (remainingMs > 0L) {
                runCatching {
                    cellularReadyLatch?.await(minOf(1_500L, remainingMs), TimeUnit.MILLISECONDS)
                }
                cellularCandidate = toCandidate(cm, cellularNetworkRef.get())
                allCandidates = cm.allNetworks.mapNotNull { toCandidate(cm, it) }
            }
        }

        return selectBestUpstreamNetwork(activeCandidate, cellularCandidate, allCandidates)
    }

    @Suppress("DEPRECATION")
    private fun getFallbackNetworks(exclude: Network?): List<Network> {
        val ctx = context ?: return emptyList()
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptyList()

        val seen = LinkedHashSet<Network>()
        val candidates = ArrayList<NetworkCandidate<Network>>(4)
        fun consider(net: Network?) {
            if (net == null || net == exclude || !seen.add(net)) return
            val cand = toCandidate(cm, net) ?: return
            if (cand.hasInternet) candidates.add(cand)
        }

        consider(cellularNetworkRef.get())
        consider(cm.activeNetwork)
        for (net in cm.allNetworks) {
            consider(net)
        }

        val ordered = ArrayList<Network>(candidates.size)
        candidates.filter { it.isValidated && it.isCellular }.forEach { ordered.add(it.network) }
        candidates.filter { it.isValidated && !it.isCellular }.forEach { ordered.add(it.network) }
        candidates.filter { !it.isValidated && it.isCellular }.forEach { ordered.add(it.network) }
        candidates.filter { !it.isValidated && !it.isCellular }.forEach { ordered.add(it.network) }
        return ordered
    }
}
