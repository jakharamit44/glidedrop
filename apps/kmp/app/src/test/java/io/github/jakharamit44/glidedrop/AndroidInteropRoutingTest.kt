package io.github.jakharamit44.glidedrop

import io.github.jakharamit44.glidedrop.GlideDropNode.Companion.LanRouteMeta
import io.github.jakharamit44.glidedrop.GlideDropNode.Companion.OutgoingTransportRoute
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class AndroidInteropRoutingTest {

    @Test
    fun classifyAndMatchMultiServiceTypes() {
        assertEquals(LanMdnsDiscovery.ServiceKind.GLIDEDROP, LanMdnsDiscovery.classifyServiceType("_glidedrop._tcp."))
        assertEquals(LanMdnsDiscovery.ServiceKind.GLIDEDROP, LanMdnsDiscovery.classifyServiceType("_glidedrop._tcp.local."))
        assertEquals(LanMdnsDiscovery.ServiceKind.LOCALSEND, LanMdnsDiscovery.classifyServiceType("_localsend._tcp."))
        assertEquals(LanMdnsDiscovery.ServiceKind.LOCALSEND, LanMdnsDiscovery.classifyServiceType("._localsend._tcp"))
        assertEquals(LanMdnsDiscovery.ServiceKind.QUICK_SHARE, LanMdnsDiscovery.classifyServiceType("_FC9F5ED42C8A._tcp."))
        assertEquals(LanMdnsDiscovery.ServiceKind.QUICK_SHARE, LanMdnsDiscovery.classifyServiceType("_fc9f5ed42c8a._tcp.local."))
        assertNull(LanMdnsDiscovery.classifyServiceType("_http._tcp."))
        assertTrue(LanMdnsDiscovery.isMatchingServiceType("_FC9F5ED42C8A._tcp."))
        assertFalse(LanMdnsDiscovery.isMatchingServiceType("_ipp._tcp."))
    }

    @Test
    fun rawByteTxtParsingPreservesBinaryQuickShareNRecordWithoutUtf8TrimCorruption() {
        // Non-UTF-8 nonce bytes + leading flags byte 0x02 (< 0x20, which String.trim() would strip).
        val binaryNonce = byteArrayOf(
            0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0x00,
            0x20, 0x0A, 0x0D, 0x9F.toByte(),
            0xC0.toByte(), 0xAF.toByte(), 0x11, 0x22,
            0x33, 0x44, 0x55, 0x20
        )
        val rawEndpointBlob = QuickShareMdns.encodeEndpointInfo(
            deviceName = "Pixel 9 Pro",
            deviceType = QuickShareMdns.DeviceType.PHONE,
            nonce = binaryNonce,
            visible = true
        )
        assertEquals(0x02, rawEndpointBlob[0].toInt() and 0xFF)

        val attrs = mapOf(
            "N" to rawEndpointBlob,
            "Port" to "53318".toByteArray(StandardCharsets.UTF_8)
        )
        val rawParsed = LanMdnsDiscovery.parseRawTxtAttributes(attrs)
        assertArrayEquals(rawEndpointBlob, rawParsed["n"])

        val instance = "${QuickShareMdns.encodeInstanceName("Q7X9")}._FC9F5ED42C8A._tcp.local."
        val qsPeer = LanMdnsDiscovery.parseQuickShareService(
            instanceName = instance,
            rawAttributes = attrs,
            host = "192.168.1.44",
            port = 0
        )
        assertNotNull(qsPeer)
        assertEquals("quickshare-Q7X9", qsPeer!!.id)
        assertEquals("Q7X9", qsPeer.endpointId)
        assertEquals("Pixel 9 Pro", qsPeer.name)
        assertEquals(QuickShareMdns.DeviceType.PHONE, qsPeer.deviceType)
        assertEquals("192.168.1.44", qsPeer.host)
        assertEquals(53318, qsPeer.port)
        assertTrue(qsPeer.visible)

        val decodedInfo = LanMdnsDiscovery.parseQuickShareEndpointInfo(rawParsed)
        assertNotNull(decodedInfo)
        assertArrayEquals(binaryNonce, decodedInfo!!.nonce)
    }

    @Test
    fun base64UrlQuickShareAndLocalSendTxtParsingRoundTrip() {
        val qsTxt = QuickShareMdns.buildTxtRecords(
            deviceName = "Galaxy S25",
            deviceType = QuickShareMdns.DeviceType.PHONE,
            port = 54321
        ).mapValues { (_, v) -> v.toByteArray(StandardCharsets.UTF_8) }

        val qsPeer = LanMdnsDiscovery.parseQuickShareService(
            instanceName = QuickShareMdns.encodeInstanceName("AB12"),
            rawAttributes = qsTxt,
            host = "192.168.1.80",
            port = 54321
        )
        assertNotNull(qsPeer)
        assertEquals("quickshare-AB12", qsPeer!!.id)
        assertEquals("Galaxy S25", qsPeer.name)
        assertEquals(54321, qsPeer.port)

        val fp = "ab".repeat(32)
        val lsAttrs = mapOf(
            "Alias" to "Workstation".toByteArray(StandardCharsets.UTF_8),
            "Version" to "2.1".toByteArray(StandardCharsets.UTF_8),
            "DeviceModel" to "MacBook Pro".toByteArray(StandardCharsets.UTF_8),
            "DeviceType" to "desktop".toByteArray(StandardCharsets.UTF_8),
            "Fingerprint" to fp.toByteArray(StandardCharsets.UTF_8),
            "Port" to "53317".toByteArray(StandardCharsets.UTF_8),
            "Protocol" to "https".toByteArray(StandardCharsets.UTF_8)
        )
        val lsPeer = LanMdnsDiscovery.parseLocalSendService(
            rawAttributes = lsAttrs,
            host = "192.168.1.50",
            port = 0
        )
        assertNotNull(lsPeer)
        assertEquals("Workstation", lsPeer!!.alias)
        assertEquals(53317, lsPeer.port)
        assertEquals(LocalSendProtocol.HTTPS, lsPeer.protocol)
        assertEquals(fp, lsPeer.fingerprint)
    }

    @Test
    fun outgoingRoutingSelectsExplicitAndImplicitInteropTransports() {
        val gdPeer = GlideDropPeer(
            id = "desktop-abc",
            name = "MacBook",
            host = "192.168.1.10",
            port = 52388,
            protocolFamily = PeerProtocolFamily.GLIDEDROP
        )
        val lsPeer = GlideDropPeer(
            id = "localsend-fp",
            name = "LocalSend Peer",
            host = "192.168.1.20",
            port = 53317,
            protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
            badgeLabel = "LocalSend"
        )
        val qsPeer = GlideDropPeer(
            id = "quickshare-EP01",
            name = "Quick Share Peer",
            host = "192.168.1.30",
            port = 53318,
            protocolFamily = PeerProtocolFamily.QUICK_SHARE,
            badgeLabel = "Quick Share"
        )

        assertEquals(
            OutgoingTransportRoute.GLIDEDROP_USB,
            GlideDropNode.resolveOutgoingTransportRoute(gdPeer, TransferProtocol.USB_CABLE)
        )
        assertEquals(
            OutgoingTransportRoute.GLIDEDROP_LAN,
            GlideDropNode.resolveOutgoingTransportRoute(gdPeer, TransferProtocol.SAME_WIFI_LAN)
        )
        assertEquals(
            OutgoingTransportRoute.GLIDEDROP_WIFI_DIRECT,
            GlideDropNode.resolveOutgoingTransportRoute(gdPeer, TransferProtocol.WIFI_DIRECT_5GHZ)
        )
        assertEquals(
            OutgoingTransportRoute.GLIDEDROP_BLE,
            GlideDropNode.resolveOutgoingTransportRoute(gdPeer, TransferProtocol.BLE_L2CAP)
        )
        assertEquals(
            OutgoingTransportRoute.GLIDEDROP_AUTO,
            GlideDropNode.resolveOutgoingTransportRoute(gdPeer, null)
        )

        assertEquals(
            OutgoingTransportRoute.LOCALSEND_HTTPS,
            GlideDropNode.resolveOutgoingTransportRoute(lsPeer, TransferProtocol.LOCALSEND_HTTPS)
        )
        assertEquals(
            OutgoingTransportRoute.LOCALSEND_HTTPS,
            GlideDropNode.resolveOutgoingTransportRoute(lsPeer, null)
        )

        assertEquals(
            OutgoingTransportRoute.QUICK_SHARE_LAN,
            GlideDropNode.resolveOutgoingTransportRoute(qsPeer, TransferProtocol.QUICK_SHARE_LAN)
        )
        assertEquals(
            OutgoingTransportRoute.QUICK_SHARE_LAN,
            GlideDropNode.resolveOutgoingTransportRoute(qsPeer, null)
        )
    }

    @Test
    fun peerRouteSnapshotMappingPopulatesInteropFieldsAndAvailability() = runTest {
        val fp = "CD".repeat(32)
        val rawLsPeer = LocalSendPeer(
            host = "192.168.1.25",
            port = 53319,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Ubuntu Desktop",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = fp
        )
        val gdLsPeer = GlideDropNode.toGlideDropPeer(rawLsPeer)
        assertEquals(PeerProtocolFamily.LOCALSEND_V2, gdLsPeer.protocolFamily)
        assertEquals("LocalSend", gdLsPeer.badgeLabel)
        assertEquals("localsend-${"cd".repeat(32)}", gdLsPeer.id)

        val lsSnapshot = GlideDropNode.buildInteropRouteSnapshot(
            peer = gdLsPeer,
            payloadBytes = 4_096L,
            localWifiConnected = true,
            onSameLanSubnet = true,
            localSendPeer = rawLsPeer
        )
        assertEquals(PeerProtocolFamily.LOCALSEND_V2, lsSnapshot.protocolFamily)
        assertEquals(53319, lsSnapshot.localSendPort)
        assertTrue(lsSnapshot.localSendHttps)
        assertEquals(fp, lsSnapshot.localSendFingerprint)
        assertEquals("192.168.1.25", lsSnapshot.lanHost)

        val rawQsPeer = QuickShareMdnsPeer(
            id = "quickshare-Z9Y8",
            instanceName = "inst",
            endpointId = "Z9Y8",
            name = "Windows PC",
            deviceType = QuickShareMdns.DeviceType.LAPTOP,
            host = "192.168.1.26",
            port = 53320
        )
        val gdQsPeer = GlideDropNode.toGlideDropPeer(rawQsPeer)
        assertEquals(PeerProtocolFamily.QUICK_SHARE, gdQsPeer.protocolFamily)
        assertEquals("Quick Share", gdQsPeer.badgeLabel)

        val qsSnapshot = GlideDropNode.buildInteropRouteSnapshot(
            peer = gdQsPeer,
            payloadBytes = 2_048L,
            localWifiConnected = true,
            onSameLanSubnet = true,
            quickSharePeer = rawQsPeer
        )
        assertEquals(PeerProtocolFamily.QUICK_SHARE, qsSnapshot.protocolFamily)
        assertEquals(53320, qsSnapshot.quickSharePort)
        assertEquals("192.168.1.26", qsSnapshot.lanHost)

        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ -> true },
            clockMs = { 1_000L }
        )
        val lsAvail = resolver.resolve(lsSnapshot)
        assertEquals(listOf(TransferProtocol.LOCALSEND_HTTPS), lsAvail.map { it.protocol })
        assertEquals(ProtocolStatus.AVAILABLE, lsAvail.first().status)
        assertTrue(lsAvail.first().recommended)

        val qsAvail = resolver.resolve(qsSnapshot)
        assertEquals(listOf(TransferProtocol.QUICK_SHARE_LAN), qsAvail.map { it.protocol })
        assertEquals(ProtocolStatus.AVAILABLE, qsAvail.first().status)
        assertTrue(qsAvail.first().recommended)

        val folderBlocked = resolver.resolve(lsSnapshot.copy(hasFolderItem = true))
        assertEquals(ProtocolStatus.UNAVAILABLE, folderBlocked.first().status)
    }

    @Test
    fun selfEchoRejectionDropsOwnLocalInterfaceIpv4AndLoopback() {
        val ownIp = InetAddress.getByName("192.168.1.77")
        val loopback = InetAddress.getByName("127.0.0.1")
        val remoteIp = InetAddress.getByName("192.168.1.88")
        val localIps = setOf("127.0.0.1", "::1", "192.168.1.77")

        assertNull(LanMdnsDiscovery.selectUsableHostAddress(listOf(loopback, ownIp), localIps))
        assertEquals(remoteIp, LanMdnsDiscovery.selectUsableHostAddress(listOf(loopback, ownIp, remoteIp), localIps))

        assertFalse(GlideDropNode.isValidLanInteropHost("127.0.0.1", localIps))
        assertFalse(GlideDropNode.isValidLanInteropHost("192.168.1.77", localIps))
        assertFalse(GlideDropNode.isValidLanInteropHost("::ffff:192.168.1.77", localIps))
        assertTrue(GlideDropNode.isValidLanInteropHost("192.168.1.88", localIps))
    }

    @Test
    fun crossProtocolDedupMergesBlePeerViaLanRoutesByPeerIdAndKeepsExternalPeers() {
        val fp = "ab".repeat(32)
        val bleMacPeer = GlideDropPeer(
            id = "ble-aa:bb:cc:dd:ee:ff",
            name = "Studio Mac (PSM 192)",
            host = "ble://AA:BB:CC:DD:EE:FF",
            port = 192,
            transport = "5GHz P2P • BLE",
            routes = PeerRouteSnapshot(
                peerId = "ble-aa:bb:cc:dd:ee:ff",
                peerName = "Studio Mac",
                blePsm = 192,
                bleRssi = -48
            )
        )
        val lanRoutes = mapOf(
            "desktop-mac1" to LanRouteMeta(
                id = "desktop-mac1",
                name = "Studio Mac (macOS)",
                platform = "macOS",
                fp = "cd".repeat(32),
                host = "192.168.1.50",
                port = 52388,
                discoveredVia = "mDNS",
                lastSeenMs = 1_000L
            )
        )
        val matchingLs = LocalSendPeer(
            host = "192.168.1.50",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Studio Mac",
            deviceModel = "MacBook Pro",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = fp
        )
        val externalHttpLs = LocalSendPeer(
            host = "192.168.1.91",
            port = 53317,
            protocol = LocalSendProtocol.HTTP,
            alias = "Linux Box",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "ef".repeat(32)
        )
        val externalQs = QuickShareMdnsPeer(
            id = "quickshare-XY12",
            instanceName = "inst-qs",
            endpointId = "XY12",
            name = "Pixel 9",
            deviceType = QuickShareMdns.DeviceType.PHONE,
            host = "192.168.1.92",
            port = 53318
        )

        val merged = GlideDropNode.mergeInteropPeersIntoNativePeers(
            nativePeers = listOf(bleMacPeer),
            lanRoutesByPeerId = lanRoutes,
            localSendPeers = listOf(matchingLs, externalHttpLs),
            quickSharePeers = listOf(externalQs)
        )

        assertEquals(3, merged.size)
        val mergedBle = merged.first { it.id == bleMacPeer.id }
        assertEquals(PeerProtocolFamily.GLIDEDROP, mergedBle.protocolFamily)
        assertNull(mergedBle.badgeLabel)
        assertFalse(mergedBle.httpUnencrypted)
        assertEquals("192.168.1.50", mergedBle.routes?.lanHost)
        assertEquals(53317, mergedBle.routes?.localSendPort)
        assertEquals(true, mergedBle.routes?.localSendHttps)
        assertEquals(fp, mergedBle.routes?.localSendFingerprint)

        val extLs = merged.first { it.id == "localsend-${"ef".repeat(32)}" }
        assertEquals(PeerProtocolFamily.LOCALSEND_V2, extLs.protocolFamily)
        assertEquals("LocalSend", extLs.badgeLabel)
        assertTrue(extLs.httpUnencrypted)
        assertTrue(isUnencryptedLocalSendPeer(extLs))

        val extQs = merged.first { it.id == "quickshare-XY12" }
        assertEquals(PeerProtocolFamily.QUICK_SHARE, extQs.protocolFamily)
        assertEquals("Quick Share", extQs.badgeLabel)
        assertFalse(extQs.httpUnencrypted)
    }

    @Test
    fun crossProtocolDedupNameFallbackRespectsIpPresenceGenericNamesAndPlatformMismatch() {
        val fp = "12".repeat(32)
        val bleOnlyNoIp = GlideDropPeer(
            id = "ble-11:22:33:44:55:66",
            name = "Amit Mini (PSM 140)",
            host = "ble://11:22:33:44:55:66",
            port = 140
        )
        val genericBleNoIp = GlideDropPeer(
            id = "ble-22:33:44:55:66:77",
            name = "Nearby Peer (PSM 141)",
            host = "ble://22:33:44:55:66:77",
            port = 141
        )
        val desktopWithIp = GlideDropPeer(
            id = "desktop-win1",
            name = "Workstation (Windows)",
            host = "192.168.1.40",
            port = 52388
        )

        val lsMatchingBleByName = LocalSendPeer(
            host = "192.168.1.60",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Amit Mini (macOS)",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = fp
        )
        val lsPlatformMismatchOnBle = LocalSendPeer(
            host = "192.168.1.61",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Amit Mini",
            deviceType = LocalSendDeviceType.MOBILE,
            fingerprint = "34".repeat(32)
        )
        val lsGenericName = LocalSendPeer(
            host = "192.168.1.62",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Nearby Peer",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "56".repeat(32)
        )
        val lsSameNameDifferentIpAsDesktop = LocalSendPeer(
            host = "192.168.1.99",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Workstation",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "78".repeat(32)
        )

        val merged = GlideDropNode.mergeInteropPeersIntoNativePeers(
            nativePeers = listOf(bleOnlyNoIp, genericBleNoIp, desktopWithIp),
            lanRoutesByPeerId = emptyMap(),
            localSendPeers = listOf(
                lsMatchingBleByName,
                lsPlatformMismatchOnBle,
                lsGenericName,
                lsSameNameDifferentIpAsDesktop
            ),
            quickSharePeers = emptyList()
        )

        // bleOnlyNoIp merged with lsMatchingBleByName; the other 3 LocalSend peers must NOT merge.
        assertEquals(6, merged.size)
        val mergedMini = merged.first { it.id == bleOnlyNoIp.id }
        assertEquals(53317, mergedMini.routes?.localSendPort)
        assertTrue(merged.any { it.id == "localsend-${"34".repeat(32)}" })
        assertTrue(merged.any { it.id == "localsend-${"56".repeat(32)}" })
        assertTrue(merged.any { it.id == "localsend-${"78".repeat(32)}" })
    }

    @Test
    fun persistentPeerIdsSurviveIpShiftAndAutoRelayTargetsNativeOnly() {
        val fp = "9a".repeat(32)
        val lsAtIp1 = LocalSendPeer(
            host = "192.168.1.10",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Mac Studio",
            fingerprint = fp
        )
        val lsAtIp2 = lsAtIp1.copy(host = "192.168.1.244")
        assertEquals(GlideDropNode.buildLocalSendPeerId(lsAtIp1), GlideDropNode.buildLocalSendPeerId(lsAtIp2))

        val nativePeer = GlideDropPeer(
            id = "desktop-mac",
            name = "Mac Studio (macOS)",
            host = "192.168.1.10",
            port = 52388,
            protocolFamily = PeerProtocolFamily.GLIDEDROP
        )
        val lsPeer = GlideDropNode.toGlideDropPeer(lsAtIp1)
        assertEquals(nativePeer, GlideDropNode.resolvePinnedRelayTargetPeer(listOf(nativePeer, lsPeer), nativePeer.id))
        assertNull(GlideDropNode.resolvePinnedRelayTargetPeer(listOf(nativePeer, lsPeer), lsPeer.id))
    }

    @Test
    fun localSendPinEnforcementAndQuickShareModalAndCopyPayloads() {
        val qsAsk = SharedIncomingAsk(
            senderName = "Pixel 9",
            summary = "photo.jpg",
            totalBytes = 2048L,
            verificationCode = "4829",
            detailHint = "Quick Share over Wi-Fi LAN · 1 item(s)",
            isQuickShare = true,
            onRespond = { _, _ -> }
        )
        val consentText = incomingConsentBodyText(qsAsk)
        assertTrue(consentText.contains("Quick Share PIN"))
        assertFalse(consentText.contains("Wi-Fi Direct"))

        val qsProgress = TransferProgress(
            label = "photo.jpg",
            percent = 0,
            doneBytes = 0L,
            totalBytes = 2048L,
            isSending = true,
            isConnecting = true,
            peerName = "Pixel 9",
            verificationCode = "4829",
            verificationHint = "Verify this 4-digit PIN matches Pixel 9"
        )
        assertEquals("4829", qsProgress.verificationCode)
        assertEquals("Verify this 4-digit PIN matches Pixel 9", qsProgress.verificationHint)

        val textRec = ReceivedItem(
            title = "LocalSend-120000.txt",
            pathOrUrl = "content://downloads/1",
            isUrl = false,
            sizeBytes = 11L,
            isOutgoing = false,
            peerName = "LocalSend",
            textContent = "hello world"
        )
        assertEquals("hello world", receivedItemCopyPayload(textRec))

        val tmpDir: File = Files.createTempDirectory("ls-pin-test").toFile()
        val server = LocalSendEngine()
        val client = LocalSendEngine()
        try {
            val info = server.start(
                LocalSendServerConfig(
                    alias = "Pin Receiver",
                    preferredPort = 0,
                    bindHost = "127.0.0.1",
                    useHttps = false,
                    downloadsDir = tmpDir,
                    requiredPin = "2468",
                    enableMulticast = false
                )
            )
            val peer = LocalSendPeer(
                host = "127.0.0.1",
                port = info.port,
                protocol = LocalSendProtocol.HTTP,
                alias = info.alias,
                fingerprint = info.fingerprint
            )
            val items = listOf(LocalSendOutgoingItem.fromText("secret note"))
            val noPinRes = client.sendToPeer(peer, items, pin = null)
            assertTrue(noPinRes is LocalSendSendResult.PinRequired)

            val okPinRes = client.sendToPeer(peer, items, pin = "2468")
            assertTrue(okPinRes is LocalSendSendResult.Success)
        } finally {
            server.close()
            client.close()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun sameSubnetNonRfc1918WifiAcceptedWhileOffSubnetRejected() {
        val localSubnets = listOf(GlideDropNode.parseCidr("172.81.96.0/20")!!)

        // Same-subnet non-RFC1918 Wi-Fi (e.g. campus/enterprise 172.81.96.x/20)
        assertTrue(GlideDropNode.isValidLanSubnetTransferIp("172.81.96.16", localSubnets))
        assertTrue(GlideDropNode.isValidLanSubnetTransferIp("172.81.111.254", localSubnets))

        // Off-subnet public / non-RFC1918 / reserved / link-local / loopback must be rejected
        assertFalse(GlideDropNode.isValidLanSubnetTransferIp("8.8.8.8", localSubnets))
        assertFalse(GlideDropNode.isValidLanSubnetTransferIp("172.32.0.1", localSubnets))
        assertFalse(GlideDropNode.isValidLanSubnetTransferIp("172.81.112.1", localSubnets))
        assertFalse(GlideDropNode.isValidLanSubnetTransferIp("127.0.0.1", localSubnets))
        assertFalse(GlideDropNode.isValidLanSubnetTransferIp("0.0.0.0", localSubnets))
        assertFalse(GlideDropNode.isValidLanSubnetTransferIp("224.0.0.251", localSubnets))
        assertFalse(GlideDropNode.isValidLanSubnetTransferIp("172.81.96.16", emptyList()))
        assertFalse(
            GlideDropNode.isValidLanSubnetTransferIp(
                "169.254.1.20",
                listOf(GlideDropNode.parseCidr("169.254.0.0/16")!!)
            )
        )

        // Existing zero-arg / empty-subnet RFC1918 contract must remain unchanged
        assertFalse(GlideDropNode.isValidPeerTransferIp("172.15.255.255"))
        assertFalse(GlideDropNode.isValidPeerTransferIp("172.32.0.1"))
        assertFalse(GlideDropNode.isValidPeerTransferIp("8.8.8.8"))

        // Interop host & desktop mTLS target validation with localSubnets
        val localIps = setOf("127.0.0.1", "::1", "172.81.96.10")
        assertTrue(
            GlideDropNode.isValidLanInteropHost(
                host = "172.81.96.16",
                localInterfaceIps = localIps,
                onSameSubnet = true,
                localSubnets = localSubnets
            )
        )
        assertFalse(
            GlideDropNode.isValidLanInteropHost(
                host = "172.81.96.10",
                localInterfaceIps = localIps,
                onSameSubnet = true,
                localSubnets = localSubnets
            )
        )
        assertFalse(
            GlideDropNode.isValidLanInteropHost(
                host = "8.8.8.8",
                localInterfaceIps = localIps,
                onSameSubnet = true,
                localSubnets = localSubnets
            )
        )
        assertFalse(
            GlideDropNode.isValidLanInteropHost(
                host = "172.32.0.1",
                localInterfaceIps = localIps,
                onSameSubnet = true,
                localSubnets = localSubnets
            )
        )

        assertTrue(
            GlideDropNode.isAllowedDesktopTransferTarget(
                targetHost = "172.81.96.16",
                peerId = "desktop-campus",
                transportMode = TransferProtocol.SAME_WIFI_LAN,
                localSubnets = localSubnets
            )
        )
        assertFalse(
            GlideDropNode.isAllowedDesktopTransferTarget(
                targetHost = "8.8.8.8",
                peerId = "desktop-campus",
                transportMode = TransferProtocol.SAME_WIFI_LAN,
                localSubnets = localSubnets
            )
        )
        assertFalse(
            GlideDropNode.isAllowedDesktopTransferTarget(
                targetHost = "172.32.0.1",
                peerId = "desktop-campus",
                transportMode = TransferProtocol.SAME_WIFI_LAN,
                localSubnets = localSubnets
            )
        )
    }

    @Test
    fun unicastSubnetSweepSupportsNonRfc1918Slash20AndSkipsReservedRanges() {
        val subnets = listOf(
            byteArrayOf(127, 0, 0, 1) to 8,
            byteArrayOf(169.toByte(), 254.toByte(), 10, 5) to 16,
            byteArrayOf(224.toByte(), 0, 0, 1) to 24,
            byteArrayOf(192.toByte(), 168.toByte(), 49, 1) to 24,
            byteArrayOf(172.toByte(), 81, 96, 10) to 20
        )
        val targets = GlideDropNode.computeUnicastSubnetSweepTargets(subnets)
        val ips = targets.map { it.hostAddress }.toSet()

        assertEquals(253, targets.size)
        assertTrue(ips.contains("172.81.96.16"))
        assertTrue(ips.contains("172.81.96.1"))
        assertTrue(ips.contains("172.81.96.254"))
        assertFalse(ips.contains("172.81.96.10"))
        assertFalse(ips.any { it?.startsWith("192.168.49.") == true || it?.startsWith("169.254.") == true })
    }

    @Test
    fun quickShareMdnsResolvesTxtIpv4FallbackAndRejectsHiddenRecords() {
        val rawAttrs = mapOf(
            "ipv4" to "192.168.100.88".toByteArray(StandardCharsets.UTF_8)
        )
        val ipv6Only = listOf(InetAddress.getByName("fe80::1234"))
        val resolved = LanMdnsDiscovery.resolveHostString(
            candidates = ipv6Only,
            rawAttributes = rawAttrs,
            localAddresses = setOf("127.0.0.1", "192.168.100.37")
        )
        assertEquals("192.168.100.88", resolved)

        val selfIgnored = LanMdnsDiscovery.resolveHostString(
            candidates = emptyList(),
            rawAttributes = mapOf("ipv4" to "192.168.100.37".toByteArray(StandardCharsets.UTF_8)),
            localAddresses = setOf("127.0.0.1", "192.168.100.37")
        )
        assertNull(selfIgnored)

        // Hidden 17-byte Google Quick Share TXT n record must never surface a phantom peer
        assertNull(
            LanMdnsDiscovery.parseQuickShareService(
                instanceName = "I1lEWET8n14AAA",
                rawAttributes = mapOf(
                    "n" to "MpUXfnelWJp-Qy1Qy6CHTec".toByteArray(StandardCharsets.UTF_8),
                    "IPv4" to "172.81.210.16".toByteArray(StandardCharsets.UTF_8)
                ),
                host = "172.81.210.16",
                port = 53601
            )
        )
    }

    @Test
    fun quickShareMdnsParsesBase64BluetoothMacTxtRecord() {
        val qsPeer = LanMdnsDiscovery.parseQuickShareService(
            instanceName = "I1Q4QUf8n14AAA",
            rawAttributes = mapOf(
                "b" to "RTQ6RTI6NkM6RTc6Mzk6NEU".toByteArray(StandardCharsets.UTF_8),
                "n" to "IjqfCMzimKIyjNQz9BA322oNQW5raXQncyBwaG9uZQ".toByteArray(StandardCharsets.UTF_8),
                "IPv4" to "192.168.100.18".toByteArray(StandardCharsets.UTF_8)
            ),
            host = "192.168.100.18",
            port = 53601
        )
        assertNotNull(qsPeer)
        assertEquals("Ankit's phone", qsPeer!!.name)
        assertEquals("E4:E2:6C:E7:39:4E", qsPeer.bluetoothMac)
    }

    @Test
    fun curlyApostropheNormalizesAndDedupsWithStraightApostrophe() {
        assertEquals(
            "amit's macbook pro",
            GlideDropNode.normalizeDeviceNameForInteropMatch("Amit\u2019s MacBook Pro")
        )
        assertEquals(
            "amit's macbook pro",
            GlideDropNode.normalizeDeviceNameForInteropMatch("Amit's MacBook Pro (macOS)")
        )
        assertEquals(
            "amit's macbook pro",
            GlideDropNode.normalizeDeviceNameForInteropMatch("Amit\u2018s\u00A0MacBook Pro")
        )

        val bleMac = GlideDropPeer(
            id = "ble-aa:bb:cc:dd:ee:01",
            name = "Amit's MacBook Pro (PSM 146)",
            host = "ble://AA:BB:CC:DD:EE:01",
            port = 146
        )
        val lsCurly = LocalSendPeer(
            host = "192.168.1.55",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Amit\u2019s MacBook Pro",
            deviceModel = "MacBook Pro",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "aa".repeat(32)
        )

        val merged = GlideDropNode.mergeInteropPeersIntoNativePeers(
            nativePeers = listOf(bleMac),
            lanRoutesByPeerId = emptyMap(),
            localSendPeers = listOf(lsCurly),
            quickSharePeers = emptyList()
        )
        assertEquals(1, merged.size)
        assertEquals(bleMac.id, merged[0].id)
        assertEquals(53317, merged[0].routes?.localSendPort)
        assertEquals("192.168.1.55", merged[0].routes?.lanHost)
    }

    @Test
    fun defaultBleMacBookProMergesWithMacLocalSendWhenLanRoutesEmpty() {
        val defaultBle = GlideDropPeer(
            id = "ble-aa:bb:cc:dd:ee:02",
            name = "MacBook Pro (PSM 146)",
            host = "ble://AA:BB:CC:DD:EE:02",
            port = 146
        )
        val lsMac = LocalSendPeer(
            host = "192.168.1.70",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Amit\u2019s MacBook Pro",
            deviceModel = "MacBook Pro",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "bb".repeat(32)
        )
        val lsOtherModel = LocalSendPeer(
            host = "192.168.1.71",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Amit's MacBook Air",
            deviceModel = "MacBook Air",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "cc".repeat(32)
        )
        val lsSecondMacBookPro = LocalSendPeer(
            host = "192.168.1.72",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Bob's MacBook Pro",
            deviceModel = "MacBook Pro",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "dd".repeat(32)
        )

        val merged = GlideDropNode.mergeInteropPeersIntoNativePeers(
            nativePeers = listOf(defaultBle),
            lanRoutesByPeerId = emptyMap(),
            localSendPeers = listOf(lsMac, lsOtherModel, lsSecondMacBookPro),
            quickSharePeers = emptyList()
        )

        assertEquals(3, merged.size)
        val mergedBle = merged.first { it.id == defaultBle.id }
        assertEquals(53317, mergedBle.routes?.localSendPort)
        assertEquals("192.168.1.70", mergedBle.routes?.lanHost)
        assertTrue(merged.any { it.id == "localsend-${"cc".repeat(32)}" })
        assertTrue(merged.any { it.id == "localsend-${"dd".repeat(32)}" })

        // Multiple default BLE Macs must NOT guess which Mac matches.
        val secondDefaultBle = defaultBle.copy(
            id = "ble-aa:bb:cc:dd:ee:03",
            name = "MacBook Pro (PSM 147)",
            host = "ble://AA:BB:CC:DD:EE:03",
            port = 147
        )
        val ambiguous = GlideDropNode.mergeInteropPeersIntoNativePeers(
            nativePeers = listOf(defaultBle, secondDefaultBle),
            lanRoutesByPeerId = emptyMap(),
            localSendPeers = listOf(lsMac),
            quickSharePeers = emptyList()
        )
        assertEquals(3, ambiguous.size)
        assertTrue(ambiguous.any { it.id == "localsend-${"bb".repeat(32)}" })
    }

    @Test
    fun singleMacLanRouteAttachesToAllMatchingBleAndPingPeers() {
        val blePeer = GlideDropPeer(
            id = "ble-aa:bb:cc:dd:ee:10",
            name = "MacBook Pro (PSM 146)",
            host = "ble://AA:BB:CC:DD:EE:10",
            port = 146
        )
        val pingPeer = GlideDropPeer(
            id = "ping-aa:bb:cc:dd:ee:10",
            name = "MacBook Air (PSM 146)",
            host = "ble://AA:BB:CC:DD:EE:10",
            port = 146
        )
        val macRoute = mapOf(
            "desktop-mac-only" to LanRouteMeta(
                id = "desktop-mac-only",
                name = "Amit's MacBook Pro (macOS)",
                platform = "macOS",
                fp = "ee".repeat(32),
                host = "192.168.1.88",
                port = 52388,
                discoveredVia = "mDNS",
                lastSeenMs = 1_000L
            )
        )
        val lsMac = LocalSendPeer(
            host = "192.168.1.88",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Amit\u2019s MacBook Pro",
            deviceModel = "MacBook Pro",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "ff".repeat(32)
        )
        val lsDifferentIpAir = LocalSendPeer(
            host = "192.168.1.99",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Bob's MacBook Air",
            deviceModel = "MacBook Air",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "11".repeat(32)
        )
        val merged = GlideDropNode.mergeInteropPeersIntoNativePeers(
            nativePeers = listOf(blePeer, pingPeer),
            lanRoutesByPeerId = macRoute,
            localSendPeers = listOf(lsMac, lsDifferentIpAir),
            quickSharePeers = emptyList()
        )
        // lsMac merged into blePeer via attached routeHost; lsDifferentIpAir must NOT merge
        // into pingPeer because pingPeer also received routeHost 192.168.1.88.
        assertEquals(3, merged.size)
        assertEquals(1, merged.count { it.routes?.localSendPort == 53317 && it.id == blePeer.id })
        assertTrue(merged.any { it.id == "localsend-${"11".repeat(32)}" })
    }

    @Test
    fun localSendDedupCollapsesSameFingerprintAcrossInterfacesAndPrefersHttps() {
        val fp = "1a".repeat(32)
        val httpEth = LocalSendPeer(
            host = "192.168.1.10",
            port = 53317,
            protocol = LocalSendProtocol.HTTP,
            alias = "LocalSend Device",
            deviceModel = "MacBook Pro",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = fp.uppercase()
        )
        val httpsWifi = LocalSendPeer(
            host = "192.168.1.20",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Amit\u2019s MacBook Pro",
            deviceModel = "MacBook Pro",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = fp
        )
        val sameAddrNoFp = LocalSendPeer(
            host = "192.168.1.10",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "LocalSend Device",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = ""
        )
        val otherDevice = LocalSendPeer(
            host = "192.168.1.30",
            port = 53317,
            protocol = LocalSendProtocol.HTTPS,
            alias = "Linux Box",
            deviceType = LocalSendDeviceType.DESKTOP,
            fingerprint = "2b".repeat(32)
        )

        val deduped = GlideDropNode.deduplicateLocalSendPeers(
            listOf(httpEth, sameAddrNoFp, httpsWifi, otherDevice)
        )
        assertEquals(2, deduped.size)
        val mac = deduped.first { it.fingerprint.equals(fp, ignoreCase = true) }
        assertEquals("192.168.1.20", mac.host)
        assertEquals(LocalSendProtocol.HTTPS, mac.protocol)
        assertEquals("Amit\u2019s MacBook Pro", mac.alias)
        assertTrue(deduped.any { it.host == "192.168.1.30" })
    }
}
