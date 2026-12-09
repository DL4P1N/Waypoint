using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// sync/vectors/wire on the PC: single values both ways, and rows as the PC's database holds them read as records
/// (to_record) and records written onto an empty database (from_record), on a real <see cref="WaypointDatabase"/>.
/// </summary>
internal static class WireVectorChecks
{
    public static void Run(SyncVectorCase vector)
    {
        if (vector.File.EndsWith("values.json", StringComparison.Ordinal))
        {
            Value(vector.Json);
        }
        else if (vector.Json["pc"] is JsonObject pc)
        {
            var records = vector.Json["records"]!.AsArray().Select(node => SyncJson.FromJson(node!.AsObject())).ToList();
            var direction = pc["direction"]!.GetValue<string>();
            if (direction is "both" or "to_record")
            {
                ToRecord(records, pc);
            }

            if (direction is "both" or "from_record")
            {
                FromRecord(records, pc);
            }
        }
    }

    private static void Value(JsonObject c)
    {
        var type = c["type"]!.GetValue<string>();
        var wire = c["wire"];
        if (c["error"]?.GetValue<bool>() == true)
        {
            Assert.False(SyncValues.Valid(type, wire), $"{type} {wire?.ToJsonString()} should be refused.");
            return;
        }

        Assert.True(SyncValues.Valid(type, wire), $"{type} {wire?.ToJsonString()} should be taken.");
        if (type == "instant")
        {
            var capture = c["pc_capture"]!.GetValue<string>();
            Assert.Equal(wire!.GetValue<string>(), SyncValues.InstantFromCapture(capture));
            Assert.Equal(capture, SyncValues.CaptureFromInstant(wire.GetValue<string>(), PcMergeVectorChecks.Zone));
        }
        else if (type == "history_reminders")
        {
            var pc = c["pc"]?.GetValue<string>();
            Assert.True(JsonNode.DeepEquals(wire, SyncValues.HistoryRemindersToWire(pc)));
            Assert.Equal(pc, SyncValues.HistoryRemindersToDb(wire as JsonArray));
        }
        else if (c.ContainsKey("db"))
        {
            var db = c["db"] is JsonValue value ? (object?)(value.TryGetValue<long>(out var number) ? number : value.GetValue<string>()) : null;
            Assert.True(JsonNode.DeepEquals(wire, SyncValues.ToWire(type, db)));
            Assert.Equal(db ?? DBNull.Value, SyncValues.ToDb(type, wire));
        }
    }

    /// <summary>The rows and sync state, put straight into the database, read as exactly these records.</summary>
    private static void ToRecord(List<SyncRecord> records, JsonObject pc)
    {
        using var place = new TempDatabase();
        place.Database.TurnSyncOn("3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b", DateTimeOffset.UtcNow);
        using (var connection = Raw(place))
        {
            Sql(connection, "UPDATE sync_clock SET applying = 1");
            foreach (var table in Order(pc["rows"]!.AsObject()))
            {
                // A synced table's rows given without their uid take them from the sync state, in order.
                var uids = new Queue<string>(pc["sync"]!.AsObject().Select(pair => Split(pair.Key)).Where(key => key.Table == table).Select(key => key.Uid));
                foreach (var row in pc["rows"]![table]!.AsArray().Select(node => node!.AsObject().DeepClone().AsObject()))
                {
                    if (!row.ContainsKey("uid") && SyncSchema.Shared.Table(table) is { PcUidColumn: "uid" } && uids.Count > 0)
                    {
                        row["uid"] = uids.Dequeue();
                    }

                    using var insert = connection.CreateCommand();
                    insert.CommandText = $"INSERT INTO {table} ({string.Join(", ", row.Select(pair => pair.Key))}) VALUES ({string.Join(", ", row.Select((_, i) => $"$p{i}"))})";
                    var i = 0;
                    foreach (var (_, value) in row)
                    {
                        insert.Parameters.AddWithValue($"$p{i++}", Db(value));
                    }

                    insert.ExecuteNonQuery();
                }
            }

            foreach (var (key, state) in pc["sync"]!.AsObject())
            {
                var (table, uid) = Split(key);
                var stamps = new List<string> { state!["born"]!.GetValue<string>() };
                if (state["gone"]?.GetValue<string>() is { } gone)
                {
                    stamps.Add(gone);
                }

                foreach (var (grp, field) in state["fields"]!.AsObject())
                {
                    stamps.Add(field!["stamp"]!.GetValue<string>());
                    Sql(connection, "INSERT INTO sync_fields (table_name, uid, grp, stamp, base, held) VALUES ($1, $2, $3, $4, $5, $6)",
                        table, uid, grp, field["stamp"]!.GetValue<string>(), field["base"]?.GetValue<string>(), field["held"]?.ToJsonString());
                }

                Sql(connection, "INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ($1, $2, $3, $4, $5, 1, NULL)",
                    table, uid, state["born"]!.GetValue<string>(), stamps.Max(StringComparer.Ordinal), state["gone"]?.GetValue<string>());
            }

            Sql(connection, "UPDATE sync_clock SET applying = 0");
        }

        foreach (var record in records)
        {
            var read = place.Database.ReadSyncRecord(record.Table, record.Uid);
            Assert.NotNull(read);
            MergeVectorChecks.AssertJson(SyncJson.ToJson(record), SyncJson.ToJson(read!.ToRecord()), $"record {record.Table}/{record.Uid}");
        }
    }

    /// <summary>These records written onto an empty database give exactly these rows and sync state.</summary>
    private static void FromRecord(List<SyncRecord> records, JsonObject pc)
    {
        // Rows given both ways are the PC's own: of a capture, only what a record carries (created_at) can come back.
        var captureColumns = pc["direction"]!.GetValue<string>() == "both" ? new HashSet<string> { "created_at" } : null;
        using var place = new TempDatabase();
        place.Database.TurnSyncOn("3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b", DateTimeOffset.UtcNow);
        place.Database.ImportSyncRecords(records.Select(record => MergeRecord.From(record)), [], new HlcClock(0, 0), PcMergeVectorChecks.Zone);

        using var connection = Raw(place);
        var rows = pc["rows"]!.AsObject();
        var expectedIds = new IdMap(rows);
        foreach (var (table, list) in rows)
        {
            if (table == "captures")
            {
                continue;
            }

            var expected = list!.AsArray().Select(row => Canonical(table, row!.AsObject(), expectedIds)).ToList();
            var listed = list!.AsArray().FirstOrDefault()?.AsObject().Select(pair => pair.Key).ToHashSet() ?? [];
            // A new PC database keeps device preferences of its own (the one-time backfill flags), which never sync.
            var synced = SyncSchema.Shared.Tables.Single(spec => spec.Name == "preferences").OnlyKeys;
            var actual = ReadRows(connection, table)
                .Where(row => table != "preferences" || synced.Contains(row["key"]!.GetValue<string>()))
                .Select(row => Canonical(table, Only(row, listed), new IdMap(connection)))
                .ToList();
            Assert.Equal(expected.Select(Text).Order(StringComparer.Ordinal), actual.Select(Text).Order(StringComparer.Ordinal));
        }

        // Captures, through the items that use them: only the columns given.
        if (rows["captures"] is JsonArray captures)
        {
            foreach (var item in rows["items"]!.AsArray().Select(node => node!.AsObject()))
            {
                var want = captures.Select(node => node!.AsObject()).Single(capture => capture["id"]!.GetValue<long>() == item["capture_id"]!.GetValue<long>());
                var have = ReadRows(connection, "captures").Single(capture =>
                    capture["id"]!.GetValue<long>() == Scalar(connection, "SELECT capture_id FROM items WHERE uid = $1", item["uid"]!.GetValue<string>()));
                foreach (var (column, value) in want.Where(pair => pair.Key != "id" && (captureColumns is null || captureColumns.Contains(pair.Key))))
                {
                    Assert.True(JsonNode.DeepEquals(value, have[column]), $"captures.{column}: {value?.ToJsonString()} against {have[column]?.ToJsonString()}");
                }
            }
        }

        var sync = new JsonObject();
        foreach (var row in ReadRows(connection, "sync_rows"))
        {
            var key = $"{row["table_name"]}/{row["uid"]}";
            var fields = new JsonObject();
            foreach (var field in ReadRows(connection, "sync_fields").Where(f => $"{f["table_name"]}/{f["uid"]}" == key))
            {
                var entry = new JsonObject { ["stamp"] = field["stamp"]?.DeepClone() };
                if (field["base"] is not null)
                {
                    entry["base"] = field["base"]!.DeepClone();
                }

                if (field["held"] is JsonValue held)
                {
                    entry["held"] = JsonNode.Parse(held.GetValue<string>());
                }

                fields[field["grp"]!.GetValue<string>()] = entry;
            }

            sync[key] = new JsonObject { ["born"] = row["born"]?.DeepClone(), ["gone"] = row["gone"]?.DeepClone(), ["fields"] = fields };
        }

        MergeVectorChecks.AssertJson(pc["sync"]!, sync, "sync state");
    }

    /// <summary>Only the columns a case lists, so a uid column it leaves out isn't compared.</summary>
    private static JsonObject Only(JsonObject row, HashSet<string> listed) =>
        listed.Count == 0 ? row : new JsonObject(row.Where(pair => listed.Contains(pair.Key)).Select(pair => KeyValuePair.Create(pair.Key, pair.Value?.DeepClone())));

    /// <summary>A row with its own id dropped and every id it points with replaced by the uid of the row it names.</summary>
    private static JsonObject Canonical(string table, JsonObject row, IdMap ids)
    {
        var references = References(table);
        var canonical = new JsonObject();
        foreach (var (column, value) in row)
        {
            if (column is "id" or "capture_id" || value is null && !row.ContainsKey(column))
            {
                continue;
            }

            if (references.TryGetValue(column, out var target))
            {
                canonical[column] = value is null ? null : target switch
                {
                    "text" => ids.TextRef(value.GetValue<string>()),
                    "by_source" => ids.Uid(row["source"]!.GetValue<string>() switch { "Calendar" => "calendar_events", "List" => "list_entries", _ => "items" }, value.GetValue<long>()),
                    _ => ids.Uid(target, value.GetValue<long>()),
                };
            }
            else
            {
                canonical[column] = value?.DeepClone();
            }
        }

        return canonical;
    }

    /// <summary>Each column of a PC table that holds an id (or item:/feed: text), and the table it points into.</summary>
    private static Dictionary<string, string> References(string table)
    {
        var map = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var spec in SyncSchema.Shared.Tables.Where(spec => spec.Pc is not null))
        {
            if (spec.Pc == table)
            {
                foreach (var (_, field) in spec.AllFields())
                {
                    if (field.Pc.Kind == SyncPlaceKind.TextRef)
                    {
                        map[field.Pc.Column!] = "text";
                    }
                    else if (field.Pc.Kind == SyncPlaceKind.Column && field.RefByField is not null)
                    {
                        map[field.Pc.Column!] = "by_source";
                    }
                    else if (field.Pc.Kind == SyncPlaceKind.Column && field.Refs.Count > 0)
                    {
                        map[field.Pc.Column!] = field.Refs[0];
                    }
                }
            }

            foreach (var child in spec.Embedded.Where(child => child.Name == table && child.PcParentKey is not null))
            {
                map[child.PcParentKey!] = spec.Name;
            }
        }

        return map;
    }

    /// <summary>Ids to uids, either from the case's rows or from the database.</summary>
    private sealed class IdMap
    {
        private readonly Func<string, long, string?> _uid;

        public IdMap(JsonObject rows) => _uid = (table, id) => rows[table]?.AsArray().Select(node => node!.AsObject())
            .FirstOrDefault(row => row["id"]?.GetValue<long>() == id)?["uid"]?.GetValue<string>();

        public IdMap(SqliteConnection connection) => _uid = (table, id) =>
        {
            using var command = connection.CreateCommand();
            command.CommandText = $"SELECT uid FROM {table} WHERE id = $id";
            command.Parameters.AddWithValue("$id", id);
            return command.ExecuteScalar() as string;
        };

        public string? Uid(string table, long id) => _uid(table, id);

        public string? TextRef(string text) =>
            Capture.ItemRef.TryParse(text, out var source, out var id) ? Uid(source == Capture.ItemSource.Calendar ? "calendar_events" : "items", id) : text;
    }

    private static List<JsonObject> ReadRows(SqliteConnection connection, string table)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT * FROM {table}";
        using var reader = command.ExecuteReader();
        var rows = new List<JsonObject>();
        while (reader.Read())
        {
            var row = new JsonObject();
            for (var i = 0; i < reader.FieldCount; i++)
            {
                row[reader.GetName(i)] = reader.IsDBNull(i) ? null : reader.GetValue(i) switch
                {
                    long number => JsonValue.Create(number),
                    double number => JsonValue.Create(number),
                    var other => JsonValue.Create(Convert.ToString(other, System.Globalization.CultureInfo.InvariantCulture)),
                };
            }

            rows.Add(row);
        }

        return rows;
    }

    /// <summary>Parents first, so the case's rows go in whatever order it lists them.</summary>
    private static IEnumerable<string> Order(JsonObject rows)
    {
        string[] first = ["captures", "calendar_events", "todo_filters", "note_folders", "lists", "items"];
        return rows.Select(pair => pair.Key).OrderBy(table => Array.IndexOf(first, table) is var at && at >= 0 ? at : first.Length);
    }

    private static SqliteConnection Raw(TempDatabase place)
    {
        var connection = new SqliteConnection($"Data Source={place.Path_}");
        connection.Open();
        return connection;
    }

    private static void Sql(SqliteConnection connection, string sql, params object?[] values)
    {
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        for (var i = 0; i < values.Length; i++)
        {
            command.Parameters.AddWithValue($"${i + 1}", values[i] ?? DBNull.Value);
        }

        command.ExecuteNonQuery();
    }

    private static long Scalar(SqliteConnection connection, string sql, string value)
    {
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.Parameters.AddWithValue("$1", value);
        return (long)command.ExecuteScalar()!;
    }

    private static object Db(JsonNode? value) => value switch
    {
        null => DBNull.Value,
        JsonValue v when v.TryGetValue<long>(out var number) => number,
        JsonValue v => v.GetValue<string>(),
        _ => value.ToJsonString(),
    };

    private static (string Table, string Uid) Split(string key) => (key[..key.IndexOf('/', StringComparison.Ordinal)], key[(key.IndexOf('/', StringComparison.Ordinal) + 1)..]);

    private static string Text(JsonObject row) => MergeVectorChecks.Normal(row)!.ToJsonString();
}
