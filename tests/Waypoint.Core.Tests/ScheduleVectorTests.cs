using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Calendar;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in shared/calendar/tests/schedule-vectors.json: a regular schedule entry and a calendar event that
/// are the same thing count once (docs/design/general-calendar-plan.md 2.5). The phone runs the same file
/// (ScheduleVectorsTest.kt), so both give the same day.
/// </summary>
public class ScheduleVectorTests
{
    private static readonly Lazy<ScheduleVectorFile> File = new(() => JsonSerializer.Deserialize<ScheduleVectorFile>(
        System.IO.File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "calendar", "tests", "schedule-vectors.json")), GuessRules.JsonOptions)!);

    public static TheoryData<string> Cases() => [.. File.Value.Cases.Select(item => item.Id)];

    [Fact]
    public void The_file_is_well_formed()
    {
        var file = File.Value;
        Assert.Equal(1, file.Version);
        Assert.Equal(file.Cases.Count, file.Cases.Select(item => item.Id).Distinct().Count());
        Assert.True(file.Cases.Count >= 20);
        Assert.All(file.Cases, item =>
        {
            Assert.False(string.IsNullOrWhiteSpace(item.Note), item.Id);
            Assert.NotEmpty(item.Entries);
            Assert.NotEmpty(item.Days);
            Assert.Equal(item.Events.Count, item.Events.Select(found => found.Id).Distinct().Count());
        });
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public void Each_day_has_what_the_case_expects(string id)
    {
        var item = File.Value.Cases.Single(found => found.Id == id);
        var entries = item.Entries.Select(entry => new ClassMeeting(
            entry.Name,
            entry.Place ?? "",
            [.. entry.Days],
            TimeOnly.ParseExact(entry.Start, "HH:mm", CultureInfo.InvariantCulture),
            TimeOnly.ParseExact(entry.End, "HH:mm", CultureInfo.InvariantCulture),
            entry.TravelMinutes,
            entry.Type,
            entry.LeaveAlerts,
            entry.PlanNight,
            Id: entry.Id)).ToArray();
        var slots = item.Events.Select(found => new CalendarSlot(found.Id, At(found.Start), At(found.End), found.Title, found.Group, found.Place, found.Type, Gone: found.Done, Series: found.Series,
            Original: found.Original is null ? null : At(found.Original),
            LeaveMinutes: found.CalendarLeaveAlerts && found.Type != EventType.Shift ? found.CalendarTravelMinutes : 0)).ToList();
        var schedule = new ClassSchedule(DateOnly.MinValue, DateOnly.MaxValue, entries, [.. (item.NoClassDates ?? []).Select(day => DateOnly.ParseExact(day, "yyyy-MM-dd", CultureInfo.InvariantCulture))])
        {
            Calendar = (first, last) => slots.Where(slot => DateOnly.FromDateTime(slot.Start) >= first && DateOnly.FromDateTime(slot.Start) <= last).ToList(),
        };

        foreach (var day in item.Days)
        {
            var date = DateOnly.ParseExact(day.Date, "yyyy-MM-dd", CultureInfo.InvariantCulture);
            var actual = schedule.GetClasses(date).Select(occurrence => new ExpectedThing(
                (occurrence.Regular ?? occurrence.Meeting).Id,
                occurrence.CalendarEvent,
                occurrence.Meeting.Course,
                occurrence.Start.ToString("HH:mm", CultureInfo.InvariantCulture),
                occurrence.Meeting.End.ToString("HH:mm", CultureInfo.InvariantCulture),
                occurrence.Meeting.Room.Length == 0 ? null : occurrence.Meeting.Room,
                occurrence.Meeting.Type,
                LeaveMinutes(schedule, item, occurrence),
                occurrence.Meeting.PlanNight));

            Assert.Equal(day.Expect.Select(Line), actual.Select(Line));
        }
    }

    /// <summary>
    /// How long before it starts the Time to leave alert says to leave, as the alerts themselves work it out: the
    /// regular schedule's own, or the calendar's for a class or exam with Time to leave on, whichever leaves first.
    /// 0 when it gets none, or only the heads-up for one with no minutes to get there.
    /// </summary>
    private static int LeaveMinutes(ClassSchedule schedule, ScheduleCase item, ClassOccurrence occurrence)
    {
        ClassOccurrence? FromCalendar(DateTime now) => item.Events
            .Where(found => found.CalendarLeaveAlerts && found.CalendarTravelMinutes > 0 && found.Type is EventType.Class or EventType.Exam && At(found.Start) > now)
            .OrderBy(found => At(found.Start))
            .Select(found => new ClassOccurrence(
                new ClassMeeting(found.Title, found.Place ?? "", [At(found.Start).DayOfWeek], TimeOnly.FromDateTime(At(found.Start)), TimeOnly.FromDateTime(At(found.End)), found.CalendarTravelMinutes, found.Type),
                At(found.Start)))
            .FirstOrDefault();

        var alert = new ClassAlertTracker(schedule, FromCalendar).Check(occurrence.Start.AddSeconds(-1));
        return alert is not null && alert.Class.Start == occurrence.Start ? (int)(occurrence.Start - alert.LeaveAt).TotalMinutes : 0;
    }

    private static DateTime At(string local) => DateTime.ParseExact(local, "yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture);

    private static string Line(ExpectedThing thing) => JsonSerializer.Serialize(thing);

    internal sealed record ScheduleVectorFile(int Version, string TimeZone, string Note, List<ScheduleCase> Cases);

    internal sealed record ScheduleCase(string Id, string Note, List<VectorEntry> Entries, List<VectorSlot> Events, List<VectorDay> Days, List<string>? NoClassDates = null);

    internal sealed record VectorEntry(long Id, string Name, EventType Type, List<DayOfWeek> Days, string Start, string End, string? Place, int TravelMinutes, bool LeaveAlerts, bool PlanNight);

    internal sealed record VectorSlot(long Id, string Title, string? Group, string? Place, EventType Type, string Start, string End, int CalendarTravelMinutes, bool CalendarLeaveAlerts, string? Series = null, string? Original = null, bool Done = false);

    internal sealed record VectorDay(string Date, List<ExpectedThing> Expect);

    internal sealed record ExpectedThing(long Entry, long? Event, string Title, string Start, string End, string? Place, EventType Type, int LeaveMinutes, bool PlanNight);
}
