using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Data;

/// <summary>
/// Records to and from the PC's own rows (docs/sync-design.md 1.2 to 1.4): references sent as uids, reminders inside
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

            record.Groups[group.Name] = new MergeGroup(stored.Stamp ?? born, stored.Base, value);
        }

        // A group this version doesn't know is kept whole in held, and passed on.
        foreach (var (name, stored) in fields.Where(pair => spec.Group(pair.Key) is null))
        {
            record.Groups[name] = new MergeGroup(stored.Stamp ?? born, stored.Base, stored.Held ?? []);
        }

        return record;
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
    }

    // ---- Writing ----

    /// <summary>
    /// Writes a merge's outcome in the caller's write, with the triggers quiet: rows in parent order, references once
    /// everything is in, deletes children first, then sync_rows, sync_fields, sync_held and the clock.
    /// </summary>
    internal static void ApplySyncOutcome(SqliteConnection connection, MergeOutcome outcome, TimeZoneInfo zone)
    {
        RunSql(connection, "UPDATE sync_clock SET applying = 1");
        var written = outcome.Written.ToHashSet(StringComparer.Ordinal);
        var changes = outcome.After
            .Where(pair => pair.Value is not null)
            .Select(pair => (Key: pair.Key, After: pair.Value!, Before: outcome.Before.GetValueOrDefault(pair.Key)))
            .OrderBy(change => Sync.Order(change.After.Table))
            .ThenBy(change => change.After.Uid, StringComparer.Ordinal)
            .ToList();

        // Rows on their way out give up their key first, so a joined record can take its name.
        foreach (var (key, after, before) in changes.Where(change => written.Contains(change.Key) && !change.After.Live))
        {
            ParkKey(connection, after.Table, after.Uid);
        }

        var unresolved = new List<(MergeRecord Record, SyncFieldSpec Field)>();
        foreach (var (key, after, before) in changes.Where(change => written.Contains(change.Key) && change.After.Live))
        {
            WriteRow(connection, after, zone, unresolved);
        }

        foreach (var (record, field) in unresolved)
        {
            WriteReference(connection, record, field);
        }

        foreach (var (key, after, before) in changes.Where(change => written.Contains(change.Key) && !change.After.Live).Reverse())
        {
            DeleteRow(connection, after.Table, after.Uid);
        }

        var clock = ReadSyncClock(connection);
        var seq = clock.Seq;
        foreach (var (key, after, before) in changes)
        {
            var contentChanged = !after.SameAs(before);
            if (!contentChanged && after.Via == before?.Via)
            {
                continue;
            }

            if (contentChanged)
            {
                seq++;
            }

            WriteSyncState(connection, after, contentChanged ? seq : null);
        }

        foreach (var key in outcome.HeldRemoved)
        {
            var slash = key.IndexOf('/', StringComparison.Ordinal);
            using var remove = connection.CreateCommand();
            remove.CommandText = "DELETE FROM sync_held WHERE table_name = $table AND uid = $uid";
            remove.Parameters.AddWithValue("$table", key[..slash]);
            remove.Parameters.AddWithValue("$uid", key[(slash + 1)..]);
            remove.ExecuteNonQuery();
        }

        foreach (var held in outcome.HeldPut.Values)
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

    /// <summary>sync_rows and sync_fields for one record. A null change number keeps the one it has.</summary>
    private static void WriteSyncState(SqliteConnection connection, MergeRecord record, long? seq)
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

        if (seq is null)
        {
            return;
        }

        using (var clear = connection.CreateCommand())
        {
            clear.CommandText = "DELETE FROM sync_fields WHERE table_name = $table AND uid = $uid";
            clear.Parameters.AddWithValue("$table", record.Table);
            clear.Parameters.AddWithValue("$uid", record.Uid);
            clear.ExecuteNonQuery();
        }

        var spec = Sync.Table(record.Table);
        foreach (var (name, group) in record.Live ? record.Groups : [])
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

    /// <summary>The group's values this PC has no column for, or null when there are none.</summary>
    private static JsonObject? HeldOf(SyncGroupSpec? group, JsonObject value)
    {
        if (group is null)
        {
            return value.Count > 0 ? value.DeepClone().AsObject() : null;
        }

        var held = new JsonObject();
        foreach (var field in group.Fields.Where(field => field.Pc.Kind == SyncPlaceKind.Held))
        {
            if (value.TryGetPropertyValue(field.Name, out var node))
            {
                held[field.Name] = node?.DeepClone();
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
                columns["capture_id"] = MakeCapture(connection, record, createdAt, zone);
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

    /// <summary>An item from another device gets a capture made here, already sorted, with origin Sync.</summary>
    private static long MakeCapture(SqliteConnection connection, MergeRecord record, string? createdAt, TimeZoneInfo zone)
    {
        var at = createdAt is not null
            ? SyncValues.CaptureFromInstant(createdAt, zone)
            : SyncValues.CaptureFromUtc(DateTimeOffset.FromUnixTimeMilliseconds(HlcStamp.WallOf(record.Born)).UtcDateTime, zone);
        var text = record.Groups.GetValueOrDefault("text")?.Value;
        var words = (record.Text("kind") == "Note" ? text?["body"]?.GetValue<string>() : null) ?? text?["title"]?.GetValue<string>() ?? "";
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO captures (text, created_at, sorted_at, origin) VALUES ($text, $at, $at, 'Sync') RETURNING id";
        command.Parameters.AddWithValue("$text", words);
        command.Parameters.AddWithValue("$at", at);
        return (long)command.ExecuteScalar()!;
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
        var resolved = record.Text(field.Name) is { } uid ? ResolveReference(connection, record, field, uid) : null;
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

    /// <summary>A row about to go gives up the key a same-name join keeps, so the joined record can take it.</summary>
    private static void ParkKey(SqliteConnection connection, string table, string uid)
    {
        if (Sync.Table(table) is not { Joins.Count: > 0, PcUidColumn: { } column } spec)
        {
            return;
        }

        var key = spec.Joins[0].Key.Select(name => spec.FindField(name)!.Value.Field).FirstOrDefault(field => !field.IsReference && field.Pc.Kind == SyncPlaceKind.Column);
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
    private static void DeleteRow(SqliteConnection connection, string table, string uid)
    {
        var spec = Sync.Table(table)!;
        if (ExistingRowId(connection, spec, uid) is not { } rowid)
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
                up.CommandText = "UPDATE note_folders SET parent_id = NULL WHERE parent_id = (SELECT id FROM note_folders WHERE rowid = $rowid)";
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

    /// <summary>Changes after a cursor, in change order, leaving out what came from the peer and hasn't changed since.</summary>
    internal static SyncPage ReadSyncFeed(SqliteConnection connection, string peer, SyncCursor since, int maxRecords, int maxBytes)
    {
        var (_, _, _, epoch) = ReadSyncClock(connection);
        var reset = since.Epoch != epoch;
        var from = reset ? 0 : since.Seq;
        var records = new List<SyncRecord>();
        var through = from;
        var bytes = 0;
        var more = false;
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT table_name, uid, seq, via FROM sync_rows WHERE seq > $from ORDER BY seq";
        command.Parameters.AddWithValue("$from", from);
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (records.Count >= maxRecords)
            {
                more = true;
                break;
            }

            var seq = reader.GetInt64(2);
            if (!reader.IsDBNull(3) && reader.GetString(3) == peer)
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
            if (records.Count > 0 && bytes + size > maxBytes)
            {
                more = true;
                break;
            }

            records.Add(wire);
            bytes += size;
            through = seq;
        }

        return new SyncPage(records, through, more, reset);
    }
}
