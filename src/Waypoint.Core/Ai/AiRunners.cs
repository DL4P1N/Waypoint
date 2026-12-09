using Waypoint.Core.Remote;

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
/// <param name="http">Makes the HTTP client the API runners use. Null for one shared client that never follows a redirect.</param>
/// <param name="preferences">Where the OpenAI-compatible runner remembers which structured-output rung works.</param>
public sealed class AiRunners(string workingDirectory, AiKeys? keys = null, Func<HttpClient>? http = null, IPreferences? preferences = null) : IAiRunnerFactory
{
    // One client for every call, so connections are reused. Redirects aren't followed, so a key can't be sent on to
    // another address.
    private static readonly Lazy<HttpClient> Shared = new(() =>
        new HttpClient(new SocketsHttpHandler { AllowAutoRedirect = false, PooledConnectionLifetime = TimeSpan.FromMinutes(10) })
        {
            Timeout = Timeout.InfiniteTimeSpan,
        });

    public string WorkingDirectory => workingDirectory;

    public AiKeys? Keys => keys;

    public Func<HttpClient> Http => http ?? (() => Shared.Value);

    public IPreferences? Preferences => preferences;

    public IAiRunner? Create(AiSettings settings) => settings.Provider switch
    {
        AiProviderKind.ClaudeCli => new ClaudeCliRunner(workingDirectory, settings.QuickModel, settings.WritingModelOrQuick),
        AiProviderKind.Anthropic => keys?.AnthropicKey() is { } key ? Anthropic(settings, key) : null,
        AiProviderKind.OpenAiCompatible => OpenAi(settings, settings.BaseUrl is { } baseUrl ? keys?.OpenAiKeyFor(baseUrl) : null),
        _ => null,
    };

    /// <summary>The Anthropic runner with <paramref name="key"/>, which may be one typed on the page and not saved yet.</summary>
    public AnthropicApiRunner Anthropic(AiSettings settings, string key) =>
        new(Http, key, settings.QuickModel, settings.WritingModelOrQuick);

    /// <summary>
    /// The OpenAI-compatible runner, or null without an address or a model. <paramref name="key"/> is null for a
    /// model on this PC, or when the saved key belongs to another host, so it's never sent there.
    /// </summary>
    public OpenAiCompatibleRunner? OpenAi(AiSettings settings, string? key) =>
        string.IsNullOrWhiteSpace(settings.BaseUrl) || string.IsNullOrWhiteSpace(settings.QuickModel)
            ? null
            : new OpenAiCompatibleRunner(Http, settings.BaseUrl, key, settings.QuickModel, settings.WritingModelOrQuick, preferences);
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
