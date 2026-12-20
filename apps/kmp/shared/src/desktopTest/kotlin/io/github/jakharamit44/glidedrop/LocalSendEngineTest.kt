package io.github.jakharamit44.glidedrop

import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManager
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalSendEngineTest {

    private fun newTempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    @Test
    fun mdnsTxtAttributesAndMulticastDiscoveryRoundTripAndFilterSelf() {
        val dlDir = newTempDir("ls-disc")
        val discovered = CopyOnWriteArrayList<LocalSendPeer>()
        val server = LocalSendEngine(
            listener = object : LocalSendListener {
                override fun onPeerDiscovered(peer: LocalSendPeer) {
                    discovered.add(peer)
                }
            }
        )
        try {
            val selfInfo = server.start(
                LocalSendServerConfig(
                    alias = "Self Desktop",
                    deviceModel = "MacBook Pro",
                    deviceType = LocalSendDeviceType.DESKTOP,
                    preferredPort = 0,
                    bindHost = "127.0.0.1",
                    downloadsDir = dlDir,
                    enableMulticast = false
                )
            )

            // mDNS TXT build + RFC 6763 wire encode/decode (lowercase keys) + parse
            val txtMap = LocalSendEngine.buildMdnsTxtAttributes(selfInfo)
            assertEquals("Self Desktop", txtMap["alias"])
            assertEquals(LocalSendConstants.PROTOCOL_VERSION, txtMap["version"])
            assertEquals("MacBook Pro", txtMap["deviceModel"])
            assertEquals("desktop", txtMap["deviceType"])
            assertEquals(selfInfo.fingerprint, txtMap["fingerprint"])
            assertEquals(selfInfo.port.toString(), txtMap["port"])
            assertEquals("https", txtMap["protocol"])

            val wireTxt = MdnsCodec.encodeTxtRecord(txtMap)
            val decodedTxt = MdnsCodec.decodeTxtRecord(wireTxt)
            assertNotNull(decodedTxt)
            val parsedPeer = LocalSendEngine.parseMdnsTxtAttributes(decodedTxt!!, host = "127.0.0.1")
            assertNotNull(parsedPeer)
            assertEquals("Self Desktop", parsedPeer!!.alias)
            assertEquals("MacBook Pro", parsedPeer.deviceModel)
            assertEquals(LocalSendDeviceType.DESKTOP, parsedPeer.deviceType)
            assertEquals(selfInfo.fingerprint, parsedPeer.fingerprint)
            assertEquals(selfInfo.port, parsedPeer.port)
            assertEquals(LocalSendProtocol.HTTPS, parsedPeer.protocol)

            // Self-echo multicast packet is filtered
            val selfPayload = (
                """{"alias":"Self Desktop","version":"2.1","deviceModel":"MacBook Pro",""" +
                    """"deviceType":"desktop","fingerprint":"${selfInfo.fingerprint}", """ +
                    """"port":${selfInfo.port},"protocol":"https","announce":false}"""
                ).toByteArray(StandardCharsets.UTF_8)
            assertNull(server.processMulticastPacket(selfPayload, sourceAddress = InetAddress.getByName("127.0.0.1")))
            assertTrue(discovered.isEmpty())

            // Remote multicast packet is discovered
            val remoteFp = "cd".repeat(32)
            val remotePayload = (
                """{"alias":"Pixel 9","version":"2.1","deviceModel":"Pixel 9",""" +
                    """"deviceType":"mobile","fingerprint":"$remoteFp",""" +
                    """"port":53317,"protocol":"https","announce":false}"""
                ).toByteArray(StandardCharsets.UTF_8)
            val remotePeer = server.processMulticastPacket(
                remotePayload,
                sourceAddress = InetAddress.getByName("192.168.1.44")
            )
            assertNotNull(remotePeer)
            assertEquals("Pixel 9", remotePeer!!.alias)
            assertEquals(LocalSendDeviceType.MOBILE, remotePeer.deviceType)
            assertEquals("192.168.1.44", remotePeer.host)
            assertEquals(1, discovered.size)
            assertEquals(1, server.getDiscoveredPeers().size)
        } finally {
            server.stop()
            dlDir.deleteRecursively()
        }
    }

    @Test
    fun loopbackHttpsCertFingerprintVerificationAndRegisterAndInfo() {
        val rxDir = newTempDir("ls-https-rx")
        val rxEngine = LocalSendEngine()
        val txEngine = LocalSendEngine()
        try {
            val rxInfo = rxEngine.start(
                LocalSendServerConfig(
                    alias = "Receiver Node",
                    deviceModel = "TestJVM",
                    deviceType = LocalSendDeviceType.DESKTOP,
                    preferredPort = 0,
                    bindHost = "127.0.0.1",
                    useHttps = true,
                    downloadsDir = rxDir,
                    enableMulticast = false
                )
            )
            assertEquals(LocalSendProtocol.HTTPS, rxInfo.protocol)
            assertTrue(GlideDropProtocolCore.isValidSha256Fingerprint(rxInfo.fingerprint))

            // Probe /info with uppercase fingerprint (case-insensitive SHA-256 verification)
            val probed = txEngine.probePeerInfo(
                host = "127.0.0.1",
                port = rxInfo.port,
                protocol = LocalSendProtocol.HTTPS,
                expectedFingerprint = rxInfo.fingerprint.uppercase(Locale.US)
            )
            assertNotNull(probed)
            assertEquals("Receiver Node", probed!!.alias)
            assertEquals(rxInfo.fingerprint, probed.fingerprint)

            // Register /register with valid fingerprint
            val senderInfo = LocalSendDeviceInfo(
                alias = "Sender Phone",
                deviceModel = "Pixel",
                deviceType = LocalSendDeviceType.MOBILE,
                fingerprint = "aa".repeat(32),
                port = 53317,
                protocol = LocalSendProtocol.HTTPS
            )
            val regResp = txEngine.registerWithPeer(
                host = "127.0.0.1",
                port = rxInfo.port,
                protocol = LocalSendProtocol.HTTPS,
                expectedFingerprint = rxInfo.fingerprint,
                selfInfo = senderInfo
            )
            assertNotNull(regResp)
            assertEquals("Receiver Node", regResp!!.alias)
            assertTrue(rxEngine.getDiscoveredPeers().any { it.alias == "Sender Phone" })

            // Mismatched fingerprint must fail TLS pinning and never send payload
            val badPeer = probed.copy(fingerprint = "00".repeat(32))
            val failResult = txEngine.sendToPeer(
                peer = badPeer,
                items = listOf(LocalSendOutgoingItem.fromText("should fail")),
                senderInfo = senderInfo
            )
            val failed = assertIs<LocalSendSendResult.Failed>(failResult)
            assertTrue(
                failed.cause is SSLHandshakeException ||
                    failed.message.contains("pinning", ignoreCase = true) ||
                    failed.message.contains("certificate", ignoreCase = true),
                "Expected TLS pinning failure, got: $failed"
            )
            assertEquals(0, rxDir.listFiles()?.size ?: 0)
        } finally {
            txEngine.stop()
            rxEngine.stop()
            rxDir.deleteRecursively()
        }
    }

    @Test
    fun loopbackFileAndTextTransferHttpAndHttpsWithSanitizationAndPartialAndNoFiles204() {
        val rxDir = newTempDir("ls-xfer-rx")
        val srcDir = newTempDir("ls-xfer-src")
        val receivedFiles = CopyOnWriteArrayList<LocalSendReceivedFile>()
        val receivedTexts = CopyOnWriteArrayList<Pair<String, File?>>()
        val progressEvents = CopyOnWriteArrayList<LocalSendProgress>()
        val completedLatch = AtomicReference(CountDownLatch(1))
        val decisionRef = AtomicReference<LocalSendIncomingDecision>(LocalSendIncomingDecision.Accept())

        val rxEngine = LocalSendEngine(
            listener = object : LocalSendListener {
                override fun onIncomingRequest(request: LocalSendIncomingRequest): LocalSendIncomingDecision =
                    decisionRef.get()

                override fun onTransferProgress(progress: LocalSendProgress) {
                    progressEvents.add(progress)
                }

                override fun onFileReceived(received: LocalSendReceivedFile) {
                    receivedFiles.add(received)
                }

                override fun onTextReceived(
                    sessionId: String,
                    sender: LocalSendDeviceInfo,
                    text: String,
                    savedFile: File?
                ) {
                    receivedTexts.add(text to savedFile)
                }

                override fun onSessionCompleted(sessionId: String, files: List<LocalSendReceivedFile>) {
                    completedLatch.get().countDown()
                }
            }
        )
        val txEngine = LocalSendEngine()
        try {
            val rxInfo = rxEngine.start(
                LocalSendServerConfig(
                    alias = "Rx HTTPS",
                    preferredPort = 0,
                    bindHost = "127.0.0.1",
                    useHttps = true,
                    downloadsDir = rxDir,
                    enableMulticast = false
                )
            )
            val peer = LocalSendPeer(
                host = "127.0.0.1",
                port = rxInfo.port,
                protocol = LocalSendProtocol.HTTPS,
                alias = rxInfo.alias,
                fingerprint = rxInfo.fingerprint
            )

            // 1. Send binary file + text/plain item over HTTPS with SHA-256 verification
            val payloadBytes = ByteArray(128 * 1024) { ((it * 31) and 0xFF).toByte() }
            val srcFile = File(srcDir, "report:2026?.bin").apply { writeBytes(payloadBytes) }
            val fileItem = LocalSendOutgoingItem.fromFile(
                file = srcFile,
                id = "item-file",
                fileName = "report:2026?.bin",
                includeSha256 = true
            )
            val textItem = LocalSendOutgoingItem.fromText(
                text = "Hello from LocalSend v2.1!",
                id = "item-text",
                fileName = "note.txt"
            )

            val res1 = txEngine.sendToPeer(peer, listOf(fileItem, textItem))
            val ok1 = assertIs<LocalSendSendResult.Success>(res1)
            assertFalse(ok1.skippedNoFiles)
            assertEquals(listOf("item-file", "item-text"), ok1.uploadedFileIds)
            assertTrue(completedLatch.get().await(5, TimeUnit.SECONDS))
            assertEquals(2, receivedFiles.size)
            assertTrue(progressEvents.isNotEmpty())

            val savedBin = receivedFiles.first { it.fileId == "item-file" }.savedFile
            assertFalse(savedBin.name.contains(':'))
            assertFalse(savedBin.name.contains('?'))
            assertContentEquals(payloadBytes, savedBin.readBytes())

            val savedTxt = receivedFiles.first { it.fileId == "item-text" }.savedFile
            assertEquals("Hello from LocalSend v2.1!", savedTxt.readText(StandardCharsets.UTF_8))
            assertTrue(receivedTexts.any { it.first == "Hello from LocalSend v2.1!" && it.second != null })
            assertTrue(rxDir.listFiles().orEmpty().none { it.name.startsWith(".localsend-") })

            // 2. Duplicate filename does not overwrite; writes "note (1).txt"
            completedLatch.set(CountDownLatch(1))
            val dupText = LocalSendOutgoingItem.fromText("Second note", id = "item-dup", fileName = "note.txt")
            val resDup = txEngine.sendToPeer(peer, listOf(dupText))
            assertIs<LocalSendSendResult.Success>(resDup)
            assertTrue(completedLatch.get().await(5, TimeUnit.SECONDS))
            assertEquals("Hello from LocalSend v2.1!", File(rxDir, "note.txt").readText(StandardCharsets.UTF_8))
            assertEquals("Second note", File(rxDir, "note (1).txt").readText(StandardCharsets.UTF_8))

            // 3. Partial token map: accept only "keep-me" out of two items
            completedLatch.set(CountDownLatch(1))
            receivedFiles.clear()
            decisionRef.set(LocalSendIncomingDecision.Accept(acceptedFileIds = setOf("keep-me")))
            val keepItem = LocalSendOutgoingItem.fromBytes("kept".toByteArray(), "kept.txt", id = "keep-me")
            val skipItem = LocalSendOutgoingItem.fromBytes("skipped".toByteArray(), "skipped.txt", id = "skip-me")
            val resPartial = txEngine.sendToPeer(peer, listOf(keepItem, skipItem))
            val okPartial = assertIs<LocalSendSendResult.Success>(resPartial)
            assertEquals(listOf("keep-me"), okPartial.uploadedFileIds)
            assertTrue(completedLatch.get().await(5, TimeUnit.SECONDS))
            assertTrue(File(rxDir, "kept.txt").isFile)
            assertFalse(File(rxDir, "skipped.txt").exists())

            // 4. 204 No Content for preview-only text message
            completedLatch.set(CountDownLatch(1))
            receivedTexts.clear()
            decisionRef.set(LocalSendIncomingDecision.Accept(acceptedFileIds = emptySet()))
            val previewOnly = LocalSendOutgoingItem.fromText("Preview-only SMS", id = "txt-204")
            val res204 = txEngine.sendToPeer(peer, listOf(previewOnly))
            val ok204 = assertIs<LocalSendSendResult.Success>(res204)
            assertTrue(ok204.skippedNoFiles)
            assertTrue(ok204.uploadedFileIds.isEmpty())
            assertTrue(completedLatch.get().await(5, TimeUnit.SECONDS))
            assertTrue(receivedTexts.any { it.first == "Preview-only SMS" && it.second == null })

            // 5. Plain HTTP mode also works cleanly
            rxEngine.stop()
            decisionRef.set(LocalSendIncomingDecision.Accept())
            completedLatch.set(CountDownLatch(1))
            val httpInfo = rxEngine.start(
                LocalSendServerConfig(
                    alias = "Rx HTTP",
                    preferredPort = 0,
                    bindHost = "127.0.0.1",
                    useHttps = false,
                    downloadsDir = rxDir,
                    enableMulticast = false
                )
            )
            assertEquals(LocalSendProtocol.HTTP, httpInfo.protocol)
            val httpPeer = LocalSendPeer(
                host = "127.0.0.1",
                port = httpInfo.port,
                protocol = LocalSendProtocol.HTTP,
                alias = httpInfo.alias,
                fingerprint = httpInfo.fingerprint
            )
            val resHttp = txEngine.sendToPeer(
                httpPeer,
                listOf(LocalSendOutgoingItem.fromBytes("plain-http".toByteArray(), "plain.txt", id = "http-1"))
            )
            assertIs<LocalSendSendResult.Success>(resHttp)
            assertTrue(completedLatch.get().await(5, TimeUnit.SECONDS))
            assertEquals("plain-http", File(rxDir, "plain.txt").readText(StandardCharsets.UTF_8))
        } finally {
            txEngine.stop()
            rxEngine.stop()
            rxDir.deleteRecursively()
            srcDir.deleteRecursively()
        }
    }

    @Test
    fun pinRejectionDeclineAndBusy409Responses() {
        val rxDir = newTempDir("ls-reject")
        val decisionRef = AtomicReference<LocalSendIncomingDecision>(LocalSendIncomingDecision.Accept())
        val rxEngine = LocalSendEngine(
            listener = object : LocalSendListener {
                override fun onIncomingRequest(request: LocalSendIncomingRequest): LocalSendIncomingDecision =
                    decisionRef.get()
            }
        )
        val txEngine = LocalSendEngine()
        try {
            val rxInfo = rxEngine.start(
                LocalSendServerConfig(
                    alias = "PIN Receiver",
                    preferredPort = 0,
                    bindHost = "127.0.0.1",
                    useHttps = true,
                    downloadsDir = rxDir,
                    requiredPin = "2580",
                    maxConcurrentIncomingSessions = 1,
                    enableMulticast = false
                )
            )
            val peer = LocalSendPeer(
                host = "127.0.0.1",
                port = rxInfo.port,
                protocol = LocalSendProtocol.HTTPS,
                alias = rxInfo.alias,
                fingerprint = rxInfo.fingerprint
            )
            val item = LocalSendOutgoingItem.fromBytes("secret".toByteArray(), "secret.txt", id = "s1")

            // Missing PIN -> 401
            assertIs<LocalSendSendResult.PinRequired>(txEngine.sendToPeer(peer, listOf(item), pin = null))
            // Wrong PIN -> 401
            assertIs<LocalSendSendResult.PinRequired>(txEngine.sendToPeer(peer, listOf(item), pin = "9999"))

            // Decline -> 403
            decisionRef.set(LocalSendIncomingDecision.Decline)
            assertIs<LocalSendSendResult.Declined>(txEngine.sendToPeer(peer, listOf(item), pin = "2580"))

            // Busy -> 409
            decisionRef.set(LocalSendIncomingDecision.Busy)
            assertIs<LocalSendSendResult.Busy>(txEngine.sendToPeer(peer, listOf(item), pin = "2580"))

            // Valid PIN + Accept -> Success
            decisionRef.set(LocalSendIncomingDecision.Accept())
            val ok = assertIs<LocalSendSendResult.Success>(txEngine.sendToPeer(peer, listOf(item), pin = "2580"))
            assertEquals(listOf("s1"), ok.uploadedFileIds)
            assertEquals("secret", File(rxDir, "secret.txt").readText(StandardCharsets.UTF_8))
        } finally {
            txEngine.stop()
            rxEngine.stop()
            rxDir.deleteRecursively()
        }
    }

    @Test
    fun midTransferCancelCleansUpTempFilesAndReleasesSessionLock() {
        val rxDir = newTempDir("ls-cancel")
        val cancelledLatch = CountDownLatch(1)
        val rxEngine = LocalSendEngine(
            listener = object : LocalSendListener {
                override fun onSessionCancelled(sessionId: String) {
                    cancelledLatch.countDown()
                }
            }
        )
        val txEngine = LocalSendEngine()
        try {
            val rxInfo = rxEngine.start(
                LocalSendServerConfig(
                    alias = "Cancel Receiver",
                    preferredPort = 0,
                    bindHost = "127.0.0.1",
                    useHttps = true,
                    downloadsDir = rxDir,
                    maxConcurrentIncomingSessions = 1,
                    enableMulticast = false
                )
            )
            val peer = LocalSendPeer(
                host = "127.0.0.1",
                port = rxInfo.port,
                protocol = LocalSendProtocol.HTTPS,
                alias = rxInfo.alias,
                fingerprint = rxInfo.fingerprint
            )

            val totalSize = 4L * 1024L * 1024L
            val cancelFlag = AtomicBoolean(false)
            val streamingItem = LocalSendOutgoingItem(
                id = "big-1",
                fileName = "big.bin",
                size = totalSize,
                fileType = "application/octet-stream",
                openStream = {
                    object : java.io.InputStream() {
                        private var rem = totalSize
                        override fun read(): Int {
                            if (rem <= 0L) return -1
                            rem--
                            return 0x5A
                        }

                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (rem <= 0L) return -1
                            val take = minOf(rem, len.toLong(), 32_768L).toInt()
                            java.util.Arrays.fill(b, off, off + take, 0x5A.toByte())
                            rem -= take
                            return take
                        }
                    }
                }
            )

            val res = txEngine.sendToPeer(
                peer = peer,
                items = listOf(streamingItem),
                isCancelled = { cancelFlag.get() },
                onProgress = { progress ->
                    if (progress.bytesTransferred > 0L) {
                        cancelFlag.set(true)
                    }
                }
            )
            assertIs<LocalSendSendResult.Cancelled>(res)
            assertTrue(cancelledLatch.await(5, TimeUnit.SECONDS))
            assertFalse(File(rxDir, "big.bin").exists())
            assertTrue(rxDir.listFiles().orEmpty().none { it.name.startsWith(".localsend-") })

            // Busy lock was released, so a follow-up transfer succeeds immediately
            val followUp = txEngine.sendToPeer(
                peer = peer,
                items = listOf(LocalSendOutgoingItem.fromBytes("after-cancel".toByteArray(), "ok.txt", id = "ok-1"))
            )
            assertIs<LocalSendSendResult.Success>(followUp)
            assertEquals("after-cancel", File(rxDir, "ok.txt").readText(StandardCharsets.UTF_8))
        } finally {
            txEngine.stop()
            rxEngine.stop()
            rxDir.deleteRecursively()
        }
    }

    @Test
    fun fallsBackToEphemeralPortOnBindCollisionAndRejectsPathTraversal() {
        val rxDir = newTempDir("ls-fallback")
        val blocker = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val occupiedPort = blocker.localPort
        val rxEngine = LocalSendEngine()
        val txEngine = LocalSendEngine()
        try {
            val info = rxEngine.start(
                LocalSendServerConfig(
                    alias = "Fallback Node",
                    preferredPort = occupiedPort,
                    allowEphemeralFallback = true,
                    bindHost = "127.0.0.1",
                    useHttps = true,
                    downloadsDir = rxDir,
                    enableMulticast = false
                )
            )
            assertTrue(info.port > 0)
            assertNotEquals(occupiedPort, info.port)

            val probed = txEngine.probePeerInfo(
                host = "127.0.0.1",
                port = info.port,
                protocol = LocalSendProtocol.HTTPS,
                expectedFingerprint = info.fingerprint
            )
            assertNotNull(probed)
            assertEquals(info.port, probed!!.port)

            // Raw HTTPS request attempting path traversal must be rejected with 400
            val sslCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(GlideDropProtocolCore.PinnedTlsTrustManager(info.fingerprint)), SecureRandom())
            }
            for (evilName in listOf("../escape.txt", "/etc/passwd", "sub\\..\\evil.txt", "C:\\evil.txt")) {
                val escapedEvil = evilName.replace("\\", "\\\\").replace("\"", "\\\"")
                val bodyJson = (
                    """{"info":{"alias":"Attacker","version":"2.1","deviceType":"desktop",""" +
                        """"fingerprint":"${"ff".repeat(32)}","port":53317,"protocol":"https"},""" +
                        """"files":{"f1":{"id":"f1","fileName":"$escapedEvil","size":4,"fileType":"text/plain"}}}"""
                    ).toByteArray(StandardCharsets.UTF_8)

                sslCtx.socketFactory.createSocket("127.0.0.1", info.port).use { sock ->
                    sock.soTimeout = 3_000
                    val req = "POST ${LocalSendConstants.PATH_PREPARE_UPLOAD} HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:${info.port}\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${bodyJson.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    val out = sock.getOutputStream()
                    out.write(req.toByteArray(StandardCharsets.ISO_8859_1))
                    out.write(bodyJson)
                    out.flush()
                    val statusLine = GlideDropProtocolCore.readHttpLineBounded(sock.getInputStream()).orEmpty()
                    assertTrue(statusLine.contains("400"), "Expected 400 for '$evilName', got: $statusLine")
                }
            }

            // Oversized HTTP header line -> 431
            sslCtx.socketFactory.createSocket("127.0.0.1", info.port).use { sock ->
                sock.soTimeout = 3_000
                val hugeHeader = "X-Bogus: " + "A".repeat(GlideDropProtocolCore.MAX_HTTP_LINE_BYTES + 128) + "\r\n"
                val req = "GET ${LocalSendConstants.PATH_INFO} HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${info.port}\r\n" +
                    hugeHeader +
                    "\r\n"
                val out = sock.getOutputStream()
                out.write(req.toByteArray(StandardCharsets.ISO_8859_1))
                out.flush()
                val statusLine = GlideDropProtocolCore.readHttpLineBounded(sock.getInputStream()).orEmpty()
                assertTrue(statusLine.contains("431"), "Expected 431 for oversized header, got: $statusLine")
            }

            // Oversized register body -> 413
            sslCtx.socketFactory.createSocket("127.0.0.1", info.port).use { sock ->
                sock.soTimeout = 3_000
                val oversizedLen = LocalSendConstants.MAX_REGISTER_JSON_BYTES + 1024
                val req = "POST ${LocalSendConstants.PATH_REGISTER} HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${info.port}\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: $oversizedLen\r\n" +
                    "Connection: close\r\n\r\n"
                val out = sock.getOutputStream()
                out.write(req.toByteArray(StandardCharsets.ISO_8859_1))
                out.flush()
                val statusLine = GlideDropProtocolCore.readHttpLineBounded(sock.getInputStream()).orEmpty()
                assertTrue(statusLine.contains("413"), "Expected 413 for oversized register body, got: $statusLine")
            }
            assertEquals(0, rxDir.listFiles()?.size ?: 0)
        } finally {
            txEngine.stop()
            rxEngine.stop()
            runCatching { blocker.close() }
            rxDir.deleteRecursively()
        }
    }
}
