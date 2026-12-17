using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// A PC whose clock was set 3 days ahead and then put right (docs/design/sync-design.md 2.8): the changes it made meanwhile
/// are stamped again to now, once, and then the phone takes them. The change log's triggers read SQLite's own clock, so
/// these run on the real time. Every value is made up.
/// </summary>
public sealed class SyncClockAheadTests : IDisposable
{
    private const string Pc = SyncListenerTests.Pc;
    private const string Phone = SyncListenerTests.Phone;
    private const string PhoneEpoch = "UFFSU1RVVldYWVpbXF1eXw";
    private const long Day = HlcClock.DayMs;
    private const string PhoneRow = "1a000000-0000-4000-8000-0000000000c1";

    private readonly TempDatabase _place = new();

    public void Dispose() => _place.Dispose();

    private PcSyncStore Store() => new(_place.Database, Pc, Path.Combine(_place.Folder, "sync-cursors.json"));

    private void Add(string title) =>
        _place.Database.CompleteCapture(_place.Database.AddCapture(title), [new SortedItem(ItemKind.Task, title, new DateOnly(2026, 12, 10), null)]);

    private void Run(string sql, params (string Name, object Value)[] values)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        foreach (var (name, value) in values)
        {
            command.Parameters.AddWithValue(name, value);
        }

        command.ExecuteNonQuery();
    }

    private string? One(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return command.ExecuteScalar()?.ToString();
    }

    private string ItemUid(string title) => One($"SELECT uid FROM items WHERE title = '{title}'")!;

    private static IEnumerable<string> Stamps(SyncRecord record) =>
        new[] { record.Born, record.Gone }.Concat(record.Groups.Values.SelectMany(group => new[] { group.Stamp, group.Base })).OfType<string>();

    private static string? Title(SyncRecord record) =>
        record.Groups.TryGetValue("text", out var text) ? text.Value["title"]?.GetValue<string>() : null;

    /// <summary>The phone's merge of the PC's whole feed, into a phone that has nothing yet.</summary>
    private static MergeOutcome PhoneTakes(IReadOnlyList<SyncRecord> records) =>
        new SyncMerger(MergeProfile.Android(SyncSchema.Shared), new MemoryMergeSource([], []), Pc)
            .Merge(records, new HlcClock(0, 0), DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());

    /// <summary>
    /// The PC's clock ran 3 days ahead: one row made before, then a new row and an edit to the old one while it was
    /// ahead, and a row from the phone kept as the phone stamped it.
    /// </summary>
    private (PcSyncStore Store, string BornBefore, long SentFrom) ClockRanAhead()
    {
        var store = Store();
        Add("Made up before");
        var bornBefore = One($"SELECT born FROM sync_rows WHERE uid = '{ItemUid("Made up before")}'")!;
        Run("INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ('items', $uid, '1700000000000-0000-77d0e1aa', '1700000060000-0000-77d0e1aa', NULL, 1, $via)",
            ("$uid", PhoneRow), ("$via", Phone));

        Run("UPDATE sync_clock SET wall = $wall, counter = 0", ("$wall", DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 3 * Day));
        Add("Made up while ahead");
        Run("UPDATE items SET title = 'Made up before, changed' WHERE title = 'Made up before'");
        var sentFrom = long.Parse(One("SELECT max(seq) FROM sync_rows")!);
        return (store, bornBefore, sentFrom);
    }

    [Fact]
    public void AClockPutRightStampsTheChangesMadeMeanwhileAgainOnceAndThePhoneTakesThem()
    {
        var (store, bornBefore, sentFrom) = ClockRanAhead();
        var ahead = store.ReadFeed(Phone, new SyncCursor(store.Epoch, 0), 500, 1_000_000).Records;
        Assert.Contains(ahead.SelectMany(Stamps), stamp => HlcClock.TooFarAhead(stamp, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()));
        Assert.Equal("clocks", PhoneTakes(ahead).Refused);

        // The clock is right again: the next sync puts the clock row back and stamps them again.
        var now = DateTimeOffset.UtcNow;
        Assert.True(store.FixClockAhead(now));
        Assert.True(_place.Database.SyncClock.Clock.Wall - now.ToUnixTimeMilliseconds() < 60_000, "The clock row is back to now");
        var records = store.ReadFeed(Phone, new SyncCursor(store.Epoch, 0), 500, 1_000_000).Records;
        Assert.Equal(["Made up before, changed", "Made up while ahead"], records.Select(Title).OfType<string>().Order(StringComparer.Ordinal));
        Assert.DoesNotContain(records.SelectMany(Stamps), stamp => HlcStamp.WallOf(stamp) > now.ToUnixTimeMilliseconds() + 60_000);
        var changed = records.Single(record => Title(record) == "Made up before, changed");
        Assert.Equal(bornBefore, changed.Born);
        Assert.True(HlcStamp.Compare(changed.Groups["text"].Stamp, bornBefore) > 0, "The change still stamps after its birth");
        Assert.Equal("1700000060000-0000-77d0e1aa", One($"SELECT hlc FROM sync_rows WHERE uid = '{PhoneRow}'"));
        Assert.True(long.Parse(One($"SELECT min(seq) FROM sync_rows WHERE via IS NULL AND uid IN ('{ItemUid("Made up before, changed")}', '{ItemUid("Made up while ahead")}')")!) > sentFrom,
            "They're sent again, with new change numbers");

        // The phone takes them now.
        var taken = PhoneTakes(records);
        Assert.Null(taken.Refused);
        Assert.Contains(taken.After.Values, record => record?.Uid == ItemUid("Made up while ahead"));

        // Once: the clock isn't ahead now, and a change made after stamps past the ones made again.
        Assert.False(store.FixClockAhead(DateTimeOffset.UtcNow));
        Run("UPDATE items SET title = 'Made up while ahead, changed' WHERE title = 'Made up while ahead'");
        var newest = One($"SELECT hlc FROM sync_rows WHERE uid = '{ItemUid("Made up while ahead, changed")}'")!;
        Assert.All(records.SelectMany(Stamps), stamp => Assert.True(HlcStamp.Compare(stamp, newest) < 0));
    }

    [Fact]
    public void APhoneLoggingInPutsThePcClockRightOnceAndIsToldSo()
    {
        ClockRanAhead();
        var store = Store();
        var identity = SyncIdentity.NewGroup(Pc, "Desk PC", new byte[32]);
        identity = identity with
        {
            Members = identity.Members.With(new SyncMember(Phone, "Test phone", "phone", Base64Url.Encode(SyncCrypto.Verifier(SyncListenerTests.PhoneKey)), [], [], null, false)),
        };
        var state = new SyncListenerState(identity, null, store, new FakePresence(), new SyncPairing(), new byte[32]);
        var reports = new List<SyncSessionReport>();
        state.SessionEnded += (_, report) => reports.Add(report);

        string pcEpoch;
        {
            var session = new SyncSession(state);
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            var welcome = session.Handle(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, now, "", 0, state.Identity.Members.Version)).Answer!;
            Assert.Equal("welcome", welcome["type"]!.GetValue<string>());
            pcEpoch = welcome["epoch"]!.GetValue<string>();
            var changes = session.Handle(TestPhone.Pull(pcEpoch, 0, 500)).Answer!;
            var records = changes["records"]!.AsArray().Select(record => SyncJson.FromJson(record!.AsObject())).ToList();
            Assert.Contains(records, record => Title(record) == "Made up while ahead");
            Assert.Null(PhoneTakes(records).Refused);
            session.End();
        }

        Assert.True(Assert.Single(reports).ClockFixed);

        // The next session has nothing to say about the clock.
        var next = new SyncSession(state);
        next.Handle(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), pcEpoch, 0, state.Identity.Members.Version));
        next.End();
        Assert.False(reports[1].ClockFixed);
    }
}
