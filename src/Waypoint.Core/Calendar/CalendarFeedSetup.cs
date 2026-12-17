using Waypoint.Core.Data;

namespace Waypoint.Core.Calendar;

/// <summary>
/// The single calendar feed link older copies kept in preferences, read once by the move to calendars
/// (docs/design/general-calendar-plan.md 4.3) and left in place for an older build, and the tidying every pasted link gets.
/// </summary>
public static class CalendarFeedSetup
{
    public const string Preference = "calendar_feed_url";

    /// <summary>The link an older copy saved on the Settings page, or null when there isn't one.</summary>
    public static string? Saved(WaypointDatabase database) =>
        database.GetPreference(Preference) is { Length: > 0 } link ? link : null;

    /// <summary>
    /// Tidies a pasted link, or returns null when it isn't one. Calendar apps often hand out webcal:// links, which
    /// are the same calendar over https. Only https is read: the link is a secret, and plain http would show it, and the
    /// calendar, to anyone on the network.
    /// </summary>
    public static string? Clean(string? text)
    {
        var link = text?.Trim() ?? "";
        foreach (var scheme in (string[])["webcal://", "webcals://"])
        {
            if (link.StartsWith(scheme, StringComparison.OrdinalIgnoreCase))
            {
                link = "https://" + link[scheme.Length..];
            }
        }

        return Uri.TryCreate(link, UriKind.Absolute, out var uri)
            && uri.Scheme == Uri.UriSchemeHttps
            && uri.Host.Length > 0
            ? uri.AbsoluteUri
            : null;
    }
}
