using System.Globalization;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Sync.Net;

/// <summary>A reminder as ring and check name it: its item's uid, and its moment as local wall time yyyy-MM-ddTHH:mm:ss.</summary>
public sealed record RingReminder(string Item, string At);

/// <summary>A reminder the phone asks the PC to show, with its item's record when the phone sent one.</summary>
/// <param name="Day">The day the reminder is for, when the phone said: a dose or a repeating item may have moved on from it since.</param>
/// <param name="FollowUp">Whether it's the one Not now or 10 more minutes brought back, when the phone said. A phone from before these says neither.</param>
public sealed record RingRequest(string Item, string At, SyncRecord? Record, DateOnly? Day = null, bool? FollowUp = null)
{
    /// <summary>The day the item was on, on the phone, when it rang: its record's due date. Null without one.</summary>
    public DateOnly? RecordDay =>
        Record is { IsGone: false } record && record.Groups.TryGetValue("schedule", out var schedule)
        && schedule.Value["due_date"] is JsonValue date && date.TryGetValue<string>(out var text)
        && DateOnly.TryParseExact(text, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var day)
            ? day
            : null;
}

/// <summary>Whether someone is at the PC (docs/design/sync-design.md 3), read on demand and kept nowhere.</summary>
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
