using System.Text.RegularExpressions;
using Waypoint.Core.Calendar;

namespace Waypoint.Core.Schedule;

/// <summary>
/// A timed calendar event as the regular schedule sees it: any type but a deadline, from a calendar that's still
/// there, and not a hidden series. <paramref name="Start"/> and <paramref name="End"/> are local; an event with no
/// length has them equal. <paramref name="Gone"/> is true once the user marked it done or canceled it.
/// <paramref name="TravelMinutes"/> is its calendar's way there, none for a shift, which is worked from home.
/// <paramref name="Series"/> is the same for every occurrence of one repeating event. <paramref name="LeaveMinutes"/>
/// is the calendar's way there when the calendar has Time to leave on, else 0. <paramref name="Original"/> is when
/// its series first had this occurrence, which differs from <paramref name="Start"/> once the calendar moved it; null
/// for a one-off event. <paramref name="ShownAsItem"/> is true when it shows as the typed item it matched.
/// </summary>
public sealed record CalendarSlot(long EventId, DateTime Start, DateTime End, string Title, string? Group, string? Place, EventType Type, bool Gone = false, int TravelMinutes = 0, string? Series = null, int LeaveMinutes = 0, DateTime? Original = null, bool ShownAsItem = false)
{
    /// <summary>Whether it's something to be at, which takes up its time: a class, a shift, an appointment or an exam that's still on.</summary>
    public bool IsCommitment => !Gone && Type is EventType.Class or EventType.Shift or EventType.Appointment or EventType.Exam;
}

/// <summary>
/// Tells when a regular schedule entry and a calendar event are the same thing, so it shows and counts once
/// (docs/design/general-calendar-plan.md 2.5). The phone's Commitments.kt follows the same rules, and both are held to
/// shared/calendar/tests/schedule-vectors.json.
/// <para>
/// They're the same on a day when the event starts that day, their times overlap by at least a quarter of the shorter one or they
/// start within <see cref="SameStartMinutes"/> minutes of each other, and they share a course code, a title, or (for two classes, two
/// shifts or two appointments) a place. The calendar's event is then what counts: it has that day's real title, time and
/// place. It keeps what only the entry knows: its minutes to get there, Time to leave and Plan my night.
/// </para>
/// <para>
/// On a day with no such event, the entry gives way all the same when the calendar has it on that weekday both in an
/// earlier and in a later week: the same repeating event up to <see cref="LookWeeks"/> weeks off, or separate events
/// with one title up to <see cref="LookWeeksApart"/> weeks off. The calendar then speaks for that weekday, and leaving
/// the day out is how it says canceled or moved. Exams and other one-off events of the course say nothing about the
/// weeks between them. Otherwise the entry fills in.
/// </para>
/// <para>
/// An occurrence the calendar moved away from such a day is still the entry, at its new time (<see cref="MovedFrom"/>).
/// </para>
/// </summary>
public static class SameCommitment
{
    public const int SameStartMinutes = 10;

    /// <summary>How many weeks before and after a day the calendar is looked at, to tell whether it speaks for that weekday.</summary>
    public const int LookWeeks = 5;

    /// <summary>The same for events that aren't one repeating event but share a title, as some calendars write a weekly class.</summary>
    public const int LookWeeksApart = 2;

    private static readonly Lazy<Regex> CourseCode = new(() => new Regex(GuessRules.Packed.CourseCode.Pattern, RegexOptions.CultureInvariant));

    /// <summary>Whether <paramref name="slot"/> is <paramref name="entry"/> as it happens on <paramref name="date"/>. The entry's own first and last day aren't looked at.</summary>
    public static bool IsSame(ClassMeeting entry, DateOnly date, CalendarSlot slot)
    {
        if (DateOnly.FromDateTime(slot.Start) != date)
        {
            return false;
        }

        var start = date.ToDateTime(entry.Start);
        var end = entry.End > entry.Start ? date.ToDateTime(entry.End) : date.AddDays(1).ToDateTime(entry.End);
        var shared = (slot.End < end ? slot.End : end) - (slot.Start > start ? slot.Start : start);
        var shorter = slot.End - slot.Start < end - start ? slot.End - slot.Start : end - start;
        var overlaps = slot.End > slot.Start ? shared > TimeSpan.Zero && shared * 4 >= shorter : slot.Start >= start && slot.Start < end;
        if (!overlaps && Math.Abs((slot.Start - start).TotalMinutes) > SameStartMinutes)
        {
            return false;
        }

        var codes = Codes(entry.Course);
        return (codes.Count > 0 && codes.Overlaps(Codes(slot.Title, slot.Group)))
            || Normal(entry.Course) is { Length: > 0 } title && title == Normal(slot.Title)
            || (PlaceCounts(entry.Type, slot.Type) && Normal(entry.Room) is { Length: > 0 } place && place == Normal(slot.Place));
    }

    /// <summary>
    /// The event among <paramref name="onDate"/> that stands in for the entry that day, or null: the one that starts
    /// closest to the entry's start, and of two as close, the one given first.
    /// </summary>
    public static CalendarSlot? StandIn(ClassMeeting entry, DateOnly date, IEnumerable<CalendarSlot> onDate)
    {
        var start = date.ToDateTime(entry.Start);
        return onDate
            .Where(slot => IsSame(entry, date, slot))
            .OrderBy(slot => Math.Abs((slot.Start - start).Ticks))
            .FirstOrDefault();
    }

    /// <summary>
    /// True when the calendar has the entry every week on this weekday, seen in an earlier and in a later week, so a day
    /// it leaves out is one it canceled or moved. <paramref name="on"/> gives a day's events.
    /// </summary>
    public static bool SpeaksFor(ClassMeeting entry, DateOnly date, Func<DateOnly, IEnumerable<CalendarSlot>> on)
    {
        List<(int Week, CalendarSlot Slot)> Seen(int direction) => Enumerable.Range(1, LookWeeks)
            .Select(week => (Week: week, Day: date.AddDays(7 * week * direction)))
            .SelectMany(at => on(at.Day).Where(slot => slot.Type != EventType.Exam && IsSame(entry, at.Day, slot)).Select(slot => (at.Week, slot)))
            .ToList();
        var before = Seen(-1);
        if (before.Count == 0)
        {
            return false;
        }

        var after = Seen(1);
        return before.Any(a => after.Any(b =>
            (a.Slot.Series is { } series && series == b.Slot.Series)
            || (a.Week <= LookWeeksApart && b.Week <= LookWeeksApart && Normal(a.Slot.Title) == Normal(b.Slot.Title))));
    }

    /// <summary>
    /// When a repeating event's occurrence was first set for, from its key (<see cref="CalendarOccurrence.Occurrence"/>):
    /// the series' own start that day, which a moved occurrence keeps. Null for a one-off or a whole-day event. A key
    /// with a Z is given in local time. One without is on the series' own clock, which is another time zone's when
    /// the calendar's is: <see cref="OnThisClock"/> puts those right.
    /// </summary>
    public static DateTime? OriginalStart(string? occurrence)
    {
        if (string.IsNullOrEmpty(occurrence))
        {
            return null;
        }

        var utc = occurrence[^1] == 'Z';
        return DateTime.TryParseExact(utc ? occurrence[..^1] : occurrence, "yyyyMMdd'T'HHmmss", System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.None, out var read)
            ? utc ? DateTime.SpecifyKind(read, DateTimeKind.Utc).ToLocalTime() : read
            : null;
    }

    /// <summary>
    /// The events with <see cref="CalendarSlot.Original"/> in local time. A key says when on the series' own clock,
    /// and nothing kept says which time zone that is, so it's told from the series itself: its occurrences that
    /// weren't moved are all as far from their keys, an hour for an Eastern calendar read in Central. The distance
    /// most of a series' occurrences share, two at least, is taken off every key of that series. With no two alike
    /// the keys are read as local time.
    /// </summary>
    public static IReadOnlyList<CalendarSlot> OnThisClock(IReadOnlyList<CalendarSlot> slots)
    {
        var apart = slots
            .Where(slot => slot is { Series: not null, Original: not null })
            .GroupBy(slot => slot.Series!, StringComparer.Ordinal)
            .Select(series => (series.Key, Shared: series
                .GroupBy(slot => slot.Original!.Value - slot.Start)
                .Where(same => same.Count() >= 2)
                .OrderByDescending(same => same.Count())
                .ThenBy(same => same.Key.Duration())
                .Select(same => (TimeSpan?)same.Key)
                .FirstOrDefault()))
            .Where(series => series.Shared is { } shared && shared != TimeSpan.Zero)
            .ToDictionary(series => series.Key, series => series.Shared!.Value, StringComparer.Ordinal);
        return apart.Count == 0
            ? slots
            : slots.Select(slot => slot is { Series: { } series, Original: { } original } && apart.TryGetValue(series, out var shared) ? slot with { Original = original - shared } : slot).ToList();
    }

    /// <summary>
    /// The entry that <paramref name="slot"/> is, moved: the calendar first had this occurrence at the entry's time on a
    /// day the entry happens (<paramref name="happensOn"/>), nothing stands in for the entry there, and the calendar
    /// speaks for that day, so the entry was left out of it. The moved occurrence is then the entry at its new time,
    /// and keeps the entry's minutes to get there and Time to leave. Null when it's no entry's.
    /// </summary>
    public static ClassMeeting? MovedFrom(CalendarSlot slot, IEnumerable<ClassMeeting> entries, Func<ClassMeeting, DateOnly, bool> happensOn, Func<DateOnly, IEnumerable<CalendarSlot>> on)
    {
        if (slot.Original is not { } original || original == slot.Start)
        {
            return null;
        }

        var from = DateOnly.FromDateTime(original);
        var was = slot with { Start = original, End = original + (slot.End - slot.Start) };
        return entries.FirstOrDefault(entry => happensOn(entry, from) && IsSame(entry, from, was) && StandIn(entry, from, on(from)) is null && SpeaksFor(entry, from, on));
    }

    /// <summary>
    /// The entry's occurrence on a day a calendar event stands in for it: the event's title, time and place (the
    /// entry's place when the event has none, and the entry's length when the event has none), as an Exam when the
    /// event is one and otherwise as the entry's own type. The entry's minutes to get there and Time to leave are kept,
    /// and it plans the night when the entry does or the event is a class, shift, appointment or exam. An appointment
    /// whose calendar has Time to leave on with a longer way there uses that: the schedule's alert is its only one.
    /// </summary>
    public static ClassOccurrence AsOccurrence(ClassMeeting entry, DateOnly date, CalendarSlot slot)
    {
        var length = slot.End > slot.Start ? slot.End - slot.Start
            : entry.End > entry.Start ? entry.End - entry.Start
            : entry.End - entry.Start + TimeSpan.FromDays(1);
        var endsAt = slot.Start + length;
        var meeting = entry with
        {
            Days = entry.Days.Contains(date.DayOfWeek) ? entry.Days : [date.DayOfWeek],
            Course = slot.Title,
            Room = string.IsNullOrWhiteSpace(slot.Place) ? entry.Room : slot.Place.Trim(),
            Start = TimeOnly.FromDateTime(slot.Start),
            End = DateOnly.FromDateTime(endsAt) == date ? TimeOnly.FromDateTime(endsAt) : TimeOnly.MaxValue,
            Type = slot.Type == EventType.Exam ? EventType.Exam : entry.Type,
            TravelMinutes = slot.Type == EventType.Appointment && entry.GetsLeaveAlerts ? Math.Max(entry.TravelMinutes, slot.LeaveMinutes) : entry.TravelMinutes,
            PlanNight = entry.PlanNight || slot.Type is EventType.Class or EventType.Shift or EventType.Appointment or EventType.Exam,
            StartsOn = date,
            EndsOn = date,
        };
        return new ClassOccurrence(meeting, slot.Start) { Regular = entry, CalendarEvent = slot.EventId };
    }

    /// <summary>A shared place is enough for two classes (or a class and an exam), two shifts or two appointments, which can't be in one place twice. Two plain events can.</summary>
    private static bool PlaceCounts(EventType entry, EventType slot) => entry switch
    {
        EventType.Class => slot is EventType.Class or EventType.Exam,
        EventType.Shift => slot == EventType.Shift,
        EventType.Appointment => slot == EventType.Appointment,
        _ => false,
    };

    /// <summary>Course codes written without spaces or dashes: "CS 220" and "CS-220" are both "CS220".</summary>
    private static HashSet<string> Codes(params string?[] texts) => texts
        .Where(text => !string.IsNullOrEmpty(text))
        .SelectMany(text => CourseCode.Value.Matches(text!).Select(match => match.Value.Replace(" ", "", StringComparison.Ordinal).Replace("-", "", StringComparison.Ordinal)))
        .ToHashSet(StringComparer.Ordinal);

    private static string Normal(string? text) => string.Join(' ', EventGuesser.Tokens(text ?? ""));
}
