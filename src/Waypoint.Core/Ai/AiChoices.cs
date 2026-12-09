namespace Waypoint.Core.Ai;

/// <summary>One OpenAI-compatible preset: its name on the page, the address it fills in, and whether it needs a key.</summary>
/// <param name="Steps">The setup steps shown under the preset, in order.</param>
public sealed record AiPreset(string Key, string Name, string BaseUrl, bool NeedsKey, IReadOnlyList<string> Steps)
{
    public bool OnThisPc => AiTimeouts.IsLocal(BaseUrl);
}

/// <summary>One tick under "Use AI for", with what it sends, in the words docs/ai-plan.md 9.1 gives.</summary>
public sealed record AiFeatureChoice(AiFeature Feature, string Name, string Sends);

/// <summary>
/// What Settings > AI offers and says: the providers, the presets, the feature ticks and what each sends. Kept here,
/// apart from the page, so the words can be checked in tests and used again by the server's page.
/// </summary>
public static class AiChoices
{
    public const string Intro =
        "Waypoint works fully without AI. Turning it on lets it sort what you type in your own words, write notes from files and recordings, and write practice questions.";

    public const string ClaudePlanName = "Your Claude plan (Claude Code)";
    public const string AnthropicName = "Anthropic API key";
    public const string OtherName = "Another provider or a model on this PC";

    public const string ClaudeInstallPage = "https://code.claude.com";
    public const string AnthropicKeysPage = "https://platform.claude.com/settings/keys";
    public const string AnthropicPricingPage = "https://www.anthropic.com/pricing";

    /// <summary>What the Claude plan costs and how its data is handled, shown with that option.</summary>
    public const string ClaudePlanTerms =
        "Uses your Claude plan through Claude Code. It counts toward your plan's usage limits, and there's no extra bill. Your data is handled under your Claude plan's terms.";

    /// <summary>The Claude plan option is for the person whose plan it is.</summary>
    public const string ClaudePlanPersonal =
        "For your own use with your own Claude plan. Check Anthropic's terms before using it in an app for other people.";

    public const string AnthropicTerms = "You pay Anthropic per use. Typical use is a few cents a month.";

    public const string AnthropicBetterWriting = "Better notes, and costs more.";

    public const string CloudTerms = "You pay that provider per use, at their prices. Their terms decide how your data is handled.";

    public const string LocalTerms =
        "Runs on this PC. Nothing leaves it and it's free, but it needs a capable PC and may sort less well than cloud models.";

    public static readonly IReadOnlyList<string> ClaudePlanSteps =
    [
        "1. Install Claude Code.",
        "2. Sign in. A terminal opens with claude in it. Follow its sign-in there.",
        "3. Press Test it.",
    ];

    public static readonly IReadOnlyList<string> AnthropicSteps =
    [
        "1. Create a key in the Claude Console, at platform.claude.com, under API keys.",
        "2. Add a small amount of credit there.",
        "3. Paste the key below and press Save.",
        "4. Press Test it.",
    ];

    public static readonly IReadOnlyList<AiPreset> Presets =
    [
        new("openai", "OpenAI", "https://api.openai.com/v1", true, CloudSteps("platform.openai.com")),
        new("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/", true, CloudSteps("aistudio.google.com")),
        new("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", true, CloudSteps("openrouter.ai")),
        new("ollama", "Ollama (on this PC)", "http://localhost:11434/v1", false,
        [
            "1. Install Ollama.",
            "2. Run ollama pull with the model's name, such as ollama pull qwen3.",
            "3. Raise its context length to at least 16,000 tokens (OLLAMA_CONTEXT_LENGTH). Sorting alone sends about 5,000.",
            "4. Type the model's name below and press Test it.",
        ]),
        new("lmstudio", "LM Studio (on this PC)", "http://localhost:1234/v1", false,
        [
            "1. Load a model in LM Studio.",
            "2. Start its local server with a context length of 16,000 or more.",
            "3. Type the model's name below and press Test it.",
        ]),
        new("custom", "Custom", "", false,
        [
            "1. Type the address of any OpenAI-compatible endpoint, ending in /v1 or similar.",
            "2. Paste a key if it needs one, and type the model's name.",
            "3. Press Test it.",
        ]),
    ];

    /// <summary>The ticks, in the order the page lists them. Budget sharing is its own tick, apart from these.</summary>
    public static readonly IReadOnlyList<AiFeatureChoice> Features =
    [
        new(AiFeature.Ask, "Ask and Discord: sorting, changes and answers",
            "Sends what you type, the time, your open and recently finished items, list names, saved notes, and your class, work and bedtime times."),
        new(AiFeature.Money, "Money by text: expenses and budget changes",
            "Sends what you type and your budget category names."),
        new(AiFeature.Sessions, "Break down, Make it smaller, and Start with me",
            "Sends the item and what you're working on."),
        new(AiFeature.Notes, "Notes from files and recordings, and Rewrite",
            "Sends the text taken from your files or recordings. Files and audio never leave this PC. Only their text does."),
        new(AiFeature.Study, "Practice questions",
            "Sends the notes and their sources in that class folder."),
        new(AiFeature.Nudges, "Assignment nudges",
            "Sends your upcoming assignments' titles, courses and due dates, and your class times. Runs on its own after a calendar sync."),
        new(AiFeature.MorningPlan, "Morning plan",
            "Sends today's items and times."),
        new(AiFeature.WeeklyReview, "Weekly review",
            "Sends this week's items and times."),
    ];

    public const string ShareBudgetName = "Share budget numbers with AI (balances, accounts, safe to spend)";

    public const string ShareBudgetSends = "Also sends safe to spend, balances, account names and recent spending.";

    public static AiPreset? Preset(string? key) => Presets.FirstOrDefault(preset => preset.Key == key);

    /// <summary>The preset an address belongs to, or Custom.</summary>
    public static AiPreset PresetFor(string? baseUrl) =>
        Presets.FirstOrDefault(preset => preset.BaseUrl.Length > 0 && string.Equals(preset.BaseUrl.TrimEnd('/'), baseUrl?.Trim().TrimEnd('/'), StringComparison.OrdinalIgnoreCase))
        ?? Presets[^1];

    public static string ProviderName(AiProviderKind provider) => provider switch
    {
        AiProviderKind.ClaudeCli => ClaudePlanName,
        AiProviderKind.Anthropic => AnthropicName,
        _ => OtherName,
    };

    private static IReadOnlyList<string> CloudSteps(string site) =>
    [
        $"1. Get a key at {site}.",
        "2. Paste it below, type the model's name, and press Save.",
        "3. Press Test it.",
    ];
}
