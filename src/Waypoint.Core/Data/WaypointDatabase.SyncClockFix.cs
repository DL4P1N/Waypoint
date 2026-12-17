using Microsoft.Data.Sqlite;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Data;

/// <summary>
/// A PC whose clock was set ahead and then put right (docs/design/sync-design.md 2.8), as the phones' ClockFix does it. Its
/// clock row stays where the wrong clock left it (a local change takes max(wall, now)), so every change it makes is
/// stamped days ahead, and a phone refuses them all with clocks until real time catches up. Once the clock row is more
/// than a day past now, this puts it back to now and stamps again, from there, every stamp of this PC's (or the merge's)
/// that is still past now, in the order they had. Each record that changes gets a new change number with no via, so it's
/// sent again whoever sent it last. Other devices' stamps are left alone. Done once: afterwards the clock isn't ahead.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>The clock put right, in a write of its own. Returns whether the clock was ahead and has been put back.</summary>
    internal bool FixSyncClockAhead(long nowMs)
    {
        using var lease = Connect(out var connection);
        if (!SyncIsOnIn(connection) || !ReadSyncClock(connection).Clock.AheadOf(nowMs))
        {
            return false;
        }

        using var transaction = Begin(connection);
        var done = RestampAhead(connection, nowMs);
        transaction.Commit();
        return done;
    }

    /// <summary>Runs inside the caller's write. Returns whether the clock was ahead and has been put back.</summary>
    private static bool RestampAhead(SqliteConnection connection, long nowMs)
    {
        var (clock, seq, device, _) = ReadSyncClock(connection);
        if (!clock.AheadOf(nowMs))
        {
            return false;
        }

        // This PC's stamps (and the merge's, made from them) that are still past now.
        bool Stale(string? stamp) =>
            HlcStamp.Parse(stamp) is { } parsed && parsed.Wall > nowMs && (parsed.Device == device || parsed.Device == HlcStamp.Derived);

        var rows = new List<(string Table, string Uid, string Born, string Hlc, string? Gone)>();
        using (var read = connection.CreateCommand())
        {
            read.CommandText = "SELECT table_name, uid, born, hlc, gone FROM sync_rows ORDER BY seq, table_name, uid";
            using var reader = read.ExecuteReader();
            while (reader.Read())
            {
                rows.Add((reader.GetString(0), reader.GetString(1), reader.GetString(2), reader.GetString(3), reader.IsDBNull(4) ? null : reader.GetString(4)));
            }
        }

        var fields = new List<(string Table, string Uid, string Group, string Stamp, string? Base)>();
        using (var read = connection.CreateCommand())
        {
            read.CommandText = "SELECT table_name, uid, grp, stamp, base FROM sync_fields";
            using var reader = read.ExecuteReader();
            while (reader.Read())
            {
                fields.Add((reader.GetString(0), reader.GetString(1), reader.GetString(2), reader.GetString(3), reader.IsDBNull(4) ? null : reader.GetString(4)));
            }
        }

        var stamps = rows.SelectMany(row => new[] { row.Born, row.Hlc, row.Gone })
            .Concat(fields.SelectMany(field => new[] { field.Stamp, field.Base }))
            .OfType<string>()
            .Where(HlcStamp.IsStamp)
            .ToList();

        // The clock starts again at now, past anything kept from another device.
        var next = new HlcClock(nowMs, 0);
        if (stamps.Where(stamp => !Stale(stamp)).Aggregate((string?)null, HlcStamp.Max) is { } kept)
        {
            next = next.Receive(kept, nowMs);
        }

        var renamed = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var old in stamps.Where(Stale).Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal))
        {
            (next, var stamp) = next.Tick(nowMs, device);
            renamed[old] = stamp;
        }

        string? Moved(string? stamp) => stamp is not null && renamed.TryGetValue(stamp, out var moved) ? moved : stamp;

        var touched = rows.Where(row => Stale(row.Born) || Stale(row.Hlc) || Stale(row.Gone)).Select(row => (row.Table, row.Uid))
            .Concat(fields.Where(field => Stale(field.Stamp) || Stale(field.Base)).Select(field => (field.Table, field.Uid)))
            .ToHashSet();

        foreach (var row in rows.Where(row => touched.Contains((row.Table, row.Uid))))
        {
            seq++;
            using var update = connection.CreateCommand();
            update.CommandText = "UPDATE sync_rows SET born = $born, hlc = $hlc, gone = $gone, seq = $seq, via = NULL WHERE table_name = $table AND uid = $uid";
            update.Parameters.AddWithValue("$born", Moved(row.Born));
            update.Parameters.AddWithValue("$hlc", Moved(row.Hlc));
            update.Parameters.AddWithValue("$gone", (object?)Moved(row.Gone) ?? DBNull.Value);
            update.Parameters.AddWithValue("$seq", seq);
            update.Parameters.AddWithValue("$table", row.Table);
            update.Parameters.AddWithValue("$uid", row.Uid);
            update.ExecuteNonQuery();
        }

        foreach (var field in fields.Where(field => Stale(field.Stamp) || Stale(field.Base)))
        {
            using var update = connection.CreateCommand();
            update.CommandText = "UPDATE sync_fields SET stamp = $stamp, base = $base WHERE table_name = $table AND uid = $uid AND grp = $grp";
            update.Parameters.AddWithValue("$stamp", Moved(field.Stamp));
            update.Parameters.AddWithValue("$base", (object?)Moved(field.Base) ?? DBNull.Value);
            update.Parameters.AddWithValue("$table", field.Table);
            update.Parameters.AddWithValue("$uid", field.Uid);
            update.Parameters.AddWithValue("$grp", field.Group);
            update.ExecuteNonQuery();
        }

        using var save = connection.CreateCommand();
        save.CommandText = "UPDATE sync_clock SET wall = $wall, counter = $counter, seq = $seq";
        save.Parameters.AddWithValue("$wall", next.Wall);
        save.Parameters.AddWithValue("$counter", next.Counter);
        save.Parameters.AddWithValue("$seq", seq);
        save.ExecuteNonQuery();
        return true;
    }
}
