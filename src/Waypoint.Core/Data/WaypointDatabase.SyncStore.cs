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
    /// Merges records from a peer in one write: the clock is read, the merge decides, and its outcome lands, or none
    /// of it does. A refused merge changes nothing.
    /// </summary>
    internal MergeOutcome MergeSync(string peer, IReadOnlyList<SyncRecord> incoming, long nowMs, Func<string, string?> deviceKind, TimeZoneInfo zone)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var outcome = new SyncMerger(MergeProfile.Pc(Sync), new PcMergeSource(connection), peer, deviceKind)
            .Merge(incoming, ReadSyncClock(connection).Clock, nowMs);
        if (outcome.Refused is null)
        {
            ApplySyncOutcome(connection, outcome, zone);
            transaction.Commit();
        }

        return outcome;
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
        var outcome = new MergeOutcome
        {
            Clock = clock,
            Before = list.ToDictionary(record => record.Key, _ => (MergeRecord?)null),
            After = list.ToDictionary(record => record.Key, record => (MergeRecord?)record),
            Written = list.Where(record => record.Live).Select(record => record.Key).ToList(),
            HeldPut = held.ToDictionary(entry => entry.Key),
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
