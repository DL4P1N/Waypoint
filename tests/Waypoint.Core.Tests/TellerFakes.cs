using System.IO.Compression;
using System.Net;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>
/// Stands in for Teller's API, with made-up banks and accounts. Each answer is looked up by the request's path (and
/// method for anything but GET); a path with no answer gets Teller's not-found error. Requests are kept to check.
/// </summary>
internal sealed class FakeTeller : HttpMessageHandler
{
    public readonly Dictionary<string, Func<HttpRequestMessage, HttpResponseMessage>> Routes = new(StringComparer.Ordinal);

    public readonly List<(HttpMethod Method, string PathAndQuery, string? Authorization, string? Version)> Requests = [];

    /// <summary>When set, every request fails as if the network were down.</summary>
    public Exception? Throw { get; set; }

    public void Json(string path, object body, HttpStatusCode status = HttpStatusCode.OK) =>
        Routes[path] = _ => Answer(status, JsonSerializer.Serialize(body));

    public void Error(string path, HttpStatusCode status, string code, string message) =>
        Json(path, new { error = new { code, message } }, status);

    public static HttpResponseMessage Answer(HttpStatusCode status, string body) =>
        new(status) { Content = new StringContent(body, Encoding.UTF8, "application/json") };

    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        Requests.Add((request.Method, request.RequestUri!.PathAndQuery, request.Headers.Authorization?.ToString(),
            request.Headers.TryGetValues("Teller-Version", out var version) ? version.Single() : null));
        if (Throw is { } problem)
        {
            throw problem;
        }

        var path = request.RequestUri!.AbsolutePath;
        var key = request.Method == HttpMethod.Get ? path : $"{request.Method} {path}";
        return Task.FromResult(Routes.TryGetValue(key, out var route)
            ? route(request)
            : Answer(HttpStatusCode.NotFound, """{"error":{"code":"not_found","message":"Not found."}}"""));
    }

    public static object Account(string id, string enrollment, string institution, string name, string type, string subtype, string lastFour) => new
    {
        id,
        enrollment_id = enrollment,
        institution = new { id = institution.ToLowerInvariant().Replace(' ', '_'), name = institution },
        name,
        type,
        subtype,
        last_four = lastFour,
        currency = "USD",
        status = "open",
        links = new
        {
            self = $"https://api.teller.io/accounts/{id}",
            balances = $"https://api.teller.io/accounts/{id}/balances",
            transactions = $"https://api.teller.io/accounts/{id}/transactions",
        },
    };

    public static object Transaction(string id, string account, string date, string amount, string description, string status = "posted", string type = "card_payment", string? category = null) => new
    {
        id,
        account_id = account,
        date,
        amount,
        description,
        status,
        type,
        running_balance = (string?)null,
        details = new { processing_status = "complete", category, counterparty = new { name = description, type = "organization" } },
    };

    public static object Balance(string account, string? ledger, string? available) => new { account_id = account, ledger, available };
}

/// <summary>Keeps a secret in memory, as the PC keeps it encrypted, so a test can see what was stored.</summary>
internal sealed class MemoryTokens : ITokenStore
{
    public string? Value { get; private set; }

    public string? Load() => Value;

    public void Save(string token) => Value = token;
}

/// <summary>A made-up certificate and key, made fresh for each test, in a zip shaped like Teller's teller.zip.</summary>
internal static class TestCertificate
{
    public static (string Certificate, string Key) Pem(DateTimeOffset? notBefore = null, DateTimeOffset? notAfter = null)
    {
        using var rsa = RSA.Create(2048);
        var request = new CertificateRequest("CN=Made-up Waypoint test", rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
        // Fixed dates, so the tests' made-up clock is always inside them, whenever the tests run.
        using var certificate = request.CreateSelfSigned(
            notBefore ?? new DateTimeOffset(2020, 1, 1, 0, 0, 0, TimeSpan.Zero),
            notAfter ?? new DateTimeOffset(2045, 1, 1, 0, 0, 0, TimeSpan.Zero));
        return (certificate.ExportCertificatePem(), rsa.ExportPkcs8PrivateKeyPem());
    }

    public static MemoryStream Zip(string? certificate, string? key, string folder = "")
    {
        var stream = new MemoryStream();
        using (var archive = new ZipArchive(stream, ZipArchiveMode.Create, leaveOpen: true))
        {
            void Add(string name, string text)
            {
                using var writer = new StreamWriter(archive.CreateEntry(folder + name).Open());
                writer.Write(text);
            }

            if (certificate is not null)
            {
                Add("certificate.pem", certificate);
            }

            if (key is not null)
            {
                Add("private_key.pem", key);
            }
        }

        stream.Position = 0;
        return stream;
    }

    public static MemoryStream Zip()
    {
        var (certificate, key) = Pem();
        return Zip(certificate, key);
    }
}
