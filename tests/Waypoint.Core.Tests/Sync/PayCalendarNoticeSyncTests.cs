using Waypoint.Core.Budget;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// The pay calendar running out is said by one device: the PC and the phones keep the last date it was said for under
/// the same synced key. Made-up pay dates.
/// </summary>
public sealed class PayCalendarNoticeSyncTests : IDisposable
{
    private const string Key = "pay_calendar_notice";
    private const string Phone = "2f7ae4ac000000000000000000000000";

    private readonly TempDatabase _temp = new();

    public void Dispose() => _temp.Dispose();

    private string? Sent() =>
        _temp.Database.ReadSyncFeed(Phone, new SyncCursor("none", 0), 10_000, int.MaxValue).Records
            .Where(record => record.Table == "preferences" && record.Uid == $"pref:{Key}")
            .Select(record => SyncJson.ToJson(record).ToJsonString())
            .SingleOrDefault();

    private void UsePayDates()
    {
        var now = new DateTime(2026, 11, 2, 12, 0, 0);
        _temp.Database.AddScheduledItem(new ScheduledItem("Fabrikam paycheck", 85000, [10, 25], true));
        _temp.Database.ProposePayDates(new PayProposal([new DateOnly(2026, 12, 16), new DateOnly(2027, 1, 20)], null, now), now);
        _temp.Database.ApplyPayProposal(now);
    }

    [Fact]
    public void The_date_it_was_said_for_is_a_synced_preference()
    {
        Assert.Contains(Key, SyncSchema.Shared.Table("preferences")!.OnlyKeys);

        UsePayDates();
        _temp.Database.TurnSyncOn("a1a1a1a1000000000000000000000000", DateTimeOffset.UtcNow);
        Assert.Null(Sent());
        Assert.NotNull(_temp.Database.TakePayCalendarNotice(new DateOnly(2026, 12, 28)));
        Assert.Contains("\"2027-01-20\"", Sent(), StringComparison.Ordinal);
    }

    [Fact]
    public void Once_a_phone_has_said_it_the_PC_does_not()
    {
        UsePayDates();
        // As the merge leaves it when a phone said it first (sync/vectors/wire/evening.json).
        _temp.Database.SetPreference(Key, "2027-01-20");
        Assert.Null(_temp.Database.TakePayCalendarNotice(new DateOnly(2026, 12, 28)));
    }
}
