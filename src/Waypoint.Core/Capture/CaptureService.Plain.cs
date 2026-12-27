using Waypoint.Core.Budget;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Capture;

/// <summary>
/// What's typed while AI is off, or not ticked for it, read with <see cref="LocalCaptureExtras"/> and finished straight
/// away, so nothing waits for a sorter that won't come (docs/design/ai-plan.md section 5, items 1 to 6 and 16).
/// </summary>
public sealed partial class CaptureService
{
    public const string ChangeNeedsAi = "Added as a new task. To change one, right-click it in To do. AI can do this from text (Settings > AI).";
    public const string MatchesOnly = "Showing matches from Find. Answers in your own words need AI (Settings > AI).";
    public const string NoMatches = "Nothing in Find matches that. Answers in your own words need AI (Settings > AI).";
    public const string NoSuchDose = "Nothing by that name is marked yet.";
    public const string AskWithPrice = "How much is it? Ask with the price, such as \"can I afford $65?\".";
    public const string NoBalance = "There's no checking balance to go by yet. Add one on the Budget page.";
    public const string NothingToAnswer = "Nothing is waiting for that reply right now, so nothing changed.";

    /// <summary>Said where there's no Add steps box to open, such as on Discord. Typed in Ask on the PC, the box opens instead.</summary>
    public static string StepsByHand(string title) =>
        $"To break {title} down, right-click it in To do on the PC, pick Break down and type its steps. AI can write them (Settings > AI).";

    private const int MaxMatches = 5;
    private const int MaxEarlierLines = 10;

    /// <summary>
    /// The captures already waiting when this run started. With AI off an older Waypoint left every one waiting, so
    /// several at once are answered with one message instead of one each.
    /// </summary>
    private readonly HashSet<long> _earlier = [.. database.GetPendingCaptures().Select(capture => capture.Id)];

    private HashSet<CaptureOrigin> CrowdedBy(IReadOnlyList<PendingCapture> pending) =>
        pending.Where(capture => _earlier.Contains(capture.Id)).GroupBy(capture => capture.Origin).Where(group => group.Count() > 1).Select(group => group.Key).ToHashSet();

    private bool IsCrowded(PendingCapture capture, SortRound round) => _earlier.Contains(capture.Id) && round.Crowded.Contains(capture.Origin);

    private void ReadPlainly(PendingCapture capture, SortRound round)
    {
        var open = database.GetOpenItems();
        if (IsBareReply(capture.Text, open))
        {
            FinishPlain(capture, round, [], [], NothingToAnswer);
            return;
        }

        var crowded = IsCrowded(capture, round);
        if (!crowded && LocalCaptureExtras.AsksWhatNext(capture.Text))
        {
            FinishPlain(capture, round, [], [], WhatNext(open));
            return;
        }

        if (!crowded && LocalCaptureExtras.ReadFigureQuestion(capture.Text) is { } money)
        {
            FinishPlain(capture, round, [], [], Figures(money));
            return;
        }

        if (!crowded && Doses.ParseQuestion(capture.Text) is not null)
        {
            FinishPlain(capture, round, [], [], NoSuchDose);
            return;
        }

        if (LocalCaptureExtras.BreaksDown(capture.Text, open) is { } whole)
        {
            FinishPlain(capture, round, [], [], StepsByHand(whole.Title));
            return;
        }

        if (LocalCaptureExtras.ReadListAdd(capture.Text, database.GetListNames()) is { } add)
        {
            FinishDoing(capture, round, write => AddToList(write, add, capture));
            return;
        }

        var writtenAt = capture.CreatedAt.ToLocalTime().DateTime;
        if (LocalCaptureExtras.ReadWant(capture.Text) is { } want)
        {
            FinishDoing(capture, round, write => Park(write, want, writtenAt));
            return;
        }

        var reading = LocalCaptureExtras.Read(capture.Text, writtenAt);
        if (reading.Kind == LocalReadingKind.Question)
        {
            // An answer to an old question would be buried among the rest, so the question is kept instead.
            if (crowded)
            {
                FinishPlain(capture, round, [Ready(reading.Item ?? new SortedItem(ItemKind.Note, capture.Text, null, null), capture, writtenAt)], [], null);
                return;
            }

            if (Matches(reading.Words ?? "", loose: reading.Item is null) is { Count: > 0 } found)
            {
                FinishPlain(capture, round, [], [], string.Join("\n", found.Select(thing => $"- {thing.Title} ({thing.Where})").Append(MatchesOnly)));
                return;
            }

            if (reading.Item is null)
            {
                FinishPlain(capture, round, [], [], NoMatches);
                return;
            }
        }

        if (reading.Kind == LocalReadingKind.Done && LocalCaptureExtras.FindDone(reading.Words ?? "", open) is { } done && CanFinish(done, capture, writtenAt))
        {
            FinishPlain(capture, round, [], [new ItemChange(done.Source, done.Id, ChangeAction.Done)], null);
            return;
        }

        if (reading.Kind == LocalReadingKind.Item && !LocalCaptureExtras.AsksToChange(capture.Text, open) && LocalCaptureExtras.ReadApart(capture.Text, writtenAt) is { } several)
        {
            FinishPlain(capture, round, [.. several.Select(item => Ready(item, capture, writtenAt))], [], null);
            return;
        }

        var asksToChange = reading.Kind == LocalReadingKind.Done || LocalCaptureExtras.AsksToChange(capture.Text, open);

        // Of the two ways to say it can't move something, the PC's own names the page to do it on.
        var hint = asksToChange && reading.Hint == LocalCaptureParser.MoveHint ? null : reading.Hint;
        // One that may hold several things has the first one's own day and time, and says so.
        (SortedItem Item, string? Hint) one = reading.Kind == LocalReadingKind.Item && reading.Hint is null && !asksToChange
            ? LocalCaptureExtras.AsOne(reading.Item!, capture.Text, writtenAt)
            : (LocalCaptureExtras.WithAllWords(reading.Item!, capture.Text), null);
        FinishPlain(capture, round, [Ready(one.Item, capture, writtenAt)], [], hint ?? (asksToChange ? ChangeNeedsAi : one.Hint));
    }

    /// <summary>Puts a line's entries on its list, noting what it added and what it put back for Undo.</summary>
    private (string Answer, CaptureUndo? Undo) AddToList(WaypointDatabase write, ListAddRequest add, PendingCapture capture)
    {
        var before = write.GetListEntries(add.List);
        var said = write.AddToList(add.List, add.Entries, capture.Id, Now);
        var after = write.GetListEntries(add.List);
        var added = after.Where(entry => before.All(was => was.Id != entry.Id)).ToList();
        var back = after.Where(entry => !entry.Done && before.Any(was => was.Id == entry.Id && was.Done)).ToList();
        return (said, added.Count + back.Count > 0 ? new CaptureUndo(added, back) : null);
    }

    /// <summary>Puts a purchase on the wait list for the usual wait, said as the Budget page's form says it.</summary>
    private static (string Answer, CaptureUndo? Undo) Park(WaypointDatabase write, WantRequest want, DateTime writtenAt)
    {
        var hours = Math.Min(write.GetDefaultWaitHours(), BudgetMath.MaxWaitHours);
        var id = write.AddWaitItem(want.Name, want.Cents, writtenAt, hours);
        return ($"{want.Name} is on the wait list for {hours} hours", new CaptureUndo([], [], id));
    }

    /// <summary>
    /// Takes back what a line read without AI did: takes off what it put on a list, checks again what it put back, and
    /// takes its purchase off the wait list. Says what it took back.
    /// </summary>
    public string Undo(CaptureUndo undo)
    {
        var said = database.InOneWrite(write =>
        {
            // Only what's still open is touched, so something bought or checked off since stays in History.
            var lines = new List<string>();
            if (undo.WaitItem is { } wait)
            {
                lines.Add(write.RemoveWaitItem(wait) is { } name ? $"Took {name} off the wait list" : "That's already off the wait list");
                return lines[0];
            }

            var off = StillOpen(write, undo.Added);
            foreach (var entry in off)
            {
                write.DeleteEntry(entry, Now);
            }

            if (off.Count > 0)
            {
                lines.Add($"Took {string.Join(", ", off.Select(entry => entry.Text))} off {off[0].List}");
            }

            var again = StillOpen(write, undo.Back);
            foreach (var entry in again)
            {
                write.SetEntryDone(entry, true, Now);
            }

            if (again.Count > 0)
            {
                lines.Add($"{string.Join(", ", again.Select(entry => entry.Text))} {(again.Count == 1 ? "is" : "are")} checked off on {again[0].List} again");
            }

            return lines.Count > 0 ? string.Join(". ", lines) : "That's already been changed, so nothing was taken back.";
        });
        Changed?.Invoke();
        return said;
    }

    private static List<ListEntry> StillOpen(WaypointDatabase write, IReadOnlyList<ListEntry> entries) =>
        entries.Count == 0 ? [] : write.GetListEntries(entries[0].List).Where(entry => !entry.Done && entries.Any(was => was.Id == entry.Id)).ToList();

    /// <summary>Does what a line asked and finishes its capture as one write, then says so.</summary>
    private void FinishDoing(PendingCapture capture, SortRound round, Func<WaypointDatabase, (string Answer, CaptureUndo? Undo)> act)
    {
        var outcome = database.InOneWrite(write =>
        {
            var (answer, undo) = act(write);
            write.CompleteCapture(capture.Id, []);
            var finished = new CaptureOutcome([], [], answer, Origin: capture.Origin, Undo: undo);
            Keep(write, capture, finished);
            return finished;
        });
        Forget(capture.Id);
        AnnouncePlain(capture, outcome, round);
    }

    /// <summary>
    /// A reply to something, such as "yes" or "not now", that the steps before this found nothing to apply to. Added as
    /// a task it would only be in the way.
    /// </summary>
    private bool IsBareReply(string text, IReadOnlyList<StoredItem> open) =>
        Activation.ParseWord(text) is not null
        || Activation.IsYes(text)
        || PayCalendar.ParseWord(text) is not null
        || WaitingOn.ParseWord(text) is not null
        || BedtimeRoutine.IsSnoozeWord(text)
        || (bedtime is not null && BedtimeRoutine.ParseDoneWord(text, bedtime.Settings) is { } step && LocalCaptureExtras.FindDone(step, open) is null);

    /// <summary>
    /// Whether "done X" may finish this item. One written on an earlier day can't finish something added since, or a
    /// repeat or dose, which would take today's as done.
    /// </summary>
    private bool CanFinish(StoredItem item, PendingCapture capture, DateTime writtenAt) =>
        writtenAt.Date >= Now.Date || (item.Recurs is null && !item.Dose && database.WasHere(item, capture.CreatedAt));

    private string WhatNext(IReadOnlyList<StoredItem> open)
    {
        var today = DateOnly.FromDateTime(Now);
        return Activation.PickTask(database.WithoutQuietWaiting(open, today), null) is { } next
            ? $"Next: {next.Title}{(next.DueDate is { } date ? $" ({ItemGroups.DayLabel(date, today)})" : "")}."
            : Activation.NothingToPick;
    }

    /// <summary>What can be afforded, or what there is, worked out here from the saved figures and never from anything else.</summary>
    private string Figures(FigureQuestion question)
    {
        var today = DateOnly.FromDateTime(Now);
        var accounts = database.GetCurrentAccounts(today);
        if (question.IsAfford)
        {
            return question.Cents is not { } cents ? AskWithPrice
                : accounts.All(account => account.Kind != AccountKind.Checking) ? NoBalance
                : database.CheckAffordable(cents, question.Card, today).Text;
        }

        var lines = BudgetReport.BalanceLines(accounts).ToList();
        if (database.GetSafeToSpend(today) is { } safe)
        {
            lines.Insert(0, $"Safe to spend today: {Briefing.Money(safe)}");
        }

        return lines.Count > 0 ? string.Join("\n", lines) : NoBalance;
    }

    /// <summary>
    /// An item as it's stored. Exams get their study sessions. One from an earlier run whose moment has gone isn't
    /// popped up now, since a pile of old ones would all come at once: it shows as overdue, and a repeat starts from its
    /// next time.
    /// </summary>
    private SortedItem Ready(SortedItem item, PendingCapture capture, DateTime writtenAt)
    {
        var now = Now;
        if (_earlier.Contains(capture.Id) && item is { Kind: ItemKind.Reminder, DueDate: { } day })
        {
            if (item.Recurs is { } recurs)
            {
                while (ReminderPlan.DueMoment(day, item.DueTime) <= now)
                {
                    day = recurs.Next(day, day);
                }

                item = item with { DueDate = day };
            }
            else if (ReminderPlan.DueMoment(day, item.DueTime) <= now)
            {
                item = item with { Kind = ItemKind.Task, RepeatMinutes = null };
            }
        }

        return ReminderPlan.WithStudySessions(item, writtenAt > now ? writtenAt : now);
    }

    /// <summary>
    /// The first things Find anywhere turns up. For what's plainly a question, <paramref name="loose"/> goes on to its
    /// words one by one when nothing holds them all, with the things that hold the most first.
    /// </summary>
    private List<FoundThing> Matches(string words, bool loose)
    {
        var sources = new FindSources(new LocalToDoData(database), new LocalListsData(database), new LocalNotesData(database), new LocalHistoryData(database), new LocalBudgetData(database)) { Week = new LocalToDoData(database) };
        var today = DateOnly.FromDateTime(Now);
        var all = FindAnywhere.Search(words, sources, today: today).Take(MaxMatches).ToList();
        if (all.Count > 0 || !loose)
        {
            return all;
        }

        return words.Split(' ', StringSplitOptions.RemoveEmptyEntries)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .SelectMany(word => FindAnywhere.Search(word, sources, today: today))
            .GroupBy(thing => (thing.Page, thing.Title, thing.Where))
            .OrderByDescending(group => group.Count())
            .Select(group => group.First())
            .Take(MaxMatches)
            .ToList();
    }

    /// <summary>Saves what a capture came to and finishes it as one write, then says so.</summary>
    private void FinishPlain(PendingCapture capture, SortRound round, IReadOnlyList<SortedItem> items, IReadOnlyList<ItemChange> changes, string? answer)
    {
        var outcome = database.InOneWrite(write =>
        {
            var applied = write.CompleteCapture(capture.Id, items, changes);
            var finished = new CaptureOutcome(items, applied, answer, Origin: capture.Origin);
            Keep(write, capture, finished);
            return finished;
        });
        Forget(capture.Id);
        AnnouncePlain(capture, outcome, round);
    }

    /// <summary>Says what came of it now, or holds it for the one message about everything from earlier.</summary>
    private void AnnouncePlain(PendingCapture capture, CaptureOutcome outcome, SortRound round)
    {
        if (!IsCrowded(capture, round))
        {
            Announce(capture, outcome);
            return;
        }

        if (!round.Earlier.TryGetValue(capture.Origin, out var lines))
        {
            round.Earlier[capture.Origin] = lines = [];
        }

        var summary = ItemGroups.OutcomeSummary(outcome);
        lines.Add(summary.Length > 0 ? summary : capture.FileName is null ? $"\"{capture.Text}\": {outcome.Answer}" : outcome.Answer ?? "");
        Changed?.Invoke();
    }

    /// <summary>One message for each place captures from an earlier run were typed, however many there were.</summary>
    private void TellEarlier(SortRound round)
    {
        foreach (var (origin, lines) in round.Earlier)
        {
            var said = lines.Take(MaxEarlierLines).Select(line => $"- {line}")
                .Prepend(lines.Count == 1 ? "A message from earlier was still waiting:" : $"{lines.Count} messages from earlier were still waiting:")
                .ToList();
            if (lines.Count > MaxEarlierLines)
            {
                said.Add($"and {lines.Count - MaxEarlierLines} more");
            }

            Sorted?.Invoke(new CaptureOutcome([], [], null, Origin: origin, OpReplies: [string.Join("\n", said)]));
        }
    }
}
