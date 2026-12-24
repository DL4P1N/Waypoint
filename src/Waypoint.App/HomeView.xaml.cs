using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using Waypoint.Core.Capture;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.App;

/// <summary>Where a Home panel's link goes.</summary>
public enum HomeLink
{
    ToDo,
    Waiting,
    Bedtime,
    Notes,
    Budget,
    Shopping,
}

/// <summary>
/// Home, the page that opens first: a greeting, the day in one line and in figures, and short panels on what's next,
/// money, tonight, shopping, who's being waited on and the latest note. Each panel's heading links to its own page.
/// To do keeps to tasks; the money line, the figures and tonight's card live here.
/// </summary>
public partial class HomeView : UserControl
{
    /// <summary>The widest the page's content gets, so a big window doesn't spread the panels thin.</summary>
    public const double MaxBodyWidth = 1100;

    /// <summary>Below this content width the panels sit in two columns, and below <see cref="OneColumn"/> in one.</summary>
    public const double ThreeColumns = 720;

    public const double OneColumn = 440;

    private const double ScrollBarWidth = 8;

    private IToDoData _toDo = null!;
    private IBudgetData? _budget;
    private IListsData? _lists;
    private INotesData? _notes;
    private BedtimeStatus? _tonight;
    private int _columns;
    private HashSet<string>? _shownKeys;
    private DateOnly? _shownDay;
    private long? _latestNote;

    /// <summary>Tonight's steps as last saved, so a box filled in from the list isn't saved again.</summary>
    private readonly Dictionary<string, bool> _marks = new(StringComparer.Ordinal);

    public HomeView()
    {
        InitializeComponent();
        Place(3);

        // A line is the same line while its words change, such as a wait's days or a total.
        Motion.SetRowKey(WaitingRows, row => ((HomeLine)row).Title);
        Motion.SetRowKey(MoneyRows, row => ((HomeLine)row).Title);
    }

    internal PageWork Work { get; set; } = PageWork.Local;

    /// <summary>The time Home reads the day by. The tests set it to step past midnight.</summary>
    internal Func<DateTime> Clock { get; set; } = () => DateTime.Now;

    /// <summary>Tonight's bedtime schedule, for the Tonight panel and the bedtime figure.</summary>
    public BedtimeSchedule? Bedtime { get; set; }

    /// <summary>Tonight's card, through the same calls as the assistant's ops.</summary>
    public ISessionData? Sessions { get; set; }

    /// <summary>A panel's link was clicked.</summary>
    public event Action<HomeLink>? Go;

    /// <summary>The latest note was clicked, with its id.</summary>
    public event Action<long>? NoteChosen;

    /// <summary>Save my spot on tonight's card, which opens To do's form.</summary>
    public event Action? SaveSpotRequested;

    /// <summary>Says a reply in Ask, such as what's left of tonight's routine.</summary>
    public Action<string> Reply { get; set; } = _ => { };

    /// <summary>Raised after Home changed something, so the window and the tray catch up.</summary>
    public event Action? Changed;

    public void Connect(IToDoData toDo, IBudgetData? budget, IListsData? lists, INotesData? notes)
    {
        _toDo = toDo;
        _budget = budget;
        _lists = lists;
        _notes = notes;
    }

    /// <summary>Reads everything again. Only called while Home is on screen.</summary>
    public void Refresh(BedtimeStatus? tonight) => Refresh(tonight, force: false);

    /// <summary>With <paramref name="force"/>, Up next's rows are made again even if nothing in them changed.</summary>
    private void Refresh(BedtimeStatus? tonight, bool force)
    {
        if (_toDo is null)
        {
            return;
        }

        var now = Clock();
        var today = DateOnly.FromDateTime(now);

        // A wait whose follow-up day hasn't come stays off To do, so it stays off Home's lines and figures too.
        var items = _toDo.WithoutQuietWaiting(_toDo.GetOpenItems().Where(ItemGroups.IsToDo), today);
        var money = _toDo.GetSpendSummary(today);
        Greeting.Text = HomeSummary.Greeting(now);
        DayLine.Text = HomeSummary.DayLine(items, now, money.SafeToSpend);

        var plan = Bedtime?.GetPlan(now);
        var figures = UpNextFigures.For(items, now, money.LeftThisWeek, plan?.Bedtime);
        if (FigureCells.ItemsSource is not IEnumerable<UpNextFigure> shownFigures || !shownFigures.SequenceEqual(figures))
        {
            FigureCells.ItemsSource = figures;
        }

        Figures.Visibility = figures.Count > 0 ? Visibility.Visible : Visibility.Collapsed;

        ShowUpNext(items, now, force);
        ShowWaiting(today);
        ShowTonight(tonight, plan);
        ShowMoney(money, today);
        ShowShopping();
        ShowNote(today);
    }

    private void ShowUpNext(IReadOnlyList<StoredItem> items, DateTime now, bool force)
    {
        var today = DateOnly.FromDateTime(now);
        var next = HomeSummary.UpNext(items, now);
        var keys = next.Select(ItemRef.Format).ToHashSet(StringComparer.Ordinal);
        var shown = UpNextRows.ItemsSource as IReadOnlyList<UpNextRow>;

        // The rows' words and marks depend on the day, so after midnight they're made again even if the items are
        // the same: Tomorrow becomes Today, and a day past due becomes overdue.
        if (!force && _shownDay == today && shown is not null
            && shown.Select(row => row.Key).SequenceEqual(next.Select(ItemRef.Format)) && shown.Select(row => row.Item).SequenceEqual(next))
        {
            return;
        }

        // Only a row that wasn't there a moment ago fades in, not every row on the first look.
        var before = _shownKeys;
        UpNextRows.ItemsSource = next.Select(item => new UpNextRow(item, today, before is not null && !before.Contains(ItemRef.Format(item)))).ToList();
        _shownKeys = keys;
        _shownDay = today;
        UpNextEmpty.Visibility = next.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void ShowWaiting(DateOnly today)
    {
        var waiting = _toDo.GetWaiting()
            .OrderByDescending(wait => wait.IsDue(today))
            .ThenBy(wait => wait.FollowUpOn)
            .Take(3)
            .Select(wait => HomeSummary.Waiting(wait, today))
            .ToList();
        if (WaitingRows.ItemsSource is not IReadOnlyList<HomeLine> shown || !shown.SequenceEqual(waiting))
        {
            // A wait that's over folds away, and a new one fades in.
            Motion.Show(WaitingRows, waiting);
        }

        WaitingPanel.Visibility = waiting.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    /// <summary>Tonight's bedtime, and during the wind-down, its steps to check off and the bedtime buttons.</summary>
    private void ShowTonight(BedtimeStatus? tonight, BedtimePlan? plan)
    {
        _tonight = tonight;
        var night = tonight?.Plan ?? plan;
        if (night is not null)
        {
            var windDown = Bedtime is { } schedule && night.IsSchoolNight && schedule.Stages(night) is { Count: > 0 } stages ? stages[0].At : (DateTime?)null;
            var line = HomeSummary.Tonight(night, windDown);
            if (!Equals(TonightLine.Content, line))
            {
                TonightLine.Content = line;
            }
        }

        TonightCard.Visibility = tonight is null ? Visibility.Collapsed : Visibility.Visible;
        if (tonight is not null)
        {
            TonightLabel.Text = tonight.Plan.Commitment is { } commitment ? $"Winding down, for {commitment} in the morning" : "Winding down";
            _marks.Clear();
            foreach (var step in tonight.Steps)
            {
                _marks[step.Label] = step.Done;
            }

            TonightSteps.ItemsSource = tonight.Steps;
        }

        TonightPanel.Visibility = night is null ? Visibility.Collapsed : Visibility.Visible;
    }

    private void ShowMoney(SpendSummary money, DateOnly today)
    {
        var categories = _budget?.GetThisMonth(today) ?? [];
        var toSortOut = (_budget?.GetPaymentsToSortOut() ?? []).Select(payment => (payment.Payer, payment.Cents)).ToList();
        var lines = HomeSummary.Money(money.SafeToSpend, money.SafeToSpendReason, categories, toSortOut);
        if (MoneyRows.ItemsSource is not IReadOnlyList<HomeLine> shown || !shown.SequenceEqual(lines))
        {
            Motion.Show(MoneyRows, lines);
        }

        MoneyPanel.Visibility = lines.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void ShowShopping()
    {
        var shopping = _lists?.GetListOverview().FirstOrDefault(list => list.Name == Waypoint.Core.Data.WaypointDatabase.ShoppingList);
        var line = HomeSummary.Shopping((shopping?.Entries ?? []).Where(entry => !entry.Done).Select(entry => entry.Text));
        if (!Equals(ShoppingLine.Content, line))
        {
            ShoppingLine.Content = line;
        }

        ShoppingLine.Visibility = line is null ? Visibility.Collapsed : Visibility.Visible;
        ShoppingEmpty.Visibility = line is null ? Visibility.Visible : Visibility.Collapsed;
        ShoppingPanel.Visibility = _lists is null ? Visibility.Collapsed : Visibility.Visible;
    }

    private void ShowNote(DateOnly today)
    {
        var latest = _notes?.GetNoteList().OrderByDescending(note => note.At).FirstOrDefault() is { } newest ? _notes.GetNote(newest.Id) : null;
        _latestNote = latest?.Id;
        NotePanel.Visibility = latest is null ? Visibility.Collapsed : Visibility.Visible;
        if (latest is not null)
        {
            var line = HomeSummary.Note(latest.Title, latest.Body, latest.At, today);
            if (!Equals(NoteLine.Content, line))
            {
                NoteLine.Content = line;
            }

            AutomationProperties.SetName(NoteRow, $"Open {line.Title}");
        }
    }

    private void OnResized(object sender, SizeChangedEventArgs e)
    {
        // Less the scroll bar, which sits over the page when it shows.
        var width = Math.Min(MaxBodyWidth, Math.Max(0, e.NewSize.Width - Body.Margin.Left - Body.Margin.Right - ScrollBarWidth));
        Body.Width = width;
        Place(width >= ThreeColumns ? 3 : width >= OneColumn ? 2 : 1);
    }

    /// <summary>
    /// Puts the panels into three columns (Up next and Waiting on; Tonight and the latest note; Money and Shopping),
    /// or two or one in a narrow window, keeping the same reading order.
    /// </summary>
    private void Place(int columns)
    {
        if (columns == _columns)
        {
            return;
        }

        _columns = columns;
        var panels = new FrameworkElement[] { UpNextPanel, WaitingPanel, TonightPanel, NotePanel, MoneyPanel, ShoppingPanel };
        foreach (var panel in panels)
        {
            ((Panel)panel.Parent).Children.Remove(panel);
        }

        StackPanel[][] layout = columns switch
        {
            3 => [[UpNextPanel, WaitingPanel], [TonightPanel, NotePanel], [MoneyPanel, ShoppingPanel]],
            2 => [[UpNextPanel, WaitingPanel, NotePanel], [MoneyPanel, TonightPanel, ShoppingPanel]],
            _ => [[UpNextPanel, MoneyPanel, TonightPanel, ShoppingPanel, WaitingPanel, NotePanel]],
        };
        var targets = new[] { Column1, Column2, Column3 };
        for (var index = 0; index < layout.Length; index++)
        {
            foreach (var panel in layout[index])
            {
                targets[index].Children.Add(panel);
            }
        }

        var star = new GridLength(1, GridUnitType.Star);
        var none = new GridLength(0);
        Gap1.Width = columns > 1 ? new GridLength(24) : none;
        Third2.Width = columns > 1 ? star : none;
        Gap2.Width = columns > 2 ? new GridLength(24) : none;
        Third3.Width = columns > 2 ? star : none;
    }

    /// <summary>
    /// Done from Home: the row folds away, and the bar offers Undo, as on To do. A dose is marked taken instead, once
    /// for its day and with no Undo, the same as its Took it on To do.
    /// </summary>
    /// <remarks>
    /// The box isn't bound to anything, so however it ends, the rows are made again afterwards: a check that changed
    /// nothing, such as a dose already taken, never leaves a box checked or a row folded away. The window only hears
    /// of the change once the fold is done, as its refresh would otherwise replace the row before it could fold.
    /// </remarks>
    private async void OnUpNextChecked(object sender, RoutedEventArgs e)
    {
        if (sender is not FrameworkElement { DataContext: UpNextRow row } box)
        {
            return;
        }

        var item = row.Item;
        var shown = FindRow(box);
        var gone = true;
        try
        {
            if (item.Dose)
            {
                var reply = await Work.Run(() => _toDo.TakeDose(item, Clock()));
                gone = reply.Recorded;
                Reply(reply.Text);
            }
            else
            {
                await Work.Run(() => _toDo.SetDone(item, true));
                Bar.Show($"Done: {item.Title}", async () =>
                {
                    await Work.Run(() => _toDo.SetDone(item with { Done = true }, false));
                    Settle();
                }, about: item);
            }
        }
        catch
        {
            // Nothing was saved, so the box goes back to how it was.
            Refresh(_tonight, force: true);
            throw;
        }

        if (!gone || shown is not { IsVisible: true })
        {
            Settle();
            return;
        }

        Motion.Fold(shown, Settle);
    }

    /// <summary>After a check or its Undo: Up next is made again from what's saved, then the window catches up.</summary>
    private void Settle()
    {
        Refresh(_tonight, force: true);
        Changed?.Invoke();
    }

    private static FrameworkElement? FindRow(DependencyObject from)
    {
        for (var at = VisualTreeHelper.GetParent(from); at is not null; at = VisualTreeHelper.GetParent(at))
        {
            if (at is ContentPresenter { Parent: null } presenter && VisualTreeHelper.GetParent(presenter) is Panel)
            {
                return presenter;
            }
        }

        return null;
    }

    private async void OnRoutineStepClicked(object sender, RoutedEventArgs e)
    {
        var box = (CheckBox)sender;
        var label = ((RoutineStep)box.DataContext).Label;
        var done = box.IsChecked == true;
        if (_tonight is not null && Sessions is { } sessions && _marks.GetValueOrDefault(label) != done)
        {
            // The same as typing "done" and the step's name. Marked as asked straight away, so a second click before
            // it's saved is told apart from the first.
            var before = _marks.GetValueOrDefault(label);
            _marks[label] = done;
            OpReply reply;
            try
            {
                reply = await Work.Run(() => sessions.MarkRoutineStep(label, done, DateTime.Now));
            }
            catch
            {
                if (_marks.GetValueOrDefault(label) == done)
                {
                    _marks[label] = before;
                }

                throw;
            }

            Reply(reply.Text);
        }
    }

    /// <summary>Not now on tonight's card, the same as typing snooze during the wind-down.</summary>
    private void OnBedtimeSnoozeClicked(object sender, RoutedEventArgs e) => Tonight(sessions => sessions.SnoozeBedtime(DateTime.Now));

    private void OnBedtimeSkipClicked(object sender, RoutedEventArgs e) => Tonight(sessions => sessions.SkipBedtime(DateTime.Now));

    private async void Tonight(Func<ISessionData, OpReply> change)
    {
        if (Sessions is { } sessions)
        {
            Reply((await Work.Run(() => change(sessions))).Text);
            Changed?.Invoke();
        }
    }

    private void OnSaveSpotClicked(object sender, RoutedEventArgs e) => SaveSpotRequested?.Invoke();

    private void OnToDoClicked(object sender, RoutedEventArgs e) => Go?.Invoke(HomeLink.ToDo);

    private void OnWaitingClicked(object sender, RoutedEventArgs e) => Go?.Invoke(HomeLink.Waiting);

    private void OnBedtimeClicked(object sender, RoutedEventArgs e) => Go?.Invoke(HomeLink.Bedtime);

    private void OnNotesClicked(object sender, RoutedEventArgs e) => Go?.Invoke(HomeLink.Notes);

    private void OnBudgetClicked(object sender, RoutedEventArgs e) => Go?.Invoke(HomeLink.Budget);

    private void OnShoppingClicked(object sender, RoutedEventArgs e) => Go?.Invoke(HomeLink.Shopping);

    private void OnNoteClicked(object sender, RoutedEventArgs e)
    {
        if (_latestNote is { } id)
        {
            NoteChosen?.Invoke(id);
        }
    }

    /// <summary>One row in Up next, marked the way To do marks it (docs/design/look.md).</summary>
    private sealed class UpNextRow(StoredItem item, DateOnly today, bool enters)
    {
        public StoredItem Item => item;

        public string Key { get; } = ItemRef.Format(item);

        public string Title => item.Title;

        public string? Detail => HomeSummary.Detail(item);

        public Visibility DetailVisibility => Detail is null ? Visibility.Collapsed : Visibility.Visible;

        public string When => HomeSummary.When(item, today);

        /// <summary>Just added since Home last looked, so it fades in.</summary>
        public bool Enters => enters;

        private ItemMark? Marked => ItemMarks.For(item, today) is var mark && ItemMarks.StandsOut(mark) ? mark : null;

        public Brush Mark => Marked is { } mark ? ThemeBrushes.RowBar(mark) : Brushes.Transparent;

        public FontWeight TitleWeight => Marked is null ? FontWeights.Normal : FontWeights.SemiBold;

        public string? MarkTip => Marked is { } mark ? ItemMarks.Describe(mark) : null;

        public string SpokenName => string.Join(", ", new[] { Title, Detail, When }.Where(part => !string.IsNullOrEmpty(part)));

        public override string ToString() => SpokenName;
    }
}
