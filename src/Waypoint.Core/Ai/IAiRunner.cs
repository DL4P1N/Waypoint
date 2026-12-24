using System.Text.Json;

namespace Waypoint.Core.Ai;

/// <summary>
/// One structured call to whichever AI provider is chosen. Every AI feature goes through this, after asking
/// <see cref="AiGate"/> for it. Tests stand in a fake, so nothing real is ever called from them.
/// </summary>
/// <remarks>
/// Implementations: <see cref="ClaudeCliRunner"/> (the Claude plan through Claude Code). The Anthropic API key and
/// OpenAI-compatible runners plug in at <see cref="AiRunners.Create"/>.
/// </remarks>
public interface IAiRunner
{
    AiProviderKind Kind { get; }

    /// <summary>
    /// Sends one request and gives back the JSON answer. A reply that isn't a JSON object, or has no answer at all,
    /// throws <see cref="AiInvalidReplyException"/> so <see cref="AiJson"/> can ask once more. Anything else that goes
    /// wrong (no sign-in, a timeout, no connection) throws as it is and isn't asked again.
    /// </summary>
    Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken);
}

/// <param name="Feature">Which touchpoint, for the gate, timeouts and the usage counter.</param>
/// <param name="SystemPrompt">Fixed per feature, so it can be cached.</param>
/// <param name="Input">Everything that changes per call, with user data inside tags.</param>
/// <param name="Schema">The JSON Schema the answer must match, in the subset in docs/design/ai-plan.md 3.4.</param>
/// <param name="Size">Quick (sorting, nudges, smaller) or Writing (notes, rewrite, study).</param>
public sealed record AiRequest(
    AiFeature Feature,
    string SystemPrompt,
    string Input,
    string Schema,
    AiSize Size);

/// <param name="Json">The answer, already unwrapped from the provider's envelope. Cloned, so it outlives the reply.</param>
/// <param name="Model">The model that answered, or the one asked for when the provider doesn't say.</param>
/// <param name="Usage">Tokens sent and received, when the provider reports them.</param>
public sealed record AiReply(JsonElement Json, string Model, AiUsage? Usage);

/// <summary>Tokens for one call. Input counts cached and uncached tokens together.</summary>
public sealed record AiUsage(long InputTokens, long OutputTokens)
{
    /// <summary>Both together, for an answer that took more than one call. Null only when neither said.</summary>
    public static AiUsage? Sum(AiUsage? one, AiUsage? other) =>
        one is null ? other : other is null ? one : new(one.InputTokens + other.InputTokens, one.OutputTokens + other.OutputTokens);
}

/// <summary>Only one provider is active at a time. Stored in preferences as the text in <see cref="AiSettingsStore"/>.</summary>
public enum AiProviderKind
{
    /// <summary>The Claude plan, through the Claude Code CLI. Stored as "claude-cli".</summary>
    ClaudeCli,

    /// <summary>An Anthropic API key. Stored as "anthropic".</summary>
    Anthropic,

    /// <summary>Any OpenAI-compatible endpoint: OpenAI, Gemini, OpenRouter, Ollama, LM Studio or a custom URL. Stored as "openai".</summary>
    OpenAiCompatible,
}

public enum AiSize
{
    /// <summary>Sorting, nudges, Make it smaller, routines.</summary>
    Quick,

    /// <summary>Notes, Rewrite, practice questions.</summary>
    Writing,
}

/// <summary>
/// The features AI can be used for, one per tick under Settings > AI. A feature that isn't ticked behaves exactly as
/// if AI were off.
/// </summary>
public enum AiFeature
{
    /// <summary>Ask and Discord: sorting what's typed, changes by text, answers, and files dropped on Ask. Ticked by default.</summary>
    Ask,

    /// <summary>Money by text: expenses and budget changes. Ticked by default. The sorter call itself is gated by <see cref="Ask"/>.</summary>
    Money,

    /// <summary>Break down, Make it smaller and Start with me. Ticked by default.</summary>
    Sessions,

    /// <summary>Notes from files and recordings, Write notes, Rewrite and Try again. Ticked by default.</summary>
    Notes,

    /// <summary>Practice questions. Ticked by default.</summary>
    Study,

    /// <summary>Assignment nudges after a calendar sync. Not ticked by default, since it runs on its own.</summary>
    Nudges,

    /// <summary>The optional AI lines under the morning briefing. Not ticked by default.</summary>
    MorningPlan,

    /// <summary>The optional AI lines under the weekly reset. Not ticked by default.</summary>
    WeeklyReview,
}

/// <summary>The reply couldn't be used: not JSON, not an object, no answer, or not the shape asked for.</summary>
public sealed class AiInvalidReplyException(string message, Exception? inner = null) : Exception(message, inner), IUsedTokens
{
    public AiUsage? Usage { get; init; }
}

/// <summary>Thrown by <see cref="AiGate.Runner"/> when AI is off, or the feature isn't ticked, so the feature can fall back.</summary>
public sealed class AiOffException(AiFeature feature)
    : InvalidOperationException("AI is off for this. It can be turned on in Settings > AI.")
{
    public AiFeature Feature { get; } = feature;
}
