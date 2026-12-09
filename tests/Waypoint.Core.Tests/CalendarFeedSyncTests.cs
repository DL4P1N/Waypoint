using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

public sealed class CalendarFeedSyncTests : IDisposable
{
    // Read once per test rather than once per run, so a run that goes past midnight still sees one day in each test.
    private readonly DateOnly Tomorrow = DateOnly.FromDateTime(DateTime.Now.AddDays(1));

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public CalendarFeedSyncTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class FakeFeed(Func<string> body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body()) });
    }

    private CalendarFeedSync Sync(Func<string> body) => new(new HttpClient(new FakeFeed(body)), _database, "https://example.test/feed.ics");

    private string Feed(params string[] titles) =>
        "BEGIN:VCALENDAR\r\n"
        + string.Concat(titles.Select(title =>
            $"BEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{Tomorrow:yyyyMMdd}\r\nUID:{title}\r\nSUMMARY:{title}\r\nEND:VEVENT\r\n"))
        + "END:VCALENDAR\r\n";

    private IEnumerable<string> Titles() => _database.GetOpenItems().Select(item => item.Title);

    [Fact]
    public async Task Feed_events_appear_as_deadlines()
    {
        await Sync(() => Feed("Quiz")).SyncAsync();

        var item = _database.GetOpenItems().Single();
        Assert.Equal(ItemKind.Deadline, item.Kind);
        Assert.Equal(ItemSource.Calendar, item.Source);
    }

    [Fact]
    public async Task Syncing_twice_does_not_duplicate_events()
    {
        var sync = Sync(() => Feed("Quiz"));

        await sync.SyncAsync();
        await sync.SyncAsync();

        Assert.Equal(["Quiz"], Titles());
    }

    [Fact]
    public async Task Checked_off_events_stay_checked_off_after_a_sync()
    {
        var sync = Sync(() => Feed("Quiz"));
        await sync.SyncAsync();

        _database.SetDone(_database.GetOpenItems().Single(), true);
        await sync.SyncAsync();

        Assert.Empty(Titles());
    }

    [Fact]
    public async Task Events_removed_from_the_feed_are_removed()
    {
        var feed = Feed("Quiz", "Paper");
        var sync = Sync(() => feed);
        await sync.SyncAsync();

        feed = Feed("Paper");
        await sync.SyncAsync();

        Assert.Equal(["Paper"], Titles());
    }

    [Fact]
    public async Task A_bad_response_keeps_existing_events_and_records_the_error()
    {
        var feed = Feed("Quiz");
        var sync = Sync(() => feed);
        await sync.SyncAsync();

        feed = "<html>Sign in</html>";
        await sync.SyncAsync();

        Assert.Equal(["Quiz"], Titles());
        Assert.NotNull(sync.LastError);
    }

    /// <summary>Answers with whatever the test says, and keeps the requests to look at.</summary>
    private sealed class CountingFeed(Func<HttpRequestMessage, HttpResponseMessage> answer) : HttpMessageHandler
    {
        public List<HttpRequestMessage> Requests { get; } = [];

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Requests.Add(request);
            return Task.FromResult(answer(request));
        }
    }

    [Fact]
    public async Task A_zoned_event_shows_and_a_repeating_one_waits_for_calendar_links()
    {
        var feed = string.Join(
            "\r\n",
            "BEGIN:VCALENDAR",
            "BEGIN:VEVENT",
            $"DTSTART;VALUE=DATE:{Tomorrow:yyyyMMdd}",
            "RRULE:FREQ=WEEKLY;COUNT=3",
            "UID:club",
            "SUMMARY:Made-up club",
            "END:VEVENT",
            "BEGIN:VEVENT",
            $"DTSTART;TZID=America/Chicago:{Tomorrow:yyyyMMdd}T120000",
            "UID:lunch",
            "SUMMARY:Made-up lunch",
            "END:VEVENT",
            "END:VCALENDAR",
            "");

        await Sync(() => feed).SyncAsync();

        // The single feed shows every row as something due, so a weekly club would fill To do.
        Assert.Equal(["Made-up lunch"], Titles());
    }

    [Fact]
    public async Task The_feed_is_read_when_due_and_waits_longer_after_each_failure()
    {
        var now = DateTimeOffset.Now;
        var status = HttpStatusCode.OK;
        var calendar = new CountingFeed(_ => status == HttpStatusCode.OK
            ? new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(Feed("Quiz")) }
            : new HttpResponseMessage(status));
        var sync = new CalendarFeedSync(new HttpClient(calendar), _database, "https://example.test/feed.ics", () => now);

        await sync.SyncIfDueAsync();
        await sync.SyncIfDueAsync();
        Assert.Single(calendar.Requests);

        now = now.AddHours(1);
        status = HttpStatusCode.NotFound;
        await sync.SyncIfDueAsync();
        Assert.Equal(2, calendar.Requests.Count);
        Assert.Equal("The link was not found (404).", sync.LastError);
        Assert.Equal(["Quiz"], Titles());

        now = now.AddHours(1);
        await sync.SyncIfDueAsync();
        Assert.Equal(3, calendar.Requests.Count);

        // Two failures in a row: the next read waits two hours.
        now = now.AddHours(1);
        await sync.SyncIfDueAsync();
        Assert.Equal(3, calendar.Requests.Count);

        now = now.AddHours(1);
        status = HttpStatusCode.OK;
        await sync.SyncIfDueAsync();
        Assert.Equal(4, calendar.Requests.Count);
        Assert.Null(sync.LastError);
    }

    [Fact]
    public async Task An_unchanged_feed_is_asked_for_with_its_etag_until_a_new_day_starts()
    {
        var now = DateTimeOffset.Now;
        var calendar = new CountingFeed(request =>
        {
            if (request.Headers.Contains("If-None-Match"))
            {
                return new HttpResponseMessage(HttpStatusCode.NotModified);
            }

            var response = new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(Feed("Quiz")) };
            response.Headers.ETag = new System.Net.Http.Headers.EntityTagHeaderValue("\"v1\"");
            return response;
        });
        var sync = new CalendarFeedSync(new HttpClient(calendar), _database, "https://example.test/feed.ics", () => now);

        await sync.SyncAsync();
        await sync.SyncAsync();
        now = now.AddDays(1);
        await sync.SyncAsync();

        Assert.Equal([false, true, false], calendar.Requests.Select(request => request.Headers.Contains("If-None-Match")));
        Assert.Equal(["Quiz"], Titles());
    }

    [Fact]
    public void Past_events_are_hidden()
    {
        var yesterday = DateOnly.FromDateTime(DateTime.Now.AddDays(-1));
        _database.ReplaceCalendarEvents([new CalendarEvent("a", "Old quiz", null, yesterday, null)]);

        Assert.Empty(Titles());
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
}
