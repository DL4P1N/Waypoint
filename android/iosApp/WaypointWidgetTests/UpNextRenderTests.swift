import SwiftUI
import WidgetKit
import XCTest

/// The widget's face drawn to PNGs from made-up rows, for CI's screenshots, and the app's JSON read back. CI sets
/// TEST_RUNNER_WIDGET_RENDER_DIR, which reaches the test as WIDGET_RENDER_DIR; without it the PNGs go to a temporary
/// folder.
final class UpNextRenderTests: XCTestCase {
    /// The app's JSON as the shared WidgetSnapshot writes it (WidgetSnapshotTest checks the same names).
    private let appJson = """
    {"version":1,"today":"2026-12-08","title":"Up next","colors":{"background":"#F5EEDC","text":"#2B2118","secondaryText":"#54453A","rule":"#D8CBB0","urgent":"#A8231B","soon":"#2B2118","dark":false},"rows":[{"title":"Made-up essay","day":"Today","time":null,"due":"2026-12-08","mark":"today","spoken":"Made-up essay, Today, Due today"},{"title":"Made-up lecture","day":"Tomorrow","time":"9:00 AM","due":"2026-12-09","mark":null,"spoken":"Made-up lecture, Tomorrow, 9:00 AM"}],"more":0,"empty":"Nothing up next."}
    """

    func testReadsTheAppsJson() throws {
        let snapshot = try JSONDecoder().decode(UpNextSnapshot.self, from: Data(appJson.utf8))
        XCTAssertEqual(snapshot.version, UpNextSnapshot.supportedVersion)
        XCTAssertEqual(snapshot.rows.count, 2)
        XCTAssertEqual(snapshot.rows[0].mark, "today")
        XCTAssertNil(snapshot.rows[0].time)
        XCTAssertEqual(snapshot.colors.background, "#F5EEDC")
    }

    /// A check on the widget is a file the app takes in, and checking again takes it back. Needs the app group's folder.
    func testACheckIsKeptForTheAppAndTakenBack() throws {
        try XCTSkipIf(DoneChecks.folder == nil, "no app group folder here")
        let id: Int64 = 987_654_321
        if DoneChecks.isChecked(id) { DoneChecks.toggle(id) }
        DoneChecks.toggle(id)
        XCTAssertTrue(DoneChecks.isChecked(id))
        DoneChecks.toggle(id)
        XCTAssertFalse(DoneChecks.isChecked(id))
        XCTAssertFalse(DoneChecks.isChecked(nil))
    }

    func testTodayTurnsOverdueAfterMidnight() throws {
        let snapshot = try JSONDecoder().decode(UpNextSnapshot.self, from: Data(appJson.utf8))
        let nextDay = try XCTUnwrap(SnapshotDays.parse("2026-12-09"))
        let essay = ShownRow.of(snapshot.rows[0], in: snapshot, on: nextDay)
        XCTAssertEqual(essay.when, "Overdue")
        XCTAssertEqual(essay.mark, "overdue")
        let lecture = ShownRow.of(snapshot.rows[1], in: snapshot, on: nextDay)
        XCTAssertEqual(lecture.when, "Today · 9:00 AM")
        let sameDay = ShownRow.of(snapshot.rows[1], in: snapshot, on: UpNextSnapshot.sampleDate)
        XCTAssertEqual(sameDay.when, "Tomorrow · 9:00 AM")
    }

    /// The day's change is planned at any hour, not only when a reload lands in the hour before midnight.
    func testTheDayChangeIsPlannedAtAnyHour() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(identifier: "America/Chicago"))
        let afternoon = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 8, hour: 14, minute: 30)))
        let dates = UpNextProvider.entryDates(from: afternoon, calendar: calendar)
        XCTAssertEqual(dates.count, 3)
        XCTAssertEqual(dates[0], afternoon)
        let first = calendar.dateComponents([.day, .hour, .minute], from: dates[1])
        XCTAssertEqual([first.day, first.hour, first.minute], [9, 0, 1])
        let second = calendar.dateComponents([.day, .hour, .minute], from: dates[2])
        XCTAssertEqual([second.day, second.hour, second.minute], [10, 0, 1])
    }

    /// A day is read in the phone's time zone as it is now, and anything that isn't a day is left out.
    func testADayIsReadAsTheStartOfThatDayHere() throws {
        let day = try XCTUnwrap(SnapshotDays.parse("2026-12-16"))
        let read = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: day)
        XCTAssertEqual([read.year, read.month, read.day, read.hour, read.minute], [2026, 12, 16, 0, 0])
        XCTAssertNil(SnapshotDays.parse("2026-13-01"))
        XCTAssertNil(SnapshotDays.parse("soon"))
        XCTAssertNil(SnapshotDays.parse("2026-12"))
    }

    /// The app's JSON with the later days written out, as the shared WidgetSnapshot writes it now.
    private let laterJson = """
    {"version":1,"today":"2026-12-08","title":"Up next","colors":{"background":"#000000","text":"#FFFFFF","secondaryText":"#B8B8B8","rule":"#2A2A2A","urgent":"#FF7A70","soon":"#FFFFFF","dark":true},"rows":[{"title":"Made-up lecture","day":"Tomorrow","time":"9:00 AM","due":"2026-12-09","mark":null,"spoken":"Made-up lecture, Tomorrow, 9:00 AM","tomorrow":null,"dueDay":{"day":"Today","mark":null,"spoken":"Made-up lecture, Today, 9:00 AM"},"pastDue":{"day":"Overdue","mark":"overdue","spoken":"Made-up lecture, 9:00 AM, Overdue"}},{"title":"Lab report","day":"Tomorrow","time":null,"due":"2026-12-09","mark":null,"spoken":"Lab report, Tomorrow","tomorrow":null,"dueDay":{"day":"Today","mark":"today","spoken":"Lab report, Today, Due today"},"pastDue":{"day":"Overdue","mark":"overdue","spoken":"Lab report, Overdue"}}],"more":0,"empty":"Nothing up next."}
    """

    func testTheLaterDaysAreTheAppsNotGuesses() throws {
        let snapshot = try JSONDecoder().decode(UpNextSnapshot.self, from: Data(laterJson.utf8))
        let dueDay = try XCTUnwrap(SnapshotDays.parse("2026-12-09"))
        let lecture = ShownRow.of(snapshot.rows[0], in: snapshot, on: dueDay)
        XCTAssertEqual(lecture.when, "Today · 9:00 AM")
        XCTAssertNil(lecture.mark)
        XCTAssertEqual(lecture.spoken, "Made-up lecture, Today, 9:00 AM")
        let report = ShownRow.of(snapshot.rows[1], in: snapshot, on: dueDay)
        XCTAssertEqual(report.mark, "today")
        XCTAssertEqual(report.spoken, "Lab report, Today, Due today")
        let after = try XCTUnwrap(SnapshotDays.parse("2026-12-10"))
        XCTAssertEqual(ShownRow.of(snapshot.rows[0], in: snapshot, on: after).spoken, "Made-up lecture, 9:00 AM, Overdue")
        XCTAssertEqual(ShownRow.of(snapshot.rows[1], in: snapshot, on: after).mark, "overdue")
    }

    /// Calendar events, as the shared WidgetSnapshot writes them: a trip over three days, and a deadline.
    private let eventJson = """
    {"version":1,"today":"2026-12-08","title":"Up next","colors":{"background":"#000000","text":"#FFFFFF","secondaryText":"#B8B8B8","rule":"#2A2A2A","urgent":"#FF7A70","soon":"#FFFFFF","dark":true},"rows":[{"title":"Made-up trip","day":"Today","time":null,"due":"2026-12-08","mark":null,"spoken":"Made-up trip, Today","tomorrow":null,"dueDay":null,"pastDue":null,"lastDay":"2026-12-10","leaves":true},{"title":"Made-up lab report","day":"Today","time":null,"due":"2026-12-08","mark":"today","spoken":"Made-up lab report, Today, Due today","tomorrow":null,"dueDay":null,"pastDue":{"day":"Overdue","mark":"overdue","spoken":"Made-up lab report, Overdue"},"lastDay":null,"leaves":false}],"more":0,"empty":"Nothing up next."}
    """

    func testACalendarEventLeavesAfterItsLastDayAndADeadlineTurnsOverdue() throws {
        let snapshot = try JSONDecoder().decode(UpNextSnapshot.self, from: Data(eventJson.utf8))
        let last = try XCTUnwrap(SnapshotDays.parse("2026-12-10"))
        XCTAssertEqual(snapshot.rows(on: last).count, 2)
        XCTAssertEqual(ShownRow.of(snapshot.rows[0], in: snapshot, on: last).when, "Today")
        let after = try XCTUnwrap(SnapshotDays.parse("2026-12-11"))
        XCTAssertEqual(snapshot.rows(on: after).map(\.title), ["Made-up lab report"])
        XCTAssertEqual(ShownRow.of(snapshot.rows[1], in: snapshot, on: after).when, "Overdue")
    }

    @MainActor
    func testRendersTheWidget() throws {
        let folder: URL
        if let path = ProcessInfo.processInfo.environment["WIDGET_RENDER_DIR"], !path.isEmpty {
            folder = URL(fileURLWithPath: path, isDirectory: true)
        } else {
            folder = FileManager.default.temporaryDirectory.appendingPathComponent("widget-renders", isDirectory: true)
        }
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)

        let sizes: [(String, WidgetFamily, CGSize)] = [
            ("small", .systemSmall, CGSize(width: 170, height: 170)),
            ("medium", .systemMedium, CGSize(width: 364, height: 170)),
            ("lock", .accessoryRectangular, CGSize(width: 172, height: 76)),
        ]
        let looks: [(String, SnapshotLoad)] = [
            ("black", .ready(.sample)),
            ("sepia", .ready(.sampleSepia)),
            ("no-group", .noGroup),
        ]
        var written = 0
        for (lookName, load) in looks {
            for (sizeName, family, size) in sizes {
                let palette = WidgetPalette.of(load)
                let view = UpNextView(load: load, date: UpNextSnapshot.sampleDate, family: family)
                    .padding(family == .accessoryRectangular ? 0 : 16)
                    .frame(width: size.width, height: size.height)
                    .background(family == .accessoryRectangular ? Color.black : palette.background)
                    .environment(\.colorScheme, palette.dark ? .dark : .light)
                let renderer = ImageRenderer(content: view)
                renderer.scale = 3
                let image = try XCTUnwrap(renderer.uiImage, "\(lookName) \(sizeName) didn't render")
                let data = try XCTUnwrap(image.pngData())
                let file = folder.appendingPathComponent("widget-\(sizeName)-\(lookName).png")
                try data.write(to: file)
                written += 1
                print("Wrote \(file.path)")
            }
        }
        XCTAssertEqual(written, sizes.count * looks.count)
    }
}
