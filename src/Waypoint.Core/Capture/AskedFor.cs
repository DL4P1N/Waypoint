using System.Text.RegularExpressions;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Capture;

/// <summary>
/// Holds a reply to what was typed. Titles from a calendar, and anything else the sorter is shown, can be written by
/// someone else, and words in one could talk it into cancelling or removing things. So whatever takes something away has
/// to come from the note itself: by naming it, by answering a question about it, or by asking to cancel something in
/// words that name nothing else.
/// </summary>
public static partial class AskedFor
{
    /// <summary>A reply to a question is short. Anything longer has to name what it means.</summary>
    private const int ReplyWords = 5;

    private static readonly HashSet<string> Common = new(StringComparer.OrdinalIgnoreCase)
    {
        "the", "and", "for", "with", "from", "this", "that", "all", "every", "everything", "cancel", "delete", "remove", "drop", "off", "out",
        "not", "you", "your", "are", "was", "has", "have", "get", "got", "need", "want", "please", "list", "item", "also", "new", "now",
    };

    [GeneratedRegex(@"\b(cancel\w*|called? (it |that |this )?off|call\w* .{0,30}\boff|never ?mind|scrap|drop(ped|ping)?|delet\w+|remov\w+|clear\w*|wipe|erase|ditch\w*|toss|skip\w*|forget|scratch|cross\w*|rid of|take .{0,40}\boff|no longer|any ?more|not (going|doing|happening|needed)|isn't happening|(don't|do not|dont) (need|want|have to)|(won't|wont|will not) (need|be|go|do|make)|fell through|stop\w*|quit\w*)\b", RegexOptions.IgnoreCase)]
    private static partial Regex TakesAwayWords();

    [GeneratedRegex(@"\b(all|everything|every|both|whole|rest|them|those|these)\b", RegexOptions.IgnoreCase)]
    private static partial Regex ManyWords();

    /// <summary>"Got everything except eggs" says the rest of a list is done with, though it names none of it.</summary>
    [GeneratedRegex(@"\b(got|gotten|bought|grabbed|packed|picked up|found|have|done with|finished)\b.{0,20}\b(all|everything|every|both|rest|whole)\b", RegexOptions.IgnoreCase)]
    private static partial Regex GotManyWords();

    [GeneratedRegex(@"\d|\b(zero|nothing|empty|broke|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\w+teen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|grand)\b", RegexOptions.IgnoreCase)]
    private static partial Regex NumberWords();

    /// <summary>Whether the note has an amount in it, in figures or words.</summary>
    public static bool HasNumber(string note) => NumberWords().IsMatch(note);

    /// <summary>Whether <paramref name="note"/> asks for something to go.</summary>
    public static bool TakesAway(string note) => TakesAwayWords().IsMatch(Plain(note));

    /// <summary>Whether the note has a word that tells of <paramref name="title"/>, as "dentist's" does of "Dentist appointment".</summary>
    public static bool Names(string note, string? title)
    {
        var said = Words(note);
        var words = Words(title ?? "");
        var telling = words.Where(word => word.Length > 2 && !Common.Contains(word)).ToList();
        return (telling.Count > 0 ? telling : words).Any(word => said.Any(one => Same(word, one)));
    }

    /// <summary>Whether the note asks for this item to be cancelled.</summary>
    public static bool ToCancel(string note, StoredItem item, AssistantContext context)
    {
        if (Names(note, item.Title) || AnswersAbout(note, ItemRef.Format(item), item.Title, context))
        {
            return true;
        }

        return TakesAway(note) && (ManyWords().IsMatch(note) || !NamesAny(note, context));
    }

    /// <summary>
    /// Whether the note asks for this op. Only ones that take something away are looked at: a whole list, things on one,
    /// a bill, a savings goal or work hours.
    /// </summary>
    public static bool ToRun(string note, AssistantOp op, AssistantContext context)
    {
        if (op.Kind is not (AssistantOpKind.ListDelete or AssistantOpKind.ListRemove or AssistantOpKind.BillRemove or AssistantOpKind.SavingsGoalClear or AssistantOpKind.WorkHoursRemove))
        {
            return true;
        }

        var about = op.Kind switch
        {
            AssistantOpKind.SavingsGoalClear => "savings goal",
            AssistantOpKind.WorkHoursRemove => "work hours shift job",
            _ => null,
        };
        return Names(note, op.Name)
            || (about is not null && Names(note, about))
            || (op.Entries ?? []).Any(entry => Names(note, entry))
            || AnswersAbout(note, null, op.Name, context)
            || (op.Kind == AssistantOpKind.ListRemove && GotManyWords().IsMatch(note))
            || (TakesAway(note) && !NamesAny(note, context));
    }

    /// <summary>What an op that wasn't asked for would have taken away, in words that follow "I left".</summary>
    public static string Named(AssistantOp op) => op.Kind switch
    {
        AssistantOpKind.ListRemove when op.Entries is [var only] => $"{only} on {op.Name}",
        AssistantOpKind.ListRemove when op.Entries is [var first, ..] => $"{first} and {op.Entries.Count - 1} more on {op.Name}",
        AssistantOpKind.BillRemove => $"the {op.Name} bill",
        AssistantOpKind.SavingsGoalClear => "your savings goal",
        AssistantOpKind.WorkHoursRemove => "your work hours",
        _ => $"the {op.Name} list",
    };

    /// <summary>A balance is only ever set to an amount that was typed.</summary>
    public static bool ToRun(string note, BudgetOp op) => op.Kind != BudgetOpKind.SetBalance || HasNumber(note);

    private static bool NamesAny(string note, AssistantContext context) => context.OpenItems.Any(item => Names(note, item.Title));

    /// <summary>Whether the note is a short reply to a question the last answer asked about this.</summary>
    private static bool AnswersAbout(string note, string? itemRef, string? title, AssistantContext context) =>
        context.Conversation is [.., { } last]
        && last.Reply.Contains('?')
        && Words(note).Count <= ReplyWords
        && ((itemRef is not null && last.Refs.Contains(itemRef)) || Names(last.Reply, title));

    private static bool Same(string word, string said) =>
        word.Equals(said, StringComparison.OrdinalIgnoreCase)
        || (Math.Min(word.Length, said.Length) >= 4 && (word.StartsWith(said, StringComparison.OrdinalIgnoreCase) || said.StartsWith(word, StringComparison.OrdinalIgnoreCase)))
        || (Math.Min(word.Length, said.Length) == 3 && (word + "s").Equals(said, StringComparison.OrdinalIgnoreCase) || (said + "s").Equals(word, StringComparison.OrdinalIgnoreCase));

    private static List<string> Words(string text) =>
        WordPattern().Matches(Plain(text)).Select(match => match.Value.EndsWith("'s", StringComparison.OrdinalIgnoreCase) ? match.Value[..^2] : match.Value).ToList();

    private static string Plain(string text) => text.Replace('’', '\'');

    [GeneratedRegex(@"[\p{L}\p{N}]+('[\p{L}]+)?")]
    private static partial Regex WordPattern();
}
