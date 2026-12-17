using Waypoint.Core.Capture;

namespace Waypoint.Core.Calendar;

/// <summary>
/// Whether a typed item and a calendar event are the same thing (docs/design/general-calendar-plan.md 2.5), so To do shows
/// them as one row. All of these must hold:
/// <list type="number">
/// <item>The same local date (the moved date, for an event the user moved).</item>
/// <item>The titles match once normalized: one contains the other, or at least <see cref="WordOverlap"/> of the longer
/// one's words are in both.</item>
/// <item>Both start within <see cref="TimeApart"/> of each other. One with no time has nothing to disagree with.</item>
/// <item>Their kinds fit: a Deadline or Task with a Deadline, an Exam with an Exam, an Event or Reminder with a class,
/// appointment, event or shift.</item>
/// </list>
/// </summary>
public static class CalendarMatching
{
    public const double WordOverlap = 0.6;

    public static readonly TimeSpan TimeApart = TimeSpan.FromMinutes(60);

    private static readonly HashSet<string> Skipped = new(StringComparer.Ordinal) { "the", "a", "my", "due", "for" };

    public static bool IsSame(ItemKind kind, string itemTitle, DateOnly itemDate, TimeOnly? itemTime, EventType type, string eventTitle, DateOnly eventDate, TimeOnly? eventTime)
    {
        if (itemDate != eventDate || !KindsFit(kind, type))
        {
            return false;
        }

        if (itemTime is { } a && eventTime is { } b && Math.Abs((a.ToTimeSpan() - b.ToTimeSpan()).TotalMinutes) > TimeApart.TotalMinutes)
        {
            return false;
        }

        return TitlesMatch(itemTitle, eventTitle);
    }

    public static bool KindsFit(ItemKind kind, EventType type) => kind switch
    {
        ItemKind.Deadline or ItemKind.Task => type == EventType.Deadline,
        ItemKind.Exam => type == EventType.Exam,
        ItemKind.Event or ItemKind.Reminder => type is EventType.Class or EventType.Appointment or EventType.Event or EventType.Shift,
        _ => false,
    };

    public static bool TitlesMatch(string first, string second)
    {
        var a = Words(first);
        var b = Words(second);
        if (a.Count == 0 || b.Count == 0)
        {
            return false;
        }

        var joinedA = string.Join(' ', a);
        var joinedB = string.Join(' ', b);
        if ($" {joinedA} ".Contains($" {joinedB} ", StringComparison.Ordinal) || $" {joinedB} ".Contains($" {joinedA} ", StringComparison.Ordinal))
        {
            return true;
        }

        var shared = a.Distinct(StringComparer.Ordinal).Count(b.Contains);
        return shared >= WordOverlap * Math.Max(a.Distinct(StringComparer.Ordinal).Count(), b.Distinct(StringComparer.Ordinal).Count());
    }

    /// <summary>The title lowercased, without a [COURSE] suffix, punctuation or the skipped little words.</summary>
    public static List<string> Words(string title) =>
        EventGuesser.Tokens(EventGuesser.Packed.SplitGroup(title).Title).Where(word => !Skipped.Contains(word)).ToList();
}
