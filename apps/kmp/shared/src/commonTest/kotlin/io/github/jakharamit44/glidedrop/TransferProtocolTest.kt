package io.github.jakharamit44.glidedrop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TransferProtocolTest {

    @Test
    fun constantsAndEnumMetadataMatchWireContract() {
        assertEquals(52389, USB_LOOPBACK_MTLS_PORT)
        assertEquals(52390, USB_REVERSE_MTLS_PORT)
        assertEquals("_glidedrop._tcp.", GLIDEDROP_MDNS_SERVICE_TYPE)
        assertEquals(16L * 1024L * 1024L, BLE_MAX_PAYLOAD_BYTES)

        assertEquals("usb", TransferProtocol.USB_CABLE.wireId)
        assertEquals("lan", TransferProtocol.SAME_WIFI_LAN.wireId)
        assertEquals("p2p", TransferProtocol.WIFI_DIRECT_5GHZ.wireId)
        assertEquals("ble", TransferProtocol.BLE_L2CAP.wireId)
    }

    @Test
    fun rankProtocolAvailabilityOrdersAvailableThenProbingThenUnavailableAndMarksOnlyFirstAvailableRecommended() {
        val input = listOf(
            ProtocolAvailability(TransferProtocol.BLE_L2CAP, ProtocolStatus.AVAILABLE, recommended = true),
            ProtocolAvailability(TransferProtocol.WIFI_DIRECT_5GHZ, ProtocolStatus.UNAVAILABLE, recommended = true, unavailableReason = "Not supported"),
            ProtocolAvailability(TransferProtocol.SAME_WIFI_LAN, ProtocolStatus.PROBING, recommended = true),
            ProtocolAvailability(TransferProtocol.USB_CABLE, ProtocolStatus.AVAILABLE, recommended = false)
        )

        val ranked = rankProtocolAvailability(input)

        assertEquals(
            listOf(
                TransferProtocol.USB_CABLE,
                TransferProtocol.BLE_L2CAP,
                TransferProtocol.SAME_WIFI_LAN,
                TransferProtocol.WIFI_DIRECT_5GHZ
            ),
            ranked.map { it.protocol }
        )
        assertTrue(ranked[0].recommended)
        assertFalse(ranked[1].recommended)
        assertFalse(ranked[2].recommended)
        assertFalse(ranked[3].recommended)
    }

    @Test
    fun rankProtocolAvailabilityNeverMarksRecommendedWhenNoProtocolIsAvailable() {
        val input = listOf(
            ProtocolAvailability(TransferProtocol.USB_CABLE, ProtocolStatus.PROBING, recommended = true),
            ProtocolAvailability(TransferProtocol.SAME_WIFI_LAN, ProtocolStatus.UNAVAILABLE, recommended = true, unavailableReason = "Wi-Fi disconnected")
        )

        val ranked = rankProtocolAvailability(input)

        assertEquals(listOf(TransferProtocol.USB_CABLE, TransferProtocol.SAME_WIFI_LAN), ranked.map { it.protocol })
        assertTrue(ranked.none { it.recommended })
    }

    @Test
    fun rankProtocolAvailabilityFollowsStrictProtocolPriorityAmongAvailableOptions() {
        val input = listOf(
            ProtocolAvailability(TransferProtocol.BLE_L2CAP, ProtocolStatus.AVAILABLE),
            ProtocolAvailability(TransferProtocol.WIFI_DIRECT_5GHZ, ProtocolStatus.AVAILABLE),
            ProtocolAvailability(TransferProtocol.SAME_WIFI_LAN, ProtocolStatus.AVAILABLE),
            ProtocolAvailability(TransferProtocol.USB_CABLE, ProtocolStatus.AVAILABLE)
        )

        val ranked = rankProtocolAvailability(input)

        assertEquals(
            listOf(
                TransferProtocol.USB_CABLE,
                TransferProtocol.SAME_WIFI_LAN,
                TransferProtocol.WIFI_DIRECT_5GHZ,
                TransferProtocol.BLE_L2CAP
            ),
            ranked.map { it.protocol }
        )
        assertEquals(listOf(true, false, false, false), ranked.map { it.recommended })
    }

    @Test
    fun defaultProbingAvailabilityCoversAllFourProtocolsInPriorityOrder() {
        val probing = defaultProbingAvailability()

        assertEquals(
            listOf(
                TransferProtocol.USB_CABLE,
                TransferProtocol.SAME_WIFI_LAN,
                TransferProtocol.WIFI_DIRECT_5GHZ,
                TransferProtocol.BLE_L2CAP
            ),
            probing.map { it.protocol }
        )
        assertTrue(probing.all { it.status == ProtocolStatus.PROBING && !it.recommended })
        assertTrue(probing.all { it.speedBadge.isNotEmpty() })
        assertEquals(emptyList(), rankProtocolAvailability(emptyList()))
    }
}
