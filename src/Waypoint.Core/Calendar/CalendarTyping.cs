namespace Waypoint.Core.Calendar;

/// <summary>
/// One occurrence with the type the app uses, the guesser's top type, its confidence, where the type came from, and
/// whether a correction hides its series.
/// </summary>
public sealed record TypedOccurrence(
    CalendarOccurrence Occurrence,
    EventType Type,
    EventType Guess,
    int Confidence,
    TypeSource Source,
    bool Hidden = false);

/// <summary>
/// Gives every occurrence of one read its type, with the shared guesser (docs/design/general-calendar-plan.md 3). The phone's
/// CalendarTyping.kt does the same, step for step.
/// <para>
/// One rule sits on top of the shared one: a work shift is never guessed. A shift brings Time to leave, bedtime and the
/// Work color, so an event only counts as one when the user says so: the calendar is Usually Work shift, or a
/// correction says it. A guessed shift becomes the calendar's Usually type, else Event, and keeps Shift as its guess so
/// Check these can show it.
/// </para>
/// </summary>
public static class CalendarTyping
{
    public static IReadOnlyList<TypedOccurrence> Type(
        IReadOnlyList<CalendarOccurrence> read,
        GuessCalendar calendar,
        TimeZoneInfo zone,
        EventGuesser guesser,
        IReadOnlyList<TypeRule>? userRules = null,
        CancellationToken stop = default)
    {
        var rules = userRules ?? [];
        var weekly = WeeklySeries.SeenWeekly(read, zone, guesser.TitleStem);
        var hiddenSeries = rules.Where(rule => rule.Hidden && rule.Scope == TypeRuleScope.Series).Select(rule => rule.Key).ToHashSet(StringComparer.Ordinal);
        var hiddenTitles = rules.Where(rule => rule.Hidden && rule.Scope == TypeRuleScope.Title).Select(rule => rule.Key).ToHashSet(StringComparer.Ordinal);
        return read.Select(occurrence =>
        {
            stop.ThrowIfCancellationRequested();
            var guess = guesser.Guess(occurrence.ToGuessEvent(zone, weekly.Contains(occurrence.Uid)), calendar, rules);
            var type = guess.Type == EventType.Shift && guess.Source == TypeSource.Guess && calendar.Usually != EventType.Shift
                ? calendar.Usually is { } usually && usually != EventType.Shift ? usually : guesser.Rules.Fallback
                : guess.Type;
            var hidden = hiddenSeries.Contains(occurrence.Uid) || hiddenTitles.Contains(guesser.TitleStem(occurrence.Summary));
            return new TypedOccurrence(occurrence, type, guess.Guess, guess.Confidence, guess.Source, hidden);
        }).ToList();
    }
}
