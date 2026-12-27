import UIKit
import UniformTypeIdentifiers

/// "Waypoint" in another app's share sheet: the text or link shared becomes a To do item. The extension can't open the
/// database, so it leaves the words as a small file in the app group's "shared-in" folder (the shared
/// SharedIn.FOLDER), and the app adds them to To do when it next opens. Nothing leaves the phone.
final class ShareViewController: UIViewController {
    private var asked = false

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        if asked { return }
        asked = true
        collect { [weak self] text in
            self?.finish(text)
        }
    }

    /// The typed words, then each link or piece of text attached, in one line.
    private func collect(_ done: @escaping (String) -> Void) {
        let items = (extensionContext?.inputItems as? [NSExtensionItem]) ?? []
        var parts = items.compactMap { $0.attributedContentText?.string }.filter { !$0.isEmpty }
        let group = DispatchGroup()
        for provider in items.flatMap({ $0.attachments ?? [] }) {
            let type = [UTType.url.identifier, UTType.plainText.identifier].first { provider.hasItemConformingToTypeIdentifier($0) }
            guard let type = type else { continue }
            group.enter()
            provider.loadItem(forTypeIdentifier: type, options: nil) { item, _ in
                let found = (item as? URL)?.absoluteString ?? (item as? String)
                DispatchQueue.main.async {
                    if let found = found, !parts.contains(found) {
                        parts.append(found)
                    }
                    group.leave()
                }
            }
        }
        group.notify(queue: .main) {
            done(parts.joined(separator: " "))
        }
    }

    private func finish(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let title: String
        let message: String
        if trimmed.isEmpty {
            title = "Nothing to add"
            message = "There was no text or link to add."
        } else if SharedIn.keep(trimmed) {
            title = "Added to To do"
            message = "It shows when you next open Waypoint."
        } else {
            title = "Couldn't add this"
            message = "This install can't share with Waypoint. Open Waypoint and type it in."
        }
        let alert = UIAlertController(title: title, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default) { [weak self] _ in
            self?.extensionContext?.completeRequest(returningItems: nil, completionHandler: nil)
        })
        present(alert, animated: true)
    }
}

/// The words waiting for the app: one UTF-8 file each, named so they sort in the order they were shared.
enum SharedIn {
    static let folderName = "shared-in"

    /// False with no app group folder, or when the file can't be written.
    static func keep(_ text: String) -> Bool {
        guard let folder = AppGroup.folder?.appendingPathComponent(folderName, isDirectory: true) else { return false }
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let name = "\(Int(Date().timeIntervalSince1970 * 1000))-\(UUID().uuidString).txt"
            try Data(text.utf8).write(to: folder.appendingPathComponent(name), options: .atomic)
            return true
        } catch {
            return false
        }
    }
}
