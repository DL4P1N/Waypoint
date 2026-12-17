using System.Text.Json.Nodes;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// One device in the group (docs/design/sync-design.md 2.3): its id, name, kind (pc, phone or server), the verifier of its
/// device key (base64url), and for listeners their certificate pins, addresses and port.
/// </summary>
public sealed record SyncMember(
    string Id,
    string Name,
    string Kind,
    string? Verifier,
    IReadOnlyList<string> Pins,
    IReadOnlyList<string> Addresses,
    int? Port,
    bool Removed)
{
    public JsonObject ToJson() => new()
    {
        ["id"] = Id,
        ["name"] = Name,
        ["kind"] = Kind,
        ["verifier"] = Verifier,
        ["pins"] = new JsonArray(Pins.Select(pin => (JsonNode?)pin).ToArray()),
        ["addresses"] = new JsonArray(Addresses.Select(address => (JsonNode?)address).ToArray()),
        ["port"] = Port,
        ["removed"] = Removed,
    };

    public static SyncMember FromJson(JsonObject json) => new(
        Text(json, "id") ?? throw new FormatException("A member needs an id."),
        Text(json, "name") ?? "",
        Text(json, "kind") ?? "phone",
        Text(json, "verifier"),
        Texts(json, "pins"),
        Texts(json, "addresses"),
        json["port"] is JsonValue port && port.TryGetValue<int>(out var number) ? number : null,
        json["removed"] is JsonValue removed && removed.TryGetValue<bool>(out var flag) && flag);

    private static string? Text(JsonObject json, string key) =>
        json[key] is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;

    private static string[] Texts(JsonObject json, string key) =>
        json[key] is JsonArray list ? list.Select(item => item is JsonValue value && value.TryGetValue<string>(out var text) ? text : null).OfType<string>().ToArray() : [];
}

/// <summary>
/// The member list, owned by the device that made the group (its admin), with a version that goes up with each change.
/// Immutable: each change gives a new list.
/// </summary>
public sealed record SyncMemberList(int Version, string Admin, IReadOnlyList<SyncMember> Devices)
{
    public SyncMember? Find(string id) => Devices.FirstOrDefault(device => device.Id == id);

    /// <summary>The kind of the member whose id starts with a stamp's 8 hex characters, or null.</summary>
    public string? KindOfStamp(string stampDevice) => Devices.FirstOrDefault(device => device.Id.StartsWith(stampDevice, StringComparison.Ordinal))?.Kind;

    /// <summary>A device joins, at the end of the list, or takes the place of its old entry.</summary>
    public SyncMemberList With(SyncMember member)
    {
        var devices = Devices.ToList();
        var at = devices.FindIndex(device => device.Id == member.Id);
        if (at >= 0)
        {
            devices[at] = member;
        }
        else
        {
            devices.Add(member);
        }

        return this with { Version = Version + 1, Devices = devices };
    }

    /// <summary>Marks a device removed and drops its verifier, so its key stops working at once.</summary>
    public SyncMemberList Without(string id) =>
        Find(id) is { } member ? With(member with { Removed = true, Verifier = null }) : this;

    public JsonObject ToJson() => new()
    {
        ["version"] = Version,
        ["admin"] = Admin,
        ["devices"] = new JsonArray(Devices.Select(device => (JsonNode?)device.ToJson()).ToArray()),
    };

    public static SyncMemberList FromJson(JsonObject json) => new(
        json["version"]!.GetValue<int>(),
        json["admin"]!.GetValue<string>(),
        json["devices"]!.AsArray().Select(device => SyncMember.FromJson(device!.AsObject())).ToList());
}
