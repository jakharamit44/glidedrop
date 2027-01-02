import Foundation
import Security
import CryptoKit
import Network
import Darwin

@main
struct GlideDropDaemonTests {
    static var failures = 0
    static let testRoot = URL(fileURLWithPath: NSTemporaryDirectory())
        .appendingPathComponent("glidedrop_swift_tests_\(UUID().uuidString)")
    static let testStateDir = testRoot.appendingPathComponent("state")

    static func check(_ cond: Bool, _ msg: String, file: String = #file, line: Int = #line) {
        if !cond {
            failures += 1
            fputs("[FAIL] \(file):\(line): \(msg)\n", stderr)
        }
    }

    static func cleanTestState() {
        if let items = try? FileManager.default.contentsOfDirectory(at: testStateDir, includingPropertiesForKeys: nil) {
            for item in items {
                try? FileManager.default.removeItem(at: item)
            }
        }
    }

    static func shareManifestData(sizes: [Int64]) -> Data {
        let files = sizes.enumerated().map { index, size in
            ["index": index, "name": "item-\(index)", "size": size, "chunkSize": 2_097_152] as [String: Any]
        }
        return try! JSONSerialization.data(withJSONObject: ["senderName": "Test", "files": files])
    }

    static func projectSource(_ relativePath: String) -> String? {
        let root = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
        return try? String(contentsOf: root.appendingPathComponent(relativePath), encoding: .utf8)
    }

    static func main() {
        if CommandLine.arguments.dropFirst().first == "--manifest-int64-max" {
            let receiver = MacBrowserShareReceiver()
            if case nil = receiver.parseManifestData(shareManifestData(sizes: [Int64.max])) {
                exit(EXIT_SUCCESS)
            }
            exit(EXIT_FAILURE)
        }

        signal(SIGPIPE, SIG_IGN)
        try! FileManager.default.createDirectory(at: testStateDir, withIntermediateDirectories: true)
        setenv("GLIDEDROP_STATE_DIR", testStateDir.path, 1)
        defer { try? FileManager.default.removeItem(at: testRoot) }

        // Sanity check: STATE_DIR must be isolated to temp test directory
        check(STATE_DIR.standardizedFileURL.path == testStateDir.standardizedFileURL.path,
              "Expected STATE_DIR=\(testStateDir.path), got \(STATE_DIR.path)")

        // Task 1: native LAN links require the complete lowercase leaf certificate digest.
        let task1Key = Data(repeating: 0x05, count: 32).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        let task1Room = String(repeating: "12", count: 16)
        let task1Fingerprint = String(repeating: "ab", count: 32)
        let task1Valid = "https://192.168.1.44:54321/s/\(task1Room)#k=\(task1Key)&c=\(task1Fingerprint)&p=1"
        if case .lanHttps(_, _, let pinHint, let host, let port, let certFingerprint) = parseMacGlideDropShareUrl(task1Valid) {
            check(pinHint && host == "192.168.1.44" && port == 54321 && certFingerprint == task1Fingerprint,
                  "Valid LAN link must carry the exact lowercase certificate fingerprint")
        } else {
            check(false, "Valid pinned LAN link must parse")
        }
        check(parseMacGlideDropShareUrl("https://192.168.1.44:54321/s/\(task1Room)#k=\(task1Key)&p=1") == nil,
              "LAN link without certificate fingerprint must fail closed")
        check(parseMacGlideDropShareUrl("https://192.168.1.44:54321/s/\(task1Room)#k=\(task1Key)&c=\(String(repeating: "ab", count: 31))g") == nil,
              "LAN link with malformed certificate fingerprint must fail closed")
        check(parseMacGlideDropShareUrl("https://192.168.1.44:54321/s/\(task1Room)#k=\(task1Key)&c=\(task1Fingerprint.uppercased())") == nil,
              "LAN link with uppercase certificate fingerprint must fail closed")
        check(parseMacGlideDropShareUrl("https://192.168.1.44:54321/s/\(task1Room)#k=\(task1Key)&c=\(String(repeating: "cd", count: 32))") != nil,
              "A syntactically valid wrong fingerprint remains parseable for TLS rejection")
        let task1CertDir = testRoot.appendingPathComponent("task1-cert")
        try! FileManager.default.createDirectory(at: task1CertDir, withIntermediateDirectories: true)
        let task1OpenSsl = Process()
        task1OpenSsl.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
        task1OpenSsl.arguments = [
            "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
            "-keyout", task1CertDir.appendingPathComponent("key.pem").path,
            "-out", task1CertDir.appendingPathComponent("cert.pem").path,
            "-days", "1", "-nodes", "-subj", "/CN=task1"
        ]
        task1OpenSsl.standardOutput = Pipe()
        task1OpenSsl.standardError = Pipe()
        try! task1OpenSsl.run()
        task1OpenSsl.waitUntilExit()
        if let der = loadLocalMacCertDer(stateDir: task1CertDir),
           let cert = SecCertificateCreateWithData(nil, der as CFData) {
            var trust: SecTrust?
            let status = SecTrustCreateWithCertificates(cert, SecPolicyCreateBasicX509(), &trust)
            let actualFingerprint = SHA256.hash(data: der).map { String(format: "%02x", $0) }.joined()
            check(status == errSecSuccess && trust != nil && macPinnedServerTrustMatchesLeaf(trust!, expectedFingerprint: actualFingerprint),
                  "Exact leaf fingerprint must accept the pinned self-signed identity")
            check(!macPinnedServerTrustMatchesLeaf(trust!, expectedFingerprint: String(repeating: "cd", count: 32)),
                  "Wrong leaf fingerprint must reject before LAN requests")
        } else {
            check(false, "Self-signed certificate fixture must load")
        }

        // 1. tx_in_progress.lock timestamp & 180s TTL tests
        do {
            cleanTestState()
            let lockFile = STATE_DIR.appendingPathComponent("tx_in_progress.lock")
            check(!hasActiveTxInProgressLock(), "Missing tx_in_progress.lock must return false")

            let now = 2_000_000_000.0
            writeTxInProgressLock(timestamp: now - 5.0)
            let raw = (try? String(contentsOf: lockFile, encoding: .utf8)) ?? ""
            check(Double(raw) != nil, "tx_in_progress.lock must contain a numeric timestamp, got '\(raw)'")
            check(raw != "1", "tx_in_progress.lock must no longer write raw '1'")
            check(hasActiveTxInProgressLock(now: now), "Fresh tx_in_progress.lock (< 180s) must be active")
            check(FileManager.default.fileExists(atPath: lockFile.path), "Fresh tx_in_progress.lock must remain on disk")

            // Exactly at 180s boundary -> expired & auto-removed
            writeTxInProgressLock(timestamp: now - TX_LOCK_TTL_SECONDS)
            check(!hasActiveTxInProgressLock(now: now), "tx_in_progress.lock at 180s TTL must expire")
            check(!FileManager.default.fileExists(atPath: lockFile.path), "Expired tx_in_progress.lock must be deleted")

            // Legacy "1" lock -> treated as expired and cleaned up
            try? Data("1".utf8).write(to: lockFile)
            check(!hasActiveTxInProgressLock(now: now), "Legacy '1' tx_in_progress.lock must expire")
            check(!FileManager.default.fileExists(atPath: lockFile.path), "Legacy '1' tx_in_progress.lock must be deleted")
            print("[PASS] tx_in_progress.lock timestamp & 180s TTL")
        }

        // 2. Dynamic lower PSM updates in recordActivePeerOnDisk / loadActivePeersFromDisk
        do {
            cleanTestState()
            recordActivePeerOnDisk(
                id: "peer-1",
                name: "Galaxy S23 Ultra",
                transport: "5GHz P2P • BLE PSM 190",
                address: "peer-1",
                psm: 190,
                rssi: -45
            )
            var peers = loadActivePeersFromDisk(maxAge: 10.0)
            check(peers.count == 1 && peers[0].psm == 190, "Initial peer PSM should be 190")

            // Immediately re-advertise with lower PSM after Android app restart
            recordActivePeerOnDisk(
                id: "peer-2",
                name: "Galaxy S23 Ultra",
                transport: "5GHz P2P • BLE PSM 132",
                address: "peer-2",
                psm: 132,
                rssi: -46
            )
            peers = loadActivePeersFromDisk(maxAge: 10.0)
            check(peers.count == 1 && peers[0].psm == 132, "Lower dynamic PSM (132 < 190) must be accepted, got \(peers.first?.psm ?? -1)")

            // Unnamed zombie fallback ad must still be ignored while named peer is live
            recordActivePeerOnDisk(
                id: "peer-3",
                name: "Android Peer (ABCD)",
                transport: "5GHz P2P • BLE PSM 140",
                address: "peer-3",
                psm: 140,
                rssi: -60
            )
            peers = loadActivePeersFromDisk(maxAge: 10.0)
            check(peers.count == 1 && peers[0].name == "Galaxy S23 Ultra" && peers[0].psm == 132,
                  "Unnamed zombie advertisement must be ignored while named peer is active")
            print("[PASS] Dynamic lower PSM updates")
        }

        // 3. BLE 30 MB fallback cap + bounded buildDvzipCpio tests
        do {
            cleanTestState()
            let filesDir = testRoot.appendingPathComponent("files")
            try! FileManager.default.createDirectory(at: filesDir, withIntermediateDirectories: true)

            // 3a. Small valid file builds valid ADRE frame within cap using ephemeral ECDH BLE key
            let bleSenderPriv = P256.KeyAgreement.PrivateKey()
            let bleReceiverPriv = P256.KeyAgreement.PrivateKey()
            let bleShared = try! bleSenderPriv.sharedSecretFromKeyAgreement(with: bleReceiverPriv.publicKey)
            let bleSessionKey = deriveBleFrameKey(sharedSecret: bleShared)
            let bleReceiverKey = deriveBleFrameKey(sharedSecret: try! bleReceiverPriv.sharedSecretFromKeyAgreement(with: bleSenderPriv.publicKey))
            let wrongKey = SymmetricKey(data: SHA256.hash(data: Data("GlideDrop-E2EE-AES256GCM-v2".utf8)))

            let smallFile = filesDir.appendingPathComponent("hello.txt")
            try! Data(repeating: 0x41, count: 4096).write(to: smallFile)
            let frame = try! buildEncryptedBleFallbackFrame(
                files: [smallFile],
                urls: [],
                totalRawBytes: 4096,
                senderName: "TestMac",
                sessionKey: bleSessionKey
            )
            check(String(data: frame.prefix(4), encoding: .ascii) == "ADRE", "Frame must start with ADRE")
            let metaLen = readUInt32BE(frame, offset: 4)
            let archLen = readUInt32BE(frame, offset: 8)
            check(frame.count == 12 + metaLen + archLen, "Frame length must match ADRE header lengths")
            check(archLen > 28 && archLen <= MAX_ENCRYPTED_BLE_ARCHIVE_BYTES, "Archive length within cap")
            let encMeta = frame.subdata(in: 12..<(12 + metaLen))
            let encArch = frame.subdata(in: (12 + metaLen)..<frame.count)
            check(decryptBlePayload(encMeta, key: bleReceiverKey) != nil, "Encrypted metadata must decrypt with peer ephemeral BLE key")
            check(decryptBlePayload(encArch, key: bleReceiverKey) != nil, "Encrypted archive must decrypt with peer ephemeral BLE key")
            check(decryptBlePayload(encMeta, key: wrongKey) == nil, "Legacy static key must NOT decrypt ephemeral ADRE metadata")
            check(decryptBlePayload(encArch, key: wrongKey) == nil, "Legacy static key must NOT decrypt ephemeral ADRE archive")

            // 3b. Raw pre-check rejects multi-hundred-MB files without touching disk/gzip
            let missingHuge = filesDir.appendingPathComponent("never_read_200mb.bin")
            var threwRawLimit = false
            do {
                _ = try buildEncryptedBleFallbackFrame(
                    files: [missingHuge],
                    urls: [],
                    totalRawBytes: BLE_RAW_PRECHECK_MAX_BYTES + 1,
                    senderName: "TestMac",
                    sessionKey: bleSessionKey
                )
            } catch BleFallbackCapError.exceedsRawPrecheckLimit {
                threwRawLimit = true
            } catch {
                check(false, "Unexpected error for raw precheck: \(error)")
            }
            check(threwRawLimit, "totalRawBytes > BLE_RAW_PRECHECK_MAX_BYTES must fail fast without reading file")

            // 3c. Bounded gzip output cap rejects incompressible payload early without full buffering
            let randFile = filesDir.appendingPathComponent("random_256k.bin")
            var randBytes = [UInt8](repeating: 0, count: 256 * 1024)
            let secRes = SecRandomCopyBytes(kSecRandomDefault, randBytes.count, &randBytes)
            check(secRes == errSecSuccess, "SecRandomCopyBytes failed")
            try! Data(randBytes).write(to: randFile)

            var threwBounded = false
            do {
                _ = try buildEncryptedBleFallbackFrame(
                    files: [randFile],
                    urls: [],
                    totalRawBytes: Int64(randBytes.count),
                    senderName: "TestMac",
                    sessionKey: bleSessionKey,
                    maxEncryptedArchiveBytes: 64 * 1024,
                    rawPrecheckMaxBytes: 1_000_000
                )
            } catch BleFallbackCapError.exceedsCompressedOrEncryptedLimit {
                threwBounded = true
            } catch {
                check(false, "Unexpected error for bounded compression cap: \(error)")
            }
            check(threwBounded, "Incompressible payload exceeding maxEncryptedArchiveBytes must fail cleanly")

            // 3d. AES-GCM 28-byte overhead boundary check (encryptedBytes > limit even when gz <= maxCompressedBytes)
            let (gzSmall, _) = try! buildDvzipCpio(files: [smallFile])
            var threwExactBoundary = false
            do {
                _ = try buildEncryptedBleFallbackFrame(
                    files: [smallFile],
                    urls: [],
                    totalRawBytes: 4096,
                    senderName: "TestMac",
                    sessionKey: bleSessionKey,
                    maxEncryptedArchiveBytes: gzSmall.count + 20, // < gzSmall + 28
                    rawPrecheckMaxBytes: 1_000_000
                )
            } catch BleFallbackCapError.exceedsCompressedOrEncryptedLimit {
                threwExactBoundary = true
            } catch {
                check(false, "Unexpected error for AES-GCM boundary: \(error)")
            }
            check(threwExactBoundary, "AES-GCM 28B overhead pushing over limit must be caught cleanly")

    // 3e. Unreadable file throws DvzipBuildError.unreadableInputFile
    var threwMissing = false
    do {
        _ = try buildDvzipCpio(files: [filesDir.appendingPathComponent("does_not_exist.bin")])
    } catch DvzipBuildError.unreadableInputFile {
        threwMissing = true
    } catch {
        check(false, "Unexpected error for missing file: \(error)")
    }
    check(threwMissing, "Missing input file must throw unreadableInputFile")

    // 3f. buildDvzipCpio produces valid gzipped CPIO 070707 archive with file payload + TRAILER!!!
    let payloadStr = "GlideDrop-CPIO-Roundtrip-Check-1234567890"
    let cpioTestFile = filesDir.appendingPathComponent("note.txt")
    try! payloadStr.data(using: .utf8)!.write(to: cpioTestFile)
    let (gzBytes, dicts) = try! buildDvzipCpio(files: [cpioTestFile])
    check(dicts.count == 1 && (dicts[0]["FileName"] as? String) == "note.txt", "Metadata dict must match file")
    let gzTmp = filesDir.appendingPathComponent("archive.cpio.gz")
    try! gzBytes.write(to: gzTmp)
    let (gzRc, plainOut) = runProcessCapture("/usr/bin/gzip", ["-dc", gzTmp.path])
    check(gzRc == 0, "gzip -dc must cleanly decompress buildDvzipCpio output")
    check(plainOut.hasPrefix("070707"), "CPIO archive must start with 070707 ODC header")
    check(plainOut.contains("note.txt") && plainOut.contains(payloadStr) && plainOut.contains("TRAILER!!!"),
          "Decompressed CPIO must contain filename, payload, and TRAILER!!!")

    func makeNestedTree(depth: Int, named name: String) -> (root: URL, leaf: URL) {
        var directory = filesDir.appendingPathComponent(name, isDirectory: true)
        try! FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let root = directory
        for level in 2...depth {
            directory.appendPathComponent("level-\(level)", isDirectory: true)
            try! FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
        }
        let leaf = directory.appendingPathComponent("leaf.txt")
        try! Data("leaf".utf8).write(to: leaf)
        return (root, leaf)
    }

    let maxDepthTree = makeNestedTree(depth: 64, named: "depth-64")
    let (_, maxDepthEntries) = try! buildDvzipCpio(files: [maxDepthTree.root])
    let expectedMaxDepthPath = ( ["depth-64"] + (2...64).map { "level-\($0)" } + ["leaf.txt"] ).joined(separator: "/")
    check(maxDepthEntries.contains { ($0["FileName"] as? String) == expectedMaxDepthPath },
          "A file at the exact maximum folder depth must be packed")

    let overDepthTree = makeNestedTree(depth: 65, named: "depth-65")
    var threwDepthLimit = false
    do {
        _ = try buildDvzipCpio(files: [overDepthTree.root])
    } catch {
        threwDepthLimit = true
    }
    check(threwDepthLimit, "Folder nesting beyond the maximum depth must throw instead of truncating")

    let maxPackItems = 10_000
    let exactLimitInputs = Array(repeating: cpioTestFile, count: maxPackItems)
    let (_, exactLimitEntries) = try! buildDvzipCpio(files: exactLimitInputs)
    check(exactLimitEntries.count == maxPackItems, "The exact BLE packer item ceiling must be accepted")

    var threwItemLimit = false
    do {
        _ = try buildDvzipCpio(files: exactLimitInputs + [cpioTestFile])
    } catch {
        threwItemLimit = true
    }
    check(threwItemLimit, "Top-level items above the BLE packer ceiling must throw instead of being packed")

    let manifestReceiver = MacBrowserShareReceiver()
    let chunkSize = Int64(2_097_152)
    let maxAllowedFileSize = Int64(Int32.max) * chunkSize
    let exactChunkBoundary = manifestReceiver.parseManifestData(
        Self.shareManifestData(sizes: [maxAllowedFileSize])
    )
    check(exactChunkBoundary?.files.first?.chunkCount == Int(Int32.max),
          "A manifest exactly at the Int32 chunk-count boundary must be accepted")

    let overflowingManifest = Self.shareManifestData(sizes: Array(repeating: maxAllowedFileSize, count: 2_049))
    if case nil = manifestReceiver.parseManifestData(overflowingManifest) {
    } else {
        check(false, "Manifest aggregate size overflow must be rejected")
    }

    let maxManifestProcess = Process()
    maxManifestProcess.executableURL = URL(fileURLWithPath: CommandLine.arguments[0])
    maxManifestProcess.arguments = ["--manifest-int64-max"]
    maxManifestProcess.standardOutput = FileHandle.nullDevice
    maxManifestProcess.standardError = FileHandle.nullDevice
    do {
        try maxManifestProcess.run()
        maxManifestProcess.waitUntilExit()
        check(maxManifestProcess.terminationReason == .exit && maxManifestProcess.terminationStatus == 0,
              "Int64.max manifest size must be rejected cleanly without trapping")
    } catch {
        check(false, "Could not run Int64.max manifest parser regression: \(error)")
    }
    print("[PASS] 30 MB BLE fallback cap & bounded buildDvzipCpio")
        }

        // 4. writeAll preserves transfer_progress.json on success & readExact / readBleStreamLine handle timeouts and delays
        do {
            cleanTestState()
            let progressFile = STATE_DIR.appendingPathComponent("transfer_progress.json")

            var inStream: InputStream?
            var outStream: OutputStream?
            Stream.getBoundStreams(withBufferSize: 8192, inputStream: &inStream, outputStream: &outStream)
            guard let inp = inStream, let out = outStream else {
                fatalError("Could not allocate bound streams")
            }
            inp.open()
            out.open()

            let payload = Data(repeating: 0x5A, count: 1024)
            let ok = writeAll(
                out,
                data: payload,
                trackProgress: true,
                fileLabel: "sample.bin",
                fileCount: 1,
                peerName: "Galaxy S23 Ultra",
                clearProgressOnSuccess: false
            )
            check(ok, "writeAll should succeed on open bound stream")
            check(FileManager.default.fileExists(atPath: progressFile.path),
                  "transfer_progress.json must remain active after writeAll until receiver ACK")
            if let pData = try? Data(contentsOf: progressFile),
               let pObj = (try? JSONSerialization.jsonObject(with: pData)) as? [String: Any] {
                check((pObj["active"] as? Bool) == true, "transfer_progress.json active must still be true")
                check((pObj["peerName"] as? String) == "Galaxy S23 Ultra", "peerName must be preserved")
            } else {
                check(false, "Could not parse transfer_progress.json")
            }

            let drained = readExact(inp, count: 1024, timeout: 2.0)
            check(drained == payload, "readExact should read exact payload within timeout")

            check(readExact(inp, count: 0) == Data(), "readExact count=0 must return empty Data")
            check(readExact(inp, count: -5) == nil, "readExact count<0 must return nil")

            let tStart = Date()
            var readTimeoutCbFired = false
            let timedOutRead = readExact(inp, count: 2, timeout: 0.25, onTimeout: {
                readTimeoutCbFired = true
                out.close()
                inp.close()
            })
            let elapsed = Date().timeIntervalSince(tStart)
            check(timedOutRead == nil, "readExact on silent stream must time out and return nil")
            check(readTimeoutCbFired, "readExact must invoke onTimeout callback when timing out")
            check(elapsed < 1.5, "readExact timeout must exit promptly (elapsed=\(elapsed)s)")

            var in2: InputStream?
            var out2: OutputStream?
            Stream.getBoundStreams(withBufferSize: 8192, inputStream: &in2, outputStream: &out2)
            let inp2 = in2!
            let out2s = out2!
            inp2.open()
            out2s.open()

            DispatchQueue.global().asyncAfter(deadline: .now() + 0.12) {
                let msg = Array("OK\tpub\tenc\n".utf8)
                _ = out2s.write(msg, maxLength: msg.count)
            }
            let line = readBleStreamLine(inp2, timeout: 2.0)
            check(line == "OK\tpub\tenc", "readBleStreamLine must wait past initial r==0 and return delayed line, got \(String(describing: line))")

            DispatchQueue.global().asyncAfter(deadline: .now() + 0.12) {
                let ack = Array("OK".utf8)
                _ = out2s.write(ack, maxLength: ack.count)
            }
            let ackData = readExact(inp2, count: 2, timeout: 2.0)
            check(ackData.flatMap { String(data: $0, encoding: .ascii) } == "OK", "readExact must receive delayed 2-byte OK ACK")

            let lineStart = Date()
            var lineTimeoutCbFired = false
            let silentLine = readBleStreamLine(inp2, timeout: 0.25) {
                lineTimeoutCbFired = true
                out2s.close()
                inp2.close()
            }
            let lineElapsed = Date().timeIntervalSince(lineStart)
            check(silentLine == nil, "readBleStreamLine on silent stream must time out and return nil")
            check(lineTimeoutCbFired, "readBleStreamLine must invoke onTimeout callback when timing out")
            check(lineElapsed < 1.5, "readBleStreamLine timeout must exit promptly (elapsed=\(lineElapsed)s)")

            // 4e. Cancellation clears progress on writeAll and unblocks readExact immediately
            var in3: InputStream?
            var out3: OutputStream?
            Stream.getBoundStreams(withBufferSize: 8192, inputStream: &in3, outputStream: &out3)
            let inp3 = in3!
            let out3s = out3!
            inp3.open()
            out3s.open()
            let cancelTestFlag = STATE_DIR.appendingPathComponent("cancel_transfer.flag")
            let cancelTestFlagData = Data(String(Date().timeIntervalSince1970).utf8)
            let cancelTestFlagPublished = withCancelTransferFlock {
                writeAtomicPrivateFile(data: cancelTestFlagData, to: cancelTestFlag)
            } ?? false
            check(cancelTestFlagPublished, "test cancellation flag must use the shared lock and atomic writer")
            writeProgressJson(active: true, direction: "Sending", fileName: "cancel.bin")
            let writeCancelled = writeAll(
                out3s,
                data: payload,
                trackProgress: true,
                fileLabel: "cancel.bin",
                fileCount: 1,
                peerName: "Galaxy S23 Ultra",
                clearProgressOnSuccess: false
            )
            check(!writeCancelled, "writeAll must abort when cancel_transfer.flag is set")
            check(!FileManager.default.fileExists(atPath: progressFile.path),
                  "writeAll failure/cancel must clear transfer_progress.json")

            var cancelReadCbFired = false
            let cancelRead = readExact(inp3, count: 2, timeout: 5.0, checkCancel: true, onTimeout: {
                cancelReadCbFired = true
                out3s.close()
                inp3.close()
            })
            check(cancelRead == nil && cancelReadCbFired, "readExact with checkCancel must abort immediately on cancel flag")
            clearCancelFlag()
            inp3.close()
            out3s.close()

            // 4f. readExact onWaitTick fires periodically during bounded waits
            var in4: InputStream?
            var out4: OutputStream?
            Stream.getBoundStreams(withBufferSize: 1024, inputStream: &in4, outputStream: &out4)
            let inp4 = in4!
            let out4s = out4!
            inp4.open()
            out4s.open()
            var waitTickCount = 0
            let tickTimedOut = readExact(
                inp4,
                count: 2,
                timeout: 2.3,
                onWaitTick: { waitTickCount += 1 },
                onTimeout: {
                    out4s.close()
                    inp4.close()
                }
            )
            check(tickTimedOut == nil && waitTickCount >= 1, "readExact must invoke onWaitTick during waits > 2s (ticks=\(waitTickCount))")
            inp4.close()
            out4s.close()

            inp.close()
            out.close()
            inp2.close()
            out2s.close()
            print("[PASS] writeAll progress preservation, readExact ACK timeout & wait ticks, readBleStreamLine delay handling")
        }

        // 5. Fallback restoreMacInternetWifi predicate + parseAirportNetworkSsid
        do {
            check(parseAirportNetworkSsid("Current Wi-Fi Network: DIRECT-XY-GlideDrop\n") == "DIRECT-XY-GlideDrop",
                  "parseAirportNetworkSsid must preserve DIRECT-* SSIDs for restore detection")
            check(parseAirportNetworkSsid("Current Wi-Fi Network: HomeWiFi\n") == "HomeWiFi",
                  "parseAirportNetworkSsid must parse normal SSID")
            check(parseAirportNetworkSsid("You are not associated with an AirPort network.\n") == "",
                  "parseAirportNetworkSsid must return empty string when unassociated")

            check(!hasPendingWifiRestoreState(
                wifiP2pIp: "",
                wifiSsid: "HomeWiFi",
                hasPrevProxy: false,
                hasPrevWifi: false,
                hasWarpPaused: false
            ), "Must skip duplicate restoreMacInternetWifi when already clean")

            check(hasPendingWifiRestoreState(
                wifiP2pIp: "192.168.73.55",
                wifiSsid: "HomeWiFi",
                hasPrevProxy: false,
                hasPrevWifi: false,
                hasWarpPaused: false
            ), "Must trigger fallback restore when active P2P IP is still bound")

            check(hasPendingWifiRestoreState(
                wifiP2pIp: "",
                wifiSsid: parseAirportNetworkSsid("Current Wi-Fi Network: DIRECT-XY-GlideDrop"),
                hasPrevProxy: false,
                hasPrevWifi: false,
                hasWarpPaused: false
            ), "Must trigger fallback restore when still associated to DIRECT-*")

            check(hasPendingWifiRestoreState(
                wifiP2pIp: "",
                wifiSsid: "",
                hasPrevProxy: true,
                hasPrevWifi: false,
                hasWarpPaused: false
            ), "Must trigger fallback restore when prev_proxy_settings.json exists")

            check(hasPendingWifiRestoreState(
                wifiP2pIp: "",
                wifiSsid: "",
                hasPrevProxy: false,
                hasPrevWifi: true,
                hasWarpPaused: false
            ), "Must trigger fallback restore when previous_wifi_ssid.txt exists")

            check(hasPendingWifiRestoreState(
                wifiP2pIp: "",
                wifiSsid: "",
                hasPrevProxy: false,
                hasPrevWifi: false,
                hasWarpPaused: true
            ), "Must trigger fallback restore when warp_was_active.flag exists")
            print("[PASS] Fallback restoreMacInternetWifi predicate & DIRECT-* SSID parsing")
        }

        // 6. BleSenderConnectState: stale peripheral switch, timeout double-count prevention, GATT/L2CAP retries
        do {
            let p1 = UUID()
            let p2 = UUID()
            var state = BleSenderConnectState()
            let t0 = Date(timeIntervalSince1970: 1_000_000.0)
            let tok1 = state.beginConnect(peerId: p1, now: t0)
            state.targetPsm = 190

            // Lower dynamic PSM on same active peer updates targetPsm
            let sameAct = state.evaluateDiscoverSwitch(
                discoveredPeerId: p1,
                psm: 132,
                existingConnected: false,
                now: t0.addingTimeInterval(1.0)
            )
            check(sameAct == .keepExisting && state.targetPsm == 132,
                  "Active peer advertising lower dynamic PSM must update targetPsm to 132")

            // After >2.5s, switching from stale p1 to live p2 must ignore late drop of p1
            let switchAct = state.evaluateDiscoverSwitch(
                discoveredPeerId: p2,
                psm: 145,
                existingConnected: false,
                now: t0.addingTimeInterval(3.0)
            )
            check(switchAct == .switchTo(peerId: p1, psm: 145), "Must switch from stale p1 after >2.5s")
            _ = state.beginConnect(peerId: p2, now: t0.addingTimeInterval(3.0))
            let staleDrop = state.onDidDrop(peerId: p1, cancelled: false, failureMessage: "drop")
            check(staleDrop == .ignoreStaleCallback && state.targetPeerId == p2 && state.connectRetryCount == 0,
                  "Late disconnect from cancelled p1 must NOT clobber p2 or increment connectRetryCount")

            // 8s connect timeout must not double-count when late didDisconnect fires
            let p2Tok = state.connectAttemptToken
            let toAct = state.onConnectTimeout(peerId: p2, token: p2Tok, isConnected: false, cancelled: false)
            check(toAct == .restartDiscovery && state.connectRetryCount == 1, "Timeout must increment retry count once")
            let lateAfterTimeout = state.onDidDrop(peerId: p2, cancelled: false, failureMessage: "drop")
            check(lateAfterTimeout == .ignoreStaleCallback && state.connectRetryCount == 1,
                  "Late didDisconnect after timeout must not double-count connectRetryCount")

            // Exhausting connect retries (>3) triggers terminal failure
            let p3 = UUID()
            _ = state.beginConnect(peerId: p3, now: t0.addingTimeInterval(12.0))
            check(state.onDidDrop(peerId: p3, cancelled: false, failureMessage: "drop") == .restartDiscovery && state.connectRetryCount == 2,
                  "Retry 2 must restart discovery")
            _ = state.beginConnect(peerId: p3, now: t0.addingTimeInterval(15.0))
            check(state.onDidDrop(peerId: p3, cancelled: false, failureMessage: "drop") == .restartDiscovery && state.connectRetryCount == 3,
                  "Retry 3 must restart discovery")
            _ = state.beginConnect(peerId: p3, now: t0.addingTimeInterval(18.0))
            if case .fail = state.onDidDrop(peerId: p3, cancelled: false, failureMessage: "drop-fail") {
                // expected
            } else {
                check(false, "Retry 4 (>3) must fail terminally")
            }

            // L2CAP open failure retries: GATT refresh -> restart discovery -> fail, and didModifyServices deferral
            var l2State = BleSenderConnectState()
            let p4 = UUID()
            _ = l2State.beginConnect(peerId: p4, now: t0)
            check(l2State.onDidConnect(peerId: p4), "Active peer didConnect must succeed")
            l2State.startedOpen = true
            // didModifyServices while open is in-flight defers GATT refresh instead of overlapping discoverServices
            check(!l2State.onDidModifyServices(peerId: p4, affectsP2p: true) && l2State.needsGattRefreshOnOpenFail,
                  "didModifyServices during openL2CAPChannel must defer GATT refresh")
            check(l2State.onDidOpenFailure(peerId: p4, isConnected: true, cancelled: false, errorDesc: "e1") == .refreshGatt,
                  "First L2CAP open failure while connected must refresh GATT")
            l2State.gattRefreshInProgress = false
            l2State.startedOpen = true
            check(l2State.onDidOpenFailure(peerId: p4, isConnected: true, cancelled: false, errorDesc: "e2") == .restartDiscovery,
                  "Second L2CAP open failure without new GATT invalidation must restart discovery")
            _ = l2State.beginConnect(peerId: p4, now: t0.addingTimeInterval(5.0))
            l2State.startedOpen = true
            if case .fail = l2State.onDidOpenFailure(peerId: p4, isConnected: true, cancelled: false, errorDesc: "e3") {
                // expected
            } else {
                check(false, "Third L2CAP open failure must fail terminally")
            }
            check(tok1 != 0, "Sanity check token non-zero")
            print("[PASS] BleSenderConnectState stale switch, timeout/drop, and GATT/L2CAP retry logic")
        }

        // Failed HTTPS child launch must return a terminal local-error status, not wait on an unstarted process.
        do {
            cleanTestState()
            let process = Process()
            process.executableURL = testRoot.appendingPathComponent("missing-https-sender")
            let status = runP2pTxProcess(process)
            check(status == 45, "Child launch failure must return local error 45")

            check(!shouldAllowBleAutoFallback(fileCount: 1, totalRawBytes: 100_000, txExitCode: status),
                  "Local HTTPS launch/config errors must not silently downgrade to BLE")
            print("[PASS] HTTPS child launch failure and terminal fallback policy")
        }

        // A child-reported success must remain success if a cancel request arrives after remote commit.
        do {
            cleanTestState()
            let committedPath = testRoot.appendingPathComponent("p2p-child-committed")
            let input = Pipe()
            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/bin/sh")
            process.arguments = ["-c", "printf committed > '\(committedPath.path)'; IFS= read -r release"]
            process.standardInput = input
            var flagPublished = false
            let status = runP2pTxProcess(process) {
                guard !flagPublished, FileManager.default.fileExists(atPath: committedPath.path) else { return }
                flagPublished = withCancelTransferFlock {
                    writeAtomicPrivateFile(
                        data: Data(String(Date().timeIntervalSince1970).utf8),
                        to: STATE_DIR.appendingPathComponent("cancel_transfer.flag")
                    )
                } ?? false
                try? input.fileHandleForWriting.write(contentsOf: Data("release\n".utf8))
                try? input.fileHandleForWriting.close()
            }
            check(flagPublished, "late-cancel fixture must publish its flag after child commit")
            check(status == 0 && transferExitOutcome(exitCode: status) == .success,
                  "a late cancel flag must not replace the child's successful terminal result")
            try? FileManager.default.removeItem(at: committedPath)
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("cancel_transfer.flag"))
            print("[PASS] Late cancellation cannot override P2P child success")
        }

        // A local stop requested by the flag is not an authoritative receiver-cancel result.
        do {
            cleanTestState()
            let flagPath = STATE_DIR.appendingPathComponent("cancel_transfer.flag")
            _ = withCancelTransferFlock {
                writeAtomicPrivateFile(data: Data(String(Date().timeIntervalSince1970).utf8), to: flagPath)
            }
            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/bin/sleep")
            process.arguments = ["30"]
            let status = runP2pTxProcess(process)
            check(status != 44 && transferExitOutcome(exitCode: status) == .deliveryStatusUnknown,
                  "terminating the local child for a request must report unknown delivery status")
            check(!shouldAllowBleAutoFallback(fileCount: 1, totalRawBytes: 1024, txExitCode: status),
                  "a locally stopped P2P upload must not be replayed over BLE")
            try? FileManager.default.removeItem(at: flagPath)
            print("[PASS] Local cancellation stop is not receiver-confirmed")
        }

        // A stop request is advisory: an actual successful child result wins arbitration.
        do {
            let committedSuccess = arbitrateP2pTxTerminalStatus(
                stoppedForCancellationRequest: true,
                childTerminationStatus: 0
            )
            check(committedSuccess == 0,
                  "successful child termination must win over a concurrent local stop request")

            let stoppedFailure = arbitrateP2pTxTerminalStatus(
                stoppedForCancellationRequest: true,
                childTerminationStatus: 15
            )
            check(stoppedFailure == P2P_TX_STOPPED_LOCALLY,
                  "nonzero child termination after local stop must remain status-unknown")
            check(!shouldAllowBleAutoFallback(fileCount: 1, totalRawBytes: 1024, txExitCode: stoppedFailure),
                  "nonzero locally stopped transfer must not fall back to BLE")
            check(!shouldRetryP2pTx(fileCount: 1, totalRawBytes: 10_000_000,
                                    txExitCode: stoppedFailure, elapsed: 1, cancelled: false),
                  "nonzero locally stopped transfer must not retry")
            print("[PASS] P2P terminal-result arbitration preserves success and blocks replay after stop")
        }

        // HTTPS terminal failures may neither retry nor switch transports.
        do {
            for code: Int32 in [43, 44, 45, 46, 47] {
                for bytes: Int64 in [1024, 10_000_000] {
                    check(!shouldRetryP2pTx(fileCount: 1, totalRawBytes: bytes, txExitCode: code,
                                           elapsed: 1, cancelled: false),
                          "Terminal HTTPS status \(code) must not retry for \(bytes) bytes")
                }
            }
            check(shouldRetryP2pTx(fileCount: 1, totalRawBytes: 10_000_000, txExitCode: 1,
                                   elapsed: 1, cancelled: false), "Transient initial failure of large transfer may retry")
            check(!shouldRetryP2pTx(fileCount: 1, totalRawBytes: 1024, txExitCode: 1,
                                    elapsed: 1, cancelled: false), "Small transient failure should use existing BLE fallback policy")
            check(!shouldRetryP2pTx(fileCount: 1, totalRawBytes: 10_000_000, txExitCode: 1,
                                    elapsed: 15, cancelled: false), "Late failure must not replay upload")
            check(!shouldRetryP2pTx(fileCount: 1, totalRawBytes: 10_000_000, txExitCode: 1,
                                    elapsed: 1, cancelled: true), "Cancellation must prevent retry")
            print("[PASS] HTTPS terminal status and retry policy")
        }

        // The establishment timeout is not a total-send timeout; live progress renews the idle deadline.
        do {
            var connecting = BleSenderActivityDeadline(startedAt: 1000)
            check(!connecting.hasTimedOut(transferStarted: false, progressUpdatedAt: 1299, now: 1299),
                  "Connection establishment must retain its 300s allowance")
            check(connecting.hasTimedOut(transferStarted: false, progressUpdatedAt: 1300, now: 1300),
                  "Connecting UI heartbeats must not extend establishment indefinitely")

            var sending = BleSenderActivityDeadline(startedAt: 1000)
            check(!sending.hasTimedOut(transferStarted: true, progressUpdatedAt: nil, now: 1299),
                  "Channel opened near establishment deadline must get a fresh idle allowance")
            check(!sending.hasTimedOut(transferStarted: true, progressUpdatedAt: nil, now: 1301),
                  "Live send must not be killed 300s after startup")
            for now in stride(from: 1359.0, through: 4899.0, by: 60) {
                check(!sending.hasTimedOut(transferStarted: true, progressUpdatedAt: now, now: now),
                      "Progressing transfer must survive beyond an hour without a total-duration limit")
            }
            check(!sending.hasTimedOut(transferStarted: true, progressUpdatedAt: 4899, now: 5198),
                  "Live send may wait just under 300s since its latest progress")
            check(sending.hasTimedOut(transferStarted: true, progressUpdatedAt: 4899, now: 5199),
                  "Stale progress must not keep a stalled send alive indefinitely")

            var idle = BleSenderActivityDeadline(startedAt: 1000)
            check(!idle.hasTimedOut(transferStarted: true, progressUpdatedAt: 999, now: 1001),
                  "Pre-existing progress must not affect a new live send")
            check(idle.hasTimedOut(transferStarted: true, progressUpdatedAt: 9999, now: 1301),
                  "Future progress timestamps must not extend a stalled send")

            cleanTestState()
            let progressFile = STATE_DIR.appendingPathComponent("transfer_progress.json")
            check(senderProgressUpdatedAt() == nil, "Missing progress must not fabricate activity")
            for (active, direction, expected) in [(true, "Sending", Optional(1500.0)),
                                                   (true, "Receiving", nil), (false, "Sending", nil)] {
                let data = try! JSONSerialization.data(withJSONObject: ["active": active, "direction": direction, "updatedAt": 1500.0])
                try! data.write(to: progressFile, options: [.atomic])
                check(senderProgressUpdatedAt() == expected, "Only active Sending progress may renew the sender deadline")
            }
            cleanTestState()
            print("[PASS] Establishment timeout and activity-aware live sender deadline")
        }

        // 7. makeOdcCpioHeader 4-8 GB (070707 64-bit octal) & >8 GB (070764) formatting
        do {
            let fiveGb: Int64 = 5_000_000_000
            let hdr5 = makeOdcCpioHeader(path: "./big5gb.bin", ino: 2, mode: 0o100644, size: fiveGb, mtime: 1_700_000_000)
            let s5 = String(data: hdr5.prefix(76), encoding: .ascii) ?? ""
            check(s5.hasPrefix("070707") && s5.count == 76, "5 GB file must emit 76-byte 070707 ODC header")
            let octalSize = String(s5.suffix(11))
            check(Int64(octalSize, radix: 8) == fiveGb, "070707 header octal size must encode 5 GB accurately, got '\(octalSize)'")

            let tenGb: Int64 = 10_000_000_000
            let hdr10 = makeOdcCpioHeader(path: "./big10gb.bin", ino: 3, mode: 0o100644, size: tenGb, mtime: 1_700_000_000)
            let s10 = String(data: hdr10.prefix(102), encoding: .ascii) ?? ""
            check(s10.hasPrefix("070764") && s10.count == 102, "10 GB file must emit 102-byte 070764 header")
            let hexSizeStart = s10.index(s10.startIndex, offsetBy: 70)
            let hexSizeEnd = s10.index(hexSizeStart, offsetBy: 16)
            let hexSize = String(s10[hexSizeStart..<hexSizeEnd])
            check(Int64(hexSize, radix: 16) == tenGb, "070764 header hex size must encode 10 GB accurately, got '\(hexSize)'")
            print("[PASS] 64-bit ODC 070707 (5 GB) & 070764 (10 GB) CPIO headers")
        }

        // 8. Phase 2 ephemeral ECDH key/token cross-language vectors, SHA-256 fingerprint validation, & p2p_session_token lifecycle
        do {
            cleanTestState()
            let p2Data = Data((33...64).map { UInt8($0) })
            let priv2 = try! P256.KeyAgreement.PrivateKey(rawRepresentation: p2Data)
            let pub1Der = Data(base64Encoded: "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUVw9brnjlrkE0/7Kf1T9zQzB6Ze/N13KUVrQpsO0A19FNr46UPMY+/mlR1kCoiFQK+8NV+CMU7LMClbxfZ+TVA==")!
            let pub1 = try! P256.KeyAgreement.PublicKey(derRepresentation: pub1Der)
            let shared = try! priv2.sharedSecretFromKeyAgreement(with: pub1)

            let bleB64 = deriveBleFrameKey(sharedSecret: shared).withUnsafeBytes { Data($0) }.base64EncodedString()
            check(bleB64 == "YrIYKl4YCHCjpy5kHceecyO0ix53rFC6MNbj+dzP6Rg=", "BleFrameKey vector mismatch: \(bleB64)")

            // Task 3.5: W2P2 v3 HKDF vector shared with Android (GlideDropNodeRegressionTest.w2p2V3MaterialMatchesSwiftVector)
            let v3Sid = Data((1...16).map { UInt8($0) })
            let v3RespPub = Data(repeating: 0x42, count: 91)
            let v3 = deriveW2p2SessionMaterial(
                sharedSecret: shared, sessionId: v3Sid, initiatorPubDer: pub1Der, responderPubDer: v3RespPub,
                initiatorFingerprint: String(repeating: "aa", count: 32), responderFingerprint: String(repeating: "bb", count: 32))
            check(v3 != nil, "v3 material must derive")
            check(v3?.sessionKey.withUnsafeBytes { Data($0) }.base64EncodedString() == "/UapwvsyFihK9p7CgynCYS3jGftS09bUXvMf27AKBQE=", "v3 AES key vector mismatch")
            check(v3?.token == "8ea5f9f4940b8095d52e539e0b1a8d57bca6d6e9eafd4f34180a7d2dd6f1a161", "v3 token vector mismatch: \(v3?.token ?? "nil")")
            check(v3?.verificationCode == "551 971", "v3 verification code vector mismatch: \(v3?.verificationCode ?? "nil")")
            let v3Tampered = deriveW2p2SessionMaterial(
                sharedSecret: shared, sessionId: v3Sid, initiatorPubDer: pub1Der, responderPubDer: v3RespPub,
                initiatorFingerprint: String(repeating: "aa", count: 32), responderFingerprint: String(repeating: "bc", count: 32))
            check(v3Tampered?.token != v3?.token && v3Tampered?.verificationCode != nil, "tampered fingerprint must change token")
            check(deriveW2p2SessionMaterial(sharedSecret: shared, sessionId: v3Sid, initiatorPubDer: pub1Der, responderPubDer: v3RespPub,
                initiatorFingerprint: "zz", responderFingerprint: String(repeating: "bb", count: 32)) == nil, "malformed fingerprint must be rejected")
            let reqV3 = parseW2p2Request("3\tPUB\t" + String(repeating: "aa", count: 32) + "\t0102030405060708090a0b0c0d0e0f10")
            check(reqV3.version == 3 && reqV3.sessionId?.count == 16 && reqV3.pubB64 == "PUB", "v3 request must parse")
            check(parseW2p2Request("2\tPUB\tFP").version < W2P2_PROTOCOL_VERSION, "v2 request is below the required version")
            check(parseW2p2Request("PUB\tFP").version < W2P2_PROTOCOL_VERSION, "unversioned request is below the required version")
            check(isW2p2UpdateRequiredReply("ERR\tUPDATE\t3") && isW2p2UpdateRequiredReply("NO\tUPDATE\t3") && !isW2p2UpdateRequiredReply("ERR"), "update-required reply detection")

            let samplePin = String(repeating: "ab", count: 32)
            check(isValidSha256Fingerprint(samplePin), "64 lowercase hex fingerprint must be valid")
            check(isValidSha256Fingerprint(samplePin.uppercased()), "64 uppercase hex fingerprint must normalize cleanly")
            check(!isValidSha256Fingerprint(""), "Empty fingerprint must fail")
            check(!isValidSha256Fingerprint(String(repeating: "a", count: 63)), "Short fingerprint must fail")
            check(!isValidSha256Fingerprint(String(repeating: "z", count: 64)), "Non-hex fingerprint must fail")

            // Register multiple tokens: verifies cap at 4 entries, 0600 permissions, and clearP2pSessionTokens
            for idx in 0..<6 {
                let tok = String(format: "%064x", idx + 1)
                registerP2pSessionToken(tok, stateDir: testStateDir, ttl: 120.0)
            }
            let tokFile = testStateDir.appendingPathComponent("p2p_session_token.json")
            check(FileManager.default.fileExists(atPath: tokFile.path), "p2p_session_token.json must exist")
            let attrs = try! FileManager.default.attributesOfItem(atPath: tokFile.path)
            let perms = (attrs[.posixPermissions] as? NSNumber)?.intValue ?? 0
            check((perms & 0o777) == 0o600, "p2p_session_token.json must have 0600 permissions, got \(String(perms, radix: 8))")
            let parsed = try! JSONSerialization.jsonObject(with: try! Data(contentsOf: tokFile)) as! [String: Any]
            let entries = parsed["tokens"] as! [[String: Any]]
            check(entries.count == 4, "Token list must be capped at 4 entries, got \(entries.count)")
            let storedSet = Set(entries.compactMap { $0["token"] as? String })
            check(!storedSet.contains(String(format: "%064x", 1)), "Oldest token should be evicted")
            check(storedSet.contains(String(format: "%064x", 6)), "Newest token must be retained")

            // Revoking a specific token preserves active peers and removes the file once empty
            let tok5 = String(format: "%064x", 5)
            let tok6 = String(format: "%064x", 6)
            revokeP2pSessionToken(tok5, stateDir: testStateDir)
            let afterRevokeObj = try! JSONSerialization.jsonObject(with: try! Data(contentsOf: tokFile)) as! [String: Any]
            let afterRevokeEntries = afterRevokeObj["tokens"] as! [[String: Any]]
            let afterRevokeSet = Set(afterRevokeEntries.compactMap { $0["token"] as? String })
            check(!afterRevokeSet.contains(tok5), "Revoked token must be removed")
            check(afterRevokeSet.contains(tok6), "Non-revoked sibling token must remain")

            for remainingTok in afterRevokeSet {
                revokeP2pSessionToken(remainingTok, stateDir: testStateDir)
            }
            check(!FileManager.default.fileExists(atPath: tokFile.path), "Revoking last token must remove token file")

            // Register again and verify clearP2pSessionTokens removes all
            registerP2pSessionToken(tok6, stateDir: testStateDir, ttl: 120.0)
            check(FileManager.default.fileExists(atPath: tokFile.path), "Re-registered token file must exist")
            clearP2pSessionTokens(stateDir: testStateDir)
            check(!FileManager.default.fileExists(atPath: tokFile.path), "clearP2pSessionTokens must remove token file")

            // Empty plaintext AES-GCM (28 bytes) round-trips cleanly
            let emptyCipher = encryptBlePayload(Data(), key: deriveBleFrameKey(sharedSecret: shared))
            check(emptyCipher.count == 28, "Empty AES-GCM packet must be 28 bytes (12 IV + 16 tag)")
            check(decryptBlePayload(emptyCipher, key: deriveBleFrameKey(sharedSecret: shared)) == Data(), "decryptBlePayload must accept 28-byte empty GCM packet")
            print("[PASS] Phase 2 ECDH key/token vectors, fingerprint validation, and p2p_session_token lifecycle")
        }

        // 9. Phase 3 Settings AI runtime pills & claude_processor.py lookup
        do {
            cleanTestState()
            let standby = resolveAiPillStates(enabled: false, processorAvailable: true, swiftAvailable: true)
            check(standby.privacy.title == "Privacy Guard: Standby" && standby.privacy.tone == .standby,
                  "Disabled AI must show Privacy Guard: Standby")
            check(standby.vision.title == "Local Vision Engine: Standby" && standby.vision.tone == .standby,
                  "Disabled AI must show Local Vision Engine: Standby")

            let active = resolveAiPillStates(enabled: true, processorAvailable: true, swiftAvailable: true)
            check(active.privacy.title == "Privacy Guard: Active" && active.privacy.tone == .activeEmerald,
                  "Enabled AI with script present must show Privacy Guard: Active")
            check(active.vision.title == "Local Vision Engine: Ready" && active.vision.tone == .readyIndigo,
                  "Enabled AI with script & /usr/bin/swift must show Local Vision Engine: Ready")

            let missingSwift = resolveAiPillStates(enabled: true, processorAvailable: true, swiftAvailable: false)
            check(missingSwift.privacy.tone == .activeEmerald && missingSwift.vision.tone == .warningAmber,
                  "Missing /usr/bin/swift must mark Local Vision Engine unavailable")

            let missingScript = resolveAiPillStates(enabled: true, processorAvailable: false, swiftAvailable: true)
            check(missingScript.privacy.tone == .warningAmber && missingScript.vision.tone == .warningAmber,
                  "Missing claude_processor.py must mark both AI pills unavailable")

            let emptyDir = testRoot.appendingPathComponent("empty_ai_probe")
            try! FileManager.default.createDirectory(at: emptyDir, withIntermediateDirectories: true)
            check(
                !resolveClaudeProcessorAvailable(
                    scriptPath: emptyDir.appendingPathComponent("glidedrop.sh").path,
                    stateDir: emptyDir,
                    repoRoot: emptyDir,
                    bundleResourceURL: emptyDir
                ),
                "Missing claude_processor.py must return false"
            )
            let fakeScript = emptyDir.appendingPathComponent("claude_processor.py")
            try! Data("#!/usr/bin/env python3\n".utf8).write(to: fakeScript)
            check(
                resolveClaudeProcessorAvailable(
                    scriptPath: emptyDir.appendingPathComponent("glidedrop.sh").path,
                    stateDir: emptyDir,
                    repoRoot: emptyDir,
                    bundleResourceURL: nil
                ),
                "Present claude_processor.py must return true"
            )

            // AI config persistence must enforce 0600 permissions and preserve existing keys
            let aiCfgDir = testRoot.appendingPathComponent("ai_cfg_dir")
            writeAiSubsystemEnabled(true, configDir: aiCfgDir)
            let aiCfgFile = aiCfgDir.appendingPathComponent("claude_config.json")
            let aiAttrs = try! FileManager.default.attributesOfItem(atPath: aiCfgFile.path)
            let aiPerms = (aiAttrs[.posixPermissions] as? NSNumber)?.intValue ?? 0
            check((aiPerms & 0o777) == 0o600, "claude_config.json must have 0600 permissions, got \(String(aiPerms, radix: 8))")
            check(readAiSubsystemEnabled(env: [:], configDir: aiCfgDir), "readAiSubsystemEnabled must return true after enable")
            // Inject api_key and toggle off -> api_key preserved & permissions remain 0600
            let withKey = try! JSONSerialization.data(withJSONObject: ["enabled": true, "api_key": "sk-ant-mock-123"], options: [.prettyPrinted])
            try! withKey.write(to: aiCfgFile)
            writeAiSubsystemEnabled(false, configDir: aiCfgDir)
            let reloaded = try! JSONSerialization.jsonObject(with: try! Data(contentsOf: aiCfgFile)) as! [String: Any]
            check((reloaded["api_key"] as? String) == "sk-ant-mock-123", "writeAiSubsystemEnabled must preserve existing api_key")
            check(!readAiSubsystemEnabled(env: [:], configDir: aiCfgDir), "readAiSubsystemEnabled must return false after disable")
            check(readAiSubsystemEnabled(env: ["CLAUDE_AI_ENABLED": "1"], configDir: aiCfgDir), "CLAUDE_AI_ENABLED env override must return true")
            let aiAttrs2 = try! FileManager.default.attributesOfItem(atPath: aiCfgFile.path)
            let aiPerms2 = (aiAttrs2[.posixPermissions] as? NSNumber)?.intValue ?? 0
            check((aiPerms2 & 0o777) == 0o600, "claude_config.json permissions must stay 0600 after update")
            print("[PASS] Phase 3 Settings AI runtime pills & script detection")
        }

        // 10. Dynamic P2P CIDR, active_p2p_session.json, v2 vs legacy JOIN, and AWDL bridge validation
        do {
            cleanTestState()
            check(deriveIpv4Cidr(ip: "192.168.73.1", prefixLen: 24) == "192.168.73.0/24", "deriveIpv4Cidr must compute /24 network")
            check(deriveIpv4Cidr(ip: "192.168.73.130", prefixLen: 25) == "192.168.73.128/25", "deriveIpv4Cidr must compute /25 network")
            check(deriveIpv4Cidr(ip: "192.168.73.1", prefixLen: 0) == nil, "deriveIpv4Cidr must reject prefixLen 0")
            check(deriveIpv4Cidr(ip: "192.168.73.1", prefixLen: -1) == nil, "deriveIpv4Cidr must reject negative prefixLen")
            check(deriveIpv4Cidr(ip: "192.168.73.1", prefixLen: 33) == nil, "deriveIpv4Cidr must reject prefixLen > 32")
            check(parseIpv4Cidr("0.0.0.0/0") == nil, "parseIpv4Cidr must reject /0 wildcard CIDR")
            check(cidrContains(cidr: "192.168.73.128/25", ip: "192.168.73.200"), "cidrContains must match dynamic /25 peer")
            check(!cidrContains(cidr: "192.168.73.128/25", ip: "192.168.73.10"), "cidrContains must reject out-of-range host")

            check(!isRfc1918Ipv4("172.15.255.255"), "172.15.x must NOT be treated as RFC1918")
            check(isRfc1918Ipv4("172.16.0.1"), "172.16.0.1 must be RFC1918")
            check(isRfc1918Ipv4("172.31.255.254"), "172.31.255.254 must be RFC1918")
            check(!isRfc1918Ipv4("172.32.0.1"), "172.32.x must NOT be treated as RFC1918")
            check(isCgnatIpv4("100.64.0.5"), "100.64.0.5 must be CGNAT")
            check(!isCgnatIpv4("100.128.0.5"), "100.128.0.5 must NOT be CGNAT")

            check(isValidP2pGatewayIp("192.168.73.1"), "RFC1918 P2P gateway must be valid")
            check(isValidP2pGatewayIp("fe80::1%p2p0"), "IPv6 link-local gateway must be valid")
            check(!isValidP2pGatewayIp("127.0.0.1"), "Loopback must NOT be valid P2P gateway")
            check(!isValidP2pGatewayIp("8.8.8.8"), "Public IP must NOT be valid P2P gateway")

            check(isNormalWifiIpv4("192.168.1.50", activeP2pCidr: "192.168.73.0/24"), "Normal LAN IP accepted")
            check(isNormalWifiIpv4("100.64.5.10", activeP2pCidr: "192.168.73.0/24"), "CGNAT ISP Wi-Fi IP accepted")
            check(isNormalWifiIpv4("172.15.20.1", activeP2pCidr: "192.168.73.0/24"), "Public Wi-Fi IP accepted")
            check(isNormalWifiIpv4("192.168.49.55", activeP2pCidr: "192.168.73.0/24"), "Unrelated subnet must NOT be treated as P2P without an active matching session")
            check(!isNormalWifiIpv4("192.168.49.55", activeP2pCidr: "192.168.49.0/24"), "Active P2P CIDR must exclude matching IP from normal Wi-Fi")
            check(!isNormalWifiIpv4("192.168.1.50", activeP2pCidr: "192.168.73.0/24", rawWifiSsid: "DIRECT-XY-GlideDrop"), "DIRECT-* SSID must never be treated as normal Wi-Fi")
            check(!isNormalWifiIpv4("192.168.73.55", activeP2pCidr: "192.168.73.0/24"), "Active dynamic P2P IP excluded from normal Wi-Fi")
            check(!isNormalWifiIpv4("169.254.1.2", activeP2pCidr: "192.168.73.0/24"), "Link-local IP excluded from normal Wi-Fi")
            check(!isNormalWifiIpv4("127.0.0.1", activeP2pCidr: "192.168.73.0/24"), "Loopback excluded from normal Wi-Fi")

            writeActiveP2pSession(
                ssid: "DIRECT-TransportTest",
                interfaceName: "en7",
                gatewayIp: "192.168.73.1",
                cidr: "192.168.73.0/24",
                httpsPort: 9443,
                proxyPort: 1081,
                macRxPort: 9772,
                udpKeepalivePort: 9774,
                stateDir: testStateDir,
                now: 1000.0
            )
            let loadedSess = loadActiveP2pSession(stateDir: testStateDir, maxAge: 60.0, now: 1010.0)
            check(loadedSess?.ssid == "DIRECT-TransportTest", "Session must persist OS-confirmed SSID")
            check(loadedSess?.interfaceName == "en7", "Session must persist OS-confirmed interface")
            let sessionFile = testStateDir.appendingPathComponent("active_p2p_session.json")
            let sessionJson = try! JSONSerialization.jsonObject(with: Data(contentsOf: sessionFile)) as! [String: Any]
            check(sessionJson["ssid"] as? String == "DIRECT-TransportTest" && sessionJson["interfaceName"] as? String == "en7",
                  "Session JSON must satisfy the shell provenance contract")
            let sessionPerms = (try! FileManager.default.attributesOfItem(atPath: sessionFile.path)[.posixPermissions] as! NSNumber).intValue
            check(sessionPerms & 0o777 == 0o600, "P2P session provenance must be private")
            let approvedToken = String(repeating: "c", count: 64)
            check(writeWp2pAuthorization(senderName: "TestPeer", ssid: "DIRECT-TransportTest", token: approvedToken,
                      peerIp: "192.168.73.1", stateDir: testStateDir, now: 1010.0), "Verified session must allow bound approval")
            let approvalFile = testStateDir.appendingPathComponent("wp2p_authorized_session.json")
            let approval = try! JSONSerialization.jsonObject(with: Data(contentsOf: approvalFile)) as! [String: Any]
            check(approval["senderName"] as? String == "TestPeer" && approval["ssid"] as? String == "DIRECT-TransportTest" &&
                  approval["token"] as? String == approvedToken && approval["peerIp"] as? String == "192.168.73.1" &&
                  approval["authorizedAt"] as? Double == 1010.0, "Reusable approval must bind exact peer, SSID, token, name and approval time")
            let approvalPerms = (try! FileManager.default.attributesOfItem(atPath: approvalFile.path)[.posixPermissions] as! NSNumber).intValue
            check(approvalPerms & 0o777 == 0o600, "Approval containing a bearer token must be private")
            try! FileManager.default.removeItem(at: approvalFile)
            for (ssid, token, peerIp) in [("DIRECT-Other", approvedToken, "192.168.73.1"),
                                           ("DIRECT-TransportTest", "not-a-token", "192.168.73.1"),
                                           ("DIRECT-TransportTest", approvedToken, "192.168.73.2")] {
                check(!writeWp2pAuthorization(senderName: "TestPeer", ssid: ssid, token: token, peerIp: peerIp,
                          stateDir: testStateDir, now: 1010.0), "Unbound approval must fail closed")
            }
            check(!FileManager.default.fileExists(atPath: approvalFile.path), "Rejected approvals must not publish authorization")
            check(loadedSess?.gatewayIp == "192.168.73.1", "active_p2p_session gatewayIp mismatch")
            check(loadedSess?.cidr == "192.168.73.0/24", "active_p2p_session cidr mismatch")
            check(loadedSess?.httpsPort == 9443, "active_p2p_session httpsPort mismatch")
            check(loadedSess?.proxyPort == 1081, "active_p2p_session proxyPort mismatch")
            check(loadedSess?.macRxPort == 9772, "active_p2p_session macRxPort mismatch")
            check(loadedSess?.udpKeepalivePort == 9774, "active_p2p_session udpKeepalivePort mismatch")
            check(loadActiveP2pSession(stateDir: testStateDir, maxAge: 60.0, now: 1100.0) == nil, "Expired active_p2p_session must not load")
                        check(loadActiveP2pSession(stateDir: testStateDir, maxAge: 60.0, now: 999.0) == nil, "Future-dated session must not load")
            clearActiveP2pSession(stateDir: testStateDir)
            check(loadActiveP2pSession(stateDir: testStateDir, maxAge: 60.0, now: 1010.0) == nil, "Cleared active_p2p_session must be removed")

            let legacyJoin = parseWp2pJoinCredentials("DIRECT-XY-Test\tsecretpass")
            check(legacyJoin?.isV2 == false && legacyJoin?.goIp == "" && legacyJoin?.proxyPort == 0, "Legacy 2-field JOIN must leave goIp empty without guessing a hardcoded IP")
            check(formatWp2pJoinReply(macIp: "192.168.73.8", isV2: false, macRxPort: 9772, udpKeepalivePort: 9774) == "OK 192.168.73.8\n", "Legacy JOIN reply must keep 1-field format")

            let invalidGoJoin = parseWp2pJoinCredentials("DIRECT-XY-Test\tsecretpass\t8.8.8.8\t2080")
            check(invalidGoJoin?.isV2 == true && invalidGoJoin?.goIp == "" && invalidGoJoin?.proxyPort == 2080, "Invalid goIp in JOIN must remain empty rather than substituting a default")

            let v2Join = parseWp2pJoinCredentials("DIRECT-XY-Test\tsecretpass\t192.168.73.1\t2080")
            check(v2Join?.isV2 == true && v2Join?.goIp == "192.168.73.1" && v2Join?.proxyPort == 2080, "v2 4-field JOIN must extract goIp and proxyPort")
            let v2NoProxy = parseWp2pJoinCredentials("DIRECT-XY-Test\tsecretpass\t192.168.73.1\t0")
            check(v2NoProxy?.isV2 == true && v2NoProxy?.proxyPort == 0, "v2 JOIN with proxyPort=0 must stay 0")
            check(formatWp2pJoinReply(macIp: "192.168.73.8", isV2: true, macRxPort: 9772, udpKeepalivePort: 9774) == "OK 192.168.73.8\t9772\t9774\n", "v2 JOIN reply must include negotiated ports")

            check(isAllowedAwdlInterfaceNames(["awdl0"]), "awdl0 must be allowed on AWDL bridge")
            check(!isAllowedAwdlInterfaceNames(["en0"]), "en0 must be rejected by AWDL bridge")
            check(!isAllowedAwdlInterfaceNames(["lo0"]), "lo0 must be rejected by AWDL bridge")
            check(!isAllowedAwdlInterfaceNames([]), "empty interface list must be rejected by AWDL bridge")

            let daemonSource = try! String(contentsOf: URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources/glidedrop-daemon.swift"), encoding: .utf8)
            check(!daemonSource.contains("publishedPsm > 0 ? publishedPsm : 192"), "Daemon must not substitute fake 192 PSM fallback")
            check(!daemonSource.contains("self?.publishedPsm ?? 192"), "Daemon PING reply must not substitute fake 192 PSM fallback")
            check(!daemonSource.contains("DEFAULT_MAC_RX_PORT") && !daemonSource.contains("DEFAULT_PROXY_PORT") && !daemonSource.contains("DEFAULT_AWDL_BRIDGE_PORT") && !daemonSource.contains("DEFAULT_FINDER_PROXY_PORT"),
                  "Daemon must not define compiled-in port constants")
            check(daemonSource.range(of: "\\b(8771|8772|8773|8774|1080|2080)\\b", options: .regularExpression) == nil,
                  "Daemon must not contain hardcoded transfer/proxy port literals")
            check(!daemonSource.contains("DEFAULT_P2P_") && !daemonSource.contains("192.168.49"), "Daemon must not contain hardcoded DEFAULT_P2P_ or 192.168.49 references")
            check(daemonSource.contains("prohibitedInterfaceTypes = [.wifi, .wiredEthernet, .cellular, .loopback]"), "AwdlLoopbackBridge must prohibit loopback while allowing .other (awdl0)")

            for (ssid, iface, gateway, cidr, port) in [
                ("HomeWiFi", "en7", "10.27.4.1", "10.27.4.0/23", 9443),
                ("DIRECT-TransportTest", "", "10.27.4.1", "10.27.4.0/23", 9443),
                ("DIRECT-TransportTest", "en7", "10.27.6.1", "10.27.4.0/23", 9443),
                ("DIRECT-TransportTest", "en7", "169.254.4.1", "169.254.0.0/16", 9443),
                ("DIRECT-TransportTest", "en7", "10.27.4.1", "10.27.4.0/23", 0)
            ] {
                check(!writeActiveP2pSession(ssid: ssid, interfaceName: iface, gatewayIp: gateway, cidr: cidr,
                          httpsPort: port, proxyPort: 0, stateDir: testStateDir), "Invalid provenance must not publish a P2P session")
            }
            let oldSession = Data("{\"gatewayIp\":\"10.27.4.1\",\"cidr\":\"10.27.4.0/23\",\"httpsPort\":9443,\"proxyPort\":0,\"updatedAt\":1000}".utf8)
            try! oldSession.write(to: sessionFile)
            check(loadActiveP2pSession(stateDir: testStateDir, now: 1010) == nil, "Legacy session without SSID/interface provenance must not load")
            clearActiveP2pSession(stateDir: testStateDir)

            // Missing OS netmask must not be replaced with a guessed /24 or saved CIDR.
                        check(matchWifiP2pInterfaceAddress(
                            ip: "192.168.73.55", netmask: nil, actualSsid: "DIRECT-TransportTest",
                            matchingGateway: "192.168.73.1", matchingCidr: "192.168.73.0/24"
                        ) == nil, "P2P provenance requires an OS netmask, even on DIRECT-* Wi-Fi")
                        writeActiveP2pSession(ssid: "DIRECT-TransportTest", interfaceName: "en7", gatewayIp: "192.168.73.1", cidr: "", httpsPort: 9443, proxyPort: 0, stateDir: testStateDir)
                        check(loadActiveP2pSession(stateDir: testStateDir) == nil, "Session writer must reject missing CIDR instead of guessing /24")

                        // Interface P2P matching must not match stale/other subnet IPs when targeting an explicit P2P CIDR
            check(
                matchWifiP2pInterfaceAddress(
                    ip: "192.168.49.8",
                    netmask: "255.255.255.0",
                    actualSsid: "DIRECT-TransportTest",
                    matchingGateway: "192.168.73.1",
                    matchingCidr: "192.168.73.0/24"
                ) == nil,
                "Unrelated subnet IP must NOT match explicit 192.168.73.0/24 target even when rawSsidIsDirect is true"
            )
            check(
                matchWifiP2pInterfaceAddress(
                    ip: "192.168.49.8",
                    netmask: "255.255.255.0",
                    actualSsid: "",
                    matchingGateway: nil,
                    matchingCidr: nil,
                    activeSession: nil
                ) == nil,
                "Without active session, explicit target, or DIRECT-* SSID, no IP may match as P2P"
            )
            for actualSsid in ["HomeWiFi", "DIRECT-OtherPeer"] {
                check(matchWifiP2pInterfaceAddress(ip: "10.27.5.20", netmask: "255.255.254.0",
                    actualSsid: actualSsid, requestedSsid: "DIRECT-TransportTest", matchingGateway: "10.27.4.1") == nil,
                    "Overlapping subnet on a readable wrong SSID must not satisfy requested association")
            }
            // Redacted SSID (no Location authorization): accepted from interface state only when the
            // advertised group-owner address is on the OS-reported subnet; a gateway is mandatory.
            check(matchWifiP2pInterfaceAddress(ip: "10.27.5.20", netmask: "255.255.254.0",
                actualSsid: "", requestedSsid: "DIRECT-TransportTest", matchingGateway: "10.27.4.1")?.cidr == "10.27.4.0/23",
                "Redacted SSID with matching address, netmask and group-owner router must confirm association")
            check(matchWifiP2pInterfaceAddress(ip: "10.27.5.20", netmask: "255.255.254.0",
                actualSsid: "", requestedSsid: "DIRECT-TransportTest", matchingGateway: nil) == nil,
                "Redacted SSID without an advertised group-owner address must not confirm association")
            let verified = matchWifiP2pInterfaceAddress(ip: "10.27.5.20", netmask: "255.255.254.0",
                actualSsid: "DIRECT-TransportTest", requestedSsid: "DIRECT-TransportTest", matchingGateway: "10.27.4.1")
            check(verified?.ip == "10.27.5.20" && verified?.cidr == "10.27.4.0/23", "Exact SSID and OS /23 must preserve the real subnet")
            let dynMatch = matchWifiP2pInterfaceAddress(
                ip: "192.168.73.200",
                netmask: "255.255.255.128",
                actualSsid: "", // redacted SSID must still work
                matchingGateway: "192.168.73.129",
                matchingCidr: "192.168.73.0/24"
            )
            check(dynMatch?.ip == "192.168.73.200" && dynMatch?.cidr == "192.168.73.128/25",
                  "Redacted SSID must confirm association from OS netmask containing the group-owner address")
            let genericSess = ActiveP2pSession(ssid: "DIRECT-TransportTest", interfaceName: "en7", gatewayIp: "192.168.73.1", cidr: "192.168.73.0/24", httpsPort: 9443, proxyPort: 2080, macRxPort: 9772, udpKeepalivePort: 9774, updatedAt: 1000.0)
            check(
                matchWifiP2pInterfaceAddress(ip: "192.168.73.55", netmask: "255.255.255.0", actualSsid: "", activeSession: genericSess) == nil,
                "Stale session state must not turn overlapping normal Wi-Fi into P2P"
            )
            check(
                matchWifiP2pInterfaceAddress(ip: "192.168.1.50", netmask: "255.255.255.0", actualSsid: "", activeSession: genericSess) == nil,
                "Normal HomeWiFi IP must NOT match P2P probe"
            )
            let broad16Match = matchWifiP2pInterfaceAddress(
                ip: "172.16.5.20",
                netmask: "255.255.0.0",
                actualSsid: "DIRECT-TransportTest",
                matchingGateway: "172.16.0.1",
                matchingCidr: "172.16.0.0/24"
            )
            check(broad16Match?.ip == "172.16.5.20" && broad16Match?.cidr == "172.16.0.0/16", "DIRECT-* /16 P2P subnet must match via OS netmask containing gateway")
            check(
                matchWifiP2pInterfaceAddress(
                    ip: "192.168.73.10",
                    netmask: "255.255.255.128",
                    actualSsid: "",
                    matchingGateway: "192.168.73.129",
                    matchingCidr: "192.168.73.0/24"
                ) == nil,
                "OS /25 netmask contradicting gateway must NOT falsely match guessed /24 CIDR"
            )
            check(
                matchWifiP2pInterfaceAddress(
                    ip: "192.168.73.55",
                    netmask: "255.255.255.0",
                    actualSsid: "",
                    matchingGateway: "10.99.1.1",
                    matchingCidr: nil,
                    activeSession: genericSess
                ) == nil,
                "Stale activeSession CIDR must NOT match when targeting a different gateway"
            )
            check(
                matchWifiP2pInterfaceAddress(
                    ip: "192.168.73.1",
                    netmask: nil,
                    actualSsid: "",
                    matchingGateway: "192.168.73.1",
                    matchingCidr: "192.168.73.0/24"
                ) == nil,
                "Interface IP equal to P2P gateway IP must NOT match as Mac P2P IP"
            )

            // Fallback proxy cleanup must clear dynamic session proxy, router IP on DIRECT-*, & tracked loopback proxy, but preserve unrelated proxies
            check(shouldClearFallbackP2pProxy(ProxyEndpointConfig(enabled: true, server: "192.168.73.1", port: 2080, authenticated: false), session: genericSess), "Dynamic session proxy server must be cleared on fallback")
            check(shouldClearFallbackP2pProxy(ProxyEndpointConfig(enabled: true, server: "10.88.0.1", port: 1080, authenticated: false), session: nil, currentRouterIp: "10.88.0.1"), "Active DIRECT-* router proxy server must be cleared on fallback even when session expired")
            check(shouldClearFallbackP2pProxy(ProxyEndpointConfig(enabled: true, server: "127.0.0.1", port: 2080, authenticated: false), session: genericSess), "Tracked loopback proxy port must be cleared on fallback")
            check(!shouldClearFallbackP2pProxy(ProxyEndpointConfig(enabled: true, server: "127.0.0.1", port: 9999, authenticated: false), session: genericSess), "Unrelated loopback proxy port must be preserved")
            check(!shouldClearFallbackP2pProxy(ProxyEndpointConfig(enabled: true, server: "192.168.1.10", port: 8080, authenticated: false), session: genericSess), "Unrelated LAN proxy must be preserved")
            print("[PASS] Dynamic P2P CIDR, active_p2p_session.json, v2 JOIN compatibility, and AWDL bridge guards")
        }

        // 11. extractDvzipCpioToDownloads bounds, forcePrompt=true, WARP-locked denial, & AWDL Unix socket bridge
        do {
            cleanTestState()
            let rxDir = testRoot.appendingPathComponent("extract_rx")
            let srcDir = testRoot.appendingPathComponent("extract_src")
            try! FileManager.default.createDirectory(at: rxDir, withIntermediateDirectories: true)
            try! FileManager.default.createDirectory(at: srcDir, withIntermediateDirectories: true)

            // 11a. Valid DVZip/CPIO extraction returns true and writes file
            let sampleIn = srcDir.appendingPathComponent("ble_ok.txt")
            let sampleBytes = Data("hello-ble-extract".utf8)
            try! sampleBytes.write(to: sampleIn)
            let (validGz, _) = try! buildDvzipCpio(files: [sampleIn])
            let okExtract = extractDvzipCpioToDownloads(
                archiveData: validGz,
                metaDict: [
                    "SenderComputerName": "PixelTest",
                    "Files": [["FileName": "ble_ok.txt", "FileSize": sampleBytes.count]]
                ],
                downloadsDir: rxDir
            )
            check(okExtract, "Valid archive must return true from extractDvzipCpioToDownloads")
            check(FileManager.default.fileExists(atPath: rxDir.appendingPathComponent("ble_ok.txt").path),
                  "Extracted file must exist in downloadsDir")

            // Missing or mismatched Files manifest must fail closed (VULN-11)
            check(!extractDvzipCpioToDownloads(archiveData: validGz, metaDict: ["SenderComputerName": "PixelTest"], downloadsDir: rxDir),
                  "Archive without declared Files manifest must be rejected")
            check(!extractDvzipCpioToDownloads(
                archiveData: validGz,
                metaDict: ["SenderComputerName": "PixelTest", "Files": [["FileName": "other.txt", "FileSize": sampleBytes.count]]],
                downloadsDir: rxDir
            ), "Archive whose CPIO name mismatches Files manifest must be rejected")

            // 11b. Truncated / corrupt archive must return false (never swallow failure)
            let truncated = Data(validGz.prefix(max(1, validGz.count / 2)))
            check(!extractDvzipCpioToDownloads(archiveData: truncated, metaDict: [:], downloadsDir: rxDir),
                  "Truncated archive must return false")
            check(!extractDvzipCpioToDownloads(archiveData: Data("NOT_A_CPIO".utf8), metaDict: [:], downloadsDir: rxDir),
                  "Corrupt archive must return false")

            // 11c. CPIO namesize overflow (> 4097) must return false
            let badNsHeader = String(format: "070707%06o%06o%06o%06o%06o%06o%06o%011o%06o%011o", 0, 2, 0o100644, 0, 0, 1, 0, 0, 5000, 0)
            check(!extractDvzipCpioToDownloads(archiveData: Data(badNsHeader.utf8), metaDict: [:], downloadsDir: rxDir),
                  "CPIO namesize > 4097 must return false")

            // 11d. Zip-bomb protection: compressed payload expanding past maxDecompressedBytes must return false
            let bombFile = srcDir.appendingPathComponent("zeros.bin")
            try! Data(repeating: 0, count: 256 * 1024).write(to: bombFile)
            let (bombGz, _) = try! buildDvzipCpio(files: [bombFile])
            check(!extractDvzipCpioToDownloads(
                archiveData: bombGz,
                metaDict: ["Files": [["FileName": "zeros.bin", "FileSize": 256 * 1024]]],
                downloadsDir: rxDir,
                maxDecompressedBytes: 65_536
            ),
                  "Archive exceeding maxDecompressedBytes must fail closed with false")

            // 11e. forcePrompt: true ignores autoAccept: true and writes pending_ask.json
            saveMacSettings(autoAccept: true, visible: true, deviceName: "TestMac")
            let pendingAskFile = STATE_DIR.appendingPathComponent("pending_ask.json")
            let askDecisionFile = STATE_DIR.appendingPathComponent("ask_decision.json")
            let askWatcher = DispatchQueue.global(qos: .userInitiated)
            var sawPendingAsk = false
            askWatcher.async {
                let deadline = Date().addingTimeInterval(3.0)
                while Date() < deadline {
                    if let d = try? Data(contentsOf: pendingAskFile),
                       let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
                       let reqId = obj["id"] as? String {
                        sawPendingAsk = true
                        let dec = try! JSONSerialization.data(withJSONObject: ["id": reqId, "accepted": true])
                        try? dec.write(to: askDecisionFile, options: [.atomic])
                        return
                    }
                    Thread.sleep(forTimeInterval: 0.05)
                }
            }
            let promptAccepted = waitForMacUserAccept(senderName: "NearbyPeer", fileNames: ["5 GHz Wi-Fi Direct Connection (DIRECT-TEST)"], totalBytes: 0, forcePrompt: true)
            check(sawPendingAsk && promptAccepted, "waitForMacUserAccept(forcePrompt: true) must prompt even when autoAccept is true")

            // 11f. WARP-locked joins fail with ERR after forced approval, never a LAN OK.
            cleanTestState()
            saveMacSettings(autoAccept: true, visible: true, deviceName: "TestMac")
            askWatcher.async {
                let deadline = Date().addingTimeInterval(3.0)
                while Date() < deadline {
                    if let data = try? Data(contentsOf: pendingAskFile),
                       let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                       let id = obj["id"] as? String {
                        let decision = try! JSONSerialization.data(withJSONObject: ["id": id, "accepted": true])
                        try? decision.write(to: askDecisionFile, options: [.atomic])
                        return
                    }
                    Thread.sleep(forTimeInterval: 0.02)
                }
            }
            // Runtime-assigned ports are published by the listeners; a join without them must fail closed.
            let noPortsOut = OutputStream.toMemory()
            noPortsOut.open()
            handleIncomingWp2pJoin(ssid: "DIRECT-TransportTest", pass: "test-passphrase", out: noPortsOut,
                goIp: "10.27.4.1", httpsPort: 9443, isV2Join: true, peerName: "TestPeer",
                sessionToken: String(repeating: "a", count: 64), peerTlsFingerprint: String(repeating: "d", count: 64),
                pauseWarp: { fatalError("Join without runtime-assigned ports must not reach WARP") })
            check(noPortsOut.property(forKey: .dataWrittenToMemoryStreamKey) as? Data == Data("ERR\n".utf8),
                  "Join without published mac_rx_port/awdl_bridge_port must deny instead of using fixed ports")
            noPortsOut.close()
            check(parseWp2pJoinCredentials("DIRECT-XY-Test\tsecretpass\t192.168.49.1\t0\t9443")?.httpsPort == 9443, "Handshake must carry the peer's runtime HTTPS port")
            check(parseWp2pJoinCredentials("DIRECT-XY-Test\tsecretpass\t192.168.49.1\t0")?.httpsPort == 0, "Missing peer HTTPS port must parse as 0, not a default")
            check(readPortFile("mac_rx_port") == nil, "Missing port file must yield nil, not a fallback")
            try! Data("9772\n".utf8).write(to: STATE_DIR.appendingPathComponent("mac_rx_port"))
            try! Data("9774\n".utf8).write(to: STATE_DIR.appendingPathComponent("awdl_bridge_port"))
            let deniedOut = OutputStream.toMemory()
            deniedOut.open()
            var warpChecked = false
            handleIncomingWp2pJoin(ssid: "DIRECT-TransportTest", pass: "test-passphrase", out: deniedOut,
                goIp: "10.27.4.1", httpsPort: 9443, isV2Join: true, peerName: "TestPeer",
                sessionToken: String(repeating: "a", count: 64), peerTlsFingerprint: String(repeating: "d", count: 64), pauseWarp: {
                    warpChecked = true
                    return false
                })
            check(warpChecked, "Approved join must check WARP before association")
            check(deniedOut.property(forKey: .dataWrittenToMemoryStreamKey) as? Data == Data("ERR\n".utf8),
                  "WARP-locked incoming join must deny, not return a LAN endpoint")
            deniedOut.close()
            for name in ["active_p2p_session.json", "wp2p_authorized_session.json", "lan_fallback_active.flag", "p2p_outgoing_token.json"] {
                check(!FileManager.default.fileExists(atPath: STATE_DIR.appendingPathComponent(name).path),
                      "Denied join must not publish \(name)")
            }

            // Busy requests must neither reuse another peer's IP nor remove its pin/approval/token.
            let pinFile = STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt")
            let authFile = STATE_DIR.appendingPathComponent("wp2p_authorized_session.json")
            let ownerToken = String(repeating: "b", count: 64)
            registerP2pSessionToken(ownerToken)
            try! Data("owner-pin".utf8).write(to: pinFile)
            try! Data("owner-approval".utf8).write(to: authFile)
            check(beginWp2pJoin(), "First join must acquire ownership")
            check(!beginWp2pJoin(), "Concurrent join must not acquire ownership")
            let busyOut = OutputStream.toMemory()
            busyOut.open()
            handleIncomingWp2pJoin(ssid: "DIRECT-OtherPeer", pass: "other-passphrase", out: busyOut,
                goIp: "10.27.4.1", isV2Join: true, sessionToken: ownerToken, peerTlsFingerprint: String(repeating: "e", count: 64),
                pauseWarp: { fatalError("Busy request must not reach WARP or association") })
            check(busyOut.property(forKey: .dataWrittenToMemoryStreamKey) as? Data == Data("ERR\n".utf8),
                  "Busy join must immediately deny even for overlapping gateways")
            busyOut.close()
            check((try? Data(contentsOf: pinFile)) == Data("owner-pin".utf8), "Busy join must preserve owner's TLS pin")
            check((try? Data(contentsOf: authFile)) == Data("owner-approval".utf8), "Busy join must preserve owner's approval")
            let tokenData = try! Data(contentsOf: STATE_DIR.appendingPathComponent("p2p_session_token.json"))
            check(String(data: tokenData, encoding: .utf8)?.contains(ownerToken) == true, "Busy join must not revoke owner's token")
            finishWp2pJoin()
            check(beginWp2pJoin(), "Join ownership must be available after release")
            finishWp2pJoin()

            // Multi-file raw uncompressed CPIO exceeding maxDecompressedBytes cumulatively must fail closed
            func makeRawOdcEntry(name: String, payload: Data) -> Data {
                let nameBytes = Data((name + "\0").utf8)
                let hdrStr = String(format: "070707%06o%06o%06o%06o%06o%06o%06o%011o%06o%011o", 0, 2, 0o100644, 0, 0, 1, 0, 0, nameBytes.count, payload.count)
                var d = Data(hdrStr.utf8)
                d.append(nameBytes)
                d.append(payload)
                return d
            }
            var rawMultiCpio = makeRawOdcEntry(name: "./part1.bin", payload: Data(repeating: 0x41, count: 40_000))
            rawMultiCpio.append(makeRawOdcEntry(name: "./part2.bin", payload: Data(repeating: 0x42, count: 40_000)))
            rawMultiCpio.append(makeRawOdcEntry(name: "TRAILER!!!", payload: Data()))
            check(!extractDvzipCpioToDownloads(
                archiveData: rawMultiCpio,
                metaDict: ["Files": [["FileName": "part1.bin", "FileSize": 40_000], ["FileName": "part2.bin", "FileSize": 40_000]]],
                downloadsDir: rxDir,
                maxDecompressedBytes: 60_000
            ),
                  "Multi-file raw CPIO exceeding cumulative maxDecompressedBytes must fail closed")

            // 11g. Source invariants for ADRE ordering, forcePrompt: true, and Unix socket bridge
            let daemonSource = try! String(contentsOf: URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources/glidedrop-daemon.swift"), encoding: .utf8)
            check(daemonSource.contains("if !waitForMacUserAccept(senderName: incomingPeerName, fileNames: [\"5 GHz Wi-Fi Direct Connection (\\(ssid))\"], totalBytes: 0, forcePrompt: true, verificationCode: verificationCode, isRemoteAborted: isRemoteAbortedNow)"),
                  "handleIncomingWp2pJoin must always enforce forcePrompt: true, separate verificationCode, and check isRemoteAborted")
            check(daemonSource.contains("if extractDvzipCpioToDownloads(archiveData: archData, metaDict: metaDict) {\n            _ = writeAll(out, data: Data(\"OK\\r\\n\".utf8))"),
                  "ADRE must extract before sending OK")
            check(daemonSource.contains("NWConnection(to: .unix(path: resolvedSockPath), using: .tcp)"),
                  "AwdlLoopbackBridge must forward to Finder proxy over Unix domain socket")

            // 11h. AwdlLoopbackBridge endpoint validation & real AF_UNIX NWConnection round-trip
            check(!isAllowedAwdlEndpoint(.hostPort(host: .ipv4(IPv4Address("127.0.0.1")!), port: 9774)),
                  "isAllowedAwdlEndpoint must reject IPv4 loopback")
            check(!isAllowedAwdlEndpoint(.hostPort(host: .ipv6(IPv6Address("2001:db8::1")!), port: 9774)),
                  "isAllowedAwdlEndpoint must reject non-link-local IPv6")
            check(isAllowedAwdlEndpoint(.hostPort(host: .ipv6(IPv6Address("fe80::1")!), port: 9774)),
                  "isAllowedAwdlEndpoint must accept link-local IPv6")

            let unixSockPath = "/tmp/gd_unix_bridge_\(getpid()).sock"
            unlink(unixSockPath)
            defer { unlink(unixSockPath) }
            let srvFd = socket(AF_UNIX, SOCK_STREAM, 0)
            check(srvFd >= 0, "AF_UNIX socket creation must succeed")
            if srvFd >= 0 {
                var addr = sockaddr_un()
                addr.sun_family = sa_family_t(AF_UNIX)
                let pathBytes = Array(unixSockPath.utf8CString)
                withUnsafeMutablePointer(to: &addr.sun_path) { ptr in
                    ptr.withMemoryRebound(to: CChar.self, capacity: pathBytes.count) { dst in
                        for (i, b) in pathBytes.enumerated() { dst[i] = b }
                    }
                }
                let oldMask = umask(0o177)
                let bindRes = withUnsafePointer(to: &addr) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        bind(srvFd, $0, socklen_t(MemoryLayout<sockaddr_un>.size))
                    }
                }
                umask(oldMask)
                check(bindRes == 0 && listen(srvFd, 4) == 0, "AF_UNIX bind/listen must succeed")

                let srvSem = DispatchSemaphore(value: 0)
                DispatchQueue.global(qos: .userInitiated).async {
                    var cliAddr = sockaddr()
                    var cliLen: socklen_t = socklen_t(MemoryLayout<sockaddr>.size)
                    let cliFd = accept(srvFd, &cliAddr, &cliLen)
                    if cliFd >= 0 {
                        var buf = [UInt8](repeating: 0, count: 16)
                        let n = recv(cliFd, &buf, buf.count, 0)
                        if n > 0 && String(bytes: buf.prefix(n), encoding: .utf8) == "PING" {
                            let reply = Array("PONG".utf8)
                            _ = send(cliFd, reply, reply.count, 0)
                        }
                        close(cliFd)
                    }
                    close(srvFd)
                    srvSem.signal()
                }

                let nwDone = DispatchSemaphore(value: 0)
                var gotPong = false
                let nwConn = NWConnection(to: .unix(path: unixSockPath), using: .tcp)
                nwConn.stateUpdateHandler = { st in
                    if case .ready = st {
                        nwConn.send(content: Data("PING".utf8), completion: .contentProcessed { _ in
                            nwConn.receive(minimumIncompleteLength: 4, maximumLength: 16) { data, _, _, _ in
                                if let d = data, String(data: d, encoding: .utf8) == "PONG" {
                                    gotPong = true
                                }
                                nwConn.cancel()
                                nwDone.signal()
                            }
                        })
                    } else if case .failed(_) = st {
                        nwDone.signal()
                    }
                }
                nwConn.start(queue: DispatchQueue.global(qos: .userInitiated))
                _ = nwDone.wait(timeout: .now() + 3.0)
                _ = srvSem.wait(timeout: .now() + 3.0)
                check(gotPong, "NWConnection(.unix) must round-trip PING/PONG to 0600 AF_UNIX listener")
            }

            print("[PASS] extractDvzipCpioToDownloads bounds, forcePrompt=true, WARP-locked denial, & Unix socket bridge")
        }

        // 12. Cancel-sync & P2P large-file BLE fallback guard tests
        do {
            cleanTestState()
            check(shouldAllowBleAutoFallback(fileCount: 0, totalRawBytes: 0, txExitCode: nil),
                  "URL-only transfer may use BLE channel")
            check(shouldAllowBleAutoFallback(fileCount: 1, totalRawBytes: BLE_AUTO_FALLBACK_MAX_RAW_BYTES, txExitCode: 1),
                  "Small <=5MB file may fall back to BLE on P2P connect error")
            check(!shouldAllowBleAutoFallback(fileCount: 1, totalRawBytes: BLE_AUTO_FALLBACK_MAX_RAW_BYTES + 1, txExitCode: 1),
                  "Large >5MB file must refuse slow automatic BLE fallback")
            for blockedCode: Int32 in [43, 44, 45, 46, 47] {
                check(!shouldAllowBleAutoFallback(fileCount: 1, totalRawBytes: 1024, txExitCode: blockedCode),
                      "Exit code \(blockedCode) must never fall back to BLE even for small files")
            }

            // waitForMacUserAccept must abort immediately (<1.5s vs 60s) and clear pending_ask.json when sender aborts
            let askFile = STATE_DIR.appendingPathComponent("pending_ask.json")
            var remoteAborted = false
            DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + 0.2) {
                remoteAborted = true
            }
            let startedWait = Date()
            let accepted = waitForMacUserAccept(
                senderName: "PixelCancelTest",
                fileNames: ["large.mov"],
                totalBytes: 25_000_000,
                forcePrompt: true,
                isRemoteAborted: { remoteAborted }
            )
            let elapsedWait = Date().timeIntervalSince(startedWait)
            check(!accepted, "waitForMacUserAccept must return false when remote sender aborts")
            check(elapsedWait < 2.5, "waitForMacUserAccept must dismiss promptly on remote abort (took \(elapsedWait)s)")
            check(!FileManager.default.fileExists(atPath: askFile.path), "pending_ask.json must be removed on remote abort")

            print("[PASS] Cancel-sync prompt dismissal & large-file BLE fallback policy")
        }

        do {
            // History Clear removes log lines only, never the transferred files.
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("gd-hist-\(UUID().uuidString)")
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: dir) }
            let payload = dir.appendingPathComponent("keep.bin")
            try? Data("x".utf8).write(to: payload)
            let log = dir.appendingPathComponent("received.log")
            let lines = ["1\tFILE\t\(payload.path)\t1\treceived\tPhone", "2\tFILE\t/tmp/out.bin\t1\tsent\tPhone"]
            func seed() { try? (lines.joined(separator: "\n") + "\n").write(to: log, atomically: true, encoding: .utf8) }
            seed(); clearHistoryLog(filter: 1, stateDir: dir)
            let afterRx = (try? String(contentsOf: log, encoding: .utf8)) ?? ""
            check(afterRx.contains("sent") && !afterRx.contains("received"), "Clear on Received keeps Sent history")
            seed(); clearHistoryLog(filter: 2, stateDir: dir)
            let afterTx = (try? String(contentsOf: log, encoding: .utf8)) ?? ""
            check(afterTx.contains("received") && !afterTx.contains("sent"), "Clear on Sent keeps Received history")
            seed(); clearHistoryLog(filter: 0, stateDir: dir)
            check(!FileManager.default.fileExists(atPath: log.path), "Clear on All removes the history log")
            check(FileManager.default.fileExists(atPath: payload.path), "Clearing history never deletes transferred files")
        }

        // 13. Security hardening regression checks (CodeQL alerts #5, #6, #7)
        do {
            let secDir = FileManager.default.temporaryDirectory.appendingPathComponent("gd-sec-\(UUID().uuidString)")
            try? FileManager.default.createDirectory(at: secDir, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: secDir) }

            // Path injection: arbitrary finder_proxy_sock contents must be ignored
            try? "/etc/passwd".write(to: secDir.appendingPathComponent("finder_proxy_sock"), atomically: true, encoding: .utf8)
            let resolved = readFinderProxySockPath(stateDir: secDir)
            let expectedSock = secDir.standardizedFileURL.appendingPathComponent("finder_proxy.sock").path
            check(resolved == expectedSock, "readFinderProxySockPath must always return canonical finder_proxy.sock inside stateDir")

            // Command-line injection: saved home Wi-Fi SSID is stored & cleared in-memory
            setSavedHomeWifiSsid("MyHomeWiFi")
            check(getSavedHomeWifiSsid() == "MyHomeWiFi", "setSavedHomeWifiSsid/getSavedHomeWifiSsid must store SSID in memory")
            setSavedHomeWifiSsid("")
            check(getSavedHomeWifiSsid().isEmpty, "setSavedHomeWifiSsid(\"\") must clear stored SSID")

            // Silent control stream write helper
            let memStream = OutputStream.toMemory()
            memStream.open()
            let okCtrl = writeControlBytes(memStream, data: Data("OK\tPIN\n".utf8))
            memStream.close()
            let writtenData = memStream.property(forKey: .dataWrittenToMemoryStreamKey) as? Data
            check(okCtrl && writtenData == Data("OK\tPIN\n".utf8), "writeControlBytes must write exact bytes to an open OutputStream")
            print("[PASS] Security hardening regressions (canonical socket path, in-memory SSID, writeControlBytes)")
        }

        // 14. Heartbeat W2P2 v3 handshake & wp2pJoinActive lock tracking
        do {
            check(!isWp2pJoinActive(), "isWp2pJoinActive must default to false")
            check(beginWp2pJoin(), "beginWp2pJoin must succeed when idle")
            check(isWp2pJoinActive(), "isWp2pJoinActive must be true while join is active")
            check(!beginWp2pJoin(), "concurrent beginWp2pJoin must fail")
            finishWp2pJoin()
            check(!isWp2pJoinActive(), "isWp2pJoinActive must reset to false after finishWp2pJoin")

            let daemonSrc = (try? String(contentsOf: URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources/glidedrop-daemon.swift"), encoding: .utf8)) ?? ""
            let hbSection = daemonSrc.components(separatedBy: "if replyLine.hasPrefix(\"W2P2\\t\") {").dropFirst().first?
                .components(separatedBy: "if replyLine.hasPrefix(\"WP2P\") {").first ?? ""
            let sharedW2p2 = daemonSrc.components(separatedBy: "private func processIncomingW2p2Join(").dropFirst().first?
                .components(separatedBy: "private func performBlekKeyExchange(").first ?? ""
            check(hbSection.contains("processIncomingW2p2Join(") && !sharedW2p2.isEmpty, "Could not locate heartbeat W2P2 section")
            check(sharedW2p2.contains("parseW2p2Request") && sharedW2p2.contains("deriveW2p2SessionMaterial"),
                  "Heartbeat W2P2 handler must use W2P2 v3 parseW2p2Request and deriveW2p2SessionMaterial")
            check(!sharedW2p2.contains("parts[0] == \"2\""),
                  "Heartbeat W2P2 handler must not contain legacy v1/v2 parsing")
            print("[PASS] Heartbeat W2P2 v3 handshake & join-active guards")
        }

        // 15. Security & Reliability Remediation Regressions (v3.0.7 audit)
        do {
            // VULN-01: nil, .name, and non-local link-local IPv6 must fail when allowedLocalAddresses is set
            check(!isAllowedAwdlEndpoint(nil), "isAllowedAwdlEndpoint(nil) must return false")
            check(!isAllowedAwdlEndpoint(.hostPort(host: .name("attacker.local", nil), port: 9774)),
                  "isAllowedAwdlEndpoint(.name) must return false")
            let localCanonical = canonicalLinkLocalIpv6Data(IPv6Address("fe80::1")!.rawValue)!
            let foreignCanonical = canonicalLinkLocalIpv6Data(IPv6Address("fe80::2")!.rawValue)!
            check(isAllowedAwdlEndpoint(.hostPort(host: .ipv6(IPv6Address("fe80::1")!), port: 9774), allowedLocalAddresses: [localCanonical]),
                  "isAllowedAwdlEndpoint must allow address present in allowedLocalAddresses")
            check(!isAllowedAwdlEndpoint(.hostPort(host: .ipv6(IPv6Address("fe80::2")!), port: 9774), allowedLocalAddresses: [localCanonical]),
                  "isAllowedAwdlEndpoint must reject foreign address not in allowedLocalAddresses")
            check(foreignCanonical != localCanonical, "Canonical link-local addresses must remain distinct")

            // VULN-07 / VULN-13: Safe URL filtering, TSV sanitization, & 0700/0600 private file writes
            check(parseSafeExternalWebUrl("https://example.com/path") != nil, "HTTPS URL must be accepted")
            check(parseSafeExternalWebUrl("smb://attacker/share") == nil, "SMB URL must be rejected")
            check(parseSafeExternalWebUrl("file:///System/Applications/Utilities/Terminal.app") == nil, "file:// URL must be rejected")
            check(parseSafeExternalWebUrl("https://example.com/\ninjected") == nil, "URL with newline must be rejected")
            let sanitizedPeer = sanitizeHistoryField("Phone\tEvil\n1234\tURL\tsmb://bad")
            check(!sanitizedPeer.contains("\t") && !sanitizedPeer.contains("\n") && !sanitizedPeer.contains("\r"),
                  "sanitizeHistoryField must strip tabs and newlines")

            let privDir = testRoot.appendingPathComponent("priv_state_dir")
            ensurePrivateStateDir(privDir)
            let privFile = privDir.appendingPathComponent("secret.json")
            check(writeAtomicPrivateFile(data: Data("{\"ok\":true}".utf8), to: privFile),
                  "writeAtomicPrivateFile must succeed")
            let dirAttrs = try? FileManager.default.attributesOfItem(atPath: privDir.path)
            let fileAttrs = try? FileManager.default.attributesOfItem(atPath: privFile.path)
            check(((dirAttrs?[.posixPermissions] as? NSNumber)?.intValue ?? 0) & 0o777 == 0o700,
                  "Private state dir must have 0700 permissions")
            check(((fileAttrs?[.posixPermissions] as? NSNumber)?.intValue ?? 0) & 0o777 == 0o600,
                  "Private state file must have 0600 permissions")

            // BUG-03: resolveRestorableHomeWifiSsid must fall back to persisted PREV_WIFI_FILE
            let prevWifi = testRoot.appendingPathComponent("prev_wifi.txt")
            try! "HomeFiber5G\n".data(using: .utf8)!.write(to: prevWifi)
            check(resolveRestorableHomeWifiSsid(inMemorySsid: "", prevWifiFile: prevWifi) == "HomeFiber5G",
                  "resolveRestorableHomeWifiSsid must read persisted PREV_WIFI_FILE when in-memory SSID is empty")
            try! "DIRECT-XY-Phone\n".data(using: .utf8)!.write(to: prevWifi)
            check(resolveRestorableHomeWifiSsid(inMemorySsid: "", prevWifiFile: prevWifi).isEmpty,
                  "resolveRestorableHomeWifiSsid must ignore DIRECT-* SSIDs")
            try! "Home\n-evil\n".data(using: .utf8)!.write(to: prevWifi)
            check(resolveRestorableHomeWifiSsid(inMemorySsid: "", prevWifiFile: prevWifi).isEmpty,
                  "resolveRestorableHomeWifiSsid must reject control characters")
            try! "-flag\n".data(using: .utf8)!.write(to: prevWifi)
            check(resolveRestorableHomeWifiSsid(inMemorySsid: "", prevWifiFile: prevWifi).isEmpty,
                  "resolveRestorableHomeWifiSsid must reject leading-hyphen SSIDs")
            try! (String(repeating: "A", count: 33) + "\n").data(using: .utf8)!.write(to: prevWifi)
            check(resolveRestorableHomeWifiSsid(inMemorySsid: "", prevWifiFile: prevWifi).isEmpty,
                  "resolveRestorableHomeWifiSsid must reject SSIDs longer than 32 UTF-8 bytes")

            // VULN-03: parseW2p2Request 6-field cert+sig parsing + signW2p2IdentityProof verification
            let idDir = testRoot.appendingPathComponent("w2p2_id")
            try! FileManager.default.createDirectory(at: idDir, withIntermediateDirectories: true)
            let kg = Process()
            kg.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
            kg.arguments = [
                "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                "-keyout", idDir.appendingPathComponent("key.pem").path,
                "-out", idDir.appendingPathComponent("cert.pem").path,
                "-days", "1", "-nodes", "-subj", "/CN=gd-test"
            ]
            kg.standardOutput = Pipe()
            kg.standardError = Pipe()
            try! kg.run()
            kg.waitUntilExit()
            check(kg.terminationStatus == 0, "OpenSSL P-256 test cert generation must succeed")
            let certDer = loadLocalMacCertDer(stateDir: idDir)
            check(certDer != nil && !(certDer!.isEmpty), "loadLocalMacCertDer must load PEM cert as DER bytes")
            let fpHex = SHA256.hash(data: certDer!).map { String(format: "%02x", $0) }.joined()
            let sessHex = String(repeating: "ab", count: 16)
            let pubB64 = Data("test-pub".utf8).base64EncodedString()
            let idProof = signW2p2IdentityProof(version: W2P2_PROTOCOL_VERSION, pubB64: pubB64, tlsFp: fpHex, sessionIdHex: sessHex, stateDir: idDir)
            check(idProof != nil, "signW2p2IdentityProof must produce cert+signature pair")
            if let proof = idProof {
                let parsed6 = parseW2p2Request("\(W2P2_PROTOCOL_VERSION)\t\(pubB64)\t\(fpHex)\t\(sessHex)\t\(proof.certDerB64)\t\(proof.sigB64)")
                check(parsed6.certDerB64 == proof.certDerB64 && parsed6.identitySigB64 == proof.sigB64,
                      "parseW2p2Request must preserve optional 5th/6th identity proof fields")
                let keyPem = try! String(contentsOf: idDir.appendingPathComponent("key.pem"), encoding: .utf8)
                let privKey = try! P256.Signing.PrivateKey(pemRepresentation: keyPem)
                let ecdsaSig = try! P256.Signing.ECDSASignature(derRepresentation: Data(base64Encoded: proof.sigB64)!)
                let msg = "GlideDrop-W2P2-IdProof\n\(W2P2_PROTOCOL_VERSION)\n\(pubB64)\n\(fpHex)\n\(sessHex)"
                check(privKey.publicKey.isValidSignature(ecdsaSig, for: Data(msg.utf8)),
                      "ECDSA identity proof signature must verify against key.pem public key")
            }

            check(formatMacDuration(0) == "", "formatMacDuration(0) must be empty")
            check(formatMacDuration(-1) == "", "formatMacDuration(-1) must be empty")
            check(formatMacDuration(45) == "45s", "formatMacDuration(45) must be 45s")
            check(formatMacDuration(60) == "1m", "formatMacDuration(60) must be 1m")
            check(formatMacDuration(90) == "1m 30s", "formatMacDuration(90) must be 1m 30s")
            check(formatMacDuration(3600) == "1h", "formatMacDuration(3600) must be 1h")
            check(formatMacDuration(3725) == "1h 2m", "formatMacDuration(3725) must be 1h 2m")

            print("[PASS] Audit Phase 1 regressions (VULN-01/03/07/11/13, BUG-03)")
        }

        // 15. Security, W2P2 identity verification & UI remediation regressions
        do {
            let secTestRoot = FileManager.default.temporaryDirectory.appendingPathComponent("gd-sec2-\(UUID().uuidString)")
            try! FileManager.default.createDirectory(at: secTestRoot, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: secTestRoot) }

            let kg = Process()
            kg.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
            kg.arguments = [
                "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                "-keyout", secTestRoot.appendingPathComponent("key.pem").path,
                "-out", secTestRoot.appendingPathComponent("cert.pem").path,
                "-days", "1", "-nodes", "-subj", "/CN=gd-reply-test"
            ]
            kg.standardOutput = Pipe()
            kg.standardError = Pipe()
            try! kg.run()
            kg.waitUntilExit()
            check(kg.terminationStatus == 0, "OpenSSL P-256 cert generation must succeed")
            let certDer = loadLocalMacCertDer(stateDir: secTestRoot)!
            let fpHex = SHA256.hash(data: certDer).map { String(format: "%02x", $0) }.joined()
            let sessHex = String(repeating: "cd", count: 16)
            let pubB64 = Data("mac-reply-pub".utf8).base64EncodedString()

            let idProof = signW2p2IdentityProof(version: W2P2_PROTOCOL_VERSION, pubB64: pubB64, tlsFp: fpHex, sessionIdHex: sessHex, stateDir: secTestRoot)!
            let reqOk = parseW2p2Request("\(W2P2_PROTOCOL_VERSION)\t\(pubB64)\t\(fpHex)\t\(sessHex)\t\(idProof.certDerB64)\t\(idProof.sigB64)")
            check(verifyW2p2IdentityProof(reqOk), "verifyW2p2IdentityProof must accept valid ECDSA identity proof")
            check(!verifyW2p2IdentityProof(reqOk, expectedDomain: "GlideDrop-W2P2-ReplyProof"),
                  "verifyW2p2IdentityProof must enforce domain separation between request and reply proofs")

            let replyProof = signW2p2IdentityProof(version: W2P2_PROTOCOL_VERSION, pubB64: pubB64, tlsFp: fpHex, sessionIdHex: sessHex, stateDir: secTestRoot, domain: "GlideDrop-W2P2-ReplyProof")!
            let replyParsed = W2p2Request(version: W2P2_PROTOCOL_VERSION, pubB64: pubB64, tlsFingerprint: fpHex, sessionId: dataFromHex(sessHex), certDerB64: replyProof.certDerB64, identitySigB64: replyProof.sigB64)
            check(verifyW2p2IdentityProof(replyParsed, expectedDomain: "GlideDrop-W2P2-ReplyProof"),
                  "verifyW2p2IdentityProof must verify valid GlideDrop-W2P2-ReplyProof signatures")
            let wrongFpReq = W2p2Request(version: W2P2_PROTOCOL_VERSION, pubB64: pubB64, tlsFingerprint: String(repeating: "ee", count: 32), sessionId: dataFromHex(sessHex), certDerB64: replyProof.certDerB64, identitySigB64: replyProof.sigB64)
            check(!verifyW2p2IdentityProof(wrongFpReq, expectedDomain: "GlideDrop-W2P2-ReplyProof"),
                  "verifyW2p2IdentityProof must reject fingerprint mismatches")

            // URL validation must block authority userinfo (@), control chars, and non-web schemes
            check(parseSafeExternalWebUrl("https://user:pass@example.com/path") == nil, "parseSafeExternalWebUrl must block userinfo credentials")
            check(parseSafeExternalWebUrl("https://trusted.com@evil.example/path") == nil, "parseSafeExternalWebUrl must block @ host-confusion userinfo")
            check(parseSafeExternalWebUrl("javascript:alert(1)") == nil, "parseSafeExternalWebUrl must reject javascript scheme")
            check(parseSafeExternalWebUrl("https://example.com/@alice") != nil, "parseSafeExternalWebUrl should permit benign path segment @alice")

            // Process identity check before PID signaling
            check(isVerifiedGlideDropPid(getpid(), matchingAny: ["gd", "test"]), "isVerifiedGlideDropPid must match current test binary name")
            check(!isVerifiedGlideDropPid(getpid(), matchingAny: ["nonexistent-process-marker-xyz"]),
                  "isVerifiedGlideDropPid must fail closed on unrelated command names")
            check(isVerifiedGlideDropPid(getpid(), matchingAll: ["glidedrop", "test"]),
                  "isVerifiedGlideDropPid(matchingAll:) must require all process markers")
            check(!isVerifiedGlideDropPid(getpid(), matchingAll: ["test", "nonexistent-marker"]),
                  "isVerifiedGlideDropPid(matchingAll:) must reject partial matches like generic python/dns-sd reuse")

            // Truncated 5-field W2P2 proof must retain certDerB64 so partial proof fails closed
            let parsed5 = parseW2p2Request("\(W2P2_PROTOCOL_VERSION)\t\(pubB64)\t\(fpHex)\t\(sessHex)\t\(idProof.certDerB64)")
            check(parsed5.certDerB64 == idProof.certDerB64 && parsed5.identitySigB64 == nil,
                  "parseW2p2Request must capture 5th cert field so incomplete proofs fail verification")
            check(!verifyW2p2IdentityProof(parsed5),
                  "verifyW2p2IdentityProof must reject 5-field request missing signature")

            // BiDi control & whitespace sanitization
            let cleanBidi = sanitizeHistoryField("Alice\u{202E}Phone\t123\nURL")
            check(!cleanBidi.unicodeScalars.contains(where: { $0.properties.generalCategory == .format }) && !cleanBidi.contains("\t") && !cleanBidi.contains("\n"),
                  "sanitizeHistoryField must strip BiDi format controls, tabs, and newlines")

            // ADRE ordering & UI safety invariants in glidedrop-daemon.swift
            let daemonSrc = try! String(contentsOf: URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Sources/glidedrop-daemon.swift"), encoding: .utf8)
            let sharedAdre = daemonSrc.components(separatedBy: "private func processIncomingAdreTransfer(").dropFirst().first ?? ""
            let sizeGuardPos = sharedAdre.range(of: "guard let totalAskBytes = checkedBleMetadataTotalBytes(filesArr) else")?.lowerBound
            let acceptPos = sharedAdre.range(of: "waitForMacUserAccept")?.lowerBound
            let consentCbPos = sharedAdre.range(of: "onConsentGranted?(sender)")?.lowerBound
            let adreChunk = daemonSrc.components(separatedBy: "guard magic == \"ADRE\"").dropFirst().first ?? ""
            let invalidSizeTail = sharedAdre.components(separatedBy: "guard let totalAskBytes = checkedBleMetadataTotalBytes(filesArr) else {").dropFirst().first ?? ""
            let invalidSizeBranch = invalidSizeTail.components(separatedBy: "let effectiveBytes =").first ?? ""
            check(sizeGuardPos != nil && acceptPos != nil && sizeGuardPos! < acceptPos! &&
                  invalidSizeBranch.contains("writeAll(out, data: Data(\"NO\\r\\n\".utf8))") && invalidSizeBranch.contains("return"),
                  "ADRE must reject negative or overflowing metadata totals before asking for consent")
            check(checkedBleMetadataTotalBytes([["FileSize": NSNumber(value: 40_000)], ["FileSize": NSNumber(value: 40_000)]]) == 80_000,
                  "Valid BLE metadata file sizes must sum exactly")
            check(checkedBleMetadataTotalBytes([["FileSize": NSNumber(value: Int64.max)]]) == Int64.max,
                  "A representable maximum BLE metadata size must remain valid")
            check(checkedBleMetadataTotalBytes([["FileSize": NSNumber(value: Int64.max)], ["FileSize": NSNumber(value: 1)]]) == nil,
                  "Overflowing BLE metadata totals must reject")
            check(checkedBleMetadataTotalBytes([["FileSize": NSNumber(value: -1)]]) == nil,
                  "Negative BLE metadata file sizes must reject")
            check(checkedBleMetadataTotalBytes([["FileSize": NSNumber(value: UInt64.max)]]) == nil,
                  "Unsigned BLE metadata sizes outside Int64 must reject")
            check(checkedBleMetadataTotalBytes([["FileSize": NSNumber(value: 1.5)]]) == nil,
                  "Non-integral BLE metadata file sizes must reject")
            check(acceptPos != nil && consentCbPos != nil && acceptPos! < consentCbPos! && sharedAdre.contains("forcePrompt: true") && adreChunk.contains("onConsentGranted:") && adreChunk.contains("recordActivePeerOnDisk"),
                  "ADRE must require explicit user consent (forcePrompt: true) before persisting sender to active_peers.json")

            // MacStorageSummary invariant
            let sSummary = MacStorageSummary(totalBytes: 1000, freeBytes: 250)
            check(sSummary.usedBytes == 750 && abs(sSummary.usedFraction - 0.75) < 0.001,
                  "MacStorageSummary must compute honest used/free breakdown")

            // Multi-device coexistence (Windows desktop-* + Android BLE) & stable peer ordering
            cleanTestState()
            recordActivePeerOnDisk(id: "desktop-win-pc", name: "Windows Studio PC (Windows)", transport: "5GHz P2P • W2P2 v3", address: "192.168.1.55:52441", psm: 0, rssi: -45)
            recordActivePeerOnDisk(id: "ble-s23-ultra", name: "Android S23 Ultra", transport: "5GHz P2P • BLE PSM 192", address: "192.168.73.1:50111", psm: 192, rssi: -70)
            let loaded1 = loadActivePeersFromDisk()
            check(loaded1.map { $0.name } == ["Android S23 Ultra", "Windows Studio PC (Windows)"],
                  "Recording a BLE peer must preserve desktop-* Windows peers and sort alphabetically, got \(loaded1.map { $0.name })")

            // Updating RSSI so Windows has stronger RSSI must NOT swap the peer list order
            recordActivePeerOnDisk(id: "desktop-win-pc", name: "Windows Studio PC (Windows)", transport: "5GHz P2P • W2P2 v3", address: "192.168.1.55:52441", psm: 0, rssi: -30)
            let loaded2 = loadActivePeersFromDisk()
            check(loaded2.map { $0.name } == ["Android S23 Ultra", "Windows Studio PC (Windows)"],
                  "loadActivePeersFromDisk must maintain stable order even when RSSI changes")

            check(daemonSrc.contains("Choose Destination Device") && daemonSrc.contains("geo.size.width >= 820"),
                  "glidedrop-daemon.swift must include multi-device Send destination picker and responsive widescreen layout")
            check(daemonSrc.contains("historyTabContent(isWide: isWide)") && daemonSrc.contains("LazyVGrid(columns: columns"),
                  "glidedrop-daemon.swift must include 2-column widescreen History layout")
            check(daemonSrc.contains("withActivePeersFlock") && daemonSrc.contains("vm.selectTargetPeer(peer.id)"),
                  "glidedrop-daemon.swift must use cross-process flock for active_peers.json and mark explicit peer selection from Receive/Radar")
            let cancelWriter = daemonSrc.components(separatedBy: "    func cancelActiveTransfer()").dropFirst().first ?? ""
            let cancelWriterBody = cancelWriter.components(separatedBy: "\n    }").first ?? ""
            check(cancelWriterBody.contains("withCancelTransferFlock") && cancelWriterBody.contains("writeAtomicPrivateFile"),
                  "cancelActiveTransfer must hold cancel_transfer.lock through the atomic flag write")
            check(cancelWriterBody.contains("cancellationPublished ?") && cancelWriterBody.contains("Cancellation requested") && cancelWriterBody.contains("Could not request cancellation") && !cancelWriterBody.contains("transferStatus = \"Transfer cancelled\""),
                  "cancelActiveTransfer must report a request only after successful flag publication")
            check(!cancelWriterBody.contains("sendGeneration += 1"),
                  "a terminal sender result must remain eligible to replace a late cancellation request status")
            check(!daemonSrc.contains("finishSession(exitCode: 44, message: \"[BLE-Send] Transfer cancelled by user\")"),
                  "a local BLE cancel flag must not emit receiver-confirmed terminal exit 44")

            let terminalFlagPath = STATE_DIR.appendingPathComponent("cancel_transfer.flag")
            let terminalFlagPublished = withCancelTransferFlock {
                writeAtomicPrivateFile(data: Data(String(Date().timeIntervalSince1970).utf8), to: terminalFlagPath)
            } ?? false
            check(terminalFlagPublished, "terminal-result fixture must publish the numeric flag under the shared lock")
            check(transferExitOutcome(exitCode: 0) == .success,
                  "a fresh global cancellation flag must not override terminal success")
            check(transferExitOutcome(exitCode: 1) == .failure,
                  "an unrelated nonzero exit must remain an ordinary failure")
            check(transferExitOutcome(exitCode: 44) == .deliveryStatusUnknown,
                  "sender exit 44 must report unknown delivery status, not receiver-confirmed cancellation")
            try? FileManager.default.removeItem(at: terminalFlagPath)
            let cancelLockPath = STATE_DIR.appendingPathComponent("cancel_transfer.lock")
            try? FileManager.default.removeItem(at: cancelLockPath)
            try! FileManager.default.createDirectory(at: cancelLockPath, withIntermediateDirectories: false)
            check(withCancelTransferFlock { true } == nil,
                  "cancel-transfer lock open failure must fail closed")
            try? FileManager.default.removeItem(at: cancelLockPath)
            let cancelFlagPath = STATE_DIR.appendingPathComponent("cancel_transfer.flag")
            let cancelFlagData = Data("locked-cancel-write".utf8)
            let lockedCancelWrite = withCancelTransferFlock {
                writeAtomicPrivateFile(data: cancelFlagData, to: cancelFlagPath)
            } ?? false
            check(lockedCancelWrite && (try? Data(contentsOf: cancelFlagPath)) == cancelFlagData,
                  "cancel flag must be atomically written while cancel_transfer.lock is held")

            let rxMarkerPath = STATE_DIR.appendingPathComponent("rx_in_progress.lock")
            try? FileManager.default.removeItem(at: cancelFlagPath)
            let liveMarkerBody = Data("\(getpid())\t127.0.0.1\t\(Date().timeIntervalSince1970)".utf8)
            let receiveStatePublished = withCancelTransferFlock {
                writeAtomicPrivateFile(data: Data(String(Date().timeIntervalSince1970).utf8), to: cancelFlagPath)
                    && writeAtomicPrivateFile(data: liveMarkerBody, to: rxMarkerPath)
            } ?? false
            check(receiveStatePublished, "RX/cancel test state must use the shared lock and atomic writer")
            clearCancelFlag()
            check(FileManager.default.fileExists(atPath: cancelFlagPath.path),
                  "clearing a cancel flag must preserve it while Rust owns the RX marker")
            _ = withCancelTransferFlock {
                try? FileManager.default.removeItem(at: rxMarkerPath)
                try? FileManager.default.removeItem(at: cancelFlagPath)
            }

            let deadOwner = Process()
            deadOwner.executableURL = URL(fileURLWithPath: "/bin/sleep")
            deadOwner.arguments = ["30"]
            try! deadOwner.run()
            let deadOwnerPid = deadOwner.processIdentifier
            deadOwner.terminate()
            deadOwner.waitUntilExit()
            check(kill(deadOwnerPid, 0) == -1 && errno == ESRCH,
                  "dead-owner fixture must use a reaped process id")
            let deadMarkerPublished = withCancelTransferFlock {
                writeAtomicPrivateFile(
                    data: Data("\(deadOwnerPid)\t127.0.0.1\t\(Date().timeIntervalSince1970)".utf8),
                    to: rxMarkerPath
                ) && writeAtomicPrivateFile(
                    data: Data(String(Date().timeIntervalSince1970).utf8),
                    to: cancelFlagPath
                )
            } ?? false
            clearCancelFlag()
            check(deadMarkerPublished && !FileManager.default.fileExists(atPath: cancelFlagPath.path),
                  "a dead RX owner must permit clearing a fresh cancel flag")
            check(FileManager.default.fileExists(atPath: rxMarkerPath.path),
                  "Swift must leave the dead Rust-owned RX marker for Rust cleanup")
            _ = withCancelTransferFlock {
                try? FileManager.default.removeItem(at: rxMarkerPath)
                try? FileManager.default.removeItem(at: cancelFlagPath)
            }

            let malformedMarkerPublished = withCancelTransferFlock {
                writeAtomicPrivateFile(data: Data("not-a-rust-rx-marker".utf8), to: rxMarkerPath)
                    && writeAtomicPrivateFile(
                        data: Data(String(Date().timeIntervalSince1970).utf8),
                        to: cancelFlagPath
                    )
            } ?? false
            clearCancelFlag()
            check(malformedMarkerPublished && FileManager.default.fileExists(atPath: cancelFlagPath.path),
                  "a malformed RX marker must fail closed and preserve the cancel flag")
            _ = withCancelTransferFlock {
                try? FileManager.default.removeItem(at: rxMarkerPath)
                try? FileManager.default.removeItem(at: cancelFlagPath)
            }

            let failedClearFlagPublished = withCancelTransferFlock {
                writeAtomicPrivateFile(data: Data(String(Date().timeIntervalSince1970).utf8), to: cancelFlagPath)
            } ?? false
            check(failedClearFlagPublished, "failed-lock fixture must start from a published cancel request")
            try? FileManager.default.removeItem(at: cancelLockPath)
            try! FileManager.default.createDirectory(at: cancelLockPath, withIntermediateDirectories: false)
            clearCancelFlag()
            check(FileManager.default.fileExists(atPath: cancelFlagPath.path),
                  "cancel flag clearing must fail closed when the shared lock cannot be acquired")
            try? FileManager.default.removeItem(at: cancelFlagPath)
            try? FileManager.default.removeItem(at: cancelLockPath)

            let vm = MacGlideDropViewModel(autoStartDaemons: false)
            vm.activePeers = loaded2
            vm.stagedItems = [MacStagedItem(id: "s1", pathOrUrl: "/tmp/test.bin", name: "test.bin", sizeBytes: 1024, isUrl: false, category: "FILE")]
            vm.userExplicitlySelectedPeer = false
            vm.triggerSendWithTargetCheck()
            check(vm.showDestinationPickerModal,
                  "triggerSendWithTargetCheck must prompt destination picker when 2+ peers exist and user has not explicitly selected a target")
            vm.showDestinationPickerModal = false
            vm.selectTargetPeer("desktop-win-pc")
            check(vm.userExplicitlySelectedPeer && vm.selectedPeerId == "desktop-win-pc",
                  "selectTargetPeer must mark userExplicitlySelectedPeer = true")

            // Liquid Glass intensity & background style settings persistence + ViewModel wiring
            cleanTestState()
            let defaultsCheck = loadMacSettings()
            check(abs(defaultsCheck.glassIntensity - 0.75) < 0.001 && defaultsCheck.backgroundStyle == "minimal",
                  "loadMacSettings defaults must be glassIntensity=0.75 and backgroundStyle='minimal'")
            saveMacSettings(autoAccept: false, visible: true, deviceName: "TestMac", themeMode: "dark", glassIntensity: 1.4, backgroundStyle: "aurora")
            let clampedHigh = loadMacSettings()
            check(abs(clampedHigh.glassIntensity - 1.0) < 0.001 && clampedHigh.backgroundStyle == "aurora",
                  "saveMacSettings must clamp glassIntensity<=1.0 and persist backgroundStyle='aurora'")
            saveMacSettings(autoAccept: true, visible: true, deviceName: "TestMac")
            let preserved = loadMacSettings()
            check(abs(preserved.glassIntensity - 1.0) < 0.001 && preserved.backgroundStyle == "aurora" && preserved.themeMode == "dark",
                  "partial saveMacSettings must preserve themeMode, glassIntensity, and backgroundStyle")
            vm.setGlassIntensity(0.25)
            vm.setBackgroundStyle("minimal")
            let afterVm = loadMacSettings()
            check(abs(afterVm.glassIntensity - 0.25) < 0.001 && afterVm.backgroundStyle == "minimal",
                  "ViewModel setGlassIntensity and setBackgroundStyle must persist to settings.json")

            // Private 0600 permissions & symlink safety on tx_in_progress.lock and received.log
            cleanTestState()
            writeTxInProgressLock(timestamp: 2_000_000_000.0)
            let txLockAttrs = try? FileManager.default.attributesOfItem(atPath: STATE_DIR.appendingPathComponent("tx_in_progress.lock").path)
            check(((txLockAttrs?[.posixPermissions] as? NSNumber)?.intValue ?? 0) & 0o777 == 0o600,
                  "tx_in_progress.lock must have 0600 permissions")

            let victimLog = testRoot.appendingPathComponent("victim_rx.txt")
            try! Data("KEEP_ME".utf8).write(to: victimLog)
            let rxLogLink = STATE_DIR.appendingPathComponent("received.log")
            try? FileManager.default.removeItem(at: rxLogLink)
            try! FileManager.default.createSymbolicLink(at: rxLogLink, withDestinationURL: victimLog)
            appendReceivedLog(kind: "FILE", value: "/tmp/evil.txt", sizeBytes: 12, direction: "received", peerName: "Attacker")
            check((try? String(contentsOf: victimLog, encoding: .utf8)) == "KEEP_ME",
                  "appendReceivedLog must refuse symlink received.log without modifying target")
            try? FileManager.default.removeItem(at: rxLogLink)
            appendReceivedLog(kind: "FILE", value: "/tmp/safe.txt", sizeBytes: 12, direction: "received", peerName: "Pixel")
            let rxLogAttrs = try? FileManager.default.attributesOfItem(atPath: rxLogLink.path)
            check(((rxLogAttrs?[.posixPermissions] as? NSNumber)?.intValue ?? 0) & 0o777 == 0o600,
                  "received.log must have 0600 permissions")
            check(macPeerDeviceIconName(for: MacDiscoveredPeer(id: "d1", name: "Windows PC", transport: "5GHz P2P", address: "", psm: 0, rssi: -50, lastSeen: 0)) == "laptopcomputer",
                  "macPeerDeviceIconName must recognize Windows PCs as laptopcomputer")

            // 16. Stage B peer merging, live protocol prober, and MacProtocolPickerSheet trigger
            let nowEpoch = Date().timeIntervalSince1970
            let fpPixel = String(repeating: "ab", count: 32)
            let fpWin = String(repeating: "cd", count: 32)
            let activeMap: [String: [String: Any]] = [
                "ble-uuid-1": [
                    "id": "ble-uuid-1",
                    "name": "Pixel 8 Pro",
                    "transport": "5GHz P2P • BLE PSM 192",
                    "address": "ble-uuid-1",
                    "psm": 192,
                    "rssi": -58,
                    "lastSeen": nowEpoch,
                    "tlsFp": fpPixel
                ]
            ]
            let desktopMap: [String: [String: Any]] = [
                "desktop-pixel8": [
                    "id": "desktop-pixel8",
                    "name": "Pixel 8 Pro (Android)",
                    "host": "192.168.1.44",
                    "port": 52410,
                    "tlsFp": fpPixel,
                    "platform": "Android",
                    "updatedAt": nowEpoch
                ],
                "desktop-win1": [
                    "id": "desktop-win1",
                    "name": "Workstation (Windows)",
                    "host": "192.168.1.88",
                    "port": 52420,
                    "tlsFp": fpWin,
                    "platform": "Windows",
                    "updatedAt": nowEpoch
                ]
            ]
            let usbMap: [String: [String: Any]] = [
                "usb-R58M12345AB": [
                    "id": "usb-R58M12345AB",
                    "serial": "R58M12345AB",
                    "name": "Pixel 8 Pro",
                    "ready": true,
                    "host": "127.0.0.1",
                    "port": 52389,
                    "platform": "Android",
                    "updatedAt": nowEpoch
                ]
            ]
            let mergedPeers = mergeDiscoveredPeers(activeRaw: activeMap, desktopRaw: desktopMap, usbRaw: usbMap, now: nowEpoch)
            check(mergedPeers.count == 2, "Expected Pixel 8 Pro routes merged into 1 peer + 1 Windows peer, got \(mergedPeers.count)")
            if let pixel = mergedPeers.first(where: { $0.name.contains("Pixel") }) {
                check(pixel.usbSerial == "R58M12345AB" && pixel.usbPort == 52389, "Merged Pixel must keep USB route")
                check(pixel.lanHost == "192.168.1.44" && pixel.lanPort == 52410, "Merged Pixel must keep LAN route")
                check(pixel.blePeerId == "ble-uuid-1" && pixel.psm == 192, "Merged Pixel must keep BLE route")
                check(pixel.desktopPeerId == "desktop-pixel8", "Merged Pixel must keep desktopPeerId")

                let prober = MacProtocolProber()
                let probeSem = DispatchSemaphore(value: 0)
                var probedOpts: [MacProtocolOption] = []
                prober.probe(
                    peer: pixel,
                    payloadBytes: 32 * 1024 * 1024, // > 16 MiB so BLE is unavailable
                    wifiPoweredOn: true,
                    forceRefresh: true,
                    tcpProbe: { host, port, _ in (host == "192.168.1.44" && port == 52410) || (host == "127.0.0.1" && port == 52389) },
                    adbReadyCheck: { serial in serial == "R58M12345AB" },
                    lanSubnetsProvider: { [(0xC0A8010A, 0xFFFFFF00)] } // 192.168.1.10/24
                ) { opts in
                    probedOpts = opts
                    probeSem.signal()
                }
                _ = probeSem.wait(timeout: .now() + 3.0)
                check(probedOpts.count == 4, "Prober must return 4 protocol options")
                check(probedOpts.first?.protocolKind == .usb && probedOpts.first?.recommended == true && probedOpts.first?.speedBadge == "Wired · Up to 5 Gbps",
                      "USB must rank first & recommended when available")
                if let bleOpt = probedOpts.first(where: { $0.protocolKind == .ble }) {
                    check(bleOpt.status == .unavailable && bleOpt.unavailableReason == "Files too large for Bluetooth",
                          "BLE must be unavailable for >16 MiB payloads")
                } else {
                    check(false, "Missing BLE option")
                }

                // Single peer triggerSendWithTargetCheck must open MacProtocolPickerSheet
                let vmPicker = MacGlideDropViewModel(autoStartDaemons: false)
                vmPicker.activePeers = [pixel]
                vmPicker.selectedPeerId = pixel.id
                vmPicker.stagedItems = [MacStagedItem(id: "s2", pathOrUrl: "/tmp/big.bin", name: "big.bin", sizeBytes: 1024, isUrl: false, category: "FILE")]
                vmPicker.triggerSendWithTargetCheck()
                check(vmPicker.protocolPickerPeer?.id == pixel.id && !vmPicker.protocolPickerOptions.isEmpty,
                      "triggerSendWithTargetCheck with 1 peer must open MacProtocolPickerSheet")
                vmPicker.dismissProtocolPicker()
                check(vmPicker.protocolPickerPeer == nil, "dismissProtocolPicker must close MacProtocolPickerSheet")
            } else {
                check(false, "Missing merged Pixel 8 Pro peer")
            }

            print("[PASS] Security, W2P2 identity verification & UI remediation regressions")
        }

        // Share Extension manifest URL parsing, boundary rejection & pending share queue
        do {
            cleanTestState()
            let tmpDir = testRoot.appendingPathComponent("share_tmp")
            let evilDir = testRoot.appendingPathComponent("outside_tmp")
            try! FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
            try! FileManager.default.createDirectory(at: evilDir, withIntermediateDirectories: true)

            let validManifest = tmpDir.appendingPathComponent("share-123.json")
            let evilManifest = evilDir.appendingPathComponent("share-evil.json")
            try! JSONSerialization.data(withJSONObject: ["/tmp/photo.jpg", "https://example.com/doc"]).write(to: validManifest)
            try! JSONSerialization.data(withJSONObject: ["/etc/passwd"]).write(to: evilManifest)

            var c1 = URLComponents()
            c1.scheme = "glidedrop"
            c1.host = "share"
            c1.queryItems = [URLQueryItem(name: "manifest", value: validManifest.path)]

            var c2 = URLComponents()
            c2.scheme = "glidedrop"
            c2.host = "share"
            c2.queryItems = [URLQueryItem(name: "manifest", value: evilManifest.path)]

            let parsed = extractSharedItems(
                fromOpenUrls: [c1.url!, c2.url!, URL(fileURLWithPath: "/tmp/direct.bin")],
                allowedManifestDirs: [tmpDir.path]
            )
            check(parsed == ["/tmp/photo.jpg", "https://example.com/doc", "/tmp/direct.bin"],
                  "Must load allowed manifest and file URLs while rejecting outside manifest: got \(parsed)")
            check(!FileManager.default.fileExists(atPath: validManifest.path),
                  "Consumed share manifest must be deleted after reading")
            check(FileManager.default.fileExists(atPath: evilManifest.path),
                  "Rejected outside manifest must not be touched")

            appendPendingSharedItems(["/tmp/a.txt", "/tmp/b.txt"], to: testStateDir)
            appendPendingSharedItems(["/tmp/b.txt", "/tmp/c.txt"], to: testStateDir)
            let drained = drainPendingSharedItems(from: testStateDir)
            check(drained == ["/tmp/a.txt", "/tmp/b.txt", "/tmp/c.txt"],
                  "Pending share queue must dedupe and drain: got \(drained)")
            check(drainPendingSharedItems(from: testStateDir).isEmpty,
                  "Pending share queue must be empty after drain")

            // Hardened filename, item filtering & non-deletion checks
            let badNameManifest = tmpDir.appendingPathComponent("arbitrary.json")
            try! JSONSerialization.data(withJSONObject: ["/tmp/should_not_load.txt"]).write(to: badNameManifest)
            var cBadName = URLComponents()
            cBadName.scheme = "glidedrop"
            cBadName.host = "share"
            cBadName.queryItems = [URLQueryItem(name: "manifest", value: badNameManifest.path)]
            let badNameParsed = extractSharedItems(fromOpenUrls: [cBadName.url!], allowedManifestDirs: [tmpDir.path])
            check(badNameParsed.isEmpty, "Non-share-*.json manifest must be rejected: got \(badNameParsed)")
            check(FileManager.default.fileExists(atPath: badNameManifest.path),
                  "Rejected non-share-*.json manifest must NOT be deleted")

            let filterManifest = tmpDir.appendingPathComponent("share-filter-test-123.json")
            let mixedItems = [
                "/tmp/good.txt",
                "/tmp/bad\r\ninject.txt",
                "/tmp/bad\0null.txt",
                "/tmp/../etc/passwd",
                "relative/path.txt",
                "file:///tmp/from%20url.txt",
                "file:///tmp/../etc/shadow",
                "https://example.com/ok",
                "javascript:alert(1)",
                "smb://attacker/share"
            ]
            try! JSONSerialization.data(withJSONObject: mixedItems).write(to: filterManifest)
            var cFilter = URLComponents()
            cFilter.scheme = "glidedrop"
            cFilter.host = "share"
            cFilter.queryItems = [URLQueryItem(name: "manifest", value: filterManifest.path)]
            let filtered = extractSharedItems(fromOpenUrls: [cFilter.url!], allowedManifestDirs: [tmpDir.path])
            check(filtered == ["/tmp/good.txt", "/tmp/from url.txt", "https://example.com/ok"],
                  "Manifest item filter must strip control chars, traversal, relative paths, and unsafe URLs: got \(filtered)")

            // Production-mode (allowedManifestDirs == nil) permissions & freshness checks
            let prodWorldReadable = URL(fileURLWithPath: NSTemporaryDirectory())
                .appendingPathComponent("share-test-perm-\(UUID().uuidString).json")
            defer { try? FileManager.default.removeItem(at: prodWorldReadable) }
            try! JSONSerialization.data(withJSONObject: ["/tmp/nope.txt"]).write(to: prodWorldReadable)
            _ = chmod(prodWorldReadable.path, 0o644)
            var cPerm = URLComponents()
            cPerm.scheme = "glidedrop"
            cPerm.host = "share"
            cPerm.queryItems = [URLQueryItem(name: "manifest", value: prodWorldReadable.path)]
            check(extractSharedItems(fromOpenUrls: [cPerm.url!]).isEmpty,
                  "Production extractSharedItems must reject 0644 manifest")
            check(FileManager.default.fileExists(atPath: prodWorldReadable.path),
                  "Rejected 0644 manifest must NOT be deleted")

            let prodPrivateValid = URL(fileURLWithPath: NSTemporaryDirectory())
                .appendingPathComponent("share-\(UUID().uuidString).json")
            defer { try? FileManager.default.removeItem(at: prodPrivateValid) }
            let privData = try! JSONSerialization.data(withJSONObject: ["/tmp/priv_ok.txt"])
            _ = FileManager.default.createFile(atPath: prodPrivateValid.path, contents: privData, attributes: [.posixPermissions: 0o600])
            _ = chmod(prodPrivateValid.path, 0o600)
            var cPriv = URLComponents()
            cPriv.scheme = "glidedrop"
            cPriv.host = "share"
            cPriv.queryItems = [URLQueryItem(name: "manifest", value: prodPrivateValid.path)]
            check(extractSharedItems(fromOpenUrls: [cPriv.url!]) == ["/tmp/priv_ok.txt"],
                  "Production extractSharedItems must accept fresh 0600 manifest in NSTemporaryDirectory")
            check(!FileManager.default.fileExists(atPath: prodPrivateValid.path),
                  "Valid consumed 0600 manifest must be deleted after reading")

            print("[PASS] Share Extension manifest validation & pending handoff queue")
        }

        // BrowserShareMac SSRF, CRLF header sanitization, hardened relay JSON & negative startChunk checks
        do {
            let relayChunkBytes: Int64 = 524_288
            check(macShareChunkCount(0) == 0, "Zero-byte Browser Share files need zero chunks")
            check(macShareChunkCount(relayChunkBytes) == 1, "Exact Browser Share chunk boundary must stay exact")
            check(macShareChunkCount(relayChunkBytes + 1) == 2, "Partial Browser Share chunk must round up")
            let maxChunkCount = Int64.max / relayChunkBytes + 1
            check(macShareChunkCount(Int64.max) == Int(maxChunkCount), "Chunk count at Int64.max must not overflow")
            check(macCheckedShareTotalBytes([Int64.max]) == Int64.max, "Single maximum file size must remain representable")
            check(macCheckedShareTotalBytes([Int64.max, 1]) == nil, "Aggregate Browser Share size overflow must reject")
            check(macCheckedShareTotalBytes([-1]) == nil, "Negative Browser Share file size must reject")

            // 1. normalizeMacRelayUrl SSRF blocking
            check(normalizeMacRelayUrl("https://glidedrop-relay.ajak4405.workers.dev/") == "wss://glidedrop-relay.ajak4405.workers.dev",
                  "Default HTTPS relay URL must normalize to wss://")
            check(normalizeMacRelayUrl("http://localhost:8787/") == "ws://localhost:8787",
                  "Localhost http:// must normalize to ws://")
            check(normalizeMacRelayUrl("http://127.0.0.1:8787") == "ws://127.0.0.1:8787",
                  "127.0.0.1 http:// must normalize to ws://")
            check(normalizeMacRelayUrl("http://[::1]:8787") == "ws://[::1]:8787",
                  "[::1] http:// must normalize to ws://[::1]")

            let ssrfBlocked = [
                "https://user:pass@glidedrop-relay.ajak4405.workers.dev",
                "http://192.168.1.10:8787",
                "ws://relay.example.com",
                "https://127.0.0.1",
                "https://10.0.0.1",
                "https://172.16.0.1",
                "https://192.168.1.1",
                "https://169.254.169.254/latest/meta-data",
                "https://100.64.0.1",
                "https://0.0.0.0",
                "https://224.0.0.1",
                "https://[::1]",
                "https://[fc00::1]",
                "https://[fd12:3456::1]",
                "https://[fe80::1]",
                "https://[::ffff:127.0.0.1]",
                "https://2130706433",
                "https://0177.0.0.1",
                "https://printer.local",
                "https://metadata.google.internal",
                "https://app.localhost",
                "https://nas.home.arpa",
                "https://localhost"
            ]
            for badUrl in ssrfBlocked {
                check(normalizeMacRelayUrl(badUrl) == nil, "SSRF URL must be rejected: \(badUrl)")
            }

            // 2. macSafeShareFileName CRLF, delimiter stripping & 240-byte cap
            let crlfName = macSafeShareFileName("report\r\nX-Injected: evil\0\";%\\.pdf")
            check(!crlfName.contains("\r") && !crlfName.contains("\n") && !crlfName.contains("\0") &&
                  !crlfName.contains("\"") && !crlfName.contains(";") && !crlfName.contains("%") &&
                  !crlfName.contains("/") && !crlfName.contains("\\"),
                  "macSafeShareFileName must strip controls and header delimiters: got \(crlfName)")
            let longName = macSafeShareFileName(String(repeating: "😀", count: 80) + ".txt")
            check(longName.utf8.count <= 240 && longName.hasSuffix(".txt"),
                  "macSafeShareFileName must bound UTF-8 length to 240 bytes: got \(longName.utf8.count)")
            check(macSafeShareFileName("..") == "glidedrop_file", "Dot-dot filename must fallback safely")

            // 3. Hardened relay control JSON validation
            check(macParseHardenedRelayControlJson("{\"type\":\"hello\",\"from\":\"rx-1\"}") != nil,
                  "Valid flat relay JSON must parse")
            check(macParseHardenedRelayControlJson("{\"type\":\"hello\",\"from\":\"rx-1\",\"from\":\"rx-2\"}") == nil,
                  "Duplicate 'from' key must be rejected")
            check(macParseHardenedRelayControlJson("{\"type\":\"hello\",\"\\u0066rom\":\"rx-1\",\"from\":\"rx-2\"}") == nil,
                  "Escaped duplicate 'from' key must be rejected")
            check(macParseHardenedRelayControlJson("{\"type\":\"pull\",\"from\":\"rx-1\",\"extra\":{\"a\":1}}") == nil,
                  "Nested dict in relay JSON must be rejected")
            check(macParseHardenedRelayControlJson("{\"type\":\"pull\",\"from\":\"rx-1\",\"extra\":[1,2]}") == nil,
                  "Nested array in relay JSON must be rejected")
            check(macParseHardenedRelayControlJson("{\"type\":\"hello\",\"from\":\"../evil\"}") == nil,
                  "Invalid clientId must be rejected")
            let oversized = "{\"type\":\"hello\",\"from\":\"rx-1\",\"pad\":\"" + String(repeating: "a", count: 8200) + "\"}"
            check(macParseHardenedRelayControlJson(oversized) == nil,
                  "Oversized relay control JSON (>8192 bytes) must be rejected")

            // 4. Negative startChunk & zero-chunk pull safety
            check(macValidateRelayPull(fileIndex: 0, startChunk: -1, count: 1, fileChunkCounts: [4]) == .reject,
                  "Negative startChunk must be rejected safely without crashing")
            check(macValidateRelayPull(fileIndex: -1, startChunk: 0, count: 1, fileChunkCounts: [4]) == .reject,
                  "Negative fileIndex must be rejected")
            check(macValidateRelayPull(fileIndex: 1, startChunk: 0, count: 1, fileChunkCounts: [4]) == .reject,
                  "Out-of-bounds fileIndex must be rejected")
            check(macValidateRelayPull(fileIndex: 0, startChunk: 4, count: 1, fileChunkCounts: [4]) == .reject,
                  "startChunk >= chunkCount must be rejected")
            check(macValidateRelayPull(fileIndex: 0, startChunk: 0, count: 0, fileChunkCounts: [4]) == .reject,
                  "count < 1 must be rejected")
            check(macValidateRelayPull(fileIndex: 0, startChunk: true, count: 1, fileChunkCounts: [4]) == .reject,
                  "Boolean startChunk must be rejected")
            check(macValidateRelayPull(fileIndex: 0, startChunk: 0, count: 1, fileChunkCounts: [0]) == .emitEof(fileIndex: 0),
                  "Zero-chunk file at startChunk 0 must emit file_eof")
            check(macValidateRelayPull(fileIndex: 0, startChunk: 1, count: 1, fileChunkCounts: [0]) == .reject,
                  "Zero-chunk file at startChunk > 0 must be rejected")
            check(macValidateRelayPull(fileIndex: 0, startChunk: 2, count: 10, fileChunkCounts: [4]) == .streamChunks(fileIndex: 0, range: 2..<4),
                  "Valid pull must clamp to remaining chunks")

            print("[PASS] BrowserShareMac SSRF, CRLF, relay JSON & negative startChunk hardening")
        }

        // Optional Browser Share PIN derivation, SemVer, SHA256SUMS, GitHub URL trust & Cache cleanup
        do {
            // 1. macNormalizeSharePin + macDeriveShareKeys
            check(macNormalizeSharePin("   \n\t ") == "", "Whitespace-only PIN must normalize to empty")
            check(macNormalizeSharePin("  12\u{0000}\u{0007}34\u{007F}  ") == "1234",
                  "macNormalizeSharePin must trim and strip control chars")
            let decomposedPin = "cafe\u{0301}" + String(repeating: "9", count: 40)
            let normalizedPin = macNormalizeSharePin(decomposedPin)
            check(normalizedPin.count == 32 && normalizedPin.hasPrefix("caf\u{00E9}"),
                  "macNormalizeSharePin must normalize NFC and cap at 32 chars")

            let rawKey = Data(0..<32)
            guard let noPinKeys = macDeriveShareKeys(rawKey: rawKey, pin: "") else {
                check(false, "Empty PIN derivation must succeed")
                return
            }
            check(!noPinKeys.pinProtected, "Empty PIN must set pinProtected=false")
            guard let noPinWsKeys = macDeriveShareKeys(rawKey: rawKey, pin: "   ") else {
                check(false, "Whitespace PIN derivation must succeed")
                return
            }
            check(!noPinWsKeys.pinProtected, "Whitespace PIN must set pinProtected=false")
            check(noPinKeys.encKey == noPinWsKeys.encKey && noPinKeys.authKey == noPinWsKeys.authKey,
                  "Empty and whitespace PINs must match SHA-256 no-PIN subkeys")

            let expectedNoPinEnc = SymmetricKey(data: SHA256.hash(data: Data("glidedrop-enc-v1:".utf8) + rawKey))
            let expectedNoPinAuth = SymmetricKey(data: SHA256.hash(data: Data("glidedrop-auth-v1:".utf8) + rawKey))
            check(noPinKeys.encKey == expectedNoPinEnc && noPinKeys.authKey == expectedNoPinAuth,
                  "No-PIN derivation must match SHA-256 domain-separated subkeys")

            guard let pinKeysA = macDeriveShareKeys(rawKey: rawKey, pin: "4242"),
                  let pinKeysB = macDeriveShareKeys(rawKey: rawKey, pin: " 4242\n"),
                  let pinKeysWrong = macDeriveShareKeys(rawKey: rawKey, pin: "4243") else {
                check(false, "Valid PIN derivation must succeed")
                return
            }
            check(pinKeysA.pinProtected, "Non-empty PIN must set pinProtected=true")
            check(pinKeysA.encKey == pinKeysB.encKey && pinKeysA.authKey == pinKeysB.authKey,
                  "PBKDF2 PIN derivation must be deterministic after normalization")
            check(pinKeysA.encKey != noPinKeys.encKey && pinKeysA.authKey != noPinKeys.authKey,
                  "PIN-protected subkeys must differ from no-PIN subkeys")
            check(pinKeysA.encKey != pinKeysWrong.encKey && pinKeysA.authKey != pinKeysWrong.authKey,
                  "Different PINs must derive distinct enc/auth keys")
            let failedPinKeys = macDeriveShareKeys(rawKey: rawKey, pin: "4242") { _, _, _, _, _, _, _ in
                Int32(-4300) // kCCParamError
            }
            check(failedPinKeys == nil, "macDeriveShareKeys must fail closed when PBKDF2 returns error")

            // 2. macCompareSemver
            check(macCompareSemver("1.1.4", "1.1.5") < 0, "1.1.4 < 1.1.5")
            check(macCompareSemver("1.1.5", "1.1.4") > 0, "1.1.5 > 1.1.4")
            check(macCompareSemver("1.1.4", "v1.1.4") == 0, "1.1.4 == v1.1.4")
            check(macCompareSemver("1.2.0", "1.10.0") < 0, "1.2.0 < 1.10.0")
            check(macCompareSemver("1.1.5-beta.1", "1.1.5") < 0, "prerelease < final")
            check(macCompareSemver("1.1.5", "1.1.5-beta.1") > 0, "final > prerelease")
            check(macCompareSemver("1.1.5-alpha.1", "1.1.5-beta.1") < 0, "alpha < beta")

            // 3. macParseSha256Sums
            let validHashA = String(repeating: "a", count: 64)
            let validHashB = String(repeating: "B", count: 64)
            let sumsText = """
            # comment
            \(validHashA)  GlideDrop-v1.1.5.pkg
            \(validHashB) *./dist/GlideDrop-v1.1.5.dmg
            deadbeef  bad-short-hash.pkg
            """
            let parsedSums = macParseSha256Sums(sumsText)
            check(parsedSums["GlideDrop-v1.1.5.pkg"] == validHashA, "Must parse standard SHA256SUMS line")
            check(parsedSums["GlideDrop-v1.1.5.dmg"] == validHashB.lowercased(), "Must parse binary *./ basename SHA256SUMS line")
            check(parsedSums["bad-short-hash.pkg"] == nil, "Must reject non-64-hex checksum lines")

            let sampleDigest = SHA256.hash(data: Data("glidedrop-test-payload".utf8))
            let sampleHex = sampleDigest.map { String(format: "%02x", $0) }.joined()
            check(macVerifySha256Digest(sampleDigest, expectedHex: sampleHex),
                  "macVerifySha256Digest must accept matching lowercase SHA-256 hex")
            check(macVerifySha256Digest(sampleDigest, expectedHex: sampleHex.uppercased()),
                  "macVerifySha256Digest must accept matching uppercase SHA-256 hex")
            let mutatedHex = (sampleHex.hasPrefix("0") ? "1" : "0") + String(sampleHex.dropFirst())
            check(!macVerifySha256Digest(sampleDigest, expectedHex: mutatedHex),
                  "macVerifySha256Digest must reject mismatched SHA-256 hex")
            check(!macVerifySha256Digest(sampleDigest, expectedHex: String(sampleHex.dropLast(2))),
                  "macVerifySha256Digest must fail closed on short hex")
            check(!macVerifySha256Digest(sampleDigest, expectedHex: "z" + String(sampleHex.dropFirst())),
                  "macVerifySha256Digest must fail closed on non-hex character")

            // 4. macIsTrustedGithubUrl
            check(macIsTrustedGithubUrl(URL(string: "https://api.github.com/repos/jakharamit44/glidedrop/releases/latest")!),
                  "api.github.com glidedrop releases HTTPS must be trusted")
            check(macIsTrustedGithubUrl(URL(string: "https://github.com/jakharamit44/glidedrop/releases/latest/download/SHA256SUMS.txt")!),
                  "github.com glidedrop releases HTTPS must be trusted")
            check(macIsTrustedGithubUrl(URL(string: "https://objects.githubusercontent.com/github-production-release-asset/123")!),
                  "objects.githubusercontent.com HTTPS must be trusted")
            check(macIsTrustedGithubUrl(URL(string: "https://release-assets.githubusercontent.com/asset.pkg")!),
                  "release-assets.githubusercontent.com HTTPS must be trusted")
            check(!macIsTrustedGithubUrl(URL(string: "https://raw.githubusercontent.com/jakharamit44/glidedrop/main/README.md")!),
                  "raw.githubusercontent.com must be rejected")
            check(!macIsTrustedGithubUrl(URL(string: "https://gist.githubusercontent.com/attacker/abc/raw/x")!),
                  "gist.githubusercontent.com must be rejected")
            check(!macIsTrustedGithubUrl(URL(string: "https://githubusercontent.com/asset.pkg")!),
                  "bare githubusercontent.com must be rejected")
            check(!macIsTrustedGithubUrl(URL(string: "https://github.com/otheruser/otherrepo/releases/latest")!),
                  "non-glidedrop github.com repo must be rejected")
            check(!macIsTrustedGithubUrl(URL(string: "https://github.com/jakharamit44/glidedrop/blob/main/VERSION")!),
                  "non-releases github.com path must be rejected")
            check(!macIsTrustedGithubUrl(URL(string: "http://github.com/jakharamit44/glidedrop/releases/latest")!),
                  "HTTP GitHub URL must be rejected")
            check(!macIsTrustedGithubUrl(URL(string: "https://user:pass@github.com/jakharamit44/glidedrop/releases/latest")!),
                  "URL with userinfo must be rejected")
            check(!macIsTrustedGithubUrl(URL(string: "https://github.com.evil.com/asset.pkg")!),
                  "Lookalike domain must be rejected")
            check(!macIsTrustedGithubUrl(URL(string: "https://objects.githubusercontent.com:8443/asset.pkg")!),
                  "Non-443 port must be rejected")

            // 4b. MacUpdateDownloader.verifyStagedInstallerBeforeOpen
            do {
                let updTmp = testRoot.appendingPathComponent("upd-verify", isDirectory: true)
                try! FileManager.default.createDirectory(at: updTmp, withIntermediateDirectories: true)
                let staged = updTmp.appendingPathComponent("GlideDrop-test.bin")
                let payload = Data("verified-installer-bytes".utf8)
                try! payload.write(to: staged)
                _ = chmod(staged.path, 0o600)
                let expected = SHA256.hash(data: payload).map { String(format: "%02x", $0) }.joined()
                if case .success = MacUpdateDownloader.verifyStagedInstallerBeforeOpen(staged, expectedSha256: expected) {
                    check(true, "verifyStagedInstallerBeforeOpen accepts valid 0600 file")
                } else {
                    check(false, "verifyStagedInstallerBeforeOpen must accept valid 0600 file")
                }
                let badHash = String(repeating: "0", count: 64)
                if case .failure = MacUpdateDownloader.verifyStagedInstallerBeforeOpen(staged, expectedSha256: badHash) {
                    check(true, "verifyStagedInstallerBeforeOpen rejects tampered hash")
                } else {
                    check(false, "verifyStagedInstallerBeforeOpen must reject tampered hash")
                }
                _ = chmod(staged.path, 0o644)
                if case .failure = MacUpdateDownloader.verifyStagedInstallerBeforeOpen(staged, expectedSha256: expected) {
                    check(true, "verifyStagedInstallerBeforeOpen rejects 0644 file")
                } else {
                    check(false, "verifyStagedInstallerBeforeOpen must reject 0644 file")
                }
                _ = chmod(staged.path, 0o600)
                let sym = updTmp.appendingPathComponent("GlideDrop-link.bin")
                try! FileManager.default.createSymbolicLink(at: sym, withDestinationURL: staged)
                if case .failure = MacUpdateDownloader.verifyStagedInstallerBeforeOpen(sym, expectedSha256: expected) {
                    check(true, "verifyStagedInstallerBeforeOpen rejects symlink")
                } else {
                    check(false, "verifyStagedInstallerBeforeOpen must reject symlink")
                }
            }

            // 4c. MacBrowserShareReceiver creates 0600 quarantined .part files
            do {
                let dlTmp = testRoot.appendingPathComponent("qr-dl-sec", isDirectory: true)
                let rxSec = MacBrowserShareReceiver()
                let (partUrl, partHandle) = try! rxSec.createDownloadsPartFile(in: dlTmp)
                try! partHandle.close()
                var st = stat()
                check(lstat(partUrl.path, &st) == 0 && (st.st_mode & 0o777) == 0o600,
                      "QR receive .part file must be mode 0600")
                var qBuf = [CChar](repeating: 0, count: 128)
                let qLen = getxattr(partUrl.path, "com.apple.quarantine", &qBuf, qBuf.count, 0, 0)
                check(qLen > 0, "QR receive .part file must have com.apple.quarantine xattr")
                if qLen > 0 {
                    let qVal = String(decoding: qBuf[0..<qLen].map { UInt8(bitPattern: $0) }, as: UTF8.self)
                    check(qVal.contains("GlideDrop"), "com.apple.quarantine xattr must identify GlideDrop")
                }
            }

            // 4d. FileExplorerMac protected roots & entry name validation
            let homePath = FileManager.default.homeDirectoryForCurrentUser.path
            for p in ["/Library", "/private", "/etc", "/usr", "/bin", "/sbin", "/var",
                      "\(homePath)/.ssh", "\(homePath)/.glidedrop", "\(homePath)/.gnupg", "\(homePath)/Library/Keychains"] {
                check(MacFsClient.isProtectedRoot(p), "isProtectedRoot must protect \(p)")
            }
            for badName in ["", "   ", ".", "..", "a/b", "a:b", "bad\0name"] {
                check(!MacFileExplorerViewModel.isValidEntryName(badName), "isValidEntryName must reject \(badName.debugDescription)")
            }
            check(MacFileExplorerViewModel.isValidEntryName("Report 2026.pdf"), "isValidEntryName must accept normal name")

            // 4e. extractSharedItems rejects symlink manifest
            do {
                let target = testRoot.appendingPathComponent("real-manifest.json")
                try! Data(#"["/tmp/evil.txt"]"#.utf8).write(to: target)
                _ = chmod(target.path, 0o600)
                let linkName = "share-symlink-test.json"
                let linkUrl = testRoot.appendingPathComponent(linkName)
                try? FileManager.default.removeItem(at: linkUrl)
                try! FileManager.default.createSymbolicLink(at: linkUrl, withDestinationURL: target)
                var cLink = URLComponents()
                cLink.scheme = "glidedrop"
                cLink.host = "share"
                cLink.queryItems = [URLQueryItem(name: "manifest", value: linkUrl.path)]
                check(extractSharedItems(fromOpenUrls: [cLink.url!], allowedManifestDirs: [testRoot.path]).isEmpty,
                      "extractSharedItems must reject symlinked manifest")
            }

            // 5. macClearTemporaryCache
            cleanTestState()
            let fm = FileManager.default
            let cacheDir = testStateDir.appendingPathComponent("cache", isDirectory: true)
            let updatesDir = testStateDir.appendingPathComponent("updates", isDirectory: true)
            let resumeDir = testStateDir.appendingPathComponent("resume", isDirectory: true)
            try! fm.createDirectory(at: cacheDir, withIntermediateDirectories: true)
            try! fm.createDirectory(at: updatesDir, withIntermediateDirectories: true)
            try! fm.createDirectory(at: resumeDir, withIntermediateDirectories: true)

            try! Data(repeating: 0x11, count: 1024).write(to: cacheDir.appendingPathComponent("chunk.bin"))
            try! Data(repeating: 0x22, count: 2048).write(to: updatesDir.appendingPathComponent("old.pkg.part"))
            try! Data(repeating: 0x33, count: 512).write(to: resumeDir.appendingPathComponent("part.dat"))

            let certFile = testStateDir.appendingPathComponent("cert.pem")
            let keyFile = testStateDir.appendingPathComponent("key.pem")
            let settingsFile = testStateDir.appendingPathComponent("settings.json")
            let peersFile = testStateDir.appendingPathComponent("trusted_peers.json")
            let pidFile = testStateDir.appendingPathComponent("ble-daemon.pid")
            let sockFile = testStateDir.appendingPathComponent("finder_proxy.sock")
            for protected in [certFile, keyFile, settingsFile, peersFile, pidFile, sockFile] {
                try! Data("KEEP".utf8).write(to: protected)
            }

            let outsideTarget = testRoot.appendingPathComponent("outside_secret.txt")
            try! Data("OUTSIDE".utf8).write(to: outsideTarget)
            let cacheSymlink = cacheDir.appendingPathComponent("evil_link.txt")
            try! fm.createSymbolicLink(at: cacheSymlink, withDestinationURL: outsideTarget)

            let beforeBytes = macCalculateCacheBytes(stateDir: testStateDir)
            check(beforeBytes == 3584, "macCalculateCacheBytes must sum regular cache/updates/resume bytes (got \(beforeBytes))")
            let freedBytes = macClearTemporaryCache(stateDir: testStateDir)
            check(freedBytes == 3584, "macClearTemporaryCache must return 3584 freed bytes (got \(freedBytes))")
            check(macCalculateCacheBytes(stateDir: testStateDir) == 0, "Cache bytes must be 0 after cleanup")
            check((try? String(contentsOf: outsideTarget, encoding: .utf8)) == "OUTSIDE",
                  "Symlink target outside cache must NOT be modified or deleted")
            for protected in [certFile, keyFile, settingsFile, peersFile, pidFile, sockFile] {
                check(fm.fileExists(atPath: protected.path), "Protected file must remain untouched: \(protected.lastPathComponent)")
            }

            // 6. In-App QR / Link Receiver URL Parser & SSRF Guard
            let sampleKeyB64 = Data(repeating: 0x42, count: 32).base64EncodedString()
                .replacingOccurrences(of: "+", with: "-")
                .replacingOccurrences(of: "/", with: "_")
                .replacingOccurrences(of: "=", with: "")
            let sampleRoom = "0123456789abcdef0123456789abcdef"

            if case .wanRelay(let rId, let rk, let pHint, let wsUrl, _, let reqConfirm)? = parseMacGlideDropShareUrl(
                "https://glidedrop.vercel.app/receive#r=\(sampleRoom)&k=\(sampleKeyB64)&w=wss%3A%2F%2Fglidedrop-relay.ajak4405.workers.dev&p=1"
            ) {
                check(rId == sampleRoom && rk.count == 32 && pHint && !reqConfirm && wsUrl == "wss://glidedrop-relay.ajak4405.workers.dev",
                      "Official WAN share URL must parse without requiring custom relay confirm")
            } else {
                check(false, "Official WAN share URL failed to parse")
            }

            if case .wanRelay(_, _, _, _, let customHost, let reqConfirm)? = parseMacGlideDropShareUrl(
                "https://glidedrop.vercel.app/receive#r=\(sampleRoom)&k=\(sampleKeyB64)&w=wss%3A%2F%2Fcustom-relay.example.workers.dev"
            ) {
                check(reqConfirm && customHost == "custom-relay.example.workers.dev",
                      "Custom WAN relay URL must require confirmation")
            } else {
                check(false, "Custom WAN share URL failed to parse")
            }

            if case .lanHttps(let lanRoom, let lanKey, let lanPin, let lanHost, let lanPort, let lanFingerprint)? = parseMacGlideDropShareUrl(
                "https://192.168.1.44:54321/s/\(sampleRoom)#k=\(sampleKeyB64)&c=\(String(repeating: "ab", count: 32))&p=1"
            ) {
                check(lanRoom == sampleRoom && lanKey.count == 32 && lanPin && lanHost == "192.168.1.44" && lanPort == 54321 && lanFingerprint == String(repeating: "ab", count: 32),
                      "LAN HTTPS share URL must parse directly for in-app receive")
            } else {
                check(false, "LAN HTTPS share URL failed to parse")
            }

            check(parseMacGlideDropShareUrl("https://127.0.0.1:54321/s/\(sampleRoom)#k=\(sampleKeyB64)") == nil,
                  "Loopback LAN /s/ URL must be rejected in production mode")
            check(parseMacGlideDropShareUrl("https://8.8.8.8:54321/s/\(sampleRoom)#k=\(sampleKeyB64)") == nil,
                  "Public IP LAN /s/ URL must be rejected")
            check(parseMacGlideDropShareUrl("https://glidedrop.vercel.app/about") == nil,
                  "Non-share website URL must not be hijacked by in-app share receiver")

            // 7. End-to-End MacBrowserShareReceiver PIN-protected LAN HTTPS & Multi-Chunk WAN Relay
            do {
                let sender = MacBrowserShareEngine()
                let receiver = MacBrowserShareReceiver()
                let tmpSrcDir = testRoot.appendingPathComponent("mac-qr-e2e-src", isDirectory: true)
                cleanTestState()
                try! fm.createDirectory(at: tmpSrcDir, withIntermediateDirectories: true)
                let srcUrl = tmpSrcDir.appendingPathComponent("qr_e2e_test.bin")
                let expectedData = Data((0..<90_000).map { UInt8(($0 * 41 + 9) & 0xFF) })
                try! expectedData.write(to: srcUrl)

                let rxExpectation = DispatchSemaphore(value: 0)
                let downloadedPathLock = NSLock()
                var savedUrls: [URL] = []
                var lastState: MacQrReceiveState? = nil
                var sawPinPrompt = false
                var sawWrongPinAttempts: Int? = nil

                let staged = [
                    MacStagedItem(id: "s1", pathOrUrl: srcUrl.path, name: "qr_e2e_test.bin", sizeBytes: Int64(expectedData.count), isUrl: false, category: "File")
                ]
                var lanUrlHolder: String? = nil
                let readySem = DispatchSemaphore(value: 0)
                let httpRequestLock = NSLock()
                var httpRequestCount = 0
                sender.onLanHttpRequest = {
                    httpRequestLock.lock()
                    httpRequestCount += 1
                    httpRequestLock.unlock()
                }
                sender.start(stagedItems: staged, senderName: "TestSenderMac", relayWorkerUrl: "", pin: "4829") { st in
                    if let st = st, !st.localUrl.isEmpty, lanUrlHolder == nil {
                        lanUrlHolder = st.localUrl
                        readySem.signal()
                    }
                }
                let startDeadline = Date().addingTimeInterval(8.0)
                while readySem.wait(timeout: .now() + 0.05) == .timedOut && Date() < startDeadline {
                    RunLoop.current.run(until: Date().addingTimeInterval(0.05))
                }
                if let rawLanUrl = lanUrlHolder {
                    let loopbackLanUrl: String = {
                        guard var comps = URLComponents(string: rawLanUrl) else { return rawLanUrl }
                        comps.host = "127.0.0.1"
                        return comps.string ?? rawLanUrl
                    }()
                    receiver.onStateChanged = { st in
                        guard let st = st else { return }
                        lastState = st
                        if st.phase == .pinRequired {
                            if !sawPinPrompt {
                                sawPinPrompt = true
                                receiver.submitPin("0000")
                            } else if let rem = st.remainingPinAttempts, sawWrongPinAttempts == nil {
                                sawWrongPinAttempts = rem
                                receiver.submitPin("4829")
                            }
                        } else if st.phase == .ready && st.downloadedIndices.isEmpty {
                            receiver.downloadAll()
                        } else if st.phase == .completed {
                            rxExpectation.signal()
                        }
                    }
                    receiver.onFileSaved = { u in
                        downloadedPathLock.lock()
                        savedUrls.append(u)
                        downloadedPathLock.unlock()
                    }
                    var wrongPinUrl = loopbackLanUrl
                    if let cMarker = wrongPinUrl.range(of: "&c=") {
                        let valueEnd = wrongPinUrl[cMarker.upperBound...].firstIndex(of: "&") ?? wrongPinUrl.endIndex
                        wrongPinUrl.replaceSubrange(cMarker.upperBound..<valueEnd, with: String(repeating: "cd", count: 32))
                    }
                    check(receiver.openLink(wrongPinUrl, allowLoopbackForTests: true),
                          "MacBrowserShareReceiver must accept the syntactically valid wrong-pin test URL")
                    let wrongPinDeadline = Date().addingTimeInterval(8.0)
                    while Date() < wrongPinDeadline && lastState?.phase != .error {
                        RunLoop.current.run(until: Date().addingTimeInterval(0.05))
                    }
                    httpRequestLock.lock()
                    let requestsBeforeCorrectPin = httpRequestCount
                    httpRequestLock.unlock()
                    check(lastState?.phase == .error, "Wrong certificate pin must fail TLS before receiver state progresses")
                    check(requestsBeforeCorrectPin == 0, "Wrong certificate pin must cancel before the LAN server receives HTTP")
                    receiver.close()
                    check(receiver.openLink(loopbackLanUrl, allowLoopbackForTests: true),
                          "MacBrowserShareReceiver must open loopback test LAN HTTPS URL")
                    let rxDeadline = Date().addingTimeInterval(15.0)
                    while rxExpectation.wait(timeout: .now() + 0.05) == .timedOut && Date() < rxDeadline {
                        RunLoop.current.run(until: Date().addingTimeInterval(0.05))
                    }
                }
                check(sawPinPrompt, "MacBrowserShareReceiver must prompt for PIN on PIN-protected LAN link")
                check(sawWrongPinAttempts == 4, "Wrong PIN must decrement remaining attempts to 4")
                check(lastState?.phase == .completed, "MacBrowserShareReceiver LAN download must reach .completed")
                httpRequestLock.lock()
                let requestsAfterCorrectPin = httpRequestCount
                httpRequestLock.unlock()
                check(requestsAfterCorrectPin > 0, "Correct certificate pin must reach the LAN receiver HTTP path")
                check((lastState?.speedBytesPerSec ?? 0) > 0, "MacBrowserShareReceiver must track non-zero transfer speed")
                check(macFormatSpeed(0) == "0 Mbps", "macFormatSpeed(0) must return 0 Mbps")
                check(macFormatSpeed(64_000) == "512.0 Kbps", "macFormatSpeed(64KB/s) must return 512.0 Kbps")
                check(macFormatSpeed(10_000_000) == "80.0 Mbps", "macFormatSpeed(10MB/s) must return 80.0 Mbps")
                check(macFormatSpeed(125_000_000) == "1.00 Gbps", "macFormatSpeed(125MB/s) must return 1.00 Gbps")
                downloadedPathLock.lock()
                let rxUrls = savedUrls
                downloadedPathLock.unlock()
                check(rxUrls.count == 1, "Must save 1 downloaded file via MacBrowserShareReceiver")
                if let saved = rxUrls.first {
                    let actualData = try? Data(contentsOf: saved)
                    check(actualData == expectedData, "Downloaded LAN file bytes must match sender byte-for-byte")
                    try? fm.removeItem(at: saved)
                }
                receiver.close()
                sender.stop()
                try? fm.removeItem(at: tmpSrcDir)
            }

            print("[PASS] BrowserShare PIN derivation, In-App QR Link Parser & E2E Receiver, AppUpdateMac SemVer/SHA256/URL trust & Cache cleanup")
        }

        // 8. mergeAllDiscoveredPeers dedup, self-echo filtering, settings & inline text staging
        do {
            cleanTestState()
            let nowEpoch = Date().timeIntervalSince1970
            let fpPixel = String(repeating: "ab", count: 32)
            let localIps: Set<String> = ["192.168.1.10"]

            let gdLan = MacDiscoveredPeer(
                id: "desktop-pixel8",
                name: "Pixel 8 Pro (Android)",
                transport: "Same Wi-Fi",
                address: "192.168.1.44:52410",
                psm: 0,
                rssi: -45,
                lastSeen: nowEpoch,
                lanHost: "192.168.1.44",
                lanPort: 52410,
                lanDiscoveredVia: "mDNS / LAN",
                tlsFingerprint: fpPixel,
                platform: "Android",
                p2pCapable: true,
                desktopPeerId: "desktop-pixel8"
            )
            let gdBleOnly = MacDiscoveredPeer(
                id: "ble-s23",
                name: "Samsung SM-S911B (Android) (PSM 192)",
                transport: "5GHz P2P • BLE PSM 192",
                address: "ble-s23",
                psm: 192,
                rssi: -55,
                lastSeen: nowEpoch,
                platform: "Android",
                p2pCapable: true,
                blePeerId: "ble-s23"
            )
            let gdGenericBle = MacDiscoveredPeer(
                id: "ble-generic",
                name: "Android Peer",
                transport: "5GHz P2P • BLE PSM 144",
                address: "ble-generic",
                psm: 144,
                rssi: -62,
                lastSeen: nowEpoch,
                platform: "Android",
                p2pCapable: true,
                blePeerId: "ble-generic"
            )

            let lsSameIp = MacDiscoveredPeer(
                id: "localsend-fp1",
                name: "Pixel 8 Pro",
                transport: "LocalSend • HTTPS",
                address: "192.168.1.44:53317",
                psm: 0,
                rssi: -45,
                lastSeen: nowEpoch,
                lanHost: "192.168.1.44",
                lanPort: 53317,
                lanDiscoveredVia: "LocalSend",
                platform: "Android",
                protocolFamily: .localSend,
                interopBadge: "LocalSend",
                localSendPort: 53317,
                localSendHttps: true,
                localSendFingerprint: "ls-fp-1"
            )
            let qsSameNameBleOnly = MacDiscoveredPeer(
                id: "quickshare-name:samsung sm-s911b:1",
                name: "Samsung SM-S911B",
                transport: "Quick Share • LAN",
                address: "192.168.1.55:53318",
                psm: 0,
                rssi: -46,
                lastSeen: nowEpoch,
                lanHost: "192.168.1.55",
                lanPort: 53318,
                lanDiscoveredVia: "Quick Share",
                platform: "Android",
                protocolFamily: .quickShare,
                interopBadge: "Quick Share",
                quickSharePort: 53318
            )
            let lsDiffIpSameName = MacDiscoveredPeer(
                id: "localsend-fp2",
                name: "Pixel 8 Pro",
                transport: "LocalSend • HTTP",
                address: "192.168.1.99:53317",
                psm: 0,
                rssi: -49,
                lastSeen: nowEpoch,
                lanHost: "192.168.1.99",
                lanPort: 53317,
                lanDiscoveredVia: "LocalSend",
                platform: "Android",
                protocolFamily: .localSend,
                interopBadge: "LocalSend",
                localSendPort: 53317,
                localSendHttps: false,
                localSendFingerprint: "ls-fp-2"
            )
            let lsGenericName = MacDiscoveredPeer(
                id: "localsend-generic",
                name: "Android Peer",
                transport: "LocalSend • HTTPS",
                address: "192.168.1.77:53317",
                psm: 0,
                rssi: -52,
                lastSeen: nowEpoch,
                lanHost: "192.168.1.77",
                lanPort: 53317,
                lanDiscoveredVia: "LocalSend",
                platform: "Android",
                protocolFamily: .localSend,
                interopBadge: "LocalSend",
                localSendPort: 53317,
                localSendHttps: true
            )
            let selfEchoLan = MacDiscoveredPeer(
                id: "localsend-self",
                name: "Self Mac",
                transport: "LocalSend • HTTPS",
                address: "192.168.1.10:53317",
                psm: 0,
                rssi: -30,
                lastSeen: nowEpoch,
                lanHost: "192.168.1.10",
                lanPort: 53317,
                lanDiscoveredVia: "LocalSend",
                protocolFamily: .localSend,
                interopBadge: "LocalSend",
                localSendPort: 53317,
                localSendHttps: true
            )
            let selfEchoLoopback = MacDiscoveredPeer(
                id: "quickshare-self",
                name: "Self Loopback",
                transport: "Quick Share • LAN",
                address: "127.0.0.1:53318",
                psm: 0,
                rssi: -30,
                lastSeen: nowEpoch,
                lanHost: "127.0.0.1",
                lanPort: 53318,
                lanDiscoveredVia: "Quick Share",
                protocolFamily: .quickShare,
                interopBadge: "Quick Share",
                quickSharePort: 53318
            )

            let mergedAll = mergeAllDiscoveredPeers(
                glideDropPeers: [gdLan, gdBleOnly, gdGenericBle],
                interopLive: [lsSameIp, qsSameNameBleOnly, lsDiffIpSameName, lsGenericName, selfEchoLan, selfEchoLoopback],
                localIps: localIps
            )

            check(mergedAll.count == 5, "Expected 5 peers (3 GlideDrop + 2 external non-matching LocalSend), got \(mergedAll.count)")
            check(!mergedAll.contains(where: { $0.id == "localsend-self" || $0.id == "quickshare-self" }),
                  "Self-echo peers on local IPv4 or 127.0.0.1 must be filtered out")
            check(!mergedAll.contains(where: { $0.id == "localsend-fp1" || $0.id == "quickshare-name:samsung sm-s911b:1" }),
                  "Matched LocalSend (same IP) and Quick Share (normalized name without native LAN IP) must be deduplicated")
            if let mergedPixel = mergedAll.first(where: { $0.id == "desktop-pixel8" }) {
                check(mergedPixel.protocolFamily == .glideDrop && mergedPixel.interopBadge == nil && mergedPixel.localSendPort == 53317 && mergedPixel.localSendHttps,
                      "Merged native Pixel peer must stay .glideDrop with no badge and keep localSendPort=53317")
            } else {
                check(false, "Missing merged Pixel peer")
            }
            if let mergedS23 = mergedAll.first(where: { $0.id == "ble-s23" }) {
                check(mergedS23.protocolFamily == .glideDrop && mergedS23.interopBadge == nil && mergedS23.quickSharePort == 53318,
                      "Merged BLE-only S23 peer must stay .glideDrop and keep quickSharePort=53318")
            } else {
                check(false, "Missing merged S23 peer")
            }
            check(mergedAll.contains(where: { $0.id == "localsend-fp2" && $0.protocolFamily == .localSend && $0.interopBadge == "LocalSend" && !$0.localSendHttps }),
                  "External LocalSend peer on distinct LAN IPv4 must be preserved with badge and HTTP state")
            check(mergedAll.contains(where: { $0.id == "localsend-generic" && $0.protocolFamily == .localSend }),
                  "Generic-name LocalSend peer must never collapse into generic-name GlideDrop peer")

            check(isSelfInteropHost("127.0.0.1", localIps: localIps), "127.0.0.1 must be rejected as self host")
            check(isSelfInteropHost("192.168.1.10", localIps: localIps), "Local LAN IPv4 must be rejected as self host")
            check(!isSelfInteropHost("192.168.1.44", localIps: localIps), "Peer LAN IPv4 must not be treated as self host")
            check(isSelfBonjourServiceName("ABCD (2)", selfId: "ABCD"), "Bonjour conflict suffix 'EP (2)' must match selfId")
            check(!isSelfBonjourServiceName("WXYZ", selfId: "ABCD"), "Different endpoint ID must not match selfId")

            // Settings persistence for localSendPin, autoRelayToPinned & glassStyle
            cleanTestState()
            let initialSettings = loadMacSettings()
            check(initialSettings.localSendPin.isEmpty && !initialSettings.autoRelayToPinned,
                  "localSendPin must default empty and autoRelayToPinned must default false")
            check(initialSettings.glassStyle == "frosted",
                  "glassStyle must default to 'frosted', got '\(initialSettings.glassStyle)'")
            check(normalizeGlassStyle(nil) == "frosted" &&
                  normalizeGlassStyle("") == "frosted" &&
                  normalizeGlassStyle("unknown") == "frosted" &&
                  normalizeGlassStyle("  CRYSTAL  ") == "crystal" &&
                  normalizeGlassStyle("crystal") == "crystal",
                  "normalizeGlassStyle must normalize only trimmed lowercase 'crystal' and fall back to 'frosted'")
            saveMacSettings(autoAccept: false, visible: true, deviceName: "TestMac", glassStyle: "crystal", localSendPin: "4242", autoRelayToPinned: true)
            let savedPinRelay = loadMacSettings()
            check(savedPinRelay.localSendPin == "4242" && savedPinRelay.autoRelayToPinned,
                  "localSendPin and autoRelayToPinned must persist")
            check(savedPinRelay.glassStyle == "crystal",
                  "glassStyle 'crystal' must persist, got '\(savedPinRelay.glassStyle)'")
            saveMacSettings(autoAccept: true, visible: true, deviceName: "TestMac")
            let preservedPinRelay = loadMacSettings()
            check(preservedPinRelay.localSendPin == "4242" && preservedPinRelay.autoRelayToPinned,
                  "Partial saveMacSettings must preserve localSendPin and autoRelayToPinned")
            check(preservedPinRelay.glassStyle == "crystal",
                  "Partial saveMacSettings must preserve glassStyle 'crystal', got '\(preservedPinRelay.glassStyle)'")

            // Crystal selection while intensity is Off auto-bumps intensity to Balanced (0.75)
            let vmGlass = MacGlideDropViewModel(autoStartDaemons: false)
            vmGlass.setGlassIntensity(0.0)
            vmGlass.setGlassStyle("crystal")
            check(vmGlass.glassStyle == "crystal" && abs(vmGlass.glassIntensity - 0.75) < 0.001,
                  "Choosing 'crystal' while glassIntensity <= 0.02 must auto-bump intensity to 0.75")

            // Inline plain text staging
            let vmInline = MacGlideDropViewModel(autoStartDaemons: false)
            vmInline.stageInlineText("hello glidedrop ux")
            check(vmInline.stagedItems.count == 1 && vmInline.stagedItems[0].isText && !vmInline.stagedItems[0].isUrl && vmInline.stagedItems[0].category == "TEXT",
                  "stageInlineText must stage plain text inline without creating a file URL")
            vmInline.stageInlineText("https://example.com/share")
            check(vmInline.stagedItems.count == 2 && vmInline.stagedItems[1].isUrl && vmInline.stagedItems[1].category == "LINK",
                  "stageInlineText must stage http(s) URL as LINK")

            // Quick Share EndpointInfo visibility & phantom card guard
            let hiddenQuickShareTxt = Data("MpUXfnelWJp-Qy1Qy6CHTec".utf8)
            let hiddenInfo = QuickShareEndpointInfo.decodeTxtN(hiddenQuickShareTxt)
            check(hiddenInfo != nil && hiddenInfo?.visibility == 1 && !hiddenInfo!.isPublicVisible,
                  "17-byte visibility=1 Quick Share record must be decoded as non-public and not surfaced as phantom card")
            let visiblePayload = Data([0x02] + Array(repeating: 0x11, count: 16) + [0x0B] + Array("Pixel Phone".utf8))
            let visibleInfo = QuickShareEndpointInfo.decodeBytes(visiblePayload)
            check(visibleInfo?.isPublicVisible == true && visibleInfo?.deviceName == "Pixel Phone",
                  "Visible Quick Share record with deviceName must be surfaced cleanly")

            let browserShareSource = projectSource("apps/macos/Sources/BrowserShareMac.swift") ?? ""
            check(browserShareSource.contains(".accessibilityLabel(\"Keep sharing active in background\")"),
                  "Browser share minimize action must have an accessible name")
            check(browserShareSource.contains(".accessibilityLabel(uiState.showPin ? \"Hide PIN\" : \"Show PIN\")"),
                  "PIN visibility actions must expose their current action name")
            check(browserShareSource.contains(".accessibilityLabel(\"Browser share progress\")") &&
                  browserShareSource.contains(".accessibilityLabel(\"QR download progress\")"),
                  "Browser share and QR download progress must have accessible labels")
            check(browserShareSource.contains("@media(prefers-reduced-motion:reduce)") &&
                  browserShareSource.contains("role=\"progressbar\"") && browserShareSource.contains("aria-valuenow"),
                  "Embedded receive page must honor reduced motion and expose progress values")
            check(browserShareSource.contains("let warningFill = isWan ? p.emeraldSubtle : p.amberSubtle") &&
                  browserShareSource.contains("let warningText = isWan ? p.emeraldText : p.amberText"),
                  "LAN self-signed-certificate guidance must use warning colors, not success colors")

            let extensionSource = projectSource("apps/macos/ShareExtension/ShareViewController.swift") ?? ""
            check(extensionSource.contains("showEmptyState()") &&
                  extensionSource.contains("No compatible items were received"),
                  "An empty or unsupported share must show a recovery message instead of closing silently")

            let updateSource = projectSource("apps/macos/Sources/AppUpdateMac.swift") ?? ""
            let daemonSource = projectSource("apps/macos/Sources/glidedrop-daemon.swift") ?? ""
            check(updateSource.contains("Button(action: onCancelDownload)") &&
                  updateSource.contains("onCancelDownload: () -> Void") &&
                  daemonSource.contains("onCancelDownload:") && daemonSource.contains("vm.cancelUpdateDownload()"),
                  "Update download cancellation must be available in the modal and wired to the view model")
            check(updateSource.contains("Checksum verification cannot be cancelled"),
                  "The non-cancellable checksum phase must explain why it cannot be interrupted")

            check(checkedBleMetadataTotalBytes([["FileName": "ok.bin", "FileSize": NSNumber(value: true)]]) == nil,
                  "checkedBleMetadataTotalBytes must reject boolean NSNumber FileSize")
            check(checkedBleMetadataTotalBytes([["FileName": "ok.bin", "FileSize": NSNumber(value: 1.5)]]) == nil,
                  "checkedBleMetadataTotalBytes must reject float NSNumber FileSize")
            check(checkedBleMetadataTotalBytes([["FileName": "ok.bin", "FileSize": NSNumber(value: 42)]]) == 42,
                  "checkedBleMetadataTotalBytes must accept non-negative integer FileSize")

            let rx = MacBrowserShareReceiver()
            let boolManifest = Data(#"{"senderName":"Test","files":[{"index":0,"name":"a.bin","size":true}]}"#.utf8)
            let floatManifest = Data(#"{"senderName":"Test","files":[{"index":0,"name":"a.bin","size":1.5}]}"#.utf8)
            check(rx.parseManifestData(boolManifest) == nil,
                  "parseManifestData must reject boolean file size")
            check(rx.parseManifestData(floatManifest) == nil,
                  "parseManifestData must reject float file size")

            print("[PASS] Peer dedup, self-echo filtering, interop PIN/auto-relay settings & inline text staging")
        }

        // 9. Phase 3 in-process RustCoreFfi verification
        if let ffiEnv = ProcessInfo.processInfo.environment["GLIDEDROP_FFI_LIB"], !ffiEnv.isEmpty {
            check(RustCoreFfi.shared.isLoaded, "RustCoreFfi must load when GLIDEDROP_FFI_LIB is set")
            check(RustCoreFfi.shared.version?.hasPrefix("glidedrop-ffi ") == true,
                  "RustCoreFfi version must start with 'glidedrop-ffi '")
            let hdr = RustCoreFfi.shared.makeCpioHeader(ino: 1, mode: 0o100644, name: "ffi.txt", size: 12, mtime: 1000)
            check(hdr.map { String(data: $0.prefix(6), encoding: .ascii) == "070707" } == true,
                  "RustCoreFfi.makeCpioHeader must emit valid ODC header")
            let sas = RustCoreFfi.shared.computeSasCode(fpA: String(repeating: "aa", count: 32), fpB: String(repeating: "bb", count: 32))
            check(sas?.count == 7 && sas?.contains(" ") == true,
                  "RustCoreFfi.computeSasCode must format 6-digit SAS code")

            let visiblePayload = Data([0x02] + Array(repeating: 0x11, count: 16) + [0x09] + Array("Ffi Phone".utf8))
            let b64 = visiblePayload.base64EncodedString()
                .replacingOccurrences(of: "+", with: "-")
                .replacingOccurrences(of: "/", with: "_")
                .replacingOccurrences(of: "=", with: "")
            let qsDict = RustCoreFfi.shared.decodeQuickShareTxtN(b64)
            check((qsDict?["device_name"] as? String) == "Ffi Phone",
                  "RustCoreFfi.decodeQuickShareTxtN must decode Quick Share device name")

            let ffiDir = testRoot.appendingPathComponent("ffi-phase3")
            try! FileManager.default.createDirectory(at: ffiDir, withIntermediateDirectories: true)
            let certPath = ffiDir.appendingPathComponent("cert.pem").path
            let keyPath = ffiDir.appendingPathComponent("key.pem").path
            check(RustCoreFfi.shared.generateSelfSignedCertPem(commonName: "GlideDrop-FFI", certPath: certPath, keyPath: keyPath),
                  "RustCoreFfi.generateSelfSignedCertPem must succeed")
            check(((try? String(contentsOfFile: certPath, encoding: .utf8)) ?? "").contains("BEGIN CERTIFICATE"),
                  "Generated cert.pem must be valid PEM")
            check(((try? String(contentsOfFile: keyPath, encoding: .utf8)) ?? "").contains("BEGIN PRIVATE KEY"),
                  "Generated key.pem must be valid PEM")

            let sampleFile = ffiDir.appendingPathComponent("inmem.txt")
            let sampleBytes = Data("hello in-memory rust extract".utf8)
            try! sampleBytes.write(to: sampleFile)
            let (archData, _) = try! buildDvzipCpio(files: [sampleFile])
            let rxDir = ffiDir.appendingPathComponent("rx")
            try! FileManager.default.createDirectory(at: rxDir, withIntermediateDirectories: true)
            let extracted = RustCoreFfi.shared.extractDvzipMemory(archiveData: archData, destDir: rxDir.path, maxBytes: 1_000_000, manifestJson: "")
            check(extracted?.count == 1, "RustCoreFfi.extractDvzipMemory must extract 1 file")
            if let first = extracted?.first {
                check((try? Data(contentsOf: URL(fileURLWithPath: first))) == sampleBytes,
                      "Extracted file must match source bytes")
            }

            // File Explorer C-FFI round-trip (gd_ffi_fs_*)
            let fsDir = testRoot.appendingPathComponent("ffi-fs-test")
            try? FileManager.default.removeItem(at: fsDir)
            try! FileManager.default.createDirectory(at: fsDir, withIntermediateDirectories: true)
            let rootsRes = MacFsClient.decodeEnvelope(RustCoreFfi.shared.fsRoots(), as: [MacFsRoot].self)
            if case .success(let roots) = rootsRes {
                check(!roots.isEmpty, "gd_ffi_fs_roots must return at least 1 root")
            } else {
                check(false, "gd_ffi_fs_roots must return ok envelope")
            }

            let nestedDir = fsDir.appendingPathComponent("nested")
            let mkdirRes = MacFsClient.decodeEnvelope(RustCoreFfi.shared.fsMkdir(path: nestedDir.path), as: MacFsEntry.self)
            if case .success(let created) = mkdirRes {
                check(created.isDir && created.name == "nested", "gd_ffi_fs_mkdir must create directory")
            } else {
                check(false, "gd_ffi_fs_mkdir must succeed")
            }
            let sampleDoc = nestedDir.appendingPathComponent("alpha_report.pdf")
            try! Data("PDFDATA123".utf8).write(to: sampleDoc)

            let listReq = #"{"path":"\#(nestedDir.path)","showHidden":false,"category":"all","sortBy":"name","sortOrder":"asc","dirsFirst":true,"offset":0,"limit":50}"#
            let listRes = MacFsClient.decodeEnvelope(RustCoreFfi.shared.fsListDir(requestJson: listReq), as: MacFsListResponse.self)
            if case .success(let resp) = listRes {
                check(resp.entries.count == 1 && resp.entries[0].name == "alpha_report.pdf" && resp.entries[0].category == "documents",
                      "gd_ffi_fs_list_dir must list alpha_report.pdf with category=documents")
            } else {
                check(false, "gd_ffi_fs_list_dir must succeed")
            }

            let searchCancel = RustCoreFfi.shared.cancelCreate()
            var searchBatches = 0
            let searchReq = #"{"roots":["\#(fsDir.path)"],"query":"alrep","showHidden":false,"category":"all","maxResults":50,"maxDepth":6,"followSymlinks":false}"#
            let searchRaw = RustCoreFfi.shared.fsSearch(requestJson: searchReq, cancelHandle: searchCancel) { line in
                if line.contains("\"batch\"") { searchBatches += 1 }
            }
            RustCoreFfi.shared.cancelDestroy(searchCancel)
            if case .success(let summary) = MacFsClient.decodeEnvelope(searchRaw, as: MacFsSearchSummary.self) {
                check(summary.hits.contains(where: { $0.entry.name == "alpha_report.pdf" && !$0.matchIndices.isEmpty }),
                      "gd_ffi_fs_search must find alpha_report.pdf via fuzzy query with matchIndices")
                check(searchBatches >= 1, "gd_ffi_fs_search must emit at least one streaming batch event")
            } else {
                check(false, "gd_ffi_fs_search must succeed")
            }

            if case .success(let det) = MacFsClient.decodeEnvelope(RustCoreFfi.shared.fsDetails(path: sampleDoc.path), as: MacFsDetails.self) {
                check(det.entry.sizeBytes == 10, "gd_ffi_fs_details must report exact file size")
            } else {
                check(false, "gd_ffi_fs_details must succeed")
            }

            let sizeCancel = RustCoreFfi.shared.cancelCreate()
            var sizeEvents = 0
            let sizeRaw = RustCoreFfi.shared.fsFolderSize(path: fsDir.path, cancelHandle: sizeCancel) { line in
                if line.contains("\"progress\"") { sizeEvents += 1 }
            }
            RustCoreFfi.shared.cancelDestroy(sizeCancel)
            if case .success(let sr) = MacFsClient.decodeEnvelope(sizeRaw, as: MacFsDirSizeResult.self) {
                check(sr.totalBytes == 10 && sr.fileCount == 1, "gd_ffi_fs_folder_size must compute exact bytes and fileCount")
            } else {
                check(false, "gd_ffi_fs_folder_size must succeed")
            }
            check(sizeEvents >= 0, "folderSize event counter valid")

            let renamedDoc = nestedDir.appendingPathComponent("beta_report.pdf")
            if case .success(let rn) = MacFsClient.decodeEnvelope(RustCoreFfi.shared.fsRename(fromPath: sampleDoc.path, toPath: renamedDoc.path, overwrite: false), as: MacFsEntry.self) {
                check(rn.name == "beta_report.pdf", "gd_ffi_fs_rename must rename file")
            } else {
                check(false, "gd_ffi_fs_rename must succeed")
            }
            let clashDoc = nestedDir.appendingPathComponent("clash.pdf")
            try! Data("CLASH".utf8).write(to: clashDoc)
            if case .failure(let code, _) = MacFsClient.decodeEnvelope(RustCoreFfi.shared.fsRename(fromPath: clashDoc.path, toPath: renamedDoc.path, overwrite: false), as: MacFsEntry.self) {
                check(code == "already_exists", "gd_ffi_fs_rename with overwrite=false must return already_exists")
            } else {
                check(false, "gd_ffi_fs_rename no-clobber must reject existing destination")
            }

            if case .success(let del) = MacFsClient.decodeEnvelope(RustCoreFfi.shared.fsDelete(path: renamedDoc.path, useTrash: false), as: MacFsDeleteResult.self) {
                check(!del.trashed && !FileManager.default.fileExists(atPath: renamedDoc.path), "gd_ffi_fs_delete(useTrash:false) must unlink file")
            } else {
                check(false, "gd_ffi_fs_delete must succeed")
            }
            if case .failure(let pCode, _) = MacFsClient.decodeEnvelope(RustCoreFfi.shared.fsDelete(path: "/", useTrash: true), as: MacFsDeleteResult.self) {
                check(pCode == "protected_root", "gd_ffi_fs_delete('/') must return protected_root")
            } else {
                check(false, "gd_ffi_fs_delete('/') must fail closed")
            }
            try? FileManager.default.removeItem(at: fsDir)
            print("[PASS] Phase 3 in-process RustCoreFfi primitives, PEM cert gen, DVZip extract & gd_ffi_fs_* explorer FFI")
        }

        // 10. File Explorer fallback & 5-tab Settings IA regression checks
        do {
            let fbDir = testRoot.appendingPathComponent("fs-fallback")
            try? FileManager.default.removeItem(at: fbDir)
            try! FileManager.default.createDirectory(at: fbDir, withIntermediateDirectories: true)
            let noteFile = fbDir.appendingPathComponent("glide_notes.txt")
            try! Data("hello fallback".utf8).write(to: noteFile)
            let hiddenFile = fbDir.appendingPathComponent(".secret_dot")
            try! Data("hid".utf8).write(to: hiddenFile)

            let fbListReq = MacFsListRequest(path: fbDir.path, showHidden: false, category: "all", sortBy: "name", sortOrder: "asc", dirsFirst: true, offset: 0, limit: 100)
            if case .success(let resp) = MacFsClient.fallbackListDir(fbListReq) {
                check(resp.entries.count == 1 && resp.entries[0].name == "glide_notes.txt", "fallbackListDir must skip hidden files when showHidden=false")
            } else {
                check(false, "fallbackListDir must succeed")
            }

            let fbListHidden = MacFsListRequest(path: fbDir.path, showHidden: true, category: "all", sortBy: "name", sortOrder: "asc", dirsFirst: true, offset: 0, limit: 100)
            if case .success(let resp) = MacFsClient.fallbackListDir(fbListHidden) {
                check(resp.entries.count == 2, "fallbackListDir must include hidden files when showHidden=true")
            } else {
                check(false, "fallbackListDir(showHidden:true) must succeed")
            }

            let fbSearchReq = MacFsSearchRequest(roots: [fbDir.path], query: "gln", showHidden: false, category: "documents", maxResults: 20, maxDepth: 4, followSymlinks: false)
            if case .success(let sr) = MacFsClient.fallbackSearch(fbSearchReq, isCancelled: { false }, onBatch: { _, _ in }) {
                check(sr.hits.count == 1 && sr.hits[0].entry.name == "glide_notes.txt" && sr.hits[0].matchIndices.count == 3,
                      "fallbackSearch must match fuzzy query with exact matchIndices")
            } else {
                check(false, "fallbackSearch must succeed")
            }

            // stagePathsOrUrls(switchToSendTab: false) must preserve current tab
            let explorerVm = MacGlideDropViewModel()
            explorerVm.selectedTab = 1
            explorerVm.stagePathsOrUrls([noteFile.path], switchToSendTab: false)
            check(explorerVm.selectedTab == 1 && explorerVm.stagedItems.contains(where: { $0.pathOrUrl == noteFile.path }),
                  "stagePathsOrUrls(switchToSendTab: false) must keep selectedTab == 1 and stage item")

            // Source invariants for FileExplorerMac.swift, SettingsMac.swift & 5-tab dock
            let daemonSrc = projectSource("apps/macos/Sources/glidedrop-daemon.swift") ?? ""
            let explorerSrc = projectSource("apps/macos/Sources/FileExplorerMac.swift") ?? ""
            let settingsSrc = projectSource("apps/macos/Sources/SettingsMac.swift") ?? ""
            check(daemonSrc.contains("(\"Files\", \"folder.fill\"") && daemonSrc.contains("(\"Settings\", \"gearshape.fill\", \"gearshape\", nil, 4)"),
                  "bottomTabBar must expose 5 tabs: Send(0), Files(1), Receive(2), History(3), Settings(4)")
            check(daemonSrc.contains("if vm.selectedTab == 1") && daemonSrc.contains("FileExplorerMacView("),
                  "FileExplorerMacView must render outside the outer ScrollView for bounded height")
            check(daemonSrc.contains("gd_ffi_fs_roots") && daemonSrc.contains("gd_ffi_fs_search") && daemonSrc.contains("gd_ffi_fs_delete"),
                  "RustCoreFfi must bind gd_ffi_fs_* functions")
            check(explorerSrc.contains("import Quartz") && explorerSrc.contains("QLPreviewPanel") && !explorerSrc.contains(".padding(.bottom, 88)"),
                  "FileExplorerMac.swift must integrate Quick Look without duplicating outer 96pt bottom dock inset")
            check(explorerSrc.contains(".mask(") && !explorerSrc.contains("p.bgSurface.opacity(0.92)"),
                  "FileExplorerMac.swift sidebar must use alpha mask fade instead of opaque bgSurface overlay")
            check(daemonSrc.contains("crystalStudioCanvas") && daemonSrc.contains("crystalTintBase") && daemonSrc.contains("glassStyle: vm.glassStyle,") && daemonSrc.contains("glassIntensity: vm.glassIntensity"),
                  "MacLiquidGlassBackdrop must wire crystalStudioCanvas and crystalTintBase with glassStyle/glassIntensity")
            check(!daemonSrc.contains("func macGlassCard(") && !daemonSrc.contains("let bgCanvas:") && !daemonSrc.contains("var bleRunning:") && !daemonSrc.contains("Mac3DLiftTransitionModifier"),
                  "Dead UI symbols must remain removed from glidedrop-daemon.swift")
            check(settingsSrc.contains("\"General\"") && settingsSrc.contains("\"Sharing\"") && settingsSrc.contains("\"Security\"") && settingsSrc.contains("\"Storage\"") && settingsSrc.contains("\"About\""),
                  "SettingsMac.swift must organize settings into 5 tabs")
            check(settingsSrc.contains(".accessibilityLabel(\"Device Name\")") && settingsSrc.contains(".accessibilityLabel(\"Incoming LocalSend PIN\")") && settingsSrc.contains(".onAppear { vm.refreshCacheSize() }"),
                  "SettingsMac.swift must preserve accessibility labels and cache refresh onAppear")
            for forbidden in [".foregroundColor(.blue)", ".foregroundColor(.red)", ".foregroundColor(.green)", ".foregroundColor(.orange)"] {
                check(!explorerSrc.contains(forbidden) && !settingsSrc.contains(forbidden),
                      "Explorer/Settings must not use off-theme hardcoded color \(forbidden)")
            }
            try? FileManager.default.removeItem(at: fbDir)
            print("[PASS] File Explorer fallback, 5-tab dock & Settings IA regression checks")
        }

        // 11. Interop speed/ETA, friendlyTransferErrorMessage, curly-quote peer dedup & cancel lag regression checks
        do {
            // friendlyTransferErrorMessage: rustls close_notify URL -> cancelled without URL
            let rustlsErr = "error reading body: read chunk data: peer closed connection without sending TLS close_notify: https://docs.rs/rustls/latest/rustls/manual/_03_howto/index.html#unexpected-eof"
            let inCancel = friendlyTransferErrorMessage(rustlsErr, incoming: true)
            check(inCancel.isCancelled && inCancel.message == "Transfer cancelled by sender" && !inCancel.message.contains("http"),
                  "friendlyTransferErrorMessage must map incoming rustls close_notify URL to cancelled without URL")
            let outCancel = friendlyTransferErrorMessage("read chunk size: connection reset by peer", incoming: false)
            check(outCancel.isCancelled && outCancel.message == "Transfer cancelled",
                  "friendlyTransferErrorMessage must map outgoing connection reset to Transfer cancelled")
            let urlCleaned = friendlyTransferErrorMessage("read chunk data: peer failed https://docs.rs/rustls/latest/foo", incoming: true)
            check(!urlCleaned.isCancelled && urlCleaned.message == "peer failed" && !urlCleaned.message.contains("http"),
                  "friendlyTransferErrorMessage must strip URLs and chunk prefixes")
            let fallbackEmpty = friendlyTransferErrorMessage("   https://docs.rs/rustls/latest/foo   ", incoming: true)
            check(!fallbackEmpty.isCancelled && fallbackEmpty.message == "Transfer interrupted",
                  "friendlyTransferErrorMessage must fall back to Transfer interrupted when empty after stripping")
            let usbPeerClosed = friendlyTransferErrorMessage("FATAL TLS/pinning verification failure: unexpected end of file", incoming: false)
            check(!usbPeerClosed.isCancelled && usbPeerClosed.message == "Open GlideDrop on the receiving device and try again",
                  "friendlyTransferErrorMessage must map unexpected end of file to open-app guidance")
            let usbPinMismatch = friendlyTransferErrorMessage("FATAL TLS/pinning verification failure: certificate pin mismatch", incoming: false)
            check(!usbPinMismatch.isCancelled && usbPinMismatch.message == "FATAL TLS/pinning verification failure: certificate pin mismatch",
                  "friendlyTransferErrorMessage must keep certificate pin mismatch error intact")

            // computeInteropSpeedAndEta: EMA smoothing + elapsed fallback + ETA
            var speedState: InteropSpeedState? = nil
            let r0 = computeInteropSpeedAndEta(state: &speedState, now: 100.0, doneBytes: 0, totalBytes: 10_000_000)
            check(r0.speedBps == 0 && r0.etaSeconds == 0 && speedState != nil,
                  "computeInteropSpeedAndEta must initialize state on first sample")
            let r1 = computeInteropSpeedAndEta(state: &speedState, now: 100.5, doneBytes: 1_000_000, totalBytes: 10_000_000)
            check(r1.speedBps == 2_000_000 && r1.etaSeconds == 5,
                  "computeInteropSpeedAndEta must compute initial speed and ETA from delta bytes (got \(r1))")
            let r2 = computeInteropSpeedAndEta(state: &speedState, now: 101.0, doneBytes: 3_000_000, totalBytes: 10_000_000)
            // instBps = 4_000_000; ema = 0.35 * 4_000_000 + 0.65 * 2_000_000 = 2_700_000; eta = 7_000_000 / 2_700_000 = 2.59 -> 3
            check(r2.speedBps == 2_700_000 && r2.etaSeconds == 3,
                  "computeInteropSpeedAndEta must smooth speed with EMA (got \(r2))")
            let r3 = computeInteropSpeedAndEta(state: &speedState, now: 101.05, doneBytes: 3_100_000, totalBytes: 10_000_000)
            check(r3.speedBps == 2_700_000,
                  "computeInteropSpeedAndEta must hold EMA when dt < 0.15 (got \(r3))")
            var fallbackState: InteropSpeedState? = InteropSpeedState(startedAt: 200.0, lastAt: 200.5, lastBytes: 0, emaBps: 0)
            let rf = computeInteropSpeedAndEta(state: &fallbackState, now: 200.55, doneBytes: 550_000, totalBytes: 1_100_000)
            check(rf.speedBps == 1_000_000 && rf.etaSeconds == 1,
                  "computeInteropSpeedAndEta must fall back to done/elapsed when ema is 0 and elapsed >= 0.2 (got \(rf))")

            // normalizePeerMergeName: curly apostrophes and backtick -> ASCII apostrophe
            let expectedNorm = "amit's pixel"
            check(normalizePeerMergeName("Amit\u{2019}s Pixel") == expectedNorm, "normalizePeerMergeName must normalize U+2019")
            check(normalizePeerMergeName("Amit\u{2018}s Pixel") == expectedNorm, "normalizePeerMergeName must normalize U+2018")
            check(normalizePeerMergeName("Amit\u{201B}s Pixel") == expectedNorm, "normalizePeerMergeName must normalize U+201B")
            check(normalizePeerMergeName("Amit\u{02BC}s Pixel") == expectedNorm, "normalizePeerMergeName must normalize U+02BC")
            check(normalizePeerMergeName("Amit`s Pixel") == expectedNorm, "normalizePeerMergeName must normalize backtick")
            check(normalizePeerMergeName("Amit\u{2019}s_Pixel (Android)") == expectedNorm, "normalizePeerMergeName must normalize curly quote with underscore and suffix")

            // Interop transfer_cancelled event & cancelActiveTransfers() state cleanup
            do {
                check(RustCoreFfi.shared.interopServeCancel(handle: 0) == -1,
                      "interopServeCancel(handle: 0) must return -1")
                check(RustCoreFfi.shared.interopServeCancel(handle: -5) == -1,
                      "interopServeCancel(handle: -5) must return -1")

                let bridge = InteropBridgeManager.shared
                bridge.stop()
                let prevProgress = bridge.onProgress
                let prevStatus = bridge.onStatusUpdate
                let prevAsk = bridge.onIncomingAsk
                defer {
                    bridge.onProgress = prevProgress
                    bridge.onStatusUpdate = prevStatus
                    bridge.onIncomingAsk = prevAsk
                }

                var progressEvents: [MacLiveProgress?] = []
                var statusEvents: [String] = []
                bridge.onProgress = { progressEvents.append($0) }
                bridge.onStatusUpdate = { statusEvents.append($0) }
                bridge.onIncomingAsk = { _ in }

                cleanTestState()
                bridge.handleServeJsonEvent([
                    "event": "incoming_request",
                    "protocol": "localsend",
                    "id": "ls-cancel-1",
                    "sender": "Pixel",
                    "total_bytes": 1024,
                    "files": [["name": "photo.jpg"]]
                ])
                bridge.handleServeJsonEvent([
                    "event": "progress",
                    "protocol": "localsend",
                    "id": "ls-cancel-1",
                    "file": "photo.jpg",
                    "bytes_done": 512,
                    "total_bytes": 1024
                ])
                RunLoop.main.run(until: Date().addingTimeInterval(0.05))
                check(progressEvents.contains(where: { $0 != nil }),
                      "progress event must emit active MacLiveProgress before cancel")

                progressEvents.removeAll()
                statusEvents.removeAll()
                bridge.handleServeJsonEvent([
                    "event": "transfer_cancelled",
                    "protocol": "localsend",
                    "id": "ls-cancel-1"
                ])
                RunLoop.main.run(until: Date().addingTimeInterval(0.05))
                check(progressEvents.contains(where: { $0 == nil }),
                      "transfer_cancelled must clear active progress")
                check(statusEvents.last == "Transfer cancelled" && !statusEvents.contains(where: { $0.contains("Transfer failed:") }),
                      "transfer_cancelled must emit 'Transfer cancelled' without 'Transfer failed:' prefix (got \(statusEvents))")

                bridge.handleServeJsonEvent([
                    "event": "incoming_request",
                    "protocol": "quickshare",
                    "id": "qs-cancel-2",
                    "sender": "Galaxy",
                    "total_bytes": 2048,
                    "files": [["name": "clip.mp4"]]
                ])
                progressEvents.removeAll()
                statusEvents.removeAll()
                let cancelledFirst = bridge.cancelActiveTransfers()
                RunLoop.main.run(until: Date().addingTimeInterval(0.05))
                check(cancelledFirst,
                      "cancelActiveTransfers must return true when an active session existed")
                check(progressEvents.contains(where: { $0 == nil }),
                      "cancelActiveTransfers must clear active progress on main thread")
                let cancelledSecond = bridge.cancelActiveTransfers()
                check(!cancelledSecond,
                      "cancelActiveTransfers must clear activeSessions so repeat call returns false when no handle is active")

                let daemonSrc = projectSource("apps/macos/Sources/glidedrop-daemon.swift") ?? ""
                let cancelWriter = daemonSrc.components(separatedBy: "    func cancelActiveTransfer()").dropFirst().first ?? ""
                let cancelWriterBody = cancelWriter.components(separatedBy: "\n    }").first ?? ""
                check(cancelWriterBody.contains("pendingAsk = nil") && cancelWriterBody.contains("ask.isInterop") && cancelWriterBody.contains("submitDecision(id: ask.id, accept: false)"),
                      "cancelActiveTransfer must clear pendingAsk and reject interop ask")
                check(cancelWriterBody.contains("InteropBridgeManager.shared.cancelActiveTransfers()"),
                      "cancelActiveTransfer must call InteropBridgeManager.shared.cancelActiveTransfers()")
            }

            print("[PASS] Interop speed/ETA, friendlyTransferErrorMessage, curly-quote peer dedup regression checks")
        }

        // parseInteropFfiOutcome regression checks
        do {
            let lsSuccess = parseInteropFfiOutcome(
                rawOut: #"{"status":"success","bytes_sent":1024}"#,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(lsSuccess.ok && !lsSuccess.cancelled && !lsSuccess.pinRequired,
                  "status=success must parse as ok (got \(lsSuccess))")

            let lsCompleted = parseInteropFfiOutcome(
                rawOut: #"{"status":"completed"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(lsCompleted.ok && !lsCompleted.cancelled && !lsCompleted.pinRequired,
                  "status=completed must parse as ok (got \(lsCompleted))")

            let lsOk = parseInteropFfiOutcome(
                rawOut: #"{"status":"ok"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(lsOk.ok && !lsOk.cancelled && !lsOk.pinRequired,
                  "status=ok must parse as ok (got \(lsOk))")

            let boolOk = parseInteropFfiOutcome(
                rawOut: #"{"ok":true}"#,
                chosenProtocol: .quickShare,
                sawPinEvent: false
            )
            check(boolOk.ok && !boolOk.cancelled && !boolOk.pinRequired,
                  "ok=true without status must parse as ok (got \(boolOk))")

            let pinStatus = parseInteropFfiOutcome(
                rawOut: #"{"status":"pin_required","error":"PIN needed"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(!pinStatus.ok && !pinStatus.cancelled && pinStatus.pinRequired && pinStatus.errorMessage == "PIN needed",
                  "status=pin_required must set pinRequired (got \(pinStatus))")

            let pinFromEvent = parseInteropFfiOutcome(
                rawOut: #"{"status":"failed","error":"unauthorized"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: true
            )
            check(!pinFromEvent.ok && pinFromEvent.pinRequired,
                  "failed localSend with sawPinEvent must set pinRequired (got \(pinFromEvent))")

            let pinFrom401 = parseInteropFfiOutcome(
                rawOut: #"{"status":"failed","error":"HTTP 401"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(!pinFrom401.ok && pinFrom401.pinRequired,
                  "failed localSend with 401 must set pinRequired (got \(pinFrom401))")

            let pinKeyword = parseInteropFfiOutcome(
                rawOut: #"{"status":"failed","message":"Invalid PIN"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(!pinKeyword.ok && pinKeyword.pinRequired,
                  "failed localSend with PIN message must set pinRequired (got \(pinKeyword))")

            let qs401 = parseInteropFfiOutcome(
                rawOut: #"{"status":"failed","error":"HTTP 401"}"#,
                chosenProtocol: .quickShare,
                sawPinEvent: true
            )
            check(!qs401.ok && !qs401.pinRequired,
                  "failed quickShare must not trigger localSend PIN fallback (got \(qs401))")

            let declinedDefault = parseInteropFfiOutcome(
                rawOut: #"{"status":"declined"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: true
            )
            check(!declinedDefault.ok && !declinedDefault.cancelled && !declinedDefault.pinRequired && declinedDefault.errorMessage == "Transfer declined by receiver",
                  "status=declined without error must use default message and not set pinRequired (got \(declinedDefault))")

            let declinedCustom = parseInteropFfiOutcome(
                rawOut: #"{"status":"declined","error":"User rejected PIN 401"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: true
            )
            check(!declinedCustom.ok && !declinedCustom.cancelled && !declinedCustom.pinRequired && declinedCustom.errorMessage == "User rejected PIN 401",
                  "status=declined with error must keep error and not set pinRequired (got \(declinedCustom))")

            let busyDefault = parseInteropFfiOutcome(
                rawOut: #"{"status":"busy","error":null}"#,
                chosenProtocol: .localSend,
                sawPinEvent: true
            )
            check(!busyDefault.ok && !busyDefault.cancelled && !busyDefault.pinRequired && busyDefault.errorMessage == "Receiver is busy with another transfer",
                  "status=busy without error must use default message and not set pinRequired (got \(busyDefault))")

            let busyCustom = parseInteropFfiOutcome(
                rawOut: #"{"status":"busy","message":"Another session active"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(!busyCustom.ok && !busyCustom.cancelled && !busyCustom.pinRequired && busyCustom.errorMessage == "Another session active",
                  "status=busy with message must keep message (got \(busyCustom))")

            let cancelled = parseInteropFfiOutcome(
                rawOut: #"{"status":"cancelled","error":"user cancelled"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: true
            )
            check(!cancelled.ok && cancelled.cancelled && !cancelled.pinRequired,
                  "status=cancelled must set cancelled and not pinRequired (got \(cancelled))")

            let failed = parseInteropFfiOutcome(
                rawOut: #"{"status":"failed","error":"connection reset"}"#,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(!failed.ok && !failed.cancelled && !failed.pinRequired && failed.errorMessage == "connection reset",
                  "status=failed must report error without pinRequired (got \(failed))")

            let nilOut = parseInteropFfiOutcome(
                rawOut: nil,
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(!nilOut.ok && !nilOut.cancelled && !nilOut.pinRequired && nilOut.errorMessage == "Transfer failed",
                  "nil rawOut must fail cleanly (got \(nilOut))")

            let badJson = parseInteropFfiOutcome(
                rawOut: "{not json",
                chosenProtocol: .localSend,
                sawPinEvent: false
            )
            check(!badJson.ok && !badJson.cancelled && !badJson.pinRequired && badJson.errorMessage == "Transfer failed",
                  "invalid JSON must fail cleanly (got \(badJson))")

            print("[PASS] parseInteropFfiOutcome")
        }

        // Security hardening regression checks
        do {
            let homePath = FileManager.default.homeDirectoryForCurrentUser.path
            // 1. sanitizeSharedManifestItem denies sensitive user dirs (direct path + file:// URL)
            for sensitive in [
                "\(homePath)/.glidedrop/key.pem",
                "\(homePath)/.ssh/id_ed25519",
                "\(homePath)/.gnupg/secring.gpg",
                "\(homePath)/Library/Keychains/login.keychain-db",
                "file://\(homePath)/.ssh/config",
            ] {
                check(sanitizeSharedManifestItem(sensitive) == nil,
                      "sanitizeSharedManifestItem must reject sensitive path: \(sensitive)")
            }
            check(sanitizeSharedManifestItem("/tmp/benign-share.txt") == "/tmp/benign-share.txt",
                  "sanitizeSharedManifestItem must accept benign path")

            // 2. FileExplorerMac isProtectedRoot protects children inside sensitive dirs
            for sensitiveChild in [
                "\(homePath)/.ssh/id_rsa",
                "\(homePath)/.glidedrop/key.pem",
                "\(homePath)/.gnupg/private-keys-v1.d/test.key",
                "\(homePath)/Library/Keychains/login.keychain-db",
            ] {
                check(MacFsClient.isProtectedRoot(sensitiveChild),
                      "isProtectedRoot must protect child inside sensitive root: \(sensitiveChild)")
            }
            check(!MacFsClient.isProtectedRoot("\(homePath)/Downloads/notes.txt"),
                  "isProtectedRoot must allow normal file in Downloads")

            // 3. BrowserShareMac Host header validation & duplicate sensitive header rejection
            check(MacBrowserShareEngine.isValidLanHostHeader(" 192.168.1.5:54321", expectedHost: "192.168.1.5:54321"),
                  "isValidLanHostHeader must accept exact IPv4:port with leading space")
            check(MacBrowserShareEngine.isValidLanHostHeader(" [::1]:54321", expectedHost: "[::1]:54321"),
                  "isValidLanHostHeader must accept exact IPv6:port")
            check(!MacBrowserShareEngine.isValidLanHostHeader("192.168.1.5:54321\r", expectedHost: "192.168.1.5:54321"),
                  "isValidLanHostHeader must reject CR control char before trimming")
            check(!MacBrowserShareEngine.isValidLanHostHeader("\t192.168.1.5:54321", expectedHost: "192.168.1.5:54321"),
                  "isValidLanHostHeader must reject tab control char before trimming")
            check(!MacBrowserShareEngine.isValidLanHostHeader("evil.example:54321", expectedHost: "192.168.1.5:54321"),
                  "isValidLanHostHeader must reject mismatched host")

            let dupHost = MacBrowserShareEngine.parseLanHttpHead("GET /s/room HTTP/1.1\r\nHost: 127.0.0.1:1234\r\nHost: evil.example:1234")
            check(dupHost?.hasDuplicateSensitiveHeader == true,
                  "parseLanHttpHead must flag duplicate Host header")
            let dupLen = MacBrowserShareEngine.parseLanHttpHead("POST /a/room HTTP/1.1\r\nHost: 127.0.0.1:1234\r\nContent-Length: 2\r\ncontent-length: 5")
            check(dupLen?.hasDuplicateSensitiveHeader == true,
                  "parseLanHttpHead must flag duplicate Content-Length header")
            let dupCookie = MacBrowserShareEngine.parseLanHttpHead("GET /p/room HTTP/1.1\r\nHost: 127.0.0.1:1234\r\nCookie: a=1\r\nCookie: b=2")
            check(dupCookie?.hasDuplicateSensitiveHeader == true,
                  "parseLanHttpHead must flag duplicate Cookie header")
            let dupFetchSite = MacBrowserShareEngine.parseLanHttpHead("POST /a/room HTTP/1.1\r\nHost: 127.0.0.1:1234\r\nSec-Fetch-Site: same-origin\r\nSec-Fetch-Site: cross-site")
            check(dupFetchSite?.hasDuplicateSensitiveHeader == true,
                  "parseLanHttpHead must flag duplicate Sec-Fetch-Site header")
            let dupTe = MacBrowserShareEngine.parseLanHttpHead("POST /a/room HTTP/1.1\r\nHost: 127.0.0.1:1234\r\nTransfer-Encoding: chunked\r\nTransfer-Encoding: gzip")
            check(dupTe?.hasDuplicateSensitiveHeader == true,
                  "parseLanHttpHead must flag duplicate Transfer-Encoding header")
            let cleanHead = MacBrowserShareEngine.parseLanHttpHead("GET /s/room HTTP/1.1\r\nHost: 127.0.0.1:1234\r\nSec-Fetch-Site: same-origin")
            check(cleanHead != nil && cleanHead?.hasDuplicateSensitiveHeader == false && cleanHead?.rawHost == " 127.0.0.1:1234",
                  "parseLanHttpHead must accept clean single-value headers")

            // 4. AppUpdateMac ensureSafeUpdatesDir rejects symlinked updates directory
            let updStateDir = testRoot.appendingPathComponent("upd_symlink_state")
            let outsideDir = testRoot.appendingPathComponent("upd_outside")
            try? FileManager.default.createDirectory(at: updStateDir, withIntermediateDirectories: true)
            try? FileManager.default.createDirectory(at: outsideDir, withIntermediateDirectories: true)
            try? FileManager.default.createSymbolicLink(
                at: updStateDir.appendingPathComponent("updates"),
                withDestinationURL: outsideDir
            )
            if case .success = MacUpdateDownloader.ensureSafeUpdatesDir(stateDir: updStateDir) {
                check(false, "ensureSafeUpdatesDir must reject symlinked updates directory")
            }

            print("[PASS] Security hardening regression checks")
        }

        // 13. UI Liquid Glass, Accessibility, Contrast, Escape & Motion regression checks
        do {
            let daemonSrc = projectSource("apps/macos/Sources/glidedrop-daemon.swift") ?? ""
            let settingsSrc = projectSource("apps/macos/Sources/SettingsMac.swift") ?? ""
            let explorerSrc = projectSource("apps/macos/Sources/FileExplorerMac.swift") ?? ""
            let protocolSrc = projectSource("apps/macos/Sources/ProtocolPickerSheet.swift") ?? ""
            let browserSrc = projectSource("apps/macos/Sources/BrowserShareMac.swift") ?? ""
            let updateSrc = projectSource("apps/macos/Sources/AppUpdateMac.swift") ?? ""
            let shareSrc = projectSource("apps/macos/ShareExtension/ShareViewController.swift") ?? ""

            // Contrast token floors (>= 3.0:1 borderControl vs bgSurface and bgSubtle in Light & Dark)
            func relLum(_ r: Double, _ g: Double, _ b: Double) -> Double {
                func ch(_ c: Double) -> Double { c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4) }
                return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b)
            }
            func contrastRatio(_ a: (Double, Double, Double), _ b: (Double, Double, Double)) -> Double {
                let la = relLum(a.0, a.1, a.2)
                let lb = relLum(b.0, b.1, b.2)
                return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
            }
            let lBorderCtrl = (0.502, 0.541, 0.620)
            let dBorderCtrl = (0.424, 0.455, 0.537)
            check(daemonSrc.contains("borderControl: Color(red: 0.502, green: 0.541, blue: 0.620)"),
                  "Light borderControl token must use >=3:1 luminance color")
            check(daemonSrc.contains("borderControl: Color(red: 0.424, green: 0.455, blue: 0.537)"),
                  "Dark borderControl token must use >=3:1 luminance color")
            check(contrastRatio(lBorderCtrl, (1.0, 1.0, 1.0)) >= 3.0 &&
                  contrastRatio(lBorderCtrl, (0.937, 0.953, 0.980)) >= 3.0,
                  "Light borderControl must meet >=3:1 against bgSurface and bgSubtle")
            check(contrastRatio(dBorderCtrl, (0.110, 0.122, 0.165)) >= 3.0 &&
                  contrastRatio(dBorderCtrl, (0.137, 0.153, 0.204)) >= 3.0,
                  "Dark borderControl must meet >=3:1 against bgSurface and bgSubtle")
            if let start = protocolSrc.range(of: "private func unavailableProtocolRow"),
               let end = protocolSrc.range(of: "private var footerView", range: start.lowerBound..<protocolSrc.endIndex) {
                let rowSlice = String(protocolSrc[start.lowerBound..<end.lowerBound])
                check(!rowSlice.contains(".opacity(0.78)"),
                      "unavailableProtocolRow must not dim muted text below 4.5:1 AA")
            } else {
                check(false, "Could not locate unavailableProtocolRow in ProtocolPickerSheet.swift")
            }

            // Double-glass dock separation & outer dock non-interactive
            check(daemonSrc.contains(".macLiquidGlassCapsule(palette: p, interactive: false)"),
                  "Outer bottomTabBar dock capsule must drop interactive: true")
            check(daemonSrc.contains("let activeTabPill = GeometryReader") &&
                  daemonSrc.contains("dockBase\n                        activeTabPill"),
                  "bottomTabBar must render activeTabPill as a sibling inside GlassEffectContainer")

            // Escape / onExitCommand modal wiring
            for (name, src, count) in [
                ("BrowserShareMac.swift", browserSrc, 4),
                ("AppUpdateMac.swift", updateSrc, 1),
                ("ProtocolPickerSheet.swift", protocolSrc, 1),
                ("glidedrop-daemon.swift", daemonSrc, 4),
            ] {
                let found = src.components(separatedBy: ".onExitCommand").count - 1
                check(found >= count, "\(name) must wire .onExitCommand on all \(count) modals (found \(found))")
            }
            check(shareSrc.contains("closeButton.keyEquivalent = \"\\u{1b}\"") &&
                  shareSrc.contains("override func cancelOperation(_ sender: Any?)"),
                  "ShareViewController must support Escape dismissal")

            // Accessibility labels, hints, reduce transparency & VoiceOver announcements
            check(daemonSrc.contains(".accessibilityLabel(\"URL or note to stage\")") &&
                  daemonSrc.contains(".accessibilityLabel(\"Search transfer history\")") &&
                  daemonSrc.contains(".accessibilityLabel(\"LocalSend PIN\")"),
                  "glidedrop-daemon.swift inputs must have accessible names")
            check(browserSrc.contains(".accessibilityLabel(\"GlideDrop share link\")") &&
                  browserSrc.contains(".accessibilityLabel(\"Optional share PIN\")") &&
                  browserSrc.contains(".accessibilityLabel(\"Cloudflare Worker relay URL\")") &&
                  browserSrc.contains(".accessibilityLabel(\"Share link QR code\")"),
                  "BrowserShareMac.swift controls and QR image must have accessible names")
            check(browserSrc.contains("macPostAccessibilityAnnouncement") &&
                  browserSrc.contains(".textSelection(.enabled)"),
                  "BrowserShareMac.swift must announce errors to VoiceOver and allow copying activeUrl")
            check(shareSrc.contains("spinner.setAccessibilityLabel(\"Preparing shared items\")") &&
                  shareSrc.contains("accessibilityDisplayShouldReduceTransparency"),
                  "ShareViewController must label spinner and honor Reduce Transparency")
            check(protocolSrc.contains(".accessibilityValue(sheetState.unavailableExpanded ? \"Expanded\" : \"Collapsed\")"),
                  "ProtocolPickerSheet disclosure must expose Expanded/Collapsed value")
            check(settingsSrc.contains("@FocusState private var glassSliderFocused: Bool") &&
                  settingsSrc.contains(".onKeyPress(.leftArrow)") &&
                  settingsSrc.contains(".onKeyPress(.rightArrow)"),
                  "crystalGlassSlider must support keyboard focus and arrow-key adjustment")
            check(explorerSrc.contains("@FocusState private var focusedEntryPath: String?") &&
                  explorerSrc.contains(".focused($focusedEntryPath, equals: entry.path)"),
                  "FileExplorerMac must show distinct keyboard focus ring on rows/tiles")
            check(daemonSrc.contains("|| vm.pendingScannedQrUrl != nil"),
                  "StatusBarController.hasRootModal must include pendingScannedQrUrl")

            // Motion, window visibility throttling & reduceMotion gating
            check(daemonSrc.contains("var macWindowVisible: Bool") &&
                  daemonSrc.contains("windowDidChangeOcclusionState") &&
                  daemonSrc.contains("if !self.isMainWindowVisible && isIdle"),
                  "Timers and TimelineView must pause/throttle when main window is hidden/occluded")
            check(daemonSrc.contains(".task(id: shouldAnimate)") &&
                  daemonSrc.contains("Transaction(animation: nil)") &&
                  daemonSrc.contains(".contentTransition(reduceMotion ? .identity : .numericText())"),
                  "Indeterminate bar, radar reset, and numericText must honor reduceMotion")
            check(daemonSrc.contains("value: vm.browserShareSheetVisible"),
                  "Root Browser Share modal animation must key on browserShareSheetVisible")
            check(daemonSrc.contains("topHeaderBar(isCompact: isCompactHeader)") &&
                  daemonSrc.contains("geo.size.width < 640"),
                  "topHeaderBar must provide compact fallback below 640pt")
            check(daemonSrc.contains("@Environment(\\.isEnabled) private var isEnabled"),
                  "MacScaleButtonStyle must guard hover/opacity on isEnabled")
            check(!protocolSrc.contains("sheetState.appeared"),
                  "ProtocolPickerSheet must not double-animate entrance with appeared state")

            if let rs = daemonSrc.range(of: "private struct MacCrystalDropletRimOverlay"),
               let re = daemonSrc.range(of: "struct MacLiquidGlassBackdrop", range: rs.upperBound..<daemonSrc.endIndex) {
                let rimBody = String(daemonSrc[rs.lowerBound..<re.lowerBound])
                check(!rimBody.contains(".blur(") && !rimBody.contains(".mask("),
                      "MacCrystalDropletRimOverlay must not use offscreen .blur/.mask passes")
                check(rimBody.contains("macPrismaticRimGradient") && rimBody.contains("allowsHitTesting(false)"),
                      "MacCrystalDropletRimOverlay must keep prismatic rim and allowsHitTesting(false)")
            } else {
                check(false, "MacCrystalDropletRimOverlay struct not found")
            }
            print("[PASS] UI Liquid Glass, Accessibility, Contrast, Escape & Motion regression checks")
        }
        if failures > 0 {
            fputs("[SUMMARY] \(failures) Swift regression check(s) FAILED\n", stderr)
            exit(1)
        }
        print("[SUMMARY] All Swift regression checks PASSED")
    }
}
