namespace Waypoint.Core.Schedule;

public enum ClassAlertStage
{
    Warning,
    LeaveNow,
}

public sealed record ClassAlert(ClassAlertStage Stage, ClassOccurrence Class, DateTime LeaveAt);

/// <summary>
/// Decides when to alert about the next commitment with Time to leave on: one warning before it's time to leave,
/// then repeated interrupts until the alert is acknowledged or it starts. It looks at the regular schedule's entries
/// with Time to leave on (never a work shift: the user works from home), and at <paramref name="calendarNext"/>, the
/// next class or exam from a calendar whose Time to leave is on, whichever comes first.
/// </summary>
public sealed class ClassAlertTracker(ClassSchedule schedule, Func<DateTime, ClassOccurrence?>? calendarNext = null)
{
    private static readonly TimeSpan RepeatInterval = TimeSpan.FromMinutes(2);

    private readonly HashSet<string> _warned = [];
    private readonly HashSet<string> _acknowledged = [];
    private readonly Dictionary<string, DateTime> _lastInterrupt = [];

    /// <summary>Returns the alert to show right now, if any.</summary>
    public ClassAlert? Check(DateTime now)
    {
        var regular = schedule.GetNextClass(now, meeting => meeting.GetsLeaveAlerts);
        var fromCalendar = calendarNext?.Invoke(now);
        var next = regular is null ? fromCalendar : fromCalendar is null || LeaveAt(regular) <= LeaveAt(fromCalendar) ? regular : fromCalendar;
        if (next is null || _acknowledged.Contains(Key(next)))
        {
            return null;
        }

        var leaveAt = LeaveAt(next);

        if (now >= leaveAt)
        {
            if (_lastInterrupt.TryGetValue(Key(next), out var last) && now - last < RepeatInterval)
            {
                return null;
            }

            _lastInterrupt[Key(next)] = now;
            return new ClassAlert(ClassAlertStage.LeaveNow, next, leaveAt);
        }

        // A warning during another class is just noise, since that class ending is the cue.
        if (now >= leaveAt.AddMinutes(-schedule.FirstWarningMinutes) && !schedule.IsInClass(now) && _warned.Add(Key(next)))
        {
            return new ClassAlert(ClassAlertStage.Warning, next, leaveAt);
        }

        return null;
    }

    public void Acknowledge(ClassOccurrence occurrence) => _acknowledged.Add(Key(occurrence));

    /// <summary>The same meeting at the same time, however it was read: a calendar's is read afresh on every check.</summary>
    public static string Key(ClassOccurrence occurrence) => $"{occurrence.Meeting.Course}|{occurrence.Start:O}";

    private static DateTime LeaveAt(ClassOccurrence occurrence) => ClockTime.Before(occurrence.Start, TimeSpan.FromMinutes(occurrence.Meeting.TravelMinutes));
}
