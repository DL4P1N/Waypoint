import Foundation

/// The app group the app, the Up next widget and the share extension share a folder through. Compiled into all three.
///
/// The entitlements ask for `group.io.github.dl4p1n.waypoint`. SideStore registers a group per Apple ID team and signs
/// the app with `group.io.github.dl4p1n.waypoint.<TEAMID>` instead (its FetchProvisioningProfilesOperation appends the
/// team id), so the group really in use is read from the provisioning profile SideStore put in the bundle. Without one
/// (the simulator, an unsigned build) the base group and `group.<app's bundle id>` are tried. When none has a folder the
/// widget shows "Open Waypoint" and the app writes nothing.
enum AppGroup {
    /// As in Waypoint.entitlements and WaypointWidget/WaypointWidget.entitlements.
    static let base = "group.io.github.dl4p1n.waypoint"

    /// An extension's bundle id is the app's plus one of these: the widget, and the share sheet's extension.
    static let extensionSuffixes = [".WaypointWidget", ".WaypointShare"]

    /// The file the app writes and the widget reads: the shared WidgetSnapshot.FILE_NAME.
    static let snapshotFile = "up-next.json"

    /// The first group with a folder, or nil.
    static let identifier: String? = candidates.first { FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: $0) != nil }

    /// The shared folder, or nil with no usable group.
    static var folder: URL? {
        guard let identifier else { return nil }
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: identifier)
    }

    /// The groups to try, in order: the signed ones that are Waypoint's, then `group.<app id>`, then the base group.
    static var candidates: [String] {
        var list = provisionedGroups().filter { $0.hasPrefix(base) }
        if let app = appBundleIdentifier {
            list.append("group." + app)
        }
        list.append(base)
        var seen = Set<String>()
        return list.filter { seen.insert($0).inserted }
    }

    /// The app's bundle id, also from inside an extension (whose own id ends in one of [extensionSuffixes]).
    static var appBundleIdentifier: String? {
        guard let id = Bundle.main.bundleIdentifier else { return nil }
        guard let suffix = extensionSuffixes.first(where: { id.hasSuffix($0) }) else { return id }
        return String(id.dropLast(suffix.count))
    }

    /// The app groups in the bundle's embedded.mobileprovision, the profile the signer used: the plist between
    /// "<?xml" and "</plist>" inside its signed envelope.
    static func provisionedGroups() -> [String] {
        guard let url = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision"),
              let data = try? Data(contentsOf: url),
              let start = data.range(of: Data("<?xml".utf8)),
              let end = data.range(of: Data("</plist>".utf8), options: [], in: start.lowerBound..<data.endIndex)
        else { return [] }
        let plistData = data.subdata(in: start.lowerBound..<end.upperBound)
        guard let plist = try? PropertyListSerialization.propertyList(from: plistData, options: [], format: nil) as? [String: Any],
              let entitlements = plist["Entitlements"] as? [String: Any],
              let groups = entitlements["com.apple.security.application-groups"] as? [String]
        else { return [] }
        return groups
    }
}
