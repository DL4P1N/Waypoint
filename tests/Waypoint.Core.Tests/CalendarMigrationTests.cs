using System.Text;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// The one-time move from the single calendar feed to calendars (docs/design/general-calendar-plan.md 4.3 and 4.5). Every
/// database here is built in code with made-up data, in the shape the PC kept before calendars.
/// </summary>
public sealed class CalendarMigrationTests : IDisposable
{
    private const string FeedLink = "https://example.instructure.com/feeds/calendars/user_made_up.ics";

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-calendars-{Guid.NewGuid()}");
    private readonly string _path;

    public CalendarMigrationTests()
    {
        Directory.CreateDirectory(_folder);
        _path = Path.Combine(_folder, "waypoint.db");
    }

    public void Dispose()
    {
        WaypointDatabase.CalendarMigrationStep = null;
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    /// <summary>
    /// The old tables the move reads, as the PC made them before calendars, with six made-up feed events: one done,
    /// one moved, one with planned nudges and their reminders, one with a step, one past, and office hours.
    /// </summary>
    private void BuildOldDatabase(bool withLink = true, bool withEvents = true)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        var sql = new StringBuilder("""
            CREATE TABLE captures (id INTEGER PRIMARY KEY, text TEXT NOT NULL, created_at TEXT NOT NULL, sorted_at TEXT);
            CREATE TABLE items (id INTEGER PRIMARY KEY, capture_id INTEGER NOT NULL REFERENCES captures(id), kind TEXT NOT NULL, title TEXT NOT NULL,
                due_date TEXT, amount_cents INTEGER, done INTEGER NOT NULL DEFAULT 0, parent_event_id INTEGER);
            CREATE TABLE calendar_events (id INTEGER PRIMARY KEY, uid TEXT NOT NULL UNIQUE, title TEXT NOT NULL, course TEXT, due_date TEXT NOT NULL,
                due_at TEXT, done INTEGER NOT NULL DEFAULT 0, done_at TEXT, nudges TEXT, canceled INTEGER NOT NULL DEFAULT 0, due_override TEXT,
                due_override_at TEXT, reopened INTEGER NOT NULL DEFAULT 0);
            CREATE TABLE calendar_reminders (id INTEGER PRIMARY KEY, event_id INTEGER NOT NULL REFERENCES calendar_events(id), remind_at TEXT NOT NULL,
                message TEXT, follow_up INTEGER NOT NULL DEFAULT 0);
            CREATE TABLE item_history (id INTEGER PRIMARY KEY, happened_at TEXT NOT NULL, action TEXT NOT NULL, source TEXT NOT NULL, item_id INTEGER NOT NULL,
                kind TEXT NOT NULL, title TEXT NOT NULL, course TEXT, due_date TEXT, next_due_date TEXT, reminders TEXT, undoes_id INTEGER);
            CREATE TABLE preferences (key TEXT PRIMARY KEY, value TEXT NOT NULL);
            """);
        if (withLink)
        {
            sql.Append($"INSERT INTO preferences VALUES ('calendar_feed_url', '{FeedLink}');");
        }

        if (withEvents)
        {
            sql.Append("""
                INSERT INTO calendar_events (id, uid, title, course, due_date, due_at, done, done_at) VALUES
                    (11, 'made-up-1', 'Made up essay', 'MADE 101', '2030-03-04', NULL, 1, '2030-03-01T10:00:00');
                INSERT INTO calendar_events (id, uid, title, course, due_date, due_at, due_override, due_override_at) VALUES
                    (12, 'made-up-2', 'Made up lab', 'MADE 102', '2030-03-05', '2030-03-05T23:59:00.0000000-06:00', '2030-03-07', NULL);
                INSERT INTO calendar_events (id, uid, title, course, due_date, nudges) VALUES (13, 'made-up-3', 'Made up quiz', 'MADE 101', '2030-03-06', 'planned');
                INSERT INTO calendar_events (id, uid, title, course, due_date) VALUES (14, 'made-up-4', 'Made up project', 'MADE 102', '2030-03-08');
                INSERT INTO calendar_events (id, uid, title, course, due_date) VALUES (15, 'made-up-5', 'Made up old reading', NULL, '2020-01-02');
                INSERT INTO calendar_events (id, uid, title, course, due_date, due_at) VALUES (16, 'made-up-6', 'Office Hours with Made Up Tutor', 'MADE 101', '2030-03-03', '2030-03-03T15:00:00.0000000-06:00');
                INSERT INTO calendar_reminders (id, event_id, remind_at, message) VALUES (21, 13, '2030-03-05T19:00:00', 'Start the made up quiz'), (22, 13, '2030-03-06T09:00:00', NULL);
                INSERT INTO captures (id, text, created_at) VALUES (31, 'made up step', '2030-03-01T09:00:00');
                INSERT INTO items (id, capture_id, kind, title, parent_event_id) VALUES (41, 31, 'Task', 'Outline the made up project', 14);
                INSERT INTO item_history (id, happened_at, action, source, item_id, kind, title, course, due_date) VALUES
                    (51, '2030-03-01T10:00:00', 'Done', 'Calendar', 11, 'Deadline', 'Made up essay', 'MADE 101', '2030-03-04');
                """);
        }

        using var command = connection.CreateCommand();
        command.CommandText = sql.ToString();
        command.ExecuteNonQuery();
    }

    private string Dump(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        using var reader = command.ExecuteReader();
        var text = new StringBuilder();
        while (reader.Read())
        {
            for (var index = 0; index < reader.FieldCount; index++)
            {
                text.Append(reader.IsDBNull(index) ? "null" : reader.GetValue(index).ToString()).Append('|');
            }

            text.Append('\n');
        }

        return text.ToString();
    }

    /// <summary>The old tables the move changes, their definitions and rows, and the preferences.</summary>
    private string OldState() =>
        Dump("SELECT name, sql FROM sqlite_master WHERE tbl_name IN ('calendar_events', 'calendar_reminders') ORDER BY name")
        + Dump("SELECT * FROM calendar_events ORDER BY id") + Dump("SELECT * FROM calendar_reminders ORDER BY id") + Dump("SELECT * FROM preferences ORDER BY key");

    [Fact]
    public void Every_id_done_mark_moved_date_reminder_step_and_history_line_comes_through()
    {
        BuildOldDatabase();
        var database = new WaypointDatabase(_path);

        Assert.Equal(
            "11|made-up-1||Made up essay|MADE 101|2030-03-04|null|1|2030-03-01T10:00:00|null|0|null|null|0|Deadline|old|made-up-1|\n"
            + "12|made-up-2||Made up lab|MADE 102|2030-03-05|2030-03-05T23:59:00.0000000-06:00|0|null|null|0|2030-03-07|null|0|Deadline|old|made-up-2|\n"
            + "13|made-up-3||Made up quiz|MADE 101|2030-03-06|null|0|null|planned|0|null|null|0|Deadline|old|made-up-3|\n"
            + "14|made-up-4||Made up project|MADE 102|2030-03-08|null|0|null|null|0|null|null|0|Deadline|old|made-up-4|\n"
            + "15|made-up-5||Made up old reading|null|2020-01-02|null|0|null|null|0|null|null|0|Deadline|old|made-up-5|\n"
            + "16|made-up-6||Office Hours with Made Up Tutor|MADE 101|2030-03-03|2030-03-03T15:00:00.0000000-06:00|0|null|null|0|null|null|0|Event|old|made-up-6|\n",
            Dump("""
                SELECT id, event_uid, occurrence, title, course, due_date, due_at, done, done_at, nudges, canceled, due_override, due_override_at, reopened,
                       type, type_source, uid
                FROM calendar_events ORDER BY id
                """));
        Assert.Equal(6, Dump("SELECT calendar_id FROM calendar_events WHERE calendar_id = 1").Split('\n', StringSplitOptions.RemoveEmptyEntries).Length);
        Assert.Equal("21|13|2030-03-05T19:00:00|Start the made up quiz|\n22|13|2030-03-06T09:00:00|null|\n", Dump("SELECT id, event_id, remind_at, message FROM calendar_reminders ORDER BY id"));
        Assert.Equal("14|\n", Dump("SELECT parent_event_id FROM items WHERE id = 41"));
        Assert.Equal("51|Calendar|11|\n", Dump("SELECT id, source, item_id FROM item_history WHERE id = 51"));
        Assert.Equal("", Dump("PRAGMA foreign_key_check"));

        var calendar = database.GetCalendars().Single();
        Assert.Equal((1L, "Canvas", "example.instructure.com", (EventType?)EventType.Deadline, true, true, false), (calendar.Id, calendar.Name, calendar.Host, calendar.Usually, calendar.HasLink, calendar.Reminders, calendar.LeaveAlerts));
        Assert.Equal(FeedLink, database.GetCalendarLink(1));

        // Old preferences stay, unread, for an older build.
        Assert.Equal(FeedLink, database.GetPreference("calendar_feed_url"));
        Assert.Equal("1", database.GetPreference(WaypointDatabase.CalendarsMigrationKey));

        // A moved event still shows on its moved date, and the step still points at its event.
        var lab = database.GetOpenItems().Single(item => item.Title == "Made up lab");
        Assert.Equal(new DateOnly(2030, 3, 7), lab.DueDate);
        Assert.True(database.IsMovedFromFeed(lab));
    }

    [Fact]
    public void A_copy_is_made_first_and_kept_apart_from_the_daily_ones()
    {
        BuildOldDatabase();
        var database = new WaypointDatabase(_path);

        var copy = database.GetBackups().Single();
        Assert.True(copy.BeforeCalendars);
        Assert.True(copy.KeptApart);
        using var connection = new SqliteConnection($"Data Source={copy.Path};Mode=ReadOnly;Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT COUNT(*) FROM pragma_table_info('calendar_events') WHERE name = 'event_uid'";
        Assert.Equal(0L, command.ExecuteScalar());
    }

    [Fact]
    public void Running_it_again_changes_nothing()
    {
        BuildOldDatabase();
        _ = new WaypointDatabase(_path);
        var after = Dump("SELECT * FROM calendar_events ORDER BY id") + Dump("SELECT id, name, url FROM calendars") + Dump("SELECT * FROM calendar_reminders");
        SqliteConnection.ClearAllPools();

        _ = new WaypointDatabase(_path);

        Assert.Equal(after, Dump("SELECT * FROM calendar_events ORDER BY id") + Dump("SELECT id, name, url FROM calendars") + Dump("SELECT * FROM calendar_reminders"));
    }

    [Theory]
    [InlineData("calendar")]
    [InlineData("rebuild")]
    [InlineData("swap")]
    [InlineData("check")]
    public void A_failure_partway_leaves_the_old_tables_as_they_were_and_the_next_start_works(string step)
    {
        BuildOldDatabase();
        var before = OldState();
        WaypointDatabase.CalendarMigrationStep = (path, at) =>
        {
            if (path == Path.GetFullPath(_path) && at == step)
            {
                throw new IOException("Made up failure");
            }
        };

        Assert.Throws<IOException>(() => new WaypointDatabase(_path));
        WaypointDatabase.CalendarMigrationStep = null;
        Assert.Equal(before, OldState());

        var database = new WaypointDatabase(_path);
        Assert.Single(database.GetCalendars());
        Assert.Equal("6|\n", Dump("SELECT COUNT(*) FROM calendar_events WHERE calendar_id = 1 AND event_uid LIKE 'made-up-%'"));
        Assert.Equal("1", database.GetPreference(WaypointDatabase.CalendarsMigrationKey));
    }

    [Fact]
    public void Events_kept_from_a_removed_link_go_in_an_earlier_calendar_that_a_setup_file_link_takes_over()
    {
        BuildOldDatabase(withLink: false);
        var database = new WaypointDatabase(_path);

        var earlier = database.GetCalendars().Single();
        Assert.Equal((CalendarLinks.EarlierName, false), (earlier.Name, earlier.HasLink));
        Assert.Equal($"{earlier.Id}|6|\n", Dump("SELECT calendar_id, COUNT(*) FROM calendar_events GROUP BY calendar_id"));

        // settings.json's calendarFeedUrl is what the old feed read, so its calendar is the one that gets it.
        database.AdoptSetupFileCalendar("webcal://made-up.example.test/feed.ics", DateTime.Now);
        var adopted = database.GetCalendars().Single();
        Assert.Equal((earlier.Id, "Calendar", "made-up.example.test", true, true), (adopted.Id, adopted.Name, adopted.Host, adopted.HasLink, adopted.FromSetupFile));
        Assert.Equal(EventType.Deadline, adopted.Usually);
    }

    [Fact]
    public void A_setup_file_link_with_nothing_before_it_is_a_new_calendar_from_the_setup_file()
    {
        BuildOldDatabase(withLink: false, withEvents: false);
        var database = new WaypointDatabase(_path);
        Assert.Empty(database.GetCalendars());
        Assert.Empty(database.GetBackups());

        database.AdoptSetupFileCalendar(FeedLink, DateTime.Now);
        database.AdoptSetupFileCalendar("https://example.test/another-made-up.ics", DateTime.Now);

        var calendar = database.GetCalendars().Single();
        Assert.Equal(("Canvas", true, (EventType?)EventType.Deadline), (calendar.Name, calendar.FromSetupFile, calendar.Usually));
    }

    [Fact]
    public void A_new_database_starts_with_the_new_tables_and_no_calendar()
    {
        var database = new WaypointDatabase(_path);

        Assert.Empty(database.GetCalendars());
        Assert.Equal("1", database.GetPreference(WaypointDatabase.CalendarsMigrationKey));
        Assert.Equal("event_uid|\n", Dump("SELECT name FROM pragma_table_info('calendar_events') WHERE name = 'event_uid'"));
        Assert.Empty(database.GetBackups());
    }
}
