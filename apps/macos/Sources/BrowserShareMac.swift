import Foundation
import AppKit
import SwiftUI
import CoreImage
import CryptoKit
import Network
import Security
import zlib

let MAC_DEFAULT_RELAY_URL = "https://glidedrop-relay.ajak4405.workers.dev"
let MAC_DEFAULT_WEB_RECEIVER_URL = "https://jakharamit44.github.io/glidedrop/receive"
private let MAC_RELAY_CHUNK_BYTES = 524_288
private let MAC_LAN_COOKIE_NAME = "__Host-gd"

struct MacBrowserShareState: Equatable {
    var active: Bool
    var roomId: String
    var localUrl: String
    var localCertPin: String
    var wanUrl: String
    var relayConfigured: Bool
    var relayStatus: String
    var statusText: String
    var errorText: String?
    var fileCount: Int
    var totalBytes: Int64
    var bytesSent: Int64
    var speedBytesPerSec: Int64
    var connectedBrowsers: Int
}

private struct MacShareFileEntry {
    let index: Int
    let name: String
    let url: URL
    let size: Int64
    let chunkCount: Int
}

func normalizeMacRelayUrl(_ raw: String) -> String? {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    guard !trimmed.isEmpty, let comps = URLComponents(string: trimmed),
          let scheme = comps.scheme?.lowercased(),
          let host = comps.host, !host.isEmpty else {
        return nil
    }
    let isLoopback = (host == "localhost" || host == "127.0.0.1")
    let outScheme: String
    if scheme == "wss" || scheme == "https" {
        outScheme = "wss"
    } else if (scheme == "ws" || scheme == "http") && isLoopback {
        outScheme = "ws"
    } else {
        return nil
    }
    let portPart = comps.port.map { ":\($0)" } ?? ""
    let pathPart = comps.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    let fullPath = pathPart.isEmpty ? "" : "/\(pathPart)"
    return "\(outScheme)://\(host)\(portPart)\(fullPath)"
}

private func macRandomBytes(_ count: Int) -> Data {
    var bytes = [UInt8](repeating: 0, count: count)
    _ = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
    return Data(bytes)
}

private func macRandomHex(_ byteCount: Int) -> String {
    macRandomBytes(byteCount).map { String(format: "%02x", $0) }.joined()
}

private func macHexToData(_ hex: String) -> Data {
    var data = Data()
    var idx = hex.startIndex
    while idx < hex.endIndex {
        let next = hex.index(idx, offsetBy: 2, limitedBy: hex.endIndex) ?? hex.endIndex
        if next > idx, let byte = UInt8(hex[idx..<next], radix: 16) {
            data.append(byte)
        }
        idx = next
    }
    return data
}

private func macB64UrlEncode(_ data: Data) -> String {
    data.base64EncodedString()
        .replacingOccurrences(of: "+", with: "-")
        .replacingOccurrences(of: "/", with: "_")
        .replacingOccurrences(of: "=", with: "")
}

private func macB64UrlDecode(_ s: String) -> Data? {
    var b64 = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
    let rem = b64.count % 4
    if rem > 0 { b64 += String(repeating: "=", count: 4 - rem) }
    return Data(base64Encoded: b64)
}

private func macConstTimeEqual(_ a: Data, _ b: Data) -> Bool {
    guard a.count == b.count else { return false }
    var diff: UInt8 = 0
    for i in 0..<a.count { diff |= a[i] ^ b[i] }
    return diff == 0
}

private func macSafeShareFileName(_ raw: String) -> String {
    let base = (raw as NSString).lastPathComponent
    let cleaned = base.replacingOccurrences(of: "/", with: "_")
        .replacingOccurrences(of: "\\", with: "_")
        .trimmingCharacters(in: .whitespacesAndNewlines)
    return cleaned.isEmpty ? "glidedrop_file" : cleaned
}

private func macDetectPrimaryLanIpv4() -> String? {
    var ifaddr: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return nil }
    defer { freeifaddrs(ifaddr) }
    var fallback: String? = nil
    var ptr: UnsafeMutablePointer<ifaddrs>? = first
    while let cur = ptr {
        let flags = Int32(cur.pointee.ifa_flags)
        let isUp = (flags & IFF_UP) != 0
        let isLoop = (flags & IFF_LOOPBACK) != 0
        let isP2P = (flags & IFF_POINTOPOINT) != 0
        if isUp && !isLoop && !isP2P, let addr = cur.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) {
            let name = String(cString: cur.pointee.ifa_name)
            if !name.hasPrefix("utun") && !name.hasPrefix("awdl") && !name.hasPrefix("llw") {
                var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                    let ip = String(cString: host)
                    if ip.hasPrefix("192.168.") || ip.hasPrefix("10.") || ip.hasPrefix("172.") {
                        return ip
                    }
                    if fallback == nil && !ip.hasPrefix("169.254.") {
                        fallback = ip
                    }
                }
            }
        }
        ptr = cur.pointee.ifa_next
    }
    return fallback
}

private func macEscapeHtml(_ s: String) -> String {
    var out = ""
    for ch in s {
        switch ch {
        case "&": out += "&amp;"
        case "<": out += "&lt;"
        case ">": out += "&gt;"
        case "\"": out += "&quot;"
        case "'": out += "&#39;"
        default: out.append(ch)
        }
    }
    return out
}

final class MacBrowserShareEngine: NSObject {
    private let queue = DispatchQueue(label: "io.github.jakharamit44.glidedrop.browsershare", qos: .userInitiated)
    private var sessionGen: Int = 0
    private var listener: NWListener?
    private var wsTask: URLSessionWebSocketTask?
    private var pingTimer: DispatchSourceTimer?
    private var onState: ((MacBrowserShareState?) -> Void)?

    private var curState: MacBrowserShareState?
    private var curRoomId: String = ""
    private var curRoomPrefix8 = Data()
    private var curSenderName: String = ""
    private var curFiles: [MacShareFileEntry] = []
    private var curTotalBytes: Int64 = 0
    private var curEncKey = SymmetricKey(size: .bits256)
    private var curAuthKey = SymmetricKey(size: .bits256)
    private var curRelayUrl: String = ""
    private var curSenderToken: String = ""

    private var lanNonces: [String: Date] = [:]
    private var lanSessions: Set<String> = []
    private var relayChallenges: [String: String] = [:]
    private var relayAuthFailures: [String: Int] = [:]
    private var verifiedRelayClients: Set<String> = []
    private var relayReconnectAttempt: Int = 0
    private var fileHandles: [Int: FileHandle] = [:]
    private var relaySentBytes: Int64 = 0
    private var relayStartTime: Date?
    private var localStartTime: Date?
    private var localSentBytes: Int64 = 0
    private var lastEmitTime: TimeInterval = 0

    func start(
        stagedItems: [MacStagedItem],
        senderName: String,
        relayWorkerUrl: String,
        onStateChanged: @escaping (MacBrowserShareState?) -> Void
    ) {
        queue.async {
            self.stopInternal()
            self.onState = onStateChanged

            let resolved = self.resolveStagedFiles(stagedItems)
            if resolved.isEmpty {
                DispatchQueue.main.async { onStateChanged(nil) }
                return
            }

            self.sessionGen += 1
            let gen = self.sessionGen
            let roomData = macRandomBytes(16)
            let roomId = roomData.map { String(format: "%02x", $0) }.joined()
            let keyData = macRandomBytes(32)
            let keyB64 = macB64UrlEncode(keyData)
            let encDigest = SHA256.hash(data: Data("glidedrop-enc-v1:".utf8) + keyData)
            let authDigest = SHA256.hash(data: Data("glidedrop-auth-v1:".utf8) + keyData)

            self.curRoomId = roomId
            self.curRoomPrefix8 = roomData.prefix(8)
            self.curSenderName = senderName
            self.curFiles = resolved
            self.curTotalBytes = resolved.reduce(0) { $0 + $1.size }
            self.curEncKey = SymmetricKey(data: Data(encDigest))
            self.curAuthKey = SymmetricKey(data: Data(authDigest))
            self.curSenderToken = macRandomHex(16)
            self.relaySentBytes = 0
            self.localSentBytes = 0
            self.relayStartTime = nil
            self.localStartTime = nil

            let lanIp = macDetectPrimaryLanIpv4() ?? "127.0.0.1"
            let normalizedRelay = normalizeMacRelayUrl(relayWorkerUrl)
            self.curRelayUrl = normalizedRelay ?? ""
            let wanUrl: String
            if let r = normalizedRelay {
                var allowed = CharacterSet.alphanumerics
                allowed.insert(charactersIn: "-._~")
                let encW = r.addingPercentEncoding(withAllowedCharacters: allowed) ?? r
                wanUrl = "\(MAC_DEFAULT_WEB_RECEIVER_URL)#r=\(roomId)&k=\(keyB64)&w=\(encW)"
            } else {
                wanUrl = ""
            }

            let tlsSetup = self.startLocalTlsListener(gen: gen, lanIp: lanIp, roomId: roomId, keyB64: keyB64)
            let initial = MacBrowserShareState(
                active: true,
                roomId: roomId,
                localUrl: tlsSetup?.localUrl ?? "",
                localCertPin: tlsSetup?.shortPin ?? "",
                wanUrl: wanUrl,
                relayConfigured: normalizedRelay != nil,
                relayStatus: normalizedRelay != nil ? "Connecting encrypted relay…" : "Local TLS ready",
                statusText: "Waiting for QR scan / browser…",
                errorText: nil,
                fileCount: resolved.count,
                totalBytes: self.curTotalBytes,
                bytesSent: 0,
                speedBytesPerSec: 0,
                connectedBrowsers: 0
            )
            self.curState = initial
            self.emitState(gen)

            if let relayBase = normalizedRelay {
                self.connectCloudflareRelay(gen: gen, relayBase: relayBase, roomId: roomId)
            }
        }
    }

    func stop() {
        queue.async {
            self.stopInternal()
            let cb = self.onState
            DispatchQueue.main.async { cb?(nil) }
        }
    }

    private func stopInternal() {
        sessionGen += 1
        listener?.cancel()
        listener = nil
        pingTimer?.cancel()
        pingTimer = nil
        wsTask?.cancel(with: .normalClosure, reason: nil)
        wsTask = nil
        for (_, fh) in fileHandles { try? fh.close() }
        fileHandles.removeAll()
        lanNonces.removeAll()
        lanSessions.removeAll()
        relayChallenges.removeAll()
        relayAuthFailures.removeAll()
        verifiedRelayClients.removeAll()
        relayReconnectAttempt = 0
        curState = nil
    }

    private func emitState(_ gen: Int) {
        guard sessionGen == gen, let st = curState, let cb = onState else { return }
        DispatchQueue.main.async { cb(st) }
    }

    private func resolveStagedFiles(_ items: [MacStagedItem]) -> [MacShareFileEntry] {
        var out: [MacShareFileEntry] = []
        let fm = FileManager.default
        for item in items {
            if item.isUrl { continue }
            let url = URL(fileURLWithPath: item.pathOrUrl)
            var isDir: ObjCBool = false
            guard fm.fileExists(atPath: url.path, isDirectory: &isDir) else { continue }
            if isDir.boolValue {
                if let en = fm.enumerator(at: url, includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey], options: [.skipsHiddenFiles]) {
                    for case let child as URL in en {
                        guard let rv = try? child.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]),
                              rv.isSymbolicLink != true,
                              rv.isRegularFile == true else { continue }
                        let sz = Int64(rv.fileSize ?? 0)
                        let cc = sz <= 0 ? 0 : Int((sz + Int64(MAC_RELAY_CHUNK_BYTES) - 1) / Int64(MAC_RELAY_CHUNK_BYTES))
                        out.append(MacShareFileEntry(index: out.count, name: macSafeShareFileName(child.lastPathComponent), url: child, size: sz, chunkCount: cc))
                    }
                }
            } else if let attrs = try? fm.attributesOfItem(atPath: url.path) {
                let sz = (attrs[.size] as? NSNumber)?.int64Value ?? item.sizeBytes
                let cc = sz <= 0 ? 0 : Int((sz + Int64(MAC_RELAY_CHUNK_BYTES) - 1) / Int64(MAC_RELAY_CHUNK_BYTES))
                out.append(MacShareFileEntry(index: out.count, name: macSafeShareFileName(item.name), url: url, size: sz, chunkCount: cc))
            }
        }
        return out
    }

    // MARK: - Same Wi-Fi HTTPS (TLS 1.3 + IP SAN + HMAC Cookie Lock)

    private func createEphemeralIdentity(lanIp: String) -> (SecIdentity, String)? {
        let tmp = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("gd-lan-tls-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: tmp, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        defer { try? FileManager.default.removeItem(at: tmp) }

        let keyPath = tmp.appendingPathComponent("k.pem").path
        let certPath = tmp.appendingPathComponent("c.pem").path
        let p12Path = tmp.appendingPathComponent("id.p12").path
        let p12Pass = macRandomHex(12)

        func runOss(_ args: [String]) -> Bool {
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
            p.arguments = args
            p.standardOutput = Pipe()
            p.standardError = Pipe()
            guard (try? p.run()) != nil else { return false }
            p.waitUntilExit()
            return p.terminationStatus == 0
        }

        guard runOss(["ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", keyPath]),
              runOss(["req", "-new", "-x509", "-key", keyPath, "-out", certPath, "-days", "7",
                      "-subj", "/CN=\(lanIp)", "-addext", "subjectAltName=IP:\(lanIp)"]),
              runOss(["pkcs12", "-export", "-inkey", keyPath, "-in", certPath, "-out", p12Path, "-passout", "pass:\(p12Pass)"]),
              let p12Data = try? Data(contentsOf: URL(fileURLWithPath: p12Path)) else {
            return nil
        }

        var items: CFArray?
        let opts = [kSecImportExportPassphrase as String: p12Pass] as CFDictionary
        guard SecPKCS12Import(p12Data as CFData, opts, &items) == errSecSuccess,
              let list = items as? [[String: Any]],
              let first = list.first,
              let rawId = first[kSecImportItemIdentity as String] else {
            return nil
        }
        let secId = rawId as! SecIdentity
        var certRef: SecCertificate?
        SecIdentityCopyCertificate(secId, &certRef)
        var shortPin = "Ephemeral"
        if let cert = certRef {
            let der = SecCertificateCopyData(cert) as Data
            let fp = SHA256.hash(data: der).map { String(format: "%02X", $0) }.joined()
            let p12 = String(fp.prefix(12))
            shortPin = stride(from: 0, to: p12.count, by: 4).map {
                let start = p12.index(p12.startIndex, offsetBy: $0)
                let end = p12.index(start, offsetBy: min(4, p12.count - $0))
                return String(p12[start..<end])
            }.joined(separator: "-")
        }
        return (secId, shortPin)
    }

    private func startLocalTlsListener(gen: Int, lanIp: String, roomId: String, keyB64: String) -> (localUrl: String, shortPin: String)? {
        guard let (identity, shortPin) = createEphemeralIdentity(lanIp: lanIp),
              let secId = sec_identity_create(identity) else {
            return nil
        }
        let tlsOpts = NWProtocolTLS.Options()
        sec_protocol_options_set_local_identity(tlsOpts.securityProtocolOptions, secId)
        sec_protocol_options_set_min_tls_protocol_version(tlsOpts.securityProtocolOptions, .TLSv12)
        sec_protocol_options_set_max_tls_protocol_version(tlsOpts.securityProtocolOptions, .TLSv13)
        let params = NWParameters(tls: tlsOpts, tcp: .init())
        params.allowLocalEndpointReuse = true

        guard let nwListener = try? NWListener(using: params, on: .any) else { return nil }
        let readySem = DispatchSemaphore(value: 0)
        var boundPort: UInt16 = 0
        nwListener.stateUpdateHandler = { state in
            if case .ready = state {
                boundPort = nwListener.port?.rawValue ?? 0
                readySem.signal()
            } else if case .failed = state {
                readySem.signal()
            }
        }
        nwListener.newConnectionHandler = { [weak self] conn in
            self?.handleLanConnection(conn, gen: gen, roomId: roomId)
        }
        nwListener.start(queue: queue)
        _ = readySem.wait(timeout: .now() + 3.0)
        guard boundPort > 0 else {
            nwListener.cancel()
            return nil
        }
        self.listener = nwListener
        let formattedHost = lanIp.contains(":") ? "[\(lanIp)]" : lanIp
        return ("https://\(formattedHost):\(boundPort)/s/\(roomId)#k=\(keyB64)", shortPin)
    }

    private func handleLanConnection(_ conn: NWConnection, gen: Int, roomId: String) {
        conn.start(queue: queue)
        readHttpRequest(from: conn, buffer: Data()) { [weak self] head, body in
            guard let self = self, self.sessionGen == gen, let head = head else {
                conn.cancel()
                return
            }
            self.routeLanHttpRequest(conn: conn, gen: gen, roomId: roomId, head: head, body: body)
        }
    }

    private struct HttpHead {
        let method: String
        let path: String
        let headers: [String: String]
    }

    private func readHttpRequest(from conn: NWConnection, buffer: Data, completion: @escaping (HttpHead?, Data) -> Void) {
        if let range = buffer.range(of: Data("\r\n\r\n".utf8)) {
            let headData = buffer.subdata(in: 0..<range.lowerBound)
            let rest = buffer.subdata(in: range.upperBound..<buffer.count)
            guard let headStr = String(data: headData, encoding: .utf8) else {
                completion(nil, Data()); return
            }
            let lines = headStr.components(separatedBy: "\r\n")
            guard let reqLine = lines.first else { completion(nil, Data()); return }
            let parts = reqLine.split(separator: " ", maxSplits: 2)
            guard parts.count >= 2 else { completion(nil, Data()); return }
            var hdrs: [String: String] = [:]
            for line in lines.dropFirst() {
                if let c = line.firstIndex(of: ":") {
                    let k = line[..<c].trimmingCharacters(in: .whitespaces).lowercased()
                    let v = line[line.index(after: c)...].trimmingCharacters(in: .whitespaces)
                    hdrs[k] = v
                }
            }
            let contentLen = min(32_768, max(0, Int(hdrs["content-length"] ?? "0") ?? 0))
            let head = HttpHead(method: String(parts[0]), path: String(parts[1]).components(separatedBy: "?").first ?? "/", headers: hdrs)
            if rest.count >= contentLen {
                completion(head, rest.prefix(contentLen))
            } else {
                readFixedBody(conn: conn, head: head, accumulated: rest, needed: contentLen, completion: completion)
            }
            return
        }
        if buffer.count > 32_768 { completion(nil, Data()); return }
        conn.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { data, _, isComplete, err in
            if err != nil || (isComplete && (data == nil || data!.isEmpty)) {
                completion(nil, Data()); return
            }
            var next = buffer
            if let d = data { next.append(d) }
            self.readHttpRequest(from: conn, buffer: next, completion: completion)
        }
    }

    private func readFixedBody(conn: NWConnection, head: HttpHead, accumulated: Data, needed: Int, completion: @escaping (HttpHead?, Data) -> Void) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: max(1, needed - accumulated.count)) { data, _, isComplete, err in
            if err != nil { completion(nil, Data()); return }
            var next = accumulated
            if let d = data { next.append(d) }
            if next.count >= needed || isComplete {
                completion(head, next.prefix(needed))
            } else {
                self.readFixedBody(conn: conn, head: head, accumulated: next, needed: needed, completion: completion)
            }
        }
    }

    private func sendHttp(conn: NWConnection, code: Int, reason: String, contentType: String, body: Data, extraHeaders: [String: String] = [:]) {
        var hdr = "HTTP/1.1 \(code) \(reason)\r\nContent-Type: \(contentType)\r\nContent-Length: \(body.count)\r\nCache-Control: no-store\r\n"
        for (k, v) in extraHeaders { hdr += "\(k): \(v)\r\n" }
        hdr += "Connection: close\r\n\r\n"
        var out = Data(hdr.utf8)
        out.append(body)
        conn.send(content: out, completion: .contentProcessed { _ in conn.cancel() })
    }

    private func routeLanHttpRequest(conn: NWConnection, gen: Int, roomId: String, head: HttpHead, body: Data) {
        if (head.method == "GET" || head.method == "HEAD") && head.path == "/s/\(roomId)" {
            let now = Date()
            lanNonces = lanNonces.filter { $0.value > now }
            if lanNonces.count > 32 { lanNonces.removeAll() }
            let nonce = macRandomHex(16)
            lanNonces[nonce] = now.addingTimeInterval(300)
            let html = buildMacLocalGateHtml(senderName: curSenderName, roomId: roomId, nonceHex: nonce, fileCount: curFiles.count, totalBytes: curTotalBytes)
            sendHttp(conn: conn, code: 200, reason: "OK", contentType: "text/html; charset=utf-8", body: head.method == "HEAD" ? Data() : Data(html.utf8))
            return
        }

        if head.method == "POST" && head.path == "/a/\(roomId)" {
            guard let obj = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any],
                  let nonce = obj["nonce"] as? String,
                  let proofStr = obj["proof"] as? String,
                  let exp = lanNonces.removeValue(forKey: nonce), exp > Date(),
                  let providedSig = macB64UrlDecode(proofStr) else {
                sendHttp(conn: conn, code: 401, reason: "Unauthorized", contentType: "application/json", body: Data("{\"ok\":false}".utf8))
                return
            }
            let expectedSig = Data(HMAC<SHA256>.authenticationCode(for: Data("lan|\(roomId)|\(nonce)".utf8), using: curAuthKey))
            guard macConstTimeEqual(expectedSig, providedSig) else {
                sendHttp(conn: conn, code: 401, reason: "Unauthorized", contentType: "application/json", body: Data("{\"ok\":false}".utf8))
                return
            }
            let cookieVal = macRandomHex(24)
            lanSessions.insert(cookieVal)
            curState?.statusText = "Browser authenticated via TLS + QR key"
            emitState(gen)
            let json = buildManifestJson()
            let setCookie = "\(MAC_LAN_COOKIE_NAME)=\(cookieVal); Path=/; HttpOnly; Secure; SameSite=Strict"
            sendHttp(conn: conn, code: 200, reason: "OK", contentType: "application/json; charset=utf-8", body: json, extraHeaders: ["Set-Cookie": setCookie])
            return
        }

        if head.path.hasPrefix("/d/\(roomId)/") {
            guard let tok = extractCookie(head.headers["cookie"]), lanSessions.contains(tok) else {
                sendHttp(conn: conn, code: 401, reason: "Unauthorized", contentType: "text/plain", body: Data("Unauthorized".utf8))
                return
            }
            let suffix = String(head.path.dropFirst("/d/\(roomId)/".count))
            if (head.method == "GET" || head.method == "HEAD") && suffix == "all.zip" {
                streamLanZip(conn: conn, gen: gen, headOnly: head.method == "HEAD")
                return
            }
            if (head.method == "GET" || head.method == "HEAD"), let idx = Int(suffix), idx >= 0, idx < curFiles.count {
                streamLanFile(conn: conn, gen: gen, headOnly: head.method == "HEAD", headers: head.headers, file: curFiles[idx])
                return
            }
            sendHttp(conn: conn, code: 404, reason: "Not Found", contentType: "text/plain", body: Data("Not Found".utf8))
            return
        }

        sendHttp(conn: conn, code: 404, reason: "Not Found", contentType: "text/plain", body: Data("Not Found".utf8))
    }

    private func extractCookie(_ raw: String?) -> String? {
        guard let raw = raw else { return nil }
        for part in raw.split(separator: ";") {
            let trimmed = part.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("\(MAC_LAN_COOKIE_NAME)=") {
                return String(trimmed.dropFirst(MAC_LAN_COOKIE_NAME.count + 1))
            }
        }
        return nil
    }

    private func streamLanFile(conn: NWConnection, gen: Int, headOnly: BooleanLiteralType, headers: [String: String], file: MacShareFileEntry) {
        let total = file.size
        var start: Int64 = 0
        var end: Int64 = max(0, total - 1)
        var partial = false

        if let rangeHdr = headers["range"], rangeHdr.lowercased().hasPrefix("bytes="), total > 0 {
            let spec = rangeHdr.dropFirst(6).split(separator: ",").first.map(String.init) ?? ""
            let bounds = spec.split(separator: "-", omittingEmptySubsequences: false).map(String.init)
            if bounds.count == 2 {
                if let s = Int64(bounds[0].trimmingCharacters(in: .whitespaces)) {
                    start = s
                    end = min(total - 1, Int64(bounds[1].trimmingCharacters(in: .whitespaces)) ?? (total - 1))
                    partial = true
                } else if let suffix = Int64(bounds[1].trimmingCharacters(in: .whitespaces)), suffix > 0 {
                    start = max(0, total - suffix)
                    end = total - 1
                    partial = true
                }
            }
            if start < 0 || start >= total || end < start {
                sendHttp(conn: conn, code: 416, reason: "Range Not Satisfiable", contentType: "text/plain", body: Data(), extraHeaders: ["Content-Range": "bytes */\(total)"])
                return
            }
        }

        let contentLen = total == 0 ? Int64(0) : (end - start + 1)
        let disp = file.name.replacingOccurrences(of: "\"", with: "_")
        var hdr = partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n"
        hdr += "Content-Type: application/octet-stream\r\n"
        hdr += "Content-Disposition: attachment; filename=\"\(disp)\"\r\n"
        hdr += "Accept-Ranges: bytes\r\n"
        if partial { hdr += "Content-Range: bytes \(start)-\(end)/\(total)\r\n" }
        hdr += "Content-Length: \(contentLen)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"

        if headOnly || contentLen == 0 {
            conn.send(content: Data(hdr.utf8), completion: .contentProcessed { _ in conn.cancel() })
            return
        }
        guard let fh = try? FileHandle(forReadingFrom: file.url) else {
            sendHttp(conn: conn, code: 500, reason: "Internal Server Error", contentType: "text/plain", body: Data())
            return
        }
        if start > 0 { try? fh.seek(toOffset: UInt64(start)) }

        localStartTime = localStartTime ?? Date()
        curState?.connectedBrowsers += 1
        curState?.statusText = "Sending \(file.name) over TLS 1.3"
        emitState(gen)

        conn.send(content: Data(hdr.utf8), completion: .contentProcessed { err in
            if err != nil { try? fh.close(); conn.cancel(); return }
            self.pumpFileHandle(conn: conn, fh: fh, gen: gen, remaining: contentLen, fileName: file.name)
        })
    }

    private func pumpFileHandle(conn: NWConnection, fh: FileHandle, gen: Int, remaining: Int64, fileName: String) {
        if sessionGen != gen || remaining <= 0 {
            try? fh.close()
            if sessionGen == gen {
                let nextBrowsers = max(0, (curState?.connectedBrowsers ?? 1) - 1)
                curState?.connectedBrowsers = nextBrowsers
                curState?.statusText = "Encrypted browser download complete"
                curState?.bytesSent = curTotalBytes
                emitState(gen)
            }
            conn.send(content: nil, isComplete: true, completion: .contentProcessed { _ in conn.cancel() })
            return
        }
        let chunkLen = Int(min(262_144, remaining))
        let chunk = (try? fh.read(upToCount: chunkLen)) ?? Data()
        if chunk.isEmpty {
            try? fh.close()
            conn.cancel()
            return
        }
        localSentBytes += Int64(chunk.count)
        let now = Date().timeIntervalSince1970
        if now - lastEmitTime >= 0.2 || remaining - Int64(chunk.count) <= 0 {
            lastEmitTime = now
            let el = max(0.08, Date().timeIntervalSince(localStartTime ?? Date()))
            curState?.bytesSent = min(curTotalBytes, localSentBytes)
            curState?.speedBytesPerSec = Int64(Double(localSentBytes) / el)
            curState?.statusText = "Sending \(fileName) over TLS 1.3"
            emitState(gen)
        }
        conn.send(content: chunk, completion: .contentProcessed { err in
            if err != nil {
                try? fh.close()
                conn.cancel()
                return
            }
            self.pumpFileHandle(conn: conn, fh: fh, gen: gen, remaining: remaining - Int64(chunk.count), fileName: fileName)
        })
    }

    private func streamLanZip(conn: NWConnection, gen: Int, headOnly: Bool) {
        let hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Disposition: attachment; filename=\"GlideDrop-files.zip\"\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        if headOnly {
            conn.send(content: Data(hdr.utf8), completion: .contentProcessed { _ in conn.cancel() })
            return
        }
        // Build uncompressed stored ZIP archive to temp file or stream cleanly in background
        DispatchQueue.global(qos: .userInitiated).async {
            let tmpZip = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("gd-lan-\(UUID().uuidString).zip")
            defer { try? FileManager.default.removeItem(at: tmpZip) }
            guard let zipFh = try? self.buildStoredZipFile(at: tmpZip, gen: gen) else {
                self.queue.async { self.sendHttp(conn: conn, code: 500, reason: "Internal Server Error", contentType: "text/plain", body: Data()) }
                return
            }
            let totalZipBytes = Int64((try? FileManager.default.attributesOfItem(atPath: tmpZip.path)[.size] as? NSNumber)?.int64Value ?? 0)
            self.queue.async {
                self.localStartTime = self.localStartTime ?? Date()
                self.curState?.connectedBrowsers += 1
                conn.send(content: Data(hdr.utf8), completion: .contentProcessed { err in
                    if err != nil { try? zipFh.close(); conn.cancel(); return }
                    self.pumpFileHandle(conn: conn, fh: zipFh, gen: gen, remaining: totalZipBytes, fileName: "GlideDrop-files.zip")
                })
            }
        }
    }

    private func buildStoredZipFile(at destUrl: URL, gen: Int) throws -> FileHandle {
        FileManager.default.createFile(atPath: destUrl.path, contents: nil)
        let out = try FileHandle(forWritingTo: destUrl)
        var centralDir = Data()
        var offset: UInt32 = 0
        var entryCount: UInt16 = 0
        var used = Set<String>()

        func appendU16(_ d: inout Data, _ v: UInt16) { var le = v.littleEndian; d.append(Data(bytes: &le, count: 2)) }
        func appendU32(_ d: inout Data, _ v: UInt32) { var le = v.littleEndian; d.append(Data(bytes: &le, count: 4)) }

        for f in curFiles {
            if sessionGen != gen { break }
            let name = used.insert(f.name).inserted ? f.name : "\(f.index)_\(f.name)"
            let nameData = Data(name.utf8)
            var crc: UInt32 = 0
            let fh = try FileHandle(forReadingFrom: f.url)
            defer { try? fh.close() }
            while let blk = try? fh.read(upToCount: 262_144), !blk.isEmpty {
                crc = blk.withUnsafeBytes { raw -> UInt32 in
                    guard let base = raw.bindMemory(to: Bytef.self).baseAddress else { return crc }
                    return UInt32(zlib.crc32(UInt(crc), base, UInt32(blk.count)))
                }
            }
            try fh.seek(toOffset: 0)
            let size32 = UInt32(clamping: f.size)
            var localHdr = Data()
            appendU32(&localHdr, 0x04034b50)
            appendU16(&localHdr, 20)
            appendU16(&localHdr, 0x0800)
            appendU16(&localHdr, 0)
            appendU16(&localHdr, 0); appendU16(&localHdr, 0)
            appendU32(&localHdr, crc)
            appendU32(&localHdr, size32)
            appendU32(&localHdr, size32)
            appendU16(&localHdr, UInt16(nameData.count))
            appendU16(&localHdr, 0)
            localHdr.append(nameData)
            out.write(localHdr)
            while let blk = try? fh.read(upToCount: 262_144), !blk.isEmpty {
                out.write(blk)
            }

            appendU32(&centralDir, 0x02014b50)
            appendU16(&centralDir, 20); appendU16(&centralDir, 20)
            appendU16(&centralDir, 0x0800); appendU16(&centralDir, 0)
            appendU16(&centralDir, 0); appendU16(&centralDir, 0)
            appendU32(&centralDir, crc); appendU32(&centralDir, size32); appendU32(&centralDir, size32)
            appendU16(&centralDir, UInt16(nameData.count))
            appendU16(&centralDir, 0); appendU16(&centralDir, 0); appendU16(&centralDir, 0); appendU16(&centralDir, 0)
            appendU32(&centralDir, 0)
            appendU32(&centralDir, offset)
            centralDir.append(nameData)

            offset = offset &+ UInt32(localHdr.count) &+ size32
            entryCount &+= 1
        }

        let cdStart = offset
        out.write(centralDir)
        var eocd = Data()
        appendU32(&eocd, 0x06054b50)
        appendU16(&eocd, 0); appendU16(&eocd, 0)
        appendU16(&eocd, entryCount); appendU16(&eocd, entryCount)
        appendU32(&eocd, UInt32(centralDir.count))
        appendU32(&eocd, cdStart)
        appendU16(&eocd, 0)
        out.write(eocd)
        try out.close()
        return try FileHandle(forReadingFrom: destUrl)
    }

    // MARK: - Cloudflare Relay E2EE WebSocket Client

    private func connectCloudflareRelay(gen: Int, relayBase: String, roomId: String) {
        guard sessionGen == gen, let url = URL(string: "\(relayBase)/ws/\(roomId)?role=sender&token=\(curSenderToken)") else { return }
        relayReconnectAttempt += 1
        pingTimer?.cancel()
        pingTimer = nil
        wsTask?.cancel(with: .normalClosure, reason: nil)
        relayChallenges.removeAll()
        relayAuthFailures.removeAll()
        verifiedRelayClients.removeAll()

        let task = URLSession.shared.webSocketTask(with: url)
        self.wsTask = task
        task.resume()
        curState?.relayStatus = relayReconnectAttempt <= 1 ? "E2EE Relay online · Zero-trust" : "E2EE Relay reconnected"
        emitState(gen)

        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 20, repeating: 20)
        timer.setEventHandler { [weak self, weak task] in
            guard let self = self, self.sessionGen == gen, let task = task else { return }
            task.sendPing { _ in }
        }
        timer.resume()
        self.pingTimer = timer

        receiveRelayLoop(task: task, gen: gen, relayBase: relayBase, roomId: roomId)
    }

    private func receiveRelayLoop(task: URLSessionWebSocketTask, gen: Int, relayBase: String, roomId: String) {
        task.receive { [weak self] result in
            guard let self = self else { return }
            self.queue.async {
                guard self.sessionGen == gen else { return }
                switch result {
                case .success(let message):
                    self.relayReconnectAttempt = 0
                    if case .string(let text) = message {
                        self.handleRelayTextMessage(text, task: task, gen: gen, roomId: roomId)
                    }
                    self.receiveRelayLoop(task: task, gen: gen, relayBase: relayBase, roomId: roomId)
                case .failure(let err):
                    self.pingTimer?.cancel()
                    self.pingTimer = nil
                    let delay = min(8.0, 1.5 * Double(max(1, self.relayReconnectAttempt)))
                    self.curState?.relayStatus = "Reconnecting relay… (\(err.localizedDescription))"
                    self.emitState(gen)
                    self.queue.asyncAfter(deadline: .now() + delay) { [weak engine = self] in
                        guard let engine = engine, engine.sessionGen == gen else { return }
                        engine.connectCloudflareRelay(gen: gen, relayBase: relayBase, roomId: roomId)
                    }
                }
            }
        }
    }

    private func handleRelayTextMessage(_ text: String, task: URLSessionWebSocketTask, gen: Int, roomId: String) {
        guard let data = text.data(using: .utf8),
              let msg = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let type = msg["type"] as? String else { return }
        let clientId = (msg["from"] as? String) ?? (msg["clientId"] as? String) ?? "rx-1"

        switch type {
        case "peer_joined", "hello":
            if !verifiedRelayClients.contains(clientId) {
                // Reuse pending challenge so duplicate peer_joined + hello frames cannot invalidate auth.
                let nonce = relayChallenges[clientId] ?? {
                    let generated = macRandomHex(16)
                    relayChallenges[clientId] = generated
                    return generated
                }()
                if let resp = try? JSONSerialization.data(withJSONObject: ["type": "challenge", "nonce": nonce, "to": clientId]),
                   let str = String(data: resp, encoding: .utf8) {
                    task.send(.string(str)) { _ in }
                }
            } else {
                sendEncryptedManifest(to: clientId, task: task, roomId: roomId)
            }
        case "peer_left":
            relayChallenges.removeValue(forKey: clientId)
            relayAuthFailures.removeValue(forKey: clientId)
            verifiedRelayClients.remove(clientId)
            curState?.connectedBrowsers = verifiedRelayClients.count
            emitState(gen)
        case "auth":
            guard let nonce = msg["nonce"] as? String,
                  let proofStr = msg["proof"] as? String,
                  let expectedNonce = relayChallenges[clientId],
                  expectedNonce == nonce,
                  let providedSig = macB64UrlDecode(proofStr) else {
                let fails = (relayAuthFailures[clientId] ?? 0) + 1
                relayAuthFailures[clientId] = fails
                if fails >= 5 {
                    relayChallenges.removeValue(forKey: clientId)
                }
                return
            }
            let expectedSig = Data(HMAC<SHA256>.authenticationCode(for: Data("rx-proof|\(roomId)|\(nonce)".utf8), using: curAuthKey))
            guard macConstTimeEqual(expectedSig, providedSig) else {
                let fails = (relayAuthFailures[clientId] ?? 0) + 1
                relayAuthFailures[clientId] = fails
                if fails >= 5 {
                    relayChallenges.removeValue(forKey: clientId)
                }
                return
            }
            relayChallenges.removeValue(forKey: clientId)
            relayAuthFailures.removeValue(forKey: clientId)
            verifiedRelayClients.insert(clientId)
            curState?.connectedBrowsers = verifiedRelayClients.count
            curState?.statusText = "Verified E2EE browser connected"
            emitState(gen)
            sendEncryptedManifest(to: clientId, task: task, roomId: roomId)
        case "pull":
            guard verifiedRelayClients.contains(clientId),
                  let fileIdx = msg["fileIndex"] as? Int,
                  let startChunk = msg["startChunk"] as? Int,
                  fileIdx >= 0, fileIdx < curFiles.count else { return }
            let count = min(8, max(1, (msg["count"] as? Int) ?? 1))
            let file = curFiles[fileIdx]
            relayStartTime = relayStartTime ?? Date()
            if fileHandles[fileIdx] == nil {
                fileHandles[fileIdx] = try? FileHandle(forReadingFrom: file.url)
            }
            guard let fh = fileHandles[fileIdx] else { return }
            for c in startChunk..<min(file.chunkCount, startChunk + count) {
                if sessionGen != gen { break }
                let offset = UInt64(c) * UInt64(MAC_RELAY_CHUNK_BYTES)
                let plainLen = Int(min(Int64(MAC_RELAY_CHUNK_BYTES), file.size - Int64(offset)))
                try? fh.seek(toOffset: offset)
                guard let plain = try? fh.read(upToCount: plainLen), plain.count == plainLen else { break }
                if let frame = encryptRelayChunk(fileIdx: fileIdx, chunkIdx: c, chunkCount: file.chunkCount, plain: plain) {
                    task.send(.data(frame)) { _ in }
                    relaySentBytes += Int64(plainLen)
                    let el = max(0.08, Date().timeIntervalSince(relayStartTime ?? Date()))
                    curState?.bytesSent = min(curTotalBytes, relaySentBytes)
                    curState?.speedBytesPerSec = Int64(Double(relaySentBytes) / el)
                    curState?.statusText = "Streaming AES-256-GCM over Relay"
                    emitState(gen)
                }
            }
        case "file_done":
            guard verifiedRelayClients.contains(clientId) else { return }
            if let fileIdx = msg["fileIndex"] as? Int, let fh = fileHandles.removeValue(forKey: fileIdx) {
                try? fh.close()
            }
            curState?.statusText = "E2EE browser download complete"
            emitState(gen)
        default:
            break
        }
    }

    private func buildManifestJson() -> Data {
        let filesArr: [[String: Any]] = curFiles.map { f in
            ["index": f.index, "name": f.name, "size": f.size, "chunkSize": MAC_RELAY_CHUNK_BYTES, "chunkCount": f.chunkCount]
        }
        return (try? JSONSerialization.data(withJSONObject: ["senderName": curSenderName, "files": filesArr])) ?? Data("{}".utf8)
    }

    private func sendEncryptedManifest(to clientId: String, task: URLSessionWebSocketTask, roomId: String) {
        let plain = buildManifestJson()
        let aad = Data("manifest:\(roomId)".utf8)
        guard let sealed = try? AES.GCM.seal(plain, using: curEncKey, authenticating: aad) else { return }
        let ivData = Data(sealed.nonce)
        var cipherAndTag = Data(sealed.ciphertext)
        cipherAndTag.append(sealed.tag)
        let payload: [String: Any] = [
            "type": "manifest_enc",
            "to": clientId,
            "iv": macB64UrlEncode(ivData),
            "data": macB64UrlEncode(cipherAndTag)
        ]
        if let json = try? JSONSerialization.data(withJSONObject: payload), let s = String(data: json, encoding: .utf8) {
            task.send(.string(s)) { _ in }
        }
    }

    private func encryptRelayChunk(fileIdx: Int, chunkIdx: Int, chunkCount: Int, plain: Data) -> Data? {
        var header = Data(capacity: 8)
        var fBe = UInt32(fileIdx).bigEndian
        var cBe = UInt32(chunkIdx).bigEndian
        var nBe = UInt32(chunkCount).bigEndian
        header.append(Data(bytes: &fBe, count: 4))
        header.append(Data(bytes: &cBe, count: 4))

        var aad = Data(curRoomPrefix8)
        aad.append(header)
        aad.append(Data(bytes: &nBe, count: 4))

        guard let sealed = try? AES.GCM.seal(plain, using: curEncKey, authenticating: aad) else { return nil }
        var frame = Data(capacity: 8 + 12 + plain.count + 16)
        frame.append(header)
        frame.append(Data(sealed.nonce))
        frame.append(sealed.ciphertext)
        frame.append(sealed.tag)
        return frame
    }

    private func buildMacLocalGateHtml(senderName: String, roomId: String, nonceHex: String, fileCount: Int, totalBytes: Int64) -> String {
        let escSender = macEscapeHtml(senderName)
        let sizeStr = ByteCountFormatter.string(fromByteCount: totalBytes, countStyle: .file)
        return """
        <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <meta name="referrer" content="no-referrer">
        <title>GlideDrop · Encrypted Same Wi-Fi Receive</title>
        <style>
        :root{color-scheme:light;--bg:linear-gradient(180deg,#d2e3fa 0%,#ebf2fc 100%);--fg:#0f172a;--muted:#475569;--card:rgba(255,255,255,.86);--row:rgba(241,245,249,.9);--border:rgba(15,23,42,.10);--btn-bg:rgba(0,108,224,.12);--btn-fg:#005ec4;--pri-bg:#006ce0;--pri-fg:#fff;--ok-bg:rgba(34,197,94,.14);--ok-fg:#15803d}
        @media(prefers-color-scheme:dark){:root{color-scheme:dark;--bg:radial-gradient(circle at top,#111c36 0%,#060a14 70%);--fg:#f8fafc;--muted:#94a3b8;--card:rgba(22,28,45,.90);--row:rgba(255,255,255,.07);--border:rgba(255,255,255,.14);--btn-bg:rgba(56,152,255,.22);--btn-fg:#60a5fa;--pri-bg:#0a84ff;--pri-fg:#fff;--ok-bg:rgba(48,209,88,.18);--ok-fg:#4ade80}}
        *{box-sizing:border-box}
        body{margin:0;min-height:100vh;display:grid;place-items:center;padding:20px;font-family:-apple-system,BlinkMacSystemFont,"SF Pro Text",Segoe UI,sans-serif;background:var(--bg);color:var(--fg)}
        .card{width:100%;max-width:480px;background:var(--card);backdrop-filter:blur(22px);-webkit-backdrop-filter:blur(22px);border:1px solid var(--border);border-radius:22px;padding:24px;box-shadow:0 24px 60px rgba(0,0,0,.22);display:flex;flex-direction:column;gap:16px}
        .head{display:flex;align-items:center;justify-content:space-between;gap:12px}
        .brand{font-size:1.15rem;font-weight:700;letter-spacing:-.01em;color:var(--fg)}
        .badge{padding:4px 10px;border-radius:999px;font-size:.75rem;font-weight:600;background:var(--ok-bg);color:var(--ok-fg)}
        .sub{margin:0;font-size:.88rem;color:var(--muted);line-height:1.4}
        .list{display:flex;flex-direction:column;gap:10px}
        .row{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 14px;border-radius:14px;background:var(--row);border:1px solid var(--border)}
        .meta{min-width:0;flex:1}.name{font-weight:600;font-size:.92rem;color:var(--fg);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.sz{margin-top:2px;font-size:.78rem;color:var(--muted);font-variant-numeric:tabular-nums}
        .btn,.primary{display:inline-block;text-decoration:none;font-weight:600;border-radius:999px;text-align:center}.btn{padding:8px 14px;background:var(--btn-bg);color:var(--btn-fg);font-size:.82rem;flex-shrink:0}
        .primary{display:block;width:100%;padding:12px 16px;background:var(--pri-bg);color:var(--pri-fg);font-size:.92rem}
        </style></head>
        <body><main class="card"><div class="head"><div class="brand">GlideDrop Encrypted Wi-Fi</div><span class="badge">TLS 1.3 · E2EE</span></div>
        <p id="sub" class="sub">Verifying QR key with \(escSender) (\(fileCount) item(s), \(sizeStr))…</p>
        <div id="list" class="list"></div><div id="zip-wrap"></div></main>
        <script>
        (async function(){
          const sub=document.getElementById('sub'),list=document.getElementById('list'),zipWrap=document.getElementById('zip-wrap');
          const room='\(roomId)',nonce='\(nonceHex)';
          const hash=location.hash.startsWith('#')?location.hash.slice(1):'';
          const kB64=new URLSearchParams(hash).get('k')||'';
          if(!kB64){sub.textContent='Missing encryption key in QR link.';return;}
          function b64uToBytes(s){const p=s.replace(/-/g,'+').replace(/_/g,'/')+'==='.slice((s.length+3)%4);const b=atob(p);const u=new Uint8Array(b.length);for(let i=0;i<b.length;i++)u[i]=b.charCodeAt(i);return u;}
          function bytesToB64u(u){let b='';for(let i=0;i<u.length;i++)b+=String.fromCharCode(u[i]);return btoa(b).replace(/\\+/g,'-').replace(/\\//g,'_').replace(/=+$/,'');}
          function fmt(n){if(n<1024)return n+' B';const u=['KB','MB','GB','TB'];let v=n/1024,i=0;while(v>=1024&&i<u.length-1){v/=1024;i++;}return v.toFixed(1)+' '+u[i];}
          try{
            const rawKey=b64uToBytes(kB64),te=new TextEncoder();
            const authMat=await crypto.subtle.digest('SHA-256',new Uint8Array([...te.encode('glidedrop-auth-v1:'),...rawKey]));
            const authKey=await crypto.subtle.importKey('raw',authMat,{name:'HMAC',hash:'SHA-256'},false,['sign']);
            const sig=await crypto.subtle.sign('HMAC',authKey,te.encode('lan|'+room+'|'+nonce));
            const resp=await fetch('/a/'+room,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({nonce,proof:bytesToB64u(new Uint8Array(sig))})});
            if(!resp.ok){sub.textContent='QR authentication failed ('+resp.status+').';return;}
            const m=await resp.json();
            sub.textContent='From '+m.senderName+' · TLS 1.3 + QR Key Verified';
            let tot=0;
            for(const f of m.files){
              tot+=f.size;
              const row=document.createElement('div');row.className='row';
              const meta=document.createElement('div');meta.className='meta';
              const nm=document.createElement('div');nm.className='name';nm.textContent=f.name;
              const sz=document.createElement('div');sz.className='sz';sz.textContent=fmt(f.size);
              meta.append(nm,sz);
              const a=document.createElement('a');a.className='btn';a.href='/d/'+room+'/'+f.index;a.textContent='Download';
              row.append(meta,a);list.appendChild(row);
            }
            if(m.files.length>1){
              const za=document.createElement('a');za.className='primary';za.href='/d/'+room+'/all.zip';
              za.textContent='Download all '+m.files.length+' files ('+fmt(tot)+')';
              zipWrap.appendChild(za);
            }
          }catch(e){sub.textContent='Verification error: '+(e&&e.message?e.message:'Failed');}
        })();
        </script></body></html>
        """
    }
}

func macGenerateQrImage(_ text: String) -> NSImage? {
    guard let filter = CIFilter(name: "CIQRCodeGenerator"),
          let data = text.data(using: .utf8) else { return nil }
    filter.setValue(data, forKey: "inputMessage")
    filter.setValue("L", forKey: "inputCorrectionLevel")
    guard let output = filter.outputImage else { return nil }
    let scaled = output.transformed(by: CGAffineTransform(scaleX: 7, y: 7))
    let rep = NSCIImageRep(ciImage: scaled)
    let img = NSImage(size: rep.size)
    img.addRepresentation(rep)
    return img
}

struct MacBrowserShareSheet: View {
    let p: MacThemePalette
    let state: MacBrowserShareState
    @Binding var relayWorkerUrl: String
    @Binding var mode: String
    @Binding var relayDraft: String
    @Binding var editingRelay: Bool
    let onCopyLink: (String) -> Void
    let onSaveRelayUrl: (String) -> Void
    let onMinimize: () -> Void
    let onStopSharing: () -> Void

    var body: some View {
        let isWan = (mode == "wan")
        let activeUrl = isWan ? state.wanUrl : state.localUrl

        VStack(alignment: .leading, spacing: 14) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Share via Browser Link")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("\(state.fileCount) file(s) · \(ByteCountFormatter.string(fromByteCount: state.totalBytes, countStyle: .file))")
                        .font(.system(size: 12).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Text(isWan ? (state.relayConfigured ? state.relayStatus : "Setup needed") : "Same Wi-Fi · TLS 1.3")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundColor(p.emeraldText)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(Capsule().fill(p.emeraldSubtle))
                Button(action: onMinimize) {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(p.textSecondary)
                        .frame(width: 28, height: 28)
                        .background(Circle().fill(p.bgSubtle))
                }
                .buttonStyle(.plain)
                .help("Keep sharing active in background")
            }

            HStack(spacing: 6) {
                Text(isWan
                     ? "End-to-End Encrypted (AES-256-GCM + HMAC) with zero browser cert prompts. Key stays in QR link."
                     : "LAN TLS 1.3 · Self-signed cert (click Advanced -> Proceed; Cert ID: \(state.localCertPin)). Use Cloudflare Relay for no warning.")
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textPrimary)
            }
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(p.emeraldSubtle.opacity(0.65)))

            Picker("Mode", selection: $mode) {
                Text("Cloudflare Relay").tag("wan")
                Text("Same Wi-Fi").tag("lan")
            }
            .pickerStyle(.segmented)

            if isWan && (!state.relayConfigured || editingRelay) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Cloudflare Worker URL")
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    TextField("https://glidedrop-relay.yourname.workers.dev", text: $relayDraft)
                        .textFieldStyle(.roundedBorder)
                    HStack {
                        if state.relayConfigured {
                            Button("Cancel") { editingRelay = false }
                        }
                        Spacer()
                        Button("Save & Connect") {
                            onSaveRelayUrl(relayDraft.trimmingCharacters(in: .whitespacesAndNewlines))
                            editingRelay = false
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(p.indigo)
                    }
                }
                .padding(10)
                .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(p.bgSubtle))
            } else if !activeUrl.isEmpty {
                VStack(spacing: 10) {
                    if let qr = macGenerateQrImage(activeUrl) {
                        Image(nsImage: qr)
                            .interpolation(.none)
                            .resizable()
                            .frame(width: 156, height: 156)
                            .padding(10)
                            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color.white))
                    }
                    Text(activeUrl)
                        .font(.system(size: 10.5, design: .monospaced))
                        .foregroundColor(p.textSecondary)
                        .lineLimit(2)
                        .truncationMode(.middle)
                        .padding(8)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(p.bgSubtle))

                    HStack(spacing: 8) {
                        Button(action: { onCopyLink(activeUrl) }) {
                            Label("Copy Link", systemImage: "doc.on.doc")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 9)
                                .background(Capsule().fill(p.indigo))
                        }
                        .buttonStyle(.plain)

                        if isWan {
                            Button("Relay URL") {
                                relayDraft = relayWorkerUrl
                                editingRelay = true
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                }
            }

            if state.bytesSent > 0 || state.connectedBrowsers > 0 {
                let frac = state.totalBytes > 0 ? min(1.0, max(0.0, Double(state.bytesSent) / Double(state.totalBytes))) : 0.0
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text(state.statusText)
                            .font(.system(size: 12, weight: .medium))
                            .foregroundColor(p.textPrimary)
                        Spacer()
                        if state.speedBytesPerSec > 0 {
                            Text("\(ByteCountFormatter.string(fromByteCount: state.speedBytesPerSec, countStyle: .file))/s")
                                .font(.system(size: 12, weight: .semibold).monospacedDigit())
                                .foregroundColor(p.indigoText)
                        }
                    }
                    ProgressView(value: frac)
                    Text("\(ByteCountFormatter.string(fromByteCount: state.bytesSent, countStyle: .file)) / \(ByteCountFormatter.string(fromByteCount: state.totalBytes, countStyle: .file))")
                        .font(.system(size: 11).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
            } else {
                Text(isWan ? state.relayStatus : state.statusText)
                    .font(.system(size: 12))
                    .foregroundColor(p.textSecondary)
            }

            HStack(spacing: 8) {
                Button(action: onMinimize) {
                    Text("Keep in Background")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 9)
                        .background(Capsule().fill(p.bgSubtle))
                }
                .buttonStyle(.plain)

                Button(action: onStopSharing) {
                    Text("Stop Sharing")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.dangerText)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 9)
                        .background(Capsule().fill(p.dangerSubtle))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(18)
        .frame(width: 420)
        .macGlassCard(cornerRadius: 22, palette: p)
    }
}
