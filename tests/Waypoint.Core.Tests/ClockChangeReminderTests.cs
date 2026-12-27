using System.Globalization;
using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>
/// Reminders and Time to leave on the night the clocks go forward. In Denver that's March 14 2027: 2 AM becomes 3 AM,
/// so an hour before 3:30 AM is 1:30 AM. With the zone tests, since the zone set here is the one every test's clock uses.
/// </summary>
[Collection(nameof(ZoneChangeTests))]
public sealed class ClockChangeReminderTests : IDisposable
{
    private static readonly DateTime Start = new(2027, 3, 14, 3, 30, 0);
    private static readonly DateTime EveningBefore = new(2027, 3, 13, 20, 0, 0);
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");

    public ClockChangeReminderTests()
    {
        TimeZoneInfo.ClearCachedData();
        TestCulture.UseZone(TimeZoneInfo.FindSystemTimeZoneById("Mountain Standard Time"));
    }

    public void Dispose()
    {
        TestCulture.SetZone();
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class FakeCalendar(string body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body) });
    }

    [Fact]
    public void An_exams_45_minutes_and_an_appointments_time_to_leave_are_real_minutes_before()
    {
        // 24 hours and 45 minutes before 3:30 AM, as the phones count them.
        var exam = ReminderPlan.ForCalendarEvent(EventType.Exam, "Made up exam", Start, 0, false, EveningBefore.AddDays(-1));
        Assert.Equal([new DateTime(2027, 3, 13, 2, 30, 0), new DateTime(2027, 3, 14, 1, 45, 0)], exam.Select(reminder => reminder.At));

        var leave = ReminderPlan.ForCalendarEvent(EventType.Appointment, "Made up dentist", Start, 60, true, EveningBefore);
        Assert.Equal([(new DateTime(2027, 3, 14, 1, 30, 0), "Time to leave")], leave.Select(reminder => (reminder.At, reminder.Message!)));

        // The night they go back, 1:30 AM comes twice and 12:45 AM is 45 real minutes before the first.
        var fall = ReminderPlan.ForCalendarEvent(EventType.Exam, "Made up exam", new DateTime(2027, 11, 7, 1, 30, 0), 0, false, new DateTime(2027, 11, 6, 20, 0, 0));
        Assert.Equal([new DateTime(2027, 11, 7, 0, 45, 0)], fall.Select(reminder => reminder.At));
    }

    [Fact]
    public void Time_to_leave_for_a_class_is_real_minutes_before_it()
    {
        var meeting = new ClassMeeting("Made up lab", "A 1", [DayOfWeek.Sunday], new TimeOnly(3, 30), new TimeOnly(4, 30), 60);
        var tracker = new ClassAlertTracker(new ClassSchedule(new DateOnly(2027, 1, 11), new DateOnly(2027, 5, 7), [], []), _ => [new ClassOccurrence(meeting, Start)]);

        var alert = tracker.Check(new DateTime(2027, 3, 14, 1, 31, 0));

        Assert.Equal((ClassAlertStage.LeaveNow, new DateTime(2027, 3, 14, 1, 30, 0)), (alert!.Stage, alert.LeaveAt));
    }

    [Fact]
    public async Task Remind_me_an_hour_before_is_a_real_hour_before()
    {
        var database = new WaypointDatabase(_path);
        var now = new DateTimeOffset(EveningBefore, TimeSpan.FromHours(-7));
        var id = database.AddCalendar("Made up life", "https://example.test/made-up.ics", EventType.Event, EveningBefore);

        // 3:30 AM in Denver, an hour and a half after the clocks went forward.
        var body = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART:20270314T093000Z\r\nDTEND:20270314T103000Z\r\nUID:walk\r\nSUMMARY:Made up walk\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
        await new CalendarLinkSync(new HttpClient(new FakeCalendar(body)), database, () => now, readTime: TestLimits.CalendarRead).RefreshAsync(id);
        var eventId = Scalar("SELECT id FROM calendar_events WHERE event_uid = 'walk'");
        database.SetRemindBefore(long.Parse(eventId, CultureInfo.InvariantCulture), 60, EveningBefore);
        database.PlanCalendarReminders(EveningBefore);

        Assert.Equal("2027-03-14T01:30", Scalar($"SELECT substr(remind_at, 1, 16) FROM calendar_reminders WHERE event_id = {eventId}"));
    }

    private string Scalar(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return Convert.ToString(command.ExecuteScalar(), CultureInfo.InvariantCulture)!;
    }
}
