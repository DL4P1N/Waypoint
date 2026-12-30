using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// What the user did to a calendar's events stays through what calendars do between reads: new ids, an empty answer, a
/// series split in two, a new title. Fake calendars and made-up events only.
/// </summary>
public sealed class CalendarFeedChangesTests : IDisposable
{
    private const string Whole = "abc123@google.com";
    private static readonly DateTime Start = DateTime.Today.AddDays(2).AddHours(15);
    private static readonly string Split = $"abc123_R{Start.AddDays(7):yyyyMMdd'T'HHmmss}@google.com";

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private string _feed = "";

    public CalendarFeedChangesTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class FakeCalendar(Func<string> body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body()) });
    }

    private (CalendarLinkSync Sync, long Id) Calendar(EventType? usually = EventType.Deadline)
    {
        var id = _database.AddCalendar("Made up", "https://example.test/made-up.ics", usually, DateTime.Now);
        return (new CalendarLinkSync(new HttpClient(new FakeCalendar(() => _feed)), _database, readTime: TestLimits.CalendarRead), id);
    }

    private static string Ics(params string[] events) => "BEGIN:VCALENDAR\r\n" + string.Concat(events) + "END:VCALENDAR\r\n";

    private static string AllDay(string? uid, string title, DateTime day) =>
        $"BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{day:yyyyMMdd}\r\n{(uid is null ? "" : $"UID:{uid}\r\n")}SUMMARY:{title}\r\nEND:VEVENT\r\n";

    private static string Timed(string uid, string title, DateTime start, string extra = "") =>
        $"BEGIN:VEVENT\r\nDTSTART:{start.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nDTEND:{start.AddMinutes(50).ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nUID:{uid}\r\nSUMMARY:{title}\r\n{extra}END:VEVENT\r\n";

    /// <summary>A weekly series that "this and following" split in two after its first week.</summary>
    private static string SplitSeries(string later = "Made up meetup") =>
        Ics(Timed(Whole, "Made up meetup", Start, "RRULE:FREQ=WEEKLY;COUNT=1\r\n"), Timed(Split, later, Start.AddDays(7), "RRULE:FREQ=WEEKLY;COUNT=1\r\n"));

    private void Run(string sql) => Value(sql);

    private object? Value(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return command.ExecuteScalar();
    }

    private long Scalar(string sql) => (long)Value(sql)!;

    private long EventId(string uid) => Scalar($"SELECT id FROM calendar_events WHERE event_uid = '{uid}'");

    private string Row(string uid) => (string)Value($"SELECT type || ' ' || type_source || ' ' || hidden FROM calendar_events WHERE event_uid = '{uid}'")!;

    [Theory]
    [InlineData("abc_R20270105T150000@google.com", "abc@google.com")]
    [InlineData("abc_R20270105T150000Z@google.com", "abc@google.com")]
    [InlineData("abc_R20270105@google.com", "abc@google.com")]
    [InlineData("abc@google.com", null)]
    [InlineData("abc_R2027@google.com", null)]
    [InlineData("abc_R20270105T150000", null)]
    [InlineData("_R20270105T150000@google.com", null)]
    public void A_part_split_off_a_series_is_known_by_its_uid(string uid, string? whole) => Assert.Equal(whole, SeriesRules.BaseOf(uid));

    [Fact]
    public async Task What_was_said_about_a_series_goes_on_after_google_splits_it()
    {
        var (sync, id) = Calendar(usually: null);
        _feed = Ics(Timed(Whole, "Made up meetup", Start, "RRULE:FREQ=WEEKLY;COUNT=2\r\n"));
        await sync.RefreshAsync(id);
        var first = Scalar("SELECT MIN(id) FROM calendar_events");
        _database.CorrectSeries(first, EventType.Class, hide: false, DateTime.Now);
        _database.SetRemindBefore(first, 30, DateTime.Now);

        _feed = SplitSeries("Made up meetup (new room)");
        await sync.RefreshAsync(id);

        Assert.Equal("Class user 0", Row(Split));
        Assert.Equal(30, _database.GetRemindBefore(EventId(Split)));
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Equal(1, Scalar($"SELECT COUNT(*) FROM calendar_reminders WHERE event_id = {EventId(Split)}"));

        // Changing it on the series changes the part that follows it, its planned reminder too.
        _database.SetRemindBefore(EventId(Whole), 10, DateTime.Now);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Equal(Start.AddDays(7).AddMinutes(-10).ToString("yyyy-MM-dd'T'HH:mm:ss"), ((string)Value($"SELECT remind_at FROM calendar_reminders WHERE event_id = {EventId(Split)}")!)[..19]);

        // Hiding it hides both, and showing it again shows both.
        _database.CorrectSeries(EventId(Whole), null, hide: true, DateTime.Now);
        Assert.Equal(("Class user 1", "Class user 1"), (Row(Whole), Row(Split)));
        await sync.RefreshAsync(id);
        Assert.Equal("Class user 1", Row(Split));
        _database.ShowSeriesAgain(_database.GetHiddenSeries().Single().RuleId, DateTime.Now);
        Assert.Equal(("Class user 0", "Class user 0"), (Row(Whole), Row(Split)));
    }

    [Fact]
    public async Task What_is_said_about_the_split_part_counts_there_and_leaves_the_series_alone()
    {
        var (sync, id) = Calendar(usually: null);
        _feed = SplitSeries();
        await sync.RefreshAsync(id);
        _database.CorrectSeries(EventId(Whole), EventType.Class, hide: false, DateTime.Now);
        _database.SetRemindBefore(EventId(Whole), 30, DateTime.Now);

        // No reminder on the later part: it stays a class, and the series keeps its reminder.
        var correction = _database.SetRemindBefore(EventId(Split), null, DateTime.Now)!;
        await sync.RefreshAsync(id);
        Assert.Null(_database.GetRemindBefore(EventId(Split)));
        Assert.Equal(30, _database.GetRemindBefore(EventId(Whole)));
        Assert.Equal("Class user 0", Row(Split));

        // Undo follows the series again.
        _database.UndoCorrection(correction, DateTime.Now);
        Assert.Equal(30, _database.GetRemindBefore(EventId(Split)));

        var pick = _database.CorrectSeries(EventId(Split), EventType.Appointment, hide: false, DateTime.Now)!;
        Assert.Equal(("Class user 0", "Appointment user 0"), (Row(Whole), Row(Split)));
        Assert.Equal(30, _database.GetRemindBefore(EventId(Split)));
        _database.UndoCorrection(pick, DateTime.Now);
        Assert.Equal("Class user 0", Row(Split));
    }

    [Fact]
    public async Task A_split_part_shown_again_shows_even_when_the_series_is_hidden()
    {
        var (sync, id) = Calendar(usually: null);
        _feed = SplitSeries();
        await sync.RefreshAsync(id);
        _database.CorrectSeries(EventId(Split), null, hide: true, DateTime.Now);
        Assert.Equal("0", Row(Whole)[^1..]);
        _database.CorrectSeries(EventId(Whole), null, hide: true, DateTime.Now);

        _database.ShowSeriesAgain(_database.GetHiddenSeries().Single(series => series.Key == Split).RuleId, DateTime.Now);

        Assert.Equal(("1", "0"), (Row(Whole)[^1..], Row(Split)[^1..]));
    }

    [Fact]
    public async Task A_change_from_the_phone_to_a_series_replans_the_part_split_off_it()
    {
        var (sync, id) = Calendar(usually: null);
        _feed = SplitSeries();
        await sync.RefreshAsync(id);
        _database.SetRemindBefore(EventId(Whole), 30, DateTime.Now);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Equal(2, Scalar("SELECT COUNT(*) FROM calendar_reminders"));

        const string uid = "7c000000-0000-4000-8000-0000000000c1";
        Run($"UPDATE calendar_type_rules SET uid = '{uid}'");
        _database.ReplanSyncedRules(["calendar_type_rules/" + uid]);

        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM calendar_reminders"));
    }

    [Fact]
    public async Task An_event_with_no_title_is_kept()
    {
        var (sync, id) = Calendar();
        _feed = Ics(AllDay("a", "", Start));
        await sync.RefreshAsync(id);

        Assert.Equal("(No title)", _database.GetOpenItems().Single().Title);
        Assert.Contains("1 event.", sync.Status(_database.GetCalendar(id)!));
    }

    [Fact]
    public async Task One_empty_read_keeps_the_events_and_a_second_in_a_row_clears_them()
    {
        var (sync, id) = Calendar();
        var full = Ics(AllDay("a", "Paper", Start), AllDay("b", "Essay", Start));
        _feed = full;
        await sync.RefreshAsync(id);
        _database.SetDone(_database.GetOpenItems().Single(item => item.Title == "Essay"), true);

        _feed = Ics();
        await sync.RefreshAsync(id);
        Assert.Equal(1, Scalar("SELECT done FROM calendar_events WHERE title = 'Essay'"));
        Assert.EndsWith("0 events. " + CalendarRead.EmptyNote, sync.Status(_database.GetCalendar(id)!));

        // It comes back: nothing was lost, and the next empty read is a first one again.
        _feed = full;
        await sync.RefreshAsync(id);
        _feed = Ics();
        await sync.RefreshAsync(id);
        Assert.Equal(1, Scalar("SELECT done FROM calendar_events WHERE title = 'Essay'"));
        Assert.Equal(2, Scalar("SELECT COUNT(*) FROM calendar_events"));

        // The very same empty answer again counts, though it's no different from the one before.
        await sync.RefreshAsync(id);
        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM calendar_events"));
        Assert.EndsWith("0 events.", sync.Status(_database.GetCalendar(id)!));
    }

    [Fact]
    public async Task New_ids_for_the_same_events_keep_their_check_offs_and_add_nothing_to_history()
    {
        var (sync, id) = Calendar();
        _feed = Ics(AllDay("old-1", "Paper", DateTime.Today.AddDays(-2)), AllDay("old-2", "Essay", Start), AllDay("old-3", "Quiz due", Start));
        await sync.RefreshAsync(id);
        _database.SetDone(_database.GetOpenItems().Single(item => item.Title == "Essay"), true);
        _database.CorrectSeries(EventId("old-3"), null, hide: true, DateTime.Now);
        var before = EventId("old-2");

        _feed = Ics(AllDay("new-1", "Paper", DateTime.Today.AddDays(-2)), AllDay("new-2", "Essay", Start), AllDay("new-3", "Quiz due", Start));
        await sync.RefreshAsync(id);

        Assert.Equal(3, Scalar("SELECT COUNT(*) FROM calendar_events"));
        Assert.Equal((before, 1L), (EventId("new-2"), Scalar("SELECT done FROM calendar_events WHERE event_uid = 'new-2'")));
        Assert.Equal("1", Row("new-3")[^1..]);
        Assert.Equal("new-3", _database.GetHiddenSeries().Single().Key);
        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM item_history WHERE action = 'Past'"));

        // The next read has nothing left to carry.
        await sync.RefreshAsync(id);
        Assert.Equal(1, Scalar("SELECT done FROM calendar_events WHERE event_uid = 'new-2'"));
    }

    [Fact]
    public async Task Check_offs_arent_carried_when_its_not_clear_which_event_is_which()
    {
        var (sync, id) = Calendar();
        _feed = Ics(AllDay("old-1", "Paper", Start), AllDay("old-2", "Paper", Start), AllDay("old-3", "Essay", Start));
        await sync.RefreshAsync(id);
        foreach (var item in _database.GetOpenItems())
        {
            _database.SetDone(item, true);
        }

        // Two alike, and one that moved a day as its id changed.
        _feed = Ics(AllDay("new-1", "Paper", Start), AllDay("new-2", "Paper", Start), AllDay("new-3", "Essay", Start.AddDays(1)));
        await sync.RefreshAsync(id);

        Assert.Equal(3, Scalar("SELECT COUNT(*) FROM calendar_events"));
        Assert.Equal(0, Scalar("SELECT SUM(done) FROM calendar_events"));
    }

    [Fact]
    public async Task Events_with_no_uid_keep_their_check_offs_wherever_they_are_in_the_file()
    {
        var (sync, id) = Calendar();
        _feed = Ics(AllDay(null, "Paper", Start), AllDay(null, "Essay", Start));
        await sync.RefreshAsync(id);

        // As an older version named it, by its place in the file.
        Run($"UPDATE calendar_events SET event_uid = 'no-uid-1-{Start:yyyyMMdd}' WHERE title = 'Essay'");
        _database.SetDone(_database.GetOpenItems().Single(item => item.Title == "Essay"), true);
        _feed = Ics(AllDay(null, "Quiz due", Start), AllDay(null, "Essay", Start), AllDay(null, "Paper", Start));
        await sync.RefreshAsync(id);

        Assert.Equal(["Paper", "Quiz due"], _database.GetOpenItems().Select(item => item.Title).Order());
        Assert.Equal($"no-uid-{Start:yyyyMMdd}-Essay", Value("SELECT event_uid FROM calendar_events WHERE done = 1"));
    }

    [Fact]
    public async Task A_renamed_appointment_gets_its_new_name_in_the_evening_before_reminder()
    {
        var (sync, id) = Calendar(EventType.Appointment);
        _feed = Ics(Timed("a", "Made up haircut", Start));
        await sync.RefreshAsync(id);
        _database.PlanCalendarReminders(DateTime.Now);
        Assert.Contains("Made up haircut", (string)Value("SELECT message FROM calendar_reminders WHERE message LIKE 'Tomorrow%'")!);

        _feed = Ics(Timed("a", "Made up trim", Start));
        await sync.RefreshAsync(id);
        _database.PlanCalendarReminders(DateTime.Now);

        Assert.Contains("Made up trim", (string)Value("SELECT message FROM calendar_reminders WHERE message LIKE 'Tomorrow%'")!);
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_reminders WHERE message LIKE 'Tomorrow%'"));
    }

    [Theory]
    [InlineData("follow_up = 1")]
    [InlineData("remind_at = '2026-01-05T19:00:00'")]
    public async Task A_new_name_leaves_a_reminder_thats_due_or_put_off_alone(string change)
    {
        var (sync, id) = Calendar(EventType.Appointment);
        _feed = Ics(Timed("a", "Made up haircut", Start));
        await sync.RefreshAsync(id);
        _database.PlanCalendarReminders(DateTime.Now);
        Run($"UPDATE calendar_reminders SET {change} WHERE message LIKE 'Tomorrow%'");
        var before = Value("SELECT group_concat(id || remind_at || COALESCE(message, '')) FROM calendar_reminders");
        _feed = Ics(Timed("a", "Made up trim", Start));
        await sync.RefreshAsync(id);
        _database.PlanCalendarReminders(DateTime.Now);

        Assert.Equal(before, Value("SELECT group_concat(id || remind_at || COALESCE(message, '')) FROM calendar_reminders"));
    }
}
