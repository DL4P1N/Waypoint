using System.Globalization;
using Waypoint.Core.Calendar;

namespace Waypoint.Core.Schedule;

/// <summary>
/// The regular schedule's form and wording: anything that happens every week, typed by hand. It replaces the Classes
/// form (docs/design/general-calendar-plan.md 1.3 and 5), with the same words, limits and checks as the phone's ScheduleForm.kt.
/// An entry is a <see cref="ClassMeeting"/> with its type, flags and dates.
/// </summary>
public static class RegularSchedule
{
    public const int MaxEntries = ClassSetup.MaxClasses;
    public const int MaxName = ClassSetup.MaxNameLength;
    public const int MaxTravel = ClassSetup.MaxTravelMinutes;

    public const string Title = "Regular schedule";
    public const string Empty = "Nothing here yet. Add anything that happens every week, like a class, practice or a shift.";
    public const string AddTitle = "Add to your schedule";
    public const string NameHint = "Name, like CS 101 or Soccer practice";
    public const string PlaceHint = "Place (optional)";
    public const string TravelHint = "Minutes to get there";
    public const string Days = "Days";
    public const string Type = "Type";
    public const string Starts = "Starts";
    public const string Ends = "Ends";
    public const string Term = "First and last day (optional)";
    public const string FirstDay = "First day";
    public const string LastDay = "Last day";
    public const string Leave = "Time to leave";
    public const string PlanNight = "Plan my night around it";
    public const string Note = "Save keeps what's typed above. Time to leave comes before each one that has it turned on, earlier by the minutes to get there. Changes are used straight away.";
    public const string WorkNote = "Work shifts get no Time to leave, since you work from home.";

    /// <summary>The types an entry can be. Exams and deadlines come from a calendar or To do.</summary>
    public static readonly IReadOnlyList<EventType> Types = [EventType.Class, EventType.Shift, EventType.Appointment, EventType.Event];

    public static string ChangeTitle(string name) => $"Change {name}";

    public static string TypeName(EventType type) => type == EventType.Shift ? "Work shift" : type.ToString();

    /// <summary>"Plan my night around it" starts on for a class, a shift and an appointment (plan 2.7).</summary>
    public static bool PlansNightByDefault(EventType type) => type is EventType.Class or EventType.Shift or EventType.Appointment;

    /// <summary>Whether the form offers Time to leave: never for a work shift.</summary>
    public static bool OffersLeave(EventType type) => type != EventType.Shift;

    /// <summary>Blank means 0. Null when it isn't a whole number.</summary>
    public static int? Travel(string? text)
    {
        var trimmed = (text ?? "").Trim();
        return trimmed.Length == 0 ? 0 : int.TryParse(trimmed, NumberStyles.Integer, CultureInfo.InvariantCulture, out var minutes) ? minutes : null;
    }

    /// <summary>What's wrong with an entry, in the phone's words, or null when it can be saved. <paramref name="others"/> is how many other entries there are.</summary>
    public static string? Problem(string? name, IReadOnlyCollection<DayOfWeek> days, TimeOnly? start, TimeOnly? end, string? travel, DateOnly? startsOn, DateOnly? endsOn, int others)
    {
        var trimmed = (name ?? "").Trim();
        var minutes = Travel(travel);
        return true switch
        {
            _ when others + 1 > MaxEntries => $"Keep it to {MaxEntries} or fewer.",
            _ when trimmed.Length == 0 => "Give it a name, like CS 101 or Soccer practice.",
            _ when trimmed.Length > MaxName => $"Keep the name under {MaxName} characters.",
            _ when days.Count == 0 => $"Pick the days {trimmed} happens.",
            _ when start is null || end is null => $"Pick when {trimmed} starts and ends.",
            _ when end <= start => $"{trimmed} has to end after it starts.",
            _ when minutes is null => "Minutes to get there should be a whole number, like 15.",
            _ when minutes is < 0 or > MaxTravel => $"Minutes to get there has to be between 0 and {MaxTravel}.",
            _ when startsOn is { } first && endsOn is { } last && last < first => "The last day has to come after the first day.",
            _ => null,
        };
    }

    /// <summary>After a save: how many entries Waypoint now uses.</summary>
    public static string Saved(int count) => count switch
    {
        0 => "Saved. Your regular schedule is empty now.",
        1 => "Saved. Waypoint uses it straight away.",
        _ => $"Saved. Waypoint uses these {count} straight away.",
    };

    public static string Deleted(string name) => $"Deleted {name}";

    /// <summary>"CS 101  Mon, Wed  9:00 AM to 10:15 AM  ABC 100".</summary>
    public static string Label(ClassMeeting entry) => string.Join("  ", new[]
    {
        entry.Course,
        string.Join(", ", entry.Days.OrderBy(day => ((int)day + 6) % 7).Select(day => CultureInfo.InvariantCulture.DateTimeFormat.GetAbbreviatedDayName(day))),
        $"{Time(entry.Start)} to {Time(entry.End)}",
        string.IsNullOrWhiteSpace(entry.Room) ? null : entry.Room,
    }.Where(part => part is not null));

    /// <summary>The second line: its type, its first and last day, and how early to leave.</summary>
    public static string Detail(ClassMeeting entry) => string.Join("  ·  ", new[]
    {
        TypeName(entry.Type),
        entry.StartsOn is { } first ? $"from {Day(first)}" : null,
        entry.EndsOn is { } last ? $"until {Day(last)}" : null,
        entry.GetsLeaveAlerts && entry.TravelMinutes > 0 ? $"leave {entry.TravelMinutes} minutes early" : null,
    }.Where(part => part is not null));

    /// <summary>
    /// The schedule the app runs on: every entry, with settings.json's days with no class added to the Class ones, and
    /// the warning time kept from the file.
    /// </summary>
    public static ClassSchedule ToSchedule(IReadOnlyList<ClassMeeting> entries, ClassSchedule? file)
    {
        var noClass = file?.NoClassDates ?? [];
        var meetings = entries
            .Select(entry => entry.Type == EventType.Class && noClass.Length > 0
                ? entry with { SkipDates = [.. (entry.SkipDates ?? []).Concat(noClass).Distinct().Order()] }
                : entry)
            .ToArray();
        return new ClassSchedule(DateOnly.MinValue, DateOnly.MaxValue, meetings, [], file?.FirstWarningMinutes ?? 15);
    }

    private static string Time(TimeOnly time) => time.ToString("h:mm tt", CultureInfo.InvariantCulture);

    private static string Day(DateOnly date) => date.ToString("MMM d", CultureInfo.InvariantCulture);
}
