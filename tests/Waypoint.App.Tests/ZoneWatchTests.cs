using Waypoint.App;

namespace Waypoint.App.Tests;

public sealed class ZoneWatchTests
{
    [Fact]
    public void Moving_to_another_zone_has_it_read_again_before_the_page_is_drawn_and_nothing_else_does()
    {
        var zone = "Central Standard Time|0";
        var said = new List<string>();
        using var watch = new ZoneWatch(() => said.Add("drawn"), () => zone, () => said.Add("read again"), watch: false);

        watch.Check();
        Assert.Empty(said);

        zone = "Eastern Standard Time|0";
        watch.Check();
        watch.Check();
        Assert.Equal(["read again", "drawn"], said);
    }

    [Fact]
    public void Windows_own_zone_can_be_read_and_is_the_one_in_use()
    {
        var drawn = 0;
        var before = TimeZoneInfo.Local;
        using var watch = new ZoneWatch(() => drawn++, watch: false);
        watch.Check();

        // Nothing moved, so the zone .NET keeps is left alone.
        Assert.Equal(0, drawn);
        Assert.Same(before, TimeZoneInfo.Local);
    }
}
