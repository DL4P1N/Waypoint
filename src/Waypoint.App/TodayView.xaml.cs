using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Globalization;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using Waypoint.Core;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.App;

/// <summary>
/// Tasks only: the days' groups, what to start next, and the week. Money, the figures and tonight are on Home.
/// The column filters it by class, Personal, or the user's own filters, and + adds by hand with no sorter.
/// </summary>
public partial class TodayView : UserControl
{
    private const string FilterKey = "todo_filter";
    private const string HideFinishedKey = "todo_hide_finished";
    private const string AllKey = "all";
    private const string NewFilterKey = "filter";
    private const string StartMethod = "menu";
    private const string EnergyMethod = Activation.EnergyMethod;
    private const string ViewKey = "todo_view";
    private const string WeekValue = "week";
    private const string ListValue = "list";
    private const string SkippedKey = "todo_suggestion_skipped";
    private const string SuggestedMethod = "suggested";

    private const string SetupKey = "todo_setup_card";
    private const string SetupOpenedKey = "todo_setup_opened";
    private const string SetupShowing = "showing";
    private const string SetupDone = "done";

    /// <summary>What an empty To do says, with where to start.</summary>
    internal const string EmptyHint = "Nothing on To do yet. Type anything in Ask on the right, or press +.";

    // While the setup card's first line says to add a task with + or Ask, the empty line doesn't say it again.
    private const string EmptyBesideSetup = "Nothing on To do yet.";

    /// <summary>What Start and the energy buttons say when there's nothing to pick, pointing at where things get added.</summary>
    internal const string NothingToPick = "Nothing to pick yet. Type anything in Ask, or use + to add a task.";

    private static readonly ColumnAddChoice[] AddChoices =
    [
        new(nameof(ItemKind.Task), "Task"),
        new(nameof(ItemKind.Deadline), "Deadline"),
        new(nameof(ItemKind.Reminder), "Reminder"),
        new(nameof(ItemKind.Event), "Event"),
        new(nameof(ItemKind.Exam), "Exam"),
        new(WaitingKey, "Waiting on", ShortcutName: "waiting-on item"),
        new(NewFilterKey, "Filter", InColumnMenu: true),
    ];

    private readonly RefreshGate _rowsGate = new();
    private IReadOnlyList<ToDoFilter> _filters = [];
    private IReadOnlyList<ToDoFilter> _calendarFilters = [];
    private IReadOnlyDictionary<long, long> _eventCalendars = new Dictionary<long, long>();
    private IReadOnlyDictionary<long, ItemPlacement> _placements = new Dictionary<long, ItemPlacement>();
    private IReadOnlyDictionary<long, Waypoint.Core.Calendar.CalendarStandIn> _standIns = new Dictionary<long, Waypoint.Core.Calendar.CalendarStandIn>();
    private IToDoData _database = null!;
    private Action _openMoney = null!;
    private Action<StoredItem> _breakDown = null!;
    private Action<string> _reply = null!;
    private Action _changed = null!;
    private BedtimeStatus? _tonight;
    private bool _showingHideFinished;

    /// <summary>The widest the rows get, margins included, so a big window doesn't spread a row across the screen.</summary>
    public const double RowsMaxWidth = 812;


    private StudyOpportunity? _study;

    /// <summary>The study window when it's what the suggestion card shows.</summary>
    private StudyOpportunity? _suggestedStudy;
    private bool _menuOpen;

    /// <summary>A rebuild asked for while a menu was open, so it runs once the menu has gone.</summary>
    private bool _rebuildWaiting;
    private bool _weekShown;
    private ClassSchedule? _classes;
    private StoredItem? _suggested;
    private bool _sessionGoing;

    /// <summary>The last thing this page said in Ask, so the same empty answer isn't repeated. Any change forgets it.</summary>
    private string? _lastSaid;

    // Kept by item ref rather than by row, so a refresh that rebuilds the rows keeps what was selected.
    private readonly HashSet<string> _selected = [];

    // Rows opened with Show full text, kept the same way, so a refresh doesn't fold them back up.
    private readonly HashSet<string> _expanded = [];
    private List<ItemRow> _rowOrder = [];
    private string? _anchor;

    public TodayView()
    {
        InitializeComponent();
        Groups.ItemsSource = _shownGroups;

        // Rows left to draw wait while the list is out of sight, and carry on when it's back.
        ItemsScroll.IsVisibleChanged += (_, _) => DrawRestLater();
    }

    /// <summary>How the page reads and changes its data: straight away on this PC's database.</summary>
    internal PageWork Work { get; set; } = PageWork.Local;

    /// <summary>
    /// What a box was last clicked to, while that change is on its way, by item. A second click on the same row before
    /// the first is saved compares with this, not the row's saved state, so it isn't mistaken for the row filling in.
    /// </summary>
    private readonly Dictionary<string, (StoredItem Item, bool Done)> _doneWanted = new(StringComparer.Ordinal);

    /// <summary>Raised for "Study for this exam", so the window can open Notes and make practice questions there.</summary>
    public event Action<StoredItem>? StudyRequested;

    /// <summary>Raised by the setup card's lines that live on Settings, with the section to open, such as "work".</summary>
    public event Action<string>? SettingsRequested;

    /// <summary>The setup card's pay line: Budget with its pay schedule form open, the same form as + then Pay schedule.</summary>
    public event Action? PayScheduleRequested;

    /// <summary>Whether Break down asks AI for the steps. While it doesn't, the row opens the Add steps box instead.</summary>
    internal Func<bool> BreaksDownWithAi { get; set; } = () => true;

    /// <summary>The class schedule for the week view, handed in from the settings the app loaded at startup.</summary>
    public ClassSchedule? Classes
    {
        get => _classes;
        set
        {
            _classes = value;
            if (_database is not null)
            {
                Work.Show(() =>
                {
                    ShowItems(force: true);
                    ShowSuggestion();
                }, () =>
                {
                    ShowItems();
                    ShowSuggestion();
                });
            }
        }
    }

    /// <summary>Tonight's bedtime schedule, so study windows stop where the wind-down starts.</summary>
    public BedtimeSchedule? Bedtime { get; set; }

    /// <summary>
    /// Where "What is this?" and Hide this series go for a calendar row (docs/design/general-calendar-plan.md 3.4). Without
    /// one, calendar rows don't offer them.
    /// </summary>
    public ISettingsData? Corrections { get; set; }

    private WaypointDatabase? _localDatabase;
    private ISessionData? _sessions;

    /// <summary>
    /// Tonight's card and paused sessions, through the same calls as the assistant's ops. Without one
    /// set, this PC's database is used with <see cref="Bedtime"/>.
    /// </summary>
    public ISessionData? Sessions
    {
        get => _sessions ?? (_localDatabase is { } database ? new LocalSessionData(database, Bedtime) : null);
        set => _sessions = value;
    }

    private IFeedbackData? _feedback;

    /// <summary>Where This didn't help is kept: what the window sets, or else this PC's database.</summary>
    public IFeedbackData? FeedbackData
    {
        get => _feedback ?? (_localDatabase is { } database ? new LocalFeedbackData(database) : null);
        set => _feedback = value;
    }

    /// <param name="breakDown">Asks AI for the steps of one item.</param>
    public void Connect(WaypointDatabase database, Action openMoney, Action<StoredItem> breakDown, Action<string> reply, Action changed)
    {
        _localDatabase = database;
        Connect(new LocalToDoData(database), openMoney, breakDown, reply, changed);
    }

    /// <summary>The page reads and changes everything through <paramref name="database"/>, which is this PC's database.</summary>
    public void Connect(IToDoData database, Action openMoney, Action<StoredItem> breakDown, Action<string> reply, Action changed)
    {
        _database = database;
        _openMoney = openMoney;
        _breakDown = breakDown;
        _reply = reply;
        _changed = changed;

        _showingHideFinished = true;
        HideFinished.IsChecked = Work.Peek(() => database.GetPreference(HideFinishedKey)) == "1";
        _showingHideFinished = false;
        Column.Work = Work;
        Work.Peek(() => Column.Connect(database, FilterKey));
        Column.AddChoices = AddChoices;
        Column.QuickAdd = AddChoices[0];
        Column.QuickAddIn = new Dictionary<string, ColumnAddChoice> { [WaitingKey] = AddChoices.Single(choice => choice.Key == WaitingKey) };
        Column.ExtraMenu = FilterMenu;
        Column.SelectionChanged += _ => Work.Show(() => ShowItems(force: true, toTop: true), () => ShowItems());
        Column.SearchChanged += _ => Work.Show(() => ShowItems(force: true, toTop: true), () => ShowItems());
        Column.AddChosen += OnAddChosen;
        Column.Reordered += (_, keys) =>
        {
            var ids = keys.Select(FilterId).OfType<long>().ToList();
            Work.Fire(() => _database.SetToDoFilterOrder(ids));
        };
        Column.RenameRequested += OnFilterRenamed;
        SuggestionFeedback.Keeping = () =>
        {
            // Taken as it's pressed, since the card may move on before the feedback is saved.
            var feedback = FeedbackData!;
            var reference = _suggested is { } shown ? ItemRef.Format(shown) : null;
            var at = DateTime.Now;
            return () => feedback.AddFeedback(Feedback.Suggestion, reference, at);
        };
        SuggestionFeedback.Noted = (id, note) => FeedbackData!.NoteFeedback(id, note);
        RowFeedback.Noted = (id, note) => FeedbackData!.NoteFeedback(id, note);
        SuggestionFeedback.Work = Work;
        RowFeedback.Work = Work;

        Work.Fire(DecideSetupCard);
        _weekShown = Work.Peek(() => database.GetPreference(ViewKey)) == WeekValue;
        WeekPage.Connect(OpenItemMenu);
        WeekPage.WeekChanged += () => Work.Show(() => ShowItems(force: true), () => ShowItems());
        WeekPage.UndatedClicked += ShowUndated;
        ShowView();
    }

    private void OnViewToggleClicked(object sender, RoutedEventArgs e)
    {
        _weekShown = !_weekShown;
        SaveView();
        ShowView();
        Work.Show(() => ShowItems(force: true), () => ShowItems());
    }

    /// <summary>Remembers the list or the week, whichever is showing now.</summary>
    private void SaveView()
    {
        var view = _weekShown ? WeekValue : ListValue;
        Work.Fire(() => _database.SetPreference(ViewKey, view));
    }

    /// <summary>Switches to the list and scrolls to its No date group, which is where the week leaves those items.</summary>
    private void ShowUndated()
    {
        _weekShown = false;
        SaveView();
        ShowView();
        Work.Show(() => ShowItems(force: true), () => ShowItems());

        // Queued after ShowItems puts the old place back, so this one wins.
        Dispatcher.InvokeAsync(() =>
        {
            var label = ItemGroups.DayLabel(null, DateOnly.FromDateTime(DateTime.Now));
            var group = _groups.FirstOrDefault(row => row.Label == label);
            if (group is null)
            {
                return;
            }

            // Everything above it is drawn first, so it's where it will stay.
            DrawThrough(_groups.TakeWhile(before => before != group).Sum(before => before.RowCount) + RowsToFill(0));
            ItemsScroll.UpdateLayout();
            if (Groups.ItemContainerGenerator.ContainerFromItem(group) is UIElement container && ItemsScroll.Content is UIElement content)
            {
                ItemsScroll.ScrollToVerticalOffset(container.TranslatePoint(new Point(0, 0), content).Y);
            }
        }, DispatcherPriority.Loaded);
    }

    /// <summary>
    /// Shows one item, for a link in a reply: an event on its week in the week view, anything else selected in the
    /// list and scrolled to. A filter or search that would hide it goes back to All, and a wait that isn't due yet,
    /// which All leaves out, opens under Waiting on.
    /// </summary>
    public void Reveal(StoredItem item)
    {
        Work.Peek(LoadWaiting);

        // Its steps show with it, so a step goes where its wait is.
        var wait = WaitingFor(item)
            ?? (ItemRef.TryParse(item.ParentRef, out var source, out var parent) && source == ItemSource.Capture ? _waiting.GetValueOrDefault(parent) : null);
        if (wait is not null && !wait.IsDue(DateOnly.FromDateTime(DateTime.Now)))
        {
            Column.Select(WaitingKey);
        }
        else if (SelectedFilter is not null || ShowingWaiting)
        {
            Column.Select(AllKey);
        }

        if (!ToDoFilters.MatchesSearch(Column.SearchText, item, null))
        {
            Column.SetSearch("");
        }

        var key = ItemRef.Format(item);
        if (item.DueDate is { } date && (item.Kind == ItemKind.Event || ItemGroups.IsScheduled(item)))
        {
            _weekShown = true;
            SaveView();
            ShowView();
            WeekPage.ShowWeekOf(date);
            Work.Show(() => ShowItems(force: true), () => ShowItems());
            return;
        }

        _weekShown = false;
        SaveView();
        ShowView();
        _selected.Clear();
        _selected.Add(key);
        _anchor = key;
        Work.Show(() => ShowItems(force: true), () => ShowItems());

        // Queued after ShowItems puts the old place back, so this one wins.
        Dispatcher.InvokeAsync(() =>
        {
            if (_rowOrder.FirstOrDefault(row => row.Key == key) is not { } row)
            {
                return;
            }

            // It may be further down than has been drawn yet, so the rows down to it are drawn now.
            var before = 0;
            var wanted = new HashSet<string>(StringComparer.Ordinal) { key };
            foreach (var group in _groups)
            {
                if (group.Holds(wanted))
                {
                    DrawThrough(before + group.RowCount + RowsToFill(0));
                    ItemsScroll.UpdateLayout();
                    break;
                }

                before += group.RowCount;
            }

            Shown(Groups, row)?.BringIntoView();
        }, DispatcherPriority.Loaded);
    }

    /// <summary>The element on screen showing a row, found by its data.</summary>
    private static FrameworkElement? Shown(DependencyObject root, object data)
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(root); i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            if (child is FrameworkElement { DataContext: var context } element && ReferenceEquals(context, data))
            {
                return element;
            }

            if (Shown(child, data) is { } deeper)
            {
                return deeper;
            }
        }

        return null;
    }

    /// <summary>Raised when the page switches between the list and the week, so the window can give the week more room.</summary>
    public event Action? WeekShownChanged;

    /// <summary>Whether the week is showing rather than the list.</summary>
    public bool WeekShown => _weekShown;

    private void ShowView()
    {
        WeekShownChanged?.Invoke();
        ViewToggle.Content = _weekShown ? "List view" : "Week view";
        var switched = (_weekShown ? (UIElement)WeekPage : ItemsScroll).Visibility != Visibility.Visible;
        WeekPage.Visibility = _weekShown ? Visibility.Visible : Visibility.Collapsed;
        ItemsScroll.Visibility = _weekShown ? Visibility.Collapsed : Visibility.Visible;

        // The week and the list come in like pages when switched between.
        if (switched && IsVisible)
        {
            Motion.PageIn(_weekShown ? (UIElement)WeekPage : ItemsScroll);
        }

        PlaceCards();
        if (_weekShown)
        {
            Empty.Visibility = Visibility.Collapsed;
            ClearSelection();
        }
    }

    /// <summary>The most of the page's height the cards take above the week, which needs the rest for its hours.</summary>
    internal const double WeekCardsShare = 0.3;

    /// <summary>
    /// The cards scroll with the list, so in a short window they move out of the way of the rows. The week scrolls
    /// only its hours, so there they sit above it in a strip of their own, kept to a share of the height.
    /// </summary>
    private void PlaceCards()
    {
        if (Cards.Parent is Border list)
        {
            list.Child = null;
        }
        else if (Cards.Parent is ScrollViewer week)
        {
            week.Content = null;
        }

        if (_weekShown)
        {
            WeekCards.Content = Cards;
        }
        else
        {
            ListCards.Child = Cards;
        }

        WeekCards.Visibility = _weekShown ? Visibility.Visible : Visibility.Collapsed;
        FitWeekCards();
    }

    /// <summary>Where the list goes back to once rebuilt rows are laid out, moved along with any card above that grew or shrank meanwhile.</summary>
    private double? _restoreOffset;

    /// <summary>
    /// A card above the rows that grows or shrinks, such as the suggestion moving on, would push the rows under the
    /// eye, so the list scrolls by the same amount and the rows stay put. At the top, the cards are what's being
    /// read, so it stays at the top.
    /// </summary>
    private void OnListCardsResized(object sender, SizeChangedEventArgs e)
    {
        var change = e.NewSize.Height - e.PreviousSize.Height;
        if (_weekShown || !e.HeightChanged || e.PreviousSize.Height <= 0 || e.NewSize.Height <= 0 || change == 0)
        {
            return;
        }

        if (_restoreOffset is { } waiting)
        {
            _restoreOffset = waiting > 0 ? Math.Max(0, waiting + change) : waiting;
        }
        else if (ItemsScroll.VerticalOffset > 0)
        {
            ItemsScroll.ScrollToVerticalOffset(Math.Max(0, ItemsScroll.VerticalOffset + change));
        }
    }

    private void FitWeekCards() => WeekCards.MaxHeight = Math.Max(96, ActualHeight * WeekCardsShare);

    protected override void OnRenderSizeChanged(SizeChangedInfo sizeInfo)
    {
        base.OnRenderSizeChanged(sizeInfo);
        FitWeekCards();
    }

    public void Refresh(BedtimeStatus? tonight)
    {
        _lastSaid = null;

        // Read once for the whole page, since every part of it goes by the same open items.
        var open = _database.GetOpenItems();
        ShowFilters(open: open);
        ShowItems(open: open);
        ShowCalendarFollows();
        ShowCalendarQuiet();
        _tonight = tonight;
        FindStudy(tonight, open);
        ShowSuggestion(open);
        ShowSetup();
    }

    /// <summary>Rows wait while one has focus, so they catch up here.</summary>
    private void OnRowsLeft(object sender, KeyboardFocusChangedEventArgs e) =>
        Dispatcher.BeginInvoke(() => Work.Show(() => ShowItems()), DispatcherPriority.Background);

    /// <summary>Says when the calendars have nothing in the coming week, so a quiet To do isn't mistaken for a broken one.</summary>
    private void ShowCalendarQuiet() =>
        CalendarQuiet.Visibility = _database.CalendarWeekIsQuiet(DateOnly.FromDateTime(DateTime.Now)) ? Visibility.Visible : Visibility.Collapsed;

    /// <summary>Opens the Waiting on entry, for Home's Waiting on link.</summary>
    public void ShowWaiting() => Column.Select(WaitingKey);

    /// <summary>
    /// Plan 2.5: items that calendar reads moved along with their events get the undo bar, "Moved Paper 2 to Friday, as
    /// Made up school says." Undo puts them back on their old days, where they stay.
    /// </summary>
    private void ShowCalendarFollows()
    {
        var follows = _database.TakeCalendarFollows();
        if (follows.Count == 0)
        {
            return;
        }

        Bar.Show(Waypoint.Core.Calendar.CalendarFollows.Message(follows, DateOnly.FromDateTime(DateTime.Now)), async () =>
        {
            if (await Try(() => _database.KeepItemDates(follows, DateTime.Now), "KeepItemDates"))
            {
                Acted();
            }
        });
    }

    /// <summary>
    /// Rows only rebuild when something changed and nobody is working in them. Steps stay in the list
    /// so they can show under their parent, and the filter and search only ask about top rows.
    /// </summary>
    private void ShowItems(bool force = false, bool toTop = false, IReadOnlyList<StoredItem>? open = null)
    {
        // Rebuilding the rows would take the open menu's row away from under it. A menu's own action runs before
        // the menu has finished closing, so the rebuild it asks for waits here and runs as soon as it's gone.
        if (_menuOpen)
        {
            _rebuildWaiting = true;
            return;
        }

        // Rows on their way out finish folding first, and then the list is read afresh.
        if (_folding)
        {
            return;
        }

        var today = DateOnly.FromDateTime(DateTime.Now);
        var hideFinished = HideFinished.IsChecked == true;
        var filter = SelectedFilter;
        LoadWaiting();
        var search = Column.SearchText;
        // Purchases and shopping are stored open but aren't things to do, so neither the rows, the counts, nor the week show them.
        var everything = ItemGroups.WithFinished((open ?? _database.GetOpenItems()).Where(ItemGroups.IsToDo), _database.GetFinishedForList(DateTime.Now));
        var all = everything
            .Where(item => !hideFinished || !item.Done)
            .ToList();
        ShowFinishedCount(everything, filter, search, today);
        var stepsOf = ItemGroups.StepsFinder(all);
        var items = all
            .Where(item => item.ParentRef is not null
                || (Shows(filter, item) && PassesWaiting(item, search, today) && ToDoFilters.MatchesSearch(search, item, Placement(item), stepsOf(item))))
            .ToList();

        var signature = string.Join('\n', items
            .Select(item => $"{ItemRef.Format(item)}\t{item.Title}\t{item.DueDate}\t{item.DueAt}\t{item.Done}\t{item.Kind}\t{item.ParentRef}\t{Placement(item)}")
            .Prepend($"{today}\t{filter?.Name}\t{search}\t{hideFinished}\t{Column.SelectedKey}\t{WaitingSignature()}"));
        if (force)
        {
            _rowsGate.Invalidate();
        }

        PageTitle.Text = ShowingWaiting ? "Waiting on" : filter?.Name ?? "To do";
        if (_weekShown)
        {
            ShowWeek(everything, items, filter, search, signature);
            return;
        }

        if (!_rowsGate.ShouldRebuild(signature, !force && RowsPanel.IsKeyboardFocusWithin))
        {
            return;
        }

        var shownSteps = ItemGroups.StepsFinder(items);
        var groups = ItemGroups.ByDay(items, today).Select(group => new GroupRow(group, shownSteps, _placements, WaitingFor)).ToList();
        var rows = groups.SelectMany(group => group.ScheduledRows.Concat(group.ToDoRows)).ToList();
        var keys = rows.SelectMany(row => row.Steps.Prepend(row)).Select(row => row.Key).ToHashSet(StringComparer.Ordinal);
        var view = $"{today}\t{filter?.Name}\t{search}\t{hideFinished}\t{Column.SelectedKey}";
        var sameView = view == _rowsView && _rowKeys is not null;
        var justFolded = _folded;
        _folded = false;
        if (sameView && !justFolded && FoldLeaving(keys))
        {
            return;
        }

        // A row that wasn't there a moment ago, in the same view, fades in. A new filter or search shows at once.
        foreach (var row in rows)
        {
            row.Enters = sameView && !_rowKeys!.Contains(row.Key);
        }

        _rowKeys = keys;
        _rowsView = view;
        if (sameView)
        {
            groups = groups.Select(group => _shownGroups.FirstOrDefault(shown => !shown.PutAway && shown.LooksLike(group) && !shown.Holds(_touched)) ?? group).ToList();
        }

        _touched.Clear();
        ShowSelection(groups);

        // Rows are rebuilt, so the place in the list is put back once they've been laid out.
        _restoreOffset = toTop ? 0 : ItemsScroll.VerticalOffset;
        _groups = groups;
        foreach (var gone in _shownGroups.Where(group => !group.PutAway).Except(groups).ToList())
        {
            if (sameView)
            {
                _shownGroups.Remove(gone);
            }
            else
            {
                // Taking a row off the page costs a tenth of drawing it, which adds up when a filter or a search
                // changes every row at once. So the old days are hidden, which is quick, and taken off in turns after.
                gone.PutAway = true;
            }
        }

        // Drawing a row takes a few milliseconds, so only the rows down to the bottom of what's on screen are drawn
        // now. The rest follow a few at a time, between key presses and clicks, and each day shows once its first row does.
        DrawThrough(RowsToFill(_restoreOffset.Value));
        DrawRestLater();
        Dispatcher.InvokeAsync(() =>
        {
            if (_restoreOffset is { } offset)
            {
                _restoreOffset = null;
                ItemsScroll.ScrollToVerticalOffset(offset);
            }
        }, DispatcherPriority.Loaded);
        Empty.Visibility = groups.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        Empty.Text = search.Trim().Length > 0 ? "Nothing matches that search."
            : ShowingWaiting ? "You're not waiting on anyone. Use + to add one."
            : filter is not null ? $"Nothing for {filter.Name}."
            : AllEmptyText;
    }

    /// <summary>
    /// Rows whose box was clicked or that folded away since the last rebuild. They may look different from what's saved,
    /// so their day is drawn again even when nothing about it changed.
    /// </summary>
    private readonly HashSet<string> _touched = new(StringComparer.Ordinal);

    /// <summary>Every day the list has, in order, whether its rows have been drawn yet or not.</summary>
    private List<GroupRow> _groups = [];

    /// <summary>
    /// The days on the page: the ones in <see cref="_groups"/> with at least one row drawn, then any from the view
    /// before that are hidden and still to be taken off.
    /// </summary>
    private readonly ObservableCollection<GroupRow> _shownGroups = [];

    /// <summary>How many hidden rows from the view before are taken off the page in one turn.</summary>
    private const int RowsAwayATurn = 30;

    /// <summary>Whether a turn at drawing more rows is already waiting.</summary>
    private bool _drawingRest;

    /// <summary>How many rows are drawn in one turn once the screen is full: few enough that a turn is never felt.</summary>
    internal const int RowsATurn = DrawnRows.RowsATurn;

    /// <summary>No row is shorter than this, so this many rows to a screen is never too few.</summary>
    private const double LeastRowHeight = 40;

    /// <summary>The rows on the page so far, for the tests to count.</summary>
    internal int RowsDrawn => _shownGroups.Where(group => !group.PutAway).Sum(group => group.Drawn);

    /// <summary>The hidden rows of views before this one that are still to be taken off the page, for the tests to count.</summary>
    internal int RowsPutAway => _shownGroups.Where(group => group.PutAway).Sum(group => group.Drawn);

    /// <summary>How many rows from the top it takes to fill the list down to the bottom of the screen, when it's scrolled to <paramref name="offset"/>.</summary>
    private int RowsToFill(double offset) => DrawnRows.RowsToFill(ItemsScroll, offset, LeastRowHeight);

    /// <summary>
    /// Draws the first <paramref name="count"/> rows of the list, those that aren't drawn already, and puts the days
    /// they're in on screen in order. Days that are in both the old list and the new stay as they are, so checking
    /// one off a long list draws only its own day again.
    /// </summary>
    private void DrawThrough(int count)
    {
        var at = 0;
        foreach (var group in _groups)
        {
            var index = _shownGroups.IndexOf(group);
            if (index < 0)
            {
                if (count <= 0)
                {
                    continue;
                }

                group.DrawThrough(count);
                _shownGroups.Insert(at, group);
            }
            else
            {
                if (index != at)
                {
                    _shownGroups.Move(index, at);
                }

                if (count > 0)
                {
                    group.DrawThrough(count);
                }
            }

            at++;
            count -= group.RowCount;
        }
    }

    /// <summary>How many rows from the top are drawn without a gap, or null when they all are.</summary>
    private int? DrawnWithoutGap()
    {
        var before = 0;
        foreach (var group in _groups)
        {
            if (group.Drawn < group.RowCount)
            {
                return before + group.Drawn;
            }

            before += group.RowCount;
        }

        return null;
    }

    /// <summary>
    /// Draws the rows that are left a few at a time, each turn waiting behind anything typed or clicked, so a long
    /// list never holds the window up. Once they're all drawn, the hidden rows of the view before are taken off the
    /// same way. It stops while the list is out of sight and picks up when it's back.
    /// </summary>
    private void DrawRestLater()
    {
        if (_drawingRest || !ItemsScroll.IsVisible || (DrawnWithoutGap() is null && !_shownGroups.Any(group => group.PutAway)))
        {
            return;
        }

        _drawingRest = true;
        Dispatcher.BeginInvoke(() =>
        {
            _drawingRest = false;
            if (!ItemsScroll.IsVisible)
            {
                return;
            }

            if (DrawnWithoutGap() is { } drawn)
            {
                DrawThrough(drawn + RowsATurn);
            }
            else if (_shownGroups.LastOrDefault(group => group.PutAway) is { } old && old.TakeOff(RowsAwayATurn))
            {
                _shownGroups.Remove(old);
            }

            DrawRestLater();
        }, DispatcherPriority.Background);
    }

    /// <summary>The rows the list last showed, and the view they were in, so a rebuild can tell what came and went.</summary>
    private HashSet<string>? _rowKeys;
    private string? _rowsView;
    private bool _folding;

    /// <summary>Set as folded rows finish, so the rebuild that follows doesn't fold them a second time.</summary>
    private bool _folded;

    /// <summary>
    /// Rows done (with Hide done on) or deleted fold away before the list is rebuilt, so the rows under them slide up
    /// rather than jump. True while they fold; the list is read again once they have. A big change just redraws.
    /// </summary>
    private bool FoldLeaving(IReadOnlySet<string> keys)
    {
        if (!Motion.Enabled)
        {
            return false;
        }

        var leavingRows = _rowOrder.Where(row => !keys.Contains(row.Key)).ToList();
        var leaving = leavingRows.Select(row => Shown(Groups, row)).OfType<FrameworkElement>().ToList();
        if (leaving.Count is 0 or > 8)
        {
            return false;
        }

        _touched.UnionWith(leavingRows.Select(row => row.Key));
        _folding = true;
        var left = leaving.Count;
        foreach (var element in leaving)
        {
            Motion.Fold(element, () =>
            {
                if (--left == 0)
                {
                    _folding = false;
                    _folded = true;
                    ShowItems(force: true);
                }
            });
        }

        return true;
    }

    /// <summary>
    /// The same items as the list, laid out by time. Classes and shifts follow the filter too: a class filter shows
    /// that class, Personal shows work, and All shows both. Free time counts everything with a time, shown or not.
    /// The grid has nothing to type in, so it rebuilds whenever it changed, which also moves the free time along with the clock.
    /// </summary>
    private void ShowWeek(IReadOnlyList<StoredItem> everything, IReadOnlyList<StoredItem> items, ToDoFilter? filter, string search, string itemSignature)
    {
        var now = DateTime.Now;
        var start = WeekPage.Start;
        var last = start.AddDays(6);
        bool InWeek(StoredItem item) => item.ParentRef is null && ItemGroups.IsToDo(item) && item.DueDate is { } date && date <= last && (item.LastDay ?? date) >= start;
        WeekEntry? Timed(StoredItem item) => WeekLayout.ItemEntry(item, Placement(item)?.EndTime);

        var classes = WeekLayout.ClassEntries(_classes, start);
        var shifts = WeekLayout.ShiftEntries(Enumerable.Range(0, 7).SelectMany(offset => _database.GetShifts(start.AddDays(offset))));
        var shownClasses = classes.Where(entry => WeekLayout.ShowsClass(filter, entry.Title) && MatchesSearch(search, entry));
        var shownShifts = shifts.Where(entry => (filter is null || filter.Source == FilterSource.Personal) && MatchesSearch(search, entry));

        // Calendar classes, shifts, appointments, events and exams come for the whole week, repeats and all, rather
        // than only the days To do lists them on. With a filter picked, they follow it: a calendar shows its own and its groups', a group its own.
        // One that stands in for a typed class also shows wherever that class does, so the class is under its own filter every day it meets.
        var standIns = WeekLayout.StandIns(_classes, start);
        WeekEntry? FromCalendar(StoredItem item) => WeekLayout.CalendarEntry(item, standIns.GetValueOrDefault(item.Id));
        static bool FromCalendarWeek(StoredItem item) => item.Source == ItemSource.Calendar && item.EventType is not (null or Waypoint.Core.Calendar.EventType.Deadline);
        // One that's checked off is drawn crossed out, as on the phones, but its time is free again.
        var calendarWeek = _database.GetCalendarWeek(start, last);
        var shownCalendar = calendarWeek.Where(item => WeekLayout.ShowsCalendar(filter, item, Shows, standIns) && MatchesSearch(search, item.Title, item.Course)).ToList();
        var weekItems = items.Where(item => InWeek(item) && !FromCalendarWeek(item)).ToList();
        var shown = weekItems.Select(Timed).OfType<WeekEntry>().Concat(shownCalendar.Select(FromCalendar).OfType<WeekEntry>()).Concat(shownClasses).Concat(shownShifts).ToList();
        var busy = everything.Where(item => InWeek(item) && !FromCalendarWeek(item)).Select(Timed).OfType<WeekEntry>()
            .Concat(calendarWeek.Where(item => !item.Done).Select(FromCalendar).OfType<WeekEntry>()).Concat(classes).Concat(shifts);
        var strip = weekItems.Where(WeekLayout.IsAllDay).Concat(shownCalendar.Where(item => item.DueAt is null)).ToList();
        var plan = WeekLayout.Build(start, shown, strip, busy, now, new WeekOptions(MinimumBlockLength: WeekView.ShortestBlock));

        var undated = items.Count(item => item.ParentRef is null && ItemGroups.IsToDo(item) && item.DueDate is null);
        var signature = string.Join('\n', shown.Select(entry => $"{entry.Kind}\t{entry.Date}\t{entry.Start}\t{entry.End}\t{entry.Title}\t{entry.Item?.Done}")
            .Concat(strip.Select(item => $"{ItemRef.Format(item)}\t{item.DueDate}\t{item.LastDay}\t{item.Title}\t{item.Done}"))
            .Prepend($"week\t{start}\t{now:yyyy-MM-dd HH}:{now.Minute / 15}\t{undated}\t{itemSignature}"));
        if (!_rowsGate.ShouldRebuild(signature, busy: false))
        {
            return;
        }

        WeekPage.Show(plan, now, undated);
    }

    /// <summary>A class or a shift matches when every word typed is in its name or room.</summary>
    private static bool MatchesSearch(string search, WeekEntry entry) => MatchesSearch(search, entry.Title, entry.Detail);

    private static bool MatchesSearch(string search, string title, string? detail)
    {
        var text = $"{title} {detail}";
        return search.Split(' ', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .All(word => text.Contains(word, StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>The "I can't start" path with no sorter: the most pressing item, its own steps or a fixed tiny action.</summary>
    private async void OnStartClicked(object sender, RoutedEventArgs e)
    {
        var started = await Work.Run(() => _database.StartActivation(null, StartMethod, DateTime.Now));
        if (started.Text == Activation.NothingToPick)
        {
            ReplyNothing();
            return;
        }

        Say(started.Text);
        Acted();
    }

    /// <summary>The same "nothing to pick" twice in a row says nothing new, so the second press stays quiet.</summary>
    private void ReplyNothing()
    {
        if (_lastSaid != NothingToPick)
        {
            Say(NothingToPick);
        }
    }

    private void Say(string text)
    {
        _lastSaid = text;
        _reply(text);
    }

    private void OnFifteenClicked(object sender, RoutedEventArgs e) => PickForEnergy(EnergyLevel.FifteenMinutes, EnergyPicks.Heading(EnergyLevel.FifteenMinutes));

    private void OnLowEnergyClicked(object sender, RoutedEventArgs e) => PickForEnergy(EnergyLevel.LowEnergy, EnergyPicks.Heading(EnergyLevel.LowEnergy));

    /// <summary>What was just turned down with Not now, which the suggestion and the energy buttons pass over for a while.</summary>
    private IReadOnlySet<string> Declined(DateTime now) => NotNowDeclines.Read(_database.GetPreference(NotNowDeclines.Preference), now);

    /// <summary>
    /// Picked locally from dates and sizes, then started like Start, so the session card in Ask opens on it with Did it,
    /// Make it smaller and Not now. The reply only says why this one, since the card already shows the first action.
    /// </summary>
    private async void PickForEnergy(EnergyLevel level, string heading)
    {
        // Picked from what's open now, read where the change is made, so it never starts on something already gone.
        var pick = await Work.Run(() =>
        {
            var now = DateTime.Now;
            if (EnergyPicks.Pick(_database.WithoutQuietWaiting(_database.GetOpenItems(), DateOnly.FromDateTime(now)), level, DateOnly.FromDateTime(now), Declined(now)) is not { } found)
            {
                return null;
            }

            _database.StartActivation(ItemRef.Format(found.Item), EnergyMethod, now);
            return found;
        });
        if (pick is null)
        {
            ReplyNothing();
            return;
        }

        Say($"{heading}: {pick.Item.Title}. {pick.Reason}");
        Acted();
    }

    /// <summary>For Ctrl+F.</summary>
    public void FocusSearch() => Column.FocusSearch();

    /// <summary>For Ctrl+N.</summary>
    public void OpenAdd() => Column.OpenAdd();

    /// <summary>Ctrl+N: a new task straight away, or a new wait while Waiting on is open. + still has every kind.</summary>
    public void AddByShortcut() => Column.AddByShortcut();

    private static string Time(DateTime time) => time.ToString("h:mm tt", CultureInfo.CurrentCulture);

    /// <summary>One line on the setup card. Key is what's remembered once it's been opened.</summary>
    private sealed record SetupStep(string Key, string Label)
    {
        /// <summary>What a screen reader says for it, rather than the record's fields.</summary>
        public override string ToString() => Label;
    }

    /// <summary>
    /// Rows are made for each rebuild, and a day that looks the same as before keeps the ones it has
    /// (<see cref="DrawThrough"/>), so the ones on screen are always the ones the selection marks.
    /// </summary>
    private sealed class GroupRow : INotifyPropertyChanged
    {
        private bool _putAway;

        public event PropertyChangedEventHandler? PropertyChanged;

        public GroupRow(ItemGroup group, Func<StoredItem, IReadOnlyList<StoredItem>> stepsOf, IReadOnlyDictionary<long, ItemPlacement> placements, Func<StoredItem, WaitingItem?>? waiting = null)
        {
            Label = group.Label;
            var rows = group.Items
                .Select(item => new ItemRow(item, stepsOf(item), item.Source == ItemSource.Capture ? placements.GetValueOrDefault(item.Id) : null, WaitingDetail(waiting?.Invoke(item))).Settled())
                .ToList();
            ScheduledRows = rows.Where(row => ItemGroups.IsScheduled(row.Item)).OrderBy(row => row.Item.Done).ThenBy(row => row.Item.DueAt ?? DateTimeOffset.MaxValue).ToList();
            ToDoRows = rows.Where(row => !ItemGroups.IsScheduled(row.Item)).ToList();
        }

        public string Label { get; }

        public IReadOnlyList<ItemRow> ScheduledRows { get; }

        public IReadOnlyList<ItemRow> ToDoRows { get; }

        /// <summary>The rows drawn so far, which the page shows: the scheduled ones first, then the rest, from the top.</summary>
        public ObservableCollection<ItemRow> ScheduledDrawn { get; } = [];

        public ObservableCollection<ItemRow> ToDoDrawn { get; } = [];

        public int RowCount => ScheduledRows.Count + ToDoRows.Count;

        public int Drawn => ScheduledDrawn.Count + ToDoDrawn.Count;

        /// <summary>
        /// Another filter or search has taken this day's place. It's hidden at once, and its rows are taken off the
        /// page a few at a time after, since hiding is quick and taking a row off isn't.
        /// </summary>
        public bool PutAway
        {
            get => _putAway;
            set
            {
                _putAway = value;
                PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Visibility)));
            }
        }

        public Visibility Visibility => _putAway ? Visibility.Collapsed : Visibility.Visible;

        /// <summary>Takes up to <paramref name="rows"/> of its drawn rows off the page, the last first. True once none are left.</summary>
        public bool TakeOff(int rows)
        {
            for (; rows > 0 && ToDoDrawn.Count > 0; rows--)
            {
                ToDoDrawn.RemoveAt(ToDoDrawn.Count - 1);
            }

            for (; rows > 0 && ScheduledDrawn.Count > 0; rows--)
            {
                ScheduledDrawn.RemoveAt(ScheduledDrawn.Count - 1);
            }

            return Drawn == 0;
        }

        /// <summary>Draws its first <paramref name="count"/> rows, or all of them when it has fewer.</summary>
        public void DrawThrough(int count)
        {
            while (ScheduledDrawn.Count < Math.Min(count, ScheduledRows.Count))
            {
                ScheduledDrawn.Add(ScheduledRows[ScheduledDrawn.Count]);
            }

            while (ToDoDrawn.Count < Math.Min(count - ScheduledRows.Count, ToDoRows.Count))
            {
                ToDoDrawn.Add(ToDoRows[ToDoDrawn.Count]);
            }
        }

        public Visibility ScheduledVisibility => ScheduledRows.Count > 0 ? Visibility.Visible : Visibility.Collapsed;

        /// <summary>The heading only earns its place when there's a schedule to tell it apart from.</summary>
        public Visibility ToDoHeadingVisibility => ScheduledRows.Count > 0 && ToDoRows.Count > 0 ? Visibility.Visible : Visibility.Collapsed;

        private IEnumerable<ItemRow> Rows => ScheduledRows.Concat(ToDoRows);

        /// <summary>True when drawing <paramref name="other"/> would show just what this one shows.</summary>
        public bool LooksLike(GroupRow other) =>
            Label == other.Label && ScheduledRows.Count == other.ScheduledRows.Count && ToDoRows.Count == other.ToDoRows.Count
            && Rows.Zip(other.Rows).All(pair => pair.First.LooksLike(pair.Second));

        /// <summary>Whether one of its rows, or a step shown under one, is among these.</summary>
        public bool Holds(IReadOnlySet<string> keys) => keys.Count > 0 && Rows.SelectMany(row => row.Steps.Prepend(row)).Any(row => keys.Contains(row.Key));

        /// <summary>What a screen reader says for the group, rather than the class name.</summary>
        public override string ToString() => Label;
    }

    private sealed class ItemRow(StoredItem item, IReadOnlyList<StoredItem>? steps = null, ItemPlacement? placement = null, string? waiting = null) : INotifyPropertyChanged
    {
        private IReadOnlyList<ItemRow>? _steps;
        private bool _selected;
        private bool _expanded;

        public event PropertyChangedEventHandler? PropertyChanged;

        private IEnumerable<StoredItem> OpenSteps => (steps ?? []).Where(step => !step.Done);

        public StoredItem Item => item;

        private IReadOnlyList<StoredItem> AllSteps => steps ?? [];

        /// <summary>What it's drawn with that isn't in the item, such as colors, which a new theme changes, and what the day makes of it.</summary>
        private (string Spoken, string? Tip, Brush Mark, Brush Title, Brush Detail, object Accent)? _look;

        /// <summary>Notes how it looks now, as it's about to be drawn, to compare with later.</summary>
        public ItemRow Settled()
        {
            _look = (SpokenName, MarkTip, Mark, TitleBrush, DetailBrush, Resource("Accent"));
            return this;
        }

        public bool LooksLike(ItemRow other) => item == other.Item && _look == other._look && AllSteps.SequenceEqual(other.AllSteps);

        public string Key { get; } = ItemRef.Format(item);

        /// <summary>Just added to the list it's in, so it fades in rather than popping into place.</summary>
        public bool Enters { get; set; }

        public bool IsSelected
        {
            get => _selected;
            set
            {
                if (_selected != value)
                {
                    _selected = value;
                    PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(IsSelected)));
                    PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(FullTextVisibility)));
                }
            }
        }

        /// <summary>Opened with Show full text from the row's menu.</summary>
        public bool IsExpanded
        {
            get => _expanded;
            set
            {
                if (_expanded != value)
                {
                    _expanded = value;
                    PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(FullTextVisibility)));
                }
            }
        }

        /// <summary>The whole text of a long capture, kept on the item when its title was shortened.</summary>
        public string FullText => item.Body?.Trim() ?? "";

        /// <summary>Shown under the title while the row is selected or opened, so the list stays short otherwise.</summary>
        public Visibility FullTextVisibility => (_selected || _expanded) && FullText.Length > 0 ? Visibility.Visible : Visibility.Collapsed;

        /// <summary>
        /// The selected row's tint: the accent, faint enough that the row's own colors still read on it, in either
        /// theme. It fades in under the row while it's selected (Motion.Lit).
        /// </summary>
        public Brush SelectionFill => Resource("Accent") is SolidColorBrush accent
            ? new SolidColorBrush(Color.FromArgb(0x38, accent.Color.R, accent.Color.G, accent.Color.B))
            : Brushes.Transparent;

        public bool Done => item.Done;

        public Brush TitleBrush => Resource(item.Done ? "FinishedText" : "PrimaryText");

        public Brush DetailBrush => Resource(item.Done ? "FinishedDetail" : "SecondaryText");

        public TextDecorationCollection? Strike => item.Done ? TextDecorations.Strikethrough : null;

        /// <summary>Only the next open step shows, so a big item stays one small thing. Finished ones stay to be unchecked.</summary>
        public IReadOnlyList<ItemRow> Steps => _steps ??= (steps ?? []).Where(step => step.Done).Concat(OpenSteps.Take(1)).Select(step => new ItemRow(step)).ToList();

        public string MoreSteps => $"{OpenSteps.Count() - 1} more after this";

        public Visibility MoreStepsVisibility => OpenSteps.Count() > 1 ? Visibility.Visible : Visibility.Collapsed;

        public string Title => item.Title;

        /// <summary>What a screen reader says for the row's "⋯" button.</summary>
        public string MoreName => $"More for {item.Title}";

        private ItemMark? Marked => !item.Done && ItemMarks.For(item, DateOnly.FromDateTime(DateTime.Now)) is var mark && ItemMarks.StandsOut(mark) ? mark : null;

        /// <summary>The 3 px bar: red for due today or late, white for an exam soon, and none on a plain or done row.</summary>
        public Brush Mark => Marked is { } mark ? ThemeBrushes.RowBar(mark) : Brushes.Transparent;

        /// <summary>A marked row's title is SemiBold, and every other row's Regular.</summary>
        public FontWeight TitleWeight => Marked is null ? FontWeights.Normal : FontWeights.SemiBold;

        /// <summary>What the bar means, shown on hover. Plain rows have no bar, and so no tip.</summary>
        public string? MarkTip => Marked is { } mark ? ItemMarks.Describe(mark) : null;

        public string Details
        {
            get
            {
                var parts = new[]
                {
                    item.Kind is ItemKind.Deadline or ItemKind.Task ? null : item.Kind.ToString(),
                    item.DueAt is { } dueAt ? Time(dueAt.LocalDateTime) + (placement?.EndTime is { } end ? $" to {Time(DateTime.Today.Add(end.ToTimeSpan()))}" : "") : null,
                    item.Recurs?.Label,
                    item.AmountCents is { } cents ? (cents / 100m).ToString("C", CultureInfo.CurrentCulture) : null,
                    ToDoFilters.CourseOf(item, placement),
                    waiting,
                };
                return string.Join("  ·  ", parts.Where(part => part is not null));
            }
        }

        public Visibility DetailsVisibility => Details.Length > 0 ? Visibility.Visible : Visibility.Collapsed;

        /// <summary>
        /// What a screen reader says for the row: the title, what's under it, such as the time, and Overdue for
        /// something open from before today, which the eye gets from the group heading. The box says if it's checked.
        /// </summary>
        public string SpokenName
        {
            get
            {
                var overdue = !item.Done && item.DueDate < DateOnly.FromDateTime(DateTime.Now) ? ItemGroups.DayLabel(item.DueDate, DateOnly.FromDateTime(DateTime.Now)) : null;
                return string.Join(", ", new[] { Title, Details.Replace("  ·  ", ", ", StringComparison.Ordinal), overdue }.Where(part => !string.IsNullOrEmpty(part)));
            }
        }

        public override string ToString() => SpokenName;

        private static Brush Resource(string key) => (Brush)Application.Current.Resources[key];
    }
}
