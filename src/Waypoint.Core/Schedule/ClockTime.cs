using Waypoint.Core.Calendar;

namespace Waypoint.Core.Schedule;

/// <summary>Clock times on this PC, counted in real time.</summary>
public static class ClockTime
{
    /// <summary>
    /// The clock time a span of real time before another. Taking minutes off the clock's own reading is an hour wrong
    /// when the clocks change in between: an hour before 3:30 AM on the night they go forward is 1:30 AM, not 2:30 AM,
    /// which never comes. The phones count the same way.
    /// </summary>
    public static DateTime Before(DateTime local, TimeSpan lead)
    {
        if (lead <= TimeSpan.Zero)
        {
            return local;
        }

        var zone = TimeZoneInfo.Local;
        return DateTime.SpecifyKind(TimeZoneInfo.ConvertTime(IcsZones.ToInstant(local, zone) - lead, zone).DateTime, local.Kind);
    }
}
