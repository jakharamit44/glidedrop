import Foundation
import AppKit
import AVFoundation
import SwiftUI
import CoreImage
import CryptoKit
import CommonCrypto
import Network
import Security
import Vision
import zlib

let MAC_DEFAULT_RELAY_URL = "https://glidedrop-relay.ajak4405.workers.dev"
let MAC_DEFAULT_WEB_RECEIVER_URL = "https://glidedrop.vercel.app/receive"
private let MAC_RELAY_CHUNK_BYTES = 524_288
private let MAC_LAN_COOKIE_NAME = "__Host-gd"
private let MAX_LAN_AUTH_FAILURES = 5
private let MAX_RELAY_CLIENT_AUTH_FAILURES = 5
private let MAX_RELAY_ROOM_AUTH_FAILURES = 15

func macShareChunkCount(_ size: Int64) -> Int {
    guard size > 0 else { return 0 }
    let chunkSize = Int64(MAC_RELAY_CHUNK_BYTES)
    let count = size / chunkSize + (size % chunkSize == 0 ? 0 : 1)
    return Int(count)
}

func macCheckedShareTotalBytes(_ sizes: [Int64]) -> Int64? {
    var total: Int64 = 0
    for size in sizes {
        guard size >= 0 else { return nil }
        let (next, overflow) = total.addingReportingOverflow(size)
        guard !overflow else { return nil }
        total = next
    }
    return total
}

struct MacBrowserShareState: Equatable {
    var active: Bool
    var roomId: String
    var localUrl: String
    var localCertPin: String
    var wanUrl: String
    var relayConfigured: Bool
    var relayStatus: String
    var statusText: String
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

func macDeriveShareKeys(
    rawKey: Data,
    pin: String? = nil,
    pbkdf: (UnsafePointer<Int8>?, Int, UnsafePointer<UInt8>?, Int, UInt32, UnsafeMutablePointer<UInt8>?, Int) -> Int32 = { pinPtr, pinLen, saltPtr, saltLen, rounds, outPtr, outLen in
        CCKeyDerivationPBKDF(
            CCPBKDFAlgorithm(kCCPBKDF2),
            pinPtr,
            pinLen,
            saltPtr,
            saltLen,
            CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
            rounds,
            outPtr,
            outLen
        )
    }
) -> (encKey: SymmetricKey, authKey: SymmetricKey, pinProtected: Bool)? {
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
                    pbkdf(
                        pinBuf.bindMemory(to: Int8.self).baseAddress,
                        pinBuf.count,
                        saltBuf.bindMemory(to: UInt8.self).baseAddress,
                        saltBuf.count,
                        100_000,
                        outBuf.bindMemory(to: UInt8.self).baseAddress,
                        32
                    )
                }
            }
        }
        macZeroData(&salt)
        macZeroData(&pinUtf8)
        guard status == kCCSuccess else {
            macZeroData(&derivedMaster)
            return nil
        }
        master = derivedMaster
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

func macFormatSpeed(_ bps: Int64) -> String {
    if bps <= 0 { return "0 Mbps" }
    let bitsPerSec = Double(bps) * 8.0
    if bitsPerSec >= 1_000_000_000.0 {
        return String(format: "%.2f Gbps", bitsPerSec / 1_000_000_000.0)
    } else if bitsPerSec >= 1_000_000.0 {
        return String(format: "%.1f Mbps", bitsPerSec / 1_000_000.0)
    } else if bitsPerSec >= 1_000.0 {
        return String(format: "%.1f Kbps", bitsPerSec / 1_000.0)
    } else {
        return "\(Int64(bitsPerSec)) bps"
    }
}

final class MacBrowserShareEngine: NSObject {
    private let queue = DispatchQueue(label: "io.github.jakharamit44.glidedrop.browsershare", qos: .userInitiated)
    private var sessionGen: Int = 0
    private var listener: NWListener?
    private var wsTask: URLSessionWebSocketTask?
    private var wsSession: URLSession?
    private var pingTimer: DispatchSourceTimer?
    private var onState: ((MacBrowserShareState?) -> Void)?
#if GLIDEDROP_TESTING
    var onLanHttpRequest: (() -> Void)?
#endif

    private var curState: MacBrowserShareState?
    private var curRoomId: String = ""
    private var curRoomPrefix8 = Data()
    private var curSenderName: String = ""
    private var curFiles: [MacShareFileEntry] = []
    private var curTotalBytes: Int64 = 0
    private var curEncKey = SymmetricKey(size: .bits256)
    private var curAuthKey = SymmetricKey(size: .bits256)
    private var curPinProtected: Bool = false
    private var curRelayUrl: String = ""
    private var curSenderToken: String = ""

    private var lanPendingNonces: [String: Date] = [:]
    private var lanSessions: [String: Date] = [:]
    private var lanAuthFailures: Int = 0
    private var lanExpectedHost: String? = nil
    private var activeUnauthLanConnections: Int = 0
    private let maxUnauthLanConnections: Int = 16
    private let lanReadTimeoutSeconds: TimeInterval = 10.0
    private var relayChallenges: [String: String] = [:]
    private var relayAuthFailures: [String: Int] = [:]
    private var relayTotalAuthFailures: Int = 0
    private var verifiedRelayClients: Set<String> = []
    private var relayReconnectAttempt: Int = 0
    private var fileHandles: [Int: FileHandle] = [:]
    private var activeLanConnections: [ObjectIdentifier: NWConnection] = [:]
    private var lanCancelled: Bool = false
    private var relaySentBytes: Int64 = 0
    private var relayStartTime: Date?
    private var localStartTime: Date?
    private var localSentBytes: Int64 = 0
    private var localStreamTotalBytes: Int64 = 0
    private var lastEmitTime: TimeInterval = 0
    private var tempNotesDir: URL? = nil
    private var ffiSenderHandle: Int64 = 0
    private var rustProc: Process? = nil
    private var rustStdin: FileHandle? = nil
    private var rustStdout: FileHandle? = nil
    private var rustStdoutBuf = Data()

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
            guard !resolved.isEmpty,
                  let totalBytes = macCheckedShareTotalBytes(resolved.map(\.size)) else {
                if let notesDir = self.tempNotesDir {
                    try? FileManager.default.removeItem(at: notesDir)
                    self.tempNotesDir = nil
                }
                DispatchQueue.main.async { onStateChanged(nil) }
                return
            }

            self.sessionGen += 1
            let gen = self.sessionGen
            if RustCoreFfi.shared.isLoaded,
               self.tryStartFfiSender(
                   gen: gen,
                   resolved: resolved,
                   senderName: senderName,
                   relayWorkerUrl: relayWorkerUrl,
                   pin: pin
               ) {
                return
            }
            if let binPath = resolveTransportBinaryPath(),
               self.tryStartRustSender(
                   gen: gen,
                   binPath: binPath,
                   resolved: resolved,
                   senderName: senderName,
                   relayWorkerUrl: relayWorkerUrl,
                   pin: pin
               ) {
                return
            }
            let roomData = macRandomBytes(16)
            let roomId = roomData.map { String(format: "%02x", $0) }.joined()
            var rawKey = macRandomBytes(32)
            let keyB64 = macB64UrlEncode(rawKey)
            guard let derived = macDeriveShareKeys(rawKey: rawKey, pin: pin) else {
                macZeroData(&rawKey)
                self.curState = MacBrowserShareState(
                    active: false,
                    roomId: "",
                    localUrl: "",
                    localCertPin: "",
                    wanUrl: "",
                    relayConfigured: false,
                    relayStatus: "PIN derivation failed",
                    statusText: "Unable to derive encryption keys securely.",
                    fileCount: 0,
                    totalBytes: 0,
                    bytesSent: 0,
                    speedBytesPerSec: 0,
                    connectedBrowsers: 0,
                    pinProtected: false
                )
                self.emitState(gen)
                return
            }
            macZeroData(&rawKey)
            self.curRoomId = roomId
            self.curRoomPrefix8 = roomData.prefix(8)
            self.curSenderName = senderName
            self.curFiles = resolved
            self.curTotalBytes = totalBytes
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
        if ffiSenderHandle > 0 {
            let h = ffiSenderHandle
            ffiSenderHandle = 0
            RustCoreFfi.shared.browserShareStop(handle: h)
        }
        if let stdin = rustStdin {
            try? stdin.write(contentsOf: Data("{\"cmd\":\"stop\"}\n".utf8))
            try? stdin.close()
            rustStdin = nil
        }
        rustStdout?.readabilityHandler = nil
        try? rustStdout?.close()
        rustStdout = nil
        rustStdoutBuf.removeAll()
        if let proc = rustProc {
            rustProc = nil
            if proc.isRunning {
                proc.terminate()
            }
        }
        listener?.cancel()
        listener = nil
        lanExpectedHost = nil
        activeUnauthLanConnections = 0
        pingTimer?.cancel()
        pingTimer = nil
        wsTask?.cancel(with: .normalClosure, reason: nil)
        wsTask = nil
        wsSession?.invalidateAndCancel()
        wsSession = nil
        macCleanupQrSharePngFiles()
        for (_, fh) in fileHandles { try? fh.close() }
        fileHandles.removeAll()
        for (_, c) in activeLanConnections { c.cancel() }
        activeLanConnections.removeAll()
        lanCancelled = false
        localStreamTotalBytes = 0
        if let notesDir = tempNotesDir {
            tempNotesDir = nil
            try? FileManager.default.removeItem(at: notesDir)
        }
        lanPendingNonces.removeAll()
        lanSessions.removeAll()
        lanAuthFailures = 0
        relayChallenges.removeAll()
        relayAuthFailures.removeAll()
        relayTotalAuthFailures = 0
        verifiedRelayClients.removeAll()
        relayReconnectAttempt = 0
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

    private func tryStartFfiSender(
        gen: Int,
        resolved: [MacShareFileEntry],
        senderName: String,
        relayWorkerUrl: String,
        pin: String?
    ) -> Bool {
        let lanIp = macDetectPrimaryLanIpv4() ?? "127.0.0.1"
        let filesArr: [[String: Any]] = resolved.map { f in
            ["name": f.name, "path": f.url.path]
        }
        var cfg: [String: Any] = [
            "sender_name": senderName,
            "lan_host": lanIp,
            "relay_url": relayWorkerUrl,
            "web_receiver_url": MAC_DEFAULT_WEB_RECEIVER_URL,
            "files": filesArr,
        ]
        let cleanPin = macNormalizeSharePin(pin)
        if !cleanPin.isEmpty {
            cfg["pin"] = cleanPin
        }
        guard let cfgData = try? JSONSerialization.data(withJSONObject: cfg),
              let cfgJson = String(data: cfgData, encoding: .utf8) else {
            return false
        }
        let handle = RustCoreFfi.shared.browserShareStart(configJson: cfgJson) { [weak self] jsonLine in
            guard let lineData = jsonLine.data(using: .utf8) else { return }
            self?.queue.async {
                guard let self = self, self.sessionGen == gen else { return }
                self.handleRustSenderLine(gen: gen, data: lineData)
            }
        }
        guard handle > 0 else { return false }
        self.ffiSenderHandle = handle
        return true
    }

    private func tryStartRustSender(
        gen: Int,
        binPath: String,
        resolved: [MacShareFileEntry],
        senderName: String,
        relayWorkerUrl: String,
        pin: String?
    ) -> Bool {
        let lanIp = macDetectPrimaryLanIpv4() ?? "127.0.0.1"
        let filesArr: [[String: Any]] = resolved.map { f in
            ["name": f.name, "path": f.url.path]
        }
        var cfg: [String: Any] = [
            "sender_name": senderName,
            "lan_host": lanIp,
            "relay_url": relayWorkerUrl,
            "web_receiver_url": MAC_DEFAULT_WEB_RECEIVER_URL,
            "files": filesArr,
        ]
        let cleanPin = macNormalizeSharePin(pin)
        if !cleanPin.isEmpty {
            cfg["pin"] = cleanPin
        }
        guard var cfgData = try? JSONSerialization.data(withJSONObject: cfg) else {
            return false
        }
        cfgData.append(0x0A)

        let proc = Process()
        let inPipe = Pipe()
        let outPipe = Pipe()
        proc.executableURL = URL(fileURLWithPath: binPath)
        proc.arguments = ["browser-share"]
        proc.standardInput = inPipe
        proc.standardOutput = outPipe
        proc.standardError = FileHandle.nullDevice
        do {
            try proc.run()
        } catch {
            try? inPipe.fileHandleForReading.close()
            try? inPipe.fileHandleForWriting.close()
            try? outPipe.fileHandleForReading.close()
            try? outPipe.fileHandleForWriting.close()
            return false
        }

        self.rustProc = proc
        self.rustStdin = inPipe.fileHandleForWriting
        self.rustStdout = outPipe.fileHandleForReading
        self.rustStdoutBuf.removeAll()
        outPipe.fileHandleForReading.readabilityHandler = { [weak self] fh in
            let chunk = fh.availableData
            guard !chunk.isEmpty else {
                fh.readabilityHandler = nil
                return
            }
            self?.queue.async {
                guard let self = self, self.sessionGen == gen else { return }
                self.rustStdoutBuf.append(chunk)
                while let nl = self.rustStdoutBuf.firstIndex(of: 0x0A) {
                    let lineData = self.rustStdoutBuf.subdata(in: self.rustStdoutBuf.startIndex..<nl)
                    self.rustStdoutBuf.removeSubrange(self.rustStdoutBuf.startIndex...nl)
                    self.handleRustSenderLine(gen: gen, data: lineData)
                }
            }
        }
        do {
            try inPipe.fileHandleForWriting.write(contentsOf: cfgData)
        } catch {
            self.stopInternal()
            return false
        }
        return true
    }

    private func handleRustSenderLine(gen: Int, data: Data) {
        guard sessionGen == gen,
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let event = obj["event"] as? String else { return }
        if event == "lan_http_request" {
#if GLIDEDROP_TESTING
            self.onLanHttpRequest?()
#endif
            return
        }
        if event == "state", let s = obj["state"] as? [String: Any] {
            let state = MacBrowserShareState(
                active: (s["active"] as? Bool) ?? false,
                roomId: (s["roomId"] as? String) ?? "",
                localUrl: (s["localUrl"] as? String) ?? "",
                localCertPin: (s["localCertPin"] as? String) ?? "",
                wanUrl: (s["wanUrl"] as? String) ?? "",
                relayConfigured: (s["relayConfigured"] as? Bool) ?? false,
                relayStatus: (s["relayStatus"] as? String) ?? "",
                statusText: (s["statusText"] as? String) ?? "",
                fileCount: (s["fileCount"] as? NSNumber)?.intValue ?? 0,
                totalBytes: (s["totalBytes"] as? NSNumber)?.int64Value ?? 0,
                bytesSent: (s["bytesSent"] as? NSNumber)?.int64Value ?? 0,
                speedBytesPerSec: (s["speedBytesPerSec"] as? NSNumber)?.int64Value ?? 0,
                connectedBrowsers: (s["connectedBrowsers"] as? NSNumber)?.intValue ?? 0,
                pinProtected: (s["pinProtected"] as? Bool) ?? false
            )
            self.curState = state
            self.emitState(gen)
        }
    }

    private func resolveStagedFiles(_ items: [MacStagedItem]) -> [MacShareFileEntry] {
        var out: [MacShareFileEntry] = []
        let fm = FileManager.default
        var createdNotesDir: URL? = nil
        var noteIndex = 0
        for item in items {
            if item.isUrl {
                let text = item.pathOrUrl.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !text.isEmpty else { continue }
                noteIndex += 1
                if createdNotesDir == nil {
                    let dir = URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
                        .appendingPathComponent("glidedrop_share_notes_\(UUID().uuidString)", isDirectory: true)
                    try? fm.createDirectory(at: dir, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
                    createdNotesDir = dir
                    self.tempNotesDir = dir
                }
                if let dir = createdNotesDir {
                    let data = Data(text.utf8)
                    let fileName = "Note-\(noteIndex).txt"
                    let noteUrl = dir.appendingPathComponent(fileName)
                    if (try? data.write(to: noteUrl, options: .atomic)) != nil {
                        let sz = Int64(data.count)
                        let cc = macShareChunkCount(sz)
                        out.append(MacShareFileEntry(index: out.count, name: fileName, url: noteUrl, size: sz, chunkCount: cc))
                    }
                }
                continue
            }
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
                        let cc = macShareChunkCount(sz)
                        out.append(MacShareFileEntry(index: out.count, name: macSafeShareFileName(child.lastPathComponent), url: child, size: sz, chunkCount: cc))
                    }
                }
            } else if let attrs = try? fm.attributesOfItem(atPath: url.path) {
                let sz = (attrs[.size] as? NSNumber)?.int64Value ?? item.sizeBytes
                let cc = macShareChunkCount(sz)
                out.append(MacShareFileEntry(index: out.count, name: macSafeShareFileName(item.name), url: url, size: sz, chunkCount: cc))
            }
        }
        return out
    }

    // MARK: - Same Wi-Fi HTTPS (TLS 1.3 + IP SAN + HMAC Cookie Lock)

    private func createEphemeralIdentity(lanIp: String) -> (SecIdentity, String, String)? {
        let tmp = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("gd-lan-tls-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: tmp, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        defer { try? FileManager.default.removeItem(at: tmp) }

        let keyPath = tmp.appendingPathComponent("k.pem").path
        let certPath = tmp.appendingPathComponent("c.pem").path
        let p12Path = tmp.appendingPathComponent("id.p12").path
        let p12Pass = macRandomHex(12)

        func runOss(_ args: [String], extraEnv: [String: String] = [:]) -> Bool {
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
            p.arguments = args
            if !extraEnv.isEmpty {
                var env = ProcessInfo.processInfo.environment
                for (k, v) in extraEnv { env[k] = v }
                p.environment = env
            }
            p.standardOutput = Pipe()
            p.standardError = Pipe()
            guard (try? p.run()) != nil else { return false }
            p.waitUntilExit()
            return p.terminationStatus == 0
        }

        guard runOss(["ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", keyPath]),
              runOss(["req", "-new", "-x509", "-key", keyPath, "-out", certPath, "-days", "7",
                      "-subj", "/CN=\(lanIp)", "-addext", "subjectAltName=IP:\(lanIp)"]),
              runOss(["pkcs12", "-export", "-inkey", keyPath, "-in", certPath, "-out", p12Path, "-passout", "env:GD_P12_PASS"],
                     extraEnv: ["GD_P12_PASS": p12Pass]),
              let p12Data = try? Data(contentsOf: URL(fileURLWithPath: p12Path)) else {
            return nil
        }

        var items: CFArray?
        let opts = [kSecImportExportPassphrase as String: p12Pass] as CFDictionary
        guard SecPKCS12Import(p12Data as CFData, opts, &items) == errSecSuccess,
              let list = items as? [[String: Any]],
              let first = list.first,
              let rawId = first[kSecImportItemIdentity as String],
              CFGetTypeID(rawId as CFTypeRef) == SecIdentityGetTypeID() else {
            return nil
        }
        let secId = rawId as! SecIdentity
        var certRef: SecCertificate?
        SecIdentityCopyCertificate(secId, &certRef)
        var shortPin = "Ephemeral"
        var fingerprint = ""
        if let cert = certRef {
            let der = SecCertificateCopyData(cert) as Data
            fingerprint = SHA256.hash(data: der).map { String(format: "%02x", $0) }.joined()
            let p12 = String(fingerprint.prefix(12)).uppercased()
            shortPin = stride(from: 0, to: p12.count, by: 4).map {
                let start = p12.index(p12.startIndex, offsetBy: $0)
                let end = p12.index(start, offsetBy: min(4, p12.count - $0))
                return String(p12[start..<end])
            }.joined(separator: "-")
        }
        guard !fingerprint.isEmpty else { return nil }
        return (secId, shortPin, fingerprint)
    }

    private func startLocalTlsListener(gen: Int, lanIp: String, roomId: String, keyB64: String, pinProtected: Bool) -> (localUrl: String, shortPin: String)? {
        guard let (identity, shortPin, fingerprint) = createEphemeralIdentity(lanIp: lanIp),
              let secId = sec_identity_create(identity) else {
            return nil
        }
        let tlsOpts = NWProtocolTLS.Options()
        sec_protocol_options_set_local_identity(tlsOpts.securityProtocolOptions, secId)
        sec_protocol_options_set_min_tls_protocol_version(tlsOpts.securityProtocolOptions, .TLSv13)
        sec_protocol_options_set_max_tls_protocol_version(tlsOpts.securityProtocolOptions, .TLSv13)
        let params = NWParameters(tls: tlsOpts, tcp: .init())
        params.allowLocalEndpointReuse = true

        guard let nwListener = try? NWListener(using: params, on: .any) else { return nil }
        let listenerQueue = DispatchQueue(label: "io.github.jakharamit44.glidedrop.browsershare.listener", qos: .userInitiated)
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
            self?.queue.async {
                self?.handleLanConnection(conn, gen: gen, roomId: roomId)
            }
        }
        nwListener.start(queue: listenerQueue)
        _ = readySem.wait(timeout: .now() + 3.0)
        guard boundPort > 0 else {
            nwListener.cancel()
            return nil
        }
        self.listener = nwListener
        let formattedHost = lanIp.contains(":") ? "[\(lanIp)]" : lanIp
        self.lanExpectedHost = "\(formattedHost):\(boundPort)"
        let pinSuffix = pinProtected ? "&p=1" : ""
        return ("https://\(formattedHost):\(boundPort)/s/\(roomId)#k=\(keyB64)&c=\(fingerprint)\(pinSuffix)", shortPin)
    }

    private func handleLanConnection(_ conn: NWConnection, gen: Int, roomId: String) {
        guard sessionGen == gen, activeUnauthLanConnections < maxUnauthLanConnections else {
            conn.cancel()
            return
        }
        activeUnauthLanConnections += 1
        var released = false
        let releaseSlot: () -> Void = { [weak self] in
            guard !released else { return }
            released = true
            guard let self = self, self.sessionGen == gen else { return }
            self.activeUnauthLanConnections = max(0, self.activeUnauthLanConnections - 1)
        }
        conn.start(queue: queue)
        readHttpRequest(from: conn, buffer: Data()) { [weak self] head, body in
            releaseSlot()
            guard let self = self, self.sessionGen == gen, let head = head else {
                conn.cancel()
                return
            }
#if GLIDEDROP_TESTING
            self.onLanHttpRequest?()
#endif
            self.routeLanHttpRequest(conn: conn, gen: gen, roomId: roomId, head: head, body: body)
        }
    }

    struct HttpHead {
        let method: String
        let path: String
        let headers: [String: String]
        let rawHost: String?
        let hasDuplicateSensitiveHeader: Bool
    }

    static func isValidLanHostHeader(_ rawHost: String?, expectedHost: String) -> Bool {
        guard let raw = rawHost, !raw.isEmpty else { return false }
        if raw.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F }) {
            return false
        }
        let trimmed = raw.trimmingCharacters(in: CharacterSet(charactersIn: " "))
        return !trimmed.isEmpty && trimmed.lowercased() == expectedHost.lowercased()
    }

    static func parseLanHttpHead(_ headStr: String) -> HttpHead? {
        let lines = headStr.components(separatedBy: "\r\n")
        guard let reqLine = lines.first else { return nil }
        let parts = reqLine.split(separator: " ", maxSplits: 2)
        guard parts.count >= 2 else { return nil }
        let singleValueHeaders: Set<String> = [
            "host", "content-length", "cookie", "sec-fetch-site", "transfer-encoding"
        ]
        var hdrs: [String: String] = [:]
        var seenSingle: Set<String> = []
        var rawHost: String? = nil
        var hasDuplicate = false
        for line in lines.dropFirst() {
            if let c = line.firstIndex(of: ":") {
                let k = line[..<c].trimmingCharacters(in: .whitespaces).lowercased()
                let rawVal = String(line[line.index(after: c)...])
                if singleValueHeaders.contains(k) {
                    if !seenSingle.insert(k).inserted {
                        hasDuplicate = true
                    }
                }
                if k == "host", rawHost == nil {
                    rawHost = rawVal
                }
                hdrs[k] = rawVal.trimmingCharacters(in: .whitespaces)
            }
        }
        return HttpHead(
            method: String(parts[0]),
            path: String(parts[1]).components(separatedBy: "?").first ?? "/",
            headers: hdrs,
            rawHost: rawHost,
            hasDuplicateSensitiveHeader: hasDuplicate
        )
    }

    private func readHttpRequest(from conn: NWConnection, buffer: Data, completion: @escaping (HttpHead?, Data) -> Void) {
        if let range = buffer.range(of: Data("\r\n\r\n".utf8)) {
            let headData = buffer.subdata(in: 0..<range.lowerBound)
            let rest = buffer.subdata(in: range.upperBound..<buffer.count)
            guard let headStr = String(data: headData, encoding: .utf8),
                  let head = Self.parseLanHttpHead(headStr) else {
                completion(nil, Data()); return
            }
            if head.hasDuplicateSensitiveHeader || head.headers["transfer-encoding"] != nil {
                completion(head, Data()); return
            }
            var contentLen = 0
            if let rawLen = head.headers["content-length"] {
                guard let parsedLen = Int(rawLen), parsedLen >= 0, parsedLen <= 32_768 else {
                    completion(nil, Data()); return
                }
                contentLen = parsedLen
            }
            if rest.count >= contentLen {
                completion(head, rest.prefix(contentLen))
            } else {
                readFixedBody(conn: conn, head: head, accumulated: rest, needed: contentLen, completion: completion)
            }
            return
        }
        if buffer.count > 32_768 { completion(nil, Data()); return }
        var finished = false
        let timeoutItem = DispatchWorkItem {
            guard !finished else { return }
            finished = true
            conn.cancel()
            completion(nil, Data())
        }
        queue.asyncAfter(deadline: .now() + lanReadTimeoutSeconds, execute: timeoutItem)
        conn.receive(minimumIncompleteLength: 1, maximumLength: 16_384) { [weak self] data, _, isComplete, err in
            timeoutItem.cancel()
            guard !finished else { return }
            finished = true
            guard let self = self else { completion(nil, Data()); return }
            if err != nil || (isComplete && (data == nil || data!.isEmpty)) {
                completion(nil, Data()); return
            }
            var next = buffer
            if let d = data { next.append(d) }
            self.readHttpRequest(from: conn, buffer: next, completion: completion)
        }
    }

    private func readFixedBody(conn: NWConnection, head: HttpHead, accumulated: Data, needed: Int, completion: @escaping (HttpHead?, Data) -> Void) {
        var finished = false
        let timeoutItem = DispatchWorkItem {
            guard !finished else { return }
            finished = true
            conn.cancel()
            completion(nil, Data())
        }
        queue.asyncAfter(deadline: .now() + lanReadTimeoutSeconds, execute: timeoutItem)
        conn.receive(minimumIncompleteLength: 1, maximumLength: max(1, needed - accumulated.count)) { [weak self] data, _, isComplete, err in
            timeoutItem.cancel()
            guard !finished else { return }
            finished = true
            guard let self = self else { completion(nil, Data()); return }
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
        if head.hasDuplicateSensitiveHeader || head.headers["transfer-encoding"] != nil {
            sendHttp(conn: conn, code: 400, reason: "Bad Request", contentType: "text/plain", body: Data("Bad Request".utf8))
            return
        }
        if let expectedHost = lanExpectedHost,
           !Self.isValidLanHostHeader(head.rawHost, expectedHost: expectedHost) {
            sendHttp(conn: conn, code: 400, reason: "Bad Request", contentType: "text/plain", body: Data("Bad Request".utf8))
            return
        }
        if (head.method == "GET" || head.method == "HEAD") && head.path == "/s/\(roomId)" {
            let now = Date()
            lanPendingNonces = lanPendingNonces.filter { $0.value > now }
            if lanPendingNonces.count > 32 { lanPendingNonces.removeAll() }
            let nonce = macRandomHex(16)
            let cspNonce = macRandomHex(16)
            lanPendingNonces[nonce] = now.addingTimeInterval(300)
            let html = buildMacLocalGateHtml(senderName: curSenderName, roomId: roomId, nonceHex: nonce, cspNonce: cspNonce, fileCount: curFiles.count, totalBytes: curTotalBytes)
            sendHttp(conn: conn, code: 200, reason: "OK", contentType: "text/html; charset=utf-8", body: head.method == "HEAD" ? Data() : Data(html.utf8), isHtml: true, cspNonce: cspNonce, extraHeaders: ["X-GlideDrop-Nonce": nonce])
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

        if (head.method == "GET" || head.method == "HEAD") && head.path == "/p/\(roomId)" {
            let now = Date()
            pruneLanSessions(now: now)
            guard let tok = extractCookie(head.headers["cookie"]), let exp = lanSessions[tok], exp > now else {
                sendHttp(conn: conn, code: 401, reason: "Unauthorized", contentType: "text/plain", body: Data("Unauthorized".utf8))
                return
            }
            let active = (curState?.connectedBrowsers ?? 0) > 0
            let tot = max(localStreamTotalBytes, curTotalBytes)
            let obj: [String: Any] = [
                "active": active,
                "bytesSent": localSentBytes,
                "totalBytes": tot,
                "speedBytesPerSec": curState?.speedBytesPerSec ?? 0,
                "cancelled": lanCancelled,
                "statusText": curState?.statusText ?? ""
            ]
            let json = (try? JSONSerialization.data(withJSONObject: obj)) ?? Data("{}".utf8)
            sendHttp(conn: conn, code: 200, reason: "OK", contentType: "application/json; charset=utf-8", body: head.method == "HEAD" ? Data() : json)
            return
        }

        if head.method == "POST" && head.path == "/c/\(roomId)" {
            if let fetchSite = head.headers["sec-fetch-site"]?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
               fetchSite == "cross-site" {
                sendHttp(conn: conn, code: 403, reason: "Forbidden", contentType: "application/json", body: Data("{\"ok\":false}".utf8))
                return
            }
            let now = Date()
            pruneLanSessions(now: now)
            guard let tok = extractCookie(head.headers["cookie"]), let exp = lanSessions[tok], exp > now else {
                sendHttp(conn: conn, code: 401, reason: "Unauthorized", contentType: "text/plain", body: Data("Unauthorized".utf8))
                return
            }
            lanCancelled = true
            for (_, c) in activeLanConnections { c.cancel() }
            activeLanConnections.removeAll()
            localSentBytes = 0
            localStartTime = nil
            curState?.bytesSent = 0
            curState?.speedBytesPerSec = 0
            curState?.connectedBrowsers = 0
            curState?.statusText = "Download cancelled by receiver"
            emitState(gen)
            sendHttp(conn: conn, code: 200, reason: "OK", contentType: "application/json; charset=utf-8", body: Data("{\"ok\":true}".utf8))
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

        lanCancelled = false
        localSentBytes = 0
        localStartTime = Date()
        localStreamTotalBytes = contentLen
        activeLanConnections[ObjectIdentifier(conn)] = conn
        curState?.connectedBrowsers += 1
        curState?.bytesSent = 0
        curState?.speedBytesPerSec = 0
        curState?.statusText = "Sending \(file.name) over TLS 1.3"
        emitState(gen)

        conn.send(content: Data(hdr.utf8), completion: .contentProcessed { err in
            if err != nil {
                self.finishLanConnectionLocked(conn: conn, fh: fh, gen: gen)
                return
            }
            self.pumpFileHandle(conn: conn, fh: fh, gen: gen, remaining: contentLen, totalStreamBytes: contentLen, fileName: file.name)
        })
    }

    private func finishLanConnectionLocked(conn: NWConnection, fh: FileHandle, gen: Int) {
        try? fh.close()
        activeLanConnections.removeValue(forKey: ObjectIdentifier(conn))
        if sessionGen == gen {
            let nextBrowsers = max(0, (curState?.connectedBrowsers ?? 1) - 1)
            curState?.connectedBrowsers = nextBrowsers
            emitState(gen)
        }
        conn.cancel()
    }

    private func pumpFileHandle(conn: NWConnection, fh: FileHandle, gen: Int, remaining: Int64, totalStreamBytes: Int64, fileName: String) {
        if sessionGen != gen || lanCancelled || remaining <= 0 {
            try? fh.close()
            activeLanConnections.removeValue(forKey: ObjectIdentifier(conn))
            if sessionGen == gen {
                let nextBrowsers = max(0, (curState?.connectedBrowsers ?? 1) - 1)
                curState?.connectedBrowsers = nextBrowsers
                if !lanCancelled && remaining <= 0 {
                    curState?.statusText = "Encrypted browser download complete"
                    curState?.bytesSent = totalStreamBytes
                }
                emitState(gen)
            }
            conn.send(content: nil, isComplete: true, completion: .contentProcessed { _ in conn.cancel() })
            return
        }
        let chunkLen = Int(min(262_144, remaining))
        let chunk = (try? fh.read(upToCount: chunkLen)) ?? Data()
        if chunk.isEmpty {
            finishLanConnectionLocked(conn: conn, fh: fh, gen: gen)
            return
        }
        localSentBytes += Int64(chunk.count)
        let now = Date().timeIntervalSince1970
        if now - lastEmitTime >= 0.16 || remaining - Int64(chunk.count) <= 0 {
            lastEmitTime = now
            let el = max(0.08, Date().timeIntervalSince(localStartTime ?? Date()))
            curState?.bytesSent = min(totalStreamBytes, localSentBytes)
            curState?.speedBytesPerSec = Int64(Double(localSentBytes) / el)
            curState?.statusText = "Sending \(fileName) over TLS 1.3"
            emitState(gen)
        }
        conn.send(content: chunk, completion: .contentProcessed { err in
            if err != nil {
                self.finishLanConnectionLocked(conn: conn, fh: fh, gen: gen)
                return
            }
            self.pumpFileHandle(conn: conn, fh: fh, gen: gen, remaining: remaining - Int64(chunk.count), totalStreamBytes: totalStreamBytes, fileName: fileName)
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
                self.lanCancelled = false
                self.localSentBytes = 0
                self.localStartTime = Date()
                self.localStreamTotalBytes = totalZipBytes
                self.activeLanConnections[ObjectIdentifier(conn)] = conn
                self.curState?.connectedBrowsers += 1
                self.curState?.bytesSent = 0
                self.curState?.speedBytesPerSec = 0
                conn.send(content: Data(hdr.utf8), completion: .contentProcessed { err in
                    if err != nil {
                        self.finishLanConnectionLocked(conn: conn, fh: zipFh, gen: gen)
                        return
                    }
                    self.pumpFileHandle(conn: conn, fh: zipFh, gen: gen, remaining: totalZipBytes, totalStreamBytes: totalZipBytes, fileName: "GlideDrop-files.zip")
                })
            }
        }
    }

    private func buildStoredZipFile(at destUrl: URL, gen: Int) throws -> FileHandle {
        guard FileManager.default.createFile(
            atPath: destUrl.path,
            contents: nil,
            attributes: [.posixPermissions: 0o600]
        ) else {
            throw NSError(domain: "GlideDrop.BrowserShare", code: 1,
                          userInfo: [NSLocalizedDescriptionKey: "Failed to create temporary ZIP file"])
        }
        let out = try FileHandle(forWritingTo: destUrl)
        var closedOut = false
        defer {
            if !closedOut {
                try? out.close()
            }
        }
        var centralDir = Data()
        var offset: UInt64 = 0
        var entryCount: UInt32 = 0
        var used = Set<String>()

        func appendU16(_ d: inout Data, _ v: UInt16) { var le = v.littleEndian; d.append(Data(bytes: &le, count: 2)) }
        func appendU32(_ d: inout Data, _ v: UInt32) { var le = v.littleEndian; d.append(Data(bytes: &le, count: 4)) }
        func zipLimitError(_ msg: String) -> NSError {
            NSError(domain: "GlideDrop.BrowserShare", code: 2, userInfo: [NSLocalizedDescriptionKey: msg])
        }

        for f in curFiles {
            if sessionGen != gen { break }
            guard entryCount < UInt32(UInt16.max) else {
                throw zipLimitError("Archive exceeds 65,535-entry ZIP limit")
            }
            guard f.size >= 0 && UInt64(f.size) <= UInt64(UInt32.max) else {
                throw zipLimitError("File exceeds 4 GiB ZIP32 limit: \(f.name)")
            }
            guard offset <= UInt64(UInt32.max) else {
                throw zipLimitError("Archive exceeds 4 GiB ZIP32 offset limit")
            }
            let name = used.insert(f.name).inserted ? f.name : "\(f.index)_\(f.name)"
            let nameData = Data(name.utf8)
            guard nameData.count <= Int(UInt16.max) else {
                throw zipLimitError("Filename exceeds ZIP header limit: \(f.name)")
            }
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
            let size32 = UInt32(f.size)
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
            let entryBytes = UInt64(localHdr.count) + UInt64(size32)
            guard offset + entryBytes <= UInt64(UInt32.max) else {
                throw zipLimitError("Archive exceeds 4 GiB ZIP32 size limit")
            }
            try out.write(contentsOf: localHdr)
            while let blk = try? fh.read(upToCount: 262_144), !blk.isEmpty {
                try out.write(contentsOf: blk)
            }

            appendU32(&centralDir, 0x02014b50)
            appendU16(&centralDir, 20); appendU16(&centralDir, 20)
            appendU16(&centralDir, 0x0800); appendU16(&centralDir, 0)
            appendU16(&centralDir, 0); appendU16(&centralDir, 0)
            appendU32(&centralDir, crc); appendU32(&centralDir, size32); appendU32(&centralDir, size32)
            appendU16(&centralDir, UInt16(nameData.count))
            appendU16(&centralDir, 0); appendU16(&centralDir, 0); appendU16(&centralDir, 0); appendU16(&centralDir, 0)
            appendU32(&centralDir, 0)
            appendU32(&centralDir, UInt32(offset))
            centralDir.append(nameData)

            offset += entryBytes
            entryCount += 1
        }

        guard offset <= UInt64(UInt32.max),
              centralDir.count <= Int(UInt32.max),
              offset + UInt64(centralDir.count) <= UInt64(UInt32.max) else {
            throw zipLimitError("Archive exceeds 4 GiB ZIP32 central directory limit")
        }
        let cdStart = UInt32(offset)
        try out.write(contentsOf: centralDir)
        var eocd = Data()
        appendU32(&eocd, 0x06054b50)
        appendU16(&eocd, 0); appendU16(&eocd, 0)
        appendU16(&eocd, UInt16(entryCount)); appendU16(&eocd, UInt16(entryCount))
        appendU32(&eocd, UInt32(centralDir.count))
        appendU32(&eocd, cdStart)
        appendU16(&eocd, 0)
        try out.write(contentsOf: eocd)
        try out.close()
        closedOut = true
        return try FileHandle(forReadingFrom: destUrl)
    }

    // MARK: - Cloudflare Relay E2EE WebSocket Client

    private func connectCloudflareRelay(gen: Int, relayBase: String, roomId: String) {
        guard sessionGen == gen, let url = URL(string: "\(relayBase)/ws/\(roomId)?role=sender&token=\(curSenderToken)") else { return }
        relayReconnectAttempt += 1
        pingTimer?.cancel()
        pingTimer = nil
        wsTask?.cancel(with: .normalClosure, reason: nil)
        wsSession?.invalidateAndCancel()
        wsSession = nil
        relayChallenges.removeAll()
        relayAuthFailures.removeAll()
        relayTotalAuthFailures = 0
        verifiedRelayClients.removeAll()

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 30
        let session = URLSession(configuration: cfg, delegate: MacNoRedirectUrlSessionDelegate(), delegateQueue: nil)
        let task = session.webSocketTask(with: url)
        self.wsSession = session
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
        case "file_cancel":
            guard verifiedRelayClients.contains(clientId) else { return }
            if let fileIdx = macStrictJsonInt(msg["fileIndex"]), let fh = fileHandles.removeValue(forKey: fileIdx) {
                try? fh.close()
            }
            relayStartTime = nil
            relaySentBytes = 0
            curState?.bytesSent = 0
            curState?.speedBytesPerSec = 0
            curState?.statusText = "Receiver cancelled download"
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
        <!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
        <meta name="referrer" content="no-referrer">
        <title>GlideDrop · Encrypted Same Wi-Fi Receive</title>
        <style nonce="\(cspNonce)">
        :root{color-scheme:light;--bg:linear-gradient(180deg,#d2e3fa 0%,#ebf2fc 52%,#dae7f9 100%);--fg:#000000;--muted:#3c3c43;--card:linear-gradient(180deg,rgba(255,255,255,.76) 0%,rgba(255,255,255,.58) 100%);--row:rgba(255,255,255,.68);--border:rgba(15,23,42,.10);--rim:rgba(255,255,255,.94);--btn-bg:rgba(0,108,224,.12);--btn-fg:#0052b4;--pri-bg:#006ce0;--pri-fg:#fff;--ok-bg:rgba(40,167,69,.14);--ok-fg:#146c2e;--err-fg:#b42318;--err-bg:rgba(255,69,58,.14);--in-bg:rgba(255,255,255,.82);--track:rgba(15,23,42,.12)}
        @media(prefers-color-scheme:dark){:root{color-scheme:dark;--bg:linear-gradient(180deg,#04060c 0%,#090f20 52%,#050811 100%);--fg:#ffffff;--muted:#c7cbd6;--card:linear-gradient(180deg,rgba(30,36,54,.76) 0%,rgba(16,21,34,.66) 100%);--row:rgba(255,255,255,.08);--border:rgba(255,255,255,.16);--rim:rgba(255,255,255,.22);--btn-bg:rgba(10,132,255,.22);--btn-fg:#54adff;--pri-bg:#006ce0;--pri-fg:#fff;--ok-bg:rgba(48,209,88,.18);--ok-fg:#30d158;--err-fg:#ff6961;--err-bg:rgba(255,69,58,.2);--in-bg:rgba(12,16,28,.76);--track:rgba(255,255,255,.14)}}
        *{box-sizing:border-box}
        body{margin:0;min-height:100dvh;display:grid;place-items:center;padding:max(16px,env(safe-area-inset-top)) max(16px,env(safe-area-inset-right)) max(16px,env(safe-area-inset-bottom)) max(16px,env(safe-area-inset-left));font-family:-apple-system,BlinkMacSystemFont,"SF Pro Display","SF Pro Text","Segoe UI",system-ui,sans-serif;background:var(--bg);color:var(--fg);-webkit-font-smoothing:antialiased}
        .card{width:100%;max-width:540px;background:var(--card);backdrop-filter:blur(18px) saturate(160%);-webkit-backdrop-filter:blur(18px) saturate(160%);border:1px solid var(--border);border-radius:24px;padding:24px;box-shadow:inset 0 1px 0 var(--rim),0 22px 52px rgba(10,29,61,.16);display:flex;flex-direction:column;gap:16px}
        .head{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:10px}
        .brand{font-size:1.1rem;font-weight:700;letter-spacing:-.02em;color:var(--fg)}
        .badge{padding:5px 11px;border-radius:999px;font-size:.76rem;font-weight:600;background:var(--ok-bg);color:var(--ok-fg);border:1px solid rgba(40,167,69,.22)}
        .title{margin:0;font-size:1.3rem;font-weight:700;letter-spacing:-.02em;color:var(--fg)}
        .sub{margin:0;font-size:.875rem;color:var(--muted);line-height:1.45;overflow-wrap:anywhere}
        .pin-box,.progress-box{display:flex;flex-direction:column;gap:10px;padding:14px;border-radius:16px;background:var(--row);border:1px solid var(--border)}
        .pin-title{font-size:.95rem;font-weight:700;color:var(--fg)}
        .pin-row{display:flex;gap:8px;align-items:stretch}
        .pin-in{flex:1;min-width:0;min-height:44px;padding:10px 12px;border-radius:12px;border:1px solid var(--border);background:var(--in-bg);color:var(--fg);font-size:.95rem;outline:none}
        .pin-in:focus{border-color:var(--pri-bg)}
        .pin-toggle{min-height:44px;padding:8px 14px;border-radius:12px;border:1px solid var(--border);background:var(--row);color:var(--fg);font-size:.84rem;font-weight:600;cursor:pointer;flex-shrink:0}
        .pin-err{margin:0;font-size:.82rem;color:var(--err-fg);font-weight:500}
        .progress-meta{display:flex;align-items:center;justify-content:space-between;gap:10px;font-size:.82rem;font-variant-numeric:tabular-nums}
        .prog-label{color:var(--fg);font-weight:600;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
        .prog-speed{color:var(--btn-fg);font-weight:700;flex-shrink:0}
        .track{height:7px;border-radius:999px;background:var(--track);overflow:hidden}
        .bar{height:100%;width:0%;background:var(--pri-bg);transition:width .12s linear}
        .prog-foot{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;font-size:.78rem;color:var(--muted);font-variant-numeric:tabular-nums}
        .cancel-btn{min-height:38px;padding:6px 14px;border-radius:999px;border:1px solid rgba(255,69,58,.32);background:var(--err-bg);color:var(--err-fg);font:inherit;font-size:.82rem;font-weight:600;cursor:pointer}
        .cancel-btn:disabled{opacity:.55;cursor:default}
        .hidden{display:none!important}
        .list{display:flex;flex-direction:column;gap:10px;max-height:min(340px,45dvh);overflow-y:auto}
        .row{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 14px;border-radius:16px;background:var(--row);border:1px solid var(--border)}
        .meta{min-width:0;flex:1}.name{font-weight:600;font-size:.92rem;color:var(--fg);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.sz{margin-top:2px;font-size:.78rem;color:var(--muted);font-variant-numeric:tabular-nums}
        .btn,.primary{display:inline-flex;align-items:center;justify-content:center;text-decoration:none;font-weight:600;border-radius:999px;text-align:center;border:none;cursor:pointer}.btn{min-height:44px;padding:8px 16px;background:var(--btn-bg);color:var(--btn-fg);font-size:.85rem;flex-shrink:0}.btn:disabled{opacity:.55;cursor:default}
        .primary{display:flex;width:100%;min-height:48px;padding:12px 18px;background:var(--pri-bg);color:var(--pri-fg);font-size:.94rem;box-shadow:0 10px 24px rgba(0,108,224,.24)}
        .primary:disabled{opacity:.55;cursor:default}
        @media(max-width:440px){.card{padding:16px;border-radius:20px}.pin-row{flex-direction:column}.pin-toggle{width:100%}.row{flex-direction:column;align-items:stretch;gap:10px}.btn,.cancel-btn{width:100%}}
        @media(prefers-reduced-motion:reduce){*,*::before,*::after{animation:none!important;transition:none!important;scroll-behavior:auto!important}}
        </style></head>
        <body><main class="card"><div class="head"><div class="brand">GlideDrop</div><span class="badge">Same Wi-Fi · TLS 1.3</span></div>
        <h1 class="title">Encrypted Local Receive</h1>
        <p id="sub" class="sub">Verifying QR key with \(escSender) (\(fileCount) item(s), \(sizeStr))…</p>
        <div id="pin-box" class="pin-box hidden">
          <div class="pin-title">PIN Required</div>
          <p class="sub">Enter the optional PIN shared by \(escSender).</p>
          <div class="pin-row">
            <input id="pin-input" class="pin-in" type="password" maxlength="32" autocomplete="off" placeholder="Enter PIN" aria-label="PIN" />
            <button id="pin-toggle" class="pin-toggle" type="button" aria-label="Show PIN">Show</button>
          </div>
          <p id="pin-err" class="pin-err hidden"></p>
          <button id="pin-submit" class="primary" type="button">Unlock Files</button>
        </div>
        <div id="list" class="list"></div>
        <div id="progress-box" class="progress-box hidden">
          <div class="progress-meta"><span id="prog-label" class="prog-label">Preparing…</span><span id="prog-speed" class="prog-speed">0 Mbps</span></div>
          <div class="track"><div id="prog-bar" class="bar" role="progressbar" aria-label="Download progress" aria-valuemin="0" aria-valuemax="100" aria-valuenow="0"></div></div>
          <div class="prog-foot"><span id="prog-bytes">0 B / 0 B</span><button id="cancel-btn" class="cancel-btn" type="button">Cancel Download</button></div>
        </div>
        <div id="zip-wrap"></div></main>
        <script nonce="\(cspNonce)">
        (async function(){
          const sub=document.getElementById('sub'),list=document.getElementById('list'),zipWrap=document.getElementById('zip-wrap');
          const pinBox=document.getElementById('pin-box'),pinIn=document.getElementById('pin-input'),pinToggle=document.getElementById('pin-toggle'),pinErr=document.getElementById('pin-err'),pinBtn=document.getElementById('pin-submit');
          const progBox=document.getElementById('progress-box'),progLabel=document.getElementById('prog-label'),progSpeed=document.getElementById('prog-speed'),progBar=document.getElementById('prog-bar'),progBytes=document.getElementById('prog-bytes'),cancelBtn=document.getElementById('cancel-btn');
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
          function fmtSpeed(bps){if(!bps||bps<=0)return '0 Mbps';const bits=bps*8;if(bits>=1e9)return (bits/1e9).toFixed(2)+' Gbps';if(bits>=1e6)return (bits/1e6).toFixed(1)+' Mbps';if(bits>=1e3)return (bits/1e3).toFixed(1)+' Kbps';return Math.round(bits)+' bps';}
          function normPin(s){return (s||'').trim().replace(/[\\x00-\\x1f\\x7f]/g,'').normalize('NFC').slice(0,32);}
          const te=new TextEncoder();
          let rawKey=null;
          let activeAbort=null,pollTimer=null,dlBusy=false;
          function setDlButtonsDisabled(disabled){
            for(const b of list.querySelectorAll('button.btn'))b.disabled=disabled;
            for(const b of zipWrap.querySelectorAll('button.primary'))b.disabled=disabled;
          }
          function setProgress(percent){
            const value=Math.max(0,Math.min(100,Math.round(percent)));
            progBar.style.width=value+'%';
            progBar.setAttribute('aria-valuenow',String(value));
          }
          async function cancelActiveLanDownload(){
            if(!dlBusy)return;
            cancelBtn.disabled=true;
            if(activeAbort){try{activeAbort.abort();}catch(_){}}
            if(pollTimer){clearInterval(pollTimer);pollTimer=null;}
            try{await fetch('/c/'+room,{method:'POST'});}catch(_){}
            progLabel.textContent='Download cancelled';
            progSpeed.textContent='0 Mbps';
            setProgress(0);
            cancelBtn.classList.add('hidden');
            cancelBtn.disabled=false;
            dlBusy=false;
            setDlButtonsDisabled(false);
          }
          cancelBtn.addEventListener('click',cancelActiveLanDownload);
          async function startLanDownload(url,suggestedName,totalSize){
            if(dlBusy)return;
            let writable=null;
            if(typeof window.showSaveFilePicker==='function'&&totalSize>0){
              try{
                const h=await window.showSaveFilePicker({suggestedName:suggestedName});
                writable=await h.createWritable();
              }catch(e){
                if(e&&e.name==='AbortError')return;
                writable=null;
              }
            }
            dlBusy=true;
            setDlButtonsDisabled(true);
            progBox.classList.remove('hidden');
            cancelBtn.classList.remove('hidden');
            cancelBtn.disabled=false;
            setProgress(0);
            progSpeed.textContent='0 Mbps';
            progLabel.textContent='Downloading '+suggestedName+'…';
            progBytes.textContent='0 B / '+fmt(totalSize);
            if(writable){
              const ctrl=new AbortController();
              activeAbort=ctrl;
              const started=performance.now();
              let done=0,lastUi=0;
              const tick=setInterval(function(){
                const el=Math.max(0.15,(performance.now()-started)/1000);
                progSpeed.textContent=fmtSpeed(done/el);
              },250);
              try{
                const resp=await fetch(url,{signal:ctrl.signal});
                if(!resp.ok||!resp.body)throw new Error('HTTP '+resp.status);
                const reader=resp.body.getReader();
                while(true){
                  const r=await reader.read();
                  if(r.done)break;
                  await writable.write(r.value);
                  done+=r.value.byteLength;
                  const now=performance.now();
                  if(now-lastUi>=120||done>=totalSize){
                    lastUi=now;
                    const el=Math.max(0.15,(now-started)/1000);
                    const pct=totalSize>0?Math.min(100,Math.round((done*100)/totalSize)):100;
                    setProgress(pct);
                    progLabel.textContent=suggestedName+' · '+pct+'%';
                    progSpeed.textContent=fmtSpeed(done/el);
                    progBytes.textContent=fmt(done)+' / '+fmt(totalSize);
                  }
                }
                await writable.close();
                const el=Math.max(0.1,(performance.now()-started)/1000);
                setProgress(100);
                progLabel.textContent='Saved '+suggestedName;
                progSpeed.textContent=fmtSpeed(done>0?done/el:0);
                progBytes.textContent=fmt(done)+' / '+fmt(totalSize);
                cancelBtn.classList.add('hidden');
              }catch(e){
                try{await writable.abort();}catch(_){}
                if(ctrl.signal.aborted||(e&&e.name==='AbortError')){
                  progLabel.textContent='Download cancelled';
                  progSpeed.textContent='0 Mbps';
                  setProgress(0);
                }else{
                  progLabel.textContent='Download failed: '+(e&&e.message?e.message:'Error');
                }
                cancelBtn.classList.add('hidden');
              }finally{
                clearInterval(tick);
                activeAbort=null;
                dlBusy=false;
                setDlButtonsDisabled(false);
              }
              return;
            }
            const a=document.createElement('a');
            a.href=url;
            a.download=suggestedName;
            document.body.appendChild(a);
            a.click();
            a.remove();
            let sawActive=false,startedPoll=Date.now();
            pollTimer=setInterval(async function(){
              try{
                const r=await fetch('/p/'+room);
                if(!r.ok)return;
                const p=await r.json();
                if(p.cancelled){
                  clearInterval(pollTimer);pollTimer=null;
                  progLabel.textContent='Download cancelled';
                  progSpeed.textContent='0 Mbps';
                  setProgress(0);
                  cancelBtn.classList.add('hidden');dlBusy=false;setDlButtonsDisabled(false);
                  return;
                }
                if(p.active)sawActive=true;
                const tot=Math.max(totalSize,p.totalBytes||0);
                const sent=p.bytesSent||0;
                if(sent>0||p.active){
                  const pct=tot>0?Math.min(100,Math.round((sent*100)/tot)):0;
                  setProgress(pct);
                  progLabel.textContent=p.active?(suggestedName+' · '+pct+'%'):(p.statusText||'Saved '+suggestedName);
                  progSpeed.textContent=fmtSpeed(p.speedBytesPerSec||0);
                  progBytes.textContent=fmt(sent)+' / '+fmt(tot);
                }
                if((sawActive&&!p.active)||(Date.now()-startedPoll>4000&&!p.active&&sent===0)){
                  clearInterval(pollTimer);pollTimer=null;
                  if(sent>0){setProgress(100);progLabel.textContent='Saved '+suggestedName;}
                  cancelBtn.classList.add('hidden');dlBusy=false;setDlButtonsDisabled(false);
                }
              }catch(_){}
            },250);
          }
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
            pinToggle.setAttribute('aria-label',show?'Hide PIN':'Show PIN');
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
              const b=document.createElement('button');b.type='button';b.className='btn';b.textContent='Download';
              b.addEventListener('click',function(){startLanDownload('/d/'+room+'/'+f.index,f.name,f.size);});
              row.append(meta,b);list.appendChild(row);
            }
            if(m.files.length>1){
              const zb=document.createElement('button');zb.type='button';zb.className='primary';
              zb.textContent='Download all '+m.files.length+' files ('+fmt(tot)+')';
              zb.addEventListener('click',function(){startLanDownload('/d/'+room+'/all.zip','GlideDrop-files.zip',tot);});
              zipWrap.appendChild(zb);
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

func macGenerateQrShareImage(_ text: String) -> NSImage? {
    guard let filter = CIFilter(name: "CIQRCodeGenerator"),
          let data = text.data(using: .utf8) else { return nil }
    filter.setValue(data, forKey: "inputMessage")
    filter.setValue("L", forKey: "inputCorrectionLevel")
    guard let output = filter.outputImage else { return nil }

    let canvasSize: CGFloat = 760
    let qrSize: CGFloat = 580
    let scale = qrSize / max(1.0, output.extent.width)
    let ciContext = CIContext(options: [.useSoftwareRenderer: false])
    guard let qrCg = ciContext.createCGImage(output.transformed(by: CGAffineTransform(scaleX: scale, y: scale)), from: output.transformed(by: CGAffineTransform(scaleX: scale, y: scale)).extent) else {
        return nil
    }

    let img = NSImage(size: NSSize(width: canvasSize, height: canvasSize))
    img.lockFocus()
    NSColor.white.setFill()
    NSBezierPath(rect: NSRect(x: 0, y: 0, width: canvasSize, height: canvasSize)).fill()

    if let cgCtx = NSGraphicsContext.current?.cgContext {
        cgCtx.interpolationQuality = .none
        let qrRect = CGRect(x: (canvasSize - qrSize) / 2, y: 94, width: qrSize, height: qrSize)
        cgCtx.draw(qrCg, in: qrRect)
    }

    let titleAttrs: [NSAttributedString.Key: Any] = [
        .font: NSFont.systemFont(ofSize: 24, weight: .bold),
        .foregroundColor: MacThemePalette.nsQrTitle
    ]
    let title = "GlideDrop Encrypted Share" as NSString
    let titleSize = title.size(withAttributes: titleAttrs)
    title.draw(at: NSPoint(x: (canvasSize - titleSize.width) / 2, y: canvasSize - 56), withAttributes: titleAttrs)

    let footAttrs: [NSAttributedString.Key: Any] = [
        .font: NSFont.systemFont(ofSize: 18, weight: .regular),
        .foregroundColor: MacThemePalette.nsQrFooter
    ]
    let foot = "Scan in GlideDrop or browser · Key stays local" as NSString
    let footSize = foot.size(withAttributes: footAttrs)
    foot.draw(at: NSPoint(x: (canvasSize - footSize.width) / 2, y: 38), withAttributes: footAttrs)
    img.unlockFocus()
    return img
}

private let macQrShareTempLock = NSLock()
private var macQrShareTempUrls: [URL] = []

func macCleanupQrSharePngFiles() {
    macQrShareTempLock.lock()
    let urls = macQrShareTempUrls
    macQrShareTempUrls.removeAll()
    macQrShareTempLock.unlock()
    for url in urls {
        try? FileManager.default.removeItem(at: url)
    }
}

private func macWriteQrSharePngFile(_ text: String) -> URL? {
    guard let img = macGenerateQrShareImage(text),
          let tiff = img.tiffRepresentation,
          let rep = NSBitmapImageRep(data: tiff),
          let png = rep.representation(using: .png, properties: [:]) else {
        return nil
    }
    let outUrl = FileManager.default.temporaryDirectory
        .appendingPathComponent("glidedrop-qr-\(UUID().uuidString).png")
    let fd = Darwin.open(outUrl.path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0o600)
    guard fd >= 0 else { return nil }
    let handle = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
    do {
        try handle.write(contentsOf: png)
        try handle.close()
        _ = chmod(outUrl.path, 0o600)
        macQrShareTempLock.lock()
        macQrShareTempUrls.append(outUrl)
        macQrShareTempLock.unlock()
        return outUrl
    } catch {
        try? handle.close()
        try? FileManager.default.removeItem(at: outUrl)
        return nil
    }
}

private struct MacSharePickerAnchor: NSViewRepresentable {
    @Binding var trigger: Bool
    let textUrl: String

    func makeNSView(context: Context) -> NSView {
        let view = NSView(frame: .zero)
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        guard trigger else { return }
        DispatchQueue.main.async {
            trigger = false
            var items: [Any] = []
            if let pngUrl = macWriteQrSharePngFile(textUrl) {
                items.append(pngUrl)
            } else if let qrImg = macGenerateQrShareImage(textUrl) {
                items.append(qrImg)
            }
            if !textUrl.isEmpty {
                items.append(textUrl)
            }
            guard !items.isEmpty else { return }
            let picker = NSSharingServicePicker(items: items)
            picker.show(relativeTo: nsView.bounds, of: nsView, preferredEdge: .minY)
        }
    }
}

func macDecodeQrFromNSImage(_ image: NSImage) -> String? {
    var rect = NSRect(origin: .zero, size: image.size)
    guard let cgImage = image.cgImage(forProposedRect: &rect, context: nil, hints: nil) else {
        return nil
    }
    let req = VNDetectBarcodesRequest()
    req.symbologies = [.qr]
    let handler = VNImageRequestHandler(cgImage: cgImage, options: [:])
    do {
        try handler.perform([req])
        return req.results?.first?.payloadStringValue?.trimmingCharacters(in: .whitespacesAndNewlines)
    } catch {
        return nil
    }
}

func macPostAccessibilityAnnouncement(_ message: String) {
    let trimmed = message.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return }
    let target: Any = NSApp?.keyWindow ?? (NSApp as Any)
    NSAccessibility.post(
        element: target,
        notification: .announcementRequested,
        userInfo: [
            .announcement: trimmed,
            .priority: NSAccessibilityPriorityLevel.high.rawValue
        ]
    )
}

private final class MacCameraQrScannerModel: NSObject, ObservableObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    @Published var cameraError: String? = nil {
        didSet {
            if let msg = cameraError, msg != oldValue {
                DispatchQueue.main.async { macPostAccessibilityAnnouncement(msg) }
            }
        }
    }
    @Published var needsPermission: Bool = false
    @Published var manualLink: String = ""
    @Published var statusMsg: String? = nil {
        didSet {
            if let msg = statusMsg, msg != oldValue {
                DispatchQueue.main.async { macPostAccessibilityAnnouncement(msg) }
            }
        }
    }
    let session = AVCaptureSession()
    private let videoQueue = DispatchQueue(label: "io.github.jakharamit44.glidedrop.qrscan")
    private var lastAnalyzed: TimeInterval = 0
    private var didFinish = false
    private var onDetected: ((String) -> Void)?

    func start(onDetected: @escaping (String) -> Void) {
        self.onDetected = onDetected
        self.didFinish = false
        let status = AVCaptureDevice.authorizationStatus(for: .video)
        switch status {
        case .authorized:
            needsPermission = false
            configureAndRun()
        case .notDetermined:
            needsPermission = true
            AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
                DispatchQueue.main.async {
                    guard let self = self else { return }
                    self.needsPermission = !granted
                    if granted {
                        self.configureAndRun()
                    } else {
                        self.cameraError = "Camera access denied. Use Pick QR Image or Clipboard below."
                    }
                }
            }
        default:
            needsPermission = true
            cameraError = "Camera permission is turned off in System Settings. You can still scan from an image or clipboard."
        }
    }

    private func configureAndRun() {
        videoQueue.async { [weak self] in
            guard let self = self else { return }
            if self.session.isRunning { return }
            self.session.beginConfiguration()
            self.session.sessionPreset = .high
            for inp in self.session.inputs { self.session.removeInput(inp) }
            for out in self.session.outputs { self.session.removeOutput(out) }

            guard let device = AVCaptureDevice.default(for: .video),
                  let input = try? AVCaptureDeviceInput(device: device),
                  self.session.canAddInput(input) else {
                self.session.commitConfiguration()
                DispatchQueue.main.async {
                    self.cameraError = "No camera found. Pick a QR image or paste from clipboard."
                }
                return
            }
            self.session.addInput(input)

            let output = AVCaptureVideoDataOutput()
            output.alwaysDiscardsLateVideoFrames = true
            output.setSampleBufferDelegate(self, queue: self.videoQueue)
            if self.session.canAddOutput(output) {
                self.session.addOutput(output)
            }
            self.session.commitConfiguration()
            self.session.startRunning()
        }
    }

    func stop() {
        didFinish = true
        videoQueue.async { [weak self] in
            guard let self = self else { return }
            if self.session.isRunning {
                self.session.stopRunning()
            }
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard !didFinish else { return }
        let now = Date.timeIntervalSinceReferenceDate
        if now - lastAnalyzed < 0.14 { return }
        lastAnalyzed = now
        guard let pixelBuf = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let req = VNDetectBarcodesRequest()
        req.symbologies = [.qr]
        let handler = VNImageRequestHandler(cvPixelBuffer: pixelBuf, options: [:])
        try? handler.perform([req])
        if let text = req.results?.first?.payloadStringValue?.trimmingCharacters(in: .whitespacesAndNewlines),
           !text.isEmpty {
            didFinish = true
            stop()
            DispatchQueue.main.async { [weak self] in
                self?.onDetected?(text)
            }
        }
    }
}

private struct MacCameraPreviewNSView: NSViewRepresentable {
    let session: AVCaptureSession

    func makeNSView(context: Context) -> NSView {
        let view = NSView(frame: .zero)
        view.wantsLayer = true
        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.videoGravity = .resizeAspectFill
        layer.frame = view.bounds
        layer.autoresizingMask = [.layerWidthSizable, .layerHeightSizable]
        view.layer?.addSublayer(layer)
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        if let sub = nsView.layer?.sublayers?.first as? AVCaptureVideoPreviewLayer {
            sub.frame = nsView.bounds
        }
    }
}

struct MacQrScannerSheet: View {
    let p: MacThemePalette
    let onDetected: (String) -> Void
    let onCancel: () -> Void

    @StateObject private var scanner = MacCameraQrScannerModel()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 10) {
                    ZStack {
                        Circle()
                            .fill(p.indigoSubtle)
                            .frame(width: 38, height: 38)
                        Image(systemName: "qrcode.viewfinder")
                            .font(.system(size: 17, weight: .bold))
                            .foregroundColor(p.indigoText)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Scan GlideDrop QR")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundColor(p.textPrimary)
                        Text("Camera, QR screenshot, or clipboard link")
                            .font(.system(size: 12))
                            .foregroundColor(p.textSecondary)
                    }
                    Spacer()
                    Button(action: onCancel) {
                        Image(systemName: "xmark")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundColor(p.textSecondary)
                            .frame(width: 28, height: 28)
                            .background(Circle().fill(p.bgSubtle))
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .accessibilityLabel("Close QR scanner")
                }

                ZStack {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .fill(Color.black.opacity(0.88))
                    if scanner.cameraError == nil && !scanner.needsPermission {
                        MacCameraPreviewNSView(session: scanner.session)
                            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .stroke(Color.white.opacity(0.65), lineWidth: 2)
                            .frame(width: 150, height: 150)
                    } else {
                        VStack(spacing: 8) {
                            Image(systemName: "camera.viewfinder")
                                .font(.system(size: 28))
                                .foregroundColor(.white.opacity(0.8))
                            Text(scanner.cameraError ?? "Allow camera access to scan QR codes live.")
                                .font(.system(size: 12))
                                .foregroundColor(.white.opacity(0.85))
                                .multilineTextAlignment(.center)
                                .padding(.horizontal, 18)
                        }
                    }
                }
                .frame(height: 220)
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(p.border, lineWidth: 0.75)
                )

                HStack(spacing: 8) {
                    Button(action: {
                        let panel = NSOpenPanel()
                        panel.allowedContentTypes = [.png, .jpeg, .heic, .tiff, .bmp, .webP]
                        panel.canChooseDirectories = false
                        panel.allowsMultipleSelection = false
                        if panel.runModal() == .OK, let url = panel.url, let img = NSImage(contentsOf: url) {
                            if let code = macDecodeQrFromNSImage(img) {
                                onDetected(code)
                            } else {
                                scanner.statusMsg = "No QR code found in \(url.lastPathComponent)."
                            }
                        }
                    }) {
                        Label("Pick QR Image", systemImage: "photo")
                            .font(.system(size: 12.5, weight: .semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 8)
                    }
                    .buttonStyle(.bordered)

                    Button(action: {
                        let pb = NSPasteboard.general
                        if let imgs = pb.readObjects(forClasses: [NSImage.self], options: nil) as? [NSImage],
                           let firstImg = imgs.first,
                           let decoded = macDecodeQrFromNSImage(firstImg) {
                            onDetected(decoded)
                        } else if let urls = pb.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL],
                                  let firstUrl = urls.first,
                                  let fileImg = NSImage(contentsOf: firstUrl),
                                  let decoded = macDecodeQrFromNSImage(fileImg) {
                            onDetected(decoded)
                        } else if let str = pb.string(forType: .string)?.trimmingCharacters(in: .whitespacesAndNewlines),
                                  !str.isEmpty {
                            onDetected(str)
                        } else {
                            scanner.statusMsg = "Clipboard has no QR image or share link."
                        }
                    }) {
                        Label("From Clipboard", systemImage: "doc.on.clipboard")
                            .font(.system(size: 12.5, weight: .semibold))
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 8)
                    }
                    .buttonStyle(.bordered)
                }

                HStack(spacing: 8) {
                    TextField("Paste GlideDrop share link…", text: $scanner.manualLink)
                        .textFieldStyle(.roundedBorder)
                        .accessibilityLabel("GlideDrop share link")
                        .onSubmit {
                            let clean = scanner.manualLink.trimmingCharacters(in: .whitespacesAndNewlines)
                            if !clean.isEmpty { onDetected(clean) }
                        }
                    Button("Open") {
                        let clean = scanner.manualLink.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !clean.isEmpty { onDetected(clean) }
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(p.indigo)
                    .disabled(scanner.manualLink.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }

                if let msg = scanner.statusMsg {
                    Text(msg)
                        .font(.system(size: 11.5, weight: .medium))
                        .foregroundColor(p.dangerText)
                }
            }
            .padding(18)
        }
        .frame(maxWidth: 440, maxHeight: 520)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onAppear {
            scanner.start(onDetected: onDetected)
        }
        .onDisappear {
            scanner.stop()
        }
        .onExitCommand {
            onCancel()
        }
    }
}

private final class MacBrowserShareModalUiState: ObservableObject {
    @Published var showPin: Bool = false
    @Published var editingPin: Bool = false
    @Published var triggerQrSharePicker: Bool = false
    @Published var qrSavedHint: String? = nil
}

struct MacBrowserShareSetupSheet: View {
    let p: MacThemePalette
    let fileCount: Int
    let totalBytes: Int64
    @Binding var pinDraft: String
    let onCreateLink: () -> Void
    let onCancel: () -> Void
    @StateObject private var uiState = MacBrowserShareModalUiState()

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
                HStack(spacing: 6) {
                    Group {
                        if uiState.showPin {
                            TextField("Optional PIN (leave empty for no PIN)", text: Binding(
                                get: { pinDraft },
                                set: { pinDraft = $0.count > 32 ? String($0.prefix(32)) : $0 }
                            ))
                            .accessibilityLabel("Optional share PIN")
                        } else {
                            SecureField("Optional PIN (leave empty for no PIN)", text: Binding(
                                get: { pinDraft },
                                set: { pinDraft = $0.count > 32 ? String($0.prefix(32)) : $0 }
                            ))
                            .accessibilityLabel("Optional share PIN")
                        }
                    }
                    .textFieldStyle(.roundedBorder)
                    Button(action: { uiState.showPin.toggle() }) {
                        Image(systemName: uiState.showPin ? "eye.slash" : "eye")
                            .font(.system(size: 13))
                            .foregroundColor(p.textSecondary)
                            .frame(width: 28, height: 28)
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .help(uiState.showPin ? "Hide PIN" : "Show PIN")
                    .accessibilityLabel(uiState.showPin ? "Hide PIN" : "Show PIN")
                }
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
        .frame(maxWidth: 420)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onExitCommand {
            onCancel()
        }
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

    @StateObject private var uiState = MacBrowserShareModalUiState()

    var body: some View {
        let isWan = (mode == "wan")
        let activeUrl = isWan ? state.wanUrl : state.localUrl

        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Share via Browser Link")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundColor(p.textPrimary)
                        Text("\(state.fileCount) file(s) · \(ByteCountFormatter.string(fromByteCount: state.totalBytes, countStyle: .file))")
                            .font(.system(size: 12).monospacedDigit())
                            .foregroundColor(p.textSecondary)
                    }
                    Spacer()
                    Button(action: onMinimize) {
                        Image(systemName: "xmark")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundColor(p.textSecondary)
                            .frame(width: 28, height: 28)
                            .background(Circle().fill(p.bgSubtle))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Keep sharing active in background")
                    .help("Keep sharing active in background")
                }

                HStack(spacing: 6) {
                    let needsRelaySetup = (isWan && !state.relayConfigured)
                    Text(isWan ? (state.relayConfigured ? state.relayStatus : "Setup needed") : "Same Wi-Fi · TLS 1.3")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(needsRelaySetup ? p.amberText : p.emeraldText)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(Capsule().fill(needsRelaySetup ? p.amberSubtle : p.emeraldSubtle))
                    if state.pinProtected {
                        Text("PIN Protected")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(p.indigoText)
                            .padding(.horizontal, 9)
                            .padding(.vertical, 4)
                            .background(Capsule().fill(p.indigoSubtle))
                    }
                    Spacer()
                }

                let warningFill = isWan ? p.emeraldSubtle : p.amberSubtle
                let warningText = isWan ? p.emeraldText : p.amberText
                HStack(spacing: 6) {
                    Image(systemName: isWan ? "lock.shield.fill" : "exclamationmark.triangle.fill")
                        .foregroundColor(warningText)
                        .accessibilityHidden(true)
                    Text(isWan
                         ? "End-to-End Encrypted (AES-256-GCM + HMAC) with zero browser cert prompts. Key stays in QR link."
                         : "LAN TLS 1.3 · Self-signed cert (click Advanced -> Proceed; Cert ID: \(state.localCertPin)). Use Cloudflare Relay for no warning.")
                        .font(.system(size: 11.5))
                        .foregroundColor(warningText)
                }
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(warningFill))

                Picker("Mode", selection: $mode) {
                    Text("Same Wi-Fi").tag("lan")
                    Text("Cloudflare Relay").tag("wan")
                }
                .pickerStyle(.segmented)

                if isWan && (!state.relayConfigured || editingRelay) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Cloudflare Worker URL")
                            .font(.system(size: 12.5, weight: .semibold))
                            .foregroundColor(p.textPrimary)
                        TextField("https://glidedrop-relay.yourname.workers.dev", text: $relayDraft)
                            .textFieldStyle(.roundedBorder)
                            .accessibilityLabel("Cloudflare Worker relay URL")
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
                                .accessibilityLabel("Share link QR code")
                        }
                        Text(activeUrl)
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundColor(p.textSecondary)
                            .lineLimit(2)
                            .truncationMode(.middle)
                            .textSelection(.enabled)
                            .help(activeUrl)
                            .padding(8)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(p.bgSubtle))

                        HStack(spacing: 8) {
                            Button(action: { uiState.triggerQrSharePicker = true }) {
                                Label("Share QR", systemImage: "qrcode")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(.white)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 9)
                                    .background(Capsule().fill(p.indigo))
                            }
                            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                            .background(MacSharePickerAnchor(trigger: $uiState.triggerQrSharePicker, textUrl: activeUrl))

                            Button(action: {
                                if let img = macGenerateQrShareImage(activeUrl) {
                                    let pb = NSPasteboard.general
                                    pb.clearContents()
                                    pb.writeObjects([img])
                                    uiState.qrSavedHint = "Copied QR code image to clipboard"
                                }
                            }) {
                                Label("Copy QR", systemImage: "qrcode.viewfinder")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(p.textPrimary)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 9)
                                    .background(
                                        Capsule()
                                            .fill(p.bgSubtle)
                                            .overlay(Capsule().stroke(p.border, lineWidth: 0.75))
                                    )
                            }
                            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                        }

                        HStack(spacing: 8) {
                            Button("Copy Link") {
                                onCopyLink(activeUrl)
                                uiState.qrSavedHint = "Copied share link to clipboard"
                            }
                            .buttonStyle(.bordered)
                            .frame(maxWidth: .infinity)

                            Button("Save QR PNG…") {
                                let panel = NSSavePanel()
                                panel.nameFieldStringValue = "glidedrop-qr.png"
                                panel.allowedContentTypes = [.png]
                                if panel.runModal() == .OK,
                                   let dest = panel.url,
                                   let img = macGenerateQrShareImage(activeUrl),
                                   let tiff = img.tiffRepresentation,
                                   let rep = NSBitmapImageRep(data: tiff),
                                   let png = rep.representation(using: .png, properties: [:]) {
                                    do {
                                        try png.write(to: dest, options: .atomic)
                                        uiState.qrSavedHint = "Saved \(dest.lastPathComponent)"
                                    } catch {
                                        uiState.qrSavedHint = "Unable to save QR image: \(error.localizedDescription)"
                                    }
                                }
                            }
                            .buttonStyle(.bordered)
                            .frame(maxWidth: .infinity)
                        }

                        if isWan {
                            Button("Relay URL") {
                                relayDraft = relayWorkerUrl
                                editingRelay = true
                            }
                            .buttonStyle(.bordered)
                            .frame(maxWidth: .infinity)
                        }

                        if uiState.editingPin {
                            VStack(alignment: .leading, spacing: 8) {
                                Text(state.pinProtected ? "Change PIN" : "Add PIN")
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundColor(p.textPrimary)
                                HStack(spacing: 6) {
                                    Group {
                                        if uiState.showPin {
                                            TextField("Optional PIN (leave empty to remove)", text: Binding(
                                                get: { pinDraft },
                                                set: { pinDraft = $0.count > 32 ? String($0.prefix(32)) : $0 }
                                            ))
                                            .accessibilityLabel("Optional share PIN")
                                        } else {
                                            SecureField("Optional PIN (leave empty to remove)", text: Binding(
                                                get: { pinDraft },
                                                set: { pinDraft = $0.count > 32 ? String($0.prefix(32)) : $0 }
                                            ))
                                            .accessibilityLabel("Optional share PIN")
                                        }
                                    }
                                    .textFieldStyle(.roundedBorder)
                                    Button(action: { uiState.showPin.toggle() }) {
                                        Image(systemName: uiState.showPin ? "eye.slash" : "eye")
                                            .font(.system(size: 12.5))
                                            .foregroundColor(p.textSecondary)
                                            .frame(width: 26, height: 26)
                                    }
                                    .buttonStyle(.plain)
                                    .accessibilityLabel(uiState.showPin ? "Hide PIN" : "Show PIN")
                                }
                                HStack(spacing: 8) {
                                    Button("Cancel") {
                                        uiState.editingPin = false
                                        pinDraft = ""
                                    }
                                    .buttonStyle(.bordered)
                                    .frame(maxWidth: .infinity)

                                    Button("Update Link") {
                                        let next = pinDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                        uiState.editingPin = false
                                        pinDraft = ""
                                        onUpdatePin(next)
                                    }
                                    .buttonStyle(.borderedProminent)
                                    .tint(p.indigo)
                                    .frame(maxWidth: .infinity)
                                }
                            }
                            .padding(10)
                            .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(p.bgSubtle))
                        } else {
                            HStack(spacing: 8) {
                                Button(state.pinProtected ? "Change PIN" : "Add PIN") {
                                    pinDraft = ""
                                    uiState.editingPin = true
                                }
                                .buttonStyle(.bordered)
                                .frame(maxWidth: .infinity)

                                if state.pinProtected {
                                    Button("Remove PIN") {
                                        pinDraft = ""
                                        onUpdatePin("")
                                    }
                                    .buttonStyle(.bordered)
                                    .frame(maxWidth: .infinity)
                                }
                            }
                        }

                        if let savedHint = uiState.qrSavedHint {
                            Text(savedHint)
                                .font(.system(size: 11, weight: .medium))
                                .foregroundColor(p.emeraldText)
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
                                Text(macFormatSpeed(state.speedBytesPerSec))
                                    .font(.system(size: 12, weight: .semibold).monospacedDigit())
                                    .foregroundColor(p.indigoText)
                            }
                        }
                        ProgressView(value: frac)
                            .accessibilityLabel("Browser share progress")
                            .accessibilityValue("\(Int(frac * 100)) percent")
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
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))

                    Button(action: onStopSharing) {
                        Text("Stop Sharing")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(p.dangerText)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 9)
                            .background(Capsule().fill(p.dangerSubtle))
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
            }
            .padding(18)
        }
        .frame(maxWidth: 440, maxHeight: 590)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onExitCommand {
            onMinimize()
        }
    }
}

enum MacQrReceivePhase: Equatable {
    case idle
    case confirmCustomRelay
    case connecting
    case pinRequired
    case verifyingPin
    case ready
    case downloading
    case completed
    case error
}

struct MacRemoteShareFile: Equatable, Identifiable {
    var id: Int { index }
    let index: Int
    let name: String
    let sizeBytes: Int64
    let chunkSize: Int
    let chunkCount: Int
}

func checkedMacShareTotalBytes(_ files: [MacRemoteShareFile]) -> Int64? {
    var total: Int64 = 0
    for file in files {
        guard file.sizeBytes >= 0 else { return nil }
        let (nextTotal, overflow) = total.addingReportingOverflow(file.sizeBytes)
        guard !overflow else { return nil }
        total = nextTotal
    }
    return total
}

struct MacQrReceiveState: Equatable {
    var sessionId: UUID = UUID()
    var active: Bool = false
    var phase: MacQrReceivePhase = .idle
    var mode: String = "wan"
    var senderName: String = ""
    var customRelayHost: String = ""
    var files: [MacRemoteShareFile] = []
    var downloadedIndices: Set<Int> = []
    var activeFileIndex: Int? = nil
    var bytesReceived: Int64 = 0
    var totalTargetBytes: Int64 = 0
    var speedBytesPerSec: Int64 = 0
    var statusText: String = ""
    var errorText: String? = nil
    var remainingPinAttempts: Int? = nil
}

enum MacParsedShareLink {
    case wanRelay(roomId: String, rawKey: Data, pinHint: Bool, relayWsUrl: String, relayHost: String, requiresConfirm: Bool)
    case lanHttps(roomId: String, rawKey: Data, pinHint: Bool, host: String, port: Int, certFingerprint: String)
}

func macIsValidLanCertificateFingerprint(_ raw: String) -> Bool {
    raw.count == 64 && raw.unicodeScalars.allSatisfy {
        ($0.value >= 48 && $0.value <= 57) || ($0.value >= 97 && $0.value <= 102)
    }
}

func macPinnedServerTrustMatchesLeaf(_ trust: SecTrust, expectedFingerprint: String) -> Bool {
    guard macIsValidLanCertificateFingerprint(expectedFingerprint),
          let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
          let cert = chain.first else {
        return false
    }
    let actual = SHA256.hash(data: SecCertificateCopyData(cert) as Data)
        .map { String(format: "%02x", $0) }.joined()
    return actual == expectedFingerprint
}

func isAllowedMacLanShareHost(_ rawHost: String, allowLoopback: Bool = false) -> Bool {
    var clean = rawHost.trimmingCharacters(in: .whitespacesAndNewlines)
    if clean.hasPrefix("[") && clean.hasSuffix("]") {
        clean = String(clean.dropFirst().dropLast())
    }
    guard !clean.isEmpty, !clean.contains("%") else { return false }
    var addr4 = in_addr()
    if inet_pton(AF_INET, clean, &addr4) == 1 {
        let octets = clean.split(separator: ".", omittingEmptySubsequences: false)
        guard octets.count == 4, octets.allSatisfy({ $0 == "0" || !$0.hasPrefix("0") }) else { return false }
        let ip = UInt32(bigEndian: addr4.s_addr)
        let b0 = (ip >> 24) & 0xFF
        let b1 = (ip >> 16) & 0xFF
        if allowLoopback && b0 == 127 { return true }
        if b0 == 10 { return true }
        if b0 == 172 && (16...31).contains(b1) { return true }
        if b0 == 192 && b1 == 168 { return true }
        if b0 == 169 && b1 == 254 { return true }
        if b0 == 100 && (64...127).contains(b1) { return true }
        return false
    }
    var addr6 = in6_addr()
    if clean.contains(":"), inet_pton(AF_INET6, clean, &addr6) == 1 {
        return withUnsafeBytes(of: &addr6) { raw -> Bool in
            let b = raw.bindMemory(to: UInt8.self)
            guard b.count == 16 else { return false }
            if allowLoopback && (0..<15).allSatisfy({ b[$0] == 0 }) && b[15] == 1 {
                return true
            }
            let isLinkLocal = (b[0] == 0xfe) && ((b[1] & 0xc0) == 0x80)
            let isUla = (b[0] & 0xfe) == 0xfc
            return isLinkLocal || isUla
        }
    }
    return false
}

private func macParseShareFragmentParams(_ fragment: String) -> [String: String] {
    var out: [String: String] = [:]
    for part in fragment.split(separator: "&") {
        let s = String(part)
        if s.isEmpty { continue }
        let pieces = s.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
        let rawK = String(pieces[0]).replacingOccurrences(of: "+", with: "%2B")
        let rawV = pieces.count > 1 ? String(pieces[1]).replacingOccurrences(of: "+", with: "%2B") : ""
        guard let k = rawK.removingPercentEncoding, let v = rawV.removingPercentEncoding else { continue }
        if out[k] == nil { out[k] = v }
    }
    return out
}

func parseMacGlideDropShareUrl(_ raw: String, trustedRelayUrl: String = "", allowLoopbackForTests: Bool = false) -> MacParsedShareLink? {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty, trimmed.count <= 4096,
          !trimmed.unicodeScalars.contains(where: { $0.value <= 0x20 || $0.value == 0x7F }),
          let comps = URLComponents(string: trimmed),
          comps.user == nil, comps.password == nil,
          comps.percentEncodedUser == nil, comps.percentEncodedPassword == nil,
          let scheme = comps.scheme?.lowercased(), (scheme == "https" || scheme == "http"),
          let rawHost = comps.host, !rawHost.isEmpty,
          let rawFrag = comps.percentEncodedFragment, !rawFrag.isEmpty else {
        return nil
    }
    let fragParams = macParseShareFragmentParams(rawFrag)
    guard let keyB64 = fragParams["k"], keyB64.count >= 42, keyB64.count <= 48,
          let rawKey = macB64UrlDecode(keyB64), rawKey.count == 32 else {
        return nil
    }
    let pinHint = (fragParams["p"] == "1")
    let cleanPath = comps.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))

    // 1. Same Wi-Fi LAN HTTPS link: https://<lan-ip>:<port>/s/<roomId>#k=...
    let pathParts = cleanPath.split(separator: "/", omittingEmptySubsequences: false)
    if pathParts.count == 2 && pathParts[0] == "s" {
        let roomCandidate = String(pathParts[1]).lowercased()
        let isHexRoom = (16...64).contains(roomCandidate.count) &&
            roomCandidate.count % 2 == 0 &&
            roomCandidate.unicodeScalars.allSatisfy({
                ($0.value >= 48 && $0.value <= 57) || ($0.value >= 97 && $0.value <= 102)
            })
        guard scheme == "https", isHexRoom,
              let port = comps.port, (1...65535).contains(port),
              let certFingerprint = fragParams["c"],
              macIsValidLanCertificateFingerprint(certFingerprint),
              isAllowedMacLanShareHost(rawHost, allowLoopback: allowLoopbackForTests) else {
            return nil
        }
        return .lanHttps(roomId: roomCandidate, rawKey: rawKey, pinHint: pinHint, host: rawHost, port: port, certFingerprint: certFingerprint)
    }

    // 2. Cloudflare Relay WAN link: https://<host>/.../receive#r=<roomId>&k=<key>&w=<relay>
    let lowerPath = cleanPath.lowercased()
    let isReceivePath = (lowerPath == "receive" || lowerPath == "receive.html" ||
                         lowerPath.hasSuffix("/receive") || lowerPath.hasSuffix("/receive.html"))
    let roomParam = (fragParams["r"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    let isHexRoom = (16...64).contains(roomParam.count) &&
        roomParam.count % 2 == 0 &&
        roomParam.unicodeScalars.allSatisfy({
            ($0.value >= 48 && $0.value <= 57) || ($0.value >= 97 && $0.value <= 102)
        })
    guard isReceivePath, isHexRoom else { return nil }
    let hostLower = rawHost.lowercased()
    if scheme == "http" && hostLower != "localhost" && hostLower != "127.0.0.1" && hostLower != "::1" {
        return nil
    }
    let relayCandidate = (fragParams["w"]?.isEmpty == false) ? fragParams["w"]! : MAC_DEFAULT_RELAY_URL
    guard let normalizedRelay = normalizeMacRelayUrl(relayCandidate),
          let relayComps = URLComponents(string: normalizedRelay),
          let relayHostOnly = relayComps.host?.lowercased() else {
        return nil
    }
    let defaultRelay = normalizeMacRelayUrl(MAC_DEFAULT_RELAY_URL)
    let configuredRelay = normalizeMacRelayUrl(trustedRelayUrl)
    let isLocalRelay = (relayHostOnly == "localhost" || relayHostOnly == "127.0.0.1" || relayHostOnly == "::1")
    let requiresConfirm = !isLocalRelay &&
        normalizedRelay != defaultRelay &&
        (configuredRelay == nil || normalizedRelay != configuredRelay)
    let hostDisplay = relayComps.port.map { "\(relayHostOnly):\($0)" } ?? relayHostOnly
    return .wanRelay(
        roomId: roomParam,
        rawKey: rawKey,
        pinHint: pinHint,
        relayWsUrl: normalizedRelay,
        relayHost: hostDisplay,
        requiresConfirm: requiresConfirm
    )
}

private final class MacNoRedirectUrlSessionDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

private final class MacScopedLanUrlSessionDelegate: NSObject, URLSessionDataDelegate, URLSessionTaskDelegate {
    let allowedHost: String
    let allowedPort: Int
    let expectedFingerprint: String
    var onResponse: ((HTTPURLResponse) -> Void)?
    var onData: ((Data) -> Void)?
    var onComplete: ((Error?) -> Void)?

    init(host: String, port: Int, expectedFingerprint: String) {
        self.allowedHost = host.trimmingCharacters(in: CharacterSet(charactersIn: "[]")).lowercased()
        self.allowedPort = port
        self.expectedFingerprint = expectedFingerprint
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }

    func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge,
        completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
    ) {
        let space = challenge.protectionSpace
        let hostClean = space.host.trimmingCharacters(in: CharacterSet(charactersIn: "[]")).lowercased()
        if space.authenticationMethod == NSURLAuthenticationMethodServerTrust,
           hostClean == allowedHost,
           space.port == allowedPort,
           let trust = space.serverTrust,
           macPinnedServerTrustMatchesLeaf(trust, expectedFingerprint: expectedFingerprint) {
            completionHandler(.useCredential, URLCredential(trust: trust))
        } else {
            completionHandler(.cancelAuthenticationChallenge, nil)
        }
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        if let http = response as? HTTPURLResponse {
            onResponse?(http)
        }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        onData?(data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        onComplete?(error)
    }
}

final class MacBrowserShareReceiver {
    private static let pullWindow = 6
    private static let maxManifestFiles = 10_000
    private enum ActiveShareTarget {
        case wanRelay(roomId: String, relayWsUrl: String, relayHost: String)
        case lanHttps(roomId: String, host: String, port: Int, certFingerprint: String)
    }

    private let queue = DispatchQueue(label: "io.github.jakharamit44.glidedrop.macshare.rx", qos: .userInitiated)
    private var sessionGen: Int = 0
    private var downloadEpoch: Int = 0
    private var curState: MacQrReceiveState? = nil {
        didSet {
            if let err = curState?.errorText, !err.isEmpty, err != oldValue?.errorText {
                DispatchQueue.main.async { macPostAccessibilityAnnouncement(err) }
            }
        }
    }

    private var activeTarget: ActiveShareTarget? = nil
    private var activeRawKey: Data = Data()
    private var pinRequired: Bool = false
    private var submittedPin: String? = nil
    private var userSubmittedPinAttempt: Bool = false
    private var pendingNonce: String? = nil
    private var lastAuthedNonce: String? = nil
    private var unlockedEncKey: SymmetricKey? = nil
    private var lanCookieToken: String? = nil
    private var senderName: String = ""
    private var manifestFiles: [MacRemoteShareFile] = []

    private var wsSession: URLSession? = nil
    private var wsTask: URLSessionWebSocketTask? = nil
    private var wsPingTimer: DispatchSourceTimer? = nil
    private var lanActiveSession: URLSession? = nil
    private var lanActiveTask: URLSessionDataTask? = nil
    private var downloadBusy: Bool = false

    private final class ActiveRelayDownload {
        let file: MacRemoteShareFile
        let roomPrefix8: Data
        let encKey: SymmetricKey
        let partUrl: URL
        let handle: FileHandle
        let batchAlreadyDone: Int64
        let batchTotalBytes: Int64
        let startedAt: TimeInterval
        var nextExpectedChunk: Int = 0
        var nextPullChunk: Int = 0
        var receivedBytes: Int64 = 0
        var writtenBytes: Int64 = 0
        var lastEmitAt: TimeInterval = 0
        var outOfOrder: [Int: Data] = [:]
        var onComplete: ((Result<URL, Error>) -> Void)?

        init(
            file: MacRemoteShareFile,
            roomPrefix8: Data,
            encKey: SymmetricKey,
            partUrl: URL,
            handle: FileHandle,
            batchAlreadyDone: Int64,
            batchTotalBytes: Int64,
            startedAt: TimeInterval
        ) {
            self.file = file
            self.roomPrefix8 = roomPrefix8
            self.encKey = encKey
            self.partUrl = partUrl
            self.handle = handle
            self.batchAlreadyDone = batchAlreadyDone
            self.batchTotalBytes = batchTotalBytes
            self.startedAt = startedAt
        }
    }

    private var activeRelayDownload: ActiveRelayDownload? = nil
    private var ffiReceiverHandle: Int64 = 0
    private var usingFfiReceiver = false
    private var rustProc: Process? = nil
    private var rustStdin: FileHandle? = nil
    private var rustStdout: FileHandle? = nil
    private var rustStdoutBuf = Data()
    private var rustSessionId = UUID()
    private var usingRustReceiver = false

    var onStateChanged: ((MacQrReceiveState?) -> Void)?
    var onFileSaved: ((URL) -> Void)?

    func openLink(_ rawUrl: String, trustedRelayUrl: String = "", allowLoopbackForTests: Bool = false) -> Bool {
        guard let parsed = parseMacGlideDropShareUrl(rawUrl, trustedRelayUrl: trustedRelayUrl, allowLoopbackForTests: allowLoopbackForTests) else {
            return false
        }
        queue.async { [weak self] in
            guard let self = self else { return }
            self.teardownLocked(emitNil: false)
            self.sessionGen += 1
            let gen = self.sessionGen
            if RustCoreFfi.shared.isLoaded {
                let h = RustCoreFfi.shared.browserReceiveCreate { [weak self] jsonLine in
                    guard let lineData = jsonLine.data(using: .utf8) else { return }
                    self?.queue.async {
                        guard let self = self, self.sessionGen == gen else { return }
                        self.handleRustReceiverLine(gen: gen, data: lineData)
                    }
                }
                if h > 0 {
                    self.ffiReceiverHandle = h
                    self.usingFfiReceiver = true
                    self.usingRustReceiver = false
                    self.rustSessionId = UUID()
                    _ = RustCoreFfi.shared.browserReceiveOpenLink(
                        handle: h,
                        rawUrl: rawUrl,
                        trustedRelay: trustedRelayUrl,
                        allowLoopback: allowLoopbackForTests
                    )
                    return
                }
            }
            if let binPath = resolveTransportBinaryPath(),
               self.ensureRustReceiverLocked(gen: gen, binPath: binPath) {
                self.usingRustReceiver = true
                self.rustSessionId = UUID()
                self.sendRustReceiverCmd([
                    "cmd": "open_link",
                    "url": rawUrl,
                    "trusted_relay_url": trustedRelayUrl,
                    "allow_loopback": allowLoopbackForTests,
                ])
                return
            }
            self.usingRustReceiver = false
            switch parsed {
            case .wanRelay(let roomId, let rawKey, let pinHint, let relayWsUrl, let relayHost, let requiresConfirm):
                self.activeTarget = .wanRelay(roomId: roomId, relayWsUrl: relayWsUrl, relayHost: relayHost)
                self.activeRawKey = rawKey
                self.pinRequired = pinHint
                if requiresConfirm {
                    self.curState = MacQrReceiveState(
                        active: true,
                        phase: .confirmCustomRelay,
                        mode: "wan",
                        customRelayHost: relayHost,
                        statusText: "Custom relay confirmation required"
                    )
                    self.emitState(gen)
                } else {
                    self.startWanLocked(gen: gen)
                }
            case .lanHttps(let roomId, let rawKey, let pinHint, let host, let port, let certFingerprint):
                self.activeTarget = .lanHttps(roomId: roomId, host: host, port: port, certFingerprint: certFingerprint)
                self.activeRawKey = rawKey
                self.pinRequired = pinHint
                self.curState = MacQrReceiveState(
                    active: true,
                    phase: .connecting,
                    mode: "lan",
                    statusText: "Connecting to \(host):\(port) over TLS 1.3…"
                )
                self.emitState(gen)
                self.fetchLanNonceAndAuth(gen: gen)
            }
        }
        return true
    }

    func confirmCustomRelay() {
        queue.async { [weak self] in
            guard let self = self else { return }
            if self.usingFfiReceiver, self.ffiReceiverHandle > 0 {
                RustCoreFfi.shared.browserReceiveConfirmCustomRelay(handle: self.ffiReceiverHandle)
                return
            }
            if self.usingRustReceiver {
                self.sendRustReceiverCmd(["cmd": "confirm_custom_relay"])
                return
            }
            guard self.curState?.phase == .confirmCustomRelay else { return }
            self.startWanLocked(gen: self.sessionGen)
        }
    }

    func submitPin(_ rawPin: String) {
        queue.async { [weak self] in
            guard let self = self else { return }
            if self.usingFfiReceiver, self.ffiReceiverHandle > 0 {
                RustCoreFfi.shared.browserReceiveSubmitPin(handle: self.ffiReceiverHandle, pin: rawPin)
                return
            }
            if self.usingRustReceiver {
                self.sendRustReceiverCmd(["cmd": "submit_pin", "pin": rawPin])
                return
            }
            let gen = self.sessionGen
            let clean = macNormalizeSharePin(rawPin)
            guard !clean.isEmpty else {
                self.curState?.errorText = "Enter the PIN shared by the sender."
                self.emitState(gen)
                return
            }
            self.submittedPin = clean
            self.userSubmittedPinAttempt = true
            self.curState?.phase = .verifyingPin
            self.curState?.statusText = "Verifying PIN…"
            self.curState?.errorText = nil
            self.emitState(gen)

            guard let target = self.activeTarget else { return }
            switch target {
            case .wanRelay(let roomId, _, _):
                if let nonce = self.pendingNonce, let task = self.wsTask {
                    self.lastAuthedNonce = nonce
                    self.sendWanAuthProofLocked(gen: gen, roomId: roomId, nonce: nonce, pin: clean, task: task)
                } else {
                    self.startWanLocked(gen: gen)
                }
            case .lanHttps:
                self.authenticateLanLocked(gen: gen, pin: clean, userTriggered: true)
            }
        }
    }

    func downloadFile(index: Int) {
        queue.async { [weak self] in
            guard let self = self else { return }
            if self.usingFfiReceiver, self.ffiReceiverHandle > 0 {
                let dlDir = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
                    ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Downloads")
                RustCoreFfi.shared.browserReceiveDownload(handle: self.ffiReceiverHandle, fileIndex: index, downloadAll: false, downloadsDir: dlDir.path)
                return
            }
            if self.usingRustReceiver {
                self.sendRustReceiverCmd(["cmd": "download_file", "file_index": index])
                return
            }
            guard let file = self.manifestFiles.first(where: { $0.index == index }) else { return }
            self.startBatchDownloadLocked(targets: [file])
        }
    }

    func downloadAll() {
        queue.async { [weak self] in
            guard let self = self else { return }
            if self.usingFfiReceiver, self.ffiReceiverHandle > 0 {
                let dlDir = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
                    ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Downloads")
                RustCoreFfi.shared.browserReceiveDownload(handle: self.ffiReceiverHandle, fileIndex: 0, downloadAll: true, downloadsDir: dlDir.path)
                return
            }
            if self.usingRustReceiver {
                self.sendRustReceiverCmd(["cmd": "download_all"])
                return
            }
            let done = self.curState?.downloadedIndices ?? []
            let remaining = self.manifestFiles.filter { !done.contains($0.index) }
            let targets = remaining.isEmpty ? self.manifestFiles : remaining
            self.startBatchDownloadLocked(targets: targets)
        }
    }

    func cancelDownload() {
        queue.async { [weak self] in
            guard let self = self else { return }
            if self.usingFfiReceiver, self.ffiReceiverHandle > 0 {
                RustCoreFfi.shared.browserReceiveCancel(handle: self.ffiReceiverHandle)
                return
            }
            if self.usingRustReceiver {
                self.sendRustReceiverCmd(["cmd": "cancel_download"])
                return
            }
            guard self.curState?.phase == .downloading else { return }
            let gen = self.sessionGen
            self.downloadEpoch += 1
            self.downloadBusy = false
            if let dl = self.activeRelayDownload {
                self.activeRelayDownload = nil
                self.wsTask?.send(.string("{\"type\":\"file_cancel\",\"fileIndex\":\(dl.file.index)}")) { _ in }
                try? dl.handle.close()
                try? FileManager.default.removeItem(at: dl.partUrl)
            }
            self.lanActiveTask?.cancel()
            self.lanActiveTask = nil
            self.lanActiveSession?.invalidateAndCancel()
            self.lanActiveSession = nil
            self.curState?.phase = self.manifestFiles.isEmpty ? .error : .ready
            self.curState?.activeFileIndex = nil
            self.curState?.speedBytesPerSec = 0
            self.curState?.statusText = "Download cancelled"
            self.curState?.errorText = nil
            self.emitState(gen)
        }
    }

    private func ensureRustReceiverLocked(gen: Int, binPath: String) -> Bool {
        let downloadsDir = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Downloads")
        let proc = Process()
        let inPipe = Pipe()
        let outPipe = Pipe()
        proc.executableURL = URL(fileURLWithPath: binPath)
        proc.arguments = ["browser-receive", "--downloads", downloadsDir.path]
        proc.standardInput = inPipe
        proc.standardOutput = outPipe
        proc.standardError = FileHandle.nullDevice
        do {
            try proc.run()
        } catch {
            try? inPipe.fileHandleForReading.close()
            try? inPipe.fileHandleForWriting.close()
            try? outPipe.fileHandleForReading.close()
            try? outPipe.fileHandleForWriting.close()
            return false
        }
        self.rustProc = proc
        self.rustStdin = inPipe.fileHandleForWriting
        self.rustStdout = outPipe.fileHandleForReading
        self.rustStdoutBuf.removeAll()
        outPipe.fileHandleForReading.readabilityHandler = { [weak self] fh in
            let chunk = fh.availableData
            guard !chunk.isEmpty else {
                fh.readabilityHandler = nil
                return
            }
            self?.queue.async {
                guard let self = self, self.sessionGen == gen else { return }
                self.rustStdoutBuf.append(chunk)
                while let nl = self.rustStdoutBuf.firstIndex(of: 0x0A) {
                    let lineData = self.rustStdoutBuf.subdata(in: self.rustStdoutBuf.startIndex..<nl)
                    self.rustStdoutBuf.removeSubrange(self.rustStdoutBuf.startIndex...nl)
                    self.handleRustReceiverLine(gen: gen, data: lineData)
                }
            }
        }
        return true
    }

    private func sendRustReceiverCmd(_ payload: [String: Any]) {
        guard let stdin = rustStdin,
              var data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        data.append(0x0A)
        try? stdin.write(contentsOf: data)
    }

    private func mapRustReceivePhase(_ raw: String) -> MacQrReceivePhase {
        switch raw {
        case "CONFIRM_CUSTOM_RELAY": return .confirmCustomRelay
        case "CONNECTING": return .connecting
        case "PIN_REQUIRED": return .pinRequired
        case "VERIFYING_PIN": return .verifyingPin
        case "READY": return .ready
        case "DOWNLOADING": return .downloading
        case "COMPLETED": return .completed
        case "ERROR": return .error
        default: return .idle
        }
    }

    private func handleRustReceiverLine(gen: Int, data: Data) {
        guard sessionGen == gen,
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let event = obj["event"] as? String else { return }
        if event == "file_saved" {
            guard let path = obj["path"] as? String else { return }
            let size = (obj["size"] as? NSNumber)?.int64Value ?? 0
            let peer = self.senderName.isEmpty ? "QR Share" : self.senderName
            appendReceivedLog(
                kind: "FILE",
                value: path,
                sizeBytes: size,
                direction: "received",
                peerName: peer
            )
            let url = URL(fileURLWithPath: path)
            let cb = self.onFileSaved
            DispatchQueue.main.async { cb?(url) }
            return
        }
        if event == "state" {
            if obj["state"] is NSNull {
                self.curState = nil
                let cb = self.onStateChanged
                DispatchQueue.main.async { cb?(nil) }
                return
            }
            guard let s = obj["state"] as? [String: Any] else { return }
            let filesRaw = (s["files"] as? [[String: Any]]) ?? []
            let files: [MacRemoteShareFile] = filesRaw.compactMap { f in
                guard let idx = (f["index"] as? NSNumber)?.intValue,
                      let name = f["name"] as? String,
                      let size = (f["size"] as? NSNumber)?.int64Value else { return nil }
                let cs = (f["chunkSize"] as? NSNumber)?.intValue ?? MAC_RELAY_CHUNK_BYTES
                let cc = (f["chunkCount"] as? NSNumber)?.intValue ?? macShareChunkCount(size)
                return MacRemoteShareFile(index: idx, name: name, sizeBytes: size, chunkSize: cs, chunkCount: cc)
            }
            let dlIndices = Set(((s["downloadedIndices"] as? [NSNumber]) ?? []).map(\.intValue))
            let activeIdx = (s["activeFileIndex"] as? NSNumber)?.intValue ?? -1
            let errStr = s["errorText"] as? String
            let sender = (s["senderName"] as? String) ?? ""
            if !sender.isEmpty { self.senderName = sender }
            if !files.isEmpty { self.manifestFiles = files }
            let state = MacQrReceiveState(
                sessionId: self.rustSessionId,
                active: (s["active"] as? Bool) ?? false,
                phase: self.mapRustReceivePhase((s["phase"] as? String) ?? "IDLE"),
                mode: (s["mode"] as? String) ?? "wan",
                senderName: sender,
                customRelayHost: (s["customRelayHost"] as? String) ?? "",
                files: files,
                downloadedIndices: dlIndices,
                activeFileIndex: activeIdx >= 0 ? activeIdx : nil,
                bytesReceived: (s["bytesReceived"] as? NSNumber)?.int64Value ?? 0,
                totalTargetBytes: (s["totalTargetBytes"] as? NSNumber)?.int64Value ?? 0,
                speedBytesPerSec: (s["speedBytesPerSec"] as? NSNumber)?.int64Value ?? 0,
                statusText: (s["statusText"] as? String) ?? "",
                errorText: (errStr?.isEmpty == false) ? errStr : nil,
                remainingPinAttempts: (s["remainingPinAttempts"] as? NSNumber)?.intValue
            )
            self.curState = state
            self.emitState(gen)
        }
    }

    func close() {
        queue.async { [weak self] in
            self?.teardownLocked(emitNil: true)
        }
    }

    private func teardownLocked(emitNil: Bool) {
        sessionGen += 1
        usingFfiReceiver = false
        if ffiReceiverHandle > 0 {
            let h = ffiReceiverHandle
            ffiReceiverHandle = 0
            RustCoreFfi.shared.browserReceiveClose(handle: h)
        }
        usingRustReceiver = false
        if let stdin = rustStdin {
            try? stdin.write(contentsOf: Data("{\"cmd\":\"close\"}\n".utf8))
            try? stdin.close()
            rustStdin = nil
        }
        rustStdout?.readabilityHandler = nil
        try? rustStdout?.close()
        rustStdout = nil
        rustStdoutBuf.removeAll()
        if let proc = rustProc {
            rustProc = nil
            if proc.isRunning {
                proc.terminate()
            }
        }
        downloadBusy = false
        if let dl = activeRelayDownload {
            activeRelayDownload = nil
            try? dl.handle.close()
            try? FileManager.default.removeItem(at: dl.partUrl)
            dl.onComplete?(.failure(NSError(domain: "GlideDrop", code: -999, userInfo: [NSLocalizedDescriptionKey: "Cancelled"])))
        }
        wsPingTimer?.cancel()
        wsPingTimer = nil
        wsTask?.cancel(with: .normalClosure, reason: nil)
        wsTask = nil
        wsSession?.invalidateAndCancel()
        wsSession = nil
        macCleanupQrSharePngFiles()
        wsSession?.invalidateAndCancel()
        wsSession = nil
        lanActiveTask?.cancel()
        lanActiveTask = nil
        lanActiveSession?.invalidateAndCancel()
        lanActiveSession = nil
        macZeroData(&activeRawKey)
        activeTarget = nil
        pinRequired = false
        submittedPin = nil
        userSubmittedPinAttempt = false
        pendingNonce = nil
        lastAuthedNonce = nil
        unlockedEncKey = nil
        lanCookieToken = nil
        senderName = ""
        manifestFiles = []
        if emitNil {
            curState = nil
            DispatchQueue.main.async { [weak self] in
                self?.onStateChanged?(nil)
            }
        }
    }

    private func emitState(_ gen: Int) {
        guard gen == sessionGen else { return }
        let snap = curState
        DispatchQueue.main.async { [weak self] in
            self?.onStateChanged?(snap)
        }
    }

    private func startWanLocked(gen: Int) {
        guard case .wanRelay(let roomId, let relayWsUrl, _) = activeTarget else { return }
        guard let url = URL(string: "\(relayWsUrl)/ws/\(roomId)?role=receiver") else {
            curState?.phase = .error
            curState?.errorText = "Invalid relay WebSocket URL."
            emitState(gen)
            return
        }
        wsPingTimer?.cancel()
        wsTask?.cancel(with: .normalClosure, reason: nil)
        wsSession?.invalidateAndCancel()

        curState = MacQrReceiveState(
            active: true,
            phase: .connecting,
            mode: "wan",
            statusText: "Connecting to Cloudflare E2EE relay…"
        )
        emitState(gen)

        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = 30
        let session = URLSession(configuration: cfg, delegate: MacNoRedirectUrlSessionDelegate(), delegateQueue: nil)
        let task = session.webSocketTask(with: url)
        task.maximumMessageSize = 4 * 1024 * 1024
        self.wsSession = session
        self.wsTask = task
        task.resume()

        queue.asyncAfter(deadline: .now() + 0.35) { [weak self] in
            guard let self = self, self.sessionGen == gen, self.manifestFiles.isEmpty, self.pendingNonce == nil else { return }
            self.wsTask?.send(.string("{\"type\":\"hello\"}")) { _ in }
        }

        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 4.5, repeating: 4.5)
        var tick = 0
        timer.setEventHandler { [weak self] in
            guard let self = self, self.sessionGen == gen, let t = self.wsTask else { return }
            tick += 1
            if tick % 4 == 0 {
                t.send(.string("{\"type\":\"ping\"}")) { _ in }
            }
            if self.manifestFiles.isEmpty && self.pendingNonce == nil {
                t.send(.string("{\"type\":\"hello\"}")) { _ in }
            }
        }
        timer.resume()
        self.wsPingTimer = timer
        receiveNextWanMessage(gen: gen, roomId: roomId, task: task)
    }

    private func receiveNextWanMessage(gen: Int, roomId: String, task: URLSessionWebSocketTask) {
        task.receive { [weak self] result in
            guard let self = self else { return }
            self.queue.async {
                guard self.sessionGen == gen else { return }
                switch result {
                case .failure(let err):
                    if let dl = self.activeRelayDownload {
                        self.activeRelayDownload = nil
                        try? dl.handle.close()
                        try? FileManager.default.removeItem(at: dl.partUrl)
                        dl.onComplete?(.failure(err))
                    }
                    if self.curState?.phase != .completed && self.curState?.phase != .error {
                        self.curState?.phase = .error
                        self.curState?.statusText = "Disconnected"
                        self.curState?.errorText = "Share link closed (\(err.localizedDescription))."
                        self.emitState(gen)
                    }
                case .success(let msg):
                    switch msg {
                    case .string(let text):
                        self.handleWanTextLocked(gen: gen, roomId: roomId, task: task, raw: text)
                    case .data(let data):
                        self.handleWanBinaryLocked(gen: gen, task: task, frame: data)
                    @unknown default:
                        break
                    }
                    if self.sessionGen == gen {
                        self.receiveNextWanMessage(gen: gen, roomId: roomId, task: task)
                    }
                }
            }
        }
    }

    private func handleWanTextLocked(gen: Int, roomId: String, task: URLSessionWebSocketTask, raw: String) {
        guard let data = raw.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let type = obj["type"] as? String else {
            return
        }
        switch type {
        case "pong":
            return
        case "room_state":
            let online = (obj["senderOnline"] as? Bool) ?? false
            if online && manifestFiles.isEmpty {
                curState?.statusText = "Sender online · Verifying E2EE handshake…"
                emitState(gen)
                task.send(.string("{\"type\":\"hello\"}")) { _ in }
            } else if !online && manifestFiles.isEmpty {
                curState?.statusText = "Waiting for sender device to come online…"
                emitState(gen)
            }
        case "peer_joined":
            if manifestFiles.isEmpty {
                task.send(.string("{\"type\":\"hello\"}")) { _ in }
            }
        case "peer_left":
            if (obj["role"] as? String) == "sender" {
                if let dl = activeRelayDownload {
                    activeRelayDownload = nil
                    try? dl.handle.close()
                    try? FileManager.default.removeItem(at: dl.partUrl)
                    dl.onComplete?(.failure(NSError(domain: "GlideDrop", code: -2, userInfo: [NSLocalizedDescriptionKey: "Sender closed the share link."])))
                }
                if curState?.phase != .completed {
                    curState?.phase = .error
                    curState?.statusText = "Sender offline"
                    curState?.errorText = "Sender closed the share link."
                    emitState(gen)
                }
            }
        case "challenge":
            guard manifestFiles.isEmpty,
                  let nonce = obj["nonce"] as? String, !nonce.isEmpty, nonce.count <= 128 else {
                return
            }
            let sameNonceInFlight = (nonce == lastAuthedNonce && !userSubmittedPinAttempt)
            pendingNonce = nonce
            if pinRequired && submittedPin == nil {
                curState?.phase = .pinRequired
                curState?.statusText = "PIN required to unlock shared files"
                emitState(gen)
            } else if !sameNonceInFlight {
                lastAuthedNonce = nonce
                sendWanAuthProofLocked(gen: gen, roomId: roomId, nonce: nonce, pin: submittedPin ?? "", task: task)
            }
        case "auth_failed":
            guard manifestFiles.isEmpty else { return }
            if let nextNonce = obj["nonce"] as? String, !nextNonce.isEmpty {
                pendingNonce = nextNonce
            }
            lastAuthedNonce = nil
            pinRequired = true
            let wasUser = userSubmittedPinAttempt
            submittedPin = nil
            userSubmittedPinAttempt = false
            let rem = (obj["remaining"] as? NSNumber)?.intValue
            curState?.phase = .pinRequired
            curState?.statusText = "PIN required to unlock shared files"
            curState?.remainingPinAttempts = rem
            if wasUser {
                curState?.errorText = rem != nil ? "Incorrect PIN (\(rem!) attempt(s) remaining)." : "Incorrect PIN."
            }
            emitState(gen)
        case "auth_locked":
            macZeroData(&activeRawKey)
            task.cancel(with: .normalClosure, reason: nil)
            curState?.phase = .error
            curState?.statusText = "Link locked"
            curState?.errorText = "Too many incorrect PIN attempts. Ask the sender for a new link."
            curState?.remainingPinAttempts = 0
            emitState(gen)
        case "manifest_enc":
            guard manifestFiles.isEmpty,
                  let ivStr = obj["iv"] as? String,
                  let dataStr = obj["data"] as? String,
                  let encKey = unlockedEncKey,
                  let ivData = macB64UrlDecode(ivStr), ivData.count == 12,
                  let cipherAndTag = macB64UrlDecode(dataStr), cipherAndTag.count >= 16 else {
                return
            }
            let cipher = cipherAndTag.prefix(cipherAndTag.count - 16)
            let tag = cipherAndTag.suffix(16)
            let aad = Data("manifest:\(roomId)".utf8)
            guard let gcmNonce = try? AES.GCM.Nonce(data: ivData),
                  let box = try? AES.GCM.SealedBox(nonce: gcmNonce, ciphertext: cipher, tag: tag),
                  let plain = try? AES.GCM.open(box, using: encKey, authenticating: aad),
                  let parsed = parseManifestData(plain) else {
                curState?.phase = .error
                curState?.statusText = "Decryption failed"
                curState?.errorText = "Manifest authentication failed. Verify you scanned the latest QR code."
                emitState(gen)
                return
            }
            macZeroData(&activeRawKey)
            self.senderName = parsed.senderName
            self.manifestFiles = parsed.files
            let total = parsed.files.reduce(Int64(0)) { $0 + $1.sizeBytes }
            curState?.phase = .ready
            curState?.senderName = parsed.senderName
            curState?.files = parsed.files
            curState?.totalTargetBytes = total
            curState?.statusText = "\(parsed.files.count) file(s) ready from \(parsed.senderName)"
            curState?.errorText = nil
            curState?.remainingPinAttempts = nil
            emitState(gen)
        default:
            break
        }
    }

    private func sendWanAuthProofLocked(gen: Int, roomId: String, nonce: String, pin: String, task: URLSessionWebSocketTask) {
        guard !activeRawKey.isEmpty else {
            curState?.phase = .error
            curState?.errorText = "Encryption key was cleared. Re-scan the QR code."
            emitState(gen)
            return
        }
        guard let derived = macDeriveShareKeys(rawKey: activeRawKey, pin: pin) else {
            curState?.phase = .error
            curState?.errorText = "Unable to derive encryption keys securely."
            emitState(gen)
            return
        }
        unlockedEncKey = derived.encKey
        let sig = Data(HMAC<SHA256>.authenticationCode(for: Data("rx-proof|\(roomId)|\(nonce)".utf8), using: derived.authKey))
        let proof = macB64UrlEncode(sig)
        if let payload = try? JSONSerialization.data(withJSONObject: ["type": "auth", "nonce": nonce, "proof": proof]),
           let text = String(data: payload, encoding: .utf8) {
            task.send(.string(text)) { _ in }
        }
    }

    private func handleWanBinaryLocked(gen: Int, task: URLSessionWebSocketTask, frame: Data) {
        guard let dl = activeRelayDownload, frame.count >= 36 else { return }
        let fileIdx = frame.subdata(in: 0..<4).withUnsafeBytes { Int(Int32(bigEndian: $0.load(as: Int32.self))) }
        let chunkIdx = frame.subdata(in: 4..<8).withUnsafeBytes { Int(Int32(bigEndian: $0.load(as: Int32.self))) }
        guard fileIdx == dl.file.index,
              chunkIdx >= dl.nextExpectedChunk,
              chunkIdx < dl.file.chunkCount,
              dl.outOfOrder[chunkIdx] == nil else {
            return
        }
        if dl.outOfOrder.count >= Self.pullWindow * 2 {
            activeRelayDownload = nil
            try? dl.handle.close()
            try? FileManager.default.removeItem(at: dl.partUrl)
            dl.onComplete?(.failure(NSError(domain: "GlideDrop", code: -3, userInfo: [NSLocalizedDescriptionKey: "Chunk window overflow"])))
            return
        }
        let ivData = frame.subdata(in: 8..<20)
        let cipherAndTag = frame.subdata(in: 20..<frame.count)
        let cipher = cipherAndTag.prefix(cipherAndTag.count - 16)
        let tag = cipherAndTag.suffix(16)

        var aad = Data(capacity: 20)
        aad.append(dl.roomPrefix8.prefix(8))
        var beFile = UInt32(fileIdx).bigEndian
        var beChunk = UInt32(chunkIdx).bigEndian
        var beCount = UInt32(dl.file.chunkCount).bigEndian
        withUnsafeBytes(of: &beFile) { aad.append(contentsOf: $0) }
        withUnsafeBytes(of: &beChunk) { aad.append(contentsOf: $0) }
        withUnsafeBytes(of: &beCount) { aad.append(contentsOf: $0) }

        guard let gcmNonce = try? AES.GCM.Nonce(data: ivData),
              let box = try? AES.GCM.SealedBox(nonce: gcmNonce, ciphertext: cipher, tag: tag),
              let plain = try? AES.GCM.open(box, using: dl.encKey, authenticating: aad) else {
            activeRelayDownload = nil
            try? dl.handle.close()
            try? FileManager.default.removeItem(at: dl.partUrl)
            dl.onComplete?(.failure(NSError(domain: "GlideDrop", code: -4, userInfo: [NSLocalizedDescriptionKey: "AES-256-GCM chunk verification failed"])))
            return
        }

        let expectedLen: Int = (chunkIdx == dl.file.chunkCount - 1)
            ? Int(dl.file.sizeBytes - Int64(chunkIdx) * Int64(dl.file.chunkSize))
            : dl.file.chunkSize
        if plain.count != expectedLen {
            activeRelayDownload = nil
            try? dl.handle.close()
            try? FileManager.default.removeItem(at: dl.partUrl)
            dl.onComplete?(.failure(NSError(domain: "GlideDrop", code: -5, userInfo: [NSLocalizedDescriptionKey: "Chunk size mismatch"])))
            return
        }

        dl.receivedBytes += Int64(plain.count)
        dl.outOfOrder[chunkIdx] = plain
        do {
            while let ready = dl.outOfOrder.removeValue(forKey: dl.nextExpectedChunk) {
                try dl.handle.write(contentsOf: ready)
                dl.writtenBytes += Int64(ready.count)
                dl.nextExpectedChunk += 1
            }
        } catch {
            activeRelayDownload = nil
            try? dl.handle.close()
            try? FileManager.default.removeItem(at: dl.partUrl)
            dl.onComplete?(.failure(error))
            return
        }

        let inFlight = dl.nextPullChunk - dl.nextExpectedChunk
        if inFlight < Self.pullWindow && dl.nextPullChunk < dl.file.chunkCount {
            let want = min(Self.pullWindow - inFlight, dl.file.chunkCount - dl.nextPullChunk)
            if want > 0 {
                let pullStart = dl.nextPullChunk
                dl.nextPullChunk += want
                task.send(.string("{\"type\":\"pull\",\"fileIndex\":\(dl.file.index),\"startChunk\":\(pullStart),\"count\":\(want)}")) { _ in }
            }
        }

        let now = Date.timeIntervalSinceReferenceDate
        if now - dl.lastEmitAt >= 0.12 || dl.nextExpectedChunk >= dl.file.chunkCount {
            dl.lastEmitAt = now
            let progressInFile = min(dl.file.sizeBytes, max(dl.writtenBytes, dl.receivedBytes))
            let cumulative = dl.batchAlreadyDone + progressInFile
            let elapsed = max(0.05, now - dl.startedAt)
            curState?.phase = .downloading
            curState?.activeFileIndex = dl.file.index
            curState?.bytesReceived = min(max(dl.batchTotalBytes, cumulative), cumulative)
            curState?.totalTargetBytes = dl.batchTotalBytes
            curState?.speedBytesPerSec = Int64(Double(cumulative) / elapsed)
            curState?.statusText = "Decrypting \(dl.file.name)…"
            emitState(gen)
        }

        if dl.nextExpectedChunk >= dl.file.chunkCount {
            activeRelayDownload = nil
            try? dl.handle.close()
            guard dl.writtenBytes == dl.file.sizeBytes else {
                try? FileManager.default.removeItem(at: dl.partUrl)
                dl.onComplete?(.failure(NSError(domain: "GlideDrop", code: -6, userInfo: [NSLocalizedDescriptionKey: "Downloaded size mismatch"])))
                return
            }
            task.send(.string("{\"type\":\"file_done\",\"fileIndex\":\(dl.file.index)}")) { _ in }
            do {
                let finalUrl = try finalizePartFileToDownloads(partUrl: dl.partUrl, fileName: dl.file.name)
                dl.onComplete?(.success(finalUrl))
            } catch {
                try? FileManager.default.removeItem(at: dl.partUrl)
                dl.onComplete?(.failure(error))
            }
        }
    }

    private func makeScopedLanSession(host: String, port: Int, delegate: MacScopedLanUrlSessionDelegate) -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.timeoutIntervalForRequest = 30
        return URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
    }

    private func formatUrlHost(_ host: String) -> String {
        if host.contains(":") && !host.hasPrefix("[") {
            return "[\(host)]"
        }
        return host
    }

    private func fetchLanNonceAndAuth(gen: Int) {
        guard case .lanHttps(let roomId, let host, let port, let certFingerprint) = activeTarget else { return }
        guard let url = URL(string: "https://\(formatUrlHost(host)):\(port)/s/\(roomId)") else {
            curState?.phase = .error
            curState?.errorText = "Invalid Same Wi-Fi share URL."
            emitState(gen)
            return
        }
        lanActiveTask?.cancel()
        lanActiveSession?.invalidateAndCancel()
        let delegate = MacScopedLanUrlSessionDelegate(host: host, port: port, expectedFingerprint: certFingerprint)
        let session = makeScopedLanSession(host: host, port: port, delegate: delegate)
        self.lanActiveSession = session
        var respStatus = 0
        var hdrNonce: String? = nil
        var body = Data()
        delegate.onResponse = { http in
            respStatus = http.statusCode
            for (k, v) in http.allHeaderFields {
                if String(describing: k).lowercased() == "x-glidedrop-nonce" {
                    hdrNonce = String(describing: v).trimmingCharacters(in: .whitespacesAndNewlines)
                }
            }
        }
        delegate.onData = { chunk in
            if body.count < 131_072 {
                body.append(chunk)
            }
        }
        delegate.onComplete = { [weak self, weak session] err in
            session?.finishTasksAndInvalidate()
            guard let self = self else { return }
            self.queue.async {
                if let s = session, self.lanActiveSession === s {
                    self.lanActiveSession = nil
                    self.lanActiveTask = nil
                }
                guard self.sessionGen == gen else { return }
                if let err = err {
                    self.curState?.phase = .error
                    self.curState?.statusText = "Same Wi-Fi link unreachable"
                    self.curState?.errorText = "Ensure both devices are on the same Wi-Fi network (\(err.localizedDescription))."
                    self.emitState(gen)
                    return
                }
                guard respStatus == 200 else {
                    self.curState?.phase = .error
                    self.curState?.errorText = "Same Wi-Fi share link returned HTTP \(respStatus)."
                    self.emitState(gen)
                    return
                }
                var resolvedNonce = hdrNonce
                if resolvedNonce == nil || resolvedNonce!.isEmpty {
                    let html = String(data: body, encoding: .utf8) ?? ""
                    if let rx = try? NSRegularExpression(pattern: "\\b(?:let\\s+)?(?:activeNonce|nonce)\\s*=\\s*'([0-9a-fA-F]{16,64})'"),
                       let match = rx.firstMatch(in: html, range: NSRange(html.startIndex..., in: html)),
                       let range = Range(match.range(at: 1), in: html) {
                        resolvedNonce = String(html[range])
                    }
                }
                guard let nonce = resolvedNonce, !nonce.isEmpty else {
                    self.curState?.phase = .error
                    self.curState?.errorText = "Could not verify challenge nonce from Same Wi-Fi link."
                    self.emitState(gen)
                    return
                }
                self.pendingNonce = nonce
                if self.pinRequired && self.submittedPin == nil {
                    self.curState?.phase = .pinRequired
                    self.curState?.statusText = "PIN required to unlock shared files"
                    self.emitState(gen)
                } else {
                    self.authenticateLanLocked(gen: gen, pin: self.submittedPin ?? "", userTriggered: false)
                }
            }
        }
        let task = session.dataTask(with: url)
        self.lanActiveTask = task
        task.resume()
    }

    private func authenticateLanLocked(gen: Int, pin: String, userTriggered: Bool) {
        guard case .lanHttps(let roomId, let host, let port, let certFingerprint) = activeTarget else { return }
        guard let nonce = pendingNonce else {
            fetchLanNonceAndAuth(gen: gen)
            return
        }
        guard !activeRawKey.isEmpty else {
            curState?.phase = .error
            curState?.errorText = "Encryption key was cleared. Re-scan the QR code."
            emitState(gen)
            return
        }
        guard let url = URL(string: "https://\(formatUrlHost(host)):\(port)/a/\(roomId)") else { return }
        guard let derived = macDeriveShareKeys(rawKey: activeRawKey, pin: pin) else {
            curState?.phase = .error
            curState?.errorText = "Unable to derive encryption keys securely."
            emitState(gen)
            return
        }
        let sig = Data(HMAC<SHA256>.authenticationCode(for: Data("lan|\(roomId)|\(nonce)".utf8), using: derived.authKey))
        let proof = macB64UrlEncode(sig)
        guard let reqBody = try? JSONSerialization.data(withJSONObject: ["nonce": nonce, "proof": proof]) else { return }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = reqBody

        lanActiveTask?.cancel()
        lanActiveSession?.invalidateAndCancel()
        let delegate = MacScopedLanUrlSessionDelegate(host: host, port: port, expectedFingerprint: certFingerprint)
        let session = makeScopedLanSession(host: host, port: port, delegate: delegate)
        self.lanActiveSession = session
        var respStatus = 0
        var setCookieHeader = ""
        var body = Data()
        delegate.onResponse = { http in
            respStatus = http.statusCode
            for (k, v) in http.allHeaderFields {
                if String(describing: k).lowercased() == "set-cookie" {
                    setCookieHeader = String(describing: v)
                }
            }
        }
        delegate.onData = { chunk in
            if body.count < 524_288 { body.append(chunk) }
        }
        delegate.onComplete = { [weak self, weak session] err in
            session?.finishTasksAndInvalidate()
            guard let self = self else { return }
            self.queue.async {
                if let s = session, self.lanActiveSession === s {
                    self.lanActiveSession = nil
                    self.lanActiveTask = nil
                }
                guard self.sessionGen == gen else { return }
                if let err = err {
                    self.curState?.phase = .error
                    self.curState?.errorText = err.localizedDescription
                    self.emitState(gen)
                    return
                }
                if respStatus == 200 {
                    guard let cookieTok = self.extractSessionCookie(from: setCookieHeader),
                          let parsed = self.parseManifestData(body) else {
                        self.curState?.phase = .error
                        self.curState?.errorText = "Invalid manifest response from Same Wi-Fi sender."
                        self.emitState(gen)
                        return
                    }
                    macZeroData(&self.activeRawKey)
                    self.lanCookieToken = cookieTok
                    self.senderName = parsed.senderName
                    self.manifestFiles = parsed.files
                    let total = parsed.files.reduce(Int64(0)) { $0 + $1.sizeBytes }
                    self.curState?.phase = .ready
                    self.curState?.senderName = parsed.senderName
                    self.curState?.files = parsed.files
                    self.curState?.totalTargetBytes = total
                    self.curState?.statusText = "\(parsed.files.count) file(s) ready from \(parsed.senderName)"
                    self.curState?.errorText = nil
                    self.curState?.remainingPinAttempts = nil
                    self.emitState(gen)
                } else if respStatus == 403 {
                    let obj = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any]
                    let nextNonce = obj?["nonce"] as? String
                    let rem = (obj?["remaining"] as? NSNumber)?.intValue
                    self.pendingNonce = (nextNonce?.isEmpty == false) ? nextNonce : nil
                    self.pinRequired = true
                    self.submittedPin = nil
                    self.userSubmittedPinAttempt = false
                    self.curState?.phase = .pinRequired
                    self.curState?.statusText = "PIN required to unlock shared files"
                    self.curState?.remainingPinAttempts = rem
                    if userTriggered {
                        self.curState?.errorText = rem != nil ? "Incorrect PIN (\(rem!) attempt(s) remaining)." : "Incorrect PIN."
                    }
                    self.emitState(gen)
                } else if respStatus == 429 {
                    macZeroData(&self.activeRawKey)
                    self.curState?.phase = .error
                    self.curState?.statusText = "Link locked"
                    self.curState?.errorText = "Too many incorrect PIN attempts. Ask the sender for a new link."
                    self.curState?.remainingPinAttempts = 0
                    self.emitState(gen)
                } else {
                    macZeroData(&self.activeRawKey)
                    self.curState?.phase = .error
                    self.curState?.errorText = "QR key verification failed (HTTP \(respStatus))."
                    self.emitState(gen)
                }
            }
        }
        let task = session.dataTask(with: req)
        self.lanActiveTask = task
        task.resume()
    }

    private func extractSessionCookie(from setCookie: String) -> String? {
        let prefix = "\(MAC_LAN_COOKIE_NAME)="
        for part in setCookie.split(separator: ";") {
            let trimmed = part.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix(prefix) {
                let tok = String(trimmed.dropFirst(prefix.count))
                if (16...128).contains(tok.count) && tok.unicodeScalars.allSatisfy({
                    ($0.value >= 48 && $0.value <= 57) ||
                    ($0.value >= 65 && $0.value <= 90) ||
                    ($0.value >= 97 && $0.value <= 122) ||
                    $0 == "-" || $0 == "_"
                }) {
                    return tok
                }
                return nil
            }
        }
        return nil
    }

    func parseManifestData(_ data: Data) -> (senderName: String, files: [MacRemoteShareFile])? {
        guard let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let filesArr = obj["files"] as? [[String: Any]],
              filesArr.count <= Self.maxManifestFiles else {
            return nil
        }
        let rawSender = (obj["senderName"] as? String) ?? "GlideDrop Device"
        let cleanSender = macSafeShareFileName(rawSender)
        var files: [MacRemoteShareFile] = []
        var seenIndices = Set<Int>()
        for (i, item) in filesArr.enumerated() {
            let idx = (item["index"] as? NSNumber)?.intValue ?? i
            let name = macSafeShareFileName((item["name"] as? String) ?? "download-\(idx).bin")
            guard let sizeNum = item["size"] as? NSNumber,
                  CFGetTypeID(sizeNum) != CFBooleanGetTypeID(),
                  !CFNumberIsFloatType(sizeNum),
                  let size = Int64(sizeNum.stringValue) else { return nil }
            if idx < 0 || size < 0 || !seenIndices.insert(idx).inserted { return nil }
            let chunkSize = max(1024, min(2 * 1024 * 1024, (item["chunkSize"] as? NSNumber)?.intValue ?? MAC_RELAY_CHUNK_BYTES))
            let chunkSize64 = Int64(chunkSize)
            let expectedChunks64 = size / chunkSize64 + (size % chunkSize64 == 0 ? 0 : 1)
            guard expectedChunks64 <= Int64(Int32.max) else { return nil }
            let expectedChunks = Int(expectedChunks64)
            let chunkCount = (item["chunkCount"] as? NSNumber)?.intValue ?? expectedChunks
            if chunkCount != expectedChunks { return nil }
            files.append(MacRemoteShareFile(index: idx, name: name, sizeBytes: size, chunkSize: chunkSize, chunkCount: chunkCount))
        }
        guard checkedMacShareTotalBytes(files) != nil else { return nil }
        return (cleanSender.isEmpty ? "GlideDrop Device" : cleanSender, files)
    }

    private func startBatchDownloadLocked(targets: [MacRemoteShareFile]) {
        guard !targets.isEmpty, !downloadBusy, activeTarget != nil else { return }
        guard let batchTotal = checkedMacShareTotalBytes(targets) else {
            curState?.phase = .error
            curState?.statusText = "Invalid share size"
            curState?.errorText = "The combined file size is too large."
            emitState(sessionGen)
            return
        }
        downloadBusy = true
        let gen = sessionGen
        downloadEpoch += 1
        let dlEpoch = downloadEpoch
        let startedAt = Date.timeIntervalSinceReferenceDate
        curState?.phase = .downloading
        curState?.activeFileIndex = targets[0].index
        curState?.bytesReceived = 0
        curState?.totalTargetBytes = batchTotal
        curState?.speedBytesPerSec = 0
        curState?.statusText = "Downloading \(targets[0].name)…"
        curState?.errorText = nil
        emitState(gen)

        downloadNextTargetLocked(
            gen: gen,
            dlEpoch: dlEpoch,
            targets: targets,
            cursor: 0,
            completedBytes: 0,
            batchTotal: batchTotal,
            startedAt: startedAt
        )
    }

    private func downloadNextTargetLocked(
        gen: Int,
        dlEpoch: Int,
        targets: [MacRemoteShareFile],
        cursor: Int,
        completedBytes: Int64,
        batchTotal: Int64,
        startedAt: TimeInterval
    ) {
        guard sessionGen == gen && downloadEpoch == dlEpoch else {
            return
        }
        if cursor >= targets.count {
            downloadBusy = false
            let elapsed = max(0.05, Date.timeIntervalSinceReferenceDate - startedAt)
            let avgSpeed = batchTotal > 0 ? Int64(Double(batchTotal) / elapsed) : 0
            let doneSet = curState?.downloadedIndices ?? []
            let allDone = !manifestFiles.isEmpty && manifestFiles.allSatisfy { doneSet.contains($0.index) }
            curState?.phase = allDone ? .completed : .ready
            curState?.activeFileIndex = nil
            curState?.bytesReceived = batchTotal
            curState?.totalTargetBytes = batchTotal
            curState?.speedBytesPerSec = avgSpeed
            curState?.statusText = allDone
                ? "Saved \(manifestFiles.count) file(s) to ~/Downloads"
                : "Saved \(targets.count) file(s) · Ready for remaining files"
            curState?.errorText = nil
            emitState(gen)
            return
        }

        let file = targets[cursor]
        let handleCompletion: (Result<URL, Error>) -> Void = { [weak self] res in
            self?.queue.async { [weak self] in
                guard let self = self, self.sessionGen == gen, self.downloadEpoch == dlEpoch else { return }
                switch res {
                case .success(let savedUrl):
                    let peer = self.senderName.isEmpty ? "QR Share" : self.senderName
                    appendReceivedLog(
                        kind: "FILE",
                        value: savedUrl.path,
                        sizeBytes: file.sizeBytes,
                        direction: "received",
                        peerName: peer
                    )
                    let cb = self.onFileSaved
                    DispatchQueue.main.async {
                        cb?(savedUrl)
                    }
                    let nextDone = completedBytes + file.sizeBytes
                    self.curState?.downloadedIndices.insert(file.index)
                    self.curState?.bytesReceived = nextDone
                    self.emitState(gen)
                    self.downloadNextTargetLocked(
                        gen: gen,
                        dlEpoch: dlEpoch,
                        targets: targets,
                        cursor: cursor + 1,
                        completedBytes: nextDone,
                        batchTotal: batchTotal,
                        startedAt: startedAt
                    )
                case .failure(let err):
                    self.downloadBusy = false
                    self.curState?.phase = self.manifestFiles.isEmpty ? .error : .ready
                    self.curState?.activeFileIndex = nil
                    self.curState?.speedBytesPerSec = 0
                    self.curState?.statusText = "Download interrupted"
                    self.curState?.errorText = "Download failed: \(err.localizedDescription)"
                    self.emitState(gen)
                }
            }
        }

        guard let target = activeTarget else {
            downloadBusy = false
            return
        }
        switch target {
        case .wanRelay(let roomId, _, _):
            startSingleWanDownloadLocked(
                gen: gen,
                roomId: roomId,
                file: file,
                batchAlreadyDone: completedBytes,
                batchTotal: batchTotal,
                startedAt: startedAt,
                completion: handleCompletion
            )
        case .lanHttps(let roomId, let host, let port, let certFingerprint):
            startSingleLanDownloadLocked(
                gen: gen,
                roomId: roomId,
                host: host,
                port: port,
                certFingerprint: certFingerprint,
                file: file,
                batchAlreadyDone: completedBytes,
                batchTotal: batchTotal,
                startedAt: startedAt,
                completion: handleCompletion
            )
        }
    }

    static func applyQuarantineXattr(fd: Int32) {
        let val = Array("0081;00000000;GlideDrop;".utf8)
        val.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return }
            _ = fsetxattr(fd, "com.apple.quarantine", base, raw.count, 0, 0)
        }
    }

    func createDownloadsPartFile(in directory: URL? = nil) throws -> (URL, FileHandle) {
        let downloads = directory
            ?? FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Downloads")
        try FileManager.default.createDirectory(at: downloads, withIntermediateDirectories: true)
        let partUrl = downloads.appendingPathComponent(".glidedrop-qr-\(UUID().uuidString).part")
        let fd = Darwin.open(partUrl.path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0o600)
        guard fd >= 0 else {
            throw NSError(
                domain: NSPOSIXErrorDomain,
                code: Int(errno),
                userInfo: [NSLocalizedDescriptionKey: "Failed to create secure temporary download file."]
            )
        }
        _ = fchmod(fd, 0o600)
        Self.applyQuarantineXattr(fd: fd)
        let handle = FileHandle(fileDescriptor: fd, closeOnDealloc: true)
        return (partUrl, handle)
    }

    private func finalizePartFileToDownloads(partUrl: URL, fileName: String) throws -> URL {
        let downloads = partUrl.deletingLastPathComponent()
        let safe = macSafeShareFileName(fileName)
        let ext = (safe as NSString).pathExtension
        let stem = ext.isEmpty ? safe : (safe as NSString).deletingPathExtension
        var candidate = downloads.appendingPathComponent(safe)
        var attempt = 1
        while FileManager.default.fileExists(atPath: candidate.path) && attempt < 10_000 {
            let nextName = ext.isEmpty ? "\(stem) (\(attempt))" : "\(stem) (\(attempt)).\(ext)"
            candidate = downloads.appendingPathComponent(nextName)
            attempt += 1
        }
        try FileManager.default.moveItem(at: partUrl, to: candidate)
        return candidate
    }

    private func hexPrefix8(_ roomId: String) -> Data {
        var out = Data(capacity: 8)
        var idx = roomId.startIndex
        for _ in 0..<8 {
            let next = roomId.index(idx, offsetBy: 2)
            let byte = UInt8(roomId[idx..<next], radix: 16) ?? 0
            out.append(byte)
            idx = next
        }
        return out
    }

    private func startSingleWanDownloadLocked(
        gen: Int,
        roomId: String,
        file: MacRemoteShareFile,
        batchAlreadyDone: Int64,
        batchTotal: Int64,
        startedAt: TimeInterval,
        completion: @escaping (Result<URL, Error>) -> Void
    ) {
        guard let task = wsTask, let encKey = unlockedEncKey else {
            completion(.failure(NSError(domain: "GlideDrop", code: -10, userInfo: [NSLocalizedDescriptionKey: "Relay disconnected"])))
            return
        }
        do {
            let (partUrl, handle) = try createDownloadsPartFile()
            if file.sizeBytes == 0 {
                try? handle.close()
                task.send(.string("{\"type\":\"file_done\",\"fileIndex\":\(file.index)}")) { _ in }
                let dest = try finalizePartFileToDownloads(partUrl: partUrl, fileName: file.name)
                completion(.success(dest))
                return
            }
            let dl = ActiveRelayDownload(
                file: file,
                roomPrefix8: hexPrefix8(roomId),
                encKey: encKey,
                partUrl: partUrl,
                handle: handle,
                batchAlreadyDone: batchAlreadyDone,
                batchTotalBytes: batchTotal,
                startedAt: startedAt
            )
            let initialPull = min(Self.pullWindow, file.chunkCount)
            dl.nextPullChunk = initialPull
            dl.onComplete = completion
            self.activeRelayDownload = dl
            task.send(.string("{\"type\":\"pull\",\"fileIndex\":\(file.index),\"startChunk\":0,\"count\":\(initialPull)}")) { _ in }
        } catch {
            completion(.failure(error))
        }
    }

    private func startSingleLanDownloadLocked(
        gen: Int,
        roomId: String,
        host: String,
        port: Int,
        certFingerprint: String,
        file: MacRemoteShareFile,
        batchAlreadyDone: Int64,
        batchTotal: Int64,
        startedAt: TimeInterval,
        completion: @escaping (Result<URL, Error>) -> Void
    ) {
        guard let cookie = lanCookieToken,
              let url = URL(string: "https://\(formatUrlHost(host)):\(port)/d/\(roomId)/\(file.index)") else {
            completion(.failure(NSError(domain: "GlideDrop", code: -11, userInfo: [NSLocalizedDescriptionKey: "Same Wi-Fi session unauthenticated"])))
            return
        }
        let partUrl: URL
        let handle: FileHandle
        do {
            (partUrl, handle) = try createDownloadsPartFile()
        } catch {
            completion(.failure(error))
            return
        }

        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("\(MAC_LAN_COOKIE_NAME)=\(cookie)", forHTTPHeaderField: "Cookie")

        let delegate = MacScopedLanUrlSessionDelegate(host: host, port: port, expectedFingerprint: certFingerprint)
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpShouldSetCookies = false
        cfg.timeoutIntervalForRequest = 60
        let session = URLSession(configuration: cfg, delegate: delegate, delegateQueue: nil)
        self.lanActiveSession = session

        var respStatus = 0
        var expectedLen: Int64 = file.sizeBytes
        var received: Int64 = 0
        var lastEmitAt: TimeInterval = 0
        var writeErr: Error? = nil

        delegate.onResponse = { http in
            respStatus = http.statusCode
            if http.expectedContentLength >= 0 {
                expectedLen = http.expectedContentLength
            }
            if expectedLen != file.sizeBytes {
                writeErr = NSError(
                    domain: "GlideDrop",
                    code: -12,
                    userInfo: [NSLocalizedDescriptionKey: "Same Wi-Fi download size mismatch (\(expectedLen) vs \(file.sizeBytes) bytes)"]
                )
            }
        }
        delegate.onData = { [weak self] chunk in
            guard writeErr == nil else { return }
            do {
                try handle.write(contentsOf: chunk)
                received += Int64(chunk.count)
                let now = Date.timeIntervalSinceReferenceDate
                if now - lastEmitAt >= 0.12 || received >= expectedLen {
                    lastEmitAt = now
                    let cumulative = batchAlreadyDone + received
                    let elapsed = max(0.05, now - startedAt)
                    let speed = Int64(Double(cumulative) / elapsed)
                    self?.queue.async {
                        guard let self = self, self.sessionGen == gen else { return }
                        self.curState?.phase = .downloading
                        self.curState?.activeFileIndex = file.index
                        self.curState?.bytesReceived = min(max(batchTotal, cumulative), cumulative)
                        self.curState?.totalTargetBytes = batchTotal
                        self.curState?.speedBytesPerSec = speed
                        self.curState?.statusText = "Downloading \(file.name) over TLS 1.3…"
                        self.emitState(gen)
                    }
                }
            } catch {
                writeErr = error
            }
        }
        delegate.onComplete = { [weak self, weak session] err in
            session?.finishTasksAndInvalidate()
            try? handle.close()
            guard let self = self else {
                try? FileManager.default.removeItem(at: partUrl)
                return
            }
            self.queue.async {
                if let s = session, self.lanActiveSession === s {
                    self.lanActiveSession = nil
                    self.lanActiveTask = nil
                }
                if let failure = writeErr ?? err {
                    try? FileManager.default.removeItem(at: partUrl)
                    completion(.failure(failure))
                    return
                }
                guard respStatus == 200, received == expectedLen else {
                    try? FileManager.default.removeItem(at: partUrl)
                    completion(.failure(NSError(domain: "GlideDrop", code: respStatus, userInfo: [NSLocalizedDescriptionKey: "Same Wi-Fi download failed (HTTP \(respStatus))"])))
                    return
                }
                do {
                    let finalUrl = try self.finalizePartFileToDownloads(partUrl: partUrl, fileName: file.name)
                    completion(.success(finalUrl))
                } catch {
                    try? FileManager.default.removeItem(at: partUrl)
                    completion(.failure(error))
                }
            }
        }
        let task = session.dataTask(with: req)
        self.lanActiveTask = task
        task.resume()
    }
}

private final class MacQrReceiveSheetUiState: ObservableObject {
    @Published var pinDraft: String = ""
    @Published var showPin: Bool = false
}

struct MacInAppQrReceiveSheet: View {
    let p: MacThemePalette
    let state: MacQrReceiveState
    let onConfirmCustomRelay: () -> Void
    let onSubmitPin: (String) -> Void
    let onDownloadFile: (Int) -> Void
    let onDownloadAll: () -> Void
    let onCancelDownload: () -> Void
    let onOpenDownloads: () -> Void
    let onClose: () -> Void

    @StateObject private var uiState = MacQrReceiveSheetUiState()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                HStack(alignment: .top, spacing: 10) {
                    ZStack {
                        Circle()
                            .fill(p.indigoSubtle)
                            .frame(width: 38, height: 38)
                        Image(systemName: "arrow.down.doc.fill")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundColor(p.indigoText)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Encrypted QR Receive")
                            .font(.system(size: 16, weight: .bold))
                            .foregroundColor(p.textPrimary)
                        Text(!state.senderName.isEmpty
                             ? "From \(state.senderName) · Saves to ~/Downloads"
                             : "In-app E2EE download · Saves to ~/Downloads")
                            .font(.system(size: 12))
                            .foregroundColor(p.textSecondary)
                    }
                    Spacer()
                    Button(action: onClose) {
                        Image(systemName: "xmark")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundColor(p.textSecondary)
                            .frame(width: 28, height: 28)
                            .background(Circle().fill(p.bgSubtle))
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .accessibilityLabel("Close encrypted QR receive")
                }

                HStack(spacing: 6) {
                    Text(state.mode == "lan" ? "Same Wi-Fi · TLS 1.3" : "Cloudflare E2EE")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(p.indigoText)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(Capsule().fill(p.indigoSubtle))

                    let (phaseLabel, fg, bg): (String, Color, Color) = {
                        switch state.phase {
                        case .confirmCustomRelay:
                            return ("Verify Relay", p.amberText, p.amberSubtle)
                        case .connecting:
                            return ("Connecting", p.indigoText, p.indigoSubtle)
                        case .pinRequired, .verifyingPin:
                            return ("PIN Protected", p.amberText, p.amberSubtle)
                        case .ready:
                            return ("Key Verified", p.emeraldText, p.emeraldSubtle)
                        case .downloading:
                            return ("Downloading", p.indigoText, p.indigoSubtle)
                        case .completed:
                            return ("Completed", p.emeraldText, p.emeraldSubtle)
                        case .error:
                            return ("Error", p.dangerText, p.dangerSubtle)
                        case .idle:
                            return ("Idle", p.textSecondary, p.bgSubtle)
                        }
                    }()
                    Text(phaseLabel)
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(fg)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .background(Capsule().fill(bg))
                    Spacer()
                }

                if let err = state.errorText, !err.isEmpty {
                    Text(err)
                        .font(.system(size: 12, weight: .medium))
                        .foregroundColor(p.dangerText)
                        .padding(10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(p.dangerSubtle))
                }

                switch state.phase {
                case .confirmCustomRelay:
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Custom Relay Server")
                            .font(.system(size: 13, weight: .bold))
                            .foregroundColor(p.textPrimary)
                        Text("This QR link uses relay server \(state.customRelayHost). Decryption keys stay on your Mac, not on the relay.")
                            .font(.system(size: 12))
                            .foregroundColor(p.textSecondary)
                        HStack(spacing: 8) {
                            Button("Cancel", action: onClose)
                                .buttonStyle(.bordered)
                                .frame(maxWidth: .infinity)
                            Button("Connect", action: onConfirmCustomRelay)
                                .buttonStyle(.borderedProminent)
                                .tint(p.indigo)
                                .frame(maxWidth: .infinity)
                        }
                    }
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(p.bgSubtle))

                case .connecting:
                    VStack(alignment: .leading, spacing: 8) {
                        Text(state.statusText.isEmpty ? "Verifying E2EE handshake…" : state.statusText)
                            .font(.system(size: 12.5))
                            .foregroundColor(p.textPrimary)
                        ProgressView()
                            .progressViewStyle(.linear)
                    }
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(p.bgSubtle))

                case .pinRequired, .verifyingPin:
                    let verifying = (state.phase == .verifyingPin)
                    VStack(alignment: .leading, spacing: 8) {
                        Text("PIN Required")
                            .font(.system(size: 13, weight: .bold))
                            .foregroundColor(p.textPrimary)
                        Text(state.remainingPinAttempts != nil
                             ? "Enter the sender's PIN (\(state.remainingPinAttempts!) attempt(s) remaining)."
                             : "Enter the PIN shared by the sender to unlock these files.")
                            .font(.system(size: 12))
                            .foregroundColor(p.textSecondary)
                        HStack(spacing: 6) {
                            Group {
                                if uiState.showPin {
                                    TextField("Enter PIN", text: Binding(
                                        get: { uiState.pinDraft },
                                        set: { uiState.pinDraft = $0.count > 32 ? String($0.prefix(32)) : $0 }
                                    ))
                                    .accessibilityLabel("PIN")
                                } else {
                                    SecureField("Enter PIN", text: Binding(
                                        get: { uiState.pinDraft },
                                        set: { uiState.pinDraft = $0.count > 32 ? String($0.prefix(32)) : $0 }
                                    ))
                                    .accessibilityLabel("PIN")
                                }
                            }
                            .textFieldStyle(.roundedBorder)
                            .disabled(verifying)
                            .onSubmit {
                                let clean = uiState.pinDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                                if !verifying && !clean.isEmpty {
                                    onSubmitPin(clean)
                                }
                            }

                            Button(action: { uiState.showPin.toggle() }) {
                                Image(systemName: uiState.showPin ? "eye.slash" : "eye")
                                    .font(.system(size: 13))
                                    .foregroundColor(p.textSecondary)
                                    .frame(width: 28, height: 28)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(uiState.showPin ? "Hide PIN" : "Show PIN")
                        }
                        if verifying {
                            ProgressView().progressViewStyle(.linear)
                        }
                        HStack(spacing: 8) {
                            Button("Cancel", action: onClose)
                                .buttonStyle(.bordered)
                                .frame(maxWidth: .infinity)
                            Button(verifying ? "Unlocking…" : "Unlock Files") {
                                onSubmitPin(uiState.pinDraft.trimmingCharacters(in: .whitespacesAndNewlines))
                            }
                            .buttonStyle(.borderedProminent)
                            .tint(p.indigo)
                            .disabled(verifying || uiState.pinDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                            .frame(maxWidth: .infinity)
                        }
                    }
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(p.bgSubtle))

                default:
                    EmptyView()
                }

                if state.phase == .ready && state.statusText.lowercased().contains("cancelled") {
                    Text(state.statusText)
                        .font(.system(size: 12, weight: .medium))
                        .foregroundColor(p.amberText)
                }

                if !state.files.isEmpty {
                    ScrollView {
                        VStack(spacing: 8) {
                            ForEach(state.files) { file in
                                let isSaved = state.downloadedIndices.contains(file.index)
                                let isSavingThis = (state.phase == .downloading && state.activeFileIndex == file.index)
                                HStack(spacing: 10) {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(file.name)
                                            .font(.system(size: 13, weight: .semibold))
                                            .foregroundColor(p.textPrimary)
                                            .lineLimit(1)
                                            .truncationMode(.middle)
                                        Text(ByteCountFormatter.string(fromByteCount: file.sizeBytes, countStyle: .file))
                                            .font(.system(size: 11.5).monospacedDigit())
                                            .foregroundColor(p.textSecondary)
                                    }
                                    Spacer()
                                    if isSaved {
                                        Text("Saved")
                                            .font(.system(size: 11, weight: .semibold))
                                            .foregroundColor(p.emeraldText)
                                            .padding(.horizontal, 10)
                                            .padding(.vertical, 4)
                                            .background(Capsule().fill(p.emeraldSubtle))
                                    } else if isSavingThis {
                                        Text("Saving…")
                                            .font(.system(size: 11.5, weight: .semibold))
                                            .foregroundColor(p.indigoText)
                                    } else {
                                        Button("Save") {
                                            onDownloadFile(file.index)
                                        }
                                        .buttonStyle(.bordered)
                                        .disabled(state.phase == .downloading || state.phase == .error)
                                    }
                                }
                                .padding(.horizontal, 12)
                                .padding(.vertical, 10)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .fill(p.bgSubtle)
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                                .stroke(p.border.opacity(0.65), lineWidth: 0.75)
                                        )
                                )
                            }
                        }
                    }
                    .frame(maxHeight: 220)

                    if state.phase == .downloading || state.phase == .completed {
                        let frac = state.totalTargetBytes > 0
                            ? min(1.0, max(0.0, Double(state.bytesReceived) / Double(state.totalTargetBytes)))
                            : (state.phase == .completed ? 1.0 : 0.0)
                        VStack(alignment: .leading, spacing: 6) {
                            HStack {
                                Text(state.statusText)
                                    .font(.system(size: 12, weight: .medium))
                                    .foregroundColor(p.textPrimary)
                                    .lineLimit(1)
                                Spacer()
                                if state.phase == .downloading || state.speedBytesPerSec > 0 {
                                    Text(macFormatSpeed(state.speedBytesPerSec))
                                        .font(.system(size: 12, weight: .semibold).monospacedDigit())
                                        .foregroundColor(p.indigoText)
                                }
                            }
                            ProgressView(value: frac)
                                .accessibilityLabel("QR download progress")
                                .accessibilityValue("\(Int(frac * 100)) percent")
                            Text("\(ByteCountFormatter.string(fromByteCount: state.bytesReceived, countStyle: .file)) / \(ByteCountFormatter.string(fromByteCount: state.totalTargetBytes, countStyle: .file))")
                                .font(.system(size: 11).monospacedDigit())
                                .foregroundColor(p.textSecondary)
                        }
                        .padding(10)
                        .background(RoundedRectangle(cornerRadius: 12, style: .continuous).fill(p.bgSubtle))
                    }

                    let remaining = state.files.filter { !state.downloadedIndices.contains($0.index) }
                    let remainingBytes = remaining.reduce(Int64(0)) { $0 + $1.sizeBytes }
                    let remSizeStr = ByteCountFormatter.string(fromByteCount: remainingBytes, countStyle: .file)

                    if state.phase == .downloading {
                        Button(action: onCancelDownload) {
                            Text("Cancel Download")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundColor(p.dangerText)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 9)
                                .background(Capsule().fill(p.dangerSubtle))
                        }
                        .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    } else if !remaining.isEmpty && state.phase != .error {
                        let btnLabel: String = {
                            if state.downloadedIndices.isEmpty {
                                return state.files.count == 1
                                    ? "Download (\(remSizeStr))"
                                    : "Download All \(state.files.count) Files (\(remSizeStr))"
                            }
                            return "Download Remaining \(remaining.count) (\(remSizeStr))"
                        }()
                        Button(action: onDownloadAll) {
                            Label(btnLabel, systemImage: "arrow.down.circle.fill")
                                .font(.system(size: 13.5, weight: .semibold))
                                .foregroundColor(.white)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 10)
                                .background(Capsule().fill(p.indigo))
                        }
                        .buttonStyle(MacScaleButtonStyle(isCapsule: true))

                        if !state.downloadedIndices.isEmpty {
                            HStack(spacing: 8) {
                                Button("Open Folder", action: onOpenDownloads)
                                    .buttonStyle(.bordered)
                                    .frame(maxWidth: .infinity)
                                Button("Done", action: onClose)
                                    .buttonStyle(.bordered)
                                    .frame(maxWidth: .infinity)
                            }
                        }
                    } else if !state.downloadedIndices.isEmpty {
                        HStack(spacing: 8) {
                            Button(action: onOpenDownloads) {
                                Text("Open Folder")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(p.textPrimary)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 9)
                                    .background(Capsule().fill(p.bgSubtle))
                            }
                            .buttonStyle(MacScaleButtonStyle(isCapsule: true))

                            Button(action: onClose) {
                                Text("Done")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(.white)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 9)
                                    .background(Capsule().fill(p.indigo))
                            }
                            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                        }
                    } else if state.phase == .error {
                        Button("Close", action: onClose)
                            .buttonStyle(.bordered)
                            .frame(maxWidth: .infinity)
                    }
                } else if state.phase == .error || state.phase == .ready {
                    Button("Close", action: onClose)
                        .buttonStyle(.bordered)
                        .frame(maxWidth: .infinity)
                }
            }
            .padding(18)
        }
        .frame(maxWidth: 460, maxHeight: 590)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onExitCommand {
            guard state.phase != .downloading && state.phase != .verifyingPin else { return }
            onClose()
        }
    }
}
