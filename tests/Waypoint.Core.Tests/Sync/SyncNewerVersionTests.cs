using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// A phone on a newer version than this PC (docs/design/sync-design.md 1.2 and 2.6): what the PC doesn't know yet is
/// kept as it came, passed on to the other phones, and taken in once a version that knows it runs. Nothing is skipped
/// for good. All the data is made up, and so is every table, field and kind a "newer version" sends here.
/// </summary>
public sealed class SyncNewerVersionTests : IDisposable
{
    private const string Device = "aaaaaaaa000000000000000000000000";
    private const string Phone = "2f7ae4ac000000000000000000000000";
    private const string OtherPhone = "5e7c0d22000000000000000000000000";
    private const long NowMs = 1796754660000;
    private const string ItemA = "1a000000-0000-4000-8000-0000000000a1";
    private const string ItemC = "1a000000-0000-4000-8000-0000000000c3";
    private const string Later = "9c000000-0000-4000-8000-0000000000e5";
    private const string OneMore = "9c000000-0000-4000-8000-0000000000f7";
    private const string Hours = "7b000000-0000-4000-8000-0000000000d4";
    private const string List = "3c000000-0000-4000-8000-0000000000b2";
    private const string Entry = "4d000000-0000-4000-8000-0000000000f6";

    private readonly TempDatabase _place = new();
    private readonly List<string> _log = [];
    private WaypointDatabase _database;
    private PcSyncStore _store;

    public SyncNewerVersionTests()
    {
        _database = _place.Database;
        _database.TurnSyncOn(Device, DateTimeOffset.FromUnixTimeMilliseconds(NowMs - 60_000));
        _store = NewStore();
    }

    public void Dispose() => _place.Dispose();

    private PcSyncStore NewStore(string? build = null)
    {
        var file = Path.Combine(_place.Folder, "sync-cursors.json");
        return build is null
            ? new PcSyncStore(_database, Device, file, PcMergeVectorChecks.Zone) { Log = _log.Add }
            : new PcSyncStore(_database, Device, file, PcMergeVectorChecks.Zone) { Log = _log.Add, Build = build };
    }

    private static string Stamp(int second, int counter = 0) => $"{NowMs - 60_000 + (second * 1000):D13}-{counter:x4}-2f7ae4ac";

    private static JsonObject Group(string stamp, JsonObject value) => new() { ["s"] = stamp, ["v"] = value };

    private static JsonObject Record(string table, string uid, string stamp, JsonObject groups) =>
        new() { ["t"] = table, ["u"] = uid, ["born"] = stamp, ["gone"] = null, ["g"] = groups };

    private static JsonObject Item(string uid, string stamp, string title, string kind = "Task") => Record("items", uid, stamp, new JsonObject
    {
        ["kind"] = Group(stamp, new JsonObject { ["kind"] = kind }),
        ["text"] = Group(stamp, new JsonObject { ["title"] = title, ["body"] = null, ["edited_at"] = null }),
    });

    /// <summary>A record of a table only a newer version has.</summary>
    private static JsonObject LaterRecord(string uid, string stamp, string words = "Made up later words") => Record("made_up_later", uid, stamp, new JsonObject
    {
        ["words"] = Group(stamp, new JsonObject { ["words"] = words, ["count"] = 3 }),
    });

    private static JsonObject WorkHours(string uid, string stamp, string day, string start = "09:00") => Record("work_hours", uid, stamp, new JsonObject
    {
        ["day"] = Group(stamp, new JsonObject { ["day"] = day }),
        ["start_time"] = Group(stamp, new JsonObject { ["start_time"] = start }),
        ["end_time"] = Group(stamp, new JsonObject { ["end_time"] = "17:00" }),
    });

    private static JsonObject Gone(JsonObject record, string stamp) =>
        new() { ["t"] = record["t"]!.GetValue<string>(), ["u"] = record["u"]!.GetValue<string>(), ["born"] = record["born"]!.GetValue<string>(), ["gone"] = stamp };

    private SyncMergeResult Merge(params JsonObject[] records) => MergeThrough(1, records);

    private SyncMergeResult MergeThrough(long seq, params JsonObject[] records)
    {
        // Read from text, as a message from a phone is.
        _store.Stage(Phone, records.Select(record => SyncJson.FromJson(JsonNode.Parse(record.ToJsonString())!.AsObject())).ToList());
        return _store.MergeStaged(Phone, new SyncCursor("e", seq), DateTimeOffset.FromUnixTimeMilliseconds(NowMs));
    }

    /// <summary>What another phone would be sent, from the start of the feed.</summary>
    private Dictionary<string, JsonObject> SentTo(string peer) =>
        _store.ReadFeed(peer, new SyncCursor("", 0), 500, int.MaxValue).Records
            .ToDictionary(record => SyncMerger.KeyOf(record.Table, record.Uid), SyncJson.ToJson, StringComparer.Ordinal);

    private Dictionary<string, string?> Held() =>
        _database.ReadSyncHeld().ToDictionary(held => held.Key, held => held.WaitingFor, StringComparer.Ordinal);

    private List<string> Titles() => _database.GetOpenItems().Select(item => item.Title).Order(StringComparer.Ordinal).ToList();

    private object? Scalar(string sql, params (string Name, object Value)[] values)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        foreach (var (name, value) in values)
        {
            command.Parameters.AddWithValue(name, value);
        }

        return command.ExecuteScalar() is { } found and not DBNull ? found : null;
    }

    /// <summary>A record as an older version of this PC left it: known to the change log, and whole in sync_held.</summary>
    private void PlantWhole(JsonObject record, string via = Phone)
    {
        Scalar(
            """
            UPDATE sync_clock SET seq = seq + 1;
            INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ($table, $uid, $born, $born, NULL, (SELECT seq FROM sync_clock), $via);
            INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ($table, $uid, $record, NULL);
            """,
            ("$table", record["t"]!.GetValue<string>()),
            ("$uid", record["u"]!.GetValue<string>()),
            ("$born", record["born"]!.GetValue<string>()),
            ("$via", via),
            ("$record", record.ToJsonString()));
    }

    /// <summary>
    /// Opens the database as an update would: the sync triggers aren't the ones this version makes, as after any change
    /// to what sync/schema.json gives the PC, so what was kept for a later version is looked at again.
    /// </summary>
    private void OpenAsAfterAnUpdate()
    {
        var trigger = (string)Scalar("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'sync_%' ORDER BY name LIMIT 1")!;
        Scalar($"DROP TRIGGER \"{trigger}\"");
        SqliteConnection.ClearAllPools();
        _database = new WaypointDatabase(_place.Path_);
        _store = NewStore();
    }

    // ---- A table this version doesn't know ----

    [Fact]
    public void A_record_of_a_table_this_version_doesnt_know_is_held_whole_and_passed_on()
    {
        var sent = LaterRecord(Later, Stamp(1));

        var result = Merge(sent, Item(ItemC, Stamp(1), "Made up laundry"));

        Assert.Null(result.Refused);
        Assert.Equal(["Made up laundry"], Titles());
        Assert.Equal(new Dictionary<string, string?> { [$"made_up_later/{Later}"] = null }, Held());
        MergeVectorChecks.AssertJson(sent, SentTo(OtherPhone)[$"made_up_later/{Later}"], "passed on");
        Assert.DoesNotContain($"made_up_later/{Later}", SentTo(Phone).Keys);

        // All of it is in sync_held, once, and the log names neither its table nor anything in it.
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM sync_fields WHERE table_name = 'made_up_later'"));
        Assert.DoesNotContain(_log, line => line.Contains("made_up", StringComparison.OrdinalIgnoreCase) || line.Contains("Made up", StringComparison.Ordinal));
        Assert.Equal(1L, _store.CursorFor(Phone)!.Value.Seq);
    }

    [Fact]
    public void The_newer_copy_of_a_held_record_stays_and_a_delete_takes_it_out()
    {
        Merge(LaterRecord(Later, Stamp(1)));

        // A change made later wins, an older one loses, as for any record.
        var newer = LaterRecord(Later, Stamp(1), "Made up newer words");
        newer["g"]!["words"]!["s"] = Stamp(5);
        Merge(newer);
        var older = LaterRecord(Later, Stamp(1), "Made up older words");
        older["g"]!["words"]!["s"] = Stamp(3);
        Merge(older);
        MergeVectorChecks.AssertJson(newer, SentTo(OtherPhone)[$"made_up_later/{Later}"], "the newer copy");

        Merge(Gone(newer, Stamp(9)));

        Assert.Empty(Held());
        Assert.Equal(Stamp(9), SentTo(OtherPhone)[$"made_up_later/{Later}"]["gone"]!.GetValue<string>());
    }

    [Theory]
    [InlineData("Made_Up", Later)]
    [InlineData("made up", Later)]
    [InlineData("1made_up", Later)]
    [InlineData("made_up_later", "9C000000-0000-4000-8000-0000000000E5")]
    [InlineData("made_up_later", "")]
    public void A_record_that_is_malformed_rather_than_unknown_is_still_refused(string table, string uid)
    {
        var bad = LaterRecord(uid, Stamp(1));
        bad["t"] = table;

        var result = Merge(bad, Item(ItemC, Stamp(1), "Made up laundry"));

        Assert.Null(result.Refused);
        Assert.Equal(["Made up laundry"], Titles());
        Assert.Empty(Held());
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM sync_rows WHERE table_name = $table OR uid = $uid", ("$table", table), ("$uid", uid)));
        Assert.Contains(_log, line => line.Contains("doesn't fit the shared schema", StringComparison.Ordinal));
        Assert.DoesNotContain(_log, line => line.Contains("Made up", StringComparison.Ordinal));
    }

    [Fact]
    public void A_held_record_with_a_stamp_that_isnt_one_is_refused()
    {
        var bad = LaterRecord(Later, Stamp(1));
        bad["g"]!["words"]!["b"] = "not a stamp";

        Merge(bad);

        Assert.Empty(Held());
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM sync_rows WHERE table_name = 'made_up_later'"));
    }

    [Fact]
    public void A_setting_that_never_syncs_is_neither_kept_nor_passed_on()
    {
        JsonObject Setting(string key) => Record("preferences", $"pref:{key}", Stamp(1), new JsonObject
        {
            ["value"] = Group(Stamp(1), new JsonObject { ["value"] = "Made up secret", ["made_up_extra"] = "Made up secret too" }),
        });

        Merge(Setting("teller_setup"), Setting("made_up_setting"), Setting("theme"), Gone(Setting("pay_proposal"), Stamp(2)));

        const string Refused = "('pref:teller_setup', 'pref:made_up_setting', 'pref:pay_proposal')";
        Assert.Equal(0L, Scalar($"SELECT COUNT(*) FROM sync_rows WHERE uid IN {Refused}"));
        Assert.Equal(0L, Scalar($"SELECT COUNT(*) FROM sync_fields WHERE uid IN {Refused}"));
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM sync_held"));
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM preferences WHERE key IN ('teller_setup', 'made_up_setting', 'pay_proposal')"));
        Assert.Equal("Made up secret", Scalar("SELECT value FROM preferences WHERE key = 'theme'"));
        var sent = SentTo(OtherPhone);
        Assert.Contains("preferences/pref:theme", sent.Keys);
        Assert.DoesNotContain(sent.Keys, key => key.Contains("teller", StringComparison.Ordinal) || key.Contains("made_up", StringComparison.Ordinal) || key.Contains("pay_proposal", StringComparison.Ordinal));
        Assert.Equal(3, _log.Count(line => line.Contains("a setting that stays on each device", StringComparison.Ordinal)));
        Assert.DoesNotContain(_log, line => line.Contains("secret", StringComparison.Ordinal) || line.Contains("teller", StringComparison.Ordinal));
    }

    // ---- Room ----

    [Fact]
    public void Another_device_cant_fill_this_one_with_records_nobody_can_see()
    {
        Merge(LaterRecord(Later, Stamp(1)));
        var start = "{\"t\":\"made_up_later\",\"u\":\"";
        var end = "\",\"born\":\"" + Stamp(1) + "\",\"gone\":null,\"g\":{}}";
        Scalar($"""
            WITH RECURSIVE n(i) AS (SELECT 2 UNION ALL SELECT i + 1 FROM n WHERE i < {SyncMerger.MaxHeldRecords})
            INSERT INTO sync_held (table_name, uid, record, waiting_for)
            SELECT 'made_up_later', printf('9d000000-0000-4000-8000-%012d', i), '{start}' || printf('9d000000-0000-4000-8000-%012d', i) || '{end}', NULL FROM n
            """);
        Assert.Equal((long)SyncMerger.MaxHeldRecords, Scalar("SELECT COUNT(*) FROM sync_held"));

        // No room for one more. What this version shows still lands, and one already kept still takes its changes.
        var changed = LaterRecord(Later, Stamp(1), "Made up changed words");
        changed["g"]!["words"]!["s"] = Stamp(4);
        var result = MergeThrough(7, LaterRecord(OneMore, Stamp(2)), changed, Item(ItemC, Stamp(2), "Made up laundry"));

        Assert.Null(result.Refused);
        Assert.Equal(["Made up laundry"], Titles());
        Assert.Equal((long)SyncMerger.MaxHeldRecords, Scalar("SELECT COUNT(*) FROM sync_held"));
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM sync_rows WHERE uid = $uid", ("$uid", OneMore)));
        MergeVectorChecks.AssertJson(changed, SentTo(OtherPhone)[$"made_up_later/{Later}"], "the one already kept");
        Assert.Contains(_log, line => line.Contains("has no room to keep more of those", StringComparison.Ordinal));

        // The cursor moved past the one left out, so the first version that isn't this one reads the feed again.
        Assert.Equal(7L, _store.CursorFor(Phone)!.Value.Seq);
        _store = NewStore(build: "a made up later build");
        Assert.Equal(0L, _store.CursorFor(Phone)!.Value.Seq);

        // That version leaves nothing out, and the cursor is where its merge got to from then on.
        Scalar("DELETE FROM sync_held WHERE uid LIKE '9d%'");
        MergeThrough(9, LaterRecord(OneMore, Stamp(2)));
        Assert.Contains($"made_up_later/{OneMore}", Held().Keys);
        Assert.Equal(9L, _store.CursorFor(Phone)!.Value.Seq);
        _store = NewStore(build: "a made up build after that");
        Assert.Equal(9L, _store.CursorFor(Phone)!.Value.Seq);
    }

    [Fact]
    public void Held_records_cant_grow_past_their_bytes_either()
    {
        var record = LaterRecord(Later, Stamp(1), "BIG").ToJsonString()
            .Replace("BIG", $"' || replace(hex(zeroblob({SyncMerger.MaxHeldBytes / 2})), '0', 'x') || '", StringComparison.Ordinal);
        Scalar($"INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ('made_up_later', '{Later}', '{record}', NULL)");

        Merge(LaterRecord(OneMore, Stamp(2)), Item(ItemC, Stamp(2), "Made up laundry"));

        Assert.Equal(["Made up laundry"], Titles());
        Assert.Equal([$"made_up_later/{Later}"], Held().Keys);
        Assert.Contains(_log, line => line.Contains("has no room to keep more of those", StringComparison.Ordinal));

        // Made smaller, the one that was too big leaves room again.
        Merge(LaterRecord(Later, Stamp(3)), LaterRecord(OneMore, Stamp(3)));
        Assert.Equal(2, Held().Count);
    }

    // ---- Taken in by a version that knows it ----

    [Fact]
    public void A_held_record_is_taken_in_at_the_next_merge_once_this_version_has_its_table()
    {
        PlantWhole(WorkHours(Hours, Stamp(1), "Monday"));
        var seq = Scalar("SELECT seq FROM sync_rows WHERE uid = $uid", ("$uid", Hours));
        var before = SentTo(OtherPhone)[$"work_hours/{Hours}"];
        Assert.Empty(_database.GetWeeklyHours());

        var result = Merge(Item(ItemC, Stamp(2), "Made up laundry"));

        Assert.Contains($"work_hours/{Hours}", result.Written);
        Assert.Equal([new WeeklyHours(DayOfWeek.Monday, new TimeOnly(9, 0), new TimeOnly(17, 0))], _database.GetWeeklyHours());
        Assert.Empty(Held());

        // Nothing about it changed, so it isn't sent again, and still never back to the phone it came from.
        Assert.Equal(seq, Scalar("SELECT seq FROM sync_rows WHERE uid = $uid", ("$uid", Hours)));
        MergeVectorChecks.AssertJson(before, SentTo(OtherPhone)[$"work_hours/{Hours}"], "as it was passed on before");
        Assert.DoesNotContain($"work_hours/{Hours}", SentTo(Phone).Keys);
    }

    [Fact]
    public void A_held_record_is_taken_in_when_the_updated_version_opens_without_waiting_for_a_phone()
    {
        var later = WorkHours(Hours, Stamp(1), "Monday");
        later["g"]!["start_time"]!["s"] = Stamp(4);
        PlantWhole(later);

        OpenAsAfterAnUpdate();

        Assert.Equal([new WeeklyHours(DayOfWeek.Monday, new TimeOnly(9, 0), new TimeOnly(17, 0))], _database.GetWeeklyHours());
        Assert.Empty(Held());
        MergeVectorChecks.AssertJson(later, SentTo(OtherPhone)[$"work_hours/{Hours}"], "with the stamps it was kept with");
        Assert.DoesNotContain($"work_hours/{Hours}", SentTo(Phone).Keys);

        // Changed here afterwards, it's a change like any other.
        Scalar("UPDATE work_hours SET start_time = '10:00' WHERE uid = $uid", ("$uid", Hours));
        Assert.Equal("10:00", SentTo(Phone)[$"work_hours/{Hours}"]["g"]!["start_time"]!["v"]!["start_time"]!.GetValue<string>());
    }

    [Fact]
    public void A_newer_copy_that_comes_in_is_taken_in_with_the_one_kept()
    {
        PlantWhole(WorkHours(Hours, Stamp(1), "Monday"), via: OtherPhone);
        var newer = WorkHours(Hours, Stamp(1), "Monday", start: "08:30");
        newer["g"]!["start_time"]!["s"] = Stamp(6);

        Merge(newer);

        Assert.Equal([new WeeklyHours(DayOfWeek.Monday, new TimeOnly(8, 30), new TimeOnly(17, 0))], _database.GetWeeklyHours());
        Assert.Empty(Held());
        MergeVectorChecks.AssertJson(newer, SentTo(OtherPhone)[$"work_hours/{Hours}"], "the newer copy");
    }

    [Fact]
    public void A_held_record_whose_parent_isnt_here_stays_whole_until_it_is()
    {
        var entry = Record("list_entries", Entry, Stamp(1), new JsonObject
        {
            ["list"] = Group(Stamp(1), new JsonObject { ["list"] = List }),
            ["text"] = Group(Stamp(1), new JsonObject { ["text"] = "Made up oat milk" }),
            ["check"] = Group(Stamp(1), new JsonObject { ["done"] = false, ["done_at"] = null }),
            ["made"] = Group(Stamp(1), new JsonObject { ["added_at"] = "2026-12-08T10:00:00" }),
        });
        PlantWhole(entry);

        Merge(Item(ItemC, Stamp(2), "Made up laundry"));

        // Still whole and still passed on as it is: never a row without its list, and never read as deleted.
        Assert.Equal(new Dictionary<string, string?> { [$"list_entries/{Entry}"] = null }, Held());
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM list_entries"));
        MergeVectorChecks.AssertJson(entry, SentTo(OtherPhone)[$"list_entries/{Entry}"], "passed on");

        Merge(Record("lists", List, Stamp(3), new JsonObject
        {
            ["name"] = Group(Stamp(3), new JsonObject { ["name"] = "Made up groceries" }),
            ["made"] = Group(Stamp(3), new JsonObject { ["created_at"] = "2026-12-08T09:00:00" }),
        }));

        Assert.Empty(Held());
        Assert.Equal("Made up oat milk", Scalar("SELECT e.text FROM list_entries e JOIN lists l ON l.id = e.list_id WHERE l.name = 'Made up groceries'"));
        var passedOn = SentTo(OtherPhone)[$"list_entries/{Entry}"];
        Assert.Null(passedOn["gone"]);
        Assert.Equal(List, passedOn["g"]!["list"]!["v"]!["list"]!.GetValue<string>());
        Assert.DoesNotContain($"list_entries/{Entry}", SentTo(Phone).Keys);
    }

    [Fact]
    public void A_held_record_this_PC_cant_write_after_all_stays_whole_and_is_never_lost()
    {
        var sunday = WorkHours(Hours, Stamp(1), "Sunday");
        PlantWhole(sunday);
        Scalar("CREATE TRIGGER made_up_block BEFORE INSERT ON work_hours WHEN NEW.day = 'Sunday' BEGIN SELECT RAISE(ABORT, 'made up'); END");

        Merge(Item(ItemC, Stamp(2), "Made up laundry"));
        OpenAsAfterAnUpdate();

        Assert.Equal(["Made up laundry"], Titles());
        Assert.Empty(_database.GetWeeklyHours());
        Assert.Equal(new Dictionary<string, string?> { [$"work_hours/{Hours}"] = null }, Held());
        MergeVectorChecks.AssertJson(sunday, SentTo(OtherPhone)[$"work_hours/{Hours}"], "still passed on");

        Scalar("DROP TRIGGER made_up_block");
        Merge(Item(ItemA, Stamp(3), "Made up dishes"));

        Assert.Single(_database.GetWeeklyHours());
        Assert.Empty(Held());
    }

    // ---- A field or a group this version doesn't know ----

    [Fact]
    public void A_field_and_a_group_this_version_doesnt_know_ride_along_with_their_record()
    {
        var sent = Item(ItemA, Stamp(1), "Made up dishes");
        sent["g"]!["text"]!["v"]!["made_up_mood"] = "calm";
        sent["g"]!["made_up_group"] = Group(Stamp(2), new JsonObject { ["made_up_weight"] = 7 });

        Merge(sent);

        Assert.Equal(["Made up dishes"], Titles());
        var passedOn = SentTo(OtherPhone)[$"items/{ItemA}"];
        Assert.Equal("calm", passedOn["g"]!["text"]!["v"]!["made_up_mood"]?.GetValue<string>());
        MergeVectorChecks.AssertJson(sent["g"]!["made_up_group"]!, passedOn["g"]!["made_up_group"]!, "the group");

        // A later value from the phone replaces it.
        var again = Item(ItemA, Stamp(1), "Made up dishes, twice");
        again["g"]!["text"]!["s"] = Stamp(7);
        again["g"]!["text"]!["v"]!["made_up_mood"] = "stormy";
        Merge(again);
        Assert.Equal("stormy", SentTo(OtherPhone)[$"items/{ItemA}"]["g"]!["text"]!["v"]!["made_up_mood"]?.GetValue<string>());

        // A change made here to that group keeps the value it has no column for, and sends it with the change.
        Scalar("UPDATE items SET title = 'Made up dishes, thrice' WHERE uid = $uid", ("$uid", ItemA));
        var changed = SentTo(Phone)[$"items/{ItemA}"]["g"]!;
        Assert.Equal("Made up dishes, thrice", changed["text"]!["v"]!["title"]!.GetValue<string>());
        Assert.Equal("stormy", changed["text"]!["v"]!["made_up_mood"]?.GetValue<string>());
        MergeVectorChecks.AssertJson(sent["g"]!["made_up_group"]!, changed["made_up_group"]!, "the group");
    }

    [Fact]
    public void A_value_kept_for_a_field_goes_into_its_column_when_a_version_that_has_one_opens()
    {
        // As an older version left it: no place for the item's about or its due date, so both wait in held.
        Merge(Item(ItemA, Stamp(1), "Made up dishes"), Item(ItemC, Stamp(1), "Made up laundry"));
        var seq = Scalar("SELECT seq FROM sync_rows WHERE uid = $uid", ("$uid", ItemA));
        Scalar(
            """
            INSERT INTO sync_fields (table_name, uid, grp, stamp, base, held) VALUES
              ('items', $uid, 'about', $stamp, NULL, '{"about":"Made up about","made_up_still_unknown":4}'),
              ('items', $uid, 'schedule', $stamp, NULL, '{"due_date":"2026-12-30","remind_before":15}'),
              ('items', $other, 'schedule', $stamp, NULL, '{"due_date":"not a date"}')
            """,
            ("$uid", ItemA),
            ("$other", ItemC),
            ("$stamp", Stamp(5)));

        OpenAsAfterAnUpdate();

        Assert.Equal("Made up about", Scalar("SELECT about FROM items WHERE uid = $uid", ("$uid", ItemA)));
        Assert.Equal("2026-12-30", Scalar("SELECT due_date FROM items WHERE uid = $uid", ("$uid", ItemA)));
        var groups = SentTo(OtherPhone)[$"items/{ItemA}"]["g"]!;
        MergeVectorChecks.AssertJson(Group(Stamp(5), new JsonObject { ["about"] = "Made up about", ["made_up_still_unknown"] = 4 }), groups["about"]!, "about");
        Assert.Equal("2026-12-30", groups["schedule"]!["v"]!["due_date"]!.GetValue<string>());
        Assert.Equal(15, groups["schedule"]!["v"]!["remind_before"]!.GetValue<int>());
        Assert.Equal(Stamp(5), groups["schedule"]!["s"]!.GetValue<string>());

        // Only what still has no column stays in held, and nothing is sent again for it.
        Assert.Equal("{\"made_up_still_unknown\":4}", Scalar("SELECT held FROM sync_fields WHERE uid = $uid AND grp = 'about'", ("$uid", ItemA)));
        Assert.Equal("{\"remind_before\":15}", Scalar("SELECT held FROM sync_fields WHERE uid = $uid AND grp = 'schedule'", ("$uid", ItemA)));
        Assert.Equal(seq, Scalar("SELECT seq FROM sync_rows WHERE uid = $uid", ("$uid", ItemA)));

        // A value that doesn't fit its type is left where it is, and the lists still open.
        Assert.Null(Scalar("SELECT due_date FROM items WHERE uid = $uid", ("$uid", ItemC)));
        Assert.Equal(["Made up dishes", "Made up laundry"], Titles());
    }

    // ---- A value this version doesn't know, in a table it does ----

    [Fact]
    public void A_kind_this_version_doesnt_know_never_breaks_the_lists()
    {
        Merge(Item(ItemA, Stamp(1), "Made up streak", kind: "Habit"), Item(ItemC, Stamp(1), "Made up laundry"));

        // Left out, never shown as some other kind, and kept and passed on exactly as it came.
        Assert.Equal(["Made up laundry"], Titles());
        Assert.Equal("Habit", Scalar("SELECT kind FROM items WHERE uid = $uid", ("$uid", ItemA)));
        Assert.Equal("Habit", SentTo(OtherPhone)[$"items/{ItemA}"]["g"]!["kind"]!["v"]!["kind"]!.GetValue<string>());
        Assert.Empty(_database.GetItemsFromCapture((long)Scalar("SELECT capture_id FROM items WHERE uid = $uid", ("$uid", ItemA))!));

        // It shows once it's a kind this version knows.
        var known = Item(ItemA, Stamp(1), "Made up streak");
        known["g"]!["kind"]!["s"] = Stamp(8);
        Merge(known);
        Assert.Equal(["Made up laundry", "Made up streak"], Titles());
    }

    [Fact]
    public void A_way_of_repeating_this_version_doesnt_know_never_breaks_the_lists_or_rings()
    {
        JsonObject Pills(string uid, string title, string recurrence)
        {
            var pills = Item(uid, Stamp(1), title);
            pills["g"]!["schedule"] = Group(Stamp(1), new JsonObject
            {
                ["due_date"] = "2026-12-01",
                ["recurrence"] = recurrence,
                ["reminders"] = new JsonArray(new JsonObject { ["at"] = "2026-12-01T09:00:00", ["message"] = null, ["follow_up"] = false }),
            });
            pills["g"]!["dose"] = Group(Stamp(1), new JsonObject { ["dose"] = true });
            return pills;
        }

        Merge(Pills(ItemA, "Made up later pills", "Lunar/1/"), Pills(ItemC, "Made up pills", "Day/1/"));

        // A dose can't be shown, moved on or rung for on days this version would only be guessing at.
        Assert.Equal(["Made up pills"], _database.GetOpenItems(new DateOnly(2026, 12, 1)).Select(item => item.Title));
        Assert.Equal(["Made up pills"], _database.GetDoses().Select(dose => dose.Item.Title));
        Assert.Equal(["Made up pills"], _database.GetDueReminders(new DateTime(2026, 12, 1, 9, 30, 0)).Select(reminder => reminder.Item.Title));
        _database.MoveOnPastDoses(new DateTime(2026, 12, 3, 8, 0, 0));

        Assert.Equal("Lunar/1/|2026-12-01", Scalar("SELECT recurrence || '|' || due_date FROM items WHERE uid = $uid", ("$uid", ItemA)));
        Assert.Equal(1L, Scalar("SELECT COUNT(*) FROM reminders r JOIN items i ON i.id = r.item_id WHERE i.uid = $uid", ("$uid", ItemA)));
        var passedOn = SentTo(OtherPhone)[$"items/{ItemA}"]["g"]!["schedule"]!;
        Assert.Equal(Stamp(1), passedOn["s"]!.GetValue<string>());
        Assert.Equal("Lunar/1/", passedOn["v"]!["recurrence"]!.GetValue<string>());
    }

    [Fact]
    public void Rows_a_later_version_wrote_are_left_out_of_what_they_would_break_and_left_as_they_are()
    {
        JsonObject History(string uid, string action, string title) => Record("item_history", uid, Stamp(2), new JsonObject
        {
            ["entry"] = Group(Stamp(2), new JsonObject
            {
                ["happened_at"] = "2026-12-08T10:00:00",
                ["action"] = action,
                ["source"] = "Capture",
                ["item"] = ItemC,
                ["kind"] = "Task",
                ["title"] = title,
            }),
            ["shown"] = Group(Stamp(2), new JsonObject { ["hidden"] = false }),
        });
        JsonObject Filter(string uid, string source, string name) => Record("todo_filters", uid, Stamp(2), new JsonObject
        {
            ["name"] = Group(Stamp(2), new JsonObject { ["name"] = name }),
            ["source"] = Group(Stamp(2), new JsonObject { ["source"] = source }),
            ["position"] = Group(Stamp(2), new JsonObject { ["position"] = 5 }),
        });
        const string LaterHistory = "5e000000-0000-4000-8000-000000000002";
        const string LaterFilter = "6f000000-0000-4000-8000-000000000002";
        const string LaterHours = "7b000000-0000-4000-8000-0000000000d5";

        Merge(
            Item(ItemC, Stamp(1), "Made up laundry"),
            History("5e000000-0000-4000-8000-000000000001", "Done", "Made up laundry"),
            History(LaterHistory, "Snoozed", "Made up later history"),
            Filter("6f000000-0000-4000-8000-000000000001", "Custom", "Made up filter"),
            Filter(LaterFilter, "Smart", "Made up later filter"),
            WorkHours(Hours, Stamp(2), "Monday"),
            WorkHours(LaterHours, Stamp(2), "Someday"));

        Assert.Equal(["Made up laundry"], _database.GetHistory().Select(entry => entry.Title));
        Assert.Empty(_database.SearchHistory("later", 10));
        Assert.DoesNotContain(_database.GetToDoFilters(), filter => filter.Name == "Made up later filter");
        Assert.Contains(_database.GetToDoFilters(), filter => filter.Name == "Made up filter");
        Assert.Equal([DayOfWeek.Monday], _database.GetWeeklyHours().Select(hours => hours.Day));
        Assert.DoesNotContain("Someday", _database.DescribeWork(new DateOnly(2026, 12, 8)), StringComparison.Ordinal);

        Assert.Equal("Snoozed", Scalar("SELECT action FROM item_history WHERE uid = $uid", ("$uid", LaterHistory)));
        Assert.Equal("Smart", Scalar("SELECT source FROM todo_filters WHERE uid = $uid", ("$uid", LaterFilter)));
        Assert.Equal("Someday", Scalar("SELECT day FROM work_hours WHERE uid = $uid", ("$uid", LaterHours)));
        var sent = SentTo(OtherPhone);
        Assert.Equal("Snoozed", sent[$"item_history/{LaterHistory}"]["g"]!["entry"]!["v"]!["action"]!.GetValue<string>());
        Assert.Equal("Smart", sent[$"todo_filters/{LaterFilter}"]["g"]!["source"]!["v"]!["source"]!.GetValue<string>());
        Assert.Equal("Someday", sent[$"work_hours/{LaterHours}"]["g"]!["day"]!["v"]!["day"]!.GetValue<string>());
    }

    [Fact]
    public void A_row_a_later_version_wrote_on_this_PC_before_a_roll_back_is_left_out_too()
    {
        Merge(Item(ItemA, Stamp(1), "Made up streak"), Item(ItemC, Stamp(1), "Made up laundry"));
        Scalar("UPDATE items SET kind = '12' WHERE uid = $uid", ("$uid", ItemA));

        // A number is never read as whichever kind comes at that place.
        Assert.Equal(["Made up laundry"], Titles());
        Assert.Equal("12", Scalar("SELECT kind FROM items WHERE uid = $uid", ("$uid", ItemA)));
    }

    [Theory]
    [InlineData("Day/1/", true)]
    [InlineData("Week/2/", true)]
    [InlineData("Month/1/31", true)]
    [InlineData("Lunar/1/", false)]
    [InlineData("Week/1//Monday,Thursday", false)]
    [InlineData("Week/1", false)]
    [InlineData("2/1/", false)]
    [InlineData("7/1/", false)]
    [InlineData("week/1/", false)]
    [InlineData("Week/often/", false)]
    [InlineData("Month/1/last", false)]
    [InlineData("", false)]
    public void Only_a_way_of_repeating_this_version_writes_is_read_as_one(string text, bool known)
    {
        var read = Recurrence.TryParse(text);

        Assert.Equal(known, read is not null);
        if (known)
        {
            Assert.Equal(text, read!.Format());
            Assert.Equal(Recurrence.Parse(text), read);
        }
    }

    [Fact]
    public void The_kinds_the_schema_says_the_PC_knows_are_the_kinds_it_reads()
    {
        Assert.Equal(Enum.GetNames<ItemKind>().Order(StringComparer.Ordinal), SyncSchema.Shared.PcKinds.Order(StringComparer.Ordinal));
    }
}
