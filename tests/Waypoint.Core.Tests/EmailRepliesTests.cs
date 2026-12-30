using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>Which emails count as a reply to a wait, when they're found, and what a check says it did.</summary>
public sealed class EmailRepliesTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-mail-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;
    private readonly FakeMailbox _mailbox = new();

    // Whole seconds, as mail and waits are both kept.
    private readonly DateTime _now = new(DateTime.Now.Ticks / TimeSpan.TicksPerSecond * TimeSpan.TicksPerSecond);

    public EmailRepliesTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        TempFolders.Delete(_folder);
    }

    private OutlookMail Mail(ITokenStore? tokens = null) => new(new HttpClient(_mailbox), _database, new OutlookSettings("id"), tokens ?? new MailTokens());

    private WaitingItem Wait(string who, DateTime since, string? topic = "the extension", string? email = null, DateOnly? followUp = null)
    {
        Assert.Null(_database.AddWaitingByHand(who, topic, followUp, email, since).Problem);
        return _database.GetWaiting().Single(waiting => waiting.Who == who);
    }

    private WaitingItem Waiting(string who) => _database.GetWaiting().Single(waiting => waiting.Who == who);

    private List<string?> Reminders() => _database.GetDueReminders(_now.AddYears(1)).Select(reminder => reminder.Message).ToList();

    // What a check says.

    private sealed class Host : IWorkerHost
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

    private sealed class NullSorter : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }

    private WaypointWorker Worker(ITokenStore tokens) => new(
        _database, new WaypointSettings(Outlook: new OutlookSettings("id")), _folder, new Host(), _ => { },
        new WorkerParts(_ => tokens, Http: () => new HttpClient(_mailbox), CaptureSorter: new NullSorter()));

    [Fact]
    public async Task Check_my_email_says_so_when_nobody_has_signed_in()
    {
        var said = await Worker(new MailTokens(null)).CheckEmailNowAsync();

        Assert.Contains("isn't signed in", said);
        Assert.Contains("Connect email", said);
        Assert.DoesNotContain("Checked", said);
        Assert.Empty(_mailbox.Urls);
    }

    [Fact]
    public async Task Check_my_email_says_Microsoft_ended_the_sign_in_after_a_restart_too()
    {
        _mailbox.SignInError = "invalid_grant";
        var tokens = new MailTokens();

        var first = await Worker(tokens).CheckEmailNowAsync();
        var restarted = await Worker(tokens).CheckEmailNowAsync();

        foreach (var said in new[] { first, restarted })
        {
            Assert.Contains("Microsoft ended the sign-in", said);
            Assert.Contains("Connect email", said);
            Assert.DoesNotContain("Checked", said);
        }
    }

    [Fact]
    public async Task Check_my_email_claims_nothing_while_another_check_is_going()
    {
        var answers = new TaskCompletionSource();
        _mailbox.Answers = answers.Task;
        var worker = Worker(new MailTokens());
        var first = worker.CheckEmailNowAsync();

        var second = await worker.CheckEmailNowAsync();
        answers.SetResult();

        Assert.StartsWith("Email is being checked right now", second);
        Assert.Equal("Checked email for replies.", await first);
    }

    // Mail read before its wait got here.

    [Fact]
    public async Task A_reply_read_before_its_wait_was_synced_is_found_with_one_look_back()
    {
        _mailbox.Receive(_now.AddDays(-2), "dquill@school.example", "Dana Quill", "Re: Extension request");
        _mailbox.Receive(_now.AddDays(-1), "news@shop.example", "Shop", "Sale");
        var mail = Mail();
        Assert.Equal(2, await mail.PollAsync());

        Wait("Prof. Quill", _now.AddDays(-3));
        await mail.PollAsync();

        Assert.Equal("Re: Extension request", Waiting("Prof. Quill").ReplySubject);

        // Only once: nothing is read again after that, by this copy or one started later.
        Assert.Equal(0, await mail.PollAsync());
        Assert.Equal(0, await Mail().PollAsync());
    }

    [Fact]
    public async Task A_wait_the_reply_did_not_come_for_does_not_have_the_mail_read_again_every_check()
    {
        _mailbox.Receive(_now.AddDays(-1), "news@shop.example", "Shop", "Sale");
        var mail = Mail();
        await mail.PollAsync();
        Wait("Prof. Quill", _now.AddDays(-3));

        Assert.Equal(1, await mail.PollAsync());
        Assert.Equal(0, await mail.PollAsync());
    }

    [Fact]
    public async Task A_look_back_goes_no_further_than_two_weeks()
    {
        _mailbox.Receive(_now.AddDays(-20), "dquill@school.example", "Dana Quill", "Too long ago");
        _mailbox.Receive(_now.AddDays(-10), "news@shop.example", "Shop", "Sale");
        Wait("Prof. Quill", _now.AddDays(-30));

        Assert.Equal(1, await Mail().PollAsync());
        Assert.Null(Waiting("Prof. Quill").RepliedAt);
    }

    [Fact]
    public async Task The_first_check_goes_back_to_the_start_of_an_open_wait()
    {
        _mailbox.Receive(_now.AddDays(-9), "dquill@school.example", "Dana Quill", "Re: Extension request");
        Wait("Prof. Quill", _now.AddDays(-10));

        await Mail().PollAsync();

        Assert.NotNull(Waiting("Prof. Quill").RepliedAt);
    }

    [Fact]
    public async Task Still_waiting_does_not_bring_an_old_reply_back_when_another_wait_looks_back()
    {
        _mailbox.Receive(_now.AddDays(-2), "dquill@school.example", "Dana Quill", "Re: Extension request");
        _mailbox.Receive(_now.AddDays(-1), "dquill@school.example", "Dana Quill", "Re: Extension request");
        var quill = Wait("Prof. Quill", _now.AddDays(-4));
        var mail = Mail();
        await mail.PollAsync();
        Assert.NotNull(Waiting("Prof. Quill").RepliedAt);
        _database.StillWaiting(quill.ItemId, null, _now);

        // From the phone, and older than what's been read.
        Wait("Jake", _now.AddDays(-5));
        Assert.Equal(2, await mail.PollAsync());
        Assert.Null(Waiting("Prof. Quill").RepliedAt);

        // A new one still counts.
        _mailbox.Receive(_now, "dquill@school.example", "Dana Quill", "Yes, Friday");
        await mail.PollAsync();
        Assert.Equal("Yes, Friday", Waiting("Prof. Quill").ReplySubject);
    }

    [Fact]
    public async Task After_an_update_the_waits_already_here_do_not_have_old_mail_read_again()
    {
        // As a version before look backs left it: read to an hour ago, and nothing about which waits it read for.
        _mailbox.Receive(_now.AddDays(-2), "dquill@school.example", "Dana Quill", "Re: Extension request");
        _database.SetPreference("outlook_last_received", _now.AddHours(-1).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ"));
        Wait("Prof. Quill", _now.AddDays(-4));
        var mail = Mail();
        Assert.Equal(0, await mail.PollAsync());

        Wait("Jake", _now.AddDays(-5));
        Assert.Equal(1, await mail.PollAsync());

        Assert.Null(Waiting("Prof. Quill").RepliedAt);
    }

    [Fact]
    public void A_capture_sorted_late_starts_its_wait_when_it_was_typed()
    {
        var typed = _now.AddHours(-8);
        var capture = _database.AddCapture("I emailed Prof. Quill about the extension", typed);

        _database.MarkWaiting("Prof. Quill", "Hear back from Prof. Quill about the extension", null, null, null, capture, _now);

        var waiting = Waiting("Prof. Quill");
        Assert.Equal(typed, waiting.Since);
        Assert.Equal(WaitingOn.DefaultFollowUp(DateOnly.FromDateTime(_now)), waiting.FollowUpOn);
        Assert.Single(_database.NoticeReply("dquill@school.example", "Dana Quill", "Yes", _now.AddHours(-4)));
    }

    // Whose email it is.

    [Theory]
    [InlineData("Dana Quill", "dana@school.example", "Dana Reed", false)]
    [InlineData("Dana Quill", "tquill@school.example", "Tom Quill", false)]
    [InlineData("Dana Quill", "dq77@school.example", "Dana M. Quill", true)]
    [InlineData("Dana Quill", "dq77@school.example", "Quill, Dana", true)]
    [InlineData("Dana Quill", "dana.quill@school.example", null, true)]
    [InlineData("Dana Quill", "danaquill77@school.example", null, true)]
    [InlineData("Dana Quill", "quilldana@school.example", null, true)]
    [InlineData("Dana Quill", "dana@quill.example", null, true)]
    [InlineData("Contoso HR", "hr@contoso.example", "Human Resources", true)]
    [InlineData("Contoso HR", "hr@fabrikam.example", "HR", false)]
    [InlineData("Prof. Dana Quill", "office@school.example", "Prof. Quill", false)]
    [InlineData("Dana from HR", "dreed@school.example", "Dana Reed", true)]
    [InlineData("Dana from HR", "hr@school.example", "HR", false)]
    [InlineData("Dana or Sam", "sam@school.example", null, true)]
    [InlineData("Dana", "dana@school.example", "Dana Reed", true)]
    [InlineData("Quill", "news@shop.example", "The Quill Shop", true)]
    [InlineData("support", "support@shop.example", "Support", false)]
    [InlineData("the office", "office@school.example", "Main Office", false)]
    [InlineData("the billing team", "team@shop.example", "The Team", false)]
    [InlineData("the billing team", "billing@shop.example", "Billing Team", true)]
    [InlineData("financial aid", "aid@charity.example", "First Aid", false)]
    [InlineData("financial aid", "office@school.example", "Financial Aid Office", true)]
    [InlineData("Contoso support", "support@fabrikam.example", "Fabrikam Support", false)]
    [InlineData("Contoso support", "help@mail.example", "Contoso", true)]
    public void A_name_has_to_be_theirs(string who, string address, string? name, bool theirs) =>
        Assert.Equal(theirs, WaitingOn.IsReplyFrom(new WaitingItem(1, "Hear back", who, null, _now, DateOnly.FromDateTime(_now)), address, name));

    [Theory]
    [InlineData("Automatic reply: Extension request")]
    [InlineData("AUTOMATIC REPLY: Extension request")]
    [InlineData("Auto-Reply: Extension request")]
    [InlineData("[Auto Reply] Extension request")]
    [InlineData("Automated response")]
    [InlineData("Out of office")]
    [InlineData("Out of the Office: back Monday")]
    [InlineData("OOO until Monday")]
    public void An_automatic_reply_does_not_count_even_from_the_address_given(string subject)
    {
        Wait("Prof. Quill", _now.AddDays(-1), email: "dquill@school.example");

        Assert.Empty(_database.NoticeReply("dquill@school.example", "Dana Quill", subject, _now));
        Assert.Null(Waiting("Prof. Quill").RepliedAt);
    }

    [Theory]
    [InlineData("Re: Out of office next week?")]
    [InlineData("Automatic renewal")]
    [InlineData("Re: Extension request")]
    public void A_subject_that_only_mentions_one_still_counts(string subject)
    {
        Wait("Prof. Quill", _now.AddDays(-1));

        Assert.Single(_database.NoticeReply("dquill@school.example", "Dana Quill", subject, _now));
    }

    [Fact]
    public void A_reply_matched_by_name_leaves_the_planned_follow_up_until_it_is_answered()
    {
        var waiting = Wait("Sam", _now.AddDays(-1), followUp: DateOnly.FromDateTime(_now).AddDays(5));

        _database.NoticeReply("sam.reed@shop.example", "Sam Reed", "Our sale", _now);

        Assert.Equal([WaitingOn.ReplyMessage("Sam", "Our sale"), WaitingOn.NudgeMessage(waiting)], Reminders());

        // Still waiting answers it, and leaves the one new nudge.
        _database.StillWaiting(waiting.ItemId, null, _now);
        Assert.Equal([WaitingOn.NudgeMessage(waiting)], Reminders());
    }

    [Fact]
    public void A_reply_from_the_address_given_takes_the_place_of_the_follow_up()
    {
        Wait("Sam", _now.AddDays(-1), email: "sam@school.example", followUp: DateOnly.FromDateTime(_now).AddDays(5));

        _database.NoticeReply("sam@school.example", "Sam Lee", "Yes", _now);

        Assert.Equal([WaitingOn.ReplyMessage("Sam", "Yes")], Reminders());
    }

    [Fact]
    public void On_the_follow_up_day_a_reply_is_the_only_thing_asked_about()
    {
        Wait("Sam", _now.AddDays(-3), followUp: DateOnly.FromDateTime(_now));

        _database.NoticeReply("sam@school.example", "Sam Lee", "Yes", _now);

        Assert.Equal([WaitingOn.ReplyMessage("Sam", "Yes")], Reminders());
    }

    [Fact]
    public void A_later_email_that_looks_more_like_the_reply_takes_the_first_ones_place()
    {
        var waiting = Wait("Sam", _now.AddDays(-1), followUp: DateOnly.FromDateTime(_now).AddDays(5));
        _database.NoticeReply("sam.reed@shop.example", "Sam Reed", "Our sale", _now.AddHours(-3));

        Assert.Single(_database.NoticeReply("sam.lee@school.example", "Sam Lee", "Re: Extension", _now.AddHours(-2)));

        Assert.Equal("Sam Lee", Waiting("Sam").ReplyFrom);
        Assert.Equal([WaitingOn.ReplyMessage("Sam", "Re: Extension"), WaitingOn.NudgeMessage(waiting)], Reminders());

        // One that says no more than that isn't asked about again.
        Assert.Empty(_database.NoticeReply("sam.lee@school.example", "Sam Lee", "Re: Extension", _now.AddHours(-1)));
        Assert.Empty(_database.NoticeReply("sam.reed@shop.example", "Sam Reed", "Sale ends today", _now));
        Assert.Equal("Sam Lee", Waiting("Sam").ReplyFrom);
        Assert.Equal(2, Reminders().Count);
    }

    // A backlog.

    [Fact]
    public async Task A_backlog_is_read_in_one_check()
    {
        for (var i = 0; i < 120; i++)
        {
            _mailbox.Receive(_now.AddHours(-20).AddMinutes(i), "news@shop.example", "Shop", $"Sale {i}");
        }

        var mail = Mail();

        Assert.Equal(120, await mail.PollAsync());
        Assert.Null(mail.LastError);
    }

    [Fact]
    public async Task More_in_one_second_than_a_page_holds_does_not_stop_the_rest()
    {
        for (var i = 0; i < 60; i++)
        {
            _mailbox.Receive(_now.AddHours(-20), "news@shop.example", "Shop", $"Sale {i}");
        }

        _mailbox.Receive(_now.AddHours(-19), "dquill@school.example", "Dana Quill", "Re: Extension request");
        Wait("Prof. Quill", _now.AddDays(-1));
        var mail = Mail();

        await mail.PollAsync();
        await mail.PollAsync();

        Assert.NotNull(Waiting("Prof. Quill").RepliedAt);
        Assert.Equal(0, await mail.PollAsync());
    }

    [Theory]
    [InlineData("https://graph.microsoft.com.example/v1.0/me/messages")]
    [InlineData("http://graph.microsoft.com/v1.0/me/messages")]
    [InlineData("https://graph.microsoft.com:8443/v1.0/me/messages")]
    [InlineData("https://someone@graph.microsoft.com/v1.0/me/messages")]
    [InlineData("https://graph.microsoft.com/v1.0/users/someone/messages")]
    public async Task A_next_page_that_is_not_Microsofts_mail_is_never_asked_for(string start)
    {
        _mailbox.NextPageStart = start;
        for (var i = 0; i < 40; i++)
        {
            _mailbox.Receive(_now.AddHours(-20).AddMinutes(i), "news@shop.example", "Shop", $"Sale {i}");
        }

        var mail = Mail();

        Assert.Equal(25, await mail.PollAsync());
        Assert.Single(_mailbox.PagesRead);
        Assert.NotNull(mail.LastError);

        // The rest is after the read mark, so the next check gets it.
        Assert.True(await mail.PollAsync() > 0);
    }

    // Signing in.

    [Fact]
    public async Task A_dropped_connection_while_signing_in_keeps_trying_until_the_code_runs_out()
    {
        _mailbox.Problems.Enqueue(new HttpRequestException("Made up outage."));
        _mailbox.Problems.Enqueue(new TaskCanceledException("Made up timeout."));
        var tokens = new MailTokens(null);

        Assert.True(await Mail(tokens).FinishSignInAsync(new DeviceCode("ABC", "https://example.test", "code", 0, 60)));
        Assert.Equal("new", tokens.Token);
    }

    [Fact]
    public async Task Stopping_a_sign_in_still_stops_it()
    {
        using var stop = new CancellationTokenSource();
        stop.Cancel();

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => Mail().FinishSignInAsync(new DeviceCode("ABC", "https://example.test", "code", 0, 60), stop.Token));
    }
}
