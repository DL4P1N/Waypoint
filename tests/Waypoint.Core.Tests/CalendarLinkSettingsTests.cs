using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>Calendar links added on the Settings page. No network: the feed is a fake that records what was asked for.</summary>
public sealed class CalendarLinkSettingsTests : IDisposable
{
    private const string FileLink = "https://example.test/from-settings-json.ics";
    private const string PageLink = "https://example.test/from-the-page.ics";

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-feed-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;
    private readonly FakeFeed _feed = new();

    public CalendarLinkSettingsTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        for (var attempt = 0; ; attempt++)
        {
            SqliteConnection.ClearAllPools();
            try
            {
                Directory.Delete(_folder, recursive: true);
                return;
            }
            catch (IOException) when (attempt < 50)
            {
                Thread.Sleep(100);
            }
        }
    }

    private sealed class FakeFeed : HttpMessageHandler
    {
        private readonly List<string> _asked = [];

        public List<string> Asked
        {
            get
            {
                lock (_asked)
                {
                    return _asked.ToList();
                }
            }
        }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            lock (_asked)
            {
                _asked.Add(request.RequestUri!.AbsoluteUri);
            }

            var tomorrow = DateTime.Today.AddDays(1);
            var ics = $"BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{tomorrow:yyyyMMdd}\r\nUID:quiz\r\nSUMMARY:Quiz\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(ics) });
        }
    }

    /// <summary>Plans nothing, so the real sorter is never asked.</summary>
    private sealed class NoPlans : INudgePlanner
    {
        public Task<IReadOnlyList<EventNudges>?> PlanAsync(IReadOnlyList<StoredItem> events, DateTime now, ClassSchedule? schedule, CancellationToken cancellationToken = default) =>
            Task.FromResult<IReadOnlyList<EventNudges>?>([]);
    }

    private sealed class NeverSorts : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }

    private sealed class NoTokens : ITokenStore
    {
        public string? Load() => null;

        public void Save(string token)
        {
        }
    }

    private sealed class QuietHost : IWorkerHost
    {
        public void ShowNotice(string title, string text)
        {
        }

        public void ShowReminder(DueReminder reminder, Action closed)
        {
        }

        public void ShowWeeklyReset(string text)
        {
        }

        public void Changed()
        {
        }

        public void Post(Action action) => action();
    }

    private WaypointWorker Worker(string? fileLink = null) =>
        new(_database, new WaypointSettings(CalendarFeedUrl: fileLink), _folder, new QuietHost(), exception => throw exception, new WorkerParts(
            _ => new NoTokens(),
            Http: () => new HttpClient(_feed),
            CaptureSorter: new NeverSorts(),
            NudgePlanner: new NoPlans(),
            ConnectGateway: false));

    private static string CalendarLine(WaypointWorker worker) =>
        worker.DescribeConnections().Single(line => line.Name == "Calendars").State;

    private static string Words(WaypointWorker worker) =>
        string.Join("\n", worker.GetCalendarLinks().Select(row => $"{row.Name} {row.Host} {row.Status}").Append(CalendarLine(worker)));

    [Theory]
    [InlineData("https://example.test/feed.ics", "https://example.test/feed.ics")]
    [InlineData("  webcal://example.test/feed.ics  ", "https://example.test/feed.ics")]
    [InlineData("WEBCAL://example.test/a?b=c", "https://example.test/a?b=c")]
    [InlineData("webcals://example.test/feed.ics", "https://example.test/feed.ics")]
    [InlineData("http://example.test/feed.ics", null)]
    [InlineData("example.test/feed.ics", null)]
    [InlineData("ftp://example.test/feed.ics", null)]
    [InlineData("not a link", null)]
    [InlineData("", null)]
    public void A_pasted_link_is_tidied_or_turned_down(string pasted, string? expected) =>
        Assert.Equal(expected, CalendarLinks.Clean(pasted));

    [Fact]
    public void With_no_calendars_the_page_says_where_to_add_one()
    {
        var worker = Worker();

        Assert.Empty(worker.GetCalendarLinks());
        Assert.Equal("Not set up. Add a link under Settings, Schedule.", CalendarLine(worker));
    }

    [Fact]
    public async Task A_broken_or_blank_link_adds_nothing()
    {
        var worker = Worker();
        worker.SyncsCalendar = true;

        Assert.Equal(CalendarLinks.NotALink, await worker.AddCalendarLinkAsync("my course calendar"));
        Assert.Equal(CalendarLinks.NoLink, await worker.AddCalendarLinkAsync("  "));

        Assert.Empty(worker.GetCalendarLinks());
        Assert.Empty(_feed.Asked);
    }

    [Fact]
    public async Task An_added_link_is_read_straight_away_and_only_its_host_is_ever_shown()
    {
        var worker = Worker();
        worker.SyncsCalendar = true;

        var reply = await worker.AddCalendarLinkAsync("webcal://example.test/from-the-page.ics");

        Assert.Equal("Added Calendar with 1 event. Waypoint reads it again every hour.", reply);
        Assert.Equal([PageLink], _feed.Asked);
        var row = worker.GetCalendarLinks().Single();
        Assert.Equal(("Calendar", "example.test", true), (row.Name, row.Host, row.HasLink));
        Assert.StartsWith("Read at", row.Status);
        Assert.StartsWith("1 calendar link,", CalendarLine(worker));
        Assert.DoesNotContain("from-the-page", Words(worker) + reply);
        Assert.Contains(_database.GetOpenItems(), item => item.Title == "Quiz" && item.Source == ItemSource.Calendar);

        Assert.Equal(CalendarLinks.AlreadyAdded, await worker.AddCalendarLinkAsync(PageLink));

        // Read an hour after its last good read, not before.
        await worker.SyncCalendarAsync();
        Assert.Single(_feed.Asked);
    }

    [Fact]
    public async Task A_trial_run_reads_and_adds_nothing()
    {
        var worker = Worker();

        Assert.Equal("Calendar links aren't read in a trial run, so nothing was added.", await worker.AddCalendarLinkAsync(PageLink));

        await worker.WorkSettledAsync().WaitAsync(Waits.Hung);
        Assert.Empty(_feed.Asked);
        Assert.Empty(worker.GetCalendarLinks());
    }

    [Fact]
    public async Task The_setup_files_link_is_taken_in_once_and_removing_it_sticks()
    {
        var worker = Worker(FileLink);
        var row = worker.GetCalendarLinks().Single();
        Assert.Equal("example.test", row.Host);
        Assert.True(_database.GetCalendar(row.Id)!.FromSetupFile);
        await worker.SyncCalendarAsync();
        Assert.Equal([FileLink], _feed.Asked);

        Assert.Equal("Removed Calendar and its events.", worker.RemoveCalendarLink(row.Id));
        Assert.DoesNotContain(_database.GetOpenItems(), item => item.Title == "Quiz");

        // A restart with the same file doesn't bring it back.
        var again = Worker(FileLink);
        Assert.Empty(again.GetCalendarLinks());
    }

    [Fact]
    public async Task Removing_a_calendar_hides_its_events_and_undo_brings_them_back_done_marks_and_all()
    {
        var worker = Worker();
        worker.SyncsCalendar = true;
        await worker.AddCalendarLinkAsync(PageLink);
        var id = worker.GetCalendarLinks().Single().Id;
        var quiz = _database.GetOpenItems().Single(item => item.Title == "Quiz");
        _database.SetDone(quiz, true);
        Assert.Contains(_database.GetFinishedForList(DateTime.Now), item => item.Title == "Quiz");

        worker.RemoveCalendarLink(id);
        Assert.Empty(worker.GetCalendarLinks());
        Assert.DoesNotContain(_database.GetFinishedForList(DateTime.Now), item => item.Title == "Quiz");
        await worker.SyncCalendarAsync();
        Assert.Single(_feed.Asked);

        Assert.Equal("Put Calendar back.", worker.RestoreCalendarLink(id));
        var back = _database.GetFinishedForList(DateTime.Now).Single(item => item.Title == "Quiz");
        Assert.True(back.Done);
        Assert.Equal("There's nothing to put back.", worker.RestoreCalendarLink(id));
    }

    [Fact]
    public async Task A_calendar_can_be_renamed_and_refreshed_now()
    {
        var worker = Worker();
        worker.SyncsCalendar = true;
        await worker.AddCalendarLinkAsync(PageLink);
        var id = worker.GetCalendarLinks().Single().Id;

        Assert.Equal("Give it a name first.", worker.RenameCalendarLink(id, "  "));
        Assert.Equal("Renamed it Made Up Classes.", worker.RenameCalendarLink(id, " Made Up Classes "));
        Assert.Equal("Made Up Classes", worker.GetCalendarLinks().Single().Name);

        Assert.StartsWith("Read at", await worker.RefreshCalendarLinkAsync(id));
        Assert.Equal(2, _feed.Asked.Count);
    }

    [Fact]
    public void Removed_calendars_go_for_good_after_a_month()
    {
        var id = _database.AddCalendar("Made up", PageLink, null, DateTime.Now);
        _database.RemoveCalendar(id, DateTime.Now.AddDays(-31));

        Assert.Equal(1, _database.PurgeRemovedCalendars(DateTime.Now));
        Assert.Null(_database.GetCalendar(id));
        Assert.False(_database.RestoreCalendar(id));
    }
}
