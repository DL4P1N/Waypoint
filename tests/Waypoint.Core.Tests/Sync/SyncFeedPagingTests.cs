using System.Text;
using System.Text.Json.Nodes;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>The PC's feed read a page at a time (docs/design/sync-design.md 2.6). Every value is made up.</summary>
public sealed class SyncFeedPagingTests : IDisposable
{
    private const string Device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";
    private const string Phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6";
    private static readonly DateTime Now = new(2026, 12, 8, 9, 0, 0);

    private readonly TempDatabase _place = new();

    private WaypointDatabase Database => _place.Database;

    public void Dispose() => _place.Dispose();

    [Fact]
    public void ARecordTooBigForAMessageDoesNotHoldBackTheRest()
    {
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var note = Database.CreateNote("Made up archive", new string('a', 9_000_000), Now);
        Database.CompleteCapture(Database.AddCapture("Made up errand"), [new SortedItem(ItemKind.Task, "Made up errand", new DateOnly(2026, 12, 10), null)]);
        var store = new PcSyncStore(Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"));

        var sent = new List<SyncRecord>();
        var cursor = new SyncCursor("old", 0);
        var tooBig = 0;
        for (var pages = 0; pages < 50; pages++)
        {
            var page = store.ReadFeed(Phone, cursor, SyncSession.PageRecords, SyncSession.PageBytes);

            // Each page fits one message, as the session sends it.
            var message = new JsonObject { ["type"] = "changes", ["records"] = new JsonArray(page.Records.Select(record => (JsonNode?)SyncJson.ToJson(record)).ToArray()), ["through"] = page.Through, ["more"] = page.More, ["reset"] = page.Reset };
            Assert.True(Encoding.UTF8.GetByteCount(message.ToJsonString()) <= SyncFrames.MaxBytes, "A page is too big to send.");
            sent.AddRange(page.Records);
            tooBig += page.TooBig;
            cursor = new SyncCursor(store.Epoch, page.Through);
            if (!page.More)
            {
                break;
            }
        }

        Assert.Contains(sent, record => record.Groups.TryGetValue("text", out var text) && text.Value["title"]?.GetValue<string>() == "Made up errand");
        Assert.DoesNotContain(sent, record => record.Groups.TryGetValue("text", out var text) && text.Value["title"]?.GetValue<string>() == "Made up archive");
        Assert.Equal(1, tooBig);

        // Made smaller, it goes like any other change.
        Assert.True(Database.SaveNote(note, "Made up archive", "Short now", Now.AddMinutes(1)));
        var later = store.ReadFeed(Phone, cursor, SyncSession.PageRecords, SyncSession.PageBytes);
        Assert.Contains(later.Records, record => record.Groups.TryGetValue("text", out var text) && text.Value["body"]?.GetValue<string>() == "Short now");
        Assert.Equal(0, later.TooBig);
    }

    [Fact]
    public void APageNeverEndsInsideOneChangeNumber()
    {
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        Database.CompleteCapture(Database.AddCapture("Made up errand"), [new SortedItem(ItemKind.Task, "Made up errand", new DateOnly(2026, 12, 10), null)]);
        var item = Database.GetOpenItems().Single();
        for (var round = 0; round < 2; round++)
        {
            Database.ChangeItem(new ItemChange(ItemSource.Capture, item.Id, ChangeAction.Done), Now.AddMinutes(round * 2));
            Database.ChangeItem(new ItemChange(ItemSource.Capture, item.Id, ChangeAction.Reopen), Now.AddMinutes((round * 2) + 1));
        }

        // Delete sends the item's History as deleted too, all under one change number.
        Database.DeleteItem(Database.GetOpenItems().Single(), Now.AddMinutes(10));
        var store = new PcSyncStore(Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"));
        var whole = store.ReadFeed(Phone, new SyncCursor("old", 0), 1000, 1 << 20);
        var history = whole.Records.Where(record => record.Table == "item_history" && record.IsGone).Select(record => record.Uid).ToList();
        Assert.True(history.Count >= 3, $"The item had {history.Count} History rows.");

        // Read two at a time, each page from where the last one ended, as a phone does.
        var seen = new HashSet<string>();
        var cursor = new SyncCursor("old", 0);
        for (var pages = 0; pages < 50; pages++)
        {
            var page = store.ReadFeed(Phone, cursor, 2, 1 << 20);
            seen.UnionWith(page.Records.Select(record => record.Uid));
            cursor = new SyncCursor(store.Epoch, page.Through);
            if (!page.More)
            {
                break;
            }
        }

        Assert.Empty(history.Except(seen));
        Assert.Equal(whole.Records.Select(record => record.Uid).Order(), seen.Order());
    }
}
