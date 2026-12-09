using Waypoint.Core.Email;

namespace Waypoint.Core.Ai;

/// <summary>
/// The API keys, each in its own file in the data folder through the same encrypted store as the Discord and Outlook
/// sign-ins (DPAPI for this Windows user on the PC). Keys never go in preferences, settings.json or a log, and the
/// Settings page only ever says whether one is saved.
/// </summary>
/// <remarks>
/// The OpenAI-compatible key is saved with the host it was entered for, and is only given back for that host, over
/// https or to this PC. A changed base URL can't send the key somewhere else.
/// </remarks>
public sealed class AiKeys(Func<string, ITokenStore> storeFor, string dataDirectory)
{
    public const string AnthropicFile = "ai-anthropic.key";
    public const string OpenAiFile = "ai-openai.key";

    private string AnthropicPath => Path.Combine(dataDirectory, AnthropicFile);

    private string OpenAiPath => Path.Combine(dataDirectory, OpenAiFile);

    public bool HasAnthropicKey => AnthropicKey() is not null;

    public string? AnthropicKey() => storeFor(AnthropicPath).Load() is { } key && !string.IsNullOrWhiteSpace(key) ? key.Trim() : null;

    public void SaveAnthropicKey(string key) => storeFor(AnthropicPath).Save(key.Trim());

    public void RemoveAnthropicKey() => Remove(AnthropicPath);

    /// <summary>The host the saved OpenAI-compatible key belongs to, or null with none saved.</summary>
    public string? OpenAiKeyHost() => ReadOpenAi()?.Host;

    /// <summary>
    /// The OpenAI-compatible key, but only for the host it was saved with, and only over https unless that host is
    /// this PC. Null otherwise, so nothing is sent.
    /// </summary>
    public string? OpenAiKeyFor(string baseUrl) =>
        ReadOpenAi() is { } saved && Uri.TryCreate(baseUrl, UriKind.Absolute, out var uri)
        && string.Equals(uri.Host, saved.Host, StringComparison.OrdinalIgnoreCase) && MaySendKeyTo(uri)
            ? saved.Key
            : null;

    /// <summary>Saves the key for <paramref name="baseUrl"/>'s host. Refused for a URL the key could never be sent to.</summary>
    public void SaveOpenAiKey(string baseUrl, string key)
    {
        if (!Uri.TryCreate(baseUrl, UriKind.Absolute, out var uri) || !MaySendKeyTo(uri))
        {
            throw new ArgumentException("A key can only be used over https, or with a model on this PC.", nameof(baseUrl));
        }

        storeFor(OpenAiPath).Save($"{uri.Host.ToLowerInvariant()}\n{key.Trim()}");
    }

    public void RemoveOpenAiKey() => Remove(OpenAiPath);

    /// <summary>Keys go only over https, or over http to this PC.</summary>
    public static bool MaySendKeyTo(Uri uri) =>
        uri.Scheme == Uri.UriSchemeHttps || (uri.Scheme == Uri.UriSchemeHttp && IsLoopback(uri.Host));

    public static bool IsLoopback(string host) =>
        host.Trim('[', ']').ToLowerInvariant() is "localhost" or "127.0.0.1" or "::1";

    private (string Host, string Key)? ReadOpenAi()
    {
        var stored = storeFor(OpenAiPath).Load();
        var split = stored?.IndexOf('\n') ?? -1;
        if (stored is null || split <= 0)
        {
            return null;
        }

        var key = stored[(split + 1)..].Trim();
        return key.Length > 0 ? (stored[..split].Trim(), key) : null;
    }

    private static void Remove(string path)
    {
        if (File.Exists(path))
        {
            File.Delete(path);
        }
    }
}
