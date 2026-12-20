using System.Net;
using System.Security.Authentication;
using System.Text.Json.Nodes;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// A client that sends exactly what the phone sends, in the phone's order (android sync/SyncClient.kt and
/// SyncEngine.kt, docs/design/sync-design.md 3), against the PC's real listener, real data layer and real files. Every
/// value is made up.
/// </summary>
public sealed class SyncInteropTests : IDisposable
{
    private const string Phone = SyncListenerTests.Phone;
    private const string PhoneEpoch = "UFFSU1RVVldYWVpbXF1eXw";
    private readonly TempDatabase _place = new();

    public void Dispose() => _place.Dispose();

    private SyncService Open(FakePresence presence)
    {
        _place.Database.CompleteCapture(_place.Database.AddCapture("Made up PC errand"), [new SortedItem(ItemKind.Task, "Made up PC errand", new DateOnly(2026, 12, 10), null)]);
        var store = new PcSyncStore(_place.Database, SyncListenerTests.Pc, Path.Combine(_place.Folder, "sync-cursors.json"));
        var service = SyncService.Open(_place.Folder, new SyncKeyFile(Path.Combine(_place.Folder, SyncKeyFile.FileName), null), store, presence, "Desk PC");
        Assert.False(service.IsListening);
        service.StartListening(IPAddress.Loopback, ["127.0.0.1"], port: 0);
        return service;
    }

    private static JsonObject PhoneItem(string uid, long nowMs, string title)
    {
        var stamp = $"{nowMs:D13}-0000-{Phone[..8]}";
        return new JsonObject
        {
            ["t"] = "items",
            ["u"] = uid,
            ["born"] = stamp,
            ["gone"] = null,
            ["g"] = new JsonObject
            {
                ["kind"] = new JsonObject { ["s"] = stamp, ["v"] = new JsonObject { ["kind"] = "Task" } },
                ["text"] = new JsonObject { ["s"] = stamp, ["v"] = new JsonObject { ["title"] = title, ["body"] = null, ["edited_at"] = null } },
            },
        };
    }

    [Fact]
    public async Task RemoveClosesTheSessionThePhoneHasOpen()
    {
        await using var service = Open(new FakePresence { IdleSeconds = 10 });
        var pin = Base64Url.Decode(service.Identity.Self!.Pins[0])!;
        var verifier = Base64Url.Encode(SyncCrypto.Verifier(SyncListenerTests.PhoneKey));
        service.State.Update(identity => identity with { Members = identity.Members.With(new SyncMember(Phone, "Made up phone", "phone", verifier, [], [], null, false)) });
        var hello = TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), "", 0, service.Identity.Members.Version);
        await using var phone = await TestPhone.ConnectAsync(service.Port, pin);
        Assert.Equal("welcome", (await phone.AskAsync(hello))!["type"]!.GetValue<string>());

        service.Remove(Phone);

        Assert.Null(await phone.ReceiveAsync());
        await using var again = await TestPhone.ConnectAsync(service.Port, pin);
        JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "removed" }, await again.AskAsync(hello));
    }

    [Fact]
    public async Task APhonePairsWithATypedCodeSyncsAsksAndLeavesAsThePhoneDoes()
    {
        var presence = new FakePresence { IdleSeconds = 10 };
        await using var service = Open(presence);
        var port = service.Port;
        var (shown, find) = service.NewTypedCode();
        Assert.True(service.Pairing.AnyLive(DateTimeOffset.UtcNow));

        // The phone reads the typed code and works out what it stands for.
        var typed = SyncCrypto.Typed(TypedCode.Parse(shown.ToLowerInvariant().Replace('-', ' '))!);
        Assert.Equal(find, typed.Find);

        // It learns the certificate on a first connection that it ends itself.
        byte[]? pin = null;
        await Assert.ThrowsAsync<AuthenticationException>(() => TestPhone.ConnectAsync(port, null, seen => pin = seen));
        Assert.NotNull(pin);

        // Then it connects again pinned, pairs, and syncs on the same connection.
        var verifier = SyncCrypto.Verifier(SyncListenerTests.PhoneKey);
        var device = Convert.FromHexString(Phone);
        var phoneUid = "1a000000-0000-4000-8000-0000000000aa";
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        string pcEpoch;
        long pulledThrough;
        await using (var phone = await TestPhone.ConnectAsync(port, pin))
        {
            var paired = await phone.AskAsync(TestPhone.Pair(Phone, "Made up phone", verifier, typed.Id,
                SyncCrypto.PhoneProof(typed.Key, typed.Id, [], pin!, device, verifier)));
            Assert.Equal("paired", paired!["type"]!.GetValue<string>());
            Assert.Equal(Base64Url.Encode(SyncCrypto.PcAnswer(typed.Key, typed.Id, [], pin!, device, verifier)), paired["answer"]!.GetValue<string>());
            Assert.Equal(service.Identity.Group, paired["group"]!.GetValue<string>());
            var members = SyncMemberList.FromJson(paired["members"]!.AsObject());
            Assert.False(members.Find(Phone)!.Removed);
            var pc = members.Find(SyncListenerTests.Pc)!;
            Assert.Equal([Base64Url.Encode(pin!)], pc.Pins);
            Assert.Equal(["127.0.0.1"], pc.Addresses);
            Assert.Equal(port, pc.Port);
            Assert.Equal(SyncListenerTests.Pc, members.Admin);
            Assert.False(service.Pairing.AnyLive(DateTimeOffset.UtcNow));

            var welcome = await phone.AskAsync(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, now, "", 0, members.Version));
            Assert.Equal("welcome", welcome!["type"]!.GetValue<string>());
            Assert.Equal(SyncListenerTests.Pc, welcome["device"]!.GetValue<string>());
            JsonSame.Equal(new JsonObject { ["epoch"] = PhoneEpoch, ["seq"] = 0 }, welcome["yours"]);
            Assert.Null(welcome["members"]);
            pcEpoch = welcome["epoch"]!.GetValue<string>();

            var took = await phone.AskAsync(TestPhone.Push([PhoneItem(phoneUid, now, "Made up phone errand")], 3, more: false));
            JsonSame.Equal(new JsonObject { ["type"] = "took", ["through"] = 3, ["merged"] = 1 }, took);

            var changes = await phone.AskAsync(TestPhone.Pull(pcEpoch, 0, 500));
            Assert.Equal("changes", changes!["type"]!.GetValue<string>());
            Assert.False(changes["more"]!.GetValue<bool>());
            var titles = changes["records"]!.AsArray().Select(r => r!["g"]?["text"]?["v"]?["title"]?.GetValue<string>()).ToList();
            Assert.Contains("Made up PC errand", titles);
            Assert.DoesNotContain("Made up phone errand", titles);
            pulledThrough = changes["through"]!.GetValue<long>();

            await phone.SendAsync(TestPhone.Bye());
            Assert.Null(await phone.ReceiveAsync());
        }

        Assert.Contains(_place.Database.GetOpenItems(), item => item.Title == "Made up phone errand");

        // A reminder comes due on the phone: hello, welcome, ring, its answer, bye. Nothing pushed or pulled.
        var at = "2026-12-09T16:00:00";
        await using (var phone = await TestPhone.ConnectAsync(port, pin))
        {
            var welcome = await phone.AskAsync(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, now, pcEpoch, pulledThrough, service.Identity.Members.Version));
            JsonSame.Equal(new JsonObject { ["epoch"] = PhoneEpoch, ["seq"] = 3 }, welcome!["yours"]);
            var rang = await phone.AskAsync(new JsonObject
            {
                ["type"] = "ring",
                ["reminders"] = new JsonArray(new JsonObject { ["item"] = phoneUid, ["at"] = at, ["record"] = PhoneItem(phoneUid, now, "Made up phone errand") }),
            });
            JsonSame.Equal(new JsonObject { ["type"] = "ring", ["answer"] = "pc", ["in_use"] = true, ["idle_seconds"] = 10 }, rang);
            var card = Assert.Single(presence.Shown);
            Assert.Equal((phoneUid, at), (card.Item, card.At));
            Assert.Equal(phoneUid, card.Record!.Uid);
            await phone.SendAsync(TestPhone.Bye());
        }

        // The 5-minute check: one word per reminder, in order.
        await using (var phone = await TestPhone.ConnectAsync(port, pin))
        {
            Assert.NotNull(await phone.AskAsync(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, now, pcEpoch, pulledThrough, service.Identity.Members.Version)));
            var check = await phone.AskAsync(new JsonObject
            {
                ["type"] = "check",
                ["reminders"] = new JsonArray(new JsonObject { ["item"] = phoneUid, ["at"] = at }, new JsonObject { ["item"] = "1a000000-0000-4000-8000-0000000000bb", ["at"] = at }),
            });
            JsonSame.Equal(new JsonObject { ["type"] = "check", ["each"] = new JsonArray("showing", "not_showing"), ["in_use"] = true }, check);
            await phone.SendAsync(TestPhone.Bye());
        }

        // Nobody at the PC: the phone rings.
        presence.IdleSeconds = 600;
        await using (var phone = await TestPhone.ConnectAsync(port, pin))
        {
            Assert.NotNull(await phone.AskAsync(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, now, pcEpoch, pulledThrough, service.Identity.Members.Version)));
            var rang = await phone.AskAsync(new JsonObject { ["type"] = "ring", ["reminders"] = new JsonArray(new JsonObject { ["item"] = phoneUid, ["at"] = at }) });
            Assert.Equal("phone", rang!["answer"]!.GetValue<string>());
            await phone.SendAsync(TestPhone.Bye());
        }

        // Stop syncing on the phone: hello, leave, bye. The next login is told it was removed.
        await using (var phone = await TestPhone.ConnectAsync(port, pin))
        {
            Assert.NotNull(await phone.AskAsync(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, now, pcEpoch, pulledThrough, service.Identity.Members.Version)));
            JsonSame.Equal(new JsonObject { ["type"] = "ok" }, await phone.AskAsync(new JsonObject { ["type"] = "leave" }));
            await phone.SendAsync(TestPhone.Bye());
        }

        await using (var phone = await TestPhone.ConnectAsync(port, pin))
        {
            JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "removed" },
                await phone.AskAsync(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, PhoneEpoch, now, pcEpoch, pulledThrough, 0)));
        }

        // The member list is kept beside the database, not in it, and the first connection wasn't a failed login.
        Assert.True(SyncIdentity.Load(Path.Combine(_place.Folder, SyncIdentity.FileName))!.Members.Find(Phone)!.Removed);
        await service.StopListeningAsync();
        Assert.False(service.IsListening);
    }

    [Fact]
    public async Task APhonePairsFromTheQrAndTheIdentityAndKeysSurviveARestart()
    {
        var presence = new FakePresence { IdleSeconds = 10 };
        string qr;
        string group;
        await using (var service = Open(presence))
        {
            qr = service.NewQr();
            group = service.Identity.Group;
            var invite = PairInvite.Parse(qr, DateTimeOffset.UtcNow.ToUnixTimeSeconds()).Invite!;
            Assert.Equal(["127.0.0.1"], invite.Addresses);
            Assert.Equal(service.Port, invite.Port);
            Assert.Equal("Desk PC", invite.Name);

            var pin = Base64Url.Decode(invite.Fingerprint)!;
            var key = Base64Url.Decode(invite.Key)!;
            var id = Base64Url.Decode(invite.Id)!;
            var verifier = SyncCrypto.Verifier(SyncListenerTests.PhoneKey);
            await using var phone = await TestPhone.ConnectAsync(invite.Port, pin);
            var paired = await phone.AskAsync(TestPhone.Pair(Phone, "Made up phone", verifier, id,
                SyncCrypto.PhoneProof(key, id, Base64Url.Decode(invite.Group)!, pin, Convert.FromHexString(Phone), verifier)));
            Assert.Equal(Base64Url.Encode(SyncCrypto.PcAnswer(key, id, Base64Url.Decode(invite.Group)!, pin, Convert.FromHexString(Phone), verifier)),
                paired!["answer"]!.GetValue<string>());
        }

        // Opened again, it's the same group, certificate and member list.
        var store = new PcSyncStore(_place.Database, SyncListenerTests.Pc, Path.Combine(_place.Folder, "sync-cursors.json"));
        await using var again = SyncService.Open(_place.Folder, new SyncKeyFile(Path.Combine(_place.Folder, SyncKeyFile.FileName), null), store, presence, "Desk PC");
        Assert.Equal(group, again.Identity.Group);
        Assert.False(again.Identity.Members.Find(Phone)!.Removed);
        Assert.False(again.IsListening);
        Assert.Equal("phone", store.DeviceKind(Phone[..8]));
        Assert.Equal("pc", store.DeviceKind(SyncListenerTests.Pc[..8]));

        // Start over: a new group and certificate, and the phone removed.
        var pinBefore = again.Identity.Self!.Pins[0];
        await again.StartOverAsync("Desk PC");
        Assert.NotEqual(group, again.Identity.Group);
        Assert.NotEqual(pinBefore, again.Identity.Self!.Pins[0]);
        Assert.True(again.Identity.Members.Find(Phone)!.Removed);
    }
}
