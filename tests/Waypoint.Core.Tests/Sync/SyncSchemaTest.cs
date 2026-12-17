using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Every column of every synced PC table is in sync/schema.json, in a group or as never sent, and every column the
/// schema names exists (docs/design/sync-design.md 1.6). A column added to a synced table fails here until someone decides
/// on purpose whether it syncs. The phone has the same test against its Room schema.
/// </summary>
public sealed class SyncSchemaTest : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-syncschema-{Guid.NewGuid():N}");
    private readonly string _path;

    public SyncSchemaTest()
    {
        Directory.CreateDirectory(_folder);
        _path = Path.Combine(_folder, "waypoint.db");
        _ = new WaypointDatabase(_path);
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        try
        {
            Directory.Delete(_folder, recursive: true);
        }
        catch (IOException)
        {
        }
    }

    public static TheoryData<string> Tables()
    {
        var data = new TheoryData<string>();
        foreach (var table in SchemaTables().Where(t => t["pc"] is JsonValue))
        {
            data.Add(table["name"]!.GetValue<string>());
        }

        return data;
    }

    [Theory]
    [MemberData(nameof(Tables))]
    public void EveryColumnIsListed(string name)
    {
        var table = SchemaTables().Single(t => t["name"]!.GetValue<string>() == name);
        var pcTable = table["pc"]!.GetValue<string>();
        var listed = ListedColumns(table);
        var columns = Columns(pcTable);

        Assert.NotEmpty(columns);
        Assert.Empty(columns.Where(c => !listed.Contains(c)).Select(c => $"{pcTable}.{c}"));
        // uid is added when sync is first turned on (1.7), so it can't be here yet.
        Assert.Empty(listed.Where(c => c != "uid" && !columns.Contains(c)).Select(c => $"{pcTable}.{c}"));

        foreach (var child in table["embedded"]?.AsArray() ?? [])
        {
            var childTable = child!["name"]!.GetValue<string>();
            var childListed = new HashSet<string> { Pc(child["parent_key"]!)! };
            childListed.UnionWith(child["element"]!.AsArray().Select(f => Pc(f!) ?? f!["name"]!.GetValue<string>()));
            childListed.UnionWith(NeverSent(child));
            var childColumns = Columns(childTable);

            Assert.NotEmpty(childColumns);
            Assert.Empty(childColumns.Where(c => !childListed.Contains(c)).Select(c => $"{childTable}.{c}"));
            Assert.Empty(childListed.Where(c => !childColumns.Contains(c)).Select(c => $"{childTable}.{c}"));
        }
    }

    [Fact]
    public void ThePhaseOneTablesAreListed()
    {
        var names = SchemaTables().Select(t => t["name"]!.GetValue<string>()).ToHashSet();
        var embedded = SchemaTables().SelectMany(t => t["embedded"]?.AsArray() ?? []).Select(e => e!["name"]!.GetValue<string>()).ToHashSet();

        Assert.Contains("items", names);
        Assert.Contains("item_history", names);
        Assert.Contains("reminders", embedded);
        Assert.All(SchemaTables().Where(t => t["phase"]!.GetValue<int>() == 1), t => Assert.Equal(t["name"]!.GetValue<string>(), t["pc"]!.GetValue<string>()));
    }

    [Fact]
    public void LocalOnlyTablesExistAndDontSync()
    {
        var synced = SchemaTables().Select(t => t["pc"]).OfType<JsonValue>().Select(v => v.GetValue<string>()).ToHashSet();
        foreach (var name in SyncVectors.Schema["local_only"]!["pc"]!.AsArray().Select(n => n!.GetValue<string>()))
        {
            Assert.NotEmpty(Columns(name));
            Assert.DoesNotContain(name, synced);
        }
    }

    private static IEnumerable<JsonObject> SchemaTables() => SyncVectors.Schema["tables"]!.AsArray().Select(t => t!.AsObject());

    /// <summary>The PC column a field or key is kept in, or null when the PC has none (it holds the value).</summary>
    private static string? Pc(JsonNode field) => field switch
    {
        JsonObject o when o.ContainsKey("pc") => o["pc"] switch
        {
            JsonValue v => v.GetValue<string>(),
            JsonObject spec when spec["column"] is JsonValue column => column.GetValue<string>(),
            _ => null,
        },
        JsonObject o => o["name"]?.GetValue<string>(),
        _ => null,
    };

    private static IEnumerable<string> NeverSent(JsonNode node) =>
        node["never_sent"]?["pc"]?.AsArray().Select(c => c!.GetValue<string>()) ?? [];

    private static HashSet<string> ListedColumns(JsonObject table)
    {
        var listed = new HashSet<string>(NeverSent(table));
        listed.Add(table["uid"]?["pc"] is JsonValue uid ? uid.GetValue<string>() : "uid");
        if (table["uid"]?["pc"] is JsonObject)
        {
            listed.Remove("uid");
        }

        foreach (var field in table["groups"]!.AsArray().SelectMany(g => g!["fields"]!.AsArray()))
        {
            if (field!["embedded"] is not null)
            {
                continue;
            }

            if (Pc(field) is { } column)
            {
                listed.Add(column);
            }
        }

        return listed;
    }

    private HashSet<string> Columns(string table)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT name FROM pragma_table_info($table)";
        command.Parameters.AddWithValue("$table", table);
        var columns = new HashSet<string>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            columns.Add(reader.GetString(0));
        }

        return columns;
    }
}
