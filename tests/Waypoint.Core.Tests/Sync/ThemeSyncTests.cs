using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// The look syncs: the accent (theme) and background (theme_background) picked on the PC go to the phones under the
/// PC's own keys, so a pick on any device shows on the others, newest pick winning.
/// </summary>
public sealed class ThemeSyncTests : IDisposable
{
    private const string Phone = "2f7ae4ac000000000000000000000000";

    private readonly TempDatabase _temp = new();

    public void Dispose() => _temp.Dispose();

    private Dictionary<string, string> SentPrefs()
    {
        var feed = _temp.Database.ReadSyncFeed(Phone, new SyncCursor("none", 0), 10_000, int.MaxValue);
        return feed.Records
            .Where(record => record.Table == "preferences" && record.Uid is "pref:theme" or "pref:theme_background")
            .ToDictionary(record => record.Uid, record => SyncJson.ToJson(record).ToJsonString());
    }

    [Fact]
    public void Both_keys_are_synced_preferences()
    {
        var preferences = SyncSchema.Shared.Table("preferences")!;
        Assert.Contains("theme", preferences.OnlyKeys);
        Assert.Contains("theme_background", preferences.OnlyKeys);
        var neverKeys = SyncVectors.Schema["tables"]!.AsArray().Single(table => table!["name"]!.GetValue<string>() == "preferences")!["never_keys"]!.AsObject();
        Assert.False(neverKeys.ContainsKey("theme"));
        Assert.False(neverKeys.ContainsKey("theme_background"));
    }

    [Fact]
    public void A_pick_goes_out_in_the_next_sync_batch()
    {
        _temp.Database.TurnSyncOn("a1a1a1a1000000000000000000000000", DateTimeOffset.UtcNow);
        _temp.Database.SetTheme("sepia");
        _temp.Database.SetTheme("teal");

        var sent = SentPrefs();
        Assert.Contains("\"sepia\"", sent["pref:theme_background"], StringComparison.Ordinal);
        Assert.Contains("\"teal\"", sent["pref:theme"], StringComparison.Ordinal);

        // A new pick is a newer value of the same record.
        _temp.Database.SetTheme("amber");
        Assert.Contains("\"amber\"", SentPrefs()["pref:theme"], StringComparison.Ordinal);
    }

    [Fact]
    public void A_look_picked_before_sync_was_on_carries_over()
    {
        _temp.Database.SetTheme("midnight");
        _temp.Database.SetTheme("mono");
        _temp.Database.TurnSyncOn("a1a1a1a1000000000000000000000000", DateTimeOffset.UtcNow);

        var sent = SentPrefs();
        Assert.Contains("\"midnight\"", sent["pref:theme_background"], StringComparison.Ordinal);
        Assert.Contains("\"mono\"", sent["pref:theme"], StringComparison.Ordinal);
    }
}
