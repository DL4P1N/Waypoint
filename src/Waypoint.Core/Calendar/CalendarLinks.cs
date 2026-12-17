namespace Waypoint.Core.Calendar;

/// <summary>
/// Pasted calendar links, and the words Settings uses for them (docs/design/general-calendar-plan.md 2.1 and 5). The phone's
/// CalendarLinks.kt has the same names and words. A link is a secret: anyone with it can read the calendar. So it's
/// only ever shown as its host, and never goes into a log, an error, a message or sync.
/// </summary>
public static class CalendarLinks
{
    public const string Hint = "Paste a calendar link from Google, Outlook, iCloud, Canvas or anywhere else";

    public const string NoLink = "Paste a calendar link first.";

    public const string NotALink = "That doesn't look like a calendar link. Copy the whole link. It starts with https:// or webcal:// and often ends in .ics.";

    public const string AlreadyAdded = "That calendar is already here.";

    public const string NotACalendar = "That link didn't give back a calendar. Check that it's the whole link.";

    public const string TooMany = "Keep it to 20 calendars or fewer.";

    public const int MaxCalendars = 20;

    public const int MaxName = 80;

    /// <summary>The name a calendar gets when its link was removed earlier but its events stayed (plan 4.3).</summary>
    public const string EarlierName = "Earlier calendar";

    /// <summary>Removed calendars, and their events, are kept this long so Undo can bring them back, then purged.</summary>
    public static readonly TimeSpan KeptAfterRemoving = TimeSpan.FromDays(30);

    public static string Added(string name, int found) =>
        $"Added {name} with {(found == 1 ? "1 event" : $"{found} events")}. Waypoint reads it again every hour.";

    public static string Removed(string name) => $"Removed {name} and its events.";

    /// <summary>Tidies a pasted link (webcal:// to https://), or null when it isn't one.</summary>
    public static string? Clean(string? text) => CalendarFeedSetup.Clean(text);

    /// <summary>The host of a cleaned link, lowercased: "calendar.google.com". Empty when there is none.</summary>
    public static string Host(string? link) =>
        Uri.TryCreate(link, UriKind.Absolute, out var uri) ? uri.Host.ToLowerInvariant() : "";

    /// <summary>A name for a new calendar: its own X-WR-CALNAME, else one from its host (plan 2.1), else "Calendar".</summary>
    public static string DefaultName(string? calendarName, string host)
    {
        if (calendarName?.Trim() is { Length: > 0 } own)
        {
            return own.Length > MaxName ? own[..MaxName] : own;
        }

        return host.EndsWith("instructure.com", StringComparison.Ordinal) ? "Canvas"
            : host.EndsWith("google.com", StringComparison.Ordinal) ? "Google Calendar"
            : host.Contains("outlook", StringComparison.Ordinal) || host.EndsWith("office365.com", StringComparison.Ordinal) || host.EndsWith("live.com", StringComparison.Ordinal) ? "Outlook"
            : host.EndsWith("icloud.com", StringComparison.Ordinal) ? "iCloud"
            : "Calendar";
    }

    /// <summary>A Canvas link starts as Usually: Deadline (plan 2.4). Everything else starts with no Usually.</summary>
    public static EventType? UsuallyFor(string host) => host.EndsWith("instructure.com", StringComparison.Ordinal) ? EventType.Deadline : null;

    /// <summary>A name the user typed, trimmed and cut to <see cref="MaxName"/>, or null when it's blank.</summary>
    public static string? CleanName(string? name) =>
        name?.Trim() is { Length: > 0 } trimmed ? trimmed.Length > MaxName ? trimmed[..MaxName] : trimmed : null;
}
