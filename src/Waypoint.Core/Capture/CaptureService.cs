using Microsoft.Data.Sqlite;
using Waypoint.Core.Ai;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;
using Waypoint.Core.Files;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Capture;

/// <summary>
/// Saves captures first and sorts them afterwards, so nothing is lost if sorting
/// is unavailable. Unsorted captures stay pending and are retried later.
/// </summary>
public sealed partial class CaptureService(
    WaypointDatabase database,
    ICaptureSorter? sorter,
    ClassSchedule? schedule = null,
    BedtimeSchedule? bedtime = null,
    Func<DateTime>? clock = null)
{
    private static readonly TimeSpan UndoWindow = TimeSpan.FromHours(24);
    private const int MaxFileItems = 30;

    private static readonly TimeSpan RescueTimeout = TimeSpan.FromSeconds(25);
    private static readonly string[] NextStepWords = ["what do i do", "what should i", "what now", "what's next", "whats next", "work on"];

    private readonly SemaphoreSlim _processing = new(1, 1);
    private readonly CancellationTokenSource _stop = new();
    private readonly Lock _stopGate = new();
    private Task<bool>? _stopped;

    /// <summary>The time as the service sees it. Tests pass a fixed clock so they don't depend on the hour.</summary>
    private DateTime Now => clock?.Invoke() ?? DateTime.Now;

    /// <summary>Raised after stored data changes, possibly on a background thread.</summary>
    public event Action? Changed;

    /// <summary>Raised with what came of a capture, possibly on a background thread.</summary>
    public event Action<CaptureOutcome>? Sorted;

    /// <summary>What went wrong last, for the log. Null once a round goes through. A retry under way still shows the one before it.</summary>
    public string? LastError => _error ?? (_retrying ? _errorBefore : null);

    /// <summary>The same as a plain sentence, for the person.</summary>
    public string? LastProblem => _error is not null ? _problem : _retrying ? _problemBefore : null;

    private string? _error;
    private string? _problem;
    private string? _errorBefore;
    private string? _problemBefore;
    private volatile bool _retrying;

    /// <summary>Raised with the error when sorting fails, possibly on a background thread. The captures stay pending.</summary>
    public event Action<string>? Failed;

    /// <summary>Reads new bank and card emails now and says what came in. Null when email isn't connected.</summary>
    public Func<CancellationToken, Task<string>>? CheckEmail { get; set; }

    /// <summary><paramref name="createdAt"/> is when it was written, if that wasn't just now. Returns the capture's ID, or null if it was empty.</summary>
    public long? Capture(string text, DateTimeOffset? createdAt = null, CaptureOrigin origin = CaptureOrigin.App)
    {
        var trimmed = text.Trim();
        if (trimmed.Length == 0)
        {
            return null;
        }

        var id = database.AddCapture(trimmed, createdAt, origin);
        Changed?.Invoke();
        return id;
    }

    /// <summary>
    /// The same, saved under an ID of its own, such as the Discord message it came from, so the same message handed
    /// over again saves nothing more. Null when it's empty or was already saved.
    /// </summary>
    public long? CaptureOnce(string clientId, string text, DateTimeOffset? createdAt, CaptureOrigin origin)
    {
        var trimmed = text.Trim();
        if (trimmed.Length == 0 || database.AddCaptureOnce(clientId, trimmed, createdAt, origin) is not { } id)
        {
            return null;
        }

        Changed?.Invoke();
        return id;
    }

    /// <summary>
    /// A dropped file waits in line like anything typed, so it's kept if sorting is unavailable. A file sent from
    /// Discord is treated the same, and its reply goes back there. With <paramref name="clientId"/>, it's saved once
    /// however often it's handed over, and the times after give null.
    /// </summary>
    public long? CaptureFile(FileText file, CaptureOrigin origin = CaptureOrigin.App, string? clientId = null)
    {
        if (file.Text is not { } text)
        {
            return null;
        }

        var id = clientId is null ? database.AddCapture(text, origin: origin, fileName: file.Name) : database.AddCaptureOnce(clientId, text, null, origin, file.Name);
        if (id is not null)
        {
            Changed?.Invoke();
        }

        return id;
    }

    /// <summary>Sorts what's waiting now, as when something was typed or Try again was pressed.</summary>
    public Task ProcessPendingAsync(CancellationToken cancellationToken = default) => RunRoundAsync(timed: false, cancellationToken);

    private async Task RunRoundAsync(bool timed, CancellationToken cancellationToken)
    {
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, _stop.Token);
        try
        {
            await _processing.WaitAsync(linked.Token);
        }
        catch (OperationCanceledException) when (_stop.IsCancellationRequested)
        {
            return;
        }

        cancellationToken = linked.Token;
        try
        {
            // Looked at again here, since a round that was running may have just dealt with it or put it off.
            if (_stop.IsCancellationRequested || (timed && !RetryDue))
            {
                return;
            }

            (_errorBefore, _problemBefore) = (_error, _problem);
            _retrying = timed;
            (_error, _problem) = (null, null);
            var pending = database.GetPendingCaptures();
            var round = new SortRound { Crowded = CrowdedBy(pending) };
            foreach (var capture in InTurn(pending))
            {
                // One that kept failing is let go, so it can't hold up the ones after it round after round.
                if (_failures.GetValueOrDefault(capture.Id) >= MaxFailures || _timeouts.GetValueOrDefault(capture.Id) >= MaxTimeouts)
                {
                    TryPark(capture);
                    continue;
                }

                // Each capture is its own try, so one that throws doesn't stop the ones after it, such as a done
                // or snooze word, from being handled this round.
                try
                {
                    await ProcessOneAsync(capture, round, cancellationToken);
                }
                catch (Exception exception) when (exception is not OperationCanceledException)
                {
                    // Trouble with the database, or with reading what the sorter is shown, is the same for every
                    // capture, so it isn't held against this one.
                    RecordError(exception);
                    if (!round.BuildingContext && exception is not SqliteException)
                    {
                        CountFailure(capture.Id);
                    }

                    round.BuildingContext = false;
                }
            }

            TellEarlier(round);
            _startAfter = round.LastFailed;
            PlanRetry(round, timed);
            _retrying = false;

            if (LastError is not null)
            {
                Changed?.Invoke();
            }
        }
        catch (OperationCanceledException) when (_stop.IsCancellationRequested)
        {
            // Stopped for a restore. One cut off partway picks up where it stopped next start.
        }
        catch (Exception exception) when (exception is not OperationCanceledException)
        {
            RecordError(exception);
            PlanRetry(null, timed);
            _retrying = false;
            Changed?.Invoke();
        }
        finally
        {
            _retrying = false;
            _processing.Release();
        }
    }

    /// <summary>
    /// How many times a capture itself can fail before it's kept without the sorter instead of being tried again. The
    /// provider being away, busy, out of credit or signed out isn't the capture's doing and is never counted.
    /// </summary>
    public const int MaxFailures = 3;

    /// <summary>Said when a capture that kept failing is kept as a note just as it was written.</summary>
    public const string Parked = "I couldn't sort this after a few tries, so I kept it as a note just as you wrote it.";

    /// <summary>Said when a capture that kept failing was read the plain way instead.</summary>
    public const string ParkedAsRead = "I couldn't sort this after a few tries, so I read it without AI. Check that it's right.";

    /// <summary>Said when a capture whose steps had begun kept failing to finish.</summary>
    public const string ParkedPartway = "This kept stopping partway, so I stopped trying. Check that it went through.";

    /// <summary>
    /// Where the next round starts: after the last capture the sorter failed on, so the ones behind a failing pair
    /// get their turn first instead of waiting behind it every round. Null starts from the oldest, as usual.
    /// </summary>
    private long? _startAfter;

    /// <summary>The captures in the order this round tries them.</summary>
    private IEnumerable<PendingCapture> InTurn(IReadOnlyList<PendingCapture> pending) =>
        _startAfter is { } after ? pending.Where(capture => capture.Id > after).Concat(pending.Where(capture => capture.Id <= after)) : pending;

    /// <summary>
    /// One round's view of the sorter, fresh each round. A sort that throws counts against its capture, unless what
    /// went wrong is the provider's. That, or a second throw straight after the first, means the sorter itself is down:
    /// it isn't counted, and the rest of the round leaves sorting alone, with those captures pending as they were. The
    /// next round starts after the last one that failed.
    /// </summary>
    private sealed class SortRound
    {
        public bool SorterDown { get; set; }

        public bool LastSortFailed { get; set; }

        /// <summary>Set once the sorter answered this round, so the next wait starts short again.</summary>
        public bool Answered { get; set; }

        /// <summary>Set when what failed was reaching the provider at all, which costs nothing to try again.</summary>
        public bool Offline { get; set; }

        public long? LastFailed { get; set; }

        /// <summary>What went wrong when the sorter can't be used right now, rather than when it couldn't read one capture.</summary>
        public Exception? Unusable { get; set; }

        /// <summary>Why a request to start or for a smaller step got no answer, for when the rest of it still waits.</summary>
        public Exception? Rescue { get; set; }

        /// <summary>Set while what the sorter is shown is read, so a failure there isn't held against the capture.</summary>
        public bool BuildingContext { get; set; }

        /// <summary>Where several captures from an earlier run are waiting, so their answers go out as one.</summary>
        public IReadOnlySet<CaptureOrigin> Crowded { get; init; } = new HashSet<CaptureOrigin>();

        /// <summary>What came of each of those, by where it was typed.</summary>
        public Dictionary<CaptureOrigin, List<string>> Earlier { get; } = [];
    }

    private void RecordError(Exception exception)
    {
        NoteError(exception);
        Failed?.Invoke(exception.Message);
    }

    private void NoteError(Exception exception) => (_error, _problem) = (exception.Message, PlainProblem.Describe(exception));

    private void CountFailure(long captureId) => _failures[captureId] = _failures.GetValueOrDefault(captureId) + 1;

    /// <summary>Asks the sorter, keeping a throw to this capture and this round.</summary>
    private async Task<CaptureResult?> SortAsync(PendingCapture capture, string text, AssistantContext context, SortRound round, CancellationToken cancellationToken)
    {
        if (sorter is null || round.SorterDown)
        {
            // The one it failed on may have been read without it, and this one waits all the same.
            if (_error is null && round.Unusable is { } down)
            {
                NoteError(down);
            }

            return null;
        }

        round.Unusable = null;
        try
        {
            var result = await sorter.SortAsync(text, capture.CreatedAt.ToLocalTime().DateTime, context, cancellationToken);
            round.LastSortFailed = false;
            round.Answered = true;
            return result;
        }
        catch (Exception exception) when (exception is not OperationCanceledException)
        {
            RecordError(exception);
            round.LastFailed = capture.Id;
            var trouble = AiTrouble.Of(exception);
            if (trouble == AiTroubleKind.Slow && !IsOnline())
            {
                trouble = AiTroubleKind.Offline;
            }

            if (trouble is AiTroubleKind.Provider or AiTroubleKind.Offline)
            {
                round.SorterDown = true;
                round.Offline = trouble == AiTroubleKind.Offline;
            }
            else if (trouble == AiTroubleKind.TooMuch)
            {
                // The provider answered. The same text would only be cut off, and paid for, again.
                round.LastSortFailed = false;
                _failures[capture.Id] = MaxFailures;
            }
            else if (round.LastSortFailed)
            {
                round.SorterDown = true;
            }
            else
            {
                if (trouble == AiTroubleKind.Slow)
                {
                    _timeouts[capture.Id] = _timeouts.GetValueOrDefault(capture.Id) + 1;
                }
                else
                {
                    CountFailure(capture.Id);
                }

                round.LastSortFailed = true;
            }

            round.Unusable = round.SorterDown || trouble == AiTroubleKind.Slow ? exception : null;
            return null;
        }
    }

    /// <summary>
    /// Lets go of a capture that kept failing. One not yet sorted is read the plain way if that finds a day or
    /// something to buy or remember in it, so a reminder still comes. Otherwise it's kept as a note of its text, or of
    /// its file's name. One whose steps had begun is finished as it stands. Either way the reply says so plainly. If even
    /// that can't be saved, it stays pending and is tried again next round.
    /// </summary>
    private void TryPark(PendingCapture capture)
    {
        try
        {
            var progress = database.GetCaptureProgress(capture.Id) is { } saved ? StepProgress.Read(saved) ?? new StepProgress(StepProgress.Word) : null;
            if (progress is { Kind: StepProgress.BreakDown })
            {
                var item = database.FindItems([progress.FocusRef ?? ""]).FirstOrDefault();
                FinishPlain(capture, new SortRound(), [], [], item is null ? NothingToBreakDown : $"{NoSteps} {StepsByHand(item.Title)}");
                return;
            }

            if (progress is { Kind: StepProgress.StartedFirst, Rest: { } rest })
            {
                // The session already started. What's left is a capture like any other.
                capture = capture with { Text = rest };
                progress = null;
            }

            var begun = progress is not null;
            var read = begun || capture.FileName is not null ? null : ReadForParking(capture);
            IReadOnlyList<SortedItem> items = begun
                ? []
                : [read is not null ? LocalCaptureExtras.WithAllWords(read, capture.Text) : new SortedItem(ItemKind.Note, capture.FileName is { } file ? FileNote.Title(file) : capture.Text, null, null)];
            var outcome = new CaptureOutcome(items, [], begun ? ParkedPartway : read is not null ? ParkedAsRead : Parked, Origin: capture.Origin);
            database.InOneWrite(write =>
            {
                write.CompleteCapture(capture.Id, items);
                Keep(write, capture, outcome);
            });
            Forget(capture.Id);
            Announce(capture, outcome);
        }
        catch (Exception exception) when (exception is not OperationCanceledException)
        {
            RecordError(exception);
        }
    }

    private async Task ProcessOneAsync(PendingCapture capture, SortRound round, CancellationToken cancellationToken)
    {
        // One cut off partway picks up where it stopped, without sorting again or repeating a step.
        var started = false;
        if (database.GetCaptureProgress(capture.Id) is { } saved)
        {
            switch (StepProgress.Read(saved))
            {
                case { Kind: StepProgress.BreakDown, FocusRef: { } about }:
                    await BreakDownAsync(capture, about, round, cancellationToken);
                    return;
                case { Kind: StepProgress.StartedFirst, Rest: { } left }:
                    // Its session is under way, so only the rest is still to be read.
                    started = true;
                    capture = capture with { Text = left };
                    break;
                default:
                    await ResumeAsync(capture, saved, cancellationToken);
                    Forget(capture.Id);
                    return;
            }
        }

        if (capture.FileName is { } fileName)
        {
            await ProcessFileAsync(capture, fileName, round, cancellationToken);
            return;
        }

        if (!started && (TryApplyPayWord(capture) || TryApplySessionWord(capture) || TryApplyRoutineWord(capture) || TryApplyWaitingWord(capture) || TryApplyEnergyWord(capture) || TryApplyDoseQuestion(capture)))
        {
            Forget(capture.Id);
            return;
        }

        // Built fresh each time, since the capture before this one may have changed things.
        round.BuildingContext = true;
        var context = BuildContext(Now, capture.Text, capture.Origin);
        round.BuildingContext = false;
        var wantsSmaller = context.Activation is not null && Activation.ParseWord(capture.Text) == SessionWord.Smaller;
        var wantsStart = !started && !wantsSmaller && Activation.AsksToStart(capture.Text);

        // With AI off for it, it's read the plain way now. Waiting would be for nothing.
        if (!wantsSmaller && !wantsStart && sorter?.CanSort(capture.Text, context) == false)
        {
            ReadPlainly(capture, round);
            return;
        }

        var errorBefore = (_error, _problem);
        var result = wantsSmaller || wantsStart
            ? await SortWithLimitAsync(capture, context, round, cancellationToken)
            : await SortAsync(capture, capture.Text, context, round, cancellationToken);

        // Getting going can't wait for a retry, so these fall back to the fixed actions.
        if (wantsSmaller && result?.Ops?.Any(op => op.Kind == AssistantOpKind.ActivationSmaller) != true)
        {
            Act(capture, write => write.MakeSmaller(null, Now));
            return;
        }

        if (wantsStart && !Responds(result))
        {
            if (result is { Items.Count: > 0 } or { Ops.Count: > 0 } or { BudgetOps.Count: > 0 } or { MonthlyBudgetCents: not null })
            {
                // It read the rest of the note but left the start, so that's added to what it read. What to start on is
                // picked now, so it can't be something this note adds.
                var pick = Activation.PickTask(database.WithoutQuietWaiting(context.OpenItems, DateOnly.FromDateTime(Now)), capture.Text);
                result = result with { Ops = [new AssistantOp(AssistantOpKind.ActivationStart, pick is null ? null : ItemRef.Format(pick)), .. result.Ops ?? []] };
            }
            else if (Activation.BesideStart(capture.Text, IsDated) is { } rest)
            {
                await StartFirstAsync(capture, rest, context, round, cancellationToken);
                return;
            }
            else
            {
                Act(capture, write => write.StartActivation(null, null, null, Activation.TypedMethod, Now, capture.Text));
                return;
            }
        }

        if (started && result is not null)
        {
            result = result with { Ops = result.Ops?.Where(op => op.Kind is not (AssistantOpKind.ActivationStart or AssistantOpKind.ActivationSwitch)).ToList() };
        }

        if (result is null)
        {
            // Nothing is left waiting because of this one then, so its failure isn't what the status line says.
            if (round.Unusable is { } unusable && TryReadReminder(capture, unusable, round))
            {
                (_error, _problem) = errorBefore;
            }

            return;
        }

        result = result with { Ops = KnownOps(result, context) };
        var changes = KnownChanges(result, context);
        (result, changes, var leftAlone) = OnlyAsked(capture.Text, result, changes, context);
        var hasContent = result.Items.Count > 0 || changes.Count > 0 || !string.IsNullOrWhiteSpace(result.Answer) || result.MonthlyBudgetCents is not null || result.BudgetOps is { Count: > 0 } || result.Ops is { Count: > 0 };
        // A capture sorted late plans from now, so no study session lands on a day that's already gone.
        var writtenAt = capture.CreatedAt.ToLocalTime().DateTime;
        var planFrom = writtenAt > Now ? writtenAt : Now;
        IReadOnlyList<SortedItem> stored = hasContent
            ? result.Items.Select(item => ReminderPlan.WithStudySessions(item, planFrom)).ToList()
            : [new SortedItem(ItemKind.Note, capture.Text, null, null)];

        // The items, changes, and budget are saved together. Budget changes and actions run after, one at a
        // time, each noted as it's done, so a crash partway never repeats one or loses the ones after it.
        var progress = new StepProgress(
            StepProgress.Sorted,
            Stored: [.. stored],
            Answer: leftAlone is null ? result.Answer : string.Join("\n", new[] { result.Answer, leftAlone }.Where(text => !string.IsNullOrWhiteSpace(text))),
            MonthlyBudget: result.MonthlyBudgetCents,
            BudgetOps: [.. result.BudgetOps ?? []],
            Ops: [.. result.Ops ?? []],
            FocusRef: result.FocusRef);
        var steps = progress.BudgetOps!.Count + progress.Ops!.Count;
        var applied = database.StoreSortedCapture(capture.Id, stored, changes, result.MonthlyBudgetCents, steps == 0 ? null : changed => (progress with { Applied = [.. changed] }).Save());
        await RunStepsAsync(capture, progress with { Applied = [.. applied] }, context, cancellationToken);
        Forget(capture.Id);
    }

    /// <summary>Whether a part of a note has a day or time in it, so it's more than why someone can't start.</summary>
    private bool IsDated(string text) =>
        LocalCaptureExtras.Read(text, Now) is { Kind: LocalReadingKind.Item, Item: { } item } && (item.DueDate is not null || item.Recurs is not null);

    /// <summary>
    /// Starts at once, since that can't wait, and keeps the rest of the note to be sorted. With AI off for it, it's read
    /// the plain way now. Otherwise it's tried again as anything else is.
    /// </summary>
    private async Task StartFirstAsync(PendingCapture capture, string rest, AssistantContext context, SortRound round, CancellationToken cancellationToken)
    {
        var outcome = database.InOneWrite(write =>
        {
            var reply = write.StartActivation(null, null, null, Activation.TypedMethod, Now, capture.Text);
            write.SetCaptureProgress(capture.Id, new StepProgress(StepProgress.StartedFirst, Rest: rest).Save());
            var said = new CaptureOutcome([], [], reply.Text, Origin: capture.Origin, Activation: write.GetActiveSession(Now));
            Keep(write, capture, said);
            return said;
        });
        Announce(capture, outcome);

        if (sorter?.CanSort(rest, context) == false)
        {
            await ProcessOneAsync(capture, round, cancellationToken);
        }
        else if (sorter is not null && !(round.Rescue is { } trouble && AiTrouble.Of(trouble) is AiTroubleKind.Provider or AiTroubleKind.Offline or AiTroubleKind.Slow && TryReadReminder(capture with { Text = rest }, trouble, round)))
        {
            RecordError(round.Rescue ?? new TimeoutException());
        }
    }

    /// <summary>
    /// Takes out of a reply whatever would cancel or remove something the note doesn't ask for, since words in a title can
    /// come from someone else (<see cref="AskedFor"/>). Says what was left alone, and how to cancel or remove it.
    /// </summary>
    private (CaptureResult Result, List<ItemChange> Changes, string? LeftAlone) OnlyAsked(string note, CaptureResult result, List<ItemChange> changes, AssistantContext context)
    {
        var left = new List<string>();
        var asked = changes.Where(change =>
        {
            if (change.Action != ChangeAction.Cancel
                || context.OpenItems.FirstOrDefault(item => item.Source == change.Source && item.Id == change.ItemId) is not { } item
                || AskedFor.ToCancel(note, item, context)

                // A new schedule for something that repeats is a cancel and the same thing added again.
                || result.Items.Any(added => added.Recurs is not null && AskedFor.Names(added.Title, item.Title)))
            {
                return true;
            }

            left.Add(item.Title);
            return false;
        }).ToList();
        var ops = (result.Ops ?? []).Select(op => AskedFor.Split(note, op, context, OnList(op))).ToList();
        var kept = ops.Select(op => op.Left).OfType<AssistantOp>().Select(AskedFor.Named).Distinct().ToList();
        var balances = (result.BudgetOps ?? []).Where(op => !AskedFor.ToRun(note, op)).Select(op => $"the {op.Name} balance").Distinct().ToList();
        result = result with
        {
            Ops = result.Ops is null ? null : ops.Select(op => op.Run).OfType<AssistantOp>().ToList(),
            BudgetOps = result.BudgetOps?.Where(op => AskedFor.ToRun(note, op)).ToList(),
        };
        var said = new[]
        {
            left.Count switch
            {
                0 => null,
                1 => $"I left {left[0]} alone, since your message didn't ask to cancel it. To cancel it, say its name.",
                _ => $"I left {left[0]} and {left.Count - 1} more alone, since your message didn't ask to cancel them. To cancel one, say its name.",
            },
            kept.Count == 0 ? null : $"I left {string.Join(", ", kept)} alone, since your message didn't ask for that. To remove something, say its name.",
            balances.Count == 0 ? null : $"I left {string.Join(", ", balances)} alone, since your message had no amount in it.",
        }.OfType<string>().ToList();
        return (result, asked, said.Count == 0 ? null : string.Join("\n", said));
    }

    /// <summary>What's on the list an op would take from, or on every list when it doesn't say which.</summary>
    private List<string> OnList(AssistantOp op) => op.Kind is not (AssistantOpKind.ListRemove or AssistantOpKind.ListDelete) ? []
        : (string.IsNullOrWhiteSpace(op.Name) ? database.GetListOverview().SelectMany(list => list.Entries) : database.GetListEntries(op.Name)).Select(entry => entry.Text).ToList();

    /// <summary>
    /// Finishes once any sort already running or waiting to run is over, with what it said when done. For tests,
    /// which otherwise can't tell a sort still going from one that never started. Not for use after stopping.
    /// </summary>
    internal async Task SortsSettledAsync()
    {
        await _processing.WaitAsync();
        _processing.Release();
    }

    /// <summary>
    /// Stops sorting for good, as before a restore: a sort under way is told to stop, and none starts after. True once
    /// none is running, within <paramref name="limit"/>. Calling it again gives the same answer.
    /// </summary>
    public Task<bool> StopAsync(TimeSpan limit)
    {
        lock (_stopGate)
        {
            return _stopped ??= StopCoreAsync(limit);
        }
    }

    private async Task<bool> StopCoreAsync(TimeSpan limit)
    {
        _stop.Cancel();

        // Taken and never given back, so nothing sorts again in this run.
        return await _processing.WaitAsync(limit);
    }

    /// <summary>Said for a step that was running when Waypoint stopped, since it can't be told whether it went through.</summary>
    public const string CutOff = "Waypoint closed before this finished, so check that it went through.";

    /// <summary>Said for a step that failed, so the rest still run and the reply still comes.</summary>
    public const string StepFailed = "Part of this didn't go through, so try that part again.";

    /// <summary>
    /// How far a capture got, kept with it until it's finished. A short reply saves its action and its finished
    /// capture as one write, so it notes nothing now, but a note one left from before is still read. A sorted capture keeps what's needed to run its remaining steps and reply: Next is the step to run, and
    /// Started says it was begun, so it may have gone through.
    /// </summary>
    private sealed record StepProgress(
        string Kind,
        int Next = 0,
        bool Started = false,
        List<SortedItem>? Stored = null,
        List<AppliedChange>? Applied = null,
        string? Answer = null,
        long? MonthlyBudget = null,
        List<BudgetOp>? BudgetOps = null,
        List<AssistantOp>? Ops = null,
        string? FocusRef = null,
        List<string>? BudgetReplies = null,
        List<OpReply>? OpReplies = null,
        string? Rest = null)
    {
        public const string Word = "word";
        public const string Sorted = "sorted";

        /// <summary>A row's Break down of the item in FocusRef, not answered yet.</summary>
        public const string BreakDown = "break_down";

        /// <summary>A session was started from it, and Rest is what else it says, still to be sorted.</summary>
        public const string StartedFirst = "started";

        public string Save() => System.Text.Json.JsonSerializer.Serialize(this);

        public static StepProgress? Read(string text)
        {
            try
            {
                return System.Text.Json.JsonSerializer.Deserialize<StepProgress>(text);
            }
            catch (System.Text.Json.JsonException)
            {
                return null;
            }
        }
    }

    /// <summary>
    /// Runs a short reply's action, such as "done" on a session, and finishes the capture, all as one write. So a
    /// crash partway keeps the action and the finished capture together, or neither, and the capture comes round
    /// again to be done once. False, with the capture left as it was, when the action had nothing to act on and the
    /// capture should go on to the sorter. An action that fails, such as on a busy database, saves nothing, and the
    /// capture is tried again as usual.
    /// </summary>
    private bool Act(PendingCapture capture, Func<WaypointDatabase, OpReply?> action)
    {
        if (database.InOneWrite(write => action(write) is { } reply ? Finish(write, capture, reply) : null) is not { } outcome)
        {
            return false;
        }

        Announce(capture, outcome);
        return true;
    }

    /// <summary>A capture cut off partway. A short reply is answered, and a sorted one runs whatever steps are left.</summary>
    private async Task ResumeAsync(PendingCapture capture, string saved, CancellationToken cancellationToken)
    {
        if (StepProgress.Read(saved) is { Kind: StepProgress.Sorted } progress)
        {
            await RunStepsAsync(capture, progress, null, cancellationToken);
            return;
        }

        // Only a short reply begun before its action and capture were saved as one write leaves this note.
        Reply(capture, new OpReply(CutOff, true));
    }

    /// <summary>
    /// Runs a sorted capture's budget changes, then its actions, from where they got to. Each one that only changes
    /// what's saved here runs in one write with the note that it's done, so a crash keeps both or neither and it's
    /// done once. Reading email reaches outside, so it's noted before it starts and is read again if cut off, since
    /// that's safe. A step noted as begun by an older copy is skipped with <see cref="CutOff"/>, as it can't be told
    /// whether it went through. Then the capture is finished with its reply kept, and the reply goes out.
    /// No write is held open while email is read.
    /// </summary>
    private async Task RunStepsAsync(PendingCapture capture, StepProgress progress, AssistantContext? context, CancellationToken cancellationToken)
    {
        var budgetOps = progress.BudgetOps ?? [];
        var ops = progress.Ops ?? [];
        var total = budgetOps.Count + ops.Count;
        var budgetReplies = progress.BudgetReplies ?? [];
        var opReplies = progress.OpReplies ?? [];
        var moves = new List<MerchantMove>();
        for (var step = progress.Next; step < total; step++)
        {
            var op = step < budgetOps.Count ? null : ops[step - budgetOps.Count];
            var emailCheck = op?.Kind == AssistantOpKind.EmailCheck && CheckEmail is not null;
            if (step == progress.Next && progress.Started && !emailCheck)
            {
                AddReply(op is null ? null : new OpReply(CutOff, true), CutOff);
            }
            else if (!emailCheck)
            {
                try
                {
                    var current = step;
                    var (budgetReply, moved, opReply) = database.InOneWrite(write =>
                    {
                        (string? Budget, MerchantMove? Moved, OpReply? Op) replies = (null, null, null);
                        if (op is null)
                        {
                            (replies.Budget, replies.Moved) = write.ApplyTypedBudgetOp(budgetOps[current], DateOnly.FromDateTime(Now));
                        }
                        else
                        {
                            replies.Op = AssistantOps.Apply(op, write, capture.Id, Now, capture.Text, bedtime);
                        }

                        write.SetCaptureProgress(capture.Id, (progress with
                        {
                            Next = current + 1,
                            Started = false,
                            BudgetReplies = [.. budgetReplies, .. replies.Budget is null ? [] : new[] { replies.Budget }],
                            OpReplies = [.. opReplies, .. replies.Op is null ? [] : new[] { replies.Op }],
                        }).Save());
                        return replies;
                    });
                    AddReply(opReply, budgetReply!);
                    moves.AddRange(moved is null ? [] : [moved]);
                    continue;
                }
                catch (Exception exception) when (exception is not OperationCanceledException)
                {
                    // The rest still run and the reply still comes. The error itself is for the log and the status line.
                    NoteError(exception);
                    AddReply(op is null ? null : new OpReply(StepFailed, true), StepFailed);
                }
            }
            else
            {
                database.SetCaptureProgress(capture.Id, (progress with { Next = step, Started = true, BudgetReplies = budgetReplies, OpReplies = opReplies }).Save());
                try
                {
                    opReplies.Add(await CheckEmailAsync(CheckEmail!, cancellationToken));
                }
                catch (Exception exception) when (exception is not OperationCanceledException)
                {
                    NoteError(exception);
                    opReplies.Add(new OpReply(StepFailed, true));
                }
            }

            database.SetCaptureProgress(capture.Id, (progress with { Next = step + 1, Started = false, BudgetReplies = budgetReplies, OpReplies = opReplies }).Save());
        }

        var answers = new[] { progress.Answer }.Concat(opReplies.Where(reply => reply.IsAnswer).Select(reply => reply.Text)).Where(text => !string.IsNullOrWhiteSpace(text));
        var answer = string.Join("\n", answers);
        var focus = FocusOf(progress.FocusRef, answer, Shown(context));

        // Finished and kept together, so a crash between can't leave the reply kept for a capture that comes round again.
        var outcome = database.InOneWrite(write =>
        {
            if (total > 0)
            {
                write.CompleteCapture(capture.Id, []);
            }

            var finished = new CaptureOutcome(
                progress.Stored ?? [],
                progress.Applied ?? [],
                answer.Length > 0 ? answer : null,
                progress.MonthlyBudget,
                capture.Origin,
                budgetReplies,
                opReplies.Where(reply => !reply.IsAnswer).Select(reply => reply.Text).ToList(),
                ops.Any(op => AssistantOps.IsActivation(op.Kind)) ? write.GetActiveSession(Now) : null,
                Moved: moves);
            Keep(write, capture, finished, focus);
            return finished;
        });

        Announce(capture, outcome);

        void AddReply(OpReply? forOp, string forBudget)
        {
            if (forOp is null)
            {
                budgetReplies.Add(forBudget);
            }
            else
            {
                opReplies.Add(forOp);
            }
        }
    }

    /// <summary>Starts on an item directly, as the Start button on a reminder does.</summary>
    public void StartOn(StoredItem item, CaptureOrigin origin = CaptureOrigin.App) =>
        Started(database.StartActivation(ItemRef.Format(item), null, null, Activation.ReminderMethod, Now), origin);

    /// <summary>Says a session was started elsewhere, such as by a reminder's Start saved with the card in one write.</summary>
    public void Started(OpReply reply, CaptureOrigin origin = CaptureOrigin.App)
    {
        Changed?.Invoke();
        Sorted?.Invoke(new CaptureOutcome([], [], reply.Text, Origin: origin, Activation: database.GetActiveSession(Now)));
    }

    /// <summary>
    /// A file can add items and suggest pay dates, and nothing else, so text inside one can't finish,
    /// cancel, or change what's already here. Its spending stays out too, or a statement would count twice.
    /// </summary>
    private async Task ProcessFileAsync(PendingCapture capture, string fileName, SortRound round, CancellationToken cancellationToken)
    {
        var now = Now;
        var note = new SortedItem(ItemKind.Note, FileNote.Title(fileName), null, null);

        if (PayCalendar.TryParse(capture.Text, now) is { } calendar)
        {
            FinishFile(capture, [note], database.ProposePayDates(calendar, now).Text, asked: true);
            return;
        }

        if (sorter is null)
        {
            return;
        }

        round.BuildingContext = true;
        var context = BuildContext(now, fileName);
        round.BuildingContext = false;
        var wrapped = FileNote.Wrap(fileName, capture.Text);
        if (!sorter.CanSort(wrapped, context))
        {
            // The note reads its text from the capture, so all of it is kept.
            FinishFile(capture, [note], $"Kept {fileName} in Notes with its text.", round: round);
            return;
        }

        var result = await SortAsync(capture, wrapped, context, round, cancellationToken);
        if (result is null)
        {
            return;
        }

        var items = result.Items.Where(item => item.Kind != ItemKind.Expense).Take(MaxFileItems)
            .Select(item => ReminderPlan.WithStudySessions(item, now))
            .Append(note).ToList();
        var pay = (result.Ops ?? []).Where(op => op.Kind == AssistantOpKind.PayDates).Select(op => AssistantOps.Apply(op, database, capture.Id, now).Text).ToList();
        var cut = FileNote.WasCut(capture.Text) ? $"{fileName} is long, so I only read the first part." : null;
        FinishFile(capture, items, string.Join("\n", new[] { result.Answer }.Concat(pay).Append(cut).Where(text => !string.IsNullOrWhiteSpace(text))), asked: pay.Count > 0);
    }

    /// <summary>The reply that's kept is a plain one, since words from a file must never be what a later yes answers.</summary>
    private void FinishFile(PendingCapture capture, IReadOnlyList<SortedItem> items, string answer, bool asked = false, SortRound? round = null)
    {
        var added = items.Count(item => item.Kind != ItemKind.Note);
        var outcome = new CaptureOutcome(items.Where(item => item.Kind != ItemKind.Note).ToList(), [], answer.Length > 0 ? answer : null, Origin: capture.Origin);
        database.InOneWrite(write =>
        {
            write.CompleteCapture(capture.Id, items);
            Keep(write, capture, outcome, kept: asked ? PayCalendar.AskedNote : $"Read the file and added {added}.");
        });
        Forget(capture.Id);
        if (round is null)
        {
            Announce(capture, outcome);
        }
        else
        {
            AnnouncePlain(capture, outcome, round);
        }
    }

    /// <summary>A yes or no to waiting pay dates, if that's what was just asked.</summary>
    private bool TryApplyPayWord(PendingCapture capture)
    {
        var now = Now;
        if (PayCalendar.ParseWord(capture.Text) is not { } yes || database.GetPayProposal(now) is null)
        {
            return false;
        }

        if (!PayCalendar.NamesProposal(capture.Text) && database.GetRecentExchanges(capture.Origin, now).LastOrDefault()?.Reply != PayCalendar.AskedNote)
        {
            return false;
        }

        return Act(capture, write => yes ? write.ApplyPayProposal(now) : write.CancelPayProposal());
    }

    /// <summary>Short replies to a running session need no sorter, so they work offline and straight away.</summary>
    private bool TryApplySessionWord(PendingCapture capture)
    {
        if ((Activation.ParseWord(capture.Text) ?? (IsYesToTrial(capture) ? SessionWord.Trial : null)) is not { } word || word == SessionWord.Smaller)
        {
            return false;
        }

        return Act(capture, write => write.ApplySessionWord(word, Now));
    }

    /// <summary>A yes starts the trial only while it's on offer and the last reply here was the offer.</summary>
    private bool IsYesToTrial(PendingCapture capture) =>
        Activation.IsYes(capture.Text)
        && database.GetActiveSession(Now)?.Action == Activation.TrialOffer
        && Activation.OffersTrial(database.GetRecentExchanges(capture.Origin, Now).LastOrDefault()?.Reply);

    /// <summary>The plain bedtime phrases need no sorter either, but only mean something during the wind-down.</summary>
    private bool TryApplyRoutineWord(PendingCapture capture)
    {
        var now = Now;
        if (bedtime is null)
        {
            return false;
        }

        if (BedtimeRoutine.IsSnoozeWord(capture.Text))
        {
            return Act(capture, write => BedtimeRoutine.Snooze(write, bedtime, now));
        }

        if (BedtimeRoutine.ParseDoneWord(capture.Text, bedtime.Settings) is not { } step || bedtime.GetWindDown(now) is null)
        {
            return false;
        }

        return Act(capture, write => BedtimeRoutine.Mark(write, bedtime, step, true, now));
    }

    /// <summary>
    /// "I have 15 minutes" or "I'm exhausted" typed alone picks with the same local rules as the To do buttons and
    /// starts on it, so the two never disagree. Anything less clear goes on to the sorter.
    /// </summary>
    private bool TryApplyEnergyWord(PendingCapture capture)
    {
        if (EnergyPicks.ParseRequest(capture.Text) is not { } level)
        {
            return false;
        }

        var now = Now;
        var today = DateOnly.FromDateTime(now);
        var declined = NotNowDeclines.Read(database.GetPreference(NotNowDeclines.Preference), now);
        if (EnergyPicks.Pick(database.WithoutQuietWaiting(database.GetOpenItems(), today), level, today, declined) is not { } pick)
        {
            Reply(capture, new OpReply(Activation.NothingToPick, true));
            return true;
        }

        return Act(capture, write =>
        {
            var started = write.StartActivation(ItemRef.Format(pick.Item), null, null, Activation.EnergyMethod, now);
            return new OpReply($"{EnergyPicks.Heading(level)}: {pick.Item.Title}. {pick.Reason} {started.Text}", true);
        });
    }

    /// <summary>
    /// "Did I take my meds?" is answered from the taken times kept, with no sorter, so it only ever says what was
    /// marked. A question that names nothing marked as a dose goes on to the sorter.
    /// </summary>
    private bool TryApplyDoseQuestion(PendingCapture capture)
    {
        if (Doses.ParseQuestion(capture.Text) is null || Doses.Reply(capture.Text, database.GetDoses(), Now) is not { } answer)
        {
            return false;
        }

        Reply(capture, new OpReply(answer, true));
        return true;
    }

    /// <summary>"still waiting" and "draft follow up" answer the last follow-up nudge, with no sorter. Anything else goes on.</summary>
    private bool TryApplyWaitingWord(PendingCapture capture)
    {
        return WaitingOn.ParseWord(capture.Text) is { } word && Act(capture, write => write.ApplyWaitingWord(word, Now));
    }

    /// <summary>A reply with nothing to do but answer, saved with the finished capture as one write.</summary>
    private void Reply(PendingCapture capture, OpReply reply) =>
        Announce(capture, database.InOneWrite(write => Finish(write, capture, reply)));

    /// <summary>Finishes a short reply's capture and keeps the exchange, inside the caller's one write.</summary>
    private CaptureOutcome Finish(WaypointDatabase write, PendingCapture capture, OpReply reply)
    {
        write.CompleteCapture(capture.Id, []);
        var outcome = new CaptureOutcome([], [], reply.Text, Origin: capture.Origin, Activation: write.GetActiveSession(Now));
        Keep(write, capture, outcome);
        return outcome;
    }

    /// <summary>Says what came of a capture once it's saved.</summary>
    private void Announce(PendingCapture capture, CaptureOutcome outcome)
    {
        Changed?.Invoke();
        Sorted?.Invoke(outcome with { CaptureId = capture.Id });
    }

    /// <summary>Keeps the exchange, in the same write that finishes the capture, so the next note can follow on from this one.</summary>
    private void Keep(WaypointDatabase write, PendingCapture capture, CaptureOutcome outcome, string? focus = null, string? kept = null)
    {
        var acted = outcome.Changes.Where(change => change.Applied).Select(change => ItemRef.Format(change.Change.Source, change.Change.ItemId));
        var session = outcome.Activation?.TaskRef;
        var refs = acted.Concat(new[] { focus, session }.OfType<string>()).Distinct().ToList();
        var reply = string.Join("\n", new[] { ItemGroups.OutcomeSummary(outcome), outcome.Answer }.Where(text => !string.IsNullOrWhiteSpace(text)));

        // A file's text stays out, since it would go back to the sorter on every note after it.
        write.AddExchange(capture.Origin, capture.FileName is { } file ? FileNote.Title(file) : capture.Text, kept ?? reply, refs, Now);
    }

    /// <summary>What an answer was about: the sorter's ref if it was shown that item, or the item the answer names.</summary>
    private static string? FocusOf(string? focusRef, string answer, IReadOnlyList<StoredItem> shown)
    {
        if (shown.FirstOrDefault(item => ItemRef.Format(item) == focusRef) is { } named)
        {
            return ItemRef.Format(named);
        }

        var mentioned = shown.Where(item => answer.Contains(item.Title, StringComparison.OrdinalIgnoreCase)).MaxBy(item => item.Title.Length);
        return mentioned is null ? null : ItemRef.Format(mentioned);
    }

    /// <summary>What the sorter was shown, or for a capture picked up after a restart, what it would be shown now.</summary>
    private IReadOnlyList<StoredItem> Shown(AssistantContext? context) =>
        context is not null
            ? context.OpenItems.Concat(context.RecentlyFinished).ToList()
            : database.GetOpenItems().Concat(database.GetRecentlyFinished(Now - UndoWindow)).ToList();

    private async Task<CaptureResult?> SortWithLimitAsync(PendingCapture capture, AssistantContext context, SortRound round, CancellationToken cancellationToken)
    {
        if (sorter is null)
        {
            return null;
        }

        using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        limit.CancelAfter(RescueTimeout);
        try
        {
            return await sorter.SortAsync(capture.Text, capture.CreatedAt.ToLocalTime().DateTime, context, limit.Token);
        }
        catch (Exception exception) when (!cancellationToken.IsCancellationRequested)
        {
            round.Rescue = exception is OperationCanceledException ? new TimeoutException() : exception;
            return null;
        }
    }

    /// <summary>What reading email found, then every balance as it stands after it.</summary>
    private async Task<OpReply> CheckEmailAsync(Func<CancellationToken, Task<string>> check, CancellationToken cancellationToken)
    {
        var heard = database.GetWaiting().Where(waiting => waiting.RepliedAt is not null).Select(waiting => (waiting.ItemId, waiting.RepliedAt)).ToHashSet();
        var found = await check(cancellationToken);
        var replies = database.GetWaiting().Where(waiting => waiting.RepliedAt is not null && !heard.Contains((waiting.ItemId, waiting.RepliedAt))).Select(waiting => $"{waiting.Who} wrote back about {waiting.Title}.");
        var balances = BudgetReport.BalanceLines(database.GetCurrentAccounts(DateOnly.FromDateTime(Now)));
        return new OpReply(string.Join("\n", replies.Prepend(found).Concat(balances)), true);
    }

    /// <summary>Whether the sorter did something with a request to start, even if only asking which task.</summary>
    private static bool Responds(CaptureResult? result) =>
        result is not null
        && (!string.IsNullOrWhiteSpace(result.Answer) || result.Changes is { Count: > 0 } || result.Ops?.Any(op => AssistantOps.IsActivation(op.Kind)) == true);

    /// <summary>A session can only start on an item the sorter was shown. Anything else gets picked locally.</summary>
    private static List<AssistantOp> KnownOps(CaptureResult result, AssistantContext context)
    {
        var open = context.OpenItems.Select(ItemRef.Format).ToHashSet();
        return (result.Ops ?? [])
            .Select(op => op.Kind is AssistantOpKind.ActivationStart or AssistantOpKind.ActivationSwitch && !open.Contains(op.Name ?? "") ? op with { Name = null } : op)
            .ToList();
    }

    /// <summary>Money figures only go along when the note is asking what to do next.</summary>
    private static bool AsksWhatToDo(string text) =>
        NextStepWords.Any(word => text.Contains(word, StringComparison.OrdinalIgnoreCase));

    /// <summary>
    /// Notes and older finished items only go along when the capture names them, or when the conversation
    /// just touched them. That also makes them items the sorter was shown, so it can change them.
    /// </summary>
    private AssistantContext BuildContext(DateTime now, string text, CaptureOrigin? origin = null)
    {
        var conversation = origin is { } from ? database.GetRecentExchanges(from, now) : [];
        var discussed = database.FindItems(conversation.SelectMany(exchange => exchange.Refs).Distinct());

        return new AssistantContext(
            now,
            database.GetOpenItems().Where(item => item.Kind != ItemKind.Note || SearchIndex.Mentions(item.Title, text)).Concat(discussed.Where(item => !item.Done)).DistinctBy(item => (item.Source, item.Id)).ToList(),
            database.GetRecentlyFinished(now - UndoWindow).Concat(database.GetFinishedMatching(text)).Concat(discussed.Where(item => item.Done)).DistinctBy(item => (item.Source, item.Id)).ToList(),
            schedule?.GetNextClass(now),
            bedtime?.GetPlan(now),
            database.GetSafeToSpend(DateOnly.FromDateTime(now)),
            database.GetCategories().Select(category => category.Name).ToList(),
            database.GetBudgetAccounts().Select(account => account.Name).ToList(),
            AsksWhatToDo(text) ? BudgetReport.MoneyNotes(database.GetBudgetReport(DateOnly.FromDateTime(now))) : null,
            database.GetListNames(),
            database.GetActiveSession(now),
            database.GetWaitingHandoff(now),
            database.GetNextShift(now),
            conversation,
            database.GetWaitingRepayments(),
            database.GetEditedNotesMentioning(text),
            BudgetReport.BalanceLines(database.GetCurrentAccounts(DateOnly.FromDateTime(now))),
            database.GetWaiting());
    }

    /// <summary>Keeps only changes to items the sorter was shown, so a bad reply can't touch anything else.</summary>
    private static List<ItemChange> KnownChanges(CaptureResult result, AssistantContext context)
    {
        var open = context.OpenItems.Select(item => (item.Source, item.Id)).ToHashSet();
        var finished = context.RecentlyFinished.Select(item => (item.Source, item.Id)).ToHashSet();

        return (result.Changes ?? [])
            .Where(change => (change.Action == ChangeAction.Reopen ? finished : open).Contains((change.Source, change.ItemId)))
            .ToList();
    }
}
