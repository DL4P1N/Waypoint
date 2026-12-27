using System.Globalization;
using System.Text.RegularExpressions;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Capture;

public enum LocalReadingKind
{
    /// <summary>One item to add.</summary>
    Item,

    /// <summary>Something said to be done. Words is what.</summary>
    Done,

    /// <summary>Something to look up. Words is what to look for.</summary>
    Question,
}

/// <summary>
/// What a line typed with AI off means. Item is what to add: the thing itself, or for the other kinds, what's kept when
/// nothing was found to finish or show. It's null only for text that's plainly a question, so nothing else typed can be
/// lost. Hint says what the parser couldn't read.
/// </summary>
public sealed record LocalReading(LocalReadingKind Kind, SortedItem? Item, string? Words = null, string? Hint = null);

/// <summary>
/// A question about the user's own budget figures. IsAfford is whether something can be bought, for Cents, which is null
/// when no price was given, on Card if one was named. Otherwise it's about what there is.
/// </summary>
public sealed record FigureQuestion(bool IsAfford, long? Cents = null, string? Card = null);

/// <summary>A line that goes on a list: which one, and what to put on it.</summary>
public sealed record ListAddRequest(string List, IReadOnlyList<string> Entries);

/// <summary>Something wanted for a price, for the wait list.</summary>
public sealed record WantRequest(string Name, long Cents);

/// <summary>
/// The PC's own rules on top of <see cref="LocalCaptureParser"/>, which stays the same as the phone's
/// (docs/design/ai-plan.md sections 5 and 6): money spent, shopping, "note:", "done ..." and questions. Its cases are in
/// tests/vectors/quick-capture-pc.json.
/// </summary>
public static partial class LocalCaptureExtras
{
    /// <summary>Reads a line as of when it was written, so "tomorrow" in one read late is still the day after that.</summary>
    public static LocalReading Read(string typed, DateTime writtenAt)
    {
        var text = typed.Trim();
        if ((ReadNote(text) ?? ReadExpense(text, writtenAt)) is { } certain)
        {
            return new LocalReading(LocalReadingKind.Item, certain);
        }

        var (item, hint) = ReadItem(text, writtenAt);
        if (!IsLine(text))
        {
            return new LocalReading(LocalReadingKind.Item, item, Hint: hint);
        }

        // "What to pack: socks" and "Dentist tomorrow at 3?" only look like questions, so they're kept if nothing's found.
        if (text.EndsWith('?') || QuestionWord().IsMatch(text))
        {
            var plainly = PlainQuestion().IsMatch(text) || (text.EndsWith('?') && QuestionWord().IsMatch(text));
            return new LocalReading(LocalReadingKind.Question, plainly ? null : item, QuestionWords(text), hint);
        }

        return DoneWords().Match(text) is { Success: true } done
            ? new LocalReading(LocalReadingKind.Done, item, WithoutStop(done.Groups["what"].Value), hint)
            : new LocalReading(LocalReadingKind.Item, item, Hint: hint);
    }

    /// <summary>The things in a message that holds several, each with its own day or time (<see cref="OneRequest.Apart"/>), or null.</summary>
    public static IReadOnlyList<SortedItem>? ReadApart(string typed, DateTime writtenAt)
    {
        var text = typed.Trim();
        if (ReadNote(text) is not null || ReadExpense(text, writtenAt) is not null || OneRequest.Apart(text) is not { } parts)
        {
            return null;
        }

        var readings = parts.Select(part => Read(part, writtenAt)).ToList();
        return readings.All(reading => reading is { Kind: LocalReadingKind.Item, Hint: null, Item: not null }) ? readings.ConvertAll(reading => reading.Item!) : null;
    }

    /// <summary>Said when a message kept as one item may hold more than one thing, each with its own day or time.</summary>
    public const string MaybeSeveral = "This may be more than one thing. It has the first one's day and time.";

    /// <summary>
    /// The item read from a message, with the whole of it kept as the body when it may hold more than that one thing. A
    /// note's title has it all already.
    /// </summary>
    public static SortedItem WithAllWords(SortedItem item, string typed) =>
        item.Body is null && item.Kind != ItemKind.Note && !OneRequest.Is(typed, item.Title) ? item with { Body = typed.Trim() } : item;

    /// <summary>
    /// The same, for a message kept as one item. When it may hold several things that each say when
    /// (<see cref="OneRequest.FirstOfSeveral"/>), the item has the first one's own day and time, never one thing's day
    /// with another's time, and <see cref="MaybeSeveral"/> is what to say back.
    /// </summary>
    public static (SortedItem Item, string? Hint) AsOne(SortedItem item, string typed, DateTime writtenAt)
    {
        var whole = WithAllWords(item, typed);
        if (ReferenceEquals(whole, item)
            || item.Kind is ItemKind.Shopping
            || item.AmountCents is not null
            || OneRequest.FirstOfSeveral(typed.Trim()) is not { } first
            || LocalCaptureParser.Parse(first, writtenAt) is not LocalCaptureResult.Added { Capture: var own })
        {
            return (whole, null);
        }

        return (whole with { Kind = own.Kind, DueDate = own.Date, DueTime = own.Time, Recurs = own.Recurs, RepeatMinutes = own.RepeatMinutes }, MaybeSeveral);
    }

    /// <summary>
    /// "$12 lunch", "12.50 gas" or "spent 12 on lunch" as money spent the day it was written, under no category. Null for
    /// anything else, such as "$60 rent due friday", which is still to come, and an amount past <see cref="Cents.Max"/>.
    /// </summary>
    public static SortedItem? ReadExpense(string typed, DateTime writtenAt)
    {
        var text = typed.Trim();
        if (!IsLine(text) || text.EndsWith('?'))
        {
            return null;
        }

        var spent = Spent().Match(text);
        var match = spent.Success ? spent : Paid().Match(text);
        if (!match.Success
            || !Cents.TryParse(match.Groups["amount"].Value, NumberStyles.AllowThousands | NumberStyles.AllowDecimalPoint, out var dollars)
            || Cents.Of(dollars, MidpointRounding.AwayFromZero) is not { } cents
            || cents <= 0)
        {
            return null;
        }

        var what = WithoutStop(match.Groups["what"].Value);
        var today = DateOnly.FromDateTime(writtenAt);
        var read = (LocalCaptureParser.Parse(what, writtenAt) as LocalCaptureResult.Added)?.Capture;
        var isNow = read is { Kind: ItemKind.Task, Time: null, Recurs: null, RepeatMinutes: null } && (read.Date is null || read.Date == today);
        if (read is not null && !isNow && !spent.Success)
        {
            return null;
        }

        return new SortedItem(ItemKind.Expense, isNow ? read!.Title : what, today, cents, Category: BudgetMath.Uncategorized);
    }

    /// <summary>
    /// "Can I afford $65?" or "what's my checking balance?", which the PC works out from the figures themselves with no AI.
    /// Null for anything else.
    /// </summary>
    public static FigureQuestion? ReadFigureQuestion(string typed)
    {
        var text = typed.Trim();
        if (!IsLine(text))
        {
            return null;
        }

        if (Afford().Match(text) is not { Success: true } match)
        {
            return Figures().IsMatch(text) ? new FigureQuestion(false) : null;
        }

        var rest = match.Groups["rest"].Value;
        var price = Price().Match(rest);

        // Time is spent too: "can I spend 30 minutes on chem" isn't about money unless it says so.
        if (match.Groups["verb"].Value.Equals("spend", StringComparison.OrdinalIgnoreCase) && !price.Success && !MoneyWord().IsMatch(rest))
        {
            return null;
        }

        long? cents = price.Success && Cents.TryParse(price.Groups["amount"].Value, NumberStyles.AllowThousands | NumberStyles.AllowDecimalPoint, out var dollars)
            ? Cents.Of(dollars, MidpointRounding.AwayFromZero)
            : null;
        return new FigureQuestion(true, cents > 0 ? cents : null, OnCard().Match(rest) is { Success: true } card ? card.Groups["card"].Value.Trim() : null);
    }

    /// <summary>Whether the text reads as a change to <paramref name="open"/> items, which only AI can make.</summary>
    public static bool AsksToChange(string text, IEnumerable<StoredItem> open) =>
        UndoOrBreakDown().IsMatch(text.Trim())
        || (ChangeWord().Match(text.Trim()) is { Success: true } match && open.Any(item => SearchIndex.Mentions(item.Title, match.Groups["what"].Value)));

    /// <summary>
    /// Whether <paramref name="item"/>, read from this text, is surely a reminder the person wants: one asked for with
    /// "remind me", or a line with a time or a repeat that isn't about something past or said before. It has to be a short
    /// line that asks for nothing else (<see cref="OneRequest"/>), since whatever else it said would be lost.
    /// </summary>
    public static bool IsClearReminder(string typed, SortedItem item)
    {
        var text = Plain(typed);
        if (item is not { Kind: ItemKind.Reminder, DueDate: not null } || StopReminding().IsMatch(text) || !IsLine(typed.Trim()) || !OneRequest.Is(typed, item.Title))
        {
            return false;
        }

        return AsksToRemind().IsMatch(text)
            || ((item.DueTime is not null || item.Recurs is not null) && !ChangeWord().IsMatch(text) && !FollowsOnOrPast().IsMatch(text));
    }

    /// <summary>
    /// "add milk to shopping" or "add socks to my packing list", by the same rules as the phones' ListCaptureRules, with
    /// the cases in tests/vectors/list-capture.json. The list has to be Shopping or one of <paramref name="lists"/>, so
    /// "add notes to the report" is read as anything else is. Several things can be given with commas.
    /// </summary>
    public static ListAddRequest? ReadListAdd(string typed, IReadOnlyList<string> lists)
    {
        if (AddTo().Match(Spaces().Replace(typed.Trim(), " ")) is not { Success: true } match)
        {
            return null;
        }

        // The last "to" that names a list, so "add a trip to the lake map to packing" goes on Packing.
        var rest = match.Groups["rest"].Value;
        foreach (var to in ToWord().Matches(rest).Reverse())
        {
            var target = WaypointDatabase.CleanName(rest[(to.Index + to.Length)..]);
            var list = WaypointDatabase.IsShopping(target)
                ? WaypointDatabase.ShoppingList
                : lists.FirstOrDefault(name => name.Trim().Equals(target.Trim(), StringComparison.OrdinalIgnoreCase));
            var entries = rest[..to.Index].Split(',')
                .Select(entry => entry.Trim())
                .Select(entry => entry.StartsWith("and ", StringComparison.Ordinal) || entry.StartsWith("And ", StringComparison.Ordinal) ? entry[4..].Trim() : entry)
                .Where(entry => entry.Length > 0)
                .ToList();
            if (list is not null && entries.Count > 0)
            {
                return new ListAddRequest(list, entries);
            }
        }

        return null;
    }

    /// <summary>
    /// "I want headphones for $80" as a purchase to park. Money is never taken from a line that's only maybe about
    /// buying something, so it has to be exactly this shape with a "$" price at the end, and anything such as "I want to
    /// ...", "but not", or wanting to be paid is null and read as anything else is.
    /// </summary>
    public static WantRequest? ReadWant(string typed)
    {
        var text = typed.Trim();
        if (!IsLine(text)
            || Want().Match(text) is not { Success: true } match
            || !Cents.TryParse(match.Groups["amount"].Value, NumberStyles.AllowThousands | NumberStyles.AllowDecimalPoint, out var dollars)
            || Cents.Of(dollars, MidpointRounding.AwayFromZero) is not { } cents
            || cents <= 0)
        {
            return null;
        }

        var name = match.Groups["what"].Value.Trim();
        return NotAThing().IsMatch(name) || !name.Any(char.IsLetter) ? null : new WantRequest(name, cents);
    }

    /// <summary>"What do I do now?" and the like, which is about what's pressing rather than anything to look up.</summary>
    public static bool AsksWhatNext(string text) => WhatNext().IsMatch(Plain(text));

    /// <summary>The item "break down X" names, when X is exactly its title, as the row's own Break down sends it.</summary>
    public static StoredItem? BreaksDown(string text, IEnumerable<StoredItem> open) =>
        BreakDown().Match(text.Trim()) is { Success: true } match
            ? open.FirstOrDefault(item => item.Title.Equals(match.Groups["what"].Value.Trim(), StringComparison.OrdinalIgnoreCase))
            : null;

    /// <summary>
    /// The one open item <paramref name="what"/> names: the only title holding those words, with or without "the" before
    /// them. Null when none or several do. Notes and purchases can't be finished.
    /// </summary>
    public static StoredItem? FindDone(string what, IEnumerable<StoredItem> open)
    {
        var able = open.Where(item => item.Kind is not (ItemKind.Note or ItemKind.Expense)).ToList();
        var found = Holding(what);
        if (found.Count == 0 && Article().Match(what) is { Success: true } article)
        {
            found = Holding(what[article.Length..]);
        }

        return found.Count == 1 ? found[0] : null;

        List<StoredItem> Holding(string words)
        {
            var clean = Plain(words);
            if (clean.Length == 0)
            {
                return [];
            }

            // Words from their start, so "art" isn't in "start" and "lab 1" isn't "lab 10".
            var holds = new Regex($@"(?<![\p{{L}}\p{{N}}]){Regex.Escape(clean)}{(char.IsDigit(clean[^1]) ? @"(?!\d)" : "")}", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);
            return able.Where(item => holds.IsMatch(Plain(item.Title))).ToList();
        }
    }

    private static string Plain(string text) => Spaces().Replace(text.Replace('’', '\''), " ").Trim();

    private static string WithoutStop(string text) => text.Trim().TrimEnd('.', '!').TrimEnd();

    /// <summary>One short line. Anything longer may hold more than one thing, so it's only ever added, whole.</summary>
    private static bool IsLine(string text) => CaptureTitle.Shorten(text).Full is null;

    private static SortedItem? ReadNote(string text)
    {
        if (NoteLead().Match(text) is not { Success: true } match)
        {
            return null;
        }

        var (title, full) = CaptureTitle.Shorten(match.Groups["what"].Value);
        return new SortedItem(ItemKind.Note, title, null, null, Body: full);
    }

    private static (SortedItem Item, string? Hint) ReadItem(string text, DateTime writtenAt)
    {
        // Words from a voice note end with a stop, which would stay on the title once the date before it is taken out.
        var line = IsLine(text) && WithoutStop(text) is { Length: > 0 } trimmed ? trimmed : text;
        switch (LocalCaptureParser.Parse(line, writtenAt))
        {
            case LocalCaptureResult.Added { Capture: var read }:
                var item = read.ToSortedItem();
                item = item with { Title = LooseStop().Replace(item.Title, "") };
                return (Shopping(line, read) is { } buy ? item with { Kind = ItemKind.Shopping, Title = buy } : item, null);
            case LocalCaptureResult.Hint { Message: var hint }:
                // Kept just as it was typed, with no date, so the hint is about something that's there to fix.
                var (title, full) = CaptureTitle.Shorten(line);
                return (new SortedItem(ItemKind.Task, title, null, null, Body: full), hint);
            default:
                return (new SortedItem(ItemKind.Task, line, null, null), null);
        }
    }

    /// <summary>What "buy milk" or "get eggs" names, or null when it's something to do, or for a day.</summary>
    private static string? Shopping(string line, LocalCapture read)
    {
        if (read is not { Kind: ItemKind.Task, Date: null, Body: null })
        {
            return null;
        }

        return Buy().Match(line) is { Success: true } buy ? buy.Groups["what"].Value.Trim()
            : Get().Match(line) is { Success: true } get ? get.Groups["what"].Value.Trim()
            : null;
    }

    /// <summary>The words of a question worth looking for.</summary>
    private static string QuestionWords(string text) =>
        string.Join(' ', Plain(text).Split(' ')
            .Select(word => word.Trim('.', ',', '!', '?', ':', ';', '"', '\'', '(', ')'))
            .Select(word => word.EndsWith("'s", StringComparison.OrdinalIgnoreCase) ? word[..^2] : word)
            .Where(word => word.Length > 0 && !Filler.Contains(word)));

    private static readonly HashSet<string> Filler = new(StringComparer.OrdinalIgnoreCase)
    {
        "what", "when", "where", "which", "who", "whose", "why", "how", "whats", "whens", "wheres", "whos",
        "is", "are", "was", "were", "am", "be", "been", "do", "does", "did", "done", "can", "could", "should", "would", "will", "has", "have", "had",
        "i", "i'm", "i've", "me", "my", "mine", "we", "our", "you", "it", "its", "they", "he", "she", "that", "this", "these", "those", "there",
        "the", "a", "an", "any", "some", "and", "or", "of", "for", "to", "on", "in", "at", "by", "from", "with", "about",
        "much", "many", "long", "often", "need", "due", "put", "again", "please",
    };

    private const string Amount = @"(?<amount>[0-9][0-9,]*(?:\.[0-9]{1,2})?)";

    [GeneratedRegex(@"^note(?:\s+to\s+self)?\s*:\s*(?<what>\S.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant | RegexOptions.Singleline)]
    private static partial Regex NoteLead();

    [GeneratedRegex(@"^(?:i\s+)?(?:just\s+)?spent\s+\$?\s?" + Amount + @"(?:\s+(?:dollars|bucks))?\s+(?:on|for|at)\s+(?<what>.*\p{L}.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Spent();

    /// <summary>With no "$", only an amount with cents counts, so "12 eggs" isn't money, and neither is "8.30 pm".</summary>
    [GeneratedRegex(@"^(?:\$\s?" + Amount + @"|(?<amount>[0-9][0-9,]*\.[0-9]{2}))\s+(?:(?:on|for|at)\s+)?(?![ap]\.?\s?m\b)(?<what>.*\p{L}.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Paid();

    [GeneratedRegex(@"^(?:can|could)\s+(?:i|we)\s+(?:still\s+)?(?<verb>afford|spend)\b(?<rest>.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Afford();

    [GeneratedRegex(@"^\s*[?.!]*$|\$|\b(?:money|dollars?|bucks|cash)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex MoneyWord();

    /// <summary>A price with "$" anywhere, or a number right after the verb with nothing counted by it, so "2 tickets" isn't $2.</summary>
    [GeneratedRegex(@"\$\s?" + Amount + @"|^\s+(?<amount>[0-9][0-9,]*(?:\.[0-9]{1,2})?)(?=\s*(?:[?.!]*$|\s(?:dollars|bucks|on|for|at|today|tonight|now|right|this)\b))", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Price();

    [GeneratedRegex(@"\bon\s+(?:my|the)\s+(?<card>.+?)(?:\s+card)?\s*[?.!]*$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex OnCard();

    [GeneratedRegex(@"^(?!how\s+much\s+(?:more\s+|free\s+|study\s+)*(?:time|energy|effort|sleep)\b)(?!.*\b(?:minutes?|mins|hours?|hrs)\b)(?:what(?:['’]?s|\s+is|\s+are)|how\s+much)\b.*\b(?:balances?|safe\s+to\s+spend|money\s+(?:do|have)|can\s+(?:i|we)\s+(?:still\s+)?spend|left\s+to\s+spend|(?:in|on)\s+(?:my\s+)?(?:checking|savings|bank\s+account|card))\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Figures();

    [GeneratedRegex(@"^(?:what|when|where|which|who|whose|why|how|whats|whens|wheres|whos)\b|^(?:do|did|am|was|can|could|should|will|would|have)\s+(?:i|we)\b|^(?:is|are|was|were|does|did)\s+(?:he|she|they|it|there|any|that|this|my|the)\b.*\?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex QuestionWord();

    /// <summary>A question even with no question mark: "when is the recital", but not "when I get home call the bank".</summary>
    [GeneratedRegex(@"^(?:what|when|where|which|who|whose|why|how)(?:['’]?s\b|\s+(?:is|are|was|were|am|do|does|did|can|could|should|would|will|has|have|had|much|many|long|often)\b)(?!.*:)|^(?:do|did|am|can|could|should|will|would|have)\s+(?:i|we)\b(?!.*:)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex PlainQuestion();

    [GeneratedRegex(@"^(?:(?:i(?:['’]ve|['’]m|\s+am|\s+have)?\s+)?(?:just\s+|already\s+)?(?:done|finished)(?:\s+with)?|i\s+(?:just\s+|already\s+)?did)\s+(?<what>\S.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex DoneWords();

    [GeneratedRegex(@"^(?:please\s+)?(?:move|reschedule|cancel|rename|postpone|push|delete|remove|check\s+off|uncheck|reopen|change|mark)\s+(?<what>\S.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant | RegexOptions.Singleline)]
    private static partial Regex ChangeWord();

    [GeneratedRegex(@"\bremind\s+(?:me|us)\b|\bkeep\s+reminding\b|^reminder\b|\b(?:don'?t|do\s+not)\s+let\s+me\s+forget\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex AsksToRemind();

    [GeneratedRegex(@"\b(?:don'?t|do\s+not|stop|quit|no\s+longer)\s+(?:remind(?:ing)?|keep\s+reminding)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex StopReminding();

    /// <summary>"Make it 9pm" and "actually 5pm" change something said before, and "took my meds at 8am" has already happened.</summary>
    [GeneratedRegex(@"^(?:actually|no|nope|sorry|wait|make|it|it's|that's|i|i'(?:m|ve|ll|d)|we|took|ate|had|slept|woke|went|got|was|were|paid|spent|finished|did|left)\b|\b(?:instead|it|that|them|those)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex FollowsOnOrPast();

    [GeneratedRegex(@"^(?:undo\b|break\s+down\s)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex UndoOrBreakDown();

    [GeneratedRegex(@"^break\s+down\s+(?<what>\S.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex BreakDown();

    [GeneratedRegex(@"^(?:what (?:do|should) i (?:do|work on|start with)|what now|what'?s next|what next)(?: now| next| first| today)?\s*[?.!]*$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex WhatNext();

    [GeneratedRegex(@"^buy\s+(?:some\s+)?(?<what>\S.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Buy();

    /// <summary>"get eggs" and "get paper towels", but not "get ready", "get a haircut" or "get car inspected".</summary>
    [GeneratedRegex(@"^get\s+(?:some\s+)?(?<what>(?!(?:ready|back|to|up|out|in|on|off|into|started|going|rid|over|through|well|dressed|home|sleep|together|along|around|away|down|there|better|done|my|the|a|an|it|that|this|his|her|their|our|your|him|them|me)\b)[\p{L}'’-]+(?:\s+(?![\p{L}]+ed\b)[\p{L}'’-]+)?)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Get();

    [GeneratedRegex(@"^(?:the|my|a|an|that|this)\s+", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Article();

    /// <summary>The end of the sentence, left alone on a title once the date before it was taken out: "Call the bank ."</summary>
    [GeneratedRegex(@"(?<=\S)\s+[.!?]+$")]
    private static partial Regex LooseStop();

    [GeneratedRegex(@"^add\s+(?<rest>.+?)[.!]?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex AddTo();

    [GeneratedRegex(@"\s+to\s+", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex ToWord();

    [GeneratedRegex(@"^i\s+want\s+(?!to\b)(?:(?:a|an|some)\s+)?(?<what>[^$\r\n]+?)\s+for\s+\$\s?" + Amount + @"\s*[.!]?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Want();

    /// <summary>
    /// What makes the words after "I want" something other than a thing to buy: a person doing something ("Sam to pay
    /// me"), a pronoun, money owed or a budget, or a second clause.
    /// </summary>
    [GeneratedRegex(@"^(?:(?:this|that|these|those|one|something|anything)$|(?:it|him|her|you|us|them|me)\b)|\bto\s+(?!(?:the|a|an)\b)|\b(?:not|but|if|when|unless|because|paid|pay|money|refund|back|raise|budget|balance|limit|fund|savings|goal|cushion|remind|reminder|every|each|per|today|tonight|tomorrow)\b|[!?;]", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex NotAThing();

    [GeneratedRegex(@"\s+")]
    private static partial Regex Spaces();
}
