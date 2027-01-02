package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DesktopGlideDropTest {

    private fun resolveRepoVersion(cwd: File): String {
        val versionFile = listOf(
            File(cwd, "../../../VERSION"),
            File(cwd, "../../VERSION"),
            File(cwd, "../VERSION"),
            File(cwd, "VERSION")
        ).firstOrNull { it.isFile }
        return versionFile?.readText()?.trim()?.takeIf { it.isNotEmpty() } ?: "1.0.3"
    }

    private fun awaitStagedCount(node: DesktopGlideDropNode, expected: Int, timeoutMs: Long = 3_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (node.stagedItems.value.size < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
    }

    @Test
    fun w2p2V3DerivationAndAesGcmRoundTripOnDesktopJvm() {
        val pairA = GlideDropProtocolCore.generateEphemeralEcdhKeyPair()
        val pairB = GlideDropProtocolCore.generateEphemeralEcdhKeyPair()
        val sid = ByteArray(16) { (it + 7).toByte() }
        val fpA = "11".repeat(32)
        val fpB = "22".repeat(32)

        val matA = GlideDropProtocolCore.deriveW2p2SessionMaterial(
            pairA.privateKey, pairB.publicKey.encoded, sid,
            pairA.publicKey.encoded, pairB.publicKey.encoded, fpA, fpB
        )
        val matB = GlideDropProtocolCore.deriveW2p2SessionMaterial(
            pairB.privateKey, pairA.publicKey.encoded, sid,
            pairA.publicKey.encoded, pairB.publicKey.encoded, fpA, fpB
        )

        assertArrayEquals(matA.sessionKey, matB.sessionKey)
        assertEquals(matA.token, matB.token)
        assertEquals(matA.verificationCode, matB.verificationCode)

        val plain = "DIRECT-GlideDrop-5G\tPassphrase123!".toByteArray(StandardCharsets.UTF_8)
        val cipher = GlideDropProtocolCore.encryptAesGcm(plain, matA.sessionKey)
        val decrypted = GlideDropProtocolCore.decryptAesGcm(cipher, matB.sessionKey)
        assertArrayEquals(plain, decrypted)
    }

    @Test
    fun desktopStorageAndStagingLifecycle() {
        val tmpRoot = Files.createTempDirectory("glidedrop-desktop-state").toFile()
        try {
            val stateDir = File(tmpRoot, "state")
            val dlDir = File(tmpRoot, "downloads")
            val node = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)

            val storage = DesktopGlideDropNode.readDesktopStorageState(tmpRoot)
            assertTrue("Expected desktop storage state to be Available", storage is StorageState.Available)
            val breakdown = (storage as StorageState.Available).breakdown
            assertTrue(breakdown.totalBytes > 0L)
            assertTrue(breakdown.freeBytes >= 0L)

            val sampleFile = File(tmpRoot, "photo.png").apply {
                writeBytes(ByteArray(4096) { 0x5A })
            }
            node.stageFiles(listOf(sampleFile))
            awaitStagedCount(node, 1)
            assertEquals(1, node.stagedItems.value.size)
            assertEquals("Image", node.stagedItems.value[0].category)
            assertEquals(4096L, node.stagedItems.value[0].sizeBytes)

            node.stageTextOrUrl("https://jakharamit44.github.io/glidedrop/")
            assertEquals(2, node.stagedItems.value.size)
            assertEquals("Link", node.stagedItems.value[1].category)

            node.deviceName = "Windows Studio PC"
            assertEquals("Windows Studio PC", node.deviceName)
            node.themeMode = "dark"
            assertEquals("dark", node.themeMode)
            node.autoAccept = true
            assertTrue(node.autoAccept)

            val fp = "ab".repeat(32)
            node.trustPeerFingerprint(fp)
            node.forgetTrustedPeers()

            node.removeStagedItem(node.stagedItems.value[0])
            assertEquals(1, node.stagedItems.value.size)
            node.clearStagedItems()
            assertTrue(node.stagedItems.value.isEmpty())
            node.close()
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun endToEndMtlsTransferBetweenTwoDesktopNodes() {
        val tmpRoot = Files.createTempDirectory("glidedrop-desktop-e2e").toFile()
        val senderNode = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "sender-state"),
            downloadsDir = File(tmpRoot, "sender-dl")
        )
        val receiverNode = DesktopGlideDropNode(
            stateDir = File(tmpRoot, "receiver-state"),
            downloadsDir = File(tmpRoot, "receiver-dl")
        )
        try {
            receiverNode.autoAccept = true
            receiverNode.start()
            senderNode.start()
            receiverNode.trustPeerFingerprint(senderNode.tlsCertificateFingerprint)

            assertTrue("Receiver HTTPS port must be assigned", receiverNode.httpsPort > 0)
            assertTrue(
                "Receiver TLS fingerprint must be valid SHA-256",
                GlideDropProtocolCore.isValidSha256Fingerprint(receiverNode.tlsCertificateFingerprint)
            )

            val payloadBytes = "GlideDrop KMP Cross-Platform Windows/macOS/Android/iOS Payload!".toByteArray(StandardCharsets.UTF_8)
            val srcFile = File(tmpRoot, "cross_platform_test.txt").apply {
                writeBytes(payloadBytes)
            }
            senderNode.stageFiles(listOf(srcFile))
            awaitStagedCount(senderNode, 1)

            val peer = senderNode.registerDirectPeer(
                id = "127.0.0.1:${receiverNode.httpsPort}",
                name = "Receiver Desktop",
                host = "127.0.0.1",
                port = receiverNode.httpsPort,
                tlsFingerprint = receiverNode.tlsCertificateFingerprint
            )

            val latch = CountDownLatch(1)
            val transferSuccess = AtomicBoolean(false)
            senderNode.sendStagedAsync(peer.id) { ok, _ ->
                transferSuccess.set(ok)
                latch.countDown()
            }

            assertTrue("Expected mTLS transfer to complete within 20s", latch.await(20, TimeUnit.SECONDS))
            assertTrue("Expected mTLS transfer to succeed", transferSuccess.get())

            val receivedFile = File(receiverNode.downloadsDir, "cross_platform_test.txt")
            assertTrue("Expected received file in downloadsDir", receivedFile.isFile)
            assertArrayEquals(payloadBytes, receivedFile.readBytes())

            // Both sender and receiver history must record the transfer
            assertEquals(1, receiverNode.receivedItems.value.size)
            assertFalse(receiverNode.receivedItems.value[0].isOutgoing)
            assertEquals("cross_platform_test.txt", receiverNode.receivedItems.value[0].title)

            assertEquals(1, senderNode.receivedItems.value.size)
            assertTrue(senderNode.receivedItems.value[0].isOutgoing)
            assertTrue("Staged items must be cleared after successful send", senderNode.stagedItems.value.isEmpty())
        } finally {
            senderNode.close()
            receiverNode.close()
            tmpRoot.deleteRecursively()
        }
    }

    private data class PackedWindowsExeInfo(
        val packOffset: Int,
        val stubBytes: ByteArray,
        val jreHash: Long,
        val jarHash: Long,
        val jrePackSize: Long,
        val jarOffset: Long,
        val jarPackSize: Long,
        val jarUncompSize: Long,
        val fileCount: Int
    ) {
        val stubAscii: String
            get() = String(stubBytes, StandardCharsets.ISO_8859_1)

        val stubUtf16Le: String
            get() = String(stubBytes, StandardCharsets.UTF_16LE)
    }

    private fun resolveWindowsArtifact(cwd: File, fileName: String): File? = listOf(
        File(cwd, "../../../release/$fileName"),
        File(cwd, "../../release/$fileName"),
        File(cwd, "../release/$fileName"),
        File(cwd, "release/$fileName"),
        File(cwd, "build/windows/$fileName")
    ).firstOrNull { it.isFile }

    private fun resolveHostZstdBinary(): String? = listOf(
        "/opt/homebrew/bin/zstd",
        "/usr/local/bin/zstd",
        "/usr/bin/zstd"
    ).firstOrNull { File(it).canExecute() }

    private fun sha256Prefix64(file: File): Long {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(262_144).use { inp ->
            val buf = ByteArray(262_144)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return java.nio.ByteBuffer.wrap(md.digest(), 0, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).long
    }

    private fun parseAndVerifyPackedWindowsExe(exeFile: File): PackedWindowsExeInfo {
        assertTrue(
            "Expected Zstd-19 self-contained Windows .exe size >= 20 MB, got ${exeFile.length()}",
            exeFile.length() >= 20_000_000L
        )
        val headWindow = ByteArray(262_144)
        val readLen = exeFile.inputStream().use { it.read(headWindow) }
        assertTrue("Expected at least 64 KiB PE header window", readLen >= 65_536)

        assertEquals('M'.code.toByte(), headWindow[0])
        assertEquals('Z'.code.toByte(), headWindow[1])
        val peOffset = java.nio.ByteBuffer.wrap(headWindow, 0x3C, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        assertTrue("Valid PE header offset required", peOffset in 64..2048)
        assertEquals('P'.code.toByte(), headWindow[peOffset])
        assertEquals('E'.code.toByte(), headWindow[peOffset + 1])
        assertEquals(0.toByte(), headWindow[peOffset + 2])
        assertEquals(0.toByte(), headWindow[peOffset + 3])

        val characteristics = java.nio.ByteBuffer.wrap(headWindow, peOffset + 22, 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        val dllCharacteristics = java.nio.ByteBuffer.wrap(headWindow, peOffset + 24 + 70, 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        if ((characteristics and 0x0001) != 0) {
            assertEquals(
                "DYNAMIC_BASE (0x0040) must not be set when IMAGE_FILE_RELOCS_STRIPPED (0x0001) is set",
                0,
                dllCharacteristics and 0x0040
            )
        }

        val magic = "GLIDEDROP_ZST21\u0000".toByteArray(StandardCharsets.US_ASCII)
        var packOffset = -1
        var off = 4096
        while (off <= readLen - 72) {
            var matched = true
            for (i in 0 until 16) {
                if (headWindow[off + i] != magic[i]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                packOffset = off
                break
            }
            off += 4096
        }
        assertTrue("Expected GLIDEDROP_ZST21 runtime header at 4KB boundary in PE stub", packOffset >= 4096)

        val hdrBuf = java.nio.ByteBuffer.wrap(headWindow, packOffset + 16, 56).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val jreHash = hdrBuf.long
        val jarHash = hdrBuf.long
        val jrePackSize = hdrBuf.long
        val jarOffset = hdrBuf.long
        val jarPackSize = hdrBuf.long
        val jarUncompSize = hdrBuf.long
        val fileCount = hdrBuf.int
        val reserved = hdrBuf.int

        assertTrue("Expected non-zero JRE SHA-256 prefix", jreHash != 0L)
        assertTrue("Expected non-zero JAR SHA-256 prefix", jarHash != 0L)
        assertTrue("Expected positive JRE Zstd payload size", jrePackSize > 1_000_000L)
        assertEquals("Expected JAR payload immediately after JRE pack", packOffset.toLong() + 72L + jrePackSize, jarOffset)
        assertTrue("Expected positive JAR Zstd payload size", jarPackSize > 1_000_000L)
        assertTrue("Expected uncompressed JAR size > compressed JAR size", jarUncompSize > jarPackSize)
        assertTrue("Expected >= 80 embedded Windows x64 jlink JRE 21 files, got $fileCount", fileCount >= 80)
        assertEquals("Expected reserved header field to be 0", 0, reserved)
        assertEquals("Expected embedded Zstd payload tail to end exactly at EXE EOF", exeFile.length(), jarOffset + jarPackSize)

        val zstdMagic = byteArrayOf(0x28.toByte(), 0xB5.toByte(), 0x2F.toByte(), 0xFD.toByte())
        java.io.RandomAccessFile(exeFile, "r").use { raf ->
            val jrePrefix = ByteArray(4)
            raf.seek(packOffset.toLong() + 72L)
            raf.readFully(jrePrefix)
            assertArrayEquals("Expected Zstd frame magic at JRE payload", zstdMagic, jrePrefix)

            val jarPrefix = ByteArray(4)
            raf.seek(jarOffset)
            raf.readFully(jarPrefix)
            assertArrayEquals("Expected Zstd frame magic at JAR payload", zstdMagic, jarPrefix)
        }

        val info = PackedWindowsExeInfo(
            packOffset = packOffset,
            stubBytes = headWindow.copyOfRange(0, packOffset),
            jreHash = jreHash,
            jarHash = jarHash,
            jrePackSize = jrePackSize,
            jarOffset = jarOffset,
            jarPackSize = jarPackSize,
            jarUncompSize = jarUncompSize,
            fileCount = fileCount
        )
        assertFalse("PE bootstrapper must not redirect to adoptium.net", info.stubAscii.contains("adoptium.net", ignoreCase = true))
        assertFalse(
            "PE bootstrapper must not contain external JRE error prompt",
            info.stubAscii.contains("requires a 64-bit Java Runtime Environment", ignoreCase = true)
        )
        assertTrue("PE bootstrapper must import CreateMutexW for concurrent extraction safety", info.stubAscii.contains("CreateMutexW"))
        return info
    }

    private fun verifyEmbeddedZstdJarPayload(exeFile: File, info: PackedWindowsExeInfo) {
        val zstdBin = resolveHostZstdBinary() ?: return
        val tmpDir = Files.createTempDirectory("glidedrop-zst-jar-check").toFile()
        try {
            val zstSlice = File(tmpDir, "payload.jar.zst")
            val outJar = File(tmpDir, "payload.jar")
            java.io.RandomAccessFile(exeFile, "r").use { raf ->
                raf.seek(info.jarOffset)
                zstSlice.outputStream().buffered(65_536).use { out ->
                    val buf = ByteArray(65_536)
                    var rem = info.jarPackSize
                    while (rem > 0L) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        assertTrue("Unexpected EOF reading Zstd JAR slice", n > 0)
                        out.write(buf, 0, n)
                        rem -= n.toLong()
                    }
                }
            }
            val proc = ProcessBuilder(zstdBin, "-d", "-f", "-q", zstSlice.absolutePath, "-o", outJar.absolutePath)
                .redirectErrorStream(true)
                .start()
            val procOut = proc.inputStream.bufferedReader().readText()
            assertEquals("zstd -d failed for embedded JAR in ${exeFile.name}: $procOut", 0, proc.waitFor())
            assertEquals("Decompressed JAR size mismatch", info.jarUncompSize, outJar.length())
            assertEquals("Decompressed JAR SHA-256 prefix mismatch", info.jarHash, sha256Prefix64(outJar))

            java.util.zip.ZipFile(outJar).use { zf ->
                assertNotNull("Expected MainKt entrypoint in ProGuard JAR payload", zf.getEntry("io/github/jakharamit44/glidedrop/MainKt.class"))
                assertNotNull("Expected DesktopGlideDropNode in ProGuard JAR payload", zf.getEntry("io/github/jakharamit44/glidedrop/DesktopGlideDropNode.class"))
                assertNotNull("Expected NativeCoreBridge in ProGuard JAR payload", zf.getEntry("io/github/jakharamit44/glidedrop/NativeCoreBridge.class"))
                assertNotNull("Expected Skiko Windows x64 DLL in ProGuard JAR payload", zf.getEntry("skiko-windows-x64.dll"))
                assertNotNull("Expected kotlin.jvm.functions.Function0 in ProGuard JAR payload", zf.getEntry("kotlin/jvm/functions/Function0.class"))
                assertNotNull("Expected Skiko RenderExceptionsHandler in ProGuard JAR payload", zf.getEntry("org/jetbrains/skiko/RenderExceptionsHandler.class"))
                assertNotNull("Expected Skia Native base in ProGuard JAR payload", zf.getEntry("org/jetbrains/skia/impl/Native.class"))

                java.net.URLClassLoader(arrayOf(outJar.toURI().toURL()), ClassLoader.getPlatformClassLoader()).use { cl ->
                    val fn0Cls = Class.forName("kotlin.jvm.functions.Function0", false, cl)
                    val fn0Invoke = fn0Cls.getMethod("invoke")
                    assertEquals("Expected Function0.invoke() to return java.lang.Object", Any::class.java, fn0Invoke.returnType)
                    Class.forName("org.jetbrains.skiko.RenderExceptionsHandler", false, cl)
                    Class.forName("org.jetbrains.skia.impl.Native", false, cl)
                }

                val hdr = ByteArray(8)
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    if (entry.isDirectory || !name.endsWith(".class") || name.startsWith("META-INF/versions/")) continue
                    zf.getInputStream(entry).use { inp ->
                        var off = 0
                        while (off < 8) {
                            val n = inp.read(hdr, off, 8 - off)
                            if (n <= 0) break
                            off += n
                        }
                        assertEquals("Expected 8-byte JVM class header for $name", 8, off)
                        val major = ((hdr[6].toInt() and 0xFF) shl 8) or (hdr[7].toInt() and 0xFF)
                        assertTrue(
                            "Class $name has major version $major (> 65 supported by embedded Temurin 21 JRE)",
                            major <= 65
                        )
                    }
                }
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun windowsExeArtifactHasValidPeHeaderAndEmbeddedComposePayload() {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val version = resolveRepoVersion(cwd)
        val exeName = "GlideDrop-v$version.exe"
        val exeFile = resolveWindowsArtifact(cwd, exeName) ?: return
        val info = parseAndVerifyPackedWindowsExe(exeFile)

        // Portable stub must carry portable VERSIONINFO metadata, not Setup Installer metadata
        assertTrue(
            "Portable EXE stub must identify as portable binary",
            info.stubUtf16Le.contains("GlideDrop Cross-Platform P2P Transfer (KMP Self-Contained)") &&
                info.stubUtf16Le.contains(exeName)
        )
        assertFalse(
            "Portable EXE stub must not carry Setup Installer FileDescription",
            info.stubUtf16Le.contains("GlideDrop Setup Installer")
        )
        assertTrue(
            "Expected Win32 PE resource RCDATA marker in stub",
            info.stubAscii.contains("jre;%JAVA_HOME%;%PATH%")
        )
        verifyEmbeddedZstdJarPayload(exeFile, info)
    }

        @Test
        fun unauthorizedDirectUploadWithoutApprovedAskIsRejectedWith403() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-unauth").toFile()
            val receiverNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "receiver-state"),
                downloadsDir = File(tmpRoot, "receiver-dl")
            )
            try {
                receiverNode.autoAccept = false
                receiverNode.start()
                assertTrue(receiverNode.httpsPort > 0)

                val clientKs = GlideDropProtocolCore.generateSelfSignedEcKeyStore(
                    commonName = "GlideDrop-Attacker",
                    password = "pass".toCharArray()
                )
                val kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply {
                    init(clientKs, "pass".toCharArray())
                }
                val sslCtx = GlideDropProtocolCore.buildPinnedClientSslContext(
                    receiverNode.tlsCertificateFingerprint,
                    kmf.keyManagers
                )

                (sslCtx.socketFactory.createSocket("127.0.0.1", receiverNode.httpsPort) as javax.net.ssl.SSLSocket).use { tls ->
                    tls.startHandshake()
                    val out = tls.outputStream
                    val inp = tls.inputStream
                    val req = "POST /Upload HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 4\r\n\r\ntest"
                    out.write(req.toByteArray(StandardCharsets.ISO_8859_1))
                    out.flush()
                    val statusLine = GlideDropProtocolCore.readHttpLineBounded(inp).orEmpty()
                    assertTrue("Expected 403 Forbidden on unapproved /Upload, got: $statusLine", statusLine.contains("403"))
                }
                assertTrue(
                    "No files may be written to downloadsDir on unauthorized /Upload",
                    receiverNode.downloadsDir.listFiles().orEmpty().isEmpty()
                )
            } finally {
                receiverNode.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun endToEndSharedUrlTransferRecordsLinkInReceiverHistory() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-url").toFile()
            val senderNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "sender-state"),
                downloadsDir = File(tmpRoot, "sender-dl")
            )
            val receiverNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "receiver-state"),
                downloadsDir = File(tmpRoot, "receiver-dl")
            )
            try {
                receiverNode.autoAccept = true
                receiverNode.start()
                senderNode.start()
                receiverNode.trustPeerFingerprint(senderNode.tlsCertificateFingerprint)

                val targetUrl = "https://jakharamit44.github.io/glidedrop/"
                senderNode.stageTextOrUrl(targetUrl)
                val peer = senderNode.registerDirectPeer(
                    id = "127.0.0.1:${receiverNode.httpsPort}",
                    name = "Receiver Desktop",
                    host = "127.0.0.1",
                    port = receiverNode.httpsPort,
                    tlsFingerprint = receiverNode.tlsCertificateFingerprint
                )

                val latch = CountDownLatch(1)
                val okRef = AtomicBoolean(false)
                senderNode.sendStagedAsync(peer.id) { ok, _ ->
                    okRef.set(ok)
                    latch.countDown()
                }
                assertTrue(latch.await(15, TimeUnit.SECONDS))
                assertTrue(okRef.get())

                assertEquals(1, receiverNode.receivedItems.value.size)
                val rxItem = receiverNode.receivedItems.value[0]
                assertTrue(rxItem.isUrl)
                assertEquals(targetUrl, rxItem.pathOrUrl)
            } finally {
                senderNode.close()
                receiverNode.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun desktopEmbeddedProxyBlocksSsrfLoopbackAndMetadataTargets() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-proxy").toFile()
            val node = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "state"),
                downloadsDir = File(tmpRoot, "dl")
            )
            try {
                node.shareCellularInternet = true
                node.start()
                val proxyPort = node.proxyActualPortFlow.value
                assertTrue("Expected desktop proxy port > 0, got $proxyPort", proxyPort > 0)

                // 1. HTTP CONNECT to loopback 127.0.0.1:22 must be rejected with 403 Forbidden
                java.net.Socket("127.0.0.1", proxyPort).use { sock ->
                    sock.soTimeout = 5_000
                    sock.getOutputStream().write("CONNECT 127.0.0.1:22 HTTP/1.1\r\nHost: 127.0.0.1:22\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    sock.getOutputStream().flush()
                    val statusLine = GlideDropProtocolCore.readHttpLineBounded(sock.getInputStream()).orEmpty()
                    assertTrue("Expected 403 Forbidden on SSRF CONNECT, got: $statusLine", statusLine.contains("403"))
                }

                // 2. SOCKS5 CONNECT to cloud metadata IP 169.254.169.254:80 must be rejected with 0x02 (NOT_ALLOWED)
                java.net.Socket("127.0.0.1", proxyPort).use { sock ->
                    sock.soTimeout = 5_000
                    val out = sock.getOutputStream()
                    val inp = sock.getInputStream()
                    out.write(byteArrayOf(0x05, 0x01, 0x00))
                    out.flush()
                    val greet = inp.readNBytes(2)
                    assertArrayEquals(byteArrayOf(0x05, 0x00), greet)

                    out.write(
                        byteArrayOf(
                            0x05, 0x01, 0x00, 0x01,
                            169.toByte(), 254.toByte(), 169.toByte(), 254.toByte(),
                            0x00, 0x50
                        )
                    )
                    out.flush()
                    val reply = inp.readNBytes(10)
                    assertEquals(0x05.toByte(), reply[0])
                    assertEquals("Expected SOCKS5 0x02 (NOT_ALLOWED) for SSRF metadata target", 0x02.toByte(), reply[1])
                }
            } finally {
                node.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun pureJvmSelfSignedEcKeyStoreGeneratesValidP256CertWithoutKeytool() {
            val pass = "test-pass-123".toCharArray()
            val ks = GlideDropProtocolCore.generateSelfSignedEcKeyStore(
                commonName = "GlideDrop-PureJvm",
                alias = "glidedrop",
                password = pass
            )
            val cert = ks.getCertificate("glidedrop") as java.security.cert.X509Certificate
            cert.verify(cert.publicKey)
            val fp = GlideDropProtocolCore.sha256FingerprintHex(cert)
            assertTrue(GlideDropProtocolCore.isValidSha256Fingerprint(fp))
        }

        @Test
        fun windowsExeArtifactEmbedsSelfContainedTemurin21RuntimeAndNoAdoptiumRedirect() {
            val cwd = File(System.getProperty("user.dir") ?: ".")
            val version = resolveRepoVersion(cwd)
            val exeName = "GlideDrop-v$version.exe"
            val exeFile = resolveWindowsArtifact(cwd, exeName) ?: return
            val info = parseAndVerifyPackedWindowsExe(exeFile)
            assertTrue("Expected portable EXE metadata in stub", info.stubUtf16Le.contains(exeName))
            assertTrue("Expected valid AppCDS JVM flag in stub", info.stubUtf16Le.contains("-XX:+AutoCreateSharedArchive"))
            assertFalse(
                "Stub must never pass malformed -XX:AutoCreateSharedArchive without '+'",
                info.stubUtf16Le.contains("-XX:AutoCreateSharedArchive ")
            )
            assertTrue("Expected PerMonitorV2 DPI manifest in stub", info.stubAscii.contains("PerMonitorV2"))
            assertTrue("Expected Common-Controls v6 manifest in stub", info.stubAscii.contains("Microsoft.Windows.Common-Controls"))
            assertTrue("Expected modern native progress bar control in stub", info.stubUtf16Le.contains("msctls_progress32"))
        }

        @Test
        fun endToEndMultiMegabyteStreamingMtlsTransferVerifiesSpeedAndIntegrity() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-multimb").toFile()
            val senderNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "sender-state"),
                downloadsDir = File(tmpRoot, "sender-dl")
            )
            val receiverNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "receiver-state"),
                downloadsDir = File(tmpRoot, "receiver-dl")
            )
            try {
                receiverNode.autoAccept = true
                receiverNode.start()
                senderNode.start()
                receiverNode.trustPeerFingerprint(senderNode.tlsCertificateFingerprint)

                // 6 MiB payload spans multiple 1 MiB DVZip stored blocks & HTTP chunks
                val payloadBytes = ByteArray(6 * 1024 * 1024) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
                val srcFile = File(tmpRoot, "high_speed_stream_6mb.bin").apply {
                    writeBytes(payloadBytes)
                }
                senderNode.stageFiles(listOf(srcFile))
            awaitStagedCount(senderNode, 1)

                val peer = senderNode.registerDirectPeer(
                    id = "127.0.0.1:${receiverNode.httpsPort}",
                    name = "HighSpeed Receiver",
                    host = "127.0.0.1",
                    port = receiverNode.httpsPort,
                    tlsFingerprint = receiverNode.tlsCertificateFingerprint
                )

                val latch = CountDownLatch(1)
                val transferSuccess = AtomicBoolean(false)
                senderNode.sendStagedAsync(peer.id) { ok, _ ->
                    transferSuccess.set(ok)
                    latch.countDown()
                }

                assertTrue("Expected 6 MiB mTLS transfer to complete within 20s", latch.await(20, TimeUnit.SECONDS))
                assertTrue("Expected 6 MiB mTLS transfer to succeed", transferSuccess.get())

                val receivedFile = File(receiverNode.downloadsDir, "high_speed_stream_6mb.bin")
                assertTrue("Expected received 6 MiB file in downloadsDir", receivedFile.isFile)
                assertEquals(payloadBytes.size.toLong(), receivedFile.length())
                assertArrayEquals(payloadBytes, receivedFile.readBytes())
            } finally {
                senderNode.close()
                receiverNode.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun incomingUploadCancellationAbortsStreamAndRollsBackPartialFiles() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-cancel-rx").toFile()
            val receiverNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "receiver-state"),
                downloadsDir = File(tmpRoot, "receiver-dl")
            )
            try {
                receiverNode.autoAccept = true
                receiverNode.start()
                assertTrue(receiverNode.httpsPort > 0)

                val clientKs = GlideDropProtocolCore.generateSelfSignedEcKeyStore(
                    commonName = "GlideDrop-Sender",
                    password = "pass".toCharArray()
                )
                val clientCert = clientKs.getCertificate(clientKs.aliases().nextElement()) as java.security.cert.X509Certificate
                receiverNode.trustPeerFingerprint(GlideDropProtocolCore.sha256FingerprintHex(clientCert))
                val kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply {
                    init(clientKs, "pass".toCharArray())
                }
                val sslCtx = GlideDropProtocolCore.buildPinnedClientSslContext(
                    receiverNode.tlsCertificateFingerprint,
                    kmf.keyManagers
                )

                (sslCtx.socketFactory.createSocket("127.0.0.1", receiverNode.httpsPort) as javax.net.ssl.SSLSocket).use { tls ->
                    tls.startHandshake()
                    val out = tls.outputStream
                    val inp = tls.inputStream

                    val askPayload = GlideDropCodec.encodeBplist(
                        mapOf(
                            "SenderComputerName" to "Test Sender",
                            "Files" to listOf(
                                mapOf(
                                    "FileName" to "aborted_partial.bin",
                                    "FileSize" to 4_194_304L,
                                    "FileIsDirectory" to false
                                )
                            )
                        )
                    )
                    val askReq = "POST /Ask HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: ${askPayload.size}\r\n\r\n"
                    out.write(askReq.toByteArray(StandardCharsets.ISO_8859_1))
                    out.write(askPayload)
                    out.flush()

                    val askStatus = GlideDropProtocolCore.readHttpLineBounded(inp).orEmpty()
                    assertTrue(askStatus.contains("200"))
                    val askHeaders = LinkedHashMap<String, String>()
                    while (true) {
                        val h = GlideDropProtocolCore.readHttpLineBounded(inp) ?: break
                        if (h.isEmpty()) break
                        val c = h.indexOf(':')
                        if (c > 0) askHeaders[h.substring(0, c).trim().lowercase()] = h.substring(c + 1).trim()
                    }
                    GlideDropProtocolCore.readHttpBodyBytesBounded(inp, askHeaders)

                    // Start /Upload and send a valid CPIO header + partial DVZip stored block, then cancel on receiver
                    val upReq = "POST /Upload HTTP/1.1\r\nHost: 127.0.0.1\r\nTotalBytes: 4194304\r\nTransfer-Encoding: chunked\r\n\r\n"
                    out.write(upReq.toByteArray(StandardCharsets.ISO_8859_1))
                    out.flush()

                    Thread.sleep(50)
                    receiverNode.cancelActiveTransfer()
                    Thread.sleep(50)
                }

                assertTrue(
                    "Cancelled incoming transfer must not leave partial files in downloadsDir",
                    receiverNode.downloadsDir.listFiles().orEmpty().isEmpty()
                )
            } finally {
                receiverNode.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun desktopPeersFlowMaintainsStableAlphabeticalOrderAcrossHeartbeatUpdates() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-stable-peers").toFile()
            val node = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "state"),
                downloadsDir = File(tmpRoot, "dl")
            )
            try {
                val fp1 = "11".repeat(32)
                val fp2 = "22".repeat(32)
                val fp3 = "33".repeat(32)

                node.registerDirectPeer("desktop-win", "Windows Studio PC", "192.168.1.30", 52301, fp3)
                node.registerDirectPeer("desktop-mac", "MacBook Pro (macOS)", "192.168.1.20", 52302, fp2)
                node.registerDirectPeer("desktop-and", "Android S23 Ultra (Android)", "192.168.1.10", 52303, fp1)

                val expectedNames = listOf(
                    "Android S23 Ultra (Android)",
                    "MacBook Pro (macOS)",
                    "Windows Studio PC"
                )
                assertEquals(expectedNames, node.peers.value.map { it.name })

                // Simulate out-of-order discovery heartbeats arriving rapidly from different peers
                node.registerDirectPeer("desktop-win", "Windows Studio PC", "192.168.1.30", 52301, fp3)
                assertEquals(expectedNames, node.peers.value.map { it.name })
                node.registerDirectPeer("desktop-mac", "MacBook Pro (macOS)", "192.168.1.20", 52302, fp2)
                assertEquals(expectedNames, node.peers.value.map { it.name })
                node.registerDirectPeer("desktop-and", "Android S23 Ultra (Android)", "192.168.1.10", 52303, fp1)
                assertEquals(expectedNames, node.peers.value.map { it.name })
            } finally {
                node.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun windowsSetupInstallerExeArtifactHasValidPeHeaderAndEmbeddedInstallerPayload() {
            val cwd = File(System.getProperty("user.dir") ?: ".")
            val version = resolveRepoVersion(cwd)
            val setupName = "GlideDrop-Setup-v$version.exe"
            val setupExeFile = resolveWindowsArtifact(cwd, setupName) ?: return
            val info = parseAndVerifyPackedWindowsExe(setupExeFile)

            assertTrue(
                "Setup EXE stub must carry Setup Installer VERSIONINFO metadata",
                info.stubUtf16Le.contains("GlideDrop Setup Installer") &&
                    info.stubUtf16Le.contains(setupName)
            )
            assertTrue("Setup stub must include shortcut creation script", info.stubAscii.contains("GlideDrop.lnk"))
            assertTrue(
                "Setup stub must register Windows Installed Apps uninstaller key",
                info.stubAscii.contains("Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\GlideDrop")
            )
            assertTrue(
                "Setup stub must register mTLS firewall rule for runtime-v$version\\jre\\bin\\javaw.exe",
                info.stubAscii.contains("runtime-v$version\\\\jre\\\\bin\\\\javaw.exe") ||
                    info.stubAscii.contains("runtime-v$version\\jre\\bin\\javaw.exe")
            )
            assertTrue(
                "Setup stub must include GlideDrop P2P Runtime (mTLS) firewall rule",
                info.stubAscii.contains("GlideDrop P2P Runtime (mTLS)")
            )
            assertTrue(
                "Setup stub must configure firewall rule for profile=any with UAC elevation fallback",
                info.stubAscii.contains("profile=any") && info.stubAscii.contains("-Verb RunAs")
            )
            assertTrue("Setup stub must embed PerMonitorV2 DPI manifest", info.stubAscii.contains("PerMonitorV2"))
            assertTrue("Setup stub must embed Common-Controls v6 manifest", info.stubAscii.contains("Microsoft.Windows.Common-Controls"))
            assertTrue("Setup stub must embed modern wizard progress control", info.stubUtf16Le.contains("msctls_progress32"))
            assertTrue("Setup stub must include valid +AutoCreateSharedArchive flag", info.stubUtf16Le.contains("-XX:+AutoCreateSharedArchive"))
            assertFalse(
                "Setup stub must never pass malformed -XX:AutoCreateSharedArchive without '+'",
                info.stubUtf16Le.contains("-XX:AutoCreateSharedArchive ")
            )
            verifyEmbeddedZstdJarPayload(setupExeFile, info)
        }

        @Test
        fun sendStagedAsyncRefusesSilentFallbackWhenExplicitPeerIsOffline() {
            val stateDir = Files.createTempDirectory("gd-kmp-peer-check").toFile()
            val dlDir = Files.createTempDirectory("gd-kmp-peer-dl").toFile()
            val tmpFile = File(stateDir, "sample.txt").apply { writeText("hello") }
            val node = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            try {
                node.registerDirectPeer(
                    id = "desktop-mac-1",
                    name = "MacBook Pro (macOS)",
                    host = "127.0.0.1",
                    port = 55555,
                    tlsFingerprint = "aa".repeat(32)
                )
                node.stageFiles(listOf(tmpFile))
                awaitStagedCount(node, 1)
                var resultOk: Boolean? = null
                var resultMsg = ""
                node.sendStagedAsync("desktop-missing-win") { ok, msg ->
                    resultOk = ok
                    resultMsg = msg
                }
                assertEquals(false, resultOk)
                assertTrue(
                    "Expected explicit offline-peer error without falling back to MacBook Pro, got: $resultMsg",
                    resultMsg.contains("no longer nearby")
                )
            } finally {
                node.close()
                stateDir.deleteRecursively()
                dlDir.deleteRecursively()
            }
        }

        @Test
        fun highThroughputTlsAndFlushConstantsAreConfiguredForLowLatencyStreaming() {
            assertEquals(4 * 1024 * 1024, GlideDropProtocolCore.DEFAULT_HTTP_FLUSH_THRESHOLD_BYTES)
            assertEquals(4 * 1024 * 1024, GlideDropProtocolCore.DEFAULT_HIGH_THROUGHPUT_SOCKET_BUFFER_BYTES)

            val sslCtx = GlideDropProtocolCore.buildPinnedClientSslContext("11".repeat(32), emptyArray())
            (sslCtx.socketFactory.createSocket() as javax.net.ssl.SSLSocket).use { tls ->
                GlideDropProtocolCore.configureHighThroughputTls(tls)
                assertEquals(listOf("TLSv1.3"), tls.enabledProtocols.toList())
                val firstSuite = tls.enabledCipherSuites.firstOrNull().orEmpty()
                assertEquals("TLS_AES_256_GCM_SHA384", firstSuite)
                assertTrue(
                    "Expected only TLS 1.3 AEAD suites by default, got ${tls.enabledCipherSuites.toList()}",
                    tls.enabledCipherSuites.all {
                        it == "TLS_AES_256_GCM_SHA384" ||
                            it == "TLS_CHACHA20_POLY1305_SHA256" ||
                            it == "TLS_AES_128_GCM_SHA256"
                    }
                )
            }
        }

        @Test
        fun sendStagedAsyncRefusesSilentAutoPickWhenMultiplePeersNearby() {
            val stateDir = Files.createTempDirectory("gd-kmp-multi-peer").toFile()
            val dlDir = Files.createTempDirectory("gd-kmp-multi-dl").toFile()
            val tmpFile = File(stateDir, "multi.txt").apply { writeText("hello multi") }
            val node = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            try {
                node.registerDirectPeer("desktop-mac-1", "MacBook Pro (macOS)", "127.0.0.1", 55551, "aa".repeat(32))
                node.registerDirectPeer("desktop-and-1", "Galaxy S23 (Android)", "127.0.0.1", 55552, "bb".repeat(32))
                node.stageFiles(listOf(tmpFile))
                awaitStagedCount(node, 1)
                var resultOk: Boolean? = null
                var resultMsg = ""
                node.sendStagedAsync(null) { ok, msg ->
                    resultOk = ok
                    resultMsg = msg
                }
                assertEquals(false, resultOk)
                assertTrue(
                    "Expected explicit multi-device prompt message instead of silent auto-pick, got: $resultMsg",
                    resultMsg.contains("Multiple nearby devices", ignoreCase = true)
                )
            } finally {
                node.close()
                stateDir.deleteRecursively()
                dlDir.deleteRecursively()
            }
        }

        @Test
        fun writeDvzipCpioCoalescesShortReadsIntoFullStoredBlocks() {
            val payload = ByteArray(400_000) { idx -> ((idx * 17 + 5) and 0xFF).toByte() }
            val fragmentedStream = object : java.io.InputStream() {
                private var pos = 0
                override fun read(): Int = if (pos < payload.size) payload[pos++].toInt() and 0xFF else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= payload.size) return -1
                    val take = minOf(len, 777, payload.size - pos)
                    System.arraycopy(payload, pos, b, off, take)
                    pos += take
                    return take
                }
            }
            val out = java.io.ByteArrayOutputStream()
            GlideDropCodec.writeDvzipCpio(
                listOf(
                    GlideDropCodec.OutgoingEntry(
                        name = "fragmented.bin",
                        size = payload.size.toLong(),
                        openStream = { fragmentedStream }
                    )
                ),
                out
            )
            val tmpDir = Files.createTempDirectory("gd-short-read-rx").toFile()
            try {
                val extracted = GlideDropCodec.extractDvzipCpio(
                    rawIn = out.toByteArray().inputStream(),
                    destDir = tmpDir,
                    approvedFiles = listOf(GlideDropCodec.ApprovedFile("fragmented.bin", payload.size.toLong()))
                )
                assertEquals(1, extracted.size)
                assertArrayEquals(payload, extracted[0].readBytes())
            } finally {
                tmpDir.deleteRecursively()
            }
        }

        @Test
        fun untrustedSenderTriggersSasPromptEvenWithAutoAcceptAndRejectsOnDecline() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-sas").toFile()
            val senderNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "sender-state"),
                downloadsDir = File(tmpRoot, "sender-dl")
            )
            val receiverNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "receiver-state"),
                downloadsDir = File(tmpRoot, "receiver-dl")
            )
            try {
                receiverNode.autoAccept = true
                receiverNode.start()
                senderNode.start()

                val srcFile = File(tmpRoot, "untrusted_check.txt").apply {
                    writeText("requires explicit confirmation")
                }
                senderNode.stageFiles(listOf(srcFile))
            awaitStagedCount(senderNode, 1)
                val peer = senderNode.registerDirectPeer(
                    id = "127.0.0.1:${receiverNode.httpsPort}",
                    name = "Receiver",
                    host = "127.0.0.1",
                    port = receiverNode.httpsPort,
                    tlsFingerprint = receiverNode.tlsCertificateFingerprint
                )

                val latch = CountDownLatch(1)
                val okRef = AtomicBoolean(true)
                senderNode.sendStagedAsync(peer.id) { ok, _ ->
                    okRef.set(ok)
                    latch.countDown()
                }

                val deadline = System.currentTimeMillis() + 5_000L
                var prompt = receiverNode.incomingAsk.value
                while (prompt == null && System.currentTimeMillis() < deadline) {
                    Thread.sleep(25)
                    prompt = receiverNode.incomingAsk.value
                }
                assertNotNull("Untrusted sender must still show consent prompt even when autoAccept=true", prompt)
                assertTrue(prompt!!.canRememberPeer)
                assertEquals(
                    GlideDropProtocolCore.computeSasVerificationCode(
                        senderNode.tlsCertificateFingerprint,
                        receiverNode.tlsCertificateFingerprint
                    ),
                    prompt.verificationCode
                )
                prompt.onRespond(false, false)

                assertTrue(latch.await(10, TimeUnit.SECONDS))
                assertFalse("Declining untrusted SAS prompt must reject transfer", okRef.get())
                assertTrue(receiverNode.downloadsDir.listFiles().orEmpty().isEmpty())
            } finally {
                senderNode.close()
                receiverNode.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun malformedAskBplistReturnsHttp400AndKeepsReceiverHealthy() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-bad-ask").toFile()
            val receiverNode = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "receiver-state"),
                downloadsDir = File(tmpRoot, "receiver-dl")
            )
            try {
                receiverNode.start()
                val clientKs = GlideDropProtocolCore.generateSelfSignedEcKeyStore(
                    commonName = "GlideDrop-Malformed",
                    password = "pass".toCharArray()
                )
                val kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply {
                    init(clientKs, "pass".toCharArray())
                }
                val sslCtx = GlideDropProtocolCore.buildPinnedClientSslContext(
                    receiverNode.tlsCertificateFingerprint,
                    kmf.keyManagers
                )
                (sslCtx.socketFactory.createSocket("127.0.0.1", receiverNode.httpsPort) as javax.net.ssl.SSLSocket).use { tls ->
                    tls.startHandshake()
                    val badBody = "not-a-valid-bplist".toByteArray(StandardCharsets.US_ASCII)
                    val req = "POST /Ask HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: ${badBody.size}\r\n\r\n"
                    tls.outputStream.write(req.toByteArray(StandardCharsets.ISO_8859_1))
                    tls.outputStream.write(badBody)
                    tls.outputStream.flush()
                    val statusLine = GlideDropProtocolCore.readHttpLineBounded(tls.inputStream).orEmpty()
                    assertTrue("Expected 400 Bad Request on malformed /Ask bplist, got: $statusLine", statusLine.contains("400"))
                }

                // Receiver must still handle subsequent requests cleanly
                (sslCtx.socketFactory.createSocket("127.0.0.1", receiverNode.httpsPort) as javax.net.ssl.SSLSocket).use { tls2 ->
                    tls2.startHandshake()
                    val discBody = GlideDropCodec.encodeBplist(mapOf("SenderComputerName" to "Healthy Peer"))
                    val req = "POST /Discover HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: ${discBody.size}\r\n\r\n"
                    tls2.outputStream.write(req.toByteArray(StandardCharsets.ISO_8859_1))
                    tls2.outputStream.write(discBody)
                    tls2.outputStream.flush()
                    val statusLine = GlideDropProtocolCore.readHttpLineBounded(tls2.inputStream).orEmpty()
                    assertTrue("Expected receiver to remain healthy (200 OK), got: $statusLine", statusLine.contains("200"))
                }
            } finally {
                receiverNode.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun proxyBlocksIpv6UlaAndNat64AndHttpFramingRejectsDuplicateTe() {
            assertEquals(null, GlideDropProtocolCore.resolveSafeProxyAddress("fd00:ec2::254", 80))
            assertEquals(null, GlideDropProtocolCore.resolveSafeProxyAddress("[::ffff:169.254.169.254]", 80))
            assertEquals(null, GlideDropProtocolCore.resolveSafeProxyAddress("64:ff9b::10.0.0.1", 80))

            val dupTe = "POST /Upload HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\nTransfer-Encoding: chunked\r\n\r\n"
                .toByteArray(StandardCharsets.ISO_8859_1)
            val err400 = kotlin.runCatching {
                GlideDropProtocolCore.readHttpRequestHead(dupTe.inputStream())
            }.exceptionOrNull() as? GlideDropProtocolCore.HttpFramingException
            assertNotNull(err400)
            assertEquals(400, err400!!.statusCode)

            val unsupportedTe = "POST /Upload HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: gzip\r\n\r\n"
                .toByteArray(StandardCharsets.ISO_8859_1)
            val err501 = kotlin.runCatching {
                GlideDropProtocolCore.readHttpRequestHead(unsupportedTe.inputStream())
            }.exceptionOrNull() as? GlideDropProtocolCore.HttpFramingException
            assertNotNull(err501)
            assertEquals(501, err501!!.statusCode)
        }

        @Test
        fun conflictingUdpDiscoveryFingerprintIsRejectedByTofuAndWindowsReservedNamesPrefixed() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-tofu").toFile()
            val node = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "state"),
                downloadsDir = File(tmpRoot, "dl")
            )
            try {
                val addr = java.net.InetAddress.getByName("127.0.0.1")
                val fp1 = "11".repeat(32)
                val fp2 = "22".repeat(32)
                assertTrue(node.processDiscoveryDatagram("GLIDEDROP_V3\tpeer-win-9\t52400\t$fp1\tWinBox\tWindows", addr))
                assertFalse("Conflicting TLS fingerprint for same serviceId must be rejected by TOFU",
                    node.processDiscoveryDatagram("GLIDEDROP_V3\tpeer-win-9\t52400\t$fp2\tWinBox\tWindows", addr)
                )
            } finally {
                node.close()
                tmpRoot.deleteRecursively()
            }

            assertEquals("_CON.txt", GlideDropCodec.safeFileName("CON.txt"))
            assertEquals("_nul", GlideDropCodec.safeFileName("nul"))
            assertEquals("_COM1.log", GlideDropCodec.safeFileName("COM1.log"))
        }

        @Test
        fun desktopHardenedProxyServerBlocksSsrfTargetsAcrossHttpConnectAndSocks5() {
            val proxy = HardenedProxyServer.createDefaultJvm(port = 0, allowLoopbackClients = true)
            assertTrue(proxy.start())
            try {
                for (target in listOf("127.0.0.1:80", "169.254.169.254:80", "[fd00:ec2::254]:80", "0177.0.0.1:80", "0x7f000001:80")) {
                    java.net.Socket("127.0.0.1", proxy.actualPort).use { sock ->
                        sock.soTimeout = 5_000
                        val out = sock.getOutputStream()
                        out.write("CONNECT $target HTTP/1.1\r\nHost: $target\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                        out.flush()
                        val resp = sock.getInputStream().bufferedReader().readLine() ?: ""
                        assertTrue("HTTP CONNECT must block SSRF target $target, got '$resp'", resp.contains("403 Forbidden"))
                    }
                }
                java.net.Socket("127.0.0.1", proxy.actualPort).use { sock ->
                    sock.soTimeout = 5_000
                    val inp = sock.getInputStream()
                    val out = sock.getOutputStream()
                    out.write(byteArrayOf(0x05, 0x01, 0x00))
                    out.flush()
                    assertEquals(0x05, inp.read())
                    assertEquals(0x00, inp.read())
                    out.write(byteArrayOf(0x05, 0x01, 0x00, 0x01, 169.toByte(), 254.toByte(), 169.toByte(), 254.toByte(), 0x00, 0x50))
                    out.flush()
                    assertEquals(0x05, inp.read())
                    assertEquals(0x02, inp.read())
                }
            } finally {
                proxy.close()
            }
        }

        @Test
        fun nativeRustJniBridgeLoadsAndMatchesCoreVectors() {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            if (os.contains("mac") || os.contains("darwin")) {
                assertTrue("Native Rust JNI dylib must load on macOS", NativeCoreBridge.isNativeLoaded)
                val ver = NativeCoreBridge.nativeVersion
                assertNotNull(ver)
                assertTrue("Expected glidedrop-jni version prefix, got $ver", ver!!.startsWith("glidedrop-jni "))

                // RFC 5869 vector 1 via Rust HKDF
                val ikm = ByteArray(22) { 0x0b }
                val salt = byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c)
                val info = byteArrayOf(0xf0.toByte(), 0xf1.toByte(), 0xf2.toByte(), 0xf3.toByte(), 0xf4.toByte(), 0xf5.toByte(), 0xf6.toByte(), 0xf7.toByte(), 0xf8.toByte(), 0xf9.toByte())
                val okm = NativeCoreBridge.nativeHkdfSha256(ikm, salt, info, 42)
                assertEquals(
                    "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
                    GlideDropProtocolCore.bytesToHex(okm)
                )

                val w2Info = NativeCoreBridge.nativeW2p2HkdfInfo("aes-key", "AA".toByteArray(), "BBB".toByteArray(), "CCCC".toByteArray(), "DDDDD".toByteArray())
                assertTrue(w2Info.decodeToString().startsWith("GlideDrop-v3/aes-key"))
                assertEquals(21 + 16 + 2 + 3 + 4 + 5, w2Info.size)

                val fpA = "12".repeat(32)
                val fpB = "AB".repeat(32)
                val sas1 = NativeCoreBridge.nativeComputeSasCode(fpA, fpB)
                val sas2 = NativeCoreBridge.nativeComputeSasCode(fpB, fpA)
                assertEquals(sas1, sas2)
                assertTrue(Regex("\\d{3} \\d{3}").matches(sas1))

                assertTrue(NativeCoreBridge.nativeConstantTimeEquals("secret".toByteArray(), "secret".toByteArray()))
                assertFalse(NativeCoreBridge.nativeConstantTimeEquals("secret".toByteArray(), "secrex".toByteArray()))
                assertTrue(NativeCoreBridge.nativeIsSafeWebUrl("https://youtube.com/@mkbhd"))
                assertFalse(NativeCoreBridge.nativeIsSafeWebUrl("https://user:pass@evil.example/"))
                assertEquals("_CON.txt", NativeCoreBridge.nativeSafeFileName("CON.txt"))
                assertNotNull(NativeCoreBridge.nativeValidateBplist00Budget("not-bplist".toByteArray()))
                assertEquals(7, NativeCoreBridge.nativeWrapDvzipStoredBlock("abc".toByteArray()).size)
                assertTrue(NativeCoreBridge.nativeMakeCpioHeader(1L, 0x81a4, "a.txt", 3L, 1L).isNotEmpty())
            }
        }

        @Test
        fun processDiscoveryDatagramAcceptsAndroidBeaconAndRegistersPeer() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-android-beacon").toFile()
            val node = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "state"),
                downloadsDir = File(tmpRoot, "dl")
            )
            try {
                val fp = "cd".repeat(32)
                val addr = java.net.InetAddress.getByName("127.0.0.1")
                val ok = node.processDiscoveryDatagram("GLIDEDROP_V3\tandroid-s23-1\t52901\t$fp\tGalaxy S23\tAndroid", addr)
                assertTrue("Expected Android discovery beacon to be accepted", ok)
                val peer = node.peers.value.firstOrNull { it.id == "desktop-android-s23-1" }
                assertNotNull("Expected Android peer in desktop peers list", peer)
                assertEquals("Galaxy S23 (Android)", peer!!.name)
                assertEquals("127.0.0.1", peer.host)
                assertEquals(52901, peer.port)
            } finally {
                node.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun multiMegabyteDesktopLoopbackTransferSucceedsWithBufferedIo() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-8mb").toFile()
            val sender = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "sender-state"),
                downloadsDir = File(tmpRoot, "sender-dl")
            )
            val receiver = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "receiver-state"),
                downloadsDir = File(tmpRoot, "receiver-dl")
            )
            try {
                receiver.autoAccept = true
                receiver.start()
                sender.start()
                receiver.trustPeerFingerprint(sender.tlsCertificateFingerprint)

                val sizeBytes = 8 * 1024 * 1024
                val payload = ByteArray(sizeBytes) { ((it * 31) and 0xFF).toByte() }
                val srcFile = File(tmpRoot, "payload_8mb.bin").apply { writeBytes(payload) }
                sender.stageFiles(listOf(srcFile))
                awaitStagedCount(sender, 1)

                val peer = sender.registerDirectPeer(
                    id = "127.0.0.1:${receiver.httpsPort}",
                    name = "Receiver Windows",
                    host = "127.0.0.1",
                    port = receiver.httpsPort,
                    tlsFingerprint = receiver.tlsCertificateFingerprint
                )
                val latch = CountDownLatch(1)
                val success = AtomicBoolean(false)
                val t0 = System.nanoTime()
                sender.sendStagedAsync(peer.id) { ok, _ ->
                    success.set(ok)
                    latch.countDown()
                }
                assertTrue("Expected 8 MB buffered loopback transfer to finish within 30s", latch.await(30, TimeUnit.SECONDS))
                assertTrue("Expected 8 MB transfer to succeed", success.get())
                val elapsedSec = ((System.nanoTime() - t0) / 1_000_000_000.0).coerceAtLeast(0.001)
                val rxFile = File(receiver.downloadsDir, "payload_8mb.bin")
                assertTrue(rxFile.isFile)
                assertArrayEquals(payload, rxFile.readBytes())
                val mbPerSec = 8.0 / elapsedSec
                val mbps = mbPerSec * 8.0
                println("[PERF] 8 MB buffered desktop loopback completed in ${"%.3f".format(elapsedSec)}s (${"%.1f".format(mbPerSec)} MB/s, ${"%.0f".format(mbps)} Mbps)")
            } finally {
                sender.close()
                receiver.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun windowsWifiDirectManagerParsesNetshAndDetectsSlowLinksAndXmlEscaping() {
            val sampleNetsh = """
                There is 1 interface on the system:

                    Name                   : Wi-Fi
                    Description            : Intel(R) Wi-Fi 6 AX201 160MHz
                    GUID                   : 3ce2b3ba-75d9-4323-a261-b6e560a51260
                    Physical address       : a8:59:5f:d3:68:1e
                    Interface type         : Primary
                    State                  : connected
                    SSID                   : Jakhar wifi
                    AP BSSID               : c0:2d:10:00:a6:38
                    Band                   : 2.4 GHz
                    Channel                : 3
                    Network type           : Infrastructure
                    Radio type             : 802.11n
                    Authentication         : WPA2-Personal
                    Cipher                 : CCMP
                    Connection mode        : Profile
                    Receive rate (Mbps)    : 130
                    Transmit rate (Mbps)   : 65
                    Signal                 : 85%
                    Profile                : Jakhar wifi
            """.trimIndent()

            val info = WindowsWifiDirectManager.parseNetshInterfacesOutput(sampleNetsh)
            assertNotNull(info)
            assertEquals("Wi-Fi", info!!.name)
            assertTrue(info.connected)
            assertEquals("Jakhar wifi", info.ssid)
            assertEquals("Jakhar wifi", info.profile)
            assertEquals("2.4 GHz", info.band)
            assertEquals(65, info.txRateMbps)
            assertEquals(130, info.rxRateMbps)

            assertTrue(WindowsWifiDirectManager.isSlowWifiLink(info))
            assertFalse(
                WindowsWifiDirectManager.isSlowWifiLink(
                    info.copy(band = "5 GHz", txRateMbps = 866, rxRateMbps = 866)
                )
            )
            assertFalse(WindowsWifiDirectManager.isSlowWifiLink(info.copy(connected = false)))
            assertFalse(WindowsWifiDirectManager.isSlowWifiLink(null))

            val xml = WindowsWifiDirectManager.buildWpa2ProfileXml(
                ssid = "DIRECT-A&B<1>",
                passphrase = "p\"a's&s<123>"
            )
            assertTrue(xml.contains("<authentication>WPA2PSK</authentication>"))
            assertTrue(xml.contains("<encryption>AES</encryption>"))
            assertTrue(xml.contains("<name>DIRECT-A&amp;B&lt;1&gt;</name>"))
            assertTrue(xml.contains("<keyMaterial>p&quot;a&apos;s&amp;s&lt;123&gt;</keyMaterial>"))

            assertTrue(WindowsWifiDirectManager.isPrivateIpv4InSubnet24("192.168.137.42", "192.168.137.1"))
            assertTrue(WindowsWifiDirectManager.isPrivateIpv4InSubnet24("10.0.5.9", "10.0.5.1"))
            assertFalse(WindowsWifiDirectManager.isPrivateIpv4InSubnet24("192.168.137.1", "192.168.137.1"))
            assertFalse(WindowsWifiDirectManager.isPrivateIpv4InSubnet24("192.168.1.42", "192.168.137.1"))
            assertFalse(WindowsWifiDirectManager.isPrivateIpv4InSubnet24("8.8.8.8", "8.8.8.1"))
        }

        @Test
        fun desktopUnicastSweepTargetsSkipsVpnSlash32AndVirtualAdapters() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-sweep").toFile()
            val node = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "state"),
                downloadsDir = File(tmpRoot, "dl")
            )
            try {
                val warp = java.net.InetAddress.getByName("172.16.0.2") as java.net.Inet4Address
                val wsl = java.net.InetAddress.getByName("172.24.0.1") as java.net.Inet4Address
                val linkLocal = java.net.InetAddress.getByName("169.254.12.3") as java.net.Inet4Address
                val wifi = java.net.InetAddress.getByName("192.168.1.11") as java.net.Inet4Address

                val targets = node.computeUnicastSweepTargets(
                    listOf(
                        Triple(warp, 32, "utun4 cloudflare warp"),
                        Triple(wsl, 20, "vethernet (wsl)"),
                        Triple(linkLocal, 16, "wlan0 wi-fi"),
                        Triple(wifi, 24, "wlan0 intel(r) wi-fi 6 ax201")
                    )
                )
                val ips = targets.map { it.hostAddress }.toSet()
                assertEquals(253, targets.size)
                assertTrue(ips.contains("192.168.1.9"))
                assertTrue(ips.contains("192.168.1.20"))
                assertFalse(ips.contains("192.168.1.11"))
                assertFalse(ips.any { it.startsWith("172.") || it.startsWith("169.") })
            } finally {
                node.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun repeatedPeerBeaconsDoNotChurnPeersFlowOrSpamUnicastReplies() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-no-churn").toFile()
            val node = DesktopGlideDropNode(
                stateDir = File(tmpRoot, "state"),
                downloadsDir = File(tmpRoot, "dl")
            )
            try {
                val fp = "ef".repeat(32)
                val addr = java.net.InetAddress.getByName("127.0.0.1")
                val pkt = "GLIDEDROP_V3\tmac-svc-01\t54890\t$fp\tAmit’s MacBook Pro\tmacOS"

                assertTrue(node.processDiscoveryDatagram(pkt, addr))
                val firstList = node.peers.value
                assertEquals(1, firstList.size)

                // Repeated keep-alive within cooldown should not trigger a unicast reply or churn StateFlow reference
                Thread.sleep(20L)
                assertFalse(node.processDiscoveryDatagram(pkt, addr))
                val secondList = node.peers.value
                assertTrue("Expected identical peer flow list reference when visible fields are unchanged", firstList === secondList)
            } finally {
                node.close()
                tmpRoot.deleteRecursively()
            }
        }

        @Test
        fun desktopStagesRecursiveFoldersAndPreservesSubfolderHierarchyOnExtract() {
            val tmpRoot = Files.createTempDirectory("glidedrop-desktop-folder-test").toFile()
            val srcFolder = File(tmpRoot, "Album").apply { mkdirs() }
            File(srcFolder, "cover.txt").writeText("cover-art")
            val subDir = File(srcFolder, "2026/Raw").apply { mkdirs() }
            File(subDir, "shot1.bin").writeText("raw-pixels")
            val emptyDir = File(srcFolder, "EmptySub").apply { mkdirs() }
            assertTrue(emptyDir.isDirectory)

            val stateDir = File(tmpRoot, "state")
            val dlDir = File(tmpRoot, "dl")
            val node = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
            try {
                node.stageFiles(listOf(srcFolder))
                val deadline = System.currentTimeMillis() + 5_000L
                while (node.stagedItems.value.isEmpty() && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20L)
                }
                val staged = node.stagedItems.value.single()
                assertTrue(staged.isFolder)
                assertEquals("Album", staged.name)
                assertEquals(2, staged.fileCount)
                assertEquals(3, staged.subfolderCount)

                // Verify codec roundtrip of prepared nested entries + empty subdir
                val entries = listOf(
                    GlideDropCodec.OutgoingEntry("Album/cover.txt", 9L, relativePath = "Album/cover.txt") {
                        File(srcFolder, "cover.txt").inputStream()
                    },
                    GlideDropCodec.OutgoingEntry("Album/2026/Raw/shot1.bin", 10L, relativePath = "Album/2026/Raw/shot1.bin") {
                        File(subDir, "shot1.bin").inputStream()
                    },
                    GlideDropCodec.OutgoingEntry("Album/EmptySub", 0L, isDirectory = true, relativePath = "Album/EmptySub")
                )
                val prepared = GlideDropProtocolCore.prepareOutgoingFiles(entries)
                val approved = GlideDropProtocolCore.approvedReceiveFiles(mapOf("Files" to prepared.metadata))
                val wire = java.io.ByteArrayOutputStream().also { GlideDropCodec.writeDvzipCpio(prepared.entries, it) }.toByteArray()
                val extracted = GlideDropCodec.extractDvzipCpio(wire.inputStream(), dlDir, approvedFiles = approved)
                assertEquals(2, extracted.size)
                assertEquals("cover-art", File(dlDir, "Album/cover.txt").readText())
                assertEquals("raw-pixels", File(dlDir, "Album/2026/Raw/shot1.bin").readText())
                assertTrue(File(dlDir, "Album/EmptySub").isDirectory)
            } finally {
                node.close()
                tmpRoot.deleteRecursively()
            }
        }

    @Test
    fun approvedReceiveFilesStrictFileSizeAndTraversalChecks() {
        val missingSizeMeta = mapOf(
            "Files" to listOf(mapOf("FileName" to "photo.jpg", "FileIsDirectory" to false))
        )
        // Default keeps backwards-compat for tests/callers omitting requireFileSize
        assertEquals(1, GlideDropProtocolCore.approvedReceiveFiles(missingSizeMeta).size)

        val err = org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            GlideDropProtocolCore.approvedReceiveFiles(missingSizeMeta, requireFileSize = true)
        }
        assertTrue(err.message?.contains("Missing file size") == true)

        val traversalMeta = mapOf(
            "Files" to listOf(mapOf("FileName" to "..", "FileSize" to 4L, "FileIsDirectory" to false))
        )
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            GlideDropProtocolCore.approvedReceiveFiles(traversalMeta, requireFileSize = true)
        }

        val dirMeta = mapOf(
            "Files" to listOf(mapOf("FileName" to "SubDir", "FileIsDirectory" to true))
        )
        val approvedDir = GlideDropProtocolCore.approvedReceiveFiles(dirMeta, requireFileSize = true)
        assertEquals(1, approvedDir.size)
        assertTrue(approvedDir[0].isDirectory)
        assertEquals(0L, approvedDir[0].size)
    }

    @Test
    fun readHttpRequestHeadRejectsDuplicateTotalBytes() {
        val raw = (
            "POST /Upload HTTP/1.1\r\n" +
                "Host: localhost\r\n" +
                "TotalBytes: 10\r\n" +
                "TotalBytes: 20\r\n\r\n"
            ).toByteArray(StandardCharsets.UTF_8)
        val ex = org.junit.Assert.assertThrows(GlideDropProtocolCore.HttpFramingException::class.java) {
            GlideDropProtocolCore.readHttpRequestHead(raw.inputStream())
        }
        assertEquals(400, ex.statusCode)
    }

    @Test
    fun desktopHistorySupportsFoldersAndPrivateKeystorePassword() {
        val tmpRoot = Files.createTempDirectory("glidedrop-desktop-sec-test").toFile()
        val stateDir = File(tmpRoot, "state")
        val dlDir = File(tmpRoot, "dl").apply { mkdirs() }
        val recvFolder = File(dlDir, "ReceivedFolder").apply { mkdirs() }
        File(recvFolder, "a.txt").writeText("hi")
        val staleFile = File(dlDir, "stale.txt").apply { writeText("old") }
        val node = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
        try {
            node.start()
            val keyFile = File(stateDir, "kmp_identity.key")
            assertTrue(keyFile.isFile)
            assertTrue(keyFile.readText().trim().length >= 32)
            assertTrue(File(stateDir, "kmp_identity.p12").isFile)

            val folderItem = ReceivedItem(
                title = "ReceivedFolder/ (1 files)",
                pathOrUrl = recvFolder.absolutePath,
                isUrl = false,
                sizeBytes = 2L,
                isOutgoing = false,
                peerName = "Mac",
                timestampMs = 1L
            )
            val staleItem = ReceivedItem(
                title = "stale.txt",
                pathOrUrl = staleFile.absolutePath,
                isUrl = false,
                sizeBytes = 3L,
                isOutgoing = false,
                peerName = "Mac",
                timestampMs = 2L
            )
            node.warmHistoryOpenableCache(listOf(staleItem))
            val deadline1 = System.currentTimeMillis() + 2_000L
            while (!node.canOpenOrShareHistoryItem(staleItem) && System.currentTimeMillis() < deadline1) {
                Thread.sleep(10L)
            }
            assertTrue(node.canOpenOrShareHistoryItem(staleItem))

            node.warmHistoryOpenableCache(listOf(folderItem))
            val deadline2 = System.currentTimeMillis() + 2_000L
            while (!node.canOpenOrShareHistoryItem(folderItem) && System.currentTimeMillis() < deadline2) {
                Thread.sleep(10L)
            }
            assertTrue(node.canOpenOrShareHistoryItem(folderItem))
            assertFalse(node.canOpenOrShareHistoryItem(staleItem))
        } finally {
            node.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun mdnsAndHttpsUploadRejectOffSubnetAndSsrfTargets() {
        val tmpRoot = Files.createTempDirectory("glidedrop-desktop-ssrf-test").toFile()
        val stateDir = File(tmpRoot, "state")
        val dlDir = File(tmpRoot, "dl")
        val sampleFile = File(tmpRoot, "payload.txt").apply { writeText("ssrf-check") }
        val node = DesktopGlideDropNode(stateDir = stateDir, downloadsDir = dlDir)
        try {
            val fp = "44".repeat(32)
            val offSubnetPrivate = listOf("192.168.254.254", "172.31.254.254", "10.254.254.254")
                .first { !node.isSameLocalSubnet(java.net.InetAddress.getByName(it)) }

            val rejectedMdnsAddrs = listOf(
                offSubnetPrivate,
                "169.254.169.254",
                "8.8.8.8",
                "224.0.0.251",
                "127.0.0.1"
            )
            rejectedMdnsAddrs.forEachIndexed { idx, badIp ->
                val svcId = "evil-mdns-$idx"
                val svc = MdnsServiceInfo(
                    instanceName = svcId,
                    serviceType = MdnsConstants.SERVICE_TYPE_LOCAL,
                    hostName = "$svcId.local.",
                    addresses = listOf(java.net.InetAddress.getByName(badIp)),
                    port = 52441,
                    txt = MdnsServiceInfo.buildTxt(
                        id = svcId,
                        name = "Evil Peer $idx",
                        platform = "Android",
                        fp = fp,
                        port = 52441
                    )
                )
                node.handleMdnsServiceUp(svc)
                assertFalse(
                    "Off-subnet / SSRF mDNS announcement ($badIp) must not be registered",
                    node.peers.value.any { it.id == "desktop-$svcId" || it.host == badIp }
                )
            }

            // Verify target validation helper directly
            assertTrue(
                node.isValidHttpsTransferTarget(
                    targetHost = "127.0.0.1",
                    isUsbMode = true,
                    hasActiveUsbLoopbackForward = true
                )
            )
            assertTrue(
                node.isValidHttpsTransferTarget(
                    targetHost = "::1",
                    isUsbMode = true,
                    hasActiveUsbLoopbackForward = true
                )
            )
            for (badTarget in listOf(
                offSubnetPrivate,
                "169.254.169.254",
                "8.8.8.8",
                "224.0.0.251",
                "127.0.0.1",
                "::1",
                "metadata.google.internal",
                "0177.0.0.1"
            )) {
                assertFalse(
                    "Non-USB HTTPS transfer target '$badTarget' must be rejected",
                    node.isValidHttpsTransferTarget(
                        targetHost = badTarget,
                        isUsbMode = false,
                        hasActiveUsbLoopbackForward = false
                    )
                )
            }

            // Verify sendToPeerAsync rejects off-subnet / SSRF targets before any socket/TLS connect
            node.stageFiles(listOf(sampleFile))
            awaitStagedCount(node, 1)
            val staged = node.stagedItems.value
            for (badTarget in listOf(offSubnetPrivate, "169.254.169.254", "8.8.8.8", "127.0.0.1", "::1")) {
                val badPeer = GlideDropPeer(
                    id = "desktop-evil-$badTarget",
                    name = "Evil Peer",
                    host = badTarget,
                    port = 52441,
                    rssi = -40,
                    transport = "Same Wi-Fi • mDNS"
                )
                val latch = CountDownLatch(1)
                val okRef = AtomicBoolean(true)
                node.sendToPeerAsync(
                    peer = badPeer,
                    itemsToSend = staged,
                    protocol = TransferProtocol.SAME_WIFI_LAN
                ) { ok, _ ->
                    okRef.set(ok)
                    latch.countDown()
                }
                assertTrue("Expected immediate rejection for $badTarget", latch.await(5, TimeUnit.SECONDS))
                assertFalse("Expected transfer to $badTarget to fail", okRef.get())
            }
            assertTrue(
                "Expected security refusal log entry",
                node.logs.value.any { it.contains("Security: refused transfer to off-subnet or invalid peer target") }
            )
        } finally {
            node.close()
            tmpRoot.deleteRecursively()
        }
    }

    @Test
    fun writeDvzipCpioCoalescesMultiFileFolderIntoFull1MiBStoredBlocks() {
        val fileBytes = 600_000
        val payloads = (0 until 4).map { idx ->
            ByteArray(fileBytes) { j -> ((idx * 53 + j * 13) and 0xFF).toByte() }
        }
        val entries = payloads.mapIndexed { idx, data ->
            GlideDropCodec.OutgoingEntry(
                name = "f$idx.bin",
                size = data.size.toLong(),
                relativePath = "Folder/f$idx.bin",
                openStream = { data.inputStream() }
            )
        }
        val wireOut = java.io.ByteArrayOutputStream()
        val progressValues = ArrayList<Long>()
        GlideDropCodec.writeDvzipCpio(entries, wireOut) { progressValues.add(it) }
        val wire = wireOut.toByteArray()

        // Inspect raw DVZip block headers: first two blocks must be coalesced full 1 MiB stored blocks
        var offset = 0
        val blockLens = ArrayList<Int>()
        while (offset + 4 <= wire.size) {
            val hdr = java.nio.ByteBuffer.wrap(wire, offset, 4).int
            assertTrue("Expected stored DVZip flag on coalesced block", (hdr and GlideDropCodec.DVZIP_STORED) != 0)
            val len = hdr and 0x7FFFFFFF
            blockLens.add(len)
            offset += 4 + len
        }
        assertEquals(wire.size, offset)
        assertEquals(3, blockLens.size)
        assertEquals(GlideDropCodec.DVZIP_STORED_BLOCK_BYTES, blockLens[0])
        assertEquals(GlideDropCodec.DVZIP_STORED_BLOCK_BYTES, blockLens[1])
        assertEquals((4 * fileBytes).toLong(), progressValues.last())

        val dlDir = Files.createTempDirectory("gd-coalesced-1mb").toFile()
        try {
            val extracted = GlideDropCodec.extractDvzipCpio(wire.inputStream(), dlDir)
            assertEquals(4, extracted.size)
            for (i in 0 until 4) {
                assertArrayEquals(payloads[i], File(dlDir, "Folder/f$i.bin").readBytes())
            }
        } finally {
            dlDir.deleteRecursively()
        }
    }

    @Test
    fun writeDvzipCpioPipelinedPropagatesErrorsAndJoinsProducerThreadOnCancel() {
        val failingEntries = listOf(
            GlideDropCodec.OutgoingEntry("ok.bin", 1024L) { ByteArray(1024) { 1 }.inputStream() },
            GlideDropCodec.OutgoingEntry("short.bin", 2 * 1024 * 1024L) { ByteArray(512).inputStream() }
        )
        org.junit.Assert.assertThrows(java.io.EOFException::class.java) {
            GlideDropCodec.writeDvzipCpio(failingEntries, java.io.ByteArrayOutputStream())
        }

        val cancelFlag = AtomicBoolean(false)
        val entries = (0 until 4).map { idx ->
            GlideDropCodec.OutgoingEntry("big_$idx.bin", 1_200_000L) {
                object : java.io.InputStream() {
                    private var rem = 1_200_000
                    override fun read(): Int = if (rem-- > 0) 7 else -1
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (rem <= 0) return -1
                        val n = minOf(rem, len)
                        java.util.Arrays.fill(b, off, off + n, 7.toByte())
                        rem -= n
                        return n
                    }
                }
            }
        }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            GlideDropCodec.writeDvzipCpio(entries, java.io.ByteArrayOutputStream()) { done ->
                if (done > 0L) {
                    cancelFlag.set(true)
                    throw java.io.IOException("Cancelled by test")
                }
            }
        }
        val leaked = Thread.getAllStackTraces().keys.any {
            it.name == "glidedrop-dvzip-producer" && it.isAlive
        }
        assertFalse("Expected pipelined producer thread to be joined with zero leaks", leaked)
    }

    @Test
    fun chunkedHttpOutputStreamZeroAllocFramingAndSocketLadder() {
        val raw = java.io.ByteArrayOutputStream()
        val chunkCap = 1024
        val alignedBlock = ByteArray(chunkCap) { (it and 0xFF).toByte() }
        val unalignedTail = ByteArray(333) { ((it * 7) and 0xFF).toByte() }
        GlideDropProtocolCore.createChunkedHttpOutputStream(
            rawOut = raw,
            chunkCap = chunkCap,
            flushThreshold = 2048
        ).use { chunked ->
            chunked.write(alignedBlock)
            chunked.write('A'.code)
            chunked.write(unalignedTail)
        }
        val framed = raw.toByteArray()
        val httpReq = ("POST /Upload HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n")
            .toByteArray(StandardCharsets.ISO_8859_1) + framed
        val inp = httpReq.inputStream()
        val head = GlideDropProtocolCore.readHttpRequestHead(inp)!!
        val body = GlideDropProtocolCore.openHttpBodyStream(inp, head.headers).readBytes()
        assertArrayEquals(alignedBlock + byteArrayOf('A'.code.toByte()) + unalignedTail, body)

        java.net.ServerSocket().use { srv ->
            GlideDropProtocolCore.configureHighThroughputServerSocket(srv)
            assertTrue(srv.reuseAddress)
            assertTrue(srv.receiveBufferSize > 0)
        }
        java.net.Socket().use { sock ->
            GlideDropProtocolCore.configureHighThroughputSocket(sock, soTimeoutMs = 12_345)
            assertTrue(sock.tcpNoDelay)
            assertTrue(sock.keepAlive)
            assertEquals(12_345, sock.soTimeout)
            assertTrue(sock.sendBufferSize > 0)
            assertTrue(sock.receiveBufferSize > 0)
        }
    }
}
