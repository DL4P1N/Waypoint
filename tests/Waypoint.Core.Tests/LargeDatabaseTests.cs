using System.Diagnostics;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Calendar;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;

namespace Waypoint.Core.Tests;

/// <summary>
/// What a page or an import costs once years of made-up things are kept. Each counts the processor time of its own
/// thread, never the clock, beside a fixed piece of SQL timed the same way, since a busy computer's processor is slower
/// too, and they run by themselves once the other tests are done. The limits are far above what each takes and far below
/// what reading whole tables did.
/// </summary>
[Collection(TimedTests.Name)]
public sealed class LargeDatabaseTests : IDisposable
{
    private readonly TempDatabase _place = new();
    private readonly DateOnly _today = DateOnly.FromDateTime(DateTime.Now);

    private WaypointDatabase Database => _place.Database;

    public void Dispose() => _place.Dispose();

    /// <summary>Runs SQL after filling the table n with 1 to <paramref name="count"/>.</summary>
    private void Fill(int count, string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            BEGIN;
            CREATE TEMP TABLE n (x INTEGER PRIMARY KEY);
            WITH RECURSIVE g(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM g WHERE x < {count}) INSERT INTO n SELECT x FROM g;
            {sql}
            DROP TABLE n;
            COMMIT;
            """;
        command.ExecuteNonQuery();
    }

    /// <summary>Fails when something takes more than <paramref name="yardsticks"/> times the work of <see cref="Yardstick"/>.</summary>
    private static void TakesUnder(double yardsticks, Action action)
    {
        var before = Took(Yardstick);
        var took = Took(action);
        var yardstick = Math.Max(before, Took(Yardstick));
        Assert.True(took < yardsticks * yardstick, $"Took {took / yardstick:0.0} yardsticks ({took:0} ms of processor time, {yardstick:0} ms for one).");
    }

    /// <summary>Has SQLite make and measure 300,000 short texts, about 0.1 s of work on an idle computer.</summary>
    private static void Yardstick()
    {
        using var connection = new SqliteConnection("Data Source=:memory:");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "WITH RECURSIVE g(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM g WHERE x < 300000) SELECT SUM(LENGTH(x || ' made up')) FROM g";
        command.ExecuteScalar();
    }

    private static double Took(Action action)
    {
        var watch = Stopwatch.StartNew();
        var before = SyncRestoreTests.ThreadCpuTime();
        action();
        return (SyncRestoreTests.ThreadCpuTime() - before ?? watch.Elapsed).TotalMilliseconds;
    }

    [Fact]
    public void Years_of_calendar_events_do_not_slow_down_the_ones_that_show()
    {
        for (var calendar = 0; calendar < 5; calendar++)
        {
            Database.AddCalendar($"Made up {calendar}", "", EventType.Deadline, DateTime.Now);
        }

        Fill(12_000, """
            INSERT INTO calendar_events (calendar_id, event_uid, occurrence, title, course, due_date, type)
            SELECT 1 + x % 5, 'made-up-' || x, '', 'Made up reading ' || x, 'MADE ' || (100 + x % 30),
                   CASE WHEN x <= 300 THEN date('now', '+' || (2 + x % 30) || ' days') ELSE date('now', '-' || (40 + x % 900) || ' days') END, 'Deadline' FROM n;
            """);

        TakesUnder(6, () => Assert.Equal(300, Database.GetOpenItems().Count));
        TakesUnder(6, () => Assert.Equal(30, Database.GetCalendarFilters().Sum(filter => filter.Groups!.Count)));
    }

    /// <summary>3,000 notes, every tenth one about 50 KB, as a recorded lecture's is.</summary>
    private void FillNotes() => Fill(3_000, """
        INSERT INTO captures (id, text, created_at, sorted_at) SELECT 100000 + x, 'made up', '2026-01-01T09:00:00.0000000-06:00', '2026-01-01T09:00:00.0000000-06:00' FROM n;
        INSERT INTO items (capture_id, kind, title, body)
        SELECT 100000 + x, 'Note', 'Made up lecture ' || x, 'Opening words ' || x || char(10) || CASE WHEN x % 10 = 0 THEN replace(hex(zeroblob(3200)), '00', 'more made up ab' || char(10)) ELSE 'short' END FROM n;
        """);

    [Fact]
    public void What_the_sorter_is_shown_of_the_notes_stops_at_enough_of_them()
    {
        FillNotes();
        var id = Database.CreateNote("Made up errands", "Dentist: bring the FORM " + new string('x', 700), DateTime.Now);
        Database.CreateNote("Made up café", "Ask for the été menu", DateTime.Now);
        var before = GC.GetAllocatedBytesForCurrentThread();

        Assert.Equal(5, Database.GetEditedNotesMentioning("opening").Count);

        // Reading every note's text made about 30 MB of it.
        Assert.True(GC.GetAllocatedBytesForCurrentThread() - before < 2_000_000);
        var found = Database.GetEditedNotesMentioning("call the dentist friday 3pm");
        Assert.Equal(id, Assert.Single(found).Id);
        Assert.Equal(600, found[0].Body.Length);
        Assert.Equal("Made up café", Assert.Single(Database.GetEditedNotesMentioning("ÉTÉ plans")).Title);
        Assert.Empty(Database.GetEditedNotesMentioning("the"));
    }

    [Fact]
    public void The_notes_list_shows_the_same_lines_without_reading_every_note()
    {
        FillNotes();
        var title = "Made up heading";
        var blanks = new string('\n', NoteListing.StartLength + 50);
        foreach (var body in new[]
        {
            "", title, $"# {title}\n\nFirst **bold** line", blanks + "After the blanks", $"{title}\n{new string('w', 5000)}\nmore",
            $"   {new string('w', 5000)}", $"{title}\n---\n" + new string('-', 2000) + "\nend", string.Concat(Enumerable.Repeat(title + "\r\n", 200)) + "Found at last",
            $"{new string('w', NoteListing.StartLength - 3)}\nnext", new string(' ', 990) + "short start of a line that goes on",
        })
        {
            Database.CreateNote(title, body, DateTime.Now);
        }

        var whole = Database.GetNotes();
        var before = GC.GetAllocatedBytesForCurrentThread();
        var list = Database.GetNoteList();

        // Every note's text is about 30 MB of it.
        Assert.True(GC.GetAllocatedBytesForCurrentThread() - before < 10_000_000);
        Assert.Equal(whole.Select(note => (note.Id, note.Title, NoteListing.Preview(note.Title, note.Body))), list.Select(note => (note.Id, note.Title, NoteListing.Preview(note.Title, note.Body))));

        var folder = Database.CreateNoteFolder("Made up folder", null, DateTime.Now).Id;
        Database.MoveNoteToFolder(whole[0].Id, folder);
        Assert.Equal([whole[0].Id], Database.GetNoteList(inFolder: true, folder).Select(note => note.Id));
        Assert.Equal(whole.Count - 1, Database.GetNoteList(inFolder: true).Count);
    }

    /// <summary>Purchases on the Northwind card, one or more on every day of the last four years, beside as many finished tasks.</summary>
    private void FillPurchases() => Fill(15_000, """
        INSERT INTO captures (id, text, created_at, sorted_at) VALUES (900001, 'Imported: Northwind', '2026-01-01T09:00:00.0000000-06:00', '2026-01-01T09:00:00.0000000-06:00');
        INSERT INTO items (capture_id, kind, title, due_date, done, done_at) SELECT 900001, 'Task', 'Made up task ' || x, date('now', '-' || (x % 1500) || ' days'), 1, '2026-01-01T09:00:00' FROM n;
        INSERT INTO items (capture_id, kind, title, due_date, amount_cents, done, done_at, category, import_key)
        SELECT 900001, 'Expense', 'MADE UP SHOP ' || (x % 300), date('now', 'localtime', '-' || (x % 1500) || ' days'), 100 + x % 9000, 1, '2026-01-01T09:00:00', 'Food', 'made-up|' || x FROM n;
        """);

    [Fact]
    public void This_months_spending_does_not_read_years_of_purchases()
    {
        FillPurchases();
        Database.SetMonthlyBudget(200_000);
        var id = Database.AddCapture("made up snack", new DateTimeOffset(_today.ToDateTime(new TimeOnly(12, 0))));
        Database.CompleteCapture(id, [new Capture.SortedItem(Capture.ItemKind.Expense, "Made up snack", null, 450)]);

        void Read()
        {
            Assert.Contains(Database.GetSpending(_today.AddDays(-1), _today), row => row.Title == "Made up snack");
            Assert.NotNull(Database.GetSafeToSpend(_today));
        }

        // The first read also compiles the code, which takes longer than reading.
        Read();
        TakesUnder(5, () =>
        {
            for (var read = 0; read < 40; read++)
            {
                Read();
            }
        });
    }

    [Fact]
    public void Looking_at_to_do_does_not_wait_for_a_write()
    {
        Database.CompleteCapture(Database.AddCapture("x"), [new Capture.SortedItem(Capture.ItemKind.Task, "Made up reading", _today, null, Course: "MADE 101")]);
        var filters = Database.GetToDoFilters();
        Assert.Equal(["MADE 101", "Personal"], filters.Select(filter => filter.Name));

        using var other = new SqliteConnection($"Data Source={_place.Path_}");
        other.Open();
        using var write = other.CreateCommand();
        write.CommandText = "BEGIN IMMEDIATE";
        write.ExecuteNonQuery();

        // Waiting for that write would end in SQLite's own error.
        Assert.Equal(filters, Database.GetToDoFilters());
        Assert.Equal("Made up reading", Assert.Single(Database.GetOpenItems()).Title);
        write.CommandText = "ROLLBACK";
        write.ExecuteNonQuery();
    }

    [Fact]
    public void Importing_a_bank_file_does_not_read_every_purchase_for_each_row()
    {
        FillPurchases();
        var file = Enumerable.Range(0, 200).Select(row => new ImportedTransaction(_today.AddDays(-row % 30), $"MADE UP NEW SHOP {row}", 20_000 + row)).ToList();

        TakesUnder(25, () => Assert.Equal(200, Database.ImportTransactions("Northwind", file).Added));
        TakesUnder(4, () => Assert.Equal(200, Database.ImportTransactions("Northwind", file).Skipped));
    }
}
