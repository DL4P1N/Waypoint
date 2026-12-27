using System.Globalization;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;

namespace Waypoint.Core.Remote;

/// <summary>The page a found thing lives on, in the order Find anywhere lists them.</summary>
public enum FoundPage
{
    ToDo,
    Week,
    Lists,
    Notes,
    History,
    Budget,
}

/// <summary>
/// One thing Find anywhere turned up: what it's called, a short line saying where it is, and what's needed to show
/// it on its page. Only the field for its own page is set.
/// </summary>
public sealed record FoundThing(FoundPage Page, string Title, string Where)
{
    public StoredItem? Item { get; init; }

    public ListEntry? Entry { get; init; }

    public long? NoteId { get; init; }

    public HistoryEntry? History { get; init; }

    public SpendingRow? Purchase { get; init; }

    /// <summary>What a screen reader says for the row.</summary>
    public override string ToString() => $"{Title}, {Where}";
}

/// <summary>Each page's data. A page that's missing is just not searched.</summary>
public sealed record FindSources(IToDoData? ToDo, IListsData? Lists, INotesData? Notes, IHistoryData? History, IBudgetData? Budget)
{
    /// <summary>
    /// The calendars' events, for the ones To do doesn't list, found under Week. It's left out unless it's set, so a
    /// search that never showed them stays as it was.
    /// </summary>
    public IToDoData? Week { get; init; }
}

/// <summary>
/// Searches every page at once, with no Claude call: open to-dos, calendar events, list entries, notes, History, and
/// purchases. Each page is searched the way its own search box does it, through the same data calls the page uses.
/// <para>
/// A calendar event is found once. One that To do lists now is under To do, as To do has it. Any other that's still
/// to come is under Week, and of the same thing on several days (a weekly class, a series) only the next one. An
/// event that shows as a typed item is that item, and a hidden one isn't found. The phones' FindAnywhere.kt does the
/// same.
/// </para>
/// </summary>
public static class FindAnywhere
{
    /// <summary>How many things each page shows at most, so one busy page can't push the others out of sight.</summary>
    public const int PerPage = 6;

    /// <summary>Shorter than this and nearly everything would match.</summary>
    public const int MinLength = 2;

    /// <summary>How far ahead an event is found: as far as a calendar is read.</summary>
    public const int EventDays = Calendar.IcsParser.DaysAfter;

    /// <param name="today">The day the search is made on, which decides the events still to come. Today when left out.</param>
    public static IReadOnlyList<FoundThing> Search(string? text, FindSources sources, int perPage = PerPage, DateOnly? today = null)
    {
        var words = text?.Trim() ?? "";
        if (words.Length < MinLength)
        {
            return [];
        }

        var open = sources.ToDo?.GetOpenItems() ?? [];
        return
        [
            .. ToDo(open, words).Take(perPage),
            .. Week(sources.Week, open, words, today ?? DateOnly.FromDateTime(DateTime.Now)).Take(perPage),
            .. Lists(sources.Lists, words).Take(perPage),
            .. Notes(sources.Notes, words).Take(perPage),
            .. History(sources.History, words, perPage).Take(perPage),
            .. Purchases(sources.Budget, words, perPage).Take(perPage),
        ];
    }

    /// <summary>Notes, shopping, and purchases have their own pages, so To do only offers what it lists itself.</summary>
    private static IEnumerable<FoundThing> ToDo(IReadOnlyList<StoredItem> open, string words) =>
        open
            .Where(item => item.Kind is not (ItemKind.Note or ItemKind.Shopping or ItemKind.Expense))
            .Where(item => ToDoFilters.MatchesSearch(words, item, null))
            .Select(item => new FoundThing(FoundPage.ToDo, item.Title, item.DueDate is { } date ? $"To do, {Day(date)}" : "To do") { Item = item });

    /// <summary>
    /// The events still to come that To do doesn't list (<paramref name="open"/> has the ones it does), soonest first:
    /// "Week, Dec 14, 2:00 PM". One title in one course is found once, as its next time, so a weekly class is one line
    /// and not one for each week; and not at all when To do has one of them now. One of several days that has begun is
    /// found on today.
    /// </summary>
    private static IEnumerable<FoundThing> Week(IToDoData? week, IReadOnlyList<StoredItem> open, string words, DateOnly today)
    {
        if (week is null)
        {
            return [];
        }

        var onToDo = open.Where(item => item.Source == ItemSource.Calendar).ToList();
        var listed = onToDo.Select(item => item.Id).ToHashSet();
        var taken = onToDo.Select(SameThing).ToHashSet();
        return week.GetCalendarWeek(today, today.AddDays(EventDays))
            .Where(item => !item.Done && !listed.Contains(item.Id) && !taken.Contains(SameThing(item)))
            .Where(item => ToDoFilters.MatchesSearch(words, item, null))
            .Select(item => item.DueDate < today ? item with { DueDate = today } : item)
            .DistinctBy(SameThing)
            .Select(item => new FoundThing(FoundPage.Week, item.Title, $"Week, {Day(item.DueDate ?? today)}{Time(item)}") { Item = item });
    }

    /// <summary>What makes two events the same thing on different days: one title in one course, whatever the letters' case.</summary>
    private static (string Title, string Course) SameThing(StoredItem item) => (item.Title.Trim().ToLowerInvariant(), (item.Course ?? "").Trim().ToLowerInvariant());

    /// <summary>", 2:00 PM" for an event with a time that starts on the day it's found on.</summary>
    private static string Time(StoredItem item) =>
        item.DueAt is { } at && DateOnly.FromDateTime(at.LocalDateTime) == item.DueDate ? ", " + at.LocalDateTime.ToString("h:mm tt", CultureInfo.InvariantCulture) : "";

    private static IEnumerable<FoundThing> Lists(IListsData? lists, string words)
    {
        var parts = Parts(words);
        return (lists?.GetListOverview() ?? [])
            .SelectMany(list => list.Entries)
            .Where(entry => parts.All(part => entry.Text.Contains(part, StringComparison.OrdinalIgnoreCase)))
            .OrderBy(entry => entry.Done)
            .Select(entry => new FoundThing(FoundPage.Lists, entry.Text, entry.Done ? $"Notes, {ListName(entry.List)}, checked" : $"Notes, {ListName(entry.List)}") { Entry = entry });
    }

    /// <summary>Lists live on the Notes page, so a list entry reads "Notes, Shopping list".</summary>
    private static string ListName(string list) =>
        list.EndsWith(" list", StringComparison.OrdinalIgnoreCase) || list.Equals("list", StringComparison.OrdinalIgnoreCase) ? list : list + " list";

    private static IEnumerable<FoundThing> Notes(INotesData? notes, string words) =>
        (notes?.SearchNotes(words) ?? [])
            .Select(note => new FoundThing(FoundPage.Notes, note.Title, note.About is { Length: > 0 } about ? $"Notes, {about}" : "Notes") { NoteId = note.Id });

    private static IEnumerable<FoundThing> History(IHistoryData? history, string words, int limit) =>
        (history?.SearchHistory(words, limit, HistoryFilter.All) ?? [])
            .Select(row => new FoundThing(FoundPage.History, row.Entry.Title, $"History, {row.Entry.Label.ToLowerInvariant()} {Day(DateOnly.FromDateTime(row.Entry.At))}") { History = row.Entry });

    private static IEnumerable<FoundThing> Purchases(IBudgetData? budget, string words, int limit) =>
        (budget?.SearchPurchases(words, limit) ?? [])
            .Select(row => new FoundThing(FoundPage.Budget, MerchantName.Clean(row.Title), $"Budget, {Day(row.Date)}, {Briefing.Money(row.AmountCents)}") { Purchase = row });

    private static string[] Parts(string words) => words.Split(' ', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);

    private static string Day(DateOnly date) => date.ToString("MMM d", CultureInfo.InvariantCulture);
}
