package io.github.jakharamit44.glidedrop

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowserShareEngineTest {

    @Test
    fun qrCodeMatrixEncodesWanUrlAndPreservesFinderPatterns() {
        val url = "https://jakharamit44.github.io/glidedrop/receive#r=${"a".repeat(32)}&k=${"b".repeat(43)}&w=wss%3A%2F%2Fglidedrop-relay.example.workers.dev"
        val m = QrCodeMatrix.encode(url)
        assertTrue(m.size >= 29)
        assertEquals(0, (m.size - 17) % 4)
        for ((r0, c0) in listOf(0 to 0, 0 to (m.size - 7), (m.size - 7) to 0)) {
            assertTrue(m.isDark(r0, c0))
            assertTrue(m.isDark(r0 + 6, c0 + 6))
            assertTrue(m.isDark(r0 + 3, c0 + 3))
        }
        assertTrue(m.isDark(m.size - 8, 8))
    }

    @Test
    fun relayUrlNormalizationRejectsUnsafeSchemes() {
        assertEquals(
            "wss://glidedrop-relay.ajak4405.workers.dev",
            BrowserShareEngine.normalizeRelayUrl(BrowserShareEngine.DEFAULT_RELAY_WORKER_URL)
        )
        assertEquals(
            "wss://glidedrop-relay.demo.workers.dev",
            BrowserShareEngine.normalizeRelayUrl("https://glidedrop-relay.demo.workers.dev/")
        )
        assertEquals(
            "ws://127.0.0.1:8787",
            BrowserShareEngine.normalizeRelayUrl("http://127.0.0.1:8787/")
        )
        assertNull(BrowserShareEngine.normalizeRelayUrl("http://example.com"))
        assertNull(BrowserShareEngine.normalizeRelayUrl("javascript:alert(1)"))
    }

    @Test
    fun localHttpsEnforcesQrHmacAuthAndServesRangeAndZipOverTls() {
        val engine = BrowserShareEngine()
        try {
            val payloadA = ByteArray(1024 * 64) { i -> ((i * 29) and 0xFF).toByte() }
            val payloadB = "hello-glidedrop-browser".toByteArray(StandardCharsets.UTF_8)
            val entries = listOf(
                GlideDropCodec.OutgoingEntry("sample.bin", payloadA.size.toLong(), openStream = { ByteArrayInputStream(payloadA) }),
                GlideDropCodec.OutgoingEntry("note.txt", payloadB.size.toLong(), openStream = { ByteArrayInputStream(payloadB) })
            )
            val snap = engine.start(
                entries = entries,
                senderName = "TestMac",
                lanHostProvider = { "127.0.0.1" },
                relayWorkerUrl = ""
            )
            assertTrue(snap.localUrl.startsWith("https://127.0.0.1:"))
            assertTrue(snap.localCertFingerprintHex.length == 64)
            val sanTestKs = GlideDropProtocolCore.generateSelfSignedEcKeyStore(
                commonName = "127.0.0.1",
                password = "test".toCharArray(),
                sanIp = "127.0.0.1"
            )
            val sanCert = sanTestKs.getCertificate("glidedrop") as java.security.cert.X509Certificate
            assertTrue(sanCert.subjectAlternativeNames?.any { it.getOrNull(0) == 7 && it.getOrNull(1) == "127.0.0.1" } == true)
            val sslCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(GlideDropProtocolCore.PinnedTlsTrustManager(snap.localCertFingerprintHex)), SecureRandom())
            }
            val baseHttpUrl = snap.localUrl.substringBefore('#')
            val keyB64 = snap.localUrl.substringAfter("#k=")
            val (_, authKey) = BrowserShareEngine.deriveSubkeys(Base64.getUrlDecoder().decode(keyB64))

            // 1. Unauthenticated file request must be rejected with 401
            val unauthConn = (URI(baseHttpUrl.replace("/s/", "/d/") + "/0").toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            assertEquals(401, unauthConn.responseCode)

            // 2. HTML gate gives nonce without exposing files, then HMAC proof unlocks session cookie
            val gateConn = (URI(baseHttpUrl).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            assertEquals(200, gateConn.responseCode)
            val html = gateConn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            val nonce = Regex("""nonce='([a-f0-9]+)'""").find(html)!!.groupValues[1]
            val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(
                BrowserShareEngine.hmacSha256(authKey, "lan|${snap.roomId}|$nonce")
            )

            val authConn = (URI(baseHttpUrl.replace("/s/", "/a/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write("""{"nonce":"$nonce","proof":"$proof"}""".toByteArray(StandardCharsets.UTF_8)) }
            }
            assertEquals(200, authConn.responseCode)
            val cookieHdr = authConn.getHeaderField("Set-Cookie").substringBefore(';')

            // 3. Replay of same nonce must fail with 401
            val replayConn = (URI(baseHttpUrl.replace("/s/", "/a/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                doOutput = true
                outputStream.use { it.write("""{"nonce":"$nonce","proof":"$proof"}""".toByteArray(StandardCharsets.UTF_8)) }
            }
            assertEquals(401, replayConn.responseCode)

            // 4. Range download over TLS with session cookie succeeds
            val rangeConn = (URI(baseHttpUrl.replace("/s/", "/d/") + "/0").toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                setRequestProperty("Cookie", cookieHdr)
                setRequestProperty("Range", "bytes=100-499")
            }
            assertEquals(206, rangeConn.responseCode)
            assertContentEquals(payloadA.copyOfRange(100, 500), rangeConn.inputStream.readBytes())

            // 5. Combined zip over TLS with session cookie
            val zipConn = (URI(baseHttpUrl.replace("/s/", "/d/") + "/all.zip").toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                setRequestProperty("Cookie", cookieHdr)
            }
            assertEquals(200, zipConn.responseCode)
            val unpacked = LinkedHashMap<String, ByteArray>()
            ZipInputStream(zipConn.inputStream).use { zis ->
                while (true) {
                    val ze = zis.nextEntry ?: break
                    unpacked[ze.name] = zis.readBytes()
                    zis.closeEntry()
                }
            }
            assertContentEquals(payloadA, unpacked["sample.bin"])
            assertContentEquals(payloadB, unpacked["note.txt"])
        } finally {
            engine.stop()
        }
    }

    @Test
    fun cloudflareRelayEnforcesHmacChallengeBeforeAesGcmStreaming() {
        val server = ServerSocket(0)
        val mockPort = server.localPort
        val receivedBytesOut = ByteArrayOutputStream()
        val doneLatch = CountDownLatch(1)
        val rawPayload = ByteArray(BrowserShareEngine.RELAY_CHUNK_BYTES + 123_456) { i ->
            ((i * 73 + 19) and 0xFF).toByte()
        }

        val engine = BrowserShareEngine()
        var wanUrlHolder = ""

        val mockThread = thread(isDaemon = true) {
            server.use { srv ->
                val sock = srv.accept()
                sock.use { s ->
                    s.soTimeout = 10_000
                    val inp = BufferedInputStream(s.inputStream, 65_536)
                    val out = s.outputStream
                    var wsKey = ""
                    while (true) {
                        val line = readAsciiLine(inp) ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) {
                            wsKey = line.substringAfter(':').trim()
                        }
                    }
                    val accept = Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-1")
                            .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII))
                    )
                    out.write(
                        ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n")
                            .toByteArray(StandardCharsets.US_ASCII)
                    )
                    out.flush()

                    // Unauthenticated receiver join + duplicate hello must reuse the same challenge nonce (no handshake race)
                    sendUnmaskedServerWsText(out, """{"type":"peer_joined","clientId":"rx-1"}""")
                    sendUnmaskedServerWsText(out, """{"type":"hello","from":"rx-1"}""")
                    sendUnmaskedServerWsText(out, """{"type":"hello","from":"rx-1"}""")
                    val (opChal, chalBytes) = readMaskedClientWsFrame(inp)
                    assertEquals(0x1, opChal)
                    val chalJson = String(chalBytes, StandardCharsets.UTF_8)
                    val nonce = Regex(""""nonce"\s*:\s*"([^"]+)"""").find(chalJson)!!.groupValues[1]
                    val (opChal2, chalBytes2) = readMaskedClientWsFrame(inp)
                    assertEquals(0x1, opChal2)
                    val nonce2 = Regex(""""nonce"\s*:\s*"([^"]+)"""").find(String(chalBytes2, StandardCharsets.UTF_8))!!.groupValues[1]
                    val (opChal3, chalBytes3) = readMaskedClientWsFrame(inp)
                    assertEquals(0x1, opChal3)
                    val nonce3 = Regex(""""nonce"\s*:\s*"([^"]+)"""").find(String(chalBytes3, StandardCharsets.UTF_8))!!.groupValues[1]
                    assertEquals(nonce, nonce2)
                    assertEquals(nonce, nonce3)

                    val roomId = Regex("r=([a-f0-9]+)").find(wanUrlHolder)!!.groupValues[1]
                    val keyB64 = Regex("k=([^&]+)").find(wanUrlHolder)!!.groupValues[1]
                    val (encKey, authKey) = BrowserShareEngine.deriveSubkeys(Base64.getUrlDecoder().decode(keyB64))
                    val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(
                        BrowserShareEngine.hmacSha256(authKey, "rx-proof|$roomId|$nonce")
                    )

                    // Send valid HMAC auth response
                    sendUnmaskedServerWsText(out, """{"type":"auth","from":"rx-1","nonce":"$nonce","proof":"$proof"}""")

                    val (opManifest, manifestBytes) = readMaskedClientWsFrame(inp)
                    assertEquals(0x1, opManifest)
                    val manifestJson = String(manifestBytes, StandardCharsets.UTF_8)
                    val ivB64 = Regex(""""iv"\s*:\s*"([^"]+)"""").find(manifestJson)!!.groupValues[1]
                    val dataB64 = Regex(""""data"\s*:\s*"([^"]+)"""").find(manifestJson)!!.groupValues[1]
                    val mc = Cipher.getInstance("AES/GCM/NoPadding")
                    mc.init(Cipher.DECRYPT_MODE, encKey, GCMParameterSpec(128, Base64.getUrlDecoder().decode(ivB64)))
                    mc.updateAAD("manifest:$roomId".toByteArray(StandardCharsets.UTF_8))
                    val decManifest = String(mc.doFinal(Base64.getUrlDecoder().decode(dataB64)), StandardCharsets.UTF_8)
                    assertTrue(decManifest.contains("video.bin"))
                    assertTrue(decManifest.contains("RelayMac"))

                    // Request both chunks
                    sendUnmaskedServerWsText(out, """{"type":"pull","from":"rx-1","fileIndex":0,"startChunk":0,"count":2}""")

                    val roomPrefix8 = roomId.chunked(2).take(8).map { it.toInt(16).toByte() }.toByteArray()
                    val chunk0 = readAndDecryptChunk(inp, encKey, roomPrefix8, expectedChunkIdx = 0, chunkCount = 2)
                    val chunk1 = readAndDecryptChunk(inp, encKey, roomPrefix8, expectedChunkIdx = 1, chunkCount = 2)
                    receivedBytesOut.write(chunk0)
                    receivedBytesOut.write(chunk1)
                    sendUnmaskedServerWsText(out, """{"type":"file_done","from":"rx-1","fileIndex":0}""")
                    doneLatch.countDown()
                }
            }
        }

        try {
            val snap = engine.start(
                entries = listOf(
                    GlideDropCodec.OutgoingEntry(
                        name = "video.bin",
                        size = rawPayload.size.toLong(),
                        openStream = { ByteArrayInputStream(rawPayload) }
                    )
                ),
                senderName = "RelayMac",
                lanHostProvider = { "127.0.0.1" },
                relayWorkerUrl = "http://127.0.0.1:$mockPort"
            )
            wanUrlHolder = snap.wanUrl
            assertNotNull(snap.wanUrl)
            assertTrue(snap.wanUrl.contains("#r="))
            assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
            assertContentEquals(rawPayload, receivedBytesOut.toByteArray())
        } finally {
            engine.stop()
            runCatching { server.close() }
            mockThread.join(2000)
        }
    }

    private fun readAndDecryptChunk(
        inp: InputStream,
        encKey: javax.crypto.spec.SecretKeySpec,
        roomPrefix8: ByteArray,
        expectedChunkIdx: Int,
        chunkCount: Int
    ): ByteArray {
        val (op, frame) = readMaskedClientWsFrame(inp)
        assertEquals(0x2, op)
        val bb = ByteBuffer.wrap(frame, 0, 8).order(ByteOrder.BIG_ENDIAN)
        assertEquals(0, bb.getInt())
        assertEquals(expectedChunkIdx, bb.getInt())
        val aad = BrowserShareEngine.buildChunkAad(roomPrefix8, 0, expectedChunkIdx, chunkCount)
        val iv = frame.copyOfRange(8, 20)
        val cipherBytes = frame.copyOfRange(20, frame.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encKey, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(cipherBytes)
    }

    private fun readAsciiLine(inp: InputStream): String? {
        val baos = ByteArrayOutputStream()
        while (true) {
            val b = inp.read()
            if (b < 0) return if (baos.size() == 0) null else baos.toString("US-ASCII")
            if (b == '\n'.code) {
                val raw = baos.toByteArray()
                val end = if (raw.isNotEmpty() && raw[raw.lastIndex] == '\r'.code.toByte()) raw.size - 1 else raw.size
                return String(raw, 0, end, StandardCharsets.US_ASCII)
            }
            baos.write(b)
        }
    }

    private fun sendUnmaskedServerWsText(out: java.io.OutputStream, text: String) {
        val b = text.toByteArray(StandardCharsets.UTF_8)
        out.write(0x81)
        if (b.size < 126) {
            out.write(b.size)
        } else {
            out.write(126)
            out.write((b.size ushr 8) and 0xFF)
            out.write(b.size and 0xFF)
        }
        out.write(b)
        out.flush()
    }

    private fun readMaskedClientWsFrame(inp: InputStream): Pair<Int, ByteArray> {
        val b0 = inp.read()
        val b1 = inp.read()
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var len = b1 and 0x7F
        if (len == 126) {
            len = (inp.read() shl 8) or inp.read()
        } else if (len == 127) {
            var l = 0L
            repeat(8) { l = (l shl 8) or inp.read().toLong() }
            len = l.toInt()
        }
        val mask = if (masked) ByteArray(4).also { readExact(inp, it) } else null
        val payload = ByteArray(len).also { readExact(inp, it) }
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor (mask[i and 3].toInt() and 0xFF)).toByte()
            }
        }
        return opcode to payload
    }

    private fun readExact(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) throw java.io.EOFException()
            off += n
        }
    }
}
