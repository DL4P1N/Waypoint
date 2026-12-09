using System.Text.Json;
using System.Text.Json.Serialization;

namespace Waypoint.Core.Calendar;

/// <summary>What kind of thing a calendar event is. Stored by name.</summary>
public enum EventType
{
    Class,
    Exam,
    Deadline,
    Shift,
    Appointment,
    Event,
}

/// <summary>
/// The guesser's rules, read from shared/calendar/runtime/rules.json. The Android app reads the same file, and
/// shared/calendar/README.md explains every part.
/// </summary>
public sealed class GuessRules
{
    public required int Version { get; init; }

    public string? About { get; init; }

    /// <summary>Every type, in the order that breaks ties.</summary>
    public required IReadOnlyList<EventType> Types { get; init; }

    public required int Threshold { get; init; }

    public required int ConfidencePerPoint { get; init; }

    public required UserRuleConfidence UserRules { get; init; }

    /// <summary>The type an unsure event takes when its calendar has no Usually type.</summary>
    public required EventType Fallback { get; init; }

    public required string GroupSuffix { get; init; }

    public required IReadOnlyList<WordList> Phrases { get; init; }

    public required IReadOnlyList<WordList> Words { get; init; }

    public required CourseCodeRule CourseCode { get; init; }

    public required ShapeRules Shape { get; init; }

    public required CalendarRules Calendar { get; init; }

    public required TypePoints Base { get; init; }

    internal static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web)
    {
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        RespectRequiredConstructorParameters = true,
        RespectNullableAnnotations = true,
        Converters = { new JsonStringEnumConverter(allowIntegerValues: false) },
    };

    /// <summary>Reads rules.json, failing loudly on a missing or unknown field.</summary>
    public static GuessRules FromJson(string json) =>
        JsonSerializer.Deserialize<GuessRules>(json, JsonOptions)
        ?? throw new FormatException("The guesser rules file is empty.");

    /// <summary>The rules packed into Waypoint.Core.</summary>
    public static GuessRules Packed { get; } = FromJson(SharedCalendarFiles.Read("rules.json"));
}

public sealed record UserRuleConfidence(int Series, int Title);

/// <summary>Words or phrases that all give one type the same weight.</summary>
public sealed record WordList(EventType Type, int Weight, IReadOnlyList<string> Match, IReadOnlyList<string>? UnlessTitleHas = null);

public sealed record CourseCodeRule(string Pattern, IReadOnlyList<EventType> DatedTypes, int DatedPoints, int ClassPoints);

public sealed record TypePoints(EventType Type, int Points);

public sealed record ShapeRules(
    DeadlineLikeRule DeadlineLike,
    WeeklyMeetingRule WeeklyMeeting,
    LongBlockRule LongBlock,
    AllDayRule AllDay,
    AddressRule Address,
    VideoLinkRule VideoLink);

/// <summary>S1: a timed event with no length, or one that starts or ends at <see cref="LateTime"/>.</summary>
public sealed record DeadlineLikeRule(EventType Type, int Points, string LateTime);

/// <summary>S2: repeats weekly and lasts between the two lengths, inclusive.</summary>
public sealed record WeeklyMeetingRule(EventType Type, int MinMinutes, int MaxMinutes, int Points, int PointsWithCourseCode);

/// <summary>S3: a timed event lasting between the two lengths, inclusive.</summary>
public sealed record LongBlockRule(EventType Type, int MinMinutes, int MaxMinutes, int Points);

/// <summary>S4: an all-day event when no dated type has points yet.</summary>
public sealed record AllDayRule(EventType Type, int Points, int MultiDayPoints);

/// <summary>S5: a one-off event whose location looks like a street address.</summary>
public sealed record AddressRule(EventType Type, int Points, string Pattern);

/// <summary>S6: a video call link in the location or the start of the description.</summary>
public sealed record VideoLinkRule(EventType Type, int Points, int DescriptionChars, IReadOnlyList<string> Hosts);

public sealed record CalendarRules(int UsuallyPoints, WorkCalendarRule WorkCalendar, HolidayCalendarRule HolidayCalendar);

/// <summary>C2: a timed event on a calendar whose name or host says it's for work.</summary>
public sealed record WorkCalendarRule(EventType Type, int Points, IReadOnlyList<string> NameWords, IReadOnlyList<string> HostContains);

/// <summary>C3: any event on a calendar whose name says it holds holidays.</summary>
public sealed record HolidayCalendarRule(EventType Type, int Points, IReadOnlyList<string> NameWords);

/// <summary>Reads the files from shared/calendar/runtime, which are packed into Waypoint.Core.</summary>
public static class SharedCalendarFiles
{
    public static string Read(string fileName)
    {
        using var stream = typeof(SharedCalendarFiles).Assembly.GetManifestResourceStream("Waypoint.Calendar." + fileName)
            ?? throw new FileNotFoundException($"{fileName} isn't packed into Waypoint.Core.", fileName);
        using var reader = new StreamReader(stream);
        return reader.ReadToEnd();
    }
}
