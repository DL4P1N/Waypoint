using Waypoint.Core.Calendar;

namespace Waypoint.Core.Schedule;

/// <summary>
/// A weekly meeting, in local time: a class, or any entry of the regular schedule (docs/design/general-calendar-plan.md 1.2).
/// <paramref name="Course"/> is its name and <paramref name="Room"/> its place. <paramref name="Type"/> is Class, Shift,
/// Appointment or Event. <paramref name="LeaveAlerts"/> says whether Time to leave comes before it, and
/// <paramref name="PlanNight"/> whether bedtime plans around it. <paramref name="StartsOn"/>, <paramref name="EndsOn"/>
/// and <paramref name="SkipDates"/> are its own first and last day and the days it doesn't happen.
/// <paramref name="Id"/> is its row in regular_schedule, or 0.
/// </summary>
public sealed record ClassMeeting(
    string Course,
    string Room,
    DayOfWeek[] Days,
    TimeOnly Start,
    TimeOnly End,
    int TravelMinutes = 0,
    EventType Type = EventType.Class,
    bool LeaveAlerts = true,
    bool PlanNight = true,
    DateOnly? StartsOn = null,
    DateOnly? EndsOn = null,
    DateOnly[]? SkipDates = null,
    long Id = 0)
{
    /// <summary>Whether it happens on a date, by its days, its own first and last day, and its skipped days.</summary>
    public bool HappensOn(DateOnly date) =>
        Days.Contains(date.DayOfWeek)
        && (StartsOn is not { } first || date >= first)
        && (EndsOn is not { } last || date <= last)
        && !(SkipDates?.Contains(date) ?? false);

    /// <summary>Time to leave: on when asked for, never for a work shift, since the user works from home.</summary>
    public bool GetsLeaveAlerts => LeaveAlerts && Type != EventType.Shift;
}

/// <summary>One specific occurrence of a class.</summary>
public sealed record ClassOccurrence(ClassMeeting Meeting, DateTime Start);

/// <summary>
/// The term and its weekly classes. The running app keeps one of these and changes it in place with
/// <see cref="Use"/> when classes are saved on the Settings page, so everything holding it sees the new classes
/// without a restart. Its values are swapped all at once, so a reader never sees half of a change.
/// </summary>
public sealed record ClassSchedule
{
    // How far ahead the next class is looked for, so a term with no end date still finishes looking.
    private const int LookAheadDays = 366;

    private Values _values;

    public ClassSchedule(DateOnly TermStart, DateOnly TermEnd, ClassMeeting[] Meetings, DateOnly[] NoClassDates, int FirstWarningMinutes = 15) =>
        _values = new Values(TermStart, TermEnd, Meetings ?? [], NoClassDates ?? [], FirstWarningMinutes);

    /// <summary>No classes at all, for when none are set up yet.</summary>
    public static ClassSchedule Empty() => new(DateOnly.MinValue, DateOnly.MinValue, [], []);

    public DateOnly TermStart { get => _values.TermStart; init => _values = _values with { TermStart = value }; }

    public DateOnly TermEnd { get => _values.TermEnd; init => _values = _values with { TermEnd = value }; }

    public ClassMeeting[] Meetings { get => _values.Meetings; init => _values = _values with { Meetings = value ?? [] }; }

    public DateOnly[] NoClassDates { get => _values.NoClassDates; init => _values = _values with { NoClassDates = value ?? [] }; }

    public int FirstWarningMinutes { get => _values.FirstWarningMinutes; init => _values = _values with { FirstWarningMinutes = value }; }

    /// <summary>Takes on another schedule's term and classes, in place.</summary>
    public void Use(ClassSchedule other) => _values = other._values;

    public bool IsInClass(DateTime now)
    {
        var values = _values;
        var date = DateOnly.FromDateTime(now);
        var time = TimeOnly.FromDateTime(now);

        return date >= values.TermStart
            && date <= values.TermEnd
            && !values.NoClassDates.Contains(date)
            && values.Meetings.Any(meeting => meeting.HappensOn(date) && time >= meeting.Start && time < meeting.End);
    }

    /// <summary>The earliest meeting on a day that bedtime plans around, or null if there's none.</summary>
    public ClassOccurrence? GetFirstClass(DateOnly date) => GetClasses(date).FirstOrDefault(occurrence => occurrence.Meeting.PlanNight);

    /// <summary>A day's classes in order.</summary>
    public IReadOnlyList<ClassOccurrence> GetClasses(DateOnly date)
    {
        var values = _values;
        if (date < values.TermStart || date > values.TermEnd || values.NoClassDates.Contains(date))
        {
            return [];
        }

        return values.Meetings
            .Where(meeting => meeting.HappensOn(date))
            .Select(meeting => new ClassOccurrence(meeting, date.ToDateTime(meeting.Start)))
            .OrderBy(occurrence => occurrence.Start)
            .ToList();
    }

    /// <summary>The next meeting that hasn't started yet, of those <paramref name="which"/> lets through, or null once there are none.</summary>
    public ClassOccurrence? GetNextClass(DateTime now, Func<ClassMeeting, bool>? which = null)
    {
        var values = _values;
        var meetings = which is null ? values.Meetings : values.Meetings.Where(which).ToArray();
        if (meetings.Length == 0)
        {
            return null;
        }

        var first = DateOnly.FromDateTime(now);
        if (first < values.TermStart)
        {
            first = values.TermStart;
        }

        var last = first <= DateOnly.MaxValue.AddDays(-LookAheadDays) && first.AddDays(LookAheadDays) < values.TermEnd
            ? first.AddDays(LookAheadDays)
            : values.TermEnd;
        for (var date = first; date <= last; date = date.AddDays(1))
        {
            if (values.NoClassDates.Contains(date))
            {
                continue;
            }

            var next = meetings
                .Where(meeting => meeting.HappensOn(date))
                .Select(meeting => new ClassOccurrence(meeting, date.ToDateTime(meeting.Start)))
                .Where(occurrence => occurrence.Start > now)
                .MinBy(occurrence => occurrence.Start);

            if (next is not null)
            {
                return next;
            }

            if (date == DateOnly.MaxValue)
            {
                break;
            }
        }

        return null;
    }

    private sealed record Values(DateOnly TermStart, DateOnly TermEnd, ClassMeeting[] Meetings, DateOnly[] NoClassDates, int FirstWarningMinutes);
}
