using System.Globalization;
using System.Text.Json.Nodes;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>
/// The morning briefing, its study window and the Sunday summary against shared/evening/summary-vectors.json, which
/// the phones run too (SummaryVectorsTest.kt). Everything in it is made up.
/// </summary>
public sealed class SummaryVectorsTests
{
    [Fact]
    public void Every_shared_case_reads_as_expected()
    {
        var root = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "evening", "summary-vectors.json")))!;
        var cases = root["cases"]!.AsArray();
        Assert.True(cases.Count >= 7, $"The shared file should hold at least 7 cases, has {cases.Count}");

        foreach (var testCase in cases.Select(node => node!))
        {
            var name = Text(testCase["name"])!;
            var now = DateTime.Parse(Text(testCase["now"])!, CultureInfo.InvariantCulture);
            var today = DateOnly.FromDateTime(now);
            var items = testCase["items"]!.AsArray().Select(node => Item(node!)).ToList();
            var meetings = testCase["classes"]!.AsArray().Select(node => node!)
                .Select(node => new ClassMeeting(Text(node["title"])!, "", [today.DayOfWeek], Time(node["start"])!.Value, Time(node["end"])!.Value, node["travel"]!.GetValue<int>(), Enum.Parse<EventType>(Text(node["type"]) ?? "Class")))
                .ToArray();
            var classes = new ClassSchedule(today, today, meetings, []);
            var shifts = testCase["shifts"]!.AsArray().Select(node => node!)
                .Select(node => new WorkShift(today.AddDays(-(node["days_ago"]?.GetValue<int>() ?? 0)), Time(node["start"])!.Value, Time(node["end"])!.Value, node["commute"]!.GetValue<int>()))
                .ToList();
            var dayEnd = today.ToDateTime(Time(testCase["day_end"]) ?? StudyWindows.DefaultDayEnd);

            var expected = testCase["expected"]!;
            Assert.Equal((name, Text(expected["briefing"])), (name, Briefing.Build(now, items, classes, testCase["safe_to_spend_cents"]?.GetValue<long>(), Text(testCase["stale_balances"]))));
            Assert.Equal((name, Text(expected["study"])), (name, StudyWindows.Find(now, items, StudyWindows.Busy(today, classes, shifts, items), dayEnd)?.Line));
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

    private static string? Text(JsonNode? node) => node?.GetValue<string>();

    private static TimeOnly? Time(JsonNode? node) => Text(node) is { } text ? TimeOnly.Parse(text, CultureInfo.InvariantCulture) : null;
}
