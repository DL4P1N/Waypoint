using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// A typed item that is the same thing as a calendar event (docs/design/general-calendar-plan.md 2.5) is one row, the
/// typed one, and stays so through later reads of the calendar: nothing the user typed, ticked or edited is lost, and
/// nothing of theirs is deleted when the calendar changes its mind. Made-up calendars and events only. No network.
/// </summary>
public sealed class TypedItemAndCalendarTests : IDisposable
{
    private readonly DateOnly _today = DateOnly.FromDateTime(DateTime.Now);
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly CalendarLinkSync _sync;
    private readonly long _calendar;
    private string _events = "";

    public TypedItemAndCalendarTests()
    {
        _database = new WaypointDatabase(_path);
        _calendar = _database.AddCalendar("Made up school", "https://example.test/made-up.ics", EventType.Deadline, DateTime.Now);
        _sync = new CalendarLinkSync(new HttpClient(new FakeCalendar(() => $"BEGIN:VCALENDAR\r\n{_events}END:VCALENDAR\r\n")), _database, readTime: TestLimits.CalendarRead);
    }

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

    private static string AllDay(string uid, string title, DateOnly day) =>
        $"BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{day:yyyyMMdd}\r\nUID:{uid}\r\nSUMMARY:{title}\r\nEND:VEVENT\r\n";

    private static string Timed(string uid, string title, DateOnly day, int hour, int minutes = 60)
    {
        var start = day.ToDateTime(new TimeOnly(hour, 0));
        return $"BEGIN:VEVENT\r\nDTSTART:{start:yyyyMMdd'T'HHmmss}\r\nDTEND:{start.AddMinutes(minutes):yyyyMMdd'T'HHmmss}\r\nUID:{uid}\r\nSUMMARY:{title}\r\nEND:VEVENT\r\n";
    }

    private Task Read(string events)
    {
        _events = events;
        return _sync.RefreshAsync(_calendar);
    }

    private StoredItem Typed(ItemKind kind, string title, DateOnly day, TimeOnly? time = null)
    {
        _database.CompleteCapture(_database.AddCapture(title), [new SortedItem(kind, title, day, null, time)]);
        return _database.GetOpenItems().Single(item => item.Source == ItemSource.Capture && item.Title == title);
    }

    /// <summary>To do's top rows, each as where it's from and its title.</summary>
    private List<(ItemSource Source, string Title)> Rows() =>
        _database.GetOpenItems(_today).Where(item => item.ParentRef is null).Select(item => (item.Source, item.Title))
            .OrderBy(row => row.Title, StringComparer.Ordinal).ThenBy(row => row.Source).ToList();

    private long EventId(string uid)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT id FROM calendar_events WHERE event_uid = $uid";
        command.Parameters.AddWithValue("$uid", uid);
        return (long)command.ExecuteScalar()!;
    }

    private StoredItem Open(long id) => _database.GetOpenItems(_today).Single(item => item.Source == ItemSource.Capture && item.Id == id);

    [Fact]
    public async Task The_typed_item_is_the_one_row_and_what_was_typed_and_edited_stays_through_later_reads()
    {
        var day = _today.AddDays(2);
        var paper = Typed(ItemKind.Deadline, "Paper 2", day, new TimeOnly(17, 0));
        var events = AllDay("paper-2", "Paper 2 [MADE 101]", day) + AllDay("quiz", "Made up quiz", day);

        await Read(events);

        Assert.Equal([(ItemSource.Calendar, "Made up quiz"), (ItemSource.Capture, "Paper 2")], Rows());
        Assert.Equal("Made up school", _database.GetCalendarMatches()[paper.Id]);

        // The user renames it, breaks it into steps and ticks one, and the calendar is read again, twice.
        _database.ChangeItem(new ItemChange(ItemSource.Capture, paper.Id, ChangeAction.Update, Title: "Paper 2, final draft"), DateTime.Now);
        var steps = _database.AddSteps(Open(paper.Id), ["Outline", "Write it"], DateTime.Now).Steps;
        _database.SetDone(steps[0], true);
        await Read(events);
        await Read(events);

        Assert.Equal([(ItemSource.Calendar, "Made up quiz"), (ItemSource.Capture, "Paper 2, final draft")], Rows());
        var kept = Open(paper.Id);
        Assert.Equal((day, new TimeOnly(17, 0)), (kept.DueDate, kept.DueAt is { } at ? TimeOnly.FromDateTime(at.LocalDateTime) : (TimeOnly?)null));
        Assert.Equal(["Write it"], _database.GetOpenItems(_today).Where(item => item.ParentRef is not null).Select(item => item.Title));
        Assert.Equal("Made up school", _database.GetCalendarMatches()[paper.Id]);
    }

    [Fact]
    public async Task Ticking_either_marks_both_and_a_later_read_brings_neither_back()
    {
        var day = _today.AddDays(2);
        var paper = Typed(ItemKind.Deadline, "Paper 2", day);
        var events = AllDay("paper-2", "Paper 2 [MADE 101]", day);
        await Read(events);

        _database.SetDone(paper, true);
        await Read(events);
        Assert.Empty(Rows());

        // Opened again, it's one row again, still the typed one.
        _database.SetDone(paper, false);
        await Read(events);
        Assert.Equal([(ItemSource.Capture, "Paper 2")], Rows());
        Assert.True(_database.GetCalendarMatches().ContainsKey(paper.Id));
    }

    [Fact]
    public async Task An_event_that_leaves_the_calendar_or_changes_its_name_or_time_leaves_the_typed_item_as_it_was()
    {
        var day = _today.AddDays(2);
        var visit = Typed(ItemKind.Event, "Dentist", day, new TimeOnly(14, 0));
        await Read(Timed("dentist", "Dentist", day, 14));
        _database.CorrectSeries(EventId("dentist"), EventType.Appointment, hide: false, DateTime.Now);
        await Read(Timed("dentist", "Dentist", day, 14));
        Assert.Equal([(ItemSource.Capture, "Dentist")], Rows());

        // The calendar renames it and moves it an hour and a half on the same day: still one row, the typed one, as typed.
        await Read(Timed("dentist", "Dentist checkup, made up", day, 15, 90));
        var kept = Open(visit.Id);
        Assert.Equal([(ItemSource.Capture, "Dentist")], Rows());
        Assert.Equal(new TimeOnly(14, 0), TimeOnly.FromDateTime(kept.DueAt!.Value.LocalDateTime));

        // The calendar drops it: the typed item is still there, on its own. An empty calendar only counts the second time.
        await Read("");
        await Read("");
        Assert.Equal([(ItemSource.Capture, "Dentist")], Rows());
        Assert.Empty(_database.GetCalendarMatches());
        Assert.Empty(_database.TakeCalendarFollows());
    }

    [Fact]
    public async Task Not_the_same_splits_them_for_good_and_an_item_typed_later_is_matched_at_the_next_read()
    {
        var day = _today.AddDays(2);
        var paper = Typed(ItemKind.Deadline, "Paper 2", day);
        var events = AllDay("paper-2", "Paper 2 [MADE 101]", day) + AllDay("lab", "Lab report [MADE 101]", day);
        await Read(events);

        Assert.True(_database.SplitMatch(paper));
        await Read(events);
        await Read(events);
        Assert.Equal([(ItemSource.Calendar, "Lab report"), (ItemSource.Capture, "Paper 2"), (ItemSource.Calendar, "Paper 2")], Rows());

        // Typed after the calendar was read, it's a second row until the calendar is read again.
        var lab = Typed(ItemKind.Deadline, "Lab report", day);
        Assert.Equal(2, Rows().Count(row => row.Title == "Lab report"));
        await Read(events);
        Assert.Equal([(ItemSource.Capture, "Lab report"), (ItemSource.Capture, "Paper 2"), (ItemSource.Calendar, "Paper 2")], Rows());
        Assert.True(_database.GetCalendarMatches().ContainsKey(lab.Id));
    }

    [Fact]
    public async Task Deleting_the_one_row_takes_it_off_To_do_without_the_calendars_event_popping_up_and_Undo_brings_the_row_back()
    {
        var day = _today.AddDays(2);
        var paper = Typed(ItemKind.Deadline, "Paper 2", day);
        var events = AllDay("paper-2", "Paper 2 [MADE 101]", day);
        await Read(events);
        Assert.Equal([(ItemSource.Capture, "Paper 2")], Rows());

        // The row stood for both, so deleting it doesn't leave the calendar's copy in its place, after a read either.
        var deleted = _database.DeleteItem(paper, DateTime.Now);
        Assert.NotNull(deleted);
        await Read(events);
        Assert.Empty(Rows());

        _database.UndoDelete(deleted, DateTime.Now);
        await Read(events);
        Assert.Equal([(ItemSource.Capture, "Paper 2")], Rows());
        Assert.True(_database.GetCalendarMatches().ContainsKey(paper.Id));
    }
}
