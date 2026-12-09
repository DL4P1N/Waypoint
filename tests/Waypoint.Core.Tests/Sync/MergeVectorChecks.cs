using System.Text.Json.Nodes;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// sync/vectors/merge, run on the pure model for the side each case names.
/// </summary>
internal static class MergeVectorChecks
{
    public static void Run(SyncVectorCase vector)
    {
        RunOnModel(vector.Json);
        if (vector.Json["here"]!.GetValue<string>() == SyncSides.Pc)
        {
            PcMergeVectorChecks.Run(vector.Json);
        }
    }

    public static void RunOnModel(JsonObject c)
    {
        var profile = c["here"]!.GetValue<string>() == SyncSides.Pc ? MergeProfile.Pc(SyncSchema.Shared) : MergeProfile.Android(SyncSchema.Shared);
        var source = new MemoryMergeSource(
            c["local"]!.AsArray().Select(node => MemoryMergeSource.Read(node!)),
            (c["local_held"]?.AsArray() ?? []).Select(node => MemoryMergeSource.ReadHeld(node!)));
        var outcome = new SyncMerger(profile, source, c["peer"]!.GetValue<string>(), DeviceKinds(c))
            .Merge(c["incoming"]!.AsArray().Select(node => SyncJson.FromJson(node!.AsObject())).ToList(), HlcVectorChecks.Clock(c["clock"]!), c["now"]!.GetValue<long>());

        var expect = c["expect"]!.AsObject();
        Assert.Null(outcome.Refused);
        AssertJson(expect["records"]!, new JsonArray(source.After(outcome).Select(record => (JsonNode)MemoryMergeSource.Write(record)).ToArray()), "records");
        AssertJson(expect["held"]!, new JsonArray(source.HeldAfter(outcome).Select(held => (JsonNode)MemoryMergeSource.WriteHeld(held)).ToArray()), "held");
        Assert.Equal(Strings(expect["send_back"]!), outcome.SendBack);
        Assert.Equal(Strings(expect["written"]!), outcome.Written);
        Assert.Equal(HlcVectorChecks.Clock(expect["clock"]!), outcome.Clock);
    }

    public static Func<string, string?> DeviceKinds(JsonObject c)
    {
        var kinds = c["devices"]?.AsObject().ToDictionary(pair => pair.Key, pair => pair.Value!.GetValue<string>()) ?? [];
        return device => kinds.GetValueOrDefault(device);
    }

    public static List<string> Strings(JsonNode node) => node.AsArray().Select(s => s!.GetValue<string>()).ToList();

    public static void AssertJson(JsonNode expected, JsonNode actual, string what)
    {
        if (!JsonNode.DeepEquals(Normal(expected), Normal(actual)))
        {
            Assert.Fail($"{what} differ.\nExpected: {Normal(expected)!.ToJsonString()}\nActual:   {Normal(actual)!.ToJsonString()}");
        }
    }

    /// <summary>The same JSON with object members in name order and "gone": null written out, so order doesn't matter.</summary>
    public static JsonNode? Normal(JsonNode? node) => node switch
    {
        JsonObject o => new JsonObject(o.OrderBy(pair => pair.Key, StringComparer.Ordinal).Select(pair => KeyValuePair.Create(pair.Key, Normal(pair.Value)))),
        JsonArray a => new JsonArray(a.Select(Normal).ToArray()),
        null => null,
        _ => node.DeepClone(),
    };
}
