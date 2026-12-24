using Microsoft.Data.Sqlite;
using Waypoint.Core.Ai;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Trying again without anyone typing or pressing anything: when, how often, and across a restart.</summary>
public sealed class CaptureRetryTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-retry-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private DateTime _now = new(2026, 11, 4, 9, 0, 0);

    public CaptureRetryTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class Sorter : ICaptureSorter
    {
        public Func<Exception?> Problem { get; set; } = () => null;

        public int Asked { get; private set; }

        public async Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default)
        {
            Asked++;
            await Task.Yield();
            return Problem() is { } problem ? throw problem : new CaptureResult([new SortedItem(ItemKind.Task, text, null, null)]);
        }
    }

    private CaptureService Service(Sorter sorter, bool online = true) => new(_database, sorter, clock: () => _now) { IsOnline = () => online };

    private static AiProviderException Offline() => new(AiProblem.Offline, "The AI provider couldn't be reached.");

    private static AiProviderException NoCredit() => new(AiProblem.NoCredit, "The account has no credit left.");

    /// <summary>Looks every 15 seconds, as the app's timer does and more, and says how many minutes in each try came.</summary>
    private async Task<List<double>> TriesOver(TimeSpan span, CaptureService service, Sorter sorter)
    {
        var from = _now;
        var tries = new List<double>();
        while (_now - from < span)
        {
            _now = _now.AddSeconds(15);
            var before = sorter.Asked;
            await service.RetryIfDueAsync();
            if (sorter.Asked > before)
            {
                tries.Add((_now - from).TotalMinutes);
            }
        }

        return tries;
    }

    [Fact]
    public async Task A_capture_typed_offline_is_sorted_once_when_the_provider_is_back()
    {
        var sorter = new Sorter { Problem = Offline };
        var service = Service(sorter);
        service.Capture("call the dentist");
        await service.ProcessPendingAsync();
        Assert.Equal("The AI provider couldn't be reached.", service.LastProblem);

        await TriesOver(TimeSpan.FromMinutes(5), service, sorter);
        sorter.Problem = () => null;
        await TriesOver(TimeSpan.FromMinutes(6), service, sorter);
        var asked = sorter.Asked;
        await TriesOver(TimeSpan.FromHours(3), service, sorter);

        Assert.Equal("call the dentist", _database.GetOpenItems().Single().Title);
        Assert.Equal(asked, sorter.Asked);
        Assert.Null(service.LastError);
        Assert.False(service.RetryDue);
    }

    [Fact]
    public async Task The_wait_grows_to_an_hour_and_stays_there()
    {
        var sorter = new Sorter { Problem = NoCredit };
        var service = Service(sorter);
        service.Capture("call the dentist");
        await service.ProcessPendingAsync();

        var tries = await TriesOver(TimeSpan.FromHours(5), service, sorter);

        Assert.Equal([1, 3, 8, 18, 38, 78, 138, 198, 258], tries);
        Assert.Single(_database.GetPendingCaptures());
    }

    [Fact]
    public async Task While_nothing_can_be_reached_the_wait_stops_growing_at_five_minutes()
    {
        var sorter = new Sorter { Problem = Offline };
        var service = Service(sorter);
        service.Capture("call the dentist");
        await service.ProcessPendingAsync();

        Assert.Equal([1, 3, 8, 13, 18, 23, 28], await TriesOver(TimeSpan.FromMinutes(30), service, sorter));
    }

    [Fact]
    public async Task Typing_more_during_an_outage_does_not_make_the_wait_longer()
    {
        var sorter = new Sorter { Problem = NoCredit };
        var service = Service(sorter);
        for (var note = 0; note < 5; note++)
        {
            service.Capture($"note {note}");
            await service.ProcessPendingAsync();
        }

        Assert.Equal(_now.AddMinutes(1), service.RetryAt);
    }

    [Fact]
    public async Task The_wait_and_the_counts_carry_on_after_a_restart()
    {
        var away = new Sorter { Problem = NoCredit };
        var first = Service(away);
        first.Capture("call the dentist");
        await first.ProcessPendingAsync();
        await TriesOver(TimeSpan.FromMinutes(40), first, away);

        // Nothing is tried before the host's first round, which is when the answer has somewhere to go.
        var second = Service(away);
        Assert.False(second.RetryDue);
        var asked = away.Asked;
        await second.ProcessPendingAsync();
        Assert.Equal(asked + 1, away.Asked);
        Assert.Equal(_now.AddMinutes(40), second.RetryAt);

        var odd = new Sorter { Problem = () => new AiInvalidReplyException("not JSON") };
        for (var run = 0; run < CaptureService.MaxFailures; run++)
        {
            await Service(odd).ProcessPendingAsync();
        }

        Assert.Single(_database.GetPendingCaptures());
        await Service(odd).ProcessPendingAsync();
        Assert.Equal(CaptureService.MaxFailures, odd.Asked);
        Assert.Empty(_database.GetPendingCaptures());
    }

    [Fact]
    public async Task A_note_that_cannot_be_sorted_is_let_go_on_its_own_after_three_tries()
    {
        var sorter = new Sorter { Problem = () => new AiInvalidReplyException("not JSON") };
        var service = Service(sorter);
        service.Capture("the odd one");
        await service.ProcessPendingAsync();

        await TriesOver(TimeSpan.FromDays(1), service, sorter);

        Assert.Equal(CaptureService.MaxFailures, sorter.Asked);
        Assert.Empty(_database.GetPendingCaptures());
    }

    [Fact]
    public async Task Running_out_of_time_counts_only_with_a_network_and_ends_in_the_end()
    {
        var sorter = new Sorter { Problem = () => new TimeoutException("Claude Code took too long to respond.") };
        var service = Service(sorter);
        service.Capture("the slow one");
        await service.ProcessPendingAsync();
        await TriesOver(TimeSpan.FromDays(1), service, sorter);
        Assert.Equal(CaptureService.MaxTimeouts, sorter.Asked);
        Assert.Empty(_database.GetPendingCaptures());

        var unplugged = new Sorter { Problem = sorter.Problem };
        var offline = Service(unplugged, online: false);
        offline.Capture("the offline one");
        await offline.ProcessPendingAsync();
        await TriesOver(TimeSpan.FromHours(4), offline, unplugged);
        Assert.Single(_database.GetPendingCaptures());
    }

    [Fact]
    public async Task Rounds_at_the_same_moment_sort_a_capture_once()
    {
        var sorter = new Sorter { Problem = Offline };
        var service = Service(sorter);
        service.Capture("call the dentist");
        await service.ProcessPendingAsync();
        sorter.Problem = () => null;
        _now = _now.AddMinutes(2);

        await Task.WhenAll(Enumerable.Range(0, 8).Select(turn => turn % 2 == 0 ? service.RetryIfDueAsync() : service.ProcessPendingAsync()));

        Assert.Equal(2, sorter.Asked);
        Assert.Single(_database.GetOpenItems());
    }

    [Fact]
    public async Task A_retry_that_fails_again_keeps_saying_so_all_along()
    {
        var sorter = new Sorter { Problem = Offline };
        var service = Service(sorter);
        service.Capture("call the dentist");
        await service.ProcessPendingAsync();
        string? during = null;
        sorter.Problem = () =>
        {
            during = service.LastError;
            return Offline();
        };
        _now = _now.AddMinutes(2);

        await service.RetryIfDueAsync();

        Assert.Equal("The AI provider couldn't be reached.", during);
        Assert.Equal(during, service.LastError);
    }
}
