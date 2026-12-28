using Waypoint.Core.Sync;

namespace Waypoint.Core.Data;

/// <summary>What <see cref="PcSyncStore"/> asks of the database: the feed, a merge in one write, and what it knows.</summary>
public sealed partial class WaypointDatabase
{
    /// <summary>The feed's epoch, made when sync was turned on and again after each restore.</summary>
    internal string SyncEpoch
    {
        get
        {
            using var lease = Connect(out var connection);
            return ReadSyncClock(connection).Epoch;
        }
    }

    internal (HlcClock Clock, long Seq, string Device, string Epoch) SyncClock
    {
        get
        {
            using var lease = Connect(out var connection);
            return ReadSyncClock(connection);
        }
    }

    internal SyncPage ReadSyncFeed(string peer, SyncCursor since, int maxRecords, int maxBytes)
    {
        using var lease = Connect(out var connection);
        return ReadSyncFeed(connection, peer, since, maxRecords, maxBytes);
    }

    /// <summary>
    /// Forgets which records came from <paramref name="peer"/>, so the feed sends them to it again
    /// (docs/design/sync-design.md 2.9). Their change numbers stay, so nothing is sent again to anyone else.
    /// </summary>
    internal void OfferSyncAgain(string peer)
    {
        using var lease = Connect(out var connection);
        if (!SyncIsOnIn(connection))
        {
            return;
        }

        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE sync_rows SET via = NULL WHERE via = $peer";
        command.Parameters.AddWithValue("$peer", peer);
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Merges records from a peer in one write: the clock is read, the merge decides, and its outcome lands, or none
    /// of it does. A refused merge changes nothing. A record this PC can't write waits in sync_held, or is skipped
    /// when it can't be read, and the rest still lands; <paramref name="log"/> hears of each, by table and uid only.
    /// </summary>
    internal MergeOutcome MergeSync(string peer, IReadOnlyList<SyncRecord> incoming, long nowMs, Func<string, string?> deviceKind, TimeZoneInfo zone, Action<string>? log = null)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);

        // A clock still days ahead would stamp what the merge decides days ahead too.
        RestampAhead(connection, nowMs);
        var outcome = new SyncMerger(MergeProfile.Pc(Sync), new PcMergeSource(connection), peer, deviceKind) { Log = log }
            .Merge(incoming, ReadSyncClock(connection).Clock, nowMs);
        if (outcome.Refused is not null)
        {
            return outcome;
        }

        var left = ApplySyncOutcome(connection, outcome, zone, log);
        transaction.Commit();
        if (left.Count == 0)
        {
            return outcome;
        }

        return new MergeOutcome
        {
            Clock = outcome.Clock,
            Before = outcome.Before,
            After = outcome.After.ToDictionary(pair => pair.Key, pair => left.ContainsKey(pair.Key) ? null : pair.Value, StringComparer.Ordinal),
            HeldPut = outcome.HeldPut,
            HeldRemoved = outcome.HeldRemoved,
            SendBack = outcome.SendBack.Where(key => !left.ContainsKey(key)).ToList(),
            Written = outcome.Written.Where(key => !left.ContainsKey(key)).ToList(),
            Merged = outcome.Merged,
            TakenIn = outcome.TakenIn.Where(key => !left.ContainsKey(key)).ToHashSet(StringComparer.Ordinal),
            Skipped = outcome.Skipped + left.Values.Count(waitingFor => waitingFor is null),
        };
    }

    /// <summary>
    /// Retention (docs/design/sync-design.md 2.6): takes deleted records out of the change log when the delete is stamped
    /// before <paramref name="beforeMs"/> and its change number is at most <paramref name="mergedThrough"/>, which is
    /// how far every paired device has merged this feed. One whose row is still here, kept out of sight for Undo, stays,
    /// and so does one that is waiting in sync_held. Returns how many went.
    /// </summary>
    internal int DropOldSyncDeletes(long beforeMs, long mergedThrough)
    {
        using var lease = Connect(out var connection);
        if (!SyncIsOnIn(connection))
        {
            return 0;
        }

        using var transaction = Begin(connection);
        var old = $"""
            gone IS NOT NULL AND gone < '{new HlcStamp(Math.Max(beforeMs, 0), 0, "00000000")}' AND seq <= {mergedThrough}
              AND NOT EXISTS (SELECT 1 FROM sync_held h WHERE h.table_name = sync_rows.table_name AND h.uid = sync_rows.uid)
            """;
        var dropped = 0;
        var tables = PcSyncTables.ToList();
        foreach (var table in tables)
        {
            using var drop = connection.CreateCommand();
            drop.CommandText = $"DELETE FROM sync_rows WHERE table_name = '{table.Name}' AND {old} AND NOT EXISTS (SELECT 1 FROM {table.Pc} t WHERE {UidOf(table, "t")} = sync_rows.uid)";
            dropped += drop.ExecuteNonQuery();
        }

        using (var rest = connection.CreateCommand())
        {
            rest.CommandText = $"DELETE FROM sync_rows WHERE table_name NOT IN ({string.Join(", ", tables.Select(table => $"'{table.Name}'"))}) AND {old}";
            dropped += rest.ExecuteNonQuery();
        }

        if (dropped > 0)
        {
            RunSql(connection, "DELETE FROM sync_fields WHERE NOT EXISTS (SELECT 1 FROM sync_rows r WHERE r.table_name = sync_fields.table_name AND r.uid = sync_fields.uid)");
        }

        transaction.Commit();
        return dropped;
    }

    internal MergeRecord? ReadSyncRecord(string table, string uid)
    {
        using var lease = Connect(out var connection);
        return ReadSyncRecord(connection, table, uid);
    }

    internal List<MergeRecord> ReadAllSyncRecords()
    {
        using var lease = Connect(out var connection);
        return ReadAllSyncRecords(connection);
    }

    internal List<HeldRecord> ReadSyncHeld()
    {
        using var lease = Connect(out var connection);
        return ReadSyncHeld(connection);
    }

    /// <summary>
    /// Writes records onto this database as they are, stamps and all, with the triggers quiet, and sets the clock.
    /// For setting up a known state, such as the sync examples' local records.
    /// </summary>
    internal void ImportSyncRecords(IEnumerable<MergeRecord> records, IEnumerable<HeldRecord> held, HlcClock clock, TimeZoneInfo zone)
    {
        var list = records.ToList();
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var profile = MergeProfile.Pc(Sync);

        // A live record of a table this PC doesn't have yet is kept whole in sync_held, as a merge would keep it.
        var heldPut = list.Where(record => record.Live && !profile.Shows(record))
            .ToDictionary(record => record.Key, record => new HeldRecord(record.Table, record.Uid, null, record.ToRecord(), record.Via));
        foreach (var entry in held)
        {
            heldPut[entry.Key] = entry;
        }

        var outcome = new MergeOutcome
        {
            Clock = clock,
            Before = list.ToDictionary(record => record.Key, _ => (MergeRecord?)null),
            After = list.ToDictionary(record => record.Key, record => (MergeRecord?)record),
            Written = list.Where(record => record.Live && profile.Shows(record)).Select(record => record.Key).ToList(),
            HeldPut = heldPut,
        };
        ApplySyncOutcome(connection, outcome, zone);
        using var set = connection.CreateCommand();
        set.CommandText = "UPDATE sync_clock SET wall = $wall, counter = $counter";
        set.Parameters.AddWithValue("$wall", clock.Wall);
        set.Parameters.AddWithValue("$counter", clock.Counter);
        set.ExecuteNonQuery();
        transaction.Commit();
    }
}
