using Waypoint.Core.Data;

namespace Waypoint.Core.Email;

/// <summary>
/// Email can be set up in settings.json or on the Settings page. What's saved on the page sits on top of the file,
/// the same way Discord's IDs do, so settings.json keeps working and is never rewritten. The app ID isn't a secret.
/// </summary>
/// <remarks>
/// Older copies also kept the address payment app emails were forwarded from (outlook_own_address, and ownAddress in
/// settings.json). Money isn't read from email any more, so it's left where it is and never read.
/// </remarks>
public static class OutlookSetup
{
    public const string ClientIdKey = "outlook_client_id";

    /// <summary>Null when there's no app ID, since nothing can sign in without one.</summary>
    public static OutlookSettings? Combine(OutlookSettings? file, WaypointDatabase database) =>
        (Saved(database, ClientIdKey) ?? Clean(file?.ClientId)) is { } clientId ? new OutlookSettings(clientId) : null;

    /// <summary>
    /// Saves the page's app ID, or says why not. It's the Application (client) ID Azure shows. A blank one falls back
    /// to settings.json.
    /// </summary>
    public static string? Save(WaypointDatabase database, string? clientId)
    {
        if (Clean(clientId) is { } id && !Guid.TryParse(id, out _))
        {
            return "The app ID looks like 12345678-abcd-1234-abcd-1234567890ab. Copy the Application (client) ID from the app's page in Azure.";
        }

        database.SetPreference(ClientIdKey, Clean(clientId) ?? "");
        return null;
    }

    private static string? Saved(WaypointDatabase database, string key) => Clean(database.GetPreference(key));

    private static string? Clean(string? text) => string.IsNullOrWhiteSpace(text) ? null : text.Trim();
}
