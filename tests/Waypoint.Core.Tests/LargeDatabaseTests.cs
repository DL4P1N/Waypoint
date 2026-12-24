using System.Diagnostics;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Calendar;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// What a page or an import costs once years of made-up things are kept. Each counts the processor time of its own
/// thread, never the clock, with a limit far above what it takes and far below what reading whole tables did.
/// </summary>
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

    private static void TakesUnder(int milliseconds, Action action)
    {
        var watch = Stopwatch.StartNew();
        var before = SyncRestoreTests.ThreadCpuTime();
        action();
        var took = SyncRestoreTests.ThreadCpuTime() - before ?? watch.Elapsed;
        Assert.True(took < TimeSpan.FromMilliseconds(milliseconds), $"Took {took.TotalMilliseconds:0} ms of processor time.");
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
                   CASE WHEN x <= 300 THEN date('now', '+' || (2 + x % 30) || ' days') ELSE date('now', '-' || (2 + x % 900) || ' days') END, 'Deadline' FROM n;
            """);

        TakesUnder(600, () => Assert.Equal(300, Database.GetOpenItems().Count));
        TakesUnder(600, () => Assert.Equal(30, Database.GetCalendarFilters().Sum(filter => filter.Groups!.Count)));
    }
}
