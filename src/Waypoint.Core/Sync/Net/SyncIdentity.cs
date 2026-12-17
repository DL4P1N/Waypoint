using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// This device's place in its group, kept in sync.json beside the database, never inside it (docs/design/sync-design.md 1.5),
/// so a restore can't un-pair the PC or bring a removed phone back. Secrets aren't here: they're in sync.key.
/// </summary>
/// <param name="Device">This device's id, 32 lowercase hex.</param>
/// <param name="Name">What the phone calls this PC.</param>
/// <param name="Group">The group id, 16 bytes as base64url.</param>
/// <param name="Port">The port the listener asked for. The one it got is in the member list.</param>
/// <param name="Sender">The device that sends to Discord and email for the group (4.3).</param>
public sealed record SyncIdentity(string Device, string Name, string Group, int Port, string Sender, SyncMemberList Members)
{
    public const string FileName = "sync.json";
    public const int DefaultPort = 5281;

    /// <summary>
    /// A new group made by this PC, which is its admin and sender. Its own entry carries the certificate's pin; its
    /// addresses and port are filled in when the listener starts.
    /// </summary>
    public static SyncIdentity NewGroup(string device, string name, byte[] fingerprint)
    {
        var self = new SyncMember(device, name, "pc", null, [Base64Url.Encode(fingerprint)], [], null, Removed: false);
        return new SyncIdentity(
            device,
            name,
            Base64Url.Encode(RandomNumberGenerator.GetBytes(SyncCrypto.GroupIdBytes)),
            DefaultPort,
            device,
            new SyncMemberList(1, device, [self]));
    }

    /// <summary>This device's own entry in the member list.</summary>
    public SyncMember? Self => Members.Find(Device);

    /// <summary>
    /// The member list with this device's own addresses and port as they are now. The version only goes up when they
    /// changed, so phones aren't sent a list that says nothing new.
    /// </summary>
    public SyncIdentity WithEndpoint(IReadOnlyList<string> addresses, int port)
    {
        var self = Self;
        if (self is null || (self.Port == port && self.Addresses.SequenceEqual(addresses)))
        {
            return this;
        }

        return this with { Members = Members.With(self with { Addresses = addresses.ToArray(), Port = port }) };
    }

    public JsonObject ToJson() => new()
    {
        ["v"] = 1,
        ["device"] = Device,
        ["name"] = Name,
        ["group"] = Group,
        ["port"] = Port,
        ["sender"] = Sender,
        ["members"] = Members.ToJson(),
    };

    public static SyncIdentity FromJson(JsonObject json) => new(
        json["device"]!.GetValue<string>(),
        json["name"]!.GetValue<string>(),
        json["group"]!.GetValue<string>(),
        json["port"]?.GetValue<int>() ?? DefaultPort,
        json["sender"]?.GetValue<string>() ?? json["device"]!.GetValue<string>(),
        SyncMemberList.FromJson(json["members"]!.AsObject()));

    /// <summary>The identity in <paramref name="path"/>, or null when there is none or it can't be read.</summary>
    public static SyncIdentity? Load(string path)
    {
        try
        {
            return File.Exists(path) && JsonNode.Parse(File.ReadAllText(path)) is JsonObject json ? FromJson(json) : null;
        }
        catch (Exception exception) when (exception is IOException or JsonException or InvalidOperationException or FormatException or NullReferenceException)
        {
            return null;
        }
    }

    public void Save(string path) =>
        Platform.DurableFile.WriteAllText(path, ToJson().ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
}
