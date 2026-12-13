using Waypoint.Core.Calendar;
using Waypoint.Core.Data;

namespace Waypoint.Core.Capture;

/// <summary>Which To do rows a filter and the search box let through. Steps go with their parent, so only top rows are asked about.</summary>
public static class ToDoFilters
{
    /// <summary>The short course code an item belongs to, from the feed or from the item itself.</summary>
    public static string? CourseOf(StoredItem item, ItemPlacement? placement) =>
        (item.Course ?? placement?.Course) is { Length: > 0 } course ? ItemGroups.ShortCourse(course.Trim()) : null;

    /// <summary>
    /// A null filter is All. A calendar filter holds its calendar's events, found by <paramref name="calendarOf"/>, and
    /// anything in the groups nested under it. Personal holds typed items only: calendar events are under their calendar.
    /// A typed item that stands in for a calendar event, found by <paramref name="standInOf"/>, is under that event's
    /// calendar and group too, not Personal (plan 2.5), and stays in a filter of the user's own it was put in.
    /// </summary>
    public static bool Matches(ToDoFilter? filter, StoredItem item, ItemPlacement? placement, Func<StoredItem, long?>? calendarOf = null,
        Func<StoredItem, CalendarStandIn?>? standInOf = null)
    {
        if (filter is null)
        {
            return true;
        }

        var own = CourseOf(item, placement);
        var standIn = item.Source == ItemSource.Calendar ? null : standInOf?.Invoke(item);
        var course = own ?? standIn?.Course;
        return filter.Source switch
        {
            FilterSource.Group => course == filter.Course,
            FilterSource.Calendar => (item.Source == ItemSource.Calendar && calendarOf?.Invoke(item) == filter.Calendar)
                || (standIn is not null && standIn.Calendar == filter.Calendar)
                || (course is not null && (filter.Groups ?? []).Contains(course)),
            FilterSource.Personal => item.Source != ItemSource.Calendar && standIn is null && course is null && placement?.FilterId is null,
            _ => own is null && placement?.FilterId == filter.Id,
        };
    }

    /// <summary>Every word typed has to be in the title or the class, in any order.</summary>
    public static bool MatchesSearch(string? search, StoredItem item, ItemPlacement? placement, IEnumerable<StoredItem>? steps = null)
    {
        var words = (search ?? "").Split(' ', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        if (words.Length == 0)
        {
            return true;
        }

        var text = string.Join(' ', new[] { item.Title, item.Course, placement?.Course }.Concat((steps ?? []).Select(step => step.Title)).Where(part => part is not null));
        return words.All(word => text.Contains(word, StringComparison.OrdinalIgnoreCase));
    }
}
