using Waypoint.Core.Calendar;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Budget;

/// <summary>A timed shift read from a work calendar, in local time, with the calendar's name.</summary>
public sealed record WorkCalendarShift(string Calendar, DateTime Start, DateTime End);

/// <summary>
/// The shifts pay is estimated from: the hours typed under Work hours, and the shifts in the calendars set to Usually
/// Work shift, each counted once. The phone's PayShifts.kt follows the same rules, and both are held to
/// shared/budget/pay-shift-vectors.json.
/// <para>
/// A date with its own typed hours, a day off included, is just those. Otherwise the calendar's shifts that day are
/// what's worked, in place of the usual hours. On a day the calendar has none the usual hours count, unless the
/// calendar has them on that weekday in the weeks around it (<see cref="SameCommitment.SpeaksFor"/>), so a shift it
/// dropped or moved isn't paid at its old time. Time two shifts share counts once.
/// </para>
/// </summary>
public static class PayShifts
{
    /// <summary>Both sides are called this when they're compared: typed hours have no name, and any shift will do.</summary>
    private const string AnyShift = "Work";

    /// <summary><paramref name="typed"/> gives a day's typed shifts, and whether they were typed for that date alone.</summary>
    public static Func<DateOnly, IReadOnlyList<WorkShift>> Join(IReadOnlyList<WorkCalendarShift> calendar, Func<DateOnly, (IReadOnlyList<WorkShift> Shifts, bool Dated)> typed)
    {
        // One with no end says nothing about its hours, and one of a day or more isn't a shift.
        var byDay = calendar
            .Where(shift => shift.End > shift.Start && shift.End - shift.Start < TimeSpan.FromDays(1))
            .ToLookup(shift => DateOnly.FromDateTime(shift.Start));
        if (byDay.Count == 0)
        {
            return date => typed(date).Shifts;
        }

        // Each day is asked for as itself and as the day before the next, and again for each payday.
        var worked = new Dictionary<DateOnly, List<(DateTime Start, DateTime End, string? Calendar)>>();
        return date =>
        {
            // The day before too, since a night shift ends in this one.
            var until = On(date.AddDays(-1)).Select(shift => shift.End).DefaultIfEmpty(DateTime.MinValue).Max();
            var counted = new List<WorkShift>();
            foreach (var shift in On(date).OrderBy(shift => shift.Start))
            {
                var start = shift.Start > until ? shift.Start : until;
                if (shift.End > start)
                {
                    counted.Add(new WorkShift(date, TimeOnly.FromDateTime(start), TimeOnly.FromDateTime(shift.End)) { Calendar = shift.Calendar });
                    until = shift.End;
                }
            }

            return counted;
        };

        List<(DateTime Start, DateTime End, string? Calendar)> On(DateOnly date) =>
            worked.TryGetValue(date, out var known) ? known : worked[date] = Read(date);

        List<(DateTime Start, DateTime End, string? Calendar)> Read(DateOnly date)
        {
            var (shifts, dated) = typed(date);
            if (!dated && byDay.Contains(date))
            {
                return byDay[date].Select(shift => (shift.Start, shift.End, (string?)shift.Calendar)).ToList();
            }

            return shifts
                .Where(shift => shift.End != shift.Start && (dated || !SameCommitment.SpeaksFor(Entry(shift), date, Slots)))
                .Select(shift => (shift.Starts, shift.Ends, (string?)null))
                .ToList();
        }

        IEnumerable<CalendarSlot> Slots(DateOnly date) =>
            byDay[date].Select(shift => new CalendarSlot(0, shift.Start, shift.End, AnyShift, null, null, EventType.Shift));

        static ClassMeeting Entry(WorkShift shift) => new(AnyShift, "", [shift.Date.DayOfWeek], shift.Start, shift.End, Type: EventType.Shift);
    }
}
