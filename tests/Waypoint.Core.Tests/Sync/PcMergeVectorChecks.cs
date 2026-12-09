using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// A merge case on the PC's real database: the local records written onto a fresh <see cref="WaypointDatabase"/>, the
/// incoming set staged and merged through <see cref="PcSyncStore"/>, and everything read back from SQLite.
/// The PC keeps every group of a record, while a case lists only the groups it needs, so groups the case leaves out
/// aren't compared, and a record that goes back only because the PC has groups the sender left out is allowed.
/// </summary>
internal static class PcMergeVectorChecks
{
    public static readonly TimeZoneInfo Zone = Platform.TimeZones.Find("America/Chicago") ?? TimeZoneInfo.Local;

    public static void Run(JsonObject c)
    {
        using var place = new TempDatabase();
        var device = c["device"]!.GetValue<string>();
        var peer = c["peer"]!.GetValue<string>();
        place.Database.TurnSyncOn(device, DateTimeOffset.FromUnixTimeMilliseconds(c["now"]!.GetValue<long>()));
        place.Database.ImportSyncRecords(
            c["local"]!.AsArray().Select(node => MemoryMergeSource.Read(node!)),
            (c["local_held"]?.AsArray() ?? []).Select(node => MemoryMergeSource.ReadHeld(node!)),
            HlcVectorChecks.Clock(c["clock"]!),
            Zone);

        var store = new PcSyncStore(place.Database, device, Path.Combine(place.Folder, "sync-cursors.json"), Zone)
        {
            DeviceKind = MergeVectorChecks.DeviceKinds(c),
        };
        var incoming = c["incoming"]!.AsArray().Select(node => SyncJson.FromJson(node!.AsObject())).ToList();
        store.Stage(peer, incoming);
        var result = store.MergeStaged(peer, new SyncCursor("e", 1), DateTimeOffset.FromUnixTimeMilliseconds(c["now"]!.GetValue<long>()));
        Assert.Null(result.Refused);

        var expect = c["expect"]!.AsObject();
        var actual = place.Database.ReadAllSyncRecords().ToDictionary(record => record.Key, StringComparer.Ordinal);
        var wanted = expect["records"]!.AsArray().Select(node => MemoryMergeSource.Read(node!)).ToList();
        Assert.Equal(wanted.Select(record => record.Key).Order(StringComparer.Ordinal), actual.Keys.Order(StringComparer.Ordinal));

        // Records that differ from what came in only by groups the sender left out, which the PC always has.
        var extra = incoming.Where(sent => actual.TryGetValue(SyncMerger.KeyOf(sent.Table, sent.Uid), out var have) && OnlyMore(have, sent))
            .Select(sent => SyncMerger.KeyOf(sent.Table, sent.Uid)).ToHashSet(StringComparer.Ordinal);

        foreach (var want in wanted)
        {
            var have = actual[want.Key];
            var shown = Restrict(have, want);
            if (extra.Contains(want.Key) && want.Via == peer && have.Via is null)
            {
                shown.Via = peer;
            }

            MergeVectorChecks.AssertJson(MemoryMergeSource.Write(want), MemoryMergeSource.Write(shown), $"PC record {want.Key}");
        }

        MergeVectorChecks.AssertJson(expect["held"]!, new JsonArray(place.Database.ReadSyncHeld().Select(held => (JsonNode)MemoryMergeSource.WriteHeld(held)).ToArray()), "PC held");
        var sendBack = MergeVectorChecks.Strings(expect["send_back"]!);
        Assert.Equal(sendBack, store.LastSendBack.Where(key => sendBack.Contains(key) || !extra.Contains(key)).ToList());
        Assert.Equal(MergeVectorChecks.Strings(expect["written"]!), result.Written);
        Assert.Equal(HlcVectorChecks.Clock(expect["clock"]!), place.Database.SyncClock.Clock);
    }

    /// <summary>The record as the PC has it, with only the groups the case lists.</summary>
    private static MergeRecord Restrict(MergeRecord have, MergeRecord want)
    {
        var shown = have.Clone();
        shown.Groups = have.Groups.Where(pair => want.Groups.ContainsKey(pair.Key)).ToDictionary(pair => pair.Key, pair => pair.Value.Clone(), StringComparer.Ordinal);
        return shown;
    }

    private static bool OnlyMore(MergeRecord have, SyncRecord sent)
    {
        var restricted = have.Clone();
        restricted.Groups = have.Groups.Where(pair => sent.Groups.ContainsKey(pair.Key)).ToDictionary(pair => pair.Key, pair => pair.Value.Clone(), StringComparer.Ordinal);
        return restricted.SameAs(MergeRecord.From(sent)) && have.Groups.Count > sent.Groups.Count;
    }
}

/// <summary>A fresh database in a folder of its own, deleted afterwards.</summary>
internal sealed class TempDatabase : IDisposable
{
    public TempDatabase()
    {
        Folder = Path.Combine(Path.GetTempPath(), $"waypoint-sync-{Guid.NewGuid():N}");
        Directory.CreateDirectory(Folder);
        Path_ = Path.Combine(Folder, "waypoint.db");
        Database = new WaypointDatabase(Path_);
    }

    public string Folder { get; }
    public string Path_ { get; }
    public WaypointDatabase Database { get; }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        try
        {
            Directory.Delete(Folder, recursive: true);
        }
        catch (IOException)
        {
        }
    }
}
