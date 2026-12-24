using System.Net;
using System.Reflection;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>On their own, since the zone they change is the one every test's clock uses.</summary>
[CollectionDefinition(nameof(ZoneChangeTests), DisableParallelization = true)]
public sealed class ZoneChangeCollection;

/// <summary>The PC moving to another time zone while Waypoint runs. Only .NET's own copy of the zone is changed here, never Windows'.</summary>
[Collection(nameof(ZoneChangeTests))]
public sealed class ZoneChangeTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-zone-{Guid.NewGuid():N}");
    private readonly WaypointDatabase _database;

    public ZoneChangeTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "test.db"));
    }

    public void Dispose()
    {
        TimeZoneInfo.ClearCachedData();
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    /// <summary>What .NET has after Windows moved and its copy was read again.</summary>
    private static TimeZoneInfo Move()
    {
        var there = TimeZoneInfo.FindSystemTimeZoneById(TimeZoneInfo.Local.BaseUtcOffset == TimeSpan.FromHours(9) ? "UTC" : "Tokyo Standard Time");
        TimeZoneInfo.ClearCachedData();
        var cached = typeof(TimeZoneInfo).GetField("s_cachedData", BindingFlags.NonPublic | BindingFlags.Static)!.GetValue(null)!;
        cached.GetType().GetField("_localTimeZone", BindingFlags.NonPublic | BindingFlags.Instance)!.SetValue(cached, there);
        Assert.Same(there, TimeZoneInfo.Local);
        return there;
    }

    [Fact]
    public async Task A_calendar_is_read_whole_and_shown_in_the_new_zone()
    {
        var asked = new List<bool>();
        // 11:30 PM UTC in two weeks is that day or the next, depending on the zone.
        var day = DateTime.UtcNow.Date.AddDays(14);
        var id = _database.AddCalendar("Made up", "https://example.test/made-up.ics", EventType.Deadline, DateTime.Now);
        var now = DateTimeOffset.UtcNow;
        var sync = new CalendarLinkSync(new HttpClient(new Feed(request =>
        {
            asked.Add(request.Headers.Contains("If-None-Match"));
            if (asked[^1])
            {
                return new HttpResponseMessage(HttpStatusCode.NotModified);
            }

            var response = new HttpResponseMessage(HttpStatusCode.OK)
            {
                Content = new StringContent($"BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART:{day:yyyyMMdd}T233000Z\r\nDTEND:{day:yyyyMMdd}T233000Z\r\nUID:one\r\nSUMMARY:Paper\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"),
            };
            response.Headers.ETag = new System.Net.Http.Headers.EntityTagHeaderValue("\"v1\"");
            return response;
        })), _database, () => now);
        await sync.RefreshAsync(id);

        var there = Move();
        await sync.RefreshAsync(id);

        var shown = TimeZoneInfo.ConvertTime(new DateTimeOffset(day.AddHours(23.5), TimeSpan.Zero), there);
        var stored = Assert.Single(_database.GetOpenItems(), item => item.Title == "Paper");
        Assert.Equal(DateOnly.FromDateTime(shown.DateTime), stored.DueDate);
        Assert.Contains($"Read at {TimeZoneInfo.ConvertTime(now, there).ToString("h:mm tt", System.Globalization.CultureInfo.InvariantCulture)}", sync.Status(_database.GetCalendar(id)!));

        // Only the once: after that an unchanged calendar costs nothing again.
        await sync.RefreshAsync(id);
        Assert.Equal([false, false, true], asked);
    }

    [Fact]
    public void Records_from_a_phone_are_read_in_the_new_zone()
    {
        var store = new PcSyncStore(_database, "1a2b3c4d5e6f708192a3b4c5d6e7f801", Path.Combine(_folder, "cursors.json"));

        Assert.Same(Move(), store.Zone);
    }

    private sealed class Feed(Func<HttpRequestMessage, HttpResponseMessage> answer) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) => Task.FromResult(answer(request));
    }
}
