import AppIntents
import CoreText
import SwiftUI
import WidgetKit

/// The Up next widget's face, in Waypoint's look (docs/design/look.md): the picked background, the page's text colour for
/// titles and its secondary one for times, a 3 pt bar beside a marked row (red for overdue and due today, the soon
/// colour for an exam soon), no rounded shapes of its own, and Selawik. The home screen rounds the widget's outer
/// corners itself; nothing inside is rounded.
struct UpNextView: View {
    let load: SnapshotLoad
    let date: Date
    let family: WidgetFamily

    var body: some View {
        switch family {
        case .accessoryRectangular:
            LockScreenUpNext(load: load, date: date)
        default:
            HomeScreenUpNext(load: load, date: date, oneLineRows: family != .systemSmall, maxRows: family == .systemSmall ? 3 : 4)
        }
    }
}

private struct HomeScreenUpNext: View {
    let load: SnapshotLoad
    let date: Date
    /// The medium widget is wider, so a row's time goes beside its title and one more row fits.
    let oneLineRows: Bool
    let maxRows: Int

    var body: some View {
        let palette = WidgetPalette.of(load)
        VStack(alignment: .leading, spacing: 0) {
            Text(title)
                .font(WidgetFonts.font(15))
                .foregroundColor(palette.text)
                .lineLimit(1)
                .padding(.bottom, 3)
            Rectangle()
                .fill(palette.rule)
                .frame(height: 1)
            content(palette)
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .upNextBackground(palette.background)
    }

    private var title: String {
        if case let .ready(snapshot) = load {
            return snapshot.title
        }
        return "Up next"
    }

    @ViewBuilder
    private func content(_ palette: WidgetPalette) -> some View {
        switch load {
        case let .ready(snapshot) where !snapshot.rows(on: date).isEmpty:
            let shown = snapshot.rows(on: date)
            let rows = shown.prefix(maxRows).map { ShownRow.of($0, in: snapshot, on: date) }
            let left = shown.count - rows.count + snapshot.more
            VStack(alignment: .leading, spacing: oneLineRows ? 4 : 3) {
                ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
                    RowView(row: row, palette: palette, oneLine: oneLineRows)
                }
                // The small widget has no room left for this line.
                if left > 0 && oneLineRows {
                    Text("\(left) more on To do")
                        .font(WidgetFonts.font(12))
                        .foregroundColor(palette.secondary)
                        .lineLimit(1)
                        .padding(.leading, 9)
                }
            }
            .padding(.top, 6)
        case let .ready(snapshot):
            Message(text: snapshot.empty, detail: nil, palette: palette)
        case .noSnapshot:
            Message(text: "Open Waypoint", detail: "Up next shows here once the app has opened.", palette: palette)
        case .noGroup:
            Message(text: "Open Waypoint", detail: "This install can't share Up next with widgets.", palette: palette)
        }
    }
}

private struct RowView: View {
    let row: ShownRow
    let palette: WidgetPalette
    let oneLine: Bool

    var body: some View {
        HStack(alignment: .center, spacing: 6) {
            Rectangle()
                .fill(palette.bar(for: row.mark))
                .frame(width: 3, height: oneLine ? 16 : 28)
            // A box to check the row off, where a widget can have buttons. The rest of the widget still opens Waypoint.
            if let id = row.id {
                if #available(iOS 17.0, *) {
                    Button(intent: ToggleDoneIntent(item: Int(id))) {
                        Rectangle()
                            .strokeBorder(palette.secondary, lineWidth: 1.5)
                            .background(row.checked ? palette.secondary : Color.clear)
                            .frame(width: 14, height: 14)
                            .frame(width: 22, height: oneLine ? 16 : 28)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(row.checked ? "Not done: \(row.title)" : "Done: \(row.title)")
                }
            }
            words
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(row.checked ? "\(row.spoken), checked off" : row.spoken)
        }
    }

    @ViewBuilder
    private var words: some View {
        let marked = row.mark != nil
        HStack(alignment: .center, spacing: 0) {
            if oneLine {
                Text(row.title)
                    .font(WidgetFonts.font(14, semibold: marked))
                    .strikethrough(row.checked)
                    .foregroundColor(row.checked ? palette.secondary : palette.text)
                    .lineLimit(1)
                Spacer(minLength: 6)
                if !row.when.isEmpty {
                    Text(row.when)
                        .font(WidgetFonts.font(12))
                        .foregroundColor(palette.secondary)
                        .lineLimit(1)
                        .layoutPriority(1)
                }
            } else {
                VStack(alignment: .leading, spacing: 0) {
                    Text(row.title)
                        .font(WidgetFonts.font(14, semibold: marked))
                        .strikethrough(row.checked)
                        .foregroundColor(row.checked ? palette.secondary : palette.text)
                        .lineLimit(1)
                    if !row.when.isEmpty {
                        Text(row.when)
                            .font(WidgetFonts.font(12))
                            .foregroundColor(palette.secondary)
                            .lineLimit(1)
                    }
                }
            }
        }
    }
}

private struct Message: View {
    let text: String
    let detail: String?
    let palette: WidgetPalette

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(text)
                .font(WidgetFonts.font(14))
                .foregroundColor(palette.text)
            if let detail {
                Text(detail)
                    .font(WidgetFonts.font(12))
                    .foregroundColor(palette.secondary)
            }
        }
        .padding(.top, 8)
    }
}

/// The lock screen's rectangle: the system tints it, so only the words and the bars show.
private struct LockScreenUpNext: View {
    let load: SnapshotLoad
    let date: Date

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text("Up next")
                .font(WidgetFonts.font(13, semibold: true))
                .widgetAccentable()
            switch load {
            case let .ready(snapshot) where !snapshot.rows(on: date).isEmpty:
                ForEach(Array(snapshot.rows(on: date).prefix(2).enumerated()), id: \.offset) { _, item in
                    let row = ShownRow.of(item, in: snapshot, on: date)
                    HStack(spacing: 4) {
                        Rectangle()
                            .fill(row.mark == nil ? Color.clear : Color.primary)
                            .frame(width: 2, height: 14)
                        Text(row.title)
                            .font(WidgetFonts.font(13))
                            .lineLimit(1)
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(row.spoken)
                }
            case let .ready(snapshot):
                Text(snapshot.empty)
                    .font(WidgetFonts.font(13))
            default:
                Text("Open Waypoint")
                    .font(WidgetFonts.font(13))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        // The lock screen's rectangle has no room to give away: the margin is for the home screen.
        .upNextBackground(.clear, margin: 0)
    }
}

extension View {
    /// The widget's background: WidgetKit's container background from iOS 17 (which also keeps the system's margins),
    /// or a plain fill with Waypoint's own margin on iOS 16.
    @ViewBuilder
    func upNextBackground(_ color: Color, margin: CGFloat = 14) -> some View {
        if #available(iOS 17.0, *) {
            self.containerBackground(color, for: .widget)
        } else {
            self.padding(margin).background(color)
        }
    }
}

/// Selawik, Waypoint's typeface, from the widget's own copy of the app's font files; the system font if they're
/// missing.
enum WidgetFonts {
    private final class BundleToken {}

    private static let regular: String? = register("selawik_regular")
    private static let semibold: String? = register("selawik_semibold")

    static func font(_ size: CGFloat, semibold isSemibold: Bool = false) -> Font {
        if let name = isSemibold ? semibold : regular {
            // A fixed size: the rows are fitted to the widget, and at a larger iOS text size the last ones were cut.
            return .custom(name, fixedSize: size)
        }
        return .system(size: size, weight: isSemibold ? .semibold : .regular)
    }

    /// Registers the font file for this process and gives its PostScript name.
    private static func register(_ file: String) -> String? {
        guard let url = Bundle(for: BundleToken.self).url(forResource: file, withExtension: "ttf") else { return nil }
        _ = CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
        guard let descriptors = CTFontManagerCreateFontDescriptorsFromURL(url as CFURL) as? [CTFontDescriptor],
              let first = descriptors.first
        else { return nil }
        return CTFontDescriptorCopyAttribute(first, kCTFontNameAttribute) as? String
    }
}
