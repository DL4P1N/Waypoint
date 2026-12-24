using System.Globalization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Capture;

/// <summary>What the local parser made of a typed line: nothing, one item, or a hint to fix the text.</summary>
public abstract record LocalCaptureResult
{
    private LocalCaptureResult()
    {
    }

    /// <summary>Only spaces were typed.</summary>
    public sealed record Empty : LocalCaptureResult;

    public sealed record Added(LocalCapture Capture) : LocalCaptureResult;

    /// <summary>Something looked like a date or time but couldn't be one. Nothing is added, and the text stays to fix.</summary>
    public sealed record Hint(string Message) : LocalCaptureResult;

    /// <summary>
    /// The same shape the sorter gives back: one item, or no items and the hint as the answer, or nothing at all.
    /// </summary>
    public CaptureResult ToCaptureResult() => this switch
    {
        Added added => new CaptureResult([added.Capture.ToSortedItem()]),
        Hint hint => new CaptureResult([], Answer: hint.Message),
        _ => new CaptureResult([]),
    };
}

/// <summary>
/// One item read from a line. Body is the whole text of a long capture whose title is its first sentence, and null
/// otherwise.
/// </summary>
public sealed record LocalCapture(
    ItemKind Kind,
    string Title,
    string? Body,
    DateOnly? Date,
    TimeOnly? Time,
    Recurrence? Recurs,
    int? RepeatMinutes)
{
    /// <summary>The item as the sorter would give it, with the whole text of a long capture kept as its body.</summary>
    public SortedItem ToSortedItem() => new(Kind, Title, Date, null, Time, RepeatMinutes: RepeatMinutes, Recurs: Recurs, Body: Body);

    /// <summary>"Added Call the bank to To do, with no date", in the words Ask and the phone both use.</summary>
    public string Confirmation => ItemGroups.AddedSummary([ToSortedItem()]);
}

/// <summary>
/// Reads a typed line the plain way, with no AI. A port of the phone's QuickCapture, with the same patterns in the
/// same order, so both read a line alike. The shared cases in tests/vectors/quick-capture.json hold both to that:
/// a change here or on the phone adds a case there first.
/// - Dates: today, tonight, tomorrow, the day after tomorrow, weekday names (the next one, or this one when it's
///   today), "next friday", "friday the 20th", "on the 15th", "in 3 days", "in 2 weeks", "a week from friday", "friday next week", 11/14, 11/14/2026, 2026-11-14, "Nov 14"
///   and "14 November". A short day name (fri, sat, sun, wed) counts after on, for, due, by, this or next, or when
///   only a time follows it ("dentist fri 3pm"). It doesn't count alone, or after words like the, a, we or get, so
///   "lie in the sun", "the day we wed" and "sun" keep their words, as do "study for SAT" and "shop for sun hat".
/// - Times: 3pm, 3:30 pm, 15:30, noon, midnight, "at 4" (the next sensible 4 o'clock), "in 20 minutes", "in 2 hours".
    ///   Morning, afternoon, evening or night after a day settles which half a bare hour is in ("saturday night at 9").
    ///   A range ("2-3pm", "9am to 5pm", "2:30-4") is its first time, since an item holds no end.
/// - Repeats: daily, weekly, biweekly, monthly (but not "weekly report", which is a name), every day, every monday, every 2 weeks, every other week, every other friday,
///   "1st of each month".
///   They make a Reminder on its next date. A repeat holds one day of the week, so "every monday and wednesday" and
///   "every weekday" give a hint instead of dropping a day.
/// - "remind me" makes a Reminder; "keep reminding me" also repeats every 30 minutes until it's done.
/// - "due" or "by" before a date makes a Deadline, or a Reminder after "remind me", and "exam" or "midterm" with a date makes an Exam when
///   it's the exam itself, not "study for chem exam", "midterm grade" or "eye exam".
/// A date is never made up: with no date words there's no date, except a time alone, which means today, or
/// tomorrow once that time has passed. A time beside a day that can't be read ("next week at noon") gives a hint.
/// </summary>
public static class LocalCaptureParser
{
    public const string TimeHint = "Try a time like 3pm or 15:30.";
    public const string DateHint = "Try a day like today, tomorrow, friday, 11/14, or 2026-11-14.";

    /// <summary>A repeat holds one day of the week, so "every monday and wednesday" is two captures.</summary>
    public const string RepeatDaysHint = "A repeat can be on one day of the week. Add one for each day, like gym every monday.";

    /// <summary>For a repeat no item can hold, such as "the first monday of each month" or "every year".</summary>
    public const string RepeatHint = "Try a repeat like every friday, every other week, or the 1st of each month.";

    /// <summary>How often "keep reminding me" comes back, as on the phone.</summary>
    public const int KeepRemindingMinutes = 30;

    private const string FullDays = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
        + "|wednsday|wendsday|wensday|wedneday|thurday|thrusday|tuseday|tusday|teusday|saterday|satuday|satruday|firday";
    private const string ShortDays = "mon|tues|tue|weds|wed|thurs|thur|thu|fri|sat|sun";

    /// <summary>Tomorrow, its short forms, and the ways it's often misspelt ("tommorow", "tomarrow", "tmw").</summary>
    private const string Tomorrow = "tomorrow|to?m+[aor]{0,7}w|tom+or+o|tmr|2mor+ow?|2moro|2mrw";
    private const string Months =
        "january|jan|february|feb|march|mar|april|apr|may|june|jun|july|jul|august|aug|september|sept|sep|october|oct|november|nov|december|dec";
    private const string Ordinals = "first|second|third|fourth|fifth|last|1st|2nd|3rd|4th|5th";
    private const string Numbers = @"\d{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve";

    /// <summary>What can follow "two weeks from": a day that's always read.</summary>
    private const string DayAhead = $@"(?:(?:(?:this|next|on)\s+)?(?:{FullDays}|{ShortDays}|today|{Tomorrow})\b(?!['\u2019])|the\s+\d{{1,2}}(?:st|nd|rd|th)\b|\d{{1,2}}/\d{{1,2}}\b|\d{{4}}-\d{{1,2}}-\d{{1,2}}\b|(?:{Months})\.?\s+\d)";

    /// <summary>"due friday", "by 11/14", "on monday", "for tomorrow", "starting 11/12". Due and by make it a deadline.</summary>
    private const string Lead = @"(?:\b(due|by)\s+(?:on\s+)?|\b(?:on|for|starting|from)\s+)?";

    /// <summary>Marks where a day was taken out of the line, so the words right beside it can still be told apart.</summary>
    private const string DayGap = "\u0001";

    /// <summary>Marks where a time was taken out.</summary>
    private const string TimeGap = "\u0002";

    /// <summary>A date with no year that's this far behind means next year's, as on the PC.</summary>
    private const int PastDaysBeforeNextYear = 30;

    private static readonly Regex KeepReminding = Rx(@"\b(?:and\s+)?keep\s+reminding(?:\s+me)?(?:\s+(?:until|till|til)\s+(?:it'?s\s+|i'?m\s+)?done)?\b");
    private static readonly Regex RemindMe = Rx(@"\b(?:please\s+)?remind\s+me(?:\s+(?:to|about|that))?\b|^\s*reminder\s*:?\s+");

    /// <summary>"every monday and wednesday", "every mon, wed", "every weekday", "every weekend": more days than a repeat holds.</summary>
    private static readonly Regex EveryDays = Rx(
        $@"\b(?:every|each)\s+(?:(?:{FullDays}|{ShortDays})s?\.?(?:\s*[,/&+]\s*(?:and\s+)?|\s+and\s+)(?:(?:every|each|on)\s+)?(?:{FullDays}|{ShortDays})s?\b|week\s?days?\b|weekends?\b)");

    /// <summary>"the first monday of each month", "last friday in december": a day a repeat can't hold and the parser can't work out.</summary>
    private static readonly Regex WeekdayOfMonth = Rx(
        $@"\b(every\s+|each\s+)?(?:{Ordinals})\s+(?:{FullDays}|{ShortDays})s?\s+(?:(?:of\s+)?(each\s+month|every\s+month|monthly)|(?:of|in)\s+(?:(?:the|this|next)\s+month|(?:{Months})))\b");
    private static readonly Regex EveryNthWeekday = Rx(
        $@"\b(?:every|each)\s+(?:first|third|fourth|fifth|last|1st|3rd|4th|5th)\s+(?:{FullDays}|{ShortDays})\b|\b(?:monthly|(?:every|each)\s+month)\s+on\s+the\s+(?:{Ordinals})\s+(?:{FullDays}|{ShortDays})\b");

    /// <summary>A repeat left unread ("every year", "every 4 hours") and days that repeat ("tuesdays").</summary>
    private static readonly Regex UnreadRepeat = Rx(
        $@"\b(?:every|each)\s+(?:(?:{Numbers}|few|couple|of|other|single|second|third|half|\d{{1,2}}(?:st|nd|rd|th))\s+){{0,3}}(?:minutes?|mins?|hours?|hrs?|days?|weeks?|months?|years?|quarter|semester)\b(?!['\u2019])");
    private static readonly Regex PluralWeekday = Rx(@"\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s\b");

    private static readonly Regex EveryN = Rx(@"\b(?:every|each)\s+(\d{1,2}|other|second|2nd|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\s+(day|week|month)s?\b");
    private static readonly Regex EveryWeekday = Rx($@"\b(?:every|each)\s+(?:(other|second|2nd)\s+)?({FullDays}|{ShortDays})s?\b");
    private static readonly Regex NthOfMonth = Rx(@"\b(?:on\s+)?(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?(?:each|every)\s+month\b");

    /// <summary>What makes the number a day: "the", "on", "of" or an ending, since "pay 25 every month" is an amount.</summary>
    private static readonly Regex SaysDayOfMonth = Rx(@"^(?:on|the)\b|\d(?:st|nd|rd|th)\b|\bof\b");
    private static readonly Regex MonthOnNth = Rx(@"\b(?:(?:every|each)\s+month|monthly)\s+on\s+the\s+(\d{1,2})(?:st|nd|rd|th)?\b");
    private static readonly Regex EveryUnit = Rx(@"\b(?:every|each)\s+(day|morning|afternoon|evening|night|week|month)\b");
    private static readonly Regex Adverb = Rx(@"\b(daily|nightly|weekly|monthly|bi-?weekly)\b");

    /// <summary>What can follow "weekly" when it says how often. Any other word is what's weekly: "weekly report".</summary>
    private static readonly Regex AfterAdverb = Rx($@"^\s*(?:$|[@,.;:!?)&]|\d{{1,2}}(?:[:.]\d{{2}})?\s*(?:[ap]\.?\s?m\b|[:\u2013-]\d)|(?:and|or)\b(?!\s+(?:daily|weekly|monthly|nightly|yearly)\b)|(?:at|on|by|in|with|to|for|but|until|till|before|after|starting|from|when|while|if|around|about|during|via|as|noon|midday|midnight|today|tonight|{Tomorrow}|next|this|the|an?|my|our|your|his|her|their|{FullDays}|{ShortDays})\b)");

    private static readonly Regex InHalfHour = Rx(@"\bin\s+half\s+an\s+hour\b");
    private static readonly Regex InSpan = Rx($@"\bin\s+({Numbers})\s+(minutes?|mins?|hours?|hrs?|days?|weeks?)\b");

    /// <summary>"two weeks from today", "a week from friday", "2 days before 12/10": counted from the day after it.</summary>
    private static readonly Regex SpanFromDay = Rx($@"\b({Numbers}|a\s+couple(?:\s+of)?|the)\s+(days?|weeks?|months?|years?)\s+(?:from|after|(before))\s+(?={DayAhead})");
    private static readonly Regex VagueSpanFromDay = Rx($@"\b(?:few|several|some)\s+(?:days|weeks|months|years)\s+(?:from|after|before)\s+(?={DayAhead}|now\b)");
    private static readonly Regex EndsInRange = Rx(@"\d\s*(?:[-\u2013\u2014]|to|or)\s*$");

    /// <summary>"friday in two weeks" and "in 2 weeks on friday": that weekday, so many weeks on.</summary>
    private static readonly Regex WeekdayInWeeks = Rx($@"\b({FullDays}|{ShortDays})\s+(?=in\s+(?:{Numbers})\s+weeks?\b)|\bin\s+(?:{Numbers})\s+weeks?\s+(?:on\s+)?({FullDays}|{ShortDays})\b(?!['\u2019])");
    private static readonly Regex SpanFromNow = Rx($@"\b(?:in\s+)?({Numbers}|a\s+couple(?:\s+of)?)\s+(minutes?|mins?|hours?|hrs?|days?|weeks?|months?|years?)\s+from\s+(?:now|today)\b(?!['\u2019])");

    /// <summary>"for two weeks from monday" is how long it lasts, but "set for two weeks from monday" is when.</summary>
    private static readonly Regex LastsFor = Rx(@"\b(?:for|take)\s+$");
    private static readonly Regex SetFor = Rx(@"\b(?:set|scheduled|booked|planned)\s+for\s+$");

    /// <summary>"next week" beside a weekday moves it to that week, unless it's what the line is about ("plan next week on friday").</summary>
    private static readonly Regex WeekBesideDay = Rx(@"(?:\bof\s+)?(?:\b(next\s+week)|\b(?:the\s+)?(week\s+after\s+next)|\b(this\s+week))\b(?!['\u2019])");
    private static readonly Regex EndsAtDay = Rx($@"{DayGap}(?:\s+(?:morning|afternoon|evening|night))?[\s,{TimeGap}]*$");
    private static readonly Regex StartsAtDay = Rx($@"^[\s,{TimeGap}]*{DayGap}");
    private static readonly Regex WeekAsTopic = Rx(@"\b(?:plan|plans|planning|prep|prepare|review|discuss|schedule|about|outline|organi[sz]e|pack|ready)(?:\s+for)?(?:\s+(?:the|my|our))?\s+$");
    private static readonly Regex EndsInFor = Rx(@"\bfor\s+$");

    private static readonly Regex DayAfterTomorrow = Rx($@"{Lead}\b(?:the\s+)?day\s+after\s+(?:{Tomorrow})\b");
    private static readonly Regex TodayWord = Rx($@"{Lead}\b(today|tonight)\b(?!['\u2019]s\b)");
    private static readonly Regex TomorrowWord = Rx($@"{Lead}\b({Tomorrow})\b(?!['\u2019]s\b)");
    private static readonly Regex Iso = Rx($@"{Lead}\b(\d{{4}})-(\d{{1,2}})-(\d{{1,2}})\b");
    private static readonly Regex Slashed = Rx($@"{Lead}\b(\d{{1,2}})/(\d{{1,2}})(?:/(\d{{4}}|\d{{2}}))?\b");

    /// <summary>What shows that "1/2" is an amount: a measure after it, a part of something, a verb that takes an amount, or a whole number before it.</summary>
    private static readonly Regex MeasureNext = Rx(@"^\s*-?\s*(?:cups?|lbs?|pounds?|oz|ounces?|gallons?|gal|quarts?|qts?|pints?|tsps?|teaspoons?|tbsps?|tablespoons?|inch(?:es)?|miles?|mi|yards?|feet|foot|ft|cm|mm|kg|grams?|liters?|acres?|dozen)\b");
    private static readonly Regex PartNext = Rx(@"^\s*(?:of|off|hours?|hrs?|days?|price|full|done|way|size|marathon|sheets?|bags?|box(?:es)?|bottles?|packs?|sticks?|loaf)\b");
    private static readonly Regex TakesAmount = Rx(@"\b(?:buy|get|add|use|eat|cut|mix|drink|pour|grab|need|only|about|nearly|almost)\s+$");
    private static readonly Regex WholeNumberLast = Rx(@"\s\d{1,3}\s+$");
    private static readonly Regex EndsInAt = Rx(@"\bat\s+$");
    private static readonly Regex EndsInTake = Rx(@"\btake\s+$");
    private static readonly Regex LeadsToDay = Rx(@"^(?:due|on|from|starting)\b");
    private static readonly Regex MonthDay = Rx($@"{Lead}\b({Months})\.?\s+(\d{{1,2}})(?:st|nd|rd|th)?\b(?:,?\s+(\d{{4}})\b)?");
    private static readonly Regex DayMonth = Rx($@"{Lead}(?:\bthe\s+)?\b(\d{{1,2}})(?:st|nd|rd|th)?\s+(?:of\s+)?({Months})\b(?:,?\s+(\d{{4}})\b)?");
    /// <summary>"friday the 20th": the coming 20th, which has to be that day.</summary>
    private static readonly Regex WeekdayNth = Rx($@"{Lead}\b({FullDays}|{ShortDays})\.?,?\s+the\s+(\d{{1,2}})(?:st|nd|rd|th)?\b");

    /// <summary>"on the 15th" and "due the 15th", and "the 15th" when a time comes with it, with nothing after that makes it something else.</summary>
    private static readonly Regex NthDay = Rx($@"{Lead}(?:\b(the)\s+)(\d{{1,2}})(?:st|nd|rd|th)\b");
    private static readonly Regex DayCanEnd = Rx($@"^\s*(?:$|{TimeGap}|[,.;:!?)]|\d{{1,2}}(?:[:.]\d{{2}})?\s*(?:[ap]\.?\s?m\b|[:\u2013-]\d)|(?:at|by|from|between|around|until|till|with|for|in|if|because|noon|midday|midnight|morning|afternoon|evening|night|and(?!\s+(?:the\s+)?\d))\b)");
    private static readonly Regex Weekday = Rx($@"{Lead}\b(?:(this|next)\s+)?({FullDays})\b(?!['\u2019]s\b)");

    /// <summary>"today's reading" and "friday's quiz": the day says which one, so it stays in the title.</summary>
    private static readonly Regex TodaysThing = Rx(@"\b(today|tonight)['\u2019]s\b");
    private static readonly Regex DaysThing = Rx($@"\b(?:{Tomorrow}|{FullDays})['\u2019]s\b");
    private static readonly Regex DoesThing = Rx(@"\b(?:for|about|of|finish|do|read|review|plan|print|start|pack|write|prep|prepare|check|cook|buy|edit|send|study|submit|make)(?:\s+(?:the|my|our))?\s+$");
    private static readonly Regex ShortWeekdayLed = Rx($@"(?:\b(due|by)\s+(?:on\s+)?|\b(?:on|for)\s+|\b(this|next)\s+)\b({ShortDays})\b(?!['\u2019]s\b)\.?");
    private static readonly Regex ShortWeekdayPart = Rx($@"\b({ShortDays})\.?(?=\s+(?:morning|afternoon|evening|night|(?:of\s+)?next\s+week)\b)");
    private static readonly Regex ShortWeekdayAtTime = Rx($@"\b({ShortDays})\.?(?=\s+{TimeGap})");
    private static readonly Regex ShortWeekdayLast = Rx($@"\b({ShortDays})\.?[\s{TimeGap}]*$");

    /// <summary>What comes before SAT the test ("study for SAT", "take SAT 8am"), and after a "for sat" or "for sun" that isn't a day ("for sun hat").</summary>
    private static readonly Regex TestNext = Rx(@"\b(?:take|taking|retake|retaking|pass|book|for|about|study|studying|prep|practice|schedule|on|my)\s+$");
    private static readonly Regex WorkNext = Rx(@"\b(?:work|working|focus|focusing|early|late)\s+$");
    private static readonly Regex SatOrSunThing = Rx(@"^\s*(?:prep|tests?|exam|scores?|tutor|tutoring|practice|words|math|registration|class|course|vocab|hat|hats|cream|screen|protection|lotion|block|exposure|damage|care|salutations?|dress|shade|glasses|umbrella|visor|lamp|room|burn)\b");
    private static readonly Regex WeekNext = Rx(@"^\s*(?:next|this)\b");

    /// <summary>Words that make the short day name after them a noun or a verb: "the sun", "we sat", "get wed".</summary>
    private static readonly Regex NotADayAfter = Rx(@"\b(?:the|a|an|my|our|your|his|her|their|its|i|we|you|he|she|they|be|get|got|getting|newly)\s*$");

    /// <summary>
    /// A range such as "2-3pm", "9am to 5pm", "from 2 to 3pm" or "2:30-4", which starts at its first time. Two bare
    /// numbers ("2-3 pages", "9-5 shift") are no time: one side needs am, pm, noon or minutes.
    /// </summary>
    private static readonly Regex TimeRange = Rx(
        @"(?:\b(from|between)\s+|\b(?:at|by)\s+|@\s*)?\b(?:(noon|midday|midnight)|(\d{1,2})(?:([:.])(\d{2}))?(?:\s*([ap])\.?\s?m\b\.?)?)(\s*[-\u2013\u2014]\s*|\s+(?:to|until|till|til|and)\s+)(?:(noon|midday|midnight)|(\d{1,2})(?:([:.])(\d{2}))?(?:\s*([ap])\.?\s?m\b\.?)?)(?![a-z0-9])(?![:/.\u2013\u2014-]\d)");

    /// <summary>Words that take the number after them, so "chapters 2-3pm" and "room 2 - 3pm" aren't ranges. The second kind only counts before a spaced dash.</summary>
    private static readonly Regex NumbersLabel = Rx(@"\b(?:chapters?|ch|pages?|pgs?|pp|problems?|questions?|verses?|steps?|versions?|hw|homework|assignments?|gate|apt|units?|no|numbers?)\.?\s+$");
    private static readonly Regex NumberLabel = Rx(@"\b(?:room|rm|lab|quiz|exam|midterm|test|paper|essay|project|part|section|sec|week|module|lesson|lecture|level|grade|floor|bus|route|platform|track|flight|building|suite|phase|round|game|episode|season|day|group|team|draft|item|task|act|set)\.?\s+$");

    /// <summary>"move it from 2 to 3pm" is a change of time, and in "bring 2 to 3pm meeting" the 2 is a count.</summary>
    private static readonly Regex MovesTime = Rx(@"^\s*(?:please\s+)?(?:move|reschedule|change|push|postpone|switch|bump)\b");
    private static readonly Regex CountsNext = Rx(@"\b(?:add|bring|invite|send|give|drop|assign)\s+$");

    private static readonly Regex TimeWord = Rx(@"(?:\b(?:at|by)\s+|@\s*)?\b(noon|midday|midnight)\b");
    private static readonly Regex TimeHalf = Rx(@"(?:\b(?:at|by)\s+|@\s*)?\b(\d{1,2})(?:[:.](\d{2}))?\s*([ap])\.?\s?m\b\.?");
    private static readonly Regex TimeColon = Rx(@"(?:\b(?:at|by)\s+|@\s*)?\b(\d{1,2}):(\d{2})\b");
    private static readonly Regex TimeAt = Rx(@"(?:\bat\s+|@\s*)(\d{1,2})(?:\s*o'?clock)?\b(?![:/.-]?\d)(?!\s*(?:%|st\b|nd\b|rd\b|th\b))");
    private static readonly Regex Period = Rx(@"\b(?:in\s+the\s+(morning|afternoon|evening)|at\s+(night))\b");

    /// <summary>The part of the day right after a day that was taken out ("saturday night"), or "this evening" with a time.</summary>
    private static readonly Regex PartAfterDay = Rx($@"{DayGap}[\s{TimeGap}]+(morning|afternoon|evening|night)\b(?!['\u2019])");
    private static readonly Regex PartFirst = Rx($@"^\s*{DayGap}\s+(?:morning|afternoon|evening|night)\b");
    private static readonly Regex ToNext = Rx(@"^\s+to\b");
    private static readonly Regex ThisPart = Rx(@"\bthis\s+(morning|afternoon|evening)\b(?!['\u2019])");

    /// <summary>
    /// Words for a day the parser can't read, left in a line that has a time. The time must not make it today then:
    /// "lunch next week at noon", "dentist on the 15th of next month at 3".
    /// </summary>
    private static readonly Regex UnreadNth = Rx(@"\b((?:on|by|due|for|from|starting)\s+)?the\s+\d{1,2}(?:st|nd|rd|th)\b");
    private static readonly Regex NthOfThings = Rx(@"^\s*(?:floor|street|st|ave|avenue|time|row|page|chapter|hole|level|try|attempt|round|period|one|line|shelf|half|quarter|draft|version|step|part|set|inning|stop|door|house|exit|platform|place|grad(?:e|ers?)|graders?|birthday|anniversary|edition|section|unit|lab|quiz|exam|test|paper|problem|question)s?\b");
    private static readonly Regex UnreadDay = Rx($@"\b(?:(?:next|this)\s+(?:week|weekend)|the\s+weekend|next\s+(?:month|year|semester)|(?:on|by|due)\s+(?:0?[1-9]|1[0-2])-(?:0?[1-9]|[12]\d|3[01])|in\s+(?:{Months})|in\s+(?:a\s+)?(?:few|couple(?:\s+of)?|several|{Numbers})\s+(?:days|weeks|months?|years?))\b(?!['\u2019%/-])");
    private static readonly Regex NothingBefore = Rx($@"^[\s{TimeGap}]*$");

    private static readonly Regex DueWord = Rx(@"\bdue\b");

    /// <summary>A title that is an exam ("chem exam 2", "midterm in room 204"), not one that only mentions it ("exam booklet").</summary>
    private static readonly Regex ExamItself = Rx(@"\b(?:exam|midterm)s?(?:\s+(?:exam|test))?(?:\s+(?:#?\d{1,2}|[ivx]{1,4}|one|two|three|four))?\s*(?:$|[,.;:!?(&/-]|(?:in|at|on|with|for|of|and|or|by|room|rm|ch|chapters?|covering|units?|part)\b)");

    /// <summary>Work around an exam ("study for chem exam", "email prof about midterm") and a checkup ("eye exam").</summary>
    private static readonly Regex NotAnExam = Rx(
        @"^(?:study|review|email|ask|register|sign\s+up|return|pick\s+up|grade|call|text|message|tell|prep|prepare|cram|practice|schedule|reschedule|book|print|buy|get|read|finish|send|talk|check|look|submit|pay|go\s+over|plan|post|upload|create|cancel|bring|pack|drop|find|move|confirm|organi[sz]e)\b|\b(?:for|about|after|before|until|from|during)\s+(?:[a-z0-9'\u2019&-]+\s+){0,4}(?:exam|midterm)|\b(?:eye|vision|hearing|physical|dental|skin|medical|breast|prostate|pelvic|wellness|annual|vet|driving|driver'?s|road)\s+exam");
    private static readonly Regex LeadingFiller = Rx(@"^(?:to|about|that|and)\s+");
    private static readonly Regex TrailingFiller = Rx(@"\s+(?:and|on|at|by|for)$");
    private static readonly Regex EndsInFiller = Rx(@"\s(?:and|on|at|by|for)[\s,;:.!-]*$");
    private static readonly Regex FillerBeforeTime = Rx($@"\s(?:on|at|by|for)\s*{TimeGap}\s*$");

    /// <summary>The end of a sentence, left alone once the day or time before it was taken out: "Call the bank .", "Dentist . Bring".</summary>
    private static readonly Regex LooseStop = Rx(@"\s+[.!?]+$");
    private static readonly Regex LooseStopInside = Rx(@"\s+([.!?])(?=\s)");
    private static readonly Regex Spaces = new(@"\s+", RegexOptions.CultureInvariant);

    private static readonly Dictionary<string, DayOfWeek> Weekdays = new()
    {
        ["mon"] = DayOfWeek.Monday,
        ["tue"] = DayOfWeek.Tuesday,
        ["tus"] = DayOfWeek.Tuesday,
        ["teu"] = DayOfWeek.Tuesday,
        ["wed"] = DayOfWeek.Wednesday,
        ["wen"] = DayOfWeek.Wednesday,
        ["thu"] = DayOfWeek.Thursday,
        ["thr"] = DayOfWeek.Thursday,
        ["fri"] = DayOfWeek.Friday,
        ["fir"] = DayOfWeek.Friday,
        ["sat"] = DayOfWeek.Saturday,
        ["sun"] = DayOfWeek.Sunday,
    };

    private static readonly string[] MonthNames = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"];

    /// <summary>Reads a line at the given moment, seen as the wall clock in <paramref name="zone"/>.</summary>
    public static LocalCaptureResult Parse(string typed, DateTimeOffset now, TimeZoneInfo zone) =>
        Parse(typed, TimeZoneInfo.ConvertTime(now, zone).DateTime);

    /// <summary>Reads a line at the given local wall-clock time.</summary>
    public static LocalCaptureResult Parse(string typed, DateTime now)
    {
        var raw = typed.Trim();
        if (raw.Length == 0)
        {
            return new LocalCaptureResult.Empty();
        }

        // A long capture is titled by its first sentence, and the whole text is kept as the item's body.
        var (head, body) = CaptureTitle.Shorten(raw);

        // A phone's keyboard and a voice note end a line with a stop.
        if (body is null && raw.TrimEnd('.', '!').TrimEnd() is { Length: > 0 } line)
        {
            head = line;
        }

        try
        {
            return new LocalCaptureResult.Added(Read(head, now) with { Body = body });
        }
        catch (HintException hint)
        {
            return new LocalCaptureResult.Hint(hint.Message);
        }
    }

    /// <summary>
    /// The patterns as the phone writes them. .NET's \d also matches other scripts' digits, which the phone's don't
    /// and which wouldn't parse as numbers, so it's kept to 0 to 9.
    /// </summary>
    private static Regex Rx(string pattern) =>
        new(pattern.Replace(@"\d", "[0-9]", StringComparison.Ordinal), RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    /// <summary>An hour typed with no am or pm. Which half of the day it means is worked out once the day is known.</summary>
    private readonly record struct Clock(int Hour, int Minute, bool Exact);

    private sealed class HintException(string message) : Exception(message);

    /// <summary>The line as it's worked through: each pattern found is taken out, and what's left is the title.</summary>
    private sealed class Work(string text)
    {
        public string Text { get; private set; } = text;

        public Match? Take(Regex regex) => Take(regex, static (_, _, _) => true);

        /// <summary>Takes the first match <paramref name="accept"/> agrees to, given the text before and after it.</summary>
        public Match? Take(Regex regex, Func<Match, string, string, bool> accept) => Take(regex, accept, " ");

        /// <summary>Takes a time, leaving <see cref="TimeGap"/> where it was.</summary>
        public Match? TakeTime(Regex regex, Func<Match, string, string, bool>? accept = null)
        {
            var match = Take(regex, accept ?? (static (_, _, _) => true), $" {TimeGap} ");
            IsTimeLed = match is null ? IsTimeLed : "@abf".Contains(char.ToLowerInvariant(match.Value[0]), StringComparison.Ordinal);
            return match;
        }

        /// <summary>Whether the time taken had its own "at", so a word before it isn't the time's.</summary>
        public bool IsTimeLed { get; private set; }

        /// <summary>Takes a day, leaving <see cref="DayGap"/> where it was.</summary>
        public Match? TakeDay(Regex regex, Func<Match, string, string, bool>? accept = null) =>
            Take(regex, accept ?? (static (_, _, _) => true), $" {DayGap} ");

        /// <summary>Takes out just this part of the text.</summary>
        public void Cut(Group part) => Text = Text[..part.Index] + " " + Text[(part.Index + part.Length)..];

        /// <summary>Puts back a word that went with the day.</summary>
        public void KeepBeforeDay(string word) => Text = Text.Replace(DayGap, $"{word} {DayGap}", StringComparison.Ordinal);

        /// <summary>Takes a match as the others do, leaving <paramref name="gap"/> in its place.</summary>
        public Match? Take(Regex regex, Func<Match, string, string, bool> accept, string gap)
        {
            for (var match = regex.Match(Text); match.Success; match = match.NextMatch())
            {
                var before = Text[..match.Index];
                var after = Text[(match.Index + match.Length)..];
                if (accept(match, before, after))
                {
                    Text = before + gap + after;
                    return match;
                }
            }

            return null;
        }
    }

    private static LocalCapture Read(string head, DateTime now)
    {
        var today = DateOnly.FromDateTime(now);
        var work = new Work($" {head} ");

        int? repeatMinutes = work.Take(KeepReminding) is not null ? KeepRemindingMinutes : null;
        var remindMe = work.Take(RemindMe) is not null;
        var wantsReminder = remindMe || repeatMinutes is not null;

        // Repeats come first, since "every monday" holds a weekday too.
        Recurrence? recurrence = null;
        DayOfWeek? anchorWeekday = null;
        int? anchorDay = null;
        bool? evening = null;
        var isAfternoon = false;
        if (work.Take(WeekdayOfMonth) is { } ofMonth)
        {
            throw new HintException(ofMonth.Groups[1].Length + ofMonth.Groups[2].Length > 0 ? RepeatHint : DateHint);
        }

        if (work.Take(EveryNthWeekday) is not null)
        {
            throw new HintException(RepeatHint);
        }

        if (work.Take(EveryDays) is not null)
        {
            throw new HintException(RepeatDaysHint);
        }

        if (work.Take(EveryN) is { } everyN)
        {
            var interval = Number(everyN.Groups[1].Value);
            recurrence = new Recurrence(UnitOf(everyN.Groups[2].Value), Math.Max(interval, 1));
        }
        else if (work.TakeDay(EveryWeekday) is { } everyWeekday)
        {
            recurrence = new Recurrence(RecurrenceUnit.Week, everyWeekday.Groups[1].Length > 0 ? 2 : 1);
            anchorWeekday = WeekdayOf(everyWeekday.Groups[2].Value);
        }
        else if ((work.Take(NthOfMonth, (match, before, _) => SaysDayOfMonth.IsMatch(match.Value) && !"$.,".Contains(before[^1], StringComparison.Ordinal)) ?? work.Take(MonthOnNth)) is { } nth)
        {
            var day = Number(nth.Groups[1].Value);
            if (day is < 1 or > 31)
            {
                throw new HintException(DateHint);
            }

            recurrence = new Recurrence(RecurrenceUnit.Month, 1, day);
            anchorDay = day;
        }
        else if ((work.Take(EveryUnit) ?? work.Take(Adverb, SaysHowOften)) is { } unit)
        {
            var word = unit.Groups[1].Value.ToLowerInvariant();
            recurrence = new Recurrence(UnitOf(word), word.StartsWith("bi", StringComparison.Ordinal) ? 2 : 1);

            // "every night at 10" is 10 at night, and "every morning at 8" is 8 in the morning.
            evening = word switch
            {
                "morning" => false,
                "afternoon" or "evening" or "night" or "nightly" => true,
                _ => null,
            };
            isAfternoon = word == "afternoon";
        }

        DateOnly? date = null;
        Clock? clock = null;
        var deadline = false;

        // The weekday named, when it's one that "next week" beside it can move, and whether "on" came before it.
        DayOfWeek? named = null;
        var isTomorrow = false;
        var namedAfterOn = false;

        void LeadWord(Match match)
        {
            if (match.Groups[1].Value.Length > 0)
            {
                deadline = true;
            }

            // "remind me rent is due friday" is a reminder that rent is due.
            if (remindMe && IsWord(match.Groups[1], "due"))
            {
                work.KeepBeforeDay("due");
            }
        }

        // "friday in two weeks" and "in two weeks on friday": the weekday is taken first, leaving the weeks to count.
        DayOfWeek? beside = null;
        if (WeekdayInWeeks.Match(work.Text) is { Success: true } inWeeks)
        {
            var name = inWeeks.Groups[1].Length > 0 ? inWeeks.Groups[1] : inWeeks.Groups[2];
            beside = WeekdayOf(name.Value);
            work.Cut(name);
        }

        // "in 20 minutes" and "in 2 hours" are a moment; "in 3 days" is a day.
        if (work.Take(InHalfHour) is not null)
        {
            var at = now.AddMinutes(30);
            date = DateOnly.FromDateTime(at);
            clock = new Clock(at.Hour, at.Minute, true);
        }
        else if ((work.Take(SpanFromNow, (_, before, _) => !Lasts(before)) ?? work.Take(InSpan)) is { } span)
        {
            var count = Number(span.Groups[1].Value);
            var spanUnit = span.Groups[2].Value.ToLowerInvariant();
            if (spanUnit.StartsWith("min", StringComparison.Ordinal) || spanUnit.StartsWith('h'))
            {
                var at = spanUnit.StartsWith('h') ? now.AddHours(count) : now.AddMinutes(count);
                date = DateOnly.FromDateTime(at);
                clock = new Clock(at.Hour, at.Minute, true);
            }
            else
            {
                // "friday in two weeks" is that week's Friday.
                date = AddSpan(beside is { } day ? NextWeekday(day, false, today) : today, count, spanUnit);
            }
        }

        if (date is null)
        {
            // The span is counted once the day is known. "on" stays in its place, so a short day name is still read.
            if (work.Take(VagueSpanFromDay) is not null || work.Take(SpanFromDay, (_, before, _) => EndsInRange.IsMatch(before)) is not null)
            {
                throw new HintException(DateHint);
            }

            var fromDay = work.Take(
                SpanFromDay,
                (match, before, _) => !Lasts(before) && (!IsWord(match.Groups[1], "the") || IsWord(match.Groups[2], "day")),
                " on ");

            if (work.TakeDay(DayAfterTomorrow) is { } dayAfter)
            {
                LeadWord(dayAfter);
                date = today.AddDays(2);
            }
            else if (work.TakeDay(TodayWord) is { } todayMatch)
            {
                LeadWord(todayMatch);
                date = today;
                if (todayMatch.Groups[2].Value.Equals("tonight", StringComparison.OrdinalIgnoreCase))
                {
                    evening = true;
                }
            }
            else if (work.TakeDay(TomorrowWord) is { } tomorrow)
            {
                LeadWord(tomorrow);
                isTomorrow = true;
                date = today.AddDays(1);
            }
            else if (work.TakeDay(Iso) is { } iso)
            {
                LeadWord(iso);
                date = MakeDate(Number(iso.Groups[2].Value), Number(iso.Groups[3].Value), Number(iso.Groups[4].Value), today);
            }
            else if (work.TakeDay(Slashed, IsSlashedDay) is { } slashed)
            {
                LeadWord(slashed);
                int? year = slashed.Groups[4].Value.Length > 0 ? Number(slashed.Groups[4].Value) : null;
                if (year < 100)
                {
                    year += 2000;
                }

                date = MakeDate(year, Number(slashed.Groups[2].Value), Number(slashed.Groups[3].Value), today);
            }
            else if (work.TakeDay(MonthDay) is { } monthDay)
            {
                LeadWord(monthDay);
                date = MakeDate(OptionalNumber(monthDay.Groups[4].Value), MonthOf(monthDay.Groups[2].Value), Number(monthDay.Groups[3].Value), today);
            }
            else if (work.TakeDay(DayMonth) is { } dayMonth)
            {
                LeadWord(dayMonth);
                date = MakeDate(OptionalNumber(dayMonth.Groups[4].Value), MonthOf(dayMonth.Groups[3].Value), Number(dayMonth.Groups[2].Value), today);
            }
            else if (work.TakeDay(WeekdayNth) is { } weekdayNth)
            {
                LeadWord(weekdayNth);
                date = ComingDay(Number(weekdayNth.Groups[3].Value), WeekdayOf(weekdayNth.Groups[2].Value), today);
            }
            else if (work.TakeDay(Weekday) is { } weekday)
            {
                LeadWord(weekday);
                named = IsNext(weekday.Groups[2].Value) ? null : WeekdayOf(weekday.Groups[3].Value);
                namedAfterOn = weekday.Value.StartsWith("on", StringComparison.OrdinalIgnoreCase);
                date = NextWeekday(WeekdayOf(weekday.Groups[3].Value), IsNext(weekday.Groups[2].Value), today);
            }
            else if (work.TakeDay(ShortWeekdayLed, IsLedShortDay) is { } shortLed)
            {
                LeadWord(shortLed);
                named = IsNext(shortLed.Groups[2].Value) ? null : WeekdayOf(shortLed.Groups[3].Value);
                namedAfterOn = shortLed.Value.StartsWith("on", StringComparison.OrdinalIgnoreCase);
                date = NextWeekday(WeekdayOf(shortLed.Groups[3].Value), IsNext(shortLed.Groups[2].Value), today);
            }
            else if (work.TakeDay(NthDay, IsNthDay) is { } nthDay)
            {
                LeadWord(nthDay);
                date = ComingDay(Number(nthDay.Groups[3].Value), null, today);
            }
            else if (work.TakeDay(ShortWeekdayPart, (_, before, _) => !NotADayAfter.IsMatch(before)) is { } shortPart)
            {
                named = WeekdayOf(shortPart.Groups[1].Value);
                date = NextWeekday(WeekdayOf(shortPart.Groups[1].Value), false, today);
            }
            else if (ShortDayLast(work, more: false) is { } shortLast)
            {
                named = shortLast;
                date = NextWeekday(shortLast, false, today);
            }

            if (fromDay is not null)
            {
                var counted = date ?? throw new HintException(DateHint);
                named = null;
                var isBefore = fromDay.Groups[3].Value.Length > 0;
                date = AddSpan(counted, Number(fromDay.Groups[1].Value) * (isBefore ? -1 : 1), fromDay.Groups[2].Value.ToLowerInvariant());
                if (isBefore && date < today)
                {
                    throw new HintException(DateHint);
                }
            }
        }

        if (clock is null)
        {
            if (work.TakeTime(TimeRange, (match, before, _) => RangeStart(match, before) is not null) is { } range)
            {
                clock = RangeStart(range, "");
            }
            else if (work.TakeTime(TimeWord) is { } word)
            {
                clock = word.Groups[1].Value.Equals("midnight", StringComparison.OrdinalIgnoreCase) ? new Clock(0, 0, true) : new Clock(12, 0, true);
            }
            else if (work.TakeTime(TimeHalf) is { } half)
            {
                var hour = Number(half.Groups[1].Value);
                var minute = OptionalNumber(half.Groups[2].Value) ?? 0;
                if (hour is < 1 or > 12 || minute > 59)
                {
                    throw new HintException(TimeHint);
                }

                clock = new Clock((hour % 12) + (half.Groups[3].Value.Equals("p", StringComparison.OrdinalIgnoreCase) ? 12 : 0), minute, true);
            }
            else if (work.TakeTime(TimeColon) is { } colon)
            {
                var hour = Number(colon.Groups[1].Value);
                var minute = Number(colon.Groups[2].Value);
                if (hour > 23 || minute > 59)
                {
                    throw new HintException(TimeHint);
                }

                clock = new Clock(hour, minute, hour == 0 || hour > 12 || colon.Groups[1].Value.StartsWith('0'));
            }
            else if (work.TakeTime(TimeAt) is { } at)
            {
                var hour = Number(at.Groups[1].Value);
                if (hour > 23)
                {
                    throw new HintException(TimeHint);
                }

                clock = new Clock(hour, 0, hour == 0 || hour > 12);
            }

            // With no time to settle, "take the pill in the morning" keeps its words.
            if (clock is not null && work.Take(Period) is { } period)
            {
                evening = !period.Groups[1].Value.Equals("morning", StringComparison.OrdinalIgnoreCase);
                isAfternoon = period.Groups[1].Value.Equals("afternoon", StringComparison.OrdinalIgnoreCase);
            }

            // "saturday night at 9" and "this evening at 8". With no time, or one that doesn't fit, the word stays.
            if (clock is { } read)
            {
                var part = work.TakeDay(PartAfterDay, (match, _, _) => Fits(match.Groups[1].Value, read));
                if (part is null && date is null && recurrence is null)
                {
                    part = work.Take(ThisPart, (match, _, _) => Fits(match.Groups[1].Value, read));
                    date = part is null ? null : today;
                }

                if (part is not null)
                {
                    evening = !part.Groups[1].Value.Equals("morning", StringComparison.OrdinalIgnoreCase);
                    isAfternoon = part.Groups[1].Value.Equals("afternoon", StringComparison.OrdinalIgnoreCase);
                }

                if (isAfternoon && read.Hour == 12)
                {
                    clock = read with { Exact = true };
                }
            }
        }

        // "dentist fri 3pm": once the time is out, a short day name that ends the line is the day.
        if (date is null && clock is not null && (ShortDayLast(work, more: true) ?? ShortDayBeforeTime(work)) is { } dayBeforeTime)
        {
            named = dayBeforeTime;
            date = NextWeekday(dayBeforeTime, false, today);
        }

        // "finish today's reading" is for today, with its words kept.
        if (date is null && recurrence is null && TodaysThing.Match(work.Text) is { Success: true } todays)
        {
            date = today;
            evening ??= IsWord(todays.Groups[1], "tonight") ? true : null;
        }

        if (named is { } dayName && work.Take(WeekBesideDay, IsBesideDay) is { } week)
        {
            if (week.Groups[3].Length == 0)
            {
                date = InNextWeek(dayName, week.Groups[2].Length > 0 ? 1 : 0, today);
            }
        }

        static bool Lasts(string before) => EndsInRange.IsMatch(before) || (LastsFor.IsMatch(before) && !SetFor.IsMatch(before));

        // An unled 1st to 5th may be the first to the fifth of something, so it takes "on" or "due" to be a day.
        bool IsNthDay(Match match, string before, string after) =>
            Number(match.Groups[3].Value) is >= 1 and <= 31
            && DayCanEnd.IsMatch(after)
            && (match.Groups[2].Index > match.Index || (Number(match.Groups[3].Value) > 5 && HasTime(work.Text)));

        bool IsBesideDay(Match match, string before, string after) =>
            EndsAtDay.IsMatch(before)
            || (StartsAtDay.IsMatch(after) && !WeekAsTopic.IsMatch(before) && !(namedAfterOn && EndsInFor.IsMatch(before)));

        if (recurrence is null && (((date is not null || clock is not null) && UnreadRepeat.IsMatch(work.Text)) || (date is null && clock is not null && PluralWeekday.IsMatch(work.Text))))
        {
            throw new HintException(RepeatHint);
        }

        if (date is null && recurrence is null && clock is not null && NamesUnreadDay(work.Text))
        {
            throw new HintException(DateHint);
        }

        if (date is not null && !remindMe && work.Take(DueWord) is not null)
        {
            deadline = true;
        }

        // "remind me tomorrow morning to call jo" is to call jo, not "morning to call jo".
        if (clock is null)
        {
            work.Take(PartFirst, (_, _, after) => isTomorrow || ToNext.IsMatch(after));
        }

        // "log on" and "stop by at 5" end in a word that was typed as part of it, not one left behind by a day.
        var keepsLast = EndsInFiller.IsMatch(head) || (work.IsTimeLed && FillerBeforeTime.IsMatch(work.Text));
        var left = work.Text.Replace(DayGap, " ", StringComparison.Ordinal).Replace(TimeGap, " ", StringComparison.Ordinal);
        var title = Tidy(left, wantsReminder, keepsLast);
        title = Capitalize(title.Length == 0 ? head.Trim() : title);
        var exam = ExamItself.IsMatch(title) && !NotAnExam.IsMatch(title);

        // Which day and time it is, now that everything's been read.
        TimeOnly? time = null;
        if (recurrence is not null)
        {
            // "daily at 8" is 8 in the morning every day, even once today's has gone.
            time = clock is { } first ? Sensible(first, evening) : null;

            // "every friday night at 12" is the midnight that ends Friday.
            if (evening == true && time == TimeOnly.MinValue && anchorWeekday is { } night)
            {
                anchorWeekday = (DayOfWeek)(((int)night + 1) % 7);
            }

            // A monthly repeat keeps the day it starts from, so the 31st stays the 31st after a short month.
            if (recurrence.Unit == RecurrenceUnit.Month && anchorDay is null)
            {
                recurrence = new Recurrence(RecurrenceUnit.Month, Math.Max(recurrence.Interval, 1), (date ?? today).Day);
            }

            date = FirstDate(recurrence, anchorWeekday, anchorDay, date, time, now);
        }
        else if (clock is { } firstClock)
        {
            if (date is { } given)
            {
                time = ResolveOn(firstClock, evening, given, now) ?? Sensible(firstClock, evening);

                // Midnight at night is the one that ends that day: "at 12 tonight" is the start of tomorrow.
                if (evening == true && time == TimeOnly.MinValue)
                {
                    date = given.AddDays(1);
                }
            }
            else
            {
                // A time with no day is the next time it comes round: today, or tomorrow once it has passed.
                var todayAt = ResolveOn(firstClock, evening, today, now);
                if (todayAt is { } ahead && today.ToDateTime(ahead) > now)
                {
                    date = today;
                    time = ahead;
                }
                else
                {
                    date = today.AddDays(1);
                    time = ResolveOn(firstClock, evening, date.Value, now) ?? Sensible(firstClock, evening);
                }
            }
        }

        var kind =
            recurrence is not null ? ItemKind.Reminder
            : deadline && date is not null && !remindMe ? ItemKind.Deadline
            : exam && date is not null && !wantsReminder ? ItemKind.Exam
            : wantsReminder && (date is not null || repeatMinutes is not null) ? ItemKind.Reminder
            : time is not null ? ItemKind.Reminder
            : ItemKind.Task;
        return new LocalCapture(kind, title, null, date, time, recurrence, repeatMinutes);
    }

    /// <summary>
    /// Whether "weekly" is a repeat, not part of the thing's name. "Cancel monthly subscription" and "submit weekly
    /// report friday" are done once, but "take my daily pill at 8am" and "weekly meeting friday 3pm" come back.
    /// </summary>
    private static bool SaysHowOften(Match match, string before, string after)
    {
        if (before.EndsWith('-') || after.StartsWith('-'))
        {
            return false;
        }

        return AfterAdverb.IsMatch(after)
            || (HasTime(after) && (string.IsNullOrWhiteSpace(before) || IsWord(match, "daily") || IsWord(match, "nightly")));
    }

    private static bool HasTime(string text) => TimeWord.IsMatch(text) || TimeHalf.IsMatch(text) || TimeColon.IsMatch(text) || TimeAt.IsMatch(text);

    /// <summary>Whether a day the parser can't read is left in the text, where it's when to do it rather than what to do.</summary>
    private static bool NamesUnreadDay(string text)
    {
        return Any(DaysThing, (_, before, _) => !DoesThing.IsMatch(before))
            || Any(UnreadNth, (match, _, after) => match.Groups[1].Length > 0 ? !NthOfThings.IsMatch(after) : DayCanEnd.IsMatch(after))
            || Any(UnreadDay, (_, before, after) => !WeekAsTopic.IsMatch(before) && (DayCanEnd.IsMatch(after) || NothingBefore.IsMatch(before)));

        bool Any(Regex regex, Func<Match, string, string, bool> accept) =>
            regex.Matches(text).Any(match => accept(match, text[..match.Index], text[(match.Index + match.Length)..]));
    }

    /// <summary>SAT in capitals, in a line that isn't all capitals, is likely the test.</summary>
    private static bool IsSatTest(string day, string before, string after) => day == "SAT" && (before + after).Any(char.IsLower);

    /// <summary>
    /// Whether a short name after "on", "for" or "due" is a day. "Study for SAT" is about the test, and "shop for sun hat"
    /// about a hat. With a time in the line, only a known thing after it says so, since "food for sat party at 3pm" is a day.
    /// </summary>
    private static bool IsLedShortDay(Match match, string before, string after)
    {
        var day = match.Groups[3].Value;
        var isFor = match.Value.StartsWith("for", StringComparison.OrdinalIgnoreCase);
        var isOn = match.Value.StartsWith("on", StringComparison.OrdinalIgnoreCase);
        if (IsSatTest(day, before, after) && (isFor || (isOn && WorkNext.IsMatch(before))))
        {
            return false;
        }

        if (!isFor || !(day.Equals("sat", StringComparison.OrdinalIgnoreCase) || day.Equals("sun", StringComparison.OrdinalIgnoreCase)))
        {
            return true;
        }

        return !SatOrSunThing.IsMatch(after) && (DayCanEnd.IsMatch(after) || WeekNext.IsMatch(after) || HasTime(before + after));
    }

    /// <summary>
    /// Whether "11/14" is a day. "24/7" and "50/50" aren't, and neither is a fraction with something to show it's an
    /// amount: "1/2 gallon milk", "3/4 of chapter 5", "1 1/2 cups". Alone, 1/2 is January 2.
    /// </summary>
    private static bool IsSlashedDay(Match match, string before, string after)
    {
        var (month, day) = (Number(match.Groups[2].Value), Number(match.Groups[3].Value));
        if (match.Groups[4].Length > 0)
        {
            return true;
        }

        if ((month, day) == (24, 7) || (month == day && month > 12))
        {
            return false;
        }

        if (month >= day)
        {
            return true;
        }

        if (MeasureNext.IsMatch(after))
        {
            return false;
        }

        if (day is not (2 or 3 or 4 or 5 or 6 or 8 or 16) || LeadsToDay.IsMatch(match.Value))
        {
            return true;
        }

        if (PartNext.IsMatch(after))
        {
            return EndsInTake.IsMatch(before);
        }

        if (TakesAmount.IsMatch(before))
        {
            return DayCanEnd.IsMatch(after);
        }

        // "size 8 1/2", but the 2 in "quiz 2 3/4" and the 3 in "at 3 3/4" belong to the word before them.
        return WholeNumberLast.Match(before) is not { Success: true } whole
            || NumberLabel.IsMatch(before[..(whole.Index + 1)])
            || NumbersLabel.IsMatch(before[..(whole.Index + 1)])
            || EndsInAt.IsMatch(before[..(whole.Index + 1)]);
    }

    /// <summary>Whether a part of the day can hold the time: "saturday morning" can't hold 3pm, and a bare hour fits any.</summary>
    private static bool Fits(string part, Clock clock) => !clock.Exact || part.ToLowerInvariant() switch
    {
        "morning" => clock.Hour < 12,
        "afternoon" => clock.Hour is >= 12 and < 18,
        "evening" => clock.Hour is 0 or >= 16,
        _ => clock.Hour is < 5 or >= 17,
    };

    /// <summary>
    /// When a range starts, or null when the two numbers aren't one. A start with no am or pm takes the end's, or the
    /// other half when that would put it after the end: "2-3pm" is 2 in the afternoon and "9-5pm" is 9 in the morning.
    /// </summary>
    private static Clock? RangeStart(Match match, string before)
    {
        string Group(int number) => match.Groups[number].Value.ToLowerInvariant();
        var separator = Group(7);
        var joined = separator.Trim();
        var isDash = joined is "-" or "\u2013" or "\u2014";
        var isSpaced = separator != joined;
        var isLed = Group(1).Length > 0;
        if (before.Length > 0 && (char.IsAsciiDigit(before[^1]) || "$#/.:-\u2013\u2014".Contains(before[^1], StringComparison.Ordinal)))
        {
            return null;
        }

        var joins = joined == "and" ? Group(1) == "between" : isDash || !MovesTime.IsMatch(before);
        if (!joins)
        {
            return null;
        }

        var start = Exact(Group(2), Group(3), Group(5), Group(6));
        var end = Exact(Group(8), Group(9), Group(11), Group(12));
        var endHour = OptionalNumber(Group(9)) ?? 0;
        var endMinute = OptionalNumber(Group(11)) ?? 0;
        var endHasColon = Group(10) == ":";
        if (Group(2).Length > 0 || Group(6).Length > 0)
        {
            // "2pm-3" is a range, but in "2pm - 3 people" the 3 may be anything.
            var endsInTime = end is not null || (Group(12).Length == 0 && endHour is >= 1 and <= 12 && endMinute <= 59 && (endHasColon || !isSpaced || isLed));
            return start is { } known && endsInTime ? new Clock(known / 60 % 24, known % 60, true) : null;
        }

        var hour = Number(Group(3));
        var minute = OptionalNumber(Group(5)) ?? 0;
        var hasColon = Group(4) == ":";
        if (minute > 59
            || (!hasColon && (NumbersLabel.IsMatch(before) || (isDash && isSpaced && NumberLabel.IsMatch(before))))
            || (!isDash && !isLed && CountsNext.IsMatch(before)))
        {
            return null;
        }

        var canBeMorning = hour is >= 5 and <= 11;
        if (end is { } until)
        {
            if (hour is < 1 or > 12)
            {
                return null;
            }

            var half = until >= 12 * 60 ? 12 * 60 : 0;
            var same = (hour % 12 * 60) + half + minute;
            var from = same < until ? same : canBeMorning ? (same + (12 * 60)) % (24 * 60) : (int?)null;
            return from is { } at ? new Clock(at / 60, at % 60, true) : null;
        }

        // With no am or pm on either side, "2:30-4" and "14:00-15:30" are times and "2-3" may be anything.
        if (Group(12).Length > 0 || (!hasColon && !endHasColon) || hour > 23 || endHour > 23 || endMinute > 59)
        {
            return null;
        }

        var isExact = hour is 0 or > 12 || Group(3).StartsWith('0') || (endHasColon && endHour > 12);
        if (isExact ? hour > endHour : endHour is < 1 or > 12 || ((hour % 12 * 60) + minute >= (endHour % 12 * 60) + endMinute && !canBeMorning))
        {
            return null;
        }

        return new Clock(hour, minute, isExact);

        // Minutes into the day, with midnight as the end of it, or null with no am, pm or word, or when there's no such time.
        static int? Exact(string word, string hourText, string minuteText, string half)
        {
            if (word.Length > 0)
            {
                return word == "midnight" ? 24 * 60 : 12 * 60;
            }

            var (h, m) = (OptionalNumber(hourText) ?? 0, OptionalNumber(minuteText) ?? 0);
            if (half.Length == 0 || h is < 1 or > 12 || m > 59)
            {
                return null;
            }

            var at = (h % 12 * 60) + m + (half == "p" ? 12 * 60 : 0);
            return at == 0 ? 24 * 60 : at;
        }
    }

    /// <summary>
    /// The time a bare hour means on <paramref name="day"/>: "at 4" is 4 in the afternoon, "at 9" is 9 in the
    /// morning unless that's gone today and 9 in the evening isn't. Returns null when no sensible reading is still
    /// ahead on a day that's today.
    /// </summary>
    private static TimeOnly? ResolveOn(Clock clock, bool? evening, DateOnly day, DateTime now)
    {
        var choices = Readings(clock, evening);
        if (day != DateOnly.FromDateTime(now))
        {
            return choices[0];
        }

        foreach (var choice in choices)
        {
            if (day.ToDateTime(choice) > now)
            {
                return choice;
            }
        }

        return null;
    }

    /// <summary>The first reading, for a day that's already gone or has none left.</summary>
    private static TimeOnly Sensible(Clock clock, bool? evening) => Readings(clock, evening)[0];

    /// <summary>The readings of an hour, earliest first: morning ones from 8 to noon, and evening ones up to 10 at night.</summary>
    private static List<TimeOnly> Readings(Clock clock, bool? evening)
    {
        var (hour, minute, exact) = clock;
        if (exact)
        {
            return [new TimeOnly(hour, minute)];
        }

        switch (evening)
        {
            case true:
                return [new TimeOnly(hour == 12 ? 0 : hour + 12, minute)];
            case false:
                return [new TimeOnly(hour % 12, minute)];
        }

        var readings = new List<TimeOnly>();
        if (hour is >= 8 and <= 12)
        {
            readings.Add(new TimeOnly(hour, minute));
        }

        if (hour is >= 1 and <= 10)
        {
            readings.Add(new TimeOnly(hour + 12, minute));
        }

        return readings.Count > 0 ? readings : [new TimeOnly(hour % 24, minute)];
    }

    /// <summary>A repeat's first date: the next one to come, which is today when today's is still ahead.</summary>
    private static DateOnly FirstDate(Recurrence recurrence, DayOfWeek? weekday, int? dayOfMonth, DateOnly? given, TimeOnly? time, DateTime now)
    {
        var today = DateOnly.FromDateTime(now);
        var todayCounts = ReminderPlan.DueMoment(today, time) > now;
        if (given is { } day)
        {
            return day;
        }

        if (weekday is { } wanted)
        {
            var ahead = ((int)wanted - (int)today.DayOfWeek + 7) % 7;
            return ahead == 0 && !todayCounts ? today.AddDays(7) : today.AddDays(ahead);
        }

        if (dayOfMonth is { } nth)
        {
            var thisMonth = DayIn(today.Year, today.Month, nth);
            if (thisMonth > today || (thisMonth == today && todayCounts))
            {
                return thisMonth;
            }

            var next = today.AddMonths(1);
            return DayIn(next.Year, next.Month, nth);
        }

        return todayCounts ? today : recurrence.Next(today, today);
    }

    /// <summary>The given day of a month, or its last day when the month is shorter.</summary>
    private static DateOnly DayIn(int year, int month, int day) => new(year, month, Math.Min(day, DateTime.DaysInMonth(year, month)));

    /// <summary>
    /// A short day name ending the line, unless a word before it makes it a noun or a verb ("the sun", "we sat"), or
    /// it's the only thing typed and nothing <paramref name="more"/>, such as a time, came with it.
    /// </summary>
    private static DayOfWeek? ShortDayLast(Work work, bool more) =>
        work.TakeDay(
            ShortWeekdayLast,
            (day, before, after) => !NotADayAfter.IsMatch(before)
                && (IsSatTest(day.Groups[1].Value, before, after) ? more && !TestNext.IsMatch(before) : more || !string.IsNullOrWhiteSpace(before + after))) is { } match
            ? WeekdayOf(match.Groups[1].Value)
            : null;

    /// <summary>"wed 3pm lab": a short day name right before the time.</summary>
    private static DayOfWeek? ShortDayBeforeTime(Work work) =>
        work.TakeDay(ShortWeekdayAtTime, (day, before, after) => !NotADayAfter.IsMatch(before) && !IsSatTest(day.Groups[1].Value, before, after)) is { } match
            ? WeekdayOf(match.Groups[1].Value)
            : null;

    /// <summary>"on the 20th": the coming 20th (this month's, or the next month's that has one). For "friday the 20th" it has to be a Friday.</summary>
    private static DateOnly ComingDay(int day, DayOfWeek? weekday, DateOnly today)
    {
        if (day is < 1 or > 31)
        {
            throw new HintException(DateHint);
        }

        var month = new DateOnly(today.Year, today.Month, 1);
        while (day > DateTime.DaysInMonth(month.Year, month.Month) || new DateOnly(month.Year, month.Month, day) < today)
        {
            month = month.AddMonths(1);
        }

        var date = new DateOnly(month.Year, month.Month, day);
        return weekday is null || date.DayOfWeek == weekday ? date : throw new HintException(DateHint);
    }

    /// <summary>Weekday names mean the next one, and today's own name means today, as on the PC. "next friday" on a Friday is a week on.</summary>
    private static DateOnly NextWeekday(DayOfWeek day, bool next, DateOnly today)
    {
        var ahead = ((int)day - (int)today.DayOfWeek + 7) % 7;
        return today.AddDays(next && ahead == 0 ? 7 : ahead);
    }

    /// <summary>The day in the week after this one, or <paramref name="more"/> weeks on. On a Sunday, next week may start tomorrow or a week later.</summary>
    private static DateOnly InNextWeek(DayOfWeek day, int more, DateOnly today)
    {
        static int FromMonday(DayOfWeek day) => ((int)day + 6) % 7;
        return today.DayOfWeek == DayOfWeek.Sunday && day != DayOfWeek.Sunday
            ? throw new HintException(DateHint)
            : today.AddDays(7 - FromMonday(today.DayOfWeek) + FromMonday(day) + (more * 7));
    }

    private static DateOnly AddSpan(DateOnly day, int count, string unit) => unit[0] switch
    {
        'd' => day.AddDays(count),
        'w' => day.AddDays(count * 7),
        'm' => day.AddMonths(count),
        _ => day.AddYears(count),
    };

    private static DateOnly MakeDate(int? year, int month, int day, DateOnly today)
    {
        var chosen = year ?? today.Year;
        if (month is < 1 or > 12 || day < 1 || chosen < 1 || day > DateTime.DaysInMonth(chosen, month))
        {
            throw new HintException(DateHint);
        }

        var date = new DateOnly(chosen, month, day);
        return year is null && date < today.AddDays(-PastDaysBeforeNextYear) ? date.AddYears(1) : date;
    }

    private static string Tidy(string text, bool wantsReminder, bool keepsLast)
    {
        var title = Spaces.Replace(text, " ").Replace(" ,", ",", StringComparison.Ordinal).Trim();
        title = LooseStopInside.Replace(LooseStop.Replace(title, ""), "$1");
        string before;
        do
        {
            before = title;
            title = title.Trim().Trim(',', ';', ':', '-').Trim();
            title = keepsLast ? title : TrailingFiller.Replace(title, "");
            if (wantsReminder || title.StartsWith("and ", StringComparison.OrdinalIgnoreCase))
            {
                title = LeadingFiller.Replace(title, "");
            }
        }
        while (title != before);

        return title;
    }

    /// <summary>A lowercase first letter is raised, unless the word is written like "iPhone".</summary>
    private static string Capitalize(string title) =>
        title.Length > 1 && char.IsLower(title[0]) && !char.IsUpper(title[1]) ? char.ToUpperInvariant(title[0]) + title[1..] : title;

    private static bool IsWord(Group group, string word) => group.Value.Equals(word, StringComparison.OrdinalIgnoreCase);

    private static bool IsNext(string word) => word.Equals("next", StringComparison.OrdinalIgnoreCase);

    private static RecurrenceUnit UnitOf(string word) => word.ToLowerInvariant() switch
    {
        "week" or "weekly" or "biweekly" or "bi-weekly" => RecurrenceUnit.Week,
        "month" or "monthly" => RecurrenceUnit.Month,
        _ => RecurrenceUnit.Day,
    };

    private static DayOfWeek WeekdayOf(string word) => Weekdays[word.ToLowerInvariant()[..3]];

    private static int MonthOf(string word) => Array.IndexOf(MonthNames, word.ToLowerInvariant()[..3]) + 1;

    private static int? OptionalNumber(string digits) => digits.Length > 0 ? Number(digits) : null;

    private static int Number(string word) =>
        int.TryParse(word, NumberStyles.None, CultureInfo.InvariantCulture, out var number)
            ? number
            : word.ToLowerInvariant() switch
            {
                "a" or "an" or "one" or "the" => 1,
                "two" => 2,
                "three" => 3,
                "four" => 4,
                "five" => 5,
                "six" => 6,
                "seven" => 7,
                "eight" => 8,
                "nine" => 9,
                "ten" => 10,
                "eleven" => 11,
                "twelve" => 12,
                _ => 2, // a couple, other, second
            };
}
