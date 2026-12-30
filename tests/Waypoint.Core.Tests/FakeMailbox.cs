using System.Globalization;
using System.Net;
using System.Text.Json;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>
/// A made-up mailbox behind Microsoft's addresses. It gives mail after the time asked for, oldest first, a page at a
/// time with a next-page link, the way Microsoft Graph does. Every address asked for is kept.
/// </summary>
internal sealed class FakeMailbox : HttpMessageHandler
{
    private sealed record Mail(string Id, DateTime ReceivedUtc, string Address, string? Name, string Subject);

    private readonly List<Mail> _mail = [];

    public List<string> Urls { get; } = [];

    public IEnumerable<string> PagesRead => Urls.Where(url => url.Contains("/messages"));

    /// <summary>The most given at once, whatever was asked for.</summary>
    public int PageLimit { get; set; } = 25;

    /// <summary>What a next page's link starts with. Only tests of a wrong one change it.</summary>
    public string NextPageStart { get; set; } = "https://graph.microsoft.com/v1.0/me/mailFolders('inbox')/messages";

    /// <summary>When it's set, each answer waits for this first.</summary>
    public Task? Answers { get; set; }

    /// <summary>The error the sign-in address gives, or null while the sign-in is good.</summary>
    public string? SignInError { get; set; }

    /// <summary>Problems to give in place of the next answers, one each.</summary>
    public Queue<Exception> Problems { get; } = new();

    public void Receive(DateTime at, string address, string? name, string subject) =>
        _mail.Add(new Mail($"m{_mail.Count + 1}", at.ToUniversalTime(), address, name, subject));

    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        var url = Uri.UnescapeDataString(request.RequestUri!.ToString());
        Urls.Add(url);
        if (Answers is { } answers)
        {
            await answers.WaitAsync(cancellationToken);
        }

        if (Problems.TryDequeue(out var problem))
        {
            throw problem;
        }

        if (url.Contains("/devicecode"))
        {
            return Json(HttpStatusCode.OK, new { user_code = "ABC", verification_uri = "https://example.test", device_code = "code", interval = 0, expires_in = 60 });
        }

        if (url.Contains("/token"))
        {
            return SignInError is { } error
                ? Json(HttpStatusCode.BadRequest, new { error, error_description = "Made up description." })
                : Json(HttpStatusCode.OK, new { access_token = "a", refresh_token = "new" });
        }

        var since = DateTime.Parse(After(url, "receivedDateTime gt "), CultureInfo.InvariantCulture, DateTimeStyles.AdjustToUniversal);
        var skip = url.Contains("$skip=") ? int.Parse(After(url, "$skip="), CultureInfo.InvariantCulture) : 0;
        var size = Math.Min(PageLimit, int.Parse(After(url, "$top="), CultureInfo.InvariantCulture));

        // Mail in the second read to comes back, since Microsoft keeps finer times than it gives.
        var found = _mail.Where(mail => mail.ReceivedUtc >= since).OrderBy(mail => mail.ReceivedUtc).ToList();
        var page = new Dictionary<string, object>
        {
            ["value"] = found.Skip(skip).Take(size).Select(mail => new
            {
                id = mail.Id,
                subject = mail.Subject,
                receivedDateTime = mail.ReceivedUtc.ToString("yyyy-MM-ddTHH:mm:ssZ", CultureInfo.InvariantCulture),
                from = new { emailAddress = new { address = mail.Address, name = mail.Name } },
            }).ToList(),
        };
        if (found.Count > skip + size)
        {
            page["@odata.nextLink"] = $"{NextPageStart}?$top={size}&$skip={skip + size}&$filter={Uri.EscapeDataString($"receivedDateTime gt {After(url, "receivedDateTime gt ")}")}";
        }

        return Json(HttpStatusCode.OK, page);
    }

    private static string After(string url, string name) => url[(url.IndexOf(name, StringComparison.Ordinal) + name.Length)..].Split('&')[0];

    private static HttpResponseMessage Json(HttpStatusCode status, object body) => new(status) { Content = new StringContent(JsonSerializer.Serialize(body)) };
}

/// <summary>A sign-in kept in memory.</summary>
internal sealed class MailTokens(string? token = "old") : ITokenStore
{
    public string? Token { get; private set; } = token;

    public string? Load() => Token;

    public void Save(string value) => Token = value;
}
