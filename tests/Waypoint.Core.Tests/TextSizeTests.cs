using Waypoint.Core.Sync;
using Waypoint.Core.Theme;

namespace Waypoint.Core.Tests;

/// <summary>Settings, Look, Text size: four sizes, each device keeping its own.</summary>
public sealed class TextSizeTests : IDisposable
{
    private readonly TempDatabase _temp = new();

    public void Dispose() => _temp.Dispose();

    [Fact]
    public void The_four_sizes_are_the_phones_names_and_scales() =>
        Assert.Equal(
            [("small", "Small", 0.9), ("normal", "Normal", 1), ("large", "Large", 1.15), ("extra_large", "Extra large", 1.3)],
            TextSizes.All.Select(size => (size.Name, size.Label, size.Scale)));

    [Fact]
    public void Text_is_the_normal_size_until_another_is_picked()
    {
        Assert.Equal(TextSizes.Normal, _temp.Database.GetTextSize());

        foreach (var size in TextSizes.All)
        {
            _temp.Database.SetTextSize(size);
            Assert.Equal(size, _temp.Database.GetTextSize());
            Assert.Equal(size.Name, _temp.Database.GetPreference("text_size"));
        }
    }

    [Theory]
    [InlineData("")]
    [InlineData("huge")]
    [InlineData("1.3")]
    public void A_size_this_version_does_not_know_shows_as_normal(string saved)
    {
        _temp.Database.SetPreference("text_size", saved);
        Assert.Equal(TextSizes.Normal, _temp.Database.GetTextSize());
    }

    [Fact]
    public void The_size_stays_on_this_PC_when_the_look_syncs()
    {
        Assert.False(SyncSchema.Shared.Syncs("preferences", "pref:text_size"));

        _temp.Database.TurnSyncOn("a1a1a1a1000000000000000000000000", DateTimeOffset.UtcNow);
        _temp.Database.SetTheme("sepia");
        _temp.Database.SetTextSize(TextSizes.Large);

        var sent = _temp.Database.ReadSyncFeed("2f7ae4ac000000000000000000000000", new SyncCursor("none", 0), 10_000, int.MaxValue).Records.Select(record => record.Uid).ToList();
        Assert.Contains("pref:theme_background", sent);
        Assert.DoesNotContain("pref:text_size", sent);
    }
}
