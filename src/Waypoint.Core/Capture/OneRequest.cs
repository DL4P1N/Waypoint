using System.Text;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Capture;

/// <summary>
/// Whether a typed line asks for one thing and nothing else, so it can be finished without AI. Only a line that surely
/// does says yes: a second request read as part of the first would be lost. "Remind me to buy milk and eggs at 6pm" is
/// one, and "remind me to call mom at 5pm and add milk to the shopping list" is two.
/// </summary>
internal static partial class OneRequest
{
    /// <summary>Stands in the line where the plain reading took words out, such as "remind me to" and "at 5pm".</summary>
    private const char Taken = '\u0001';

    /// <param name="typed">The line as it was typed.</param>
    /// <param name="title">What the plain reading left of it as the title. The words it hasn't are the day, the time and "remind me".</param>
    public static bool Is(string typed, string title)
    {
        (typed, title) = (Politeness().Replace(typed.Replace('’', '\''), ""), Politeness().Replace(title.Replace('’', '\''), ""));
        if (Bare(typed).SequenceEqual(Bare(title)))
        {
            // "Remind me in 20 minutes" has nothing in it but when, so all of it is the title.
            return true;
        }

        // The plain reading takes one day and one time, so one that's still in the title belongs to something else.
        // "Today's reading" only says which reading.
        if (LocalCaptureParser.Parse(Whose().Replace(title, "its"), new DateTime(2026, 1, 5, 9, 0, 0)) is not LocalCaptureResult.Added { Capture: { Date: null, Time: null, Recurs: null, RepeatMinutes: null } })
        {
            return false;
        }

        if (WithoutTaken(typed, title) is not { } line)
        {
            return false;
        }

        // "Remind me at 6 to buy eggs the essay is due friday": the first day or time said isn't the one it's due.
        if (SaysWhenTwice().IsMatch(line) && Statement().IsMatch(line))
        {
            return false;
        }

        // "Study at 7pm for the exam on friday": the day may be the exam's. With the day first, a time at the end is the item's.
        if (DayOfAnother().IsMatch(line) && !EndsWithTime().IsMatch(typed))
        {
            return false;
        }

        line = Opening().Replace(line, "").TrimEnd(' ', ',', '.', '!', '?', Taken);
        if (Stops().IsMatch(line) || AfterTaken().IsMatch(line) || StrayCommand().IsMatch(line))
        {
            return false;
        }

        var parts = Joins().Split(line);
        return parts.Skip(1).All(part => IsMoreOfTheSame(part, ListVerb().IsMatch(parts[0])));
    }

    /// <summary>
    /// The separate things in a message, when each is surely one and says for itself when it is: "take out the trash at 7pm,
    /// and the essay is due friday". Null when it can't be told where one ends or which day belongs to what, as in
    /// "dentist friday at 3 and gym at 5".
    /// </summary>
    public static IReadOnlyList<string>? Apart(string typed)
    {
        if (TakenBack().IsMatch(typed))
        {
            return null;
        }

        // Every place the message could be cut. A part runs from one of them to another.
        var cuts = new List<(int End, int Start)> { (0, 0) };
        cuts.AddRange(Cuts().Matches(typed).Select(match => (match.Index, match.Index + match.Length)));
        cuts.Add((typed.Length, typed.Length));
        if (cuts.Count is < 3 or > 12)
        {
            return null;
        }

        // "Remind me to call mom at 5pm and to pay rent on the 1st": the second "to" is still what to be reminded of.
        var reminds = RemindMeTo().IsMatch(Politeness().Replace(typed, ""));
        var parts = new List<(string Text, When When, bool Timed)>();

        // Where the thing now being said at several times began.
        var chain = 0;
        for (var from = 0; from < cuts.Count - 1;)
        {
            // "Meds at 8am and 8pm": a time and nothing else is the thing before it once more, at that time.
            if (parts.Count > 0
                && OnlyTime().Match(typed[cuts[from].Start..cuts[from + 1].End].Trim()) is { Success: true } again
                && TimeSaid().Matches(parts[^1].Text) is { Count: 1 } said
                && parts[^1].Text[..said[0].Index] + again.Groups["time"].Value + parts[^1].Text[(said[0].Index + said[0].Length)..] is var repeated
                && Stands(repeated) is { } same)
            {
                parts.Add((repeated, same.When, same.Timed));
                from++;
                continue;
            }

            // "Stretch at noon and midnight tomorrow": the day after the last time is for every time of that thing.
            if (parts.Count > 0
                && TimeThenDay().Match(typed[cuts[from].Start..cuts[from + 1].End].Trim()) is { Success: true } last
                && OnDay(parts, chain, last.Groups["time"].Value, last.Groups["day"].Value) is { } dated)
            {
                parts.RemoveRange(chain, parts.Count - chain);
                parts.AddRange(dated);
                from++;
                continue;
            }

            // "Stretch at 10am and 3pm on weekdays": a time with no thing of its own goes on with the one before it, so
            // when that can't be worked out it's never a thing by itself.
            if (parts.Count > 0 && TimeFirst().IsMatch(typed[cuts[from].Start..cuts[from + 1].End].Trim()))
            {
                return null;
            }

            // The shortest that stands on its own, so "call mom and dad at 5pm" isn't cut in the middle.
            var to = from + 1;
            (string Text, When When, bool Timed)? found = null;
            for (; to < cuts.Count && found is null; to++)
            {
                var text = typed[cuts[from].Start..cuts[to].End].Trim();
                if (reminds && parts.Count > 0 && text.StartsWith("to ", StringComparison.OrdinalIgnoreCase))
                {
                    text = $"remind me {text}";
                }

                found = Stands(text) is { } stands ? (text, stands.When, stands.Timed) : null;
            }

            if (found is not { } part)
            {
                return null;
            }

            // "Call mom at 5 and dad at 6" goes on with the calling, though "dad at 6" could stand.
            var bare = Politeness().Replace(part.Text, "");
            if (parts.Count > 0 && (Refers().IsMatch(bare) || (ListVerb().IsMatch(RemindMeTo().Replace(Politeness().Replace(parts[^1].Text, ""), "").TrimStart()) && !Verb().IsMatch(bare) && !Command().IsMatch(bare) && !Statement().IsMatch(bare) && !bare.StartsWith("remind", StringComparison.OrdinalIgnoreCase))))
            {
                return null;
            }

            chain = parts.Count;
            parts.Add(part);
            from = to - 1;
        }

        if (parts.Count < 2)
        {
            return null;
        }

        // A day said once may be for the times beside it too, unless it's only the day something is due, or every time
        // comes before it and what has the day is something else to do, with no time: "call mom at 5pm and pay rent on the 1st".
        var lastTime = parts.FindLastIndex(part => part.When == When.Time);
        var firstDay = parts.FindIndex(part => part.When == When.Day);
        var mixed = lastTime >= 0 && firstDay >= 0;
        return mixed && (lastTime > firstDay || parts.Any(part => part.When == When.Day && (part.Timed || !StartsItsOwn(part.Text))))
            ? null
            : parts.ConvertAll(part => part.Text);
    }

    /// <summary>
    /// The parts from <paramref name="chain"/> on, which are one thing at several times, and that thing once more at
    /// <paramref name="time"/>, all on <paramref name="day"/>. Null unless each of them had a time and no day, and the
    /// words are a day and nothing else.
    /// </summary>
    private static List<(string Text, When When, bool Timed)>? OnDay(List<(string Text, When When, bool Timed)> parts, int chain, string time, string day)
    {
        if (TimeSaid().Matches(parts[^1].Text) is not { Count: 1 } said)
        {
            return null;
        }

        var texts = parts.Skip(chain).Select(part => part.Text).Append(parts[^1].Text[..said[0].Index] + time + parts[^1].Text[(said[0].Index + said[0].Length)..]).ToList();
        var dated = new List<(string Text, When When, bool Timed)>();
        for (var index = 0; index < texts.Count; index++)
        {
            var text = $"{texts[index]} {day}";
            if ((index < texts.Count - 1 && parts[chain + index].When != When.Time)
                || Stands(text) is not { When: When.Day, Timed: true }
                || !Title(text).Equals(Title(texts[index]), StringComparison.Ordinal))
            {
                return null;
            }

            dated.Add((text, When.Day, true));
        }

        return dated;

        static string Title(string text) => LocalCaptureParser.Parse(text, new DateTime(2026, 1, 5, 0, 1, 0)) is LocalCaptureResult.Added { Capture: var read } ? read.Title : "";
    }

    /// <summary>Whether a part begins something of its own to do, as "pay rent" and "remind me to" do and "dinner" doesn't.</summary>
    private static bool StartsItsOwn(string part)
    {
        var bare = Politeness().Replace(part, "");
        return bare.StartsWith("remind", StringComparison.OrdinalIgnoreCase) || Verb().IsMatch(bare) || Command().IsMatch(bare);
    }

    /// <summary>
    /// The first thing in a message that may hold several, when it says a day or a time and what comes after it says
    /// one too: "dentist friday at 3" of "dentist friday at 3 and gym at 5". Null when there's no such place to cut,
    /// as in "rock and roll concert saturday at 8pm", where only the whole of it says when.
    /// </summary>
    public static string? FirstOfSeveral(string typed)
    {
        foreach (Match cut in LooseCuts().Matches(typed))
        {
            var first = typed[..cut.Index].Trim();
            var rest = typed[(cut.Index + cut.Length)..].Trim();
            if (first.Length > 0 && rest.Length > 0 && SaysWhen(first))
            {
                return SaysWhen(rest) ? first : null;
            }
        }

        return null;
    }

    private static bool SaysWhen(string text) =>
        LocalCaptureParser.Parse(text, new DateTime(2026, 1, 5, 0, 1, 0)) is LocalCaptureResult.Added { Capture: var read }
        && (read.Date is not null || read.Time is not null || read.Recurs is not null || read.RepeatMinutes is not null);

    private enum When
    {
        /// <summary>A time with no day, so it's the next time that comes round.</summary>
        Time,
        Day,
        Due,
    }

    /// <summary>When a part of a message is and whether it says a time, or null if it isn't surely one thing with its own day or time.</summary>
    private static (When When, bool Timed)? Stands(string text)
    {
        // Read just after one midnight and just before the next: a time alone has gone by then, and a day hasn't moved.
        var day = new DateTime(2026, 1, 5);
        if (LocalCaptureParser.Parse(text, day.AddMinutes(1)) is not LocalCaptureResult.Added { Capture: var early }
            || (early.Date is null && early.Recurs is null)
            || Bare(text).SequenceEqual(Bare(early.Title))
            || !Is(text, early.Title)
            || LocalCaptureParser.Parse(text, day.AddDays(1).AddMinutes(-1)) is not LocalCaptureResult.Added)
        {
            return null;
        }

        return (early.Kind == ItemKind.Deadline ? When.Due
            : early.Recurs is null && IsTimeAlone(text) ? When.Time
            : When.Day, early.Time is not null);
    }

    /// <summary>
    /// Whether a part's day is only the next time its time comes round. Midnight has gone by at both readings, so it
    /// would look like a day of its own: noon is read in its place.
    /// </summary>
    private static bool IsTimeAlone(string text)
    {
        var day = new DateTime(2026, 1, 5);
        var probe = AtMidnight().Replace(text, "noon");
        return LocalCaptureParser.Parse(probe, day.AddMinutes(1)) is LocalCaptureResult.Added { Capture: var early }
            && LocalCaptureParser.Parse(probe, day.AddDays(1).AddMinutes(-1)) is LocalCaptureResult.Added { Capture: var late }
            && early.Date == DateOnly.FromDateTime(day)
            && late.Date > early.Date;
    }

    /// <summary>The line with <see cref="Taken"/> for each run of words the title hasn't, or null when the two can't be matched up.</summary>
    private static string? WithoutTaken(string typed, string title)
    {
        var left = new Queue<string>(Bare(title));
        var line = new StringBuilder();
        var run = new List<string>();
        foreach (var word in typed.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries))
        {
            var bare = Bare(word).ToList();
            if (bare.Count > 0 && left.TryPeek(out var next) && next == bare[0])
            {
                left.Dequeue();
                if (!EndRun(isLast: false))
                {
                    return null;
                }

                line.Append(word).Append(' ');
            }
            else
            {
                run.Add(word);
            }
        }

        return left.Count == 0 && EndRun(isLast: true) ? line.ToString() : null;

        bool EndRun(bool isLast)
        {
            // "Gym at 5 remind me friday to bring shoes": what comes before and after a "remind me" are two things.
            if (run.Count > 0 && line.Length > 0 && !isLast && run.Any(word => word.StartsWith("remind", StringComparison.OrdinalIgnoreCase)))
            {
                return false;
            }

            if (run.Count > 0)
            {
                // The stop of "p.m." ends no sentence, though the word after it is still looked at.
                var end = HalfOfDay().IsMatch(run[^1]) ? "" : Trailing().Match(run[^1]).Value;
                line.Append(run.All(word => Asking().IsMatch(word)) ? "" : Taken).Append(end).Append(' ');
                run.Clear();
            }

            return true;
        }
    }

    /// <summary>The words of a text in lower case, each without the marks around it.</summary>
    private static IEnumerable<string> Bare(string text) =>
        text.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries)
            .Select(word => word.Trim(',', '.', '!', '?', ':', ';', '"', '\'', '(', ')').ToLowerInvariant())
            .Where(word => word.Length > 0);

    /// <summary>
    /// Whether what follows "and" or a comma only goes on with the thing before it, as "eggs" and "my sister" do, and
    /// isn't something else to do or to know.
    /// </summary>
    /// <param name="isList">Whether the request is one that's often of several things, such as buying or calling.</param>
    private static bool IsMoreOfTheSame(string part, bool isList)
    {
        var text = part.Replace(Taken, ' ').Trim(' ', ',', '.', '!', '?');
        if (text.Length == 0)
        {
            return true;
        }

        var thing = Tail().Replace(text, "").Trim();
        var words = thing.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        if (words.Length is 0 or > 3 || Statement().IsMatch(text) || Command().IsMatch(text))
        {
            return false;
        }

        return words.Length == 1 || (!Verb().IsMatch(thing) && (isList || Determiner().IsMatch(thing)));
    }

    /// <summary>"Hey, can you", "also" and "thanks", which ask for nothing themselves.</summary>
    [GeneratedRegex(@"^(?:(?:hey|hi|ok|okay|please|pls|also|and|oh|(?:can|could|would|will)\s+you|waypoint)[\s,.!]+)+|[\s,.!]+(?:please|pls|thanks|thank\s+you|thx|ok|okay)[\s.!?]*$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Politeness();

    /// <summary>A day or time said before the request itself: "tomorrow at 5pm, remind me to".</summary>
    [GeneratedRegex(@"^[\s,.:!\u0001-]+")]
    private static partial Regex Opening();

    /// <summary>The words around "remind me", which say nothing of when.</summary>
    [GeneratedRegex(@"^\W*(?:please|remind|me|reminder|to|about|that)\W*$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Asking();

    [GeneratedRegex(@"\u0001.*\w.*\u0001", RegexOptions.Singleline)]
    private static partial Regex SaysWhenTwice();

    [GeneratedRegex(@"\u0001.*\b(?:for|before|after|about|until|till|since)\s+(?:[^\s\u0001]+\s+){1,5}\u0001", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant | RegexOptions.Singleline)]
    private static partial Regex DayOfAnother();

    [GeneratedRegex(@"(?:\bat\s+\d{1,2}(?::\d{2})?|\d:\d{2}|\d\s*[ap]\.?\s?m|\bnoon|\bmidnight)\W*$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex EndsWithTime();

    [GeneratedRegex(@"\b\w+'s\b")]
    private static partial Regex Whose();

    /// <summary>A sentence that ends with more after it, or words that start another thing. "Dr." and "ch." end nothing.</summary>
    [GeneratedRegex(@"(?<!\b(?:dr|mr|mrs|ms|prof|st|ave|ch|pg|pp|no|vs|etc|jr|sr|apt|dept|[a-z]))[.!?]+\s+\S|[!?;]\s*\S|\s[-\u2013\u2014]+\s|\u2014|\bnote\s*:|\b(?:but|also|remind|reminder)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Stops();

    /// <summary>More said after the day or time, unless it's plainly still about the same thing: "at 5pm about the form", "my daily pill".</summary>
    [GeneratedRegex(@"(?<!\b(?:my|the|a|an|our|his|her|their|your)\s)\u0001\W*(?!\W|(?:about|with|for|from|before|after|if|when|while|because|until|till|in|into|onto|at|on|of|off|by|during|to|using|through|unless|via|near|room|(?:morning|afternoon|evening|night)$|so\s+(?:i|we|that))\b)\S", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex AfterTaken();

    /// <summary>A command run on from the words before it with nothing between: "start dinner delete the dentist reminder".</summary>
    [GeneratedRegex(@"(?<=\w\s)(?<!\b(?:to|go|and|or|not|then|the|a|an|my|our|your|please|help)\s)(?:add|delete|cancel|remove|buy|undo|reschedule|spent|paid)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex StrayCommand();

    [GeneratedRegex(@"\s*(?:[,&+/]|\b(?:and|then|plus)\b)\s*", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Joins();

    /// <summary>Where one thing may end and the next begin. "But" isn't one, since what follows it changes what came before.</summary>
    [GeneratedRegex(@"(?:(?<!\b(?:dr|mr|mrs|ms|prof|st|ave|ch|pg|pp|no|vs|etc|jr|sr|apt|dept|[a-z]))[.!]+\s+|\s*[,;]\s*|\s*\n\s*)(?:(?:and|also|then|plus)\s+)*|\s+(?:and|also|plus)\s+(?:(?:also|then)\s+)*", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Cuts();

    /// <summary>The same places, and "but", for finding the first thing in a message that can't be told apart.</summary>
    [GeneratedRegex(@"(?:(?<!\b(?:dr|mr|mrs|ms|prof|st|ave|ch|pg|pp|no|vs|etc|jr|sr|apt|dept|[a-z]))[.!]+\s+|\s*[,;]\s*|\s*\n\s*)(?:(?:and|also|then|plus|but)\s+)*|\s+(?:and|also|plus|but)\s+(?:(?:also|then)\s+)*", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex LooseCuts();

    /// <summary>A time that has gone by whenever in a day it's read: midnight, however it's written.</summary>
    [GeneratedRegex(@"\bmidnight\b|\b12(?::0[01])?\s*a\.?m\b\.?|\b0?0:0[01]\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex AtMidnight();

    [GeneratedRegex(@"^remind\s+me\s+to\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex RemindMeTo();

    /// <summary>A part that is a time with am or pm and nothing else: "8pm", "at 8:30 pm".</summary>
    [GeneratedRegex(@"^(?:at\s+)?(?<time>\d{1,2}(?::\d{2})?\s*[ap]\.?m\.?|noon|midnight)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex OnlyTime();

    /// <summary>A time and then more, which may be the day: "8pm tomorrow", "at midnight on friday".</summary>
    [GeneratedRegex(@"^(?:at\s+)?(?<time>\d{1,2}(?::\d{2})?\s*[ap]\.?m\.?|noon|midnight)\s+(?<day>\S.*)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex TimeThenDay();

    /// <summary>A part that starts with a time, before any thing is named.</summary>
    [GeneratedRegex(@"^(?:at\s+)?(?:\d{1,2}(?::\d{2})?\s*[ap]\.?m\b|noon\b|midnight\b)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex TimeFirst();

    [GeneratedRegex(@"\b(?:\d{1,2}(?::\d{2})?\s*[ap]\.?m\b\.?|noon\b|midnight\b)", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex TimeSaid();

    /// <summary>"No wait, saturday" takes back something said before it.</summary>
    [GeneratedRegex(@"\b(?:actually|instead|wait|sorry|nope|no|never\s*mind|scratch|not|cancel)\b|n['\u2019]t\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex TakenBack();

    /// <summary>Words for something named in another part of the message.</summary>
    [GeneratedRegex(@"\b(?:it|its|that|them|those|these|her|him|he|she|they|then|there)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Refers();

    /// <summary>The marks a word ends with, which may end a sentence.</summary>
    [GeneratedRegex(@"[,.;:!?]*$")]
    private static partial Regex Trailing();

    [GeneratedRegex(@"[ap]\.\s?m\.$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex HalfOfDay();

    /// <summary>What a thing is for, about or in, which isn't part of its name.</summary>
    [GeneratedRegex(@"\s+(?:about|with|for|from|at|on|in|to|of|before|after)\b.*$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Tail();

    /// <summary>Words that tell of something rather than name it: "rent is due", "I spent $12".</summary>
    [GeneratedRegex(@"\b(?:is|are|was|were|am|i|we|he|she|they|it|\w+'(?:s\s+(?:due|at|on|in|not|been)|ve|re|ll|d|m)|due|needs?|has|have|had|will|should|must|can|can't|don't|didn't|spent|paid|got|went|said|came|left|lost|broke|ran|moved)\b|\$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Statement();

    /// <summary>What Waypoint is told to do, even alone.</summary>
    [GeneratedRegex(@"^(?:add|cancel|delete|remove|undo|stop|skip|move|reschedule|rename|clear|note|log|mark|put|buy)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Command();

    [GeneratedRegex(@"^(?:buy|get|grab|pick|bring|pack|order|return|take|call|text|email|e-mail|message|meet|ask|invite|feed|turn|hand|drop|finish|submit|send|print|read|review|study|clean|wash|pay|water|check|do|write)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex ListVerb();

    [GeneratedRegex(@"^(?:the|my|a|an|some|our|his|her|their|your|this|that|these|those|both|more|\d+|(?:dr|mr|mrs|ms|prof)\.?)\s", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Determiner();

    /// <summary>How something to do begins. A few are things too ("water", "drink"), and those wait for AI.</summary>
    [GeneratedRegex(@"^(?:answer|apply|ask|bake|be|begin|book|bring|brush|build|call|change|charge|check|clean|close|collect|come|confirm|cook|copy|cut|deposit|do|download|draft|drink|drive|drop|dry|eat|edit|email|e-mail|empty|exercise|fax|feed|fetch|figure|file|fill|find|finish|fix|fold|follow|get|give|go|grab|hand|hang|help|install|iron|join|keep|leave|let|listen|load|lock|look|mail|make|meet|message|mop|mow|open|order|organi[sz]e|pack|pay|phone|pick|plan|play|plug|post|practice|prep|prepare|print|read|refill|register|renew|reply|request|research|reserve|return|review|ride|run|save|scan|schedule|see|sell|send|set|shave|ship|shop|show|shower|shut|sign|sort|start|study|submit|sweep|switch|take|talk|tell|text|throw|tidy|transfer|try|turn|unload|unplug|update|upload|use|vacuum|visit|wait|wake|walk|wash|watch|water|wear|wipe|work|wrap|write)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Verb();
}
