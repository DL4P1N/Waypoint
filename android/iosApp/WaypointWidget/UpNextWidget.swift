import SwiftUI
import WidgetKit

struct UpNextEntry: TimelineEntry {
    let date: Date
    let load: SnapshotLoad
}

/// Reads the rows the app last wrote. The app asks WidgetKit to reload whenever they change; between those, the
/// widget looks again every hour, and once just after midnight so Today moves to Overdue on time.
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
        var entries = [UpNextEntry(date: now, load: load)]
        let nextHour = now.addingTimeInterval(60 * 60)
        if let tomorrow = Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: now)) {
            let afterMidnight = tomorrow.addingTimeInterval(60)
            if afterMidnight < nextHour {
                entries.append(UpNextEntry(date: afterMidnight, load: load))
            }
        }
        completion(Timeline(entries: entries, policy: .after(nextHour)))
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
