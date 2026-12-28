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
///   and "14 November". "Nov 14-15" is its first day, since an item holds one. Christmas, christmas eve, new year's eve and
///   day, halloween, thanksgiving and valentine's day are read too. A short day name (fri, sat, sun, wed) counts after on, for, due, by, this or next, or when
///   only a time follows it ("dentist fri 3pm"). It doesn't count alone, or after words like the, a, we or get, so
///   "lie in the sun", "the day we wed" and "sun" keep their words, as do "study for SAT" and "shop for sun hat".
/// - Times: 3pm, 3:30 pm, 15:30, noon, midnight, "at 4" (the next sensible 4 o'clock), "in 20 minutes", "in 2 hours".
    ///   Morning, afternoon, evening or night after a day settles which half a bare hour is in ("saturday night at 9"), and
    ///   so does the thing itself ("morning run at 7", "night shift at 10"). 1, 2 or 3 at night is after midnight, so it's
    ///   the next day's date.
    ///   A range ("2-3pm", "9am to 5pm", "2:30-4") is its first time, since an item holds no end.
    ///   Two bare numbers are one after "from" with a day ("from 2 to 3 tomorrow"), or beside a part of the day ("7-9 tonight").
/// - Repeats: daily, weekly, biweekly, monthly (but not "weekly report", which is a name), every day, every monday, every 2 weeks, every other week, every other friday,
///   "1st of each month".
///   They make a Reminder on its next date. A repeat holds one day of the week, so "every monday and wednesday" and
///   "every weekday" give a hint instead of dropping a day.
///   Two days of the week side by side ("gym mon wed fri at 7am", "monday or tuesday") give a hint too, and so does a day
///   of the week that isn't the date beside it ("wednesday nov 3"). "If friday works" is asked about, so its words stay.
/// - "remind me" and "don't forget to" make a Reminder; "keep reminding me" also repeats every 30 minutes until it's done.
///   "Thanks" or "please" at the end, and "todo:" at the start, are left out of the title.
/// - "due", "by", "by eod" or "before" before a date makes a Deadline, or a Reminder after "remind me", and "exam" or "midterm" with a date makes an Exam when
///   it's the exam itself, not "study for chem exam", "midterm grade" or "eye exam". "Isn't due friday" is no deadline, and
///   the words stay.
/// A date is never made up: with no date words there's no date, except a time alone, which means today, or
/// tomorrow once that time has passed. A time beside a day that can't be read ("next week at noon") gives a hint, and so do
/// an hour that could be either half of the day ("tonight at 4") and a change to something else ("move dentist to 3pm").
/// </summary>
public static class LocalCaptureParser
{
    public const string TimeHint = "Try a time like 3pm or 15:30.";
    public const string DateHint = "Try a day like today, tomorrow, friday, 11/14, or 2026-11-14.";

    /// <summary>A repeat holds one day of the week, so "every monday and wednesday" is two captures.</summary>
    public const string RepeatDaysHint = "A repeat can be on one day of the week. Add one for each day, like gym every monday.";

    /// <summary>For a repeat no item can hold, such as "the first monday of each month" or "every year".</summary>
    public const string RepeatHint = "Try a repeat like every friday, every other week, or the 1st of each month.";

    /// <summary>For an hour that could be either half of the day, such as "tonight at 4".</summary>
    public const string HalfHint = "Say am or pm, like 7am or 7pm.";

    /// <summary>For "move dentist from 2 to 3pm", which changes something already there rather than adding to it.</summary>
    public const string MoveHint = "To change a day or time, open the item and set it there.";

    /// <summary>How often "keep reminding me" comes back, as on the phone.</summary>
    public const int KeepRemindingMinutes = 30;

    private const string FullDays = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
        + "|wednsday|wendsday|wensday|wedneday|thurday|thrusday|tuseday|tusday|teusday|saterday|satuday|satruday|firday"
        + "|thursay|thursdy|thurdsay|tuesay|tuesdy|wedensday|wednessday|wendesday|mondy|monady|fridy|friady|saturdy|sundy";
    private const string ShortDays = "mon|tues|tue|weds|wed|thurs|thur|thu|fri|sat|sun";

    /// <summary>Tomorrow, its short forms, and the ways it's often misspelt ("tommorow", "tomarrow", "tmw").</summary>
    private const string Tomorrow = "tomorrow|to?m+[aor]{0,7}w|tom+or+o|tmr|2mor+ow?|2moro|2mrw";
    private const string Months =
        "january|jan|february|feb|march|mar|april|apr|may|june|jun|july|jul|august|aug|september|sept|sep|october|oct|november|nov|december|dec";
    private const string Ordinals = "first|second|third|fourth|fifth|last|1st|2nd|3rd|4th|5th";
    private const string Numbers = @"\d{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve";

    /// <summary>The holidays the parser can date.</summary>
    private const string Holidays = @"(?:christmas|xmas)(?:\s+(?:eve|day))?|new\s+year['\u2019]?s?\s+(?:eve|day)|halloween|thanksgiving(?:\s+day)?|valentine['\u2019]?s?\s+day";

    /// <summary>What can follow "two weeks from": a day that's always read.</summary>
    private const string DayAhead = $@"(?:(?:(?:this|next|on)\s+)?(?:{FullDays}|{ShortDays}|today|{Tomorrow})\b(?!['\u2019])|the\s+\d{{1,2}}(?:st|nd|rd|th)\b|\d{{1,2}}/\d{{1,2}}\b|\d{{4}}-\d{{1,2}}-\d{{1,2}}\b|(?:{Months})\.?\s+\d|(?:{Holidays})(?=\s*(?:$|[,.;:!?)]|\d|(?:at|by|with|for|in)\b)))";

    /// <summary>"due friday", "by 11/14", "on monday", "for tomorrow", "starting 11/12". Due and by make it a deadline.</summary>
    private const string Lead = @"(?:\b(due|by)\s+(?:(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\s+)?(?:on\s+)?|\b(?:on|for|starting|from)\s+)?";

    /// <summary>Marks where a day was taken out of the line, so the words right beside it can still be told apart.</summary>
    private const string DayGap = "\u0001";

    /// <summary>Marks where a time was taken out.</summary>
    private const string TimeGap = "\u0002";

    /// <summary>What a part of the day before it says the time of: "morning run", "night bible study".</summary>
    private const string PartThings = "run|jog|walk|hike|ride|swim|workout|gym|yoga|stretch|shift|class|lecture|lab|seminar|practice|rehearsal|meeting|standup|call|service|mass|prayers?|meditation|routine|session|study|nap|coffee|snack|meds|medicine|medication|pills?|vitamins?|feeding|flight|train|drive|commute|show|game|movie|market|duty|chores|appointment|party|dinner|supper";

    /// <summary>A date with no year that's this far behind means next year's, as on the PC.</summary>
    private const int PastDaysBeforeNextYear = 30;

    /// <summary>The same for a line that says when something is due, which is seldom a day already gone.</summary>
    private const int PastDueDaysBeforeNextYear = 14;

    /// <summary>Marks where "isn't due friday" was taken out, until the title is made.</summary>
    private const string DeniedGap = "\u0003";

    /// <summary>
    /// Marks where "daily" was taken out of "my daily pill", until the title is made. It's white space to every pattern, so
    /// the words beside it read as if they were next to each other, and nobody types it.
    /// </summary>
    private const string NameGap = "\f";

    /// <summary>A day or a time said not to be the one something is due.</summary>
    private const string DeniedDay = $@"(?:(?:on|by)\s+)?(?:(?:(?:this|next)\s+)?(?:{FullDays}|{ShortDays}|today|tonight|{Tomorrow})\b(?!['\u2019])|the\s+\d{{1,2}}(?:st|nd|rd|th)\b|\d{{1,2}}/\d{{1,2}}(?:/\d{{2,4}})?\b|\d{{4}}-\d{{1,2}}-\d{{1,2}}\b|(?:{Months})\.?\s+\d{{1,2}}(?:st|nd|rd|th)?\b(?:,?\s+\d{{4}}\b)?|(?:this|next)\s+(?:week|month)\b|in\s+(?:{Numbers})\s+(?:days?|weeks?)\b|(?:{Holidays})\b)";
    private const string DeniedTime = @"(?:(?:at|by)\s+(?:noon|midnight|\d{1,2}(?::\d{2})?(?:\s*[ap]\.?\s?m\b\.?)?)|\d{1,2}(?::\d{2})?\s*[ap]\.?\s?m\b\.?)";

    /// <summary>"isn't due until friday" and "isn't due friday, it's due monday" say when it is due after all.</summary>
    private static readonly Regex DueAfterAll = Rx($@"\s+(is|are)(?:n['\u2019]?t|\s+not|\s+no\s+longer)\s+(?:(?:actually|really|even)\s+)?due\s+(?:(?:until|till|til)\s+|{DeniedDay}(?:\s+{DeniedTime})?(?:\s*[,;.]\s*|\s+)(?:(?:but\s+)?(?:it['\u2019]?s|it\s+is)\s+(?:(?:actually|now)\s+)?|but\s+)(?:due\s+)?(?:(?:on|by)\s+)?)(?={DayAhead})");

    /// <summary>"The rent isn't due friday" gives no deadline, so its words are left as they are.</summary>
    private static readonly Regex NotDue = Rx($@"\b(?:if|whether)\s+(?:{DeniedDay}|{DeniedTime})(?=\s+(?:works?|is|still|would|will|suits?|fits?|was)\b)|\b(?:(?:is|are|was|were)n['\u2019]?t|not|never|no\s+longer|nothing(?:['\u2019]s|\s+is)?|won['\u2019]?t\s+be)\s+(?:(?:actually|really|even|yet|all)\s+)?due\b(?:\s+(?:{DeniedDay}(?:\s+{DeniedTime})?|{DeniedTime}(?:\s+{DeniedDay})?))?");

    private static readonly Regex KeepReminding = Rx(@"\b(?:and\s+)?keep\s+reminding(?:\s+me)?(?:\s+(?:until|till|til)\s+(?:it'?s\s+|i'?m\s+)?done)?\b");

    /// <summary>"Can you remind me to", with the hello before it, is said to Waypoint.</summary>
    private static readonly Regex RemindMe = Rx(@"(?:^[\s,]*(?:(?:hey|hi|hello|ok|okay|oh|so|um|uh|also|and|waypoint)[\s,.!]+)+)?(?:\b(?:can|could|would|will)\s+(?:you|u)\s+)?(?:\b(?:please|pls|just|also)\s+)*\bremind\s+me(?:\s+(?:to|about|that))?\b|^\s*reminder\s*:?\s+|^\s*(?:(?:please|pls)\s+)?(?:don['\u2019]?t|do\s+not)\s+(?:let\s+me\s+)?forget(?:\s+(?:to|about|that))?\b");

    /// <summary>"every monday and wednesday", "every mon, wed", "every weekday", "every weekend": more days than a repeat holds.</summary>
    private static readonly Regex EveryDays = Rx(
        $@"\b(?:every|each)\s+(?:(?:{FullDays}|{ShortDays})s?\.?(?:\s*[,/&+]\s*(?:and\s+)?|\s+and\s+)(?:(?:every|each|on)\s+)?(?:{FullDays}|{ShortDays})s?\b|week\s?days?\b|weekends?\b)");

    /// <summary>"the first monday of each month", "last friday in december": a day a repeat can't hold and the parser can't work out.</summary>
    private static readonly Regex WeekdayOfMonth = Rx(
        $@"\b(every\s+|each\s+)?(?:{Ordinals})\s+(?:{FullDays}|{ShortDays})s?\s+(?:(?:of\s+)?(each\s+month|every\s+month|monthly)|(?:of|in)\s+(?:(?:the|this|next)\s+month|(?:{Months})))\b");
    private static readonly Regex EveryNthWeekday = Rx(
        $@"\b(?:every|each)\s+(?:first|third|fourth|fifth|last|1st|3rd|4th|5th)\s+(?:{FullDays}|{ShortDays})\b|\b(?:monthly|(?:every|each)\s+month)\s+on\s+the\s+(?:{Ordinals})\s+(?:{FullDays}|{ShortDays})\b");

    /// <summary>A repeat left unread ("every year", "every 4 hours", "every christmas") and days that repeat ("tuesdays").</summary>
    private static readonly Regex UnreadRepeat = Rx(
        $@"\b(?:every|each)\s+(?:{Holidays})\b|\b(?:every|each)\s+(?:(?:{Numbers}|few|couple|of|other|single|second|third|half|\d{{1,2}}(?:st|nd|rd|th))\s+){{0,3}}(?:minutes?|mins?|hours?|hrs?|days?|weeks?|months?|years?|quarter|semester)\b(?!['\u2019])");
    private static readonly Regex PluralWeekday = Rx(@"\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)s\b");

    /// <summary>"practice from 4 to 6": a range of bare numbers is no time without a day, but it's still when.</summary>
    private static readonly Regex BareHours = Rx(@"\bfrom\s+\d{1,2}(?::\d{2})?(?:\s*[-\u2013]\s*|\s+(?:to|until|till|til)\s+)\d{1,2}(?::\d{2})?\b");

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

    /// <summary>"christmas eve" and "on thanksgiving", with the weekday and the year if they're said too.</summary>
    private static readonly Regex Holiday = Rx($@"{Lead}\b({Holidays})\b(?!['\u2019])(?:,?\s+(?:on\s+)?({FullDays}|{ShortDays})\b)?(?:,?\s+(20\d{{2}})\b)?");

    /// <summary>What comes after a holiday when it's still the day: "christmas eve dinner", but not "christmas eve pajamas".</summary>
    private static readonly Regex HolidayEvent = Rx(@"^\s+(?:dinner|lunch|brunch|breakfast|supper|party|mass|service|church|parade|fireworks|concert)\b");
    private static readonly Regex NotOnHoliday = Rx(@"\b(?:for|before|after|until|till|since|like|than|near|around|happy|merry|every|each)\s+(?:the\s+)?$");
    private static readonly Regex GoesOn = Rx(@"^\s*(?:in|with|for|if|because|and)\b");
    private static readonly Regex WeekdayBefore = Rx($@"\b({FullDays}|{ShortDays}),?\s+(?={DayGap})");
    private static readonly Regex AnotherDay = Rx($@"\b(?:{FullDays}|{ShortDays}|today|tonight|{Tomorrow}|(?:{Months})\.?\s+\d{{1,2}})\b|\d/\d");

    /// <summary>A holiday left in a line with a time: one that can't be dated ("easter at 4"), or one that may be another day ("christmas party at 8").</summary>
    private static readonly Regex UnreadHoliday = Rx($@"\b(?:{Holidays}|new\s+year['\u2019]?s|easter(?:\s+(?:sunday|monday))?|good\s+friday|black\s+friday|cyber\s+monday|(?:mother|father|president|veteran)s?['\u2019]?s?\s+day|(?:labor|memorial|mlk|columbus|independence|earth|election)\s+day|st\.?\s+patrick['\u2019]?s\s+day|juneteenth)\b(?!['\u2019])(?:,?\s+20\d{{2}}\b)?");
    private static readonly Regex EndsInHolidayFor = Rx(@"\bfor\s+(?:the\s+)?$");

    /// <summary>An errand for a holiday is done before it: "shop for christmas at 3".</summary>
    private static readonly Regex Errand = Rx(@"^\s*(?:buy|get|shop|shopping|order|pick|wrap|pack|plan|prep|prepare|make|bake|cook|call|email|text|ask|clean|decorate|find|look|write|print|return|drop|mail|send)\b");
    private static readonly Regex NamedFriday = Rx(@"\b(?:good|black|cyber|easter)\s+$");

    /// <summary>What makes a day of the week part of a name, which a date beside it leaves alone: "black friday 11/27", "taco tuesday 11/10".</summary>
    private static readonly Regex NamedDay = Rx(@"\b(?:good|black|cyber|easter|palm|ash|fat|shrove|pancake|maundy|holy|giving|super\s+bowl|taco)\s+$");

    private static readonly Regex TodayWord = Rx($@"{Lead}\b(today|tonight|tonite|2nite)\b(?!['\u2019]s\b)");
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

    /// <summary>The end of "nov 14-15", "nov 28 to dec 2" or "11/14-11/16", once its first day has been taken out.</summary>
    private static readonly Regex DaysTo = Rx(
        $@"{DayGap} (?:(\s*)[-\u2013\u2014]\s*|\s*(?:to|through|thru|until|till)\s+)(?:({Months})\.?\s+(\d{{1,2}})(?:st|nd|rd|th)?|(\d{{1,2}})/(\d{{1,2}})(?:/\d{{2,4}})?|(\d{{1,2}})(?:st|nd|rd|th)?\s+(?:of\s+)?({Months})|(\d{{1,2}})(?:st|nd|rd|th)?)\b(?:,?\s+(\d{{4}})\b)?(?!\s*(?:[:./-]\d|[ap]\.?\s?m\b))");

    private static readonly Regex IsoTo = Rx($@"{DayGap}\s*(?:[-\u2013\u2014]|\b(?:to|through|thru|until|till)\b)\s*\d{{4}}-\d{{1,2}}-\d{{1,2}}\b");

    /// <summary>The start of "14-15 november", once the 15th has been taken out.</summary>
    private static readonly Regex DaysFrom = Rx($@"(?:\b(due|by)\s+(?:the\s+)?)?\b(\d{{1,2}})(?:st|nd|rd|th)?(?:[-\u2013\u2014]|\s+(?:to|through|thru)\s+)\s*{DayGap}");
    private static readonly Regex RangeCanEnd = Rx($@"^\s*(?:$|{DayGap}|[,.;:!?)]|(?:with|at(?!\s+\d)|in|on|for|because|if|and)\b)");

    private static readonly Regex MonthDay = Rx($@"{Lead}\b({Months})\.?\s+(\d{{1,2}})(?:st|nd|rd|th)?\b(?:,?\s+(\d{{4}})\b)?");
    private static readonly Regex DayMonth = Rx($@"{Lead}(?:\bthe\s+)?\b(\d{{1,2}})(?:st|nd|rd|th)?\s+(?:of\s+)?({Months})\b(?:,?\s+(\d{{4}})\b)?");
    /// <summary>"friday the 20th": the coming 20th, which has to be that day.</summary>
    private static readonly Regex WeekdayNth = Rx($@"{Lead}\b({FullDays}|{ShortDays})\.?,?\s+the\s+(\d{{1,2}})(?:st|nd|rd|th)?\b");

    /// <summary>"on the 15th" and "due the 15th", and "the 15th" when a time comes with it, with nothing after that makes it something else.</summary>
    private static readonly Regex NthDay = Rx($@"{Lead}(?:\b(the)\s+)(\d{{1,2}})(?:st|nd|rd|th)\b");
    private static readonly Regex DayCanEnd = Rx($@"^\s*(?:$|{TimeGap}|[,.;:!?)]|\d{{1,2}}(?:[:.]\d{{2}})?\s*(?:[ap]\.?\s?m\b|[:\u2013-]\d)|(?:at|by|from|between|around|until|till|with|for|in|if|because|noon|midday|midnight|morning|afternoon|evening|night|and(?!\s+(?:the\s+)?\d))\b)");
    private static readonly Regex Weekday = Rx($@"{Lead}\b(?:(this|next|nxt)\s+)?({FullDays})\b(?!['\u2019]s\b)");

    /// <summary>"today's reading" and "friday's quiz": the day says which one, so it stays in the title.</summary>
    private static readonly Regex TodaysThing = Rx(@"\b(today|tonight)['\u2019]s\b");
    private static readonly Regex DaysThing = Rx($@"\b(?:{Tomorrow}|{FullDays})['\u2019]s\b");
    private static readonly Regex DoesThing = Rx(@"\b(?:for|about|of|finish|do|read|review|plan|print|start|pack|write|prep|prepare|check|cook|buy|edit|send|study|submit|make)(?:\s+(?:the|my|our))?\s+$");
    private static readonly Regex ShortWeekdayLed = Rx($@"(?:\b(due|by)\s+(?:(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\s+)?(?:on\s+)?|\b(?:on|for)\s+|\b(this|next|nxt)\s+)\b({ShortDays})\b(?!['\u2019]s\b)\.?");
    private static readonly Regex ShortWeekdayPart = Rx($@"\b({ShortDays})\.?(?=\s+(?:morning|afternoon|evening|night|(?:of\s+)?next\s+week)\b)");
    private static readonly Regex ShortWeekdayAtTime = Rx($@"\b({ShortDays})\.?(?=[\s,]+{TimeGap})");

    /// <summary>"office hours thurs 3-4": a short day name before two numbers that end the line.</summary>
    private static readonly Regex ShortWeekdayAtRange = Rx($@"\b({ShortDays})\.?(?=\s+\d{{1,2}}(?::\d{{2}})?\s*[-\u2013]\s*\d{{1,2}}(?::\d{{2}})?\s*$)");

    /// <summary>Another day of the week right beside the one read: "mon wed fri", "tues and thurs", "monday or tuesday".</summary>
    private static readonly Regex DayBeforeDay = Rx($@"\b({FullDays}|{ShortDays})s?\.?\s*(?:[,&/+]|(-|\u2013|\b(?:or|to|through|thru)\b)|\band\b)?\s*(?:on\s+)?{DayGap}");
    private static readonly Regex DayAfterDay = Rx($@"{DayGap}\s*(?:(?:morning|afternoon|evening|night)\s*)?(?:[,&/+]|(-|\u2013|\b(?:or|to|through|thru)\b)|\band\b)?\s*(?:on\s+)?({FullDays}|{ShortDays})\b(?!['\u2019])");

    /// <summary>"sat" in small letters right before the day, after a word for taking the test, is the test: "study for sat friday".</summary>
    private static readonly Regex SatTestBeforeDay = Rx($@"\b(?:(?:study|studying|prep|prepare|practice|register|registering|sign\s+up)\s+for|take|taking|retake|retaking)\s+sat\s+(?:on\s+)?{DayGap}$");

    /// <summary>"by eod" and "end of day" with no day said are today.</summary>
    private static readonly Regex EndOfDay = Rx(@"(?:\b(by|due)\s+)?\b(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\b");

    /// <summary>The same beside a day, where it says nothing more: "by friday eod", "eod friday".</summary>
    private static readonly Regex EndOfThatDay = Rx($@"\b(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\s+(?={DayGap})|(?<={DayGap})\s*(?:eod|cob|end\s+of\s+(?:the\s+)?day|close\s+of\s+business)\b");

    /// <summary>"the monday after next", which could be either of two Mondays.</summary>
    private static readonly Regex DayAfterNext = Rx($@"{DayGap}\s*after\s+next\b");

    /// <summary>"before friday" is due by then.</summary>
    private static readonly Regex BeforeDay = Rx($@"\bbefore\s+(?={DayGap})");

    /// <summary>What's in the morning whatever the hour: "wake up at 6".</summary>
    private static readonly Regex MorningThing = Rx(@"^\s*(?:wake(?:\s+up)?|get\s+up|alarm|sunrise)\b");

    /// <summary>"todo: clean desk" names the list, not the thing.</summary>
    private static readonly Regex TodoLead = Rx(@"^\s*(?:(?:to-?do|task)\s*:\s*|(?:please|pls)[\s,]+(?!remind\b))(?=\S)");
    private static readonly Regex EmptyBrackets = Rx(@"\s*[(\[]\s*[)\]]");
    private static readonly Regex ShortWeekdayLast = Rx($@"\b({ShortDays})\.?[\s,{TimeGap}]*$");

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
        @"(?:\b(from|between)\s+|\b(?:at|by)\s+(?:(?:around|about)\s+)?|\baround\s+|@\s*)?\b(?:(noon|midday|midnight)|(\d{1,2})(?:([:.])(\d{2}))?(?:\s*([ap])\.?\s?m\b\.?)?)(\s*[-\u2013\u2014]\s*|\s+(?:to|until|till|til|and)\s+)(?:(noon|midday|midnight)|(\d{1,2})(?:([:.])(\d{2}))?(?:\s*([ap])\.?\s?m\b\.?)?)(?![a-z0-9])(?![:/.\u2013\u2014-]\d)");

    /// <summary>Words that take the number after them, so "chapters 2-3pm" and "room 2 - 3pm" aren't ranges. The second kind only counts before a spaced dash.</summary>
    private static readonly Regex NumbersLabel = Rx(@"\b(?:chapters?|ch|pages?|pgs?|pp|problems?|questions?|verses?|steps?|versions?|hw|homework|assignments?|gate|apt|units?|no|numbers?)\.?\s+$");
    private static readonly Regex NumberLabel = Rx(@"\b(?:room|rm|lab|quiz|exam|midterm|test|paper|essay|project|part|section|sec|week|module|lesson|lecture|level|grade|floor|bus|route|platform|track|flight|building|suite|phase|round|game|episode|season|day|group|team|draft|item|task|act|set)\.?\s+$");

    /// <summary>"move it from 2 to 3pm" is a change of time, and in "bring 2 to 3pm meeting" the 2 is a count.</summary>
    private static readonly Regex MovesTime = Rx(@"^\s*(?:please\s+)?(?:move|reschedule|change|push|postpone|switch|bump)\b");

    /// <summary>"move dentist to 3pm", "reschedule it from friday to monday": something already there gets a new day or time.</summary>
    private static readonly Regex MovesIt = Rx($@"^[\s{DayGap}{TimeGap}]*(?:(?:to|and|please)\s+)*(?:move|reschedule|change|push|postpone|switch|bump)\b");
    private static readonly Regex MovesTo = Rx($@"\b(?:to|until|till)\s+[{DayGap}{TimeGap}]|[{DayGap}{TimeGap}]\s*(?:to|until|till)\s+(?:\d{{1,2}}(?::\d{{2}})?\s*(?:[ap]\.?\s?m\b\.?\s*)?(?:$|[/{DayGap}{TimeGap}])|(?:noon|midday|midnight|next|today|tonight|{Tomorrow}|{FullDays}|{ShortDays}|{Months})\b)|\bfrom\s+\d{{1,2}}(?::\d{{2}})?\s+to\s+\d{{1,2}}(?::\d{{2}})?\s*(?:$|[{DayGap}{TimeGap}])");
    private static readonly Regex CountsNext = Rx(@"\b(?:add|bring|invite|send|give|drop|assign)\s+$");

    /// <summary>What two bare numbers count or name in "read 7-9 tonight", "rows 7-9" and "raise it from 2 to 3", so they aren't hours.</summary>
    private static readonly Regex TakesNumbers = Rx(@"\b(?:read|reread|skim|do|finish|solve|answer|review|cover|watch|play|print|memorize|buy|get|need|score|scored|won|lost|add|bring|invite|send|give|drop|assign|rows?|seats?|lanes?|aisles?|ages?|episodes?|eps?|levels?|songs?|tracks?|lines?|items?|tasks?|exercises?|reps?|sets?|sections|parts|modules|lessons|lectures|weeks|rooms|games|scenes|acts|slides|figures|tables|labs|quizzes)\.?\s+$");
    private static readonly Regex ChangesAmount = Rx(@"^\s*(?:please\s+)?(?:raise|lower|increase|decrease|reduce|cut|drop|turn|go|count|update|adjust|edit|convert|bring|taper|move|reschedule|change|push|postpone|switch|bump)\b|\b(?:ages?|grades?|size)\s*$");
    private static readonly Regex ShortDayNext = Rx($@"\b({ShortDays})\.?\s+$");

    /// <summary>The part of the day a thing is in, when that's its name: "morning run", "evening bible study", "movie night".</summary>
    private static readonly Regex PartOfThing = Rx($@"\b(morning|evening|night)\s+(?:[a-z'\u2019-]+\s+)?(?:{PartThings})(?=\s*(?:$|[,{DayGap}{TimeGap}]|(?:with|at|in|for|and)\b))");
    private static readonly Regex PartFirstThing = Rx(
        $@"^[\s,{DayGap}{TimeGap}]*(?:(?:the|my|our|a|an)\s+)?(morning|evening|night)\s+(?!(?:lights?|stand|cream|guard|glory|gown|dress|owl|person|mode|notes?|before|after|of|and|or|to|in|at|with|on|for)\b)[a-z'\u2019-]+(?=\s*(?:$|[,{DayGap}{TimeGap}]|(?:with|at|in|for|and)\b))");
    private static readonly Regex ThingNight = Rx($@"\b(?:game|movie|film|date|trivia|poker|quiz|bingo|karaoke|family|girls|guys|taco|pizza|opening|craft)\s+(night)(?=\s*(?:$|[,{DayGap}{TimeGap}]|(?:with|at|in)\b))");
    private static readonly Regex IsBreakfast = Rx($@"^\s*(?:(?:have|eat|make|cook|get|grab)\s+)?(?:(?:a|the|my|our|team|family|work|birthday)\s+)*breakfast(?=\s*(?:$|[,{DayGap}{TimeGap}]|(?:with|at|in|and)\b))");
    private static readonly Regex AboutThing = Rx(@"\b(?:for|about|before|after|until|till|from|during|of|good|last)\s+(?:(?:the|my|our|a|an|his|her|their)\s+)?(?:[a-z]+['\u2019]s\s+)?$");
    private static readonly Regex GoesFor = Rx(@"\b(?:go|going|went|out|head|heading|leave)\s+for\s+(?:(?:the|my|our|a|an)\s+)?$");

    private static readonly Regex TimeWord = Rx(@"(?:\b(?:at|by|before)\s+(?:(?:around|about)\s+)?|\baround\s+|@\s*)?\b(noon|midday|midnight)\b");
    private static readonly Regex TimeHalf = Rx(@"(?:\b(?:at|by|before)\s+(?:(?:around|about)\s+)?|\baround\s+|@\s*)?\b(\d{1,2})(?:[:.](\d{2}))?\s*([ap])\.?\s?m\b\.?");
    private static readonly Regex TimeColon = Rx(@"(?:\b(?:at|by|before)\s+(?:(?:around|about)\s+)?|\baround\s+|@\s*)?\b(\d{1,2}):(\d{2})\b");
    private static readonly Regex TimeAt = Rx(@"(?:\bat\s+(?:(?:around|about)\s+)?|@\s*)(\d{1,2})(?:\s*o'?clock)?\b(?![:/.-]?\d)(?!\s*(?:%|st\b|nd\b|rd\b|th\b))");
    private static readonly Regex Period = Rx(@"\b(?:in\s+the\s+(morning|afternoon|evening)|at\s+(night))\b");

    /// <summary>The part of the day right after a day that was taken out ("saturday night"), or "this evening" with a time.</summary>
    private static readonly Regex PartAfterDay = Rx($@"{DayGap}[\s{TimeGap}]+(morning|afternoon|evening|night)\b(?!['\u2019])");
    private static readonly Regex PartFirst = Rx($@"^\s*{DayGap}\s+(?:morning|afternoon|evening|night)\b");
    private static readonly Regex ToNext = Rx(@"^\s+to\b");
    private static readonly Regex NothingAfter = Rx($@"^[\s,.;:!?){DayGap}{TimeGap}]*$");
    private static readonly Regex ThisPart = Rx(@"\bthis\s+(morning|afternoon|evening)\b(?!['\u2019])");

    /// <summary>
    /// Words for a day the parser can't read, left in a line that has a time. The time must not make it today then:
    /// "lunch next week at noon", "dentist on the 15th of next month at 3".
    /// </summary>
    private static readonly Regex UnreadNth = Rx(@"\b((?:on|by|due|for|from|starting)\s+)?the\s+\d{1,2}(?:st|nd|rd|th)\b");
    private static readonly Regex NthOfThings = Rx(@"^\s*(?:floor|street|st|ave|avenue|time|row|page|chapter|hole|level|try|attempt|round|period|one|line|shelf|half|quarter|draft|version|step|part|set|inning|stop|door|house|exit|platform|place|grad(?:e|ers?)|graders?|birthday|anniversary|edition|section|unit|lab|quiz|exam|test|paper|problem|question)s?\b");
    private static readonly Regex UnreadDay = Rx($@"\b(?:(?:next|this)\s+(?:week|weekend)|the\s+weekend|next\s+(?:month|year|semester)|(?:on|by|due)\s+(?:0?[1-9]|1[0-2])-(?:0?[1-9]|[12]\d|3[01])|in\s+(?:{Months})|in\s+(?:a\s+)?(?:few|couple(?:\s+of)?|several|{Numbers})\s+(?:days|weeks|months?|years?))\b(?!['\u2019%/-])");
    /// <summary>A day already gone, unless it's what the thing is about: "email jo about yesterday at 5pm".</summary>
    private static readonly Regex Yesterday = Rx(@"\byesterday\b(?!['\u2019])");

    private static readonly Regex NothingBefore = Rx($@"^[\s{TimeGap}]*$");

    private static readonly Regex DueWord = Rx(@"\bdue\b");

    /// <summary>"due dec 1", but not "due to", which gives a reason.</summary>
    private static readonly Regex SaysDue = Rx(@"\bdue\b(?!\s+to\b)");

    /// <summary>"was due", "past due" and "overdue" are about a day already gone, and so is money spent or paid.</summary>
    private static readonly Regex DueInThePast = Rx(@"\b(?:(?:was|were|been|past|over)[\s-]+(?:\w+\s+)?due|overdue|spent|paid)\b");

    /// <summary>"essay is due friday" is the essay, but in "see what is due friday" the words stay.</summary>
    private static readonly Regex IsDue = Rx(@"(?:\s+(?:is|are)|['\u2019]s)\s+due\b");
    private static readonly Regex IsBeforeDay = Rx($@"(?:\s+(?:is|are)|['\u2019]s)\s+(?={DayGap})");
    private static readonly Regex AsksWhat = Rx(@"^\s*$|\b(?:what|whatever|who|when|which|how|where|why|that|it|this|there)$");

    /// <summary>"stop by friday" is a visit, not something to stop by then.</summary>
    private static readonly Regex Visits = Rx(@"\b(?:stop(?:ping)?|drop(?:ping)?|swing(?:ing)?|pop(?:ping)?)\s+$|^\s*come\s+$");
    private static readonly Regex StopItself = Rx(@"\b(?:pit|full|one|bus|rest|truck|next|last|first|a|the|must)[\s-]+stop\s+$");

    /// <summary>A title that is an exam ("chem exam 2", "midterm in room 204"), not one that only mentions it ("exam booklet").</summary>
    private static readonly Regex ExamItself = Rx(@"\b(?:exam|midterm)s?(?:\s+(?:exam|test))?(?:\s+(?:#?\d{1,2}|[ivx]{1,4}|one|two|three|four))?\s*(?:$|[,.;:!?(&/-]|(?:in|at|on|with|for|of|and|or|by|room|rm|ch|chapters?|covering|units?|part)\b)");

    /// <summary>Work around an exam ("study for chem exam", "email prof about midterm") and a checkup ("eye exam").</summary>
    private static readonly Regex NotAnExam = Rx(
        @"^(?:study|review|email|ask|register|sign\s+up|return|pick\s+up|grade|call|text|message|tell|prep|prepare|cram|practice|schedule|reschedule|book|print|buy|get|read|finish|send|talk|check|look|submit|pay|go\s+over|plan|post|upload|create|cancel|bring|pack|drop|find|move|confirm|organi[sz]e)\b|\b(?:for|about|after|before|until|from|during)\s+(?:[a-z0-9'\u2019&-]+\s+){0,4}(?:exam|midterm)|\b(?:eye|vision|hearing|physical|dental|skin|medical|breast|prostate|pelvic|wellness|annual|vet|driving|driver'?s|road)\s+exam");
    private static readonly Regex LeadingFiller = Rx(@"^(?:to|about|that|and)\s+");
    private static readonly Regex TrailingFiller = Rx(@"\s+(?:and|on|at|by|for|of)$");
    private static readonly Regex EndsInFiller = Rx(@"\s(?:and|on|at|by|for|of)[\s,;:.!-]*$");
    private static readonly Regex FillerBeforeTime = Rx($@"\s(?:on|at|by|for)\s*{TimeGap}[\s{DayGap}]*$");

    /// <summary>The end of a sentence, left alone once the day or time before it was taken out: "Call the bank .", "Dentist . Bring".</summary>
    private static readonly Regex LooseStop = Rx(@"\s+[.!?]+$");
    private static readonly Regex LooseStopInside = Rx(@"\s+([.!?])(?=\s)");
    private static readonly Regex Spaces = new(@"\s+", RegexOptions.CultureInvariant);

    /// <summary>"Thanks!" or "please" after the end of what was asked, which is said to Waypoint and isn't part of it.</summary>
    private static readonly Regex SignOff = Rx(@"(?:[,.!;]+\s*|\s+[-\u2013\u2014]\s+)(?:(?:ok|okay|many|and)\s+)*(?:thanks(?:\s+(?:a\s+lot|so\s+much|again))?|thank\s+(?:you|u)(?:\s+so\s+much)?|thx|ty|please|pls|cheers)[\s.!]*$");

    /// <summary>The same with nothing before it, which only counts right after the day or the time: "call mom at 5pm thanks".</summary>
    private static readonly Regex SignOffAfterWhen = Rx($@"(?<=[{DayGap}{TimeGap}])[\s,.!]*(?:thanks|thank\s+(?:you|u)|thx|please|pls)[\s.!]*$");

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
        if (body is null && SignOff.Replace(raw, "").TrimEnd('.', '!').TrimEnd() is { Length: > 0 } line)
        {
            head = TodoLead.Replace(line, "");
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
        var work = new Work(DueAfterAll.Replace($" {head} ", " $1 due "));
        var denied = new List<string>();
        while (work.Take(NotDue, static (_, _, _) => true, $" {DeniedGap} ") is { } notDue)
        {
            denied.Add(notDue.Value);
        }

        var pastDays = SaysDue.IsMatch(work.Text) && !DueInThePast.IsMatch(work.Text) ? PastDueDaysBeforeNextYear : PastDaysBeforeNextYear;

        int? repeatMinutes = work.Take(KeepReminding) is not null ? KeepRemindingMinutes : null;
        var remindMe = work.Take(RemindMe) is not null;
        var wantsReminder = remindMe || repeatMinutes is not null;

        // Repeats come first, since "every monday" holds a weekday too.
        Recurrence? recurrence = null;
        DayOfWeek? anchorWeekday = null;
        int? anchorDay = null;
        var often = " ";
        bool? evening = null;
        var isAfternoon = false;

        // At night, 1 to 3 is after midnight.
        var isNight = false;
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
        else if ((work.Take(EveryUnit) ?? work.Take(Adverb, (match, before, after) => AfterAdverb.IsMatch(after) && SaysHowOften(match, before, after)) ?? work.Take(Adverb, SaysHowOften, $" {NameGap} ")) is { } unit)
        {
            var word = unit.Groups[1].Value.ToLowerInvariant();
            often = unit.Value;
            recurrence = new Recurrence(UnitOf(word), word.StartsWith("bi", StringComparison.Ordinal) ? 2 : 1);

            // "every night at 10" is 10 at night, and "every morning at 8" is 8 in the morning.
            evening = word switch
            {
                "morning" => false,
                "afternoon" or "evening" or "night" or "nightly" => true,
                _ => null,
            };
            isAfternoon = word == "afternoon";
            isNight = word is "night" or "nightly";
        }

        DateOnly? date = null;
        Clock? clock = null;
        var wraps = false;
        var deadline = false;

        // The weekday named, when it's one that "next week" beside it can move, and whether "on" came before it.
        DayOfWeek? named = null;
        var isTomorrow = false;
        var namedAfterOn = false;

        var visits = false;

        var isTonight = false;

        // Whether the day was read from a day of the week, which another one beside it would make two days.
        var byWeekday = false;

        // "tuesday nov 3": the day of the week beside a date goes with it, and has to be that date's.
        void WeekdayBeside()
        {
            if (work.Take(WeekdayBefore, (match, before, _) => !NamedDay.IsMatch(before) && (match.Groups[1].Length > 4 || (!NotADayAfter.IsMatch(before) && !IsSatTest(match.Groups[1].Value, head, "")))) is { } beside
                && date!.Value.DayOfWeek != WeekdayOf(beside.Groups[1].Value))
            {
                throw new HintException(DateHint);
            }
        }

        void LeadWord(Match match)
        {
            var beforeDay = work.Text[..work.Text.LastIndexOf(DayGap, StringComparison.Ordinal)];
            if (IsWord(match.Groups[1], "by") && Visits.IsMatch(beforeDay) && !StopItself.IsMatch(beforeDay))
            {
                visits = true;
                work.KeepBeforeDay("by");
                return;
            }

            if (match.Groups[1].Value.Length > 0)
            {
                deadline = true;
            }

            if (!remindMe && IsWord(match.Groups[1], "due"))
            {
                work.Take(IsBeforeDay, (_, before, _) => !AsksWhat.IsMatch(before));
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

            if (work.TakeDay(Holiday, IsHoliday) is { } holiday)
            {
                LeadWord(holiday);
                var coming = ComingHoliday(holiday.Groups[2].Value, holiday.Groups[4].Length > 0 ? Number(holiday.Groups[4].Value) : null, today);
                var weekdayToo = holiday.Groups[3].Length > 0 ? holiday.Groups[3] : work.Take(WeekdayBefore)?.Groups[1];
                if (weekdayToo is not null && coming.DayOfWeek != WeekdayOf(weekdayToo.Value))
                {
                    throw new HintException(DateHint);
                }

                date = coming;
            }
            else if (work.TakeDay(DayAfterTomorrow) is { } dayAfter)
            {
                LeadWord(dayAfter);
                date = today.AddDays(2);
            }
            else if (work.TakeDay(TodayWord) is { } todayMatch)
            {
                LeadWord(todayMatch);
                date = today;
                if (!IsWord(todayMatch.Groups[2], "today"))
                {
                    evening = isNight = isTonight = true;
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
                date = MakeDate(Number(iso.Groups[2].Value), Number(iso.Groups[3].Value), Number(iso.Groups[4].Value), today, pastDays);
                WeekdayBeside();
                if (work.TakeDay(IsoTo) is not null)
                {
                    AskWhichIsDue();
                }
            }
            else if (work.TakeDay(Slashed, IsSlashedDay) is { } slashed)
            {
                LeadWord(slashed);
                int? year = slashed.Groups[4].Value.Length > 0 ? Number(slashed.Groups[4].Value) : null;
                if (year < 100)
                {
                    year += 2000;
                }

                date = MakeDate(year, Number(slashed.Groups[2].Value), Number(slashed.Groups[3].Value), today, pastDays);
                WeekdayBeside();
                TakeDaysTo(year);
            }
            else if (work.TakeDay(MonthDay) is { } monthDay)
            {
                LeadWord(monthDay);
                date = MakeDate(OptionalNumber(monthDay.Groups[4].Value), MonthOf(monthDay.Groups[2].Value), Number(monthDay.Groups[3].Value), today, pastDays);
                WeekdayBeside();
                TakeDaysTo(OptionalNumber(monthDay.Groups[4].Value));
            }
            else if (work.TakeDay(DayMonth) is { } dayMonth)
            {
                LeadWord(dayMonth);
                date = MakeDate(OptionalNumber(dayMonth.Groups[4].Value), MonthOf(dayMonth.Groups[3].Value), Number(dayMonth.Groups[2].Value), today, pastDays);
                WeekdayBeside();
                if (work.TakeDay(DaysFrom, (match, before, _) => Number(match.Groups[2].Value) is >= 1 and var from && from < date.Value.Day && !"/.:-".Contains(before[^1], StringComparison.Ordinal) && !NumbersLabel.IsMatch(before) && !NumberLabel.IsMatch(before)) is { } daysFrom)
                {
                    date = MakeDate(OptionalNumber(dayMonth.Groups[4].Value), date.Value.Month, Number(daysFrom.Groups[2].Value), today, pastDays);
                    deadline |= daysFrom.Groups[1].Length > 0;
                    AskWhichIsDue();
                }
                else
                {
                    TakeDaysTo(OptionalNumber(dayMonth.Groups[4].Value));
                }
            }
            else if (work.TakeDay(WeekdayNth) is { } weekdayNth)
            {
                LeadWord(weekdayNth);
                date = ComingDay(Number(weekdayNth.Groups[3].Value), WeekdayOf(weekdayNth.Groups[2].Value), today);
            }
            else if (work.TakeDay(Weekday, (_, before, _) => !NamedFriday.IsMatch(before)) is { } weekday)
            {
                LeadWord(weekday);
                byWeekday = true;
                named = IsNext(weekday.Groups[2].Value) ? null : WeekdayOf(weekday.Groups[3].Value);
                namedAfterOn = weekday.Value.StartsWith("on", StringComparison.OrdinalIgnoreCase);
                date = NextWeekday(WeekdayOf(weekday.Groups[3].Value), IsNext(weekday.Groups[2].Value), today);
            }
            else if (work.TakeDay(ShortWeekdayLed, IsLedShortDay) is { } shortLed)
            {
                LeadWord(shortLed);
                byWeekday = true;
                named = IsNext(shortLed.Groups[2].Value) ? null : WeekdayOf(shortLed.Groups[3].Value);
                namedAfterOn = shortLed.Value.StartsWith("on", StringComparison.OrdinalIgnoreCase);
                date = NextWeekday(WeekdayOf(shortLed.Groups[3].Value), IsNext(shortLed.Groups[2].Value), today);
            }
            else if (work.TakeDay(NthDay, IsNthDay) is { } nthDay)
            {
                LeadWord(nthDay);
                date = ComingDay(Number(nthDay.Groups[3].Value), null, today);
            }
            else if ((work.TakeDay(ShortWeekdayPart, (_, before, _) => !NotADayAfter.IsMatch(before))
                ?? work.TakeDay(ShortWeekdayAtRange, (day, before, after) => !NotADayAfter.IsMatch(before) && !IsSatTest(day.Groups[1].Value, before, after))) is { } shortPart)
            {
                byWeekday = true;
                named = WeekdayOf(shortPart.Groups[1].Value);
                date = NextWeekday(WeekdayOf(shortPart.Groups[1].Value), false, today);
            }
            else if (ShortDayLast(work, more: false) is { } shortLast)
            {
                byWeekday = true;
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
            Clock? starts = null;
            var partNamed = NamedPart();
            var hasDay = date is not null || recurrence is not null;
            if (work.TakeTime(TimeRange, (match, before, after) => (starts = RangeStart(match, before) ?? BareRangeStart(match, before, after, hasDay, partNamed)) is not null) is { } range)
            {
                clock = starts;

                // "from 7 to 3" could be a day's work or a night's.
                wraps = clock is { Exact: false } && range.Groups[1].Length > 0 && range.Groups[10].Length == 0
                    && OptionalNumber(range.Groups[9].Value) is { } ends && ends % 12 <= clock.Value.Hour % 12;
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
                isNight = period.Groups[2].Length > 0;

                // "friday at 1 at night" may be the night before or the night after.
                if (isNight && (date is not null || anchorWeekday is not null) && !isTonight && clock.Value.Hour is >= 1 and <= 4)
                {
                    throw new HintException(HalfHint);
                }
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
                    isNight = IsWord(part.Groups[1], "night");
                }

                if (isAfternoon && read.Hour == 12)
                {
                    clock = read with { Exact = true };
                }
            }
            else if (recurrence is not null)
            {
                // "trash every thursday night": as in "every night", the part of the day says when, not what. One with
                // more after it, such as "night shift", may be the thing's name.
                work.TakeDay(PartAfterDay, (_, _, after) => NothingAfter.IsMatch(after));
            }
        }

        // "dentist fri 3pm": once the time is out, a short day name that ends the line is the day.
        if (date is null && clock is not null && (ShortDayLast(work, more: true) ?? ShortDayBeforeTime(work)) is { } dayBeforeTime)
        {
            byWeekday = true;
            named = dayBeforeTime;
            date = NextWeekday(dayBeforeTime, false, today);
        }

        // "gym mon wed fri at 7am" and "call jo monday or tuesday" name more days than an item holds.
        if (byWeekday && !MovesIt.IsMatch(work.Text))
        {
            var other = DayBeforeDay.Matches(work.Text).FirstOrDefault(match => IsDayToo(match.Groups[1], work.Text[..match.Index], work.Text[(match.Index + match.Length)..]) && !SatTestBeforeDay.IsMatch(work.Text[..(match.Index + match.Length)]))
                ?? DayAfterDay.Matches(work.Text).FirstOrDefault(match => IsDayToo(match.Groups[2], work.Text[..match.Groups[2].Index], work.Text[(match.Index + match.Length)..]));
            if (other is not null)
            {
                // "Monday or tuesday" and "mon-fri" ask which day. "Mon wed fri" is one for each.
                throw new HintException(AsksWhichDay(other) ? DateHint : RepeatDaysHint);
            }

            if (DayAfterNext.IsMatch(work.Text))
            {
                throw new HintException(DateHint);
            }

            // The line as typed says whether SAT is the test, since the words around it here may have been taken out.
            bool IsDayToo(Group name, string before, string after) =>
                name.Length > 4 || (!NotADayAfter.IsMatch(before) && !IsSatTest(name.Value, head, ""));
        }

        // "call jo before friday" is due by then.
        if (date is not null && recurrence is null && work.Take(BeforeDay) is not null)
        {
            deadline = true;
        }

        // "reply to sam by end of day" is due today, and in "by friday eod" it says nothing more than the day does.
        // In "end of day report" the words are the thing's name.
        if (date is not null)
        {
            work.Take(EndOfThatDay);
        }
        else if (recurrence is null && work.TakeDay(EndOfDay, (match, _, after) => match.Groups[1].Length > 0 || DayCanEnd.IsMatch(after)) is { } endOfDay)
        {
            date = today;
            deadline |= endOfDay.Groups[1].Length > 0;
        }

        // "finish today's reading" is for today, with its words kept.
        if (date is null && recurrence is null && TodaysThing.Match(work.Text) is { Success: true } todays)
        {
            date = today;
            if (evening is null && IsWord(todays.Groups[1], "tonight"))
            {
                evening = isNight = isTonight = true;
            }
        }

        // "move dentist from 2 to 3pm" is about something already there, so it isn't added for 3 today.
        if ((date is not null || clock is not null) && MovesIt.IsMatch(work.Text) && MovesTo.IsMatch(work.Text))
        {
            throw new HintException(MoveHint);
        }

        // "morning run sunday at 7" and "night shift friday at 10": the thing says which half of the day it's in.
        if (clock is { Exact: false } bare && evening is null && ThingsPart(work.Text) is { } thingsPart)
        {
            var isMorning = IsWord(thingsPart, "morning");
            if (bare.Hour < (IsWord(thingsPart, "evening") ? 4 : 5) || bare.Hour == 12)
            {
                throw new HintException(HalfHint);
            }

            evening = !isMorning;
        }

        // "breakfast at 8" is in the morning, even once today's 8 has gone.
        if (clock is { Exact: false, Hour: >= 5 and <= 11 } && evening is null && IsBreakfast.IsMatch(work.Text))
        {
            evening = false;
        }

        // "wake up at 6 tomorrow" is 6 in the morning.
        if (clock is { Exact: false, Hour: >= 4 and <= 11 } && evening is null && MorningThing.IsMatch(work.Text))
        {
            evening = false;
        }

        if (wraps && clock is { } wrapped && (wrapped.Hour < 5 || (evening is null && wrapped.Hour <= 7)))
        {
            throw new HintException(HalfHint);
        }

        // "tonight at 1" is after midnight, and 4 could be either. No evening is at 1.
        if (evening == true && !isAfternoon && clock is { Exact: false, Hour: >= 1 and <= 4 } small && (isNight || small.Hour < 4))
        {
            clock = isNight && small.Hour < 4 ? small with { Exact = true } : throw new HintException(HalfHint);
        }

        // "6am tonight" is a morning, and which one isn't said.
        if (isTonight && clock is { Exact: true, Hour: >= 5 and < 12 })
        {
            throw new HintException(DateHint);
        }

        bool IsPastMidnight(TimeOnly at) => evening == true && (at.Hour == 0 || (isNight && at.Hour < 5));

        if (named is { } dayName && work.Take(WeekBesideDay, IsBesideDay) is { } week)
        {
            if (week.Groups[3].Length == 0)
            {
                date = InNextWeek(dayName, week.Groups[2].Length > 0 ? 1 : 0, today);
            }
        }

        // "morning", "afternoon", "evening" or "night" when the line says it beside the day or the time.
        string? NamedPart()
        {
            if (evening is { } isLate)
            {
                return isAfternoon ? "afternoon" : isLate ? "evening" : "morning";
            }

            foreach (var regex in new[] { PartAfterDay, Period, ThisPart })
            {
                if (regex.Match(work.Text) is { Success: true } match)
                {
                    return match.Groups[1].Length > 0 ? match.Groups[1].Value.ToLowerInvariant() : "night";
                }
            }

            return null;
        }

        // Takes the end of "nov 14-15", which no item holds.
        void TakeDaysTo(int? year)
        {
            var start = date!.Value;
            var isNextYear = false;
            var (endMonth, endDay) = (0, 0);
            var taken = work.TakeDay(DaysTo, (match, _, after) =>
            {
                int Group(int number) => Number(match.Groups[number].Value);
                var month = match.Groups[2].Length > 0 ? MonthOf(match.Groups[2].Value)
                    : match.Groups[4].Length > 0 ? Group(4)
                    : match.Groups[7].Length > 0 ? MonthOf(match.Groups[7].Value)
                    : start.Month;
                var isPlain = match.Groups[8].Length > 0;
                var day = Group(match.Groups[3].Length > 0 ? 3 : match.Groups[5].Length > 0 ? 5 : match.Groups[6].Length > 0 ? 6 : 8);
                var isRange = month is >= 1 and <= 12 && day >= 1 && day <= DateTime.DaysInMonth(start.Year, month) && (month != start.Month || day > start.Day);

                // "nov 14-12" is no range, but in "dec 12 - 20 people" and "nov 14 to 3 people" the number is something else.
                var isTight = match.Groups[1].Success && match.Groups[1].Length == 0;
                if (!isRange && isPlain && isTight)
                {
                    throw new HintException(DateHint);
                }

                isNextYear = month < start.Month;
                (endMonth, endDay) = (month, day);
                return isRange && (!isPlain || isTight || RangeCanEnd.IsMatch(after));
            });
            if (taken is null)
            {
                return;
            }

            if (year is null && taken.Groups[9].Length > 0)
            {
                // "dec 30 - jan 2, 2027" starts the year before the one it ends in.
                var starts = isNextYear ? Number(taken.Groups[9].Value) - 1 : Number(taken.Groups[9].Value);
                date = MakeDate(starts, start.Month, start.Day, today, pastDays);
            }
            else if (year is null && start > today && StartedLastYear(start, isNextYear, endMonth, endDay, today) is { } began)
            {
                // "nov 20 - dec 28" on Dec 25 is still going on, so it began this November and not the next.
                date = began;
            }

            AskWhichIsDue();
        }

        // "due nov 14-15" could be due either day.
        void AskWhichIsDue()
        {
            if (deadline)
            {
                throw new HintException(DateHint);
            }
        }

        // A plain "christmas" may be the season, so it takes a time or "on" to be the day.
        bool IsHoliday(Match match, string before, string after)
        {
            var isLed = LeadsToDay.IsMatch(match.Value) || match.Groups[1].Length > 0;
            var isDay = match.Groups[2].Value.EndsWith("eve", StringComparison.OrdinalIgnoreCase) || match.Groups[2].Value.EndsWith("day", StringComparison.OrdinalIgnoreCase);
            if (match.Value.StartsWith("for", StringComparison.OrdinalIgnoreCase)
                || (match.Groups[4].Length > 0 && Number(match.Groups[4].Value) < today.Year)
                || (!isLed && (NotOnHoliday.IsMatch(before) || WeekAsTopic.IsMatch(before) || DoesThing.IsMatch(before))))
            {
                return false;
            }

            return DayCanEnd.IsMatch(after)
                ? isLed || isDay || (HasTime(before + after) && !GoesOn.IsMatch(after) && !AnotherDay.IsMatch(before + after))
                : isDay && HolidayEvent.IsMatch(after) && !AnotherDay.IsMatch(before + after);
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

        if (recurrence is null && (((date is not null || clock is not null) && UnreadRepeat.IsMatch(work.Text)) || (date is null && PluralWeekday.IsMatch(work.Text) && (clock is not null || BareHours.IsMatch(work.Text)))))
        {
            throw new HintException(RepeatHint);
        }

        if (date is null && recurrence is null && clock is not null && NamesUnreadDay(work.Text))
        {
            throw new HintException(DateHint);
        }

        if (date is not null && !remindMe && (work.Take(IsDue, (_, before, _) => !AsksWhat.IsMatch(before)) ?? work.Take(DueWord)) is not null)
        {
            deadline = true;
        }

        // "remind me tomorrow morning to call jo" is to call jo, not "morning to call jo".
        if (clock is null)
        {
            work.Take(PartFirst, (_, _, after) => isTomorrow || ToNext.IsMatch(after));
        }

        // "log on" and "stop by at 5" end in a word that was typed as part of it, not one left behind by a day.
        work.Take(SignOffAfterWhen);
        var keepsLast = visits || EndsInFiller.IsMatch(head) || (work.IsTimeLed && FillerBeforeTime.IsMatch(work.Text));
        var left = work.Text.Replace(DayGap, " ", StringComparison.Ordinal).Replace(TimeGap, " ", StringComparison.Ordinal).Replace(NameGap, often, StringComparison.Ordinal);
        foreach (var words in denied)
        {
            var at = left.IndexOf(DeniedGap, StringComparison.Ordinal);
            left = left[..at] + words + left[(at + DeniedGap.Length)..];
        }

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
            if (time is { } nightTime && IsPastMidnight(nightTime) && anchorWeekday is { } night)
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

                // Midnight at night is the one that ends that day: "at 12 tonight" is the start of tomorrow. So is 1 tonight,
                // unless it's past midnight already and 1 is still to come.
                if (IsPastMidnight(time.Value) && !(isTonight && now.Hour < 5 && given.ToDateTime(time.Value) > now))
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
    /// report friday" are done once, but "take my daily pill at 8am" and "weekly meeting friday 3pm" come back, with the
    /// word kept in the title since it's part of the name too.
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

    /// <summary>
    /// Whether another day beside the one read is joined to it by "or", "to" or a dash, which asks which day is meant.
    /// The pattern's first two groups are the day's name and that joiner, in the order they come.
    /// </summary>
    private static bool AsksWhichDay(Match other) =>
        new[] { other.Groups[1].Value, other.Groups[2].Value }.Any(part => part.Length > 0 && (!char.IsLetter(part[0]) || part.ToLowerInvariant() is "or" or "to" or "through" or "thru"));

    private static bool HasTime(string text) => TimeWord.IsMatch(text) || TimeHalf.IsMatch(text) || TimeColon.IsMatch(text) || TimeAt.IsMatch(text);

    /// <summary>Whether a day the parser can't read is left in the text, where it's when to do it rather than what to do.</summary>
    private static bool NamesUnreadDay(string text)
    {
        return Any(UnreadHoliday, (_, before, after) => (DayCanEnd.IsMatch(after) || HolidayEvent.IsMatch(after)) && IsForHoliday(before))
            || Any(DaysThing, (_, before, _) => !DoesThing.IsMatch(before))
            || Any(Yesterday, (_, before, _) => !AboutThing.IsMatch(before))
            || Any(UnreadNth, (match, _, after) => match.Groups[1].Length > 0 ? !NthOfThings.IsMatch(after) : DayCanEnd.IsMatch(after))
            || Any(UnreadDay, (_, before, after) => !WeekAsTopic.IsMatch(before) && (DayCanEnd.IsMatch(after) || NothingBefore.IsMatch(before)));

        // "dinner for christmas eve at 6" may be the day itself, but "shop for christmas at 3" is before it.
        static bool IsForHoliday(string before) => EndsInHolidayFor.IsMatch(before) ? !Errand.IsMatch(before) : !WeekAsTopic.IsMatch(before) && !DoesThing.IsMatch(before);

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
    /// When a range of two bare numbers starts: "from 2 to 3 tomorrow", where the line has a day, or "7-9 tonight", where it
    /// names a <paramref name="part"/> of the day that holds the hour. Null when they may be anything else.
    /// </summary>
    private static Clock? BareRangeStart(Match match, string before, string after, bool hasDay, string? part)
    {
        string Group(int number) => match.Groups[number].Value;
        if (Group(3).Length == 0 || Group(9).Length == 0 || Group(5).Length + Group(6).Length + Group(11).Length + Group(12).Length > 0
            || (before.Length > 0 && (char.IsAsciiDigit(before[^1]) || "$#/.:-\u2013\u2014".Contains(before[^1], StringComparison.Ordinal)))
            || !RangeCanEnd.IsMatch(after)
            || NumbersLabel.IsMatch(before)
            || NumberLabel.IsMatch(before)
            || TakesNumbers.IsMatch(before))
        {
            return null;
        }

        var (hour, end) = (Number(Group(3)), Number(Group(9)));
        if (hour is < 1 or > 12 || end is < 1 or > 12)
        {
            return null;
        }

        if (Group(1).Length > 0)
        {
            var joins = IsWord(match.Groups[1], "between") == (Group(7).Trim() == "and");
            var isDay = hasDay || (ShortDayNext.Match(before) is { Success: true } day && !NotADayAfter.IsMatch(before[..day.Index]));
            return joins && isDay && !ChangesAmount.IsMatch(before) ? new Clock(hour, 0, false) : null;
        }

        var fits = part switch
        {
            null => false,
            "morning" => hour is >= 5 and <= 11,
            "afternoon" => hour is 12 or <= 5,
            _ => hour is >= 5 and <= 11,
        };
        return fits && Group(7).Trim() != "and" && !MovesTime.IsMatch(before) ? new Clock(hour, 0, false) : null;
    }

    /// <summary>The part of the day the line's thing is in: "morning run", "night shift", "movie night". Null when the thing is only mentioned.</summary>
    private static Group? ThingsPart(string text)
    {
        foreach (var regex in new[] { PartFirstThing, PartOfThing, ThingNight })
        {
            foreach (Match match in regex.Matches(text))
            {
                var before = text[..match.Groups[1].Index];
                if (!AboutThing.IsMatch(before) || GoesFor.IsMatch(before))
                {
                    return match.Groups[1];
                }
            }
        }

        return null;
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

    /// <summary>A holiday in the year said, or the next time it comes round, which is today on the day itself.</summary>
    private static DateOnly ComingHoliday(string name, int? year, DateOnly today)
    {
        var word = name.ToLowerInvariant();
        var isEve = word.EndsWith("eve", StringComparison.Ordinal);
        var date = On(year ?? today.Year);
        return year is null && date < today ? On(today.Year + 1) : date;

        DateOnly On(int year) => word[0] switch
        {
            'c' or 'x' => new DateOnly(year, 12, isEve ? 24 : 25),
            'n' => isEve ? new DateOnly(year, 12, 31) : new DateOnly(year, 1, 1),
            'h' => new DateOnly(year, 10, 31),
            'v' => new DateOnly(year, 2, 14),

            // Thanksgiving is the fourth Thursday of November.
            _ => new DateOnly(year, 11, 22 + (((int)DayOfWeek.Thursday - (int)new DateOnly(year, 11, 22).DayOfWeek + 7) % 7)),
        };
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

    private static DateOnly MakeDate(int? year, int month, int day, DateOnly today, int pastDays)
    {
        var chosen = year ?? today.Year;
        if (month is < 1 or > 12 || day < 1 || chosen < 1 || day > DateTime.DaysInMonth(chosen, month))
        {
            throw new HintException(DateHint);
        }

        var date = new DateOnly(chosen, month, day);
        if (year is not null)
        {
            return date;
        }

        // A day just gone is the one meant, across the year's edge too: "dec 31" on Jan 1 was yesterday.
        var gone = today.AddDays(-pastDays);
        return date < gone ? date.AddYears(1)
            : date > today && chosen > 1 && day <= DateTime.DaysInMonth(chosen - 1, month) && new DateOnly(chosen - 1, month, day) >= gone ? new DateOnly(chosen - 1, month, day)
            : date;
    }

    /// <summary>
    /// The first day of a range read as starting in the year to come, a year back, when that range holds today:
    /// "dec 1 - jan 15" on Jan 10. Null when it wouldn't, or the days don't exist that year.
    /// </summary>
    private static DateOnly? StartedLastYear(DateOnly start, bool endsNextYear, int endMonth, int endDay, DateOnly today)
    {
        var year = start.Year - 1;
        var endYear = endsNextYear ? year + 1 : year;
        if (year < 1 || start.Day > DateTime.DaysInMonth(year, start.Month) || endMonth is < 1 or > 12 || endDay < 1 || endDay > DateTime.DaysInMonth(endYear, endMonth))
        {
            return null;
        }

        var began = new DateOnly(year, start.Month, start.Day);
        return began <= today && new DateOnly(endYear, endMonth, endDay) >= today ? began : null;
    }

    private static string Tidy(string text, bool wantsReminder, bool keepsLast)
    {
        var title = Spaces.Replace(EmptyBrackets.Replace(Spaces.Replace(text, " "), ""), " ").Replace(" ,", ",", StringComparison.Ordinal).Trim();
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

    private static bool IsNext(string word) => word.Equals("next", StringComparison.OrdinalIgnoreCase) || word.Equals("nxt", StringComparison.OrdinalIgnoreCase);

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
