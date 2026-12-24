using Waypoint.Core.Remote;

namespace Waypoint.Core.Ai;

/// <summary>
/// Answers whether a feature may use AI, and with which runner. Every AI touchpoint asks here first, and a null
/// answer means the feature uses its fallback. It reads the settings fresh on each question, so a change on the
/// Settings page applies to the next call without a restart. This is the only place that knows the settings.
/// </summary>
public sealed class AiGate(IPreferences preferences, IAiRunnerFactory runners, Func<DateTime>? clock = null)
{
    /// <summary>A gate that never opens, for places that have no settings to read.</summary>
    public static AiGate Closed { get; } = new(new NoPreferences(), new NoRunners());

    public AiSettings Settings => AiSettingsStore.Load(preferences);

    /// <summary>
    /// The runner for <paramref name="feature"/>, or null when AI is off, no provider is picked, the feature isn't
    /// ticked, or the provider can't be made (such as a key that isn't saved). Calls through it are counted for
    /// "This month".
    /// </summary>
    public IAiRunner? For(AiFeature feature)
    {
        var settings = Settings;
        return settings.Allows(feature) && runners.Create(settings) is { } runner ? new Counted(runner, preferences, clock) : null;
    }

    /// <summary>The same, or an exception saying why there isn't one: AI is off for it, or on with something still missing.</summary>
    public IAiRunner Require(AiFeature feature) => For(feature) ?? throw Missing(feature);

    private Exception Missing(AiFeature feature)
    {
        var settings = Settings;
        if (!settings.Allows(feature))
        {
            return new AiOffException(feature);
        }

        return new AiProviderException(AiProblem.NotSetUp, settings.Provider switch
        {
            AiProviderKind.OpenAiCompatible when string.IsNullOrWhiteSpace(settings.BaseUrl) => "AI is on but has no address to use. Add one in Settings > AI.",
            AiProviderKind.OpenAiCompatible when string.IsNullOrWhiteSpace(settings.QuickModel) => "AI is on but no model is picked. Pick one in Settings > AI.",
            _ => "AI is on but has no key. Add one in Settings > AI.",
        });
    }

    public bool IsOn(AiFeature feature) => For(feature) is not null;

    /// <summary>
    /// Whether AI is on and the feature ticked, whatever state the provider is in. Notes, practice questions and Break
    /// down go by this to pick their way without AI, so a missing key says what's wrong and can be tried again.
    /// </summary>
    public bool Allows(AiFeature feature) => Settings.Allows(feature);

    /// <summary>Whether balances, accounts, safe to spend and recent spending may go to AI. Off unless ticked.</summary>
    public bool SharesBudgetNumbers => Settings is { Enabled: true, ShareBudgetNumbers: true };

    /// <summary>
    /// A runner to hand to code that takes one up front, such as <see cref="Notes.NoteWriter"/>. Each call asks the
    /// gate for the request's feature, and throws as <see cref="Require"/> does when there's none, which that code
    /// treats as a failure. Code with a fallback asks <see cref="For"/> instead.
    /// </summary>
    public IAiRunner Runner => new Gated(this);

    private sealed class Gated(AiGate gate) : IAiRunner
    {
        public AiProviderKind Kind => gate.Settings.Provider ?? AiProviderKind.ClaudeCli;

        public Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken) =>
            gate.Require(request.Feature).RunAsync(request, cancellationToken);
    }

    /// <summary>Adds the tokens of each reply, and of each one that couldn't be used, to this month's count.</summary>
    private sealed class Counted(IAiRunner inner, IPreferences preferences, Func<DateTime>? clock) : IAiRunner
    {
        public AiProviderKind Kind => inner.Kind;

        public async Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken)
        {
            try
            {
                var reply = await inner.RunAsync(request, cancellationToken);
                Add(reply.Usage);
                return reply;
            }
            catch (Exception exception) when (exception is IUsedTokens { Usage: not null } used)
            {
                // Paid for all the same.
                Add(used.Usage);
                throw;
            }
        }

        private void Add(AiUsage? used)
        {
            if (used is { } usage)
            {
                try
                {
                    AiSettingsStore.AddUsage(preferences, inner.Kind, usage, clock?.Invoke() ?? DateTime.Now);
                }
                catch (Exception exception) when (exception is not OutOfMemoryException)
                {
                    // The count is only a guide. Losing one is better than losing the answer.
                }
            }
        }
    }

    private sealed class NoPreferences : IPreferences
    {
        public string? GetPreference(string key) => null;

        public void SetPreference(string key, string value)
        {
        }
    }

    private sealed class NoRunners : IAiRunnerFactory
    {
        public IAiRunner? Create(AiSettings settings) => null;
    }
}
