using System.Text.Json.Nodes;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>The session rules the shared vectors don't reach: the admin's member list, and staging one push at a time.</summary>
public sealed class SyncSessionTests
{
    private const string Pc = SyncListenerTests.Pc;
    private const string Phone = SyncListenerTests.Phone;
    private const string Server = "5e5e5e5e5e5e40aa8b8b8b8b8b8b8b8b";
    private static readonly byte[] ServerKey = Enumerable.Repeat((byte)7, 32).ToArray();

    private static (SyncListenerState State, MemoryFeedStore Store, FakePresence Presence) Listener(string admin)
    {
        var store = new MemoryFeedStore(Server, "QEFCQ0RFRkdISUpLTE1OTw");
        var presence = new FakePresence { IdleSeconds = 3 };
        var members = new SyncMemberList(5, admin,
        [
            new SyncMember(Server, "Made up server", "server", null, ["UALqpJyj85wEmMy_64WYVvPlRF2Kr1Mdvc0E4ShfCqM"], ["100.101.102.103"], 5281, false),
            new SyncMember(Pc, "Desk PC", "pc", Base64Url.Encode(SyncCrypto.Verifier(ServerKey)), [], [], null, false),
            new SyncMember(Phone, "Test phone", "phone", Base64Url.Encode(SyncCrypto.Verifier(SyncListenerTests.PhoneKey)), [], [], null, false),
        ]);
        var identity = new SyncIdentity(Server, "Made up server", "EBESExQVFhcYGRobHB0eHw", 5281, Server, members);
        var state = new SyncListenerState(identity, null, store, presence, new SyncPairing(), new byte[32], FixedTime.AtMs(1796745900000));
        return (state, store, presence);
    }

    private static SyncSession LoggedIn(SyncListenerState state, string device, byte[] key)
    {
        var session = new SyncSession(state);
        var welcome = session.Handle(TestPhone.Hello(device, key, "UFFSU1RVVldYWVpbXF1eXw", 1796745900000, "", 0, state.Identity.Members.Version));
        Assert.Equal("welcome", welcome.Answer!["type"]!.GetValue<string>());
        return session;
    }

    private static JsonObject Item(string uid) => new()
    {
        ["t"] = "items",
        ["u"] = uid,
        ["born"] = "1796745600000-0000-77d0e1aa",
        ["gone"] = null,
        ["g"] = new JsonObject { ["kind"] = new JsonObject { ["s"] = "1796745600000-0000-77d0e1aa", ["v"] = new JsonObject { ["kind"] = "Task" } } },
    };

    [Fact]
    public void TheAdminsNewerMemberListIsTaken()
    {
        var (state, _, _) = Listener(admin: Pc);
        var session = LoggedIn(state, Pc, ServerKey);
        var newer = state.Identity.Members.Without(Phone).ToJson();
        JsonSame.Equal(new JsonObject { ["type"] = "ok" }, session.Handle(new JsonObject { ["type"] = "members", ["members"] = newer }).Answer);
        Assert.True(state.Identity.Members.Find(Phone)!.Removed);
        Assert.Equal(6, state.Identity.Members.Version);
    }

    [Fact]
    public void APhoneCantChangeTheMemberList()
    {
        var (state, _, _) = Listener(admin: Pc);
        var session = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        var step = session.Handle(new JsonObject { ["type"] = "members", ["members"] = state.Identity.Members.Without(Pc).ToJson() });
        Assert.Null(step.Answer);
        Assert.True(step.Close);
        Assert.False(state.Identity.Members.Find(Pc)!.Removed);
    }

    [Fact]
    public void ASecondSessionFromOneDeviceCantMixItsPagesIn()
    {
        var (state, store, _) = Listener(admin: Pc);
        var first = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        var second = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        Assert.Equal("took", first.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000001")], 1, more: true)).Answer!["type"]!.GetValue<string>());

        var step = second.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000002")], 1, more: false));
        Assert.True(step.Close);
        Assert.Empty(store.Merged);

        // A ring in the middle shows its card but leaves the half-staged push alone.
        var ask = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        var rang = ask.Handle(new JsonObject
        {
            ["type"] = "ring",
            ["reminders"] = new JsonArray(new JsonObject { ["item"] = "1a000000-0000-4000-8000-000000000003", ["at"] = "2026-12-08T16:00:00", ["record"] = Item("1a000000-0000-4000-8000-000000000003") }),
        });
        Assert.Equal("pc", rang.Answer!["answer"]!.GetValue<string>());
        Assert.Empty(store.Merged);

        var last = first.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000004")], 2, more: false));
        JsonSame.Equal(new JsonObject { ["type"] = "took", ["through"] = 2, ["merged"] = 2 }, last.Answer);

        // Once it's merged, a ring's record is taken in, and the cursor stays where the push left it.
        var again = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        again.Handle(new JsonObject
        {
            ["type"] = "ring",
            ["reminders"] = new JsonArray(new JsonObject { ["item"] = "1a000000-0000-4000-8000-000000000003", ["at"] = "2026-12-08T16:00:00", ["record"] = Item("1a000000-0000-4000-8000-000000000003") }),
        });
        Assert.Equal(3, store.Merged.Count);
        Assert.Equal(new SyncCursor("UFFSU1RVVldYWVpbXF1eXw", 2), store.CursorFor(Phone));
    }

    [Fact]
    public void ARingCarriesTheDayAReminderIsForAndItsFollowUpMarkWhenThePhoneSendsThem()
    {
        var (state, _, presence) = Listener(admin: Pc);
        JsonObject Reminder(string uid) => new() { ["item"] = uid, ["at"] = "2026-12-08T00:03:00", ["record"] = Item(uid) };
        var back = Reminder("1a000000-0000-4000-8000-000000000001");
        back["day"] = "2026-12-07";
        back["follow_up"] = true;
        var onTime = Reminder("1a000000-0000-4000-8000-000000000002");
        onTime["day"] = "2026-12-08";
        onTime["follow_up"] = false;

        // A phone from before them sends neither, and one from after this version may send keys this one doesn't know:
        // each is answered as any ring, and a day that can't be read counts as left out.
        var older = Reminder("1a000000-0000-4000-8000-000000000003");
        var newer = Reminder("1a000000-0000-4000-8000-000000000004");
        newer["day"] = "the day after";
        newer["follow_up"] = "yes";
        newer["came_back"] = true;
        newer["something_new"] = new JsonObject { ["more"] = new JsonArray(1, 2) };

        var rang = LoggedIn(state, Phone, SyncListenerTests.PhoneKey).Handle(new JsonObject
        {
            ["type"] = "ring",
            ["reminders"] = new JsonArray(back, onTime, older, newer),
            ["something_new"] = 5,
        });

        JsonSame.Equal(new JsonObject { ["type"] = "ring", ["answer"] = "pc", ["in_use"] = true, ["idle_seconds"] = presence.IdleSeconds }, rang.Answer);
        Assert.False(rang.Close);
        Assert.Equal(
            [(new DateOnly(2026, 12, 7), true), (new DateOnly(2026, 12, 8), false), (null, null), (null, null)],
            presence.Shown.Select(request => (request.Day, request.FollowUp)));
        Assert.Equal(4, presence.Showing.Count);
    }

    [Fact]
    public void ARingsRecordSaysWhichDayThePhoneHasTheItemOn()
    {
        var record = Item("1a000000-0000-4000-8000-000000000001");
        Assert.Null(new RingRequest("1a000000-0000-4000-8000-000000000001", "2026-12-08T08:00:00", SyncJson.FromJson(record)).RecordDay);
        Assert.Null(new RingRequest("1a000000-0000-4000-8000-000000000001", "2026-12-08T08:00:00", null).RecordDay);

        record["g"]!["schedule"] = new JsonObject { ["s"] = "1796745600000-0000-77d0e1aa", ["v"] = new JsonObject { ["due_date"] = "2026-12-08", ["due_time"] = "08:00" } };
        Assert.Equal(new DateOnly(2026, 12, 8), new RingRequest("1a000000-0000-4000-8000-000000000001", "2026-12-08T08:00:00", SyncJson.FromJson(record)).RecordDay);
    }

    [Fact]
    public void ASessionThatEndsMidPushMergesNothingAndFreesTheDevice()
    {
        var (state, store, _) = Listener(admin: Pc);
        var first = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        first.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000001")], 1, more: true));
        first.End();

        var second = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        JsonSame.Equal(new JsonObject { ["type"] = "took", ["through"] = 1, ["merged"] = 0 },
            second.Handle(TestPhone.Push([], 1, more: false)).Answer);
        Assert.Empty(store.Merged);
    }

    [Fact]
    public void ASyncThatStopsPartwaySaysSoInItsReport()
    {
        var (state, store, _) = Listener(admin: Pc);
        var reports = new List<SyncSessionReport>();
        state.SessionEnded += (_, report) => reports.Add(report);
        store.Feed.Add((1, null, SyncJson.FromJson(Item("1a000000-0000-4000-8000-0000000000f1"))));
        store.Feed.Add((2, null, SyncJson.FromJson(Item("1a000000-0000-4000-8000-0000000000f2"))));
        const string epoch = "QEFCQ0RFRkdISUpLTE1OTw";

        // A push with pages still to come.
        var push = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        push.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000001")], 1, more: true));
        push.End();
        Assert.True(reports[^1].Interrupted);
        Assert.Null(reports[^1].Refused);

        // A push that got in, and then the connection broke: the phone never pulled and never said bye.
        var pushed = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        pushed.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000001")], 1, more: false));
        pushed.End();
        Assert.True(reports[^1].Interrupted);

        // A pull with a page left, even with a bye.
        var pull = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        Assert.True(pull.Handle(TestPhone.Pull(epoch, 0, 1)).Answer!["more"]!.GetValue<bool>());
        pull.Handle(TestPhone.Bye());
        Assert.True(reports[^1].Interrupted);
        Assert.Equal(1, reports[^1].Sent);
    }

    [Fact]
    public void AWholeSyncALoginOrAnAskIsntCutOff()
    {
        var (state, store, _) = Listener(admin: Pc);
        var reports = new List<SyncSessionReport>();
        state.SessionEnded += (_, report) => reports.Add(report);
        store.Feed.Add((1, null, SyncJson.FromJson(Item("1a000000-0000-4000-8000-0000000000f1"))));
        store.Feed.Add((2, null, SyncJson.FromJson(Item("1a000000-0000-4000-8000-0000000000f2"))));
        const string epoch = "QEFCQ0RFRkdISUpLTE1OTw";

        // The phone's whole sync: push, pull to the last page, bye.
        var whole = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        whole.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000001")], 1, more: false));
        Assert.True(whole.Handle(TestPhone.Pull(epoch, 0, 1)).Answer!["more"]!.GetValue<bool>());
        Assert.False(whole.Handle(TestPhone.Pull(epoch, 1, 1)).Answer!["more"]!.GetValue<bool>());
        Assert.True(whole.Handle(TestPhone.Bye()).Close);
        Assert.False(reports[^1].Interrupted);

        // The last page went, and the phone's own merge took longer than this side waits: no bye, still whole.
        var slow = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        slow.Handle(TestPhone.Push([], 1, more: false));
        Assert.False(slow.Handle(TestPhone.Pull(epoch, 0, 500)).Answer!["more"]!.GetValue<bool>());
        slow.End();
        Assert.False(reports[^1].Interrupted);

        // A push that says bye without pulling is its own choice.
        var pushOnly = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        pushOnly.Handle(TestPhone.Push([], 1, more: false));
        pushOnly.Handle(TestPhone.Bye());
        Assert.False(reports[^1].Interrupted);

        Assert.False(reports[^1].OnlyAsked);

        // A login alone, as an ask that ran out of time leaves behind. It isn't cut off, and it isn't a sync either.
        LoggedIn(state, Phone, SyncListenerTests.PhoneKey).End();
        Assert.False(reports[^1].Interrupted);
        Assert.True(reports[^1].OnlyAsked);

        // The last page was made but writing it failed, so it never went: that sync didn't finish.
        var lost = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        Assert.False(lost.Handle(TestPhone.Pull(epoch, 0, 500)).Answer!["more"]!.GetValue<bool>());
        lost.AnswerLost();
        lost.End();
        Assert.True(reports[^1].Interrupted);
        Assert.Equal(0, reports[^1].Sent);
        Assert.False(reports[^1].OnlyAsked);

        // A lost answer to anything else changes nothing: the bye's own answer isn't part of the sync.
        var done = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        Assert.False(done.Handle(TestPhone.Pull(epoch, 0, 500)).Answer!["more"]!.GetValue<bool>());
        done.Handle(TestPhone.Bye());
        done.AnswerLost();
        Assert.False(reports[^1].Interrupted);
        Assert.Equal(2, reports[^1].Sent);

        // A removed phone cut off mid-push is refused, not cut off.
        var removed = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        removed.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000002")], 2, more: true));
        Remove(state);
        removed.End();
        Assert.Equal("removed", reports[^1].Refused);
        Assert.False(reports[^1].Interrupted);
    }

    private static void Remove(SyncListenerState state) => state.Update(identity => identity with { Members = identity.Members.Without(Phone) });

    private static readonly JsonObject RemovedAnswer = new() { ["type"] = "refused", ["reason"] = "removed" };

    [Fact]
    public void ARemovedPhonesOpenSessionCanDoNothingMore()
    {
        var pull = TestPhone.Pull("QEFCQ0RFRkdISUpLTE1OTw", 0, 500);
        var check = new JsonObject { ["type"] = "check", ["reminders"] = new JsonArray() };
        var push = TestPhone.Push([Item("1a000000-0000-4000-8000-000000000002")], 2, more: false);
        foreach (var message in new[] { pull, check, push, new JsonObject { ["type"] = "leave" } })
        {
            var (state, store, _) = Listener(admin: Pc);
            var session = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
            session.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000001")], 1, more: true));
            Remove(state);

            var step = session.Handle(message);
            JsonSame.Equal(RemovedAnswer, step.Answer);
            Assert.True(step.Close && session.Closed);
            Assert.False(step.FailedLogin);
            Assert.Empty(store.Merged);
            Assert.Empty(store.Cursors);
        }
    }

    [Fact]
    public void APhoneRemovedWhileItsLastPageIsReadMergesNothing()
    {
        var (state, store, _) = Listener(admin: Pc);
        var session = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        store.Staged = () => Remove(state);
        JsonSame.Equal(RemovedAnswer, session.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000001")], 1, more: false)).Answer);
        Assert.Empty(store.Merged);
    }

    [Fact]
    public void ASessionEndsWhenItsDevicesKeyIsReplaced()
    {
        var (state, store, _) = Listener(admin: Pc);
        var session = LoggedIn(state, Phone, SyncListenerTests.PhoneKey);
        state.Update(identity => identity with
        {
            Members = identity.Members.With(identity.Members.Find(Phone)! with { Verifier = Base64Url.Encode(SyncCrypto.Verifier(ServerKey)) }),
        });
        var step = session.Handle(TestPhone.Push([Item("1a000000-0000-4000-8000-000000000001")], 1, more: false));
        JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "unknown" }, step.Answer);
        Assert.Empty(store.Merged);
    }

    [Fact]
    public void AHelloWithNoRoomIsClosedWithoutAnAnswerAndIsNoLogin()
    {
        var (state, _, _) = Listener(admin: Pc);
        var asked = new List<string>();
        var reports = new List<SyncSessionReport>();
        state.SessionEnded += (_, report) => reports.Add(report);
        bool Full(string device)
        {
            asked.Add(device);
            return false;
        }

        // Only a device that proved itself is asked about.
        new SyncSession(state, Full).Handle(TestPhone.Hello(Phone, ServerKey, "UFFSU1RVVldYWVpbXF1eXw", 1796745900000, "", 0, 5));
        Assert.Empty(asked);
        var step = new SyncSession(state, Full).Handle(TestPhone.Hello(Phone, SyncListenerTests.PhoneKey, "UFFSU1RVVldYWVpbXF1eXw", 1796745900000, "", 0, 5));
        Assert.True(step.Close && step.Answer is null && !step.FailedLogin);
        Assert.Equal([Phone], asked);
        Assert.Null(reports.Last().Device);
    }

    [Fact]
    public void LoginWaitsAfterTenFailuresInAMinute()
    {
        var time = FixedTime.AtMs(1796745900000);
        var waits = new LoginWaits(time);
        var address = System.Net.IPAddress.Parse("192.168.1.50");
        for (var i = 0; i < 9; i++)
        {
            waits.Failed(address);
        }

        Assert.False(waits.IsWaiting(address));
        time.Now += TimeSpan.FromSeconds(61);
        waits.Failed(address);
        Assert.False(waits.IsWaiting(address));
        for (var i = 0; i < 9; i++)
        {
            waits.Failed(address);
        }

        Assert.True(waits.IsWaiting(address));
        Assert.False(waits.IsWaiting(System.Net.IPAddress.Parse("192.168.1.51")));
        time.Now += LoginWaits.Wait;
        Assert.False(waits.IsWaiting(address));
    }
}
