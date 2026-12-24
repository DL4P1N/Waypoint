namespace Waypoint.Core.Ai;

/// <summary>What went wrong with a call to an API provider, so Settings > AI and the features can say it plainly.</summary>
public enum AiProblem
{
    /// <summary>The key was turned down, or there's no key where one is needed.</summary>
    BadKey,

    /// <summary>No credit left, or a spending limit reached.</summary>
    NoCredit,

    /// <summary>Too many requests for now, still so after waiting.</summary>
    RateLimited,

    /// <summary>The provider is overloaded or failing, still so after waiting.</summary>
    Busy,

    /// <summary>No connection: offline, a wrong address, or a local model that isn't running.</summary>
    Offline,

    /// <summary>The model isn't there, or isn't one this key can use.</summary>
    ModelNotFound,

    /// <summary>The AI declined to answer.</summary>
    Refused,

    /// <summary>The answer hit the length limit and was cut off.</summary>
    CutOff,

    /// <summary>What was sent is more than the model can read at once.</summary>
    TooLong,

    /// <summary>The model never replied in JSON Waypoint could read, on any structured-output rung.</summary>
    NoJson,

    /// <summary>The address sent Waypoint somewhere else, which isn't followed so a key can't go astray.</summary>
    Redirected,

    /// <summary>The request was turned down for another reason.</summary>
    Rejected,

    /// <summary>AI is on, but something it needs isn't there yet: a key, an address, or a model. Nothing was sent.</summary>
    NotSetUp,
}

/// <summary>
/// A provider call that failed in a way asking again won't fix, with a plain sentence for the person as its message.
/// The provider's own words, with any key taken out, are only in the inner exception, for the log.
/// </summary>
public sealed class AiProviderException(AiProblem problem, string message, string? detail = null)
    : Exception(message, detail is null ? null : new AiProviderDetail(detail)), IUsedTokens
{
    public AiUsage? Usage { get; init; }

    public AiProblem Problem { get; } = problem;
}

/// <summary>A failed call the provider still counted tokens for, such as an answer cut off at the limit.</summary>
public interface IUsedTokens
{
    AiUsage? Usage { get; }
}

/// <summary>The provider's status and error words, for errors.log only. Never holds a key.</summary>
public sealed class AiProviderDetail(string detail) : Exception(detail);
