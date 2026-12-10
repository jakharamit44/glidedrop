package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

class MdnsDiscoveryTest {

    @Test
    fun browseQueryAndAnnouncementRoundTrip() {
        val queryBytes = MdnsCodec.encodeBrowseQuery(MdnsConstants.SERVICE_TYPE)
        val queryPkt = MdnsCodec.decodePacket(queryBytes)
        assertNotNull(queryPkt)
        assertFalse(queryPkt!!.isResponse)
        assertEquals(1, queryPkt.questions.size)
        assertEquals("_glidedrop._tcp.local.", queryPkt.questions[0].qname)
        assertEquals(MdnsConstants.TYPE_PTR, queryPkt.questions[0].qtype)

        val fp = "ab".repeat(32)
        val txt = MdnsServiceInfo.buildTxt(
            id = "win-svc-01",
            name = "Studio PC",
            platform = "Windows",
            fp = fp,
            port = 52441,
            ver = "3"
        )
        val info = MdnsServiceInfo(
            instanceName = "win-svc-01",
            serviceType = MdnsConstants.SERVICE_TYPE_LOCAL,
            hostName = "studio-pc.local.",
            addresses = listOf(
                InetAddress.getByName("192.168.1.55"),
                InetAddress.getByName("fe80::1")
            ),
            port = 52441,
            txt = txt,
            ttlSeconds = 120
        )

        val annBytes = MdnsCodec.encodeAnnouncement(info)
        val annPkt = MdnsCodec.decodePacket(annBytes)
        assertNotNull(annPkt)
        assertTrue(annPkt!!.isResponse)

        val extracted = MdnsCodec.extractServices(annPkt)
        assertEquals(1, extracted.size)
        val svc = extracted[0]
        assertEquals("win-svc-01", svc.instanceName)
        assertEquals("_glidedrop._tcp.local.", svc.serviceType)
        assertEquals("studio-pc.local.", svc.hostName)
        assertEquals(52441, svc.port)
        assertEquals("win-svc-01", svc.id)
        assertEquals("Studio PC", svc.name)
        assertEquals("Windows", svc.platform)
        assertEquals(fp, svc.fp)
        assertEquals(52441, svc.txtPort)
        assertEquals("3", svc.ver)
        assertEquals(2, svc.addresses.size)
    }

    @Test
    fun dnsNameCompressionPointersDecodeSafely() {
        // Build a synthetic packet containing:
        // offset 0:  "_glidedrop" "_tcp" "local" 0x00  (len=22: 1+10 + 1+4 + 1+5 + 1 = 23 bytes, offsets 0..22)
        // offset 23: "peer1" + pointer to offset 0 (0xC0, 0x00)
        // offset 31: "sub" + pointer to offset 23 (0xC0, 0x17)
        val out = ByteArrayOutputStream()
        MdnsCodec.encodeDnsName("_glidedrop._tcp.local.", out)
        val baseOffset = 0
        val peerOffset = out.size()
        out.write(5)
        out.write("peer1".toByteArray(StandardCharsets.UTF_8))
        out.write(0xC0)
        out.write(baseOffset)

        val subOffset = out.size()
        out.write(3)
        out.write("sub".toByteArray(StandardCharsets.UTF_8))
        out.write(0xC0)
        out.write(peerOffset)

        val buf = out.toByteArray()
        val d1 = MdnsCodec.decodeDnsName(buf, peerOffset)
        assertNotNull(d1)
        assertEquals("peer1._glidedrop._tcp.local.", d1!!.fqdn)
        assertEquals(subOffset, d1.nextOffset)

        val d2 = MdnsCodec.decodeDnsName(buf, subOffset)
        assertNotNull(d2)
        assertEquals("sub.peer1._glidedrop._tcp.local.", d2!!.fqdn)
        assertEquals(buf.size, d2.nextOffset)
    }

    @Test
    fun malformedPacketsAndPointerLoopsAreRejectedSafely() {
        // 1. Too short header
        assertNull(MdnsCodec.decodePacket(ByteArray(11)))

        // 2. Self-pointing compression pointer (offset 0 -> 0xC0 0x00)
        assertNull(MdnsCodec.decodeDnsName(byteArrayOf(0xC0.toByte(), 0x00), 0))

        // 3. Two-node cyclic pointer loop: offset 0 -> 2, offset 2 -> 0
        val cyclic = byteArrayOf(0xC0.toByte(), 0x02, 0xC0.toByte(), 0x00)
        assertNull(MdnsCodec.decodeDnsName(cyclic, 0))

        // 4. Out-of-bounds pointer
        val oobPtr = byteArrayOf(0xC0.toByte(), 0x50)
        assertNull(MdnsCodec.decodeDnsName(oobPtr, 0))

        // 5. Truncated pointer (single 0xC0 byte)
        assertNull(MdnsCodec.decodeDnsName(byteArrayOf(0xC0.toByte()), 0))

        // 6. Reserved label type (0x40 / 0x80)
        assertNull(MdnsCodec.decodeDnsName(byteArrayOf(0x41, 0x61, 0x00), 0))
        assertNull(MdnsCodec.decodeDnsName(byteArrayOf(0x81.toByte(), 0x61, 0x00), 0))

        // 7. Label length overflows buffer
        assertNull(MdnsCodec.decodeDnsName(byteArrayOf(10, 0x61, 0x62), 0))

        // 8. Chain exceeding MAX_POINTER_HOPS
        val chainOut = ByteArrayOutputStream()
        for (hop in 0..20) {
            val nextOff = (hop + 1) * 2
            chainOut.write(0xC0)
            chainOut.write(nextOff)
        }
        chainOut.write(0x00)
        assertNull(MdnsCodec.decodeDnsName(chainOut.toByteArray(), 0))

        // 9. Truncated TXT RDATA
        assertNull(MdnsCodec.decodeTxtRecord(byteArrayOf(10, 'i'.code.toByte(), '='.code.toByte())))

        // 10. Excessive record count header
        val bogusCount = ByteArray(12)
        bogusCount[4] = 0x01
        bogusCount[5] = 0x00 // qdCount = 256 > MAX_RECORDS_PER_PACKET
        assertNull(MdnsCodec.decodePacket(bogusCount))
    }

    @Test
    fun txtEncodingHandlesEmptySpecialCharsAndLongUtf8Values() {
        val empty = MdnsCodec.encodeTxtRecord(emptyMap())
        assertEquals(1, empty.size)
        assertEquals(0.toByte(), empty[0])
        assertEquals(emptyMap<String, String>(), MdnsCodec.decodeTxtRecord(empty))

        val longName = "É".repeat(200) // 400 UTF-8 bytes -> must clamp cleanly <= 255 entry bytes
        val txt = MdnsServiceInfo.buildTxt(
            id = "peer-utf8",
            name = "My\tMac\nBook",
            platform = "macOS",
            fp = "AA:BB:".repeat(10) + "CC".repeat(12),
            port = 51000
        ) + mapOf("long" to longName, "flag" to "")
        val encoded = MdnsCodec.encodeTxtRecord(txt)
        val decoded = MdnsCodec.decodeTxtRecord(encoded)
        assertNotNull(decoded)
        assertEquals("peer-utf8", decoded!!["id"])
        assertEquals("My Mac Book", decoded["name"])
        assertEquals("macOS", decoded["platform"])
        assertEquals("51000", decoded["port"])
        assertEquals("3", decoded["ver"])
        assertTrue((decoded["long"]?.toByteArray(StandardCharsets.UTF_8)?.size ?: 0) <= 250)
        assertEquals("", decoded["flag"])
    }

    @Test
    fun discoveryLifecycleFiltersSelfHandlesGoodbyeAndMultiPacketAssembly() {
        val discovered = CopyOnWriteArrayList<MdnsServiceInfo>()
        val updated = CopyOnWriteArrayList<MdnsServiceInfo>()
        val lost = CopyOnWriteArrayList<String>()

        val discovery = MdnsDiscovery(
            listener = object : MdnsDiscovery.Listener {
                override fun onServiceDiscovered(service: MdnsServiceInfo) {
                    discovered.add(service)
                }

                override fun onServiceUpdated(service: MdnsServiceInfo) {
                    updated.add(service)
                }

                override fun onServiceLost(instanceName: String, service: MdnsServiceInfo?) {
                    lost.add(instanceName)
                }
            }
        )

        val selfSvc = MdnsServiceInfo(
            instanceName = "self-mac-01",
            port = 52000,
            addresses = listOf(InetAddress.getByName("192.168.1.10")),
            txt = MdnsServiceInfo.buildTxt("self-mac-01", "Self Mac", "macOS", "11".repeat(32), 52000)
        )
        // Configure advertised service without requiring live multicast network if running offline
        discovery.updateAdvertisedService(selfSvc)

        // Inject self-echo packet -> must be filtered
        val selfPkt = MdnsCodec.encodeAnnouncement(selfSvc)
        val selfResult = discovery.processIncomingPacket(selfPkt, nowMs = 1_000L)
        assertTrue(selfResult.isEmpty())
        assertTrue(discovery.getDiscoveredServices(1_000L).isEmpty())

        // Inject remote peer packet
        val remoteSvc = MdnsServiceInfo(
            instanceName = "android-s24",
            hostName = "galaxy-s24.local.",
            addresses = listOf(InetAddress.getByName("192.168.1.42")),
            port = 53000,
            txt = MdnsServiceInfo.buildTxt("android-s24", "Galaxy S24", "Android", "22".repeat(32), 53000),
            ttlSeconds = 60
        )
        val remotePkt = MdnsCodec.encodeAnnouncement(remoteSvc)
        val res1 = discovery.processIncomingPacket(remotePkt, nowMs = 2_000L)
        assertEquals(1, res1.size)
        assertEquals(1, discovered.size)
        assertEquals("Galaxy S24", discovery.getDiscoveredServices(2_000L)[0].name)

        // Updated port triggers onServiceUpdated
        val remoteSvcUpdated = remoteSvc.copy(
            port = 53001,
            txt = MdnsServiceInfo.buildTxt("android-s24", "Galaxy S24", "Android", "22".repeat(32), 53001)
        )
        discovery.processIncomingPacket(MdnsCodec.encodeAnnouncement(remoteSvcUpdated), nowMs = 3_000L)
        assertEquals(1, updated.size)
        assertEquals(53001, discovery.getDiscoveredServices(3_000L)[0].port)

        // Goodbye packet (TTL=0) removes service and triggers onServiceLost
        val goodbyePkt = MdnsCodec.encodeAnnouncement(remoteSvcUpdated, ttlOverride = 0)
        discovery.processIncomingPacket(goodbyePkt, nowMs = 4_000L)
        assertTrue(discovery.getDiscoveredServices(4_000L).isEmpty())
        assertEquals(listOf("android-s24"), lost.toList())

        // TTL expiration test
        discovery.processIncomingPacket(remotePkt, nowMs = 10_000L)
        assertEquals(1, discovery.getDiscoveredServices(10_000L).size)
        assertTrue(discovery.getDiscoveredServices(75_000L).isEmpty())
        assertEquals(2, lost.size)
    }

    @Test
    fun multicastStartAndStopLifecycleIsCleanAndIdempotent() {
        val discovery = MdnsDiscovery()
        val selfSvc = MdnsServiceInfo(
            instanceName = "test-jvm-node",
            port = 54321,
            txt = MdnsServiceInfo.buildTxt("test-jvm-node", "Test JVM", "macOS", "33".repeat(32), 54321)
        )
        discovery.start(advertise = selfSvc, browse = true)
        assertTrue(discovery.isRunning())
        discovery.sendBrowseQuery()
        discovery.sendAnnouncementNow()
        discovery.stop()
        assertFalse(discovery.isRunning())
        // Idempotent second stop/close
        discovery.close()
        assertFalse(discovery.isRunning())
    }
}
