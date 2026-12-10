using System.Globalization;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Remote;

/// <summary>A History row and whether it can be put back, read together so the page needs one call, not one per row.</summary>
public sealed record HistoryRow(HistoryEntry Entry, bool CanReopen);

/// <summary>
/// Everything the History page reads and changes. It passes straight to this PC's database.
/// </summary>
public interface IHistoryData : IPreferences
{
    IReadOnlyList<HistoryRow> SearchHistory(string? words, int limit, HistoryFilter filter);

    DeletedItem? DeleteHistoryItem(HistoryEntry entry, DateTime now);

    void UndoDelete(DeletedItem deleted, DateTime now);

    bool ReopenEntry(HistoryEntry entry);
}

/// <summary>Today's behavior: every call goes to the database on this PC.</summary>
public sealed class LocalHistoryData(WaypointDatabase database) : IHistoryData
{
    public string? GetPreference(string key) => database.GetPreference(key);

    public void SetPreference(string key, string value) => database.SetPreference(key, value);

    /// <summary>Whether each row can be put back is read for the whole page at once.</summary>
    public IReadOnlyList<HistoryRow> SearchHistory(string? words, int limit, HistoryFilter filter)
    {
        var entries = database.SearchHistory(words, limit, filter);
        var reopenable = database.ReopenableEntries(entries);
        return entries.Select(entry => new HistoryRow(entry, reopenable.Contains(entry.Id))).ToList();
    }

    public DeletedItem? DeleteHistoryItem(HistoryEntry entry, DateTime now) => database.DeleteHistoryItem(entry, now);

    public void UndoDelete(DeletedItem deleted, DateTime now) => database.UndoDelete(deleted, now);

    public bool ReopenEntry(HistoryEntry entry) => database.ReopenEntry(entry);
}
