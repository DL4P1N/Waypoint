using System.Text.Json.Nodes;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// What the PC does by itself when a reminder went out never beats a change made on a phone it hasn't heard of yet
/// (docs/design/sync-design.md 2.8). Every value is made up.
/// </summary>
public sealed class SyncSettleTests : IDisposable
{
    private const string Device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";
    private const string Phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6";

    private readonly TempDatabase _place = new();
    // One moment for the whole test, so one running as midnight passes still sees one day.
    private readonly DateTime _now;
    private readonly DateTimeOffset _start;
    private readonly DateOnly _today;

    public SyncSettleTests()
    {
        _now = DateTime.Now;
        _start = new DateTimeOffset(_now).ToUniversalTime().AddHours(-3);
        _today = DateOnly.FromDateTime(_now);
    }

    private WaypointDatabase Database => _place.Database;

    public void Dispose() => _place.Dispose();

    /// <summary>An item from the phone, due today, whose reminder is due now, as the phone made it three hours ago.</summary>
    private (string Uid, PcSyncStore Store) FromPhone(string? recurrence)
    {
        Database.TurnSyncOn(Device, _start);
        var store = new PcSyncStore(Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"));
        const string uid = "1a000000-0000-4000-8000-000000000041";
        Merge(store, Record(uid, _start, null, _today, recurrence));
        return (uid, store);
    }

    private static void Merge(PcSyncStore store, SyncRecord record)
    {
        store.Stage(Phone, [record]);
        Assert.Null(store.MergeStaged(Phone, new SyncCursor("phone-epoch", 1), DateTimeOffset.UtcNow).Refused);
    }

    private static string Stamp(DateTimeOffset at) => $"{at.ToUnixTimeMilliseconds():D13}-0000-{Phone[..8]}";

    private SyncRecord Record(string uid, DateTimeOffset at, string? scheduleBase, DateOnly due, string? recurrence)
    {
        var born = Stamp(_start);
        return new SyncRecord("items", uid, born, null, new Dictionary<string, SyncGroup>
        {
            ["kind"] = new(born, null, new JsonObject { ["kind"] = "Reminder" }),
            ["text"] = new(born, null, new JsonObject { ["title"] = "Made up call", ["body"] = null, ["edited_at"] = null }),
            ["schedule"] = new(Stamp(at), scheduleBase, new JsonObject
            {
                ["due_date"] = due.ToString("yyyy-MM-dd"), ["due_time"] = "00:00", ["end_time"] = null, ["usual_date"] = null, ["recurrence"] = recurrence,
                ["repeat_minutes"] = null, ["remind_before"] = null,
                ["reminders"] = new JsonArray(new JsonObject { ["at"] = $"{due:yyyy-MM-dd}T00:00:00", ["message"] = null, ["follow_up"] = false }),
            }),
            ["close"] = new(born, null, new JsonObject { ["done"] = false, ["done_at"] = null, ["canceled"] = false }),
        });
    }

    [Theory]
    [InlineData(null)]
    [InlineData("Week/1/")]
    public void AReminderThatWentOutDoesNotUndoAMoveMadeOnThePhone(string? recurrence)
    {
        var (uid, store) = FromPhone(recurrence);
        Database.SettleSentReminder(Database.GetDueReminders(_now).Single(), _now);
        Assert.Empty(Database.GetDueReminders(_now));

        // An hour before it went out, the phone had moved it to tomorrow, and only syncs now.
        var tomorrow = _today.AddDays(1);
        Merge(store, Record(uid, _start.AddHours(2), null, tomorrow, recurrence));

        Assert.Equal(tomorrow, Database.GetOpenItems().Single().DueDate);
        Assert.Single(Database.GetDueReminders(tomorrow.ToDateTime(new TimeOnly(0, 0))));
    }

    [Fact]
    public void TheOtherDevicesStillHearThatItWentOut()
    {
        var (uid, _) = FromPhone(null);
        Database.SettleSentReminder(Database.GetDueReminders(_now).Single(), _now);

        var sent = Database.ReadSyncFeed(Phone, new SyncCursor("old", 0), 1000, 1 << 20).Records.Single(record => record.Uid == uid);
        var schedule = sent.Groups["schedule"];
        Assert.Empty(schedule.Value["reminders"]!.AsArray());
        Assert.Equal(Stamp(_start), schedule.Base);
        Assert.True(HlcStamp.Compare(schedule.Stamp, Stamp(_start)) > 0);
        Assert.True(HlcStamp.Compare(schedule.Stamp, Stamp(_start.AddSeconds(1))) < 0);
    }

    [Theory]
    [InlineData("Task", 0, false)]
    [InlineData("Task", 60, true)]
    [InlineData("Reminder", 1440, false)]
    public void ARemindMePickedOnThePhoneIsKeptWhenThePcMovesTheItemOn(string kind, int before, bool alreadyWentOff)
    {
        Database.TurnSyncOn(Device, _start);
        var store = new PcSyncStore(Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"));
        const string uid = "1a000000-0000-4000-8000-000000000043";
        var due = _today.AddDays(2);
        var record = Record(uid, _start, null, due, "Week/1/");
        record.Groups["kind"].Value["kind"] = kind;
        var schedule = record.Groups["schedule"].Value;
        (schedule["due_time"], schedule["remind_before"]) = ("19:00", (long)before);
        var dueAt = due.ToDateTime(new TimeOnly(19, 0));
        schedule["reminders"] = alreadyWentOff ? new JsonArray() : new JsonArray(new JsonObject { ["at"] = $"{dueAt.AddMinutes(-before):yyyy-MM-ddTHH:mm:ss}", ["message"] = null, ["follow_up"] = false });
        Merge(store, record);

        Database.SetDone(Database.GetOpenItems().Single(), true);

        var next = Database.GetOpenItems().Single();
        Assert.True(next.DueDate > due);
        var nextAt = next.DueDate!.Value.ToDateTime(new TimeOnly(19, 0));
        List<DateTime> wanted = kind == "Reminder" ? [nextAt.AddMinutes(-before), nextAt] : [nextAt.AddMinutes(-before)];
        Assert.Equal(wanted, Reminders(store, uid));

        // Moved to another day here, it keeps it too, even once this date's has gone off.
        Database.SettleSentReminder(Database.GetDueReminders(nextAt.AddMinutes(-before))[0], nextAt.AddMinutes(-before));
        var moved = Database.GetOpenItems().Single();
        Database.ChangeItem(new ItemChange(moved.Source, moved.Id, ChangeAction.Update, DueDate: moved.DueDate!.Value.AddDays(1), DueTime: new TimeOnly(20, 0)), _now);
        Assert.Contains(moved.DueDate!.Value.AddDays(1).ToDateTime(new TimeOnly(20, 0)).AddMinutes(-before), Reminders(store, uid));
    }

    private List<DateTime> Reminders(PcSyncStore store, string uid) =>
        [.. Database.ReadSyncRecord("items", uid)!.Groups["schedule"].Value["reminders"]!.AsArray().Select(reminder => DateTime.Parse(reminder!["at"]!.GetValue<string>(), System.Globalization.CultureInfo.InvariantCulture))];

    [Fact]
    public void ADoseThatWentPastDoesNotUndoANewTimeSetOnThePhone()
    {
        var yesterday = _today.AddDays(-1);
        Database.TurnSyncOn(Device, _start);
        var store = new PcSyncStore(Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"));
        const string uid = "1a000000-0000-4000-8000-000000000042";
        SyncRecord Dose(DateTimeOffset at, string time)
        {
            var record = Record(uid, at, null, yesterday, "Day/1/");
            record.Groups["schedule"].Value["due_time"] = time;
            return record with { Groups = new Dictionary<string, SyncGroup>(record.Groups) { ["dose"] = new(Stamp(_start), null, new JsonObject { ["dose"] = true }) } };
        }

        Merge(store, Dose(_start, "08:00"));
        Database.MoveOnPastDoses(_now);
        Assert.Equal(_today, Database.GetOpenItems().Single().DueDate);

        Merge(store, Dose(_start.AddHours(2), "21:00"));
        Database.MoveOnPastDoses(_now);

        var item = Database.GetOpenItems().Single();
        Assert.Equal(_today, item.DueDate);
        Assert.Equal(21, item.DueAt!.Value.Hour);
    }
}
