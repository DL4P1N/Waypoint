using System.ComponentModel;

namespace Waypoint.Core.Ai;

/// <summary>Whose doing a failed AI call was, which says whether trying the same thing again can help.</summary>
public enum AiTroubleKind
{
    /// <summary>What was sent couldn't be dealt with: a refusal, a reply that couldn't be read, or a request turned down.</summary>
    Request,

    /// <summary>What was sent, or its answer, is too long for the model, so the same thing would fail the same way.</summary>
    TooMuch,

    /// <summary>No answer in time, which can be either.</summary>
    Slow,

    /// <summary>The provider couldn't be reached at all.</summary>
    Offline,

    /// <summary>The provider is busy, out of credit, signed out, or not set up. Anything sent now would fail.</summary>
    Provider,
}

public static class AiTrouble
{
    public static AiTroubleKind Of(Exception exception) => exception switch
    {
        AiProviderException provider => provider.Problem switch
        {
            AiProblem.Offline => AiTroubleKind.Offline,
            AiProblem.RateLimited or AiProblem.Busy or AiProblem.BadKey or AiProblem.NoCredit
                or AiProblem.ModelNotFound or AiProblem.Redirected or AiProblem.NotSetUp => AiTroubleKind.Provider,
            AiProblem.TooLong or AiProblem.CutOff => AiTroubleKind.TooMuch,
            _ => AiTroubleKind.Request,
        },
        TimeoutException => AiTroubleKind.Slow,
        HttpRequestException => AiTroubleKind.Offline,
        AiOffException or Win32Exception or FileNotFoundException => AiTroubleKind.Provider,
        InvalidOperationException => OfClaudeCode(exception.Message),
        _ => AiTroubleKind.Request,
    };

    /// <summary>
    /// Claude Code says what went wrong only in words. It reports an answer that never fitted the schema with none at
    /// all, so anything not known here is the request's.
    /// </summary>
    private static AiTroubleKind OfClaudeCode(string message) =>
        Says(message, "Connection error") || Says(message, "Unable to connect") || Says(message, "Request timed out") ? AiTroubleKind.Offline
        : AiSetup.ClaudeProblem(message) is not null
            || message.StartsWith("Claude Code could not be started", StringComparison.Ordinal)
            || message.StartsWith("Claude Code exited with code", StringComparison.Ordinal)
            || Says(message, "Credit balance is too low")
            || Says(message, "overloaded")
            || new[] { "401", "403", "429", "500", "502", "503", "504", "529" }.Any(status => Says(message, "API Error: " + status))
            ? AiTroubleKind.Provider
            : AiTroubleKind.Request;

    private static bool Says(string message, string words) => message.Contains(words, StringComparison.OrdinalIgnoreCase);
}
