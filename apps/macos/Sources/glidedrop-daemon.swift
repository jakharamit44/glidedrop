import Foundation
import CoreBluetooth
import AppKit
import SwiftUI
import Network
import UniformTypeIdentifiers
import CryptoKit
import CoreWLAN
import CoreLocation
import Darwin
import SystemConfiguration
import Security
import zlib

private let p2pSessionTokenLock = NSLock()
private let P2P_SESSION_TOKEN_TTL: TimeInterval = 300.0
private let MAX_P2P_SESSION_TOKENS = 4

func normalizeSha256Fingerprint(_ raw: String) -> String {
    return raw
        .replacingOccurrences(of: ":", with: "")
        .replacingOccurrences(of: "-", with: "")
        .trimmingCharacters(in: .whitespacesAndNewlines)
        .lowercased()
}

func isValidSha256Fingerprint(_ raw: String?) -> Bool {
    guard let raw = raw else { return false }
    let hex = normalizeSha256Fingerprint(raw)
    guard hex.count == 64 else { return false }
    return hex.unicodeScalars.allSatisfy {
        ($0.value >= 48 && $0.value <= 57) || ($0.value >= 97 && $0.value <= 102)
    }
}

func registerP2pSessionToken(_ token: String, stateDir: URL = STATE_DIR, ttl: TimeInterval = P2P_SESSION_TOKEN_TTL) {
    let clean = token.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    guard clean.count == 64,
          clean.unicodeScalars.allSatisfy({ ($0.value >= 48 && $0.value <= 57) || ($0.value >= 97 && $0.value <= 102) }) else {
        return
    }
    p2pSessionTokenLock.lock()
    defer { p2pSessionTokenLock.unlock() }
    try? FileManager.default.createDirectory(at: stateDir, withIntermediateDirectories: true)
    let tokenFile = stateDir.appendingPathComponent("p2p_session_token.json")
    let now = Date().timeIntervalSince1970
    var activeTokens: [[String: Any]] = []
    if let existingData = try? Data(contentsOf: tokenFile),
       let existingObj = try? JSONSerialization.jsonObject(with: existingData) as? [String: Any],
       let rawList = existingObj["tokens"] as? [[String: Any]] {
        for item in rawList {
            guard let t = item["token"] as? String,
                  let exp = item["expires_at"] as? Double,
                  exp > now,
                  t != clean else { continue }
            activeTokens.append(item)
        }
    }
    activeTokens.append([
        "token": clean,
        "created_at": now,
        "expires_at": now + max(1.0, ttl)
    ])
    if activeTokens.count > MAX_P2P_SESSION_TOKENS {
        activeTokens = Array(activeTokens.suffix(MAX_P2P_SESSION_TOKENS))
    }
    let payload: [String: Any] = ["tokens": activeTokens]
    guard let jsonData = try? JSONSerialization.data(withJSONObject: payload, options: []) else { return }
    _ = writeAtomicPrivateFile(data: jsonData, to: tokenFile)
}

func clearP2pSessionTokens(stateDir: URL = STATE_DIR) {
    p2pSessionTokenLock.lock()
    defer { p2pSessionTokenLock.unlock() }
    try? FileManager.default.removeItem(at: stateDir.appendingPathComponent("p2p_session_token.json"))
}

func revokeP2pSessionToken(_ token: String, stateDir: URL = STATE_DIR) {
    let clean = token.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    guard !clean.isEmpty else { return }
    p2pSessionTokenLock.lock()
    defer { p2pSessionTokenLock.unlock() }
    let tokenFile = stateDir.appendingPathComponent("p2p_session_token.json")
    guard let existingData = try? Data(contentsOf: tokenFile),
          let existingObj = try? JSONSerialization.jsonObject(with: existingData) as? [String: Any],
          let rawList = existingObj["tokens"] as? [[String: Any]] else {
        return
    }
    let now = Date().timeIntervalSince1970
    let remaining = rawList.filter { item in
        guard let t = (item["token"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              let exp = item["expires_at"] as? Double else { return false }
        return exp > now && t != clean
    }
    if remaining.isEmpty {
        try? FileManager.default.removeItem(at: tokenFile)
        return
    }
    guard let jsonData = try? JSONSerialization.data(withJSONObject: ["tokens": remaining], options: []) else { return }
    _ = writeAtomicPrivateFile(data: jsonData, to: tokenFile)
}

// No compiled-in ports: every listener binds to port 0 and the OS-assigned value is
// published via port files in STATE_DIR or exchanged inside the encrypted handshake.

func parseIpv4Address(_ ip: String) -> UInt32? {
    let clean = ip.trimmingCharacters(in: .whitespacesAndNewlines)
    var addr = in_addr()
    guard clean.withCString({ inet_pton(AF_INET, $0, &addr) }) == 1 else {
        return nil
    }
    return UInt32(bigEndian: addr.s_addr)
}

func formatIpv4Address(_ value: UInt32) -> String {
    var netOrder = in_addr(s_addr: value.bigEndian)
    var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
    guard inet_ntop(AF_INET, &netOrder, &buf, socklen_t(INET_ADDRSTRLEN)) != nil else {
        return ""
    }
    return String(cString: buf)
}

func deriveIpv4Cidr(ip: String, prefixLen: Int = 24) -> String? {
    guard prefixLen > 0, prefixLen <= 32, let ipInt = parseIpv4Address(ip) else { return nil }
    let mask: UInt32 = (0xFFFF_FFFF << UInt32(32 - prefixLen))
    let netStr = formatIpv4Address(ipInt & mask)
    return netStr.isEmpty ? nil : "\(netStr)/\(prefixLen)"
}

func prefixLengthFromIpv4Netmask(_ maskIp: String) -> Int? {
    guard let maskInt = parseIpv4Address(maskIp), maskInt != 0 else { return nil }
    var leading = 0
    for shift in stride(from: 31, through: 0, by: -1) {
        if (maskInt & (1 << UInt32(shift))) != 0 {
            leading += 1
        } else {
            let remMask: UInt32 = (1 << UInt32(shift + 1)) - 1
            if (maskInt & remMask) != 0 { return nil }
            break
        }
    }
    return leading > 0 ? leading : nil
}

func parseIpv4Cidr(_ cidr: String) -> (network: UInt32, mask: UInt32)? {
    let parts = cidr.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: "/")
    guard parts.count == 2,
          let ipInt = parseIpv4Address(String(parts[0])),
          let prefix = Int(parts[1]),
          prefix > 0 && prefix <= 32 else {
        return nil
    }
    let mask: UInt32 = (0xFFFF_FFFF << UInt32(32 - prefix))
    return (ipInt & mask, mask)
}

func cidrContains(cidr: String, ip: String) -> Bool {
    guard let parsed = parseIpv4Cidr(cidr),
          let ipInt = parseIpv4Address(ip) else {
        return false
    }
    return (ipInt & parsed.mask) == parsed.network
}

func isRfc1918Ipv4(_ ip: String) -> Bool {
    guard let v = parseIpv4Address(ip) else { return false }
    if (v & 0xFF00_0000) == 0x0A00_0000 { return true }       // 10.0.0.0/8
    if (v & 0xFFF0_0000) == 0xAC10_0000 { return true }       // 172.16.0.0/12
    if (v & 0xFFFF_0000) == 0xC0A8_0000 { return true }       // 192.168.0.0/16
    return false
}

func isCgnatIpv4(_ ip: String) -> Bool {
    guard let v = parseIpv4Address(ip) else { return false }
    return (v & 0xFFC0_0000) == 0x6440_0000                   // 100.64.0.0/10
}

func isValidP2pGatewayIp(_ ip: String) -> Bool {
    let clean = ip.trimmingCharacters(in: .whitespacesAndNewlines)
    if clean.isEmpty { return false }
    if let v = parseIpv4Address(clean) {
        if (v & 0xFF00_0000) == 0 { return false }            // 0.0.0.0/8
        if (v & 0xFF00_0000) == 0x7F00_0000 { return false }  // 127.0.0.0/8 loopback
        if (v & 0xF000_0000) == 0xE000_0000 { return false }  // multicast/reserved
        if isRfc1918Ipv4(clean) { return true }
        if (v & 0xFFFF_0000) == 0xA9FE_0000 { return true }   // 169.254.0.0/16 link-local
        return false
    }
    var addr6 = in6_addr()
    let zoneStripped = clean.split(separator: "%", maxSplits: 1).first.map(String.init) ?? clean
    guard zoneStripped.withCString({ inet_pton(AF_INET6, $0, &addr6) }) == 1 else {
        return false
    }
    let b0 = withUnsafeBytes(of: addr6) { $0[0] }
    let b1 = withUnsafeBytes(of: addr6) { $0[1] }
    if b0 == 0xFE && (b1 & 0xC0) == 0x80 { return true }      // fe80::/10 link-local
    if (b0 & 0xFE) == 0xFC { return true }                    // fc00::/7 ULA
    return false
}

func isNormalWifiIpv4(_ ip: String, activeP2pCidr: String? = nil, rawWifiSsid: String? = nil) -> Bool {
    if let ssid = rawWifiSsid, ssid.hasPrefix("DIRECT-") { return false }
    guard let v = parseIpv4Address(ip) else { return false }
    if (v & 0xFF00_0000) == 0 || v == 0xFFFF_FFFF { return false }
    if (v & 0xFF00_0000) == 0x7F00_0000 { return false }      // loopback 127.0.0.0/8
    if (v & 0xFFFF_0000) == 0xA9FE_0000 { return false }      // link-local 169.254.0.0/16
    if (v & 0xF000_0000) == 0xE000_0000 { return false }      // multicast / reserved
    if let cidr = activeP2pCidr, !cidr.isEmpty, cidrContains(cidr: cidr, ip: ip) { return false }
    return true
}

struct ActiveP2pSession: Codable, Equatable {
    let ssid: String
    let interfaceName: String
    let gatewayIp: String
    let cidr: String
    let httpsPort: Int
    let proxyPort: Int
    let macRxPort: Int
    let udpKeepalivePort: Int
    let updatedAt: Double

    enum CodingKeys: String, CodingKey {
        case ssid, interfaceName, gatewayIp, cidr, httpsPort, proxyPort, macRxPort, udpKeepalivePort, updatedAt
    }

    init(
        ssid: String,
        interfaceName: String,
        gatewayIp: String,
        cidr: String,
        httpsPort: Int,
        proxyPort: Int,
        macRxPort: Int,
        udpKeepalivePort: Int,
        updatedAt: Double
    ) {
        self.ssid = ssid
        self.interfaceName = interfaceName
        self.gatewayIp = gatewayIp
        self.cidr = cidr
        self.httpsPort = httpsPort
        self.proxyPort = proxyPort
        self.macRxPort = macRxPort
        self.udpKeepalivePort = udpKeepalivePort
        self.updatedAt = updatedAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.ssid = try c.decode(String.self, forKey: .ssid)
        self.interfaceName = try c.decode(String.self, forKey: .interfaceName)
        self.gatewayIp = try c.decode(String.self, forKey: .gatewayIp)
        self.cidr = try c.decode(String.self, forKey: .cidr)
        self.httpsPort = try c.decode(Int.self, forKey: .httpsPort)
        self.proxyPort = try c.decode(Int.self, forKey: .proxyPort)
        self.macRxPort = try c.decodeIfPresent(Int.self, forKey: .macRxPort) ?? 0
        self.udpKeepalivePort = try c.decodeIfPresent(Int.self, forKey: .udpKeepalivePort) ?? 0
        self.updatedAt = try c.decode(Double.self, forKey: .updatedAt)
    }
}

@discardableResult
func writeAtomicPrivateFile(data: Data, to target: URL) -> Bool {
    let tmp = target.deletingLastPathComponent().appendingPathComponent("\(target.lastPathComponent).tmp.\(UUID().uuidString)")
    if FileManager.default.createFile(atPath: tmp.path, contents: data, attributes: [.posixPermissions: 0o600]) {
        _ = chmod(tmp.path, 0o600)
        if Darwin.rename(tmp.path, target.path) == 0 { return true }
        try? FileManager.default.removeItem(at: tmp)
    }
    return false
}

func hasValidP2pProvenance(ssid: String, interfaceName: String, gatewayIp: String, cidr: String, httpsPort: Int) -> Bool {
    return ssid.hasPrefix("DIRECT-") && ssid.utf8.count <= 32 &&
        interfaceName.range(of: "^[A-Za-z][A-Za-z0-9]{0,31}$", options: .regularExpression) != nil &&
        isRfc1918Ipv4(gatewayIp) && cidrContains(cidr: cidr, ip: gatewayIp) &&
        (1...65535).contains(httpsPort)
}

@discardableResult
func writeActiveP2pSession(
    ssid: String,
    interfaceName: String,
    gatewayIp: String,
    cidr: String,
    httpsPort: Int,
    proxyPort: Int,
    macRxPort: Int = readPortFile("mac_rx_port") ?? 0,
    udpKeepalivePort: Int = readPortFile("awdl_bridge_port") ?? 0,
    stateDir: URL = STATE_DIR,
    now: Double = Date().timeIntervalSince1970
) -> Bool {
    guard now.isFinite,
          hasValidP2pProvenance(ssid: ssid, interfaceName: interfaceName, gatewayIp: gatewayIp, cidr: cidr, httpsPort: httpsPort) else { return false }
    try? FileManager.default.createDirectory(at: stateDir, withIntermediateDirectories: true)
    let session = ActiveP2pSession(
        ssid: ssid,
        interfaceName: interfaceName,
        gatewayIp: gatewayIp,
        cidr: cidr,
        httpsPort: httpsPort,
        proxyPort: (1...65535).contains(proxyPort) ? proxyPort : 0,
        macRxPort: (1...65535).contains(macRxPort) ? macRxPort : 0,
        udpKeepalivePort: (1...65535).contains(udpKeepalivePort) ? udpKeepalivePort : 0,
        updatedAt: now
    )
    guard let data = try? JSONEncoder().encode(session) else { return false }
    return writeAtomicPrivateFile(data: data, to: stateDir.appendingPathComponent("active_p2p_session.json"))
}

func loadActiveP2pSession(
    stateDir: URL = STATE_DIR,
    maxAge: TimeInterval = 1800.0,
    now: Double = Date().timeIntervalSince1970
) -> ActiveP2pSession? {
    let file = stateDir.appendingPathComponent("active_p2p_session.json")
    guard let data = try? Data(contentsOf: file),
          let session = try? JSONDecoder().decode(ActiveP2pSession.self, from: data),
          now.isFinite, session.updatedAt.isFinite,
          (0...max(0, maxAge)).contains(now - session.updatedAt),
          hasValidP2pProvenance(ssid: session.ssid, interfaceName: session.interfaceName,
                                gatewayIp: session.gatewayIp, cidr: session.cidr, httpsPort: session.httpsPort) else {
        return nil
    }
    return session
}

@discardableResult
func writeWp2pAuthorization(
    senderName: String, ssid: String, token: String, peerIp: String,
    stateDir: URL = STATE_DIR, now: Double = Date().timeIntervalSince1970
) -> Bool {
    guard token.range(of: "^[0-9a-f]{64}$", options: .regularExpression) != nil,
          let session = loadActiveP2pSession(stateDir: stateDir, now: now),
          session.ssid == ssid, session.gatewayIp == peerIp else { return false }
    let payload: [String: Any] = [
        "senderName": senderName, "ssid": ssid, "token": token,
        "peerIp": peerIp, "authorizedAt": now
    ]
    guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return false }
    return writeAtomicPrivateFile(data: data, to: stateDir.appendingPathComponent("wp2p_authorized_session.json"))
}

func clearActiveP2pSession(stateDir: URL = STATE_DIR) {
    try? FileManager.default.removeItem(at: stateDir.appendingPathComponent("active_p2p_session.json"))
}

func writeOutgoingP2pToken(
    _ token: String,
    host: String,
    port: Int,
    stateDir: URL = STATE_DIR,
    ttl: TimeInterval = P2P_SESSION_TOKEN_TTL
) {
    let clean = token.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    guard clean.count == 64,
          clean.unicodeScalars.allSatisfy({ ($0.value >= 48 && $0.value <= 57) || ($0.value >= 97 && $0.value <= 102) }) else {
        return
    }
    try? FileManager.default.createDirectory(at: stateDir, withIntermediateDirectories: true)
    let now = Date().timeIntervalSince1970
    let payload: [String: Any] = [
        "token": clean,
        "host": host,
        "port": port,
        "created_at": now,
        "expires_at": now + max(1.0, ttl)
    ]
    guard let data = try? JSONSerialization.data(withJSONObject: payload, options: []) else { return }
    writeAtomicPrivateFile(data: data, to: stateDir.appendingPathComponent("p2p_outgoing_token.json"))
}

func clearOutgoingP2pToken(stateDir: URL = STATE_DIR) {
    try? FileManager.default.removeItem(at: stateDir.appendingPathComponent("p2p_outgoing_token.json"))
}

/// Reads an OS-assigned port published by a listener. Returns nil when it is missing or invalid; there is no fallback value.
func readPortFile(_ name: String, stateDir: URL = STATE_DIR) -> Int? {
    let file = stateDir.appendingPathComponent(name)
    guard let raw = try? String(contentsOf: file, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
          let val = Int(raw), val >= 1 && val <= 65535 else {
        return nil
    }
    return val
}

func ensurePrivateStateDir(_ dir: URL = STATE_DIR) {
    try? FileManager.default.createDirectory(
        at: dir,
        withIntermediateDirectories: true,
        attributes: [.posixPermissions: 0o700]
    )
    _ = chmod(dir.path, 0o700)
}

func writeAwdlBridgePortFile(port: Int, stateDir: URL = STATE_DIR) {
    guard (1...65535).contains(port) else { return }
    ensurePrivateStateDir(stateDir)
    guard let data = "\(port)\n".data(using: .utf8) else { return }
    writeAtomicPrivateFile(data: data, to: stateDir.appendingPathComponent("awdl_bridge_port"))
}

func isAllowedAwdlInterfaceNames(_ names: [String]) -> Bool {
    return names.contains { $0 == "awdl0" || $0.hasPrefix("awdl") }
}

func canonicalLinkLocalIpv6Data(_ raw: Data) -> Data? {
    guard raw.count == 16 else { return nil }
    guard raw[raw.startIndex] == 0xFE && (raw[raw.startIndex + 1] & 0xC0) == 0x80 else {
        return nil
    }
    var normalized = Data(raw)
    // Clear KAME embedded interface scope bytes [2..3] so getifaddrs and NWEndpoint addresses compare identically.
    normalized[2] = 0
    normalized[3] = 0
    return normalized
}

func localAwdlLinkLocalIpv6Addresses() -> Set<Data> {
    var result = Set<Data>()
    var ifaddr: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return result }
    defer { freeifaddrs(ifaddr) }
    for ptr in sequence(first: first, next: { $0.pointee.ifa_next }) {
        guard let sa = ptr.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET6) else { continue }
        let flags = Int32(ptr.pointee.ifa_flags)
        guard (flags & (IFF_UP | IFF_LOOPBACK)) == IFF_UP else { continue }
        let ifName = String(cString: ptr.pointee.ifa_name)
        guard ifName.hasPrefix("awdl") else { continue }
        var sin6 = sa.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { $0.pointee }
        let raw = withUnsafeBytes(of: &sin6.sin6_addr) { Data($0) }
        if let canon = canonicalLinkLocalIpv6Data(raw) {
            result.insert(canon)
        }
    }
    return result
}

func isAllowedAwdlEndpoint(
    _ endpoint: NWEndpoint?,
    allowedLocalAddresses: Set<Data>? = nil
) -> Bool {
    guard let ep = endpoint else { return false }
    switch ep {
    case .hostPort(let host, _):
        switch host {
        case .ipv4(_):
            return false
        case .ipv6(let addr):
            if !addr.isLinkLocal { return false }
            if let ifName = addr.interface?.name, !ifName.hasPrefix("awdl") {
                return false
            }
            if let allowed = allowedLocalAddresses {
                guard let canon = canonicalLinkLocalIpv6Data(addr.rawValue),
                      allowed.contains(canon) else {
                    return false
                }
            }
            return true
        case .name(_, _):
            return false
        @unknown default:
            return false
        }
    default:
        return false
    }
}

func readFinderProxySockPath(stateDir: URL = STATE_DIR) -> String {
    return stateDir.standardizedFileURL.appendingPathComponent("finder_proxy.sock").path
}

func ensureLocalMacEndpointFiles() {
    let pubPemPath = STATE_DIR.appendingPathComponent("cert.pem")
    let privPemPath = STATE_DIR.appendingPathComponent("key.pem")
    ensurePrivateStateDir(STATE_DIR)
    let fm = FileManager.default
    if !fm.fileExists(atPath: pubPemPath.path) || !fm.fileExists(atPath: privPemPath.path) {
        let tmpDir = STATE_DIR.appendingPathComponent(".tls-gen-\(UUID().uuidString)")
        if (try? fm.createDirectory(at: tmpDir, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])) != nil {
            defer { try? fm.removeItem(at: tmpDir) }
            _ = chmod(tmpDir.path, 0o700)
            let tmpKey = tmpDir.appendingPathComponent("key.pem")
            let tmpCert = tmpDir.appendingPathComponent("cert.pem")
            let (rc, _) = runProcessCapture("/usr/bin/openssl", [
                "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                "-pkeyopt", "ec_param_enc:named_curve",
                "-keyout", tmpKey.path, "-out", tmpCert.path,
                "-days", "3650", "-nodes", "-subj", "/CN=glidedrop"
            ])
            if rc == 0,
               fm.fileExists(atPath: tmpKey.path),
               fm.fileExists(atPath: tmpCert.path) {
                _ = chmod(tmpKey.path, 0o600)
                _ = chmod(tmpCert.path, 0o644)
                _ = Darwin.rename(tmpKey.path, privPemPath.path)
                _ = Darwin.rename(tmpCert.path, pubPemPath.path)
            }
        }
    }
    if fm.fileExists(atPath: privPemPath.path) {
        _ = chmod(privPemPath.path, 0o600)
    }
    if fm.fileExists(atPath: pubPemPath.path) {
        _ = chmod(pubPemPath.path, 0o644)
    }
}

func loadLocalMacCertDer(stateDir: URL = STATE_DIR) -> Data? {
    let pubPemPath = stateDir.appendingPathComponent("cert.pem")
    guard let pemStr = try? String(contentsOf: pubPemPath, encoding: .utf8) else { return nil }
    let b64 = pemStr.components(separatedBy: .newlines)
        .filter { !$0.hasPrefix("-----") && !$0.isEmpty }
        .joined()
    guard let der = Data(base64Encoded: b64, options: .ignoreUnknownCharacters), !der.isEmpty else {
        return nil
    }
    return der
}

func computeLocalMacSha256Pin() -> String {
    let pubPemPath = STATE_DIR.appendingPathComponent("cert.pem")
    let privPemPath = STATE_DIR.appendingPathComponent("key.pem")
    if !FileManager.default.fileExists(atPath: pubPemPath.path) || !FileManager.default.fileExists(atPath: privPemPath.path) {
        ensureLocalMacEndpointFiles()
    }
    guard let pemStr = try? String(contentsOf: pubPemPath, encoding: .utf8) else { return "" }
    let lines = pemStr.components(separatedBy: .newlines)
    let b64 = lines.filter { !$0.hasPrefix("-----") && !$0.isEmpty }.joined()
    guard let der = Data(base64Encoded: b64, options: .ignoreUnknownCharacters), !der.isEmpty else { return "" }
    let digest = SHA256.hash(data: der)
    return digest.map { String(format: "%02x", $0) }.joined()
}

func readBleStreamLine(
    _ inp: InputStream,
    maxLen: Int = 4096,
    timeout: TimeInterval = 25.0,
    checkCancel: Bool = false,
    onTimeout: (() -> Void)? = nil
) -> String? {
    func readSync(shouldStop: @escaping () -> Bool) -> String? {
        var lineBytes = Data()
        var b: UInt8 = 0
        while lineBytes.count < maxLen {
            if shouldStop() { return nil }
            let r = inp.read(&b, maxLength: 1)
            if r > 0 {
                if b == UInt8(ascii: "\n") { break }
                if b != UInt8(ascii: "\r") { lineBytes.append(b) }
            } else if r == 0 {
                let status = inp.streamStatus
                if status == .error || status == .closed {
                    return nil
                }
                if status == .atEnd {
                    return lineBytes.isEmpty ? nil : String(data: lineBytes, encoding: .utf8)
                }
                Thread.sleep(forTimeInterval: 0.01)
            } else {
                return nil
            }
        }
        return String(data: lineBytes, encoding: .utf8)
    }

    if timeout <= 0 && !checkCancel {
        return readSync { false }
    }

    let lock = NSLock()
    var aborted = false
    var result: String? = nil
    let sem = DispatchSemaphore(value: 0)
    DispatchQueue.global(qos: .userInitiated).async {
        let line = readSync {
            lock.lock()
            let stop = aborted
            lock.unlock()
            return stop
        }
        lock.lock()
        if !aborted { result = line }
        lock.unlock()
        sem.signal()
    }

    let deadline = timeout > 0 ? Date().addingTimeInterval(timeout) : Date.distantFuture
    while true {
        if checkCancel && isTransferCancelled() {
            lock.lock()
            aborted = true
            lock.unlock()
            onTimeout?()
            return nil
        }
        let remaining = deadline.timeIntervalSinceNow
        if remaining <= 0 {
            lock.lock()
            aborted = true
            lock.unlock()
            onTimeout?()
            return nil
        }
        let step = min(0.2, remaining)
        if sem.wait(timeout: .now() + step) == .success {
            lock.lock()
            let res = result
            lock.unlock()
            return res
        }
    }
}

// MARK: - W2P2 protocol v3 (HKDF-SHA256, key/fingerprint/session-bound)

/// W2P2 wire version. v3 requests are `W2P2\t3\t<initiatorPub>\t<initiatorTlsFp>\t<sessionIdHex>`;
/// v3 replies are `OK\t<responderPub>\t<responderTlsFp>[\t<encryptedCreds>]`.
/// Older peers (no version field, or 1/2) are refused with `UPDATE` so the security
/// properties are never silently downgraded.
let W2P2_PROTOCOL_VERSION = 3
let W2P2_SESSION_ID_BYTES = 16

struct W2p2Request {
    let version: Int
    let pubB64: String
    let tlsFingerprint: String
    let sessionId: Data?
    let certDerB64: String?
    let identitySigB64: String?

    init(
        version: Int,
        pubB64: String,
        tlsFingerprint: String,
        sessionId: Data?,
        certDerB64: String? = nil,
        identitySigB64: String? = nil
    ) {
        self.version = version
        self.pubB64 = pubB64
        self.tlsFingerprint = tlsFingerprint
        self.sessionId = sessionId
        self.certDerB64 = certDerB64
        self.identitySigB64 = identitySigB64
    }
}

/// Parses the tab-separated body of a W2P2 request (everything after the magic).
func parseW2p2Request(_ body: String) -> W2p2Request {
    let parts = body.split(separator: "\t").map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
    if parts.count >= 4, let v = Int(parts[0]), v >= 3 {
        let certDerB64 = parts.count >= 5 ? parts[4] : nil
        let identitySigB64 = parts.count >= 6 ? parts[5] : nil
        return W2p2Request(
            version: v,
            pubB64: parts[1],
            tlsFingerprint: parts[2],
            sessionId: dataFromHex(parts[3]),
            certDerB64: certDerB64,
            identitySigB64: identitySigB64
        )
    }
    if parts.count >= 3, parts[0] == "2" || parts[0] == "1" {
        return W2p2Request(version: Int(parts[0]) ?? 1, pubB64: parts[1], tlsFingerprint: parts[2], sessionId: nil)
    }
    if parts.count >= 2 {
        return W2p2Request(version: 1, pubB64: parts[0], tlsFingerprint: parts[1], sessionId: nil)
    }
    return W2p2Request(version: 1, pubB64: parts.first ?? "", tlsFingerprint: "", sessionId: nil)
}

func signW2p2IdentityProof(
    version: Int,
    pubB64: String,
    tlsFp: String,
    sessionIdHex: String,
    stateDir: URL = STATE_DIR,
    domain: String = "GlideDrop-W2P2-IdProof"
) -> (certDerB64: String, sigB64: String)? {
    let privPemPath = stateDir.appendingPathComponent("key.pem")
    guard let certDer = loadLocalMacCertDer(stateDir: stateDir),
          let keyPem = try? String(contentsOf: privPemPath, encoding: .utf8),
          let signingKey = try? P256.Signing.PrivateKey(pemRepresentation: keyPem) else {
        return nil
    }
    let msg = "\(domain)\n\(version)\n\(pubB64)\n\(normalizeSha256Fingerprint(tlsFp))\n\(sessionIdHex.lowercased())"
    guard let sig = try? signingKey.signature(for: Data(msg.utf8)) else {
        return nil
    }
    return (certDer.base64EncodedString(), sig.derRepresentation.base64EncodedString())
}

private func readDerTlv(_ bytes: [UInt8], at offset: Int) -> (tag: UInt8, elemStart: Int, contentStart: Int, contentEnd: Int, nextOffset: Int)? {
    guard offset < bytes.count else { return nil }
    let tag = bytes[offset]
    if (tag & 0x1F) == 0x1F { return nil }
    var idx = offset + 1
    guard idx < bytes.count else { return nil }
    let lenByte = bytes[idx]
    idx += 1
    let length: Int
    if (lenByte & 0x80) == 0 {
        length = Int(lenByte)
    } else {
        let count = Int(lenByte & 0x7F)
        guard count > 0, count <= 4, idx + count <= bytes.count else { return nil }
        var acc = 0
        for j in 0..<count {
            acc = (acc << 8) | Int(bytes[idx + j])
        }
        idx += count
        length = acc
    }
    guard length >= 0, idx + length <= bytes.count else { return nil }
    return (tag, offset, idx, idx + length, idx + length)
}

/// Extracts an EC P-256 public key from an X.509 DER certificate, including explicit-parameter
/// prime256v1 certificates generated by older LibreSSL invocations where SecCertificateCopyKey returns nil.
private func extractP256SigningKeyFromX509CertDer(_ certDer: Data) -> P256.Signing.PublicKey? {
    let bytes = [UInt8](certDer)
    guard let certSeq = readDerTlv(bytes, at: 0), certSeq.tag == 0x30, certSeq.nextOffset == bytes.count,
          let tbs = readDerTlv(bytes, at: certSeq.contentStart), tbs.tag == 0x30, tbs.nextOffset <= certSeq.contentEnd else {
        return nil
    }
    var cursor = tbs.contentStart
    if cursor < tbs.contentEnd, let maybeVer = readDerTlv(bytes, at: cursor), maybeVer.tag == 0xA0 {
        guard maybeVer.nextOffset <= tbs.contentEnd else { return nil }
        cursor = maybeVer.nextOffset
    }
    // Skip serialNumber, signature, issuer, validity, subject
    for _ in 0..<5 {
        guard let field = readDerTlv(bytes, at: cursor), field.nextOffset <= tbs.contentEnd else { return nil }
        cursor = field.nextOffset
    }
    guard let spki = readDerTlv(bytes, at: cursor), spki.tag == 0x30, spki.nextOffset <= tbs.contentEnd else {
        return nil
    }
    if let direct = try? P256.Signing.PublicKey(derRepresentation: Data(bytes[spki.elemStart..<spki.nextOffset])) {
        return direct
    }
    guard let algId = readDerTlv(bytes, at: spki.contentStart), algId.tag == 0x30, algId.nextOffset < spki.contentEnd,
          let keyBits = readDerTlv(bytes, at: algId.nextOffset), keyBits.tag == 0x03, keyBits.nextOffset == spki.contentEnd,
          keyBits.contentEnd - keyBits.contentStart == 66,
          bytes[keyBits.contentStart] == 0x00, bytes[keyBits.contentStart + 1] == 0x04 else {
        return nil
    }
    guard let algOid = readDerTlv(bytes, at: algId.contentStart), algOid.tag == 0x06,
          Array(bytes[algOid.contentStart..<algOid.contentEnd]) == [0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x02, 0x01],
          let params = readDerTlv(bytes, at: algOid.nextOffset), params.nextOffset == algId.contentEnd else {
        return nil
    }
    let isValidP256Curve: Bool
    if params.tag == 0x06 {
        isValidP256Curve = Array(bytes[params.contentStart..<params.contentEnd]) == [0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x03, 0x01, 0x07]
    } else if params.tag == 0x30 {
        let expectedPrime: [UInt8] = [
            0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF
        ]
        let expectedOrder: [UInt8] = [
            0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0x00, 0x00, 0x00, 0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF,
            0xBC, 0xE6, 0xFA, 0xAD, 0xA7, 0x17, 0x9E, 0x84, 0xF3, 0xB9, 0xCA, 0xC2, 0xFC, 0x63, 0x25, 0x51
        ]
        if let ver = readDerTlv(bytes, at: params.contentStart), ver.tag == 0x02,
           let fieldId = readDerTlv(bytes, at: ver.nextOffset), fieldId.tag == 0x30,
           let fieldOid = readDerTlv(bytes, at: fieldId.contentStart), fieldOid.tag == 0x06,
           Array(bytes[fieldOid.contentStart..<fieldOid.contentEnd]) == [0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x01, 0x01],
           let primeInt = readDerTlv(bytes, at: fieldOid.nextOffset), primeInt.tag == 0x02,
           primeInt.nextOffset == fieldId.contentEnd,
           Array(bytes[primeInt.contentStart..<primeInt.contentEnd]) == expectedPrime,
           let curveSeq = readDerTlv(bytes, at: fieldId.nextOffset), curveSeq.tag == 0x30,
           let basePoint = readDerTlv(bytes, at: curveSeq.nextOffset), basePoint.tag == 0x04,
           let orderInt = readDerTlv(bytes, at: basePoint.nextOffset), orderInt.tag == 0x02,
           Array(bytes[orderInt.contentStart..<orderInt.contentEnd]) == expectedOrder {
            isValidP256Curve = true
        } else {
            isValidP256Curve = false
        }
    } else {
        isValidP256Curve = false
    }
    guard isValidP256Curve else { return nil }
    let point65 = Data(bytes[(keyBits.contentStart + 1)..<keyBits.contentEnd])
    return try? P256.Signing.PublicKey(x963Representation: point65)
}

func verifyW2p2IdentityProof(
    _ req: W2p2Request,
    expectedDomain: String = "GlideDrop-W2P2-IdProof"
) -> Bool {
    guard req.version >= W2P2_PROTOCOL_VERSION,
          isValidSha256Fingerprint(req.tlsFingerprint),
          let sessId = req.sessionId,
          sessId.count == W2P2_SESSION_ID_BYTES,
          !req.pubB64.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
          let certB64 = req.certDerB64?.trimmingCharacters(in: .whitespacesAndNewlines), !certB64.isEmpty,
          let sigB64 = req.identitySigB64?.trimmingCharacters(in: .whitespacesAndNewlines), !sigB64.isEmpty,
          let certDer = Data(base64Encoded: certB64),
          let sigData = Data(base64Encoded: sigB64),
          let expectedFp = dataFromHex(normalizeSha256Fingerprint(req.tlsFingerprint)) else {
        return false
    }
    let certDigest = Data(SHA256.hash(data: certDer))
    guard certDigest == expectedFp else {
        return false
    }
    let msg = "\(expectedDomain)\n\(req.version)\n\(req.pubB64)\n\(normalizeSha256Fingerprint(req.tlsFingerprint))\n\(w2p2HexString(sessId).lowercased())"
    guard let msgData = msg.data(using: .utf8) else { return false }
    if let secCert = SecCertificateCreateWithData(nil, certDer as CFData),
       let pubKey = SecCertificateCopyKey(secCert) {
        var err: Unmanaged<CFError>?
        return SecKeyVerifySignature(
            pubKey,
            .ecdsaSignatureMessageX962SHA256,
            msgData as CFData,
            sigData as CFData,
            &err
        )
    }
    if let p256PubKey = extractP256SigningKeyFromX509CertDer(certDer),
       let ecdsaSig = try? P256.Signing.ECDSASignature(derRepresentation: sigData) {
        return p256PubKey.isValidSignature(ecdsaSig, for: msgData)
    }
    return false
}

func dataFromHex(_ hex: String) -> Data? {
    let chars = Array(hex.lowercased())
    guard !chars.isEmpty, chars.count % 2 == 0 else { return nil }
    var out = Data(capacity: chars.count / 2)
    var i = 0
    while i < chars.count {
        guard let hi = chars[i].hexDigitValue, let lo = chars[i + 1].hexDigitValue else { return nil }
        out.append(UInt8(hi << 4 | lo))
        i += 2
    }
    return out
}

func randomW2p2SessionId() -> Data {
    var bytes = [UInt8](repeating: 0, count: W2P2_SESSION_ID_BYTES)
    for i in 0..<bytes.count { bytes[i] = UInt8.random(in: 0...255) }
    return Data(bytes)
}

func w2p2HexString(_ data: Data) -> String {
    data.map { String(format: "%02x", $0) }.joined()
}

private func w2p2LengthPrefixed(_ data: Data) -> Data {
    var out = Data()
    var n = UInt32(data.count).bigEndian
    withUnsafeBytes(of: &n) { out.append(contentsOf: $0) }
    out.append(data)
    return out
}

/// HKDF `info` = "GlideDrop-v3/<label>" 0x00 || lp(initiatorPub) || lp(responderPub) || lp(initiatorFp) || lp(responderFp)
func w2p2HkdfInfo(label: String, initiatorPubDer: Data, responderPubDer: Data, initiatorFp: Data, responderFp: Data) -> Data {
    if RustCoreFfi.shared.isLoaded,
       let native = RustCoreFfi.shared.w2p2HkdfInfo(
           label: label,
           initiatorPubDer: initiatorPubDer,
           responderPubDer: responderPubDer,
           initiatorFp: initiatorFp,
           responderFp: responderFp
       ) {
        return native
    }
    var info = Data("GlideDrop-v3/\(label)".utf8)
    info.append(0)
    info.append(w2p2LengthPrefixed(initiatorPubDer))
    info.append(w2p2LengthPrefixed(responderPubDer))
    info.append(w2p2LengthPrefixed(initiatorFp))
    info.append(w2p2LengthPrefixed(responderFp))
    return info
}

struct W2p2SessionMaterial {
    let sessionKey: SymmetricKey
    let token: String
    /// Six decimal digits, formatted "123 456".
    let verificationCode: String
}

/// Formats a 32-bit value as a six digit code split in two groups of three.
func formatW2p2VerificationCode(_ value: UInt32) -> String {
    let six = String(format: "%06u", value % 1_000_000)
    return "\(six.prefix(3)) \(six.suffix(3))"
}

private func zeroizeData(_ data: inout Data) {
    data.withUnsafeMutableBytes { buf in
        if let base = buf.baseAddress, buf.count > 0 {
            _ = memset_s(base, buf.count, 0, buf.count)
        }
    }
}

/// Derives AES key, bearer token and verification code with distinct HKDF labels.
/// Returns nil when a fingerprint is malformed.
func deriveW2p2SessionMaterial(
    sharedSecret: SharedSecret,
    sessionId: Data,
    initiatorPubDer: Data,
    responderPubDer: Data,
    initiatorFingerprint: String,
    responderFingerprint: String
) -> W2p2SessionMaterial? {
    guard let iFp = dataFromHex(normalizeSha256Fingerprint(initiatorFingerprint)), iFp.count == 32,
          let rFp = dataFromHex(normalizeSha256Fingerprint(responderFingerprint)), rFp.count == 32,
          !sessionId.isEmpty else { return nil }
    func derive(_ label: String, _ count: Int) -> Data {
        let info = w2p2HkdfInfo(label: label, initiatorPubDer: initiatorPubDer, responderPubDer: responderPubDer, initiatorFp: iFp, responderFp: rFp)
        if RustCoreFfi.shared.isLoaded {
            var ikm = sharedSecret.withUnsafeBytes { Data($0) }
            defer { zeroizeData(&ikm) }
            if let okm = RustCoreFfi.shared.hkdfSha256(ikm: ikm, salt: sessionId, info: info, length: count) {
                return okm
            }
        }
        let key = sharedSecret.hkdfDerivedSymmetricKey(using: SHA256.self, salt: sessionId, sharedInfo: info, outputByteCount: count)
        return key.withUnsafeBytes { Data($0) }
    }
    var aes = derive("aes-key", 32)
    var tok = derive("bearer-token", 32)
    var code = derive("verify-code", 4)
    defer {
        zeroizeData(&aes)
        zeroizeData(&tok)
        zeroizeData(&code)
    }
    let codeValue = code.reduce(UInt32(0)) { ($0 << 8) | UInt32($1) }
    return W2p2SessionMaterial(
        sessionKey: SymmetricKey(data: aes),
        token: w2p2HexString(tok),
        verificationCode: formatW2p2VerificationCode(codeValue)
    )
}

/// True when a peer reply asks for a newer protocol (`NO\tUPDATE\t3` / `ERR\tUPDATE\t3`).
func isW2p2UpdateRequiredReply(_ line: String) -> Bool {
    let parts = line.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: "\t").map(String.init)
    return parts.count >= 2 && (parts[0] == "NO" || parts[0] == "ERR") && parts[1] == "UPDATE"
}

func deriveBleFrameKey(sharedSecret: SharedSecret) -> SymmetricKey {
    var raw = sharedSecret.withUnsafeBytes { Data($0) }
    defer { zeroizeData(&raw) }
    var hasher = SHA256()
    hasher.update(data: raw)
    hasher.update(data: Data("GlideDrop-v2-BleFrameKey".utf8))
    let keyBytes = hasher.finalize()
    return SymmetricKey(data: keyBytes)
}

func decryptAesGcm(packet: Data, using key: SymmetricKey) -> Data? {
    guard packet.count >= 28,
          let box = try? AES.GCM.SealedBox(combined: packet),
          let opened = try? AES.GCM.open(box, using: key) else { return nil }
    return opened
}

func encryptBlePayload(_ plain: Data, key: SymmetricKey) -> Data {
    guard let sealed = try? AES.GCM.seal(plain, using: key),
          let combined = sealed.combined else {
        fatalError("[BLE-Security] BLE encryption failed - refusing to transmit unencrypted payload")
    }
    return combined
}

func decryptBlePayload(_ packet: Data, key: SymmetricKey) -> Data? {
    return decryptAesGcm(packet: packet, using: key)
}

func checkedBleMetadataTotalBytes(_ files: [[String: Any]]) -> Int64? {
    var total: Int64 = 0
    for file in files {
        guard let rawSize = file["FileSize"] as? NSNumber else {
            if file["FileSize"] != nil { return nil }
            continue
        }
        if CFGetTypeID(rawSize) == CFBooleanGetTypeID() || CFNumberIsFloatType(rawSize) {
            return nil
        }
        guard let size = Int64(rawSize.stringValue), size >= 0 else { return nil }
        let (nextTotal, overflow) = total.addingReportingOverflow(size)
        guard !overflow else { return nil }
        total = nextTotal
    }
    return total
}

func readUInt32BE(_ data: Data, offset: Int) -> Int {
    let b0 = Int(data[data.startIndex + offset]) << 24
    let b1 = Int(data[data.startIndex + offset + 1]) << 16
    let b2 = Int(data[data.startIndex + offset + 2]) << 8
    let b3 = Int(data[data.startIndex + offset + 3])
    return b0 | b1 | b2 | b3
}

let MAC_SERVICE_UUID = CBUUID(string: "52300001-A12D-4000-8000-523A12D00001")
let MAC_PSM_CHAR_UUID = CBUUID(string: "52300002-A12D-4000-8000-523A12D00002")
let P2P_SERVICE_UUID = CBUUID(string: "52300003-A12D-4000-8000-523A12D00003")
let P2P_PSM_CHAR_UUID = CBUUID(string: "52300004-A12D-4000-8000-523A12D00004")
let P2P_DATA_UUID = CBUUID(string: "CAFE")
let SHOW_UI_NOTIFICATION = Notification.Name("io.github.jakharamit44.glidedrop.showWindow")
let STAGE_PENDING_SHARE_NOTIFICATION = Notification.Name("io.github.jakharamit44.glidedrop.stagePendingShare")

private let SHARE_MANIFEST_MAX_BYTES = 512 * 1024
private let PENDING_SHARE_FILENAME = "pending_share_stage.json"

private func defaultAllowedShareManifestDirs() -> [String] {
    let home = FileManager.default.homeDirectoryForCurrentUser.path
    return [
        NSTemporaryDirectory(),
        "\(home)/Library/Containers/io.github.jakharamit44.glidedrop.mac.ShareExtension/Data/tmp/"
    ]
}

private func isPath(_ candidatePath: String, insideAnyPrefix prefixes: [String]) -> Bool {
    let resolvedCandidate = URL(fileURLWithPath: candidatePath).resolvingSymlinksInPath().standardized.path
    for rawPrefix in prefixes {
        let resolvedPrefix = URL(fileURLWithPath: rawPrefix).resolvingSymlinksInPath().standardized.path
        let normalizedPrefix = resolvedPrefix.hasSuffix("/") ? resolvedPrefix : "\(resolvedPrefix)/"
        if resolvedCandidate.hasPrefix(normalizedPrefix) {
            return true
        }
    }
    return false
}

private func isSensitiveUserSharePath(_ path: String) -> Bool {
    func norm(_ p: String) -> String {
        var s = URL(fileURLWithPath: p).standardizedFileURL.path
        while s.count > 1 && s.hasSuffix("/") { s.removeLast() }
        return s
    }
    let home = norm(FileManager.default.homeDirectoryForCurrentUser.path)
    let homeResolved = norm(URL(fileURLWithPath: home).resolvingSymlinksInPath().path)
    var roots: Set<String> = []
    for base in [home, homeResolved] {
        for rel in [".glidedrop", ".ssh", ".gnupg", "Library/Keychains"] {
            let full = norm("\(base)/\(rel)")
            roots.insert(full)
            roots.insert(norm(URL(fileURLWithPath: full).resolvingSymlinksInPath().path))
        }
    }
    let standardized = norm(path)
    let resolved = norm(URL(fileURLWithPath: path).resolvingSymlinksInPath().path)
    for root in roots {
        let prefix = root.hasSuffix("/") ? root : "\(root)/"
        if standardized == root || standardized.hasPrefix(prefix) ||
            resolved == root || resolved.hasPrefix(prefix) {
            return true
        }
    }
    return false
}

func sanitizeSharedManifestItem(_ raw: String) -> String? {
    if raw.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F }) {
        return nil
    }
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return nil }
    if trimmed.hasPrefix("/") {
        if trimmed.split(separator: "/").contains("..") {
            return nil
        }
        if isSensitiveUserSharePath(trimmed) {
            return nil
        }
        return trimmed
    }
    guard let url = URL(string: trimmed),
          let scheme = url.scheme?.lowercased() else {
        return nil
    }
    if scheme == "http" || scheme == "https" {
        guard let host = url.host, !host.isEmpty else { return nil }
        return url.absoluteString
    }
    if scheme == "file" {
        let filePath = url.path
        guard filePath.hasPrefix("/"),
              !filePath.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F }),
              !filePath.split(separator: "/").contains("..") else {
            return nil
        }
        if isSensitiveUserSharePath(filePath) {
            return nil
        }
        return filePath
    }
    return nil
}

func extractSharedItems(fromOpenUrls urls: [URL], allowedManifestDirs: [String]? = nil) -> [String] {
    let allowedDirs = allowedManifestDirs ?? defaultAllowedShareManifestDirs()
    var collected: [String] = []
    var seen = Set<String>()
    func push(_ raw: String) {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, seen.insert(trimmed).inserted else { return }
        collected.append(trimmed)
    }

    let manifestNamePattern = "^share-[A-Za-z0-9-]{3,64}\\.json$"
    for url in urls {
        if url.isFileURL {
            if let clean = sanitizeSharedManifestItem(url.path) {
                push(clean)
            }
            continue
        }
        guard url.scheme?.lowercased() == "glidedrop",
              url.host?.lowercased() == "share",
              let comps = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let manifestPath = comps.queryItems?.first(where: { $0.name == "manifest" })?.value,
              !manifestPath.isEmpty else {
            continue
        }

        let requestedName = URL(fileURLWithPath: manifestPath).lastPathComponent
        let resolvedUrl = URL(fileURLWithPath: manifestPath).resolvingSymlinksInPath()
        let resolvedPath = resolvedUrl.path
        let resolvedName = resolvedUrl.lastPathComponent
        guard requestedName.range(of: manifestNamePattern, options: .regularExpression) != nil,
              resolvedName.range(of: manifestNamePattern, options: .regularExpression) != nil,
              isPath(resolvedPath, insideAnyPrefix: allowedDirs) else {
            continue
        }
        let fd = Darwin.open(resolvedPath, O_RDONLY | O_NOFOLLOW)
        guard fd >= 0 else { continue }
        var st = stat()
        let statOk = fstat(fd, &st) == 0
        guard statOk,
              (st.st_mode & S_IFMT) == S_IFREG,
              st.st_uid == getuid(),
              st.st_size > 0,
              st.st_size <= off_t(SHARE_MANIFEST_MAX_BYTES) else {
            Darwin.close(fd)
            continue
        }
        if allowedManifestDirs == nil {
            guard (st.st_mode & 0o077) == 0 else {
                Darwin.close(fd)
                continue
            }
            let mtimeSecs = TimeInterval(st.st_mtimespec.tv_sec) + TimeInterval(st.st_mtimespec.tv_nsec) / 1_000_000_000.0
            let age = Date().timeIntervalSince1970 - mtimeSecs
            guard age >= -5.0 && age <= 300.0 else {
                Darwin.close(fd)
                continue
            }
        }
        let expectedSize = Int(st.st_size)
        var rawBytes = Data()
        rawBytes.reserveCapacity(expectedSize)
        var buf = [UInt8](repeating: 0, count: 16_384)
        var readFailed = false
        while rawBytes.count <= SHARE_MANIFEST_MAX_BYTES {
            let n = buf.withUnsafeMutableBytes { Darwin.read(fd, $0.baseAddress, $0.count) }
            if n < 0 {
                if errno == EINTR { continue }
                readFailed = true
                break
            }
            if n == 0 { break }
            rawBytes.append(buf, count: n)
        }
        Darwin.close(fd)
        guard !readFailed,
              !rawBytes.isEmpty,
              rawBytes.count <= SHARE_MANIFEST_MAX_BYTES,
              let parsed = try? JSONSerialization.jsonObject(with: rawBytes) as? [String] else {
            continue
        }
        for item in parsed.prefix(512) {
            if let clean = sanitizeSharedManifestItem(item) {
                push(clean)
            }
        }
        try? FileManager.default.removeItem(at: resolvedUrl)
    }
    return collected
}

func appendPendingSharedItems(_ items: [String], to stateDir: URL = STATE_DIR) {
    guard !items.isEmpty else { return }
    ensurePrivateStateDir(stateDir)
    let fileUrl = stateDir.appendingPathComponent(PENDING_SHARE_FILENAME)
    var existing: [String] = []
    if let data = try? Data(contentsOf: fileUrl),
       let arr = try? JSONSerialization.jsonObject(with: data) as? [String] {
        existing = arr
    }
    var seen = Set(existing)
    for item in items {
        let trimmed = item.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty && seen.insert(trimmed).inserted {
            existing.append(trimmed)
        }
    }
    if let out = try? JSONSerialization.data(withJSONObject: existing) {
        _ = writeAtomicPrivateFile(data: out, to: fileUrl)
    }
}

func drainPendingSharedItems(from stateDir: URL = STATE_DIR) -> [String] {
    let fileUrl = stateDir.appendingPathComponent(PENDING_SHARE_FILENAME)
    guard let data = try? Data(contentsOf: fileUrl),
          let arr = try? JSONSerialization.jsonObject(with: data) as? [String] else {
        try? FileManager.default.removeItem(at: fileUrl)
        return []
    }
    try? FileManager.default.removeItem(at: fileUrl)
    return arr
}

func resolveRepoRoot() -> URL {
    if let env = ProcessInfo.processInfo.environment["GLIDEDROP_HOME"],
       (FileManager.default.fileExists(atPath: "\(env)/apps/macos/Scripts/glidedrop.sh")
        || FileManager.default.fileExists(atPath: "\(env)/glidedrop.sh")) {
        return URL(fileURLWithPath: env)
    }
    // 1. If running inside GlideDrop.app bundle, check Resources
    if let res = Bundle.main.resourceURL,
       (FileManager.default.fileExists(atPath: res.appendingPathComponent("glidedrop.sh").path) ||
        FileManager.default.fileExists(atPath: res.appendingPathComponent("apps/macos/Scripts/glidedrop.sh").path)) {
        return res
    }
    // 2. Check enclosing directory
    let enclosing = Bundle.main.bundleURL.deletingLastPathComponent()
    if FileManager.default.fileExists(atPath: enclosing.appendingPathComponent("apps/macos/Scripts/glidedrop.sh").path) ||
       FileManager.default.fileExists(atPath: enclosing.appendingPathComponent("glidedrop.sh").path) {
        return enclosing
    }
    // 3. Argument 0 walking
    var url = URL(fileURLWithPath: CommandLine.arguments[0]).resolvingSymlinksInPath().deletingLastPathComponent()
    for _ in 0..<6 {
        if FileManager.default.fileExists(atPath: url.appendingPathComponent("apps/macos/Scripts/glidedrop.sh").path) ||
           FileManager.default.fileExists(atPath: url.appendingPathComponent("glidedrop.sh").path) {
            return url
        }
        url.deleteLastPathComponent()
    }
    let pwd = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
    if FileManager.default.fileExists(atPath: pwd.appendingPathComponent("apps/macos/Scripts/glidedrop.sh").path) {
        return pwd
    }
    return FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".glidedrop")
}

let REPO_ROOT = resolveRepoRoot()
let STATE_DIR: URL = {
    if let env = ProcessInfo.processInfo.environment["GLIDEDROP_STATE_DIR"], !env.isEmpty {
        let u = URL(fileURLWithPath: env)
        ensurePrivateStateDir(u)
        return u
    }
    let u = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".glidedrop")
    ensurePrivateStateDir(u)
    return u
}()
let SCRIPT_PATH: String = {
    if let p = Bundle.main.path(forResource: "glidedrop", ofType: "sh"), FileManager.default.fileExists(atPath: p) {
        return p
    }
    if let res = Bundle.main.resourceURL?.appendingPathComponent("glidedrop.sh").path, FileManager.default.fileExists(atPath: res) {
        return res
    }
    let p0 = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".glidedrop/glidedrop.sh").path
    if FileManager.default.fileExists(atPath: p0) { return p0 }
    let p1 = REPO_ROOT.appendingPathComponent("apps/macos/Scripts/glidedrop.sh").path
    if FileManager.default.fileExists(atPath: p1) { return p1 }
    let p2 = REPO_ROOT.appendingPathComponent("glidedrop.sh").path
    if FileManager.default.fileExists(atPath: p2) { return p2 }
    return p1
}()

func resolveTransportBinaryPath() -> String? {
    let fm = FileManager.default
    var candidates: [String] = []
    if let res = Bundle.main.resourceURL?.appendingPathComponent("glidedrop-transport").path {
        candidates.append(res)
    }
    #if DEBUG
    let env = ProcessInfo.processInfo.environment
    if let override = env["GLIDEDROP_TRANSPORT_BIN"], !override.isEmpty {
        return fm.isExecutableFile(atPath: override) ? override : nil
    }
    if let exeDir = Bundle.main.executableURL?.deletingLastPathComponent() {
        candidates.append(exeDir.appendingPathComponent("glidedrop-transport").path)
    }
    candidates.append(STATE_DIR.appendingPathComponent("glidedrop-transport").path)
    candidates.append(REPO_ROOT.appendingPathComponent("packages/glidedrop-core/bin/macos-universal/glidedrop-transport").path)
    candidates.append(REPO_ROOT.appendingPathComponent("target/release/glidedrop-transport").path)
    candidates.append(REPO_ROOT.appendingPathComponent("target/aarch64-apple-darwin/release/glidedrop-transport").path)
    candidates.append(REPO_ROOT.appendingPathComponent("target/x86_64-apple-darwin/release/glidedrop-transport").path)
    #endif
    for cand in candidates where fm.isExecutableFile(atPath: cand) {
        return cand
    }
    return nil
}

// MARK: - In-Process Rust Core C-FFI Loader (`crates/glidedrop-jni/src/ffi.rs`)

typealias GdFfiEventCallback = @convention(c) (UnsafeMutableRawPointer?, UnsafePointer<CChar>?) -> Void

final class GdFfiCallbackBox {
    let handler: (String) -> Void
    init(_ handler: @escaping (String) -> Void) {
        self.handler = handler
    }
}

private func gdFfiTrampoline(_ ctx: UnsafeMutableRawPointer?, _ jsonPtr: UnsafePointer<CChar>?) {
    guard let ctx = ctx, let jsonPtr = jsonPtr else { return }
    let box = Unmanaged<GdFfiCallbackBox>.fromOpaque(ctx).takeUnretainedValue()
    box.handler(String(cString: jsonPtr))
}

final class RustCoreFfi {
    static let shared = RustCoreFfi()

    private typealias FnVersion = @convention(c) () -> UnsafePointer<CChar>?
    private typealias FnFreeString = @convention(c) (UnsafeMutablePointer<CChar>?) -> Void
    private typealias FnFreeBytes = @convention(c) (UnsafeMutablePointer<UInt8>?, Int) -> Void
    private typealias FnCancelCreate = @convention(c) () -> Int64
    private typealias FnCancelSet = @convention(c) (Int64) -> Void
    private typealias FnCancelDestroy = @convention(c) (Int64) -> Void
    private typealias FnMakeCpioHeader = @convention(c) (UInt64, UInt32, UnsafePointer<CChar>?, UInt64, UInt64, UnsafeMutablePointer<Int>?) -> UnsafeMutablePointer<UInt8>?
    private typealias FnW2p2HkdfInfo = @convention(c) (UnsafePointer<CChar>?, UnsafePointer<UInt8>?, Int, UnsafePointer<UInt8>?, Int, UnsafePointer<UInt8>?, Int, UnsafePointer<UInt8>?, Int, UnsafeMutablePointer<Int>?) -> UnsafeMutablePointer<UInt8>?
    private typealias FnHkdfSha256 = @convention(c) (UnsafePointer<UInt8>?, Int, UnsafePointer<UInt8>?, Int, UnsafePointer<UInt8>?, Int, Int, UnsafeMutablePointer<Int>?) -> UnsafeMutablePointer<UInt8>?
    private typealias FnComputeSas = @convention(c) (UnsafePointer<CChar>?, UnsafePointer<CChar>?) -> UnsafeMutablePointer<CChar>?
    private typealias FnDecodeTxtN = @convention(c) (UnsafePointer<CChar>?) -> UnsafeMutablePointer<CChar>?
    private typealias FnDecodeBytes = @convention(c) (UnsafePointer<UInt8>?, Int) -> UnsafeMutablePointer<CChar>?
    private typealias FnGenCertPem = @convention(c) (UnsafePointer<CChar>?, UnsafePointer<CChar>?, UnsafePointer<CChar>?) -> Int32
    private typealias FnExtractDvzip = @convention(c) (UnsafePointer<UInt8>?, Int, UnsafePointer<CChar>?, UInt64, UnsafePointer<CChar>?) -> UnsafeMutablePointer<CChar>?
    private typealias FnLsDiscover = @convention(c) (UInt64, UnsafePointer<CChar>?, GdFfiEventCallback?, UnsafeMutableRawPointer?) -> Int32
    private typealias FnServeStart = @convention(c) (UnsafePointer<CChar>?, GdFfiEventCallback?, UnsafeMutableRawPointer?) -> Int64
    private typealias FnServeDecision = @convention(c) (Int64, UnsafePointer<CChar>?, Int32) -> Int32
    private typealias FnServeCancel = @convention(c) (Int64) -> Int32
    private typealias FnServeStop = @convention(c) (Int64) -> Void
    private typealias FnInteropSend = @convention(c) (UnsafePointer<CChar>?, Int64, GdFfiEventCallback?, UnsafeMutableRawPointer?) -> UnsafeMutablePointer<CChar>?
    private typealias FnBsStart = @convention(c) (UnsafePointer<CChar>?, GdFfiEventCallback?, UnsafeMutableRawPointer?) -> Int64
    private typealias FnBsStop = @convention(c) (Int64) -> Void
    private typealias FnBrCreate = @convention(c) (GdFfiEventCallback?, UnsafeMutableRawPointer?) -> Int64
    private typealias FnBrOpenLink = @convention(c) (Int64, UnsafePointer<CChar>?, UnsafePointer<CChar>?, Int32) -> Int32
    private typealias FnBrConfirmRelay = @convention(c) (Int64) -> Void
    private typealias FnBrSubmitPin = @convention(c) (Int64, UnsafePointer<CChar>?) -> Void
    private typealias FnBrDownload = @convention(c) (Int64, UInt32, Int32, UnsafePointer<CChar>?) -> Void
    private typealias FnBrCancel = @convention(c) (Int64) -> Void
    private typealias FnBrClose = @convention(c) (Int64) -> Void
    private typealias FnFsRoots = @convention(c) () -> UnsafeMutablePointer<CChar>?
    private typealias FnFsListDir = @convention(c) (UnsafePointer<CChar>?) -> UnsafeMutablePointer<CChar>?
    private typealias FnFsSearch = @convention(c) (UnsafePointer<CChar>?, Int64, GdFfiEventCallback?, UnsafeMutableRawPointer?) -> UnsafeMutablePointer<CChar>?
    private typealias FnFsDetails = @convention(c) (UnsafePointer<CChar>?) -> UnsafeMutablePointer<CChar>?
    private typealias FnFsFolderSize = @convention(c) (UnsafePointer<CChar>?, Int64, GdFfiEventCallback?, UnsafeMutableRawPointer?) -> UnsafeMutablePointer<CChar>?
    private typealias FnFsMkdir = @convention(c) (UnsafePointer<CChar>?) -> UnsafeMutablePointer<CChar>?
    private typealias FnFsRename = @convention(c) (UnsafePointer<CChar>?, UnsafePointer<CChar>?, Int32) -> UnsafeMutablePointer<CChar>?
    private typealias FnFsDelete = @convention(c) (UnsafePointer<CChar>?, Int32) -> UnsafeMutablePointer<CChar>?

    private var dlHandle: UnsafeMutableRawPointer? = nil
    private var fnVersion: FnVersion? = nil
    private var fnFreeString: FnFreeString? = nil
    private var fnFreeBytes: FnFreeBytes? = nil
    private var fnCancelCreate: FnCancelCreate? = nil
    private var fnCancelSet: FnCancelSet? = nil
    private var fnCancelDestroy: FnCancelDestroy? = nil
    private var fnMakeCpioHeader: FnMakeCpioHeader? = nil
    private var fnW2p2HkdfInfo: FnW2p2HkdfInfo? = nil
    private var fnHkdfSha256: FnHkdfSha256? = nil
    private var fnComputeSas: FnComputeSas? = nil
    private var fnDecodeTxtN: FnDecodeTxtN? = nil
    private var fnDecodeBytes: FnDecodeBytes? = nil
    private var fnGenCertPem: FnGenCertPem? = nil
    private var fnExtractDvzip: FnExtractDvzip? = nil
    private var fnLsDiscover: FnLsDiscover? = nil
    private var fnServeStart: FnServeStart? = nil
    private var fnServeDecision: FnServeDecision? = nil
    private var fnServeCancel: FnServeCancel? = nil
    private var fnServeStop: FnServeStop? = nil
    private var fnInteropSend: FnInteropSend? = nil
    private var fnBsStart: FnBsStart? = nil
    private var fnBsStop: FnBsStop? = nil
    private var fnBrCreate: FnBrCreate? = nil
    private var fnBrOpenLink: FnBrOpenLink? = nil
    private var fnBrConfirmRelay: FnBrConfirmRelay? = nil
    private var fnBrSubmitPin: FnBrSubmitPin? = nil
    private var fnBrDownload: FnBrDownload? = nil
    private var fnBrCancel: FnBrCancel? = nil
    private var fnBrClose: FnBrClose? = nil
    private var fnFsRoots: FnFsRoots? = nil
    private var fnFsListDir: FnFsListDir? = nil
    private var fnFsSearch: FnFsSearch? = nil
    private var fnFsDetails: FnFsDetails? = nil
    private var fnFsFolderSize: FnFsFolderSize? = nil
    private var fnFsMkdir: FnFsMkdir? = nil
    private var fnFsRename: FnFsRename? = nil
    private var fnFsDelete: FnFsDelete? = nil

    private let cbLock = NSLock()
    private var serveBoxes: [Int64: Unmanaged<GdFfiCallbackBox>] = [:]
    private var bsBoxes: [Int64: Unmanaged<GdFfiCallbackBox>] = [:]
    private var brBoxes: [Int64: Unmanaged<GdFfiCallbackBox>] = [:]

    var isLoaded: Bool { dlHandle != nil && fnVersion != nil }

    var version: String? {
        guard let fn = fnVersion, let ptr = fn() else { return nil }
        return String(cString: ptr)
    }

    static func resolveDylibPath() -> String? {
        let fm = FileManager.default
        var cands: [String] = []
        if let res = Bundle.main.resourceURL {
            cands.append(res.appendingPathComponent("libglidedrop_core.dylib").path)
        }
        #if DEBUG
        let env = ProcessInfo.processInfo.environment
        for key in ["GLIDEDROP_FFI_LIB", "GLIDEDROP_JNI_LIB"] {
            if let ov = env[key], !ov.isEmpty, fm.isReadableFile(atPath: ov) {
                return ov
            }
        }
        if let res = Bundle.main.resourceURL {
            cands.append(res.appendingPathComponent("libglidedrop_jni.dylib").path)
        }
        if let exeDir = Bundle.main.executableURL?.deletingLastPathComponent() {
            cands.append(exeDir.appendingPathComponent("libglidedrop_core.dylib").path)
        }
        cands.append(STATE_DIR.appendingPathComponent("libglidedrop_core.dylib").path)
        cands.append(REPO_ROOT.appendingPathComponent("packages/glidedrop-core/jni/darwin/libglidedrop_jni.dylib").path)
        cands.append(REPO_ROOT.appendingPathComponent("target/release/libglidedrop_jni.dylib").path)
        cands.append(REPO_ROOT.appendingPathComponent("target/aarch64-apple-darwin/release/libglidedrop_jni.dylib").path)
        cands.append(REPO_ROOT.appendingPathComponent("target/x86_64-apple-darwin/release/libglidedrop_jni.dylib").path)
        cands.append(REPO_ROOT.appendingPathComponent("target/debug/libglidedrop_jni.dylib").path)
        #endif
        return cands.first { fm.isReadableFile(atPath: $0) }
    }

    private init() {
        guard let path = Self.resolveDylibPath(),
              let h = dlopen(path, RTLD_NOW | RTLD_LOCAL) else { return }
        func sym<T>(_ name: String, as type: T.Type) -> T? {
            guard let p = dlsym(h, name) else { return nil }
            return unsafeBitCast(p, to: type)
        }
        guard let ver = sym("gd_ffi_version", as: FnVersion.self),
              let freeS = sym("gd_ffi_free_string", as: FnFreeString.self),
              let freeB = sym("gd_ffi_free_bytes", as: FnFreeBytes.self) else {
            dlclose(h)
            return
        }
        self.dlHandle = h
        self.fnVersion = ver
        self.fnFreeString = freeS
        self.fnFreeBytes = freeB
        self.fnCancelCreate = sym("gd_ffi_cancel_create", as: FnCancelCreate.self)
        self.fnCancelSet = sym("gd_ffi_cancel_set", as: FnCancelSet.self)
        self.fnCancelDestroy = sym("gd_ffi_cancel_destroy", as: FnCancelDestroy.self)
        self.fnMakeCpioHeader = sym("gd_ffi_make_cpio_header", as: FnMakeCpioHeader.self)
        self.fnW2p2HkdfInfo = sym("gd_ffi_w2p2_hkdf_info", as: FnW2p2HkdfInfo.self)
        self.fnHkdfSha256 = sym("gd_ffi_hkdf_sha256", as: FnHkdfSha256.self)
        self.fnComputeSas = sym("gd_ffi_compute_sas_code", as: FnComputeSas.self)
        self.fnDecodeTxtN = sym("gd_ffi_quickshare_decode_txt_n", as: FnDecodeTxtN.self)
        self.fnDecodeBytes = sym("gd_ffi_quickshare_decode_bytes", as: FnDecodeBytes.self)
        self.fnGenCertPem = sym("gd_ffi_generate_self_signed_cert_pem", as: FnGenCertPem.self)
        self.fnExtractDvzip = sym("gd_ffi_extract_dvzip_memory", as: FnExtractDvzip.self)
        self.fnLsDiscover = sym("gd_ffi_localsend_discover", as: FnLsDiscover.self)
        self.fnServeStart = sym("gd_ffi_interop_serve_start", as: FnServeStart.self)
        self.fnServeDecision = sym("gd_ffi_interop_serve_decision", as: FnServeDecision.self)
        self.fnServeCancel = sym("gd_ffi_interop_serve_cancel", as: FnServeCancel.self)
        self.fnServeStop = sym("gd_ffi_interop_serve_stop", as: FnServeStop.self)
        self.fnInteropSend = sym("gd_ffi_interop_send", as: FnInteropSend.self)
        self.fnBsStart = sym("gd_ffi_browsershare_start", as: FnBsStart.self)
        self.fnBsStop = sym("gd_ffi_browsershare_stop", as: FnBsStop.self)
        self.fnBrCreate = sym("gd_ffi_browserreceive_create", as: FnBrCreate.self)
        self.fnBrOpenLink = sym("gd_ffi_browserreceive_open_link", as: FnBrOpenLink.self)
        self.fnBrConfirmRelay = sym("gd_ffi_browserreceive_confirm_custom_relay", as: FnBrConfirmRelay.self)
        self.fnBrSubmitPin = sym("gd_ffi_browserreceive_submit_pin", as: FnBrSubmitPin.self)
        self.fnBrDownload = sym("gd_ffi_browserreceive_download", as: FnBrDownload.self)
        self.fnBrCancel = sym("gd_ffi_browserreceive_cancel", as: FnBrCancel.self)
        self.fnBrClose = sym("gd_ffi_browserreceive_close", as: FnBrClose.self)
        self.fnFsRoots = sym("gd_ffi_fs_roots", as: FnFsRoots.self)
        self.fnFsListDir = sym("gd_ffi_fs_list_dir", as: FnFsListDir.self)
        self.fnFsSearch = sym("gd_ffi_fs_search", as: FnFsSearch.self)
        self.fnFsDetails = sym("gd_ffi_fs_details", as: FnFsDetails.self)
        self.fnFsFolderSize = sym("gd_ffi_fs_folder_size", as: FnFsFolderSize.self)
        self.fnFsMkdir = sym("gd_ffi_fs_mkdir", as: FnFsMkdir.self)
        self.fnFsRename = sym("gd_ffi_fs_rename", as: FnFsRename.self)
        self.fnFsDelete = sym("gd_ffi_fs_delete", as: FnFsDelete.self)
    }

    private func takeString(_ ptr: UnsafeMutablePointer<CChar>?) -> String? {
        guard let ptr = ptr else { return nil }
        defer { fnFreeString?(ptr) }
        return String(cString: ptr)
    }

    private func takeBytes(_ ptr: UnsafeMutablePointer<UInt8>?, _ len: Int) -> Data? {
        guard let ptr = ptr, len > 0 else { return nil }
        defer { fnFreeBytes?(ptr, len) }
        return Data(bytes: ptr, count: len)
    }

    func cancelCreate() -> Int64 { fnCancelCreate?() ?? 0 }
    func cancelSet(_ handle: Int64) { if handle > 0 { fnCancelSet?(handle) } }
    func cancelDestroy(_ handle: Int64) { if handle > 0 { fnCancelDestroy?(handle) } }

    func makeCpioHeader(ino: UInt64, mode: UInt32, name: String, size: UInt64, mtime: UInt64) -> Data? {
        guard let fn = fnMakeCpioHeader else { return nil }
        var outLen = 0
        return name.withCString { cName in
            takeBytes(fn(ino, mode, cName, size, mtime, &outLen), outLen)
        }
    }

    func w2p2HkdfInfo(label: String, initiatorPubDer: Data, responderPubDer: Data, initiatorFp: Data, responderFp: Data) -> Data? {
        guard let fn = fnW2p2HkdfInfo else { return nil }
        var outLen = 0
        return label.withCString { cLabel in
            initiatorPubDer.withUnsafeBytes { ip in
                responderPubDer.withUnsafeBytes { rp in
                    initiatorFp.withUnsafeBytes { ifp in
                        responderFp.withUnsafeBytes { rfp in
                            takeBytes(
                                fn(
                                    cLabel,
                                    ip.baseAddress?.assumingMemoryBound(to: UInt8.self), ip.count,
                                    rp.baseAddress?.assumingMemoryBound(to: UInt8.self), rp.count,
                                    ifp.baseAddress?.assumingMemoryBound(to: UInt8.self), ifp.count,
                                    rfp.baseAddress?.assumingMemoryBound(to: UInt8.self), rfp.count,
                                    &outLen
                                ),
                                outLen
                            )
                        }
                    }
                }
            }
        }
    }

    func hkdfSha256(ikm: Data, salt: Data, info: Data, length: Int) -> Data? {
        guard let fn = fnHkdfSha256, length > 0 else { return nil }
        var outLen = 0
        return ikm.withUnsafeBytes { ikmBuf in
            salt.withUnsafeBytes { saltBuf in
                info.withUnsafeBytes { infoBuf in
                    takeBytes(
                        fn(
                            ikmBuf.baseAddress?.assumingMemoryBound(to: UInt8.self), ikmBuf.count,
                            saltBuf.baseAddress?.assumingMemoryBound(to: UInt8.self), saltBuf.count,
                            infoBuf.baseAddress?.assumingMemoryBound(to: UInt8.self), infoBuf.count,
                            length,
                            &outLen
                        ),
                        outLen
                    )
                }
            }
        }
    }

    func computeSasCode(fpA: String, fpB: String) -> String? {
        guard let fn = fnComputeSas else { return nil }
        return fpA.withCString { a in
            fpB.withCString { b in
                takeString(fn(a, b))
            }
        }
    }

    func decodeQuickShareTxtN(_ raw: String) -> [String: Any]? {
        guard let fn = fnDecodeTxtN,
              let json = raw.withCString({ takeString(fn($0)) }),
              let data = json.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    func decodeQuickShareBytes(_ raw: Data) -> [String: Any]? {
        guard let fn = fnDecodeBytes, !raw.isEmpty else { return nil }
        let jsonOpt = raw.withUnsafeBytes { buf in
            takeString(fn(buf.baseAddress?.assumingMemoryBound(to: UInt8.self), buf.count))
        }
        guard let json = jsonOpt, let data = json.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    func generateSelfSignedCertPem(commonName: String, certPath: String, keyPath: String) -> Bool {
        guard let fn = fnGenCertPem else { return false }
        return commonName.withCString { cn in
            certPath.withCString { cp in
                keyPath.withCString { kp in
                    fn(cn, cp, kp) == 0
                }
            }
        }
    }

    func extractDvzipMemory(archiveData: Data, destDir: String, maxBytes: UInt64, manifestJson: String) -> [String]? {
        guard let fn = fnExtractDvzip, !archiveData.isEmpty else { return nil }
        let outOpt: String? = archiveData.withUnsafeBytes { buf in
            destDir.withCString { cDest in
                manifestJson.withCString { cMan in
                    takeString(
                        fn(
                            buf.baseAddress?.assumingMemoryBound(to: UInt8.self),
                            buf.count,
                            cDest,
                            maxBytes,
                            cMan
                        )
                    )
                }
            }
        }
        guard let out = outOpt else { return nil }
        return out.split(separator: "\n").map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
    }

    func localsendDiscover(timeoutMs: UInt64, alias: String, onEvent: @escaping (String) -> Void) -> Bool {
        guard let fn = fnLsDiscover else { return false }
        let box = GdFfiCallbackBox(onEvent)
        return withExtendedLifetime(box) {
            let ptr = Unmanaged.passUnretained(box).toOpaque()
            return alias.withCString { fn(timeoutMs, $0, gdFfiTrampoline, ptr) == 0 }
        }
    }

    func interopServeStart(configJson: String, onEvent: @escaping (String) -> Void) -> Int64 {
        guard let fn = fnServeStart else { return 0 }
        let box = Unmanaged.passRetained(GdFfiCallbackBox(onEvent))
        let h = configJson.withCString { fn($0, gdFfiTrampoline, box.toOpaque()) }
        if h > 0 {
            cbLock.lock()
            serveBoxes[h] = box
            cbLock.unlock()
        } else {
            box.release()
        }
        return h
    }

    func interopServeDecision(handle: Int64, sessionId: String, accept: Bool) {
        guard handle > 0, let fn = fnServeDecision else { return }
        sessionId.withCString { _ = fn(handle, $0, accept ? 1 : 0) }
    }

    func interopServeCancel(handle: Int64) -> Int32 {
        guard handle > 0, let fn = fnServeCancel else { return -1 }
        return fn(handle)
    }

    func interopServeStop(handle: Int64) {
        guard handle > 0 else { return }
        fnServeStop?(handle)
        cbLock.lock()
        let box = serveBoxes.removeValue(forKey: handle)
        cbLock.unlock()
        box?.release()
    }

    func interopSend(configJson: String, cancelHandle: Int64, onEvent: @escaping (String) -> Void) -> String? {
        guard let fn = fnInteropSend else { return nil }
        let box = GdFfiCallbackBox(onEvent)
        return withExtendedLifetime(box) {
            let ptr = Unmanaged.passUnretained(box).toOpaque()
            return configJson.withCString { takeString(fn($0, cancelHandle, gdFfiTrampoline, ptr)) }
        }
    }

    func browserShareStart(configJson: String, onEvent: @escaping (String) -> Void) -> Int64 {
        guard let fn = fnBsStart else { return 0 }
        let box = Unmanaged.passRetained(GdFfiCallbackBox(onEvent))
        let h = configJson.withCString { fn($0, gdFfiTrampoline, box.toOpaque()) }
        if h > 0 {
            cbLock.lock()
            bsBoxes[h] = box
            cbLock.unlock()
        } else {
            box.release()
        }
        return h
    }

    func browserShareStop(handle: Int64) {
        guard handle > 0 else { return }
        fnBsStop?(handle)
        cbLock.lock()
        let box = bsBoxes.removeValue(forKey: handle)
        cbLock.unlock()
        box?.release()
    }

    func browserReceiveCreate(onEvent: @escaping (String) -> Void) -> Int64 {
        guard let fn = fnBrCreate else { return 0 }
        let box = Unmanaged.passRetained(GdFfiCallbackBox(onEvent))
        let h = fn(gdFfiTrampoline, box.toOpaque())
        if h > 0 {
            cbLock.lock()
            brBoxes[h] = box
            cbLock.unlock()
        } else {
            box.release()
        }
        return h
    }

    func browserReceiveOpenLink(handle: Int64, rawUrl: String, trustedRelay: String, allowLoopback: Bool) -> Bool {
        guard handle > 0, let fn = fnBrOpenLink else { return false }
        return rawUrl.withCString { u in
            trustedRelay.withCString { r in
                fn(handle, u, r, allowLoopback ? 1 : 0) != 0
            }
        }
    }

    func browserReceiveConfirmCustomRelay(handle: Int64) {
        if handle > 0 { fnBrConfirmRelay?(handle) }
    }

    func browserReceiveSubmitPin(handle: Int64, pin: String) {
        guard handle > 0, let fn = fnBrSubmitPin else { return }
        pin.withCString { fn(handle, $0) }
    }

    func browserReceiveDownload(handle: Int64, fileIndex: Int, downloadAll: Bool, downloadsDir: String) {
        guard handle > 0, let fn = fnBrDownload else { return }
        downloadsDir.withCString { fn(handle, UInt32(max(0, fileIndex)), downloadAll ? 1 : 0, $0) }
    }

    func browserReceiveCancel(handle: Int64) {
        if handle > 0 { fnBrCancel?(handle) }
    }

    func browserReceiveClose(handle: Int64) {
        guard handle > 0 else { return }
        fnBrClose?(handle)
        cbLock.lock()
        let box = brBoxes.removeValue(forKey: handle)
        cbLock.unlock()
        box?.release()
    }

    func fsRoots() -> String? {
        guard let fn = fnFsRoots else { return nil }
        return takeString(fn())
    }

    func fsListDir(requestJson: String) -> String? {
        guard let fn = fnFsListDir else { return nil }
        return requestJson.withCString { takeString(fn($0)) }
    }

    func fsSearch(requestJson: String, cancelHandle: Int64, onEvent: @escaping (String) -> Void) -> String? {
        guard let fn = fnFsSearch else { return nil }
        let box = GdFfiCallbackBox(onEvent)
        return withExtendedLifetime(box) {
            let ptr = Unmanaged.passUnretained(box).toOpaque()
            return requestJson.withCString { takeString(fn($0, cancelHandle, gdFfiTrampoline, ptr)) }
        }
    }

    func fsDetails(path: String) -> String? {
        guard let fn = fnFsDetails else { return nil }
        return path.withCString { takeString(fn($0)) }
    }

    func fsFolderSize(path: String, cancelHandle: Int64, onEvent: @escaping (String) -> Void) -> String? {
        guard let fn = fnFsFolderSize else { return nil }
        let box = GdFfiCallbackBox(onEvent)
        return withExtendedLifetime(box) {
            let ptr = Unmanaged.passUnretained(box).toOpaque()
            return path.withCString { takeString(fn($0, cancelHandle, gdFfiTrampoline, ptr)) }
        }
    }

    func fsMkdir(path: String) -> String? {
        guard let fn = fnFsMkdir else { return nil }
        return path.withCString { takeString(fn($0)) }
    }

    func fsRename(fromPath: String, toPath: String, overwrite: Bool) -> String? {
        guard let fn = fnFsRename else { return nil }
        return fromPath.withCString { f in
            toPath.withCString { t in
                takeString(fn(f, t, overwrite ? 1 : 0))
            }
        }
    }

    func fsDelete(path: String, useTrash: Bool) -> String? {
        guard let fn = fnFsDelete else { return nil }
        return path.withCString { takeString(fn($0, useTrash ? 1 : 0)) }
    }
}

func runProcessCapture(_ executablePath: String, _ arguments: [String]) -> (Int32, String) {
    let p = Process()
    let pipe = Pipe()
    p.executableURL = URL(fileURLWithPath: executablePath)
    p.arguments = arguments
    p.standardOutput = pipe
    p.standardError = FileHandle.nullDevice
    guard (try? p.run()) != nil else {
        try? pipe.fileHandleForWriting.close()
        try? pipe.fileHandleForReading.close()
        return (-1, "")
    }
    try? pipe.fileHandleForWriting.close()
    let data = pipe.fileHandleForReading.readDataToEndOfFile()
    try? pipe.fileHandleForReading.close()
    p.waitUntilExit()
    return (p.terminationStatus, String(data: data, encoding: .utf8) ?? "")
}

func hasFreshRxInProgressMarker(at rxLock: URL) -> Bool {
    guard FileManager.default.fileExists(atPath: rxLock.path) else { return false }
    let now = Date().timeIntervalSince1970
    if let attrs = try? FileManager.default.attributesOfItem(atPath: rxLock.path),
       let mtime = attrs[.modificationDate] as? Date,
       now - mtime.timeIntervalSince1970 < 30.0 {
        return true
    }
    if let content = try? String(contentsOf: rxLock, encoding: .utf8) {
        let parts = content.split(separator: "\t")
        if parts.count >= 3, let ts = Double(parts[2]), now - ts < 30.0 {
            return true
        }
    }
    return false
}

func hasActiveTcpReceiverConnection() -> Bool {
    if isTransferCancelled() {
        return false
    }
    return hasFreshRxInProgressMarker(at: STATE_DIR.appendingPathComponent("rx_in_progress.lock"))
}

func formatByteSize(_ bytes: Int64) -> String {
    if bytes <= 0 { return "0 B" }
    let kb = 1024.0
    let mb = kb * 1024.0
    let gb = mb * 1024.0
    let d = Double(bytes)
    if d >= gb { return String(format: "%.2f GB", d / gb) }
    if d >= mb { return String(format: "%.1f MB", d / mb) }
    if d >= kb { return String(format: "%.1f KB", d / kb) }
    return "\(bytes) B"
}

func formatTransferSpeed(_ bps: Int64) -> String {
    if bps <= 0 { return "0 Mbps" }
    let bitsPerSec = Double(bps) * 8.0
    let kbps = 1_000.0
    let mbps = 1_000_000.0
    let gbps = 1_000_000_000.0
    if bitsPerSec >= gbps { return String(format: "%.2f Gbps", bitsPerSec / gbps) }
    if bitsPerSec >= mbps { return String(format: "%.1f Mbps", bitsPerSec / mbps) }
    if bitsPerSec >= kbps { return String(format: "%.1f Kbps", bitsPerSec / kbps) }
    return "\(Int64(bitsPerSec)) bps"
}

func formatMacDuration(_ seconds: Int64) -> String {
    if seconds <= 0 { return "" }
    if seconds < 60 { return "\(seconds)s" }
    if seconds < 3600 {
        let m = seconds / 60
        let s = seconds % 60
        return s == 0 ? "\(m)m" : "\(m)m \(s)s"
    }
    let h = seconds / 3600
    let m = (seconds % 3600) / 60
    return m == 0 ? "\(h)h" : "\(h)h \(m)m"
}

func writeProgressJson(
    active: Bool,
    direction: String = "",
    fileName: String = "",
    fileCount: Int = 1,
    doneBytes: Int64 = 0,
    totalBytes: Int64 = 0,
    speedBps: Int64 = 0,
    etaSeconds: Int64 = 0,
    percent: Int = 0,
    phase: String = "",
    peerName: String = "",
    isConnecting: Bool = false
) {
    let pf = STATE_DIR.appendingPathComponent("transfer_progress.json")
    if !active {
        try? FileManager.default.removeItem(at: pf)
        return
    }
    let dict: [String: Any] = [
        "active": true,
        "direction": direction,
        "fileName": fileName,
        "fileCount": fileCount,
        "doneBytes": doneBytes,
        "totalBytes": totalBytes,
        "speedBps": speedBps,
        "etaSeconds": etaSeconds,
        "percent": percent,
        "phase": phase,
        "peerName": peerName,
        "isConnecting": isConnecting,
        "updatedAt": Date().timeIntervalSince1970
    ]
    if let data = try? JSONSerialization.data(withJSONObject: dict, options: []) {
        ensurePrivateStateDir(STATE_DIR)
        writeAtomicPrivateFile(data: data, to: pf)
    }
}

func sanitizeHistoryField(_ raw: String) -> String {
    var scalars = String.UnicodeScalarView()
    scalars.reserveCapacity(raw.unicodeScalars.count)
    for scalar in raw.unicodeScalars {
        if scalar.value < 0x20 || (0x7F...0x9F).contains(scalar.value) {
            scalars.append(" ")
        } else if scalar.properties.generalCategory == .format {
            continue
        } else {
            scalars.append(scalar)
        }
    }
    return String(scalars)
        .replacingOccurrences(of: "\t", with: " ")
        .replacingOccurrences(of: "\n", with: " ")
        .replacingOccurrences(of: "\r", with: " ")
        .trimmingCharacters(in: .whitespacesAndNewlines)
}

func parseSafeExternalWebUrl(_ raw: String) -> URL? {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty,
          trimmed.count <= 4096,
          !trimmed.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F || CharacterSet.whitespacesAndNewlines.contains($0) }),
          let comps = URLComponents(string: trimmed),
          comps.user == nil,
          comps.password == nil,
          let u = URL(string: trimmed),
          u.user == nil,
          u.password == nil,
          let scheme = u.scheme?.lowercased(),
          (scheme == "http" || scheme == "https"),
          let host = u.host, !host.isEmpty else {
        return nil
    }
    return u
}

private let verifiedPidCmdLock = NSLock()
private var verifiedPidCmdCache: [Int32: (cmd: String, checkedAt: TimeInterval)] = [:]

private func readProcessCommandViaSysctl(_ pid: Int32) -> String? {
    var mib: [Int32] = [CTL_KERN, KERN_PROCARGS2, pid]
    var size: size_t = 0
    guard Darwin.sysctl(&mib, u_int(mib.count), nil, &size, nil, 0) == 0,
          size > MemoryLayout<Int32>.size,
          size <= 256 * 1024 else {
        return nil
    }
    var buf = [UInt8](repeating: 0, count: size)
    guard Darwin.sysctl(&mib, u_int(mib.count), &buf, &size, nil, 0) == 0,
          size > MemoryLayout<Int32>.size else {
        return nil
    }
    let argc: Int32 = buf.withUnsafeBytes { raw in
        raw.load(as: Int32.self)
    }
    guard argc > 0 else { return nil }
    var idx = MemoryLayout<Int32>.size
    // Skip exec_path C-string
    while idx < size && buf[idx] != 0 { idx += 1 }
    // Skip trailing NUL padding between exec_path and argv[0]
    while idx < size && buf[idx] == 0 { idx += 1 }
    var args: [String] = []
    args.reserveCapacity(Int(min(argc, 64)))
    for _ in 0..<argc {
        guard idx < size else { break }
        let start = idx
        while idx < size && buf[idx] != 0 { idx += 1 }
        if idx > start,
           let arg = String(bytes: buf[start..<idx], encoding: .utf8) {
            args.append(arg)
        }
        idx += 1
    }
    guard !args.isEmpty else { return nil }
    return args.joined(separator: " ")
}

private func resolveProcessCommandCached(_ pid: Int32) -> String? {
    guard pid > 1 else { return nil }
    guard kill(pid, 0) == 0 else {
        verifiedPidCmdLock.lock()
        verifiedPidCmdCache.removeValue(forKey: pid)
        verifiedPidCmdLock.unlock()
        return nil
    }
    let now = Date().timeIntervalSince1970
    verifiedPidCmdLock.lock()
    if let cached = verifiedPidCmdCache[pid], (now - cached.checkedAt) < 30.0 {
        verifiedPidCmdLock.unlock()
        return cached.cmd
    }
    verifiedPidCmdLock.unlock()

    let cmd: String
    if let sysctlCmd = readProcessCommandViaSysctl(pid), !sysctlCmd.isEmpty {
        cmd = sysctlCmd
    } else {
        let (rc, out) = runProcessCapture("/bin/ps", ["-p", "\(pid)", "-o", "command="])
        guard rc == 0 else { return nil }
        let trimmed = out.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        cmd = trimmed
    }

    verifiedPidCmdLock.lock()
    if verifiedPidCmdCache.count > 64 { verifiedPidCmdCache.removeAll() }
    verifiedPidCmdCache[pid] = (cmd, now)
    verifiedPidCmdLock.unlock()
    return cmd
}

func isVerifiedGlideDropPid(_ pid: Int32, matchingAny substrings: [String]) -> Bool {
    guard pid > 1 else { return false }
    var pathBuf = [CChar](repeating: 0, count: Int(4 * MAXPATHLEN))
    let pathLen = Darwin.proc_pidpath(pid, &pathBuf, UInt32(pathBuf.count))
    if pathLen > 0 {
        let exePath = String(cString: pathBuf)
        if substrings.contains(where: { exePath.contains($0) }) {
            return true
        }
    }
    guard let cmd = resolveProcessCommandCached(pid) else { return false }
    return substrings.contains { cmd.contains($0) }
}

func isVerifiedGlideDropPid(_ pid: Int32, matchingAll requiredSubstrings: [String]) -> Bool {
    guard pid > 1, !requiredSubstrings.isEmpty else { return false }
    guard let cmd = resolveProcessCommandCached(pid) else { return false }
    return requiredSubstrings.allSatisfy { cmd.contains($0) }
}

func isPidFileProcessAlive(_ file: String, matchingAny substrings: [String], stateDir: URL = STATE_DIR) -> Bool {
    let p = stateDir.appendingPathComponent(file)
    guard let s = try? String(contentsOf: p, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
          let pid = Int32(s), pid > 1 else { return false }
    guard kill(pid, 0) == 0 else { return false }
    return isVerifiedGlideDropPid(pid, matchingAny: substrings)
}

func isPidFileProcessAlive(_ file: String, matchingAll requiredSubstrings: [String], stateDir: URL = STATE_DIR) -> Bool {
    let p = stateDir.appendingPathComponent(file)
    guard let s = try? String(contentsOf: p, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
          let pid = Int32(s), pid > 1 else { return false }
    guard kill(pid, 0) == 0 else { return false }
    return isVerifiedGlideDropPid(pid, matchingAll: requiredSubstrings)
}

func appendReceivedLog(kind: String, value: String, sizeBytes: Int64 = 0, direction: String = "received", peerName: String = "Nearby Peer") {
    ensurePrivateStateDir(STATE_DIR)
    let rxLog = STATE_DIR.appendingPathComponent("received.log")
    let cleanKind = sanitizeHistoryField(kind)
    let cleanVal = sanitizeHistoryField(value)
    let cleanDir = sanitizeHistoryField(direction)
    let cleanPeer = sanitizeHistoryField(peerName).isEmpty ? "Nearby Peer" : sanitizeHistoryField(peerName)
    let line = "\(Int(Date().timeIntervalSince1970))\t\(cleanKind)\t\(cleanVal)\t\(sizeBytes)\t\(cleanDir)\t\(cleanPeer)\n"
    if let data = line.data(using: .utf8) {
        let fd = Darwin.open(rxLog.path, O_WRONLY | O_CREAT | O_APPEND | O_NOFOLLOW, 0o600)
        if fd >= 0 {
            data.withUnsafeBytes { rawBuf in
                guard let base = rawBuf.baseAddress else { return }
                var written = 0
                while written < rawBuf.count {
                    let n = Darwin.write(fd, base.advanced(by: written), rawBuf.count - written)
                    if n <= 0 {
                        if n < 0 && errno == EINTR { continue }
                        break
                    }
                    written += n
                }
            }
            _ = fchmod(fd, 0o600)
            Darwin.close(fd)
        }
    }
}

struct MacDiscoveredPeer: Identifiable, Equatable {
    let id: String
    let name: String
    let transport: String
    let address: String
    let psm: Int
    let rssi: Int
    var lastSeen: TimeInterval
    let usbSerial: String?
    let usbHost: String?
    let usbPort: Int
    let usbInterface: String?
    let usbBlockedHint: String?
    let lanHost: String?
    let lanPort: Int
    let lanDiscoveredVia: String
    let tlsFingerprint: String?
    let platform: String?
    let p2pCapable: Bool
    let desktopPeerId: String?
    let blePeerId: String?
    let usbPeerId: String?
    let protocolFamily: MacPeerProtocolFamily
    let interopBadge: String?
    let localSendPort: Int
    let localSendHttps: Bool
    let localSendFingerprint: String?
    let quickSharePort: Int

    init(
        id: String,
        name: String,
        transport: String,
        address: String,
        psm: Int,
        rssi: Int,
        lastSeen: TimeInterval,
        usbSerial: String? = nil,
        usbHost: String? = nil,
        usbPort: Int = 0,
        usbInterface: String? = nil,
        usbBlockedHint: String? = nil,
        lanHost: String? = nil,
        lanPort: Int = 0,
        lanDiscoveredVia: String = "",
        tlsFingerprint: String? = nil,
        platform: String? = nil,
        p2pCapable: Bool = false,
        desktopPeerId: String? = nil,
        blePeerId: String? = nil,
        usbPeerId: String? = nil,
        protocolFamily: MacPeerProtocolFamily = .glideDrop,
        interopBadge: String? = nil,
        localSendPort: Int = 0,
        localSendHttps: Bool = false,
        localSendFingerprint: String? = nil,
        quickSharePort: Int = 0
    ) {
        self.id = id
        self.name = name
        self.transport = transport
        self.address = address
        self.psm = psm
        self.rssi = rssi
        self.lastSeen = lastSeen
        self.usbSerial = usbSerial
        self.usbHost = usbHost
        self.usbPort = usbPort
        self.usbInterface = usbInterface
        self.usbBlockedHint = usbBlockedHint
        self.lanHost = lanHost
        self.lanPort = lanPort
        self.lanDiscoveredVia = lanDiscoveredVia
        self.tlsFingerprint = tlsFingerprint
        self.platform = platform
        self.p2pCapable = p2pCapable
        self.desktopPeerId = desktopPeerId
        self.blePeerId = blePeerId
        self.usbPeerId = usbPeerId
        self.protocolFamily = protocolFamily
        self.interopBadge = interopBadge
        self.localSendPort = localSendPort
        self.localSendHttps = localSendHttps
        self.localSendFingerprint = localSendFingerprint
        self.quickSharePort = quickSharePort
    }

    static func == (lhs: MacDiscoveredPeer, rhs: MacDiscoveredPeer) -> Bool {
        lhs.id == rhs.id &&
        lhs.name == rhs.name &&
        lhs.transport == rhs.transport &&
        lhs.address == rhs.address &&
        lhs.psm == rhs.psm &&
        lhs.rssi == rhs.rssi &&
        lhs.usbSerial == rhs.usbSerial &&
        lhs.usbHost == rhs.usbHost &&
        lhs.usbPort == rhs.usbPort &&
        lhs.usbInterface == rhs.usbInterface &&
        lhs.usbBlockedHint == rhs.usbBlockedHint &&
        lhs.lanHost == rhs.lanHost &&
        lhs.lanPort == rhs.lanPort &&
        lhs.lanDiscoveredVia == rhs.lanDiscoveredVia &&
        lhs.tlsFingerprint == rhs.tlsFingerprint &&
        lhs.platform == rhs.platform &&
        lhs.p2pCapable == rhs.p2pCapable &&
        lhs.desktopPeerId == rhs.desktopPeerId &&
        lhs.blePeerId == rhs.blePeerId &&
        lhs.usbPeerId == rhs.usbPeerId &&
        lhs.protocolFamily == rhs.protocolFamily &&
        lhs.interopBadge == rhs.interopBadge &&
        lhs.localSendPort == rhs.localSendPort &&
        lhs.localSendHttps == rhs.localSendHttps &&
        lhs.localSendFingerprint == rhs.localSendFingerprint &&
        lhs.quickSharePort == rhs.quickSharePort
    }
}

func friendlyTransferErrorMessage(_ raw: String, incoming: Bool = false) -> (message: String, isCancelled: Bool) {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    let lower = trimmed.lowercased()
    if lower.contains("unexpected end of file")
        && !lower.contains("pin mismatch")
        && !lower.contains("certificate")
        && !lower.contains("invalid peer") {
        return ("Open GlideDrop on the receiving device and try again", false)
    }
    let cancelTokens = [
        "close_notify",
        "unexpected-eof",
        "unexpected eof",
        "connection reset",
        "broken pipe",
        "transfer cancelled",
        "cancelled",
        "canceled"
    ]
    if cancelTokens.contains(where: { lower.contains($0) }) {
        return (incoming ? "Transfer cancelled by sender" : "Transfer cancelled", true)
    }

    var cleaned = trimmed.replacingOccurrences(of: #"https?://\S+"#, with: "", options: .regularExpression)
    cleaned = cleaned.replacingOccurrences(
        of: #"(?i)read chunk (?:data|size|trailer|crlf):\s*"#,
        with: "",
        options: .regularExpression
    )
    cleaned = cleaned
        .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
        .trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: ":;,")))
    if cleaned.hasSuffix("()") {
        cleaned = String(cleaned.dropLast(2)).trimmingCharacters(in: .whitespacesAndNewlines)
    }
    return (cleaned.isEmpty ? "Transfer interrupted" : cleaned, false)
}

struct InteropSpeedState: Equatable {
    var startedAt: TimeInterval
    var lastAt: TimeInterval
    var lastBytes: Int64
    var emaBps: Double
}

func computeInteropSpeedAndEta(
    state: inout InteropSpeedState?,
    now: TimeInterval,
    doneBytes: Int64,
    totalBytes: Int64,
    alpha: Double = 0.35
) -> (speedBps: Int64, etaSeconds: Int64) {
    let clampedDone = max(0, doneBytes)
    let clampedTotal = max(clampedDone, max(1, totalBytes))
    guard var s = state else {
        state = InteropSpeedState(startedAt: now, lastAt: now, lastBytes: clampedDone, emaBps: 0)
        return (0, 0)
    }
    let dt = now - s.lastAt
    if dt >= 0.15 && clampedDone >= s.lastBytes {
        let deltaBytes = Double(clampedDone - s.lastBytes)
        let instBps = deltaBytes / dt
        if instBps > 0 {
            s.emaBps = (s.emaBps > 0) ? (alpha * instBps + (1.0 - alpha) * s.emaBps) : instBps
        }
        s.lastAt = now
        s.lastBytes = clampedDone
    } else if clampedDone < s.lastBytes {
        s.startedAt = now
        s.lastAt = now
        s.lastBytes = clampedDone
        s.emaBps = 0
    }
    state = s
    var resolvedBps = s.emaBps
    if resolvedBps <= 0 {
        let elapsed = now - s.startedAt
        if elapsed >= 0.2 && clampedDone > 0 {
            resolvedBps = Double(clampedDone) / elapsed
        }
    }
    let speedBps = resolvedBps > 0 ? Int64(resolvedBps.rounded()) : 0
    let etaSeconds = speedBps > 0 ? max(0, Int64((Double(max(0, clampedTotal - clampedDone)) / Double(speedBps)).rounded())) : 0
    return (speedBps, etaSeconds)
}

struct InteropFfiOutcome: Equatable {
    let ok: Bool
    let cancelled: Bool
    let pinRequired: Bool
    let errorMessage: String
}

func parseInteropFfiOutcome(
    rawOut: String?,
    chosenProtocol: MacTransferProtocol,
    sawPinEvent: Bool
) -> InteropFfiOutcome {
    let outObj = rawOut?.data(using: .utf8).flatMap { (try? JSONSerialization.jsonObject(with: $0)) as? [String: Any] }
    let status = (outObj?["status"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
    let ok = (status == "completed" || status == "ok" || status == "success" || (outObj?["ok"] as? Bool) == true)
    let cancelled = (status == "cancelled")
    let rawErr = ((outObj?["message"] as? String) ?? (outObj?["error"] as? String) ?? "")
        .trimmingCharacters(in: .whitespacesAndNewlines)
    let errMsg: String
    if !rawErr.isEmpty {
        errMsg = rawErr
    } else if status == "declined" {
        errMsg = "Transfer declined by receiver"
    } else if status == "busy" {
        errMsg = "Receiver is busy with another transfer"
    } else {
        errMsg = "Transfer failed"
    }
    let lowerErr = errMsg.lowercased()
    let pinRequired = (status == "pin_required") || (
        !ok
        && chosenProtocol == .localSend
        && status != "declined"
        && status != "busy"
        && !cancelled
        && (sawPinEvent || lowerErr.contains("401") || lowerErr.contains("pin"))
    )
    return InteropFfiOutcome(ok: ok, cancelled: cancelled, pinRequired: pinRequired, errorMessage: errMsg)
}

func normalizePeerMergeName(_ raw: String) -> String {
    var clean = raw
        .replacingOccurrences(of: "_", with: " ")
        .replacingOccurrences(of: "\u{2019}", with: "'")
        .replacingOccurrences(of: "\u{2018}", with: "'")
        .replacingOccurrences(of: "\u{201B}", with: "'")
        .replacingOccurrences(of: "\u{02BC}", with: "'")
        .replacingOccurrences(of: "`", with: "'")
        .trimmingCharacters(in: .whitespacesAndNewlines)
        .lowercased()
    var stripped = true
    while stripped {
        stripped = false
        for suffix in ["(android)", "(windows)", "(macos)", "(linux)", "(desktop)", "(usb)"] {
            if clean.hasSuffix(suffix) {
                clean = String(clean.dropLast(suffix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
                stripped = true
            }
        }
        if let psmRange = clean.range(of: #"\s*\(psm\s+[^)]*\)$"#, options: .regularExpression) {
            clean.removeSubrange(psmRange)
            clean = clean.trimmingCharacters(in: .whitespacesAndNewlines)
            stripped = true
        }
    }
    return clean.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
}

private func isGenericPeerMergeName(_ norm: String) -> Bool {
    if norm.count < 3 { return true }
    return norm == "android peer"
        || norm == "nearby peer"
        || norm == "nearby device"
        || norm == "desktop peer"
        || norm == "android usb device"
        || norm == "usb peer"
        || norm == "android device"
        || norm == "localsend device"
        || norm == "quick share device"
        || norm.hasPrefix("android peer (")
}

private func normalizedMergeLanIpv4(_ raw: String?) -> String? {
    guard let s = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else { return nil }
    if s.hasPrefix("ble://") || s.hasPrefix("127.") || s.hasPrefix("169.254.") { return nil }
    guard parseIpv4Address(s) != nil else { return nil }
    return s
}

private func hasPlatformMergeConflict(_ a: String?, _ b: String?) -> Bool {
    let pa = a?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
    let pb = b?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
    guard !pa.isEmpty, !pb.isEmpty, pa != pb else { return false }
    let mobileSet: Set<String> = ["android", "phone", "ios"]
    let desktopSet: Set<String> = ["desktop", "macos", "windows", "linux"]
    if (mobileSet.contains(pa) && desktopSet.contains(pb)) || (desktopSet.contains(pa) && mobileSet.contains(pb)) {
        return true
    }
    return false
}

func mergeAllDiscoveredPeers(
    glideDropPeers: [MacDiscoveredPeer],
    interopLive: [MacDiscoveredPeer],
    localIps: Set<String> = localLanIpv4Addresses()
) -> [MacDiscoveredPeer] {
    var result = glideDropPeers

    for interop in interopLive {
        if let host = interop.lanHost?.trimmingCharacters(in: .whitespacesAndNewlines),
           !host.isEmpty,
           (host == "127.0.0.1" || host.hasPrefix("127.") || localIps.contains(host)) {
            continue
        }

        let interopIp = normalizedMergeLanIpv4(interop.lanHost)
        var matchIndex: Int? = nil

        if let ip = interopIp {
            matchIndex = result.firstIndex { existing in
                existing.protocolFamily == .glideDrop && normalizedMergeLanIpv4(existing.lanHost) == ip
            }
        }

        if matchIndex == nil {
            let interopNorm = normalizePeerMergeName(interop.name)
            if !isGenericPeerMergeName(interopNorm) {
                matchIndex = result.firstIndex { existing in
                    guard existing.protocolFamily == .glideDrop else { return false }
                    let existingIp = normalizedMergeLanIpv4(existing.lanHost)
                    // Never merge two peers with distinct known LAN IPv4 addresses.
                    if existingIp != nil { return false }
                    if hasPlatformMergeConflict(existing.platform, interop.platform) { return false }
                    let existingNorm = normalizePeerMergeName(existing.name)
                    return !isGenericPeerMergeName(existingNorm) && existingNorm == interopNorm
                }
            }
        }

        if let idx = matchIndex {
            let gd = result[idx]
            let mergedLsPort = interop.protocolFamily == .localSend
                ? (interop.localSendPort > 0 ? interop.localSendPort : interop.lanPort)
                : gd.localSendPort
            let mergedLsHttps = interop.protocolFamily == .localSend ? interop.localSendHttps : gd.localSendHttps
            let mergedLsFp = interop.protocolFamily == .localSend
                ? (interop.localSendFingerprint ?? gd.localSendFingerprint)
                : gd.localSendFingerprint
            let mergedQsPort = interop.protocolFamily == .quickShare
                ? (interop.quickSharePort > 0 ? interop.quickSharePort : interop.lanPort)
                : gd.quickSharePort

            result[idx] = MacDiscoveredPeer(
                id: gd.id,
                name: gd.name,
                transport: gd.transport,
                address: gd.address,
                psm: gd.psm,
                rssi: gd.rssi,
                lastSeen: max(gd.lastSeen, interop.lastSeen),
                usbSerial: gd.usbSerial,
                usbHost: gd.usbHost,
                usbPort: gd.usbPort,
                usbInterface: gd.usbInterface,
                usbBlockedHint: gd.usbBlockedHint,
                lanHost: gd.lanHost,
                lanPort: gd.lanPort,
                lanDiscoveredVia: gd.lanDiscoveredVia,
                tlsFingerprint: gd.tlsFingerprint,
                platform: gd.platform ?? interop.platform,
                p2pCapable: gd.p2pCapable,
                desktopPeerId: gd.desktopPeerId,
                blePeerId: gd.blePeerId,
                usbPeerId: gd.usbPeerId,
                protocolFamily: .glideDrop,
                interopBadge: nil,
                localSendPort: mergedLsPort,
                localSendHttps: mergedLsHttps,
                localSendFingerprint: mergedLsFp,
                quickSharePort: mergedQsPort
            )
        } else {
            result.append(interop)
        }
    }

    return result.sorted { a, b in
        let na = a.name.lowercased()
        let nb = b.name.lowercased()
        if na != nb { return na < nb }
        return a.id < b.id
    }
}

private func parseHostPortTuple(_ raw: String) -> (host: String, port: Int)? {
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return nil }
    if trimmed.hasPrefix("["), let closeIdx = trimmed.firstIndex(of: "]") {
        let host = String(trimmed[trimmed.index(after: trimmed.startIndex)..<closeIdx]).trimmingCharacters(in: .whitespacesAndNewlines)
        let after = trimmed[trimmed.index(after: closeIdx)...]
        guard after.hasPrefix(":"), let p = Int(after.dropFirst()), (1...65535).contains(p), !host.isEmpty else {
            return nil
        }
        return (host, p)
    }
    let parts = trimmed.split(separator: ":")
    guard parts.count == 2, let p = Int(parts[1]), (1...65535).contains(p) else { return nil }
    let host = String(parts[0]).trimmingCharacters(in: .whitespacesAndNewlines)
    guard !host.isEmpty else { return nil }
    return (host, p)
}

func mergeDiscoveredPeers(
    activeRaw: [String: [String: Any]],
    desktopRaw: [String: [String: Any]],
    usbRaw: [String: [String: Any]],
    now: TimeInterval = Date().timeIntervalSince1970,
    maxAge: TimeInterval = PEER_LIVE_TTL_SECONDS
) -> [MacDiscoveredPeer] {
    struct MutablePeer {
        var id: String
        var name: String
        var transport: String
        var address: String
        var psm: Int = 0
        var rssi: Int = -60
        var lastSeen: TimeInterval = 0
        var usbSerial: String? = nil
        var usbHost: String? = nil
        var usbPort: Int = 0
        var usbInterface: String? = nil
        var usbBlockedHint: String? = nil
        var lanHost: String? = nil
        var lanPort: Int = 0
        var lanDiscoveredVia: String = ""
        var tlsFingerprint: String? = nil
        var platform: String? = nil
        var p2pCapable: Bool = false
        var desktopPeerId: String? = nil
        var blePeerId: String? = nil
        var usbPeerId: String? = nil
    }

    var merged: [MutablePeer] = []

    func validFp(_ raw: Any?) -> String? {
        guard let s = raw as? String, isValidSha256Fingerprint(s) else { return nil }
        return normalizeSha256Fingerprint(s)
    }

    func findMatchIndex(id: String, fp: String?, name: String, platform: String?, allowNameMatch: Bool) -> Int? {
        if let idx = merged.firstIndex(where: { $0.id == id || $0.desktopPeerId == id || $0.blePeerId == id || $0.usbPeerId == id }) {
            return idx
        }
        if let fp = fp, !fp.isEmpty {
            if let idx = merged.firstIndex(where: { $0.tlsFingerprint == fp }) {
                return idx
            }
        }
        if allowNameMatch {
            let norm = normalizePeerMergeName(name)
            if !isGenericPeerMergeName(norm) {
                let platLower = platform?.lowercased()
                return merged.firstIndex { existing in
                    if let fp1 = fp, let fp2 = existing.tlsFingerprint, fp1 != fp2 {
                        return false
                    }
                    if let p1 = platLower, let p2 = existing.platform?.lowercased(), !p1.isEmpty, !p2.isEmpty, p1 != p2 {
                        return false
                    }
                    let exNorm = normalizePeerMergeName(existing.name)
                    return !isGenericPeerMergeName(exNorm) && (exNorm == norm || exNorm.contains(norm) || norm.contains(exNorm))
                }
            }
        }
        return nil
    }

    for (key, v) in activeRaw {
        let id = (v["id"] as? String) ?? key
        let lastSeen = (v["lastSeen"] as? NSNumber)?.doubleValue
            ?? (v["updatedAt"] as? NSNumber)?.doubleValue
            ?? 0
        let effectiveMaxAge = id.hasPrefix("desktop-") ? max(maxAge, 45.0) : maxAge
        guard now - lastSeen <= effectiveMaxAge else { continue }
        let name = (v["name"] as? String) ?? "Android Peer"
        let transport = (v["transport"] as? String) ?? "5GHz P2P • BLE"
        let address = (v["address"] as? String) ?? (v["endpoint"] as? String) ?? ""
        let psm = (v["psm"] as? NSNumber)?.intValue ?? 0
        let rssi = (v["rssi"] as? NSNumber)?.intValue ?? -60
        let fp = validFp(v["tlsFp"])
        let plat = (v["platform"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)

        var rec = MutablePeer(
            id: id,
            name: name,
            transport: transport,
            address: address,
            psm: psm,
            rssi: rssi,
            lastSeen: lastSeen,
            tlsFingerprint: fp,
            platform: (plat?.isEmpty == false) ? plat : (id.hasPrefix("desktop-") ? nil : "Android")
        )
        if id.hasPrefix("desktop-") {
            rec.desktopPeerId = id
            let explicitHost = (v["host"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let explicitPort = (v["port"] as? NSNumber)?.intValue ?? 0
            if !explicitHost.isEmpty && (1...65535).contains(explicitPort) {
                rec.lanHost = explicitHost
                rec.lanPort = explicitPort
                rec.lanDiscoveredVia = "LAN"
            } else if let hp = parseHostPortTuple(address) {
                rec.lanHost = hp.host
                rec.lanPort = hp.port
                rec.lanDiscoveredVia = "LAN"
            }
            rec.p2pCapable = true
        } else {
            rec.blePeerId = id
            rec.p2pCapable = true
        }
        merged.append(rec)
    }

    for (key, v) in desktopRaw {
        let id = (v["id"] as? String) ?? key
        guard id.hasPrefix("desktop-") else { continue }
        let ts = (v["updatedAt"] as? NSNumber)?.doubleValue
            ?? (v["lastSeen"] as? NSNumber)?.doubleValue
            ?? 0
        guard now - ts <= max(maxAge, 45.0) else { continue }
        let ep = (v["endpoint"] as? String) ?? (v["address"] as? String) ?? ""
        var host = (v["host"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var port = (v["port"] as? NSNumber)?.intValue ?? 0
        if host.isEmpty || !(1...65535).contains(port), let hp = parseHostPortTuple(ep) {
            host = hp.host
            port = hp.port
        }
        guard !host.isEmpty && (1...65535).contains(port) else { continue }
        let fp = validFp(v["tlsFp"])
        let rawName = (v["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "Desktop Peer"
        let plat = (v["platform"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let isAndroid = (plat?.lowercased() == "android") || rawName.lowercased().hasSuffix("(android)")

        if let idx = findMatchIndex(id: id, fp: fp, name: rawName, platform: plat, allowNameMatch: isAndroid) {
            merged[idx].desktopPeerId = id
            merged[idx].lanHost = host
            merged[idx].lanPort = port
            merged[idx].lanDiscoveredVia = "mDNS / LAN"
            merged[idx].p2pCapable = true
            merged[idx].lastSeen = max(merged[idx].lastSeen, ts)
            if merged[idx].tlsFingerprint == nil, let fp = fp {
                merged[idx].tlsFingerprint = fp
            }
            if merged[idx].platform == nil, let plat = plat, !plat.isEmpty {
                merged[idx].platform = plat
            }
            if isGenericPeerMergeName(normalizePeerMergeName(merged[idx].name)) && !rawName.isEmpty {
                merged[idx].name = rawName
            }
        } else {
            merged.append(MutablePeer(
                id: id,
                name: rawName,
                transport: (v["transport"] as? String) ?? "LAN • W2P2 v3",
                address: "\(host):\(port)",
                psm: 0,
                rssi: -44,
                lastSeen: ts,
                lanHost: host,
                lanPort: port,
                lanDiscoveredVia: "mDNS / LAN",
                tlsFingerprint: fp,
                platform: (plat?.isEmpty == false) ? plat : nil,
                p2pCapable: true,
                desktopPeerId: id
            ))
        }
    }

    let hasAdbDevice = usbRaw.keys.contains { !$0.hasPrefix("usb-iface-") }
    for (key, v) in usbRaw {
        let id = (v["id"] as? String) ?? key
        if id.hasPrefix("usb-iface-") && hasAdbDevice { continue }
        let ts = (v["updatedAt"] as? NSNumber)?.doubleValue ?? 0
        guard now - ts <= max(maxAge, 30.0) else { continue }

        let rawSerial = (v["serial"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let serial = rawSerial.flatMap { isValidAdbSerial($0) ? $0 : nil }
        let ready = (v["ready"] as? Bool) ?? false
        let host = (v["host"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let port = (v["port"] as? NSNumber)?.intValue ?? 0
        let iface = (v["usbInterface"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let hint = (v["hint"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let fp = validFp(v["tlsFp"])
        let rawName = (v["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? "Android USB Device"
        let plat = (v["platform"] as? String) ?? "Android"

        if let idx = findMatchIndex(id: id, fp: fp, name: rawName, platform: plat, allowNameMatch: true) {
            merged[idx].usbPeerId = id
            if let s = serial, !s.isEmpty { merged[idx].usbSerial = s }
            if ready, let h = host, !h.isEmpty, (1...65535).contains(port) {
                merged[idx].usbHost = h
                merged[idx].usbPort = port
            }
            if let iface = iface, !iface.isEmpty { merged[idx].usbInterface = iface }
            if !ready, let hint = hint, !hint.isEmpty { merged[idx].usbBlockedHint = hint }
            merged[idx].p2pCapable = true
            merged[idx].lastSeen = max(merged[idx].lastSeen, ts)
            if merged[idx].tlsFingerprint == nil, let fp = fp {
                merged[idx].tlsFingerprint = fp
            }
        } else {
            merged.append(MutablePeer(
                id: id,
                name: rawName,
                transport: ready ? "USB Cable" : "USB (Locked)",
                address: (ready && host != nil && port > 0) ? "\(host!):\(port)" : id,
                psm: 0,
                rssi: -35,
                lastSeen: ts,
                usbSerial: (serial?.isEmpty == false) ? serial : nil,
                usbHost: ready ? host : nil,
                usbPort: ready ? port : 0,
                usbInterface: (iface?.isEmpty == false) ? iface : nil,
                usbBlockedHint: ready ? nil : hint,
                tlsFingerprint: fp,
                platform: plat,
                p2pCapable: plat.lowercased() == "android",
                usbPeerId: id
            ))
        }
    }

    let result: [MacDiscoveredPeer] = merged.map { m in
        var routeParts: [String] = []
        if m.usbHost != nil && m.usbPort > 0 { routeParts.append("USB") }
        if m.lanHost != nil && m.lanPort > 0 { routeParts.append("Same Wi-Fi") }
        if m.p2pCapable && (m.blePeerId != nil || m.desktopPeerId != nil) { routeParts.append("5 GHz P2P") }
        if m.psm > 0 { routeParts.append("BLE PSM \(m.psm)") }
        let transportSummary = routeParts.count > 1 ? routeParts.joined(separator: " • ") : m.transport
        return MacDiscoveredPeer(
            id: m.id,
            name: m.name,
            transport: transportSummary,
            address: m.address,
            psm: m.psm,
            rssi: m.rssi,
            lastSeen: m.lastSeen,
            usbSerial: m.usbSerial,
            usbHost: m.usbHost,
            usbPort: m.usbPort,
            usbInterface: m.usbInterface,
            usbBlockedHint: m.usbBlockedHint,
            lanHost: m.lanHost,
            lanPort: m.lanPort,
            lanDiscoveredVia: m.lanDiscoveredVia,
            tlsFingerprint: m.tlsFingerprint,
            platform: m.platform,
            p2pCapable: m.p2pCapable,
            desktopPeerId: m.desktopPeerId,
            blePeerId: m.blePeerId,
            usbPeerId: m.usbPeerId
        )
    }

    return result.sorted { a, b in
        let na = a.name.lowercased()
        let nb = b.name.lowercased()
        if na != nb { return na < nb }
        return a.id < b.id
    }
}

private let activePeersLock = NSLock()
private let PEER_LIVE_TTL_SECONDS: TimeInterval = 10.0

@_silgen_name("flock")
private func bsdFlock(_ fd: Int32, _ operation: Int32) -> Int32

func withCancelTransferFlock<T>(_ body: () -> T) -> T? {
    let lockPath = STATE_DIR.appendingPathComponent("cancel_transfer.lock").path
    let fd = Darwin.open(lockPath, O_CREAT | O_RDWR | O_NOFOLLOW, 0o600)
    guard fd >= 0 else { return nil }
    guard bsdFlock(fd, LOCK_EX) == 0 else {
        Darwin.close(fd)
        return nil
    }
    defer {
        _ = bsdFlock(fd, LOCK_UN)
        Darwin.close(fd)
    }
    return body()
}

private func withActivePeersFlock<T>(_ body: () -> T) -> T {
    let lockPath = STATE_DIR.appendingPathComponent("active_peers.lock").path
    let fd = Darwin.open(lockPath, O_CREAT | O_RDWR | O_NOFOLLOW, 0o600)
    if fd >= 0 {
        _ = bsdFlock(fd, LOCK_EX)
    }
    defer {
        if fd >= 0 {
            _ = bsdFlock(fd, LOCK_UN)
            Darwin.close(fd)
        }
    }
    return body()
}

func recordActivePeerOnDisk(
    id: String,
    name: String,
    transport: String,
    address: String,
    psm: Int,
    rssi: Int
) {
    activePeersLock.lock()
    defer { activePeersLock.unlock() }
    withActivePeersFlock {
    let pf = STATE_DIR.appendingPathComponent("active_peers.json")
    let now = Date().timeIntervalSince1970
    var dict: [String: [String: Any]] = [:]
    if let d = try? Data(contentsOf: pf),
       let raw = (try? JSONSerialization.jsonObject(with: d)) as? [String: [String: Any]] {
        for (k, v) in raw {
            let ls = (v["lastSeen"] as? NSNumber)?.doubleValue
                ?? (v["updatedAt"] as? NSNumber)?.doubleValue
                ?? 0
            let ttl = k.hasPrefix("desktop-") ? max(PEER_LIVE_TTL_SECONDS, 45.0) : PEER_LIVE_TTL_SECONDS
            if now - ls <= ttl {
                dict[k] = v
            }
        }
    }
    var preservedAndroidTlsFp: String? = nil
    if !id.hasPrefix("desktop-") {
        let incomingIsFallback = name.hasPrefix("Android Peer (") || name == "Android Peer"
        for (k, existing) in dict where !k.hasPrefix("desktop-") {
            let exName = (existing["name"] as? String) ?? ""
            let exIsFallback = exName.hasPrefix("Android Peer (") || exName == "Android Peer"
            if !exIsFallback && incomingIsFallback {
                // Ignore unnamed zombie BLE advertisements when a named peer is already live
                return
            }
        }
        // Keep a single canonical active BLE peer entry so BLE RPA / PSM rotation never creates duplicate BLE cards,
        // while preserving discovered desktop-* (Windows / Linux / KMP) peers and pruning duplicate UDP Android cards.
        for (k, existing) in Array(dict) {
            if !k.hasPrefix("desktop-") {
                if let exFp = existing["tlsFp"] as? String, isValidSha256Fingerprint(exFp) {
                    preservedAndroidTlsFp = normalizeSha256Fingerprint(exFp)
                }
                dict.removeValue(forKey: k)
            } else {
                let plat = ((existing["platform"] as? String) ?? "").lowercased()
                let nm = ((existing["name"] as? String) ?? "").lowercased()
                if plat == "android" || nm.hasSuffix("(android)") {
                    if preservedAndroidTlsFp == nil,
                       let exFp = existing["tlsFp"] as? String, isValidSha256Fingerprint(exFp) {
                        preservedAndroidTlsFp = normalizeSha256Fingerprint(exFp)
                    }
                    dict.removeValue(forKey: k)
                }
            }
        }
    }
    var entry: [String: Any] = [
        "id": id,
        "name": name,
        "transport": transport,
        "address": address,
        "endpoint": address,
        "psm": psm,
        "rssi": rssi,
        "lastSeen": now,
        "updatedAt": now
    ]
    if let existingTlsFp = (dict[id]?["tlsFp"] as? String), isValidSha256Fingerprint(existingTlsFp) {
        entry["tlsFp"] = normalizeSha256Fingerprint(existingTlsFp)
    } else if !id.hasPrefix("desktop-"), let preservedFp = preservedAndroidTlsFp {
        entry["tlsFp"] = preservedFp
    }
    dict[id] = entry
    if let out = try? JSONSerialization.data(withJSONObject: dict, options: []) {
        _ = writeAtomicPrivateFile(data: out, to: pf)
    }
    }
}

func clearActivePeersOnDisk() {
    activePeersLock.lock()
    defer { activePeersLock.unlock() }
    withActivePeersFlock {
        try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("active_peers.json"))
    }
}

func loadActivePeersFromDisk(maxAge: TimeInterval = PEER_LIVE_TTL_SECONDS) -> [MacDiscoveredPeer] {
    activePeersLock.lock()
    defer { activePeersLock.unlock() }
    return withActivePeersFlock {
        func readJsonDict(_ name: String) -> [String: [String: Any]] {
            let f = STATE_DIR.appendingPathComponent(name)
            guard let d = try? Data(contentsOf: f),
                  let raw = (try? JSONSerialization.jsonObject(with: d)) as? [String: [String: Any]] else {
                return [:]
            }
            return raw
        }
        return mergeDiscoveredPeers(
            activeRaw: readJsonDict("active_peers.json"),
            desktopRaw: readJsonDict("desktop_peers.json"),
            usbRaw: readJsonDict("usb_peers.json"),
            now: Date().timeIntervalSince1970,
            maxAge: maxAge
        )
    }
}

func safeMacNotification(message: String, title: String) {
    let args = [
        "-e", "on run argv",
        "-e", "display notification (item 1 of argv) with title (item 2 of argv) sound name \"Glass\"",
        "-e", "end run",
        "--",
        String(message.prefix(240)),
        String(title.prefix(120))
    ]
    DispatchQueue.global(qos: .utility).async {
        let notify = Process()
        notify.executableURL = URL(fileURLWithPath: "/usr/bin/osascript")
        notify.arguments = args
        notify.standardOutput = FileHandle.nullDevice
        notify.standardError = FileHandle.nullDevice
        try? notify.run()
        notify.waitUntilExit()
    }
}

func playGlassSound(waitUntilFinished: Bool = false) {
    let playBlock = {
        guard let sound = NSSound(named: NSSound.Name("Glass"))
            ?? NSSound(contentsOfFile: "/System/Library/Sounds/Glass.aiff", byReference: true) else {
            return
        }
        sound.play()
        if waitUntilFinished {
            let deadline = Date().addingTimeInterval(min(max(sound.duration, 0.15), 1.5))
            while sound.isPlaying && Date() < deadline {
                RunLoop.current.run(mode: .default, before: Date().addingTimeInterval(0.02))
            }
        }
    }
    if Thread.isMainThread || waitUntilFinished {
        playBlock()
    } else {
        DispatchQueue.main.async(execute: playBlock)
    }
}

func normalizeBackgroundStyle(_ raw: String?) -> String {
    switch raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
    case "ribbons", "waves":
        return "ribbons"
    case "aurora", "classic":
        return "aurora"
    default:
        return "minimal"
    }
}

func normalizeGlassStyle(_ raw: String?) -> String {
    let clean = (raw ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    return clean == "crystal" ? "crystal" : "frosted"
}

func loadMacSettings() -> (autoAccept: Bool, visible: Bool, deviceName: String, themeMode: String, glassIntensity: Double, glassStyle: String, backgroundStyle: String, autoCheckUpdates: Bool, localSendEnabled: Bool, quickShareEnabled: Bool, pinnedPeerId: String?, localSendPin: String, autoRelayToPinned: Bool) {
    let defaultName = Host.current().localizedName ?? "MacBook Pro"
    let sf = STATE_DIR.appendingPathComponent("settings.json")
    if let d = try? Data(contentsOf: sf),
       let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] {
        let auto = (obj["autoAccept"] as? Bool) ?? false
        let vis = (obj["visible"] as? Bool) ?? true
        let name = (obj["deviceName"] as? String) ?? defaultName
        let rawTheme = (obj["themeMode"] as? String) ?? "system"
        let theme = ["light", "dark", "system"].contains(rawTheme) ? rawTheme : "system"
        let rawGlass = (obj["glassIntensity"] as? NSNumber)?.doubleValue ?? 0.75
        let glass = rawGlass.isFinite ? min(max(rawGlass, 0.0), 1.0) : 0.75
        let glassStyle = normalizeGlassStyle(obj["glassStyle"] as? String)
        let bg = normalizeBackgroundStyle(obj["backgroundStyle"] as? String)
        let autoUpdate = (obj["autoCheckUpdates"] as? Bool) ?? true
        let localSend = (obj["localSendEnabled"] as? Bool) ?? true
        let quickShare = (obj["quickShareEnabled"] as? Bool) ?? true
        let rawPinned = (obj["pinnedPeerId"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
        let pinned = (rawPinned?.isEmpty == false) ? rawPinned : nil
        let lsPin = (obj["localSendPin"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let autoRelay = (obj["autoRelayToPinned"] as? Bool) ?? false
        return (auto, vis, name.isEmpty ? defaultName : name, theme, glass, glassStyle, bg, autoUpdate, localSend, quickShare, pinned, lsPin, autoRelay)
    }
    return (false, true, defaultName, "system", 0.75, "frosted", "minimal", true, true, true, nil, "", false)
}

func loadMacRelayUrl() -> String {
    let sf = STATE_DIR.appendingPathComponent("settings.json")
    if let d = try? Data(contentsOf: sf),
       let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
       let raw = obj["relayWorkerUrl"] as? String {
        return raw.trimmingCharacters(in: .whitespacesAndNewlines)
    }
    return MAC_DEFAULT_RELAY_URL
}

func saveMacRelayUrl(_ url: String) {
    let sf = STATE_DIR.appendingPathComponent("settings.json")
    ensurePrivateStateDir(STATE_DIR)
    var dict: [String: Any] = [:]
    if let d = try? Data(contentsOf: sf),
       let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] {
        dict = obj
    }
    let clean = url.trimmingCharacters(in: .whitespacesAndNewlines)
    if clean.isEmpty {
        dict["relayWorkerUrl"] = ""
    } else if let norm = normalizeMacRelayUrl(clean) {
        dict["relayWorkerUrl"] = norm
    }
    if let d = try? JSONSerialization.data(withJSONObject: dict, options: [.prettyPrinted]) {
        writeAtomicPrivateFile(data: d, to: sf)
    }
}

func saveMacSettings(
    autoAccept: Bool,
    visible: Bool,
    deviceName: String,
    themeMode: String? = nil,
    glassIntensity: Double? = nil,
    glassStyle: String? = nil,
    backgroundStyle: String? = nil,
    autoCheckUpdates: Bool? = nil,
    localSendEnabled: Bool? = nil,
    quickShareEnabled: Bool? = nil,
    pinnedPeerId: String?? = nil,
    localSendPin: String? = nil,
    autoRelayToPinned: Bool? = nil
) {
    let current = loadMacSettings()
    let resolvedTheme = themeMode ?? current.themeMode
    let rawGlass = glassIntensity ?? current.glassIntensity
    let resolvedGlass = rawGlass.isFinite ? min(max(rawGlass, 0.0), 1.0) : 0.75
    let resolvedGlassStyle = normalizeGlassStyle(glassStyle ?? current.glassStyle)
    let resolvedBg = normalizeBackgroundStyle(backgroundStyle ?? current.backgroundStyle)
    let resolvedAutoUpdate = autoCheckUpdates ?? current.autoCheckUpdates
    let resolvedLocalSend = localSendEnabled ?? current.localSendEnabled
    let resolvedQuickShare = quickShareEnabled ?? current.quickShareEnabled
    let resolvedPinned: String? = {
        switch pinnedPeerId {
        case .some(let v):
            let clean = v?.trimmingCharacters(in: .whitespacesAndNewlines)
            return (clean?.isEmpty == false) ? clean : nil
        case .none:
            return current.pinnedPeerId
        }
    }()
    let resolvedLocalSendPin = (localSendPin ?? current.localSendPin).trimmingCharacters(in: .whitespacesAndNewlines)
    let resolvedAutoRelay = autoRelayToPinned ?? current.autoRelayToPinned
    let sf = STATE_DIR.appendingPathComponent("settings.json")
    ensurePrivateStateDir(STATE_DIR)
    var existingRelay = MAC_DEFAULT_RELAY_URL
    if let d = try? Data(contentsOf: sf),
       let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
       let raw = obj["relayWorkerUrl"] as? String {
        existingRelay = raw
    }
    var dict: [String: Any] = [
        "autoAccept": autoAccept,
        "visible": visible,
        "deviceName": deviceName,
        "themeMode": resolvedTheme,
        "glassIntensity": resolvedGlass,
        "glassStyle": resolvedGlassStyle,
        "backgroundStyle": resolvedBg,
        "relayWorkerUrl": existingRelay,
        "autoCheckUpdates": resolvedAutoUpdate,
        "localSendEnabled": resolvedLocalSend,
        "quickShareEnabled": resolvedQuickShare,
        "localSendPin": resolvedLocalSendPin,
        "autoRelayToPinned": resolvedAutoRelay
    ]
    if let pid = resolvedPinned {
        dict["pinnedPeerId"] = pid
    }
    if let d = try? JSONSerialization.data(withJSONObject: dict, options: [.prettyPrinted]) {
        writeAtomicPrivateFile(data: d, to: sf)
    }
}

func isStreamAborted(_ stream: InputStream?) -> Bool {
    guard let st = stream?.streamStatus else { return false }
    return st == .atEnd || st == .closed || st == .error
}

private let macUserAcceptLock = NSLock()

func waitForMacUserAccept(
    senderName: String,
    fileNames: [String],
    totalBytes: Int64,
    forcePrompt: Bool = false,
    verificationCode: String? = nil,
    isRemoteAborted: (() -> Bool)? = nil
) -> Bool {
    let settings = loadMacSettings()
    if settings.autoAccept && !forcePrompt { return true }

    macUserAcceptLock.lock()
    defer { macUserAcceptLock.unlock() }

    ensurePrivateStateDir(STATE_DIR)
    let reqId = UUID().uuidString
    let askFile = STATE_DIR.appendingPathComponent("pending_ask.json")
    let decFile = STATE_DIR.appendingPathComponent("ask_decision.json")
    try? FileManager.default.removeItem(at: decFile)

    let safeSender = sanitizeHistoryField(senderName)
    let safeFiles = fileNames.map { sanitizeHistoryField($0) }.filter { !$0.isEmpty }
    var payload: [String: Any] = [
        "id": reqId,
        "senderName": safeSender.isEmpty ? "Nearby Device" : safeSender,
        "fileNames": safeFiles,
        "totalBytes": totalBytes,
        "timestamp": Date().timeIntervalSince1970
    ]
    if let code = verificationCode?.trimmingCharacters(in: .whitespacesAndNewlines), !code.isEmpty {
        payload["verificationCode"] = code
    }
    if let d = try? JSONSerialization.data(withJSONObject: payload) {
        writeAtomicPrivateFile(data: d, to: askFile)
    }
    DistributedNotificationCenter.default().postNotificationName(
        SHOW_UI_NOTIFICATION,
        object: nil,
        userInfo: nil,
        deliverImmediately: true
    )

    defer {
        try? FileManager.default.removeItem(at: askFile)
    }

    let deadline = Date().addingTimeInterval(60.0)
    while Date() < deadline {
        if isTransferCancelled() {
            writeProgressJson(active: false)
            return false
        }
        if isRemoteAborted?() == true {
            let cleanSender = sanitizeHistoryField(senderName)
            print("[BLE-Daemon] Incoming request cancelled by \(cleanSender.isEmpty ? "Nearby Device" : cleanSender) before acceptance")
            fflush(stdout)
            writeProgressJson(active: false)
            return false
        }
        if let d = try? Data(contentsOf: decFile),
           let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
           (obj["id"] as? String) == reqId {
            return (obj["accepted"] as? Bool) ?? false
        }
        Thread.sleep(forTimeInterval: 0.15)
    }
    return false
}

func isTransferCancelled() -> Bool {
    let flag = STATE_DIR.appendingPathComponent("cancel_transfer.flag")
    guard let s = try? String(contentsOf: flag, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
          let ts = Double(s) else {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: flag.path),
              let mtime = attrs[.modificationDate] as? Date else { return false }
        return Date().timeIntervalSince(mtime) < 10.0
    }
    return Date().timeIntervalSince1970 - ts < 10.0
}

enum TransferExitOutcome: Equatable {
    case success
    case deliveryStatusUnknown
    case failure
}

func transferExitOutcome(exitCode: Int32) -> TransferExitOutcome {
    if exitCode == 0 {
        return .success
    }
    if exitCode == 44 || exitCode == P2P_TX_STOPPED_LOCALLY {
        return .deliveryStatusUnknown
    }
    return .failure
}

private enum RxMarkerOwnerStatus {
    case missing
    case live
    case dead
    case malformed
}

private func rxMarkerOwnerStatus(at marker: URL) -> RxMarkerOwnerStatus {
    var metadata = stat()
    guard lstat(marker.path, &metadata) == 0 else {
        return errno == ENOENT ? .missing : .malformed
    }
    guard (metadata.st_mode & S_IFMT) == S_IFREG,
          let raw = try? String(contentsOf: marker, encoding: .utf8) else {
        return .malformed
    }
    let fields = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        .split(separator: "\t", omittingEmptySubsequences: false)
    guard fields.count == 3,
          let ownerPid = Int32(fields[0]), ownerPid > 0,
          !fields[1].isEmpty,
          let timestamp = Double(fields[2]), timestamp.isFinite, timestamp > 0 else {
        return .malformed
    }
    if kill(pid_t(ownerPid), 0) == 0 || errno == EPERM {
        return .live
    }
    return errno == ESRCH ? .dead : .malformed
}

func clearCancelFlag() {
    let flag = STATE_DIR.appendingPathComponent("cancel_transfer.flag")
    let rxMarker = STATE_DIR.appendingPathComponent("rx_in_progress.lock")
    _ = withCancelTransferFlock {
        switch rxMarkerOwnerStatus(at: rxMarker) {
        case .missing, .dead:
            try? FileManager.default.removeItem(at: flag)
        case .live, .malformed:
            break
        }
    }
}

/// Gives `glidedrop-transport serve`/`send` a brief window to transmit a TCP RST over Wi-Fi Direct
/// and clear `rx_in_progress.lock` before tearing down the P2P Wi-Fi interface.
func waitForTcpResetGraceBeforeWifiRestore(
    maxWaitSeconds: TimeInterval = 0.45,
    hadP2pSession: Bool,
    waitSendProcesses: Bool
) {
    let rxLock = STATE_DIR.appendingPathComponent("rx_in_progress.lock")
    let minGraceSeconds: TimeInterval = hadP2pSession ? 0.12 : 0.0
    let start = Date()
    let deadline = start.addingTimeInterval(maxWaitSeconds)
    while Date() < deadline {
        let elapsed = Date().timeIntervalSince(start)
        let rxActive = FileManager.default.fileExists(atPath: rxLock.path)
        let sendRunning = waitSendProcesses && runProcessCapture("/usr/bin/pgrep", ["-f", "glidedrop-transport send"]).0 == 0
        if !rxActive && !sendRunning && elapsed >= minGraceSeconds {
            break
        }
        Thread.sleep(forTimeInterval: 0.03)
    }
}

let TX_LOCK_TTL_SECONDS: TimeInterval = 180.0
let P2P_TX_STOPPED_LOCALLY: Int32 = -1
let MAX_ENCRYPTED_BLE_ARCHIVE_BYTES = 30_000_000
let BLE_RAW_PRECHECK_MAX_BYTES: Int64 = 120_000_000
let BLE_AUTO_FALLBACK_MAX_RAW_BYTES: Int64 = 5_000_000
let MAX_BLE_META_BYTES = 1_048_576
let MAX_DVZIP_ITEMS = 10_000
let MAX_DVZIP_DEPTH = 64

func shouldAllowBleAutoFallback(fileCount: Int, totalRawBytes: Int64, txExitCode: Int32? = nil) -> Bool {
    if let code = txExitCode, code == P2P_TX_STOPPED_LOCALLY || (43...47).contains(code) {
        return false
    }
    if fileCount > 0 && totalRawBytes > BLE_AUTO_FALLBACK_MAX_RAW_BYTES {
        return false
    }
    return true
}

func shouldRetryP2pTx(fileCount: Int, totalRawBytes: Int64, txExitCode: Int32, elapsed: TimeInterval, cancelled: Bool) -> Bool {
    return txExitCode != 0 && txExitCode != P2P_TX_STOPPED_LOCALLY && !(43...47).contains(txExitCode) && !cancelled && elapsed < 15.0 &&
        !shouldAllowBleAutoFallback(fileCount: fileCount, totalRawBytes: totalRawBytes, txExitCode: txExitCode)
}

struct BleSenderActivityDeadline {
    let startedAt: TimeInterval
    private var lastActivityAt: TimeInterval?

    init(startedAt: TimeInterval = Date().timeIntervalSince1970) {
        self.startedAt = startedAt
    }

    mutating func hasTimedOut(transferStarted: Bool, progressUpdatedAt: TimeInterval?, now: TimeInterval) -> Bool {
        guard transferStarted else { return now - startedAt >= 300.0 }
        // Opening L2CAP ends the startup deadline; only inactivity can expire a live send.
        let previousActivity = lastActivityAt ?? now
        if let updatedAt = progressUpdatedAt, updatedAt.isFinite, updatedAt >= startedAt, updatedAt <= now {
            lastActivityAt = max(previousActivity, updatedAt)
        } else {
            lastActivityAt = previousActivity
        }
        return now - (lastActivityAt ?? now) >= 300.0
    }
}

func senderProgressUpdatedAt(stateDir: URL = STATE_DIR) -> TimeInterval? {
    guard let data = try? Data(contentsOf: stateDir.appendingPathComponent("transfer_progress.json")),
          let progress = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
          progress["active"] as? Bool == true, progress["direction"] as? String == "Sending" else { return nil }
    return progress["updatedAt"] as? Double
}

func writeTxInProgressLock(timestamp: TimeInterval = Date().timeIntervalSince1970) {
    let txLock = STATE_DIR.appendingPathComponent("tx_in_progress.lock")
    ensurePrivateStateDir(STATE_DIR)
    if let data = String(timestamp).data(using: .utf8) {
        _ = writeAtomicPrivateFile(data: data, to: txLock)
    }
}

func hasActiveTxInProgressLock(now: TimeInterval = Date().timeIntervalSince1970) -> Bool {
    let txLock = STATE_DIR.appendingPathComponent("tx_in_progress.lock")
    guard FileManager.default.fileExists(atPath: txLock.path) else { return false }
    var isFresh = false
    if let raw = try? String(contentsOf: txLock, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
       let ts = Double(raw) {
        isFresh = (now - ts) < TX_LOCK_TTL_SECONDS
    } else if let attrs = try? FileManager.default.attributesOfItem(atPath: txLock.path),
              let mtime = attrs[.modificationDate] as? Date {
        isFresh = (now - mtime.timeIntervalSince1970) < TX_LOCK_TTL_SECONDS
    }
    if !isFresh {
        try? FileManager.default.removeItem(at: txLock)
        return false
    }
    return true
}

let PREV_WIFI_FILE = STATE_DIR.appendingPathComponent("previous_wifi_ssid.txt")
let HOTSPOT_SESSION_FILE = STATE_DIR.appendingPathComponent("hotspot_session.json")
let WARP_PAUSED_FILE = STATE_DIR.appendingPathComponent("warp_was_active.flag")
let LAN_FALLBACK_FILE = STATE_DIR.appendingPathComponent("lan_fallback_active.flag")

struct HotspotSession: Codable, Equatable {
    let ssid: String
    let interfaceName: String
    let gatewayIp: String
    let cidr: String
}

func loadHotspotSession() -> HotspotSession? {
    guard let d = try? Data(contentsOf: HOTSPOT_SESSION_FILE),
          let obj = try? JSONDecoder().decode(HotspotSession.self, from: d),
          !obj.ssid.isEmpty,
          isRfc1918Ipv4(obj.gatewayIp) else {
        return nil
    }
    return obj
}

func clearHotspotSession() {
    try? FileManager.default.removeItem(at: HOTSPOT_SESSION_FILE)
}

func resolveWarpCliPath() -> String? {
    let candidates = [
        "/Applications/Cloudflare WARP.app/Contents/Resources/warp-cli",
        "/usr/local/bin/warp-cli",
        "/opt/homebrew/bin/warp-cli"
    ]
    for path in candidates {
        if FileManager.default.isExecutableFile(atPath: path) {
            return path
        }
    }
    return nil
}

/// Pauses Cloudflare WARP before associating `en0` with an offline `DIRECT-*` Wi-Fi Direct SSID.
/// Without an explicit manual disconnect, WARP's Happy Eyeballs check times out at ~36s on offline P2P
/// networks and activates its fail-closed base firewall (`catch all policy Deny`), dropping offline P2P subnet traffic.
/// Returns `true` if WARP is absent or cleanly disconnected; `false` if corporate MDM locked the WARP switch.
func pauseCloudflareWarpIfNeeded() -> Bool {
    guard let warpCli = resolveWarpCliPath() else { return true }
    let (_, statusOut) = runProcessCapture(warpCli, ["--accept-tos", "status"])
    if statusOut.isEmpty { return true }

    if statusOut.contains("Status update: Disconnected") && statusOut.contains("Manual Disconnection") {
        return true
    }

    let (_, settingsOut) = runProcessCapture(warpCli, ["--accept-tos", "settings"])
    let wasActive = statusOut.contains("Status update: Connected") ||
                    statusOut.contains("Status update: Connecting") ||
                    settingsOut.contains("Always On: true")
    guard wasActive else { return true }

    if settingsOut.contains("Switch Locked: true") {
        print("[BLE-Daemon] Cloudflare WARP switch is locked by organization policy — cannot disconnect for offline P2P")
        fflush(stdout)
        return false
    }

    if let flagData = String(Date().timeIntervalSince1970).data(using: .utf8) {
        ensurePrivateStateDir(STATE_DIR)
        _ = writeAtomicPrivateFile(data: flagData, to: WARP_PAUSED_FILE)
    }
    _ = runProcessCapture(warpCli, ["--accept-tos", "disconnect"])

    let deadline = Date().addingTimeInterval(2.0)
    while Date() < deadline {
        let (_, checkOut) = runProcessCapture(warpCli, ["--accept-tos", "status"])
        if checkOut.contains("Status update: Disconnected") {
            print("[BLE-Daemon] Paused Cloudflare WARP for offline 5GHz Wi-Fi Direct transfer")
            fflush(stdout)
            return true
        }
        Thread.sleep(forTimeInterval: 0.15)
    }

    try? FileManager.default.removeItem(at: WARP_PAUSED_FILE)
    print("[BLE-Daemon] Warning: Cloudflare WARP did not transition to Disconnected")
    fflush(stdout)
    return false
}

func keepCloudflareWarpPausedIfFlagged() {
    guard FileManager.default.fileExists(atPath: WARP_PAUSED_FILE.path),
          let warpCli = resolveWarpCliPath() else { return }
    let (_, statusOut) = runProcessCapture(warpCli, ["--accept-tos", "status"])
    if !statusOut.isEmpty && !statusOut.contains("Status update: Disconnected") {
        print("[BLE-Daemon] Re-pausing Cloudflare WARP after auto-connect timer")
        fflush(stdout)
        _ = runProcessCapture(warpCli, ["--accept-tos", "disconnect"])
    }
}

/// Enforces the WARP pause at most once per `interval` during P2P join/transfer wait loops
/// because Always-On Zero Trust profiles can auto-reconnect WARP immediately on SSID change.
func keepCloudflareWarpPausedPeriodically(lastChecked: inout Date, interval: TimeInterval = 2.5) {
    let now = Date()
    if now.timeIntervalSince(lastChecked) >= interval {
        lastChecked = now
        keepCloudflareWarpPausedIfFlagged()
    }
}

func resumeCloudflareWarpIfNeeded() {
    guard FileManager.default.fileExists(atPath: WARP_PAUSED_FILE.path) else { return }
    defer { try? FileManager.default.removeItem(at: WARP_PAUSED_FILE) }
    guard let warpCli = resolveWarpCliPath() else { return }
    _ = runProcessCapture(warpCli, ["--accept-tos", "connect"])
    print("[BLE-Daemon] Resumed Cloudflare WARP connection")
    fflush(stdout)
}

private let wifiInterfaceCacheLock = NSLock()
private var _cachedWifiInterface: String? = nil

func getWifiInterfaceName() -> String {
    wifiInterfaceCacheLock.lock()
    if let cached = _cachedWifiInterface, !cached.isEmpty {
        wifiInterfaceCacheLock.unlock()
        return cached
    }
    wifiInterfaceCacheLock.unlock()
    if let name = CWWiFiClient.shared().interface()?.interfaceName, !name.isEmpty {
        wifiInterfaceCacheLock.lock()
        _cachedWifiInterface = name
        wifiInterfaceCacheLock.unlock()
        return name
    }
    if let names = CWWiFiClient.shared().interfaceNames(), let first = names.first, !first.isEmpty {
        wifiInterfaceCacheLock.lock()
        _cachedWifiInterface = first
        wifiInterfaceCacheLock.unlock()
        return first
    }
    let (_, out) = runProcessCapture("/usr/sbin/networksetup", ["-listallhardwareports"])
    let lines = out.components(separatedBy: "\n")
    var isWifiPort = false
    for line in lines {
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        if trimmed.hasPrefix("Hardware Port:") {
            let portName = trimmed.replacingOccurrences(of: "Hardware Port:", with: "").trimmingCharacters(in: .whitespaces).lowercased()
            isWifiPort = portName.contains("wi-fi") || portName.contains("wifi") || portName.contains("airport") || portName.contains("wlan")
        } else if isWifiPort && trimmed.hasPrefix("Device:") {
            let dev = trimmed.replacingOccurrences(of: "Device:", with: "").trimmingCharacters(in: .whitespaces)
            if !dev.isEmpty {
                wifiInterfaceCacheLock.lock()
                _cachedWifiInterface = dev
                wifiInterfaceCacheLock.unlock()
                return dev
            }
        }
    }
    // Do not permanently cache fallback "en0" when lookup fails
    return "en0"
}

func parseAirportNetworkSsid(_ output: String) -> String {
    guard output.contains("Current Wi-Fi Network: ") else { return "" }
    let name = output.components(separatedBy: "Current Wi-Fi Network: ").last?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    if name.isEmpty || name.contains("not associated") {
        return ""
    }
    return name
}

func currentRawWifiSsid(on iface: String = getWifiInterfaceName()) -> String {
    if let ssid = CWWiFiClient.shared().interface(withName: iface)?.ssid(), !ssid.isEmpty {
        return ssid
    }
    let (_, out) = runProcessCapture("/usr/sbin/networksetup", ["-getairportnetwork", iface])
    return parseAirportNetworkSsid(out)
}

func currentWifiRouterIp(on iface: String = getWifiInterfaceName()) -> String? {
    let cleanIface = iface.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !cleanIface.isEmpty else { return nil }

    func validRouterCandidate(_ raw: String?) -> String? {
        guard let raw = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !raw.isEmpty,
              let v = parseIpv4Address(raw) else { return nil }
        if (v & 0xFF00_0000) == 0 || v == 0xFFFF_FFFF { return nil }
        if (v & 0xFF00_0000) == 0x7F00_0000 { return nil }
        if (v & 0xF000_0000) == 0xE000_0000 { return nil }
        return raw
    }

    if let store = SCDynamicStoreCreate(nil, "GlideDrop" as CFString, nil, nil),
       let dict = SCDynamicStoreCopyValue(store, "State:/Network/Interface/\(cleanIface)/IPv4" as CFString) as? [String: Any],
       let router = validRouterCandidate(dict["Router"] as? String) {
        return router
    }

    let (rc, ipconfigOut) = runProcessCapture("/usr/sbin/ipconfig", ["getoption", cleanIface, "router"])
    if rc == 0, let router = validRouterCandidate(ipconfigOut) {
        return router
    }

    let (routeRc, routeOut) = runProcessCapture("/sbin/route", ["-n", "get", "default"])
    if routeRc == 0 {
        var routeIface: String?
        var routeGateway: String?
        for line in routeOut.components(separatedBy: "\n") {
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("interface:") {
                routeIface = trimmed.replacingOccurrences(of: "interface:", with: "").trimmingCharacters(in: .whitespacesAndNewlines)
            } else if trimmed.hasPrefix("gateway:") {
                routeGateway = trimmed.replacingOccurrences(of: "gateway:", with: "").trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        if routeIface == cleanIface, let router = validRouterCandidate(routeGateway) {
            return router
        }
    }

    return nil
}

func currentWifiSsid() -> String {
    let name = currentRawWifiSsid()
    if name.hasPrefix("DIRECT-") {
        return ""
    }
    return name
}

/// True when the interface still reports the expected SSID, or when macOS redacts the SSID
/// (no Location authorization) so the name cannot contradict the interface-state association.
func wifiSsidConsistent(on iface: String, expected: String) -> Bool {
    let current = currentRawWifiSsid(on: iface)
    return current.isEmpty || current == expected
}

private var locationAuthManager: CLLocationManager?

func isLocationAuthorizedForWifiNames() -> Bool {
    let status = CLLocationManager().authorizationStatus
    return status == .authorizedAlways || status == .authorized
}

/// Requests Location authorization (required for macOS to reveal SSID/BSSID) before the first join.
/// Returns true when authorized. If denied or undetermined after the wait, logs where to enable it;
/// the join still proceeds because association is confirmed from interface state.
private let locationPromptLock = NSLock()
private var locationPromptRequested = false

@discardableResult
func requestLocationAuthorizationForWifi(timeout: TimeInterval = 8.0) -> Bool {
    if isLocationAuthorizedForWifiNames() { return true }
    // Only the signed app bundle may ask. The bare ~/.glidedrop/glidedrop-daemon binary is a
    // different code identity, so asking from it creates a second, separate Location prompt.
    // Ask at most once per process, and never again once the user has decided (denied/restricted).
    guard Bundle.main.bundleIdentifier != nil else { return false }
    let status = CLLocationManager().authorizationStatus
    locationPromptLock.lock()
    let shouldAsk = (status == .notDetermined && !locationPromptRequested)
    if shouldAsk { locationPromptRequested = true }
    locationPromptLock.unlock()
    if shouldAsk {
        DispatchQueue.main.async {
            if locationAuthManager == nil { locationAuthManager = CLLocationManager() }
            locationAuthManager?.requestWhenInUseAuthorization()
        }
        if !Thread.isMainThread {
            let deadline = Date().addingTimeInterval(timeout)
            while Date() < deadline {
                if CLLocationManager().authorizationStatus != .notDetermined { break }
                Thread.sleep(forTimeInterval: 0.2)
            }
        }
    }
    if isLocationAuthorizedForWifiNames() { return true }
    print("[BLE-Daemon] Location access is not granted, so macOS hides Wi-Fi names. Enable it in System Settings > Privacy & Security > Location Services > GlideDrop. Continuing with interface-state association.")
    fflush(stdout)
    return false
}

private let savedHomeWifiLock = NSLock()
private var savedHomeWifiSsid: String = ""

func setSavedHomeWifiSsid(_ ssid: String) {
    savedHomeWifiLock.lock()
    savedHomeWifiSsid = ssid
    savedHomeWifiLock.unlock()
}

func getSavedHomeWifiSsid() -> String {
    savedHomeWifiLock.lock()
    let value = savedHomeWifiSsid
    savedHomeWifiLock.unlock()
    return value
}

private func redactSsidForLog(_ ssid: String) -> String {
    if ssid.isEmpty { return "<empty>" }
    return ssid.hasPrefix("DIRECT-") ? "DIRECT-****" : "<redacted-ssid>"
}

private func redactWifiLogDetail(_ text: String, ssid: String, pass: String = "") -> String {
    var out = text
    if !ssid.isEmpty {
        out = out.replacingOccurrences(of: ssid, with: redactSsidForLog(ssid))
    }
    if !pass.isEmpty {
        out = out.replacingOccurrences(of: pass, with: "<redacted>")
    }
    return out
}

func saveCurrentWifiSsid() {
    requestLocationAuthorizationForWifi()
    // Record only from reliable data (a readable, non-P2P current association). Never guess from the
    // preferred list; if the name is hidden, restore falls back to re-enabling auto-join.
    let ssid = currentWifiSsid()
    if ssid.isEmpty {
        setSavedHomeWifiSsid("")
        if !currentRawWifiSsid().hasPrefix("DIRECT-") { try? FileManager.default.removeItem(at: PREV_WIFI_FILE) }
        print("[BLE-Daemon] Home Wi-Fi name unavailable; will restore by re-enabling auto-join.")
        fflush(stdout)
    } else {
        setSavedHomeWifiSsid(ssid)
        ensurePrivateStateDir(STATE_DIR)
        if let d = ssid.data(using: .utf8) {
            writeAtomicPrivateFile(data: d, to: PREV_WIFI_FILE)
        }
        print("[BLE-Daemon] Preserved home Wi-Fi network: '\(redactSsidForLog(ssid))'")
        fflush(stdout)
    }
}

private let wifiServiceCacheLock = NSLock()
private var _cachedWifiServiceName: String?

func getWifiServiceName() -> String {
    wifiServiceCacheLock.lock()
    if let cached = _cachedWifiServiceName {
        wifiServiceCacheLock.unlock()
        return cached
    }
    wifiServiceCacheLock.unlock()
    let iface = getWifiInterfaceName()
    let (_, out) = runProcessCapture("/usr/sbin/networksetup", ["-listnetworkserviceorder"])
    let lines = out.components(separatedBy: "\n")
    var lastService = ""
    for line in lines {
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        let clean = trimmed.trimmingCharacters(in: CharacterSet(charactersIn: "* \t"))
        if clean.hasPrefix("(") && clean.contains(")") {
            if let closeParen = clean.firstIndex(of: ")") {
                let name = String(clean[clean.index(after: closeParen)...]).trimmingCharacters(in: .whitespaces)
                if !name.isEmpty {
                    lastService = name
                }
            }
        } else if trimmed.contains("Device: \(iface)") {
            if !lastService.isEmpty {
                wifiServiceCacheLock.lock()
                _cachedWifiServiceName = lastService
                wifiServiceCacheLock.unlock()
                return lastService
            }
        }
    }
    return "Wi-Fi"
}

let PREV_PROXY_FILE = STATE_DIR.appendingPathComponent("prev_proxy_settings.json")

struct ProxyEndpointConfig: Codable {
    let enabled: Bool
    let server: String
    let port: Int
    let authenticated: Bool
}

struct AppliedProxyTarget: Codable {
    let host: String
    let port: Int
    let cidr: String
}

struct SavedProxySettings: Codable {
    let service: String
    let socks: ProxyEndpointConfig
    let http: ProxyEndpointConfig
    let https: ProxyEndpointConfig
    let bypassDomains: [String]
    let appliedTarget: AppliedProxyTarget?
}

func parseProxyOutput(_ output: String) -> ProxyEndpointConfig {
    var enabled = false
    var server = ""
    var port = 0
    var authenticated = false
    for line in output.components(separatedBy: "\n") {
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        let lower = trimmed.lowercased()
        if lower.hasPrefix("enabled:") {
            let val = trimmed.components(separatedBy: ":").last?.trimmingCharacters(in: .whitespaces).lowercased() ?? ""
            enabled = (val == "yes")
        } else if lower.hasPrefix("server:") {
            server = trimmed.components(separatedBy: ":").dropFirst().joined(separator: ":").trimmingCharacters(in: .whitespaces)
        } else if lower.hasPrefix("port:") {
            if let p = Int(trimmed.components(separatedBy: ":").last?.trimmingCharacters(in: .whitespaces) ?? "") {
                port = p
            }
        } else if lower.hasPrefix("authenticated proxy enabled:") {
            let val = trimmed.components(separatedBy: ":").last?.trimmingCharacters(in: .whitespaces) ?? ""
            authenticated = (val == "1" || val.lowercased() == "yes")
        }
    }
    return ProxyEndpointConfig(enabled: enabled, server: server, port: port, authenticated: authenticated)
}

func parseBypassDomainsOutput(_ output: String) -> [String] {
    var domains: [String] = []
    for line in output.components(separatedBy: "\n") {
        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty || trimmed.contains("aren't any bypass domains") {
            continue
        }
        domains.append(trimmed)
    }
    return domains
}

private let proxyStateLock = NSLock()
private var _proxyEnabledInCurrentProcess = false

func setProxyEnabledInCurrentProcess(_ val: Bool) {
    proxyStateLock.lock()
    _proxyEnabledInCurrentProcess = val
    proxyStateLock.unlock()
}

func isProxyEnabledInCurrentProcess() -> Bool {
    proxyStateLock.lock()
    defer { proxyStateLock.unlock() }
    return _proxyEnabledInCurrentProcess
}

private let activeChildTxLock = NSLock()
private var activeChildTxProcess: Process?

func withProxyStateFileLock<T>(_ body: () -> T) -> T {
    let lockPath = STATE_DIR.appendingPathComponent("proxy_state.lock").path
    let fd = open(lockPath, O_CREAT | O_RDWR | O_NOFOLLOW, 0o600)
    if fd >= 0 {
        flock(fd, LOCK_EX)
        defer {
            flock(fd, LOCK_UN)
            close(fd)
        }
        return body()
    }
    return body()
}

func isTcpPortReachable(host: String, port: Int, timeoutMs: Int = 200) -> Bool {
    guard !host.isEmpty, port > 0, port <= 65535 else { return false }
    var hints = addrinfo()
    hints.ai_family = AF_UNSPEC
    hints.ai_socktype = SOCK_STREAM
    hints.ai_flags = AI_NUMERICHOST
    var res: UnsafeMutablePointer<addrinfo>?
    let portStr = String(port)
    if getaddrinfo(host, portStr, &hints, &res) != 0 {
        hints.ai_flags = 0
        guard getaddrinfo(host, portStr, &hints, &res) == 0 else {
            return false
        }
    }
    guard let firstInfo = res else { return false }
    defer { freeaddrinfo(firstInfo) }

    var ptr: UnsafeMutablePointer<addrinfo>? = firstInfo
    while let info = ptr {
        let sock = socket(info.pointee.ai_family, info.pointee.ai_socktype, info.pointee.ai_protocol)
        if sock >= 0 {
            let flags = fcntl(sock, F_GETFL, 0)
            if flags >= 0 && fcntl(sock, F_SETFL, flags | O_NONBLOCK) >= 0 {
                let connRes = connect(sock, info.pointee.ai_addr, info.pointee.ai_addrlen)
                if connRes == 0 {
                    close(sock)
                    return true
                }
                if errno == EINPROGRESS {
                    var pollFd = pollfd(fd: sock, events: Int16(POLLOUT), revents: 0)
                    var pollRes: Int32 = -1
                    repeat {
                        pollRes = poll(&pollFd, 1, Int32(timeoutMs))
                    } while pollRes < 0 && errno == EINTR
                    if pollRes > 0 && (pollFd.revents & Int16(POLLOUT)) != 0 && (pollFd.revents & Int16(POLLERR | POLLNVAL)) == 0 {
                        var err: Int32 = 0
                        var errLen = socklen_t(MemoryLayout<Int32>.size)
                        if getsockopt(sock, SOL_SOCKET, SO_ERROR, &err, &errLen) == 0 && err == 0 {
                            close(sock)
                            return true
                        }
                    }
                }
            }
            close(sock)
        }
        ptr = info.pointee.ai_next
    }
    return false
}

func shouldClearFallbackP2pProxy(
    _ cfg: ProxyEndpointConfig,
    session: ActiveP2pSession?,
    currentRouterIp: String? = nil
) -> Bool {
    if let s = session, !cfg.server.isEmpty {
        if cfg.server == s.gatewayIp || (!s.cidr.isEmpty && cidrContains(cidr: s.cidr, ip: cfg.server)) {
            return true
        }
    }
    if let router = currentRouterIp?.trimmingCharacters(in: .whitespacesAndNewlines),
       !router.isEmpty,
       !cfg.server.isEmpty {
        if cfg.server == router {
            return true
        }
        if let routerCidr = deriveIpv4Cidr(ip: router), cidrContains(cidr: routerCidr, ip: cfg.server) {
            return true
        }
    }
    if cfg.enabled && (cfg.server == "127.0.0.1" || cfg.server == "::1") {
        let trackedPort = session?.proxyPort ?? 0
        if trackedPort > 0 && cfg.port == trackedPort {
            return true
        }
    }
    return false
}

func enableMacInternetProxy(host: String, port: Int, cidr: String? = nil) {
    let cleanHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !cleanHost.isEmpty, port >= 1 && port <= 65535 else {
        print("[BLE-Daemon] Cellular internet sharing disabled or invalid endpoint (\(cleanHost):\(port)) — skipping macOS system proxy")
        fflush(stdout)
        return
    }
    let activeSession = loadActiveP2pSession()
    let sessionCidr = (cidr?.isEmpty == false ? cidr! : nil)
        ?? (activeSession?.cidr.isEmpty == false ? activeSession?.cidr : nil)
        ?? deriveIpv4Cidr(ip: cleanHost)
        ?? ""
    let isLoopback = (cleanHost == "127.0.0.1" || cleanHost == "::1")
    if !isLoopback {
        guard isValidP2pGatewayIp(cleanHost) else {
            print("[BLE-Daemon] Non-P2P host \(cleanHost) — skipping macOS system proxy")
            fflush(stdout)
            return
        }
        if currentWifiP2pIp(matchingGateway: cleanHost, matchingCidr: sessionCidr.isEmpty ? nil : sessionCidr).isEmpty {
            print("[BLE-Daemon] No active P2P Wi-Fi Direct IP matching \(sessionCidr) — skipping proxy setup for \(cleanHost):\(port)")
            fflush(stdout)
            return
        }
    }

    guard isTcpPortReachable(host: cleanHost, port: port, timeoutMs: 500) else {
        print("[BLE-Daemon] Peer proxy \(cleanHost):\(port) unreachable or disabled — skipping macOS system proxy")
        fflush(stdout)
        return
    }

    withProxyStateFileLock {
        setProxyEnabledInCurrentProcess(true)
        let service = getWifiServiceName()

        // 1. Snapshot previous proxy settings if not already snapshotted
        if !FileManager.default.fileExists(atPath: PREV_PROXY_FILE.path) {
            let (_, socksOut) = runProcessCapture("/usr/sbin/networksetup", ["-getsocksfirewallproxy", service])
            let (_, httpOut) = runProcessCapture("/usr/sbin/networksetup", ["-getwebproxy", service])
            let (_, httpsOut) = runProcessCapture("/usr/sbin/networksetup", ["-getsecurewebproxy", service])
            let (_, bypassOut) = runProcessCapture("/usr/sbin/networksetup", ["-getproxybypassdomains", service])

            let saved = SavedProxySettings(
                service: service,
                socks: parseProxyOutput(socksOut),
                http: parseProxyOutput(httpOut),
                https: parseProxyOutput(httpsOut),
                bypassDomains: parseBypassDomainsOutput(bypassOut),
                appliedTarget: AppliedProxyTarget(host: cleanHost, port: port, cidr: sessionCidr)
            )
            if let data = try? JSONEncoder().encode(saved) {
                ensurePrivateStateDir(STATE_DIR)
                writeAtomicPrivateFile(data: data, to: PREV_PROXY_FILE)
                print("[BLE-Daemon] Snapshotted existing proxy settings for \(service) to \(PREV_PROXY_FILE.lastPathComponent)")
                fflush(stdout)
            }
        }

        // 2. Configure proxy bypass domains: preserve user's existing bypass domains alongside P2P / local bypasses
        var bypassList: [String] = []
        for entry in [sessionCidr, "localhost", "127.0.0.1", "::1", "*.local", "169.254/16"] {
            if !entry.isEmpty && !bypassList.contains(entry) {
                bypassList.append(entry)
            }
        }
        if let savedData = try? Data(contentsOf: PREV_PROXY_FILE),
           let savedObj = try? JSONDecoder().decode(SavedProxySettings.self, from: savedData) {
            for d in savedObj.bypassDomains {
                if !bypassList.contains(d) && !d.isEmpty {
                    bypassList.append(d)
                }
            }
        }
        var bypassArgs = ["-setproxybypassdomains", service]
        bypassArgs.append(contentsOf: bypassList)
        _ = runProcessCapture("/usr/sbin/networksetup", bypassArgs)

        // 3. Configure SOCKS5 proxy
        _ = runProcessCapture("/usr/sbin/networksetup", ["-setsocksfirewallproxy", service, cleanHost, String(port)])
        _ = runProcessCapture("/usr/sbin/networksetup", ["-setsocksfirewallproxystate", service, "on"])

        // 4. Configure Web (HTTP) proxy
        _ = runProcessCapture("/usr/sbin/networksetup", ["-setwebproxy", service, cleanHost, String(port)])
        _ = runProcessCapture("/usr/sbin/networksetup", ["-setwebproxystate", service, "on"])

        // 5. Configure Secure Web (HTTPS) proxy
        _ = runProcessCapture("/usr/sbin/networksetup", ["-setsecurewebproxy", service, cleanHost, String(port)])
        _ = runProcessCapture("/usr/sbin/networksetup", ["-setsecurewebproxystate", service, "on"])

        print("[BLE-Daemon] Dual-Protocol embedded proxy active for \(service) -> \(cleanHost):\(port) (SOCKS5 + HTTP CONNECT/Forward)")
        fflush(stdout)
    }
}

func disableMacInternetProxy() {
    withProxyStateFileLock {
        defer { setProxyEnabledInCurrentProcess(false) }
        let defaultService = getWifiServiceName()
        var targetService = defaultService
        let activeSession = loadActiveP2pSession()

        if FileManager.default.fileExists(atPath: PREV_PROXY_FILE.path) {
            if let data = try? Data(contentsOf: PREV_PROXY_FILE),
               let saved = try? JSONDecoder().decode(SavedProxySettings.self, from: data) {
                targetService = saved.service.isEmpty ? defaultService : saved.service

                // Restore SOCKS5
                if saved.socks.enabled && !saved.socks.server.isEmpty && saved.socks.port > 0 {
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setsocksfirewallproxy", targetService, saved.socks.server, String(saved.socks.port)])
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setsocksfirewallproxystate", targetService, "on"])
                } else {
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setsocksfirewallproxy", targetService, "", "0"])
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setsocksfirewallproxystate", targetService, "off"])
                }

                // Restore Web Proxy
                if saved.http.enabled && !saved.http.server.isEmpty && saved.http.port > 0 {
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setwebproxy", targetService, saved.http.server, String(saved.http.port)])
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setwebproxystate", targetService, "on"])
                } else {
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setwebproxy", targetService, "", "0"])
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setwebproxystate", targetService, "off"])
                }

                // Restore Secure Web Proxy
                if saved.https.enabled && !saved.https.server.isEmpty && saved.https.port > 0 {
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setsecurewebproxy", targetService, saved.https.server, String(saved.https.port)])
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setsecurewebproxystate", targetService, "on"])
                } else {
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setsecurewebproxy", targetService, "", "0"])
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setsecurewebproxystate", targetService, "off"])
                }

                // Restore bypass domains
                if !saved.bypassDomains.isEmpty {
                    var args = ["-setproxybypassdomains", targetService]
                    args.append(contentsOf: saved.bypassDomains)
                    _ = runProcessCapture("/usr/sbin/networksetup", args)
                } else {
                    _ = runProcessCapture("/usr/sbin/networksetup", ["-setproxybypassdomains", targetService, "Empty"])
                }
                print("[BLE-Daemon] Restored original proxy settings on \(targetService)")
                fflush(stdout)
            }
            try? FileManager.default.removeItem(at: PREV_PROXY_FILE)
        } else {
            // Fallback: If no snapshot file exists, only clear stale tracked/P2P proxy state (never unrelated local proxies)
            let fallbackRouterIp: String? = currentRawWifiSsid().hasPrefix("DIRECT-") ? currentWifiRouterIp(on: getWifiInterfaceName()) : nil
            let (_, socksOut) = runProcessCapture("/usr/sbin/networksetup", ["-getsocksfirewallproxy", targetService])
            let socksCfg = parseProxyOutput(socksOut)
            if shouldClearFallbackP2pProxy(socksCfg, session: activeSession, currentRouterIp: fallbackRouterIp) {
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setsocksfirewallproxy", targetService, "", "0"])
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setsocksfirewallproxystate", targetService, "off"])
            }

            let (_, httpOut) = runProcessCapture("/usr/sbin/networksetup", ["-getwebproxy", targetService])
            let httpCfg = parseProxyOutput(httpOut)
            if shouldClearFallbackP2pProxy(httpCfg, session: activeSession, currentRouterIp: fallbackRouterIp) {
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setwebproxy", targetService, "", "0"])
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setwebproxystate", targetService, "off"])
            }

            let (_, httpsOut) = runProcessCapture("/usr/sbin/networksetup", ["-getsecurewebproxy", targetService])
            let httpsCfg = parseProxyOutput(httpsOut)
            if shouldClearFallbackP2pProxy(httpsCfg, session: activeSession, currentRouterIp: fallbackRouterIp) {
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setsecurewebproxy", targetService, "", "0"])
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setsecurewebproxystate", targetService, "off"])
            }
        }
    }
}

private let wifiRestoreMutex = NSLock()

func withWifiRestoreLock<T>(_ body: () -> T) -> T {
    wifiRestoreMutex.lock()
    defer { wifiRestoreMutex.unlock() }
    ensurePrivateStateDir(STATE_DIR)
    let lockPath = STATE_DIR.appendingPathComponent("wifi_restore.lock").path
    let fd = open(lockPath, O_CREAT | O_RDWR | O_NOFOLLOW, 0o600)
    if fd >= 0 {
        flock(fd, LOCK_EX)
        defer {
            flock(fd, LOCK_UN)
            close(fd)
        }
        return body()
    }
    return body()
}

func isValidRestorableWifiSsid(_ ssid: String) -> Bool {
    let bytes = ssid.utf8.count
    guard bytes >= 1 && bytes <= 32 else { return false }
    if ssid.hasPrefix("DIRECT-") || ssid.hasPrefix("-") { return false }
    return !ssid.unicodeScalars.contains { $0.value < 0x20 || $0.value == 0x7F }
}

func resolveRestorableHomeWifiSsid(
    inMemorySsid: String = getSavedHomeWifiSsid(),
    prevWifiFile: URL = PREV_WIFI_FILE
) -> String {
    let cleanMem = inMemorySsid.trimmingCharacters(in: .whitespacesAndNewlines)
    if isValidRestorableWifiSsid(cleanMem) {
        return cleanMem
    }
    if let diskRaw = try? String(contentsOf: prevWifiFile, encoding: .utf8) {
        let cleanDisk = diskRaw.trimmingCharacters(in: .whitespacesAndNewlines)
        if isValidRestorableWifiSsid(cleanDisk) {
            return cleanDisk
        }
    }
    return ""
}

func restoreMacInternetWifi(ssid: String = "DIRECT-") {
    withWifiRestoreLock {
        let activeSession = loadActiveP2pSession()
        let hotspotSession = loadHotspotSession()
        disableMacInternetProxy()
        try? FileManager.default.removeItem(at: LAN_FALLBACK_FILE)
        try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt"))
        clearP2pSessionTokens()
        clearOutgoingP2pToken()

        let iface = getWifiInterfaceName()
        // 1. ALWAYS unconditionally remove any ephemeral P2P / temporary hotspot network from preferred list and Keychain
        var preferredKnownNetworks: [String] = []
        let (_, prefOut) = runProcessCapture("/usr/sbin/networksetup", ["-listpreferredwirelessnetworks", iface])
        for net in prefOut.components(separatedBy: "\n") {
            let trimmed = net.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.hasPrefix("DIRECT-") || (hotspotSession != nil && trimmed == hotspotSession!.ssid) {
                forgetWifiDirectProfile(iface: iface, ssid: trimmed)
            } else if !trimmed.hasPrefix("Preferred networks on ") && isValidRestorableWifiSsid(trimmed) {
                preferredKnownNetworks.append(trimmed)
            }
        }
        if ssid.hasPrefix("DIRECT-") && ssid != "DIRECT-" {
            forgetWifiDirectProfile(iface: iface, ssid: ssid)
        }
        if let hs = hotspotSession, !hs.ssid.isEmpty {
            _ = runProcessCapture("/usr/sbin/networksetup", ["-removepreferredwirelessnetwork", iface, hs.ssid])
        }

        func wifiHasNormalIpv4() -> Bool {
            let rawSsid = currentRawWifiSsid()
            if rawSsid.hasPrefix("DIRECT-") { return false }
            if let hs = hotspotSession, !rawSsid.isEmpty && rawSsid == hs.ssid { return false }
            let sessionCidr = activeSession?.cidr ?? loadActiveP2pSession()?.cidr
            let hotspotCidr = hotspotSession?.cidr
            var ifaddr: UnsafeMutablePointer<ifaddrs>?
            guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return false }
            defer { freeifaddrs(ifaddr) }
            for ptr in sequence(first: firstAddr, next: { $0.pointee.ifa_next }) {
                let flags = Int32(ptr.pointee.ifa_flags)
                if (flags & (IFF_UP|IFF_RUNNING|IFF_LOOPBACK)) == (IFF_UP|IFF_RUNNING) {
                    let name = String(cString: ptr.pointee.ifa_name)
                    if name == iface {
                        guard let sa = ptr.pointee.ifa_addr else { continue }
                        if sa.pointee.sa_family == UInt8(AF_INET) {
                            var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                            if getnameinfo(sa, socklen_t(sa.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 {
                                let ip = String(cString: hostname)
                                if isNormalWifiIpv4(ip, activeP2pCidr: sessionCidr, rawWifiSsid: rawSsid) &&
                                    (hotspotCidr == nil || !cidrContains(cidr: hotspotCidr!, ip: ip)) {
                                    return true
                                }
                            }
                        }
                    }
                }
            }
            return false
        }

        // 2. Check if iface is already back on normal Wi-Fi or was never on P2P/hotspot
        let curSsid = currentRawWifiSsid()
        let onHotspot = hotspotSession != nil && (
            (!curSsid.isEmpty && curSsid == hotspotSession!.ssid) ||
            !currentWifiP2pIp(matchingGateway: hotspotSession!.gatewayIp, matchingCidr: hotspotSession!.cidr).isEmpty
        )
        let onP2p = curSsid.hasPrefix("DIRECT-") ||
            !currentWifiP2pIp(matchingGateway: activeSession?.gatewayIp, matchingCidr: activeSession?.cidr).isEmpty ||
            onHotspot
        let savedSsid = resolveRestorableHomeWifiSsid()
        let hasSavedWifiState = !savedSsid.isEmpty || FileManager.default.fileExists(atPath: PREV_WIFI_FILE.path)
        if !onP2p && (wifiHasNormalIpv4() || !hasSavedWifiState) {
            print("[BLE-Daemon] \(iface) already on normal Wi-Fi ('\(redactSsidForLog(curSsid))'). P2P cleanup completed.")
            fflush(stdout)
            setSavedHomeWifiSsid("")
            try? FileManager.default.removeItem(at: PREV_WIFI_FILE)
            clearActiveP2pSession()
            clearHotspotSession()
            resumeCloudflareWarpIfNeeded()
            return
        }

        if wifiHasNormalIpv4() && !onP2p {
            print("[BLE-Daemon] \(iface) connected to normal Wi-Fi. P2P removed from preferred list.")
            fflush(stdout)
            setSavedHomeWifiSsid("")
            try? FileManager.default.removeItem(at: PREV_WIFI_FILE)
            clearActiveP2pSession()
            clearHotspotSession()
            resumeCloudflareWarpIfNeeded()
            return
        }

        print("[BLE-Daemon] Restoring Mac Internet Wi-Fi (disconnecting P2P on \(iface))...")
        fflush(stdout)

        // 3. Resolve target home network to restore from memory or persisted PREV_WIFI_FILE.
        let targetSsid = savedSsid

        // 4. Disassociate iface using CoreWLAN to cleanly detach from P2P when still on P2P
        if onP2p {
            if let cwIface = CWWiFiClient.shared().interface(withName: iface) ?? CWWiFiClient.shared().interface() {
                cwIface.disassociate()
            }
            Thread.sleep(forTimeInterval: 0.5)
        }

        // 5. If target network is known and not yet reconnected, reassociate
        let activeNow = currentWifiSsid()
        if activeNow.isEmpty && !wifiHasNormalIpv4() {
            if let matchedKnownSsid = preferredKnownNetworks.first(where: { $0 == targetSsid }) {
                print("[BLE-Daemon] Fast-reassociating \(iface) to home Wi-Fi '\(redactSsidForLog(matchedKnownSsid))'...")
                fflush(stdout)
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setairportnetwork", iface, matchedKnownSsid])
            } else {
                // Home network unknown: let macOS auto-join its own preferred network by cycling Wi-Fi power.
                print("[BLE-Daemon] Home Wi-Fi unknown; re-enabling auto-join on \(iface).")
                fflush(stdout)
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setairportpower", iface, "off"])
                Thread.sleep(forTimeInterval: 0.5)
                _ = runProcessCapture("/usr/sbin/networksetup", ["-setairportpower", iface, "on"])
            }
        }

        // 6. Wait synchronously up to 3.0s for iface to obtain normal Wi-Fi IPv4 before resuming WARP
        let waitDeadline = Date().addingTimeInterval(3.0)
        while Date() < waitDeadline {
            if wifiHasNormalIpv4() { break }
            Thread.sleep(forTimeInterval: 0.25)
        }

        setSavedHomeWifiSsid("")
        try? FileManager.default.removeItem(at: PREV_WIFI_FILE)
        clearActiveP2pSession()
        clearHotspotSession()
        resumeCloudflareWarpIfNeeded()
        print("[BLE-Daemon] Wi-Fi restored and auto-reassociation completed.")
        fflush(stdout)
    }
}

func hasPendingWifiRestoreState(
    wifiP2pIp: String,
    wifiSsid: String,
    hasPrevProxy: Bool,
    hasPrevWifi: Bool,
    hasWarpPaused: Bool
) -> Bool {
    return !wifiP2pIp.isEmpty ||
        wifiSsid.hasPrefix("DIRECT-") ||
        hasPrevProxy ||
        hasPrevWifi ||
        hasWarpPaused
}

func needsMacInternetWifiRestore() -> Bool {
    if FileManager.default.fileExists(atPath: PREV_PROXY_FILE.path) ||
        FileManager.default.fileExists(atPath: PREV_WIFI_FILE.path) ||
        FileManager.default.fileExists(atPath: WARP_PAUSED_FILE.path) ||
        !currentWifiP2pIp().isEmpty {
        return true
    }
    return hasPendingWifiRestoreState(
        wifiP2pIp: "",
        wifiSsid: currentRawWifiSsid(),
        hasPrevProxy: false,
        hasPrevWifi: false,
        hasWarpPaused: false
    )
}

func readExact(
    _ stream: InputStream,
    count: Int,
    trackProgress: Bool = false,
    fileLabel: String = "Incoming File",
    fileCount: Int = 1,
    timeout: TimeInterval? = nil,
    checkCancel: Bool = false,
    inactivityTimeout: Bool = false,
    onWaitTick: (() -> Void)? = nil,
    onTimeout: (() -> Void)? = nil
) -> Data? {
    guard count >= 0 else { return nil }
    if count == 0 { return Data() }

    let activityLock = NSLock()
    var lastProgressAt = Date()

    func readSync(shouldStop: @escaping () -> Bool) -> Data? {
        var data = Data(count: count)
        var offset = 0
        let startTime = Date()
        var lastEmit = Date.distantPast
        while offset < count {
            if shouldStop() {
                if trackProgress { writeProgressJson(active: false) }
                return nil
            }
            if (trackProgress || checkCancel) && isTransferCancelled() {
                if trackProgress { writeProgressJson(active: false) }
                return nil
            }
            let readCount = data.withUnsafeMutableBytes { ptr -> Int in
                guard let base = ptr.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return -1 }
                return stream.read(base.advanced(by: offset), maxLength: min(32768, count - offset))
            }
            if readCount > 0 {
                offset += readCount
                if inactivityTimeout {
                    activityLock.lock()
                    lastProgressAt = Date()
                    activityLock.unlock()
                }
                if trackProgress {
                    let now = Date()
                    if now.timeIntervalSince(lastEmit) >= 0.35 || offset == count {
                        lastEmit = now
                        let elapsed = max(0.1, now.timeIntervalSince(startTime))
                        let speed = Int64(Double(offset) / elapsed)
                        let rem = Int64(max(0, count - offset))
                        let eta = (speed > 0 && elapsed >= 0.5 && offset >= 65_536) ? (rem / speed) : 0
                        let pct = min(99, (offset * 100) / max(1, count))
                        writeProgressJson(
                            active: true,
                            direction: "Receiving",
                            fileName: fileLabel,
                            fileCount: fileCount,
                            doneBytes: Int64(offset),
                            totalBytes: Int64(count),
                            speedBps: speed,
                            etaSeconds: eta,
                            percent: pct
                        )
                    }
                }
            } else if readCount == 0 {
                let status = stream.streamStatus
                if status == .atEnd || status == .error || status == .closed {
                    if trackProgress { writeProgressJson(active: false) }
                    return nil
                }
                Thread.sleep(forTimeInterval: 0.01)
            } else {
                if trackProgress { writeProgressJson(active: false) }
                return nil
            }
        }
        if trackProgress { writeProgressJson(active: false) }
        return data
    }

    guard let timeout = timeout, timeout > 0 else {
        return readSync { false }
    }

    let lock = NSLock()
    var aborted = false
    var result: Data? = nil
    let sem = DispatchSemaphore(value: 0)
    DispatchQueue.global(qos: .userInitiated).async {
        let d = readSync {
            lock.lock()
            let stop = aborted
            lock.unlock()
            return stop
        }
        lock.lock()
        if !aborted { result = d }
        lock.unlock()
        sem.signal()
    }

    let fixedDeadline = Date().addingTimeInterval(timeout)
    var lastTick = Date()
    while true {
        if (trackProgress || checkCancel) && isTransferCancelled() {
            lock.lock()
            aborted = true
            lock.unlock()
            if trackProgress { writeProgressJson(active: false) }
            onTimeout?()
            return nil
        }
        let deadline: Date
        if inactivityTimeout {
            activityLock.lock()
            deadline = lastProgressAt.addingTimeInterval(timeout)
            activityLock.unlock()
        } else {
            deadline = fixedDeadline
        }
        let remaining = deadline.timeIntervalSinceNow
        if remaining <= 0 {
            lock.lock()
            aborted = true
            lock.unlock()
            if trackProgress { writeProgressJson(active: false) }
            onTimeout?()
            return nil
        }
        let step = min(0.2, remaining)
        if sem.wait(timeout: .now() + step) == .success {
            lock.lock()
            let d = result
            lock.unlock()
            return d
        }
        if let tickCb = onWaitTick, Date().timeIntervalSince(lastTick) >= 2.0 {
            lastTick = Date()
            tickCb()
        }
    }
}

func writeControlBytes(_ stream: OutputStream, data: Data) -> Bool {
    var offset = 0
    let total = data.count
    var idleLoops = 0
    while offset < total {
        if !stream.hasSpaceAvailable {
            let st = stream.streamStatus
            if st == .atEnd || st == .error || st == .closed { return false }
            Thread.sleep(forTimeInterval: 0.001)
            idleLoops += 1
            if idleLoops > 120000 { return false }
            continue
        }
        let written = data.withUnsafeBytes { ptr -> Int in
            guard let base = ptr.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return -1 }
            return stream.write(base.advanced(by: offset), maxLength: min(32768, total - offset))
        }
        if written > 0 {
            idleLoops = 0
            offset += written
        } else if written == 0 {
            let st = stream.streamStatus
            if st == .atEnd || st == .error || st == .closed { return false }
            idleLoops += 1
            if idleLoops > 120000 { return false }
            Thread.sleep(forTimeInterval: 0.002)
        } else {
            return false
        }
    }
    return true
}

func writeAll(
    _ stream: OutputStream,
    data: Data,
    trackProgress: Bool = false,
    fileLabel: String = "Sending File",
    fileCount: Int = 1,
    peerName: String = "",
    clearProgressOnSuccess: Bool = false
) -> Bool {
    if !trackProgress {
        return writeControlBytes(stream, data: data)
    }
    var offset = 0
    let total = data.count
    var idleLoops = 0
    let startTime = Date()
    var lastEmit = Date.distantPast
    var lastLockTouch = Date()
    while offset < total {
        if trackProgress && isTransferCancelled() {
            writeProgressJson(active: false)
            return false
        }
        if !stream.hasSpaceAvailable {
            let st = stream.streamStatus
            if st == .atEnd || st == .error || st == .closed {
                if trackProgress { writeProgressJson(active: false) }
                return false
            }
            Thread.sleep(forTimeInterval: 0.001)
            idleLoops += 1
            if idleLoops > 6000 {
                if trackProgress { writeProgressJson(active: false) }
                return false
            }
            continue
        }
        let written = data.withUnsafeBytes { ptr -> Int in
            guard let base = ptr.baseAddress?.assumingMemoryBound(to: UInt8.self) else { return -1 }
            return stream.write(base.advanced(by: offset), maxLength: min(32768, total - offset))
        }
        if written > 0 {
            idleLoops = 0
            offset += written
            let pct = (offset * 100) / max(1, total)
            if trackProgress {
                let now = Date()
                if now.timeIntervalSince(lastLockTouch) >= 15.0 {
                    lastLockTouch = now
                    writeTxInProgressLock(timestamp: now.timeIntervalSince1970)
                }
                if now.timeIntervalSince(lastEmit) >= 0.35 || offset == total {
                    lastEmit = now
                    let elapsed = max(0.1, now.timeIntervalSince(startTime))
                    let speed = Int64(Double(offset) / elapsed)
                    let rem = Int64(max(0, total - offset))
                    let eta = (speed > 0 && elapsed >= 0.5 && offset >= 65_536) ? (rem / speed) : 0
                    writeProgressJson(
                        active: true,
                        direction: "Sending",
                        fileName: fileLabel,
                        fileCount: fileCount,
                        doneBytes: Int64(offset),
                        totalBytes: Int64(total),
                        speedBps: speed,
                        etaSeconds: eta,
                        percent: min(99, pct),
                        peerName: peerName
                    )
                }
            }
        } else if written == 0 {
            idleLoops += 1
            if idleLoops > 6000 {
                if trackProgress { writeProgressJson(active: false) }
                return false
            }
            Thread.sleep(forTimeInterval: 0.002)
        } else {
            if trackProgress { writeProgressJson(active: false) }
            return false
        }
    }
    if trackProgress && clearProgressOnSuccess {
        writeProgressJson(active: false)
    }
    return true
}

private let wp2pJoinLock = NSLock()
private var wp2pJoinActive = false

func beginWp2pJoin() -> Bool {
    wp2pJoinLock.lock()
    defer { wp2pJoinLock.unlock() }
    guard !wp2pJoinActive else { return false }
    wp2pJoinActive = true
    return true
}

func finishWp2pJoin() {
    wp2pJoinLock.lock()
    defer { wp2pJoinLock.unlock() }
    wp2pJoinActive = false
}

func isWp2pJoinActive() -> Bool {
    wp2pJoinLock.lock()
    defer { wp2pJoinLock.unlock() }
    return wp2pJoinActive
}

struct ParsedWp2pJoinPayload: Equatable {
    let ssid: String
    let pass: String
    let goIp: String
    let proxyPort: Int
    let httpsPort: Int
    let isV2: Bool
}

func parseWp2pJoinCredentials(_ decStr: String) -> ParsedWp2pJoinPayload? {
    let parts = decStr.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
    guard parts.count >= 2 else { return nil }
    let ssid = parts[0]
    let pass = parts[1]
    guard !ssid.isEmpty, !pass.isEmpty else { return nil }
    let isV2 = parts.count >= 4
    let rawGo = parts.count >= 3 ? parts[2].trimmingCharacters(in: .whitespacesAndNewlines) : ""
    let goIp = isValidP2pGatewayIp(rawGo) ? rawGo : ""
    let rawProxy = parts.count >= 4 ? (Int(parts[3].trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0) : 0
    let proxyPort = (1...65535).contains(rawProxy) ? rawProxy : 0
    // Peer's runtime-assigned HTTPS port (5th field). Older peers omit it; 0 means "not supplied".
    let rawHttps = parts.count >= 5 ? (Int(parts[4].trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0) : 0
    let httpsPort = (1...65535).contains(rawHttps) ? rawHttps : 0
    return ParsedWp2pJoinPayload(ssid: ssid, pass: pass, goIp: goIp, proxyPort: proxyPort, httpsPort: httpsPort, isV2: isV2)
}

func formatWp2pJoinReply(macIp: String, isV2: Bool, macRxPort: Int, udpKeepalivePort: Int) -> String {
    if isV2 {
        return "OK \(macIp)\t\(macRxPort)\t\(udpKeepalivePort)\n"
    }
    return "OK \(macIp)\n"
}

func matchWifiP2pInterfaceAddress(
    ip: String,
    netmask: String?,
    actualSsid: String,
    requestedSsid: String? = nil,
    matchingGateway: String? = nil,
    matchingCidr: String? = nil,
    activeSession: ActiveP2pSession? = nil
) -> (ip: String, cidr: String)? {
    // Subnet overlap (including a previous session's subnet) is not association evidence.
    // A readable SSID must be a DIRECT-* name equal to the requested one. When macOS redacts the
    // SSID (no Location authorization) the name is not evidence either way, so association is
    // decided from interface state instead: the OS netmask must put the advertised group-owner
    // address on the same subnet as the interface address, and an explicit gateway is mandatory.
    let ssidReadable = !actualSsid.isEmpty
    if ssidReadable {
        guard actualSsid.hasPrefix("DIRECT-"), requestedSsid == nil || actualSsid == requestedSsid else { return nil }
    } else {
        guard let g = matchingGateway, !g.isEmpty else { return nil }
    }
    guard isRfc1918Ipv4(ip),
          let netmask = netmask,
          let prefix = prefixLengthFromIpv4Netmask(netmask),
          let actualCidr = deriveIpv4Cidr(ip: ip, prefixLen: prefix) else { return nil }
    let session = activeSession?.ssid == actualSsid ? activeSession : nil
    let gateway = matchingGateway ?? session?.gatewayIp
    if let gateway = gateway {
        guard isRfc1918Ipv4(gateway), ip != gateway,
              cidrContains(cidr: actualCidr, ip: gateway) else { return nil }
    } else if let cidr = matchingCidr {
        guard cidrContains(cidr: cidr, ip: ip) else { return nil }
    }
    return (ip, actualCidr)
}

func currentWifiP2pAddressAndCidr(matchingGateway: String? = nil, matchingCidr: String? = nil, matchingSsid: String? = nil, on interfaceName: String? = nil) -> (ip: String, cidr: String, ssid: String, interfaceName: String)? {
    var ifaddr: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr else { return nil }
    defer { freeifaddrs(ifaddr) }
    let wifiIface = interfaceName ?? getWifiInterfaceName()
    let activeSession = loadActiveP2pSession()
    let actualSsid = currentRawWifiSsid(on: wifiIface)
    let requestedSsid = matchingSsid ?? activeSession?.ssid
    let ssidReadable = !actualSsid.isEmpty
    if ssidReadable {
        guard actualSsid.hasPrefix("DIRECT-"), requestedSsid == nil || actualSsid == requestedSsid else { return nil }
    } else {
        // Redacted SSID: require a target gateway and confirm the DHCP router (route interface)
        // equals the advertised group-owner address before treating the interface as joined.
        let sessionGateway = (activeSession != nil && activeSession?.ssid == requestedSsid) ? activeSession?.gatewayIp : nil
        guard let gateway = matchingGateway ?? sessionGateway, !gateway.isEmpty,
              currentWifiRouterIp(on: wifiIface) == gateway else { return nil }
    }
    let effectiveGateway: String? = matchingGateway ?? (ssidReadable ? nil : ((activeSession?.ssid == requestedSsid) ? activeSession?.gatewayIp : nil))
    let reportedSsid = ssidReadable ? actualSsid : (requestedSsid ?? "")

    for ptr in sequence(first: firstAddr, next: { $0.pointee.ifa_next }) {
        let flags = Int32(ptr.pointee.ifa_flags)
        guard (flags & (IFF_UP|IFF_RUNNING|IFF_LOOPBACK)) == (IFF_UP|IFF_RUNNING) else { continue }
        let name = String(cString: ptr.pointee.ifa_name)
        guard name == wifiIface,
              let sa = ptr.pointee.ifa_addr,
              sa.pointee.sa_family == UInt8(AF_INET) else { continue }
        var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        guard getnameinfo(sa, socklen_t(sa.pointee.sa_len), &hostname, socklen_t(hostname.count), nil, 0, NI_NUMERICHOST) == 0 else {
            continue
        }
        let ip = String(cString: hostname)
        var netmaskStr: String? = nil
        if let maskSa = ptr.pointee.ifa_netmask, maskSa.pointee.sa_family == UInt8(AF_INET) {
            var maskBuf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(maskSa, socklen_t(maskSa.pointee.sa_len), &maskBuf, socklen_t(maskBuf.count), nil, 0, NI_NUMERICHOST) == 0 {
                netmaskStr = String(cString: maskBuf)
            }
        }
        if let matched = matchWifiP2pInterfaceAddress(
            ip: ip,
            netmask: netmaskStr,
            actualSsid: actualSsid,
            requestedSsid: requestedSsid,
            matchingGateway: effectiveGateway,
            matchingCidr: matchingCidr,
            activeSession: activeSession
        ) {
            // Reject an association change while the interface snapshot was being read.
            guard currentRawWifiSsid(on: wifiIface) == actualSsid else { return nil }
            return (matched.ip, matched.cidr, reportedSsid, wifiIface)
        }
    }
    return nil
}

func currentWifiP2pIp(matchingGateway: String? = nil, matchingCidr: String? = nil) -> String {
    return currentWifiP2pAddressAndCidr(matchingGateway: matchingGateway, matchingCidr: matchingCidr)?.ip ?? ""
}

/// Optional BSSID / channel hints for the group owner, taken from the encrypted credentials.
/// Used only to recognise the SoftAP when the OS redacts scan-result names.
struct WifiJoinHints {
    var bssid: String? = nil
    var channelHint: Int? = nil
}

struct WifiScanCandidate {
    let ssid: String?
    let bssid: String?
    let channel: Int
    let rssi: Int
}

/// Picks the index of the scan result to join. Order: readable exact name, then BSSID hint, then
/// channel hint among results whose name is hidden. Never picks an unrelated named network.
func selectWifiJoinCandidate(_ candidates: [WifiScanCandidate], ssid: String, hints: WifiJoinHints) -> Int? {
    func best(_ idxs: [Int]) -> Int? { idxs.max(by: { candidates[$0].rssi < candidates[$1].rssi }) }
    let all = Array(candidates.indices)
    if let i = best(all.filter { candidates[$0].ssid == ssid }) { return i }
    if let hint = hints.bssid?.lowercased(), !hint.isEmpty,
       let i = best(all.filter { candidates[$0].bssid?.lowercased() == hint }) { return i }
    if let ch = hints.channelHint, ch > 0 {
        return best(all.filter { (candidates[$0].ssid ?? "").isEmpty && candidates[$0].channel == ch })
    }
    return nil
}

/// Parses an Android `PENDING\t<retryAfterMs>` W2P2 reply. Returns the clamped retry delay in
/// milliseconds, or nil when the line is not a PENDING reply (OK, NO, BUSY, ERR keep their meaning).
func parseW2p2PendingRetryMs(_ line: String) -> Int? {
    let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
    guard trimmed == "PENDING" || trimmed.hasPrefix("PENDING\t") || trimmed.hasPrefix("PENDING ") else { return nil }
    let fields = trimmed.split(whereSeparator: { $0 == "\t" || $0 == " " })
    let raw = fields.count >= 2 ? (Int(fields[1]) ?? 2000) : 2000
    return min(max(raw, 250), 5000)
}

/// Stage at which a Mac-to-Android Wi-Fi Direct send failed, with an action the user can take.
enum WifiDirectStage: String {
    case bluetoothConnect = "Bluetooth connect"
    case handshake = "handshake"
    case groupCreation = "group creation"
    case association = "association"
    case addressAssignment = "address assignment"
    case tlsPin = "TLS pin"
    case token = "token"

    var userAction: String {
        switch self {
        case .bluetoothConnect: return "Keep the phone unlocked and nearby with GlideDrop open, then try again."
        case .handshake: return "Open GlideDrop on the phone, accept the request, and try again."
        case .groupCreation: return "Make sure Wi-Fi is on and Wi-Fi Direct is allowed on the phone, then try again."
        case .association: return "Make sure Mac Wi-Fi is on. If a Location prompt appeared, allow it in System Settings > Privacy & Security > Location Services > GlideDrop, then try again."
        case .addressAssignment: return "Move the phone closer to the Mac and try again."
        case .tlsPin: return "The phone's certificate did not match. Retry; if it repeats, re-pair the devices."
        case .token: return "The phone rejected the session token. Retry the transfer."
        }
    }
}

enum WifiJoinFailure {
    case wifiOff
    case notFound
    case rejected
}

/// Most recent failure reason from joinWifiDirectNetwork (protected by lock across threads).
private let wifiJoinFailureLock = NSLock()
private var _lastWifiJoinFailure: WifiJoinFailure? = nil

func setLastWifiJoinFailure(_ val: WifiJoinFailure?) {
    wifiJoinFailureLock.lock()
    _lastWifiJoinFailure = val
    wifiJoinFailureLock.unlock()
}

func getLastWifiJoinFailure() -> WifiJoinFailure? {
    wifiJoinFailureLock.lock()
    defer { wifiJoinFailureLock.unlock() }
    return _lastWifiJoinFailure
}

/// Delay before the next join attempt: exponential backoff from 1.5 s capped at 6 s.
func wifiJoinBackoff(attempt: Int) -> TimeInterval {
    min(6.0, 1.5 * pow(1.5, Double(max(0, attempt - 1))))
}

/// Removes the saved profile and stored password for a (per-session) Wi-Fi Direct name. Best effort.
func forgetWifiDirectProfile(iface: String, ssid: String) {
    guard ssid.hasPrefix("DIRECT-") else { return }
    _ = runProcessCapture("/usr/sbin/networksetup", ["-removepreferredwirelessnetwork", iface, ssid])
    _ = runProcessCapture("/usr/bin/security", ["delete-generic-password", "-a", ssid, "-D", "AirPort network password"])
}

/// Attempts one association pass to an ephemeral Wi-Fi Direct SoftAP. Returns true if the OS
/// accepted the join request (even though DHCP may still take a moment to assign a P2P IP).
func joinWifiDirectNetwork(iface: String, ssid: String, pass: String, logPrefix: String, attempt: Int = 1,
                           hints: WifiJoinHints = WifiJoinHints()) -> Bool {
    if let cwIface = CWWiFiClient.shared().interface(withName: iface) ?? CWWiFiClient.shared().interface() {
        if !cwIface.powerOn() {
            setLastWifiJoinFailure(.wifiOff)
            print("\(logPrefix) Wi-Fi interface \(iface) is powered off; cannot join \(redactSsidForLog(ssid))")
            fflush(stdout)
            return false
        }
        // 1. Fast directed scan by name (works when the name is readable); otherwise run a full sweep and
        // match on BSSID / channelHint from the encrypted credentials, since the OS may redact SSIDs.
        var matchedNet: CWNetwork? = nil
        if let fastNets = try? cwIface.scanForNetworks(withName: ssid),
           let best = fastNets.max(by: { $0.rssiValue < $1.rssiValue }) {
            matchedNet = best
        } else {
            if attempt == 1 {
                Thread.sleep(forTimeInterval: 0.35)
                if let retryNets = try? cwIface.scanForNetworks(withName: ssid),
                   let best = retryNets.max(by: { $0.rssiValue < $1.rssiValue }) {
                    matchedNet = best
                }
            }
            if matchedNet == nil {
                let wildNets: [CWNetwork]
                if let hiddenSweep = try? cwIface.scanForNetworks(withName: nil, includeHidden: true) {
                    wildNets = Array(hiddenSweep)
                } else {
                    wildNets = Array((try? cwIface.scanForNetworks(withName: nil)) ?? [])
                }
                let candidates = wildNets.map {
                    WifiScanCandidate(ssid: $0.ssid, bssid: $0.bssid, channel: $0.wlanChannel?.channelNumber ?? 0, rssi: $0.rssiValue)
                }
                if let idx = selectWifiJoinCandidate(candidates, ssid: ssid, hints: hints) {
                    matchedNet = wildNets[idx]
                } else {
                    print("\(logPrefix) CoreWLAN full-channel sweep scanned \(wildNets.count) BSS(s), 0 matching \(redactSsidForLog(ssid)) (attempt \(attempt))")
                    fflush(stdout)
                }
            }
        }
        if let targetNet = matchedNet {
            do {
                try cwIface.associate(to: targetNet, password: pass)
                let widthLabel: String = {
                    switch targetNet.wlanChannel?.channelWidth {
                    case .width20MHz: return "20MHz"
                    case .width40MHz: return "40MHz"
                    case .width80MHz: return "80MHz"
                    case .width160MHz: return "160MHz"
                    default: return "unknown"
                    }
                }()
                print("\(logPrefix) CoreWLAN associated to \(redactSsidForLog(ssid)) (ch \(targetNet.wlanChannel?.channelNumber ?? 0), \(widthLabel), rssi \(targetNet.rssiValue))")
                fflush(stdout)
                return true
            } catch {
                let nsErr = error as NSError
                print("\(logPrefix) CoreWLAN associate failed for \(redactSsidForLog(ssid)) (attempt \(attempt)): [domain=\(nsErr.domain) code=\(nsErr.code)]")
                fflush(stdout)
                setLastWifiJoinFailure(.rejected)
            }
        }
    }

    // Fallback to networksetup after the CoreWLAN sweep refreshed airportd's scan cache
    let (joinRc, joinOut) = runProcessCapture("/usr/sbin/networksetup", ["-setairportnetwork", iface, ssid, pass])
    let cleanJoinOut = redactWifiLogDetail(joinOut.trimmingCharacters(in: .whitespacesAndNewlines), ssid: ssid, pass: pass)
    let lowerOut = cleanJoinOut.lowercased()
    let notFound = lowerOut.contains("could not find") || lowerOut.contains("failed") || lowerOut.contains("error")
    if joinRc == 0 && !notFound {
        if !cleanJoinOut.isEmpty {
            print("\(logPrefix) networksetup join \(redactSsidForLog(ssid)) on \(iface) (attempt \(attempt)): \(cleanJoinOut)")
            fflush(stdout)
        }
        return true
    }
    print("\(logPrefix) networksetup join \(redactSsidForLog(ssid)) on \(iface) (attempt \(attempt)) rc=\(joinRc)\(cleanJoinOut.isEmpty ? "" : ": \(cleanJoinOut)")")
    fflush(stdout)
    if getLastWifiJoinFailure() != .rejected { setLastWifiJoinFailure(.notFound) }
    return false
}

/// Joins an ephemeral Wi-Fi Direct SoftAP and waits for DHCP to assign an IP matching the group,
/// retrying join attempts when freshly started SoftAP beacons are not yet visible to macOS.
func isWifiL2AssociatedToTarget(iface: String, ssid: String) -> Bool {
    let rawSsid = currentRawWifiSsid(on: iface)
    if !rawSsid.isEmpty {
        return rawSsid == ssid
    }
    guard let cwIface = CWWiFiClient.shared().interface(withName: iface) ?? CWWiFiClient.shared().interface() else {
        return false
    }
    return (cwIface.wlanChannel()?.channelNumber ?? 0) > 0 && cwIface.rssiValue() != 0
}

func associateWifiDirectWithRetry(
    iface: String,
    ssid: String,
    pass: String,
    matchingGateway: String?,
    timeout: TimeInterval = 25.0,
    logPrefix: String,
    lastWarpCheck: inout Date,
    isAborted: (() -> Bool)? = nil,
    hints: WifiJoinHints = WifiJoinHints(),
    maxAttempts: Int = 8,
    onTick: () -> Void
) -> (ip: String, cidr: String, ssid: String, interfaceName: String)? {
    guard !isTransferCancelled(), isAborted?() != true else { return nil }
    if let existing = currentWifiP2pAddressAndCidr(matchingGateway: matchingGateway, matchingSsid: ssid, on: iface), !existing.ip.isEmpty {
        return existing
    }
    setLastWifiJoinFailure(nil)
    // Clear any stale profile/password for this name before joining, and again if the join fails.
    forgetWifiDirectProfile(iface: iface, ssid: ssid)
    var joinedOk = false
    defer { if !joinedOk { forgetWifiDirectProfile(iface: iface, ssid: ssid) } }

    let deadline = Date().addingTimeInterval(timeout)
    var lastProgressTouch = Date()
    var lastJoinAttemptAt = Date.distantPast
    var attempt = 0
    var joinAccepted = false

    while Date() < deadline {
        if isTransferCancelled() || (isAborted?() == true) { return nil }
        keepCloudflareWarpPausedPeriodically(lastChecked: &lastWarpCheck)
        if let resolved = currentWifiP2pAddressAndCidr(matchingGateway: matchingGateway, matchingSsid: ssid, on: iface), !resolved.ip.isEmpty {
            joinedOk = true
            return resolved
        }

        let retryCooldown: TimeInterval = (joinAccepted && isWifiL2AssociatedToTarget(iface: iface, ssid: ssid))
            ? 12.0
            : (joinAccepted ? 5.0 : wifiJoinBackoff(attempt: attempt))
        if Date().timeIntervalSince(lastJoinAttemptAt) >= retryCooldown {
            if attempt >= maxAttempts { break }
            attempt += 1
            lastJoinAttemptAt = Date()
            joinAccepted = joinWifiDirectNetwork(iface: iface, ssid: ssid, pass: pass, logPrefix: logPrefix, attempt: attempt, hints: hints)
            keepCloudflareWarpPausedPeriodically(lastChecked: &lastWarpCheck, interval: 0.5)
            if let resolved = currentWifiP2pAddressAndCidr(matchingGateway: matchingGateway, matchingSsid: ssid, on: iface), !resolved.ip.isEmpty {
                joinedOk = true
                return resolved
            }
            // Unrecoverable: Wi-Fi is off, so further attempts cannot succeed. Stop now.
            if getLastWifiJoinFailure() == .wifiOff { break }
        }

        if Date().timeIntervalSince(lastProgressTouch) >= 2.0 {
            lastProgressTouch = Date()
            onTick()
        }
        Thread.sleep(forTimeInterval: 0.2)
    }

    guard !isTransferCancelled(), isAborted?() != true else { return nil }
    let finalResult = currentWifiP2pAddressAndCidr(matchingGateway: matchingGateway, matchingSsid: ssid, on: iface)
    if let r = finalResult, !r.ip.isEmpty { joinedOk = true }
    return finalResult
}

/// Stage that failed after associateWifiDirectWithRetry returned nil or an address-less result.
func wifiJoinFailureStage() -> WifiDirectStage {
    // The OS accepted a join request but never produced an address: address assignment.
    // Otherwise the SoftAP was never found, was refused, or Wi-Fi is off: association.
    getLastWifiJoinFailure() == nil ? .addressAssignment : .association
}

func logWifiDirectStageFailure(_ stage: WifiDirectStage, logPrefix: String) {
    print("\(logPrefix) Wi-Fi Direct failed at stage '\(stage.rawValue)'. Action: \(stage.userAction)")
    fflush(stdout)
}

func handleIncomingWp2pJoin(
    ssid: String,
    pass: String,
    out: OutputStream,
    goIp: String = "",
    proxyPort: Int = 0,
    httpsPort: Int = 0,
    isV2Join: Bool = false,
    peerName: String? = nil,
    sessionToken: String? = nil,
    peerTlsFingerprint: String,
    inp: InputStream? = nil,
    isRemoteDisconnected: (() -> Bool)? = nil,
    pauseWarp: () -> Bool = pauseCloudflareWarpIfNeeded,
    verificationCode: String? = nil
) {
    let suppliedGoIp = isValidP2pGatewayIp(goIp) ? goIp.trimmingCharacters(in: .whitespacesAndNewlines) : ""
    let effectiveProxyPort = (1...65535).contains(proxyPort) ? proxyPort : 0
    let macRxPort = readPortFile("mac_rx_port") ?? 0
    let udpKeepalivePort = readPortFile("awdl_bridge_port") ?? 0
    let isRemoteAbortedNow: () -> Bool = {
        isStreamAborted(inp) || (isRemoteDisconnected?() ?? false)
    }

    func revokeCurrentSessionToken() {
        if let tok = sessionToken {
            revokeP2pSessionToken(tok)
        }
    }
    guard beginWp2pJoin() else {
        // A concurrent request has no approval and must not borrow or clean up the owner's session.
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }
    defer {
        revokeCurrentSessionToken()
        try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt"))
        try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("wp2p_authorized_session.json"))
        finishWp2pJoin()
    }
    guard isValidSha256Fingerprint(peerTlsFingerprint),
          ssid.hasPrefix("DIRECT-"), ssid.utf8.count <= 32, !pass.isEmpty else {
        print("[BLE-Daemon] Rejected invalid WP2P request: SSID does not start with DIRECT-")
        revokeCurrentSessionToken()
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }
    guard (1...65535).contains(httpsPort), (1...65535).contains(macRxPort), (1...65535).contains(udpKeepalivePort) else {
        print("[BLE-Daemon] Rejected WP2P request for \(redactSsidForLog(ssid)): missing runtime-assigned port (peer httpsPort=\(httpsPort), mac rx=\(macRxPort), keepalive=\(udpKeepalivePort)). Update GlideDrop on both devices.")
        fflush(stdout)
        revokeCurrentSessionToken()
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }
    if isV2Join && suppliedGoIp.isEmpty {
        print("[BLE-Daemon] Rejected v2 WP2P request for \(redactSsidForLog(ssid)): missing valid GO IP")
        revokeCurrentSessionToken()
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }

    let incomingPeerName = peerName ?? (loadActivePeersFromDisk(maxAge: 30.0).first?.name ?? "Nearby Device")
    clearCancelFlag()

    // Gate incoming WP2P join behind mandatory explicit user confirmation even when autoAccept is enabled
    if !waitForMacUserAccept(senderName: incomingPeerName, fileNames: ["5 GHz Wi-Fi Direct Connection (\(ssid))"], totalBytes: 0, forcePrompt: true, verificationCode: verificationCode, isRemoteAborted: isRemoteAbortedNow) {
        print("[BLE-Daemon] User declined or sender cancelled incoming WP2P connection request from \(incomingPeerName)")
        revokeCurrentSessionToken()
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }

    let authSessionFile = STATE_DIR.appendingPathComponent("wp2p_authorized_session.json")
    try? FileManager.default.removeItem(at: authSessionFile)
    clearActiveP2pSession()
    clearOutgoingP2pToken()

    let uploadDoneFile = STATE_DIR.appendingPathComponent("upload_completed.flag")
    try? FileManager.default.removeItem(at: uploadDoneFile)

    // Pause Cloudflare WARP before associating en0 to offline DIRECT-* P2P so WARP's 36s Happy Eyeballs
    // fail-closed firewall never drops P2P subnet traffic mid-transfer.
    guard pauseWarp() else {
        print("[BLE-Daemon] WARP switch locked — refusing LAN transport; peer may use encrypted BLE fallback")
        fflush(stdout)
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }

    saveCurrentWifiSsid()
    writeProgressJson(
        active: true,
        direction: "Receiving",
        fileName: "Incoming transfer",
        fileCount: 1,
        percent: 0,
        phase: "Joining 5 GHz Wi-Fi Direct (\(ssid))…",
        peerName: incomingPeerName,
        isConnecting: true
    )
    print("[BLE-Daemon] Incoming WP2P 5GHz Wi-Fi Direct request: joining \(redactSsidForLog(ssid))\(suppliedGoIp.isEmpty ? "" : " (GO \(suppliedGoIp))")...")
    fflush(stdout)

    let wifiIface = getWifiInterfaceName()
    let matchGwArg: String? = suppliedGoIp.isEmpty ? nil : suppliedGoIp
    var lastWarpCheck = Date()
    let resolvedP2p = associateWifiDirectWithRetry(
        iface: wifiIface,
        ssid: ssid,
        pass: pass,
        matchingGateway: matchGwArg,
        timeout: 38.0,
        logPrefix: "[BLE-Daemon]",
        lastWarpCheck: &lastWarpCheck,
        isAborted: isRemoteAbortedNow
    ) {
        writeProgressJson(
            active: true,
            direction: "Receiving",
            fileName: "Incoming transfer",
            fileCount: 1,
            percent: 0,
            phase: "Joining 5 GHz Wi-Fi Direct (\(ssid))…",
            peerName: incomingPeerName,
            isConnecting: true
        )
    }

    guard !isTransferCancelled(), !isRemoteAbortedNow(), let joined = resolvedP2p, !joined.ip.isEmpty else {
        logWifiDirectStageFailure(wifiJoinFailureStage(), logPrefix: "[BLE-Daemon]")
        writeProgressJson(active: false)
        restoreMacInternetWifi(ssid: ssid)
        revokeCurrentSessionToken()
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }
    var effectiveGoIp = suppliedGoIp
    if effectiveGoIp.isEmpty {
        let routerDeadline = Date().addingTimeInterval(2.0)
        while Date() < routerDeadline {
            if let discovered = currentWifiRouterIp(on: wifiIface), isValidP2pGatewayIp(discovered) {
                effectiveGoIp = discovered
                break
            }
            Thread.sleep(forTimeInterval: 0.1)
        }
    }
    guard isRfc1918Ipv4(effectiveGoIp), effectiveGoIp != joined.ip,
          cidrContains(cidr: joined.cidr, ip: effectiveGoIp),
          wifiSsidConsistent(on: joined.interfaceName, expected: joined.ssid) else {
        print("[BLE-Daemon] Joined \(redactSsidForLog(ssid)) at \(joined.ip) but OS did not report a valid P2P gateway router — failing closed")
        fflush(stdout)
        writeProgressJson(active: false)
        restoreMacInternetWifi(ssid: ssid)
        revokeCurrentSessionToken()
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }
    let macP2pIp = joined.ip
    let sessionCidr = joined.cidr
    guard writeActiveP2pSession(
        ssid: joined.ssid,
        interfaceName: joined.interfaceName,
        gatewayIp: effectiveGoIp,
        cidr: sessionCidr,
        httpsPort: httpsPort,
        proxyPort: effectiveProxyPort,
        macRxPort: macRxPort,
        udpKeepalivePort: udpKeepalivePort
    ), writeAtomicPrivateFile(data: Data(normalizeSha256Fingerprint(peerTlsFingerprint).utf8),
                              to: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt")) else {
        writeProgressJson(active: false)
        restoreMacInternetWifi(ssid: ssid)
        _ = writeAll(out, data: Data("ERR\n".utf8))
        return
    }
    if let tok = sessionToken {
        writeWp2pAuthorization(senderName: incomingPeerName, ssid: joined.ssid, token: tok, peerIp: effectiveGoIp)
        writeOutgoingP2pToken(tok, host: effectiveGoIp, port: httpsPort)
    }

    writeProgressJson(
        active: true,
        direction: "Receiving",
        fileName: "Incoming transfer",
        fileCount: 1,
        percent: 0,
        phase: "Waiting for sender handshake (\(macP2pIp))…",
        peerName: incomingPeerName,
        isConnecting: true
    )
    print("[BLE-Daemon] Joined \(redactSsidForLog(ssid)) at \(macP2pIp) (cidr=\(sessionCidr)), signaling peer...")
    fflush(stdout)
    if effectiveProxyPort > 0 {
        enableMacInternetProxy(host: effectiveGoIp, port: effectiveProxyPort, cidr: sessionCidr)
    }
    let okReply = formatWp2pJoinReply(macIp: macP2pIp, isV2: isV2Join, macRxPort: macRxPort, udpKeepalivePort: udpKeepalivePort)
    if !writeAll(out, data: Data(okReply.utf8)) {
        print("[BLE-Daemon] Warning: BLE L2CAP reply stream closed while sending \(okReply.trimmingCharacters(in: .whitespacesAndNewlines)); waiting briefly for TCP fallback")
        fflush(stdout)
    }

    let askFile = STATE_DIR.appendingPathComponent("pending_ask.json")
    let txFile = STATE_DIR.appendingPathComponent("transfer_progress.json")

    // Phase 1: Wait up to 20s for the peer to initiate the HTTPS transfer.
    // Once OK has been written back, do not abort the just-joined 5 GHz link on BLE L2CAP EOF,
    // because phone/Mac combo radios frequently recycle BLE when switching into Wi-Fi transfer.
    let startDeadline = Date().addingTimeInterval(20.0)
    var lastPhase1ProgressTouch = Date()
    var transferDetected = false
    while Date() < startDeadline {
        if isTransferCancelled() {
            print("[BLE-Daemon] Transfer cancelled by user during Phase 1 handshake — restoring Wi-Fi")
            fflush(stdout)
            writeProgressJson(active: false)
            restoreMacInternetWifi(ssid: ssid)
            try? FileManager.default.removeItem(at: authSessionFile)
            return
        }
        keepCloudflareWarpPausedPeriodically(lastChecked: &lastWarpCheck)
        let detected = autoreleasepool { () -> Bool in
            if FileManager.default.fileExists(atPath: askFile.path) ||
               hasActiveTcpReceiverConnection() {
                return true
            }
            if let data = try? Data(contentsOf: txFile),
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               (obj["isConnecting"] as? Bool) == false {
                return true
            }
            return false
        }
        if detected {
            transferDetected = true
            break
        }
        if !wifiSsidConsistent(on: joined.interfaceName, expected: joined.ssid) {
            print("[BLE-Daemon] Wi-Fi Direct association lost while waiting for HTTPS handshake — restoring Wi-Fi")
            fflush(stdout)
            writeProgressJson(active: false)
            restoreMacInternetWifi(ssid: ssid)
            try? FileManager.default.removeItem(at: authSessionFile)
            return
        }
        if Date().timeIntervalSince(lastPhase1ProgressTouch) >= 2.0 {
            lastPhase1ProgressTouch = Date()
            writeProgressJson(
                active: true,
                direction: "Receiving",
                fileName: "Incoming transfer",
                fileCount: 1,
                percent: 0,
                phase: "Waiting for sender handshake (\(macP2pIp))…",
                peerName: incomingPeerName,
                isConnecting: true
            )
        }
        Thread.sleep(forTimeInterval: 0.25)
    }

    if !transferDetected {
        print("[BLE-Daemon] Peer did not initiate HTTPS transfer within 30s — restoring Wi-Fi")
        fflush(stdout)
        writeProgressJson(active: false)
        restoreMacInternetWifi(ssid: ssid)
        return
    }

    // Phase 2: Transfer is active. Keep link alive until completion or peer disconnect/cancel.
    var sawTransferActivity = false
    var lastActivity = Date()
    var lastKeepAlivePing = Date.distantPast
    var uploadCompleted = false

    while true {
        if isTransferCancelled() {
            print("[BLE-Daemon] Transfer cancelled by user during Phase 2 stream — restoring Wi-Fi")
            fflush(stdout)
            break
        }
        let shouldBreak = autoreleasepool { () -> Bool in
            if Date().timeIntervalSince(lastKeepAlivePing) >= 2.0 {
                lastKeepAlivePing = Date()
                DispatchQueue.global(qos: .utility).async {
                    _ = runProcessCapture("/sbin/ping", ["-c", "1", "-t", "1", "-W", "500", effectiveGoIp])
                }
            }

            keepCloudflareWarpPausedPeriodically(lastChecked: &lastWarpCheck)

            if FileManager.default.fileExists(atPath: uploadDoneFile.path) {
                try? FileManager.default.removeItem(at: uploadDoneFile)
                uploadCompleted = true
                print("[BLE-Daemon] Upload completed successfully — restoring Wi-Fi immediately")
                fflush(stdout)
                Thread.sleep(forTimeInterval: 1.0)
                return true
            }

            if !wifiSsidConsistent(on: joined.interfaceName, expected: joined.ssid) {
                print("[BLE-Daemon] Wi-Fi Direct association lost during Phase 2 transfer — restoring Wi-Fi")
                fflush(stdout)
                return true
            }

            let isAsk = FileManager.default.fileExists(atPath: askFile.path)
            let now = Date().timeIntervalSince1970

            var isProgressActive = false
            if let data = try? Data(contentsOf: txFile),
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let active = obj["active"] as? Bool, active,
               let updatedAt = obj["updatedAt"] as? Double {
                if (now - updatedAt) < 8.0 { isProgressActive = true }
            }

            let isActiveTcp = hasActiveTcpReceiverConnection()

            if isAsk || isProgressActive || isActiveTcp {
                if isProgressActive || isActiveTcp {
                    sawTransferActivity = true
                }
                lastActivity = Date()
            } else {
                let quietFor = Date().timeIntervalSince(lastActivity)
                let idleThreshold: TimeInterval = isRemoteAbortedNow() ? 1.5 : (sawTransferActivity ? 3.5 : 8.0)
                if quietFor >= idleThreshold {
                    print("[BLE-Daemon] Transfer stream ended (quiet=\(String(format: "%.1f", quietFor))s, remoteAborted=\(isRemoteAbortedNow())) — restoring Wi-Fi")
                    fflush(stdout)
                    return true
                }
            }
            return false
        }
        if shouldBreak { break }
        Thread.sleep(forTimeInterval: 0.5)
    }

    if !uploadCompleted {
        if isTransferCancelled() {
            waitForTcpResetGraceBeforeWifiRestore(maxWaitSeconds: 0.40, hadP2pSession: true, waitSendProcesses: false)
        }
        writeProgressJson(active: false)
    }
    restoreMacInternetWifi(ssid: ssid)
}

enum DvzipBuildError: Error, LocalizedError {
    case exceedsMaxOutputBytes(limit: Int)
    case exceedsMaxItems(limit: Int)
    case exceedsMaxDepth(limit: Int)
    case unreadableInputFile(URL)
    case gzipFailed(status: Int32)

    var errorDescription: String? {
        switch self {
        case .exceedsMaxOutputBytes(let limit):
            return "Compressed archive exceeded \(limit) byte limit"
        case .exceedsMaxItems(let limit):
            return "Archive item count exceeded \(limit) item limit"
        case .exceedsMaxDepth(let limit):
            return "Input folder exceeded \(limit) level depth limit"
        case .unreadableInputFile(let url):
            return "Could not read file: \(url.lastPathComponent)"
        case .gzipFailed(let status):
            return "gzip exited with status \(status)"
        }
    }
}

enum BleFallbackCapError: Error, LocalizedError {
    case exceedsRawPrecheckLimit(totalRawBytes: Int64, limit: Int)
    case exceedsCompressedOrEncryptedLimit(totalRawBytes: Int64, encryptedBytes: Int, limit: Int)
    case metadataExceedsLimit(metaBytes: Int, limit: Int)

    var errorDescription: String? {
        switch self {
        case .exceedsRawPrecheckLimit(let totalRawBytes, _):
            return "5 GHz Wi-Fi Direct failed and payload (\(formatByteSize(totalRawBytes))) exceeds the 30 MB Bluetooth LE fallback limit."
        case .exceedsCompressedOrEncryptedLimit(let totalRawBytes, _, _):
            return "5 GHz Wi-Fi Direct failed and payload (\(formatByteSize(totalRawBytes))) exceeds the 30 MB Bluetooth LE fallback limit."
        case .metadataExceedsLimit(let metaBytes, let limit):
            return "Bluetooth LE metadata (\(metaBytes) B) exceeds \(limit) B limit."
        }
    }
}

func makeOdcCpioHeader(path: String, ino: Int, mode: Int, size: Int64, mtime: Int64) -> Data {
    if RustCoreFfi.shared.isLoaded,
       let native = RustCoreFfi.shared.makeCpioHeader(
           ino: UInt64(max(0, ino)),
           mode: UInt32(max(0, mode)),
           name: path,
           size: UInt64(max(Int64(0), size)),
           mtime: UInt64(max(Int64(0), mtime))
       ) {
        return native
    }
    let nameBytes = Array(path.utf8) + [0]
    let safeSize = max(Int64(0), size)
    let safeMtime = max(Int64(0), mtime)
    let header: String
    if safeSize > 0x1FFFFFFFF {
        header = String(
            format: "070764%016llx%08x%08x%08x%08x%016llx%016llx%08x%08x",
            UInt64(ino), UInt32(mode), UInt32(501), UInt32(20), UInt32(1),
            UInt64(safeMtime), UInt64(safeSize), UInt32(nameBytes.count), UInt32(0)
        )
    } else {
        header = String(
            format: "070707%06o%06o%06o%06o%06o%06o%06o%011llo%06o%011llo",
            UInt32(0), UInt32(ino & 0x3FFFF), UInt32(mode), UInt32(501), UInt32(20), UInt32(1),
            UInt32(0), UInt64(safeMtime), UInt32(nameBytes.count), UInt64(safeSize)
        )
    }
    var d = Data(header.utf8)
    d.append(contentsOf: nameBytes)
    return d
}

func buildDvzipCpio(files: [URL], maxOutputBytes: Int? = nil) throws -> (Data, [[String: Any]]) {
    guard !files.isEmpty else { return (Data(), []) }

    struct PreparedFile {
        let url: URL?
        let relPath: String
        let size: Int64
        let mtime: Int64
        let isDir: Bool
    }

    var prepared: [PreparedFile] = []
    var fileDicts: [[String: Any]] = []
    let maxWalkItems = MAX_DVZIP_ITEMS
    let maxWalkDepth = MAX_DVZIP_DEPTH

    func appendPrepared(_ file: PreparedFile, metadata: [String: Any]) throws {
        guard prepared.count < maxWalkItems else {
            throw DvzipBuildError.exceedsMaxItems(limit: maxWalkItems)
        }
        prepared.append(file)
        fileDicts.append(metadata)
    }

    func isSymbolicLinkPath(_ path: String) -> Bool {
        if let attrs = try? FileManager.default.attributesOfItem(atPath: path),
           let type = attrs[.type] as? FileAttributeType,
           type == .typeSymbolicLink {
            return true
        }
        return false
    }

    func collectFolder(rootURL: URL) throws {
        let rootSeg = rootURL.lastPathComponent
        var stack: [(url: URL, rel: String, depth: Int)] = [(rootURL, rootSeg, 1)]
        var anyEmittedForRoot = false
        while let current = stack.popLast() {
            guard current.depth <= maxWalkDepth else {
                throw DvzipBuildError.exceedsMaxDepth(limit: maxWalkDepth)
            }
            let resourceKeys: Set<URLResourceKey> = [
                .isSymbolicLinkKey, .isDirectoryKey, .isRegularFileKey,
                .isReadableKey, .fileSizeKey, .contentModificationDateKey
            ]
            let children = try FileManager.default.contentsOfDirectory(
                at: current.url,
                includingPropertiesForKeys: Array(resourceKeys),
                options: []
            ).sorted { $0.lastPathComponent < $1.lastPathComponent }
            var hadEmittedChild = false
            for child in children {
                let childName = child.lastPathComponent
                if childName.hasPrefix("._") || childName == ".DS_Store" || childName == "Thumbs.db" || childName == "desktop.ini" {
                    continue
                }
                guard let rv = try? child.resourceValues(forKeys: resourceKeys) else {
                    throw DvzipBuildError.unreadableInputFile(child)
                }
                if rv.isSymbolicLink == true { continue }
                let childRel = "\(current.rel)/\(childName)"
                if rv.isDirectory == true {
                    guard current.depth < maxWalkDepth else {
                        throw DvzipBuildError.exceedsMaxDepth(limit: maxWalkDepth)
                    }
                    hadEmittedChild = true
                    anyEmittedForRoot = true
                    stack.append((child, childRel, current.depth + 1))
                } else {
                    guard rv.isRegularFile == true else { continue }
                    guard rv.isReadable ?? FileManager.default.isReadableFile(atPath: child.path) else {
                        throw DvzipBuildError.unreadableInputFile(child)
                    }
                    let sz = max(Int64(0), Int64(rv.fileSize ?? 0))
                    let mtimeDate = rv.contentModificationDate ?? Date()
                    let mtimeSec = max(Int64(0), Int64(mtimeDate.timeIntervalSince1970))
                    hadEmittedChild = true
                    anyEmittedForRoot = true
                    try appendPrepared(
                        PreparedFile(url: child, relPath: childRel, size: sz, mtime: mtimeSec, isDir: false),
                        metadata: [
                            "FileName": childRel,
                            "FileType": "public.data",
                            "FileSize": sz,
                            "FileBomPath": "./\(childRel)",
                            "FileIsDirectory": false,
                            "ConvertMediaFormats": false
                        ]
                    )
                }
            }
            if !hadEmittedChild && (current.rel != rootSeg || !anyEmittedForRoot) {
                let attrs = try? FileManager.default.attributesOfItem(atPath: current.url.path)
                let mtimeDate = (attrs?[.modificationDate] as? Date) ?? Date()
                let mtimeSec = max(Int64(0), Int64(mtimeDate.timeIntervalSince1970))
                try appendPrepared(
                    PreparedFile(url: nil, relPath: current.rel, size: 0, mtime: mtimeSec, isDir: true),
                    metadata: [
                        "FileName": current.rel,
                        "FileType": "public.folder",
                        "FileSize": Int64(0),
                        "FileBomPath": "./\(current.rel)",
                        "FileIsDirectory": true,
                        "ConvertMediaFormats": false
                    ]
                )
            }
        }
    }

    for url in files {
        let name = url.lastPathComponent
        if name.hasPrefix("._") || name == ".DS_Store" { continue }
        if isSymbolicLinkPath(url.path) { continue }
        var isDir: ObjCBool = false
        guard FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir) else {
            throw DvzipBuildError.unreadableInputFile(url)
        }
        if isDir.boolValue {
            try collectFolder(rootURL: url)
            continue
        }
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              FileManager.default.isReadableFile(atPath: url.path) else {
            throw DvzipBuildError.unreadableInputFile(url)
        }
        let sz = max(Int64(0), (attrs[.size] as? NSNumber)?.int64Value ?? 0)
        let mtimeDate = (attrs[.modificationDate] as? Date) ?? Date()
        let mtimeSec = max(Int64(0), Int64(mtimeDate.timeIntervalSince1970))
        try appendPrepared(
            PreparedFile(url: url, relPath: name, size: sz, mtime: mtimeSec, isDir: false),
            metadata: [
                "FileName": name,
                "FileType": "public.data",
                "FileSize": sz,
                "FileBomPath": "./\(name)",
                "FileIsDirectory": false,
                "ConvertMediaFormats": false
            ]
        )
    }
    guard !prepared.isEmpty else { return (Data(), []) }

    var stream = z_stream()
    let initRc = deflateInit2_(
        &stream,
        Z_BEST_SPEED,
        Z_DEFLATED,
        15 + 16, // gzip header + CRC32/ISIZE trailer (RFC 1952)
        8,
        Z_DEFAULT_STRATEGY,
        ZLIB_VERSION,
        Int32(MemoryLayout<z_stream>.size)
    )
    guard initRc == Z_OK else {
        throw DvzipBuildError.gzipFailed(status: initRc)
    }
    defer { deflateEnd(&stream) }

    var gzData = Data()
    var outBuf = [UInt8](repeating: 0, count: 65536)

    func feedGzip(_ chunk: Data, flush: Int32) throws {
        if chunk.isEmpty && flush == Z_NO_FLUSH { return }
        try chunk.withUnsafeBytes { rawBuf in
            stream.next_in = UnsafeMutablePointer<Bytef>(
                mutating: rawBuf.bindMemory(to: Bytef.self).baseAddress
            )
            stream.avail_in = uInt(rawBuf.count)
            while true {
                var defRc: Int32 = Z_OK
                var produced = 0
                outBuf.withUnsafeMutableBufferPointer { outPtr in
                    stream.next_out = outPtr.baseAddress
                    stream.avail_out = uInt(outPtr.count)
                    defRc = deflate(&stream, flush)
                    produced = outPtr.count - Int(stream.avail_out)
                }
                if produced > 0 {
                    if let maxBytes = maxOutputBytes, gzData.count + produced > maxBytes {
                        throw DvzipBuildError.exceedsMaxOutputBytes(limit: maxBytes)
                    }
                    gzData.append(outBuf, count: produced)
                }
                if defRc != Z_OK && defRc != Z_STREAM_END && !(defRc == Z_BUF_ERROR && stream.avail_in == 0) {
                    throw DvzipBuildError.gzipFailed(status: defRc)
                }
                if flush == Z_FINISH {
                    if defRc == Z_STREAM_END { break }
                } else if stream.avail_out > 0 && stream.avail_in == 0 {
                    break
                }
            }
        }
    }

    var ino = 1
    func nextOdcHdr(path: String, mode: Int, size: Int64, mtime: Int64) -> Data {
        let d = makeOdcCpioHeader(path: path, ino: ino, mode: mode, size: size, mtime: mtime)
        ino += 1
        return d
    }

    let nowSec = Int64(Date().timeIntervalSince1970)
    try feedGzip(nextOdcHdr(path: ".", mode: 0o040755, size: 0, mtime: nowSec), flush: Z_NO_FLUSH)
    for entry in prepared {
        if entry.isDir {
            try feedGzip(nextOdcHdr(path: "./\(entry.relPath)", mode: 0o040755, size: 0, mtime: entry.mtime), flush: Z_NO_FLUSH)
            continue
        }
        guard let entryUrl = entry.url else { continue }
        let handle = try FileHandle(forReadingFrom: entryUrl)
        defer { try? handle.close() }
        try feedGzip(nextOdcHdr(path: "./\(entry.relPath)", mode: 0o100644, size: entry.size, mtime: entry.mtime), flush: Z_NO_FLUSH)
        var remaining = entry.size
        while remaining > 0 {
            let toRead = Int(min(Int64(65536), remaining))
            let chunk = (try handle.read(upToCount: toRead)) ?? Data()
            if chunk.isEmpty {
                throw DvzipBuildError.unreadableInputFile(entryUrl)
            }
            try feedGzip(chunk, flush: Z_NO_FLUSH)
            remaining -= Int64(chunk.count)
        }
    }
    try feedGzip(nextOdcHdr(path: "TRAILER!!!", mode: 0, size: 0, mtime: 0), flush: Z_NO_FLUSH)
    try feedGzip(Data(), flush: Z_FINISH)
    return (gzData, fileDicts)
}

func prepareBleFallbackPayload(
    files: [URL],
    urls: [String],
    totalRawBytes: Int64,
    senderName: String,
    maxEncryptedArchiveBytes: Int = MAX_ENCRYPTED_BLE_ARCHIVE_BYTES,
    rawPrecheckMaxBytes: Int64 = BLE_RAW_PRECHECK_MAX_BYTES
) throws -> (metaData: Data, gzData: Data) {
    if !files.isEmpty && totalRawBytes > rawPrecheckMaxBytes {
        throw BleFallbackCapError.exceedsRawPrecheckLimit(
            totalRawBytes: totalRawBytes,
            limit: maxEncryptedArchiveBytes
        )
    }
    let maxCompressedBytes = max(0, maxEncryptedArchiveBytes - 28)
    let gzData: Data
    let fileDicts: [[String: Any]]
    do {
        (gzData, fileDicts) = try buildDvzipCpio(files: files, maxOutputBytes: maxCompressedBytes)
    } catch DvzipBuildError.exceedsMaxOutputBytes(let limit) {
        throw BleFallbackCapError.exceedsCompressedOrEncryptedLimit(
            totalRawBytes: totalRawBytes,
            encryptedBytes: limit + 28,
            limit: maxEncryptedArchiveBytes
        )
    }

    let metaDict: [String: Any] = [
        "SenderComputerName": senderName,
        "SenderModelName": "MacBookPro18,2",
        "BundleID": urls.isEmpty ? "com.apple.finder" : "com.apple.Safari",
        "Items": urls as [Any],
        "Files": fileDicts
    ]
    let metaData = try PropertyListSerialization.data(fromPropertyList: metaDict, format: .binary, options: 0)
    if metaData.count + 28 > MAX_BLE_META_BYTES {
        throw BleFallbackCapError.metadataExceedsLimit(metaBytes: metaData.count + 28, limit: MAX_BLE_META_BYTES)
    }
    if !gzData.isEmpty && gzData.count + 28 > maxEncryptedArchiveBytes {
        throw BleFallbackCapError.exceedsCompressedOrEncryptedLimit(
            totalRawBytes: totalRawBytes,
            encryptedBytes: gzData.count + 28,
            limit: maxEncryptedArchiveBytes
        )
    }
    return (metaData, gzData)
}

func buildEncryptedBleFallbackFrame(
    metaData: Data,
    gzData: Data,
    totalRawBytes: Int64 = 0,
    sessionKey: SymmetricKey,
    maxEncryptedArchiveBytes: Int = MAX_ENCRYPTED_BLE_ARCHIVE_BYTES
) throws -> Data {
    let encMeta = encryptBlePayload(metaData, key: sessionKey)
    if encMeta.count > MAX_BLE_META_BYTES {
        throw BleFallbackCapError.metadataExceedsLimit(metaBytes: encMeta.count, limit: MAX_BLE_META_BYTES)
    }
    let encArch = gzData.isEmpty ? Data() : encryptBlePayload(gzData, key: sessionKey)
    if encArch.count > maxEncryptedArchiveBytes {
        throw BleFallbackCapError.exceedsCompressedOrEncryptedLimit(
            totalRawBytes: totalRawBytes,
            encryptedBytes: encArch.count,
            limit: maxEncryptedArchiveBytes
        )
    }
    var frame = Data("ADRE".utf8)
    var mLen = UInt32(encMeta.count).bigEndian
    var aLen = UInt32(encArch.count).bigEndian
    frame.append(Data(bytes: &mLen, count: 4))
    frame.append(Data(bytes: &aLen, count: 4))
    frame.append(encMeta)
    frame.append(encArch)
    return frame
}

func buildEncryptedBleFallbackFrame(
    files: [URL],
    urls: [String],
    totalRawBytes: Int64,
    senderName: String,
    sessionKey: SymmetricKey,
    maxEncryptedArchiveBytes: Int = MAX_ENCRYPTED_BLE_ARCHIVE_BYTES,
    rawPrecheckMaxBytes: Int64 = BLE_RAW_PRECHECK_MAX_BYTES
) throws -> Data {
    let prepared = try prepareBleFallbackPayload(
        files: files,
        urls: urls,
        totalRawBytes: totalRawBytes,
        senderName: senderName,
        maxEncryptedArchiveBytes: maxEncryptedArchiveBytes,
        rawPrecheckMaxBytes: rawPrecheckMaxBytes
    )
    return try buildEncryptedBleFallbackFrame(
        metaData: prepared.metaData,
        gzData: prepared.gzData,
        totalRawBytes: totalRawBytes,
        sessionKey: sessionKey,
        maxEncryptedArchiveBytes: maxEncryptedArchiveBytes
    )
}

@discardableResult
func extractDvzipCpioToDownloads(
    archiveData: Data,
    metaDict: [String: Any],
    downloadsDir: URL? = nil,
    maxDecompressedBytes: Int = 100_000_000
) -> Bool {
    let downloads = downloadsDir ?? FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads")
    let rawSender = (metaDict["SenderComputerName"] as? String) ?? "Android Peer"
    let cleanSender = sanitizeHistoryField(rawSender)
    let sender = cleanSender.isEmpty ? "Android Peer" : cleanSender

    var handledUrls = 0
    if let items = metaDict["Items"] as? [Any] {
        for item in items {
            if let raw = item as? String,
               let parsed = parseSafeExternalWebUrl(raw) {
                let s = parsed.absoluteString
                print("[BLE-RX] Received URL from \(sender): \(s)")
                appendReceivedLog(kind: "URL", value: s, sizeBytes: Int64(s.utf8.count), direction: "received", peerName: sender)
                DispatchQueue.main.async {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(s, forType: .string)
                }
                safeMacNotification(message: "\(s)\n(Copied to clipboard)", title: "GlideDrop link from \(sender)")
                handledUrls += 1
            }
        }
    }

    var savedFiles: [String] = []
    if !archiveData.isEmpty {
        var manifestList: [[String: Any]] = []
        if let filesArr = metaDict["Files"] as? [[String: Any]] {
            for fd in filesArr {
                if let fname = fd["FileName"] as? String {
                    let isDir = (fd["FileIsDirectory"] as? Bool) == true
                    let bom = (fd["FileBomPath"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
                    let resolvedName: String = {
                        if let bom = bom, !bom.isEmpty {
                            let stripped = bom.hasPrefix("./") ? String(bom.dropFirst(2)) : bom
                            if stripped.contains("/") || isDir {
                                return stripped
                            }
                        }
                        return fname
                    }()
                    let fsize = (fd["FileSize"] as? NSNumber)?.int64Value ?? 0
                    var entry: [String: Any] = ["name": resolvedName, "size": fsize, "is_dir": isDir]
                    if (fd["FileTreeMode"] as? Bool) == true {
                        entry["is_tree_root"] = true
                        if let fc = (fd["FileTreeFileCount"] as? NSNumber)?.uint64Value {
                            entry["tree_file_count"] = fc
                        }
                        if let sc = (fd["FileTreeSubfolderCount"] as? NSNumber)?.uint64Value {
                            entry["tree_subfolder_count"] = sc
                        }
                    }
                    manifestList.append(entry)
                }
            }
        }
        let manifestJson = (try? String(data: JSONSerialization.data(withJSONObject: manifestList), encoding: .utf8)) ?? "[]"
        let extractedPaths: [String]
        if RustCoreFfi.shared.isLoaded {
            guard let paths = RustCoreFfi.shared.extractDvzipMemory(
                archiveData: archiveData,
                destDir: downloads.path,
                maxBytes: UInt64(max(0, maxDecompressedBytes)),
                manifestJson: manifestJson
            ) else {
                return false
            }
            extractedPaths = paths
        } else {
            let tmpBin = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("glidedrop_ble_\(UUID().uuidString).dvzip")
            guard writeAtomicPrivateFile(data: archiveData, to: tmpBin) else {
                return false
            }
            defer { try? FileManager.default.removeItem(at: tmpBin) }
            guard let rustBin = resolveTransportBinaryPath() else {
                print("[BLE-RX] GlideDrop Core binary (glidedrop-transport) not found; failing closed.")
                fflush(stdout)
                return false
            }
            let py = Process()
            py.executableURL = URL(fileURLWithPath: rustBin)
            py.arguments = [
                "extract",
                "--archive", tmpBin.path,
                "--dest", downloads.path,
                "--max-bytes", String(maxDecompressedBytes),
                "--manifest-json", manifestJson
            ]
            let outPipe = Pipe()
            py.standardOutput = outPipe
            do {
                try py.run()
            } catch {
                try? outPipe.fileHandleForWriting.close()
                try? outPipe.fileHandleForReading.close()
                return false
            }
            try? outPipe.fileHandleForWriting.close()
            let rawOutData = outPipe.fileHandleForReading.readDataToEndOfFile()
            try? outPipe.fileHandleForReading.close()
            py.waitUntilExit()
            guard py.terminationStatus == 0 else {
                return false
            }
            let pyOut = String(data: rawOutData, encoding: .utf8) ?? ""
            extractedPaths = pyOut.split(separator: "\n").map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        }
        for p in extractedPaths {
            let sz = (try? FileManager.default.attributesOfItem(atPath: p)[.size] as? Int64) ?? 0
            appendReceivedLog(kind: "FILE", value: p, sizeBytes: sz, direction: "received", peerName: sender)
            savedFiles.append(URL(fileURLWithPath: p).lastPathComponent)
        }
        guard !savedFiles.isEmpty || handledUrls > 0 else {
            return false
        }
    } else if handledUrls == 0 {
        return false
    }

    playGlassSound()

    if let first = savedFiles.first {
        let target = downloads.appendingPathComponent(first)
        let cleanFirst = sanitizeHistoryField(first)
        print("[BLE-RX] Saved to \(target.path)")
        fflush(stdout)
        safeMacNotification(message: "Saved \(cleanFirst.isEmpty ? "file" : cleanFirst) to Downloads", title: "GlideDrop from \(sender)")
    }
    return true
}

// ============================================================================
// Daemon Mode: Mac BLE L2CAP Receiver (Peripheral) + Live Peer BLE Scanner
// ============================================================================
final class BleGlideDropDaemon: NSObject, CBPeripheralManagerDelegate, CBCentralManagerDelegate, CBPeripheralDelegate {
    static weak var shared: BleGlideDropDaemon?
    var pm: CBPeripheralManager!
    var cm: CBCentralManager!
    var activeChannels: [CBL2CAPChannel] = []
    var discoveredPeerPeripheral: CBPeripheral?
    var activePingPeripheral: CBPeripheral?
    var discoveredPeerPsm: CBL2CAPPSM = 0
    var discoveredPeerRssi: Int = -50
    var lastDiscoveredTime: TimeInterval = 0
    var pingChannel: CBL2CAPChannel?
    var isPingingPeer: Bool = false
    var pingStartedAt: TimeInterval = 0
    var lastPingTime: TimeInterval = 0
    var pingTimer: DispatchSourceTimer?
    private let pingStateLock = NSLock()
    private let bleQueue = DispatchQueue(label: "com.glidedrop.ble-daemon", qos: .userInitiated)
    private let bleQueueKey = DispatchSpecificKey<UInt8>()
    private var pingPeerDisconnected: Bool = false
    private var inProcessSendCount: Int = 0
    private let sendIpcQueue = DispatchQueue(label: "com.glidedrop.ble-send-ipc", qos: .userInitiated)
    private var sendIpcSocketFd: Int32 = -1

    func setInProcessSendActive(_ active: Bool) {
        pingStateLock.lock()
        if active {
            inProcessSendCount += 1
        } else {
            inProcessSendCount = max(0, inProcessSendCount - 1)
        }
        let isBusy = inProcessSendCount > 0
        pingStateLock.unlock()
        runOnBleQueue { [weak self] in
            guard let self = self else { return }
            if isBusy {
                self.isPingingPeer = false
                self.closeStreamSafely(self.pingChannel?.inputStream)
                self.closeStreamSafely(self.pingChannel?.outputStream)
                self.pingChannel = nil
                self.activePingPeripheral = nil
                if self.cm?.state == .poweredOn && self.cm?.isScanning == true {
                    self.cm.stopScan()
                }
            } else if loadMacSettings().visible && self.cm?.state == .poweredOn {
                self.cm.scanForPeripherals(
                    withServices: nil,
                    options: [CBCentralManagerScanOptionAllowDuplicatesKey: true]
                )
            }
        }
    }

    func isInProcessSendActive() -> Bool {
        pingStateLock.lock()
        defer { pingStateLock.unlock() }
        return inProcessSendCount > 0
    }

    private func runOnBleQueue(_ block: @escaping () -> Void) {
        if DispatchQueue.getSpecific(key: bleQueueKey) != nil {
            block()
        } else {
            bleQueue.async(execute: block)
        }
    }
    private var incomingL2capChannelCount: Int = 0
    private let maxConcurrentIncomingL2cap = 4
    private var isPublishingL2cap: Bool = false
    private var hasPublishedGattService: Bool = false
    private var _publishedPsm: CBL2CAPPSM = 0
    private var lastRecordedAd: (id: String, name: String, psm: Int, rssi: Int, at: TimeInterval)? = nil

    func getPublishedPsm() -> CBL2CAPPSM {
        pingStateLock.lock()
        defer { pingStateLock.unlock() }
        return _publishedPsm
    }

    func setPublishedPsm(_ psm: CBL2CAPPSM) {
        pingStateLock.lock()
        _publishedPsm = psm
        pingStateLock.unlock()
    }

    func setPingPeerDisconnected(_ val: Bool) {
        pingStateLock.lock()
        pingPeerDisconnected = val
        pingStateLock.unlock()
    }

    func isPingPeerDisconnected() -> Bool {
        pingStateLock.lock()
        defer { pingStateLock.unlock() }
        return pingPeerDisconnected
    }

    private func tryAcquireIncomingL2capChannelSlot() -> Bool {
        pingStateLock.lock()
        defer { pingStateLock.unlock() }
        guard incomingL2capChannelCount < maxConcurrentIncomingL2cap else { return false }
        incomingL2capChannelCount += 1
        return true
    }

    private func decrementIncomingL2capChannelCount() {
        pingStateLock.lock()
        incomingL2capChannelCount = max(0, incomingL2capChannelCount - 1)
        pingStateLock.unlock()
    }

    func hasActiveIncomingL2capChannel() -> Bool {
        pingStateLock.lock()
        defer { pingStateLock.unlock() }
        return incomingL2capChannelCount > 0
    }

    override init() {
        super.init()
        bleQueue.setSpecific(key: bleQueueKey, value: 1)
        clearActivePeersOnDisk()
        try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("p2p_status"))
        pm = CBPeripheralManager(delegate: self, queue: bleQueue)
        cm = CBCentralManager(delegate: self, queue: bleQueue)
        Self.shared = self
        let timer = DispatchSource.makeTimerSource(queue: bleQueue)
        timer.schedule(deadline: .now() + 1.5, repeating: 1.5)
        timer.setEventHandler { [weak self] in
            self?.pingPeerIfNeeded()
        }
        timer.resume()
        pingTimer = timer
        startSendIpcServer()
    }

    deinit {
        pingTimer?.cancel()
        if sendIpcSocketFd >= 0 {
            close(sendIpcSocketFd)
            sendIpcSocketFd = -1
        }
    }

    static func makeUnixSocketAddress(path: String) -> sockaddr_un? {
        var addr = sockaddr_un()
        let maxLen = MemoryLayout.size(ofValue: addr.sun_path)
        guard path.utf8.count < maxLen else { return nil }
        addr.sun_family = sa_family_t(AF_UNIX)
        path.withCString { cstr in
            withUnsafeMutablePointer(to: &addr.sun_path) { ptr in
                ptr.withMemoryRebound(to: CChar.self, capacity: maxLen) { dst in
                    _ = strncpy(dst, cstr, maxLen - 1)
                }
            }
        }
        return addr
    }

    private func startSendIpcServer() {
        let sockPath = STATE_DIR.appendingPathComponent("ble_send.sock").path
        guard var addr = Self.makeUnixSocketAddress(path: sockPath) else { return }
        ensurePrivateStateDir(STATE_DIR)
        unlink(sockPath)
        let fd = socket(AF_UNIX, SOCK_STREAM, 0)
        guard fd >= 0 else { return }
        let oldMask = umask(0o077)
        let bindRc = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                Darwin.bind(fd, saPtr, socklen_t(MemoryLayout<sockaddr_un>.size))
            }
        }
        umask(oldMask)
        guard bindRc == 0, listen(fd, 8) == 0 else {
            close(fd)
            return
        }
        chmod(sockPath, 0o600)
        sendIpcSocketFd = fd
        sendIpcQueue.async { [weak self] in
            while let self = self, self.sendIpcSocketFd == fd {
                let clientFd = accept(fd, nil, nil)
                if clientFd < 0 {
                    if errno == EINTR { continue }
                    break
                }
                var euid: uid_t = 0
                var egid: gid_t = 0
                guard getpeereid(clientFd, &euid, &egid) == 0, euid == geteuid() else {
                    close(clientFd)
                    continue
                }
                DispatchQueue.global(qos: .userInitiated).async {
                    self.handleSendIpcClient(clientFd)
                }
            }
        }
    }

    private func handleSendIpcClient(_ clientFd: Int32) {
        defer { close(clientFd) }
        var reqBuf = Data()
        var chunk = [UInt8](repeating: 0, count: 4096)
        while reqBuf.count < 262_144 {
            let n = recv(clientFd, &chunk, chunk.count, 0)
            if n <= 0 { break }
            reqBuf.append(chunk, count: n)
            if reqBuf.contains(0x0A) { break }
        }
        guard let line = String(data: reqBuf, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
              let lineData = line.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: lineData)) as? [String: Any] else {
            let err = "{\"exitCode\":1,\"message\":\"[BLE-Send] Invalid IPC request\"}\n"
            _ = err.withCString { Darwin.send(clientFd, $0, strlen($0), 0) }
            return
        }
        let rawFiles = (obj["files"] as? [String]) ?? []
        let urls = (obj["urls"] as? [String]) ?? []
        let rawPeerId = obj["peerId"] as? String
        let s = loadMacSettings()
        let peerId = (rawPeerId?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false)
            ? rawPeerId
            : (s.autoRelayToPinned ? s.pinnedPeerId : nil)
        let proto = obj["protocol"] as? String
        var validFiles: [URL] = []
        for path in rawFiles {
            let u = URL(fileURLWithPath: path)
            if let attrs = try? FileManager.default.attributesOfItem(atPath: u.path),
               let ftype = attrs[.type] as? FileAttributeType,
               ftype != .typeSymbolicLink,
               FileManager.default.fileExists(atPath: u.path) {
                validFiles.append(u)
            }
        }
        let sem = DispatchSemaphore(value: 0)
        var exitCode: Int32 = 1
        var outMsg = ""
        _ = Self.runInProcessBleSend(files: validFiles, urls: urls, preferredPeerId: peerId, requestedProtocol: proto) { code, msg in
            exitCode = code
            outMsg = msg
            sem.signal()
        }
        sem.wait()
        let respObj: [String: Any] = ["exitCode": Int(exitCode), "message": outMsg]
        if let respData = try? JSONSerialization.data(withJSONObject: respObj),
           var respLine = String(data: respData, encoding: .utf8) {
            respLine.append("\n")
            _ = respLine.withCString { Darwin.send(clientFd, $0, strlen($0), 0) }
        }
    }

    @discardableResult
    static func runInProcessBleSend(
        files: [URL],
        urls: [String] = [],
        preferredPeerId: String? = nil,
        requestedProtocol: String? = nil,
        completion: @escaping (Int32, String) -> Void
    ) -> BleGlideDropSender? {
        guard !files.isEmpty || !urls.isEmpty else {
            writeProgressJson(active: false)
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            completion(1, "Usage: glidedrop-daemon send <file_or_url1> [file_or_url2 ...]")
            return nil
        }
        shared?.setInProcessSendActive(true)
        let completionLock = NSLock()
        var completed = false
        var watchdogTimer: DispatchSourceTimer? = nil
        var retainedSender: BleGlideDropSender? = nil

        let finishOnce: (Int32, String) -> Void = { code, msg in
            completionLock.lock()
            if completed {
                completionLock.unlock()
                return
            }
            completed = true
            completionLock.unlock()
            watchdogTimer?.cancel()
            watchdogTimer = nil
            retainedSender = nil
            shared?.setInProcessSendActive(false)
            completion(code, msg)
        }

        let sender: BleGlideDropSender
        do {
            sender = try BleGlideDropSender(
                files: files,
                urls: urls,
                preferredPeerId: preferredPeerId,
                requestedProtocol: requestedProtocol,
                onComplete: finishOnce
            )
        } catch {
            writeProgressJson(active: false)
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            finishOnce(1, "[BLE-Send] \(error.localizedDescription)")
            return nil
        }
        retainedSender = sender

        var deadline = BleSenderActivityDeadline()
        let timer = DispatchSource.makeTimerSource(queue: DispatchQueue.global(qos: .utility))
        timer.schedule(deadline: .now() + 1.0, repeating: 1.0)
        timer.setEventHandler {
            let _ = retainedSender
            guard deadline.hasTimedOut(
                transferStarted: sender.connectState.transferStarted,
                progressUpdatedAt: senderProgressUpdatedAt(),
                now: Date().timeIntervalSince1970
            ) else { return }
            let msg = sender.connectState.transferStarted
                ? "[BLE-Send] Send stalled: no sender activity for 300s"
                : "[BLE-Send] Timed out establishing BLE L2CAP connection"
            sender.cancelFromWatchdog(message: msg)
        }
        watchdogTimer = timer
        timer.resume()
        return sender
    }

    private func closeStreamSafely(_ stream: Stream?) {
        stream?.close()
    }

    private func publishGattServiceAndAdvertise(peripheral: CBPeripheralManager, psm: CBL2CAPPSM) {
        guard loadMacSettings().visible, peripheral.state == .poweredOn, psm > 0 else { return }
        if peripheral.isAdvertising {
            peripheral.stopAdvertising()
        }
        peripheral.removeAllServices()
        var le = UInt16(psm).littleEndian
        let psmData = Data(bytes: &le, count: 2)
        let ch = CBMutableCharacteristic(
            type: MAC_PSM_CHAR_UUID,
            properties: [.read],
            value: psmData,
            permissions: [.readable]
        )
        let svc = CBMutableService(type: MAC_SERVICE_UUID, primary: true)
        svc.characteristics = [ch]
        peripheral.add(svc)
        hasPublishedGattService = true
        let psmUuid = CBUUID(string: String(format: "%04X", 0xAD00 | (Int(psm) & 0xFF)))
        // Keep primary advertisement <= 25 bytes (3B Flags + 18B MAC_SERVICE_UUID + 4B psmUuid)
        // so macOS CoreBluetooth never pushes MAC_SERVICE_UUID into the proprietary Apple Overflow Area.
        peripheral.startAdvertising([
            CBAdvertisementDataServiceUUIDsKey: [MAC_SERVICE_UUID, psmUuid]
        ])
        print("[BLE-Daemon] Started BLE advertising on PSM \(psm)")
        fflush(stdout)
    }

    private func ensurePeripheralPublishedAndAdvertising() {
        guard loadMacSettings().visible, let pm = pm, pm.state == .poweredOn else { return }
        let curPsm = getPublishedPsm()
        if curPsm == 0 {
            if !isPublishingL2cap {
                isPublishingL2cap = true
                pm.publishL2CAPChannel(withEncryption: false)
            }
            return
        }
        if !hasPublishedGattService {
            publishGattServiceAndAdvertise(peripheral: pm, psm: curPsm)
        } else if !pm.isAdvertising {
            let psmUuid = CBUUID(string: String(format: "%04X", 0xAD00 | (Int(curPsm) & 0xFF)))
            pm.startAdvertising([
                CBAdvertisementDataServiceUUIDsKey: [MAC_SERVICE_UUID, psmUuid]
            ])
            print("[BLE-Daemon] Started BLE advertising on PSM \(curPsm)")
            fflush(stdout)
        }
    }

    func stopAdvertisingAndScanning() {
        runOnBleQueue { [weak self] in
            guard let self = self else { return }
            self.isPublishingL2cap = false
            let prevPsm = self.getPublishedPsm()
            if self.pm?.state == .poweredOn {
                if self.pm.isAdvertising {
                    self.pm.stopAdvertising()
                }
                // Removing GATT services clears macOS CoreBluetooth Overflow Area service advertisements
                // so phones cannot continue discovering this Mac after "Discoverable Nearby" is turned off.
                self.pm.removeAllServices()
                self.hasPublishedGattService = false
                if prevPsm > 0 {
                    self.pm.unpublishL2CAPChannel(prevPsm)
                }
                print("[BLE-Daemon] Stopped BLE advertising, GATT services, and L2CAP channel (Incoming radio turned off)")
            } else {
                self.pm?.removeAllServices()
                self.hasPublishedGattService = false
            }
            self.setPublishedPsm(0)
            let openChannels = self.activeChannels
            self.activeChannels.removeAll()
            for ch in openChannels {
                self.closeStreamSafely(ch.inputStream)
                self.closeStreamSafely(ch.outputStream)
            }
            if self.cm?.state == .poweredOn {
                self.cm?.stopScan()
                print("[BLE-Daemon] Stopped BLE scanning (Incoming radio turned off)")
            }
            self.cancelActivePing()
            self.discoveredPeerPeripheral = nil
            self.discoveredPeerPsm = 0
            clearActivePeersOnDisk()
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("p2p_status"))
        }
    }

    func startAdvertisingAndScanning() {
        runOnBleQueue { [weak self] in
            guard let self = self else { return }
            let settings = loadMacSettings()
            guard settings.visible else {
                self.stopAdvertisingAndScanning()
                return
            }
            if self.cm?.state == .poweredOn {
                self.cm?.stopScan()
                self.cm?.scanForPeripherals(
                    withServices: nil,
                    options: [CBCentralManagerScanOptionAllowDuplicatesKey: true]
                )
            }
            self.ensurePeripheralPublishedAndAdvertising()
        }
    }

    func rescanNow() {
        runOnBleQueue { [weak self] in
            guard let self = self else { return }
            let settings = loadMacSettings()
            guard settings.visible else {
                self.stopAdvertisingAndScanning()
                return
            }
            self.cancelActivePing()
            self.lastPingTime = 0
            if self.cm.state == .poweredOn {
                self.cm.stopScan()
                self.cm.scanForPeripherals(
                    withServices: nil,
                    options: [CBCentralManagerScanOptionAllowDuplicatesKey: true]
                )
            }
            self.ensurePeripheralPublishedAndAdvertising()
            self.pingPeerIfNeeded()
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        let settings = loadMacSettings()
        guard settings.visible else { return }
        if central.state == .poweredOn {
            central.scanForPeripherals(
                withServices: nil,
                options: [CBCentralManagerScanOptionAllowDuplicatesKey: true]
            )
        }
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        let settings = loadMacSettings()
        guard settings.visible else { return }

        let rssiVal = RSSI.intValue
        // Ignore invalid CoreBluetooth RSSI (127 = unavailable)
        if rssiVal == 127 || rssiVal < -98 { return }

        let uuids = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID]) ?? []
        let svcData = (advertisementData[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data]) ?? [:]
        guard uuids.contains(P2P_SERVICE_UUID) || svcData[P2P_DATA_UUID] != nil else { return }

        var peerPsm: UInt16 = 0
        var advertisedName: String? = nil
        if let d = svcData[P2P_DATA_UUID], d.count >= 2 {
            peerPsm = UInt16(d[d.startIndex]) | (UInt16(d[d.startIndex + 1]) << 8)
            if d.count > 2 {
                let nameSlice = d.subdata(in: (d.startIndex + 2)..<d.endIndex)
                if let decoded = String(data: nameSlice, encoding: .utf8)?
                    .trimmingCharacters(in: .whitespacesAndNewlines),
                   !decoded.isEmpty {
                    advertisedName = decoded
                }
            }
        }
        guard peerPsm > 0 else { return }
        let peerIdStr = peripheral.identifier.uuidString
        let nowTs = Date().timeIntervalSince1970
        let fallbackLocalName = (advertisementData[CBAdvertisementDataLocalNameKey] as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let shouldRefreshDiskLookup = lastRecordedAd == nil ||
            lastRecordedAd!.id != peerIdStr ||
            lastRecordedAd!.psm != Int(peerPsm) ||
            (nowTs - lastRecordedAd!.at) >= 1.0 ||
            abs(rssiVal - lastRecordedAd!.rssi) >= 4
        if shouldRefreshDiskLookup {
            // Preserve full name if already learned via L2CAP or previous named packet
            let existingFull = loadActivePeersFromDisk(maxAge: PEER_LIVE_TTL_SECONDS)
                .first(where: { $0.id == peerIdStr && !$0.name.hasPrefix("Android Peer (") && $0.name != "Android Peer" })?.name
            let rawPeerName: String = {
                if let ex = existingFull, ex.count > (advertisedName?.count ?? 0) { return ex }
                if let n = advertisedName, !n.isEmpty { return n }
                if let ln = fallbackLocalName, !ln.isEmpty, !ln.hasPrefix("AD-") { return ln }
                if let pn = peripheral.name?.trimmingCharacters(in: .whitespacesAndNewlines), !pn.isEmpty, !pn.hasPrefix("AD-") {
                    return pn
                }
                return "Android Peer (\(peripheral.identifier.uuidString.prefix(4)))"
            }()
            let safePeerName = sanitizeHistoryField(rawPeerName)
            let peerName = safePeerName.isEmpty ? "Android Peer" : safePeerName

            recordActivePeerOnDisk(
                id: peerIdStr,
                name: peerName,
                transport: "5GHz P2P • BLE PSM \(peerPsm)",
                address: peerIdStr,
                psm: Int(peerPsm),
                rssi: rssiVal
            )
            lastRecordedAd = (id: peerIdStr, name: peerName, psm: Int(peerPsm), rssi: rssiVal, at: nowTs)
        }

        discoveredPeerPeripheral = peripheral
        discoveredPeerPsm = CBL2CAPPSM(peerPsm)
        discoveredPeerRssi = rssiVal
        lastDiscoveredTime = nowTs
        pingPeerIfNeeded()
    }

    func cancelActivePing() {
        runOnBleQueue { [weak self] in
            guard let self = self else { return }
            self.isPingingPeer = false
            self.closeStreamSafely(self.pingChannel?.inputStream)
            self.closeStreamSafely(self.pingChannel?.outputStream)
            self.pingChannel = nil
            let target = self.activePingPeripheral ?? self.discoveredPeerPeripheral
            self.activePingPeripheral = nil
            if let p = target {
                self.cm.cancelPeripheralConnection(p)
            }
        }
    }

    func pingPeerIfNeeded() {
        let settings = loadMacSettings()
        guard settings.visible else {
            if pm?.isAdvertising == true || hasPublishedGattService || getPublishedPsm() > 0 ||
               (cm?.state == .poweredOn && cm?.isScanning == true) || isPingingPeer {
                stopAdvertisingAndScanning()
            }
            return
        }
        let now = Date().timeIntervalSince1970
        let txProgress = STATE_DIR.appendingPathComponent("transfer_progress.json")
        let hasActiveTxProgress: Bool = {
            guard FileManager.default.fileExists(atPath: txProgress.path) else { return false }
            if let d = try? Data(contentsOf: txProgress),
               let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
               (obj["active"] as? Bool) == true {
                let updatedAt = (obj["updatedAt"] as? Double) ?? now
                if (now - updatedAt) < TX_LOCK_TTL_SECONDS {
                    return true
                }
            } else if let attrs = try? FileManager.default.attributesOfItem(atPath: txProgress.path),
                      let mtime = attrs[.modificationDate] as? Date,
                      (now - mtime.timeIntervalSince1970) < TX_LOCK_TTL_SECONDS {
                return true
            }
            try? FileManager.default.removeItem(at: txProgress)
            return false
        }()
        let hasPendingAsk = FileManager.default.fileExists(atPath: STATE_DIR.appendingPathComponent("pending_ask.json").path)
        if isWp2pJoinActive() ||
           isInProcessSendActive() ||
           hasActiveIncomingL2capChannel() ||
           hasPendingAsk ||
           hasActiveTxInProgressLock(now: now) ||
           hasActiveTxProgress ||
           hasActiveTcpReceiverConnection() {
            if cm.state == .poweredOn && cm.isScanning {
                cm.stopScan()
            }
            if !isWp2pJoinActive() && !hasActiveIncomingL2capChannel() && !hasPendingAsk && isPingingPeer {
                isPingingPeer = false
                pingChannel = nil
                activePingPeripheral = nil
            }
            return
        }
        if cm.state == .poweredOn && !cm.isScanning {
            cm.scanForPeripherals(
                withServices: nil,
                options: [CBCentralManagerScanOptionAllowDuplicatesKey: true]
            )
        }
        if isPingingPeer {
            if now - pingStartedAt > 16.0 {
                cancelActivePing()
            }
            return
        }
        guard cm.state == .poweredOn,
              let p = discoveredPeerPeripheral,
              discoveredPeerPsm > 0,
              now - lastDiscoveredTime <= 10.0,
              now - lastPingTime >= 1.8 else {
            return
        }
        isPingingPeer = true
        activePingPeripheral = p
        pingStartedAt = now
        lastPingTime = now
        p.delegate = self
        if p.state == .connected {
            p.openL2CAPChannel(discoveredPeerPsm)
        } else {
            cm.connect(p, options: nil)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard discoveredPeerPsm > 0 else {
            isPingingPeer = false
            activePingPeripheral = nil
            return
        }
        peripheral.openL2CAPChannel(discoveredPeerPsm)
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        if activePingPeripheral == nil || activePingPeripheral === peripheral {
            isPingingPeer = false
            activePingPeripheral = nil
        }
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if activePingPeripheral == nil || activePingPeripheral === peripheral {
            setPingPeerDisconnected(true)
            isPingingPeer = false
            activePingPeripheral = nil
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard loadMacSettings().visible else {
            closeStreamSafely(channel?.inputStream)
            closeStreamSafely(channel?.outputStream)
            cancelActivePing()
            return
        }
        guard let ch = channel, error == nil else {
            discoveredPeerPsm = 0
            isPingingPeer = false
            activePingPeripheral = nil
            return
        }
        setPingPeerDisconnected(false)
        pingChannel = ch
        let targetPeerId = peripheral.identifier.uuidString
        let currentPsm = Int(discoveredPeerPsm)
        let currentRssi = discoveredPeerRssi
        let curLocalPsm = getPublishedPsm()
        let myPsm = Int(curLocalPsm > 0 ? curLocalPsm : 0)
        if myPsm == 0 {
            print("[BLE-Daemon] Warning: local L2CAP PSM not published yet when sending heartbeat PING")
            fflush(stdout)
        }
        let macName = loadMacSettings().deviceName

        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let cancelPeripheralIfSafe: () -> Void = {
                guard let self = self else { return }
                let nowTs = Date().timeIntervalSince1970
                let askPending = FileManager.default.fileExists(atPath: STATE_DIR.appendingPathComponent("pending_ask.json").path)
                if !self.hasActiveIncomingL2capChannel() &&
                   !isWp2pJoinActive() &&
                   !askPending &&
                   !hasActiveTxInProgressLock(now: nowTs) {
                    self.cm.cancelPeripheralConnection(peripheral)
                }
            }
            guard let inp = ch.inputStream, let out = ch.outputStream else {
                self?.bleQueue.async {
                    self?.pingChannel = nil
                    self?.isPingingPeer = false
                    if self?.activePingPeripheral === peripheral {
                        self?.activePingPeripheral = nil
                    }
                    cancelPeripheralIfSafe()
                }
                return
            }
            inp.open()
            out.open()
            defer {
                inp.close()
                out.close()
                self?.bleQueue.async {
                    self?.pingChannel = nil
                    self?.isPingingPeer = false
                    if self?.activePingPeripheral === peripheral {
                        self?.activePingPeripheral = nil
                    }
                    cancelPeripheralIfSafe()
                }
            }

            let pingPayload = Data("\(macName)\t\(myPsm)\t\(currentRssi)\n".utf8)
            var frame = Data("PING".utf8)
            var mLen = UInt32(pingPayload.count).bigEndian
            var aLen = UInt32(0).bigEndian
            frame.append(Data(bytes: &mLen, count: 4))
            frame.append(Data(bytes: &aLen, count: 4))
            frame.append(pingPayload)

            guard writeAll(out, data: frame) else {
                self?.bleQueue.async { self?.discoveredPeerPsm = 0 }
                return
            }

            var bleSessionKey: SymmetricKey? = nil
            while let replyLine = readBleStreamLine(inp, maxLen: 4096, timeout: 15.0) {
                if replyLine.hasPrefix("PONG\t") {
                    let parts = replyLine.dropFirst(5).split(separator: "\t").map(String.init)
                    let remoteName = sanitizeHistoryField(parts.first ?? "")
                    if !remoteName.isEmpty {
                        recordActivePeerOnDisk(
                            id: targetPeerId,
                            name: remoteName,
                            transport: "5GHz P2P • BLE PSM \(currentPsm)",
                            address: targetPeerId,
                            psm: currentPsm,
                            rssi: currentRssi
                        )
                    }
                    return
                }

                let targetPeerName = loadActivePeersFromDisk(maxAge: 30.0).first(where: { $0.id == targetPeerId })?.name ?? "Android Peer"

                if replyLine.hasPrefix("W2P2\t") {
                    self?.bleQueue.async {
                        self?.pingStartedAt = Date().timeIntervalSince1970 + 300.0
                        if self?.cm.state == .poweredOn && self?.cm.isScanning == true {
                            self?.cm.stopScan()
                        }
                    }
                    self?.processIncomingW2p2Join(
                        reqStr: String(replyLine.dropFirst(5)),
                        inp: inp,
                        out: out,
                        errReply: "NO\n",
                        logContext: " heartbeat",
                        peerNameProvider: { targetPeerName },
                        isRemoteDisconnected: { [weak self] in self?.isPingPeerDisconnected() ?? false }
                    )
                    return
                }

                if replyLine.hasPrefix("WP2P") {
                    print("[BLE-Daemon] Rejected unpinned legacy WP2P downgrade attempt over BLE heartbeat")
                    fflush(stdout)
                    _ = writeAll(out, data: Data("NO\n".utf8))
                    return
                }

                if replyLine.hasPrefix("BLEK\t") {
                    let androidPubB64 = String(replyLine.dropFirst(5)).trimmingCharacters(in: .whitespacesAndNewlines)
                    guard self?.performBlekKeyExchange(androidPubB64: androidPubB64, out: out, errReply: "NO\n", bleSessionKey: &bleSessionKey) == true else {
                        return
                    }
                    continue
                }

                if replyLine == "ADRP" {
                    print("[BLE-Daemon] Rejected plaintext ADRP BLE frame — ephemeral E2EE required")
                    fflush(stdout)
                    _ = writeAll(out, data: Data("NO\r\n".utf8))
                    return
                }

                if replyLine == "ADRE" {
                    self?.bleQueue.async { self?.pingStartedAt = Date().timeIntervalSince1970 + 90.0 }
                    let onFrameTimeout: () -> Void = { inp.close(); out.close() }
                    guard let lenHdr = readExact(inp, count: 8, timeout: 15.0, checkCancel: true, onTimeout: onFrameTimeout) else { return }
                    let metaLen = readUInt32BE(lenHdr, offset: 0)
                    let archLen = readUInt32BE(lenHdr, offset: 4)
                    self?.processIncomingAdreTransfer(
                        metaLen: metaLen,
                        archLen: archLen,
                        inp: inp,
                        out: out,
                        activeBleKey: bleSessionKey,
                        sendRejectOnInvalidBounds: false,
                        onTimeout: onFrameTimeout,
                        isRemoteAborted: { [weak self] in
                            isStreamAborted(inp) || (self?.isPingPeerDisconnected() ?? false)
                        }
                    )
                    return
                }
                return
            }
        }
    }

    private func processIncomingW2p2Join(
        reqStr: String,
        inp: InputStream,
        out: OutputStream,
        errReply: String,
        logContext: String,
        peerNameProvider: () -> String,
        isRemoteDisconnected: @escaping () -> Bool
    ) {
        let w2p2Req = parseW2p2Request(reqStr)
        if w2p2Req.version < W2P2_PROTOCOL_VERSION {
            print("[BLE-Daemon] Rejected W2P2 v\(w2p2Req.version)\(logContext) request: peer must update GlideDrop (protocol v\(W2P2_PROTOCOL_VERSION) required)")
            fflush(stdout)
            _ = writeAll(out, data: Data("ERR\tUPDATE\t\(W2P2_PROTOCOL_VERSION)\n".utf8))
            return
        }
        guard verifyW2p2IdentityProof(w2p2Req) else {
            print("[BLE-Daemon] Rejected W2P2\(logContext) handshake: missing or invalid ECDSA identity proof")
            fflush(stdout)
            _ = writeAll(out, data: Data(errReply.utf8))
            return
        }
        let androidPubB64 = w2p2Req.pubB64
        let androidSha256Pin = w2p2Req.tlsFingerprint
        let macSha256Pin = computeLocalMacSha256Pin()
        guard isValidSha256Fingerprint(androidSha256Pin),
              isValidSha256Fingerprint(macSha256Pin),
              let w2p2SessionId = w2p2Req.sessionId, w2p2SessionId.count == W2P2_SESSION_ID_BYTES,
              !androidPubB64.isEmpty,
              let androidPubDer = Data(base64Encoded: androidPubB64),
              let androidPub = try? P256.KeyAgreement.PublicKey(derRepresentation: androidPubDer) else {
            print("[BLE-Daemon] Rejected W2P2\(logContext) handshake: missing/invalid peer public key, session id or TLS fingerprint")
            fflush(stdout)
            _ = writeAll(out, data: Data(errReply.utf8))
            return
        }
        let normalizedPin = normalizeSha256Fingerprint(androidSha256Pin)
        let macPriv = P256.KeyAgreement.PrivateKey()
        guard let sharedSecret = try? macPriv.sharedSecretFromKeyAgreement(with: androidPub),
              let material = deriveW2p2SessionMaterial(
                sharedSecret: sharedSecret,
                sessionId: w2p2SessionId,
                initiatorPubDer: androidPubDer,
                responderPubDer: macPriv.publicKey.derRepresentation,
                initiatorFingerprint: androidSha256Pin,
                responderFingerprint: macSha256Pin
              ) else {
            _ = writeAll(out, data: Data(errReply.utf8))
            return
        }
        let sessionKey = material.sessionKey
        let sessionToken = material.token
        let w2p2VerificationCode = material.verificationCode
        registerP2pSessionToken(sessionToken)
        let macPubB64 = macPriv.publicKey.derRepresentation.base64EncodedString()
        var reply = "OK\t\(macPubB64)\t\(macSha256Pin)"
        if let replyProof = signW2p2IdentityProof(
            version: W2P2_PROTOCOL_VERSION,
            pubB64: macPubB64,
            tlsFp: macSha256Pin,
            sessionIdHex: w2p2HexString(w2p2SessionId),
            domain: "GlideDrop-W2P2-ReplyProof"
        ) {
            reply += "\t\(replyProof.certDerB64)\t\(replyProof.sigB64)"
        }
        reply += "\n"
        guard writeControlBytes(out, data: Data(reply.utf8)) else {
            revokeP2pSessionToken(sessionToken)
            return
        }
        guard let joinLine = readBleStreamLine(inp), joinLine.hasPrefix("JOIN\t") else {
            revokeP2pSessionToken(sessionToken)
            _ = writeAll(out, data: Data(errReply.utf8))
            return
        }
        let encB64 = String(joinLine.dropFirst(5)).trimmingCharacters(in: .whitespacesAndNewlines)
        guard let encData = Data(base64Encoded: encB64),
              let decData = decryptAesGcm(packet: encData, using: sessionKey),
              let decStr = String(data: decData, encoding: .utf8) else {
            print("[BLE-Daemon] Failed to decrypt encrypted W2P2 credentials with ECDH session key")
            revokeP2pSessionToken(sessionToken)
            _ = writeAll(out, data: Data(errReply.utf8))
            return
        }
        guard let parsedJoin = parseWp2pJoinCredentials(decStr) else {
            revokeP2pSessionToken(sessionToken)
            _ = writeAll(out, data: Data(errReply.utf8))
            return
        }
        handleIncomingWp2pJoin(
            ssid: parsedJoin.ssid,
            pass: parsedJoin.pass,
            out: out,
            goIp: parsedJoin.goIp,
            proxyPort: parsedJoin.proxyPort,
            httpsPort: parsedJoin.httpsPort,
            isV2Join: parsedJoin.isV2,
            peerName: peerNameProvider(),
            sessionToken: sessionToken,
            peerTlsFingerprint: normalizedPin,
            inp: inp,
            isRemoteDisconnected: isRemoteDisconnected,
            verificationCode: w2p2VerificationCode
        )
    }

    private func performBlekKeyExchange(
        androidPubB64: String,
        out: OutputStream,
        errReply: String,
        bleSessionKey: inout SymmetricKey?
    ) -> Bool {
        guard bleSessionKey == nil,
              !androidPubB64.isEmpty,
              let androidPubDer = Data(base64Encoded: androidPubB64),
              let androidPub = try? P256.KeyAgreement.PublicKey(derRepresentation: androidPubDer) else {
            _ = writeAll(out, data: Data(errReply.utf8))
            return false
        }
        let macPriv = P256.KeyAgreement.PrivateKey()
        guard let sharedSecret = try? macPriv.sharedSecretFromKeyAgreement(with: androidPub) else {
            _ = writeAll(out, data: Data(errReply.utf8))
            return false
        }
        bleSessionKey = deriveBleFrameKey(sharedSecret: sharedSecret)
        let macPubB64 = macPriv.publicKey.derRepresentation.base64EncodedString()
        return writeAll(out, data: Data("OK\t\(macPubB64)\n".utf8))
    }

    private func validateBplist00Budget(_ data: Data) -> Bool {
        let bytes = [UInt8](data)
        guard bytes.count >= 40,
              Array(bytes[0..<8]) == Array("bplist00".utf8) else { return false }
        let trailerOffset = bytes.count - 32
        let offsetIntSize = Int(bytes[trailerOffset + 6])
        let objectRefSize = Int(bytes[trailerOffset + 7])
        guard [1, 2, 4, 8].contains(offsetIntSize), [1, 2, 4, 8].contains(objectRefSize) else { return false }
        func readBE(_ start: Int, _ count: Int) -> UInt64 {
            var v: UInt64 = 0
            for i in 0..<count { v = (v << 8) | UInt64(bytes[start + i]) }
            return v
        }
        let numObjects = readBE(trailerOffset + 8, 8)
        let topObject = readBE(trailerOffset + 16, 8)
        let offsetTableOffset = readBE(trailerOffset + 24, 8)
        guard numObjects > 0, numObjects <= 2048, topObject < numObjects,
              offsetTableOffset >= 8 else { return false }
        let (tableBytes, multOv) = numObjects.multipliedReportingOverflow(by: UInt64(offsetIntSize))
        guard !multOv else { return false }
        let (tableEnd, addOv) = offsetTableOffset.addingReportingOverflow(tableBytes)
        guard !addOv, tableEnd == UInt64(trailerOffset) else { return false }

        var offsets = [Int](repeating: 0, count: Int(numObjects))
        for idx in 0..<Int(numObjects) {
            let off = readBE(Int(offsetTableOffset) + idx * offsetIntSize, offsetIntSize)
            guard off >= 8 && off < offsetTableOffset else { return false }
            offsets[idx] = Int(off)
        }

        func readCount(_ objOff: Int) -> (count: Int, headerBytes: Int)? {
            guard objOff < Int(offsetTableOffset) else { return nil }
            let low = Int(bytes[objOff] & 0x0F)
            if low != 0x0F { return (low, 1) }
            guard objOff + 1 < Int(offsetTableOffset) else { return nil }
            let lenTag = bytes[objOff + 1]
            guard (lenTag & 0xF0) == 0x10 else { return nil }
            let intLen = 1 << Int(lenTag & 0x0F)
            guard intLen <= 8, objOff + 2 + intLen <= Int(offsetTableOffset) else { return nil }
            let big = readBE(objOff + 2, intLen)
            guard big <= UInt64(8192) else { return nil }
            return (Int(big), 2 + intLen)
        }

        var stack: [(idx: Int, depth: Int)] = [(Int(topObject), 0)]
        var visits = 0
        while let (idx, depth) = stack.popLast() {
            visits += 1
            if visits > 8192 || depth > 16 { return false }
            let off = offsets[idx]
            let marker = bytes[off]
            let high = marker & 0xF0
            if high == 0xA0 || high == 0xC0 || high == 0xD0 {
                guard let (cnt, hdrLen) = readCount(off) else { return false }
                let refCount = (high == 0xD0) ? (cnt * 2) : cnt
                guard refCount <= 4096 else { return false }
                let refsStart = off + hdrLen
                guard refsStart + refCount * objectRefSize <= Int(offsetTableOffset) else { return false }
                for r in 0..<refCount {
                    let ref = readBE(refsStart + r * objectRefSize, objectRefSize)
                    guard ref < numObjects else { return false }
                    stack.append((Int(ref), depth + 1))
                }
            }
        }
        return true
    }

    private func processIncomingAdreTransfer(
        metaLen: Int,
        archLen: Int,
        inp: InputStream,
        out: OutputStream,
        activeBleKey: SymmetricKey?,
        sendRejectOnInvalidBounds: Bool,
        onTimeout: @escaping () -> Void,
        isRemoteAborted: @escaping () -> Bool,
        onConsentGranted: ((_ sender: String) -> Void)? = nil
    ) {
        guard let activeBleKey = activeBleKey else {
            print("[BLE-Daemon] Rejected ADRE frame without prior BLEK ephemeral ECDH key exchange")
            fflush(stdout)
            _ = writeAll(out, data: Data("NO\r\n".utf8))
            return
        }
        guard metaLen > 0 && metaLen <= MAX_BLE_META_BYTES && archLen >= 0 && archLen <= MAX_ENCRYPTED_BLE_ARCHIVE_BYTES else {
            print("[BLE-Daemon] Rejected out-of-bounds ADRE frame: metaLen=\(metaLen), archLen=\(archLen)")
            if sendRejectOnInvalidBounds {
                _ = writeAll(out, data: Data("NO\r\n".utf8))
            }
            return
        }
        print("[BLE-Daemon] Receiving ADRE frame (meta=\(metaLen) B, archive=\(archLen) B)...")
        fflush(stdout)

        guard let rawMeta = readExact(inp, count: metaLen, timeout: 20.0, checkCancel: true, onTimeout: onTimeout),
              let metaData = decryptBlePayload(rawMeta, key: activeBleKey),
              validateBplist00Budget(metaData) else {
            print("[BLE-Daemon] Failed to decrypt or validate ADRE metadata with ephemeral ECDH BLE key")
            _ = writeAll(out, data: Data("NO\r\n".utf8))
            return
        }
        let metaDict = (try? PropertyListSerialization.propertyList(from: metaData, options: [], format: nil)) as? [String: Any] ?? [:]
        let rawSender = (metaDict["SenderComputerName"] as? String) ?? "Android Peer"
        let cleanSender = sanitizeHistoryField(rawSender)
        let sender = cleanSender.isEmpty ? "Android Peer" : cleanSender
        if metaDict["Files"] != nil && (metaDict["Files"] as? [[String: Any]]) == nil {
            print("[BLE-Daemon] Rejected ADRE metadata with malformed Files field")
            _ = writeAll(out, data: Data("NO\r\n".utf8))
            return
        }
        let filesArr = (metaDict["Files"] as? [[String: Any]]) ?? []
        let itemsArr = (metaDict["Items"] as? [Any])?.compactMap { $0 as? String }
            .map { sanitizeHistoryField($0) }.filter { !$0.isEmpty } ?? []
        let fileNames = filesArr.compactMap { $0["FileName"] as? String }
            .map { sanitizeHistoryField($0) }.filter { !$0.isEmpty }
        let displayNames = fileNames + itemsArr
        let prelimLabel = displayNames.first ?? "Incoming BLE File"
        guard let totalAskBytes = checkedBleMetadataTotalBytes(filesArr) else {
            print("[BLE-Daemon] Rejected ADRE metadata with invalid FileSize totals")
            _ = writeAll(out, data: Data("NO\r\n".utf8))
            return
        }
        let effectiveBytes = totalAskBytes > 0 ? totalAskBytes : Int64(archLen)

        if !waitForMacUserAccept(senderName: sender, fileNames: displayNames, totalBytes: effectiveBytes, forcePrompt: true, isRemoteAborted: isRemoteAborted) {
            _ = writeAll(out, data: Data("NO\r\n".utf8))
            return
        }
        onConsentGranted?(sender)

        let archData: Data
        if archLen > 0 {
            guard let rawArch = readExact(
                inp,
                count: archLen,
                trackProgress: true,
                fileLabel: prelimLabel,
                fileCount: max(1, displayNames.count),
                timeout: 30.0,
                checkCancel: true,
                inactivityTimeout: true,
                onTimeout: onTimeout
            ),
            let decodedArch = decryptBlePayload(rawArch, key: activeBleKey) else {
                _ = writeAll(out, data: Data("NO\r\n".utf8))
                return
            }
            archData = decodedArch
        } else {
            archData = Data()
        }
        if extractDvzipCpioToDownloads(archiveData: archData, metaDict: metaDict) {
            _ = writeAll(out, data: Data("OK\r\n".utf8))
        } else {
            _ = writeAll(out, data: Data("NO\r\n".utf8))
        }
    }

    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        guard peripheral.state == .poweredOn else {
            isPublishingL2cap = false
            hasPublishedGattService = false
            setPublishedPsm(0)
            return
        }
        if loadMacSettings().visible {
            ensurePeripheralPublishedAndAdvertising()
        } else {
            if peripheral.isAdvertising {
                peripheral.stopAdvertising()
            }
            peripheral.removeAllServices()
            hasPublishedGattService = false
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didPublishL2CAPChannel PSM: CBL2CAPPSM, error: Error?) {
        isPublishingL2cap = false
        guard error == nil else {
            print("[BLE-Daemon] Failed to publish L2CAP: \(error!)")
            return
        }
        guard loadMacSettings().visible else {
            peripheral.unpublishL2CAPChannel(PSM)
            if peripheral.isAdvertising {
                peripheral.stopAdvertising()
            }
            peripheral.removeAllServices()
            hasPublishedGattService = false
            setPublishedPsm(0)
            print("[BLE-Daemon] Radio visibility is OFF — unpublished PSM \(PSM) immediately")
            fflush(stdout)
            return
        }
        setPublishedPsm(PSM)
        print("[BLE-Daemon] Published Direct BLE L2CAP channel on PSM \(PSM)")
        fflush(stdout)
        publishGattServiceAndAdvertise(peripheral: peripheral, psm: PSM)
    }

    func peripheralManagerDidStartAdvertising(_ peripheral: CBPeripheralManager, error: Error?) {
        print("[BLE-Daemon] Advertising AD-\(getPublishedPsm()) (error=\(String(describing: error)))")
        fflush(stdout)
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard loadMacSettings().visible else {
            closeStreamSafely(channel?.inputStream)
            closeStreamSafely(channel?.outputStream)
            return
        }
        guard let ch = channel, error == nil else { return }
        guard tryAcquireIncomingL2capChannelSlot() else {
            print("[BLE-Daemon] Incoming BLE L2CAP connection cap reached — closing channel on PSM \(ch.psm)")
            fflush(stdout)
            closeStreamSafely(ch.inputStream)
            closeStreamSafely(ch.outputStream)
            return
        }
        activeChannels.append(ch)
        print("[BLE-Daemon] Incoming BLE L2CAP connection on PSM \(ch.psm)")
        fflush(stdout)

        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            guard let inp = ch.inputStream, let out = ch.outputStream else {
                self?.decrementIncomingL2capChannelCount()
                self?.bleQueue.async {
                    self?.activeChannels.removeAll { $0 === ch }
                }
                return
            }
            inp.open()
            out.open()
            defer {
                self?.decrementIncomingL2capChannelCount()
                inp.close()
                out.close()
                self?.bleQueue.async {
                    self?.activeChannels.removeAll { $0 === ch }
                }
            }
            let onChannelTimeout: () -> Void = { inp.close(); out.close() }
            var bleSessionKey: SymmetricKey? = nil
            while true {
                guard let hdr = readExact(inp, count: 12, timeout: 20.0, checkCancel: true, onTimeout: onChannelTimeout) else { return }
                let magic = String(data: hdr.subdata(in: 0..<4), encoding: .ascii) ?? ""
                let metaLen = readUInt32BE(hdr, offset: 4)
                let archLen = readUInt32BE(hdr, offset: 8)
                guard metaLen > 0 && metaLen <= 10_000_000 && archLen >= 0 && archLen <= 100_000_000_000 else {
                    print("[BLE-Daemon] Rejected out-of-bounds frame: metaLen=\(metaLen), archLen=\(archLen)")
                    return
                }

                if magic == "PING" {
                    guard metaLen <= 65_536, archLen == 0,
                          let pingData = readExact(inp, count: metaLen, timeout: 15.0, checkCancel: true, onTimeout: onChannelTimeout),
                          let pingStr = String(data: pingData, encoding: .utf8) else { return }
                    let parts = pingStr.split(separator: "\t").map(String.init)
                    let cleanPeerName = sanitizeHistoryField(parts.first ?? "Android Peer")
                    let peerName = cleanPeerName.isEmpty ? "Android Peer" : cleanPeerName
                    let peerPsm = parts.count >= 2 ? (Int(parts[1]) ?? 0) : 0
                    let peerRssi = parts.count >= 3 ? (Int(parts[2]) ?? -55) : -55
                    let existingPeer = loadActivePeersFromDisk(maxAge: 30.0).first
                    let bestId = existingPeer?.id ?? ch.peer.identifier.uuidString
                    let bestAddr = existingPeer?.address ?? ch.peer.identifier.uuidString
                    let bestPsm = peerPsm > 0 ? peerPsm : (existingPeer?.psm ?? 0)
                    recordActivePeerOnDisk(
                        id: bestId,
                        name: peerName,
                        transport: bestPsm > 0 ? "5GHz P2P • BLE PSM \(bestPsm)" : "5GHz P2P • BLE",
                        address: bestAddr,
                        psm: bestPsm,
                        rssi: existingPeer?.rssi ?? peerRssi
                    )
                    let macName = loadMacSettings().deviceName
                    let myPsm = self?.getPublishedPsm() ?? 0
                    if myPsm == 0 {
                        print("[BLE-Daemon] Warning: local L2CAP PSM not published yet when answering PING")
                        fflush(stdout)
                    }
                    _ = writeAll(out, data: Data("PONG\t\(macName)\t\(myPsm)\n".utf8))
                    return
                }

                if magic == "W2P2" {
                    guard metaLen <= 65_536, archLen == 0,
                          let reqData = readExact(inp, count: metaLen, timeout: 15.0, checkCancel: true, onTimeout: onChannelTimeout),
                          let reqStr = String(data: reqData, encoding: .utf8) else { return }
                    self?.processIncomingW2p2Join(
                        reqStr: reqStr,
                        inp: inp,
                        out: out,
                        errReply: "ERR\n",
                        logContext: "",
                        peerNameProvider: { loadActivePeersFromDisk(maxAge: 30.0).first?.name ?? "Android Peer" },
                        isRemoteDisconnected: { false }
                    )
                    return
                }

                if magic == "WP2P" {
                    print("[BLE-Daemon] Rejected unpinned legacy WP2P downgrade attempt")
                    fflush(stdout)
                    _ = writeAll(out, data: Data("ERR\n".utf8))
                    return
                }

                if magic == "BLEK" {
                    guard metaLen > 0, metaLen <= 4096, archLen == 0,
                          let pubData = readExact(inp, count: metaLen, timeout: 15.0, checkCancel: true, onTimeout: onChannelTimeout),
                          let androidPubB64 = String(data: pubData, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
                          self?.performBlekKeyExchange(androidPubB64: androidPubB64, out: out, errReply: "ERR\n", bleSessionKey: &bleSessionKey) == true else {
                        if !(metaLen > 0 && metaLen <= 4096 && archLen == 0) {
                            _ = writeAll(out, data: Data("ERR\n".utf8))
                        }
                        return
                    }
                    continue
                }

                if magic == "ADRP" {
                    print("[BLE-Daemon] Rejected plaintext ADRP BLE frame — ephemeral E2EE required")
                    fflush(stdout)
                    _ = writeAll(out, data: Data("NO\r\n".utf8))
                    return
                }

                guard magic == "ADRE" else { return }
                self?.processIncomingAdreTransfer(
                    metaLen: metaLen,
                    archLen: archLen,
                    inp: inp,
                    out: out,
                    activeBleKey: bleSessionKey,
                    sendRejectOnInvalidBounds: true,
                    onTimeout: onChannelTimeout,
                    isRemoteAborted: { isStreamAborted(inp) },
                    onConsentGranted: { sender in
                        let existingPeer = loadActivePeersFromDisk(maxAge: 30.0).first
                        let peerId = ch.peer.identifier.uuidString
                        recordActivePeerOnDisk(
                            id: peerId,
                            name: sender,
                            transport: (existingPeer?.psm ?? 0) > 0 ? "5GHz P2P • BLE PSM \(existingPeer!.psm)" : "5GHz P2P • BLE",
                            address: peerId,
                            psm: existingPeer?.psm ?? 0,
                            rssi: existingPeer?.rssi ?? -52
                        )
                    }
                )
                return
            }
        }
    }
}

// ============================================================================
// Sender Mode: Mac -> Android Direct BLE L2CAP Sender (Central)
// ============================================================================
func arbitrateP2pTxTerminalStatus(
    stoppedForCancellationRequest: Bool,
    childTerminationStatus: Int32
) -> Int32 {
    if stoppedForCancellationRequest && childTerminationStatus != 0 {
        return P2P_TX_STOPPED_LOCALLY
    }
    return childTerminationStatus
}

func runP2pTxProcess(_ process: Process, onTick: () -> Void = {}) -> Int32 {
    activeChildTxLock.lock()
    activeChildTxProcess = process
    activeChildTxLock.unlock()
    defer {
        activeChildTxLock.lock()
        activeChildTxProcess = nil
        activeChildTxLock.unlock()
    }
    do {
        try process.run()
    } catch {
        print("[BLE-Send] Could not launch HTTPS sender: \(error.localizedDescription)")
        return 45
    }
    var stoppedForCancellationRequest = false
    while process.isRunning {
        if isTransferCancelled() {
            stoppedForCancellationRequest = true
            process.terminate()
            break
        }
        onTick()
        Thread.sleep(forTimeInterval: 0.25)
    }
    process.waitUntilExit()
    return arbitrateP2pTxTerminalStatus(
        stoppedForCancellationRequest: stoppedForCancellationRequest,
        childTerminationStatus: process.terminationStatus
    )
}

enum BleConnectSwitchAction: Equatable {
    case keepExisting
    case switchTo(peerId: UUID, psm: UInt16)
}

enum BleConnectDropAction: Equatable {
    case ignoreStaleCallback
    case cancelTransfer
    case restartDiscovery
    case fail(String)
}

enum BleOpenFailAction: Equatable {
    case ignoreStaleCallback
    case refreshGatt
    case restartDiscovery
    case fail(String)
}

struct BleSenderConnectState {
    var targetPeerId: UUID? = nil
    var targetPsm: CBL2CAPPSM = 0
    var startedOpen = false
    var transferStarted = false
    var gattRefreshInProgress = false
    var needsGattRefreshOnOpenFail = false
    var isTerminalFailure = false
    var connectRetryCount = 0
    var l2capRetryCount = 0
    var connectAttemptToken = 0
    var connectStartedAt: Date? = nil
    let maxConnectRetries: Int = 3
    let maxL2capRetries: Int = 2

    func isActivePeer(_ peerId: UUID) -> Bool {
        return !transferStarted && !isTerminalFailure && targetPeerId == peerId
    }

    mutating func beginConnect(peerId: UUID, now: Date = Date()) -> Int {
        targetPeerId = peerId
        connectAttemptToken += 1
        connectStartedAt = now
        return connectAttemptToken
    }

    mutating func evaluateDiscoverSwitch(
        discoveredPeerId: UUID,
        psm: UInt16,
        existingConnected: Bool,
        now: Date = Date()
    ) -> BleConnectSwitchAction {
        guard !transferStarted && !isTerminalFailure else { return .keepExisting }
        if !startedOpen && !gattRefreshInProgress && (targetPeerId == nil || targetPeerId == discoveredPeerId) {
            targetPsm = CBL2CAPPSM(psm)
        }
        if let existingId = targetPeerId,
           existingId != discoveredPeerId,
           !existingConnected,
           !startedOpen,
           let started = connectStartedAt,
           now.timeIntervalSince(started) > 2.5 {
            targetPeerId = nil
            connectAttemptToken += 1
            targetPsm = CBL2CAPPSM(psm)
            return .switchTo(peerId: existingId, psm: psm)
        }
        return .keepExisting
    }

    mutating func onConnectTimeout(peerId: UUID, token: Int, isConnected: Bool, cancelled: Bool) -> BleConnectDropAction {
        guard !transferStarted && !isTerminalFailure else { return .ignoreStaleCallback }
        guard connectAttemptToken == token, targetPeerId == peerId, !isConnected else {
            return .ignoreStaleCallback
        }
        targetPeerId = nil
        connectAttemptToken += 1
        startedOpen = false
        gattRefreshInProgress = false
        connectStartedAt = nil
        if cancelled {
            return .cancelTransfer
        }
        connectRetryCount += 1
        if connectRetryCount <= maxConnectRetries {
            return .restartDiscovery
        }
        return .fail("[BLE-Send] Timed out connecting to nearby device over Bluetooth LE")
    }

    mutating func onDidConnect(peerId: UUID) -> Bool {
        guard isActivePeer(peerId) else { return false }
        connectAttemptToken += 1
        connectStartedAt = nil
        return true
    }

    mutating func onDidDrop(peerId: UUID, cancelled: Bool, failureMessage: String) -> BleConnectDropAction {
        guard !transferStarted && !isTerminalFailure else { return .ignoreStaleCallback }
        guard targetPeerId == peerId else { return .ignoreStaleCallback }
        targetPeerId = nil
        connectAttemptToken += 1
        startedOpen = false
        gattRefreshInProgress = false
        connectStartedAt = nil
        if cancelled {
            return .cancelTransfer
        }
        connectRetryCount += 1
        if connectRetryCount <= maxConnectRetries {
            return .restartDiscovery
        }
        return .fail(failureMessage)
    }

    mutating func onDidModifyServices(peerId: UUID, affectsP2p: Bool) -> Bool {
        guard isActivePeer(peerId), affectsP2p else { return false }
        if startedOpen {
            needsGattRefreshOnOpenFail = true
            return false
        }
        if gattRefreshInProgress {
            return false
        }
        targetPsm = 0
        gattRefreshInProgress = true
        return true
    }

    mutating func onDidOpenFailure(peerId: UUID, isConnected: Bool, cancelled: Bool, errorDesc: String) -> BleOpenFailAction {
        guard isActivePeer(peerId) else { return .ignoreStaleCallback }
        startedOpen = false
        if cancelled {
            return .fail("[BLE-Send] Cancellation requested; transfer status unknown")
        }
        l2capRetryCount += 1
        if l2capRetryCount <= maxL2capRetries {
            if isConnected && (needsGattRefreshOnOpenFail || l2capRetryCount == 1) {
                needsGattRefreshOnOpenFail = false
                targetPsm = 0
                gattRefreshInProgress = true
                return .refreshGatt
            }
            if connectRetryCount < maxConnectRetries {
                targetPeerId = nil
                connectAttemptToken += 1
                gattRefreshInProgress = false
                needsGattRefreshOnOpenFail = false
                connectRetryCount += 1
                return .restartDiscovery
            }
        }
        return .fail("[BLE-Send] L2CAP open failed: \(errorDesc)")
    }

    mutating func prepareRestartDiscovery() {
        targetPeerId = nil
        targetPsm = 0
        startedOpen = false
        gattRefreshInProgress = false
        needsGattRefreshOnOpenFail = false
        connectStartedAt = nil
    }
}

private func computePathPayloadStats(_ url: URL) -> (bytes: Int64, fileCount: Int, isDir: Bool) {
    let fm = FileManager.default
    var isDir: ObjCBool = false
    guard fm.fileExists(atPath: url.path, isDirectory: &isDir) else {
        return (0, 0, false)
    }
    if !isDir.boolValue {
        let sz = (try? fm.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.int64Value ?? 0
        return (max(Int64(0), sz), 1, false)
    }
    var totalBytes: Int64 = 0
    var fileCount = 0
    var stack: [(path: String, depth: Int)] = [(url.path, 1)]
    let maxItems = 1_000_000
    let maxDepth = 64
    while let current = stack.popLast() {
        if current.depth > maxDepth { break }
        guard let names = try? fm.contentsOfDirectory(atPath: current.path) else { continue }
        for name in names {
            if name == ".DS_Store" || name == "Thumbs.db" || name == "desktop.ini" || name.hasPrefix("._") {
                continue
            }
            let childPath = (current.path as NSString).appendingPathComponent(name)
            guard let attrs = try? fm.attributesOfItem(atPath: childPath),
                  let ftype = attrs[.type] as? FileAttributeType else {
                continue
            }
            if ftype == .typeSymbolicLink { continue }
            if ftype == .typeDirectory {
                if current.depth + 1 <= maxDepth {
                    stack.append((childPath, current.depth + 1))
                }
            } else if ftype == .typeRegular {
                fileCount += 1
                totalBytes += max(Int64(0), (attrs[.size] as? NSNumber)?.int64Value ?? 0)
                if fileCount >= maxItems {
                    return (totalBytes, fileCount, true)
                }
            }
        }
    }
    return (totalBytes, max(1, fileCount), true)
}

final class BleGlideDropSender: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    var cm: CBCentralManager!
    private let senderQueue = DispatchQueue(label: "com.glidedrop.ble-sender", qos: .userInitiated)
    var targetPeripheral: CBPeripheral?
    var activeChannel: CBL2CAPChannel?
    let files: [URL]
    let urls: [String]
    let totalRawBytes: Int64
    let preparedBlePayload: (metaData: Data, gzData: Data)?
    let displayLabel: String
    let itemCount: Int
    let hasDirectory: Bool
    var peerLabel: String
    let preferredPeerId: String?
    let preferredPeerUuid: UUID?
    let forceBleOnly: Bool
    let forceP2p: Bool
    let onComplete: ((Int32, String) -> Void)?
    private let finishLock = NSLock()
    private var hasFinished = false
    var connectState = BleSenderConnectState()

    private func reportSenderConnecting(_ phase: String) {
        writeProgressJson(
            active: true,
            direction: "Sending",
            fileName: displayLabel,
            fileCount: itemCount,
            doneBytes: 0,
            totalBytes: max(Int64(1), totalRawBytes),
            speedBps: 0,
            etaSeconds: 0,
            percent: 0,
            phase: phase,
            peerName: peerLabel,
            isConnecting: true
        )
    }

    private func finishSession(exitCode: Int32, message: String) {
        finishLock.lock()
        if hasFinished {
            finishLock.unlock()
            return
        }
        hasFinished = true
        finishLock.unlock()

        if !message.isEmpty {
            print(message)
            fflush(stdout)
        }
        let target = targetPeripheral
        targetPeripheral = nil
        let ch = activeChannel
        activeChannel = nil
        senderQueue.async { [weak self] in
            if let cm = self?.cm, cm.state == .poweredOn {
                cm.stopScan()
                if let target = target {
                    cm.cancelPeripheralConnection(target)
                }
            }
            ch?.inputStream?.close()
            ch?.outputStream?.close()
        }
        if let onComplete = onComplete {
            onComplete(exitCode, message)
        } else {
            exit(exitCode)
        }
    }

    func cancelFromWatchdog(message: String) {
        connectState.isTerminalFailure = true
        terminateActiveChildTxProcess()
        writeProgressJson(active: false)
        try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
        clearOutgoingP2pToken()
        if needsMacInternetWifiRestore() {
            restoreMacInternetWifi()
        } else {
            clearActiveP2pSession()
        }
        finishSession(exitCode: 1, message: message)
    }

    private func cleanupAndFail(message: String) {
        connectState.isTerminalFailure = true
        writeProgressJson(active: false)
        try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
        if needsMacInternetWifiRestore() {
            restoreMacInternetWifi()
        }
        finishSession(exitCode: 1, message: message)
    }

    private func beginPeripheralConnect(_ central: CBCentralManager, peripheral: CBPeripheral, phase: String) {
        targetPeripheral = peripheral
        peripheral.delegate = self
        let token = connectState.beginConnect(peerId: peripheral.identifier)
        reportSenderConnecting(phase)
        central.connect(peripheral, options: nil)
        senderQueue.asyncAfter(deadline: .now() + 8.0) { [weak self] in
            guard let self = self else { return }
            let action = self.connectState.onConnectTimeout(
                peerId: peripheral.identifier,
                token: token,
                isConnected: peripheral.state == .connected,
                cancelled: isTransferCancelled()
            )
            switch action {
            case .ignoreStaleCallback:
                return
            case .cancelTransfer:
                self.targetPeripheral = nil
                central.cancelPeripheralConnection(peripheral)
                clearCancelFlag()
                self.cleanupAndFail(message: "[BLE-Send] Cancellation requested; transfer status unknown")
                return
            case .restartDiscovery:
                print("[BLE-Send] Connection attempt to \(peripheral.identifier) timed out; restarting discovery...")
                fflush(stdout)
                self.targetPeripheral = nil
                central.cancelPeripheralConnection(peripheral)
                self.restartDiscoveryAfterFailure(central)
            case .fail(let msg):
                self.targetPeripheral = nil
                central.cancelPeripheralConnection(peripheral)
                self.cleanupAndFail(message: msg)
                return
            }
        }
    }

    private func restartDiscoveryAfterFailure(_ central: CBCentralManager) {
        guard !connectState.transferStarted && !connectState.isTerminalFailure else { return }
        targetPeripheral = nil
        connectState.prepareRestartDiscovery()
        guard central.state == .poweredOn else {
            cleanupAndFail(message: "[BLE-Send] Bluetooth LE became unavailable during transfer")
            return
        }
        reportSenderConnecting("Re-scanning for nearby device via Bluetooth LE…")
        central.stopScan()
        central.scanForPeripherals(
            withServices: nil,
            options: [CBCentralManagerScanOptionAllowDuplicatesKey: true]
        )
    }

    init(files: [URL], urls: [String] = [], preferredPeerId: String? = nil, requestedProtocol: String? = nil, onComplete: ((Int32, String) -> Void)? = nil) throws {
        clearCancelFlag()
        writeTxInProgressLock()
        self.files = files
        self.urls = urls
        self.onComplete = onComplete
        let rawProto = (requestedProtocol ?? ProcessInfo.processInfo.environment["GLIDEDROP_PROTOCOL"] ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        self.forceBleOnly = (rawProto == "ble")
        self.forceP2p = (rawProto == "p2p")
        let settings = loadMacSettings()
        let effectivePreferred = preferredPeerId ?? (settings.autoRelayToPinned ? settings.pinnedPeerId : nil)
        let rawPreferred = (effectivePreferred ?? ProcessInfo.processInfo.environment["GLIDEDROP_TARGET_PEER_ID"] ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        self.preferredPeerId = rawPreferred.isEmpty ? nil : rawPreferred
        var rawBytesSum: Int64 = 0
        var totalFilesCount = 0
        var anyDir = false
        for u in files {
            let st = computePathPayloadStats(u)
            rawBytesSum += st.bytes
            totalFilesCount += st.fileCount
            if st.isDir { anyDir = true }
        }
        self.totalRawBytes = rawBytesSum
        self.hasDirectory = anyDir
        self.itemCount = max(1, totalFilesCount + urls.count)
        let firstLabel = files.first.map { anyDir && computePathPayloadStats($0).isDir ? "\($0.lastPathComponent)/" : $0.lastPathComponent } ?? (urls.first ?? "Transfer")
        self.displayLabel = files.count + urls.count > 1
            ? "\(firstLabel) + \(files.count + urls.count - 1) more"
            : (anyDir ? "\(firstLabel) (\(totalFilesCount) files)" : firstLabel)
        let activePeers = loadActivePeersFromDisk(maxAge: 30.0)
        let chosenActive = self.preferredPeerId.flatMap { targetId in
            activePeers.first(where: {
                $0.id.caseInsensitiveCompare(targetId) == .orderedSame ||
                $0.blePeerId?.caseInsensitiveCompare(targetId) == .orderedSame ||
                $0.desktopPeerId?.caseInsensitiveCompare(targetId) == .orderedSame ||
                $0.usbPeerId?.caseInsensitiveCompare(targetId) == .orderedSame
            })
        } ?? activePeers.first
        self.preferredPeerUuid = (chosenActive?.blePeerId ?? rawPreferred).isEmpty
            ? nil
            : UUID(uuidString: chosenActive?.blePeerId ?? rawPreferred)
        self.peerLabel = chosenActive?.name ?? "Nearby Device"
        if !self.forceBleOnly && (self.forceP2p || self.totalRawBytes >= 65_536 || self.itemCount > 256) && !files.isEmpty {
            self.preparedBlePayload = nil
        } else {
            self.preparedBlePayload = try prepareBleFallbackPayload(
                files: files,
                urls: urls,
                totalRawBytes: self.totalRawBytes,
                senderName: settings.deviceName
            )
        }
        super.init()
        reportSenderConnecting("Scanning for nearby device via Bluetooth LE…")
        cm = CBCentralManager(delegate: self, queue: senderQueue)
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            let knownPeers = loadActivePeersFromDisk(maxAge: 30.0)
            let chosenPeer = preferredPeerId.flatMap { targetId in
                knownPeers.first(where: {
                    $0.id.caseInsensitiveCompare(targetId) == .orderedSame ||
                    $0.blePeerId?.caseInsensitiveCompare(targetId) == .orderedSame ||
                    $0.desktopPeerId?.caseInsensitiveCompare(targetId) == .orderedSame ||
                    $0.usbPeerId?.caseInsensitiveCompare(targetId) == .orderedSame
                })
            } ?? (preferredPeerId == nil ? knownPeers.first : nil)
            if let first = chosenPeer {
                peerLabel = first.name
                if first.psm > 0 {
                    connectState.targetPsm = CBL2CAPPSM(first.psm)
                }
                if let uuid = UUID(uuidString: first.blePeerId ?? first.address) {
                    let retrieved = central.retrievePeripherals(withIdentifiers: [uuid])
                    if let p = retrieved.first {
                        print("[BLE-Send] Connecting directly to active peer \(first.name) (\(uuid), PSM \(connectState.targetPsm))...")
                        fflush(stdout)
                        beginPeripheralConnect(central, peripheral: p, phase: "Connecting to \(first.name) via Bluetooth LE…")
                    }
                }
            }
            print("[BLE-Send] Scanning for nearby peer over Bluetooth LE...")
            fflush(stdout)
            central.scanForPeripherals(
                withServices: nil,
                options: [CBCentralManagerScanOptionAllowDuplicatesKey: true]
            )
        case .unauthorized:
            cleanupAndFail(message: "[BLE-Send] Bluetooth permission denied — open GlideDrop from /Applications and allow Bluetooth in System Settings > Privacy & Security")
        case .poweredOff, .unsupported:
            cleanupAndFail(message: "[BLE-Send] Bluetooth is unavailable (state=\(central.state.rawValue))")
        default:
            break
        }
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        guard !connectState.transferStarted && !connectState.isTerminalFailure else { return }
        if let targetUuid = preferredPeerUuid, peripheral.identifier != targetUuid {
            return
        }
        let uuids = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID]) ?? []
        let svcData = (advertisementData[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data]) ?? [:]
        guard uuids.contains(P2P_SERVICE_UUID) || svcData[P2P_DATA_UUID] != nil else { return }

        guard let d = svcData[P2P_DATA_UUID], d.count >= 2 else { return }
        let psm = UInt16(d[d.startIndex]) | (UInt16(d[d.startIndex + 1]) << 8)
        guard psm > 0 else { return }
        if d.count > 2 {
            let nameSlice = d.subdata(in: (d.startIndex + 2)..<d.endIndex)
            if let decoded = String(data: nameSlice, encoding: .utf8)?
                .trimmingCharacters(in: .whitespacesAndNewlines),
               !decoded.isEmpty,
               peerLabel == "Nearby Device" {
                peerLabel = decoded
            }
        }

        let switchAction = connectState.evaluateDiscoverSwitch(
            discoveredPeerId: peripheral.identifier,
            psm: psm,
            existingConnected: targetPeripheral?.state == .connected
        )
        if case .switchTo(let staleId, _) = switchAction,
           let existing = targetPeripheral,
           existing.identifier == staleId {
            print("[BLE-Send] Switching from stale peer \(existing.identifier) to live peer \(peripheral.identifier) (PSM \(psm))...")
            fflush(stdout)
            targetPeripheral = nil
            central.cancelPeripheralConnection(existing)
        }

        if targetPeripheral == nil {
            connectState.targetPsm = CBL2CAPPSM(psm)
            print("[BLE-Send] Found nearby peer (\(peripheral.identifier), RSSI \(RSSI), PSM \(connectState.targetPsm)), connecting...")
            fflush(stdout)
            central.stopScan()
            beginPeripheralConnect(central, peripheral: peripheral, phase: "Connecting to \(peerLabel) via Bluetooth LE…")
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard connectState.onDidConnect(peerId: peripheral.identifier) else { return }
        if connectState.targetPsm > 0 && !connectState.startedOpen && !connectState.gattRefreshInProgress {
            connectState.startedOpen = true
            reportSenderConnecting("Opening Bluetooth L2CAP channel…")
            print("[BLE-Send] Connected! Opening L2CAP channel PSM \(connectState.targetPsm)...")
            fflush(stdout)
            peripheral.openL2CAPChannel(connectState.targetPsm)
        } else if !connectState.gattRefreshInProgress {
            connectState.gattRefreshInProgress = true
            reportSenderConnecting("Discovering Bluetooth L2CAP service…")
            peripheral.discoverServices([P2P_SERVICE_UUID])
        }
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let action = connectState.onDidDrop(
            peerId: peripheral.identifier,
            cancelled: isTransferCancelled(),
            failureMessage: "[BLE-Send] Failed to connect to nearby device over Bluetooth LE"
        )
        switch action {
        case .ignoreStaleCallback:
            return
        case .cancelTransfer:
            targetPeripheral = nil
            clearCancelFlag()
            cleanupAndFail(message: "[BLE-Send] Cancellation requested; transfer status unknown")
            return
        case .restartDiscovery:
            print("[BLE-Send] Failed to connect to \(peripheral.identifier): \(String(describing: error))")
            fflush(stdout)
            targetPeripheral = nil
            restartDiscoveryAfterFailure(central)
        case .fail(let msg):
            targetPeripheral = nil
            cleanupAndFail(message: msg)
            return
        }
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let action = connectState.onDidDrop(
            peerId: peripheral.identifier,
            cancelled: isTransferCancelled(),
            failureMessage: "[BLE-Send] Bluetooth LE connection dropped before transfer started"
        )
        switch action {
        case .ignoreStaleCallback:
            return
        case .cancelTransfer:
            targetPeripheral = nil
            clearCancelFlag()
            cleanupAndFail(message: "[BLE-Send] Cancellation requested; transfer status unknown")
            return
        case .restartDiscovery:
            print("[BLE-Send] Disconnected from \(peripheral.identifier) before L2CAP opened: \(String(describing: error))")
            fflush(stdout)
            targetPeripheral = nil
            restartDiscoveryAfterFailure(central)
        case .fail(let msg):
            targetPeripheral = nil
            cleanupAndFail(message: msg)
            return
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        let affectsP2p = invalidatedServices.isEmpty || invalidatedServices.contains(where: { $0.uuid == P2P_SERVICE_UUID })
        guard connectState.onDidModifyServices(peerId: peripheral.identifier, affectsP2p: affectsP2p) else { return }
        print("[BLE-Send] Remote GATT services modified; re-discovering P2P PSM...")
        fflush(stdout)
        peripheral.discoverServices([P2P_SERVICE_UUID])
    }

    private func handleGattDiscoveryFailure(_ peripheral: CBPeripheral, logLine: String, terminalMsg: String) {
        print(logLine)
        fflush(stdout)
        let action = connectState.onDidDrop(
            peerId: peripheral.identifier,
            cancelled: isTransferCancelled(),
            failureMessage: terminalMsg
        )
        switch action {
        case .ignoreStaleCallback:
            return
        case .cancelTransfer:
            targetPeripheral = nil
            cm.cancelPeripheralConnection(peripheral)
            clearCancelFlag()
            cleanupAndFail(message: "[BLE-Send] Cancellation requested; transfer status unknown")
            return
        case .restartDiscovery:
            targetPeripheral = nil
            cm.cancelPeripheralConnection(peripheral)
            restartDiscoveryAfterFailure(cm)
        case .fail(let msg):
            targetPeripheral = nil
            cm.cancelPeripheralConnection(peripheral)
            cleanupAndFail(message: msg)
            return
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard connectState.isActivePeer(peripheral.identifier) else { return }
        guard error == nil, let svcs = peripheral.services, let p2pSvc = svcs.first(where: { $0.uuid == P2P_SERVICE_UUID }) else {
            handleGattDiscoveryFailure(
                peripheral,
                logLine: "[BLE-Send] Service discovery failed: \(String(describing: error))",
                terminalMsg: "[BLE-Send] Peer does not expose GlideDrop GATT service"
            )
            return
        }
        peripheral.discoverCharacteristics([P2P_PSM_CHAR_UUID], for: p2pSvc)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard connectState.isActivePeer(peripheral.identifier) else { return }
        guard error == nil, let chars = service.characteristics, let psmChar = chars.first(where: { $0.uuid == P2P_PSM_CHAR_UUID }) else {
            handleGattDiscoveryFailure(
                peripheral,
                logLine: "[BLE-Send] Characteristic discovery failed: \(String(describing: error))",
                terminalMsg: "[BLE-Send] Peer GATT PSM characteristic unavailable"
            )
            return
        }
        peripheral.readValue(for: psmChar)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard connectState.isActivePeer(peripheral.identifier) else { return }
        guard error == nil, let d = characteristic.value, d.count >= 2 else {
            if !connectState.startedOpen {
                handleGattDiscoveryFailure(
                    peripheral,
                    logLine: "[BLE-Send] Failed to read GATT PSM value: \(String(describing: error))",
                    terminalMsg: "[BLE-Send] Failed to read Bluetooth L2CAP PSM from peer"
                )
            }
            return
        }
        if !connectState.startedOpen {
            let psm = UInt16(d[d.startIndex]) | (UInt16(d[d.startIndex + 1]) << 8)
            if psm > 0 {
                connectState.gattRefreshInProgress = false
                connectState.needsGattRefreshOnOpenFail = false
                connectState.startedOpen = true
                connectState.targetPsm = CBL2CAPPSM(psm)
                reportSenderConnecting("Opening Bluetooth L2CAP channel…")
                print("[BLE-Send] Read GATT PSM \(connectState.targetPsm), opening L2CAP channel...")
                fflush(stdout)
                peripheral.openL2CAPChannel(connectState.targetPsm)
            } else {
                handleGattDiscoveryFailure(
                    peripheral,
                    logLine: "[BLE-Send] Peer returned invalid L2CAP PSM (0)",
                    terminalMsg: "[BLE-Send] Peer returned invalid L2CAP PSM (0)"
                )
            }
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didOpen channel: CBL2CAPChannel?, error: Error?) {
        guard connectState.isActivePeer(peripheral.identifier) else { return }
        guard let ch = channel, error == nil else {
            print("[BLE-Send] L2CAP open failed on PSM \(connectState.targetPsm): \(String(describing: error))")
            fflush(stdout)
            let action = connectState.onDidOpenFailure(
                peerId: peripheral.identifier,
                isConnected: peripheral.state == .connected,
                cancelled: isTransferCancelled(),
                errorDesc: error?.localizedDescription ?? "Unknown error"
            )
            switch action {
            case .ignoreStaleCallback:
                return
            case .refreshGatt:
                reportSenderConnecting("Refreshing Bluetooth L2CAP PSM…")
                print("[BLE-Send] Re-discovering GATT services for fresh PSM...")
                fflush(stdout)
                peripheral.discoverServices([P2P_SERVICE_UUID])
                return
            case .restartDiscovery:
                targetPeripheral = nil
                cm.cancelPeripheralConnection(peripheral)
                restartDiscoveryAfterFailure(cm)
                return
            case .fail(let msg):
                if isTransferCancelled() { clearCancelFlag() }
                targetPeripheral = nil
                cm.cancelPeripheralConnection(peripheral)
                cleanupAndFail(message: msg)
                return
            }
        }
        connectState.transferStarted = true
        activeChannel = ch
        cm.stopScan()

        DispatchQueue.global(qos: .userInitiated).async {
            guard let inp = ch.inputStream, let out = ch.outputStream else {
                self.cleanupAndFail(message: "[BLE-Send] Failed to acquire L2CAP channel streams")
                return
            }
            inp.open()
            out.open()

            func failL2capSession(message: String, clearCancel: Bool = false, exitCode: Int32 = 1) {
                self.senderQueue.async {
                    self.connectState.isTerminalFailure = true
                    self.cm?.cancelPeripheralConnection(peripheral)
                }
                if clearCancel { clearCancelFlag() }
                writeProgressJson(active: false)
                inp.close()
                out.close()
                try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
                clearOutgoingP2pToken()
                if needsMacInternetWifiRestore() {
                    restoreMacInternetWifi()
                } else {
                    clearActiveP2pSession()
                }
                self.finishSession(exitCode: exitCode, message: message)
            }

            var p2pTxExitCode: Int32? = nil
            // 5GHz Wi-Fi Direct P2P Negotiation for large payloads, multi-file folders, or explicit p2p mode
            if !self.forceBleOnly && (self.forceP2p || self.totalRawBytes >= 65_536 || self.itemCount > 256) && !self.files.isEmpty {
                self.reportSenderConnecting("Negotiating secure 5 GHz Wi-Fi Direct…")
                print("[BLE-Send] Negotiating 5GHz Wi-Fi Direct P2P over BLE L2CAP (ECDH P-256)...")
                fflush(stdout)

                let macSha256Pin = computeLocalMacSha256Pin()
                guard isValidSha256Fingerprint(macSha256Pin) else {
                    failL2capSession(message: "[BLE-Send] Local TLS certificate fingerprint unavailable — refusing unpinned P2P handshake")
                    return
                }

                let macPriv = P256.KeyAgreement.PrivateKey()
                let macPubB64 = macPriv.publicKey.derRepresentation.base64EncodedString()
                var p2pCreds: (ssid: String, pass: String, host: String, port: String, peerPin: String, proxyPort: Int, sessionToken: String)? = nil
                var w2p2TimedOut = false
                var w2p2ReplyLine: String? = nil
                var w2p2VerificationCode: String? = nil
                let w2p2SessionId = randomW2p2SessionId()
                let w2p2SessionIdHex = w2p2HexString(w2p2SessionId)
                var w2p2Request = "W2P2\t\(W2P2_PROTOCOL_VERSION)\t\(macPubB64)\t\(macSha256Pin)\t\(w2p2SessionIdHex)"
                if let idProof = signW2p2IdentityProof(version: W2P2_PROTOCOL_VERSION, pubB64: macPubB64, tlsFp: macSha256Pin, sessionIdHex: w2p2SessionIdHex) {
                    w2p2Request += "\t\(idProof.certDerB64)\t\(idProof.sigB64)"
                }
                w2p2Request += "\n"

                // Strict v3 ECDH P-256 negotiation with mandatory peer TLS pinning (no unpinned WP2P downgrade)
                try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt"))
                let w2p2WriteOk = writeControlBytes(out, data: Data(w2p2Request.utf8))
                if w2p2WriteOk {
                    // Android may answer `PENDING\t<retryAfterMs>` while its group is still starting.
                    // Wait the advertised time (bounded), resend the same W2P2 request, and read again.
                    // Peers that never send PENDING behave exactly as before.
                    var pendingRetries = 0
                    while true {
                        w2p2ReplyLine = readBleStreamLine(inp, timeout: 25.0, checkCancel: true, onTimeout: {
                            w2p2TimedOut = true
                            self.senderQueue.async { self.cm?.cancelPeripheralConnection(peripheral) }
                        })
                        guard let pendingReply = w2p2ReplyLine,
                              let retryAfterMs = parseW2p2PendingRetryMs(pendingReply),
                              pendingRetries < 4, !isTransferCancelled() else { break }
                        pendingRetries += 1
                        print("[BLE-Send] Peer Wi-Fi Direct group still starting; retrying W2P2 in \(retryAfterMs) ms (\(pendingRetries)/4)")
                        fflush(stdout)
                        Thread.sleep(forTimeInterval: Double(retryAfterMs) / 1000.0)
                        if !writeControlBytes(out, data: Data(w2p2Request.utf8)) {
                            w2p2ReplyLine = nil
                            break
                        }
                    }
                    if let reply = w2p2ReplyLine, reply.hasPrefix("OK\t") {
                        // v3 reply: OK <phonePub> <phoneTlsFp> <encryptedCreds> <certDerB64> <sigB64>
                        let parts = reply.dropFirst(3).split(separator: "\t").map(String.init)
                        if parts.count >= 5,
                           isValidSha256Fingerprint(parts[1]),
                           verifyW2p2IdentityProof(
                               W2p2Request(
                                   version: W2P2_PROTOCOL_VERSION,
                                   pubB64: parts[0],
                                   tlsFingerprint: parts[1],
                                   sessionId: w2p2SessionId,
                                   certDerB64: parts[3],
                                   identitySigB64: parts[4]
                               ),
                               expectedDomain: "GlideDrop-W2P2-ReplyProof"
                           ),
                           let androidPubDer = Data(base64Encoded: parts[0]),
                           let androidPub = try? P256.KeyAgreement.PublicKey(derRepresentation: androidPubDer),
                           let sharedSecret = try? macPriv.sharedSecretFromKeyAgreement(with: androidPub),
                           let encCreds = Data(base64Encoded: parts[2]),
                           let material = deriveW2p2SessionMaterial(
                                sharedSecret: sharedSecret,
                                sessionId: w2p2SessionId,
                                initiatorPubDer: macPriv.publicKey.derRepresentation,
                                responderPubDer: androidPubDer,
                                initiatorFingerprint: macSha256Pin,
                                responderFingerprint: parts[1]
                           ) {
                            let sessionKey = material.sessionKey
                            let sessionToken = material.token
                            w2p2VerificationCode = material.verificationCode
                            if let decData = decryptAesGcm(packet: encCreds, using: sessionKey),
                               let decStr = String(data: decData, encoding: .utf8) {
                                let credParts = decStr.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
                                // The fingerprint inside the encrypted credentials must equal the one bound into the key derivation.
                                if credParts.count >= 5 && isValidSha256Fingerprint(credParts[4]) &&
                                    normalizeSha256Fingerprint(credParts[4]) == normalizeSha256Fingerprint(parts[1]) {
                                    let rawProxy = credParts.count >= 6 ? (Int(credParts[5].trimmingCharacters(in: .whitespacesAndNewlines)) ?? 0) : 0
                                    let parsedProxyPort = (1...65535).contains(rawProxy) ? rawProxy : 0
                                    p2pCreds = (
                                        credParts[0],
                                        credParts[1],
                                        credParts[2],
                                        credParts[3],
                                        normalizeSha256Fingerprint(credParts[4]),
                                        parsedProxyPort,
                                        sessionToken
                                    )
                                }
                            }
                        }
                    }
                }

                if isTransferCancelled() {
                    failL2capSession(
                        message: "[BLE-Send] Cancellation requested; transfer status unknown",
                        clearCancel: true,
                        exitCode: 1
                    )
                    return
                }
                if !w2p2WriteOk || w2p2ReplyLine == nil {
                    let reason = w2p2TimedOut
                        ? "[BLE-Send] Timed out negotiating 5 GHz Wi-Fi Direct over Bluetooth LE. Failed stage: \(WifiDirectStage.handshake.rawValue). \(WifiDirectStage.handshake.userAction)"
                        : "[BLE-Send] Bluetooth LE connection closed during 5 GHz Wi-Fi Direct handshake. Failed stage: \(WifiDirectStage.bluetoothConnect.rawValue). \(WifiDirectStage.bluetoothConnect.userAction)"
                    failL2capSession(message: reason)
                    return
                }

                if let reply = w2p2ReplyLine, isW2p2UpdateRequiredReply(reply) {
                    failL2capSession(message: "[BLE-Send] The phone runs an incompatible GlideDrop version (secure handshake v\(W2P2_PROTOCOL_VERSION) required). Update GlideDrop on the phone and try again.")
                    return
                }
                guard let creds = p2pCreds else {
                    failL2capSession(message: "[BLE-Send] Peer rejected secure W2P2 ECDH/TLS pinning handshake — refusing unpinned downgrade. If the phone runs an older GlideDrop build, update it to the matching version.")
                    return
                }
                if let code = w2p2VerificationCode {
                    print("[BLE-Send] Verification code \(code) — it must match the code shown on the phone")
                    fflush(stdout)
                    self.reportSenderConnecting("Verification code \(code) (matches phone)…")
                }

                let ssid = creds.ssid, pass = creds.pass, host = creds.host, port = creds.port, peerPin = creds.peerPin
                let proxyPort = creds.proxyPort
                let sessionToken = creds.sessionToken
                guard isValidP2pGatewayIp(host),
                      let targetHttpsPort = Int(port.trimmingCharacters(in: .whitespacesAndNewlines)),
                      (1...65535).contains(targetHttpsPort) else {
                    failL2capSession(message: "[BLE-Send] Peer supplied invalid Wi-Fi Direct endpoint \(host):\(port)")
                    return
                }
                guard ssid.hasPrefix("DIRECT-"), ssid.utf8.count <= 32, !pass.isEmpty else {
                    failL2capSession(message: "[BLE-Send] Peer supplied invalid Wi-Fi Direct credentials")
                    return
                }
                clearActiveP2pSession()
                clearOutgoingP2pToken()
                let warpCleared = pauseCloudflareWarpIfNeeded()
                if !warpCleared {
                    print("[BLE-Send] WARP switch locked — refusing LAN transport; using encrypted BLE if permitted")
                    fflush(stdout)
                } else {
                    let codeSuffix = w2p2VerificationCode.map { " • Code \($0)" } ?? ""
                    saveCurrentWifiSsid()
                    self.reportSenderConnecting("Joining 5 GHz Wi-Fi Direct (\(ssid))\(codeSuffix)…")
                    print("[BLE-Send] Joining 5GHz P2P group \(redactSsidForLog(ssid)) (\(host):\(targetHttpsPort))...")
                    fflush(stdout)

                    let wifiIface = getWifiInterfaceName()
                    var lastSendWarpCheck = Date()
                    let joinedP2p = associateWifiDirectWithRetry(
                        iface: wifiIface,
                        ssid: ssid,
                        pass: pass,
                        matchingGateway: host,
                        timeout: 38.0,
                        logPrefix: "[BLE-Send]",
                        lastWarpCheck: &lastSendWarpCheck
                    ) {
                        self.reportSenderConnecting("Joining 5 GHz Wi-Fi Direct (\(ssid))\(codeSuffix)…")
                    }

                    if isTransferCancelled() {
                        failL2capSession(
                            message: "[BLE-Send] Cancellation requested; transfer status unknown",
                            clearCancel: true,
                            exitCode: 1
                        )
                        return
                    }

                    if let joinedP2p = joinedP2p {
                        let actualCidr = joinedP2p.cidr
                        let localP2pIp = joinedP2p.ip
                        print("[BLE-Send] Obtained 5GHz P2P IP \(localP2pIp) on \(wifiIface) (cidr=\(actualCidr))")
                        fflush(stdout)
                        // Ensure WARP Always-On didn't re-attach and wait briefly for P2P route/ARP settle before spawning HTTPS client
                        let probeDeadline = Date().addingTimeInterval(4.0)
                        var p2pReachable = false
                        while Date() < probeDeadline {
                            if isTransferCancelled() { break }
                            keepCloudflareWarpPausedPeriodically(lastChecked: &lastSendWarpCheck)
                            if isTcpPortReachable(host: host, port: targetHttpsPort, timeoutMs: 400) {
                                p2pReachable = true
                                break
                            }
                            Thread.sleep(forTimeInterval: 0.2)
                        }
                        if !p2pReachable {
                            print("[BLE-Send] Warning: \(host):\(targetHttpsPort) not yet reachable from Swift probe after 4s; attempting glidedrop.sh connect")
                            fflush(stdout)
                        }
                        guard wifiSsidConsistent(on: joinedP2p.interfaceName, expected: joinedP2p.ssid),
                              writeActiveP2pSession(ssid: joinedP2p.ssid, interfaceName: joinedP2p.interfaceName,
                                  gatewayIp: host, cidr: actualCidr, httpsPort: targetHttpsPort, proxyPort: proxyPort),
                              writeAtomicPrivateFile(data: Data(peerPin.utf8), to: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt")) else {
                            failL2capSession(message: "[BLE-Send] Could not publish OS-confirmed pinned P2P session")
                            return
                        }
                        writeOutgoingP2pToken(sessionToken, host: host, port: targetHttpsPort)
                        writeTxInProgressLock()
                        self.reportSenderConnecting("Connecting over 5 GHz Wi-Fi Direct (\(host))\(codeSuffix)…")
                        if proxyPort > 0 {
                            enableMacInternetProxy(host: host, port: proxyPort, cidr: actualCidr)
                        }
                        let peerArg = host.contains(":") ? "[\(host)]:\(targetHttpsPort)" : "\(host):\(targetHttpsPort)"
                        func runP2pTxAttempt() -> Int32 {
                            let txProc = Process()
                            let directBin = resolveTransportBinaryPath()
                            txProc.executableURL = URL(fileURLWithPath: directBin ?? SCRIPT_PATH)
                            txProc.environment = ProcessInfo.processInfo.environment
                            txProc.environment?["SKIP_BLE_RESTART"] = "1"
                            txProc.environment?["GLIDEDROP_STATE_DIR"] = STATE_DIR.path
                            txProc.environment?.removeValue(forKey: "GLIDEDROP_P2P_TOKEN")
                            // Peer pin: one-time 0600 file, never argv.
                            // Bearer token: already in the 0600 p2p_outgoing_token.json state file.
                            guard writeAtomicPrivateFile(data: Data(peerPin.utf8),
                                                         to: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt")) else {
                                return 45
                            }
                            txProc.arguments = ["send", "--peer", peerArg, "--"] + self.files.map { $0.path } + self.urls
                            return runP2pTxProcess(txProc) {
                                keepCloudflareWarpPausedPeriodically(lastChecked: &lastSendWarpCheck)
                            }
                        }
                        let attemptStart = Date()
                        var txStatus = runP2pTxAttempt()
                        // Retry once on transient initial connect drop if WARP Always-On flickered and payload shouldn't drop to BLE
                        if shouldRetryP2pTx(fileCount: self.itemCount, totalRawBytes: self.totalRawBytes,
                                            txExitCode: txStatus, elapsed: Date().timeIntervalSince(attemptStart),
                                            cancelled: isTransferCancelled()) {
                            print("[BLE-Send] Retrying 5 GHz Wi-Fi Direct HTTPS connect once after transient drop (status=\(txStatus))...")
                            fflush(stdout)
                            _ = pauseCloudflareWarpIfNeeded()
                            Thread.sleep(forTimeInterval: 0.5)
                            txStatus = runP2pTxAttempt()
                        }
                        p2pTxExitCode = txStatus
                        if txStatus == 44 {
                            writeProgressJson(active: false)
                            restoreMacInternetWifi(ssid: ssid)
                            failL2capSession(
                                message: "[BLE-Send] Transfer stopped; delivery status unknown",
                                clearCancel: true,
                                exitCode: 1
                            )
                            return
                        }
                        if txStatus == P2P_TX_STOPPED_LOCALLY {
                            writeProgressJson(active: false)
                            restoreMacInternetWifi(ssid: ssid)
                            failL2capSession(
                                message: "[BLE-Send] Cancellation requested; transfer status unknown",
                                clearCancel: true,
                                exitCode: 1
                            )
                            return
                        }
                        restoreMacInternetWifi(ssid: ssid)

                        if txStatus == 0 {
                            writeProgressJson(active: false)
                            inp.close()
                            out.close()
                            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
                            self.finishSession(exitCode: 0, message: "[BLE-Send] Delivered via 5GHz Wi-Fi Direct P2P!")
                            return
                        }
                        if txStatus == 43 {
                            failL2capSession(message: "[BLE-Send] Transfer declined by receiver", exitCode: 43)
                            return
                        }
                        if txStatus == 45 {
                            failL2capSession(message: "[BLE-Send] HTTPS sender launch/configuration failed — refusing BLE downgrade", exitCode: 45)
                            return
                        }
                        if txStatus == 46 {
                            failL2capSession(message: "[BLE-Send] Peer TLS certificate fingerprint pinning mismatch — aborting transfer. Failed stage: \(WifiDirectStage.tlsPin.rawValue). \(WifiDirectStage.tlsPin.userAction)", exitCode: 46)
                            return
                        }
                        if txStatus == 47 {
                            failL2capSession(message: "[BLE-Send] HTTPS protocol/upload error — refusing retry or BLE downgrade", exitCode: 47)
                            return
                        }
                    } else {
                        print("[BLE-Send] Failed to verify 5GHz P2P association on \(wifiIface) for \(redactSsidForLog(ssid))")
                        fflush(stdout)
                        logWifiDirectStageFailure(wifiJoinFailureStage(), logPrefix: "[BLE-Send]")
                        restoreMacInternetWifi(ssid: ssid)
                    }
                }
            }

            if isTransferCancelled() {
                failL2capSession(
                    message: "[BLE-Send] Cancellation requested; transfer status unknown",
                    clearCancel: true,
                    exitCode: 1
                )
                return
            }
            clearOutgoingP2pToken()
            clearActiveP2pSession()
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt"))
            if self.forceP2p || !shouldAllowBleAutoFallback(fileCount: self.itemCount, totalRawBytes: self.totalRawBytes, txExitCode: p2pTxExitCode) {
                failL2capSession(
                    message: "[BLE-Send] 5 GHz Wi-Fi Direct failed for \(formatByteSize(self.totalRawBytes)) transfer — refusing slow Bluetooth LE fallback. Ensure Wi-Fi is enabled and pause Cloudflare WARP if active."
                )
                return
            }

            let preparedPayload: (metaData: Data, gzData: Data)
            if let existingPrep = self.preparedBlePayload {
                preparedPayload = existingPrep
            } else {
                if !self.files.isEmpty && self.totalRawBytes > BLE_RAW_PRECHECK_MAX_BYTES {
                    failL2capSession(
                        message: "[BLE-Send] 5 GHz Wi-Fi Direct failed and payload (\(formatByteSize(self.totalRawBytes))) exceeds the 30 MB Bluetooth LE fallback limit."
                    )
                    return
                }

                self.reportSenderConnecting("Preparing fallback Bluetooth LE archive…")
                do {
                    preparedPayload = try prepareBleFallbackPayload(
                        files: self.files,
                        urls: self.urls,
                        totalRawBytes: self.totalRawBytes,
                        senderName: loadMacSettings().deviceName
                    )
                } catch let capErr as BleFallbackCapError {
                    failL2capSession(message: "[BLE-Send] \(capErr.localizedDescription)")
                    return
                } catch {
                    failL2capSession(message: "[BLE-Send] Failed to prepare fallback Bluetooth LE archive: \(error.localizedDescription)")
                    return
                }
            }

            // Ephemeral ECDH P-256 key agreement for BLE ADRE frame (no static key)
            let bleMacPriv = P256.KeyAgreement.PrivateKey()
            let bleMacPubB64 = bleMacPriv.publicKey.derRepresentation.base64EncodedString()
            let blePubBytes = Data(bleMacPubB64.utf8)
            var blekFrame = Data("BLEK".utf8)
            var blekMetaLen = UInt32(blePubBytes.count).bigEndian
            var blekArchLen = UInt32(0).bigEndian
            blekFrame.append(Data(bytes: &blekMetaLen, count: 4))
            blekFrame.append(Data(bytes: &blekArchLen, count: 4))
            blekFrame.append(blePubBytes)
            if !writeAll(out, data: blekFrame) {
                failL2capSession(message: "[BLE-Send] Failed to send ephemeral BLEK key exchange frame")
                return
            }
            var blekTimedOut = false
            let blekReplyLine = readBleStreamLine(inp, maxLen: 1024, timeout: 15.0, checkCancel: true, onTimeout: {
                blekTimedOut = true
                self.senderQueue.async { self.cm?.cancelPeripheralConnection(peripheral) }
            })
            if isTransferCancelled() {
                failL2capSession(
                    message: "[BLE-Send] Cancellation requested; transfer status unknown",
                    clearCancel: true,
                    exitCode: 1
                )
                return
            }
            guard let bleReply = blekReplyLine, bleReply.hasPrefix("OK\t") else {
                let reason = blekTimedOut
                    ? "[BLE-Send] Timed out waiting for BLE ECDH key agreement"
                    : "[BLE-Send] Peer rejected BLE ECDH key agreement"
                failL2capSession(message: reason)
                return
            }
            let peerBlePubB64 = String(bleReply.dropFirst(3)).trimmingCharacters(in: .whitespacesAndNewlines)
            guard let peerBlePubDer = Data(base64Encoded: peerBlePubB64),
                  let peerBlePub = try? P256.KeyAgreement.PublicKey(derRepresentation: peerBlePubDer),
                  let bleSharedSecret = try? bleMacPriv.sharedSecretFromKeyAgreement(with: peerBlePub) else {
                failL2capSession(message: "[BLE-Send] Invalid peer ECDH public key during BLE key agreement")
                return
            }
            let ephemeralBleKey = deriveBleFrameKey(sharedSecret: bleSharedSecret)

            let payloadFrame: Data
            do {
                payloadFrame = try buildEncryptedBleFallbackFrame(
                    metaData: preparedPayload.metaData,
                    gzData: preparedPayload.gzData,
                    totalRawBytes: self.totalRawBytes,
                    sessionKey: ephemeralBleKey
                )
            } catch let capErr as BleFallbackCapError {
                failL2capSession(message: "[BLE-Send] \(capErr.localizedDescription)")
                return
            } catch {
                failL2capSession(message: "[BLE-Send] Failed to encrypt fallback Bluetooth LE archive: \(error.localizedDescription)")
                return
            }

            writeTxInProgressLock()
            let label = self.files.first?.lastPathComponent ?? (self.urls.first ?? "BLE Transfer")
            print("[BLE-Send] Streaming \(payloadFrame.count) bytes over Direct Bluetooth LE L2CAP...")
            fflush(stdout)
            let ok = writeAll(
                out,
                data: payloadFrame,
                trackProgress: true,
                fileLabel: label,
                fileCount: self.itemCount,
                peerName: self.peerLabel,
                clearProgressOnSuccess: false
            )
            var ackData: Data? = nil
            var ackStr = ""
            var ackTimedOut = false
            if ok {
                let emitWaitingAckProgress = {
                    writeProgressJson(
                        active: true,
                        direction: "Sending",
                        fileName: label,
                        fileCount: self.itemCount,
                        doneBytes: Int64(payloadFrame.count),
                        totalBytes: Int64(payloadFrame.count),
                        speedBps: 0,
                        etaSeconds: 0,
                        percent: 99,
                        phase: "Waiting for receiver confirmation…",
                        peerName: self.peerLabel,
                        isConnecting: false
                    )
                }
                emitWaitingAckProgress()
                ackData = readExact(
                    inp,
                    count: 2,
                    timeout: 60.0,
                    checkCancel: true,
                    onWaitTick: emitWaitingAckProgress,
                    onTimeout: {
                        ackTimedOut = true
                        self.senderQueue.async {
                            self.cm?.cancelPeripheralConnection(peripheral)
                        }
                    }
                )
                ackStr = ackData.flatMap { String(data: $0, encoding: .ascii) } ?? ""
            }
            writeProgressJson(active: false)
            inp.close()
            out.close()
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            if ok && ackStr == "OK" {
                let resolvedPeer = loadActivePeersFromDisk(maxAge: 30.0).first?.name ?? self.peerLabel
                for f in self.files {
                    let st = computePathPayloadStats(f)
                    appendReceivedLog(kind: st.isDir ? "FOLDER" : "FILE", value: f.path, sizeBytes: st.bytes, direction: "sent", peerName: resolvedPeer)
                }
                for u in self.urls {
                    appendReceivedLog(kind: "URL", value: u, sizeBytes: Int64(u.utf8.count), direction: "sent", peerName: resolvedPeer)
                }
                playGlassSound(waitUntilFinished: true)
                self.finishSession(exitCode: 0, message: "[BLE-Send] Delivered to \(resolvedPeer) via Direct Bluetooth LE L2CAP!")
            } else if ok && ackStr == "NO" {
                if needsMacInternetWifiRestore() { restoreMacInternetWifi() }
                self.finishSession(exitCode: 43, message: "[BLE-Send] Transfer declined by receiver")
            } else if isTransferCancelled() {
                clearCancelFlag()
                if needsMacInternetWifiRestore() { restoreMacInternetWifi() }
                self.finishSession(exitCode: 1, message: "[BLE-Send] Cancellation requested; transfer status unknown")
            } else if ok && ackData == nil {
                if needsMacInternetWifiRestore() { restoreMacInternetWifi() }
                let msg = ackTimedOut
                    ? "[BLE-Send] Timed out waiting for receiver confirmation"
                    : "[BLE-Send] Receiver disconnected before confirming transfer"
                self.finishSession(exitCode: 1, message: msg)
            } else {
                if needsMacInternetWifiRestore() { restoreMacInternetWifi() }
                self.finishSession(exitCode: 1, message: "[BLE-Send] Transfer incomplete (ok=\(ok), ack=\(String(describing: ackData)))")
            }
        }
    }
}

// ============================================================================
// macOS Native SwiftUI State & QuickShare 4-Tab Day/Dark UI
// ============================================================================

func middleTruncateMacName(_ raw: String, maxChars: Int = 36) -> String {
    if raw.count <= maxChars { return raw }
    let ns = raw as NSString
    let ext = ns.pathExtension
    if !ext.isEmpty && ext.count <= 8 {
        let suffix = ".\(ext)"
        let keep = maxChars - suffix.count - 1
        if keep >= 8 {
            let headCount = (keep + 1) / 2
            let tailCount = keep - headCount
            let base = ns.deletingPathExtension
            let head = String(base.prefix(headCount))
            let tail = String(base.suffix(max(1, tailCount)))
            return "\(head)…\(tail)\(suffix)"
        }
    }
    let headCount = (maxChars - 1) / 2
    let tailCount = maxChars - 1 - headCount
    return "\(raw.prefix(headCount))…\(raw.suffix(tailCount))"
}

func inferMacCategory(pathOrUrl: String, isUrl: Bool, isText: Bool = false) -> String {
    if isUrl { return "LINK" }
    if isText { return "TEXT" }
    let ext = URL(fileURLWithPath: pathOrUrl).pathExtension.lowercased()
    switch ext {
    case "jpg", "jpeg", "png", "webp", "heic", "gif", "svg", "bmp", "tiff":
        return "IMG"
    case "mp4", "mov", "mkv", "webm", "avi", "m4v":
        return "VID"
    case "mp3", "wav", "m4a", "flac", "aac", "ogg", "opus":
        return "AUD"
    case "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv", "rtf", "pages", "numbers", "key":
        return "DOC"
    default:
        return "FILE"
    }
}

struct MacThemePalette: Equatable {
    let isDark: Bool
    let bgSurface: Color
    let bgSubtle: Color
    let bgMuted: Color
    let border: Color
    let borderControl: Color
    let borderIncreased: Color
    let textPrimary: Color
    let textSecondary: Color
    let textMuted: Color
    let indigo: Color
    let indigoText: Color
    let indigoSubtle: Color
    let emerald: Color
    let emeraldAction: Color
    let emeraldText: Color
    let emeraldSubtle: Color
    let tealAction: Color
    let onTealAction: Color
    let tealText: Color
    let tealSubtle: Color
    let amber: Color
    let amberText: Color
    let amberSubtle: Color
    let danger: Color
    let dangerText: Color
    let dangerSubtle: Color
    let catBlue: Color
    let catPink: Color
    let catGreen: Color
    let catAmber: Color
    let catIndigo: Color
    let catTeal: Color
    let catTileGlyph: Color
    let searchMatchFg: Color
    let searchMatchBg: Color
    let glassBase: Color
    let crystalTintBase: Color
    let glassRimTop: Color
    let glassRimBottom: Color
    let modalScrim: Color
    let badgeRing: Color
    let backdropTop: Color
    let backdropMid: Color
    let backdropBottom: Color
    let nsCanvasRed: CGFloat
    let nsCanvasGreen: CGFloat
    let nsCanvasBlue: CGFloat

    static let nsQrTitle = NSColor(calibratedRed: 0.000, green: 0.424, blue: 0.878, alpha: 1.0)
    static let nsQrFooter = NSColor(calibratedRed: 0.341, green: 0.357, blue: 0.400, alpha: 1.0)

    func resolvedBorder(_ contrast: ColorSchemeContrast) -> Color {
        contrast == .increased ? borderIncreased : border
    }

    static let light = MacThemePalette(
        isDark: false,
        bgSurface: Color.white,                                       // #FFFFFF
        bgSubtle: Color(red: 0.937, green: 0.953, blue: 0.980),       // #EFF3FA
        bgMuted: Color(red: 0.882, green: 0.902, blue: 0.941),        // #E1E6F0
        border: Color(red: 0.773, green: 0.808, blue: 0.878),         // #C5CEE0
        borderControl: Color(red: 0.502, green: 0.541, blue: 0.620),  // #808A9E >=3.1:1 control border in Day
        borderIncreased: Color(red: 0.478, green: 0.518, blue: 0.600), // #7A8499 >=3:1 Increased Contrast
        textPrimary: Color(red: 0.000, green: 0.000, blue: 0.000),    // #000000
        textSecondary: Color(red: 0.271, green: 0.282, blue: 0.322),  // #454852 Opaque AA+
        textMuted: Color(red: 0.341, green: 0.357, blue: 0.400),      // #575B66 Opaque >=4.9:1 on all Light surfaces
        indigo: Color(red: 0.000, green: 0.424, blue: 0.878),         // #006CE0 Apple System Blue (AA >= 4.9:1 on white)
        indigoText: Color(red: 0.000, green: 0.369, blue: 0.796),     // #005ECB
        indigoSubtle: Color(red: 0.878, green: 0.933, blue: 1.000),   // #E0EEFF
        emerald: Color(red: 0.157, green: 0.655, blue: 0.271),        // #28A745 Apple Green (non-text indicators)
        emeraldAction: Color(red: 0.086, green: 0.475, blue: 0.204),  // #167934 (5.50:1 with white)
        emeraldText: Color(red: 0.078, green: 0.424, blue: 0.180),    // #146C2E
        emeraldSubtle: Color(red: 0.882, green: 0.976, blue: 0.910),  // #E1F9E8
        tealAction: Color(red: 0.051, green: 0.431, blue: 0.510),     // #0D6E82 (5.88:1 with white)
        onTealAction: Color.white,                                    // #FFFFFF
        tealText: Color(red: 0.043, green: 0.400, blue: 0.471),       // #0B6678 (5.79:1 on #DFF4F8)
        tealSubtle: Color(red: 0.875, green: 0.957, blue: 0.973),     // #DFF4F8
        amber: Color(red: 1.000, green: 0.584, blue: 0.000),          // #FF9500 Apple System Orange
        amberText: Color(red: 0.651, green: 0.282, blue: 0.000),      // #A64800
        amberSubtle: Color(red: 1.000, green: 0.945, blue: 0.859),    // #FFF1DB
        danger: Color(red: 1.000, green: 0.231, blue: 0.188),         // #FF3B30 Apple System Red
        dangerText: Color(red: 0.769, green: 0.000, blue: 0.075),     // #C40013
        dangerSubtle: Color(red: 1.000, green: 0.898, blue: 0.894),   // #FFE5E4
        catBlue: Color(red: 0.000, green: 0.384, blue: 0.800),        // #0062CC (5.80:1 with white)
        catPink: Color(red: 0.784, green: 0.118, blue: 0.271),        // #C81E45 (5.63:1 with white)
        catGreen: Color(red: 0.094, green: 0.498, blue: 0.196),       // #187F32 (5.07:1 with white)
        catAmber: Color(red: 0.722, green: 0.365, blue: 0.000),       // #B85D00 (4.56:1 with white)
        catIndigo: Color(red: 0.514, green: 0.220, blue: 0.722),      // #8338B8 (6.52:1 with white)
        catTeal: Color(red: 0.055, green: 0.486, blue: 0.565),        // #0E7C90 (4.88:1 with white)
        catTileGlyph: Color.white,
        searchMatchFg: Color(red: 0.000, green: 0.306, blue: 0.702),  // #004EB3 (6.04:1 on #D4E6FF)
        searchMatchBg: Color(red: 0.831, green: 0.902, blue: 1.000),  // #D4E6FF
        glassBase: Color.white,
        crystalTintBase: Color.white,
        glassRimTop: Color.white.opacity(0.92),
        glassRimBottom: Color.black.opacity(0.10),
        modalScrim: Color.black.opacity(0.32),
        badgeRing: Color.white,
        backdropTop: Color(red: 0.949, green: 0.961, blue: 0.980),    // #F2F5FA
        backdropMid: Color(red: 0.933, green: 0.949, blue: 0.976),    // #EEF2F9
        backdropBottom: Color(red: 0.922, green: 0.941, blue: 0.973), // #EBF0F8
        nsCanvasRed: 0.949,
        nsCanvasGreen: 0.957,
        nsCanvasBlue: 0.973
    )

    static let dark = MacThemePalette(
        isDark: true,
        bgSurface: Color(red: 0.110, green: 0.122, blue: 0.165),      // #1C1F2A
        bgSubtle: Color(red: 0.137, green: 0.153, blue: 0.204),       // #232734
        bgMuted: Color(red: 0.184, green: 0.204, blue: 0.271),        // #2F3445
        border: Color(red: 0.208, green: 0.227, blue: 0.282),         // #353A48
        borderControl: Color(red: 0.424, green: 0.455, blue: 0.537),  // #6C7489 >=3.1:1 control border in Dark
        borderIncreased: Color(red: 0.424, green: 0.451, blue: 0.533), // #6C7388 >=3:1 Increased Contrast
        textPrimary: Color.white,                                     // #FFFFFF
        textSecondary: Color(red: 0.682, green: 0.682, blue: 0.698),  // #AEAEB2
        textMuted: Color(red: 0.647, green: 0.659, blue: 0.710),      // #A5A8B5 >=5.2:1 on bgMuted
        indigo: Color(red: 0.000, green: 0.400, blue: 0.839),         // #0066D6 (5.42:1 with white)
        indigoText: Color(red: 0.251, green: 0.612, blue: 1.000),     // #409CFF
        indigoSubtle: Color(red: 0.055, green: 0.169, blue: 0.314),   // #0E2B50
        emerald: Color(red: 0.188, green: 0.820, blue: 0.345),        // #30D158
        emeraldAction: Color(red: 0.098, green: 0.502, blue: 0.220),  // #198038 (5.02:1 with white)
        emeraldText: Color(red: 0.188, green: 0.820, blue: 0.345),    // #30D158
        emeraldSubtle: Color(red: 0.059, green: 0.184, blue: 0.110),  // #0F2F1C
        tealAction: Color(red: 0.251, green: 0.784, blue: 0.878),     // #40C8E0 (9.50:1 with #041318)
        onTealAction: Color(red: 0.016, green: 0.075, blue: 0.094),   // #041318
        tealText: Color(red: 0.251, green: 0.784, blue: 0.878),       // #40C8E0 (7.30:1 on #0D2D36)
        tealSubtle: Color(red: 0.051, green: 0.176, blue: 0.212),     // #0D2D36
        amber: Color(red: 1.000, green: 0.624, blue: 0.039),          // #FF9F0A
        amberText: Color(red: 1.000, green: 0.624, blue: 0.039),      // #FF9F0A
        amberSubtle: Color(red: 0.200, green: 0.133, blue: 0.043),    // #33220B
        danger: Color(red: 1.000, green: 0.271, blue: 0.227),         // #FF453A
        dangerText: Color(red: 1.000, green: 0.353, blue: 0.322),     // #FF5A52
        dangerSubtle: Color(red: 0.227, green: 0.086, blue: 0.094),   // #3A1618
        catBlue: Color(red: 0.039, green: 0.518, blue: 1.000),        // #0A84FF
        catPink: Color(red: 1.000, green: 0.216, blue: 0.373),        // #FF375F
        catGreen: Color(red: 0.188, green: 0.820, blue: 0.345),       // #30D158
        catAmber: Color(red: 1.000, green: 0.624, blue: 0.039),       // #FF9F0A
        catIndigo: Color(red: 0.749, green: 0.353, blue: 0.949),      // #BF5AF2
        catTeal: Color(red: 0.251, green: 0.784, blue: 0.878),        // #40C8E0
        catTileGlyph: Color(red: 0.027, green: 0.043, blue: 0.071),   // #070B12 (>=5.4:1 on all Dark tiles)
        searchMatchFg: Color.white,
        searchMatchBg: Color(red: 0.114, green: 0.306, blue: 0.537),  // #1D4E89
        glassBase: Color(red: 0.110, green: 0.122, blue: 0.165),      // #1C1F2A
        crystalTintBase: Color(red: 0.067, green: 0.082, blue: 0.122), // #11151F Deep graphite-sapphire Crystal tint
        glassRimTop: Color.white.opacity(0.28),
        glassRimBottom: Color.white.opacity(0.06),
        modalScrim: Color.black.opacity(0.62),
        badgeRing: Color(red: 0.110, green: 0.122, blue: 0.165),      // #1C1F2A
        backdropTop: Color(red: 0.043, green: 0.055, blue: 0.086),    // #0B0E16
        backdropMid: Color(red: 0.071, green: 0.078, blue: 0.106),    // #12141B
        backdropBottom: Color(red: 0.071, green: 0.086, blue: 0.133), // #121622
        nsCanvasRed: 0.071,
        nsCanvasGreen: 0.078,
        nsCanvasBlue: 0.106
    )

    static func isSystemDark() -> Bool {
        if let match = NSApp?.effectiveAppearance.bestMatch(from: [.darkAqua, .aqua]) {
            return match == .darkAqua
        }
        if let style = UserDefaults.standard.persistentDomain(forName: UserDefaults.globalDomain)?["AppleInterfaceStyle"] as? String {
            return style.lowercased() == "dark"
        }
        if let style = UserDefaults.standard.string(forKey: "AppleInterfaceStyle") {
            return style.lowercased() == "dark"
        }
        return false
    }
}

private struct MacGlassIntensityKey: EnvironmentKey {
    static let defaultValue: Double = 0.75
}

private struct MacGlassStyleKey: EnvironmentKey {
    static let defaultValue: String = "frosted"
}

private struct MacWindowVisibleKey: EnvironmentKey {
    static let defaultValue: Bool = true
}

extension EnvironmentValues {
    var macGlassIntensity: Double {
        get { self[MacGlassIntensityKey.self] }
        set { self[MacGlassIntensityKey.self] = min(max(newValue, 0.0), 1.0) }
    }

    var macGlassStyle: String {
        get { self[MacGlassStyleKey.self] }
        set { self[MacGlassStyleKey.self] = normalizeGlassStyle(newValue) }
    }

    var macWindowVisible: Bool {
        get { self[MacWindowVisibleKey.self] }
        set { self[MacWindowVisibleKey.self] = newValue }
    }
}

func macPrismaticRimGradient(opacity: Double) -> AngularGradient {
    AngularGradient(
        gradient: Gradient(stops: [
            .init(color: Color(red: 0.251, green: 0.878, blue: 1.000).opacity(opacity), location: 0.00),
            .init(color: Color.white.opacity(min(1.0, opacity * 1.15)), location: 0.15),
            .init(color: Color(red: 0.698, green: 0.871, blue: 1.000).opacity(opacity * 0.92), location: 0.34),
            .init(color: Color(red: 0.180, green: 0.486, blue: 0.965).opacity(opacity), location: 0.54),
            .init(color: Color.white.opacity(opacity * 0.95), location: 0.72),
            .init(color: Color(red: 0.400, green: 0.878, blue: 0.980).opacity(opacity * 0.90), location: 0.88),
            .init(color: Color(red: 0.251, green: 0.878, blue: 1.000).opacity(opacity), location: 1.00)
        ]),
        center: .center,
        startAngle: .degrees(-35),
        endAngle: .degrees(325)
    )
}

func macSpecularBevelGradient(isDark: Bool) -> LinearGradient {
    LinearGradient(
        colors: [
            Color.white.opacity(isDark ? 0.52 : 0.90),
            Color.white.opacity(isDark ? 0.08 : 0.18),
            Color(red: 0.45, green: 0.82, blue: 1.00).opacity(isDark ? 0.22 : 0.32)
        ],
        startPoint: .top,
        endPoint: .bottom
    )
}

private struct MacCrystalDropletRimOverlay<S: InsettableShape>: View {
    let shape: S
    let isDark: Bool
    let intensity: Double
    var highlightBorder: Color? = nil

    var body: some View {
        let clamped = min(max(intensity, 0.0), 1.0)
        let rimOpacity = isDark ? (0.32 + 0.18 * clamped) : (0.24 + 0.14 * clamped)
        ZStack {
            // Outer prismatic refraction rim
            shape.stroke(macPrismaticRimGradient(opacity: rimOpacity), lineWidth: 1.2)
            // Inner specular bevel + caustic sheen: top-leading glint, cool meniscus, sapphire bounce
            shape
                .inset(by: 0.8)
                .stroke(
                    LinearGradient(
                        stops: [
                            .init(color: Color.white.opacity(isDark ? 0.50 : 0.90), location: 0.0),
                            .init(color: Color.white.opacity(isDark ? 0.10 : 0.20), location: 0.26),
                            .init(color: Color(red: 0.36, green: 0.49, blue: 0.66).opacity(isDark ? 0.10 : 0.05), location: 0.52),
                            .init(color: Color(red: 0.45, green: 0.82, blue: 1.0).opacity(isDark ? 0.24 : 0.30), location: 1.0)
                        ],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ),
                    lineWidth: 0.95
                )
            if let highlightBorder = highlightBorder {
                shape.stroke(highlightBorder, lineWidth: 1.1)
            }
        }
        .allowsHitTesting(false)
    }
}

struct MacLiquidGlassBackdrop: View {
    let palette: MacThemePalette
    var backgroundStyle: String = "minimal"
    var glassStyle: String = "frosted"
    var glassIntensity: Double = 0.75

    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast

    private var resolvedStyle: String {
        normalizeBackgroundStyle(backgroundStyle)
    }

    private var crystalStrength: Double {
        let isCrystal = normalizeGlassStyle(glassStyle) == "crystal"
        let clampedIntensity = min(max(glassIntensity, 0.0), 1.0)
        let isOpaque = reduceTransparency || contrast == .increased || clampedIntensity <= 0.02
        return (isCrystal && !isOpaque) ? (0.35 + 0.65 * clampedIntensity) : 0.0
    }

    var body: some View {
        let cStrength = crystalStrength
        let modeWeight: Double = {
            switch resolvedStyle {
            case "aurora": return 0.78
            case "ribbons": return 0.55
            default: return 1.0
            }
        }()

        return ZStack {
            if cStrength > 0 {
                crystalStudioBaseGradient
            } else {
                LinearGradient(
                    colors: [palette.backdropTop, palette.backdropMid, palette.backdropBottom],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .ignoresSafeArea()
            }

            if resolvedStyle == "aurora" {
                auroraOrbsLayer(isCrystalActive: cStrength > 0)
            } else if resolvedStyle == "ribbons" {
                wavesOrbsLayer
                wavesRibbonCanvas(crystalStrength: cStrength)
            } else if cStrength > 0 {
                crystalMinimalGlowLayer
            } else {
                minimalSoftHighlightLayer
            }

            if cStrength > 0 {
                crystalStudioCanvas(strength: cStrength * modeWeight)
            }
        }
        .allowsHitTesting(false)
    }

    private var crystalStudioBaseGradient: some View {
        let stops: [Gradient.Stop] = palette.isDark
            ? [
                .init(color: Color(red: 0.027, green: 0.043, blue: 0.075), location: 0.00), // #070B13
                .init(color: Color(red: 0.047, green: 0.075, blue: 0.133), location: 0.44), // #0C1322
                .init(color: Color(red: 0.035, green: 0.063, blue: 0.114), location: 0.78), // #09101D
                .init(color: Color(red: 0.055, green: 0.090, blue: 0.161), location: 1.00)  // #0E1729
            ]
            : [
                .init(color: Color(red: 0.961, green: 0.973, blue: 0.992), location: 0.00), // #F5F8FD
                .init(color: Color(red: 0.910, green: 0.937, blue: 0.976), location: 0.42), // #E8EFF9
                .init(color: Color(red: 0.863, green: 0.902, blue: 0.957), location: 0.78), // #DCE6F4
                .init(color: Color(red: 0.918, green: 0.945, blue: 0.984), location: 1.00)  // #EAF1FB
            ]
        return LinearGradient(
            stops: stops,
            startPoint: .topLeading,
            endPoint: .bottomTrailing
        )
        .ignoresSafeArea()
    }

    @ViewBuilder
    private var minimalSoftHighlightLayer: some View {
        RadialGradient(
            colors: [
                palette.indigo.opacity(palette.isDark ? 0.06 : 0.05),
                Color.clear
            ],
            center: UnitPoint(x: 0.50, y: 0.12),
            startRadius: 10,
            endRadius: 560
        )
        .ignoresSafeArea()
    }

    @ViewBuilder
    private var crystalMinimalGlowLayer: some View {
        RadialGradient(
            colors: [
                palette.indigo.opacity(palette.isDark ? 0.09 : 0.06),
                Color.clear
            ],
            center: UnitPoint(x: 0.18, y: 0.12),
            startRadius: 10,
            endRadius: 580
        )
        .ignoresSafeArea()
    }

    @ViewBuilder
    private func auroraOrbsLayer(isCrystalActive: Bool) -> some View {
        RadialGradient(
            colors: [
                palette.indigo.opacity(palette.isDark ? (isCrystalActive ? 0.15 : 0.14) : (isCrystalActive ? 0.13 : 0.11)),
                Color.clear
            ],
            center: UnitPoint(x: 0.18, y: 0.14),
            startRadius: 10,
            endRadius: 540
        )
        .ignoresSafeArea()

        RadialGradient(
            colors: [
                palette.catTeal.opacity(palette.isDark ? 0.12 : (isCrystalActive ? 0.11 : 0.10)),
                Color.clear
            ],
            center: UnitPoint(x: 0.84, y: 0.78),
            startRadius: 10,
            endRadius: 520
        )
        .ignoresSafeArea()
    }

    @ViewBuilder
    private var wavesOrbsLayer: some View {
        RadialGradient(
            colors: [
                palette.indigo.opacity(palette.isDark ? 0.15 : 0.12),
                Color.clear
            ],
            center: UnitPoint(x: 0.16, y: 0.14),
            startRadius: 10,
            endRadius: 540
        )
        .ignoresSafeArea()

        RadialGradient(
            colors: [
                palette.catTeal.opacity(palette.isDark ? 0.12 : 0.10),
                Color.clear
            ],
            center: UnitPoint(x: 0.84, y: 0.80),
            startRadius: 10,
            endRadius: 520
        )
        .ignoresSafeArea()
    }

    private func wavesRibbonCanvas(crystalStrength: Double) -> some View {
        let isDark = palette.isDark
        let c1 = palette.indigo
        let c2 = palette.catTeal
        let crestStrength = crystalStrength * 0.55

        return ZStack {
            Canvas { context, size in
                let w = size.width
                let h = size.height
                guard w > 10, h > 10 else { return }

                var p1 = Path()
                p1.move(to: CGPoint(x: -w * 0.12, y: h * 0.30))
                p1.addCurve(
                    to: CGPoint(x: w * 1.12, y: h * 0.18),
                    control1: CGPoint(x: w * 0.28, y: h * 0.06),
                    control2: CGPoint(x: w * 0.68, y: h * 0.42)
                )
                context.stroke(
                    p1,
                    with: .linearGradient(
                        Gradient(colors: [c1.opacity(isDark ? 0.12 : 0.10), c2.opacity(isDark ? 0.09 : 0.08)]),
                        startPoint: CGPoint(x: 0, y: 0),
                        endPoint: CGPoint(x: w, y: h * 0.35)
                    ),
                    style: StrokeStyle(lineWidth: max(80, h * 0.18), lineCap: .round)
                )

                var p2 = Path()
                p2.move(to: CGPoint(x: -w * 0.10, y: h * 0.78))
                p2.addCurve(
                    to: CGPoint(x: w * 1.10, y: h * 0.66),
                    control1: CGPoint(x: w * 0.34, y: h * 0.90),
                    control2: CGPoint(x: w * 0.68, y: h * 0.56)
                )
                context.stroke(
                    p2,
                    with: .linearGradient(
                        Gradient(colors: [c2.opacity(isDark ? 0.11 : 0.09), c1.opacity(isDark ? 0.10 : 0.08)]),
                        startPoint: CGPoint(x: 0, y: h * 0.8),
                        endPoint: CGPoint(x: w, y: h * 0.65)
                    ),
                    style: StrokeStyle(lineWidth: max(76, h * 0.16), lineCap: .round)
                )
            }
            .blur(radius: crystalStrength > 0 ? 34 : 38)
            .ignoresSafeArea()

            if crystalStrength > 0 {
                Canvas { context, size in
                    let w = size.width
                    let h = size.height
                    guard w > 10, h > 10 else { return }

                    var p1 = Path()
                    p1.move(to: CGPoint(x: -w * 0.12, y: h * 0.30))
                    p1.addCurve(
                        to: CGPoint(x: w * 1.12, y: h * 0.18),
                        control1: CGPoint(x: w * 0.28, y: h * 0.06),
                        control2: CGPoint(x: w * 0.68, y: h * 0.42)
                    )
                    var p2 = Path()
                    p2.move(to: CGPoint(x: -w * 0.10, y: h * 0.78))
                    p2.addCurve(
                        to: CGPoint(x: w * 1.10, y: h * 0.66),
                        control1: CGPoint(x: w * 0.34, y: h * 0.90),
                        control2: CGPoint(x: w * 0.68, y: h * 0.56)
                    )

                    let crestColor = isDark
                        ? Color(red: 0.420, green: 0.722, blue: 1.000).opacity(0.12 * crestStrength) // #6BB8FF
                        : Color.white.opacity(0.55 * crestStrength)
                    let crestStyle = StrokeStyle(lineWidth: max(18, h * 0.032), lineCap: .round)
                    context.stroke(p1, with: .color(crestColor), style: crestStyle)
                    context.stroke(p2, with: .color(crestColor), style: crestStyle)
                }
                .blur(radius: 14)
                .drawingGroup()
                .ignoresSafeArea()
            }
        }
    }

    private func crystalStudioCanvas(strength s: Double) -> some View {
        let isDark = palette.isDark
        return Canvas { context, size in
            let w = size.width
            let h = size.height
            guard w > 10, h > 10 else { return }

            // 1. Key-Light Prism Plane 1
            var plane1 = Path()
            plane1.move(to: CGPoint(x: -w * 0.08, y: 0))
            plane1.addLine(to: CGPoint(x: w * 0.58, y: 0))
            plane1.addLine(to: CGPoint(x: w * 0.28, y: h * 0.78))
            plane1.addLine(to: CGPoint(x: -w * 0.12, y: h * 0.62))
            plane1.closeSubpath()
            context.fill(
                plane1,
                with: .linearGradient(
                    Gradient(stops: isDark
                        ? [
                            .init(color: Color(red: 0.180, green: 0.435, blue: 0.851).opacity(0.10 * s), location: 0.0), // #2E6FD9
                            .init(color: Color(red: 0.090, green: 0.227, blue: 0.451).opacity(0.06 * s), location: 0.55), // #173A73
                            .init(color: .clear, location: 1.0)
                        ]
                        : [
                            .init(color: Color.white.opacity(0.52 * s), location: 0.0),
                            .init(color: Color(red: 0.831, green: 0.894, blue: 0.973).opacity(0.16 * s), location: 0.55), // #D4E4F8
                            .init(color: .clear, location: 1.0)
                        ]
                    ),
                    startPoint: CGPoint(x: 0, y: 0),
                    endPoint: CGPoint(x: w * 0.52, y: h * 0.78)
                )
            )

            // 2. Counter-Refraction Facet Plane 2
            var plane2 = Path()
            plane2.move(to: CGPoint(x: w * 0.62, y: -h * 0.05))
            plane2.addLine(to: CGPoint(x: w * 1.08, y: h * 0.08))
            plane2.addLine(to: CGPoint(x: w * 0.86, y: h * 1.05))
            plane2.addLine(to: CGPoint(x: w * 0.46, y: h * 0.92))
            plane2.closeSubpath()
            context.fill(
                plane2,
                with: .linearGradient(
                    Gradient(stops: isDark
                        ? [
                            .init(color: Color(red: 0.149, green: 0.537, blue: 0.722).opacity(0.08 * s), location: 0.0), // #2689B8
                            .init(color: Color(red: 0.075, green: 0.173, blue: 0.322).opacity(0.06 * s), location: 0.58), // #132C52
                            .init(color: .clear, location: 1.0)
                        ]
                        : [
                            .init(color: Color(red: 0.773, green: 0.851, blue: 0.945).opacity(0.22 * s), location: 0.0), // #C5D9F1
                            .init(color: Color.white.opacity(0.38 * s), location: 0.58),
                            .init(color: .clear, location: 1.0)
                        ]
                    ),
                    startPoint: CGPoint(x: w * 0.56, y: 0),
                    endPoint: CGPoint(x: w, y: h)
                )
            )

            // 3. Primary Caustic Arc 1 (ambient blur + crisp optical filament)
            var arc1 = Path()
            arc1.move(to: CGPoint(x: -w * 0.06, y: h * 0.36))
            arc1.addCurve(
                to: CGPoint(x: w * 1.06, y: h * 0.14),
                control1: CGPoint(x: w * 0.30, y: h * 0.08),
                control2: CGPoint(x: w * 0.68, y: h * 0.44)
            )
            let arc1Gradient = GraphicsContext.Shading.linearGradient(
                Gradient(colors: isDark
                    ? [
                        Color(red: 0.184, green: 0.490, blue: 0.949).opacity(0.11 * s), // #2F7DF2
                        Color(red: 0.188, green: 0.659, blue: 0.839).opacity(0.09 * s)  // #30A8D6
                    ]
                    : [
                        Color.white.opacity(0.52 * s),
                        Color(red: 0.596, green: 0.761, blue: 0.957).opacity(0.18 * s) // #98C2F4
                    ]
                ),
                startPoint: CGPoint(x: 0, y: h * 0.25),
                endPoint: CGPoint(x: w, y: h * 0.14)
            )
            context.drawLayer { layerCtx in
                layerCtx.addFilter(.blur(radius: 20))
                layerCtx.stroke(
                    arc1,
                    with: arc1Gradient,
                    style: StrokeStyle(lineWidth: max(40, h * 0.072), lineCap: .round)
                )
            }
            let filamentGradient = GraphicsContext.Shading.linearGradient(
                Gradient(colors: isDark
                    ? [
                        Color(red: 0.486, green: 0.761, blue: 1.000).opacity(0.12 * s), // #7CC2FF
                        Color(red: 0.404, green: 0.847, blue: 0.933).opacity(0.09 * s)  // #67D8EE
                    ]
                    : [
                        Color.white.opacity(0.68 * s),
                        Color(red: 0.863, green: 0.922, blue: 1.000).opacity(0.28 * s) // #DCEBFF
                    ]
                ),
                startPoint: CGPoint(x: 0, y: h * 0.25),
                endPoint: CGPoint(x: w, y: h * 0.14)
            )
            context.drawLayer { layerCtx in
                layerCtx.addFilter(.blur(radius: 5))
                layerCtx.stroke(
                    arc1,
                    with: filamentGradient,
                    style: StrokeStyle(lineWidth: max(9, h * 0.016), lineCap: .round)
                )
            }

            // 4. Dock-Catching Horizon Arc 2
            var arc2 = Path()
            arc2.move(to: CGPoint(x: -w * 0.04, y: h * 0.86))
            arc2.addCurve(
                to: CGPoint(x: w * 1.04, y: h * 0.72),
                control1: CGPoint(x: w * 0.34, y: h * 0.96),
                control2: CGPoint(x: w * 0.68, y: h * 0.64)
            )
            let arc2Gradient = GraphicsContext.Shading.linearGradient(
                Gradient(colors: isDark
                    ? [
                        Color(red: 0.122, green: 0.373, blue: 0.761).opacity(0.10 * s), // #1F5FC2
                        Color(red: 0.173, green: 0.620, blue: 0.769).opacity(0.09 * s)  // #2C9EC4
                    ]
                    : [
                        Color(red: 0.710, green: 0.816, blue: 0.941).opacity(0.20 * s), // #B5D0F0
                        Color.white.opacity(0.46 * s)
                    ]
                ),
                startPoint: CGPoint(x: 0, y: h * 0.86),
                endPoint: CGPoint(x: w, y: h * 0.72)
            )
            context.drawLayer { layerCtx in
                layerCtx.addFilter(.blur(radius: 18))
                layerCtx.stroke(
                    arc2,
                    with: arc2Gradient,
                    style: StrokeStyle(lineWidth: max(34, h * 0.062), lineCap: .round)
                )
            }
        }
        .drawingGroup()
        .ignoresSafeArea()
    }
}

@available(macOS 26.0, *)
private func macNativeGlassStyle(
    intensity: Double,
    opaqueBase: Color,
    glassStyle: String = "frosted",
    crystalTintAlpha: Double? = nil,
    tint: Color? = nil,
    interactive: Bool = false
) -> Glass {
    let isCrystal = normalizeGlassStyle(glassStyle) == "crystal"
    let base: Glass = isCrystal ? .clear : .regular
    let tinted: Glass
    if let tint = tint {
        // Keep tinted semantic buttons/badges crisp and WCAG-legible (>=4.54:1) in both styles.
        tinted = base.tint(tint.opacity(min(1.0, 0.94 + 0.06 * (1.0 - intensity))))
    } else if isCrystal {
        let clearAlpha = crystalTintAlpha ?? (0.46 + 0.14 * (1.0 - intensity))
        tinted = base.tint(opaqueBase.opacity(clearAlpha))
    } else {
        let solidTintAlpha = max(0.0, 1.0 - (intensity / 0.78)) * 0.88
        if solidTintAlpha > 0.001 {
            tinted = base.tint(opaqueBase.opacity(solidTintAlpha))
        } else {
            tinted = base
        }
    }
    return interactive ? tinted.interactive() : tinted
}

private struct MacLiquidGlassCapsuleModifier: ViewModifier {
    @Environment(\.macGlassIntensity) private var rawGlassIntensity
    @Environment(\.macGlassStyle) private var rawGlassStyle
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    let palette: MacThemePalette
    let interactive: Bool
    let tint: Color?

    func body(content: Content) -> some View {
        let intensity = min(max(rawGlassIntensity, 0.0), 1.0)
        let isOpaque = reduceTransparency || contrast == .increased || intensity <= 0.02
        let isCrystal = normalizeGlassStyle(rawGlassStyle) == "crystal"
        let borderColor = palette.resolvedBorder(contrast)

        if isOpaque {
            content
                .background(
                    Capsule()
                        .fill(palette.glassBase)
                        .overlay {
                            if let tint = tint {
                                Capsule().fill(tint)
                            }
                        }
                        .overlay(Capsule().stroke(borderColor, lineWidth: contrast == .increased ? 1.15 : 0.85))
                )
                .shadow(color: Color.black.opacity(palette.isDark ? 0.35 : 0.08), radius: 10, y: 4)
        } else if #available(macOS 26.0, *) {
            content
                .glassEffect(
                    macNativeGlassStyle(
                        intensity: intensity,
                        opaqueBase: isCrystal ? palette.crystalTintBase : palette.glassBase,
                        glassStyle: rawGlassStyle,
                        crystalTintAlpha: 0.46 + 0.14 * (1.0 - intensity),
                        tint: tint,
                        interactive: interactive
                    ),
                    in: Capsule()
                )
                .overlay {
                    if isCrystal {
                        MacCrystalDropletRimOverlay(
                            shape: Capsule(),
                            isDark: palette.isDark,
                            intensity: intensity
                        )
                    }
                }
                .shadow(
                    color: isCrystal ? Color.black.opacity(palette.isDark ? 0.34 : 0.12) : .clear,
                    radius: isCrystal ? (10 + 4 * intensity) : 0,
                    y: isCrystal ? 4 : 0
                )
        } else {
            let overlayOpacity = isCrystal
                ? (palette.isDark ? (0.36 + 0.14 * (1.0 - intensity)) : (0.30 + 0.14 * (1.0 - intensity)))
                : (palette.isDark ? (0.94 - 0.68 * intensity) : (0.94 - 0.56 * intensity))
            let baseFill = isCrystal ? palette.crystalTintBase : palette.glassBase
            let fill = tint.map { $0.opacity(min(1.0, 0.94 + 0.06 * (1.0 - intensity))) }
                ?? baseFill.opacity(overlayOpacity)
            content
                .background(
                    Capsule()
                        .fill(.ultraThinMaterial)
                        .overlay(Capsule().fill(fill))
                        .overlay {
                            if isCrystal {
                                MacCrystalDropletRimOverlay(
                                    shape: Capsule(),
                                    isDark: palette.isDark,
                                    intensity: intensity
                                )
                            } else {
                                Capsule().stroke(
                                    LinearGradient(
                                        colors: [palette.glassRimTop, palette.glassRimBottom],
                                        startPoint: .top,
                                        endPoint: .bottom
                                    ),
                                    lineWidth: 0.85
                                )
                            }
                        }
                )
                .shadow(
                    color: Color.black.opacity((palette.isDark ? 0.36 : 0.09) + 0.08 * intensity),
                    radius: 12 + 3 * intensity,
                    y: 5
                )
        }
    }
}

private struct MacLiquidGlassRoundedModifier: ViewModifier {
    @Environment(\.macGlassIntensity) private var rawGlassIntensity
    @Environment(\.macGlassStyle) private var rawGlassStyle
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    let cornerRadius: CGFloat
    let palette: MacThemePalette

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        let intensity = min(max(rawGlassIntensity, 0.0), 1.0)
        let isOpaque = reduceTransparency || contrast == .increased || intensity <= 0.02
        let isCrystal = normalizeGlassStyle(rawGlassStyle) == "crystal"
        let borderColor = palette.resolvedBorder(contrast)

        if isOpaque {
            content
                .background(
                    shape
                        .fill(palette.glassBase)
                        .overlay(shape.stroke(borderColor, lineWidth: contrast == .increased ? 1.15 : 0.85))
                )
                .shadow(color: Color.black.opacity(palette.isDark ? 0.38 : 0.10), radius: 12, y: 5)
        } else if #available(macOS 26.0, *) {
            let modalCrystalAlpha = palette.isDark
                ? (0.64 + 0.12 * (1.0 - intensity))
                : (0.82 + 0.08 * (1.0 - intensity))
            content
                .glassEffect(
                    macNativeGlassStyle(
                        intensity: intensity,
                        opaqueBase: isCrystal ? palette.crystalTintBase : palette.glassBase,
                        glassStyle: rawGlassStyle,
                        crystalTintAlpha: modalCrystalAlpha
                    ),
                    in: shape
                )
                .overlay {
                    if isCrystal {
                        MacCrystalDropletRimOverlay(
                            shape: shape,
                            isDark: palette.isDark,
                            intensity: intensity
                        )
                    }
                }
                .shadow(
                    color: isCrystal ? Color.black.opacity(palette.isDark ? 0.36 : 0.13) : .clear,
                    radius: isCrystal ? (12 + 4 * intensity) : 0,
                    y: isCrystal ? 5 : 0
                )
        } else {
            let overlayOpacity = isCrystal
                ? (palette.isDark ? (0.56 + 0.12 * (1.0 - intensity)) : (0.76 + 0.10 * (1.0 - intensity)))
                : (palette.isDark ? (0.95 - 0.60 * intensity) : (0.95 - 0.48 * intensity))
            let baseFill = isCrystal ? palette.crystalTintBase : palette.glassBase
            content
                .background(
                    shape
                        .fill(.ultraThinMaterial)
                        .overlay(shape.fill(baseFill.opacity(overlayOpacity)))
                        .overlay {
                            if isCrystal {
                                MacCrystalDropletRimOverlay(
                                    shape: shape,
                                    isDark: palette.isDark,
                                    intensity: intensity
                                )
                            } else {
                                shape.stroke(
                                    LinearGradient(
                                        colors: [palette.glassRimTop, palette.glassRimBottom],
                                        startPoint: .top,
                                        endPoint: .bottom
                                    ),
                                    lineWidth: 0.85
                                )
                            }
                        }
                )
                .shadow(
                    color: Color.black.opacity((palette.isDark ? 0.36 : 0.10) + 0.08 * intensity),
                    radius: 14 + 4 * intensity,
                    y: 7
                )
        }
    }
}

private struct MacContentCardModifier: ViewModifier {
    @Environment(\.macGlassIntensity) private var rawGlassIntensity
    @Environment(\.macGlassStyle) private var rawGlassStyle
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    let cornerRadius: CGFloat
    let palette: MacThemePalette
    let highlightBorder: Color?
    let borderWidth: CGFloat
    let fillOverride: Color?

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        let intensity = min(max(rawGlassIntensity, 0.0), 1.0)
        let isOpaque = reduceTransparency || contrast == .increased || intensity <= 0.02
        let isCrystal = normalizeGlassStyle(rawGlassStyle) == "crystal"
        let borderColor = highlightBorder ?? palette.resolvedBorder(contrast)
        let effectiveBorderWidth = (contrast == .increased && highlightBorder == nil) ? max(borderWidth, 1.15) : borderWidth

        if isCrystal && !isOpaque {
            if #available(macOS 26.0, *) {
                let clearAlpha = palette.isDark
                    ? (0.50 + 0.14 * (1.0 - intensity))
                    : (0.50 + 0.12 * (1.0 - intensity))
                let clearTint = fillOverride.map { $0.opacity(palette.isDark ? 0.58 : 0.62) }
                    ?? palette.crystalTintBase.opacity(clearAlpha)
                content
                    .glassEffect(.clear.tint(clearTint), in: shape)
                    .overlay(
                        MacCrystalDropletRimOverlay(
                            shape: shape,
                            isDark: palette.isDark,
                            intensity: intensity,
                            highlightBorder: highlightBorder
                        )
                    )
                    .shadow(
                        color: Color.black.opacity(palette.isDark ? 0.30 : 0.10),
                        radius: 10 + 4 * intensity,
                        y: 4
                    )
            } else {
                let clearAlpha = palette.isDark
                    ? (0.36 + 0.14 * (1.0 - intensity))
                    : (0.34 + 0.14 * (1.0 - intensity))
                let clearTint = palette.crystalTintBase.opacity(clearAlpha)
                content
                    .background(
                        shape
                            .fill(.ultraThinMaterial)
                            .overlay(shape.fill(clearTint))
                            .overlay {
                                if let fillOverride = fillOverride {
                                    shape.fill(fillOverride)
                                }
                            }
                            .overlay(
                                MacCrystalDropletRimOverlay(
                                    shape: shape,
                                    isDark: palette.isDark,
                                    intensity: intensity,
                                    highlightBorder: highlightBorder
                                )
                            )
                    )
                    .shadow(
                        color: Color.black.opacity(palette.isDark ? 0.30 : 0.10),
                        radius: 10 + 4 * intensity,
                        y: 4
                    )
            }
        } else {
            let surfaceAlpha = isOpaque ? 1.0 : (palette.isDark ? 0.94 : 0.96)
            content
                .background(
                    shape
                        .fill(palette.bgSurface.opacity(surfaceAlpha))
                        .overlay {
                            if let fillOverride = fillOverride {
                                shape.fill(fillOverride)
                            }
                        }
                        .overlay(shape.stroke(borderColor, lineWidth: effectiveBorderWidth))
                )
                .shadow(
                    color: Color.black.opacity(palette.isDark ? 0.24 : 0.05),
                    radius: 6,
                    y: 2
                )
        }
    }
}

extension View {
    func macLiquidGlassCapsule(
        palette: MacThemePalette,
        interactive: Bool = false,
        tint: Color? = nil
    ) -> some View {
        modifier(MacLiquidGlassCapsuleModifier(palette: palette, interactive: interactive, tint: tint))
    }

    func macLiquidGlassRounded(
        cornerRadius: CGFloat = 22,
        palette: MacThemePalette
    ) -> some View {
        modifier(MacLiquidGlassRoundedModifier(cornerRadius: cornerRadius, palette: palette))
    }

    func macContentCard(
        cornerRadius: CGFloat = 22,
        palette: MacThemePalette,
        highlightBorder: Color? = nil,
        borderWidth: CGFloat = 0.85,
        fillOverride: Color? = nil
    ) -> some View {
        modifier(MacContentCardModifier(
            cornerRadius: cornerRadius,
            palette: palette,
            highlightBorder: highlightBorder,
            borderWidth: borderWidth,
            fillOverride: fillOverride
        ))
    }
}

struct MacScaleButtonStyle: ButtonStyle {
    var cornerRadius: CGFloat = 10
    var isCapsule: Bool = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        MacHoverButtonBody(
            configuration: configuration,
            reduceMotion: reduceMotion,
            cornerRadius: cornerRadius,
            isCapsule: isCapsule
        )
    }
}

private final class MacHoverState: ObservableObject {
    @Published var isHovered: Bool = false
}

private struct MacHoverButtonBody: View {
    let configuration: ButtonStyleConfiguration
    let reduceMotion: Bool
    let cornerRadius: CGFloat
    let isCapsule: Bool
    @Environment(\.isEnabled) private var isEnabled
    @StateObject private var hoverState = MacHoverState()

    var body: some View {
        let isHovered = isEnabled && hoverState.isHovered
        let isPressed = isEnabled && configuration.isPressed
        let pressScale: CGFloat = (!reduceMotion && isPressed) ? 0.97 : 1.0

        configuration.label
            .overlay(
                Group {
                    if isCapsule {
                        Capsule()
                            .fill(Color.primary.opacity(isHovered && !isPressed ? 0.045 : 0))
                    } else {
                        RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                            .fill(Color.primary.opacity(isHovered && !isPressed ? 0.045 : 0))
                    }
                }
                .allowsHitTesting(false)
            )
            .scaleEffect(pressScale)
            .opacity(isPressed ? 0.92 : 1.0)
            .animation(
                reduceMotion ? nil : .easeOut(duration: 0.14),
                value: isPressed
            )
            .animation(reduceMotion ? nil : .easeOut(duration: 0.14), value: isHovered)
            .onHover { hovering in
                hoverState.isHovered = isEnabled && hovering
            }
    }
}

private final class MacBridgeAppearState: ObservableObject {
    @Published var appeared: Bool = false
}

private struct MacLiveTransferBridgeCard: View {
    let prog: MacLiveProgress
    let macDeviceName: String
    let palette: MacThemePalette
    let reduceMotion: Bool
    let onCancel: () -> Void

    @Environment(\.macWindowVisible) private var isWindowVisible
    @StateObject private var appearState = MacBridgeAppearState()

    var body: some View {
        let p = palette
        let isSending = prog.direction.lowercased().contains("send")
        let senderLabel = isSending ? macDeviceName : prog.peerName
        let receiverLabel = isSending ? prog.peerName : macDeviceName
        let accent = isSending ? p.indigo : p.emerald
        let accentText = isSending ? p.indigoText : p.emeraldText
        let isFinalizing = !prog.isConnecting && (
            prog.phase.lowercased().contains("finalizing") ||
                (prog.percent >= 99 && prog.speedBps <= 0)
        )
        let statusTitle = prog.isConnecting
            ? "Connecting…"
            : (isFinalizing ? "Finalizing…" : (isSending ? "Sending" : "Receiving"))
        let sizeSummary: String = {
            if prog.totalBytes > 0 && prog.doneBytes > 0 {
                return "\(formatByteSize(prog.doneBytes)) / \(formatByteSize(prog.totalBytes))"
            } else if prog.totalBytes > 0 {
                return formatByteSize(prog.totalBytes)
            }
            return "Preparing"
        }()
        let speedSummary: String = {
            if prog.isConnecting {
                return "Handshake"
            }
            if prog.speedBps <= 0 {
                return prog.percent >= 99 ? "Finalizing…" : "Starting…"
            }
            return formatTransferSpeed(prog.speedBps)
        }()
        let etaText = prog.isConnecting ? "" : formatMacDuration(prog.etaSeconds)
        let packetIcon = prog.fileCount > 1
            ? "folder.fill"
            : (isSending ? "arrow.up.doc.fill" : "arrow.down.doc.fill")

        VStack(spacing: 8) {
            // Row 1: Compact Status Header + Filename + Count + % + Cancel
            HStack(spacing: 7) {
                if prog.isConnecting {
                    ProgressView()
                        .controlSize(.small)
                } else {
                    Circle()
                        .fill(accent)
                        .frame(width: 8, height: 8)
                }
                Text(statusTitle)
                    .font(.system(size: 13.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Text("· \(middleTruncateMacName(prog.fileName, maxChars: 28))")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundColor(p.textSecondary)
                    .lineLimit(1)
                    .accessibilityLabel(prog.fileName)
                    .help(prog.fileName)
                if prog.fileCount > 1 {
                    Text("\(prog.fileCount) files")
                        .font(.system(size: 11, weight: .semibold).monospacedDigit())
                        .foregroundColor(p.indigoText)
                        .padding(.horizontal, 6.5)
                        .padding(.vertical, 2)
                        .background(Capsule().fill(p.indigoSubtle))
                }
                Spacer()
                Text(prog.isConnecting ? "…" : "\(prog.percent)%")
                    .font(.system(size: 13, weight: .bold).monospacedDigit())
                    .foregroundColor(p.textPrimary)
                    .contentTransition(reduceMotion ? .identity : .numericText())
                Button(action: onCancel) {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(p.textSecondary)
                        .frame(width: 26, height: 26)
                        .background(Circle().fill(p.bgSubtle))
                        .contentShape(Circle())
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .help("Cancel transfer")
                .accessibilityLabel("Cancel active transfer")
                .accessibilityHint("Aborts the current file transfer")
            }

            // Row 2: Live Transfer Bridge (Sender -> Luminous Track + Gliding Packet -> Receiver)
            TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: reduceMotion || !isWindowVisible)) { timeline in
                let rawT = timeline.date.timeIntervalSinceReferenceDate
                let phase = reduceMotion ? 0.5 : (rawT.truncatingRemainder(dividingBy: 1.6) / 1.6)
                let pulseScale: CGFloat = reduceMotion ? 1.0 : (1.0 + 0.16 * CGFloat(phase))
                let pulseAlpha: Double = reduceMotion ? 0.0 : (1.0 - phase) * 0.38

                HStack(spacing: 10) {
                    bridgeDeviceNode(
                        icon: isSending ? "laptopcomputer" : "iphone.gen3",
                        label: senderLabel,
                        tint: p.indigo,
                        tintText: p.indigoText,
                        subtleBg: p.indigoSubtle,
                        pulsing: isSending && !reduceMotion,
                        pulseScale: pulseScale,
                        pulseAlpha: pulseAlpha
                    )

                    GeometryReader { geo in
                        let trackW = max(60, geo.size.width)
                        let usableW = max(24, trackW - 30)
                        let xOffset = reduceMotion ? 0 : (CGFloat(phase) - 0.5) * usableW
                        let yLift = reduceMotion ? 0 : -CGFloat(sin(phase * .pi)) * 5.0
                        let fillRatio: CGFloat = prog.isConnecting
                            ? 0.35
                            : CGFloat(min(1.0, max(0.06, Double(prog.percent) / 100.0)))

                        ZStack {
                            // Luminous Track Rail
                            ZStack(alignment: .leading) {
                                Capsule()
                                    .fill(p.bgSubtle)
                                    .frame(height: 4)
                                Capsule()
                                    .fill(
                                        LinearGradient(
                                            colors: [p.indigo, isSending ? p.catTeal : p.emerald],
                                            startPoint: .leading,
                                            endPoint: .trailing
                                        )
                                    )
                                    .frame(width: max(12, trackW * fillRatio), height: 4)
                                    .shadow(color: accent.opacity(0.45), radius: 4, y: 0)
                                    .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: prog.percent)
                            }
                            .frame(maxWidth: .infinity)

                            // Gliding Packet / Folder Tile
                            ZStack {
                                RoundedRectangle(cornerRadius: 7.5, style: .continuous)
                                    .fill(p.bgSurface)
                                    .frame(width: 26, height: 26)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 7.5, style: .continuous)
                                            .stroke(accent.opacity(0.55), lineWidth: 1)
                                    )
                                    .shadow(color: accent.opacity(p.isDark ? 0.35 : 0.20), radius: 5, y: 2)
                                Image(systemName: packetIcon)
                                    .font(.system(size: 12, weight: .bold))
                                    .foregroundColor(accentText)
                            }
                            .offset(x: xOffset, y: yLift)
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                    .frame(height: 38)

                    bridgeDeviceNode(
                        icon: isSending ? "iphone.gen3" : "laptopcomputer",
                        label: receiverLabel,
                        tint: p.emerald,
                        tintText: p.emeraldText,
                        subtleBg: p.emeraldSubtle,
                        pulsing: !isSending && !reduceMotion,
                        pulseScale: pulseScale,
                        pulseAlpha: pulseAlpha
                    )
                }
            }

            // Row 3: Progress Bar + Compact 1-Line Tabular Stats
            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule()
                        .fill(p.bgSubtle)
                        .frame(height: 5)
                    if prog.isConnecting {
                        MacIndeterminateConnectingBar(color: p.indigo, width: geo.size.width)
                    } else {
                        Capsule()
                            .fill(
                                LinearGradient(
                                    colors: isSending ? [p.indigo, p.catTeal] : [p.emerald, p.catTeal],
                                    startPoint: .leading,
                                    endPoint: .trailing
                                )
                            )
                            .frame(width: max(8, geo.size.width * CGFloat(min(100, max(0, prog.percent))) / 100.0), height: 5)
                            .animation(reduceMotion ? nil : .easeOut(duration: 0.22), value: prog.percent)
                    }
                }
                .clipShape(Capsule())
            }
            .frame(height: 5)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Transfer progress")
            .accessibilityValue(prog.isConnecting ? "Connecting" : "\(min(100, max(0, prog.percent))) percent")

            HStack(spacing: 8) {
                let leftLabel = prog.isConnecting && !prog.phase.isEmpty
                    ? "\(sizeSummary) · \(prog.phase)"
                    : (isFinalizing ? "\(sizeSummary) · Finalizing…" : sizeSummary)
                Text(leftLabel)
                    .font(.system(size: 11.5, weight: .medium).monospacedDigit())
                    .foregroundColor(prog.isConnecting ? p.indigoText : p.textSecondary)
                    .lineLimit(1)
                    .truncationMode(.tail)
                Spacer()
                let rightLabel = etaText.isEmpty ? speedSummary : "\(speedSummary) · ~\(etaText) left"
                Text(rightLabel)
                    .font(.system(size: 11.5, weight: .semibold).monospacedDigit())
                    .foregroundColor(p.textPrimary)
                    .contentTransition(reduceMotion ? .identity : .numericText())
                    .lineLimit(1)
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 20, palette: p, highlightBorder: accent.opacity(0.45), borderWidth: 1)
        .scaleEffect(reduceMotion || appearState.appeared ? 1.0 : 0.97)
        .opacity(reduceMotion || appearState.appeared ? 1.0 : 0.0)
        .onAppear {
            if reduceMotion {
                appearState.appeared = true
            } else {
                withAnimation(.easeOut(duration: 0.24)) {
                    appearState.appeared = true
                }
            }
        }
    }

    private func bridgeDeviceNode(
        icon: String,
        label: String,
        tint: Color,
        tintText: Color,
        subtleBg: Color,
        pulsing: Bool,
        pulseScale: CGFloat,
        pulseAlpha: Double
    ) -> some View {
        VStack(spacing: 3) {
            ZStack {
                if pulsing {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .stroke(tint.opacity(pulseAlpha), lineWidth: 1.5)
                        .frame(width: 34, height: 34)
                        .scaleEffect(pulseScale)
                }
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(subtleBg)
                    .frame(width: 34, height: 34)
                    .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .stroke(tint.opacity(0.42), lineWidth: 0.85)
                    )
                Image(systemName: icon)
                    .font(.system(size: 14.5, weight: .semibold))
                    .foregroundColor(tintText)
            }
            Text(middleTruncateMacName(label, maxChars: 22))
                .font(.system(size: 11, weight: .semibold))
                .foregroundColor(palette.textPrimary)
                .lineLimit(1)
        }
        .frame(width: 90)
    }
}

final class MacIndeterminateBarAnim: ObservableObject {
    @Published var pulse: Bool = false
}

struct MacIndeterminateConnectingBar: View {
    let color: Color
    let width: CGFloat
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.macWindowVisible) private var isWindowVisible
    @StateObject private var anim = MacIndeterminateBarAnim()

    var body: some View {
        let clampedW = max(80, width)
        let shouldAnimate = !reduceMotion && isWindowVisible
        Capsule()
            .fill(color.opacity(0.84))
            .frame(width: max(48, clampedW * 0.28), height: 5)
            .offset(x: !shouldAnimate ? (clampedW * 0.36) : (anim.pulse ? clampedW * 0.68 : 4))
            .task(id: shouldAnimate) {
                var tx = Transaction(animation: nil)
                tx.disablesAnimations = true
                withTransaction(tx) {
                    anim.pulse = false
                }
                guard shouldAnimate else { return }
                withAnimation(.easeInOut(duration: 1.2).repeatForever(autoreverses: true)) {
                    anim.pulse = true
                }
            }
            .onDisappear {
                var tx = Transaction(animation: nil)
                tx.disablesAnimations = true
                withTransaction(tx) {
                    anim.pulse = false
                }
            }
    }
}

final class MacRadarAnimationModel: ObservableObject {
    @Published var sweepAngle: Double = 0
    @Published var pulseScale: CGFloat = 0.45
    @Published var pulseOpacity: Double = 0.75
}

func macPeerDeviceIconName(for peer: MacDiscoveredPeer) -> String {
    let lower = peer.name.lowercased()
    if lower.contains("mac") || lower.contains("book") || lower.contains("desktop") || lower.contains("laptop") || lower.contains("win") || lower.contains("pc") {
        return "laptopcomputer"
    } else if lower.contains("pad") || lower.contains("tablet") {
        return "ipad.gen2"
    }
    let plat = peer.platform?.lowercased() ?? ""
    if plat == "tablet" { return "ipad.gen2" }
    if plat == "android" || plat == "phone" || plat == "ios" { return "iphone.gen3" }
    return peer.transport.lowercased().contains("ble") ? "iphone.gen3" : "laptopcomputer"
}

struct MacRadarScannerView: View {
    let isRunning: Bool
    let peers: [MacDiscoveredPeer]
    let palette: MacThemePalette
    let onSelectPeer: (MacDiscoveredPeer) -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @StateObject private var anim = MacRadarAnimationModel()

    private func startOrResetAnimations() {
        var resetTx = Transaction(animation: nil)
        resetTx.disablesAnimations = true
        guard isRunning && !reduceMotion else {
            withTransaction(resetTx) {
                anim.sweepAngle = 0
                anim.pulseScale = 0.45
                anim.pulseOpacity = 0.0
            }
            return
        }
        withTransaction(resetTx) {
            anim.sweepAngle = 0
            anim.pulseScale = 0.45
            anim.pulseOpacity = 0.75
        }
        withAnimation(.linear(duration: 3.8).repeatForever(autoreverses: false)) {
            anim.sweepAngle = 360
        }
        withAnimation(.easeOut(duration: 2.2).repeatForever(autoreverses: false)) {
            anim.pulseScale = 1.0
            anim.pulseOpacity = 0.0
        }
    }

    var body: some View {
        let ringTint = isRunning ? palette.indigo : palette.textMuted
        ZStack {
            // Orbital Radar Dish (rings, sweep & pulse only; keep center node and peer pills flat)
            ZStack {
                // Ambient radar container circle
                Circle()
                    .fill(palette.isDark ? palette.bgSubtle.opacity(0.45) : palette.bgSubtle.opacity(0.65))
                    .frame(width: 240, height: 240)
                    .overlay(Circle().stroke(ringTint.opacity(palette.isDark ? 0.22 : 0.16), lineWidth: 0.75))

                // Concentric Guide Rings
                Circle()
                    .stroke(ringTint.opacity(palette.isDark ? 0.22 : 0.15), lineWidth: 0.75)
                    .frame(width: 216, height: 216)
                Circle()
                    .stroke(ringTint.opacity(palette.isDark ? 0.28 : 0.20), lineWidth: 0.75)
                    .frame(width: 154, height: 154)
                Circle()
                    .stroke(ringTint.opacity(palette.isDark ? 0.35 : 0.25), lineWidth: 0.75)
                    .frame(width: 92, height: 92)

                // Smooth Sweeping Radar Cone (only when receiver is running)
                if isRunning && !reduceMotion {
                    Circle()
                        .fill(
                            AngularGradient(
                                gradient: Gradient(colors: [
                                    palette.indigo.opacity(0.0),
                                    palette.indigo.opacity(0.02),
                                    palette.indigo.opacity(palette.isDark ? 0.22 : 0.14)
                                ]),
                                center: .center,
                                startAngle: .degrees(0),
                                endAngle: .degrees(360)
                            )
                        )
                        .frame(width: 216, height: 216)
                        .rotationEffect(.degrees(anim.sweepAngle))
                }

                // Expanding Pulse Wave via GPU scaleEffect (no layout pass per frame)
                if isRunning && !reduceMotion {
                    Circle()
                        .stroke(palette.indigo.opacity(anim.pulseOpacity * 0.45), lineWidth: 1.5)
                        .frame(width: 216, height: 216)
                        .scaleEffect(anim.pulseScale)
                }
            }

            // Central Transmitter Node
            ZStack {
                Circle()
                    .fill(ringTint.opacity(palette.isDark ? 0.22 : 0.14))
                    .frame(width: 60, height: 60)
                Circle()
                    .fill(isRunning ? palette.indigo : palette.bgMuted)
                    .frame(width: 46, height: 46)
                Image(systemName: "dot.radiowaves.left.and.right")
                    .font(.system(size: 17, weight: .bold))
                    .foregroundColor(isRunning ? .white : palette.textSecondary)
            }

            // Discovered Peers positioned on the orbital ring inside GlassEffectContainer
            let radarPeers = ZStack {
                ForEach(Array(peers.prefix(4).enumerated()), id: \.element.id) { idx, peer in
                    let angle = (-50.0 + Double(idx) * 90.0) * .pi / 180.0
                    let r: CGFloat = 90.0
                    Button(action: { onSelectPeer(peer) }) {
                        HStack(spacing: 6) {
                            Image(systemName: macPeerDeviceIconName(for: peer))
                                .font(.system(size: 11, weight: .semibold))
                                .foregroundColor(palette.indigoText)
                            Text(middleTruncateMacName(peer.name, maxChars: 22))
                                .font(.system(size: 11.5, weight: .semibold))
                                .foregroundColor(palette.textPrimary)
                            Circle()
                                .fill(palette.emerald)
                                .frame(width: 6, height: 6)
                        }
                        .padding(.horizontal, 11)
                        .padding(.vertical, 6.5)
                        .macLiquidGlassCapsule(palette: palette, interactive: true)
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .accessibilityLabel("Send files to \(peer.name)")
                    .accessibilityHint("Selects \(peer.name) and chooses files to send")
                    .offset(x: CGFloat(cos(angle)) * r, y: CGFloat(sin(angle)) * r * 0.72)
                }
            }
            if #available(macOS 26.0, *) {
                GlassEffectContainer(spacing: 16) {
                    radarPeers
                }
            } else {
                radarPeers
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: 248)
        .task(id: "\(isRunning)-\(reduceMotion)") {
            startOrResetAnimations()
        }
    }
}

struct MacStagedItem: Identifiable, Equatable {
    let id: String
    let pathOrUrl: String
    let name: String
    let sizeBytes: Int64
    let isUrl: Bool
    var isText: Bool = false
    let category: String
    var isFolder: Bool = false
    var fileCount: Int = 1
    var subfolderCount: Int = 0
}

struct MacStorageSummary: Equatable {
    let totalBytes: Int64
    let freeBytes: Int64

    var usedBytes: Int64 { max(0, totalBytes - freeBytes) }
    var usedFraction: Double {
        guard totalBytes > 0 else { return 0 }
        return min(1.0, max(0.0, Double(usedBytes) / Double(totalBytes)))
    }

    static func queryLocalDisk() -> MacStorageSummary {
        let home = NSHomeDirectory()
        if let attrs = try? FileManager.default.attributesOfFileSystem(forPath: home) {
            let total = (attrs[.systemSize] as? NSNumber)?.int64Value ?? 0
            let free = (attrs[.systemFreeSize] as? NSNumber)?.int64Value ?? 0
            if total > 0 {
                return MacStorageSummary(totalBytes: total, freeBytes: max(0, free))
            }
        }
        return MacStorageSummary(totalBytes: 512 * 1024 * 1024 * 1024, freeBytes: 128 * 1024 * 1024 * 1024)
    }
}

/// Removes entries from the history log only (never the transferred files themselves).
/// filter: 0 = everything, 1 = received only, 2 = sent only (matches the History tab pills).
func clearHistoryLog(filter: Int, stateDir: URL = STATE_DIR) {
    let log = stateDir.appendingPathComponent("received.log")
    guard filter == 1 || filter == 2 else {
        try? FileManager.default.removeItem(at: log)
        return
    }
    guard let raw = try? String(contentsOf: log, encoding: .utf8) else { return }
    let kept = raw.split(separator: "\n", omittingEmptySubsequences: true).filter { line in
        let parts = line.split(separator: "\t").map(String.init)
        let isOut = parts.count >= 5 ? (parts[4] == "sent") : false
        return filter == 1 ? isOut : !isOut
    }
    if kept.isEmpty {
        try? FileManager.default.removeItem(at: log)
        return
    }
    ensurePrivateStateDir(stateDir)
    if let data = (kept.joined(separator: "\n") + "\n").data(using: .utf8) {
        _ = writeAtomicPrivateFile(data: data, to: log)
    }
}

struct MacHistoryEntry: Identifiable, Hashable {
    let id: String
    let timestamp: Date
    let isUrl: Bool
    var isText: Bool = false
    let value: String
    let sizeBytes: Int64
    let isOutgoing: Bool
    let peerName: String

    var displayName: String {
        (isUrl || isText) ? value : URL(fileURLWithPath: value).lastPathComponent
    }
}

struct MacLocalSendPinPrompt: Equatable {
    let peer: MacDiscoveredPeer
    let items: [MacStagedItem]
    let summaryLabel: String
    let totalBytes: Int64
    let count: Int
    let wrongAttempt: Bool
}

struct MacQuickSharePinPrompt: Equatable {
    let peerName: String
    let pin: String
    let summaryLabel: String
}

struct MacReceivedTextNotice: Equatable {
    let sender: String
    let text: String
}

struct MacLiveProgress: Equatable {
    let direction: String
    let fileName: String
    let fileCount: Int
    let doneBytes: Int64
    let totalBytes: Int64
    let speedBps: Int64
    let etaSeconds: Int64
    let percent: Int
    let phase: String
    let peerName: String
    let isConnecting: Bool
}

struct MacPendingAsk: Equatable {
    let id: String
    let senderName: String
    let fileNames: [String]
    let totalBytes: Int64
    let verificationCode: String?
    let isInterop: Bool

    init(
        id: String,
        senderName: String,
        fileNames: [String],
        totalBytes: Int64,
        verificationCode: String?,
        isInterop: Bool = false
    ) {
        self.id = id
        self.senderName = senderName
        self.fileNames = fileNames
        self.totalBytes = totalBytes
        self.verificationCode = verificationCode
        self.isInterop = isInterop
    }
}

enum MacAiPillTone: Equatable {
    case standby
    case activeEmerald
    case readyIndigo
    case warningAmber
}

struct MacAiPillState: Equatable {
    let title: String
    let iconName: String
    let tone: MacAiPillTone
}

private let isSwiftCliAvailable: Bool = FileManager.default.isExecutableFile(atPath: "/usr/bin/swift")
private let claudeProcessorAvailLock = NSLock()
private var cachedDefaultClaudeProcessorAvail: (value: Bool, checkedAt: TimeInterval)? = nil

func resolveClaudeProcessorAvailable(
    scriptPath: String = SCRIPT_PATH,
    stateDir: URL = STATE_DIR,
    repoRoot: URL = REPO_ROOT,
    bundleResourceURL: URL? = Bundle.main.resourceURL
) -> Bool {
    let isDefault = (scriptPath == SCRIPT_PATH && stateDir == STATE_DIR && repoRoot == REPO_ROOT && bundleResourceURL == Bundle.main.resourceURL)
    let now = Date().timeIntervalSince1970
    if isDefault {
        claudeProcessorAvailLock.lock()
        if let cached = cachedDefaultClaudeProcessorAvail, cached.value || (now - cached.checkedAt) < 30.0 {
            claudeProcessorAvailLock.unlock()
            return cached.value
        }
        claudeProcessorAvailLock.unlock()
    }
    let fm = FileManager.default
    let scriptDir = URL(fileURLWithPath: scriptPath).resolvingSymlinksInPath().deletingLastPathComponent()
    let candidates: [String] = [
        bundleResourceURL?.appendingPathComponent("claude_processor.py").path,
        scriptDir.appendingPathComponent("claude_processor.py").path,
        scriptDir.deletingLastPathComponent().appendingPathComponent("Scripts/claude_processor.py").path,
        stateDir.appendingPathComponent("claude_processor.py").path,
        repoRoot.appendingPathComponent("apps/macos/Scripts/claude_processor.py").path,
    ].compactMap { $0 }
    let found = candidates.contains { fm.fileExists(atPath: $0) }
    if isDefault {
        claudeProcessorAvailLock.lock()
        cachedDefaultClaudeProcessorAvail = (found, now)
        claudeProcessorAvailLock.unlock()
    }
    return found
}

func resolveAiPillStates(
    enabled: Bool,
    processorAvailable: Bool,
    swiftAvailable: Bool
) -> (privacy: MacAiPillState, vision: MacAiPillState) {
    guard enabled else {
        return (
            privacy: MacAiPillState(
                title: "Privacy Guard: Standby",
                iconName: "shield",
                tone: .standby
            ),
            vision: MacAiPillState(
                title: "Local Vision Engine: Standby",
                iconName: "cpu",
                tone: .standby
            )
        )
    }
    let privacy = processorAvailable
        ? MacAiPillState(title: "Privacy Guard: Active", iconName: "checkmark.shield.fill", tone: .activeEmerald)
        : MacAiPillState(title: "Privacy Guard: Unavailable", iconName: "exclamationmark.shield.fill", tone: .warningAmber)
    let vision = (processorAvailable && swiftAvailable)
        ? MacAiPillState(title: "Local Vision Engine: Ready", iconName: "cpu", tone: .readyIndigo)
        : MacAiPillState(title: "Local Vision Engine: Unavailable", iconName: "cpu", tone: .warningAmber)
    return (privacy, vision)
}

func defaultClaudeConfigDir() -> URL {
    return STATE_DIR
}

func readAiSubsystemEnabled(
    env: [String: String] = ProcessInfo.processInfo.environment,
    configDir: URL = defaultClaudeConfigDir()
) -> Bool {
    if let envVal = env["CLAUDE_AI_ENABLED"]?.lowercased(),
       envVal == "1" || envVal == "true" || envVal == "yes" || envVal == "on" {
        return true
    }
    let cfgPath = configDir.appendingPathComponent("claude_config.json")
    if let data = try? Data(contentsOf: cfgPath),
       let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
       let cfgEnabled = obj["enabled"] as? Bool {
        return cfgEnabled
    }
    return false
}

func writeAiSubsystemEnabled(_ enabled: Bool, configDir: URL = defaultClaudeConfigDir()) {
    ensurePrivateStateDir(configDir)
    let cfgPath = configDir.appendingPathComponent("claude_config.json")
    var dict: [String: Any] = [:]
    if let data = try? Data(contentsOf: cfgPath),
       let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
        dict = obj
    }
    dict["enabled"] = enabled
    guard let out = try? JSONSerialization.data(withJSONObject: dict, options: [.prettyPrinted]) else { return }
    _ = writeAtomicPrivateFile(data: out, to: cfgPath)
}

struct MacLogLine: Identifiable, Equatable {
    let id: String
    let text: String
}

let MAC_BLE_MAX_PAYLOAD_BYTES: Int64 = 16 * 1024 * 1024
private let MAC_MIN_USABLE_BLE_RSSI = -104
private let MAC_UNKNOWN_BLE_RSSI = -127

struct MacUsbDisconnectFallback: Equatable {
    let peer: MacDiscoveredPeer
    let message: String
    let canSwitchToLan: Bool
    let canSwitchToP2p: Bool
}

extension MacTransferProtocol {
    var defaultSpeedBadge: String {
        switch self {
        case .usb: return "Wired · Up to 5 Gbps"
        case .lan: return "5 GHz LAN · Up to 1 Gbps"
        case .p2p: return "Direct 5 GHz · ~800 Mbps"
        case .ble: return "Short Range · Small Files"
        case .localSend: return "LAN HTTP(S) · v2"
        case .quickShare: return "UKEY2 + PIN · LAN"
        }
    }
}

func defaultProbingMacProtocolOptions(for peer: MacDiscoveredPeer? = nil) -> [MacProtocolOption] {
    let protos: [MacTransferProtocol]
    switch peer?.protocolFamily {
    case .localSend:
        protos = [.localSend]
    case .quickShare:
        protos = [.quickShare]
    case .glideDrop, .none:
        protos = [.usb, .lan, .p2p, .ble]
    }
    return protos.map { proto in
        MacProtocolOption(
            protocolKind: proto,
            status: .probing,
            recommended: false,
            speedBadge: proto.defaultSpeedBadge
        )
    }
}

func rankMacProtocolOptions(_ items: [MacProtocolOption]) -> [MacProtocolOption] {
    guard !items.isEmpty else { return [] }
    func statusOrder(_ s: MacProtocolStatus) -> Int {
        switch s {
        case .available: return 0
        case .probing: return 1
        case .unavailable: return 2
        }
    }
    func protoOrder(_ p: MacTransferProtocol) -> Int {
        switch p {
        case .usb: return 0
        case .lan: return 1
        case .p2p: return 2
        case .ble: return 3
        case .localSend: return 4
        case .quickShare: return 5
        }
    }
    let sorted = items.sorted {
        let s0 = statusOrder($0.status)
        let s1 = statusOrder($1.status)
        if s0 != s1 { return s0 < s1 }
        return protoOrder($0.protocolKind) < protoOrder($1.protocolKind)
    }
    return sorted.enumerated().map { idx, opt in
        let rec = (idx == 0 && opt.status == .available)
        return MacProtocolOption(
            protocolKind: opt.protocolKind,
            status: opt.status,
            recommended: rec,
            speedBadge: opt.speedBadge.isEmpty ? opt.protocolKind.defaultSpeedBadge : opt.speedBadge,
            detail: opt.detail,
            unavailableReason: opt.unavailableReason
        )
    }
}

func localLanIpv4Subnets() -> [(ip: UInt32, mask: UInt32)] {
    var result: [(ip: UInt32, mask: UInt32)] = []
    var ifaddr: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return result }
    defer { freeifaddrs(ifaddr) }
    for ptr in sequence(first: first, next: { $0.pointee.ifa_next }) {
        let flags = Int32(ptr.pointee.ifa_flags)
        guard (flags & (IFF_UP | IFF_RUNNING | IFF_LOOPBACK)) == (IFF_UP | IFF_RUNNING),
              let sa = ptr.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET),
              let maskSa = ptr.pointee.ifa_netmask, maskSa.pointee.sa_family == UInt8(AF_INET) else {
            continue
        }
        let addrVal = UInt32(bigEndian: sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr.s_addr })
        let maskVal = UInt32(bigEndian: maskSa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr.s_addr })
        if (addrVal & 0xFF00_0000) == 0x7F00_0000 || (addrVal & 0xFFFF_0000) == 0xA9FE_0000 || maskVal == 0 {
            continue
        }
        result.append((addrVal, maskVal))
    }
    return result
}

func localLanIpv4Addresses() -> Set<String> {
    var result = Set<String>()
    var ifaddr: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return result }
    defer { freeifaddrs(ifaddr) }
    for ptr in sequence(first: first, next: { $0.pointee.ifa_next }) {
        let flags = Int32(ptr.pointee.ifa_flags)
        guard (flags & (IFF_UP | IFF_RUNNING | IFF_LOOPBACK)) == (IFF_UP | IFF_RUNNING),
              let sa = ptr.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) else {
            continue
        }
        let addrVal = UInt32(bigEndian: sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr.s_addr })
        if (addrVal & 0xFF00_0000) == 0x7F00_0000 || (addrVal & 0xFFFF_0000) == 0xA9FE_0000 {
            continue
        }
        let ip = formatIpv4Address(addrVal)
        if !ip.isEmpty {
            result.insert(ip)
        }
    }
    return result
}

func isSelfInteropHost(_ host: String, localIps: Set<String> = localLanIpv4Addresses()) -> Bool {
    let clean = host.trimmingCharacters(in: .whitespacesAndNewlines)
    if clean.isEmpty { return false }
    if clean == "127.0.0.1" || clean.hasPrefix("127.") || clean == "::1" || clean.lowercased() == "localhost" {
        return true
    }
    return localIps.contains(clean)
}

func stripBonjourConflictSuffix(_ name: String) -> String {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    guard let range = trimmed.range(of: #"\s+\(\d+\)$"#, options: .regularExpression) else {
        return trimmed
    }
    return String(trimmed[..<range.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
}

func isSelfBonjourServiceName(_ serviceName: String, selfId: String?) -> Bool {
    guard let rawSelf = selfId?.trimmingCharacters(in: .whitespacesAndNewlines), !rawSelf.isEmpty else {
        return false
    }
    let cleanSvc = serviceName.trimmingCharacters(in: .whitespacesAndNewlines)
    if cleanSvc == rawSelf { return true }
    if cleanSvc.hasPrefix("\(rawSelf) (") { return true }
    return stripBonjourConflictSuffix(cleanSvc) == rawSelf
}

func isIpInLocalLanSubnets(_ host: String, subnets: [(ip: UInt32, mask: UInt32)] = localLanIpv4Subnets()) -> Bool {
    guard let target = parseIpv4Address(host) else { return false }
    if (target & 0xFF00_0000) == 0x7F00_0000 { return true }
    return subnets.contains { (target & $0.mask) == ($0.ip & $0.mask) }
}

func isValidAdbSerial(_ serial: String) -> Bool {
    guard !serial.isEmpty, serial.count <= 128 else { return false }
    return serial.unicodeScalars.allSatisfy { scalar in
        let v = scalar.value
        return (v >= 0x41 && v <= 0x5A)
            || (v >= 0x61 && v <= 0x7A)
            || (v >= 0x30 && v <= 0x39)
            || v == 0x2E || v == 0x5F || v == 0x3A || v == 0x2D
    }
}

private let adbBinaryCacheLock = NSLock()
private var cachedAdbBinary: (envKey: String, path: String?, checkedAt: TimeInterval)? = nil

func findMacAdbBinary() -> String? {
    let env = ProcessInfo.processInfo.environment
    let envKey = [
        env["GLIDEDROP_ADB_BIN"] ?? "",
        env["ANDROID_HOME"] ?? "",
        env["ANDROID_SDK_ROOT"] ?? "",
        env["PATH"] ?? ""
    ].joined(separator: "\0")
    let now = Date().timeIntervalSince1970
    adbBinaryCacheLock.lock()
    if let cached = cachedAdbBinary, cached.envKey == envKey, (now - cached.checkedAt) < 30.0 {
        let p = cached.path
        adbBinaryCacheLock.unlock()
        if let p = p, FileManager.default.isExecutableFile(atPath: p) {
            return p
        }
        if p == nil { return nil }
    } else {
        adbBinaryCacheLock.unlock()
    }
    let fm = FileManager.default
    var candidates: [String] = []
    if let explicit = env["GLIDEDROP_ADB_BIN"]?.trimmingCharacters(in: .whitespacesAndNewlines), !explicit.isEmpty {
        candidates.append(explicit)
    }
    for key in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        if let sdk = env[key]?.trimmingCharacters(in: .whitespacesAndNewlines), !sdk.isEmpty {
            candidates.append("\(sdk)/platform-tools/adb")
        }
    }
    if let pathVar = env["PATH"] {
        for dir in pathVar.split(separator: ":") {
            candidates.append("\(dir)/adb")
        }
    }
    candidates.append(contentsOf: [
        "/opt/homebrew/bin/adb",
        "/usr/local/bin/adb",
        "/opt/homebrew/share/android-commandlinetools/platform-tools/adb",
        "/usr/bin/adb",
        "/opt/android-sdk/platform-tools/adb",
        NSHomeDirectory() + "/Library/Android/sdk/platform-tools/adb",
        NSHomeDirectory() + "/Android/Sdk/platform-tools/adb",
    ])
    let resolved = candidates.first { fm.isExecutableFile(atPath: $0) }
    adbBinaryCacheLock.lock()
    cachedAdbBinary = (envKey, resolved, now)
    adbBinaryCacheLock.unlock()
    return resolved
}

final class MacProtocolProber {
    private struct CacheEntry {
        let peer: MacDiscoveredPeer
        let payloadBytes: Int64
        let wifiOn: Bool
        let hasFolderItem: Bool
        let localSendEnabled: Bool
        let quickShareEnabled: Bool
        let timestamp: TimeInterval
        let options: [MacProtocolOption]
    }

    private let lock = NSLock()
    private var cache: [String: CacheEntry] = [:]
    private let cacheTtl: TimeInterval = 3.0

    func probe(
        peer: MacDiscoveredPeer,
        payloadBytes: Int64,
        wifiPoweredOn: Bool,
        forceRefresh: Bool = false,
        tcpProbe: @escaping (String, Int, Int) -> Bool = { host, port, ms in
            isTcpPortReachable(host: host, port: port, timeoutMs: ms)
        },
        adbReadyCheck: ((String) -> Bool)? = nil,
        lanSubnetsProvider: @escaping () -> [(ip: UInt32, mask: UInt32)] = localLanIpv4Subnets,
        hasFolderItem: Bool = false,
        localSendEnabled: Bool = true,
        quickShareEnabled: Bool = true,
        completion: @escaping ([MacProtocolOption]) -> Void
    ) {
        let now = Date().timeIntervalSince1970
        if !forceRefresh {
            lock.lock()
            let cached = cache[peer.id]
            lock.unlock()
            if let c = cached,
               c.peer == peer,
               c.payloadBytes == payloadBytes,
               c.wifiOn == wifiPoweredOn,
               c.hasFolderItem == hasFolderItem,
               c.localSendEnabled == localSendEnabled,
               c.quickShareEnabled == quickShareEnabled,
               (now - c.timestamp) >= 0,
               (now - c.timestamp) < cacheTtl {
                completion(c.options)
                return
            }
        }

        DispatchQueue.global(qos: .userInitiated).async {
            if peer.protocolFamily == .localSend {
                let opt = Self.probeLocalSend(
                    peer: peer,
                    hasFolderItem: hasFolderItem,
                    localSendEnabled: localSendEnabled,
                    tcpProbe: tcpProbe,
                    lanSubnetsProvider: lanSubnetsProvider
                )
                let ranked = rankMacProtocolOptions([opt])
                self.storeCache(peer: peer, payloadBytes: payloadBytes, wifiOn: wifiPoweredOn, hasFolderItem: hasFolderItem, localSendEnabled: localSendEnabled, quickShareEnabled: quickShareEnabled, options: ranked)
                completion(ranked)
                return
            }
            if peer.protocolFamily == .quickShare {
                let opt = Self.probeQuickShare(
                    peer: peer,
                    hasFolderItem: hasFolderItem,
                    quickShareEnabled: quickShareEnabled,
                    tcpProbe: tcpProbe,
                    lanSubnetsProvider: lanSubnetsProvider
                )
                let ranked = rankMacProtocolOptions([opt])
                self.storeCache(peer: peer, payloadBytes: payloadBytes, wifiOn: wifiPoweredOn, hasFolderItem: hasFolderItem, localSendEnabled: localSendEnabled, quickShareEnabled: quickShareEnabled, options: ranked)
                completion(ranked)
                return
            }

            let group = DispatchGroup()
            let resLock = NSLock()
            var usbOpt: MacProtocolOption?
            var lanOpt: MacProtocolOption?
            var p2pOpt: MacProtocolOption?
            var bleOpt: MacProtocolOption?

            group.enter()
            DispatchQueue.global(qos: .userInitiated).async {
                let opt = Self.probeUsb(peer: peer, tcpProbe: tcpProbe, adbReadyCheck: adbReadyCheck)
                resLock.lock(); usbOpt = opt; resLock.unlock()
                group.leave()
            }

            group.enter()
            DispatchQueue.global(qos: .userInitiated).async {
                let opt = Self.probeLan(peer: peer, tcpProbe: tcpProbe, lanSubnetsProvider: lanSubnetsProvider)
                resLock.lock(); lanOpt = opt; resLock.unlock()
                group.leave()
            }

            group.enter()
            DispatchQueue.global(qos: .userInitiated).async {
                let opt = Self.probeWifiDirect(peer: peer, wifiPoweredOn: wifiPoweredOn, tcpProbe: tcpProbe)
                resLock.lock(); p2pOpt = opt; resLock.unlock()
                group.leave()
            }

            group.enter()
            DispatchQueue.global(qos: .userInitiated).async {
                let opt = Self.probeBle(peer: peer, payloadBytes: payloadBytes)
                resLock.lock(); bleOpt = opt; resLock.unlock()
                group.leave()
            }

            group.wait()
            let ranked = rankMacProtocolOptions([usbOpt, lanOpt, p2pOpt, bleOpt].compactMap { $0 })
            self.storeCache(peer: peer, payloadBytes: payloadBytes, wifiOn: wifiPoweredOn, hasFolderItem: hasFolderItem, localSendEnabled: localSendEnabled, quickShareEnabled: quickShareEnabled, options: ranked)
            completion(ranked)
        }
    }

    private func storeCache(
        peer: MacDiscoveredPeer,
        payloadBytes: Int64,
        wifiOn: Bool,
        hasFolderItem: Bool,
        localSendEnabled: Bool,
        quickShareEnabled: Bool,
        options: [MacProtocolOption]
    ) {
        lock.lock()
        if cache.count > 128 { cache.removeAll() }
        cache[peer.id] = CacheEntry(
            peer: peer,
            payloadBytes: payloadBytes,
            wifiOn: wifiOn,
            hasFolderItem: hasFolderItem,
            localSendEnabled: localSendEnabled,
            quickShareEnabled: quickShareEnabled,
            timestamp: Date().timeIntervalSince1970,
            options: options
        )
        lock.unlock()
    }

    static func probeLocalSend(
        peer: MacDiscoveredPeer,
        hasFolderItem: Bool,
        localSendEnabled: Bool,
        tcpProbe: (String, Int, Int) -> Bool,
        lanSubnetsProvider: () -> [(ip: UInt32, mask: UInt32)]
    ) -> MacProtocolOption {
        if !localSendEnabled {
            return MacProtocolOption(
                protocolKind: .localSend,
                status: .unavailable,
                speedBadge: MacTransferProtocol.localSend.defaultSpeedBadge,
                unavailableReason: "LocalSend v2 disabled in Settings"
            )
        }
        if hasFolderItem {
            return MacProtocolOption(
                protocolKind: .localSend,
                status: .unavailable,
                speedBadge: MacTransferProtocol.localSend.defaultSpeedBadge,
                unavailableReason: "Folders not supported by LocalSend"
            )
        }
        let subnets = lanSubnetsProvider()
        if subnets.isEmpty {
            return MacProtocolOption(
                protocolKind: .localSend,
                status: .unavailable,
                speedBadge: MacTransferProtocol.localSend.defaultSpeedBadge,
                unavailableReason: "Wi-Fi disconnected"
            )
        }
        let host = peer.lanHost?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let port = peer.localSendPort > 0 ? peer.localSendPort : peer.lanPort
        guard !host.isEmpty && (1...65535).contains(port) else {
            return MacProtocolOption(
                protocolKind: .localSend,
                status: .unavailable,
                speedBadge: MacTransferProtocol.localSend.defaultSpeedBadge,
                unavailableReason: "Device unreachable on local network"
            )
        }
        guard isIpInLocalLanSubnets(host, subnets: subnets) || host == "127.0.0.1" else {
            return MacProtocolOption(
                protocolKind: .localSend,
                status: .unavailable,
                speedBadge: MacTransferProtocol.localSend.defaultSpeedBadge,
                unavailableReason: "Different Wi-Fi network"
            )
        }
        if tcpProbe(host, port, 600) {
            let scheme = peer.localSendHttps ? "HTTPS" : "HTTP"
            return MacProtocolOption(
                protocolKind: .localSend,
                status: .available,
                speedBadge: MacTransferProtocol.localSend.defaultSpeedBadge,
                detail: "\(scheme) · \(host):\(port)"
            )
        }
        return MacProtocolOption(
            protocolKind: .localSend,
            status: .unavailable,
            speedBadge: MacTransferProtocol.localSend.defaultSpeedBadge,
            unavailableReason: "LocalSend endpoint unreachable"
        )
    }

    static func probeQuickShare(
        peer: MacDiscoveredPeer,
        hasFolderItem: Bool,
        quickShareEnabled: Bool,
        tcpProbe: (String, Int, Int) -> Bool,
        lanSubnetsProvider: () -> [(ip: UInt32, mask: UInt32)]
    ) -> MacProtocolOption {
        if !quickShareEnabled {
            return MacProtocolOption(
                protocolKind: .quickShare,
                status: .unavailable,
                speedBadge: MacTransferProtocol.quickShare.defaultSpeedBadge,
                unavailableReason: "Quick Share disabled in Settings"
            )
        }
        if hasFolderItem {
            return MacProtocolOption(
                protocolKind: .quickShare,
                status: .unavailable,
                speedBadge: MacTransferProtocol.quickShare.defaultSpeedBadge,
                unavailableReason: "Folders not supported by Quick Share"
            )
        }
        let subnets = lanSubnetsProvider()
        if subnets.isEmpty {
            return MacProtocolOption(
                protocolKind: .quickShare,
                status: .unavailable,
                speedBadge: MacTransferProtocol.quickShare.defaultSpeedBadge,
                unavailableReason: "Wi-Fi disconnected"
            )
        }
        let host = peer.lanHost?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let port = peer.quickSharePort > 0 ? peer.quickSharePort : peer.lanPort
        guard !host.isEmpty && (1...65535).contains(port) else {
            return MacProtocolOption(
                protocolKind: .quickShare,
                status: .unavailable,
                speedBadge: MacTransferProtocol.quickShare.defaultSpeedBadge,
                unavailableReason: "Device unreachable on local network"
            )
        }
        guard isIpInLocalLanSubnets(host, subnets: subnets) || host == "127.0.0.1" else {
            return MacProtocolOption(
                protocolKind: .quickShare,
                status: .unavailable,
                speedBadge: MacTransferProtocol.quickShare.defaultSpeedBadge,
                unavailableReason: "Different Wi-Fi network"
            )
        }
        if tcpProbe(host, port, 600) {
            return MacProtocolOption(
                protocolKind: .quickShare,
                status: .available,
                speedBadge: MacTransferProtocol.quickShare.defaultSpeedBadge,
                detail: "LAN UKEY2 + 4-digit PIN · \(host):\(port)"
            )
        }
        return MacProtocolOption(
            protocolKind: .quickShare,
            status: .unavailable,
            speedBadge: MacTransferProtocol.quickShare.defaultSpeedBadge,
            unavailableReason: "Quick Share endpoint unreachable"
        )
    }

    static func probeUsb(
        peer: MacDiscoveredPeer,
        tcpProbe: (String, Int, Int) -> Bool,
        adbReadyCheck: ((String) -> Bool)? = nil
    ) -> MacProtocolOption {
        let host = peer.usbHost?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let port = peer.usbPort
        if !host.isEmpty && (1...65535).contains(port) {
            if let serial = peer.usbSerial, !serial.isEmpty {
                guard isValidAdbSerial(serial) else {
                    return MacProtocolOption(
                        protocolKind: .usb,
                        status: .unavailable,
                        speedBadge: MacTransferProtocol.usb.defaultSpeedBadge,
                        unavailableReason: "Invalid USB serial"
                    )
                }
                let isReady: Bool
                if let customCheck = adbReadyCheck {
                    isReady = customCheck(serial)
                } else if let adb = findMacAdbBinary() {
                    let (rc, out) = runProcessCapture(adb, ["-s", serial, "get-state"])
                    isReady = (rc == 0 && out.trimmingCharacters(in: .whitespacesAndNewlines) == "device")
                } else {
                    isReady = tcpProbe(host, port, 150)
                }
                if isReady {
                    return MacProtocolOption(
                        protocolKind: .usb,
                        status: .available,
                        speedBadge: MacTransferProtocol.usb.defaultSpeedBadge,
                        detail: "ADB tunnel (\(serial))"
                    )
                }
            }
            if tcpProbe(host, port, 150) {
                let detail = peer.usbInterface.map { "USB link (\($0))" } ?? "\(host):\(port)"
                return MacProtocolOption(
                    protocolKind: .usb,
                    status: .available,
                    speedBadge: MacTransferProtocol.usb.defaultSpeedBadge,
                    detail: detail
                )
            }
            return MacProtocolOption(
                protocolKind: .usb,
                status: .unavailable,
                speedBadge: MacTransferProtocol.usb.defaultSpeedBadge,
                unavailableReason: peer.usbBlockedHint ?? "USB endpoint unreachable"
            )
        }
        let reason: String
        if let hint = peer.usbBlockedHint, !hint.isEmpty {
            reason = hint
        } else if peer.usbSerial != nil || peer.usbInterface != nil {
            reason = "Unlock phone or enable USB debugging"
        } else {
            reason = "No USB cable detected"
        }
        return MacProtocolOption(
            protocolKind: .usb,
            status: .unavailable,
            speedBadge: MacTransferProtocol.usb.defaultSpeedBadge,
            unavailableReason: reason
        )
    }

    static func probeLan(
        peer: MacDiscoveredPeer,
        tcpProbe: (String, Int, Int) -> Bool,
        lanSubnetsProvider: () -> [(ip: UInt32, mask: UInt32)]
    ) -> MacProtocolOption {
        let subnets = lanSubnetsProvider()
        if subnets.isEmpty {
            return MacProtocolOption(
                protocolKind: .lan,
                status: .unavailable,
                speedBadge: MacTransferProtocol.lan.defaultSpeedBadge,
                unavailableReason: "Wi-Fi disconnected"
            )
        }
        let host = peer.lanHost?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let port = peer.lanPort
        guard !host.isEmpty && (1...65535).contains(port) else {
            return MacProtocolOption(
                protocolKind: .lan,
                status: .unavailable,
                speedBadge: MacTransferProtocol.lan.defaultSpeedBadge,
                unavailableReason: "Device unreachable on local network"
            )
        }
        guard isIpInLocalLanSubnets(host, subnets: subnets) else {
            return MacProtocolOption(
                protocolKind: .lan,
                status: .unavailable,
                speedBadge: MacTransferProtocol.lan.defaultSpeedBadge,
                unavailableReason: "Different Wi-Fi network"
            )
        }
        if tcpProbe(host, port, 600) {
            let via = peer.lanDiscoveredVia.trimmingCharacters(in: .whitespacesAndNewlines)
            let detail = via.isEmpty ? "\(host):\(port)" : "\(via) · \(host):\(port)"
            return MacProtocolOption(
                protocolKind: .lan,
                status: .available,
                speedBadge: MacTransferProtocol.lan.defaultSpeedBadge,
                detail: detail
            )
        }
        return MacProtocolOption(
            protocolKind: .lan,
            status: .unavailable,
            speedBadge: MacTransferProtocol.lan.defaultSpeedBadge,
            unavailableReason: "Device unreachable on local network"
        )
    }

    static func probeWifiDirect(
        peer: MacDiscoveredPeer,
        wifiPoweredOn: Bool,
        tcpProbe: (String, Int, Int) -> Bool
    ) -> MacProtocolOption {
        if !wifiPoweredOn {
            return MacProtocolOption(
                protocolKind: .p2p,
                status: .unavailable,
                speedBadge: MacTransferProtocol.p2p.defaultSpeedBadge,
                unavailableReason: "Turn on Mac Wi-Fi for Direct 5 GHz"
            )
        }
        if !peer.p2pCapable {
            return MacProtocolOption(
                protocolKind: .p2p,
                status: .unavailable,
                speedBadge: MacTransferProtocol.p2p.defaultSpeedBadge,
                unavailableReason: "Not supported between these devices"
            )
        }
        let hasBleRange = peer.psm > 0 && (peer.rssi >= MAC_MIN_USABLE_BLE_RSSI || peer.rssi == MAC_UNKNOWN_BLE_RSSI)
        if peer.blePeerId != nil || peer.platform?.lowercased() == "android" {
            if !hasBleRange {
                return MacProtocolOption(
                    protocolKind: .p2p,
                    status: .unavailable,
                    speedBadge: MacTransferProtocol.p2p.defaultSpeedBadge,
                    unavailableReason: "Device out of Bluetooth range"
                )
            }
            let detail = peer.rssi > MAC_UNKNOWN_BLE_RSSI ? "5 GHz Direct · \(peer.rssi) dBm" : "BLE-assisted 5 GHz Direct"
            return MacProtocolOption(
                protocolKind: .p2p,
                status: .available,
                speedBadge: MacTransferProtocol.p2p.defaultSpeedBadge,
                detail: detail
            )
        }
        if let host = peer.lanHost, !host.isEmpty, (1...65535).contains(peer.lanPort), tcpProbe(host, peer.lanPort, 200) {
            return MacProtocolOption(
                protocolKind: .p2p,
                status: .available,
                speedBadge: MacTransferProtocol.p2p.defaultSpeedBadge,
                detail: "5 GHz SoftAP Direct"
            )
        }
        return MacProtocolOption(
            protocolKind: .p2p,
            status: .unavailable,
            speedBadge: MacTransferProtocol.p2p.defaultSpeedBadge,
            unavailableReason: "Device out of Bluetooth range"
        )
    }

    static func probeBle(peer: MacDiscoveredPeer, payloadBytes: Int64) -> MacProtocolOption {
        if payloadBytes > MAC_BLE_MAX_PAYLOAD_BYTES {
            return MacProtocolOption(
                protocolKind: .ble,
                status: .unavailable,
                speedBadge: MacTransferProtocol.ble.defaultSpeedBadge,
                unavailableReason: "Files too large for Bluetooth"
            )
        }
        let rssiOk = peer.rssi >= MAC_MIN_USABLE_BLE_RSSI || peer.rssi == MAC_UNKNOWN_BLE_RSSI
        if peer.psm <= 0 || !rssiOk {
            return MacProtocolOption(
                protocolKind: .ble,
                status: .unavailable,
                speedBadge: MacTransferProtocol.ble.defaultSpeedBadge,
                unavailableReason: "Bluetooth off or out of range"
            )
        }
        let detail = peer.rssi > MAC_UNKNOWN_BLE_RSSI ? "PSM \(peer.psm) · \(peer.rssi) dBm" : "PSM \(peer.psm)"
        return MacProtocolOption(
            protocolKind: .ble,
            status: .available,
            speedBadge: MacTransferProtocol.ble.defaultSpeedBadge,
            detail: detail
        )
    }
}

struct QuickShareEndpointInfo {
    let version: UInt8
    let visibility: UInt8
    let deviceType: UInt8
    let deviceName: String?

    static func decodeTxtN(_ data: Data) -> QuickShareEndpointInfo? {
        if let str = String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
           !str.isEmpty {
            if RustCoreFfi.shared.isLoaded,
               let dict = RustCoreFfi.shared.decodeQuickShareTxtN(str) {
                let rawVis = (dict["visibility"] as? NSNumber)?.uint8Value ?? 1
                let rawDt = (dict["device_type"] as? NSNumber)?.uint8Value ?? 0
                let rawName = (dict["device_name"] as? String).map { sanitizeHistoryField($0).trimmingCharacters(in: .whitespacesAndNewlines) }
                return QuickShareEndpointInfo(version: 0, visibility: rawVis, deviceType: rawDt, deviceName: rawName?.isEmpty == false ? rawName : nil)
            }
            if let decoded = decodeBase64Url(str), decoded.count >= 17 {
                return decodeBytes(decoded)
            }
        }
        if data.count >= 17 {
            return decodeBytes(data)
        }
        return nil
    }

    static func decodeBase64Url(_ raw: String) -> Data? {
        var s = raw
            .replacingOccurrences(of: "-", with: "+")
            .replacingOccurrences(of: "_", with: "/")
            .trimmingCharacters(in: CharacterSet(charactersIn: "="))
        let rem = s.count % 4
        if rem == 1 { return nil }
        if rem > 0 {
            s.append(String(repeating: "=", count: 4 - rem))
        }
        return Data(base64Encoded: s)
    }

    static func decodeBytes(_ raw: Data) -> QuickShareEndpointInfo? {
        guard raw.count >= 17 else { return nil }
        if RustCoreFfi.shared.isLoaded,
           let dict = RustCoreFfi.shared.decodeQuickShareBytes(raw) {
            let bytes = [UInt8](raw)
            let version = (bytes[0] >> 5) & 0x07
            let rawVis = (dict["visibility"] as? NSNumber)?.uint8Value ?? 1
            let rawDt = (dict["device_type"] as? NSNumber)?.uint8Value ?? 0
            let rawName = (dict["device_name"] as? String).map { sanitizeHistoryField($0).trimmingCharacters(in: .whitespacesAndNewlines) }
            return QuickShareEndpointInfo(version: version, visibility: rawVis, deviceType: rawDt, deviceName: rawName?.isEmpty == false ? rawName : nil)
        }
        let bytes = [UInt8](raw)
        let flags = bytes[0]
        let version = (flags >> 5) & 0x07
        let visibility = (flags >> 4) & 0x01
        let deviceType = (flags >> 1) & 0x07
        var name: String? = nil
        if bytes.count > 17 {
            let nameLen = Int(bytes[17])
            let end = 18 + nameLen
            if end <= bytes.count, let s = String(bytes: bytes[18..<end], encoding: .utf8) {
                let clean = sanitizeHistoryField(s).trimmingCharacters(in: .whitespacesAndNewlines)
                if !clean.isEmpty { name = clean }
            }
        }
        return QuickShareEndpointInfo(version: version, visibility: visibility, deviceType: deviceType, deviceName: name)
    }

    var isPublicVisible: Bool {
        guard visibility == 0, let name = deviceName?.trimmingCharacters(in: .whitespacesAndNewlines) else {
            return false
        }
        return !name.isEmpty
    }
}

final class InteropBridgeManager: NSObject, NetServiceBrowserDelegate, NetServiceDelegate {
    static let shared = InteropBridgeManager()

    var onPeersChanged: (() -> Void)?
    var onIncomingAsk: ((MacPendingAsk) -> Void)?
    var onProgress: ((MacLiveProgress?) -> Void)?
    var onStatusUpdate: ((String) -> Void)?
    var onReceivedText: ((String, String) -> Void)?
    var onTransferComplete: (() -> Void)?
    var onTransferCompleteItems: ((String, String, [String], [String]) -> Void)?

    private let stateLock = NSLock()
    private let processQueue = DispatchQueue(label: "io.github.jakharamit44.glidedrop.interop", qos: .userInitiated)

    private var activeVisible = false
    private var activeDeviceName = ""
    private var activeLocalSend = false
    private var activeQuickShare = false
    private var activeLocalSendPin = ""
    private var syncGeneration = 0

    private var serveProcess: Process? = nil
    private var serveStdin: FileHandle? = nil
    private var ffiServeHandle: Int64 = 0
    private var selfLocalSendFingerprint: String? = nil
    private var selfQuickShareEndpointId: String? = nil

    private var lsBrowser: NetServiceBrowser? = nil
    private var qsBrowser: NetServiceBrowser? = nil
    private var lsPublisher: NetService? = nil
    private var qsPublisher: NetService? = nil
    private var resolvingServices: Set<NetService> = []
    private var servicePeerMap: [ObjectIdentifier: String] = [:]

    private var interopPeers: [String: MacDiscoveredPeer] = [:]
    private var activeSessions: [String: (sender: String, proto: String, totalBytes: Int64, fileCount: Int)] = [:]
    private var sessionSpeedState: [String: InteropSpeedState] = [:]
    private var sessionReceivedFiles: [String: [String]] = [:]
    private var sessionReceivedTexts: [String: [String]] = [:]

    private override init() {
        super.init()
    }

    func currentPeers(localSendEnabled: Bool, quickShareEnabled: Bool, now: TimeInterval = Date().timeIntervalSince1970) -> [MacDiscoveredPeer] {
        stateLock.lock()
        defer { stateLock.unlock() }
        var kept: [String: MacDiscoveredPeer] = [:]
        var result: [MacDiscoveredPeer] = []
        for (k, peer) in interopPeers {
            let ttl: TimeInterval = 45.0
            if now - peer.lastSeen <= ttl {
                kept[k] = peer
                if peer.protocolFamily == .localSend && localSendEnabled {
                    result.append(peer)
                } else if peer.protocolFamily == .quickShare && quickShareEnabled {
                    result.append(peer)
                }
            }
        }
        interopPeers = kept
        return result
    }

    func sync(visible: Bool, deviceName: String, localSendEnabled: Bool, quickShareEnabled: Bool, localSendPin: String = "") {
        let cleanName = deviceName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? (Host.current().localizedName ?? "MacBook Pro")
            : deviceName.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanPin = localSendPin.trimmingCharacters(in: .whitespacesAndNewlines)

        stateLock.lock()
        let unchanged = (activeVisible == visible)
            && (activeDeviceName == cleanName)
            && (activeLocalSend == localSendEnabled)
            && (activeQuickShare == quickShareEnabled)
            && (activeLocalSendPin == cleanPin)
            && (!visible || (!localSendEnabled && !quickShareEnabled) || (serveProcess?.isRunning == true))
        if unchanged {
            stateLock.unlock()
            return
        }
        activeVisible = visible
        activeDeviceName = cleanName
        activeLocalSend = localSendEnabled
        activeQuickShare = quickShareEnabled
        activeLocalSendPin = cleanPin
        syncGeneration += 1
        let gen = syncGeneration
        if !visible || (!localSendEnabled && !quickShareEnabled) {
            interopPeers.removeAll()
        } else {
            if !localSendEnabled {
                interopPeers = interopPeers.filter { $0.value.protocolFamily != .localSend }
            }
            if !quickShareEnabled {
                interopPeers = interopPeers.filter { $0.value.protocolFamily != .quickShare }
            }
        }
        stateLock.unlock()

        DispatchQueue.main.async { [weak self] in
            self?.syncMdnsBrowsers(visible: visible, localSendEnabled: localSendEnabled, quickShareEnabled: quickShareEnabled)
        }

        processQueue.async { [weak self] in
            self?.restartServeProcess(visible: visible, deviceName: cleanName, localSendEnabled: localSendEnabled, quickShareEnabled: quickShareEnabled, localSendPin: cleanPin, gen: gen)
        }
    }

    func rescan() {
        stateLock.lock()
        let visible = activeVisible
        let ls = activeLocalSend
        let qs = activeQuickShare
        let alias = activeDeviceName
        stateLock.unlock()

        guard visible && (ls || qs) else { return }

        DispatchQueue.main.async { [weak self] in
            self?.syncMdnsBrowsers(visible: false, localSendEnabled: false, quickShareEnabled: false)
            self?.syncMdnsBrowsers(visible: true, localSendEnabled: ls, quickShareEnabled: qs)
        }

        if ls {
            let effAlias = alias.isEmpty ? "GlideDrop" : alias
            if RustCoreFfi.shared.isLoaded {
                DispatchQueue.global(qos: .utility).async { [weak self] in
                    _ = RustCoreFfi.shared.localsendDiscover(timeoutMs: 1500, alias: effAlias) { jsonLine in
                        if let lineData = jsonLine.data(using: .utf8),
                           let obj = (try? JSONSerialization.jsonObject(with: lineData)) as? [String: Any] {
                            self?.handleServeJsonEvent(obj)
                        }
                    }
                }
            } else if let rustBin = resolveTransportBinaryPath() {
                DispatchQueue.global(qos: .utility).async { [weak self] in
                    let p = Process()
                    p.executableURL = URL(fileURLWithPath: rustBin)
                    p.arguments = ["localsend-discover", "--timeout-ms", "1500", "--alias", effAlias]
                    let pipe = Pipe()
                    p.standardOutput = pipe
                    p.standardError = FileHandle.nullDevice
                    guard (try? p.run()) != nil else {
                        try? pipe.fileHandleForWriting.close()
                        try? pipe.fileHandleForReading.close()
                        return
                    }
                    try? pipe.fileHandleForWriting.close()
                    let data = pipe.fileHandleForReading.readDataToEndOfFile()
                    try? pipe.fileHandleForReading.close()
                    p.waitUntilExit()
                    guard let text = String(data: data, encoding: .utf8) else { return }
                    for line in text.split(separator: "\n") {
                        if let lineData = line.data(using: .utf8),
                           let obj = (try? JSONSerialization.jsonObject(with: lineData)) as? [String: Any] {
                            self?.handleServeJsonEvent(obj)
                        }
                    }
                }
            }
        }
    }

    func submitDecision(id: String, accept: Bool) {
        processQueue.async { [weak self] in
            guard let self = self else { return }
            self.stateLock.lock()
            let ffiHandle = self.ffiServeHandle
            let handle = self.serveStdin
            self.stateLock.unlock()
            if ffiHandle > 0 {
                RustCoreFfi.shared.interopServeDecision(handle: ffiHandle, sessionId: id, accept: accept)
                return
            }
            guard let handle = handle else { return }
            let payload: [String: Any] = ["id": id, "accept": accept]
            guard var data = try? JSONSerialization.data(withJSONObject: payload) else { return }
            data.append(0x0A)
            try? handle.write(contentsOf: data)
        }
    }

    @discardableResult
    func cancelActiveTransfers() -> Bool {
        stateLock.lock()
        let ffiHandle = ffiServeHandle
        let stdinHandle = serveStdin
        let pendingIds = Array(activeSessions.keys)
        activeSessions.removeAll()
        sessionSpeedState.removeAll()
        sessionReceivedFiles.removeAll()
        sessionReceivedTexts.removeAll()
        stateLock.unlock()

        var sent = !pendingIds.isEmpty
        if ffiHandle > 0 {
            let rc = RustCoreFfi.shared.interopServeCancel(handle: ffiHandle)
            if rc >= 0 {
                sent = true
            }
            for sid in pendingIds {
                RustCoreFfi.shared.interopServeDecision(handle: ffiHandle, sessionId: sid, accept: false)
            }
        } else if let stdinHandle = stdinHandle {
            let payload = Data("{\"cmd\":\"cancel\"}\n".utf8)
            if (try? stdinHandle.write(contentsOf: payload)) != nil {
                sent = true
            }
        }

        DispatchQueue.main.async { [weak self] in
            self?.onProgress?(nil)
        }
        return sent
    }

    func stop() {
        stateLock.lock()
        activeVisible = false
        activeLocalSend = false
        activeQuickShare = false
        syncGeneration += 1
        let oldFfi = ffiServeHandle
        ffiServeHandle = 0
        let proc = serveProcess
        serveProcess = nil
        serveStdin = nil
        interopPeers.removeAll()
        activeSessions.removeAll()
        sessionSpeedState.removeAll()
        sessionReceivedFiles.removeAll()
        sessionReceivedTexts.removeAll()
        stateLock.unlock()

        if oldFfi > 0 {
            RustCoreFfi.shared.interopServeStop(handle: oldFfi)
        }
        if let p = proc, p.isRunning {
            p.terminate()
        }
        let stopMdns = { [weak self] in
            self?.stopPublishers()
            self?.syncMdnsBrowsers(visible: false, localSendEnabled: false, quickShareEnabled: false)
        }
        if Thread.isMainThread {
            stopMdns()
        } else {
            DispatchQueue.main.async(execute: stopMdns)
        }
    }

    private func restartServeProcess(visible: Bool, deviceName: String, localSendEnabled: Bool, quickShareEnabled: Bool, localSendPin: String, gen: Int) {
        stateLock.lock()
        let oldFfi = ffiServeHandle
        ffiServeHandle = 0
        let oldProc = serveProcess
        serveProcess = nil
        serveStdin = nil
        selfLocalSendFingerprint = nil
        selfQuickShareEndpointId = nil
        stateLock.unlock()

        if oldFfi > 0 {
            RustCoreFfi.shared.interopServeStop(handle: oldFfi)
        }
        if let old = oldProc, old.isRunning {
            old.terminate()
            old.waitUntilExit()
        }
        DispatchQueue.main.async { [weak self] in
            self?.stopPublishers()
        }

        guard visible && (localSendEnabled || quickShareEnabled) else { return }
        let downloadsDir = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads").path
        if RustCoreFfi.shared.isLoaded {
            var cfg: [String: Any] = [
                "alias": deviceName,
                "downloads": downloadsDir,
                "enable_localsend": localSendEnabled,
                "enable_quickshare": quickShareEnabled,
            ]
            if localSendEnabled && !localSendPin.isEmpty {
                cfg["localsend_pin"] = localSendPin
            }
            if let cfgData = try? JSONSerialization.data(withJSONObject: cfg),
               let cfgJson = String(data: cfgData, encoding: .utf8) {
                let handle = RustCoreFfi.shared.interopServeStart(configJson: cfgJson) { [weak self] jsonLine in
                    if let lineData = jsonLine.data(using: .utf8),
                       let obj = (try? JSONSerialization.jsonObject(with: lineData)) as? [String: Any] {
                        self?.handleServeJsonEvent(obj)
                    }
                }
                if handle > 0 {
                    stateLock.lock()
                    if syncGeneration != gen {
                        stateLock.unlock()
                        RustCoreFfi.shared.interopServeStop(handle: handle)
                        return
                    }
                    ffiServeHandle = handle
                    stateLock.unlock()
                    return
                }
            }
        }
        guard let rustBin = resolveTransportBinaryPath() else { return }
        var args = ["interop-serve", "--alias", deviceName, "--downloads", downloadsDir]
        if !localSendEnabled { args.append("--no-localsend") }
        if !quickShareEnabled { args.append("--no-quickshare") }

        let p = Process()
        p.executableURL = URL(fileURLWithPath: rustBin)
        p.arguments = args
        var procEnv = ProcessInfo.processInfo.environment
        if localSendEnabled && !localSendPin.isEmpty {
            procEnv["GLIDEDROP_LOCALSEND_PIN"] = localSendPin
        } else {
            procEnv.removeValue(forKey: "GLIDEDROP_LOCALSEND_PIN")
        }
        p.environment = procEnv
        let stdinPipe = Pipe()
        let stdoutPipe = Pipe()
        let stderrPipe = Pipe()
        p.standardInput = stdinPipe
        p.standardOutput = stdoutPipe
        p.standardError = stderrPipe

        do {
            try p.run()
        } catch {
            try? stdinPipe.fileHandleForWriting.close()
            try? stdinPipe.fileHandleForReading.close()
            try? stdoutPipe.fileHandleForWriting.close()
            try? stdoutPipe.fileHandleForReading.close()
            try? stderrPipe.fileHandleForWriting.close()
            try? stderrPipe.fileHandleForReading.close()
            return
        }
        try? stdinPipe.fileHandleForReading.close()
        try? stdoutPipe.fileHandleForWriting.close()
        try? stderrPipe.fileHandleForWriting.close()

        stateLock.lock()
        if syncGeneration != gen {
            stateLock.unlock()
            p.terminate()
            try? stdinPipe.fileHandleForWriting.close()
            try? stdoutPipe.fileHandleForReading.close()
            try? stderrPipe.fileHandleForReading.close()
            return
        }
        serveProcess = p
        serveStdin = stdinPipe.fileHandleForWriting
        stateLock.unlock()

        let readHandle = stdoutPipe.fileHandleForReading
        DispatchQueue.global(qos: .utility).async { [weak self] in
            var buffer = Data()
            while true {
                let chunk = readHandle.availableData
                if chunk.isEmpty { break }
                buffer.append(chunk)
                while let nlRange = buffer.firstRange(of: Data([0x0A])) {
                    let lineData = buffer.subdata(in: 0..<nlRange.lowerBound)
                    buffer.removeSubrange(0..<nlRange.upperBound)
                    if !lineData.isEmpty,
                       let obj = (try? JSONSerialization.jsonObject(with: lineData)) as? [String: Any] {
                        self?.handleServeJsonEvent(obj)
                    }
                }
            }
            try? readHandle.close()
            try? stderrPipe.fileHandleForReading.close()
            p.waitUntilExit()
        }
    }

    func handleServeJsonEvent(_ obj: [String: Any]) {
        guard let event = obj["event"] as? String else { return }
        let proto = (obj["protocol"] as? String)?.lowercased() ?? ""

        switch event {
        case "listening":
            let port = (obj["port"] as? NSNumber)?.intValue ?? 0
            let alias = (obj["alias"] as? String) ?? "GlideDrop"
            if proto == "localsend", let fp = obj["fingerprint"] as? String, !fp.isEmpty {
                stateLock.lock()
                selfLocalSendFingerprint = fp
                stateLock.unlock()
                if (1...65535).contains(port) {
                    DispatchQueue.main.async { [weak self] in
                        self?.publishLocalSendService(alias: alias, port: port, fingerprint: fp)
                    }
                }
            } else if proto == "quickshare",
                      let epId = obj["endpoint_id"] as? String, !epId.isEmpty,
                      let txtN = obj["txt_n"] as? String, !txtN.isEmpty {
                stateLock.lock()
                selfQuickShareEndpointId = epId
                stateLock.unlock()
                if (1...65535).contains(port) {
                    DispatchQueue.main.async { [weak self] in
                        self?.publishQuickShareService(endpointId: epId, port: port, txtN: txtN)
                    }
                }
            }

        case "peer":
            guard proto == "localsend" else { return }
            let host = (obj["host"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let port = (obj["port"] as? NSNumber)?.intValue ?? 0
            guard !host.isEmpty, (1...65535).contains(port) else { return }
            let fp = (obj["fingerprint"] as? String) ?? (obj["id"] as? String) ?? ""
            stateLock.lock()
            let isSelfFp = !fp.isEmpty && fp == selfLocalSendFingerprint
            stateLock.unlock()
            if isSelfFp || isSelfInteropHost(host) { return }

            let rawAlias = (obj["alias"] as? String) ?? "LocalSend Device"
            let cleanName = sanitizeHistoryField(rawAlias)
            let resolvedName = cleanName.isEmpty ? "LocalSend Device" : cleanName
            let https = (obj["https"] as? Bool) ?? true
            let devType = (obj["device_type"] as? String)?.lowercased()
            let devModel = (obj["device_model"] as? String)?.lowercased()
            let platform: String? = (devType == "mobile" || devModel?.contains("android") == true) ? "Android" : nil
            let normName = normalizePeerMergeName(resolvedName)
            let stableKey = !fp.isEmpty ? fp : (!isGenericPeerMergeName(normName) ? "name:\(normName)" : "\(host):\(port)")
            let peerId = "localsend-\(stableKey)"
            let peer = MacDiscoveredPeer(
                id: peerId,
                name: resolvedName,
                transport: "LocalSend • \(https ? "HTTPS" : "HTTP")",
                address: "\(host):\(port)",
                psm: 0,
                rssi: -45,
                lastSeen: Date().timeIntervalSince1970,
                lanHost: host,
                lanPort: port,
                lanDiscoveredVia: "LocalSend",
                tlsFingerprint: fp.isEmpty ? nil : fp,
                platform: platform,
                p2pCapable: false,
                protocolFamily: .localSend,
                interopBadge: "LocalSend",
                localSendPort: port,
                localSendHttps: https,
                localSendFingerprint: fp.isEmpty ? nil : fp
            )
            upsertInteropPeer(peer)

        case "incoming_request":
            guard let reqId = obj["id"] as? String, !reqId.isEmpty else { return }
            let sender = sanitizeHistoryField((obj["sender"] as? String) ?? "Nearby Device")
            let totalBytes = (obj["total_bytes"] as? NSNumber)?.int64Value ?? 0
            let rawPin = (obj["pin"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            let pin = (rawPin?.isEmpty == false) ? rawPin : nil
            let filesArr = (obj["files"] as? [[String: Any]]) ?? []
            var fileNames: [String] = filesArr.compactMap { $0["name"] as? String }.filter { !$0.isEmpty }
            if fileNames.isEmpty {
                let summary = (obj["summary"] as? String) ?? "Incoming Item"
                fileNames = [summary]
            }
            if let previewText = obj["text"] as? String, !previewText.isEmpty,
               fileNames.count == 1 && (fileNames[0] == "message.txt" || fileNames[0] == "text") {
                fileNames = ["Text: \(String(previewText.prefix(80)))"]
            }
            let protoLabel = (proto == "quickshare") ? "Quick Share" : "LocalSend"

            let resolvedSender = sender.isEmpty ? protoLabel : sender
            let now = Date().timeIntervalSince1970
            stateLock.lock()
            activeSessions[reqId] = (sender: resolvedSender, proto: proto, totalBytes: totalBytes, fileCount: max(1, fileNames.count))
            sessionSpeedState[reqId] = InteropSpeedState(startedAt: now, lastAt: now, lastBytes: 0, emaBps: 0)
            refreshInteropPeerLastSeenLocked(proto: proto, sender: resolvedSender, now: now)
            stateLock.unlock()

            if loadMacSettings().autoAccept {
                submitDecision(id: reqId, accept: true)
            } else {
                let ask = MacPendingAsk(
                    id: reqId,
                    senderName: "\(sender.isEmpty ? "Nearby Device" : sender) (\(protoLabel))",
                    fileNames: fileNames,
                    totalBytes: totalBytes,
                    verificationCode: pin,
                    isInterop: true
                )
                DispatchQueue.main.async { [weak self] in
                    self?.onIncomingAsk?(ask)
                }
            }

        case "progress":
            let now = Date().timeIntervalSince1970
            let sid = (obj["id"] as? String) ?? ""
            let fileName = (obj["file"] as? String) ?? "File"
            let fileDone = (obj["bytes_done"] as? NSNumber)?.int64Value ?? 0
            let fileTotal = max(1, (obj["total_bytes"] as? NSNumber)?.int64Value ?? 1)
            let sessDoneRaw = (obj["session_bytes_done"] as? NSNumber)?.int64Value ?? 0
            let sessTotalRaw = (obj["session_total_bytes"] as? NSNumber)?.int64Value ?? 0
            let done = sessDoneRaw > 0 ? sessDoneRaw : fileDone
            let total = max(1, sessTotalRaw > 0 ? sessTotalRaw : fileTotal)
            let pct = min(100, max(0, Int((Double(done) / Double(total)) * 100.0)))
            let speedKey = sid.isEmpty ? proto : sid
            stateLock.lock()
            let sess = activeSessions[sid]
            let sender = sess?.sender ?? (proto == "quickshare" ? "Quick Share" : "LocalSend")
            var spState = sessionSpeedState[speedKey]
            let (speedBps, etaSeconds) = computeInteropSpeedAndEta(state: &spState, now: now, doneBytes: done, totalBytes: total)
            sessionSpeedState[speedKey] = spState
            refreshInteropPeerLastSeenLocked(proto: proto, sender: sender, now: now)
            stateLock.unlock()
            let protoLabel = (proto == "quickshare") ? "Quick Share" : "LocalSend"
            let prog = MacLiveProgress(
                direction: "Receiving",
                fileName: fileName,
                fileCount: sess?.fileCount ?? 1,
                doneBytes: done,
                totalBytes: total,
                speedBps: speedBps,
                etaSeconds: etaSeconds,
                percent: pct,
                phase: "Receiving via \(protoLabel)",
                peerName: sender,
                isConnecting: false
            )
            DispatchQueue.main.async { [weak self] in
                self?.onProgress?(prog)
            }

        case "received_file":
            let sid = (obj["id"] as? String) ?? ""
            let path = (obj["path"] as? String) ?? ""
            let size = (obj["size"] as? NSNumber)?.int64Value ?? 0
            stateLock.lock()
            let sender = activeSessions[sid]?.sender ?? (proto == "quickshare" ? "Quick Share" : "LocalSend")
            if !sid.isEmpty && !path.isEmpty {
                sessionReceivedFiles[sid, default: []].append(path)
            }
            stateLock.unlock()
            if !path.isEmpty {
                appendReceivedLog(kind: "FILE", value: path, sizeBytes: size, direction: "received", peerName: sender)
            }

        case "received_text":
            let sid = (obj["id"] as? String) ?? ""
            let text = (obj["text"] as? String) ?? ""
            stateLock.lock()
            let sender = activeSessions[sid]?.sender ?? (proto == "quickshare" ? "Quick Share" : "LocalSend")
            if !sid.isEmpty && !text.isEmpty {
                sessionReceivedTexts[sid, default: []].append(text)
            }
            stateLock.unlock()
            if !text.isEmpty {
                if let url = parseSafeExternalWebUrl(text) {
                    appendReceivedLog(kind: "URL", value: url.absoluteString, sizeBytes: Int64(text.utf8.count), direction: "received", peerName: sender)
                    DispatchQueue.main.async { [weak self] in
                        self?.onReceivedText?(url.absoluteString, sender)
                        self?.onStatusUpdate?("Received link from \(sender)")
                    }
                } else {
                    appendReceivedLog(kind: "TEXT", value: text, sizeBytes: Int64(text.utf8.count), direction: "received", peerName: sender)
                    DispatchQueue.main.async { [weak self] in
                        self?.onReceivedText?(text, sender)
                        self?.onStatusUpdate?("Received text from \(sender)")
                    }
                }
            }

        case "transfer_complete":
            let sid = (obj["id"] as? String) ?? ""
            let sender = sanitizeHistoryField((obj["sender"] as? String) ?? (proto == "quickshare" ? "Quick Share" : "LocalSend"))
            let filesFromEvt = (obj["files"] as? [String]) ?? []
            let textsFromEvt = (obj["texts"] as? [String]) ?? []
            stateLock.lock()
            activeSessions.removeValue(forKey: sid)
            sessionSpeedState.removeValue(forKey: sid.isEmpty ? proto : sid)
            let trackedFiles = sessionReceivedFiles.removeValue(forKey: sid) ?? []
            let trackedTexts = sessionReceivedTexts.removeValue(forKey: sid) ?? []
            stateLock.unlock()
            let files = filesFromEvt.isEmpty ? trackedFiles : filesFromEvt
            let texts = textsFromEvt.isEmpty ? trackedTexts : textsFromEvt
            playGlassSound()
            let summary: String
            if !files.isEmpty {
                let firstName = URL(fileURLWithPath: files[0]).lastPathComponent
                summary = files.count == 1 ? "Received \(firstName) from \(sender)" : "Received \(files.count) files from \(sender)"
                safeMacNotification(message: summary, title: "GlideDrop from \(sender)")
            } else if !texts.isEmpty {
                summary = "Received text from \(sender)"
                safeMacNotification(message: "Received text message", title: "GlideDrop from \(sender)")
            } else {
                summary = "Transfer complete from \(sender)"
            }
            DispatchQueue.main.async { [weak self] in
                self?.onProgress?(nil)
                self?.onStatusUpdate?(summary)
                self?.onTransferComplete?()
                if !files.isEmpty || !texts.isEmpty {
                    self?.onTransferCompleteItems?(proto, sender, files, texts)
                }
            }

        case "transfer_cancelled":
            let sid = (obj["id"] as? String) ?? ""
            stateLock.lock()
            if !sid.isEmpty {
                activeSessions.removeValue(forKey: sid)
                sessionReceivedFiles.removeValue(forKey: sid)
                sessionReceivedTexts.removeValue(forKey: sid)
            }
            sessionSpeedState.removeValue(forKey: sid.isEmpty ? proto : sid)
            stateLock.unlock()
            DispatchQueue.main.async { [weak self] in
                self?.onProgress?(nil)
                self?.onStatusUpdate?("Transfer cancelled")
            }

        case "transfer_error":
            let sid = (obj["id"] as? String) ?? ""
            let err = (obj["error"] as? String) ?? "Transfer error"
            stateLock.lock()
            if !sid.isEmpty {
                activeSessions.removeValue(forKey: sid)
                sessionReceivedFiles.removeValue(forKey: sid)
                sessionReceivedTexts.removeValue(forKey: sid)
            }
            sessionSpeedState.removeValue(forKey: sid.isEmpty ? proto : sid)
            stateLock.unlock()
            let friendly = friendlyTransferErrorMessage(err, incoming: true)
            DispatchQueue.main.async { [weak self] in
                self?.onProgress?(nil)
                self?.onStatusUpdate?(friendly.isCancelled ? friendly.message : "Transfer failed: \(friendly.message)")
            }

        default:
            break
        }
    }

    private func refreshInteropPeerLastSeenLocked(proto: String, sender: String, now: TimeInterval = Date().timeIntervalSince1970) {
        let targetFamily: MacPeerProtocolFamily
        if proto == "quickshare" {
            targetFamily = .quickShare
        } else if proto == "localsend" {
            targetFamily = .localSend
        } else {
            return
        }
        let senderKey = sender.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let normSender = normalizePeerMergeName(sender)
        guard !senderKey.isEmpty else { return }
        for (k, var peer) in interopPeers where peer.protocolFamily == targetFamily {
            let peerLower = peer.name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if peerLower == senderKey || (!isGenericPeerMergeName(normSender) && normalizePeerMergeName(peer.name) == normSender) {
                peer.lastSeen = now
                interopPeers[k] = peer
            }
        }
    }

    private func upsertInteropPeer(_ peer: MacDiscoveredPeer) {
        stateLock.lock()
        let prev = interopPeers[peer.id]
        interopPeers[peer.id] = peer
        stateLock.unlock()
        if prev != peer {
            DispatchQueue.main.async { [weak self] in
                self?.onPeersChanged?()
            }
        }
    }

    private func syncMdnsBrowsers(visible: Bool, localSendEnabled: Bool, quickShareEnabled: Bool) {
        if visible && localSendEnabled {
            if lsBrowser == nil {
                let b = NetServiceBrowser()
                b.delegate = self
                b.searchForServices(ofType: "_localsend._tcp.", inDomain: "local.")
                lsBrowser = b
            }
        } else {
            lsBrowser?.stop()
            lsBrowser = nil
        }

        if visible && quickShareEnabled {
            if qsBrowser == nil {
                let b = NetServiceBrowser()
                b.delegate = self
                b.searchForServices(ofType: "_FC9F5ED42C8A._tcp.", inDomain: "local.")
                qsBrowser = b
            }
        } else {
            qsBrowser?.stop()
            qsBrowser = nil
        }

        if !visible || (!localSendEnabled && !quickShareEnabled) {
            for svc in resolvingServices { svc.stop() }
            resolvingServices.removeAll()
            servicePeerMap.removeAll()
        }
    }

    private func publishLocalSendService(alias: String, port: Int, fingerprint: String) {
        lsPublisher?.stop()
        let svc = NetService(domain: "local.", type: "_localsend._tcp.", name: alias, port: Int32(port))
        let txt: [String: Data] = [
            "alias": Data(alias.utf8),
            "version": Data("2.1".utf8),
            "deviceModel": Data("macOS".utf8),
            "deviceType": Data("desktop".utf8),
            "fingerprint": Data(fingerprint.utf8),
            "port": Data(String(port).utf8),
            "protocol": Data("https".utf8),
        ]
        svc.setTXTRecord(NetService.data(fromTXTRecord: txt))
        svc.publish()
        lsPublisher = svc
    }

    private func publishQuickShareService(endpointId: String, port: Int, txtN: String) {
        qsPublisher?.stop()
        let svc = NetService(domain: "local.", type: "_FC9F5ED42C8A._tcp.", name: endpointId, port: Int32(port))
        let txt: [String: Data] = ["n": Data(txtN.utf8)]
        svc.setTXTRecord(NetService.data(fromTXTRecord: txt))
        svc.publish()
        qsPublisher = svc
    }

    private func stopPublishers() {
        lsPublisher?.stop()
        lsPublisher = nil
        qsPublisher?.stop()
        qsPublisher = nil
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        service.delegate = self
        resolvingServices.insert(service)
        service.resolve(withTimeout: 5.0)
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didRemove service: NetService, moreComing: Bool) {
        let key = ObjectIdentifier(service)
        resolvingServices.remove(service)
        if let peerId = servicePeerMap.removeValue(forKey: key) {
            stateLock.lock()
            interopPeers.removeValue(forKey: peerId)
            stateLock.unlock()
            onPeersChanged?()
        }
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        let svcType = sender.type.lowercased()
        let txtData = sender.txtRecordData()
        let txtDict = txtData.map { NetService.dictionary(fromTXTRecord: $0) } ?? [:]

        func txtString(_ key: String) -> String? {
            if let d = txtDict[key],
               let s = String(data: d, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
               !s.isEmpty {
                return s
            }
            if let match = txtDict.first(where: { $0.key.caseInsensitiveCompare(key) == .orderedSame }),
               let s = String(data: match.value, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
               !s.isEmpty {
                return s
            }
            return nil
        }

        let resolvedHost = extractIpAddress(from: sender.addresses, txtIpv4: txtString("IPv4"))
        guard let host = resolvedHost, !isSelfInteropHost(host) else { return }

        if svcType.hasPrefix("_localsend._tcp") {
            let fp = txtString("fingerprint") ?? ""
            stateLock.lock()
            let isSelfFp = !fp.isEmpty && fp == selfLocalSendFingerprint
            let selfAlias = activeDeviceName
            stateLock.unlock()
            if isSelfFp || (fp.isEmpty && isSelfBonjourServiceName(sender.name, selfId: selfAlias)) { return }

            let port = Int(txtString("port") ?? "") ?? sender.port
            guard (1...65535).contains(port) else { return }
            let rawAlias = txtString("alias") ?? stripBonjourConflictSuffix(sender.name)
            let cleanName = sanitizeHistoryField(rawAlias)
            let resolvedName = cleanName.isEmpty ? "LocalSend Device" : cleanName
            let protoStr = txtString("protocol")?.lowercased() ?? "https"
            let https = (protoStr != "http")
            let devType = txtString("deviceType")?.lowercased()
            let devModel = txtString("deviceModel")?.lowercased()
            let platform: String? = (devType == "mobile" || devModel?.contains("android") == true) ? "Android" : nil
            let normName = normalizePeerMergeName(resolvedName)
            let stableKey = !fp.isEmpty ? fp : (!isGenericPeerMergeName(normName) ? "name:\(normName)" : "\(host):\(port)")
            let peerId = "localsend-\(stableKey)"
            servicePeerMap[ObjectIdentifier(sender)] = peerId

            let peer = MacDiscoveredPeer(
                id: peerId,
                name: resolvedName,
                transport: "LocalSend • \(https ? "HTTPS" : "HTTP")",
                address: "\(host):\(port)",
                psm: 0,
                rssi: -45,
                lastSeen: Date().timeIntervalSince1970,
                lanHost: host,
                lanPort: port,
                lanDiscoveredVia: "LocalSend",
                tlsFingerprint: fp.isEmpty ? nil : fp,
                platform: platform,
                p2pCapable: false,
                protocolFamily: .localSend,
                interopBadge: "LocalSend",
                localSendPort: port,
                localSendHttps: https,
                localSendFingerprint: fp.isEmpty ? nil : fp
            )
            upsertInteropPeer(peer)
        } else if svcType.hasPrefix("_fc9f5ed42c8a._tcp") {
            stateLock.lock()
            let isSelf = isSelfBonjourServiceName(sender.name, selfId: selfQuickShareEndpointId)
            stateLock.unlock()
            if isSelf { return }

            let info = txtDict["n"].flatMap { QuickShareEndpointInfo.decodeTxtN($0) }
            guard let info = info, info.isPublicVisible, let resolvedName = info.deviceName else {
                let key = ObjectIdentifier(sender)
                if let stalePeerId = servicePeerMap.removeValue(forKey: key) {
                    stateLock.lock()
                    interopPeers.removeValue(forKey: stalePeerId)
                    stateLock.unlock()
                    onPeersChanged?()
                }
                return
            }
            let port = (1...65535).contains(sender.port) ? sender.port : (Int(txtString("port") ?? "") ?? 0)
            guard (1...65535).contains(port) else { return }
            let displayName = resolvedName
            let platform: String? = {
                switch info.deviceType {
                case 1, 2: return "Android"
                case 3: return "Desktop"
                default: return nil
                }
            }()
            let normName = normalizePeerMergeName(displayName)
            let stableKey = !isGenericPeerMergeName(normName)
                ? "name:\(normName):\(info.deviceType)"
                : stripBonjourConflictSuffix(sender.name)
            let peerId = "quickshare-\(stableKey)"
            servicePeerMap[ObjectIdentifier(sender)] = peerId

            let peer = MacDiscoveredPeer(
                id: peerId,
                name: displayName,
                transport: "Quick Share • LAN",
                address: "\(host):\(port)",
                psm: 0,
                rssi: -45,
                lastSeen: Date().timeIntervalSince1970,
                lanHost: host,
                lanPort: port,
                lanDiscoveredVia: "Quick Share",
                platform: platform,
                p2pCapable: false,
                protocolFamily: .quickShare,
                interopBadge: "Quick Share",
                quickSharePort: port
            )
            upsertInteropPeer(peer)
        }
    }

    private func extractIpAddress(from addresses: [Data]?, txtIpv4: String? = nil) -> String? {
        var fallbackIpv6: String? = nil
        if let addresses = addresses {
            for addrData in addresses {
                guard addrData.count >= MemoryLayout<sockaddr>.size else { continue }
                let ip: String? = addrData.withUnsafeBytes { rawPtr -> String? in
                    guard let sa = rawPtr.baseAddress?.assumingMemoryBound(to: sockaddr.self) else { return nil }
                    if sa.pointee.sa_family == UInt8(AF_INET), addrData.count >= MemoryLayout<sockaddr_in>.size {
                        var sin = rawPtr.baseAddress!.assumingMemoryBound(to: sockaddr_in.self).pointee
                        var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                        guard inet_ntop(AF_INET, &sin.sin_addr, &buf, socklen_t(INET_ADDRSTRLEN)) != nil else { return nil }
                        let s = String(cString: buf)
                        if s.hasPrefix("127.") || s.hasPrefix("169.254.") { return nil }
                        return s
                    }
                    if sa.pointee.sa_family == UInt8(AF_INET6), addrData.count >= MemoryLayout<sockaddr_in6>.size {
                        var sin6 = rawPtr.baseAddress!.assumingMemoryBound(to: sockaddr_in6.self).pointee
                        var buf = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
                        guard inet_ntop(AF_INET6, &sin6.sin6_addr, &buf, socklen_t(INET6_ADDRSTRLEN)) != nil else { return nil }
                        let s = String(cString: buf)
                        if s == "::1" || s.lowercased().hasPrefix("fe80:") { return nil }
                        return s
                    }
                    return nil
                }
                if let ip = ip {
                    if !ip.contains(":") { return ip }
                    if fallbackIpv6 == nil { fallbackIpv6 = ip }
                }
            }
        }
        if let rawTxtIp = txtIpv4?.trimmingCharacters(in: .whitespacesAndNewlines),
           !rawTxtIp.isEmpty,
           let parsed = parseIpv4Address(rawTxtIp),
           (parsed & 0xFF00_0000) != 0x7F00_0000,
           (parsed & 0xFFFF_0000) != 0xA9FE_0000 {
            return rawTxtIp
        }
        return fallbackIpv6
    }
}

final class MacGlideDropViewModel: ObservableObject {
    @Published var selectedTab: Int = 0 // 0 = Send, 1 = Files, 2 = Receive, 3 = History, 4 = Settings
    @Published var selectedSettingsTab: Int = 0 // 0 = General, 1 = Sharing, 2 = Security, 3 = Storage, 4 = About
    @Published var isMainWindowVisible: Bool = true
    let fileExplorer = MacFileExplorerViewModel()
    @Published var stagedItems: [MacStagedItem] = []
    @Published var showLinkComposer: Bool = false
    @Published var historyFilter: Int = 0 // 0 = All, 1 = Received, 2 = Sent
    @Published var historySearch: String = ""
    @Published var themeMode: String = "system" // "light", "dark", "system"
    @Published var glassIntensity: Double = 0.75
    @Published var glassStyle: String = "frosted" // "frosted", "crystal"
    @Published var backgroundStyle: String = "minimal" // "minimal", "ribbons", "aurora"
    @Published var systemIsDark: Bool = true
    @Published var storage: MacStorageSummary = MacStorageSummary.queryLocalDisk()
    @Published var receiverRunning: Bool = false
    @Published var autoAccept: Bool = false
    @Published var macDeviceName: String = Host.current().localizedName ?? "MacBook Pro"
    @Published var editingDeviceName: String = ""
    @Published var activePeers: [MacDiscoveredPeer] = []
    @Published var selectedPeerId: String? = nil
    @Published var userExplicitlySelectedPeer: Bool = false
    @Published var showDestinationPickerModal: Bool = false
    @Published var showClearHistoryConfirm: Bool = false
    @Published var peerStatusSummary: String = "0 Nearby Devices • Scanning BLE + 5 GHz Wi-Fi Direct"
    @Published var transferStatus: String = "Select files to review, then click Send"
    @Published var isTransferring: Bool = false
    @Published var liveProgress: MacLiveProgress? = nil
    private var cancelRequestedUntil: TimeInterval = 0
    private var sendGeneration: Int = 0
    private var tempStagedFiles: Set<String> = []
    private var refreshSlowInFlight: Bool = false
    private var refreshSlowPending: Bool = false
    @Published var pendingAsk: MacPendingAsk? = nil
    @Published var urlInput: String = ""
    @Published var isDropTargeted: Bool = false
    @Published var showLogs: Bool = false
    @Published var aiSubsystemEnabled: Bool = false
    @Published var aiProcessorAvailable: Bool = false
    @Published var localVisionReady: Bool = false
    @Published var historyEntries: [MacHistoryEntry] = []
    @Published var logs: [MacLogLine] = []
    @Published var bluetoothAuthorized: Bool = true
    @Published var bluetoothPoweredOn: Bool = true
    @Published var wifiPoweredOn: Bool = true
    @Published var protocolPickerPeer: MacDiscoveredPeer? = nil
    @Published var protocolPickerOptions: [MacProtocolOption] = []
    @Published var protocolPickerSelected: MacTransferProtocol? = nil
    @Published var isProbingProtocols: Bool = false
    @Published var usbDisconnectFallback: MacUsbDisconnectFallback? = nil
    @Published var browserShareState: MacBrowserShareState? = nil
    @Published var browserShareSheetVisible: Bool = false
    @Published var browserShareMode: String = "wan"
    @Published var browserShareEditingRelay: Bool = false
    @Published var browserSharePinDraft: String = ""
    @Published var browserShareSetupVisible: Bool = false
    @Published var relayWorkerUrl: String = MAC_DEFAULT_RELAY_URL
    @Published var editingRelayUrl: String = ""
    @Published var autoCheckUpdates: Bool = true
    @Published var localSendEnabled: Bool = true
    @Published var quickShareEnabled: Bool = true
    @Published var localSendPin: String = ""
    @Published var editingLocalSendPin: String = ""
    @Published var autoRelayToPinned: Bool = false
    @Published var pinnedPeerId: String? = nil
    @Published var localSendPinPrompt: MacLocalSendPinPrompt? = nil
    @Published var localSendPinDraft: String = ""
    @Published var quickShareOutgoingPinPrompt: MacQuickSharePinPrompt? = nil
    @Published var latestReceivedText: MacReceivedTextNotice? = nil
    @Published var updateState: MacUpdateState = .idle
    @Published var updateModalVisible: Bool = false
    @Published var qrScannerVisible: Bool = false
    @Published var pendingScannedQrUrl: String? = nil
    @Published var qrReceiveState: MacQrReceiveState? = nil
    @Published var cacheSizeBytes: Int64 = 0
    @Published var cacheStatusText: String? = nil
    private var activeBrowserSharePin: String = ""
    private var lastUpdateInfo: MacUpdateInfo? = nil
    private var updateCheckInFlight: Bool = false
    private var activeFfiCancelToken: Int64 = 0
    private let updateDownloader = MacUpdateDownloader()
    private let browserShareEngine = MacBrowserShareEngine()
    private let browserShareReceiver = MacBrowserShareReceiver()
    private let protocolProber = MacProtocolProber()
    private var protocolProbeGeneration: Int = 0

    var selectedPeer: MacDiscoveredPeer? {
        if let sid = selectedPeerId, let match = activePeers.first(where: { $0.id == sid }) {
            return match
        }
        return activePeers.first
    }

    private var toggleGeneration: Int = 0
    private let daemonControlQueue = DispatchQueue(label: "io.github.jakharamit44.glidedrop.daemonctl", qos: .userInitiated)

    private struct FileStatSig: Equatable {
        let mtime: TimeInterval
        let size: UInt64
    }

    private var fileStatCache: [String: FileStatSig] = [:]
    private var cachedProgressUpdatedAt: TimeInterval = 0
    private var interopLiveProgressActive = false
    private var interopProgressUpdatedAt: TimeInterval = 0

    private func fileSignature(_ path: String) -> FileStatSig? {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: path) else { return nil }
        let mtime = (attrs[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0
        let size = (attrs[.size] as? NSNumber)?.uint64Value ?? 0
        return FileStatSig(mtime: mtime, size: size)
    }

    func refreshAiStatus() {
        let enabled = readAiSubsystemEnabled()
        let procAvail = resolveClaudeProcessorAvailable()
        let visionAvail = isSwiftCliAvailable
        if aiSubsystemEnabled != enabled {
            aiSubsystemEnabled = enabled
        }
        if aiProcessorAvailable != procAvail {
            aiProcessorAvailable = procAvail
        }
        if localVisionReady != visionAvail {
            localVisionReady = visionAvail
        }
    }

    func toggleAiSubsystem(_ enabled: Bool) {
        aiSubsystemEnabled = enabled
        aiProcessorAvailable = resolveClaudeProcessorAvailable()
        localVisionReady = isSwiftCliAvailable
        writeAiSubsystemEnabled(enabled)
    }

    var onThemeChanged: ((MacThemePalette) -> Void)?
    var onRequestFrontWindow: (() -> Void)?

    private var activeSendProcess: Process? = nil
    private let trackedSendPidsLock = NSLock()
    private var trackedSendPids: Set<Int32> = []

    private func registerSendProcess(_ proc: Process) {
        let pid = proc.processIdentifier
        guard pid > 1 else { return }
        trackedSendPidsLock.lock()
        trackedSendPids.insert(pid)
        trackedSendPidsLock.unlock()
    }

    private func unregisterSendProcess(_ proc: Process) {
        let pid = proc.processIdentifier
        guard pid > 1 else { return }
        trackedSendPidsLock.lock()
        trackedSendPids.remove(pid)
        trackedSendPidsLock.unlock()
    }

    private func terminateTrackedSendProcesses(primary: Process?) {
        var pids: Set<Int32> = []
        if let proc = primary, proc.isRunning {
            let pid = proc.processIdentifier
            if pid > 1 { pids.insert(pid) }
            proc.terminate()
        }
        trackedSendPidsLock.lock()
        pids.formUnion(trackedSendPids)
        trackedSendPids.removeAll()
        trackedSendPidsLock.unlock()
        let selfPid = getpid()
        for pid in pids where pid > 1 && pid != selfPid {
            let pgid = getpgid(pid)
            if pgid == pid {
                _ = kill(-pgid, SIGTERM)
            } else {
                _ = kill(pid, SIGTERM)
            }
        }
    }
    private var activeInProcessSender: BleGlideDropSender? = nil
    private var fastTimer: Timer?
    private var tickCount: Int = 0
    private var appearanceObserver: NSObjectProtocol? = nil
    private var appearanceKvo: NSKeyValueObservation? = nil
    private var isTogglingDaemon: Bool = false
    private var lastDaemonAutoRestartAt: Date = .distantPast

    var effectiveIsDark: Bool {
        switch themeMode {
        case "light": return false
        case "dark": return true
        default: return systemIsDark
        }
    }

    var palette: MacThemePalette {
        effectiveIsDark ? .dark : .light
    }

    var totalStagedBytes: Int64 {
        stagedItems.reduce(Int64(0)) { $0 + $1.sizeBytes }
    }

    var totalStagedFileCount: Int {
        stagedItems.reduce(0) { $0 + ($1.isFolder ? max(1, $1.fileCount) : 1) }
    }

    var stagedFolderCount: Int {
        stagedItems.filter { $0.isFolder }.count
    }

    init(autoStartDaemons: Bool = true) {
        let s = loadMacSettings()
        self.autoAccept = s.autoAccept
        self.receiverRunning = s.visible
        self.macDeviceName = s.deviceName
        self.editingDeviceName = s.deviceName
        let loadedRelay = loadMacRelayUrl()
        self.relayWorkerUrl = loadedRelay
        self.editingRelayUrl = loadedRelay
        self.themeMode = s.themeMode
        self.glassIntensity = s.glassIntensity
        self.glassStyle = s.glassStyle
        self.backgroundStyle = s.backgroundStyle
        self.autoCheckUpdates = s.autoCheckUpdates
        self.localSendEnabled = s.localSendEnabled
        self.quickShareEnabled = s.quickShareEnabled
        self.localSendPin = s.localSendPin
        self.editingLocalSendPin = s.localSendPin
        self.autoRelayToPinned = s.autoRelayToPinned
        self.pinnedPeerId = s.pinnedPeerId
        self.systemIsDark = Self.detectSystemDark()
        self.refreshAiStatus()
        self.refreshCacheSize()
        if autoStartDaemons {
            let bridge = InteropBridgeManager.shared
            bridge.onPeersChanged = { [weak self] in
                self?.refreshFast()
            }
            bridge.onIncomingAsk = { [weak self] ask in
                guard let self = self else { return }
                self.pendingAsk = ask
                self.onRequestFrontWindow?()
            }
            bridge.onProgress = { [weak self] prog in
                guard let self = self, !self.isTransferring else { return }
                let now = Date().timeIntervalSince1970
                if now < self.cancelRequestedUntil && prog != nil { return }
                self.interopLiveProgressActive = (prog != nil)
                self.interopProgressUpdatedAt = (prog != nil) ? now : 0
                self.liveProgress = prog
            }
            bridge.onStatusUpdate = { [weak self] msg in
                self?.transferStatus = msg
            }
            bridge.onReceivedText = { [weak self] text, sender in
                self?.latestReceivedText = MacReceivedTextNotice(sender: sender, text: text)
            }
            bridge.onTransferComplete = { [weak self] in
                self?.refreshSlow()
            }
            bridge.onTransferCompleteItems = { [weak self] proto, sender, files, texts in
                guard let self = self, self.autoRelayToPinned else { return }
                guard let pid = self.pinnedPeerId,
                      let pinnedTarget = self.activePeers.first(where: { $0.id == pid && $0.protocolFamily == .glideDrop }) else {
                    return
                }
                let srcLabel = (proto == "quickshare") ? "Quick Share" : "LocalSend"
                self.autoRelayItemsToPinnedPeer(files: files, texts: texts, sourceLabel: srcLabel, senderName: sender, targetPeer: pinnedTarget)
            }
            bridge.sync(
                visible: s.visible,
                deviceName: s.deviceName,
                localSendEnabled: s.localSendEnabled,
                quickShareEnabled: s.quickShareEnabled,
                localSendPin: s.localSendPin
            )
            refreshSlow()
            refreshFast()
            if s.autoCheckUpdates {
                DispatchQueue.main.asyncAfter(deadline: .now() + 2.0) { [weak self] in
                    self?.checkForUpdates(manual: false)
                }
            }
            fastTimer = Timer.scheduledTimer(withTimeInterval: 0.2, repeats: true) { [weak self] _ in
                guard let self = self else { return }
                self.tickCount += 1
                let isIdle = !self.isTransferring && self.liveProgress == nil && self.pendingAsk == nil
                if !self.isMainWindowVisible && isIdle {
                    if self.tickCount % 10 == 0 {
                        self.refreshFast()
                    }
                    if self.tickCount % 50 == 0 {
                        self.refreshSlow()
                    }
                    return
                }
                if !isIdle || self.tickCount % 5 == 0 {
                    self.refreshFast()
                }
                if self.tickCount % 7 == 0 {
                    self.refreshSlow()
                }
                if self.tickCount % 50 == 0 {
                    let latestDisk = MacStorageSummary.queryLocalDisk()
                    if self.storage != latestDisk {
                        self.storage = latestDisk
                    }
                }
            }
        }
        appearanceObserver = DistributedNotificationCenter.default().addObserver(
            forName: NSNotification.Name("AppleInterfaceThemeChangedNotification"),
            object: nil,
            queue: .main
        ) { [weak self] _ in
            guard let self = self else { return }
            self.syncSystemAppearance()
        }
        if let app = NSApp {
            appearanceKvo = app.observe(\.effectiveAppearance, options: [.new]) { [weak self] _, _ in
                DispatchQueue.main.async {
                    self?.syncSystemAppearance()
                }
            }
        }
    }

    private func syncSystemAppearance() {
        let sysDark = Self.detectSystemDark()
        if systemIsDark != sysDark {
            systemIsDark = sysDark
        }
        if themeMode == "system" {
            onThemeChanged?(palette)
        }
    }

    deinit {
        if let obs = appearanceObserver {
            DistributedNotificationCenter.default().removeObserver(obs)
        }
        appearanceKvo?.invalidate()
        appearanceKvo = nil
        fastTimer?.invalidate()
        for path in tempStagedFiles {
            try? FileManager.default.removeItem(atPath: path)
        }
    }

    static func detectSystemDark() -> Bool {
        return MacThemePalette.isSystemDark()
    }

    func setThemeMode(_ mode: String) {
        let normalized = ["light", "dark", "system"].contains(mode) ? mode : "system"
        themeMode = normalized
        systemIsDark = Self.detectSystemDark()
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            themeMode: normalized,
            glassIntensity: glassIntensity,
            glassStyle: glassStyle,
            backgroundStyle: backgroundStyle
        )
        onThemeChanged?(palette)
    }

    func setGlassIntensity(_ value: Double) {
        let clamped = value.isFinite ? min(max(value, 0.0), 1.0) : 0.75
        glassIntensity = clamped
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            themeMode: themeMode,
            glassIntensity: clamped,
            glassStyle: glassStyle,
            backgroundStyle: backgroundStyle
        )
    }

    func setGlassStyle(_ style: String) {
        let normalized = normalizeGlassStyle(style)
        glassStyle = normalized
        if normalized == "crystal" && glassIntensity <= 0.02 {
            glassIntensity = 0.75
        }
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            themeMode: themeMode,
            glassIntensity: glassIntensity,
            glassStyle: normalized,
            backgroundStyle: backgroundStyle
        )
    }

    func setBackgroundStyle(_ style: String) {
        let normalized = normalizeBackgroundStyle(style)
        backgroundStyle = normalized
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            themeMode: themeMode,
            glassIntensity: glassIntensity,
            glassStyle: glassStyle,
            backgroundStyle: normalized
        )
    }

    func toggleDayDarkQuick() {
        setThemeMode(effectiveIsDark ? "light" : "dark")
    }

    func setLocalSendEnabled(_ enabled: Bool) {
        localSendEnabled = enabled
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            localSendEnabled: enabled
        )
        syncInteropBridge()
        refreshFast()
    }

    func setQuickShareEnabled(_ enabled: Bool) {
        quickShareEnabled = enabled
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            quickShareEnabled: enabled
        )
        syncInteropBridge()
        refreshFast()
    }

    func saveLocalSendPin() {
        let clean = sanitizeHistoryField(editingLocalSendPin).trimmingCharacters(in: .whitespacesAndNewlines)
        editingLocalSendPin = clean
        localSendPin = clean
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            localSendPin: clean
        )
        syncInteropBridge()
        transferStatus = clean.isEmpty ? "LocalSend incoming PIN cleared" : "LocalSend incoming PIN saved"
    }

    func setAutoRelayToPinned(_ enabled: Bool) {
        autoRelayToPinned = enabled
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            autoRelayToPinned: enabled
        )
    }

    func togglePinPeer(_ peerId: String) {
        let nextPin: String? = (pinnedPeerId == peerId) ? nil : peerId
        pinnedPeerId = nextPin
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            pinnedPeerId: .some(nextPin)
        )
        if let pid = nextPin, activePeers.contains(where: { $0.id == pid }) {
            selectedPeerId = pid
            userExplicitlySelectedPeer = true
        }
    }

    private func syncInteropBridge() {
        InteropBridgeManager.shared.sync(
            visible: receiverRunning,
            deviceName: macDeviceName,
            localSendEnabled: localSendEnabled,
            quickShareEnabled: quickShareEnabled,
            localSendPin: localSendPin
        )
    }

    private func isPidAlive(_ file: String) -> Bool {
        switch file {
        case "daemon.pid":
            return isPidFileProcessAlive(file, matchingAll: ["cert.pem", "glidedrop.sh"])
        case "awdl-mdns.pid":
            return isPidFileProcessAlive(file, matchingAll: ["dns-sd", "_airdrop._tcp"])
        case "ble-daemon.pid":
            return isPidFileProcessAlive(file, matchingAny: ["glidedrop-daemon", "GlideDrop"])
        default:
            return isPidFileProcessAlive(file, matchingAny: ["glidedrop-daemon", "GlideDrop", "glidedrop.sh"])
        }
    }

    func refreshFast() {
        let now = Date().timeIntervalSince1970

        // 0. Poll live active peers (BLE + LAN mDNS + USB) with stat-caching and in-memory TTL expiry pruning
        let peersFile = STATE_DIR.appendingPathComponent("active_peers.json")
        let desktopPeersFile = STATE_DIR.appendingPathComponent("desktop_peers.json")
        let usbPeersFile = STATE_DIR.appendingPathComponent("usb_peers.json")
        let sigA = fileSignature(peersFile.path)
        let sigD = fileSignature(desktopPeersFile.path)
        let sigU = fileSignature(usbPeersFile.path)
        let anySourcePresent = (sigA != nil) || (sigD != nil) || (sigU != nil)
        let changed = (fileStatCache[peersFile.path] != sigA)
            || (fileStatCache[desktopPeersFile.path] != sigD)
            || (fileStatCache[usbPeersFile.path] != sigU)
        let glideDropPeers: [MacDiscoveredPeer]
        if anySourcePresent {
            if changed {
                if let sigA { fileStatCache[peersFile.path] = sigA } else { fileStatCache.removeValue(forKey: peersFile.path) }
                if let sigD { fileStatCache[desktopPeersFile.path] = sigD } else { fileStatCache.removeValue(forKey: desktopPeersFile.path) }
                if let sigU { fileStatCache[usbPeersFile.path] = sigU } else { fileStatCache.removeValue(forKey: usbPeersFile.path) }
                glideDropPeers = loadActivePeersFromDisk(maxAge: PEER_LIVE_TTL_SECONDS)
            } else {
                glideDropPeers = activePeers.filter { peer in
                    guard peer.protocolFamily == .glideDrop else { return false }
                    let ttl: TimeInterval
                    if peer.desktopPeerId != nil {
                        ttl = max(PEER_LIVE_TTL_SECONDS, 45.0)
                    } else if peer.usbPeerId != nil && peer.blePeerId == nil {
                        ttl = max(PEER_LIVE_TTL_SECONDS, 30.0)
                    } else {
                        ttl = PEER_LIVE_TTL_SECONDS
                    }
                    return now - peer.lastSeen <= ttl
                }
            }
        } else {
            fileStatCache.removeValue(forKey: peersFile.path)
            fileStatCache.removeValue(forKey: desktopPeersFile.path)
            fileStatCache.removeValue(forKey: usbPeersFile.path)
            glideDropPeers = []
        }
        let interopLive: [MacDiscoveredPeer] = receiverRunning
            ? InteropBridgeManager.shared.currentPeers(
                localSendEnabled: localSendEnabled,
                quickShareEnabled: quickShareEnabled,
                now: now
            )
            : []
        let livePeers = mergeAllDiscoveredPeers(glideDropPeers: glideDropPeers, interopLive: interopLive)
        if activePeers != livePeers {
            activePeers = livePeers
        }
        let pinnedOnlineId: String? = pinnedPeerId.flatMap { pid in
            livePeers.contains(where: { $0.id == pid }) ? pid : nil
        }
        if let sid = selectedPeerId, !livePeers.contains(where: { $0.id == sid }) {
            userExplicitlySelectedPeer = false
            selectedPeerId = pinnedOnlineId ?? livePeers.first?.id
        } else if selectedPeerId == nil {
            selectedPeerId = pinnedOnlineId ?? livePeers.first?.id
        } else if !userExplicitlySelectedPeer, let pid = pinnedOnlineId, selectedPeerId != pid {
            selectedPeerId = pid
        }
        if livePeers.isEmpty {
            showDestinationPickerModal = false
        }
        let statusLine: String
        if !receiverRunning {
            statusLine = "0 Nearby Devices • Radio Paused"
        } else if let target = selectedPeer ?? livePeers.first {
            statusLine = "\(target.name) • \(target.transport) (\(target.rssi) dBm)"
        } else {
            statusLine = "0 Nearby Devices • Scanning BLE + 5 GHz Wi-Fi Direct"
        }
        if peerStatusSummary != statusLine {
            peerStatusSummary = statusLine
        }

        // 1. Poll real-time transfer progress JSON (22s for connecting, 5s for active transfers)
        if now < cancelRequestedUntil {
            if isTransferring { isTransferring = false }
            interopLiveProgressActive = false
            interopProgressUpdatedAt = 0
            if liveProgress != nil { liveProgress = nil }
            return
        }
        let clearLiveProgressIfAllowed = {
            if self.interopLiveProgressActive {
                if now - self.interopProgressUpdatedAt >= 15.0 {
                    self.interopLiveProgressActive = false
                    self.interopProgressUpdatedAt = 0
                    if !self.isTransferring && self.liveProgress != nil {
                        self.liveProgress = nil
                    }
                }
            } else if !self.isTransferring && self.liveProgress != nil {
                self.liveProgress = nil
            }
        }
        let pf = STATE_DIR.appendingPathComponent("transfer_progress.json")
        let progSig = fileSignature(pf.path)
        if let sig = progSig {
            if fileStatCache[pf.path] != sig {
                fileStatCache[pf.path] = sig
                if let d = try? Data(contentsOf: pf),
                   let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
                   (obj["active"] as? Bool) == true {
                    let updatedAt = (obj["updatedAt"] as? Double) ?? now
                    cachedProgressUpdatedAt = updatedAt
                    let connectingFlag = (obj["isConnecting"] as? Bool) ?? false
                    let staleLimit: TimeInterval = connectingFlag ? 22.0 : 5.0
                    if now - updatedAt < staleLimit {
                        let rawPhase = (obj["phase"] as? String) ?? ""
                        let rawPeer = (obj["peerName"] as? String) ?? ""
                        let dir = (obj["direction"] as? String) ?? "Transferring"
                        let pct = (obj["percent"] as? Int) ?? 0
                        let spd = (obj["speedBps"] as? NSNumber)?.int64Value ?? 0
                        let selectedPeerName = livePeers.first(where: { $0.id == self.selectedPeerId })?.name ?? livePeers.first?.name
                        let prog = MacLiveProgress(
                            direction: dir,
                            fileName: (obj["fileName"] as? String) ?? "File",
                            fileCount: max(1, (obj["fileCount"] as? Int) ?? 1),
                            doneBytes: (obj["doneBytes"] as? NSNumber)?.int64Value ?? 0,
                            totalBytes: (obj["totalBytes"] as? NSNumber)?.int64Value ?? 0,
                            speedBps: spd,
                            etaSeconds: (obj["etaSeconds"] as? NSNumber)?.int64Value ?? 0,
                            percent: pct,
                            phase: rawPhase.isEmpty
                                ? (connectingFlag ? "Connecting…" : (dir.lowercased().contains("send") ? "Sending files" : "Receiving files"))
                                : rawPhase,
                            peerName: rawPeer.isEmpty ? (selectedPeerName ?? "Nearby Device") : rawPeer,
                            isConnecting: connectingFlag
                        )
                        interopLiveProgressActive = false
                        interopProgressUpdatedAt = 0
                        if liveProgress != prog {
                            liveProgress = prog
                        }
                    } else {
                        clearLiveProgressIfAllowed()
                    }
                } else {
                    cachedProgressUpdatedAt = 0
                    clearLiveProgressIfAllowed()
                }
            } else {
                let staleLimit: TimeInterval = (liveProgress?.isConnecting == true) ? 22.0 : 5.0
                if now - cachedProgressUpdatedAt >= staleLimit {
                    clearLiveProgressIfAllowed()
                }
            }
        } else {
            fileStatCache.removeValue(forKey: pf.path)
            cachedProgressUpdatedAt = 0
            clearLiveProgressIfAllowed()
        }

        // 2. Poll pending Ask prompt JSON (only re-parse when file changes on disk)
        let af = STATE_DIR.appendingPathComponent("pending_ask.json")
        if let askSig = fileSignature(af.path) {
            if fileStatCache[af.path] != askSig {
                fileStatCache[af.path] = askSig
                if let d = try? Data(contentsOf: af),
                   let obj = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
                   let id = obj["id"] as? String {
                    let ask = MacPendingAsk(
                        id: id,
                        senderName: (obj["senderName"] as? String) ?? "Nearby Device",
                        fileNames: (obj["fileNames"] as? [String]) ?? ["Incoming File"],
                        totalBytes: (obj["totalBytes"] as? NSNumber)?.int64Value ?? 0,
                        verificationCode: (obj["verificationCode"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
                    )
                    if pendingAsk != ask {
                        pendingAsk = ask
                        onRequestFrontWindow?()
                    }
                } else if pendingAsk != nil {
                    pendingAsk = nil
                }
            }
        } else {
            fileStatCache.removeValue(forKey: af.path)
            if let cur = pendingAsk, !cur.isInterop {
                pendingAsk = nil
            }
        }
    }

    func respondToAsk(accepted: Bool) {
        guard let ask = pendingAsk else { return }
        if ask.isInterop {
            InteropBridgeManager.shared.submitDecision(id: ask.id, accept: accepted)
            pendingAsk = nil
            return
        }
        let decFile = STATE_DIR.appendingPathComponent("ask_decision.json")
        let dict: [String: Any] = ["id": ask.id, "accepted": accepted]
        if let d = try? JSONSerialization.data(withJSONObject: dict) {
            ensurePrivateStateDir(STATE_DIR)
            _ = writeAtomicPrivateFile(data: d, to: decFile)
        }
        pendingAsk = nil
    }

    func setReceiveMode(directGet: Bool) {
        autoAccept = directGet
        saveMacSettings(autoAccept: directGet, visible: loadMacSettings().visible, deviceName: macDeviceName, themeMode: themeMode)
    }

    func saveDeviceName() {
        let sanitized = sanitizeHistoryField(editingDeviceName)
        let clean = String(sanitized.prefix(28)).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        editingDeviceName = clean
        macDeviceName = clean
        saveMacSettings(autoAccept: autoAccept, visible: loadMacSettings().visible, deviceName: clean, themeMode: themeMode)
        syncInteropBridge()
    }

    private static func tailUtf8String(url: URL, maxBytes: Int = 16_384) -> String? {
        guard let fh = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? fh.close() }
        let fileSize = (try? fh.seekToEnd()) ?? 0
        let tailOffset = fileSize > UInt64(maxBytes) ? (fileSize - UInt64(maxBytes)) : 0
        if (try? fh.seek(toOffset: tailOffset)) == nil { return nil }
        let data = (try? fh.readToEnd()) ?? Data()
        var slice = data
        if tailOffset > 0 {
            if let firstNl = slice.firstIndex(of: UInt8(ascii: "\n")) {
                slice = slice.suffix(from: slice.index(after: firstNl))
            }
        }
        return String(decoding: slice, as: UTF8.self)
    }

    func refreshSlow() {
        if !Thread.isMainThread {
            DispatchQueue.main.async { [weak self] in
                self?.refreshSlow()
            }
            return
        }
        if refreshSlowInFlight {
            refreshSlowPending = true
            return
        }
        refreshSlowInFlight = true
        let isTogglingSnapshot = isTogglingDaemon
        let curReceiverRunning = receiverRunning
        let curHistory = historyEntries
        let curLogs = logs
        let oldStatCache = fileStatCache
        let cmState = BleGlideDropDaemon.shared?.cm.state
        let lastRestartAt = lastDaemonAutoRestartAt

        DispatchQueue.global(qos: .utility).async { [weak self] in
            guard let strongSelf = self else { return }
            let aiEnabled = readAiSubsystemEnabled()
            let aiProcAvail = resolveClaudeProcessorAvailable()
            let visionAvail = isSwiftCliAvailable
            let s = loadMacSettings()
            let daemonAlive = strongSelf.isPidAlive("daemon.pid")
            let mdnsAlive = strongSelf.isPidAlive("awdl-mdns.pid")

            var shouldAutoRestart = false
            var shouldStopDaemons = false
            var nextReceiverRunning = curReceiverRunning
            if !isTogglingSnapshot {
                nextReceiverRunning = s.visible
                if s.visible && !daemonAlive && Date().timeIntervalSince(lastRestartAt) > 10.0 {
                    shouldAutoRestart = true
                } else if !s.visible && (daemonAlive || mdnsAlive) {
                    shouldStopDaemons = true
                }
            }

            let auth = CBManager.authorization
            let btAuth = (auth != .denied && auth != .restricted)
            let btOn: Bool? = cmState.map { $0 != .poweredOff }
            let wifiDev = getWifiInterfaceName()
            let wifiOn = (CWWiFiClient.shared().interface(withName: wifiDev) ?? CWWiFiClient.shared().interface())?.powerOn() ?? true

            var updatedCache = oldStatCache
            let rxFile = STATE_DIR.appendingPathComponent("received.log")
            var nextHistory: [MacHistoryEntry]? = nil
            if let rxSig = strongSelf.fileSignature(rxFile.path) {
                if oldStatCache[rxFile.path] != rxSig {
                    updatedCache[rxFile.path] = rxSig
                    if let rxRaw = Self.tailUtf8String(url: rxFile, maxBytes: 65_536) {
                        let parsed: [MacHistoryEntry] = rxRaw.split(separator: "\n").enumerated().reversed().prefix(80).compactMap { idx, line in
                            let parts = line.split(separator: "\t").map(String.init)
                            guard parts.count >= 3 else { return nil }
                            let ts = TimeInterval(parts[0]) ?? Date().timeIntervalSince1970
                            let kind = parts[1]
                            let isUrl = kind == "URL"
                            let isText = kind == "TEXT"
                            let val = parts[2]
                            let sz: Int64 = parts.count >= 4 ? (Int64(parts[3]) ?? 0) : ((isUrl || isText) ? Int64(val.utf8.count) : ((try? FileManager.default.attributesOfItem(atPath: val)[.size] as? Int64) ?? 0))
                            let isOut = parts.count >= 5 ? (parts[4] == "sent") : false
                            let peer = parts.count >= 6 ? parts[5] : "Nearby Device"
                            return MacHistoryEntry(
                                id: "\(idx)-\(parts[0])-\(val)-\(isOut)",
                                timestamp: Date(timeIntervalSince1970: ts),
                                isUrl: isUrl,
                                isText: isText,
                                value: val,
                                sizeBytes: sz,
                                isOutgoing: isOut,
                                peerName: peer
                            )
                        }
                        if parsed != curHistory {
                            nextHistory = parsed
                        }
                    }
                }
            } else {
                updatedCache.removeValue(forKey: rxFile.path)
                if !curHistory.isEmpty {
                    nextHistory = []
                }
            }

            let logFiles = ["daemon.log", "ble-daemon.log"]
            var logsChanged = false
            for f in logFiles {
                let lf = STATE_DIR.appendingPathComponent(f)
                let sig = strongSelf.fileSignature(lf.path)
                if oldStatCache[lf.path] != sig {
                    logsChanged = true
                    if let sig = sig {
                        updatedCache[lf.path] = sig
                    } else {
                        updatedCache.removeValue(forKey: lf.path)
                    }
                }
            }
            var nextLogs: [MacLogLine]? = nil
            if logsChanged {
                var combined: [MacLogLine] = []
                for f in logFiles {
                    let lf = STATE_DIR.appendingPathComponent(f)
                    if let content = Self.tailUtf8String(url: lf, maxBytes: 16_384) {
                        let linesAll = content.split(separator: "\n").map(String.init)
                        let startIdx = max(0, linesAll.count - 16)
                        for (offset, line) in linesAll.suffix(16).enumerated() {
                            combined.append(MacLogLine(id: "\(f)-\(startIdx + offset)-\(line)", text: line))
                        }
                    }
                }
                let sliced = Array(combined.suffix(28))
                if sliced != curLogs {
                    nextLogs = sliced
                }
            }

            DispatchQueue.main.async { [weak strongSelf] in
                guard let vm = strongSelf else { return }
                if let rxSig = updatedCache[rxFile.path] {
                    vm.fileStatCache[rxFile.path] = rxSig
                } else {
                    vm.fileStatCache.removeValue(forKey: rxFile.path)
                }
                for f in logFiles {
                    let p = STATE_DIR.appendingPathComponent(f).path
                    if let sig = updatedCache[p] {
                        vm.fileStatCache[p] = sig
                    } else {
                        vm.fileStatCache.removeValue(forKey: p)
                    }
                }
                if vm.aiSubsystemEnabled != aiEnabled { vm.aiSubsystemEnabled = aiEnabled }
                if vm.aiProcessorAvailable != aiProcAvail { vm.aiProcessorAvailable = aiProcAvail }
                if vm.localVisionReady != visionAvail { vm.localVisionReady = visionAvail }
                if !vm.isTogglingDaemon {
                    if vm.receiverRunning != nextReceiverRunning {
                        vm.receiverRunning = nextReceiverRunning
                    }
                    if shouldAutoRestart {
                        vm.lastDaemonAutoRestartAt = Date()
                        BleGlideDropDaemon.shared?.startAdvertisingAndScanning()
                        DispatchQueue.global(qos: .utility).async { [weak vm] in
                            vm?.restartReceiverDirect()
                            DispatchQueue.main.async { [weak vm] in
                                vm?.refreshSlow()
                            }
                        }
                    } else if shouldStopDaemons {
                        BleGlideDropDaemon.shared?.stopAdvertisingAndScanning()
                        DispatchQueue.global(qos: .utility).async { [weak vm] in
                            vm?.stopHttpAndMdnsDaemons()
                        }
                    }
                }
                if vm.bluetoothAuthorized != btAuth { vm.bluetoothAuthorized = btAuth }
                if let btOn = btOn, vm.bluetoothPoweredOn != btOn {
                    vm.bluetoothPoweredOn = btOn
                }
                if vm.wifiPoweredOn != wifiOn {
                    vm.wifiPoweredOn = wifiOn
                }
                if let nextHistory = nextHistory {
                    vm.historyEntries = nextHistory
                }
                if let nextLogs = nextLogs {
                    vm.logs = nextLogs
                }
                vm.refreshSlowInFlight = false
                if vm.refreshSlowPending {
                    vm.refreshSlowPending = false
                    vm.refreshSlow()
                }
            }
        }
    }

    private func stopHttpAndMdnsDaemons() {
        let targets: [(file: String, all: [String]?, any: [String]?)] = [
            ("daemon.pid", ["cert.pem", "glidedrop.sh"], nil),
            ("awdl-mdns.pid", ["dns-sd", "_airdrop._tcp"], nil),
            ("ble-daemon.pid", nil, ["glidedrop-daemon", "GlideDrop"]),
        ]
        for (pf, allPatterns, anyPatterns) in targets {
            let f = STATE_DIR.appendingPathComponent(pf)
            let rawPid = try? String(contentsOf: f, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines)
            if let s = rawPid,
               let pid = Int32(s), pid > 1, pid != getpid() {
                let matched = allPatterns.map { isVerifiedGlideDropPid(pid, matchingAll: $0) }
                    ?? anyPatterns.map { isVerifiedGlideDropPid(pid, matchingAny: $0) }
                    ?? false
                if matched {
                    kill(pid, SIGTERM)
                }
            }
            if pf != "ble-daemon.pid" || rawPid != String(getpid()) {
                try? FileManager.default.removeItem(at: f)
            }
        }
        clearActivePeersOnDisk()
        for staleFile in ["mac_rx_port", "finder_proxy_port", "finder_proxy.sock", "finder_proxy_sock", "p2p_status"] {
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent(staleFile))
        }
    }

    func rescanNow() {
        let s = loadMacSettings()
        guard s.visible else {
            BleGlideDropDaemon.shared?.stopAdvertisingAndScanning()
            transferStatus = "Radio paused — turn on Discoverable to scan"
            refreshFast()
            refreshSlow()
            return
        }
        transferStatus = "Scanning BLE + 5 GHz Wi-Fi Direct for nearby devices…"
        BleGlideDropDaemon.shared?.rescanNow()
        InteropBridgeManager.shared.rescan()
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let needRestart = !(self?.isPidAlive("daemon.pid") ?? true)
            if needRestart {
                self?.restartReceiverDirect()
            }
            DispatchQueue.main.async { [weak self] in
                self?.refreshFast()
                self?.refreshSlow()
            }
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.2) { [weak self] in
            guard let self = self else { return }
            self.refreshFast()
            guard !self.isTransferring, self.liveProgress == nil else { return }
            if !loadMacSettings().visible {
                self.transferStatus = "Radio paused"
            } else if self.activePeers.isEmpty {
                self.transferStatus = "Listening for nearby devices…"
            } else {
                self.transferStatus = "\(self.activePeers.count) device(s) nearby and ready"
            }
        }
    }

    private func restartReceiverDirect() {
        guard let rustBin = resolveTransportBinaryPath() else {
            let p = Process()
            p.executableURL = URL(fileURLWithPath: SCRIPT_PATH)
            p.environment = ProcessInfo.processInfo.environment
            p.environment?["SKIP_BLE_RESTART"] = "1"
            p.arguments = ["restart-receiver"]
            try? p.run()
            p.waitUntilExit()
            return
        }
        stopHttpAndMdnsDaemons()
        ensurePrivateStateDir(STATE_DIR)

        let certUrl = STATE_DIR.appendingPathComponent("cert.pem")
        let keyUrl = STATE_DIR.appendingPathComponent("key.pem")
        let fm = FileManager.default
        if !fm.fileExists(atPath: certUrl.path) || !fm.fileExists(atPath: keyUrl.path) {
            let generated = RustCoreFfi.shared.isLoaded && RustCoreFfi.shared.generateSelfSignedCertPem(
                commonName: macDeviceName.isEmpty ? "GlideDrop-Mac" : macDeviceName,
                certPath: certUrl.path,
                keyPath: keyUrl.path
            )
            if !generated {
                let tmpDir = STATE_DIR.appendingPathComponent(".tls-gen-\(UUID().uuidString)")
                if (try? fm.createDirectory(at: tmpDir, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])) != nil {
                    defer { try? fm.removeItem(at: tmpDir) }
                    let tmpKey = tmpDir.appendingPathComponent("key.pem")
                    let tmpCert = tmpDir.appendingPathComponent("cert.pem")
                    let ssl = Process()
                    ssl.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
                    ssl.arguments = [
                        "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
                        "-keyout", tmpKey.path, "-out", tmpCert.path,
                        "-days", "365", "-nodes", "-subj", "/CN=GlideDrop-Mac"
                    ]
                    ssl.standardOutput = FileHandle.nullDevice
                    ssl.standardError = FileHandle.nullDevice
                    try? ssl.run()
                    ssl.waitUntilExit()
                    if ssl.terminationStatus == 0,
                       fm.fileExists(atPath: tmpKey.path),
                       fm.fileExists(atPath: tmpCert.path) {
                        try? fm.setAttributes([.posixPermissions: 0o600], ofItemAtPath: tmpKey.path)
                        try? fm.setAttributes([.posixPermissions: 0o644], ofItemAtPath: tmpCert.path)
                        Darwin.rename(tmpKey.path, keyUrl.path)
                        Darwin.rename(tmpCert.path, certUrl.path)
                    }
                }
            }
        }

        // Snapshot macOS BrowseAllInterfaces / DisableAWDL once without spawning python3.
        let snapFile = STATE_DIR.appendingPathComponent("prev_defaults.json")
        if !fm.fileExists(atPath: snapFile.path) {
            let targets: [(String, String)] = [
                ("com.apple.NetworkBrowser", "BrowseAllInterfaces"),
                ("com.apple.Sharing", "BrowseAllInterfaces"),
                ("com.apple.Sharing", "DisableAWDL"),
            ]
            var snapshot: [String: [String: Any]] = [:]
            for (domain, key) in targets {
                let entryKey = "\(domain):\(key)"
                if let val = CFPreferencesCopyAppValue(key as CFString, domain as CFString) {
                    let raw: String
                    if let num = val as? NSNumber {
                        raw = num.stringValue
                    } else {
                        raw = String(describing: val)
                    }
                    snapshot[entryKey] = ["present": true, "raw": raw]
                } else {
                    snapshot[entryKey] = ["present": false]
                }
            }
            if let data = try? JSONSerialization.data(withJSONObject: snapshot) {
                _ = writeAtomicPrivateFile(data: data, to: snapFile)
            }
        }
        CFPreferencesSetAppValue("BrowseAllInterfaces" as CFString, kCFBooleanTrue, "com.apple.NetworkBrowser" as CFString)
        CFPreferencesAppSynchronize("com.apple.NetworkBrowser" as CFString)
        CFPreferencesSetAppValue("BrowseAllInterfaces" as CFString, kCFBooleanTrue, "com.apple.Sharing" as CFString)
        CFPreferencesSetAppValue("DisableAWDL" as CFString, nil, "com.apple.Sharing" as CFString)
        CFPreferencesAppSynchronize("com.apple.Sharing" as CFString)

        let downloadsPath = fm.homeDirectoryForCurrentUser.appendingPathComponent("Downloads").path
        let logUrl = STATE_DIR.appendingPathComponent("daemon.log")
        if !fm.fileExists(atPath: logUrl.path) {
            fm.createFile(atPath: logUrl.path, contents: nil, attributes: [.posixPermissions: 0o600])
        }
        let logHandle = try? FileHandle(forWritingTo: logUrl)
        _ = try? logHandle?.seekToEnd()

        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: rustBin)
        var env = ProcessInfo.processInfo.environment
        env["GLIDEDROP_STATE_DIR"] = STATE_DIR.path
        proc.environment = env
        // Keep --cert cert.pem and --script-path glidedrop.sh so daemon.pid verification matches.
        var serveArgs = [
            "serve",
            "--cert", certUrl.path,
            "--key", keyUrl.path,
            "--port", "0",
            "--downloads", downloadsPath,
            "--script-path", SCRIPT_PATH,
        ]
        if env["SKIP_UDP_DISCOVERY"] == "1" { serveArgs.append("--no-udp") }
        if env["SKIP_AWDL_DISCOVERY"] == "1" { serveArgs.append("--no-awdl") }
        proc.arguments = serveArgs
        proc.standardInput = FileHandle.nullDevice
        proc.standardOutput = logHandle ?? FileHandle.nullDevice
        proc.standardError = logHandle ?? FileHandle.nullDevice
        if (try? proc.run()) != nil {
            let pidData = Data("\(proc.processIdentifier)\n".utf8)
            _ = writeAtomicPrivateFile(data: pidData, to: STATE_DIR.appendingPathComponent("daemon.pid"))
        }
        try? logHandle?.close()
    }

    func toggleDaemons(_ turnOn: Bool) {
        toggleGeneration += 1
        let gen = toggleGeneration
        isTogglingDaemon = true
        transferStatus = turnOn ? "Starting P2P radio…" : "Pausing P2P radio…"
        receiverRunning = turnOn
        saveMacSettings(autoAccept: autoAccept, visible: turnOn, deviceName: macDeviceName, themeMode: themeMode)
        syncInteropBridge()
        if turnOn {
            BleGlideDropDaemon.shared?.startAdvertisingAndScanning()
            BleGlideDropDaemon.shared?.rescanNow()
            AwdlLoopbackBridge.syncVisibility(true)
        } else {
            AwdlLoopbackBridge.syncVisibility(false)
            BleGlideDropDaemon.shared?.stopAdvertisingAndScanning()
            activePeers = []
            selectedPeerId = nil
            peerStatusSummary = "0 Nearby Devices • Radio Paused"
        }
        daemonControlQueue.async { [weak self] in
            guard let self = self else { return }
            if turnOn {
                self.restartReceiverDirect()
            } else {
                self.stopHttpAndMdnsDaemons()
            }
            DispatchQueue.main.async {
                guard self.toggleGeneration == gen else { return }
                self.isTogglingDaemon = false
                self.refreshSlow()
                self.transferStatus = turnOn
                    ? "Radio active (5 GHz Wi-Fi Direct • BLE L2CAP)"
                    : "Radio paused"
            }
        }
    }

    func cancelActiveTransfer() {
        cancelRequestedUntil = Date().timeIntervalSince1970 + 4.0
        let flag = STATE_DIR.appendingPathComponent("cancel_transfer.flag")
        ensurePrivateStateDir(STATE_DIR)
        let cancellationPublished = String(Date().timeIntervalSince1970).data(using: .utf8).map { data in
            withCancelTransferFlock {
                writeAtomicPrivateFile(data: data, to: flag)
            } ?? false
        } ?? false
        if let ask = pendingAsk {
            pendingAsk = nil
            if ask.isInterop {
                InteropBridgeManager.shared.submitDecision(id: ask.id, accept: false)
            }
        }
        _ = InteropBridgeManager.shared.cancelActiveTransfers()
        BleGlideDropDaemon.shared?.cancelActivePing()
        let hadP2pSession = FileManager.default.fileExists(atPath: STATE_DIR.appendingPathComponent("active_p2p_session.json").path)
            || FileManager.default.fileExists(atPath: STATE_DIR.appendingPathComponent("wp2p_authorized_session.json").path)
        let procToStop = activeSendProcess
        activeSendProcess = nil
        let ffiCancelToSet = activeFfiCancelToken
        activeFfiCancelToken = 0
        if ffiCancelToSet > 0 {
            RustCoreFfi.shared.cancelSet(ffiCancelToSet)
        }
        let senderToStop = activeInProcessSender
        activeInProcessSender = nil
        writeProgressJson(active: false)
        isTransferring = false
        interopLiveProgressActive = false
        interopProgressUpdatedAt = 0
        liveProgress = nil
        quickShareOutgoingPinPrompt = nil
        transferStatus = cancellationPublished ? "Cancellation requested" : "Could not request cancellation"
        DispatchQueue.global(qos: .userInitiated).async {
            senderToStop?.cancelFromWatchdog(message: "[BLE-Send] Cancellation requested; transfer status unknown")
            self.terminateTrackedSendProcesses(primary: procToStop)
            waitForTcpResetGraceBeforeWifiRestore(
                maxWaitSeconds: 0.45,
                hadP2pSession: hadP2pSession,
                waitSendProcesses: true
            )
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("transfer_progress.json"))
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("wp2p_authorized_session.json"))
            writeProgressJson(active: false)
            restoreMacInternetWifi()
        }
    }

    func enableMacWifi() {
        let wifiDev = getWifiInterfaceName()
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/sbin/networksetup")
            p.arguments = ["-setairportpower", wifiDev, "on"]
            try? p.run()
            p.waitUntilExit()
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.8) {
                self?.refreshSlow()
                self?.rescanNow()
            }
        }
    }

    func openBluetoothSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.BluetoothSettings") {
            NSWorkspace.shared.open(url)
        }
    }

    func openBluetoothPrivacySettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Bluetooth") {
            NSWorkspace.shared.open(url)
        }
    }

    // ========================================================================
    // Staged File Queue (Never Auto-Sends Until User Clicks Send)
    // ========================================================================
    private func inspectFolderTreeStats(atPath rootPath: String) -> (fileCount: Int, subfolderCount: Int, totalBytes: Int64)? {
        let fm = FileManager.default
        let maxItems = 1_000_000
        let maxDepth = 64
        var fileCount = 0
        var subfolderCount = 0
        var totalBytes: Int64 = 0
        var stack: [(path: String, depth: Int)] = [(rootPath, 1)]
        while let current = stack.popLast() {
            if current.depth > maxDepth { return nil }
            guard let names = try? fm.contentsOfDirectory(atPath: current.path) else { continue }
            for name in names {
                if name == ".DS_Store" || name == "Thumbs.db" || name == "desktop.ini" || name.hasPrefix("._") {
                    continue
                }
                let childPath = (current.path as NSString).appendingPathComponent(name)
                if let attrs = try? fm.attributesOfItem(atPath: childPath),
                   let type = attrs[.type] as? FileAttributeType {
                    if type == .typeSymbolicLink { continue }
                    if type == .typeDirectory {
                        subfolderCount += 1
                        if current.depth + 1 <= maxDepth {
                            stack.append((childPath, current.depth + 1))
                        }
                    } else if type == .typeRegular {
                        fileCount += 1
                        totalBytes += max(Int64(0), (attrs[.size] as? NSNumber)?.int64Value ?? 0)
                        if fileCount > maxItems { return nil }
                    }
                }
            }
        }
        return (fileCount, subfolderCount, totalBytes)
    }

    func stagePathsOrUrls(_ rawItems: [String], switchToSendTab: Bool = true) {
        let existingPaths = Set(stagedItems.map { $0.pathOrUrl })
        var immediateItems: [MacStagedItem] = []
        var dirCandidates: [(path: String, name: String)] = []
        var skippedInvalid = 0
        for raw in rawItems {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            if existingPaths.contains(trimmed) { continue }
            let lower = trimmed.lowercased()
            let looksLikeHttp = lower.hasPrefix("http://") || lower.hasPrefix("https://")
            let safeUrl = parseSafeExternalWebUrl(trimmed)
            let isUrl = (safeUrl != nil)
            if looksLikeHttp && !isUrl {
                skippedInvalid += 1
                continue
            }
            var itemIsDir = false
            if !isUrl {
                var isDir: ObjCBool = false
                guard FileManager.default.fileExists(atPath: trimmed, isDirectory: &isDir) else {
                    skippedInvalid += 1
                    continue
                }
                itemIsDir = isDir.boolValue
            }
            let normalizedValue = safeUrl?.absoluteString ?? trimmed
            if existingPaths.contains(normalizedValue) || immediateItems.contains(where: { $0.pathOrUrl == normalizedValue }) || dirCandidates.contains(where: { $0.path == normalizedValue }) {
                continue
            }
            let dispName = isUrl ? normalizedValue : URL(fileURLWithPath: normalizedValue).lastPathComponent
            if itemIsDir {
                dirCandidates.append((normalizedValue, dispName))
            } else {
                let size: Int64 = isUrl
                    ? Int64(normalizedValue.utf8.count)
                    : ((try? FileManager.default.attributesOfItem(atPath: normalizedValue)[.size] as? Int64) ?? 0)
                let cat = inferMacCategory(pathOrUrl: normalizedValue, isUrl: isUrl)
                immediateItems.append(MacStagedItem(
                    id: UUID().uuidString,
                    pathOrUrl: normalizedValue,
                    name: dispName,
                    sizeBytes: size,
                    isUrl: isUrl,
                    category: cat
                ))
            }
        }
        if !immediateItems.isEmpty {
            stagedItems.append(contentsOf: immediateItems)
        }
        if switchToSendTab {
            selectedTab = 0
            onRequestFrontWindow?()
        }
        if dirCandidates.isEmpty {
            if !immediateItems.isEmpty {
                transferStatus = "\(totalStagedFileCount) file(s) selected (\(formatByteSize(totalStagedBytes))) — click Send to start"
            } else if skippedInvalid > 0 {
                transferStatus = "Skipped unsupported URL or missing item"
            }
            return
        }
        let firstFolder = dirCandidates[0].name
        transferStatus = "Scanning \"\(firstFolder)\"…"
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            guard let self = self else { return }
            var scannedFolders: [MacStagedItem] = []
            var skippedOversized = 0
            for cand in dirCandidates {
                if let stats = self.inspectFolderTreeStats(atPath: cand.path) {
                    scannedFolders.append(MacStagedItem(
                        id: UUID().uuidString,
                        pathOrUrl: cand.path,
                        name: cand.name,
                        sizeBytes: stats.totalBytes,
                        isUrl: false,
                        category: "Folder",
                        isFolder: true,
                        fileCount: stats.fileCount,
                        subfolderCount: stats.subfolderCount
                    ))
                } else {
                    skippedOversized += 1
                }
            }
            DispatchQueue.main.async {
                let seen = Set(self.stagedItems.map { $0.pathOrUrl })
                let uniqueNew = scannedFolders.filter { !seen.contains($0.pathOrUrl) }
                if !uniqueNew.isEmpty {
                    self.stagedItems.append(contentsOf: uniqueNew)
                }
                if !uniqueNew.isEmpty || !immediateItems.isEmpty {
                    if skippedOversized > 0 {
                        self.transferStatus = "\(self.totalStagedFileCount) file(s) selected — skipped \(skippedOversized) oversized folder(s)"
                    } else {
                        self.transferStatus = "\(self.totalStagedFileCount) file(s) selected (\(formatByteSize(self.totalStagedBytes))) — click Send to start"
                    }
                } else if skippedOversized > 0 {
                    self.transferStatus = "Folder exceeds limit (max 1,000,000 items / depth 64)"
                }
            }
        }
    }

    func removeStagedItem(_ id: String) {
        for item in stagedItems where item.id == id {
            if tempStagedFiles.remove(item.pathOrUrl) != nil {
                try? FileManager.default.removeItem(atPath: item.pathOrUrl)
            }
        }
        stagedItems.removeAll { $0.id == id }
        if stagedItems.isEmpty {
            userExplicitlySelectedPeer = false
            showDestinationPickerModal = false
            transferStatus = "Queue cleared"
        }
    }

    func clearStagedItems() {
        for item in stagedItems {
            if tempStagedFiles.remove(item.pathOrUrl) != nil {
                try? FileManager.default.removeItem(atPath: item.pathOrUrl)
            }
        }
        stagedItems.removeAll()
        userExplicitlySelectedPeer = false
        showDestinationPickerModal = false
        transferStatus = "Queue cleared"
    }

    func selectTargetPeer(_ peerId: String) {
        selectedPeerId = peerId
        userExplicitlySelectedPeer = true
    }

    var isTargetEffectivelySelected: Bool {
        if activePeers.count <= 1 || userExplicitlySelectedPeer {
            return true
        }
        if let pid = pinnedPeerId, selectedPeer?.id == pid {
            return true
        }
        return false
    }

    func triggerSendWithTargetCheck() {
        guard !stagedItems.isEmpty, !isTransferring else { return }
        if activePeers.count > 1 && (!isTargetEffectivelySelected || selectedPeer == nil) {
            showDestinationPickerModal = true
        } else if let target = selectedPeer ?? activePeers.first {
            openProtocolPicker(for: target)
        } else {
            sendStagedItems()
        }
    }

    func openProtocolPicker(for peer: MacDiscoveredPeer) {
        guard !stagedItems.isEmpty, !isTransferring else { return }
        usbDisconnectFallback = nil
        protocolPickerPeer = peer
        protocolPickerOptions = defaultProbingMacProtocolOptions(for: peer)
        protocolPickerSelected = nil
        probeProtocols(for: peer, forceRefresh: true)
    }

    func dismissProtocolPicker() {
        protocolProbeGeneration += 1
        protocolPickerPeer = nil
        isProbingProtocols = false
    }

    func probeProtocols(for peer: MacDiscoveredPeer, forceRefresh: Bool = false) {
        protocolProbeGeneration += 1
        let gen = protocolProbeGeneration
        isProbingProtocols = true
        let payloadBytes = totalStagedBytes
        let wifiOn = wifiPoweredOn
        let hasFolder = stagedFolderCount > 0
        let lsEnabled = localSendEnabled
        let qsEnabled = quickShareEnabled
        protocolProber.probe(
            peer: peer,
            payloadBytes: payloadBytes,
            wifiPoweredOn: wifiOn,
            forceRefresh: forceRefresh,
            hasFolderItem: hasFolder,
            localSendEnabled: lsEnabled,
            quickShareEnabled: qsEnabled
        ) { [weak self] options in
            DispatchQueue.main.async {
                guard let self = self, self.protocolProbeGeneration == gen else { return }
                self.isProbingProtocols = false
                self.protocolPickerOptions = options
                let available = options.filter { $0.status == .available }
                if let current = self.protocolPickerSelected,
                   available.contains(where: { $0.protocolKind == current }) {
                    // keep user selection
                } else {
                    self.protocolPickerSelected = available.first(where: { $0.recommended })?.protocolKind
                        ?? available.first?.protocolKind
                }
            }
        }
    }

    func chooseFilesForCategory(title: String, types: [UTType]) {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = true
        panel.title = "Select \(title)"
        panel.prompt = "Add to Queue"
        if !types.isEmpty {
            panel.allowedContentTypes = types
        }
        NSApp.activate(ignoringOtherApps: true)
        if panel.runModal() == .OK {
            stagePathsOrUrls(panel.urls.map { $0.path })
        }
    }

    func chooseFolders() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = true
        panel.title = "Select Folders to Send"
        panel.prompt = "Add Folder"
        NSApp.activate(ignoringOtherApps: true)
        if panel.runModal() == .OK {
            stagePathsOrUrls(panel.urls.map { $0.path })
        }
    }

    func stageFinderSelection() {
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let script = """
            tell application "Finder"
                set selList to selection as list
                set outPaths to ""
                repeat with anItem in selList
                    try
                        set p to POSIX path of (anItem as alias)
                        set outPaths to outPaths & p & linefeed
                    end try
                end repeat
                return outPaths
            end tell
            """
            let (_, out) = runProcessCapture("/usr/bin/osascript", ["-e", script])
            let paths = out
                .split(separator: "\n")
                .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            DispatchQueue.main.async {
                guard let self = self else { return }
                if paths.isEmpty {
                    self.transferStatus = "No file selected in Finder"
                    self.onRequestFrontWindow?()
                } else {
                    self.stagePathsOrUrls(paths)
                }
            }
        }
    }

    func stageInlineText(_ rawText: String) {
        let trimmed = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if let safeUrl = parseSafeExternalWebUrl(trimmed) {
            stagePathsOrUrls([safeUrl.absoluteString])
            return
        }
        if stagedItems.contains(where: { $0.isText && $0.pathOrUrl == trimmed }) {
            selectedTab = 0
            onRequestFrontWindow?()
            return
        }
        let preview = sanitizeHistoryField(trimmed)
        let shortPreview = preview.count > 42 ? "\(preview.prefix(42))…" : (preview.isEmpty ? "Text Snippet" : preview)
        let item = MacStagedItem(
            id: UUID().uuidString,
            pathOrUrl: trimmed,
            name: shortPreview,
            sizeBytes: Int64(trimmed.utf8.count),
            isUrl: false,
            isText: true,
            category: "TEXT"
        )
        stagedItems.append(item)
        selectedTab = 0
        onRequestFrontWindow?()
        transferStatus = "\(totalStagedFileCount) item(s) selected (\(formatByteSize(totalStagedBytes))) — click Send to start"
    }

    func stageImageDataAsTempPng(_ pngData: Data, prefix: String = "Clipboard") {
        let stamp = Int(Date().timeIntervalSince1970)
        let suffix = UUID().uuidString.prefix(8)
        let tmpFile = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("\(prefix)-\(stamp)-\(suffix).png")
        if writeAtomicPrivateFile(data: pngData, to: tmpFile) {
            tempStagedFiles.insert(tmpFile.path)
            stagePathsOrUrls([tmpFile.path])
        }
    }

    func stageClipboard() {
        if let fileUrls = NSPasteboard.general.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL],
           !fileUrls.isEmpty {
            stagePathsOrUrls(fileUrls.map { $0.path })
            return
        }
        if let images = NSPasteboard.general.readObjects(forClasses: [NSImage.self], options: nil) as? [NSImage],
           let img = images.first,
           let tiff = img.tiffRepresentation,
           let rep = NSBitmapImageRep(data: tiff),
           let pngData = rep.representation(using: .png, properties: [:]) {
            stageImageDataAsTempPng(pngData, prefix: "Clipboard")
            return
        }
        guard let clip = NSPasteboard.general.string(forType: .string)?.trimmingCharacters(in: .whitespacesAndNewlines),
              !clip.isEmpty else {
            transferStatus = "Clipboard is empty"
            return
        }
        stageInlineText(clip)
    }

    func stageUrlOrNoteInput() {
        let trimmed = urlInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        urlInput = ""
        showLinkComposer = false
        stageInlineText(trimmed)
    }

    func sendStagedItems(protocol chosenProtocol: MacTransferProtocol? = nil) {
        guard !stagedItems.isEmpty, !isTransferring else { return }
        usbDisconnectFallback = nil
        localSendPinPrompt = nil
        quickShareOutgoingPinPrompt = nil
        let itemsToSend = stagedItems
        var args = itemsToSend.map { $0.pathOrUrl }
        let totalBytes = max(1, itemsToSend.reduce(Int64(0)) { $0 + $1.sizeBytes })
        let count = itemsToSend.reduce(0) { $0 + ($1.isFolder ? max(1, $1.fileCount) : 1) }
        let firstItem = itemsToSend[0]
        let firstName = firstItem.isFolder ? "\(firstItem.name)/ (\(firstItem.fileCount) files)" : firstItem.name
        let summaryLabel = itemsToSend.count > 1 ? "\(firstName) + \(itemsToSend.count - 1) more" : firstName
        let chosenPeer = selectedPeer
        let targetName = chosenPeer?.name ?? "Nearby Device"
        let targetPeerId: String = {
            guard let peer = chosenPeer else { return "" }
            switch chosenProtocol {
            case .lan:
                return peer.desktopPeerId ?? peer.id
            case .usb:
                return peer.desktopPeerId ?? peer.usbPeerId ?? peer.id
            case .p2p, .ble, .localSend, .quickShare:
                return peer.blePeerId ?? peer.desktopPeerId ?? peer.id
            case .none:
                return peer.id
            }
        }()

        clearCancelFlag()
        cancelRequestedUntil = 0
        sendGeneration += 1
        let gen = sendGeneration
        isTransferring = true
        let hasFiles = itemsToSend.contains(where: { !$0.isUrl && !$0.isText })
        let connectingPhase: String = {
            switch chosenProtocol {
            case .usb:
                return "Connecting to \(targetName) via USB Cable…"
            case .lan:
                return "Connecting to \(targetName) via Same Wi-Fi…"
            case .ble:
                return "Connecting to \(targetName) via Bluetooth LE…"
            case .localSend:
                return "Connecting to \(targetName) via LocalSend v2…"
            case .quickShare:
                return "Connecting to \(targetName) via Quick Share…"
            case .p2p, .none:
                return (hasFiles && totalBytes >= 65_536)
                    ? "Connecting to \(targetName) via 5 GHz Wi-Fi Direct…"
                    : "Connecting to \(targetName)…"
            }
        }()
        let initialConnecting = MacLiveProgress(
            direction: "Sending",
            fileName: summaryLabel,
            fileCount: count,
            doneBytes: 0,
            totalBytes: totalBytes,
            speedBps: 0,
            etaSeconds: 0,
            percent: 0,
            phase: connectingPhase,
            peerName: targetName,
            isConnecting: true
        )
        liveProgress = initialConnecting
        writeProgressJson(
            active: true,
            direction: "Sending",
            fileName: summaryLabel,
            fileCount: count,
            doneBytes: 0,
            totalBytes: totalBytes,
            speedBps: 0,
            etaSeconds: 0,
            percent: 0,
            phase: connectingPhase,
            peerName: targetName,
            isConnecting: true
        )
        transferStatus = connectingPhase
        writeTxInProgressLock()
        BleGlideDropDaemon.shared?.cancelActivePing()

        if chosenProtocol == .localSend || chosenProtocol == .quickShare {
            sendInteropStagedItems(
                protocol: chosenProtocol!,
                peer: chosenPeer,
                itemsToSend: itemsToSend,
                args: args,
                totalBytes: totalBytes,
                count: count,
                summaryLabel: summaryLabel,
                targetName: targetName,
                gen: gen,
                clearQueueOnSuccess: true
            )
            return
        }

        // Materialize inline plain text items as temp .txt files only when sending over native GlideDrop transports
        func materializeInlineTextPath(_ text: String) -> String? {
            let stamp = Int(Date().timeIntervalSince1970)
            let suffix = UUID().uuidString.prefix(8)
            let tmpFile = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("Clipboard-\(stamp)-\(suffix).txt")
            if let d = text.data(using: .utf8), writeAtomicPrivateFile(data: d, to: tmpFile) {
                tempStagedFiles.insert(tmpFile.path)
                return tmpFile.path
            }
            return nil
        }

        var nativeArgs: [String] = []
        var fileUrls: [URL] = []
        var sendUrls: [String] = []
        for item in itemsToSend {
            if item.isUrl {
                sendUrls.append(item.pathOrUrl)
                nativeArgs.append(item.pathOrUrl)
            } else if item.isText {
                if let p = materializeInlineTextPath(item.pathOrUrl) {
                    fileUrls.append(URL(fileURLWithPath: p))
                    nativeArgs.append(p)
                }
            } else {
                fileUrls.append(URL(fileURLWithPath: item.pathOrUrl))
                nativeArgs.append(item.pathOrUrl)
            }
        }
        args = nativeArgs

        let useInProcessBle = (chosenProtocol == .ble) || (
            chosenProtocol == .p2p && (
                chosenPeer == nil ||
                chosenPeer?.blePeerId != nil ||
                chosenPeer?.platform?.lowercased() == "android"
            )
        )
        if useInProcessBle, BleGlideDropDaemon.shared != nil {
            let rawTargetId = targetPeerId.isEmpty ? nil : targetPeerId
            let protoWire = chosenProtocol?.wireId ?? "p2p"
            DispatchQueue.global(qos: .userInitiated).async {
                let runningSender = BleGlideDropDaemon.runInProcessBleSend(
                    files: fileUrls,
                    urls: sendUrls,
                    preferredPeerId: rawTargetId,
                    requestedProtocol: protoWire
                ) { exitCode, outMsg in
                    try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
                    writeProgressJson(active: false)
                    let outcome = transferExitOutcome(exitCode: exitCode)
                    let wasDeclined = (exitCode == 43)
                    clearCancelFlag()
                    ensurePrivateStateDir(STATE_DIR)
                    _ = writeAtomicPrivateFile(data: Data((outMsg + "\n").utf8), to: STATE_DIR.appendingPathComponent("tx-send.log"))
                    let ok = outcome == .success
                    DispatchQueue.main.async {
                        guard self.sendGeneration == gen else { return }
                        self.activeInProcessSender = nil
                        self.isTransferring = false
                        self.liveProgress = nil
                        if outcome == .deliveryStatusUnknown {
                            self.transferStatus = "Transfer stopped; delivery status unknown"
                        } else if wasDeclined {
                            self.transferStatus = "Transfer declined by \(targetName)"
                        } else if ok {
                            for sentPath in args where self.tempStagedFiles.remove(sentPath) != nil {
                                try? FileManager.default.removeItem(atPath: sentPath)
                            }
                            self.stagedItems.removeAll()
                            self.userExplicitlySelectedPeer = false
                            self.showDestinationPickerModal = false
                            self.transferStatus = "Sent \(summaryLabel) to \(targetName)"
                        } else {
                            if outMsg.isEmpty {
                                self.transferStatus = "Transfer failed: Open GlideDrop on the receiving device and try again"
                            } else {
                                let friendly = friendlyTransferErrorMessage(outMsg, incoming: false)
                                self.transferStatus = friendly.isCancelled ? friendly.message : "Transfer failed: \(friendly.message)"
                            }
                        }
                    }
                    if needsMacInternetWifiRestore() {
                        restoreMacInternetWifi()
                    }
                    DispatchQueue.main.async {
                        self.refreshSlow()
                    }
                }
                DispatchQueue.main.async {
                    if self.sendGeneration == gen {
                        self.activeInProcessSender = runningSender
                    }
                }
            }
            return
        }

        DispatchQueue.global(qos: .userInitiated).async {
            let p = Process()
            let directBin = ((chosenProtocol == .lan || chosenProtocol == .usb) ? resolveTransportBinaryPath() : nil)
            p.executableURL = URL(fileURLWithPath: directBin ?? SCRIPT_PATH)
            var env = ProcessInfo.processInfo.environment
            env["SKIP_BLE_RESTART"] = "1"
            env["GLIDEDROP_STATE_DIR"] = STATE_DIR.path
            if !targetPeerId.isEmpty {
                env["GLIDEDROP_TARGET_PEER_ID"] = targetPeerId
            }
            if let proto = chosenProtocol {
                env["GLIDEDROP_PROTOCOL"] = proto.wireId
            }
            if chosenProtocol == .usb, let serial = chosenPeer?.usbSerial, isValidAdbSerial(serial) {
                env["GLIDEDROP_USB_SERIAL"] = serial
            }
            var cliArgs = ["send"]
            if let proto = chosenProtocol {
                cliArgs.append(contentsOf: ["--protocol", proto.wireId])
            }
            if chosenProtocol == .lan,
               let lHost = chosenPeer?.lanHost, !lHost.isEmpty,
               let lPort = chosenPeer?.lanPort, (1...65535).contains(lPort) {
                let endpoint = lHost.contains(":") ? "[\(lHost)]:\(lPort)" : "\(lHost):\(lPort)"
                cliArgs.append(contentsOf: ["--peer", endpoint])
            }
            if chosenProtocol == .lan || chosenProtocol == .usb {
                var resolvedPin: String? = chosenPeer?.tlsFingerprint.flatMap {
                    isValidSha256Fingerprint($0) ? normalizeSha256Fingerprint($0) : nil
                }
                if resolvedPin == nil && chosenProtocol == .usb {
                    let usbFile = STATE_DIR.appendingPathComponent("usb_peers.json")
                    if let d = try? Data(contentsOf: usbFile),
                       let raw = (try? JSONSerialization.jsonObject(with: d)) as? [String: [String: Any]] {
                        let targetSerial = chosenPeer?.usbSerial
                        let targetUsbId = chosenPeer?.usbPeerId ?? targetSerial.map { "usb-\($0)" }
                        for (k, v) in raw {
                            let entryId = (v["id"] as? String) ?? k
                            let entrySerial = v["serial"] as? String
                            let matches = (targetUsbId != nil && entryId == targetUsbId)
                                || (targetSerial != nil && entrySerial == targetSerial)
                            if matches, let fp = v["tlsFp"] as? String, isValidSha256Fingerprint(fp) {
                                resolvedPin = normalizeSha256Fingerprint(fp)
                                break
                            }
                        }
                    }
                }
                if let fp = resolvedPin {
                    ensurePrivateStateDir(STATE_DIR)
                    _ = writeAtomicPrivateFile(data: Data(fp.utf8), to: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt"))
                }
            }
            cliArgs.append("--")
            cliArgs.append(contentsOf: args)
            p.environment = env
            p.arguments = cliArgs
            let pipe = Pipe()
            p.standardOutput = pipe
            p.standardError = pipe
            DispatchQueue.main.async {
                guard self.sendGeneration == gen else { return }
                self.activeSendProcess = p
            }
            let outData: Data
            if (try? p.run()) != nil {
                self.registerSendProcess(p)
                defer { self.unregisterSendProcess(p) }
                try? pipe.fileHandleForWriting.close()
                outData = pipe.fileHandleForReading.readDataToEndOfFile()
                p.waitUntilExit()
            } else {
                try? pipe.fileHandleForWriting.close()
                outData = Data()
            }
            try? pipe.fileHandleForReading.close()
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            writeProgressJson(active: false)
            let outcome = transferExitOutcome(exitCode: p.terminationStatus)
            let wasDeclined = (p.terminationStatus == 43)
            clearCancelFlag()
            let txLogUrl = STATE_DIR.appendingPathComponent("tx-send.log")
            ensurePrivateStateDir(STATE_DIR)
            _ = writeAtomicPrivateFile(data: outData, to: txLogUrl)
            let out = String(data: outData, encoding: .utf8) ?? ""
            let lastLine = out
                .split(separator: "\n")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .last(where: { !$0.isEmpty }) ?? ""
            let isUsbDisconnect = (chosenProtocol == .usb) && (
                p.terminationStatus == 49
                    || out.lowercased().contains("usb cable disconnected")
                    || out.lowercased().contains("device offline")
                    || out.lowercased().contains("device not found")
            )
            let ok = outcome == .success
            DispatchQueue.main.async {
                guard self.sendGeneration == gen else { return }
                self.activeSendProcess = nil
                self.isTransferring = false
                self.liveProgress = nil
                if outcome == .deliveryStatusUnknown {
                    self.transferStatus = "Transfer stopped; delivery status unknown"
                } else if wasDeclined {
                    self.transferStatus = "Transfer declined by \(targetName)"
                } else if ok {
                    for sentPath in args where self.tempStagedFiles.remove(sentPath) != nil {
                        try? FileManager.default.removeItem(atPath: sentPath)
                    }
                    self.stagedItems.removeAll()
                    self.userExplicitlySelectedPeer = false
                    self.showDestinationPickerModal = false
                    self.transferStatus = "Sent \(summaryLabel) to \(targetName)"
                } else if isUsbDisconnect, let peer = chosenPeer {
                    let msg = "USB cable disconnected mid-transfer — partial transfer aborted cleanly; retry or switch to Same Wi-Fi / 5 GHz Direct."
                    self.transferStatus = msg
                    let canLan = (peer.lanHost?.isEmpty == false) && peer.lanPort > 0 && isIpInLocalLanSubnets(peer.lanHost!)
                    let canP2p = peer.p2pCapable && peer.psm > 0 && self.wifiPoweredOn
                    self.usbDisconnectFallback = MacUsbDisconnectFallback(
                        peer: peer,
                        message: msg,
                        canSwitchToLan: canLan,
                        canSwitchToP2p: canP2p
                    )
                } else {
                    if lastLine.isEmpty {
                        self.transferStatus = "Transfer failed: Open GlideDrop on the receiving device and try again"
                    } else {
                        let friendly = friendlyTransferErrorMessage(lastLine, incoming: false)
                        self.transferStatus = friendly.isCancelled ? friendly.message : "Transfer failed: \(friendly.message)"
                    }
                }
            }
            if needsMacInternetWifiRestore() {
                restoreMacInternetWifi()
            }
            DispatchQueue.main.async {
                self.refreshSlow()
            }
        }
    }

    func submitLocalSendPin(_ enteredPin: String) {
        guard let prompt = localSendPinPrompt else { return }
        let cleanPin = enteredPin.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanPin.isEmpty else { return }
        if prompt.peer.protocolFamily == .localSend && !prompt.peer.localSendHttps {
            localSendPinPrompt = nil
            localSendPinDraft = ""
            transferStatus = "Refused to send LocalSend PIN over unencrypted HTTP. Enable HTTPS on \(prompt.peer.name)."
            return
        }
        localSendPinPrompt = nil
        localSendPinDraft = ""
        clearCancelFlag()
        cancelRequestedUntil = 0
        sendGeneration += 1
        let gen = sendGeneration
        isTransferring = true
        let targetName = prompt.peer.name
        let phase = "Retrying \(targetName) with PIN…"
        transferStatus = phase
        liveProgress = MacLiveProgress(
            direction: "Sending",
            fileName: prompt.summaryLabel,
            fileCount: prompt.count,
            doneBytes: 0,
            totalBytes: prompt.totalBytes,
            speedBps: 0,
            etaSeconds: 0,
            percent: 0,
            phase: phase,
            peerName: targetName,
            isConnecting: true
        )
        writeProgressJson(
            active: true,
            direction: "Sending",
            fileName: prompt.summaryLabel,
            fileCount: prompt.count,
            doneBytes: 0,
            totalBytes: prompt.totalBytes,
            speedBps: 0,
            etaSeconds: 0,
            percent: 0,
            phase: phase,
            peerName: targetName,
            isConnecting: true
        )
        writeTxInProgressLock()
        sendInteropStagedItems(
            protocol: .localSend,
            peer: prompt.peer,
            itemsToSend: prompt.items,
            args: prompt.items.map { $0.pathOrUrl },
            totalBytes: prompt.totalBytes,
            count: prompt.count,
            summaryLabel: prompt.summaryLabel,
            targetName: targetName,
            gen: gen,
            localSendPin: cleanPin,
            clearQueueOnSuccess: true
        )
    }

    func autoRelayItemsToPinnedPeer(
        files: [String],
        texts: [String],
        sourceLabel: String,
        senderName: String,
        targetPeer: MacDiscoveredPeer
    ) {
        guard autoRelayToPinned, !isTransferring else { return }
        var sendFiles: [URL] = []
        var sendUrls: [String] = []
        var tempRelayFiles: [String] = []
        for f in files where FileManager.default.fileExists(atPath: f) {
            sendFiles.append(URL(fileURLWithPath: f))
        }
        for t in texts {
            let trimmed = t.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            if let safeUrl = parseSafeExternalWebUrl(trimmed) {
                sendUrls.append(safeUrl.absoluteString)
            } else {
                let stamp = Int(Date().timeIntervalSince1970)
                let suffix = UUID().uuidString.prefix(8)
                let tmpFile = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("Relay-\(stamp)-\(suffix).txt")
                if let d = trimmed.data(using: .utf8), writeAtomicPrivateFile(data: d, to: tmpFile) {
                    sendFiles.append(tmpFile)
                    tempRelayFiles.append(tmpFile.path)
                }
            }
        }
        guard !sendFiles.isEmpty || !sendUrls.isEmpty else { return }
        let totalCount = sendFiles.count + sendUrls.count
        let totalBytes: Int64 = max(1, sendFiles.reduce(Int64(0)) { acc, u in
            acc + ((try? FileManager.default.attributesOfItem(atPath: u.path)[.size] as? Int64) ?? 0)
        } + sendUrls.reduce(Int64(0)) { $0 + Int64($1.utf8.count) })
        let summary = "\(totalCount) relayed item(s)"
        let targetName = targetPeer.name

        clearCancelFlag()
        cancelRequestedUntil = 0
        sendGeneration += 1
        let gen = sendGeneration
        isTransferring = true
        let phase = "Auto-relaying \(sourceLabel) from \(senderName) to \(targetName)…"
        transferStatus = phase
        liveProgress = MacLiveProgress(
            direction: "Sending",
            fileName: summary,
            fileCount: totalCount,
            doneBytes: 0,
            totalBytes: totalBytes,
            speedBps: 0,
            etaSeconds: 0,
            percent: 0,
            phase: phase,
            peerName: targetName,
            isConnecting: true
        )
        writeTxInProgressLock()

        protocolProber.probe(
            peer: targetPeer,
            payloadBytes: totalBytes,
            wifiPoweredOn: wifiPoweredOn,
            forceRefresh: true,
            hasFolderItem: false,
            localSendEnabled: localSendEnabled,
            quickShareEnabled: quickShareEnabled
        ) { [weak self] options in
            guard let self = self else { return }
            let preferredOrder: [MacTransferProtocol] = [.usb, .lan, .p2p, .ble]
            let chosen = preferredOrder.first(where: { kind in
                options.contains(where: { $0.protocolKind == kind && $0.status == .available })
            }) ?? .p2p

            let cleanupRelayTemps = {
                for p in tempRelayFiles {
                    try? FileManager.default.removeItem(atPath: p)
                }
            }

            if (chosen == .ble || (chosen == .p2p && (targetPeer.blePeerId != nil || targetPeer.platform?.lowercased() == "android"))),
               BleGlideDropDaemon.shared != nil {
                let rawTargetId = targetPeer.blePeerId ?? targetPeer.desktopPeerId ?? targetPeer.id
                let runningSender = BleGlideDropDaemon.runInProcessBleSend(
                    files: sendFiles,
                    urls: sendUrls,
                    preferredPeerId: rawTargetId,
                    requestedProtocol: chosen.wireId
                ) { exitCode, outMsg in
                    cleanupRelayTemps()
                    try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
                    writeProgressJson(active: false)
                    let outcome = transferExitOutcome(exitCode: exitCode)
                    let ok = outcome == .success
                    clearCancelFlag()
                    DispatchQueue.main.async {
                        guard self.sendGeneration == gen else { return }
                        self.activeInProcessSender = nil
                        self.isTransferring = false
                        self.liveProgress = nil
                        if outcome == .deliveryStatusUnknown {
                            self.transferStatus = "Transfer stopped; delivery status unknown"
                        } else if ok {
                            self.transferStatus = "Relayed \(sourceLabel) items to \(targetName)"
                        } else {
                            self.transferStatus = "Auto-relay failed: \(outMsg.isEmpty ? "Unable to reach \(targetName)" : outMsg)"
                        }
                        self.refreshSlow()
                    }
                    if needsMacInternetWifiRestore() {
                        restoreMacInternetWifi()
                    }
                }
                DispatchQueue.main.async {
                    if self.sendGeneration == gen {
                        self.activeInProcessSender = runningSender
                    }
                }
                return
            }

            DispatchQueue.global(qos: .userInitiated).async {
                let p = Process()
                let directBin = ((chosen == .lan || chosen == .usb) ? resolveTransportBinaryPath() : nil)
                p.executableURL = URL(fileURLWithPath: directBin ?? SCRIPT_PATH)
                var env = ProcessInfo.processInfo.environment
                env["SKIP_BLE_RESTART"] = "1"
                env["GLIDEDROP_STATE_DIR"] = STATE_DIR.path
                let targetPeerId: String = {
                    switch chosen {
                    case .lan: return targetPeer.desktopPeerId ?? targetPeer.id
                    case .usb: return targetPeer.desktopPeerId ?? targetPeer.usbPeerId ?? targetPeer.id
                    default: return targetPeer.blePeerId ?? targetPeer.desktopPeerId ?? targetPeer.id
                    }
                }()
                env["GLIDEDROP_TARGET_PEER_ID"] = targetPeerId
                env["GLIDEDROP_PROTOCOL"] = chosen.wireId
                if chosen == .usb, let serial = targetPeer.usbSerial, isValidAdbSerial(serial) {
                    env["GLIDEDROP_USB_SERIAL"] = serial
                }
                var cliArgs = ["send", "--protocol", chosen.wireId]
                if chosen == .lan, let lHost = targetPeer.lanHost, !lHost.isEmpty, (1...65535).contains(targetPeer.lanPort) {
                    let ep = lHost.contains(":") ? "[\(lHost)]:\(targetPeer.lanPort)" : "\(lHost):\(targetPeer.lanPort)"
                    cliArgs.append(contentsOf: ["--peer", ep])
                }
                if (chosen == .lan || chosen == .usb), let fp = targetPeer.tlsFingerprint, isValidSha256Fingerprint(fp) {
                    ensurePrivateStateDir(STATE_DIR)
                    _ = writeAtomicPrivateFile(data: Data(normalizeSha256Fingerprint(fp).utf8), to: STATE_DIR.appendingPathComponent("pinned_peer_tls_fingerprint.txt"))
                }
                cliArgs.append("--")
                cliArgs.append(contentsOf: sendFiles.map { $0.path })
                cliArgs.append(contentsOf: sendUrls)
                p.environment = env
                p.arguments = cliArgs
                let pipe = Pipe()
                p.standardOutput = pipe
                p.standardError = pipe
                DispatchQueue.main.async {
                    if self.sendGeneration == gen { self.activeSendProcess = p }
                }
                if (try? p.run()) != nil {
                    self.registerSendProcess(p)
                    defer { self.unregisterSendProcess(p) }
                    try? pipe.fileHandleForWriting.close()
                    _ = pipe.fileHandleForReading.readDataToEndOfFile()
                    p.waitUntilExit()
                } else {
                    try? pipe.fileHandleForWriting.close()
                }
                try? pipe.fileHandleForReading.close()
                cleanupRelayTemps()
                try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
                writeProgressJson(active: false)
                let outcome = transferExitOutcome(exitCode: p.terminationStatus)
                let ok = outcome == .success
                clearCancelFlag()
                DispatchQueue.main.async {
                    guard self.sendGeneration == gen else { return }
                    self.activeSendProcess = nil
                    self.isTransferring = false
                    self.liveProgress = nil
                    if outcome == .deliveryStatusUnknown {
                        self.transferStatus = "Transfer stopped; delivery status unknown"
                    } else {
                        self.transferStatus = ok ? "Relayed \(sourceLabel) items to \(targetName)" : "Auto-relay to \(targetName) failed"
                    }
                    self.refreshSlow()
                }
                if needsMacInternetWifiRestore() {
                    restoreMacInternetWifi()
                }
            }
        }
    }

    private func sendInteropStagedItems(
        protocol chosenProtocol: MacTransferProtocol,
        peer: MacDiscoveredPeer?,
        itemsToSend: [MacStagedItem],
        args: [String],
        totalBytes: Int64,
        count: Int,
        summaryLabel: String,
        targetName: String,
        gen: Int,
        localSendPin: String? = nil,
        clearQueueOnSuccess: Bool = true
    ) {
        let host = peer?.lanHost?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let port: Int = {
            guard let peer = peer else { return 0 }
            if chosenProtocol == .localSend {
                return peer.localSendPort > 0 ? peer.localSendPort : peer.lanPort
            } else {
                return peer.quickSharePort > 0 ? peer.quickSharePort : peer.lanPort
            }
        }()
        guard !host.isEmpty, (1...65535).contains(port) else {
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            writeProgressJson(active: false)
            isTransferring = false
            liveProgress = nil
            transferStatus = "Transfer failed: missing peer address"
            return
        }
        if chosenProtocol == .localSend,
           let pin = localSendPin?.trimmingCharacters(in: .whitespacesAndNewlines),
           !pin.isEmpty,
           peer?.localSendHttps != true {
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            writeProgressJson(active: false)
            isTransferring = false
            liveProgress = nil
            transferStatus = "Refused to send LocalSend PIN over unencrypted HTTP. Enable HTTPS on \(targetName)."
            return
        }
        if RustCoreFfi.shared.isLoaded {
            let sendItemsArr: [[String: Any]] = itemsToSend.map { item in
                ["is_text": (item.isUrl || item.isText), "value": item.pathOrUrl]
            }
            var cfg: [String: Any] = [
                "protocol": chosenProtocol.wireId,
                "host": host,
                "port": port,
                "alias": macDeviceName.isEmpty ? "GlideDrop" : macDeviceName,
                "items": sendItemsArr,
            ]
            if chosenProtocol == .localSend {
                cfg["https"] = (peer?.localSendHttps == true)
                if let fp = peer?.localSendFingerprint, !fp.isEmpty {
                    cfg["fp"] = fp
                }
                if let pin = localSendPin?.trimmingCharacters(in: .whitespacesAndNewlines), !pin.isEmpty {
                    cfg["pin"] = pin
                }
            }
            if let cfgData = try? JSONSerialization.data(withJSONObject: cfg),
               let cfgJson = String(data: cfgData, encoding: .utf8) {
                let cancelTok = RustCoreFfi.shared.cancelCreate()
                self.activeFfiCancelToken = cancelTok
                DispatchQueue.global(qos: .userInitiated).async {
                    var sawPinEvent = false
                    var speedState: InteropSpeedState? = nil
                    let rawOut = RustCoreFfi.shared.interopSend(configJson: cfgJson, cancelHandle: cancelTok) { jsonLine in
                        guard let lineData = jsonLine.data(using: .utf8),
                              let obj = (try? JSONSerialization.jsonObject(with: lineData)) as? [String: Any],
                              let ev = (obj["event"] as? String) ?? (obj["type"] as? String) else { return }
                        if ev == "pin_required" {
                            sawPinEvent = true
                        } else if (ev == "pin" || ev == "pairing_pin"), let pin = obj["pin"] as? String, !pin.isEmpty {
                            DispatchQueue.main.async {
                                guard self.sendGeneration == gen else { return }
                                self.transferStatus = "Quick Share PIN: \(pin) — confirm on \(targetName)"
                                self.quickShareOutgoingPinPrompt = MacQuickSharePinPrompt(peerName: targetName, pin: pin, summaryLabel: summaryLabel)
                                self.liveProgress = MacLiveProgress(
                                    direction: "Sending", fileName: summaryLabel, fileCount: count,
                                    doneBytes: 0, totalBytes: totalBytes, speedBps: 0, etaSeconds: 0,
                                    percent: 0, phase: "Confirm PIN \(pin) on \(targetName)…",
                                    peerName: targetName, isConnecting: true
                                )
                            }
                        } else if ev == "progress" {
                            let fname = (obj["file"] as? String) ?? summaryLabel
                            let sessDoneNum = (obj["session_bytes_done"] as? NSNumber)?.int64Value
                            let sessTotalNum = (obj["session_total_bytes"] as? NSNumber)?.int64Value
                            let done = max(0, sessDoneNum ?? (obj["bytes_done"] as? NSNumber)?.int64Value ?? 0)
                            let resolvedTotal: Int64
                            if let st = sessTotalNum, st > 0 {
                                resolvedTotal = st
                            } else {
                                resolvedTotal = (obj["total_bytes"] as? NSNumber)?.int64Value ?? totalBytes
                            }
                            let tot = max(1, resolvedTotal)
                            let pct = min(100, max(0, Int((Double(done) / Double(tot)) * 100.0)))
                            let (speedBps, etaSeconds) = computeInteropSpeedAndEta(
                                state: &speedState,
                                now: Date().timeIntervalSince1970,
                                doneBytes: done,
                                totalBytes: tot
                            )
                            DispatchQueue.main.async {
                                guard self.sendGeneration == gen else { return }
                                if done > 0 { self.quickShareOutgoingPinPrompt = nil }
                                self.liveProgress = MacLiveProgress(
                                    direction: "Sending", fileName: fname, fileCount: count,
                                    doneBytes: done, totalBytes: tot, speedBps: speedBps, etaSeconds: etaSeconds,
                                    percent: pct, phase: "Sending \(fname)", peerName: targetName, isConnecting: false
                                )
                            }
                        }
                    }
                    RustCoreFfi.shared.cancelDestroy(cancelTok)
                    try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
                    writeProgressJson(active: false)
                    clearCancelFlag()

                    let outcome = parseInteropFfiOutcome(
                        rawOut: rawOut,
                        chosenProtocol: chosenProtocol,
                        sawPinEvent: sawPinEvent
                    )
                    DispatchQueue.main.async {
                        guard self.sendGeneration == gen else { return }
                        if self.activeFfiCancelToken == cancelTok { self.activeFfiCancelToken = 0 }
                        self.isTransferring = false
                        self.liveProgress = nil
                        self.quickShareOutgoingPinPrompt = nil
                        if outcome.cancelled {
                            self.transferStatus = "Transfer cancelled"
                        } else if outcome.ok {
                            for item in itemsToSend {
                                let logKind = item.isUrl ? "URL" : (item.isText ? "TEXT" : "FILE")
                                appendReceivedLog(kind: logKind, value: item.pathOrUrl, sizeBytes: item.sizeBytes, direction: "sent", peerName: targetName)
                            }
                            if clearQueueOnSuccess {
                                for sentPath in args where self.tempStagedFiles.remove(sentPath) != nil {
                                    try? FileManager.default.removeItem(atPath: sentPath)
                                }
                                self.stagedItems.removeAll()
                                self.userExplicitlySelectedPeer = false
                                self.showDestinationPickerModal = false
                            }
                            self.transferStatus = "Sent \(summaryLabel) to \(targetName)"
                        } else if outcome.pinRequired, let targetPeer = peer {
                            self.localSendPinDraft = ""
                            self.localSendPinPrompt = MacLocalSendPinPrompt(
                                peer: targetPeer, items: itemsToSend, summaryLabel: summaryLabel,
                                totalBytes: totalBytes, count: count, wrongAttempt: (localSendPin?.isEmpty == false)
                            )
                            self.transferStatus = "PIN required by \(targetName)"
                        } else {
                            let friendly = friendlyTransferErrorMessage(outcome.errorMessage, incoming: false)
                            self.transferStatus = friendly.isCancelled ? friendly.message : "Transfer failed: \(friendly.message)"
                        }
                        self.refreshSlow()
                    }
                }
                return
            }
        }
        guard let rustBin = resolveTransportBinaryPath() else {
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            writeProgressJson(active: false)
            isTransferring = false
            liveProgress = nil
            transferStatus = "Transfer failed: glidedrop-transport binary unavailable"
            return
        }

        var cliArgs = [
            "interop-send",
            "--protocol", chosenProtocol.wireId,
            "--host", host,
            "--port", String(port),
            "--alias", macDeviceName.isEmpty ? "GlideDrop" : macDeviceName
        ]
        var localSendPinEnv: String? = nil
        if chosenProtocol == .localSend {
            if peer?.localSendHttps == true {
                cliArgs.append("--https")
            }
            if let fp = peer?.localSendFingerprint, !fp.isEmpty {
                cliArgs.append(contentsOf: ["--fp", fp])
            }
            if let pin = localSendPin?.trimmingCharacters(in: .whitespacesAndNewlines), !pin.isEmpty {
                localSendPinEnv = pin
            }
        }
        for item in itemsToSend {
            if item.isUrl || item.isText {
                cliArgs.append(contentsOf: ["--text", item.pathOrUrl])
            } else {
                cliArgs.append(contentsOf: ["--file", item.pathOrUrl])
            }
        }

        DispatchQueue.global(qos: .userInitiated).async {
            let p = Process()
            p.executableURL = URL(fileURLWithPath: rustBin)
            p.arguments = cliArgs
            if let pinEnv = localSendPinEnv {
                var procEnv = ProcessInfo.processInfo.environment
                procEnv["GLIDEDROP_LOCALSEND_PIN"] = pinEnv
                p.environment = procEnv
            }
            let outPipe = Pipe()
            let errPipe = Pipe()
            p.standardOutput = outPipe
            p.standardError = errPipe

            DispatchQueue.main.async {
                guard self.sendGeneration == gen else { return }
                self.activeSendProcess = p
            }

            guard (try? p.run()) != nil else {
                try? outPipe.fileHandleForWriting.close()
                try? outPipe.fileHandleForReading.close()
                try? errPipe.fileHandleForWriting.close()
                try? errPipe.fileHandleForReading.close()
                try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
                writeProgressJson(active: false)
                DispatchQueue.main.async {
                    guard self.sendGeneration == gen else { return }
                    self.activeSendProcess = nil
                    self.isTransferring = false
                    self.liveProgress = nil
                    self.quickShareOutgoingPinPrompt = nil
                    self.transferStatus = "Transfer failed: unable to launch transport binary"
                }
                return
            }
            self.registerSendProcess(p)
            defer { self.unregisterSendProcess(p) }
            try? outPipe.fileHandleForWriting.close()
            try? errPipe.fileHandleForWriting.close()

            var resultOk: Bool? = nil
            var resultError: String? = nil
            var pinRequired = false
            var buffer = Data()
            let readHandle = outPipe.fileHandleForReading
            while true {
                let chunk = readHandle.availableData
                if chunk.isEmpty { break }
                buffer.append(chunk)
                while let nlRange = buffer.firstRange(of: Data([0x0A])) {
                    let lineData = buffer.subdata(in: 0..<nlRange.lowerBound)
                    buffer.removeSubrange(0..<nlRange.upperBound)
                    guard !lineData.isEmpty,
                          let obj = (try? JSONSerialization.jsonObject(with: lineData)) as? [String: Any],
                          let ev = (obj["event"] as? String) ?? (obj["type"] as? String) else {
                        continue
                    }
                    if ev == "pin_required" {
                        pinRequired = true
                    } else if (ev == "pin" || ev == "pairing_pin"), let pin = obj["pin"] as? String, !pin.isEmpty {
                        DispatchQueue.main.async {
                            guard self.sendGeneration == gen else { return }
                            let phase = "Confirm PIN \(pin) on \(targetName)…"
                            self.transferStatus = "Quick Share PIN: \(pin) — confirm on \(targetName)"
                            self.quickShareOutgoingPinPrompt = MacQuickSharePinPrompt(
                                peerName: targetName,
                                pin: pin,
                                summaryLabel: summaryLabel
                            )
                            self.liveProgress = MacLiveProgress(
                                direction: "Sending",
                                fileName: summaryLabel,
                                fileCount: count,
                                doneBytes: 0,
                                totalBytes: totalBytes,
                                speedBps: 0,
                                etaSeconds: 0,
                                percent: 0,
                                phase: phase,
                                peerName: targetName,
                                isConnecting: true
                            )
                        }
                    } else if ev == "progress" {
                        let fname = (obj["file"] as? String) ?? summaryLabel
                        let done = (obj["bytes_done"] as? NSNumber)?.int64Value ?? 0
                        let tot = max(1, (obj["total_bytes"] as? NSNumber)?.int64Value ?? totalBytes)
                        let pct = min(100, max(0, Int((Double(done) / Double(tot)) * 100.0)))
                        DispatchQueue.main.async {
                            guard self.sendGeneration == gen else { return }
                            if done > 0 {
                                self.quickShareOutgoingPinPrompt = nil
                            }
                            self.liveProgress = MacLiveProgress(
                                direction: "Sending",
                                fileName: fname,
                                fileCount: count,
                                doneBytes: done,
                                totalBytes: tot,
                                speedBps: 0,
                                etaSeconds: 0,
                                percent: pct,
                                phase: "Sending \(fname)",
                                peerName: targetName,
                                isConnecting: false
                            )
                        }
                    } else if ev == "result" {
                        resultOk = obj["ok"] as? Bool
                        resultError = obj["error"] as? String
                    }
                }
            }
            try? readHandle.close()
            let errData = errPipe.fileHandleForReading.readDataToEndOfFile()
            try? errPipe.fileHandleForReading.close()
            p.waitUntilExit()

            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            writeProgressJson(active: false)
            let outcome = transferExitOutcome(exitCode: p.terminationStatus)
            clearCancelFlag()

            let errText = String(data: errData, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let ok = outcome == .success && (resultOk ?? true)
            let failureDetail = resultError ?? (errText.isEmpty ? "Transfer failed" : errText)
            let errLower = failureDetail.lowercased()
            if !ok && chosenProtocol == .localSend && (pinRequired || errLower.contains("401") || errLower.contains("pin")) {
                pinRequired = true
            }

            DispatchQueue.main.async {
                guard self.sendGeneration == gen else { return }
                self.activeSendProcess = nil
                self.isTransferring = false
                self.liveProgress = nil
                self.quickShareOutgoingPinPrompt = nil
                if outcome == .deliveryStatusUnknown {
                    self.transferStatus = "Transfer stopped; delivery status unknown"
                } else if ok {
                    for item in itemsToSend {
                        let logKind = item.isUrl ? "URL" : (item.isText ? "TEXT" : "FILE")
                        appendReceivedLog(
                            kind: logKind,
                            value: item.pathOrUrl,
                            sizeBytes: item.sizeBytes,
                            direction: "sent",
                            peerName: targetName
                        )
                    }
                    if clearQueueOnSuccess {
                        for sentPath in args where self.tempStagedFiles.remove(sentPath) != nil {
                            try? FileManager.default.removeItem(atPath: sentPath)
                        }
                        self.stagedItems.removeAll()
                        self.userExplicitlySelectedPeer = false
                        self.showDestinationPickerModal = false
                    }
                    self.transferStatus = "Sent \(summaryLabel) to \(targetName)"
                } else if pinRequired, let targetPeer = peer {
                    self.localSendPinDraft = ""
                    self.localSendPinPrompt = MacLocalSendPinPrompt(
                        peer: targetPeer,
                        items: itemsToSend,
                        summaryLabel: summaryLabel,
                        totalBytes: totalBytes,
                        count: count,
                        wrongAttempt: (localSendPin?.isEmpty == false)
                    )
                    self.transferStatus = "PIN required by \(targetName)"
                } else {
                    let friendly = friendlyTransferErrorMessage(failureDetail, incoming: false)
                    self.transferStatus = friendly.isCancelled ? friendly.message : "Transfer failed: \(friendly.message)"
                }
                self.refreshSlow()
            }
        }
    }

    func startBrowserShareSetup() {
        guard !stagedItems.isEmpty else {
            transferStatus = "Select at least one file or link to share via browser"
            return
        }
        if let active = browserShareState, active.active {
            browserSharePinDraft = ""
            browserShareSetupVisible = false
            browserShareSheetVisible = true
            return
        }
        browserSharePinDraft = ""
        browserShareSetupVisible = true
    }

    func startBrowserShare(pin: String? = nil) {
        guard !stagedItems.isEmpty else {
            transferStatus = "Select at least one file or link to share via browser"
            return
        }
        let chosenPin = macNormalizeSharePin(pin ?? browserSharePinDraft)
        activeBrowserSharePin = chosenPin
        browserSharePinDraft = ""
        browserShareSetupVisible = false
        browserShareMode = (normalizeMacRelayUrl(relayWorkerUrl) != nil) ? "wan" : "lan"
        browserShareEditingRelay = false
        browserShareSheetVisible = true
        editingRelayUrl = relayWorkerUrl
        browserShareEngine.start(
            stagedItems: stagedItems,
            senderName: macDeviceName,
            relayWorkerUrl: relayWorkerUrl,
            pin: chosenPin
        ) { [weak self] st in
            self?.browserShareState = st
        }
    }

    var activeBrowserSharePinSnapshot: String {
        activeBrowserSharePin
    }

    func stopBrowserShare() {
        browserShareSetupVisible = false
        browserShareSheetVisible = false
        browserSharePinDraft = ""
        activeBrowserSharePin = ""
        browserShareEngine.stop()
        browserShareState = nil
    }

    func saveRelayWorkerUrl(_ url: String) {
        let clean = url.trimmingCharacters(in: .whitespacesAndNewlines)
        saveMacRelayUrl(clean)
        let resolved = loadMacRelayUrl()
        relayWorkerUrl = resolved
        editingRelayUrl = resolved
    }

    var currentAppVersion: String {
        (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String)
            .flatMap { $0.isEmpty ? nil : $0 } ?? "1.1.8"
    }

    var activeModalUpdateInfo: MacUpdateInfo? {
        switch updateState {
        case .available(let info):
            return info
        case .readyToInstall(_, let info):
            return info
        case .downloading, .verifying, .failed:
            return lastUpdateInfo
        default:
            return nil
        }
    }

    func refreshCacheSize() {
        daemonControlQueue.async { [weak self] in
            let bytes = macCalculateCacheBytes(stateDir: STATE_DIR)
            DispatchQueue.main.async {
                self?.cacheSizeBytes = bytes
            }
        }
    }

    func clearCache() {
        cacheStatusText = "Clearing…"
        daemonControlQueue.async { [weak self] in
            let freed = macClearTemporaryCache(stateDir: STATE_DIR)
            let remaining = macCalculateCacheBytes(stateDir: STATE_DIR)
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.cacheSizeBytes = remaining
                self.cacheStatusText = freed > 0 ? "Cleared \(formatByteSize(freed))" : "Cache already clean"
            }
        }
    }

    func setAutoCheckUpdates(_ enabled: Bool) {
        let wasEnabled = autoCheckUpdates
        autoCheckUpdates = enabled
        saveMacSettings(
            autoAccept: autoAccept,
            visible: loadMacSettings().visible,
            deviceName: macDeviceName,
            themeMode: themeMode,
            glassIntensity: glassIntensity,
            backgroundStyle: backgroundStyle,
            autoCheckUpdates: enabled
        )
        if !wasEnabled && enabled && lastUpdateInfo == nil {
            checkForUpdates(manual: false)
        }
    }

    func checkForUpdates(manual: Bool) {
        guard !updateCheckInFlight else { return }
        if case .downloading = updateState { return }
        if case .verifying = updateState { return }
        updateCheckInFlight = true
        if manual {
            updateState = .checking
        }
        let curVer = currentAppVersion
        MacUpdateDownloader.fetchLatestRelease(currentVersion: curVer) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.updateCheckInFlight = false
                switch result {
                case .success(let info):
                    if info.isUpdateAvailable {
                        self.lastUpdateInfo = info
                        self.updateState = .available(info)
                        self.updateModalVisible = true
                    } else {
                        self.updateState = .upToDate(version: curVer)
                    }
                case .failure(let err):
                    if manual {
                        self.updateState = .failed(err.localizedDescription)
                    } else {
                        self.updateState = .idle
                    }
                }
            }
        }
    }

    private var updateDownloadGeneration: Int = 0

    func downloadAndInstallUpdate() {
        guard let info = activeModalUpdateInfo else { return }
        lastUpdateInfo = info
        updateDownloadGeneration += 1
        let gen = updateDownloadGeneration
        updateState = .downloading(progress: 0.0, downloadedBytes: 0, totalBytes: info.assetSizeBytes)
        updateDownloader.downloadAndVerify(
            info: info,
            stateDir: STATE_DIR,
            onProgress: { [weak self] prog, done, total in
                DispatchQueue.main.async {
                    guard let self = self, self.updateDownloadGeneration == gen, case .downloading = self.updateState else { return }
                    self.updateState = .downloading(progress: prog, downloadedBytes: done, totalBytes: total)
                }
            },
            onVerifying: { [weak self] in
                DispatchQueue.main.async {
                    guard let self = self, self.updateDownloadGeneration == gen, case .downloading = self.updateState else { return }
                    self.updateState = .verifying
                }
            },
            completion: { [weak self] result in
                DispatchQueue.main.async {
                    guard let self = self, self.updateDownloadGeneration == gen else { return }
                    switch result {
                    case .success(let fileUrl):
                        self.updateState = .readyToInstall(fileUrl: fileUrl, info: info)
                        self.refreshCacheSize()
                        self.openVerifiedUpdateInstaller(fileUrl)
                    case .failure(let err):
                        let nsErr = err as NSError
                        if (nsErr.domain == "MacAppUpdate" || nsErr.domain == NSURLErrorDomain) && nsErr.code == NSURLErrorCancelled {
                            if case .downloading = self.updateState {
                                self.updateState = .available(info)
                            }
                            self.refreshCacheSize()
                            return
                        }
                        self.updateState = .failed(err.localizedDescription)
                        self.refreshCacheSize()
                    }
                }
            }
        )
    }

    func openVerifiedUpdateInstaller(_ fileUrl: URL) {
        switch MacUpdateDownloader.verifyStagedInstallerBeforeOpen(fileUrl) {
        case .success(let verifiedUrl):
            NSWorkspace.shared.open(verifiedUrl)
        case .failure(let err):
            updateState = .failed(err.localizedDescription)
            refreshCacheSize()
        }
    }

    func cancelUpdateDownload() {
        guard case .downloading = updateState else { return }
        updateDownloadGeneration += 1
        updateDownloader.cancel()
        updateState = lastUpdateInfo.map(MacUpdateState.available) ?? .idle
        refreshCacheSize()
    }

    func dismissUpdateModal() {
        if case .verifying = updateState {
            return
        }
        cancelUpdateDownload()
        updateModalVisible = false
    }

    func openQrShareLink(_ raw: String) -> Bool {
        browserShareReceiver.onStateChanged = { [weak self] st in
            self?.qrReceiveState = st
        }
        browserShareReceiver.onFileSaved = { [weak self] _ in
            self?.refreshSlow()
        }
        return browserShareReceiver.openLink(raw, trustedRelayUrl: relayWorkerUrl)
    }

    func confirmQrCustomRelay() {
        browserShareReceiver.confirmCustomRelay()
    }

    func submitQrReceivePin(_ pin: String) {
        browserShareReceiver.submitPin(pin)
    }

    func downloadQrFile(_ index: Int) {
        browserShareReceiver.downloadFile(index: index)
    }

    func downloadAllQrFiles() {
        browserShareReceiver.downloadAll()
    }

    func cancelQrDownload() {
        browserShareReceiver.cancelDownload()
    }

    func closeQrReceive() {
        browserShareReceiver.close()
        qrReceiveState = nil
    }

    func handleScannedQrCode(_ raw: String) {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        qrScannerVisible = false
        if openQrShareLink(trimmed) {
            return
        }
        if parseSafeExternalWebUrl(trimmed) != nil {
            pendingScannedQrUrl = trimmed
        } else {
            let pb = NSPasteboard.general
            pb.clearContents()
            pb.setString(trimmed, forType: .string)
            transferStatus = "Copied scanned QR text to clipboard"
        }
    }
}

struct MacGlideDropMainView: View {
    @ObservedObject var vm: MacGlideDropViewModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    @Environment(\.colorSchemeContrast) private var contrast
    @FocusState private var historySearchFocused: Bool
    @Namespace private var tabNS

    private var p: MacThemePalette { vm.palette }

    var body: some View {
        let bannerTransition: AnyTransition = reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top))
        let modalTransition: AnyTransition = reduceMotion
            ? .opacity
            : .asymmetric(
                insertion: .scale(scale: 0.98).combined(with: .opacity).animation(.spring(response: 0.24, dampingFraction: 0.86)),
                removal: .opacity.animation(.easeOut(duration: 0.15))
            )
        GeometryReader { geo in
            let isWide = geo.size.width >= 820
            let isCompactHeader = geo.size.width < 640
            ZStack {
                MacLiquidGlassBackdrop(
                    palette: p,
                    backgroundStyle: vm.backgroundStyle,
                    glassStyle: vm.glassStyle,
                    glassIntensity: vm.glassIntensity
                )

                ZStack(alignment: .bottom) {
                    VStack(spacing: 0) {
                        topHeaderBar(isCompact: isCompactHeader)
                            .frame(maxWidth: 1180)
                            .padding(.horizontal, isWide ? 28 : 20)
                            .padding(.top, 16)
                            .padding(.bottom, 12)
                            .frame(maxWidth: .infinity)

                        if !vm.bluetoothAuthorized || !vm.bluetoothPoweredOn || !vm.wifiPoweredOn {
                            systemReadinessBanner
                                .frame(maxWidth: 1180)
                                .padding(.horizontal, isWide ? 28 : 20)
                                .padding(.bottom, 10)
                                .frame(maxWidth: .infinity)
                                .transition(bannerTransition)
                        }

                        if let prog = vm.liveProgress {
                            liveConnectionBridgeCard(prog)
                                .frame(maxWidth: 1180)
                                .padding(.horizontal, isWide ? 28 : 20)
                                .padding(.bottom, 10)
                                .frame(maxWidth: .infinity)
                                .transition(bannerTransition)
                        } else if vm.isTransferring {
                            liveConnectionBridgeCard(MacLiveProgress(
                                direction: "Sending",
                                fileName: vm.stagedItems.first?.name ?? "Transfer",
                                fileCount: max(1, vm.stagedItems.count),
                                doneBytes: 0,
                                totalBytes: max(1, vm.totalStagedBytes),
                                speedBps: 0,
                                etaSeconds: 0,
                                percent: 0,
                                phase: vm.transferStatus,
                                peerName: vm.selectedPeer?.name ?? "Nearby Device",
                                isConnecting: true
                            ))
                            .frame(maxWidth: 1180)
                            .padding(.horizontal, isWide ? 28 : 20)
                            .padding(.bottom, 10)
                            .frame(maxWidth: .infinity)
                            .transition(bannerTransition)
                        } else if let usbErr = vm.usbDisconnectFallback {
                            usbDisconnectFallbackBanner(usbErr)
                                .frame(maxWidth: 1180)
                                .padding(.horizontal, isWide ? 28 : 20)
                                .padding(.bottom, 10)
                                .frame(maxWidth: .infinity)
                                .transition(bannerTransition)
                        } else if !vm.transferStatus.isEmpty && vm.transferStatus != "Select files to review, then click Send" {
                            statusFeedbackBanner(vm.transferStatus)
                                .frame(maxWidth: 1180)
                                .padding(.horizontal, isWide ? 28 : 20)
                                .padding(.bottom, 10)
                                .frame(maxWidth: .infinity)
                                .transition(bannerTransition)
                        }

                        if let bShare = vm.browserShareState, bShare.active, !vm.browserShareSheetVisible {
                            activeBrowserShareBanner(bShare)
                                .frame(maxWidth: 1180)
                                .padding(.horizontal, isWide ? 28 : 20)
                                .padding(.bottom, 10)
                                .frame(maxWidth: .infinity)
                                .transition(bannerTransition)
                        }

                        if vm.selectedTab == 1 {
                            FileExplorerMacView(vm: vm, explorer: vm.fileExplorer, isWide: isWide)
                                .frame(maxWidth: 1180, maxHeight: .infinity)
                                .padding(.horizontal, isWide ? 28 : 20)
                                .padding(.top, 4)
                                .padding(.bottom, 96)
                                .frame(maxWidth: .infinity, maxHeight: .infinity)
                                .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: vm.selectedTab)
                        } else {
                            ScrollView {
                                VStack(spacing: 14) {
                                    switch vm.selectedTab {
                                    case 0:
                                        sendTabContent(isWide: isWide)
                                    case 2:
                                        receiveRadarTabContent(isWide: isWide)
                                    case 3:
                                        historyTabContent(isWide: isWide)
                                    default:
                                        settingsTabContent(isWide: isWide)
                                    }
                                }
                                .frame(maxWidth: 1180)
                                .padding(.horizontal, isWide ? 28 : 20)
                                .padding(.top, 8)
                                .padding(.bottom, 128)
                                .frame(maxWidth: .infinity)
                            }
                            .mask(
                                GeometryReader { scrollGeo in
                                    let h = max(1, scrollGeo.size.height)
                                    let fadeStart = max(0, min(1, (h - 112) / h))
                                    let fadeEnd = max(fadeStart, min(1, (h - 86) / h))
                                    LinearGradient(
                                        stops: [
                                            .init(color: .black, location: 0.0),
                                            .init(color: .black, location: fadeStart),
                                            .init(color: .clear, location: fadeEnd),
                                            .init(color: .clear, location: 1.0)
                                        ],
                                        startPoint: .top,
                                        endPoint: .bottom
                                    )
                                }
                            )
                            .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: vm.selectedTab)
                        }
                    }

                    bottomTabBar
                }
                .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.liveProgress != nil || vm.isTransferring)
                .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: !vm.bluetoothAuthorized || !vm.bluetoothPoweredOn || !vm.wifiPoweredOn)
                .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: vm.usbDisconnectFallback != nil)
                .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: vm.browserShareState?.active == true && !vm.browserShareSheetVisible)
                .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: vm.transferStatus)
                .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: vm.effectiveIsDark)

                if vm.showDestinationPickerModal && !vm.activePeers.isEmpty {
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                        .onTapGesture {
                            vm.showDestinationPickerModal = false
                        }
                    destinationPickerModal
                        .padding(28)
                        .transition(modalTransition)
                }

                if let pickerPeer = vm.protocolPickerPeer {
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                        .onTapGesture {
                            vm.dismissProtocolPicker()
                        }
                    MacProtocolPickerSheet(
                        p: p,
                        peerName: pickerPeer.name,
                        payloadSummary: "\(vm.totalStagedFileCount) \(vm.totalStagedFileCount == 1 ? "file" : "files") · \(formatByteSize(vm.totalStagedBytes))",
                        options: vm.protocolPickerOptions,
                        selectedProtocol: vm.protocolPickerSelected,
                        isProbing: vm.isProbingProtocols,
                        onSelect: { proto in
                            vm.protocolPickerSelected = proto
                        },
                        onRefresh: {
                            vm.probeProtocols(for: pickerPeer, forceRefresh: true)
                        },
                        onConfirm: { chosen in
                            vm.dismissProtocolPicker()
                            vm.sendStagedItems(protocol: chosen)
                        },
                        onCancel: {
                            vm.dismissProtocolPicker()
                        }
                    )
                    .padding(28)
                    .transition(modalTransition)
                }

                if vm.browserShareSetupVisible {
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                        .onTapGesture { vm.browserShareSetupVisible = false }
                    let setupCount = vm.stagedItems.reduce(0) { $0 + ($1.isFolder ? max(1, $1.fileCount) : 1) }
                    let setupBytes = vm.stagedItems.reduce(Int64(0)) { $0 + max($1.sizeBytes, Int64($1.isUrl ? $1.pathOrUrl.utf8.count : 0)) }
                    MacBrowserShareSetupSheet(
                        p: p,
                        fileCount: setupCount,
                        totalBytes: setupBytes,
                        pinDraft: $vm.browserSharePinDraft,
                        onCreateLink: {
                            vm.startBrowserShare()
                        },
                        onCancel: {
                            vm.browserShareSetupVisible = false
                        }
                    )
                    .padding(28)
                    .transition(modalTransition)
                }

                if let bShare = vm.browserShareState, bShare.active, vm.browserShareSheetVisible {
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                        .onTapGesture { vm.browserShareSheetVisible = false }
                    MacBrowserShareSheet(
                        p: p,
                        state: bShare,
                        relayWorkerUrl: $vm.relayWorkerUrl,
                        mode: $vm.browserShareMode,
                        relayDraft: $vm.editingRelayUrl,
                        editingRelay: $vm.browserShareEditingRelay,
                        pinDraft: $vm.browserSharePinDraft,
                        onCopyLink: { url in
                            let pb = NSPasteboard.general
                            pb.clearContents()
                            pb.setString(url, forType: .string)
                            vm.transferStatus = "Copied share link to clipboard"
                        },
                        onSaveRelayUrl: { newUrl in
                            vm.saveRelayWorkerUrl(newUrl)
                            vm.startBrowserShare(pin: vm.activeBrowserSharePinSnapshot)
                        },
                        onUpdatePin: { newPin in
                            vm.startBrowserShare(pin: newPin)
                        },
                        onMinimize: {
                            vm.browserShareSheetVisible = false
                        },
                        onStopSharing: {
                            vm.stopBrowserShare()
                        }
                    )
                    .padding(28)
                    .transition(modalTransition)
                }

                if vm.updateModalVisible, let updateInfo = vm.activeModalUpdateInfo {
                    let updateBusy: Bool = {
                        switch vm.updateState {
                        case .downloading, .verifying:
                            return true
                        default:
                            return false
                        }
                    }()
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                        .onTapGesture {
                            if !updateBusy {
                                vm.dismissUpdateModal()
                            }
                        }
                    MacAppUpdateModal(
                        p: p,
                        info: updateInfo,
                        state: vm.updateState,
                        onDownloadAndInstall: {
                            vm.downloadAndInstallUpdate()
                        },
                        onCancelDownload: {
                            vm.cancelUpdateDownload()
                        },
                        onOpenInstaller: { fileUrl in
                            vm.openVerifiedUpdateInstaller(fileUrl)
                        },
                        onLater: {
                            vm.dismissUpdateModal()
                        }
                    )
                    .padding(28)
                    .transition(modalTransition)
                }

                if vm.qrScannerVisible {
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                        .onTapGesture { vm.qrScannerVisible = false }
                    MacQrScannerSheet(
                        p: p,
                        onDetected: { scanned in
                            vm.handleScannedQrCode(scanned)
                        },
                        onCancel: {
                            vm.qrScannerVisible = false
                        }
                    )
                    .padding(28)
                    .transition(modalTransition)
                }

                if let rxState = vm.qrReceiveState, rxState.active {
                    let rxBusy = (rxState.phase == .downloading || rxState.phase == .verifyingPin)
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                        .onTapGesture {
                            if !rxBusy {
                                vm.closeQrReceive()
                            }
                        }
                    MacInAppQrReceiveSheet(
                        p: p,
                        state: rxState,
                        onConfirmCustomRelay: {
                            vm.confirmQrCustomRelay()
                        },
                        onSubmitPin: { pin in
                            vm.submitQrReceivePin(pin)
                        },
                        onDownloadFile: { idx in
                            vm.downloadQrFile(idx)
                        },
                        onDownloadAll: {
                            vm.downloadAllQrFiles()
                        },
                        onCancelDownload: {
                            vm.cancelQrDownload()
                        },
                        onOpenDownloads: {
                            let dl = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
                                ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Downloads")
                            NSWorkspace.shared.open(dl)
                        },
                        onClose: {
                            vm.closeQrReceive()
                        }
                    )
                    .id(rxState.sessionId)
                    .padding(28)
                    .transition(modalTransition)
                }

                if let qsPrompt = vm.quickShareOutgoingPinPrompt {
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                    quickSharePinVerificationModal(qsPrompt)
                        .padding(28)
                        .transition(modalTransition)
                }

                if let pinPrompt = vm.localSendPinPrompt {
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                        .onTapGesture {
                            vm.localSendPinPrompt = nil
                        }
                    localSendPinModal(pinPrompt)
                        .padding(28)
                        .transition(modalTransition)
                }

                if let ask = vm.pendingAsk {
                    p.modalScrim
                        .ignoresSafeArea()
                        .accessibilityHidden(true)
                        .transition(.opacity)
                    incomingAskModal(ask)
                        .padding(28)
                        .transition(modalTransition)
                }
            }
            .environment(\.macGlassIntensity, vm.glassIntensity)
            .environment(\.macGlassStyle, vm.glassStyle)
            .environment(\.macWindowVisible, vm.isMainWindowVisible)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.pendingAsk != nil)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.localSendPinPrompt != nil)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.quickShareOutgoingPinPrompt != nil)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.browserShareSheetVisible)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.browserShareSetupVisible)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.updateModalVisible)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.qrScannerVisible)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.qrReceiveState != nil)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.protocolPickerPeer != nil)
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.showDestinationPickerModal)
            .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: vm.showLinkComposer)
        }
        .frame(minWidth: 550, idealWidth: 940, minHeight: 680, idealHeight: 720)
        .preferredColorScheme(vm.themeMode == "system" ? nil : (vm.themeMode == "dark" ? .dark : .light))
        .confirmationDialog(
            "Clear transfer history?",
            isPresented: $vm.showClearHistoryConfirm,
            titleVisibility: .visible
        ) {
            Button("Clear History", role: .destructive) {
                clearHistoryLog(filter: vm.historyFilter)
                vm.historyEntries = vm.historyEntries.filter { e in
                    switch vm.historyFilter {
                    case 1: return e.isOutgoing
                    case 2: return !e.isOutgoing
                    default: return false
                    }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This removes entries from the History list. Files saved in ~/Downloads will not be deleted.")
        }
        .alert(
            "Open Scanned Link?",
            isPresented: Binding(
                get: { vm.pendingScannedQrUrl != nil },
                set: { if !$0 { vm.pendingScannedQrUrl = nil } }
            )
        ) {
            Button("Open in Browser") {
                if let raw = vm.pendingScannedQrUrl, let url = URL(string: raw) {
                    NSWorkspace.shared.open(url)
                }
                vm.pendingScannedQrUrl = nil
            }
            Button("Copy Link") {
                if let raw = vm.pendingScannedQrUrl {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(raw, forType: .string)
                    vm.transferStatus = "Copied scanned link to clipboard"
                }
                vm.pendingScannedQrUrl = nil
            }
            Button("Cancel", role: .cancel) {
                vm.pendingScannedQrUrl = nil
            }
        } message: {
            Text(vm.pendingScannedQrUrl ?? "")
        }
    }

    // ========================================================================
    // Top Header Bar (GlideDrop Title + Radio Status + Day/Dark Toggle + Scan)
    // ========================================================================
    private func topHeaderBar(isCompact: Bool) -> some View {
        HStack(spacing: isCompact ? 8 : 12) {
            ZStack {
                Circle()
                    .fill(
                        LinearGradient(
                            colors: [p.indigo, p.catTeal],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    )
                    .frame(width: isCompact ? 34 : 40, height: isCompact ? 34 : 40)
                    .overlay(Circle().stroke(Color.white.opacity(p.isDark ? 0.22 : 0.45), lineWidth: 0.75))
                Image(systemName: "dot.radiowaves.left.and.right")
                    .font(.system(size: isCompact ? 15 : 17, weight: .bold))
                    .foregroundColor(.white)
                    .accessibilityHidden(true)
            }

            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 8) {
                    Text("GlideDrop")
                        .font(.system(size: isCompact ? 16 : 18, weight: .bold, design: .rounded))
                        .foregroundColor(p.textPrimary)
                    Button(action: { vm.toggleDaemons(!vm.receiverRunning) }) {
                        HStack(spacing: 5) {
                            Circle()
                                .fill(vm.receiverRunning ? p.emeraldText : p.amberText)
                                .frame(width: 6, height: 6)
                                .accessibilityHidden(true)
                            Text(vm.receiverRunning ? "Discoverable" : "Paused")
                                .font(.system(size: 11, weight: .semibold))
                                .foregroundColor(vm.receiverRunning ? p.emeraldText : p.amberText)
                        }
                        .padding(.horizontal, 9)
                        .padding(.vertical, 4)
                        .background(
                            Capsule()
                                .fill(vm.receiverRunning ? p.emeraldSubtle : p.amberSubtle)
                        )
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .help(vm.receiverRunning ? "Click to pause Discoverable Nearby" : "Click to turn on Discoverable Nearby")
                    .accessibilityHint("Toggles discoverability for nearby devices")
                }
                Text(vm.receiverRunning
                     ? "Discoverable as \"\(vm.macDeviceName)\" · ~/Downloads"
                     : "Not discoverable to nearby devices · Click Paused to resume")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundColor(p.textSecondary)
                    .lineLimit(1)
            }

            Spacer(minLength: 4)

            // Trailing Liquid Glass pill cluster (unified visual weight & spacing inside GlassEffectContainer)
            let headerPills = HStack(spacing: isCompact ? 6 : 8) {
                Button(action: { vm.toggleDayDarkQuick() }) {
                    HStack(spacing: isCompact ? 0 : 6) {
                        Image(systemName: p.isDark ? "sun.max.fill" : "moon.stars.fill")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.isDark ? p.amberText : p.indigoText)
                            .accessibilityHidden(true)
                        if !isCompact {
                            Text(p.isDark ? "Day" : "Dark")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(p.textPrimary)
                        }
                    }
                    .padding(.horizontal, isCompact ? 10 : 13)
                    .padding(.vertical, 7)
                    .macLiquidGlassCapsule(palette: p, interactive: true)
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .help("Switch between Day and Dark appearance")
                .accessibilityLabel(p.isDark ? "Switch to Day theme" : "Switch to Dark theme")
                .accessibilityHint("Changes GlideDrop color appearance")

                Button(action: { vm.qrScannerVisible = true }) {
                    HStack(spacing: isCompact ? 0 : 5) {
                        Image(systemName: "qrcode.viewfinder")
                            .font(.system(size: 12, weight: .semibold))
                            .accessibilityHidden(true)
                        if !isCompact {
                            Text("Scan QR")
                                .font(.system(size: 12, weight: .semibold))
                        }
                    }
                    .foregroundColor(p.textPrimary)
                    .padding(.horizontal, isCompact ? 10 : 13)
                    .padding(.vertical, 7)
                    .macLiquidGlassCapsule(palette: p, interactive: true)
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .help("Scan QR code")
                .accessibilityLabel("Scan QR code")
                .accessibilityHint("Opens camera or image picker to decode a GlideDrop share link")

                Button(action: { vm.rescanNow() }) {
                    HStack(spacing: isCompact ? 0 : 5) {
                        Image(systemName: "arrow.clockwise")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.indigoText)
                            .accessibilityHidden(true)
                        if !isCompact {
                            Text("Scan")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(p.textPrimary)
                        }
                    }
                    .padding(.horizontal, isCompact ? 10 : 13)
                    .padding(.vertical, 7)
                    .macLiquidGlassCapsule(palette: p, interactive: true)
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .help("Rescan nearby devices")
                .accessibilityLabel("Rescan nearby devices")
                .accessibilityHint("Restarts BLE and Wi-Fi Direct peer discovery")
            }

            if #available(macOS 26.0, *) {
                GlassEffectContainer(spacing: 12) {
                    headerPills
                }
            } else {
                headerPills
            }
        }
    }

    private var systemReadinessBanner: some View {
        var missing: [String] = []
        if !vm.bluetoothAuthorized { missing.append("Bluetooth Permission") }
        if !vm.bluetoothPoweredOn { missing.append("Bluetooth") }
        if !vm.wifiPoweredOn { missing.append("Wi-Fi") }

        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Circle()
                    .fill(p.amber)
                    .frame(width: 8, height: 8)
                Text("Turn on \(missing.joined(separator: " & "))")
                    .font(.system(size: 13.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Spacer()
            }
            Text("Bluetooth discovers nearby devices and 5 GHz Wi-Fi Direct transfers large files at full speed.")
                .font(.system(size: 12))
                .foregroundColor(p.textSecondary)
            HStack(spacing: 8) {
                if !vm.bluetoothAuthorized {
                    Button("Allow Bluetooth") { vm.openBluetoothPrivacySettings() }
                        .buttonStyle(.borderedProminent)
                        .tint(p.indigo)
                        .controlSize(.small)
                }
                if !vm.bluetoothPoweredOn {
                    Button("Turn On Bluetooth") { vm.openBluetoothSettings() }
                        .buttonStyle(.borderedProminent)
                        .tint(p.indigo)
                        .controlSize(.small)
                }
                if !vm.wifiPoweredOn {
                    Button("Turn On Wi-Fi") { vm.enableMacWifi() }
                        .buttonStyle(.borderedProminent)
                        .tint(p.indigo)
                        .controlSize(.small)
                }
                Spacer()
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 18, palette: p, highlightBorder: p.amber.opacity(0.60))
    }

    private func usbDisconnectFallbackBanner(_ fallback: MacUsbDisconnectFallback) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                Image(systemName: "cable.connector.slash")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundColor(p.amberText)
                Text(fallback.message)
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundColor(p.textPrimary)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer()
                Button(action: { vm.usbDisconnectFallback = nil }) {
                    Image(systemName: "xmark")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(p.textSecondary)
                        .frame(width: 26, height: 26)
                        .contentShape(Rectangle())
                }
                .buttonStyle(MacScaleButtonStyle())
                .accessibilityLabel("Dismiss USB disconnect alert")
            }
            HStack(spacing: 8) {
                Button("Retry USB") {
                    vm.selectTargetPeer(fallback.peer.id)
                    vm.usbDisconnectFallback = nil
                    vm.sendStagedItems(protocol: .usb)
                }
                .buttonStyle(.bordered)
                .controlSize(.small)

                if fallback.canSwitchToLan {
                    Button("Switch to Same Wi-Fi") {
                        vm.selectTargetPeer(fallback.peer.id)
                        vm.usbDisconnectFallback = nil
                        vm.sendStagedItems(protocol: .lan)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(p.indigo)
                    .controlSize(.small)
                }

                if fallback.canSwitchToP2p {
                    Button(action: {
                        vm.selectTargetPeer(fallback.peer.id)
                        vm.usbDisconnectFallback = nil
                        vm.sendStagedItems(protocol: .p2p)
                    }) {
                        Text("Switch to 5 GHz Direct")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.onTealAction)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 5)
                            .background(Capsule().fill(p.tealAction))
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .macContentCard(cornerRadius: 16, palette: p, highlightBorder: p.amber.opacity(0.65), borderWidth: 1)
    }

    private func activeBrowserShareBanner(_ state: MacBrowserShareState) -> some View {
        let activeUrl = (vm.browserShareMode == "wan" && state.relayConfigured && !state.wanUrl.isEmpty) ? state.wanUrl : state.localUrl
        return HStack(spacing: 10) {
            ZStack {
                RoundedRectangle(cornerRadius: 9, style: .continuous)
                    .fill(p.emeraldSubtle)
                    .frame(width: 32, height: 32)
                Image(systemName: "qrcode")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundColor(p.emeraldText)
            }
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text("Browser Link Active · \(state.fileCount) file(s)")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                    if state.pinProtected {
                        Text("· PIN")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundColor(p.indigoText)
                            .padding(.horizontal, 6)
                            .padding(.vertical, 2)
                            .background(Capsule().fill(p.indigoSubtle))
                    }
                }
                Text(state.bytesSent > 0
                     ? "\(state.statusText) · \(ByteCountFormatter.string(fromByteCount: state.bytesSent, countStyle: .file)) / \(ByteCountFormatter.string(fromByteCount: state.totalBytes, countStyle: .file))\(state.speedBytesPerSec > 0 ? " · \(macFormatSpeed(state.speedBytesPerSec))" : "")"
                     : (state.connectedBrowsers > 0 ? state.statusText : (state.relayConfigured ? state.relayStatus : state.statusText)))
                    .font(.system(size: 11.5).monospacedDigit())
                    .foregroundColor(p.textSecondary)
                    .lineLimit(1)
            }
            Spacer()
            Button("Show QR") {
                vm.browserShareSheetVisible = true
            }
            .buttonStyle(.borderedProminent)
            .tint(p.indigo)
            .fixedSize(horizontal: true, vertical: false)
            if !activeUrl.isEmpty {
                Button("Copy") {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(activeUrl, forType: .string)
                }
                .buttonStyle(.bordered)
                .fixedSize(horizontal: true, vertical: false)
            }
            Button("Stop") {
                vm.stopBrowserShare()
            }
            .buttonStyle(.bordered)
            .tint(p.danger)
            .fixedSize(horizontal: true, vertical: false)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .macContentCard(cornerRadius: 16, palette: p, highlightBorder: p.emerald.opacity(0.45), borderWidth: 0.9)
    }

    private func statusFeedbackBanner(_ message: String) -> some View {
        let lower = message.lowercased()
        let isWarning = lower.contains("aren't") || lower.contains("skipped") || lower.contains("blocked")
            || lower.contains("no longer") || lower.contains("failed") || lower.contains("declined")
            || lower.contains("cancelled") || lower.contains("offline") || lower.contains("refused")
            || lower.contains("no nearby") || lower.contains("timed out")
        let isSuccess = !isWarning && (lower.contains("sent") || lower.contains("delivered")
            || lower.contains("saved") || lower.contains("completed") || lower.contains("received"))
        let tint = isWarning ? p.amberText : (isSuccess ? p.emeraldText : p.indigoText)
        let strokeTint = isWarning ? p.amber : (isSuccess ? p.emerald : p.indigo)
        let bgTint = isWarning ? p.amberSubtle : (isSuccess ? p.emeraldSubtle : p.indigoSubtle)
        let iconName = isWarning ? "exclamationmark.triangle.fill" : (isSuccess ? "checkmark.circle.fill" : "info.circle.fill")
        return HStack(spacing: 10) {
            Image(systemName: iconName)
                .font(.system(size: 13, weight: .bold))
                .foregroundColor(tint)
            Text(message)
                .font(.system(size: 12.5, weight: .medium))
                .foregroundColor(p.textPrimary)
                .lineLimit(2)
            Spacer()
            if let rxNotice = vm.latestReceivedText,
               (lower.hasPrefix("received text from ") || lower.hasPrefix("received link from ")) {
                Button("Copy") {
                    let pb = NSPasteboard.general
                    pb.clearContents()
                    pb.setString(rxNotice.text, forType: .string)
                    vm.transferStatus = "Copied text from \(rxNotice.sender) to clipboard"
                    vm.latestReceivedText = nil
                }
                .buttonStyle(.borderedProminent)
                .tint(p.indigo)
                .controlSize(.small)
            }
            Button(action: {
                vm.latestReceivedText = nil
                vm.transferStatus = "Select files to review, then click Send"
            }) {
                Image(systemName: "xmark")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundColor(p.textSecondary)
                    .frame(width: 28, height: 28)
                    .contentShape(Rectangle())
            }
            .buttonStyle(MacScaleButtonStyle())
            .accessibilityLabel("Dismiss status message")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(bgTint)
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(strokeTint.opacity(0.45), lineWidth: 0.75))
        )
    }

    // ========================================================================
    // Compact Live Transfer Bridge Card
    // ========================================================================
    private func liveConnectionBridgeCard(_ prog: MacLiveProgress) -> some View {
        MacLiveTransferBridgeCard(
            prog: prog,
            macDeviceName: vm.macDeviceName,
            palette: p,
            reduceMotion: reduceMotion,
            onCancel: { vm.cancelActiveTransfer() }
        )
    }

    // ========================================================================
    // TAB 0: Send (Staged Queue + 2x3 Categories + Storage Donut + Primary CTA)
    // ========================================================================
    @ViewBuilder
    private func sendTabContent(isWide: Bool) -> some View {
        if isWide {
            HStack(alignment: .top, spacing: 16) {
                VStack(alignment: .leading, spacing: 14) {
                    if !vm.stagedItems.isEmpty {
                        stagedFilesQueueCard
                            .transition(.opacity.combined(with: .move(edge: .top)))
                    }
                    categoriesGridCard
                    if vm.showLinkComposer {
                        inlineLinkComposerCard
                            .transition(.opacity.combined(with: .move(edge: .top)))
                    }
                }
                .frame(maxWidth: .infinity)
                .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.stagedItems.count)

                VStack(alignment: .leading, spacing: 14) {
                    if vm.stagedItems.isEmpty {
                        if !vm.activePeers.isEmpty {
                            nearbyDevicesSendCard
                        }
                        storageOverviewCard
                        sendPrimaryActionRow
                    } else {
                        storageOverviewCard
                    }
                    recentlySentPreviewSection
                }
                .frame(maxWidth: .infinity)
            }
            .onDrop(of: [.fileURL, .url, .plainText, .image], isTargeted: $vm.isDropTargeted) { providers in
                handleDropToStage(providers)
            }
        } else {
            VStack(alignment: .leading, spacing: 14) {
                if !vm.stagedItems.isEmpty {
                    stagedFilesQueueCard
                        .transition(.opacity.combined(with: .move(edge: .top)))
                } else if !vm.activePeers.isEmpty {
                    nearbyDevicesSendCard
                        .transition(.opacity)
                }
                categoriesGridCard
                if vm.showLinkComposer {
                    inlineLinkComposerCard
                        .transition(.opacity.combined(with: .move(edge: .top)))
                }
                if vm.stagedItems.isEmpty {
                    sendPrimaryActionRow
                }
                storageOverviewCard
                recentlySentPreviewSection
            }
            .animation(reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.86), value: vm.stagedItems.count)
            .onDrop(of: [.fileURL, .url, .plainText, .image], isTargeted: $vm.isDropTargeted) { providers in
                handleDropToStage(providers)
            }
        }
    }

    private var sendPrimaryActionRow: some View {
        let sendBusy = vm.isTransferring && !vm.stagedItems.isEmpty
        return Button(action: {
            vm.chooseFilesForCategory(title: "Files", types: [])
        }) {
            HStack(spacing: 8) {
                Image(systemName: "paperplane.fill")
                    .font(.system(size: 13.5, weight: .bold))
                Text(sendBusy ? "Sending…" : "Select Files")
                    .font(.system(size: 14, weight: .semibold))
                    .lineLimit(1)
            }
            .foregroundColor(.white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 13)
            .background(
                Capsule().fill(p.indigo)
            )
        }
        .buttonStyle(MacScaleButtonStyle(isCapsule: true))
        .disabled(vm.isTransferring)
        .opacity(vm.isTransferring ? 0.55 : 1.0)
    }

    @ViewBuilder
    private var recentlySentPreviewSection: some View {
        let recentSent = vm.historyEntries.filter { $0.isOutgoing }.prefix(3)
        if !recentSent.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("Recently Sent")
                        .font(.system(size: 14, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Spacer()
                    Button("View all") {
                        vm.historyFilter = 2
                        vm.selectedTab = 3
                    }
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(p.indigoText)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
                ForEach(Array(recentSent)) { item in
                    compactHistoryRow(item)
                }
            }
        }
    }

    private var nearbyDevicesSendCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Destination Device (\(vm.activePeers.count) Nearby)")
                    .font(.system(size: 14.5, weight: .bold))
                    .monospacedDigit()
                    .foregroundColor(p.textPrimary)
                Spacer()
                Text("Select a device")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundColor(p.textSecondary)
            }
            ForEach(vm.activePeers) { peer in
                let isTargetPinned = (vm.pinnedPeerId == peer.id)
                let isSelected = (vm.activePeers.count == 1 || vm.userExplicitlySelectedPeer || isTargetPinned) && (vm.selectedPeer?.id == peer.id)
                let iconName = macPeerDeviceIconName(for: peer)
                HStack(spacing: 10) {
                    Button(action: { vm.selectTargetPeer(peer.id) }) {
                        HStack(spacing: 10) {
                            Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundColor(isSelected ? p.indigoText : p.textMuted)
                            Image(systemName: iconName)
                                .font(.system(size: 15, weight: .semibold))
                                .foregroundColor(p.indigoText)
                                .frame(width: 22)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(peer.name)
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(p.textPrimary)
                                    .lineLimit(2)
                                    .truncationMode(.tail)
                                    .layoutPriority(1)
                                HStack(spacing: 6) {
                                    macPeerBadgePill(peer)
                                    Text("\(peer.transport) · \(peer.rssi) dBm")
                                        .font(.system(size: 11.5).monospacedDigit())
                                        .foregroundColor(p.textSecondary)
                                        .lineLimit(1)
                                        .truncationMode(.tail)
                                }
                            }
                            Spacer()
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(MacScaleButtonStyle())
                    .accessibilityLabel("Select \(peer.name)")

                    macPeerPinButton(peer)

                    Button(action: {
                        vm.selectTargetPeer(peer.id)
                        if vm.stagedItems.isEmpty {
                            vm.chooseFilesForCategory(title: "Files for \(peer.name)", types: [])
                        } else {
                            vm.openProtocolPicker(for: peer)
                        }
                    }) {
                        Text(vm.stagedItems.isEmpty ? "Select Files" : "Send")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(vm.stagedItems.isEmpty ? p.indigoText : .white)
                            .padding(.horizontal, 13)
                            .padding(.vertical, 6)
                            .background(
                                Capsule()
                                    .fill(vm.stagedItems.isEmpty ? p.indigoSubtle : p.indigo)
                                    .overlay(
                                        Capsule().stroke(
                                            vm.stagedItems.isEmpty ? p.indigo.opacity(0.28) : Color.clear,
                                            lineWidth: 0.75
                                        )
                                    )
                            )
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
                .padding(.horizontal, 11)
                .padding(.vertical, 9)
                .background(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(isSelected ? p.indigoSubtle : p.bgSubtle)
                        .overlay(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .stroke(isSelected ? p.indigo : p.borderControl, lineWidth: isSelected ? 1.2 : 0.75)
                        )
                )
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 22, palette: p)
    }

    private var stagedFilesQueueCard: some View {
        let targetPeer = vm.isTargetEffectivelySelected ? vm.selectedPeer : nil
        let peerName = targetPeer?.name
        return VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 8) {
                ZStack {
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(p.indigoSubtle)
                        .frame(width: 28, height: 28)
                    Text("\(vm.totalStagedFileCount)")
                        .font(.system(size: 12.5, weight: .bold).monospacedDigit())
                        .foregroundColor(p.indigoText)
                }
                VStack(alignment: .leading, spacing: 1) {
                    let headerCountText = vm.stagedFolderCount > 0
                        ? "\(vm.stagedFolderCount) \(vm.stagedFolderCount == 1 ? "Folder" : "Folders") · \(vm.totalStagedFileCount) \(vm.totalStagedFileCount == 1 ? "File" : "Files") Selected"
                        : (vm.stagedItems.count == 1 ? "1 File Selected" : "\(vm.stagedItems.count) Files Selected")
                    Text(headerCountText)
                        .font(.system(size: 14.5, weight: .bold))
                        .monospacedDigit()
                        .foregroundColor(p.textPrimary)
                    Text("Total \(formatByteSize(vm.totalStagedBytes)) · Ready to send")
                        .font(.system(size: 12).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
                Button(action: { vm.chooseFilesForCategory(title: "More Files", types: []) }) {
                    HStack(spacing: 4) {
                        Image(systemName: "plus")
                            .font(.system(size: 11, weight: .bold))
                        Text("Add")
                            .font(.system(size: 12, weight: .semibold))
                    }
                    .foregroundColor(p.indigoText)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(p.indigoSubtle))
                }
                .buttonStyle(MacScaleButtonStyle())

                Button(action: { vm.clearStagedItems() }) {
                    Text("Clear")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.dangerText)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(p.dangerSubtle))
                }
                .buttonStyle(MacScaleButtonStyle())
            }

            // Explicit Multi-Device Destination Picker
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text(vm.activePeers.count > 1 ? "Choose Destination Device (\(vm.activePeers.count) Nearby)" : "Destination Device")
                        .font(.system(size: 12, weight: .semibold))
                        .monospacedDigit()
                        .foregroundColor(p.textSecondary)
                    Spacer()
                    if vm.activePeers.count > 1 {
                        Button("Choose Device…") { vm.showDestinationPickerModal = true }
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.indigoText)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    } else if vm.activePeers.isEmpty {
                        Button("Scan") { vm.rescanNow() }
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.indigoText)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    }
                }
                if vm.activePeers.isEmpty {
                    HStack(spacing: 8) {
                        Circle()
                            .fill(p.amber)
                            .frame(width: 7, height: 7)
                        Text("Scanning for nearby receiving device…")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundColor(p.textPrimary)
                        Spacer()
                    }
                    .padding(.horizontal, 11)
                    .padding(.vertical, 8)
                    .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(p.bgSubtle))
                } else {
                    ForEach(vm.activePeers) { peer in
                        let isSelected = (targetPeer?.id == peer.id)
                        let iconName = macPeerDeviceIconName(for: peer)
                        HStack(spacing: 6) {
                            Button(action: { vm.selectTargetPeer(peer.id) }) {
                                HStack(spacing: 9) {
                                    Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                        .font(.system(size: 13.5, weight: .bold))
                                        .foregroundColor(isSelected ? p.indigoText : p.textMuted)
                                    Image(systemName: iconName)
                                        .font(.system(size: 13.5, weight: .semibold))
                                        .foregroundColor(isSelected ? p.indigoText : p.textSecondary)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(peer.name)
                                            .font(.system(size: 13, weight: .semibold))
                                            .foregroundColor(p.textPrimary)
                                            .lineLimit(2)
                                            .truncationMode(.tail)
                                            .layoutPriority(1)
                                        HStack(spacing: 6) {
                                            macPeerBadgePill(peer)
                                            Text("\(peer.transport) · \(peer.rssi) dBm")
                                                .font(.system(size: 11.5, weight: .medium).monospacedDigit())
                                                .foregroundColor(isSelected ? p.indigoText : p.textSecondary)
                                                .lineLimit(1)
                                                .truncationMode(.tail)
                                        }
                                    }
                                    Spacer(minLength: 4)
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(MacScaleButtonStyle(cornerRadius: 10))
                            .accessibilityLabel("Send to \(peer.name)")
                            .accessibilityAddTraits(isSelected ? .isSelected : [])

                            macPeerPinButton(peer)
                        }
                        .padding(.horizontal, 11)
                        .padding(.vertical, 8)
                        .background(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .fill(isSelected ? p.indigoSubtle : p.bgSubtle)
                                .overlay(
                                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                                        .stroke(isSelected ? p.indigo : p.border, lineWidth: isSelected ? 1.2 : 0.75)
                                )
                        )
                    }
                }
            }

            // Staged File Rows
            ScrollView {
                LazyVStack(spacing: 6) {
                    ForEach(vm.stagedItems) { item in
                        let badge = macCategoryStyle(item.category)
                        HStack(spacing: 10) {
                            ZStack {
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .fill(badge.opacity(p.isDark ? 0.20 : 0.13))
                                    .frame(width: 30, height: 30)
                                Image(systemName: macCategoryIcon(item.category))
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(badge)
                            }

                            VStack(alignment: .leading, spacing: 1) {
                                Text(middleTruncateMacName(item.name, maxChars: 38))
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(p.textPrimary)
                                    .lineLimit(1)
                                    .accessibilityLabel(item.name)
                                    .help(item.name)
                                if item.isFolder {
                                    let subLabel = item.subfolderCount > 0
                                        ? " · \(item.subfolderCount) \(item.subfolderCount == 1 ? "subfolder" : "subfolders")"
                                        : ""
                                    Text("\(item.fileCount) \(item.fileCount == 1 ? "file" : "files")\(subLabel) · \(formatByteSize(item.sizeBytes))")
                                        .font(.system(size: 11.5).monospacedDigit())
                                        .foregroundColor(p.textSecondary)
                                } else {
                                    Text(formatByteSize(item.sizeBytes))
                                        .font(.system(size: 11.5).monospacedDigit())
                                        .foregroundColor(p.textSecondary)
                                }
                            }
                            Spacer()
                            Button(action: { vm.removeStagedItem(item.id) }) {
                                Image(systemName: "xmark")
                                    .font(.system(size: 11, weight: .bold))
                                    .foregroundColor(p.textSecondary)
                                    .frame(width: 28, height: 28)
                                    .background(Circle().fill(p.bgSubtle))
                                    .contentShape(Circle())
                            }
                            .buttonStyle(MacScaleButtonStyle())
                            .help("Remove from queue")
                            .accessibilityLabel("Remove \(item.name)")
                            .accessibilityHint("Removes item from the send queue")
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .fill(p.bgSubtle)
                        )
                    }
                }
            }
            .frame(maxHeight: vm.stagedItems.count > 6 ? 260 : .infinity)

            // Explicit Primary Send Button
            Button(action: { vm.triggerSendWithTargetCheck() }) {
                HStack(spacing: 8) {
                    Image(systemName: "paperplane.fill")
                        .font(.system(size: 13.5, weight: .bold))
                    let shortPeer = peerName.map { middleTruncateMacName($0, maxChars: 22) }
                    let sendCount = vm.totalStagedFileCount
                    let sendWord = sendCount == 1 ? "File" : "Files"
                    Text(vm.isTransferring ? "Sending…" : (shortPeer != nil ? "Send \(sendCount) \(sendWord) to \(shortPeer!) (\(formatByteSize(vm.totalStagedBytes)))" : (vm.activePeers.count > 1 ? "Choose Device & Send \(sendCount) \(sendWord) (\(formatByteSize(vm.totalStagedBytes)))" : "Send \(sendCount) \(sendWord) (\(formatByteSize(vm.totalStagedBytes)))")))
                        .font(.system(size: 13.5, weight: .semibold).monospacedDigit())
                        .lineLimit(1)
                }
                .foregroundColor(.white)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
                .background(Capsule().fill(p.indigo))
            }
            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            .disabled(vm.isTransferring)
            .opacity(vm.isTransferring ? 0.55 : 1.0)

            if vm.stagedItems.contains(where: { !$0.isUrl && !$0.isText }) {
                Button(action: { vm.startBrowserShareSetup() }) {
                    HStack(spacing: 8) {
                        Image(systemName: "qrcode")
                            .font(.system(size: 13, weight: .semibold))
                        Text("Share via Browser Link")
                            .font(.system(size: 13, weight: .semibold))
                    }
                    .foregroundColor(p.textPrimary)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 10)
                    .background(
                        Capsule()
                            .fill(p.bgSubtle.opacity(p.isDark ? 0.72 : 0.85))
                            .overlay(Capsule().stroke(p.border.opacity(0.65), lineWidth: 0.75))
                    )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            }
        }
        .padding(14)
        .macContentCard(cornerRadius: 20, palette: p, highlightBorder: p.indigo.opacity(0.55), borderWidth: 1)
    }

    private var categoriesGridCard: some View {
        let columns = [
            GridItem(.flexible(), spacing: 10),
            GridItem(.flexible(), spacing: 10),
            GridItem(.flexible(), spacing: 10)
        ]

        return VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Send something")
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Spacer()
                Text(vm.isDropTargeted ? "Drop files to add to queue" : "Drag & drop or pick by type")
                    .font(.system(size: 11.5, weight: .medium))
                    .foregroundColor(vm.isDropTargeted ? p.indigoText : p.textSecondary)
            }

            LazyVGrid(columns: columns, spacing: 10) {
                categoryCircleButton(
                    title: "Images",
                    icon: "photo.fill",
                    tint: p.catBlue
                ) {
                    vm.chooseFilesForCategory(title: "Images", types: [.image])
                }
                categoryCircleButton(
                    title: "Videos",
                    icon: "play.rectangle.fill",
                    tint: p.catPink
                ) {
                    vm.chooseFilesForCategory(title: "Videos", types: [.movie, .video, .mpeg4Movie, .quickTimeMovie])
                }
                categoryCircleButton(
                    title: "Documents",
                    icon: "doc.text.fill",
                    tint: p.catGreen
                ) {
                    vm.chooseFilesForCategory(title: "Documents", types: [.pdf, .plainText, .rtf, .spreadsheet, .presentation, .data])
                }
                categoryCircleButton(
                    title: "Music",
                    icon: "music.note",
                    tint: p.catAmber
                ) {
                    vm.chooseFilesForCategory(title: "Audio", types: [.audio, .mp3])
                }
                categoryCircleButton(
                    title: "Link / Note",
                    icon: "link",
                    tint: p.catIndigo
                ) {
                    vm.showLinkComposer.toggle()
                }
                categoryCircleButton(
                    title: "Files",
                    icon: "folder.fill",
                    tint: p.catTeal
                ) {
                    vm.chooseFilesForCategory(title: "Files", types: [])
                }
            }

            // Token-aligned Recursive Folder & Subfolder Picker
            Button(action: { vm.chooseFolders() }) {
                HStack(spacing: 12) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 11, style: .continuous)
                            .fill(
                                LinearGradient(
                                    colors: [p.catBlue, p.catBlue.opacity(0.82)],
                                    startPoint: .top,
                                    endPoint: .bottom
                                )
                            )
                            .frame(width: 34, height: 34)
                            .overlay(
                                RoundedRectangle(cornerRadius: 11, style: .continuous)
                                    .stroke(Color.white.opacity(0.32), lineWidth: 0.75)
                            )
                        Image(systemName: "folder.badge.gearshape")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundColor(.white)
                    }
                    VStack(alignment: .leading, spacing: 1.5) {
                        Text("Send Folder & Subfolders")
                            .font(.system(size: 13.5, weight: .bold))
                            .foregroundColor(p.textPrimary)
                        Text("Keeps exact nested folders & files across devices")
                            .font(.system(size: 11.5))
                            .foregroundColor(p.textSecondary)
                    }
                    Spacer()
                    Text("1:1 Tree")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(p.indigoText)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(Capsule().fill(p.indigoSubtle))
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 9)
                .background(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(p.bgSubtle)
                        .overlay(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .stroke(p.borderControl, lineWidth: 0.75)
                        )
                )
            }
            .buttonStyle(MacScaleButtonStyle(cornerRadius: 10))

            // Quick Mac Shortcuts Row: Finder Selection + Clipboard
            HStack(spacing: 10) {
                Button(action: { vm.stageFinderSelection() }) {
                    HStack(spacing: 6) {
                        Image(systemName: "macwindow.badge.plus")
                            .font(.system(size: 12, weight: .medium))
                        Text("Add Finder Selection")
                            .font(.system(size: 12, weight: .semibold))
                    }
                    .foregroundColor(p.textPrimary)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .background(
                        Capsule()
                            .fill(p.bgSubtle)
                            .overlay(Capsule().stroke(p.borderControl, lineWidth: 0.75))
                    )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))

                Button(action: { vm.stageClipboard() }) {
                    HStack(spacing: 6) {
                        Image(systemName: "doc.on.clipboard")
                            .font(.system(size: 12, weight: .medium))
                        Text("Add Clipboard")
                            .font(.system(size: 12, weight: .semibold))
                    }
                    .foregroundColor(p.textPrimary)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .background(
                        Capsule()
                            .fill(p.bgSubtle)
                            .overlay(Capsule().stroke(p.borderControl, lineWidth: 0.75))
                    )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            }
        }
        .padding(12)
        .macContentCard(
            cornerRadius: 22,
            palette: p,
            highlightBorder: vm.isDropTargeted ? p.indigo : nil,
            borderWidth: vm.isDropTargeted ? 1.5 : 0.85,
            fillOverride: vm.isDropTargeted ? p.indigoSubtle : nil
        )
        .overlay(
            RoundedRectangle(cornerRadius: 22, style: .continuous)
                .strokeBorder(
                    vm.isDropTargeted ? p.indigo : p.indigo.opacity(p.isDark ? 0.24 : 0.28),
                    style: StrokeStyle(lineWidth: vm.isDropTargeted ? 1.6 : 1.0, dash: [6, 4])
                )
                .allowsHitTesting(false)
        )
        .animation(reduceMotion ? nil : .easeOut(duration: 0.16), value: vm.isDropTargeted)
    }

    private func categoryCircleButton(title: String, icon: String, tint: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 8) {
                ZStack {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(
                            LinearGradient(
                                colors: [
                                    tint,
                                    tint.opacity(0.88)
                                ],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                        )
                        .frame(width: 44, height: 44)
                        .overlay(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .stroke(Color.white.opacity(p.isDark ? 0.18 : 0.30), lineWidth: 0.75)
                        )
                    Image(systemName: icon)
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundColor(p.catTileGlyph)
                }
                Text(title)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundColor(p.textPrimary)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(p.bgSubtle)
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(p.borderControl, lineWidth: 0.75))
            )
        }
        .buttonStyle(MacScaleButtonStyle(cornerRadius: 10))
    }

    private var inlineLinkComposerCard: some View {
        HStack(spacing: 8) {
            TextField("Paste URL or type a quick note to stage…", text: $vm.urlInput)
                .textFieldStyle(.roundedBorder)
                .accessibilityLabel("URL or note to stage")
                .onSubmit { vm.stageUrlOrNoteInput() }
            Button("Stage") {
                vm.stageUrlOrNoteInput()
            }
            .buttonStyle(.borderedProminent)
            .tint(p.indigo)
            .disabled(vm.urlInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        .padding(12)
        .macContentCard(cornerRadius: 18, palette: p)
    }

    private var storageOverviewCard: some View {
        let usedFraction = min(1.0, max(0.0, vm.storage.usedFraction))
        let usedPct = min(100, max(0, Int((usedFraction * 100.0).rounded())))
        let freePct = max(0, 100 - usedPct)

        return HStack(spacing: 16) {
            ZStack {
                Circle()
                    .stroke(p.bgMuted, lineWidth: 8)
                    .frame(width: 76, height: 76)

                if usedFraction > 0 {
                    Circle()
                        .trim(from: 0, to: CGFloat(usedFraction))
                        .stroke(p.indigo, style: StrokeStyle(lineWidth: 8, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                        .frame(width: 76, height: 76)
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.35), value: usedFraction)
                }

                VStack(spacing: 0) {
                    Text("\(usedPct)%")
                        .font(.system(size: 13.5, weight: .bold).monospacedDigit())
                        .foregroundColor(p.textPrimary)
                    Text("Used")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundColor(p.textSecondary)
                }
            }
            .padding(.leading, 2)

            VStack(alignment: .leading, spacing: 6) {
                Text("Macintosh HD")
                    .font(.system(size: 14.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Text("\(formatByteSize(vm.storage.freeBytes)) free of \(formatByteSize(vm.storage.totalBytes))")
                    .font(.system(size: 12).monospacedDigit())
                    .foregroundColor(p.textSecondary)

                VStack(alignment: .leading, spacing: 4) {
                    storageLegendDot(color: p.indigo, label: "Used · \(formatByteSize(vm.storage.usedBytes)) (\(usedPct)%)")
                    storageLegendDot(color: p.emerald, label: "Available · \(formatByteSize(vm.storage.freeBytes)) (\(freePct)%)")
                }
                .padding(.top, 1)
            }
            Spacer()
        }
        .padding(14)
        .macContentCard(cornerRadius: 20, palette: p)
    }

    private func storageLegendDot(color: Color, label: String) -> some View {
        HStack(spacing: 7) {
            Circle()
                .fill(color)
                .frame(width: 8, height: 8)
            Text(label)
                .font(.system(size: 11.5, weight: .medium).monospacedDigit())
                .foregroundColor(p.textSecondary)
        }
    }

    // ========================================================================
    // TAB 2: Receive (Radar Scanner + Discovered Peers + Recent RX)
    // ========================================================================
    @ViewBuilder
    private func receiveRadarTabContent(isWide: Bool) -> some View {
        if isWide {
            HStack(alignment: .top, spacing: 16) {
                VStack(alignment: .leading, spacing: 14) {
                    receiveRadarScannerCard
                    receiveScanQrCard
                }
                .frame(maxWidth: .infinity)
                receiveAvailableDevicesAndHistoryColumn
                    .frame(maxWidth: .infinity)
            }
        } else {
            VStack(alignment: .leading, spacing: 14) {
                receiveRadarScannerCard
                receiveScanQrCard
                receiveAvailableDevicesAndHistoryColumn
            }
        }
    }

    private var receiveScanQrCard: some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(p.indigoSubtle)
                    .frame(width: 38, height: 38)
                Image(systemName: "qrcode.viewfinder")
                    .font(.system(size: 16, weight: .bold))
                    .foregroundColor(p.indigoText)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text("Scan QR Code")
                    .font(.system(size: 13.5, weight: .bold))
                    .foregroundColor(p.textPrimary)
                Text("Open an encrypted browser share link via camera or image")
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textSecondary)
                    .lineLimit(2)
            }
            Spacer()
            Button(action: { vm.qrScannerVisible = true }) {
                Text("Scan")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 6.5)
                    .background(Capsule().fill(p.indigo))
            }
            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            .fixedSize(horizontal: true, vertical: false)
        }
        .padding(14)
        .macContentCard(cornerRadius: 20, palette: p)
    }

    private var receiveRadarScannerCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(!vm.receiverRunning ? "Visibility Off" : (vm.activePeers.isEmpty ? "Looking for Connections" : "Nearby Devices"))
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.textSecondary)
                    Text(!vm.receiverRunning ? "Radio Paused" : (vm.activePeers.isEmpty ? "Radar Scanning…" : "\(vm.activePeers.count) Device\(vm.activePeers.count == 1 ? "" : "s") Ready"))
                        .font(.system(size: 18, weight: .bold, design: .rounded))
                        .monospacedDigit()
                        .foregroundColor(p.textPrimary)
                }
                Spacer()
                Button(action: { vm.setReceiveMode(directGet: !vm.autoAccept) }) {
                    HStack(spacing: 5) {
                        Circle()
                            .fill(vm.autoAccept ? p.emeraldText : p.amberText)
                            .frame(width: 6, height: 6)
                            .accessibilityHidden(true)
                        Text(vm.autoAccept ? "Auto-Accept" : "Ask First")
                            .font(.system(size: 11.5, weight: .semibold))
                            .foregroundColor(vm.autoAccept ? p.emeraldText : p.amberText)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(
                        Capsule()
                            .fill(vm.autoAccept ? p.emeraldSubtle : p.amberSubtle)
                    )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .accessibilityHint("Toggles between Ask First and Auto-Accept for incoming files")
            }

            // Radar Visual (pauses sweep & rings cleanly when radio is off)
            MacRadarScannerView(
                isRunning: vm.receiverRunning,
                peers: vm.activePeers,
                palette: p,
                onSelectPeer: { peer in
                    vm.selectTargetPeer(peer.id)
                    vm.chooseFilesForCategory(title: "Files for \(peer.name)", types: [])
                }
            )
            .frame(maxWidth: .infinity)

            Text(vm.receiverRunning
                 ? "Visible as \"\(vm.macDeviceName)\" · Incoming files save to ~/Downloads"
                 : "Not visible to nearby devices · Turn on Discoverable Nearby to receive")
                .font(.system(size: 12, weight: .medium))
                .foregroundColor(p.textSecondary)
                .frame(maxWidth: .infinity, alignment: .center)
        }
        .padding(14)
        .macContentCard(cornerRadius: 20, palette: p)
    }

    private var receiveAvailableDevicesAndHistoryColumn: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Available Devices")
                .font(.system(size: 14.5, weight: .bold))
                .foregroundColor(p.textPrimary)

            if !vm.receiverRunning {
                HStack(spacing: 10) {
                    Image(systemName: "eye.slash.fill")
                        .font(.system(size: 16, weight: .semibold))
                        .foregroundColor(p.amberText)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Discoverable Nearby is turned off")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(p.textPrimary)
                        Text("Your Mac is hidden from nearby devices and stopped scanning.")
                            .font(.system(size: 12))
                            .foregroundColor(p.textSecondary)
                    }
                    Spacer()
                    Button("Turn On") {
                        vm.toggleDaemons(true)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(p.indigo)
                    .controlSize(.small)
                }
                .padding(14)
                .macContentCard(cornerRadius: 20, palette: p)
            } else if vm.activePeers.isEmpty {
                HStack(spacing: 10) {
                    ProgressView()
                        .controlSize(.small)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Scanning for nearby phones, Windows PCs, and Macs…")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundColor(p.textPrimary)
                        Text("Open GlideDrop on your Android phone, Windows PC, or Mac.")
                            .font(.system(size: 12))
                            .foregroundColor(p.textSecondary)
                    }
                    Spacer()
                }
                .padding(14)
                .macContentCard(cornerRadius: 20, palette: p)
            } else {
                ForEach(vm.activePeers) { peer in
                    availablePeerRow(peer)
                }
            }

            // Recently Received Section
            let recentRx = vm.historyEntries.filter { !$0.isOutgoing }.prefix(4)
            if !recentRx.isEmpty {
                HStack {
                    Text("Recently Received")
                        .font(.system(size: 14.5, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Spacer()
                    Button("Open ~/Downloads") {
                        let dl = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads")
                        NSWorkspace.shared.open(dl)
                    }
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(p.indigoText)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
                ForEach(Array(recentRx)) { item in
                    compactHistoryRow(item)
                }
            }
        }
    }

    private func availablePeerRow(_ peer: MacDiscoveredPeer) -> some View {
        let bars: Int = {
            if peer.rssi >= -55 { return 4 }
            if peer.rssi >= -68 { return 3 }
            if peer.rssi >= -80 { return 2 }
            return 1
        }()
        let iconName = macPeerDeviceIconName(for: peer)
        return HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(p.indigoSubtle)
                    .frame(width: 40, height: 40)
                Image(systemName: iconName)
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundColor(p.indigoText)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(peer.name)
                    .font(.system(size: 13.5, weight: .semibold))
                    .foregroundColor(p.textPrimary)
                    .lineLimit(2)
                    .truncationMode(.tail)
                    .layoutPriority(1)
                HStack(spacing: 6) {
                    macPeerBadgePill(peer)
                    Text("\(peer.transport) · \(peer.rssi) dBm")
                        .font(.system(size: 11.5).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }
            Spacer()
            macPeerPinButton(peer)
            HStack(alignment: .bottom, spacing: 2.5) {
                ForEach(1...4, id: \.self) { bar in
                    RoundedRectangle(cornerRadius: 1.5)
                        .fill(bar <= bars ? p.emerald : p.bgMuted)
                        .frame(width: 3, height: CGFloat(4 + bar * 3))
                }
            }
            .accessibilityHidden(true)
            Button(action: {
                vm.selectTargetPeer(peer.id)
                vm.chooseFilesForCategory(title: "Files for \(peer.name)", types: [])
            }) {
                Text("Select Files")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(.white)
                    .padding(.horizontal, 13)
                    .padding(.vertical, 7)
                    .background(Capsule().fill(p.indigo))
            }
            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            .accessibilityLabel("Select files to send to \(peer.name)")
        }
        .padding(14)
        .macContentCard(cornerRadius: 20, palette: p)
    }

    // ========================================================================
    // TAB 3: History (Search Bar + Filters + Totals + File Actions)
    // ========================================================================
    private func historyTabContent(isWide: Bool) -> some View {
        let query = vm.historySearch.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        var rxBytes: Int64 = 0
        var txBytes: Int64 = 0
        var rxCount = 0
        var txCount = 0
        var filtered: [MacHistoryEntry] = []
        filtered.reserveCapacity(vm.historyEntries.count)
        for entry in vm.historyEntries {
            if entry.isOutgoing {
                txBytes += entry.sizeBytes
                txCount += 1
            } else {
                rxBytes += entry.sizeBytes
                rxCount += 1
            }
            if vm.historyFilter == 1 && entry.isOutgoing { continue }
            if vm.historyFilter == 2 && !entry.isOutgoing { continue }
            if !query.isEmpty {
                let matches = entry.displayName.lowercased().contains(query) || entry.peerName.lowercased().contains(query)
                if !matches { continue }
            }
            filtered.append(entry)
        }

        return VStack(alignment: .leading, spacing: 14) {
            // Search Bar
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundColor(p.textMuted)
                    .accessibilityHidden(true)
                TextField("Search for a file or device…", text: $vm.historySearch)
                    .textFieldStyle(.plain)
                    .font(.system(size: 13))
                    .foregroundColor(p.textPrimary)
                    .focused($historySearchFocused)
                    .accessibilityLabel("Search transfer history")
                if !vm.historySearch.isEmpty {
                    Button(action: { vm.historySearch = "" }) {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundColor(p.textMuted)
                            .frame(width: 24, height: 24)
                    }
                    .buttonStyle(.plain)
                    .transition(.opacity)
                    .accessibilityLabel("Clear search")
                    .accessibilityHint("Clears the history search query")
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .macLiquidGlassCapsule(palette: p)
            .overlay(
                Capsule()
                    .stroke(historySearchFocused ? p.indigo : Color.clear, lineWidth: 1.5)
            )

            // Summary Cards
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("Received")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.emeraldText)
                    Text(formatByteSize(rxBytes))
                        .font(.system(size: 17, weight: .bold).monospacedDigit())
                        .foregroundColor(p.textPrimary)
                        .contentTransition(reduceMotion ? .identity : .numericText())
                    Text("\(rxCount) \(rxCount == 1 ? "item" : "items") in ~/Downloads")
                        .font(.system(size: 11.5).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
                .macContentCard(cornerRadius: 20, palette: p)

                VStack(alignment: .leading, spacing: 3) {
                    Text("Sent")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.indigoText)
                    Text(formatByteSize(txBytes))
                        .font(.system(size: 17, weight: .bold).monospacedDigit())
                        .foregroundColor(p.textPrimary)
                        .contentTransition(reduceMotion ? .identity : .numericText())
                    Text("\(txCount) \(txCount == 1 ? "item" : "items") delivered")
                        .font(.system(size: 11.5).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(14)
                .macContentCard(cornerRadius: 20, palette: p)
            }

            // Filter Pills wrapped in GlassEffectContainer
            let filterPillsRow = HStack(spacing: 8) {
                ForEach(Array(["All (\(vm.historyEntries.count))", "Received", "Sent"].enumerated()), id: \.offset) { idx, title in
                    let active = vm.historyFilter == idx
                    Button(action: { vm.historyFilter = idx }) {
                        Text(title)
                            .font(.system(size: 12, weight: .semibold).monospacedDigit())
                            .foregroundColor(active ? .white : p.textPrimary)
                            .padding(.horizontal, 13)
                            .padding(.vertical, 7)
                            .macLiquidGlassCapsule(palette: p, interactive: true, tint: active ? p.indigo : nil)
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .accessibilityAddTraits(active ? .isSelected : [])
                }
                Spacer()
                Button(action: {
                    let dl = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads")
                    NSWorkspace.shared.open(dl)
                }) {
                    Text("Downloads")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .macLiquidGlassCapsule(palette: p, interactive: true)
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))

                if !vm.historyEntries.isEmpty {
                    Button(action: { vm.showClearHistoryConfirm = true }) {
                        Text("Clear")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundColor(p.dangerText)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .macLiquidGlassCapsule(palette: p, interactive: true, tint: p.dangerSubtle)
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
            }
            if #available(macOS 26.0, *) {
                GlassEffectContainer(spacing: 12) {
                    filterPillsRow
                }
            } else {
                filterPillsRow
            }

            if filtered.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "clock.arrow.circlepath")
                        .font(.system(size: 26))
                        .foregroundColor(p.textMuted)
                    Text(query.isEmpty ? "No History Found" : "No Matching Transfers")
                        .font(.system(size: 14.5, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text(query.isEmpty ? "Files sent or received appear here with sizes and Finder links." : "Try a different file or device name.")
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                }
                .frame(maxWidth: .infinity)
                .padding(24)
                .macContentCard(cornerRadius: 20, palette: p)
            } else if isWide {
                let columns = [
                    GridItem(.flexible(), spacing: 12),
                    GridItem(.flexible(), spacing: 12)
                ]
                LazyVGrid(columns: columns, spacing: 10) {
                    ForEach(filtered) { item in
                        compactHistoryRow(item)
                    }
                }
            } else {
                LazyVStack(spacing: 10) {
                    ForEach(filtered) { item in
                        compactHistoryRow(item)
                    }
                }
            }
        }
    }

    private func compactHistoryRow(_ item: MacHistoryEntry) -> some View {
        let cat = inferMacCategory(pathOrUrl: item.displayName, isUrl: item.isUrl, isText: item.isText)
        let color = macCategoryStyle(cat)
        return HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(
                        LinearGradient(
                            colors: [color, color.opacity(0.88)],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                    )
                    .frame(width: 38, height: 38)
                Image(systemName: macCategoryIcon(cat))
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundColor(p.catTileGlyph)
            }
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(item.isOutgoing ? "Sent" : "Received")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(item.isOutgoing ? p.indigoText : p.emeraldText)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(
                            RoundedRectangle(cornerRadius: 6, style: .continuous)
                                .fill(item.isOutgoing ? p.indigoSubtle : p.emeraldSubtle)
                        )
                    Text(middleTruncateMacName(item.displayName, maxChars: 34))
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                        .lineLimit(1)
                        .accessibilityLabel(item.displayName)
                        .help(item.displayName)
                }
                Text("\(formatByteSize(item.sizeBytes)) · \(item.peerName) · \(item.timestamp.formatted(date: .abbreviated, time: .shortened))")
                    .font(.system(size: 11.5).monospacedDigit())
                    .foregroundColor(p.textSecondary)
                    .lineLimit(1)
            }
            Spacer()
            Button(action: {
                let pb = NSPasteboard.general
                pb.clearContents()
                if item.isUrl || item.isText {
                    pb.setString(item.value, forType: .string)
                    vm.transferStatus = "Copied to clipboard"
                } else if FileManager.default.fileExists(atPath: item.value) {
                    let u = URL(fileURLWithPath: item.value)
                    pb.writeObjects([u as NSURL])
                    pb.setString(item.value, forType: .string)
                    vm.transferStatus = "Copied \(item.displayName) to clipboard"
                } else {
                    pb.setString(item.displayName, forType: .string)
                    vm.transferStatus = "Copied name to clipboard"
                }
            }) {
                Text("Copy")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundColor(p.indigoText)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(
                        Capsule()
                            .fill(p.indigoSubtle)
                            .overlay(Capsule().stroke(p.indigo.opacity(0.32), lineWidth: 0.75))
                    )
            }
            .buttonStyle(MacScaleButtonStyle(isCapsule: true))
            .accessibilityLabel("Copy \(item.displayName)")

            if !item.isText {
                Button(action: {
                    if item.isUrl {
                        if vm.openQrShareLink(item.value) {
                            // Handled in-app without redirecting to browser
                        } else if let u = parseSafeExternalWebUrl(item.value) {
                            NSWorkspace.shared.open(u)
                        } else {
                            vm.transferStatus = "Blocked unsafe link URL"
                        }
                    } else {
                        if FileManager.default.fileExists(atPath: item.value) {
                            NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: item.value)])
                        } else {
                            vm.transferStatus = "File no longer exists: \(item.displayName)"
                        }
                    }
                }) {
                    Text(item.isUrl ? "Open" : "Finder")
                        .font(.system(size: 11.5, weight: .semibold))
                        .foregroundColor(p.textPrimary)
                        .padding(.horizontal, 11)
                        .padding(.vertical, 5)
                        .background(
                            Capsule()
                                .fill(p.bgSubtle.opacity(p.isDark ? 0.72 : 0.85))
                                .overlay(Capsule().stroke(p.border.opacity(0.65), lineWidth: 0.75))
                        )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .accessibilityLabel(item.isUrl ? "Open link \(item.displayName)" : "Show \(item.displayName) in Finder")
            }
        }
        .padding(12)
        .macContentCard(cornerRadius: 18, palette: p)
    }

    // ========================================================================
    // TAB 4: Settings (5-Tab IA delegated to MacSettingsView in SettingsMac.swift)
    // ========================================================================
    private func settingsTabContent(isWide: Bool) -> some View {
        MacSettingsView(vm: vm, isWide: isWide)
    }

    // ========================================================================
    // Choose Destination Device Modal (when 2+ peers are nearby)
    // ========================================================================
    private var destinationPickerModal: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 10) {
                ZStack {
                    Circle()
                        .fill(p.indigoSubtle)
                        .frame(width: 40, height: 40)
                    Image(systemName: "paperplane.fill")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.indigoText)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Choose Destination Device")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("Select which nearby device should receive your \(vm.stagedItems.count) \(vm.stagedItems.count == 1 ? "file" : "files"):")
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
            }

            VStack(spacing: 8) {
                ForEach(vm.activePeers) { peer in
                    let isTargetPinned = (vm.pinnedPeerId == peer.id)
                    let isSelected = ((vm.userExplicitlySelectedPeer || isTargetPinned) && vm.selectedPeer?.id == peer.id)
                    let iconName = macPeerDeviceIconName(for: peer)
                    HStack(spacing: 8) {
                        Button(action: {
                            vm.selectTargetPeer(peer.id)
                            vm.showDestinationPickerModal = false
                            vm.openProtocolPicker(for: peer)
                        }) {
                            HStack(spacing: 10) {
                                Image(systemName: iconName)
                                    .font(.system(size: 16, weight: .semibold))
                                    .foregroundColor(p.indigoText)
                                    .frame(width: 28)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(peer.name)
                                        .font(.system(size: 13.5, weight: .semibold))
                                        .foregroundColor(p.textPrimary)
                                        .lineLimit(2)
                                        .truncationMode(.tail)
                                        .layoutPriority(1)
                                    HStack(spacing: 6) {
                                        macPeerBadgePill(peer)
                                        Text("\(peer.transport) · \(peer.rssi) dBm")
                                            .font(.system(size: 11.5).monospacedDigit())
                                            .foregroundColor(p.textSecondary)
                                            .lineLimit(1)
                                            .truncationMode(.tail)
                                    }
                                }
                                Spacer()
                                Text("Send")
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundColor(.white)
                                    .padding(.horizontal, 13)
                                    .padding(.vertical, 6)
                                    .background(Capsule().fill(p.indigo))
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(MacScaleButtonStyle(cornerRadius: 12))

                        macPeerPinButton(peer)
                    }
                    .padding(12)
                    .background(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .fill(isSelected ? p.indigoSubtle : p.bgSubtle.opacity(p.isDark ? 0.65 : 0.72))
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .stroke(isSelected ? p.indigo : p.border.opacity(0.65), lineWidth: isSelected ? 1.2 : 0.75)
                            )
                    )
                }
            }

            HStack {
                Spacer()
                Button("Cancel") {
                    vm.showDestinationPickerModal = false
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .font(.system(size: 12.5, weight: .semibold))
                .foregroundColor(p.textSecondary)
                .padding(.horizontal, 10)
                .padding(.vertical, 4)
            }
        }
        .padding(18)
        .frame(maxWidth: 420)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onExitCommand {
            vm.showDestinationPickerModal = false
        }
    }

    @ViewBuilder
    private func macPeerBadgePill(_ peer: MacDiscoveredPeer) -> some View {
        if let badge = peer.interopBadge, !badge.isEmpty {
            let isQs = (peer.protocolFamily == .quickShare)
            let fg = isQs ? p.tealText : p.emeraldText
            let bg = isQs ? p.tealSubtle : p.emeraldSubtle
            let strokeColor = (isQs ? p.tealText : p.emeraldText).opacity(0.28)
            HStack(spacing: 4) {
                Text(badge)
                    .font(.system(size: 11, weight: .bold))
                    .foregroundColor(fg)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(
                        Capsule()
                            .fill(bg)
                            .overlay(Capsule().stroke(strokeColor, lineWidth: 0.75))
                    )
                if peer.protocolFamily == .localSend && !peer.localSendHttps {
                    Text("HTTP")
                        .font(.system(size: 11, weight: .bold))
                        .foregroundColor(p.amberText)
                        .padding(.horizontal, 5)
                        .padding(.vertical, 2)
                        .background(
                            Capsule()
                                .fill(p.amberSubtle)
                                .overlay(Capsule().stroke(p.amber.opacity(0.35), lineWidth: 0.75))
                        )
                }
            }
        }
    }

    private func macPeerPinButton(_ peer: MacDiscoveredPeer) -> some View {
        let isPinned = (vm.pinnedPeerId == peer.id)
        return Button(action: { vm.togglePinPeer(peer.id) }) {
            Image(systemName: isPinned ? "pin.fill" : "pin")
                .font(.system(size: 11.5, weight: .semibold))
                .foregroundColor(isPinned ? p.indigoText : p.textMuted)
                .frame(width: 26, height: 26)
                .background(
                    Circle()
                        .fill(isPinned ? p.indigoSubtle : p.bgSubtle.opacity(0.6))
                )
                .contentShape(Circle())
        }
        .buttonStyle(MacScaleButtonStyle())
        .help(isPinned ? "Unpin default device" : "Pin as default device")
        .accessibilityLabel(isPinned ? "Unpin \(peer.name)" : "Pin \(peer.name)")
    }

    private func localSendPinModal(_ prompt: MacLocalSendPinPrompt) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(p.indigo)
                        .frame(width: 40, height: 40)
                    Image(systemName: "lock.fill")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(.white)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("LocalSend PIN Required")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("Enter the PIN set on \(prompt.peer.name)")
                        .font(.system(size: 12.5))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
            }

            let isCleartextLocalSend = (prompt.peer.protocolFamily == .localSend && !prompt.peer.localSendHttps)
            if isCleartextLocalSend {
                Text("This device is using unencrypted HTTP. GlideDrop blocks sending your PIN over cleartext HTTP. Enable HTTPS on \(prompt.peer.name) to transfer with a PIN.")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(p.amberText)
            } else if prompt.wrongAttempt {
                Text("Incorrect PIN. Please check the PIN on \(prompt.peer.name) and try again.")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(p.dangerText)
            }

            SecureField("PIN", text: $vm.localSendPinDraft)
                .textFieldStyle(.roundedBorder)
                .accessibilityLabel("LocalSend PIN")
                .disabled(isCleartextLocalSend)
                .onSubmit {
                    guard !isCleartextLocalSend else { return }
                    vm.submitLocalSendPin(vm.localSendPinDraft)
                }

            HStack(spacing: 10) {
                Button("Cancel") {
                    vm.localSendPinPrompt = nil
                    vm.localSendPinDraft = ""
                }
                .buttonStyle(.bordered)
                .frame(maxWidth: .infinity)

                Button("Send with PIN") {
                    vm.submitLocalSendPin(vm.localSendPinDraft)
                }
                .buttonStyle(.borderedProminent)
                .tint(p.indigo)
                .disabled(isCleartextLocalSend || vm.localSendPinDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .frame(maxWidth: .infinity)
            }
        }
        .padding(18)
        .frame(maxWidth: 380)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onExitCommand {
            vm.localSendPinPrompt = nil
            vm.localSendPinDraft = ""
        }
    }

    private func quickSharePinVerificationModal(_ prompt: MacQuickSharePinPrompt) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(p.tealAction)
                        .frame(width: 40, height: 40)
                    Image(systemName: "bolt.horizontal.circle.fill")
                        .font(.system(size: 18, weight: .bold))
                        .foregroundColor(p.onTealAction)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Quick Share Verification")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("Sending \(prompt.summaryLabel) to \(prompt.peerName)")
                        .font(.system(size: 12))
                        .foregroundColor(p.textSecondary)
                        .lineLimit(2)
                }
                Spacer()
            }

            VStack(alignment: .center, spacing: 6) {
                Text("Pairing PIN")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundColor(p.indigoText)
                Text(prompt.pin)
                    .font(.system(size: 30, weight: .bold, design: .monospaced))
                    .monospacedDigit()
                    .foregroundColor(p.textPrimary)
                Text("Confirm this 4-digit PIN matches on \(prompt.peerName), then tap Accept there.")
                    .font(.system(size: 11.5))
                    .foregroundColor(p.textSecondary)
                    .multilineTextAlignment(.center)
            }
            .padding(14)
            .frame(maxWidth: .infinity)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(p.indigoSubtle)
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(p.indigo.opacity(0.45), lineWidth: 0.75))
            )

            HStack(spacing: 10) {
                Button("Hide") {
                    vm.quickShareOutgoingPinPrompt = nil
                }
                .buttonStyle(.bordered)
                .frame(maxWidth: .infinity)

                Button("Cancel Transfer") {
                    vm.cancelActiveTransfer()
                }
                .buttonStyle(.bordered)
                .tint(p.danger)
                .frame(maxWidth: .infinity)
            }
        }
        .padding(18)
        .frame(maxWidth: 390)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onExitCommand {
            vm.quickShareOutgoingPinPrompt = nil
        }
    }

    // ========================================================================
    // Incoming Ask Approval Modal
    // ========================================================================
    private func incomingAskModal(_ ask: MacPendingAsk) -> some View {
        let isWifiRequest = ask.totalBytes == 0 && (ask.fileNames.first?.contains("Wi-Fi Direct") == true)
        return VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(p.indigo)
                        .frame(width: 42, height: 42)
                    Image(systemName: isWifiRequest ? "wifi" : "arrow.down.doc.fill")
                        .font(.system(size: 18, weight: .bold))
                        .foregroundColor(.white)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(isWifiRequest ? "Wi-Fi Direct Connection" : "Incoming Files")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("From \(ask.senderName)")
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundColor(p.indigoText)
                }
                Spacer()
            }

            VStack(alignment: .leading, spacing: 6) {
                if isWifiRequest {
                    Text("Secure Peer-to-Peer Link")
                        .font(.system(size: 12.5, weight: .semibold))
                        .foregroundColor(p.emeraldText)
                } else {
                    Text("\(ask.fileNames.count) \(ask.fileNames.count == 1 ? "file" : "files") · \(formatByteSize(ask.totalBytes))")
                        .font(.system(size: 12.5, weight: .semibold).monospacedDigit())
                        .foregroundColor(p.emeraldText)
                }
                ForEach(Array(ask.fileNames.prefix(4).enumerated()), id: \.offset) { _, fname in
                    Text("• \(middleTruncateMacName(fname, maxChars: 38))")
                        .font(.system(size: 12.5, weight: .medium))
                        .foregroundColor(p.textPrimary)
                        .lineLimit(1)
                        .accessibilityLabel(fname)
                        .help(fname)
                }
                if ask.fileNames.count > 4 {
                    Text("+ \(ask.fileNames.count - 4) more")
                        .font(.system(size: 11.5))
                        .foregroundColor(p.textSecondary)
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(p.bgSubtle)
                    .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(p.border, lineWidth: 0.75))
            )

            if let code = ask.verificationCode, !code.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Verification Code")
                        .font(.system(size: 11.5, weight: .semibold))
                        .foregroundColor(p.indigoText)
                    Text(code)
                        .font(.system(size: 24, weight: .bold, design: .monospaced))
                        .monospacedDigit()
                        .foregroundColor(p.textPrimary)
                        .frame(maxWidth: .infinity, alignment: .center)
                    Text("Make sure this matches the code shown on \(ask.senderName).")
                        .font(.system(size: 11.5))
                        .foregroundColor(p.textSecondary)
                }
                .padding(12)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(p.indigoSubtle)
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).stroke(p.indigo.opacity(0.45), lineWidth: 0.75))
                )
            }

            HStack(spacing: 10) {
                Button(action: { vm.respondToAsk(accepted: false) }) {
                    Text("Decline")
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

                Button(action: { vm.respondToAsk(accepted: true) }) {
                    Text("Accept")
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
        .frame(maxWidth: 390)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onExitCommand {
            vm.respondToAsk(accepted: false)
        }
    }

    // ========================================================================
    // Floating Liquid Glass Capsule Bottom Navigation Bar
    // ========================================================================
    @ViewBuilder
    private var bottomTabBar: some View {
        let sendBadge = vm.stagedItems.isEmpty ? nil : (vm.stagedItems.count > 99 ? "99+" : "\(vm.stagedItems.count)")
        let receiveBadge = vm.activePeers.isEmpty ? nil : (vm.activePeers.count > 99 ? "99+" : "\(vm.activePeers.count)")
        let historyBadge = vm.historyEntries.isEmpty ? nil : (vm.historyEntries.count > 99 ? "99+" : "\(vm.historyEntries.count)")
        let tabs: [(title: String, activeIcon: String, inactiveIcon: String, badge: String?, idx: Int)] = [
            ("Send", "paperplane.fill", "paperplane", sendBadge, 0),
            ("Files", "folder.fill", "folder", nil, 1),
            ("Receive", "dot.radiowaves.left.and.right", "dot.radiowaves.left.and.right", receiveBadge, 2),
            ("History", "clock.fill", "clock", historyBadge, 3),
            ("Settings", "gearshape.fill", "gearshape", nil, 4)
        ]
        let safeTab = max(0, min(tabs.count - 1, vm.selectedTab))
        let badgeRingColor = p.badgeRing
        let isOpaque = reduceTransparency || contrast == .increased || vm.glassIntensity <= 0.02
        let isCrystal = normalizeGlassStyle(vm.glassStyle) == "crystal"

        let dockBase = Color.clear
            .frame(maxWidth: 540)
            .frame(height: 66)
            .macLiquidGlassCapsule(palette: p, interactive: false)
            .allowsHitTesting(false)

        let activeTabPill = GeometryReader { pillGeo in
            let slotCount = CGFloat(max(1, tabs.count))
            let slotW = max(0, (pillGeo.size.width - 10) / slotCount)
            let pillH = max(0, pillGeo.size.height - 10)
            let xPos = 5 + slotW * CGFloat(safeTab) + slotW * 0.5
            let yPos = pillGeo.size.height * 0.5

            Group {
                if isOpaque {
                    Capsule()
                        .fill(p.isDark ? p.indigo.opacity(0.34) : p.indigoSubtle.opacity(0.92))
                        .overlay(
                            Capsule().stroke(p.resolvedBorder(contrast), lineWidth: contrast == .increased ? 1.15 : 0.75)
                        )
                        .matchedGeometryEffect(id: "activeTab", in: tabNS)
                } else if #available(macOS 26.0, *) {
                    let glassBase: Glass = isCrystal ? .clear : .regular
                    let pillTint = p.isDark ? p.indigo.opacity(0.34) : p.indigoSubtle.opacity(0.78)
                    Color.clear
                        .glassEffect(glassBase.tint(pillTint), in: Capsule())
                        .glassEffectID("activeTab", in: tabNS)
                } else {
                    Capsule()
                        .fill(
                            LinearGradient(
                                colors: p.isDark
                                    ? [Color.white.opacity(0.22), Color.white.opacity(0.12)]
                                    : [Color.white.opacity(0.96), p.indigoSubtle.opacity(0.85)],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                        )
                        .overlay(
                            Capsule().stroke(
                                LinearGradient(
                                    colors: [p.glassRimTop, p.indigo.opacity(0.22)],
                                    startPoint: .top,
                                    endPoint: .bottom
                                ),
                                lineWidth: 0.75
                            )
                        )
                        .matchedGeometryEffect(id: "activeTab", in: tabNS)
                }
            }
            .frame(width: slotW, height: pillH)
            .position(x: xPos, y: yPos)
        }
        .frame(maxWidth: 540)
        .frame(height: 66)
        .allowsHitTesting(false)

        let dockButtons = HStack(spacing: 0) {
            ForEach(tabs, id: \.idx) { tab in
                let active = safeTab == tab.idx
                let fgColor: Color = active ? (p.isDark ? Color.white : p.indigoText) : p.textSecondary
                Button(action: {
                    if reduceMotion {
                        vm.selectedTab = tab.idx
                    } else {
                        withAnimation(.spring(response: 0.24, dampingFraction: 0.90)) {
                            vm.selectedTab = tab.idx
                        }
                    }
                }) {
                    VStack(spacing: 2) {
                        ZStack(alignment: .topTrailing) {
                            Image(systemName: active ? tab.activeIcon : tab.inactiveIcon)
                                .font(.system(size: 17, weight: active ? .semibold : .regular))
                                .foregroundStyle(fgColor)
                                .frame(width: 26, height: 22)
                                .accessibilityHidden(true)
                            if let b = tab.badge {
                                Text(b)
                                    .font(.system(size: 11, weight: .bold).monospacedDigit())
                                    .foregroundStyle(Color.white)
                                    .padding(.horizontal, 4.5)
                                    .frame(minWidth: 17, minHeight: 16)
                                    .background(
                                        Capsule()
                                            .fill(p.indigo)
                                            .overlay(
                                                Capsule()
                                                    .stroke(badgeRingColor, lineWidth: 1.5)
                                            )
                                    )
                                    .compositingGroup()
                                    .offset(x: 13, y: -7)
                                    .zIndex(2)
                            }
                        }
                        Text(tab.title)
                            .font(.system(size: 11, weight: active ? .bold : .medium))
                            .foregroundStyle(fgColor)
                            .lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .contentShape(Capsule())
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .accessibilityLabel(tab.title)
                .accessibilityValue(tab.badge ?? "")
                .accessibilityAddTraits(active ? .isSelected : [])
            }
        }
        .padding(5)
        .frame(maxWidth: 540)
        .frame(height: 66)

        if #available(macOS 26.0, *) {
            ZStack {
                GlassEffectContainer(spacing: 8) {
                    ZStack {
                        dockBase
                        activeTabPill
                    }
                }
                dockButtons
            }
            .padding(.horizontal, 20)
            .padding(.bottom, 16)
        } else {
            ZStack {
                dockBase
                activeTabPill
                dockButtons
            }
            .padding(.horizontal, 20)
            .padding(.bottom, 16)
        }
    }

    private func macCategoryStyle(_ category: String) -> Color {
        switch category {
        case "IMG": return p.catBlue
        case "VID": return p.catPink
        case "DOC": return p.catGreen
        case "AUD": return p.catAmber
        case "LINK": return p.catIndigo
        case "TEXT": return p.catTeal
        default: return p.catTeal
        }
    }

    private func macCategoryIcon(_ category: String) -> String {
        switch category {
        case "IMG": return "photo.fill"
        case "VID": return "play.rectangle.fill"
        case "DOC": return "doc.text.fill"
        case "AUD": return "music.note"
        case "LINK": return "link"
        case "TEXT": return "text.quote"
        default: return "folder.fill"
        }
    }

    private func handleDropToStage(_ providers: [NSItemProvider]) -> Bool {
        var collectedPathsOrUrls: [String] = []
        var collectedTexts: [String] = []
        var collectedPngs: [Data] = []
        let lock = NSLock()
        let group = DispatchGroup()

        func appendPngFromImage(_ image: NSImage) {
            guard let tiff = image.tiffRepresentation,
                  let rep = NSBitmapImageRep(data: tiff),
                  let png = rep.representation(using: .png, properties: [:]) else {
                return
            }
            lock.lock()
            collectedPngs.append(png)
            lock.unlock()
        }

        for provider in providers {
            if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) || provider.canLoadObject(ofClass: URL.self) {
                group.enter()
                _ = provider.loadObject(ofClass: URL.self) { url, _ in
                    defer { group.leave() }
                    if let u = url {
                        lock.lock()
                        collectedPathsOrUrls.append(u.isFileURL ? u.path : u.absoluteString)
                        lock.unlock()
                    }
                }
            } else if provider.canLoadObject(ofClass: NSImage.self) {
                group.enter()
                _ = provider.loadObject(ofClass: NSImage.self) { obj, _ in
                    defer { group.leave() }
                    if let img = obj as? NSImage {
                        appendPngFromImage(img)
                    }
                }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
                group.enter()
                _ = provider.loadDataRepresentation(forTypeIdentifier: UTType.image.identifier) { data, _ in
                    defer { group.leave() }
                    if let d = data, let img = NSImage(data: d) {
                        appendPngFromImage(img)
                    }
                }
            } else if provider.canLoadObject(ofClass: String.self) {
                group.enter()
                _ = provider.loadObject(ofClass: String.self) { str, _ in
                    defer { group.leave() }
                    if let s = str?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty {
                        lock.lock()
                        collectedTexts.append(s)
                        lock.unlock()
                    }
                }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
                group.enter()
                _ = provider.loadDataRepresentation(forTypeIdentifier: UTType.plainText.identifier) { data, _ in
                    defer { group.leave() }
                    if let d = data,
                       let s = String(data: d, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
                       !s.isEmpty {
                        lock.lock()
                        collectedTexts.append(s)
                        lock.unlock()
                    }
                }
            }
        }
        group.notify(queue: .main) {
            if !collectedPathsOrUrls.isEmpty {
                vm.stagePathsOrUrls(collectedPathsOrUrls)
            }
            for png in collectedPngs {
                vm.stageImageDataAsTempPng(png, prefix: "Dropped")
            }
            for text in collectedTexts {
                vm.stageInlineText(text)
            }
        }
        return true
    }
}

final class StatusBarDropView: NSView {
    var onDropFiles: (([String]) -> Void)?
    var onDropText: ((String) -> Void)?
    var onDropImagePng: ((Data) -> Void)?

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        registerForDraggedTypes([.fileURL, .URL, .string, .tiff, .png])
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        registerForDraggedTypes([.fileURL, .URL, .string, .tiff, .png])
    }

    override func hitTest(_ point: NSPoint) -> NSView? { nil }

    override func draggingEntered(_ sender: NSDraggingInfo) -> NSDragOperation {
        return .copy
    }

    override func performDragOperation(_ sender: NSDraggingInfo) -> Bool {
        let pb = sender.draggingPasteboard
        if let fileUrls = pb.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL],
           !fileUrls.isEmpty {
            let paths = fileUrls.map { $0.path }.filter { !$0.isEmpty }
            if !paths.isEmpty {
                onDropFiles?(paths)
                return true
            }
        }
        if let images = pb.readObjects(forClasses: [NSImage.self], options: nil) as? [NSImage],
           let img = images.first,
           let tiff = img.tiffRepresentation,
           let rep = NSBitmapImageRep(data: tiff),
           let png = rep.representation(using: .png, properties: [:]) {
            onDropImagePng?(png)
            return true
        }
        if let urls = pb.readObjects(forClasses: [NSURL.self], options: nil) as? [URL],
           !urls.isEmpty {
            let items = urls.map { $0.isFileURL ? $0.path : $0.absoluteString }.filter { !$0.isEmpty }
            if !items.isEmpty {
                onDropFiles?(items)
                return true
            }
        }
        if let str = pb.string(forType: .string)?.trimmingCharacters(in: .whitespacesAndNewlines),
           !str.isEmpty {
            onDropText?(str)
            return true
        }
        return false
    }
}

final class StatusBarController: NSObject, NSWindowDelegate, NSApplicationDelegate {
    let statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
    let viewModel = MacGlideDropViewModel()
    var window: NSWindow?
    private var isShuttingDown = false
    private var pasteKeyMonitor: Any? = nil

    init(openWindowOnLaunch: Bool) {
        super.init()
        viewModel.onThemeChanged = { [weak self] pal in
            self?.applyWindowAppearance(pal)
        }
        viewModel.onRequestFrontWindow = { [weak self] in
            self?.showMainWindow()
        }

        if let btn = statusItem.button {
            if let img = NSImage(systemSymbolName: "antenna.radiowaves.left.and.right", accessibilityDescription: "GlideDrop") {
                img.isTemplate = true
                btn.image = img
                btn.imagePosition = .imageLeading
            }
            btn.title = " GlideDrop"
            let dropView = StatusBarDropView(frame: btn.bounds)
            dropView.autoresizingMask = [.width, .height]
            dropView.onDropFiles = { [weak self] paths in
                self?.viewModel.stagePathsOrUrls(paths)
            }
            dropView.onDropText = { [weak self] text in
                self?.viewModel.stageInlineText(text)
            }
            dropView.onDropImagePng = { [weak self] png in
                self?.viewModel.stageImageDataAsTempPng(png, prefix: "Dropped")
            }
            btn.addSubview(dropView)
        }

        let menu = NSMenu()
        let openWin = NSMenuItem(title: "Open GlideDrop…", action: #selector(showMainWindow), keyEquivalent: "s")
        openWin.target = self
        menu.addItem(openWin)
        menu.addItem(NSMenuItem.separator())

        let sendSel = NSMenuItem(title: "Stage Selected Finder File(s)…", action: #selector(sendFinderSelection), keyEquivalent: "a")
        sendSel.target = self
        menu.addItem(sendSel)

        let pickFile = NSMenuItem(title: "Select Files to Send…", action: #selector(chooseAndSendFile), keyEquivalent: "o")
        pickFile.target = self
        menu.addItem(pickFile)

        menu.addItem(NSMenuItem.separator())
        let openDl = NSMenuItem(title: "Open Received Files (~/Downloads)", action: #selector(openDownloads), keyEquivalent: "")
        openDl.target = self
        menu.addItem(openDl)

        menu.addItem(NSMenuItem.separator())
        let quitItem = NSMenuItem(title: "Quit GlideDrop", action: #selector(quitApp), keyEquivalent: "q")
        quitItem.target = self
        menu.addItem(quitItem)

        statusItem.menu = menu

        DistributedNotificationCenter.default().addObserver(
            self,
            selector: #selector(showMainWindow),
            name: SHOW_UI_NOTIFICATION,
            object: nil
        )
        DistributedNotificationCenter.default().addObserver(
            self,
            selector: #selector(handleStagePendingShareNotification),
            name: STAGE_PENDING_SHARE_NOTIFICATION,
            object: nil
        )

        if openWindowOnLaunch {
            DispatchQueue.main.async { [weak self] in
                self?.showMainWindow()
                self?.consumePendingSharedItems()
            }
        } else {
            DispatchQueue.main.async { [weak self] in
                self?.consumePendingSharedItems()
            }
        }
    }

    private func applyWindowAppearance(_ pal: MacThemePalette) {
        guard let win = window else { return }
        win.appearance = (viewModel.themeMode == "system") ? nil : NSAppearance(named: pal.isDark ? .darkAqua : .aqua)
        win.backgroundColor = NSColor(
            calibratedRed: pal.nsCanvasRed,
            green: pal.nsCanvasGreen,
            blue: pal.nsCanvasBlue,
            alpha: 1.0
        )
    }

    @objc func showMainWindow() {
        NSApp.setActivationPolicy(.regular)
        if window == nil {
            let win = NSWindow(
                contentRect: NSRect(x: 0, y: 0, width: 920, height: 720),
                styleMask: [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView],
                backing: .buffered,
                defer: false
            )
            win.title = "GlideDrop"
            win.titleVisibility = .hidden
            win.titlebarAppearsTransparent = true
            win.isMovableByWindowBackground = true
            win.center()
            win.isReleasedWhenClosed = false
            win.delegate = self
            win.contentView = NSHostingView(rootView: MacGlideDropMainView(vm: viewModel))
            window = win
        }
        applyWindowAppearance(viewModel.palette)
        viewModel.isMainWindowVisible = true
        viewModel.refreshSlow()
        viewModel.refreshFast()
        installPasteKeyMonitorIfNeeded()
        window?.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func installPasteKeyMonitorIfNeeded() {
        guard pasteKeyMonitor == nil else { return }
        pasteKeyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let self = self else { return event }
            let mods = event.modifierFlags.intersection(.deviceIndependentFlagsMask)
            guard let keyWin = NSApp.keyWindow,
                  keyWin === self.window else {
                return event
            }
            let vm = self.viewModel
            let hasRootModal = vm.pendingAsk != nil
                || vm.qrScannerVisible
                || vm.qrReceiveState != nil
                || vm.browserShareSetupVisible
                || vm.browserShareSheetVisible
                || vm.showLinkComposer
                || vm.showClearHistoryConfirm
                || vm.updateModalVisible
                || vm.showDestinationPickerModal
                || vm.protocolPickerPeer != nil
                || vm.localSendPinPrompt != nil
                || vm.quickShareOutgoingPinPrompt != nil
                || vm.pendingScannedQrUrl != nil
            if hasRootModal {
                return event
            }

            let isEditingText: Bool = {
                guard let responder = keyWin.firstResponder else { return false }
                return responder is NSTextView || responder is NSText || responder is NSTextField
            }()
            let chars = event.charactersIgnoringModifiers?.lowercased() ?? ""
            let code = event.keyCode

            // File Explorer shortcuts (tab 1)
            if vm.selectedTab == 1 {
                let explorer = vm.fileExplorer
                if code == 53 && mods.isEmpty { // Esc
                    let handled = explorer.dismissModalsOrSearch()
                    if handled {
                        keyWin.makeFirstResponder(nil)
                        return nil
                    }
                    return event
                }
                if explorer.hasActiveModal {
                    return event
                }
                if mods == .command && chars == "f" {
                    DispatchQueue.main.async { explorer.focusSearch() }
                    return nil
                }
                if !isEditingText {
                    if mods == .command && chars == "a" {
                        DispatchQueue.main.async { explorer.selectAll() }
                        return nil
                    }
                    if mods == .command && code == 51 { // Cmd+Backspace
                        if !explorer.selectedPaths.isEmpty {
                            DispatchQueue.main.async { explorer.promptTrashSelection() }
                            return nil
                        }
                    }
                    if mods.isEmpty && code == 49 { // Space -> Quick Look
                        if !explorer.selectedPaths.isEmpty {
                            DispatchQueue.main.async { explorer.quickLookSelection() }
                            return nil
                        }
                    }
                    if (mods.isEmpty && (code == 36 || code == 76)) || (mods == .command && code == 125) { // Return / Cmd+Down
                        if !explorer.selectedPaths.isEmpty {
                            DispatchQueue.main.async { explorer.openSelection() }
                            return nil
                        }
                    }
                    if mods == .command && code == 126 { // Cmd+Up -> parent dir
                        DispatchQueue.main.async { explorer.goUp() }
                        return nil
                    }
                    if mods == .command && chars == "[" {
                        DispatchQueue.main.async { explorer.goBack() }
                        return nil
                    }
                    if mods == .command && chars == "]" {
                        DispatchQueue.main.async { explorer.goForward() }
                        return nil
                    }
                    if mods == [.command, .shift] && chars == "n" {
                        DispatchQueue.main.async { explorer.promptNewFolder() }
                        return nil
                    }
                    if mods.isEmpty && code == 125 { // Down arrow
                        DispatchQueue.main.async { explorer.moveSelection(delta: 1) }
                        return nil
                    }
                    if mods.isEmpty && code == 126 { // Up arrow
                        DispatchQueue.main.async { explorer.moveSelection(delta: -1) }
                        return nil
                    }
                }
            }

            guard mods == .command, chars == "v", !isEditingText else {
                return event
            }
            DispatchQueue.main.async {
                vm.stageClipboard()
                if vm.selectedTab != 0 && !vm.stagedItems.isEmpty {
                    vm.selectedTab = 0
                }
            }
            return nil
        }
    }

    private func performCleanShutdown(stopBleOnMain: Bool = true) {
        if let mon = pasteKeyMonitor {
            NSEvent.removeMonitor(mon)
            pasteKeyMonitor = nil
        }
        InteropBridgeManager.shared.stop()
        if stopBleOnMain {
            BleGlideDropDaemon.shared?.stopAdvertisingAndScanning()
        }
        viewModel.stopBrowserShare()
        viewModel.closeQrReceive()
        macCleanupQrSharePngFiles()
        restoreMacInternetWifi()
        AwdlLoopbackBridge.syncVisibility(false)
        clearActivePeersOnDisk()
        let shutdownTargets: [(file: String, requiredPatterns: [String])] = [
            ("daemon.pid", ["cert.pem", "glidedrop.sh"]),
            ("awdl-mdns.pid", ["dns-sd", "_airdrop._tcp"]),
        ]
        for (pf, requiredPatterns) in shutdownTargets {
            let f = STATE_DIR.appendingPathComponent(pf)
            if let s = try? String(contentsOf: f, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
               let pid = Int32(s), pid > 1, pid != getpid(),
               isVerifiedGlideDropPid(pid, matchingAll: requiredPatterns) {
                kill(pid, SIGTERM)
            }
            try? FileManager.default.removeItem(at: f)
        }
        for cleanupFile in [
            "ble-daemon.pid",
            "transfer_progress.json",
            "tx_in_progress.lock",
            "lan_fallback_active.flag",
            "pending_ask.json",
            "prev_proxy_settings.json",
            "proxy_state.lock",
            "p2p_session_token.json",
            "p2p_outgoing_token.json",
            "active_p2p_session.json",
            "awdl_bridge_port",
            "mac_rx_port",
            "finder_proxy_port",
            "finder_proxy_sock",
            "finder_proxy.sock",
            "pinned_peer_tls_fingerprint.txt",
            "wp2p_authorized_session.json"
        ] {
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent(cleanupFile))
        }
    }

    private func stopAllDaemonsAndQuit() {
        guard !isShuttingDown else { return }
        isShuttingDown = true
        BleGlideDropDaemon.shared?.stopAdvertisingAndScanning()
        var terminated = false
        let finishQuit = {
            DispatchQueue.main.async {
                guard !terminated else { return }
                terminated = true
                NSApp.terminate(nil)
            }
        }
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            self?.performCleanShutdown(stopBleOnMain: false)
            finishQuit()
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 5.0) {
            guard !terminated else { return }
            terminated = true
            NSApp.terminate(nil)
        }
    }

    func windowWillClose(_ notification: Notification) {
        viewModel.isMainWindowVisible = false
        // Keep menu bar icon and background P2P receiver alive when closing the window
        if !isShuttingDown {
            NSApp.setActivationPolicy(.accessory)
        }
    }

    func windowDidChangeOcclusionState(_ notification: Notification) {
        guard let win = notification.object as? NSWindow, win === window else { return }
        let visible = win.occlusionState.contains(.visible)
        if viewModel.isMainWindowVisible != visible {
            viewModel.isMainWindowVisible = visible
            if visible {
                viewModel.refreshFast()
            }
        }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        return false
    }

    @objc func handleStagePendingShareNotification() {
        DispatchQueue.main.async { [weak self] in
            self?.consumePendingSharedItems()
        }
    }

    private func consumePendingSharedItems() {
        let items = drainPendingSharedItems()
        guard !items.isEmpty else { return }
        showMainWindow()
        viewModel.stagePathsOrUrls(items)
    }

    func application(_ application: NSApplication, open urls: [URL]) {
        let items = extractSharedItems(fromOpenUrls: urls)
        guard !items.isEmpty else {
            showMainWindow()
            return
        }
        DispatchQueue.main.async { [weak self] in
            self?.showMainWindow()
            self?.viewModel.stagePathsOrUrls(items)
        }
    }

    func application(_ sender: NSApplication, openFiles filenames: [String]) {
        guard !filenames.isEmpty else {
            sender.reply(toOpenOrPrint: .success)
            return
        }
        DispatchQueue.main.async { [weak self] in
            self?.showMainWindow()
            self?.viewModel.stagePathsOrUrls(filenames)
        }
        sender.reply(toOpenOrPrint: .success)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag {
            showMainWindow()
        }
        return true
    }

    func applicationWillTerminate(_ notification: Notification) {
        if !isShuttingDown {
            isShuttingDown = true
            performCleanShutdown()
        }
    }

    @objc func sendFinderSelection() {
        showMainWindow()
        viewModel.stageFinderSelection()
    }

    @objc func chooseAndSendFile() {
        showMainWindow()
        viewModel.chooseFilesForCategory(title: "Files", types: [])
    }

    @objc func openDownloads() {
        let dl = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads")
        NSWorkspace.shared.open(dl)
    }

    @objc func quitApp() {
        stopAllDaemonsAndQuit()
    }
}

// ============================================================================
// AWDL Peer-to-Peer Socket Bridge (unlocks XNU INP_AWDL_UNRESTRICTED on awdl0)
// ============================================================================
final class AwdlLoopbackBridge {
    private static let sharedLock = NSLock()
    static var shared: AwdlLoopbackBridge?

    private let connLock = NSLock()
    private var activeConnections: [ObjectIdentifier: NWConnection] = [:]
    static let maxBridgeConnections = 8

    private var listener: NWListener
    private var airDropBrowser: NWBrowser?
    private let params: NWParameters
    private let sockPathOverride: String?
    private let stateDir: URL
    private var triedEphemeralFallback = false
    private let queue = DispatchQueue(label: "com.glidedrop.awdl-bridge", qos: .userInitiated)

    static func syncVisibility(_ visible: Bool) {
        sharedLock.lock()
        defer { sharedLock.unlock() }
        if visible {
            if shared == nil {
                shared = try? AwdlLoopbackBridge()
            }
        } else {
            shared?.stop()
            shared = nil
        }
    }

    init(
        listenPort: UInt16 = 0,
        sockPath: String? = nil,
        stateDir: URL = STATE_DIR
    ) throws {
        let tcpOptions = NWProtocolTCP.Options()
        tcpOptions.noDelay = true
        let p = NWParameters(tls: nil, tcp: tcpOptions)
        p.includePeerToPeer = true
        // Restrict strictly to AWDL (.other + awdl* interface name); prohibit LAN/cellular/loopback interfaces
        p.prohibitedInterfaceTypes = [.wifi, .wiredEthernet, .cellular, .loopback]
        self.params = p
        self.sockPathOverride = sockPath
        self.stateDir = stateDir
        let nwPort = NWEndpoint.Port(rawValue: listenPort) ?? .any
        self.listener = try NWListener(using: p, on: nwPort)
        configureAndStart(listener: self.listener, requestedPort: listenPort)
        startAirDropBrowser()
    }

    private func startAirDropBrowser() {
        let browserParams = NWParameters()
        browserParams.includePeerToPeer = true
        let descriptor = NWBrowser.Descriptor.bonjour(type: "_airdrop._tcp", domain: "local.")
        let browser = NWBrowser(for: descriptor, using: browserParams)
        let selfInstanceId = (try? String(contentsOf: stateDir.appendingPathComponent("awdl_instance_id"), encoding: .utf8))?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        browser.browseResultsChangedHandler = { results, _ in
            var externalNames: [String] = []
            for res in results {
                if case .service(let name, _, _, _) = res.endpoint {
                    if !selfInstanceId.isEmpty && (name == selfInstanceId || name.hasPrefix("\(selfInstanceId) (")) {
                        continue
                    }
                    externalNames.append(name)
                }
            }
            if !externalNames.isEmpty {
                print("[AWDL-Browser] Discovered \(externalNames.count) external _airdrop._tcp peer(s): \(externalNames.joined(separator: ", "))")
                fflush(stdout)
            }
        }
        browser.stateUpdateHandler = { state in
            if case .failed(let err) = state {
                print("[AWDL-Browser] _airdrop._tcp browser failed: \(err)")
                fflush(stdout)
            }
        }
        browser.start(queue: queue)
        self.airDropBrowser = browser
    }

    func stop() {
        airDropBrowser?.cancel()
        airDropBrowser = nil
        listener.cancel()
        connLock.lock()
        let conns = Array(activeConnections.values)
        activeConnections.removeAll()
        connLock.unlock()
        for conn in conns {
            conn.cancel()
        }
        try? FileManager.default.removeItem(at: stateDir.appendingPathComponent("awdl_bridge_port"))
    }

    private func tryAcquireSlot(for conn: NWConnection) -> Bool {
        connLock.lock()
        defer { connLock.unlock() }
        guard activeConnections.count < Self.maxBridgeConnections else { return false }
        activeConnections[ObjectIdentifier(conn)] = conn
        return true
    }

    private func releaseSlot(for conn: NWConnection) {
        connLock.lock()
        activeConnections.removeValue(forKey: ObjectIdentifier(conn))
        connLock.unlock()
    }

    private func configureAndStart(listener activeListener: NWListener, requestedPort: UInt16) {
        activeListener.stateUpdateHandler = { [weak self] state in
            guard let self = self else { return }
            switch state {
            case .ready:
                let boundPort = activeListener.port?.rawValue ?? requestedPort
                if boundPort > 0 {
                    writeAwdlBridgePortFile(port: Int(boundPort), stateDir: self.stateDir)
                }
                print("[AWDL-Bridge] NWListener ready on port \(boundPort)")
                fflush(stdout)
            case .failed(let err):
                print("[AWDL-Bridge] NWListener(\(requestedPort)) failed: \(err)")
                fflush(stdout)
                if !self.triedEphemeralFallback && requestedPort != 0 {
                    self.triedEphemeralFallback = true
                    do {
                        let fallback = try NWListener(using: self.params, on: .any)
                        activeListener.cancel()
                        self.listener = fallback
                        self.configureAndStart(listener: fallback, requestedPort: 0)
                    } catch {
                        print("[AWDL-Bridge] Fallback NWListener failed: \(error)")
                        fflush(stdout)
                    }
                }
            default:
                print("[AWDL-Bridge] NWListener(\(requestedPort)) state: \(state)")
                fflush(stdout)
            }
        }
        activeListener.newConnectionHandler = { [weak self] incoming in
            guard let self = self else {
                incoming.cancel()
                return
            }
            guard loadMacSettings().visible else {
                incoming.cancel()
                return
            }
            guard self.tryAcquireSlot(for: incoming) else {
                incoming.cancel()
                return
            }
            var didStartPump = false
            incoming.stateUpdateHandler = { [weak self] state in
                guard let self = self else {
                    incoming.cancel()
                    return
                }
                switch state {
                case .ready:
                    guard !didStartPump else { return }
                    didStartPump = true
                    guard loadMacSettings().visible,
                          let path = incoming.currentPath else {
                        self.releaseSlot(for: incoming)
                        incoming.cancel()
                        return
                    }
                    let isProhibited = path.usesInterfaceType(.wifi) ||
                        path.usesInterfaceType(.wiredEthernet) ||
                        path.usesInterfaceType(.cellular) ||
                        path.usesInterfaceType(.loopback)
                    let ifNames = path.availableInterfaces.map { $0.name }
                    let localAddrs = localAwdlLinkLocalIpv6Addresses()
                    let endpointsAllowed = !localAddrs.isEmpty &&
                        isAllowedAwdlEndpoint(path.localEndpoint, allowedLocalAddresses: localAddrs) &&
                        isAllowedAwdlEndpoint(path.remoteEndpoint, allowedLocalAddresses: localAddrs)
                    if isProhibited || !isAllowedAwdlInterfaceNames(ifNames) || !endpointsAllowed {
                        print("[AWDL-Bridge] Dropping unauthorized connection on non-AWDL or foreign path (interfaces=\(ifNames))")
                        fflush(stdout)
                        self.releaseSlot(for: incoming)
                        incoming.cancel()
                        return
                    }
                    let resolvedSockPath = self.sockPathOverride ?? readFinderProxySockPath(stateDir: self.stateDir)
                    guard FileManager.default.fileExists(atPath: resolvedSockPath) else {
                        print("[AWDL-Bridge] Finder proxy Unix socket missing at \(resolvedSockPath)")
                        fflush(stdout)
                        self.releaseSlot(for: incoming)
                        incoming.cancel()
                        return
                    }
                    print("[AWDL-Bridge] Forwarding Finder AirDrop connection to finder_proxy.sock")
                    fflush(stdout)
                    let outgoing = NWConnection(to: .unix(path: resolvedSockPath), using: .tcp)
                    outgoing.stateUpdateHandler = { [weak self] outState in
                        switch outState {
                        case .failed(_), .cancelled:
                            self?.releaseSlot(for: incoming)
                            incoming.cancel()
                        default:
                            break
                        }
                    }
                    outgoing.start(queue: self.queue)
                    Self.pump(from: incoming, to: outgoing)
                    Self.pump(from: outgoing, to: incoming)
                case .failed(_), .cancelled:
                    self.releaseSlot(for: incoming)
                default:
                    break
                }
            }
            incoming.start(queue: self.queue)
        }
        activeListener.start(queue: self.queue)
    }

    static func pump(from src: NWConnection, to dst: NWConnection) {
        src.receive(minimumIncompleteLength: 1, maximumLength: 1_048_576) { data, _, isComplete, error in
            if let d = data, !d.isEmpty {
                dst.send(content: d, completion: .contentProcessed { sendErr in
                    if sendErr != nil {
                        src.cancel()
                        dst.cancel()
                    } else if !isComplete && error == nil {
                        pump(from: src, to: dst)
                    } else {
                        src.cancel()
                        dst.cancel()
                    }
                })
            } else {
                src.cancel()
                dst.cancel()
            }
        }
    }
}

private var sigIntSource: DispatchSourceSignal?
private var sigTermSource: DispatchSourceSignal?

func terminateActiveChildTxProcess() {
    activeChildTxLock.lock()
    let child = activeChildTxProcess
    activeChildTxLock.unlock()
    if let p = child, p.isRunning {
        p.terminate()
    }
}

func installSafeSignalHandlers() {
    signal(SIGINT, SIG_IGN)
    signal(SIGTERM, SIG_IGN)
    let q = DispatchQueue.global(qos: .userInitiated)
    let sInt = DispatchSource.makeSignalSource(signal: SIGINT, queue: q)
    sInt.setEventHandler {
        terminateActiveChildTxProcess()
        restoreMacInternetWifi()
        exit(130)
    }
    sInt.resume()
    sigIntSource = sInt

    let sTerm = DispatchSource.makeSignalSource(signal: SIGTERM, queue: q)
    sTerm.setEventHandler {
        terminateActiveChildTxProcess()
        restoreMacInternetWifi()
        exit(143)
    }
    sTerm.resume()
    sigTermSource = sTerm
}

func joinHotspotFromCli() -> Bool {
    let stdinData = FileHandle.standardInput.readDataToEndOfFile()
    guard let obj = try? JSONSerialization.jsonObject(with: stdinData) as? [String: Any],
          let rawSsid = obj["ssid"] as? String,
          let rawPass = obj["passphrase"] as? String,
          let rawGateway = obj["gatewayIp"] as? String else {
        fputs("[-] Invalid join-hotspot JSON input\n", stderr)
        return false
    }
    let ssid = rawSsid.trimmingCharacters(in: .controlCharacters)
    let pass = rawPass.trimmingCharacters(in: .controlCharacters)
    let gw = rawGateway.trimmingCharacters(in: .whitespacesAndNewlines)
    guard (1...64).contains(ssid.count),
          (8...63).contains(pass.count),
          isRfc1918Ipv4(gw) else {
        fputs("[-] Invalid hotspot credentials or gateway IP\n", stderr)
        return false
    }
    let parts = gw.split(separator: ".")
    guard parts.count == 4 else { return false }
    let cidr = "\(parts[0]).\(parts[1]).\(parts[2]).0/24"
    let iface = getWifiInterfaceName()

    saveCurrentWifiSsid()
    _ = pauseCloudflareWarpIfNeeded()

    let session = HotspotSession(ssid: ssid, interfaceName: iface, gatewayIp: gw, cidr: cidr)
    if let d = try? JSONEncoder().encode(session) {
        ensurePrivateStateDir(STATE_DIR)
        _ = writeAtomicPrivateFile(data: d, to: HOTSPOT_SESSION_FILE)
    }

    var associated = false
    for attempt in 1...3 {
        if joinWifiDirectNetwork(iface: iface, ssid: ssid, pass: pass, logPrefix: "[Hotspot]", attempt: attempt) {
            associated = true
            break
        }
        Thread.sleep(forTimeInterval: 0.5)
    }
    guard associated else {
        restoreMacInternetWifi(ssid: ssid)
        return false
    }

    let deadline = Date().addingTimeInterval(12.0)
    while Date() < deadline {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        if getifaddrs(&ifaddr) == 0, let firstAddr = ifaddr {
            var foundIp: String? = nil
            for ptr in sequence(first: firstAddr, next: { $0.pointee.ifa_next }) {
                let flags = Int32(ptr.pointee.ifa_flags)
                if (flags & (IFF_UP | IFF_RUNNING | IFF_LOOPBACK)) == (IFF_UP | IFF_RUNNING) {
                    let name = String(cString: ptr.pointee.ifa_name)
                    if name == iface, let sa = ptr.pointee.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) {
                        var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                        if getnameinfo(sa, socklen_t(sa.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                            let ip = String(cString: host)
                            if cidrContains(cidr: cidr, ip: ip) && ip != gw {
                                foundIp = ip
                                break
                            }
                        }
                    }
                }
            }
            freeifaddrs(ifaddr)
            if let ip = foundIp {
                print("JOINED \(ip)")
                fflush(stdout)
                return true
            }
        }
        Thread.sleep(forTimeInterval: 0.25)
    }

    restoreMacInternetWifi(ssid: ssid)
    return false
}

func runGlideDropMain() throws {
    signal(SIGPIPE, SIG_IGN)
    atexit {
        if isProxyEnabledInCurrentProcess() {
            disableMacInternetProxy()
        }
    }

    let args = CommandLine.arguments
    if args.count >= 2 && args[1] == "restore-wifi" {
        restoreMacInternetWifi()
        exit(0)
    } else if args.count >= 2 && args[1] == "join-hotspot" {
        exit(joinHotspotFromCli() ? 0 : 1)
    } else if args.count >= 2 && args[1] == "send" {
        installSafeSignalHandlers()
        var filteredArgs: [String] = []
        var cliPeerId: String? = nil
        var cliProtocol: String? = nil
        let rawArgs = Array(args.dropFirst(2))
        var idx = 0
        while idx < rawArgs.count {
            let cur = rawArgs[idx]
            if cur == "--" {
                filteredArgs.append(contentsOf: rawArgs[(idx + 1)...])
                break
            } else if cur == "--pin" || cur == "--peer" || cur == "--serial" {
                idx += 2
                continue
            } else if cur.hasPrefix("--pin=") || cur.hasPrefix("--peer=") || cur.hasPrefix("--serial=") {
                idx += 1
                continue
            } else if cur == "--protocol" {
                if idx + 1 < rawArgs.count {
                    cliProtocol = rawArgs[idx + 1]
                }
                idx += 2
                continue
            } else if cur.hasPrefix("--protocol=") {
                cliProtocol = String(cur.dropFirst("--protocol=".count))
                idx += 1
                continue
            } else if cur == "--peer-id" {
                if idx + 1 < rawArgs.count {
                    cliPeerId = rawArgs[idx + 1]
                }
                idx += 2
                continue
            }
            filteredArgs.append(cur)
            idx += 1
        }
        var urls: [String] = []
        var fileUrls: [URL] = []
        for item in filteredArgs {
            let trimmed = item.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            if let safeUrl = parseSafeExternalWebUrl(trimmed) {
                urls.append(safeUrl.absoluteString)
            } else {
                let lower = trimmed.lowercased()
                if lower.hasPrefix("http://") || lower.hasPrefix("https://") {
                    continue
                }
                let u = URL(fileURLWithPath: trimmed)
                if let attrs = try? FileManager.default.attributesOfItem(atPath: u.path),
                   let ftype = attrs[.type] as? FileAttributeType,
                   ftype != .typeSymbolicLink,
                   FileManager.default.fileExists(atPath: u.path) {
                    fileUrls.append(u)
                }
            }
        }
        guard !fileUrls.isEmpty || !urls.isEmpty else {
            writeProgressJson(active: false)
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            print("Usage: glidedrop-daemon send <file_or_url1> [file_or_url2 ...]")
            exit(1)
        }
        // Forward CLI/Finder Share sends through the running /Applications/GlideDrop.app daemon
        // when alive so CoreBluetooth and CoreLocation keep the active GUI bundle TCC grants.
        if let pidStr = try? String(contentsOf: STATE_DIR.appendingPathComponent("ble-daemon.pid"), encoding: .utf8)
               .trimmingCharacters(in: .whitespacesAndNewlines),
           let daemonPid = Int32(pidStr),
           daemonPid > 1,
           daemonPid != getpid(),
           kill(daemonPid, 0) == 0,
           isVerifiedGlideDropPid(daemonPid, matchingAny: ["glidedrop-daemon", "GlideDrop"]) {
            let sockPath = STATE_DIR.appendingPathComponent("ble_send.sock").path
            if var addr = BleGlideDropDaemon.makeUnixSocketAddress(path: sockPath),
               FileManager.default.fileExists(atPath: sockPath) {
                let fd = socket(AF_UNIX, SOCK_STREAM, 0)
                if fd >= 0 {
                    let connRc = withUnsafePointer(to: &addr) { ptr in
                        ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { saPtr in
                            Darwin.connect(fd, saPtr, socklen_t(MemoryLayout<sockaddr_un>.size))
                        }
                    }
                    if connRc == 0 {
                        var payload: [String: Any] = [
                            "files": fileUrls.map { $0.path },
                            "urls": urls
                        ]
                        if let cliPeerId = cliPeerId, !cliPeerId.isEmpty {
                            payload["peerId"] = cliPeerId
                        }
                        if let cliProtocol = cliProtocol, !cliProtocol.isEmpty {
                            payload["protocol"] = cliProtocol
                        }
                        if let jsonData = try? JSONSerialization.data(withJSONObject: payload),
                           var lineStr = String(data: jsonData, encoding: .utf8) {
                            lineStr.append("\n")
                            _ = lineStr.withCString { Darwin.send(fd, $0, strlen($0), 0) }
                        }
                        var respData = Data()
                        var chunk = [UInt8](repeating: 0, count: 4096)
                        while respData.count < 262_144 {
                            let n = recv(fd, &chunk, chunk.count, 0)
                            if n <= 0 { break }
                            respData.append(chunk, count: n)
                            if respData.contains(0x0A) { break }
                        }
                        close(fd)
                        if let respStr = String(data: respData, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines),
                           let rData = respStr.data(using: .utf8),
                           let rObj = (try? JSONSerialization.jsonObject(with: rData)) as? [String: Any],
                           let exitCode = rObj["exitCode"] as? Int32 ?? (rObj["exitCode"] as? Int).map(Int32.init) {
                            let msg = (rObj["message"] as? String) ?? ""
                            if !msg.isEmpty {
                                print(msg)
                                fflush(stdout)
                            }
                            exit(exitCode)
                        }
                    } else {
                        close(fd)
                    }
                }
            }
        }
        if Bundle.main.bundleIdentifier != nil {
            let cliApp = NSApplication.shared
            cliApp.setActivationPolicy(.accessory)
        }
        let sender: BleGlideDropSender
        do {
            sender = try BleGlideDropSender(files: fileUrls, urls: urls, preferredPeerId: cliPeerId, requestedProtocol: cliProtocol)
        } catch {
            writeProgressJson(active: false)
            try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
            print("[BLE-Send] \(error.localizedDescription)")
            exit(1)
        }
        withExtendedLifetime(sender) {
            var deadline = BleSenderActivityDeadline()
            let watchdog = Timer(timeInterval: 1.0, repeats: true) { _ in
                guard deadline.hasTimedOut(transferStarted: sender.connectState.transferStarted,
                                           progressUpdatedAt: senderProgressUpdatedAt(),
                                           now: Date().timeIntervalSince1970) else { return }
                sender.connectState.isTerminalFailure = true
                terminateActiveChildTxProcess()
                writeProgressJson(active: false)
                try? FileManager.default.removeItem(at: STATE_DIR.appendingPathComponent("tx_in_progress.lock"))
                clearOutgoingP2pToken()
                if needsMacInternetWifiRestore() {
                    restoreMacInternetWifi()
                } else {
                    clearActiveP2pSession()
                }
                print(sender.connectState.transferStarted
                      ? "[BLE-Send] Send stalled: no sender activity for 300s"
                      : "[BLE-Send] Timed out establishing BLE L2CAP connection")
                exit(1)
            }
            RunLoop.main.add(watchdog, forMode: .common)
            defer { watchdog.invalidate() }
            RunLoop.main.run()
        }
    } else {
        let isBackgroundDaemon = args.count >= 2 && args[1] == "daemon"
        var launchShareItems: [String] = []
        if !isBackgroundDaemon && args.count >= 2 {
            var argUrls: [URL] = []
            for raw in args.dropFirst() {
                if raw.lowercased().hasPrefix("glidedrop://"), let u = URL(string: raw) {
                    argUrls.append(u)
                } else if FileManager.default.fileExists(atPath: raw) {
                    argUrls.append(URL(fileURLWithPath: raw))
                }
            }
            launchShareItems = extractSharedItems(fromOpenUrls: argUrls)
            if !launchShareItems.isEmpty {
                appendPendingSharedItems(launchShareItems)
            }
        }

        let blePidFile = STATE_DIR.appendingPathComponent("ble-daemon.pid")
        if let pidStr = try? String(contentsOf: blePidFile, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
           let existingPid = Int32(pidStr),
           existingPid > 1,
           existingPid != getpid(),
           kill(existingPid, 0) == 0,
           isVerifiedGlideDropPid(existingPid, matchingAny: ["glidedrop-daemon", "GlideDrop"]) {
            if !launchShareItems.isEmpty {
                DistributedNotificationCenter.default().postNotificationName(
                    STAGE_PENDING_SHARE_NOTIFICATION,
                    object: nil,
                    userInfo: nil,
                    deliverImmediately: true
                )
            } else if !isBackgroundDaemon {
                DistributedNotificationCenter.default().postNotificationName(
                    SHOW_UI_NOTIFICATION,
                    object: nil,
                    userInfo: nil,
                    deliverImmediately: true
                )
            }
            exit(0)
        }

        ensurePrivateStateDir(STATE_DIR)
        if let pidData = String(getpid()).data(using: .utf8) {
            _ = writeAtomicPrivateFile(data: pidData, to: blePidFile)
        }
        installSafeSignalHandlers()

        // Crash recovery: restore full Wi-Fi / WARP / proxy state when needed, else proxy only.
        if needsMacInternetWifiRestore() {
            print("[BLE-Daemon] Lingering P2P/WARP/proxy state detected on startup. Performing Wi-Fi/proxy crash recovery...")
            fflush(stdout)
            restoreMacInternetWifi()
        } else {
            disableMacInternetProxy()
        }

        let app = NSApplication.shared
        app.setActivationPolicy(isBackgroundDaemon ? .accessory : .regular)
        if let icns = Bundle.main.url(forResource: "AppIcon", withExtension: "icns"),
           let iconImg = NSImage(contentsOf: icns) {
            app.applicationIconImage = iconImg
        } else if let iconImg = NSImage(contentsOfFile: REPO_ROOT.appendingPathComponent("GlideDrop.app/Contents/Resources/AppIcon.icns").path) {
            app.applicationIconImage = iconImg
        } else if let iconImg = NSImage(contentsOfFile: FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".glidedrop/AppIcon.icns").path) {
            app.applicationIconImage = iconImg
        }
        let daemon = BleGlideDropDaemon()
        let bar = StatusBarController(openWindowOnLaunch: !isBackgroundDaemon)
        app.delegate = bar
        AwdlLoopbackBridge.syncVisibility(loadMacSettings().visible)
        withExtendedLifetime((daemon, bar)) {
            app.run()
        }
    }
}

#if !GLIDEDROP_TESTING
@main
struct GlideDropDaemonMainEntry {
    static func main() {
        do {
            try runGlideDropMain()
        } catch {
            fputs("[GlideDrop] Fatal error: \(error.localizedDescription)\n", stderr)
            exit(1)
        }
    }
}
#endif
