using Microsoft.Data.Sqlite;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// A list renamed to a deleted list's name, sent to another device (docs/design/sync-design.md 2.5 rule 7): both records
/// arrive in one merge and land whichever is written first, and the two lists never join. Made-up lists only.
/// </summary>
public sealed class ListNameSyncTests : IDisposable
{
    private const string First = "aaaaaaaa000000000000000000000000";
    private const string Second = "bbbbbbbb000000000000000000000000";
    private const string Low = "1a000000-0000-4000-8000-0000000000a1";
    private const string High = "1a000000-0000-4000-8000-0000000000b2";
    private static readonly DateTime Now = new(2026, 12, 9, 9, 0, 0);

    private readonly TempDatabase _here = new();
    private readonly TempDatabase _there = new();

    public void Dispose()
    {
        _here.Dispose();
        _there.Dispose();
    }

    private SyncMergeResult Send()
    {
        var page = _here.Database.ReadSyncFeed(Second, new SyncCursor("none", 0), 1000, int.MaxValue);
        var store = new PcSyncStore(_there.Database, Second, Path.Combine(_there.Folder, "sync-cursors.json"), PcMergeVectorChecks.Zone);
        store.Stage(First, page.Records.ToList());
        return store.MergeStaged(First, new SyncCursor(_here.Database.SyncEpoch, page.Through), DateTimeOffset.UtcNow);
    }

    [Theory]
    [InlineData(Low, High)]
    [InlineData(High, Low)]
    public void A_rename_to_a_deleted_lists_name_lands_whole_on_the_other_device(string deleted, string renamed)
    {
        var earlier = DateTimeOffset.UtcNow.AddMinutes(-5);
        _here.Database.TurnSyncOn(First, earlier);
        _there.Database.TurnSyncOn(Second, earlier);
        _here.Database.CreateList("Camping", Now);
        _here.Database.CreateList("Trip", Now);
        GiveUid("Camping", deleted);
        GiveUid("Trip", renamed);
        _here.Database.AddListEntry("Camping", "tent", Now);
        _here.Database.AddListEntry("Trip", "charger", Now);
        _here.Database.DeleteList("Camping", Now);
        Assert.Null(Send().Refused);
        Assert.Equal(["Trip"], _there.Database.GetListNames());

        Assert.Null(_here.Database.RenameList("Trip", "Camping", Now).Problem);
        Assert.Null(Send().Refused);

        Assert.Empty(_there.Database.ReadSyncHeld());
        Assert.Equal(["Camping"], _there.Database.GetListNames());
        Assert.Equal(["charger"], _there.Database.GetListEntries("Camping").Select(entry => entry.Text));
        Assert.All(new[] { deleted, renamed }, uid => Assert.True(_there.Database.ReadSyncRecord("lists", uid)!.Live));
    }

    /// <summary>Gives a list a known uid, with its sync rows, so both orders of writing are tried.</summary>
    private void GiveUid(string list, string uid)
    {
        using var connection = new SqliteConnection($"Data Source={_here.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = """
            UPDATE sync_clock SET applying = 1;
            UPDATE sync_rows SET uid = $uid WHERE table_name = 'lists' AND uid = (SELECT uid FROM lists WHERE name = $list);
            UPDATE sync_fields SET uid = $uid WHERE table_name = 'lists' AND uid = (SELECT uid FROM lists WHERE name = $list);
            UPDATE lists SET uid = $uid WHERE name = $list;
            UPDATE sync_clock SET applying = 0;
            """;
        command.Parameters.AddWithValue("$uid", uid);
        command.Parameters.AddWithValue("$list", list);
        command.ExecuteNonQuery();
    }
}
