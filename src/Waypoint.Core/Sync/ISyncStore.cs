using System.Text.Json.Nodes;

namespace Waypoint.Core.Sync;

/// <summary>
/// One group of a record: columns that merge as one unit (docs/design/sync-design.md 1.2). <see cref="Base"/> is the stamp of
/// the last value from another device that this device's own edits started from, or null.
/// </summary>
public sealed record SyncGroup(string Stamp, string? Base, JsonObject Value);

/// <summary>
/// One row's whole state on the wire, as sync/schema.json describes it: its table, uid, birth stamp, and either its
/// groups or, once deleted, the stamp of the delete.
/// </summary>
public sealed record SyncRecord(string Table, string Uid, string Born, string? Gone, IReadOnlyDictionary<string, SyncGroup> Groups)
{
    public bool IsGone => Gone is not null;
}

/// <summary>How far one device has merged another's feed: the feed's epoch and the last change number taken.</summary>
public readonly record struct SyncCursor(string Epoch, long Seq);

/// <summary>One page of a device's feed, in change order.</summary>
/// <param name="Through">The change number of the last record looked at, sent or left out.</param>
/// <param name="Reset">The cursor asked for was from an old epoch, so this page starts the whole feed again.</param>
public sealed record SyncPage(IReadOnlyList<SyncRecord> Records, long Through, bool More, bool Reset)
{
    /// <summary>How many records the page passed over because one alone is more than a message can carry.</summary>
    public int TooBig { get; init; }
}

/// <summary>What one merge did.</summary>
/// <param name="Merged">How many records were taken in.</param>
/// <param name="Written">table/uid of each row in the user's own tables that was inserted, changed or deleted.</param>
/// <param name="Refused">Null, or why nothing was merged: "clocks" when a record is stamped more than a day ahead.</param>
public sealed record SyncMergeResult(int Merged, IReadOnlyList<string> Written, string? Refused);

/// <summary>
/// A device's synced data, as the session code sees it (docs/design/sync-design.md 2.6). The PC's data layer (T1) implements
/// it over <c>WaypointDatabase</c>, and the phone's (T4) over Room; both must give the answers in sync/vectors.
/// </summary>
public interface ISyncStore
{
    /// <summary>This device's id, 32 lowercase hex characters. Its first 8 are the device part of its stamps.</summary>
    string Device { get; }

    /// <summary>The feed's epoch, made when sync is turned on and again after a restore.</summary>
    string Epoch { get; }

    /// <summary>
    /// Changes after <paramref name="since"/>, in change order: at most <paramref name="maxRecords"/> records or
    /// <paramref name="maxBytes"/> bytes. A record whose via is <paramref name="peer"/>, unchanged here since, is left
    /// out. A cursor from another epoch gives the feed from the start, with Reset set.
    /// </summary>
    SyncPage ReadFeed(string peer, SyncCursor since, int maxRecords, int maxBytes);

    /// <summary>Keeps a page from a peer until the last one is in. Nothing is merged yet.</summary>
    void Stage(string peer, IReadOnlyList<SyncRecord> records);

    /// <summary>Forgets what was staged from the peer, for a session that broke off before its last page.</summary>
    void DropStaged(string peer);

    /// <summary>
    /// Merges everything staged from the peer in one write, following every rule in docs/design/sync-design.md 2.7, then
    /// moves the peer's cursor to <paramref name="through"/>. A merge that is refused or fails changes nothing and
    /// leaves the cursor where it was.
    /// </summary>
    SyncMergeResult MergeStaged(string peer, SyncCursor through, DateTimeOffset now);

    /// <summary>
    /// At the start of a sync (docs/design/sync-design.md 2.8): when this device's clock row is more than a day past
    /// <paramref name="now"/>, its clock was wrong and has been put right, so the clock goes back to now and its own
    /// changes stamped past now are stamped again, once. Returns whether it did, for the one-time note.
    /// </summary>
    bool FixClockAhead(DateTimeOffset now) => false;

    /// <summary>
    /// The peer says, at login, how far it has merged this device's feed. Kept for <see cref="DropOldDeletes"/>.
    /// </summary>
    void NoteMerged(string peer, SyncCursor merged)
    {
    }

    /// <summary>
    /// Retention (docs/design/sync-design.md 2.6): deleted records older than 400 days go from the change log, but only
    /// those every one of <paramref name="peers"/> has already merged, so a device that was away can't miss a delete
    /// and bring the record back. Returns how many went.
    /// </summary>
    int DropOldDeletes(DateTimeOffset now, IReadOnlyCollection<string> peers) => 0;

    /// <summary>
    /// The peer's feed has started over: it restored a backup, or its data was emptied. What came from it and hasn't
    /// changed here since is offered to it again, so it gets back what it no longer has. What it restored is stamped
    /// newer, so that still wins.
    /// </summary>
    void OfferAgain(string peer)
    {
    }

    /// <summary>
    /// How far this device has merged the peer's feed, or null before the first merge. Cursors live beside the
    /// database, not in it (sync.json, docs/design/sync-design.md 1.5), so a restore can't move them back.
    /// </summary>
    SyncCursor? CursorFor(string peer);
}
