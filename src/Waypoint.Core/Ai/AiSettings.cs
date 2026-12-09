using System.Globalization;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Ai;

/// <summary>
/// The AI choices saved on this device. None of it is secret: keys live in <see cref="AiKeys"/>, never here.
/// <see cref="AiGate"/> is the only place that decides from these whether a feature may use AI.
/// </summary>
public sealed record AiSettings
{
    /// <summary>The ticks a feature starts with once AI is on: the ones that only run when you click or type.</summary>
    public static readonly IReadOnlySet<AiFeature> DefaultFeatures = new HashSet<AiFeature>
    {
        AiFeature.Ask,
        AiFeature.Money,
        AiFeature.Sessions,
        AiFeature.Notes,
        AiFeature.Study,
    };

    /// <summary>A new install: AI off, nothing chosen.</summary>
    public static readonly AiSettings Off = new();

    /// <summary>The master switch, "Use AI". Off unless it was turned on.</summary>
    public bool Enabled { get; init; }

    /// <summary>Null until one is picked. With none, AI stays off even when <see cref="Enabled"/> is on.</summary>
    public AiProviderKind? Provider { get; init; }

    /// <summary>The OpenAI-compatible preset picked, such as "openai", "gemini", "openrouter", "ollama", "lmstudio" or "custom".</summary>
    public string? Preset { get; init; }

    /// <summary>The OpenAI-compatible base URL. Unused by the other providers.</summary>
    public string? BaseUrl { get; init; }

    /// <summary>The model for Quick calls. Null means the provider's default.</summary>
    public string? QuickModel { get; init; }

    /// <summary>The model for Writing calls. Null means the same as <see cref="QuickModel"/>.</summary>
    public string? WritingModel { get; init; }

    /// <summary>The ticked features under "Use AI for".</summary>
    public IReadOnlySet<AiFeature> Features { get; init; } = DefaultFeatures;

    /// <summary>"Share budget numbers with AI": balances, accounts, safe to spend and recent spending. Off by default.</summary>
    public bool ShareBudgetNumbers { get; init; }

    /// <summary>"Let AI apps use Waypoint" (MCP). Separate from in-app AI, which can be off while this is on.</summary>
    public bool McpEnabled { get; init; }

    /// <summary>"Let them make changes" (MCP write tools).</summary>
    public bool McpWrites { get; init; }

    /// <summary>
    /// "Share budget numbers" with AI apps (MCP): the budget summary's safe to spend, spending, bills and account
    /// balances. Off by default, and the summary isn't given at all while it's off.
    /// </summary>
    public bool McpBalances { get; init; }

    /// <summary>Whether <paramref name="feature"/> may use AI: AI on, a provider picked, and the feature ticked.</summary>
    public bool Allows(AiFeature feature) => Enabled && Provider is not null && Features.Contains(feature);

    /// <summary>The Writing model, which starts as the same as Quick.</summary>
    public string? WritingModelOrQuick => string.IsNullOrWhiteSpace(WritingModel) ? QuickModel : WritingModel;
}

/// <summary>
/// Reads and writes <see cref="AiSettings"/> in the <c>preferences</c> table, under keys that start with <c>ai.</c>.
/// These are per device: sync must leave every <c>ai.</c> key out.
/// </summary>
public static class AiSettingsStore
{
    public const string Prefix = "ai.";
    public const string EnabledKey = "ai.enabled";
    public const string ProviderKey = "ai.provider";
    public const string PresetKey = "ai.preset";
    public const string BaseUrlKey = "ai.base_url";
    public const string QuickModelKey = "ai.model_quick";
    public const string WritingModelKey = "ai.model_writing";
    public const string ShareBudgetKey = "ai.share_budget";
    public const string McpEnabledKey = "ai.mcp.enabled";
    public const string McpWritesKey = "ai.mcp.writes";
    public const string McpBalancesKey = "ai.mcp.balances";

    /// <summary>Set once the one-time switch-on for an existing install has been looked at, whatever it found.</summary>
    public const string SwitchOnCheckedKey = "ai.switch_on_checked";

    private const string RungPrefix = "ai.rung.";
    private const string UsagePrefix = "ai.usage.";

    private static readonly Lock UsageGate = new();

    /// <summary>The tick for each feature, as <c>ai.use.&lt;name&gt;</c>.</summary>
    public static string FeatureKey(AiFeature feature) => "ai.use." + FeatureName(feature);

    public static string FeatureName(AiFeature feature) => feature switch
    {
        AiFeature.Ask => "ask",
        AiFeature.Money => "money",
        AiFeature.Sessions => "sessions",
        AiFeature.Notes => "notes",
        AiFeature.Study => "study",
        AiFeature.Nudges => "nudges",
        AiFeature.MorningPlan => "morning_plan",
        AiFeature.WeeklyReview => "weekly_review",
        _ => throw new ArgumentOutOfRangeException(nameof(feature), feature, null),
    };

    /// <summary>The text stored for a provider, which is also the server's <c>WAYPOINT_AI</c> value.</summary>
    public static string ProviderName(AiProviderKind provider) => provider switch
    {
        AiProviderKind.ClaudeCli => "claude-cli",
        AiProviderKind.Anthropic => "anthropic",
        AiProviderKind.OpenAiCompatible => "openai",
        _ => throw new ArgumentOutOfRangeException(nameof(provider), provider, null),
    };

    public static AiProviderKind? ParseProvider(string? name) => name?.Trim().ToLowerInvariant() switch
    {
        "claude-cli" => AiProviderKind.ClaudeCli,
        "anthropic" => AiProviderKind.Anthropic,
        "openai" => AiProviderKind.OpenAiCompatible,
        _ => null,
    };

    public static AiSettings Load(IPreferences preferences)
    {
        var features = new HashSet<AiFeature>();
        foreach (var feature in Enum.GetValues<AiFeature>())
        {
            if (ReadBool(preferences, FeatureKey(feature)) ?? AiSettings.DefaultFeatures.Contains(feature))
            {
                features.Add(feature);
            }
        }

        return new AiSettings
        {
            Enabled = ReadBool(preferences, EnabledKey) ?? false,
            Provider = ParseProvider(preferences.GetPreference(ProviderKey)),
            Preset = ReadText(preferences, PresetKey),
            BaseUrl = ReadText(preferences, BaseUrlKey),
            QuickModel = ReadText(preferences, QuickModelKey),
            WritingModel = ReadText(preferences, WritingModelKey),
            Features = features,
            ShareBudgetNumbers = ReadBool(preferences, ShareBudgetKey) ?? false,
            McpEnabled = ReadBool(preferences, McpEnabledKey) ?? false,
            McpWrites = ReadBool(preferences, McpWritesKey) ?? false,
            McpBalances = ReadBool(preferences, McpBalancesKey) ?? false,
        };
    }

    /// <summary>Writes every setting, ticks included, in one write where the store allows it. Keys are never written here.</summary>
    public static void Save(IPreferences preferences, AiSettings settings)
    {
        var values = new List<(string Key, string Value)>
        {
            (EnabledKey, Bool(settings.Enabled)),
            (ProviderKey, settings.Provider is { } provider ? ProviderName(provider) : ""),
            (PresetKey, settings.Preset ?? ""),
            (BaseUrlKey, settings.BaseUrl ?? ""),
            (QuickModelKey, settings.QuickModel ?? ""),
            (WritingModelKey, settings.WritingModel ?? ""),
            (ShareBudgetKey, Bool(settings.ShareBudgetNumbers)),
            (McpEnabledKey, Bool(settings.McpEnabled)),
            (McpWritesKey, Bool(settings.McpWrites)),
            (McpBalancesKey, Bool(settings.McpBalances)),
        };
        values.AddRange(Enum.GetValues<AiFeature>().Select(feature => (FeatureKey(feature), Bool(settings.Features.Contains(feature)))));
        Write(preferences, values);
    }

    /// <summary>
    /// The structured-output rung that worked for this base URL and model (1 json_schema, 2 json_object, 3 plain text),
    /// as found by Test it. Null until it has been tested.
    /// </summary>
    public static int? GetRung(IPreferences preferences, string baseUrl, string model) =>
        int.TryParse(preferences.GetPreference(RungKey(baseUrl, model)), NumberStyles.None, CultureInfo.InvariantCulture, out var rung) && rung is >= 1 and <= 3 ? rung : null;

    public static void SetRung(IPreferences preferences, string baseUrl, string model, int rung) =>
        preferences.SetPreference(RungKey(baseUrl, model), rung.ToString(CultureInfo.InvariantCulture));

    private static string RungKey(string baseUrl, string model) => $"{RungPrefix}{baseUrl.Trim().TrimEnd('/').ToLowerInvariant()}|{model.Trim()}";

    /// <summary>Adds one call's tokens to this month's count for the provider.</summary>
    public static void AddUsage(IPreferences preferences, AiProviderKind provider, AiUsage usage, DateTime now)
    {
        lock (UsageGate)
        {
            var total = GetUsage(preferences, provider, now);
            var sum = new AiUsage(total.InputTokens + usage.InputTokens, total.OutputTokens + usage.OutputTokens);
            preferences.SetPreference(UsageKey(provider, now), string.Create(CultureInfo.InvariantCulture, $"{sum.InputTokens} {sum.OutputTokens}"));
        }
    }

    /// <summary>Tokens sent and received this month through the provider, for "This month" on the Settings page.</summary>
    public static AiUsage GetUsage(IPreferences preferences, AiProviderKind provider, DateTime now)
    {
        var parts = (preferences.GetPreference(UsageKey(provider, now)) ?? "").Split(' ');
        return parts.Length == 2
            && long.TryParse(parts[0], NumberStyles.None, CultureInfo.InvariantCulture, out var sent)
            && long.TryParse(parts[1], NumberStyles.None, CultureInfo.InvariantCulture, out var received)
            ? new AiUsage(sent, received)
            : new AiUsage(0, 0);
    }

    private static string UsageKey(AiProviderKind provider, DateTime now) =>
        $"{UsagePrefix}{now.ToString("yyyy-MM", CultureInfo.InvariantCulture)}.{ProviderName(provider)}";

    internal static void Write(IPreferences preferences, IReadOnlyList<(string Key, string Value)> values)
    {
        if (preferences is WaypointDatabase database)
        {
            database.SetPreferences([.. values]);
            return;
        }

        foreach (var (key, value) in values)
        {
            preferences.SetPreference(key, value);
        }
    }

    private static string Bool(bool value) => value ? "true" : "false";

    private static bool? ReadBool(IPreferences preferences, string key) => preferences.GetPreference(key)?.Trim().ToLowerInvariant() switch
    {
        "true" or "1" => true,
        "false" or "0" => false,
        _ => null,
    };

    private static string? ReadText(IPreferences preferences, string key) =>
        preferences.GetPreference(key) is { Length: > 0 } text && !string.IsNullOrWhiteSpace(text) ? text.Trim() : null;
}
