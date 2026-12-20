using System.Net;
using System.Net.Http.Headers;
using Waypoint.Core.Calendar;

namespace Waypoint.Core.Tests;

public class CalendarLinkFetcherTests
{
    private const string Link = "https://calendar.example.test/made-up/secret-x7Qa.ics";
    private const string Body = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:a\r\nDTSTART;VALUE=DATE:20261218\r\nSUMMARY:Made-up\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
    private static readonly DateTimeOffset Now = new(2026, 12, 8, 16, 42, 0, TimeSpan.Zero);

    /// <summary>Answers each request with the next response, and keeps the requests to look at.</summary>
    private sealed class FakeCalendar(params Func<HttpRequestMessage, HttpResponseMessage>[] answers) : HttpMessageHandler
    {
        private int _next;

        public List<HttpRequestMessage> Requests { get; } = [];

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Requests.Add(request);
            var answer = answers[Math.Min(_next++, answers.Length - 1)];
            return Task.FromResult(answer(request));
        }
    }

    private sealed class SlowCalendar : HttpMessageHandler
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            await Task.Delay(Timeout.Infinite, cancellationToken);
            return new HttpResponseMessage(HttpStatusCode.OK);
        }
    }

    private static HttpResponseMessage Ok(string body = Body, string? etag = null)
    {
        var response = new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body) };
        if (etag is not null)
        {
            response.Headers.ETag = new EntityTagHeaderValue(etag);
        }

        return response;
    }

    private static HttpResponseMessage Status(HttpStatusCode status) => new(status) { Content = new StringContent("") };

    private static HttpResponseMessage Redirect(string to)
    {
        var response = Status(HttpStatusCode.Found);
        response.Headers.Location = new Uri(to, to.StartsWith('/') ? UriKind.Relative : UriKind.Absolute);
        return response;
    }

    private static async Task<(CalendarFetch Fetch, FakeCalendar Calendar)> Fetch(CalendarFetchState state, params Func<HttpRequestMessage, HttpResponseMessage>[] answers)
    {
        var calendar = new FakeCalendar(answers);
        var fetch = await new CalendarLinkFetcher(new HttpClient(calendar)).FetchAsync(Link, state, Now);
        return (fetch, calendar);
    }

    [Fact]
    public async Task A_first_read_brings_the_body_and_remembers_its_etag_and_hash()
    {
        var (fetch, calendar) = await Fetch(CalendarFetchState.New, _ => Ok(etag: "\"v1\""));

        Assert.Equal(CalendarFetchOutcome.Changed, fetch.Outcome);
        Assert.Equal(Body, fetch.Body);
        Assert.Equal("\"v1\"", fetch.State.ETag);
        Assert.Equal(64, fetch.State.BodyHash!.Length);
        Assert.Equal(Now, fetch.State.CheckedAt);
        Assert.Equal(Now, fetch.State.ChangedAt);
        Assert.Equal(Now.AddHours(1), fetch.State.NextTryAt);
        Assert.Equal(0, fetch.State.Failures);

        var request = calendar.Requests.Single();
        Assert.Equal(CalendarLinkFetcher.UserAgent, request.Headers.UserAgent.ToString());
        Assert.False(request.Headers.Contains("If-None-Match"));
        Assert.False(request.Headers.Contains("Cookie"));
    }

    [Fact]
    public async Task A_304_is_unchanged_and_the_etag_and_date_are_sent_back()
    {
        var earlier = Now.AddHours(-1);
        var state = new CalendarFetchState("\"v1\"", "Tue, 08 Dec 2026 15:00:00 GMT", "abc", earlier, earlier);

        var (fetch, calendar) = await Fetch(state, _ => Status(HttpStatusCode.NotModified));

        Assert.Equal(CalendarFetchOutcome.Unchanged, fetch.Outcome);
        Assert.Null(fetch.Body);
        Assert.Equal(Now, fetch.State.CheckedAt);
        Assert.Equal(earlier, fetch.State.ChangedAt);
        Assert.Equal("abc", fetch.State.BodyHash);
        Assert.Equal("\"v1\"", calendar.Requests.Single().Headers.GetValues("If-None-Match").Single());
        Assert.Equal("Tue, 08 Dec 2026 15:00:00 GMT", calendar.Requests.Single().Headers.GetValues("If-Modified-Since").Single());
    }

    [Fact]
    public async Task The_same_body_again_is_unchanged_even_when_the_calendar_ignores_etags()
    {
        var (first, _) = await Fetch(CalendarFetchState.New, _ => Ok());
        var (second, _) = await Fetch(first.State with { NextTryAt = null }, _ => Ok());
        var (third, _) = await Fetch(second.State, _ => Ok(Body.Replace("Made-up", "Made-up, changed", StringComparison.Ordinal)));

        Assert.Equal(CalendarFetchOutcome.Unchanged, second.Outcome);
        Assert.Null(second.Body);
        Assert.Equal(CalendarFetchOutcome.Changed, third.Outcome);
        Assert.NotEqual(first.State.BodyHash, third.State.BodyHash);
    }

    [Theory]
    [InlineData(HttpStatusCode.NotFound, "the link was not found (404)")]
    [InlineData(HttpStatusCode.Gone, "the link was not found (410)")]
    [InlineData(HttpStatusCode.Forbidden, "the calendar turned Waypoint away (403)")]
    [InlineData(HttpStatusCode.InternalServerError, "the calendar's server had a problem (500)")]
    [InlineData(HttpStatusCode.BadRequest, "the calendar answered with an error (400)")]
    public async Task A_failed_read_keeps_the_last_good_state_and_says_why_without_the_link(HttpStatusCode status, string reason)
    {
        var good = new CalendarFetchState("\"v1\"", null, "abc", Now.AddHours(-2), Now.AddDays(-1));

        var (fetch, _) = await Fetch(good, _ => Status(status));

        Assert.Equal(CalendarFetchOutcome.Failed, fetch.Outcome);
        Assert.Equal(reason, fetch.State.LastError);
        Assert.Equal(1, fetch.State.Failures);
        Assert.Equal(Now.AddHours(1), fetch.State.NextTryAt);
        Assert.Equal(good with { LastError = reason, Failures = 1, NextTryAt = Now.AddHours(1) }, fetch.State);
        Assert.DoesNotContain("x7Qa", fetch.State.LastError, StringComparison.Ordinal);
    }

    [Fact]
    public async Task Failures_in_a_row_wait_1_2_4_8_then_24_hours_and_a_good_read_clears_them()
    {
        var state = CalendarFetchState.New;
        var waits = new List<TimeSpan>();
        for (var i = 0; i < 7; i++)
        {
            state = (await Fetch(state, _ => Status(HttpStatusCode.BadGateway))).Fetch.State;
            waits.Add(state.NextTryAt!.Value - Now);
        }

        Assert.Equal([1, 2, 4, 8, 24, 24, 24], waits.Select(wait => wait.TotalHours));
        Assert.Equal(7, state.Failures);

        var good = (await Fetch(state, _ => Ok())).Fetch.State;
        Assert.Equal(0, good.Failures);
        Assert.Null(good.LastError);
        Assert.Equal(Now.AddHours(1), good.NextTryAt);
    }

    [Fact]
    public async Task Retry_after_is_honored_on_429_and_503()
    {
        var (slowDown, _) = await Fetch(CalendarFetchState.New, _ =>
        {
            var response = Status(HttpStatusCode.TooManyRequests);
            response.Headers.RetryAfter = new RetryConditionHeaderValue(TimeSpan.FromHours(3));
            return response;
        });
        var (busy, _) = await Fetch(CalendarFetchState.New, _ =>
        {
            var response = Status(HttpStatusCode.ServiceUnavailable);
            response.Headers.RetryAfter = new RetryConditionHeaderValue(Now.AddHours(6));
            return response;
        });
        var (soon, _) = await Fetch(CalendarFetchState.New, _ =>
        {
            var response = Status(HttpStatusCode.ServiceUnavailable);
            response.Headers.RetryAfter = new RetryConditionHeaderValue(TimeSpan.FromMinutes(5));
            return response;
        });
        var (forAges, _) = await Fetch(CalendarFetchState.New, _ =>
        {
            var response = Status(HttpStatusCode.TooManyRequests);
            response.Headers.RetryAfter = new RetryConditionHeaderValue(TimeSpan.FromDays(90));
            return response;
        });

        Assert.Equal(Now.AddHours(3), slowDown.State.NextTryAt);
        Assert.Equal("the calendar asked Waypoint to wait (429)", slowDown.State.LastError);
        Assert.Equal(Now.AddHours(6), busy.State.NextTryAt);
        Assert.Equal(Now.AddHours(1), soon.State.NextTryAt);
        Assert.Equal(Now + CalendarFetchState.LongestWait, forAges.State.NextTryAt);
    }

    [Fact]
    public async Task Redirects_are_followed_up_to_five_times()
    {
        var (fetch, calendar) = await Fetch(
            CalendarFetchState.New,
            _ => Redirect("https://other.example.test/one.ics"),
            _ => Redirect("/two.ics"),
            _ => Ok());

        Assert.Equal(CalendarFetchOutcome.Changed, fetch.Outcome);
        Assert.Equal(
            ["https://calendar.example.test/made-up/secret-x7Qa.ics", "https://other.example.test/one.ics", "https://other.example.test/two.ics"],
            calendar.Requests.Select(request => request.RequestUri!.AbsoluteUri));
    }

    [Fact]
    public async Task Too_many_redirects_fail()
    {
        var (fetch, calendar) = await Fetch(CalendarFetchState.New, _ => Redirect("https://other.example.test/again.ics"));

        Assert.Equal(CalendarFetchOutcome.Failed, fetch.Outcome);
        Assert.Equal(6, calendar.Requests.Count);
        Assert.Equal("it sent Waypoint on to too many other addresses", fetch.State.LastError);
    }

    [Fact]
    public async Task A_redirect_to_something_other_than_a_web_link_fails()
    {
        var (fetch, _) = await Fetch(CalendarFetchState.New, _ => Redirect("file:///c:/made-up.ics"));

        Assert.Equal("it sent Waypoint on to an address that isn't a secure web link", fetch.State.LastError);
    }

    [Fact]
    public async Task A_redirect_down_to_plain_http_is_not_followed()
    {
        var (fetch, calendar) = await Fetch(CalendarFetchState.New, _ => Redirect("http://calendar.example.test/made-up/secret-x7Qa.ics"));

        Assert.Equal(CalendarFetchOutcome.Failed, fetch.Outcome);
        Assert.Single(calendar.Requests);
        Assert.Equal("it sent Waypoint on to an address that isn't a secure web link", fetch.State.LastError);
    }

    [Fact]
    public async Task A_plain_http_link_is_not_fetched()
    {
        var calendar = new FakeCalendar(_ => Ok());

        var fetch = await new CalendarLinkFetcher(new HttpClient(calendar)).FetchAsync("http://calendar.example.test/made-up.ics", CalendarFetchState.New, Now);

        Assert.Equal(CalendarFetchOutcome.Failed, fetch.Outcome);
        Assert.Equal("the link isn't an https link", fetch.State.LastError);
        Assert.Empty(calendar.Requests);
    }

    [Fact]
    public async Task Webcal_links_are_read_over_https()
    {
        var calendar = new FakeCalendar(_ => Ok());

        await new CalendarLinkFetcher(new HttpClient(calendar)).FetchAsync("webcal://calendar.example.test/made-up.ics", CalendarFetchState.New, Now);

        Assert.Equal("https://calendar.example.test/made-up.ics", calendar.Requests.Single().RequestUri!.AbsoluteUri);
    }

    [Fact]
    public async Task A_link_that_isnt_a_web_link_is_not_fetched()
    {
        var calendar = new FakeCalendar(_ => Ok());

        var fetch = await new CalendarLinkFetcher(new HttpClient(calendar)).FetchAsync("ftp://calendar.example.test/made-up.ics", CalendarFetchState.New, Now);

        Assert.Equal(CalendarFetchOutcome.Failed, fetch.Outcome);
        Assert.Empty(calendar.Requests);
    }

    [Fact]
    public async Task A_web_page_instead_of_a_calendar_fails_and_keeps_the_old_hash()
    {
        var good = new CalendarFetchState(null, null, "abc", Now.AddHours(-2), Now.AddDays(-1));

        var (fetch, _) = await Fetch(good, _ => Ok("<html>Sign in</html>"));

        Assert.Equal(CalendarFetchOutcome.Failed, fetch.Outcome);
        Assert.Equal("abc", fetch.State.BodyHash);
        Assert.StartsWith("what it sent isn't a calendar", fetch.State.LastError, StringComparison.Ordinal);
    }

    [Fact]
    public async Task A_body_over_10_mb_fails_with_or_without_a_length()
    {
        var big = "BEGIN:VCALENDAR\r\n" + new string('x', CalendarLinkFetcher.MostBytes);

        var (stated, _) = await Fetch(CalendarFetchState.New, _ => Ok(big));
        var (streamed, _) = await Fetch(CalendarFetchState.New, _ =>
            new HttpResponseMessage(HttpStatusCode.OK) { Content = new StreamContent(new MemoryStream(System.Text.Encoding.UTF8.GetBytes(big))) });

        Assert.Equal("it's bigger than 10 MB", stated.State.LastError);
        Assert.Equal("it's bigger than 10 MB", streamed.State.LastError);
    }

    [Fact]
    public async Task A_calendar_that_doesnt_answer_in_time_fails()
    {
        var fetch = await new CalendarLinkFetcher(new HttpClient(new SlowCalendar()), TimeSpan.FromMilliseconds(100)).FetchAsync(Link, CalendarFetchState.New, Now);

        Assert.Equal(CalendarFetchOutcome.Failed, fetch.Outcome);
        Assert.StartsWith("it took longer than", fetch.State.LastError, StringComparison.Ordinal);
    }

    [Fact]
    public async Task A_network_failure_fails_plainly()
    {
        var (fetch, _) = await Fetch(CalendarFetchState.New, _ => throw new HttpRequestException("No such host is known. (calendar.example.test:443)"));

        Assert.Equal("Waypoint couldn't reach it", fetch.State.LastError);
    }

    [Fact]
    public async Task Cancelling_throws_rather_than_counting_as_a_failure()
    {
        using var stop = new CancellationTokenSource();
        stop.Cancel();

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            new CalendarLinkFetcher(new HttpClient(new SlowCalendar())).FetchAsync(Link, CalendarFetchState.New, Now, stop.Token));
    }

    [Fact]
    public void A_link_is_due_on_its_next_try_or_a_few_minutes_before()
    {
        var state = new CalendarFetchState(NextTryAt: Now);

        Assert.True(CalendarFetchState.New.IsDue(Now));
        Assert.True(state.IsDue(Now.AddMinutes(-4)));
        Assert.False(state.IsDue(Now.AddMinutes(-10)));
    }

    [Fact]
    public void A_week_of_failures_is_noticed()
    {
        var added = Now.AddDays(-30);
        var failing = new CalendarFetchState(CheckedAt: Now.AddDays(-7), Failures: 9);

        Assert.True(failing.FailingTooLong(Now, added));
        Assert.False(failing.FailingTooLong(Now.AddHours(-1), added));
        Assert.False((failing with { Failures = 0 }).FailingTooLong(Now, added));
        Assert.True(new CalendarFetchState(Failures: 3).FailingTooLong(Now, Now.AddDays(-8)));
    }

    [Theory]
    [InlineData("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:a\r\nDTSTART;VALUE=DATE:20261218\r\nSUMMARY:Made-up\r\nEND:VEVENT\r\n")]
    [InlineData("BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:a\r\nDTSTART;VALUE=DATE:20261218\r\nSUMMARY:Made-up\r\nDESCRIPTION:END:VCALENDAR\r\n")]
    [InlineData("BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\nBEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\n")]
    public async Task A_calendar_cut_off_partway_is_a_failed_read(string body)
    {
        var (fetch, _) = await Fetch(CalendarFetchState.New, _ => Ok(body, "\"cut\""));

        Assert.Equal(CalendarFetchOutcome.Failed, fetch.Outcome);
        Assert.Null(fetch.Body);
        Assert.Null(fetch.State.ETag);
        Assert.Null(fetch.State.BodyHash);
        Assert.Equal("only part of the calendar came through", fetch.State.LastError);
        Assert.Throws<FormatException>(() => IcsParser.Read(body, Now, TimeZoneInfo.Utc));
    }

    [Theory]
    [InlineData("begin:vcalendar\nend:vcalendar")]
    [InlineData("BEGIN:VCALENDAR\r\nEND:VCALENDAR \r\n\r\n")]
    [InlineData("BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\nBEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n")]
    public async Task A_whole_calendar_is_read_however_its_end_is_written(string body)
    {
        var (fetch, _) = await Fetch(CalendarFetchState.New, _ => Ok(body));

        Assert.Equal(CalendarFetchOutcome.Changed, fetch.Outcome);
        Assert.Empty(IcsParser.Read(body, Now, TimeZoneInfo.Utc).Events);
    }
}
