using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Mcp;

namespace Waypoint.Core.Data;

/// <summary>
/// What AI apps changed through Waypoint's tools, kept so each change can be undone from History. A change and its
/// row here are one write. Undoing marks the row, so the log only grows.
/// </summary>
public sealed partial class WaypointDatabase
{
    private const string AppChangeColumns = "id, happened_at, action, client, source, item_id, title, list, from_date, from_time, from_feed_date, to_date, undone_at";

    private void CreateAppChanges() => Execute("""
        CREATE TABLE IF NOT EXISTS app_changes (
            id INTEGER PRIMARY KEY,
            happened_at TEXT NOT NULL,
            action TEXT NOT NULL,
            client TEXT,
            source TEXT NOT NULL,
            item_id INTEGER NOT NULL,
            title TEXT NOT NULL,
            list TEXT,
            from_date TEXT,
            from_time TEXT,
            from_feed_date INTEGER NOT NULL DEFAULT 0,
            to_date TEXT,
            history_id INTEGER,
            undone_at TEXT
        );
        """);

    /// <summary>
    /// Keeps one change. A check-off also keeps which History row it made, so undoing it puts back exactly that one,
    /// and only while it's still the item's latest.
    /// </summary>
    public void RecordAppChange(AppChange change)
    {
        using var lease = ConnectForWrite(out var connection);
        long? historyId = null;
        if (change.Action == AppChangeAction.Done && FindItem(connection, change.Source, change.ItemId) is { } item)
        {
            historyId = LatestClose(connection, item)?.Id;
        }

        using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO app_changes (happened_at, action, client, source, item_id, title, list, from_date, from_time, from_feed_date, to_date, history_id)
            VALUES ($at, $action, $client, $source, $itemId, $title, $list, $fromDate, $fromTime, $fromFeed, $toDate, $historyId)
            """;
        command.Parameters.AddWithValue("$at", FormatReminder(change.At));
        command.Parameters.AddWithValue("$action", change.Action.ToString());
        command.Parameters.AddWithValue("$client", (object?)change.Client ?? DBNull.Value);
        command.Parameters.AddWithValue("$source", change.Source.ToString());
        command.Parameters.AddWithValue("$itemId", change.ItemId);
        command.Parameters.AddWithValue("$title", change.Title);
        command.Parameters.AddWithValue("$list", (object?)change.List ?? DBNull.Value);
        command.Parameters.AddWithValue("$fromDate", (object?)change.FromDate?.ToString("O", CultureInfo.InvariantCulture) ?? DBNull.Value);
        command.Parameters.AddWithValue("$fromTime", (object?)change.FromTime?.ToString("HH:mm", CultureInfo.InvariantCulture) ?? DBNull.Value);
        command.Parameters.AddWithValue("$fromFeed", change.FromFeedDate ? 1 : 0);
        command.Parameters.AddWithValue("$toDate", (object?)change.ToDate?.ToString("O", CultureInfo.InvariantCulture) ?? DBNull.Value);
        command.Parameters.AddWithValue("$historyId", (object?)historyId ?? DBNull.Value);
        command.ExecuteNonQuery();
    }

    /// <summary>The newest changes first, each with whether it can still be undone.</summary>
    public IReadOnlyList<AppChangeRow> GetAppChanges(int limit)
    {
        using var lease = Connect(out var connection);
        var rows = new List<(AppChange Change, long? HistoryId)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {AppChangeColumns}, history_id FROM app_changes ORDER BY id DESC LIMIT $limit";
            command.Parameters.AddWithValue("$limit", limit);
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                rows.Add((ReadAppChange(reader), reader.IsDBNull(13) ? null : reader.GetInt64(13)));
            }
        }

        return rows.Select(row => new AppChangeRow(row.Change, CanUndo(connection, row.Change, row.HistoryId) is null)).ToList();
    }

    /// <summary>
    /// Undoes one change, if it still stands as the AI app left it, and says how that went. Something changed since,
    /// such as the item moved again by hand, is left as it is.
    /// </summary>
    public string UndoAppChange(long id, DateTime now) => InOneWrite(write => write.UndoAppChangeHere(id, now));

    private string UndoAppChangeHere(long id, DateTime now)
    {
        using var lease = Connect(out var connection);
        AppChange change;
        long? historyId;
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {AppChangeColumns}, history_id FROM app_changes WHERE id = $id";
            command.Parameters.AddWithValue("$id", id);
            using var reader = command.ExecuteReader();
            if (!reader.Read())
            {
                return "That change isn't there anymore.";
            }

            change = ReadAppChange(reader);
            historyId = reader.IsDBNull(13) ? null : reader.GetInt64(13);
        }

        if (CanUndo(connection, change, historyId) is { } problem)
        {
            return problem;
        }

        var item = FindItem(connection, change.Source, change.ItemId);
        switch (change.Action)
        {
            case AppChangeAction.Added:
                DeleteItem(item!, now);
                break;
            case AppChangeAction.Done:
                if (!ReopenEntry(ReadHistoryEntry(connection, historyId!.Value)!))
                {
                    return $"{change.Title} couldn't be put back.";
                }

                break;
            case AppChangeAction.Moved when change.Source == ItemSource.Calendar && change.FromFeedDate:
                ChangeItem(new ItemChange(item!.Source, item.Id, ChangeAction.UseFeedDate), now);
                break;
            case AppChangeAction.Moved when change.Source == ItemSource.Calendar:
                RescheduleItem(item!, change.FromDate!.Value, change.FromTime, now);
                break;
            case AppChangeAction.Moved:
                PutBackDate(connection, item!, change, now);
                break;
            case AppChangeAction.AddedToList:
                DeleteEntry(new ListEntry(change.ItemId, change.List!, change.Title, false, change.At), now);
                break;
            default:
                SetEntryDone(new ListEntry(change.ItemId, change.List!, change.Title, false, change.At), true, now);
                break;
        }

        using (var mark = connection.CreateCommand())
        {
            mark.CommandText = "UPDATE app_changes SET undone_at = $now WHERE id = $id";
            mark.Parameters.AddWithValue("$now", FormatReminder(now));
            mark.Parameters.AddWithValue("$id", id);
            mark.ExecuteNonQuery();
        }

        return $"Undid: {change.Describe()}";
    }

    /// <summary>
    /// Moves an item back to the day and time it had, or back to no date. Moving it plans its reminders again. The
    /// time it had, or none, is then put back exactly, and a repeating one that's back on its usual day no longer
    /// counts as moved.
    /// </summary>
    private void PutBackDate(SqliteConnection connection, StoredItem item, AppChange change, DateTime now)
    {
        if (change.FromDate is { } from)
        {
            RescheduleItem(item, from, change.FromTime, now);
        }

        using var command = connection.CreateCommand();
        command.CommandText = change.FromDate is null
            ? "UPDATE items SET due_date = NULL, due_time = NULL WHERE id = $id; DELETE FROM reminders WHERE item_id = $id;"
            : "UPDATE items SET due_time = $time WHERE id = $id; UPDATE items SET usual_date = NULL WHERE id = $id AND usual_date = due_date;";
        command.Parameters.AddWithValue("$id", item.Id);
        command.Parameters.AddWithValue("$time", (object?)change.FromTime?.ToString("HH:mm", CultureInfo.InvariantCulture) ?? DBNull.Value);
        command.ExecuteNonQuery();
    }

    /// <summary>Null when the change can be undone, or why not.</summary>
    private static string? CanUndo(SqliteConnection connection, AppChange change, long? historyId)
    {
        if (change.UndoneAt is not null)
        {
            return "That was already undone.";
        }

        var changedSince = $"{change.Title} was changed since, so it was left as it is.";
        switch (change.Action)
        {
            case AppChangeAction.AddedToList:
            case AppChangeAction.ReopenedOnList:
                // Either way the entry has to still be on its list and unchecked, as the AI app left it.
                return ListEntryState(connection, change) == false ? null : changedSince;
            default:
                var item = FindItem(connection, change.Source, change.ItemId);
                if (item is null || IsCanceled(connection, item))
                {
                    return $"{change.Title} isn't there anymore.";
                }

                return change.Action switch
                {
                    AppChangeAction.Added => null,
                    AppChangeAction.Done => historyId is { } history && (item.Done || ReadHistoryEntry(connection, history)?.NextDueDate is not null) && LatestClose(connection, item)?.Id == history ? null : changedSince,
                    _ => !item.Done && item.DueDate == change.ToDate ? null : changedSince,
                };
        }
    }

    /// <summary>Whether a list entry is checked, or null when it's gone from its list.</summary>
    private static bool? ListEntryState(SqliteConnection connection, AppChange change)
    {
        if (change.List == ShoppingList)
        {
            return FindItem(connection, ItemSource.Capture, change.ItemId) is { } item && !IsCanceled(connection, item) ? item.Done : null;
        }

        using var command = connection.CreateCommand();
        command.CommandText = "SELECT done FROM list_entries WHERE id = $id AND removed_at IS NULL";
        command.Parameters.AddWithValue("$id", change.ItemId);
        return command.ExecuteScalar() is long done ? done != 0 : null;
    }

    private static HistoryEntry? ReadHistoryEntry(SqliteConnection connection, long id)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT {HistoryColumns} FROM item_history WHERE id = $id";
        command.Parameters.AddWithValue("$id", id);
        using var reader = command.ExecuteReader();
        return reader.Read() ? ReadHistory(reader) : null;
    }

    private static AppChange ReadAppChange(SqliteDataReader reader) => new(
        reader.GetInt64(0),
        DateTime.Parse(reader.GetString(1), CultureInfo.InvariantCulture),
        Enum.Parse<AppChangeAction>(reader.GetString(2)),
        reader.IsDBNull(3) ? null : reader.GetString(3),
        Enum.Parse<ItemSource>(reader.GetString(4)),
        reader.GetInt64(5),
        reader.GetString(6),
        reader.IsDBNull(7) ? null : reader.GetString(7),
        reader.IsDBNull(8) ? null : DateOnly.Parse(reader.GetString(8), CultureInfo.InvariantCulture),
        reader.IsDBNull(9) ? null : TimeOnly.Parse(reader.GetString(9), CultureInfo.InvariantCulture),
        reader.GetInt64(10) != 0,
        reader.IsDBNull(11) ? null : DateOnly.Parse(reader.GetString(11), CultureInfo.InvariantCulture),
        reader.IsDBNull(12) ? null : DateTime.Parse(reader.GetString(12), CultureInfo.InvariantCulture));
}
