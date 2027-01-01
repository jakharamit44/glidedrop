import AppKit
import Foundation
import ImageIO
import UniformTypeIdentifiers

@objc(ShareViewController)
final class ShareViewController: NSViewController {
    private let lock = NSLock()
    private let iconView = NSImageView()
    private let spinner = NSProgressIndicator()
    private let statusLabel = NSTextField(wrappingLabelWithString: "Preparing shared items…")
    private let closeButton = NSButton(title: "Close", target: nil, action: nil)
    private var collectedItems: [String] = []
    private var seenItems: Set<String> = []
    private var createdTempFiles: [String] = []
    private var hasStarted = false

    private static let maxShareImageInputBytes = 50 * 1024 * 1024
    private static let maxShareImageDimension = 12_000
    private static let maxShareImagePixels = 100_000_000
    private static let maxShareTextBytes = 1 * 1024 * 1024
    private static let hostAppBundleId = "io.github.jakharamit44.glidedrop.mac"

    override func loadView() {
        preferredContentSize = NSSize(width: 380, height: 172)
        let container: NSView
        if NSWorkspace.shared.accessibilityDisplayShouldReduceTransparency {
            let opaqueView = NSView(frame: .zero)
            opaqueView.wantsLayer = true
            opaqueView.layer?.backgroundColor = NSColor.windowBackgroundColor.cgColor
            container = opaqueView
        } else {
            let visualEffect = NSVisualEffectView(frame: .zero)
            visualEffect.material = .hudWindow
            visualEffect.blendingMode = .behindWindow
            visualEffect.state = .active
            container = visualEffect
        }

        if let symbol = NSImage(systemSymbolName: "dot.radiowaves.left.and.right", accessibilityDescription: "GlideDrop") {
            let config = NSImage.SymbolConfiguration(pointSize: 22, weight: .semibold)
            iconView.image = symbol.withSymbolConfiguration(config)
        }
        iconView.contentTintColor = .controlAccentColor
        iconView.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            iconView.widthAnchor.constraint(equalToConstant: 24),
            iconView.heightAnchor.constraint(equalToConstant: 24)
        ])

        spinner.style = .spinning
        spinner.controlSize = .small
        spinner.isDisplayedWhenStopped = false
        spinner.setAccessibilityLabel("Preparing shared items")
        spinner.startAnimation(nil)

        statusLabel.alignment = .center
        statusLabel.maximumNumberOfLines = 0
        statusLabel.font = NSFont.systemFont(ofSize: 13, weight: .medium)

        closeButton.target = self
        closeButton.action = #selector(closeExtension)
        closeButton.keyEquivalent = "\u{1b}"
        closeButton.setAccessibilityLabel("Close GlideDrop share extension")
        closeButton.isHidden = true

        let stack = NSStackView(views: [iconView, spinner, statusLabel, closeButton])
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 10
        stack.translatesAutoresizingMaskIntoConstraints = false
        container.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: container.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: container.centerYAnchor),
            stack.topAnchor.constraint(greaterThanOrEqualTo: container.topAnchor, constant: 20),
            stack.bottomAnchor.constraint(lessThanOrEqualTo: container.bottomAnchor, constant: -20),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: container.leadingAnchor, constant: 24),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: container.trailingAnchor, constant: -24),
            statusLabel.widthAnchor.constraint(lessThanOrEqualToConstant: 332)
        ])
        view = container
    }

    private func announceStatus(_ message: String) {
        NSAccessibility.post(
            element: view.window ?? view,
            notification: .announcementRequested,
            userInfo: [
                .announcement: message,
                .priority: NSAccessibilityPriorityLevel.high.rawValue
            ]
        )
    }

    private func showEmptyState() {
        spinner.stopAnimation(nil)
        closeButton.isHidden = false
        statusLabel.stringValue = "No compatible items were received. Choose a file, image, link, or text, then share it with GlideDrop."
        statusLabel.setAccessibilityLabel(statusLabel.stringValue)
        announceStatus(statusLabel.stringValue)
    }

    @objc private func closeExtension() {
        finish()
    }

    override func cancelOperation(_ sender: Any?) {
        finish()
    }

    override func viewDidAppear() {
        super.viewDidAppear()
        guard !hasStarted else { return }
        hasStarted = true
        collectSharedAttachments()
    }

    private func collectSharedAttachments() {
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? [])
            .flatMap { $0.attachments ?? [] }

        guard !providers.isEmpty else {
            showEmptyState()
            return
        }

        let group = DispatchGroup()
        for provider in providers {
            if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
                group.enter()
                provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { value, _ in
                    defer { group.leave() }
                    if let url = Self.extractURL(from: value), url.isFileURL {
                        self.appendItem(url.path)
                    }
                }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
                group.enter()
                provider.loadItem(forTypeIdentifier: UTType.url.identifier, options: nil) { value, _ in
                    defer { group.leave() }
                    if let url = Self.extractURL(from: value) {
                        if url.isFileURL {
                            self.appendItem(url.path)
                        } else if let scheme = url.scheme?.lowercased(),
                                  scheme == "http" || scheme == "https" {
                            self.appendItem(url.absoluteString)
                        }
                    }
                }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
                group.enter()
                provider.loadItem(forTypeIdentifier: UTType.image.identifier, options: nil) { value, _ in
                    defer { group.leave() }
                    if let url = Self.extractURL(from: value), url.isFileURL {
                        self.appendItem(url.path)
                    } else if let path = Self.writeTempImage(from: value) {
                        self.appendItem(path, isTempFile: true)
                    }
                }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
                group.enter()
                provider.loadItem(forTypeIdentifier: UTType.plainText.identifier, options: nil) { value, _ in
                    defer { group.leave() }
                    guard let text = Self.extractText(from: value) else { return }
                    if let url = URL(string: text),
                       let scheme = url.scheme?.lowercased(),
                       (scheme == "http" || scheme == "https"),
                       let host = url.host, !host.isEmpty {
                        self.appendItem(url.absoluteString)
                    } else if let path = Self.writeTempText(text) {
                        self.appendItem(path, isTempFile: true)
                    }
                }
            }
        }

        group.notify(queue: .main) { [weak self] in
            self?.handOffToHostApp()
        }
    }

    private func appendItem(_ item: String, isTempFile: Bool = false) {
        let trimmed = item.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        lock.lock()
        if seenItems.insert(trimmed).inserted {
            collectedItems.append(trimmed)
            if isTempFile {
                createdTempFiles.append(trimmed)
            }
        }
        lock.unlock()
    }

    private func cleanupTempFiles(including manifestPath: String? = nil) {
        lock.lock()
        let tempPaths = createdTempFiles
        createdTempFiles.removeAll()
        lock.unlock()
        for path in tempPaths {
            try? FileManager.default.removeItem(atPath: path)
        }
        if let manifestPath = manifestPath {
            try? FileManager.default.removeItem(atPath: manifestPath)
        }
    }

    private static func resolveHostAppURL() -> URL? {
        // GlideDrop.app/Contents/PlugIns/GlideDropShare.appex -> GlideDrop.app
        let candidate = Bundle.main.bundleURL
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        if candidate.pathExtension == "app",
           Bundle(url: candidate)?.bundleIdentifier == hostAppBundleId {
            return candidate
        }
        return NSWorkspace.shared.urlForApplication(withBundleIdentifier: hostAppBundleId)
    }

    private static func openInHostApp(_ launchURL: URL, completion: @escaping (Bool) -> Void) {
        guard let hostAppURL = resolveHostAppURL() else {
            completion(false)
            return
        }
        let config = NSWorkspace.OpenConfiguration()
        config.activates = true
        NSWorkspace.shared.open([launchURL], withApplicationAt: hostAppURL, configuration: config) { _, error in
            completion(error == nil)
        }
    }

    private static func extractURL(from value: NSSecureCoding?) -> URL? {
        if let url = value as? URL { return url }
        if let nsUrl = value as? NSURL { return nsUrl as URL }
        if let data = value as? Data {
            return URL(dataRepresentation: data, relativeTo: nil)
                ?? String(data: data, encoding: .utf8).flatMap { URL(string: $0.trimmingCharacters(in: .whitespacesAndNewlines)) }
        }
        if let text = value as? String { return URL(string: text.trimmingCharacters(in: .whitespacesAndNewlines)) }
        return nil
    }

    private static func extractText(from value: NSSecureCoding?) -> String? {
        let raw: String?
        if let str = value as? String {
            raw = str
        } else if let attr = value as? NSAttributedString {
            raw = attr.string
        } else if let data = value as? Data {
            raw = String(data: data, encoding: .utf8)
        } else {
            raw = nil
        }
        let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return trimmed.isEmpty ? nil : trimmed
    }

    private static func writePrivateTempFile(data: Data, name: String) -> String? {
        let target = FileManager.default.temporaryDirectory.appendingPathComponent(name)
        let fd = Darwin.open(target.path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0o600)
        guard fd >= 0 else { return nil }
        _ = fchmod(fd, 0o600)
        let ok: Bool = data.withUnsafeBytes { rawBuf in
            guard let base = rawBuf.baseAddress else { return data.isEmpty }
            var offset = 0
            while offset < rawBuf.count {
                let written = Darwin.write(fd, base.advanced(by: offset), rawBuf.count - offset)
                if written < 0 {
                    if errno == EINTR { continue }
                    return false
                }
                if written == 0 { return false }
                offset += written
            }
            return true
        }
        let closeRc = Darwin.close(fd)
        guard ok, closeRc == 0 else {
            _ = Darwin.unlink(target.path)
            return nil
        }
        return target.path
    }

    private static func writeTempText(_ text: String) -> String? {
        guard let data = text.data(using: .utf8), !data.isEmpty, data.count <= maxShareTextBytes else { return nil }
        return writePrivateTempFile(data: data, name: "SharedNote-\(UUID().uuidString).txt")
    }

    private static func writeTempImage(from value: NSSecureCoding?) -> String? {
        let cgImage: CGImage?
        if let data = value as? Data {
            guard !data.isEmpty, data.count <= maxShareImageInputBytes else { return nil }
            guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
                  let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                  let width = (props[kCGImagePropertyPixelWidth] as? NSNumber)?.intValue,
                  let height = (props[kCGImagePropertyPixelHeight] as? NSNumber)?.intValue,
                  width > 0, height > 0,
                  width <= maxShareImageDimension,
                  height <= maxShareImageDimension,
                  width * height <= maxShareImagePixels else {
                return nil
            }
            cgImage = CGImageSourceCreateImageAtIndex(source, 0, [kCGImageSourceShouldCacheImmediately: false] as CFDictionary)
        } else if let nsImg = value as? NSImage {
            var rect = NSRect(origin: .zero, size: nsImg.size)
            guard let cg = nsImg.cgImage(forProposedRect: &rect, context: nil, hints: nil),
                  cg.width > 0, cg.height > 0,
                  cg.width <= maxShareImageDimension,
                  cg.height <= maxShareImageDimension,
                  cg.width * cg.height <= maxShareImagePixels else {
                return nil
            }
            cgImage = cg
        } else {
            cgImage = nil
        }
        guard let finalCg = cgImage else { return nil }
        let rep = NSBitmapImageRep(cgImage: finalCg)
        guard let png = rep.representation(using: .png, properties: [:]) else {
            return nil
        }
        return writePrivateTempFile(data: png, name: "SharedImage-\(UUID().uuidString).png")
    }

    private func handOffToHostApp() {
        lock.lock()
        let items = collectedItems
        lock.unlock()

        guard !items.isEmpty else {
            cleanupTempFiles()
            showEmptyState()
            return
        }
        guard let manifestPath = writeManifest(items) else {
            cleanupTempFiles()
            spinner.stopAnimation(nil)
            closeButton.isHidden = false
            statusLabel.stringValue = "Could not prepare the shared items. Try sharing them with GlideDrop again."
            statusLabel.setAccessibilityLabel(statusLabel.stringValue)
            announceStatus(statusLabel.stringValue)
            return
        }

        var components = URLComponents()
        components.scheme = "glidedrop"
        components.host = "share"
        components.queryItems = [URLQueryItem(name: "manifest", value: manifestPath)]

        guard let launchURL = components.url else {
            cleanupTempFiles(including: manifestPath)
            finish()
            return
        }

        guard let context = extensionContext else {
            Self.openInHostApp(launchURL) { [weak self] opened in
                if !opened {
                    self?.cleanupTempFiles(including: manifestPath)
                }
                DispatchQueue.main.async {
                    self?.finish()
                }
            }
            return
        }

        context.open(launchURL) { [weak self] opened in
            if opened {
                DispatchQueue.main.async {
                    self?.finish()
                }
                return
            }
            Self.openInHostApp(launchURL) { fallbackOpened in
                if !fallbackOpened {
                    self?.cleanupTempFiles(including: manifestPath)
                }
                DispatchQueue.main.async {
                    self?.finish()
                }
            }
        }
    }

    private func writeManifest(_ items: [String]) -> String? {
        let dir = FileManager.default.temporaryDirectory
        let target = dir.appendingPathComponent("share-\(UUID().uuidString).json")
        let staging = dir.appendingPathComponent(".share-\(UUID().uuidString).json.tmp")
        do {
            let data = try JSONSerialization.data(withJSONObject: items, options: [])
            guard FileManager.default.createFile(
                atPath: staging.path,
                contents: data,
                attributes: [FileAttributeKey.posixPermissions: 0o600]
            ) else {
                return nil
            }
            _ = chmod(staging.path, 0o600)
            guard Darwin.rename(staging.path, target.path) == 0 else {
                try? FileManager.default.removeItem(at: staging)
                return nil
            }
            return target.path
        } catch {
            try? FileManager.default.removeItem(at: staging)
            return nil
        }
    }

    private func finish() {
        extensionContext?.completeRequest(returningItems: [], completionHandler: nil)
    }
}
