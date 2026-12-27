using System.Net;
using Waypoint.Core.Background;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;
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
        TestCulture.SetZone();
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    /// <summary>What .NET has after Windows moved and its copy was read again.</summary>
    private static TimeZoneInfo Move()
    {
        var there = TimeZoneInfo.FindSystemTimeZoneById(TimeZoneInfo.Local.BaseUtcOffset == TimeSpan.FromHours(9) ? "UTC" : "Tokyo Standard Time");
        TimeZoneInfo.ClearCachedData();
        TestCulture.UseZone(there);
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
        })), _database, () => now, readTime: TestLimits.CalendarRead);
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

    [Theory]
    [InlineData("Eastern Standard Time", "Central Standard Time")]
    [InlineData("Central Standard Time", "Eastern Standard Time")]
    public async Task An_exams_reminders_keep_their_time_before_it_in_a_new_zone_with_the_calendar_out_of_reach(string from, string to)
    {
        TimeZoneInfo.ClearCachedData();
        TestCulture.UseZone(TimeZoneInfo.FindSystemTimeZoneById(from));
        // 3 PM UTC on a day two weeks out in winter, so neither zone is in summer time.
        var start = new DateTimeOffset(2027, 1, 20, 15, 0, 0, TimeSpan.Zero);
        var now = start.AddDays(-5);
        var id = _database.AddCalendar("Made up", "https://example.test/made-up.ics", EventType.Exam, now.LocalDateTime);
        var sync = new CalendarLinkSync(new HttpClient(new Feed(_ => new HttpResponseMessage(HttpStatusCode.OK)
        {
            Content = new StringContent($"BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART:{start:yyyyMMdd'T'HHmmss'Z'}\r\nDTEND:{start.AddHours(1):yyyyMMdd'T'HHmmss'Z'}\r\nUID:one\r\nSUMMARY:Midterm exam\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n"),
        })), _database, () => now, readTime: TestLimits.CalendarRead);
        await sync.RefreshAsync(id);
        _database.PlanCalendarReminders(now.LocalDateTime);

        TimeZoneInfo.ClearCachedData();
        TestCulture.UseZone(TimeZoneInfo.FindSystemTimeZoneById(to));
        var moment = start.AddDays(-2);
        var host = new Host();
        var worker = new WaypointWorker(_database, new WaypointSettings(), _folder, host, exception => throw exception, new WorkerParts(
            _ => new NoTokens(), Clock: () => TimeZoneInfo.ConvertTime(moment, TimeZoneInfo.Local).DateTime, CaptureSorter: new NoSorter(), ConnectGateway: false));
        worker.CheckAlerts();
        Assert.Empty(host.Shown);
        // Moved only once, however often it's asked.
        Assert.Equal(0, _database.MoveCalendarTimesToThisZone(moment));

        // Both are due when they should be, on this zone's clock, and the exam hasn't started.
        moment = start.AddMinutes(-44);
        worker.CheckAlerts();
        Assert.Single(host.Shown);
        var due = _database.GetDueReminders(TimeZoneInfo.ConvertTime(moment, TimeZoneInfo.Local).DateTime);
        Assert.Equal(2, due.Count);
        Assert.Equal(
            new[] { start.AddDays(-1), start.AddMinutes(-45) }.Select(at => TimeZoneInfo.ConvertTime(at, TimeZoneInfo.Local).DateTime.ToString("yyyy-MM-ddTHH:mm:ss", System.Globalization.CultureInfo.InvariantCulture)),
            due.Select(reminder => reminder.RemindAt));
        Assert.All(due, reminder => Assert.Equal(start, reminder.Item.DueAt));
    }

    [Fact]
    public void Records_from_a_phone_are_read_in_the_new_zone()
    {
        var store = new PcSyncStore(_database, "1a2b3c4d5e6f708192a3b4c5d6e7f801", Path.Combine(_folder, "cursors.json"));

        Assert.Same(Move(), store.Zone);
    }

    private sealed class Host : IWorkerHost
    {
        public List<DueReminder> Shown { get; } = [];

        public void ShowNotice(string title, string text)
        {
        }

        public void ShowReminder(DueReminder reminder, Action closed) => Shown.Add(reminder);

        public void ShowWeeklyReset(string text)
        {
        }

        public void Changed()
        {
        }

        public void Post(Action action) => action();
    }

    private sealed class NoTokens : ITokenStore
    {
        public string? Load() => null;

        public void Save(string token)
        {
        }
    }

    private sealed class NoSorter : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }

    private sealed class Feed(Func<HttpRequestMessage, HttpResponseMessage> answer) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) => Task.FromResult(answer(request));
    }
}
