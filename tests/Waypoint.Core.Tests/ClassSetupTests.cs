using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>The regular schedule: the classes of settings.json and the Settings page move into it once, and entries saved there are used without a restart.</summary>
public sealed class ClassSetupTests : IDisposable
{
    private static readonly ClassMeeting FileClass = new("CS 220", "Room 1", [DayOfWeek.Tuesday, DayOfWeek.Thursday], new TimeOnly(9, 0), new TimeOnly(10, 20), 10);
    private static readonly ClassMeeting PageClass = new("MATH 140", "Room 2", [DayOfWeek.Monday, DayOfWeek.Wednesday], new TimeOnly(13, 0), new TimeOnly(14, 20), 15);

    private static readonly ClassSchedule FileSchedule = new(
        new DateOnly(2026, 9, 14),
        new DateOnly(2026, 12, 18),
        [FileClass],
        [new DateOnly(2026, 10, 16)],
        20);

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-classes-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;

    public ClassSetupTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        for (var attempt = 0; ; attempt++)
        {
            SqliteConnection.ClearAllPools();
            try
            {
                Directory.Delete(_folder, recursive: true);
                return;
            }
            catch (IOException) when (attempt < 50)
            {
                Thread.Sleep(100);
            }
        }
    }

    private sealed class NeverSorts : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }

    private sealed class NoPlans : INudgePlanner
    {
        public Task<IReadOnlyList<EventNudges>?> PlanAsync(IReadOnlyList<StoredItem> events, DateTime now, ClassSchedule? schedule, CancellationToken cancellationToken = default) =>
            Task.FromResult<IReadOnlyList<EventNudges>?>([]);
    }

    private sealed class NoTokens : ITokenStore
    {
        public string? Load() => null;

        public void Save(string token)
        {
        }
    }

    private sealed class CountingHost : IWorkerHost
    {
        public int Changes { get; private set; }

        public void ShowNotice(string title, string text)
        {
        }

        public void ShowReminder(DueReminder reminder, Action closed)
        {
        }

        public void ShowWeeklyReset(string text)
        {
        }

        public void Changed() => Changes++;

        public void Post(Action action) => action();
    }

    private WaypointWorker Worker(ClassSchedule? file, CountingHost? host = null) =>
        new(_database, new WaypointSettings(Schedule: file), _folder, host ?? new CountingHost(), exception => throw exception, new WorkerParts(
            _ => new NoTokens(),
            Http: () => throw new InvalidOperationException("No network in tests"),
            CaptureSorter: new NeverSorts(),
            NudgePlanner: new NoPlans(),
            ConnectGateway: false));

    [Fact]
    public void The_files_classes_move_into_the_regular_schedule_on_first_start()
    {
        var worker = Worker(FileSchedule);

        var entry = Assert.Single(worker.GetRegularSchedule());
        Assert.Equal("CS 220", entry.Course);
        Assert.Equal(EventType.Class, entry.Type);
        Assert.Equal(new DateOnly(2026, 9, 14), entry.StartsOn);
        Assert.Equal(new DateOnly(2026, 12, 18), entry.EndsOn);
        Assert.Equal([new DateOnly(2026, 10, 16)], entry.SkipDates!);
        Assert.Equal(["CS 220"], _database.ScheduleCourses);
        Assert.Equal(20, worker.Schedule.FirstWarningMinutes);
        Assert.Empty(worker.Schedule.GetClasses(new DateOnly(2026, 10, 16)));
        Assert.Single(worker.Schedule.GetClasses(new DateOnly(2026, 10, 15)));
        Assert.Empty(worker.Schedule.GetClasses(new DateOnly(2026, 12, 22)));
    }

    [Fact]
    public void With_no_classes_anywhere_there_is_still_a_schedule_to_change()
    {
        var worker = Worker(null);

        Assert.Empty(worker.Schedule.Meetings);
        Assert.Null(worker.Schedule.GetNextClass(new DateTime(2026, 11, 10, 8, 0, 0)));
        Assert.Empty(worker.GetRegularSchedule());
    }

    [Fact]
    public void Saved_entries_are_used_in_place_straight_away_and_after_a_restart()
    {
        var host = new CountingHost();
        var worker = Worker(FileSchedule, host);
        var running = worker.Schedule;

        var reply = worker.SaveRegularEntry(PageClass);

        Assert.True(reply.Ok);
        Assert.Equal("Saved. Waypoint uses these 2 straight away.", reply.Text);
        Assert.Same(running, worker.Schedule);
        Assert.Equal(["CS 220", "MATH 140"], running.Meetings.Select(meeting => meeting.Course));
        Assert.Equal(new DateTime(2026, 11, 11, 13, 0, 0), running.GetNextClass(new DateTime(2026, 11, 10, 12, 0, 0))!.Start);
        Assert.Contains("MATH 140", _database.ScheduleCourses);
        Assert.Equal(1, host.Changes);

        var restarted = Worker(FileSchedule);
        Assert.Equal(["CS 220", "MATH 140"], restarted.Schedule.Meetings.Select(meeting => meeting.Course));
    }

    [Fact]
    public void Deleting_an_entry_keeps_it_gone_over_the_file_and_undo_brings_it_back()
    {
        var worker = Worker(FileSchedule);
        var id = Assert.Single(worker.GetRegularSchedule()).Id;

        Assert.Equal("Deleted CS 220", worker.RemoveRegularEntry(id).Text);
        Assert.Empty(worker.Schedule.Meetings);
        Assert.Empty(Worker(FileSchedule).Schedule.Meetings);

        Assert.True(worker.RestoreRegularEntry(id).Ok);
        Assert.Single(worker.Schedule.Meetings);
    }

    [Fact]
    public void A_shift_is_not_a_group_and_never_gets_time_to_leave()
    {
        var worker = Worker(null);

        worker.SaveRegularEntry(new ClassMeeting("Front desk", "", [DayOfWeek.Saturday], new TimeOnly(16, 0), new TimeOnly(22, 0), 20, EventType.Shift));

        var shift = Assert.Single(worker.GetRegularSchedule());
        Assert.False(shift.LeaveAlerts);
        Assert.Empty(_database.ScheduleCourses);
        Assert.Null(worker.Schedule.GetNextClass(new DateTime(2026, 11, 10, 12, 0, 0), meeting => meeting.GetsLeaveAlerts));
    }

    [Theory]
    [InlineData("", "Give it a name, like CS 101 or Soccer practice.")]
    [InlineData("no days", "Pick the days no days happens.")]
    [InlineData("backwards", "backwards has to end after it starts.")]
    [InlineData("far", "Minutes to get there has to be between 0 and 240.")]
    [InlineData("dates", "The last day has to come after the first day.")]
    public void An_entry_that_cant_be_used_is_turned_down_and_nothing_changes(string name, string problem)
    {
        var worker = Worker(FileSchedule);
        var meeting = name switch
        {
            "no days" => PageClass with { Course = name, Days = [] },
            "backwards" => PageClass with { Course = name, End = new TimeOnly(12, 0) },
            "far" => PageClass with { Course = name, TravelMinutes = 500 },
            "dates" => PageClass with { Course = name, StartsOn = new DateOnly(2026, 12, 1), EndsOn = new DateOnly(2026, 8, 1) },
            _ => PageClass with { Course = name },
        };

        var reply = worker.SaveRegularEntry(meeting);

        Assert.False(reply.Ok);
        Assert.Equal(problem, reply.Text);
        Assert.Equal(["CS 220"], worker.Schedule.Meetings.Select(entry => entry.Course));
    }

    [Fact]
    public void Saved_entries_are_tidied()
    {
        var worker = Worker(null);

        worker.SaveRegularEntry(PageClass with { Course = "  MATH 140 ", Room = " Room 2 ", Days = [DayOfWeek.Wednesday, DayOfWeek.Monday, DayOfWeek.Monday] });

        var saved = Assert.Single(worker.Schedule.Meetings);
        Assert.Equal("MATH 140", saved.Course);
        Assert.Equal("Room 2", saved.Room);
        Assert.Equal([DayOfWeek.Monday, DayOfWeek.Wednesday], saved.Days);
    }

    [Fact]
    public void Settings_json_still_loads_and_with_still_copies()
    {
        var settings = WaypointSettings.Parse("""
            { "schedule": { "termStart": "2026-09-14", "termEnd": "2026-12-18", "firstWarningMinutes": 5,
              "meetings": [ { "course": "CS 220", "room": "Room 1", "days": ["Tuesday"], "start": "09:00", "end": "10:20" } ] } }
            """);

        var schedule = settings.Schedule!;
        Assert.Equal(5, schedule.FirstWarningMinutes);
        Assert.Empty(schedule.NoClassDates);
        var holiday = schedule with { NoClassDates = [new DateOnly(2026, 11, 3)] };
        Assert.Empty(holiday.GetClasses(new DateOnly(2026, 11, 3)));
        Assert.Single(schedule.GetClasses(new DateOnly(2026, 11, 3)));
    }
}
