using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Each calendar is a To do filter with its course codes nested under it (docs/design/general-calendar-plan.md 2.4), with
/// made-up calendars and events only.
/// </summary>
public sealed class CalendarFilterTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly DateTime _day = DateTime.Today.AddDays(2);

    public CalendarFilterTests() => _database = new WaypointDatabase(_path);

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

    private static string Timed(string uid, string title, DateTime start) =>
        $"BEGIN:VEVENT\r\nDTSTART:{start.ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nDTEND:{start.AddHours(1).ToUniversalTime():yyyyMMdd'T'HHmmss'Z'}\r\nUID:{uid}\r\nSUMMARY:{title}\r\nEND:VEVENT\r\n";

    private async Task<long> Add(string name, params string[] events)
    {
        var id = _database.AddCalendar(name, $"https://example.test/{Guid.NewGuid()}.ics", null, DateTime.Now);
        var body = "BEGIN:VCALENDAR\r\n" + string.Concat(events) + "END:VCALENDAR\r\n";
        await new CalendarLinkSync(new HttpClient(new FakeCalendar(body)), _database, readTime: TestLimits.CalendarRead).RefreshAsync(id);
        return id;
    }

    /// <summary>A made-up school with two courses, and a family calendar with a party and one more MADE 101 event.</summary>
    private async Task<(long School, long Family)> Read()
    {
        var school = await Add("Made up school",
            Timed("paper", "Paper 2 [MADE 101 - Fall 2026]", _day.AddHours(10)),
            Timed("quiz", "Quiz 1 [MADE 220]", _day.AddHours(13)));
        var family = await Add("Made up family",
            Timed("party", "Made up party", _day.AddHours(18)),
            Timed("study", "Study group [MADE 101]", _day.AddDays(1).AddHours(18)));
        return (school, family);
    }

    private bool Shows(ToDoFilter filter, StoredItem item)
    {
        var calendars = _database.GetEventCalendars();
        return ToDoFilters.Matches(filter, item, null, found => calendars.TryGetValue(found.Id, out var calendar) ? calendar : null);
    }

    private StoredItem Open(string title) => _database.GetOpenItems()
        .Concat(_database.GetCalendarWeek(DateOnly.FromDateTime(_day), DateOnly.FromDateTime(_day.AddDays(1))))
        .First(item => item.Title == title);

    [Fact]
    public async Task Each_calendar_is_a_filter_in_settings_order_with_its_course_codes_under_the_first_calendar_that_has_them()
    {
        var (school, family) = await Read();

        var filters = _database.GetCalendarFilters();

        Assert.Equal([("Made up school", school), ("Made up family", family)], filters.Select(filter => (filter.Name, filter.Id)));
        Assert.All(filters, filter => Assert.Equal(FilterSource.Calendar, filter.Source));
        Assert.Equal(["MADE 101", "MADE 220"], filters[0].Groups);
        Assert.Empty(filters[1].Groups!);
        Assert.Contains(_database.GetToDoFilters(), filter => filter.Source == FilterSource.Group && filter.Course == "MADE 101");
    }

    [Fact]
    public async Task A_calendar_filter_holds_its_events_and_its_groups_and_Personal_holds_typed_items_only()
    {
        await Read();
        var filters = _database.GetCalendarFilters();
        var (school, family) = (filters[0], filters[1]);
        var personal = _database.GetToDoFilters().Single(filter => filter.Source == FilterSource.Personal);
        _database.CompleteCapture(_database.AddCapture("water plants"), [new SortedItem(ItemKind.Task, "water plants", DateOnly.FromDateTime(_day), null)]);

        Assert.True(Shows(school, Open("Paper 2")));
        Assert.True(Shows(school, Open("Study group")));
        Assert.False(Shows(school, Open("Made up party")));
        Assert.True(Shows(family, Open("Made up party")));
        Assert.True(Shows(family, Open("Study group")));
        Assert.False(Shows(personal, Open("Made up party")));
        Assert.True(Shows(personal, Open("water plants")));
        Assert.False(Shows(school, Open("water plants")));
    }

    [Fact]
    public async Task A_group_moves_to_the_next_calendar_when_the_first_is_removed_or_its_events_hidden()
    {
        var (school, _) = await Read();

        _database.CorrectSeries(_database.GetOpenItems().Single(item => item.Title == "Paper 2").Id, null, hide: true, DateTime.Now);
        var filters = _database.GetCalendarFilters();
        Assert.Equal(["MADE 220"], filters[0].Groups);
        Assert.Equal(["MADE 101"], filters[1].Groups);

        _database.RemoveCalendar(school, DateTime.Now);
        Assert.Equal(["Made up family"], _database.GetCalendarFilters().Select(filter => filter.Name));
    }
}
