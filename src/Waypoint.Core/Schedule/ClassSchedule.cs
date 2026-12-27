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

/// <summary>
/// One specific occurrence of a class. On a day a calendar event stands in for a regular entry
/// (<see cref="SameCommitment"/>), <see cref="Meeting"/> has the event's title, time and place,
/// <see cref="Regular"/> is the entry as it was typed, and <see cref="CalendarEvent"/> is the event's id.
/// </summary>
public sealed record ClassOccurrence(ClassMeeting Meeting, DateTime Start)
{
    public ClassMeeting? Regular { get; init; }

    public long? CalendarEvent { get; init; }
}

/// <summary>
/// The term and its weekly classes. The running app keeps one of these and changes it in place with
/// <see cref="Use"/> when classes are saved on the Settings page, so everything holding it sees the new classes
/// without a restart. Its values are swapped all at once, so a reader never sees half of a change.
/// <para>
/// With <see cref="Calendar"/> set, a meeting that a calendar event is the same as that day comes back as that event
/// (<see cref="SameCommitment.AsOccurrence"/>), and one the calendar canceled or moved that day doesn't come back at
/// all, so a class that's typed here and also in a calendar link counts once everywhere this is read.
/// </para>
/// </summary>
public sealed record ClassSchedule
{
    // How far ahead the next class is looked for, so a term with no end date still finishes looking.
    private const int LookAheadDays = 366;

    /// <summary>How far ahead the top bar looks for a class only a calendar has.</summary>
    private const int CalendarAheadDays = 28;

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

    /// <summary>
    /// The calendars' timed events from one day through another, for telling which meetings a calendar also has.
    /// Null when there are no calendars to look at. <see cref="Use"/> leaves it as it is.
    /// </summary>
    public Func<DateOnly, DateOnly, IReadOnlyList<CalendarSlot>>? Calendar { get; set; }

    /// <summary>
    /// Says whether what <see cref="Calendar"/> reads has changed: the same from one call to the next while nothing
    /// has, and null when that can't be told. With it set, the calendars' events are read once and kept until it
    /// changes. Without it, or while it's null, every question reads them itself.
    /// </summary>
    public Func<string?>? CalendarStamp { get; set; }

    /// <summary>The calendars' timed events that start on a day; none without calendars.</summary>
    public IReadOnlyList<CalendarSlot> CalendarOn(DateOnly date) =>
        Calendar?.Invoke(date, date).Where(slot => DateOnly.FromDateTime(slot.Start) == date).ToList() ?? [];

    /// <summary>Takes on another schedule's term and classes, in place.</summary>
    public void Use(ClassSchedule other) => _values = other._values;

    public bool IsInClass(DateTime now)
    {
        var date = DateOnly.FromDateTime(now);
        return OnDay(_values, date, Slots()).Any(occurrence => now >= occurrence.Start && now < date.ToDateTime(occurrence.Meeting.End));
    }

    /// <summary>The earliest meeting on a day that bedtime plans around, or null if there's none.</summary>
    public ClassOccurrence? GetFirstClass(DateOnly date) => GetClasses(date).FirstOrDefault(occurrence => occurrence.Meeting.PlanNight);

    /// <summary>A day's classes in order.</summary>
    public IReadOnlyList<ClassOccurrence> GetClasses(DateOnly date) => OnDay(_values, date, Slots());

    /// <summary>The classes of <paramref name="days"/> days from <paramref name="first"/>, in order, with the calendars read once for all of them.</summary>
    public IReadOnlyList<ClassOccurrence> GetClasses(DateOnly first, int days)
    {
        var values = _values;
        var slots = Slots();
        return Enumerable.Range(0, days).SelectMany(offset => OnDay(values, first.AddDays(offset), slots)).ToList();
    }

    /// <summary>
    /// The next meeting that hasn't started yet, of those <paramref name="which"/> lets through, or null once there are
    /// none. <paramref name="which"/> is asked about the meeting as it was typed.
    /// </summary>
    public ClassOccurrence? GetNextClass(DateTime now, Func<ClassMeeting, bool>? which = null)
    {
        var values = _values;
        if (!values.Meetings.Any(meeting => which is null || which(meeting)))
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
        var slots = Slots();
        for (var date = first; date <= last; date = date.AddDays(1))
        {
            var next = OnDay(values, date, slots)
                .Where(occurrence => occurrence.Start > now && (which is null || which(occurrence.Regular ?? occurrence.Meeting)))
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

    /// <summary>
    /// The next thing the top bar names: the next meeting, or a class only a calendar has when that comes first within
    /// <see cref="CalendarAheadDays"/> days. One that shows as a typed item is left to To do, as in the briefing.
    /// </summary>
    public ClassOccurrence? GetNextShown(DateTime now)
    {
        var next = GetNextClass(now);
        if (Slots(always: true) is not { } slots)
        {
            return next;
        }

        var today = DateOnly.FromDateTime(now);
        for (var offset = 0; offset <= CalendarAheadDays; offset++)
        {
            var date = today.AddDays(offset);
            if (next is not null && DateOnly.FromDateTime(next.Start) < date)
            {
                return next;
            }

            // One at the same time as a meeting is most likely what stands in for it, so the meeting is kept.
            var slot = slots.On(date)
                .Where(slot => slot.Type == EventType.Class && !slot.Gone && !slot.ShownAsItem && slot.Start > now && (next is null || slot.Start < next.Start))
                .MinBy(slot => slot.Start);
            if (slot is not null)
            {
                var end = DateOnly.FromDateTime(slot.End) == date ? TimeOnly.FromDateTime(slot.End) : TimeOnly.MaxValue;
                var meeting = new ClassMeeting(slot.Title, slot.Place?.Trim() ?? "", [date.DayOfWeek], TimeOnly.FromDateTime(slot.Start), end, slot.LeaveMinutes, StartsOn: date, EndsOn: date);
                return new ClassOccurrence(meeting, slot.Start) { CalendarEvent = slot.EventId };
            }
        }

        return next;
    }

    /// <summary>
    /// A day's meetings in order, each as it really is that day: as typed, as the calendar event that stands in for
    /// it, or left out when the calendar canceled or moved it, or the user marked that event done or canceled.
    /// An event stands in once: a second meeting it also covers is left out. A meeting the calendar moved to this day
    /// or this time is here as that event, with the meeting's own minutes to get there and Time to leave: also on a
    /// no-class date or outside the term, where nothing is typed but the calendar put a make-up class.
    /// </summary>
    private static IReadOnlyList<ClassOccurrence> OnDay(Values values, DateOnly date, SlotBook? slots)
    {
        var typed = date >= values.TermStart && date <= values.TermEnd && !values.NoClassDates.Contains(date);
        if (!typed && slots is null)
        {
            return [];
        }

        var found = new List<ClassOccurrence>();
        var used = new HashSet<long>();
        foreach (var meeting in values.Meetings.Where(meeting => typed && meeting.HappensOn(date)))
        {
            if (slots is null)
            {
                found.Add(new ClassOccurrence(meeting, date.ToDateTime(meeting.Start)));
            }
            else if (SameCommitment.StandIn(meeting, date, slots.On(date)) is { } slot)
            {
                if (used.Add(slot.EventId) && !slot.Gone)
                {
                    found.Add(SameCommitment.AsOccurrence(meeting, date, slot));
                }
            }
            else if (!SameCommitment.SpeaksFor(meeting, date, slots.On))
            {
                found.Add(new ClassOccurrence(meeting, date.ToDateTime(meeting.Start)));
            }
        }

        // A meeting the calendar moved here, from another day or another time today, is still that meeting.
        if (slots is not null)
        {
            bool HappensOn(ClassMeeting meeting, DateOnly day) =>
                day >= values.TermStart && day <= values.TermEnd && !values.NoClassDates.Contains(day) && meeting.HappensOn(day);
            // The same feed under two calendar links has the moved meeting twice: it's still one meeting.
            var moved = new HashSet<(ClassMeeting Meeting, DateTime From)>();
            foreach (var slot in slots.On(date).Where(slot => !slot.Gone && slot.Original is not null && !used.Contains(slot.EventId)).ToList())
            {
                if (SameCommitment.MovedFrom(slot, values.Meetings, HappensOn, slots.On) is { } meeting && used.Add(slot.EventId) && moved.Add((meeting, slot.Original!.Value)))
                {
                    found.Add(SameCommitment.AsOccurrence(meeting, date, slot));
                }
            }
        }

        return found.OrderBy(occurrence => occurrence.Start).ToList();
    }

    private readonly KeptSlots _kept = new();

    /// <summary>
    /// The calendars' events for one question. With <see cref="CalendarStamp"/> saying nothing has changed since the
    /// last question, they're the ones read for that one. The stamp is read first, so what's kept under it was read no
    /// earlier than it: a change made in between is at worst read again by the next question, never missed.
    /// </summary>
    private SlotBook? Slots(bool always = false)
    {
        // With nothing typed there's no meeting a calendar could stand in for, so only a question about the calendars' own needs them.
        if (Calendar is not { } read || (!always && _values.Meetings.Length == 0))
        {
            return null;
        }

        if (CalendarStamp?.Invoke() is not { } stamp)
        {
            return new SlotBook(read);
        }

        var kept = _kept.Now;
        if (kept is null || kept.Stamp != stamp || kept.Read != read)
        {
            _kept.Now = kept = new Kept(stamp, read, new SlotBook(read));
        }

        return kept.Book;
    }

    /// <summary>What was read while the stamp was this.</summary>
    private sealed record Kept(string Stamp, Func<DateOnly, DateOnly, IReadOnlyList<CalendarSlot>> Read, SlotBook Book);

    /// <summary>Where the kept events are held. Never part of what makes two schedules the same.</summary>
    private sealed class KeptSlots
    {
        public volatile Kept? Now;

        public override bool Equals(object? obj) => obj is KeptSlots;

        public override int GetHashCode() => 0;
    }

    /// <summary>
    /// The calendars' events by day, read a stretch at a time as days are asked for: the weeks either side of a day
    /// that <see cref="SameCommitment.SpeaksFor"/> looks at, and a few weeks on, so looking ahead day by day reads
    /// only now and then. The last few stretches stay, so one kept between questions doesn't read again for today
    /// after a look months ahead. Each stretch is whole before it's seen, so two threads can ask at once.
    /// </summary>
    private sealed class SlotBook(Func<DateOnly, DateOnly, IReadOnlyList<CalendarSlot>> read)
    {
        private const int Around = 7 * SameCommitment.LookWeeks;
        private const int Ahead = 28;
        private const int StretchesKept = 8;

        private volatile Stretch[] _stretches = [];

        public IEnumerable<CalendarSlot> On(DateOnly date)
        {
            var stretches = _stretches;
            foreach (var known in stretches)
            {
                if (date >= known.From && date <= known.To)
                {
                    return known.ByDay[date];
                }
            }

            var from = Add(date, -2 * Around);
            var to = Add(date, 2 * Around + Ahead);
            var stretch = new Stretch(from, to, SameCommitment.OnThisClock(read(from, to)).ToLookup(slot => DateOnly.FromDateTime(slot.Start)));
            _stretches = [stretch, .. stretches.Take(StretchesKept - 1)];
            return stretch.ByDay[date];
        }

        private sealed record Stretch(DateOnly From, DateOnly To, ILookup<DateOnly, CalendarSlot> ByDay);

        private static DateOnly Add(DateOnly date, int days) =>
            days < 0 ? (date.DayNumber + days < DateOnly.MinValue.DayNumber ? DateOnly.MinValue : date.AddDays(days))
            : date.DayNumber + days > DateOnly.MaxValue.DayNumber ? DateOnly.MaxValue : date.AddDays(days);
    }

    private sealed record Values(DateOnly TermStart, DateOnly TermEnd, ClassMeeting[] Meetings, DateOnly[] NoClassDates, int FirstWarningMinutes);
}
