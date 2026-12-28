using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Sync;

/// <summary>
/// Single values between the wire and the PC's database, typed by sync/schema.json: flags as true and false (0 and 1
/// in the database), dates, times and moments as fixed text, JSON columns as the parsed value, and the History
/// reminders the PC keeps as [{"At":..., "Message":...}].
/// </summary>
public static partial class SyncValues
{
    public const string MomentFormat = "yyyy-MM-ddTHH:mm:ss";
    public const string InstantFormat = "yyyy-MM-ddTHH:mm:ss.fff'Z'";

    /// <summary>Whether a wire value fits its type. Null is fine unless the field is required.</summary>
    public static bool Valid(string type, JsonNode? wire, bool required = false)
    {
        if (wire is null)
        {
            return !required;
        }

        return type switch
        {
            "text" or "offset_moment" => IsString(wire, out _),
            "int" => wire is JsonValue value && value.GetValueKind() == JsonValueKind.Number && value.TryGetValue<long>(out _) && !value.ToJsonString().Contains('.', StringComparison.Ordinal),
            "bool" => wire.GetValueKind() is JsonValueKind.True or JsonValueKind.False,
            "date" => IsString(wire, out var date) && DatePattern().IsMatch(date) && DateOnly.TryParseExact(date, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out _),
            "time" => IsString(wire, out var time) && TimePattern().IsMatch(time) && TimeOnly.TryParseExact(time, "HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out _),
            "moment" => IsString(wire, out var moment) && MomentPattern().IsMatch(moment) && DateTime.TryParseExact(moment, MomentFormat, CultureInfo.InvariantCulture, DateTimeStyles.None, out _),
            "instant" => IsString(wire, out var instant) && InstantPattern().IsMatch(instant),
            "uid" => IsString(wire, out var uid) && ValidUid(uid),
            "json" => true,
            "reminder_list" => wire is JsonArray list && list.All(entry => entry is JsonObject o
                && Valid("moment", o["at"], true) && Valid("text", o["message"]) && (o["follow_up"] is null || Valid("bool", o["follow_up"]))),
            "history_reminders" => wire is JsonArray list && list.All(entry => entry is JsonObject o && Valid("moment", o["at"], true) && Valid("text", o["message"])),
            "waiting" => wire is JsonObject,
            _ => true,
        };
    }

    /// <summary>A uid shaped like a UUID must be lower case. Feed UIDs and pref:&lt;key&gt; are kept as they are.</summary>
    public static bool ValidUid(string uid) =>
        uid.Length > 0 && (!UuidPattern().IsMatch(uid) || uid.Equals(uid.ToLowerInvariant(), StringComparison.Ordinal));

    /// <summary>
    /// A table's name as sync/schema.json writes them: lower case letters, digits and underscores, starting with a
    /// letter. Asked of a table this version doesn't know before its record is kept.
    /// </summary>
    public static bool ValidTable(string table) => TablePattern().IsMatch(table);

    /// <summary>
    /// A record named for a log line, with nothing of the person's in it: table/uid for a random uid, or only the table
    /// for one made from something else, such as a calendar feed's own UID. A table sync/schema.json doesn't list is
    /// named unknown.
    /// </summary>
    public static string ForLog(string table, string uid) =>
        (SyncSchema.Shared.Table(table) is null ? "unknown" : table) + (UuidPattern().IsMatch(uid) ? "/" + uid : "");

    /// <summary>A database value (long, double, string or null) as its wire value.</summary>
    public static JsonNode? ToWire(string type, object? db) => db switch
    {
        null or DBNull => null,
        _ => type switch
        {
            "bool" => JsonValue.Create(Convert.ToInt64(db, CultureInfo.InvariantCulture) != 0),
            "int" => JsonValue.Create(Convert.ToInt64(db, CultureInfo.InvariantCulture)),
            "json" => db is string text ? JsonNode.Parse(text) : JsonValue.Create(Convert.ToInt64(db, CultureInfo.InvariantCulture)),
            "history_reminders" => HistoryRemindersToWire(db as string),
            _ => db is string text ? JsonValue.Create(text) : JsonValue.Create(Convert.ToString(db, CultureInfo.InvariantCulture)),
        },
    };

    /// <summary>A wire value as the database keeps it: long, string, or DBNull.</summary>
    public static object ToDb(string type, JsonNode? wire)
    {
        if (wire is null)
        {
            return DBNull.Value;
        }

        return type switch
        {
            "bool" => wire.GetValue<bool>() ? 1L : 0L,
            "int" => wire.GetValue<long>(),
            "json" => wire.ToJsonString(),
            "history_reminders" => HistoryRemindersToDb(wire as JsonArray) is { } text ? text : DBNull.Value,
            _ => wire.GetValue<string>(),
        };
    }

    /// <summary>The PC's History reminders, [{"At":..., "Message":...}], as [{at, message}]. Empty reads as null.</summary>
    public static JsonNode? HistoryRemindersToWire(string? pc)
    {
        if (string.IsNullOrWhiteSpace(pc))
        {
            return null;
        }

        var list = JsonNode.Parse(pc) as JsonArray;
        if (list is null || list.Count == 0)
        {
            return null;
        }

        var wire = new JsonArray();
        foreach (var entry in list.OfType<JsonObject>())
        {
            var at = entry["At"]?.GetValue<string>();
            var moment = at is not null && DateTime.TryParse(at, CultureInfo.InvariantCulture, DateTimeStyles.None, out var parsed)
                ? parsed.ToString(MomentFormat, CultureInfo.InvariantCulture)
                : at;
            wire.Add(new JsonObject { ["at"] = moment, ["message"] = entry["Message"]?.GetValue<string>() });
        }

        return wire;
    }

    /// <summary>[{at, message}] as the PC writes History reminders, the same way its own History does.</summary>
    public static string? HistoryRemindersToDb(JsonArray? wire)
    {
        if (wire is null || wire.Count == 0)
        {
            return null;
        }

        var reminders = wire.OfType<JsonObject>()
            .Select(entry => new Capture.PlannedReminder(
                DateTime.ParseExact(entry["at"]!.GetValue<string>(), MomentFormat, CultureInfo.InvariantCulture),
                entry["message"]?.GetValue<string>()))
            .ToList();
        return JsonSerializer.Serialize(reminders);
    }

    /// <summary>A capture's created_at (DateTimeOffset round-trip text) as a UTC instant on the wire.</summary>
    public static string InstantFromCapture(string createdAt) =>
        DateTimeOffset.Parse(createdAt, CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind).UtcDateTime
            .ToString(InstantFormat, CultureInfo.InvariantCulture);

    /// <summary>A UTC instant as a capture's created_at, in <paramref name="zone"/>, as the PC writes it.</summary>
    public static string CaptureFromInstant(string instant, TimeZoneInfo zone)
    {
        var utc = DateTime.SpecifyKind(DateTime.ParseExact(instant, InstantFormat, CultureInfo.InvariantCulture, DateTimeStyles.AdjustToUniversal | DateTimeStyles.AssumeUniversal), DateTimeKind.Utc);
        return CaptureFromUtc(utc, zone);
    }

    /// <summary>A moment in time as a capture's created_at in <paramref name="zone"/>.</summary>
    public static string CaptureFromUtc(DateTime utc, TimeZoneInfo zone)
    {
        var local = TimeZoneInfo.ConvertTimeFromUtc(utc, zone);
        return new DateTimeOffset(DateTime.SpecifyKind(local, DateTimeKind.Unspecified), zone.GetUtcOffset(utc)).ToString("O", CultureInfo.InvariantCulture);
    }

    /// <summary>The UTC instant a stamp's wall time names, as written on the wire.</summary>
    public static string InstantFromStamp(string stamp) =>
        DateTimeOffset.FromUnixTimeMilliseconds(HlcStamp.WallOf(stamp)).UtcDateTime.ToString(InstantFormat, CultureInfo.InvariantCulture);

    /// <summary>Sorts a reminder list by at, then message (null first), then follow_up (false first), so equal sets compare equal.</summary>
    public static JsonArray SortReminders(IEnumerable<JsonObject> reminders) =>
        new(reminders
            .OrderBy(r => r["at"]?.GetValue<string>(), StringComparer.Ordinal)
            .ThenBy(r => r["message"] is null ? 0 : 1)
            .ThenBy(r => r["message"]?.GetValue<string>(), StringComparer.Ordinal)
            .ThenBy(r => r["follow_up"]?.GetValue<bool>() == true ? 1 : 0)
            .Select(JsonNode? (r) => r)
            .ToArray());

    private static bool IsString(JsonNode node, out string text)
    {
        if (node is JsonValue value && value.GetValueKind() == JsonValueKind.String)
        {
            text = value.GetValue<string>();
            return true;
        }

        text = "";
        return false;
    }

    [GeneratedRegex(@"^\d{4}-\d{2}-\d{2}$")]
    private static partial Regex DatePattern();

    [GeneratedRegex(@"^\d{2}:\d{2}$")]
    private static partial Regex TimePattern();

    [GeneratedRegex(@"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}$")]
    private static partial Regex MomentPattern();

    [GeneratedRegex(@"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}Z$")]
    private static partial Regex InstantPattern();

    [GeneratedRegex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")]
    private static partial Regex UuidPattern();

    [GeneratedRegex("^[a-z][a-z0-9_]{0,63}$")]
    private static partial Regex TablePattern();
}

/// <summary>Records to and from their wire JSON: {t, u, born, gone, g: {group: {s, b, v}}}.</summary>
public static class SyncJson
{
    public static JsonObject ToJson(SyncRecord record)
    {
        var json = new JsonObject
        {
            ["t"] = record.Table,
            ["u"] = record.Uid,
            ["born"] = record.Born,
            ["gone"] = record.Gone,
        };
        if (record.Gone is null)
        {
            var groups = new JsonObject();
            foreach (var (name, group) in record.Groups)
            {
                var g = new JsonObject { ["s"] = group.Stamp };
                if (group.Base is not null)
                {
                    g["b"] = group.Base;
                }

                g["v"] = group.Value.DeepClone();
                groups[name] = g;
            }

            json["g"] = groups;
        }

        return json;
    }

    /// <summary>A record from the wire, or false when it isn't one: a missing or mistyped table, uid, stamp or group.</summary>
    public static bool TryFromJson(JsonObject json, out SyncRecord record)
    {
        try
        {
            record = FromJson(json);
            return true;
        }
        catch (Exception exception) when (exception is InvalidOperationException or FormatException or NullReferenceException or ArgumentException)
        {
            record = null!;
            return false;
        }
    }

    public static SyncRecord FromJson(JsonObject json)
    {
        var groups = new Dictionary<string, SyncGroup>(StringComparer.Ordinal);
        if (json["g"] is JsonObject g)
        {
            foreach (var (name, node) in g)
            {
                groups[name] = new SyncGroup(node!["s"]!.GetValue<string>(), node["b"]?.GetValue<string>(), node["v"]!.AsObject().DeepClone().AsObject());
            }
        }

        return new SyncRecord(json["t"]!.GetValue<string>(), json["u"]!.GetValue<string>(), json["born"]!.GetValue<string>(), json["gone"]?.GetValue<string>(), groups);
    }
}
