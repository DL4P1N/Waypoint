using System.Text;
using System.Text.Json.Nodes;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// sync/vectors/session: framing against <see cref="SyncFrames"/>, and listener.json's cases against
/// <see cref="SyncSession"/>, the listener side, on a memory feed and a fake presence.
/// </summary>
internal static class SessionVectorChecks
{
    public static void Run(SyncVectorCase vector)
    {
        var file = SyncVectors.Load(vector.File);
        switch (file["kind"]!.GetValue<string>())
        {
            case "framing":
                Framing(vector);
                break;
            case "session":
                Listener(file, vector.Json);
                break;
            default:
                throw new InvalidOperationException($"A session file this runner doesn't know: {vector.File}");
        }
    }

    private static void Framing(SyncVectorCase vector)
    {
        var c = vector.Json;
        if (vector.Id.StartsWith("encode[", StringComparison.Ordinal))
        {
            Assert.Equal(c["hex"]!.GetValue<string>(), Convert.ToHexString(SyncFrames.Encode(c["json"]!.GetValue<string>())).ToLowerInvariant());
            return;
        }

        using var stream = new MemoryStream(Convert.FromHexString(c["hex"]!.GetValue<string>()));
        var read = new List<JsonObject>();
        Frame frame;
        while ((frame = SyncFrames.ReadAsync(stream, CancellationToken.None).GetAwaiter().GetResult()).End == FrameEnd.Message)
        {
            read.Add(frame.Message!);
        }

        var expected = c["messages"]!.AsArray().Select(m => JsonNode.Parse(m!.GetValue<string>())).ToList();
        Assert.Equal(expected.Count, read.Count);
        for (var i = 0; i < read.Count; i++)
        {
            JsonSame.Equal(expected[i], read[i]);
        }

        var end = c["end"]!.GetValue<string>();
        Assert.Equal(char.ToUpperInvariant(end[0]) + end[1..], frame.End.ToString());
    }

    private static void Listener(JsonObject file, JsonObject c)
    {
        var listener = file["base"]!["listener"]!.DeepClone().AsObject();
        foreach (var (key, value) in c["listener"]?.AsObject() ?? [])
        {
            listener[key] = value?.DeepClone();
        }

        var store = MemoryFeedStore.From(listener);
        var presence = Presence(listener["presence"]!.AsObject());
        var pairing = new SyncPairing();
        if (listener["pairing"] is JsonObject code)
        {
            pairing.Put(new PairingCode(
                Base64Url.Decode(code["id"]!.GetValue<string>())!,
                Base64Url.Decode(code["key"]!.GetValue<string>())!,
                code["expires"]!.GetValue<long>(),
                typed: false)
            {
                Used = code["used"]!.GetValue<bool>(),
                Wrong = code["wrong"]!.GetValue<int>(),
            });
        }

        var identity = new SyncIdentity(
            listener["device"]!.GetValue<string>(),
            listener["name"]!.GetValue<string>(),
            listener["group"]!.GetValue<string>(),
            SyncIdentity.DefaultPort,
            listener["sender"]!.GetValue<string>(),
            SyncMemberList.FromJson(listener["members"]!.AsObject()));
        var saved = new List<SyncIdentity>();
        var state = new SyncListenerState(identity, saved.Add, store, presence, pairing,
            Base64Url.Decode(listener["fingerprint"]!.GetValue<string>())!, FixedTime.AtMs(listener["now"]!.GetValue<long>()));

        RunSteps(state, c["steps"]!.AsArray());
        if (c["listener_after"] is JsonObject after)
        {
            CheckAfter(after, state, store, presence, pairing, saved);
        }

        if (c["then"] is JsonObject then)
        {
            RunSteps(state, then["steps"]!.AsArray());
        }
    }

    private static void RunSteps(SyncListenerState state, JsonArray steps)
    {
        var session = new SyncSession(state);
        var index = 0;
        foreach (var step in steps.Select(s => s!.AsObject()))
        {
            index++;
            Assert.False(session.Closed, $"step {index}: the session closed before it");
            var answer = session.Handle(step["send"]!.DeepClone().AsObject());
            JsonSame.Equal(step["expect"], answer.Answer, $"step {index}");
            Assert.True(
                (step["closed"]?.GetValue<bool>() ?? false) == answer.Close,
                $"step {index}: closed should be {step["closed"]?.GetValue<bool>() ?? false}");
        }

        session.End();
    }

    private static void CheckAfter(JsonObject after, SyncListenerState state, MemoryFeedStore store, FakePresence presence, SyncPairing pairing, List<SyncIdentity> saved)
    {
        foreach (var (key, want) in after)
        {
            switch (key)
            {
                case "pairing":
                    var code = pairing.Codes.Single();
                    JsonSame.Equal(want, new JsonObject
                    {
                        ["id"] = Base64Url.Encode(code.Id),
                        ["key"] = Base64Url.Encode(code.Key),
                        ["expires"] = code.Expires,
                        ["used"] = code.Used,
                        ["wrong"] = code.Wrong,
                    }, "pairing after");
                    break;
                case "cursors":
                    var cursors = new JsonObject();
                    foreach (var (peer, cursor) in store.Cursors)
                    {
                        cursors[peer] = new JsonObject { ["epoch"] = cursor.Epoch, ["seq"] = cursor.Seq };
                    }

                    JsonSame.Equal(want, cursors, "cursors after");
                    break;
                case "members":
                    var members = state.Identity.Members.ToJson();
                    JsonSame.Equal(want, members, "members after");
                    Assert.Equal(state.Identity.Members, saved.Last().Members);
                    break;
                case "showing":
                    JsonSame.Equal(want, new JsonArray(presence.Showing.Select(r => (JsonNode?)new JsonObject { ["item"] = r.Item, ["at"] = r.At }).ToArray()), "showing after");
                    break;
                case "merged":
                    JsonSame.Equal(want, new JsonArray(store.Merged.Select(r => (JsonNode?)SyncJson.ToJson(r)).ToArray()), "merged after");
                    break;
                default:
                    throw new InvalidOperationException($"A listener_after this runner doesn't know: {key}");
            }
        }
    }

    private static FakePresence Presence(JsonObject json)
    {
        var presence = new FakePresence
        {
            IdleSeconds = json["idle_seconds"]!.GetValue<long>(),
            Locked = json["locked"]!.GetValue<bool>(),
        };
        presence.Showing.AddRange(json["showing"]!.AsArray().Select(Reminder));
        presence.Answered.AddRange(json["answered"]!.AsArray().Select(Reminder));
        return presence;
    }

    private static RingReminder Reminder(JsonNode? node) => new(node!["item"]!.GetValue<string>(), node["at"]!.GetValue<string>());
}
