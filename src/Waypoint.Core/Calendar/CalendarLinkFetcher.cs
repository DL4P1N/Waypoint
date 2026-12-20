using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;

namespace Waypoint.Core.Calendar;

public enum CalendarFetchOutcome
{
    /// <summary>The calendar sent something new, which is in <see cref="CalendarFetch.Body"/>.</summary>
    Changed,

    /// <summary>A 304, or the same body as last time. Nothing needs storing beyond the new state.</summary>
    Unchanged,

    /// <summary>The read didn't work. The last good events should be kept, and the state says when to try again.</summary>
    Failed,
}

/// <summary>One read of a calendar link: what happened, the body when it changed, and the state to keep for next time.</summary>
public sealed record CalendarFetch(CalendarFetchOutcome Outcome, string? Body, CalendarFetchState State);

/// <summary>
/// Reads a calendar link politely: it sends back the last ETag and Last-Modified, compares a hash of the body so an
/// unchanged calendar costs nothing, and waits longer after each failure. It only ever reads the link it's given, which
/// is one the user added, over https. The link is a secret, so it never goes into an error or a log line, and nor does
/// an address a redirect points to.
/// </summary>
public sealed class CalendarLinkFetcher(HttpClient http, TimeSpan? timeout = null)
{
    public const string UserAgent = "Waypoint calendar reader";

    public const int MostRedirects = 5;

    public const int MostBytes = 10 * 1024 * 1024;

    public static readonly TimeSpan Timeout = TimeSpan.FromSeconds(30);

    private readonly TimeSpan _timeout = timeout ?? Timeout;

    /// <summary>
    /// A client set up for calendar links: no cookies, and redirects left to
    /// <see cref="FetchAsync"/>, which follows at most <see cref="MostRedirects"/> and only to https links.
    /// </summary>
    public static HttpClient CreateClient() => new(new SocketsHttpHandler
    {
        AllowAutoRedirect = false,
        UseCookies = false,
        AutomaticDecompression = DecompressionMethods.All,
    })
    {
        Timeout = System.Threading.Timeout.InfiniteTimeSpan,
    };

    /// <summary>
    /// Reads <paramref name="link"/> once. It never throws for a failed read: the outcome is
    /// <see cref="CalendarFetchOutcome.Failed"/>, with the reason in the state's LastError. Only cancelling through
    /// <paramref name="cancellationToken"/> throws.
    /// </summary>
    public async Task<CalendarFetch> FetchAsync(string link, CalendarFetchState state, DateTimeOffset now, CancellationToken cancellationToken = default)
    {
        if (CalendarFeedSetup.Clean(link) is not { } clean)
        {
            return Fail(state, now, "the link isn't an https link");
        }

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(_timeout);
        var uri = new Uri(clean);
        try
        {
            for (var hops = 0; ; hops++)
            {
                using var request = new HttpRequestMessage(HttpMethod.Get, uri);
                request.Headers.TryAddWithoutValidation("User-Agent", UserAgent);
                request.Headers.TryAddWithoutValidation("Accept", "text/calendar, */*;q=0.5");
                if (state.ETag is { Length: > 0 } etag)
                {
                    request.Headers.TryAddWithoutValidation("If-None-Match", etag);
                }

                if (state.LastModified is { Length: > 0 } lastModified)
                {
                    request.Headers.TryAddWithoutValidation("If-Modified-Since", lastModified);
                }

                using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
                var status = (int)response.StatusCode;
                if (status is 301 or 302 or 303 or 307 or 308 && response.Headers.Location is { } location)
                {
                    if (hops >= MostRedirects)
                    {
                        return Fail(state, now, "it sent Waypoint on to too many other addresses");
                    }

                    // On Linux a bare "/next.ics" can read as a file path, so a leading slash is always taken as relative.
                    uri = location.IsAbsoluteUri && !location.OriginalString.StartsWith('/') ? location : new Uri(uri, location.OriginalString);

                    // Never from https down to plain http, which would show the calendar to anyone on the network.
                    if (uri.Scheme != Uri.UriSchemeHttps)
                    {
                        return Fail(state, now, "it sent Waypoint on to an address that isn't a secure web link");
                    }

                    continue;
                }

                var etagHeader = response.Headers.ETag?.ToString() ?? state.ETag;
                var lastModifiedHeader = response.Content.Headers.LastModified?.ToString("R") ?? state.LastModified;
                if (response.StatusCode == HttpStatusCode.NotModified)
                {
                    return new CalendarFetch(CalendarFetchOutcome.Unchanged, null, state.Succeeded(now, false, etagHeader, lastModifiedHeader, state.BodyHash));
                }

                if (!response.IsSuccessStatusCode)
                {
                    return Fail(state, now, Reason(status), RetryAfter(response, now));
                }

                if (response.Content.Headers.ContentLength > MostBytes || await ReadCapped(response.Content, timeout.Token) is not { } bytes)
                {
                    return Fail(state, now, "it's bigger than 10 MB");
                }

                var hash = Convert.ToHexStringLower(SHA256.HashData(bytes));
                var body = Decode(bytes, response.Content.Headers.ContentType);
                if (!body.Contains("BEGIN:VCALENDAR", StringComparison.OrdinalIgnoreCase))
                {
                    return Fail(state, now, "what it sent isn't a calendar. The link may be for a web page rather than the calendar itself");
                }

                // Taking part of a calendar as all of it would delete the events it's missing, with their done marks.
                if (!IcsDocument.IsWhole(body))
                {
                    return Fail(state, now, "only part of the calendar came through");
                }

                return hash == state.BodyHash
                    ? new CalendarFetch(CalendarFetchOutcome.Unchanged, null, state.Succeeded(now, false, etagHeader, lastModifiedHeader, hash))
                    : new CalendarFetch(CalendarFetchOutcome.Changed, body, state.Succeeded(now, true, etagHeader, lastModifiedHeader, hash));
            }
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            return Fail(state, now, $"it took longer than {_timeout.TotalSeconds:0} seconds to answer");
        }
        catch (Exception exception) when (exception is HttpRequestException or IOException or UriFormatException)
        {
            return Fail(state, now, "Waypoint couldn't reach it");
        }
    }

    /// <summary>Why a status failed, in words that fit after "Couldn't read it at 10:42 AM:".</summary>
    public static string Reason(int status) => status switch
    {
        404 or 410 => $"the link was not found ({status})",
        401 or 403 => $"the calendar turned Waypoint away ({status})",
        429 => $"the calendar asked Waypoint to wait ({status})",
        >= 500 => $"the calendar's server had a problem ({status})",
        _ => $"the calendar answered with an error ({status})",
    };

    private static CalendarFetch Fail(CalendarFetchState state, DateTimeOffset now, string reason, TimeSpan? retryAfter = null) =>
        new(CalendarFetchOutcome.Failed, null, state.Failed(now, reason, retryAfter));

    /// <summary>Retry-After, as seconds or a date, on a 429 or 503.</summary>
    private static TimeSpan? RetryAfter(HttpResponseMessage response, DateTimeOffset now) =>
        response.StatusCode is HttpStatusCode.TooManyRequests or HttpStatusCode.ServiceUnavailable && response.Headers.RetryAfter is { } retry
            ? retry.Delta ?? (retry.Date is { } date ? date - now : null)
            : null;

    private static async Task<byte[]?> ReadCapped(HttpContent content, CancellationToken cancellationToken)
    {
        await using var stream = await content.ReadAsStreamAsync(cancellationToken);
        using var buffer = new MemoryStream();
        var chunk = new byte[81920];
        int read;
        while ((read = await stream.ReadAsync(chunk, cancellationToken)) > 0)
        {
            if (buffer.Length + read > MostBytes)
            {
                return null;
            }

            buffer.Write(chunk, 0, read);
        }

        return buffer.ToArray();
    }

    /// <summary>The body as text: by its byte order mark, else its charset, else UTF-8, which iCalendar uses by default.</summary>
    private static string Decode(byte[] bytes, MediaTypeHeaderValue? contentType)
    {
        var encoding = Encoding.UTF8;
        if (contentType?.CharSet is { Length: > 0 } charset)
        {
            try
            {
                encoding = Encoding.GetEncoding(charset.Trim('"'));
            }
            catch (ArgumentException)
            {
            }
        }

        using var reader = new StreamReader(new MemoryStream(bytes), encoding, detectEncodingFromByteOrderMarks: true);
        return reader.ReadToEnd();
    }
}
