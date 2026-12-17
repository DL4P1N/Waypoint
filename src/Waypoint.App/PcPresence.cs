using System;
using System.Collections.Generic;
using System.Linq;
using Microsoft.Win32;
using Waypoint.Core.Schedule;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App;

/// <summary>
/// Whether someone is at this PC, for a phone's reminder hand-off (docs/design/sync-design.md 3): the time since the last
/// keyboard, mouse or controller input, and whether Windows is locked. Both are read when a phone asks and kept
/// nowhere. It also knows which reminder cards are up, so a phone's 5-minute check can be answered.
/// </summary>
internal sealed class PcPresence : IPresence, IDisposable
{
    /// <summary>How long a card's state is remembered for a phone's checks, which stop after 2 hours.</summary>
    private static readonly TimeSpan KeptFor = TimeSpan.FromHours(3);

    private readonly IUserIdle _idle;
    private readonly Func<DateTime> _now;
    private readonly bool _watchesLock;
    private readonly object _gate = new();
    private readonly Dictionary<RingReminder, (ReminderState State, DateTime Since)> _cards = [];
    private bool _locked;

    /// <param name="idle">Keyboard, mouse and controller idle time.</param>
    /// <param name="watchLock">Follows Windows' lock and unlock. Tests set <see cref="Locked"/> instead.</param>
    public PcPresence(IUserIdle idle, Func<DateTime>? now = null, bool watchLock = true)
    {
        _idle = idle;
        _now = now ?? (() => DateTime.Now);
        _watchesLock = watchLock;
        if (watchLock)
        {
            SystemEvents.SessionSwitch += OnSessionSwitch;
        }
    }

    /// <summary>Runs a ring's cards on the window's thread. Set by the app; nothing shows until it is.</summary>
    public Action<IReadOnlyList<RingRequest>> ShowCards { get; set; } = _ => { };

    /// <summary>Whether the Windows session is locked now.</summary>
    public bool Locked
    {
        get
        {
            lock (_gate)
            {
                return _locked;
            }
        }

        set
        {
            lock (_gate)
            {
                _locked = value;
            }
        }
    }

    /// <summary>Under 2 minutes since the last input, and not locked.</summary>
    public bool InUse => Read().InUse;

    public PresenceReading Read()
    {
        var idle = _idle.IdleFor(_now()) is { } span ? (long)Math.Max(0, span.TotalSeconds) : long.MaxValue / 2;
        lock (_gate)
        {
            var showing = _cards.Where(card => card.Value.State == ReminderState.Showing).Select(card => card.Key).ToList();
            return new PresenceReading(idle, _locked, showing);
        }
    }

    /// <summary>A ring while someone is here: each card counts as showing from now, and goes up on the window's thread.</summary>
    public void Show(IReadOnlyList<RingRequest> reminders)
    {
        foreach (var reminder in reminders)
        {
            Set(new RingReminder(reminder.Item, reminder.At), ReminderState.Showing);
        }

        ShowCards(reminders);
    }

    public ReminderState StateOf(RingReminder reminder)
    {
        lock (_gate)
        {
            return _cards.TryGetValue(reminder, out var card) ? card.State : ReminderState.NotShowing;
        }
    }

    /// <summary>A card for this reminder is up.</summary>
    public void CardShown(RingReminder reminder) => Set(reminder, ReminderState.Showing);

    /// <summary>A card closed: answered with one of its buttons (or answered elsewhere), or just closed.</summary>
    public void CardClosed(RingReminder reminder, bool answered) =>
        Set(reminder, answered ? ReminderState.Answered : ReminderState.NotShowing);

    public void Dispose()
    {
        if (_watchesLock)
        {
            SystemEvents.SessionSwitch -= OnSessionSwitch;
        }
    }

    private void Set(RingReminder reminder, ReminderState state)
    {
        var now = _now();
        lock (_gate)
        {
            _cards[reminder] = (state, now);
            foreach (var old in _cards.Where(card => now - card.Value.Since > KeptFor).Select(card => card.Key).ToList())
            {
                _cards.Remove(old);
            }
        }
    }

    private void OnSessionSwitch(object sender, SessionSwitchEventArgs e)
    {
        switch (e.Reason)
        {
            case SessionSwitchReason.SessionLock:
            case SessionSwitchReason.ConsoleDisconnect:
            case SessionSwitchReason.RemoteDisconnect:
                Locked = true;
                break;
            case SessionSwitchReason.SessionUnlock:
            case SessionSwitchReason.ConsoleConnect:
            case SessionSwitchReason.RemoteConnect:
            case SessionSwitchReason.SessionLogon:
                Locked = false;
                break;
        }
    }
}
