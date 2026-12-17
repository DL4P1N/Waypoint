using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography.X509Certificates;

namespace Waypoint.Core.Sync.Net;

/// <summary>The listener's limits (docs/design/sync-design.md 2.1). Tests shorten them.</summary>
public sealed record SyncListenerOptions
{
    /// <summary>Sessions at once. One more is turned away at the door.</summary>
    public int MaxSessions { get; init; } = 4;

    /// <summary>Time to finish the TLS handshake and send the first message.</summary>
    public TimeSpan FirstMessage { get; init; } = TimeSpan.FromSeconds(10);

    /// <summary>Time to send each whole message after that, and to take each answer.</summary>
    public TimeSpan Idle { get; init; } = TimeSpan.FromSeconds(30);

    /// <summary>The longest a session may last.</summary>
    public TimeSpan SessionLimit { get; init; } = TimeSpan.FromMinutes(10);
}

/// <summary>
/// Takes sync sessions on one TCP port, over TLS 1.2 or 1.3 with this device's certificate, asking for no client
/// certificate (docs/design/sync-design.md 2.1, 2.4). Each connection runs a <see cref="SyncSession"/>. Nothing listens until
/// <see cref="Start"/>.
/// </summary>
public sealed class SyncListener(SyncListenerState state, X509Certificate2 certificate, SyncListenerOptions? options = null, Action<string>? log = null)
    : IAsyncDisposable
{
    private readonly SyncListenerOptions _options = options ?? new SyncListenerOptions();
    private readonly CancellationTokenSource _stopping = new();
    private readonly List<Task> _sessions = [];
    private TcpListener? _listener;
    private SslStreamCertificateContext? _context;
    private Task? _accepting;
    private int _active;

    public SyncListenerState State => state;

    public LoginWaits Waits { get; } = new(state.Time);

    /// <summary>The port in use, once started. When the one asked for is taken, any free port.</summary>
    public int Port { get; private set; }

    public int ActiveSessions => Volatile.Read(ref _active);

    public bool IsListening => _listener is not null;

    /// <summary>
    /// Starts listening on <paramref name="address"/> (every address, IPv4 and IPv6, when null) and
    /// <paramref name="port"/>, or any free port if that one is taken. Returns the port.
    /// </summary>
    public int Start(IPAddress? address = null, int port = SyncIdentity.DefaultPort)
    {
        if (_listener is not null)
        {
            return Port;
        }

        _context ??= SslStreamCertificateContext.Create(certificate, null, offline: true);
        _listener = Bind(address, port) ?? Bind(address, 0)!;
        Port = ((IPEndPoint)_listener.LocalEndpoint).Port;
        _accepting = Task.Run(AcceptAsync);
        log?.Invoke($"Sync is listening on port {Port}.");
        return Port;
    }

    public async Task StopAsync()
    {
        if (_listener is null)
        {
            return;
        }

        await _stopping.CancelAsync().ConfigureAwait(false);
        _listener.Stop();
        if (_accepting is not null)
        {
            await _accepting.ConfigureAwait(false);
        }

        Task[] running;
        lock (_sessions)
        {
            running = _sessions.ToArray();
        }

        await Task.WhenAll(running).ConfigureAwait(false);
        _listener.Dispose();
        _listener = null;
    }

    public async ValueTask DisposeAsync()
    {
        await StopAsync().ConfigureAwait(false);
        _stopping.Dispose();
    }

    private static TcpListener? Bind(IPAddress? address, int port)
    {
        var listener = address is null ? new TcpListener(IPAddress.IPv6Any, port) : new TcpListener(address, port);
        if (address is null)
        {
            listener.Server.DualMode = true;
        }

        try
        {
            listener.Start();
            return listener;
        }
        catch (SocketException exception) when (port != 0 && exception.SocketErrorCode is SocketError.AddressAlreadyInUse or SocketError.AccessDenied)
        {
            listener.Dispose();
            return null;
        }
    }

    private async Task AcceptAsync()
    {
        while (!_stopping.IsCancellationRequested)
        {
            TcpClient client;
            try
            {
                client = await _listener!.AcceptTcpClientAsync(_stopping.Token).ConfigureAwait(false);
            }
            catch (Exception exception) when (exception is OperationCanceledException or ObjectDisposedException or SocketException)
            {
                if (_stopping.IsCancellationRequested)
                {
                    return;
                }

                // A connection that broke while it was being taken. Pause a moment so a socket in trouble can't spin.
                await Task.Delay(50).ConfigureAwait(false);
                continue;
            }

            var remote = ((IPEndPoint)client.Client.RemoteEndPoint!).Address;
            if (remote.IsIPv4MappedToIPv6)
            {
                remote = remote.MapToIPv4();
            }

            if (Waits.IsWaiting(remote))
            {
                client.Dispose();
                continue;
            }

            if (Interlocked.Increment(ref _active) > _options.MaxSessions)
            {
                Interlocked.Decrement(ref _active);
                client.Dispose();
                log?.Invoke("A sync session was turned away: 4 are already running.");
                continue;
            }

            var session = Task.Run(() => RunAsync(client, remote));
            lock (_sessions)
            {
                _sessions.RemoveAll(task => task.IsCompleted);
                _sessions.Add(session);
            }
        }
    }

    private async Task RunAsync(TcpClient client, IPAddress remote)
    {
        var session = new SyncSession(state);
        using var whole = CancellationTokenSource.CreateLinkedTokenSource(_stopping.Token);
        whole.CancelAfter(_options.SessionLimit);
        var stream = new SslStream(client.GetStream(), leaveInnerStreamOpen: false);
        try
        {
            Frame frame;
            using (var first = CancellationTokenSource.CreateLinkedTokenSource(whole.Token))
            {
                first.CancelAfter(_options.FirstMessage);
                try
                {
                    await stream.AuthenticateAsServerAsync(
                        new SslServerAuthenticationOptions
                        {
                            ServerCertificateContext = _context,
                            ClientCertificateRequired = false,
                            EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13,
                            CertificateRevocationCheckMode = X509RevocationMode.NoCheck,
                        },
                        first.Token).ConfigureAwait(false);
                }
                catch (Exception exception) when (exception is AuthenticationException or IOException or OperationCanceledException)
                {
                    // A phone that ended the handshake itself, such as one learning the certificate for a typed code,
                    // or anything that isn't a phone at all. Not a failed login.
                    return;
                }

                frame = await SyncFrames.ReadAsync(stream, first.Token).ConfigureAwait(false);
            }

            while (frame.End == FrameEnd.Message)
            {
                var step = session.Handle(frame.Message!);
                if (step.FailedLogin)
                {
                    Waits.Failed(remote);
                }

                if (step.Answer is not null)
                {
                    using var writing = CancellationTokenSource.CreateLinkedTokenSource(whole.Token);
                    writing.CancelAfter(_options.Idle);
                    await SyncFrames.WriteAsync(stream, step.Answer, writing.Token).ConfigureAwait(false);
                }

                if (step.Close)
                {
                    return;
                }

                using var idle = CancellationTokenSource.CreateLinkedTokenSource(whole.Token);
                idle.CancelAfter(_options.Idle);
                frame = await SyncFrames.ReadAsync(stream, idle.Token).ConfigureAwait(false);
            }

            if (frame.End is not (FrameEnd.Clean or FrameEnd.Incomplete))
            {
                log?.Invoke($"A sync session was closed: {frame.End}.");
            }
        }
        catch (OperationCanceledException)
        {
            log?.Invoke(_stopping.IsCancellationRequested ? "A sync session was closed: sync stopped." : "A sync session was closed: it went quiet or ran too long.");
        }
        catch (IOException)
        {
            // The connection broke.
        }
        catch (Exception exception)
        {
            log?.Invoke($"A sync session failed: {exception.GetType().Name}.");
        }
        finally
        {
            session.End();
            await stream.DisposeAsync().ConfigureAwait(false);
            client.Dispose();
            Interlocked.Decrement(ref _active);
        }
    }
}
