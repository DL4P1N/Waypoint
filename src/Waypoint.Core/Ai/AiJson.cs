using System.Runtime.ExceptionServices;
using System.Text.Json;

namespace Waypoint.Core.Ai;

/// <summary>
/// The shared guard every AI call goes through. It checks the reply against the schema, reads it with the feature's
/// own parser, and on any problem asks once more with the problem said. If that fails too, the second problem is
/// thrown as it is, and the feature's usual failure handling applies: captures stay pending, notes show Try again,
/// nudges wait for the next sync.
/// </summary>
/// <remarks>
/// Only a reply that came back unusable is asked again. A runner that fails outright (no sign-in, a timeout, no
/// connection, a refusal) isn't, since asking again wouldn't help.
/// </remarks>
public static class AiJson
{
    /// <summary>Added to the input of the one retry. <c>{0}</c> is the short problem.</summary>
    public const string RetryLine = "Your last reply wasn't valid: {0}. Reply with only the JSON object.";

    private const int MaxProblemLength = 300;

    public static async Task<T> RunAsync<T>(IAiRunner runner, AiRequest request, Func<JsonElement, T> read, CancellationToken cancellationToken)
    {
        string problem;
        try
        {
            return await OnceAsync(runner, request, read, cancellationToken);
        }
        catch (AiInvalidReplyException invalid) when (!cancellationToken.IsCancellationRequested)
        {
            problem = invalid.Message;
        }
        catch (Unreadable unreadable) when (!cancellationToken.IsCancellationRequested)
        {
            problem = unreadable.InnerException!.Message;
        }

        try
        {
            return await OnceAsync(runner, request with { Input = WithRetryLine(request.Input, problem) }, read, cancellationToken);
        }
        catch (Unreadable unreadable)
        {
            ExceptionDispatchInfo.Capture(unreadable.InnerException!).Throw();
            throw;
        }
    }

    /// <summary>The input for the retry: the same input, then the problem with the last reply.</summary>
    public static string WithRetryLine(string input, string problem)
    {
        var shortProblem = problem.ReplaceLineEndings(" ").Trim().TrimEnd('.');
        if (shortProblem.Length > MaxProblemLength)
        {
            shortProblem = shortProblem[..MaxProblemLength];
        }

        return $"{input}\n\n{string.Format(System.Globalization.CultureInfo.InvariantCulture, RetryLine, shortProblem)}";
    }

    /// <summary>
    /// Null when <paramref name="json"/> fits <paramref name="schema"/>, otherwise a short problem to send back.
    /// For now this checks the answer is a JSON object; the in-house checker for the schema subset in
    /// docs/ai-plan.md 3.4 (T1) plugs in here.
    /// </summary>
    public static string? Check(JsonElement json, string schema) =>
        json.ValueKind == JsonValueKind.Object ? null : "the answer wasn't a JSON object";

    private static async Task<T> OnceAsync<T>(IAiRunner runner, AiRequest request, Func<JsonElement, T> read, CancellationToken cancellationToken)
    {
        var reply = await runner.RunAsync(request, cancellationToken);
        if (Check(reply.Json, request.Schema) is { } problem)
        {
            throw new AiInvalidReplyException(problem);
        }

        try
        {
            return read(reply.Json);
        }
        catch (Exception exception) when (exception is not OperationCanceledException and not OutOfMemoryException)
        {
            throw new Unreadable(exception);
        }
    }

    /// <summary>The feature's parser turned the reply down. Kept apart so its own error is what's thrown in the end.</summary>
    private sealed class Unreadable(Exception inner) : Exception(inner.Message, inner);
}
