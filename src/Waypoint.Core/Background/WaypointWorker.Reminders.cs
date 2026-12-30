using System.Globalization;
using Waypoint.Core.Capture;
using Waypoint.Core.Discord;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Background;

/// <summary>Class alerts and reminders, and the notes that keep a reminder's card from going out twice.</summary>
public sealed partial class WaypointWorker
{
    private void CheckClassAlert()
    {
        if (_classAlerts?.Check(_clock()) is not { } alert)
        {
            return;
        }

        if (alert.Stage == ClassAlertStage.Warning)
        {
            var meeting = alert.Class.Meeting;
            var leaveAt = alert.LeaveAt.ToString("h:mm tt", CultureInfo.InvariantCulture);
            _ = NotifyAsync($"{meeting.Course} coming up", string.IsNullOrWhiteSpace(meeting.Room) ? $"Leave by {leaveAt}." : $"Leave by {leaveAt}. {meeting.Room.Trim()}", CardTone.Attention);
            return;
        }

        // One message per class, so acknowledging here stops the tracker's repeats. It counts as said only once it has
        // gone out: if something fails before that, the tracker offers it again a couple of minutes later.
        var key = ClassAlertTracker.Key(alert.Class);
        bool said;
        lock (_leaveAlertsSent)
        {
            said = _leaveAlertsSent.Contains(key);
        }

        // The ones that went out and haven't started: with two close together, the first can still be ahead.
        var kept = (_database.GetPreference(LastLeaveAlertKey) ?? "").Split('\u001e')
            .Where(sent => DateTime.TryParse(sent[(sent.LastIndexOf('|') + 1)..], CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind, out var start) && start > _clock())
            .ToList();
        if (said || kept.Contains(key))
        {
            _classAlerts.Acknowledge(alert.Class);
            return;
        }

        var gone = alert.Class.Meeting;
        _ = NotifyAsync("Time to leave", string.IsNullOrWhiteSpace(gone.Room) ? gone.Course : $"{gone.Course}, {gone.Room.Trim()}", CardTone.Urgent);
        lock (_leaveAlertsSent)
        {
            _leaveAlertsSent.Add(key);
        }

        _classAlerts.Acknowledge(alert.Class);

        // Kept in the database too, so a restart before it starts doesn't say it again. Written after it has gone out,
        // so a database another program is holding can't cost the alert itself.
        _database.SetPreference(LastLeaveAlertKey, string.Join('\u001e', [.. kept, key]));
    }

    /// <summary>The zone the calendars' times were last moved to.</summary>
    private string? _calendarZone;

    private void CheckReminders()
    {
        // Assignment nudges wait out the quiet part of the night. Anything asked for, and exams, still come through.
        var now = _clock();

        // At the first round, in case the PC moved while Waypoint was closed, and whenever its zone changes after.
        if (TimeZoneInfo.Local.Id != _calendarZone)
        {
            var zone = TimeZoneInfo.Local.Id;
            try
            {
                _database.MoveCalendarTimesToThisZone(new DateTimeOffset(now));
            }
            catch (FormatException exception)
            {
                // A stored time that can't be read must never hold up every reminder. The next calendar read writes it again.
                _logError(exception);
            }

            _calendarZone = zone;
        }

        var quiet = BedtimeSchedule.IsQuiet(now);
        DueReminder? reminder;
        lock (_activeReminders)
        {
            _database.LetFollowUpsTakeOver(now);
            var dueNow = _database.GetDueReminders(now);
            DropStaleReminderSends(dueNow);
            reminder = dueNow.FirstOrDefault(due => !(quiet && due.WaitsOutTheNight) && !_activeReminders.Contains(ActiveKey(due))
                && !(_failedReminders.TryGetValue(ActiveKey(due), out var until) && now < until));
            if (reminder is null)
            {
                return;
            }

            // Tracked one by one, so a slow send or an unanswered card never holds up the next reminder.
            _activeReminders.Add(ActiveKey(reminder));
        }

        if (Discord is { } discord && !(_database.GetPreference(PhoneOnlyPreference) == "1" && PhonePaired()))
        {
            _ = Tracked(() => SendReminderAsync(discord, reminder));
        }
        else
        {
            ShowReminder(reminder);
        }
    }

    /// <summary>The days still to ask about that this PC saw coming, by dose, day and time. Never kept or synced.</summary>
    private readonly HashSet<string> _doseAsksAhead = [];

    /// <summary>Those that were shown, until they're answered or their day is over, so a clock that goes back an hour doesn't show one twice.</summary>
    private readonly HashSet<string> _doseAsksShown = [];

    /// <summary>
    /// A dose's day that another device's midnight ended while it isn't over here (<see cref="Data.WaypointDatabase.GetDoseAsks"/>)
    /// has no reminder left to come due, so its card is shown from here at the dose's time, for that day. Only one seen
    /// before its time is shown, and once: a day that ended elsewhere after this PC had already asked isn't asked about
    /// again, and one answered meanwhile is no longer among them.
    /// </summary>
    private void CheckDoseAsks()
    {
        var now = _clock();
        var asks = _database.GetDoseAsks(now);
        var due = new List<DueReminder>();
        lock (_doseAsksAhead)
        {
            foreach (var ask in asks)
            {
                var key = DoseAskKey(ask);
                if (_doseAsksShown.Contains(key))
                {
                    continue;
                }

                if (string.CompareOrdinal(ask.RemindAt, now.ToString("yyyy-MM-ddTHH:mm:ss", CultureInfo.InvariantCulture)) > 0)
                {
                    _doseAsksAhead.Add(key);
                }
                else if (_doseAsksAhead.Remove(key))
                {
                    _doseAsksShown.Add(key);
                    due.Add(ask);
                }
            }

            var open = asks.Select(DoseAskKey).ToHashSet(StringComparer.Ordinal);
            _doseAsksAhead.IntersectWith(open);
            _doseAsksShown.IntersectWith(open);
        }

        foreach (var ask in due)
        {
            if (Discord is { } discord && !(_database.GetPreference(PhoneOnlyPreference) == "1" && PhonePaired()))
            {
                _ = Tracked(() => SendReminderAsync(discord, ask));
            }
            else
            {
                _host.ShowReminder(ask, () => { });
            }
        }
    }

    private static string DoseAskKey(DueReminder ask) => $"{ask.Item.Id}@{ask.DueOn:O}/{ask.RemindAt}";

    /// <summary>
    /// This PC's own choice, never synced: with a phone paired, "Phone only" keeps reminders off Discord, so they show on
    /// this PC's cards and ring on the phone. Unset or anything else keeps sending them to Discord.
    /// </summary>
    public const string PhoneOnlyPreference = "discord_reminders_phone_only";

    /// <summary>
    /// Whether a phone is paired. "Phone only" counts only then: once the last phone is removed its tick is gone from
    /// Settings, and nothing else would reach the user away from the PC. Taken as paired until the host knows.
    /// </summary>
    public Func<bool> PhonePaired { get; set; } = () => true;

    /// <summary>
    /// Shows a reminder's card now, for a phone's ring while someone is at this PC, without waiting for the next
    /// check. False when it's already up here or on its way, so it never shows twice.
    /// </summary>
    public bool ShowNow(DueReminder reminder)
    {
        lock (_activeReminders)
        {
            if (!_activeReminders.Add(ActiveKey(reminder)))
            {
                return false;
            }
        }

        ShowReminder(reminder);
        return true;
    }

    private static (ItemSource, long) ActiveKey(DueReminder reminder) => (reminder.Item.Source, reminder.Id);

    private void Release(DueReminder reminder)
    {
        lock (_activeReminders)
        {
            _activeReminders.Remove(ActiveKey(reminder));
        }
    }

    private void ShowReminder(DueReminder reminder) => _host.ShowReminder(reminder, () => Release(reminder));

    /// <summary>How long a reminder whose send hit a problem waits before it's tried again.</summary>
    private static readonly TimeSpan FailedReminderPause = TimeSpan.FromMinutes(1);

    /// <summary>Reminders whose send hit a problem, and when each may be tried again. Locked with the active set.</summary>
    private readonly Dictionary<(ItemSource, long), DateTime> _failedReminders = [];

    /// <summary>
    /// Reminders go to Discord alone. The host's card is only for when Discord still can't be reached after retries.
    /// A problem partway is logged once and the reminder let go a minute later, so it comes up again instead of
    /// staying quiet until Waypoint starts again. Its note, if one was made, keeps it from going out twice.
    /// </summary>
    private async Task SendReminderAsync(DiscordBridge discord, DueReminder reminder)
    {
        var problem = ReminderSendKey(reminder);
        try
        {
            await SendReminderOnceAsync(discord, reminder);
            ProblemCleared(problem);
            lock (_activeReminders)
            {
                _failedReminders.Remove(ActiveKey(reminder));
            }
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            if (!Stopping(exception))
            {
                ReportOnce(problem, exception);
            }

            lock (_activeReminders)
            {
                _failedReminders[ActiveKey(reminder)] = _clock() + FailedReminderPause;
                _activeReminders.Remove(ActiveKey(reminder));
            }
        }
    }

    private async Task SendReminderOnceAsync(DiscordBridge discord, DueReminder reminder)
    {
        // Only things that can be finished get Done, a deadline and an assignment's nudge among them. An exam's alert
        // doesn't finish it. A dose is answered with Took it, so its card has buttons even though it repeats.
        var dose = reminder.Item is { Dose: true, Recurs: not null };
        var canFinish = dose || Activation.CardFinishes(reminder);
        var canStart = Activation.CanStart(reminder.Item);
        var waiting = _database.WaitingFor(reminder);
        var card = waiting is not null
            ? WaitingNudgeCard(reminder, waiting, DateOnly.FromDateTime(_clock()))
            : DiscordText.Reminder(reminder, DateOnly.FromDateTime(_clock()), canFinish, canStart);

        // The same offer the PC card makes: only on a reminder that can be started, and not right after a spot was saved.
        card = card with { SaveSpot = card.Transition && TransitionAssist.OffersSaveSpot(_database.GetLastSpotSaved(), _clock()), FeedbackFeature = Feedback.Reminder, FeedbackRef = ItemRef.Format(reminder.Item) };

        // The card is noted before it goes, so a crash before it's saved finds the card it sent instead of sending
        // another. The note is kept with Discord's nonce, so a try that went through unheard isn't made twice.
        var key = ReminderSendKey(reminder);
        var channel = discord.AlertsChannelFor();
        var send = _database.BeginDiscordSend(key, channel, _clock());
        var messageId = send.MessageId;
        if (messageId is null && !send.Fresh && channel is not null)
        {
            var search = await discord.FindSentAsync(channel, send.StartedAt, send.Nonce, card, known: KnownMessages(key));
            if (search.CantTell)
            {
                // Whether the earlier try went out can't be told, and Discord may no longer keep to its nonce, so
                // it's never sent again from here. For a while it's looked for again on later rounds. Once that's
                // gone on as long as sending is tried, or Discord turns it away for good, it shows on this PC,
                // once. Its note stays, and goes once the reminder is answered.
                if (search.Result == SentLookup.Refused || _clock() - send.StartedAt >= AlertRetry.Total)
                {
                    if (_database.MarkDiscordSendShownHere(key))
                    {
                        ShowReminder(reminder);
                        return;
                    }
                }

                Release(reminder);
                return;
            }

            messageId = search.MessageId;
        }

        var sent = messageId is not null;
        if (!sent)
        {
            sent = await AlertRetry.RunAsync(async () =>
            {
                var delivery = await discord.DeliverOnceAsync(channel, card, send.Nonce);
                messageId = delivery.MessageId;
                return delivery.Sent;
            }, Pause);
        }

        if (!sent)
        {
            // Shown here instead, and answered here, so a later card for the same reminder starts afresh.
            _database.FinishDiscordSend(key);
            ShowReminder(reminder);
            return;
        }

        try
        {
            if (messageId is not null)
            {
                _database.SetDiscordSendMessage(key, messageId);
            }

            // The card's record, the reminder moving on, and the note going are one write, so a crash leaves the note
            // with the card in it and the next try saves that card instead of sending another.
            _database.InOneWrite(write =>
            {
                // A waiting nudge's buttons carry its item, so there's nothing to look up later.
                if (waiting is null && (canFinish || canStart) && messageId is not null)
                {
                    write.TrackSentReminder(messageId, reminder.Item.Id, reminder.Item.Source, startOnly: !canFinish, sentAt: _clock(), dueOn: dose ? reminder.DoseDay : null,
                        followUp: !TransitionAssist.OffersNotNow(reminder));
                }

                write.SettleSentReminder(reminder, _clock());
                write.FinishDiscordSend(key);
            });
        }
        finally
        {
            Release(reminder);
        }

        _host.Changed();
    }

    /// <summary>
    /// One reminder's card, the same each time it's tried, until the reminder moves on. What it's for and when it's
    /// due are in it too, so a later reminder given the row id of one that's gone never takes that one's card.
    /// </summary>
    private static string ReminderSendKey(DueReminder reminder) =>
        $"{ReminderSendPrefix}{(reminder.Item.Source == ItemSource.Calendar ? "event" : "item")}:{reminder.Id}:{reminder.Item.Id}:{reminder.RemindAt}";

    private const string ReminderSendPrefix = "reminder:";

    /// <summary>Messages already kept as another card, note, or view, so a post looked for by its look never takes one.</summary>
    private HashSet<string> KnownMessages(string key)
    {
        var known = _database.GetTrackedMessages(key);
        known.UnionWith(Views.PlacedMessages());
        return known;
    }

    /// <summary>
    /// A card's note whose reminder is no longer due (finished, put off, or gone elsewhere) is let go, so it can't
    /// stay forever. A reminder still on its way is still due, so its note is kept.
    /// </summary>
    private void DropStaleReminderSends(IReadOnlyList<DueReminder> due)
    {
        var keys = due.Select(ReminderSendKey).ToHashSet(StringComparer.Ordinal);
        foreach (var send in _database.GetDiscordSends(ReminderSendPrefix))
        {
            if (!keys.Contains(send.Key))
            {
                _database.FinishDiscordSend(send.Key);
            }
        }
    }

    /// <summary>The pause between Discord retries. Tests set it to skip the waiting.</summary>
    public Func<TimeSpan, Task>? RetryWait { get; set; }

}
