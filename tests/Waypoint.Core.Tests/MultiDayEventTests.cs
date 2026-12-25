using System.Globalization;
using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.Core.Tests;

/// <summary>
/// All-day calendar events that cover several days, the end of the window a read cleans up, and calendar events' ids.
/// Made-up calendars and events only. No network.
/// </summary>
public sealed class MultiDayEventTests : IDisposable
{
    private readonly DateOnly _today = DateOnly.FromDateTime(DateTime.Now);
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private WaypointDatabase _database;

    public MultiDayEventTests() => _database = new WaypointDatabase(_path);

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

    private static string Ics(params string[] events) => "BEGIN:VCALENDAR\r\n" + string.Concat(events) + "END:VCALENDAR\r\n";

    /// <summary>An all-day event through <paramref name="last"/>, written with DTEND the day after, as calendars do.</summary>
    private static string Days(string uid, string title, DateOnly first, DateOnly last) =>
        $"BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{first:yyyyMMdd}\r\nDTEND;VALUE=DATE:{last.AddDays(1):yyyyMMdd}\r\nUID:{uid}\r\nSUMMARY:{title}\r\nEND:VEVENT\r\n";

    private async Task<(CalendarLinkSync Sync, long Id)> Read(Func<string> body, Func<DateTimeOffset>? clock = null)
    {
        var id = _database.AddCalendar("Made up family", $"https://example.test/{Guid.NewGuid()}.ics", EventType.Event, DateTime.Now);
        var sync = new CalendarLinkSync(new HttpClient(new FakeCalendar(body)), _database, clock, readTime: TestLimits.CalendarRead);
        await sync.RefreshAsync(id);
        return (sync, id);
    }

    private Task<(CalendarLinkSync Sync, long Id)> Trip(int from, int through) =>
        Read(() => Ics(Days("trip", "Made up trip", _today.AddDays(from), _today.AddDays(through))));

    private List<StoredItem> Open() => _database.GetOpenItems().Where(item => item.Title == "Made up trip").ToList();

    private void Run(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    private void AddStep(long eventId, string title)
    {
        var step = _database.AddByHand(new HandAddedItem(ItemKind.Task, title, _today), DateTime.Now).Item!;
        Run($"UPDATE items SET parent_event_id = {eventId} WHERE id = {step.Id}");
    }

    private long Scalar(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return Convert.ToInt64(command.ExecuteScalar(), CultureInfo.InvariantCulture);
    }

    [Theory]
    [InlineData(-1, 2, true)]
    [InlineData(-3, 0, true)]
    [InlineData(0, 3, true)]
    [InlineData(-3, -1, false)]
    public async Task An_event_under_way_is_on_to_do_once_under_today_through_its_last_day(int from, int through, bool shows)
    {
        await Trip(from, through);

        Assert.Equal(shows ? [_today] : [], Open().Select(item => item.DueDate!.Value));
    }

    [Fact]
    public async Task A_reminder_put_off_while_the_event_goes_on_still_comes()
    {
        await Trip(-1, 1);
        Run("INSERT INTO calendar_reminders (event_id, remind_at) SELECT id, '2020-01-01T09:00:00' FROM calendar_events");
        Assert.Single(_database.GetDueReminders(DateTime.Now), due => due.Item.Title == "Made up trip");

        Run($"UPDATE calendar_events SET due_date = '{_today.AddDays(-3):yyyy-MM-dd}', end_date = '{_today:yyyy-MM-dd}'");
        Assert.DoesNotContain(_database.GetDueReminders(DateTime.Now), due => due.Item.Title == "Made up trip");
    }

    [Fact]
    public async Task Week_has_an_event_in_every_week_it_touches_and_not_on_its_exclusive_end()
    {
        await Trip(1, 4);

        Assert.Single(_database.GetCalendarWeek(_today, _today.AddDays(6)));
        Assert.Single(_database.GetCalendarWeek(_today.AddDays(4), _today.AddDays(10)));
        Assert.Empty(_database.GetCalendarWeek(_today.AddDays(5), _today.AddDays(11)));
        Assert.Empty(_database.GetCalendarWeek(_today.AddDays(-6), _today));
    }

    [Fact]
    public async Task The_week_strip_shows_an_event_on_each_day_it_covers()
    {
        // Saturday through Tuesday, so it crosses into the next week.
        var saturday = _today.AddDays((DayOfWeek.Saturday - _today.DayOfWeek + 7) % 7);
        await Read(() => Ics(Days("trip", "Made up trip", saturday, saturday.AddDays(3))));
        List<DateOnly> On(DateOnly start) => WeekLayout.Build(start, [], _database.GetCalendarWeek(start, start.AddDays(6)), [], DateTime.Now)
            .Days.Where(day => day.AllDay.Count > 0).Select(day => day.Date).ToList();

        Assert.Equal([saturday], On(WeekLayout.StartOf(saturday)));
        Assert.Equal([saturday.AddDays(1), saturday.AddDays(2), saturday.AddDays(3)], On(saturday.AddDays(1)));
    }

    [Fact]
    public async Task An_event_under_way_is_never_marked_overdue_on_the_days_it_has_already_covered()
    {
        await Trip(-2, 1);
        var trip = Assert.Single(_database.GetCalendarWeek(_today, _today)) with { DueDate = _today.AddDays(-1) };

        Assert.Equal(ItemMark.Personal, ItemMarks.For(trip, _today));
        Assert.Contains(RowAction.Start, RowActions.For(trip, _today, movedFromFeed: false));
        Assert.Equal(ItemMark.Overdue, ItemMarks.For(trip, _today.AddDays(2)));
    }

    [Fact]
    public async Task An_event_checked_off_while_it_goes_on_stays_listed_once_and_can_be_unchecked()
    {
        await Trip(-2, 2);
        _database.SetDone(Open().Single(), true);
        Assert.Empty(Open());
        var finished = Assert.Single(_database.GetFinishedForList(DateTime.Now));
        Assert.Equal(_today, finished.DueDate);

        // It's still there, checked off, on its last day, however long ago it was checked.
        Run("UPDATE calendar_events SET done_at = '2020-01-01T09:00:00'");
        Assert.Single(_database.GetFinishedForList(DateTime.Now.AddDays(2)));
        Assert.Empty(_database.GetFinishedForList(DateTime.Now.AddDays(3)));

        _database.SetDone(finished, false);
        Assert.Single(Open());
        Assert.Empty(_database.GetFinishedForList(DateTime.Now));

        // Unchecked while it was still on, so it ends like any other event rather than staying listed.
        Assert.Empty(_database.GetFinishedForList(DateTime.Now.AddDays(5)));
    }

    [Fact]
    public async Task Moving_an_event_under_way_puts_it_on_one_day_and_the_calendars_dates_bring_all_of_it_back()
    {
        await Trip(-1, 2);
        var trip = Open().Single();

        _database.RescheduleItem(trip, _today.AddDays(1), null, DateTime.Now);
        Assert.Equal(_today.AddDays(1), Open().Single().DueDate);
        Assert.Empty(_database.GetCalendarWeek(_today.AddDays(2), _today.AddDays(8)));
        _database.ChangeItem(new ItemChange(ItemSource.Calendar, trip.Id, ChangeAction.UseFeedDate), DateTime.Now);

        Assert.Equal(_today, Open().Single().DueDate);
        Assert.Single(_database.GetCalendarWeek(_today.AddDays(2), _today.AddDays(8)));
    }

    [Fact]
    public async Task Undoing_a_move_of_several_rows_gives_an_event_back_its_calendars_dates()
    {
        await Trip(-1, 2);

        var moved = SeveralRows.Move(_database, Open(), _today.AddDays(1), DateTime.Now);
        moved.Undo!();

        Assert.False(_database.IsMovedFromFeed(Open().Single()));
        Assert.Equal(_today, Open().Single().DueDate);
    }

    [Fact]
    public async Task A_step_of_an_event_shows_until_the_events_last_day()
    {
        await Trip(0, 2);
        var trip = Open().Single();
        AddStep(trip.Id, "Made up packing");
        Assert.Contains(_database.GetOpenItems(), item => item.Title == "Made up packing");

        Run($"UPDATE calendar_events SET due_date = '{_today.AddDays(-1):yyyy-MM-dd}'");

        Assert.Contains(_database.GetOpenItems(), item => item.Title == "Made up packing");
    }

    [Theory]
    [InlineData(-3, -1, true)]
    [InlineData(-3, 0, false)]
    public async Task An_event_that_ended_yesterday_leaves_the_coming_week_quiet(int from, int through, bool quiet)
    {
        await Trip(from, through);

        Assert.Equal(quiet, _database.CalendarWeekIsQuiet(_today));
    }

    [Theory]
    [InlineData(-30)]
    [InlineData(-31)]
    public async Task An_all_day_event_still_in_the_calendar_is_kept_past_30_days(int day)
    {
        // Read at noon 29 days after it, and again at noon as it turns 30 or 31 days old.
        var noon = new DateTimeOffset(_today.ToDateTime(new TimeOnly(12, 0)));
        var clock = noon.AddDays(day + 29);
        var body = Ics(Days("picnic", "Made up picnic", _today.AddDays(day), _today.AddDays(day)));
        var (sync, id) = await Read(() => body, () => clock);
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_events"));

        clock = noon;
        await sync.RefreshAsync(id);
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_events"));
    }

    [Fact]
    public async Task An_all_day_event_29_days_old_that_left_the_calendar_still_goes()
    {
        var body = Ics(Days("picnic", "Made up picnic", _today.AddDays(-29), _today.AddDays(-29)));
        var (sync, id) = await Read(() => body);
        Assert.Equal(1, Scalar("SELECT COUNT(*) FROM calendar_events"));

        body = Ics(Days("other", "Made up other", _today, _today));
        await sync.RefreshAsync(id);

        Assert.Equal(0, Scalar("SELECT COUNT(*) FROM calendar_events WHERE event_uid = 'picnic'"));
    }

    [Fact]
    public async Task A_deleted_events_id_is_never_given_to_another()
    {
        var body = Ics(Days("trip", "Made up trip", _today, _today));
        var (sync, id) = await Read(() => body);
        var trip = Open().Single();
        AddStep(trip.Id, "Made up packing");
        _database.SetDone(trip, true);

        body = Ics();
        await sync.RefreshAsync(id);
        body = Ics(Days("party", "Made up party", _today, _today));
        await sync.RefreshAsync(id);

        var party = _database.GetOpenItems().Single(item => item.Title == "Made up party");
        Assert.True(party.Id > trip.Id);
        Assert.DoesNotContain(_database.GetOpenItems(), item => item.Title == "Made up packing");

        // Deleting the old event's History row never reaches the new event.
        _database.DeleteHistoryItem(_database.GetHistory().Single(entry => entry.Title == "Made up trip"), DateTime.Now);
        Assert.Contains(_database.GetOpenItems(), item => item.Title == "Made up party");
    }

    [Fact]
    public async Task An_id_stays_used_after_a_restart_even_with_nothing_else_pointing_at_it()
    {
        var body = Ics(Days("trip", "Made up trip", _today, _today));
        var (sync, id) = await Read(() => body);
        var used = Open().Single().Id;
        body = Ics();
        await sync.RefreshAsync(id);

        _database = new WaypointDatabase(_path);
        body = Ics(Days("party", "Made up party", _today, _today));
        await new CalendarLinkSync(new HttpClient(new FakeCalendar(() => body)), _database, readTime: TestLimits.CalendarRead).RefreshAsync(id);

        Assert.True(_database.GetOpenItems().Single(item => item.Title == "Made up party").Id > used);
    }

    [Fact]
    public async Task An_older_database_starts_above_the_ids_its_history_and_steps_point_at()
    {
        _database.AddByHand(new HandAddedItem(ItemKind.Task, "Made up step", _today), DateTime.Now);
        Run("""
            DELETE FROM preferences WHERE key LIKE 'calendar_event%';
            INSERT INTO item_history (happened_at, action, source, item_id, kind, title) VALUES ('2026-12-01T09:00:00', 'Done', 'Calendar', 41, 'Deadline', 'Made up paper');
            UPDATE items SET parent_event_id = 57;
            """);

        _database = new WaypointDatabase(_path);
        await Trip(0, 0);

        Assert.Equal(58, Open().Single().Id);
    }

    [Fact]
    public async Task A_calendar_read_again_and_again_doesnt_use_up_ids()
    {
        var body = Ics(Days("trip", "Made up trip", _today, _today));
        var (sync, id) = await Read(() => body);
        var used = Open().Single().Id;
        for (var read = 0; read < 3; read++)
        {
            body += "\r\n";
            await sync.RefreshAsync(id);
        }

        body = Ics(Days("trip", "Made up trip", _today, _today), Days("party", "Made up party", _today, _today));
        await sync.RefreshAsync(id);

        Assert.Equal(used + 1, _database.GetOpenItems().Single(item => item.Title == "Made up party").Id);
    }
}
