namespace Waypoint.Core.Schedule;

public enum ClassAlertStage
{
    Warning,
    LeaveNow,
}

public sealed record ClassAlert(ClassAlertStage Stage, ClassOccurrence Class, DateTime LeaveAt);

/// <summary>
/// Decides when to alert about each coming commitment with Time to leave on: one warning before it's time to leave,
/// then repeated interrupts until the alert is acknowledged or it starts. It looks at the regular schedule's entries
/// with Time to leave on (never a work shift: the user works from home), and at <paramref name="calendarComing"/>, the
/// ones coming up from calendars whose Time to leave is on (<see cref="Data.WaypointDatabase.GetCalendarLeaves"/>).
/// </summary>
public sealed class ClassAlertTracker(ClassSchedule schedule, Func<DateTime, IReadOnlyList<ClassOccurrence>>? calendarComing = null)
{
    private static readonly TimeSpan RepeatInterval = TimeSpan.FromMinutes(2);

    /// <summary>The days looked at, today included: more than the longest way there (<see cref="ClassSetup.MaxTravelMinutes"/>).</summary>
    private const int DaysAhead = 3;

    private readonly HashSet<string> _warned = [];
    private readonly HashSet<string> _acknowledged = [];
    private readonly Dictionary<string, DateTime> _lastInterrupt = [];

    /// <summary>Returns the alert to show right now, if any.</summary>
    public ClassAlert? Check(DateTime now)
    {
        // The one to leave for first comes first, whichever starts first. A class can be here twice, from the schedule and
        // from its calendar with another way there: it's one alert, for the longer way.
        var coming = schedule.GetClasses(DateOnly.FromDateTime(now), DaysAhead)
            .Where(occurrence => occurrence.Start > now && (occurrence.Regular ?? occurrence.Meeting).GetsLeaveAlerts)
            .Concat(calendarComing?.Invoke(now) ?? [])
            .OrderBy(LeaveAt)
            .DistinctBy(Key)
            .Where(occurrence => !_acknowledged.Contains(Key(occurrence)));
        foreach (var next in coming)
        {
            var leaveAt = LeaveAt(next);

            if (now >= leaveAt)
            {
                if (_lastInterrupt.TryGetValue(Key(next), out var last) && now - last < RepeatInterval)
                {
                    continue;
                }

                _lastInterrupt[Key(next)] = now;
                return new ClassAlert(ClassAlertStage.LeaveNow, next, leaveAt);
            }

            // A warning during another class is just noise, since that class ending is the cue.
            if (now >= leaveAt.AddMinutes(-schedule.FirstWarningMinutes) && !schedule.IsInClass(now) && _warned.Add(Key(next)))
            {
                return new ClassAlert(ClassAlertStage.Warning, next, leaveAt);
            }
        }

        return null;
    }

    public void Acknowledge(ClassOccurrence occurrence) => _acknowledged.Add(Key(occurrence));

    /// <summary>The same meeting at the same time, however it was read: a calendar's is read afresh on every check.</summary>
    public static string Key(ClassOccurrence occurrence) => $"{occurrence.Meeting.Course}|{occurrence.Start:O}";

    private static DateTime LeaveAt(ClassOccurrence occurrence) => ClockTime.Before(occurrence.Start, TimeSpan.FromMinutes(occurrence.Meeting.TravelMinutes));
}
