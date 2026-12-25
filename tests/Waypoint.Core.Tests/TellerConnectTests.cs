using System.Net;
using System.Text;
using Waypoint.Core.Budget.Teller;

namespace Waypoint.Core.Tests;

/// <summary>
/// The page Teller Connect runs in: only this PC's loopback names, only under its one-time token, the enrollment
/// taken once, and the listener closed once it's done.
/// </summary>
public sealed class TellerConnectTests
{
    private const string Enrollment = """{"accessToken":"token_madeup_fabrikam","user":{"id":"usr_1"},"enrollment":{"id":"enr_9","institution":{"name":"Fabrikam Savings Bank"}},"signatures":[]}""";

    private static TellerConnectHandler Handler(string? enrollmentId = null) => new(50123, "abc123token", "app_madeup42", enrollmentId);

    private static TellerRequest Get(string path, string host = "127.0.0.1:50123") => new("GET", path, host, null, "");

    private static TellerRequest Post(string path, string body, string host = "127.0.0.1:50123", string? origin = "http://127.0.0.1:50123") => new("POST", path, host, origin, body);

    [Fact]
    public void The_page_loads_connect_js_with_the_application_id_and_no_secret()
    {
        var response = Handler().Handle(Get("/connect/abc123token"));

        Assert.Equal(200, response.Status);
        Assert.Contains("https://cdn.teller.io/connect/connect.js", response.Body);
        Assert.Contains("\"applicationId\":\"app_madeup42\"", response.Body);
        Assert.Contains("\"environment\":\"development\"", response.Body);
        Assert.Contains("no-referrer", response.Body);
        Assert.Null(response.Ends);
    }

    [Fact]
    public void Link_again_opens_connect_on_the_enrollment()
    {
        Assert.Contains("\"enrollmentId\":\"enr_9\"", Handler("enr_9").Handle(Get("/connect/abc123token")).Body);
    }

    [Fact]
    public void The_page_also_answers_on_localhost()
    {
        Assert.Equal(200, Handler().Handle(Get("/connect/abc123token", "localhost:50123")).Status);
        Assert.Equal(200, Handler().Handle(Post("/done/abc123token", Enrollment, "localhost:50123", "http://localhost:50123")).Status);
    }

    [Theory]
    [InlineData("/connect/wrongtoken")]
    [InlineData("/connect/abc123toke")]
    [InlineData("/connect")]
    [InlineData("/")]
    [InlineData("/connect/abc123token/extra")]
    public void A_wrong_or_missing_token_finds_nothing(string path) => Assert.Equal(404, Handler().Handle(Get(path)).Status);

    [Theory]
    [InlineData("evil.example:50123")]
    [InlineData("127.0.0.1:50124")]
    [InlineData(null)]
    public void Another_host_name_is_turned_away(string? host) =>
        Assert.Equal(403, Handler().Handle(new TellerRequest("GET", "/connect/abc123token", host, null, "")).Status);

    [Fact]
    public void A_post_from_another_site_is_turned_away() =>
        Assert.Equal(403, Handler().Handle(Post("/done/abc123token", Enrollment, origin: "https://evil.example")).Status);

    [Fact]
    public void The_enrollment_is_taken_once_and_the_token_is_used_up()
    {
        var handler = Handler();

        var first = handler.Handle(Post("/done/abc123token", Enrollment));
        var second = handler.Handle(Post("/done/abc123token", Enrollment));

        Assert.Equal(200, first.Status);
        var result = first.Ends!;
        Assert.Equal(TellerConnectEnd.Linked, result.End);
        Assert.Equal(new TellerEnrollment("token_madeup_fabrikam", "enr_9", "Fabrikam Savings Bank"), result.Enrollment);
        Assert.Equal(410, second.Status);
        Assert.Null(second.Ends);
        Assert.Equal(410, handler.Handle(Get("/connect/abc123token")).Status);
        Assert.Equal(410, handler.Handle(Post("/exit/abc123token", "")).Status);
        Assert.True(handler.Finished);
    }

    [Theory]
    [InlineData("")]
    [InlineData("not json")]
    [InlineData("""{"accessToken":"","enrollment":{"id":"enr_9"}}""")]
    [InlineData("""{"accessToken":"token_x"}""")]
    public void Something_that_is_not_an_enrollment_is_turned_away_and_the_token_still_works(string body)
    {
        var handler = Handler();

        Assert.Equal(400, handler.Handle(Post("/done/abc123token", body)).Status);
        Assert.False(handler.Finished);
        Assert.Equal(200, handler.Handle(Post("/done/abc123token", Enrollment)).Status);
    }

    [Fact]
    public void Closing_connect_ends_it_without_a_bank()
    {
        var response = Handler().Handle(Post("/exit/abc123token", ""));

        Assert.Equal(TellerConnectEnd.Closed, response.Ends!.End);
        Assert.Null(response.Ends.Enrollment);
    }

    [Fact]
    public void A_get_cannot_hand_over_an_enrollment() =>
        Assert.Equal(405, Handler().Handle(Get("/done/abc123token")).Status);

    [Fact]
    public void A_printed_enrollment_never_shows_its_token() =>
        Assert.DoesNotContain("token_madeup_fabrikam", TellerConnectHandler.Enrollment(Enrollment)!.ToString());

    [Fact]
    public async Task The_listener_serves_the_page_takes_the_enrollment_once_and_closes()
    {
        await using var server = TellerConnectServer.Start("app_madeup42", null);
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(10) };

        var page = await http.GetAsync(server.Address);
        Assert.Equal(HttpStatusCode.OK, page.StatusCode);
        Assert.Contains("app_madeup42", await page.Content.ReadAsStringAsync());
        Assert.Equal("no-referrer", page.Headers.GetValues("Referrer-Policy").Single());
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync(new Uri(server.Address, "/connect/wrongtoken"))).StatusCode);

        var done = await http.PostAsync(new Uri(server.Address, server.Address.AbsolutePath.Replace("/connect/", "/done/")), new StringContent(Enrollment, Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.OK, done.StatusCode);

        var result = await server.Result.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal(TellerConnectEnd.Linked, result.End);
        Assert.Equal("enr_9", result.Enrollment!.EnrollmentId);
        Assert.False(server.IsListening);
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => http.GetAsync(server.Address));
    }

    [Fact]
    public async Task The_listener_answers_on_localhost_too()
    {
        await using var server = TellerConnectServer.Start("app_madeup42", null);
        using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(10) };

        Assert.Equal(HttpStatusCode.OK, (await http.GetAsync(server.LocalhostAddress)).StatusCode);
    }

    [Fact]
    public async Task The_listener_stops_on_its_own_when_nothing_comes_back_in_time()
    {
        await using var server = TellerConnectServer.Start("app_madeup42", null, TimeSpan.FromMilliseconds(200));

        var result = await server.Result.WaitAsync(TimeSpan.FromSeconds(10));

        Assert.Equal(TellerConnectEnd.TimedOut, result.End);
        Assert.False(server.IsListening);
    }

    [Fact]
    public async Task Stopping_the_listener_ends_it_as_stopped()
    {
        var server = TellerConnectServer.Start("app_madeup42", null);

        await server.DisposeAsync();

        Assert.Equal(TellerConnectEnd.Stopped, (await server.Result).End);
        Assert.False(server.IsListening);
    }

    [Fact]
    public async Task Stopping_right_after_starting_still_ends_it_as_stopped()
    {
        // Stopped before its listening loop gets going, which once threw "Not listening" out of the stop.
        await Task.WhenAll(Enumerable.Range(0, 200).Select(async _ =>
        {
            var server = TellerConnectServer.Start("app_madeup42", null);
            await server.DisposeAsync();
            Assert.Equal(TellerConnectEnd.Stopped, (await server.Result).End);
        }));
    }

    [Fact]
    public async Task The_enrollment_is_kept_even_when_the_answer_cannot_be_sent()
    {
        await using var server = TellerConnectServer.Start("app_madeup42", null);
        var post = $"POST /done/{server.Address.AbsolutePath.Split('/')[^1]} HTTP/1.1\r\nHost: 127.0.0.1:{server.Port}\r\nContent-Type: application/json\r\nContent-Length: {Encoding.UTF8.GetByteCount(Enrollment)}\r\n\r\n{Enrollment}";

        // The browser went away before the answer could be written.
        await server.ServeAsync(new GoneBeforeTheAnswer(Encoding.UTF8.GetBytes(post)));

        var result = await server.Result.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal(TellerConnectEnd.Linked, result.End);
        Assert.Equal("enr_9", result.Enrollment!.EnrollmentId);
    }

    [Fact]
    public void The_page_says_waypoint_has_it_only_once_the_enrollment_was_taken()
    {
        var page = Handler().Handle(Get("/connect/abc123token")).Body;

        var sent = page.IndexOf("send(\"done\"", StringComparison.Ordinal);
        var told = page.IndexOf("Waypoint has it", StringComparison.Ordinal);
        Assert.True(sent >= 0 && told > sent, "\"Waypoint has it\" should only come after the enrollment is sent");
        Assert.Contains("response.ok", page[sent..told]);
    }

    /// <summary>Reads out one request, then fails every write, the way a closed browser tab does.</summary>
    private sealed class GoneBeforeTheAnswer(byte[] request) : MemoryStream(request)
    {
        public override void Write(byte[] buffer, int offset, int count) => throw new IOException("The browser went away.");

        public override ValueTask WriteAsync(ReadOnlyMemory<byte> buffer, CancellationToken cancellationToken = default) => throw new IOException("The browser went away.");

        public override Task WriteAsync(byte[] buffer, int offset, int count, CancellationToken cancellationToken) => throw new IOException("The browser went away.");
    }
}
