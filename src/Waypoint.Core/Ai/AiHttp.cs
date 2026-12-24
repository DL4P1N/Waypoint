using System.Globalization;
using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;

namespace Waypoint.Core.Ai;

/// <summary>
/// What the two API runners share: sending JSON with a time limit, asking again after a short wait when the provider
/// is busy, and turning what went wrong into an <see cref="AiProviderException"/> with a plain sentence. A key is
/// never part of any message or detail.
/// </summary>
internal static class AiHttp
{
    /// <summary>Busy answers (429, 529, 5xx) are asked again this many times.</summary>
    public const int BusyRetries = 2;

    /// <summary>The longest wait honoured from a retry-after header, so one call can't hang on it.</summary>
    private static readonly TimeSpan LongestWait = TimeSpan.FromSeconds(30);

    private const int MaxDetailLength = 400;

    /// <summary>A waiting step tests replace, so retries don't really wait.</summary>
    public delegate Task Wait(TimeSpan delay, CancellationToken cancellationToken);

    public static readonly Wait RealWait = Task.Delay;

    /// <summary>
    /// Sends what <paramref name="build"/> makes, asking again up to <see cref="BusyRetries"/> times while the provider
    /// is busy, and gives back the answer's status and body. The time limit covers every try together.
    /// </summary>
    public static async Task<(HttpStatusCode Status, string Body)> SendAsync(
        HttpClient client,
        Func<HttpRequestMessage> build,
        TimeSpan limit,
        Wait wait,
        string? key,
        CancellationToken cancellationToken)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(limit);
        try
        {
            for (var attempt = 0; ; attempt++)
            {
                using var request = build();
                using var response = await client.SendAsync(request, HttpCompletionOption.ResponseContentRead, timeout.Token);
                var body = await response.Content.ReadAsStringAsync(timeout.Token);
                var status = (int)response.StatusCode;
                if (status is >= 300 and < 400)
                {
                    throw new AiProviderException(
                        AiProblem.Redirected,
                        "That address sent Waypoint somewhere else, so nothing was sent. Check the address.",
                        Redact($"{status} to {response.Headers.Location}", key));
                }

                if (IsBusy(status) && attempt < BusyRetries)
                {
                    await wait(RetryAfter(response) ?? TimeSpan.FromSeconds(2 << attempt), timeout.Token);
                    continue;
                }

                return (response.StatusCode, body);
            }
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            throw new TimeoutException("AI took too long to answer.");
        }
        catch (HttpRequestException exception)
        {
            throw new AiProviderException(AiProblem.Offline, "The AI provider couldn't be reached. Check you're online, or that the model on this PC is running.", Redact(exception.Message, key));
        }
    }

    public static bool IsBusy(int status) => status is 429 or 529 or >= 500;

    private static TimeSpan? RetryAfter(HttpResponseMessage response)
    {
        var after = response.Headers.RetryAfter;
        var wait = after?.Delta ?? (after?.Date is { } date ? date - DateTimeOffset.UtcNow : null);
        if (wait is null && response.Headers.TryGetValues("retry-after", out var values)
            && double.TryParse(values.FirstOrDefault(), NumberStyles.Float, CultureInfo.InvariantCulture, out var seconds))
        {
            wait = TimeSpan.FromSeconds(seconds);
        }

        return wait is { } some ? TimeSpan.FromTicks(Math.Clamp(some.Ticks, 0, LongestWait.Ticks)) : null;
    }

    /// <summary>A JSON body, sent as UTF-8 without a byte order mark.</summary>
    public static StringContent Json(object body)
    {
        var content = new StringContent(JsonSerializer.Serialize(body), new UTF8Encoding(false));
        content.Headers.ContentType = new MediaTypeHeaderValue("application/json");
        return content;
    }

    /// <summary>The provider's error type and message, from the usual <c>{"error": {...}}</c> shape, or the body cut short.</summary>
    public static (string? Type, string Message) ReadError(string body)
    {
        try
        {
            using var document = JsonDocument.Parse(body);
            var root = document.RootElement;
            if (root.ValueKind == JsonValueKind.Object && root.TryGetProperty("error", out var error))
            {
                if (error.ValueKind == JsonValueKind.String)
                {
                    return (null, error.GetString() ?? "");
                }

                if (error.ValueKind == JsonValueKind.Object)
                {
                    var type = Text(error, "type") ?? Text(error, "code") ?? Text(error, "status");
                    return (type, Text(error, "message") ?? "");
                }
            }
        }
        catch (JsonException)
        {
        }

        return (null, body.Length > MaxDetailLength ? body[..MaxDetailLength] : body);
    }

    private static string? Text(JsonElement element, string name) =>
        element.TryGetProperty(name, out var value) ? value.ValueKind == JsonValueKind.String ? value.GetString() : value.ToString() : null;

    /// <summary>The detail for the log: the status and the provider's words, with the key taken out and cut short.</summary>
    public static string Detail(HttpStatusCode status, string body, string? key)
    {
        var (type, message) = ReadError(body);
        var detail = $"{(int)status} {type} {message}".Trim();
        return Redact(detail.Length > MaxDetailLength ? detail[..MaxDetailLength] : detail, key);
    }

    /// <summary>Takes <paramref name="key"/> out of <paramref name="text"/>, in case a provider repeats it back.</summary>
    public static string Redact(string text, string? key) =>
        string.IsNullOrEmpty(key) ? text : text.Replace(key, "[key]", StringComparison.Ordinal);

    /// <summary>
    /// A failed answer as a plain problem. The shared statuses are read here; each runner reads the ones that only it
    /// sends first.
    /// </summary>
    public static AiProviderException Problem(HttpStatusCode status, string body, string? key, string model)
    {
        var (type, message) = ReadError(body);
        var detail = Detail(status, body, key);
        var lower = $"{type} {message}".ToLowerInvariant();
        return (int)status switch
        {
            _ when lower.Contains("credit", StringComparison.Ordinal) || lower.Contains("billing", StringComparison.Ordinal)
                || lower.Contains("insufficient_quota", StringComparison.Ordinal) || lower.Contains("spend", StringComparison.Ordinal) =>
                new AiProviderException(AiProblem.NoCredit, "The account has no credit left.", detail),
            401 => new AiProviderException(AiProblem.BadKey, "That key wasn't accepted.", detail),
            402 => new AiProviderException(AiProblem.NoCredit, "The account has no credit left.", detail),
            403 => new AiProviderException(AiProblem.BadKey, "That key isn't allowed to do this.", detail),
            404 => new AiProviderException(AiProblem.ModelNotFound, $"The model {model} isn't one this key can use. Check its name.", detail),
            413 => new AiProviderException(AiProblem.TooLong, "That was more than the model can read at once.", detail),
            // Google's APIs answer a wrong key with a 400: "API key not valid. Please pass a valid API key."
            400 when IsAboutKey(body) => new AiProviderException(AiProblem.BadKey, "That key wasn't accepted.", detail),
            400 when lower.Contains("too long", StringComparison.Ordinal) || lower.Contains("context", StringComparison.Ordinal) =>
                new AiProviderException(AiProblem.TooLong, "That was more than the model can read at once.", detail),
            429 => new AiProviderException(AiProblem.RateLimited, "The AI provider says to slow down for now. Try again in a minute.", detail),
            >= 500 => new AiProviderException(AiProblem.Busy, "The AI provider is busy right now. Try again in a minute.", detail),
            _ => new AiProviderException(AiProblem.Rejected, "The AI provider turned that request down.", detail),
        };
    }

    /// <summary>
    /// Whether a 400 says the key is wrong, by Google's reason for it or its message. Looked for in the whole body,
    /// since Google's OpenAI-compatible endpoint can wrap the error in a list.
    /// </summary>
    private static bool IsAboutKey(string body) =>
        body.Contains("API_KEY_INVALID", StringComparison.Ordinal)
        || body.Contains("API key not valid", StringComparison.OrdinalIgnoreCase)
        || body.Contains("invalid_api_key", StringComparison.OrdinalIgnoreCase);

    /// <summary>The first balanced <c>{...}</c> in <paramref name="text"/>, for replies that wrap the JSON in words or a code fence.</summary>
    public static string? FirstObject(string text)
    {
        var start = text.IndexOf('{', StringComparison.Ordinal);
        while (start >= 0)
        {
            var depth = 0;
            var inString = false;
            for (var i = start; i < text.Length; i++)
            {
                var c = text[i];
                if (inString)
                {
                    if (c == '\\')
                    {
                        i++;
                    }
                    else if (c == '"')
                    {
                        inString = false;
                    }

                    continue;
                }

                if (c == '"')
                {
                    inString = true;
                }
                else if (c == '{')
                {
                    depth++;
                }
                else if (c == '}' && --depth == 0)
                {
                    return text[start..(i + 1)];
                }
            }

            start = text.IndexOf('{', start + 1);
        }

        return null;
    }

    /// <summary>
    /// <paramref name="text"/> read as the answer object. Anything that isn't a JSON object throws
    /// <see cref="AiInvalidReplyException"/>, so the guard asks once more.
    /// </summary>
    /// <param name="usage">What the reply cost, kept with the exception so it's still counted.</param>
    public static JsonElement ReadAnswer(string? text, bool findObject, AiUsage? usage = null)
    {
        var json = text?.Trim() ?? "";
        if (findObject && FirstObject(json) is { } found)
        {
            json = found;
        }

        if (json.Length == 0)
        {
            throw new AiInvalidReplyException("there was no JSON answer") { Usage = usage };
        }

        try
        {
            using var document = JsonDocument.Parse(json);
            return document.RootElement.ValueKind == JsonValueKind.Object
                ? document.RootElement.Clone()
                : throw new AiInvalidReplyException("the answer wasn't a JSON object") { Usage = usage };
        }
        catch (JsonException exception)
        {
            throw new AiInvalidReplyException("the answer wasn't valid JSON", exception) { Usage = usage };
        }
    }

    public static long Count(JsonElement usage, string name) =>
        usage.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number && value.TryGetInt64(out var count) ? count : 0;

    /// <summary>The model ids from a <c>{"data": [{"id": ...}]}</c> list, which both APIs give, sorted and without repeats.</summary>
    public static IReadOnlyList<string> ReadModelIds(string body)
    {
        try
        {
            using var document = JsonDocument.Parse(body);
            if (document.RootElement.ValueKind == JsonValueKind.Object
                && document.RootElement.TryGetProperty("data", out var data) && data.ValueKind == JsonValueKind.Array)
            {
                return data.EnumerateArray()
                    .Select(model => model.ValueKind == JsonValueKind.Object && model.TryGetProperty("id", out var id) ? id.GetString() : null)
                    .OfType<string>()
                    .Where(id => id.Length > 0)
                    .Distinct(StringComparer.Ordinal)
                    .ToList();
            }
        }
        catch (JsonException)
        {
        }

        return [];
    }
}
