using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// The restore rule (docs/design/sync-design.md 2.9) and turning sync on (1.7). Every value is made up.
/// </summary>
public sealed class SyncRestoreTests : IDisposable
{
    private const string Device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";
    private const string Phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6";
    private static readonly DateTime Now = new(2026, 12, 8, 9, 0, 0);

    private readonly TempDatabase _place = new();

    private WaypointDatabase Database => _place.Database;

    public void Dispose() => _place.Dispose();

    private string? Add(string title)
    {
        Database.CompleteCapture(Database.AddCapture(title), [new SortedItem(ItemKind.Task, title, new DateOnly(2026, 12, 10), null)]);
        return Database.SyncIsOn ? ItemUid(title) : null;
    }

    private string? ItemUid(string title)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT uid FROM items WHERE title = $title";
        command.Parameters.AddWithValue("$title", title);
        return command.ExecuteScalar() as string;
    }

    private void Rename(string from, string to)
    {
        var item = Database.GetOpenItems().Single(open => open.Title == from);
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE items SET title = $to WHERE id = $id";
        command.Parameters.AddWithValue("$to", to);
        command.Parameters.AddWithValue("$id", item.Id);
        command.ExecuteNonQuery();
    }

    [Fact]
    public void RestoredValuesWinOnEveryDevice()
    {
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var device = Database.SyncClock.Device;
        var uid = Add("Made up errand")!;
        var backup = Database.BackUpNow(Now);
        Rename("Made up errand", "Made up errand, changed later");
        var later = Database.ReadSyncRecord("items", uid)!.Groups["text"].Stamp;

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        var record = Database.ReadSyncRecord("items", uid)!;
        Assert.Equal("Made up errand", record.Groups["text"].Value["title"]!.GetValue<string>());
        Assert.True(HlcStamp.Compare(record.Born, later) > 0);
        Assert.All(record.Groups.Values, group => Assert.Equal(record.Born, group.Stamp));
        Assert.Equal(device, Database.SyncClock.Device);

        // Merged on a phone that had the later title, the restored one wins.
        var phone = new MemoryMergeSource([MergeRecord.From(new SyncRecord("items", uid, "1796742000000-0000-3f2a9c1b", null,
            new Dictionary<string, SyncGroup> { ["text"] = new(later, null, new System.Text.Json.Nodes.JsonObject { ["title"] = "Made up errand, changed later", ["body"] = null, ["edited_at"] = null }) }))], []);
        var outcome = new SyncMerger(MergeProfile.Android(SyncSchema.Shared), phone, Device).Merge([record.ToRecord()], new HlcClock(0, 0), DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
        Assert.Equal("Made up errand", outcome.After[$"items/{uid}"]!.Groups["text"].Value["title"]!.GetValue<string>());
    }

    [Fact]
    public void RowsMissingFromTheBackupAreNotSentAsDeleted()
    {
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var kept = Add("Made up errand")!;
        var backup = Database.BackUpNow(Now);
        var added = Add("Made up call")!;

        Database.RestoreBackup(backup, Now.AddMinutes(5));

        // It's off this PC until the next sync, and the change log knows nothing of it, so a phone that has it sends it back.
        Assert.Null(ItemUid("Made up call"));
        Assert.Null(Database.ReadSyncRecord("items", added));
        Assert.True(Database.ReadSyncRecord("items", kept)!.Live);
        var feed = Database.ReadSyncFeed(Phone, new SyncCursor("old", 0), 1000, 1 << 20);
        Assert.DoesNotContain(feed.Records, record => record.IsGone);
    }

    private static void AddTo(WaypointDatabase database, string title) =>
        database.CompleteCapture(database.AddCapture(title), [new SortedItem(ItemKind.Task, title, new DateOnly(2026, 12, 10), null)]);

    private static List<string> Titles(WaypointDatabase database) => database.GetOpenItems().Select(open => open.Title).Order().ToList();

    private PcSyncStore PcStore() => new(Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"));

    /// <summary>A stand-in phone: another data layer, under the phone's id, with its own cursors.</summary>
    private static PcSyncStore PhoneStore(TempDatabase place) => new(place.Database, Phone, Path.Combine(place.Folder, "sync-cursors.json"));

    /// <summary>
    /// One whole sync between this PC and the stand-in phone, step for step as a session runs it (SyncSession's hello,
    /// and SyncClient.sync on the phone): each side offers again what came from the other when the other's feed has
    /// started over, the phone sends its changes from where the PC says it is, then takes the PC's from its own cursor.
    /// </summary>
    private static void Sync(PcSyncStore pc, PcSyncStore phone)
    {
        var now = DateTimeOffset.UtcNow;
        var merged = pc.CursorFor(Phone);
        if (merged?.Epoch != phone.Epoch)
        {
            pc.OfferAgain(Phone);
        }

        var yours = new SyncCursor(phone.Epoch, merged is { } cursor && cursor.Epoch == phone.Epoch ? cursor.Seq : 0);
        if (phone.CursorFor(Device)?.Epoch != pc.Epoch)
        {
            phone.OfferAgain(Device);
        }

        var push = phone.ReadFeed(Device, yours, int.MaxValue, int.MaxValue);
        pc.Stage(Phone, push.Records);
        Assert.Null(pc.MergeStaged(Phone, new SyncCursor(phone.Epoch, push.Through), now).Refused);

        var pull = pc.ReadFeed(Phone, phone.CursorFor(Device) ?? new SyncCursor(pc.Epoch, 0), int.MaxValue, int.MaxValue);
        phone.Stage(Device, pull.Records);
        Assert.Null(phone.MergeStaged(Device, new SyncCursor(pc.Epoch, pull.Through), now).Refused);
    }

    private static bool AnyGone(PcSyncStore store, string peer) =>
        store.ReadFeed(peer, new SyncCursor("old", 0), int.MaxValue, int.MaxValue).Records.Any(record => record.IsGone);

    [Fact]
    public void ARestoreTakesNothingOffThePhoneAndWhatTheBackupLacksComesBackFromIt()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        Add("Made up errand");

        // The copy is from before the phone paired.
        var backup = Database.BackUpNow(Now);
        AddTo(other.Database, "Made up phone errand");
        Sync(pc, phone);
        Add("Made up call");
        Sync(pc, phone);
        Add("Made up, never synced");
        string[] synced = ["Made up call", "Made up errand", "Made up phone errand"];
        Assert.Equal(synced, Titles(other.Database));

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        // Until the next sync this PC shows only what the backup holds, and it has no delete to send.
        Assert.Equal(["Made up errand"], Titles(Database));
        Assert.False(AnyGone(pc, Phone));

        Sync(pc, phone);

        // Nothing went from the phone. What it made, and what it only ever got from this PC, came back here.
        Assert.Equal(synced, Titles(other.Database));
        Assert.Equal(synced, Titles(Database));
        Assert.False(AnyGone(pc, Phone));
        Assert.False(AnyGone(phone, Device));

        // And once more changes nothing.
        Sync(pc, phone);
        Assert.Equal(synced, Titles(other.Database));
        Assert.Equal(synced, Titles(Database));
    }

    [Fact]
    public void APhoneRestoredFromBeforeItPairedTakesNothingOffThisPc()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        AddTo(other.Database, "Made up phone errand");
        var backup = other.Database.BackUpNow(Now);
        Add("Made up errand");
        Sync(pc, phone);
        AddTo(other.Database, "Made up phone call");
        Sync(pc, phone);
        string[] all = ["Made up errand", "Made up phone call", "Made up phone errand"];
        Assert.Equal(all, Titles(Database));

        Assert.True(other.Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);
        Assert.Equal(["Made up phone errand"], Titles(other.Database));
        Assert.False(AnyGone(phone, Device));

        Sync(pc, phone);

        // Everything only this PC ever had is still here, and so is what the phone made after its copy: both are back on it.
        Assert.Equal(all, Titles(Database));
        Assert.Equal(all, Titles(other.Database));
    }

    [Fact]
    public void ASecondRestoreStraightAfterTheFirstStillTakesNothingOffThePhone()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        Add("Made up errand");
        var first = Database.BackUpNow(Now);
        AddTo(other.Database, "Made up phone errand");
        Sync(pc, phone);
        Add("Made up call");
        var second = Database.BackUpNow(Now.AddMinutes(1));
        Sync(pc, phone);
        string[] all = ["Made up call", "Made up errand", "Made up phone errand"];

        // Two restores with no sync in between, the second from a copy that holds more than the first.
        Assert.True(Database.RestoreBackup(first, Now.AddMinutes(5)).Restored);
        Assert.True(Database.RestoreBackup(second, Now.AddMinutes(6)).Restored);
        Assert.False(AnyGone(pc, Phone));
        Sync(pc, phone);
        Assert.Equal(all, Titles(other.Database));
        Assert.Equal(all, Titles(Database));

        // And one after a sync, back to the first copy.
        Assert.True(Database.RestoreBackup(first, Now.AddMinutes(7)).Restored);
        Assert.Equal(["Made up errand"], Titles(Database));
        Assert.False(AnyGone(pc, Phone));
        Sync(pc, phone);
        Assert.Equal(all, Titles(other.Database));
        Assert.Equal(all, Titles(Database));
    }

    [Fact]
    public void SwitchingBackAfterARestoreTakesNothingOffThePhoneEither()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        Add("Made up errand");
        var backup = Database.BackUpNow(Now);
        Add("Made up call");
        AddTo(other.Database, "Made up phone errand");
        Sync(pc, phone);
        string[] all = ["Made up call", "Made up errand", "Made up phone errand"];

        var restored = Database.RestoreBackup(backup, Now.AddMinutes(5));
        Assert.True(restored.Restored);
        Assert.Equal(["Made up errand"], Titles(Database));

        // The copy saved just before the restore is restored in turn, with no sync in between.
        Assert.True(Database.RestoreBackup(restored.SafetyCopy!, Now.AddMinutes(6)).Restored);
        Assert.Equal(all, Titles(Database));
        Assert.False(AnyGone(pc, Phone));
        Sync(pc, phone);
        Assert.Equal(all, Titles(other.Database));
        Assert.Equal(all, Titles(Database));
    }

    [Fact]
    public void WhatWasFinishedSinceTheBackupKeepsItsHistoryAndEndsTheSameOnBoth()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        Add("Made up errand");
        Database.CompleteCapture(Database.AddCapture("Water plants"), [new SortedItem(ItemKind.Reminder, "Water plants", new DateOnly(2026, 12, 8), null, Recurs: Recurrence.Parse("Day/7/"))]);
        var backup = Database.BackUpNow(Now);
        Sync(pc, phone);

        // Both are finished on the phone since the backup, and this PC has heard.
        foreach (var open in other.Database.GetOpenItems())
        {
            other.Database.ChangeItem(new ItemChange(ItemSource.Capture, open.Id, ChangeAction.Done), Now.AddMinutes(1));
        }

        Sync(pc, phone);
        Assert.Equal(new DateOnly(2026, 12, 15), Database.GetOpenItems().Single().DueDate);

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);
        Sync(pc, phone);

        // The History rows made since aren't in the backup, so they stay. The errand the backup holds open is open
        // again, with its Done still in History. The repeating one stays moved on: its Done is still there, and a
        // Done beats a date that was set without knowing of it (2.7, rule 3).
        foreach (var database in new[] { Database, other.Database })
        {
            var open = database.GetOpenItems().OrderBy(item => item.Title).ToList();
            Assert.Equal(["Made up errand", "Water plants"], open.Select(item => item.Title));
            Assert.Equal(new DateOnly(2026, 12, 15), open[1].DueDate);
            Assert.Equal(2, database.GetHistory().Count(entry => entry.Action == HistoryAction.Done));
        }
    }

    [Fact]
    public void WhatWasDeletedHereBeforeARestoreGoesFromThePhoneAllTheSame()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        Add("Made up errand");
        var backup = Database.BackUpNow(Now);
        Add("Return library books");
        Add("Made up call");
        Sync(pc, phone);

        // Deleted here after the last sync, so the phone hasn't heard, and the backup knows nothing of it.
        Assert.NotNull(Database.DeleteItem(Database.GetOpenItems().Single(open => open.Title == "Return library books"), Now.AddMinutes(1)));

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);
        Sync(pc, phone);

        // The delete still reaches the phone. What was only missing from the backup stays there, and comes back here.
        Assert.Equal(["Made up call", "Made up errand"], Titles(other.Database));
        Assert.Equal(["Made up call", "Made up errand"], Titles(Database));
    }

    [Fact]
    public void ADeleteNewerThanTheOneTheBackupKnowsStaysADelete()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        Add("Made up errand");
        var uid = Add("Return library books")!;
        Sync(pc, phone);
        var deleted = Database.DeleteItem(Database.GetOpenItems().Single(open => open.Title == "Return library books"), Now.AddMinutes(1))!;
        Sync(pc, phone);

        // The copy holds it as deleted. Then Undo brought it back everywhere, and it was deleted again with no sync since.
        var backup = Database.BackUpNow(Now.AddMinutes(2));
        Database.UndoDelete(deleted, Now.AddMinutes(3));
        Sync(pc, phone);
        Assert.Contains("Return library books", Titles(other.Database));
        Assert.NotNull(Database.DeleteItem(Database.GetOpenItems().Single(open => open.Title == "Return library books"), Now.AddMinutes(4)));
        var gone = Database.ReadSyncRecord("items", uid)!.Gone;

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        Assert.Equal(gone, Database.ReadSyncRecord("items", uid)!.Gone);
        Sync(pc, phone);
        Assert.Equal(["Made up errand"], Titles(other.Database));
        Assert.Equal(["Made up errand"], Titles(Database));
    }

    [Fact]
    public void WhatTheBackupHoldsAsDeletedAndCameBackSinceIsNotDeletedAgain()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        Add("Made up errand");
        Add("Return library books");
        Sync(pc, phone);
        var deleted = Database.DeleteItem(Database.GetOpenItems().Single(open => open.Title == "Return library books"), Now.AddMinutes(1))!;
        Sync(pc, phone);
        var backup = Database.BackUpNow(Now.AddMinutes(2));
        Database.UndoDelete(deleted, Now.AddMinutes(3));
        Sync(pc, phone);

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        // The delete keeps the stamp it had in the copy, so the Undo made since is newer and wins.
        Assert.Equal(["Made up errand"], Titles(Database));
        Sync(pc, phone);
        Assert.Equal(["Made up errand", "Return library books"], Titles(other.Database));
        Assert.Equal(["Made up errand", "Return library books"], Titles(Database));
    }

    [Fact]
    public void WhatWasDeletedSinceTheBackupComesBackOnThePhoneToo()
    {
        using var other = new TempDatabase();
        var pc = PcStore();
        var phone = PhoneStore(other);
        Add("Made up errand");
        Add("Return library books");
        var backup = Database.BackUpNow(Now);
        Sync(pc, phone);
        Assert.NotNull(Database.DeleteItem(Database.GetOpenItems().Single(open => open.Title == "Return library books"), Now.AddMinutes(1)));
        Sync(pc, phone);
        Assert.Equal(["Made up errand"], Titles(other.Database));

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);
        Sync(pc, phone);

        // A restore to get something back gets it back everywhere.
        Assert.Equal(["Made up errand", "Return library books"], Titles(other.Database));
        Assert.Equal(["Made up errand", "Return library books"], Titles(Database));
    }

    [Fact]
    public void ABackupFromBeforeSyncTakesNothingOffThePhoneAndDoublesNothing()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            // With sync on at every open there's no backup from before sync to restore.
            return;
        }

        using var other = new TempDatabase();
        Add("Made up errand");
        var backup = Database.BackUpNow(Now);
        var pc = PcStore();
        var phone = PhoneStore(other);
        AddTo(other.Database, "Made up phone errand");
        Sync(pc, phone);
        Add("Made up call");
        Sync(pc, phone);
        string[] all = ["Made up call", "Made up errand", "Made up phone errand"];

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);
        Assert.False(AnyGone(pc, Phone));
        Sync(pc, phone);

        Assert.Equal(all, Titles(other.Database));
        Assert.Equal(all, Titles(Database));
    }

    [Fact]
    public void WhatWasDeletedBeforeTheRestoreStaysDeleted()
    {
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        Add("Made up errand");
        var backup = Database.BackUpNow(Now);

        // Made after the backup and synced to a phone, then deleted here while that phone was away.
        var deleted = Add("Return library books")!;
        var live = Database.ReadSyncRecord("items", deleted)!.ToRecord();
        Database.DeleteItem(Database.GetOpenItems().Single(open => open.Title == "Return library books"), Now.AddMinutes(1));
        var folder = Database.CreateNoteFolder("Made up class", null, Now).Id;
        var folderUid = Uid("note_folders", folder);
        Database.DeleteNoteFolder(folder, NotesInFolder.MoveToUnfiled);
        var before = Database.ReadSyncRecord("items", deleted)!;
        Assert.False(before.Live);

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        // The backup knows nothing of either, and the phone still has the item: its delete is still on its way.
        var after = Database.ReadSyncRecord("items", deleted);
        Assert.NotNull(after);
        Assert.False(after.Live);
        Assert.Equal(before.Gone, after.Gone);
        Assert.False(Database.ReadSyncRecord("note_folders", folderUid)!.Live);
        var feed = Database.ReadSyncFeed(Phone, new SyncCursor("old", 0), 1000, 1 << 20);
        Assert.Contains(feed.Records, record => record.Uid == deleted && record.IsGone);
        Assert.Contains(feed.Records, record => record.Uid == folderUid && record.IsGone);

        // The phone offers its copy again, as it does after a new epoch, and the item doesn't come back.
        var store = new PcSyncStore(Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"));
        store.Stage(Phone, [live]);
        store.MergeStaged(Phone, new SyncCursor("phone-epoch", 1), DateTimeOffset.UtcNow);
        Assert.False(Database.ReadSyncRecord("items", deleted)!.Live);
        Assert.DoesNotContain(Database.GetOpenItems(), open => open.Title == "Return library books");
    }

    private string Uid(string table, long id)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT uid FROM {table} WHERE id = $id";
        command.Parameters.AddWithValue("$id", id);
        return (string)command.ExecuteScalar()!;
    }

    [Fact]
    public void ARestoreSendsEveryCursorBackToTheStart()
    {
        var store = new PcSyncStore(Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"));
        Add("Made up errand");
        var backup = Database.BackUpNow(Now);
        var epoch = store.Epoch;
        store.MergeStaged(Phone, new SyncCursor("phone-epoch", 42), DateTimeOffset.UtcNow);
        Assert.Equal(new SyncCursor("phone-epoch", 42), store.CursorFor(Phone));

        Database.RestoreBackup(backup, Now.AddMinutes(5));

        Assert.NotEqual(epoch, store.Epoch);
        Assert.Null(store.CursorFor(Phone));
        Assert.True(store.ReadFeed(Phone, new SyncCursor(epoch, 1_000_000), 10, 1 << 20).Reset);
    }

    [Fact]
    public void APhonesFeedIsReadAgainOnceAfterAnUpdateThatSyncsMoreSettings()
    {
        // As a version before the newest synced settings left it: it refused those rows, and its cursor moved past them.
        var file = Path.Combine(_place.Folder, "sync-cursors.json");
        var store = new PcSyncStore(Database, Device, file);
        File.WriteAllText(file, new System.Text.Json.Nodes.JsonObject
        {
            ["epoch"] = store.Epoch,
            ["cursors"] = new System.Text.Json.Nodes.JsonObject { [Phone] = new System.Text.Json.Nodes.JsonObject { ["epoch"] = "phone-epoch", ["seq"] = 42 } },
        }.ToJsonString());

        Assert.Equal(new SyncCursor("phone-epoch", 0), store.CursorFor(Phone));

        store.MergeStaged(Phone, new SyncCursor("phone-epoch", 43), DateTimeOffset.UtcNow);
        Assert.Equal(new SyncCursor("phone-epoch", 43), store.CursorFor(Phone));
        Assert.Equal(new SyncCursor("phone-epoch", 43), new PcSyncStore(Database, Device, file).CursorFor(Phone));
    }

    [Fact]
    public void ABackupFromBeforeSyncDoesNotDouble()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            // With sync on at every open there's no backup from before sync to restore.
            return;
        }

        Add("Made up errand");
        Add("Made up call");
        var backup = Database.BackUpNow(Now);
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var before = new[] { ItemUid("Made up errand")!, ItemUid("Made up call")! };

        Database.RestoreBackup(backup, Now.AddMinutes(5));

        // Each row keeps the uid the phones know it by, so there is one record of it everywhere, stamped by the restore.
        var after = new[] { ItemUid("Made up errand")!, ItemUid("Made up call")! };
        Assert.Equal(before, after);
        var live = Database.ReadAllSyncRecords().Where(record => record.Table == "items" && record.Live).Select(record => record.Uid).Order();
        Assert.Equal(after.Order(), live);
        Assert.Equal(2, CountItems("title LIKE 'Made up%'"));
    }

    private long CountItems(string where)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT COUNT(*) FROM items WHERE {where}";
        return (long)command.ExecuteScalar()!;
    }

    /// <summary>The record as a phone holds it after renaming it at <paramref name="at"/>, having last seen this PC's copy.</summary>
    private static SyncRecord RenamedOnAPhone(MergeRecord seen, string title, DateTimeOffset at)
    {
        var stamp = new HlcStamp(at.ToUnixTimeMilliseconds(), 0, Phone[..8]).ToString();
        var groups = seen.ToRecord().Groups.ToDictionary(pair => pair.Key, pair => pair.Value);
        var text = (System.Text.Json.Nodes.JsonObject)groups["text"].Value.DeepClone();
        text["title"] = title;
        groups["text"] = new SyncGroup(stamp, groups["text"].Stamp, text);
        return new SyncRecord(seen.Table, seen.Uid, seen.Born, null, groups);
    }

    [Fact]
    public void APhoneChangeAfterARestoreFromBeforeSyncDoesNotDouble()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            // With sync on at every open there's no backup from before sync to restore.
            return;
        }

        Add("Made up errand");
        Add("Made up call");
        var backup = Database.BackUpNow(Now);
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var seen = Database.ReadSyncRecord("items", ItemUid("Made up errand")!)!;

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        // The phone hasn't heard of the restore yet, and renames the errand it has had since the first sync.
        var renamed = RenamedOnAPhone(seen, "Made up errand, renamed on the phone", DateTimeOffset.UtcNow.AddMinutes(1));
        var outcome = Database.MergeSync(Phone, [renamed], DateTimeOffset.UtcNow.AddMinutes(2).ToUnixTimeMilliseconds(), _ => "phone", TimeZoneInfo.Utc);

        Assert.Null(outcome.Refused);
        Assert.Equal(1, CountItems("title LIKE 'Made up errand%' AND canceled = 0"));
        Assert.Equal(1, CountItems("title = 'Made up errand, renamed on the phone'"));
        Assert.Equal(2, Database.ReadAllSyncRecords().Count(record => record.Table == "items" && record.Live));
    }

    [Fact]
    public void ARowDeletedSinceABackupFromBeforeSyncComesBackUnderItsOwnUid()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            return;
        }

        Add("Made up errand");
        var backup = Database.BackUpNow(Now);
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var uid = ItemUid("Made up errand")!;
        var item = Database.GetOpenItems().Single();
        Assert.NotNull(Database.DeleteItem(item, Now.AddMinutes(1)));
        var gone = Database.ReadSyncRecord("items", uid)!;
        Assert.False(gone.Live);

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        Assert.Equal(uid, ItemUid("Made up errand"));
        var back = Database.ReadSyncRecord("items", uid)!;
        Assert.True(back.Live);
        Assert.True(HlcStamp.Compare(back.Born, gone.Gone!) > 0, "The restore is newer than the delete, so the row comes back on the phones too");
    }

    [Fact]
    public void ARowIdGivenOutAgainSinceTheBackupDoesNotTakeAnotherRowsUid()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            return;
        }

        Add("Made up errand");
        var backup = Database.BackUpNow(Now);

        // Since the backup the errand's row went, and its row id was given to something else.
        using (var connection = new SqliteConnection($"Data Source={_place.Path_}"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "DELETE FROM reminders; DELETE FROM items;";
            command.ExecuteNonQuery();
        }

        Add("Made up other thing");
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var other = ItemUid("Made up other thing")!;

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        // The other thing isn't in the backup. It's forgotten here, not sent as deleted, so it comes back from a phone that has it.
        Assert.NotEqual(other, ItemUid("Made up errand"));
        Assert.Null(Database.ReadSyncRecord("items", other));
        Assert.True(Database.ReadSyncRecord("items", ItemUid("Made up errand")!)!.Live);
    }

    [Fact]
    public void ASyncedBackupRestoredWhereSyncIsOffTakesANewDeviceAndWins()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            // With sync on at every open there's no copy with sync off to restore into.
            return;
        }

        using var other = new TempDatabase();
        other.Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        other.Database.CompleteCapture(other.Database.AddCapture("Made up errand"), [new SortedItem(ItemKind.Task, "Made up errand", new DateOnly(2026, 12, 10), null)]);
        var backup = other.Database.BackUpNow(Now);
        var old = other.Database.SyncClock;

        Assert.False(Database.SyncIsOn);
        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);

        var uid = ItemUid("Made up errand")!;
        var clock = Database.SyncClock;
        Assert.NotEqual(Device[..8], clock.Device);
        Assert.NotEqual(old.Epoch, clock.Epoch);
        var record = Database.ReadSyncRecord("items", uid)!;
        Assert.Equal(clock.Device, HlcStamp.DeviceOf(record.Born));
        Assert.All(record.Groups.Values, group => Assert.Equal(record.Born, group.Stamp));
    }

    private static void DropStampTriggers(string file)
    {
        var names = new List<string>();
        using (var connection = new SqliteConnection($"Data Source={file};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'stamp@_%' ESCAPE '@'";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                names.Add(reader.GetString(0));
            }
        }

        Assert.NotEmpty(names);
        Change(file, string.Concat(names.Select(name => $"DROP TRIGGER \"{name}\";")));
    }

    /// <summary>Runs SQL straight on a backup file, to give it the shape an older version left it in.</summary>
    private static void Change(string file, string sql)
    {
        using var connection = new SqliteConnection($"Data Source={file};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    [Fact]
    public void ABackupFromBeforeASyncedTableAndBeforeSyncDoesNotDouble()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            // With sync on at every open there's no backup from before sync to restore.
            return;
        }

        Add("Made up errand");
        var backup = Database.BackUpNow(Now);
        Change(backup, "DROP TABLE regular_schedule; DROP TABLE repayment_shares;");
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var before = ItemUid("Made up errand")!;

        var result = Database.RestoreBackup(backup, Now.AddMinutes(5));

        Assert.True(result.Restored);
        Assert.Null(result.Warning);
        Assert.True(Database.SyncIsOn);

        // The row keeps its uid, and the next start finds sync on already, so nothing gets a second one.
        var after = ItemUid("Made up errand")!;
        Assert.Equal(before, after);
        Assert.True(Database.ReadSyncRecord("items", before)!.Live);
        var next = new WaypointDatabase(_place.Path_);
        _ = new PcSyncStore(next, Device, Path.Combine(_place.Folder, "sync-cursors.json"));
        Assert.Equal(after, ItemUid("Made up errand"));
        Assert.Equal([after], next.ReadAllSyncRecords().Where(record => record.Table == "items" && record.Live).Select(record => record.Uid));
    }

    [Fact]
    public void ASyncedBackupFromBeforeASyncedTableStillWinsEverywhere()
    {
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var kept = Add("Made up errand")!;
        var backup = Database.BackUpNow(Now);
        Change(backup, "DROP TABLE regular_schedule; DROP TABLE repayment_shares;");
        var added = Add("Made up call")!;
        var before = Database.SyncClock;

        var result = Database.RestoreBackup(backup, Now.AddMinutes(5));

        Assert.True(result.Restored);
        Assert.Null(result.Warning);
        var after = Database.SyncClock;
        Assert.NotEqual(before.Epoch, after.Epoch);
        Assert.True(after.Seq > before.Seq);
        Assert.True(Database.ReadSyncRecord("items", kept)!.Live);
        Assert.Null(Database.ReadSyncRecord("items", added));
    }

    [Fact]
    public void ABackupFromBeforeCalendarsIsMovedToThemBeforeSyncComesOn()
    {
        if (Environment.GetEnvironmentVariable(WaypointDatabase.SyncAlwaysOnSwitch) == "1")
        {
            return;
        }

        Add("Made up errand");
        var backup = Database.BackUpNow(Now);
        // One from back then has none of the triggers made since, which name tables and columns it doesn't have yet.
        DropStampTriggers(backup);
        Change(backup, """
            PRAGMA foreign_keys = OFF;
            DROP TABLE regular_schedule; DROP TABLE repayment_shares; DROP TABLE calendars; DROP TABLE calendar_type_rules; DROP TABLE calendar_events;
            CREATE TABLE calendar_events (id INTEGER PRIMARY KEY, uid TEXT NOT NULL UNIQUE, title TEXT NOT NULL, course TEXT, due_date TEXT NOT NULL,
                due_at TEXT, done INTEGER NOT NULL DEFAULT 0, done_at TEXT, nudges TEXT, canceled INTEGER NOT NULL DEFAULT 0, due_override TEXT,
                due_override_at TEXT, reopened INTEGER NOT NULL DEFAULT 0);
            INSERT INTO calendar_events (id, uid, title, course, due_date) VALUES (14, 'made-up-4', 'Made up project', 'MADE 102', '2030-03-08');
            DELETE FROM preferences WHERE key = 'calendars_migration';
            """);
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);

        var result = Database.RestoreBackup(backup, Now.AddMinutes(5));

        Assert.True(result.Restored, result.Problem);
        Assert.Null(result.Warning);
        Assert.True(Database.SyncIsOn);
        var restored = new WaypointDatabase(_place.Path_);
        Assert.Single(restored.GetCalendars());
        Assert.True(restored.ReadSyncRecord("calendar_events", "made-up-4")!.Live);
    }

    [Fact]
    public void ABackupThatCannotBeBroughtUpToDateChangesNothing()
    {
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        Add("Made up errand");
        var backup = Database.BackUpNow(Now);

        // Stands where a table has to go, so the steps that bring the copy up to date fail.
        Change(backup, "DROP TABLE regular_schedule; CREATE VIEW regular_schedule AS SELECT 1 AS id;");
        Add("Made up call");
        var before = Database.SyncClock;

        var result = Database.RestoreBackup(backup, Now.AddMinutes(5));

        Assert.False(result.Restored);
        Assert.NotNull(result.Problem);
        Assert.NotNull(ItemUid("Made up call"));
        Assert.Equal(before, Database.SyncClock);
        Assert.DoesNotContain(Database.GetBackups(), copy => copy.BeforeRestore);
        Assert.Equal(["waypoint.db"], Directory.GetFiles(_place.Folder).Select(Path.GetFileName).Where(name => !name!.EndsWith("-wal", StringComparison.Ordinal) && !name.EndsWith("-shm", StringComparison.Ordinal)));
    }

    [Fact]
    public void ARestoreLeavesNoWorkingCopyBehind()
    {
        Add("Made up errand");
        var backup = Database.BackUpNow(Now);

        // One left by a restore that was cut off. The next restore starts over from the backup.
        File.WriteAllText(_place.Path_ + ".restoring", "half a copy");

        Assert.True(Database.RestoreBackup(backup, Now.AddMinutes(5)).Restored);
        Assert.Empty(Directory.GetFiles(_place.Folder, "*.restoring*"));
    }

    /// <summary>Spoils the first page of a table in the live file, so reading that table says the file is damaged.</summary>
    private void Damage(string table)
    {
        long page, size;
        SqliteConnection.ClearAllPools();
        using (var connection = new SqliteConnection($"Data Source={_place.Path_};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "PRAGMA wal_checkpoint(TRUNCATE)";
            command.ExecuteNonQuery();
            command.CommandText = $"SELECT rootpage FROM sqlite_master WHERE type = 'table' AND name = '{table}'";
            page = (long)command.ExecuteScalar()!;
            command.CommandText = "PRAGMA page_size";
            size = (long)command.ExecuteScalar()!;
        }

        using var file = new FileStream(_place.Path_, FileMode.Open, FileAccess.Write, FileShare.ReadWrite);
        file.Position = (page - 1) * size;
        file.Write(new byte[] { 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF });
    }

    [Theory]
    [InlineData("items")]
    [InlineData("sync_rows")]
    [InlineData("sync_clock")]
    [InlineData("preferences")]
    public void ARestoreOverDamagedDataStillGoesInWithSyncOn(string damaged)
    {
        Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        Waypoint.Core.Sync.Net.SyncIdentity.NewGroup(Device, "Made up PC", [1, 2, 3]).Save(Path.Combine(_place.Folder, Waypoint.Core.Sync.Net.SyncIdentity.FileName));
        var device = Database.SyncClock.Device;
        var kept = Add("Made up errand")!;

        // What a restore reads from the data it replaces: whether the notes' typed marks were repaired here.
        Database.SetPreference(WaypointDatabase.TypedMarksRepairedKey, "made up");
        var backup = Database.BackUpNow(Now);
        Add("Made up call");
        Damage(damaged);

        var result = Database.RestoreBackup(backup, Now.AddMinutes(5));

        Assert.True(result.Restored, result.Problem);
        Assert.NotNull(result.SafetyCopy);
        Assert.Equal(kept, ItemUid("Made up errand"));
        Assert.Null(ItemUid("Made up call"));
        Assert.True(Database.ReadSyncRecord("items", kept)!.Live);
        Assert.Equal(device, Database.SyncClock.Device);
        Assert.NotNull(Database.BackUpNow(Now.AddMinutes(10)));
    }

    /// <summary>The CPU time the calling thread has used, or null where this can't be read, so the caller falls back to the wall clock.</summary>
    internal static TimeSpan? ThreadCpuTime()
    {
        if (!OperatingSystem.IsWindows()
            || !GetThreadTimes(GetCurrentThread(), out _, out _, out var kernel, out var user))
        {
            return null;
        }

        return TimeSpan.FromTicks(kernel + user);
    }

    [DllImport("kernel32.dll")]
    private static extern nint GetCurrentThread();

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetThreadTimes(nint thread, out long creation, out long exit, out long kernel, out long user);
}

/// <summary>Tests that time their work, run by themselves once the rest are done, so the others can't slow them.</summary>
[CollectionDefinition(Name, DisableParallelization = true)]
public sealed class TimedTests
{
    public const string Name = "Timed";
}

[Collection(TimedTests.Name)]
public sealed class SyncOnSpeedTests
{
    private const string Device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";
    private static readonly TimeSpan Limit = TimeSpan.FromSeconds(3);

    /// <summary>
    /// The best of three, each on a database of its own. Turning sync on runs on this thread, so what counts is the
    /// CPU time this thread spends on it. Even that stretches up to threefold while other programs keep the machine
    /// full, which says nothing about whether the work is quick enough.
    /// </summary>
    [Fact]
    public void TurningSyncOnForTenThousandItemsAndTwentyThousandHistoryRowsTakesUnderThreeSeconds()
    {
        var fastest = TimeSpan.MaxValue;
        for (var run = 0; run < 3 && fastest >= Limit; run++)
        {
            var took = TurnOnTime();
            fastest = took < fastest ? took : fastest;
        }

        Assert.True(fastest < Limit, $"Turning sync on took {fastest.TotalSeconds:0.00} s of CPU at best.");
        Console.WriteLine($"Turning sync on for 10,000 items and 20,000 History rows took {fastest.TotalMilliseconds:0} ms.");
    }

    private static TimeSpan TurnOnTime()
    {
        using var place = new TempDatabase();
        var database = place.Database;
        Fill(place);

        var wall = Stopwatch.StartNew();
        var before = SyncRestoreTests.ThreadCpuTime();
        database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var took = SyncRestoreTests.ThreadCpuTime() - before ?? wall.Elapsed;
        var records = database.SyncClock.Seq;
        Assert.True(records >= 30_000, $"Only {records} births were logged.");
        return took;
    }

    /// <summary>Restoring while sync is on numbers every row again. It has taken over 40 seconds here, comparing each row with every other.</summary>
    [Fact]
    public void ARestoreWithThirtyThousandSyncedRowsNumbersThemInOnePass()
    {
        var limit = TimeSpan.FromSeconds(6);
        var fastest = TimeSpan.MaxValue;
        for (var run = 0; run < 2 && fastest >= limit; run++)
        {
            var took = RestoreTime();
            fastest = took < fastest ? took : fastest;
        }

        Assert.True(fastest < limit, $"The restore took {fastest.TotalSeconds:0.00} s of CPU at best.");
        Console.WriteLine($"Restoring 30,000 synced rows took {fastest.TotalMilliseconds:0} ms.");
    }

    private static TimeSpan RestoreTime()
    {
        var now = new DateTime(2026, 12, 8, 9, 0, 0);
        using var place = new TempDatabase();
        Fill(place);
        place.Database.TurnSyncOn(Device, DateTimeOffset.UtcNow);
        var backup = place.Database.BackUpNow(now);

        var wall = Stopwatch.StartNew();
        var before = SyncRestoreTests.ThreadCpuTime();
        Assert.True(place.Database.RestoreBackup(backup, now.AddMinutes(5)).Restored);
        var took = SyncRestoreTests.ThreadCpuTime() - before ?? wall.Elapsed;

        // Each row has its own number, with none skipped, and the last one is where the clock stands.
        using var connection = new SqliteConnection($"Data Source={place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT COUNT(*) || ' ' || COUNT(DISTINCT seq) || ' ' || (MAX(seq) - MIN(seq) + 1) || ' ' || (MAX(seq) = (SELECT seq FROM sync_clock)) FROM sync_rows WHERE gone IS NULL";
        var numbered = ((string)command.ExecuteScalar()!).Split(' ');
        Assert.True(long.Parse(numbered[0]) >= 30_000);
        Assert.Equal([numbered[0], numbered[0], "1"], numbered[1..]);
        return took;
    }

    private static void Fill(TempDatabase place)
    {
        using (var connection = new SqliteConnection($"Data Source={place.Path_}"))
        {
            connection.Open();
            using var transaction = connection.BeginTransaction();
            using var command = connection.CreateCommand();
            command.CommandText = """
                WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 10000)
                INSERT INTO captures (id, text, created_at) SELECT i, 'Made up task ' || i, '2026-12-08T09:00:00.0000000-06:00' FROM n;
                WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 10000)
                INSERT INTO items (id, capture_id, kind, title, due_date) SELECT i, i, 'Task', 'Made up task ' || i, '2026-12-10' FROM n;
                WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 20000)
                INSERT INTO item_history (happened_at, action, source, item_id, kind, title, due_date)
                  SELECT '2026-12-08T10:00:00', 'Done', 'Capture', 1 + (i % 10000), 'Task', 'Made up task', '2026-12-08' FROM n;
                """;
            command.ExecuteNonQuery();
            transaction.Commit();
        }
    }
}
