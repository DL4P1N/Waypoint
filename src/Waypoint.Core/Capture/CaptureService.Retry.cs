using System.Net.NetworkInformation;
using System.Text.Json;
using Waypoint.Core.Ai;

namespace Waypoint.Core.Capture;

/// <summary>
/// Trying captures again on their own after a round failed. The waits grow and are kept with the counts in preferences,
/// so a restart neither starts over nor forgets how often a capture failed.
/// </summary>
public sealed partial class CaptureService
{
    /// <summary>This PC's own, and never synced.</summary>
    internal const string RetryPreference = "capture.retry";

    /// <summary>
    /// How many times a capture can get no answer in time. More than <see cref="MaxFailures"/>, since that's mostly a
    /// slow connection or provider, but still an end to it, since each try can be paid for.
    /// </summary>
    public const int MaxTimeouts = 12;

    /// <summary>The wait after each failed round in a row. The last one repeats.</summary>
    private static readonly TimeSpan[] RetryWaits =
    [
        TimeSpan.FromMinutes(1), TimeSpan.FromMinutes(2), TimeSpan.FromMinutes(5), TimeSpan.FromMinutes(10),
        TimeSpan.FromMinutes(20), TimeSpan.FromMinutes(40), TimeSpan.FromMinutes(60),
    ];

    /// <summary>The longest wait while the provider can't be reached, since such a try sends nothing and costs nothing.</summary>
    private static readonly TimeSpan OfflineWait = TimeSpan.FromMinutes(5);

    private sealed record RetryState(int Step, DateTime? At, Dictionary<long, int> Failures, Dictionary<long, int> Timeouts);

    private readonly RetryState _kept = ReadRetry(database.GetPreference(RetryPreference));

    /// <summary>How many times each capture has failed, and how many times it got no answer in time, until it's sorted or let go.</summary>
    private Dictionary<long, int> _failures => _kept.Failures;

    private Dictionary<long, int> _timeouts => _kept.Timeouts;

    private readonly Lock _retryGate = new();
    private int? _step;
    private DateTime? _retryAt;

    /// <summary>Whether there's a network at all, so running out of time without one isn't held against a capture.</summary>
    internal Func<bool> IsOnline { get; init; } = NetworkInterface.GetIsNetworkAvailable;

    /// <summary>When the next try is, or null when none is planned. Local time.</summary>
    internal DateTime? RetryAt
    {
        get
        {
            lock (_retryGate)
            {
                return _retryAt;
            }
        }
    }

    /// <summary>
    /// Whether captures that couldn't be sorted are due another try. Never before this run's first round, which the
    /// host starts once everything the answers need is up. A time further off than any wait means the clock was moved
    /// back, so it counts as due.
    /// </summary>
    public bool RetryDue => RetryAt is { } at && (at <= Now || at - Now > RetryWaits[^1]);

    /// <summary>
    /// Tries what couldn't be sorted again if it's time to. The host calls this every so often, and it does nothing in
    /// between, or while another round is running.
    /// </summary>
    public Task RetryIfDueAsync(CancellationToken cancellationToken = default) =>
        RetryDue && _processing.CurrentCount > 0 ? RunRoundAsync(timed: true, cancellationToken) : Task.CompletedTask;

    private void Forget(long captureId)
    {
        _failures.Remove(captureId);
        _timeouts.Remove(captureId);
    }

    /// <summary>
    /// Plans the next try when a round failed with captures still waiting. Only a timed try that failed makes the wait
    /// longer, so typing during an outage doesn't put it off further.
    /// </summary>
    private void PlanRetry(SortRound? round, bool timed)
    {
        try
        {
            var pending = database.GetPendingCaptures().Select(capture => capture.Id).ToHashSet();
            foreach (var gone in _failures.Keys.Concat(_timeouts.Keys).Where(id => !pending.Contains(id)).ToList())
            {
                Forget(gone);
            }

            var before = _step ?? _kept.Step;
            var waiting = _error is not null && pending.Count > 0;
            var step = !waiting || round is { Answered: true } ? 0 : Math.Min(timed ? before + 1 : before, RetryWaits.Length - 1);
            var wait = round is { Offline: true } && RetryWaits[step] > OfflineWait ? OfflineWait : RetryWaits[step];
            SetRetry(step, waiting ? Now + wait : null);

            var state = JsonSerializer.Serialize(new RetryState(step, RetryAt, _failures, _timeouts));
            var saved = database.GetPreference(RetryPreference);
            if (state != saved && (waiting || saved is not null))
            {
                database.SetPreference(RetryPreference, state);
            }
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            // The database is what's failing. Tried again after the longest wait, and the counts are still held here.
            NoteError(exception);
            SetRetry(RetryWaits.Length - 1, Now + RetryWaits[^1]);
        }
    }

    private void SetRetry(int step, DateTime? at)
    {
        lock (_retryGate)
        {
            _step = step;
            _retryAt = at;
        }
    }

    private static RetryState ReadRetry(string? saved)
    {
        try
        {
            if (saved is not null && JsonSerializer.Deserialize<RetryState>(saved) is { Failures: { } failures, Timeouts: { } timeouts } state)
            {
                return state with { Step = Math.Clamp(state.Step, 0, RetryWaits.Length - 1), Failures = failures, Timeouts = timeouts };
            }
        }
        catch (JsonException)
        {
        }

        return new RetryState(0, null, [], []);
    }

    /// <summary>
    /// What a capture that kept failing says when read the plain way, or null when that finds nothing more than words. A
    /// question, a reply, or a change to something already listed stays a note, since adding it as a task would be wrong.
    /// </summary>
    private SortedItem? ReadForParking(PendingCapture capture)
    {
        var open = database.GetOpenItems();
        if (IsBareReply(capture.Text, open) || LocalCaptureExtras.AsksToChange(capture.Text, open))
        {
            return null;
        }

        var writtenAt = capture.CreatedAt.ToLocalTime().DateTime;
        return LocalCaptureExtras.Read(capture.Text, writtenAt) is { Kind: LocalReadingKind.Item, Hint: var hint, Item: { } read }
            && (hint is null ? LocalCaptureExtras.AsOne(read, capture.Text, writtenAt).Item : read) is var item
            && (item.DueDate is not null || item.Recurs is not null || item.Kind is not (ItemKind.Task or ItemKind.Note))
            ? Ready(item, capture, writtenAt)
            : null;
    }

    /// <summary>Said when a reminder was read the plain way because AI couldn't be used, after the reason if there's a plain one.</summary>
    public const string SetWithoutAi = "I couldn't use AI just now, so I set this without it. Check that it's right.";

    /// <summary>
    /// Sets a clear reminder now, read the plain way, when AI can't be used, since its time may come before AI does. The
    /// capture is finished there and never sorted later: AI could word or time it differently, and there'd be no telling
    /// its reminder from this one, or from one the person has since changed, done or deleted. Anything else keeps waiting.
    /// </summary>
    private bool TryReadReminder(PendingCapture capture, Exception trouble, SortRound round)
    {
        if (ReadForParking(capture) is not { } item || !LocalCaptureExtras.IsClearReminder(capture.Text, item))
        {
            return false;
        }

        // The status line has nothing left to say then, so a key that's wrong or no credit is said here.
        var reason = trouble is AiProviderException or InvalidOperationException ? PlainProblem.Describe(trouble) + " " : "";
        FinishPlain(capture, round, [item], [], reason + SetWithoutAi);
        return true;
    }
}
