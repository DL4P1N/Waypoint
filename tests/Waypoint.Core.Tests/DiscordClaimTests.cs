using System.Net;
using System.Text.Json;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>Only one copy uses the bot at a time, checked against a fake alerts channel that several copies share.</summary>
public sealed class DiscordClaimTests : IDisposable
{
    private static readonly DateTimeOffset Start = new(2026, 11, 13, 17, 0, 0, TimeSpan.Zero);
    private static readonly DiscordSettings Settings = new("token", "owner", "capture", "alerts", "budget");

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-claim-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;
    private DateTimeOffset _now = Start;

    public DiscordClaimTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    /// <summary>The alerts channel: its messages, which are pinned, and every call made to it.</summary>
    private sealed class FakeChannel : HttpMessageHandler
    {
        private long _nextId = 1000;

        public Dictionary<string, string> Messages { get; } = [];

        public HashSet<string> Pinned { get; } = [];

        public List<(HttpMethod Method, string Path)> Calls { get; } = [];

        public bool CanPin { get; set; } = true;

        public bool CanReadPins { get; set; } = true;

        /// <summary>Anything sent other than the note, such as an alert.</summary>
        public int OtherPosts { get; private set; }

        public string Add(string content, bool pinned = true)
        {
            var id = (_nextId++).ToString();
            Messages[id] = content;
            if (pinned)
            {
                Pinned.Add(id);
            }

            return id;
        }

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var path = request.RequestUri!.AbsolutePath.Replace("/api/v10", "");
            var body = request.Content is null ? "" : await request.Content.ReadAsStringAsync(cancellationToken);
            lock (Calls)
            {
                Calls.Add((request.Method, path));
            }

            var parts = path.Trim('/').Split('/');
            if (request.Method == HttpMethod.Get && path.EndsWith("/messages/pins", StringComparison.Ordinal))
            {
                if (!CanReadPins)
                {
                    return new HttpResponseMessage(HttpStatusCode.Forbidden);
                }

                var items = Pinned.Select(id => new { pinned_at = "2026-11-13T00:00:00Z", message = new { id, content = Messages[id] } });
                return Json(new { items, has_more = false });
            }

            if (request.Method == HttpMethod.Post && path.EndsWith("/messages", StringComparison.Ordinal))
            {
                using var document = JsonDocument.Parse(body);
                var content = document.RootElement.TryGetProperty("content", out var text) ? text.GetString() ?? "" : "";
                if (!content.Contains("waypoint-claim", StringComparison.Ordinal))
                {
                    OtherPosts++;
                }

                return Json(new { id = Add(content, pinned: false) });
            }

            if (request.Method == HttpMethod.Put && parts is [.., "pins", var pinId])
            {
                if (!CanPin)
                {
                    return new HttpResponseMessage(HttpStatusCode.Forbidden);
                }

                Pinned.Add(pinId);
                return new HttpResponseMessage(HttpStatusCode.NoContent);
            }

            if (request.Method == HttpMethod.Patch && parts is [.., "messages", var editId])
            {
                if (!Messages.ContainsKey(editId))
                {
                    return new HttpResponseMessage(HttpStatusCode.NotFound);
                }

                using var document = JsonDocument.Parse(body);
                Messages[editId] = document.RootElement.GetProperty("content").GetString()!;
                return Json(new { id = editId });
            }

            if (request.Method == HttpMethod.Delete && parts is [.., "messages", var deleteId])
            {
                Messages.Remove(deleteId);
                Pinned.Remove(deleteId);
                return new HttpResponseMessage(HttpStatusCode.NoContent);
            }

            // Anything else the worker asks for, such as reading messages, finds an empty channel.
            return new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("[]") };
        }

        private static HttpResponseMessage Json(object value) =>
            new(HttpStatusCode.OK) { Content = new StringContent(JsonSerializer.Serialize(value)) };
    }

    private DiscordClaim Claim(FakeChannel channel, string host, DiscordRunner runner) =>
        new(new HttpClient(channel), Settings, host, runner, () => _now);

    private string Note(string host, DiscordRunner runner, DateTimeOffset at) => DiscordClaim.NoteText(host, runner, at);

    [Fact]
    public async Task The_first_copy_pins_a_note_and_a_second_PC_then_sends_nothing()
    {
        var channel = new FakeChannel();

        var first = await Claim(channel, "DESK", DiscordRunner.Pc).CheckAsync();
        var second = await Claim(channel, "LAPTOP", DiscordRunner.Pc).CheckAsync();

        Assert.Equal(ClaimState.Here, first.State);
        var note = Assert.Single(channel.Pinned);
        Assert.Contains("Waypoint is running on DESK, a PC.", channel.Messages[note]);
        Assert.Equal(new ClaimCheck(ClaimState.Elsewhere, "DESK"), second);
        Assert.Single(channel.Messages);
    }

    [Fact]
    public async Task The_pins_are_read_each_check_but_the_note_is_only_rewritten_every_few_minutes()
    {
        var channel = new FakeChannel();
        var pc = Claim(channel, "DESK", DiscordRunner.Pc);
        await pc.CheckAsync();

        _now += DiscordClaim.CheckEvery;
        Assert.Equal(ClaimState.Here, (await pc.CheckAsync()).State);
        Assert.DoesNotContain(channel.Calls, call => call.Method == HttpMethod.Patch);

        _now += DiscordClaim.WriteEvery;
        Assert.Equal(ClaimState.Here, (await pc.CheckAsync()).State);
        Assert.Single(channel.Calls, call => call.Method == HttpMethod.Patch);
        Assert.Contains($"at={_now.ToUnixTimeSeconds()}", channel.Messages[Assert.Single(channel.Pinned)]);
        Assert.True(DiscordClaim.CheckEvery < DiscordClaim.WriteEvery && DiscordClaim.WriteEvery * 2 < DiscordClaim.Stale);
    }

    [Fact]
    public async Task A_note_left_by_a_copy_that_stopped_is_taken_over_and_cleared_away()
    {
        var channel = new FakeChannel();
        var old = channel.Add(Note("LAPTOP", DiscordRunner.Pc, Start - DiscordClaim.Stale - TimeSpan.FromMinutes(1)));

        var check = await Claim(channel, "DESK", DiscordRunner.Pc).CheckAsync();

        Assert.Equal(ClaimState.Here, check.State);
        Assert.DoesNotContain(old, channel.Messages.Keys);
        Assert.Contains("DESK, a PC", channel.Messages[Assert.Single(channel.Pinned)]);
    }

    [Fact]
    public async Task After_a_restart_a_copy_keeps_its_own_note_instead_of_waiting_on_it()
    {
        var channel = new FakeChannel();
        var before = channel.Add(Note("desk", DiscordRunner.Pc, Start - TimeSpan.FromMinutes(1)));

        var check = await Claim(channel, "DESK", DiscordRunner.Pc).CheckAsync();

        Assert.Equal(ClaimState.Here, check.State);
        Assert.Equal([before], channel.Pinned);
        Assert.Contains($"at={Start.ToUnixTimeSeconds()}", channel.Messages[before]);
        Assert.DoesNotContain(channel.Calls, call => call.Method == HttpMethod.Post);
    }

    [Fact]
    public void Of_two_PCs_the_one_there_first_keeps_it()
    {
        IReadOnlyList<ClaimNote> notes =
        [
            new("200", "laptop", DiscordRunner.Pc, Start),
            new("100", "desk", DiscordRunner.Pc, Start),
        ];

        Assert.Equal("desk", DiscordClaim.RunsElsewhere(notes, "laptop", DiscordRunner.Pc, Start));
        Assert.Null(DiscordClaim.RunsElsewhere(notes, "desk", DiscordRunner.Pc, Start));
        Assert.Equal("desk", DiscordClaim.RunsElsewhere([new("50", "desk", DiscordRunner.Pc, Start)], "den", DiscordRunner.Pc, Start));
    }

    [Fact]
    public void A_note_an_old_server_left_counts_as_another_copys()
    {
        var note = DiscordClaim.ReadNote("9", "-# waypoint-claim runner=server host=old-box at=" + Start.ToUnixTimeSeconds());

        Assert.Equal(new ClaimNote("9", "old-box", DiscordRunner.Pc, Start), note);
    }

    [Fact]
    public void A_note_reads_back_the_way_it_was_written()
    {
        var note = DiscordClaim.ReadNote("7", DiscordClaim.NoteText("my pc", DiscordRunner.Pc, Start));

        Assert.Equal(new ClaimNote("7", "my pc", DiscordRunner.Pc, Start), note);
        Assert.Null(DiscordClaim.ReadNote("8", "Some other pinned message"));
        Assert.DoesNotContain("—", DiscordClaim.NoteText("my pc", DiscordRunner.Pc, Start));
    }

    [Fact]
    public async Task Pins_that_cannot_be_read_leave_it_unknown_and_say_which_permission_is_missing()
    {
        var channel = new FakeChannel { CanReadPins = false };

        var check = await Claim(channel, "DESK", DiscordRunner.Pc).CheckAsync();

        Assert.Equal(ClaimState.Unknown, check.State);
        Assert.Contains("Read Message History", check.Problem);
    }

    [Fact]
    public async Task A_note_that_cannot_be_pinned_is_kept_and_updated_rather_than_sent_again()
    {
        var channel = new FakeChannel { CanPin = false };
        var claim = Claim(channel, "DESK", DiscordRunner.Pc);

        var first = await claim.CheckAsync();
        _now += DiscordClaim.CheckEvery;
        var second = await claim.CheckAsync();

        Assert.Contains("Pin Messages", first.Problem);
        Assert.Contains("Pin Messages", second.Problem);
        Assert.Single(channel.Calls, call => call.Method == HttpMethod.Post);
        Assert.Contains($"at={_now.ToUnixTimeSeconds()}", Assert.Single(channel.Messages.Values));
    }

    // The worker

    private sealed class Host : IWorkerHost
    {
        public List<string> Notices { get; } = [];

        public int Reminders { get; private set; }

        public void ShowNotice(string title, string text) => Notices.Add(title);

        public void ShowReminder(DueReminder reminder, Action closed) => Reminders++;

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

    private sealed class NullSorter : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }

    private WaypointWorker Worker(FakeChannel channel, Host host, DiscordRunner runner = DiscordRunner.Pc) =>
        new(_database, new WaypointSettings(Discord: Settings), _folder, host, exception => throw exception, new WorkerParts(
            _ => new NoTokens(),
            Clock: () => _now.LocalDateTime,
            Http: () => new HttpClient(channel),
            CaptureSorter: new NullSorter(),
            ConnectGateway: false,
            Runner: runner,
            HostName: "DESK"))
        {
            RetryWait = _ => Task.CompletedTask,
        };

    [Fact]
    public async Task A_PC_sends_nothing_while_another_copy_runs_and_takes_over_once_it_stops()
    {
        var channel = new FakeChannel();
        channel.Add(Note("LAPTOP", DiscordRunner.Pc, Start));
        var due = _now.LocalDateTime.AddMinutes(-1);
        _database.CompleteCapture(_database.AddCapture("Call the bank"), [new SortedItem(ItemKind.Reminder, "Call the bank", DateOnly.FromDateTime(due), null, TimeOnly.FromDateTime(due))]);
        var host = new Host();
        var worker = Worker(channel, host);

        // At sign-in Discord is asked for a minute after Waypoint starts, and it's set up all along.
        Assert.StartsWith("Set up, but not connected yet.", worker.DescribeConnections()[0].State);

        worker.StartDiscord();
        await worker.CheckDiscordClaimAsync();
        worker.CheckAlerts();

        Assert.Null(worker.Discord);
        Assert.Equal("LAPTOP", worker.DiscordRunsOn);
        Assert.Equal(0, channel.OtherPosts);
        Assert.Equal(0, host.Reminders);
        Assert.StartsWith("Running on LAPTOP", worker.DescribeConnections()[0].State);

        _now += DiscordClaim.Stale + TimeSpan.FromMinutes(1);
        await worker.CheckDiscordClaimAsync();

        Assert.NotNull(worker.Discord);
        Assert.Null(worker.DiscordRunsOn);
    }

    /// <summary>Holds every request until it's let go, as a slow connection right after starting does.</summary>
    private sealed class Held(HttpMessageHandler inner, Task open) : DelegatingHandler(inner)
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            await open.WaitAsync(cancellationToken);
            return await base.SendAsync(request, cancellationToken);
        }
    }

    [Fact]
    public async Task An_answer_ready_before_Discord_has_connected_waits_for_it()
    {
        var channel = new FakeChannel();
        var open = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var worker = new WaypointWorker(_database, new WaypointSettings(Discord: Settings), _folder, new Host(), exception => throw exception, new WorkerParts(
            _ => new NoTokens(), Clock: () => _now.LocalDateTime, Http: () => new HttpClient(new Held(channel, open.Task)), CaptureSorter: new NullSorter(),
            ConnectGateway: false, Runner: DiscordRunner.Pc, HostName: "DESK"));
        worker.RetryWait = _ =>
        {
            open.TrySetResult();
            return Task.Delay(10);
        };
        worker.StartDiscord();
        Assert.Null(worker.Discord);

        worker.ReplyInDiscord(new CaptureOutcome([], [], "2 messages from earlier were still waiting", Origin: CaptureOrigin.Discord), "2 messages from earlier were still waiting");

        for (var tries = 0; channel.OtherPosts == 0 && tries < 1500; tries++)
        {
            await Task.Delay(10);
        }

        Assert.Equal(1, channel.OtherPosts);
    }

    [Fact]
    public async Task Without_the_check_turned_on_Discord_connects_straight_away_as_before()
    {
        var channel = new FakeChannel();
        channel.Add(Note("LAPTOP", DiscordRunner.Pc, Start));
        var worker = new WaypointWorker(_database, new WaypointSettings(Discord: Settings), _folder, new Host(), exception => throw exception, new WorkerParts(
            _ => new NoTokens(), Clock: () => _now.LocalDateTime, Http: () => new HttpClient(channel), CaptureSorter: new NullSorter(), ConnectGateway: false));

        worker.StartDiscord();
        await worker.CheckDiscordClaimAsync();

        Assert.NotNull(worker.Discord);
        Assert.DoesNotContain(channel.Calls, call => call.Path.Contains("/pins", StringComparison.Ordinal));
    }

    [Fact]
    public async Task While_Discord_is_still_connecting_reminders_and_notices_wait_for_it_instead_of_showing_on_the_PC()
    {
        var due = _now.LocalDateTime.AddMinutes(-1);
        _database.CompleteCapture(_database.AddCapture("Water the plants"), [new SortedItem(ItemKind.Reminder, "Water the plants", DateOnly.FromDateTime(due), null, TimeOnly.FromDateTime(due))]);
        var host = new Host();
        var waits = 0;
        var worker = new WaypointWorker(_database, new WaypointSettings(Discord: Settings), _folder, host, exception => throw exception, new WorkerParts(
            _ => new NoTokens(), Clock: () => _now.LocalDateTime, Http: () => new HttpClient(new Hangs()), CaptureSorter: new NullSorter(), ConnectGateway: false, Runner: DiscordRunner.Pc))
        {
            RetryWait = _ =>
            {
                waits++;
                return Task.CompletedTask;
            },
        };

        // The one-copy check never answers, so Discord stays unconnected.
        worker.StartDiscord();
        worker.CheckAlerts();
        Assert.Null(worker.Discord);
        Assert.Equal(0, host.Reminders);

        // A notice waits out the grace period, then shows here because Discord never came.
        await worker.NotifyAsync("Heads up", "Something", CardTone.Attention);
        Assert.True(waits >= (int)WaypointWorker.DiscordConnectGrace.TotalSeconds);
        Assert.Equal(["Heads up"], host.Notices);

        // Long past the grace period, reminders show on the PC as before.
        _now += WaypointWorker.DiscordConnectGrace + TimeSpan.FromMinutes(1);
        worker.CheckAlerts();
        Assert.Equal(1, host.Reminders);
    }

    private sealed class Hangs : HttpMessageHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            await Task.Delay(Timeout.Infinite, cancellationToken);
            throw new OperationCanceledException();
        }
    }
}
