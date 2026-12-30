using System.Text.RegularExpressions;

namespace Waypoint.Core.Calendar;

/// <summary>
/// Which series rule counts for an event: its own, else the one for the series it was split from. Changing "this and
/// following events" in Google Calendar ends a series and starts another, whose UID is the old one with the new start in
/// it: <c>abc_R20270105T150000@google.com</c>. What the user said about the series goes on for the new part, until they
/// say something about that part itself. The phones' SeriesRules.kt does the same.
/// </summary>
public static partial class SeriesRules
{
    /// <summary>The UID a split-off part of a series came from, or null when it isn't one.</summary>
    public static string? BaseOf(string uid) =>
        uid.Contains("_R", StringComparison.Ordinal) && SplitMark().Replace(uid, "") is var whole && whole.Length < uid.Length ? whole : null;

    /// <summary>The key of the rule for an event with this UID, given which keys have a rule in use.</summary>
    public static string KeyFor(string uid, Func<string, bool> hasRule) =>
        hasRule(uid) || BaseOf(uid) is not { } whole ? uid : whole;

    [GeneratedRegex("(?<=.)_R[0-9]{8}(?:T[0-9]{6}Z?)?(?=@)")]
    private static partial Regex SplitMark();
}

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
        var ruled = rules.Where(rule => rule.Scope == TypeRuleScope.Series).Select(rule => rule.Key).ToHashSet(StringComparer.Ordinal);
        var hiddenSeries = rules.Where(rule => rule.Hidden && rule.Scope == TypeRuleScope.Series).Select(rule => rule.Key).ToHashSet(StringComparer.Ordinal);
        var hiddenTitles = rules.Where(rule => rule.Hidden && rule.Scope == TypeRuleScope.Title).Select(rule => rule.Key).ToHashSet(StringComparer.Ordinal);
        return read.Select(occurrence =>
        {
            stop.ThrowIfCancellationRequested();
            var guess = guesser.Guess(occurrence.ToGuessEvent(zone, weekly.Contains(occurrence.Uid)), calendar, rules);
            var type = guess.Type == EventType.Shift && guess.Source == TypeSource.Guess && calendar.Usually != EventType.Shift
                ? calendar.Usually is { } usually && usually != EventType.Shift ? usually : guesser.Rules.Fallback
                : guess.Type;
            var hidden = hiddenSeries.Contains(SeriesRules.KeyFor(occurrence.Uid, ruled.Contains)) || hiddenTitles.Contains(guesser.TitleStem(occurrence.Summary));
            return new TypedOccurrence(occurrence, type, guess.Guess, guess.Confidence, guess.Source, hidden);
        }).ToList();
    }
}
