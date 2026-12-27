using System.Diagnostics;
using System.Net;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json.Nodes;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// The listener over real TLS on loopback (docs/design/sync-design.md 7.2, T2): pins, logins, pairing codes, the limits and
/// the waits. Every key, id and name is made up.
/// </summary>
public sealed class SyncListenerTests
{
    internal const string Pc = "3f2a9c1b5d4e4a7f9b216c8d0e1f2a3b";
    internal const string Phone = "77d0e1aa2b3c4d5e8f60718293a4b5c6";
    internal static readonly byte[] PhoneKey = Enumerable.Range(0, 32).Select(i => (byte)i).ToArray();
    private static readonly SyncCertificateHolder Shared = new();

    /// <summary>One certificate for the whole class: making one takes a moment.</summary>
    private sealed class SyncCertificateHolder
    {
        public byte[] Pfx { get; } = SyncCertificate.CreatePfx();
    }

    /// <summary>A listener on loopback with a paired phone, a live QR code, a memory feed and a fake presence.</summary>
    private sealed class Rig : IAsyncDisposable
    {
        private readonly List<SyncSessionReport> _reports = [];

        public Rig(SyncListenerOptions? options = null)
        {
            Certificate = SyncCertificate.Load(Shared.Pfx);
            Pin = SyncCertificate.FingerprintOf(Certificate);
            Time = new FixedTime(DateTimeOffset.UtcNow);
            Store = new MemoryFeedStore(Pc, "QEFCQ0RFRkdISUpLTE1OTw");
            Code = new PairingCode([1, 2, 3, 4, 5, 6, 7, 8], Enumerable.Range(0xa0, 32).Select(i => (byte)i).ToArray(), Time.Now.AddMinutes(10).ToUnixTimeSeconds(), typed: false);
            Pairing.Put(Code);
            var identity = SyncIdentity.NewGroup(Pc, "Desk PC", Pin);
            identity = identity with
            {
                Members = identity.Members.With(new SyncMember(Phone, "Test phone", "phone", Base64Url.Encode(SyncCrypto.Verifier(PhoneKey)), [], [], null, false)),
            };
            State = new SyncListenerState(identity, null, Store, Presence, Pairing, Pin, Time);
            State.SessionEnded += (_, report) =>
            {
                lock (_reports)
                {
                    _reports.Add(report);
                }
            };
            Listener = new SyncListener(State, Certificate, options ?? new SyncListenerOptions());
            Port = Listener.Start(IPAddress.Loopback, 0);
        }

        public X509Certificate2 Certificate { get; }
        public byte[] Pin { get; }
        public FixedTime Time { get; }
        public MemoryFeedStore Store { get; }
        public FakePresence Presence { get; } = new() { IdleSeconds = 5 };
        public SyncPairing Pairing { get; } = new();
        public PairingCode Code { get; }
        public SyncListenerState State { get; }
        public SyncListener Listener { get; }
        public int Port { get; }

        public IReadOnlyList<SyncSessionReport> Reports
        {
            get
            {
                lock (_reports)
                {
                    return _reports.ToList();
                }
            }
        }

        public Task<TestPhone> ConnectAsync(Action<byte[]>? seen = null) => TestPhone.ConnectAsync(Port, Pin, seen);

        public JsonObject Hello(byte[]? key = null) =>
            TestPhone.Hello(Phone, key ?? PhoneKey, "UFFSU1RVVldYWVpbXF1eXw", Time.Now.ToUnixTimeMilliseconds(), "", 0, State.Identity.Members.Version);

        /// <summary>A new phone's pair message for the live QR code, its proof made with <paramref name="key"/>.</summary>
        public JsonObject PairNew(string device, byte[]? key = null)
        {
            var verifier = SyncCrypto.Verifier(PhoneKey);
            var group = Base64Url.Decode(State.Identity.Group)!;
            var proof = SyncCrypto.PhoneProof(key ?? Code.Key, Code.Id, group, Pin, Convert.FromHexString(device), verifier);
            return TestPhone.Pair(device, "Made up phone", verifier, Code.Id, proof);
        }

        public async Task SettledAsync(int reports)
        {
            await Eventually(() => Reports.Count >= reports && Listener.ActiveSessions == 0);
        }

        public async ValueTask DisposeAsync()
        {
            await Listener.DisposeAsync();
            Certificate.Dispose();
        }
    }

    /// <summary>Checks again until it's true. The limit is only so a hung test fails rather than hangs.</summary>
    internal static async Task Eventually(Func<bool> condition) =>
        Assert.True(await Waits.Until(condition, every: 20), "It didn't happen in time.");

    [Fact]
    public async Task AKnownPhoneLogsInOverTls()
    {
        await using var rig = new Rig();
        await using var phone = await rig.ConnectAsync();
        var welcome = await phone.AskAsync(rig.Hello());
        Assert.Equal("welcome", welcome!["type"]!.GetValue<string>());
        Assert.Equal(Pc, welcome["device"]!.GetValue<string>());
        Assert.True(welcome["presence"]!["in_use"]!.GetValue<bool>());
    }

    [Fact]
    public async Task APushTheConnectionBreaksOffIsReportedAsCutOff()
    {
        await using var rig = new Rig();
        await using (var phone = await rig.ConnectAsync())
        {
            await phone.AskAsync(rig.Hello());
            var took = await phone.AskAsync(TestPhone.Push([], 1, more: true));
            Assert.Equal("took", took!["type"]!.GetValue<string>());
        }

        await rig.SettledAsync(1);
        var report = Assert.Single(rig.Reports);
        Assert.Equal(Phone, report.Device);
        Assert.Null(report.Refused);
        Assert.True(report.Interrupted);
        Assert.Empty(rig.Store.Cursors);
    }

    [Fact]
    public async Task AWrongPinFailsBeforeAnythingIsSent()
    {
        await using var rig = new Rig();
        byte[]? seen = null;
        await Assert.ThrowsAsync<AuthenticationException>(() => TestPhone.ConnectAsync(rig.Port, new byte[32], fingerprint => seen = fingerprint));

        await rig.SettledAsync(1);
        Assert.Equal(rig.Pin, seen);
        var report = Assert.Single(rig.Reports);
        Assert.Null(report.Device);
        Assert.Null(report.Refused);
        Assert.False(rig.Listener.Waits.IsWaiting(IPAddress.Loopback));
        Assert.Empty(rig.Store.Cursors);
    }

    [Fact]
    public async Task AWrongKeyIsRefusedAndTheSessionCloses()
    {
        await using var rig = new Rig();
        await using var phone = await rig.ConnectAsync();
        var answer = await phone.AskAsync(rig.Hello(new byte[32]));
        JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "unknown" }, answer);
        Assert.Null(await phone.ReceiveAsync());
    }

    [Fact]
    public async Task AUsedCodeFails()
    {
        await using var rig = new Rig();
        await using (var first = await rig.ConnectAsync())
        {
            Assert.Equal("paired", (await first.AskAsync(rig.PairNew("0a0b0c0d0e0f40112233445566778899")))!["type"]!.GetValue<string>());
        }

        await using var second = await rig.ConnectAsync();
        JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "used" }, await second.AskAsync(rig.PairNew("1a0b0c0d0e0f40112233445566778899")));
        Assert.Null(await second.ReceiveAsync());
    }

    [Fact]
    public async Task AnExpiredCodeFails()
    {
        await using var rig = new Rig();
        rig.Time.Now = DateTimeOffset.FromUnixTimeSeconds(rig.Code.Expires);
        await using var phone = await rig.ConnectAsync();
        JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "expired" }, await phone.AskAsync(rig.PairNew("0a0b0c0d0e0f40112233445566778899")));
    }

    [Fact]
    public async Task FiveWrongProofsBurnTheCode()
    {
        await using var rig = new Rig();
        for (var i = 0; i < 5; i++)
        {
            await using var guess = await rig.ConnectAsync();
            JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "proof" }, await guess.AskAsync(rig.PairNew("0a0b0c0d0e0f40112233445566778899", new byte[32])));
        }

        Assert.True(rig.Code.Used);
        await using var phone = await rig.ConnectAsync();
        JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "used" }, await phone.AskAsync(rig.PairNew("0a0b0c0d0e0f40112233445566778899")));
        Assert.Null(rig.State.Identity.Members.Find("0a0b0c0d0e0f40112233445566778899"));
    }

    [Fact]
    public async Task AnOversizedLengthClosesTheSession()
    {
        await using var rig = new Rig();
        await using var phone = await rig.ConnectAsync();
        await phone.SendRawAsync([0x00, 0x80, 0x00, 0x01]);
        Assert.Null(await phone.ReceiveAsync());
        await rig.SettledAsync(1);
        await StillServes(rig);
    }

    [Fact]
    public async Task BadJsonClosesTheSession()
    {
        await using var rig = new Rig();
        await using var phone = await rig.ConnectAsync();
        Assert.NotNull(await phone.AskAsync(rig.Hello()));
        await phone.SendRawAsync(SyncFrames.Encode("{\"type\":\"pull\","));
        Assert.Null(await phone.ReceiveAsync());
        await rig.SettledAsync(1);
        Assert.Equal(Phone, rig.Reports.Single().Device);
        await StillServes(rig);
    }

    [Fact]
    public async Task ASlowSenderIsClosed()
    {
        // The limit starts when the listener takes the connection and covers the handshake too, so it's timed from before
        // that, and it's long enough for a busy machine's handshake.
        var limit = TimeSpan.FromSeconds(5);
        await using var rig = new Rig(new SyncListenerOptions { FirstMessage = limit });
        var watch = Stopwatch.StartNew();
        await using var phone = await rig.ConnectAsync();
        var hello = SyncFrames.Encode(rig.Hello());

        // Half the hello, then nothing more: the whole message has to arrive in time, not just some bytes.
        await phone.SendRawAsync(hello[..10]);
        Assert.Null(await phone.ReceiveAsync(Waits.Hung));
        Assert.True(watch.Elapsed > limit - TimeSpan.FromMilliseconds(500), $"It was closed after only {watch.Elapsed}.");
        await rig.SettledAsync(1);
        await StillServes(rig);
    }

    [Fact]
    public async Task ASenderThatTricklesBytesIsStillClosed()
    {
        await using var rig = new Rig(new SyncListenerOptions { Idle = TimeSpan.FromSeconds(1) });
        await using var phone = await rig.ConnectAsync();
        Assert.NotNull(await phone.AskAsync(rig.Hello()));

        // The whole message takes far longer than the limit, though no gap between its bytes does. A listener that went by
        // the gaps would read it all and answer, however fast or slow the machine is.
        var pull = SyncFrames.Encode(TestPhone.Pull("QEFCQ0RFRkdISUpLTE1OTw", 0, 500));
        var closed = false;
        for (var i = 0; i < pull.Length; i++)
        {
            try
            {
                await phone.SendRawAsync(pull[i..(i + 1)]);
            }
            catch (IOException)
            {
                closed = true;
                break;
            }

            await Task.Delay(200);
        }

        closed = closed || await phone.ReceiveAsync() is null;
        Assert.True(closed, "The listener waited for the whole trickle.");
    }

    [Fact]
    public async Task AnIdleConnectionIsClosed()
    {
        await using var rig = new Rig(new SyncListenerOptions { Idle = TimeSpan.FromSeconds(1) });
        await using var phone = await rig.ConnectAsync();

        // Timed from before the hello, since the limit can start before its answer is read here.
        var watch = Stopwatch.StartNew();
        Assert.NotNull(await phone.AskAsync(rig.Hello()));
        Assert.Null(await phone.ReceiveAsync());
        Assert.True(watch.Elapsed > TimeSpan.FromMilliseconds(900), $"It was closed after only {watch.Elapsed}.");
        await rig.SettledAsync(1);
        Assert.Equal(Phone, rig.Reports.Single().Device);
    }

    [Fact]
    public async Task FourSessionsAtOnceAndAFifthIsTurnedAway()
    {
        await using var rig = new Rig();
        var phones = new List<TestPhone>();
        for (var i = 0; i < 4; i++)
        {
            var phone = await rig.ConnectAsync();
            Assert.NotNull(await phone.AskAsync(rig.Hello()));
            phones.Add(phone);
        }

        Assert.Equal(4, rig.Listener.ActiveSessions);
        await Assert.ThrowsAnyAsync<Exception>(async () =>
        {
            await using var fifth = await rig.ConnectAsync();
            Assert.NotNull(await fifth.AskAsync(rig.Hello()));
        });

        // The four still work, and once one ends there is room again.
        foreach (var phone in phones)
        {
            Assert.Equal("changes", (await phone.AskAsync(TestPhone.Pull("QEFCQ0RFRkdISUpLTE1OTw", 0, 500)))!["type"]!.GetValue<string>());
        }

        await phones[0].SendAsync(TestPhone.Bye());
        await phones[0].DisposeAsync();
        await Eventually(() => rig.Listener.ActiveSessions == 3);
        await using var later = await rig.ConnectAsync();
        Assert.NotNull(await later.AskAsync(rig.Hello()));
        foreach (var phone in phones.Skip(1))
        {
            await phone.DisposeAsync();
        }
    }

    [Fact]
    public async Task ConnectionsThatSayNothingDontKeepAPhoneOut()
    {
        await using var rig = new Rig(new SyncListenerOptions { FirstMessage = TimeSpan.FromMinutes(2) });
        var idle = new List<System.Net.Sockets.TcpClient>();
        try
        {
            // This phone is slow: half its hello is in before twenty idle connections come, and the rest after.
            await using var slow = await rig.ConnectAsync();
            var hello = SyncFrames.Encode(rig.Hello());
            await slow.SendRawAsync(hello[..10]);
            for (var i = 0; i < 20; i++)
            {
                var client = new System.Net.Sockets.TcpClient(new IPEndPoint(IPAddress.Parse("127.0.0.66"), 0));
                idle.Add(client);
                await client.ConnectAsync(IPAddress.Loopback, rig.Port);
            }

            await Eventually(() => rig.Listener.WaitingConnections == 5 && rig.Reports.Count == 16);
            await StillServes(rig);
            await slow.SendRawAsync(hello[10..]);
            Assert.Equal("welcome", (await slow.ReceiveAsync())!["type"]!.GetValue<string>());
        }
        finally
        {
            idle.ForEach(client => client.Dispose());
        }
    }

    [Fact]
    public async Task BeforeLoginOnlyAShortMessageIsTaken()
    {
        await using var rig = new Rig();
        await using (var phone = await rig.ConnectAsync())
        {
            await phone.SendRawAsync([0x00, 0x01, 0x00, 0x01]);
            Assert.Null(await phone.ReceiveAsync());
        }

        // A real pair and hello, even with a name longer than any phone's, are far inside it.
        var pair = rig.PairNew("0a0b0c0d0e0f40112233445566778899");
        pair["name"] = new string('\u00e9', 1000);
        Assert.InRange(SyncFrames.Encode(pair).Length, 1, SyncFrames.MaxLoginBytes / 8);
        Assert.InRange(SyncFrames.Encode(rig.Hello()).Length, 1, SyncFrames.MaxLoginBytes / 8);

        // Once logged in, a page can be much longer.
        await using var known = await rig.ConnectAsync();
        Assert.NotNull(await known.AskAsync(rig.Hello()));
        var push = TestPhone.Push([], 1, more: false);
        push["padding"] = new string('x', SyncFrames.MaxLoginBytes * 2);
        Assert.Equal("took", (await known.AskAsync(push))!["type"]!.GetValue<string>());
    }

    [Fact]
    public async Task RemovingADeviceClosesTheSessionItHasOpen()
    {
        await using var rig = new Rig();
        await using var phone = await rig.ConnectAsync();
        Assert.NotNull(await phone.AskAsync(rig.Hello()));
        rig.State.Update(identity => identity with { Members = identity.Members.Without(Phone) });
        rig.Listener.EndSessionsOf(Phone);

        Assert.Null(await phone.ReceiveAsync());
        await rig.SettledAsync(1);
        Assert.Equal("removed", rig.Reports.Single().Refused);
        await using var again = await rig.ConnectAsync();
        JsonSame.Equal(new JsonObject { ["type"] = "refused", ["reason"] = "removed" }, await again.AskAsync(rig.Hello()));
    }

    [Fact]
    public async Task TenFailedLoginsInAMinuteMakeThatAddressWait()
    {
        await using var rig = new Rig();
        for (var i = 0; i < LoginWaits.FailuresAllowed; i++)
        {
            await using var guess = await rig.ConnectAsync();
            Assert.Equal("refused", (await guess.AskAsync(rig.Hello(new byte[32])))!["type"]!.GetValue<string>());
        }

        Assert.True(rig.Listener.Waits.IsWaiting(IPAddress.Loopback));
        await Assert.ThrowsAnyAsync<Exception>(async () =>
        {
            await using var phone = await rig.ConnectAsync();
            Assert.NotNull(await phone.AskAsync(rig.Hello()));
        });

        rig.Time.Now += LoginWaits.Wait + TimeSpan.FromSeconds(1);
        await StillServes(rig);
    }

    [Fact]
    public async Task AFirstConnectionTheClientEndsItselfIsNotAFailedLogin()
    {
        await using var rig = new Rig();
        for (var i = 0; i < LoginWaits.FailuresAllowed + 2; i++)
        {
            byte[]? seen = null;
            await Assert.ThrowsAsync<AuthenticationException>(() => TestPhone.ConnectAsync(rig.Port, null, fingerprint => seen = fingerprint));
            Assert.Equal(rig.Pin, seen);

            // The client is done as soon as it turns the certificate down, but the listener only frees the session when
            // it reads that. Without this, a busy machine could leave four sessions still ending and the next connection
            // would be turned away at the door.
            await rig.SettledAsync(i + 1);
        }

        Assert.False(rig.Listener.Waits.IsWaiting(IPAddress.Loopback));
        await StillServes(rig);
    }

    [Fact]
    public async Task StoppingClosesSessionsAndListensOnNothing()
    {
        var rig = new Rig();
        var phone = await rig.ConnectAsync();
        Assert.NotNull(await phone.AskAsync(rig.Hello()));
        await rig.Listener.StopAsync();
        Assert.False(rig.Listener.IsListening);
        Assert.Null(await phone.ReceiveAsync());
        await Assert.ThrowsAnyAsync<Exception>(() => rig.ConnectAsync());
        await phone.DisposeAsync();
        await rig.DisposeAsync();
    }

    private static async Task StillServes(Rig rig)
    {
        await using var phone = await rig.ConnectAsync();
        Assert.Equal("welcome", (await phone.AskAsync(rig.Hello()))!["type"]!.GetValue<string>());
    }
}
