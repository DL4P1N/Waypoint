namespace Waypoint.Core.Budget;

/// <summary>
/// What an import of bank files says: where the purchases went, what was already counted, what couldn't be read, and
/// which files couldn't be imported. The phone's ImportReply says the same, checked by shared/budget/import-vectors.json.
/// </summary>
public static class ImportReply
{
    /// <param name="results">One for each file that was imported.</param>
    /// <param name="problems">Why each other file couldn't be.</param>
    public static string Describe(IReadOnlyList<ImportResult> results, IReadOnlyList<string> problems)
    {
        if (results.Count == 0)
        {
            return $"Couldn't import that file. {string.Join(" ", problems.Distinct())}".TrimEnd();
        }

        var waitsResolved = results.Sum(result => result.WaitsResolved);
        var added = results.Sum(result => result.Added);
        var skipped = results.Sum(result => result.Skipped);
        // Where they went comes first. Ones already counted are only mentioned when there are some.
        var counted = skipped == 1 ? "1 was already counted." : $"{skipped} were already counted.";
        var questions = results.Sum(result => result.Questions);
        var reply = added > 0
            ? $"Added {added} {(added == 1 ? "purchase" : "purchases")} to Budget.{(skipped > 0 ? $" {counted}" : "")}"
            : skipped > 0
                ? $"Nothing new. {(skipped == 1 ? "That one was" : $"All {skipped} were")} already counted."
                : questions > 0 ? "" : "There was nothing to add from that file.";
        var app = BankProfiles.Current.PaymentApp.Name;
        reply += questions switch
        {
            0 => "",
            1 => $" 1 payment from {app} is waiting on Budget to say what it was.",
            _ => $" {questions} payments from {app} are waiting on Budget to say what they were.",
        };
        reply = reply.TrimStart();
        reply += waitsResolved > 0 ? $" {waitsResolved} from your wait list marked bought." : "";
        // Rows without a date or amount that can be read are said, so a file that only partly went in doesn't look whole.
        var unreadable = results.Sum(result => result.Unreadable);
        reply += unreadable switch
        {
            0 => "",
            1 => " 1 row couldn't be read, so it was left out.",
            _ => $" {unreadable} rows couldn't be read, so they were left out.",
        };
        return problems.Count == 0
            ? reply
            : $"{reply} {(problems.Count == 1 ? "1 file" : $"{problems.Count} files")} couldn't be imported. {string.Join(" ", problems.Distinct())}";
    }
}
