using Waypoint.Core.Calendar;

namespace Waypoint.Core.Tests;

/// <summary>Made-up rota events sent one week at a time, the same cases as the phone's WeeklySeriesTest.</summary>
public class WeeklySeriesTests
{
    private static readonly TimeZoneInfo Chicago = IcsReadTests.Chicago;
    private static readonly DateOnly Tuesday = new(2026, 12, 1);

    private static CalendarOccurrence Shift(string uid, DateOnly date, string title = "Front desk", string? rule = null)
    {
        var start = TimeZoneInfo.ConvertTime(new DateTimeOffset(date.ToDateTime(new TimeOnly(16, 0)), Chicago.GetUtcOffset(date.ToDateTime(new TimeOnly(16, 0)))), TimeZoneInfo.Utc);
        return new CalendarOccurrence(uid, "", title, title, null, false, date, start, null, start.AddHours(1), null, null, false, rule);
    }

    private static IReadOnlySet<string> Weekly(IEnumerable<CalendarOccurrence> events) =>
        WeeklySeries.SeenWeekly(events, Chicago, EventGuesser.Packed.TitleStem);

    [Fact]
    public void Three_weeks_in_a_row_is_weekly()
    {
        var events = Enumerable.Range(0, 3).Select(week => Shift($"s{week}", Tuesday.AddDays(7 * week))).Append(Shift("other", Tuesday, "Inventory"));

        Assert.Equal(new HashSet<string> { "s0", "s1", "s2" }, Weekly(events));
    }

    [Fact]
    public void Two_weeks_or_a_gap_is_not()
    {
        Assert.Empty(Weekly(Enumerable.Range(0, 2).Select(week => Shift($"s{week}", Tuesday.AddDays(7 * week)))));
        Assert.Empty(Weekly(new[] { 0, 1, 3 }.Select(week => Shift($"s{week}", Tuesday.AddDays(7 * week)))));
    }

    [Fact]
    public void Numbered_titles_share_a_stem_and_rules_are_left_to_their_rrule()
    {
        var numbered = Enumerable.Range(0, 3).Select(week => Shift($"w{week}", Tuesday.AddDays(7 * week), $"Week {week + 1} meeting"));
        Assert.Equal(new HashSet<string> { "w0", "w1", "w2" }, Weekly(numbered));

        var ruled = Enumerable.Range(0, 3).Select(week => Shift("r", Tuesday.AddDays(7 * week), rule: "FREQ=DAILY"));
        Assert.Empty(Weekly(ruled));
    }

    [Fact]
    public void Seen_weekly_feeds_the_guessers_weekly_meeting_rule()
    {
        var calendarEvent = Shift("s0", Tuesday);
        var calendar = new GuessCalendar("Personal");

        var once = EventGuesser.Packed.Guess(calendarEvent.ToGuessEvent(Chicago), calendar, []);
        var weekly = EventGuesser.Packed.Guess(calendarEvent.ToGuessEvent(Chicago, seenWeekly: true), calendar, []);

        Assert.Equal(once.Points[EventType.Class] + 1, weekly.Points[EventType.Class]);
    }
}
