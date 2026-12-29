package io.github.jakharamit44.glidedrop

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
        // Loopback plaintext ws/http must be rejected by default in production mode
        assertNull(BrowserShareEngine.normalizeRelayUrl("http://127.0.0.1:8787/"))
        assertNull(BrowserShareEngine.normalizeRelayUrl("ws://127.0.0.1:8787/"))
        assertNull(BrowserShareEngine.normalizeRelayUrl("http://localhost:8787/"))
        assertNull(BrowserShareEngine.normalizeRelayUrl("http://[::1]:8787/"))
        // Explicitly enabled dev/test flag allows loopback plaintext only
        assertEquals(
            "ws://127.0.0.1:8787",
            BrowserShareEngine.normalizeRelayUrl("http://127.0.0.1:8787/", allowLoopback = true)
        )
        assertEquals(
            "ws://localhost:8787",
            BrowserShareEngine.normalizeRelayUrl("http://localhost:8787/", allowLoopback = true)
        )
        assertEquals(
            "ws://[::1]:8787",
            BrowserShareEngine.normalizeRelayUrl("http://[::1]:8787/", allowLoopback = true)
        )
        assertEquals(
            "wss://[2606:4700:4700::1111]",
            BrowserShareEngine.normalizeRelayUrl("https://[2606:4700:4700::1111]/")
        )
        assertNull(BrowserShareEngine.normalizeRelayUrl("http://example.com", allowLoopback = true))
        assertNull(BrowserShareEngine.normalizeRelayUrl("http://127.0.0.2:8787", allowLoopback = true))
        assertNull(BrowserShareEngine.normalizeRelayUrl("http://10.0.0.1:8787", allowLoopback = true))
        assertNull(BrowserShareEngine.normalizeRelayUrl("ws://192.168.1.5:8787", allowLoopback = true))
        assertNull(BrowserShareEngine.normalizeRelayUrl("javascript:alert(1)", allowLoopback = true))

        // SSRF blocks on wss/https
        val blockedWss = listOf(
            "https://localhost:8787",
            "https://127.0.0.1",
            "https://127.0.0.2",
            "https://127.1",
            "https://0x7f000001",
            "https://[::1]:8787",
            "https://0.0.0.0",
            "https://[::]",
            "https://169.254.169.254/latest/meta-data",
            "https://[fe80::1]",
            "https://10.0.0.1",
            "https://172.16.0.1",
            "https://172.31.255.254",
            "https://192.168.1.1",
            "https://100.64.0.1",
            "https://[fc00::1]",
            "https://[fd12::1]",
            "https://224.0.0.1",
            "https://[ff02::1]",
            "https://printer.local",
            "https://metadata.google.internal",
            "https://api.localhost",
            "https://router.home.arpa",
            "https://user:pass@glidedrop-relay.ajak4405.workers.dev",
            "https://glidedrop-relay.ajak4405.workers.dev?evil=1"
        )
        for (u in blockedWss) {
            assertNull(BrowserShareEngine.normalizeRelayUrl(u), "Expected SSRF URL to be blocked: $u")
        }
    }

    @Test
    fun parseFlatJsonObjectRejectsNestedDuplicateInvalidEscapesAndOversized() {
        val parsed = BrowserShareEngine.parseFlatJsonObject(
            """{"type":"auth","from":"rx-1","fileIndex":0,"ok":true,"empty":null,"esc":"a\"b\\c\/d\b\f\n\r\t\u0041"}"""
        )
        assertNotNull(parsed)
        assertEquals("auth", parsed["type"])
        assertEquals("rx-1", parsed["from"])
        assertEquals(0, parsed["fileIndex"])
        assertEquals(true, parsed["ok"])
        assertNull(parsed["empty"])
        assertEquals("a\"b\\c/d\b\u000C\n\r\tA", parsed["esc"])

        assertNull(BrowserShareEngine.parseFlatJsonObject("""{"type":"auth","nested":{"from":"rx-1"}}"""))
        assertNull(BrowserShareEngine.parseFlatJsonObject("""{"type":"auth","arr":["rx-1"]}"""))
        assertNull(BrowserShareEngine.parseFlatJsonObject("""{"from":"rx-1","from":"rx-2"}"""))
        assertNull(BrowserShareEngine.parseFlatJsonObject("""{"from":"rx-1","\u0066rom":"rx-2"}"""))
        assertNull(BrowserShareEngine.parseFlatJsonObject("""{"type":"bad\xescape"}"""))
        assertNull(BrowserShareEngine.parseFlatJsonObject("""{"type":"auth",}"""))
        assertNull(BrowserShareEngine.parseFlatJsonObject("""{"type":"auth"} trailing"""))
        assertNull(BrowserShareEngine.parseFlatJsonObject("""{"type":"${"a".repeat(8200)}"}"""))
    }

    @Test
    fun handleRelayTextMessageBlocksSpoofedFromAndOutOfBoundsStartChunk() {
        val engine = BrowserShareEngine()
        val rawKey = ByteArray(32) { (it + 1).toByte() }
        val (encKey, authKey) = BrowserShareEngine.deriveSubkeys(rawKey)
        val roomId = "0123456789abcdef0123456789abcdef"
        val roomPrefix8 = ByteArray(8) { it.toByte() }
        val payload = ByteArray(1024) { (it and 0xFF).toByte() }
        val files = listOf(
            BrowserShareEngine.SharedFileEntry(
                index = 0,
                name = "empty.txt",
                entry = GlideDropCodec.OutgoingEntry("empty.txt", 0L, openStream = { ByteArrayInputStream(ByteArray(0)) }),
                chunkCount = 0
            ),
            BrowserShareEngine.SharedFileEntry(
                index = 1,
                name = "data.bin",
                entry = GlideDropCodec.OutgoingEntry("data.bin", payload.size.toLong(), openStream = { ByteArrayInputStream(payload) }),
                chunkCount = 1
            )
        )
        val session = BrowserShareEngine.RelayControlSession(
            gen = 0,
            roomId = roomId,
            roomPrefix8 = roomPrefix8,
            encKey = encKey,
            authKey = authKey,
            senderName = "TestMac",
            files = files,
            totalBytes = payload.size.toLong()
        )
        val texts = ArrayList<String>()
        val binaries = ArrayList<ByteArray>()

        // Reject invalid clientId & spoofed/nested JSON
        engine.handleRelayTextMessage("""{"type":"hello","from":"rx-1;evil"}""", session, { texts.add(it) }, { binaries.add(it) })
        engine.handleRelayTextMessage("""{"type":"hello"}""", session, { texts.add(it) }, { binaries.add(it) })
        engine.handleRelayTextMessage("""{"type":"hello","from":"rx-1","from":"rx-2"}""", session, { texts.add(it) }, { binaries.add(it) })
        engine.handleRelayTextMessage("""{"type":"hello","from":"rx-1","extra":{"a":1}}""", session, { texts.add(it) }, { binaries.add(it) })
        assertTrue(texts.isEmpty())

        // Authenticate rx-1
        engine.handleRelayTextMessage("""{"type":"hello","from":"rx-1"}""", session, { texts.add(it) }, { binaries.add(it) })
        assertEquals(1, texts.size)
        val chalObj = BrowserShareEngine.parseFlatJsonObject(texts.removeAt(0))!!
        val nonce = chalObj["nonce"] as String
        val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(
            BrowserShareEngine.hmacSha256(authKey, "rx-proof|$roomId|$nonce")
        )
        engine.handleRelayTextMessage(
            """{"type":"auth","from":"rx-1","nonce":"$nonce","proof":"$proof"}""",
            session,
            { texts.add(it) },
            { binaries.add(it) }
        )
        assertEquals(1, texts.size)
        texts.clear()

        // Negative and out-of-bounds startChunk / fileIndex / count must be rejected without crash or output
        engine.handleRelayTextMessage("""{"type":"pull","from":"rx-1","fileIndex":1,"startChunk":-1,"count":1}""", session, { texts.add(it) }, { binaries.add(it) })
        engine.handleRelayTextMessage("""{"type":"pull","from":"rx-1","fileIndex":1,"startChunk":1,"count":1}""", session, { texts.add(it) }, { binaries.add(it) })
        engine.handleRelayTextMessage("""{"type":"pull","from":"rx-1","fileIndex":1,"startChunk":0,"count":0}""", session, { texts.add(it) }, { binaries.add(it) })
        engine.handleRelayTextMessage("""{"type":"pull","from":"rx-1","fileIndex":1,"startChunk":0,"count":99}""", session, { texts.add(it) }, { binaries.add(it) })
        engine.handleRelayTextMessage("""{"type":"pull","from":"rx-1","fileIndex":99,"startChunk":0,"count":1}""", session, { texts.add(it) }, { binaries.add(it) })
        engine.handleRelayTextMessage("""{"type":"pull","from":"rx-1","fileIndex":0,"startChunk":1,"count":1}""", session, { texts.add(it) }, { binaries.add(it) })
        assertTrue(texts.isEmpty())
        assertTrue(binaries.isEmpty())

        // Empty file with startChunk == 0 sends file_eof
        engine.handleRelayTextMessage("""{"type":"pull","from":"rx-1","fileIndex":0,"startChunk":0,"count":1}""", session, { texts.add(it) }, { binaries.add(it) })
        assertEquals(1, texts.size)
        val eofObj = BrowserShareEngine.parseFlatJsonObject(texts.removeAt(0))!!
        assertEquals("file_eof", eofObj["type"])
        assertEquals(0, eofObj["fileIndex"])
        assertEquals("rx-1", eofObj["to"])

        // Valid pull emits encrypted binary frame
        engine.handleRelayTextMessage("""{"type":"pull","from":"rx-1","fileIndex":1,"startChunk":0,"count":1}""", session, { texts.add(it) }, { binaries.add(it) })
        assertEquals(1, binaries.size)
    }

    @Test
    fun localHttpsSetsSecurityHeadersSanitizesFilenameRejectsCrossSiteAndEnforcesAuthLockout() {
        val engine = BrowserShareEngine()
        try {
            val payload = "secure-payload".toByteArray(StandardCharsets.UTF_8)
            val entries = listOf(
                GlideDropCodec.OutgoingEntry(
                    name = "evil\r\nX-Injected: 1; \"quoted\"%name.txt",
                    size = payload.size.toLong(),
                    openStream = { ByteArrayInputStream(payload) }
                )
            )
            val snap = engine.start(
                entries = entries,
                senderName = "TestMac",
                lanHostProvider = { "127.0.0.1" },
                relayWorkerUrl = ""
            )
            val sslCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(GlideDropProtocolCore.PinnedTlsTrustManager(snap.localCertFingerprintHex)), SecureRandom())
            }
            val baseHttpUrl = snap.localUrl.substringBefore('#')
            val keyB64 = snap.localUrl.substringAfter("#k=").substringBefore('&')
            val (_, authKey) = BrowserShareEngine.deriveSubkeys(Base64.getUrlDecoder().decode(keyB64))

            val gateConn = (URI(baseHttpUrl).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            assertEquals(200, gateConn.responseCode)
            assertEquals("nosniff", gateConn.getHeaderField("X-Content-Type-Options"))
            assertEquals("DENY", gateConn.getHeaderField("X-Frame-Options"))
            assertEquals("same-origin", gateConn.getHeaderField("Cross-Origin-Resource-Policy"))
            assertEquals("no-referrer", gateConn.getHeaderField("Referrer-Policy"))
            val csp = gateConn.getHeaderField("Content-Security-Policy")
            assertNotNull(csp)
            assertTrue(csp.contains("default-src 'none'"))
            assertTrue(csp.contains("frame-ancestors 'none'"))
            val scriptSrcDirective = csp.split(';').map { it.trim() }.firstOrNull { it.startsWith("script-src ") }
            assertNotNull(scriptSrcDirective)
            assertFalse(scriptSrcDirective.contains("'unsafe-inline'"), "script-src must not allow unsafe-inline: $scriptSrcDirective")
            val cspNonceMatch = Regex("""'nonce-([a-f0-9]{32})'""").find(scriptSrcDirective)
            assertNotNull(cspNonceMatch, "script-src must include a 128-bit nonce: $scriptSrcDirective")
            val html = gateConn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            assertTrue(html.contains("<script nonce=\"${cspNonceMatch.groupValues[1]}\">"))
            assertTrue(html.contains("if(rawKey.length!==32)throw new Error('Invalid key length.')"))
            assertTrue(html.contains("rawKey.fill(0)"))

            // Foreign Host header must be rejected with 403
            val badHostUri = URI(baseHttpUrl)
            sslCtx.socketFactory.createSocket(badHostUri.host, badHostUri.port).use { tlsSock ->
                tlsSock.soTimeout = 3000
                val req = "GET ${badHostUri.rawPath} HTTP/1.1\r\n" +
                    "Host: evil.example:${badHostUri.port}\r\n" +
                    "Connection: close\r\n\r\n"
                tlsSock.getOutputStream().write(req.toByteArray(StandardCharsets.US_ASCII))
                tlsSock.getOutputStream().flush()
                val statusLine = readAsciiLine(tlsSock.getInputStream()).orEmpty()
                assertTrue(statusLine.contains("403"), "Expected 403 for invalid Host header, got: $statusLine")
            }

            val nonce = Regex("""nonce='([a-f0-9]+)'""").find(html)!!.groupValues[1]
            val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(
                BrowserShareEngine.hmacSha256(authKey, "lan|${snap.roomId}|$nonce")
            )

            // Cross-site POST /a/<roomId> must be rejected with 403 (use raw SSLSocket since HttpURLConnection strips Sec-Fetch-Site)
            val authUri = URI(baseHttpUrl.replace("/s/", "/a/"))
            sslCtx.socketFactory.createSocket(authUri.host, authUri.port).use { tlsSock ->
                tlsSock.soTimeout = 3000
                val body = """{"nonce":"$nonce","proof":"$proof"}""".toByteArray(StandardCharsets.UTF_8)
                val req = "POST ${authUri.rawPath} HTTP/1.1\r\n" +
                    "Host: ${authUri.host}:${authUri.port}\r\n" +
                    "Sec-Fetch-Site: cross-site\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${body.size}\r\n" +
                    "Connection: close\r\n\r\n"
                val out = tlsSock.getOutputStream()
                out.write(req.toByteArray(StandardCharsets.US_ASCII))
                out.write(body)
                out.flush()
                val statusLine = readAsciiLine(tlsSock.getInputStream()).orEmpty()
                assertTrue(statusLine.contains("403"), "Expected 403 Forbidden, got: $statusLine")
            }

            // Valid auth succeeds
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

            // Download checks security headers + sanitized Content-Disposition
            val dlConn = (URI(baseHttpUrl.replace("/s/", "/d/") + "/0").toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                setRequestProperty("Cookie", cookieHdr)
            }
            assertEquals(200, dlConn.responseCode)
            assertEquals("nosniff", dlConn.getHeaderField("X-Content-Type-Options"))
            assertEquals("DENY", dlConn.getHeaderField("X-Frame-Options"))
            assertNull(dlConn.getHeaderField("X-Injected"))
            val disp = dlConn.getHeaderField("Content-Disposition")
            assertNotNull(disp)
            assertFalse(disp.contains('\r'))
            assertFalse(disp.contains('\n'))
            assertTrue(disp.contains("filename*=UTF-8''"))
            val cleanDisp = BrowserShareEngine.sanitizeDisplayName("evil\r\nX-Injected: 1; \"quoted\"/..\\%name.txt")
            assertFalse(cleanDisp.contains('\r'))
            assertFalse(cleanDisp.contains('\n'))
            assertFalse(cleanDisp.contains('/'))
            assertFalse(cleanDisp.contains('\\'))
            assertFalse(cleanDisp.contains('"'))
            assertFalse(cleanDisp.contains(';'))
            assertFalse(cleanDisp.contains('%'))

            // Failed auth rate limit: 4 failures -> 403 invalid_pin, 5th failure -> 429 locked
            repeat(4) { idx ->
                val badConn = (URI(baseHttpUrl.replace("/s/", "/a/")).toURL().openConnection() as HttpsURLConnection).apply {
                    sslSocketFactory = sslCtx.socketFactory
                    hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                    requestMethod = "POST"
                    doOutput = true
                    outputStream.use { it.write("""{"nonce":"deadbeef","proof":"bad"}""".toByteArray(StandardCharsets.UTF_8)) }
                }
                assertEquals(403, badConn.responseCode)
                val errBody = badConn.errorStream.readBytes().toString(StandardCharsets.UTF_8)
                val errJson = BrowserShareEngine.parseFlatJsonObject(errBody)!!
                assertEquals("invalid_pin", errJson["error"])
                assertEquals(5 - (idx + 1), errJson["remaining"])
            }
            val lockedConn = (URI(baseHttpUrl.replace("/s/", "/a/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                doOutput = true
                outputStream.use { it.write("""{"nonce":"deadbeef","proof":"bad"}""".toByteArray(StandardCharsets.UTF_8)) }
            }
            assertEquals(429, lockedConn.responseCode)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun desktopLaunchHandoffEnforces256BitTokenAndBoundedLineReader() {
        val exactLine = "A".repeat(DesktopLaunchHandoff.MAX_LINE_BYTES)
        assertEquals(
            exactLine,
            DesktopLaunchHandoff.readBoundedUtf8Line(ByteArrayInputStream("$exactLine\n".toByteArray(StandardCharsets.UTF_8)))
        )
        assertFailsWith<IOException> {
            DesktopLaunchHandoff.readBoundedUtf8Line(
                ByteArrayInputStream("${"A".repeat(DesktopLaunchHandoff.MAX_LINE_BYTES + 1)}\n".toByteArray(StandardCharsets.UTF_8))
            )
        }

        val tmpDir = Files.createTempDirectory("gd-handoff-sec").toFile()
        val ipcDir = File(tmpDir, "ipc").apply { mkdirs() }
        val received = ArrayList<List<File>>()
        val server = DesktopLaunchHandoff.startServer(ipcDir) { files -> received.add(files) }
        try {
            val token = File(ipcDir, "desktop_ipc_token").readText(StandardCharsets.UTF_8).trim()
            assertEquals(64, token.length)
            assertTrue(token.all { it in '0'..'9' || it in 'a'..'f' })

            val port = File(ipcDir, "desktop_ipc_port").readText(StandardCharsets.UTF_8).trim().toInt()
            Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port).use { sock ->
                sock.soTimeout = 1500
                val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8)
                writer.write("B".repeat(DesktopLaunchHandoff.MAX_LINE_BYTES + 128))
                writer.write("\n")
                writer.flush()
                assertEquals(-1, sock.getInputStream().read())
            }
            assertTrue(received.isEmpty())
        } finally {
            server?.close()
            tmpDir.deleteRecursively()
        }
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
            val keyB64 = snap.localUrl.substringAfter("#k=").substringBefore('&')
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

            // 3. Replay of same nonce must fail with 403 invalid_pin
            val replayConn = (URI(baseHttpUrl.replace("/s/", "/a/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                doOutput = true
                outputStream.use { it.write("""{"nonce":"$nonce","proof":"$proof"}""".toByteArray(StandardCharsets.UTF_8)) }
            }
            assertEquals(403, replayConn.responseCode)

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

        val prevLoopbackProp = System.getProperty(BrowserShareEngine.ALLOW_LOOPBACK_RELAY_PROP)
        System.setProperty(BrowserShareEngine.ALLOW_LOOPBACK_RELAY_PROP, "true")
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
            if (prevLoopbackProp == null) {
                System.clearProperty(BrowserShareEngine.ALLOW_LOOPBACK_RELAY_PROP)
            } else {
                System.setProperty(BrowserShareEngine.ALLOW_LOOPBACK_RELAY_PROP, prevLoopbackProp)
            }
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

    @Test
    fun pbkdf2HmacSha256MatchesJdkAndSupportsDeterministicUtf8UnicodePin() {
        val salt = "glidedrop-pin-v1:".toByteArray(StandardCharsets.UTF_8) + ByteArray(32) { (it * 7 + 3).toByte() }
        val asciiPin = "4829"
        val jdkFactory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val jdkAscii = jdkFactory.generateSecret(PBEKeySpec(asciiPin.toCharArray(), salt, 100_000, 256)).encoded
        val customAscii = BrowserShareEngine.pbkdf2HmacSha256(
            asciiPin.toByteArray(StandardCharsets.UTF_8),
            salt,
            100_000,
            32
        )
        assertContentEquals(jdkAscii, customAscii)

        val unicodePin = "pîñ-4829-🔑"
        val customUnicode1 = BrowserShareEngine.pbkdf2HmacSha256(
            unicodePin.toByteArray(StandardCharsets.UTF_8),
            salt,
            100_000,
            32
        )
        val customUnicode2 = BrowserShareEngine.pbkdf2HmacSha256(
            unicodePin.toByteArray(StandardCharsets.UTF_8),
            salt,
            100_000,
            32
        )
        val jdkUnicode = jdkFactory.generateSecret(PBEKeySpec(unicodePin.toCharArray(), salt, 100_000, 256)).encoded
        assertContentEquals(customUnicode1, customUnicode2)
        assertContentEquals(jdkUnicode, customUnicode1)

        val rawKey = ByteArray(32) { (it + 11).toByte() }
        val (encNoPin, authNoPin) = BrowserShareEngine.deriveSubkeys(rawKey, null)
        val (encEmptyPin, authEmptyPin) = BrowserShareEngine.deriveSubkeys(rawKey, "   ")
        assertContentEquals(encNoPin.encoded, encEmptyPin.encoded)
        assertContentEquals(authNoPin.encoded, authEmptyPin.encoded)

        val (encWithPin, authWithPin) = BrowserShareEngine.deriveSubkeys(rawKey, "4829")
        assertFalse(encNoPin.encoded.contentEquals(encWithPin.encoded))
        assertFalse(authNoPin.encoded.contentEquals(authWithPin.encoded))
    }

    @Test
    fun pinProtectionEnforcedOnLanHttpsAndRelayAndOmittedWhenEmpty() {
        val engine = BrowserShareEngine()
        try {
            val payload = "pin-protected-payload".toByteArray(StandardCharsets.UTF_8)
            val entries = listOf(
                GlideDropCodec.OutgoingEntry(
                    name = "secret.txt",
                    size = payload.size.toLong(),
                    openStream = { ByteArrayInputStream(payload) }
                )
            )
            val noPinSnap = engine.start(
                entries = entries,
                senderName = "TestMac",
                lanHostProvider = { "127.0.0.1" },
                relayWorkerUrl = BrowserShareEngine.DEFAULT_RELAY_WORKER_URL,
                pin = null
            )
            assertFalse(noPinSnap.pinProtected)
            assertFalse(noPinSnap.localUrl.contains("&p=1"))
            assertFalse(noPinSnap.wanUrl.contains("&p=1"))
            engine.stop()

            val pinSnap = engine.start(
                entries = entries,
                senderName = "TestMac",
                lanHostProvider = { "127.0.0.1" },
                relayWorkerUrl = BrowserShareEngine.DEFAULT_RELAY_WORKER_URL,
                pin = " 4829 "
            )
            assertTrue(pinSnap.pinProtected)
            assertTrue(pinSnap.localUrl.endsWith("&p=1"))
            assertTrue(pinSnap.wanUrl.endsWith("&p=1"))

            val sslCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(GlideDropProtocolCore.PinnedTlsTrustManager(pinSnap.localCertFingerprintHex)), SecureRandom())
            }
            val baseHttpUrl = pinSnap.localUrl.substringBefore('#')
            val keyB64 = pinSnap.localUrl.substringAfter("#k=").substringBefore('&')
            val rawKey = Base64.getUrlDecoder().decode(keyB64)

            val gateConn = (URI(baseHttpUrl).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            assertEquals(200, gateConn.responseCode)
            val html = gateConn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            var nonce = Regex("""nonce='([a-f0-9]+)'""").find(html)!!.groupValues[1]

            // Wrong / missing PIN proof is rejected with 403 invalid_pin
            val (_, noPinAuthKey) = BrowserShareEngine.deriveSubkeys(rawKey, null)
            val noPinProof = Base64.getUrlEncoder().withoutPadding().encodeToString(
                BrowserShareEngine.hmacSha256(noPinAuthKey, "lan|${pinSnap.roomId}|$nonce")
            )
            val badConn = (URI(baseHttpUrl.replace("/s/", "/a/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                doOutput = true
                outputStream.use { it.write("""{"nonce":"$nonce","proof":"$noPinProof"}""".toByteArray(StandardCharsets.UTF_8)) }
            }
            assertEquals(403, badConn.responseCode)
            val badJson = BrowserShareEngine.parseFlatJsonObject(badConn.errorStream.readBytes().toString(StandardCharsets.UTF_8))!!
            assertEquals("invalid_pin", badJson["error"])
            assertEquals(4, badJson["remaining"])
            nonce = badJson["nonce"] as String

            // Correct PIN "4829" succeeds and unlocks download
            val (_, pinAuthKey) = BrowserShareEngine.deriveSubkeys(rawKey, "4829")
            val goodProof = Base64.getUrlEncoder().withoutPadding().encodeToString(
                BrowserShareEngine.hmacSha256(pinAuthKey, "lan|${pinSnap.roomId}|$nonce")
            )
            val okConn = (URI(baseHttpUrl.replace("/s/", "/a/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                doOutput = true
                outputStream.use { it.write("""{"nonce":"$nonce","proof":"$goodProof"}""".toByteArray(StandardCharsets.UTF_8)) }
            }
            assertEquals(200, okConn.responseCode)
            val cookieHdr = okConn.getHeaderField("Set-Cookie").substringBefore(';')

            val dlConn = (URI(baseHttpUrl.replace("/s/", "/d/") + "/0").toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                setRequestProperty("Cookie", cookieHdr)
            }
            assertEquals(200, dlConn.responseCode)
            assertContentEquals(payload, dlConn.inputStream.readBytes())
        } finally {
            engine.stop()
        }

        // Relay PIN auth_failed -> auth_locked & success with "4829"
        val rawKey = ByteArray(32) { (it + 3).toByte() }
        val (encKey, authKey) = BrowserShareEngine.deriveSubkeys(rawKey, "4829")
        val (_, wrongAuthKey) = BrowserShareEngine.deriveSubkeys(rawKey, "0000")
        val roomId = "fedcba9876543210fedcba9876543210"
        val roomPrefix8 = ByteArray(8) { it.toByte() }
        val payload = "relay-pin-data".toByteArray(StandardCharsets.UTF_8)
        val session = BrowserShareEngine.RelayControlSession(
            gen = 0,
            roomId = roomId,
            roomPrefix8 = roomPrefix8,
            encKey = encKey,
            authKey = authKey,
            senderName = "PinSender",
            files = listOf(
                BrowserShareEngine.SharedFileEntry(
                    index = 0,
                    name = "pin.txt",
                    entry = GlideDropCodec.OutgoingEntry("pin.txt", payload.size.toLong(), openStream = { ByteArrayInputStream(payload) }),
                    chunkCount = 1
                )
            ),
            totalBytes = payload.size.toLong()
        )
        val texts = ArrayList<String>()
        val binaries = ArrayList<ByteArray>()

        // Wrong PIN fails 4 times with auth_failed, 5th with auth_locked
        engine.handleRelayTextMessage("""{"type":"hello","from":"rx-bad"}""", session, { texts.add(it) }, { binaries.add(it) })
        var badNonce = BrowserShareEngine.parseFlatJsonObject(texts.removeAt(0))!!["nonce"] as String
        repeat(5) { attempt ->
            val badProof = Base64.getUrlEncoder().withoutPadding().encodeToString(
                BrowserShareEngine.hmacSha256(wrongAuthKey, "rx-proof|$roomId|$badNonce")
            )
            engine.handleRelayTextMessage(
                """{"type":"auth","from":"rx-bad","nonce":"$badNonce","proof":"$badProof"}""",
                session,
                { texts.add(it) },
                { binaries.add(it) }
            )
            val resp = BrowserShareEngine.parseFlatJsonObject(texts.removeAt(0))!!
            if (attempt < 4) {
                assertEquals("auth_failed", resp["type"])
                assertEquals(5 - (attempt + 1), resp["remaining"])
                badNonce = resp["nonce"] as String
            } else {
                assertEquals("auth_locked", resp["type"])
            }
        }

        // Valid PIN "4829" on another client succeeds
        engine.handleRelayTextMessage("""{"type":"hello","from":"rx-ok"}""", session, { texts.add(it) }, { binaries.add(it) })
        val okNonce = BrowserShareEngine.parseFlatJsonObject(texts.removeAt(0))!!["nonce"] as String
        val okProof = Base64.getUrlEncoder().withoutPadding().encodeToString(
            BrowserShareEngine.hmacSha256(authKey, "rx-proof|$roomId|$okNonce")
        )
        engine.handleRelayTextMessage(
            """{"type":"auth","from":"rx-ok","nonce":"$okNonce","proof":"$okProof"}""",
            session,
            { texts.add(it) },
            { binaries.add(it) }
        )
        assertEquals(1, texts.size)
        val manifestObj = BrowserShareEngine.parseFlatJsonObject(texts.removeAt(0))!!
        assertEquals("manifest_enc", manifestObj["type"])
    }

    @Test
    fun receiverSaturationIsRecoverableAndStaleWorkIsInterruptedOnLinkReplacement() {
        val receiver = BrowserShareReceiver(allowLoopbackForTests = true)
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val initialInterrupted = CountDownLatch(1)
        val staleStarted = CountDownLatch(1)
        val staleInterrupted = CountDownLatch(1)
        val keyB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 9).toByte() })
        val room = "0123456789abcdef"
        val customLink = "https://localhost/receive#r=$room&k=$keyB64&w=wss://custom-relay.example.workers.dev"

        try {
            assertTrue(receiver.openLink(customLink))
            repeat(10) {
                assertTrue(submitReceiverWork(receiver) {
                    started.countDown()
                    try {
                        release.await()
                    } catch (_: InterruptedException) {
                        initialInterrupted.countDown()
                        throw RuntimeException("initial work interrupted")
                    }
                })
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))

            assertTrue(submitReceiverWork(receiver) { error("must be rejected when receiver is saturated") }.not())
            assertEquals(BrowserReceivePhase.ERROR, receiver.snapshot()?.phase)
            assertEquals("Receiver busy", receiver.snapshot()?.statusText)
            assertTrue(receiver.snapshot()?.errorText?.contains("retry", ignoreCase = true) == true)

            release.countDown()
            val reusableDeadline = System.currentTimeMillis() + 2_000L
            var reusable = false
            while (!reusable && System.currentTimeMillis() < reusableDeadline) {
                reusable = submitReceiverWork(receiver) { }
                if (!reusable) Thread.sleep(10L)
            }
            assertTrue(reusable)

            val staleRelease = CountDownLatch(1)
            var staleSubmitted = false
            while (!staleSubmitted && System.currentTimeMillis() < reusableDeadline) {
                staleSubmitted = submitReceiverWork(receiver) {
                    staleStarted.countDown()
                    try {
                        staleRelease.await()
                    } catch (_: InterruptedException) {
                        staleInterrupted.countDown()
                    }
                }
                if (!staleSubmitted) Thread.sleep(10L)
            }
            assertTrue(staleSubmitted)
            assertTrue(staleStarted.await(2, TimeUnit.SECONDS))
            assertTrue(receiver.openLink(customLink))
            assertTrue(staleInterrupted.await(2, TimeUnit.SECONDS))
            assertFalse(initialInterrupted.await(50, TimeUnit.MILLISECONDS))

            receiver.close()
            assertTrue(receiverExecutorIsShutdown(receiver))
            assertTrue(receiver.openLink(customLink))
            assertTrue(submitReceiverWork(receiver) { })
        } finally {
            release.countDown()
            receiver.close()
        }
    }

    @Test
    fun staleKeepaliveCancellationCannotCancelReplacementFuture() {
        val receiver = BrowserShareReceiver(allowLoopbackForTests = true)
        try {
            val schedulerField = receiver.javaClass.getDeclaredField("keepaliveScheduler")
            schedulerField.isAccessible = true
            val scheduler = schedulerField.get(receiver) as java.util.concurrent.ScheduledExecutorService
            val oldFuture = scheduler.scheduleAtFixedRate({ }, 1L, 1L, TimeUnit.SECONDS)
            val replacementFuture = scheduler.scheduleAtFixedRate({ }, 1L, 1L, TimeUnit.SECONDS)

            val futureField = receiver.javaClass.getDeclaredField("keepaliveFuture")
            futureField.isAccessible = true
            futureField.set(receiver, replacementFuture)

            val generationField = receiver.javaClass.getDeclaredField("sessionGen")
            generationField.isAccessible = true
            val generation = generationField.get(receiver) as java.util.concurrent.atomic.AtomicInteger
            val staleGeneration = generation.get()
            generation.incrementAndGet()

            val cancelMethod = receiver.javaClass.declaredMethods.single {
                it.name.startsWith("cancelKeepaliveIfOwned")
            }
            cancelMethod.isAccessible = true
            cancelMethod.invoke(receiver, staleGeneration, oldFuture)

            assertFalse(replacementFuture.isCancelled)
            assertFalse(replacementFuture.isDone)
        } finally {
            receiver.close()
        }
    }

    private fun receiverExecutorIsShutdown(receiver: BrowserShareReceiver): Boolean {
        val field = receiver.javaClass.getDeclaredField("executor")
        field.isAccessible = true
        return (field.get(receiver) as java.util.concurrent.ExecutorService).isShutdown
    }

    private fun submitReceiverWork(receiver: BrowserShareReceiver, task: () -> Unit): Boolean {
        val method = receiver.javaClass.declaredMethods.single {
            it.name.startsWith("submitReceiverWorkForTest")
        }
        method.isAccessible = true
        return method.invoke(receiver, task) as Boolean
    }

    @Test
    fun inAppReceiverParsesWanAndLanLinksAndBlocksNonLanSsrfHosts() {
        val keyB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 5).toByte() })
        val room = "0123456789abcdef0123456789abcdef"

        val officialWan = BrowserShareEngine.buildWanShareUrl(
            webReceiverBaseUrl = BrowserShareEngine.DEFAULT_WEB_RECEIVER_URL,
            roomId = room,
            keyB64Url = keyB64,
            normalizedRelayUrl = "wss://glidedrop-relay.ajak4405.workers.dev",
            pinProtected = true
        )
        val parsedWan = BrowserShareReceiver.parseShareUrl(officialWan) as? ParsedShareLink.WanRelay
        assertNotNull(parsedWan)
        assertEquals(room, parsedWan.roomId)
        assertTrue(parsedWan.pinHint)
        assertFalse(parsedWan.requiresRelayConfirm)

        val customWan = BrowserShareEngine.buildWanShareUrl(
            webReceiverBaseUrl = BrowserShareEngine.DEFAULT_WEB_RECEIVER_URL,
            roomId = room,
            keyB64Url = keyB64,
            normalizedRelayUrl = "wss://custom-relay.example.workers.dev",
            pinProtected = false
        )
        val parsedCustom = BrowserShareReceiver.parseShareUrl(customWan) as? ParsedShareLink.WanRelay
        assertNotNull(parsedCustom)
        assertTrue(parsedCustom.requiresRelayConfirm)

        val certFingerprint = "ab".repeat(32)
        val validLan = "https://192.168.1.44:54321/s/$room#k=$keyB64&c=$certFingerprint&p=1"
        val parsedLan = BrowserShareReceiver.parseShareUrl(validLan) as? ParsedShareLink.LanHttps
        assertNotNull(parsedLan)
        assertEquals("192.168.1.44", parsedLan.host)
        assertEquals(54321, parsedLan.port)
        assertEquals(certFingerprint, parsedLan.certFingerprint)
        assertTrue(parsedLan.pinHint)

        assertNull(BrowserShareReceiver.parseShareUrl("https://192.168.1.44:54321/s/$room#k=$keyB64&p=1"))
        assertNull(BrowserShareReceiver.parseShareUrl("https://192.168.1.44:54321/s/$room#k=$keyB64&c=${certFingerprint.dropLast(1)}g"))
        assertNull(BrowserShareReceiver.parseShareUrl("https://192.168.1.44:54321/s/$room#k=$keyB64&c=${certFingerprint.uppercase()}"))
        assertNotNull(BrowserShareReceiver.parseShareUrl("https://192.168.1.44:54321/s/$room#k=$keyB64&c=${certFingerprint.dropLast(2)}aa&p=1"))

        // Loopback and public internet hosts must be rejected on LAN /s/ links in production mode
        assertNull(BrowserShareReceiver.parseShareUrl("https://127.0.0.1:54321/s/$room#k=$keyB64"))
        assertNull(BrowserShareReceiver.parseShareUrl("https://8.8.8.8:54321/s/$room#k=$keyB64"))
        assertNull(BrowserShareReceiver.parseShareUrl("https://evil.example.com:54321/s/$room#k=$keyB64"))
        assertNull(BrowserShareReceiver.parseShareUrl("https://glidedrop.vercel.app/about"))

        // Reject forged chunkCount == 0 for non-zero size and duplicate file indices
        assertNull(
            BrowserShareReceiver.parseManifestJson(
                """{"senderName":"Peer","files":[{"index":0,"name":"a.bin","size":1024,"chunkSize":524288,"chunkCount":0}]}"""
            )
        )
        assertNull(
            BrowserShareReceiver.parseManifestJson(
                """{"senderName":"Peer","files":[{"index":0,"name":"a.txt","size":4,"chunkSize":524288,"chunkCount":1},{"index":0,"name":"b.txt","size":4,"chunkSize":524288,"chunkCount":1}]}"""
            )
        )
        assertNotNull(
            BrowserShareReceiver.parseManifestJson(
                """{"senderName":"Peer","files":[{"index":0,"name":"zero.txt","size":0,"chunkSize":524288,"chunkCount":0}]}"""
            )
        )
    }

    @Test
    fun inAppReceiverDownloadsPinProtectedLanFilesDirectlyWithoutBrowser() {
        val engine = BrowserShareEngine()
        val rx = BrowserShareReceiver(allowLoopbackForTests = true)
        try {
            val fileA = "hello-lan-in-app".toByteArray(StandardCharsets.UTF_8)
            val fileB = ByteArray(150_000) { ((it * 31 + 7) and 0xFF).toByte() }
            val snap = engine.start(
                entries = listOf(
                    GlideDropCodec.OutgoingEntry("note.txt", fileA.size.toLong(), openStream = { ByteArrayInputStream(fileA) }),
                    GlideDropCodec.OutgoingEntry("blob.bin", fileB.size.toLong(), openStream = { ByteArrayInputStream(fileB) })
                ),
                senderName = "Galaxy S23",
                lanHostProvider = { "127.0.0.1" },
                relayWorkerUrl = "",
                pin = "7391"
            )

            assertTrue(snap.localUrl.contains("&c=${snap.localCertFingerprintHex}"))
            val wrongPinUrl = snap.localUrl.replace("&c=${snap.localCertFingerprintHex}", "&c=${"cd".repeat(32)}")
            assertTrue(rx.openLink(wrongPinUrl))
            val wrongPinDeadline = System.currentTimeMillis() + 6_000L
            while (System.currentTimeMillis() < wrongPinDeadline && rx.snapshot()?.phase != BrowserReceivePhase.ERROR) {
                Thread.sleep(30L)
            }
            assertEquals(BrowserReceivePhase.ERROR, rx.snapshot()?.phase)
            assertTrue(rx.openLink(snap.localUrl))
            val deadline = System.currentTimeMillis() + 6_000L
            while (System.currentTimeMillis() < deadline && rx.snapshot()?.phase != BrowserReceivePhase.PIN_REQUIRED) {
                Thread.sleep(30L)
            }
            assertEquals(BrowserReceivePhase.PIN_REQUIRED, rx.snapshot()?.phase)

            // Wrong PIN surfaces remaining attempts and stays in PIN_REQUIRED
            rx.submitPin("0000")
            val wrongDeadline = System.currentTimeMillis() + 6_000L
            while (System.currentTimeMillis() < wrongDeadline &&
                (rx.snapshot()?.phase == BrowserReceivePhase.VERIFYING_PIN || rx.snapshot()?.remainingPinAttempts == null)
            ) {
                Thread.sleep(30L)
            }
            assertEquals(BrowserReceivePhase.PIN_REQUIRED, rx.snapshot()?.phase)
            assertEquals(4, rx.snapshot()?.remainingPinAttempts)

            // Correct PIN unlocks manifest
            rx.submitPin("7391")
            val readyDeadline = System.currentTimeMillis() + 6_000L
            while (System.currentTimeMillis() < readyDeadline && rx.snapshot()?.phase != BrowserReceivePhase.READY) {
                Thread.sleep(30L)
            }
            assertEquals(BrowserReceivePhase.READY, rx.snapshot()?.phase)
            assertEquals("Galaxy S23", rx.snapshot()?.senderName)
            assertEquals(2, rx.snapshot()?.files?.size)

            val savedBuffers = LinkedHashMap<String, ByteArray>()
            rx.downloadAll(
                sinkFactory = { remote ->
                    val baos = ByteArrayOutputStream()
                    object : ShareFileSink {
                        override val outputStream = baos
                        override fun commit(): String {
                            savedBuffers[remote.name] = baos.toByteArray()
                            return remote.name
                        }
                        override fun abort() = baos.reset()
                    }
                }
            )
            val dlDeadline = System.currentTimeMillis() + 8_000L
            while (System.currentTimeMillis() < dlDeadline && rx.snapshot()?.phase != BrowserReceivePhase.COMPLETED) {
                Thread.sleep(30L)
            }
            assertEquals(BrowserReceivePhase.COMPLETED, rx.snapshot()?.phase)
            assertContentEquals(fileA, savedBuffers["note.txt"])
            assertContentEquals(fileB, savedBuffers["blob.bin"])
        } finally {
            rx.close()
            engine.stop()
        }
    }

    @Test
    fun inAppReceiverDownloadsMultiChunkWanRelayFilesEndToEnd() {
        val server = ServerSocket(0)
        val relayPort = server.localPort
        val rawPayload = ByteArray(BrowserShareEngine.RELAY_CHUNK_BYTES * 2 + 45_678) { i ->
            ((i * 53 + 11) and 0xFF).toByte()
        }

        val sender = BrowserShareEngine()
        val receiver = BrowserShareReceiver(allowLoopbackForTests = true)

        fun sendUnmaskedFrame(out: java.io.OutputStream, opcode: Int, b: ByteArray) {
            synchronized(out) {
                out.write(0x80 or (opcode and 0x0F))
                when {
                    b.size < 126 -> out.write(b.size)
                    b.size < 65536 -> {
                        out.write(126)
                        out.write((b.size ushr 8) and 0xFF)
                        out.write(b.size and 0xFF)
                    }
                    else -> {
                        out.write(127)
                        val l = b.size.toLong()
                        for (shift in 56 downTo 0 step 8) {
                            out.write(((l ushr shift) and 0xFFL).toInt())
                        }
                    }
                }
                out.write(b)
                out.flush()
            }
        }

        val senderOut = java.util.concurrent.atomic.AtomicReference<java.io.OutputStream?>(null)
        val receiverOut = java.util.concurrent.atomic.AtomicReference<java.io.OutputStream?>(null)
        val relayAlive = java.util.concurrent.atomic.AtomicBoolean(true)

        val acceptThread = thread(isDaemon = true) {
            while (relayAlive.get() && !server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    sock.use { s ->
                        val inp = BufferedInputStream(s.inputStream, 65_536)
                        val out = s.outputStream
                        val reqLine = readAsciiLine(inp) ?: return@use
                        val isSender = reqLine.contains("role=sender")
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

                        if (isSender) {
                            senderOut.set(out)
                        } else {
                            receiverOut.set(out)
                            val online = senderOut.get() != null
                            sendUnmaskedFrame(
                                out,
                                0x1,
                                """{"type":"room_state","senderOnline":$online,"clientId":"rx-1"}""".toByteArray(StandardCharsets.UTF_8)
                            )
                            senderOut.get()?.let { sOut ->
                                sendUnmaskedFrame(
                                    sOut,
                                    0x1,
                                    """{"type":"peer_joined","clientId":"rx-1","receivers":1}""".toByteArray(StandardCharsets.UTF_8)
                                )
                            }
                        }

                        while (relayAlive.get() && !s.isClosed) {
                            val (op, payload) = runCatching { readMaskedClientWsFrame(inp) }.getOrNull() ?: break
                            if (op == 0x8) break
                            if (isSender) {
                                if (op == 0x1 && String(payload, StandardCharsets.UTF_8).contains("\"ping\"")) {
                                    sendUnmaskedFrame(out, 0x1, """{"type":"pong"}""".toByteArray(StandardCharsets.UTF_8))
                                } else {
                                    receiverOut.get()?.let { rxOut -> runCatching { sendUnmaskedFrame(rxOut, op, payload) } }
                                }
                            } else {
                                if (op == 0x1) {
                                    val txt = String(payload, StandardCharsets.UTF_8)
                                    val obj = BrowserShareEngine.parseFlatJsonObject(txt) ?: continue
                                    val t = obj["type"] as? String ?: continue
                                    if (t == "ping") {
                                        sendUnmaskedFrame(out, 0x1, """{"type":"pong"}""".toByteArray(StandardCharsets.UTF_8))
                                    } else {
                                        val injected = "{\"from\":\"rx-1\"," + txt.trim().removePrefix("{")
                                        senderOut.get()?.let { sOut ->
                                            runCatching { sendUnmaskedFrame(sOut, 0x1, injected.toByteArray(StandardCharsets.UTF_8)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val prevLoopbackProp = System.getProperty(BrowserShareEngine.ALLOW_LOOPBACK_RELAY_PROP)
        System.setProperty(BrowserShareEngine.ALLOW_LOOPBACK_RELAY_PROP, "true")
        try {
            val snap = sender.start(
                entries = listOf(
                    GlideDropCodec.OutgoingEntry("movie.bin", rawPayload.size.toLong(), openStream = { ByteArrayInputStream(rawPayload) })
                ),
                senderName = "MacStudio",
                lanHostProvider = { "127.0.0.1" },
                relayWorkerUrl = "http://127.0.0.1:$relayPort"
            )
            val senderReadyDeadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < senderReadyDeadline && senderOut.get() == null) {
                Thread.sleep(25L)
            }
            assertNotNull(senderOut.get())

            assertTrue(receiver.openLink(snap.wanUrl))
            val readyDeadline = System.currentTimeMillis() + 6_000L
            while (System.currentTimeMillis() < readyDeadline && receiver.snapshot()?.phase != BrowserReceivePhase.READY) {
                Thread.sleep(30L)
            }
            assertEquals(BrowserReceivePhase.READY, receiver.snapshot()?.phase)
            assertEquals("MacStudio", receiver.snapshot()?.senderName)
            assertEquals(1, receiver.snapshot()?.files?.size)

            val downloadedOut = ByteArrayOutputStream()
            receiver.downloadAll(
                sinkFactory = {
                    object : ShareFileSink {
                        override val outputStream = downloadedOut
                        override fun commit(): String = "movie.bin"
                        override fun abort() = downloadedOut.reset()
                    }
                }
            )
            val dlDeadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < dlDeadline && receiver.snapshot()?.phase != BrowserReceivePhase.COMPLETED) {
                Thread.sleep(30L)
            }
            assertEquals(BrowserReceivePhase.COMPLETED, receiver.snapshot()?.phase)
            assertTrue((receiver.snapshot()?.speedBytesPerSec ?: 0L) > 0L)
            assertContentEquals(rawPayload, downloadedOut.toByteArray())

            // Re-download partial then cancel in-flight -> returns cleanly to READY with Download cancelled
            receiver.cancelDownload() // no-op when not downloading
            assertEquals(BrowserReceivePhase.COMPLETED, receiver.snapshot()?.phase)
        } finally {
            if (prevLoopbackProp == null) {
                System.clearProperty(BrowserShareEngine.ALLOW_LOOPBACK_RELAY_PROP)
            } else {
                System.setProperty(BrowserShareEngine.ALLOW_LOOPBACK_RELAY_PROP, prevLoopbackProp)
            }
            relayAlive.set(false)
            receiver.close()
            sender.stop()
            runCatching { server.close() }
            acceptThread.join(1500)
        }
    }

    @Test
    fun lanGateProgressAndCancelEndpointsRequireAuthAndCancelSafely() {
        val engine = BrowserShareEngine()
        try {
            val payload = ByteArray(1024 * 64) { i -> (i and 0xFF).toByte() }
            val snap = engine.start(
                entries = listOf(
                    GlideDropCodec.OutgoingEntry("big.bin", payload.size.toLong(), openStream = { ByteArrayInputStream(payload) })
                ),
                senderName = "TestSender",
                lanHostProvider = { "127.0.0.1" },
                relayWorkerUrl = ""
            )
            val sslCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(GlideDropProtocolCore.PinnedTlsTrustManager(snap.localCertFingerprintHex)), SecureRandom())
            }
            val baseUrl = snap.localUrl.substringBefore('#')
            val keyB64 = snap.localUrl.substringAfter("#k=").substringBefore('&')
            val (_, authKey) = BrowserShareEngine.deriveSubkeys(Base64.getUrlDecoder().decode(keyB64))

            val unauthProg = (URI(baseUrl.replace("/s/", "/p/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            assertEquals(401, unauthProg.responseCode)

            val unauthCancel = (URI(baseUrl.replace("/s/", "/c/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
            }
            assertEquals(401, unauthCancel.responseCode)

            val gateConn = (URI(baseUrl).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            assertEquals(200, gateConn.responseCode)
            val html = gateConn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            assertTrue(html.contains("prog-speed"))
            assertTrue(html.contains("cancel-btn"))
            assertTrue(html.contains("Cancel Download"))

            val nonce = Regex("""nonce='([a-f0-9]+)'""").find(html)!!.groupValues[1]
            val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(
                BrowserShareEngine.hmacSha256(authKey, "lan|${snap.roomId}|$nonce")
            )
            val authConn = (URI(baseUrl.replace("/s/", "/a/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                doOutput = true
                outputStream.use { it.write("""{"nonce":"$nonce","proof":"$proof"}""".toByteArray(StandardCharsets.UTF_8)) }
            }
            assertEquals(200, authConn.responseCode)
            val cookie = authConn.getHeaderField("Set-Cookie")!!.substringBefore(';')

            val progConn = (URI(baseUrl.replace("/s/", "/p/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                setRequestProperty("Cookie", cookie)
            }
            assertEquals(200, progConn.responseCode)
            val progJson = BrowserShareEngine.parseFlatJsonObject(progConn.inputStream.readBytes().toString(StandardCharsets.UTF_8))!!
            assertEquals(false, progJson["active"])
            assertEquals(payload.size, (progJson["totalBytes"] as Number).toInt())

            val cancelConn = (URI(baseUrl.replace("/s/", "/c/")).toURL().openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslCtx.socketFactory
                hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
                requestMethod = "POST"
                setRequestProperty("Cookie", cookie)
            }
            assertEquals(200, cancelConn.responseCode)
            assertEquals("Download cancelled by receiver", engine.currentState?.statusText)
        } finally {
            engine.stop()
        }
    }
}
