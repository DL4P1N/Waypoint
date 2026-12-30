namespace Waypoint.Core.Calendar;

/// <summary>
/// One event, or one time a repeating event happens, as read from a calendar link.
/// <para>
/// <see cref="Uid"/> and <see cref="Occurrence"/> together name it and stay the same from one read to the next, so
/// done marks and moved dates can stay on the right occurrence. <see cref="Occurrence"/> is <c>""</c> for a one-off
/// event, else the original start written as the series' DTSTART writes it: <c>20261218</c> for a whole day,
/// <c>20261218T174500Z</c> for a UTC series, or the series' own wall clock <c>20261218T090000</c>. A moved occurrence
/// keeps the key of the one it replaces.
/// </para>
/// </summary>
/// <param name="Summary">The whole title with any <c>[group]</c> suffix, escapes undone and spaces collapsed, for the guesser.</param>
/// <param name="Title">The title without a Canvas-style group suffix such as <c>[ENGL 101]</c>.</param>
/// <param name="Group">That suffix's text, or null when there is none.</param>
/// <param name="AllDay">True for a whole-day event, which has dates but no times.</param>
/// <param name="Date">The day it starts: the event's own date when all-day, else the start's date in the device's zone.</param>
/// <param name="Start">When it starts, or null when all-day.</param>
/// <param name="EndDate">For an all-day event, the day after its last day, as in iCalendar. Null otherwise.</param>
/// <param name="End">When it ends, or null when all-day. Equal to <paramref name="Start"/> when the event has no length.</param>
/// <param name="Repeats">True for every occurrence of a series: one with RRULE, RDATE or RECURRENCE-ID.</param>
/// <param name="Rule">The series' RRULE text, such as <c>FREQ=WEEKLY;BYDAY=MO,WE</c>, or null.</param>
public sealed record CalendarOccurrence(
    string Uid,
    string Occurrence,
    string Summary,
    string Title,
    string? Group,
    bool AllDay,
    DateOnly Date,
    DateTimeOffset? Start,
    DateOnly? EndDate,
    DateTimeOffset? End,
    string? Location,
    string? Description,
    bool Repeats,
    string? Rule)
{
    /// <summary>The event as the guesser reads it, with its times on the wall clock of <paramref name="zone"/>.</summary>
    public GuessEvent ToGuessEvent(TimeZoneInfo zone, bool seenWeekly = false)
    {
        DateTimeOffset Midnight(DateOnly date) => TimeZoneInfo.ConvertTime(IcsZones.ToInstant(date.ToDateTime(TimeOnly.MinValue), zone), zone);
        return new GuessEvent(
            Uid,
            Summary,
            Start is { } start ? TimeZoneInfo.ConvertTime(start, zone) : Midnight(Date),
            AllDay ? (EndDate is { } endDate ? Midnight(endDate) : null) : (End is { } end ? TimeZoneInfo.ConvertTime(end, zone) : null),
            AllDay,
            Rule,
            Location,
            Description,
            seenWeekly);
    }
}

/// <summary>What one read of a calendar found.</summary>
/// <param name="Name">X-WR-CALNAME, the name the calendar gives itself, or null.</param>
/// <param name="Events">The occurrences in the window, soonest first.</param>
/// <param name="UnknownZones">
/// Zone names that couldn't be found, in the order they were met: an unknown X-WR-TIMEZONE, and TZIDs whose times were
/// read in X-WR-TIMEZONE or the device's zone instead.
/// </param>
/// <param name="RepeatsNotFullyRead">True when a repeat rule used parts Waypoint doesn't follow, so only its first time was kept.</param>
/// <param name="TooManyEvents">True when the window held more than the most allowed, so only the soonest were kept.</param>
public sealed record CalendarRead(
    string? Name,
    IReadOnlyList<CalendarOccurrence> Events,
    IReadOnlyList<string> UnknownZones,
    bool RepeatsNotFullyRead,
    bool TooManyEvents)
{
    /// <summary>Shown after a read with nothing in it, when there was something before (see <see cref="CalendarLinkSync"/>).</summary>
    public const string EmptyNote = "It was empty this time, so Waypoint keeps what it had until it's read again.";

    public const string RepeatsNote = "Some repeating events couldn't be read fully.";

    /// <summary>Plain lines for the calendar's status, empty when the read went cleanly.</summary>
    public IReadOnlyList<string> Notes
    {
        get
        {
            var notes = new List<string>();
            if (UnknownZones.Count > 0)
            {
                notes.Add($"Some times may be off: the calendar uses a time zone Waypoint doesn't know ({string.Join(", ", UnknownZones)}).");
            }

            if (RepeatsNotFullyRead)
            {
                notes.Add(RepeatsNote);
            }

            if (TooManyEvents)
            {
                notes.Add($"This calendar has more than {IcsParser.MostOccurrences:N0} events close to now, so only the soonest {IcsParser.MostOccurrences:N0} are shown.");
            }

            return notes;
        }
    }
}

/// <summary>
/// How a calendar is read. The window runs from 30 days before <see cref="Now"/> to 180 days after it: an occurrence
/// is kept when it starts on or after the first and before the second. A whole day starts at midnight in
/// <see cref="Zone"/>.
/// </summary>
/// <param name="Now">The moment of the read.</param>
/// <param name="Zone">The device's zone: dates are given in it, and times with no zone and no X-WR-TIMEZONE are read in it.</param>
public sealed record IcsReadOptions(DateTimeOffset Now, TimeZoneInfo Zone)
{
    /// <summary>
    /// When false, one-off events outside the window are kept too. Only the single-feed reader uses that, so it keeps
    /// every event it always had.
    /// </summary>
    public bool WindowOneOffs { get; init; } = true;

    /// <summary>The most occurrences one calendar gives in the window. The soonest are kept.</summary>
    public int MostEvents { get; init; } = IcsParser.MostOccurrences;

    /// <summary>The most work repeats may take. See <see cref="IcsLimits.Work"/>.</summary>
    internal long MostWork { get; init; } = IcsLimits.Work;

    /// <summary>Stops the read partway, with an <see cref="OperationCanceledException"/>.</summary>
    public CancellationToken Stop { get; init; }

    public DateTimeOffset WindowStart => Now.AddDays(-IcsParser.DaysBefore);

    public DateTimeOffset WindowEnd => Now.AddDays(IcsParser.DaysAfter);

    /// <summary>Now in the given zone.</summary>
    public static IcsReadOptions For(DateTimeOffset now, TimeZoneInfo zone) => new(now, zone);
}
