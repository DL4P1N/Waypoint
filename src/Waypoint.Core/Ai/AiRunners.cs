namespace Waypoint.Core.Ai;

/// <summary>Makes the runner for the chosen provider. <see cref="AiGate"/> asks it on each call.</summary>
public interface IAiRunnerFactory
{
    /// <summary>The runner for <paramref name="settings"/>' provider, or null if it can't be made, such as with no key saved.</summary>
    IAiRunner? Create(AiSettings settings);
}

/// <summary>
/// The real providers. Settings > AI's Test it makes a runner here too, from the settings on the page before they're
/// saved, so it tests exactly what would be used.
/// </summary>
/// <param name="workingDirectory">Where the Claude Code CLI runs: the data folder.</param>
/// <param name="keys">The saved API keys. Null where none can be saved.</param>
/// <param name="http">Makes the HTTP client the API runners use.</param>
public sealed class AiRunners(string workingDirectory, AiKeys? keys = null, Func<HttpClient>? http = null) : IAiRunnerFactory
{
    public string WorkingDirectory => workingDirectory;

    public AiKeys? Keys => keys;

    public Func<HttpClient> Http => http ?? (() => new HttpClient { Timeout = Timeout.InfiniteTimeSpan });

    public IAiRunner? Create(AiSettings settings) => settings.Provider switch
    {
        AiProviderKind.ClaudeCli => new ClaudeCliRunner(workingDirectory, settings.QuickModel, settings.WritingModelOrQuick),

        // T1 plugs the API runners in here, reading the key through Keys (AnthropicKey, OpenAiKeyFor(baseUrl)) and
        // returning null when the key is missing or may not be sent to that URL.
        AiProviderKind.Anthropic => null,
        AiProviderKind.OpenAiCompatible => null,
        _ => null,
    };
}

/// <summary>How long one call may take, by provider and size. Make it smaller's 25 second rescue limit sits on top of these.</summary>
public static class AiTimeouts
{
    public static TimeSpan For(AiSize size, bool local) => size switch
    {
        AiSize.Writing => TimeSpan.FromMinutes(local ? 10 : 4),
        _ => TimeSpan.FromMinutes(local ? 4 : 2),
    };

    /// <summary>Whether a base URL points at this PC, as Ollama and LM Studio do, so calls get the longer limits.</summary>
    public static bool IsLocal(string? baseUrl) =>
        Uri.TryCreate(baseUrl, UriKind.Absolute, out var uri) && AiKeys.IsLoopback(uri.Host);
}
