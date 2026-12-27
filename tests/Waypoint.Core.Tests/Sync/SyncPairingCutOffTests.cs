using System.Text.Json.Nodes;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// A pairing cut off between the phone's pair and the PC's answer (docs/design/sync-design.md 2.3): no phone shows as
/// paired until one logs in, the phone the code let in can always still log in, and it can ask again with the same code.
/// Every key, id and name is made up.
/// </summary>
public sealed class SyncPairingCutOffTests
{
    private const string Pc = SyncListenerTests.Pc;
    private const string NewPhone = "0a0b0c0d0e0f40112233445566778899";
    private const string OtherPhone = "1a0b0c0d0e0f40112233445566778899";
    private static readonly byte[] Key = Enumerable.Range(40, 32).Select(i => (byte)i).ToArray();
    private static readonly byte[] OtherKey = Enumerable.Range(90, 32).Select(i => (byte)i).ToArray();
    private static readonly byte[] Pin = Enumerable.Repeat((byte)9, 32).ToArray();

    private sealed class Rig
    {
        public Rig()
        {
            Time = FixedTime.AtMs(1796745900000);
            Code = new PairingCode([1, 2, 3, 4, 5, 6, 7, 8], Enumerable.Range(0xa0, 32).Select(i => (byte)i).ToArray(), Time.Now.AddMinutes(10).ToUnixTimeSeconds(), typed: false);
            var pairing = new SyncPairing();
            pairing.Put(Code);
            State = new SyncListenerState(SyncIdentity.NewGroup(Pc, "Desk PC", Pin), saved => Saved = saved, new MemoryFeedStore(Pc, "QEFCQ0RFRkdISUpLTE1OTw"),
                new FakePresence { IdleSeconds = 5 }, pairing, Pin, Time);
            State.Paired += (_, member) => Paired.Add(member.Id);
        }

        public FixedTime Time { get; }
        public PairingCode Code { get; }
        public SyncListenerState State { get; }
        public List<string> Paired { get; } = [];
        public SyncIdentity? Saved { get; private set; }

        public JsonObject Pair(string device, byte[] key)
        {
            var verifier = SyncCrypto.Verifier(key);
            var proof = SyncCrypto.PhoneProof(Code.Key, Code.Id, Base64Url.Decode(State.Identity.Group)!, Pin, Convert.FromHexString(device), verifier);
            return TestPhone.Pair(device, "Made up phone", verifier, Code.Id, proof);
        }

        public JsonObject Hello(string device, byte[] key) =>
            TestPhone.Hello(device, key, "UFFSU1RVVldYWVpbXF1eXw", Time.Now.ToUnixTimeMilliseconds(), "", 0, State.Identity.Members.Version);

        public string? TypeOf(SessionStep step) => step.Answer?["type"]?.GetValue<string>();

        public string? ReasonOf(SessionStep step) => step.Answer?["reason"]?.GetValue<string>();
    }

    [Fact]
    public void APairingCutOffBeforeTheAnswerShowsNoPhoneAsPaired()
    {
        var rig = new Rig();
        var session = new SyncSession(rig.State);
        Assert.Equal("paired", rig.TypeOf(session.Handle(rig.Pair(NewPhone, Key))));

        // The connection broke before the answer got there, so the phone never heard it and never logs in.
        session.End();

        Assert.Empty(rig.Paired);
        Assert.False(rig.State.Identity.HasLoggedIn(NewPhone));
        Assert.Equal([NewPhone], rig.State.Identity.Unconfirmed);
    }

    [Fact]
    public void APhoneThatDidGetTheAnswerCanLogInWheneverItNextCan()
    {
        var rig = new Rig();
        var session = new SyncSession(rig.State);
        Assert.Equal("paired", rig.TypeOf(session.Handle(rig.Pair(NewPhone, Key))));
        session.End();

        // Days later, after a restart that read sync.json again, and long after the code ran out.
        var reread = SyncIdentity.FromJson(JsonNode.Parse(rig.Saved!.ToJson().ToJsonString())!.AsObject());
        var later = new SyncListenerState(reread, null, new MemoryFeedStore(Pc, "QEFCQ0RFRkdISUpLTE1OTw"), new FakePresence(), new SyncPairing(), Pin, rig.Time);
        var paired = new List<string>();
        later.Paired += (_, member) => paired.Add(member.Id);
        rig.Time.Now = rig.Time.Now.AddDays(9);
        Assert.False(later.Identity.HasLoggedIn(NewPhone));

        var welcome = new SyncSession(later).Handle(TestPhone.Hello(NewPhone, Key, "UFFSU1RVVldYWVpbXF1eXw", rig.Time.Now.ToUnixTimeMilliseconds(), "", 0, later.Identity.Members.Version));

        Assert.Equal("welcome", welcome.Answer!["type"]!.GetValue<string>());
        Assert.Equal([NewPhone], paired);
        Assert.True(later.Identity.HasLoggedIn(NewPhone));
        Assert.Empty(later.Identity.Unconfirmed);

        // Told once: its next login is an ordinary one.
        Assert.Equal("welcome", new SyncSession(later).Handle(TestPhone.Hello(NewPhone, Key, "UFFSU1RVVldYWVpbXF1eXw", rig.Time.Now.ToUnixTimeMilliseconds(), "", 0, later.Identity.Members.Version)).Answer!["type"]!.GetValue<string>());
        Assert.Equal([NewPhone], paired);
    }

    [Fact]
    public void ThePhoneIsShownAsPairedOnTheSameConnectionOnceItSaysHello()
    {
        var rig = new Rig();
        var session = new SyncSession(rig.State);
        session.Handle(rig.Pair(NewPhone, Key));
        Assert.Empty(rig.Paired);

        Assert.Equal("welcome", rig.TypeOf(session.Handle(rig.Hello(NewPhone, Key))));

        Assert.Equal([NewPhone], rig.Paired);
        Assert.True(rig.State.Identity.HasLoggedIn(NewPhone));
    }

    [Fact]
    public void APhoneWhoseClockIsADayOffStillCountsAsPaired()
    {
        var rig = new Rig();
        var session = new SyncSession(rig.State);
        session.Handle(rig.Pair(NewPhone, Key));
        var hello = TestPhone.Hello(NewPhone, Key, "UFFSU1RVVldYWVpbXF1eXw", rig.Time.Now.AddDays(3).ToUnixTimeMilliseconds(), "", 0, rig.State.Identity.Members.Version);

        Assert.Equal("clocks", rig.ReasonOf(session.Handle(hello)));

        // It proved its key, so it did finish pairing: the PC lists it, with why it can't sync.
        Assert.Equal([NewPhone], rig.Paired);
        Assert.True(rig.State.Identity.HasLoggedIn(NewPhone));
    }

    [Fact]
    public void TheSamePhoneCanAskAgainWithTheSameCodeAndNothingIsAddedTwice()
    {
        var rig = new Rig();
        var first = new SyncSession(rig.State);
        var answer = first.Handle(rig.Pair(NewPhone, Key)).Answer!;
        first.End();
        var version = rig.State.Identity.Members.Version;

        var again = new SyncSession(rig.State);
        var second = again.Handle(rig.Pair(NewPhone, Key));

        JsonSame.Equal(answer, second.Answer);
        Assert.False(second.Close);
        Assert.Equal(version, rig.State.Identity.Members.Version);
        Assert.Single(rig.State.Identity.Members.Devices, device => device.Kind == "phone");
        Assert.Equal("welcome", rig.TypeOf(again.Handle(rig.Hello(NewPhone, Key))));
        Assert.Equal([NewPhone], rig.Paired);
    }

    [Fact]
    public void NobodyElseCanUseTheCodeAgain()
    {
        var rig = new Rig();
        new SyncSession(rig.State).Handle(rig.Pair(NewPhone, Key));

        // Another device, and the same device id with another key.
        var other = new SyncSession(rig.State).Handle(rig.Pair(OtherPhone, OtherKey));
        Assert.Equal("used", rig.ReasonOf(other));
        Assert.True(other.FailedLogin);
        Assert.Equal("used", rig.ReasonOf(new SyncSession(rig.State).Handle(rig.Pair(NewPhone, OtherKey))));

        // The same phone with a wrong proof isn't answered either, and can't burn through anything.
        var wrong = rig.Pair(NewPhone, Key);
        wrong["proof"] = Base64Url.Encode(new byte[32]);
        Assert.Equal("proof", rig.ReasonOf(new SyncSession(rig.State).Handle(wrong)));

        Assert.Null(rig.State.Identity.Members.Find(OtherPhone));
        Assert.Equal(Base64Url.Encode(SyncCrypto.Verifier(Key)), rig.State.Identity.Members.Find(NewPhone)!.Verifier);
    }

    [Fact]
    public void AskingAgainStopsOnceThePhoneHasLoggedInOrTheCodeHasRunOut()
    {
        var rig = new Rig();
        var session = new SyncSession(rig.State);
        session.Handle(rig.Pair(NewPhone, Key));
        session.Handle(rig.Hello(NewPhone, Key));
        Assert.Equal("used", rig.ReasonOf(new SyncSession(rig.State).Handle(rig.Pair(NewPhone, Key))));

        var late = new Rig();
        new SyncSession(late.State).Handle(late.Pair(NewPhone, Key));
        late.Time.Now = DateTimeOffset.FromUnixTimeSeconds(late.Code.Expires);
        Assert.Equal("expired", late.ReasonOf(new SyncSession(late.State).Handle(late.Pair(NewPhone, Key))));
    }

    [Fact]
    public void ARemovedPhoneIsNotAnsweredAgain()
    {
        var rig = new Rig();
        new SyncSession(rig.State).Handle(rig.Pair(NewPhone, Key));
        rig.State.Update(identity => identity with { Members = identity.Members.Without(NewPhone) });

        Assert.Equal("used", rig.ReasonOf(new SyncSession(rig.State).Handle(rig.Pair(NewPhone, Key))));
        Assert.False(rig.State.Identity.HasLoggedIn(NewPhone));
    }

    /// <summary>
    /// What goes to a phone is as it was: the answer to pair and the member list carry nothing about who has logged in,
    /// so a phone on the version before this reads them as before.
    /// </summary>
    [Fact]
    public void NothingAboutItGoesOnTheWire()
    {
        var rig = new Rig();
        var session = new SyncSession(rig.State);
        var paired = session.Handle(rig.Pair(NewPhone, Key)).Answer!;

        Assert.Equal(["answer", "group", "members", "type"], paired.Select(pair => pair.Key).Order());
        var members = paired["members"]!.AsObject();
        Assert.Equal(["admin", "devices", "version"], members.Select(pair => pair.Key).Order());
        Assert.All(members["devices"]!.AsArray(), device =>
            Assert.Equal(["addresses", "id", "kind", "name", "pins", "port", "removed", "verifier"], device!.AsObject().Select(pair => pair.Key).Order()));

        var welcome = session.Handle(TestPhone.Hello(NewPhone, Key, "UFFSU1RVVldYWVpbXF1eXw", rig.Time.Now.ToUnixTimeMilliseconds(), "", 0, 0)).Answer!;
        Assert.Equal(["admin", "devices", "version"], welcome["members"]!.AsObject().Select(pair => pair.Key).Order());
    }

    /// <summary>sync.json from the version before this has no such list, and reads as every member having logged in.</summary>
    [Fact]
    public void AnIdentityFileFromBeforeThisReadsAsBefore()
    {
        var identity = SyncIdentity.NewGroup(Pc, "Desk PC", Pin);
        identity = identity with { Members = identity.Members.With(new SyncMember(NewPhone, "Made up phone", "phone", Base64Url.Encode(SyncCrypto.Verifier(Key)), [], [], null, false)) };
        var old = identity.ToJson();
        Assert.False(old.ContainsKey("unconfirmed"));

        var read = SyncIdentity.FromJson(JsonNode.Parse(old.ToJsonString())!.AsObject());

        Assert.Empty(read.Unconfirmed);
        Assert.True(read.HasLoggedIn(NewPhone));
    }
}
