using System.Net;
using System.Security.Cryptography.X509Certificates;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// This device's sync, put together: its identity (sync.json), its secrets (sync.key, through an
/// <see cref="ISyncKeyStore"/>), the live pairing codes, and a listener that only runs between
/// <see cref="StartListening"/> and <see cref="StopListeningAsync"/>. Opening it listens on nothing.
/// </summary>
public sealed class SyncService : IAsyncDisposable
{
    private readonly string _identityPath;
    private readonly ISyncKeyStore _keys;
    private readonly ISyncStore _store;
    private readonly IPresence _presence;
    private readonly TimeProvider _time;
    private readonly SyncListenerOptions? _options;
    private readonly Action<string>? _log;
    private X509Certificate2 _certificate;
    private SyncListener? _listener;
    private (IPAddress? Address, IReadOnlyList<string>? Addresses, int? Port) _lastStart;

    private SyncService(string identityPath, ISyncKeyStore keys, ISyncStore store, IPresence presence, TimeProvider time,
        SyncListenerOptions? options, Action<string>? log, SyncIdentity identity, SyncSecrets secrets)
    {
        _identityPath = identityPath;
        _keys = keys;
        _store = store;
        _presence = presence;
        _time = time;
        _options = options;
        _log = log;
        Secrets = secrets;
        _certificate = SyncCertificate.Load(secrets.CertificatePfx);
        State = MakeState(identity);
    }

    /// <summary>What every session shares: the identity and member list, pairing codes, data and presence.</summary>
    public SyncListenerState State { get; private set; }

    public SyncIdentity Identity => State.Identity;

    public SyncPairing Pairing => State.Pairing;

    /// <summary>This device's device key and certificate. Never logged or shown.</summary>
    public SyncSecrets Secrets { get; private set; }

    public bool IsListening => _listener?.IsListening == true;

    /// <summary>A device paired. Raised on the session's thread.</summary>
    public event EventHandler<SyncMember>? Paired;

    /// <summary>The member list changed. Raised on the session's thread.</summary>
    public event EventHandler<SyncMemberList>? MembersChanged;

    /// <summary>A session ended, for status lines. Raised on the session's thread.</summary>
    public event EventHandler<SyncSessionReport>? SessionEnded;

    /// <summary>This PC's addresses now. Tests give their own.</summary>
    public Func<IReadOnlyList<string>> CurrentAddresses { get; set; } = SyncAddresses.Current;

    /// <summary>The port the listener got, or 0 while it isn't listening.</summary>
    public int Port => _listener?.Port ?? 0;

    /// <summary>
    /// Opens this device's sync in <paramref name="dataDirectory"/>, making a new group the first time. When sync.key
    /// can't be read here (another Windows user, another PC) the certificate can't be proved any more, so the group
    /// starts over and every device pairs again.
    /// </summary>
    /// <param name="device">This device's id: the one the data layer stamps with.</param>
    /// <param name="name">What phones call this device, such as "Desk PC".</param>
    public static SyncService Open(
        string dataDirectory,
        ISyncKeyStore keys,
        ISyncStore store,
        IPresence presence,
        string name,
        TimeProvider? time = null,
        SyncListenerOptions? options = null,
        Action<string>? log = null)
    {
        var identityPath = Path.Combine(dataDirectory, SyncIdentity.FileName);
        var secrets = keys.Load();
        var identity = SyncIdentity.Load(identityPath);
        if (secrets is null || identity is null || identity.Device != store.Device)
        {
            secrets ??= SyncSecrets.Create();
            keys.Save(secrets);
            using var certificate = SyncCertificate.Load(secrets.CertificatePfx);
            identity = SyncIdentity.NewGroup(store.Device, name, SyncCertificate.FingerprintOf(certificate));
            identity.Save(identityPath);
        }

        return new SyncService(identityPath, keys, store, presence, time ?? TimeProvider.System, options, log, identity, secrets);
    }

    /// <summary>
    /// Starts the listener on <paramref name="address"/> (every address when null) and the identity's port, or any
    /// free port if that one is taken, and records this device's addresses and port in the member list. Trial runs
    /// must never call this.
    /// </summary>
    /// <param name="addresses">The addresses to name in the member list and QR; this PC's own when null.</param>
    /// <param name="port">A port to ask for instead of the identity's.</param>
    public int StartListening(IPAddress? address = null, IReadOnlyList<string>? addresses = null, int? port = null)
    {
        if (_listener?.IsListening == true)
        {
            return _listener.Port;
        }

        _lastStart = (address, addresses, port);
        _listener = new SyncListener(State, _certificate, _options, _log);
        var got = _listener.Start(address, port ?? Identity.Port);
        NameEndpoint(got);
        return got;
    }

    /// <summary>
    /// Puts this device's addresses as they are now in the member list, for when the PC has moved to another network
    /// since it started listening. Phones get the list at their next sync. Returns whether they had changed.
    /// </summary>
    public bool RefreshAddresses()
    {
        if (!IsListening)
        {
            return false;
        }

        var before = Identity;
        NameEndpoint(Port);
        return !ReferenceEquals(before, Identity);
    }

    /// <summary>With no network at all the last addresses stay, since the PC often comes back to the same ones.</summary>
    private void NameEndpoint(int port)
    {
        var addresses = _lastStart.Addresses ?? CurrentAddresses();
        State.Update(identity => identity.WithEndpoint(addresses.Count == 0 && identity.Self is { } self ? self.Addresses : addresses, port));
    }

    public async Task StopListeningAsync()
    {
        if (_listener is not null)
        {
            await _listener.DisposeAsync().ConfigureAwait(false);
            _listener = null;
        }
    }

    /// <summary>A new pairing QR, live for 10 minutes, naming this device's addresses and the port it listens on.</summary>
    public string NewQr()
    {
        RefreshAddresses();
        var now = _time.GetUtcNow();
        var code = Pairing.NewQr(now);
        var self = Identity.Self!;
        return new PairInvite(
            1,
            Identity.Group,
            Identity.Device,
            Identity.Name,
            self.Pins[0],
            Base64Url.Encode(code.Key),
            Base64Url.Encode(code.Id),
            self.Addresses.Count > 0 ? self.Addresses : ["127.0.0.1"],
            self.Port ?? Identity.Port,
            code.Expires).Format();
    }

    /// <summary>A new typed code, live for 10 minutes: what to show, and the mDNS TXT t= to advertise while it's live.</summary>
    public (string Shown, string Find) NewTypedCode()
    {
        var (code, secrets) = Pairing.NewTyped(_time.GetUtcNow());
        return (TypedCode.Format(code), secrets.Find);
    }

    /// <summary>Remove on the PC: the device stops syncing at once, and any session it has open is closed.</summary>
    public void Remove(string device)
    {
        State.Update(identity => device == identity.Device ? identity : identity with { Members = identity.Members.Without(device) });
        _listener?.EndSessionsOf(device);
    }

    /// <summary>
    /// Start over: a new group id and a new certificate, and every other member removed, so every device pairs again.
    /// The listener, if running, is restarted on the new certificate.
    /// </summary>
    public async Task StartOverAsync(string name)
    {
        var wasListening = IsListening;
        await StopListeningAsync().ConfigureAwait(false);
        Secrets = SyncSecrets.Create();
        _keys.Save(Secrets);
        _certificate.Dispose();
        _certificate = SyncCertificate.Load(Secrets.CertificatePfx);
        var old = Identity;
        var fresh = SyncIdentity.NewGroup(old.Device, name, SyncCertificate.FingerprintOf(_certificate));
        var removed = old.Members.Devices.Where(device => device.Id != old.Device).Select(device => device with { Removed = true, Verifier = null });
        fresh = fresh with { Members = fresh.Members with { Version = old.Members.Version + 1, Devices = [.. fresh.Members.Devices, .. removed] } };
        fresh.Save(_identityPath);
        State = MakeState(fresh);
        if (wasListening)
        {
            StartListening(_lastStart.Address, _lastStart.Addresses, _lastStart.Port);
        }
    }

    public async ValueTask DisposeAsync()
    {
        await StopListeningAsync().ConfigureAwait(false);
        _certificate.Dispose();
    }

    private SyncListenerState MakeState(SyncIdentity identity)
    {
        var state = new SyncListenerState(identity, changed => changed.Save(_identityPath), _store, _presence, new SyncPairing(),
            SyncCertificate.FingerprintOf(_certificate), _time)
        {
            Log = _log,
        };
        state.Paired += (_, member) => Paired?.Invoke(this, member);
        state.MembersChanged += (_, members) => MembersChanged?.Invoke(this, members);
        state.SessionEnded += (_, report) => SessionEnded?.Invoke(this, report);
        if (_store is PcSyncStore pc)
        {
            // A note copy's title names the kind of device that lost, from the member list.
            pc.DeviceKind = stamp => state.Identity.Members.KindOfStamp(stamp) ?? (stamp == state.Identity.Device[..8] ? "pc" : "phone");
        }

        return state;
    }
}
