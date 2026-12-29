package io.github.jakharamit44.glidedrop

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class DesktopInteropIntegrationTest {

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            Thread.sleep(15)
        }
        return predicate()
    }

    private fun findLocalSubnetPeerIp(): String? {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList())
        for (ni in ifaces) {
            val up = runCatching { ni.isUp && !ni.isLoopback && !ni.isPointToPoint && !ni.isVirtual }.getOrDefault(false)
            if (!up) continue
            for (ifAddr in ni.interfaceAddresses) {
                val addr = ifAddr.address as? Inet4Address ?: continue
                val raw = addr.address
                val b0 = raw[0].toInt() and 0xFF
                val b1 = raw[1].toInt() and 0xFF
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) continue
                if (b0 == 0 || b0 == 127 || (b0 == 169 && b1 == 254) || b0 >= 224) continue
                val prefix = ifAddr.networkPrefixLength.toInt()
                if (prefix !in 8..30) continue
                val mask = (-1 shl (32 - prefix))
                val localInt = ((raw[0].toInt() and 0xFF) shl 24) or
                    ((raw[1].toInt() and 0xFF) shl 16) or
                    ((raw[2].toInt() and 0xFF) shl 8) or
                    (raw[3].toInt() and 0xFF)
                val networkInt = localInt and mask
                val broadcastInt = networkInt or mask.inv()
                val lastOctet = localInt and 0xFF
                val candidateLast = if (lastOctet in 2..250) lastOctet + 1 else 42
                val peerInt = if (prefix <= 24) {
                    (localInt and 0xFFFFFF00.toInt()) or candidateLast
                } else {
                    val next = localInt + 1
                    if (next < broadcastInt) next else localInt - 1
                }
                if ((peerInt and mask) != networkInt || peerInt == localInt || peerInt == broadcastInt) continue
                val peerBytes = byteArrayOf(
                    ((peerInt ushr 24) and 0xFF).toByte(),
                    ((peerInt ushr 16) and 0xFF).toByte(),
                    ((peerInt ushr 8) and 0xFF).toByte(),
                    (peerInt and 0xFF).toByte()
                )
                return InetAddress.getByAddress(peerBytes).hostAddress
            }
        }
        return null
    }

    @Test
    fun mdnsRawTxtPreservesBinaryQuickShareEndpointInfoAndMultiServiceDiscovery() {
        val tmpRoot = Files.createTempDirectory("gd-interop-mdns").toFile()
        val node = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "state"),
            downloadsDir = File(tmpRoot, "dl")
        )
        try {
            // Non-UTF-8 binary nonce bytes that UTF-8 string decoding would corrupt with U+FFFD
            val binaryNonce = byteArrayOf(
                0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0xC3.toByte(),
                0x28, 0xA0.toByte(), 0xA1.toByte(), 0xE2.toByte(),
                0x82.toByte(), 0xAC.toByte(), 0xF0.toByte(), 0x90.toByte(),
                0x80.toByte(), 0x01, 0x7F, 0x99.toByte()
            )
            val binaryEndpointInfo = QuickShareMdns.encodeEndpointInfo(
                deviceName = "Pixel 9 Pro",
                deviceType = QuickShareMdns.DeviceType.PHONE,
                nonce = binaryNonce,
                visible = true
            )
            val qsInstance = QuickShareMdns.encodeInstanceName("Qx7Z")
            val qsService = MdnsServiceInfo(
                instanceName = qsInstance,
                serviceType = QuickShareMdns.SERVICE_TYPE_LOCAL,
                hostName = "pixel-9.local.",
                addresses = listOf(InetAddress.getByName("192.168.1.88")),
                port = 53318,
                rawTxt = mapOf(
                    QuickShareMdns.TXT_KEY_ENDPOINT_INFO to binaryEndpointInfo,
                    "port" to "53318".toByteArray(StandardCharsets.UTF_8)
                ),
                ttlSeconds = 120
            )

            val lsFp = "ab".repeat(32)
            val lsInfo = LocalSendDeviceInfo(
                alias = "Studio Linux",
                deviceModel = "ThinkPad",
                deviceType = LocalSendDeviceType.DESKTOP,
                fingerprint = lsFp,
                port = 53317,
                protocol = LocalSendProtocol.HTTPS
            )
            val lsService = MdnsServiceInfo(
                instanceName = "Studio Linux",
                serviceType = LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL,
                hostName = "studio-linux.local.",
                addresses = listOf(InetAddress.getByName("192.168.1.66")),
                port = 53317,
                txt = LocalSendEngine.buildMdnsTxtAttributes(lsInfo),
                ttlSeconds = 120
            )

            val gdFp = "cd".repeat(32)
            val gdService = MdnsServiceInfo(
                instanceName = "gd-mac-01",
                serviceType = MdnsConstants.SERVICE_TYPE_LOCAL,
                hostName = "macbook.local.",
                addresses = listOf(InetAddress.getByName("192.168.1.44")),
                port = 52388,
                txt = MdnsServiceInfo.buildTxt("gd-mac-01", "MacBook Pro", "macOS", gdFp, 52388),
                ttlSeconds = 120
            )

            val multiMdns = MdnsDiscovery(
                serviceTypes = listOf(
                    MdnsConstants.SERVICE_TYPE_LOCAL,
                    LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL,
                    QuickShareMdns.SERVICE_TYPE_LOCAL
                )
            )
            multiMdns.processIncomingPacket(MdnsCodec.encodeAnnouncement(qsService), nowMs = 1_000L)
            multiMdns.processIncomingPacket(MdnsCodec.encodeAnnouncement(lsService), nowMs = 1_100L)
            multiMdns.processIncomingPacket(MdnsCodec.encodeAnnouncement(gdService), nowMs = 1_200L)

            val discovered = multiMdns.getDiscoveredServices(1_300L)
            assertEquals(3, discovered.size)

            val qsDiscovered = discovered.first { it.serviceType == QuickShareMdns.SERVICE_TYPE_LOCAL }
            assertArrayEquals(binaryEndpointInfo, qsDiscovered.rawTxt[QuickShareMdns.TXT_KEY_ENDPOINT_INFO])

            val decodedEndpoint = node.decodeQuickShareEndpointInfo(qsDiscovered)
            assertNotNull(decodedEndpoint)
            assertEquals("Pixel 9 Pro", decodedEndpoint!!.deviceName)
            assertEquals(QuickShareMdns.DeviceType.PHONE, decodedEndpoint.deviceType)
            assertTrue(decodedEndpoint.visible)
            assertArrayEquals(binaryNonce, decodedEndpoint.nonce)

            val lsDiscovered = discovered.first { it.serviceType == LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL }
            val parsedLsPeer = LocalSendEngine.parseMdnsTxtAttributes(lsDiscovered.txt, "192.168.1.66")
            assertNotNull(parsedLsPeer)
            assertEquals("Studio Linux", parsedLsPeer!!.alias)
            assertEquals(53317, parsedLsPeer.port)
            assertEquals(lsFp, parsedLsPeer.fingerprint)
        } finally {
            node.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun localSendAndQuickSharePeerSnapshotsAndRouteMapping() = runTest {
        val tmpRoot = Files.createTempDirectory("gd-interop-snapshots").toFile()
        val node = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "state"),
            downloadsDir = File(tmpRoot, "dl")
        )
        try {
            val lsFp = "ef".repeat(32)
            val lsPeer = node.registerDirectLocalSendPeer(
                LocalSendPeer(
                    host = "127.0.0.1",
                    port = 53317,
                    protocol = LocalSendProtocol.HTTPS,
                    alias = "iPad Air",
                    deviceModel = "iPad",
                    deviceType = LocalSendDeviceType.MOBILE,
                    fingerprint = lsFp
                )
            )
            assertEquals(PeerProtocolFamily.LOCALSEND_V2, lsPeer.protocolFamily)
            assertEquals("LocalSend", lsPeer.badgeLabel)
            assertEquals("LocalSend", peerProtocolBadgeLabel(lsPeer))
            val lsRoutes = lsPeer.routes
            assertNotNull(lsRoutes)
            assertEquals(PeerProtocolFamily.LOCALSEND_V2, lsRoutes!!.protocolFamily)
            assertEquals(53317, lsRoutes.localSendPort)
            assertTrue(lsRoutes.localSendHttps)
            assertEquals(lsFp, lsRoutes.localSendFingerprint)

            val qsPeer = node.registerDirectQuickSharePeer(
                id = "Ab12",
                name = "Galaxy S24",
                host = "127.0.0.1",
                port = 53318
            )
            assertEquals(PeerProtocolFamily.QUICK_SHARE, qsPeer.protocolFamily)
            assertEquals("Quick Share", qsPeer.badgeLabel)
            assertEquals("Quick Share", peerProtocolBadgeLabel(qsPeer))
            val qsRoutes = qsPeer.routes
            assertNotNull(qsRoutes)
            assertEquals(PeerProtocolFamily.QUICK_SHARE, qsRoutes!!.protocolFamily)
            assertEquals(53318, qsRoutes.quickSharePort)

            // Verify mDNS-based Quick Share discovery with binary TXT `n` when a local subnet exists
            val subnetPeerIp = findLocalSubnetPeerIp()
            if (subnetPeerIp != null) {
                val binaryN = QuickShareMdns.encodeEndpointInfo(
                    deviceName = "Pixel Tablet",
                    deviceType = QuickShareMdns.DeviceType.TABLET,
                    nonce = ByteArray(16) { (0x90 + it).toByte() },
                    visible = true
                )
                val qsSvc = MdnsServiceInfo(
                    instanceName = QuickShareMdns.encodeInstanceName("Tb99"),
                    serviceType = QuickShareMdns.SERVICE_TYPE_LOCAL,
                    hostName = "pixel-tablet.local.",
                    addresses = listOf(InetAddress.getByName(subnetPeerIp)),
                    port = 53318,
                    rawTxt = mapOf(QuickShareMdns.TXT_KEY_ENDPOINT_INFO to binaryN)
                )
                node.handleQuickShareMdnsServiceUp(qsSvc)
                val mdnsQsPeer = node.peers.value.firstOrNull { it.id == "quickshare-Tb99" }
                assertNotNull(mdnsQsPeer)
                assertEquals("Pixel Tablet", mdnsQsPeer!!.name)
                assertEquals(PeerProtocolFamily.QUICK_SHARE, mdnsQsPeer.protocolFamily)
                assertEquals("Quick Share", mdnsQsPeer.badgeLabel)
                assertEquals(53318, mdnsQsPeer.routes?.quickSharePort)
            }
        } finally {
            node.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun interopTogglesAndPinnedPeerPersistAcrossNodeRestarts() {
        val tmpRoot = Files.createTempDirectory("gd-interop-persist").toFile()
        val stateDir = File(tmpRoot, "state")
        val dlDir = File(tmpRoot, "dl")
        try {
            val node1 = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            assertTrue(node1.localSendInteropEnabled)
            assertTrue(node1.quickShareInteropEnabled)
            assertNull(node1.pinnedPeerId)

            node1.localSendInteropEnabled = false
            node1.quickShareInteropEnabled = false
            node1.pinnedPeerId = "quickshare-Ab12"
            node1.close()

            val node2 = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            assertFalse(node2.localSendInteropEnabled)
            assertFalse(node2.quickShareInteropEnabled)
            assertEquals("quickshare-Ab12", node2.pinnedPeerId)

            node2.localSendInteropEnabled = true
            node2.quickShareInteropEnabled = true
            node2.pinnedPeerId = null
            node2.close()

            val node3 = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            assertTrue(node3.localSendInteropEnabled)
            assertTrue(node3.quickShareInteropEnabled)
            assertNull(node3.pinnedPeerId)
            node3.close()
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun glassStylePersistsAndNormalizesAcrossNodeRestarts() {
        val tmpRoot = Files.createTempDirectory("gd-glass-style-persist").toFile()
        val stateDir = File(tmpRoot, "state")
        val dlDir = File(tmpRoot, "dl")
        try {
            val node1 = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            assertEquals("frosted", node1.glassStyle)
            node1.glassStyle = "  CRYSTAL "
            assertEquals("crystal", node1.glassStyle)
            assertEquals("crystal", node1.glassStyleFlow.value)
            node1.close()

            val node2 = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            assertEquals("crystal", node2.glassStyle)
            node2.glassStyle = "invalid"
            assertEquals("frosted", node2.glassStyle)
            node2.close()

            val node3 = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            assertEquals("frosted", node3.glassStyle)
            node3.close()
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun endToEndLocalSendAndQuickShareTransfersAndToggleLifecycle() {
        val tmpRoot = Files.createTempDirectory("gd-interop-e2e").toFile()
        val senderNode = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "sender-state"),
            downloadsDir = File(tmpRoot, "sender-dl")
        )
        val receiverNode = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "receiver-state"),
            downloadsDir = File(tmpRoot, "receiver-dl")
        )
        try {
            receiverNode.autoAccept = false
            receiverNode.start()
            senderNode.start()

            assertTrue("LocalSend port should be active", receiverNode.localSendPort > 0)
            assertTrue("Quick Share port should be active", receiverNode.quickSharePort > 0)

            // 1. LocalSend end-to-end file transfer via DesktopGlideDropNode
            val lsPayload = "LocalSend desktop integration payload".toByteArray(StandardCharsets.UTF_8)
            val lsFile = File(tmpRoot, "localsend_note.txt").apply { writeBytes(lsPayload) }
            senderNode.stageFiles(listOf(lsFile))
            assertTrue(awaitCondition { senderNode.stagedItems.value.size == 1 })

            val lsTarget = senderNode.registerDirectLocalSendPeer(
                LocalSendPeer(
                    host = "127.0.0.1",
                    port = receiverNode.localSendPort,
                    protocol = LocalSendProtocol.HTTPS,
                    alias = "Receiver Desktop",
                    fingerprint = ""
                )
            )
            val lsLatch = CountDownLatch(1)
            val lsOk = AtomicBoolean(false)
            senderNode.sendStagedAsync(lsTarget.id, TransferProtocol.LOCALSEND_HTTPS) { ok, _ ->
                lsOk.set(ok)
                lsLatch.countDown()
            }

            assertTrue("Expected incoming LocalSend ask", awaitCondition { receiverNode.incomingAsk.value != null })
            val lsAsk = receiverNode.incomingAsk.value!!
            assertNull(lsAsk.verificationCode)
            lsAsk.onRespond(true, false)

            assertTrue("Expected LocalSend send to complete", lsLatch.await(15, TimeUnit.SECONDS))
            assertTrue("Expected LocalSend send to succeed", lsOk.get())
            assertTrue(awaitCondition { receiverNode.receivedItems.value.any { it.title == "localsend_note.txt" } })
            assertArrayEquals(lsPayload, File(receiverNode.downloadsDir, "localsend_note.txt").readBytes())
            assertTrue(senderNode.stagedItems.value.isEmpty())

            // 2. Quick Share end-to-end file transfer with 4-digit verification code in SharedIncomingAsk
            val qsPayload = "Quick Share desktop integration payload".toByteArray(StandardCharsets.UTF_8)
            val qsFile = File(tmpRoot, "quickshare_clip.txt").apply { writeBytes(qsPayload) }
            senderNode.stageFiles(listOf(qsFile))
            assertTrue(awaitCondition { senderNode.stagedItems.value.size == 1 })

            val qsTarget = senderNode.registerDirectQuickSharePeer(
                id = "QsRx",
                name = "Receiver QuickShare",
                host = "127.0.0.1",
                port = receiverNode.quickSharePort
            )
            val qsLatch = CountDownLatch(1)
            val qsOk = AtomicBoolean(false)
            senderNode.sendStagedAsync(qsTarget.id, TransferProtocol.QUICK_SHARE_LAN) { ok, _ ->
                qsOk.set(ok)
                qsLatch.countDown()
            }

            assertTrue("Expected incoming Quick Share ask", awaitCondition { receiverNode.incomingAsk.value != null })
            val capturedPin = AtomicReference<String?>()
            val qsAsk = receiverNode.incomingAsk.value!!
            capturedPin.set(qsAsk.verificationCode)
            assertNotNull("Quick Share ask must show 4-digit verification code", capturedPin.get())
            assertEquals(4, capturedPin.get()!!.length)
            assertTrue(capturedPin.get()!!.all { it.isDigit() })
            qsAsk.onRespond(true, false)

            assertTrue("Expected Quick Share send to complete", qsLatch.await(15, TimeUnit.SECONDS))
            assertTrue("Expected Quick Share send to succeed", qsOk.get())
            assertTrue(awaitCondition { receiverNode.receivedItems.value.any { it.title == "quickshare_clip.txt" } })
            assertArrayEquals(qsPayload, File(receiverNode.downloadsDir, "quickshare_clip.txt").readBytes())

            // 3. Toggling interop switches off stops engines and removes interop peers
            senderNode.localSendInteropEnabled = false
            assertEquals(0, senderNode.localSendPort)
            assertFalse(senderNode.peers.value.any { it.protocolFamily == PeerProtocolFamily.LOCALSEND_V2 })

            senderNode.quickShareInteropEnabled = false
            assertEquals(0, senderNode.quickSharePort)
            assertFalse(senderNode.peers.value.any { it.protocolFamily == PeerProtocolFamily.QUICK_SHARE })
        } finally {
            senderNode.close()
            receiverNode.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun crossProtocolDedupHttpWarningAndIdStabilization() {
        val tmpRoot = Files.createTempDirectory("gd-interop-dedup").toFile()
        val node = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "state"),
            downloadsDir = File(tmpRoot, "dl")
        )
        try {
            val subnetIp = findLocalSubnetPeerIp() ?: return
            val ipParts = subnetIp.split('.').map { it.toInt() }
            val otherLast = if (ipParts[3] in 2..249) ipParts[3] + 1 else 43
            val otherSubnetIp = "${ipParts[0]}.${ipParts[1]}.${ipParts[2]}.$otherLast"

            // 1. Native GlideDrop peer on subnetIp + LocalSend + Quick Share on SAME IP -> single GLIDEDROP row
            val gdFp = "aa".repeat(32)
            val gdSvc = MdnsServiceInfo(
                instanceName = "gd-phone-01",
                serviceType = MdnsConstants.SERVICE_TYPE_LOCAL,
                hostName = "galaxy.local.",
                addresses = listOf(InetAddress.getByName(subnetIp)),
                port = 52388,
                txt = MdnsServiceInfo.buildTxt("gd-phone-01", "Galaxy S24", "Android", gdFp, 52388)
            )
            node.handleMdnsServiceUp(gdSvc)

            val lsFp = "bb".repeat(32)
            val lsSvcSameIp = MdnsServiceInfo(
                instanceName = "Galaxy S24",
                serviceType = LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL,
                hostName = "galaxy.local.",
                addresses = listOf(InetAddress.getByName(subnetIp)),
                port = 53317,
                txt = LocalSendEngine.buildMdnsTxtAttributes(
                    LocalSendDeviceInfo(
                        alias = "Galaxy S24",
                        deviceModel = "SM-S921B",
                        deviceType = LocalSendDeviceType.MOBILE,
                        fingerprint = lsFp,
                        port = 53317,
                        protocol = LocalSendProtocol.HTTPS
                    )
                )
            )
            node.handleLocalSendMdnsServiceUp(lsSvcSameIp)

            val qsSvcSameIp = MdnsServiceInfo(
                instanceName = QuickShareMdns.encodeInstanceName("Qs01"),
                serviceType = QuickShareMdns.SERVICE_TYPE_LOCAL,
                hostName = "galaxy.local.",
                addresses = listOf(InetAddress.getByName(subnetIp)),
                port = 53318,
                rawTxt = mapOf(
                    QuickShareMdns.TXT_KEY_ENDPOINT_INFO to QuickShareMdns.encodeEndpointInfo(
                        deviceName = "Galaxy S24",
                        deviceType = QuickShareMdns.DeviceType.PHONE,
                        visible = true
                    )
                )
            )
            node.handleQuickShareMdnsServiceUp(qsSvcSameIp)

            val peersAfterMerge = node.peers.value
            assertEquals(1, peersAfterMerge.size)
            val merged = peersAfterMerge.single()
            assertEquals("desktop-gd-phone-01", merged.id)
            assertEquals(PeerProtocolFamily.GLIDEDROP, merged.protocolFamily)
            assertNull(merged.badgeLabel)
            assertFalse(merged.httpUnencrypted)
            assertEquals(53317, merged.routes?.localSendPort)
            assertTrue(merged.routes?.localSendHttps == true)
            assertEquals(lsFp, merged.routes?.localSendFingerprint)
            assertEquals(53318, merged.routes?.quickSharePort)

            // 2. External LocalSend-only HTTP peer with SAME name at DIFFERENT IP must NOT merge and sets httpUnencrypted=true
            val lsHttpFp = "cc".repeat(32)
            val lsSvcOtherIp = MdnsServiceInfo(
                instanceName = "Galaxy S24 (2)",
                serviceType = LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL,
                hostName = "galaxy-other.local.",
                addresses = listOf(InetAddress.getByName(otherSubnetIp)),
                port = 53317,
                txt = LocalSendEngine.buildMdnsTxtAttributes(
                    LocalSendDeviceInfo(
                        alias = "Galaxy S24",
                        deviceModel = "SM-S921B",
                        deviceType = LocalSendDeviceType.MOBILE,
                        fingerprint = lsHttpFp,
                        port = 53317,
                        protocol = LocalSendProtocol.HTTP
                    )
                )
            )
            node.handleLocalSendMdnsServiceUp(lsSvcOtherIp)

            val peersWithExternal = node.peers.value
            assertEquals(2, peersWithExternal.size)
            val extHttp = peersWithExternal.firstOrNull { it.protocolFamily == PeerProtocolFamily.LOCALSEND_V2 }
            assertNotNull(extHttp)
            assertEquals("LocalSend", extHttp!!.badgeLabel)
            assertTrue("HTTP LocalSend-only peer must flag httpUnencrypted", extHttp.httpUnencrypted)
            val stabilizedId = extHttp.id
            assertEquals("localsend-${lsHttpFp.take(16)}", stabilizedId)

            // 3. Re-discovering external LocalSend peer with same fingerprint on a new IP keeps ID stable for pinnedPeerId
            node.pinnedPeerId = stabilizedId
            val otherLast2 = if (otherLast < 250) otherLast + 1 else 44
            val movedIp = "${ipParts[0]}.${ipParts[1]}.${ipParts[2]}.$otherLast2"
            node.handleLocalSendMdnsServiceUp(
                lsSvcOtherIp.copy(addresses = listOf(InetAddress.getByName(movedIp)))
            )
            val movedPeer = node.peers.value.firstOrNull { it.id == node.pinnedPeerId }
            assertNotNull("Pinned peer ID must survive IP change", movedPeer)
            assertEquals(movedIp, movedPeer!!.host)
        } finally {
            node.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun rule2NameFallbackDedupGuardsGenericNamesAndPlatformMismatches() {
        val tmpRoot = Files.createTempDirectory("gd-interop-rule2").toFile()
        val node = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "state"),
            downloadsDir = File(tmpRoot, "dl")
        )
        try {
            val subnetIp = findLocalSubnetPeerIp() ?: return
            val ipParts = subnetIp.split('.').map { it.toInt() }
            val ip2 = "${ipParts[0]}.${ipParts[1]}.${ipParts[2]}.${if (ipParts[3] < 248) ipParts[3] + 1 else 45}"
            val ip3 = "${ipParts[0]}.${ipParts[1]}.${ipParts[2]}.${if (ipParts[3] < 247) ipParts[3] + 2 else 46}"

            // 1. BLE-only native peer without LAN IPv4 merges matching non-generic Android Quick Share peer
            node.registerDirectPeer("ble-pixel-9", "Pixel 9 (Android) (PSM 129)", "ble://pixel-9", 129)
            node.handleQuickShareMdnsServiceUp(
                MdnsServiceInfo(
                    instanceName = QuickShareMdns.encodeInstanceName("Px99"),
                    serviceType = QuickShareMdns.SERVICE_TYPE_LOCAL,
                    hostName = "pixel9.local.",
                    addresses = listOf(InetAddress.getByName(subnetIp)),
                    port = 53318,
                    rawTxt = mapOf(
                        QuickShareMdns.TXT_KEY_ENDPOINT_INFO to QuickShareMdns.encodeEndpointInfo(
                            deviceName = "Pixel 9",
                            deviceType = QuickShareMdns.DeviceType.PHONE,
                            visible = true
                        )
                    )
                )
            )
            val bleMerged = node.peers.value.firstOrNull { it.id == "ble-pixel-9" }
            assertNotNull(bleMerged)
            assertEquals(53318, bleMerged!!.routes?.quickSharePort)
            assertFalse(node.peers.value.any { it.id == "quickshare-Px99" })

            // 2. Generic name must NOT merge
            node.registerDirectPeer("ble-generic", "Android Peer (Android)", "ble://generic", 130)
            node.handleQuickShareMdnsServiceUp(
                MdnsServiceInfo(
                    instanceName = QuickShareMdns.encodeInstanceName("Gen1"),
                    serviceType = QuickShareMdns.SERVICE_TYPE_LOCAL,
                    hostName = "gen.local.",
                    addresses = listOf(InetAddress.getByName(ip2)),
                    port = 53318,
                    rawTxt = mapOf(
                        QuickShareMdns.TXT_KEY_ENDPOINT_INFO to QuickShareMdns.encodeEndpointInfo(
                            deviceName = "Android Peer",
                            deviceType = QuickShareMdns.DeviceType.PHONE,
                            visible = true
                        )
                    )
                )
            )
            assertTrue(node.peers.value.any { it.id == "quickshare-Gen1" })

            // 3. Platform mismatch (Android native vs Windows LocalSend) must NOT merge
            node.registerDirectPeer("ble-mismatch", "Studio One (Android)", "ble://mismatch", 131)
            val winFp = "ee".repeat(32)
            node.handleLocalSendMdnsServiceUp(
                MdnsServiceInfo(
                    instanceName = "Studio One",
                    serviceType = LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL,
                    hostName = "studio-one.local.",
                    addresses = listOf(InetAddress.getByName(ip3)),
                    port = 53317,
                    txt = LocalSendEngine.buildMdnsTxtAttributes(
                        LocalSendDeviceInfo(
                            alias = "Studio One",
                            deviceModel = "Windows",
                            deviceType = LocalSendDeviceType.DESKTOP,
                            fingerprint = winFp,
                            port = 53317,
                            protocol = LocalSendProtocol.HTTPS
                        )
                    )
                )
            )
            assertTrue(node.peers.value.any { it.id == "localsend-${winFp.take(16)}" })
        } finally {
            node.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun selfEchoIsRejectedForLocalSendAndQuickShare() {
        val tmpRoot = Files.createTempDirectory("gd-interop-self-echo").toFile()
        val node = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "state"),
            downloadsDir = File(tmpRoot, "dl")
        )
        try {
            val localIpv4s = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress }
            val selfAddresses = (listOf(InetAddress.getByName("127.0.0.1")) + localIpv4s).distinct()

            val lsInfo = LocalSendDeviceInfo(
                alias = "External Alias",
                deviceModel = "Desktop",
                deviceType = LocalSendDeviceType.DESKTOP,
                fingerprint = "dd".repeat(32),
                port = 53317,
                protocol = LocalSendProtocol.HTTPS
            )

            val mdns = MdnsDiscovery(
                serviceTypes = listOf(
                    LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL,
                    QuickShareMdns.SERVICE_TYPE_LOCAL
                )
            )
            for ((idx, addr) in selfAddresses.withIndex()) {
                val lsSvc = MdnsServiceInfo(
                    instanceName = "SelfLS-$idx",
                    serviceType = LocalSendConstants.MDNS_SERVICE_TYPE_LOCAL,
                    hostName = "self-$idx.local.",
                    addresses = listOf(addr),
                    port = 53317,
                    txt = LocalSendEngine.buildMdnsTxtAttributes(lsInfo.copy(fingerprint = "%02x".format(idx + 1).repeat(32)))
                )
                mdns.processIncomingPacket(MdnsCodec.encodeAnnouncement(lsSvc), sourceAddress = addr, nowMs = 1_000L)
                node.handleLocalSendMdnsServiceUp(lsSvc)

                val qsSvc = MdnsServiceInfo(
                    instanceName = QuickShareMdns.encodeInstanceName("S00$idx".take(4)),
                    serviceType = QuickShareMdns.SERVICE_TYPE_LOCAL,
                    hostName = "self-qs-$idx.local.",
                    addresses = listOf(addr),
                    port = 53318,
                    rawTxt = mapOf(
                        QuickShareMdns.TXT_KEY_ENDPOINT_INFO to QuickShareMdns.encodeEndpointInfo(
                            deviceName = "Self QS $idx",
                            deviceType = QuickShareMdns.DeviceType.LAPTOP,
                            visible = true
                        )
                    )
                )
                mdns.processIncomingPacket(MdnsCodec.encodeAnnouncement(qsSvc), sourceAddress = addr, nowMs = 1_100L)
                node.handleQuickShareMdnsServiceUp(qsSvc)

                node.handleLocalSendMulticastPeer(
                    LocalSendPeer(
                        host = addr.hostAddress ?: "127.0.0.1",
                        port = 53317,
                        protocol = LocalSendProtocol.HTTPS,
                        alias = "Self Multicast $idx",
                        fingerprint = "%02x".format(idx + 10).repeat(32)
                    )
                )
            }

            assertTrue("MdnsDiscovery must filter self LocalSend/QuickShare IPs", mdns.getDiscoveredServices(1_200L).isEmpty())
            assertTrue("DesktopGlideDropNode must filter self-echo peers", node.peers.value.isEmpty())
            mdns.close()
        } finally {
            node.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun localSendPinEnforcementAndPromptRetryAndAutoRelayAndQuickShareUx() {
        val tmpRoot = Files.createTempDirectory("gd-interop-pin-relay").toFile()
        val stateRx = File(tmpRoot, "rx-state")
        val dlRx = File(tmpRoot, "rx-dl")
        val senderNode = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "tx-state"),
            downloadsDir = File(tmpRoot, "tx-dl")
        )
        val receiverNode = DesktopGlideDropNode(
            stateDir = stateRx,
            downloadsDir = dlRx
        )
        val relayTargetNode = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "relay-state"),
            downloadsDir = File(tmpRoot, "relay-dl")
        )
        try {
            receiverNode.autoAccept = true
            receiverNode.incomingLocalSendPin = "4829"
            receiverNode.start()
            senderNode.start()
            relayTargetNode.autoAccept = true
            relayTargetNode.start()

            // Verify incomingLocalSendPin persists across restarts
            val probeNode = DesktopGlideDropNode(stateDir = stateRx, downloadsDir = dlRx)
            assertEquals("4829", probeNode.incomingLocalSendPin)
            probeNode.close()

            val lsTarget = senderNode.registerDirectLocalSendPeer(
                LocalSendPeer(
                    host = "127.0.0.1",
                    port = receiverNode.localSendPort,
                    protocol = LocalSendProtocol.HTTPS,
                    alias = "PIN Receiver",
                    fingerprint = ""
                )
            )

            // 1. Dismissing PIN cancels transfer cleanly
            val file1 = File(tmpRoot, "pin_cancel.txt").apply { writeText("secret-1") }
            senderNode.stageFiles(listOf(file1))
            assertTrue(awaitCondition { senderNode.stagedItems.value.size == 1 })
            val cancelLatch = CountDownLatch(1)
            val cancelOk = AtomicBoolean(true)
            senderNode.sendStagedAsync(lsTarget.id, TransferProtocol.LOCALSEND_HTTPS) { ok, _ ->
                cancelOk.set(ok)
                cancelLatch.countDown()
            }
            assertTrue("Expected PIN prompt host", awaitCondition { senderNode.localSendPinRequiredHostFlow.value != null })
            senderNode.dismissLocalSendPin()
            assertTrue(cancelLatch.await(10, TimeUnit.SECONDS))
            assertFalse(cancelOk.get())
            assertEquals(1, senderNode.stagedItems.value.size)

            // 2. Submitting valid PIN retries cleanly and triggers auto-relay to pinned GlideDrop peer
            val relayPeer = receiverNode.registerDirectPeer(
                id = "desktop-relay-target",
                name = "Relay Target",
                host = "127.0.0.1",
                port = relayTargetNode.httpsPort,
                tlsFingerprint = relayTargetNode.tlsCertificateFingerprint
            )
            relayTargetNode.trustPeerFingerprint(receiverNode.tlsCertificateFingerprint)
            receiverNode.pinnedPeerId = relayPeer.id
            receiverNode.autoRelayToPinnedEnabled = true

            val relayLatch = CountDownLatch(1)
            val relayOk = AtomicBoolean(false)
            senderNode.sendStagedAsync(lsTarget.id, TransferProtocol.LOCALSEND_HTTPS) { ok, _ ->
                relayOk.set(ok)
                relayLatch.countDown()
            }
            assertTrue("Expected PIN prompt host on retry", awaitCondition { senderNode.localSendPinRequiredHostFlow.value != null })
            senderNode.submitLocalSendPin("4829")
            assertTrue(relayLatch.await(15, TimeUnit.SECONDS))
            assertTrue("Expected LocalSend send with PIN to succeed", relayOk.get())
            assertTrue(awaitCondition { relayTargetNode.receivedItems.value.any { it.title == "pin_cancel.txt" } })
            assertEquals("secret-1", File(relayTargetNode.downloadsDir, "pin_cancel.txt").readText())

            // 3. Quick Share surfaces outgoing PIN on TransferProgress and isQuickShare/detailHint + textContent on incoming text
            receiverNode.autoRelayToPinnedEnabled = false
            receiverNode.autoAccept = false
            val qsTarget = senderNode.registerDirectQuickSharePeer(
                id = "QsPin",
                name = "Receiver QS",
                host = "127.0.0.1",
                port = receiverNode.quickSharePort
            )
            senderNode.stageTextOrUrl("Hello from Quick Share clipboard!")
            assertTrue(awaitCondition { senderNode.stagedItems.value.size == 1 })
            val observedOutgoingPin = AtomicReference<String?>(null)
            val qsLatch = CountDownLatch(1)
            val qsOk = AtomicBoolean(false)
            senderNode.sendStagedAsync(qsTarget.id, TransferProtocol.QUICK_SHARE_LAN) { ok, _ ->
                qsOk.set(ok)
                qsLatch.countDown()
            }
            assertTrue(awaitCondition {
                val pin = senderNode.transferProgress.value?.verificationCode
                if (!pin.isNullOrBlank()) {
                    observedOutgoingPin.set(pin)
                    true
                } else {
                    false
                }
            })
            assertTrue("Expected incoming Quick Share ask", awaitCondition { receiverNode.incomingAsk.value != null })
            val qsAsk = receiverNode.incomingAsk.value!!
            assertTrue(qsAsk.isQuickShare)
            assertFalse(qsAsk.detailHint.isNullOrBlank())
            assertEquals(observedOutgoingPin.get(), qsAsk.verificationCode)
            qsAsk.onRespond(true, false)

            assertTrue(qsLatch.await(15, TimeUnit.SECONDS))
            assertTrue(qsOk.get())
            assertTrue(awaitCondition {
                receiverNode.receivedItems.value.any {
                    it.textContent == "Hello from Quick Share clipboard!"
                }
            })
        } finally {
            senderNode.close()
            receiverNode.close()
            relayTargetNode.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun cliHandoffSupportsHttpHttpsAndGlidedropUrlsAlongsideFiles() {
        val tmpRoot = Files.createTempDirectory("gd-interop-cli-urls").toFile()
        try {
            val doc = File(tmpRoot, "notes.txt").apply { writeText("hello") }
            val folder = File(tmpRoot, "MyFolder").apply { mkdirs() }
            val payload = DesktopLaunchHandoff.resolveLaunchStagePayload(
                arrayOf(
                    "--launch",
                    doc.absolutePath,
                    folder.absolutePath,
                    "https://example.com/share?id=1",
                    "http://192.168.1.5:8080/item",
                    "glidedrop://send/token-123",
                    "javascript:alert(1)",
                    "file:///etc/passwd"
                )
            )
            assertEquals(listOf(doc.canonicalFile, folder.canonicalFile), payload.files)
            assertEquals(
                listOf(
                    "https://example.com/share?id=1",
                    "http://192.168.1.5:8080/item",
                    "glidedrop://send/token-123"
                ),
                payload.urls
            )

            val ipcDir = File(tmpRoot, "ipc").apply { mkdirs() }
            val received = AtomicReference<DesktopLaunchHandoff.LaunchStagePayload?>()
            val latch = CountDownLatch(1)
            val server = DesktopLaunchHandoff.startPayloadServer(ipcDir) { incoming ->
                received.set(incoming)
                latch.countDown()
            }
            try {
                assertTrue(DesktopLaunchHandoff.tryForwardPayloadToRunningInstance(payload, ipcDir))
                assertTrue(latch.await(3, TimeUnit.SECONDS))
                assertEquals(payload, received.get())
            } finally {
                server?.close()
            }
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun nonRfc1918SameSubnetWifiAllowsOnSubnetPeersAndRejectsOffSubnet() {
        val tmpRoot = Files.createTempDirectory("gd-interop-nonrfc1918").toFile()
        val node = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "state"),
            downloadsDir = File(tmpRoot, "dl")
        )
        try {
            val campusWifi = InetAddress.getByName("172.81.96.16") as Inet4Address
            val linkLocal = InetAddress.getByName("169.254.12.3") as Inet4Address
            val sweepTargets = node.computeUnicastSweepTargets(
                listOf(
                    Triple(linkLocal, 16, "en0 wi-fi"),
                    Triple(campusWifi, 20, "en0 wi-fi")
                )
            )
            val sweepIps = sweepTargets.map { it.hostAddress }.toSet()
            assertEquals(253, sweepTargets.size)
            assertTrue(sweepIps.contains("172.81.96.1"))
            assertTrue(sweepIps.contains("172.81.96.254"))
            assertFalse(sweepIps.contains("172.81.96.16"))

            val mask20 = -1 shl (32 - 20)
            val rawCampus = campusWifi.address
            val campusInt = ((rawCampus[0].toInt() and 0xFF) shl 24) or
                ((rawCampus[1].toInt() and 0xFF) shl 16) or
                ((rawCampus[2].toInt() and 0xFF) shl 8) or
                (rawCampus[3].toInt() and 0xFF)
            val campusSubnets = listOf((campusInt and mask20) to mask20)

            assertTrue(node.isValidLanTransferIp("172.81.99.42", campusSubnets))
            assertTrue(
                node.isValidHttpsTransferTarget(
                    targetHost = "172.81.111.20",
                    isUsbMode = false,
                    hasActiveUsbLoopbackForward = false,
                    localSubnets = campusSubnets
                )
            )
            assertTrue(
                node.isValidHttpsTransferTarget(
                    targetHost = "::ffff:172.81.96.55",
                    isUsbMode = false,
                    hasActiveUsbLoopbackForward = false,
                    localSubnets = campusSubnets
                )
            )

            for (badTarget in listOf(
                "8.8.8.8",
                "172.32.0.1",
                "172.81.112.1",
                "169.254.169.254",
                "127.0.0.1",
                "0.1.2.3",
                "224.0.0.251"
            )) {
                assertFalse(
                    "Expected $badTarget to be rejected by isValidLanTransferIp",
                    node.isValidLanTransferIp(badTarget, campusSubnets)
                )
                assertFalse(
                    "Expected $badTarget to be rejected by isValidHttpsTransferTarget",
                    node.isValidHttpsTransferTarget(
                        targetHost = badTarget,
                        isUsbMode = false,
                        hasActiveUsbLoopbackForward = false,
                        localSubnets = campusSubnets
                    )
                )
            }
        } finally {
            node.close()
            tmpRoot.deleteRecursively()
        }
    }
}
