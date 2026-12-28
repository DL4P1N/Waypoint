using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Text.Json;
using System.Threading;
using System.Windows;
using System.Windows.Threading;
using Waypoint.Core;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;
using Forms = System.Windows.Forms;

namespace Waypoint.App;

public partial class App : System.Windows.Application
{
    private const int MaxTrayTextLength = 127;
    private const int MaxBalloonTextLength = 200;
    private const string NextStepQuestion = "What do I do now?";
    private const string ErrorLogFile = "errors.log";
    private const string NotesFolderKey = "notes_files_root";
    private const long MaxErrorLogBytes = 1024 * 1024;

    private static readonly TimeSpan StatusRefreshInterval = TimeSpan.FromMinutes(1);

    private ThemePalette? _palette;
    private Mutex? _singleInstance;
    private EventWaitHandle _showList = null!;
    private EventWaitHandle? _exitRequest;
    private EventWaitHandle? _closing;
    private WaypointWorker _worker = null!;
    private PostedWork? _posted;
    private ClassSchedule? _schedule;
    private DispatcherTimer? _calendarTimer;
    private DispatcherTimer? _statusTimer;
    private ZoneWatch? _zoneWatch;
    private DispatcherTimer? _alertTimer;
    private BedtimeSchedule? _bedtimeSchedule;

    // Items whose reminder card is up, so Ask doesn't show the same thing as held from earlier beside it.
    private readonly HashSet<string> _cardsUp = [];
    private bool _started;
    private DispatcherTimer? _discordTimer;
    private DispatcherTimer? _emailTimer;
    private DispatcherTimer? _bankTimer;

    /// <summary>Bank sync with Teller. Its secrets stay on this PC, so it's only set up in local mode.</summary>
    private Waypoint.Core.Budget.Teller.TellerSync? _bank;
    private NoteFileSync? _noteSync;

    // Keyboard and mouse, and game controllers, which Windows' last-input time doesn't see. Only read in the late window.
    private static readonly Waypoint.Core.Schedule.MinimumIdle PcIdle = new(WindowsIdle.Instance, new Waypoint.Core.Schedule.ControllerIdle(XInputPackets.Read));
    private DispatcherTimer? _claimTimer;

    // Work that can wait: checking email, the calendar, and Discord, syncing notes, and transcribing. At sign-in it
    // starts a minute later, so Waypoint doesn't compete with everything else starting then.
    private readonly List<Action> _later = [];
    private static readonly TimeSpan LoginSettle = TimeSpan.FromMinutes(1);
    private Forms.NotifyIcon? _tray;
    private WaypointDatabase _database = null!;
    private CaptureService _captures = null!;
    private Waypoint.Core.Transcription.TranscriptionQueue? _transcription;
    private LectureRecorder? _recorder;
    private Waypoint.Core.Recording.ClassStartOffer? _recordOffer;
    private Forms.ToolStripMenuItem? _recordItem;
    private CaptureWindow _captureWindow = null!;

    /// <summary>Ctrl+Alt+Space opens Ask Waypoint from anywhere, when no other app has those keys.</summary>
    private GlobalHotkey? _askKey;
    private ItemsWindow _itemsWindow = null!;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        DispatcherUnhandledException += OnUnhandledException;

        // Watched from the start, so a card that comes up before startup has finished still gets its shortcut.
        CornerCards.Changed += OnCornerCardsChanged;

        // Problems are said plainly in the window, and the detail behind them goes to errors.log.
        PlainProblem.Log = LogError;
        System.Threading.Tasks.TaskScheduler.UnobservedTaskException += (_, args) =>
        {
            LogError(args.Exception);
            args.SetObserved();
        };

        // A copy on its own data folder gets its own name, so it runs beside the installed copy without waking it or
        // being turned away by it.
        // waypoint-mcp.exe works the same name out, to tell whether this copy is running.
        var instance = Waypoint.Core.Mcp.McpPipe.InstanceName(ChosenDataDirectory);
        _singleInstance = new Mutex(initiallyOwned: true, instance, out var isFirstInstance);
        var afterRestore = e.Args.Length > 1 && e.Args[0] == AfterRestoreArgument ? e.Args[1] : null;
        if (!isFirstInstance && afterRestore is not null)
        {
            isFirstInstance = WaitForEarlierCopy(_singleInstance);
        }

        _holdsInstance = isFirstInstance;

        _showList = new EventWaitHandle(false, EventResetMode.AutoReset, $"{instance}.ShowList");
        if (!isFirstInstance)
        {
            // Already running, so ask that copy to open its list.
            _showList.Set();
            Shutdown();
            return;
        }

        var dataDirectory = GetDataDirectory();
        // Before anything reads a statement or an alert, so purchases go under the account names the profiles give. A
        // slip in the hand-edited file starts Waypoint without it, and Ask says where once the window is made.
        var profilesProblem = Waypoint.Core.Budget.BankProfiles.Load(dataDirectory).Problem;
        if (OpenDatabase(Path.Combine(dataDirectory, "waypoint.db"), out var putBackSaid) is not { } database)
        {
            Shutdown();
            return;
        }

        _database = database;

        // Before any window is made, as each works out its size from it.
        TextScaling.Apply(_database.GetTextSize());
        // A slip in the hand-edited file starts Waypoint without it, and Ask says where once the window is made.
        var settings = WaypointSettings.Load(Path.Combine(dataDirectory, "settings.json"), out var settingsProblem);

        // Once, before the notes are read: typed headings and lists that were saved as text get their marks back. A
        // problem is only logged, so Waypoint still opens.
        Waypoint.Core.Notes.TypedMarkRepair.RunOnce(_database, (message, problem) => LogText(problem is null ? message : $"{message}{Environment.NewLine}{problem}"));

        // Whisper, set up once for lectures, also turns voice notes sent in Discord's capture channel into text.
        var whisper = new Waypoint.Core.Transcription.WhisperSetup(dataDirectory, new Waypoint.Core.Transcription.HttpFileDownloader(new HttpClient { Timeout = Timeout.InfiniteTimeSpan }));
        var audio = new MediaFoundationAudio();
        var voice = new Waypoint.Core.Transcription.WhisperVoiceTranscriber(_database, whisper, audio, new Waypoint.Core.Transcription.ChildProcessRunner(), dataDirectory);

        // The reminders, alerts, Discord, calendar, and email live in Core.
        _posted = new PostedWork(Dispatcher, LogError);
        _worker = new WaypointWorker(
            _database,
            settings,
            dataDirectory,
            new WindowHost(this, _posted),
            LogError,
            new WorkerParts(path => new ProtectedTokenStore(path), TextRecognizer: ImageText.Recognizer, Runner: DiscordRunner.Pc, Idle: PcIdle, Voice: voice,
                MonthFirstRegion: () => Waypoint.Core.Budget.DateOrders.StartsWithMonth(CultureInfo.CurrentCulture.DateTimeFormat.ShortDatePattern)));
        _schedule = _worker.Schedule;
        _bedtimeSchedule = _worker.BedtimeSchedule;
        var fileBedtime = _worker.FileBedtime;
        _captures = _worker.Captures;
        _captureWindow = new CaptureWindow(text => Submit(text, words => _captureWindow.GiveBack(words)), OnFilesDropped);

        // Notes are written by the chosen AI. Each is asked for as it's made, so with AI off, or Notes or Practice
        // questions unticked, they're made from the files' own text and the notes' headings instead.
        var noteMaker = new Waypoint.Core.Notes.NoteMaker(
            _database, new Waypoint.Core.Notes.NoteWriter(_worker.Ai.Runner), _schedule, () => _worker.Ai.Allows(Waypoint.Core.Ai.AiFeature.Notes));
        Waypoint.Core.Notes.INotesData notes = new Waypoint.Core.Notes.LocalNotesData(_database, noteMaker, _worker.Ai.Runner, () => _worker.Ai.Allows(Waypoint.Core.Ai.AiFeature.Study));

        // Files sent in Discord's notes channel make notes the same way.
        _worker.NoteFiles = notes;

        _itemsWindow = new ItemsWindow(_database, text => Submit(text, words => _itemsWindow.GiveBack(words)), ImportCsv, OnFilesDropped, notes: notes)
        {
            Classes = _schedule,
            CardUpFor = item => _cardsUp.Contains(ItemRef.Format(item)),
        };
        if (settingsProblem is not null)
        {
            LogText(settingsProblem);
            _itemsWindow.ShowNotice(settingsProblem);
        }

        if (profilesProblem is not null)
        {
            LogText(profilesProblem);
            _itemsWindow.ShowNotice(profilesProblem);
        }

        // A bot token in settings.json is kept encrypted now, so Ask says once that its line can go.
        if (_worker.TakeFileTokenNotice() is { } tokenNotice)
        {
            _itemsWindow.ShowNotice(tokenNotice);
        }

        // Notes whose typed headings and lists were saved as text are repaired when the database opens. Ask says so once.
        _later.Add(SayTypedMarksRepair);
        _itemsWindow.NotesPage.ConnectStudy(new Waypoint.Core.Notes.NoteAudio(_database, dataDirectory));

        // Recordings are transcribed on this PC. Nothing downloads until the user agrees on the Notes page.
        _transcription = new Waypoint.Core.Transcription.TranscriptionQueue(
            _database,
            noteMaker,
            whisper,
            audio,
            new Waypoint.Core.Transcription.ChildProcessRunner(),
            dataDirectory,
            notes: notes);
        _itemsWindow.NotesPage.ConnectTranscription(_transcription);

        // Voice notes kept from Discord while speech to text wasn't set up are read as soon as it is.
        var voiceReady = voice.IsReady;
        _transcription.Changed += change =>
        {
            if (!voiceReady && voice.IsReady)
            {
                voiceReady = true;
                _ = _worker.ReadHeldVoiceNotesAsync();
            }
        };
        _later.Add(_transcription.Start);

        // Lectures record only when the user asks, from + on Notes, the tray, or the optional class start card.
        _recorder = new LectureRecorder(
            new Waypoint.Core.Recording.Recorder(_database, dataDirectory, new KeepAwake(), _schedule),
            _database,
            _transcription,
            _itemsWindow,
            dataDirectory,
            (title, text) => _worker.NotifyAsync(title, text, CardTone.Attention));
        _recorder.StateChanged += ShowRecordingState;
        _recorder.TrayTextChanged += () =>
        {
            if (_tray is not null && _recorder.IsRecording)
            {
                var text = _recorder.TrayText;
                _tray.Text = Trial.TrayTip(text, MaxTrayTextLength);
            }
        };
        _itemsWindow.NotesPage.RecordRequested += _recorder.AskToStart;
        _recordOffer = new Waypoint.Core.Recording.ClassStartOffer(_schedule);

        // Every note is also a .md file, so other apps can read and edit them.
        _noteSync = new NoteFileSync(_database, NotesFolder(dataDirectory), () => _itemsWindow.NotesPage.Refresh(), LogError);
        // The folder is saved only once the move is made.
        _itemsWindow.ConnectNotesFolder(() => _noteSync.Root, root =>
        {
            try
            {
                _noteSync.MoveTo(root, moved => _database.SetPreference(NotesFolderKey, moved));
            }
            catch (Exception exception) when (exception is InvalidOperationException or IOException or UnauthorizedAccessException)
            {
                _itemsWindow.ShowReply($"The notes folder wasn't moved. {PlainProblem.Report(exception)} Try again, or pick another folder.");
            }
        });
        _later.Add(_noteSync.Start);

        _itemsWindow.DataChanged += RefreshStatus;
        _captures.Changed += () => Dispatcher.BeginInvoke(RefreshStatus);
        _captures.Sorted += outcome => Dispatcher.BeginInvoke(() => ShowOutcome(outcome));

        // The window says only that sorting failed. Why goes here, once for each new reason, until a sort works again.
        _captures.Failed += LogSortFailure;
        _captures.Sorted += _ => _loggedSortFailure = null;
        _itemsWindow.RetrySorting = SortPending;
        _itemsWindow.BreakDown = OnBreakDown;

        // A trial run starts none of this, since its data folder is often a copy of the installed one's.
        // A feed can also be set up later on the Settings page, so the hourly sync runs either way and does nothing
        // until there is one. Once it runs, a newly saved link is read straight away.
        if (Trial.StartsConnections)
        {
            _calendarTimer = new DispatcherTimer { Interval = WaypointWorker.CalendarSyncInterval };
            _calendarTimer.Tick += (_, _) => _ = _worker.SyncCalendarAsync();
            _later.Add(() =>
            {
                _worker.SyncsCalendar = true;
                _calendarTimer.Start();
                _ = _worker.SyncCalendarAsync();
            });
        }

        // Discord can also be set up later on the Settings page, so its poll timer runs either way and does
        // nothing until it's connected.
        _discordTimer = new DispatcherTimer { Interval = WaypointWorker.DiscordPollInterval };
        // Off the window thread, since the pinned views and the forum posts it brings up to date read the database.
        _discordTimer.Tick += (_, _) => _ = System.Threading.Tasks.Task.Run(() => _worker.PollDiscordAsync());
        if (Trial.StartsConnections)
        {
            // Only one copy uses the bot. If another PC is already using it, this PC sends nothing
            // and says so, and takes over only if that copy stops.
            _claimTimer = new DispatcherTimer { Interval = DiscordClaim.CheckEvery };
            _claimTimer.Tick += (_, _) => _ = _worker.CheckDiscordClaimAsync();
            _later.Add(() =>
            {
                _worker.StartDiscord();
                _discordTimer.Start();
                _claimTimer.Start();
            });
        }

        // Email, for noticing replies, can also be set up later on the Settings page, so its timer runs either way and does nothing until then.
        if (Trial.StartsConnections)
        {
            _emailTimer = new DispatcherTimer { Interval = WaypointWorker.EmailPollInterval };
            _emailTimer.Tick += (_, _) => _ = _worker.PollEmailAsync();
            _later.Add(() =>
            {
                _emailTimer.Start();
                _ = _worker.PollEmailAsync();
            });
        }

        if (Trial.StartsConnections && _worker.Outlook is not null)
        {
            // "Check my email" in Ask reads it now instead of waiting for the timer.
            _captures.CheckEmail = _ => System.Threading.Tasks.TaskExtensions.Unwrap(Dispatcher.InvokeAsync(_worker.CheckEmailNowAsync).Task);
        }

        // Bank sync keeps its certificate, key, and tokens on this PC, encrypted to the Windows user, and talks to
        // Teller from here. It syncs when Waypoint opens and every few hours after, off the window's thread. A trial
        // run sets it up but doesn't sync on its own.
        var bank = new Waypoint.Core.Budget.Teller.TellerSync(
            _database, new ProtectedTokenStore(Path.Combine(dataDirectory, Waypoint.Core.Budget.Teller.TellerSecrets.FileName)), log: LogError);
        bank.Changed += () => Dispatcher.BeginInvoke(RefreshStatus);

        // A scheduled transfer bank sync sees leave checking says so, as the brokerage's deposit email used to.
        bank.TransferConfirmed += status =>
        {
            var (title, text) = Waypoint.Core.Budget.TransferCheck.Alert(status);
            _ = _worker.NotifyAsync(title, text, CardTone.Money, canWait: true);
        };
        _bank = bank;
        if (Trial.StartsConnections)
        {
            _bankTimer = new DispatcherTimer { Interval = Waypoint.Core.Budget.Teller.TellerSync.Interval };
            _bankTimer.Tick += (_, _) => _ = System.Threading.Tasks.Task.Run(() => bank.SyncAsync());
            _later.Add(() =>
            {
                _bankTimer.Start();
                _ = System.Threading.Tasks.Task.Run(() => bank.SyncAsync());
            });
        }

        _itemsWindow.ConnectSettings(
            new LocalSettingsData(_database, _worker),
            _bedtimeSchedule,
            fileBedtime,
            () => Trial.Describe(WithBankSync(_worker.DescribeConnections())));
        _itemsWindow.ConnectBankSync(_bank);
        _itemsWindow.ConnectAi(AiSetupFor(dataDirectory));

        // AI apps reach this copy through waypoint-mcp.exe, only while Settings lets them.
        StartAiApps();

        // Sync with a phone listens only once one is paired, and never in a trial run.
        StartPhoneSync(dataDirectory);

        _zoneWatch = new ZoneWatch(() => Dispatcher.BeginInvoke(() => Guarded(RefreshStatus)));
        _statusTimer = new DispatcherTimer { Interval = StatusRefreshInterval };
        _statusTimer.Tick += (_, _) =>
        {
            Guarded(_zoneWatch.Check);

            // Here rather than with the alerts, so what was typed is tried again even while another PC sends those.
            Guarded(_worker.RetryCaptures);
            RefreshStatus();
        };
        _statusTimer.Start();

        if (Trial.StartsAlerts)
        {
            _alertTimer = new DispatcherTimer { Interval = WaypointWorker.AlertCheckInterval };
            _alertTimer.Tick += (_, _) =>
            {
                // Separately, so a problem in one can't stop the alerts after it. The checks and the daily backup
                // run off the window thread, and the cards they show come back to it. The recording offer opens a
                // window, so it stays here.
                _ = _worker.StartAlertRound();
                if (Trial.OffersRecording)
                {
                    Guarded(CheckRecordOffer);
                }
            };

            // Added after Discord's start, so at sign-in, when both wait a minute, no round runs before Discord has been
            // asked for. One that did would show the morning briefing here, cut short, and count it as sent.
            _later.Add(_alertTimer.Start);
        }

        _tray = CreateTray();
        RegisterAskKey();
        RefreshStatus();
        var showListThread = new Thread(() =>
        {
            while (_showList.WaitOne())
            {
                Dispatcher.BeginInvoke(() =>
                {
                    if (!_restoring)
                    {
                        _itemsWindow.ShowLastPage();
                    }
                });
            }
        })
        { IsBackground = true };
        showListThread.Start();

        // install.ps1 sets this to close the app the usual way, saving drafts and finishing a recording, before it
        // switches versions. Only the copy that holds this name's single-instance lock listens for it.
        _exitRequest = new EventWaitHandle(false, EventResetMode.AutoReset, $"{instance}.Exit");

        // Set once closing starts, and left set until this copy has gone, so install.ps1 knows a slow close is still
        // saving and waits for it instead of stopping it. Cleared here in case a copy before this one left it set.
        _closing = new EventWaitHandle(false, EventResetMode.ManualReset, $"{instance}.Closing");
        _closing.Reset();
        ThreadPool.RegisterWaitForSingleObject(
            _exitRequest, (_, _) => Dispatcher.BeginInvoke(RequestExit), null, Timeout.Infinite, executeOnlyOnce: true);

        _later.Add(SortPending);

        StartLater(e.Args.Contains(StartupSetting.AtLoginArgument));
        // Only the installed copy keeps the sign-in entry, so a copy on its own data folder, trial or not, never
        // points it at itself. Refresh also leaves it alone for a copy run from outside the install folder, such as
        // dotnet run on the real data.
        if (ChosenDataDirectory is null)
        {
            StartupSetting.Refresh();
        }

        _started = true;

        // A recording cut off by a crash or power cut is fixed and offered once things have settled.
        Dispatcher.BeginInvoke(() => Guarded(() => _recorder?.OfferUnfinished()), DispatcherPriority.ApplicationIdle);

        // Started again after a restore, it says how that went.
        if (afterRestore is not null)
        {
            Dispatcher.BeginInvoke(() => NoteConfirmWindow.Tell(null, RestoreTitle, afterRestore), DispatcherPriority.ApplicationIdle);
        }

        if (putBackSaid is not null)
        {
            Dispatcher.BeginInvoke(() => NoteConfirmWindow.Tell(null, RestoreTitle, putBackSaid), DispatcherPriority.ApplicationIdle);
        }
    }

    /// <summary>
    /// Opens the database, first finishing a backup being put back that was cut off. When it can't be opened, a window
    /// says so and offers the newest good backup, as the tray menu isn't there yet. Null when the person closes Waypoint.
    /// </summary>
    private static WaypointDatabase? OpenDatabase(string path, out string? said)
    {
        said = null;
        while (true)
        {
            try
            {
                if (WaypointDatabase.FinishPutBack(path) is { } finished)
                {
                    said = DatabaseProblemWindow.SaidOf(null, finished);
                }

                return new WaypointDatabase(path);
            }
            catch (Exception exception) when (exception is not OutOfMemoryException)
            {
                LogError(exception);
                var window = new DatabaseProblemWindow(path, Waypoint.Core.Data.OpenProblem.From(exception));
                window.ShowDialog();
                if (!window.Again)
                {
                    return null;
                }

                said = window.Said ?? said;
            }
        }
    }

    private void StartLater(bool atLogin)
    {
        void Run()
        {
            foreach (var start in _later)
            {
                Guarded(start);
            }

            _later.Clear();
        }

        if (!atLogin)
        {
            Run();
            return;
        }

        var wait = new DispatcherTimer { Interval = LoginSettle };
        wait.Tick += (_, _) =>
        {
            wait.Stop();
            Run();
        };
        wait.Start();
    }

    /// <summary>The optional card at class start. Off unless turned on in Settings, and it only asks.</summary>
    private void CheckRecordOffer()
    {
        var turnedOn = Waypoint.Core.Recording.ClassStartOffer.IsOn(_database.GetPreference(Waypoint.Core.Recording.ClassStartOffer.Preference));
        if (_recorder is not { } recorder || _recordOffer?.Check(DateTime.Now, turnedOn, recorder.IsRecording) is not { } current)
        {
            return;
        }

        new RecordOfferWindow(current.Meeting.Course, recorder.StartFromCard).Show();
    }

    /// <summary>
    /// The folder chosen in Settings, or Documents\Waypoint Notes. A trial run always keeps its notes inside its data
    /// folder, even when its copied database names the real folder, so a rehearsal never touches the real notes. A data
    /// folder set without a trial run keeps its notes inside it unless a folder was chosen.
    /// </summary>
    private string NotesFolder(string dataDirectory) =>
        IsTrialRun ? Path.Combine(dataDirectory, "Notes")
        : _database.GetPreference(NotesFolderKey) is { Length: > 0 } chosen && Path.IsPathFullyQualified(chosen) ? chosen
        : ChosenDataDirectory is not null ? Path.Combine(dataDirectory, "Notes")
        : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments), "Waypoint Notes");

    /// <summary>The data folder set with WAYPOINT_DATA_DIR, or null for the usual one.</summary>
    private static string? ChosenDataDirectory =>
        Environment.GetEnvironmentVariable("WAYPOINT_DATA_DIR") is { Length: > 0 } directory ? directory : null;

    /// <summary>
    /// WAYPOINT_TRIAL=1 with a data folder of its own: a rehearsal beside the installed copy. It keeps its notes in its
    /// folder, leaves the sign-in entry alone, and starts no alerts or connections.
    /// </summary>
    private static readonly TrialRun Trial = TrialRun.From(ChosenDataDirectory, Environment.GetEnvironmentVariable);

    private static bool IsTrialRun => Trial.Active;

    /// <summary>The worker's connections, with bank sync's line after them when it's set up here.</summary>
    private IReadOnlyList<ConnectionStatus> WithBankSync(IReadOnlyList<ConnectionStatus> connections) =>
        _bank is { } bank ? [.. connections, new ConnectionStatus("Bank sync", bank.Describe())] : connections;

    private async System.Threading.Tasks.Task ConnectEmailAsync()
    {
        if (_worker.Outlook is not { } outlook)
        {
            _itemsWindow.ShowReply(EmailNotSetUp);
            _itemsWindow.ShowList();
            return;
        }

        try
        {
            var code = await outlook.BeginSignInAsync();
            _itemsWindow.ShowReply($"Enter code {code.UserCode} on the Microsoft page that just opened, then sign in to the mailbox.");
            _itemsWindow.ShowList();
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(code.VerificationUri) { UseShellExecute = true });

            var connected = await outlook.FinishSignInAsync(code);
            _itemsWindow.ShowReply(connected ? "Email connected." : "That sign-in didn't finish. Try Connect email again.");
            _ = _worker.PollEmailAsync();
        }
        catch (Waypoint.Core.Email.EmailSignInException refused)
        {
            // Microsoft turned the app down, so trying again changes nothing: say what it said.
            _itemsWindow.ShowReply($"Couldn't connect email. {refused.Message}");
            _itemsWindow.ShowList();
        }
        catch (Exception exception) when (exception is HttpRequestException or JsonException or KeyNotFoundException or System.ComponentModel.Win32Exception)
        {
            _itemsWindow.ShowReply($"Couldn't connect email. {PlainProblem.Report(exception)} Try Connect email again in a moment.");
        }
    }

    private const string EmailNotSetUp = "Email isn't set up yet. Add its app ID on the Settings page first.";

    /// <summary>Follows a typed theme change, and leaves the brushes alone otherwise.</summary>
    private void ApplyTheme()
    {
        var palette = _database.GetTheme();

        if (palette != _palette)
        {
            _palette = palette;

            // The old look fades away over the new one in the main window, rather than every colour snapping.
            Motion.Crossfade(_itemsWindow?.Content as FrameworkElement, () => ThemeBrushes.Apply(Resources, palette));
            WindowStyling.Restyle(palette.Page.Dark);

            // The tray menu is Windows Forms, so it can't use the brushes and gets new colors instead.
            if (_tray?.ContextMenuStrip is { } menu)
            {
                PaintTrayMenu(menu, palette);
            }
        }
    }

    private static void PaintTrayMenu(Forms.ContextMenuStrip menu, ThemePalette palette)
    {
        var colors = new TrayMenuColors(palette);
        menu.Renderer = new Forms.ToolStripProfessionalRenderer(colors);
        menu.BackColor = colors.Background;
        menu.ForeColor = colors.Text;
    }

    private void RefreshStatus()
    {
        if (_tray is null)
        {
            return;
        }

        var pending = _database.GetPendingCaptures().Count;
        var status = SortStatus.TrayTip(pending, _captures.LastError is not null) ?? TrayIdle;
        var notice = _worker.DiscordRunsOn is { } elsewhere ? $"Discord is running on {elsewhere}, so this PC sends no reminders or alerts." : null;
        if (_worker.DiscordRunsOn is { } host && status == TrayIdle)
        {
            status = $"Waypoint: Discord is running on {host}";
        }

        if (_recorder is { IsRecording: true } recorder)
        {
            status = recorder.TrayText;
        }

        _tray.Text = Trial.TrayTip(status, MaxTrayTextLength);
        ApplyTheme();

        // "Make the text bigger" typed in Ask saves the size, and this shows it. It does nothing when the size is the same.
        TextScaling.Apply(_database.GetTextSize());
        LogOnce("Calendar", _worker.Calendar?.LastError);
        LogOnce("Assignment reminders", _worker.Nudges?.LastError);
        LogOnce("Discord or email", _worker.Discord?.LastError ?? _worker.Outlook?.LastError);
        _itemsWindow.Refresh(
            pending,
            _captures.LastError,
            _worker.Calendar?.LastError,
            _worker.Nudges?.LastError,
            _worker.Discord?.LastError ?? _worker.Outlook?.LastError,
            _schedule?.GetNextShown(DateTime.Now),
            _bedtimeSchedule is { } bedtime ? BedtimeRoutine.GetStatus(_database, bedtime, DateTime.Now) : null,
            notice,
            _captures.LastProblem);
    }

    /// <summary>
    /// Settings, AI on this PC. Its keys are kept with DPAPI for this Windows user, in the same files the worker's
    /// runners read, so a key saved here is used by the next call without a restart.
    /// </summary>
    private Waypoint.Core.Ai.AiSetup AiSetupFor(string dataDirectory)
    {
        var keys = new Waypoint.Core.Ai.AiKeys(path => new ProtectedTokenStore(path), dataDirectory);
        var setup = new Waypoint.Core.Ai.AiSetup(_database, keys, new Waypoint.Core.Ai.AiRunners(dataDirectory, keys, preferences: _database));

        // What waited for a key or a provider is sorted as soon as there's one, not at the next try.
        setup.Changed += SortPending;
        return setup;
    }
}
