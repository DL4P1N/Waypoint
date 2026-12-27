using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// History that came by sync is written in uid order, not in the order it happened. Undo still belongs to the latest
/// day's close, and undoing a dose only forgets that day's mark. All the data is made up.
/// </summary>
public sealed class SyncedHistoryUndoTests : IDisposable
{
    private const string Device = "aaaaaaaa000000000000000000000000";
    private const string Phone = "2f7ae4ac000000000000000000000000";
    private const long NowMs = 1796754660000;

    // Monday's uid sorts after Tuesday's, so Monday's row is written second and gets the greater id.
    private const string MondayUid = "f1000000-0000-4000-8000-0000000000a1";
    private const string TuesdayUid = "1f000000-0000-4000-8000-0000000000b2";
    private static readonly DateOnly Monday = new(2026, 12, 7);
    private static readonly DateOnly Tuesday = new(2026, 12, 8);
    private static readonly DateOnly Wednesday = new(2026, 12, 9);

    private readonly TempDatabase _place = new();
    private readonly PcSyncStore _store;

    public SyncedHistoryUndoTests()
    {
        _place.Database.TurnSyncOn(Device, DateTimeOffset.FromUnixTimeMilliseconds(NowMs - 60_000));
        _store = new PcSyncStore(_place.Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"), PcMergeVectorChecks.Zone);
    }

    public void Dispose() => _place.Dispose();

    [Fact]
    public void Two_days_closed_on_the_phone_undo_the_later_day_whatever_order_they_were_written_in()
    {
        var pill = PillWithBothDaysClosed("2026-12-07T08:05:00", "2026-12-08T08:10:00");

        var history = _place.Database.GetHistory();
        var monday = history.Single(entry => entry.DueDate == Monday);
        var tuesday = history.Single(entry => entry.DueDate == Tuesday);
        Assert.True(tuesday.Id < monday.Id, "the case needs Tuesday's row written first");

        Assert.True(_place.Database.CanReopen(tuesday));
        Assert.False(_place.Database.CanReopen(monday));
        Assert.Equal([tuesday.Id], _place.Database.ReopenableEntries(history));
        Assert.False(_place.Database.ReopenEntry(monday));

        Assert.True(_place.Database.ReopenEntry(tuesday));
        Assert.Equal(Tuesday, _place.Database.GetOpenItems().Single(item => item.Id == pill.Id).DueDate);
        Assert.Equal(["2026-12-07"], TakenDays(pill));
    }

    [Fact]
    public void Days_closed_at_the_same_moment_undo_the_later_day()
    {
        // Catching up after the phone was off: both days went by in one go, with one time.
        PillWithBothDaysClosed("2026-12-09T00:00:00", "2026-12-09T00:00:00");

        var history = _place.Database.GetHistory();
        var tuesday = history.Single(entry => entry.DueDate == Tuesday);
        Assert.Equal([tuesday.Id], _place.Database.ReopenableEntries(history));
        Assert.True(_place.Database.CanReopen(tuesday));
    }

    [Fact]
    public void A_day_marked_taken_late_doesnt_take_undo_from_the_day_after()
    {
        // Monday's went by unanswered and was marked taken on Wednesday, after Tuesday's close: its time is the newest.
        var pill = PillWithBothDaysClosed("2026-12-09T07:30:00", "2026-12-09T00:00:00");

        var history = _place.Database.GetHistory();
        var tuesday = history.Single(entry => entry.DueDate == Tuesday);
        Assert.Equal([tuesday.Id], _place.Database.ReopenableEntries(history));
        Assert.True(_place.Database.ReopenEntry(tuesday));
        Assert.Equal(["2026-12-07"], TakenDays(pill));
    }

    private StoredItem PillWithBothDaysClosed(string mondayAt, string tuesdayAt)
    {
        var sorted = new SortedItem(ItemKind.Reminder, "Made up pill", Wednesday, null, new TimeOnly(8, 0), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true);
        _place.Database.CompleteCapture(_place.Database.AddCapture(sorted.Title), [sorted]);
        var pill = _place.Database.GetOpenItems().Single(item => item.Title == sorted.Title);
        var uid = (string)Scalar($"SELECT uid FROM items WHERE id = {pill.Id}")!;
        Run($"""
            INSERT INTO dose_taken (item_id, due_on, taken_at) VALUES ({pill.Id}, '2026-12-07', '2026-12-07T08:05:00');
            INSERT INTO dose_taken (item_id, due_on, taken_at) VALUES ({pill.Id}, '2026-12-08', '2026-12-08T08:10:00');
            """);

        _store.Stage(Phone, new[] { Close(MondayUid, uid, Monday, Tuesday, mondayAt, 1), Close(TuesdayUid, uid, Tuesday, Wednesday, tuesdayAt, 2) }.Select(SyncJson.FromJson).ToList());
        var merged = _store.MergeStaged(Phone, new SyncCursor("e", 1), DateTimeOffset.FromUnixTimeMilliseconds(NowMs));
        Assert.Null(merged.Refused);
        return pill;
    }

    /// <summary>A repeating item's close as the phone sends it: no source, and the date it moved on to.</summary>
    private static JsonObject Close(string uid, string item, DateOnly due, DateOnly next, string at, int second)
    {
        var stamp = $"{NowMs - 60_000 + (second * 1000):D13}-0000-2f7ae4ac";
        return new JsonObject
        {
            ["t"] = "item_history",
            ["u"] = uid,
            ["born"] = stamp,
            ["gone"] = null,
            ["g"] = new JsonObject
            {
                ["entry"] = new JsonObject
                {
                    ["s"] = stamp,
                    ["v"] = new JsonObject
                    {
                        ["happened_at"] = at, ["action"] = "Done", ["item"] = item, ["kind"] = "Reminder", ["title"] = "Made up pill",
                        ["due_date"] = due.ToString("O"), ["next_due_date"] = next.ToString("O"), ["usual_date"] = null, ["reminders"] = null, ["undoes"] = null,
                    },
                },
                ["shown"] = new JsonObject { ["s"] = stamp, ["v"] = new JsonObject { ["hidden"] = false } },
            },
        };
    }

    private List<string> TakenDays(StoredItem pill)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT due_on FROM dose_taken WHERE item_id = {pill.Id} ORDER BY due_on";
        var days = new List<string>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            days.Add(reader.GetString(0));
        }

        return days;
    }

    private object? Scalar(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return command.ExecuteScalar();
    }

    private void Run(string sql) => Scalar(sql);
}
