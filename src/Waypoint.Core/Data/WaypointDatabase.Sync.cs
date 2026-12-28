using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Data;

/// <summary>
/// Sync's bookkeeping in the user database (docs/design/sync-design.md 1.5 to 1.7): a uid on every synced row, the four
/// sync_* tables, and generated sync_ triggers that log each local change with a hybrid logical clock stamp. None of
/// it exists until sync is turned on, so a PC that never pairs runs exactly as before.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>The start of every sync trigger's name. Never stamp_, which <see cref="CreateChangeStamps"/> owns.</summary>
    private const string SyncTriggerPrefix = "sync_";

    /// <summary>Set to 1, every database turns sync on as it opens. For running the whole test suite with sync on.</summary>
    public const string SyncAlwaysOnSwitch = "WAYPOINT_SYNC_ALWAYS_ON";

    /// <summary>A random version 4 UUID in SQL, the same as the phone's Sync.NEW_UID_SQL.</summary>
    internal const string UidSql =
        "lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || substr(lower(hex(randomblob(2))), 2) || '-' || "
        + "substr('89ab', 1 + (abs(random()) % 4), 1) || substr(lower(hex(randomblob(2))), 2) || '-' || lower(hex(randomblob(6)))";

    private const string NowMsSql = "(CAST(strftime('%s','now') AS INTEGER) * 1000 + CAST(substr(strftime('%f','now'), 4) AS INTEGER))";
    private const string StampSql = "(SELECT printf('%013d-%04x-%s', wall, counter, device) FROM sync_clock)";
    private const string SeqSql = "(SELECT seq FROM sync_clock)";

    /// <summary>A local change (2.8): wall = max(wall, now), the counter to 0 if now was larger, else up one, past ffff the wall on 1 ms.</summary>
    private const string TickSql = $"""
        UPDATE sync_clock SET
          counter = CASE WHEN {NowMsSql} > wall THEN 0 WHEN counter >= 65535 THEN 0 ELSE counter + 1 END,
          wall = CASE WHEN {NowMsSql} > wall THEN {NowMsSql} WHEN counter >= 65535 THEN wall + 1 ELSE wall END,
          seq = seq + 1
        """;

    private static SyncSchema Sync => SyncSchema.Shared;

    /// <summary>The synced tables this PC has, in merge order.</summary>
    internal static IEnumerable<SyncTableSpec> PcSyncTables => Sync.Tables.Where(table => table.Pc is not null);

    /// <summary>Whether sync has been turned on for this database. Once on, it stays on.</summary>
    public bool SyncIsOn
    {
        get
        {
            using var lease = Connect(out var connection);
            return SyncIsOnIn(connection);
        }
    }

    private static bool SyncIsOnIn(SqliteConnection connection)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'sync_clock'";
        return (long)command.ExecuteScalar()! > 0;
    }

    /// <summary>
    /// Turns sync on (1.7), in one write: a uid for every synced row, the sync_* tables, one birth stamp for every
    /// row with increasing change numbers, and the triggers. <paramref name="device"/> is this device's 32 hex id.
    /// Nothing happens if it's already on.
    /// </summary>
    public void TurnSyncOn(string device, DateTimeOffset now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        if (!SyncIsOnIn(connection))
        {
            TurnSyncOn(connection, device, now.ToUnixTimeMilliseconds());
        }

        transaction.Commit();
    }

    private static void TurnSyncOn(SqliteConnection connection, string device, long nowMs)
    {
        GiveUids(connection);
        RunSql(connection, """
            CREATE TABLE IF NOT EXISTS sync_clock (
              id INTEGER PRIMARY KEY CHECK (id = 1),
              device TEXT NOT NULL,
              wall INTEGER NOT NULL,
              counter INTEGER NOT NULL,
              seq INTEGER NOT NULL,
              applying INTEGER NOT NULL DEFAULT 0,
              epoch TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS sync_rows (
              table_name TEXT NOT NULL,
              uid TEXT NOT NULL,
              born TEXT NOT NULL,
              hlc TEXT NOT NULL,
              gone TEXT,
              seq INTEGER NOT NULL,
              via TEXT,
              PRIMARY KEY (table_name, uid)
            );
            CREATE INDEX IF NOT EXISTS sync_rows_seq ON sync_rows (seq);
            CREATE TABLE IF NOT EXISTS sync_fields (
              table_name TEXT NOT NULL,
              uid TEXT NOT NULL,
              grp TEXT NOT NULL,
              stamp TEXT NOT NULL,
              base TEXT,
              held TEXT,
              PRIMARY KEY (table_name, uid, grp)
            );
            CREATE TABLE IF NOT EXISTS sync_held (
              table_name TEXT NOT NULL,
              uid TEXT NOT NULL,
              record TEXT NOT NULL,
              waiting_for TEXT,
              PRIMARY KEY (table_name, uid)
            );
            """);

        var (clock, _) = new HlcClock(0, 0).Tick(nowMs, device[..8]);
        using (var insert = connection.CreateCommand())
        {
            insert.CommandText = "INSERT INTO sync_clock (id, device, wall, counter, seq, applying, epoch) VALUES (1, $device, $wall, $counter, 0, 0, $epoch)";
            insert.Parameters.AddWithValue("$device", device[..8]);
            insert.Parameters.AddWithValue("$wall", clock.Wall);
            insert.Parameters.AddWithValue("$counter", clock.Counter);
            insert.Parameters.AddWithValue("$epoch", NewEpoch());
            insert.ExecuteNonQuery();
        }

        LogMissingBirths(connection);
        RunSql(connection, TouchViewSql + (TriggerSwap(connection, SyncTriggerPrefix, SyncTriggerBodies()) ?? ""));
    }

    /// <summary>A new feed epoch: 16 random bytes, base64url without padding.</summary>
    internal static string NewEpoch() =>
        Convert.ToBase64String(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).TrimEnd('=').Replace('+', '-').Replace('/', '_');

    /// <summary>A uid column on each synced table that has none, filled for every row, with a unique index.</summary>
    private static void GiveUids(SqliteConnection connection)
    {
        foreach (var table in PcSyncTables.Where(table => table.PcUidColumn is not null))
        {
            AddUidColumn(connection, table);
            RunSql(connection, $"""
                UPDATE {table.Pc} SET {table.PcUidColumn} = {UidSql} WHERE {table.PcUidColumn} IS NULL;
                CREATE UNIQUE INDEX IF NOT EXISTS {table.Pc}_{table.PcUidColumn} ON {table.Pc} ({table.PcUidColumn});
                """);
        }
    }

    private static void AddUidColumn(SqliteConnection connection, SyncTableSpec table)
    {
        using var check = connection.CreateCommand();
        check.CommandText = $"SELECT COUNT(*) FROM pragma_table_info('{table.Pc}') WHERE name = '{table.PcUidColumn}'";
        if ((long)check.ExecuteScalar()! == 0)
        {
            RunSql(connection, $"ALTER TABLE {table.Pc} ADD COLUMN {table.PcUidColumn} TEXT");
        }
    }

    /// <summary>A birth in sync_rows for every synced row that has none, all with one stamp and increasing change numbers.</summary>
    private static void LogMissingBirths(SqliteConnection connection)
    {
        RunSql(connection, TickSql);
        foreach (var table in PcSyncTables)
        {
            var uid = UidOf(table, "t");
            RunSql(connection, $"""
                INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via)
                SELECT '{table.Name}', {uid}, {StampSql}, {StampSql}, NULL, {SeqSql} + ROW_NUMBER() OVER (ORDER BY t.rowid), NULL
                FROM {table.Pc} t
                WHERE {Guard(table, "t")} AND NOT EXISTS (SELECT 1 FROM sync_rows r WHERE r.table_name = '{table.Name}' AND r.uid = {uid});
                UPDATE sync_clock SET seq = seq + changes();
                """);
        }
    }

    /// <summary>
    /// On open, with sync on: the triggers are made again if their SQL changed, and anything a newer version added
    /// (a uid column, rows without a birth) is caught up in the same write. So is what an older version kept because
    /// it had no place for it (<see cref="TakeInHeld"/>).
    /// </summary>
    private void KeepSyncCurrent()
    {
        if (Environment.GetEnvironmentVariable(SyncAlwaysOnSwitch) == "1" && !SyncIsOn)
        {
            TurnSyncOn(NewSyncDevice(), DateTimeOffset.UtcNow);
        }

        using var lease = Connect(out var connection);
        if (!SyncIsOnIn(connection) || TriggerSwap(connection, SyncTriggerPrefix, SyncTriggerBodies()) is null)
        {
            return;
        }

        using var transaction = Begin(connection);
        GiveUids(connection);
        LogMissingBirths(connection);
        RunSql(connection, TouchViewSql + (TriggerSwap(connection, SyncTriggerPrefix, SyncTriggerBodies()) ?? ""));
        TakeInHeld(connection);
        transaction.Commit();
    }

    /// <summary>A new random 32 hex device id.</summary>
    private static string NewSyncDevice() =>
        Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();

    /// <summary>The uid of a row: its uid column, or pref:&lt;key&gt; for preferences.</summary>
    private static string UidOf(SyncTableSpec table, string row) =>
        table.PcUidColumn is { } column ? $"{row}.{column}" : $"'pref:' || {row}.{table.PcUidFrom}";

    /// <summary>Which rows sync: those with a uid, and for preferences only the listed keys.</summary>
    private static string Guard(SyncTableSpec table, string row) =>
        table.PcUidColumn is { } column
            ? $"{row}.{column} IS NOT NULL"
            : $"{row}.{table.PcUidFrom} IN ({string.Join(", ", table.OnlyKeys.Select(key => $"'{key}'"))})";

    /// <summary>The PC columns of a group kept in the table's own row.</summary>
    private static List<string> RowColumns(SyncGroupSpec group) =>
        group.Fields.Where(field => field.Pc.Kind is SyncPlaceKind.Column or SyncPlaceKind.TextRef).Select(field => field.Pc.Column!).ToList();

    private static string Changed(IEnumerable<string> columns) =>
        string.Join(" OR ", columns.Select(column => $"OLD.{column} IS NOT NEW.{column}"));

    /// <summary>
    /// Stamps one group of each row <paramref name="rows"/> gives (a query with a uid column) at the clock as it is,
    /// keeping its held values, with the base rule of 1.6: the old base if the group's last stamp was this device's,
    /// otherwise the last stamp. <paramref name="table"/> and <paramref name="group"/> are SQL expressions.
    /// No OR IGNORE or OR REPLACE here: an outer INSERT ... ON CONFLICT DO UPDATE overrides those inside a trigger and
    /// makes a clash fail, so rows that are there are updated and only missing ones inserted.
    /// </summary>
    private static string StampGroupSql(string table, string group, string rows) => $"""
        INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via)
          SELECT {table}, u.uid, {StampSql}, {StampSql}, NULL, {SeqSql}, NULL FROM {rows} u
          WHERE u.uid IS NOT NULL AND NOT EXISTS (SELECT 1 FROM sync_rows r WHERE r.table_name = {table} AND r.uid = u.uid);
        UPDATE sync_fields SET stamp = {StampSql},
            base = CASE WHEN substr(stamp, 20) = (SELECT device FROM sync_clock) THEN base ELSE stamp END
          WHERE table_name = {table} AND grp = {group} AND uid IN (SELECT u.uid FROM {rows} u);
        INSERT INTO sync_fields (table_name, uid, grp, stamp, base, held)
          SELECT {table}, u.uid, {group}, {StampSql},
            CASE WHEN substr(r.born, 20) = (SELECT device FROM sync_clock) THEN NULL ELSE r.born END,
            NULL
          FROM {rows} u
          JOIN sync_rows r ON r.table_name = {table} AND r.uid = u.uid
          WHERE NOT EXISTS (SELECT 1 FROM sync_fields f WHERE f.table_name = {table} AND f.uid = u.uid AND f.grp = {group});
        UPDATE sync_rows SET hlc = {StampSql}, seq = {SeqSql}, via = NULL
          WHERE table_name = {table} AND uid IN (SELECT u.uid FROM {rows} u);
        """;

    /// <summary>
    /// A local change to one group: a row put in the sync_touch view, whose one trigger ticks the clock and stamps the
    /// group. Every sync trigger says it this way, so the stamping SQL is kept once and not in each trigger, where
    /// SQLite would read it on every connection and build it into every statement on the table.
    /// </summary>
    private static string TouchSql(string table, string group, string rows, string when = "1") =>
        $"INSERT INTO sync_touch (t, u, g) SELECT '{table}', u.uid, '{group}' FROM {rows} u WHERE u.uid IS NOT NULL AND ({when});";

    /// <summary>The view local changes are put in. It never holds a row.</summary>
    private const string TouchViewSql = "CREATE VIEW IF NOT EXISTS sync_touch AS SELECT '' AS t, '' AS u, '' AS g WHERE 0;\n";

    private const string NotApplying = "(SELECT applying FROM sync_clock) = 0";

    /// <summary>Every sync trigger: insert, update and delete on each synced table, and the embedded children's.</summary>
    private static List<(string Name, string Sql)> SyncTriggerBodies()
    {
        var bodies = new List<(string Name, string Sql)>
        {
            ("touch", $"""
                INSTEAD OF INSERT ON sync_touch
                BEGIN
                  {TickSql};
                  {StampGroupSql("NEW.t", "NEW.g", "(SELECT NEW.u AS uid)")}
                END
                """),
        };
        foreach (var table in PcSyncTables)
        {
            var name = table.Name;
            var assignUid = table.PcUidColumn is { } column
                ? $"UPDATE {table.Pc} SET {column} = {UidSql} WHERE rowid = NEW.rowid AND {column} IS NULL;"
                : "";
            bodies.Add(($"{name}_insert", $"""
                AFTER INSERT ON {table.Pc} WHEN {NotApplying}{(table.PcUidColumn is null ? $" AND {Guard(table, "NEW")}" : "")}
                BEGIN
                  {TickSql};
                  {assignUid}
                  UPDATE sync_rows SET born = {StampSql}, hlc = {StampSql}, gone = NULL, seq = {SeqSql}, via = NULL
                    WHERE table_name = '{name}' AND uid = (SELECT {UidOf(table, "t")} FROM {table.Pc} t WHERE t.rowid = NEW.rowid);
                  INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via)
                    SELECT '{name}', {UidOf(table, "t")}, {StampSql}, {StampSql}, NULL, {SeqSql}, NULL FROM {table.Pc} t
                    WHERE t.rowid = NEW.rowid
                      AND NOT EXISTS (SELECT 1 FROM sync_rows r WHERE r.table_name = '{name}' AND r.uid = {UidOf(table, "t")});
                  DELETE FROM sync_fields WHERE table_name = '{name}' AND uid = (SELECT {UidOf(table, "t")} FROM {table.Pc} t WHERE t.rowid = NEW.rowid);
                END
                """));

            // One update trigger per group, on that group's columns only: SQLite builds a statement's triggers each time
            // it prepares it, and UPDATE OF leaves out the ones for columns the statement doesn't set.
            var rows = $"(SELECT {UidOf(table, "NEW")} AS uid)";
            foreach (var group in table.Groups)
            {
                var columns = RowColumns(group);
                if (columns.Count == 0)
                {
                    continue;
                }

                bodies.Add(($"{name}_update_{group.Name}", $"""
                    AFTER UPDATE OF {string.Join(", ", columns.Distinct())} ON {table.Pc}
                    WHEN {NotApplying} AND {Guard(table, "OLD")} AND {Guard(table, "NEW")} AND ({Changed(columns)})
                    BEGIN {TouchSql(name, group.Name, rows)} END
                    """));
            }
            bodies.Add(($"{name}_delete", $"""
                AFTER DELETE ON {table.Pc} WHEN {NotApplying} AND {Guard(table, "OLD")}
                BEGIN
                  {TickSql};
                  UPDATE sync_rows SET gone = {StampSql}, hlc = {StampSql}, seq = {SeqSql}, via = NULL
                    WHERE table_name = '{name}' AND uid = {UidOf(table, "OLD")};
                END
                """));

            foreach (var child in table.Embedded.Where(child => child.PcParentKey is not null))
            {
                var group = table.Groups.First(group => group.Fields.Any(field => field.Embedded == child.Name)).Name;
                var key = child.PcParentKey!;
                var columns = child.Element.Select(field => field.Pc.Column ?? field.Name).Append(key).ToList();
                string Parent(string row) => $"(SELECT {UidOf(table, "p")} AS uid FROM {table.Pc} p WHERE p.id = {row}.{key})";
                bodies.Add(($"{child.Name}_insert", $"""
                    AFTER INSERT ON {child.Name} WHEN {NotApplying} AND EXISTS (SELECT 1 FROM {Parent("NEW")} WHERE uid IS NOT NULL)
                    BEGIN {TouchSql(name, group, Parent("NEW"))} END
                    """));
                bodies.Add(($"{child.Name}_update", $"""
                    AFTER UPDATE ON {child.Name} WHEN {NotApplying} AND ({Changed(columns)})
                    BEGIN {TouchSql(name, group, Parent("NEW"))} {TouchSql(name, group, Parent("OLD"), $"OLD.{key} IS NOT NEW.{key}")} END
                    """));
                bodies.Add(($"{child.Name}_delete", $"""
                    AFTER DELETE ON {child.Name} WHEN {NotApplying} AND EXISTS (SELECT 1 FROM {Parent("OLD")} WHERE uid IS NOT NULL)
                    BEGIN {TouchSql(name, group, Parent("OLD"))} END
                    """));
            }
        }

        // A note's body is its capture's text until it's edited, an item's made time is its capture's, and a
        // purchase's account is its capture's text after "Imported: ".
        var notes = "(SELECT uid FROM items WHERE capture_id = NEW.id AND kind = 'Note' AND body IS NULL)";
        var made = "(SELECT uid FROM items WHERE capture_id = NEW.id)";
        var purchases = "(SELECT uid FROM items WHERE capture_id = NEW.id AND kind = 'Expense')";
        bodies.Add(("captures_update", $"""
            AFTER UPDATE OF text, created_at ON captures
            WHEN {NotApplying} AND (OLD.text IS NOT NEW.text OR OLD.created_at IS NOT NEW.created_at)
              AND EXISTS (SELECT 1 FROM items WHERE capture_id = NEW.id AND uid IS NOT NULL)
            BEGIN
              {TouchSql("items", "text", notes, "OLD.text IS NOT NEW.text")}
              {TouchSql("items", "made", made, "OLD.created_at IS NOT NEW.created_at")}
              {TouchSql("items", "money", purchases, "OLD.text IS NOT NEW.text")}
            END
            """));
        return bodies;
    }

    /// <summary>
    /// A local change made outside the triggers: the clock ticked at the real time, giving the stamp and the change
    /// number for it. Only call with sync on.
    /// </summary>
    private static (string Stamp, long Seq) TickSyncClock(SqliteConnection connection)
    {
        RunSql(connection, TickSql);
        using var read = connection.CreateCommand();
        read.CommandText = $"SELECT {StampSql}, {SeqSql}";
        using var reader = read.ExecuteReader();
        reader.Read();
        return (reader.GetString(0), reader.GetInt64(1));
    }

    /// <summary>
    /// What Waypoint does to an item by itself because time passed: a reminder that went out is dropped or comes back
    /// later, and a repeating item nobody answered moves on (sync-design.md 2.8). Nobody asked for it, so it must not beat
    /// a change made on another device that this one hasn't heard of yet, such as moving the item to tomorrow. The
    /// schedule (a calendar event's nudges) is stamped one tick past the value it was worked out from instead of with
    /// the time now: newer than that value everywhere, and older than any change made after it. The phones' SyncSettle.
    /// </summary>
    private static void SettleQuietly(SqliteConnection connection, StoredItem item, Action settle)
    {
        var (table, group) = item.Source == ItemSource.Calendar ? ("calendar_events", "nudges") : ("items", "schedule");
        var before = item.Source == ItemSource.List || !SyncIsOnIn(connection) ? null : GroupStamp(connection, table, group, item.Id);
        settle();
        if (before is null || HlcStamp.Parse(before.Value.Stamp) is not { } from
            || GroupStamp(connection, table, group, item.Id) is not { } after || after.Stamp == before.Value.Stamp)
        {
            return;
        }

        var next = from.Counter >= HlcStamp.MaxCounter ? new HlcStamp(from.Wall + 1, 0, "") : new HlcStamp(from.Wall, from.Counter + 1, "");
        using var command = connection.CreateCommand();
        command.CommandText = """
            UPDATE sync_fields SET stamp = $stamp || (SELECT device FROM sync_clock) WHERE table_name = $table AND uid = $uid AND grp = $group;
            UPDATE sync_rows SET hlc = max(born, (SELECT max(stamp) FROM sync_fields f WHERE f.table_name = $table AND f.uid = $uid))
            WHERE table_name = $table AND uid = $uid AND gone IS NULL;
            """;
        command.Parameters.AddWithValue("$stamp", next.ToString());
        command.Parameters.AddWithValue("$table", table);
        command.Parameters.AddWithValue("$uid", after.Uid);
        command.Parameters.AddWithValue("$group", group);
        command.ExecuteNonQuery();
    }

    /// <summary>A live record's uid and the stamp of one of its groups, or null when it isn't logged as live.</summary>
    private static (string Uid, string Stamp)? GroupStamp(SqliteConnection connection, string table, string group, long id)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT r.uid, COALESCE(f.stamp, r.born) FROM {table} t
            JOIN sync_rows r ON r.table_name = '{table}' AND r.uid = t.uid AND r.gone IS NULL
            LEFT JOIN sync_fields f ON f.table_name = r.table_name AND f.uid = r.uid AND f.grp = '{group}'
            WHERE t.id = $id
            """;
        command.Parameters.AddWithValue("$id", id);
        using var reader = command.ExecuteReader();
        return reader.Read() ? (reader.GetString(0), reader.GetString(1)) : null;
    }

    /// <summary>
    /// Delete, as the user means it (sync decision 1): the rows stay here, out of sight, so Undo can bring them
    /// back, but their records are sent as deleted, so they go from every other device too.
    /// </summary>
    private static void MarkSyncGone(SqliteConnection connection, string table, IEnumerable<long> ids)
    {
        var list = ids.ToList();
        if (list.Count == 0 || !SyncIsOnIn(connection))
        {
            return;
        }

        var (stamp, seq) = TickSyncClock(connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            UPDATE sync_rows SET gone = $stamp, hlc = $stamp, seq = $seq, via = NULL
            WHERE table_name = '{table}' AND gone IS NULL AND uid IN (SELECT uid FROM {table} WHERE id IN ({string.Join(',', list)}))
            """;
        command.Parameters.AddWithValue("$stamp", stamp);
        command.Parameters.AddWithValue("$seq", seq);
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Undo of a Delete: the records come back as if made again, every group stamped now, so the row comes back on
    /// devices that already took the delete.
    /// </summary>
    private static void ReviveSync(SqliteConnection connection, string table, IEnumerable<long> ids)
    {
        var list = ids.ToList();
        if (list.Count == 0 || !SyncIsOnIn(connection) || Sync.Table(table) is not { } spec)
        {
            return;
        }

        var uids = new List<string>();
        using (var find = connection.CreateCommand())
        {
            find.CommandText = $"SELECT r.uid FROM sync_rows r JOIN {table} t ON t.uid = r.uid WHERE r.table_name = '{table}' AND r.gone IS NOT NULL AND t.id IN ({string.Join(',', list)})";
            using var reader = find.ExecuteReader();
            while (reader.Read())
            {
                uids.Add(reader.GetString(0));
            }
        }

        foreach (var uid in uids)
        {
            var (stamp, seq) = TickSyncClock(connection);
            var rows = $"(SELECT '{uid.Replace("'", "''", StringComparison.Ordinal)}' AS uid)";
            RunSql(connection, string.Concat(spec.Groups.Select(group => StampGroupSql($"'{table}'", $"'{group.Name}'", rows))));
            using var revive = connection.CreateCommand();
            revive.CommandText = "UPDATE sync_rows SET gone = NULL, hlc = $stamp, seq = $seq, via = NULL WHERE table_name = $table AND uid = $uid";
            revive.Parameters.AddWithValue("$stamp", stamp);
            revive.Parameters.AddWithValue("$seq", seq);
            revive.Parameters.AddWithValue("$table", table);
            revive.Parameters.AddWithValue("$uid", uid);
            revive.ExecuteNonQuery();
        }
    }

    /// <summary>This device's clock, change number, stamp device and feed epoch.</summary>
    internal static (HlcClock Clock, long Seq, string Device, string Epoch) ReadSyncClock(SqliteConnection connection)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT wall, counter, seq, device, epoch FROM sync_clock WHERE id = 1";
        using var reader = command.ExecuteReader();
        reader.Read();
        return (new HlcClock(reader.GetInt64(0), (int)reader.GetInt64(1)), reader.GetInt64(2), reader.GetString(3), reader.GetString(4));
    }
}
