using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>
/// The one-time move of classes into the regular schedule (docs/design/general-calendar-plan.md 4.3 steps 5 and 6), on a
/// made-up database: the classes of settings.json and the Settings page, the term's days, days with no class, and class
/// filters. A copy first, one write, once.
/// </summary>
public sealed class RegularScheduleMigrationTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 12, 10, 9, 0, 0);
    private static readonly ClassMeeting FileClass = new("CS 101", "ABC 100", [DayOfWeek.Monday, DayOfWeek.Wednesday], new TimeOnly(9, 0), new TimeOnly(10, 15), 20);
    private static readonly ClassMeeting PageClass = new("ENGL 101", "HUM 210", [DayOfWeek.Tuesday, DayOfWeek.Thursday], new TimeOnly(11, 0), new TimeOnly(12, 15), 10);

    private static readonly ClassSchedule File = new(new DateOnly(2026, 8, 24), new DateOnly(2026, 12, 18), [FileClass], [new DateOnly(2026, 11, 26)], 15);

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-schedule-{Guid.NewGuid()}");
    private readonly string _path;

    public RegularScheduleMigrationTests()
    {
        Directory.CreateDirectory(_folder);
        _path = Path.Combine(_folder, "waypoint.db");
    }

    public void Dispose()
    {
        WaypointDatabase.ScheduleMigrationStep = null;
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    private string Dump(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        using var reader = command.ExecuteReader();
        var text = new System.Text.StringBuilder();
        while (reader.Read())
        {
            for (var i = 0; i < reader.FieldCount; i++)
            {
                text.Append(reader.IsDBNull(i) ? "null" : reader.GetValue(i)).Append('|');
            }

            text.Append('\n');
        }

        return text.ToString();
    }

    /// <summary>A database as the classes left it: the page's list saved over the file's, and a class filter.</summary>
    private WaypointDatabase OldClasses()
    {
        var database = new WaypointDatabase(_path);
        ClassSetup.Save(database, new ClassesForm(new DateOnly(2026, 8, 24), new DateOnly(2026, 12, 18), [FileClass, PageClass]));
        using var connection = new SqliteConnection($"Data Source={_path};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO todo_filters (name, source, course, position) VALUES ('CS 101', 'Class', 'CS 101', 0)";
        command.ExecuteNonQuery();
        return database;
    }

    [Fact]
    public void Classes_become_class_entries_with_their_term_and_skipped_days_and_filters_become_groups()
    {
        var database = OldClasses();

        Assert.Equal(2, database.ImportClasses(File, Now));

        var entries = database.GetRegularSchedule();
        Assert.Equal(["CS 101", "ENGL 101"], entries.Select(entry => entry.Course));
        var first = entries[0];
        Assert.Equal((EventType.Class, "ABC 100", 20, true, true), (first.Type, first.Room, first.TravelMinutes, first.LeaveAlerts, first.PlanNight));
        Assert.Equal((new DateOnly(2026, 8, 24), new DateOnly(2026, 12, 18)), (first.StartsOn, first.EndsOn));
        Assert.Equal([new DateOnly(2026, 11, 26)], first.SkipDates!);
        Assert.Equal("Monday,Wednesday|09:00|10:15|\nTuesday,Thursday|11:00|12:15|\n", Dump("SELECT days, start_time, end_time FROM regular_schedule ORDER BY position"));
        Assert.Equal("Group|\n", Dump("SELECT source FROM todo_filters WHERE course = 'CS 101'"));
        database.ScheduleCourses = ["CS 101"];
        Assert.Equal(FilterSource.Group, database.GetToDoFilters().First(filter => filter.Course == "CS 101").Source);
        Assert.Equal("1", database.GetPreference(WaypointDatabase.ScheduleMigrationKey));

        // The old preference stays, unread, for an older build.
        Assert.NotNull(database.GetPreference(ClassSetup.Preference));
    }

    [Fact]
    public void Times_and_bedtime_are_the_same_before_and_after_for_two_weeks_of_made_up_mornings()
    {
        var database = OldClasses();
        var before = ClassSetup.Combine(File, database);
        database.ImportClasses(File, Now);
        var after = RegularSchedule.ToSchedule(database.GetRegularSchedule(), File);

        var bedtimeBefore = new BedtimeSchedule(new BedtimeSettings(), before);
        var bedtimeAfter = new BedtimeSchedule(new BedtimeSettings(), after);
        for (var day = new DateOnly(2026, 11, 20); day < new DateOnly(2026, 12, 4); day = day.AddDays(1))
        {
            Assert.Equal(before.GetClasses(day).Select(occurrence => occurrence.Start), after.GetClasses(day).Select(occurrence => occurrence.Start));
            Assert.Equal(bedtimeBefore.GetPlan(day.ToDateTime(new TimeOnly(20, 0))).Bedtime, bedtimeAfter.GetPlan(day.ToDateTime(new TimeOnly(20, 0))).Bedtime);
            var morning = day.ToDateTime(new TimeOnly(7, 0));
            Assert.Equal(before.GetNextClass(morning)?.Start, after.GetNextClass(morning, meeting => meeting.GetsLeaveAlerts)?.Start);
        }

        Assert.Equal(before.FirstWarningMinutes, after.FirstWarningMinutes);
    }

    [Fact]
    public void A_copy_is_made_first_and_kept_apart()
    {
        var database = OldClasses();
        database.ImportClasses(File, Now);

        var copy = database.GetBackups().Single();
        Assert.True(copy.KeptApart);
        Assert.EndsWith("-before-schedule.db", copy.Path);
    }

    [Fact]
    public void Running_it_again_changes_nothing()
    {
        var database = OldClasses();
        database.ImportClasses(File, Now);
        var after = Dump("SELECT * FROM regular_schedule ORDER BY id") + Dump("SELECT * FROM todo_filters ORDER BY id");

        Assert.Equal(0, database.ImportClasses(File, Now.AddDays(1)));
        Assert.Equal(0, new WaypointDatabase(_path).ImportClasses(File, Now.AddDays(1)));

        Assert.Equal(after, Dump("SELECT * FROM regular_schedule ORDER BY id") + Dump("SELECT * FROM todo_filters ORDER BY id"));
        Assert.Single(database.GetBackups());
    }

    [Theory]
    [InlineData("classes")]
    [InlineData("filters")]
    [InlineData("done")]
    public void A_failure_partway_changes_nothing_and_the_next_start_works(string step)
    {
        var database = OldClasses();
        var before = Dump("SELECT * FROM regular_schedule") + Dump("SELECT * FROM todo_filters") + Dump("SELECT key, value FROM preferences ORDER BY key");
        WaypointDatabase.ScheduleMigrationStep = (path, at) =>
        {
            if (path == Path.GetFullPath(_path) && at == step)
            {
                throw new IOException("Made up failure");
            }
        };

        Assert.Throws<IOException>(() => database.ImportClasses(File, Now));
        WaypointDatabase.ScheduleMigrationStep = null;
        Assert.Equal(before, Dump("SELECT * FROM regular_schedule") + Dump("SELECT * FROM todo_filters") + Dump("SELECT key, value FROM preferences ORDER BY key"));

        Assert.Equal(2, database.ImportClasses(File, Now));
        Assert.Equal(2, database.GetRegularSchedule().Count);
    }

    [Fact]
    public void Only_the_files_classes_move_when_the_page_never_saved_any_and_nothing_to_move_makes_no_copy()
    {
        var database = new WaypointDatabase(_path);
        Assert.Equal(1, database.ImportClasses(File, Now));
        Assert.Equal("CS 101", database.GetRegularSchedule().Single().Course);

        SqliteConnection.ClearAllPools();
        Directory.CreateDirectory(Path.Combine(_folder, "other"));
        var other = Path.Combine(_folder, "other", "empty.db");
        var empty = new WaypointDatabase(other);
        Assert.Equal(0, empty.ImportClasses(null, Now));
        Assert.Empty(empty.GetBackups());
        Assert.Equal("1", empty.GetPreference(WaypointDatabase.ScheduleMigrationKey));
    }

    [Fact]
    public void A_class_the_phone_already_sent_is_not_added_twice()
    {
        var database = OldClasses();
        database.TurnSyncOn(new string('a', 32), DateTimeOffset.UtcNow);
        using (var connection = new SqliteConnection($"Data Source={_path};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = """
                INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ('regular_schedule', '7c000000-0000-4000-8000-0000000000a1',
                '{"t":"regular_schedule","u":"7c000000-0000-4000-8000-0000000000a1","born":"1796850000000-0000-77d0e1aa","gone":null,"g":{"name":{"s":"1796850000000-0000-77d0e1aa","v":{"name":"cs 101"}},"days":{"s":"1796850000000-0000-77d0e1aa","v":{"days":"Wednesday,Monday"}},"times":{"s":"1796850000000-0000-77d0e1aa","v":{"start_time":"09:00","end_time":"10:15"}},"removed":{"s":"1796850000000-0000-77d0e1aa","v":{"removed_at":null}}}}',
                NULL)
                """;
            command.ExecuteNonQuery();
        }

        Assert.Equal(1, database.ImportClasses(File, Now));
        Assert.Equal(["ENGL 101"], database.GetRegularSchedule().Select(entry => entry.Course));
    }
}
