using System.Globalization;

namespace Waypoint.Core.Calendar;

/// <summary>
/// A typed item that moved with the calendar event it stands in for (docs/design/general-calendar-plan.md 2.5): the calendar
/// moved the event from <paramref name="From"/> to <paramref name="To"/>, and the item, still on the old day, went with it.
/// </summary>
public sealed record CalendarFollow(long ItemId, string Title, DateOnly From, DateOnly To, string Calendar);

/// <summary>The calendar that a typed item stands in for an event of, and that event's group, such as a course code.</summary>
public sealed record CalendarStandIn(long Calendar, string? Course);

/// <summary>What To do says about items following their calendar, and about a week with nothing from the calendars.</summary>
public static class CalendarFollows
{
    /// <summary>To do's quiet line when no calendar has anything from today through the next 6 days.</summary>
    public const string QuietWeek = "Nothing from your calendars in the next 7 days.";

    /// <summary>The days, today included, the quiet line looks at.</summary>
    public const int QuietWeekDays = 7;

    /// <summary>"today", "tomorrow", a weekday within the week, otherwise a short date such as "Fri, Dec 18".</summary>
    public static string Day(DateOnly date, DateOnly today) => (date.DayNumber - today.DayNumber) switch
    {
        0 => "today",
        1 => "tomorrow",
        > 1 and < 7 => date.ToString("dddd", CultureInfo.InvariantCulture),
        _ => date.ToString("ddd, MMM d", CultureInfo.InvariantCulture),
    };

    /// <summary>The undo bar after a read moved items: "Moved Paper 2 to Friday, as Made up school says."</summary>
    public static string Message(IReadOnlyList<CalendarFollow> follows, DateOnly today) => follows switch
    {
        [var one] => $"Moved {one.Title} to {Day(one.To, today)}, as {one.Calendar} says.",
        _ => $"Moved {follows.Count} items to new days, as your calendars say.",
    };
}
