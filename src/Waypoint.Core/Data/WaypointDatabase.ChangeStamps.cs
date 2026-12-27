using System.Globalization;
using Microsoft.Data.Sqlite;

namespace Waypoint.Core.Data;

/// <summary>
/// Counts the database moves on itself. One moves whenever anything the notes folder sync or the Discord notes forum
/// shows changes, so a round that finds it where it was can tell nothing changed without reading every note. The
/// other moves whenever a calendar or one of its events changes, so the schedule can keep the events it read.
/// </summary>
public sealed partial class WaypointDatabase
{
    private const string NotesStampName = "notes";
    private const string CalendarStampName = "calendar";
    private const string BedtimeSwitchStampName = "bedtime_switch";

    /// <summary>
    /// What changes a note's file or its forum post: the note, its capture's text, its folders, its sources, its
    /// file records, its forum post, and the notes folder's own settings. Each change, from anywhere, moves the count.
    /// </summary>
    private static readonly (string Table, string? Columns, string? When)[] NotesStampTriggers =
    [
        ("items", null, "{0}.kind = 'Note'"),
        ("captures", "text", null),
        ("note_folders", null, null),
        ("note_sources", null, null),
        ("note_files", null, null),
        ("pc_note_files", null, null),
        ("discord_posts", null, $"{{0}}.kind = '{ThreadNote}'"),
        ("preferences", null, $"{{0}}.key IN ('{NoteFilesRootKey}', '{NotesRestoredKey}', '{NotesRestoreHandledKey}') OR {{0}}.key LIKE '{NotesRestoreHandledKey}:%' OR {{0}}.key LIKE '{NoteFilesRootKey}:%'"),
    ];

    /// <summary>
    /// What changes the calendars' events as <see cref="GetCalendarSlots"/> gives them: any change to an event or to a
    /// calendar, from anywhere. Every column counts, so a new one read there can't be forgotten here.
    /// </summary>
    private static readonly (string Table, string? Columns, string? When)[] CalendarStampTriggers =
    [
        ("calendar_events", null, null),
        ("calendars", null, null),
    ];

    /// <summary>
    /// The one thing <see cref="GetCalendarSlots"/> reads outside the calendar tables: whether the typed item an event
    /// was matched with is still there and not cancelled. Only a cancel, a put back, a delete or a restore of an item
    /// some event is matched with moves the count, so every other change to To do leaves the kept events alone.
    /// </summary>
    private const string MatchedItem = "EXISTS (SELECT 1 FROM calendar_events e WHERE e.matched_item_id = {0}.id)";

    /// <summary>Any write to the Bedtime reminders switch, from Settings here or a sync from a phone.</summary>
    private static readonly (string Table, string? Columns, string? When)[] BedtimeSwitchStampTriggers =
    [
        ("preferences", null, $"{{0}}.key = '{Schedule.BedtimeSwitch.PreferenceKey}'"),
    ];

    /// <summary>Told apart from the counts of any other copy of the data this one held, such as before a restore.</summary>
    private string _stampEpoch = Guid.NewGuid().ToString("N");

    /// <summary>
    /// Every stamp trigger is named with a hash of all their SQL, so a change to any of them gives new names. On open,
    /// stamp triggers with any other name are dropped and the current ones made, so an older database always ends up
    /// with exactly these. Once they're in place, an open changes nothing.
    /// </summary>
    private void CreateChangeStamps()
    {
        var bodies = new List<(string Name, string Sql)>();
        foreach (var (stamp, table, columns, when) in NotesStampTriggers.Select(trigger => (NotesStampName, trigger.Table, trigger.Columns, trigger.When))
            .Concat(CalendarStampTriggers.Select(trigger => (CalendarStampName, trigger.Table, trigger.Columns, trigger.When)))
            .Concat(BedtimeSwitchStampTriggers.Select(trigger => (BedtimeSwitchStampName, trigger.Table, trigger.Columns, trigger.When))))
        {
            foreach (var (verb, row) in new[] { ("INSERT", "NEW"), ("UPDATE", "NEW"), ("DELETE", "OLD") })
            {
                if (columns is not null && verb != "UPDATE")
                {
                    continue;
                }

                var condition = when is null ? "" : verb == "UPDATE"
                    ? $" WHEN ({string.Format(CultureInfo.InvariantCulture, when, "OLD")}) OR ({string.Format(CultureInfo.InvariantCulture, when, "NEW")})"
                    : $" WHEN {string.Format(CultureInfo.InvariantCulture, when, row)}";
                var of = columns is null ? "" : $" OF {columns}";
                bodies.Add(($"{stamp}_{table}_{verb.ToLowerInvariant()}", $"""
                    AFTER {verb}{of} ON {table}{condition}
                    BEGIN UPDATE change_stamps SET stamp = stamp + 1 WHERE name = '{stamp}'; END
                    """));
            }
        }

        foreach (var (verb, row) in new[] { ("INSERT", "NEW"), ("UPDATE OF canceled", "NEW"), ("DELETE", "OLD") })
        {
            bodies.Add(($"{CalendarStampName}_items_{verb.Split(' ')[0].ToLowerInvariant()}", $"""
                AFTER {verb} ON items WHEN {string.Format(CultureInfo.InvariantCulture, MatchedItem, row)}
                BEGIN UPDATE change_stamps SET stamp = stamp + 1 WHERE name = '{CalendarStampName}'; END
                """));
        }

        using var lease = Connect(out var connection);
        using (var create = connection.CreateCommand())
        {
            create.CommandText = $"""
                CREATE TABLE IF NOT EXISTS change_stamps (
                    name TEXT PRIMARY KEY,
                    stamp INTEGER NOT NULL
                );
                INSERT OR IGNORE INTO change_stamps (name, stamp) VALUES ('{NotesStampName}', 0);
                INSERT OR IGNORE INTO change_stamps (name, stamp) VALUES ('{CalendarStampName}', 0);
                INSERT OR IGNORE INTO change_stamps (name, stamp) VALUES ('{BedtimeSwitchStampName}', 0);
                """;
            create.ExecuteNonQuery();
        }

        if (TriggerSwap(connection, StampTriggerPrefix, bodies) is not { } swap)
        {
            return;
        }

        // Swapped in one write, so the count never goes unmoved by a change made between the old going and the new coming.
        using var transaction = Begin(connection);
        RunSql(connection, swap);
        transaction.Commit();
    }

    private static void RunSql(SqliteConnection connection, string sql)
    {
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// The SQL that makes the triggers named with <paramref name="prefix"/> exactly <paramref name="bodies"/>, for the
    /// caller to run in one write, or null when they're all in place already.
    /// Each is named with a hash of all their SQL, so a change to any of them gives new names: triggers with the prefix
    /// and any other name are dropped and missing ones made. Shared
    /// by the stamp triggers (stamp_) and the sync triggers (sync_), which must never use each other's prefix.
    /// </summary>
    private static string? TriggerSwap(SqliteConnection connection, string prefix, IReadOnlyList<(string Name, string Sql)> bodies)
    {
        var version = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(
            System.Text.Encoding.UTF8.GetBytes(string.Join("\n", bodies.Select(body => $"{body.Name}\n{body.Sql}")))))[..8].ToLowerInvariant();
        var triggers = bodies.Select(body => (Name: $"{prefix}{version}_{body.Name}", body.Sql)).ToList();

        var wanted = triggers.Select(trigger => trigger.Name).ToHashSet(StringComparer.Ordinal);
        var stale = new List<string>();
        using (var find = connection.CreateCommand())
        {
            find.CommandText = $"SELECT name FROM sqlite_master WHERE type = 'trigger' AND substr(name, 1, {prefix.Length}) = '{prefix}'";
            using var reader = find.ExecuteReader();
            while (reader.Read())
            {
                stale.Add(reader.GetString(0));
            }
        }

        var have = stale.ToHashSet(StringComparer.Ordinal);
        stale.RemoveAll(wanted.Contains);
        var missing = triggers.Where(trigger => !have.Contains(trigger.Name)).ToList();
        if (stale.Count == 0 && missing.Count == 0)
        {
            return null;
        }

        return string.Concat(stale.Select(name => $"DROP TRIGGER IF EXISTS \"{name}\";\n"))
            + string.Concat(missing.Select(trigger => $"CREATE TRIGGER IF NOT EXISTS {trigger.Name} {trigger.Sql};\n"));
    }

    /// <summary>The start of every stamp trigger's name, followed by the version and what it watches.</summary>
    private const string StampTriggerPrefix = "stamp_";

    /// <summary>
    /// Changes whenever a note, its folder, its sources, its file record, its forum post, or the notes folder's
    /// settings change, and is otherwise the same from one call to the next. Null when it can't be read, so nothing
    /// relying on it skips a round.
    /// </summary>
    public string? NotesChangeStamp() => ChangeStamp(NotesStampName);

    /// <summary>
    /// Changes whenever a calendar or any of its events changes, from anywhere: a calendar read, a correction, Done,
    /// a calendar's settings, a sync, a restore. Otherwise the same from one call to the next, so the schedule can keep
    /// what <see cref="GetCalendarSlots"/> gave it. Null when it can't be read, and inside a single write, where what's
    /// read may yet be undone, so nothing is kept on its word then.
    /// </summary>
    public string? CalendarChangeStamp() => _write is null ? ChangeStamp(CalendarStampName) : null;

    private string? ChangeStamp(string name) =>
        StampCount(name) is { } stamp ? $"{_root._stampEpoch}:{stamp.ToString(CultureInfo.InvariantCulture)}" : null;

    /// <summary>How many times the Bedtime reminders switch has been written, by anyone, or null when that can't be read.</summary>
    private long? BedtimeSwitchWrites() => StampCount(BedtimeSwitchStampName);

    /// <summary>A count as the database has it, which a restore puts back with the data it counts.</summary>
    private long? StampCount(string name)
    {
        try
        {
            using var lease = Connect(out var connection);
            using var command = connection.CreateCommand();
            command.CommandText = $"SELECT stamp FROM change_stamps WHERE name = '{name}'";
            return command.ExecuteScalar() as long?;
        }
        catch (SqliteException)
        {
            return null;
        }
    }

    /// <summary>After a restore the data is another copy's, so no count read before it can match one read after.</summary>
    private void ForgetChangeStamps() => _root._stampEpoch = Guid.NewGuid().ToString("N");
}
