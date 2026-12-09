namespace Waypoint.Core.Sync.Net;

/// <summary>A reminder as ring and check name it: its item's uid, and its moment as local wall time yyyy-MM-ddTHH:mm:ss.</summary>
public sealed record RingReminder(string Item, string At);

/// <summary>A reminder the phone asks the PC to show, with its item's record when the phone sent one.</summary>
public sealed record RingRequest(string Item, string At, SyncRecord? Record);

/// <summary>Whether someone is at the PC (docs/sync-design.md 3), read on demand and kept nowhere.</summary>
/// <param name="IdleSeconds">Seconds since the last keyboard, mouse or controller input.</param>
/// <param name="Locked">The Windows session is locked.</param>
/// <param name="Showing">The reminder cards the PC is showing now.</param>
public sealed record PresenceReading(long IdleSeconds, bool Locked, IReadOnlyList<RingReminder> Showing)
{
    /// <summary>Input in the last 2 minutes, and not locked.</summary>
    public const long InUseSeconds = 120;

    public bool InUse => IdleSeconds < InUseSeconds && !Locked;
}

/// <summary>What check says of one reminder.</summary>
public enum ReminderState
{
    /// <summary>The card was answered on the PC (Done, Not now, or the like). The answer arrives by sync.</summary>
    Answered,

    /// <summary>The card is still up.</summary>
    Showing,

    /// <summary>Anything else: closed without an answer, or never shown.</summary>
    NotShowing,
}

/// <summary>
/// The PC app's side of the reminder hand-off. The real one (T3) reads idle time and the lock state and owns the cards;
/// tests use a fake.
/// </summary>
public interface IPresence
{
    PresenceReading Read();

    /// <summary>Shows the cards now, without waiting for the PC's own check. Called only while in use.</summary>
    void Show(IReadOnlyList<RingRequest> reminders);

    ReminderState StateOf(RingReminder reminder);
}

/// <summary>No one is ever at it: for a host with no screen, such as the server, where the phone always rings.</summary>
public sealed class NobodyPresence : IPresence
{
    public PresenceReading Read() => new(long.MaxValue / 2, Locked: true, []);

    public void Show(IReadOnlyList<RingRequest> reminders)
    {
    }

    public ReminderState StateOf(RingReminder reminder) => ReminderState.NotShowing;
}
