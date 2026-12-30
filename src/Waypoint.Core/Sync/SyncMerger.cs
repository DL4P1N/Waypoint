using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Sync;

/// <summary>One record while a merge works on it: mutable, with the peer it came from while unchanged here.</summary>
public sealed class MergeRecord
{
    public required string Table { get; init; }
    public required string Uid { get; init; }
    public required string Born { get; set; }
    public string? Gone { get; set; }
    public Dictionary<string, MergeGroup> Groups { get; set; } = new(StringComparer.Ordinal);
    public string? Via { get; set; }

    public string Key => SyncMerger.KeyOf(Table, Uid);

    public bool Live => Gone is null;

    /// <summary>The newest stamp of anything in the record.</summary>
    public string Hlc
    {
        get
        {
            var newest = HlcStamp.Max(Born, Gone)!;
            foreach (var group in Groups.Values)
            {
                newest = HlcStamp.Max(newest, group.Stamp)!;
            }

            return newest;
        }
    }

    public IEnumerable<string> Stamps()
    {
        yield return Born;
        if (Gone is not null)
        {
            yield return Gone;
        }

        foreach (var group in Groups.Values)
        {
            yield return group.Stamp;
            if (group.Base is not null)
            {
                yield return group.Base;
            }
        }
    }

    /// <summary>The value of a field in whichever group holds it, or null.</summary>
    public JsonNode? Field(string name)
    {
        foreach (var group in Groups.Values)
        {
            if (group.Value.TryGetPropertyValue(name, out var value))
            {
                return value;
            }
        }

        return null;
    }

    public string? Text(string name) => Field(name) is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;

    public MergeRecord Clone() => new()
    {
        Table = Table,
        Uid = Uid,
        Born = Born,
        Gone = Gone,
        Via = Via,
        Groups = Groups.ToDictionary(pair => pair.Key, pair => pair.Value.Clone(), StringComparer.Ordinal),
    };

    /// <summary>The same record: born, gone, and every group's stamp, base and value. Via isn't compared.</summary>
    public bool SameAs(MergeRecord? other)
    {
        if (other is null || other.Born != Born || other.Gone != Gone || other.Groups.Count != Groups.Count)
        {
            return false;
        }

        foreach (var (name, group) in Groups)
        {
            if (!other.Groups.TryGetValue(name, out var theirs) || !group.SameAs(theirs))
            {
                return false;
            }
        }

        return true;
    }

    public static MergeRecord From(SyncRecord record, string? via = null) => new()
    {
        Table = record.Table,
        Uid = record.Uid,
        Born = record.Born,
        Gone = record.Gone,
        Via = via,
        Groups = record.Gone is not null
            ? new Dictionary<string, MergeGroup>(StringComparer.Ordinal)
            : record.Groups.ToDictionary(pair => pair.Key, pair => new MergeGroup(pair.Value.Stamp, pair.Value.Base, pair.Value.Value.DeepClone().AsObject()), StringComparer.Ordinal),
    };

    public SyncRecord ToRecord() => new(Table, Uid, Born, Gone,
        Gone is not null
            ? new Dictionary<string, SyncGroup>()
            : Groups.ToDictionary(pair => pair.Key, pair => new SyncGroup(pair.Value.Stamp, pair.Value.Base, pair.Value.Value.DeepClone().AsObject()), StringComparer.Ordinal));

    public override string ToString() => Key;
}

public sealed class MergeGroup(string stamp, string? @base, JsonObject value)
{
    public string Stamp { get; set; } = stamp;
    public string? Base { get; set; } = @base;
    public JsonObject Value { get; set; } = value;

    public MergeGroup Clone() => new(Stamp, Base, Value.DeepClone().AsObject());

    public bool SameAs(MergeGroup other) => Stamp == other.Stamp && Base == other.Base && JsonNode.DeepEquals(Value, other.Value);
}

/// <summary>A record kept in sync_held: one this device can't show yet (WaitingFor null), or one waiting for a parent.</summary>
public sealed record HeldRecord(string Table, string Uid, string? WaitingFor, SyncRecord Record, string? Via = null)
{
    public string Key => SyncMerger.KeyOf(Table, Uid);
}

/// <summary>What the merge reads of the device's own records. Lookups may return more than asked; the merge checks.</summary>
public interface IMergeSource
{
    /// <summary>The record as this device knows it, live or deleted, or null if it doesn't.</summary>
    MergeRecord? Get(string table, string uid);

    /// <summary>Uids in <paramref name="table"/> whose <paramref name="field"/> may equal <paramref name="value"/>.</summary>
    IEnumerable<string> Find(string table, string field, string value, bool noCase);

    /// <summary>Everything in sync_held.</summary>
    IReadOnlyList<HeldRecord> Held();

    /// <summary>How many records sync_held keeps whole, and about how many bytes they take.</summary>
    (int Records, long Bytes) HeldWholeSize() => (0, 0);
}

/// <summary>What one device can show and where it keeps each field, from sync/schema.json.</summary>
public sealed class MergeProfile(SyncSchema schema, string side)
{
    public SyncSchema Schema { get; } = schema;
    public string Side { get; } = side;

    public static MergeProfile Pc(SyncSchema schema) => new(schema, SyncSides.Pc);

    public static MergeProfile Android(SyncSchema schema) => new(schema, SyncSides.Android);

    /// <summary>Whether this device keeps the record in its own tables, rather than whole in sync_held.</summary>
    public bool Shows(MergeRecord record)
    {
        var table = Schema.Table(record.Table);
        if (table is null || (Side == SyncSides.Pc ? table.Pc : table.Android) is null)
        {
            return false;
        }

        if (Side == SyncSides.Android && record.Live)
        {
            foreach (var (field, values) in table.AndroidWhen)
            {
                var value = record.Text(field) ?? FieldDefault(table, field);
                if (value is not null && !values.Contains(value) && !(field == "kind" && table.AndroidRoutes.ContainsKey(value) && !IsDeletedNote(record)))
                {
                    return false;
                }
            }
        }

        return true;
    }

    /// <summary>
    /// A note deleted on the PC, which keeps it canceled for Undo. The phone's notes have no canceled, so it holds the
    /// note whole. Words typed on a phone after the delete still show there.
    /// </summary>
    private static bool IsDeletedNote(MergeRecord record) =>
        record.Text("kind") == "Note" && record.Field("canceled") is JsonValue canceled && canceled.TryGetValue<bool>(out var gone) && gone
        && HlcStamp.Compare(record.Groups["close"].Stamp, record.Groups.GetValueOrDefault("text")?.Stamp) >= 0;

    /// <summary>Whether this device has a place for the field, so a change to it changes a row here.</summary>
    public bool HasPlace(SyncTableSpec table, SyncFieldSpec field, MergeRecord record)
    {
        var place = field.On(Side);
        if (place.Kind == SyncPlaceKind.Embedded)
        {
            var child = table.Embedded.FirstOrDefault(embedded => embedded.Name == place.Column);
            return child is not null && (Side == SyncSides.Pc ? child.PcParentKey : child.AndroidParentKey) is not null;
        }

        // A routed kind lands in its own table, which has columns the items table doesn't (expenses.amount_cents).
        if (Side == SyncSides.Android && record.Text("kind") is { } kind && table.AndroidRoutes.TryGetValue(kind, out var columns))
        {
            return columns.Contains(field.Name);
        }

        return place.HasPlace;
    }

    private static string? FieldDefault(SyncTableSpec table, string field) =>
        table.FindField(field) is { } found && found.Field.Default is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;
}

/// <summary>Everything a merge decided, for the store to write in one go.</summary>
public sealed class MergeOutcome
{
    /// <summary>Null when the merge went ahead, or why it didn't ("clocks").</summary>
    public string? Refused { get; init; }

    public HlcClock Clock { get; init; }

    /// <summary>Each record the merge read, as it was before (null when unknown here).</summary>
    public IReadOnlyDictionary<string, MergeRecord?> Before { get; init; } = new Dictionary<string, MergeRecord?>();

    /// <summary>Each record the merge read, as it is now (null when it waits in sync_held).</summary>
    public IReadOnlyDictionary<string, MergeRecord?> After { get; init; } = new Dictionary<string, MergeRecord?>();

    /// <summary>sync_held changes: entries to put (by key) and keys to take out.</summary>
    public IReadOnlyDictionary<string, HeldRecord> HeldPut { get; init; } = new Dictionary<string, HeldRecord>();
    public IReadOnlySet<string> HeldRemoved { get; init; } = new HashSet<string>();

    public IReadOnlyList<string> SendBack { get; init; } = [];
    public IReadOnlyList<string> Written { get; init; } = [];
    public int Merged { get; init; }

    /// <summary>Records sync_held kept whole until now, which this version has a table for and takes in.</summary>
    public IReadOnlySet<string> TakenIn { get; init; } = new HashSet<string>();

    /// <summary>How many records were left out: ones that don't fit, and ones there was no room to keep.</summary>
    public int Skipped { get; init; }
}

/// <summary>
/// The merge, with every rule in docs/design/sync-design.md 2.7, worked out on records so the PC and the phone's pure model
/// run the very same steps. The store reads what it needs through <see cref="IMergeSource"/> and writes the outcome.
/// </summary>
public sealed class SyncMerger
{
    private static readonly string[] CloseActions = ["Done", "Past", "Canceled"];

    /// <summary>
    /// sync_held's waiting_for for a record that has no value for a field this device needs: value:&lt;field&gt;. A parent
    /// it waits for is named by its uid, and one this device couldn't write by write:&lt;why&gt;.
    /// </summary>
    public const string WaitingForValue = "value:";

    private readonly MergeProfile _profile;
    private readonly IMergeSource _source;
    private readonly string _peer;
    private readonly Func<string, string?> _deviceKind;

    private readonly Dictionary<string, MergeRecord?> _before = new(StringComparer.Ordinal);
    private readonly Dictionary<string, MergeRecord?> _now = new(StringComparer.Ordinal);

    /// <summary>What the peer sent (or what sync_held kept) for each record, to tell whether the result goes back.</summary>
    private readonly Dictionary<string, (MergeRecord Record, string Via)> _origin = new(StringComparer.Ordinal);

    private readonly Dictionary<string, HeldRecord> _heldPut = new(StringComparer.Ordinal);
    private readonly HashSet<string> _heldRemoved = new(StringComparer.Ordinal);
    private readonly List<(string Key, MergeGroup Local, MergeGroup Incoming)> _rule3 = [];
    private readonly HashSet<string> _touched = new(StringComparer.Ordinal);

    /// <summary>What sync_held kept whole when the merge began, and those of them that stay whole for want of a parent or a value.</summary>
    private Dictionary<string, HeldRecord> _heldWhole = new(StringComparer.Ordinal);
    private readonly HashSet<string> _keptWhole = new(StringComparer.Ordinal);
    private int _skipped;

    /// <summary>
    /// The most this device keeps whole for a later version: records of tables it doesn't know, which nobody can see
    /// or delete here. Past either, a new one is left out (docs/design/sync-design.md 2.6).
    /// </summary>
    public const int MaxHeldRecords = 10_000;
    public const long MaxHeldBytes = 32L * 1024 * 1024;

    public SyncMerger(MergeProfile profile, IMergeSource source, string peer, Func<string, string?>? deviceKind = null)
    {
        _profile = profile;
        _source = source;
        _peer = peer;
        _deviceKind = deviceKind ?? (_ => null);
    }

    private SyncSchema Schema => _profile.Schema;

    /// <summary>Hears of each record that is refused or doesn't fit sync/schema.json and is skipped, by table and uid only.</summary>
    public Action<string>? Log { get; init; }

    public static string KeyOf(string table, string uid) => $"{table}/{uid}";

    /// <summary>Merges <paramref name="incoming"/> from the peer, all in one go, as of <paramref name="nowMs"/>.</summary>
    public MergeOutcome Merge(IReadOnlyList<SyncRecord> incoming, HlcClock clock, long nowMs)
    {
        // A preference that doesn't sync is refused before anything reads it, deletes too. Its stamps don't count either,
        // so it can't have the rest turned down for its clock or pull this device's clock ahead.
        incoming = incoming.Where(Syncs).ToList();

        // A record stamped more than a day ahead would pull every clock forward for good, so nothing is taken.
        var stamps = incoming.SelectMany(AllStamps).ToList();
        if (stamps.Any(stamp => HlcStamp.Parse(stamp) is null || HlcClock.TooFarAhead(stamp, nowMs)))
        {
            return new MergeOutcome { Refused = "clocks", Clock = clock };
        }

        var received = clock.MergeReceive(stamps, nowMs);
        var kept = _source.Held();
        _heldWhole = kept.Where(held => held.WaitingFor is null).ToDictionary(held => held.Key, StringComparer.Ordinal);
        var room = _source.HeldWholeSize();
        var taken = incoming.Where(record => Fits(record) && HasRoom(record, ref room)).Select(record => MergeRecord.From(record)).ToList();

        // Records waiting for a parent or a value are tried again with the rest, after the records of their table that
        // came in. One that came in again is taken with the copy it waited as, group by group, so the newer stamp still
        // wins whichever copy holds it.
        // One kept from before that doesn't sync is dropped.
        foreach (var held in kept.Where(held => !Syncs(held)))
        {
            _heldRemoved.Add(held.Key);
        }

        var waiting = kept.Where(held => held.WaitingFor is not null && Syncs(held)).ToList();
        var waitingByKey = waiting.ToDictionary(held => held.Key, StringComparer.Ordinal);
        taken = taken.Select(record => waitingByKey.TryGetValue(record.Key, out var held)
            ? Combine(MergeRecord.From(held.Record), record, collect: false)
            : record).ToList();
        var incomingKeys = taken.Select(record => record.Key).ToHashSet(StringComparer.Ordinal);

        // A record kept whole because an older version had no table for it is tried with the rest once this one has,
        // and written into that table like one that had been waiting (1.2). One that came in again is merged with the
        // copy kept, as any record is with the one this device has.
        var whole = _heldWhole.Values
            .Where(held => held.Record.Gone is null && Syncs(held) && !incomingKeys.Contains(held.Key) && _profile.Shows(MergeRecord.From(held.Record)))
            .ToList();
        var order = taken.Select(record => (Record: record, Held: (HeldRecord?)null))
            .Concat(waiting.Concat(whole).Select(held => (Record: MergeRecord.From(held.Record), Held: (HeldRecord?)held)))
            .OrderBy(pair => Schema.Order(pair.Record.Table))
            .ThenBy(pair => pair.Held is null ? 0 : 1)
            .ToList();

        foreach (var (record, held) in order)
        {
            if (held is not null && incomingKeys.Contains(record.Key))
            {
                // Another copy came in, already taken together with this one.
                _heldRemoved.Add(record.Key);
                continue;
            }

            // A record let out of waiting counts as come from this peer, as on the phone. One kept whole is already
            // known here, and keeps the peer it came from.
            if (held is not { WaitingFor: null })
            {
                _origin[record.Key] = (record, _peer);
            }

            MergeOne(record, incomingKeys, held);
        }

        // Duplicate closes are joined and Undos pointed at the close that stayed before rule 3 asks which closes stand.
        JoinCloses();
        RepointUndoes();
        ResolveRule3();
        CascadeDeletes();
        BreakFolderLoops();
        JoinSameKeys();
        JoinNear();
        return Finish(received, taken.Count);
    }

    private static IEnumerable<string> AllStamps(SyncRecord record)
    {
        yield return record.Born;
        if (record.Gone is not null)
        {
            yield return record.Gone;
        }

        foreach (var group in record.Groups.Values)
        {
            yield return group.Stamp;
        }
    }

    /// <summary>Whether the record is one that syncs. The log hears of one that isn't, without its key or value.</summary>
    private bool Syncs(SyncRecord record)
    {
        if (Schema.Syncs(record.Table, record.Uid))
        {
            return true;
        }

        Log?.Invoke($"Sync refused a record from another device ({SyncValues.ForLog(record.Table, record.Uid)}), since it's a setting that stays on each device.");
        return false;
    }

    private bool Syncs(HeldRecord held) => Schema.Syncs(held.Table, held.Uid) && Schema.Syncs(held.Record.Table, held.Record.Uid);

    /// <summary>A record whose values don't fit sync/schema.json isn't taken in, and the log hears of it without its values.</summary>
    private bool Fits(SyncRecord record)
    {
        if (FitsSchema(record))
        {
            return true;
        }

        _skipped++;
        Log?.Invoke($"Sync skipped a record from another device ({SyncValues.ForLog(record.Table, record.Uid)}), since it doesn't fit the shared schema.");
        return false;
    }

    /// <summary>
    /// A table this version doesn't know is from a later one, so its record is kept whole and passed on, once its
    /// table's name, its uid and its stamps are well formed. A group or a field it doesn't know is kept the same way.
    /// What it does know has to fit.
    /// </summary>
    private bool FitsSchema(SyncRecord record)
    {
        var table = Schema.Table(record.Table);
        if (!SyncValues.ValidUid(record.Uid) || (table is null && !SyncValues.ValidTable(record.Table)))
        {
            return false;
        }

        foreach (var (name, group) in record.Groups)
        {
            if (group.Base is not null && !HlcStamp.IsStamp(group.Base))
            {
                return false;
            }

            if (table?.Group(name) is not { } spec)
            {
                continue;
            }

            foreach (var field in spec.Fields)
            {
                if (group.Value.TryGetPropertyValue(field.Name, out var value) && !SyncValues.Valid(field.Type, value, field.Required))
                {
                    return false;
                }
            }
        }

        return true;
    }

    /// <summary>
    /// Whether there's room to keep a record of a table this version doesn't know. Nobody can see or delete those here,
    /// so another device can't be let fill this one with them: past <see cref="MaxHeldRecords"/> or
    /// <see cref="MaxHeldBytes"/> a new one is left out, and one already kept isn't let grow past the bytes.
    /// </summary>
    private bool HasRoom(SyncRecord record, ref (int Records, long Bytes) used)
    {
        if (record.Gone is not null || Schema.Table(record.Table) is not null)
        {
            return true;
        }

        var size = Size(record);
        var had = _heldWhole.TryGetValue(KeyOf(record.Table, record.Uid), out var held) ? Size(held.Record) : (long?)null;
        if ((had is null && used.Records >= MaxHeldRecords) || used.Bytes - (had ?? 0) + size > MaxHeldBytes)
        {
            _skipped++;
            Log?.Invoke($"Sync skipped a record from another device ({SyncValues.ForLog(record.Table, record.Uid)}), since this version doesn't know its table and has no room to keep more of those.");
            return false;
        }

        used = (used.Records + (had is null ? 1 : 0), used.Bytes - (had ?? 0) + size);
        return true;
    }

    private static long Size(SyncRecord record) => SyncJson.ToJson(record).ToJsonString().Length;

    /// <summary>Whether this device keeps the record in its own tables now: one still kept whole for want of a parent or a value isn't.</summary>
    private bool Shown(MergeRecord record) => _profile.Shows(record) && !_keptWhole.Contains(record.Key);

    /// <summary>The record as the merge sees it now, read from the device the first time it's asked for.</summary>
    private MergeRecord? Get(string table, string uid)
    {
        var key = KeyOf(table, uid);
        if (_now.TryGetValue(key, out var known))
        {
            return known;
        }

        var stored = _source.Get(table, uid);
        _before[key] = stored;
        _now[key] = stored?.Clone();
        return _now[key];
    }

    private void Set(MergeRecord record)
    {
        if (!_now.ContainsKey(record.Key))
        {
            Get(record.Table, record.Uid);
        }

        _now[record.Key] = record;
        _touched.Add(record.Key);
    }

    /// <summary>Records in the merge's view whose field may equal the value: what the device has, plus what came in.</summary>
    private IEnumerable<MergeRecord> Where(string table, string field, string value, bool noCase = false)
    {
        foreach (var uid in _source.Find(table, field, value, noCase))
        {
            Get(table, uid);
        }

        foreach (var record in _now.Values.ToList())
        {
            if (record is { Live: true } && record.Table == table && Equal(record.Text(field), value, noCase))
            {
                yield return record;
            }
        }
    }

    private static bool Equal(string? a, string? b, bool noCase) =>
        noCase ? a is not null && b is not null && FoldAscii(a) == FoldAscii(b) : a == b;

    /// <summary>
    /// A field's text, or its default from sync/schema.json when the sender has no column for it, as the phone's History
    /// rows have no source. The table a reference points into is picked by this.
    /// </summary>
    private string? FieldText(MergeRecord record, string name) =>
        record.Text(name) ?? (Schema.Table(record.Table)?.FindField(name)?.Field.Default is JsonValue value && value.TryGetValue<string>(out var text) ? text : null);

    /// <summary>
    /// The first field this device needs to keep the record in its own table that the record has no value for: one
    /// sync/schema.json says is required, with no default to fall back on.
    /// </summary>
    private string? MissingValue(MergeRecord record)
    {
        var table = Schema.Table(record.Table)!;
        foreach (var (_, field) in table.AllFields())
        {
            if (field.Required && !field.HasDefault && _profile.HasPlace(table, field, record) && record.Field(field.Name) is null)
            {
                return field.Name;
            }
        }

        return null;
    }

    /// <summary>Case folded as SQLite's NOCASE does: ASCII letters only.</summary>
    private static string FoldAscii(string text) =>
        string.Create(text.Length, text, (span, source) =>
        {
            for (var i = 0; i < source.Length; i++)
            {
                span[i] = source[i] is >= 'A' and <= 'Z' ? (char)(source[i] + 32) : source[i];
            }
        });

    private void MergeOne(MergeRecord incoming, HashSet<string> incomingKeys, HeldRecord? held)
    {
        var local = Get(incoming.Table, incoming.Uid);
        var result = Combine(local, incoming);
        if (held is not null)
        {
            _heldRemoved.Add(incoming.Key);
        }

        // A row going in needs its parents and its required values. One whose parent isn't known here yet waits for it,
        // and one without a value this device needs waits for a copy that has it, keeping its stamps either way.
        // A copy kept whole has no row yet, so its parents are looked for as a new row's are.
        var wasWhole = _heldWhole.ContainsKey(incoming.Key);
        if (result.Live && _profile.Shows(result)
            && (MissingParent(result, wasWhole ? null : local, incomingKeys) ?? (MissingValue(result) is { } field ? WaitingForValue + field : null)) is { } waitingFor)
        {
            if (wasWhole)
            {
                // It stays whole, and is still passed on, until what it needs is here. What came in for it is kept.
                _keptWhole.Add(incoming.Key);
                _heldRemoved.Remove(incoming.Key);
                if (held is null)
                {
                    Set(result);
                }

                return;
            }

            _heldPut[incoming.Key] = new HeldRecord(incoming.Table, incoming.Uid, waitingFor, incoming.ToRecord(), held?.Via ?? _peer);
            _heldRemoved.Remove(incoming.Key);
            _origin.Remove(incoming.Key);
            return;
        }

        Set(result);
    }

    /// <summary>The general rule, with deletes (rule 5) and the parts of rules 3 and 6 that need both values.</summary>
    /// <param name="collect">False when only two copies of one record are put together, so no rule acts on them yet.</param>
    private MergeRecord Combine(MergeRecord? local, MergeRecord incoming, bool collect = true)
    {
        if (local is null)
        {
            return incoming.Clone();
        }

        var born = HlcStamp.Max(local.Born, incoming.Born)!;
        if (!local.Live && !incoming.Live)
        {
            var gone = local.Clone();
            gone.Born = born;
            gone.Gone = HlcStamp.Max(local.Gone, incoming.Gone);
            return gone;
        }

        if (!local.Live)
        {
            // A change stamped after the delete brings the row back, whole, as it was sent.
            if (HlcStamp.Compare(incoming.Hlc, local.Gone) > 0)
            {
                var back = incoming.Clone();
                back.Born = born;
                return back;
            }

            return local.Clone();
        }

        if (!incoming.Live)
        {
            if (HlcStamp.Compare(incoming.Gone, local.Hlc) > 0)
            {
                return new MergeRecord { Table = local.Table, Uid = local.Uid, Born = born, Gone = incoming.Gone };
            }

            return local.Clone();
        }

        var result = local.Clone();
        result.Born = born;
        MergeGroup? noteLoser = null;
        foreach (var (name, theirs) in incoming.Groups)
        {
            if (!local.Groups.TryGetValue(name, out var ours))
            {
                result.Groups[name] = theirs.Clone();
                continue;
            }

            var incomingNewer = HlcStamp.Compare(theirs.Stamp, ours.Stamp) > 0;
            if (collect && Concurrent(ours, theirs) && !JsonNode.DeepEquals(ours.Value, theirs.Value))
            {
                if (local.Table == "items" && name == "schedule")
                {
                    _rule3.Add((local.Key, ours, theirs));
                }
                else if (local.Table == "items" && name == "text" && IsNote(local, incoming)
                    && !JsonNode.DeepEquals(ours.Value["body"], theirs.Value["body"]))
                {
                    noteLoser = incomingNewer ? ours : theirs;
                }
            }

            result.Groups[name] = incomingNewer ? Overlay(ours, theirs) : ours.Clone();
        }

        if (noteLoser is not null)
        {
            CopyNote(result, noteLoser);
        }

        return result;
    }

    private static bool IsNote(MergeRecord local, MergeRecord incoming) =>
        (local.Text("kind") ?? incoming.Text("kind")) == "Note";

    /// <summary>The winning group, keeping this device's value for any field the sender doesn't have.</summary>
    private static MergeGroup Overlay(MergeGroup ours, MergeGroup theirs)
    {
        var value = ours.Value.DeepClone().AsObject();
        foreach (var (field, node) in theirs.Value)
        {
            value[field] = node?.DeepClone();
        }

        return new MergeGroup(theirs.Stamp, theirs.Base, value);
    }

    /// <summary>
    /// Neither change saw the other: different devices, and neither's base is the other's stamp or a later one by the
    /// device that made it.
    /// </summary>
    public static bool Concurrent(MergeGroup local, MergeGroup incoming) =>
        local.Stamp != incoming.Stamp
        && HlcStamp.DeviceOf(local.Stamp) != HlcStamp.DeviceOf(incoming.Stamp)
        && !Saw(incoming.Base, local.Stamp)
        && !Saw(local.Base, incoming.Stamp);

    /// <summary>
    /// Whether a change made over <paramref name="seen"/>, its base, knew of <paramref name="stamp"/>: the base is
    /// that stamp, or a later one by the same device. A device's own changes to a group follow one another, so its
    /// later one was made knowing of its earlier one, and a device that missed versions in between isn't told it has
    /// two edits made at once. The merge's own stamps name no device, so they don't count.
    /// </summary>
    private static bool Saw(string? seen, string stamp) =>
        seen is not null
        && (seen == stamp
            || (HlcStamp.DeviceOf(seen) == HlcStamp.DeviceOf(stamp) && HlcStamp.DeviceOf(seen) != HlcStamp.Derived && HlcStamp.Compare(seen, stamp) > 0));

    /// <summary>
    /// Rule 6: a note's text changed in two places keeps both. The newer stays; the other becomes a new note named for
    /// the device that wrote it, with a uid made from the losing stamp, so every device makes the same copy once.
    /// </summary>
    private void CopyNote(MergeRecord note, MergeGroup loser)
    {
        var uid = NoteCopyUid(note.Uid, loser.Stamp);
        var copy = new MergeRecord { Table = note.Table, Uid = uid, Born = loser.Stamp };
        foreach (var (name, group) in note.Groups)
        {
            copy.Groups[name] = new MergeGroup(loser.Stamp, null, (name == "text" ? loser.Value : group.Value).DeepClone().AsObject());
        }

        var title = copy.Groups["text"].Value["title"]?.GetValue<string>() ?? "";
        copy.Groups["text"].Value["title"] = $"{title} ({FromWhere(HlcStamp.DeviceOf(loser.Stamp))})";
        var existing = Get(copy.Table, copy.Uid);
        Set(existing is null ? copy : Combine(existing, copy));
    }

    private string FromWhere(string device) => _deviceKind(device) switch
    {
        "pc" => "from your PC",
        "phone" => "from your phone",
        "server" => "from your server",
        _ => "from another device",
    };

    /// <summary>
    /// The uid of a note's copy (crypto.json noteCopyUid): the first 16 bytes of SHA-256 over the length-prefixed
    /// "waypoint note copy v1", note uid and losing stamp, as a version 8 UUID.
    /// </summary>
    public static string NoteCopyUid(string noteUid, string losingStamp)
    {
        using var data = new MemoryStream();
        var length = new byte[4];
        foreach (var part in new[] { "waypoint note copy v1", noteUid, losingStamp })
        {
            var bytes = Encoding.UTF8.GetBytes(part);
            System.Buffers.Binary.BinaryPrimitives.WriteInt32BigEndian(length, bytes.Length);
            data.Write(length);
            data.Write(bytes);
        }

        var hash = SHA256.HashData(data.ToArray());
        hash[6] = (byte)((hash[6] & 0x0f) | 0x80);
        hash[8] = (byte)((hash[8] & 0x3f) | 0x80);
        var hex = Convert.ToHexString(hash, 0, 16).ToLowerInvariant();
        return $"{hex[..8]}-{hex[8..12]}-{hex[12..16]}-{hex[16..20]}-{hex[20..32]}";
    }

    /// <summary>The first parent this record points at that this device doesn't know, or null.</summary>
    private string? MissingParent(MergeRecord record, MergeRecord? local, HashSet<string> incomingKeys)
    {
        var table = Schema.Table(record.Table)!;
        foreach (var (_, field) in table.AllFields())
        {
            if (!field.IsReference || field.Name == "undoes" || !_profile.HasPlace(table, field, record))
            {
                continue;
            }

            if (record.Text(field.Name) is not { } target || (local is { Live: true } && local.Text(field.Name) == target))
            {
                continue;
            }

            var tables = field.TargetTables(name => FieldText(record, name)).ToList();
            if (tables.Count == 0)
            {
                continue;
            }

            var known = tables.Any(parent => incomingKeys.Contains(KeyOf(parent, target)) || Get(parent, target) is not null
                || _heldPut.ContainsKey(KeyOf(parent, target)));
            if (!known || tables.Any(parent => _keptWhole.Contains(KeyOf(parent, target))))
            {
                return target;
            }
        }

        return null;
    }

    /// <summary>History rows that close this occurrence and still stand: live, shown, and undone by no live row.</summary>
    private List<MergeRecord> CurrentCloses(string source, string item)
    {
        var closes = new List<MergeRecord>();
        foreach (var row in Where("item_history", "item", item).ToList())
        {
            if (FieldText(row, "source") == source && CloseActions.Contains(row.Text("action"))
                && !(row.Field("hidden") is JsonValue hidden && hidden.GetValue<bool>())
                && !Where("item_history", "undoes", row.Uid).Any())
            {
                closes.Add(row);
            }
        }

        return closes;
    }

    /// <summary>
    /// Rule 3: of two concurrent schedules, the one whose due date is the next due date of a current close of the
    /// item wins, whatever the stamps. If both or neither are, the newer stamp stays, as already chosen. One that only
    /// moved on by itself (SettleQuietly stamps its schedule before the Past it logged) doesn't beat a change someone
    /// made, but of two that both moved on, by Done or by themselves, the one further along stays.
    /// </summary>
    private void ResolveRule3()
    {
        foreach (var (key, ours, theirs) in _rule3)
        {
            if (_now.GetValueOrDefault(key) is not { Live: true } item)
            {
                continue;
            }

            var closes = CurrentCloses("Capture", item.Uid);
            var ourMove = MovedOn(ours, closes);
            var theirMove = MovedOn(theirs, closes);
            var wins = ourMove == Moved.No || theirMove == Moved.No || (ourMove == Moved.Finished && theirMove == Moved.Finished)
                ? (ourMove == Moved.Finished ? 1 : 0) - (theirMove == Moved.Finished ? 1 : 0)
                : string.CompareOrdinal(DueDate(ours), DueDate(theirs));
            if (wins == 0)
            {
                continue;
            }

            var result = item.Clone();
            result.Groups["schedule"] = wins > 0 ? ours.Clone() : Overlay(ours, theirs);
            Set(result);
        }
    }

    /// <summary>How a schedule came to its due date: a current close moved the item there, or none did.</summary>
    private enum Moved
    {
        No,
        ByItself,
        Finished,
    }

    private static string? DueDate(MergeGroup schedule) => schedule.Value["due_date"]?.GetValue<string>();

    private static Moved MovedOn(MergeGroup schedule, List<MergeRecord> closes)
    {
        var led = DueDate(schedule) is { } due ? closes.Where(close => close.Text("next_due_date") == due).ToList() : [];
        return led.Any(close => close.Text("action") != "Past" || HlcStamp.Compare(schedule.Stamp, close.Groups["entry"].Stamp) >= 0) ? Moved.Finished
            : led.Count > 0 ? Moved.ByItself
            : Moved.No;
    }

    /// <summary>
    /// Rule 4: two current closes of one occurrence are one close made twice. Done beats Past, a Past written on the
    /// day itself (Skip) beats one written after it, otherwise the newer entry stays. The others are deleted with the
    /// merge's own stamp.
    /// </summary>
    private void JoinCloses()
    {
        var items = _touched.Select(key => _now.GetValueOrDefault(key))
            .Where(row => row is { Live: true, Table: "item_history" } && CloseActions.Contains(row.Text("action")))
            .Select(row => (Source: FieldText(row!, "source") ?? "Capture", Item: row!.Text("item")))
            .Where(pair => pair.Item is not null)
            .Distinct()
            .ToList();
        foreach (var (source, item) in items)
        {
            foreach (var occurrence in CurrentCloses(source, item!).GroupBy(close => close.Text("due_date") ?? "").Where(group => group.Count() > 1))
            {
                var closes = occurrence.OrderBy(close => close.Uid, StringComparer.Ordinal).ToList();
                var stays = Answered(closes).Aggregate(Better);
                var stamp = HlcStamp.DerivedFrom(closes.SelectMany(close => close.Stamps()));
                foreach (var close in closes.Where(close => close != stays))
                {
                    Set(new MergeRecord { Table = close.Table, Uid = close.Uid, Born = close.Born, Gone = stamp });
                }
            }
        }
    }

    /// <summary>
    /// Of closes that are all Past, the ones written on their own day when only some were: that's Skip, the user's word
    /// on the day, and Past written after it only means the day went by with no answer. Otherwise all of them.
    /// </summary>
    private static List<MergeRecord> Answered(List<MergeRecord> closes)
    {
        if (closes.Any(close => close.Text("action") != "Past"))
        {
            return closes;
        }

        var said = closes.Where(OnItsDay).ToList();
        return said.Count > 0 && said.Count < closes.Count ? said : closes;
    }

    private static bool OnItsDay(MergeRecord close) =>
        close.Text("happened_at") is { Length: >= 10 } at && close.Text("due_date") is { } due && string.CompareOrdinal(at[..10], due) <= 0;

    private static MergeRecord Better(MergeRecord a, MergeRecord b)
    {
        var (actionA, actionB) = (a.Text("action"), b.Text("action"));
        if (actionA == "Done" && actionB == "Past")
        {
            return a;
        }

        if (actionB == "Done" && actionA == "Past")
        {
            return b;
        }

        var order = HlcStamp.Compare(a.Groups.GetValueOrDefault("entry")?.Stamp ?? a.Born, b.Groups.GetValueOrDefault("entry")?.Stamp ?? b.Born);
        return order > 0 || (order == 0 && string.CompareOrdinal(a.Uid, b.Uid) <= 0) ? a : b;
    }

    /// <summary>
    /// Rule 4's last part: a row that undoes a close the merge deleted as a duplicate is pointed at the close that
    /// stayed. That's the current close of the same item and due date; with more than one, the lowest uid.
    /// </summary>
    private void RepointUndoes()
    {
        var undoers = new List<MergeRecord>();
        foreach (var key in _touched.ToList())
        {
            if (_now.GetValueOrDefault(key) is not { Table: "item_history" } row)
            {
                continue;
            }

            if (row.Live && row.Text("undoes") is { } target)
            {
                undoers.Add(row);
            }
            else if (!row.Live && HlcStamp.DeviceOf(row.Gone!) == HlcStamp.Derived)
            {
                undoers.AddRange(Where("item_history", "undoes", row.Uid));
            }
        }

        foreach (var row in undoers.DistinctBy(row => row.Key).ToList())
        {
            var target = row.Text("undoes")!;
            if (Get("item_history", target) is not { Live: false } gone || HlcStamp.DeviceOf(gone.Gone!) != HlcStamp.Derived
                || row.Text("item") is not { } item)
            {
                continue;
            }

            var due = row.Text("due_date");
            var stays = CurrentCloses(FieldText(row, "source") ?? "Capture", item)
                .Where(close => close.Text("due_date") == due && close.Uid != row.Uid)
                .OrderBy(close => close.Uid, StringComparer.Ordinal)
                .FirstOrDefault();
            if (stays is null || row.Groups.GetValueOrDefault("entry") is not { } entry)
            {
                continue;
            }

            var stamp = HlcStamp.DerivedFrom(row.Stamps().Concat(gone.Stamps()).Concat(stays.Stamps()));
            var moved = row.Clone();
            var value = entry.Value.DeepClone().AsObject();
            value["undoes"] = stays.Uid;
            moved.Groups["entry"] = new MergeGroup(stamp, null, value);
            Set(moved);
        }
    }

    /// <summary>
    /// Rule 5: when a parent is deleted, its live children go too, each with the merge's own stamp, unless one is
    /// newer than the delete. Then the parent stays, every group stamped again with its base the delete, or, when
    /// this device no longer has the parent's values, the newer child waits in sync_held for it. A notes folder is only
    /// where things are filed: whatever is still in a deleted one comes out of it instead (TakeOutOf).
    /// </summary>
    private void CascadeDeletes()
    {
        var queue = new Queue<MergeRecord>(_now.Values.Where(record => record is { Live: false }).Cast<MergeRecord>()
            .OrderBy(record => Schema.Order(record.Table)).ThenBy(record => record.Uid, StringComparer.Ordinal));
        var seen = new HashSet<string>(StringComparer.Ordinal);
        while (queue.TryDequeue(out var parent))
        {
            if (!seen.Add(parent.Key) || _now.GetValueOrDefault(parent.Key) is not { Live: false } current)
            {
                continue;
            }

            var children = Children(current).ToList();
            if (children.Count == 0)
            {
                continue;
            }

            if (current.Table == NoteFolders)
            {
                TakeOutOf(current, children);
                continue;
            }

            var newer = children.Where(child => HlcStamp.Compare(child.Hlc, current.Gone) > 0).ToList();
            if (newer.Count > 0)
            {
                if (_before.GetValueOrDefault(current.Key) is { Live: true } values)
                {
                    var stamp = HlcStamp.DerivedFrom(values.Stamps().Append(current.Gone!).Concat(children.SelectMany(child => child.Stamps())));
                    var kept = values.Clone();
                    kept.Born = current.Born;
                    kept.Via = null;
                    foreach (var group in kept.Groups.Values)
                    {
                        group.Stamp = stamp;
                        group.Base = current.Gone;
                    }

                    Set(kept);
                    continue;
                }

                foreach (var child in newer.Where(child => _origin.ContainsKey(child.Key)))
                {
                    _heldPut[child.Key] = new HeldRecord(child.Table, child.Uid, current.Uid, _origin[child.Key].Record.ToRecord(), _origin[child.Key].Via);
                    _heldRemoved.Remove(child.Key);
                    _origin.Remove(child.Key);
                    _now[child.Key] = _before.GetValueOrDefault(child.Key)?.Clone();
                    _touched.Remove(child.Key);
                }

                children = children.Except(newer).ToList();
            }

            foreach (var child in children)
            {
                var stamp = HlcStamp.DerivedFrom(current.Stamps().Concat(child.Stamps()));
                var gone = new MergeRecord { Table = child.Table, Uid = child.Uid, Born = child.Born, Gone = stamp };
                Set(gone);
                queue.Enqueue(gone);
            }
        }
    }

    private const string NoteFolders = "note_folders";

    /// <summary>
    /// Deleting a notes folder keeps its notes, but the device that deleted it could only move out the ones it knew of.
    /// The rest go to Unfiled here, and a subfolder to the top, each with the merge's own stamp.
    /// </summary>
    private void TakeOutOf(MergeRecord folder, List<MergeRecord> children)
    {
        foreach (var child in children)
        {
            var name = child.Table == NoteFolders ? "parent" : "folder";
            var moved = child.Clone();
            var value = child.Groups[name].Value.DeepClone().AsObject();
            value[name] = null;
            moved.Groups[name] = new MergeGroup(HlcStamp.DerivedFrom(folder.Stamps().Concat(child.Stamps())), null, value);
            Set(moved);
        }
    }

    /// <summary>
    /// Rule 11: notes folders never end up inside each other. A move is checked where it's made, but two moves made
    /// apart can each be fine and together put each folder inside the other, where neither can be reached. The move
    /// made first is the one undone: of the folders in the ring, the one whose parent has the oldest stamp goes to the
    /// top, with the merge's own stamp, so every device that sees the ring makes the same change.
    /// </summary>
    private void BreakFolderLoops()
    {
        var folders = _now.Values.Where(record => record is { Live: true, Table: NoteFolders }).Select(record => record!.Uid)
            .OrderBy(uid => uid, StringComparer.Ordinal).ToList();
        foreach (var uid in folders)
        {
            while (FolderLoop(uid) is { } loop)
            {
                var first = loop.OrderBy(folder => folder.Groups["parent"].Stamp, StringComparer.Ordinal).ThenBy(folder => folder.Uid, StringComparer.Ordinal).First();
                var moved = first.Clone();
                var value = first.Groups["parent"].Value.DeepClone().AsObject();
                value["parent"] = null;
                moved.Groups["parent"] = new MergeGroup(HlcStamp.DerivedFrom(loop.Select(folder => folder.Groups["parent"].Stamp)), null, value);
                Set(moved);
            }
        }
    }

    /// <summary>The folders that are each inside the next and the last inside the first, reached by going up from <paramref name="uid"/>, or null.</summary>
    private List<MergeRecord>? FolderLoop(string uid)
    {
        var path = new List<MergeRecord>();
        var at = Get(NoteFolders, uid);
        while (at is { Live: true } && at.Groups.TryGetValue("parent", out var group) && group.Value["parent"]?.GetValue<string>() is { } parent)
        {
            var again = path.FindIndex(folder => folder.Uid == at.Uid);
            if (again >= 0)
            {
                return path.GetRange(again, path.Count - again);
            }

            path.Add(at);
            at = Get(NoteFolders, parent);
        }

        return null;
    }

    /// <summary>Live records that point at <paramref name="parent"/> through a reference other than undoes.</summary>
    private IEnumerable<MergeRecord> Children(MergeRecord parent)
    {
        var found = new Dictionary<string, MergeRecord>(StringComparer.Ordinal);
        foreach (var (table, field) in Schema.ReferencesTo(parent.Table))
        {
            if (field.Name == "undoes")
            {
                continue;
            }

            foreach (var child in Where(table.Name, field.Name, parent.Uid))
            {
                if (field.TargetTables(name => FieldText(child, name)).Contains(parent.Table) && _profile.Shows(child))
                {
                    found[child.Key] = child;
                }
            }
        }

        return found.Values.OrderBy(child => Schema.Order(child.Table)).ThenBy(child => child.Uid, StringComparer.Ordinal);
    }

    /// <summary>
    /// Rule 7: live records with the same key are one thing. They join group by group into the lowest uid; the others
    /// are deleted and whatever pointed at them moves, all with the merge's own stamp.
    /// </summary>
    private void JoinSameKeys()
    {
        foreach (var key in _touched.ToList())
        {
            if (_now.GetValueOrDefault(key) is not { Live: true } record || Schema.Table(record.Table) is not { Joins.Count: > 0 } table
                || JoinFor(table, record) is not { } join)
            {
                continue;
            }

            var first = record.Text(join.Key[0]);
            if (first is null)
            {
                continue;
            }

            var same = Where(table.Name, join.Key[0], first, join.NoCase)
                .Where(other => JoinFor(table, other) == join && join.Key.All(field => Equal(other.Text(field), record.Text(field), join.NoCase)
                    || (other.Text(field) is null && record.Text(field) is null)))
                .OrderBy(other => other.Uid, StringComparer.Ordinal)
                .ToList();
            if (same.Count < 2)
            {
                continue;
            }

            Join(table, same);
        }
    }

    /// <summary>
    /// Joins <paramref name="same"/>, lowest uid first, into that one: group by group the newer, except that a group
    /// the table's join_keeps prefers beats one it doesn't, stamped by the join. With join_near's also, the joined record
    /// keeps the other kind's key it took (or else the newest also a member has), stamped by the join. The others are
    /// deleted and whatever pointed at them moves, all with the merge's own stamp.
    /// </summary>
    private void Join(SyncTableSpec table, List<MergeRecord> same)
    {
        var stays = same[0];
        var others = same.Skip(1).ToList();
        var children = others.SelectMany(Children).Concat(Children(stays)).DistinctBy(child => child.Key).ToList();
        var stamp = HlcStamp.DerivedFrom(same.SelectMany(member => member.Stamps()).Concat(children.SelectMany(child => child.Stamps())));

        var joined = stays.Clone();
        foreach (var member in others)
        {
            foreach (var (name, group) in member.Groups)
            {
                if (!joined.Groups.TryGetValue(name, out var ours) || HlcStamp.Compare(group.Stamp, ours.Stamp) > 0)
                {
                    joined.Groups[name] = group.Clone();
                }
            }
        }

        // An answered copy beats one still waiting, whichever is newer, and keeps the join's stamp so it stays.
        if (table.JoinKeeps is { } keeps && joined.Groups.TryGetValue(keeps.Group, out var newest) && Kept(newest) is false)
        {
            var kept = same.Select(member => member.Groups.GetValueOrDefault(keeps.Group)).OfType<MergeGroup>().Where(group => Kept(group) is true)
                .OrderByDescending(group => group.Stamp, StringComparer.Ordinal).FirstOrDefault();
            if (kept is not null)
            {
                joined.Groups[keeps.Group] = new MergeGroup(stamp, null, kept.Value.DeepClone().AsObject());
            }
        }

        // A join of both kinds keeps the other read's key, so it never takes a second like payment as that read.
        if (table.NearJoin is { Also: { } also } near && table.FindField(near.ApartField) is { } apart
            && joined.Groups.TryGetValue(apart.Group.Name, out var keyGroup))
        {
            var keptKind = ApartKind(near, keyGroup.Value[near.ApartField] is JsonValue keptValue && keptValue.TryGetValue<string>(out var kept) ? kept : null);
            var took = same.Select(member => member.Text(near.ApartField)).FirstOrDefault(read => ApartKind(near, read) is { } kind && kind != keptKind)
                ?? same.Select(member => member.Groups.GetValueOrDefault(apart.Group.Name)).OfType<MergeGroup>()
                    .Where(group => AlsoOf(group, also) is not null).OrderByDescending(group => group.Stamp, StringComparer.Ordinal).Select(group => AlsoOf(group, also)).FirstOrDefault();
            if (took is not null && took != AlsoOf(keyGroup, also))
            {
                var value = keyGroup.Value.DeepClone().AsObject();
                value[also] = took;
                joined.Groups[apart.Group.Name] = new MergeGroup(stamp, null, value);
            }
        }

        bool? Kept(MergeGroup group) =>
            group.Value[table.JoinKeeps!.Field] is JsonValue value && value.TryGetValue<string>(out var text) ? text != table.JoinKeeps.Over : null;

        Set(joined);
        foreach (var member in others)
        {
            foreach (var child in Children(member))
            {
                var moved = child.Clone();
                foreach (var (_, field) in Schema.Table(child.Table)!.AllFields().Where(pair => pair.Field.Refs.Contains(table.Name)))
                {
                    foreach (var (name, group) in moved.Groups)
                    {
                        if (group.Value[field.Name]?.GetValue<string>() == member.Uid)
                        {
                            var value = group.Value.DeepClone().AsObject();
                            value[field.Name] = stays.Uid;
                            moved.Groups[name] = new MergeGroup(stamp, null, value);
                        }
                    }
                }

                Set(moved);
            }

            Set(new MergeRecord { Table = member.Table, Uid = member.Uid, Born = member.Born, Gone = stamp });
        }
    }

    /// <summary>
    /// Rule 7's near join (join_near). First, a record whose key is exactly one other record's also (the other read it
    /// took) joins that one: the same money read again. Then two live records a read saw a day or two apart join when
    /// each is the other's only such record, among those with no also, since one with an also has its other read and a
    /// like record near it is another payment. Pairs are found before any joins, so the order records are looked at in
    /// never matters.
    /// </summary>
    private void JoinNear()
    {
        var pairs = new List<(SyncTableSpec Table, MergeRecord A, MergeRecord B)>();
        bool Paired(MergeRecord record) => pairs.Any(pair => pair.A.Key == record.Key || pair.B.Key == record.Key);
        var nearRecords = _touched.ToList()
            .Select(key => _now.GetValueOrDefault(key))
            .OfType<MergeRecord>()
            .Where(record => record.Live && Schema.Table(record.Table) is { NearJoin: { } near } && NearKind(near, record) is not null)
            .ToList();

        // Also pairs by the uid of the one that took the read, as the phone looks at them, so a chain is never order's.
        var alsoPairs = nearRecords
            .Select(record => (Table: Schema.Table(record.Table)!, Pair: AlsoPartner(Schema.Table(record.Table)!, Schema.Table(record.Table)!.NearJoin!, record)))
            .Where(found => found.Pair is not null)
            .Select(found => (found.Table, found.Pair!.Value.Took, found.Pair!.Value.Read))
            .DistinctBy(found => (found.Took.Key, found.Read.Key))
            .OrderBy(found => found.Took.Uid, StringComparer.Ordinal)
            .ToList();
        foreach (var (table, took, read) in alsoPairs)
        {
            if (!Paired(took) && !Paired(read))
            {
                pairs.Add((table, took, read));
            }
        }

        var alsoPaired = pairs.SelectMany(pair => new[] { pair.A.Key, pair.B.Key }).ToHashSet(StringComparer.Ordinal);
        bool InAlsoPair(MergeRecord record) => alsoPaired.Contains(record.Key);
        foreach (var record in nearRecords)
        {
            var table = Schema.Table(record.Table)!;
            var near = table.NearJoin!;
            if (!Open(near, record) || InAlsoPair(record))
            {
                continue;
            }

            if (NearOnly(table, near, record, InAlsoPair) is { } other && NearOnly(table, near, other, InAlsoPair)?.Key == record.Key && !Paired(record))
            {
                pairs.Add((table, record, other));
            }
        }

        foreach (var (table, a, b) in pairs)
        {
            Join(table, new[] { a, b }.OrderBy(member => member.Uid, StringComparer.Ordinal).ToList());
        }
    }

    /// <summary>
    /// The pair <paramref name="record"/> is in by join_near's also, or null: the one record whose also is a key and the
    /// one record with that key, when each is the only such.
    /// </summary>
    private (MergeRecord Took, MergeRecord Read)? AlsoPartner(SyncTableSpec table, SyncNearJoinSpec near, MergeRecord record)
    {
        if (near.Also is not { } also)
        {
            return null;
        }

        (MergeRecord, MergeRecord)? Pair(string read)
        {
            foreach (var uid in _source.Find(table.Name, also, read, false).Concat(_source.Find(table.Name, near.ApartField, read, false)))
            {
                Get(table.Name, uid);
            }

            var live = _now.Values.OfType<MergeRecord>().Where(other => other.Live && other.Table == table.Name && NearKind(near, other) is not null).ToList();
            var took = live.Where(other => other.Text(also) == read).Take(2).ToList();
            var reads = live.Where(other => other.Text(near.ApartField) == read).Take(2).ToList();
            return took.Count == 1 && reads.Count == 1 && took[0].Key != reads[0].Key ? (took[0], reads[0]) : null;
        }

        return (record.Text(also) is { } mine ? Pair(mine) : null) ?? (record.Text(near.ApartField) is { } key ? Pair(key) : null);
    }

    /// <summary>A record join_near's only-candidate test can join: one with no also, which hasn't its other read yet.</summary>
    private static bool Open(SyncNearJoinSpec near, MergeRecord record) => near.Also is null || record.Text(near.Also) is null;

    /// <summary>The also field's text in a group, or null.</summary>
    private static string? AlsoOf(MergeGroup group, string also) =>
        group.Value[also] is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;

    /// <summary>Which of join_near's kinds a key is, or null.</summary>
    private static string? ApartKind(SyncNearJoinSpec near, string? key) =>
        key is null ? null : near.ApartKinds.FirstOrDefault(kind => key.StartsWith(kind, StringComparison.Ordinal));

    /// <summary>
    /// The only record <paramref name="record"/> could be by join_near, or null when there's none or more than one.
    /// Records with an also, or already in an also pair, are never one.
    /// </summary>
    private MergeRecord? NearOnly(SyncTableSpec table, SyncNearJoinSpec near, MergeRecord record, Func<MergeRecord, bool> paired)
    {
        var kind = NearKind(near, record);
        if (kind is null || !DateOnly.TryParseExact(record.Text(near.Day), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var day))
        {
            return null;
        }

        foreach (var uid in _source.Find(table.Name, near.Same[0], FieldString(record, near.Same[0]) ?? "", false))
        {
            Get(table.Name, uid);
        }

        var found = _now.Values.OfType<MergeRecord>()
            .Where(other => other.Live && other.Table == table.Name)
            .Where(other => other.Key != record.Key && Open(near, other) && !paired(other) && NearKind(near, other) is { } theirs && theirs != kind
                && near.Same.All(field => FieldString(other, field) is { } value && value == FieldString(record, field))
                && DateOnly.TryParseExact(other.Text(near.Day), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var otherDay)
                && Math.Abs(otherDay.DayNumber - day.DayNumber) is var apart && apart >= 1 && apart <= near.Days)
            .Take(2)
            .ToList();
        return found.Count == 1 ? found[0] : null;
    }

    /// <summary>Which of join_near's kinds a record is, or null when it can't join that way.</summary>
    private static string? NearKind(SyncNearJoinSpec near, MergeRecord record) =>
        record.Text(near.PrefixField) is { } start && start.StartsWith(near.Prefix, StringComparison.Ordinal) && record.Text(near.ApartField) is { } apart
            ? near.ApartKinds.FirstOrDefault(kind => apart.StartsWith(kind, StringComparison.Ordinal))
            : null;

    /// <summary>A field's value as text, a number's too, or null.</summary>
    private static string? FieldString(MergeRecord record, string name) =>
        record.Field(name) is JsonValue value ? value.ToJsonString().Trim('"') : null;

    private static SyncJoinSpec? JoinFor(SyncTableSpec table, MergeRecord record) =>
        table.Joins.FirstOrDefault(join => join.When.All(pair => record.Text(pair.Key) is { } value && pair.Value.Contains(value)));

    private MergeOutcome Finish(HlcClock clock, int merged)
    {
        var sendBack = new List<string>();
        var written = new List<string>();

        var takenIn = new HashSet<string>(StringComparer.Ordinal);
        foreach (var (key, after) in _now)
        {
            if (after is null)
            {
                continue;
            }

            var before = _before.GetValueOrDefault(key);
            var changed = !after.SameAs(before);
            var origin = _origin.TryGetValue(key, out var sent) ? sent : default;
            if (origin.Record is not null && after.SameAs(origin.Record))
            {
                after.Via = origin.Via;
            }
            else if (changed)
            {
                after.Via = null;
            }
            else
            {
                after.Via = before?.Via;
            }

            if ((origin.Record is not null || changed) && !after.SameAs(origin.Record))
            {
                sendBack.Add(key);
            }

            if (RowChanged(before, after))
            {
                written.Add(key);
            }

            // A record this device can't show is kept whole in sync_held, and passed on from there. One kept whole
            // because an older version couldn't show it goes from sync_held once this one can.
            if (Shown(after))
            {
                if (((before is not null && !_profile.Shows(before)) || _heldWhole.ContainsKey(key)) && !_heldPut.ContainsKey(key))
                {
                    _heldRemoved.Add(key);
                    if (after.Live && _heldWhole.ContainsKey(key))
                    {
                        takenIn.Add(key);
                    }
                }
            }
            else if (!after.Live && Schema.Table(after.Table) is null)
            {
                // Deleted, and of a table this version doesn't know: only the delete is kept, in the change log.
                if (_heldWhole.ContainsKey(key))
                {
                    _heldRemoved.Add(key);
                }
            }
            else if (changed || origin.Record is not null)
            {
                _heldPut[key] = new HeldRecord(after.Table, after.Uid, null, after.ToRecord());
                _heldRemoved.Remove(key);
            }
        }

        sendBack.Sort(StringComparer.Ordinal);
        written.Sort(StringComparer.Ordinal);
        return new MergeOutcome
        {
            Clock = clock,
            Before = new Dictionary<string, MergeRecord?>(_before, StringComparer.Ordinal),
            After = new Dictionary<string, MergeRecord?>(_now, StringComparer.Ordinal),
            HeldPut = new Dictionary<string, HeldRecord>(_heldPut, StringComparer.Ordinal),
            HeldRemoved = new HashSet<string>(_heldRemoved.Where(key => !_heldPut.ContainsKey(key)), StringComparer.Ordinal),
            SendBack = sendBack,
            Written = written,
            Merged = merged,
            TakenIn = takenIn,
            Skipped = _skipped,
        };
    }

    /// <summary>Whether a row in the device's own tables went in, came out, or changed a value it has a place for.</summary>
    private bool RowChanged(MergeRecord? before, MergeRecord after)
    {
        // One kept whole until now had no row, whatever this version can show.
        var had = before is { Live: true } && _profile.Shows(before) && !_heldWhole.ContainsKey(after.Key);
        var has = after.Live && Shown(after);
        if (had != has)
        {
            return true;
        }

        if (!has)
        {
            return false;
        }

        var table = Schema.Table(after.Table)!;
        foreach (var (group, field) in table.AllFields())
        {
            if (!_profile.HasPlace(table, field, after))
            {
                continue;
            }

            var ours = before!.Groups.GetValueOrDefault(group.Name)?.Value;
            var theirs = after.Groups.GetValueOrDefault(group.Name)?.Value;
            if (ours is null || theirs is null)
            {
                continue;
            }

            if (ours.ContainsKey(field.Name) && theirs.ContainsKey(field.Name) && !JsonNode.DeepEquals(ours[field.Name], theirs[field.Name]))
            {
                return true;
            }
        }

        return false;
    }
}
