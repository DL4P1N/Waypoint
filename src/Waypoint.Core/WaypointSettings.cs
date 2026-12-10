using System.Text.Json;
using System.Text.Json.Serialization;
using Waypoint.Core.Discord;
using Waypoint.Core.Email;
using Waypoint.Core.Schedule;

namespace Waypoint.Core;

/// <summary>Personal settings, stored beside the database so they stay out of the code.</summary>
/// <param name="Server">
/// The "server" part left from when the PC could run in server mode. It's read only to notice that server mode was
/// chosen (see <see cref="RetiredServerMode"/>), and is otherwise ignored.
/// </param>
public sealed record WaypointSettings(
    string? CalendarFeedUrl = null,
    ClassSchedule? Schedule = null,
    BedtimeSettings? Bedtime = null,
    TimeOnly? BriefingTime = null,
    TimeOnly? WeeklyResetTime = null,
    DiscordSettings? Discord = null,
    OutlookSettings? Outlook = null,
    int? WorkCommuteMinutes = null,
    JsonElement? Server = null)
{
    private static readonly JsonSerializerOptions Options = new()
    {
        PropertyNameCaseInsensitive = true,
        Converters = { new JsonStringEnumConverter() },
    };

    public static WaypointSettings Load(string path) =>
        File.Exists(path) ? Parse(File.ReadAllText(path)) : new WaypointSettings();

    public static WaypointSettings Parse(string json) =>
        JsonSerializer.Deserialize<WaypointSettings>(json, Options) ?? new WaypointSettings();
}
