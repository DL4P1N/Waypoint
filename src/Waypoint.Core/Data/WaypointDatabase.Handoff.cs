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
    /// The reminder a ring names, for a card. The phone settles a reminder before it asks, and its record may already
    /// have moved or cleared it here, so when no reminder row is due at <paramref name="at"/> the card is for the item
    /// itself, with id 0. Null when the item isn't here (its record hasn't arrived) or it's already done or deleted.
    /// </summary>
    public DueReminder? FindRingReminder(string itemUid, string at)
    {
        if (!SyncIsOn)
        {
            return null;
        }

        using var lease = Connect(out var connection);
        StoredItem item;
        int? repeatMinutes;
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {ItemColumns}, repeat_minutes FROM items WHERE uid = $uid AND done = 0 AND canceled = 0";
            command.Parameters.AddWithValue("$uid", itemUid);
            using var reader = command.ExecuteReader();
            if (!reader.Read())
            {
                return null;
            }

            if (ReadItem(reader) is not { } found)
            {
                return null;
            }

            item = found;
            repeatMinutes = reader.IsDBNull(11) ? null : reader.GetInt32(11);
        }

        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT id, message, follow_up, due_on FROM reminders WHERE item_id = $item AND remind_at = $at ORDER BY id LIMIT 1";
            command.Parameters.AddWithValue("$item", item.Id);
            command.Parameters.AddWithValue("$at", at);
            using var reader = command.ExecuteReader();
            if (reader.Read())
            {
                return new DueReminder(reader.GetInt64(0), item, reader.IsDBNull(1) ? null : reader.GetString(1), repeatMinutes, reader.GetInt64(2) != 0, at,
                    reader.IsDBNull(3) ? null : DateOnly.Parse(reader.GetString(3), System.Globalization.CultureInfo.InvariantCulture));
            }
        }

        return new DueReminder(0, item, null, repeatMinutes, false, at);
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
