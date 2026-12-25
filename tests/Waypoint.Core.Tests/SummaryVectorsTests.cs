using System.Globalization;
using System.Text.Json.Nodes;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>
/// The morning briefing, its study window and the Sunday summary against shared/evening/summary-vectors.json, which
/// the phones run too (SummaryVectorsTest.kt). Everything in it is made up. A case's calendar events are stored in a
/// real database and read back with GetOpenItems, so which of them the summaries list is the PC's own rule, and the
/// schedule reads the same database's events as it does in the app, for the study window's busy time.
/// </summary>
public sealed class SummaryVectorsTests
{
    [Fact]
    public void Every_shared_case_reads_as_expected()
    {
        var root = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "evening", "summary-vectors.json")))!;
        var cases = root["cases"]!.AsArray();
        Assert.True(cases.Count >= 7, $"The shared file should hold at least 7 cases, has {cases.Count}");
        Assert.True(cases.Count(node => node!["calendar"] is not null) >= 3, "The shared file should hold at least 3 cases with calendar events");

        foreach (var testCase in cases.Select(node => node!))
        {
            var name = Text(testCase["name"])!;
            var now = DateTime.Parse(Text(testCase["now"])!, CultureInfo.InvariantCulture);
            var today = DateOnly.FromDateTime(now);
            var (calendarItems, slots) = Calendar(testCase["calendar"]?.AsArray(), now);
            var items = ItemGroups.InDueOrder(testCase["items"]!.AsArray().Select(node => Item(node!)).Concat(calendarItems));
            var meetings = testCase["classes"]!.AsArray().Select(node => node!)
                .Select(node => new ClassMeeting(Text(node["title"])!, "", [today.DayOfWeek], Time(node["start"])!.Value, Time(node["end"])!.Value, node["travel"]!.GetValue<int>(), Enum.Parse<EventType>(Text(node["type"]) ?? "Class")))
                .ToArray();
            var classes = new ClassSchedule(today, today, meetings, []);
            var withCalendar = new ClassSchedule(today, today, meetings, [])
            {
                Calendar = (first, last) => slots.Where(slot => DateOnly.FromDateTime(slot.Start) >= first && DateOnly.FromDateTime(slot.Start) <= last).ToList(),
            };
            var shifts = testCase["shifts"]!.AsArray().Select(node => node!)
                .Select(node => new WorkShift(today.AddDays(-(node["days_ago"]?.GetValue<int>() ?? 0)), Time(node["start"])!.Value, Time(node["end"])!.Value, node["commute"]!.GetValue<int>()))
                .ToList();
            var dayEnd = today.ToDateTime(Time(testCase["day_end"]) ?? StudyWindows.DefaultDayEnd);

            var expected = testCase["expected"]!;
            var briefing = Briefing.Build(now, items, classes, testCase["safe_to_spend_cents"]?.GetValue<long>(), Text(testCase["stale_balances"]));
            Assert.True(Text(expected["briefing"]) == briefing, $"{name}: the briefing reads\n{briefing}");
            if (expected.AsObject().ContainsKey("study"))
            {
                Assert.Equal((name, Text(expected["study"])), (name, StudyWindows.Find(now, items, StudyWindows.Busy(today, withCalendar, shifts, items), dayEnd)?.Line));
            }

            Assert.Equal((name, Text(expected["week"])), (name, Briefing.BuildWeek(now, items)));
        }
    }

    private static StoredItem Item(JsonNode node)
    {
        var due = DateOnly.Parse(Text(node["due"])!, CultureInfo.InvariantCulture);
        var at = Time(node["time"]) is { } time ? new DateTimeOffset(due.ToDateTime(time)) : (DateTimeOffset?)null;
        var parent = node["parent"] is { } id ? $"#{id.GetValue<long>()}" : null;
        return new StoredItem(node["id"]!.GetValue<long>(), Enum.Parse<ItemKind>(Text(node["kind"])!), Text(node["title"])!, due, null, false, DueAt: at, ParentRef: parent);
    }

    /// <summary>
    /// A case's calendar events as the open items list them on the case's day, and as the schedule reads them, both from
    /// a database that holds only them.
    /// </summary>
    private static (IReadOnlyList<StoredItem> Items, IReadOnlyList<CalendarSlot> Slots) Calendar(JsonArray? events, DateTime now)
    {
        if (events is null)
        {
            return ([], []);
        }

        var folder = Path.Combine(Path.GetTempPath(), $"waypoint-summary-vectors-{Guid.NewGuid()}");
        Directory.CreateDirectory(folder);
        try
        {
            var database = new WaypointDatabase(Path.Combine(folder, "waypoint.db"));
            var today = DateOnly.FromDateTime(now);
            var calendar = database.AddCalendar("Made-up calendar", "", EventType.Event, now);
            var typed = events.Select((node, index) => Occurrence(node!, index)).ToList();
            foreach (var one in typed)
            {
                // The case's type is the one in use, so it's saved as the user's pick for the series: a read works the
                // types out again, and without a pick a work shift is never taken from a guess and nothing is hidden.
                database.SaveTypeRule(calendar, new TypeRule(TypeRuleScope.Series, one.Occurrence.Uid, one.Type, one.Hidden), now);
            }

            database.ReplaceCalendarEvents(calendar, typed, CalendarWindow.Everything(now));
            foreach (var done in events.Where(node => node!["done"]?.GetValue<bool>() == true))
            {
                database.SetDone(database.GetOpenItems(today).Single(item => item.Title == Text(done!["title"])), true);
            }

            return (database.GetOpenItems(today), database.GetCalendarSlots(today.AddDays(-120), today.AddDays(120)));
        }
        finally
        {
            TempFolders.Delete(folder);
        }
    }

    /// <summary>A timed event has a start and an end; an all-day one has neither, and ends the day after its last day.</summary>
    private static TypedOccurrence Occurrence(JsonNode node, int index)
    {
        var date = DateOnly.Parse(Text(node["date"])!, CultureInfo.InvariantCulture);
        DateTimeOffset? At(string key) => Time(node[key]) is { } time ? new DateTimeOffset(date.ToDateTime(time)) : null;
        var start = At("start");
        var last = Text(node["last"]) is { } text ? DateOnly.Parse(text, CultureInfo.InvariantCulture) : date;
        var type = Enum.Parse<EventType>(Text(node["type"])!);
        var title = Text(node["title"])!;
        return new TypedOccurrence(
            new CalendarOccurrence($"made-up-{index + 1}", "", title, title, null, start is null, date, start, start is null ? last.AddDays(1) : null, At("end"), null, null, false, null),
            type,
            type,
            100,
            TypeSource.User,
            node["hidden"]?.GetValue<bool>() == true);
    }

    private static string? Text(JsonNode? node) => node?.GetValue<string>();

    private static TimeOnly? Time(JsonNode? node) => Text(node) is { } text ? TimeOnly.Parse(text, CultureInfo.InvariantCulture) : null;
}
