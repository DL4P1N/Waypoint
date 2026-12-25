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

    [GeneratedRegex(@"\b(cancel\w*|called? (it |that |this )?off|call\w* .{0,30}\boff|never ?mind|scrap|drop(ped|ping)?|delet\w+|remov\w+|clear\w*|wipe|erase|ditch\w*|toss|skip\w*|forget|scratch|cross\w*|rid of|take .{0,40}\boff|no longer|any ?more|not (going|doing|happening|needed)|isn't happening|(don't|do not|dont) (need|want|have to)|(won't|wont|will not) (need|be|go|do|make)|fell through|stop\w*|quit\w*)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex TakesAwayWords();

    [GeneratedRegex(@"\b(all|everything|every|both|whole|rest|them|those|these)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex ManyWords();

    /// <summary>"Got everything except eggs" says the rest of a list is done with, though it names none of it.</summary>
    [GeneratedRegex(@"\b(got|gotten|bought|grabbed|packed|picked up|found|have(?!\s+to\b)|done with|finished)\b.{0,20}\b(all|everything|every|both|rest|whole)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex GotManyWords();

    [GeneratedRegex(@"\d|\b(zero|nothing|empty|broke|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|\w+teen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|grand)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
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
    /// The part of an op the note asks for, and the part it doesn't, either of them null when there's none. Of things
    /// taken off a list, each has to be named itself, or the note has to mean them all, since a note about one of them
    /// says nothing of the others. <paramref name="onList"/> is what's on the op's list now.
    /// </summary>
    public static (AssistantOp? Run, AssistantOp? Left) Split(string note, AssistantOp op, AssistantContext context, IReadOnlyList<string> onList)
    {
        if (op.Kind != AssistantOpKind.ListRemove || op.Entries is not { Count: > 0 } entries)
        {
            var asked = op.Kind == AssistantOpKind.ListDelete ? ToDelete(note, op.Name, context, onList) : ToRun(note, op, context);
            return asked ? (op, null) : (null, op);
        }

        // Each is looked for by part of its text, so it goes by the thing that finds. One that finds several goes first:
        // once the others were gone, it would find the one that's left.
        var found = entries.Select(entry => (Text: entry, Only: OnlyMatch(entry, onList))).OrderBy(entry => entry.Only is not null).Select(entry => entry.Only ?? entry.Text).ToList();
        var known = onList.Concat(found).Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        var (said, kept, refuses) = WithoutKept(note);
        var wanted = NamedIn(said, known, op.Name);
        if (wanted.Count == 0 && !refuses && Reply(note, context) is { } question)
        {
            wanted = NamedIn(question, known, op.Name);
            if (wanted.Count == 0 && Names(question, op.Name))
            {
                return (op, null);
            }
        }

        if (MeansAll(said, op.Name, wanted.Count > 0, context))
        {
            wanted = known.ToHashSet(StringComparer.OrdinalIgnoreCase);
        }

        wanted.ExceptWith(NamedIn(kept, known, op.Name));
        var run = found.Where(wanted.Contains).ToList();
        var left = found.Where(entry => !wanted.Contains(entry)).ToList();
        return (run.Count == 0 ? null : op with { Entries = run }, left.Count == 0 ? null : op with { Entries = left });
    }

    /// <summary>
    /// Whether the note asks for the whole list to go. Naming a thing on it doesn't, nor does saying what to keep, nor
    /// naming the list only to add to it or see it.
    /// </summary>
    private static bool ToDelete(string note, string? list, AssistantContext context, IReadOnlyList<string> onList)
    {
        var (said, kept, _) = WithoutKept(note);

        // "Don't delete the grocery list, delete the packing list" only keeps the other one.
        var keepsAnother = !Names(kept, list) && NamedIn(kept, onList, list).Count == 0 && (context.Lists ?? []).Any(other => Names(kept, other));
        if ((kept.Length > 0 && !keepsAnother) || (NamedIn(said, onList, list).Count > 0 && !WholeWords().IsMatch(said)))
        {
            return false;
        }

        return Clauses(said).Any(clause => Names(clause, list) && !UsesList().IsMatch(clause))
            || AnswersAbout(note, null, list, context)
            || (TakesAway(said) && !NamesAny(said, context) && !Names(said, list));
    }

    /// <summary>
    /// Whether the note means everything on <paramref name="list"/>: "clear the list", "got everything", "take the rest
    /// off". A note that also names something on it (<paramref name="namesSome"/>) has to say so outright.
    /// </summary>
    private static bool MeansAll(string note, string? list, bool namesSome, AssistantContext context)
    {
        if (!Names(note, list) && (context.Lists ?? []).Any(other => Names(note, other)))
        {
            return false;
        }

        // "I have everything I need for class" is only about a list when it says so.
        var isAboutThings = !EverythingNeeded().IsMatch(note) || Names(note, list) || ListWord().IsMatch(note);
        if (isAboutThings && GotManyWords().IsMatch(note) && !NotGot().IsMatch(note))
        {
            return !namesSome || WholeWords().IsMatch(note);
        }

        if (namesSome)
        {
            return TakesAway(note) && WholeWords().IsMatch(note);
        }

        // "The packing list is old, delete it" names the list beside the words that take it away.
        var aboutList = Names(note, list);
        return Clauses(note).Any(clause => (TakesAway(clause) || Empties().IsMatch(clause)) && (Names(clause, list) || ListWord().IsMatch(clause) || (aboutList && ItWord().IsMatch(clause))))
            || (TakesAway(note) && !aboutList && !NamesAny(note, context));
    }

    /// <summary>
    /// The entries a text names. One that shares only a word with another named in full isn't meant: "got the oat milk"
    /// is not about almond milk. Nor does the list's own name tell of an entry, as "the grocery list" doesn't of grocery bags.
    /// </summary>
    private static HashSet<string> NamedIn(string text, IReadOnlyList<string> entries, string? list)
    {
        var said = Words(text);
        var listWords = Words(list ?? "");
        var matches = entries.Select(entry =>
        {
            var words = Words(entry);
            var telling = words.Where(word => word.Length > 2 && !Common.Contains(word)).ToList();
            var own = telling.Where(word => !listWords.Any(one => Same(word, one))).ToList();
            telling = own.Count > 0 ? own : telling.Count > 0 ? telling : words;
            return (Entry: entry, Said: said.Where(one => telling.Any(word => Same(word, one))).ToHashSet(StringComparer.OrdinalIgnoreCase),
                Full: telling.Count > 0 && telling.All(word => said.Any(one => Same(word, one))));
        }).Where(match => match.Said.Count > 0).ToList();
        return matches.Where(match => match.Full || !matches.Any(other => other.Full && match.Said.IsSubsetOf(other.Said)))
            .Select(match => match.Entry).ToHashSet(StringComparer.OrdinalIgnoreCase);
    }

    /// <summary>The one thing on the list a text finds, the same as when it's taken off: an exact match first, or else the only one holding it.</summary>
    private static string? OnlyMatch(string text, IReadOnlyList<string> onList)
    {
        var holding = onList.Where(entry => entry.Contains(text.Trim(), StringComparison.OrdinalIgnoreCase)).ToList();
        var exact = holding.Where(entry => entry.Trim().Equals(text.Trim(), StringComparison.OrdinalIgnoreCase)).ToList();
        return exact.Count == 1 ? exact[0] : exact.Count == 0 && holding.Count == 1 ? holding[0] : null;
    }

    /// <summary>
    /// The note without what it says to keep, and what that is: "got everything" and "eggs" of "got everything except
    /// eggs", or "got the socks" and "don't take the hat off". Refuses is whether it says not to, or not yet.
    /// </summary>
    private static (string Said, string Kept, bool Refuses) WithoutKept(string note)
    {
        var text = Plain(note);
        var rest = KeepWords().Replace(text, " ");
        var refused = RefusedWords().Matches(rest).Select(match => match.Value).ToList();
        var kept = KeepWords().Matches(text).Select(match => match.Groups["kept"].Value).Concat(refused);
        return (RefusedWords().Replace(rest, " "), string.Join(' ', kept), refused.Count > 0);
    }

    private static IEnumerable<string> Clauses(string note) => ClauseBreak().Split(Plain(note)).Where(clause => clause.Length > 0);

    [GeneratedRegex(@"(?:\b(?:except(?:\s+for)?|besides|apart\s+from|aside\s+from|other\s+than|but\s+(?:not|no|forgot|still\s+need|didn't\s+(?:get|find)|couldn't\s+(?:get|find)))|(?<=\b(?:all|everything|every|both|rest|whole|it|them|list)\b[^,.;!?\n]{0,20})\bbut)\b(?<kept>[^.;!?\n]*)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex KeepWords();

    /// <summary>"Don't clear", "never delete" and "I'm not removing", but not "why don't you clear" or "can't you clear", which ask for it.</summary>
    private const string NotTaking = @"(?<!\bwhy\s+)\b(?:(?:can'?t|won'?t|wouldn'?t)(?!\s+you\b)|don'?t|do\s+not|never|not|didn'?t|haven'?t|hasn'?t|shouldn'?t|cannot|without|instead\s+of|rather\s+than)\s+"
        + @"(?:(?:(?:need|have)\s+to|want|you|me|us|it|to|please|ever|dare|just|yet|actually|let|anyone|go|and|mean|think|sure|ready|if|whether|we|i|should|be|been)\s+){0,6}"
        + @"(?:(?:clear|delet|remov|eras|wip|cross|drop|toss|scrap|ditch|scratch|empt|trash|cancel|touch|check|tick|throw|get(?:ting)?\s+rid)\w*|(?:take|taking|taken|took)\b(?=[^.,;!?\n]{0,60}\b(?:off|out|away)\b))";

    /// <summary>"Didn't get", "couldn't find" and "don't have", but not "don't have to get", which is done with it.</summary>
    private const string NotGotten = @"\b(?:didn'?t|did\s+not|haven'?t|have\s+not|hasn'?t|couldn'?t|could\s+not|can'?t|cannot|never|(?<!\bdo\s+)not)\s+(?:(?:even|yet|actually|really|quite|ever|been|(?:able|managed?)\s+to)\s+){0,3}"
        + @"(?:get|got|gotten|find|found|buy|bought|pack|packed|grab|grabbed|pick|picked|see|have(?!\s+to\b))\b|\b(?:don'?t|do\s+not)\s+have\b(?!\s+to\b)";

    /// <summary>"Keep the hat", "still need the hat", "put the hat back", "don't forget the hat", "they were out of hats".</summary>
    private const string Keeping = @"(?<!(?:n't|\bdont|\bnot|\bnever|\blonger)\s[^.,;!?\n]{0,20})(?:\bkeep(?:ing)?\b(?!\s+reminding)|(?<!\bi\s+)\b(?:leave|leaving)\s+(?:the|my|a|it|them|that|those|this|these|all|everything|some|both|our)\b|\bstill\s+(?:need|want|missing|have\s+to\s+(?:get|buy|pack|find))\b|\bput(?:ting)?\b[^.,;!?\n]{0,40}\bback\b)"
        + @"|\b(?:don'?t|do\s+not|never)\s+forget\b(?!\s+to\s+(?!(?:get|buy|pack|bring|grab)\b))|(?:\b(?:was|were|is|are|all|sold|ran)|'s|'re)\s+out\s+of\b|(?<=[,.;]\s*(?:and\s+)?)not\s+(?:the|my|any|all)\b";

    /// <summary>"Don't" and "not yet" alone, as an answer.</summary>
    private const string JustNo = @"(?:(?<!\b(?:i|we)\s+)\b(?:don'?t|do\s+not)|\b(?:didn'?t|haven'?t|not\s+yet))(?=\s*(?:$|[.,;!?]))|\b(?:don'?t|do\s+not)\s+do\s+(?:that|it|this)\b";

    /// <summary>
    /// What a note says not to take away, or not to have yet, up to where it goes on to something else: "don't take the
    /// socks or the hat off" of "don't take the socks or the hat off, I got the milk".
    /// </summary>
    [GeneratedRegex(@"(?:" + NotTaking + "|" + NotGotten + "|" + Keeping + "|" + JustNo + @")[^.;!?\n]*?(?=[.;!?\n]|$|\bbut\b|(?:,|\b(?:and|then|so)\b)\s*(?:and|then|so|also|just|only|please|now|instead|i|i've|i'm|we|we've|got|bought|grabbed|packed|picked|found|take|clear|delete|remove|cross|check|drop|empty|erase|add)\b)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex RefusedWords();

    [GeneratedRegex(@"\bhave\b[^.,;!?\n]{0,20}\beverything\s+(?:that\s+)?(?:i|we|you|they|he|she)\s+(?:\w+\s+)?needs?\b|\beverything\s+(?:that\s+)?(?:i|we|you|they|he|she)\s+(?:\w+\s+)?need(?:ed|s)?\s+(?:for|to)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex EverythingNeeded();

    [GeneratedRegex(@"[,.;!?\n]+|\b(?:and|then|but|so)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex ClauseBreak();

    /// <summary>Words for all there is, which "all the socks" and "both of them" aren't.</summary>
    [GeneratedRegex(@"\b(everything|every\s+(?:thing|item|one)|the\s+(?:rest|others?|whole|entire)|all\s+(?:of\s+(?:it|them|those|these)|(?:the\s+)?(?:items|things|stuff)|that's\s+(?:left|on))|it\s+all|them\s+all)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex WholeWords();

    [GeneratedRegex(@"\b(empty|empties|emptied|trash|bin|done\s+with|finished|start\s+over)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Empties();

    [GeneratedRegex(@"\b(?:haven't|hasn't|didn't|don't|not|never|couldn't)\s+(?:\w+\s+)?(?:got|gotten|get|bought|grabbed|packed|picked|found|have)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex NotGot();

    [GeneratedRegex(@"\blist\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex ListWord();

    [GeneratedRegex(@"\b(?:it|that|this|them|those|these)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex ItWord();

    [GeneratedRegex(@"\b(?:add|put|show|read|open|see|start|what's|what|which|need)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex UsesList();

    /// <summary>
    /// Whether the note asks for this op. Only ones that take something away are looked at: a bill, a savings goal or
    /// work hours. Lists are looked at thing by thing (<see cref="Split"/>).
    /// </summary>
    private static bool ToRun(string note, AssistantOp op, AssistantContext context)
    {
        if (op.Kind is not (AssistantOpKind.BillRemove or AssistantOpKind.SavingsGoalClear or AssistantOpKind.WorkHoursRemove))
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
        Reply(note, context) is not null
        && context.Conversation is [.., { } last]
        && ((itemRef is not null && last.Refs.Contains(itemRef)) || Names(last.Reply, title));

    /// <summary>The question the note is a short reply to, or null when it isn't one.</summary>
    private static string? Reply(string note, AssistantContext context) =>
        context.Conversation is [.., { } last] && last.Reply.Contains('?') && Words(note).Count <= ReplyWords ? last.Reply : null;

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
