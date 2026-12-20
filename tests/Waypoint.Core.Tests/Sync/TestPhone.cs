using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Text.Json.Nodes;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// A client in the tests that does what the phone's TlsConnector and SyncClient do: a raw TLS socket that trusts the
/// listener only when its certificate's SHA-256 is the pin, and framed messages in turn.
/// </summary>
internal sealed class TestPhone : IAsyncDisposable
{
    private readonly TcpClient _tcp;
    private readonly SslStream _tls;

    private TestPhone(TcpClient tcp, SslStream tls)
    {
        _tcp = tcp;
        _tls = tls;
    }

    /// <summary>Connects and handshakes. Throws AuthenticationException when the certificate isn't the pin.</summary>
    public static async Task<TestPhone> ConnectAsync(int port, byte[]? pin, Action<byte[]>? seen = null)
    {
        var tcp = new TcpClient();
        await tcp.ConnectAsync("127.0.0.1", port);
        var tls = new SslStream(tcp.GetStream(), leaveInnerStreamOpen: false, (_, certificate, _, _) =>
        {
            var fingerprint = SyncCrypto.Fingerprint(certificate!.GetRawCertData());
            seen?.Invoke(fingerprint);
            return pin is not null && SyncCrypto.Same(pin, fingerprint);
        });
        try
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(10));
            await tls.AuthenticateAsClientAsync(new SslClientAuthenticationOptions
            {
                TargetHost = "waypoint",
                EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13,
            }, timeout.Token);
        }
        catch
        {
            tls.Dispose();
            tcp.Dispose();
            throw;
        }

        return new TestPhone(tcp, tls);
    }

    public Task SendAsync(JsonObject message) => SyncFrames.WriteAsync(_tls, message, CancellationToken.None);

    public async Task SendRawAsync(byte[] bytes)
    {
        await _tls.WriteAsync(bytes);
        await _tls.FlushAsync();
    }

    /// <summary>
    /// The next answer, or null once the listener has closed the connection. The wait is long enough for a busy machine,
    /// and shorter than the listener's usual 30 seconds idle, so a connection it only closed for that still fails a test.
    /// </summary>
    public async Task<JsonObject?> ReceiveAsync(TimeSpan? wait = null)
    {
        using var timeout = new CancellationTokenSource(wait ?? TimeSpan.FromSeconds(25));
        try
        {
            var frame = await SyncFrames.ReadAsync(_tls, timeout.Token);
            return frame.Message;
        }
        catch (IOException)
        {
            return null;
        }
    }

    /// <summary>Sends and reads the answer.</summary>
    public async Task<JsonObject?> AskAsync(JsonObject message)
    {
        await SendAsync(message);
        return await ReceiveAsync();
    }

    public async ValueTask DisposeAsync()
    {
        await _tls.DisposeAsync();
        _tcp.Dispose();
    }

    // The phone's messages, field for field as SyncMessages.kt builds them.
    public static JsonObject Hello(string device, byte[] key, string epoch, long clock, string yoursEpoch, long yoursSeq, int membersVersion) => new()
    {
        ["type"] = "hello",
        ["protocol"] = 1,
        ["schema"] = 1,
        ["device"] = device,
        ["key"] = Base64Url.Encode(key),
        ["epoch"] = epoch,
        ["clock"] = clock,
        ["yours"] = new JsonObject { ["epoch"] = yoursEpoch, ["seq"] = yoursSeq },
        ["members_version"] = membersVersion,
        ["app"] = "1.0",
    };

    public static JsonObject Pair(string device, string name, byte[] verifier, byte[] pairingId, byte[] proof) => new()
    {
        ["type"] = "pair",
        ["protocol"] = 1,
        ["device"] = device,
        ["name"] = name,
        ["kind"] = "phone",
        ["verifier"] = Base64Url.Encode(verifier),
        ["pairing"] = Base64Url.Encode(pairingId),
        ["proof"] = Base64Url.Encode(proof),
    };

    public static JsonObject Push(JsonArray records, long through, bool more) => new() { ["type"] = "push", ["records"] = records, ["through"] = through, ["more"] = more };

    public static JsonObject Pull(string epoch, long since, int max) => new() { ["type"] = "pull", ["since"] = since, ["epoch"] = epoch, ["max"] = max };

    public static JsonObject Bye() => new() { ["type"] = "bye" };
}
