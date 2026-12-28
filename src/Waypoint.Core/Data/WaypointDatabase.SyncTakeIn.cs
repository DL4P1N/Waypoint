using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Data;

/// <summary>
/// What an older version kept for a later one (docs/design/sync-design.md 1.2), taken in when this version opens the
/// database and its sync triggers have changed, which they do whenever sync/schema.json gives the PC a new table,
/// group or column. Before anything else can run: a change made here to a group whose value was still only in held
/// would be stamped newer and sent out without it.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>
    /// Values first, then whole records, in the caller's write. Nothing here may stop Waypoint from opening: if it
    /// can't be done it's undone, everything stays kept as it was, and each merge tries the whole records again.
    /// </summary>
    private static void TakeInHeld(SqliteConnection connection)
    {
        RunSql(connection, "SAVEPOINT sync_take_in");
        try
        {
            TakeInHeldValues(connection, TimeZoneInfo.Local);
            if (HoldsRecordsOfKnownTables(connection))
            {
                // A merge of nothing, from nobody: what it lets out is offered to every device.
                var outcome = new SyncMerger(MergeProfile.Pc(Sync), new PcMergeSource(connection), peer: "")
                    .Merge([], ReadSyncClock(connection).Clock, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
                if (outcome.Refused is null)
                {
                    ApplySyncOutcome(connection, outcome, TimeZoneInfo.Local);
                }
            }

            RunSql(connection, "RELEASE sync_take_in");
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            // Whatever went wrong, it was with something kept for later, and that can wait.
            RunSql(connection, "ROLLBACK TO sync_take_in; RELEASE sync_take_in");
        }
    }

    private static bool HoldsRecordsOfKnownTables(SqliteConnection connection)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT EXISTS (SELECT 1 FROM sync_held WHERE waiting_for IS NULL AND table_name IN ({string.Join(", ", PcSyncTables.Select(table => $"'{table.Name}'"))}))";
        return (long)command.ExecuteScalar()! != 0;
    }

    /// <summary>
    /// A value kept in sync_fields.held, for a field this version has a column or a child table for, moves into it.
    /// Its group keeps its stamp and the record its change number, so nothing is sent again: every other device
    /// already has the value. The phones' PhoneCodec.adoptHeldFields.
    /// </summary>
    private static void TakeInHeldValues(SqliteConnection connection, TimeZoneInfo zone)
    {
        var found = new List<(string Table, string Uid)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT table_name, uid, grp, held FROM sync_fields WHERE held IS NOT NULL ORDER BY table_name, uid";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (Sync.Table(reader.GetString(0)) is { Pc: not null } spec && spec.Group(reader.GetString(2)) is { } group
                    && JsonNode.Parse(reader.GetString(3)) is JsonObject held && HasAPlaceNow(group, held).Any()
                    && found.LastOrDefault() != (spec.Name, reader.GetString(1)))
                {
                    found.Add((spec.Name, reader.GetString(1)));
                }
            }
        }

        foreach (var (table, uid) in found.OrderBy(key => Sync.Order(key.Table)))
        {
            // Only a row that's here has anywhere to put it. One kept whole, deleted or waiting is left as it is.
            if (ExistingRowId(connection, Sync.Table(table)!, uid) is null || ReadSyncRecord(connection, table, uid) is not { Live: true } record)
            {
                continue;
            }

            foreach (var (name, stored) in ReadFields(connection, table, uid))
            {
                if (stored.Held is null || Sync.Table(table)!.Group(name) is not { } group || !record.Groups.TryGetValue(name, out var values))
                {
                    continue;
                }

                foreach (var field in HasAPlaceNow(group, stored.Held))
                {
                    values.Value[field.Name] = stored.Held[field.Name]?.DeepClone();
                }
            }

            // One record that can't be written is left with its value still in held, and the rest go on.
            RunSql(connection, "SAVEPOINT sync_take_in_one; UPDATE sync_clock SET applying = 1");
            try
            {
                var unresolved = new List<(MergeRecord Record, SyncFieldSpec Field)>();
                WriteRow(connection, record, zone, unresolved);
                foreach (var (_, field) in unresolved)
                {
                    WriteReference(connection, record, field);
                }

                WriteSyncFields(connection, record);
                RunSql(connection, "UPDATE sync_clock SET applying = 0; RELEASE sync_take_in_one");
            }
            catch (Exception exception) when (exception is SqliteException or SyncWriteFailed or InvalidOperationException or FormatException
                or ArgumentException or OverflowException or KeyNotFoundException or JsonException or InvalidCastException or NullReferenceException)
            {
                RunSql(connection, "ROLLBACK TO sync_take_in_one; RELEASE sync_take_in_one");
            }
        }
    }

    /// <summary>The fields of a group that held has a value for, that this version has a place for, and that fit their type.</summary>
    private static IEnumerable<SyncFieldSpec> HasAPlaceNow(SyncGroupSpec group, JsonObject held) =>
        group.Fields.Where(field => field.Pc.HasPlace && held.TryGetPropertyValue(field.Name, out var value) && SyncValues.Valid(field.Type, value, field.Required));
}
