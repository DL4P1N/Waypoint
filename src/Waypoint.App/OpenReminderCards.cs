using System;
using System.Collections.Generic;
using System.Linq;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App;

/// <summary>
/// The reminder cards up on this PC, for the hand-off with a phone (docs/design/sync-design.md 3): which reminder each is for,
/// as a phone names it, so its ring and checks can be answered; and how its item looked when it showed, so a card that
/// a merged change answered (Done or Not now on the phone) can close.
/// </summary>
internal sealed class OpenReminderCards(WaypointDatabase database, PcPresence? presence, Func<bool> syncOn, Func<bool> hasPhone)
{
    private readonly List<Card> _cards = [];

    private sealed class Card(ReminderWindow window, DueReminder reminder, RingReminder? key)
    {
        public ReminderWindow Window { get; } = window;
        public DueReminder Reminder { get; } = reminder;
        public RingReminder? Key { get; } = key;
        public IReadOnlyList<string>? Before { get; set; }
    }

    public int Count => _cards.Count;

    /// <summary>With a phone paired, a card makes its sound only while someone is at this PC. Otherwise the phone rings.</summary>
    public bool SoundAllowed => !hasPhone() || presence?.InUse != false;

    /// <summary>Keeps a card's place among those up until it closes.</summary>
    public void Track(ReminderWindow window, DueReminder reminder)
    {
        var uid = reminder.Item.Source == ItemSource.Capture && syncOn() ? database.ItemUid(reminder.Item.Id) : null;
        var key = uid is null ? null : new RingReminder(uid, reminder.RemindAt ?? "");
        var card = new Card(window, reminder, key) { Before = Snapshot(reminder) };
        _cards.Add(card);
        if (key is not null)
        {
            presence?.CardShown(key);
        }

        window.Closed += (_, _) =>
        {
            _cards.Remove(card);
            if (key is not null)
            {
                presence?.CardClosed(key, window.Answered);
            }
        };
    }

    /// <summary>
    /// A ring for a card already up: the ring's record may have cleared its reminder here, which isn't an answer, so the
    /// card starts from how its item looks now. False when no card is up for it.
    /// </summary>
    public bool Rung(RingReminder key)
    {
        if (_cards.FirstOrDefault(card => card.Key == key) is not { } card)
        {
            return false;
        }

        card.Before = Snapshot(card.Reminder);
        presence?.CardShown(key);
        return true;
    }

    /// <summary>
    /// The card to show for a reminder a phone rang about, or null when none goes up: its card is already up, nothing
    /// is left to answer (the phone's check hears it was answered, and takes its notice down), or it can't show here
    /// (the check hears it isn't showing, and the phone rings).
    /// </summary>
    public DueReminder? ForRing(RingRequest request)
    {
        var key = new RingReminder(request.Item, request.At);
        if (Rung(key))
        {
            return null;
        }

        var found = database.FindRingCard(request.Item, request.At, request.Day, request.FollowUp, request.RecordDay);
        if (found.Reminder is null)
        {
            presence?.CardClosed(key, answered: found.State == RingCardState.Answered);
        }

        return found.Reminder;
    }

    /// <summary>Whether a card is up for this reminder row.</summary>
    public bool IsUp(DueReminder reminder) =>
        _cards.Any(card => card.Reminder.Id == reminder.Id && card.Reminder.Item.Source == reminder.Item.Source);

    /// <summary>Whether a card for this day of a dose is already up, whichever reminder brought it.</summary>
    public bool IsUpFor(long itemId, DateOnly day) =>
        _cards.Any(card => card.Reminder.Item.Source == ItemSource.Capture && card.Reminder.Item.Id == itemId && card.Reminder.DoseDay == day);

    /// <summary>
    /// Closes each card that a change since it showed answered: its item done or deleted, its reminder put off to a
    /// later time it didn't have before (Not now on the phone), or, for a dose, the day the card is for taken or
    /// skipped, which leaves the reminders alone when the dose had already moved on. A reminder only cleared, as the
    /// phone does when it asks this PC to show it, leaves the card up, and so does a dose's day that only went past at
    /// midnight. Returns how many closed.
    /// </summary>
    public int CloseAnswered()
    {
        var closed = 0;
        foreach (var card in _cards.ToList())
        {
            if (card.Before is not { } before)
            {
                continue;
            }

            var now = database.OpenItemReminders(card.Reminder.Item.Id);
            var at = card.Reminder.RemindAt ?? "";
            if (now is null || now.Any(moment => string.CompareOrdinal(moment, at) > 0 && !before.Contains(moment))
                || card.Reminder.DoseDay is { } day && database.DoseDayIsSettled(card.Reminder.Item.Id, day))
            {
                card.Window.CloseAnswered();
                closed++;
            }
        }

        return closed;
    }

    /// <summary>
    /// Closes a wait's card that's still up once its reminder is gone, before the one that replaced it shows, so there's
    /// only ever one asking about it. A card whose own reminder is still due stays. Returns how many closed.
    /// </summary>
    public int MakeWayFor(DueReminder next, DateTime now)
    {
        var old = _cards.Where(card => card.Reminder.Item.Source == next.Item.Source && card.Reminder.Item.Id == next.Item.Id
            && UnansweredCard.StillDue(database, card.Reminder, now) is null).ToList();
        foreach (var card in old)
        {
            card.Window.CloseAnswered();
        }

        return old.Count;
    }

    private IReadOnlyList<string>? Snapshot(DueReminder reminder) =>
        reminder.Item.Source == ItemSource.Capture ? database.OpenItemReminders(reminder.Item.Id) : null;
}
