using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// "What is this?", Hide this series, Also for N like it, Check these, Hidden and each calendar's own settings
/// (docs/design/general-calendar-plan.md 2.4, 3.4), with a fake calendar and made-up events only.
/// </summary>
public sealed class CalendarCorrectionsTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly DateTime _day = DateTime.Today.AddDays(3);

    public CalendarCorrectionsTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class FakeCalendar(Func<string> body) : HttpMessageHandler
    {
        public int Reads { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Reads++;
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body()) });
        }
    }

    /// <summary>The notes are read by people who travel to work too, so they say what happens and don't guess why.</summary>
    [Fact]
    public void The_notes_about_work_shifts_dont_assume_the_person_works_from_home()
    {
        foreach (var note in new[] { CorrectionWords.OptionsNote, Waypoint.Core.Schedule.RegularSchedule.WorkNote })
        {
            Assert.DoesNotContain("from home", note, StringComparison.OrdinalIgnoreCase);
            Assert.Contains("Work shifts get no", note);
        }
    }

    private static string Timed(string uid, string title, DateTime start, DateTime end, string extra = "") =>
        $"BEGIN:VEVENT\r\nDTSTART:{start.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nDTEND:{end.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nUID:{uid}\r\nSUMMARY:{title}\r\n{extra}END:VEVENT\r\n";

    /// <summary>A made-up family calendar: two book clubs (unsure guesses), a quiz and a party.</summary>
    private string Feed() => "BEGIN:VCALENDAR\r\n"
        + Timed("club-1", "Book club 1", _day.AddHours(19), _day.AddHours(20))
        + Timed("club-2", "Book club 2", _day.AddDays(1).AddHours(19), _day.AddDays(1).AddHours(20))
        + Timed("club-3", "Book club 3", _day.AddDays(2).AddHours(19), _day.AddDays(2).AddHours(20))
        + Timed("party", "Made up birthday party", _day.AddHours(12), _day.AddHours(14))
        + "END:VCALENDAR\r\n";

    private async Task<(CalendarLinkSync Sync, long Id, FakeCalendar Fake)> Read(EventType? usually = null)
    {
        var id = _database.AddCalendar("Made up family", "https://example.test/made-up.ics", usually, DateTime.Now);
        var fake = new FakeCalendar(Feed);
        var sync = new CalendarLinkSync(new HttpClient(fake), _database, readTime: TestLimits.CalendarRead);
        await sync.RefreshAsync(id);
        return (sync, id, fake);
    }

    private long EventId(string uid) => Scalar($"SELECT id FROM calendar_events WHERE event_uid = '{uid}'");

    private string Text(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return command.ExecuteScalar()?.ToString() ?? "";
    }

    private long Scalar(string sql) => long.Parse(Text(sql), System.Globalization.CultureInfo.InvariantCulture);

    [Fact]
    public async Task Unsure_series_are_listed_to_check_once_each()
    {
        await Read();

        var unsure = _database.GetUnsureSeries(DateOnly.FromDateTime(DateTime.Today));

        Assert.Equal(["Book club 1", "Book club 2", "Book club 3"], unsure.Select(series => series.Title));
        Assert.All(unsure, series => Assert.Equal("Made up family", series.CalendarName));
        Assert.Equal("Book club 1 · Made up family · maybe Event", CorrectionWords.CheckLine(unsure[0].Title, unsure[0].CalendarName, unsure[0].Guess));
        Assert.Equal("Check these · 3", CorrectionWords.CheckTheseTitle(unsure.Count));
    }

    [Fact]
    public async Task A_pick_types_the_series_at_once_sticks_across_a_read_and_offers_the_ones_like_it()
    {
        var (sync, id, _) = await Read();

        var correction = _database.CorrectSeries(EventId("club-1"), EventType.Appointment, hide: false, DateTime.Now)!;

        Assert.Equal(2, correction.LikeIt);
        Assert.Equal("Every 'Book club 1' is an appointment now.", CorrectionWords.Corrected(correction.Title, EventType.Appointment));
        Assert.Equal("Appointment|user|", Text("SELECT type || '|' || type_source || '|' FROM calendar_events WHERE event_uid = 'club-1'"));
        Assert.Equal(2, _database.GetUnsureSeries(DateOnly.FromDateTime(DateTime.Today)).Count);

        await sync.RefreshAsync(id);
        Assert.Equal("Appointment", Text("SELECT type FROM calendar_events WHERE event_uid = 'club-1'"));

        var likeIt = _database.CorrectLikeIt(correction, DateTime.Now);
        Assert.Equal("2 more like it are appointments now.", CorrectionWords.LikeIt(correction.LikeIt, EventType.Appointment));
        Assert.Equal(3, Scalar("SELECT COUNT(*) FROM calendar_events WHERE type = 'Appointment'"));
        Assert.Empty(_database.GetUnsureSeries(DateOnly.FromDateTime(DateTime.Today)));
        Assert.Equal("book club #", Text("SELECT key FROM calendar_type_rules WHERE scope = 'title'"));

        _database.UndoCorrection(likeIt, DateTime.Now);
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_events WHERE type = 'Appointment'"));
        _database.UndoCorrection(correction, DateTime.Now);
        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM calendar_events WHERE type = 'Appointment'"));
        Assert.Equal(3, _database.GetUnsureSeries(DateOnly.FromDateTime(DateTime.Today)).Count);
        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM calendar_type_rules WHERE removed_at IS NULL"));
    }

    [Fact]
    public async Task Hiding_a_series_takes_it_off_every_page_until_shown_again()
    {
        var (sync, id, _) = await Read();

        var correction = _database.CorrectSeries(EventId("party"), null, hide: true, DateTime.Now)!;

        Assert.Equal(0, correction.LikeIt);
        Assert.Equal("Hid every 'Made up birthday party'.", CorrectionWords.Hid(correction.Title));
        Assert.DoesNotContain(_database.GetCalendarWeek(DateOnly.FromDateTime(_day), DateOnly.FromDateTime(_day)), item => item.Title == "Made up birthday party");
        await sync.RefreshAsync(id);
        Assert.Equal(1, Scalar("SELECT hidden FROM calendar_events WHERE event_uid = 'party'"));

        var hidden = Assert.Single(_database.GetHiddenSeries());
        Assert.Equal(("Made up birthday party", "Made up family"), (hidden.Title, hidden.CalendarName));
        Assert.Equal("Made up birthday party", _database.ShowSeriesAgain(hidden.RuleId, DateTime.Now));
        Assert.Empty(_database.GetHiddenSeries());
        Assert.Equal(0, Scalar("SELECT hidden FROM calendar_events WHERE event_uid = 'party'"));
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_type_rules WHERE removed_at IS NOT NULL"));
        Assert.Contains(_database.GetCalendarWeek(DateOnly.FromDateTime(_day), DateOnly.FromDateTime(_day)), item => item.Title == "Made up birthday party");
    }

    [Fact]
    public async Task A_rule_from_the_phone_applies_straight_away_and_the_calendar_is_read_afresh()
    {
        var (sync, id, fake) = await Read();
        using (var connection = new SqliteConnection($"Data Source={_path}"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = $"""
                INSERT INTO calendar_type_rules (calendar_id, scope, key, type, hidden, title, created_at, uid)
                VALUES ({id}, 'series', 'club-2', 'Class', 0, 'Book club 2', '2026-12-09T15:00:00', '7c000000-0000-4000-8000-0000000000b1')
                """;
            command.ExecuteNonQuery();
        }

        Assert.Equal([id], _database.CalendarsTouchedBySync(["calendar_type_rules/7c000000-0000-4000-8000-0000000000b1", "items/whatever"]));
        Assert.Equal(1, _database.ApplyTypeRules(id));
        Assert.Equal("Class", Text("SELECT type FROM calendar_events WHERE event_uid = 'club-2'"));

        _database.AskToReadAgain(id);
        var reads = fake.Reads;
        Assert.Equal(1, await sync.SyncDueAsync());
        Assert.Equal(reads + 1, fake.Reads);
        Assert.Equal("Class", Text("SELECT type FROM calendar_events WHERE event_uid = 'club-2'"));
    }

    [Fact]
    public async Task A_new_usually_type_takes_over_what_waypoint_wasnt_sure_about()
    {
        var (_, id, _) = await Read();

        Assert.True(_database.SetCalendarOptions(id, EventType.Appointment, 15, reminders: true, leaveAlerts: true));

        Assert.Equal(3, Scalar("SELECT COUNT(*) FROM calendar_events WHERE type = 'Appointment'"));
        Assert.Equal("Event", Text("SELECT type FROM calendar_events WHERE event_uid = 'party'"));
        Assert.Null(_database.GetCalendar(id)!.ReadOn);
        var calendar = _database.GetCalendar(id)!;
        Assert.Equal((15, true), (calendar.TravelMinutes, calendar.LeaveAlerts));
    }

    [Fact]
    public async Task Turning_a_calendars_reminders_off_stops_ones_already_planned_and_new_travel_plans_them_again()
    {
        var (_, id, _) = await Read(EventType.Appointment);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Equal(4, Scalar("SELECT COUNT(DISTINCT event_id) FROM calendar_reminders"));
        Assert.Contains(_database.GetDueReminders(_day.AddHours(23)), reminder => reminder.Item.Title == "Book club 2");

        _database.SetCalendarOptions(id, EventType.Appointment, 0, reminders: false, leaveAlerts: false);
        Assert.DoesNotContain(_database.GetDueReminders(_day.AddHours(23)), reminder => reminder.Item.Title.StartsWith("Book club", StringComparison.Ordinal));

        _database.SetCalendarOptions(id, EventType.Appointment, 20, reminders: true, leaveAlerts: true);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Equal(4, Scalar("SELECT COUNT(*) FROM calendar_reminders WHERE message = 'Time to leave'"));
    }

    [Fact]
    public async Task A_class_from_a_calendar_with_time_to_leave_gets_leave_alerts_and_a_shift_never_does()
    {
        var id = _database.AddCalendar("Made up school", "https://example.test/school.ics", EventType.Class, DateTime.Now);
        var start = DateTime.Now.AddHours(2);
        var body = "BEGIN:VCALENDAR\r\n" + Timed("lab", "MADE 110 Lab", start, start.AddHours(1), "LOCATION:Room 9\r\n") + "END:VCALENDAR\r\n";
        await new CalendarLinkSync(new HttpClient(new FakeCalendar(() => body)), _database, readTime: TestLimits.CalendarRead).RefreshAsync(id);

        Assert.Empty(_database.GetCalendarLeaves(DateTime.Now));
        _database.SetCalendarOptions(id, EventType.Class, 25, reminders: true, leaveAlerts: true);

        var next = Assert.Single(_database.GetCalendarLeaves(DateTime.Now));
        Assert.Equal(("MADE 110 Lab", "Room 9", 25), (next.Meeting.Course, next.Meeting.Room, next.Meeting.TravelMinutes));

        _database.CorrectSeries(EventId("lab"), EventType.Shift, hide: false, DateTime.Now);
        Assert.Empty(_database.GetCalendarLeaves(DateTime.Now));
    }
}
