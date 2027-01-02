package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.nio.charset.StandardCharsets

class SecurityHardeningRegressionTest {

    @Test
    fun qrSampleSizeRejectsHugeDimensionsAndBoundsWithPowerOfTwo() {
        assertNull(computeQrSampleSize(0, 100))
        assertNull(computeQrSampleSize(100, -1))
        assertNull(computeQrSampleSize(16_385, 100))
        assertNull(computeQrSampleSize(100, 32_768))
        assertEquals(1, computeQrSampleSize(1_000, 1_000))
        assertEquals(1, computeQrSampleSize(1_400, 1_400))
        assertEquals(2, computeQrSampleSize(2_800, 2_000))
        assertEquals(4, computeQrSampleSize(4_000, 3_000))
        assertEquals(16, computeQrSampleSize(16_384, 16_384))
    }

    @Test
    fun quickShareUpgradeAddressAllowsOnlyPrivateOrNonMetadataLinkLocal() {
        assertTrue(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("192.168.1.42")))
        assertTrue(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("10.0.0.5")))
        assertTrue(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("172.16.10.2")))
        assertTrue(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("169.254.10.20")))

        assertFalse(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("0.0.0.0")))
        assertFalse(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("224.0.0.1")))
        assertFalse(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("169.254.169.254")))
        assertFalse(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(NearbyQuickShareController.isAllowedUpgradeAddress(InetAddress.getByName("1.1.1.1")))
    }

    @Test
    fun lanMdnsRejectsLinkLocalMetadataAndPublicTxtIpv4() {
        val localIps = setOf("127.0.0.1", "::1", "192.168.1.10")
        assertNull(
            LanMdnsDiscovery.selectUsableHostAddress(
                listOf(
                    InetAddress.getByName("169.254.169.254"),
                    InetAddress.getByName("169.254.5.6"),
                    InetAddress.getByName("fe80::1")
                ),
                localIps
            )
        )
        assertNull(
            LanMdnsDiscovery.resolveHostString(
                candidates = emptyList(),
                rawAttributes = mapOf("ipv4" to "8.8.8.8".toByteArray(StandardCharsets.UTF_8)),
                localAddresses = localIps
            )
        )
        assertNull(
            LanMdnsDiscovery.resolveHostString(
                candidates = emptyList(),
                rawAttributes = mapOf("ipv4" to "169.254.169.254".toByteArray(StandardCharsets.UTF_8)),
                localAddresses = localIps
            )
        )
        assertEquals(
            "192.168.1.55",
            LanMdnsDiscovery.resolveHostString(
                candidates = emptyList(),
                rawAttributes = mapOf("ipv4" to "192.168.1.55".toByteArray(StandardCharsets.UTF_8)),
                localAddresses = localIps
            )
        )
    }

    @Test
    fun uriSecurityBlocksDeviceProtectedDirAndDevPaths() {
        val forbidden = listOf("/proc", "/dev", "/data/user_de/0/io.github.jakharamit44.glidedrop")
        assertTrue(UriSecurity.isPathInsideAnyRoot("/dev/null", forbidden))
        assertTrue(UriSecurity.isPathInsideAnyRoot("/dev/random", forbidden))
        assertTrue(
            UriSecurity.isPathInsideAnyRoot(
                "/data/user_de/0/io.github.jakharamit44.glidedrop/shared_prefs/secret.xml",
                forbidden
            )
        )
        assertFalse(UriSecurity.isPathInsideAnyRoot("/storage/emulated/0/Download/GlideDrop/photo.jpg", forbidden))
    }

    @Test
    fun actionSendTextCapEnforcesOneMiBAndUtf8Boundary() {
        val short = "  hello world  "
        assertEquals("hello world", MainActivity.capSharedText(short))

        val hugeAscii = "a".repeat(MainActivity.MAX_SHARED_TEXT_BYTES + 4096)
        val cappedAscii = MainActivity.capSharedText(hugeAscii)
        assertEquals(MainActivity.MAX_SHARED_TEXT_BYTES, cappedAscii.toByteArray(Charsets.UTF_8).size)

        // 4-byte emoji near boundary must not split surrogate pair / UTF-8 sequence
        val emoji = "\uD83D\uDE80"
        val cappedUtf8 = MainActivity.capSharedText(emoji.repeat(20), maxBytes = 10)
        assertTrue(cappedUtf8.toByteArray(Charsets.UTF_8).size <= 10)
        assertEquals(emoji.repeat(2), cappedUtf8)
    }
}
