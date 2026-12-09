using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Tests;

/// <summary>
/// The vector files themselves, checked on every run: they all load, every file belongs to a set, and every record in
/// them fits sync/schema.json. This stays on while the sets themselves are pending.
/// </summary>
public sealed partial class SyncVectorFileTests
{
    [Fact]
    public void EveryFileLoads()
    {
        var files = Directory.GetFiles(SyncVectors.Root, "*.json", SearchOption.AllDirectories);

        Assert.True(files.Length > 1, $"No sync files were copied to {SyncVectors.Root}.");
        foreach (var file in files)
        {
            Assert.NotNull(SyncVectors.Load(Path.GetRelativePath(SyncVectors.Root, file)));
        }
    }

    [Fact]
    public void EveryVectorFileBelongsToASet()
    {
        var known = SyncVectors.Sets.Keys.SelectMany(SyncVectors.Files).ToHashSet();
        var found = Directory.GetFiles(Path.Combine(SyncVectors.Root, "vectors"), "*.json", SearchOption.AllDirectories)
            .Select(path => Path.GetRelativePath(SyncVectors.Root, path).Replace('\\', '/'));

        Assert.DoesNotContain(found, file => !known.Contains(file));
    }

    [Theory]
    [InlineData("hlc", 20)]
    [InlineData("wire", 30)]
    [InlineData("merge", 40)]
    [InlineData("crypto", 5)]
    [InlineData("qr", 30)]
    [InlineData("session", 40)]
    public void EverySetHasItsCases(string set, int atLeast)
    {
        var cases = SyncVectors.Cases(set);

        Assert.True(cases.Count >= atLeast, $"{set} has {cases.Count} cases.");
        Assert.Equal(cases.Count, cases.Select(c => (c.File, c.Id)).Distinct().Count());
        Assert.Equal(cases.Count, SyncVectors.Data(set).Count());
    }

    [Fact]
    public void EveryMergeCaseHasItsParts()
    {
        foreach (var c in SyncVectors.Cases("merge"))
        {
            foreach (var part in new[] { "here", "device", "peer", "now", "clock", "local", "incoming", "expect" })
            {
                Assert.True(c.Json.ContainsKey(part), $"{c} has no {part}.");
            }

            var expect = c.Json["expect"]!.AsObject();
            foreach (var part in new[] { "records", "held", "send_back", "written", "clock" })
            {
                Assert.True(expect.ContainsKey(part), $"{c} expects no {part}.");
            }
        }
    }

    [Fact]
    public void EveryRecordFitsTheSchema()
    {
        var tables = SyncVectors.Schema["tables"]!.AsArray().Select(t => t!.AsObject()).ToDictionary(t => t["name"]!.GetValue<string>());
        var seen = 0;
        foreach (var set in SyncVectors.Sets.Keys)
        {
            foreach (var file in SyncVectors.Files(set))
            {
                foreach (var record in Records(SyncVectors.Load(file)))
                {
                    seen++;
                    var where = $"{file} {record["t"]}/{record["u"]}";
                    Assert.True(tables.TryGetValue(record["t"]!.GetValue<string>(), out var table), $"{where}: no such table in schema.json.");
                    Assert.Matches(StampPattern(), record["born"]!.GetValue<string>());
                    if (record["gone"] is JsonValue gone)
                    {
                        Assert.Matches(StampPattern(), gone.GetValue<string>());
                        Assert.False(record.ContainsKey("g"), $"{where}: a deleted record has no groups.");
                        continue;
                    }

                    var groups = table!["groups"]!.AsArray().Select(g => g!.AsObject())
                        .ToDictionary(g => g["name"]!.GetValue<string>(), g => g["fields"]!.AsArray().Select(f => f!["name"]!.GetValue<string>()).ToHashSet());
                    foreach (var (name, group) in record["g"]!.AsObject())
                    {
                        Assert.True(groups.TryGetValue(name, out var fields), $"{where}: {name} isn't a group of {record["t"]}.");
                        Assert.Matches(StampPattern(), group!["s"]!.GetValue<string>());
                        if (group["b"] is JsonValue b)
                        {
                            Assert.Matches(StampPattern(), b.GetValue<string>());
                        }

                        foreach (var (field, _) in group["v"]!.AsObject())
                        {
                            Assert.True(fields!.Contains(field), $"{where}: {field} isn't in the {name} group.");
                        }
                    }
                }
            }
        }

        Assert.True(seen > 100, $"Only {seen} records were found.");
    }

    /// <summary>Every JSON object with t, u and born, at any depth.</summary>
    private static IEnumerable<JsonObject> Records(JsonNode? node)
    {
        switch (node)
        {
            case JsonObject o when o.ContainsKey("t") && o.ContainsKey("u") && o.ContainsKey("born"):
                yield return o;
                break;
            case JsonObject o:
                foreach (var (_, value) in o)
                {
                    foreach (var record in Records(value))
                    {
                        yield return record;
                    }
                }

                break;
            case JsonArray a:
                foreach (var item in a)
                {
                    foreach (var record in Records(item))
                    {
                        yield return record;
                    }
                }

                break;
        }
    }

    [GeneratedRegex("^[0-9]{13}-[0-9a-f]{4}-[0-9a-f]{8}$")]
    private static partial Regex StampPattern();
}
