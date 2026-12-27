using System.Globalization;
using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>
/// Calendar commitments for bedtime and the next-action card, and "Remind me before" on a calendar row
/// (docs/design/general-calendar-plan.md 2.7), with a fake calendar and made-up events only.
/// </summary>
public sealed class CalendarCommitmentsTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly DateTime _day = DateTime.Today.AddDays(3);

    public CalendarCommitmentsTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class FakeCalendar(string body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body) });
    }

    private static string Timed(string uid, string title, DateTime start, DateTime end) =>
        $"BEGIN:VEVENT\r\nDTSTART:{start.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nDTEND:{end.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nUID:{uid}\r\nSUMMARY:{title}\r\nLOCATION:Made up place\r\nEND:VEVENT\r\n";

    /// <summary>
    /// A made-up calendar with Time to leave on and 20 minutes to get there: an 8 AM appointment, a 9 AM plain event
    /// the next day, and a 7 AM work shift (worked from home) the day after.
    /// </summary>
    private async Task<long> Read()
    {
        var id = _database.AddCalendar("Made up life", "https://example.test/made-up.ics", null, DateTime.Now);
        var body = "BEGIN:VCALENDAR\r\n"
            + Timed("dentist", "Made up dentist", _day.AddHours(8), _day.AddHours(9))
            + Timed("picnic", "Made up picnic", _day.AddDays(1).AddHours(9), _day.AddDays(1).AddHours(11))
            + Timed("shift", "Made up shift", _day.AddDays(2).AddHours(7), _day.AddDays(2).AddHours(15))
            + "END:VCALENDAR\r\n";
        await new CalendarLinkSync(new HttpClient(new FakeCalendar(body)), _database, readTime: TestLimits.CalendarRead).RefreshAsync(id);
        _database.SetCalendarOptions(id, null, 20, reminders: true, leaveAlerts: true);
        _database.CorrectSeries(EventId("dentist"), EventType.Appointment, hide: false, DateTime.Now);
        _database.CorrectSeries(EventId("picnic"), EventType.Event, hide: false, DateTime.Now);
        _database.CorrectSeries(EventId("shift"), EventType.Shift, hide: false, DateTime.Now);
        return id;
    }

    private long EventId(string uid) => long.Parse(Text($"SELECT id FROM calendar_events WHERE event_uid = '{uid}'"), CultureInfo.InvariantCulture);

    private string Text(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return command.ExecuteScalar()?.ToString() ?? "";
    }

    private List<DateTime> RemindersFor(string uid)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT remind_at FROM calendar_reminders WHERE event_id = {EventId(uid)} ORDER BY remind_at";
        using var reader = command.ExecuteReader();
        var found = new List<DateTime>();
        while (reader.Read())
        {
            found.Add(DateTimeOffset.Parse(reader.GetString(0), CultureInfo.InvariantCulture).LocalDateTime);
        }

        return found;
    }

    private BedtimePlan Night(DateTime morning) =>
        new BedtimeSchedule(new BedtimeSettings(), null, null, _database.GetFirstCalendarCommitment).GetPlan(morning.AddHours(-4));

    [Fact]
    public async Task An_8_AM_calendar_appointment_sets_bedtime_with_time_to_get_there()
    {
        await Read();

        var plan = Night(_day);

        Assert.True(plan.IsSchoolNight);
        Assert.Equal(("Made up dentist", _day.AddHours(8)), (plan.FirstClass!.Meeting.Course, plan.FirstClass.Start));
        Assert.Equal("Made up dentist", plan.Commitment);
        Assert.Equal(_day.AddHours(8).AddMinutes(-20), new BedtimeSchedule(new BedtimeSettings(), null).LeaveAt(plan));
    }

    [Fact]
    public async Task A_9_AM_plain_event_does_not_set_bedtime()
    {
        await Read();

        var plan = Night(_day.AddDays(1));

        Assert.Null(plan.FirstClass);
        Assert.False(plan.IsSchoolNight);
    }

    [Fact]
    public async Task A_calendar_work_shift_sets_bedtime_as_work_but_never_gets_a_leave_alert()
    {
        await Read();

        var plan = Night(_day.AddDays(2));

        Assert.True(plan.IsSchoolNight);
        Assert.Equal("work", plan.Commitment);
        Assert.Equal(0, plan.FirstClass!.Meeting.TravelMinutes);
        Assert.False(plan.FirstClass.Meeting.LeaveAlerts);
        Assert.DoesNotContain(_database.GetCalendarLeaves(_day.AddDays(1).AddHours(12)), leave => leave.Meeting.Course == "Made up shift");
    }

    [Fact]
    public async Task A_hidden_appointment_does_not_set_bedtime()
    {
        await Read();
        _database.CorrectSeries(EventId("dentist"), null, hide: true, DateTime.Now);

        Assert.Null(Night(_day).FirstClass);
    }

    [Fact]
    public async Task The_next_action_card_counts_calendar_appointments_and_shifts_but_not_plain_events()
    {
        await Read();
        var calendar = _database.GetCalendarWeek(DateOnly.FromDateTime(_day), DateOnly.FromDateTime(_day.AddDays(2)));

        var found = NextAction.Commitments(_day, null, [], [], calendar: calendar);

        Assert.Contains(found, commitment => commitment.Starts == _day.AddHours(8) && commitment.Ends == _day.AddHours(9));
        Assert.Contains(found, commitment => commitment.Starts == _day.AddDays(2).AddHours(7) && commitment.Label == "work");
        Assert.DoesNotContain(found, commitment => commitment.Starts == _day.AddDays(1).AddHours(9));
    }

    [Fact]
    public async Task Remind_me_before_plans_one_reminder_for_the_series_in_place_of_the_usual_ones_and_undoes()
    {
        await Read();
        _database.PlanCalendarReminders(DateTime.Now);
        var usual = RemindersFor("dentist");
        Assert.NotEmpty(usual);

        var correction = _database.SetRemindBefore(EventId("dentist"), 60, DateTime.Now)!;
        Assert.Equal(60, _database.GetRemindBefore(EventId("dentist")));
        Assert.Equal("Appointment", Text("SELECT type FROM calendar_events WHERE event_uid = 'dentist'"));
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Equal([_day.AddHours(7)], RemindersFor("dentist"));
        Assert.Equal("Waypoint reminds you 1 hour before every 'Made up dentist'.", CorrectionWords.Reminding(correction.Title, 60));

        _database.SetRemindBefore(EventId("dentist"), CorrectionWords.EveningBefore, DateTime.Now);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Equal([_day.AddDays(-1).AddHours(19)], RemindersFor("dentist"));
        Assert.Equal("Waypoint reminds you the evening before every 'Made up dentist'.", CorrectionWords.Reminding(correction.Title, CorrectionWords.EveningBefore));

        _database.UndoCorrection(correction, DateTime.Now);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Null(_database.GetRemindBefore(EventId("dentist")));
        Assert.Equal("Appointment", Text("SELECT type FROM calendar_events WHERE event_uid = 'dentist'"));
        Assert.Equal(usual, RemindersFor("dentist"));
    }

    [Fact]
    public async Task Remind_me_before_changed_on_the_phone_is_planned_again_here_for_any_type()
    {
        await Read();
        _database.SetRemindBefore(EventId("picnic"), 60, DateTime.Now);
        _database.PlanCalendarReminders(DateTime.Now);
        var start = _day.AddDays(1).AddHours(9);
        Assert.Equal("Event", Text("SELECT type FROM calendar_events WHERE event_uid = 'picnic'"));
        Assert.Equal([start.AddHours(-1)], RemindersFor("picnic"));
        const string uid = "7c000000-0000-4000-8000-0000000000c1";

        // The phone makes it 15 minutes, which comes by sync.
        Set("UPDATE calendar_type_rules SET remind_before = 15, uid = '7c000000-0000-4000-8000-0000000000c1' WHERE key = 'picnic'");
        _database.ReplanSyncedRules([$"calendar_type_rules/{uid}", "items/whatever"]);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Equal([start.AddMinutes(-15)], RemindersFor("picnic"));

        // Then takes it away.
        Set("UPDATE calendar_type_rules SET remind_before = NULL WHERE key = 'picnic'");
        _database.ReplanSyncedRules([$"calendar_type_rules/{uid}"]);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Empty(RemindersFor("picnic"));
    }

    private void Set(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    [Fact]
    public async Task Remind_me_before_fires_and_stops_when_the_calendars_reminders_are_off()
    {
        var id = await Read();
        _database.SetRemindBefore(EventId("picnic"), 15, DateTime.Now);
        _database.PlanCalendarReminders(DateTime.Now);

        Assert.Equal([_day.AddDays(1).AddHours(9).AddMinutes(-15)], RemindersFor("picnic"));
        Assert.Contains(_database.GetDueReminders(_day.AddDays(1).AddHours(9).AddMinutes(-5)), reminder => reminder.Item.Title == "Made up picnic");

        _database.SetCalendarOptions(id, null, 20, reminders: false, leaveAlerts: true);
        Assert.DoesNotContain(_database.GetDueReminders(_day.AddDays(1).AddHours(9).AddMinutes(-5)), reminder => reminder.Item.Title == "Made up picnic");

        _database.SetCalendarOptions(id, null, 20, reminders: true, leaveAlerts: true);
        _database.SetRemindBefore(EventId("picnic"), null, DateTime.Now);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Empty(RemindersFor("picnic"));
        Assert.Equal("No reminders for every 'Made up picnic' now.", CorrectionWords.NotReminding("Made up picnic"));
    }
}
