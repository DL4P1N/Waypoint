using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

/// <summary>
/// Doses: repeating reminders marked with items.dose, answered with Took it. Each Took it keeps one row in dose_taken
/// for the day of the reminder it answered, so a second Took it for that day, from any card or surface, is turned
/// down instead of kept twice. Rows are pruned after <see cref="Doses.KeepDays"/> days, and nothing counts missed days.
/// </summary>
public sealed partial class WaypointDatabase
{
    private void CreateDoseTables()
    {
        AddColumnIfMissing("items", "dose", "INTEGER NOT NULL DEFAULT 0");
        AddColumnIfMissing("sent_reminders", "due_on", "TEXT");

        // The day the one Not now brings back was pressed for. Kept on this PC only: sync does not carry it.
        AddColumnIfMissing("reminders", "due_on", "TEXT");
        Execute("""
            CREATE TABLE IF NOT EXISTS dose_taken (
                item_id INTEGER NOT NULL REFERENCES items(id),
                due_on TEXT NOT NULL,
                taken_at TEXT NOT NULL,
                PRIMARY KEY (item_id, due_on)
            );
            """);
    }

    /// <summary>Took it from a To do row, /took, or typing: it counts for the dose's day, and only once.</summary>
    public DoseReply TakeDose(StoredItem item, DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var reply = TakeDose(connection, item, null, now) ?? new DoseReply($"{item.Title} isn't a dose.", false);
        transaction.Commit();
        return reply;
    }

    /// <summary>
    /// An answer on a dose's card, for the day the card was for. <paramref name="reminder"/> is the PC card's own
    /// reminder, which is cleared so it doesn't come straight back. Discord's was already cleared when it was sent.
    /// </summary>
    public string AnswerDose(long itemId, DateOnly dueOn, DoseAnswer answer, DateTime now, DueReminder? reminder = null)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        if (reminder is not null)
        {
            using var clear = connection.CreateCommand();
            clear.CommandText = $"DELETE FROM reminders WHERE {TheCardsReminder(clear, reminder)}";
            clear.ExecuteNonQuery();
        }

        var reply = FindItem(connection, ItemSource.Capture, itemId) is { } item
            ? AnswerDose(connection, item, dueOn, answer, now, reminder)
            : "That reminder is gone.";
        transaction.Commit();
        return reply;
    }

    /// <summary>Marks a repeating reminder as a dose, or not. Returns false when it isn't a repeating reminder.</summary>
    public bool SetDose(StoredItem item, bool dose)
    {
        if (item.Source != ItemSource.Capture)
        {
            return false;
        }

        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE items SET dose = $dose, repeat_minutes = CASE WHEN $dose = 1 THEN NULL ELSE repeat_minutes END WHERE id = $id AND recurrence IS NOT NULL";
        command.Parameters.AddWithValue("$dose", dose ? 1 : 0);
        command.Parameters.AddWithValue("$id", item.Id);
        return command.ExecuteNonQuery() == 1;
    }

    /// <summary>Every dose reminder still kept, with its taken times from the last month, newest first.</summary>
    public IReadOnlyList<DoseRecord> GetDoses()
    {
        using var lease = Connect(out var connection);
        var items = new List<StoredItem>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {ItemColumns} FROM items WHERE dose = 1 AND canceled = 0 AND recurrence IS NOT NULL ORDER BY id";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (ReadItem(reader) is { } item)
                {
                    items.Add(item);
                }
            }
        }

        return items.Select(item => new DoseRecord(item, ReadTaken(connection, item.Id))).ToList();
    }

    /// <summary>
    /// A dose left unanswered moves on once its day is over, the same as a repeating reminder that went past. It leaves
    /// what looking every midnight would have, as the phones' DoseStore.catchUp does: each day that went by gets its own
    /// Past in History, so a late Took it, or a card still up for one of them, counts for that day and never uses up the
    /// next. Today's still comes if today has one. Days further back than taken times are kept
    /// (<see cref="Doses.KeepDays"/>) aren't written out one by one: after a long time away the dose goes from the day
    /// it was left on straight to the first day inside that month. A day that another device marked taken, though the dose
    /// is still on it here, goes by with nothing new in History, and a Not now still coming back for one goes, as on the
    /// phones. Old taken times are pruned here too.
    /// </summary>
    public void MoveOnPastDoses(DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var today = DateOnly.FromDateTime(now);
        var past = new List<StoredItem>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {ItemColumns} FROM items WHERE dose = 1 AND done = 0 AND canceled = 0 AND recurrence IS NOT NULL AND due_date < $today";
            command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (ReadItem(reader) is { } item)
                {
                    past.Add(item);
                }
            }
        }

        var kept = today.AddDays(-Doses.KeepDays);
        foreach (var late in past)
        {
            var item = late;
            while (item.DueDate is { } due && due < today)
            {
                // The midnight that ended this day, or the one that started the month still kept, whichever is later.
                var asOf = (due.AddDays(1) < kept ? kept : due.AddDays(1)).ToDateTime(TimeOnly.MinValue);
                var from = item;
                var taken = TakenElsewhere(connection, item.Id);
                SettleQuietly(connection, from, () => Finish(connection, from, now, HistoryAction.Past, keepToday: true, asOf: asOf, log: !taken));
                if (FindItem(connection, ItemSource.Capture, item.Id) is not { Dose: true, Recurs: not null, DueDate: { } next } moved || next <= due)
                {
                    break;
                }

                item = moved;
            }
        }

        DropTakenNotNow(connection);
        PruneDoses(connection, now);
        transaction.Commit();
    }

    /// <summary>
    /// The one Not now is still bringing back goes once its day is marked taken, wherever that was: a sync brings a
    /// phone's Took it without touching the reminder, and its card would only say it's already marked. That's a night
    /// that's over, or the day the dose is still on here, when Not now was pressed here after a phone that hadn't synced
    /// yet marked it. One for a day nobody answered stays, and so do the next dose's. The phones' catchUp does the same.
    /// </summary>
    private static void DropTakenNotNow(SqliteConnection connection)
    {
        var late = new List<(long Id, StoredItem Item)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = """
                SELECT i.id, i.kind, i.title, i.due_date, i.amount_cents, i.done, i.due_time, i.parent_item_id, i.parent_event_id, i.recurrence, i.dose,
                       r.id, r.remind_at, r.due_on
                FROM reminders r JOIN items i ON i.id = r.item_id
                WHERE r.follow_up = 1 AND i.dose = 1 AND i.done = 0 AND i.canceled = 0 AND i.recurrence IS NOT NULL
                """;
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (ReadItem(reader) is not { DueDate: { } current } item)
                {
                    continue;
                }

                var back = new DueReminder(reader.GetInt64(11), item, null, null, IsFollowUp: true, reader.GetString(12),
                    reader.IsDBNull(13) ? null : DateOnly.Parse(reader.GetString(13), CultureInfo.InvariantCulture));
                if (back.DoseDay is { } night && night <= current && TakenOn(connection, item.Id, night) is not null)
                {
                    late.Add((back.Id, item));
                }
            }
        }

        foreach (var (id, item) in late)
        {
            SettleQuietly(connection, item, () =>
            {
                using var drop = connection.CreateCommand();
                drop.CommandText = "DELETE FROM reminders WHERE id = $id";
                drop.Parameters.AddWithValue("$id", id);
                drop.ExecuteNonQuery();
            });
        }
    }

    /// <summary>Took it, kept once for <paramref name="dueOn"/>. Null when the item isn't a dose, so the caller finishes it as usual.</summary>
    /// <param name="dueOn">
    /// The day the card was for. Without one it's the dose whose time is nearest when midnight lies between, and
    /// otherwise today's (tests/vectors/dose-marks.json, which the phones' DoseStore runs too):
    /// <list type="bullet">
    /// <item>Tomorrow's, less than six hours before one due just after midnight (<see cref="EarlyDay"/>). A 12:30 AM
    /// dose taken at 11:50 PM is the one coming, so its reminder doesn't follow 40 minutes later. Today's, if it was
    /// never marked, goes by as Past and the reply says it isn't marked.</item>
    /// <item>Yesterday's, less than six hours after it went by with today's still ahead (<see cref="LateNight"/>), so a
    /// second Took it just after midnight never uses up tonight's.</item>
    /// <item>Otherwise the dose's own day, or today once it has moved past today.</item>
    /// </list>
    /// </param>
    private static DoseReply? TakeDose(SqliteConnection connection, StoredItem given, DateOnly? dueOn, DateTime now)
    {
        if (given.Source != ItemSource.Capture || FindItem(connection, ItemSource.Capture, given.Id) is not { Dose: true, Recurs: not null, DueDate: { } current } item)
        {
            return null;
        }

        var today = DateOnly.FromDateTime(now);
        var time = item.DueAt is { } dueAt ? TimeOnly.FromDateTime(dueAt.DateTime) : (TimeOnly?)null;
        var early = dueOn is null ? EarlyDay(connection, item, time, today, now) : null;
        var day = dueOn ?? early ?? LateNight(connection, item, today, now) ?? (current <= today ? current : today);
        // Today's, when another device's midnight moved the dose on while today isn't over here, is still to mark.
        if (dueOn is null && early is null && current > today && LeftElsewhere(connection, item, today, now) is null)
        {
            // Already taken today, and the reminder has moved on to the next one.
            if (ReadTaken(connection, item.Id).FirstOrDefault() is { } latest && DateOnly.FromDateTime(latest.TakenAt) == today)
            {
                return new DoseReply(Doses.AlreadyTaken(latest, now), false);
            }

            // Or taken last night, with the next one not until tomorrow or later (every other day): a second press just
            // after midnight is still about last night's, and never a mark for a day that has no dose.
            if (Doses.AskedNight(time, now) is { } lastNight && TakenOn(connection, item.Id, lastNight) is { } then)
            {
                return new DoseReply(Doses.AlreadyTaken(new DoseTaken(lastNight, then), now), false);
            }
        }

        if (TakenOn(connection, item.Id, day) is { } at)
        {
            return new DoseReply(Doses.AlreadyTaken(new DoseTaken(day, at), now), false);
        }

        // Taken early for tomorrow's: a day still waiting goes by unanswered first, as it would at midnight, so it's
        // Past in History and never reads as taken.
        while (early is not null && current < day)
        {
            Finish(connection, item, now, HistoryAction.Past, keepToday: true);
            item = FindItem(connection, ItemSource.Capture, item.Id)!;
            current = item.DueDate!.Value;
        }

        using (var command = connection.CreateCommand())
        {
            command.CommandText = "INSERT INTO dose_taken (item_id, due_on, taken_at) VALUES ($item, $dueOn, $at)";
            command.Parameters.AddWithValue("$item", item.Id);
            command.Parameters.AddWithValue("$dueOn", day.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$at", FormatReminder(now));
            command.ExecuteNonQuery();
        }

        if (current == day)
        {
            // The same as Done on a repeating reminder: on to the next one, and Finished in History.
            Finish(connection, item, now);
        }
        else
        {
            // That day already moved on unanswered, so its History entry now says it was finished. It's the day's Past
            // that still stands: one since undone isn't it, and the row's number can't say which is newer after a sync.
            using var command = connection.CreateCommand();
            command.CommandText = """
                UPDATE item_history SET action = 'Done', happened_at = $at
                WHERE id = (SELECT id FROM item_history WHERE source = 'Capture' AND item_id = $item AND action = 'Past' AND due_date = $dueOn
                              AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
                            ORDER BY happened_at DESC, id DESC LIMIT 1)
                """;
            command.Parameters.AddWithValue("$item", item.Id);
            command.Parameters.AddWithValue("$dueOn", day.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$at", FormatReminder(now));
            command.ExecuteNonQuery();
            DropLateNotNow(connection, item);
        }

        PruneDoses(connection, now);
        return new DoseReply(MarkedReply(connection, item, day, early is not null, time, today, now), true);
    }

    /// <summary>
    /// What a kept Took it says. It names the dose when that isn't the day it was pressed on, and around a dose due
    /// just after midnight it also says which one is left unmarked, so neither a missed one nor the one coming is hidden:
    /// taken early with today's never marked, "..., for tomorrow's dose. Today's isn't marked."; a card for today's
    /// answered that late, "..., for today's dose. Tomorrow's 12:30 AM dose isn't marked."
    /// </summary>
    private static string MarkedReply(SqliteConnection connection, StoredItem item, DateOnly day, bool early, TimeOnly? time, DateOnly today, DateTime now)
    {
        if (early)
        {
            var missed = TakenOn(connection, item.Id, today) is null && WentPast(connection, item.Id, today);
            return Doses.Marked(item.Title, now, day) + (missed ? " " + Doses.TodayNotMarked : "");
        }

        return day == today && Doses.NightAhead(time, now) is { } tomorrow && TakenOn(connection, item.Id, tomorrow) is null
            && FindItem(connection, ItemSource.Capture, item.Id) is { } after && Doses.NextDay(after, today) == tomorrow
            ? Doses.MarkedBeforeNext(item.Title, now, time!.Value)
            : Doses.Marked(item.Title, now, day);
    }

    /// <summary>
    /// The one Not now was bringing back for a day that's over goes once that day is answered. The next dose's stay,
    /// and so does a Not now pressed for the dose still waiting, such as on a reminder set an hour ahead of it. One with
    /// no day of its own goes by the same rule as its card (<see cref="Doses.CardDay"/>).
    /// </summary>
    private static void DropLateNotNow(SqliteConnection connection, StoredItem item)
    {
        if (item.DueAt is not { } due || item.DueDate is not { } day)
        {
            return;
        }

        using var command = connection.CreateCommand();
        command.CommandText = """
            DELETE FROM reminders WHERE item_id = $item AND follow_up = 1
              AND CASE WHEN due_on IS NOT NULL THEN due_on < $day ELSE remind_at <= $early END
            """;
        command.Parameters.AddWithValue("$item", item.Id);
        command.Parameters.AddWithValue("$day", day.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$early", FormatReminder(due.DateTime - Doses.EarlyTakeWindow));
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Tomorrow, when its dose is the next one and less than <see cref="Doses.EarlyTakeWindow"/> ahead, so a Took it
    /// late in the evening is about the dose due just after midnight rather than the one from that morning's small
    /// hours. Otherwise null.
    /// </summary>
    private static DateOnly? EarlyDay(SqliteConnection connection, StoredItem item, TimeOnly? time, DateOnly today, DateTime now) =>
        Doses.NightAhead(time, now) is { } tomorrow && Doses.NextDay(item, today, ReadUsualDate(connection, item.Id)) == tomorrow ? tomorrow : null;

    /// <summary>
    /// Yesterday, when its dose's time was within <see cref="Doses.LateTakeWindow"/>, today's is still to come, and
    /// yesterday's either moved on untaken or is already kept as taken. So a Took it just after midnight is about the dose
    /// it answers rather than tonight's, and a second one is turned down as already taken. Otherwise null.
    /// </summary>
    private static DateOnly? LateNight(SqliteConnection connection, StoredItem item, DateOnly today, DateTime now)
    {
        // The same bounds as the phone's Doses.lateDay, and as "did I take it?" uses: today's still ahead, and
        // yesterday's gone by less than the window ago.
        if (item.DueDate != today || item.DueAt is not { } dueAt || Doses.AskedNight(TimeOnly.FromDateTime(dueAt.DateTime), now) is not { } yesterday)
        {
            return null;
        }

        return TakenOn(connection, item.Id, yesterday) is not null || WentPast(connection, item.Id, yesterday) ? yesterday : null;
    }

    /// <summary>Whether <paramref name="day"/>'s dose went by with no Took it: left unanswered, or skipped, and not undone since.</summary>
    private static bool WentPast(SqliteConnection connection, long itemId, DateOnly day)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT 1 FROM item_history WHERE source = 'Capture' AND item_id = $item AND action = 'Past' AND due_date = $day
              AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL) LIMIT 1
            """;
        command.Parameters.AddWithValue("$item", itemId);
        command.Parameters.AddWithValue("$day", day.ToString("O", CultureInfo.InvariantCulture));
        return command.ExecuteScalar() is not null;
    }

    private static string AnswerDose(SqliteConnection connection, StoredItem item, DateOnly dueOn, DoseAnswer answer, DateTime now, DueReminder? reminder)
    {
        if (answer == DoseAnswer.Took)
        {
            if (TakeDose(connection, item, dueOn, now) is { } reply)
            {
                return reply.Text;
            }

            // No longer a dose, so Took it is plain Done.
            if (item.DueDate == dueOn)
            {
                Finish(connection, item, now);
            }

            return $"Done: {item.Title}";
        }

        if (TakenOn(connection, item.Id, dueOn) is { } at)
        {
            return Doses.AlreadyTaken(new DoseTaken(dueOn, at), now);
        }

        if (item.DueDate != dueOn)
        {
            if (AfterMovingOn(connection, item, dueOn, answer, now, reminder) is { } said)
            {
                return said;
            }

            // Answered some other way already, such as Skip on another card, or a late card long after midnight moved
            // the dose on.
            DropLateNotNow(connection, item);
            return $"{item.Title} has already moved on to its next time.";
        }

        if (answer == DoseAnswer.Skip)
        {
            Finish(connection, item, now, HistoryAction.Past);
            return $"Skipped: {item.Title}";
        }

        // Once only: the card that comes back has no Not now.
        if (reminder?.IsFollowUp != true)
        {
            AddFollowUp(connection, item, TransitionAssist.FollowUpAt(now), dueOn);
        }

        return $"Back once in {TransitionAssist.FollowUpMinutes} minutes: {item.Title}";
    }

    /// <summary>
    /// Skip or Not now on a card for <paramref name="day"/>, which the dose has moved on from with no answer. Null when
    /// there's nothing left to do for that day, so the card hears the dose has moved on. The phones' DoseStore does the same.
    /// <list type="bullet">
    /// <item>Not now brings the card back once more for that day while <see cref="Doses.ComesBack"/> says so: just after
    /// midnight on last night's card, or on a day another device's midnight ended that isn't over here. The one that
    /// comes back answers for <paramref name="day"/> and leaves the next dose alone, and it has no Not now.</item>
    /// <item>Skip settles a day that isn't over here (<see cref="LeftElsewhere"/>): its Past is now written on the day
    /// itself, which is how every device reads a Skip, so nothing asks about it again. A day that's over stays as it
    /// went by.</item>
    /// </list>
    /// </summary>
    private static string? AfterMovingOn(SqliteConnection connection, StoredItem item, DateOnly day, DoseAnswer answer, DateTime now, DueReminder? reminder)
    {
        if (item.DueDate is not { } current || current <= day)
        {
            return null;
        }

        if (answer == DoseAnswer.Skip)
        {
            if (LeftElsewhere(connection, item, day, now) is not { } past)
            {
                return null;
            }

            using var command = connection.CreateCommand();
            command.CommandText = "UPDATE item_history SET happened_at = $at WHERE id = $id";
            command.Parameters.AddWithValue("$at", FormatReminder(now));
            command.Parameters.AddWithValue("$id", past);
            command.ExecuteNonQuery();
            DropLateNotNow(connection, item);
            return $"Skipped: {item.Title}";
        }

        var time = item.DueAt is { } dueAt ? TimeOnly.FromDateTime(dueAt.DateTime) : (TimeOnly?)null;
        if (reminder?.IsFollowUp == true || !Doses.ComesBack(day, time, now) || DoseDaySettled(connection, item, day))
        {
            return null;
        }

        // Once only, whichever card of that day asks.
        if (!ComingBackFor(connection, item, day))
        {
            AddFollowUp(connection, item, TransitionAssist.FollowUpAt(now), day);
        }

        return $"Back once in {TransitionAssist.FollowUpMinutes} minutes: {item.Title}";
    }

    /// <summary>Whether Not now is already bringing a card back for <paramref name="day"/> of this dose.</summary>
    private static bool ComingBackFor(SqliteConnection connection, StoredItem item, DateOnly day)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT id, remind_at, due_on FROM reminders WHERE item_id = $item AND follow_up = 1";
        command.Parameters.AddWithValue("$item", item.Id);
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            var back = new DueReminder(reader.GetInt64(0), item, null, null, IsFollowUp: true, reader.GetString(1),
                reader.IsDBNull(2) ? null : DateOnly.Parse(reader.GetString(2), CultureInfo.InvariantCulture));
            if (back.DoseDay == day)
            {
                return true;
            }
        }

        return false;
    }

    /// <summary>
    /// The id of the Past that moved the dose on from <paramref name="day"/> while that day isn't over here, or null: it
    /// was written after the day by the clock of the device that wrote it, which is how a day that went by at midnight
    /// reads (Skip is written on the day itself, <see cref="DoseDaySettled"/>), and nothing has marked the day taken.
    /// The phones' DoseStore.leftElsewhere.
    /// </summary>
    private static long? LeftElsewhere(SqliteConnection connection, StoredItem item, DateOnly day, DateTime now)
    {
        if (day < DateOnly.FromDateTime(now) || item.DueDate is not { } current || current <= day || TakenOn(connection, item.Id, day) is not null)
        {
            return null;
        }

        // The day's close that still stands: one since undone isn't it.
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT id, action, happened_at FROM item_history
            WHERE source = 'Capture' AND item_id = $item AND due_date = $day AND action IN ('Done', 'Past')
              AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
            ORDER BY happened_at DESC, id DESC LIMIT 1
            """;
        command.Parameters.AddWithValue("$item", item.Id);
        command.Parameters.AddWithValue("$day", day.ToString("O", CultureInfo.InvariantCulture));
        using var reader = command.ExecuteReader();
        return reader.Read() && reader.GetString(1) == "Past" && DateOnly.FromDateTime(DateTime.Parse(reader.GetString(2), CultureInfo.InvariantCulture)) > day
            ? reader.GetInt64(0)
            : null;
    }

    /// <summary>
    /// The days still to ask about here though the dose has moved on from them, each as the card to show at the dose's
    /// time. Another device, where midnight comes sooner (a phone that travelled east), let the day go by as Past, and a
    /// sync brought that here while the day isn't over: the dose is on its next day everywhere, and this PC still asks
    /// at the dose's time. Nothing is written for it, so the devices never move the dose back and forth; Took it, Not now
    /// and Skip on that card answer for the day itself. A day that's taken, skipped or over here isn't one. Today and
    /// tomorrow cover any two time zones. The phones' DoseStore.stillToAsk.
    /// </summary>
    public IReadOnlyList<DueReminder> GetDoseAsks(DateTime now)
    {
        using var lease = Connect(out var connection);
        var open = new List<StoredItem>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {ItemColumns} FROM items WHERE dose = 1 AND done = 0 AND canceled = 0 AND recurrence IS NOT NULL AND due_date > $today ORDER BY id";
            command.Parameters.AddWithValue("$today", DateOnly.FromDateTime(now).ToString("O", CultureInfo.InvariantCulture));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (ReadItem(reader) is { } item)
                {
                    open.Add(item);
                }
            }
        }

        var today = DateOnly.FromDateTime(now);
        var asks = new List<DueReminder>();
        foreach (var item in open)
        {
            var time = item.DueAt is { } dueAt ? TimeOnly.FromDateTime(dueAt.DateTime) : (TimeOnly?)null;
            foreach (var day in new[] { today, today.AddDays(1) })
            {
                if (LeftElsewhere(connection, item, day, now) is not null)
                {
                    asks.Add(new DueReminder(0, item, null, null, false, FormatReminder(ReminderPlan.DueMoment(day, time)), day));
                }
            }
        }

        return asks;
    }

    /// <summary>Takes back a day's taken time, when its Took it is undone.</summary>
    private static void ForgetDoseTaken(SqliteConnection connection, StoredItem item, DateOnly? dueOn)
    {
        if (item.Source != ItemSource.Capture || dueOn is not { } day)
        {
            return;
        }

        using var command = connection.CreateCommand();
        command.CommandText = "DELETE FROM dose_taken WHERE item_id = $item AND due_on = $dueOn";
        command.Parameters.AddWithValue("$item", item.Id);
        command.Parameters.AddWithValue("$dueOn", day.ToString("O", CultureInfo.InvariantCulture));
        command.ExecuteNonQuery();
    }

    private static DateTime? TakenOn(SqliteConnection connection, long itemId, DateOnly dueOn)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT taken_at FROM dose_taken WHERE item_id = $item AND due_on = $dueOn";
        command.Parameters.AddWithValue("$item", itemId);
        command.Parameters.AddWithValue("$dueOn", dueOn.ToString("O", CultureInfo.InvariantCulture));
        return command.ExecuteScalar() is string at ? DateTime.Parse(at, CultureInfo.InvariantCulture) : null;
    }

    /// <summary>
    /// Whether the day a dose is on was already marked taken, on another device, since a phone last edited it. The
    /// phones' DoseStore.takenElsewhere.
    /// </summary>
    private static bool TakenElsewhere(SqliteConnection connection, long itemId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT 1 FROM items i JOIN dose_taken t ON t.item_id = i.id AND t.due_on = i.due_date
            WHERE i.id = $item AND (i.edited_at IS NULL OR i.edited_at <= t.taken_at)
            """;
        command.Parameters.AddWithValue("$item", itemId);
        return command.ExecuteScalar() is not null;
    }

    private static List<DoseTaken> ReadTaken(SqliteConnection connection, long itemId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT due_on, taken_at FROM dose_taken WHERE item_id = $item ORDER BY taken_at DESC";
        command.Parameters.AddWithValue("$item", itemId);
        var taken = new List<DoseTaken>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            taken.Add(new DoseTaken(
                DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture),
                DateTime.Parse(reader.GetString(1), CultureInfo.InvariantCulture)));
        }

        return taken;
    }

    /// <summary>Only about a month of taken times is kept, enough to answer "did I take it?".</summary>
    private static void PruneDoses(SqliteConnection connection, DateTime now)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "DELETE FROM dose_taken WHERE taken_at < $cutoff";
        command.Parameters.AddWithValue("$cutoff", FormatReminder(now.AddDays(-Doses.KeepDays)));
        command.ExecuteNonQuery();
    }
}
