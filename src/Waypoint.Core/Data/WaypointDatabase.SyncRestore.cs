using Microsoft.Data.Sqlite;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Data;

/// <summary>
/// The restore rule (docs/design/sync-design.md 2.9): a restore puts everything the backup holds back as it was, on every
/// device. Restored rows are stamped again so they win everywhere, rows that were here before and aren't in the
/// backup are sent as deleted, and a new epoch sends every peer's cursor back to the start.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>What sync knew just before a restore copied the backup in.</summary>
    /// <param name="Uids">Per PC table, the uid each row had, by its row id, with what tells that row from another (<see cref="RowMark"/>).</param>
    /// <param name="Gone">What was already deleted, with its stamps: a delete that hadn't reached every device is still owed to them.</param>
    private sealed record SyncBeforeRestore(
        string Device,
        HlcClock Clock,
        long Seq,
        List<(string Table, string Uid, string Born)> Live,
        Dictionary<string, List<(long Row, string Uid, string Mark)>> Uids,
        List<(string Table, string Uid, string Born, string Hlc, string Gone)> Gone);

    /// <summary>
    /// What a row keeps for life besides its row id, as SQL text: when it was made, and for an item its capture. A row
    /// id can be given out again once the newest row is deleted, so a backup's row only takes the uid the same row id
    /// has now when these agree too.
    /// </summary>
    private static string RowMark(SyncTableSpec table, string row)
    {
        var columns = table.Groups.Where(group => group.Name == "made").SelectMany(RowColumns).ToList();
        if (table.Pc == "items")
        {
            columns.Add("capture_id");
        }

        return columns.Count == 0 ? "''" : string.Join(" || '|' || ", columns.Select(column => $"quote({row}.{column})"));
    }

    /// <summary>
    /// Damaged data is a good reason to restore, so a part of it that can't be read never stops one. What was read up
    /// to the damage is kept. What's missed is only not passed on: a row that was here and isn't in the backup then
    /// stays on the phone, and comes back from it at the next sync.
    /// </summary>
    private SyncBeforeRestore? ReadSyncBeforeRestore()
    {
        using var lease = Connect(out var connection);
        if (!SyncIsOnIn(connection))
        {
            return null;
        }

        HlcClock clock = default;
        long seq = 0;
        string? device = null;
        if (!ReadDespiteDamage(() => (clock, seq, device, _) = ReadSyncClock(connection)))
        {
            // The id the phones know this PC by is also in its identity file, as when a backup is put back at start.
            device = SyncIdentity.Load(IdentityPath(DatabasePath))?.Device[..8];
            if (device is null)
            {
                return null;
            }
        }

        var live = new List<(string, string, string)>();
        var gone = new List<(string, string, string, string, string)>();
        ReadDespiteDamage(() =>
        {
            using var command = connection.CreateCommand();
            command.CommandText = "SELECT table_name, uid, born, hlc, gone FROM sync_rows";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (reader.IsDBNull(4))
                {
                    live.Add((reader.GetString(0), reader.GetString(1), reader.GetString(2)));
                }
                else
                {
                    gone.Add((reader.GetString(0), reader.GetString(1), reader.GetString(2), reader.GetString(3), reader.GetString(4)));
                }
            }
        });

        var uids = new Dictionary<string, List<(long, string, string)>>(StringComparer.Ordinal);
        foreach (var table in PcSyncTables.Where(table => table.PcUidColumn is not null))
        {
            var rows = uids[table.Pc!] = [];
            ReadDespiteDamage(() =>
            {
                using var read = connection.CreateCommand();
                read.CommandText = $"SELECT t.rowid, t.{table.PcUidColumn}, {RowMark(table, "t")} FROM {table.Pc} t WHERE t.{table.PcUidColumn} IS NOT NULL";
                using var row = read.ExecuteReader();
                while (row.Read())
                {
                    rows.Add((row.GetInt64(0), row.GetString(1), row.GetString(2)));
                }
            });
        }

        return new SyncBeforeRestore(device!, clock, seq, live, uids, gone);
    }

    /// <summary>False when the data being read is too damaged to read (SQLite's corrupt and not-a-database), which is logged. Anything else is thrown on.</summary>
    private static bool ReadDespiteDamage(Action read)
    {
        try
        {
            read();
            return true;
        }
        catch (SqliteException exception) when (exception.SqliteErrorCode is 11 or 26)
        {
            PlainProblem.Report(exception);
            return false;
        }
    }

    /// <summary>
    /// Run on the backup once its tables are up to date, in one write. A backup from before sync is turned on first,
    /// with new uids. With sync off before but on in the backup, the restored copy takes a new device id, as on the
    /// phone, so it never reuses stamps the backup's device already sent.
    /// </summary>
    private void RestoreSync(SyncBeforeRestore? before)
    {
        using var lease = Connect(out var connection);
        if (before is null && !SyncIsOnIn(connection))
        {
            return;
        }

        using var transaction = Begin(connection);
        var nowMs = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        var device = before?.Device ?? NewSyncDevice()[..8];
        // A row the backup has no uid for (it's from before sync, or before its table synced) takes the uid the same
        // row had here, before anything gives it a new one.
        KeepUids(connection, before);
        if (!SyncIsOnIn(connection))
        {
            TurnSyncOn(connection, device, nowMs);
        }
        else
        {
            GiveUids(connection);
            RunSql(connection, TouchViewSql + (TriggerSwap(connection, SyncTriggerPrefix, SyncTriggerBodies()) ?? ""));
        }

        // This device's id, and a clock and change number at least as far on as before, with a new epoch.
        var restored = ReadSyncClock(connection);
        var clock = before is not null && (before.Clock.Wall > restored.Clock.Wall || (before.Clock.Wall == restored.Clock.Wall && before.Clock.Counter > restored.Clock.Counter))
            ? before.Clock
            : restored.Clock;
        using (var set = connection.CreateCommand())
        {
            set.CommandText = "UPDATE sync_clock SET device = $device, wall = $wall, counter = $counter, seq = $seq, applying = 0, epoch = $epoch";
            set.Parameters.AddWithValue("$device", device);
            set.Parameters.AddWithValue("$wall", clock.Wall);
            set.Parameters.AddWithValue("$counter", clock.Counter);
            set.Parameters.AddWithValue("$seq", Math.Max(before?.Seq ?? 0, restored.Seq));
            set.Parameters.AddWithValue("$epoch", NewEpoch());
            set.ExecuteNonQuery();
        }

        LogMissingBirths(connection);

        // Every live restored row gets one fresh stamp for every group, so the restored values win on every device.
        // They're numbered in one pass, kept in a table looked up by its key: counting the rows before each one, or
        // leaving how to join them to SQLite, can compare every row with every other, which takes minutes with years of them.
        var (stamp, _) = TickSyncClock(connection);
        RunSql(connection, $"""
            DROP TABLE IF EXISTS temp.restored_rows;
            CREATE TEMP TABLE restored_rows (id INTEGER PRIMARY KEY, number INTEGER NOT NULL);
            INSERT INTO restored_rows (id, number) SELECT rowid, ROW_NUMBER() OVER (ORDER BY rowid) FROM sync_rows WHERE gone IS NULL;
            UPDATE sync_rows SET born = '{stamp}', hlc = '{stamp}', via = NULL,
              seq = (SELECT seq FROM sync_clock) + (SELECT number FROM restored_rows WHERE id = sync_rows.rowid)
              WHERE gone IS NULL;
            DROP TABLE restored_rows;
            UPDATE sync_clock SET seq = seq + (SELECT COUNT(*) FROM sync_rows WHERE gone IS NULL);
            DELETE FROM sync_fields WHERE held IS NULL OR NOT EXISTS (
              SELECT 1 FROM sync_rows r WHERE r.table_name = sync_fields.table_name AND r.uid = sync_fields.uid AND r.gone IS NULL);
            UPDATE sync_fields SET stamp = '{stamp}', base = NULL;
            """);

        // Every uid that was live before and isn't now is sent as deleted, so it goes from the other devices too.
        var live = new HashSet<(string, string)>();
        using (var read = connection.CreateCommand())
        {
            read.CommandText = "SELECT table_name, uid FROM sync_rows WHERE gone IS NULL";
            using var reader = read.ExecuteReader();
            while (reader.Read())
            {
                live.Add((reader.GetString(0), reader.GetString(1)));
            }
        }

        var missing = (before?.Live ?? []).Where(row => !live.Contains((row.Table, row.Uid))).ToList();
        if (missing.Count > 0)
        {
            var (gone, _) = TickSyncClock(connection);
            foreach (var (table, uid, born) in missing)
            {
                RunSql(connection, "UPDATE sync_clock SET seq = seq + 1");
                using var mark = connection.CreateCommand();
                mark.CommandText = """
                    INSERT OR REPLACE INTO sync_rows (table_name, uid, born, hlc, gone, seq, via)
                    VALUES ($table, $uid, $born, $gone, $gone, (SELECT seq FROM sync_clock), NULL);
                    DELETE FROM sync_fields WHERE table_name = $table AND uid = $uid;
                    """;
                mark.Parameters.AddWithValue("$table", table);
                mark.Parameters.AddWithValue("$uid", uid);
                mark.Parameters.AddWithValue("$born", born);
                mark.Parameters.AddWithValue("$gone", gone);
                mark.ExecuteNonQuery();
            }
        }

        // What was already deleted before the restore, and the backup knows nothing of, stays deleted, with the stamps
        // it had: a device the delete hadn't reached still has its copy, and offers it again after the new epoch,
        // where it would come back as something new. A change made there after the delete still brings it back, as
        // it would have without the restore.
        foreach (var (table, uid, born, hlc, gone) in before?.Gone ?? [])
        {
            using var keep = connection.CreateCommand();
            keep.CommandText = """
                UPDATE sync_clock SET seq = seq + 1
                  WHERE NOT EXISTS (SELECT 1 FROM sync_rows WHERE table_name = $table AND uid = $uid);
                INSERT OR IGNORE INTO sync_rows (table_name, uid, born, hlc, gone, seq, via)
                VALUES ($table, $uid, $born, $hlc, $gone, (SELECT seq FROM sync_clock), NULL);
                """;
            keep.Parameters.AddWithValue("$table", table);
            keep.Parameters.AddWithValue("$uid", uid);
            keep.Parameters.AddWithValue("$born", born);
            keep.Parameters.AddWithValue("$hlc", hlc);
            keep.Parameters.AddWithValue("$gone", gone);
            keep.ExecuteNonQuery();
        }

        transaction.Commit();
    }

    /// <summary>
    /// A backup from before sync was turned on has no uids, and one from before a table synced has none for its rows.
    /// The phones already know those rows by the uids they were given here since. With new uids the old ones would be
    /// sent as deleted, and a phone that changes one before it hears of the restore would bring it back beside the
    /// restored copy (a change newer than a delete wins): the same thing twice. So each such row takes the uid the row
    /// with its row id had before the restore, when it is still the same row (<see cref="RowMark"/>) and nothing in
    /// the backup has that uid. The rest get new uids as before.
    /// </summary>
    private static void KeepUids(SqliteConnection connection, SyncBeforeRestore? before)
    {
        if (before is null)
        {
            return;
        }

        foreach (var table in PcSyncTables.Where(table => table.PcUidColumn is not null))
        {
            if (!before.Uids.TryGetValue(table.Pc!, out var rows) || rows.Count == 0)
            {
                continue;
            }

            var column = table.PcUidColumn!;
            AddUidColumn(connection, table);
            RunSql(connection, """
                DROP TABLE IF EXISTS temp.uids_before;
                CREATE TEMP TABLE uids_before (id INTEGER PRIMARY KEY, uid TEXT NOT NULL, mark TEXT NOT NULL);
                """);
            using (var insert = connection.CreateCommand())
            {
                insert.CommandText = "INSERT INTO temp.uids_before (id, uid, mark) VALUES ($id, $uid, $mark)";
                var id = insert.Parameters.Add("$id", SqliteType.Integer);
                var uid = insert.Parameters.Add("$uid", SqliteType.Text);
                var mark = insert.Parameters.Add("$mark", SqliteType.Text);
                foreach (var row in rows)
                {
                    id.Value = row.Row;
                    uid.Value = row.Uid;
                    mark.Value = row.Mark;
                    insert.ExecuteNonQuery();
                }
            }

            RunSql(connection, $"""
                DELETE FROM temp.uids_before WHERE uid IN (SELECT {column} FROM {table.Pc} WHERE {column} IS NOT NULL);
                UPDATE {table.Pc} SET {column} = (SELECT b.uid FROM temp.uids_before b WHERE b.id = {table.Pc}.rowid)
                  WHERE {column} IS NULL
                    AND EXISTS (SELECT 1 FROM temp.uids_before b WHERE b.id = {table.Pc}.rowid AND b.mark = {RowMark(table, table.Pc!)});
                DROP TABLE temp.uids_before;
                """);
        }
    }

    /// <summary>
    /// For a backup put in place of a database that couldn't be read. Nobody chose to go back in time, and the phone may
    /// have newer changes, so nothing is stamped again or sent as deleted: only the epoch is new, so both sides read
    /// each other's feed from the start and the newest of each thing wins.
    /// </summary>
    /// <param name="device">This device's id from its identity file, or null when it has none.</param>
    private void StartFeedOver(string? device)
    {
        using var lease = Connect(out var connection);
        if (!SyncIsOnIn(connection))
        {
            return;
        }

        using var set = connection.CreateCommand();
        set.CommandText = "UPDATE sync_clock SET device = COALESCE($device, device), applying = 0, epoch = $epoch";
        set.Parameters.AddWithValue("$device", (object?)device?[..8] ?? DBNull.Value);
        set.Parameters.AddWithValue("$epoch", NewEpoch());
        set.ExecuteNonQuery();
    }
}
