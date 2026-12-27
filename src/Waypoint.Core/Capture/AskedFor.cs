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
        var titles = context.OpenItems.Select(open => open.Title).Append(item.Title).Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        var (said, spared, refuses) = WithoutSpared(note, titles);
        var (anyway, asking) = CancelledAnyway(note, titles);
        if (anyway.Contains(item.Title))
        {
            return true;
        }

        if (Spares(said, spared, item.Title, titles))
        {
            return false;
        }

        // That "cancel it" was about the one it named, so it asks for nothing else.
        said = asking is null ? said : said.Replace(asking, " ", StringComparison.Ordinal);
        if (Names(said, item.Title) || (!refuses && AnswersAbout(note, ItemRef.Format(item), item.Title, context)))
        {
            return true;
        }

        // "Don't cancel the dentist, cancel it later": "it" is the dentist, which stays for now, so nothing else goes.
        // Something not named is only cancelled when the note names nothing at all, or means everything.
        var refersToSpared = ItWord().IsMatch(said) && NamesAny(spared, context);
        return TakesAway(said) && (ManyWords().IsMatch(said) || (!NamesAny(said, context) && !refersToSpared));
    }

    /// <summary>
    /// What a note asks to cancel though it first says it isn't cancelled, which only tells how things stand: "I haven't
    /// cancelled the dentist yet, please cancel it". Asking is the "cancel it" that does the asking. Nothing when
    /// something else is named in between, or the asking is itself a "don't".
    /// </summary>
    private static (HashSet<string> Names, string? Asking) CancelledAnyway(string note, IReadOnlyList<string> titles)
    {
        var about = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var clause in Clauses(note))
        {
            var named = NamedIn(clause, titles, null);
            if (NotCancelledYet().IsMatch(clause))
            {
                about = named;
            }
            else if (named.Count > 0)
            {
                about = [];
            }
            else if (about.Count > 0 && CancelIt().IsMatch(clause) && !SparedWords().IsMatch(clause))
            {
                return (about, clause);
            }
        }

        return ([], null);
    }

    /// <summary>"Haven't cancelled", "didn't cancel" and "hasn't been canceled": how things stand, not a wish to keep it.</summary>
    [GeneratedRegex(@"\b(?:haven'?t|have\s+not|hasn'?t|has\s+not|didn'?t|did\s+not|never|not)\s+(?:(?:yet|actually|even|really|ever|been)\s+){0,2}cancel(?:l?ed)?\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex NotCancelledYet();

    /// <summary>A clause that tells Waypoint to cancel the thing just spoken of.</summary>
    [GeneratedRegex(@"^\W*(?:(?:please|just|now|also|(?:can|could|would|will)\s+you|you\s+can|go\s+ahead(?:\s+and)?|i\s+want\s+to|i\s+need\s+to|i'd\s+like\s+to|let's)\s+){0,4}cancel\s+(?:it|that|this|them|those)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex CancelIt();

    /// <summary>
    /// Whether what a note says to keep is about <paramref name="title"/>. "Don't cancel the gym appointment, cancel the
    /// dentist appointment" has a word of the dentist's in what it keeps, but says more of it in what it doesn't.
    /// </summary>
    private static bool Spares(string said, string spared, string title, IReadOnlyList<string> titles) =>
        NamedIn(spared, titles, null).Contains(title) && WordsOf(title, spared) >= WordsOf(title, said);

    /// <summary>How many of the words that tell of a title a text has.</summary>
    private static int WordsOf(string title, string text)
    {
        var said = Words(text);
        return Words(title).Count(word => word.Length > 2 && !Common.Contains(word) && said.Any(one => Same(word, one)));
    }

    /// <summary>
    /// The note without what it says not to cancel, and what that is: "cancel the gym" and "don't cancel the dentist".
    /// When that only says "it", as "the dentist is back on, don't cancel it" does, the part before it that names one of
    /// <paramref name="names"/> goes with it. Refuses is whether it says not to at all.
    /// </summary>
    private static (string Said, string Spared, bool Refuses) WithoutSpared(string note, IReadOnlyList<string> names)
    {
        var text = Plain(note);
        var spared = KeepWords().Matches(text).Select(match => match.Groups["kept"].Value).ToList();
        var said = KeepWords().Replace(text, " ");
        var refuses = false;
        while (SparedWords().Match(said) is { Success: true } match)
        {
            refuses = true;
            spared.Add(match.Value);
            var before = said[..match.Index];
            var after = said[(match.Index + match.Length)..];
            if (!names.Any(name => Names(match.Value, name)) && (ItWord().IsMatch(match.Value) || SparesNothingNamed().IsMatch(match.Value))
                && Clauses(before).LastOrDefault(clause => names.Any(name => Names(clause, name))) is { } about)
            {
                spared.Add(about);
                before = before.Remove(before.LastIndexOf(about, StringComparison.Ordinal), about.Length);
            }

            said = $"{before} . {after}";
        }

        return (said, string.Join(" . ", spared), refuses);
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
        (var anyway, said) = AskedAnyway(note, said, known, op.Name);
        var wanted = NamedIn(said, known, op.Name);
        wanted.UnionWith(anyway);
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

        wanted.ExceptWith(NamedIn(kept, known, op.Name).Except(anyway));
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

    /// <summary>
    /// What a note asks to take off though it also says it wasn't found or got, which was only the reason: "the store was
    /// out of eggs, remove eggs", or "I couldn't find the eggs so take them off". Said is what's left of
    /// <paramref name="said"/> without the words that mean only those.
    /// </summary>
    private static (HashSet<string> Names, string Said) AskedAnyway(string note, string said, IReadOnlyList<string> known, string? list)
    {
        var anyway = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var text = KeepWords().Replace(Plain(note), " ");
        var firmlyKept = KeepWords().Matches(Plain(note)).Select(match => match.Groups["kept"].Value).ToList();

        // The last thing said to be missing, which "it" means unless something else on the list was named since.
        var missing = "";
        var from = 0;
        foreach (var match in RefusedWords().Matches(text).Append(null))
        {
            foreach (var clause in Clauses(text[from..(match?.Index ?? text.Length)]))
            {
                var named = NamedIn(clause, known, list);
                if (TakesOff().IsMatch(clause) && !WholeWords().IsMatch(clause))
                {
                    if (named.Count == 0 && missing.Length > 0 && MeansThing().IsMatch(clause))
                    {
                        anyway.UnionWith(NamedIn(missing, known, list));
                        said = said.Replace(clause, " ", StringComparison.Ordinal);
                    }

                    // "Couldn't find the oat milk, remove the milk" says more of the oat milk in what's missing.
                    anyway.UnionWith(named.Where(entry => WordsOf(entry, clause) >= WordsOf(entry, missing)));
                }

                missing = named.Count > 0 ? "" : missing;
            }

            if (match is not null)
            {
                from = match.Index + match.Length;
                if (!IsMissing().IsMatch(match.Value))
                {
                    firmlyKept.Add(match.Value);
                    missing = NamedIn(match.Value, known, list).Count > 0 ? "" : missing;
                }
                else if (NamedIn(match.Value, known, list).Count > 0)
                {
                    missing = match.Value;
                }
            }
        }

        anyway.ExceptWith(NamedIn(string.Join(" . ", firmlyKept), known, list));
        return (anyway, said);
    }

    private static IEnumerable<string> Clauses(string note) => ClauseBreak().Split(Plain(note)).Where(clause => clause.Length > 0);

    [GeneratedRegex(@"(?:\b(?:except(?:\s+for)?|besides|apart\s+from|aside\s+from|other\s+than|but\s+(?:not|no|forgot|still\s+need))|(?<=\b(?:all|everything|every|both|rest|whole|it|them|list)\b[^,.;!?\n]{0,20})\bbut(?!\s+(?:i\s+)?(?:didn't|couldn't)\s+(?:get|find)\b))\b(?<kept>[^.;!?\n]*)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex KeepWords();

    /// <summary>"Don't clear", "never delete" and "I'm not removing", but not "why don't you clear" or "can't you clear", which ask for it.</summary>
    private const string NotTaking = Not
        + @"(?:(?:clear|delet|remov|eras|wip|cross|drop|toss|scrap|ditch|scratch|empt|trash|cancel|touch|check|tick|throw|get(?:ting)?\s+rid)\w*|(?:take|taking|taken|took)\b(?=[^.,;!?\n]{0,60}\b(?:off|out|away)\b))";

    /// <summary>The start of a "don't", up to the word for what not to do.</summary>
    private const string Not = @"(?<!\bwhy\s+)\b(?:(?:can'?t|won'?t|wouldn'?t)(?!\s+you\b)|don'?t|do\s+not|never|not|didn'?t|haven'?t|hasn'?t|isn'?t|shouldn'?t|cannot|without|instead\s+of|rather\s+than)\s+"
        + @"(?:(?:(?:need|have)\s+to|want|you|me|us|it|to|please|ever|dare|just|yet|actually|let|anyone|go|going|gonna|planning|and|mean|think|sure|ready|if|whether|we|i|should|be|been|being)\s+){0,6}";

    /// <summary>
    /// "Don't cancel", "I'm not skipping" and "keep", said of something with a day or a bill, which has fewer ways to be
    /// kept than a thing on a list: "I don't have the dentist tomorrow" isn't one.
    /// </summary>
    private const string NotCancelling = Not
        + @"(?:(?:cancel|delet|remov|clear|eras|wip|toss|scrap|ditch|scratch|trash|skip|stop|quit|get(?:ting)?\s+rid)\w*|drop\w*(?!\s+(?:by|in|off)\b)|(?:take|taking|taken|took|call|calling|called)\b(?=[^.,;!?\n]{0,60}\boff\b))"
        + @"|(?<!(?:n't|\bdont|\bcant|\bnot|\bnever|\blonger|\bunable)\s[^.,;!?\n]{0,20})\bkeep(?:ing)?\b(?!\s+\w+ing\b)|\bleave\b(?=[^.,;!?\n]{0,40}\b(?:alone|on|in|as\s+is)\b)|" + JustNo;

    [GeneratedRegex(@"(?:" + NotCancelling + ")" + RefusedEnd, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex SparedWords();

    /// <summary>A "don't cancel" that ends there, as in "the dentist is not cancelled".</summary>
    [GeneratedRegex(@"^(?:" + NotCancelling + @")\s*(?:yet|please|now|anymore|after\s+all)?\s*$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex SparesNothingNamed();

    /// <summary>"Didn't get", "couldn't find" and "don't have", but not "don't have to get", which is done with it.</summary>
    private const string NotGotten = @"\b(?:didn'?t|did\s+not|haven'?t|have\s+not|hasn'?t|couldn'?t|could\s+not|can'?t|cannot|never|(?<!\bdo\s+)not)\s+(?:(?:even|yet|actually|really|quite|ever|been|(?:able|managed?)\s+to)\s+){0,3}"
        + @"(?:get|got|gotten|find|found|buy|bought|pack|packed|grab|grabbed|pick|picked|see|have(?!\s+to\b))\b|\b(?:don'?t|do\s+not)\s+have\b(?!\s+to\b)";

    private const string OutOf = @"(?:\b(?:was|were|is|are|all|sold|ran)|'s|'re)\s+out\s+of\b";

    /// <summary>Words for not having found or got something, which may be why it should come off.</summary>
    [GeneratedRegex("^(?:" + NotGotten + "|" + OutOf + ")", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex IsMissing();

    /// <summary>A clause that tells Waypoint to take something off, not one that only has such a word: "stop by the store".</summary>
    [GeneratedRegex(@"^\W*(?:(?:please|just|now|also|(?:can|could|would|will)\s+you|you\s+can|go\s+ahead(?:\s+and)?|(?:i|we)(?:'d\s+like|\s+want|\s+should)(?:\s+you)?|let's|to)\s+){0,4}"
        + @"(?:(?:remove|delete|scratch|scrap|ditch|toss|skip|forget(?:\s+about)?|never\s*mind|get\s+rid\s+of)\b|drop\b(?!\s+(?:by|in|off)\b)|(?:take|cross|check|get)\b.*\boff\b|(?:i|we)\s+(?:no\s+longer\s+(?:need|want)|(?:don't|do\s+not)\s+(?:need|want)\b.*\bany\s?more)\b)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex TakesOff();

    [GeneratedRegex(@"\b(?:it|that|them|those|these)\b(?!\s+(?:\w+\s+)?list\b)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex MeansThing();

    /// <summary>"Keep the hat", "still need the hat", "put the hat back", "don't forget the hat", "they were out of hats".</summary>
    private const string Keeping = @"(?<!(?:n't|\bdont|\bnot|\bnever|\blonger)\s[^.,;!?\n]{0,20})(?:\bkeep(?:ing)?\b(?!\s+reminding)|(?<!\bi\s+)\b(?:leave|leaving)\s+(?:the|my|a|it|them|that|those|this|these|all|everything|some|both|our)\b|\bstill\s+(?:need|want|missing|have\s+to\s+(?:get|buy|pack|find))\b|\bput(?:ting)?\b[^.,;!?\n]{0,40}\bback\b)"
        + @"|\b(?:don'?t|do\s+not|never)\s+forget\b(?!\s+to\s+(?!(?:get|buy|pack|bring|grab)\b))|" + OutOf + @"|(?<=[,.;]\s*(?:and\s+)?)not\s+(?:the|my|any|all)\b";

    /// <summary>"Don't" and "not yet" alone, as an answer.</summary>
    private const string JustNo = @"(?:(?<!\b(?:i|we)\s+)\b(?:don'?t|do\s+not)|\b(?:didn'?t|haven'?t|not\s+yet))(?=\s*(?:$|[.,;!?]))|\b(?:don'?t|do\s+not)\s+do\s+(?:that|it|this)\b";

    /// <summary>The rest of what's refused, up to where the note goes on to something else.</summary>
    private const string RefusedEnd = @"[^.;!?\n]*?(?=[.;!?\n]|$|\bbut\b|(?:,|\b(?:and|then|so)\b)\s*(?:and|then|so|also|just|only|please|now|instead|i|i've|i'm|we|we've|got|bought|grabbed|packed|picked|found|take|clear|delete|remove|cancel|skip|scrap|cross|check|drop|empty|erase|add)\b|(?:,|\b(?:then|so)\b)\s*(?:forget|never\s*mind|ditch|toss|scratch|get\s+rid)\b)";

    /// <summary>
    /// What a note says not to take away, or not to have yet, up to where it goes on to something else: "don't take the
    /// socks or the hat off" of "don't take the socks or the hat off, I got the milk".
    /// </summary>
    [GeneratedRegex(@"(?:" + NotTaking + "|" + NotGotten + "|" + Keeping + "|" + JustNo + ")" + RefusedEnd, RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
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

        // The days say more than "shift" does: "don't remove friday's shift, remove saturday's".
        var days = (op.Entries ?? []).Where(entry => Names(note, entry)).ToList();
        var names = days.Count > 0 ? days : new[] { op.Name, about }.OfType<string>().Where(name => name.Length > 0).ToList();
        var (said, spared, refuses) = WithoutSpared(note, names);
        if (names.Any(name => Spares(said, spared, name, names)))
        {
            return false;
        }

        return names.Any(name => Names(said, name))
            || (!refuses && AnswersAbout(note, null, op.Name, context))
            || (TakesAway(said) && !NamesAny(said, context));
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
