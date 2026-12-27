using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests.Sync;

/// <summary>Noting how far a phone's feed has been read can fail after its changes are already in.</summary>
public sealed class SyncCursorFailureTests : IDisposable
{
    private const string Device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";
    private const string Phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6";

    private readonly TempDatabase _place = new();

    public void Dispose() => _place.Dispose();

    [Fact]
    public void ChangesThatAreInAreToldEvenWhenTheCursorCantBeSaved()
    {
        var database = _place.Database;
        database.CompleteCapture(database.AddCapture("Made up errand"), [new SortedItem(ItemKind.Task, "Made up errand", new DateOnly(2026, 12, 10), null)]);

        // A folder where the cursor file goes, so it can't be written.
        var cursors = Path.Combine(_place.Folder, "sync-cursors.json");
        Directory.CreateDirectory(cursors);
        var store = new PcSyncStore(database, Device, cursors);
        var errand = database.ReadAllSyncRecords().Single(record => record.Table == "items" && record.Live).ToRecord();
        var told = new List<string>();
        store.Changed += (_, change) => told.AddRange(change.Written);

        // As the phone sends it after renaming it.
        var text = (System.Text.Json.Nodes.JsonObject)errand.Groups["text"].Value.DeepClone();
        text["title"] = "Made up errand, renamed on the phone";
        var groups = errand.Groups.ToDictionary(pair => pair.Key, pair => pair.Value);
        var stamp = new HlcStamp(DateTimeOffset.UtcNow.AddMinutes(1).ToUnixTimeMilliseconds(), 0, Phone[..8]).ToString();
        groups["text"] = new SyncGroup(stamp, groups["text"].Stamp, text);
        store.Stage(Phone, [new SyncRecord(errand.Table, errand.Uid, errand.Born, null, groups)]);

        // The failure is still the session's to report.
        Assert.ThrowsAny<Exception>(() => store.MergeStaged(Phone, new SyncCursor("phone-epoch", 1), DateTimeOffset.UtcNow.AddMinutes(2)));

        Assert.Equal($"items/{errand.Uid}", Assert.Single(told));
    }
}
