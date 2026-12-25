using System.Text.RegularExpressions;
using Waypoint.Core.Calendar;

namespace Waypoint.Core.Schedule;

/// <summary>
/// A timed calendar event as the regular schedule sees it: any type but a deadline, from a calendar that's still
/// there, and not a hidden series. <paramref name="Start"/> and <paramref name="End"/> are local; an event with no
/// length has them equal. <paramref name="Gone"/> is true once the user marked it done or canceled it.
/// <paramref name="TravelMinutes"/> is its calendar's way there, none for a shift, which is worked from home.
/// </summary>
public sealed record CalendarSlot(long EventId, DateTime Start, DateTime End, string Title, string? Group, string? Place, EventType Type, bool Gone = false, int TravelMinutes = 0)
{
    /// <summary>Whether it's something to be at, which takes up its time: a class, a shift, an appointment or an exam that's still on.</summary>
    public bool IsCommitment => !Gone && Type is EventType.Class or EventType.Shift or EventType.Appointment or EventType.Exam;
}

/// <summary>
/// Tells when a regular schedule entry and a calendar event are the same thing, so it shows and counts once
/// (docs/design/general-calendar-plan.md 2.5). The phone's Commitments.kt follows the same rules, and both are held to
/// shared/calendar/tests/schedule-vectors.json.
/// <para>
/// They're the same on a day when the event starts that day, their times overlap or they start within
/// <see cref="SameStartMinutes"/> minutes of each other, and they share a course code, a title, or (for two classes, two
/// shifts or two appointments) a place. The calendar's event is then what counts: it has that day's real title, time and
/// place. It keeps what only the entry knows: its minutes to get there, Time to leave and Plan my night.
/// </para>
/// <para>
/// On a day with no such event, the entry gives way all the same when the calendar has it on that weekday both in an
/// earlier and in a later week, up to <see cref="LookWeeks"/> weeks off: the calendar speaks for that weekday, and
/// leaving the day out is how it says canceled or moved. Otherwise the entry fills in.
/// </para>
/// </summary>
public static class SameCommitment
{
    public const int SameStartMinutes = 10;

    /// <summary>How many weeks before and after a day the calendar is looked at, to tell whether it speaks for that weekday.</summary>
    public const int LookWeeks = 5;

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
        var overlaps = slot.End > slot.Start ? slot.Start < end && slot.End > start : slot.Start >= start && slot.Start < end;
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
    /// True when the calendar has the entry on this weekday in an earlier and in a later week, so a day it leaves out
    /// is one it canceled or moved. <paramref name="on"/> gives a day's events.
    /// </summary>
    public static bool SpeaksFor(ClassMeeting entry, DateOnly date, Func<DateOnly, IEnumerable<CalendarSlot>> on)
    {
        bool Has(int direction) => Enumerable.Range(1, LookWeeks)
            .Select(week => date.AddDays(7 * week * direction))
            .Any(day => on(day).Any(slot => IsSame(entry, day, slot)));
        return Has(-1) && Has(1);
    }

    /// <summary>
    /// The entry's occurrence on a day a calendar event stands in for it: the event's title, time and place (the
    /// entry's place when the event has none, and the entry's length when the event has none), as an Exam when the
    /// event is one and otherwise as the entry's own type. The entry's minutes to get there and Time to leave are kept,
    /// and it plans the night when the entry does or the event is a class, shift, appointment or exam.
    /// </summary>
    public static ClassOccurrence AsOccurrence(ClassMeeting entry, DateOnly date, CalendarSlot slot)
    {
        var length = slot.End > slot.Start ? slot.End - slot.Start
            : entry.End > entry.Start ? entry.End - entry.Start
            : entry.End - entry.Start + TimeSpan.FromDays(1);
        var endsAt = slot.Start + length;
        var meeting = entry with
        {
            Course = slot.Title,
            Room = string.IsNullOrWhiteSpace(slot.Place) ? entry.Room : slot.Place.Trim(),
            Start = TimeOnly.FromDateTime(slot.Start),
            End = DateOnly.FromDateTime(endsAt) == date ? TimeOnly.FromDateTime(endsAt) : TimeOnly.MaxValue,
            Type = slot.Type == EventType.Exam ? EventType.Exam : entry.Type,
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
