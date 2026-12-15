import AppKit
import Foundation
import UniformTypeIdentifiers

@objc(ShareViewController)
final class ShareViewController: NSViewController {
    private let lock = NSLock()
    private var collectedItems: [String] = []
    private var seenItems: Set<String> = []

    override func loadView() {
        view = NSView(frame: .zero)
    }

    override func viewDidAppear() {
        super.viewDidAppear()
        collectSharedAttachments()
    }

    private func collectSharedAttachments() {
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? [])
            .flatMap { $0.attachments ?? [] }

        guard !providers.isEmpty else {
            finish()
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

    private func handOffToHostApp() {
        lock.lock()
        let items = collectedItems
        lock.unlock()

        guard !items.isEmpty, let manifestPath = writeManifest(items) else {
            finish()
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
