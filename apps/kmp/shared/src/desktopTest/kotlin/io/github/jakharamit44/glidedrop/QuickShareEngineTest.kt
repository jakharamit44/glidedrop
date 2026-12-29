package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class QuickShareEngineTest {

    @Test
    fun mdnsEndpointInfoAndPortRoundTrip() {
        val nonce = ByteArray(16) { (it + 1).toByte() }
        val encodedN = QuickShareMdns.encodeTxtN(
            deviceName = "Pixel 9 Pro",
            deviceType = QuickShareMdns.DeviceType.PHONE,
            nonce = nonce,
            visible = true
        )
        assertFalse(encodedN.contains("="))
        assertFalse(encodedN.contains("+"))
        assertFalse(encodedN.contains("/"))

        val decoded = QuickShareMdns.decodeTxtN(encodedN)
        assertNotNull(decoded)
        assertEquals(QuickShareMdns.DeviceType.PHONE, decoded!!.deviceType)
        assertTrue(decoded.visible)
        assertArrayEquals(nonce, decoded.nonce)
        assertEquals("Pixel 9 Pro", decoded.deviceName)

        val instance = QuickShareMdns.encodeInstanceName("Ab12")
        assertEquals("Ab12", QuickShareMdns.decodeInstanceName("$instance.${QuickShareMdns.SERVICE_TYPE_LOCAL}"))

        val serviceDefaultPort = MdnsServiceInfo(
            instanceName = instance,
            serviceType = QuickShareMdns.SERVICE_TYPE_LOCAL,
            port = 0,
            txt = mapOf(QuickShareMdns.TXT_KEY_ENDPOINT_INFO to encodedN)
        )
        assertEquals(53318, QuickShareMdns.parsePort(serviceDefaultPort))
        assertEquals("Pixel 9 Pro", QuickShareMdns.parseService(serviceDefaultPort)?.deviceName)

        val serviceTxtPort = serviceDefaultPort.copy(txt = serviceDefaultPort.txt + ("port" to "54321"))
        assertEquals(54321, QuickShareMdns.parsePort(serviceTxtPort))
    }

    @Test
    fun protobufAndFrameCodecRoundTrip() {
        val offlineReq = NearbyConnectionsProto.OfflineFrame(
            frameType = NearbyConnectionsProto.FrameType.CONNECTION_REQUEST,
            connectionRequest = NearbyConnectionsProto.ConnectionRequestFrame(
                endpointId = "EP01",
                endpointName = "Workstation",
                nonce = -42,
                mediums = listOf(NearbyConnectionsProto.Medium.WIFI_LAN.code),
                endpointInfo = byteArrayOf(1, 2, 3, 4)
            )
        )
        val decodedOffline = NearbyConnectionsProto.decodeOfflineFrame(
            NearbyConnectionsProto.encodeOfflineFrame(offlineReq)
        )
        assertEquals(NearbyConnectionsProto.FrameType.CONNECTION_REQUEST, decodedOffline.frameType)
        assertEquals("EP01", decodedOffline.connectionRequest?.endpointId)
        assertEquals("Workstation", decodedOffline.connectionRequest?.endpointName)
        assertEquals(-42, decodedOffline.connectionRequest?.nonce)
        assertEquals(listOf(5), decodedOffline.connectionRequest?.mediums)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), decodedOffline.connectionRequest?.endpointInfo)

        val introFrame = QuickShareWireProto.SharingFrame(
            type = QuickShareWireProto.FrameType.INTRODUCTION,
            introduction = QuickShareWireProto.IntroductionFrame(
                fileMetadata = listOf(
                    QuickShareWireProto.FileMetadata(
                        name = "photo.jpg",
                        type = QuickShareWireProto.FileType.IMAGE,
                        payloadId = 9876543210L,
                        size = 123456L,
                        mimeType = "image/jpeg"
                    )
                ),
                textMetadata = listOf(
                    QuickShareWireProto.TextMetadata(
                        textTitle = "Hello",
                        type = QuickShareWireProto.TextType.URL,
                        payloadId = 9876543211L,
                        size = 19L
                    )
                )
            )
        )
        val decodedIntro = QuickShareWireProto.decodeFrame(QuickShareWireProto.encodeFrame(introFrame))
        assertEquals(QuickShareWireProto.FrameType.INTRODUCTION, decodedIntro.type)
        assertEquals(1, decodedIntro.introduction?.fileMetadata?.size)
        assertEquals("photo.jpg", decodedIntro.introduction?.fileMetadata?.first()?.name)
        assertEquals(9876543210L, decodedIntro.introduction?.fileMetadata?.first()?.payloadId)
        assertEquals(QuickShareWireProto.TextType.URL, decodedIntro.introduction?.textMetadata?.first()?.type)

        val cancelBytes = QuickShareWireProto.encodeFrame(
            QuickShareWireProto.SharingFrame(type = QuickShareWireProto.FrameType.CANCEL)
        )
        assertEquals(QuickShareWireProto.FrameType.CANCEL, QuickShareWireProto.decodeFrame(cancelBytes).type)
    }

    @Test
    fun ukey2EcdhAndD2dEncryptionRoundTrip() {
        val client = QuickShareUkey2.ClientHandshake()
        val server = QuickShareUkey2.ServerHandshake()

        val clientInit = client.start()
        val serverInit = server.handleClientInit(clientInit)
        val clientFinish = client.handleServerInit(serverInit)

        val serverResult = server.handleClientFinish(clientFinish)
        val clientResult = client.finish()

        assertArrayEquals(clientResult.authString, serverResult.authString)
        assertArrayEquals(clientResult.nextSecret, serverResult.nextSecret)
        assertEquals(clientResult.pinCode, serverResult.pinCode)
        assertEquals(4, clientResult.pinCode.length)
        assertTrue(clientResult.pinCode.all { it.isDigit() })
        assertTrue(clientResult.pinCode.toInt() < 9973)

        // Bidirectional encryption + sequence numbers
        val msg1 = "quick-share-hello-1".toByteArray(StandardCharsets.UTF_8)
        val enc1 = clientResult.context.encodeMessageToPeer(msg1)
        val dec1 = serverResult.context.decodeMessageFromPeer(enc1)
        assertArrayEquals(msg1, dec1)

        val msg2 = "quick-share-reply-2".toByteArray(StandardCharsets.UTF_8)
        val enc2 = serverResult.context.encodeMessageToPeer(msg2)
        val dec2 = clientResult.context.decodeMessageFromPeer(enc2)
        assertArrayEquals(msg2, dec2)

        // Replay of enc1 must fail sequence validation
        try {
            serverResult.context.decodeMessageFromPeer(enc1)
            fail("Expected replay rejection")
        } catch (_: QuickShareUkey2.HandshakeException) {
            // expected
        }

        // Tampered SecureMessage must fail HMAC check
        val enc3 = clientResult.context.encodeMessageToPeer("tamper-test".toByteArray(StandardCharsets.UTF_8))
        enc3[enc3.size - 1] = (enc3[enc3.size - 1].toInt() xor 0xFF).toByte()
        try {
            serverResult.context.decodeMessageFromPeer(enc3)
            fail("Expected HMAC failure")
        } catch (_: QuickShareUkey2.HandshakeException) {
            // expected
        }

        // Tampered ClientFinish commitment must fail
        val badClient = QuickShareUkey2.ClientHandshake()
        val badServer = QuickShareUkey2.ServerHandshake()
        val cInit = badClient.start()
        val sInit = badServer.handleClientInit(cInit)
        val cFinish = badClient.handleServerInit(sInit)
        cFinish[cFinish.size - 1] = (cFinish[cFinish.size - 1].toInt() xor 0x01).toByte()
        try {
            badServer.handleClientFinish(cFinish)
            fail("Expected commitment verification failure")
        } catch (_: QuickShareUkey2.HandshakeException) {
            // expected
        }
    }

    @Test
    fun loopbackFileTransferWithSanitizationAndProgress() {
        val tempRoot = Files.createTempDirectory("qs-file-test-").toFile()
        val downloadsDir = File(tempRoot, "downloads").apply { mkdirs() }
        val payloadFile = File(tempRoot, "source.bin")
        val emptyFile = File(tempRoot, "empty.txt").apply { writeBytes(ByteArray(0)) }

        val randomBytes = ByteArray(210_000) // > 3 chunks at 64 KiB
        SecureRandom().nextBytes(randomBytes)
        payloadFile.writeBytes(randomBytes)
        val expectedSha = sha256Hex(randomBytes)

        val doneLatch = CountDownLatch(1)
        val serverResultRef = AtomicReference<QuickShareEngine.ServerSessionResult>()
        val serverOfferPin = AtomicReference<String>()
        val serverProgress = CopyOnWriteArrayList<Long>()

        val server = QuickShareEngine.QuickShareServer(
            deviceName = "Receiver Desktop",
            downloadsDir = downloadsDir,
            requestedPort = 0,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            listener = object : QuickShareEngine.ServerListener {
                override fun onIncomingOffer(offer: QuickShareEngine.IncomingTransferOffer): Boolean {
                    serverOfferPin.set(offer.pinCode)
                    return true
                }

                override fun onProgress(sessionId: String, progress: QuickShareEngine.TransferProgress) {
                    serverProgress.add(progress.bytesTransferred)
                }

                override fun onSessionCompleted(result: QuickShareEngine.ServerSessionResult) {
                    serverResultRef.set(result)
                    doneLatch.countDown()
                }
            }
        )

        try {
            val clientPin = AtomicReference<String>()
            val clientProgress = CopyOnWriteArrayList<Long>()
            val sendResult = QuickShareEngine.send(
                host = "127.0.0.1",
                port = server.boundPort,
                senderName = "Sender Laptop",
                files = listOf(
                    QuickShareEngine.OutgoingFileItem(
                        file = payloadFile,
                        displayName = "../../evil:name*.bin"
                    ),
                    QuickShareEngine.OutgoingFileItem(file = emptyFile)
                ),
                chunkSizeBytes = 64 * 1024,
                listener = object : QuickShareEngine.ClientListener {
                    override fun onPinReady(pinCode: String) {
                        clientPin.set(pinCode)
                    }

                    override fun onProgress(progress: QuickShareEngine.TransferProgress) {
                        clientProgress.add(progress.bytesTransferred)
                    }
                }
            )

            assertEquals(QuickShareEngine.TransferStatus.COMPLETED, sendResult.status)
            assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
            val serverResult = serverResultRef.get()
            assertNotNull(serverResult)
            assertEquals(QuickShareEngine.TransferStatus.COMPLETED, serverResult.status)
            assertEquals(clientPin.get(), serverOfferPin.get())
            assertEquals(sendResult.pinCode, serverResult.pinCode)

            assertEquals(2, serverResult.receivedFiles.size)
            val savedMain = serverResult.receivedFiles[0].savedFile
            assertEquals("evil_name_.bin", savedMain.name)
            assertEquals(downloadsDir.canonicalPath, savedMain.parentFile.canonicalPath)
            assertEquals(expectedSha, sha256Hex(savedMain.readBytes()))

            val savedEmpty = serverResult.receivedFiles[1].savedFile
            assertEquals("empty.txt", savedEmpty.name)
            assertEquals(0L, savedEmpty.length())

            // Ensure no .part temp files remain
            val leftoverParts = downloadsDir.listFiles { _, name -> name.endsWith(".part") }.orEmpty()
            assertEquals(0, leftoverParts.size)

            assertTrue(clientProgress.size >= 3)
            assertEquals(randomBytes.size.toLong(), clientProgress.last())
            assertEquals(randomBytes.size.toLong(), serverProgress.last())
        } finally {
            server.close()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun loopbackTextTransferRoundTrip() {
        val downloadsDir = Files.createTempDirectory("qs-text-test-").toFile()
        val doneLatch = CountDownLatch(1)
        val serverResultRef = AtomicReference<QuickShareEngine.ServerSessionResult>()
        val server = QuickShareEngine.QuickShareServer(
            deviceName = "Text Receiver",
            downloadsDir = downloadsDir,
            requestedPort = 0,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            listener = object : QuickShareEngine.ServerListener {
                override fun onIncomingOffer(offer: QuickShareEngine.IncomingTransferOffer): Boolean = true
                override fun onSessionCompleted(result: QuickShareEngine.ServerSessionResult) {
                    serverResultRef.set(result)
                    doneLatch.countDown()
                }
            }
        )

        try {
            val payload = "https://example.com/share?q=glidedrop&v=1"
            val result = QuickShareEngine.send(
                host = "127.0.0.1",
                port = server.boundPort,
                senderName = "Sender",
                texts = listOf(QuickShareEngine.OutgoingTextItem(payload))
            )
            assertEquals(QuickShareEngine.TransferStatus.COMPLETED, result.status)
            assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
            val sResult = serverResultRef.get()
            assertNotNull(sResult)
            assertEquals(QuickShareEngine.TransferStatus.COMPLETED, sResult.status)
            assertEquals(result.pinCode, sResult.pinCode)
            assertEquals(1, sResult.receivedTexts.size)
            assertEquals(payload, sResult.receivedTexts[0].text)
            assertEquals(QuickShareWireProto.TextType.URL, sResult.receivedTexts[0].textType)
        } finally {
            server.close()
            downloadsDir.deleteRecursively()
        }
    }

    @Test
    fun loopbackDeclineCancelAndBindFallback() {
        val tempRoot = Files.createTempDirectory("qs-decline-test-").toFile()
        val downloadsDir = File(tempRoot, "downloads").apply { mkdirs() }
        val sampleFile = File(tempRoot, "sample.txt").apply { writeText("hello quickshare") }

        // Occupy a port to verify BindException ephemeral fallback
        val blocker = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val occupiedPort = blocker.localPort

        val declineLatch = CountDownLatch(1)
        val cancelLatch = CountDownLatch(1)
        val rejectNext = AtomicBoolean(true)
        val serverResultRef = AtomicReference<QuickShareEngine.ServerSessionResult>()
        val cancelResultRef = AtomicReference<QuickShareEngine.ServerSessionResult>()
        val cancelSignal = AtomicBoolean(false)

        val server = QuickShareEngine.QuickShareServer(
            deviceName = "Fallback Receiver",
            downloadsDir = downloadsDir,
            requestedPort = occupiedPort,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            allowEphemeralFallback = true,
            listener = object : QuickShareEngine.ServerListener {
                override fun onIncomingOffer(offer: QuickShareEngine.IncomingTransferOffer): Boolean {
                    return !rejectNext.get()
                }

                override fun onSessionCompleted(result: QuickShareEngine.ServerSessionResult) {
                    if (rejectNext.get()) {
                        serverResultRef.set(result)
                        declineLatch.countDown()
                    } else {
                        cancelResultRef.set(result)
                        cancelLatch.countDown()
                    }
                }
            }
        )

        try {
            assertNotEquals(occupiedPort, server.boundPort)
            assertTrue(server.boundPort > 0)

            // 1. Server declines offer
            val declinedSend = QuickShareEngine.send(
                host = "127.0.0.1",
                port = server.boundPort,
                senderName = "Declined Client",
                files = listOf(QuickShareEngine.OutgoingFileItem(sampleFile))
            )
            assertEquals(QuickShareEngine.TransferStatus.DECLINED, declinedSend.status)
            assertTrue(declineLatch.await(10, TimeUnit.SECONDS))
            assertEquals(QuickShareEngine.TransferStatus.DECLINED, serverResultRef.get()?.status)
            assertEquals(0, downloadsDir.listFiles().orEmpty().size)

            // 2. Client cancels right after PIN confirmation before Introduction
            rejectNext.set(false)
            val cancelledSend = QuickShareEngine.send(
                host = "127.0.0.1",
                port = server.boundPort,
                senderName = "Cancelling Client",
                files = listOf(QuickShareEngine.OutgoingFileItem(sampleFile)),
                cancelSignal = cancelSignal,
                listener = object : QuickShareEngine.ClientListener {
                    override fun onPinReady(pinCode: String) {
                        cancelSignal.set(true)
                    }
                }
            )
            assertEquals(QuickShareEngine.TransferStatus.CANCELLED, cancelledSend.status)
            assertTrue(cancelLatch.await(10, TimeUnit.SECONDS))
            assertEquals(QuickShareEngine.TransferStatus.CANCELLED, cancelResultRef.get()?.status)
            assertEquals(0, downloadsDir.listFiles().orEmpty().size)
        } finally {
            server.close()
            blocker.close()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun clientToleratesReversedPairedKeyResultBeforePairedKeyEncryption() {
        val downloadsDir = Files.createTempDirectory("qs-reversed-pkr-").toFile()
        val serverSock = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val receivedTexts = CopyOnWriteArrayList<String>()
        val serverErr = AtomicReference<Throwable?>(null)
        val serverThread = Thread {
            try {
                serverSock.accept().use { sock ->
                    val input = java.io.DataInputStream(sock.getInputStream())
                    val output = java.io.DataOutputStream(sock.getOutputStream())
                    fun readPkt(): ByteArray {
                        val len = input.readInt()
                        val b = ByteArray(len)
                        input.readFully(b)
                        return b
                    }
                    fun writePkt(b: ByteArray) {
                        output.writeInt(b.size)
                        output.write(b)
                        output.flush()
                    }
                    NearbyConnectionsProto.decodeOfflineFrame(readPkt())
                    val ukey = QuickShareUkey2.ServerHandshake()
                    writePkt(ukey.handleClientInit(readPkt()))
                    val hs = ukey.handleClientFinish(readPkt())
                    NearbyConnectionsProto.decodeOfflineFrame(readPkt())
                    writePkt(
                        NearbyConnectionsProto.encodeOfflineFrame(
                            NearbyConnectionsProto.OfflineFrame(
                                frameType = NearbyConnectionsProto.FrameType.CONNECTION_RESPONSE,
                                connectionResponse = NearbyConnectionsProto.ConnectionResponseFrame(
                                    status = 0,
                                    response = NearbyConnectionsProto.ResponseStatus.ACCEPT
                                )
                            )
                        )
                    )
                    fun sendSharing(frame: QuickShareWireProto.SharingFrame, pid: Long) {
                        val body = QuickShareWireProto.encodeFrame(frame)
                        val off = NearbyConnectionsProto.OfflineFrame(
                            frameType = NearbyConnectionsProto.FrameType.PAYLOAD_TRANSFER,
                            payloadTransfer = NearbyConnectionsProto.PayloadTransferFrame(
                                packetType = NearbyConnectionsProto.PacketType.DATA,
                                payloadHeader = NearbyConnectionsProto.PayloadHeader(
                                    id = pid,
                                    type = NearbyConnectionsProto.PayloadType.BYTES,
                                    totalSize = body.size.toLong()
                                ),
                                payloadChunk = NearbyConnectionsProto.PayloadChunk(
                                    flags = NearbyConnectionsProto.PayloadChunk.FLAG_LAST_CHUNK,
                                    offset = 0L,
                                    body = body,
                                    index = 0
                                )
                            )
                        )
                        writePkt(hs.context.encodeMessageToPeer(NearbyConnectionsProto.encodeOfflineFrame(off)))
                    }
                    // Client PairedKeyEncryption
                    NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt()))
                    // Send PAIRED_KEY_RESULT BEFORE PAIRED_KEY_ENCRYPTION (tests real-world ordering tolerance)
                    sendSharing(
                        QuickShareWireProto.SharingFrame(
                            type = QuickShareWireProto.FrameType.PAIRED_KEY_RESULT,
                            pairedKeyResult = QuickShareWireProto.PairedKeyResultFrame(
                                status = QuickShareWireProto.PairedKeyStatus.UNABLE
                            )
                        ),
                        101L
                    )
                    sendSharing(
                        QuickShareWireProto.SharingFrame(
                            type = QuickShareWireProto.FrameType.PAIRED_KEY_ENCRYPTION,
                            pairedKeyEncryption = QuickShareWireProto.PairedKeyEncryptionFrame(ByteArray(72), ByteArray(0))
                        ),
                        102L
                    )
                    // Read client PAIRED_KEY_RESULT & INTRODUCTION
                    NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt()))
                    val introOffline = NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt()))
                    val intro = QuickShareWireProto.decodeFrame(introOffline.payloadTransfer!!.payloadChunk!!.body)
                    assertEquals(1, intro.introduction!!.textMetadata.size)
                    // Accept introduction
                    sendSharing(
                        QuickShareWireProto.SharingFrame(
                            type = QuickShareWireProto.FrameType.RESPONSE,
                            connectionResponse = QuickShareWireProto.ConnectionResponseFrame(
                                status = QuickShareWireProto.ResponseStatus.ACCEPT
                            )
                        ),
                        103L
                    )
                    // Read text payload & trailing DISCONNECTION frame
                    val textOffline = NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt()))
                    receivedTexts.add(String(textOffline.payloadTransfer!!.payloadChunk!!.body, StandardCharsets.UTF_8))
                    val discOffline = NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt()))
                    assertEquals(NearbyConnectionsProto.FrameType.DISCONNECTION, discOffline.frameType)
                }
            } catch (t: Throwable) {
                serverErr.set(t)
            }
        }.apply { isDaemon = true; start() }

        try {
            val res = QuickShareEngine.send(
                host = "127.0.0.1",
                port = serverSock.localPort,
                senderName = "TestPhone",
                texts = listOf(QuickShareEngine.OutgoingTextItem("hello quickshare"))
            )
            serverThread.join(5_000)
            assertEquals(null, serverErr.get())
            assertEquals(QuickShareEngine.TransferStatus.COMPLETED, res.status)
            assertEquals(listOf("hello quickshare"), receivedTexts.toList())
        } finally {
            runCatching { serverSock.close() }
            downloadsDir.deleteRecursively()
        }
    }

    @Test
    fun nearbyBleAdvertisementBloomFilterAndGattWrapperDecodeLivePacket() {
        // Exact wire bytes captured from live Android Quick Share BLE GATT advertisement
        val liveInner = byteArrayOf(
            0x23, 0xFC.toByte(), 0x9F.toByte(), 0x5E,
            0x54, 0x38, 0x41, 0x47, // endpointId "T8AG"
            0x1F, // endpointInfo len = 31
            0x22,
            0xE9.toByte(), 0x49, 0x67, 0xAF.toByte(), 0x2A, 0xCB.toByte(), 0xEE.toByte(), 0x1A,
            0x5D, 0x7B, 0xFC.toByte(), 0x32, 0x5B, 0xB6.toByte(), 0x31, 0x53,
            0x0D, // name len = 13
            'A'.code.toByte(), 'n'.code.toByte(), 'k'.code.toByte(), 'i'.code.toByte(), 't'.code.toByte(),
            '\''.code.toByte(), 's'.code.toByte(), ' '.code.toByte(), 'p'.code.toByte(), 'h'.code.toByte(),
            'o'.code.toByte(), 'n'.code.toByte(), 'e'.code.toByte(),
            0xE4.toByte(), 0xE2.toByte(), 0x6C, 0xE7.toByte(), 0x39, 0x4E, // BT MAC E4:E2:6C:E7:39:4E
            0x00, 0x00
        )
        val wrapped = NearbyBleProto.encodeGattWrapper(liveInner)
        val headerBytes = NearbyBleProto.encodeHeader(numSlots = 1, advertisementBytes = wrapped, psm = 0)
        val header = NearbyBleProto.decodeHeader(headerBytes)!!
        assertEquals(2, header.version)
        assertEquals(1, header.numSlots)
        assertTrue(NearbyBleProto.bloomPossiblyContains(header.serviceIdBloomFilter, NearbyBleProto.NEARBY_SHARING_SERVICE_ID))

        val decoded = NearbyBleProto.decodeNearbyShareBle(wrapped)!!
        assertEquals("T8AG", decoded.endpointId)
        assertEquals("Ankit's phone", decoded.endpointInfo.deviceName)
        assertEquals(QuickShareMdns.DeviceType.PHONE, decoded.endpointInfo.deviceType)
        assertTrue(decoded.endpointInfo.visible)
        assertEquals("E4:E2:6C:E7:39:4E", decoded.bluetoothMac)
    }

    @Test
    fun bandwidthUpgradeNegotiationSwitchesStreamMidSessionAndCompletesTransfer() {
        val controlSock = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val upgradeSock = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val receivedTexts = CopyOnWriteArrayList<String>()
        val serverErr = AtomicReference<Throwable?>(null)
        val serverThread = Thread {
            try {
                controlSock.accept().use { prior ->
                    val pIn = java.io.DataInputStream(prior.getInputStream())
                    val pOut = java.io.DataOutputStream(prior.getOutputStream())
                    fun readPkt(inp: java.io.DataInputStream): ByteArray {
                        val len = inp.readInt()
                        val b = ByteArray(len)
                        inp.readFully(b)
                        return b
                    }
                    fun writePkt(out: java.io.DataOutputStream, b: ByteArray) {
                        out.writeInt(b.size)
                        out.write(b)
                        out.flush()
                    }

                    val req = NearbyConnectionsProto.decodeOfflineFrame(readPkt(pIn))
                    assertTrue(req.connectionRequest!!.mediums.contains(NearbyConnectionsProto.Medium.WIFI_HOTSPOT.code))
                    val ukey = QuickShareUkey2.ServerHandshake()
                    writePkt(pOut, ukey.handleClientInit(readPkt(pIn)))
                    val hs = ukey.handleClientFinish(readPkt(pIn))
                    NearbyConnectionsProto.decodeOfflineFrame(readPkt(pIn))
                    writePkt(
                        pOut,
                        NearbyConnectionsProto.encodeOfflineFrame(
                            NearbyConnectionsProto.OfflineFrame(
                                frameType = NearbyConnectionsProto.FrameType.CONNECTION_RESPONSE,
                                connectionResponse = NearbyConnectionsProto.ConnectionResponseFrame(
                                    status = 0,
                                    response = NearbyConnectionsProto.ResponseStatus.ACCEPT
                                )
                            )
                        )
                    )

                    fun sendEncSharing(out: java.io.DataOutputStream, frame: QuickShareWireProto.SharingFrame, pid: Long) {
                        val body = QuickShareWireProto.encodeFrame(frame)
                        val off = NearbyConnectionsProto.OfflineFrame(
                            frameType = NearbyConnectionsProto.FrameType.PAYLOAD_TRANSFER,
                            payloadTransfer = NearbyConnectionsProto.PayloadTransferFrame(
                                packetType = NearbyConnectionsProto.PacketType.DATA,
                                payloadHeader = NearbyConnectionsProto.PayloadHeader(
                                    id = pid,
                                    type = NearbyConnectionsProto.PayloadType.BYTES,
                                    totalSize = body.size.toLong()
                                ),
                                payloadChunk = NearbyConnectionsProto.PayloadChunk(
                                    flags = NearbyConnectionsProto.PayloadChunk.FLAG_LAST_CHUNK,
                                    offset = 0L,
                                    body = body,
                                    index = 0
                                )
                            )
                        )
                        writePkt(out, hs.context.encodeMessageToPeer(NearbyConnectionsProto.encodeOfflineFrame(off)))
                    }

                    // PairedKey exchange on prior control stream
                    NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt(pIn)))
                    sendEncSharing(
                        pOut,
                        QuickShareWireProto.SharingFrame(
                            type = QuickShareWireProto.FrameType.PAIRED_KEY_ENCRYPTION,
                            pairedKeyEncryption = QuickShareWireProto.PairedKeyEncryptionFrame(ByteArray(72), ByteArray(0))
                        ),
                        201L
                    )
                    NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt(pIn)))
                    sendEncSharing(
                        pOut,
                        QuickShareWireProto.SharingFrame(
                            type = QuickShareWireProto.FrameType.PAIRED_KEY_RESULT,
                            pairedKeyResult = QuickShareWireProto.PairedKeyResultFrame(
                                status = QuickShareWireProto.PairedKeyStatus.UNABLE
                            )
                        ),
                        202L
                    )

                    // Client sends Introduction on prior stream; server initiates Hotspot BWU before ACCEPT
                    val introOffline = NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt(pIn)))
                    assertEquals(1, QuickShareWireProto.decodeFrame(introOffline.payloadTransfer!!.payloadChunk!!.body).introduction!!.textMetadata.size)

                    val upAvailable = NearbyConnectionsProto.OfflineFrame(
                        frameType = NearbyConnectionsProto.FrameType.BANDWIDTH_UPGRADE_NEGOTIATION,
                        bandwidthUpgradeNegotiation = NearbyConnectionsProto.BandwidthUpgradeNegotiationFrame(
                            eventType = NearbyConnectionsProto.BwuEventType.UPGRADE_PATH_AVAILABLE,
                            upgradePathInfo = NearbyConnectionsProto.UpgradePathInfo(
                                medium = NearbyConnectionsProto.Medium.WIFI_HOTSPOT.code,
                                wifiHotspotCredentials = NearbyConnectionsProto.WifiCredentials(
                                    ssid = "DIRECT-QS-Test",
                                    password = "password123",
                                    port = upgradeSock.localPort,
                                    gateway = "127.0.0.1"
                                ),
                                supportsClientIntroductionAck = true
                            )
                        )
                    )
                    writePkt(pOut, hs.context.encodeMessageToPeer(NearbyConnectionsProto.encodeOfflineFrame(upAvailable)))

                    upgradeSock.accept().use { upgraded ->
                        val uIn = java.io.DataInputStream(upgraded.getInputStream())
                        val uOut = java.io.DataOutputStream(upgraded.getOutputStream())
                        val ci = NearbyConnectionsProto.decodeOfflineFrame(readPkt(uIn))
                        assertEquals(NearbyConnectionsProto.BwuEventType.CLIENT_INTRODUCTION, ci.bandwidthUpgradeNegotiation!!.eventType)
                        writePkt(
                            uOut,
                            NearbyConnectionsProto.encodeOfflineFrame(
                                NearbyConnectionsProto.OfflineFrame(
                                    frameType = NearbyConnectionsProto.FrameType.BANDWIDTH_UPGRADE_NEGOTIATION,
                                    bandwidthUpgradeNegotiation = NearbyConnectionsProto.BandwidthUpgradeNegotiationFrame(
                                        eventType = NearbyConnectionsProto.BwuEventType.CLIENT_INTRODUCTION_ACK
                                    )
                                )
                            )
                        )
                        // Read client LAST_WRITE on prior channel, respond LAST_WRITE on prior channel
                        val clientLast = NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt(pIn)))
                        assertEquals(NearbyConnectionsProto.BwuEventType.LAST_WRITE_TO_PRIOR_CHANNEL, clientLast.bandwidthUpgradeNegotiation!!.eventType)
                        writePkt(
                            pOut,
                            hs.context.encodeMessageToPeer(
                                NearbyConnectionsProto.encodeOfflineFrame(
                                    NearbyConnectionsProto.OfflineFrame(
                                        frameType = NearbyConnectionsProto.FrameType.BANDWIDTH_UPGRADE_NEGOTIATION,
                                        bandwidthUpgradeNegotiation = NearbyConnectionsProto.BandwidthUpgradeNegotiationFrame(
                                            eventType = NearbyConnectionsProto.BwuEventType.LAST_WRITE_TO_PRIOR_CHANNEL
                                        )
                                    )
                                )
                            )
                        )
                        // Read SAFE_TO_CLOSE_PRIOR_CHANNEL on upgraded socket, then send ACCEPT + read payload
                        val safe = NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt(uIn)))
                        assertEquals(NearbyConnectionsProto.BwuEventType.SAFE_TO_CLOSE_PRIOR_CHANNEL, safe.bandwidthUpgradeNegotiation!!.eventType)

                        sendEncSharing(
                            uOut,
                            QuickShareWireProto.SharingFrame(
                                type = QuickShareWireProto.FrameType.RESPONSE,
                                connectionResponse = QuickShareWireProto.ConnectionResponseFrame(
                                    status = QuickShareWireProto.ResponseStatus.ACCEPT
                                )
                            ),
                            203L
                        )
                        val textFrame = NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt(uIn)))
                        receivedTexts.add(String(textFrame.payloadTransfer!!.payloadChunk!!.body, StandardCharsets.UTF_8))
                        val discFrame = NearbyConnectionsProto.decodeOfflineFrame(hs.context.decodeMessageFromPeer(readPkt(uIn)))
                        assertEquals(NearbyConnectionsProto.FrameType.DISCONNECTION, discFrame.frameType)
                    }
                }
            } catch (t: Throwable) {
                serverErr.set(t)
            }
        }.apply { isDaemon = true; start() }

        try {
            val clientSock = java.net.Socket("127.0.0.1", controlSock.localPort)
            val initConn = object : QuickShareEngine.TransportConnection {
                override val input = java.io.DataInputStream(clientSock.getInputStream())
                override val output = java.io.DataOutputStream(clientSock.getOutputStream())
                override fun close() = clientSock.close()
            }
            val res = QuickShareEngine.sendOverConnection(
                connection = initConn,
                senderName = "TestPhone",
                texts = listOf(QuickShareEngine.OutgoingTextItem("bwu-upgraded-payload")),
                offeredMediums = listOf(NearbyConnectionsProto.Medium.WIFI_HOTSPOT.code, NearbyConnectionsProto.Medium.BLUETOOTH.code),
                upgradeHandler = QuickShareEngine.BandwidthUpgradeHandler { info ->
                    assertEquals(NearbyConnectionsProto.Medium.WIFI_HOTSPOT.code, info.medium)
                    val s = java.net.Socket("127.0.0.1", info.wifiHotspotCredentials!!.port)
                    object : QuickShareEngine.TransportConnection {
                        override val input = java.io.DataInputStream(s.getInputStream())
                        override val output = java.io.DataOutputStream(s.getOutputStream())
                        override fun close() = s.close()
                    }
                }
            )
            serverThread.join(5_000)
            assertEquals(null, serverErr.get())
            assertEquals(QuickShareEngine.TransferStatus.COMPLETED, res.status)
            assertEquals(listOf("bwu-upgraded-payload"), receivedTexts.toList())
        } finally {
            runCatching { controlSock.close() }
            runCatching { upgradeSock.close() }
        }
    }

    @Test
    fun cancelActiveIncomingSessionsAbortsTransferAndCleansPartFiles() {
        val tempRoot = Files.createTempDirectory("qs-rx-cancel-test-").toFile()
        val downloadsDir = File(tempRoot, "downloads").apply { mkdirs() }
        val payloadFile = File(tempRoot, "large.bin").apply {
            val bytes = ByteArray(1024 * 1024) // 1 MiB across multiple 64 KiB chunks
            SecureRandom().nextBytes(bytes)
            writeBytes(bytes)
        }

        val firstChunkLatch = CountDownLatch(1)
        val allowCancelLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(1)
        val serverResultRef = AtomicReference<QuickShareEngine.ServerSessionResult>()
        val cancelledRef = AtomicBoolean(false)

        val server = QuickShareEngine.QuickShareServer(
            deviceName = "Cancel Rx Server",
            downloadsDir = downloadsDir,
            requestedPort = 0,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            listener = object : QuickShareEngine.ServerListener {
                override fun onIncomingOffer(offer: QuickShareEngine.IncomingTransferOffer): Boolean = true

                override fun onProgress(sessionId: String, progress: QuickShareEngine.TransferProgress) {
                    if (progress.bytesTransferred > 0L && cancelledRef.compareAndSet(false, true)) {
                        firstChunkLatch.countDown()
                        allowCancelLatch.await(5, TimeUnit.SECONDS)
                    }
                }

                override fun onSessionCompleted(result: QuickShareEngine.ServerSessionResult) {
                    serverResultRef.set(result)
                    doneLatch.countDown()
                }
            }
        )

        try {
            val sendResultRef = AtomicReference<QuickShareEngine.SendResult>()
            val senderThread = Thread {
                sendResultRef.set(
                    QuickShareEngine.send(
                        host = "127.0.0.1",
                        port = server.boundPort,
                        senderName = "Sender",
                        files = listOf(QuickShareEngine.OutgoingFileItem(payloadFile)),
                        chunkSizeBytes = 64 * 1024
                    )
                )
            }.apply { isDaemon = true; start() }

            assertTrue("Server never received first chunk", firstChunkLatch.await(10, TimeUnit.SECONDS))
            val cancelledCount = server.cancelActiveIncomingSessions()
            assertTrue("Expected at least one active session cancelled", cancelledCount >= 1)
            allowCancelLatch.countDown()

            assertTrue("Server session did not complete", doneLatch.await(10, TimeUnit.SECONDS))
            senderThread.join(10_000)

            assertEquals(QuickShareEngine.TransferStatus.CANCELLED, serverResultRef.get()?.status)
            assertNotEquals(QuickShareEngine.TransferStatus.COMPLETED, sendResultRef.get()?.status)
            assertFalse(File(downloadsDir, "large.bin").exists())
            assertEquals(0, downloadsDir.listFiles { _, name -> name.endsWith(".part") }.orEmpty().size)
        } finally {
            allowCancelLatch.countDown()
            server.close()
            tempRoot.deleteRecursively()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
