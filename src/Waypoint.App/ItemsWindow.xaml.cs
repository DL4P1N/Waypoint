using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Automation;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Shell;
using Waypoint.Core.Background;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.App;

public partial class ItemsWindow : Window
{
    private const string PlaceKey = "items_window_place";
    private const string PageKey = "last_page";

    private readonly WaypointDatabase _database;
    private readonly bool _localSessions;
    private ISessionData _sessions;
    private readonly Action<string> _submitted;
    private readonly Action<string[]> _filesDropped;
    private readonly ObservableCollection<ChatRow> _chat = [];
    private ActivationSession? _session;
    private readonly IToDoData _toDo;
    private readonly IFeedbackData _feedback;
    private StoredItem? _afterThis;
    private string? _didItOn;
    private BedtimeStatus? _tonight;
    private Page _page;
    private bool _choosingPage;
    private bool _draftsDiscarded;
    private string? _noticeKey;
    private string? _choice;
    private string? _dismissedNotice;

    /// <summary>Below this window width Ask gets narrower, so the page beside it keeps room for its content.</summary>
    public const double NarrowWindow = 1200;

    /// <summary>
    /// Ask's width: its usual 320, or 260 in a narrow window, so the page beside it keeps room, and while To do shows
    /// the week, so the seven days have room to read.
    /// </summary>
    public static double AskWidthFor(double windowWidth, bool weekShown = false) => windowWidth < NarrowWindow || weekShown ? 260 : 320;

    /// <summary>Below this window height the top bar gets slimmer, so the page under it keeps a few more rows.</summary>
    public const double ShortWindow = 600;

    /// <summary>The top bar's height: its usual 64, or 48 in a short window.</summary>
    public static double TopBarHeightFor(double windowHeight) => windowHeight < ShortWindow ? 48 : 64;

    private void OnSizeChanged(object sender, SizeChangedEventArgs e)
    {
        FitAsk();
        FitTopBar();
    }

    /// <summary>The top bar's height, and the strip the window is dragged by, which is as tall as the bar is on screen.</summary>
    private void FitTopBar()
    {
        TopBar.Height = TopBarHeightFor(ActualHeight / TextScaling.Scale);
        var caption = TopBar.Height * TextScaling.Scale;
        if (WindowChrome.GetWindowChrome(this) is { } chrome && chrome.CaptionHeight != caption)
        {
            var resized = (WindowChrome)chrome.Clone();
            resized.CaptionHeight = caption;
            WindowChrome.SetWindowChrome(this, resized);
        }
    }

    /// <summary>
    /// Follows a text size picked while the window is open. Its smallest size goes up and down with the text, so a
    /// window too small for bigger text grows, and stays on its screen.
    /// </summary>
    internal void FitTextSize()
    {
        var before = Width;
        FitMinimum();
        KeepOnScreen();
        if (IsLoaded && WindowState == WindowState.Normal)
        {
            KeepWidthFrom(before);
        }
        else if (IsLoaded)
        {
            _widthBeforeFit ??= RestoreBounds.Width;
        }

        if (IsLoaded)
        {
            FitAsk();
            FitTopBar();
        }
    }

    /// <summary>
    /// A text size picked while the window was maximized or minimized changed its smallest size only. Back at its own
    /// size, the window is widened to that and kept on its screen, as it would have been at the time.
    /// </summary>
    protected override void OnStateChanged(EventArgs e)
    {
        base.OnStateChanged(e);
        if (IsLoaded && WindowState == WindowState.Normal)
        {
            var before = _widthBeforeFit ?? Width;
            _widthBeforeFit = null;
            KeepOnScreen();
            KeepWidthFrom(before);
        }
    }

    /// <summary>The window's own width when a text size was picked while it wasn't at its own size.</summary>
    private double? _widthBeforeFit;

    /// <summary>The width the window had before bigger text widened it, and the one that gave it.</summary>
    private (double Before, double Grown)? _widened;

    /// <summary>
    /// Trying a bigger text size can widen the window to fit it. Going back to a smaller one gives the width from before,
    /// unless the window has been resized since.
    /// </summary>
    private void KeepWidthFrom(double before)
    {
        var usual = _widened is { } widened && Math.Abs(widened.Grown - before) < 1 ? widened.Before : before;
        var wanted = Math.Max(usual, MinWidth);
        if (Math.Abs(wanted - Width) >= 1)
        {
            Width = wanted;
            MoveOntoScreen();
        }

        _widened = wanted > usual + 1 ? (usual, wanted) : null;
    }

    /// <summary>
    /// Each page's data is this PC's database unless given. To do and Ask use <paramref name="toDo"/>, Budget and the
    /// cards above Ask use <paramref name="budget"/> and <paramref name="sessions"/>, and History uses
    /// <paramref name="history"/>. <paramref name="notes"/> and <paramref name="lists"/> are the Notes page's data,
    /// since the lists sit in its column.
    /// </summary>
    public ItemsWindow(WaypointDatabase database, Action<string> submitted, Action importCsv, Action<string[]> filesDropped, IToDoData? toDo = null, IBudgetData? budget = null, ISessionData? sessions = null, IListsData? lists = null, IHistoryData? history = null, INotesData? notes = null, IFeedbackData? feedback = null)
    {
        _localSessions = sessions is null;
        _sessions = sessions ?? new LocalSessionData(database);
        _filesDropped = filesDropped;
        _database = database;
        _submitted = submitted;
        InitializeComponent();

        // Every part of every page that starts out hidden fades and lifts in when it's shown (docs/design/look.md, Motion).
        Motion.FadeCollapsedParts(this);
        WindowStyling.Apply(this);

        // A small screen, or a big display scale, has no room for the usual size, and centering it would push the title
        // bar off the top.
        var screen = ScreenSizeOf(this);
        // Bigger text starts with a bigger window where there's room, so as much fits in it.
        var roomier = Math.Max(1, TextScaling.Scale);
        Width = Math.Min(Width * roomier, screen.Width);
        Height = Math.Min(Height * roomier, screen.Height);

        // Before the place, so a window left narrow with Ask to the side opens that narrow again. It also starts to the
        // side on a screen with no room for both, until it's opened there.
        FitMinimum();
        if (_database.GetPreference(AskHiddenKey) is { } hidden ? hidden == "1" : screen.Width < AskOpenMinWidth * TextScaling.Scale)
        {
            ShowAsk(false, remember: false);
        }

        RestorePlace();
        SourceInitialized += (_, _) => FitScreen();
        DpiChanged += (_, _) => FitMinimum();
        IsVisibleChanged += (_, _) => FitMinimum();
        TodayPage.Work = PageWork.Local;
        NotesPage.Work = PageWork.Local;
        SettingsPage.Work = PageWork.Local;
        _askWork = PageWork.Local;
        Chat.ItemsSource = _chat;
        Examples.ItemsSource = AskExamples;
        toDo ??= new LocalToDoData(database);
        _toDo = toDo;
        _feedback = feedback ?? new LocalFeedbackData(database);
        TodayPage.FeedbackData = _feedback;
        SettingsPage.FeedbackData = _feedback;
        // What the card was about is taken as it's pressed, so it's kept after the card may have moved on.
        SessionFeedback.Keeping = () =>
        {
            var (feedback, reference, at) = (_feedback, _session?.TaskRef, DateTime.Now);
            return () => feedback.AddFeedback(Feedback.Session, reference, at);
        };
        SessionFeedback.Noted = (id, note) => _feedback.NoteFeedback(id, note);
        AfterThisFeedback.Keeping = () =>
        {
            var (feedback, reference, at) = (_feedback, _afterThis is { } held ? ItemRef.Format(held) : null, DateTime.Now);
            return () => feedback.AddFeedback(Feedback.AfterThisCard, reference, at);
        };
        AfterThisFeedback.Noted = (id, note) => _feedback.NoteFeedback(id, note);
        SessionFeedback.Work = _askWork;
        AfterThisFeedback.Work = _askWork;

        // Shown once means once: closing the window puts it away for good, even if it wasn't answered.
        IsVisibleChanged += (_, _) =>
        {
            if (!IsVisible)
            {
                PutAwayHeld();
            }
            else if (_refreshWhenShown is { } every)
            {
                // Refreshes skipped while the window was hidden are made up for in one as it's shown again.
                _refreshWhenShown = null;
                RefreshPage(every);
            }
        };
        lists ??= new LocalListsData(database);
        notes ??= new LocalNotesData(database);
        budget ??= new LocalBudgetData(database);
        history ??= new LocalHistoryData(database);
        TodayPage.Connect(toDo, () => ShowPage(Page.Budget), item => BreakDown?.Invoke(item), ShowReply, OnDataChanged);
        TodayPage.Sessions = _sessions;
        TodayPage.WeekShownChanged += FitAsk;
        TodayPage.SettingsRequested += section =>
        {
            ShowPage(Page.Settings);
            SettingsPage.ShowSection(section);
        };
        TodayPage.PayScheduleRequested += () =>
        {
            ShowPage(Page.Budget);
            MoneyPage.OpenPaySchedule();
        };
        NotesPage.Connect(notes, lists);

        // Study from notes: an exam on To do opens Notes and makes practice questions there.
        TodayPage.StudyRequested += exam =>
        {
            ShowPage(Page.Notes);
            NotesPage.StudyForExam(exam);
        };
        NotesPage.Replied += text =>
        {
            ShowReply(text);
            OnDataChanged();
        };
        MoneyPage.Work = PageWork.Local;
        MoneyPage.Connect(budget, importCsv);
        HomePage.Work = PageWork.Local;
        HomePage.Connect(toDo, budget, lists, notes);
        HomePage.Sessions = _sessions;
        HomePage.Reply = ShowReply;
        HomePage.Changed += OnDataChanged;
        HomePage.Go += OnHomeLink;
        HomePage.NoteChosen += id =>
        {
            ShowPage(Page.Notes);
            NotesPage.ShowNote(id);
            _database.SetPreference(PageKey, _page.ToString());
        };
        HomePage.SaveSpotRequested += () => TodayPage.OpenSaveSpot();
        _budget = budget;
        HistoryPage.Work = PageWork.Local;
        HistoryPage.Connect(history, () => TodayPage.Work.Show(() => TodayPage.Refresh(_tonight)));
        FindPage.Connect(new FindSources(toDo, lists, notes, history, budget) { Week = toDo });
        FindPage.Chosen += ShowFound;
        FindPage.Closed += CloseFind;
        ShowPage(LastPage());

        // The Lists page is gone, and its lists are in Notes. One left open there opens on its list instead.
        if (_database.GetPreference(PageKey) == OldListsPage)
        {
            NotesPage.OpenList(OldOpenList(lists));
            _database.SetPreference(PageKey, nameof(Page.Notes));
        }
    }

    private const string OldListsPage = "Lists";

    /// <summary>The list the old Lists page had open, or Shopping when it can't be told.</summary>
    private static string OldOpenList(IListsData lists) =>
        lists.GetPreference("lists_open") is { Length: > 0 } open ? open : WaypointDatabase.ShoppingList;

    private enum Page
    {
        Home,
        ToDo,
        Notes,
        Budget,
        History,
        Settings,
    }

    /// <summary>Raised after a page changes something by hand, so the tray, theme, and tonight's card catch up.</summary>
    public event Action? DataChanged;

    /// <summary>
    /// The Settings page needs what only the app has: where its settings live, the running bedtime schedule, and
    /// what's connected.
    /// </summary>
    public void ConnectSettings(ISettingsData settings, BedtimeSchedule? bedtime, BedtimeSettings fileBedtime, Func<IReadOnlyList<ConnectionStatus>> connections)
    {
        TodayPage.Bedtime = bedtime;
        HomePage.Bedtime = bedtime;
        TodayPage.Corrections = settings;
        if (_localSessions)
        {
            // Tonight's card checks steps against the running schedule.
            _sessions = new LocalSessionData(_database, bedtime);
            TodayPage.Sessions = _sessions;
            HomePage.Sessions = _sessions;
        }

        SettingsPage.Connect(settings, _database, bedtime, fileBedtime, connections, () => DataChanged?.Invoke());
    }

    public void ConnectNotesFolder(Func<string> current, Action<string> move) => SettingsPage.ConnectNotesFolder(current, move);

    /// <summary>Bank sync for Settings, Budget.</summary>
    public void ConnectBankSync(Waypoint.Core.Budget.Teller.TellerSync? sync) => SettingsPage.ConnectBankSync(sync);

    /// <summary>Settings, Sync: this PC's sync with a phone.</summary>
    internal void ConnectSync(PcSync sync)
    {
        SettingsPage.ConnectSync(sync);
        TodayPage.PhonePaired = () => sync.HasPhone;
        sync.Paired += _ => TodayPage.ShowSetupAgain();
        TodayPage.ShowSetupAgain();
    }

    /// <summary>Settings, AI: this PC's setup, which also says whether Break down and Make it smaller use it.</summary>
    public void ConnectAi(Waypoint.Core.Ai.AiSetup setup)
    {
        SettingsPage.ConnectAi(setup);
        TodayPage.BreaksDownWithAi = () => setup.Load().Allows(Waypoint.Core.Ai.AiFeature.Sessions);
    }

    /// <summary>
    /// "break down Paper #2" typed while AI is off for it: opens To do with the Add steps box for that item. False when
    /// the text isn't that, or names nothing that can be broken down, so it's read like anything else.
    /// </summary>
    public bool AddStepsFor(string text)
    {
        if (Activation.WorkingLine(text, sessionGoing: false) != Activation.BreakDownWorking
            || LocalCaptureExtras.BreaksDown(text, _toDo.GetOpenItems().Where(item => item.ParentRef is null)) is not { } item)
        {
            return false;
        }

        ShowPrompt(text);
        ShowReply($"Type the steps for {item.Title} in the box.");
        Open(Page.ToDo);
        ShowPage(Page.ToDo);
        TodayPage.AddSteps(item);
        return true;
    }

    /// <summary>What Make it smaller's tip says while AI writes the step, and while it's one of the ready ones.</summary>
    private const string SmallerWithAi = "Asks Claude for a smaller step. If that takes too long, a ready one is used.";
    private const string SmallerWithoutAi = "Gives a smaller step.";

    /// <summary>For the cards above Ask, which read the session after a page changed something.</summary>
    private readonly PageWork _askWork;

    private void OnDataChanged()
    {
        _askWork.Show(ShowSession);
        DataChanged?.Invoke();
    }

    /// <summary>Opens on To do. If the window is already up, it stays on whatever page is in use.</summary>
    public void ShowList() => Open(Page.ToDo);

    /// <summary>Opens on Home, as the tray does. If the window is already up, it stays on whatever page is in use.</summary>
    public void ShowHome() => Open(Page.Home);

    /// <summary>Opens on Notes, for a recording dropped on Ask.</summary>
    public void ShowNotes()
    {
        if (_page != Page.Notes)
        {
            ShowPage(Page.Notes);
        }

        Open(Page.Notes);
    }

    /// <summary>After a card or bank import adds purchases, Budget opens on Purchases, so they're seen where they went.</summary>
    public void ShowPurchases()
    {
        if (_page != Page.Budget)
        {
            ShowPage(Page.Budget);
        }

        MoneyPage.ShowPurchases();
        Open(Page.Budget);
    }

    /// <summary>For starting Waypoint again from the Start menu, which picks up where things were left.</summary>
    public void ShowLastPage() => Open(LastPage());

    /// <summary>The running class schedule, for the week view on To do and for Settings, which can change it.</summary>
    public ClassSchedule? Classes
    {
        get => TodayPage.Classes;
        init
        {
            TodayPage.Classes = value;
            SettingsPage.Classes = value;
        }
    }

    /// <summary>Shows the running class schedule again after it changed in place.</summary>
    public void ClassesChanged() => TodayPage.Classes = TodayPage.Classes;


    /// <summary>Saves anything half typed, for when the window closes or the app exits.</summary>
    public void SaveDrafts()
    {
        if (_draftsDiscarded)
        {
            return;
        }

        NotesPage.Leave();
    }

    /// <summary>
    /// After a restore, anything still held in a page was typed before it, so it must never be written into the
    /// restored database. Drafts stay unsaved until Waypoint starts again, which the restore asks for.
    /// </summary>
    public void DiscardDrafts() => _draftsDiscarded = true;

    private void Open(Page page)
    {
        if (!IsVisible)
        {
            ShowPage(page);

            // Opening the window opens Ask, which is a natural point to bring back something put off earlier.
            BringBackHeld();
        }

        Show();
        Activate();

        // A reply can open the window while a list, note, or search is being typed in, so focus stays put then.
        if (!NotesPage.IsKeyboardFocusWithin && !TodayPage.IsKeyboardFocusWithin)
        {
            Input.Focus();
        }
    }

    // Pages saved before the renames still open where they were. Lists is in Notes now.
    private Page LastPage() => _database.GetPreference(PageKey) switch
    {
        "Today" => Page.ToDo,
        "Money" => Page.Budget,
        OldListsPage => Page.Notes,
        null => Page.Home,
        var saved => Enum.TryParse<Page>(saved, out var page) ? page : Page.Home,
    };

    private void ShowPage(Page page)
    {
        SaveDrafts();
        var moved = page != _page || FindPage.IsVisible || !CurrentPage.IsVisible;
        _page = page;
        HomePage.Visibility = PageVisibility(Page.Home);
        TodayPage.Visibility = PageVisibility(Page.ToDo);
        NotesPage.Visibility = PageVisibility(Page.Notes);
        MoneyPage.Visibility = PageVisibility(Page.Budget);
        HistoryPage.Visibility = PageVisibility(Page.History);
        SettingsPage.Visibility = PageVisibility(Page.Settings);
        FindPage.Visibility = Visibility.Collapsed;

        _choosingPage = true;
        Menu.SelectedIndex = (int)page;
        _choosingPage = false;
        RefreshPage();
        if (page == Page.Settings)
        {
            SettingsPage.LoadSoon();
        }

        Visibility PageVisibility(Page shown) => shown == page ? Visibility.Visible : Visibility.Collapsed;
        FitAsk();
        FollowMenu();
        if (moved && IsVisible)
        {
            Motion.PageIn(CurrentPage);
        }
    }

    /// <summary>The picked page's bar slides to its row once the rows are laid out.</summary>
    private void FollowMenu() => Dispatcher.BeginInvoke(() =>
        SideMark.Follow(MenuMark, MenuMarkShift, Menu.SelectedIndex < 0 ? null : Menu.ItemContainerGenerator.ContainerFromIndex(Menu.SelectedIndex) as FrameworkElement, Menu),
        System.Windows.Threading.DispatcherPriority.Loaded);

    private void OnMenuResized(object sender, SizeChangedEventArgs e) => FollowMenu();

    private readonly IBudgetData _budget;

    /// <summary>Budget's dot in the side list: a payment waiting for an answer. Read with each refresh, whatever the page.</summary>
    private void ShowBudgetAlert()
    {
        var waiting = _askWork.Peek(() => _budget.GetPaymentsToSortOut().Count);
        SideEntry.SetAlert(BudgetEntry, waiting > 0);
        AutomationProperties.SetName(BudgetEntry, waiting > 0 ? $"Budget, {(waiting == 1 ? "a payment" : $"{waiting} payments")} to sort out" : "Budget");
    }

    /// <summary>Where a Home panel's link goes.</summary>
    private void OnHomeLink(HomeLink link)
    {
        switch (link)
        {
            case HomeLink.ToDo:
                ShowPage(Page.ToDo);
                break;
            case HomeLink.Waiting:
                ShowPage(Page.ToDo);
                TodayPage.ShowWaiting();
                break;
            case HomeLink.Bedtime:
                ShowPage(Page.Settings);
                SettingsPage.ShowSection("bedtime");
                break;
            case HomeLink.Notes:
                ShowPage(Page.Notes);
                break;
            case HomeLink.Budget:
                ShowPage(Page.Budget);
                break;
            case HomeLink.Shopping:
                ShowPage(Page.Notes);
                NotesPage.OpenList(WaypointDatabase.ShoppingList);
                break;
        }

        _database.SetPreference(PageKey, _page.ToString());
    }

    /// <summary>The one rule for Ask's width, kept up as the window resizes, the page changes, or To do switches view.</summary>
    private void FitAsk() =>
        AskWidth.Width = new GridLength(AskShown
            ? AskWidthFor((ActualWidth > 0 ? ActualWidth : Width) / TextScaling.Scale, _page == Page.ToDo && TodayPage.WeekShown)
            : HiddenAskWidth);

    private const string AskHiddenKey = "ask_hidden";

    /// <summary>The strip Ask leaves when it's put to the side.</summary>
    public const double HiddenAskWidth = 44;

    /// <summary>The window's narrowest with Ask open, at the normal text size.</summary>
    public const double AskOpenMinWidth = 1040;

    /// <summary>The window's narrowest with Ask put to the side, at the normal text size.</summary>
    public const double AskHiddenMinWidth = 780;

    private const double PageMinWidth = 560;
    private const double MenuWidth = 128;

    /// <summary>The room on the window's screen, or on the main one before it has been shown. Tests give their own.</summary>
    internal static Func<Window, Size> ScreenSizeOf { get; set; } = window =>
    {
        var handle = new System.Windows.Interop.WindowInteropHelper(window).Handle;
        if (handle == IntPtr.Zero)
        {
            return SystemParameters.WorkArea.Size;
        }

        var area = System.Windows.Forms.Screen.FromHandle(handle).WorkingArea;
        var scale = VisualTreeHelper.GetDpi(window);
        return new Size(area.Width / scale.DpiScaleX, area.Height / scale.DpiScaleY);
    };

    private const double UsualMinHeight = 480;

    /// <summary>The smallest the window goes for how Ask is, but never bigger than the screen, where an edge would be cut off.</summary>
    private void FitMinimum()
    {
        var narrowest = AskShown ? AskOpenMinWidth : AskHiddenMinWidth;
        var screen = ScreenSizeOf(this);
        // The window is measured on screen, and what's in it before the text size makes it bigger or smaller.
        var scale = TextScaling.Scale;
        MinWidth = Math.Min(narrowest * scale, screen.Width);
        MinHeight = Math.Min(UsualMinHeight * scale, screen.Height);
        // With Ask open there, the page gives up the room rather than Ask's edge going past the window's.
        PageWidth.MinWidth = Math.Max(0, Math.Min(PageMinWidth, (MinWidth / scale) - MenuWidth - (AskShown ? AskWidthFor(MinWidth / scale) : HiddenAskWidth) - 2));
    }

    /// <summary>Whether Ask is open, rather than put to the side.</summary>
    public bool AskShown => AskColumn.Visibility == Visibility.Visible;

    private void OnAskHideClicked(object sender, RoutedEventArgs e) => ShowAsk(false, moveFocus: true);

    private void OnAskShowClicked(object sender, RoutedEventArgs e) => ShowAsk(true, moveFocus: true);

    /// <summary>
    /// Opens Ask or puts it to the side, and remembers which for next time. The window can be narrower while it's to
    /// the side, and grows back to fit when it opens again.
    /// </summary>
    public void ShowAsk(bool shown, bool moveFocus = false, bool remember = true)
    {
        var focusWasInAsk = AskColumn.IsKeyboardFocusWithin;
        var opening = shown && AskColumn.Visibility != Visibility.Visible;
        var closing = !shown && AskColumn.Visibility == Visibility.Visible;
        AskColumn.Visibility = shown ? Visibility.Visible : Visibility.Collapsed;
        AskStrip.Visibility = shown ? Visibility.Collapsed : Visibility.Visible;
        FitMinimum();
        if (shown)
        {
            AskNews.Visibility = Visibility.Collapsed;
            AutomationProperties.SetName(AskShow, "Show Ask");
        }

        FitAsk();

        // Ask comes in like a page, from the side it sits on; put away, its strip fades in.
        if (opening && IsVisible)
        {
            Motion.PageIn(AskColumn);
        }
        else if (closing && IsVisible)
        {
            Motion.FadeIn(AskStrip, rise: 0);
        }

        if (shown)
        {
            KeepOnScreen();
            ChatScroll.UpdateLayout();
            ChatScroll.ScrollToEnd();
        }

        if (remember)
        {
            _database.SetPreference(AskHiddenKey, shown ? "0" : "1");
        }

        if (shown && moveFocus)
        {
            Dispatcher.BeginInvoke(() => Input.Focus(), System.Windows.Threading.DispatcherPriority.Input);
        }
        else if (!shown && (moveFocus || focusWasInAsk))
        {
            Dispatcher.BeginInvoke(() => AskShow.Focus(), System.Windows.Threading.DispatcherPriority.Input);
        }
    }

    /// <summary>
    /// Opening Ask in a window narrowed while it was to the side makes the window wider, so it's moved left as far as
    /// needed to stay on its screen.
    /// </summary>
    private void KeepOnScreen()
    {
        if (WindowState != WindowState.Normal || !IsLoaded)
        {
            return;
        }

        if (Width < MinWidth || double.IsNaN(Width))
        {
            Width = MinWidth;
        }

        MoveOntoScreen();
    }

    /// <summary>
    /// The place kept from last time may come from a bigger screen, or a smaller display scale. Once Windows says which
    /// screen the window opens on, it's made no bigger than that one and moved left or up to be all on it.
    /// </summary>
    private void FitScreen()
    {
        var screen = ScreenSizeOf(this);
        Width = Math.Min(Width, screen.Width);
        Height = Math.Min(Height, screen.Height);
        MoveOntoScreen();
    }

    private void MoveOntoScreen()
    {
        var handle = new System.Windows.Interop.WindowInteropHelper(this).Handle;
        if (handle == IntPtr.Zero)
        {
            return;
        }

        var area = System.Windows.Forms.Screen.FromHandle(handle).WorkingArea;
        var scale = VisualTreeHelper.GetDpi(this);
        var (left, top, screen) = (area.Left / scale.DpiScaleX, area.Top / scale.DpiScaleY, ScreenSizeOf(this));
        Left = LeftOnScreen(Left, Math.Max(Width, MinWidth), left, left + screen.Width);
        Top = LeftOnScreen(Top, Math.Max(Height, MinHeight), top, top + screen.Height);
    }

    /// <summary>The window's left edge moved just far enough that its right edge is on the screen, never past its left. The same for its top and bottom.</summary>
    public static double LeftOnScreen(double left, double width, double screenLeft, double screenRight) =>
        left + width <= screenRight ? left : Math.Max(screenLeft, screenRight - width);

    /// <summary>A reply that came while Ask was to the side marks its strip, and a screen reader hears that one came.</summary>
    private void MarkAskNews()
    {
        AskNews.Visibility = Visibility.Visible;
        AutomationProperties.SetName(AskShow, "Show Ask, a new reply is there");
        LiveRegion.Announce(AskShow);
    }

    /// <summary>
    /// Set while the window is hidden and a refresh was skipped: true when every one skipped was a refresh every so
    /// often, false when one was asked for outright.
    /// </summary>
    private bool? _refreshWhenShown;

    /// <summary>
    /// Only the page on screen refreshes. The others catch up when they're opened. Nothing refreshes while the window
    /// is hidden, as nothing's on screen, and the page refreshes once it's shown.
    /// </summary>
    private void RefreshPage(bool every = false)
    {
        if (!IsVisible)
        {
            _refreshWhenShown = every && (_refreshWhenShown ?? true);
            return;
        }

        ShowBudgetAlert();
        switch (_page)
        {
            case Page.Home:
                HomePage.Work.Show(() => HomePage.Refresh(_tonight));
                break;
            case Page.ToDo:
                TodayPage.Work.Show(() => TodayPage.Refresh(_tonight));
                break;
            case Page.Notes:
                NotesPage.Work.Show(() => NotesPage.Refresh());
                break;
            case Page.Budget:
                MoneyPage.Work.Show(MoneyPage.Refresh);
                break;
            case Page.Settings:
                SettingsPage.Work.Show(SettingsPage.Refresh);
                break;
            default:
                HistoryPage.Work.Show(HistoryPage.Refresh);
                break;
        }
    }

    private void OnPageChosen(object sender, SelectionChangedEventArgs e)
    {
        if (_choosingPage || Menu.SelectedIndex < 0)
        {
            return;
        }

        var page = (Page)Menu.SelectedIndex;
        if (FindPage.IsVisible)
        {
            FindPage.Leave();
            _beforeFind = null;
        }

        ShowPage(page);
        _database.SetPreference(PageKey, page.ToString());
        if (page == Page.ToDo)
        {
            BringBackHeld();
        }
    }

    private void OnFindClicked(object sender, RoutedEventArgs e) => OpenFind();

    /// <summary>Where the keyboard was before Find anywhere opened, to go back to when it's closed.</summary>
    private IInputElement? _beforeFind;

    /// <summary>
    /// Find anywhere takes the page's place until a result is picked or it's closed. Half-typed text is saved first.
    /// No page is picked in the side menu meanwhile, so picking any one, the one Find covers too, goes back to it.
    /// </summary>
    private void OpenFind()
    {
        if (!FindPage.IsVisible)
        {
            _beforeFind = Keyboard.FocusedElement is DependencyObject focused && !FindPage.IsAncestorOf(focused) ? Keyboard.FocusedElement : null;
        }

        SaveDrafts();
        _choosingPage = true;
        Menu.SelectedIndex = -1;
        _choosingPage = false;
        foreach (var page in new FrameworkElement[] { HomePage, TodayPage, NotesPage, MoneyPage, HistoryPage, SettingsPage })
        {
            page.Visibility = Visibility.Collapsed;
        }

        var opening = !FindPage.IsVisible;
        FindPage.Visibility = Visibility.Visible;
        FollowMenu();
        if (opening)
        {
            Motion.PageIn(FindPage);
        }

        FindPage.Search();
        FindPage.FocusSearch();
    }

    /// <summary>Back to the page that was open, with the keyboard where it was before Find opened.</summary>
    private void CloseFind() => CloseFind(restoreFocus: true);

    /// <param name="restoreFocus">False when what comes next puts the keyboard somewhere itself, as Ctrl+N does.</param>
    private void CloseFind(bool restoreFocus)
    {
        FindPage.Leave();
        ShowPage(_page);
        var before = _beforeFind;
        _beforeFind = null;
        if (!restoreFocus)
        {
            return;
        }

        Dispatcher.BeginInvoke(() =>
        {
            if (FindPage.IsVisible || !IsVisible)
            {
                return;
            }

            if (before is UIElement { IsVisible: true, IsEnabled: true, Focusable: true } element && IsAncestorOf(element))
            {
                element.Focus();
            }
            else if (Menu.ItemContainerGenerator.ContainerFromIndex(Menu.SelectedIndex) is ListBoxItem current)
            {
                current.Focus();
            }
        }, System.Windows.Threading.DispatcherPriority.Input);
    }

    /// <summary>Opens the page a result is on and shows it there.</summary>
    private void ShowFound(FoundThing thing)
    {
        _beforeFind = null;
        switch (thing)
        {
            case { Item: { } item }:
                ShowPage(Page.ToDo);
                TodayPage.Reveal(item);
                break;
            case { Entry: { } entry }:
                ShowPage(Page.Notes);
                NotesPage.RevealListEntry(entry);
                break;
            case { NoteId: { } noteId }:
                ShowPage(Page.Notes);
                NotesPage.ShowNote(noteId);
                break;
            case { History: { } history }:
                ShowPage(Page.History);
                HistoryPage.Reveal(history);
                break;
            case { Purchase: { } purchase }:
                ShowPage(Page.Budget);
                MoneyPage.RevealPurchase(purchase);
                break;
        }
    }

    /// <summary>Ctrl+N adds the page's usual kind (a task, an expense, or a note), Ctrl+F is its search (on Home, which has none, it finds anywhere), Ctrl+K finds anywhere, and Ctrl+1 to Ctrl+6 pick a page.</summary>
    private void OnShortcutKey(object sender, KeyEventArgs e)
    {
        if (Keyboard.Modifiers == ModifierKeys.Control && HandleShortcut(e.Key == Key.System ? e.SystemKey : e.Key))
        {
            e.Handled = true;
        }
    }

    /// <summary>
    /// A Ctrl shortcut, and whether it was used. In a note Ctrl+K is the link box, as in Word and Google Docs, so it's
    /// left to the note there; Find anywhere is still on the side menu.
    /// </summary>
    private bool HandleShortcut(Key key)
    {
        var number = key switch
        {
            >= Key.D1 and <= Key.D9 => key - Key.D1,
            >= Key.NumPad1 and <= Key.NumPad9 => key - Key.NumPad1,
            _ => -1,
        };

        if (number >= 0)
        {
            if (number < Menu.Items.Count)
            {
                Menu.SelectedIndex = number;
                return true;
            }

            return false;
        }

        if (key == Key.K)
        {
            if (Keyboard.FocusedElement is DependencyObject focused && InNoteEditor(focused))
            {
                return false;
            }

            OpenFind();
        }
        else if (key == Key.N)
        {
            if (FindPage.IsVisible)
            {
                CloseFind(restoreFocus: false);
            }

            if (_page == Page.Home)
            {
                // Home has nothing to add to itself, so Ctrl+N adds a task on To do.
                ShowPage(Page.ToDo);
                _database.SetPreference(PageKey, _page.ToString());
            }

            if (_page == Page.ToDo)
            {
                TodayPage.AddByShortcut();
            }
            else
            {
                FindColumn()?.AddByShortcut();
            }
        }
        else if (key == Key.F)
        {
            if (FindPage.IsVisible)
            {
                FindPage.FocusSearch();
            }
            else if (_page == Page.ToDo)
            {
                TodayPage.FocusSearch();
            }
            else if (FindColumn() is { } column)
            {
                column.FocusSearch();
            }
            else if (FindSearchBox() is { } search)
            {
                search.Focus();
            }
            else if (_page == Page.Home)
            {
                // Home has no search of its own, so Ctrl+F finds anywhere, the same as Ctrl+K.
                OpenFind();
            }
            else
            {
                // Nothing to search here, so the key is left for whatever else wants it.
                return false;
            }
        }
        else
        {
            return false;
        }

        return true;
    }

    /// <summary>Whether the focus is in a note's text, formatted or as Markdown.</summary>
    private static bool InNoteEditor(DependencyObject focused)
    {
        for (DependencyObject? at = focused; at is not null; at = at is Visual ? VisualTreeHelper.GetParent(at) : LogicalTreeHelper.GetParent(at))
        {
            if (at is MarkdownBox or MarkdownSourceBox)
            {
                return true;
            }
        }

        return false;
    }

    private FrameworkElement CurrentPage => _page switch
    {
        Page.Home => HomePage,
        Page.ToDo => TodayPage,
        Page.Notes => NotesPage,
        Page.Budget => MoneyPage,
        Page.History => HistoryPage,
        _ => SettingsPage,
    };

    /// <summary>Pages built on the shared column all answer the shortcuts the same way, found in what's on screen.</summary>
    private NestedColumn? FindColumn() => Descendants(CurrentPage).OfType<NestedColumn>().FirstOrDefault(column => column.IsVisible);

    /// <summary>For a page with its own search box and no shared column.</summary>
    private TextBox? FindSearchBox() => Descendants(CurrentPage).OfType<TextBox>().FirstOrDefault(box =>
        box.IsVisible && (AutomationProperties.GetName(box).StartsWith("Search", StringComparison.OrdinalIgnoreCase)
            || (box.Tag as string)?.StartsWith("Search", StringComparison.OrdinalIgnoreCase) == true));

    private static IEnumerable<DependencyObject> Descendants(DependencyObject root)
    {
        for (var index = 0; index < VisualTreeHelper.GetChildrenCount(root); index++)
        {
            var child = VisualTreeHelper.GetChild(root, index);
            yield return child;
            foreach (var deeper in Descendants(child))
            {
                yield return deeper;
            }
        }
    }

    /// <summary>Opens with the start of a note typed in, ready to finish.</summary>
    public void StartTyping(string text)
    {
        ShowList();
        if (!AskShown)
        {
            ShowAsk(true);
        }

        Input.Text = text;
        Input.CaretIndex = text.Length;
        Input.Focus();
    }

    /// <summary>The tray's Save my spot: To do's own form, over the window.</summary>
    public void OpenSaveSpot()
    {
        ShowList();
        TodayPage.OpenSaveSpot();
    }

    /// <summary>A reply with one link under it, such as Open for something kept on this PC.</summary>
    public void ShowReply(string text, string linkLabel, Action open) =>
        AddToChat(new ChatRow(text, ChatKind.Reply, [new ChatLink(linkLabel, open)]));

    /// <summary>A message as it was sent, with "Sorting..." under it until its reply comes.</summary>
    public void ShowPrompt(string text)
    {
        AddToChat(_choice is { } choice ? new ChatRow($"You chose {choice}", ChatKind.Choice) : new ChatRow(text.Trim(), ChatKind.Prompt));

        // Make it smaller and Break down wait on Claude, so they say what they're doing, on the card too.
        var working = Activation.WorkingLine(text, _session is not null);
        if (working == Activation.SmallerWorking)
        {
            SessionAction.Text = working;
        }

        AddToChat(new ChatRow(working ?? WorkingText, ChatKind.Working));
    }

    public const string WorkingText = "Sorting...";

    public void ShowReply(string text) => AddToChat(new ChatRow(text, ChatKind.Reply));

    /// <summary>
    /// A line from Waypoint itself, such as a problem it kept going after. It reads like a reply but answers nothing
    /// typed, so a "Sorting..." still waiting stays for its own reply.
    /// </summary>
    public void ShowNotice(string text) => AddToChat(new ChatRow(text, ChatKind.Reply), answers: false);

    /// <summary>
    /// A reply with a link under it for each thing it made, which opens that thing where it went: To do, the Shopping
    /// list, Budget's purchases, or the note. Several things on Shopping or in Budget share one link. Each merchant in
    /// <paramref name="moved"/> gets an Undo, as its Change category does on Budget.
    /// </summary>
    public void ShowReply(string text, IReadOnlyList<StoredItem> made, IReadOnlyList<MerchantMove>? moved = null, Func<string>? undo = null) =>
        AddToChat(new ChatRow(text, ChatKind.Reply,
        [
            .. ReplyLinks(made).Select(item => new ChatLink(LinkLabel(item), () => Reveal(item))),
            .. (moved ?? []).Select(move => UndoLink(moved!.Count == 1 ? "Undo" : $"Undo {move.Merchant}", async () => (await _askWork.Run(() => _budget.UndoCategorizeMerchant(move))).Text)),
            .. undo is null ? [] : new[] { UndoLink("Undo", () => _askWork.Run(undo)) },
        ]));

    /// <summary>
    /// Takes back what a reply did, once, and says what that was. A second click says it again, since the same thing may
    /// have been done again on purpose since.
    /// </summary>
    private ChatLink UndoLink(string label, Func<System.Threading.Tasks.Task<string>> takeBack)
    {
        string? done = null;
        return new ChatLink(label, async () =>
        {
            if (done is not null)
            {
                ShowNotice(done);
                return;
            }

            done = await takeBack();
            ShowNotice(done);
            OnDataChanged();
        });
    }

    /// <summary>One link per thing made, except Shopping and Budget, which each get one for all of theirs.</summary>
    public static IReadOnlyList<StoredItem> ReplyLinks(IEnumerable<StoredItem> made) =>
        made.GroupBy(item => item.Kind is ItemKind.Shopping or ItemKind.Expense ? item.Kind.ToString() : $"item:{ItemRef.Format(item)}")
            .Select(group => group.First())
            .ToList();

    public static string LinkLabel(StoredItem item)
    {
        switch (item.Kind)
        {
            case ItemKind.Shopping:
                return "Show the Shopping list";
            case ItemKind.Expense:
                return "Show Purchases in Budget";
            case ItemKind.Note:
                return $"Open {item.Title} in Notes";
        }

        var when = item.DueAt is { } at
            ? at.LocalDateTime.ToString("ddd h:mm tt", CultureInfo.CurrentCulture)
            : item.DueDate?.ToString("ddd MMM d", CultureInfo.CurrentCulture);
        return when is null ? $"Show {item.Title} on To do" : $"Show {item.Title}, {when}";
    }

    private void Reveal(StoredItem item)
    {
        switch (item.Kind)
        {
            case ItemKind.Shopping:
                Open(Page.Notes);
                ShowPage(Page.Notes);
                NotesPage.OpenList(WaypointDatabase.ShoppingList);
                break;
            case ItemKind.Expense:
                Open(Page.Budget);
                ShowPage(Page.Budget);
                MoneyPage.ShowPurchases();
                break;
            case ItemKind.Note:
                Open(Page.Notes);
                ShowPage(Page.Notes);
                NotesPage.ShowNote(item.Id);
                break;
            default:
                Open(Page.ToDo);
                ShowPage(Page.ToDo);
                TodayPage.Reveal(item);
                break;
        }
    }

    private void OnChatLinkClicked(object sender, RoutedEventArgs e)
    {
        if (((FrameworkElement)sender).DataContext is ChatLink link)
        {
            link.Open();
        }
    }

    /// <summary>
    /// How many lines the chat keeps. Waypoint can run for weeks, and every line kept is one more box held in memory.
    /// </summary>
    internal const int ChatKeeps = 300;

    /// <param name="answers">False for a notice, which leaves every "Sorting..." in place.</param>
    private void AddToChat(ChatRow row, bool answers = true)
    {
        // A reply takes the place of the oldest "Sorting...", since replies come in the order messages were sent.
        if (answers && row.Kind == ChatKind.Reply && _chat.FirstOrDefault(shown => shown.Kind == ChatKind.Working) is { } working)
        {
            _chat.Remove(working);
        }

        _chat.Add(row);
        while (_chat.Count > ChatKeeps)
        {
            _chat.RemoveAt(0);
        }

        ChatHint.Visibility = Visibility.Collapsed;
        ShowThingsToTry();
        ChatScroll.UpdateLayout();
        ChatScroll.ScrollToEnd();
        if (row.Kind == ChatKind.Reply)
        {
            if (!AskShown)
            {
                MarkAskNews();
            }
            else if (RowText(row) is { } words)
            {
                LiveRegion.Announce(words);
            }
        }
    }

    /// <summary>The words of a row shown in the chat, once it's laid out.</summary>
    private TextBox? RowText(ChatRow row) =>
        Chat.ItemContainerGenerator.ContainerFromItem(row) is DependencyObject shown
            ? Descendants(shown).OfType<TextBox>().FirstOrDefault(box => box.Name == "RowText")
            : null;

    /// <param name="notice">Shown first on the status line, such as which PC is using Discord.</param>
    /// <param name="sortProblem">Why sorting failed, as a plain sentence for the person. Null says only that it failed.</param>
    public void Refresh(int pending, string? sortError, string? calendarError, string? nudgeError, string? discordError, ClassOccurrence? nextClass, BedtimeStatus? tonight = null, string? notice = null, string? sortProblem = null)
    {
        TodayLabel.Text = DateTime.Now.ToString("dddd, MMMM d", CultureInfo.InvariantCulture);
        ShowNextClass(nextClass);
        _tonight = tonight;
        RefreshPage(every: true);
        ShowSession();
        ShowPayProposal();

        ShowSortNotice(pending, sortError is not null, sortProblem);

        var messages = new[]
        {
            notice,
            // Plain words only. What went wrong is under Connections on Settings, and in errors.log.
            calendarError is not null ? "Couldn't update the calendar, so it may be out of date. It tries again every hour, and Settings shows more under Connections." : null,
            nudgeError is not null ? "Couldn't plan assignment reminders yet. Waypoint will try again on its own." : null,
            discordError is not null ? "Couldn't reach Discord or email. Settings shows which one under Connections." : null,
        };

        Motion.Retext(Status, string.Join("\n", messages.Where(message => message is not null)));
        StatusBar.Visibility = Status.Text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    /// <summary>Runs when Try again is chosen under a failed sort.</summary>
    public Action? RetrySorting { get; set; }

    /// <summary>Break down on a row in To do, with AI on for it.</summary>
    public Action<StoredItem>? BreakDown { get; set; }

    /// <summary>
    /// Said once, in Ask, above the box: how many messages are waiting, or that sorting failed and they're saved.
    /// Never the error itself, which goes to errors.log. Closing it keeps it away until something about it changes.
    /// </summary>
    private void ShowSortNotice(int pending, bool failed, string? problem)
    {
        // Once sorting failed or nothing is waiting, no reply is on its way, so "Sorting..." goes.
        if (failed || pending == 0)
        {
            ClearWorking();
        }

        // While "Sorting..." shows under a message, it says the same as the waiting count would.
        var working = _chat.Any(row => row.Kind == ChatKind.Working);
        var text = failed || !working ? SortStatus.Notice(pending, failed, problem) : null;
        var key = $"{failed}|{pending}|{problem}";
        if (key != _dismissedNotice)
        {
            _dismissedNotice = null;
        }

        SortNoticeText.Text = text ?? "";
        SortRetry.Visibility = failed && RetrySorting is not null ? Visibility.Visible : Visibility.Collapsed;
        SortNotice.Visibility = text is not null && _dismissedNotice is null ? Visibility.Visible : Visibility.Collapsed;
        _noticeKey = key;
    }

    private void ClearWorking()
    {
        foreach (var row in _chat.Where(row => row.Kind == ChatKind.Working).ToList())
        {
            _chat.Remove(row);
        }
    }

    private void OnSortNoticeClosed(object sender, RoutedEventArgs e)
    {
        _dismissedNotice = _noticeKey;
        SortNotice.Visibility = Visibility.Collapsed;
    }

    private void OnSortRetryClicked(object sender, RoutedEventArgs e)
    {
        SortNotice.Visibility = Visibility.Collapsed;
        RetrySorting?.Invoke();
    }

    /// <summary>Stays up until answered, even across a restart, so nothing changes without a yes.</summary>
    private void ShowPayProposal()
    {
        var proposal = _sessions.DescribePayProposal(DateTime.Now);
        PayCard.Visibility = proposal is null ? Visibility.Collapsed : Visibility.Visible;
        if (proposal is not null)
        {
            PayCardText.Text = proposal;
        }
    }

    private void OnFileDragOver(object sender, DragEventArgs e)
    {
        var hasFiles = e.Data.GetDataPresent(DataFormats.FileDrop);
        e.Effects = hasFiles ? DragDropEffects.Copy : DragDropEffects.None;
        e.Handled = true;
        if (hasFiles)
        {
            AskColumn.SetResourceReference(Border.BackgroundProperty, "Surface");
        }
    }

    private void OnFileDragLeave(object sender, DragEventArgs e) => AskColumn.Background = Brushes.Transparent;

    private void OnFileDrop(object sender, DragEventArgs e)
    {
        e.Handled = true;
        AskColumn.Background = Brushes.Transparent;
        if (e.Data.GetData(DataFormats.FileDrop) is string[] paths)
        {
            _filesDropped(paths);
        }
    }

    private void ShowSession()
    {
        // Its buttons are typed words, handled like anything typed in Ask.
        var before = _session;
        _session = _sessions.GetActiveSession(DateTime.Now);
        if (_session?.Action != before?.Action || _session?.Id != before?.Id)
        {
            SessionFeedback.Reset();
        }

        // Did it that ends the session is a natural point to bring back something put off earlier. A next step means it isn't over.
        if (_didItOn is { } pressedOn)
        {
            if (_session is null)
            {
                _didItOn = null;
                BringBackHeld();
            }
            else if (_session.Action != pressedOn)
            {
                _didItOn = null;
            }
        }

        RecheckHeld();
        SessionCard.Visibility = _session is null ? Visibility.Collapsed : Visibility.Visible;
        if (_session is { } session)
        {
            SessionTask.Text = session.TaskTitle;
            SessionAction.Text = session.Action;
            SmallerButton.ToolTip = TodayPage.BreaksDownWithAi() ? SmallerWithAi : SmallerWithoutAi;
            TrialButton.Visibility = session.CanTrial ? Visibility.Visible : Visibility.Collapsed;
            OpenWorkButton.Visibility = SafeResource.Check(session.Resource) is null ? Visibility.Collapsed : Visibility.Visible;
        }
    }

    /// <summary>The card's buttons are typed words underneath, but Ask shows them as the choice made, not as typing.</summary>
    private void OnSessionWordClicked(object sender, RoutedEventArgs e)
    {
        var button = (Button)sender;
        _didItOn = (string)button.Tag == "did it" ? _session?.Action : null;
        _choice = button.Content as string;
        try
        {
            _submitted((string)button.Tag);
        }
        finally
        {
            _choice = null;
        }
    }

    /// <summary>
    /// Ends the session through the same call as "cancel" in Ask, without going through sorting.
    /// </summary>
    private async void OnSessionEndClicked(object sender, RoutedEventArgs e)
    {
        _didItOn = null;
        AddToChat(new ChatRow("You chose End", ChatKind.Choice));
        var button = sender as UIElement;
        if (button is not null)
        {
            button.IsEnabled = false;
        }

        OpReply reply;
        try
        {
            reply = await _askWork.Run(() => _sessions.CancelSession(DateTime.Now));
        }
        finally
        {
            if (button is not null)
            {
                button.IsEnabled = true;
            }
        }

        ShowReply(reply.Text);
        OnDataChanged();
    }

    /// <summary>
    /// Takes the one item held from earlier, if there is one and none is showing, and shows it above Ask with Start and
    /// Not now. Taking it is what drops the hold, so whatever's chosen, it doesn't come back.
    /// </summary>
    public void BringBackHeld()
    {
        if (_afterThis is null && !_takingHeld)
        {
            System.Threading.Tasks.Task<StoredItem?> taking;
            _takingHeld = true;
            try
            {
                taking = _askWork.Run(() => _sessions.TakeAfterThis(DateTime.Now));
            }
            catch
            {
                _takingHeld = false;
                throw;
            }

            if (!taking.IsCompleted)
            {
                ShowHeldLater(taking);
                return;
            }

            _takingHeld = false;
            ShowHeld(taking.GetAwaiter().GetResult());
            return;
        }

        AfterThisCard.Visibility = _afterThis is null ? Visibility.Collapsed : Visibility.Visible;
    }

    /// <summary>Set while the held item is being taken, so it's asked for once.</summary>
    private bool _takingHeld;

    private async void ShowHeldLater(System.Threading.Tasks.Task<StoredItem?> taking)
    {
        StoredItem? held;
        try
        {
            held = await taking;
        }
        finally
        {
            _takingHeld = false;
        }

        // Shown once means once: taken while the window was closed, it's put away, as closing would have.
        ShowHeld(IsVisible ? held : null);
    }

    private void ShowHeld(StoredItem? taken)
    {
        // While its own reminder card is still up, the card already says it, so it isn't shown twice.
        if (_afterThis is null && taken is { } held && CardUpFor?.Invoke(held) != true)
        {
            _afterThis = held;
            AfterThisLine.Text = AfterThis.Line(held);
            AfterThisFeedback.Reset();
        }

        AfterThisCard.Visibility = _afterThis is null ? Visibility.Collapsed : Visibility.Visible;
    }

    /// <summary>Whether an item's reminder card is up on this PC. Set by the app, which shows those cards.</summary>
    public Func<StoredItem, bool>? CardUpFor { get; set; }

    private void PutAwayHeld()
    {
        _afterThis = null;
        AfterThisCard.Visibility = Visibility.Collapsed;
    }

    /// <summary>The held item is still open, so Start can't begin on something already finished, deleted, or started.</summary>
    private bool HeldStillOpen() =>
        _afterThis is { } held
        && _toDo.GetOpenItems().Any(item => item.Source == held.Source && item.Id == held.Id)
        && _session?.TaskRef != ItemRef.Format(held);

    /// <summary>Puts the card away once its item was finished, deleted, or started some other way.</summary>
    private void RecheckHeld()
    {
        if (_afterThis is not null && !HeldStillOpen())
        {
            PutAwayHeld();
        }
    }

    /// <summary>The same Start as a reminder's, so its own steps or saved spot come first.</summary>
    private async void OnAfterThisStartClicked(object sender, RoutedEventArgs e)
    {
        if (_afterThis is not { } held)
        {
            return;
        }

        // Checked where it's started, after anything sent before it. The card goes at once, so it's started once.
        var started = _session?.TaskRef;
        var toDo = _toDo;
        PutAwayHeld();
        var reply = await _askWork.Run(() =>
            toDo.GetOpenItems().Any(item => item.Source == held.Source && item.Id == held.Id) && started != ItemRef.Format(held)
                ? toDo.StartActivation(ItemRef.Format(held), Activation.ReminderMethod, DateTime.Now)
                : null);
        if (reply is null)
        {
            return;
        }

        AddToChat(new ChatRow("You chose Start", ChatKind.Choice));
        ShowReply(reply.Text);
        OnDataChanged();
    }

    /// <summary>It stays on the list. The hold is already gone, so nothing brings it back.</summary>
    private void OnAfterThisNotNowClicked(object sender, RoutedEventArgs e) => PutAwayHeld();

    /// <summary>Checked again here, since the file can change after it was attached.</summary>
    private void OnOpenWorkClicked(object sender, RoutedEventArgs e)
    {
        if (SafeResource.Check(_session?.Resource) is not { } target)
        {
            return;
        }

        try
        {
            Process.Start(new ProcessStartInfo(target) { UseShellExecute = true });
        }
        catch (Exception exception) when (exception is System.ComponentModel.Win32Exception or InvalidOperationException or System.IO.IOException)
        {
            ShowReply("Windows couldn't open that. It may not have an app for this kind of file.");
        }
    }

    private void ShowNextClass(ClassOccurrence? nextClass)
    {
        // The recording indicator takes the space while it's up.
        NextClassPanel.Visibility = nextClass is null || RecordingBar.IsVisible ? Visibility.Collapsed : Visibility.Visible;
        if (nextClass is null)
        {
            return;
        }

        var today = DateOnly.FromDateTime(DateTime.Now);
        var meeting = nextClass.Meeting;
        var day = ItemGroups.DayLabel(DateOnly.FromDateTime(nextClass.Start), today);
        var leaveAt = nextClass.Start.AddMinutes(-meeting.TravelMinutes);

        NextClassName.Text = $"{meeting.Course}, {day} {Time(nextClass.Start)}";
        // Either part may be missing: a class only a calendar has may have no place, and no time to get there.
        var details = new[] { string.IsNullOrWhiteSpace(meeting.Room) ? null : meeting.Room, meeting.TravelMinutes > 0 ? $"Leave by {Time(leaveAt)}" : null };
        NextClassDetails.Text = string.Join("  ·  ", details.Where(part => part is not null));
        NextClassDetails.Visibility = NextClassDetails.Text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnInputChanged(object sender, TextChangedEventArgs e)
    {
        Placeholder.Visibility = Input.Text.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        ShowThingsToTry();
    }

    /// <summary>What the empty Ask column offers to try. Clicking one fills the box, so it can be sent or changed.</summary>
    public static readonly IReadOnlyList<string> AskExamples =
    [
        "What do I do now?",
        "I can't start",
        "paper due friday",
        "I finished the paper",
        "spent $14 at Blue Plate",
    ];

    private void ShowThingsToTry() =>
        ThingsToTry.Visibility = _chat.Count > 0 && Input.Text.Length == 0 ? Visibility.Visible : Visibility.Collapsed;

    private void OnExampleClicked(object sender, RoutedEventArgs e)
    {
        if (((FrameworkElement)sender).DataContext is string example)
        {
            FillInput(example);
        }
    }

    private void OnThingsToTryClicked(object sender, RoutedEventArgs e) =>
        RowMenu.Open(ThingsToTry, System.Windows.Controls.Primitives.PlacementMode.Top, AskExamples.Select(example => new RowMenuEntry(example, () => FillInput(example))), () => { });

    private void FillInput(string text)
    {
        Input.Text = text;
        Input.CaretIndex = text.Length;
        Input.Focus();
    }

    private void OnInputKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && !Keyboard.Modifiers.HasFlag(ModifierKeys.Shift))
        {
            e.Handled = true;
            var text = Input.Text;
            Input.Clear();
            _submitted(text);
        }
    }

    /// <summary>
    /// Puts back words that couldn't be saved, ahead of anything typed since, and says so in Ask. A window put away
    /// comes back without taking the keyboard.
    /// </summary>
    public void GiveBack(string text)
    {
        Input.Text = Input.Text.Trim().Length == 0 ? text : $"{text}\n{Input.Text}";
        Input.CaretIndex = Input.Text.Length;
        ShowAsk(true, remember: false);
        ShowReply("That didn't save, so your words are back in the box. Press Enter to try again.");
        if (!IsVisible)
        {
            var activated = ShowActivated;
            ShowActivated = false;
            Show();
            ShowActivated = activated;
        }
    }

    private void OnCloseClicked(object sender, RoutedEventArgs e)
    {
        SaveDrafts();
        SavePlace();
        Hide();
    }

    private void OnClosing(object? sender, CancelEventArgs e)
    {
        e.Cancel = true;
        SaveDrafts();
        SavePlace();
        Hide();
    }

    /// <summary>Remembers where the window was and how big, so it opens there again after Waypoint restarts.</summary>
    public void SavePlace()
    {
        if (!IsLoaded)
        {
            return;
        }

        var place = WindowState == WindowState.Normal ? new Rect(Left, Top, ActualWidth, ActualHeight) : RestoreBounds;
        if (place.IsEmpty || place.Width <= 0 || place.Height <= 0)
        {
            return;
        }

        var text = string.Join(',', new[] { place.Left, place.Top, place.Width, place.Height }.Select(value => Math.Round(value).ToString(CultureInfo.InvariantCulture)));
        _database.SetPreference(PlaceKey, WindowState == WindowState.Maximized ? text + ",max" : text);
    }

    /// <summary>
    /// Opens where it was last time, unless that's no longer on any screen (a monitor unplugged), in which case
    /// it stays centered. The title strip has to be on screen, so it can always be dragged back.
    /// </summary>
    private void RestorePlace()
    {
        var parts = _database.GetPreference(PlaceKey)?.Split(',') ?? [];
        if (parts.Length < 4 || !parts.Take(4).All(part => double.TryParse(part, NumberStyles.Float, CultureInfo.InvariantCulture, out _)))
        {
            return;
        }

        var values = parts.Take(4).Select(part => double.Parse(part, NumberStyles.Float, CultureInfo.InvariantCulture)).ToArray();
        var place = new Rect(values[0], values[1], Math.Max(values[2], MinWidth), Math.Max(values[3], MinHeight));
        var screen = new Rect(SystemParameters.VirtualScreenLeft, SystemParameters.VirtualScreenTop, SystemParameters.VirtualScreenWidth, SystemParameters.VirtualScreenHeight);
        var title = new Rect(place.Left, place.Top, place.Width, 40);
        title.Intersect(screen);
        if (title.IsEmpty || title.Width < 100)
        {
            return;
        }

        WindowStartupLocation = WindowStartupLocation.Manual;
        Left = place.Left;
        Top = place.Top;
        Width = place.Width;
        Height = place.Height;
        if (parts.Length > 4 && parts[4] == "max")
        {
            WindowState = WindowState.Maximized;
        }
    }

    private static string Time(DateTime time) => time.ToString("h:mm tt", CultureInfo.CurrentCulture);

    // The recording indicator

    /// <summary>Runs when Stop is chosen in the recording indicator.</summary>
    public Action? StopRecording { get; set; }

    /// <summary>Runs when Mark is chosen, with the line typed beside it or null.</summary>
    public Action<string?>? MarkRecording { get; set; }

    /// <summary>Shows the indicator, or brings it up to date. A warning shows in place of the note line while it lasts.</summary>
    public void ShowRecording(TimeSpan elapsed, float level, string? warning, string note)
    {
        RecordingBar.Visibility = Visibility.Visible;
        NextClassPanel.Visibility = Visibility.Collapsed;
        RecordingTime.Text = $"Recording {Waypoint.Core.Recording.Recorder.Clock(elapsed)}";
        RecordingLevel.Value = Math.Clamp(Math.Sqrt(level), 0, 1);
        RecordingNote.Text = warning ?? note;
        RecordingNote.ToolTip = RecordingNote.Text;
        RecordingNote.SetResourceReference(TextBlock.ForegroundProperty, warning is null ? "SecondaryText" : "Urgent");
    }

    public void HideRecording()
    {
        RecordingBar.Visibility = Visibility.Collapsed;
        MarkLine.Clear();
    }

    private void OnMarkClicked(object sender, RoutedEventArgs e) => MarkTyped();

    private void OnStopRecordingClicked(object sender, RoutedEventArgs e) => StopRecording?.Invoke();

    private void OnMarkLineKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter)
        {
            e.Handled = true;
            MarkTyped();
        }
    }

    private void MarkTyped()
    {
        var line = MarkLine.Text;
        MarkLine.Clear();
        MarkRecording?.Invoke(string.IsNullOrWhiteSpace(line) ? null : line);
    }

    /// <summary>A link under a reply.</summary>
    private sealed record ChatLink(string Label, Action Open)
    {
        /// <summary>What a screen reader says for the link, rather than the record's fields.</summary>
        public override string ToString() => Label;
    }

    private enum ChatKind
    {
        Prompt,
        Reply,

        /// <summary>"Sorting..." under a message until its reply comes.</summary>
        Working,

        /// <summary>A button pressed on a card, said quietly rather than as if it were typed.</summary>
        Choice,
    }

    private sealed class ChatRow(string text, ChatKind kind, IReadOnlyList<ChatLink>? links = null)
    {
        public string Text => text;

        public ChatKind Kind => kind;

        public IReadOnlyList<ChatLink> Links => links ?? [];

        public Visibility LinksVisibility => links is { Count: > 0 } ? Visibility.Visible : Visibility.Collapsed;

        public HorizontalAlignment Alignment => kind is ChatKind.Prompt or ChatKind.Choice ? HorizontalAlignment.Right : HorizontalAlignment.Left;

        public Thickness Inset => kind == ChatKind.Prompt ? new Thickness(11, 8, 11, 8) : new Thickness(0, 2, 0, 2);

        public Brush Fill => kind == ChatKind.Prompt ? (Brush)Application.Current.Resources["Surface"] : Brushes.Transparent;

        private bool Quiet => kind is ChatKind.Working or ChatKind.Choice;

        public double TextSize => Quiet ? 12 : 13;

        public Brush TextBrush => (Brush)Application.Current.Resources[Quiet ? "SecondaryText" : "PrimaryText"];

        /// <summary>What a screen reader says for the row, rather than the class name.</summary>
        public override string ToString() => Text;
    }
}
