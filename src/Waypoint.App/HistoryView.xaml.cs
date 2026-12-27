using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using Waypoint.Core;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Mcp;
using Waypoint.Core.Remote;

namespace Waypoint.App;

/// <summary>
/// What's been finished, canceled, reopened, or gone by. The column picks which, and its search narrows them.
/// Unchecking a row puts it back on the list. Nothing is added here, so the column has no +.
/// </summary>
public partial class HistoryView : UserControl
{
    private const int Shown = 100;
    private const string ViewKey = "history_view";

    private static readonly (HistoryFilter Filter, string Label)[] Views =
    [
        (HistoryFilter.All, "All"),
        (HistoryFilter.Completed, "Done"),
        (HistoryFilter.Canceled, "Canceled"),
        (HistoryFilter.Reopened, "Reopened"),
        (HistoryFilter.Past, "Past"),
    ];

    /// <summary>The view of what AI apps changed, shown only when this PC keeps that log.</summary>
    private const string AiAppsKey = "AiApps";

    private readonly RefreshGate _gate = new();
    private IHistoryData? _history;
    private IAppChanges? _appChanges;
    private Action _changed = null!;
    private bool _menuOpen;

    /// <summary>How long after a delete the rows drawn again still take the keyboard to the row that took its place.</summary>
    internal static readonly TimeSpan FocusAfterFor = TimeSpan.FromSeconds(3);

    /// <summary>
    /// Where the keyboard goes once the rows are drawn again after a row it was on is deleted, and when that was. A
    /// drawing that doesn't come soon, because reading failed or nothing changed, lets it go, so a much later one
    /// never takes the keyboard from wherever it is by then.
    /// </summary>
    private (string? Next, int Index, DateTime At)? _focusAfter;

    /// <summary>No row is shorter than this.</summary>
    private const double LeastRowHeight = 40;

    /// <summary>The rows on the page so far, for the tests to count. The ones that fill the screen are drawn first.</summary>
    internal int RowsDrawn => DrawnRows.Drawn(Entries);

    public HistoryView()
    {
        InitializeComponent();
        Motion.SetFadeOnShow(Empty, true);
    }

    /// <summary>The view and search last shown, so another view slides in and a new search just draws.</summary>
    private string? _shownView;
    private string? _shownSearch;

    private PageWork _work = PageWork.Local;

    /// <summary>How the page reads and changes its data: straight away on this PC's database.</summary>
    internal PageWork Work
    {
        get => _work;
        set
        {
            _work = value;
            Column.Work = value;
        }
    }

    /// <summary>Draws the rows again from what's read.</summary>
    private void ShowSoon() => Work.Show(() => Refresh(force: true), () => Refresh(force: false));

    /// <summary>Draws the rows again once this page's changes are done, so it never shows a moment between two of them.</summary>
    private void ShowAfterChanges() => Work.ShowAfterChanges(nameof(Refresh), () => Refresh(force: true), () => Refresh(force: false));

    public void Connect(WaypointDatabase database, Action changed) => Connect(new LocalHistoryData(database), changed);

    public void Connect(IHistoryData history, Action changed)
    {
        _history = history;
        _changed = changed;

        Column.Connect(history, ViewKey);
        SetViews();
        Column.SelectionChanged += _ => ShowSoon();
        Column.SearchChanged += _ => ShowSoon();
        Scroll.LostKeyboardFocus += (_, _) => Work.Show(Refresh);
    }

    /// <summary>
    /// Adds the AI apps view, where each change an AI app made through Waypoint's tools can be undone. Only a PC that
    /// keeps its data itself has that log.
    /// </summary>
    internal void ConnectAppChanges(IAppChanges changes)
    {
        _appChanges = changes;
        SetViews();
    }

    private void SetViews()
    {
        var views = Views.Select(view => new ColumnEntry(view.Filter.ToString(), view.Label)).ToList();
        if (_appChanges is not null)
        {
            views.Add(new ColumnEntry(AiAppsKey, "AI apps"));
        }

        Column.SetEntries(views);
    }

    public void Refresh() => Refresh(force: false);

    /// <summary>For Find anywhere: All, searched for the row's title, with the row brought into view.</summary>
    public void Reveal(HistoryEntry entry)
    {
        Column.Select(HistoryFilter.All.ToString());
        Column.SetSearch(entry.Title);
        ShowSoon();

        Dispatcher.InvokeAsync(() =>
        {
            // It may be further down than has been drawn yet, so the rows down to it are drawn now.
            var row = DrawnRows.DrawThrough<HistoryRow>(Entries, found => found.Entry.Id == entry.Id);
            Entries.UpdateLayout();
            if (row is not null && Entries.ItemContainerGenerator.ContainerFromItem(row) is FrameworkElement container)
            {
                container.BringIntoView();
            }
        }, DispatcherPriority.Loaded);
    }

    private HistoryFilter Filter =>
        Enum.TryParse<HistoryFilter>(Column.SelectedKey, out var filter) ? filter : HistoryFilter.All;

    private void Refresh(bool force)
    {
        if (_history is null || (_menuOpen && !force))
        {
            LetFocusAfterGo();
            return;
        }

        var filter = Filter;
        var aiApps = Column.SelectedKey == AiAppsKey && _appChanges is not null;
        PageTitle.Text = aiApps ? "AI apps" : filter == HistoryFilter.All ? "History" : Views.First(view => view.Filter == filter).Label;

        var rows = aiApps
            ? _appChanges!.GetAppChanges(Shown * 5)
                .Select(found => (IRow)new AppChangeRow(found.Change, found.CanUndo))
                .Where(row => row.Title.Contains(Column.SearchText.Trim(), StringComparison.OrdinalIgnoreCase))
                .Take(Shown)
                .ToList()
            : _history.SearchHistory(Column.SearchText, Shown, filter).Select(found => (IRow)new HistoryRow(found.Entry, found.CanReopen)).ToList();
        // The empty line names the search, so it changes with the words even when nothing is found either way.
        var signature = $"{(aiApps ? AiAppsKey : filter)}\n{(rows.Count == 0 ? Column.SearchText.Trim() : "")}\n{string.Join('\n', rows.Select(row => $"{row.Key}\t{row.Title}\t{row.Details}\t{row.BoxVisibility}"))}";
        if (!_gate.ShouldRebuild(signature, busy: !force && Scroll.IsKeyboardFocusWithin))
        {
            LetFocusAfterGo();
            return;
        }

        // An entry deleted folds away and a new one fades in. Another view comes in like a page, and a new search
        // just draws.
        var view = aiApps ? AiAppsKey : filter.ToString();
        var search = Column.SearchText.Trim();
        var moved = _shownView is not null && _shownView != view;
        var sameView = view == _shownView && search == _shownSearch;
        _shownView = view;
        _shownSearch = search;

        // A row that says what it said stays as it is, so one more thing finished draws one row.
        DrawnRows.Show(Entries, Scroll, LeastRowHeight, rows, (shown, row) => shown.LooksLike(row), animate: sameView, after: () =>
        {
            if (_focusAfter is { } after)
            {
                _focusAfter = null;
                if (DateTime.UtcNow - after.At < FocusAfterFor)
                {
                    Dispatcher.BeginInvoke(() => FocusRow(after.Next, after.Index), DispatcherPriority.Loaded);
                }
            }
        });
        if (moved && IsVisible)
        {
            Motion.PageIn(Entries);
        }
        Empty.Visibility = rows.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        Empty.Text = aiApps && Column.SearchText.Trim().Length == 0
            ? "Changes AI apps make through Waypoint's tools show up here, where each one can be undone."
            : EmptyText(filter, Column.SearchText);
    }

    /// <summary>What an empty view says: what would show up there, or, for a search, where else the thing might be.</summary>
    internal static string EmptyText(HistoryFilter filter, string? search)
    {
        var words = search?.Trim() ?? "";
        if (words.Length > 0)
        {
            return $"{CardLabels.NothingMatches("in History", words)} Open things are on To do, and Ctrl+K looks through every page.";
        }

        return filter switch
        {
            HistoryFilter.Completed => "Things you finish show up here.",
            HistoryFilter.Canceled => "Things you cancel show up here.",
            HistoryFilter.Reopened => "Things you put back on To do show up here.",
            HistoryFilter.Past => "Events that went by without being checked off show up here.",
            _ => "Nothing here yet. Things you finish or cancel show up here.",
        };
    }

    private void OnRowUnchecked(object sender, RoutedEventArgs e)
    {
        if (((CheckBox)sender).DataContext is IRow touched)
        {
            // It's drawn again, so its box is back as it was if nothing was put back.
            DrawnRows.Touch(Entries, touched);
        }

        switch (((CheckBox)sender).DataContext)
        {
            case HistoryRow row:
                Reopen(row);
                break;
            case AppChangeRow change:
                Undo(change);
                break;
        }
    }

    private void OnRowMenuOpening(object sender, ContextMenuEventArgs e)
    {
        e.Handled = true;
        var element = (FrameworkElement)sender;
        _menuOpen = true;
        RowMenu.Open(element, e, MenuFor((IRow)element.DataContext, element.IsKeyboardFocusWithin), () => _menuOpen = false);
    }

    /// <summary>The ⋯ on a row opens the same menu as a right-click, under the button.</summary>
    private void OnRowMenuClicked(object sender, RoutedEventArgs e)
    {
        var button = (FrameworkElement)sender;
        _menuOpen = true;
        RowMenu.Open(button, PlacementMode.Bottom, MenuFor((IRow)button.DataContext, refocus: true), () => _menuOpen = false);
    }

    /// <summary>Delete on a row's box or ⋯ takes it out of History, as the menu's Delete does, with Undo.</summary>
    private void OnRowKey(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Delete && Keyboard.Modifiers == ModifierKeys.None && e.OriginalSource is ButtonBase
            && ((FrameworkElement)sender).DataContext is HistoryRow row)
        {
            e.Handled = true;
            Delete(row, refocus: true);
        }
    }

    /// <summary>A delete's wish to move the keyboard ends once it's older than <see cref="FocusAfterFor"/>.</summary>
    private void LetFocusAfterGo()
    {
        if (_focusAfter is { At: var at } && DateTime.UtcNow - at >= FocusAfterFor)
        {
            _focusAfter = null;
        }
    }

    /// <summary>
    /// After a row the keyboard was on is deleted, it goes to the row that took its place, or the one above at the end,
    /// or to Undo when no rows are left, so it isn't lost off the page.
    /// </summary>
    private void FocusRow(string? next, int index)
    {
        // Every row counts, drawn yet or not: the ones on screen can have some missing between them.
        var rows = DrawnRows.All(Entries).OfType<IRow>().ToList();
        if (rows.Count == 0)
        {
            if (Bar.FindName("UndoButton") is Button { IsVisible: true } undo)
            {
                undo.Focus();
            }

            return;
        }

        var row = rows.Find(found => found.Key == next) ?? rows[Math.Min(index, rows.Count - 1)];
        DrawnRows.DrawThrough<IRow>(Entries, found => ReferenceEquals(found, row));
        Entries.UpdateLayout();
        if (Entries.ItemContainerGenerator.ContainerFromItem(row) is not DependencyObject container)
        {
            return;
        }

        var stops = new List<Control>();
        Collect(container, stops);
        stops.FirstOrDefault(stop => stop.IsVisible && stop.Focusable && stop.IsEnabled)?.Focus();

        static void Collect(DependencyObject parent, List<Control> found)
        {
            for (var i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
            {
                var child = VisualTreeHelper.GetChild(parent, i);
                if (child is ButtonBase control)
                {
                    found.Add(control);
                }
                else
                {
                    Collect(child, found);
                }
            }
        }
    }

    private List<RowMenuEntry> MenuFor(IRow shown, bool refocus)
    {
        var entries = new List<RowMenuEntry>();
        if (shown is AppChangeRow change)
        {
            if (change.CanUndo)
            {
                entries.Add(new("Undo", () => Undo(change)));
            }

            entries.Add(new("Copy title", () => RowMenu.Copy(change.Change.Title)));
            return entries;
        }

        var row = (HistoryRow)shown;
        if (row.CanReopen)
        {
            entries.Add(new("Reopen", () => Reopen(row)));
        }

        entries.Add(new("Delete", () => Delete(row, refocus)));
        entries.Add(new("Copy title", () => RowMenu.Copy(row.Title)));
        return entries;
    }

    /// <summary>Takes the item out of History, and off the list if it's still there. Undo puts both back.</summary>
    private async void Delete(HistoryRow row, bool refocus = false)
    {
        var rows = DrawnRows.All(Entries).OfType<IRow>().ToList();
        var index = rows.FindIndex(found => found.Key == row.Key);
        var next = rows.ElementAtOrDefault(index + 1)?.Key;
        var (ok, deleted) = await Change(() => _history!.DeleteHistoryItem(row.Entry, DateTime.Now));
        if (!ok || deleted is null)
        {
            return;
        }

        if (refocus && index >= 0)
        {
            _focusAfter = (next, index, DateTime.UtcNow);
        }

        Bar.Show($"Deleted {row.Title}", async () =>
        {
            var (undone, _) = await Change(() =>
            {
                _history!.UndoDelete(deleted, DateTime.Now);
                return true;
            });
            if (undone)
            {
                ShowAfterChanges();
                _changed();
            }
        });
        ShowAfterChanges();
        _changed();
    }

    private async void Reopen(HistoryRow row)
    {
        // If the change wasn't made the rows are built again, so the box goes back to checked, since nothing was put back.
        var (ok, _) = await Change(() => _history!.ReopenEntry(row.Entry));
        if (!ok)
        {
            _gate.Invalidate();
        }

        ShowAfterChanges();
        _changed();
    }

    /// <summary>Undoes what an AI app did, if it still stands as the app left it, and says how that went.</summary>
    private async void Undo(AppChangeRow row)
    {
        var (ok, said) = await Change(() => _appChanges!.UndoAppChange(row.Change.Id, DateTime.Now));
        _gate.Invalidate();
        if (ok)
        {
            Bar.Show(said);
        }

        ShowAfterChanges();
        _changed();
    }

    /// <summary>
    /// Runs a change and tells the bar it happened.
    /// </summary>
    private async Task<(bool Ok, T Result)> Change<T>(Func<T> change, [System.Runtime.CompilerServices.CallerMemberName] string what = "")
    {
        var result = await Work.Run(change, what);
        Bar.Changed();
        return (true, result);
    }

    /// <summary>What a row shows, so History's rows and the AI apps rows share one look.</summary>
    private interface IRow
    {
        string Key { get; }

        string Title { get; }

        string Details { get; }

        Visibility BoxVisibility { get; }

        /// <summary>True when drawing <paramref name="other"/> would show and do just what this one does.</summary>
        bool LooksLike(IRow other);
    }

    /// <summary>
    /// One change an AI app made. Its box is checked while the change stands, and unchecking it undoes the change.
    /// It isn't struck through, since it isn't something finished.
    /// </summary>
    private sealed class AppChangeRow(AppChange change, bool canUndo) : IRow
    {
        public AppChange Change => change;

        public bool CanUndo => canUndo;

        public string Key => $"app{change.Id}";

        public bool LooksLike(IRow other) => other is AppChangeRow row && change == row.Change && canUndo == row.CanUndo;

        public Visibility BoxVisibility => canUndo ? Visibility.Visible : Visibility.Hidden;

        public TextDecorationCollection? Strike => null;

        public string Title => change.Describe();

        public string BoxTip => "Uncheck to undo this";

        public string ReopenName => $"Undo: {Title}";

        public string MenuName => $"More for {Title}, {Details}";

        public string Details =>
            $"{(change.UndoneAt is not null ? "Undone. " : "")}From {change.Client ?? "an AI app"}, {change.At.ToString("MMM d, h:mm tt", CultureInfo.InvariantCulture)}";

        public override string ToString() => $"{Title}, {Details}";
    }

    private sealed class HistoryRow(HistoryEntry entry, bool canReopen) : IRow
    {
        public HistoryEntry Entry => entry;

        public string Key => entry.Id.ToString(CultureInfo.InvariantCulture);

        // An entry's reminders are a list, which two readings never share, so they're compared one by one.
        public bool LooksLike(IRow other) => other is HistoryRow row && canReopen == row.CanReopen
            && entry with { Reminders = row.Entry.Reminders } == row.Entry && entry.Reminders.SequenceEqual(row.Entry.Reminders);

        public string BoxTip => "Uncheck to put it back on To do";

        public bool CanReopen => canReopen;

        public Visibility BoxVisibility => canReopen ? Visibility.Visible : Visibility.Hidden;

        /// <summary>A reopened row isn't closed, so it isn't struck through.</summary>
        public TextDecorationCollection? Strike => entry.Action == HistoryAction.Reopened ? null : TextDecorations.Strikethrough;

        public string Title => entry.Title;

        /// <summary>The box's name, so each one says which item it puts back.</summary>
        public string ReopenName => $"Put {entry.Title} back on the list";

        /// <summary>The ⋯ button's name, so each one says whose menu it opens and what the row is.</summary>
        public string MenuName => $"More for {entry.Title}, {Details}";

        public string Details => $"{Label(entry)} {entry.At.ToString("MMM d", CultureInfo.InvariantCulture)}";

        /// <summary>Done, the one word the PC uses for a finished item, as on To do and History's filter.</summary>
        internal static string Label(HistoryEntry entry) => entry.Action == HistoryAction.Done ? "Done" : entry.Label;

        /// <summary>What a screen reader says for the row, rather than the class name.</summary>
        public override string ToString() => $"{Title}, {Details}";
    }
}
