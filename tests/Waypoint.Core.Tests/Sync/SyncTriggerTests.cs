using System.Globalization;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// The generated sync_ triggers (docs/design/sync-design.md 1.6), table by table: an insert logs a birth with a uid, each
/// group's update stamps that group and no other, a delete logs the delete, and nothing is logged while a merge is
/// applying. All data is made up.
/// </summary>
public sealed class SyncTriggerTests : IDisposable
{
    private const string Device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";

    private static readonly Dictionary<string, string> NewRows = new()
    {
        ["calendars"] = "INSERT INTO calendars (name, host, added_at) VALUES ('Made up calendar', 'example.test', '2026-12-08T09:00:00')",
        ["calendar_type_rules"] = "INSERT INTO calendar_type_rules (calendar_id, scope, key, type, created_at) VALUES (1, 'series', 'made-up-series', 'Class', '2026-12-08T09:00:00')",
        ["regular_schedule"] = "INSERT INTO regular_schedule (name, type, days, start_time, end_time, added_at) VALUES ('Made up 101', 'Class', 'Monday', '09:00', '10:00', '2026-12-08T09:00:00')",
        ["calendar_events"] ="INSERT INTO calendar_events (uid, event_uid, title, due_date) VALUES ('evt-test@calendar.invalid', 'evt-test@calendar.invalid', 'Made up quiz', '2026-12-10')",
        ["todo_filters"] = "INSERT INTO todo_filters (name, source) VALUES ('Errands', 'Custom')",
        ["note_folders"] = "INSERT INTO note_folders (name, created_at) VALUES ('Shed', '2026-12-08T09:00:00')",
        ["lists"] = "INSERT INTO lists (name, created_at) VALUES ('Camping', '2026-12-08T09:00:00')",
        ["items"] = "INSERT INTO items (capture_id, kind, title) VALUES (1, 'Task', 'Made up walk')",
        ["list_entries"] = "INSERT INTO list_entries (list_id, text, added_at) VALUES (1, 'Rope', '2026-12-08T09:00:00')",
        ["item_history"] = "INSERT INTO item_history (happened_at, action, source, item_id, kind, title) VALUES ('2026-12-08T10:00:00', 'Done', 'Capture', 1, 'Task', 'Made up errand')",
        ["activation_sessions"] = "INSERT INTO activation_sessions (task_ref, task_title, action, status, started_at, method) VALUES ('item:1', 'Made up errand', 'Open it', 'Active', '2026-12-08T10:00:00', 'Two minutes')",
        ["handoffs"] = "INSERT INTO handoffs (project, created_at) VALUES ('Made up report', '2026-12-08T10:00:00')",
        ["dose_taken"] = "INSERT INTO dose_taken (item_id, due_on, taken_at) VALUES (2, '2026-12-08', '2026-12-08T08:00:00')",
        ["reminder_answers"] = "INSERT INTO reminder_answers (answered_at, item_ref, answer) VALUES ('2026-12-08T10:00:00', 'item:1', 'Done')",
        ["feedback"] = "INSERT INTO feedback (at, feature) VALUES ('2026-12-08T10:00:00', 'Made up feature')",
        ["work_hours"] = "INSERT INTO work_hours (day, start_time, end_time) VALUES ('Mon', '09:00', '17:00')",
        ["work_dates"] = "INSERT INTO work_dates (work_date) VALUES ('2026-12-09')",
        ["bedtime_marks"] = "INSERT INTO bedtime_marks (morning, step) VALUES ('2026-12-09', 'Teeth')",
        ["preferences"] = "INSERT INTO preferences (key, value) VALUES ('wait_hours', '48')",
        ["budget_categories"] = "INSERT INTO budget_categories (name, monthly_cents) VALUES ('Made up snacks', 5000)",
        ["budget_accounts"] = "INSERT INTO budget_accounts (name, kind, balance_cents, updated_on) VALUES ('Made up Checking', 'Checking', 120000, '2026-12-08')",
        ["merchant_rules"] = "INSERT INTO merchant_rules (match, category) VALUES ('MADE UP CAFE', 'Food')",
        ["wait_list"] = "INSERT INTO wait_list (description, price_cents, added_at) VALUES ('Made up lamp', 4500, '2026-12-08T09:00:00')",
        ["other_income"] = "INSERT INTO other_income (received_on, source, amount_cents) VALUES ('2026-12-08', 'Made up sale', 2000)",
        ["checking_activity"] = "INSERT INTO checking_activity (import_key, posted_on, description, cents) VALUES ('made-up-key-1', '2026-12-08', 'MADE UP DEPOSIT', 50000)",
        ["card_payments"] = "INSERT INTO card_payments (import_key, account, paid_on, cents) VALUES ('made-up-pay-1', 'Made up Card', '2026-12-08', 3000)",
        ["budget_schedule"] = "INSERT INTO budget_schedule (label, amount_cents, days) VALUES ('Made up rent', 90000, '1')",
        ["pay_calendar"] = "INSERT INTO pay_calendar (schedule_id, pay_on) VALUES (1, '2026-12-15')",
        ["pay_deposits"] = "INSERT INTO pay_deposits (label, due_on, received_on, cents) VALUES ('Made up pay', '2026-12-15', '2026-12-15', 100000)",
        ["credit_scores"] = "INSERT INTO credit_scores (on_date, score, added_at) VALUES ('2026-12-08', 700, '2026-12-08T09:00:00.0000000-06:00')",
        ["net_worth_snapshots"] = "INSERT INTO net_worth_snapshots (day, assets_cents, owed_cents, parts) VALUES ('2026-12-08', 100, 50, '[]')",
        ["brokerage_deposits"] = "INSERT INTO brokerage_deposits (received_on, cents) VALUES ('2026-12-08', 2500)",
        ["import_matches"] = "INSERT INTO import_matches (import_key, item_id, typed) VALUES ('made-up-key-2', 1, 1)",
        ["repayments"] = "INSERT INTO repayments (message_id, payer, cents, received_on, status) VALUES ('app|made-up-1', 'Alex Rivera', 1850, '2026-12-07', 'pending')",
        ["repayment_shares"] = "INSERT INTO repayment_shares (repayment_key, item_id, cents) VALUES ('app|made-up-1', 1, 1000)",
    };

    private readonly TempDatabase _place = new();
    private readonly SqliteConnection _connection;

    public SyncTriggerTests()
    {
        // Parents for the rows under test, made before sync is on, so each table has a second row to point at.
        _place.Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        _connection = new SqliteConnection($"Data Source={_place.Path_}");
        _connection.Open();
        Run("""
            INSERT INTO captures (id, text, created_at) VALUES (1, 'Made up errand', '2026-12-08T09:00:00.0000000-06:00'), (2, 'Made up vitamin', '2026-12-08T09:00:00.0000000-06:00');
            INSERT INTO items (id, capture_id, kind, title) VALUES (1, 1, 'Task', 'Made up errand'), (2, 2, 'Task', 'Made up vitamin');
            INSERT INTO calendar_events (id, uid, event_uid, title, due_date) VALUES (1, 'evt-1@calendar.invalid', 'evt-1@calendar.invalid', 'Made up essay', '2026-12-09'), (2, 'evt-2@calendar.invalid', 'evt-2@calendar.invalid', 'Made up lab', '2026-12-11');
            INSERT INTO todo_filters (id, name, source) VALUES (1, 'Personal', 'Personal'), (2, 'Home', 'Custom');
            INSERT INTO note_folders (id, name, created_at) VALUES (1, 'Garden', '2026-12-08T09:00:00'), (2, 'School', '2026-12-08T09:00:00');
            INSERT INTO lists (id, name, created_at) VALUES (1, 'Packing', '2026-12-08T09:00:00'), (2, 'Groceries', '2026-12-08T09:00:00');
            INSERT INTO budget_schedule (id, label, amount_cents, days) VALUES (1, 'Made up phone bill', 4000, '5'), (2, 'Made up paycheck', 100000, '15');
            """);
    }

    public void Dispose()
    {
        _connection.Dispose();
        _place.Dispose();
    }

    public static TheoryData<string> Tables()
    {
        var data = new TheoryData<string>();
        foreach (var table in SyncSchema.Shared.Tables.Where(table => table.Pc is not null))
        {
            data.Add(table.Name);
        }

        return data;
    }

    [Fact]
    public void EveryPcTableHasATestRow() =>
        Assert.Equal(SyncSchema.Shared.Tables.Where(table => table.Pc is not null).Select(table => table.Name).Order(), NewRows.Keys.Order());

    [Theory]
    [MemberData(nameof(Tables))]
    public void InsertLogsABirthWithAUid(string table)
    {
        var spec = SyncSchema.Shared.Table(table)!;
        var before = Seq();
        Run(NewRows[table]);
        var uid = LastUid(spec);

        Assert.False(string.IsNullOrEmpty(uid));
        var (born, hlc, gone, seq) = Row(table, uid);
        Assert.NotNull(HlcStamp.Parse(born));
        Assert.Equal(born, hlc);
        Assert.Null(gone);
        Assert.True(seq > before);
        Assert.Empty(Fields(table, uid));
        Assert.Equal(_place.Database.SyncClock.Device, HlcStamp.DeviceOf(born));
    }

    [Theory]
    [MemberData(nameof(Tables))]
    public void EachGroupsUpdateStampsThatGroupOnly(string table)
    {
        var spec = SyncSchema.Shared.Table(table)!;
        Run(NewRows[table]);
        var uid = LastUid(spec);
        var rowid = (long)Scalar($"SELECT rowid FROM {table} WHERE {Where(spec)}", uid)!;
        var groups = spec.Groups.Where(group => group.Fields.Any(field => field.Pc.Kind is SyncPlaceKind.Column or SyncPlaceKind.TextRef)).ToList();
        Assert.NotEmpty(groups);

        foreach (var group in groups)
        {
            var field = group.Fields.First(field => field.Pc.Kind is SyncPlaceKind.Column or SyncPlaceKind.TextRef);
            var column = field.Pc.Column!;
            var old = Scalar($"SELECT {column} FROM {table} WHERE rowid = $1", rowid);
            var hlcBefore = Row(table, uid).Hlc;
            var fieldsBefore = Fields(table, uid);

            Run($"UPDATE {table} SET {column} = $1 WHERE rowid = $2", NewValue(table, field, old), rowid);

            var fields = Fields(table, uid);
            Assert.True(fields.ContainsKey(group.Name), $"{table}.{column} didn't stamp {group.Name}.");
            Assert.True(HlcStamp.Compare(fields[group.Name].Stamp, hlcBefore) > 0);
            Assert.Equal(fields[group.Name].Stamp, Row(table, uid).Hlc);
            Assert.All(fieldsBefore.Where(pair => pair.Key != group.Name), pair => Assert.Equal(pair.Value, fields[pair.Key]));
            Assert.Equal(fieldsBefore.Keys.Append(group.Name).Distinct().Order(), fields.Keys.Order());
        }
    }

    [Theory]
    [MemberData(nameof(Tables))]
    public void DeleteLogsTheDelete(string table)
    {
        var spec = SyncSchema.Shared.Table(table)!;
        Run(NewRows[table]);
        var uid = LastUid(spec);

        Run($"DELETE FROM {table} WHERE {Where(spec)}", uid);

        var (_, hlc, gone, _) = Row(table, uid);
        Assert.NotNull(gone);
        Assert.Equal(gone, hlc);
    }

    [Theory]
    [MemberData(nameof(Tables))]
    public void NothingIsLoggedWhileApplying(string table)
    {
        var spec = SyncSchema.Shared.Table(table)!;
        Run(NewRows[table]);
        var uid = LastUid(spec);
        var rows = Scalar("SELECT COUNT(*) FROM sync_rows");
        var fields = Scalar("SELECT COUNT(*) FROM sync_fields");
        var clock = Scalar("SELECT wall || '-' || counter || '-' || seq FROM sync_clock");

        Run("UPDATE sync_clock SET applying = 1");
        var field = spec.Groups.SelectMany(group => group.Fields).First(field => field.Pc.Kind is SyncPlaceKind.Column or SyncPlaceKind.TextRef);
        Run($"UPDATE {table} SET {field.Pc.Column} = $1 WHERE {Where(spec)}", NewValue(table, field, Scalar($"SELECT {field.Pc.Column} FROM {table} WHERE {Where(spec)}", uid)), uid);
        Run($"DELETE FROM {table} WHERE {Where(spec)}", uid);
        Run(NewRows[table]);
        Run("UPDATE sync_clock SET applying = 0");

        Assert.Equal(rows, Scalar("SELECT COUNT(*) FROM sync_rows"));
        Assert.Equal(fields, Scalar("SELECT COUNT(*) FROM sync_fields"));
        Assert.Equal(clock, Scalar("SELECT wall || '-' || counter || '-' || seq FROM sync_clock"));
        Assert.Null(Row(table, uid).Gone);
    }

    [Theory]
    [InlineData("reminders", "INSERT INTO reminders (item_id, remind_at, message) VALUES (3, '2026-12-09T09:00:00', NULL)", "items", "schedule")]
    [InlineData("waiting_on", "INSERT INTO waiting_on (item_id, who, since, follow_up_on) VALUES (3, 'Made up neighbor', '2026-12-08T09:00:00', '2026-12-11')", "items", "waiting")]
    [InlineData("calendar_reminders", "INSERT INTO calendar_reminders (event_id, remind_at, message) VALUES (3, '2026-12-09T09:00:00', NULL)", "calendar_events", "nudges")]
    public void EmbeddedChildrenStampTheirParentsGroup(string child, string insert, string parent, string group)
    {
        Run(parent == "items" ? "INSERT INTO items (id, capture_id, kind, title) VALUES (3, 1, 'Task', 'Made up call')" : "INSERT INTO calendar_events (id, uid, event_uid, title, due_date) VALUES (3, 'evt-3@calendar.invalid', 'evt-3@calendar.invalid', 'Made up test', '2026-12-12')");
        var uid = (string)Scalar($"SELECT uid FROM {parent} WHERE id = 3")!;

        Run(insert);
        var inserted = Fields(parent, uid)[group].Stamp;
        Run($"UPDATE {child} SET {(child == "waiting_on" ? "who = 'Made up cousin'" : "message = 'Bring the folder'")}");
        var updated = Fields(parent, uid)[group].Stamp;
        Run($"DELETE FROM {child}");
        var deleted = Fields(parent, uid)[group].Stamp;

        Assert.True(HlcStamp.Compare(updated, inserted) > 0);
        Assert.True(HlcStamp.Compare(deleted, updated) > 0);
        Assert.Equal(deleted, Row(parent, uid).Hlc);
        Assert.Equal([group], Fields(parent, uid).Keys);
    }

    [Fact]
    public void ANotesCaptureTextStampsItsTextUntilTheNoteIsEdited()
    {
        Run("INSERT INTO captures (id, text, created_at) VALUES (9, 'Paint the shed', '2026-12-08T09:00:00.0000000-06:00'); INSERT INTO items (id, capture_id, kind, title) VALUES (9, 9, 'Note', 'Shed')");
        var uid = (string)Scalar("SELECT uid FROM items WHERE id = 9")!;

        Run("UPDATE captures SET text = 'Paint the shed green' WHERE id = 9");

        Assert.Equal(["text"], Fields("items", uid).Keys);
        var record = _place.Database.ReadSyncRecord("items", uid)!;
        Assert.Equal("Paint the shed green", record.Groups["text"].Value["body"]!.GetValue<string>());
    }

    [Fact]
    public void ALocalEditAfterAnotherDevicesValueKeepsThatValueAsItsBase()
    {
        Run(NewRows["items"]);
        var uid = LastUid(SyncSchema.Shared.Table("items")!);
        const string phone = "1796745900000-0000-77d0e1aa";
        Run("INSERT INTO sync_fields (table_name, uid, grp, stamp, base, held) VALUES ('items', $1, 'text', $2, NULL, '{\"x\":1}')", uid, phone);

        Run("UPDATE items SET title = 'Made up walk, longer' WHERE uid = $1", uid);
        var first = Fields("items", uid)["text"];
        Run("UPDATE items SET title = 'Made up walk, longer still' WHERE uid = $1", uid);
        var second = Fields("items", uid)["text"];

        Assert.Equal(phone, first.Base);
        Assert.Equal(phone, second.Base);
        Assert.Equal("{\"x\":1}", second.Held);
    }

    [Fact]
    public void AnUpsertOverARowAlreadyLoggedStampsItInsteadOfFailing()
    {
        // INSERT ... ON CONFLICT DO UPDATE overrides any OR IGNORE or OR REPLACE inside the triggers it fires.
        const string upsert = "INSERT INTO preferences (key, value) VALUES ('wait_hours', $1) ON CONFLICT (key) DO UPDATE SET value = excluded.value";
        Run(upsert, "4");
        var born = Row("preferences", "pref:wait_hours");
        Run(upsert, "6");
        Assert.True(HlcStamp.Compare(Fields("preferences", "pref:wait_hours")["value"].Stamp, born.Hlc) > 0);

        Run("DELETE FROM preferences WHERE key = 'wait_hours'");
        Run(upsert, "8");
        Assert.Null(Row("preferences", "pref:wait_hours").Gone);

        const string ensure = "INSERT INTO lists (name, created_at) VALUES ('Packing', '2026-12-08T10:00:00') ON CONFLICT (name) DO UPDATE SET archived_at = NULL";
        Run("UPDATE lists SET archived_at = '2026-12-08T09:30:00' WHERE id = 1");
        Run(ensure);
        Assert.Null(Scalar("SELECT archived_at FROM lists WHERE id = 1"));
    }

    [Fact]
    public void NoSyncTriggerStartsWithStamp()
    {
        var names = new List<string>();
        using (var command = _connection.CreateCommand())
        {
            command.CommandText = "SELECT name FROM sqlite_master WHERE type = 'trigger'";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                names.Add(reader.GetString(0));
            }
        }

        var sync = names.Where(name => name.StartsWith("sync_", StringComparison.Ordinal)).ToList();
        Assert.NotEmpty(sync);
        Assert.All(names.Where(name => name.StartsWith("stamp_", StringComparison.Ordinal)), name => Assert.StartsWith("stamp_", name));
        Assert.Equal(names.Count, sync.Count + names.Count(name => name.StartsWith("stamp_", StringComparison.Ordinal)));
        Assert.DoesNotContain(sync, name => name.Contains("stamp_", StringComparison.Ordinal));
    }

    [Fact]
    public void ReopeningKeepsTheSameTriggers()
    {
        var before = Scalar("SELECT group_concat(name) FROM (SELECT name FROM sqlite_master WHERE type = 'trigger' ORDER BY name)");

        _ = new WaypointDatabase(_place.Path_);

        Assert.Equal(before, Scalar("SELECT group_concat(name) FROM (SELECT name FROM sqlite_master WHERE type = 'trigger' ORDER BY name)"));
    }

    [Fact]
    public void DeleteSendsARealDeleteAndUndoBringsItBack()
    {
        var database = _place.Database;
        database.CompleteCapture(database.AddCapture("Made up chore"), [new SortedItem(ItemKind.Task, "Made up chore", new DateOnly(2026, 12, 10), null)]);
        var item = database.GetOpenItems().Single(open => open.Title == "Made up chore");
        var id = item.Id;
        var uid = (string)Scalar("SELECT uid FROM items WHERE id = $1", id)!;

        var deleted = database.DeleteItem(item, new DateTime(2026, 12, 8, 9, 5, 0))!;
        var gone = Row("items", uid).Gone;
        Assert.NotNull(gone);
        Assert.Equal(1L, Scalar("SELECT COUNT(*) FROM items WHERE id = $1", id));
        Assert.All(deleted.HiddenHistory, history => Assert.NotNull(Row("item_history", (string)Scalar("SELECT uid FROM item_history WHERE id = $1", history)!).Gone));

        database.UndoDelete(deleted, new DateTime(2026, 12, 8, 9, 6, 0));
        var back = Row("items", uid);
        Assert.Null(back.Gone);
        Assert.True(HlcStamp.Compare(back.Hlc, gone) > 0);
        var record = database.ReadSyncRecord("items", uid)!;
        Assert.All(record.Groups.Values, group => Assert.True(HlcStamp.Compare(group.Stamp, gone) > 0));
    }

    private static string Where(SyncTableSpec spec) =>
        spec.PcUidColumn is { } column ? $"{column} = $1" : $"'pref:' || {spec.PcUidFrom} = $1";

    private string LastUid(SyncTableSpec spec) => (string)Scalar(spec.PcUidColumn is { } column
        ? $"SELECT {column} FROM {spec.Pc} ORDER BY rowid DESC LIMIT 1"
        : $"SELECT 'pref:' || {spec.PcUidFrom} FROM {spec.Pc} ORDER BY rowid DESC LIMIT 1")!;

    /// <summary>A value of the field's type that differs from the old one, pointing at the second parent row for a reference.</summary>
    private static object NewValue(string table, SyncFieldSpec field, object? old)
    {
        if (field.Pc.Kind == SyncPlaceKind.TextRef)
        {
            return "item:2";
        }

        if (field.IsReference)
        {
            var target = field.RefByField is not null ? "items" : field.Refs[0];
            return target == "item_history" ? 999L : target == table || old is 2L ? 1L : 2L;
        }

        return field.Type switch
        {
            "bool" => old is long flag && flag == 1 ? 0L : 1L,
            "int" => (old as long? ?? 0) + 1,
            "date" => "2027-01-02",
            "time" => "11:11",
            "moment" => "2027-01-02T03:04:05",
            "json" => "[\"Made up step\"]",
            _ => $"Changed {old}",
        };
    }

    private long Seq() => (long)Scalar("SELECT seq FROM sync_clock")!;

    private (string Born, string Hlc, string? Gone, long Seq) Row(string table, string uid)
    {
        using var command = _connection.CreateCommand();
        command.CommandText = "SELECT born, hlc, gone, seq FROM sync_rows WHERE table_name = $t AND uid = $u";
        command.Parameters.AddWithValue("$t", table);
        command.Parameters.AddWithValue("$u", uid);
        using var reader = command.ExecuteReader();
        Assert.True(reader.Read(), $"No sync_rows entry for {table}/{uid}.");
        return (reader.GetString(0), reader.GetString(1), reader.IsDBNull(2) ? null : reader.GetString(2), reader.GetInt64(3));
    }

    private Dictionary<string, (string Stamp, string? Base, string? Held)> Fields(string table, string uid)
    {
        using var command = _connection.CreateCommand();
        command.CommandText = "SELECT grp, stamp, base, held FROM sync_fields WHERE table_name = $t AND uid = $u";
        command.Parameters.AddWithValue("$t", table);
        command.Parameters.AddWithValue("$u", uid);
        using var reader = command.ExecuteReader();
        var fields = new Dictionary<string, (string, string?, string?)>();
        while (reader.Read())
        {
            fields[reader.GetString(0)] = (reader.GetString(1), reader.IsDBNull(2) ? null : reader.GetString(2), reader.IsDBNull(3) ? null : reader.GetString(3));
        }

        return fields;
    }

    private void Run(string sql, params object?[] values)
    {
        using var command = _connection.CreateCommand();
        command.CommandText = sql;
        for (var i = 0; i < values.Length; i++)
        {
            command.Parameters.AddWithValue($"${i + 1}", values[i] ?? DBNull.Value);
        }

        command.ExecuteNonQuery();
    }

    private object? Scalar(string sql, params object?[] values)
    {
        using var command = _connection.CreateCommand();
        command.CommandText = sql;
        for (var i = 0; i < values.Length; i++)
        {
            command.Parameters.AddWithValue($"${i + 1}", values[i] ?? DBNull.Value);
        }

        return command.ExecuteScalar() is { } value and not DBNull ? value : null;
    }
}
