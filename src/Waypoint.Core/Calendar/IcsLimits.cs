namespace Waypoint.Core.Calendar;

/// <summary>
/// How much one calendar may hold, so a broken or hostile one can't freeze the app or fill the memory. Each is well
/// above any real school or work calendar that fits in the 10 MB a read may fetch. Reaching one is a failed read, which
/// keeps the events already stored. The phone's IcsLimits.kt has the same numbers.
/// </summary>
internal static class IcsLimits
{
    /// <summary>Characters in one line once its folds are joined. Long descriptions are a few thousand.</summary>
    public const int LineLength = 1_000_000;

    /// <summary>Lines in the file once folds are joined. A 10 MB calendar of ordinary lines has under 300,000.</summary>
    public const int Lines = 500_000;

    /// <summary>Events in the file, in the window or not. Ten meetings every workday for 15 years is under 40,000.</summary>
    public const int Events = 50_000;

    /// <summary>Blocks open inside each other. A real one is three deep: the calendar, an event, its alarm.</summary>
    public const int Depth = 100;

    /// <summary>
    /// Work spent on repeats and occurrences, counted in steps: each date a rule tries, each RDATE and EXDATE, and
    /// each occurrence kept (<see cref="OccurrenceCost"/> and one for each of its event's lines). A calendar of 2,000
    /// weekly meetings takes under 3 million.
    /// </summary>
    public const long Work = 10_000_000;

    public const int OccurrenceCost = 20;

    /// <summary>Looking for a zone by a name that hasn't been met yet, which is slow when it isn't known.</summary>
    public const int ZoneCost = 100;

    /// <summary>Reading a file's own rules for one, and comparing them with the zones that are known.</summary>
    public const int ZoneRulesCost = 5_000;

    /// <summary>Characters in all the occurrences together, since each repeat carries its event's whole text.</summary>
    public const long Text = 40_000_000;

    /// <summary>A longer title is cut here, not refused: matching its words takes time that grows with the square of its length.</summary>
    public const int TitleLength = 1_000;

    /// <summary>A longer zone name isn't looked up. Real ones are under 60.</summary>
    public const int ZoneName = 255;

    /// <summary>The unknown zones kept to show, each cut at <see cref="ShownZoneName"/>.</summary>
    public const int ShownZones = 10;

    public const int ShownZoneName = 100;

    /// <summary><paramref name="text"/> cut at <paramref name="most"/> characters, never through the middle of one.</summary>
    public static string Cut(string text, int most) =>
        text.Length <= most ? text : text[..(char.IsHighSurrogate(text[most - 1]) ? most - 1 : most)];
}

/// <summary>
/// A calendar that reached one of <see cref="IcsLimits"/>, or took too long. The message is a reason that fits after
/// "Couldn't read it at 10:42 AM:", and never has the link or anything from the calendar in it.
/// </summary>
public sealed class CalendarTooBigException(string reason = CalendarTooBigException.TooMuch) : FormatException(reason)
{
    public const string TooMuch = "it has more in it than Waypoint can read";

    public const string TooSlow = "it took too long to work out";
}
