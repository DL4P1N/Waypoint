using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// One record the PC can't place never stops a merge (docs/design/sync-design.md 2.6): it waits in sync_held with its
/// stamps, or is skipped when it can't be read, and the rest lands. All the data is made up.
/// </summary>
public sealed class SyncHeldTests : IDisposable
{
    private const string Device = "aaaaaaaa000000000000000000000000";
    private const string Phone = "2f7ae4ac000000000000000000000000";
    private const long NowMs = 1796754660000;
    private const string ItemA = "1a000000-0000-4000-8000-0000000000a1";
    private const string ItemB = "1a000000-0000-4000-8000-0000000000b2";
    private const string ItemC = "1a000000-0000-4000-8000-0000000000c3";
    private const string Done = "6e000000-0000-4000-8000-0000000000d4";

    private readonly TempDatabase _place = new();
    private readonly List<string> _log = [];
    private readonly PcSyncStore _store;

    public SyncHeldTests()
    {
        _place.Database.TurnSyncOn(Device, DateTimeOffset.FromUnixTimeMilliseconds(NowMs - 60_000));
        _store = new PcSyncStore(_place.Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"), PcMergeVectorChecks.Zone)
        {
            Log = _log.Add,
        };
    }

    public void Dispose() => _place.Dispose();

    private static string Stamp(int second, int counter = 0) => $"{NowMs - 60_000 + (second * 1000):D13}-{counter:x4}-2f7ae4ac";

    private static JsonObject Item(string uid, string stamp, string? title, string? parent = null, string kind = "Task")
    {
        var groups = new JsonObject { ["kind"] = Group(stamp, new JsonObject { ["kind"] = kind }) };
        if (title is not null)
        {
            groups["text"] = Group(stamp, new JsonObject { ["title"] = title, ["body"] = null, ["edited_at"] = null });
        }

        if (parent is not null)
        {
            groups["steps"] = Group(stamp, new JsonObject { ["parent_item"] = parent, ["parent_event"] = null });
        }

        return new JsonObject { ["t"] = "items", ["u"] = uid, ["born"] = stamp, ["gone"] = null, ["g"] = groups };
    }

    private static JsonObject Group(string stamp, JsonObject value) => new() { ["s"] = stamp, ["v"] = value };

    /// <summary>A History row from the phone, which has no source column, so it leaves source out.</summary>
    private static JsonObject PhoneDone(string uid, string item, string stamp) => new()
    {
        ["t"] = "item_history",
        ["u"] = uid,
        ["born"] = stamp,
        ["gone"] = null,
        ["g"] = new JsonObject
        {
            ["entry"] = Group(stamp, new JsonObject
            {
                ["happened_at"] = "2026-12-09T09:00:00", ["action"] = "Done", ["item"] = item, ["kind"] = "Task", ["title"] = "Made up dishes",
                ["due_date"] = "2026-12-09", ["next_due_date"] = null, ["usual_date"] = null, ["reminders"] = null, ["undoes"] = null,
            }),
            ["shown"] = Group(stamp, new JsonObject { ["hidden"] = false }),
        },
    };

    private SyncMergeResult Merge(params JsonObject[] records)
    {
        _store.Stage(Phone, records.Select(SyncJson.FromJson).ToList());
        return _store.MergeStaged(Phone, new SyncCursor("e", 1), DateTimeOffset.FromUnixTimeMilliseconds(NowMs));
    }

    private Dictionary<string, string?> Held() =>
        _place.Database.ReadSyncHeld().ToDictionary(held => held.Key, held => held.WaitingFor, StringComparer.Ordinal);

    private List<string> Titles() => _place.Database.GetOpenItems().Select(item => item.Title).Order(StringComparer.Ordinal).ToList();

    private void Run(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    [Fact]
    public void A_phone_done_for_an_item_not_here_yet_waits_for_it_and_lands_when_it_comes()
    {
        var first = Merge(PhoneDone(Done, ItemA, Stamp(2)), Item(ItemC, Stamp(1), "Made up laundry"));

        Assert.Null(first.Refused);
        Assert.Equal(["Made up laundry"], Titles());
        Assert.Equal(ItemA, Held()[$"item_history/{Done}"]);
        Assert.Null(_place.Database.ReadSyncRecord("item_history", Done));

        var second = Merge(Item(ItemA, Stamp(1), "Made up dishes"));

        Assert.Null(second.Refused);
        Assert.Empty(Held());
        Assert.Contains(_place.Database.GetHistory(), entry => entry.Title == "Made up dishes");
        Assert.Equal("Capture", _place.Database.ReadSyncRecord("item_history", Done)!.Text("source"));
    }

    [Fact]
    public void A_record_without_a_value_the_pc_needs_waits_and_the_rest_lands()
    {
        var result = Merge(Item(ItemA, Stamp(1), title: null), Item(ItemC, Stamp(1), "Made up laundry"));

        Assert.Null(result.Refused);
        Assert.Equal(["Made up laundry"], Titles());
        Assert.Equal(SyncMerger.WaitingForValue + "title", Held()[$"items/{ItemA}"]);
        Assert.DoesNotContain($"items/{ItemA}", result.Written);

        // A later copy with the title lets it in, and the kind it waited with keeps its newer stamp.
        var held = Item(ItemA, Stamp(1), title: null, kind: "Deadline");
        held["g"]!["kind"]!["s"] = Stamp(5);
        Run($"UPDATE sync_held SET record = '{SyncJson.ToJson(SyncJson.FromJson(held)).ToJsonString()}' WHERE uid = '{ItemA}'");
        Merge(Item(ItemA, Stamp(3), "Made up groceries"));

        Assert.Empty(Held());
        var record = _place.Database.ReadSyncRecord("items", ItemA)!;
        Assert.Equal("Deadline", record.Text("kind"));
        Assert.Equal(Stamp(5), record.Groups["kind"].Stamp);
        Assert.Equal("Made up groceries", record.Text("title"));
    }

    [Fact]
    public void A_record_the_database_refuses_waits_with_what_points_at_it_and_the_merge_carries_on()
    {
        Run("""
            CREATE TRIGGER test_refuse BEFORE INSERT ON items WHEN NEW.title = 'Made up refused'
            BEGIN SELECT RAISE(ABORT, 'made up refusal'); END
            """);

        var result = Merge(Item(ItemA, Stamp(1), "Made up refused"), Item(ItemB, Stamp(2), "Made up step", parent: ItemA), Item(ItemC, Stamp(1), "Made up laundry"));

        Assert.Null(result.Refused);
        Assert.Equal(["Made up laundry"], Titles());
        var held = Held();
        Assert.Equal(WaypointDatabase.SyncWriteWaiting + "19", held[$"items/{ItemA}"]);
        Assert.Equal(ItemA, held[$"items/{ItemB}"]);
        Assert.Equal([$"items/{ItemC}"], result.Written);
        Assert.Null(_place.Database.ReadSyncRecord("items", ItemA));
        Assert.Contains(_log, line => line.Contains($"items/{ItemA}", StringComparison.Ordinal));
        Assert.DoesNotContain(_log, line => line.Contains("Made up", StringComparison.Ordinal));

        // Tried again after the next merge, even one with nothing new in it.
        Run("DROP TRIGGER test_refuse");
        Merge();

        Assert.Empty(Held());
        Assert.Equal(["Made up laundry", "Made up refused", "Made up step"], Titles());
        Assert.Equal(ItemA, _place.Database.ReadSyncRecord("items", ItemB)!.Text("parent_item"));
    }

    [Fact]
    public void A_record_that_does_not_fit_the_schema_is_skipped_and_logged_without_its_values()
    {
        var bad = Item(ItemA, Stamp(1), "Made up private words");
        bad["g"]!["schedule"] = Group(Stamp(1), new JsonObject { ["due_date"] = "not a date" });

        var result = Merge(bad, Item(ItemC, Stamp(1), "Made up laundry"));

        Assert.Null(result.Refused);
        Assert.Equal(["Made up laundry"], Titles());
        Assert.Empty(Held());
        var line = Assert.Single(_log);
        Assert.Contains($"items/{ItemA}", line, StringComparison.Ordinal);
        Assert.DoesNotContain("Made up", line, StringComparison.Ordinal);
    }

    [Fact]
    public void A_record_that_is_not_a_record_is_not_read()
    {
        Assert.False(SyncJson.TryFromJson(new JsonObject { ["t"] = "items", ["u"] = 5 }, out _));
        Assert.True(SyncJson.TryFromJson(Item(ItemA, Stamp(1), "Made up laundry"), out var record));
        Assert.Equal(ItemA, record.Uid);
    }
}
