package io.github.jakharamit44.glidedrop

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ProtocolAvailabilityResolverTest {

    private data class ProbeCall(val host: String, val port: Int, val timeoutMs: Int)

    @Test
    fun resolveAllAvailableRanksByPriorityUsesExactTimeoutsAndBadges() = runTest {
        val calls = Collections.synchronizedList(mutableListOf<ProbeCall>())
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { host, port, timeoutMs ->
                calls.add(ProbeCall(host, port, timeoutMs))
                true
            },
            clockMs = { 1_000L }
        )

        val snapshot = PeerRouteSnapshot(
            peerId = "peer-1",
            peerName = "Pixel 9 Pro",
            usbHost = "127.0.0.1",
            usbPort = USB_LOOPBACK_MTLS_PORT,
            usbSerial = "R5CW1234",
            lanHost = "192.168.1.44",
            lanPort = 52388,
            lanDiscoveredVia = "mDNS",
            p2pCapable = true,
            blePsm = 192,
            bleRssi = -54,
            onSameLanSubnet = true,
            localWifiConnected = true,
            payloadBytes = 4L * 1024L * 1024L
        )

        val result = resolver.resolve(snapshot)

        assertEquals(
            listOf(
                TransferProtocol.USB_CABLE,
                TransferProtocol.SAME_WIFI_LAN,
                TransferProtocol.WIFI_DIRECT_5GHZ,
                TransferProtocol.BLE_L2CAP
            ),
            result.map { it.protocol }
        )
        assertTrue(result.all { it.status == ProtocolStatus.AVAILABLE && it.unavailableReason == null })
        assertEquals(listOf(true, false, false, false), result.map { it.recommended })
        assertEquals(
            listOf(
                "Wired · Up to 5 Gbps",
                "5 GHz LAN · Up to 1 Gbps",
                "Direct 5 GHz · ~800 Mbps",
                "Short Range · Small Files"
            ),
            result.map { it.speedBadge }
        )
        assertTrue(calls.contains(ProbeCall("127.0.0.1", USB_LOOPBACK_MTLS_PORT, 150)))
        assertTrue(calls.contains(ProbeCall("192.168.1.44", 52388, 200)))
    }

    @Test
    fun resolveProbesUsbAndLanConcurrently() = runTest {
        val bothStarted = CountDownLatch(2)
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ ->
                bothStarted.countDown()
                bothStarted.await(2, TimeUnit.SECONDS)
            },
            clockMs = { 100L }
        )

        val snapshot = PeerRouteSnapshot(
            peerId = "peer-concurrent",
            peerName = "MacBook Pro",
            usbHost = "127.0.0.1",
            usbPort = USB_REVERSE_MTLS_PORT,
            lanHost = "192.168.1.10",
            lanPort = 52388,
            onSameLanSubnet = true,
            localWifiConnected = true
        )

        val result = resolver.resolve(snapshot)
        assertEquals(ProtocolStatus.AVAILABLE, result.first { it.protocol == TransferProtocol.USB_CABLE }.status)
        assertEquals(ProtocolStatus.AVAILABLE, result.first { it.protocol == TransferProtocol.SAME_WIFI_LAN }.status)
    }

    @Test
    fun usbUnavailabilityReasonsCoverMissingCableDebuggingAndUnreachableEndpoint() = runTest {
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ -> false },
            clockMs = { 100L }
        )

        val noCable = resolver.resolve(PeerRouteSnapshot("p1", "Peer"))
            .first { it.protocol == TransferProtocol.USB_CABLE }
        assertEquals(ProtocolStatus.UNAVAILABLE, noCable.status)
        assertEquals("No USB cable detected", noCable.unavailableReason)

        val cableNoDebugging = resolver.resolve(
            PeerRouteSnapshot("p2", "Peer", usbInterface = "en7")
        ).first { it.protocol == TransferProtocol.USB_CABLE }
        assertEquals("Enable USB debugging or USB tethering", cableNoDebugging.unavailableReason)

        val serialNoForward = resolver.resolve(
            PeerRouteSnapshot("p3", "Peer", usbSerial = "ADB123")
        ).first { it.protocol == TransferProtocol.USB_CABLE }
        assertEquals("Enable USB debugging or USB tethering", serialNoForward.unavailableReason)

        val endpointUnreachable = resolver.resolve(
            PeerRouteSnapshot("p4", "Peer", usbHost = "127.0.0.1", usbPort = USB_LOOPBACK_MTLS_PORT)
        ).first { it.protocol == TransferProtocol.USB_CABLE }
        assertEquals("USB endpoint unreachable", endpointUnreachable.unavailableReason)
    }

    @Test
    fun lanUnavailabilityReasonsCoverDisconnectedDifferentSubnetAndUnreachableWithoutSpuriousProbes() = runTest {
        val probeCount = AtomicInteger(0)
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ ->
                probeCount.incrementAndGet()
                false
            },
            clockMs = { 100L }
        )

        val wifiOff = resolver.resolve(
            PeerRouteSnapshot("p1", "Peer", lanHost = "192.168.1.5", lanPort = 52388, localWifiConnected = false, onSameLanSubnet = true)
        ).first { it.protocol == TransferProtocol.SAME_WIFI_LAN }
        assertEquals("Wi-Fi disconnected", wifiOff.unavailableReason)
        assertEquals(0, probeCount.get())

        val diffSubnet = resolver.resolve(
            PeerRouteSnapshot("p2", "Peer", lanHost = "10.0.0.5", lanPort = 52388, localWifiConnected = true, onSameLanSubnet = false)
        ).first { it.protocol == TransferProtocol.SAME_WIFI_LAN }
        assertEquals("Different Wi-Fi network", diffSubnet.unavailableReason)
        assertEquals(0, probeCount.get())

        val unreachable = resolver.resolve(
            PeerRouteSnapshot("p3", "Peer", lanHost = "192.168.1.5", lanPort = 52388, localWifiConnected = true, onSameLanSubnet = true)
        ).first { it.protocol == TransferProtocol.SAME_WIFI_LAN }
        assertEquals("Device unreachable on local network", unreachable.unavailableReason)
        assertEquals(1, probeCount.get())
    }

    @Test
    fun wifiDirectAndBleUnavailabilityReasonsAndBoundaryAreAccurate() = runTest {
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ -> false },
            clockMs = { 100L }
        )

        val hotspotBlocked = resolver.resolve(
            PeerRouteSnapshot("p1", "Peer", p2pCapable = true, mobileHotspotBlockingP2p = true, blePsm = 192, bleRssi = -50)
        )
        assertEquals(
            "Turn off Mobile Hotspot for Direct 5 GHz",
            hotspotBlocked.first { it.protocol == TransferProtocol.WIFI_DIRECT_5GHZ }.unavailableReason
        )
        assertEquals(TransferProtocol.BLE_L2CAP, hotspotBlocked.first { it.recommended }.protocol)

        val outOfRange = resolver.resolve(
            PeerRouteSnapshot("p2", "Peer", p2pCapable = true, blePsm = 0, bleRssi = -127)
        )
        assertEquals(
            "Device out of Bluetooth range",
            outOfRange.first { it.protocol == TransferProtocol.WIFI_DIRECT_5GHZ }.unavailableReason
        )
        assertEquals(
            "Bluetooth off or out of range",
            outOfRange.first { it.protocol == TransferProtocol.BLE_L2CAP }.unavailableReason
        )
        assertTrue(outOfRange.none { it.recommended })

        val notSupported = resolver.resolve(
            PeerRouteSnapshot("p3", "Peer", p2pCapable = false, blePsm = 192, bleRssi = -55)
        )
        assertEquals(
            "Not supported between these devices",
            notSupported.first { it.protocol == TransferProtocol.WIFI_DIRECT_5GHZ }.unavailableReason
        )

        val exactBleLimit = resolver.resolve(
            PeerRouteSnapshot("p4", "Peer", blePsm = 192, bleRssi = -60, payloadBytes = BLE_MAX_PAYLOAD_BYTES)
        ).first { it.protocol == TransferProtocol.BLE_L2CAP }
        assertEquals(ProtocolStatus.AVAILABLE, exactBleLimit.status)
        assertNull(exactBleLimit.unavailableReason)

        val overBleLimit = resolver.resolve(
            PeerRouteSnapshot("p5", "Peer", blePsm = 192, bleRssi = -60, payloadBytes = BLE_MAX_PAYLOAD_BYTES + 1L)
        ).first { it.protocol == TransferProtocol.BLE_L2CAP }
        assertEquals(ProtocolStatus.UNAVAILABLE, overBleLimit.status)
        assertEquals("Files too large for Bluetooth", overBleLimit.unavailableReason)
        assertFalse(overBleLimit.recommended)
    }

    @Test
    fun cacheHoldsFor3SecondsPerPeerAndForceRefreshOrSnapshotChangeBypasses() = runTest {
        var nowMs = 10_000L
        val probeCount = AtomicInteger(0)
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ ->
                probeCount.incrementAndGet()
                true
            },
            clockMs = { nowMs }
        )

        val peerA = PeerRouteSnapshot(
            peerId = "peer-a",
            peerName = "Mac",
            usbHost = "127.0.0.1",
            usbPort = USB_LOOPBACK_MTLS_PORT,
            lanHost = "192.168.1.20",
            lanPort = 52388,
            onSameLanSubnet = true,
            localWifiConnected = true
        )

        resolver.resolve(peerA)
        assertEquals(2, probeCount.get())

        nowMs = 12_999L
        resolver.resolve(peerA)
        assertEquals(2, probeCount.get())

        resolver.resolve(peerA, forceRefresh = true)
        assertEquals(4, probeCount.get())

        nowMs = 16_000L
        resolver.resolve(peerA)
        assertEquals(6, probeCount.get())

        val peerB = peerA.copy(peerId = "peer-b")
        resolver.resolve(peerB)
        assertEquals(8, probeCount.get())

        val peerALargePayload = peerA.copy(payloadBytes = BLE_MAX_PAYLOAD_BYTES + 1L)
        resolver.resolve(peerALargePayload)
        assertEquals(10, probeCount.get())
    }

    @Test
    fun quickShareAndLocalSendRemainAvailableOverMobileHotspotWhenWifiDirectBlocked() = runTest {
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ -> true },
            clockMs = { 500L }
        )
        val qsResult = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "quickshare-Ab12",
                peerName = "MacBook Pro",
                lanHost = "192.168.43.15",
                quickSharePort = 53318,
                onSameLanSubnet = true,
                localWifiConnected = true,
                mobileHotspotBlockingP2p = true,
                protocolFamily = PeerProtocolFamily.QUICK_SHARE
            )
        )
        assertEquals(
            ProtocolStatus.AVAILABLE,
            qsResult.first { it.protocol == TransferProtocol.QUICK_SHARE_LAN }.status
        )

        val lsResult = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "localsend-1234",
                peerName = "MacBook Pro",
                lanHost = "192.168.43.15",
                localSendPort = 53317,
                onSameLanSubnet = true,
                localWifiConnected = true,
                mobileHotspotBlockingP2p = true,
                protocolFamily = PeerProtocolFamily.LOCALSEND_V2
            )
        )
        assertEquals(
            ProtocolStatus.AVAILABLE,
            lsResult.first { it.protocol == TransferProtocol.LOCALSEND_HTTPS }.status
        )
    }

    @Test
    fun quickShareRemainsAvailableOffWifiAndBehindApIsolationWhenBluetoothMacPresent() = runTest {
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ -> false },
            clockMs = { 900L }
        )
        // Offline / Wi-Fi off -> Bluetooth + Wi-Fi Hotspot upgrade keeps Quick Share available
        val offlineQs = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "quickshare-T8AG",
                peerName = "Ankit's phone",
                localWifiConnected = false,
                onSameLanSubnet = false,
                quickShareBtMac = "E4:E2:6C:E7:39:4E",
                protocolFamily = PeerProtocolFamily.QUICK_SHARE
            )
        )
        assertEquals(
            ProtocolStatus.AVAILABLE,
            offlineQs.first { it.protocol == TransferProtocol.QUICK_SHARE_LAN }.status
        )

        // Same Wi-Fi with AP isolation blocking TCP -> falls back cleanly to Bluetooth + Wi-Fi upgrade
        val apIsolatedQs = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "quickshare-Q4QU",
                peerName = "Ankit's phone",
                lanHost = "192.168.100.18",
                quickSharePort = 53601,
                localWifiConnected = true,
                onSameLanSubnet = true,
                quickShareBtMac = "E4:E2:6C:E7:39:4E",
                protocolFamily = PeerProtocolFamily.QUICK_SHARE
            )
        )
        val apOpt = apIsolatedQs.first { it.protocol == TransferProtocol.QUICK_SHARE_LAN }
        assertEquals(ProtocolStatus.AVAILABLE, apOpt.status)
        assertTrue(apOpt.detail.contains("Bluetooth"))
    }
}
