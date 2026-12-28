using System.Text.Json;
using System.Text.Json.Nodes;
using Waypoint.Core.Data;

namespace Waypoint.Core.Sync;

/// <summary>What a merge changed, for the app to refresh from.</summary>
public sealed class SyncChangedEventArgs(IReadOnlyList<string> written) : EventArgs
{
    /// <summary>table/uid of each row inserted, changed or deleted.</summary>
    public IReadOnlyList<string> Written { get; } = written;
}

/// <summary>
/// The PC's synced data for the session code (docs/design/sync-design.md 2.6), over <see cref="WaypointDatabase"/>. Pages
/// from a peer are staged in memory and merged in one write once the last is in. Cursors for each peer's feed live in
/// a file beside the database, so a restore can't move them back; a restore's new epoch sends them back to 0.
/// </summary>
public sealed class PcSyncStore : ISyncStore
{
    private readonly WaypointDatabase _database;
    private readonly string _cursorFile;
    private readonly TimeZoneInfo? _zone;

    // Kept with each cursor: the settings this version syncs. A version that didn't know one refused its row and moved on.
    private static readonly string SettingKeys = string.Join(',', SyncSchema.Shared.Table("preferences")?.OnlyKeys ?? []);

    /// <summary>
    /// Which build of Waypoint this is. Kept with a cursor whose merge left a record out, so the first build that isn't
    /// this one reads that feed again from the start (<see cref="CursorFor"/>).
    /// </summary>
    internal string Build { get; init; } = typeof(PcSyncStore).Assembly.ManifestModule.ModuleVersionId.ToString("N");
    private readonly Dictionary<string, List<SyncRecord>> _staged = new(StringComparer.Ordinal);
    private readonly object _gate = new();

    /// <param name="device">This device's id, 32 lowercase hex characters.</param>
    /// <param name="cursorFile">Where each peer's cursor is kept, such as sync-cursors.json in the data folder.</param>
    /// <param name="zone">The zone for captures made from records; the PC's own when null.</param>
    public PcSyncStore(WaypointDatabase database, string device, string cursorFile, TimeZoneInfo? zone = null)
    {
        _database = database;
        Device = device;
        _cursorFile = cursorFile;
        _zone = zone;
        if (!database.SyncIsOn)
        {
            database.TurnSyncOn(device, DateTimeOffset.UtcNow);
        }

        DeviceKind = stamp => stamp == device[..8] ? "pc" : "phone";
    }

    /// <summary>The PC's zone is looked up each time, as it can change while Waypoint runs.</summary>
    internal TimeZoneInfo Zone => _zone ?? TimeZoneInfo.Local;

    public string Device { get; }

    public string Epoch => _database.SyncEpoch;

    /// <summary>The kind of the device a stamp's 8 hex characters name (pc, phone, server), for a note copy's title.</summary>
    public Func<string, string?> DeviceKind { get; set; }

    /// <summary>
    /// Hears of each record a merge skipped or left waiting in sync_held, by table and uid only, so nothing of the
    /// person's reaches the log.
    /// </summary>
    public Action<string>? Log { get; set; }

    /// <summary>table/uid of the records the last merge left different from what the peer sent, so they go back to it.</summary>
    public IReadOnlyList<string> LastSendBack { get; private set; } = [];

    /// <summary>Raised after a merge that changed rows here, so pages refresh.</summary>
    public event EventHandler<SyncChangedEventArgs>? Changed;

    public SyncPage ReadFeed(string peer, SyncCursor since, int maxRecords, int maxBytes) =>
        _database.ReadSyncFeed(peer, since, maxRecords, maxBytes);

    public void Stage(string peer, IReadOnlyList<SyncRecord> records)
    {
        lock (_gate)
        {
            if (!_staged.TryGetValue(peer, out var list))
            {
                _staged[peer] = list = [];
            }

            list.AddRange(records);
        }
    }

    public void DropStaged(string peer)
    {
        lock (_gate)
        {
            _staged.Remove(peer);
        }
    }

    public SyncMergeResult MergeStaged(string peer, SyncCursor through, DateTimeOffset now)
    {
        List<SyncRecord> records;
        lock (_gate)
        {
            records = _staged.GetValueOrDefault(peer) ?? [];
        }

        // A record sent twice in one session counts once, as its latest copy.
        var latest = records.GroupBy(record => (record.Table, record.Uid)).Select(group => group.Last()).ToList();
        var outcome = _database.MergeSync(peer, latest, now.ToUnixTimeMilliseconds(), DeviceKind, Zone, Log);
        if (outcome.Refused is not null)
        {
            return new SyncMergeResult(0, [], outcome.Refused);
        }

        LastSendBack = outcome.SendBack;
        DropStaged(peer);
        // Told first: the changes are in whether or not the cursor can be saved, and the next try finds nothing new in them.
        if (outcome.Written.Count > 0)
        {
            Changed?.Invoke(this, new SyncChangedEventArgs(outcome.Written));
        }

        SaveCursor(peer, through, outcome.Skipped > 0);

        return new SyncMergeResult(outcome.Merged, outcome.Written, null);
    }

    public void OfferAgain(string peer) => _database.OfferSyncAgain(peer);

    /// <summary>
    /// The clock put right (docs/design/sync-design.md 2.8): a clock row more than a day past <paramref name="now"/> goes
    /// back to now, and this PC's changes stamped past now are stamped again, so a phone takes them. Returns whether it did.
    /// </summary>
    public bool FixClockAhead(DateTimeOffset now) => _database.FixSyncClockAhead(now.ToUnixTimeMilliseconds());

    /// <summary>
    /// How far the peer's feed is merged. After an update that syncs more settings it's back at the start, once, so one
    /// the older version refused isn't missed (docs/design/sync-design.md 1.8); what's already here merges as no change.
    /// The same after any update, when a merge by the version before left a record out: the cursor had moved past it,
    /// and this version may be able to take it.
    /// </summary>
    public SyncCursor? CursorFor(string peer)
    {
        var file = ReadCursors();
        if (file["epoch"]?.GetValue<string>() != Epoch)
        {
            return null;
        }

        return file["cursors"]?[peer] is JsonObject cursor
            ? new SyncCursor(cursor["epoch"]!.GetValue<string>(), cursor["settings"]?.GetValue<string>() == SettingKeys && !SkippedByAnother(cursor) ? cursor["seq"]!.GetValue<long>() : 0)
            : null;
    }

    /// <summary>Whether a merge up to this cursor left a record out, and it wasn't this build that did.</summary>
    private bool SkippedByAnother(JsonObject cursor) => cursor["skipped"] is JsonValue skipped && skipped.TryGetValue<string>(out var build) && build != Build;

    /// <summary>How long a deleted record stays in the change log at least (docs/design/sync-design.md 2.6).</summary>
    public static readonly TimeSpan KeepDeletes = TimeSpan.FromDays(400);

    private DateTimeOffset? _droppedAt;

    /// <summary>
    /// Kept in the cursor file under "merged", for this feed's epoch only: a restore starts another epoch, the file
    /// starts again with it, and nothing counts as merged until each phone has logged in again.
    /// </summary>
    /// <remarks>
    /// What it says now counts even when it's less than before: a phone put back from an older backup needs the deletes
    /// it had merged since, and one that names another epoch has merged nothing of this feed.
    /// </remarks>
    public void NoteMerged(string peer, SyncCursor merged)
    {
        var through = merged.Epoch == Epoch ? merged.Seq : 0;
        lock (_gate)
        {
            var file = ReadCursors();
            if (file["epoch"]?.GetValue<string>() != Epoch)
            {
                file = new JsonObject { ["epoch"] = Epoch, ["cursors"] = new JsonObject() };
            }

            var all = file["merged"] as JsonObject ?? [];
            if (all[peer] is JsonValue known && known.TryGetValue<long>(out var seq) ? seq == through : through == 0)
            {
                return;
            }

            all[peer] = through;
            if (all.Parent is null)
            {
                file["merged"] = all;
            }

            Platform.DurableFile.WriteAllText(_cursorFile, file.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
        }
    }

    /// <summary>How far the peer has merged this feed, as it last said, or 0 when it hasn't for this epoch.</summary>
    internal long MergedBy(string peer)
    {
        var file = ReadCursors();
        return file["epoch"]?.GetValue<string>() == Epoch && file["merged"]?[peer] is JsonValue known && known.TryGetValue<long>(out var seq) ? seq : 0;
    }

    /// <summary>Looked at once a day at most, since it reads the whole change log.</summary>
    public int DropOldDeletes(DateTimeOffset now, IReadOnlyCollection<string> peers)
    {
        if (_droppedAt is { } last && now - last < TimeSpan.FromDays(1) && now >= last)
        {
            return 0;
        }

        _droppedAt = now;
        var merged = peers.Count == 0 ? long.MaxValue : peers.Min(MergedBy);
        return merged <= 0 ? 0 : _database.DropOldSyncDeletes((now - KeepDeletes).ToUnixTimeMilliseconds(), merged);
    }

    /// <param name="skipped">The merge left a record out. Kept until a merge by another build leaves none out.</param>
    private void SaveCursor(string peer, SyncCursor through, bool skipped)
    {
        lock (_gate)
        {
            var file = ReadCursors();
            if (file["epoch"]?.GetValue<string>() != Epoch)
            {
                // This database was restored since the cursors were written, so every peer's feed is read again from the start.
                file = new JsonObject { ["epoch"] = Epoch, ["cursors"] = new JsonObject() };
            }

            var cursor = new JsonObject { ["epoch"] = through.Epoch, ["seq"] = through.Seq, ["settings"] = SettingKeys };
            if (skipped || (file["cursors"]![peer] is JsonObject before && before["skipped"] is JsonValue was && was.TryGetValue<string>(out var build) && build == Build))
            {
                cursor["skipped"] = Build;
            }

            file["cursors"]![peer] = cursor;
            Platform.DurableFile.WriteAllText(_cursorFile, file.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
        }
    }

    private JsonObject ReadCursors()
    {
        try
        {
            return File.Exists(_cursorFile) ? JsonNode.Parse(File.ReadAllText(_cursorFile)) as JsonObject ?? [] : [];
        }
        catch (Exception exception) when (exception is IOException or JsonException)
        {
            return [];
        }
    }
}
