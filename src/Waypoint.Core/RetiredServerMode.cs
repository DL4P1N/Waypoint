using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;

namespace Waypoint.Core;

/// <summary>
/// Server mode, where this PC showed and typed into a Waypoint server's data instead of its own, has been retired.
/// A PC whose settings.json still says server mode starts on its own database like any other, says so once, and
/// otherwise ignores the old "server" part of settings.json. Nothing in the data folder is deleted.
/// </summary>
public static class RetiredServerMode
{
    public const string Notice =
        "Server mode has been retired; Waypoint now keeps your data on this PC. Pair your phone from Settings to sync.";

    public const string NoticeTitle = "Server mode retired";

    /// <summary>The mode the PC last ran in, kept in its own database. "server" when it last ran in server mode.</summary>
    public const string LastModeKey = "pc_last_mode";

    /// <summary>Set once the notice has been shown, so it's said only once.</summary>
    public const string NoticeShownKey = "server_mode_retired_notice";

    private const string ServerValue = "server";

    // Discord's IDs count milliseconds from the start of 2015.
    private const long DiscordEpochMilliseconds = 1420070400000;

    /// <summary>Whether the old "server" part of settings.json chose server mode, as "Server" or its number, 1.</summary>
    public static bool WasOn(JsonElement? server)
    {
        if (server is not { ValueKind: JsonValueKind.Object } part)
        {
            return false;
        }

        foreach (var property in part.EnumerateObject())
        {
            if (!property.Name.Equals("mode", StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            return property.Value.ValueKind switch
            {
                JsonValueKind.String => string.Equals(property.Value.GetString()?.Trim(), ServerValue, StringComparison.OrdinalIgnoreCase),
                JsonValueKind.Number => property.Value.TryGetInt32(out var number) && number == 1,
                _ => false,
            };
        }

        return false;
    }

    /// <summary>
    /// Run once at each start, before Discord connects. A PC that last ran in server mode has its Discord reading place
    /// moved to now, so captures and replies the server already handled aren't taken again from where this PC left
    /// off. Returns true the first time a PC that was set to server mode starts, when the notice is due.
    /// </summary>
    public static bool Started(WaypointDatabase database, bool settingsSayServer, DateTimeOffset now)
    {
        var ranAsServer = database.GetPreference(LastModeKey) == ServerValue;
        if (ranAsServer)
        {
            var place = Snowflake(now).ToString(CultureInfo.InvariantCulture);
            database.SetPreference(DiscordBridge.LastMessageKey, place);
            database.SetPreference(DiscordBridge.LastAlertKey, place);
            database.SetPreference(LastModeKey, "local");
        }

        if (!(settingsSayServer || ranAsServer) || database.GetPreference(NoticeShownKey) == "1")
        {
            return false;
        }

        database.SetPreference(NoticeShownKey, "1");
        return true;
    }

    /// <summary>The smallest Discord ID made at <paramref name="at"/>. Anything sent after it has a larger one.</summary>
    public static ulong Snowflake(DateTimeOffset at) =>
        (ulong)Math.Max(0, at.ToUnixTimeMilliseconds() - DiscordEpochMilliseconds) << 22;
}
