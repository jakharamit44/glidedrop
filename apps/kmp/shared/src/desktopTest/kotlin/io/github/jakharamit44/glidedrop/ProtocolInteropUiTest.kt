package io.github.jakharamit44.glidedrop

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ProtocolInteropUiTest {

    @Test
    fun rankProtocolAvailabilityHandlesInteropAndNativeProtocols() {
        val ranked = rankProtocolAvailability(
            listOf(
                ProtocolAvailability(TransferProtocol.QUICK_SHARE_LAN, ProtocolStatus.AVAILABLE),
                ProtocolAvailability(TransferProtocol.LOCALSEND_HTTPS, ProtocolStatus.AVAILABLE),
                ProtocolAvailability(TransferProtocol.BLE_L2CAP, ProtocolStatus.PROBING, recommended = true),
                ProtocolAvailability(
                    TransferProtocol.SAME_WIFI_LAN,
                    ProtocolStatus.UNAVAILABLE,
                    recommended = true,
                    unavailableReason = "Different Wi-Fi network"
                )
            )
        )

        assertEquals(
            listOf(
                TransferProtocol.LOCALSEND_HTTPS,
                TransferProtocol.QUICK_SHARE_LAN,
                TransferProtocol.BLE_L2CAP,
                TransferProtocol.SAME_WIFI_LAN
            ),
            ranked.map { it.protocol }
        )
        assertEquals(listOf(true, false, false, false), ranked.map { it.recommended })

        assertEquals(
            listOf(
                TransferProtocol.USB_CABLE,
                TransferProtocol.SAME_WIFI_LAN,
                TransferProtocol.WIFI_DIRECT_5GHZ,
                TransferProtocol.BLE_L2CAP
            ),
            defaultProbingAvailability(PeerProtocolFamily.GLIDEDROP).map { it.protocol }
        )
        assertEquals(
            listOf(TransferProtocol.LOCALSEND_HTTPS),
            defaultProbingAvailability(PeerProtocolFamily.LOCALSEND_V2).map { it.protocol }
        )
        assertEquals(
            listOf(TransferProtocol.QUICK_SHARE_LAN),
            defaultProbingAvailability(PeerProtocolFamily.QUICK_SHARE).map { it.protocol }
        )
    }

    @Test
    fun resolverHidesExternalInteropProtocolsForGlideDropPeers() = runTest {
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ -> true },
            clockMs = { 1_000L }
        )
        val result = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "gd-1",
                peerName = "MacBook Pro",
                protocolFamily = PeerProtocolFamily.GLIDEDROP,
                lanHost = "192.168.1.12",
                lanPort = 52388,
                onSameLanSubnet = true,
                localWifiConnected = true,
                p2pCapable = true,
                blePsm = 192,
                bleRssi = -55
            )
        )

        assertEquals(
            listOf(
                TransferProtocol.SAME_WIFI_LAN,
                TransferProtocol.WIFI_DIRECT_5GHZ,
                TransferProtocol.BLE_L2CAP,
                TransferProtocol.USB_CABLE
            ),
            result.map { it.protocol }
        )
        assertFalse(result.any { it.protocol == TransferProtocol.LOCALSEND_HTTPS })
        assertFalse(result.any { it.protocol == TransferProtocol.QUICK_SHARE_LAN })
    }

    @Test
    fun resolverHandlesLocalSendPeerAvailabilityAndFolderRestriction() = runTest {
        val probeCount = AtomicInteger(0)
        var probedPort = 0
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, port, _ ->
                probeCount.incrementAndGet()
                probedPort = port
                true
            },
            clockMs = { 2_000L }
        )

        val availableResult = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "ls-1",
                peerName = "Living Room Linux",
                protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
                lanHost = "192.168.1.55",
                lanPort = 52388,
                localSendPort = 53317,
                localSendHttps = true,
                localSendFingerprint = "abc123",
                onSameLanSubnet = true,
                localWifiConnected = true,
                payloadBytes = 1024L
            )
        )

        assertEquals(1, availableResult.size)
        val lsAvail = availableResult.single()
        assertEquals(TransferProtocol.LOCALSEND_HTTPS, lsAvail.protocol)
        assertEquals(ProtocolStatus.AVAILABLE, lsAvail.status)
        assertTrue(lsAvail.recommended)
        assertEquals(53317, probedPort)
        assertTrue(lsAvail.detail.contains("HTTPS"))
        assertTrue(lsAvail.detail.contains("192.168.1.55:53317"))
        assertNull(lsAvail.unavailableReason)

        val folderBlocked = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "ls-2",
                peerName = "Living Room Linux",
                protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
                lanHost = "192.168.1.55",
                localSendPort = 53317,
                onSameLanSubnet = true,
                localWifiConnected = true,
                hasFolderItem = true
            )
        ).single()

        assertEquals(ProtocolStatus.UNAVAILABLE, folderBlocked.status)
        assertFalse(folderBlocked.recommended)
        assertTrue(folderBlocked.unavailableReason.orEmpty().contains("folder", ignoreCase = true))
        assertEquals(1, probeCount.get())

        val offline = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "ls-3",
                peerName = "Living Room Linux",
                protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
                lanHost = "192.168.1.55",
                localSendPort = 53317,
                onSameLanSubnet = false,
                localWifiConnected = true
            )
        ).single()
        assertEquals("Different Wi-Fi network", offline.unavailableReason)
        assertEquals(1, probeCount.get())
    }

    @Test
    fun resolverHandlesQuickSharePeerWithPinHintAndFolderRestriction() = runTest {
        var probedPort = 0
        val resolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, port, _ ->
                probedPort = port
                true
            },
            clockMs = { 3_000L }
        )

        val availableResult = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "qs-1",
                peerName = "Pixel 9",
                protocolFamily = PeerProtocolFamily.QUICK_SHARE,
                lanHost = "192.168.1.77",
                quickSharePort = 53318,
                onSameLanSubnet = true,
                localWifiConnected = true,
                payloadBytes = 2048L
            )
        )

        assertEquals(1, availableResult.size)
        val qsAvail = availableResult.single()
        assertEquals(TransferProtocol.QUICK_SHARE_LAN, qsAvail.protocol)
        assertEquals(ProtocolStatus.AVAILABLE, qsAvail.status)
        assertTrue(qsAvail.recommended)
        assertEquals(53318, probedPort)
        assertTrue(qsAvail.detail.contains("PIN", ignoreCase = true))
        assertNull(qsAvail.unavailableReason)

        val folderBlocked = resolver.resolve(
            PeerRouteSnapshot(
                peerId = "qs-2",
                peerName = "Pixel 9",
                protocolFamily = PeerProtocolFamily.QUICK_SHARE,
                lanHost = "192.168.1.77",
                quickSharePort = 53318,
                onSameLanSubnet = true,
                localWifiConnected = true,
                hasFolderItem = true
            )
        ).single()

        assertEquals(ProtocolStatus.UNAVAILABLE, folderBlocked.status)
        assertFalse(folderBlocked.recommended)
        assertTrue(folderBlocked.unavailableReason.orEmpty().contains("folder", ignoreCase = true))

        val unreachableResolver = ProtocolAvailabilityResolver(
            tcpReachableProbe = { _, _, _ -> false },
            clockMs = { 3_000L }
        )
        val unreachable = unreachableResolver.resolve(
            PeerRouteSnapshot(
                peerId = "qs-3",
                peerName = "Pixel 9",
                protocolFamily = PeerProtocolFamily.QUICK_SHARE,
                lanHost = "192.168.1.77",
                quickSharePort = 53318,
                onSameLanSubnet = true,
                localWifiConnected = true
            )
        ).single()
        assertEquals(ProtocolStatus.UNAVAILABLE, unreachable.status)
        assertTrue(unreachable.unavailableReason.orEmpty().contains("unreachable", ignoreCase = true))
    }

    @Test
    fun peerBadgeLabelsAndDefaultsPreserveCompatibility() {
        val gdPeer = GlideDropPeer(id = "p1", name = "Mac", host = "192.168.1.2", port = 52388)
        val lsPeer = GlideDropPeer(
            id = "p2",
            name = "iPad",
            host = "192.168.1.3",
            port = 53317,
            protocolFamily = PeerProtocolFamily.LOCALSEND_V2
        )
        val qsPeer = GlideDropPeer(
            id = "p3",
            name = "Galaxy S24",
            host = "192.168.1.4",
            port = 53318,
            protocolFamily = PeerProtocolFamily.QUICK_SHARE
        )
        val customBadgePeer = qsPeer.copy(badgeLabel = "Quick Share · LAN")

        assertNull(peerProtocolBadgeLabel(gdPeer))
        assertEquals("LocalSend", peerProtocolBadgeLabel(lsPeer))
        assertEquals("Quick Share", peerProtocolBadgeLabel(qsPeer))
        assertEquals("Quick Share · LAN", peerProtocolBadgeLabel(customBadgePeer))
        assertFalse(qsPeer == customBadgePeer)
        assertFalse(lsPeer.httpUnencrypted)
        val httpPeer = lsPeer.copy(httpUnencrypted = true)
        assertTrue(httpPeer.httpUnencrypted)
        assertFalse(lsPeer == httpPeer)
    }

    @Test
    fun unencryptedLocalSendDetectionHandlesFlagRoutesAndTransport() {
        val httpsPeer = GlideDropPeer(
            id = "ls-https",
            name = "Pixel 9",
            host = "192.168.1.20",
            port = 53317,
            transport = "Same Wi-Fi • LocalSend HTTPS",
            protocolFamily = PeerProtocolFamily.LOCALSEND_V2,
            routes = PeerRouteSnapshot(
                peerId = "ls-https",
                peerName = "Pixel 9",
                localSendPort = 53317,
                localSendHttps = true,
                protocolFamily = PeerProtocolFamily.LOCALSEND_V2
            )
        )
        assertFalse(isUnencryptedLocalSendPeer(httpsPeer))

        val flagPeer = httpsPeer.copy(httpUnencrypted = true)
        assertTrue(isUnencryptedLocalSendPeer(flagPeer))

        val routeHttpPeer = httpsPeer.copy(
            transport = "Same Wi-Fi",
            routes = httpsPeer.routes?.copy(localSendHttps = false)
        )
        assertTrue(isUnencryptedLocalSendPeer(routeHttpPeer))

        val transportHttpPeer = httpsPeer.copy(
            transport = "Same Wi-Fi • LocalSend HTTP",
            routes = null
        )
        assertTrue(isUnencryptedLocalSendPeer(transportHttpPeer))
    }

    @Test
    fun incomingConsentCopyAndTransferPinDefaultsWorkCleanly() {
        val defaultAsk = SharedIncomingAsk(
            senderName = "MacBook Pro",
            summary = "photo.jpg",
            verificationCode = "123456",
            onRespond = { _, _ -> }
        )
        assertFalse(defaultAsk.isQuickShare)
        assertNull(defaultAsk.detailHint)
        assertTrue(incomingConsentBodyText(defaultAsk).contains("verified 5 GHz Wi-Fi Direct link"))

        val quickShareAsk = SharedIncomingAsk(
            senderName = "Galaxy S23",
            summary = "IMG_001.jpg",
            verificationCode = "4821",
            detailHint = "1 file · 2.4 MB",
            isQuickShare = true,
            onRespond = { _, _ -> }
        )
        val qsText = incomingConsentBodyText(quickShareAsk)
        assertFalse(qsText.contains("5 GHz Wi-Fi Direct"))
        assertTrue(qsText.contains("4-digit Quick Share PIN"))

        val hintedAsk = defaultAsk.copy(detailHint = "Verify TLS fingerprint before accepting")
        assertEquals("Verify TLS fingerprint before accepting", incomingConsentBodyText(hintedAsk))

        val defaultProgress = TransferProgress(
            label = "photo.jpg",
            percent = 40,
            doneBytes = 400L,
            totalBytes = 1000L
        )
        assertNull(defaultProgress.verificationCode)
        assertNull(defaultProgress.verificationHint)

        val quickShareProgress = defaultProgress.copy(
            verificationCode = "9173",
            verificationHint = "Match PIN on Galaxy S23"
        )
        assertEquals("9173", quickShareProgress.verificationCode)
        assertEquals("Match PIN on Galaxy S23", quickShareProgress.verificationHint)
    }

    @Test
    fun receivedItemTextContentAndCopyPayloadPreserveDefaults() {
        val urlItem = ReceivedItem(
            title = "Shared Link",
            pathOrUrl = "https://example.com/drop",
            isUrl = true
        )
        assertNull(urlItem.textContent)
        assertEquals("https://example.com/drop", receivedItemCopyPayload(urlItem))

        val textItem = ReceivedItem(
            title = "Note from Pixel",
            pathOrUrl = "",
            isUrl = false,
            textContent = "Meeting at 4pm"
        )
        assertEquals("Meeting at 4pm", receivedItemCopyPayload(textItem))

        val fileItem = ReceivedItem(
            title = "archive.zip",
            pathOrUrl = "/tmp/archive.zip",
            isUrl = false
        )
        assertEquals("archive.zip", receivedItemCopyPayload(fileItem))

        val samsung = "Samsung SM-S911B (Android)"
        assertTrue(middleTruncateShared(samsung, 22).length <= 22)
        assertTrue(middleTruncateShared(samsung, 20).length <= 20)
    }
}
