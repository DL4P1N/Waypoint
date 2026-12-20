namespace Waypoint.Core.Tests;

/// <summary>settings.json is edited by hand, so a slip in it never stops Waypoint from starting.</summary>
public sealed class WaypointSettingsTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-settings-{Guid.NewGuid():N}");

    public WaypointSettingsTests() => Directory.CreateDirectory(_folder);

    public void Dispose() => Directory.Delete(_folder, recursive: true);

    private string Write(string json)
    {
        var path = Path.Combine(_folder, "settings.json");
        File.WriteAllText(path, json);
        return path;
    }

    [Fact]
    public void Comments_and_trailing_commas_are_allowed()
    {
        var path = Write("""
            {
              // Made-up times for the test.
              "briefingTime": "08:15",
              "workCommuteMinutes": 25, /* minutes */
            }
            """);

        var settings = WaypointSettings.Load(path, out var problem);

        Assert.Null(problem);
        Assert.Equal(new TimeOnly(8, 15), settings.BriefingTime);
        Assert.Equal(25, settings.WorkCommuteMinutes);
    }

    [Fact]
    public void A_broken_file_starts_with_defaults_says_where_and_is_left_as_it_was()
    {
        const string Broken = "{\n  \"briefingTime\": \"08:15\"\n  \"workCommuteMinutes\": 25\n}\n";
        var path = Write(Broken);

        var settings = WaypointSettings.Load(path, out var problem);

        Assert.Equal(new WaypointSettings { CouldNotBeRead = true }, settings);
        Assert.NotNull(problem);
        Assert.Contains("settings.json", problem);
        Assert.Contains("line 3", problem);
        Assert.Equal(Broken, File.ReadAllText(path));
    }

    [Fact]
    public void A_value_of_the_wrong_kind_starts_with_defaults_too()
    {
        var path = Write("""{ "workCommuteMinutes": "half an hour" }""");

        var settings = WaypointSettings.Load(path, out var problem);

        Assert.Equal(new WaypointSettings { CouldNotBeRead = true }, settings);
        Assert.Contains("line 1", problem);
    }

    [Fact]
    public void No_file_is_no_problem()
    {
        var settings = WaypointSettings.Load(Path.Combine(_folder, "settings.json"), out var problem);

        Assert.Equal(new WaypointSettings(), settings);
        Assert.Null(problem);
    }
}
