import Foundation
import SwiftUI
import CryptoKit

let MAC_LATEST_RELEASE_API_URL = "https://api.github.com/repos/jakharamit44/glidedrop/releases/latest"

struct MacUpdateInfo: Equatable {
    let currentVersion: String
    let latestVersion: String
    let isUpdateAvailable: Bool
    let releaseNotes: String
    let assetName: String
    let assetUrl: URL?
    let assetSizeBytes: Int64
    let checksumsUrl: URL?
}

enum MacUpdateState: Equatable {
    case idle
    case checking
    case upToDate(version: String)
    case available(MacUpdateInfo)
    case downloading(progress: Double, downloadedBytes: Int64, totalBytes: Int64)
    case verifying
    case readyToInstall(fileUrl: URL, info: MacUpdateInfo)
    case failed(String)
}

private struct ParsedSemver {
    let core: [Int]
    let pre: [String]
}

private func parseSemver(_ raw: String) -> ParsedSemver? {
    var trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    if trimmed.hasPrefix("v") || trimmed.hasPrefix("V") {
        trimmed.removeFirst()
    }
    guard !trimmed.isEmpty else { return nil }
    let noBuild = trimmed.split(separator: "+", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? trimmed
    let dashSplit = noBuild.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
    let coreStr = String(dashSplit[0])
    guard !coreStr.isEmpty else { return nil }
    let coreParts = coreStr.split(separator: ".", omittingEmptySubsequences: false)
    var coreNums: [Int] = []
    for part in coreParts {
        guard !part.isEmpty, let num = Int(part), num >= 0 else { return nil }
        coreNums.append(num)
    }
    let preParts: [String]
    if dashSplit.count > 1 && !dashSplit[1].isEmpty {
        preParts = dashSplit[1].split(separator: ".", omittingEmptySubsequences: false).map(String.init)
    } else {
        preParts = []
    }
    return ParsedSemver(core: coreNums, pre: preParts)
}

func macCompareSemver(_ current: String, _ latest: String) -> Int {
    guard let a = parseSemver(current), let b = parseSemver(latest) else {
        let ca = current.trimmingCharacters(in: .whitespacesAndNewlines)
        let cb = latest.trimmingCharacters(in: .whitespacesAndNewlines)
        if ca == cb { return 0 }
        return ca.compare(cb, options: .numeric) == .orderedAscending ? -1 : 1
    }
    let maxCore = max(a.core.count, b.core.count)
    for i in 0..<maxCore {
        let va = i < a.core.count ? a.core[i] : 0
        let vb = i < b.core.count ? b.core[i] : 0
        if va != vb {
            return va < vb ? -1 : 1
        }
    }
    if a.pre.isEmpty && b.pre.isEmpty { return 0 }
    if a.pre.isEmpty { return 1 }
    if b.pre.isEmpty { return -1 }

    let maxPre = max(a.pre.count, b.pre.count)
    for i in 0..<maxPre {
        if i >= a.pre.count { return -1 }
        if i >= b.pre.count { return 1 }
        let pa = a.pre[i]
        let pb = b.pre[i]
        if pa == pb { continue }
        let na = Int(pa)
        let nb = Int(pb)
        switch (na, nb) {
        case let (ia?, ib?):
            return ia < ib ? -1 : 1
        case (_?, nil):
            return -1
        case (nil, _?):
            return 1
        case (nil, nil):
            return pa < pb ? -1 : 1
        }
    }
    return 0
}

func macVerifySha256Digest(_ digest: SHA256.Digest, expectedHex: String) -> Bool {
    let hexBytes = Array(expectedHex.utf8)
    guard hexBytes.count == 64 else { return false }
    func hexNibble(_ c: UInt8) -> UInt8? {
        switch c {
        case 48...57: return c - 48
        case 65...70: return c - 55
        case 97...102: return c - 87
        default: return nil
        }
    }
    var expectedBytes = [UInt8]()
    expectedBytes.reserveCapacity(32)
    for i in stride(from: 0, to: 64, by: 2) {
        guard let hi = hexNibble(hexBytes[i]), let lo = hexNibble(hexBytes[i + 1]) else {
            return false
        }
        expectedBytes.append((hi << 4) | lo)
    }
    let actualBytes = Array(digest)
    guard actualBytes.count == 32, expectedBytes.count == 32 else { return false }
    var diff: UInt8 = 0
    for i in 0..<32 {
        diff |= actualBytes[i] ^ expectedBytes[i]
    }
    return diff == 0
}

func macParseSha256Sums(_ text: String) -> [String: String] {
    var result: [String: String] = [:]
    let hexChars = CharacterSet(charactersIn: "0123456789abcdefABCDEF")
    for rawLine in text.components(separatedBy: .newlines) {
        let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
        if line.isEmpty || line.hasPrefix("#") { continue }
        guard let wsIdx = line.firstIndex(where: { $0 == " " || $0 == "\t" }) else { continue }
        let hashPart = String(line[..<wsIdx]).trimmingCharacters(in: .whitespaces)
        guard hashPart.count == 64,
              hashPart.unicodeScalars.allSatisfy({ hexChars.contains($0) }) else {
            continue
        }
        var namePart = String(line[wsIdx...]).trimmingCharacters(in: .whitespaces)
        if namePart.hasPrefix("*") {
            namePart.removeFirst()
        }
        namePart = namePart.trimmingCharacters(in: .whitespaces)
        guard !namePart.isEmpty else { continue }
        let base = (namePart as NSString).lastPathComponent
        guard !base.isEmpty, base != ".", base != ".." else { continue }
        result[base] = hashPart.lowercased()
    }
    return result
}

func macIsTrustedGithubUrl(_ url: URL) -> Bool {
    guard let scheme = url.scheme?.lowercased(), scheme == "https" else { return false }
    if url.user != nil || url.password != nil { return false }
    if let port = url.port, port != 443 { return false }
    guard let rawHost = url.host?.lowercased(), !rawHost.isEmpty else { return false }
    if rawHost.unicodeScalars.contains(where: { $0.value <= 0x20 || $0.value == 0x7F }) ||
        rawHost.contains("@") || rawHost.contains("%") {
        return false
    }
    var host = rawHost
    while host.hasSuffix(".") {
        host.removeLast()
    }
    guard !host.isEmpty else { return false }
    let path = url.path
    if path.split(separator: "/").contains("..") { return false }
    switch host {
    case "github.com":
        return path.hasPrefix("/jakharamit44/glidedrop/releases/")
    case "api.github.com":
        return path == "/repos/jakharamit44/glidedrop/releases"
            || path.hasPrefix("/repos/jakharamit44/glidedrop/releases/")
    case "objects.githubusercontent.com", "release-assets.githubusercontent.com":
        return true
    default:
        return false
    }
}

// MARK: - Temporary Cache Calculation & Cleanup

private let macProtectedStateNames: Set<String> = [
    "cert.pem", "key.pem", "settings.json", "trusted_peers.json", "history.json"
]

private func macIsProtectedCacheEntry(_ url: URL) -> Bool {
    let name = url.lastPathComponent
    let lower = name.lowercased()
    if macProtectedStateNames.contains(lower) { return true }
    if lower.hasSuffix(".pid") || lower.hasSuffix(".sock") || lower.hasSuffix(".lock") ||
        lower.hasSuffix(".pem") || lower.hasSuffix(".key") {
        return true
    }
    if lower.hasPrefix("glidedrop_swift_tests_") { return true }
    if let rv = try? url.resourceValues(forKeys: [.isSymbolicLinkKey]), rv.isSymbolicLink == true {
        return true
    }
    if let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
       let ftype = attrs[.type] as? FileAttributeType, ftype == .typeSocket {
        return true
    }
    return false
}

private func macDirectoryRegularBytes(_ dir: URL) -> Int64 {
    let fm = FileManager.default
    var isDir: ObjCBool = false
    guard fm.fileExists(atPath: dir.path, isDirectory: &isDir) else { return 0 }
    if !isDir.boolValue {
        if macIsProtectedCacheEntry(dir) { return 0 }
        let rv = try? dir.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard rv?.isSymbolicLink != true, rv?.isRegularFile == true else { return 0 }
        return Int64(rv?.fileSize ?? 0)
    }
    guard let rootRv = try? dir.resourceValues(forKeys: [.isSymbolicLinkKey]), rootRv.isSymbolicLink != true else {
        return 0
    }
    var total: Int64 = 0
    guard let en = fm.enumerator(
        at: dir,
        includingPropertiesForKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey],
        options: []
    ) else { return 0 }
    for case let child as URL in en {
        guard let rv = try? child.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]) else { continue }
        if rv.isSymbolicLink == true {
            en.skipDescendants()
            continue
        }
        if macIsProtectedCacheEntry(child) { continue }
        if rv.isRegularFile == true {
            total += Int64(rv.fileSize ?? 0)
        }
    }
    return total
}

private func macCacheTargets(stateDir: URL) -> (subDirs: [URL], extraRoots: [URL]) {
    let subDirs = ["cache", "updates", "resume"].map { stateDir.appendingPathComponent($0, isDirectory: true) }
    let homeStatePath = FileManager.default.homeDirectoryForCurrentUser
        .appendingPathComponent(".glidedrop")
        .standardizedFileURL.path
    let envStateDir = ProcessInfo.processInfo.environment["GLIDEDROP_STATE_DIR"] ?? ""
    let includeSystem = envStateDir.isEmpty && stateDir.standardizedFileURL.path == homeStatePath
    guard includeSystem else {
        return (subDirs, [])
    }

    let fm = FileManager.default
    var extras: [URL] = []
    let libCaches = fm.homeDirectoryForCurrentUser.appendingPathComponent("Library/Caches", isDirectory: true)
    if let items = try? fm.contentsOfDirectory(at: libCaches, includingPropertiesForKeys: [.isSymbolicLinkKey], options: []) {
        for item in items {
            if item.lastPathComponent.hasPrefix("io.github.jakharamit44.glidedrop") && !macIsProtectedCacheEntry(item) {
                extras.append(item)
            }
        }
    }
    let tmpDir = URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true)
    if let items = try? fm.contentsOfDirectory(at: tmpDir, includingPropertiesForKeys: [.isSymbolicLinkKey], options: []) {
        for item in items {
            let name = item.lastPathComponent
            if (name.hasPrefix("glidedrop_") || name == "glidedrop-qr.png" || (name.hasPrefix("glidedrop-qr-") && name.hasSuffix(".png"))) && !macIsProtectedCacheEntry(item) {
                extras.append(item)
            }
        }
    }
    if let dlDir = fm.urls(for: .downloadsDirectory, in: .userDomainMask).first,
       let dlItems = try? fm.contentsOfDirectory(at: dlDir, includingPropertiesForKeys: [.isSymbolicLinkKey, .contentModificationDateKey], options: []) {
        let staleCutoff = Date().addingTimeInterval(-3600)
        for item in dlItems {
            let name = item.lastPathComponent
            if name.hasPrefix(".glidedrop-qr-") && name.hasSuffix(".part") && !macIsProtectedCacheEntry(item) {
                let mtime = (try? item.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast
                if mtime < staleCutoff {
                    extras.append(item)
                }
            }
        }
    }
    return (subDirs, extras)
}

func macCalculateCacheBytes(stateDir: URL = STATE_DIR) -> Int64 {
    let targets = macCacheTargets(stateDir: stateDir)
    var total: Int64 = 0
    for dir in targets.subDirs {
        total += macDirectoryRegularBytes(dir)
    }
    for extra in targets.extraRoots {
        total += macDirectoryRegularBytes(extra)
    }
    return total
}

func macClearTemporaryCache(stateDir: URL = STATE_DIR) -> Int64 {
    let fm = FileManager.default
    let targets = macCacheTargets(stateDir: stateDir)
    var freed: Int64 = 0

    for dir in targets.subDirs {
        var isDir: ObjCBool = false
        guard fm.fileExists(atPath: dir.path, isDirectory: &isDir), isDir.boolValue else { continue }
        guard let rootRv = try? dir.resourceValues(forKeys: [.isSymbolicLinkKey]), rootRv.isSymbolicLink != true else { continue }
        if let children = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.isSymbolicLinkKey], options: []) {
            for child in children {
                if macIsProtectedCacheEntry(child) { continue }
                let bytes = macDirectoryRegularBytes(child)
                if (try? fm.removeItem(at: child)) != nil {
                    freed += bytes
                }
            }
        }
    }

    for extra in targets.extraRoots {
        if macIsProtectedCacheEntry(extra) { continue }
        let bytes = macDirectoryRegularBytes(extra)
        if (try? fm.removeItem(at: extra)) != nil {
            freed += bytes
        }
    }
    return freed
}

// MARK: - GitHub Release Fetch & SHA-256-Verified Download

private final class MacTrustedRedirectSessionDelegate: NSObject, URLSessionDataDelegate, URLSessionTaskDelegate {
    var untrustedRedirectError: Error?
    var onResponse: ((HTTPURLResponse) -> Bool)?
    var onData: ((Data) -> Void)?
    var onComplete: ((Error?) -> Void)?

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        guard let nextUrl = request.url, macIsTrustedGithubUrl(nextUrl) else {
            untrustedRedirectError = NSError(
                domain: "MacAppUpdate",
                code: -10,
                userInfo: [NSLocalizedDescriptionKey: "Blocked untrusted update redirect URL."]
            )
            completionHandler(nil)
            return
        }
        var cleanReq = request
        if response.url?.host?.lowercased() != nextUrl.host?.lowercased() {
            cleanReq.setValue(nil, forHTTPHeaderField: "Authorization")
            cleanReq.setValue(nil, forHTTPHeaderField: "Cookie")
        }
        completionHandler(cleanReq)
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        guard let http = response as? HTTPURLResponse else {
            completionHandler(.cancel)
            return
        }
        if let onResponse = onResponse, !onResponse(http) {
            completionHandler(.cancel)
            return
        }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        onData?(data)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        onComplete?(untrustedRedirectError ?? error)
    }
}

final class MacUpdateDownloader {
    private static let verifiedHashLock = NSLock()
    private static var verifiedHashes: [String: String] = [:]

    static func recordVerifiedHash(_ sha256Hex: String, for fileUrl: URL) {
        verifiedHashLock.lock()
        verifiedHashes[fileUrl.standardizedFileURL.path] = sha256Hex.lowercased()
        verifiedHashLock.unlock()
    }

    static func recordedVerifiedHash(for fileUrl: URL) -> String? {
        verifiedHashLock.lock()
        defer { verifiedHashLock.unlock() }
        return verifiedHashes[fileUrl.standardizedFileURL.path]
    }

    private static func runVerificationTool(_ path: String, args: [String]) -> (status: Int32, output: String) {
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: path)
        proc.arguments = args
        let outPipe = Pipe()
        let errPipe = Pipe()
        proc.standardOutput = outPipe
        proc.standardError = errPipe
        do {
            try proc.run()
        } catch {
            return (-1, error.localizedDescription)
        }
        let outData = outPipe.fileHandleForReading.readDataToEndOfFile()
        let errData = errPipe.fileHandleForReading.readDataToEndOfFile()
        proc.waitUntilExit()
        let combined = (String(data: outData, encoding: .utf8) ?? "") + "\n" + (String(data: errData, encoding: .utf8) ?? "")
        return (proc.terminationStatus, combined)
    }

    static func isRunningAppDeveloperIdSigned(bundleUrl: URL = Bundle.main.bundleURL) -> Bool {
        guard bundleUrl.pathExtension.lowercased() == "app" else { return false }
        let res = runVerificationTool("/usr/bin/codesign", args: ["-dv", "--verbose=4", bundleUrl.path])
        return res.status == 0 && res.output.contains("Authority=Developer ID Application:")
    }

    static func ensureSafeUpdatesDir(stateDir: URL) -> Result<URL, Error> {
        let fm = FileManager.default
        let updatesDir = stateDir.appendingPathComponent("updates", isDirectory: true)
        var preStat = stat()
        if lstat(updatesDir.path, &preStat) == 0 {
            guard (preStat.st_mode & S_IFMT) == S_IFDIR,
                  preStat.st_uid == getuid() else {
                return .failure(NSError(domain: "MacAppUpdate", code: -16, userInfo: [NSLocalizedDescriptionKey: "Refusing unsafe or symlinked updates directory."]))
            }
            _ = chmod(updatesDir.path, 0o700)
            return .success(updatesDir)
        }
        do {
            try fm.createDirectory(at: updatesDir, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        } catch {
            return .failure(error)
        }
        var postStat = stat()
        guard lstat(updatesDir.path, &postStat) == 0,
              (postStat.st_mode & S_IFMT) == S_IFDIR,
              postStat.st_uid == getuid() else {
            return .failure(NSError(domain: "MacAppUpdate", code: -16, userInfo: [NSLocalizedDescriptionKey: "Updates directory failed ownership or symlink check."]))
        }
        _ = chmod(updatesDir.path, 0o700)
        return .success(updatesDir)
    }

    static func verifyStagedInstallerBeforeOpen(
        _ fileUrl: URL,
        expectedSha256: String? = nil,
        requireDeveloperId: Bool? = nil
    ) -> Result<URL, Error> {
        let targetHash = (expectedSha256 ?? recordedVerifiedHash(for: fileUrl))?.lowercased()
        guard let expected = targetHash, expected.count == 64 else {
            return .failure(NSError(domain: "MacAppUpdate", code: -9, userInfo: [NSLocalizedDescriptionKey: "Missing verified SHA-256 digest for staged update installer."]))
        }
        let fd = Darwin.open(fileUrl.path, O_RDONLY | O_NOFOLLOW)
        guard fd >= 0 else {
            return .failure(NSError(domain: "MacAppUpdate", code: -10, userInfo: [NSLocalizedDescriptionKey: "Refusing to open missing or symlinked update installer."]))
        }
        defer { Darwin.close(fd) }
        var st = stat()
        guard fstat(fd, &st) == 0,
              (st.st_mode & S_IFMT) == S_IFREG,
              st.st_uid == getuid(),
              (st.st_mode & 0o077) == 0,
              st.st_size > 0 else {
            return .failure(NSError(domain: "MacAppUpdate", code: -11, userInfo: [NSLocalizedDescriptionKey: "Staged update installer failed ownership or permission validation."]))
        }
        var hasher = SHA256()
        let bufSize = 65_536
        var buf = [UInt8](repeating: 0, count: bufSize)
        while true {
            let n = buf.withUnsafeMutableBytes { Darwin.read(fd, $0.baseAddress, bufSize) }
            if n < 0 {
                if errno == EINTR { continue }
                return .failure(NSError(domain: "MacAppUpdate", code: -12, userInfo: [NSLocalizedDescriptionKey: "Could not re-verify staged update installer."]))
            }
            if n == 0 { break }
            hasher.update(data: buf[0..<n])
        }
        guard macVerifySha256Digest(hasher.finalize(), expectedHex: expected) else {
            return .failure(NSError(domain: "MacAppUpdate", code: -13, userInfo: [NSLocalizedDescriptionKey: "Staged update installer SHA-256 changed before launch. Aborted."]))
        }
        let mustBeDevId = requireDeveloperId ?? isRunningAppDeveloperIdSigned()
        let ext = fileUrl.pathExtension.lowercased()
        if ext == "pkg" {
            let res = runVerificationTool("/usr/sbin/pkgutil", args: ["--check-signature", fileUrl.path])
            if mustBeDevId {
                guard res.status == 0, res.output.contains("Developer ID Installer:") else {
                    return .failure(NSError(domain: "MacAppUpdate", code: -14, userInfo: [NSLocalizedDescriptionKey: "Update PKG must be signed with Developer ID Installer certificate."]))
                }
                let staple = runVerificationTool("/usr/bin/xcrun", args: ["stapler", "validate", fileUrl.path])
                guard staple.status == 0 else {
                    return .failure(NSError(domain: "MacAppUpdate", code: -17, userInfo: [NSLocalizedDescriptionKey: "Update PKG notarization ticket validation failed."]))
                }
            } else if res.status != 0 && !res.output.lowercased().contains("no signature") {
                return .failure(NSError(domain: "MacAppUpdate", code: -14, userInfo: [NSLocalizedDescriptionKey: "Installer PKG signature verification failed."]))
            }
        } else if ext == "dmg" {
            let res = runVerificationTool("/usr/bin/codesign", args: ["--verify", "--strict", fileUrl.path])
            if mustBeDevId {
                guard res.status == 0 else {
                    return .failure(NSError(domain: "MacAppUpdate", code: -15, userInfo: [NSLocalizedDescriptionKey: "Update DMG signature verification failed."]))
                }
                let dv = runVerificationTool("/usr/bin/codesign", args: ["-dv", "--verbose=4", fileUrl.path])
                guard dv.status == 0, dv.output.contains("Authority=Developer ID Application:") else {
                    return .failure(NSError(domain: "MacAppUpdate", code: -15, userInfo: [NSLocalizedDescriptionKey: "Update DMG must be signed with Developer ID Application certificate."]))
                }
                let staple = runVerificationTool("/usr/bin/xcrun", args: ["stapler", "validate", fileUrl.path])
                guard staple.status == 0 else {
                    return .failure(NSError(domain: "MacAppUpdate", code: -17, userInfo: [NSLocalizedDescriptionKey: "Update DMG notarization ticket validation failed."]))
                }
            } else if res.status != 0 && !res.output.lowercased().contains("code object is not signed at all") {
                return .failure(NSError(domain: "MacAppUpdate", code: -15, userInfo: [NSLocalizedDescriptionKey: "Installer DMG signature verification failed."]))
            }
        }
        return .success(fileUrl)
    }

    private let stateLock = NSLock()
    private var activeTask: URLSessionDataTask?
    private var activeSession: URLSession?
    private var activeDownloadId: UUID?
    private var cancelled = false

    private func isCurrent(_ id: UUID) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return activeDownloadId == id && !cancelled
    }

    func cancel() {
        stateLock.lock()
        cancelled = true
        activeDownloadId = nil
        let task = activeTask
        let session = activeSession
        activeTask = nil
        activeSession = nil
        stateLock.unlock()
        task?.cancel()
        session?.invalidateAndCancel()
    }

    static func fetchLatestRelease(
        currentVersion: String,
        apiUrlString: String = MAC_LATEST_RELEASE_API_URL,
        completion: @escaping (Result<MacUpdateInfo, Error>) -> Void
    ) {
        guard let url = URL(string: apiUrlString), macIsTrustedGithubUrl(url) else {
            completion(.failure(NSError(domain: "MacAppUpdate", code: -1, userInfo: [NSLocalizedDescriptionKey: "Invalid update endpoint URL."])))
            return
        }

        let delegate = MacTrustedRedirectSessionDelegate()
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 30
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)

        var buffer = Data()
        var statusCode = 0
        delegate.onResponse = { http in
            statusCode = http.statusCode
            return (200...299).contains(http.statusCode)
        }
        delegate.onData = { chunk in
            if buffer.count + chunk.count <= 2_000_000 {
                buffer.append(chunk)
            }
        }
        delegate.onComplete = { err in
            session.finishTasksAndInvalidate()
            if let err = err {
                completion(.failure(err))
                return
            }
            guard (200...299).contains(statusCode) else {
                completion(.failure(NSError(domain: "MacAppUpdate", code: statusCode, userInfo: [NSLocalizedDescriptionKey: "GitHub API returned HTTP \(statusCode)."])))
                return
            }
            guard let json = (try? JSONSerialization.jsonObject(with: buffer)) as? [String: Any] else {
                completion(.failure(NSError(domain: "MacAppUpdate", code: -2, userInfo: [NSLocalizedDescriptionKey: "Invalid GitHub release metadata."])))
                return
            }
            if (json["draft"] as? Bool) == true || (json["prerelease"] as? Bool) == true {
                completion(.success(MacUpdateInfo(
                    currentVersion: currentVersion,
                    latestVersion: currentVersion,
                    isUpdateAvailable: false,
                    releaseNotes: "",
                    assetName: "",
                    assetUrl: nil,
                    assetSizeBytes: 0,
                    checksumsUrl: nil
                )))
                return
            }

            let rawTag = (json["tag_name"] as? String) ?? ""
            let latestVersion = rawTag.hasPrefix("v") || rawTag.hasPrefix("V") ? String(rawTag.dropFirst()) : rawTag
            guard !latestVersion.isEmpty else {
                completion(.failure(NSError(domain: "MacAppUpdate", code: -3, userInfo: [NSLocalizedDescriptionKey: "Release tag missing."])))
                return
            }
            let notes = (json["body"] as? String) ?? ""

            let assets = (json["assets"] as? [[String: Any]]) ?? []
            var pkgCandidate: (name: String, url: URL, size: Int64)?
            var dmgCandidate: (name: String, url: URL, size: Int64)?
            var checksumsUrl: URL?

            for asset in assets {
                guard let name = asset["name"] as? String,
                      let urlStr = asset["browser_download_url"] as? String,
                      let assetUrl = URL(string: urlStr),
                      macIsTrustedGithubUrl(assetUrl) else {
                    continue
                }
                let size = (asset["size"] as? NSNumber)?.int64Value ?? 0
                let lower = name.lowercased()
                if lower == "sha256sums.txt" {
                    checksumsUrl = assetUrl
                } else if lower.hasSuffix(".pkg") {
                    if pkgCandidate == nil || name.hasPrefix("GlideDrop-v") {
                        pkgCandidate = (name, assetUrl, size)
                    }
                } else if lower.hasSuffix(".dmg") && dmgCandidate == nil {
                    dmgCandidate = (name, assetUrl, size)
                }
            }

            let chosen = pkgCandidate ?? dmgCandidate
            let isNewer = macCompareSemver(currentVersion, latestVersion) < 0 && chosen != nil
            completion(.success(MacUpdateInfo(
                currentVersion: currentVersion,
                latestVersion: latestVersion,
                isUpdateAvailable: isNewer,
                releaseNotes: notes,
                assetName: chosen?.name ?? "",
                assetUrl: chosen?.url,
                assetSizeBytes: chosen?.size ?? 0,
                checksumsUrl: checksumsUrl
            )))
        }

        var req = URLRequest(url: url)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        req.setValue("GlideDrop-macOS/\(currentVersion)", forHTTPHeaderField: "User-Agent")
        let task = session.dataTask(with: req)
        task.resume()
    }

    func downloadAndVerify(
        info: MacUpdateInfo,
        stateDir: URL = STATE_DIR,
        onProgress: @escaping (Double, Int64, Int64) -> Void,
        onVerifying: @escaping () -> Void,
        completion: @escaping (Result<URL, Error>) -> Void
    ) {
        let downloadId = UUID()
        stateLock.lock()
        let priorTask = activeTask
        let priorSession = activeSession
        activeTask = nil
        activeSession = nil
        cancelled = false
        activeDownloadId = downloadId
        stateLock.unlock()
        priorTask?.cancel()
        priorSession?.invalidateAndCancel()

        guard let assetUrl = info.assetUrl, macIsTrustedGithubUrl(assetUrl),
              let checksumsUrl = info.checksumsUrl, macIsTrustedGithubUrl(checksumsUrl) else {
            completion(.failure(NSError(domain: "MacAppUpdate", code: -4, userInfo: [NSLocalizedDescriptionKey: "Missing trusted installer or SHA256SUMS.txt asset."])))
            return
        }

        let safeName = (info.assetName as NSString).lastPathComponent
            .replacingOccurrences(of: "/", with: "")
            .replacingOccurrences(of: "\\", with: "")
        guard !safeName.isEmpty, safeName != ".", safeName != "..",
              (safeName.lowercased().hasSuffix(".pkg") || safeName.lowercased().hasSuffix(".dmg")) else {
            completion(.failure(NSError(domain: "MacAppUpdate", code: -5, userInfo: [NSLocalizedDescriptionKey: "Invalid installer filename."])))
            return
        }

        fetchText(url: checksumsUrl, currentVersion: info.currentVersion, downloadId: downloadId) { [weak self] sumResult in
            guard let self = self else { return }
            guard self.isCurrent(downloadId) else {
                completion(.failure(NSError(domain: "MacAppUpdate", code: NSURLErrorCancelled, userInfo: [NSLocalizedDescriptionKey: "Download cancelled."])))
                return
            }
            switch sumResult {
            case .failure(let err):
                completion(.failure(err))
            case .success(let sumText):
                let sums = macParseSha256Sums(sumText)
                guard let expectedHash = sums[safeName] else {
                    completion(.failure(NSError(domain: "MacAppUpdate", code: -6, userInfo: [NSLocalizedDescriptionKey: "SHA256SUMS.txt missing checksum for \(safeName)."])))
                    return
                }
                self.streamVerifiedAsset(
                    downloadId: downloadId,
                    assetUrl: assetUrl,
                    safeName: safeName,
                    expectedHash: expectedHash,
                    expectedBytes: info.assetSizeBytes,
                    currentVersion: info.currentVersion,
                    stateDir: stateDir,
                    onProgress: onProgress,
                    onVerifying: onVerifying,
                    completion: completion
                )
            }
        }
    }

    private func fetchText(url: URL, currentVersion: String, downloadId: UUID, completion: @escaping (Result<String, Error>) -> Void) {
        let delegate = MacTrustedRedirectSessionDelegate()
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 30
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)

        var buffer = Data()
        var statusCode = 0
        delegate.onResponse = { http in
            statusCode = http.statusCode
            return (200...299).contains(http.statusCode)
        }
        delegate.onData = { chunk in
            if buffer.count + chunk.count <= 512_000 {
                buffer.append(chunk)
            }
        }
        delegate.onComplete = { [weak self] err in
            session.finishTasksAndInvalidate()
            guard let self = self else { return }
            self.stateLock.lock()
            if self.activeDownloadId == downloadId {
                self.activeTask = nil
                self.activeSession = nil
            }
            let current = self.activeDownloadId == downloadId && !self.cancelled
            self.stateLock.unlock()
            guard current else {
                completion(.failure(NSError(domain: "MacAppUpdate", code: NSURLErrorCancelled, userInfo: [NSLocalizedDescriptionKey: "Download cancelled."])))
                return
            }
            if let err = err {
                completion(.failure(err))
                return
            }
            guard (200...299).contains(statusCode), let text = String(data: buffer, encoding: .utf8) else {
                completion(.failure(NSError(domain: "MacAppUpdate", code: statusCode, userInfo: [NSLocalizedDescriptionKey: "Could not download SHA256SUMS.txt (HTTP \(statusCode))."])))
                return
            }
            completion(.success(text))
        }
        var req = URLRequest(url: url)
        req.setValue("GlideDrop-macOS/\(currentVersion)", forHTTPHeaderField: "User-Agent")
        let task = session.dataTask(with: req)
        stateLock.lock()
        guard activeDownloadId == downloadId && !cancelled else {
            stateLock.unlock()
            session.invalidateAndCancel()
            completion(.failure(NSError(domain: "MacAppUpdate", code: NSURLErrorCancelled, userInfo: [NSLocalizedDescriptionKey: "Download cancelled."])))
            return
        }
        activeSession = session
        activeTask = task
        stateLock.unlock()
        task.resume()
    }

    private func streamVerifiedAsset(
        downloadId: UUID,
        assetUrl: URL,
        safeName: String,
        expectedHash: String,
        expectedBytes: Int64,
        currentVersion: String,
        stateDir: URL,
        onProgress: @escaping (Double, Int64, Int64) -> Void,
        onVerifying: @escaping () -> Void,
        completion: @escaping (Result<URL, Error>) -> Void
    ) {
        let fm = FileManager.default
        let updatesDir: URL
        switch Self.ensureSafeUpdatesDir(stateDir: stateDir) {
        case .success(let dir):
            updatesDir = dir
        case .failure(let err):
            completion(.failure(err))
            return
        }
        let finalUrl = updatesDir.appendingPathComponent(safeName)
        let partUrl = updatesDir.appendingPathComponent("\(safeName).\(downloadId.uuidString).part")
        try? fm.removeItem(at: partUrl)
        guard fm.createFile(atPath: partUrl.path, contents: nil, attributes: [.posixPermissions: 0o600]),
              let fh = try? FileHandle(forWritingTo: partUrl) else {
            completion(.failure(NSError(domain: "MacAppUpdate", code: -7, userInfo: [NSLocalizedDescriptionKey: "Failed to prepare update download file."])))
            return
        }

        let delegate = MacTrustedRedirectSessionDelegate()
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 600
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)

        var hasher = SHA256()
        var downloaded: Int64 = 0
        var totalExpected = expectedBytes
        var statusCode = 0
        var writeError: Error?

        delegate.onResponse = { http in
            statusCode = http.statusCode
            if http.expectedContentLength > 0 {
                totalExpected = http.expectedContentLength
            }
            return (200...299).contains(http.statusCode)
        }
        delegate.onData = { [weak self] chunk in
            guard let self = self, self.isCurrent(downloadId), writeError == nil else { return }
            do {
                try fh.write(contentsOf: chunk)
                hasher.update(data: chunk)
                downloaded += Int64(chunk.count)
                let denom = max(totalExpected, downloaded, 1)
                let prog = min(1.0, Double(downloaded) / Double(denom))
                onProgress(prog, downloaded, totalExpected)
            } catch {
                writeError = error
            }
        }
        delegate.onComplete = { [weak self] err in
            try? fh.close()
            session.finishTasksAndInvalidate()
            var stillCurrent = false
            if let self = self {
                self.stateLock.lock()
                stillCurrent = self.activeDownloadId == downloadId && !self.cancelled
                if self.activeDownloadId == downloadId {
                    self.activeTask = nil
                    self.activeSession = nil
                }
                self.stateLock.unlock()
            }

            func fail(_ error: Error) {
                try? fm.removeItem(at: partUrl)
                completion(.failure(error))
            }

            if !stillCurrent {
                fail(NSError(domain: "MacAppUpdate", code: NSURLErrorCancelled, userInfo: [NSLocalizedDescriptionKey: "Update download cancelled."]))
                return
            }
            if let writeErr = writeError ?? err {
                fail(writeErr)
                return
            }
            guard (200...299).contains(statusCode), downloaded > 0 else {
                fail(NSError(domain: "MacAppUpdate", code: statusCode, userInfo: [NSLocalizedDescriptionKey: "Installer download failed (HTTP \(statusCode))."]))
                return
            }

            onVerifying()
            let digest = hasher.finalize()
            guard macVerifySha256Digest(digest, expectedHex: expectedHash) else {
                fail(NSError(domain: "MacAppUpdate", code: -8, userInfo: [NSLocalizedDescriptionKey: "SHA-256 checksum mismatch for \(safeName). Download deleted."]))
                return
            }

            if let self = self, !self.isCurrent(downloadId) {
                fail(NSError(domain: "MacAppUpdate", code: NSURLErrorCancelled, userInfo: [NSLocalizedDescriptionKey: "Update download cancelled."]))
                return
            }

            do {
                if fm.fileExists(atPath: finalUrl.path) {
                    try fm.removeItem(at: finalUrl)
                }
                try fm.moveItem(at: partUrl, to: finalUrl)
                _ = chmod(finalUrl.path, 0o600)
                Self.recordVerifiedHash(expectedHash, for: finalUrl)
                completion(.success(finalUrl))
            } catch {
                fail(error)
            }
        }

        var req = URLRequest(url: assetUrl)
        req.setValue("GlideDrop-macOS/\(currentVersion)", forHTTPHeaderField: "User-Agent")
        let task = session.dataTask(with: req)
        stateLock.lock()
        guard activeDownloadId == downloadId && !cancelled else {
            stateLock.unlock()
            try? fh.close()
            try? fm.removeItem(at: partUrl)
            session.invalidateAndCancel()
            completion(.failure(NSError(domain: "MacAppUpdate", code: NSURLErrorCancelled, userInfo: [NSLocalizedDescriptionKey: "Update download cancelled."])))
            return
        }
        activeSession = session
        activeTask = task
        stateLock.unlock()
        task.resume()
    }
}

// MARK: - Update Available Modal

struct MacAppUpdateModal: View {
    let p: MacThemePalette
    let info: MacUpdateInfo
    let state: MacUpdateState
    let onDownloadAndInstall: () -> Void
    let onCancelDownload: () -> Void
    let onOpenInstaller: (URL) -> Void
    let onLater: () -> Void

    private var isBusy: Bool {
        switch state {
        case .downloading, .verifying:
            return true
        default:
            return false
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(p.indigo)
                        .frame(width: 42, height: 42)
                    Image(systemName: "arrow.down.circle.fill")
                        .font(.system(size: 19, weight: .bold))
                        .foregroundColor(.white)
                        .accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Update Available")
                        .font(.system(size: 16, weight: .bold))
                        .foregroundColor(p.textPrimary)
                    Text("GlideDrop v\(info.latestVersion) (current: v\(info.currentVersion))")
                        .font(.system(size: 12, weight: .semibold).monospacedDigit())
                        .foregroundColor(p.indigoText)
                }
                Spacer()
            }

            if !info.releaseNotes.isEmpty {
                ScrollView {
                    Text(info.releaseNotes)
                        .font(.system(size: 12))
                        .foregroundColor(p.textPrimary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .textSelection(.enabled)
                }
                .frame(maxHeight: 160)
                .padding(10)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(p.bgSubtle)
                        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(p.border, lineWidth: 0.75))
                )
            }

            switch state {
            case .downloading(let progress, let done, let total):
                VStack(alignment: .leading, spacing: 6) {
                    ProgressView(value: progress)
                        .tint(p.indigo)
                        .accessibilityLabel("Installer download progress")
                        .accessibilityValue("\(Int(progress * 100)) percent")
                    let totalLabel = total > 0 ? formatByteSize(total) : formatByteSize(info.assetSizeBytes)
                    Text("Downloading \(info.assetName)… \(formatByteSize(done)) / \(totalLabel)")
                        .font(.system(size: 11.5).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
            case .verifying:
                HStack(alignment: .top, spacing: 8) {
                    ProgressView()
                        .controlSize(.small)
                        .accessibilityLabel("Verifying installer checksum")
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Verifying SHA-256 checksum…")
                            .font(.system(size: 12, weight: .medium))
                            .foregroundColor(p.indigoText)
                        Text("Checksum verification cannot be cancelled while GlideDrop checks the installer.")
                            .font(.system(size: 11))
                            .foregroundColor(p.textSecondary)
                    }
                }
            case .readyToInstall(let fileUrl, _):
                Text("SHA-256 verified: \(fileUrl.lastPathComponent)")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundColor(p.emeraldText)
            case .failed(let message):
                Text(message)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundColor(p.dangerText)
            default:
                if info.assetSizeBytes > 0 {
                    Text("\(info.assetName) · \(formatByteSize(info.assetSizeBytes)) · SHA-256 verified")
                        .font(.system(size: 11.5).monospacedDigit())
                        .foregroundColor(p.textSecondary)
                }
            }

            HStack(spacing: 10) {
                Button(action: {
                    guard !isBusy else { return }
                    onLater()
                }) {
                    Text("Later")
                        .font(.system(size: 13.5, weight: .semibold))
                        .foregroundColor(isBusy ? p.textSecondary : p.textPrimary)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                        .background(
                            Capsule()
                                .fill(p.bgSubtle.opacity(p.isDark ? 0.75 : 0.85))
                                .overlay(Capsule().stroke(p.border.opacity(0.75), lineWidth: 0.75))
                        )
                }
                .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                .disabled(isBusy)
                .opacity(isBusy ? 0.5 : 1.0)

                switch state {
                case .downloading:
                    Button(action: onCancelDownload) {
                        Label("Cancel Download", systemImage: "xmark.circle")
                            .font(.system(size: 13.5, weight: .semibold))
                            .foregroundColor(p.dangerText)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(Capsule().fill(p.dangerSubtle))
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .accessibilityLabel("Cancel update download")
                case .verifying:
                    Button(action: {}) {
                        Text("Verifying…")
                            .font(.system(size: 13.5, weight: .semibold))
                            .foregroundColor(p.indigoText)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(
                                Capsule()
                                    .fill(p.indigoSubtle)
                                    .overlay(Capsule().stroke(p.indigo.opacity(0.30), lineWidth: 0.75))
                            )
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .disabled(true)
                    .accessibilityLabel("Verifying installer checksum")
                    .accessibilityValue("Checksum verification cannot be cancelled")
                case .readyToInstall(let fileUrl, _):
                    Button(action: { onOpenInstaller(fileUrl) }) {
                        Text("Install Now")
                            .font(.system(size: 13.5, weight: .semibold))
                            .foregroundColor(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(Capsule().fill(p.emeraldAction))
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                default:
                    Button(action: onDownloadAndInstall) {
                        Text("Download & Install")
                            .font(.system(size: 13.5, weight: .semibold))
                            .foregroundColor(.white)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .background(Capsule().fill(p.indigo))
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                    .disabled(info.assetUrl == nil)
                }
            }
        }
        .padding(18)
        .frame(maxWidth: 440)
        .macLiquidGlassRounded(cornerRadius: 24, palette: p)
        .onExitCommand {
            guard !isBusy else { return }
            onLater()
        }
    }
}
