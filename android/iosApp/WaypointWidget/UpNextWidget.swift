import SwiftUI
import WidgetKit

struct UpNextEntry: TimelineEntry {
    let date: Date
    let load: SnapshotLoad
}

/// Reads the rows the app last wrote. The app asks WidgetKit to reload whenever they change; between those, the
/// widget looks again every hour, and draws again just after each of the next two midnights so Today moves to
/// Overdue on time, even when iOS skips or delays the hourly look.
struct UpNextProvider: TimelineProvider {
    func placeholder(in context: Context) -> UpNextEntry {
        UpNextEntry(date: Date(), load: .ready(.sample))
    }

    func getSnapshot(in context: Context, completion: @escaping (UpNextEntry) -> Void) {
        let load = SnapshotStore.load()
        // The widget gallery shows made-up rows until the app has written real ones.
        if context.isPreview, case .ready = load {
            completion(UpNextEntry(date: Date(), load: load))
        } else if context.isPreview {
            completion(UpNextEntry(date: UpNextSnapshot.sampleDate, load: .ready(.sample)))
        } else {
            completion(UpNextEntry(date: Date(), load: load))
        }
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<UpNextEntry>) -> Void) {
        let now = Date()
        let load = SnapshotStore.load()
        let entries = Self.entryDates(from: now, calendar: Calendar.current).map { UpNextEntry(date: $0, load: load) }
        // With no rows to read yet (the app hasn't written them, or the phone hasn't been unlocked since it
        // started), it looks again sooner.
        let wait: TimeInterval = load == .noSnapshot ? 15 * 60 : 60 * 60
        completion(Timeline(entries: entries, policy: .after(now.addingTimeInterval(wait))))
    }

    /// When the widget draws without being asked: now, then a minute past each of the next two midnights.
    static func entryDates(from now: Date, calendar: Calendar) -> [Date] {
        var dates = [now]
        let today = calendar.startOfDay(for: now)
        for days in 1...2 {
            if let midnight = calendar.date(byAdding: .day, value: days, to: today) {
                dates.append(midnight.addingTimeInterval(60))
            }
        }
        return dates
    }
}

struct UpNextEntryView: View {
    @Environment(\.widgetFamily) private var family
    let entry: UpNextEntry

    var body: some View {
        UpNextView(load: entry.load, date: entry.date, family: family)
    }
}

/// To do's Up next on the home screen and the lock screen. Tapping it opens Waypoint; on iOS 17 and later a row's
/// box on the home screen checks it off instead (DoneChecks).
struct UpNextWidget: Widget {
    static let kind = "UpNext"

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: Self.kind, provider: UpNextProvider()) { entry in
            UpNextEntryView(entry: entry)
        }
        .configurationDisplayName("Up next")
        .description("What's next on To do, with anything overdue marked.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular])
    }
}
