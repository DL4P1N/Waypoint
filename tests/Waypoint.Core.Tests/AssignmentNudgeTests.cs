using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>Deadline reminders while the AI that plans them is failing.</summary>
public sealed class AssignmentNudgeTests : IDisposable
{
    private static readonly DateTime Start = new(2026, 11, 4, 10, 0, 0);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-nudges-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public AssignmentNudgeTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class Planner : INudgePlanner
    {
        public Func<IReadOnlyList<StoredItem>, IReadOnlyList<EventNudges>?> Plan { get; set; } = _ => throw new InvalidOperationException("Not logged in. Please run /login");

        public Task<IReadOnlyList<EventNudges>?> PlanAsync(IReadOnlyList<StoredItem> events, DateTime now, ClassSchedule? schedule, CancellationToken cancellationToken = default) =>
            Task.FromResult(Plan(events));
    }

    private void Read(params (string Title, DateOnly Due)[] events) =>
        _database.ReplaceCalendarEvents(events.Select(item => new CalendarEvent(item.Title, item.Title, "CS 101", item.Due, null)).ToList());

    [Fact]
    public async Task A_deadline_gets_the_evening_before_while_planning_fails()
    {
        Read(("Essay 2", new DateOnly(2026, 11, 5)));
        var nudges = new AssignmentNudges(_database, new Planner());

        await nudges.PlanAsync(Start);

        Assert.NotNull(nudges.LastError);
        Assert.Empty(_database.GetDueReminders(new DateTime(2026, 11, 4, 18, 59, 0)));
        Assert.Equal("Essay 2", _database.GetDueReminders(new DateTime(2026, 11, 4, 19, 0, 0)).Single().Item.Title);
    }

    [Fact]
    public async Task Failing_every_hour_leaves_one_reminder_and_a_later_plan_replaces_it()
    {
        (string, DateOnly)[] events = [("Essay 2", new DateOnly(2026, 11, 8))];
        var planner = new Planner();
        var nudges = new AssignmentNudges(_database, planner);
        for (var hour = 0; hour < 3; hour++)
        {
            Read(events);
            await nudges.PlanAsync(Start.AddHours(hour));
            await nudges.PlanAsync(Start.AddHours(hour));
        }

        var evening = new DateTime(2026, 11, 7, 19, 0, 0);
        Assert.Single(_database.GetDueReminders(evening));

        var at = new DateTime(2026, 11, 6, 15, 0, 0);
        planner.Plan = found => [new EventNudges(found.Single().Id, [new PlannedReminder(at, "Start the outline")])];
        await nudges.PlanAsync(Start.AddHours(4));

        Assert.Equal("Start the outline", _database.GetDueReminders(evening).Single().Message);
        Assert.Null(nudges.LastError);
    }

    [Fact]
    public async Task A_snoozed_stand_in_rings_again_after_the_calendar_is_read()
    {
        Read(("Essay 2", new DateOnly(2026, 11, 5)));
        await new AssignmentNudges(_database, new Planner()).PlanAsync(Start);
        var evening = new DateTime(2026, 11, 4, 19, 0, 0);
        _database.SnoozeReminder(_database.GetDueReminders(evening).Single(), evening.AddMinutes(30), followUp: true);

        Read(("Essay 2", new DateOnly(2026, 11, 5)), ("Lab 3", new DateOnly(2026, 11, 20)));

        Assert.Equal("Essay 2", _database.GetDueReminders(evening.AddMinutes(30)).Single().Item.Title);

        // Another day has its own evening before, so the one asked for about the old day goes.
        Read(("Essay 2", new DateOnly(2026, 11, 12)), ("Lab 3", new DateOnly(2026, 11, 20)));

        Assert.Empty(_database.GetDueReminders(evening.AddMinutes(30)));
    }

    [Fact]
    public async Task A_deadline_past_the_ones_planned_in_one_go_gets_it_too()
    {
        Read(Enumerable.Range(1, 12).Select(number => ($"Reading {number}", new DateOnly(2026, 11, 5))).ToArray());

        await new AssignmentNudges(_database, new Planner()).PlanAsync(Start);

        Assert.Equal(12, _database.GetDueReminders(new DateTime(2026, 11, 4, 19, 0, 0)).Count);
    }
}
