namespace Waypoint.Core.Sync.Net;

/// <summary>How one session went, for the app's status lines ("Synced at 3:15 PM", the clock note).</summary>
/// <param name="Device">The device that logged in, or null when none did.</param>
/// <param name="Merged">Records taken in from it.</param>
/// <param name="Sent">Records sent to it.</param>
/// <param name="ClockApartMinutes">Set when the two clocks are more than 2 minutes apart.</param>
/// <param name="Refused">Why it was turned away, or null.</param>
/// <param name="ClockFixed">This PC's clock had been more than a day ahead, and its changes were stamped again (2.8).</param>
/// <param name="Interrupted">
/// The session began a sync and stopped partway: a push with pages still to come, a pull with pages left, or a push
/// with neither a whole pull nor a bye after it, or a last page that couldn't be written. Nothing half sent was merged.
/// </param>
/// <param name="OnlyAsked">
/// The session neither synced nor paired: it logged in, and at most rang a reminder or checked whether the PC is in
/// use. It says nothing about when the device last synced, or whether its latest sync finished.
/// </param>
public sealed record SyncSessionReport(string? Device, int Merged, int Sent, long? ClockApartMinutes, string? Refused, bool ClockFixed = false, bool Interrupted = false, bool OnlyAsked = false);

/// <summary>
/// What every session on one listener shares: this device's identity and member list, the live pairing codes, the
/// data, whether someone is at the PC, and the clock. Changes to the identity are saved at once.
/// </summary>
public sealed class SyncListenerState
{
    public const int Protocol = 1;
    public const int Schema = 1;

    private readonly object _gate = new();
    private readonly Action<SyncIdentity>? _save;
    private readonly HashSet<string> _staging = new(StringComparer.Ordinal);
    private SyncIdentity _identity;

    /// <param name="save">Writes the identity when it changes, such as to sync.json. Null keeps it in memory.</param>
    public SyncListenerState(
        SyncIdentity identity,
        Action<SyncIdentity>? save,
        ISyncStore store,
        IPresence presence,
        SyncPairing pairing,
        byte[] fingerprint,
        TimeProvider? time = null)
    {
        _identity = identity;
        _save = save;
        Store = store;
        Presence = presence;
        Pairing = pairing;
        Fingerprint = fingerprint;
        Time = time ?? TimeProvider.System;
    }

    public ISyncStore Store { get; }
    public IPresence Presence { get; }
    public SyncPairing Pairing { get; }

    /// <summary>The SHA-256 of this listener's certificate, which pairing proofs cover.</summary>
    public byte[] Fingerprint { get; }

    public TimeProvider Time { get; }

    /// <summary>Hears of a record a session skipped because it can't be read, without its values.</summary>
    public Action<string>? Log { get; init; }

    public SyncIdentity Identity
    {
        get
        {
            lock (_gate)
            {
                return _identity;
            }
        }
    }

    /// <summary>A device paired. Raised on the session's thread.</summary>
    public event EventHandler<SyncMember>? Paired;

    /// <summary>The member list changed: a device paired, left, or the admin sent a new list.</summary>
    public event EventHandler<SyncMemberList>? MembersChanged;

    /// <summary>A session ended. Raised on the session's thread.</summary>
    public event EventHandler<SyncSessionReport>? SessionEnded;

    /// <summary>Changes the identity under the lock, saves it, and tells the app.</summary>
    public SyncIdentity Update(Func<SyncIdentity, SyncIdentity> change)
    {
        SyncIdentity changed;
        lock (_gate)
        {
            changed = change(_identity);
            if (ReferenceEquals(changed, _identity))
            {
                return changed;
            }

            _save?.Invoke(changed);
            _identity = changed;
        }

        MembersChanged?.Invoke(this, changed.Members);
        return changed;
    }

    /// <summary>
    /// Pages staged from one device belong to one session at a time: a second session from the same device can't mix
    /// its pages in, and a ring's record isn't merged in the middle of a push.
    /// </summary>
    internal bool TryTakeStaging(string device)
    {
        lock (_gate)
        {
            return _staging.Add(device);
        }
    }

    internal void ReleaseStaging(string device)
    {
        lock (_gate)
        {
            _staging.Remove(device);
        }
    }

    internal void RaisePaired(SyncMember member) => Paired?.Invoke(this, member);

    internal void RaiseEnded(SyncSessionReport report) => SessionEnded?.Invoke(this, report);
}
