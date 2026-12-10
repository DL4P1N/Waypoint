using Microsoft.Data.Sqlite;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;

namespace Waypoint.Core.Tests;

/// <summary>A PC whose settings.json still says server mode starts on its own data and says so once.</summary>
public sealed class RetiredServerModeTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-retired-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public RetiredServerModeTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    [Theory]
    [InlineData("""{"server": {"address": "http://192.0.2.10:5280", "mode": "Server"}}""", true)]
    [InlineData("""{"Server": {"Mode": "server"}}""", true)]
    [InlineData("""{"server": {"mode": 1}}""", true)]
    [InlineData("""{"server": {"address": "http://192.0.2.10:5280", "mode": "Local"}}""", false)]
    [InlineData("""{"server": {"address": "http://192.0.2.10:5280"}}""", false)]
    [InlineData("""{"server": null}""", false)]
    [InlineData("""{}""", false)]
    public void The_old_server_part_of_settings_is_read_without_stopping_anything(string json, bool wasOn)
    {
        var settings = WaypointSettings.Parse(json);

        Assert.Equal(wasOn, RetiredServerMode.WasOn(settings.Server));
    }

    [Fact]
    public void A_PC_set_to_server_mode_is_told_once()
    {
        var now = new DateTimeOffset(2026, 11, 20, 12, 0, 0, TimeSpan.Zero);

        Assert.True(RetiredServerMode.Started(_database, settingsSayServer: true, now));
        Assert.False(RetiredServerMode.Started(_database, settingsSayServer: true, now.AddDays(1)));
        Assert.DoesNotContain("—", RetiredServerMode.Notice);
    }

    [Fact]
    public void A_PC_that_last_ran_in_server_mode_starts_Discord_from_now_so_old_captures_are_not_replayed()
    {
        _database.SetPreference(DiscordBridge.LastMessageKey, "1000");
        _database.SetPreference(DiscordBridge.LastAlertKey, "1000");
        _database.SetPreference(RetiredServerMode.LastModeKey, "server");
        var now = new DateTimeOffset(2026, 11, 20, 12, 0, 0, TimeSpan.Zero);

        Assert.True(RetiredServerMode.Started(_database, settingsSayServer: true, now));

        var expected = RetiredServerMode.Snowflake(now).ToString();
        Assert.Equal(expected, _database.GetPreference(DiscordBridge.LastMessageKey));
        Assert.Equal(expected, _database.GetPreference(DiscordBridge.LastAlertKey));
        Assert.False(RetiredServerMode.Started(_database, settingsSayServer: true, now.AddDays(1)));
        Assert.Equal(expected, _database.GetPreference(DiscordBridge.LastMessageKey));
    }

    [Fact]
    public void A_PC_that_was_never_in_server_mode_keeps_its_place_in_Discord_and_hears_nothing()
    {
        _database.SetPreference(DiscordBridge.LastMessageKey, "1000");

        Assert.False(RetiredServerMode.Started(_database, settingsSayServer: false, DateTimeOffset.Now));
        Assert.Equal("1000", _database.GetPreference(DiscordBridge.LastMessageKey));
    }

    [Fact]
    public void A_snowflake_is_Discords_id_for_a_moment()
    {
        // Discord's own example: 175928847299117063 was made at 2016-04-30 11:18:25.796 UTC.
        Assert.Equal(175928847299117063UL >> 22, RetiredServerMode.Snowflake(DateTimeOffset.Parse("2016-04-30T11:18:25.796Z")) >> 22);
    }
}
