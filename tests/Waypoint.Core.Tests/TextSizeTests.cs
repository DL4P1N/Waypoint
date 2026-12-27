using Waypoint.Core.Capture;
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

    [Theory]
    [InlineData("normal", "bigger", "large")]
    [InlineData("large", "Bigger", "extra_large")]
    [InlineData("large", "a bit smaller", "normal")]
    [InlineData("normal", "smaller", "small")]
    [InlineData("small", "extra large", "extra_large")]
    [InlineData("small", "Extra Large text", "extra_large")]
    [InlineData("small", "the largest", "extra_large")]
    [InlineData("large", "normal", "normal")]
    [InlineData("normal", "large", "large")]
    [InlineData("normal", "small", "small")]
    public void Ask_sets_the_size_by_name_or_one_step_up_or_down(string from, string asked, string to)
    {
        _temp.Database.SetTextSize(TextSizes.Find(from));

        var reply = AssistantOps.Apply(new AssistantOp(AssistantOpKind.TextSizeSet, asked), _temp.Database, 0, DateTime.Now);

        Assert.Equal(to, _temp.Database.GetTextSize().Name);
        Assert.Equal($"Text size is {TextSizes.Find(to).Label} now. You can change it under Settings, Look.", reply.Text);
    }

    [Theory]
    [InlineData("extra_large", "bigger", "Text size is already Extra large, the largest there is.")]
    [InlineData("small", "smaller", "Text size is already Small, the smallest there is.")]
    [InlineData("large", "large", "Text size is already Large.")]
    [InlineData("large", null, "The text sizes are Small, Normal, Large, and Extra large. It's Large now.")]
    [InlineData("large", "sparkly", "The text sizes are Small, Normal, Large, and Extra large. It's Large now.")]
    public void Ask_says_so_when_there_is_nothing_to_change(string from, string? asked, string said)
    {
        _temp.Database.SetTextSize(TextSizes.Find(from));

        var reply = AssistantOps.Apply(new AssistantOp(AssistantOpKind.TextSizeSet, asked), _temp.Database, 0, DateTime.Now);

        Assert.Equal(from, _temp.Database.GetTextSize().Name);
        Assert.Equal(said, reply.Text);
        Assert.True(reply.IsAnswer);
    }

    [Fact]
    public void The_sorter_is_told_how_to_change_the_text_size()
    {
        Assert.Contains("\"text_size_set\"", AiSorter.Schema);
        Assert.True(AssistantOps.TryParseKind("text_size_set", out var kind));
        Assert.Equal(AssistantOpKind.TextSizeSet, kind);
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
