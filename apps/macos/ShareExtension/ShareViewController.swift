import AppKit
import Foundation
import UniformTypeIdentifiers

@objc(ShareViewController)
final class ShareViewController: NSViewController {
    private let lock = NSLock()
    private let statusLabel = NSTextField(wrappingLabelWithString: "Preparing shared items…")
    private let closeButton = NSButton(title: "Close", target: nil, action: nil)
    private var collectedItems: [String] = []
    private var seenItems: Set<String> = []
    private var hasStarted = false

    override func loadView() {
        preferredContentSize = NSSize(width: 380, height: 160)
        let container = NSView(frame: .zero)
        statusLabel.alignment = .center
        statusLabel.maximumNumberOfLines = 0

        let stack = NSStackView(views: [statusLabel, closeButton])
        stack.orientation = .vertical
        stack.alignment = .centerX
        stack.spacing = 12
        stack.translatesAutoresizingMaskIntoConstraints = false
        closeButton.target = self
        closeButton.action = #selector(closeExtension)
        closeButton.setAccessibilityLabel("Close GlideDrop share extension")
        container.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: container.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: container.centerYAnchor),
            stack.topAnchor.constraint(greaterThanOrEqualTo: container.topAnchor, constant: 20),
            stack.bottomAnchor.constraint(lessThanOrEqualTo: container.bottomAnchor, constant: -20),
            stack.leadingAnchor.constraint(greaterThanOrEqualTo: container.leadingAnchor, constant: 24),
            stack.trailingAnchor.constraint(lessThanOrEqualTo: container.trailingAnchor, constant: -24),
            statusLabel.widthAnchor.constraint(lessThanOrEqualToConstant: 420)
        ])
        view = container
    }

    private func showEmptyState() {
        statusLabel.stringValue = "No compatible items were received. Choose a file, image, link, or text, then share it with GlideDrop."
        statusLabel.setAccessibilityLabel(statusLabel.stringValue)
    }

    @objc private func closeExtension() {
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
                        self.appendItem(path)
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
                        self.appendItem(path)
                    }
                }
            }
        }

        group.notify(queue: .main) { [weak self] in
            self?.handOffToHostApp()
        }
    }

    private func appendItem(_ item: String) {
        let trimmed = item.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        lock.lock()
        if seenItems.insert(trimmed).inserted {
            collectedItems.append(trimmed)
        }
        lock.unlock()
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
        guard FileManager.default.createFile(
            atPath: target.path,
            contents: data,
            attributes: [FileAttributeKey.posixPermissions: 0o600]
        ) else {
            return nil
        }
        _ = chmod(target.path, 0o600)
        return target.path
    }

    private static func writeTempText(_ text: String) -> String? {
        guard let data = text.data(using: .utf8) else { return nil }
        return writePrivateTempFile(data: data, name: "SharedNote-\(UUID().uuidString).txt")
    }

    private static func writeTempImage(from value: NSSecureCoding?) -> String? {
        let img: NSImage?
        if let nsImg = value as? NSImage {
            img = nsImg
        } else if let data = value as? Data {
            img = NSImage(data: data)
        } else {
            img = nil
        }
        guard let image = img,
              let tiff = image.tiffRepresentation,
              let rep = NSBitmapImageRep(data: tiff),
              let png = rep.representation(using: .png, properties: [:]) else {
            return nil
        }
        return writePrivateTempFile(data: png, name: "SharedImage-\(UUID().uuidString).png")
    }

    private func handOffToHostApp() {
        lock.lock()
        let items = collectedItems
        lock.unlock()

        guard !items.isEmpty else {
            showEmptyState()
            return
        }
        guard let manifestPath = writeManifest(items) else {
            statusLabel.stringValue = "Could not prepare the shared items. Try sharing them with GlideDrop again."
            statusLabel.setAccessibilityLabel(statusLabel.stringValue)
            return
        }

        var components = URLComponents()
        components.scheme = "glidedrop"
        components.host = "share"
        components.queryItems = [URLQueryItem(name: "manifest", value: manifestPath)]

        guard let launchURL = components.url else {
            finish()
            return
        }

        guard let context = extensionContext else {
            NSWorkspace.shared.open(launchURL)
            finish()
            return
        }

        context.open(launchURL) { opened in
            if !opened {
                NSWorkspace.shared.open(launchURL)
            }
            DispatchQueue.main.async {
                self.finish()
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
