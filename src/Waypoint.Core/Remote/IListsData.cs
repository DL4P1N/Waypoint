using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Remote;

/// <summary>
/// Everything the Lists page reads and changes, and its saved choices such as which list is open. It passes
/// straight to this PC's database.
/// </summary>
public interface IListsData : IPreferences
{
    /// <summary>Every list, with Shopping always first even when it's empty.</summary>
    IReadOnlyList<ListOverview> GetListOverview();

    ListEdit CreateList(string name, DateTime now);

    ListEdit RenameList(string name, string newName, DateTime now);

    /// <summary>Saves the lists' order from the Lists page. Shopping stays first whatever is sent.</summary>
    void OrderLists(IReadOnlyList<string> names);

    string DeleteList(string name, DateTime now);

    void AddListEntry(string list, string text, DateTime now);

    void SetEntryDone(ListEntry entry, bool done, DateTime now);

    void EditEntry(ListEntry entry, string text);

    void DeleteEntry(ListEntry entry, DateTime now);

    void RestoreEntry(ListEntry entry, DateTime now);

    /// <summary>Unchecks every entry so a routine or checklist can be run again, and says what to start with.</summary>
    string StartList(string name);

    /// <summary>Undo for Start over: checks again what was checked before it.</summary>
    void UndoStartList(string name, IReadOnlyList<long> checkedIds);
}

/// <summary>Today's behavior: every call goes to the database on this PC.</summary>
public sealed class LocalListsData(WaypointDatabase database) : IListsData
{
    public string? GetPreference(string key) => database.GetPreference(key);

    public void SetPreference(string key, string value) => database.SetPreference(key, value);

    public IReadOnlyList<ListOverview> GetListOverview() => database.GetListOverview(includeEmptyShopping: true);

    public ListEdit CreateList(string name, DateTime now) => database.CreateList(name, now);

    public ListEdit RenameList(string name, string newName, DateTime now) => database.RenameList(name, newName, now);

    public void OrderLists(IReadOnlyList<string> names) => database.OrderLists(names);

    public string DeleteList(string name, DateTime now) => database.DeleteList(name, now);

    public void AddListEntry(string list, string text, DateTime now) => database.AddListEntry(list, text, now);

    public void SetEntryDone(ListEntry entry, bool done, DateTime now) => database.SetEntryDone(entry, done, now);

    public void EditEntry(ListEntry entry, string text) => database.EditEntry(entry, text);

    public void DeleteEntry(ListEntry entry, DateTime now) => database.DeleteEntry(entry, now);

    public void RestoreEntry(ListEntry entry, DateTime now) => database.RestoreEntry(entry, now);

    public string StartList(string name) => database.StartList(name);

    public void UndoStartList(string name, IReadOnlyList<long> checkedIds) => database.UndoStartList(name, checkedIds, DateTime.Now);
}
