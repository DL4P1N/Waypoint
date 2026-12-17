namespace Waypoint.Core.Calendar;

/// <summary>
/// Spots events that come back every week without saying so: a work rota or a school feed often sends each week's
/// meeting as its own event. That's the guesser's <c>seenWeekly</c> (docs/design/general-calendar-plan.md 3.1: "the same
/// series appears weekly 3 or more times"). The phone's WeeklySeries.kt does the same.
/// <para>
/// Events with an RRULE are left to their rule. The rest are grouped by title stem, weekday and start time in the
/// user's zone, and a group counts as weekly when it has <see cref="MinWeeks"/> dates in a row, each a week after the
/// last.
/// </para>
/// </summary>
public static class WeeklySeries
{
    public const int MinWeeks = 3;

    /// <summary>The UIDs of the events that are seen weekly. <paramref name="stem"/> is the guesser's title stem.</summary>
    public static IReadOnlySet<string> SeenWeekly(IEnumerable<CalendarOccurrence> occurrences, TimeZoneInfo zone, Func<string, string> stem)
    {
        var groups = occurrences
            .Where(occurrence => !occurrence.AllDay && occurrence.Start is not null && string.IsNullOrWhiteSpace(occurrence.Rule))
            .GroupBy(occurrence =>
            {
                var local = IcsZones.WallClock(occurrence.Start!.Value, zone);
                return (stem(occurrence.Summary), local.DayOfWeek, local.TimeOfDay);
            });

        var weekly = new HashSet<string>(StringComparer.Ordinal);
        foreach (var group in groups)
        {
            var dates = group.Select(occurrence => DateOnly.FromDateTime(IcsZones.WallClock(occurrence.Start!.Value, zone))).Distinct().Order().ToList();
            var run = 1;
            for (var index = 1; index < dates.Count; index++)
            {
                run = dates[index].DayNumber - dates[index - 1].DayNumber == 7 ? run + 1 : 1;
                if (run >= MinWeeks)
                {
                    weekly.UnionWith(group.Select(occurrence => occurrence.Uid));
                    break;
                }
            }
        }

        return weekly;
    }
}
