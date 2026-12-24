using System.Globalization;
using System.Net;
using System.Net.Http.Headers;
using System.Security.Authentication;
using System.Text;
using System.Text.Json;

namespace Waypoint.Core.Budget.Teller;

/// <summary>An account Teller can read, as its accounts list gives it.</summary>
public sealed record TellerAccount(
    string Id,
    string EnrollmentId,
    string Institution,
    string Name,
    string Type,
    string? Subtype,
    string? LastFour,
    bool Open,
    bool HasTransactions = true,
    bool HasBalances = true);

/// <summary>An account's balances. Either can be missing, but Teller always gives at least one.</summary>
public sealed record TellerBalance(string AccountId, decimal? Ledger, decimal? Available);

/// <summary>
/// One transaction. Amount is signed the way Teller gives it: money leaving the account, such as a purchase, is
/// negative, and money coming in, such as a deposit, a refund, or a card payment, is positive.
/// </summary>
public sealed record TellerTransaction(
    string Id,
    string AccountId,
    DateOnly Date,
    string Description,
    decimal Amount,
    bool Pending,
    string? Type = null,
    string? Category = null,
    string? Counterparty = null);

/// <summary>
/// Reads accounts, balances, and transactions from Teller's API. The HTTP client carries the person's own Teller
/// certificate (see <see cref="TellerCertificate"/>), and each request carries the enrollment's access token as the
/// Basic auth user name. Nothing here writes a token or the certificate anywhere.
/// </summary>
public sealed class TellerClient(HttpClient http)
{
    public const string ApiBase = "https://api.teller.io";

    /// <summary>The API version the reading below follows, so a change in Teller's default can't change it.</summary>
    public const string ApiVersion = "2020-10-12";

    /// <summary>How many transactions are asked for at once. A full page means there may be older ones to page back to.</summary>
    public const int PageSize = 250;

    /// <summary>A cap, so an answer that keeps going can't loop forever.</summary>
    public const int MaxPages = 40;

    public async Task<IReadOnlyList<TellerAccount>> GetAccountsAsync(string accessToken, CancellationToken cancellationToken = default)
    {
        using var document = await GetAsync("/accounts", accessToken, cancellationToken);
        return document.RootElement.EnumerateArray().Select(ReadAccount).ToList();
    }

    public async Task<TellerBalance> GetBalancesAsync(string accessToken, string accountId, CancellationToken cancellationToken = default)
    {
        using var document = await GetAsync($"/accounts/{Uri.EscapeDataString(accountId)}/balances", accessToken, cancellationToken);
        var root = document.RootElement;
        return new TellerBalance(Text(root, "account_id") ?? accountId, Money(root, "ledger"), Money(root, "available"));
    }

    /// <summary>
    /// Every transaction on or after <paramref name="from"/>. Teller lists newest first, so a full page is followed by
    /// asking for the ones older than its last, until a page comes back short.
    /// </summary>
    public async Task<IReadOnlyList<TellerTransaction>> GetTransactionsAsync(string accessToken, string accountId, DateOnly from, CancellationToken cancellationToken = default)
    {
        var all = new List<TellerTransaction>();
        var seen = new HashSet<string>(StringComparer.Ordinal);
        string? before = null;
        for (var page = 0; page < MaxPages; page++)
        {
            var query = string.Create(CultureInfo.InvariantCulture, $"count={PageSize}&start_date={from:yyyy-MM-dd}") + (before is null ? "" : $"&from_id={Uri.EscapeDataString(before)}");
            using var document = await GetAsync($"/accounts/{Uri.EscapeDataString(accountId)}/transactions?{query}", accessToken, cancellationToken);
            var rows = document.RootElement.EnumerateArray().Select(element => ReadTransaction(element, accountId)).ToList();
            var added = 0;
            foreach (var row in rows.Where(row => seen.Add(row.Id)))
            {
                all.Add(row);
                added++;
            }

            if (rows.Count < PageSize || added == 0)
            {
                break;
            }

            before = rows[^1].Id;
        }

        return all;
    }

    /// <summary>
    /// Takes away this app's access to an account at Teller. The bank account itself is untouched. An account
    /// Teller no longer has is already gone, so that isn't a problem.
    /// </summary>
    public async Task RemoveAccountAsync(string accessToken, string accountId, CancellationToken cancellationToken = default)
    {
        using var request = Request(HttpMethod.Delete, $"/accounts/{Uri.EscapeDataString(accountId)}", accessToken);
        using var response = await SendAsync(request, cancellationToken);
        if (!response.IsSuccessStatusCode && response.StatusCode is not (HttpStatusCode.NotFound or HttpStatusCode.Gone))
        {
            throw await ProblemFromAsync(response, cancellationToken);
        }
    }

    private async Task<JsonDocument> GetAsync(string path, string accessToken, CancellationToken cancellationToken)
    {
        using var request = Request(HttpMethod.Get, path, accessToken);
        using var response = await SendAsync(request, cancellationToken);
        if (!response.IsSuccessStatusCode)
        {
            throw await ProblemFromAsync(response, cancellationToken);
        }

        try
        {
            return JsonDocument.Parse(await response.Content.ReadAsStringAsync(cancellationToken));
        }
        catch (JsonException exception)
        {
            throw new TellerException(TellerProblemKind.Other, null, "Teller's answer couldn't be read.", exception);
        }
    }

    private static HttpRequestMessage Request(HttpMethod method, string path, string accessToken)
    {
        var request = new HttpRequestMessage(method, ApiBase + path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Basic", Convert.ToBase64String(Encoding.UTF8.GetBytes($"{accessToken}:")));
        request.Headers.Add("Teller-Version", ApiVersion);
        return request;
    }

    /// <summary>Sends, turning a failure to connect into a problem the sync can name: offline, or a certificate turned down.</summary>
    private async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        try
        {
            return await http.SendAsync(request, cancellationToken);
        }
        catch (HttpRequestException exception) when (Has<AuthenticationException>(exception))
        {
            throw new TellerException(TellerProblemKind.Certificate, null, "The secure connection to Teller was turned down.", exception);
        }
        catch (HttpRequestException exception)
        {
            throw new TellerException(TellerProblemKind.Offline, null, "Teller couldn't be reached.", exception);
        }
        catch (TaskCanceledException exception) when (!cancellationToken.IsCancellationRequested)
        {
            throw new TellerException(TellerProblemKind.Offline, null, "Teller took too long to answer.", exception);
        }
    }

    private static bool Has<T>(Exception exception) where T : Exception
    {
        for (Exception? inner = exception; inner is not null; inner = inner.InnerException)
        {
            if (inner is T)
            {
                return true;
            }
        }

        return false;
    }

    private static async Task<TellerException> ProblemFromAsync(HttpResponseMessage response, CancellationToken cancellationToken)
    {
        string? code = null;
        string? message = null;
        try
        {
            using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync(cancellationToken));
            if (document.RootElement.ValueKind == JsonValueKind.Object && document.RootElement.TryGetProperty("error", out var error))
            {
                code = Text(error, "code");
                message = Text(error, "message");
            }
        }
        catch (JsonException)
        {
            // An error page that isn't JSON, such as from a proxy, is named by its status alone.
        }

        var kind = TellerProblems.Classify(response.StatusCode, code, message);
        return new TellerException(kind, code, $"Teller answered {(int)response.StatusCode}{(code is null ? "" : $" ({code})")}.");
    }

    private static TellerAccount ReadAccount(JsonElement element)
    {
        var links = element.TryGetProperty("links", out var found) && found.ValueKind == JsonValueKind.Object ? found : default;
        bool Linked(string name) => links.ValueKind != JsonValueKind.Object
            || (links.TryGetProperty(name, out var link) && link.ValueKind == JsonValueKind.String);

        return new TellerAccount(
            Text(element, "id") ?? throw new TellerException(TellerProblemKind.Other, null, "Teller sent an account with no ID."),
            Text(element, "enrollment_id") ?? "",
            element.TryGetProperty("institution", out var institution) && institution.ValueKind == JsonValueKind.Object ? Text(institution, "name") ?? "Bank" : "Bank",
            Text(element, "name") ?? "Account",
            Text(element, "type") ?? "",
            Text(element, "subtype"),
            Text(element, "last_four"),
            !string.Equals(Text(element, "status"), "closed", StringComparison.OrdinalIgnoreCase),
            Linked("transactions"),
            Linked("balances"));
    }

    private static TellerTransaction ReadTransaction(JsonElement element, string accountId)
    {
        var id = Text(element, "id") ?? throw new TellerException(TellerProblemKind.Other, null, "Teller sent a transaction with no ID.");
        var date = DateOnly.TryParseExact(Text(element, "date"), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var day)
            ? day
            : throw new TellerException(TellerProblemKind.Other, null, "Teller sent a transaction with no date.");
        var amount = Money(element, "amount") ?? throw new TellerException(TellerProblemKind.Other, null, "Teller sent a transaction with no amount.");
        var details = element.TryGetProperty("details", out var found) && found.ValueKind == JsonValueKind.Object ? found : default;
        var counterparty = details.ValueKind == JsonValueKind.Object && details.TryGetProperty("counterparty", out var party) && party.ValueKind == JsonValueKind.Object
            ? Text(party, "name")
            : null;
        return new TellerTransaction(
            id,
            Text(element, "account_id") ?? accountId,
            date,
            (Text(element, "description") ?? counterparty ?? "Bank transaction").Trim(),
            amount,
            string.Equals(Text(element, "status"), "pending", StringComparison.OrdinalIgnoreCase),
            Text(element, "type"),
            details.ValueKind == JsonValueKind.Object ? Text(details, "category") : null,
            counterparty);
    }

    private static string? Text(JsonElement element, string name) =>
        element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() : null;

    /// <summary>Teller gives money as text, such as "-12.34". A number is read too, in case one ever comes as one.</summary>
    private static decimal? Money(JsonElement element, string name)
    {
        if (element.ValueKind != JsonValueKind.Object || !element.TryGetProperty(name, out var value))
        {
            return null;
        }

        return value.ValueKind switch
        {
            JsonValueKind.String when decimal.TryParse(value.GetString(), NumberStyles.Number, CultureInfo.InvariantCulture, out var parsed) => parsed,
            JsonValueKind.Number => value.GetDecimal(),
            _ => null,
        };
    }
}
