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

    /// <summary>Microsoft's sign-in pages, answering every request with one made-up error.</summary>
    private sealed class Refusing(string error, string description) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.BadRequest)
            {
                Content = new StringContent(System.Text.Json.JsonSerializer.Serialize(new { error, error_description = description })),
            });
    }

    private OutlookMail Refused(string error, string description) =>
        new(new HttpClient(new Refusing(error, description)), _database, new OutlookSettings("id"), new MemoryTokens(null));

    private const string Trace = "\r\nTrace ID: 00000000-0000-0000-0000-000000000000\r\nCorrelation ID: 00000000-0000-0000-0000-000000000000\r\nTimestamp: 2026-11-02 18:00:00Z";

    [Fact]
    public async Task An_app_registered_for_one_organization_is_told_to_allow_personal_accounts()
    {
        var mail = Refused("invalid_request", "AADSTS9002332: Application 'id'(Made up app) is configured for use by Microsoft Entra users only. Please do not use the /consumers endpoint to serve this request." + Trace);

        var problem = await Assert.ThrowsAsync<EmailSignInException>(() => mail.BeginSignInAsync());

        Assert.Equal(OutlookMail.NeedsPersonalAccounts, problem.Message);
        Assert.Contains("personal", problem.Message);
    }

    [Fact]
    public async Task An_app_id_Microsoft_does_not_know_says_to_check_it()
    {
        var mail = Refused("unauthorized_client", "AADSTS700016: Application with identifier 'id' was not found in the directory 'Microsoft Accounts'." + Trace);

        var problem = await Assert.ThrowsAsync<EmailSignInException>(() => mail.BeginSignInAsync());

        Assert.Equal(OutlookMail.UnknownAppId, problem.Message);
    }

    [Fact]
    public async Task Public_client_flows_left_off_is_named_when_the_sign_in_is_turned_down()
    {
        var mail = Refused("invalid_client", "AADSTS7000218: The request body must contain the following parameter: 'client_assertion' or 'client_secret'." + Trace);

        var problem = await Assert.ThrowsAsync<EmailSignInException>(() => mail.FinishSignInAsync(new DeviceCode("ABC", "https://example.test", "code", 0, 60)));

        Assert.Equal(OutlookMail.NeedsPublicClientFlows, problem.Message);
        Assert.Contains("Allow public client flows", problem.Message);
    }

    [Fact]
    public async Task Any_other_refusal_shows_what_Microsoft_said_without_its_trace_lines()
    {
        var mail = Refused("invalid_scope", "AADSTS70011: The provided value for the input parameter 'scope' is not valid." + Trace);

        var problem = await Assert.ThrowsAsync<EmailSignInException>(() => mail.BeginSignInAsync());

        Assert.Equal("Microsoft said: AADSTS70011: The provided value for the input parameter 'scope' is not valid.", problem.Message);
    }

    [Theory]
    [InlineData("authorization_declined")]
    [InlineData("expired_token")]
    public async Task Saying_no_on_Microsofts_page_or_running_out_of_time_is_a_sign_in_that_did_not_finish(string error)
    {
        var mail = Refused(error, "Made up description.");

        Assert.False(await mail.FinishSignInAsync(new DeviceCode("ABC", "https://example.test", "code", 0, 60)));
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
