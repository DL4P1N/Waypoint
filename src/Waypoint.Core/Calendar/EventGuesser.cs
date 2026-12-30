using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Calendar;

/// <summary>Where an event's type came from. Stored as guess, user or title.</summary>
public enum TypeSource
{
    Guess,
    User,
    Title,
}

public enum TypeRuleScope
{
    /// <summary>Every occurrence of one series: same calendar, same UID.</summary>
    Series,

    /// <summary>Every series in the calendar with the same title stem.</summary>
    Title,
}

/// <summary>A correction the user made. Rules with no type only hide a series or set a reminder.</summary>
public sealed record TypeRule(TypeRuleScope Scope, string Key, EventType? Type, bool Hidden = false);

/// <summary>The calendar an event came from.</summary>
public sealed record GuessCalendar(string Name, string? Host = null, EventType? Usually = null);

/// <summary>
/// One event to sort. <paramref name="Start"/> and <paramref name="End"/> carry the wall clock in the user's zone and
/// the right offset, so 11:59 PM is read as the user sees it and lengths are real elapsed time. For an all-day event
/// only the dates count, and <paramref name="End"/> is the day after the last day, as in iCalendar.
/// </summary>
public sealed record GuessEvent(
    string Uid,
    string Title,
    DateTimeOffset Start,
    DateTimeOffset? End,
    bool AllDay,
    string? Rrule = null,
    string? Location = null,
    string? Description = null,
    bool SeenWeekly = false);

/// <summary>
/// <paramref name="Type"/> is what the app uses, <paramref name="Guess"/> the top type, and <paramref name="Unsure"/>
/// means it belongs under Check these. <paramref name="Points"/> is empty when a user rule decided.
/// </summary>
public sealed record EventGuess(
    EventType Type,
    EventType Guess,
    int Confidence,
    TypeSource Source,
    bool Unsure,
    IReadOnlyDictionary<EventType, int> Points);

/// <summary>
/// Sorts a calendar event into one of six types with fixed word and shape rules, no AI. The Android app has the same
/// logic in Kotlin, and both must give the same answer for every case in shared/calendar/tests/guess-vectors.json.
/// </summary>
public sealed partial class EventGuesser
{
    private const int MaxConfidence = 100;

    private readonly Regex _groupSuffix;
    private readonly Regex _courseCode;
    private readonly Regex _address;
    private readonly IReadOnlyList<(EventType Type, int Weight, string[] Words)> _phrases;
    private readonly TimeOnly _lateTime;

    public EventGuesser(GuessRules rules)
    {
        Rules = rules;
        _groupSuffix = new Regex(rules.GroupSuffix, RegexOptions.CultureInvariant);
        _courseCode = new Regex(rules.CourseCode.Pattern, RegexOptions.CultureInvariant);
        _address = new Regex(rules.Shape.Address.Pattern, RegexOptions.CultureInvariant);
        _phrases = [.. rules.Phrases.SelectMany(list => list.Match.Select(phrase => (list.Type, list.Weight, Tokens(phrase).ToArray())))];
        _lateTime = TimeOnly.ParseExact(rules.Shape.DeadlineLike.LateTime, "HH:mm", CultureInfo.InvariantCulture);
    }

    /// <summary>The guesser with the rules packed into Waypoint.Core.</summary>
    public static EventGuesser Packed { get; } = new(GuessRules.Packed);

    public GuessRules Rules { get; }

    public EventGuess Guess(GuessEvent calendarEvent, GuessCalendar calendar, IEnumerable<TypeRule>? userRules = null)
    {
        // Step 0: the user's own corrections win outright.
        var all = userRules?.ToList() ?? [];
        var typed = all.Where(rule => rule.Type is not null).ToList();
        var key = SeriesRules.KeyFor(calendarEvent.Uid, uid => all.Exists(rule => rule.Scope == TypeRuleScope.Series && rule.Key == uid));
        if (typed.FirstOrDefault(rule => rule.Scope == TypeRuleScope.Series && rule.Key == key) is { Type: { } seriesType })
        {
            return Decided(seriesType, Rules.UserRules.Series, TypeSource.User);
        }

        var stem = TitleStem(calendarEvent.Title);
        if (typed.FirstOrDefault(rule => rule.Scope == TypeRuleScope.Title && rule.Key == stem) is { Type: { } titleType })
        {
            return Decided(titleType, Rules.UserRules.Title, TypeSource.Title);
        }

        var (title, group) = SplitGroup(calendarEvent.Title);
        var points = Rules.Types.ToDictionary(type => type, _ => 0);
        var tokens = Tokens(title);

        // Step 1: phrases. Each type takes its best phrase, and the words they cover sit out step 2.
        var covered = new bool[tokens.Count];
        var best = new Dictionary<EventType, int>();
        foreach (var (type, weight, words) in _phrases)
        {
            for (var at = 0; at + words.Length <= tokens.Count; at++)
            {
                if (tokens.Skip(at).Take(words.Length).SequenceEqual(words))
                {
                    Array.Fill(covered, true, at, words.Length);
                    best[type] = Math.Max(best.GetValueOrDefault(type), weight);
                }
            }
        }

        Add(points, best);

        // Step 2: single words, from what the phrases left.
        best.Clear();
        var left = tokens.Where((_, index) => !covered[index]).ToHashSet();
        foreach (var list in Rules.Words)
        {
            if (list.Match.Any(left.Contains) && !(list.UnlessTitleHas?.Any(tokens.Contains) ?? false))
            {
                best[list.Type] = Math.Max(best.GetValueOrDefault(list.Type), list.Weight);
            }
        }

        Add(points, best);

        // Step 3: a course code adds to whichever dated type is ahead, or else hints at a class.
        var hasCourseCode = group is not null || _courseCode.IsMatch(title);
        if (hasCourseCode)
        {
            var dated = Rules.CourseCode.DatedTypes;
            if (dated.Any(type => points[type] > 0))
            {
                // The first listed wins a tie, so Exam beats Deadline.
                var ahead = dated.Aggregate((leader, type) => points[type] > points[leader] ? type : leader);
                points[ahead] += Rules.CourseCode.DatedPoints;
            }
            else
            {
                points[EventType.Class] += Rules.CourseCode.ClassPoints;
            }
        }

        // Step 4: the shape of the event.
        var shape = Rules.Shape;
        var timed = !calendarEvent.AllDay;
        var seconds = calendarEvent.End is { } end && end > calendarEvent.Start
            ? (long)(end - calendarEvent.Start).TotalSeconds
            : 0;
        var repeats = !string.IsNullOrWhiteSpace(calendarEvent.Rrule) || calendarEvent.SeenWeekly;

        if (timed && (seconds == 0 || IsLate(calendarEvent.Start) || (calendarEvent.End is { } finish && IsLate(finish))))
        {
            points[shape.DeadlineLike.Type] += shape.DeadlineLike.Points;
        }

        if (timed && RepeatsWeekly(calendarEvent) && Within(seconds, shape.WeeklyMeeting.MinMinutes, shape.WeeklyMeeting.MaxMinutes))
        {
            points[shape.WeeklyMeeting.Type] += hasCourseCode ? shape.WeeklyMeeting.PointsWithCourseCode : shape.WeeklyMeeting.Points;
        }

        if (timed && Within(seconds, shape.LongBlock.MinMinutes, shape.LongBlock.MaxMinutes))
        {
            points[shape.LongBlock.Type] += shape.LongBlock.Points;
        }

        if (!timed && Rules.CourseCode.DatedTypes.All(type => points[type] == 0))
        {
            points[shape.AllDay.Type] += Days(calendarEvent) >= 2 ? shape.AllDay.MultiDayPoints : shape.AllDay.Points;
        }

        if (!repeats && calendarEvent.Location is { } place && _address.IsMatch(place.Trim()))
        {
            points[shape.Address.Type] += shape.Address.Points;
        }

        var description = calendarEvent.Description ?? "";
        var linkText = ((calendarEvent.Location ?? "") + " " + description[..Math.Min(description.Length, shape.VideoLink.DescriptionChars)])
            .ToLowerInvariant();
        if (shape.VideoLink.Hosts.Any(host => linkText.Contains(host, StringComparison.Ordinal)))
        {
            points[shape.VideoLink.Type] += shape.VideoLink.Points;
        }

        // Step 5: the calendar it came from.
        var rules = Rules.Calendar;
        var nameWords = Tokens(calendar.Name);
        var host = (calendar.Host ?? "").ToLowerInvariant();
        if (calendar.Usually is { } usually)
        {
            points[usually] += rules.UsuallyPoints;
        }

        if (timed && (rules.WorkCalendar.NameWords.Any(nameWords.Contains)
            || rules.WorkCalendar.HostContains.Any(part => host.Contains(part, StringComparison.Ordinal))))
        {
            points[rules.WorkCalendar.Type] += rules.WorkCalendar.Points;
        }

        if (rules.HolidayCalendar.NameWords.Any(nameWords.Contains))
        {
            points[rules.HolidayCalendar.Type] += rules.HolidayCalendar.Points;
        }

        // Step 6: anything could be a plain event.
        points[Rules.Base.Type] += Rules.Base.Points;

        var ranked = Rules.Types.OrderByDescending(type => points[type]).ToList();
        var margin = points[ranked[0]] - points[ranked[1]];
        var confidence = Math.Min(MaxConfidence, Rules.ConfidencePerPoint * margin);
        var unsure = confidence < Rules.Threshold;
        var used = unsure ? calendar.Usually ?? Rules.Fallback : ranked[0];
        return new EventGuess(used, ranked[0], confidence, TypeSource.Guess, unsure, points);
    }

    /// <summary>
    /// The key of a title rule: lowercased, course suffix removed, digit runs as #, spaces collapsed. "Quiz 4 [CHEM 110]"
    /// and "Quiz 5" are both "quiz #".
    /// </summary>
    public string TitleStem(string title)
    {
        var lower = SplitGroup(title).Title.ToLowerInvariant();
        var digits = DigitRun().Replace(lower, "#");
        return Spaces().Replace(digits, " ").Trim(' ');
    }

    /// <summary>Splits "Paper 2 [ENGL 101]" into "Paper 2" and "ENGL 101". The group is null without a suffix.</summary>
    public (string Title, string? Group) SplitGroup(string title)
    {
        var match = _groupSuffix.Match(title);
        if (!match.Success)
        {
            return (title, null);
        }

        var group = match.Groups["group"].Value.Trim();
        return (match.Groups["title"].Value, group.Length > 0 ? group : null);
    }

    /// <summary>Lowercase, every character that isn't a letter or digit turned into a space, then split on spaces.</summary>
    public static List<string> Tokens(string text)
    {
        var builder = new StringBuilder(text.Length);
        foreach (var character in text.ToLowerInvariant())
        {
            builder.Append(char.IsLetterOrDigit(character) ? character : ' ');
        }

        return [.. builder.ToString().Split(' ', StringSplitOptions.RemoveEmptyEntries)];
    }

    private EventGuess Decided(EventType type, int confidence, TypeSource source) =>
        new(type, type, confidence, source, Unsure: false, new Dictionary<EventType, int>());

    private bool IsLate(DateTimeOffset time) => time.Hour == _lateTime.Hour && time.Minute == _lateTime.Minute;

    private static bool Within(long seconds, int minMinutes, int maxMinutes) =>
        seconds >= minMinutes * 60L && seconds <= maxMinutes * 60L;

    private static bool RepeatsWeekly(GuessEvent calendarEvent) =>
        calendarEvent.SeenWeekly
        || (calendarEvent.Rrule ?? "").Split(';').Any(part => part.Trim().Equals("FREQ=WEEKLY", StringComparison.OrdinalIgnoreCase));

    private static int Days(GuessEvent calendarEvent) =>
        calendarEvent.End is { } end && DateOnly.FromDateTime(end.DateTime).DayNumber - DateOnly.FromDateTime(calendarEvent.Start.DateTime).DayNumber is var days and > 1
            ? days
            : 1;

    private static void Add(Dictionary<EventType, int> points, Dictionary<EventType, int> best)
    {
        foreach (var (type, weight) in best)
        {
            points[type] += weight;
        }
    }

    [GeneratedRegex("[0-9]+")]
    private static partial Regex DigitRun();

    [GeneratedRegex("[ \t\r\n]+")]
    private static partial Regex Spaces();
}
