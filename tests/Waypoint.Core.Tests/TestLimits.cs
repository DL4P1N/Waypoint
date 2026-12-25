namespace Waypoint.Core.Tests;

/// <summary>Limits for tests that aren't about the limit, so a busy machine can't make them fail.</summary>
internal static class TestLimits
{
    /// <summary>How long working out a calendar may take, in place of <see cref="Calendar.CalendarLinkSync.ReadTime"/>.</summary>
    public static readonly TimeSpan CalendarRead = TimeSpan.FromMinutes(10);
}
