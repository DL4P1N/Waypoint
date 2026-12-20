using System.Reflection;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Sync;

/// <summary>Where one side keeps a field: a column, nowhere (it holds the value), an embedded child, or a special form.</summary>
public enum SyncPlaceKind
{
    /// <summary>A column of the table's own row.</summary>
    Column,

    /// <summary>No column: the value is kept in sync_fields.held and sent on unchanged.</summary>
    Held,

    /// <summary>Rows of an embedded child table (reminders, calendar_reminders, waiting_on).</summary>
    Embedded,

    /// <summary>A text column holding item:&lt;id&gt; or feed:&lt;id&gt;, sent as the uid it names.</summary>
    TextRef,

    /// <summary>The item's capture's created_at, through capture_id.</summary>
    CaptureCreated,

    /// <summary>
    /// The budget account a purchase was read from: its capture's text after <see cref="Budget.SpendingRow.ImportedPrefix"/>,
    /// through capture_id, or null when the text doesn't start with it.
    /// </summary>
    CaptureAccount,
}

/// <summary>Where a field lives on one side.</summary>
public sealed record SyncPlace(SyncPlaceKind Kind, string? Column = null)
{
    public bool HasPlace => Kind != SyncPlaceKind.Held;
}

/// <summary>One field of a group, as sync/schema.json lists it.</summary>
public sealed class SyncFieldSpec
{
    public required string Name { get; init; }
    public required string Type { get; init; }
    public bool Required { get; init; }
    public JsonNode? Default { get; init; }
    public bool HasDefault { get; init; }
    public required SyncPlace Pc { get; init; }
    public required SyncPlace Android { get; init; }

    /// <summary>The embedded child this field is kept in, if any.</summary>
    public string? Embedded { get; init; }

    /// <summary>The tables a uid field can point into, in the order they're tried.</summary>
    public IReadOnlyList<string> Refs { get; init; } = [];

    /// <summary>For item_history's item: the field that picks the table, and which value picks which.</summary>
    public string? RefByField { get; init; }
    public IReadOnlyDictionary<string, string> RefBy { get; init; } = new Dictionary<string, string>();

    public bool IsReference => Refs.Count > 0 || RefByField is not null;

    public SyncPlace On(string side) => side == SyncSides.Pc ? Pc : Android;

    /// <summary>The table a reference points into for a record whose fields read <paramref name="fieldValue"/>.</summary>
    public IEnumerable<string> TargetTables(Func<string, string?> fieldValue)
    {
        if (RefByField is { } by)
        {
            return fieldValue(by) is { } picked && RefBy.TryGetValue(picked, out var table) ? [table] : [];
        }

        return Refs;
    }
}

public static class SyncSides
{
    public const string Pc = "pc";
    public const string Android = "android";
}

/// <summary>A set of fields that merge as one unit, with one stamp.</summary>
public sealed class SyncGroupSpec
{
    public required string Name { get; init; }
    public required IReadOnlyList<SyncFieldSpec> Fields { get; init; }
    public int Phase { get; init; }
    public string? Writer { get; init; }
}

/// <summary>A child table that travels inside its parent's group as one list (or one object).</summary>
public sealed class SyncEmbeddedSpec
{
    public required string Name { get; init; }
    public required string Field { get; init; }
    public string? PcParentKey { get; init; }
    public string? AndroidParentKey { get; init; }
    public bool Single { get; init; }
    public required IReadOnlyList<SyncFieldSpec> Element { get; init; }
}

/// <summary>Same key, same thing (2.7 rule 7): records whose key fields agree join into the lowest uid.</summary>
public sealed class SyncJoinSpec
{
    /// <summary>The field values a record needs for this join, any one of the listed values for each field.</summary>
    public IReadOnlyDictionary<string, IReadOnlyList<string>> When { get; init; } = new Dictionary<string, IReadOnlyList<string>>();
    public required IReadOnlyList<string> Key { get; init; }
    public bool NoCase { get; init; }
}

/// <summary>
/// Near enough, same thing (2.7 rule 7, 2026-12-13): two records that one read sees a day or two apart from another,
/// such as the same bank row read from a checking file on one device and from bank sync on the other, with the
/// posting date on one and the transaction date on the other. Both records' <see cref="PrefixField"/> starts with
/// <see cref="Prefix"/>, their <see cref="Same"/> fields agree, their <see cref="Day"/> dates are 1 to
/// <see cref="Days"/> days apart, and their <see cref="ApartField"/> starts with a different one of
/// <see cref="ApartKinds"/> (two reads of one kind never see one thing twice). They join only when each is the
/// other's only such record, so two like payments a day apart are never guessed at.
/// </summary>
public sealed class SyncNearJoinSpec
{
    public required string PrefixField { get; init; }
    public required string Prefix { get; init; }
    public required IReadOnlyList<string> Same { get; init; }
    public required string Day { get; init; }
    public required int Days { get; init; }
    public required string ApartField { get; init; }
    public required IReadOnlyList<string> ApartKinds { get; init; }

    /// <summary>
    /// The field, in <see cref="ApartField"/>'s group, that keeps the other kind's key a record took (2026-12-13), or
    /// null. A join of both kinds sets it; a record with one never joins by the only-candidate test, and one whose
    /// key is exactly one other record's joins it.
    /// </summary>
    public string? Also { get; init; }
}

/// <summary>
/// In a join, a group whose <see cref="Field"/> isn't <see cref="Over"/> beats one whose field is, whatever their
/// stamps, and is stamped by the join so it stays: an answered copy beats one still waiting.
/// </summary>
public sealed class SyncJoinKeepsSpec
{
    public required string Group { get; init; }
    public required string Field { get; init; }
    public required string Over { get; init; }
}

/// <summary>One synced table, in merge order.</summary>
public sealed class SyncTableSpec
{
    public required string Name { get; init; }
    public int Phase { get; init; }
    public string? Pc { get; init; }
    public string? Android { get; init; }
    public required IReadOnlyList<SyncGroupSpec> Groups { get; init; }
    public IReadOnlyList<SyncEmbeddedSpec> Embedded { get; init; } = [];
    public IReadOnlyList<SyncJoinSpec> Joins { get; init; } = [];
    public SyncNearJoinSpec? NearJoin { get; init; }
    public SyncJoinKeepsSpec? JoinKeeps { get; init; }

    /// <summary>The PC's uid column, or null when the uid is made from another column (preferences).</summary>
    public string? PcUidColumn { get; init; } = "uid";

    /// <summary>For preferences: the column the uid is made from, as pref:&lt;key&gt;.</summary>
    public string? PcUidFrom { get; init; }

    /// <summary>Preferences: the only keys that sync, out or in (see <see cref="SyncSchema.Syncs"/>).</summary>
    public IReadOnlyList<string> OnlyKeys { get; init; } = [];

    /// <summary>Kinds (items) or sources (item_history) the phone shows; any other is held whole there.</summary>
    public string? AndroidWhenField { get; init; }
    public IReadOnlyList<string> AndroidWhen { get; init; } = [];

    /// <summary>Items kind Note go to the phone's notes table, which has these wire fields as columns.</summary>
    public IReadOnlyDictionary<string, IReadOnlySet<string>> AndroidRoutes { get; init; } = new Dictionary<string, IReadOnlySet<string>>();

    public SyncGroupSpec? Group(string name) => Groups.FirstOrDefault(group => group.Name == name);

    public IEnumerable<(SyncGroupSpec Group, SyncFieldSpec Field)> AllFields() =>
        Groups.SelectMany(group => group.Fields.Select(field => (group, field)));

    public (SyncGroupSpec Group, SyncFieldSpec Field)? FindField(string name) =>
        AllFields().Where(pair => pair.Field.Name == name).Select(pair => ((SyncGroupSpec, SyncFieldSpec)?)pair).FirstOrDefault();
}

/// <summary>
/// sync/schema.json, the contract both apps read, built into Waypoint.Core so the PC always runs against the same file
/// the phone does.
/// </summary>
public sealed class SyncSchema
{
    private static readonly Lazy<SyncSchema> SharedSchema = new(() =>
    {
        using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream("Waypoint.Sync.schema.json")
            ?? throw new InvalidOperationException("sync/schema.json isn't built into Waypoint.Core.");
        return Parse(JsonNode.Parse(stream)!.AsObject());
    });

    public static SyncSchema Shared => SharedSchema.Value;

    public int Version { get; private init; }
    public int Protocol { get; private init; }
    public required IReadOnlyList<SyncTableSpec> Tables { get; init; }
    public required IReadOnlyList<string> PcKinds { get; init; }
    public required IReadOnlyList<string> AndroidKinds { get; init; }

    public SyncTableSpec? Table(string name) => Tables.FirstOrDefault(table => table.Name == name);

    /// <summary>
    /// Whether the record <paramref name="table"/>/<paramref name="uid"/> is one that syncs, as far as its table's
    /// only_keys says: a preference syncs only when its uid is pref:&lt;key&gt; for a listed key. Any other is this
    /// device's own, so it's never sent, and never taken from another device (docs/design/sync-design.md 1.8).
    /// </summary>
    public bool Syncs(string table, string uid) =>
        Table(table) is not { OnlyKeys.Count: > 0 } spec
        || (uid.StartsWith(PreferenceUid, StringComparison.Ordinal) && spec.OnlyKeys.Contains(uid[PreferenceUid.Length..], StringComparer.Ordinal));

    /// <summary>The start of a preference's uid, before its key.</summary>
    private const string PreferenceUid = "pref:";

    /// <summary>The table's place in merge order: parents first.</summary>
    public int Order(string table)
    {
        for (var i = 0; i < Tables.Count; i++)
        {
            if (Tables[i].Name == table)
            {
                return i;
            }
        }

        return Tables.Count;
    }

    /// <summary>Every (table, field) whose uid can point into <paramref name="parent"/>.</summary>
    public IEnumerable<(SyncTableSpec Table, SyncFieldSpec Field)> ReferencesTo(string parent) =>
        Tables.SelectMany(table => table.AllFields()
            .Where(pair => pair.Field.Refs.Contains(parent) || pair.Field.RefBy.Values.Contains(parent))
            .Select(pair => (table, pair.Field)));

    public static SyncSchema Parse(JsonObject json)
    {
        var tables = json["tables"]!.AsArray().Select(node => ParseTable(node!.AsObject())).ToList();
        var kinds = json["kinds"]!.AsObject();
        return new SyncSchema
        {
            Version = json["schema"]!.GetValue<int>(),
            Protocol = json["protocol"]?.GetValue<int>() ?? 1,
            Tables = tables,
            PcKinds = kinds["pc"]!.AsArray().Select(k => k!.GetValue<string>()).ToList(),
            AndroidKinds = kinds["android"]!.AsArray().Select(k => k!.GetValue<string>()).ToList(),
        };
    }

    private static SyncTableSpec ParseTable(JsonObject json)
    {
        var name = json["name"]!.GetValue<string>();
        var groups = json["groups"]!.AsArray()
            .Select(node => node!.AsObject())
            .Select(group => new SyncGroupSpec
            {
                Name = group["name"]!.GetValue<string>(),
                Phase = group["phase"]?.GetValue<int>() ?? json["phase"]!.GetValue<int>(),
                Writer = group["writer"]?.GetValue<string>(),
                Fields = group["fields"]!.AsArray().Select(field => ParseField(field!.AsObject())).ToList(),
            })
            .ToList();
        var embedded = (json["embedded"]?.AsArray() ?? [])
            .Select(node => node!.AsObject())
            .Select(child => new SyncEmbeddedSpec
            {
                Name = child["name"]!.GetValue<string>(),
                Field = child["field"]!.GetValue<string>(),
                PcParentKey = child["parent_key"]?["pc"]?.GetValue<string>(),
                AndroidParentKey = child["parent_key"]?["android"]?.GetValue<string>(),
                Single = child["single"]?.GetValue<bool>() ?? false,
                Element = child["element"]!.AsArray().Select(field => ParseField(field!.AsObject())).ToList(),
            })
            .ToList();
        var joins = (json["join"]?.AsArray() ?? [])
            .Select(node => node!.AsObject())
            .Select(join => new SyncJoinSpec
            {
                When = (join["when"]?.AsObject() ?? []).ToDictionary(pair => pair.Key, pair => pair.Value is JsonArray values
                    ? (IReadOnlyList<string>)values.Select(value => value!.GetValue<string>()).ToList()
                    : [pair.Value!.GetValue<string>()]),
                Key = join["key"]!.AsArray().Select(key => key!.GetValue<string>()).ToList(),
                NoCase = join["nocase"]?.GetValue<bool>() ?? false,
            })
            .ToList();

        string? uidColumn = "uid";
        string? uidFrom = null;
        if (json["uid"]?["pc"] is JsonValue column)
        {
            uidColumn = column.GetValue<string>();
        }
        else if (json["uid"]?["pc"] is JsonObject made)
        {
            uidColumn = null;
            uidFrom = made["from"]!.GetValue<string>();
        }

        string? whenField = null;
        var when = new List<string>();
        if (json["android_when"] is JsonObject androidWhen && androidWhen.Count > 0)
        {
            var pair = androidWhen.First();
            whenField = pair.Key;
            when.AddRange(pair.Value!.AsArray().Select(value => value!.GetValue<string>()));
        }

        var routes = new Dictionary<string, IReadOnlySet<string>>();
        foreach (var route in json["android_routes"]?.AsArray() ?? [])
        {
            var columns = route!["columns"]!.AsObject().Select(pair => pair.Key).ToHashSet(StringComparer.Ordinal);
            foreach (var kind in route["when"]!["kind"]!.AsArray())
            {
                routes[kind!.GetValue<string>()] = columns;
            }
        }

        return new SyncTableSpec
        {
            Name = name,
            Phase = json["phase"]!.GetValue<int>(),
            Pc = json["pc"]?.GetValue<string>(),
            Android = json["android"]?.GetValue<string>(),
            Groups = groups,
            Embedded = embedded,
            Joins = joins,
            NearJoin = json["join_near"] is JsonObject near
                ? new SyncNearJoinSpec
                {
                    PrefixField = near["prefix"]!["field"]!.GetValue<string>(),
                    Prefix = near["prefix"]!["value"]!.GetValue<string>(),
                    Same = near["same"]!.AsArray().Select(field => field!.GetValue<string>()).ToList(),
                    Day = near["day"]!.GetValue<string>(),
                    Days = near["days"]!.GetValue<int>(),
                    ApartField = near["apart"]!["field"]!.GetValue<string>(),
                    ApartKinds = near["apart"]!["kinds"]!.AsArray().Select(kind => kind!.GetValue<string>()).ToList(),
                    Also = near["also"]?.GetValue<string>(),
                }
                : null,
            JoinKeeps = json["join_keeps"] is JsonObject keeps
                ? new SyncJoinKeepsSpec
                {
                    Group = keeps["group"]!.GetValue<string>(),
                    Field = keeps["field"]!.GetValue<string>(),
                    Over = keeps["over"]!.GetValue<string>(),
                }
                : null,
            PcUidColumn = uidColumn,
            PcUidFrom = uidFrom,
            OnlyKeys = (json["only_keys"]?.AsArray() ?? []).Select(key => key!.GetValue<string>()).ToList(),
            AndroidWhenField = whenField,
            AndroidWhen = when,
            AndroidRoutes = routes,
        };
    }

    private static SyncFieldSpec ParseField(JsonObject json)
    {
        var name = json["name"]!.GetValue<string>();
        var embedded = json["embedded"]?.GetValue<string>();
        var refs = json["ref"] switch
        {
            JsonValue one => [one.GetValue<string>()],
            JsonArray many => many.Select(table => table!.GetValue<string>()).ToList(),
            _ => new List<string>(),
        };
        var refBy = json["ref_by"]?.AsObject();
        return new SyncFieldSpec
        {
            Name = name,
            Type = json["type"]!.GetValue<string>(),
            Required = json["required"]?.GetValue<bool>() ?? false,
            HasDefault = json.ContainsKey("default"),
            Default = json["default"]?.DeepClone(),
            Pc = Place(json, "pc", name, embedded),
            Android = Place(json, "android", name, embedded),
            Embedded = embedded,
            Refs = refs,
            RefByField = refBy?["field"]?.GetValue<string>(),
            RefBy = refBy?["tables"]?.AsObject().ToDictionary(pair => pair.Key, pair => pair.Value!.GetValue<string>()) ?? new Dictionary<string, string>(),
        };
    }

    private static SyncPlace Place(JsonObject json, string side, string name, string? embedded)
    {
        if (embedded is not null)
        {
            return new SyncPlace(SyncPlaceKind.Embedded, embedded);
        }

        if (!json.ContainsKey(side))
        {
            return new SyncPlace(SyncPlaceKind.Column, name);
        }

        return json[side] switch
        {
            null => new SyncPlace(SyncPlaceKind.Held),
            JsonValue column => new SyncPlace(SyncPlaceKind.Column, column.GetValue<string>()),
            JsonObject spec when spec["column"] is JsonValue column => new SyncPlace(SyncPlaceKind.TextRef, column.GetValue<string>()),
            JsonObject spec when spec["via"] is JsonValue via && spec["from"]?.GetValue<string>() == "captures.text" =>
                new SyncPlace(SyncPlaceKind.CaptureAccount, via.GetValue<string>()),
            JsonObject spec when spec["via"] is JsonValue via && spec["from"]?.GetValue<string>() == "captures.created_at" =>
                new SyncPlace(SyncPlaceKind.CaptureCreated, via.GetValue<string>()),
            _ => new SyncPlace(SyncPlaceKind.Held),
        };
    }
}
