using System.Text.Json;
using System.Text.Json.Serialization;
using Waypoint.Core.Discord;
using Waypoint.Core.Email;
using Waypoint.Core.Schedule;

namespace Waypoint.Core;

/// <summary>Personal settings, stored beside the database so they stay out of the code.</summary>
public sealed record WaypointSettings(
    string? CalendarFeedUrl = null,
    ClassSchedule? Schedule = null,
    BedtimeSettings? Bedtime = null,
    TimeOnly? BriefingTime = null,
    TimeOnly? WeeklyResetTime = null,
    DiscordSettings? Discord = null,
    OutlookSettings? Outlook = null,
    int? WorkCommuteMinutes = null)
{
    /// <summary>
    /// The file is there but couldn't be read, so these are only the defaults. Nothing taken from them is stored, and
    /// one-time moves out of the file wait until it can be read again.
    /// </summary>
    [JsonIgnore]
    public bool CouldNotBeRead { get; init; }

    private static readonly JsonSerializerOptions Options = new()
    {
        PropertyNameCaseInsensitive = true,
        ReadCommentHandling = JsonCommentHandling.Skip,
        AllowTrailingCommas = true,
        Converters = { new JsonStringEnumConverter() },
    };

    public static WaypointSettings Load(string path) => Load(path, out _);

    /// <summary>
    /// The file's settings, or the defaults when it can't be read, with <paramref name="problem"/> saying plainly
    /// where it went wrong. The file itself is never changed, so nothing typed in it is lost.
    /// </summary>
    public static WaypointSettings Load(string path, out string? problem)
    {
        problem = null;
        try
        {
            return File.Exists(path) ? Parse(File.ReadAllText(path)) : new WaypointSettings();
        }
        catch (JsonException exception)
        {
            var where = exception.LineNumber is { } line
                ? $" near line {line + 1}, position {(exception.BytePositionInLine ?? 0) + 1}"
                : "";
            problem = $"settings.json couldn't be read{where}, so Waypoint started without it. The file wasn't changed: fix it at {path} and restart Waypoint.";
        }
        catch (BadEntryException exception)
        {
            problem = $"settings.json couldn't be used: {exception.Message}, so Waypoint started without it. The file wasn't changed: fix it at {path} and restart Waypoint.";
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            problem = $"settings.json couldn't be opened ({exception.Message}), so Waypoint started without it. The file wasn't changed: check {path} and restart Waypoint.";
        }

        return new WaypointSettings { CouldNotBeRead = true };
    }

    public static WaypointSettings Parse(string json) =>
        Checked(JsonSerializer.Deserialize<WaypointSettings>(json, Options) ?? new WaypointSettings());

    /// <summary>
    /// What reading lets through but nothing after it can use: a null or left-out value inside the schedule or bedtime.
    /// One with a plain meaning is filled in, and a class that can't be told what it is makes the file unusable.
    /// </summary>
    private static WaypointSettings Checked(WaypointSettings settings)
    {
        if (settings.Schedule is { } schedule)
        {
            for (var i = 0; i < schedule.Meetings.Length; i++)
            {
                var meeting = schedule.Meetings[i];
                var wrong = meeting is null ? "is empty"
                    : meeting.Course is null ? "has no \"course\""
                    : meeting.Days is null ? "has no \"days\""
                    : null;
                if (wrong is not null)
                {
                    throw new BadEntryException($"entry {i + 1} under \"meetings\" in \"schedule\" {wrong}");
                }
            }

            // A room left out is a class with no room.
            settings = settings with { Schedule = schedule with { Meetings = schedule.Meetings.Select(meeting => meeting.Room is null ? meeting with { Room = "" } : meeting).ToArray() } };
        }

        if (settings.Bedtime is { RoutineSteps: { } steps } bedtime)
        {
            settings = settings with { Bedtime = bedtime with { RoutineSteps = steps.Where(step => step is not null).ToArray() } };
        }

        return settings;
    }

    private sealed class BadEntryException(string message) : Exception(message);
}
