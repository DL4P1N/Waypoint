using System.Text.Json.Nodes;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// A device's records held in memory: the pure model the merge vectors run on, for either side. The PC's real store
/// answers the same questions from its database.
/// </summary>
internal sealed class MemoryMergeSource(IEnumerable<MergeRecord> records, IEnumerable<HeldRecord> held) : IMergeSource
{
    private readonly Dictionary<string, MergeRecord> _records = records.ToDictionary(record => record.Key, StringComparer.Ordinal);
    private readonly List<HeldRecord> _held = held.ToList();

    public MergeRecord? Get(string table, string uid) => _records.GetValueOrDefault(SyncMerger.KeyOf(table, uid))?.Clone();

    public IEnumerable<string> Find(string table, string field, string value, bool noCase) =>
        _records.Values.Where(record => record.Table == table).Select(record => record.Uid).ToList();

    public IReadOnlyList<HeldRecord> Held() => _held;

    /// <summary>Every record after the outcome is applied, sorted by table then uid.</summary>
    public IReadOnlyList<MergeRecord> After(MergeOutcome outcome)
    {
        var all = new Dictionary<string, MergeRecord>(_records, StringComparer.Ordinal);
        foreach (var (key, record) in outcome.After)
        {
            if (record is not null)
            {
                all[key] = record;
            }
        }

        return all.Values.OrderBy(record => record.Table, StringComparer.Ordinal).ThenBy(record => record.Uid, StringComparer.Ordinal).ToList();
    }

    public IReadOnlyList<HeldRecord> HeldAfter(MergeOutcome outcome)
    {
        var all = _held.ToDictionary(held => held.Key, StringComparer.Ordinal);
        foreach (var key in outcome.HeldRemoved)
        {
            all.Remove(key);
        }

        foreach (var (key, held) in outcome.HeldPut)
        {
            all[key] = held;
        }

        return all.Values.OrderBy(held => held.Table, StringComparer.Ordinal).ThenBy(held => held.Uid, StringComparer.Ordinal).ToList();
    }

    public static MergeRecord Read(JsonNode node) =>
        MergeRecord.From(SyncJson.FromJson(node.AsObject()), node["via"]?.GetValue<string>());

    public static HeldRecord ReadHeld(JsonNode node) =>
        new(node["t"]!.GetValue<string>(), node["u"]!.GetValue<string>(), node["waiting_for"]?.GetValue<string>(), SyncJson.FromJson(node["record"]!.AsObject()));

    public static JsonObject Write(MergeRecord record)
    {
        var json = SyncJson.ToJson(record.ToRecord());
        json["via"] = record.Via;
        return json;
    }

    public static JsonObject WriteHeld(HeldRecord held) => new()
    {
        ["t"] = held.Table,
        ["u"] = held.Uid,
        ["waiting_for"] = held.WaitingFor,
        ["record"] = SyncJson.ToJson(held.Record),
    };
}
