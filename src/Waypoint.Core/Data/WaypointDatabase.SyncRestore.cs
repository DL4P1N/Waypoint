using Microsoft.Data.Sqlite;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Data;

/// <summary>
/// The restore rule (docs/design/sync-design.md 2.9): a restore puts everything the backup holds back as it was, on every
/// device. Restored rows are stamped again so they win everywhere, rows that were here before and aren't in the
/// backup are sent as deleted, and a new epoch sends every peer's cursor back to the start.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>What sync knew just before a restore copied the backup in.</summary>
    private sealed record SyncBeforeRestore(string Device, HlcClock Clock, long Seq, List<(string Table, string Uid, string Born)> Live);

    private SyncBeforeRestore? ReadSyncBeforeRestore()
    {
        using var lease = Connect(out var connection);
        if (!SyncIsOnIn(connection))
        {
            return null;
        }

        var (clock, seq, device, _) = ReadSyncClock(connection);
        var live = new List<(string, string, string)>();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT table_name, uid, born FROM sync_rows WHERE gone IS NULL";
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            live.Add((reader.GetString(0), reader.GetString(1), reader.GetString(2)));
        }

        return new SyncBeforeRestore(device, clock, seq, live);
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

        transaction.Commit();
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
