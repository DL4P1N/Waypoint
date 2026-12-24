using System.Diagnostics;
using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Capture;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Ai;

/// <summary>What's typed in Settings > AI's provider part, before it's saved.</summary>
/// <param name="Preset">The OpenAI-compatible preset's key, such as "ollama". Unused by the other providers.</param>
public sealed record AiProviderForm(AiProviderKind Provider, string? Preset, string? BaseUrl, string? QuickModel, string? WritingModel);

/// <summary>What Test it found: whether it works, one plain line to show, and the models the provider lists.</summary>
public sealed record AiTestResult(bool Working, string Line, IReadOnlyList<string> Models);

/// <summary>
/// Settings > AI on this PC: the switch, the provider, the keys, the ticks, and Test it. The settings go in
/// preferences, and keys only into <see cref="AiKeys"/>, never into preferences, settings.json, a reply or the log.
/// </summary>
/// <param name="claudeVersion">Runs <c>claude --version</c>. Tests replace it, so nothing is started.</param>
public sealed class AiSetup(
    IPreferences preferences,
    AiKeys keys,
    AiRunners runners,
    Func<DateTime>? clock = null,
    Func<CancellationToken, Task<string>>? claudeVersion = null)
{
    public const string ClaudeNotInstalled = "Claude Code isn't installed, or Windows can't find it.";
    public const string ClaudeSignedOut = "Claude Code isn't signed in. Open a terminal to sign in, then test again.";
    public const string ClaudeLimit = "Your Claude plan's usage limit is reached for now.";
    public const string ContextTooShort =
        "It answered, but missed the end of a long message, so its context is too short. Raise its context length to at least 16,000 tokens, then test again.";

    public const string CannotSort = "It answered, but not in the way Waypoint needs to sort a message. Try another model.";

    /// <summary>The made-up message Test it has sorted.</summary>
    private const string SampleMessage = "buy oat milk";

    /// <summary>The tiny call Test it makes. It asks for <c>{"ok": true}</c>.</summary>
    public const string OkSchema = """{"type":"object","additionalProperties":false,"required":["ok"],"properties":{"ok":{"type":"boolean"}}}""";

    private const string EchoSchema = """{"type":"object","additionalProperties":false,"required":["code"],"properties":{"code":{"type":"string"}}}""";

    /// <summary>About 10,000 tokens of filler for the long-input check on a model on this PC.</summary>
    private const int FillerSentences = 800;

    private static readonly string[] CodeWords = ["lantern", "harbor", "meadow", "pebble", "thistle", "compass", "orchard", "ember"];

    /// <summary>Raised after AI is turned on or off, or a provider, key or tick is saved, so what waited on it can go.</summary>
    public event Action? Changed;

    public AiSettings Load() => AiSettingsStore.Load(preferences);

    /// <summary>"Use AI": saved as soon as it's clicked. AI stays off until a provider is picked and saved too.</summary>
    public string SetEnabled(bool on)
    {
        var settings = Load() with { Enabled = on };
        AiSettingsStore.Save(preferences, settings);
        Changed?.Invoke();
        return !on ? "AI is off. Everything uses what Waypoint does on its own."
            : settings.Provider is null ? "Pick a provider below and press Save. AI stays off until one is saved."
            : $"AI is on, with {AiChoices.ProviderName(settings.Provider.Value)}.";
    }

    public void SetFeature(AiFeature feature, bool on)
    {
        var settings = Load();
        var features = settings.Features.ToHashSet();
        if (on)
        {
            features.Add(feature);
        }
        else
        {
            features.Remove(feature);
        }

        AiSettingsStore.Save(preferences, settings with { Features = features });
        Changed?.Invoke();
    }

    public void SetShareBudget(bool on) => AiSettingsStore.Save(preferences, Load() with { ShareBudgetNumbers = on });

    /// <summary>Whether a key is saved that this provider would use, so the page can say "A key is saved".</summary>
    public bool HasKey(AiProviderKind provider, string? baseUrl) => provider switch
    {
        AiProviderKind.Anthropic => keys.HasAnthropicKey,
        AiProviderKind.OpenAiCompatible => keys.OpenAiKeyHost() is { } host && Host(baseUrl) is { } typed && string.Equals(host, typed, StringComparison.OrdinalIgnoreCase),
        _ => false,
    };

    /// <summary>
    /// Saves the provider, the address and the models, and the key if one was typed. A blank key keeps the saved one.
    /// A new address host removes the OpenAI-compatible key, so it can't be sent somewhere else. Says how it went.
    /// </summary>
    public string Save(AiProviderForm form, string? typedKey)
    {
        var key = string.IsNullOrWhiteSpace(typedKey) ? null : typedKey.Trim();
        var baseUrl = Clean(form.BaseUrl);
        var notes = new List<string>();
        if (form.Provider == AiProviderKind.OpenAiCompatible)
        {
            if (baseUrl is null || !Uri.TryCreate(baseUrl, UriKind.Absolute, out var address) || address.Scheme is not ("http" or "https"))
            {
                return "Type the provider's address, like https://api.openai.com/v1. Nothing was saved.";
            }

            if (key is not null && !AiKeys.MaySendKeyTo(address))
            {
                return "A key is only sent over https, or to a model on this PC. Check the address starts with https://. Nothing was saved.";
            }

            if (keys.OpenAiKeyHost() is { } savedHost && !string.Equals(savedHost, address.Host, StringComparison.OrdinalIgnoreCase))
            {
                keys.RemoveOpenAiKey();
                if (key is null)
                {
                    notes.Add($"The key saved for {savedHost} was removed, since the address changed. Paste the key for the new address.");
                }
            }

            if (key is not null)
            {
                keys.SaveOpenAiKey(baseUrl, key);
            }

            if (Clean(form.QuickModel) is null)
            {
                notes.Add("Type the model's name so AI can be used.");
            }
        }
        else if (form.Provider == AiProviderKind.Anthropic)
        {
            if (key is not null)
            {
                keys.SaveAnthropicKey(key);
            }
            else if (!keys.HasAnthropicKey)
            {
                notes.Add("Paste a key so AI can be used.");
            }
        }

        var settings = Load() with
        {
            Provider = form.Provider,
            Preset = form.Provider == AiProviderKind.OpenAiCompatible ? form.Preset : null,
            BaseUrl = form.Provider == AiProviderKind.OpenAiCompatible ? baseUrl : null,
            QuickModel = Clean(form.QuickModel),
            WritingModel = Clean(form.WritingModel),
        };
        AiSettingsStore.Save(preferences, settings);
        Changed?.Invoke();
        if (!settings.Enabled)
        {
            notes.Add("Turn on Use AI above to start using it.");
        }

        return string.Join(" ", ["Saved.", .. notes]);
    }

    /// <summary>Forgets the key for <paramref name="provider"/>. AI with that provider stops until another is saved.</summary>
    public string RemoveKey(AiProviderKind provider)
    {
        if (provider == AiProviderKind.Anthropic)
        {
            keys.RemoveAnthropicKey();
        }
        else
        {
            keys.RemoveOpenAiKey();
        }

        return "The key was removed from this PC.";
    }

    /// <summary>This month's tokens through <paramref name="provider"/>, as a line, or null before any were counted.</summary>
    public string? UsageLine(AiProviderKind provider)
    {
        var usage = AiSettingsStore.GetUsage(preferences, provider, clock?.Invoke() ?? DateTime.Now);
        return usage.InputTokens == 0 && usage.OutputTokens == 0
            ? null
            : string.Create(CultureInfo.InvariantCulture, $"Sent {usage.InputTokens:N0} tokens, received {usage.OutputTokens:N0} tokens this month.");
    }

    /// <summary>
    /// Tests what's on the page, saved or not, with the key typed or the one saved: it lists the models, makes one
    /// tiny call, has a made-up message sorted the way Ask does, and for a model on this PC checks that a long message is
    /// read to its end.
    /// </summary>
    public async Task<AiTestResult> TestAsync(AiProviderForm form, string? typedKey, CancellationToken cancellationToken)
    {
        var settings = Load() with
        {
            Provider = form.Provider,
            BaseUrl = Clean(form.BaseUrl),
            QuickModel = Clean(form.QuickModel),
            WritingModel = Clean(form.WritingModel),
        };
        var key = string.IsNullOrWhiteSpace(typedKey) ? null : typedKey.Trim();
        try
        {
            return form.Provider switch
            {
                AiProviderKind.ClaudeCli => await TestClaudeAsync(settings, cancellationToken),
                AiProviderKind.Anthropic => await TestAnthropicAsync(settings, key ?? keys.AnthropicKey(), cancellationToken),
                _ => await TestOpenAiAsync(settings, key, cancellationToken),
            };
        }
        catch (Exception exception) when (exception is not OperationCanceledException || !cancellationToken.IsCancellationRequested)
        {
            return new AiTestResult(false, PlainProblem.Report(exception), []);
        }
    }

    private async Task<AiTestResult> TestClaudeAsync(AiSettings settings, CancellationToken cancellationToken)
    {
        try
        {
            await (claudeVersion ?? ClaudeVersionAsync)(cancellationToken);
        }
        catch (Exception exception) when (exception is System.ComponentModel.Win32Exception or FileNotFoundException or InvalidOperationException)
        {
            return new AiTestResult(false, ClaudeNotInstalled, []);
        }

        var runner = runners.Create(settings with { Provider = AiProviderKind.ClaudeCli })!;
        try
        {
            return await OkAsync(runner, []);
        }
        catch (InvalidOperationException exception) when (ClaudeProblem(exception.Message) is { } line)
        {
            return new AiTestResult(false, line, []);
        }
    }

    private async Task<AiTestResult> TestAnthropicAsync(AiSettings settings, string? key, CancellationToken cancellationToken)
    {
        if (key is null)
        {
            return new AiTestResult(false, "Paste a key first.", []);
        }

        var runner = runners.Anthropic(settings, key);
        var models = await runner.ListModelsAsync(cancellationToken);
        return await SortsAsync(runner, await OkAsync(runner, models, cancellationToken), cancellationToken);
    }

    private async Task<AiTestResult> TestOpenAiAsync(AiSettings settings, string? typedKey, CancellationToken cancellationToken)
    {
        if (settings.BaseUrl is null || !Uri.TryCreate(settings.BaseUrl, UriKind.Absolute, out var address))
        {
            return new AiTestResult(false, "Type the provider's address first.", []);
        }

        if (typedKey is not null && !AiKeys.MaySendKeyTo(address))
        {
            return new AiTestResult(false, "A key is only sent over https, or to a model on this PC. Check the address starts with https://.", []);
        }

        var key = typedKey ?? keys.OpenAiKeyFor(settings.BaseUrl);
        IReadOnlyList<string> models = [];
        var lister = new OpenAiCompatibleRunner(runners.Http, settings.BaseUrl, key, settings.QuickModel ?? "", null, preferences);
        try
        {
            models = await lister.ListModelsAsync(cancellationToken);
        }
        catch (AiProviderException listing) when (listing.Problem is AiProblem.ModelNotFound or AiProblem.Rejected)
        {
            // Some endpoints don't list models. A typed model name still works.
        }

        if (settings.QuickModel is null)
        {
            return new AiTestResult(models.Count > 0, models.Count > 0 ? "It answered. Type one of its models below, then test again." : "Type the model's name first.", models);
        }

        var runner = runners.OpenAi(settings, key)!;
        var result = await SortsAsync(runner, await OkAsync(runner, models, cancellationToken), cancellationToken);
        if (!result.Working || !AiTimeouts.IsLocal(settings.BaseUrl))
        {
            return result;
        }

        return await ReadsToTheEndAsync(runner, cancellationToken) ? result : new AiTestResult(false, ContextTooShort, models);
    }

    private async Task<AiTestResult> OkAsync(IAiRunner runner, IReadOnlyList<string> models, CancellationToken cancellationToken = default)
    {
        var watch = Stopwatch.StartNew();
        var request = new AiRequest(AiFeature.Ask, "You check that a connection works. Reply with ok set to true.", "Is this working?", OkSchema, AiSize.Quick);
        var ok = await AiJson.RunAsync(runner, request, json => json.GetProperty("ok").ValueKind == JsonValueKind.True, cancellationToken);
        var seconds = Math.Max(1, (int)Math.Round(watch.Elapsed.TotalSeconds));
        return ok
            ? new AiTestResult(true, seconds == 1 ? "Working. Took 1 second." : $"Working. Took {seconds} seconds.", models)
            : new AiTestResult(false, "It answered, but not as asked. Try another model.", models);
    }

    /// <summary>
    /// <paramref name="soFar"/>, once the model has also sorted a made-up message with Ask's own rules and format, none
    /// of what's saved in it. A model or key can manage the tiny call and still turn down or miss the shape of that one.
    /// </summary>
    private async Task<AiTestResult> SortsAsync(IAiRunner runner, AiTestResult soFar, CancellationToken cancellationToken)
    {
        if (!soFar.Working)
        {
            return soFar;
        }

        var now = clock?.Invoke() ?? DateTime.Now;
        var request = new AiRequest(AiFeature.Ask, AiSorter.SystemPrompt, AiSorter.BuildPrompt(SampleMessage, now, new AssistantContext(now, [], [])), AiSorter.Schema, AiSize.Quick);
        try
        {
            var sorted = await AiJson.RunAsync(runner, request, SortedItemParser.ParseResult, cancellationToken);
            return sorted.Items.Count > 0 ? soFar : soFar with { Working = false, Line = CannotSort };
        }
        catch (AiInvalidReplyException)
        {
            return soFar with { Working = false, Line = CannotSort };
        }
    }

    /// <summary>Sends a long message with a code word at its very end, which a model with a cut-short context never sees.</summary>
    private static async Task<bool> ReadsToTheEndAsync(IAiRunner runner, CancellationToken cancellationToken)
    {
        var word = CodeWords[Random.Shared.Next(CodeWords.Length)];
        var filler = string.Concat(Enumerable.Range(1, FillerSentences).Select(line => $"Line {line} is filler text for a length check and can be skipped. "));
        var request = new AiRequest(
            AiFeature.Ask,
            "You check how much of a long message you can read. Reply with the code word given at the very end.",
            $"{filler}\n\nThe code word is {word}.",
            EchoSchema,
            AiSize.Quick);
        var code = await AiJson.RunAsync(runner, request, json => json.GetProperty("code").GetString() ?? "", cancellationToken);
        return code.Contains(word, StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>What Claude Code's own words mean, said plainly, or null for anything else.</summary>
    public static string? ClaudeProblem(string message) =>
        message.Contains("/login", StringComparison.OrdinalIgnoreCase) || message.Contains("not logged in", StringComparison.OrdinalIgnoreCase)
        || message.Contains("Invalid API key", StringComparison.OrdinalIgnoreCase) || message.Contains("sign in", StringComparison.OrdinalIgnoreCase)
            ? ClaudeSignedOut
            : message.Contains("usage limit", StringComparison.OrdinalIgnoreCase) || message.Contains("limit reached", StringComparison.OrdinalIgnoreCase)
                ? ClaudeLimit
                : null;

    private static async Task<string> ClaudeVersionAsync(CancellationToken cancellationToken)
    {
        var startInfo = Platform.ClaudeCliPath.Command().StartInfo();
        startInfo.CreateNoWindow = true;
        startInfo.UseShellExecute = false;
        startInfo.RedirectStandardInput = true;
        startInfo.RedirectStandardOutput = true;
        startInfo.RedirectStandardError = true;
        startInfo.ArgumentList.Add("--version");
        return await ClaudeCliProcess.RunAsync(startInfo, "", TimeSpan.FromSeconds(20), cancellationToken);
    }

    private static string? Host(string? baseUrl) => Uri.TryCreate(baseUrl?.Trim(), UriKind.Absolute, out var uri) ? uri.Host : null;

    private static string? Clean(string? text) => string.IsNullOrWhiteSpace(text) ? null : text.Trim();
}
