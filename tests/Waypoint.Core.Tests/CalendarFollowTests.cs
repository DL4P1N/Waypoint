using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// A typed item standing in for a calendar event (docs/design/general-calendar-plan.md 2.5): it follows the event to a new
/// date with Undo, it sits under that calendar's filter, and To do says when the calendars have nothing for a week.
/// Made-up calendars and events only. No network.
/// </summary>
public sealed class CalendarFollowTests : IDisposable
{
    private readonly DateOnly _today = DateOnly.FromDateTime(DateTime.Now);
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public CalendarFollowTests() => _database = new WaypointDatabase(_path);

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

    private static string AllDay(string uid, string title, DateOnly day) =>
        $"BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{day:yyyyMMdd}\r\nUID:{uid}\r\nSUMMARY:{title}\r\nEND:VEVENT\r\n";

    private (CalendarLinkSync Sync, long Id) Calendar(string name, Func<string> body)
    {
        var id = _database.AddCalendar(name, $"https://example.test/{Guid.NewGuid()}.ics", EventType.Deadline, DateTime.Now);
        return (new CalendarLinkSync(new HttpClient(new FakeCalendar(body)), _database, readTime: TestLimits.CalendarRead), id);
    }

    private StoredItem Typed(string title, DateOnly day)
    {
        _database.CompleteCapture(_database.AddCapture(title), [new SortedItem(ItemKind.Deadline, title, day, null)]);
        return _database.GetOpenItems().Single(item => item.Source == ItemSource.Capture && item.Title == title);
    }

    private DateOnly? DateOf(long id) => _database.GetOpenItems().Single(item => item.Source == ItemSource.Capture && item.Id == id).DueDate;

    [Fact]
    public async Task A_typed_item_follows_its_calendar_event_to_a_new_date_and_says_so()
    {
        var day = _today.AddDays(2);
        var paper = Typed("Paper 2", day);
        var (sync, id) = Calendar("Made up school", () => Ics(AllDay("paper-2", "Paper 2 [MADE 101]", day)));
        await sync.RefreshAsync(id);
        Assert.Empty(_database.TakeCalendarFollows());

        day = _today.AddDays(4);
        await sync.RefreshAsync(id);

        Assert.Equal(_today.AddDays(4), DateOf(paper.Id));
        var follow = Assert.Single(_database.TakeCalendarFollows());
        Assert.Equal(new CalendarFollow(paper.Id, "Paper 2", _today.AddDays(2), _today.AddDays(4), "Made up school"), follow);
        Assert.Empty(_database.TakeCalendarFollows());
        Assert.True(_database.GetCalendarMatches().ContainsKey(paper.Id));
    }

    [Fact]
    public async Task An_item_the_user_moved_stays_where_they_put_it()
    {
        var day = _today.AddDays(2);
        var paper = Typed("Paper 2", day);
        var (sync, id) = Calendar("Made up school", () => Ics(AllDay("paper-2", "Paper 2 [MADE 101]", day)));
        await sync.RefreshAsync(id);
        _database.RescheduleItem(paper, _today.AddDays(3), null, DateTime.Now);

        day = _today.AddDays(5);
        await sync.RefreshAsync(id);

        Assert.Equal(_today.AddDays(3), DateOf(paper.Id));
        Assert.Empty(_database.TakeCalendarFollows());
    }

    [Fact]
    public async Task Undo_puts_the_item_back_and_it_stops_following_that_event()
    {
        var day = _today.AddDays(2);
        var paper = Typed("Paper 2", day);
        var (sync, id) = Calendar("Made up school", () => Ics(AllDay("paper-2", "Paper 2 [MADE 101]", day)));
        await sync.RefreshAsync(id);
        day = _today.AddDays(4);
        await sync.RefreshAsync(id);

        _database.KeepItemDates(_database.TakeCalendarFollows(), DateTime.Now);
        Assert.Equal(_today.AddDays(2), DateOf(paper.Id));

        // Even when the event comes back to the item's day and leaves again, the item stays.
        day = _today.AddDays(2);
        await sync.RefreshAsync(id);
        day = _today.AddDays(6);
        await sync.RefreshAsync(id);

        Assert.Equal(_today.AddDays(2), DateOf(paper.Id));
        Assert.Empty(_database.TakeCalendarFollows());
        Assert.True(_database.GetCalendarMatches().ContainsKey(paper.Id));
    }

    [Fact]
    public void The_bar_names_the_item_the_new_day_and_the_calendar()
    {
        var today = new DateOnly(2026, 12, 14);
        CalendarFollow Moved(string title, int days) => new(1, title, today, today.AddDays(days), "Made up school");

        Assert.Equal("today", CalendarFollows.Day(today, today));
        Assert.Equal("tomorrow", CalendarFollows.Day(today.AddDays(1), today));
        Assert.Equal("Friday", CalendarFollows.Day(today.AddDays(4), today));
        Assert.Equal("Mon, Dec 21", CalendarFollows.Day(today.AddDays(7), today));
        Assert.Equal("Sat, Dec 12", CalendarFollows.Day(today.AddDays(-2), today));
        Assert.Equal("Moved Paper 2 to Friday, as Made up school says.", CalendarFollows.Message([Moved("Paper 2", 4)], today));
        Assert.Equal("Moved 2 items to new days, as your calendars say.", CalendarFollows.Message([Moved("Paper 2", 4), Moved("Quiz 1", 1)], today));
    }

    [Fact]
    public async Task The_quiet_week_note_shows_only_with_a_read_calendar_and_nothing_in_the_next_7_days()
    {
        Assert.False(_database.CalendarWeekIsQuiet(_today));

        var day = _today.AddDays(7);
        var (sync, id) = Calendar("Made up school", () => Ics(AllDay("far", "Paper 9", day)));
        Assert.False(_database.CalendarWeekIsQuiet(_today));

        await sync.RefreshAsync(id);
        Assert.True(_database.CalendarWeekIsQuiet(_today));

        // A typed item standing in for the event still counts as something from the calendar.
        Typed("Paper 9", _today.AddDays(6));
        day = _today.AddDays(6);
        await sync.RefreshAsync(id);
        Assert.Single(_database.GetCalendarMatches());
        Assert.False(_database.CalendarWeekIsQuiet(_today));

        _database.RemoveCalendar(id, DateTime.Now);
        Assert.False(_database.CalendarWeekIsQuiet(_today));
    }

    [Fact]
    public async Task A_typed_item_standing_in_for_an_event_is_under_that_calendar_and_its_course_not_Personal()
    {
        var day = _today.AddDays(2);
        var paper = Typed("Paper 2", day);
        var plants = Typed("Water plants", day);
        var (school, schoolId) = Calendar("Made up school", () => Ics(AllDay("paper-2", "Paper 2 [MADE 101]", day)));
        var (family, familyId) = Calendar("Made up family", () => Ics(AllDay("party", "Made up party", day)));
        await school.RefreshAsync(schoolId);
        await family.RefreshAsync(familyId);

        var standIns = _database.GetCalendarStandIns();
        Assert.Equal(new CalendarStandIn(schoolId, "MADE 101"), standIns[paper.Id]);
        bool Shows(ToDoFilter filter, StoredItem item) => ToDoFilters.Matches(filter, item, null, null, found => standIns.GetValueOrDefault(found.Id));

        var calendars = _database.GetCalendarFilters();
        var personal = _database.GetToDoFilters().Single(filter => filter.Source == FilterSource.Personal);
        var group = new ToDoFilter(0, "MADE 101", FilterSource.Group, "MADE 101", 0);
        Assert.True(Shows(calendars.Single(filter => filter.Id == schoolId), paper));
        Assert.False(Shows(calendars.Single(filter => filter.Id == familyId), paper));
        Assert.True(Shows(group, paper));
        Assert.False(Shows(personal, paper));
        Assert.True(Shows(personal, plants));
        Assert.False(Shows(calendars.Single(filter => filter.Id == schoolId), plants));
        Assert.Contains("MADE 101", calendars.Single(filter => filter.Id == schoolId).Groups!);
    }
}
