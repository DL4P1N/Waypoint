using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// How long deleted records stay in the change log (docs/design/sync-design.md 2.6): 400 days, and until every paired
/// device has merged the delete, so a phone away longer can't bring a deleted thing back. Every value is made up.
/// </summary>
public sealed class SyncRetentionTests : IDisposable
{
    private const string Device = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";
    private const string Phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6";
    private const string Tablet = "9a8b7c6d5e4f40312a1b0c9d8e7f6a5b";
    private static readonly byte[] PhoneKey = Enumerable.Range(0, 32).Select(i => (byte)i).ToArray();

    private readonly TempDatabase _place = new();
    private readonly PcSyncStore _store;

    public SyncRetentionTests() => _store = new PcSyncStore(_place.Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"), TimeZoneInfo.Utc);

    private WaypointDatabase Database => _place.Database;

    public void Dispose() => _place.Dispose();

    private string Add(string title)
    {
        Database.CompleteCapture(Database.AddCapture(title), [new SortedItem(ItemKind.Task, title, new DateOnly(2026, 12, 10), null)]);
        return (string)Scalar("SELECT uid FROM items WHERE title = $text", title)!;
    }

    private object? Scalar(string sql, string? text = null)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.Parameters.AddWithValue("$text", (object?)text ?? DBNull.Value);
        return command.ExecuteScalar();
    }

    /// <summary>The row itself goes, as it does when a merge takes a phone's delete: only the change log remembers it.</summary>
    private void Erase(string uid) => Scalar("DELETE FROM reminders WHERE item_id IN (SELECT id FROM items WHERE uid = $text); DELETE FROM items WHERE uid = $text", uid);

    private SyncCursor Here() => new(_store.Epoch, Database.SyncClock.Seq);

    private static DateTimeOffset After(int days) => DateTimeOffset.UtcNow.AddDays(days);

    [Fact]
    public void APhoneAwayLongerThanDeletesAreKeptCantBringADeletedThingBack()
    {
        var uid = Add("Made up errand");
        var asThePhoneHasIt = Database.ReadSyncRecord("items", uid)!.ToRecord();
        _store.NoteMerged(Phone, Here());
        Erase(uid);

        // 500 days on, the phone still hasn't synced. The delete is past its 400 days, but the phone doesn't have it yet.
        Assert.Equal(0, _store.DropOldDeletes(After(500), [Phone]));
        Assert.False(Database.ReadSyncRecord("items", uid)!.Live);

        // It comes back with the errand as it was, and the delete still wins and goes to it.
        _store.Stage(Phone, [asThePhoneHasIt]);
        Assert.Null(_store.MergeStaged(Phone, new SyncCursor("phone-epoch", 9), After(500)).Refused);
        Assert.False(Database.ReadSyncRecord("items", uid)!.Live);
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM items WHERE title = $text", "Made up errand"));
        var feed = _store.ReadFeed(Phone, new SyncCursor(_store.Epoch, _store.MergedBy(Phone)), 1000, 1 << 20);
        Assert.Contains(feed.Records, record => record.Uid == uid && record.IsGone);

        // Once the phone has merged it, it goes from the change log.
        _store.NoteMerged(Phone, new SyncCursor(_store.Epoch, feed.Through));
        Assert.Equal(1, _store.DropOldDeletes(After(502), [Phone]));
        Assert.Null(Database.ReadSyncRecord("items", uid));
        Assert.Equal(0L, Scalar("SELECT COUNT(*) FROM sync_fields WHERE uid = $text", uid));
    }

    [Fact]
    public void ADeleteYoungerThan400DaysStaysEvenWhenEveryPhoneHasIt()
    {
        var uid = Add("Made up errand");
        Erase(uid);
        _store.NoteMerged(Phone, Here());

        Assert.Equal(0, _store.DropOldDeletes(After(399), [Phone]));
        Assert.False(Database.ReadSyncRecord("items", uid)!.Live);
        Assert.Equal(1, _store.DropOldDeletes(After(402), [Phone]));
    }

    [Fact]
    public void APhonePutBackFromAnOlderBackupKeepsTheDeletesItLost()
    {
        var before = Here();
        var uid = Add("Made up errand");
        Erase(uid);
        _store.NoteMerged(Phone, Here());

        _store.NoteMerged(Phone, before);
        Assert.Equal(0, _store.DropOldDeletes(After(500), [Phone]));

        // One that names another epoch has merged nothing of this feed.
        _store.NoteMerged(Phone, Here());
        _store.NoteMerged(Phone, new SyncCursor("another-epoch", 1_000_000));
        Assert.Equal(0, _store.DropOldDeletes(After(502), [Phone]));
        Assert.False(Database.ReadSyncRecord("items", uid)!.Live);
    }

    [Fact]
    public void EveryPairedDeviceMustHaveItAndOneThatNeverSaidCountsAsNot()
    {
        var uid = Add("Made up errand");
        Erase(uid);
        _store.NoteMerged(Phone, Here());

        Assert.Equal(0, _store.DropOldDeletes(After(500), [Phone, Tablet]));
        Assert.False(Database.ReadSyncRecord("items", uid)!.Live);

        // What a phone said about another feed (before a restore here) doesn't count.
        _store.NoteMerged(Tablet, new SyncCursor("another-epoch", 1_000_000));
        Assert.Equal(0, _store.DropOldDeletes(After(502), [Phone, Tablet]));

        // With nothing paired there's nobody left to hear of it.
        Assert.Equal(1, _store.DropOldDeletes(After(504), []));
    }

    [Fact]
    public void ADeletedItemKeptHereForUndoKeepsItsRecord()
    {
        var uid = Add("Made up errand");
        Assert.NotNull(Database.DeleteItem(Database.GetOpenItems().Single(), DateTime.Now));
        _store.NoteMerged(Phone, Here());

        Assert.Equal(0, _store.DropOldDeletes(After(500), [Phone]));
        Assert.False(Database.ReadSyncRecord("items", uid)!.Live);
    }

    [Fact]
    public void ItsLookedAtOnceADay()
    {
        var uid = Add("Made up errand");
        Erase(uid);
        Assert.Equal(0, _store.DropOldDeletes(After(500), [Phone]));
        _store.NoteMerged(Phone, Here());
        Assert.Equal(0, _store.DropOldDeletes(After(500).AddHours(3), [Phone]));
        Assert.Equal(1, _store.DropOldDeletes(After(501).AddHours(1), [Phone]));
    }

    [Fact]
    public void AHelloSaysHowFarThePhoneHasMergedAndOnlyPhonesThatLoggedInCount()
    {
        var uid = Add("Made up errand");
        Erase(uid);
        var time = new FixedTime(After(500));
        var identity = SyncIdentity.NewGroup(Device, "Desk PC", new byte[32]);
        identity = identity with { Members = identity.Members.With(new SyncMember(Phone, "Made up phone", "phone", Base64Url.Encode(SyncCrypto.Verifier(PhoneKey)), [], [], null, false)) };

        // A pairing that was cut off left this one: it never had anything, so nothing waits for it.
        identity = identity.WithUnconfirmed(new SyncMember(Tablet, "Made up tablet", "phone", Base64Url.Encode(SyncCrypto.Verifier(new byte[32])), [], [], null, false));
        var state = new SyncListenerState(identity, null, _store, new FakePresence(), new SyncPairing(), new byte[32], time);
        var seq = Database.SyncClock.Seq;

        var welcome = new SyncSession(state).Handle(TestPhone.Hello(Phone, PhoneKey, "phone-epoch", time.Now.ToUnixTimeMilliseconds(), _store.Epoch, seq, identity.Members.Version));

        Assert.Equal("welcome", welcome.Answer!["type"]!.GetValue<string>());
        Assert.Equal(seq, _store.MergedBy(Phone));
        Assert.Null(Database.ReadSyncRecord("items", uid));
    }

    /// <summary>
    /// Android deletes a damaged database and the app goes on with an empty one, still paired. Its feed starts over
    /// with nothing in it, so nothing is sent as deleted, and it has to get everything back: also what it sent here
    /// itself, which the feed otherwise never sends back to it (docs/design/sync-design.md 2.9).
    /// </summary>
    [Fact]
    public void APhoneThatBeganAgainEmptyGetsBackWhatItSentAndDeletesNothing()
    {
        const string fromThePhone = "1a000000-0000-4000-8000-0000000000d1";
        var madeHere = Add("Made up PC errand");
        var sent = SyncJson.ToJson(Database.ReadSyncRecord("items", madeHere)!.ToRecord());
        sent["u"] = fromThePhone;
        sent["g"]!["text"]!["v"]!["title"] = "Made up phone errand";
        _store.Stage(Phone, [SyncJson.FromJson(sent)]);
        Assert.Null(_store.MergeStaged(Phone, new SyncCursor("phone-epoch", 1), DateTimeOffset.UtcNow).Refused);

        var time = new FixedTime(DateTimeOffset.UtcNow);
        var identity = SyncIdentity.NewGroup(Device, "Desk PC", new byte[32]);
        identity = identity with { Members = identity.Members.With(new SyncMember(Phone, "Made up phone", "phone", Base64Url.Encode(SyncCrypto.Verifier(PhoneKey)), [], [], null, false)) };
        var state = new SyncListenerState(identity, null, _store, new FakePresence(), new SyncPairing(), new byte[32], time);
        IReadOnlyList<SyncRecord> Offered(string phoneEpoch, string yoursEpoch)
        {
            var welcome = new SyncSession(state).Handle(TestPhone.Hello(Phone, PhoneKey, phoneEpoch, time.Now.ToUnixTimeMilliseconds(), yoursEpoch, 0, identity.Members.Version));
            Assert.Equal("welcome", welcome.Answer!["type"]!.GetValue<string>());
            return _store.ReadFeed(Phone, new SyncCursor(yoursEpoch, 0), 1000, 1 << 20).Records;
        }

        // While its feed goes on, what the phone sent isn't sent back to it, even read from the start.
        var before = Offered("phone-epoch", _store.Epoch);
        Assert.Contains(before, record => record.Uid == madeHere);
        Assert.DoesNotContain(before, record => record.Uid == fromThePhone);

        // It began again: another feed, and nothing merged of this one.
        var after = Offered("the-phones-next-epoch", "");
        Assert.Contains(after, record => record.Uid == madeHere && !record.IsGone);
        Assert.Contains(after, record => record.Uid == fromThePhone && !record.IsGone);

        // Its feed has nothing in it. Taking that in deletes nothing here.
        _store.Stage(Phone, []);
        Assert.Null(_store.MergeStaged(Phone, new SyncCursor("the-phones-next-epoch", 0), DateTimeOffset.UtcNow).Refused);
        Assert.True(Database.ReadSyncRecord("items", madeHere)!.Live);
        Assert.True(Database.ReadSyncRecord("items", fromThePhone)!.Live);
        Assert.Equal(1L, Scalar("SELECT COUNT(*) FROM items WHERE title = $text", "Made up phone errand"));
    }

    /// <summary>
    /// Once a backup was put in place of this PC's data, nothing here says how far a phone's feed was merged, so this
    /// PC can't tell whether that feed has started over since. A phone that restored a backup meanwhile no longer has
    /// what it made after it, and gets that back all the same (docs/design/sync-design.md 2.9).
    /// </summary>
    [Fact]
    public void APhoneThisPcHasNoCursorForIsOfferedWhatItSentToo()
    {
        const string fromThePhone = "1a000000-0000-4000-8000-0000000000d2";
        var madeHere = Add("Made up PC errand");
        var sent = SyncJson.ToJson(Database.ReadSyncRecord("items", madeHere)!.ToRecord());
        sent["u"] = fromThePhone;
        sent["g"]!["text"]!["v"]!["title"] = "Made up phone errand";
        _store.Stage(Phone, [SyncJson.FromJson(sent)]);
        Assert.Null(_store.MergeStaged(Phone, new SyncCursor("phone-epoch", 1), DateTimeOffset.UtcNow).Refused);
        Assert.DoesNotContain(_store.ReadFeed(Phone, new SyncCursor("", 0), 1000, 1 << 20).Records, record => record.Uid == fromThePhone);

        // The cursors are gone, as they are for a feed with a new epoch.
        File.Delete(Path.Combine(_place.Folder, "sync-cursors.json"));
        Assert.Null(_store.CursorFor(Phone));

        var time = new FixedTime(DateTimeOffset.UtcNow);
        var identity = SyncIdentity.NewGroup(Device, "Desk PC", new byte[32]);
        identity = identity with { Members = identity.Members.With(new SyncMember(Phone, "Made up phone", "phone", Base64Url.Encode(SyncCrypto.Verifier(PhoneKey)), [], [], null, false)) };
        var state = new SyncListenerState(identity, null, _store, new FakePresence(), new SyncPairing(), new byte[32], time);
        var welcome = new SyncSession(state).Handle(TestPhone.Hello(Phone, PhoneKey, "phone-epoch", time.Now.ToUnixTimeMilliseconds(), "", 0, identity.Members.Version));

        Assert.Equal("welcome", welcome.Answer!["type"]!.GetValue<string>());
        Assert.Contains(_store.ReadFeed(Phone, new SyncCursor("", 0), 1000, 1 << 20).Records, record => record.Uid == fromThePhone && !record.IsGone);
    }
}
