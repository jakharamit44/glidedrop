import AppKit
import Foundation
import Quartz
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Data Models (matches crates/glidedrop-core/src/explorer.rs serde camelCase)

struct MacFsEnvelope<T: Decodable>: Decodable {
    let ok: Bool
    let data: T?
    let code: String?
    let error: String?
}

struct MacFsRoot: Identifiable, Decodable, Equatable {
    let id: String
    let label: String
    let path: String
    let kind: String
    let totalBytes: Int64?
    let freeBytes: Int64?
    let permissionRequired: Bool
    let available: Bool

    var sfSymbol: String {
        switch kind.lowercased() {
        case "home": return "house.fill"
        case "desktop": return "menubar.dock.rectangle"
        case "documents": return "doc.fill"
        case "downloads": return "arrow.down.circle.fill"
        case "pictures", "photos": return "photo.fill"
        case "videos", "movies": return "film.fill"
        case "music", "audio": return "music.note"
        case "volume", "external", "drive": return "externaldrive.fill"
        case "root", "system": return "internaldrive.fill"
        default: return "folder.fill"
        }
    }
}

struct MacFsEntry: Identifiable, Decodable, Equatable, Hashable {
    let name: String
    let path: String
    let isDir: Bool
    let isSymlink: Bool
    let isHidden: Bool
    let sizeBytes: Int64
    let modifiedMs: Int64?
    let extensionName: String
    let category: String
    let readonly: Bool

    var id: String { path }

    enum CodingKeys: String, CodingKey {
        case name, path, isDir, isSymlink, isHidden, sizeBytes, modifiedMs
        case extensionName = "extension"
        case category, readonly
    }

    var sfSymbol: String {
        if isDir {
            return isSymlink ? "folder.badge.gearshape" : "folder.fill"
        }
        switch category {
        case "images": return "photo.fill"
        case "videos": return "film.fill"
        case "documents": return "doc.text.fill"
        case "audio": return "waveform"
        case "archives": return "doc.zipper"
        default:
            let ext = extensionName.lowercased()
            if ["swift", "rs", "kt", "java", "py", "js", "ts", "tsx", "json", "toml", "yaml", "yml", "xml", "html", "css", "sh", "c", "h", "cpp"].contains(ext) {
                return "chevron.left.forwardslash.chevron.right"
            }
            if ["app", "dmg", "pkg"].contains(ext) {
                return "shippingbox.fill"
            }
            return "doc.fill"
        }
    }

    func iconColor(palette p: MacThemePalette) -> Color {
        if isDir { return p.indigoText }
        switch category {
        case "images": return p.catBlue
        case "videos": return p.catPink
        case "documents": return p.catGreen
        case "audio": return p.catAmber
        case "archives": return p.catIndigo
        default: return p.textSecondary
        }
    }
}

struct MacFsListRequest: Encodable {
    let path: String
    let showHidden: Bool
    let category: String
    let sortBy: String
    let sortOrder: String
    let dirsFirst: Bool
    let offset: Int
    let limit: Int
}

struct MacFsListResponse: Decodable {
    let path: String
    let parentPath: String?
    let entries: [MacFsEntry]
    let totalCount: Int
    let offset: Int
    let limit: Int
    let truncated: Bool
    let skippedUnreadable: Int
}

struct MacFsSearchRequest: Encodable {
    let roots: [String]
    let query: String
    let showHidden: Bool
    let category: String
    let maxResults: Int
    let maxDepth: Int
    let followSymlinks: Bool
}

struct MacFsSearchHit: Identifiable, Decodable, Equatable {
    let entry: MacFsEntry
    let score: Int
    let matchIndices: [UInt16]

    var id: String { entry.path }
}

struct MacFsSearchBatchEvent: Decodable {
    let event: String
    let hits: [MacFsSearchHit]?
    let scanned: Int64?
}

struct MacFsSearchSummary: Decodable {
    let hits: [MacFsSearchHit]
    let totalHits: Int
    let scanned: Int64
    let skippedUnreadable: Int
    let elapsedMs: Int64
    let truncated: Bool
    let cancelled: Bool
}

struct MacFsDetails: Decodable {
    let entry: MacFsEntry
    let canonicalPath: String?
    let symlinkTarget: String?
    let createdMs: Int64?
    let accessedMs: Int64?
    let itemCount: Int64?
    let permissionsMode: UInt32?
    let mimeHint: String
}

struct MacFsDirSizeProgressEvent: Decodable {
    let event: String
    let bytes: Int64?
    let files: Int64?
    let dirs: Int64?
}

struct MacFsDirSizeResult: Decodable {
    let path: String
    let totalBytes: Int64
    let fileCount: Int64
    let dirCount: Int64
    let skippedUnreadable: Int
    let elapsedMs: Int64
    let cancelled: Bool
}

struct MacFsDeleteResult: Decodable {
    let path: String
    let trashed: Bool
    let trashPath: String?
}

enum MacFsCategory: String, CaseIterable, Identifiable {
    case all, images, videos, documents, audio, archives, folders
    var id: String { rawValue }

    var label: String {
        switch self {
        case .all: return "All"
        case .images: return "Images"
        case .videos: return "Videos"
        case .documents: return "Docs"
        case .audio: return "Audio"
        case .archives: return "Archives"
        case .folders: return "Folders"
        }
    }

    var sfSymbol: String {
        switch self {
        case .all: return "square.grid.2x2"
        case .images: return "photo"
        case .videos: return "film"
        case .documents: return "doc.text"
        case .audio: return "music.note"
        case .archives: return "doc.zipper"
        case .folders: return "folder"
        }
    }
}

enum MacFsSortField: String, CaseIterable, Identifiable {
    case name, size, modified, type
    var id: String { rawValue }

    var label: String {
        switch self {
        case .name: return "Name"
        case .size: return "Size"
        case .modified: return "Modified"
        case .type: return "Type"
        }
    }
}

enum MacFsViewMode: String {
    case list, grid
}

enum MacFsResult<T> {
    case success(T)
    case failure(code: String, message: String)
}

// MARK: - Unified File System Client (RustCoreFfi + graceful FileManager fallback)

enum MacFsClient {
    static func decodeEnvelope<T: Decodable>(_ raw: String?, as type: T.Type) -> MacFsResult<T>? {
        guard let raw = raw, let data = raw.data(using: .utf8),
              let env = try? JSONDecoder().decode(MacFsEnvelope<T>.self, from: data) else {
            return nil
        }
        if env.ok, let payload = env.data {
            return .success(payload)
        }
        return .failure(code: env.code ?? "io_error", message: env.error ?? "File operation failed")
    }

    static func getRoots() -> MacFsResult<[MacFsRoot]> {
        if RustCoreFfi.shared.isLoaded,
           let res = decodeEnvelope(RustCoreFfi.shared.fsRoots(), as: [MacFsRoot].self) {
            if case .success(let roots) = res {
                return .success(roots)
            }
        }
        return .success(fallbackRoots())
    }

    static func listDir(_ req: MacFsListRequest) -> MacFsResult<MacFsListResponse> {
        if RustCoreFfi.shared.isLoaded,
           let reqData = try? JSONEncoder().encode(req),
           let reqJson = String(data: reqData, encoding: .utf8),
           let res = decodeEnvelope(RustCoreFfi.shared.fsListDir(requestJson: reqJson), as: MacFsListResponse.self) {
            return res
        }
        return fallbackListDir(req)
    }

    static func search(
        _ req: MacFsSearchRequest,
        cancelHandle: Int64,
        isCancelled: @escaping () -> Bool,
        onBatch: @escaping ([MacFsSearchHit], Int64) -> Void
    ) -> MacFsResult<MacFsSearchSummary> {
        if RustCoreFfi.shared.isLoaded,
           let reqData = try? JSONEncoder().encode(req),
           let reqJson = String(data: reqData, encoding: .utf8) {
            let raw = RustCoreFfi.shared.fsSearch(requestJson: reqJson, cancelHandle: cancelHandle) { jsonLine in
                guard let data = jsonLine.data(using: .utf8),
                      let evt = try? JSONDecoder().decode(MacFsSearchBatchEvent.self, from: data),
                      evt.event == "batch" else { return }
                onBatch(evt.hits ?? [], evt.scanned ?? 0)
            }
            if let res = decodeEnvelope(raw, as: MacFsSearchSummary.self) {
                return res
            }
        }
        return fallbackSearch(req, isCancelled: isCancelled, onBatch: onBatch)
    }

    static func fileDetails(path: String) -> MacFsResult<MacFsDetails> {
        if RustCoreFfi.shared.isLoaded,
           let res = decodeEnvelope(RustCoreFfi.shared.fsDetails(path: path), as: MacFsDetails.self) {
            return res
        }
        return fallbackDetails(path: path)
    }

    static func folderSize(
        path: String,
        cancelHandle: Int64,
        isCancelled: @escaping () -> Bool,
        onProgress: @escaping (Int64, Int64, Int64) -> Void
    ) -> MacFsResult<MacFsDirSizeResult> {
        if RustCoreFfi.shared.isLoaded {
            let raw = RustCoreFfi.shared.fsFolderSize(path: path, cancelHandle: cancelHandle) { jsonLine in
                guard let data = jsonLine.data(using: .utf8),
                      let evt = try? JSONDecoder().decode(MacFsDirSizeProgressEvent.self, from: data),
                      evt.event == "progress" else { return }
                onProgress(evt.bytes ?? 0, evt.files ?? 0, evt.dirs ?? 0)
            }
            if let res = decodeEnvelope(raw, as: MacFsDirSizeResult.self) {
                return res
            }
        }
        return fallbackFolderSize(path: path, isCancelled: isCancelled, onProgress: onProgress)
    }

    static func mkdir(path: String) -> MacFsResult<MacFsEntry> {
        if RustCoreFfi.shared.isLoaded,
           let res = decodeEnvelope(RustCoreFfi.shared.fsMkdir(path: path), as: MacFsEntry.self) {
            return res
        }
        let fm = FileManager.default
        if fm.fileExists(atPath: path) {
            return .failure(code: "already_exists", message: "An item with that name already exists")
        }
        do {
            try fm.createDirectory(atPath: path, withIntermediateDirectories: false)
            if let entry = fallbackEntry(at: URL(fileURLWithPath: path)) {
                return .success(entry)
            }
            return .failure(code: "io_error", message: "Created folder but could not read metadata")
        } catch {
            return .failure(code: "io_error", message: error.localizedDescription)
        }
    }

    static func rename(from: String, to: String, overwrite: Bool = false) -> MacFsResult<MacFsEntry> {
        if RustCoreFfi.shared.isLoaded,
           let res = decodeEnvelope(RustCoreFfi.shared.fsRename(fromPath: from, toPath: to, overwrite: overwrite), as: MacFsEntry.self) {
            return res
        }
        let fm = FileManager.default
        if fm.fileExists(atPath: to) && !overwrite {
            return .failure(code: "already_exists", message: "An item with that name already exists")
        }
        do {
            if fm.fileExists(atPath: to) && overwrite {
                _ = try fm.replaceItemAt(URL(fileURLWithPath: to), withItemAt: URL(fileURLWithPath: from))
            } else {
                try fm.moveItem(atPath: from, toPath: to)
            }
            if let entry = fallbackEntry(at: URL(fileURLWithPath: to)) {
                return .success(entry)
            }
            return .failure(code: "io_error", message: "Renamed item but could not read metadata")
        } catch {
            return .failure(code: "io_error", message: error.localizedDescription)
        }
    }

    static func isProtectedRoot(_ rawPath: String) -> Bool {
        let trimmed = rawPath.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return true }
        let url = URL(fileURLWithPath: trimmed)
        func norm(_ p: String) -> String {
            var s = URL(fileURLWithPath: p).standardizedFileURL.path
            while s.count > 1 && s.hasSuffix("/") { s.removeLast() }
            return s
        }
        let home = norm(FileManager.default.homeDirectoryForCurrentUser.path)
        let homeResolved = norm(URL(fileURLWithPath: home).resolvingSymlinksInPath().path)
        let rawProtected = [
            "/", "/Users", "/Volumes", "/Applications", "/System",
            "/Library", "/private", "/etc", "/usr", "/bin", "/sbin", "/var",
            home, homeResolved,
        ]
        var protected: Set<String> = []
        for entry in rawProtected {
            let n = norm(entry)
            protected.insert(n)
            protected.insert(norm(URL(fileURLWithPath: n).resolvingSymlinksInPath().path))
        }
        let rawSensitivePrefixes = [
            "\(home)/.ssh", "\(home)/.glidedrop", "\(home)/.gnupg", "\(home)/Library/Keychains",
            "\(homeResolved)/.ssh", "\(homeResolved)/.glidedrop", "\(homeResolved)/.gnupg", "\(homeResolved)/Library/Keychains",
        ]
        var sensitivePrefixes: Set<String> = []
        for entry in rawSensitivePrefixes {
            let n = norm(entry)
            sensitivePrefixes.insert(n)
            sensitivePrefixes.insert(norm(URL(fileURLWithPath: n).resolvingSymlinksInPath().path))
        }
        let standardized = norm(url.path)
        let resolved = norm(url.resolvingSymlinksInPath().path)
        if protected.contains(standardized) || protected.contains(resolved) { return true }
        for prefix in sensitivePrefixes {
            let slashPrefix = prefix.hasSuffix("/") ? prefix : "\(prefix)/"
            if standardized == prefix || standardized.hasPrefix(slashPrefix) ||
                resolved == prefix || resolved.hasPrefix(slashPrefix) {
                return true
            }
        }
        return false
    }

    static func delete(path: String, useTrash: Bool = true) -> MacFsResult<MacFsDeleteResult> {
        if RustCoreFfi.shared.isLoaded,
           let res = decodeEnvelope(RustCoreFfi.shared.fsDelete(path: path, useTrash: useTrash), as: MacFsDeleteResult.self) {
            return res
        }
        let url = URL(fileURLWithPath: path)
        if isProtectedRoot(path) {
            return .failure(code: "protected_root", message: "Cannot delete a protected folder")
        }
        do {
            if useTrash {
                var trashedUrl: NSURL?
                try FileManager.default.trashItem(at: url, resultingItemURL: &trashedUrl)
                return .success(MacFsDeleteResult(path: path, trashed: true, trashPath: trashedUrl?.path))
            } else {
                try FileManager.default.removeItem(at: url)
                return .success(MacFsDeleteResult(path: path, trashed: false, trashPath: nil))
            }
        } catch {
            return .failure(code: "io_error", message: error.localizedDescription)
        }
    }

    // MARK: - Pure FileManager Fallback

    private static let imageExts: Set<String> = ["jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "tiff", "svg", "raw", "dng", "cr2", "nef"]
    private static let videoExts: Set<String> = ["mp4", "mov", "mkv", "avi", "webm", "m4v", "wmv", "flv", "3gp", "ts"]
    private static let docExts: Set<String> = ["pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "rtf", "csv", "json", "xml", "html", "pages", "numbers", "key", "epub"]
    private static let audioExts: Set<String> = ["mp3", "m4a", "wav", "flac", "aac", "ogg", "opus", "aiff", "wma"]
    private static let archiveExts: Set<String> = ["zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "dmg", "iso", "dvzip"]

    static func classifyExtension(_ ext: String, isDir: Bool) -> String {
        if isDir { return "folders" }
        let lower = ext.lowercased()
        if imageExts.contains(lower) { return "images" }
        if videoExts.contains(lower) { return "videos" }
        if docExts.contains(lower) { return "documents" }
        if audioExts.contains(lower) { return "audio" }
        if archiveExts.contains(lower) { return "archives" }
        return "other"
    }

    static func fallbackRoots() -> [MacFsRoot] {
        let fm = FileManager.default
        let home = fm.homeDirectoryForCurrentUser
        let items: [(String, String, String, String)] = [
            ("home", "Home", home.path, "home"),
            ("downloads", "Downloads", home.appendingPathComponent("Downloads").path, "downloads"),
            ("desktop", "Desktop", home.appendingPathComponent("Desktop").path, "desktop"),
            ("documents", "Documents", home.appendingPathComponent("Documents").path, "documents"),
            ("pictures", "Pictures", home.appendingPathComponent("Pictures").path, "pictures"),
            ("movies", "Movies", home.appendingPathComponent("Movies").path, "videos"),
            ("music", "Music", home.appendingPathComponent("Music").path, "music")
        ]
        var roots: [MacFsRoot] = items.map { (id, label, path, kind) in
            let avail = fm.fileExists(atPath: path)
            let attrs = try? fm.attributesOfFileSystem(forPath: avail ? path : home.path)
            let total = (attrs?[.systemSize] as? NSNumber)?.int64Value
            let free = (attrs?[.systemFreeSize] as? NSNumber)?.int64Value
            return MacFsRoot(
                id: id,
                label: label,
                path: path,
                kind: kind,
                totalBytes: total,
                freeBytes: free,
                permissionRequired: false,
                available: avail
            )
        }
        let volumesUrl = URL(fileURLWithPath: "/Volumes")
        if let vols = try? fm.contentsOfDirectory(at: volumesUrl, includingPropertiesForKeys: [.isVolumeKey], options: [.skipsHiddenFiles]) {
            for vol in vols.sorted(by: { $0.lastPathComponent.localizedCaseInsensitiveCompare($1.lastPathComponent) == .orderedAscending }) {
                let path = vol.path
                let attrs = try? fm.attributesOfFileSystem(forPath: path)
                roots.append(MacFsRoot(
                    id: "vol-\(vol.lastPathComponent)",
                    label: vol.lastPathComponent,
                    path: path,
                    kind: "volume",
                    totalBytes: (attrs?[.systemSize] as? NSNumber)?.int64Value,
                    freeBytes: (attrs?[.systemFreeSize] as? NSNumber)?.int64Value,
                    permissionRequired: false,
                    available: true
                ))
            }
        }
        return roots
    }

    static func fallbackEntry(at url: URL) -> MacFsEntry? {
        let fm = FileManager.default
        let path = url.path
        let attrs = try? fm.attributesOfItem(atPath: path)
        guard let attrs = attrs else { return nil }
        let fileType = attrs[.type] as? FileAttributeType
        let isSymlink = (fileType == .typeSymbolicLink)
        var isDirObj: ObjCBool = false
        let isDir = fm.fileExists(atPath: path, isDirectory: &isDirObj) ? isDirObj.boolValue : (fileType == .typeDirectory)
        let name = url.lastPathComponent.isEmpty ? path : url.lastPathComponent
        let isHidden = name.hasPrefix(".")
        let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
        let modMs = (attrs[.modificationDate] as? Date).map { Int64($0.timeIntervalSince1970 * 1000.0) }
        let ext = isDir ? "" : url.pathExtension.lowercased()
        let readonly = !fm.isWritableFile(atPath: path)
        return MacFsEntry(
            name: name,
            path: path,
            isDir: isDir,
            isSymlink: isSymlink,
            isHidden: isHidden,
            sizeBytes: isDir ? 0 : size,
            modifiedMs: modMs,
            extensionName: ext,
            category: classifyExtension(ext, isDir: isDir),
            readonly: readonly
        )
    }

    private static func matchesCategory(_ entry: MacFsEntry, category: String) -> Bool {
        if category == "all" || category.isEmpty { return true }
        if category == "folders" { return entry.isDir }
        return !entry.isDir && entry.category == category
    }

    static func fallbackListDir(_ req: MacFsListRequest) -> MacFsResult<MacFsListResponse> {
        let fm = FileManager.default
        let dirUrl = URL(fileURLWithPath: req.path).standardizedFileURL
        var isDir: ObjCBool = false
        guard fm.fileExists(atPath: dirUrl.path, isDirectory: &isDir) else {
            return .failure(code: "not_found", message: "Folder not found")
        }
        guard isDir.boolValue else {
            return .failure(code: "not_a_dir", message: "Path is not a folder")
        }
        let childUrls: [URL]
        do {
            let opts: FileManager.DirectoryEnumerationOptions = req.showHidden ? [] : [.skipsHiddenFiles]
            childUrls = try fm.contentsOfDirectory(at: dirUrl, includingPropertiesForKeys: nil, options: opts)
        } catch {
            return .failure(code: "permission_denied", message: error.localizedDescription)
        }
        var entries: [MacFsEntry] = []
        var skipped = 0
        for child in childUrls {
            guard let e = fallbackEntry(at: child) else {
                skipped += 1
                continue
            }
            if !req.showHidden && e.isHidden { continue }
            if !matchesCategory(e, category: req.category) { continue }
            entries.append(e)
        }
        let asc = (req.sortOrder != "desc")
        entries.sort { a, b in
            if req.dirsFirst && a.isDir != b.isDir {
                return a.isDir && !b.isDir
            }
            let cmp: ComparisonResult
            switch req.sortBy {
            case "size":
                cmp = a.sizeBytes == b.sizeBytes ? .orderedSame : (a.sizeBytes < b.sizeBytes ? .orderedAscending : .orderedDescending)
            case "modified":
                let am = a.modifiedMs ?? 0
                let bm = b.modifiedMs ?? 0
                cmp = am == bm ? .orderedSame : (am < bm ? .orderedAscending : .orderedDescending)
            case "type":
                cmp = a.extensionName.localizedCaseInsensitiveCompare(b.extensionName)
            default:
                cmp = a.name.localizedStandardCompare(b.name)
            }
            if cmp == .orderedSame {
                return a.name.localizedStandardCompare(b.name) == .orderedAscending
            }
            return asc ? (cmp == .orderedAscending) : (cmp == .orderedDescending)
        }
        let total = entries.count
        let clampedOffset = max(0, min(total, req.offset))
        let clampedLimit = max(1, min(2000, req.limit))
        let end = min(total, clampedOffset + clampedLimit)
        let slice = Array(entries[clampedOffset..<end])
        let parent = dirUrl.path == "/" ? nil : dirUrl.deletingLastPathComponent().path
        return .success(MacFsListResponse(
            path: dirUrl.path,
            parentPath: parent,
            entries: slice,
            totalCount: total,
            offset: clampedOffset,
            limit: clampedLimit,
            truncated: end < total,
            skippedUnreadable: skipped
        ))
    }

    private static func scoreMatch(name: String, query: String) -> (Int, [UInt16])? {
        if query.isEmpty { return (1, []) }
        let caseSensitive = query.contains(where: { $0.isUppercase })
        let nameChars = Array(name)
        let queryChars = Array(query)
        let hay = caseSensitive ? name : name.lowercased()
        let needle = caseSensitive ? query : query.lowercased()
        if hay == needle {
            return (1000, (0..<min(nameChars.count, Int(UInt16.max))).map { UInt16($0) })
        }
        if let range = hay.range(of: needle) {
            let start = hay.distance(from: hay.startIndex, to: range.lowerBound)
            let len = queryChars.count
            let indices = (start..<min(start + len, nameChars.count)).map { UInt16($0) }
            let score = start == 0 ? max(750, 899 - (nameChars.count - len)) : max(500, 749 - start - (nameChars.count - len))
            return (score, indices)
        }
        let hayChars = Array(hay)
        let needleChars = Array(needle)
        var qi = 0
        var indices: [UInt16] = []
        for hi in 0..<hayChars.count {
            if qi < needleChars.count && hayChars[hi] == needleChars[qi] {
                if hi <= Int(UInt16.max) { indices.append(UInt16(hi)) }
                qi += 1
            }
        }
        if qi == needleChars.count {
            let span = (indices.last.map(Int.init) ?? 0) - (indices.first.map(Int.init) ?? 0)
            return (max(1, 499 - span), indices)
        }
        return nil
    }

    static func fallbackSearch(
        _ req: MacFsSearchRequest,
        isCancelled: @escaping () -> Bool,
        onBatch: @escaping ([MacFsSearchHit], Int64) -> Void
    ) -> MacFsResult<MacFsSearchSummary> {
        let start = Date()
        let fm = FileManager.default
        let query = req.query.trimmingCharacters(in: .whitespacesAndNewlines)
        var queue: [(URL, Int)] = req.roots.map { (URL(fileURLWithPath: $0), 0) }
        var queueIdx = 0
        var hits: [MacFsSearchHit] = []
        var pending: [MacFsSearchHit] = []
        var scanned: Int64 = 0
        var skipped = 0
        var cancelled = false
        var lastEmit = Date()

        while queueIdx < queue.count {
            if isCancelled() {
                cancelled = true
                break
            }
            if hits.count >= req.maxResults { break }
            let (dir, depth) = queue[queueIdx]
            queueIdx += 1
            let opts: FileManager.DirectoryEnumerationOptions = req.showHidden ? [] : [.skipsHiddenFiles]
            guard let children = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil, options: opts) else {
                skipped += 1
                continue
            }
            for child in children {
                if isCancelled() {
                    cancelled = true
                    break
                }
                scanned += 1
                guard let entry = fallbackEntry(at: child) else {
                    skipped += 1
                    continue
                }
                if !req.showHidden && entry.isHidden { continue }
                if entry.isDir && depth < req.maxDepth && (!entry.isSymlink || req.followSymlinks) {
                    queue.append((child, depth + 1))
                }
                if !matchesCategory(entry, category: req.category) { continue }
                if let (score, indices) = scoreMatch(name: entry.name, query: query) {
                    let hit = MacFsSearchHit(entry: entry, score: score, matchIndices: indices)
                    hits.append(hit)
                    pending.append(hit)
                    if pending.count >= 32 || Date().timeIntervalSince(lastEmit) >= 0.04 {
                        onBatch(pending, scanned)
                        pending.removeAll(keepingCapacity: true)
                        lastEmit = Date()
                    }
                    if hits.count >= req.maxResults { break }
                }
            }
        }
        if !pending.isEmpty {
            onBatch(pending, scanned)
        }
        hits.sort { a, b in
            if a.score != b.score { return a.score > b.score }
            return a.entry.name.localizedStandardCompare(b.entry.name) == .orderedAscending
        }
        let elapsed = Int64(Date().timeIntervalSince(start) * 1000.0)
        return .success(MacFsSearchSummary(
            hits: hits,
            totalHits: hits.count,
            scanned: scanned,
            skippedUnreadable: skipped,
            elapsedMs: elapsed,
            truncated: hits.count >= req.maxResults,
            cancelled: cancelled
        ))
    }

    static func fallbackDetails(path: String) -> MacFsResult<MacFsDetails> {
        let url = URL(fileURLWithPath: path)
        guard let entry = fallbackEntry(at: url) else {
            return .failure(code: "not_found", message: "Item not found")
        }
        let fm = FileManager.default
        let attrs = try? fm.attributesOfItem(atPath: path)
        let canonical = url.resolvingSymlinksInPath().path
        let symlinkTarget = entry.isSymlink ? (try? fm.destinationOfSymbolicLink(atPath: path)) : nil
        let createdMs = (attrs?[.creationDate] as? Date).map { Int64($0.timeIntervalSince1970 * 1000.0) }
        let perms = (attrs?[.posixPermissions] as? NSNumber)?.uint32Value
        let itemCount: Int64? = entry.isDir ? ((try? fm.contentsOfDirectory(atPath: path).count).map(Int64.init)) : nil
        let mime: String = {
            if entry.isDir { return "inode/directory" }
            if let ut = UTType(filenameExtension: entry.extensionName), let m = ut.preferredMIMEType { return m }
            return "application/octet-stream"
        }()
        return .success(MacFsDetails(
            entry: entry,
            canonicalPath: canonical,
            symlinkTarget: symlinkTarget,
            createdMs: createdMs,
            accessedMs: nil,
            itemCount: itemCount,
            permissionsMode: perms,
            mimeHint: mime
        ))
    }

    static func fallbackFolderSize(
        path: String,
        isCancelled: @escaping () -> Bool,
        onProgress: @escaping (Int64, Int64, Int64) -> Void
    ) -> MacFsResult<MacFsDirSizeResult> {
        let start = Date()
        let fm = FileManager.default
        var bytes: Int64 = 0
        var files: Int64 = 0
        var dirs: Int64 = 0
        var skipped = 0
        var cancelled = false
        var lastEmit = Date()
        let root = URL(fileURLWithPath: path)
        if let enumerator = fm.enumerator(at: root, includingPropertiesForKeys: [.isDirectoryKey, .isRegularFileKey, .fileSizeKey], options: []) {
            for case let url as URL in enumerator {
                if isCancelled() {
                    cancelled = true
                    break
                }
                guard let rv = try? url.resourceValues(forKeys: [.isDirectoryKey, .isRegularFileKey, .fileSizeKey]) else {
                    skipped += 1
                    continue
                }
                if rv.isDirectory == true {
                    dirs += 1
                } else if rv.isRegularFile == true {
                    files += 1
                    bytes += Int64(rv.fileSize ?? 0)
                }
                if Date().timeIntervalSince(lastEmit) >= 0.064 {
                    onProgress(bytes, files, dirs)
                    lastEmit = Date()
                }
            }
        }
        onProgress(bytes, files, dirs)
        let elapsed = Int64(Date().timeIntervalSince(start) * 1000.0)
        return .success(MacFsDirSizeResult(
            path: path,
            totalBytes: bytes,
            fileCount: files,
            dirCount: dirs,
            skippedUnreadable: skipped,
            elapsedMs: elapsed,
            cancelled: cancelled
        ))
    }
}

// MARK: - Native Quick Look Controller

final class MacQuickLookController: NSObject, QLPreviewPanelDataSource, QLPreviewPanelDelegate {
    static let shared = MacQuickLookController()
    private var previewUrls: [URL] = []

    func preview(paths: [String]) {
        let urls = paths.compactMap { p -> URL? in
            FileManager.default.fileExists(atPath: p) ? URL(fileURLWithPath: p) : nil
        }
        guard !urls.isEmpty else { return }
        previewUrls = urls
        guard let panel = QLPreviewPanel.shared() else { return }
        panel.dataSource = self
        panel.delegate = self
        if panel.isVisible {
            panel.reloadData()
        } else {
            panel.makeKeyAndOrderFront(nil)
        }
    }

    func numberOfPreviewItems(in panel: QLPreviewPanel!) -> Int {
        previewUrls.count
    }

    func previewPanel(_ panel: QLPreviewPanel!, previewItemAt index: Int) -> QLPreviewItem! {
        guard index >= 0 && index < previewUrls.count else { return nil }
        return previewUrls[index] as NSURL
    }
}

// MARK: - Explorer ViewModel

final class MacFileExplorerViewModel: ObservableObject {
    @Published var roots: [MacFsRoot] = []
    @Published var currentPath: String = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent("Downloads").path
    @Published var parentPath: String? = nil
    @Published var entries: [MacFsEntry] = []
    @Published var totalCount: Int = 0
    @Published var truncated: Bool = false
    @Published var isLoading: Bool = false
    @Published var errorMessage: String? = nil
    @Published var statusNotice: String? = nil

    @Published var showHidden: Bool = false
    @Published var selectedCategory: MacFsCategory = .all
    @Published var sortBy: MacFsSortField = .name
    @Published var sortAscending: Bool = true
    @Published var viewMode: MacFsViewMode = .list

    // Navigation history
    @Published var backStack: [String] = []
    @Published var forwardStack: [String] = []

    // Selection
    @Published var selectedPaths: Set<String> = []
    @Published var lastSelectedPath: String? = nil

    // Search
    @Published var searchQuery: String = ""
    @Published var isSearching: Bool = false
    @Published var searchHits: [MacFsSearchHit] = [] {
        didSet {
            if searchHits.isEmpty {
                searchMatchIndexMap.removeAll(keepingCapacity: false)
            } else {
                var map = Dictionary<String, [UInt16]>(minimumCapacity: searchHits.count)
                for hit in searchHits where map[hit.entry.path] == nil {
                    map[hit.entry.path] = hit.matchIndices
                }
                searchMatchIndexMap = map
            }
        }
    }
    private var searchMatchIndexMap: [String: [UInt16]] = [:]
    @Published var searchScanned: Int64 = 0
    @Published var searchElapsedMs: Int64? = nil
    @Published var searchFocusTick: Int = 0
    private var searchWorkItem: DispatchWorkItem? = nil
    private var searchGeneration: Int = 0
    private var activeSearchCancelHandle: Int64 = 0
    private let cancelFlagLock = NSLock()
    private var activeSearchCancelled: Bool = false

    // Modals / Sheets
    @Published var showNewFolderSheet: Bool = false
    @Published var newFolderName: String = ""
    @Published var renameTarget: MacFsEntry? = nil
    @Published var renameDraft: String = ""
    @Published var showTrashConfirm: Bool = false
    @Published var detailsTarget: MacFsDetails? = nil
    @Published var detailsDirSize: MacFsDirSizeResult? = nil
    @Published var detailsProgressBytes: Int64 = 0
    @Published var detailsProgressFiles: Int64 = 0
    @Published var detailsCalculatingSize: Bool = false
    private var detailsSizeCancelHandle: Int64 = 0
    private var detailsSizeCancelled: Bool = false
    private var detailsGeneration: Int = 0

    // Drop target
    @Published var isDropTargeted: Bool = false

    private var hasLoadedOnce: Bool = false
    private var listGeneration: Int = 0
    private let workerQueue = DispatchQueue(label: "com.glidedrop.explorer", qos: .userInitiated)

    var isSearchActive: Bool {
        !searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var canGoBack: Bool { !backStack.isEmpty }
    var canGoForward: Bool { !forwardStack.isEmpty }
    var canGoUp: Bool { parentPath != nil && currentPath != "/" }

    var hasActiveModal: Bool {
        showNewFolderSheet || renameTarget != nil || showTrashConfirm || detailsTarget != nil
    }

    var visibleEntries: [MacFsEntry] {
        isSearchActive ? searchHits.map(\.entry) : entries
    }

    var selectedEntries: [MacFsEntry] {
        visibleEntries.filter { selectedPaths.contains($0.path) }
    }

    var breadcrumbs: [(label: String, path: String)] {
        let std = URL(fileURLWithPath: currentPath).standardizedFileURL.path
        if std == "/" { return [("/", "/")] }
        var crumbs: [(String, String)] = [("/", "/")]
        let parts = std.split(separator: "/").map(String.init)
        var acc = ""
        for part in parts {
            acc += "/" + part
            crumbs.append((part, acc))
        }
        return crumbs
    }

    func matchIndices(for path: String) -> [UInt16] {
        guard isSearchActive else { return [] }
        return searchMatchIndexMap[path] ?? []
    }

    func loadInitialIfNeeded() {
        if hasLoadedOnce { return }
        hasLoadedOnce = true
        refreshRoots()
        let fm = FileManager.default
        if !fm.fileExists(atPath: currentPath) {
            currentPath = fm.homeDirectoryForCurrentUser.path
        }
        loadDirectory(currentPath, recordHistory: false)
    }

    func refreshRoots() {
        workerQueue.async { [weak self] in
            let res = MacFsClient.getRoots()
            DispatchQueue.main.async {
                guard let self = self else { return }
                if case .success(let list) = res {
                    self.roots = list.filter { $0.available }
                }
            }
        }
    }

    func refreshCurrent() {
        refreshRoots()
        if isSearchActive {
            runSearch(immediate: true)
        } else {
            loadDirectory(currentPath, recordHistory: false)
        }
    }

    func navigate(to path: String, recordHistory: Bool = true) {
        let cleaned = URL(fileURLWithPath: path).standardizedFileURL.path
        if isSearchActive {
            cancelActiveSearch()
            searchQuery = ""
            searchHits = []
            searchElapsedMs = nil
        }
        if recordHistory && cleaned != currentPath {
            backStack.append(currentPath)
            if backStack.count > 64 { backStack.removeFirst() }
            forwardStack.removeAll()
        }
        selectedPaths.removeAll()
        lastSelectedPath = nil
        loadDirectory(cleaned, recordHistory: false)
    }

    func goBack() {
        guard let prev = backStack.popLast() else { return }
        forwardStack.append(currentPath)
        selectedPaths.removeAll()
        lastSelectedPath = nil
        loadDirectory(prev, recordHistory: false)
    }

    func goForward() {
        guard let next = forwardStack.popLast() else { return }
        backStack.append(currentPath)
        selectedPaths.removeAll()
        lastSelectedPath = nil
        loadDirectory(next, recordHistory: false)
    }

    func goUp() {
        guard let parent = parentPath, currentPath != "/" else { return }
        navigate(to: parent)
    }

    func loadDirectory(_ path: String, recordHistory: Bool = false) {
        if recordHistory && path != currentPath {
            backStack.append(currentPath)
            forwardStack.removeAll()
        }
        listGeneration += 1
        let gen = listGeneration
        isLoading = true
        errorMessage = nil
        let req = MacFsListRequest(
            path: path,
            showHidden: showHidden,
            category: selectedCategory.rawValue,
            sortBy: sortBy.rawValue,
            sortOrder: sortAscending ? "asc" : "desc",
            dirsFirst: true,
            offset: 0,
            limit: 1000
        )
        workerQueue.async { [weak self] in
            let res = MacFsClient.listDir(req)
            DispatchQueue.main.async {
                guard let self = self, gen == self.listGeneration else { return }
                self.isLoading = false
                switch res {
                case .success(let resp):
                    self.currentPath = resp.path
                    self.parentPath = resp.parentPath
                    self.entries = resp.entries
                    self.totalCount = resp.totalCount
                    self.truncated = resp.truncated
                    let validPaths = Set(resp.entries.map(\.path))
                    self.selectedPaths = self.selectedPaths.intersection(validPaths)
                case .failure(_, let msg):
                    self.errorMessage = msg
                    self.entries = []
                    self.totalCount = 0
                    self.truncated = false
                }
            }
        }
    }

    func setCategory(_ cat: MacFsCategory) {
        selectedCategory = cat
        refreshCurrent()
    }

    func toggleHidden() {
        showHidden.toggle()
        refreshCurrent()
    }

    func setSort(_ field: MacFsSortField) {
        if sortBy == field {
            sortAscending.toggle()
        } else {
            sortBy = field
            sortAscending = (field == .name || field == .type)
        }
        if !isSearchActive {
            loadDirectory(currentPath, recordHistory: false)
        } else {
            sortSearchHitsInPlace()
        }
    }

    private func sortSearchHitsInPlace() {
        let asc = sortAscending
        searchHits.sort { a, b in
            if a.score != b.score && sortBy == .name && asc {
                return a.score > b.score
            }
            let cmp: ComparisonResult
            switch sortBy {
            case .size:
                cmp = a.entry.sizeBytes == b.entry.sizeBytes ? .orderedSame : (a.entry.sizeBytes < b.entry.sizeBytes ? .orderedAscending : .orderedDescending)
            case .modified:
                let am = a.entry.modifiedMs ?? 0
                let bm = b.entry.modifiedMs ?? 0
                cmp = am == bm ? .orderedSame : (am < bm ? .orderedAscending : .orderedDescending)
            case .type:
                cmp = a.entry.extensionName.localizedCaseInsensitiveCompare(b.entry.extensionName)
            case .name:
                cmp = a.entry.name.localizedStandardCompare(b.entry.name)
            }
            return asc ? (cmp == .orderedAscending) : (cmp == .orderedDescending)
        }
    }

    // MARK: - Streaming Search

    func updateSearchQuery(_ q: String) {
        searchQuery = q
        searchWorkItem?.cancel()
        let trimmed = q.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            cancelActiveSearch()
            searchHits = []
            searchScanned = 0
            searchElapsedMs = nil
            isSearching = false
            return
        }
        let item = DispatchWorkItem { [weak self] in
            self?.runSearch(immediate: true)
        }
        searchWorkItem = item
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.12, execute: item)
    }

    func runSearch(immediate: Bool = false) {
        searchWorkItem?.cancel()
        cancelActiveSearch()
        let query = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else {
            searchHits = []
            isSearching = false
            return
        }
        searchGeneration += 1
        let gen = searchGeneration
        let cancelHandle = RustCoreFfi.shared.isLoaded ? RustCoreFfi.shared.cancelCreate() : 0
        cancelFlagLock.lock()
        activeSearchCancelHandle = cancelHandle
        activeSearchCancelled = false
        cancelFlagLock.unlock()

        isSearching = true
        errorMessage = nil
        searchHits = []
        searchScanned = 0
        searchElapsedMs = nil

        let req = MacFsSearchRequest(
            roots: [currentPath],
            query: query,
            showHidden: showHidden,
            category: selectedCategory.rawValue,
            maxResults: 400,
            maxDepth: 12,
            followSymlinks: false
        )
        let queue = DispatchQueue(label: "com.glidedrop.explorer.search.\(gen)", qos: .userInitiated)
        queue.async { [weak self] in
            let res = MacFsClient.search(
                req,
                cancelHandle: cancelHandle,
                isCancelled: {
                    guard let self = self else { return true }
                    self.cancelFlagLock.lock()
                    let c = self.activeSearchCancelled || (self.searchGeneration != gen)
                    self.cancelFlagLock.unlock()
                    return c
                },
                onBatch: { [weak self] batch, scanned in
                    DispatchQueue.main.async {
                        guard let self = self, self.searchGeneration == gen else { return }
                        self.searchScanned = scanned
                        var merged = self.searchHits
                        let existing = Set(merged.map(\.entry.path))
                        for hit in batch where !existing.contains(hit.entry.path) {
                            merged.append(hit)
                        }
                        merged.sort { a, b in
                            if a.score != b.score { return a.score > b.score }
                            return a.entry.name.localizedStandardCompare(b.entry.name) == .orderedAscending
                        }
                        self.searchHits = merged
                    }
                }
            )
            if cancelHandle > 0 {
                RustCoreFfi.shared.cancelDestroy(cancelHandle)
            }
            DispatchQueue.main.async {
                guard let self = self, self.searchGeneration == gen else { return }
                self.cancelFlagLock.lock()
                if self.activeSearchCancelHandle == cancelHandle {
                    self.activeSearchCancelHandle = 0
                }
                self.cancelFlagLock.unlock()
                self.isSearching = false
                switch res {
                case .success(let summary):
                    self.searchHits = summary.hits
                    self.searchScanned = summary.scanned
                    self.searchElapsedMs = summary.elapsedMs
                case .failure(let code, let msg):
                    if code != "cancelled" {
                        self.errorMessage = msg
                    }
                }
            }
        }
    }

    func cancelActiveSearch() {
        searchWorkItem?.cancel()
        searchGeneration += 1
        cancelFlagLock.lock()
        activeSearchCancelled = true
        let handle = activeSearchCancelHandle
        activeSearchCancelHandle = 0
        cancelFlagLock.unlock()
        if handle > 0 {
            RustCoreFfi.shared.cancelSet(handle)
        }
        isSearching = false
    }

    func focusSearch() {
        searchFocusTick += 1
    }

    // MARK: - Selection

    func handleClick(entry: MacFsEntry, modifiers: NSEvent.ModifierFlags) {
        if modifiers.contains(.shift), let anchor = lastSelectedPath {
            let list = visibleEntries.map(\.path)
            if let aIdx = list.firstIndex(of: anchor), let bIdx = list.firstIndex(of: entry.path) {
                let lo = min(aIdx, bIdx)
                let hi = max(aIdx, bIdx)
                if modifiers.contains(.command) {
                    selectedPaths.formUnion(list[lo...hi])
                } else {
                    selectedPaths = Set(list[lo...hi])
                }
                return
            }
        }
        if modifiers.contains(.command) {
            if selectedPaths.contains(entry.path) {
                selectedPaths.remove(entry.path)
            } else {
                selectedPaths.insert(entry.path)
                lastSelectedPath = entry.path
            }
        } else {
            selectedPaths = [entry.path]
            lastSelectedPath = entry.path
        }
    }

    func selectAll() {
        selectedPaths = Set(visibleEntries.map(\.path))
        if let first = visibleEntries.first { lastSelectedPath = first.path }
    }

    func clearSelection() {
        selectedPaths.removeAll()
        lastSelectedPath = nil
    }

    func moveSelection(delta: Int) {
        let list = visibleEntries
        guard !list.isEmpty else { return }
        guard let current = lastSelectedPath, let idx = list.firstIndex(where: { $0.path == current }) else {
            let target = delta >= 0 ? list.first! : list.last!
            selectedPaths = [target.path]
            lastSelectedPath = target.path
            return
        }
        let nextIdx = max(0, min(list.count - 1, idx + delta))
        let target = list[nextIdx]
        selectedPaths = [target.path]
        lastSelectedPath = target.path
    }

    // MARK: - Actions

    func openEntry(_ entry: MacFsEntry) {
        if entry.isDir {
            navigate(to: entry.path)
        } else {
            MacQuickLookController.shared.preview(paths: [entry.path])
        }
    }

    func openSelection() {
        let sel = selectedEntries
        guard let first = sel.first else { return }
        if sel.count == 1 && first.isDir {
            navigate(to: first.path)
        } else {
            MacQuickLookController.shared.preview(paths: sel.map(\.path))
        }
    }

    func quickLookSelection() {
        let paths = selectedEntries.map(\.path)
        if !paths.isEmpty {
            MacQuickLookController.shared.preview(paths: paths)
        }
    }

    func revealSelectionInFinder() {
        let urls = selectedEntries.map { URL(fileURLWithPath: $0.path) }
        if urls.isEmpty {
            NSWorkspace.shared.open(URL(fileURLWithPath: currentPath))
        } else {
            NSWorkspace.shared.activateFileViewerSelecting(urls)
        }
    }

    func promptNewFolder() {
        newFolderName = "Untitled Folder"
        showNewFolderSheet = true
    }

    static func isValidEntryName(_ raw: String) -> Bool {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
              trimmed != ".",
              trimmed != "..",
              !trimmed.contains("/"),
              !trimmed.contains(":"),
              !trimmed.contains("\0") else {
            return false
        }
        return true
    }

    func commitNewFolder() {
        let trimmed = newFolderName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.isValidEntryName(trimmed) else {
            showNotice("Invalid folder name")
            return
        }
        let target = URL(fileURLWithPath: currentPath).appendingPathComponent(trimmed).path
        showNewFolderSheet = false
        workerQueue.async { [weak self] in
            let res = MacFsClient.mkdir(path: target)
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch res {
                case .success(let entry):
                    self.showNotice("Created \"\(entry.name)\"")
                    self.refreshCurrent()
                case .failure(_, let msg):
                    self.errorMessage = msg
                }
            }
        }
    }

    func promptRename() {
        guard selectedEntries.count == 1, let entry = selectedEntries.first else { return }
        promptRename(entry)
    }

    func promptRename(_ entry: MacFsEntry) {
        renameTarget = entry
        renameDraft = entry.name
    }

    func commitRename() {
        guard let target = renameTarget else { return }
        let trimmed = renameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Self.isValidEntryName(trimmed) else {
            showNotice("Invalid name")
            return
        }
        if trimmed == target.name {
            renameTarget = nil
            return
        }
        let dest = URL(fileURLWithPath: target.path).deletingLastPathComponent().appendingPathComponent(trimmed).path
        renameTarget = nil
        workerQueue.async { [weak self] in
            let res = MacFsClient.rename(from: target.path, to: dest, overwrite: false)
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch res {
                case .success(let entry):
                    self.selectedPaths = [entry.path]
                    self.lastSelectedPath = entry.path
                    self.showNotice("Renamed to \"\(entry.name)\"")
                    self.refreshCurrent()
                case .failure(_, let msg):
                    self.errorMessage = msg
                }
            }
        }
    }

    func promptTrashSelection() {
        guard !selectedPaths.isEmpty else { return }
        showTrashConfirm = true
    }

    func commitTrashSelection() {
        let targets = selectedEntries.map(\.path)
        showTrashConfirm = false
        guard !targets.isEmpty else { return }
        workerQueue.async { [weak self] in
            var trashedCount = 0
            var lastErr: String? = nil
            for path in targets {
                switch MacFsClient.delete(path: path, useTrash: true) {
                case .success:
                    trashedCount += 1
                case .failure(_, let msg):
                    lastErr = msg
                }
            }
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.selectedPaths.removeAll()
                self.lastSelectedPath = nil
                if let err = lastErr {
                    self.errorMessage = err
                } else {
                    self.showNotice("Moved \(trashedCount) item(s) to Trash")
                }
                self.refreshCurrent()
            }
        }
    }

    func showDetails(for entry: MacFsEntry) {
        cancelDetailsSize()
        detailsGeneration += 1
        let gen = detailsGeneration
        detailsDirSize = nil
        detailsProgressBytes = 0
        detailsProgressFiles = 0
        detailsCalculatingSize = entry.isDir
        workerQueue.async { [weak self] in
            let res = MacFsClient.fileDetails(path: entry.path)
            DispatchQueue.main.async {
                guard let self = self, self.detailsGeneration == gen else { return }
                switch res {
                case .success(let details):
                    self.detailsTarget = details
                    if entry.isDir {
                        self.calculateFolderSize(path: entry.path, generation: gen)
                    }
                case .failure(_, let msg):
                    self.errorMessage = msg
                    self.detailsCalculatingSize = false
                }
            }
        }
    }

    private func calculateFolderSize(path: String, generation gen: Int) {
        let handle = RustCoreFfi.shared.isLoaded ? RustCoreFfi.shared.cancelCreate() : 0
        cancelFlagLock.lock()
        detailsSizeCancelHandle = handle
        detailsSizeCancelled = false
        cancelFlagLock.unlock()
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let res = MacFsClient.folderSize(
                path: path,
                cancelHandle: handle,
                isCancelled: {
                    guard let self = self else { return true }
                    self.cancelFlagLock.lock()
                    let c = self.detailsSizeCancelled || self.detailsGeneration != gen
                    self.cancelFlagLock.unlock()
                    return c
                },
                onProgress: { [weak self] bytes, files, _ in
                    DispatchQueue.main.async {
                        guard let self = self, self.detailsGeneration == gen else { return }
                        self.detailsProgressBytes = bytes
                        self.detailsProgressFiles = files
                    }
                }
            )
            if handle > 0 { RustCoreFfi.shared.cancelDestroy(handle) }
            DispatchQueue.main.async {
                guard let self = self, self.detailsGeneration == gen else { return }
                self.cancelFlagLock.lock()
                if self.detailsSizeCancelHandle == handle { self.detailsSizeCancelHandle = 0 }
                self.cancelFlagLock.unlock()
                self.detailsCalculatingSize = false
                if case .success(let sizeRes) = res {
                    self.detailsDirSize = sizeRes
                }
            }
        }
    }

    func dismissDetails() {
        cancelDetailsSize()
        detailsTarget = nil
        detailsDirSize = nil
    }

    private func cancelDetailsSize() {
        detailsGeneration += 1
        cancelFlagLock.lock()
        detailsSizeCancelled = true
        let handle = detailsSizeCancelHandle
        detailsSizeCancelHandle = 0
        cancelFlagLock.unlock()
        if handle > 0 { RustCoreFfi.shared.cancelSet(handle) }
        detailsCalculatingSize = false
    }

    func copyDroppedUrls(_ urls: [URL]) {
        let destDir = URL(fileURLWithPath: currentPath)
        workerQueue.async { [weak self] in
            let fm = FileManager.default
            var copied = 0
            for src in urls {
                guard src.isFileURL else { continue }
                let srcStd = src.standardizedFileURL
                var st = stat()
                guard lstat(srcStd.path, &st) == 0, (st.st_mode & S_IFMT) != S_IFLNK else {
                    continue
                }
                if srcStd.deletingLastPathComponent().path == destDir.standardizedFileURL.path {
                    continue
                }
                var target = destDir.appendingPathComponent(srcStd.lastPathComponent)
                let base = srcStd.deletingPathExtension().lastPathComponent
                let ext = srcStd.pathExtension
                var idx = 1
                while fm.fileExists(atPath: target.path) {
                    let candidate = ext.isEmpty ? "\(base) \(idx)" : "\(base) \(idx).\(ext)"
                    target = destDir.appendingPathComponent(candidate)
                    idx += 1
                }
                if (try? fm.copyItem(at: srcStd, to: target)) != nil {
                    copied += 1
                }
            }
            if copied > 0 {
                DispatchQueue.main.async {
                    guard let self = self else { return }
                    self.showNotice("Copied \(copied) item(s) here")
                    self.refreshCurrent()
                }
            }
        }
    }

    func dismissModalsOrSearch() -> Bool {
        if showNewFolderSheet { showNewFolderSheet = false; return true }
        if renameTarget != nil { renameTarget = nil; return true }
        if showTrashConfirm { showTrashConfirm = false; return true }
        if detailsTarget != nil { dismissDetails(); return true }
        if isSearchActive {
            updateSearchQuery("")
            return true
        }
        if !selectedPaths.isEmpty {
            clearSelection()
            return true
        }
        return false
    }

    func showNotice(_ text: String) {
        statusNotice = text
        let captured = text
        DispatchQueue.main.asyncAfter(deadline: .now() + 3.0) { [weak self] in
            if self?.statusNotice == captured {
                self?.statusNotice = nil
            }
        }
    }
}

// MARK: - Formatting Helpers

private let macFsDateFormatter: DateFormatter = {
    let df = DateFormatter()
    df.dateStyle = .medium
    df.timeStyle = .short
    return df
}()

private func formatFsDate(_ ms: Int64?) -> String {
    guard let ms = ms else { return "—" }
    return macFsDateFormatter.string(from: Date(timeIntervalSince1970: Double(ms) / 1000.0))
}

private func highlightedEntryName(
    _ name: String,
    matchIndices: [UInt16],
    baseColor: Color,
    highlightBg: Color,
    highlightFg: Color
) -> AttributedString {
    var attr = AttributedString(name)
    attr.foregroundColor = baseColor
    guard !matchIndices.isEmpty else { return attr }
    let matchSet = Set(matchIndices.map(Int.init))
    var charPos = 0
    var idx = attr.startIndex
    while idx < attr.endIndex {
        let next = attr.index(afterCharacter: idx)
        if matchSet.contains(charPos) {
            attr[idx..<next].foregroundColor = highlightFg
            attr[idx..<next].backgroundColor = highlightBg
            attr[idx..<next].font = .system(size: 12.5, weight: .bold)
        }
        charPos += 1
        idx = next
    }
    return attr
}

// MARK: - SwiftUI View

struct FileExplorerMacView: View {
    @ObservedObject var vm: MacGlideDropViewModel
    @ObservedObject var explorer: MacFileExplorerViewModel
    let isWide: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @FocusState private var searchFocused: Bool
    @FocusState private var focusedEntryPath: String?

    private var p: MacThemePalette { vm.palette }

    var body: some View {
        ZStack {
            VStack(spacing: 10) {
                toolbarCard

                if let err = explorer.errorMessage {
                    explorerBanner(text: err, isError: true) {
                        explorer.errorMessage = nil
                    }
                } else if let notice = explorer.statusNotice {
                    explorerBanner(text: notice, isError: false) {
                        explorer.statusNotice = nil
                    }
                }

                if isWide {
                    HStack(alignment: .top, spacing: 12) {
                        sidebarCard
                            .frame(width: 204)
                            .frame(maxHeight: .infinity)
                        mainPaneCard
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    VStack(spacing: 10) {
                        compactQuickStrip
                        mainPaneCard
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            if explorer.showNewFolderSheet {
                p.modalScrim
                    .ignoresSafeArea()
                    .accessibilityHidden(true)
                    .onTapGesture { explorer.showNewFolderSheet = false }
                newFolderModal
            }
            if let target = explorer.renameTarget {
                p.modalScrim
                    .ignoresSafeArea()
                    .accessibilityHidden(true)
                    .onTapGesture { explorer.renameTarget = nil }
                renameModal(target)
            }
            if let details = explorer.detailsTarget {
                p.modalScrim
                    .ignoresSafeArea()
                    .accessibilityHidden(true)
                    .onTapGesture { explorer.dismissDetails() }
                detailsModal(details)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onAppear {
            explorer.loadInitialIfNeeded()
        }
        .onReceive(explorer.$searchFocusTick.dropFirst()) { _ in
            searchFocused = true
        }
        .confirmationDialog(
            "Move \(explorer.selectedPaths.count) item(s) to Trash?",
            isPresented: $explorer.showTrashConfirm,
            titleVisibility: .visible
        ) {
            Button("Move to Trash", role: .destructive) {
                explorer.commitTrashSelection()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("You can restore trashed items from macOS Trash.")
        }
    }

    // MARK: - Toolbar (Nav + Breadcrumbs + Search + Controls)

    private var toolbarCard: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                HStack(spacing: 4) {
                    navIconButton("chevron.left", label: "Back", enabled: explorer.canGoBack) {
                        explorer.goBack()
                    }
                    navIconButton("chevron.right", label: "Forward", enabled: explorer.canGoForward) {
                        explorer.goForward()
                    }
                    navIconButton("chevron.up", label: "Parent folder", enabled: explorer.canGoUp) {
                        explorer.goUp()
                    }
                }

                // Breadcrumbs
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 2) {
                        ForEach(Array(explorer.breadcrumbs.enumerated()), id: \.offset) { idx, crumb in
                            if idx > 0 {
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 11, weight: .semibold))
                                    .foregroundColor(p.textMuted)
                            }
                            let isLast = (idx == explorer.breadcrumbs.count - 1)
                            Button(action: { explorer.navigate(to: crumb.path) }) {
                                Text(crumb.label)
                                    .font(.system(size: 12, weight: isLast ? .bold : .medium))
                                    .foregroundColor(isLast ? p.indigoText : p.textSecondary)
                                    .padding(.horizontal, 7)
                                    .padding(.vertical, 3)
                                    .background(
                                        RoundedRectangle(cornerRadius: 6, style: .continuous)
                                            .fill(isLast ? p.indigoSubtle : Color.clear)
                                            .overlay(
                                                RoundedRectangle(cornerRadius: 6, style: .continuous)
                                                    .stroke(isLast ? p.indigo.opacity(0.35) : Color.clear, lineWidth: 0.75)
                                            )
                                    )
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 4)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .frame(height: 28)
                .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(p.bgSubtle.opacity(p.isDark ? 0.60 : 0.72))
                        .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(p.border.opacity(0.55), lineWidth: 0.7))
                )

                navIconButton("folder.badge.plus", label: "New Folder", enabled: true) {
                    explorer.promptNewFolder()
                }
                navIconButton("arrow.clockwise", label: "Refresh", enabled: true) {
                    explorer.refreshCurrent()
                }
            }

            HStack(spacing: 8) {
                // Search box
                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(p.textSecondary)
                    TextField("Search in folder… (⌘F)", text: Binding(
                        get: { explorer.searchQuery },
                        set: { explorer.updateSearchQuery($0) }
                    ))
                    .textFieldStyle(.plain)
                    .font(.system(size: 12.5))
                    .foregroundColor(p.textPrimary)
                    .focused($searchFocused)
                    .accessibilityLabel("Search files in current folder")
                    if explorer.isSearching {
                        ProgressView()
                            .controlSize(.small)
                    }
                    if !explorer.searchQuery.isEmpty {
                        Button(action: { explorer.updateSearchQuery("") }) {
                            Image(systemName: "xmark.circle.fill")
                                .font(.system(size: 12))
                                .foregroundColor(p.textSecondary)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Clear search")
                    }
                }
                .padding(.horizontal, 10)
                .frame(height: 30)
                .background(
                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                        .fill(p.bgSubtle.opacity(p.isDark ? 0.72 : 0.85))
                        .overlay(
                            RoundedRectangle(cornerRadius: 9, style: .continuous)
                                .stroke(searchFocused ? p.indigo : p.border.opacity(0.65), lineWidth: searchFocused ? 1.2 : 0.75)
                        )
                )

                // Sort menu
                Menu {
                    ForEach(MacFsSortField.allCases) { field in
                        Button(action: { explorer.setSort(field) }) {
                            HStack {
                                Text(field.label)
                                if explorer.sortBy == field {
                                    Image(systemName: explorer.sortAscending ? "arrow.up" : "arrow.down")
                                }
                            }
                        }
                    }
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "arrow.up.arrow.down")
                            .font(.system(size: 11, weight: .semibold))
                        Text(explorer.sortBy.label)
                            .font(.system(size: 11.5, weight: .semibold))
                    }
                    .foregroundColor(p.textPrimary)
                    .padding(.horizontal, 9)
                    .frame(height: 30)
                    .background(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(p.bgSubtle.opacity(p.isDark ? 0.68 : 0.80))
                            .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(p.border.opacity(0.6), lineWidth: 0.7))
                    )
                }
                .menuStyle(.borderlessButton)
                .fixedSize()
                .accessibilityLabel("Sort files")

                // Hidden toggle
                Button(action: { explorer.toggleHidden() }) {
                    Image(systemName: explorer.showHidden ? "eye.fill" : "eye.slash")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundColor(explorer.showHidden ? p.indigoText : p.textSecondary)
                        .frame(width: 30, height: 30)
                        .background(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .fill(explorer.showHidden ? p.indigoSubtle : p.bgSubtle.opacity(p.isDark ? 0.68 : 0.80))
                                .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(explorer.showHidden ? p.indigo.opacity(0.45) : p.border.opacity(0.6), lineWidth: 0.7))
                        )
                }
                .buttonStyle(MacScaleButtonStyle(cornerRadius: 8))
                .help(explorer.showHidden ? "Hide dotfiles" : "Show hidden files")
                .accessibilityLabel(explorer.showHidden ? "Hide hidden files" : "Show hidden files")

                // List / Grid toggle
                HStack(spacing: 2) {
                    viewToggleBtn(icon: "list.bullet", mode: .list, label: "List view")
                    viewToggleBtn(icon: "square.grid.2x2", mode: .grid, label: "Grid view")
                }
                .padding(2)
                .background(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .fill(p.bgSubtle.opacity(p.isDark ? 0.68 : 0.80))
                        .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(p.border.opacity(0.6), lineWidth: 0.7))
                )
            }
        }
        .padding(8)
        .macContentCard(cornerRadius: 16, palette: p)
    }

    private func navIconButton(_ icon: String, label: String, enabled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 12, weight: .semibold))
                .foregroundColor(enabled ? p.textPrimary : p.textMuted)
                .frame(width: 28, height: 28)
                .background(
                    RoundedRectangle(cornerRadius: 7, style: .continuous)
                        .fill(p.bgSubtle)
                )
        }
        .buttonStyle(MacScaleButtonStyle(cornerRadius: 7))
        .disabled(!enabled)
        .help(label)
        .accessibilityLabel(label)
    }

    private func viewToggleBtn(icon: String, mode: MacFsViewMode, label: String) -> some View {
        let active = (explorer.viewMode == mode)
        return Button(action: { explorer.viewMode = mode }) {
            Image(systemName: icon)
                .font(.system(size: 11.5, weight: active ? .bold : .medium))
                .foregroundColor(active ? .white : p.textSecondary)
                .frame(width: 26, height: 24)
                .background(
                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                        .fill(active ? p.indigo : Color.clear)
                )
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    // MARK: - Wide Split Sidebar

    private var sidebarCard: some View {
        let quickRoots = explorer.roots.filter { $0.kind != "volume" }
        let volumeRoots = explorer.roots.filter { $0.kind == "volume" }
        return ScrollView(.vertical, showsIndicators: true) {
            VStack(alignment: .leading, spacing: 14) {
                VStack(alignment: .leading, spacing: 4) {
                    sidebarSectionTitle("Quick Access")
                    ForEach(quickRoots) { root in
                        sidebarRootRow(root)
                    }
                }

                if !volumeRoots.isEmpty {
                    VStack(alignment: .leading, spacing: 4) {
                        sidebarSectionTitle("Volumes")
                        ForEach(volumeRoots) { root in
                            sidebarRootRow(root)
                        }
                    }
                }

                VStack(alignment: .leading, spacing: 4) {
                    sidebarSectionTitle("Filter")
                    ForEach(MacFsCategory.allCases) { cat in
                        let active = (explorer.selectedCategory == cat)
                        Button(action: { explorer.setCategory(cat) }) {
                            HStack(spacing: 8) {
                                Image(systemName: cat.sfSymbol)
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundColor(active ? p.indigoText : p.textSecondary)
                                    .frame(width: 18)
                                Text(cat.label)
                                    .font(.system(size: 12.5, weight: active ? .bold : .medium))
                                    .foregroundColor(active ? p.indigoText : p.textPrimary)
                                Spacer()
                            }
                            .padding(.horizontal, 8)
                            .padding(.vertical, 6)
                            .background(
                                RoundedRectangle(cornerRadius: 8, style: .continuous)
                                    .fill(active ? p.indigoSubtle : Color.clear)
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                                            .stroke(active ? p.indigo.opacity(0.35) : Color.clear, lineWidth: 0.75)
                                    )
                            )
                        }
                        .buttonStyle(MacScaleButtonStyle(cornerRadius: 8))
                        .accessibilityAddTraits(active ? .isSelected : [])
                    }
                }
            }
            .padding(8)
            .padding(.bottom, 16)
        }
        .mask(
            VStack(spacing: 0) {
                Color.black
                LinearGradient(
                    colors: [Color.black, Color.clear],
                    startPoint: .top,
                    endPoint: .bottom
                )
                .frame(height: 22)
            }
        )
        .macContentCard(cornerRadius: 16, palette: p)
    }

    private func sidebarSectionTitle(_ title: String) -> some View {
        Text(title.uppercased())
            .font(.system(size: 11, weight: .bold))
            .foregroundColor(p.textSecondary)
            .padding(.horizontal, 8)
            .padding(.bottom, 2)
    }

    private func sidebarRootRow(_ root: MacFsRoot) -> some View {
        let active = (URL(fileURLWithPath: explorer.currentPath).standardizedFileURL.path == URL(fileURLWithPath: root.path).standardizedFileURL.path)
        return Button(action: { explorer.navigate(to: root.path) }) {
            HStack(spacing: 8) {
                Image(systemName: root.sfSymbol)
                    .font(.system(size: 12.5, weight: .semibold))
                    .foregroundColor(active ? p.indigoText : p.textSecondary)
                    .frame(width: 18)
                VStack(alignment: .leading, spacing: 1) {
                    Text(root.label)
                        .font(.system(size: 12.5, weight: active ? .bold : .medium))
                        .foregroundColor(active ? p.indigoText : p.textPrimary)
                        .lineLimit(1)
                    if root.kind == "volume", let free = root.freeBytes {
                        Text("\(formatByteSize(free)) free")
                            .font(.system(size: 11).monospacedDigit())
                            .foregroundColor(p.textSecondary)
                            .lineLimit(1)
                    }
                }
                Spacer()
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 6)
            .background(
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(active ? p.indigoSubtle : Color.clear)
                    .overlay(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .stroke(active ? p.indigo.opacity(0.35) : Color.clear, lineWidth: 0.75)
                    )
            )
        }
        .buttonStyle(MacScaleButtonStyle(cornerRadius: 8))
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    // MARK: - Compact Horizontal Quick Strip

    private var compactQuickStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(explorer.roots) { root in
                    let active = (URL(fileURLWithPath: explorer.currentPath).standardizedFileURL.path == URL(fileURLWithPath: root.path).standardizedFileURL.path)
                    Button(action: { explorer.navigate(to: root.path) }) {
                        HStack(spacing: 5) {
                            Image(systemName: root.sfSymbol)
                                .font(.system(size: 11, weight: .semibold))
                            Text(root.label)
                                .font(.system(size: 11.5, weight: active ? .bold : .semibold))
                        }
                        .foregroundColor(active ? .white : p.textPrimary)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(
                            Capsule()
                                .fill(active ? p.indigo : p.bgSubtle.opacity(p.isDark ? 0.72 : 0.84))
                                .overlay(Capsule().stroke(active ? Color.clear : p.border.opacity(0.6), lineWidth: 0.7))
                        )
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
                Divider().frame(height: 18)
                ForEach(MacFsCategory.allCases) { cat in
                    let active = (explorer.selectedCategory == cat)
                    Button(action: { explorer.setCategory(cat) }) {
                        Text(cat.label)
                            .font(.system(size: 11.5, weight: active ? .bold : .medium))
                            .foregroundColor(active ? p.indigoText : p.textSecondary)
                            .padding(.horizontal, 9)
                            .padding(.vertical, 5)
                            .background(
                                Capsule()
                                    .fill(active ? p.indigoSubtle : p.bgSubtle.opacity(p.isDark ? 0.50 : 0.65))
                                    .overlay(Capsule().stroke(active ? p.indigo.opacity(0.4) : p.border.opacity(0.5), lineWidth: 0.7))
                            )
                    }
                    .buttonStyle(MacScaleButtonStyle(isCapsule: true))
                }
            }
            .padding(.horizontal, 2)
        }
    }

    // MARK: - Main Pane (List/Grid + Action Bar + Status Footer)

    private var mainPaneCard: some View {
        let items = explorer.visibleEntries
        return ZStack(alignment: .bottom) {
            VStack(spacing: 0) {
                if explorer.viewMode == .list {
                    listColumnHeader
                    Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)
                }

                if explorer.isLoading && items.isEmpty {
                    Spacer()
                    ProgressView("Loading folder…")
                        .font(.system(size: 12.5))
                        .foregroundColor(p.textSecondary)
                    Spacer()
                } else if items.isEmpty {
                    Spacer()
                    emptyStateView
                    Spacer()
                } else {
                    ScrollView {
                        if explorer.viewMode == .list {
                            LazyVStack(spacing: 1) {
                                ForEach(items) { entry in
                                    fileListRow(entry)
                                }
                            }
                            .padding(.horizontal, 6)
                            .padding(.top, 4)
                            .padding(.bottom, explorer.selectedPaths.isEmpty ? 12 : 68)
                        } else {
                            let cols = [GridItem(.adaptive(minimum: 126, maximum: 170), spacing: 10)]
                            LazyVGrid(columns: cols, spacing: 10) {
                                ForEach(items) { entry in
                                    fileGridTile(entry)
                                }
                            }
                            .padding(10)
                            .padding(.bottom, explorer.selectedPaths.isEmpty ? 8 : 64)
                        }
                    }
                }

                Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)
                footerBar(count: items.count)
            }

            if !explorer.selectedPaths.isEmpty {
                selectionActionBar
                    .padding(.horizontal, 12)
                    .padding(.bottom, 34)
                    .transition(reduceMotion ? .opacity : .move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(reduceMotion ? nil : .spring(response: 0.22, dampingFraction: 0.85), value: explorer.selectedPaths.isEmpty)
        .macContentCard(
            cornerRadius: 16,
            palette: p,
            highlightBorder: explorer.isDropTargeted ? p.indigo : nil,
            borderWidth: explorer.isDropTargeted ? 1.8 : 0.85
        )
        .onDrop(of: [.fileURL], isTargeted: $explorer.isDropTargeted) { providers in
            handleDropIntoFolder(providers)
        }
    }

    private var listColumnHeader: some View {
        HStack(spacing: 8) {
            Text("Name")
                .frame(maxWidth: .infinity, alignment: .leading)
            Text("Modified")
                .frame(width: 148, alignment: .trailing)
            Text("Size")
                .frame(width: 82, alignment: .trailing)
        }
        .font(.system(size: 11, weight: .bold))
        .foregroundColor(p.textSecondary)
        .padding(.horizontal, 14)
        .padding(.vertical, 7)
    }

    private func fileListRow(_ entry: MacFsEntry) -> some View {
        let selected = explorer.selectedPaths.contains(entry.path)
        let indices = explorer.matchIndices(for: entry.path)
        let row = HStack(spacing: 8) {
            Image(systemName: entry.sfSymbol)
                .font(.system(size: 15, weight: .semibold))
                .foregroundColor(entry.iconColor(palette: p))
                .frame(width: 22)
                .accessibilityHidden(true)
            Text(highlightedEntryName(
                entry.name,
                matchIndices: indices,
                baseColor: p.textPrimary,
                highlightBg: p.searchMatchBg,
                highlightFg: p.searchMatchFg
            ))
            .font(.system(size: 12.5, weight: selected ? .semibold : .regular))
            .lineLimit(1)
            .truncationMode(.middle)
            .help(entry.name)
            .frame(maxWidth: .infinity, alignment: .leading)

            if entry.isHidden {
                Text("hidden")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundColor(p.textSecondary)
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(Capsule().fill(p.bgSubtle))
            }

            Text(formatFsDate(entry.modifiedMs))
                .font(.system(size: 11.5).monospacedDigit())
                .foregroundColor(p.textSecondary)
                .frame(width: 148, alignment: .trailing)
                .lineLimit(1)

            Text(entry.isDir ? "—" : formatByteSize(entry.sizeBytes))
                .font(.system(size: 11.5).monospacedDigit())
                .foregroundColor(p.textSecondary)
                .frame(width: 82, alignment: .trailing)
                .lineLimit(1)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6.5)
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(selected ? p.indigoSubtle : Color.clear)
                .overlay(
                    RoundedRectangle(cornerRadius: 8, style: .continuous)
                        .stroke(selected ? p.indigo.opacity(0.45) : Color.clear, lineWidth: 0.75)
                )
        )
        .contentShape(Rectangle())
        .onTapGesture(count: 2) {
            explorer.openEntry(entry)
        }
        .onTapGesture(count: 1) {
            let mods = NSApp.currentEvent?.modifierFlags ?? []
            explorer.handleClick(entry: entry, modifiers: mods)
        }
        .onDrag {
            NSItemProvider(object: URL(fileURLWithPath: entry.path) as NSURL)
        }
        .contextMenu { entryContextMenu(entry) }
        return entryKeyboardFocusable(row, entry: entry, selected: selected, cornerRadius: 8)
    }

    private func fileGridTile(_ entry: MacFsEntry) -> some View {
        let selected = explorer.selectedPaths.contains(entry.path)
        let indices = explorer.matchIndices(for: entry.path)
        let tile = VStack(spacing: 6) {
            ZStack {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(entry.iconColor(palette: p).opacity(p.isDark ? 0.16 : 0.10))
                    .frame(width: 56, height: 56)
                Image(systemName: entry.sfSymbol)
                    .font(.system(size: 26, weight: .semibold))
                    .foregroundColor(entry.iconColor(palette: p))
                    .accessibilityHidden(true)
            }
            Text(highlightedEntryName(
                entry.name,
                matchIndices: indices,
                baseColor: p.textPrimary,
                highlightBg: p.searchMatchBg,
                highlightFg: p.searchMatchFg
            ))
            .font(.system(size: 11.5, weight: selected ? .bold : .medium))
            .lineLimit(2)
            .multilineTextAlignment(.center)
            .help(entry.name)
            Text(entry.isDir ? "Folder" : formatByteSize(entry.sizeBytes))
                .font(.system(size: 11).monospacedDigit())
                .foregroundColor(p.textSecondary)
                .lineLimit(1)
        }
        .padding(10)
        .frame(maxWidth: .infinity, minHeight: 118)
        .background(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(selected ? p.indigoSubtle : p.bgSubtle.opacity(p.isDark ? 0.45 : 0.58))
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .stroke(selected ? p.indigo : p.border.opacity(0.45), lineWidth: selected ? 1.2 : 0.7)
                )
        )
        .contentShape(Rectangle())
        .onTapGesture(count: 2) {
            explorer.openEntry(entry)
        }
        .onTapGesture(count: 1) {
            let mods = NSApp.currentEvent?.modifierFlags ?? []
            explorer.handleClick(entry: entry, modifiers: mods)
        }
        .onDrag {
            NSItemProvider(object: URL(fileURLWithPath: entry.path) as NSURL)
        }
        .contextMenu { entryContextMenu(entry) }
        return entryKeyboardFocusable(tile, entry: entry, selected: selected, cornerRadius: 12)
    }

    @ViewBuilder
    private func entryKeyboardFocusable<V: View>(_ content: V, entry: MacFsEntry, selected: Bool, cornerRadius: CGFloat) -> some View {
        let isFocused = focusedEntryPath == entry.path
        let base = content
            .overlay(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .stroke(isFocused ? p.indigo : Color.clear, lineWidth: 2)
            )
            .focusable()
            .focused($focusedEntryPath, equals: entry.path)
            .accessibilityElement(children: .combine)
            .accessibilityLabel("\(entry.name), \(entry.isDir ? "Folder" : formatByteSize(entry.sizeBytes))")
            .accessibilityAddTraits(selected ? [.isButton, .isSelected] : [.isButton])
            .accessibilityAction {
                explorer.openEntry(entry)
            }
        if #available(macOS 14.0, *) {
            base
                .focusEffectDisabled(true)
                .onKeyPress(.return) {
                    explorer.openEntry(entry)
                    return .handled
                }
                .onKeyPress(.space) {
                    explorer.handleClick(entry: entry, modifiers: NSApp.currentEvent?.modifierFlags ?? [])
                    return .handled
                }
        } else {
            base
        }
    }

    @ViewBuilder
    private func entryContextMenu(_ entry: MacFsEntry) -> some View {
        Button(entry.isDir ? "Open Folder" : "Quick Look") {
            explorer.openEntry(entry)
        }
        Divider()
        Button("Send to Nearby") {
            let paths = explorer.selectedPaths.contains(entry.path) ? explorer.selectedEntries.map(\.path) : [entry.path]
            vm.stagePathsOrUrls(paths, switchToSendTab: true)
            vm.triggerSendWithTargetCheck()
        }
        Button("Add to Send Queue") {
            let paths = explorer.selectedPaths.contains(entry.path) ? explorer.selectedEntries.map(\.path) : [entry.path]
            vm.stagePathsOrUrls(paths, switchToSendTab: false)
            explorer.showNotice("Added \(paths.count) item(s) to Send queue")
        }
        Button("Share via Link / QR") {
            let paths = explorer.selectedPaths.contains(entry.path) ? explorer.selectedEntries.map(\.path) : [entry.path]
            vm.stagePathsOrUrls(paths, switchToSendTab: false)
            vm.startBrowserShareSetup()
        }
        Divider()
        Button("Reveal in Finder") {
            NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: entry.path)])
        }
        Button("Get Info / Size") {
            explorer.showDetails(for: entry)
        }
        Button("Rename…") {
            explorer.promptRename(entry)
        }
        Divider()
        Button("Move to Trash", role: .destructive) {
            if !explorer.selectedPaths.contains(entry.path) {
                explorer.selectedPaths = [entry.path]
                explorer.lastSelectedPath = entry.path
            }
            explorer.promptTrashSelection()
        }
    }

    // MARK: - Selection Action Bar

    private var selectionActionBar: some View {
        let count = explorer.selectedPaths.count
        let selectedPaths = explorer.selectedEntries.map(\.path)
        let siblingControls = HStack(spacing: 6) {
            Text("\(count) selected")
                .font(.system(size: 11.5, weight: .bold).monospacedDigit())
                .foregroundColor(p.textPrimary)
                .padding(.horizontal, 10)
                .padding(.vertical, 7)
                .macLiquidGlassCapsule(palette: p, interactive: false)

            Button(action: {
                vm.stagePathsOrUrls(selectedPaths, switchToSendTab: true)
                vm.triggerSendWithTargetCheck()
            }) {
                Label("Send to Nearby", systemImage: "paperplane.fill")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundColor(.white)
                    .padding(.horizontal, 11)
                    .padding(.vertical, 7)
                    .macLiquidGlassCapsule(palette: p, interactive: true, tint: p.indigo)
            }
            .buttonStyle(MacScaleButtonStyle(isCapsule: true))

            Button(action: {
                vm.stagePathsOrUrls(selectedPaths, switchToSendTab: false)
                explorer.showNotice("Added \(selectedPaths.count) item(s) to Send queue")
            }) {
                Label("Add to Queue", systemImage: "plus.circle")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundColor(p.textPrimary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .macLiquidGlassCapsule(palette: p, interactive: true)
            }
            .buttonStyle(MacScaleButtonStyle(isCapsule: true))

            Button(action: {
                vm.stagePathsOrUrls(selectedPaths, switchToSendTab: false)
                vm.startBrowserShareSetup()
            }) {
                Label("Link / QR", systemImage: "qrcode")
                    .font(.system(size: 11.5, weight: .semibold))
                    .foregroundColor(p.textPrimary)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .macLiquidGlassCapsule(palette: p, interactive: true)
            }
            .buttonStyle(MacScaleButtonStyle(isCapsule: true))

            if isWide {
                actionIconBtn("eye", label: "Quick Look") { explorer.quickLookSelection() }
                actionIconBtn("folder", label: "Reveal in Finder") { explorer.revealSelectionInFinder() }
                if count == 1, let single = explorer.selectedEntries.first {
                    actionIconBtn("info.circle", label: "Details / Folder Size") { explorer.showDetails(for: single) }
                    actionIconBtn("pencil", label: "Rename") { explorer.promptRename(single) }
                }
                actionIconBtn("trash", label: "Move to Trash", color: p.dangerText) { explorer.promptTrashSelection() }
            }
        }

        return Group {
            if isWide {
                if #available(macOS 26.0, *) {
                    GlassEffectContainer(spacing: 10) {
                        siblingControls
                            .padding(.horizontal, 4)
                            .padding(.vertical, 4)
                    }
                } else {
                    siblingControls
                        .padding(.horizontal, 4)
                        .padding(.vertical, 4)
                }
            } else {
                HStack(spacing: 6) {
                    ScrollView(.horizontal, showsIndicators: false) {
                        siblingControls
                            .padding(.horizontal, 4)
                            .padding(.vertical, 4)
                    }
                    if #available(macOS 26.0, *) {
                        GlassEffectContainer(spacing: 8) {
                            overflowSelectionMenu(count: count)
                        }
                    } else {
                        overflowSelectionMenu(count: count)
                    }
                }
            }
        }
        .padding(.horizontal, 6)
        .padding(.vertical, 3)
    }

    private func overflowSelectionMenu(count: Int) -> some View {
        Menu {
            Button { explorer.quickLookSelection() } label: {
                Label("Quick Look", systemImage: "eye")
            }
            Button { explorer.revealSelectionInFinder() } label: {
                Label("Reveal in Finder", systemImage: "folder")
            }
            if count == 1, let single = explorer.selectedEntries.first {
                Button { explorer.showDetails(for: single) } label: {
                    Label("Details / Folder Size", systemImage: "info.circle")
                }
                Button { explorer.promptRename(single) } label: {
                    Label("Rename…", systemImage: "pencil")
                }
            }
            Divider()
            Button(role: .destructive) { explorer.promptTrashSelection() } label: {
                Label("Move to Trash", systemImage: "trash")
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: 13, weight: .semibold))
                .foregroundColor(p.textPrimary)
                .frame(width: 32, height: 32)
                .contentShape(Circle())
                .macLiquidGlassCapsule(palette: p, interactive: true)
        }
        .menuStyle(.borderlessButton)
        .menuIndicator(.hidden)
        .fixedSize()
        .help("More actions")
        .accessibilityLabel("More actions")
    }

    private func actionIconBtn(_ icon: String, label: String, color: Color? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon)
                .font(.system(size: 12.5, weight: .semibold))
                .foregroundColor(color ?? p.textPrimary)
                .frame(width: 32, height: 32)
                .contentShape(Circle())
                .macLiquidGlassCapsule(palette: p, interactive: true)
        }
        .buttonStyle(MacScaleButtonStyle(isCapsule: true))
        .help(label)
        .accessibilityLabel(label)
    }

    // MARK: - Footer & Empty State

    private func footerBar(count: Int) -> some View {
        HStack(spacing: 8) {
            if explorer.isSearchActive {
                let engineLabel = RustCoreFfi.shared.isLoaded ? "Native search" : "Fallback search"
                let elapsed = explorer.searchElapsedMs.map { " · \($0) ms" } ?? ""
                Text("\(count) hit(s) · \(explorer.searchScanned) scanned\(elapsed) · \(engineLabel)")
                    .font(.system(size: 11).monospacedDigit())
                    .foregroundColor(p.textSecondary)
            } else {
                let truncNote = explorer.truncated ? " (showing first \(count))" : ""
                Text("\(explorer.totalCount) item(s)\(truncNote)")
                    .font(.system(size: 11).monospacedDigit())
                    .foregroundColor(p.textSecondary)
            }
            Spacer()
            if !RustCoreFfi.shared.isLoaded {
                Text("Standard FileManager mode")
                    .font(.system(size: 11))
                    .foregroundColor(p.textSecondary)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
    }

    private var emptyStateView: some View {
        VStack(spacing: 8) {
            Image(systemName: explorer.isSearchActive ? "magnifyingglass" : "folder")
                .font(.system(size: 28, weight: .light))
                .foregroundColor(p.textSecondary)
            Text(explorer.isSearchActive ? "No matching files found" : "This folder is empty")
                .font(.system(size: 13.5, weight: .semibold))
                .foregroundColor(p.textPrimary)
            Text(explorer.isSearchActive ? "Try a shorter query or clear the category filter." : "Drop files here to copy them, or create a new folder.")
                .font(.system(size: 12))
                .foregroundColor(p.textSecondary)
        }
        .padding(24)
    }

    private func explorerBanner(text: String, isError: Bool, onDismiss: @escaping () -> Void) -> some View {
        HStack(spacing: 8) {
            Image(systemName: isError ? "exclamationmark.triangle.fill" : "checkmark.circle.fill")
                .font(.system(size: 12, weight: .bold))
                .foregroundColor(isError ? p.dangerText : p.emeraldText)
            Text(text)
                .font(.system(size: 12, weight: .medium))
                .foregroundColor(p.textPrimary)
                .lineLimit(2)
            Spacer()
            Button(action: onDismiss) {
                Image(systemName: "xmark")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundColor(p.textSecondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Dismiss message")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(
            RoundedRectangle(cornerRadius: 10, style: .continuous)
                .fill(isError ? p.dangerSubtle : p.emeraldSubtle)
                .overlay(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .stroke((isError ? p.danger : p.emerald).opacity(0.45), lineWidth: 0.75)
                )
        )
    }

    // MARK: - Modals

    private var newFolderModal: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("New Folder")
                .font(.system(size: 15, weight: .bold))
                .foregroundColor(p.textPrimary)
            TextField("Folder name", text: $explorer.newFolderName)
                .textFieldStyle(.roundedBorder)
                .accessibilityLabel("New folder name")
                .onSubmit { explorer.commitNewFolder() }
            HStack {
                Spacer()
                Button("Cancel") { explorer.showNewFolderSheet = false }
                    .buttonStyle(.bordered)
                Button("Create") { explorer.commitNewFolder() }
                    .buttonStyle(.borderedProminent)
                    .tint(p.indigo)
            }
        }
        .padding(18)
        .frame(width: 340)
        .macLiquidGlassRounded(cornerRadius: 20, palette: p)
    }

    private func renameModal(_ entry: MacFsEntry) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Rename Item")
                .font(.system(size: 15, weight: .bold))
                .foregroundColor(p.textPrimary)
            TextField("New name", text: $explorer.renameDraft)
                .textFieldStyle(.roundedBorder)
                .accessibilityLabel("Rename item")
                .onSubmit { explorer.commitRename() }
            HStack {
                Spacer()
                Button("Cancel") { explorer.renameTarget = nil }
                    .buttonStyle(.bordered)
                Button("Rename") { explorer.commitRename() }
                    .buttonStyle(.borderedProminent)
                    .tint(p.indigo)
            }
        }
        .padding(18)
        .frame(width: 360)
        .macLiquidGlassRounded(cornerRadius: 20, palette: p)
    }

    private func detailsModal(_ details: MacFsDetails) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                Image(systemName: details.entry.sfSymbol)
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundColor(details.entry.iconColor(palette: p))
                VStack(alignment: .leading, spacing: 2) {
                    Text(details.entry.name)
                        .font(.system(size: 15, weight: .bold))
                        .foregroundColor(p.textPrimary)
                        .lineLimit(2)
                    Text(details.mimeHint)
                        .font(.system(size: 11.5))
                        .foregroundColor(p.textSecondary)
                }
                Spacer()
            }

            Rectangle().fill(p.border.opacity(0.55)).frame(height: 0.75)

            VStack(alignment: .leading, spacing: 6) {
                detailRow("Path", details.entry.path)
                if details.entry.isDir {
                    if let res = explorer.detailsDirSize {
                        detailRow("Total Size", "\(formatByteSize(res.totalBytes)) (\(res.fileCount) files, \(res.dirCount) folders)")
                    } else if explorer.detailsCalculatingSize {
                        detailRow("Total Size", "Calculating… \(formatByteSize(explorer.detailsProgressBytes)) (\(explorer.detailsProgressFiles) files)")
                    } else {
                        detailRow("Total Size", "—")
                    }
                    if let count = details.itemCount {
                        detailRow("Direct Items", "\(count)")
                    }
                } else {
                    detailRow("Size", "\(formatByteSize(details.entry.sizeBytes)) (\(details.entry.sizeBytes) B)")
                }
                detailRow("Modified", formatFsDate(details.entry.modifiedMs))
                if let created = details.createdMs {
                    detailRow("Created", formatFsDate(created))
                }
                if let mode = details.permissionsMode {
                    detailRow("Permissions", String(format: "%04o", mode & 0o7777))
                }
                if let target = details.symlinkTarget {
                    detailRow("Symlink Target", target)
                }
            }

            HStack {
                Button("Reveal in Finder") {
                    NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: details.entry.path)])
                }
                .buttonStyle(.bordered)
                Spacer()
                Button("Done") { explorer.dismissDetails() }
                    .buttonStyle(.borderedProminent)
                    .tint(p.indigo)
            }
        }
        .padding(18)
        .frame(width: 440)
        .macLiquidGlassRounded(cornerRadius: 20, palette: p)
    }

    private func detailRow(_ label: String, _ value: String) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Text(label)
                .font(.system(size: 11.5, weight: .semibold))
                .foregroundColor(p.textSecondary)
                .frame(width: 96, alignment: .leading)
            Text(value)
                .font(.system(size: 11.5).monospacedDigit())
                .foregroundColor(p.textPrimary)
                .textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func handleDropIntoFolder(_ providers: [NSItemProvider]) -> Bool {
        var matched = false
        let group = DispatchGroup()
        var urls: [URL] = []
        let lock = NSLock()
        for provider in providers where provider.canLoadObject(ofClass: NSURL.self) {
            matched = true
            group.enter()
            _ = provider.loadObject(ofClass: NSURL.self) { item, _ in
                defer { group.leave() }
                if let u = item as? URL, u.isFileURL {
                    lock.lock()
                    urls.append(u)
                    lock.unlock()
                }
            }
        }
        if matched {
            group.notify(queue: .main) { [weak explorer] in
                if !urls.isEmpty {
                    explorer?.copyDroppedUrls(urls)
                }
            }
        }
        return matched
    }
}
