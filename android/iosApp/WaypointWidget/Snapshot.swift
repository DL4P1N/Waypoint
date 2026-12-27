import Foundation
import SwiftUI

/// What the app writes for the widget: the shared module's WidgetSnapshot (todo/WidgetSnapshot.kt), name for name.
/// Change the two together.
struct UpNextSnapshot: Codable, Equatable {
    static let supportedVersion = 1

    var version: Int
    /// The day the rows were worked out on, "2026-12-16".
    var today: String
    var title: String
    var colors: SnapshotColors
    var rows: [SnapshotRow]
    /// How many more open rows To do has.
    var more: Int
    /// Shown when there are no rows.
    var empty: String
}

/// The picked background's colours, as "#RRGGBB".
struct SnapshotColors: Codable, Equatable {
    var background: String
    var text: String
    var secondaryText: String
    var rule: String
    var urgent: String
    var soon: String
    var dark: Bool
}

struct SnapshotRow: Codable, Equatable, Hashable {
    var title: String
    /// "Overdue", "Today", "Tomorrow", "Thursday", "Tue, Dec 15", "No date".
    var day: String
    /// "3:00 PM", or nil.
    var time: String?
    /// "2026-12-16", or nil for no date.
    var due: String?
    /// "overdue", "today" (both the red bar), "soon" (the exam bar), or nil.
    var mark: String?
    /// What VoiceOver says.
    var spoken: String
    /// How the row reads once the day moves on without the app writing again: the day before it's due, its due day,
    /// and the day after, as To do would show it then. Missing in an older snapshot, or for a day already past.
    var tomorrow: SnapshotLater?
    var dueDay: SnapshotLater?
    var pastDue: SnapshotLater?
    /// A calendar event's last day when it covers several: it reads as today until then, and [pastDue] is after it.
    var lastDay: String?
    /// True for a calendar event that leaves To do once its last day is over, rather than being overdue.
    var leaves: Bool?
    /// The row's id on To do, for the check box. Missing in an older snapshot, which gets no boxes.
    var id: Int64?

    /// Whether the row is still on To do on [date].
    func shows(on date: Date) -> Bool {
        guard leaves == true, let last = (lastDay ?? due).flatMap(SnapshotDays.parse) else { return true }
        return Calendar.current.startOfDay(for: date) <= last
    }
}

extension UpNextSnapshot {
    /// The rows still on To do on [date]: a calendar event that's over is gone, without the app writing again.
    func rows(on date: Date) -> [SnapshotRow] {
        rows.filter { $0.shows(on: date) }
    }
}

/// A row as it reads on a later day: "Tomorrow", "Today" or "Overdue", its bar and what VoiceOver says.
struct SnapshotLater: Codable, Equatable, Hashable {
    var day: String
    var mark: String?
    var spoken: String
}

/// What the widget has to show.
enum SnapshotLoad: Equatable {
    case ready(UpNextSnapshot)
    /// No app group this install can use, so the app can't hand the widget anything.
    case noGroup
    /// The group is there but the app hasn't written the rows yet.
    case noSnapshot
}

enum SnapshotStore {
    static func load() -> SnapshotLoad {
        guard let folder = AppGroup.folder else { return .noGroup }
        let url = folder.appendingPathComponent(AppGroup.snapshotFile)
        guard let data = try? Data(contentsOf: url),
              let snapshot = try? JSONDecoder().decode(UpNextSnapshot.self, from: data),
              snapshot.version == UpNextSnapshot.supportedVersion
        else { return .noSnapshot }
        return .ready(snapshot)
    }
}

/// A row as drawn on [date]: past midnight, a row from an earlier day's snapshot moves to Tomorrow, Today or Overdue,
/// with the bar and the words the app wrote for that day. An older snapshot without them is guessed at as before.
struct ShownRow: Hashable {
    var title: String
    var when: String
    var mark: String?
    var spoken: String
    var id: Int64?
    /// Checked off here, and waiting for the app (DoneChecks).
    var checked: Bool

    static func of(_ row: SnapshotRow, in snapshot: UpNextSnapshot, on date: Date) -> ShownRow {
        var day = row.day
        var mark = row.mark
        var spoken = row.spoken
        if let due = row.due.flatMap(SnapshotDays.parse),
           let written = SnapshotDays.parse(snapshot.today) {
            let shownDay = Calendar.current.startOfDay(for: date)
            if shownDay != written {
                var days = Calendar.current.dateComponents([.day], from: shownDay, to: due).day ?? 0
                // In the middle of an event that covers several days, it's today's.
                if days < 0, let last = row.lastDay.flatMap(SnapshotDays.parse) {
                    days = min(0, Calendar.current.dateComponents([.day], from: shownDay, to: last).day ?? 0)
                }
                let later: SnapshotLater? = days < 0 ? row.pastDue : days == 0 ? row.dueDay : days == 1 ? row.tomorrow : nil
                if let later = later {
                    day = later.day
                    mark = later.mark
                    spoken = later.spoken
                } else if days < 0 {
                    day = "Overdue"
                    mark = "overdue"
                } else if days == 0 {
                    day = "Today"
                } else if days == 1 {
                    day = "Tomorrow"
                }
            }
        }
        let when = [day == "No date" ? nil : day, row.time].compactMap { $0 }.joined(separator: " · ")
        return ShownRow(title: row.title, when: when, mark: mark, spoken: spoken, id: row.id, checked: DoneChecks.isChecked(row.id))
    }
}

enum SnapshotDays {
    /// "2026-12-16" to the start of that day here. The time zone is read each time, so the days stay right after
    /// the phone changes zone while the widget is still running.
    static func parse(_ text: String) -> Date? {
        let parts = text.split(separator: "-", omittingEmptySubsequences: false).map { Int($0) }
        guard parts.count == 3, let year = parts[0], let month = parts[1], let day = parts[2],
              (1...12).contains(month), (1...31).contains(day)
        else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = Calendar.current.timeZone
        return calendar.date(from: DateComponents(year: year, month: month, day: day)).map { Calendar.current.startOfDay(for: $0) }
    }
}

/// The colours the widget draws with: the snapshot's, or Black's when there is none.
struct WidgetPalette {
    var background: Color
    var text: Color
    var secondary: Color
    var rule: Color
    var urgent: Color
    var soon: Color
    var dark: Bool

    /// Waypoint's default background, Black (shared/look/themes.json).
    static let black = WidgetPalette(
        SnapshotColors(background: "#000000", text: "#FFFFFF", secondaryText: "#B8B8B8", rule: "#2A2A2A", urgent: "#FF7A70", soon: "#FFFFFF", dark: true)
    )

    init(_ colors: SnapshotColors) {
        background = Color(hex: colors.background, fallback: .black)
        text = Color(hex: colors.text, fallback: .white)
        secondary = Color(hex: colors.secondaryText, fallback: .gray)
        rule = Color(hex: colors.rule, fallback: .gray)
        urgent = Color(hex: colors.urgent, fallback: .red)
        soon = Color(hex: colors.soon, fallback: .white)
        dark = colors.dark
    }

    static func of(_ load: SnapshotLoad) -> WidgetPalette {
        if case let .ready(snapshot) = load {
            return WidgetPalette(snapshot.colors)
        }
        return .black
    }

    /// The bar beside a row: red for overdue and due today, the soon colour for an exam soon, none for the rest.
    func bar(for mark: String?) -> Color {
        switch mark {
        case "overdue", "today": return urgent
        case "soon": return soon
        default: return .clear
        }
    }
}

extension Color {
    /// "#RRGGBB", or [fallback] for anything else.
    init(hex: String, fallback: Color) {
        var text = hex.trimmingCharacters(in: .whitespaces)
        if text.hasPrefix("#") {
            text.removeFirst()
        }
        guard text.count == 6, let value = UInt32(text, radix: 16) else {
            self = fallback
            return
        }
        self = Color(
            .sRGB,
            red: Double((value >> 16) & 0xFF) / 255,
            green: Double((value >> 8) & 0xFF) / 255,
            blue: Double(value & 0xFF) / 255,
            opacity: 1
        )
    }
}

extension UpNextSnapshot {
    /// Made-up rows for the widget gallery and the render test.
    static let sample = UpNextSnapshot(
        version: supportedVersion,
        today: "2026-12-08",
        title: "Up next",
        colors: SnapshotColors(background: "#000000", text: "#FFFFFF", secondaryText: "#B8B8B8", rule: "#2A2A2A", urgent: "#FF7A70", soon: "#FFFFFF", dark: true),
        rows: [
            SnapshotRow(title: "Return the library book", day: "Overdue", time: nil, due: "2026-12-01", mark: "overdue", spoken: "Return the library book, Overdue", id: 1),
            SnapshotRow(title: "Made-up lecture", day: "Today", time: "9:00 AM", due: "2026-12-08", mark: nil, spoken: "Made-up lecture, Today, 9:00 AM", id: 2),
            SnapshotRow(title: "Lab report for Chemistry", day: "Today", time: nil, due: "2026-12-08", mark: "today", spoken: "Lab report for Chemistry, Today, Due today", id: 3),
            SnapshotRow(title: "Chemistry exam", day: "Thursday", time: "1:30 PM", due: "2026-12-10", mark: "soon", spoken: "Chemistry exam, Thursday, 1:30 PM, Exam in the next 3 days", id: 4),
            SnapshotRow(title: "Water the made-up fern", day: "No date", time: nil, due: nil, mark: nil, spoken: "Water the made-up fern, No date", id: 5),
        ],
        more: 2,
        empty: "Nothing up next."
    )

    /// The same rows on Sepia, Waypoint's warm light background.
    static let sampleSepia: UpNextSnapshot = {
        var snapshot = sample
        snapshot.colors = SnapshotColors(background: "#F5EEDC", text: "#2B2118", secondaryText: "#54453A", rule: "#D8CBB0", urgent: "#A8231B", soon: "#2B2118", dark: false)
        return snapshot
    }()

    /// The day the samples were made on, so their labels stay as written.
    static var sampleDate: Date {
        SnapshotDays.parse("2026-12-08") ?? Date()
    }
}
