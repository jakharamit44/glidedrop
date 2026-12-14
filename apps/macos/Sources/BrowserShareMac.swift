import Foundation
import AppKit
import SwiftUI
import CoreImage
import CryptoKit
import CommonCrypto
import Network
import Security
import zlib

let MAC_DEFAULT_RELAY_URL = "https://glidedrop-relay.ajak4405.workers.dev"
let MAC_DEFAULT_WEB_RECEIVER_URL = "https://glidedrop.vercel.app/receive"
private let MAC_RELAY_CHUNK_BYTES = 524_288
private let MAC_LAN_COOKIE_NAME = "__Host-gd"
private let MAX_LAN_AUTH_FAILURES = 5
private let MAX_RELAY_CLIENT_AUTH_FAILURES = 5
private let MAX_RELAY_ROOM_AUTH_FAILURES = 15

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
    var pinProtected: Bool = false
}

private struct MacShareFileEntry {
    let index: Int
    let name: String
    let url: URL
    let size: Int64
    let chunkCount: Int
}

private func isBlockedMacRelayIpv4(_ addr: in_addr) -> Bool {
    let ip = UInt32(bigEndian: addr.s_addr)
    let b0 = (ip >> 24) & 0xFF
    let b1 = (ip >> 16) & 0xFF
    let b2 = (ip >> 8) & 0xFF
    if b0 == 0 || b0 == 10 || b0 == 127 { return true }
    if b0 == 100 && (64...127).contains(b1) { return true }
    if b0 == 169 && b1 == 254 { return true }
    if b0 == 172 && (16...31).contains(b1) { return true }
    if b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2) { return true }
    if b0 == 192 && b1 == 168 { return true }
    if b0 == 198 && (b1 == 18 || b1 == 19) { return true }
    if b0 == 198 && b1 == 51 && b2 == 100 { return true }
    if b0 == 203 && b1 == 0 && b2 == 113 { return true }
    if b0 >= 224 { return true }
    return false
}

private func isBlockedMacRelayIpv6(_ addr: in6_addr) -> Bool {
    var copy = addr
    return withUnsafeBytes(of: &copy) { raw -> Bool in
        let b = raw.bindMemory(to: UInt8.self)
        guard b.count == 16 else { return true }
        let isAllZeroPrefix12 = (0..<12).allSatisfy { b[$0] == 0 }
        if isAllZeroPrefix12 {
            // Covers :: (unspecified), ::1 (loopback), and deprecated IPv4-compatible ::/96
            return true
        }
        if b[0] == 0xff { return true } // multicast ff00::/8
        if b[0] == 0xfe && (b[1] & 0xc0) == 0x80 { return true } // link-local fe80::/10
        if b[0] == 0xfe && (b[1] & 0xc0) == 0xc0 { return true } // site-local fec0::/10
        if (b[0] & 0xfe) == 0xfc { return true } // ULA fc00::/7
        if b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && b[3] == 0xb8 { return true } // documentation 2001:db8::/32
        // IPv4-mapped ::ffff:0:0/96
        if (0..<10).allSatisfy({ b[$0] == 0 }) && b[10] == 0xff && b[11] == 0xff {
            let v4 = in_addr(s_addr: UInt32(b[12]) | (UInt32(b[13]) << 8) | (UInt32(b[14]) << 16) | (UInt32(b[15]) << 24))
            return isBlockedMacRelayIpv4(v4)
        }
        // NAT64 64:ff9b::/96
        if b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xff && b[3] == 0x9b && (4..<12).allSatisfy({ b[$0] == 0 }) {
            let v4 = in_addr(s_addr: UInt32(b[12]) | (UInt32(b[13]) << 8) | (UInt32(b[14]) << 16) | (UInt32(b[15]) << 24))
            return isBlockedMacRelayIpv4(v4)
        }
        return false
    }
}

func normalizeMacRelayUrl(_ raw: String) -> String? {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty, let comps = URLComponents(string: trimmed),
          comps.user == nil, comps.password == nil,
          comps.percentEncodedUser == nil, comps.percentEncodedPassword == nil,
          comps.query == nil, comps.fragment == nil,
          let scheme = comps.scheme?.lowercased(),
          let rawHost = comps.host, !rawHost.isEmpty else {
        return nil
    }
    if rawHost.unicodeScalars.contains(where: { $0.value <= 0x20 || $0.value == 0x7F }) ||
        rawHost.contains("@") || rawHost.contains("%") || rawHost.hasSuffix("..") {
        return nil
    }
    if let port = comps.port, !(1...65535).contains(port) {
        return nil
    }
    var cleanHost = rawHost.lowercased()
    while cleanHost.hasSuffix(".") {
        cleanHost.removeLast()
    }
    guard !cleanHost.isEmpty else { return nil }
    let isBracketedV6 = cleanHost.hasPrefix("[") && cleanHost.hasSuffix("]")
    let hostCore = isBracketedV6 ? String(cleanHost.dropFirst().dropLast()) : cleanHost
    guard !hostCore.isEmpty else { return nil }

    let outScheme: String
    if scheme == "wss" || scheme == "https" {
        outScheme = "wss"
        let blockedHosts = ["localhost", "local", "internal", "home.arpa", "localdomain", "metadata"]
        if blockedHosts.contains(hostCore) ||
            hostCore.hasSuffix(".localhost") ||
            hostCore.hasSuffix(".local") ||
            hostCore.hasSuffix(".internal") ||
            hostCore.hasSuffix(".home.arpa") ||
            hostCore.hasSuffix(".localdomain") {
            return nil
        }
        var addr4 = in_addr()
        var addr6 = in6_addr()
        if isBracketedV6 {
            guard inet_pton(AF_INET6, hostCore, &addr6) == 1, !isBlockedMacRelayIpv6(addr6) else {
                return nil
            }
        } else if inet_pton(AF_INET, hostCore, &addr4) == 1 {
            let octets = hostCore.split(separator: ".", omittingEmptySubsequences: false)
            guard octets.count == 4,
                  octets.allSatisfy({ $0 == "0" || !$0.hasPrefix("0") }),
                  !isBlockedMacRelayIpv4(addr4) else {
                return nil
            }
        } else if inet_aton(hostCore, &addr4) == 1 {
            // Reject non-canonical IPv4 (octal/hex/decimal integer/shorthand)
            return nil
        } else if inet_pton(AF_INET6, hostCore, &addr6) == 1 {
            return nil
        } else {
            if hostCore.contains(":") || hostCore.contains("[") || hostCore.contains("]") {
                return nil
            }
            let labels = hostCore.split(separator: ".", omittingEmptySubsequences: false)
            guard labels.count >= 2,
                  let tld = labels.last, !tld.isEmpty,
                  tld.contains(where: { $0 >= "a" && $0 <= "z" }),
                  labels.allSatisfy({ !$0.isEmpty }) else {
                return nil
            }
        }
    } else if scheme == "ws" || scheme == "http" {
        guard hostCore == "localhost" || hostCore == "127.0.0.1" || hostCore == "::1" else {
            return nil
        }
        outScheme = "ws"
    } else {
        return nil
    }

    let formattedHost = hostCore.contains(":") ? "[\(hostCore)]" : hostCore
    let portPart = comps.port.map { ":\($0)" } ?? ""
    let pathPart = comps.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
    let fullPath = pathPart.isEmpty ? "" : "/\(pathPart)"
    return "\(outScheme)://\(formattedHost)\(portPart)\(fullPath)"
}

private func macRandomBytes(_ count: Int) -> Data {
    var bytes = [UInt8](repeating: 0, count: count)
    _ = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
    return Data(bytes)
}

private func macRandomHex(_ byteCount: Int) -> String {
    macRandomBytes(byteCount).map { String(format: "%02x", $0) }.joined()
}

private func macZeroData(_ data: inout Data) {
    guard !data.isEmpty else { return }
    data.withUnsafeMutableBytes { raw in
        if let base = raw.baseAddress {
            memset_s(base, raw.count, 0, raw.count)
        }
    }
    data = Data()
}

func macNormalizeSharePin(_ raw: String?) -> String {
    guard let raw = raw else { return "" }
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    var stripped = ""
    stripped.reserveCapacity(min(32, trimmed.count))
    for scalar in trimmed.unicodeScalars {
        if scalar.value < 0x20 || scalar.value == 0x7F { continue }
        stripped.unicodeScalars.append(scalar)
    }
    let nfc = stripped.precomposedStringWithCanonicalMapping
    return String(nfc.prefix(32))
}

func macDeriveShareKeys(rawKey: Data, pin: String? = nil) -> (encKey: SymmetricKey, authKey: SymmetricKey, pinProtected: Bool) {
    let normalizedPin = macNormalizeSharePin(pin)
    var master = Data()
    let pinProtected: Bool

    if normalizedPin.isEmpty {
        master = rawKey
        pinProtected = false
    } else {
        var salt = Data("glidedrop-pin-v1:".utf8)
        salt.append(rawKey)
        var pinUtf8 = Data(normalizedPin.utf8)
        var derivedMaster = Data(repeating: 0, count: 32)
        let status = pinUtf8.withUnsafeBytes { pinBuf in
            salt.withUnsafeBytes { saltBuf in
                derivedMaster.withUnsafeMutableBytes { outBuf in
                    CCKeyDerivationPBKDF(
                        CCPBKDFAlgorithm(kCCPBKDF2),
                        pinBuf.bindMemory(to: Int8.self).baseAddress,
                        pinBuf.count,
                        saltBuf.bindMemory(to: UInt8.self).baseAddress,
                        saltBuf.count,
                        CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
                        100_000,
                        outBuf.bindMemory(to: UInt8.self).baseAddress,
                        32
                    )
                }
            }
        }
        macZeroData(&salt)
        macZeroData(&pinUtf8)
        if status == kCCSuccess {
            master = derivedMaster
        } else {
            macZeroData(&derivedMaster)
            master = rawKey
        }
        pinProtected = true
    }

    var encInput = Data("glidedrop-enc-v1:".utf8)
    encInput.append(master)
    var authInput = Data("glidedrop-auth-v1:".utf8)
    authInput.append(master)
    if pinProtected {
        macZeroData(&master)
    }

    var encBytes = Data(SHA256.hash(data: encInput))
    var authBytes = Data(SHA256.hash(data: authInput))
    let encKey = SymmetricKey(data: encBytes)
    let authKey = SymmetricKey(data: authBytes)
    macZeroData(&encInput)
    macZeroData(&authInput)
    macZeroData(&encBytes)
    macZeroData(&authBytes)
    return (encKey, authKey, pinProtected)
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

func macSafeShareFileName(_ raw: String) -> String {
    let base = (raw as NSString).lastPathComponent
    var filtered = ""
    filtered.reserveCapacity(min(240, base.count))
    for scalar in base.unicodeScalars {
        if scalar.value < 0x20 || scalar.value == 0x7F { continue }
        if scalar == "/" || scalar == "\\" || scalar == "\"" || scalar == ";" || scalar == "%" { continue }
        filtered.unicodeScalars.append(scalar)
    }
    let trimmed = filtered.trimmingCharacters(in: .whitespacesAndNewlines)
    if trimmed.isEmpty || trimmed == "." || trimmed == ".." {
        return "glidedrop_file"
    }
    if trimmed.utf8.count <= 240 {
        return trimmed
    }
    var bounded = ""
    var byteCount = 0
    let ext = (trimmed as NSString).pathExtension
    let extSuffix = (!ext.isEmpty && ext.utf8.count <= 32 && ext.utf8.count + 2 < 240) ? ".\(ext)" : ""
    let maxStemBytes = 240 - extSuffix.utf8.count
    let stem = extSuffix.isEmpty ? trimmed : String(trimmed.dropLast(extSuffix.count))
    for ch in stem {
        let chBytes = String(ch).utf8.count
        if byteCount + chBytes > maxStemBytes { break }
        bounded.append(ch)
        byteCount += chBytes
    }
    let result = bounded + extSuffix
    return result.isEmpty || result == "." || result == ".." ? "glidedrop_file" : result
}

private func macRfc5987Encode(_ s: String) -> String {
    var out = ""
    out.reserveCapacity(s.utf8.count)
    for byte in s.utf8 {
        let isAttrChar = (byte >= 0x41 && byte <= 0x5A) || // A-Z
                         (byte >= 0x61 && byte <= 0x7A) || // a-z
                         (byte >= 0x30 && byte <= 0x39) || // 0-9
                         byte == 0x21 || byte == 0x23 || byte == 0x24 || byte == 0x26 ||
                         byte == 0x2B || byte == 0x2D || byte == 0x2E || byte == 0x5E ||
                         byte == 0x5F || byte == 0x60 || byte == 0x7C || byte == 0x7E
        if isAttrChar {
            out.append(Character(UnicodeScalar(byte)))
        } else {
            out += String(format: "%%%02X", byte)
        }
    }
    return out
}

private func macStrictJsonInt(_ value: Any?) -> Int? {
    guard let num = value as? NSNumber,
          CFGetTypeID(num) != CFBooleanGetTypeID(),
          !CFNumberIsFloatType(num) else {
        return nil
    }
    let i64 = num.int64Value
    guard i64 >= Int64(Int.min), i64 <= Int64(Int.max) else { return nil }
    return Int(i64)
}

func macIsValidRelayClientId(_ clientId: String) -> Bool {
    guard clientId.utf8.count >= 1 && clientId.utf8.count <= 64 else { return false }
    return clientId.unicodeScalars.allSatisfy { s in
        (s.value >= 0x41 && s.value <= 0x5A) ||
        (s.value >= 0x61 && s.value <= 0x7A) ||
        (s.value >= 0x30 && s.value <= 0x39) ||
        s.value == 0x5F || s.value == 0x2D
    }
}

func macParseHardenedRelayControlJson(_ text: String) -> [String: Any]? {
    guard let data = text.data(using: .utf8), data.count <= 8192 else { return nil }
    let bytes = [UInt8](data)
    let n = bytes.count
    var i = 0

    func skipWS() {
        while i < n && (bytes[i] == 0x20 || bytes[i] == 0x09 || bytes[i] == 0x0A || bytes[i] == 0x0D) {
            i += 1
        }
    }

    func parseJsonString() -> String? {
        guard i < n, bytes[i] == 0x22 else { return nil }
        let start = i
        i += 1
        while i < n {
            let b = bytes[i]
            if b == 0x5C {
                i += 2
                if i > n { return nil }
            } else if b == 0x22 {
                i += 1
                var wrapped = Data([0x5B])
                wrapped.append(contentsOf: bytes[start..<i])
                wrapped.append(0x5D)
                guard let arr = (try? JSONSerialization.jsonObject(with: wrapped, options: [])) as? [String],
                      arr.count == 1 else {
                    return nil
                }
                return arr[0]
            } else if b < 0x20 {
                return nil
            } else {
                i += 1
            }
        }
        return nil
    }

    skipWS()
    guard i < n, bytes[i] == 0x7B else { return nil }
    i += 1
    skipWS()
    var seenKeys = Set<String>()
    if i < n && bytes[i] == 0x7D {
        i += 1
        skipWS()
        guard i == n else { return nil }
    } else {
        while true {
            skipWS()
            guard let key = parseJsonString(), seenKeys.insert(key).inserted else { return nil }
            skipWS()
            guard i < n, bytes[i] == 0x3A else { return nil }
            i += 1
            skipWS()
            guard i < n else { return nil }
            if bytes[i] == 0x7B || bytes[i] == 0x5B {
                return nil
            } else if bytes[i] == 0x22 {
                guard parseJsonString() != nil else { return nil }
            } else {
                let valStart = i
                while i < n && bytes[i] != 0x2C && bytes[i] != 0x7D &&
                      bytes[i] != 0x20 && bytes[i] != 0x09 && bytes[i] != 0x0A && bytes[i] != 0x0D {
                    i += 1
                }
                if i == valStart { return nil }
            }
            skipWS()
            guard i < n else { return nil }
            if bytes[i] == 0x2C {
                i += 1
                continue
            } else if bytes[i] == 0x7D {
                i += 1
                break
            } else {
                return nil
            }
        }
        skipWS()
        guard i == n else { return nil }
    }

    guard let msg = (try? JSONSerialization.jsonObject(with: data, options: [])) as? [String: Any],
          let type = msg["type"] as? String, !type.isEmpty else {
        return nil
    }
    for (_, val) in msg {
        if val is [String: Any] || val is [Any] { return nil }
    }
    if type == "pong" && msg["from"] == nil && msg["clientId"] == nil {
        return msg
    }
    let rawClientId: String?
    if let fromVal = msg["from"] {
        guard let s = fromVal as? String else { return nil }
        rawClientId = s
    } else if let cidVal = msg["clientId"] {
        guard let s = cidVal as? String else { return nil }
        rawClientId = s
    } else {
        rawClientId = nil
    }
    guard let clientId = rawClientId, macIsValidRelayClientId(clientId) else { return nil }
    return msg
}

enum MacRelayPullAction: Equatable {
    case emitEof(fileIndex: Int)
    case streamChunks(fileIndex: Int, range: Range<Int>)
    case reject
}

func macValidateRelayPull(fileIndex: Any?, startChunk: Any?, count: Any?, fileChunkCounts: [Int]) -> MacRelayPullAction {
    guard let fileIdx = macStrictJsonInt(fileIndex),
          let start = macStrictJsonInt(startChunk),
          fileIdx >= 0, fileIdx < fileChunkCounts.count, start >= 0 else {
        return .reject
    }
    let chunkCount = fileChunkCounts[fileIdx]
    if chunkCount == 0 {
        return start == 0 ? .emitEof(fileIndex: fileIdx) : .reject
    }
    guard start < chunkCount else { return .reject }
    let requestedCount: Int
    if let explicitCount = count {
        guard let c = macStrictJsonInt(explicitCount), c >= 1 else { return .reject }
        requestedCount = min(8, c)
    } else {
        requestedCount = 1
    }
    let sendCount = min(requestedCount, chunkCount - start)
    guard sendCount >= 1 else { return .reject }
    return .streamChunks(fileIndex: fileIdx, range: start..<(start + sendCount))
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
    private var rawKey = Data()
    private var curEncKey = SymmetricKey(size: .bits256)
    private var curAuthKey = SymmetricKey(size: .bits256)
    private var curPinProtected: Bool = false
    private var curRelayUrl: String = ""
    private var curSenderToken: String = ""

    private var lanPendingNonces: [String: Date] = [:]
    private var lanSessions: [String: Date] = [:]
    private var lanAuthFailures: Int = 0
    private var relayChallenges: [String: String] = [:]
    private var relayAuthFailures: [String: Int] = [:]
    private var relayTotalAuthFailures: Int = 0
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
        pin: String? = nil,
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
            var rawKey = macRandomBytes(32)
            let keyB64 = macB64UrlEncode(rawKey)
            let derived = macDeriveShareKeys(rawKey: rawKey, pin: pin)

            self.rawKey = rawKey
            macZeroData(&rawKey)
            self.curRoomId = roomId
            self.curRoomPrefix8 = roomData.prefix(8)
            self.curSenderName = senderName
            self.curFiles = resolved
            self.curTotalBytes = resolved.reduce(0) { $0 + $1.size }
            self.curEncKey = derived.encKey
            self.curAuthKey = derived.authKey
            self.curPinProtected = derived.pinProtected
            self.curSenderToken = macRandomHex(16)
            self.relaySentBytes = 0
            self.localSentBytes = 0
            self.relayStartTime = nil
            self.localStartTime = nil

            let pinSuffix = derived.pinProtected ? "&p=1" : ""
            let lanIp = macDetectPrimaryLanIpv4() ?? "127.0.0.1"
            let normalizedRelay = normalizeMacRelayUrl(relayWorkerUrl)
            self.curRelayUrl = normalizedRelay ?? ""
            let wanUrl: String
            if let r = normalizedRelay {
                var allowed = CharacterSet.alphanumerics
                allowed.insert(charactersIn: "-._~")
                let encW = r.addingPercentEncoding(withAllowedCharacters: allowed) ?? r
                wanUrl = "\(MAC_DEFAULT_WEB_RECEIVER_URL)#r=\(roomId)&k=\(keyB64)&w=\(encW)\(pinSuffix)"
            } else {
                wanUrl = ""
            }

            let tlsSetup = self.startLocalTlsListener(gen: gen, lanIp: lanIp, roomId: roomId, keyB64: keyB64, pinProtected: derived.pinProtected)
            let initial = MacBrowserShareState(
                active: true,
                roomId: roomId,
                localUrl: tlsSetup?.localUrl ?? "",
                localCertPin: tlsSetup?.shortPin ?? "",
                wanUrl: wanUrl,
                relayConfigured: normalizedRelay != nil,
                relayStatus: normalizedRelay != nil ? "Connecting encrypted relay…" : "Local TLS ready",
                statusText: derived.pinProtected ? "PIN protected · Waiting for QR scan / browser…" : "Waiting for QR scan / browser…",
                errorText: nil,
                fileCount: resolved.count,
                totalBytes: self.curTotalBytes,
                bytesSent: 0,
                speedBytesPerSec: 0,
                connectedBrowsers: 0,
                pinProtected: derived.pinProtected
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
        lanPendingNonces.removeAll()
        lanSessions.removeAll()
        lanAuthFailures = 0
        relayChallenges.removeAll()
        relayAuthFailures.removeAll()
        relayTotalAuthFailures = 0
        verifiedRelayClients.removeAll()
        relayReconnectAttempt = 0
        macZeroData(&rawKey)
        macZeroData(&curRoomPrefix8)
        curEncKey = SymmetricKey(size: .bits256)
        curAuthKey = SymmetricKey(size: .bits256)
        curPinProtected = false
        curSenderToken = ""
        curRoomId = ""
        curSenderName = ""
        curRelayUrl = ""
        curFiles.removeAll()
        curTotalBytes = 0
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

    private func startLocalTlsListener(gen: Int, lanIp: String, roomId: String, keyB64: String, pinProtected: Bool) -> (localUrl: String, shortPin: String)? {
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
        let pinSuffix = pinProtected ? "&p=1" : ""
        return ("https://\(formattedHost):\(boundPort)/s/\(roomId)#k=\(keyB64)\(pinSuffix)", shortPin)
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
            var contentLen = 0
            if let rawLen = hdrs["content-length"] {
                guard let parsedLen = Int(rawLen), parsedLen >= 0, parsedLen <= 32_768 else {
                    completion(nil, Data()); return
                }
                contentLen = parsedLen
            }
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

    private func buildSecurityHeaders(isHtml: Bool = false, cspNonce: String? = nil) -> String {
        var out = "X-Content-Type-Options: nosniff\r\n" +
                  "X-Frame-Options: DENY\r\n" +
                  "Cross-Origin-Resource-Policy: same-origin\r\n" +
                  "Referrer-Policy: no-referrer\r\n"
        if isHtml {
            let nonce = cspNonce ?? macRandomHex(16)
            out += "Content-Security-Policy: default-src 'none'; script-src 'nonce-\(nonce)'; style-src 'nonce-\(nonce)'; connect-src 'self'; img-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'\r\n"
        }
        return out
    }

    private func pruneLanSessions(now: Date = Date()) {
        lanSessions = lanSessions.filter { $0.value > now }
    }

    private func sendHttp(conn: NWConnection, code: Int, reason: String, contentType: String, body: Data, isHtml: Bool = false, cspNonce: String? = nil, extraHeaders: [String: String] = [:]) {
        var hdr = "HTTP/1.1 \(code) \(reason)\r\nContent-Type: \(contentType)\r\nContent-Length: \(body.count)\r\nCache-Control: no-store\r\n"
        hdr += buildSecurityHeaders(isHtml: isHtml, cspNonce: cspNonce)
        for (k, v) in extraHeaders { hdr += "\(k): \(v)\r\n" }
        hdr += "Connection: close\r\n\r\n"
        var out = Data(hdr.utf8)
        out.append(body)
        conn.send(content: out, completion: .contentProcessed { _ in conn.cancel() })
    }

    private func routeLanHttpRequest(conn: NWConnection, gen: Int, roomId: String, head: HttpHead, body: Data) {
        if (head.method == "GET" || head.method == "HEAD") && head.path == "/s/\(roomId)" {
            let now = Date()
            lanPendingNonces = lanPendingNonces.filter { $0.value > now }
            if lanPendingNonces.count > 32 { lanPendingNonces.removeAll() }
            let nonce = macRandomHex(16)
            let cspNonce = macRandomHex(16)
            lanPendingNonces[nonce] = now.addingTimeInterval(300)
            let html = buildMacLocalGateHtml(senderName: curSenderName, roomId: roomId, nonceHex: nonce, cspNonce: cspNonce, fileCount: curFiles.count, totalBytes: curTotalBytes)
            sendHttp(conn: conn, code: 200, reason: "OK", contentType: "text/html; charset=utf-8", body: head.method == "HEAD" ? Data() : Data(html.utf8), isHtml: true, cspNonce: cspNonce)
            return
        }

        if head.method == "POST" && head.path == "/a/\(roomId)" {
            if let fetchSite = head.headers["sec-fetch-site"]?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
               fetchSite == "cross-site" {
                sendHttp(conn: conn, code: 403, reason: "Forbidden", contentType: "application/json", body: Data("{\"ok\":false}".utf8))
                return
            }
            if lanAuthFailures >= MAX_LAN_AUTH_FAILURES {
                sendHttp(conn: conn, code: 429, reason: "Too Many Requests", contentType: "application/json", body: Data("{\"error\":\"locked\",\"remaining\":0}".utf8))
                return
            }
            let now = Date()
            func failLanAuth() {
                lanAuthFailures += 1
                if lanAuthFailures >= MAX_LAN_AUTH_FAILURES {
                    lanPendingNonces.removeAll()
                    sendHttp(conn: conn, code: 429, reason: "Too Many Requests", contentType: "application/json", body: Data("{\"error\":\"locked\",\"remaining\":0}".utf8))
                } else {
                    lanPendingNonces = lanPendingNonces.filter { $0.value > now }
                    if lanPendingNonces.count >= 32 { lanPendingNonces.removeAll() }
                    let nextNonce = macRandomHex(16)
                    lanPendingNonces[nextNonce] = now.addingTimeInterval(300)
                    let rem = MAX_LAN_AUTH_FAILURES - lanAuthFailures
                    let payload = (try? JSONSerialization.data(withJSONObject: ["error": "invalid_pin", "nonce": nextNonce, "remaining": rem])) ?? Data("{\"error\":\"invalid_pin\"}".utf8)
                    sendHttp(conn: conn, code: 403, reason: "Forbidden", contentType: "application/json", body: payload)
                }
            }
            guard let obj = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any],
                  let nonce = obj["nonce"] as? String,
                  let proofStr = obj["proof"] as? String,
                  let exp = lanPendingNonces.removeValue(forKey: nonce), exp > now,
                  let providedSig = macB64UrlDecode(proofStr) else {
                failLanAuth()
                return
            }
            let expectedSig = Data(HMAC<SHA256>.authenticationCode(for: Data("lan|\(roomId)|\(nonce)".utf8), using: curAuthKey))
            guard macConstTimeEqual(expectedSig, providedSig) else {
                failLanAuth()
                return
            }
            lanAuthFailures = 0
            pruneLanSessions(now: now)
            while lanSessions.count >= 64, let oldest = lanSessions.min(by: { $0.value < $1.value })?.key {
                lanSessions.removeValue(forKey: oldest)
            }
            let cookieVal = macRandomHex(24)
            lanSessions[cookieVal] = now.addingTimeInterval(30 * 60)
            curState?.statusText = "Browser authenticated via TLS + QR key"
            emitState(gen)
            let json = buildManifestJson()
            let setCookie = "\(MAC_LAN_COOKIE_NAME)=\(cookieVal); Path=/; Max-Age=1800; HttpOnly; Secure; SameSite=Strict"
            sendHttp(conn: conn, code: 200, reason: "OK", contentType: "application/json; charset=utf-8", body: json, extraHeaders: ["Set-Cookie": setCookie])
            return
        }

        if head.path.hasPrefix("/d/\(roomId)/") {
            let now = Date()
            pruneLanSessions(now: now)
            guard let tok = extractCookie(head.headers["cookie"]), let exp = lanSessions[tok], exp > now else {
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
        let safeName = macSafeShareFileName(file.name)
        let asciiFallback = String(safeName.unicodeScalars.map { ($0.value >= 0x20 && $0.value <= 0x7E && $0 != "\"" && $0 != "\\" && $0 != ";") ? Character($0) : "_" })
        let encodedName = macRfc5987Encode(safeName)
        var hdr = partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n"
        hdr += "Content-Type: application/octet-stream\r\n"
        hdr += "Content-Disposition: attachment; filename=\"\(asciiFallback)\"; filename*=UTF-8''\(encodedName)\r\n"
        hdr += "Accept-Ranges: bytes\r\n"
        if partial { hdr += "Content-Range: bytes \(start)-\(end)/\(total)\r\n" }
        hdr += "Content-Length: \(contentLen)\r\nCache-Control: no-store\r\n"
        hdr += buildSecurityHeaders()
        hdr += "Connection: close\r\n\r\n"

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
        let hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Disposition: attachment; filename=\"GlideDrop-files.zip\"; filename*=UTF-8''GlideDrop-files.zip\r\nCache-Control: no-store\r\n" + buildSecurityHeaders() + "Connection: close\r\n\r\n"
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
        relayTotalAuthFailures = 0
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
        guard let msg = macParseHardenedRelayControlJson(text),
              let type = msg["type"] as? String else { return }
        if type == "pong" { return }
        guard let clientId = (msg["from"] as? String) ?? (msg["clientId"] as? String),
              macIsValidRelayClientId(clientId) else { return }

        switch type {
        case "peer_joined", "hello":
            if !verifiedRelayClients.contains(clientId) {
                if relayTotalAuthFailures >= MAX_RELAY_ROOM_AUTH_FAILURES ||
                    (relayAuthFailures[clientId] ?? 0) >= MAX_RELAY_CLIENT_AUTH_FAILURES {
                    if let resp = try? JSONSerialization.data(withJSONObject: ["type": "auth_locked", "to": clientId]),
                       let str = String(data: resp, encoding: .utf8) {
                        task.send(.string(str)) { _ in }
                    }
                    return
                }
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
            if relayTotalAuthFailures >= MAX_RELAY_ROOM_AUTH_FAILURES ||
                (relayAuthFailures[clientId] ?? 0) >= MAX_RELAY_CLIENT_AUTH_FAILURES {
                relayChallenges.removeValue(forKey: clientId)
                if let resp = try? JSONSerialization.data(withJSONObject: ["type": "auth_locked", "to": clientId]),
                   let str = String(data: resp, encoding: .utf8) {
                    task.send(.string(str)) { _ in }
                }
                return
            }
            func failRelayAuth() {
                let fails = (relayAuthFailures[clientId] ?? 0) + 1
                relayAuthFailures[clientId] = fails
                relayTotalAuthFailures += 1
                if fails >= MAX_RELAY_CLIENT_AUTH_FAILURES || relayTotalAuthFailures >= MAX_RELAY_ROOM_AUTH_FAILURES {
                    relayChallenges.removeValue(forKey: clientId)
                    if let resp = try? JSONSerialization.data(withJSONObject: ["type": "auth_locked", "to": clientId]),
                       let str = String(data: resp, encoding: .utf8) {
                        task.send(.string(str)) { _ in }
                    }
                } else {
                    let nextNonce = macRandomHex(16)
                    relayChallenges[clientId] = nextNonce
                    let rem = min(MAX_RELAY_CLIENT_AUTH_FAILURES - fails, MAX_RELAY_ROOM_AUTH_FAILURES - relayTotalAuthFailures)
                    if let resp = try? JSONSerialization.data(withJSONObject: ["type": "auth_failed", "to": clientId, "nonce": nextNonce, "remaining": rem]),
                       let str = String(data: resp, encoding: .utf8) {
                        task.send(.string(str)) { _ in }
                    }
                }
            }
            guard let nonce = msg["nonce"] as? String,
                  let proofStr = msg["proof"] as? String,
                  let expectedNonce = relayChallenges[clientId],
                  expectedNonce == nonce,
                  let providedSig = macB64UrlDecode(proofStr) else {
                failRelayAuth()
                return
            }
            let expectedSig = Data(HMAC<SHA256>.authenticationCode(for: Data("rx-proof|\(roomId)|\(nonce)".utf8), using: curAuthKey))
            guard macConstTimeEqual(expectedSig, providedSig) else {
                failRelayAuth()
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
            guard verifiedRelayClients.contains(clientId) else { return }
            let action = macValidateRelayPull(
                fileIndex: msg["fileIndex"],
                startChunk: msg["startChunk"],
                count: msg["count"],
                fileChunkCounts: curFiles.map { $0.chunkCount }
            )
            switch action {
            case .reject:
                return
            case .emitEof(let fileIdx):
                if let resp = try? JSONSerialization.data(withJSONObject: ["type": "file_eof", "to": clientId, "fileIndex": fileIdx]),
                   let str = String(data: resp, encoding: .utf8) {
                    task.send(.string(str)) { _ in }
                }
                return
            case .streamChunks(let fileIdx, let range):
                let file = curFiles[fileIdx]
                relayStartTime = relayStartTime ?? Date()
                if fileHandles[fileIdx] == nil {
                    fileHandles[fileIdx] = try? FileHandle(forReadingFrom: file.url)
                }
                guard let fh = fileHandles[fileIdx] else { return }
                for c in range {
                    if sessionGen != gen { break }
                    let offset = UInt64(c) * UInt64(MAC_RELAY_CHUNK_BYTES)
                    guard offset <= UInt64(max(0, file.size)) else { break }
                    let plainLen = Int(min(Int64(MAC_RELAY_CHUNK_BYTES), file.size - Int64(offset)))
                    guard plainLen > 0 else { break }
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
            }
        case "file_done":
            guard verifiedRelayClients.contains(clientId) else { return }
            if let fileIdx = macStrictJsonInt(msg["fileIndex"]), let fh = fileHandles.removeValue(forKey: fileIdx) {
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

    private func buildMacLocalGateHtml(senderName: String, roomId: String, nonceHex: String, cspNonce: String, fileCount: Int, totalBytes: Int64) -> String {
        let escSender = macEscapeHtml(senderName)
        let sizeStr = ByteCountFormatter.string(fromByteCount: totalBytes, countStyle: .file)
        return """
        <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <meta name="referrer" content="no-referrer">
        <title>GlideDrop · Encrypted Same Wi-Fi Receive</title>
        <style nonce="\(cspNonce)">
        :root{color-scheme:light;--bg:linear-gradient(180deg,#d2e3fa 0%,#ebf2fc 100%);--fg:#0f172a;--muted:#475569;--card:rgba(255,255,255,.86);--row:rgba(241,245,249,.9);--border:rgba(15,23,42,.10);--btn-bg:rgba(0,108,224,.12);--btn-fg:#005ec4;--pri-bg:#006ce0;--pri-fg:#fff;--ok-bg:rgba(34,197,94,.14);--ok-fg:#15803d;--err-fg:#b91c1c;--in-bg:rgba(255,255,255,.9)}
        @media(prefers-color-scheme:dark){:root{color-scheme:dark;--bg:radial-gradient(circle at top,#111c36 0%,#060a14 70%);--fg:#f8fafc;--muted:#94a3b8;--card:rgba(22,28,45,.90);--row:rgba(255,255,255,.07);--border:rgba(255,255,255,.14);--btn-bg:rgba(56,152,255,.22);--btn-fg:#60a5fa;--pri-bg:#0a84ff;--pri-fg:#fff;--ok-bg:rgba(48,209,88,.18);--ok-fg:#4ade80;--err-fg:#f87171;--in-bg:rgba(15,23,42,.65)}}
        *{box-sizing:border-box}
        body{margin:0;min-height:100vh;display:grid;place-items:center;padding:20px;font-family:-apple-system,BlinkMacSystemFont,"SF Pro Text",Segoe UI,sans-serif;background:var(--bg);color:var(--fg)}
        .card{width:100%;max-width:480px;background:var(--card);backdrop-filter:blur(22px);-webkit-backdrop-filter:blur(22px);border:1px solid var(--border);border-radius:22px;padding:24px;box-shadow:0 24px 60px rgba(0,0,0,.22);display:flex;flex-direction:column;gap:16px}
        .head{display:flex;align-items:center;justify-content:space-between;gap:12px}
        .brand{font-size:1.15rem;font-weight:700;letter-spacing:-.01em;color:var(--fg)}
        .badge{padding:4px 10px;border-radius:999px;font-size:.75rem;font-weight:600;background:var(--ok-bg);color:var(--ok-fg)}
        .sub{margin:0;font-size:.88rem;color:var(--muted);line-height:1.4}
        .pin-box{display:flex;flex-direction:column;gap:10px;padding:14px;border-radius:14px;background:var(--row);border:1px solid var(--border)}
        .pin-title{font-size:.9rem;font-weight:700;color:var(--fg)}
        .pin-row{display:flex;gap:8px;align-items:center}
        .pin-in{flex:1;min-width:0;padding:10px 12px;border-radius:10px;border:1px solid var(--border);background:var(--in-bg);color:var(--fg);font-size:.92rem;outline:none}
        .pin-toggle{padding:10px 12px;border-radius:10px;border:1px solid var(--border);background:var(--btn-bg);color:var(--btn-fg);font-size:.82rem;font-weight:600;cursor:pointer}
        .pin-err{margin:0;font-size:.8rem;color:var(--err-fg);font-weight:500}
        .hidden{display:none!important}
        .list{display:flex;flex-direction:column;gap:10px}
        .row{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 14px;border-radius:14px;background:var(--row);border:1px solid var(--border)}
        .meta{min-width:0;flex:1}.name{font-weight:600;font-size:.92rem;color:var(--fg);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.sz{margin-top:2px;font-size:.78rem;color:var(--muted);font-variant-numeric:tabular-nums}
        .btn,.primary{display:inline-block;text-decoration:none;font-weight:600;border-radius:999px;text-align:center;border:none;cursor:pointer}.btn{padding:8px 14px;background:var(--btn-bg);color:var(--btn-fg);font-size:.82rem;flex-shrink:0}
        .primary{display:block;width:100%;padding:12px 16px;background:var(--pri-bg);color:var(--pri-fg);font-size:.92rem}
        .primary:disabled{opacity:.55;cursor:default}
        </style></head>
        <body><main class="card"><div class="head"><div class="brand">GlideDrop Encrypted Wi-Fi</div><span class="badge">TLS 1.3 · E2EE</span></div>
        <p id="sub" class="sub">Verifying QR key with \(escSender) (\(fileCount) item(s), \(sizeStr))…</p>
        <div id="pin-box" class="pin-box hidden">
          <div class="pin-title">PIN Required</div>
          <p class="sub">Enter the optional PIN shared by \(escSender).</p>
          <div class="pin-row">
            <input id="pin-input" class="pin-in" type="password" maxlength="32" autocomplete="off" placeholder="Enter PIN" />
            <button id="pin-toggle" class="pin-toggle" type="button">Show</button>
          </div>
          <p id="pin-err" class="pin-err hidden"></p>
          <button id="pin-submit" class="primary" type="button">Unlock Files</button>
        </div>
        <div id="list" class="list"></div><div id="zip-wrap"></div></main>
        <script nonce="\(cspNonce)">
        (async function(){
          const sub=document.getElementById('sub'),list=document.getElementById('list'),zipWrap=document.getElementById('zip-wrap');
          const pinBox=document.getElementById('pin-box'),pinIn=document.getElementById('pin-input'),pinToggle=document.getElementById('pin-toggle'),pinErr=document.getElementById('pin-err'),pinBtn=document.getElementById('pin-submit');
          const room='\(roomId)';
          let activeNonce='\(nonceHex)';
          const hash=location.hash.startsWith('#')?location.hash.slice(1):'';
          const params=new URLSearchParams(hash);
          const kB64=params.get('k')||'';
          let pinRequired=params.get('p')==='1';
          if(!kB64){sub.textContent='Missing encryption key in QR link.';return;}
          function b64uToBytes(s){const p=s.replace(/-/g,'+').replace(/_/g,'/')+'==='.slice((s.length+3)%4);const b=atob(p);const u=new Uint8Array(b.length);for(let i=0;i<b.length;i++)u[i]=b.charCodeAt(i);return u;}
          function bytesToB64u(u){let b='';for(let i=0;i<u.length;i++)b+=String.fromCharCode(u[i]);return btoa(b).replace(/\\+/g,'-').replace(/\\//g,'_').replace(/=+$/,'');}
          function fmt(n){if(n<1024)return n+' B';const u=['KB','MB','GB','TB'];let v=n/1024,i=0;while(v>=1024&&i<u.length-1){v/=1024;i++;}return v.toFixed(1)+' '+u[i];}
          function normPin(s){return (s||'').trim().replace(/[\\x00-\\x1f\\x7f]/g,'').normalize('NFC').slice(0,32);}
          const te=new TextEncoder();
          let rawKey=null;
          try{
            rawKey=b64uToBytes(kB64);
            if(rawKey.length!==32)throw new Error('Invalid key length.');
          }catch(e){
            if(rawKey)rawKey.fill(0);
            sub.textContent='Verification error: '+(e&&e.message?e.message:'Invalid key');
            return;
          }
          function showPinErr(msg){pinErr.textContent=msg;pinErr.classList.remove('hidden');}
          function clearPinErr(){pinErr.textContent='';pinErr.classList.add('hidden');}
          pinToggle.addEventListener('click',function(){
            const show=pinIn.type==='password';
            pinIn.type=show?'text':'password';
            pinToggle.textContent=show?'Hide':'Show';
          });
          async function deriveAuthKey(pin){
            let master=rawKey;
            if(pin){
              const pinPrefix=te.encode('glidedrop-pin-v1:');
              const salt=new Uint8Array(pinPrefix.length+rawKey.length);
              salt.set(pinPrefix,0);salt.set(rawKey,pinPrefix.length);
              const pinBytes=te.encode(pin);
              const baseKey=await crypto.subtle.importKey('raw',pinBytes,'PBKDF2',false,['deriveBits']);
              pinBytes.fill(0);
              const bits=await crypto.subtle.deriveBits({name:'PBKDF2',hash:'SHA-256',salt,iterations:100000},baseKey,256);
              salt.fill(0);
              master=new Uint8Array(bits);
            }
            const authPrefix=te.encode('glidedrop-auth-v1:');
            const authIn=new Uint8Array(authPrefix.length+master.length);
            authIn.set(authPrefix,0);authIn.set(master,authPrefix.length);
            if(pin)master.fill(0);
            const authMat=await crypto.subtle.digest('SHA-256',authIn);
            authIn.fill(0);
            const authKey=await crypto.subtle.importKey('raw',authMat,{name:'HMAC',hash:'SHA-256'},false,['sign']);
            new Uint8Array(authMat).fill(0);
            return authKey;
          }
          function renderManifest(m){
            pinBox.classList.add('hidden');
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
          }
          async function submitAuth(pin){
            if(!rawKey)return;
            pinBtn.disabled=true;
            try{
              const authKey=await deriveAuthKey(pin);
              const sig=await crypto.subtle.sign('HMAC',authKey,te.encode('lan|'+room+'|'+activeNonce));
              const resp=await fetch('/a/'+room,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({nonce:activeNonce,proof:bytesToB64u(new Uint8Array(sig))})});
              if(resp.ok){
                rawKey.fill(0);rawKey=null;
                const m=await resp.json();
                renderManifest(m);
                return;
              }
              let errBody={};
              try{errBody=await resp.json();}catch(_){}
              if(resp.status===429||errBody.error==='locked'){
                rawKey.fill(0);rawKey=null;
                pinBox.classList.add('hidden');
                sub.textContent='Too many incorrect PIN attempts. Ask the sender for a new link.';
                return;
              }
              if(resp.status===403&&errBody.error==='invalid_pin'){
                if(errBody.nonce)activeNonce=errBody.nonce;
                const rem=typeof errBody.remaining==='number'?errBody.remaining:'';
                const wasAuto=!pinRequired;
                pinRequired=true;
                pinBox.classList.remove('hidden');
                sub.textContent='From \(escSender) · PIN Required (\(fileCount) item(s), \(sizeStr))';
                showPinErr((wasAuto?'This link requires a PIN':'Incorrect PIN')+(rem!==''?' ('+rem+' attempt(s) remaining).':'.'));
                pinBtn.disabled=false;
                pinIn.focus();
                return;
              }
              sub.textContent='QR authentication failed ('+resp.status+').';
            }catch(e){
              sub.textContent='Verification error: '+(e&&e.message?e.message:'Failed');
            }finally{
              if(rawKey)pinBtn.disabled=false;
            }
          }
          function onUnlock(){
            clearPinErr();
            const pin=normPin(pinIn.value);
            if(!pin){showPinErr('Enter PIN.');pinIn.focus();return;}
            submitAuth(pin);
          }
          pinBtn.addEventListener('click',onUnlock);
          pinIn.addEventListener('keydown',function(ev){if(ev.key==='Enter'){ev.preventDefault();onUnlock();}});
          if(pinRequired){
            sub.textContent='From \(escSender) · PIN Required (\(fileCount) item(s), \(sizeStr))';
            pinBox.classList.remove('hidden');
            pinIn.focus();
          }else{
            await submitAuth('');
          }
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

struct MacBrowserShareSetupSheet: View {
    let p: MacThemePalette
    let fileCount: Int
    let totalBytes: Int64
    @Binding var pinDraft: String
    let onCreateLink: () -> Void
    let onCancel: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                ZStack {
                    Circle()
                        .fill(p.indigoSubtle)
                        .frame(width: 40, height: 40)
                    Image(systemName: "qrcode")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.indigoText)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Create Link")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("\(fileCount) file(s) · \(ByteCountFormatter.string(fromByteCount: totalBytes, countStyle: .file))")
                        .font(.system(size: 12).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
            }

            VStack(alignment: .leading, spacing: 6) {
                Text("Optional PIN")
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundColor(p.textPrimary)
                TextField("Optional PIN (leave empty for no PIN)", text: Binding(
                    get: { pinDraft },
                    set: { pinDraft = $0.count > 32 ? String($0.prefix(32)) : $0 }
                ))
                    .textFieldStyle(.roundedBorder)
                Text("Protect the link with a PBKDF2-SHA256 PIN, or leave blank for one-tap QR access.")
                    .font(.system(size: 11))
                    .foregroundColor(p.textSecondary)
            }

            HStack(spacing: 10) {
                Button(action: onCancel) {
                    Text("Cancel")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(
                            Capsule()
                                .fill(p.bgSubtle.opacity(p.isDark ? 0.75 : 0.85))
                                .overlay(Capsule().stroke(p.border.opacity(0.75), lineWidth: 0.75))
                        )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))

                Button(action: onCreateLink) {
                    Text("Create Link")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundColor(.white)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(Capsule().fill(p.indigo))
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            }
        }
        .padding(18)
        .frame(width: 400)
        .macGlassCard(cornerRadius: 22, palette: p)
    }
}

struct MacBrowserShareSheet: View {
    let p: MacThemePalette
    let state: MacBrowserShareState
    @Binding var relayWorkerUrl: String
    @Binding var mode: String
    @Binding var relayDraft: String
    @Binding var editingRelay: Bool
    @Binding var pinDraft: String
    let onCopyLink: (String) -> Void
    let onSaveRelayUrl: (String) -> Void
    let onUpdatePin: (String) -> Void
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
                if state.pinProtected {
                    Text("PIN Protected")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(p.indigoText)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 4)
                        .background(Capsule().fill(p.indigoSubtle))
                }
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
                        TextField("Optional PIN (leave empty for no PIN)", text: Binding(
                            get: { pinDraft },
                            set: { pinDraft = $0.count > 32 ? String($0.prefix(32)) : $0 }
                        ))
                            .textFieldStyle(.roundedBorder)
                        Button("Update Link") {
                            onUpdatePin(pinDraft)
                        }
                        .buttonStyle(.bordered)
                    }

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
