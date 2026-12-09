using System.Text.Json.Nodes;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>sync/vectors/hlc against <see cref="HlcClock"/> and <see cref="HlcStamp"/>.</summary>
internal static class HlcVectorChecks
{
    public static void Run(SyncVectorCase vector)
    {
        var device = SyncVectors.Load(vector.File)["device"]!.GetValue<string>();
        var c = vector.Json;
        var kind = vector.Id[..vector.Id.IndexOf('[')];
        switch (kind)
        {
            case "cases":
                var clock = Clock(c["clock"]!);
                foreach (var step in c["steps"]!.AsArray().Select(s => s!.AsObject()))
                {
                    if (step["tick"] is { } tick)
                    {
                        (clock, var stamp) = clock.Tick(tick.GetValue<long>(), device);
                        Assert.Equal(step["expect"]!.GetValue<string>(), stamp);
                    }
                    else
                    {
                        clock = clock.Receive(step["receive"]!.GetValue<string>(), step["now"]!.GetValue<long>());
                        Assert.Equal(Clock(step["expect"]!), clock);
                    }
                }

                break;
            case "mergeReceive":
                Assert.Equal(Clock(c["expect"]!), Clock(c["clock"]!).MergeReceive(c["incoming"]!.AsArray().Select(s => s!.GetValue<string>()), c["now"]!.GetValue<long>()));
                break;
            case "parse":
                var parsed = HlcStamp.Parse(c["text"]!.GetValue<string>());
                if (c["expect"] is JsonObject expect)
                {
                    Assert.Equal(new HlcStamp(expect["wall"]!.GetValue<long>(), expect["counter"]!.GetValue<int>(), expect["device"]!.GetValue<string>()), parsed);
                    Assert.Equal(c["text"]!.GetValue<string>(), parsed!.Value.ToString());
                }
                else
                {
                    Assert.Null(parsed);
                }

                break;
            case "order":
                Assert.Equal(c["expect"]!.GetValue<int>(), Math.Sign(HlcStamp.Compare(c["a"]!.GetValue<string>(), c["b"]!.GetValue<string>())));
                break;
            case "derived":
                Assert.Equal(c["expect"]!.GetValue<string>(), HlcStamp.DerivedFrom(c["read"]!.AsArray().Select(s => s!.GetValue<string>())));
                break;
            case "agreement":
                Assert.Equal(c["expect"]!.GetValue<string>(), HlcClock.Agreement(c["ours"]!.GetValue<long>(), c["theirs"]!.GetValue<long>()));
                break;
            case "ahead":
                Assert.Equal(c["expect"]!.GetValue<bool>(), HlcClock.TooFarAhead(c["stamp"]!.GetValue<string>(), c["now"]!.GetValue<long>()));
                break;
            case "ownClockAhead":
                Assert.Equal(c["expect"]!.GetValue<bool>(), Clock(c["clock"]!).AheadOf(c["now"]!.GetValue<long>()));
                break;
            default:
                throw new InvalidOperationException($"No check for hlc {vector.Id}.");
        }
    }

    public static HlcClock Clock(JsonNode node) => new(node["wall"]!.GetValue<long>(), node["counter"]!.GetValue<int>());
}
