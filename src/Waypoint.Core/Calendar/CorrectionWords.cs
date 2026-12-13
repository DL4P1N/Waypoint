namespace Waypoint.Core.Calendar;

/// <summary>
/// The words of "What is this?", Check these, Hidden and each calendar's own settings (docs/general-calendar-plan.md
/// 2.4, 3.4 and 5), the same on the PC and the phone.
/// </summary>
public static class CorrectionWords
{
    public const string WhatIsThis = "What is this?";
    public const string HideSeries = "Hide this series";
    public const string NotTheSame = "Not the same";
    public const string Hide = "Hide";
    public const string ShowAgain = "Show again";
    public const string CheckThese = "Check these";
    public const string CheckTheseNote = "Waypoint wasn't sure what these are. Pick one and it sticks for the whole series.";
    public const string Hidden = "Hidden";

    public const string Usually = "Usually";
    public const string Mixed = "Mixed";
    public const string Travel = "Minutes to get there";
    public const string Reminders = "Reminders from this calendar";
    public const string Leave = "Time to leave";
    public const string OptionsNote = "Time to leave comes before its classes, exams and appointments, earlier by the minutes to get there. Work shifts get none, since you work from home.";
    public const string TravelProblem = "Minutes to get there has to be between 0 and 240.";

    /// <summary>The six types in the order the menus list them.</summary>
    public static readonly IReadOnlyList<EventType> Types = [EventType.Class, EventType.Exam, EventType.Deadline, EventType.Shift, EventType.Appointment, EventType.Event];

    public static string Name(EventType type) => type == EventType.Shift ? "Work shift" : type.ToString();

    public static string WithArticle(EventType type) => type switch
    {
        EventType.Exam => "an exam",
        EventType.Appointment => "an appointment",
        EventType.Event => "an event",
        _ => "a " + Name(type).ToLowerInvariant(),
    };

    public static string Plural(EventType type) => type == EventType.Class ? "classes" : Name(type).ToLowerInvariant() + "s";

    /// <summary>"Every 'CS 220 Lecture' is a class now."</summary>
    public static string Corrected(string title, EventType type) => $"Every '{title}' is {WithArticle(type)} now.";

    public static string Hid(string title) => $"Hid every '{title}'.";

    public static string AlsoFor(int count) => $"Also for {count} like it";

    /// <summary>After Also for N like it.</summary>
    public static string LikeIt(int count, EventType? type) => type is { } picked
        ? $"{count} more like it {(count == 1 ? "is" : "are")} {(count == 1 ? WithArticle(picked) : Plural(picked))} now."
        : $"Hid {count} more like it.";

    public static string Split(string title) => $"{title} and the calendar event show on their own now.";

    public static string CheckTheseTitle(int count) => $"{CheckThese} · {count}";

    /// <summary>"Book club · Family · maybe Event".</summary>
    public static string CheckLine(string title, string calendar, EventType guess) => $"{title} · {calendar} · maybe {Name(guess)}";

    public static string HiddenLine(string title, string calendar) => $"{title} · {calendar}";

    public static string ShowsAgain(string title) => $"{title} shows again.";

    public static string OptionsSaved(string name) => $"Saved. {name} uses these straight away.";
}
