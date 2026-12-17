using System.Text.Json;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Tests;

/// <summary>One worked example from sync/vectors: which set and file it's in, its id inside the file, and its JSON.</summary>
public sealed record SyncVectorCase(string Set, string File, string Id, JsonObject Json)
{
    public string Name => Json["name"]?.GetValue<string>() ?? Id;

    public override string ToString() => $"{File} {Id} {Name}";
}

/// <summary>
/// The sync contract shared with the phone app (sync/ at the repo root), copied next to the tests by the project
/// file. The phone's JVM tests read the very same files.
/// </summary>
public static class SyncVectors
{
    /// <summary>Every set, as named in docs/design/sync-design.md 7.1, with the file or folder it lives in.</summary>
    public static readonly IReadOnlyDictionary<string, string> Sets = new Dictionary<string, string>
    {
        ["hlc"] = "vectors/hlc",
        ["wire"] = "vectors/wire",
        ["merge"] = "vectors/merge",
        ["crypto"] = "vectors/crypto.json",
        ["qr"] = "vectors/qr.json",
        ["session"] = "vectors/session",
    };

    // Values in a vector file that describe the file, not a case.
    private static readonly HashSet<string> NotCases = ["about", "base", "zone", "kind", "now", "device", "maxBytes"];

    public static string Root => Path.Combine(AppContext.BaseDirectory, "sync");

    public static JsonObject Schema => Load("schema.json");

    public static JsonObject Load(string relative) =>
        JsonNode.Parse(File.ReadAllText(Path.Combine(Root, relative)), documentOptions: new JsonDocumentOptions { AllowTrailingCommas = false })!.AsObject();

    /// <summary>The files of a set, relative to sync/, in a fixed order.</summary>
    public static IReadOnlyList<string> Files(string set)
    {
        var place = Sets[set];
        if (place.EndsWith(".json", StringComparison.Ordinal))
        {
            return [place];
        }

        return Directory.GetFiles(Path.Combine(Root, place), "*.json")
            .Select(path => Path.GetRelativePath(Root, path).Replace('\\', '/'))
            .Order(StringComparer.Ordinal)
            .ToList();
    }

    /// <summary>
    /// Every case of a set. A case is each object in a list at the top of a file, or one level down (qr.json's typed),
    /// or an object of plain values on its own (crypto.json's expect).
    /// </summary>
    public static IReadOnlyList<SyncVectorCase> Cases(string set)
    {
        var cases = new List<SyncVectorCase>();
        foreach (var file in Files(set))
        {
            Collect(set, file, "", Load(file), cases);
        }

        return cases;
    }

    public static SyncVectorCase Find(string set, string file, string id) =>
        Cases(set).Single(c => c.File == file && c.Id == id);

    /// <summary>Theory data: one row per case, as set, file and id.</summary>
    public static TheoryData<string, string, string> Data(string set)
    {
        var data = new TheoryData<string, string, string>();
        foreach (var c in Cases(set))
        {
            data.Add(c.Set, c.File, c.Id);
        }

        return data;
    }

    private static void Collect(string set, string file, string prefix, JsonObject json, List<SyncVectorCase> cases)
    {
        foreach (var (key, value) in json)
        {
            if (NotCases.Contains(key) && prefix.Length == 0)
            {
                continue;
            }

            switch (value)
            {
                case JsonArray list when list.Count > 0 && list.All(item => item is JsonObject):
                    for (var i = 0; i < list.Count; i++)
                    {
                        cases.Add(new SyncVectorCase(set, file, $"{prefix}{key}[{i}]", list[i]!.AsObject()));
                    }

                    break;
                case JsonObject inner when inner.Any(pair => pair.Value is JsonArray):
                    Collect(set, file, $"{prefix}{key}.", inner, cases);
                    break;
                case JsonObject single:
                    cases.Add(new SyncVectorCase(set, file, prefix + key, single));
                    break;
            }
        }
    }
}
