using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

public sealed class OutlookMailTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public OutlookMailTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class MemoryTokens(string? token) : ITokenStore
    {
        public string? Token { get; private set; } = token;

        public string? Load() => Token;

        public void Save(string value) => Token = value;
    }

    private sealed class FakeServer(string messages, HttpStatusCode mailStatus = HttpStatusCode.OK, string? tokenError = null) : HttpMessageHandler
    {
        public List<string> Urls { get; } = [];

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var url = request.RequestUri!.ToString();
            Urls.Add(url);
            return Task.FromResult(url.Contains("/token")
                ? tokenError is null
                    ? new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("""{"access_token":"a","refresh_token":"new"}""") }
                    : new HttpResponseMessage(HttpStatusCode.BadRequest) { Content = new StringContent($$"""{"error":"{{tokenError}}","error_description":"Made up description."}""") }
                : new HttpResponseMessage(mailStatus) { Content = new StringContent(messages) });
        }
    }

    private static string Message(string id, string from, string subject, string body, string received = "2026-11-02T18:00:00Z") =>
        $$$"""{"id":"{{{id}}}","subject":"{{{subject}}}","receivedDateTime":"{{{received}}}","from":{"emailAddress":{"address":"{{{from}}}"}},"body":{"content":"{{{body}}}"}}""";

    [Fact]
    public async Task New_messages_are_read_once_and_the_place_is_kept()
    {
        var body = "{\"value\":[" + string.Join(",",
            Message("m1", "news@shop.example", "Sale", "Nothing here"),
            Message("m2", "friend@example.com", "Lunch?", "Tuesday works")) + "]}";
        var tokens = new MemoryTokens("old");
        var mail = new OutlookMail(new HttpClient(new FakeServer(body)), _database, new OutlookSettings("id"), tokens);

        var first = await mail.PollAsync();
        var second = await mail.PollAsync();

        Assert.Null(mail.LastError);
        Assert.Equal(2, first);
        Assert.Equal(0, second);
        Assert.Equal("new", tokens.Token);
        Assert.Equal("2026-11-02T18:00:00Z", _database.GetPreference("outlook_last_received"));
    }

    [Fact]
    public async Task Only_who_sent_it_and_the_subject_are_asked_for()
    {
        var server = new FakeServer("{\"value\":[]}");
        var mail = new OutlookMail(new HttpClient(server), _database, new OutlookSettings("id"), new MemoryTokens("old"));

        await mail.PollAsync();

        var url = Uri.UnescapeDataString(Assert.Single(server.Urls, url => url.Contains("/messages")));
        Assert.Contains("$select=id,subject,from,receivedDateTime", url);
        Assert.DoesNotContain("body", url);
        Assert.DoesNotContain("internetMessageHeaders", url);
    }

    [Fact]
    public async Task Money_emails_are_never_read_as_purchases_or_deposits()
    {
        _database.SaveBudgetAccount(new BudgetAccount("Cushion fund", AccountKind.Cushion, 50000, new DateOnly(2026, 10, 7)));
        var body = "{\"value\":[" + string.Join(",",
            Message("m1", "alerts@lucerne.example.com", "New charge on your card", "A charge of $12.00 at Panera was made."),
            Message("m2", "alerts@fabrikam.example.com", "Deposit received", "Your deposit of $95.00 posted."),
            Message("m3", "notify@tailspinpay.example.com", "Sam Lee sent you $12.00", "tacos")) + "]}";
        var mail = new OutlookMail(new HttpClient(new FakeServer(body)), _database, new OutlookSettings("id"), new MemoryTokens("old"));

        Assert.Equal(3, await mail.PollAsync());

        var day = new DateOnly(2026, 11, 2);
        Assert.Empty(_database.GetSpending(day.AddDays(-1), day.AddDays(1)));
        Assert.Equal(50000, _database.GetBudgetAccounts().Single().BalanceCents);
        Assert.Empty(_database.GetWaitingRepayments());
    }

    [Fact]
    public async Task An_email_that_cannot_be_read_is_skipped_and_the_rest_still_are()
    {
        var body = "{\"value\":[" + string.Join(",",
            """{"id":"m1","subject":"No sender here","receivedDateTime":"2026-11-02T17:00:00Z","body":{"content":"Just text"}}""",
            """{"id":"m3","subject":"No time","from":{"emailAddress":{"address":"friend@example.com"}}}""",
            Message("m4", "friend@example.com", "Lunch?", "Tuesday works")) + "]}";
        var mail = new OutlookMail(new HttpClient(new FakeServer(body)), _database, new OutlookSettings("id"), new MemoryTokens("old"));

        var read = await mail.PollAsync();

        Assert.Equal(2, read);
        Assert.Equal(OutlookMail.UnreadableEmail, mail.LastError);
        Assert.Equal("2026-11-02T18:00:00Z", _database.GetPreference("outlook_last_received"));
    }

    [Fact]
    public async Task A_failed_poll_is_reported_and_keeps_the_place()
    {
        _database.SetPreference("outlook_last_received", "2026-11-01T00:00:00Z");
        var mail = new OutlookMail(new HttpClient(new FakeServer("{}", HttpStatusCode.Unauthorized)), _database, new OutlookSettings("id"), new MemoryTokens("old"));

        await mail.PollAsync();

        Assert.NotNull(mail.LastError);
        Assert.Equal("2026-11-01T00:00:00Z", _database.GetPreference("outlook_last_received"));
    }

    [Fact]
    public async Task A_sign_in_microsoft_ended_shows_as_needing_sign_in_until_it_is_done_again()
    {
        var tokens = new MemoryTokens("old");
        var dead = new FakeServer("{\"value\":[]}", tokenError: "invalid_grant");
        var mail = new OutlookMail(new HttpClient(dead), _database, new OutlookSettings("id"), tokens);
        Assert.True(mail.IsConnected);

        await mail.PollAsync();
        await mail.PollAsync();

        // Told once, and not tried again with the same sign-in, even by a fresh copy after a restart.
        Assert.Single(dead.Urls);
        Assert.Equal(OutlookMail.SignInEnded, mail.LastError);
        var restarted = new OutlookMail(new HttpClient(dead), _database, new OutlookSettings("id"), tokens);
        Assert.False(restarted.IsConnected);
        Assert.True(restarted.NeedsSignIn);

        var signIn = new OutlookMail(new HttpClient(new FakeServer("{\"value\":[]}")), _database, new OutlookSettings("id"), tokens);
        Assert.True(await signIn.FinishSignInAsync(new DeviceCode("ABC", "https://example.test", "code", 0, 60)));
        Assert.True(signIn.IsConnected);
        Assert.False(signIn.NeedsSignIn);
    }

    [Fact]
    public async Task Another_sign_in_error_is_one_failed_try_and_stays_connected()
    {
        var mail = new OutlookMail(new HttpClient(new FakeServer("{\"value\":[]}", tokenError: "temporarily_unavailable")), _database, new OutlookSettings("id"), new MemoryTokens("old"));

        await mail.PollAsync();

        Assert.Equal("Made up description.", mail.LastError);
        Assert.True(mail.IsConnected);
    }

    [Fact]
    public async Task Nothing_runs_until_signed_in()
    {
        var server = new FakeServer("{}");
        var mail = new OutlookMail(new HttpClient(server), _database, new OutlookSettings("id"), new MemoryTokens(null));

        await mail.PollAsync();

        Assert.False(mail.IsConnected);
        Assert.Empty(server.Urls);
    }
}
