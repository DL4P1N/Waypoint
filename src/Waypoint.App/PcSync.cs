using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Threading.Tasks;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App;

/// <summary>How the last session with one phone went, for its row on Settings, Sync.</summary>
/// <param name="At">When it last synced, or null before it ever has.</param>
/// <param name="ClockApartMinutes">Set when the two clocks were more than 2 minutes apart then.</param>
/// <param name="Refused">Why the last try was turned away, or null.</param>
/// <param name="ClockFixed">That session found this PC's clock more than a day ahead and stamped its changes again.</param>
/// <param name="CutOff">The latest sync stopped partway, so <paramref name="At"/> is still the one before it.</param>
internal sealed record PhoneSeen(DateTimeOffset? At, long? ClockApartMinutes, string? Refused, bool ClockFixed = false, bool CutOff = false);

/// <summary>
/// Sync with a phone on this PC (docs/design/sync-design.md 7.2, T3): turning it on, pairing, the listener and the mDNS advert,
/// and what the Settings page shows. The listener runs only while a phone is paired or the Pair a phone window is open,
/// and never in a trial run. What the listener raises on its own threads is handed to the window's thread.
/// </summary>
internal sealed class PcSync : IAsyncDisposable
{
    public const string DefaultName = "My PC";
    public const string CursorFile = "sync-cursors.json";
    public const string SeenFile = "sync-seen.json";
    public const int MaxNameLength = 40;

    /// <summary>The note's key in sync-seen.json, the same word as the phones' problem key (docs/design/sync-design.md 2.8).</summary>
    private const string ClockFixedKey = "clock_fixed";
    private const string CutOffKey = "cut_off";

    private readonly string _folder;
    private readonly WaypointDatabase _database;
    private readonly Func<ISyncKeyStore> _keys;
    private readonly IPresence _presence;
    private readonly ISyncAdvertiser _advertiser;
    private readonly Action<Action> _post;
    private readonly Action<string> _log;
    private readonly object _gate = new();
    private SyncService? _service;
    private PcSyncStore? _store;
    private FileSystemWatcher? _profilesWatcher;
    private static readonly TimeSpan AddressesSettle = TimeSpan.FromSeconds(2);
    private System.Threading.Timer? _addressesSettle;
    private string? _typedFind;
    private bool _pairing;
    private volatile bool _held;

    /// <param name="listens">False in a trial run, which never listens or advertises.</param>
    /// <param name="post">Runs an action on the window's thread.</param>
    public PcSync(string folder, WaypointDatabase database, bool listens, IPresence presence, ISyncAdvertiser advertiser, Action<Action> post, Action<string>? log = null, Func<ISyncKeyStore>? keys = null)
    {
        _folder = folder;
        _database = database;
        Listens = listens;
        _presence = presence;
        _advertiser = advertiser;
        _post = post;
        _log = log ?? (_ => { });
        _keys = keys ?? (() => SyncKeys.ForThisUser(folder));
    }

    /// <summary>Where to listen: every address when null. Tests listen on loopback only, which Windows Firewall leaves alone.</summary>
    internal System.Net.IPAddress? ListenAddress { get; set; }

    /// <summary>A port to ask for instead of the usual 5281. Tests ask for any free one with 0.</summary>
    internal int? ListenPort { get; set; }

    /// <summary>Takes bank profiles to use from now on. Tests give their own, so the profiles every other test reads stay put.</summary>
    internal Action<Waypoint.Core.Budget.BankProfiles>? UseBankProfiles { get; set; }

    /// <summary>This PC's addresses now. Tests give their own.</summary>
    internal Func<IReadOnlyList<string>> Addresses { get; set; } = SyncAddresses.Current;

    /// <summary>settings.json couldn't be read, so the bedtime in use isn't the file's and isn't copied for the phone yet.</summary>
    public bool SettingsCouldNotBeRead { get; init; }

    /// <summary>Whether this copy may listen for a phone. A trial run never does.</summary>
    public bool Listens { get; }

    /// <summary>Sync has been turned on here: it has an identity and a group.</summary>
    public bool IsOn => _service is not null;

    public SyncService? Service => _service;

    public PcSyncStore? Store => _store;

    /// <summary>Set when sync.key couldn't be read when Waypoint started, so the group started over.</summary>
    public bool StartedOverOnOpen { get; private set; }

    /// <summary>What phones call this PC.</summary>
    public string Name => _service?.Identity.Name ?? DefaultName;

    /// <summary>
    /// The paired phones, not counting this PC, any removed, or one whose pairing was cut off before it ever logged
    /// in (docs/design/sync-design.md 2.3).
    /// </summary>
    public IReadOnlyList<SyncMember> Phones =>
        _service is { } service
            ? service.Identity.Members.Devices.Where(device => device.Id != service.Identity.Device && service.Identity.HasLoggedIn(device.Id)).ToList()
            : [];

    public bool HasPhone => Phones.Count > 0;

    /// <summary>
    /// Whether any phone could log in: a paired one, or one a code let in that hasn't logged in yet. The PC goes on
    /// listening for those too, since such a phone may have finished pairing on its side.
    /// </summary>
    private bool HasMember =>
        _service is { } service && service.Identity.Members.Devices.Any(device => device.Id != service.Identity.Device && !device.Removed);

    /// <summary>Listening now. Never in a trial run.</summary>
    public bool IsListening => _service?.IsListening == true;

    /// <summary>A phone used the code on show. Until it logs in, nothing says it's paired: the answer may not have reached it.</summary>
    public bool CodeUsed => _service?.Pairing.Codes.Any(code => code.PairedWith is not null) == true;

    /// <summary>The Pair a phone window is open.</summary>
    public bool IsPairing => _pairing;

    /// <summary>Something on the Settings page may need showing again. Raised on the window's thread.</summary>
    public event Action? Changed;

    /// <summary>A phone paired. Raised on the window's thread.</summary>
    public event Action<SyncMember>? Paired;

    /// <summary>A merge changed rows here. Raised on the window's thread.</summary>
    public event Action<SyncChangedEventArgs>? Merged;

    /// <summary>At startup: opens sync if it was turned on before, and listens if a phone is paired.</summary>
    public void OpenIfOn()
    {
        var identity = SyncIdentity.Load(Path.Combine(_folder, SyncIdentity.FileName));
        if (identity is null)
        {
            return;
        }

        StartedOverOnOpen = _keys().Load() is null;
        CopyBankProfiles(identity.Device);
        Open(identity.Device, identity.Name);
        if (StartedOverOnOpen)
        {
            _log("sync.key couldn't be read here, so sync started over.");
        }

        ListenIfNeeded();
    }

    /// <summary>
    /// Turns sync on (docs/design/sync-design.md 1.7): writes the bedtime in use into preferences so the phone gets it, then gives every row its uid and makes the change log. Slow on a large database, so it's run off the
    /// window's thread.
    /// </summary>
    public void TurnOn(string name, BedtimeSettings fileBedtime)
    {
        if (IsOn)
        {
            return;
        }

        if (SettingsCouldNotBeRead)
        {
            SyncSettingsCopy.Wait(_database);
        }
        else
        {
            SyncSettingsCopy.Copy(_database, fileBedtime);
        }

        var device = SyncCrypto.NewDeviceId();
        CopyBankProfiles(device);
        Open(device, CleanName(name) ?? DefaultName);
    }

    /// <summary>
    /// The Pair a phone window opened: listens (unless this is a trial run) and gives a new QR code's text, live for
    /// 10 minutes.
    /// </summary>
    public string BeginPairing()
    {
        var service = _service ?? throw new InvalidOperationException("Turn sync on first.");
        _pairing = true;
        ListenIfNeeded();
        var qr = service.NewQr();
        Advertise();
        return qr;
    }

    /// <summary>A new typed code for "Show the code as text", said in the mDNS advert while it's live.</summary>
    public string NewTypedCode()
    {
        var service = _service ?? throw new InvalidOperationException("Turn sync on first.");
        var (shown, find) = service.NewTypedCode();
        lock (_gate)
        {
            _typedFind = find;
        }

        Advertise();
        return shown;
    }

    /// <summary>The window closed: every code stops working, and the listener stops unless a phone is paired.</summary>
    public async Task EndPairingAsync()
    {
        _pairing = false;
        _service?.Pairing.Cancel();
        lock (_gate)
        {
            _typedFind = null;
        }

        await StopIfUnneededAsync();
        Advertise();
    }

    /// <summary>Remove: the phone stops syncing at once.</summary>
    public async Task RemoveAsync(string device)
    {
        _service?.Remove(device);
        await StopIfUnneededAsync();
        Advertise();
        Changed?.Invoke();
    }

    /// <summary>Start over: a new group and certificate, every phone removed. Nothing is deleted.</summary>
    public async Task StartOverAsync()
    {
        if (_service is not { } service)
        {
            return;
        }

        await service.StartOverAsync(service.Identity.Name);
        await StopIfUnneededAsync();
        Advertise();
        Changed?.Invoke();
    }

    /// <summary>Renames this PC for its phones. They see the new name at their next sync. Returns why it wasn't, or null.</summary>
    public string? Rename(string name)
    {
        if (CleanName(name) is not { } clean)
        {
            return "Give this PC a name, like Desk PC.";
        }

        if (clean.Length > MaxNameLength)
        {
            return $"Keep the name under {MaxNameLength} characters.";
        }

        if (_service is { } service)
        {
            service.State.Update(identity => identity.Name == clean ? identity : identity with
            {
                Name = clean,
                Members = identity.Self is { } self ? identity.Members.With(self with { Name = clean }) : identity.Members,
            });
        }

        Changed?.Invoke();
        return null;
    }

    /// <summary>How the last session with a device went, kept beside the database so it outlasts a restart.</summary>
    public PhoneSeen SeenOf(string device)
    {
        var json = ReadSeen()[device];
        return json is JsonObject seen
            ? new PhoneSeen(
                seen["at"] is JsonValue at && DateTimeOffset.TryParse(at.GetValue<string>(), CultureInfo.InvariantCulture, DateTimeStyles.None, out var time) ? time : null,
                seen["clock"] is JsonValue clock ? clock.GetValue<long>() : null,
                seen["refused"] is JsonValue refused ? refused.GetValue<string>() : null,
                seen[ClockFixedKey] is JsonValue fixedNow && fixedNow.GetValue<bool>(),
                seen[CutOffKey] is JsonValue cutOff && cutOff.GetValue<bool>())
            : new PhoneSeen(null, null, null);
    }

    /// <summary>
    /// Stops for a restore, and stays stopped until Waypoint has started again. It ends only once every session with a
    /// phone has, so nothing from a phone is written after the restore has looked at what's there.
    /// </summary>
    public Task HoldForRestoreAsync()
    {
        _held = true;
        if (_profilesWatcher is { } watcher)
        {
            watcher.EnableRaisingEvents = false;
        }

        return StopAsync();
    }

    /// <summary>Stops listening and advertising, for closing or a restore.</summary>
    public async Task StopAsync()
    {
        _advertiser.Stop();
        if (_service is { } service)
        {
            await service.StopListeningAsync();
        }
    }

    public async ValueTask DisposeAsync()
    {
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged -= OnNetworkAddressChanged;
        _addressesSettle?.Dispose();
        _profilesWatcher?.Dispose();
        _advertiser.Dispose();
        if (_service is { } service)
        {
            await service.DisposeAsync();
        }
    }

    /// <summary>A name as typed, tidied, or null when nothing is left.</summary>
    public static string? CleanName(string? name)
    {
        var kept = new string((name ?? "").Where(c => !char.IsControl(c)).ToArray()).Trim();
        return kept.Length == 0 ? null : kept;
    }

    private void Open(string device, string name)
    {
        var store = new PcSyncStore(_database, device, Path.Combine(_folder, CursorFile)) { Log = _log };
        var service = SyncService.Open(_folder, _keys(), store, _presence, name, log: _log);
        store.Changed += (_, change) => _post(() => Merged?.Invoke(change));
        _store = store;
        service.CurrentAddresses = () => Addresses();
        _service = service;
        Hook(service);
        WatchAddresses();
        WatchBankProfiles();
    }

    /// <summary>
    /// Copies bank-profiles.json into the synced preference the phone reads, when it changed (docs/design/sync-design.md 1.9).
    /// The file here is the source, and is never written from sync.
    /// </summary>
    /// <param name="device">This PC's sync device while sync is being opened, before the service has it.</param>
    internal void CopyBankProfiles(string? device = null)
    {
        device ??= _service?.Identity.Device;
        if (_held || device is null)
        {
            return;
        }

        try
        {
            var waited = BankProfilesWait;
            if (BankProfilesSync.Copy(_database, _folder, device, UseBankProfiles) is { } said)
            {
                _log(said);
            }

            if (waited != BankProfilesWait)
            {
                Changed?.Invoke();
            }
        }
        catch (Microsoft.Data.Sqlite.SqliteException exception)
        {
            _log($"The bank profiles couldn't be copied for the phone: {exception.Message}");
        }
    }

    /// <summary>The copy of the bank profiles for the phones is kept and this PC has no file, as after a backup set it up.</summary>
    public bool BankProfilesWait
    {
        get
        {
            try
            {
                return BankProfilesSync.Waits(_database, _folder);
            }
            catch (Microsoft.Data.Sqlite.SqliteException)
            {
                return false;
            }
        }
    }

    /// <summary>Makes bank-profiles.json from that copy, never over a file that's there, and says what happened.</summary>
    public string WriteBankProfilesBack()
    {
        try
        {
            var said = BankProfilesSync.WriteBack(_database, _folder, _service?.Identity.Device, UseBankProfiles);
            Changed?.Invoke();
            return said;
        }
        catch (Microsoft.Data.Sqlite.SqliteException exception)
        {
            return $"{Waypoint.Core.Budget.BankProfiles.FileName} couldn't be made: {exception.Message}";
        }
    }

    /// <summary>Follows edits to bank-profiles.json while sync is on, so the phone gets them without a restart.</summary>
    private void WatchBankProfiles()
    {
        if (_profilesWatcher is not null || !Directory.Exists(_folder))
        {
            return;
        }

        var watcher = new FileSystemWatcher(_folder, Waypoint.Core.Budget.BankProfiles.FileName)
        {
            NotifyFilter = NotifyFilters.LastWrite | NotifyFilters.FileName | NotifyFilters.Size | NotifyFilters.CreationTime,
        };
        FileSystemEventHandler changed = (_, _) => _post(() => CopyBankProfiles());
        watcher.Changed += changed;
        watcher.Created += changed;
        watcher.Deleted += changed;
        watcher.Renamed += (_, _) => _post(() => CopyBankProfiles());
        watcher.EnableRaisingEvents = true;
        _profilesWatcher = watcher;
    }

    /// <summary>
    /// Follows the PC to another network, such as a laptop opened somewhere else. Windows tells of one move several
    /// times over, so it's looked at once things have settled.
    /// </summary>
    private void WatchAddresses()
    {
        if (!Listens || _addressesSettle is not null)
        {
            return;
        }

        _addressesSettle = new System.Threading.Timer(_ => _post(AddressesChanged));
        System.Net.NetworkInformation.NetworkChange.NetworkAddressChanged += OnNetworkAddressChanged;
    }

    private void OnNetworkAddressChanged(object? sender, EventArgs e)
    {
        try
        {
            _addressesSettle?.Change(AddressesSettle, System.Threading.Timeout.InfiniteTimeSpan);
        }
        catch (ObjectDisposedException)
        {
            // Closing.
        }
    }

    /// <summary>Names this PC's new addresses to its phones, on the home network and in the member list.</summary>
    internal void AddressesChanged()
    {
        if (_service?.RefreshAddresses() == true)
        {
            Advertise();
        }
    }

    /// <summary>Follows the service's events, which keep coming through after Start over.</summary>
    private void Hook(SyncService service)
    {
        service.Paired += (_, member) => _post(() =>
        {
            lock (_gate)
            {
                _typedFind = null;
            }

            Advertise();
            Paired?.Invoke(member);
            Changed?.Invoke();
        });
        service.MembersChanged += (_, _) => _post(() => Changed?.Invoke());
        service.SessionEnded += (_, report) =>
        {
            if (report.Device is { } device)
            {
                Remember(device, report);
            }

            _post(() => Changed?.Invoke());
        };
    }

    private void ListenIfNeeded()
    {
        if (!Listens || _held || _service is not { } service || service.IsListening || !(HasMember || _pairing))
        {
            Advertise();
            return;
        }

        service.StartListening(ListenAddress, AddressesFromEnvironment(), ListenPort);
        Advertise();
    }

    private async Task StopIfUnneededAsync()
    {
        if (_service is { IsListening: true } service && !HasMember && !_pairing)
        {
            await service.StopListeningAsync();
        }
    }

    /// <summary>Says this PC is here while it listens, with t= while a typed code is live. Quiet otherwise.</summary>
    private void Advertise()
    {
        if (!Listens || _service is not { IsListening: true } service)
        {
            _advertiser.Stop();
            return;
        }

        string? find;
        lock (_gate)
        {
            find = _typedFind is not null && service.Pairing.AnyLive(DateTimeOffset.UtcNow) ? _typedFind : null;
        }

        var home = Addresses().FirstOrDefault(address => SyncAddresses.IsHome(System.Net.IPAddress.Parse(address)));
        _advertiser.Advertise(SyncAdvert.For(service.Identity, service.Port, find) with { Address = home });
    }

    /// <summary>
    /// WAYPOINT_SYNC_ADDRESSES, a comma list, names the addresses the QR and member list give instead of this PC's own.
    /// Only for trying pairing from an emulator, which reaches the PC at 10.0.2.2.
    /// </summary>
    private static IReadOnlyList<string>? AddressesFromEnvironment() =>
        Environment.GetEnvironmentVariable("WAYPOINT_SYNC_ADDRESSES") is { Length: > 0 } list
            ? list.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).Where(PairInvite.IsAddress).ToList()
            : null;

    private void Remember(string device, SyncSessionReport report)
    {
        lock (_gate)
        {
            var all = ReadSeen();
            var seen = all[device] as JsonObject ?? new JsonObject();
            if (report.Interrupted)
            {
                // It got in, so nothing refuses it, but the sync stopped partway: the time stays the last one that finished.
                seen[CutOffKey] = true;
                seen.Remove("refused");
            }
            else if (report.Refused is null && report.OnlyAsked)
            {
                // It got in to ring a reminder or to ask whether the PC is in use. That isn't a sync: the time stays the
                // last one that finished, and so does the note about one that didn't.
                seen.Remove("refused");
            }
            else if (report.Refused is null)
            {
                seen["at"] = DateTimeOffset.Now.ToString("O", CultureInfo.InvariantCulture);
                seen.Remove("refused");
                seen.Remove(CutOffKey);
            }
            else
            {
                seen["refused"] = report.Refused;
                seen.Remove(CutOffKey);
            }

            if (report.ClockApartMinutes is { } apart)
            {
                seen["clock"] = apart;
            }
            else if (report.Refused is null)
            {
                seen.Remove("clock");
            }

            // Said once: the next session that goes through has nothing to say about it.
            if (report.ClockFixed)
            {
                seen[ClockFixedKey] = true;
            }
            else if (report.Refused is null && !report.Interrupted)
            {
                seen.Remove(ClockFixedKey);
            }

            all[device] = seen;
            try
            {
                Waypoint.Core.Platform.DurableFile.WriteAllText(Path.Combine(_folder, SeenFile), all.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
            {
                _log($"Couldn't keep when a phone last synced: {exception.Message}");
            }
        }
    }

    private JsonObject ReadSeen()
    {
        var path = Path.Combine(_folder, SeenFile);
        try
        {
            return File.Exists(path) && JsonNode.Parse(File.ReadAllText(path)) is JsonObject json ? json : [];
        }
        catch (Exception exception) when (exception is IOException or JsonException or UnauthorizedAccessException)
        {
            return [];
        }
    }
}
