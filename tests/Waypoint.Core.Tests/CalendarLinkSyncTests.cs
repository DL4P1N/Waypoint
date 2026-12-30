using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Reading calendar links into calendar_events (docs/design/general-calendar-plan.md 2, task P3), with fake calendars and
/// made-up events only. No network.
/// </summary>
public sealed class CalendarLinkSyncTests : IDisposable
{
    private const string Link = "https://example.test/made-up.ics";

    // Read once per test rather than once per run, so a run that goes past midnight still sees one day in each test.
    private readonly DateOnly Tomorrow = DateOnly.FromDateTime(DateTime.Now.AddDays(1));

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public CalendarLinkSyncTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    /// <summary>Answers with whatever the test says, and keeps the requests to look at.</summary>
    private sealed class FakeCalendar(Func<HttpRequestMessage, HttpResponseMessage> answer) : HttpMessageHandler
    {
        public List<HttpRequestMessage> Requests { get; } = [];

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Requests.Add(request);
            return Task.FromResult(answer(request));
        }
    }

    private static HttpResponseMessage Ok(string body) => new(HttpStatusCode.OK) { Content = new StringContent(body) };

    /// <summary>A calendar with a fake link, Usually Deadline as the old feed was, and its reader.</summary>
    private (CalendarLinkSync Sync, long Id, FakeCalendar Calendar) Calendar(Func<string> body, EventType? usually = EventType.Deadline, Func<DateTimeOffset>? clock = null, string link = Link)
    {
        var id = _database.AddCalendar("Made up", link, usually, DateTime.Now);
        var calendar = new FakeCalendar(_ => Ok(body()));
        return (new CalendarLinkSync(new HttpClient(calendar), _database, clock, readTime: TestLimits.CalendarRead), id, calendar);
    }

    private static string Ics(params string[] events) => "BEGIN:VCALENDAR\r\n" + string.Concat(events) + "END:VCALENDAR\r\n";

    private static string AllDay(string uid, string title, DateOnly day, string extra = "") =>
        $"BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{day:yyyyMMdd}\r\nUID:{uid}\r\nSUMMARY:{title}\r\n{extra}END:VEVENT\r\n";

    private static string Timed(string uid, string title, DateTime start, DateTime end, string extra = "") =>
        $"BEGIN:VEVENT\r\nDTSTART:{start.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nDTEND:{end.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nUID:{uid}\r\nSUMMARY:{title}\r\n{extra}END:VEVENT\r\n";

    private string Feed(params string[] titles) => Ics(titles.Select(title => AllDay(title, title, Tomorrow)).ToArray());

    private IEnumerable<string> Titles() => _database.GetOpenItems().Select(item => item.Title);

    [Fact]
    public async Task A_pick_made_while_a_read_is_worked_out_is_not_written_over()
    {
        var body = Feed("Made up club", "Made up picnic");
        var (sync, id, _) = Calendar(() => body, usually: EventType.Event);
        await sync.RefreshAsync(id);

        // What a read had worked out before the picks below, with the rules there were then.
        var now = DateTimeOffset.Now;
        var read = IcsParser.Read(body, now, TimeZoneInfo.Local);
        var stale = CalendarTyping.Type(read.Events, _database.GetCalendar(id)!.ForGuesser(), TimeZoneInfo.Local, EventGuesser.Packed, _database.GetTypeRules(id));

        _database.CorrectSeries(Scalar("SELECT id FROM calendar_events WHERE title = 'Made up club'"), EventType.Appointment, hide: false, DateTime.Now);
        _database.CorrectSeries(Scalar("SELECT id FROM calendar_events WHERE title = 'Made up picnic'"), null, hide: true, DateTime.Now);
        _database.ReplaceCalendarEvents(id, stale, CalendarWindow.For(now, TimeZoneInfo.Local));

        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_events WHERE title = 'Made up club' AND type = 'Appointment' AND type_source = 'user'"));
        Assert.Equal(1, Scalar("SELECT hidden FROM calendar_events WHERE title = 'Made up picnic'"));
    }

    private long Scalar(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return (long)command.ExecuteScalar()!;
    }

    private void Run(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    [Fact]
    public async Task Events_appear_with_their_type_and_the_calendars_usually_when_unsure()
    {
        var (sync, _, _) = Calendar(() => Feed("Quiz", "Paper"));
        await sync.SyncDueAsync();

        // Quiz: Exam 5 against Deadline 3, unsure, so the calendar's Usually Deadline. Paper: a sure deadline.
        var items = _database.GetOpenItems();
        Assert.All(items, item => Assert.Equal((ItemKind.Deadline, ItemSource.Calendar), (item.Kind, item.Source)));
        Assert.Equal(["Paper", "Quiz"], items.Select(item => item.Title).Order());
    }

    [Fact]
    public async Task Reading_twice_doesnt_duplicate_and_checked_off_events_stay_checked_off()
    {
        var (sync, id, _) = Calendar(() => Feed("Paper"));
        await sync.RefreshAsync(id);
        _database.SetDone(_database.GetOpenItems().Single(), true);
        await sync.RefreshAsync(id);

        Assert.Empty(Titles());
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_events"));
    }

    [Fact]
    public void A_read_cut_off_at_its_limit_keeps_the_done_marks_of_the_events_it_left_out()
    {
        var id = _database.AddCalendar("Made up", Link, EventType.Deadline, DateTime.Now);
        var now = DateTimeOffset.Now;
        var zone = TimeZoneInfo.Local;
        void Store(string body, int most)
        {
            var read = IcsParser.Read(body, IcsReadOptions.For(now, zone) with { MostEvents = most });
            var typed = CalendarTyping.Type(read.Events, _database.GetCalendar(id)!.ForGuesser(), zone, EventGuesser.Packed, _database.GetTypeRules(id));
            _database.ReplaceCalendarEvents(id, typed, CalendarWindow.For(now, zone).Within(read));
        }

        // A calendar right at the limit, and its last event is checked off.
        var two = new[] { AllDay("a", "Paper", Tomorrow.AddDays(1)), AllDay("b", "Essay", Tomorrow.AddDays(3)) };
        Store(Ics(two), most: 2);
        _database.SetDone(_database.GetOpenItems().Single(item => item.Title == "Essay"), true);

        // One more event, sooner than both, pushes the last one past the limit: the read no longer gives it.
        Store(Ics([AllDay("c", "Quiz", Tomorrow), .. two]), most: 2);
        Assert.Equal(["Paper", "Quiz"], Titles().Order());
        Assert.Equal(1, Scalar("SELECT done FROM calendar_events WHERE title = 'Essay'"));

        // The extra one goes again, and the event that was left out is still there and still checked off.
        Store(Ics(two), most: 2);
        Assert.Equal(["Paper"], Titles());
        Assert.Equal(1, Scalar("SELECT done FROM calendar_events WHERE title = 'Essay'"));

        // A read that isn't cut off still takes away what's gone from the calendar, later events too.
        Store(Ics(two[0]), most: 2);
        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM calendar_events WHERE title = 'Essay'"));
    }

    [Fact]
    public async Task Events_gone_from_the_calendar_are_removed_and_a_bad_read_keeps_them()
    {
        var feed = Feed("Quiz", "Paper");
        var (sync, id, _) = Calendar(() => feed);
        await sync.RefreshAsync(id);

        feed = Feed("Paper");
        await sync.RefreshAsync(id);
        Assert.Equal(["Paper"], Titles());

        feed = "<html>Sign in</html>";
        var reply = await sync.RefreshAsync(id);
        Assert.Equal(["Paper"], Titles());
        Assert.False(reply.Ok);
        Assert.StartsWith("What it sent isn't a calendar.", sync.LastError);
        Assert.DoesNotContain("made-up.ics", reply.Text);
    }

    [Fact]
    public async Task A_calendar_thats_too_big_is_a_failed_read_that_keeps_what_there_was()
    {
        var feed = Feed("Paper");
        var (sync, id, _) = Calendar(() => feed);
        await sync.RefreshAsync(id);

        feed = Ics([AllDay("quiz", "Quiz", Tomorrow), .. Enumerable.Repeat("BEGIN:VEVENT\r\nEND:VEVENT\r\n", IcsLimits.Events)]);
        var reply = await sync.RefreshAsync(id);

        Assert.False(reply.Ok);
        Assert.Equal("It has more in it than Waypoint can read.", sync.LastError);
        Assert.Equal(["Paper"], Titles());

        var added = await new CalendarLinkSync(new HttpClient(new FakeCalendar(_ => Ok(feed))), _database, readTime: TestLimits.CalendarRead).AddAsync("https://example.test/other.ics");
        Assert.Equal((false, "Couldn't read that link: it has more in it than Waypoint can read."), (added.Ok, added.Text));
        Assert.Single(_database.GetCalendars());

        // Once the calendar is put right it's read again.
        feed = Feed("Quiz");
        Assert.True((await sync.RefreshAsync(id)).Ok);
        Assert.Equal(["Quiz"], Titles());
    }

    [Fact]
    public async Task Working_a_calendar_out_leaves_the_callers_thread_and_stops_at_its_time_limit()
    {
        var id = _database.AddCalendar("Made up", Link, EventType.Deadline, DateTime.Now);
        var feed = Ics(Enumerable.Range(0, 20_000).Select(index => AllDay($"made-up-{index}", $"Made up {index}", Tomorrow)).ToArray());
        var sync = new CalendarLinkSync(new HttpClient(new FakeCalendar(_ => Ok(feed))), _database, readTime: TimeSpan.FromMilliseconds(1), timers: new OwnThreadTimers());

        // Whether it's still going when this line runs depends on the machine, so only the outcome is checked: the work
        // stopped at its limit and kept nothing.
        Assert.False((await sync.RefreshAsync(id)).Ok);
        Assert.Equal("It took too long to work out.", sync.LastError);
        Assert.Empty(Titles());
    }

    /// <summary>
    /// Timers that ring from a thread of their own. The usual ones ring from the thread pool, which other tests can keep
    /// so busy that a 1 ms limit only rang once the work was done.
    /// </summary>
    private sealed class OwnThreadTimers : TimeProvider
    {
        public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period)
        {
            new Thread(() =>
            {
                Thread.Sleep(dueTime);
                callback(state);
            }) { IsBackground = true }.Start();
            return new Started();
        }

        private sealed class Started : ITimer
        {
            public bool Change(TimeSpan dueTime, TimeSpan period) => true;

            public void Dispose()
            {
            }

            public ValueTask DisposeAsync() => ValueTask.CompletedTask;
        }
    }

    [Fact]
    public async Task A_weekly_class_is_kept_by_occurrence_on_week_and_never_fills_to_do()
    {
        var start = DateTime.Today.AddDays(1).AddHours(9);
        var (sync, id, _) = Calendar(() => Ics(Timed("lecture", "MADE 101 Lecture", start, start.AddMinutes(50), "RRULE:FREQ=WEEKLY;COUNT=4\r\n")), usually: null);
        await sync.RefreshAsync(id);

        Assert.Equal(4, Scalar("SELECT COUNT(*) FROM calendar_events WHERE event_uid = 'lecture' AND repeats = 1 AND type = 'Class'"));
        Assert.Empty(Titles());
        var week = _database.GetCalendarWeek(DateOnly.FromDateTime(start), DateOnly.FromDateTime(start).AddDays(20));
        Assert.Equal(3, week.Count);
        Assert.All(week, item => Assert.Equal((ItemKind.Event, (EventType?)EventType.Class), (item.Kind, item.EventType)));
        Assert.Equal(start.AddMinutes(50), week[0].EndsAt!.Value.LocalDateTime);

        // Done on one occurrence stays on that occurrence across reads.
        _database.SetDone(week[1], true);
        await sync.RefreshAsync(id);
        Assert.Equal(1, Scalar($"SELECT done FROM calendar_events WHERE id = {week[1].Id}"));
    }

    [Fact]
    public async Task A_repeating_appointment_shows_only_today_and_tomorrow_on_to_do()
    {
        var start = DateTime.Today.AddDays(1).AddHours(16);
        var (sync, id, _) = Calendar(() => Ics(Timed("therapy", "Made up therapy", start, start.AddMinutes(50), "RRULE:FREQ=WEEKLY;COUNT=3\r\n")), usually: null);
        await sync.RefreshAsync(id);

        var item = _database.GetOpenItems().Single();
        Assert.Equal((ItemKind.Event, (EventType?)EventType.Appointment, Tomorrow), (item.Kind, item.EventType, item.DueDate));
        Assert.True(ItemGroups.IsScheduled(item));
    }

    [Fact]
    public async Task Rows_before_the_window_are_left_alone_and_only_past_deadlines_go_to_history()
    {
        var now = DateTimeOffset.Now;
        var feed = Ics(
            AllDay("old-paper", "Made up paper due", DateOnly.FromDateTime(DateTime.Today.AddDays(-3))),
            Timed("old-lab", "MADE 101 Lab", DateTime.Today.AddDays(-2).AddHours(14), DateTime.Today.AddDays(-2).AddHours(16)));
        var (sync, id, _) = Calendar(() => feed, usually: null, clock: () => now);
        await sync.RefreshAsync(id);

        // A row from long ago, before any window: it's never read again, so it stays.
        Run($"INSERT INTO calendar_events (calendar_id, event_uid, title, due_date, type) VALUES ({id}, 'ancient', 'Made up old quiz', '{DateTime.Today.AddDays(-90):yyyy-MM-dd}', 'Exam')");
        Assert.Equal("Class", _database.GetCalendarWeek(DateOnly.FromDateTime(DateTime.Today.AddDays(-2)), DateOnly.FromDateTime(DateTime.Today)).Single().EventType.ToString());

        // The first empty read could be a mistake, so it takes two.
        feed = Ics();
        await sync.RefreshAsync(id);
        await sync.RefreshAsync(id);

        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_events WHERE event_uid = 'ancient'"));
        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM calendar_events WHERE event_uid IN ('old-paper', 'old-lab')"));
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM item_history WHERE action = 'Past' AND title = 'Made up paper due'"));
        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM item_history WHERE title = 'MADE 101 Lab'"));
    }

    [Fact]
    public async Task A_304_and_a_same_hash_200_make_no_writes_until_a_new_day_starts()
    {
        var now = DateTimeOffset.Now;
        var id = _database.AddCalendar("Made up", Link, EventType.Deadline, DateTime.Now);
        var calendar = new FakeCalendar(request =>
        {
            if (request.Headers.Contains("If-None-Match"))
            {
                return new HttpResponseMessage(HttpStatusCode.NotModified);
            }

            var response = Ok(Feed("Paper"));
            response.Headers.ETag = new System.Net.Http.Headers.EntityTagHeaderValue("\"v1\"");
            return response;
        });
        var sync = new CalendarLinkSync(new HttpClient(calendar), _database, () => now, readTime: TestLimits.CalendarRead);
        await sync.RefreshAsync(id);
        Run("""
            CREATE TABLE writes (n INTEGER);
            INSERT INTO writes VALUES (0);
            CREATE TRIGGER count_insert AFTER INSERT ON calendar_events BEGIN UPDATE writes SET n = n + 1; END;
            CREATE TRIGGER count_update AFTER UPDATE ON calendar_events BEGIN UPDATE writes SET n = n + 1; END;
            CREATE TRIGGER count_delete AFTER DELETE ON calendar_events BEGIN UPDATE writes SET n = n + 1; END;
            """);

        // A 304.
        await sync.RefreshAsync(id);
        Assert.Equal(0, Scalar("SELECT n FROM writes"));

        // A 200 with the same body: Google and Outlook often ignore ETags.
        var plain = new FakeCalendar(_ => Ok(Feed("Paper")));
        var same = new CalendarLinkSync(new HttpClient(plain), _database, () => now, readTime: TestLimits.CalendarRead);
        await same.RefreshAsync(id);
        Assert.Equal(0, Scalar("SELECT n FROM writes"));

        // A new day asks again without the ETag and works out the window again.
        now = now.AddDays(1);
        await sync.RefreshAsync(id);
        Assert.Equal([false, true, false], calendar.Requests.Select(request => request.Headers.Contains("If-None-Match")));
        Assert.True(Scalar("SELECT n FROM writes") > 0);
    }

    [Fact]
    public async Task A_calendar_is_read_when_due_backs_off_after_failures_and_honors_retry_after()
    {
        var now = DateTimeOffset.Now;
        var status = HttpStatusCode.OK;
        TimeSpan? retryAfter = null;
        var id = _database.AddCalendar("Made up", Link, EventType.Deadline, DateTime.Now);
        var calendar = new FakeCalendar(_ =>
        {
            if (status == HttpStatusCode.OK)
            {
                return Ok(Feed("Paper"));
            }

            var response = new HttpResponseMessage(status);
            if (retryAfter is { } wait)
            {
                response.Headers.RetryAfter = new System.Net.Http.Headers.RetryConditionHeaderValue(wait);
            }

            return response;
        });
        var sync = new CalendarLinkSync(new HttpClient(calendar), _database, () => now, readTime: TestLimits.CalendarRead);

        await sync.SyncDueAsync();
        await sync.SyncDueAsync();
        Assert.Single(calendar.Requests);

        now = now.AddHours(1);
        status = HttpStatusCode.NotFound;
        await sync.SyncDueAsync();
        Assert.Equal(2, calendar.Requests.Count);
        Assert.Equal("The link was not found (404).", sync.LastError);
        Assert.Contains("Waypoint keeps what it had and tries again at", sync.Status(_database.GetCalendar(id)!));
        Assert.Equal(["Paper"], Titles());

        now = now.AddHours(1);
        await sync.SyncDueAsync();
        Assert.Equal(3, calendar.Requests.Count);

        // Two failures in a row: the next read waits two hours.
        now = now.AddHours(1);
        await sync.SyncDueAsync();
        Assert.Equal(3, calendar.Requests.Count);

        // A 503 that asks for six hours is waited out, though a third failure in a row alone waits four.
        now = now.AddHours(1);
        status = HttpStatusCode.ServiceUnavailable;
        retryAfter = TimeSpan.FromHours(6);
        await sync.SyncDueAsync();
        Assert.Equal(4, calendar.Requests.Count);
        now = now.AddHours(5);
        await sync.SyncDueAsync();
        Assert.Equal(4, calendar.Requests.Count);

        now = now.AddHours(1);
        status = HttpStatusCode.OK;
        await sync.SyncDueAsync();
        Assert.Equal(5, calendar.Requests.Count);
        Assert.Null(sync.LastError);
        Assert.StartsWith("Read at", sync.Status(_database.GetCalendar(id)!));
    }

    [Fact]
    public async Task The_same_event_in_two_calendars_shows_once_from_the_one_higher_in_the_list()
    {
        var feed = Feed("Paper");
        var (first, firstId, _) = Calendar(() => feed);
        var (second, secondId, _) = Calendar(() => feed, link: "https://example.test/other.ics");
        await first.RefreshAsync(firstId);
        await second.RefreshAsync(secondId);

        Assert.Equal(2, Scalar("SELECT COUNT(*) FROM calendar_events"));
        var shown = _database.GetOpenItems().Single();
        Assert.Equal(firstId, Scalar($"SELECT calendar_id FROM calendar_events WHERE id = {shown.Id}"));

        // With the first removed, the second's shows.
        _database.RemoveCalendar(firstId, DateTime.Now);
        Assert.Equal(secondId, Scalar($"SELECT calendar_id FROM calendar_events WHERE id = {_database.GetOpenItems().Single().Id}"));
    }

    [Fact]
    public async Task A_typed_item_and_the_same_calendar_event_show_as_one_row_and_done_on_either_marks_both()
    {
        var capture = _database.AddCapture("paper 2");
        _database.CompleteCapture(capture, [new SortedItem(ItemKind.Deadline, "Paper 2", Tomorrow, null)]);
        var (sync, id, _) = Calendar(() => Ics(AllDay("paper-2", "Paper 2 [MADE 101]", Tomorrow), AllDay("lab", "Lab report [MADE 101]", Tomorrow)));
        await sync.RefreshAsync(id);

        var rows = _database.GetOpenItems();
        Assert.Equal(["Lab report", "Paper 2"], rows.Select(item => item.Title).Order());
        var typed = rows.Single(item => item.Title == "Paper 2");
        Assert.Equal(ItemSource.Capture, typed.Source);

        _database.SetDone(typed, true);
        Assert.Equal(1, Scalar("SELECT done FROM calendar_events WHERE event_uid = 'paper-2'"));
        _database.SetDone(typed, false);
        Assert.Equal(0, Scalar("SELECT done FROM calendar_events WHERE event_uid = 'paper-2'"));
    }

    [Fact]
    public async Task Not_the_same_stays_split_across_reads()
    {
        var capture = _database.AddCapture("paper 2");
        _database.CompleteCapture(capture, [new SortedItem(ItemKind.Deadline, "Paper 2", Tomorrow, null)]);
        var (sync, id, _) = Calendar(() => Ics(AllDay("paper-2", "Paper 2 [MADE 101]", Tomorrow)));
        await sync.RefreshAsync(id);
        var typed = _database.GetOpenItems().Single();

        Assert.True(_database.SplitMatch(typed));
        await sync.RefreshAsync(id);
        Assert.Equal(2, _database.GetOpenItems().Count);

        // Done on one no longer marks the other.
        _database.SetDone(typed, true);
        Assert.Equal(0, Scalar("SELECT done FROM calendar_events WHERE event_uid = 'paper-2'"));
    }

    [Fact]
    public async Task Exams_and_appointments_get_reminders_by_type_and_none_when_the_calendar_says_so()
    {
        var day = DateTime.Today.AddDays(3);
        var feed = Ics(
            Timed("exam", "MADE 101 Midterm", day.AddHours(10), day.AddHours(11)),
            Timed("dentist", "Made up dentist", day.AddHours(14), day.AddHours(15), "LOCATION:412 Made Up Ave\r\n"),
            Timed("party", "Made up party", day.AddHours(19), day.AddHours(22)));
        var (sync, id, _) = Calendar(() => feed, usually: null);
        await sync.RefreshAsync(id);

        Assert.Equal(2, _database.PlanCalendarReminders(DateTime.Now));
        Assert.Equal(
            [day.AddHours(10).AddDays(-1), day.AddHours(9).AddMinutes(15)],
            ReminderTimes("exam"));
        Assert.Equal([day.AddDays(-1).AddHours(19), day.AddHours(13).AddMinutes(30)], ReminderTimes("dentist"));
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_reminders WHERE message LIKE 'Tomorrow: Made up dentist at 2:00 PM'"));
        Assert.Empty(ReminderTimes("party"));
        Assert.Equal(0, _database.PlanCalendarReminders(DateTime.Now));

        var other = _database.AddCalendar("Quiet", "https://example.test/quiet.ics", null, DateTime.Now);
        _database.SetCalendarOptions(other, null, 0, reminders: false, leaveAlerts: false);
        var quiet = new CalendarLinkSync(new HttpClient(new FakeCalendar(_ => Ok(Ics(Timed("exam-2", "MADE 102 Final exam", day.AddHours(8), day.AddHours(10)))))), _database, readTime: TestLimits.CalendarRead);
        await quiet.RefreshAsync(other);
        Assert.Equal(0, _database.PlanCalendarReminders(DateTime.Now));
    }

    private List<DateTime> ReminderTimes(string uid)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT r.remind_at FROM calendar_reminders r JOIN calendar_events e ON e.id = r.event_id WHERE e.event_uid = '{uid}' ORDER BY r.remind_at";
        using var reader = command.ExecuteReader();
        var times = new List<DateTime>();
        while (reader.Read())
        {
            times.Add(DateTime.Parse(reader.GetString(0), System.Globalization.CultureInfo.InvariantCulture));
        }

        return times;
    }

    [Fact]
    public async Task A_correction_to_hide_a_series_is_used_on_the_next_read()
    {
        var (sync, id, _) = Calendar(() => Feed("Paper", "Made up chores"));
        _database.SaveTypeRule(id, new TypeRule(TypeRuleScope.Series, "Made up chores", null, Hidden: true), DateTime.Now);
        await sync.RefreshAsync(id);

        Assert.Equal(["Paper"], Titles());
    }

    [Fact]
    public async Task Adding_names_the_calendar_from_itself_and_never_repeats_the_link()
    {
        var body = "BEGIN:VCALENDAR\r\nX-WR-CALNAME:Made Up Family\r\n" + AllDay("dinner", "Made up dinner", Tomorrow) + "END:VCALENDAR\r\n";
        var sync = new CalendarLinkSync(new HttpClient(new FakeCalendar(_ => Ok(body))), _database, readTime: TestLimits.CalendarRead);

        var reply = await sync.AddAsync("webcal://example.test/made-up.ics");

        Assert.True(reply.Ok);
        Assert.Equal("Added Made Up Family with 1 event. Waypoint reads it again every hour.", reply.Text);
        var calendar = _database.GetCalendar(reply.CalendarId!.Value)!;
        Assert.Equal(("Made Up Family", "example.test", (EventType?)null), (calendar.Name, calendar.Host, calendar.Usually));
        Assert.Equal(CalendarLinks.AlreadyAdded, (await sync.AddAsync(Link)).Text);

        var broken = new CalendarLinkSync(new HttpClient(new FakeCalendar(_ => new HttpResponseMessage(HttpStatusCode.NotFound))), _database, readTime: TestLimits.CalendarRead);
        var failed = await broken.AddAsync("https://example.test/secret-token-made-up.ics");
        Assert.False(failed.Ok);
        Assert.DoesNotContain("secret-token", failed.Text);
        Assert.Single(_database.GetCalendars());
    }

    [Fact]
    public void Captured_items_and_events_sort_together_by_date()
    {
        _database.ReplaceCalendarEvents([new CalendarEvent("a", "Second", null, Tomorrow.AddDays(1), null)]);
        var capture = _database.AddCapture("x");
        _database.CompleteCapture(capture,
        [
            new SortedItem(ItemKind.Task, "Undated", null, null),
            new SortedItem(ItemKind.Deadline, "First", Tomorrow, null),
        ]);

        Assert.Equal(["First", "Second", "Undated"], Titles());
    }

    [Fact]
    public void A_deadline_from_over_30_days_ago_is_hidden()
    {
        var longAgo = DateOnly.FromDateTime(DateTime.Now.AddDays(-32));
        _database.ReplaceCalendarEvents([new CalendarEvent("a", "Old quiz", null, longAgo, null)]);

        Assert.Empty(Titles());
    }

    [Fact]
    public async Task A_calendar_cut_off_partway_keeps_the_events_and_their_done_marks()
    {
        var whole = Feed("Paper", "Reading");
        var body = whole;
        var (sync, id, _) = Calendar(() => body);
        await sync.RefreshAsync(id);
        _database.SetDone(_database.GetOpenItems().Single(item => item.Title == "Reading"), true);

        body = whole[..whole.IndexOf("END:VEVENT", StringComparison.Ordinal)];
        Assert.False((await sync.RefreshAsync(id)).Ok);
        Assert.Equal(["Paper"], Titles());

        body = whole;
        Assert.True((await sync.RefreshAsync(id)).Ok);
        Assert.Equal(["Paper"], Titles());
    }
}
