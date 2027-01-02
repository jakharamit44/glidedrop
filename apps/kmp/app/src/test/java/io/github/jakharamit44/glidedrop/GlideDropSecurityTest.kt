package io.github.jakharamit44.glidedrop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPrivateKeySpec
import java.security.spec.InvalidKeySpecException
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

class GlideDropSecurityTest {

    private fun testDecryptAesGcm(packet: ByteArray, sessionKeyBytes: ByteArray): ByteArray {
        if (packet.size < 28) throw java.io.IOException("Encrypted frame too short")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(sessionKeyBytes, "AES"), GCMParameterSpec(128, packet, 0, 12))
        return cipher.doFinal(packet, 12, packet.size - 12)
    }

    @Test
    fun ecdhP256SharedSecretDerivationMatchesBetweenPeers() {
        val pairA = GlideDropNode.generateEphemeralEcdhKeyPair()
        val pairB = GlideDropNode.generateEphemeralEcdhKeyPair()
        val sessionId = GlideDropNode.newW2p2SessionId()
        val fpA = "aa".repeat(32)
        val fpB = "bb".repeat(32)

        val matA = GlideDropNode.deriveW2p2SessionMaterial(
            pairA.privateKey, pairB.publicKey.encoded, sessionId,
            pairA.publicKey.encoded, pairB.publicKey.encoded, fpA, fpB
        )
        val matB = GlideDropNode.deriveW2p2SessionMaterial(
            pairB.privateKey, pairA.publicKey.encoded, sessionId,
            pairA.publicKey.encoded, pairB.publicKey.encoded, fpA, fpB
        )

        assertEquals(32, matA.sessionKey.size)
        assertEquals(32, matB.sessionKey.size)
        assertArrayEquals("Session keys derived from both sides must be bit-for-bit identical", matA.sessionKey, matB.sessionKey)
        assertEquals("Bearer tokens must match across peers", matA.token, matB.token)
        assertEquals("Verification codes must match across peers", matA.verificationCode, matB.verificationCode)
    }

    @Test
    fun distinctKeyPairsDeriveUniqueSessionKeys() {
        val pairA1 = GlideDropNode.generateEphemeralEcdhKeyPair()
        val pairB1 = GlideDropNode.generateEphemeralEcdhKeyPair()
        val pairA2 = GlideDropNode.generateEphemeralEcdhKeyPair()
        val sessionId = GlideDropNode.newW2p2SessionId()
        val fpA = "aa".repeat(32)
        val fpB = "bb".repeat(32)

        val key1 = GlideDropNode.deriveW2p2SessionMaterial(
            pairA1.privateKey, pairB1.publicKey.encoded, sessionId,
            pairA1.publicKey.encoded, pairB1.publicKey.encoded, fpA, fpB
        ).sessionKey
        val key2 = GlideDropNode.deriveW2p2SessionMaterial(
            pairA2.privateKey, pairB1.publicKey.encoded, sessionId,
            pairA2.publicKey.encoded, pairB1.publicKey.encoded, fpA, fpB
        ).sessionKey

        assertFalse("Different ephemeral private keys must derive completely different session keys", key1.contentEquals(key2))
    }

    @Test
    fun wifiDirectCredentialsAes256GcmRoundTrip() {
        val pairA = GlideDropNode.generateEphemeralEcdhKeyPair()
        val pairB = GlideDropNode.generateEphemeralEcdhKeyPair()
        val sessionId = GlideDropNode.newW2p2SessionId()
        val sessionKey = GlideDropNode.deriveW2p2SessionMaterial(
            pairA.privateKey, pairB.publicKey.encoded, sessionId,
            pairA.publicKey.encoded, pairB.publicKey.encoded, "aa".repeat(32), "bb".repeat(32)
        ).sessionKey

        val ssid = "DIRECT-aB-GlideDrop-Test-5G"
        val pass = "SuperSecretP2pPassphrase99!"
        val plainText = "$ssid\t$pass".toByteArray(StandardCharsets.UTF_8)

        val encryptedPacket = GlideDropNode.encryptAesGcm(plainText, sessionKey)
        assertTrue("Ciphertext must include 12-byte IV + payload + 16-byte tag", encryptedPacket.size >= 28 + plainText.size)

        val decryptedBytes = testDecryptAesGcm(encryptedPacket, sessionKey)
        assertArrayEquals(plainText, decryptedBytes)

        val decryptedStr = String(decryptedBytes, StandardCharsets.UTF_8)
        val parts = decryptedStr.split('\t')
        assertEquals(ssid, parts[0])
        assertEquals(pass, parts[1])
    }

    @Test
    fun aes256GcmRejectsTamperedCiphertext() {
        val pairA = GlideDropNode.generateEphemeralEcdhKeyPair()
        val pairB = GlideDropNode.generateEphemeralEcdhKeyPair()
        val sessionId = GlideDropNode.newW2p2SessionId()
        val sessionKey = GlideDropNode.deriveW2p2SessionMaterial(
            pairA.privateKey, pairB.publicKey.encoded, sessionId,
            pairA.publicKey.encoded, pairB.publicKey.encoded, "aa".repeat(32), "bb".repeat(32)
        ).sessionKey

        val plainText = "DIRECT-xy\tsecret123".toByteArray(StandardCharsets.UTF_8)
        val encryptedPacket = GlideDropNode.encryptAesGcm(plainText, sessionKey)

        // Tamper with one bit in the ciphertext / auth tag
        encryptedPacket[15] = (encryptedPacket[15].toInt() xor 0x01).toByte()

        try {
            testDecryptAesGcm(encryptedPacket, sessionKey)
            fail("Decryption of tampered ciphertext must throw an AEAD authentication exception")
        } catch (_: javax.crypto.AEADBadTagException) {
            // Expected
        } catch (_: java.security.GeneralSecurityException) {
            // Expected
        }
    }

    @Test
    fun aes256GcmRejectsShortPackets() {
        val key = ByteArray(32) { 0x42 }
        try {
            testDecryptAesGcm(ByteArray(27), key)
            fail("Packets shorter than 28 bytes (12 IV + 16 Tag) must be rejected")
        } catch (_: java.io.IOException) {
            // Expected
        }
    }

    @Test
    fun malformedOrCorruptedPeerEcPublicKeyRejection() {
        val pairA = GlideDropNode.generateEphemeralEcdhKeyPair()
        val garbageBytes = byteArrayOf(0x30, 0x10, 0x01, 0x02, 0x03, 0x04)

        try {
            GlideDropNode.deriveBleFrameKey(pairA.privateKey, garbageBytes)
            fail("Deriving ECDH key with invalid DER public key must throw InvalidKeySpecException")
        } catch (_: InvalidKeySpecException) {
            // Expected
        } catch (_: java.security.GeneralSecurityException) {
            // Expected
        }
    }

    @Test
    fun tlsCertificateFingerprintVerification() {
        val fakeDerCert = "fake-der-certificate-payload-bytes".toByteArray(StandardCharsets.UTF_8)
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(fakeDerCert)
        val actualFp = digest.joinToString("") { "%02x".format(it) }.lowercase()

        // Test colon-delimited and dash-delimited formatting tolerance
        val colonFp = digest.joinToString(":") { "%02x".format(it) }.uppercase()
        val dashFp = digest.joinToString("-") { "%02x".format(it) }

        val normColon = colonFp.replace(":", "").replace("-", "").trim().lowercase()
        val normDash = dashFp.replace(":", "").replace("-", "").trim().lowercase()

        assertEquals(actualFp, normColon)
        assertEquals(actualFp, normDash)

        // Test mismatch detection
        val wrongFp = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val isMismatch = !actualFp.equals(wrongFp, ignoreCase = true)
        assertTrue(isMismatch)
    }

    @Test
    fun crossLanguageTestVectorDerivation() {
        // Verify deterministic P-256 ECDH derivation matching the Swift test vector
        // Using fixed scalar s = 33..64 and peer public key PUB1_DER from Swift
        val p2Data = ByteArray(32) { (it + 33).toByte() }
        val s = BigInteger(1, p2Data)

        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        val ecSpec = params.getParameterSpec(ECParameterSpec::class.java)
        val privSpec = ECPrivateKeySpec(s, ecSpec)
        val priv2 = KeyFactory.getInstance("EC").generatePrivate(privSpec)

        val pub1Der = Base64.getDecoder().decode(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUVw9brnjlrkE0/7Kf1T9zQzB6Ze/N13KUVrQpsO0A19FNr46UPMY+/mlR1kCoiFQK+8NV+CMU7LMClbxfZ+TVA=="
        )
        val pub1 = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(pub1Der))

        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv2)
        ka.doPhase(pub1, true)
        val secret = ka.generateSecret()

        val md = MessageDigest.getInstance("SHA-256")
        md.update(secret)
        md.update("GlideDrop-v2-SessionKey".toByteArray(StandardCharsets.UTF_8))
        val sessionKey = md.digest()

        val sessionKeyB64 = Base64.getEncoder().encodeToString(sessionKey)
        // Must match exact Swift output: yC4CQspFyUEHQ8fiY9BhEhGOrB0F1UGUUtwaSF3WA/4=
        assertEquals("yC4CQspFyUEHQ8fiY9BhEhGOrB0F1UGUUtwaSF3WA/4=", sessionKeyB64)
    }

    @Test
    fun w2p2PayloadParsingHandlesV3AndFlagsLegacyVersions() {
        val sessHex = "0123456789abcdef0123456789abcdef"
        val v3Res = GlideDropNode.parseW2p2Request("\t3\tPUB_KEY_B64\t${"a".repeat(64)}\t$sessHex")
        assertEquals(3, v3Res.version)
        assertEquals("PUB_KEY_B64", v3Res.pubB64)
        assertEquals("a".repeat(64), v3Res.tlsFingerprint)
        assertEquals(16, v3Res.sessionId?.size)

        // Legacy v2 format is parsed so responder explicitly refuses downgrade (< v3)
        val v2Res = GlideDropNode.parseW2p2Request("\t2\tPUB_KEY_B64\tFINGERPRINT_HEX")
        assertEquals(2, v2Res.version)
        assertEquals("PUB_KEY_B64", v2Res.pubB64)
        assertEquals("FINGERPRINT_HEX", v2Res.tlsFingerprint)

        // Unversioned v1 format is tagged version 1
        val unvRes = GlideDropNode.parseW2p2Request("\tPUB_KEY_B64\tFINGERPRINT_HEX")
        assertEquals(1, unvRes.version)
        assertEquals("PUB_KEY_B64", unvRes.pubB64)
        assertEquals("FINGERPRINT_HEX", unvRes.tlsFingerprint)

        // Empty/whitespace string
        val emptyRes = GlideDropNode.parseW2p2Request("")
        assertEquals("", emptyRes.pubB64)
        assertNull(emptyRes.tlsFingerprint)
    }

    @Test
    fun bufferedStreamDataInputStreamDoesNotStallOnW2P2Line() {
        // Simulate sending "W2P2\tPUB_B64\tFP_HEX\n" into an L2CAP channel
        val testWireData = "W2P2\tMEYCIQ...\tdeadbeef1234\n".toByteArray(StandardCharsets.UTF_8)
        val inStream = ByteArrayInputStream(testWireData)
        val dis = DataInputStream(BufferedInputStream(inStream, 65536))

        // Read 4 bytes magic
        val magic = ByteArray(4)
        dis.readFully(magic)
        assertEquals("W2P2", String(magic, StandardCharsets.US_ASCII))

        // Ensure reading from dis (rather than bypassing to raw inStream) reads the remainder correctly
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = dis.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
        }
        val remainder = buf.toString(StandardCharsets.ISO_8859_1.name())
        assertEquals("\tMEYCIQ...\tdeadbeef1234", remainder)
    }

    @Test
    fun encryptedBleArchiveLengthCapRejectsOversizedBuffers() {
        // Valid bounds: Encrypted BLE (ADRE) with 30 MB is allowed
        assertTrue(GlideDropNode.isValidBleFrameBounds(512, 30_000_000, isEncryptedBle = true))

        // Rejection: Encrypted BLE (ADRE) with 30 MB + 1 byte must be rejected to prevent JVM OOM
        assertFalse(GlideDropNode.isValidBleFrameBounds(512, 30_000_001, isEncryptedBle = true))

        // Rejection: Encrypted BLE (ADRE) with 1.8 GB must be rejected
        assertFalse(GlideDropNode.isValidBleFrameBounds(512, 1_800_000_000, isEncryptedBle = true))

        // Boundary tests for metaLen
        assertFalse(GlideDropNode.isValidBleFrameBounds(0, 1024, isEncryptedBle = true))
        assertFalse(GlideDropNode.isValidBleFrameBounds(-1, 1024, isEncryptedBle = true))
        assertTrue(GlideDropNode.isValidBleFrameBounds(GlideDropNode.MAX_BLE_META_BYTES, 1024, isEncryptedBle = true))
        assertFalse(GlideDropNode.isValidBleFrameBounds(GlideDropNode.MAX_BLE_META_BYTES + 1, 1024, isEncryptedBle = true))

        // Negative archive length rejection
        assertFalse(GlideDropNode.isValidBleFrameBounds(512, -1, isEncryptedBle = true))

        // Unencrypted BLE (ADRP) streaming bounds
        assertTrue(GlideDropNode.isValidBleFrameBounds(512, 50_000_000, isEncryptedBle = false))
        assertTrue(GlideDropNode.isValidBleFrameBounds(512, 1_800_000_000, isEncryptedBle = false))
        assertFalse(GlideDropNode.isValidBleFrameBounds(512, 1_800_000_001, isEncryptedBle = false))
    }

    @Test
    fun multiFileStagingCalculatesAggregateSize() {
        val testSizes = listOf(4_500_000L, 3_200_000L, 45_000_000L)
        val aggregateBytes = GlideDropNode.calculateAggregateStagedBytes(testSizes)
        assertEquals(52_700_000L, aggregateBytes)

        // Robustness: Negative sizes from non-seekable streams (-1L) are coerced to 0L without skewing total
        val mixedSizes = listOf(10_000_000L, -1L, 5_000_000L)
        assertEquals(15_000_000L, GlideDropNode.calculateAggregateStagedBytes(mixedSizes))

        // Multi-file label formatting
        assertEquals("photo.jpg", GlideDropNode.formatMultiFileDisplayLabel("photo.jpg", 1))
        assertEquals("photo.jpg (+2 more)", GlideDropNode.formatMultiFileDisplayLabel("photo.jpg", 3))
    }

    private fun generateTestKeyStore(alias: String, commonName: String): KeyStore {
        val tmpDir = Files.createTempDirectory("glidedrop-tls-test")
        try {
            val ksFile = tmpDir.resolve("$alias.p12").toFile()
            val keytoolPath = File(System.getProperty("java.home"), "bin/keytool").absolutePath
            val passStr = "test-keystore-pass"
            val proc = ProcessBuilder(
                keytoolPath,
                "-genkeypair",
                "-alias", alias,
                "-keyalg", "EC",
                "-groupname", "secp256r1",
                "-sigalg", "SHA256withECDSA",
                "-dname", "CN=$commonName",
                "-validity", "365",
                "-storetype", "PKCS12",
                "-keystore", ksFile.absolutePath,
                "-storepass", passStr,
                "-keypass", passStr
            )
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText()
            val rc = proc.waitFor()
            require(rc == 0) { "keytool failed (exit $rc): $output" }
            return KeyStore.getInstance("PKCS12").apply {
                ksFile.inputStream().use { load(it, passStr.toCharArray()) }
            }
        } finally {
            tmpDir.toFile().deleteRecursively()
        }
    }

    private fun buildServerContextFromKeyStore(ks: KeyStore): SSLContext {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, "test-keystore-pass".toCharArray())
        }
        return SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, null, null)
        }
    }

    @Test
    fun pinnedTlsTrustManagerValidatesExactCertificateAndRejectsMismatch() {
        val ksA = generateTestKeyStore("peerA", "glidedrop-peer-a")
        val ksB = generateTestKeyStore("peerB", "glidedrop-peer-b")
        val certA = ksA.getCertificate("peerA") as X509Certificate
        val certB = ksB.getCertificate("peerB") as X509Certificate

        val fpA = GlideDropNode.sha256FingerprintHex(certA)
        val colonFpA = fpA.chunked(2).joinToString(":").uppercase()
        val dashFpA = fpA.chunked(2).joinToString("-")

        // Matching fingerprint (raw, colon-delimited uppercase, dash-delimited) must succeed
        GlideDropNode.PinnedTlsTrustManager(fpA).checkServerTrusted(arrayOf(certA), "ECDHE_ECDSA")
        GlideDropNode.PinnedTlsTrustManager(colonFpA).checkServerTrusted(arrayOf(certA), "ECDHE_ECDSA")
        GlideDropNode.PinnedTlsTrustManager("  $dashFpA  ").checkServerTrusted(arrayOf(certA), "ECDHE_ECDSA")

        val tm = GlideDropNode.PinnedTlsTrustManager(fpA)

        // Mismatched certificate must throw CertificateException
        try {
            tm.checkServerTrusted(arrayOf(certB), "ECDHE_ECDSA")
            fail("Mismatched peer certificate must throw CertificateException")
        } catch (_: CertificateException) {
            // Expected
        }

        // Multi-cert chain where attacker leaf certB is followed by pinned certA must still reject leaf
        try {
            tm.checkServerTrusted(arrayOf(certB, certA), "ECDHE_ECDSA")
            fail("Multi-cert chain with untrusted leaf must throw CertificateException")
        } catch (_: CertificateException) {
            // Expected
        }

        // Empty or null chain must throw CertificateException
        try {
            tm.checkServerTrusted(emptyArray<X509Certificate>(), "ECDHE_ECDSA")
            fail("Empty certificate chain must throw CertificateException")
        } catch (_: CertificateException) {
            // Expected
        }
        try {
            tm.checkServerTrusted(null, "ECDHE_ECDSA")
            fail("Null certificate chain must throw CertificateException")
        } catch (_: CertificateException) {
            // Expected
        }

        // Client cert auth on server-pinning TrustManager must reject with CertificateException
        try {
            tm.checkClientTrusted(arrayOf(certA), "ECDHE_ECDSA")
            fail("checkClientTrusted must throw CertificateException")
        } catch (_: CertificateException) {
            // Expected
        }

        // Invalid or empty pin strings must fail closed at construction
        for (badPin in listOf("", "   ", "deadbeef", "zz".repeat(32), "a".repeat(63), "a".repeat(65))) {
            assertFalse("Expected isValidSha256Fingerprint to reject '$badPin'", GlideDropNode.isValidSha256Fingerprint(badPin))
            try {
                GlideDropNode.PinnedTlsTrustManager(badPin)
                fail("Invalid fingerprint '$badPin' must be rejected")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
        assertFalse(GlideDropNode.isValidSha256Fingerprint(null))
        assertTrue(GlideDropNode.isValidSha256Fingerprint(fpA))
        assertTrue(GlideDropNode.isValidSha256Fingerprint(colonFpA))
        assertTrue(GlideDropNode.isValidSha256Fingerprint("  $dashFpA  "))
    }

    @Test
    fun pinnedClientSslContextEnforcesHandshakePinningOverLoopbackTls() {
        val ksA = generateTestKeyStore("srvA", "glidedrop-srv-a")
        val ksB = generateTestKeyStore("srvB", "glidedrop-srv-b")
        val certA = ksA.getCertificate("srvA") as X509Certificate
        val certB = ksB.getCertificate("srvB") as X509Certificate
        val fpA = GlideDropNode.sha256FingerprintHex(certA)
        val fpB = GlideDropNode.sha256FingerprintHex(certB)

        val serverCtx = buildServerContextFromKeyStore(ksA)
        val srv = (serverCtx.serverSocketFactory.createServerSocket(0, 8, InetAddress.getByName("127.0.0.1")) as SSLServerSocket).apply {
            soTimeout = 5_000
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val serverFuture = executor.submit {
                repeat(4) {
                    try {
                        (srv.accept() as SSLSocket).use { client ->
                            client.soTimeout = 5_000
                            client.startHandshake()
                            client.outputStream.write("OK".toByteArray(StandardCharsets.US_ASCII))
                            client.outputStream.flush()
                        }
                    } catch (_: Throwable) {
                        // Expected on rejected client handshakes
                    }
                }
            }

            // 1. Pinned fingerprint matching server cert A must succeed (leaves endpointIdentificationAlgorithm unset for self-signed P2P cert)
            val matchingCtx = GlideDropNode.buildPinnedClientSslContext(fpA)
            (matchingCtx.socketFactory.createSocket("127.0.0.1", srv.localPort) as SSLSocket).use { tls ->
                tls.soTimeout = 5_000
                GlideDropNode.configureClientTlsSocket(tls, isPinned = true)
                assertNull(tls.sslParameters.endpointIdentificationAlgorithm)
                tls.startHandshake()
                val buf = ByteArray(2)
                assertEquals(2, tls.inputStream.read(buf))
                assertEquals("OK", String(buf, StandardCharsets.US_ASCII))
            }

            // 2. Mismatched fingerprint (simulating MitM cert) must abort TLS handshake
            val wrongPinCtx = GlideDropNode.buildPinnedClientSslContext(fpB)
            (wrongPinCtx.socketFactory.createSocket("127.0.0.1", srv.localPort) as SSLSocket).use { tls ->
                tls.soTimeout = 5_000
                GlideDropNode.configureClientTlsSocket(tls, isPinned = true)
                try {
                    tls.startHandshake()
                    fail("TLS handshake with mismatched pinned fingerprint must fail")
                } catch (_: SSLHandshakeException) {
                    // Expected
                } catch (_: CertificateException) {
                    // Expected
                }
            }

            // 3. Default platform SSLContext without pin must configure HTTPS endpoint identification and reject untrusted self-signed cert
            val defaultCtx = GlideDropNode.buildDefaultClientSslContext()
            (defaultCtx.socketFactory.createSocket("127.0.0.1", srv.localPort) as SSLSocket).use { tls ->
                tls.soTimeout = 5_000
                GlideDropNode.configureClientTlsSocket(tls, isPinned = false)
                assertEquals("HTTPS", tls.sslParameters.endpointIdentificationAlgorithm)
                try {
                    tls.startHandshake()
                    fail("Default TrustManager must reject untrusted self-signed server certificate")
                } catch (_: SSLHandshakeException) {
                    // Expected
                } catch (_: CertificateException) {
                    // Expected
                }
            }

            // 4. Even if server cert is in trust store, configureClientTlsSocket(isPinned = false) enforces HTTPS hostname/IP verification
            val tmfA = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ksA) }
            val trustedCtxA = SSLContext.getInstance("TLS").apply { init(null, tmfA.trustManagers, null) }
            (trustedCtxA.socketFactory.createSocket("127.0.0.1", srv.localPort) as SSLSocket).use { tls ->
                tls.soTimeout = 5_000
                GlideDropNode.configureClientTlsSocket(tls, isPinned = false)
                assertEquals("HTTPS", tls.sslParameters.endpointIdentificationAlgorithm)
                try {
                    tls.startHandshake()
                    fail("HTTPS endpoint identification must reject CN=glidedrop-srv-a for 127.0.0.1")
                } catch (_: javax.net.ssl.SSLException) {
                    // Expected
                } catch (_: CertificateException) {
                    // Expected
                }
            }

            serverFuture.get(5, TimeUnit.SECONDS)
        } finally {
            runCatching { srv.close() }
            executor.shutdownNow()
        }
    }

    @Test
    fun ephemeralBleFrameKeyAndW2p2SessionKeyDomainSeparation() {
        val pairA = GlideDropNode.generateEphemeralEcdhKeyPair()
        val pairB = GlideDropNode.generateEphemeralEcdhKeyPair()
        val sessionId = GlideDropNode.newW2p2SessionId()
        val matA = GlideDropNode.deriveW2p2SessionMaterial(
            pairA.privateKey, pairB.publicKey.encoded, sessionId,
            pairA.publicKey.encoded, pairB.publicKey.encoded, "aa".repeat(32), "bb".repeat(32)
        )
        val bleFrameKeyA = GlideDropNode.deriveBleFrameKey(pairA.privateKey, pairB.publicKey.encoded)
        val bleFrameKeyB = GlideDropNode.deriveBleFrameKey(pairB.privateKey, pairA.publicKey.encoded)

        assertEquals(32, bleFrameKeyA.size)
        assertArrayEquals("Both peers must derive identical ephemeral BLE frame keys", bleFrameKeyA, bleFrameKeyB)
        assertFalse("BLE frame key must be domain-separated from W2P2 session key", bleFrameKeyA.contentEquals(matA.sessionKey))

        val payload = "ephemeral-ble-metadata-and-archive".toByteArray(StandardCharsets.UTF_8)
        val encrypted = GlideDropNode.encryptAesGcm(payload, bleFrameKeyA)
        assertArrayEquals(payload, testDecryptAesGcm(encrypted, bleFrameKeyB))

        val pairC = GlideDropNode.generateEphemeralEcdhKeyPair()
        val wrongKey = GlideDropNode.deriveBleFrameKey(pairC.privateKey, pairB.publicKey.encoded)
        try {
            testDecryptAesGcm(encrypted, wrongKey)
            fail("Decrypting ADRE payload with wrong ephemeral ECDH key must fail")
        } catch (_: java.security.GeneralSecurityException) {
            // Expected
        }
    }

    @Test
    fun crossLanguageBleFrameKeyVectorMatchesSwift() {
        val p2Data = ByteArray(32) { (it + 33).toByte() }
        val s = BigInteger(1, p2Data)

        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        val ecSpec = params.getParameterSpec(ECParameterSpec::class.java)
        val priv2 = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(s, ecSpec))

        val pub1Der = Base64.getDecoder().decode(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUVw9brnjlrkE0/7Kf1T9zQzB6Ze/N13KUVrQpsO0A19FNr46UPMY+/mlR1kCoiFQK+8NV+CMU7LMClbxfZ+TVA=="
        )

        val bleFrameKey = GlideDropNode.deriveBleFrameKey(priv2, pub1Der)
        val rawSecret = GlideDropNode.deriveEcdhRawSecret(priv2, pub1Der)
        val expectedBle = MessageDigest.getInstance("SHA-256").run {
            update(rawSecret)
            update("GlideDrop-v2-BleFrameKey".toByteArray(StandardCharsets.UTF_8))
            digest()
        }
        assertArrayEquals(expectedBle, bleFrameKey)
        // Hardcoded literal check matching Swift CryptoKit vector:
        assertEquals("YrIYKl4YCHCjpy5kHceecyO0ix53rFC6MNbj+dzP6Rg=", Base64.getEncoder().encodeToString(bleFrameKey))
    }

    @Test
    fun sha256FingerprintValidationRejectsEmptyAndMalformedPins() {
        val valid = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        assertTrue(GlideDropNode.isValidSha256Fingerprint(valid))
        assertTrue(GlideDropNode.isValidSha256Fingerprint(valid.uppercase().chunked(2).joinToString(":")))
        assertFalse(GlideDropNode.isValidSha256Fingerprint(null))
        assertFalse(GlideDropNode.isValidSha256Fingerprint(""))
        assertFalse(GlideDropNode.isValidSha256Fingerprint("   "))
        assertFalse(GlideDropNode.isValidSha256Fingerprint("012345"))
        assertFalse(GlideDropNode.isValidSha256Fingerprint("z".repeat(64)))
    }

    @Test
    fun w2p2JoinReplyTimeoutAccommodatesMacDhcpAndInteractivePrompt() {
        assertTrue(
            "Android W2P2 joinReply timeout must exceed Mac 60s prompt + 25s DHCP + overhead",
            GlideDropNode.W2P2_JOIN_REPLY_TIMEOUT_MS >= 95_000L
        )
        assertTrue(
            "Android ADRE ACK timeout must accommodate Mac 60s interactive prompt",
            GlideDropNode.ADRE_ACK_TIMEOUT_MS >= 60_000L
        )
    }

    @Test
    fun validPeerTransferIpAndCidrValidationHandlesRfc1918AndDynamicSubnets() {
        // Exact RFC 1918 172.16.0.0/12 boundaries
        assertFalse(GlideDropNode.isValidPeerTransferIp("172.15.255.255"))
        assertTrue(GlideDropNode.isValidPeerTransferIp("172.16.0.1"))
        assertTrue(GlideDropNode.isValidPeerTransferIp("172.31.255.254"))
        assertFalse(GlideDropNode.isValidPeerTransferIp("172.32.0.1"))

        // Reject loopback, unspecified, multicast, public IPv4/IPv6
        assertFalse(GlideDropNode.isValidPeerTransferIp("127.0.0.1"))
        assertFalse(GlideDropNode.isValidPeerTransferIp("::1"))
        assertFalse(GlideDropNode.isValidPeerTransferIp("8.8.8.8"))
        assertFalse(GlideDropNode.isValidPeerTransferIp("2606:4700:4700::1111"))

        // Accept IPv6 link-local & ULA
        assertTrue(GlideDropNode.isValidPeerTransferIp("fe80::1%awdl0"))
        assertTrue(GlideDropNode.isValidPeerTransferIp("fd12:3456::1"))

        // Dynamic P2P subnet CIDR check & fail-closed invalid/zero prefix handling
        val cidr = GlideDropNode.computeNetworkCidr("192.168.73.129", 25)
        assertEquals("192.168.73.128/25", cidr)
        assertNull(GlideDropNode.computeNetworkCidr("192.168.73.129", 0))
        assertNull(GlideDropNode.computeNetworkCidr("192.168.73.129", -1))
        assertNull(GlideDropNode.computeNetworkCidr("192.168.73.129", 33))
        assertNull(GlideDropNode.computeNetworkCidr("", 24))
        assertNull(GlideDropNode.computeNetworkCidr("not-an-ip", 24))
        assertNull(GlideDropNode.parseCidr("0.0.0.0/0"))
        assertNull(GlideDropNode.parseCidr("::/0"))
        val parsed = listOf(GlideDropNode.parseCidr(cidr!!)!!)
        assertTrue(GlideDropNode.isIpInCidrList("192.168.73.200", parsed))
        assertFalse(GlideDropNode.isIpInCidrList("192.168.73.10", parsed))
    }

    @Test
    fun receiverClientAllowedEnforcesActiveP2pCidrAndDeniesLoopbackByDefault() {
        // With no active P2P subnet (emptyList), no P2P IP is allowed by default
        assertFalse(GlideDropNode.isReceiverClientAllowed("192.168.49.1"))
        assertFalse(GlideDropNode.isReceiverClientAllowed("192.168.73.42"))
        assertFalse(GlideDropNode.isReceiverRequestClientAllowed("192.168.49.1", hasActiveSessionToken = false))

        val dynamicSubnets = listOf(GlideDropNode.parseCidr("192.168.73.0/24")!!)
        assertTrue(GlideDropNode.isReceiverClientAllowed("192.168.73.42", dynamicSubnets))
        assertFalse(GlideDropNode.isReceiverClientAllowed("192.168.49.42", dynamicSubnets))
        assertFalse(GlideDropNode.isReceiverClientAllowed("127.0.0.1", dynamicSubnets))
        assertFalse(GlideDropNode.isReceiverClientAllowed("::1", dynamicSubnets))
        assertTrue(GlideDropNode.isReceiverClientAllowed("127.0.0.1", dynamicSubnets, allowLoopback = true))

        // A session token must not bypass strict active-P2P-subnet admission.
        assertFalse(GlideDropNode.isReceiverRequestClientAllowed("192.168.1.42", dynamicSubnets, hasActiveSessionToken = false))
        assertFalse(GlideDropNode.isReceiverRequestClientAllowed("192.168.1.42", dynamicSubnets, hasActiveSessionToken = true))
        assertFalse(GlideDropNode.isReceiverRequestClientAllowed("8.8.8.8", dynamicSubnets, hasActiveSessionToken = true))
        assertFalse(GlideDropNode.isReceiverRequestClientAllowed("127.0.0.1", dynamicSubnets, hasActiveSessionToken = true))
    }

    @Test
    fun productionAndroidSourcesContainNoHardcodedP2pIpDefaults() {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val androidMainDir = listOf(
            File(cwd, "src/main/java/io/github/jakharamit44/glidedrop"),
            File(cwd, "app/src/main/java/io/github/jakharamit44/glidedrop"),
            File(cwd, "android/app/src/main/java/io/github/jakharamit44/glidedrop")
        ).firstOrNull { it.isDirectory }
        assertTrue("Expected Android main source directory under ${cwd.absolutePath}", androidMainDir != null)
        val prodFiles = listOf(
            File(androidMainDir!!, "GlideDropNode.kt"),
            File(androidMainDir, "EmbeddedProxyServer.kt")
        )
        val forbidden = Regex("DEFAULT_P2P_|192\\.168\\.49|defaultP2pSubnets")
        for (f in prodFiles) {
            assertTrue("Expected production file to exist: ${f.absolutePath}", f.isFile)
            val content = f.readText(StandardCharsets.UTF_8)
            assertFalse(
                "Forbidden hardcoded P2P default found in ${f.name}",
                forbidden.containsMatchIn(content)
            )
        }
    }

    @Test
    fun parseJoinReplyHandlesV2ThreeFieldsAndLegacyOneField() {
        val v2 = GlideDropNode.parseJoinReply("OK 192.168.73.9\t9772\t9774\n")!!
        assertEquals("192.168.73.9", v2.macIp)
        assertEquals(9772, v2.macRxPort)
        assertEquals(9774, v2.udpKeepalivePort)

        // Legacy one-field and partial replies carry no runtime ports: no compiled-in fallback is allowed.
        assertNull(GlideDropNode.parseJoinReply("OK 192.168.49.5"))
        assertNull(GlideDropNode.parseJoinReply("OK 192.168.49.5\t9772"))
        assertNull(GlideDropNode.parseJoinReply("OK 192.168.49.5\t0\t9774"))

        val tabDelim = GlideDropNode.parseJoinReply("OK\t192.168.73.11\t9775\t9776")!!
        assertEquals("192.168.73.11", tabDelim.macIp)
        assertEquals(9775, tabDelim.macRxPort)
        assertEquals(9776, tabDelim.udpKeepalivePort)
        assertNull(GlideDropNode.parseJoinReply("OKAY 192.168.49.5"))
    }

    @Test
    fun bleScanParserRejectsSpoofedStandalone0xADxxWithoutVerifiedMacService() {
        val spoofedUuid = java.util.UUID.fromString("0000ad42-0000-1000-8000-00805f9b34fb")
        val unverified = GlideDropNode.parseMacBleAdvertisement(
            serviceUuids = listOf(spoofedUuid),
            macDataBytes = null,
            deviceName = "AD-42-Attacker"
        )
        assertFalse(unverified.hasMacService)
        assertEquals(0, unverified.psm)

        // Full 16-bit PSM > 255 in MAC_BLE_DATA_UUID payload (0x0123 LE = 291) with MAC_BLE_SERVICE_UUID
        val psmBytes = byteArrayOf(0x23, 0x01) + "Studio Mac".toByteArray(StandardCharsets.UTF_8)
        val verified = GlideDropNode.parseMacBleAdvertisement(
            serviceUuids = listOf(GlideDropNode.MAC_BLE_SERVICE_UUID, spoofedUuid),
            macDataBytes = psmBytes,
            deviceName = "IgnoredName"
        )
        assertTrue(verified.hasMacService)
        assertEquals(291, verified.psm)
        assertEquals("Studio Mac", verified.displayName)

        // Non-SIG 128-bit UUID with ADxx in upper bits must NOT be parsed as a 16-bit PSM
        val nonSigUuid = java.util.UUID.fromString("1234ad42-5678-1000-8000-00805f9b34fb")
        val noPsmFromRandom128 = GlideDropNode.parseMacBleAdvertisement(
            serviceUuids = listOf(GlideDropNode.MAC_BLE_SERVICE_UUID, nonSigUuid),
            macDataBytes = null,
            deviceName = ""
        )
        assertTrue(noPsmFromRandom128.hasMacService)
        assertEquals(0, noPsmFromRandom128.psm)

        // Valid Bluetooth SIG 16-bit 0xADxx UUID alongside MAC_BLE_SERVICE_UUID extracts PSM
        val sigPsm = GlideDropNode.parseMacBleAdvertisement(
            serviceUuids = listOf(GlideDropNode.MAC_BLE_SERVICE_UUID, spoofedUuid),
            macDataBytes = null,
            deviceName = ""
        )
        assertTrue(sigPsm.hasMacService)
        assertEquals(0x42, sigPsm.psm)
    }

    @Test
    fun sessionBearerTokenValidationEnforcesMatchAndExpiry() {
        val tok = "a1b2c3d4".repeat(8)
        val now = 1_700_000_000_000L
        val active = mapOf(tok to (now + 60_000L))
        assertTrue(GlideDropNode.isValidSessionBearerToken(tok, active, now))
        assertTrue(GlideDropNode.isValidSessionBearerToken("  ${tok.uppercase()}  ", active, now))
        assertFalse(GlideDropNode.isValidSessionBearerToken("f".repeat(64), active, now))
        assertFalse(GlideDropNode.isValidSessionBearerToken(tok, active, now + 60_001L))
        assertFalse(GlideDropNode.isValidSessionBearerToken("short", active, now))
    }

    @Test
    fun sessionBearerTokenStateEnforcesPeerTlsFingerprintBinding() {
        val tok = "1234abcd".repeat(8)
        val expectedFp = "aa".repeat(32)
        val wrongFp = "bb".repeat(32)
        val now = 1_700_000_000_000L
        val boundStates = mapOf(
            tok to GlideDropNode.Companion.IncomingSessionTokenState(
                expiresAtMs = now + 60_000L,
                preApprovedTransfer = false,
                peerTlsFingerprint = expectedFp
            )
        )
        assertTrue(GlideDropNode.isValidSessionBearerTokenState(tok, boundStates, expectedFp.uppercase(), now))
        assertFalse(GlideDropNode.isValidSessionBearerTokenState(tok, boundStates, wrongFp, now))
        assertFalse(GlideDropNode.isValidSessionBearerTokenState(tok, boundStates, null, now))
        assertFalse(GlideDropNode.isValidSessionBearerTokenState(tok, boundStates, "invalid-fp", now))
        assertFalse(GlideDropNode.isValidSessionBearerTokenState(tok, boundStates, expectedFp, now + 60_001L))

        val unboundStates = mapOf(
            tok to GlideDropNode.Companion.IncomingSessionTokenState(
                expiresAtMs = now + 60_000L,
                preApprovedTransfer = false,
                peerTlsFingerprint = null
            )
        )
        assertTrue(GlideDropNode.isValidSessionBearerTokenState(tok, unboundStates, null, now))
    }

    @Test
    fun httpChunkedReaderRejectsNegativeAndMalformedChunkSizes() {
        val valid = "5\r\nhello\r\n0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)
        val validBody = GlideDropNode.readHttpBodyBytesBounded(
            ByteArrayInputStream(valid),
            mapOf("transfer-encoding" to "chunked")
        )
        assertEquals("hello", String(validBody, StandardCharsets.US_ASCII))

        // Negative hex chunk size "-1" must throw HttpFramingException(400) (subclass of IOException, never IndexOutOfBoundsException)
        val negChunk = "-1\r\nhello\r\n0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)
        try {
            GlideDropNode.openHttpBodyStream(
                ByteArrayInputStream(negChunk),
                mapOf("transfer-encoding" to "chunked")
            ).readBytes()
            fail("Negative chunk size '-1' must be rejected")
        } catch (e: GlideDropNode.HttpFramingException) {
            assertEquals(400, e.statusCode)
        }

        // Non-hex chunk size must throw HttpFramingException(400)
        val badHex = "xyz\r\n0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)
        try {
            GlideDropNode.openHttpBodyStream(
                ByteArrayInputStream(badHex),
                mapOf("transfer-encoding" to "chunked")
            ).readBytes()
            fail("Malformed chunk size 'xyz' must be rejected")
        } catch (e: GlideDropNode.HttpFramingException) {
            assertEquals(400, e.statusCode)
        }

        // Missing CRLF after chunk payload must throw HttpFramingException(400)
        val badTerminator = "5\r\nhelloXX0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)
        try {
            GlideDropNode.openHttpBodyStream(
                ByteArrayInputStream(badTerminator),
                mapOf("transfer-encoding" to "chunked")
            ).readBytes()
            fail("Missing CRLF after chunk must be rejected")
        } catch (e: GlideDropNode.HttpFramingException) {
            assertEquals(400, e.statusCode)
        }
    }

    @Test
    fun httpRequestHeadEnforcesHeaderLimitsAndNumericValidation() {
        // 1. > 64 header lines -> 431
        val tooManyHeaders = buildString {
            append("POST /Discover HTTP/1.1\r\n")
            for (i in 1..65) append("X-H$i: val\r\n")
            append("\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        try {
            GlideDropNode.readHttpRequestHead(ByteArrayInputStream(tooManyHeaders))
            fail("Expected 431 for >64 headers")
        } catch (e: GlideDropNode.HttpFramingException) {
            assertEquals(431, e.statusCode)
        }

        // 2. > 16,384 cumulative header bytes -> 431
        val oversizedHeaders = buildString {
            append("POST /Discover HTTP/1.1\r\n")
            for (i in 1..4) append("X-Big-$i: ${"A".repeat(4500)}\r\n")
            append("\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        try {
            GlideDropNode.readHttpRequestHead(ByteArrayInputStream(oversizedHeaders))
            fail("Expected 431 for >16KB headers")
        } catch (e: GlideDropNode.HttpFramingException) {
            assertEquals(431, e.statusCode)
        }

        // 3. > 8,192 single line -> 431
        val longLine = "POST /Discover HTTP/1.1\r\nX-Long: ${"B".repeat(8200)}\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)
        try {
            GlideDropNode.readHttpRequestHead(ByteArrayInputStream(longLine))
            fail("Expected 431 for >8KB line")
        } catch (e: GlideDropNode.HttpFramingException) {
            assertEquals(431, e.statusCode)
        }

        // 4. Invalid Content-Length, TotalBytes, duplicate Content-Length, CL+TE -> 400
        val badRequests = listOf(
            "POST /Discover HTTP/1.1\r\nContent-Length: -1\r\n\r\n",
            "POST /Upload HTTP/1.1\r\nTotalBytes: -5\r\n\r\n",
            "POST /Ask HTTP/1.1\r\nContent-Length: 10\r\nTransfer-Encoding: chunked\r\n\r\n",
            "POST /Ask HTTP/1.1\r\nContent-Length: 5\r\nContent-Length: 10\r\n\r\n",
            "POST /Ask HTTP/1.1\r\nBad Header: 1\r\n\r\n"
        )
        for (req in badRequests) {
            try {
                GlideDropNode.readHttpRequestHead(ByteArrayInputStream(req.toByteArray(StandardCharsets.US_ASCII)))
                fail("Expected 400 Bad Request for: $req")
            } catch (e: GlideDropNode.HttpFramingException) {
                assertEquals(400, e.statusCode)
            }
        }
    }

    @Test
    fun httpMetaBodyReadCapsNonUploadPayloadsAtOneMebibyte() {
        val exactMax = ByteArray(GlideDropNode.MAX_HTTP_META_BODY_BYTES) { 0x41 }
        val ok = GlideDropNode.readHttpBodyBytesBounded(
            ByteArrayInputStream(exactMax),
            mapOf("content-length" to exactMax.size.toString())
        )
        assertEquals(GlideDropNode.MAX_HTTP_META_BODY_BYTES, ok.size)

        try {
            GlideDropNode.readHttpBodyBytesBounded(
                ByteArrayInputStream(ByteArray(0)),
                mapOf("content-length" to (GlideDropNode.MAX_HTTP_META_BODY_BYTES + 1).toString())
            )
            fail("Declared Content-Length > 1 MiB must fail with 413")
        } catch (e: GlideDropNode.HttpFramingException) {
            assertEquals(413, e.statusCode)
        }

        val chunkPayload = "A".repeat(GlideDropNode.MAX_HTTP_META_BODY_BYTES + 1)
        val chunkedWire = (Integer.toHexString(chunkPayload.length) + "\r\n" + chunkPayload + "\r\n0\r\n\r\n")
            .toByteArray(StandardCharsets.US_ASCII)
        try {
            GlideDropNode.readHttpBodyBytesBounded(
                ByteArrayInputStream(chunkedWire),
                mapOf("transfer-encoding" to "chunked")
            )
            fail("Chunked body > 1 MiB must fail with 413")
        } catch (e: GlideDropNode.HttpFramingException) {
            assertEquals(413, e.statusCode)
        }
    }

    @Test
    fun pendingMacTxAtomicClaimAllowsOnlySingleWinnerUnderConcurrency() {
        val tx = GlideDropNode.PendingMacTx(
            metaBytes = ByteArray(4),
            archiveBytes = ByteArray(0),
            entries = emptyList(),
            url = "https://example.com",
            label = "test",
            fileCount = 1,
            totalRawBytes = 0L,
            result = kotlinx.coroutines.CompletableDeferred()
        )
        val threads = 8
        val startGate = java.util.concurrent.CountDownLatch(1)
        val doneGate = java.util.concurrent.CountDownLatch(threads)
        val wins = java.util.concurrent.atomic.AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) {
                pool.submit {
                    startGate.await()
                    if (tx.tryClaim()) wins.incrementAndGet()
                    doneGate.countDown()
                }
            }
            startGate.countDown()
            assertTrue(doneGate.await(5, TimeUnit.SECONDS))
            assertEquals(1, wins.get())
            assertTrue(tx.isClaimed)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun wifiDirectPostTransferActionPreservesReuseOnSuccessAndCleansOrphanedLanGroup() {
        assertEquals(
            GlideDropNode.WifiDirectPostTransferAction.PRESERVE_FOR_REUSE_AND_SCHEDULE_TEARDOWN,
            GlideDropNode.resolveWifiDirectPostTransferAction(
                txSuccess = true,
                transferCancelled = false,
                isP2pHost = true,
                hasWifiDirectCreds = true
            )
        )
        assertEquals(
            GlideDropNode.WifiDirectPostTransferAction.CLEAR_AND_STOP_GROUP_NOW,
            GlideDropNode.resolveWifiDirectPostTransferAction(
                txSuccess = false,
                transferCancelled = false,
                isP2pHost = true,
                hasWifiDirectCreds = true
            )
        )
        assertEquals(
            GlideDropNode.WifiDirectPostTransferAction.CLEAR_AND_STOP_GROUP_NOW,
            GlideDropNode.resolveWifiDirectPostTransferAction(
                txSuccess = true,
                transferCancelled = true,
                isP2pHost = true,
                hasWifiDirectCreds = true
            )
        )
        assertEquals(
            GlideDropNode.WifiDirectPostTransferAction.CLEAR_AND_STOP_GROUP_NOW,
            GlideDropNode.resolveWifiDirectPostTransferAction(
                txSuccess = true,
                transferCancelled = false,
                isP2pHost = false,
                hasWifiDirectCreds = true
            )
        )
        assertEquals(
            GlideDropNode.WifiDirectPostTransferAction.CLEAR_ONLY,
            GlideDropNode.resolveWifiDirectPostTransferAction(
                txSuccess = true,
                transferCancelled = false,
                isP2pHost = false,
                hasWifiDirectCreds = false
            )
        )
    }

    @Test
    fun receiverClientAllowedRejectsMappedLoopbackAndRestrictedIpsEvenWithSessionToken() {
        val dynamicSubnets = listOf(GlideDropNode.parseCidr("192.168.73.0/24")!!)
        for (blocked in listOf("::ffff:127.0.0.1", "::", "0.0.0.0", "100.64.0.1", "169.254.169.254")) {
            assertFalse(
                "Expected $blocked to be rejected even with active session token",
                GlideDropNode.isReceiverRequestClientAllowed(blocked, dynamicSubnets, hasActiveSessionToken = true)
            )
        }
    }

    @Test
    fun largeFilesRefuseAutomaticBleFallbackAndKeepProtocolWireCap() {
        assertEquals(30_000_000L, GlideDropNode.MAX_ENCRYPTED_BLE_ARCHIVE_BYTES)
        assertEquals(5_000_000L, GlideDropNode.MAX_BLE_AUTO_FALLBACK_BYTES)
        assertTrue(GlideDropNode.shouldAllowBleAutoFallback(0L, hasEntries = false))
        assertTrue(GlideDropNode.shouldAllowBleAutoFallback(5_000_000L, hasEntries = true))
        assertFalse(GlideDropNode.shouldAllowBleAutoFallback(5_000_001L, hasEntries = true))
        assertFalse(GlideDropNode.shouldAllowBleAutoFallback(25_000_000L, hasEntries = true))
    }

    @Test
    fun overflowBleAdvWithoutExplicitPsmNeverRefreshesPeerWithoutGatt() {
        assertFalse(GlideDropNode.shouldRefreshMacPeerWithoutGatt(0))
        assertFalse(GlideDropNode.shouldRefreshMacPeerWithoutGatt(-1))
        assertTrue(GlideDropNode.shouldRefreshMacPeerWithoutGatt(192))
    }

    @Test
    fun w2p2ApprovedSessionTokenSkipsSecondAskPromptOnceAndRepeatsForTrustedPeer() {
        val now = 1_700_000_000_000L
        val tok = "a1b2c3d4".repeat(8)
        val macFp = "01234567".repeat(8)

        // Untrusted peer: first /Ask consumes pre-approved W2P2 consent (no 2nd popup);
        // reusing the same token for a second unrelated /Ask requires fresh consent.
        val activeUntrusted = mutableMapOf(
            tok to GlideDropNode.Companion.IncomingSessionTokenState(
                expiresAtMs = now + 60_000L,
                preApprovedTransfer = true,
                peerTlsFingerprint = macFp
            )
        )
        assertTrue(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                "  ${tok.uppercase()}  ",
                activeUntrusted,
                trustedPeerFingerprints = emptySet(),
                nowMs = now
            )
        )
        assertFalse(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                tok,
                activeUntrusted,
                trustedPeerFingerprints = emptySet(),
                nowMs = now
            )
        )

        // Trusted peer ("Always allow this Mac"): requires matching verified mTLS client cert fingerprint
        val activeTrusted = mutableMapOf(
            tok to GlideDropNode.Companion.IncomingSessionTokenState(
                expiresAtMs = now + 60_000L,
                preApprovedTransfer = false,
                peerTlsFingerprint = macFp
            )
        )
        // Without verified mTLS client cert, trusted fingerprint bypass must fail closed
        assertFalse(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                tok,
                activeTrusted,
                trustedPeerFingerprints = setOf(macFp),
                nowMs = now,
                verifiedClientTlsFingerprint = null
            )
        )
        // With mismatched mTLS client cert, trusted fingerprint bypass must fail closed
        assertFalse(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                tok,
                activeTrusted,
                trustedPeerFingerprints = setOf(macFp),
                nowMs = now,
                verifiedClientTlsFingerprint = "f".repeat(64)
            )
        )
        // With verified matching mTLS client cert, trusted peer auto-approves repeatedly
        assertTrue(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                tok,
                activeTrusted,
                trustedPeerFingerprints = setOf(macFp),
                nowMs = now,
                verifiedClientTlsFingerprint = macFp
            )
        )
        assertTrue(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                tok,
                activeTrusted,
                trustedPeerFingerprints = setOf(macFp),
                nowMs = now,
                verifiedClientTlsFingerprint = macFp
            )
        )
        // Expired token must fail closed even for a trusted peer with verified mTLS cert
        assertFalse(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                tok,
                activeTrusted,
                trustedPeerFingerprints = setOf(macFp),
                nowMs = now + 60_001L,
                verifiedClientTlsFingerprint = macFp
            )
        )
    }

    @Test
    fun w2p2IdentityProofVerifiesValidMacCertAndRejectsSpoof() {
        val ks = generateTestKeyStore("w2p2-mac", "glidedrop-mac")
        val cert = ks.getCertificate("w2p2-mac") as X509Certificate
        val privKey = ks.getKey("w2p2-mac", "test-keystore-pass".toCharArray()) as java.security.PrivateKey
        val fpHex = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString("") { "%02x".format(java.util.Locale.US, it) }
        val pubB64 = Base64.getEncoder().encodeToString("fake-ecdh-pub".toByteArray(StandardCharsets.UTF_8))
        val sessHex = "ab".repeat(GlideDropNode.W2P2_SESSION_ID_BYTES)
        val msg = "GlideDrop-W2P2-IdProof\n${GlideDropNode.W2P2_PROTOCOL_VERSION}\n$pubB64\n$fpHex\n$sessHex"
        val sigBytes = java.security.Signature.getInstance("SHA256withECDSA").run {
            initSign(privKey)
            update(msg.toByteArray(StandardCharsets.UTF_8))
            sign()
        }
        val certB64 = Base64.getEncoder().encodeToString(cert.encoded)
        val sigB64 = Base64.getEncoder().encodeToString(sigBytes)

        val parsed = GlideDropNode.parseW2p2Request("${GlideDropNode.W2P2_PROTOCOL_VERSION}\t$pubB64\t$fpHex\t$sessHex\t$certB64\t$sigB64")
        assertTrue(GlideDropNode.verifyW2p2IdentityProof(parsed))

        // Spoofed fingerprint claiming another trusted cert without matching cert/sig fails
        val spoofed = GlideDropNode.parseW2p2Request("${GlideDropNode.W2P2_PROTOCOL_VERSION}\t$pubB64\t${"c".repeat(64)}\t$sessHex\t$certB64\t$sigB64")
        assertFalse(GlideDropNode.verifyW2p2IdentityProof(spoofed))

        // Missing proof fields (4-field W2P2) fails identity verification
        val unproven = GlideDropNode.parseW2p2Request("${GlideDropNode.W2P2_PROTOCOL_VERSION}\t$pubB64\t$fpHex\t$sessHex")
        assertFalse(GlideDropNode.verifyW2p2IdentityProof(unproven))
    }

    @Test
    fun uriSecurityRejectsAppPrivatePathsAndUserInfo() {
        val roots = listOf("/data/user/0/io.github.jakharamit44.glidedrop", "/proc")
        assertTrue(UriSecurity.isPathInsideAnyRoot("/data/user/0/io.github.jakharamit44.glidedrop/shared_prefs/glidedrop_prefs.xml", roots))
        assertTrue(UriSecurity.isPathInsideAnyRoot("/proc/self/environ", roots))
        assertFalse(UriSecurity.isPathInsideAnyRoot("/storage/emulated/0/Download/photo.jpg", roots))
        assertFalse(UriSecurity.isSafeWebUrl("https://user:pass@example.com/"))
        assertFalse(UriSecurity.isSafeWebUrl("https://example.com/\u202eevil"))
        assertTrue(UriSecurity.isSafeWebUrl("https://example.com/path?x=1"))
    }

    @Test
    fun buildServerTrustManagersAllowsSelfSignedClientCertOverRealTlsAndPinsSession() {
        val tms = GlideDropNode.buildServerTrustManagers()
        assertEquals(1, tms.size)
        val tm = tms[0] as GlideDropNode.P2pSelfSignedClientTrustManager
        assertEquals(0, tm.acceptedIssuers.size)

        var emptyClientRejected = false
        try {
            tm.checkClientTrusted(emptyArray(), "ECDHE_ECDSA")
        } catch (_: CertificateException) {
            emptyClientRejected = true
        }
        assertTrue(emptyClientRejected)

        var serverTrustRejected = false
        try {
            val dummyKs = generateTestKeyStore("dummy-srv", "srv")
            val dummyCert = dummyKs.getCertificate("dummy-srv") as X509Certificate
            tm.checkServerTrusted(arrayOf(dummyCert), "ECDHE_ECDSA")
        } catch (_: CertificateException) {
            serverTrustRejected = true
        }
        assertTrue(serverTrustRejected)

        val serverKs = generateTestKeyStore("srv-alias", "glidedrop-srv")
        val clientKs = generateTestKeyStore("cli-alias", "glidedrop-mac")
        val serverCert = serverKs.getCertificate("srv-alias") as X509Certificate
        val clientCert = clientKs.getCertificate("cli-alias") as X509Certificate
        val serverFp = GlideDropNode.sha256FingerprintHex(serverCert)
        val clientFp = GlideDropNode.sha256FingerprintHex(clientCert)

        val srvKmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(serverKs, "test-keystore-pass".toCharArray())
        }
        val srvCtx = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(srvKmf.keyManagers, tms, java.security.SecureRandom())
        }
        val cliKmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(clientKs, "test-keystore-pass".toCharArray())
        }
        val cliCtx = javax.net.ssl.SSLContext.getInstance("TLS").apply {
            init(cliKmf.keyManagers, arrayOf<javax.net.ssl.TrustManager>(GlideDropNode.PinnedTlsTrustManager(serverFp)), java.security.SecureRandom())
        }

        val serverSocket = (srvCtx.serverSocketFactory.createServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1")) as javax.net.ssl.SSLServerSocket).apply {
            wantClientAuth = true
        }
        val observedClientFp = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val serverThread = Thread {
            serverSocket.accept().use { s ->
                val sslSock = s as javax.net.ssl.SSLSocket
                sslSock.startHandshake()
                val peerCert = sslSock.session.peerCertificates.firstOrNull() as? X509Certificate
                if (peerCert != null) {
                    observedClientFp.set(GlideDropNode.sha256FingerprintHex(peerCert))
                }
            }
        }
        serverThread.start()
        try {
            (cliCtx.socketFactory.createSocket("127.0.0.1", serverSocket.localPort) as javax.net.ssl.SSLSocket).use { c ->
                c.startHandshake()
            }
            serverThread.join(5_000)
        } finally {
            runCatching { serverSocket.close() }
        }

        assertEquals(clientFp, observedClientFp.get())
        val token = "c".repeat(64)
        val activeTokens = mutableMapOf(
            token to GlideDropNode.Companion.IncomingSessionTokenState(
                expiresAtMs = System.currentTimeMillis() + 60_000L,
                preApprovedTransfer = false,
                peerTlsFingerprint = clientFp
            )
        )
        assertTrue(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                token,
                activeTokens,
                trustedPeerFingerprints = setOf(clientFp),
                verifiedClientTlsFingerprint = observedClientFp.get()
            )
        )
        // Reusable across subsequent mTLS requests with the same verified client fingerprint
        assertTrue(
            GlideDropNode.isOrConsumePreApprovedSessionBearerToken(
                token,
                activeTokens,
                trustedPeerFingerprints = setOf(clientFp),
                verifiedClientTlsFingerprint = observedClientFp.get()
            )
        )
    }

    @Test
    fun evaluateW2p2OutgoingReplyEnforcesEcdsaProofBeforeTrustedSkip() {
        val ks = generateTestKeyStore("w2p2-reply", "glidedrop-mac")
        val cert = ks.getCertificate("w2p2-reply") as X509Certificate
        val privKey = ks.getKey("w2p2-reply", "test-keystore-pass".toCharArray()) as java.security.PrivateKey
        val macFp = GlideDropNode.sha256FingerprintHex(cert)
        val macPubB64 = Base64.getEncoder().encodeToString("mac-ecdh-pub".toByteArray(StandardCharsets.UTF_8))
        val sessionId = ByteArray(GlideDropNode.W2P2_SESSION_ID_BYTES) { (it + 7).toByte() }
        val sessHex = GlideDropNode.bytesToHex(sessionId)

        fun signDomain(domain: String): String {
            val msg = "$domain\n${GlideDropNode.W2P2_PROTOCOL_VERSION}\n$macPubB64\n$macFp\n$sessHex"
            val sig = java.security.Signature.getInstance("SHA256withECDSA").run {
                initSign(privKey)
                update(msg.toByteArray(StandardCharsets.UTF_8))
                sign()
            }
            return Base64.getEncoder().encodeToString(sig)
        }

        val certB64 = Base64.getEncoder().encodeToString(cert.encoded)
        val validReplySig = signDomain(GlideDropNode.W2P2_REPLY_PROOF_DOMAIN)
        val crossDomainIdSig = signDomain(GlideDropNode.W2P2_ID_PROOF_DOMAIN)

        assertEquals(
            GlideDropNode.Companion.W2p2ReplyAuthOutcome.TRUSTED_VERIFIED,
            GlideDropNode.evaluateW2p2OutgoingReply(
                macPubB64, macFp, sessionId, certB64, validReplySig,
                isTrustedPeerFn = { it == macFp }, autoAccept = false
            )
        )
        assertEquals(
            GlideDropNode.Companion.W2p2ReplyAuthOutcome.PROMPT_REQUIRED_VERIFIED,
            GlideDropNode.evaluateW2p2OutgoingReply(
                macPubB64, macFp, sessionId, certB64, validReplySig,
                isTrustedPeerFn = { false }, autoAccept = false
            )
        )
        // Missing proof must fail closed even if fingerprint is trusted
        assertEquals(
            GlideDropNode.Companion.W2p2ReplyAuthOutcome.REJECT_INVALID_PROOF,
            GlideDropNode.evaluateW2p2OutgoingReply(
                macPubB64, macFp, sessionId, null, null,
                isTrustedPeerFn = { it == macFp }, autoAccept = false
            )
        )
        // Spoofed/tampered or cross-domain signature must fail closed even under autoAccept
        assertEquals(
            GlideDropNode.Companion.W2p2ReplyAuthOutcome.REJECT_INVALID_PROOF,
            GlideDropNode.evaluateW2p2OutgoingReply(
                macPubB64, macFp, sessionId, certB64, crossDomainIdSig,
                isTrustedPeerFn = { true }, autoAccept = true
            )
        )
        assertEquals(
            GlideDropNode.Companion.W2p2ReplyAuthOutcome.REJECT_INVALID_PROOF,
            GlideDropNode.evaluateW2p2OutgoingReply(
                macPubB64, "d".repeat(64), sessionId, certB64, validReplySig,
                isTrustedPeerFn = { true }, autoAccept = false
            )
        )
        assertEquals(
            GlideDropNode.Companion.W2p2ReplyAuthOutcome.REJECT_INVALID_PROOF,
            GlideDropNode.evaluateW2p2OutgoingReply(
                macPubB64, macFp, sessionId, certB64, null,
                isTrustedPeerFn = { true }, autoAccept = false
            )
        )
    }

    @Test
    fun sanitizeUiTextAndHistoryFieldStripTsvCrlfAndBiDiControls() {
        val sneaky = "MacBook\tPro\r\n999\thttps://evil.test\u202E\u2066" + String(Character.toChars(0xE0041))
        val cleanUi = GlideDropNode.sanitizeUiText(sneaky)
        val cleanHist = GlideDropNode.sanitizeHistoryField(sneaky)
        for (clean in listOf(cleanUi, cleanHist)) {
            assertFalse(clean.contains('\t'))
            assertFalse(clean.contains('\r'))
            assertFalse(clean.contains('\n'))
            assertFalse(clean.contains('\u202E'))
            assertFalse(clean.contains('\u2066'))
            assertTrue(clean.contains("MacBook Pro 999 https://evil.test"))
        }
        assertEquals("Fallback", GlideDropNode.sanitizeUiText("\r\n\t\u202E", fallback = "Fallback"))
    }

    @Test
    fun emptyUserInfoAtUrlAndMissingProofUnderAutoAcceptAreRejected() {
        assertFalse(UriSecurity.isSafeWebUrl("https://@evil.example/path"))
        assertFalse(UriSecurity.isSafeWebUrl("https://user@evil.example/path"))
        assertTrue(UriSecurity.isSafeWebUrl("https://youtube.com/@mkbhd"))

        val ks = generateTestKeyStore("w2p2-auto", "glidedrop-mac")
        val cert = ks.getCertificate("w2p2-auto") as X509Certificate
        val macFp = GlideDropNode.sha256FingerprintHex(cert)
        val macPubB64 = Base64.getEncoder().encodeToString("mac-pub".toByteArray(StandardCharsets.UTF_8))
        val sessionId = ByteArray(GlideDropNode.W2P2_SESSION_ID_BYTES) { 1 }
        assertEquals(
            GlideDropNode.Companion.W2p2ReplyAuthOutcome.REJECT_INVALID_PROOF,
            GlideDropNode.evaluateW2p2OutgoingReply(
                macPubB64, macFp, sessionId, null, null,
                isTrustedPeerFn = { false }, autoAccept = true
            )
        )
        assertFalse(GlideDropNode.isTrustedPeerAutoAccept(autoAccept = true, fingerprint = macFp) { false })
        assertTrue(GlideDropNode.isTrustedPeerAutoAccept(autoAccept = true, fingerprint = macFp) { it == macFp })
        assertFalse(GlideDropNode.isTrustedPeerAutoAccept(autoAccept = false, fingerprint = macFp) { it == macFp })
    }

    @Test
    fun contentAuthorityWithAtSignAndSasCodeSymmetryAreEnforced() {
        val pkg = "io.github.jakharamit44.glidedrop"
        assertFalse(UriSecurity.isSafeContentAuthority(pkg, "0@$pkg.fileprovider"))
        assertFalse(UriSecurity.isSafeContentAuthority(pkg, "$pkg.fileprovider"))
        assertFalse(UriSecurity.isSafeContentAuthority(pkg, ""))
        assertTrue(UriSecurity.isSafeContentAuthority(pkg, "com.android.providers.downloads.documents"))

        val fpA = "12".repeat(32)
        val fpB = "ab".repeat(32)
        val codeAB = GlideDropProtocolCore.computeSasVerificationCode(fpA, fpB)
        val codeBA = GlideDropProtocolCore.computeSasVerificationCode(fpB, fpA)
        assertTrue(codeAB.matches(Regex("^\\d{3} \\d{3}$")))
        assertEquals(codeAB, codeBA)
    }
}
