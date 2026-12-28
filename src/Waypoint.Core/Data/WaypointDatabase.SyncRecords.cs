using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Data;

/// <summary>
/// Records to and from the PC's own rows (docs/design/sync-design.md 1.2 to 1.4): references sent as uids, reminders inside
/// their item, an item's made time from its capture, a note's body from its capture until it's edited, and the
/// values this PC has no column for kept in sync_fields.held.
/// </summary>
public sealed partial class WaypointDatabase
{
    // ---- Reading ----

    /// <summary>One record as this PC knows it, live or deleted, with its via, or null if it doesn't.</summary>
    internal static MergeRecord? ReadSyncRecord(SqliteConnection connection, string table, string uid)
    {
        string born;
        string? gone;
        string? via;
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT born, gone, via FROM sync_rows WHERE table_name = $table AND uid = $uid";
            command.Parameters.AddWithValue("$table", table);
            command.Parameters.AddWithValue("$uid", uid);
            using var reader = command.ExecuteReader();
            if (!reader.Read())
            {
                return null;
            }

            born = reader.GetString(0);
            gone = reader.IsDBNull(1) ? null : reader.GetString(1);
            via = reader.IsDBNull(2) ? null : reader.GetString(2);
        }

        var record = new MergeRecord { Table = table, Uid = uid, Born = born, Gone = gone, Via = via };
        if (gone is null && ReadHeldWhole(connection, table, uid) is { } whole)
        {
            // A record this PC has no table for (sync/schema.json gives it pc null) is kept whole and passed on as it is.
            whole.Via = via;
            return whole;
        }

        if (gone is not null || Sync.Table(table) is not { Pc: not null } spec)
        {
            return record;
        }

        var row = ReadRow(connection, spec, uid);
        if (row is null)
        {
            // Known but with no row: nothing to show, so it reads as deleted at its last stamp.
            record.Gone = born;
            return record;
        }

        var fields = ReadFields(connection, table, uid);
        foreach (var group in spec.Groups)
        {
            fields.TryGetValue(group.Name, out var stored);
            var value = new JsonObject();
            foreach (var field in group.Fields)
            {
                if (ReadField(connection, spec, field, row, stored.Held) is (true, var node))
                {
                    value[field.Name] = node;
                }
            }

            // A field this version doesn't know is kept in held too, and passed on.
            foreach (var (name, node) in stored.Held ?? [])
            {
                if (group.Fields.All(field => field.Name != name))
                {
                    value[name] = node?.DeepClone();
                }
            }

            record.Groups[group.Name] = new MergeGroup(stored.Stamp ?? born, stored.Base, value);
        }

        // A group this version doesn't know is kept whole in held, and passed on.
        foreach (var (name, stored) in fields.Where(pair => spec.Group(pair.Key) is null))
        {
            record.Groups[name] = new MergeGroup(stored.Stamp ?? born, stored.Base, stored.Held ?? []);
        }

        return record;
    }

    /// <summary>The record sync_held keeps whole because this PC can't show it (waiting for nothing), or null.</summary>
    private static MergeRecord? ReadHeldWhole(SqliteConnection connection, string table, string uid)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT record FROM sync_held WHERE table_name = $table AND uid = $uid AND waiting_for IS NULL";
        command.Parameters.AddWithValue("$table", table);
        command.Parameters.AddWithValue("$uid", uid);
        if (command.ExecuteScalar() is not string text)
        {
            return null;
        }

        var json = JsonNode.Parse(text)!.AsObject();
        json.Remove("via");
        return MergeRecord.From(SyncJson.FromJson(json));
    }

    private static Dictionary<string, object?>? ReadRow(SqliteConnection connection, SyncTableSpec spec, string uid)
    {
        using var command = connection.CreateCommand();
        if (spec.PcUidColumn is { } column)
        {
            command.CommandText = $"SELECT rowid AS sync_rowid, * FROM {spec.Pc} WHERE {column} = $uid";
            command.Parameters.AddWithValue("$uid", uid);
        }
        else
        {
            command.CommandText = $"SELECT rowid AS sync_rowid, * FROM {spec.Pc} WHERE {spec.PcUidFrom} = $key";
            command.Parameters.AddWithValue("$key", uid.StartsWith("pref:", StringComparison.Ordinal) ? uid[5..] : uid);
        }

        using var reader = command.ExecuteReader();
        if (!reader.Read())
        {
            return null;
        }

        var row = new Dictionary<string, object?>(StringComparer.Ordinal);
        for (var i = 0; i < reader.FieldCount; i++)
        {
            row[reader.GetName(i)] = reader.IsDBNull(i) ? null : reader.GetValue(i);
        }

        return row;
    }

    private static Dictionary<string, (string? Stamp, string? Base, JsonObject? Held)> ReadFields(SqliteConnection connection, string table, string uid)
    {
        var fields = new Dictionary<string, (string?, string?, JsonObject?)>(StringComparer.Ordinal);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT grp, stamp, base, held FROM sync_fields WHERE table_name = $table AND uid = $uid";
        command.Parameters.AddWithValue("$table", table);
        command.Parameters.AddWithValue("$uid", uid);
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            fields[reader.GetString(0)] = (reader.GetString(1), reader.IsDBNull(2) ? null : reader.GetString(2),
                reader.IsDBNull(3) ? null : JsonNode.Parse(reader.GetString(3))!.AsObject());
        }

        return fields;
    }

    /// <summary>One field's wire value, or (false, null) when this PC has no value for it to send.</summary>
    private static (bool Present, JsonNode? Value) ReadField(SqliteConnection connection, SyncTableSpec spec, SyncFieldSpec field, Dictionary<string, object?> row, JsonObject? held)
    {
        switch (field.Pc.Kind)
        {
            case SyncPlaceKind.Held:
                return held is not null && held.TryGetPropertyValue(field.Name, out var kept) ? (true, kept?.DeepClone()) : (false, null);
            case SyncPlaceKind.CaptureCreated:
                var created = ScalarText(connection, "SELECT created_at FROM captures WHERE id = $id", row.GetValueOrDefault(field.Pc.Column!));
                return (true, created is null ? null : SyncValues.InstantFromCapture(created));
            case SyncPlaceKind.CaptureAccount:
                return (true, AccountOf(ScalarText(connection, "SELECT text FROM captures WHERE id = $id", row.GetValueOrDefault(field.Pc.Column!))));
            case SyncPlaceKind.TextRef:
                return (true, TextRefToUid(connection, row.GetValueOrDefault(field.Pc.Column!) as string));
            case SyncPlaceKind.Embedded:
                return (true, ReadEmbedded(connection, spec, field, row));
        }

        var raw = row.GetValueOrDefault(field.Pc.Column!);
        if (field.IsReference)
        {
            if (raw is null)
            {
                return (true, null);
            }

            foreach (var target in field.TargetTables(name => row.GetValueOrDefault(spec.FindField(name)?.Field.Pc.Column ?? name) as string))
            {
                if (UidOfId(connection, target, raw) is { } uid)
                {
                    return (true, uid);
                }
            }

            return (true, null);
        }

        // A note's body is its capture's text until it's edited, as the Notes page reads it.
        if (spec.Name == "items" && field.Name == "body" && raw is null && row.GetValueOrDefault("kind") as string == "Note")
        {
            raw = ScalarText(connection, "SELECT text FROM captures WHERE id = $id", row.GetValueOrDefault("capture_id"));
        }

        return (true, SyncValues.ToWire(field.Type, raw));
    }

    private static JsonNode? ReadEmbedded(SqliteConnection connection, SyncTableSpec spec, SyncFieldSpec field, Dictionary<string, object?> row)
    {
        var child = spec.Embedded.First(embedded => embedded.Name == field.Embedded);
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT {string.Join(", ", child.Element.Select(element => element.Pc.Column ?? element.Name))} FROM {child.Name} WHERE {child.PcParentKey} = $id";
        command.Parameters.AddWithValue("$id", row["id"]);
        using var reader = command.ExecuteReader();
        var list = new List<JsonObject>();
        while (reader.Read())
        {
            var element = new JsonObject();
            for (var i = 0; i < child.Element.Count; i++)
            {
                element[child.Element[i].Name] = SyncValues.ToWire(child.Element[i].Type, reader.IsDBNull(i) ? null : reader.GetValue(i));
            }

            list.Add(element);
        }

        if (child.Single)
        {
            return list.FirstOrDefault();
        }

        return SyncValues.SortReminders(list);
    }

    /// <summary>The budget account a capture's text names, after "Imported: ", or null for anything else.</summary>
    private static string? AccountOf(string? captureText) =>
        captureText is not null && captureText.StartsWith(Budget.SpendingRow.ImportedPrefix, StringComparison.Ordinal)
            ? captureText[Budget.SpendingRow.ImportedPrefix.Length..]
            : null;

    private static string? ScalarText(SqliteConnection connection, string sql, object? id)
    {
        if (id is null)
        {
            return null;
        }

        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteScalar() as string;
    }

    private static string? UidOfId(SqliteConnection connection, string table, object id) =>
        ScalarText(connection, $"SELECT uid FROM {Sync.Table(table)?.Pc ?? table} WHERE id = $id", id);

    private static long? IdOfUid(SqliteConnection connection, string table, string uid)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT id FROM {Sync.Table(table)?.Pc ?? table} WHERE uid = $uid";
        command.Parameters.AddWithValue("$uid", uid);
        return command.ExecuteScalar() is long id ? id : null;
    }

    private static string? TextRefToUid(SqliteConnection connection, string? text)
    {
        if (!Capture.ItemRef.TryParse(text, out var source, out var id))
        {
            return null;
        }

        return UidOfId(connection, source == Capture.ItemSource.Calendar ? "calendar_events" : "items", id);
    }

    private static string? UidToTextRef(SqliteConnection connection, string uid)
    {
        if (IdOfUid(connection, "items", uid) is { } item)
        {
            return Capture.ItemRef.Format(Capture.ItemSource.Capture, item);
        }

        return IdOfUid(connection, "calendar_events", uid) is { } feed ? Capture.ItemRef.Format(Capture.ItemSource.Calendar, feed) : null;
    }

    /// <summary>Uids whose field may equal the value. Asked by the merge, which checks what it gets.</summary>
    internal static IEnumerable<string> FindSyncUids(SqliteConnection connection, string table, string field, string value, bool noCase)
    {
        var spec = Sync.Table(table);
        if (spec?.Pc is null)
        {
            return [];
        }

        var found = spec.FindField(field)?.Field;
        var uid = UidOf(spec, "t");
        var collate = noCase ? " COLLATE NOCASE" : "";
        string where;
        if (found is null)
        {
            where = "1";
        }
        else if (found.Pc.Kind == SyncPlaceKind.TextRef)
        {
            where = $"t.{found.Pc.Column} IN ('item:' || (SELECT id FROM items WHERE uid = $v), 'feed:' || (SELECT id FROM calendar_events WHERE uid = $v))";
        }
        else if (found.Pc.Kind != SyncPlaceKind.Column)
        {
            where = "1";
        }
        else if (found.IsReference)
        {
            var targets = found.RefByField is { } by
                ? found.RefBy.Select(pair => $"(t.{spec.FindField(by)!.Value.Field.Pc.Column} = '{pair.Key}' AND t.{found.Pc.Column} IN (SELECT id FROM {Sync.Table(pair.Value)!.Pc} WHERE uid = $v))")
                : found.Refs.Select(target => $"t.{found.Pc.Column} IN (SELECT id FROM {Sync.Table(target)!.Pc} WHERE uid = $v)");
            where = string.Join(" OR ", targets);
        }
        else
        {
            where = $"t.{found.Pc.Column} = $v{collate}";
        }

        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT {uid} FROM {spec.Pc} t WHERE {Guard(spec, "t")} AND ({where})";
        command.Parameters.AddWithValue("$v", value);
        var uids = new List<string>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            uids.Add(reader.GetString(0));
        }

        return uids;
    }

    internal static List<HeldRecord> ReadSyncHeld(SqliteConnection connection)
    {
        var held = new List<HeldRecord>();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT table_name, uid, waiting_for, record FROM sync_held ORDER BY table_name, uid";
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            var json = JsonNode.Parse(reader.GetString(3))!.AsObject();
            var via = json["via"]?.GetValue<string>();
            json.Remove("via");
            held.Add(new HeldRecord(reader.GetString(0), reader.GetString(1), reader.IsDBNull(2) ? null : reader.GetString(2), SyncJson.FromJson(json), via));
        }

        return held;
    }

    /// <summary>The merge's view of this PC: its records, lookups by field, and sync_held.</summary>
    internal sealed class PcMergeSource(SqliteConnection connection) : IMergeSource
    {
        public MergeRecord? Get(string table, string uid) => ReadSyncRecord(connection, table, uid);

        public IEnumerable<string> Find(string table, string field, string value, bool noCase) => FindSyncUids(connection, table, field, value, noCase);

        public IReadOnlyList<HeldRecord> Held() => ReadSyncHeld(connection);

        public (int Records, long Bytes) HeldWholeSize()
        {
            using var command = connection.CreateCommand();
            command.CommandText = "SELECT COUNT(*), COALESCE(SUM(LENGTH(record)), 0) FROM sync_held WHERE waiting_for IS NULL";
            using var reader = command.ExecuteReader();
            reader.Read();
            return ((int)reader.GetInt64(0), reader.GetInt64(1));
        }
    }

    // ---- Writing ----

    /// <summary>
    /// Writes a merge's outcome in the caller's write, with the triggers quiet: rows in parent order, references once
    /// everything is in, deletes children first, then sync_rows, sync_fields, sync_held and the clock.
    /// One record this PC can't write never stops the rest (docs/design/sync-design.md 2.6): the write goes back to before it,
    /// and that record, with anything that points at it, waits in sync_held with its stamps and is tried again after
    /// each merge. One with a value that can't be read is skipped. Each is logged by table and uid only.
    /// </summary>
    /// <returns>table/uid of each record left out, with what it waits for, or null when it was skipped.</returns>
    internal static Dictionary<string, string?> ApplySyncOutcome(SqliteConnection connection, MergeOutcome outcome, TimeZoneInfo zone, Action<string>? log = null)
    {
        var left = new Dictionary<string, string?>(StringComparer.Ordinal);
        while (true)
        {
            RunSql(connection, "SAVEPOINT sync_apply");
            try
            {
                ApplyOnce(connection, outcome, zone, left);
                RunSql(connection, "RELEASE sync_apply");
                return left;
            }
            catch (SyncWriteFailed failed) when (!left.ContainsKey(failed.Key))
            {
                // Every pass leaves out one more record, so this ends.
                RunSql(connection, "ROLLBACK TO sync_apply; RELEASE sync_apply");
                left[failed.Key] = failed.WaitingFor;
                var slash = failed.Key.IndexOf('/', StringComparison.Ordinal);
                var named = SyncValues.ForLog(failed.Key[..slash], failed.Key[(slash + 1)..]);
                log?.Invoke(failed.WaitingFor is null
                    ? $"Sync skipped a record from another device ({named}), since it has {failed.Why}."
                    : $"Sync couldn't write a record from another device here yet ({named}, {failed.Why}), so it waits and is tried again after each merge.");
            }
        }
    }

    /// <summary>A record this PC couldn't write: what it waits for (null when it's skipped), and why, without its values.</summary>
    private sealed class SyncWriteFailed(string key, string? waitingFor, string why) : Exception(why)
    {
        public string Key { get; } = key;
        public string? WaitingFor { get; } = waitingFor;
        public string Why { get; } = why;
    }

    /// <summary>Runs one record's write, turning a failure that's about that record into <see cref="SyncWriteFailed"/>.</summary>
    private static void Guarded(string key, Action write)
    {
        try
        {
            write();
        }
        catch (SqliteException exception) when (exception.SqliteErrorCode is 19 or 20)
        {
            // A constraint or a type this table won't take: the record may fit once more of it, or its parent, comes.
            throw new SyncWriteFailed(key, SyncWriteWaiting + exception.SqliteErrorCode, $"SQLite error {exception.SqliteErrorCode}");
        }
        catch (Exception exception) when (exception is FormatException or InvalidOperationException or ArgumentException or OverflowException
            or KeyNotFoundException or System.Text.Json.JsonException)
        {
            throw new SyncWriteFailed(key, null, "a value that can't be read");
        }
    }

    /// <summary>sync_held's waiting_for for a record this PC couldn't write: write:&lt;SQLite error code&gt;.</summary>
    internal const string SyncWriteWaiting = "write:";

    private static void ApplyOnce(SqliteConnection connection, MergeOutcome outcome, TimeZoneInfo zone, Dictionary<string, string?> left)
    {
        RunSql(connection, "UPDATE sync_clock SET applying = 1");
        var all = outcome.After
            .Where(pair => pair.Value is not null)
            .Select(pair => (Key: pair.Key, After: pair.Value!, Before: outcome.Before.GetValueOrDefault(pair.Key)))
            .OrderBy(change => Sync.Order(change.After.Table))
            .ThenBy(change => change.After.Uid, StringComparer.Ordinal)
            .ToList();
        var decided = outcome.Written.ToHashSet(StringComparer.Ordinal);
        LeaveOutChildren(all.Where(change => decided.Contains(change.Key)).Select(change => change.After).ToList(), left);

        // A record kept whole until now that can't be written after all stays whole, with what the merge made of it,
        // and is still passed on. Were it left waiting it would read as deleted, since the change log knows it.
        var whole = left.Keys.Where(outcome.TakenIn.Contains).ToHashSet(StringComparer.Ordinal);
        var written = decided.Where(key => !whole.Contains(key)).ToHashSet(StringComparer.Ordinal);
        var changes = all.Where(change => !left.ContainsKey(change.Key) || whole.Contains(change.Key)).ToList();

        // Rows on their way out give up their key first, so a joined record can take its name.
        foreach (var (key, after, before) in changes.Where(change => written.Contains(change.Key) && !change.After.Live))
        {
            Guarded(key, () => ParkKey(connection, after.Table, after.Uid));
        }

        // So does a row that stays but changes its key, whichever of the two is written first: a list renamed to the name
        // a deleted one had moves that one's name aside in the same merge.
        foreach (var (key, after, before) in changes.Where(change => written.Contains(change.Key) && KeyChanged(change.Before, change.After)))
        {
            Guarded(key, () => ParkKey(connection, after.Table, after.Uid));
        }

        var unresolved = new List<(MergeRecord Record, SyncFieldSpec Field)>();
        foreach (var (key, after, before) in changes.Where(change => written.Contains(change.Key) && change.After.Live))
        {
            Guarded(key, () => WriteRow(connection, after, zone, unresolved));
        }

        foreach (var (record, field) in unresolved)
        {
            Guarded(record.Key, () => WriteReference(connection, record, field));
        }

        foreach (var (key, after, before) in changes.Where(change => written.Contains(change.Key) && !change.After.Live).Reverse())
        {
            Guarded(key, () => DeleteRow(connection, after));
        }

        var clock = ReadSyncClock(connection);
        var seq = clock.Seq;
        foreach (var (key, after, before) in changes)
        {
            // One taken in from sync_held gets its groups' stamps and held values written, which sync_held kept until now.
            var contentChanged = !after.SameAs(before);
            var takenIn = outcome.TakenIn.Contains(key) && !whole.Contains(key);
            if (!contentChanged && after.Via == before?.Via && !takenIn)
            {
                continue;
            }

            if (contentChanged)
            {
                seq++;
            }

            WriteSyncState(connection, after, contentChanged ? seq : null, takenIn);
        }

        foreach (var key in outcome.HeldRemoved.Where(key => !whole.Contains(key)))
        {
            var slash = key.IndexOf('/', StringComparison.Ordinal);
            using var remove = connection.CreateCommand();
            remove.CommandText = "DELETE FROM sync_held WHERE table_name = $table AND uid = $uid";
            remove.Parameters.AddWithValue("$table", key[..slash]);
            remove.Parameters.AddWithValue("$uid", key[(slash + 1)..]);
            remove.ExecuteNonQuery();
        }

        // A record left out keeps the merge's result, stamps and all, so a later copy still wins or loses by them.
        var waiting = all.Where(change => left.GetValueOrDefault(change.Key) is not null || whole.Contains(change.Key))
            .Select(change => whole.Contains(change.Key)
                ? new HeldRecord(change.After.Table, change.After.Uid, null, change.After.ToRecord())
                : new HeldRecord(change.After.Table, change.After.Uid, left[change.Key], change.After.ToRecord(), change.After.Via ?? change.Before?.Via));
        foreach (var held in outcome.HeldPut.Values.Where(held => !left.ContainsKey(held.Key)).Concat(waiting))
        {
            var json = SyncJson.ToJson(held.Record);
            if (held.Via is not null)
            {
                json["via"] = held.Via;
            }

            using var put = connection.CreateCommand();
            put.CommandText = "INSERT OR REPLACE INTO sync_held (table_name, uid, record, waiting_for) VALUES ($table, $uid, $record, $waiting)";
            put.Parameters.AddWithValue("$table", held.Table);
            put.Parameters.AddWithValue("$uid", held.Uid);
            put.Parameters.AddWithValue("$record", json.ToJsonString());
            put.Parameters.AddWithValue("$waiting", (object?)held.WaitingFor ?? DBNull.Value);
            put.ExecuteNonQuery();
        }

        using (var save = connection.CreateCommand())
        {
            save.CommandText = "UPDATE sync_clock SET wall = $wall, counter = $counter, seq = $seq, applying = 0";
            var wall = Math.Max(outcome.Clock.Wall, clock.Clock.Wall);
            save.Parameters.AddWithValue("$wall", wall);
            save.Parameters.AddWithValue("$counter", wall == outcome.Clock.Wall ? outcome.Clock.Counter : clock.Clock.Counter);
            save.Parameters.AddWithValue("$seq", seq);
            save.ExecuteNonQuery();
        }
    }

    /// <summary>
    /// Live records that point at a record left out are left out too, waiting for it, so none is written with its
    /// link lost. A record that points at one that does, in turn, waits as well.
    /// </summary>
    private static void LeaveOutChildren(List<MergeRecord> records, Dictionary<string, string?> left)
    {
        var changed = left.Count > 0;
        while (changed)
        {
            changed = false;
            foreach (var record in records.Where(record => record.Live && !left.ContainsKey(record.Key)))
            {
                var spec = Sync.Table(record.Table)!;
                foreach (var (_, field) in spec.AllFields().Where(pair => pair.Field.IsReference && pair.Field.Name != "undoes"))
                {
                    if (record.Text(field.Name) is { } target
                        && field.TargetTables(name => record.Text(name) ?? DefaultText(record.Table, name)).Any(table => left.ContainsKey(SyncMerger.KeyOf(table, target))))
                    {
                        left[record.Key] = target;
                        changed = true;
                        break;
                    }
                }
            }
        }
    }

    /// <summary>
    /// sync_rows and sync_fields for one record. A null change number keeps the one it has, and then sync_fields is
    /// left alone unless <paramref name="fields"/> asks for it.
    /// </summary>
    private static void WriteSyncState(SqliteConnection connection, MergeRecord record, long? seq, bool fields = false)
    {
        using (var row = connection.CreateCommand())
        {
            row.CommandText = seq is null
                ? "UPDATE sync_rows SET via = $via WHERE table_name = $table AND uid = $uid"
                : "INSERT OR REPLACE INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ($table, $uid, $born, $hlc, $gone, $seq, $via)";
            row.Parameters.AddWithValue("$table", record.Table);
            row.Parameters.AddWithValue("$uid", record.Uid);
            row.Parameters.AddWithValue("$born", record.Born);
            row.Parameters.AddWithValue("$hlc", record.Hlc);
            row.Parameters.AddWithValue("$gone", (object?)record.Gone ?? DBNull.Value);
            row.Parameters.AddWithValue("$seq", seq ?? 0);
            row.Parameters.AddWithValue("$via", (object?)record.Via ?? DBNull.Value);
            row.ExecuteNonQuery();
        }

        if (seq is not null || fields)
        {
            WriteSyncFields(connection, record);
        }
    }

    /// <summary>
    /// sync_fields for one record: each group changed since birth, or with values this PC has no column for. A record
    /// of a table this version doesn't know has none, since sync_held keeps all of it.
    /// </summary>
    private static void WriteSyncFields(SqliteConnection connection, MergeRecord record)
    {
        using (var clear = connection.CreateCommand())
        {
            clear.CommandText = "DELETE FROM sync_fields WHERE table_name = $table AND uid = $uid";
            clear.Parameters.AddWithValue("$table", record.Table);
            clear.Parameters.AddWithValue("$uid", record.Uid);
            clear.ExecuteNonQuery();
        }

        var spec = Sync.Table(record.Table);
        foreach (var (name, group) in record.Live && spec is not null ? record.Groups : [])
        {
            var held = HeldOf(spec?.Group(name), group.Value);
            if (group.Stamp == record.Born && group.Base is null && held is null)
            {
                continue;
            }

            using var field = connection.CreateCommand();
            field.CommandText = "INSERT INTO sync_fields (table_name, uid, grp, stamp, base, held) VALUES ($table, $uid, $grp, $stamp, $base, $held)";
            field.Parameters.AddWithValue("$table", record.Table);
            field.Parameters.AddWithValue("$uid", record.Uid);
            field.Parameters.AddWithValue("$grp", name);
            field.Parameters.AddWithValue("$stamp", group.Stamp);
            field.Parameters.AddWithValue("$base", (object?)group.Base ?? DBNull.Value);
            field.Parameters.AddWithValue("$held", (object?)held?.ToJsonString() ?? DBNull.Value);
            field.ExecuteNonQuery();
        }
    }

    /// <summary>
    /// The group's values this PC has no column for, or null when there are none: a field sync/schema.json gives no
    /// place on the PC, and one this version doesn't know, which a later version sent.
    /// </summary>
    private static JsonObject? HeldOf(SyncGroupSpec? group, JsonObject value)
    {
        if (group is null)
        {
            return value.Count > 0 ? value.DeepClone().AsObject() : null;
        }

        var held = new JsonObject();
        foreach (var (name, node) in value)
        {
            if (group.Fields.FirstOrDefault(field => field.Name == name) is not { Pc.HasPlace: true })
            {
                held[name] = node?.DeepClone();
            }
        }

        return held.Count > 0 ? held : null;
    }

    /// <summary>Inserts or updates a live record's row, its embedded children, and for a new item its capture.</summary>
    private static void WriteRow(SqliteConnection connection, MergeRecord record, TimeZoneInfo zone, List<(MergeRecord, SyncFieldSpec)> unresolved)
    {
        var spec = Sync.Table(record.Table)!;
        var columns = new Dictionary<string, object>(StringComparer.Ordinal);
        var embedded = new List<(SyncEmbeddedSpec Child, JsonNode? Value)>();
        string? createdAt = null;
        (bool Given, string? Name) account = (false, null);
        foreach (var group in spec.Groups)
        {
            if (!record.Groups.TryGetValue(group.Name, out var value))
            {
                continue;
            }

            foreach (var field in group.Fields)
            {
                if (!value.Value.TryGetPropertyValue(field.Name, out var node))
                {
                    continue;
                }

                switch (field.Pc.Kind)
                {
                    case SyncPlaceKind.Column when field.IsReference:
                    case SyncPlaceKind.TextRef:
                        if (node is null)
                        {
                            columns[field.Pc.Column!] = DBNull.Value;
                        }
                        else if (ResolveReference(connection, record, field, node.GetValue<string>()) is { } resolved)
                        {
                            columns[field.Pc.Column!] = resolved;
                        }
                        else if (field.Required)
                        {
                            // A row can't go in without it, so it waits for its parent rather than failing the write.
                            throw new SyncWriteFailed(record.Key, node.GetValue<string>(), "its parent isn't here");
                        }
                        else
                        {
                            unresolved.Add((record, field));
                        }

                        break;
                    case SyncPlaceKind.Column:
                        columns[field.Pc.Column!] = SyncValues.ToDb(field.Type, node);
                        break;
                    case SyncPlaceKind.Embedded:
                        embedded.Add((spec.Embedded.First(child => child.Name == field.Embedded), node));
                        break;
                    case SyncPlaceKind.CaptureCreated:
                        createdAt = node?.GetValue<string>();
                        break;
                    case SyncPlaceKind.CaptureAccount:
                        account = (true, node?.GetValue<string>());
                        break;
                }
            }
        }

        var id = ExistingRowId(connection, spec, record.Uid);
        if (spec.PcUidColumn is null)
        {
            columns[spec.PcUidFrom!] = record.Uid.StartsWith("pref:", StringComparison.Ordinal) ? record.Uid[5..] : record.Uid;
            Upsert(connection, $"INSERT OR REPLACE INTO {spec.Pc}", columns);
            return;
        }

        if (id is null)
        {
            columns[spec.PcUidColumn] = record.Uid;
            if (spec.Name == "items")
            {
                columns["capture_id"] = MakeCapture(connection, record, createdAt, account.Name, zone);
            }

            if (spec.Pc == "calendar_events")
            {
                columns["id"] = TakeEventId(connection);
            }

            foreach (var (group, field) in spec.AllFields().Where(pair => pair.Field.Pc.Kind == SyncPlaceKind.Column && pair.Field.HasDefault))
            {
                columns.TryAdd(field.Pc.Column!, SyncValues.ToDb(field.Type, field.Default));
            }

            id = Upsert(connection, $"INSERT INTO {spec.Pc}", columns);
        }
        else
        {
            if (columns.Count > 0)
            {
                using var update = connection.CreateCommand();
                update.CommandText = $"UPDATE {spec.Pc} SET {string.Join(", ", columns.Keys.Select((column, i) => $"{column} = $p{i}"))} WHERE rowid = $rowid";
                var i = 0;
                foreach (var value in columns.Values)
                {
                    update.Parameters.AddWithValue($"$p{i++}", value);
                }

                update.Parameters.AddWithValue("$rowid", id);
                update.ExecuteNonQuery();
            }

            if (spec.Name == "items" && createdAt is not null && CurrentInstant(connection, id.Value) != createdAt)
            {
                using var made = connection.CreateCommand();
                made.CommandText = "UPDATE captures SET created_at = $at WHERE id = (SELECT capture_id FROM items WHERE rowid = $rowid)";
                made.Parameters.AddWithValue("$at", SyncValues.CaptureFromInstant(createdAt, zone));
                made.Parameters.AddWithValue("$rowid", id);
                made.ExecuteNonQuery();
            }

            if (spec.Name == "items" && account.Given)
            {
                WriteAccount(connection, id.Value, account.Name);
            }
        }

        foreach (var (child, value) in embedded)
        {
            WriteEmbedded(connection, child, id.Value, value);
        }
    }

    private static string? CurrentInstant(SqliteConnection connection, long rowid) =>
        ScalarText(connection, "SELECT created_at FROM captures WHERE id = (SELECT capture_id FROM items WHERE rowid = $id)", rowid) is { } text
            ? SyncValues.InstantFromCapture(text)
            : null;

    private static long? ExistingRowId(SqliteConnection connection, SyncTableSpec spec, string uid)
    {
        using var command = connection.CreateCommand();
        command.CommandText = spec.PcUidColumn is { } column
            ? $"SELECT rowid FROM {spec.Pc} WHERE {column} = $uid"
            : $"SELECT rowid FROM {spec.Pc} WHERE {spec.PcUidFrom} = $uid";
        command.Parameters.AddWithValue("$uid", spec.PcUidColumn is null && uid.StartsWith("pref:", StringComparison.Ordinal) ? uid[5..] : uid);
        return command.ExecuteScalar() is long id ? id : null;
    }

    private static long Upsert(SqliteConnection connection, string insert, Dictionary<string, object> columns)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"{insert} ({string.Join(", ", columns.Keys)}) VALUES ({string.Join(", ", columns.Keys.Select((_, i) => $"$p{i}"))}); SELECT last_insert_rowid()";
        var i = 0;
        foreach (var value in columns.Values)
        {
            command.Parameters.AddWithValue($"$p{i++}", value);
        }

        return (long)command.ExecuteScalar()!;
    }

    /// <summary>
    /// An item from another device gets a capture made here, already sorted, with origin Sync. A purchase read from a
    /// budget account gets "Imported: &lt;account&gt;" as its text, as an import here would give it.
    /// </summary>
    private static long MakeCapture(SqliteConnection connection, MergeRecord record, string? createdAt, string? account, TimeZoneInfo zone)
    {
        var at = createdAt is not null
            ? SyncValues.CaptureFromInstant(createdAt, zone)
            : SyncValues.CaptureFromUtc(DateTimeOffset.FromUnixTimeMilliseconds(HlcStamp.WallOf(record.Born)).UtcDateTime, zone);
        var text = record.Groups.GetValueOrDefault("text")?.Value;
        var words = account is not null
            ? Budget.SpendingRow.ImportedPrefix + account
            : (record.Text("kind") == "Note" ? text?["body"]?.GetValue<string>() : null) ?? text?["title"]?.GetValue<string>() ?? "";
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO captures (text, created_at, sorted_at, origin) VALUES ($text, $at, $at, 'Sync') RETURNING id";
        command.Parameters.AddWithValue("$text", words);
        command.Parameters.AddWithValue("$at", at);
        return (long)command.ExecuteScalar()!;
    }

    /// <summary>
    /// A purchase's account from another device, kept in its capture's text: "Imported: &lt;account&gt;", or the item's
    /// title once it has none. One import's purchases share a capture, so one whose account moves away from the others
    /// gets a capture of its own, with the same times, and theirs is left as it was.
    /// </summary>
    private static void WriteAccount(SqliteConnection connection, long rowid, string? account)
    {
        var captureId = ScalarObject(connection, "SELECT capture_id FROM items WHERE rowid = $id", rowid);
        if (captureId is null)
        {
            return;
        }

        var current = ScalarText(connection, "SELECT text FROM captures WHERE id = $id", captureId);
        if (AccountOf(current) == account)
        {
            return;
        }

        var text = account is not null
            ? Budget.SpendingRow.ImportedPrefix + account
            : ScalarText(connection, "SELECT title FROM items WHERE rowid = $id", rowid) ?? "";
        if (ScalarObject(connection, "SELECT COUNT(*) FROM items WHERE capture_id = $id", captureId) is long shared && shared > 1)
        {
            using var own = connection.CreateCommand();
            own.CommandText = """
                INSERT INTO captures (text, created_at, sorted_at, origin)
                SELECT $text, created_at, sorted_at, origin FROM captures WHERE id = $capture RETURNING id
                """;
            own.Parameters.AddWithValue("$text", text);
            own.Parameters.AddWithValue("$capture", captureId);
            var ownId = (long)own.ExecuteScalar()!;
            using var move = connection.CreateCommand();
            move.CommandText = "UPDATE items SET capture_id = $capture WHERE rowid = $id";
            move.Parameters.AddWithValue("$capture", ownId);
            move.Parameters.AddWithValue("$id", rowid);
            move.ExecuteNonQuery();
            return;
        }

        using var update = connection.CreateCommand();
        update.CommandText = "UPDATE captures SET text = $text WHERE id = $capture";
        update.Parameters.AddWithValue("$text", text);
        update.Parameters.AddWithValue("$capture", captureId);
        update.ExecuteNonQuery();
    }

    /// <summary>The id or item:/feed: text a uid names here, or null when that row isn't here yet.</summary>
    private static object? ResolveReference(SqliteConnection connection, MergeRecord record, SyncFieldSpec field, string uid)
    {
        if (field.Pc.Kind == SyncPlaceKind.TextRef)
        {
            return UidToTextRef(connection, uid);
        }

        // A field the sender doesn't have, such as the phone's History source, picks the table by its default.
        foreach (var target in field.TargetTables(name => record.Text(name) ?? DefaultText(record.Table, name)))
        {
            if (IdOfUid(connection, target, uid) is { } id)
            {
                return id;
            }
        }

        return null;
    }

    private static string? DefaultText(string table, string field) =>
        Sync.Table(table)?.AllFields().FirstOrDefault(pair => pair.Field.Name == field).Field?.Default is JsonValue value
            && value.TryGetValue<string>(out var text) ? text : null;

    private static void WriteReference(SqliteConnection connection, MergeRecord record, SyncFieldSpec field)
    {
        var spec = Sync.Table(record.Table)!;
        var uid = record.Text(field.Name);
        var resolved = uid is not null ? ResolveReference(connection, record, field, uid) : null;
        if (resolved is null && uid is not null && field.Required)
        {
            throw new SyncWriteFailed(record.Key, uid, "its parent isn't here");
        }

        using var command = connection.CreateCommand();
        command.CommandText = $"UPDATE {spec.Pc} SET {field.Pc.Column} = $value WHERE {spec.PcUidColumn} = $uid";
        command.Parameters.AddWithValue("$value", resolved ?? DBNull.Value);
        command.Parameters.AddWithValue("$uid", record.Uid);
        command.ExecuteNonQuery();
    }

    /// <summary>Replaces a row's embedded children with the list (or object) on the wire.</summary>
    private static void WriteEmbedded(SqliteConnection connection, SyncEmbeddedSpec child, long rowid, JsonNode? value)
    {
        var parentId = rowid;
        object? keep = null;
        if (child.Name == "waiting_on")
        {
            keep = ScalarObject(connection, "SELECT reminder_id FROM waiting_on WHERE item_id = $id", parentId);
        }

        using (var clear = connection.CreateCommand())
        {
            clear.CommandText = $"DELETE FROM {child.Name} WHERE {child.PcParentKey} = $id";
            clear.Parameters.AddWithValue("$id", parentId);
            clear.ExecuteNonQuery();
        }

        var elements = value switch
        {
            JsonArray list => list.OfType<JsonObject>().ToList(),
            JsonObject single => [single],
            _ => [],
        };
        foreach (var element in elements)
        {
            var columns = new Dictionary<string, object>(StringComparer.Ordinal) { [child.PcParentKey!] = parentId };
            foreach (var field in child.Element)
            {
                columns[field.Pc.Column ?? field.Name] = element.TryGetPropertyValue(field.Name, out var node)
                    ? SyncValues.ToDb(field.Type, node)
                    : SyncValues.ToDb(field.Type, field.Default);
            }

            if (keep is not null)
            {
                columns["reminder_id"] = keep;
            }

            Upsert(connection, $"INSERT INTO {child.Name}", columns);
        }
    }

    private static object? ScalarObject(SqliteConnection connection, string sql, object id)
    {
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteScalar() is { } value and not DBNull ? value : null;
    }

    /// <summary>The words a same-name join goes by, such as a list's name, or null for a table joined some other way.</summary>
    private static SyncFieldSpec? KeyField(SyncTableSpec spec) =>
        spec.Joins[0].Key.Select(name => spec.FindField(name)!.Value.Field).FirstOrDefault(field => !field.IsReference && field.Pc.Kind == SyncPlaceKind.Column);

    private static bool KeyChanged(MergeRecord? before, MergeRecord after) =>
        before is { Live: true } && after.Live && Sync.Table(after.Table) is { Joins.Count: > 0, PcUidColumn: not null } spec && KeyField(spec) is { } key
        && before.Text(key.Name) is { } was && after.Text(key.Name) is { } now && was != now;

    /// <summary>A row gives up the key a same-name join keeps, so another can take it: one about to go, or about to get a new key.</summary>
    private static void ParkKey(SqliteConnection connection, string table, string uid)
    {
        if (Sync.Table(table) is not { Joins.Count: > 0, PcUidColumn: { } column } spec)
        {
            return;
        }

        var key = KeyField(spec);
        if (key is null)
        {
            return;
        }

        using var command = connection.CreateCommand();
        command.CommandText = $"UPDATE {spec.Pc} SET {key.Pc.Column} = {key.Pc.Column} || char(1) || {column} WHERE {column} = $uid";
        command.Parameters.AddWithValue("$uid", uid);
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Takes a deleted record's row out, its embedded children first. A row something on this PC alone still points
    /// at (a note's sources, say) stays, canceled where it can be, and reads as deleted all the same.
    /// </summary>
    private static void DeleteRow(SqliteConnection connection, MergeRecord record)
    {
        var table = record.Table;
        var spec = Sync.Table(table)!;
        if (ExistingRowId(connection, spec, record.Uid) is not { } rowid || (table == "items" && KeepImported(connection, rowid, record)))
        {
            return;
        }

        RunSql(connection, "SAVEPOINT sync_delete");
        try
        {
            foreach (var child in spec.Embedded.Where(child => child.PcParentKey is not null))
            {
                using var children = connection.CreateCommand();
                children.CommandText = $"DELETE FROM {child.Name} WHERE {child.PcParentKey} = (SELECT id FROM {spec.Pc} WHERE rowid = $rowid)";
                children.Parameters.AddWithValue("$rowid", rowid);
                children.ExecuteNonQuery();
            }

            if (table == "note_folders")
            {
                using var up = connection.CreateCommand();
                // A note deleted here can still be filed in it, and a later folder may get the same id.
                up.CommandText = """
                    UPDATE note_folders SET parent_id = NULL WHERE parent_id = (SELECT id FROM note_folders WHERE rowid = $rowid);
                    UPDATE items SET folder_id = NULL WHERE folder_id = (SELECT id FROM note_folders WHERE rowid = $rowid);
                    """;
                up.Parameters.AddWithValue("$rowid", rowid);
                up.ExecuteNonQuery();
            }

            using var delete = connection.CreateCommand();
            delete.CommandText = $"DELETE FROM {spec.Pc} WHERE rowid = $rowid";
            delete.Parameters.AddWithValue("$rowid", rowid);
            delete.ExecuteNonQuery();
            RunSql(connection, "RELEASE sync_delete");
        }
        catch (SqliteException exception) when (exception.SqliteErrorCode == 19)
        {
            RunSql(connection, "ROLLBACK TO sync_delete; RELEASE sync_delete");
            if (table == "items")
            {
                using var cancel = connection.CreateCommand();
                cancel.CommandText = "UPDATE items SET canceled = 1 WHERE rowid = $rowid";
                cancel.Parameters.AddWithValue("$rowid", rowid);
                cancel.ExecuteNonQuery();
            }
        }
    }

    /// <summary>
    /// A purchase from a bank or a file that someone deleted stays here canceled when its record goes, so its import key
    /// is still known and the next bank sync or file that lists it doesn't add it again. Deleting one cancels it first,
    /// on every device. One that wasn't canceled went because a restored backup never had it, which nobody asked for, so
    /// it goes with its key and the bank or the file can bring it back. One that went because the same purchase was
    /// joined into another row goes too, since that row has the key. Returns whether it stays.
    /// </summary>
    private static bool KeepImported(SqliteConnection connection, long rowid, MergeRecord record)
    {
        if (record.Gone is not { } gone || gone.EndsWith($"-{HlcStamp.Derived}", StringComparison.Ordinal))
        {
            return false;
        }

        // On its way out it moved its key aside, with char(1) and its uid after it (ParkKey).
        using var keep = connection.CreateCommand();
        keep.CommandText = """
            UPDATE items SET import_key = p.key
            FROM (SELECT CASE WHEN instr(import_key, char(1)) > 0 THEN substr(import_key, 1, instr(import_key, char(1)) - 1) ELSE import_key END AS key
                  FROM items WHERE rowid = $rowid AND kind = 'Expense' AND canceled = 1 AND import_key IS NOT NULL) p
            WHERE items.rowid = $rowid AND NOT EXISTS (SELECT 1 FROM items other WHERE other.import_key = p.key AND other.rowid <> $rowid)
            """;
        keep.Parameters.AddWithValue("$rowid", rowid);
        return keep.ExecuteNonQuery() > 0;
    }

    // ---- The feed ----

    /// <summary>Every record this PC knows, sorted by table then uid.</summary>
    internal static List<MergeRecord> ReadAllSyncRecords(SqliteConnection connection)
    {
        var keys = new List<(string, string)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT table_name, uid FROM sync_rows ORDER BY table_name, uid";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                keys.Add((reader.GetString(0), reader.GetString(1)));
            }
        }

        return keys.Select(key => ReadSyncRecord(connection, key.Item1, key.Item2)!).ToList();
    }

    /// <summary>
    /// Changes after a cursor, in change order, leaving out what came from the peer and hasn't changed since. A page
    /// can go past <paramref name="maxRecords"/> and <paramref name="maxBytes"/> to finish a change number it began.
    /// </summary>
    internal static SyncPage ReadSyncFeed(SqliteConnection connection, string peer, SyncCursor since, int maxRecords, int maxBytes)
    {
        var (_, _, _, epoch) = ReadSyncClock(connection);
        var reset = since.Epoch != epoch;
        var from = reset ? 0 : since.Seq;
        var records = new List<SyncRecord>();
        var through = from;
        var bytes = 0;
        var tooBig = 0;
        var more = false;
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT table_name, uid, seq, via FROM sync_rows WHERE seq > $from ORDER BY seq";
        command.Parameters.AddWithValue("$from", from);
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            // A page never ends inside one change number. The cursor is that number, so the rest of it would never be
            // read: a deleted item's History goes under one number, and half of it would stay on the phone.
            var seq = reader.GetInt64(2);
            if (records.Count >= maxRecords && seq != through)
            {
                more = true;
                break;
            }

            if (!reader.IsDBNull(3) && reader.GetString(3) == peer)
            {
                through = seq;
                continue;
            }

            // A preference an older version took in from a phone isn't passed on.
            if (!Sync.Syncs(reader.GetString(0), reader.GetString(1)))
            {
                through = seq;
                continue;
            }

            if (ReadSyncRecord(connection, reader.GetString(0), reader.GetString(1)) is not { } record)
            {
                through = seq;
                continue;
            }

            var wire = record.ToRecord();
            var size = System.Text.Encoding.UTF8.GetByteCount(SyncJson.ToJson(wire).ToJsonString());

            // One record that's more than a message can carry, such as a note of many megabytes, can never be sent.
            // It's passed over, so it doesn't hold back every change after it for good, and goes once it's smaller:
            // changing it gives it a new change number.
            if (size > MaxRecordBytes)
            {
                tooBig++;
                through = seq;
                continue;
            }

            if (records.Count > 0 && bytes + size > maxBytes && seq != through)
            {
                more = true;
                break;
            }

            records.Add(wire);
            bytes += size;
            through = seq;
        }

        return new SyncPage(records, through, more, reset) { TooBig = tooBig };
    }

    /// <summary>The most one record's JSON can be and still fit a message (SyncFrames.MaxBytes), with room for the rest of the message.</summary>
    internal const int MaxRecordBytes = Waypoint.Core.Sync.Net.SyncFrames.MaxBytes - 4096;
}
