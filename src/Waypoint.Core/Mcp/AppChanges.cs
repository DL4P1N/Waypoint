using System.Globalization;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Mcp;

/// <summary>What an AI app did through Waypoint's tools.</summary>
public enum AppChangeAction
{
    /// <summary>Added an item to To do. Undo deletes it, the usual way, so it can still be brought back.</summary>
    Added,

    /// <summary>Checked an item off. Undo puts it back, as unchecking its History row does.</summary>
    Done,

    /// <summary>Moved an item to another day. Undo moves it back.</summary>
    Moved,

    /// <summary>Added an entry to a list. Undo takes it off.</summary>
    AddedToList,

    /// <summary>Put a checked entry back on its list, since adding it again does that. Undo checks it again.</summary>
    ReopenedOnList,
}

/// <summary>
/// One change an AI app made, kept so it can be undone from History. Source and ItemId name the item, or for a list
/// entry the list's own id, with List naming the list. The From fields are how a moved item was before.
/// </summary>
public sealed record AppChange(
    long Id,
    DateTime At,
    AppChangeAction Action,
    string? Client,
    ItemSource Source,
    long ItemId,
    string Title,
    string? List = null,
    DateOnly? FromDate = null,
    TimeOnly? FromTime = null,
    bool FromFeedDate = false,
    DateOnly? ToDate = null,
    DateTime? UndoneAt = null)
{
    /// <summary>What the History row says, such as "Added Dentist" or "Moved Paper to Fri, Dec 11".</summary>
    public string Describe() => Action switch
    {
        AppChangeAction.Added => $"Added {Title}",
        AppChangeAction.Done => $"Checked off {Title}",
        AppChangeAction.Moved => ToDate is { } to ? $"Moved {Title} to {to.ToString("ddd, MMM d", CultureInfo.InvariantCulture)}" : $"Moved {Title}",
        AppChangeAction.AddedToList => $"Added {Title} to {List}",
        _ => $"Put {Title} back on {List}",
    };
}

/// <summary>A row for History's AI apps view, and whether it can still be undone.</summary>
public sealed record AppChangeRow(AppChange Change, bool CanUndo);

/// <summary>
/// The log of what AI apps changed. The tools add to it in the same write as the change, and History reads it and
/// undoes from it. Kept on this PC.
/// </summary>
public interface IAppChanges
{
    void Record(AppChange change);

    IReadOnlyList<AppChangeRow> GetAppChanges(int limit);

    /// <summary>Undoes one change and says how it went, in a line the page can show.</summary>
    string UndoAppChange(long id, DateTime now);
}

/// <summary>The log in this PC's database.</summary>
public sealed class LocalAppChanges(WaypointDatabase database) : IAppChanges
{
    public void Record(AppChange change) => database.RecordAppChange(change);

    public IReadOnlyList<AppChangeRow> GetAppChanges(int limit) => database.GetAppChanges(limit);

    public string UndoAppChange(long id, DateTime now) => database.UndoAppChange(id, now);
}
