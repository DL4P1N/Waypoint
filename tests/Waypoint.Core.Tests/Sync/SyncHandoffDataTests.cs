using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Schedule;
using System.Text.Json.Nodes;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>What the PC app needs from the data for sync: settings copied at turn-on, and a ring's card found. Made up.</summary>
public sealed class SyncHandoffDataTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 12, 9, 15, 0, 0);
    private readonly TempDatabase _place = new();

    public void Dispose() => _place.Dispose();

    private StoredItem Errand(string title, params DateTime[] reminders)
    {
        _place.Database.CompleteCapture(_place.Database.AddCapture(title),
            [new SortedItem(ItemKind.Task, title, DateOnly.FromDateTime(Now), null, Reminders: reminders.Select(at => new PlannedReminder(at, null)).ToList())]);
        return _place.Database.GetOpenItems().Single(item => item.Title == title);
    }

    [Fact]
    public void Turning_on_copies_the_files_classes_and_bedtime_into_preferences_once()
    {
        var meeting = new ClassMeeting("Made up 101", "Room 4", [DayOfWeek.Monday], new TimeOnly(9, 0), new TimeOnly(10, 15));
        var classes = new ClassSchedule(new DateOnly(2027, 1, 11), new DateOnly(2027, 5, 7), [meeting], []);
        var file = new BedtimeSettings(SleepHours: 7.5, ReadyMinutes: 30, LatestBedtime: new TimeOnly(0, 30), RoutineSteps: ["Made up step"]);

        Assert.True(SyncSettingsCopy.Copy(_place.Database, classes, file));

        var saved = ClassSetup.Read(_place.Database)!;
        Assert.Equal("Made up 101", Assert.Single(saved.Classes!).Course);
        Assert.Equal(new DateOnly(2027, 1, 11), saved.TermStart);
        var bedtime = _place.Database.GetBedtimeChoices();
        Assert.Equal(7.5, bedtime.SleepHours);
        Assert.Equal(30, bedtime.ReadyMinutes);
        Assert.Equal("00:30", bedtime.LatestBedtime);
        Assert.Equal(["Made up step"], bedtime.RoutineSteps!);
        Assert.True(bedtime.EveningStep);

        // A second time finds nothing new to write.
        Assert.False(SyncSettingsCopy.Copy(_place.Database, classes, file));
    }

    [Fact]
    public void What_the_page_saved_is_kept_over_the_file()
    {
        _place.Database.SetBedtimeChoices(new BedtimeChoices(SleepHours: 9));
        ClassSetup.Save(_place.Database, new ClassesForm(null, null, []));
        var meeting = new ClassMeeting("Made up 202", "", [DayOfWeek.Friday], new TimeOnly(13, 0), new TimeOnly(14, 0));

        SyncSettingsCopy.Copy(_place.Database, new ClassSchedule(DateOnly.MinValue, DateOnly.MaxValue, [meeting], []), new BedtimeSettings(SleepHours: 6));

        Assert.Empty(ClassSetup.Read(_place.Database)!.Classes!);
        Assert.Equal(9, _place.Database.GetBedtimeChoices().SleepHours);
    }

    [Fact]
    public void A_ring_finds_its_reminder_row_or_else_the_item()
    {
        var errand = Errand("Made up errand", Now.AddMinutes(-1));
        _place.Database.TurnSyncOn(new string('a', 32), DateTimeOffset.UtcNow);
        var uid = _place.Database.ItemUid(errand.Id)!;
        var at = Now.AddMinutes(-1).ToString("yyyy-MM-ddTHH:mm:ss");

        var found = _place.Database.FindRingReminder(uid, at)!;
        Assert.NotEqual(0, found.Id);
        Assert.Equal(at, found.RemindAt);
        Assert.Equal(errand.Id, found.Item.Id);

        // The phone settled it, so its row is gone here: the card is for the item.
        _place.Database.DismissReminder(found);
        var bare = _place.Database.FindRingReminder(uid, at)!;
        Assert.Equal(0, bare.Id);
        Assert.Equal(at, bare.RemindAt);
        Assert.Empty(_place.Database.OpenItemReminders(errand.Id)!);

        // Not now on that card makes a row, which syncs back.
        _place.Database.SnoozeReminder(bare, Now.AddMinutes(10));
        Assert.Equal(["2026-12-09T15:10:00"], _place.Database.OpenItemReminders(errand.Id));

        _place.Database.SetDone(errand, true);
        Assert.Null(_place.Database.FindRingReminder(uid, at));
        Assert.Null(_place.Database.OpenItemReminders(errand.Id));
        Assert.Null(_place.Database.FindRingReminder("no-such-uid", at));
    }

    [Fact]
    public void Before_sync_is_on_nothing_has_a_uid()
    {
        var errand = Errand("Made up errand");
        Assert.Null(_place.Database.ItemUid(errand.Id));
        Assert.Null(_place.Database.FindRingReminder("anything", "2026-12-09T15:00:00"));
    }

    [Fact]
    public void Phone_only_keeps_reminders_off_discord_by_a_device_preference() =>
        Assert.StartsWith("discord_", WaypointWorker.PhoneOnlyPreference);
    [Fact]
    public void A_phone_history_row_without_a_source_points_at_its_item()
    {
        // The phone has no source column, so its History rows leave it out (sync/schema.json default Capture).
        _place.Database.TurnSyncOn(new string('a', 32), DateTimeOffset.UtcNow);
        var store = new PcSyncStore(_place.Database, new string('a', 32), Path.Combine(_place.Folder, "sync-cursors.json"));
        var stamp = $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds():D13}-0001-2f7ae4ac";
        var item = JsonNode.Parse("""
            {"t":"items","u":"af477c52-c0d0-4ba3-b108-a8bf9b8f8ac0","born":"STAMP","gone":null,"g":{
              "kind":{"s":"STAMP","v":{"kind":"Task"}},
              "text":{"s":"STAMP","v":{"title":"Made up dishes","body":null,"edited_at":null}},
              "close":{"s":"STAMP","v":{"done":true,"done_at":"2026-12-09T02:57:50","canceled":false}}}}
            """.Replace("STAMP", stamp, StringComparison.Ordinal))!.AsObject();
        var history = JsonNode.Parse("""
            {"t":"item_history","u":"6ea0270f-9f8c-4bb9-a7c3-7403b2bac659","born":"STAMP","gone":null,"g":{
              "entry":{"s":"STAMP","v":{"happened_at":"2026-12-09T02:57:50","action":"Done","item":"af477c52-c0d0-4ba3-b108-a8bf9b8f8ac0",
                "kind":"Task","title":"Made up dishes","due_date":"2026-12-09","next_due_date":null,"usual_date":null,"reminders":null,"undoes":null}},
              "shown":{"s":"STAMP","v":{"hidden":false}}}}
            """.Replace("STAMP", stamp, StringComparison.Ordinal))!.AsObject();

        store.Stage("2f7ae4ac" + new string('0', 24), [SyncJson.FromJson(item), SyncJson.FromJson(history)]);
        var merged = store.MergeStaged("2f7ae4ac" + new string('0', 24), new SyncCursor("UFFSU1RVVldYWVpbXF1eXw", 2), DateTimeOffset.UtcNow);

        Assert.Null(merged.Refused);
        Assert.Equal(2, merged.Merged);
        Assert.Contains(_place.Database.GetHistory(), entry => entry.Title == "Made up dishes");
    }
}
