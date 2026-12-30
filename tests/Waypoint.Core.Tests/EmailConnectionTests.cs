using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;
using Waypoint.Core.Platform;

namespace Waypoint.Core.Tests;

/// <summary>Connecting a mailbox and taking it off again, and the cards a wait shows once someone writes back.</summary>
public sealed class EmailConnectionTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-mail-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;
    private readonly FakeMailbox _mailbox = new();
    private readonly Host _host = new();
    private DateTime _now = new(DateTime.Now.Ticks / TimeSpan.TicksPerSecond * TimeSpan.TicksPerSecond);

    public EmailConnectionTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        TempFolders.Delete(_folder);
    }

    private sealed class Host : IWorkerHost
    {
        public List<string?> Shown { get; } = [];

        public void ShowNotice(string title, string text)
        {
        }

        public void ShowReminder(DueReminder reminder, Action closed) => Shown.Add(reminder.Message);

        public void ShowWeeklyReset(string text)
        {
        }

        public void Changed()
        {
        }

        public void Post(Action action) => action();
    }

    private sealed class NullSorter : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }

    private WaypointWorker Worker(ITokenStore tokens) => new(
        _database, new WaypointSettings(Outlook: new OutlookSettings("id")), _folder, _host, _ => { },
        new WorkerParts(_ => tokens, Clock: () => _now, Http: () => new HttpClient(_mailbox), CaptureSorter: new NullSorter()));

    private ConnectionStatus EmailLine(WaypointWorker worker) => worker.DescribeConnections().Single(connection => connection.Name == "Email");

    [Fact]
    public async Task Connecting_shows_the_code_and_signs_in()
    {
        var tokens = new MailTokens(null);
        var worker = Worker(tokens);
        DeviceCode? shown = null;

        Assert.Equal(WaypointWorker.EmailConnected, await worker.ConnectEmailAsync(code => shown = code));

        Assert.Equal("ABC", shown!.UserCode);
        Assert.Equal("new", tokens.Token);
    }

    [Fact]
    public async Task A_timeout_while_connecting_says_it_did_not_work()
    {
        _mailbox.Problems.Enqueue(new TaskCanceledException("Made up timeout."));

        Assert.Equal("Couldn't connect email. It took too long. Try Connect email again in a moment.", await Worker(new MailTokens(null)).ConnectEmailAsync(_ => { }));
    }

    [Fact]
    public async Task Disconnecting_takes_away_the_sign_in_file_and_how_far_it_read()
    {
        _mailbox.Receive(_now.AddDays(-1), "news@shop.example", "Shop", "Sale");
        var path = Path.Combine(_folder, "outlook.token");
        var tokens = new FileTokenStore(path);
        tokens.Save("old");
        var worker = Worker(tokens);
        await worker.PollEmailAsync();
        Assert.NotNull(_database.GetPreference("outlook_last_received"));
        Assert.True(EmailLine(worker).CanDisconnect);

        var said = await worker.DisconnectEmailAsync();

        Assert.StartsWith("Email disconnected.", said);
        Assert.False(File.Exists(path));
        Assert.Null(_database.GetPreference("outlook_last_received"));
        Assert.Null(_database.GetPreference("outlook_seen_at_last"));
        Assert.Null(_database.GetPreference("outlook_waits_known"));
        Assert.False(EmailLine(worker).CanDisconnect);
        Assert.StartsWith("Set up, but not signed in yet.", EmailLine(worker).State);
        Assert.Equal("Email isn't connected.", await worker.DisconnectEmailAsync());
        Assert.Contains("isn't signed in", await worker.CheckEmailNowAsync());
    }

    [Fact]
    public async Task A_sign_in_Microsoft_ended_can_be_disconnected_and_leaves_no_mark()
    {
        _mailbox.SignInError = "invalid_grant";
        var worker = Worker(new MailTokens());
        await worker.PollEmailAsync();
        Assert.StartsWith("Signed out.", EmailLine(worker).State);

        await worker.DisconnectEmailAsync();

        Assert.Null(worker.Outlook!.LastError);
        Assert.Null(_database.GetPreference("outlook_signed_out"));
    }

    [Fact]
    public async Task Disconnecting_during_a_check_stops_it_and_the_sign_in_stays_gone()
    {
        _mailbox.Answers = new TaskCompletionSource().Task;
        var tokens = new MailTokens();
        var worker = Worker(tokens);
        var check = worker.CheckEmailNowAsync();

        await worker.DisconnectEmailAsync().WaitAsync(TimeSpan.FromSeconds(30));

        Assert.Contains("isn't signed in", await check);
        Assert.False(worker.Outlook!.HasSignIn);
        Assert.Null(worker.Outlook.LastError);

        // Connected again, it reads as usual.
        _mailbox.Answers = null;
        await worker.ConnectEmailAsync(_ => { });
        Assert.Equal("Checked email for replies.", await worker.CheckEmailNowAsync());
    }

    [Fact]
    public async Task Connecting_again_does_not_bring_back_a_reply_still_waiting_let_go()
    {
        _mailbox.Receive(_now.AddDays(-1), "dquill@school.example", "Dana Quill", "Re: Extension");
        _database.AddWaitingByHand("Prof. Quill", "the extension", null, null, _now.AddDays(-2));
        var worker = Worker(new MailTokens());
        await worker.PollEmailAsync();
        _database.StillWaiting(_database.GetWaiting().Single().ItemId, null, _now);

        await worker.DisconnectEmailAsync();
        await worker.ConnectEmailAsync(_ => { });
        await worker.PollEmailAsync();

        Assert.Null(_database.GetWaiting().Single().RepliedAt);
    }

    [Fact]
    public async Task A_huge_backlog_is_spread_over_checks_and_says_there_is_more()
    {
        _mailbox.PageLimit = 2;
        for (var i = 0; i < 50; i++)
        {
            _mailbox.Receive(_now.AddHours(-20).AddMinutes(i), "news@shop.example", "Shop", $"Sale {i}");
        }

        var worker = Worker(new MailTokens());

        Assert.Contains("the rest is read over the next few minutes", await worker.CheckEmailNowAsync());
        Assert.Equal("Checked email for replies.", await worker.CheckEmailNowAsync());
        Assert.Equal(0, await worker.Outlook!.PollAsync());
    }

    [Fact]
    public void The_follow_up_day_replaces_a_card_about_a_reply_nobody_answered()
    {
        var day = DateOnly.FromDateTime(_now).AddDays(5);
        _database.AddWaitingByHand("Sam", "the extension", day, null, _now.AddDays(-1));
        var waiting = _database.GetWaiting().Single();
        _database.NoticeReply("sam@shop.example", "Sam Reed", "Our sale", _now);
        var worker = Worker(new MailTokens(null));

        worker.CheckAlerts();
        Assert.Equal([WaitingOn.ReplyMessage("Sam", "Our sale")], _host.Shown);

        _now = day.ToDateTime(WaitingOn.NudgeTime);
        worker.CheckAlerts();
        worker.CheckAlerts();

        Assert.Equal([WaitingOn.ReplyMessage("Sam", "Our sale"), WaitingOn.NudgeMessage(waiting)], _host.Shown);
        Assert.Equal(WaitingOn.NudgeMessage(waiting), Assert.Single(_database.GetDueReminders(_now)).Message);
    }

    [Fact]
    public void Following_up_from_a_reply_drops_the_follow_up_planned_for_later()
    {
        _database.AddWaitingByHand("Sam", "the extension", DateOnly.FromDateTime(_now).AddDays(5), null, _now.AddDays(-1));
        var waiting = _database.GetWaiting().Single();

        // Pressed on an old card, with no reply in, it leaves the planned one alone.
        _database.FollowedUp(waiting.ItemId);
        Assert.Single(_database.GetDueReminders(_now.AddYears(1)));

        _database.NoticeReply("sam@shop.example", "Sam Reed", "Our sale", _now);
        _database.FollowedUp(waiting.ItemId);

        Assert.Equal(WaitingOn.ReplyMessage("Sam", "Our sale"), Assert.Single(_database.GetDueReminders(_now.AddYears(1))).Message);
    }
}
