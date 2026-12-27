namespace Waypoint.Core.Tests;

/// <summary>settings.json is edited by hand, so a slip in it never stops Waypoint from starting.</summary>
public sealed class WaypointSettingsTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-settings-{Guid.NewGuid():N}");

    public WaypointSettingsTests() => Directory.CreateDirectory(_folder);

    public void Dispose() => TempFolders.Delete(_folder);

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

    [Theory]
    [InlineData("""{ "schedule": { "meetings": [null] } }""", "entry 1", "is empty")]
    [InlineData("""{ "schedule": { "meetings": [{ "days": ["Monday"], "start": "09:00", "end": "10:00" }] } }""", "entry 1", "course")]
    [InlineData("""{ "schedule": { "meetings": [{ "course": "Made up 101", "days": ["Monday"] }, { "course": "Made up 102", "days": null }] } }""", "entry 2", "days")]
    public void A_class_that_cant_be_used_starts_with_defaults_and_says_which(string json, string which, string what)
    {
        var path = Write(json);

        var settings = WaypointSettings.Load(path, out var problem);

        Assert.Equal(new WaypointSettings { CouldNotBeRead = true }, settings);
        Assert.Contains(which, problem);
        Assert.Contains(what, problem);
        Assert.Equal(json, File.ReadAllText(path));
    }

    [Fact]
    public void Left_out_and_null_values_with_a_plain_meaning_are_filled_in()
    {
        var path = Write("""
            {
              "schedule": { "meetings": [{ "course": "Made up 101", "days": ["Monday"], "start": "09:00", "end": "10:00" }], "noClassDates": null },
              "bedtime": { "routineSteps": [null, "Water the plant"], "eveningStepName": null }
            }
            """);

        var settings = WaypointSettings.Load(path, out var problem);

        Assert.Null(problem);
        Assert.Equal("", Assert.Single(settings.Schedule!.Meetings).Room);
        Assert.Empty(settings.Schedule.NoClassDates);
        Assert.Equal(["Water the plant"], settings.Bedtime!.RoutineSteps!);
    }

    [Fact]
    public void No_file_is_no_problem()
    {
        var settings = WaypointSettings.Load(Path.Combine(_folder, "settings.json"), out var problem);

        Assert.Equal(new WaypointSettings(), settings);
        Assert.Null(problem);
    }
}
