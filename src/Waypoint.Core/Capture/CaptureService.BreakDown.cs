namespace Waypoint.Core.Capture;

/// <summary>Break down on a row, which asks about that one item by its ref, never by the words in its title.</summary>
public sealed partial class CaptureService
{
    public const string NothingToBreakDown = "That isn't on your list anymore, so there's nothing to break down.";
    public const string NoSteps = "I couldn't write the steps after a few tries.";

    /// <summary>
    /// Saves a request to break <paramref name="item"/> down, tried again like anything typed until it's answered. The
    /// title can be anyone's words, such as a calendar's, so it isn't put in the note, where the sorter takes orders from.
    /// </summary>
    public void BreakDown(StoredItem item, CaptureOrigin origin = CaptureOrigin.App)
    {
        var about = ItemRef.Format(item);
        database.InOneWrite(write =>
        {
            var id = write.AddCapture(BreakDownText(about), origin: origin);
            write.SetCaptureProgress(id, new StepProgress(StepProgress.BreakDown, FocusRef: about).Save());
            return id;
        });
    }

    private static string BreakDownText(string about) => $"break down the item with ref {about}";

    private async Task BreakDownAsync(PendingCapture capture, string about, SortRound round, CancellationToken cancellationToken)
    {
        if (database.FindItems([about]).FirstOrDefault(found => !found.Done) is not { } item)
        {
            FinishPlain(capture, round, [], [], NothingToBreakDown);
            return;
        }

        var context = new AssistantContext(Now, [item], [], About: about);
        if (sorter?.CanSort(capture.Text, context) == false)
        {
            FinishPlain(capture, round, [], [], StepsByHand(item.Title));
            return;
        }

        if (await SortAsync(capture, capture.Text, context, round, cancellationToken) is not { } result)
        {
            return;
        }

        // Steps for this item are all that was asked for, so they're all that's kept.
        var steps = (result.Changes ?? [])
            .Where(change => change is { Action: ChangeAction.BreakDown, Steps.Count: > 0 } && ItemRef.Format(change.Source, change.ItemId) == about)
            .Take(1)
            .ToList();
        FinishPlain(capture, round, [], steps, steps.Count > 0 ? null : result.Answer ?? StepsByHand(item.Title));
    }
}
