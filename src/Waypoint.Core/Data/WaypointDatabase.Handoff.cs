using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

/// <summary>
/// The PC's side of the reminder hand-off (docs/design/sync-design.md 3): finding the card a phone's ring names by its item's
/// uid and the reminder's moment, and telling whether something has answered a card since it showed.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>An item's sync uid, or null before sync is on or when there's no such item.</summary>
    public string? ItemUid(long itemId)
    {
        if (!SyncIsOn)
        {
            return null;
        }

        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT uid FROM items WHERE id = $id";
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() as string;
    }

    /// <summary>
    /// What a phone's ring comes to here. The phone settles a reminder before it asks, and its record may already have
    /// moved or cleared it here, so when no reminder row is due at <paramref name="at"/> the card is for the item itself,
    /// with id 0.
    /// <list type="bullet">
    /// <item>An item that's done or deleted here has nothing left to answer, and neither has a dose whose day is taken,
    /// skipped or finished (<see cref="DoseDaySettled"/>): no card shows, and the phone hears it was answered.</item>
    /// <item>A dose's card is for the day the phone said, with its follow-up mark, whatever day the dose is on here by
    /// now: its answer counts for that day or changes nothing.</item>
    /// <item>A phone from before those sends neither. A reminder row still here says what it was. Without one, the day
    /// is the one the phone's own record has the dose on (<paramref name="phoneDay"/>), unless the reminder went off so
    /// long before that dose that it may be Not now's for the night before (<see cref="Doses.CardDay"/>). Then nothing
    /// here can tell, so no card shows and the phone rings: its own card knows its day.</item>
    /// <item>An item that isn't here (its record hasn't arrived), or that this version can't read, can't show either.</item>
    /// </list>
    /// </summary>
    /// <param name="day">The day the reminder is for, as the ring carried it.</param>
    /// <param name="followUp">Whether it's the one Not now brought back, as the ring carried it.</param>
    /// <param name="phoneDay">The day the phone's record has the item on (<see cref="Sync.Net.RingRequest.RecordDay"/>).</param>
    public RingCard FindRingCard(string itemUid, string at, DateOnly? day = null, bool? followUp = null, DateOnly? phoneDay = null)
    {
        if (!SyncIsOn)
        {
            return RingCard.NotHere;
        }

        using var lease = Connect(out var connection);
        StoredItem item;
        int? repeatMinutes;
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {ItemColumns}, repeat_minutes, canceled FROM items WHERE uid = $uid";
            command.Parameters.AddWithValue("$uid", itemUid);
            using var reader = command.ExecuteReader();
            if (!reader.Read() || ReadItem(reader) is not { } found)
            {
                return RingCard.NotHere;
            }

            if (found.Done || reader.GetInt64(12) != 0)
            {
                return RingCard.Answered;
            }

            item = found;
            repeatMinutes = reader.IsDBNull(11) ? null : reader.GetInt32(11);
        }

        DueReminder? row = null;
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT id, message, follow_up, due_on FROM reminders WHERE item_id = $item AND remind_at = $at ORDER BY id LIMIT 1";
            command.Parameters.AddWithValue("$item", item.Id);
            command.Parameters.AddWithValue("$at", at);
            using var reader = command.ExecuteReader();
            if (reader.Read())
            {
                row = new DueReminder(reader.GetInt64(0), item, reader.IsDBNull(1) ? null : reader.GetString(1), repeatMinutes, reader.GetInt64(2) != 0, at,
                    reader.IsDBNull(3) ? null : DateOnly.Parse(reader.GetString(3), CultureInfo.InvariantCulture));
            }
        }

        var card = row ?? new DueReminder(0, item, null, repeatMinutes, false, at);
        card = card with { IsFollowUp = followUp ?? card.IsFollowUp, DueOn = day ?? card.DueOn };
        if (item is not { Dose: true, Recurs: not null })
        {
            return RingCard.Show(card);
        }

        // Nothing of this PC's says which day it's for, so it's read off the phone's own record, when that can only be one day.
        if (day is null && row is null)
        {
            var time = item.DueAt is { } due ? TimeOnly.FromDateTime(due.DateTime) : (TimeOnly?)null;
            if (phoneDay is not { } theirs || !DateTime.TryParse(at, CultureInfo.InvariantCulture, out var moment) || Doses.CardDay(theirs, time, followUp: true, moment) != theirs)
            {
                return RingCard.NotHere;
            }

            card = card with { DueOn = theirs };
        }

        return card.DoseDay is { } doseDay && DoseDaySettled(connection, item, doseDay) ? RingCard.Answered : RingCard.Show(card with { DueOn = card.DoseDay });
    }

    /// <summary>
    /// Done on a reminder's card. A repeating item's card that a phone rang about is for the day the phone said
    /// (<see cref="DueReminder.DueOn"/>). The phone moves such an item on as its reminder goes out, so by the time the
    /// card is answered the item is on its next day, and finishing it would use that one up. That day's Past in History
    /// becomes Done instead, and the next time stays as it is. The phone rings as soon as it has moved the item on, and
    /// the Past it wrote only comes at its next sync, so mostly it isn't here yet: then a Done for that day is written
    /// here, and the merge makes the two one close, Done (rule 4). A day that already has its close here is left as it
    /// is. The phones' doneFromNotification. Any other card finishes its item as To do's box does.
    /// </summary>
    public void FinishFromCard(DueReminder reminder)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var now = DateTime.Now;
        if (reminder.DueOn is { } day && reminder.Item.Source == ItemSource.Capture
            && FindItem(connection, ItemSource.Capture, reminder.Item.Id) is { Dose: false, Recurs: not null, Done: false, DueDate: { } current } item && current > day)
        {
            int turned;
            using (var command = connection.CreateCommand())
            {
                command.CommandText = """
                    UPDATE item_history SET action = 'Done', happened_at = $at
                    WHERE id = (SELECT id FROM item_history WHERE source = 'Capture' AND item_id = $item AND action = 'Past' AND due_date = $day
                                  AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
                                ORDER BY happened_at DESC, id DESC LIMIT 1)
                    """;
                command.Parameters.AddWithValue("$item", item.Id);
                command.Parameters.AddWithValue("$day", day.ToString("O", CultureInfo.InvariantCulture));
                command.Parameters.AddWithValue("$at", FormatReminder(now));
                turned = command.ExecuteNonQuery();
            }

            if (turned == 0 && !HasClose(connection, item.Id, day))
            {
                LogHistory(connection, HistoryAction.Done, item with { DueDate = day }, now, current);
            }

            using var drop = connection.CreateCommand();
            drop.CommandText = "DELETE FROM reminders WHERE item_id = $item AND follow_up = 1";
            drop.Parameters.AddWithValue("$item", item.Id);
            drop.ExecuteNonQuery();
        }
        else if (TakeDose(connection, reminder.Item, null, now) is null)
        {
            Finish(connection, reminder.Item, now);
        }

        transaction.Commit();
    }

    /// <summary>Whether a day of an item has a close in History that still stands: Done, Past or Canceled, and not undone.</summary>
    private static bool HasClose(SqliteConnection connection, long itemId, DateOnly day)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT 1 FROM item_history
            WHERE source = 'Capture' AND item_id = $item AND due_date = $day AND action IN ('Done', 'Past', 'Canceled')
              AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
            LIMIT 1
            """;
        command.Parameters.AddWithValue("$item", itemId);
        command.Parameters.AddWithValue("$day", day.ToString("O", CultureInfo.InvariantCulture));
        return command.ExecuteScalar() is not null;
    }

    /// <summary>
    /// Whether a dose card for <paramref name="day"/> that's up here has nothing left to answer (<see cref="DoseDaySettled"/>),
    /// so it can close after a sync brought the answer. False once the item is done, deleted or no longer a dose,
    /// which close a card their own way.
    /// </summary>
    public bool DoseDayIsSettled(long itemId, DateOnly day)
    {
        using var lease = Connect(out var connection);
        return FindItem(connection, ItemSource.Capture, itemId) is { Dose: true, Recurs: not null, Done: false } item && DoseDaySettled(connection, item, day);
    }

    /// <summary>
    /// Whether <paramref name="day"/>'s dose has nothing left to answer here: it's marked taken, or the dose moved on from
    /// it with an answer, on that very day (Skip) or as Done. One that only went past at midnight can still be answered
    /// with Took it, and so can one this PC has no word of: in doubt the card shows, and its answer is for that day alone.
    /// The phones' DoseStore.settled.
    /// </summary>
    private static bool DoseDaySettled(SqliteConnection connection, StoredItem item, DateOnly day)
    {
        if (TakenOn(connection, item.Id, day) is not null)
        {
            return true;
        }

        if (item.DueDate is not { } current || current <= day)
        {
            return false;
        }

        // The day's close that still stands: one since undone isn't it.
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT action, happened_at FROM item_history
            WHERE source = 'Capture' AND item_id = $item AND due_date = $day AND action IN ('Done', 'Past')
              AND id NOT IN (SELECT undoes_id FROM item_history WHERE undoes_id IS NOT NULL)
            ORDER BY happened_at DESC, id DESC LIMIT 1
            """;
        command.Parameters.AddWithValue("$item", item.Id);
        command.Parameters.AddWithValue("$day", day.ToString("O", CultureInfo.InvariantCulture));
        using var reader = command.ExecuteReader();
        if (!reader.Read())
        {
            return false;
        }

        return reader.GetString(0) == "Done" || DateOnly.FromDateTime(DateTime.Parse(reader.GetString(1), CultureInfo.InvariantCulture)) <= day;
    }

    /// <summary>
    /// What a card's item looks like now, to tell later whether something answered it: whether it's still open, and
    /// its reminders' moments in order. Null once it's done, deleted or gone.
    /// </summary>
    public IReadOnlyList<string>? OpenItemReminders(long itemId)
    {
        using var lease = Connect(out var connection);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT COUNT(*) FROM items WHERE id = $id AND done = 0 AND canceled = 0";
            command.Parameters.AddWithValue("$id", itemId);
            if ((long)command.ExecuteScalar()! == 0)
            {
                return null;
            }
        }

        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT remind_at FROM reminders WHERE item_id = $id ORDER BY remind_at";
            command.Parameters.AddWithValue("$id", itemId);
            using var reader = command.ExecuteReader();
            var moments = new List<string>();
            while (reader.Read())
            {
                moments.Add(reader.GetString(0));
            }

            return moments;
        }
    }
}

/// <summary>What became of a reminder a phone rang about (<see cref="WaypointDatabase.FindRingCard"/>).</summary>
public enum RingCardState
{
    /// <summary>A card shows for it.</summary>
    Show,

    /// <summary>Nothing is left to answer: the item is done or deleted, or the dose's day is settled. The phone takes its notice down.</summary>
    Answered,

    /// <summary>This PC can't show it, so the phone rings.</summary>
    NotHere,
}

/// <summary>What a phone's ring comes to on this PC, with the card's reminder when one shows.</summary>
public sealed record RingCard(RingCardState State, DueReminder? Reminder = null)
{
    public static RingCard Answered { get; } = new(RingCardState.Answered);

    public static RingCard NotHere { get; } = new(RingCardState.NotHere);

    public static RingCard Show(DueReminder reminder) => new(RingCardState.Show, reminder);
}
