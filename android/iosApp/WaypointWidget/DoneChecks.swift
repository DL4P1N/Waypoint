import AppIntents
import Foundation
import WidgetKit

/// Rows checked off on the widget, waiting for the app to mark them done: one empty file per row, named by its id, in
/// the app group's "widget-done" folder (the shared WidgetChecks.FOLDER). The widget never opens the database. The
/// app takes the files in when it next opens or refreshes in the background, marks the items done as To do would, and
/// deletes them. Until then the row shows checked here, and checking it again takes the file away.
enum DoneChecks {
    static let folderName = "widget-done"

    static var folder: URL? {
        AppGroup.folder?.appendingPathComponent(folderName, isDirectory: true)
    }

    static func isChecked(_ id: Int64?) -> Bool {
        guard let id = id, let folder = folder else { return false }
        return FileManager.default.fileExists(atPath: folder.appendingPathComponent(String(id)).path)
    }

    static func toggle(_ id: Int64) {
        guard let folder = folder else { return }
        let files = FileManager.default
        let file = folder.appendingPathComponent(String(id))
        if files.fileExists(atPath: file.path) {
            try? files.removeItem(at: file)
        } else {
            try? files.createDirectory(at: folder, withIntermediateDirectories: true)
            _ = files.createFile(atPath: file.path, contents: Data())
        }
    }
}

/// The widget's check box (iOS 17 and later, where a widget can have buttons). It runs in the widget, without
/// opening Waypoint.
@available(iOS 17.0, *)
struct ToggleDoneIntent: AppIntent {
    static let title: LocalizedStringResource = "Check off on Up next"
    static let isDiscoverable: Bool = false

    @Parameter(title: "Item")
    var item: Int

    init() {}

    init(item: Int) {
        self.item = item
    }

    func perform() async throws -> some IntentResult {
        DoneChecks.toggle(Int64(item))
        WidgetCenter.shared.reloadTimelines(ofKind: UpNextWidget.kind)
        return .result()
    }
}
