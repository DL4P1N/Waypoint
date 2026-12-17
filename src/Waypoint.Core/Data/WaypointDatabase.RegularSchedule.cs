using System.Globalization;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Data;

/// <summary>
/// The regular schedule (docs/design/general-calendar-plan.md 4.2): anything that happens every week, one row per entry, with
/// the phone's column names so it syncs as one table. Deleting sets removed_at, so Undo brings it back. The classes the
/// Settings page and settings.json used to hold move in once (<see cref="ImportClasses"/>, plan 4.3 steps 5 and 6).
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>Set to 1 in the same write as the class import, so it runs once.</summary>
    public const string ScheduleMigrationKey = "regular_schedule_migration";

    /// <summary>The ending of the copy made just before the class import, kept apart from the daily ones.</summary>
    private const string BeforeScheduleSuffix = "-before-schedule";

    /// <summary>For tests only: called with the database's path and each step's name as the class import runs.</summary>
    internal static Action<string, string>? ScheduleMigrationStep;

    private const string RegularScheduleTableSql = """
        CREATE TABLE IF NOT EXISTS regular_schedule (
            id INTEGER PRIMARY KEY,
            name TEXT NOT NULL,
            type TEXT NOT NULL,
            place TEXT,
            days TEXT NOT NULL,
            start_time TEXT NOT NULL,
            end_time TEXT NOT NULL,
            travel_minutes INTEGER NOT NULL DEFAULT 0,
            leave_alerts INTEGER NOT NULL DEFAULT 1,
            plan_night INTEGER NOT NULL DEFAULT 1,
            starts_on TEXT,
            ends_on TEXT,
            skip_dates TEXT,
            position INTEGER NOT NULL DEFAULT 0,
            added_at TEXT NOT NULL,
            removed_at TEXT,
            uid TEXT
        );
        CREATE UNIQUE INDEX IF NOT EXISTS regular_schedule_uid ON regular_schedule (uid);
        """;

    private const string RegularColumns = "id, name, type, place, days, start_time, end_time, travel_minutes, leave_alerts, plan_night, starts_on, ends_on, skip_dates";

    /// <summary>The entries in use, in their order. A row another device wrote that can't be read is left out.</summary>
    public IReadOnlyList<ClassMeeting> GetRegularSchedule()
    {
        using var lease = Connect(out var connection);
        return ReadRegular(connection);
    }

    private static List<ClassMeeting> ReadRegular(SqliteConnection connection)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT {RegularColumns} FROM regular_schedule WHERE removed_at IS NULL ORDER BY position, id";
        var entries = new List<ClassMeeting>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (ReadRegularRow(reader) is { } entry)
            {
                entries.Add(entry);
            }
        }

        return entries;
    }

    private static ClassMeeting? ReadRegularRow(SqliteDataReader reader)
    {
        string? Text(int index) => reader.IsDBNull(index) ? null : reader.GetString(index);
        DateOnly? Date(int index) => DateOnly.TryParseExact(Text(index), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date) ? date : null;
        if (!Enum.TryParse<EventType>(reader.GetString(2), out var type)
            || !TimeOnly.TryParseExact(reader.GetString(5), "HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var start)
            || !TimeOnly.TryParseExact(reader.GetString(6), "HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var end))
        {
            return null;
        }

        var days = new List<DayOfWeek>();
        foreach (var part in reader.GetString(4).Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
        {
            if (!Enum.TryParse<DayOfWeek>(part, ignoreCase: true, out var day))
            {
                return null;
            }

            days.Add(day);
        }

        var skip = (Text(12) ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Select(text => DateOnly.TryParseExact(text, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date) ? date : (DateOnly?)null)
            .OfType<DateOnly>()
            .ToArray();
        return new ClassMeeting(
            reader.GetString(1),
            Text(3) ?? "",
            [.. days.Distinct().OrderBy(MondayFirst)],
            start,
            end,
            reader.GetInt32(7),
            type,
            reader.GetInt64(8) != 0,
            reader.GetInt64(9) != 0,
            Date(10),
            Date(11),
            skip.Length == 0 ? null : skip,
            reader.GetInt64(0));
    }

    /// <summary>Adds an entry at the end of the list and returns its id.</summary>
    public long AddRegularEntry(ClassMeeting entry, DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var id = InsertRegular(connection, entry, (int)ScalarLong(connection, "SELECT COALESCE(MAX(position), -1) + 1 FROM regular_schedule"), Moment(now));
        transaction.Commit();
        return id;
    }

    /// <summary>Changes entry <see cref="ClassMeeting.Id"/>. Its skipped days stay as they are when the entry has none given.</summary>
    public bool UpdateRegularEntry(ClassMeeting entry)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            UPDATE regular_schedule SET name = $name, type = $type, place = $place, days = $days, start_time = $start, end_time = $end,
                travel_minutes = $travel, leave_alerts = $leave, plan_night = $night, starts_on = $startsOn, ends_on = $endsOn
                {(entry.SkipDates is null ? "" : ", skip_dates = $skip")}
            WHERE id = $id AND removed_at IS NULL
            """;
        AddRegularParameters(command, entry);
        command.Parameters.AddWithValue("$id", entry.Id);
        return command.ExecuteNonQuery() > 0;
    }

    public bool RemoveRegularEntry(long id, DateTime now)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE regular_schedule SET removed_at = $at WHERE id = $id AND removed_at IS NULL";
        command.Parameters.AddWithValue("$at", Moment(now));
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteNonQuery() > 0;
    }

    public bool RestoreRegularEntry(long id)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE regular_schedule SET removed_at = NULL WHERE id = $id AND removed_at IS NOT NULL";
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteNonQuery() > 0;
    }

    /// <summary>
    /// Moves the classes into the regular schedule, once (plan 4.3 steps 5 and 6): the classes in use, from settings.json
    /// with the Settings page's laid over them exactly as before (<see cref="ClassSetup.Combine"/>), each become a Class
    /// entry with the term's days as its first and last day and the days with no class as skipped days; and class filters
    /// become group filters. A copy of the database is made first. Everything happens in one write with the preference
    /// set last, so a failure leaves everything as it was and the next start tries again. A class the phone already sent
    /// (held until now) isn't added twice. The class_schedule preference stays, unread, for an older build.
    /// Returns how many entries were added.
    /// </summary>
    public int ImportClasses(ClassSchedule? file, DateTime now)
    {
        if (GetPreference(ScheduleMigrationKey) is not null)
        {
            return 0;
        }

        void Step(string name) => ScheduleMigrationStep?.Invoke(DatabasePath, name);
        var combined = ClassSetup.Combine(file, this);
        using var lease = Connect(out var connection);
        var hasClassFilters = ScalarLong(connection, "SELECT COUNT(*) FROM todo_filters WHERE source = 'Class'") > 0;
        if (combined.Meetings.Length > 0 || hasClassFilters)
        {
            try
            {
                SaveCopy(now, BeforeScheduleSuffix);
                Step("copied");
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException or SqliteException)
            {
                // Nothing is dropped by the import, so it goes ahead without the copy.
            }
        }

        using var transaction = Begin(connection);
        if (ReadPreference(connection, ScheduleMigrationKey) is not null)
        {
            return 0;
        }

        var startsOn = combined.TermStart == DateOnly.MinValue ? (DateOnly?)null : combined.TermStart;
        var endsOn = combined.TermEnd == DateOnly.MaxValue || combined.TermEnd == DateOnly.MinValue ? (DateOnly?)null : combined.TermEnd;
        var skip = combined.NoClassDates.Length == 0 ? null : combined.NoClassDates.Distinct().Order().ToArray();
        var already = HeldOrStoredEntries(connection);
        var position = (int)ScalarLong(connection, "SELECT COALESCE(MAX(position), -1) + 1 FROM regular_schedule");
        var added = 0;
        Step("classes");
        foreach (var meeting in combined.Meetings)
        {
            var entry = meeting with
            {
                Course = meeting.Course.Trim(),
                Room = meeting.Room?.Trim() ?? "",
                Type = EventType.Class,
                LeaveAlerts = true,
                PlanNight = true,
                StartsOn = startsOn,
                EndsOn = endsOn,
                SkipDates = skip,
            };
            if (entry.Course.Length == 0 || entry.Days.Length == 0 || entry.End <= entry.Start || already.Contains(SameEntryKey(entry.Course, entry.Days, entry.Start)))
            {
                continue;
            }

            already.Add(SameEntryKey(entry.Course, entry.Days, entry.Start));
            InsertRegular(connection, entry, position++, Moment(now));
            added++;
        }

        Step("filters");
        RunSql(connection, "UPDATE todo_filters SET source = 'Group' WHERE source = 'Class'");
        Step("done");
        WritePreference(connection, ScheduleMigrationKey, "1");
        transaction.Commit();
        return added;
    }

    /// <summary>Entries already here, and regular entries another device sent that this PC kept whole until now.</summary>
    private static HashSet<string> HeldOrStoredEntries(SqliteConnection connection)
    {
        var keys = ReadRegular(connection).Select(entry => SameEntryKey(entry.Course, entry.Days, entry.Start)).ToHashSet(StringComparer.Ordinal);
        if (ScalarLong(connection, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'sync_held'") == 0)
        {
            return keys;
        }

        using var command = connection.CreateCommand();
        command.CommandText = "SELECT record FROM sync_held WHERE table_name = 'regular_schedule'";
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            try
            {
                var record = JsonNode.Parse(reader.GetString(0));
                string? Value(string group, string field) => record?["g"]?[group]?["v"]?[field]?.GetValue<string>();
                if (record?["gone"] is not null || Value("removed", "removed_at") is not null)
                {
                    continue;
                }

                var days = (Value("days", "days") ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
                    .Select(part => Enum.TryParse<DayOfWeek>(part, true, out var day) ? day : (DayOfWeek?)null).OfType<DayOfWeek>().ToArray();
                if (Value("name", "name") is { } name && TimeOnly.TryParseExact(Value("times", "start_time"), "HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var start))
                {
                    keys.Add(SameEntryKey(name, days, start));
                }
            }
            catch (Exception exception) when (exception is System.Text.Json.JsonException or InvalidOperationException or FormatException)
            {
                // A held record this version can't read isn't a class to compare with.
            }
        }

        return keys;
    }

    private static string SameEntryKey(string name, IEnumerable<DayOfWeek> days, TimeOnly start) =>
        $"{name.Trim().ToUpperInvariant()}|{string.Join(',', days.Distinct().OrderBy(MondayFirst))}|{start:HH\\:mm}";

    private static long InsertRegular(SqliteConnection connection, ClassMeeting entry, int position, string addedAt)
    {
        using var insert = connection.CreateCommand();
        insert.CommandText = """
            INSERT INTO regular_schedule (name, type, place, days, start_time, end_time, travel_minutes, leave_alerts, plan_night, starts_on, ends_on, skip_dates, position, added_at)
            VALUES ($name, $type, $place, $days, $start, $end, $travel, $leave, $night, $startsOn, $endsOn, $skip, $position, $added) RETURNING id
            """;
        AddRegularParameters(insert, entry);
        if (!insert.Parameters.Contains("$skip"))
        {
            insert.Parameters.AddWithValue("$skip", DBNull.Value);
        }

        insert.Parameters.AddWithValue("$position", position);
        insert.Parameters.AddWithValue("$added", addedAt);
        return (long)insert.ExecuteScalar()!;
    }

    private static void AddRegularParameters(SqliteCommand command, ClassMeeting entry)
    {
        command.Parameters.AddWithValue("$name", entry.Course.Trim());
        command.Parameters.AddWithValue("$type", entry.Type.ToString());
        command.Parameters.AddWithValue("$place", string.IsNullOrWhiteSpace(entry.Room) ? DBNull.Value : entry.Room.Trim());
        command.Parameters.AddWithValue("$days", DaysText(entry.Days));
        command.Parameters.AddWithValue("$start", entry.Start.ToString("HH:mm", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$end", entry.End.ToString("HH:mm", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$travel", Math.Clamp(entry.TravelMinutes, 0, ClassSetup.MaxTravelMinutes));
        command.Parameters.AddWithValue("$leave", entry.GetsLeaveAlerts ? 1 : 0);
        command.Parameters.AddWithValue("$night", entry.PlanNight ? 1 : 0);
        command.Parameters.AddWithValue("$startsOn", entry.StartsOn?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) ?? (object)DBNull.Value);
        command.Parameters.AddWithValue("$endsOn", entry.EndsOn?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) ?? (object)DBNull.Value);
        if (entry.SkipDates is not null)
        {
            command.Parameters.AddWithValue("$skip", entry.SkipDates.Length == 0
                ? DBNull.Value
                : string.Join(',', entry.SkipDates.Distinct().Order().Select(date => date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture))));
        }
    }

    /// <summary>"Monday,Wednesday": DayOfWeek names, Monday first, as the phone keeps them.</summary>
    internal static string DaysText(IEnumerable<DayOfWeek> days) => string.Join(',', days.Distinct().OrderBy(MondayFirst));

    private static int MondayFirst(DayOfWeek day) => ((int)day + 6) % 7;
}
