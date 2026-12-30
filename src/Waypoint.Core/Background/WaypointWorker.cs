using Waypoint.Core.Ai;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Email;
using Waypoint.Core.Files;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Background;

/// <summary>
/// What the worker is built from. Tests swap the clock, the web client, and the sorter. TextRecognizer reads
/// pictures and scanned pages in files sent from Discord, and ReadFile, when given, replaces the reading altogether.
/// Runner, when given, turns on the check that only one copy uses the bot at a time (see <see cref="DiscordClaim"/>),
/// with HostName as this machine's name in it. Voice turns voice notes sent from the phone into text; without one,
/// they're kept unread.
/// </summary>
public sealed record WorkerParts(
    Func<string, ITokenStore> TokenStore,
    Func<DateTime>? Clock = null,
    Func<HttpClient>? Http = null,
    ICaptureSorter? CaptureSorter = null,
    INudgePlanner? NudgePlanner = null,
    Func<string, FileText>? ReadFile = null,
    bool ConnectGateway = true,
    ITextRecognizer? TextRecognizer = null,
    DiscordRunner? Runner = null,
    string? HostName = null,
    IUserIdle? Idle = null,
    Transcription.IVoiceTranscriber? Voice = null,
    Func<bool>? MonthFirstRegion = null);

/// <summary>
/// Reminders, class alerts, the wind-down, briefings, Discord, the calendar feed, alert email, and backups.
/// It knows nothing about windows or timers, so the PC app calls the Check and Poll methods on its own schedule
/// and shows what <see cref="IWorkerHost"/> is asked to.
/// </summary>
public sealed partial class WaypointWorker
{
    public const int DefaultSnoozeMinutes = 15;

    public static readonly TimeSpan CalendarSyncInterval = TimeSpan.FromHours(1);
    public static readonly TimeSpan AlertCheckInterval = TimeSpan.FromSeconds(15);
    public static readonly TimeSpan DiscordPollInterval = TimeSpan.FromSeconds(30);

    // While the live connection carries messages, polling is only a catch-up, so it can be rare.
    public static readonly TimeSpan DiscordLivePollInterval = TimeSpan.FromMinutes(5);
    public static readonly TimeSpan EmailPollInterval = TimeSpan.FromMinutes(5);

    private const string LastBriefingKey = "last_briefing";
    private const string LastLeaveAlertKey = "last_leave_alert";
    private const int ReviewLinesInReset = 2;
    private const string LastWeeklyResetKey = "last_weekly_reset";

    private static readonly TimeOnly DefaultBriefingTime = new(7, 30);
    private static readonly TimeOnly BriefingCutoff = new(14, 0);
    private static readonly TimeOnly DefaultWeeklyResetTime = new(18, 0);
    private static readonly TimeOnly WeeklyResetCutoff = new(12, 0);

    private readonly WaypointDatabase _database;
    private readonly WaypointSettings _settings;
    private readonly string _dataDirectory;
    private readonly IWorkerHost _host;
    private readonly Action<Exception> _logError;
    private readonly Func<DateTime> _clock;

    /// <summary>Whether this PC's region writes the month first in a date, for a bank file whose dates read both ways.</summary>
    private readonly Func<bool> _monthFirstRegion;
    private readonly ClassAlertTracker? _classAlerts;
    private readonly BedtimeReminders _bedtime;
    private readonly LateCheckIns _lateCheckIns;
    private readonly TimeOnly _briefingTime;
    private readonly TimeOnly _weeklyResetTime;
    private readonly Func<HttpClient> _http;
    private readonly INudgePlanner _nudgePlanner;

    // Attachments are downloaded with a client that doesn't follow redirects, so each hop is checked first.
    private readonly Func<HttpClient?> _downloads;
    private readonly Func<HttpClient> _calendarHttp;
    private readonly Func<string, FileText> _readFile;
    private readonly DiscordSettings? _fileDiscord;
    private readonly ITokenStore _discordToken;
    private readonly string? _fileTokenNotice;
    private readonly OutlookSettings? _fileOutlook;
    private readonly ITokenStore _outlookToken;
    private readonly Func<HttpClient> _outlookHttp;
    private readonly bool _connectGateway;
    private DiscordGateway? _gateway;
    private CancellationTokenSource? _discordStop;
    private Task _gatewayRun = Task.CompletedTask;

    // Only one copy uses the bot at a time. The host asked for Discord, and the claim says whether it may connect.
    private readonly DiscordRunner? _runner;
    private readonly string _hostName;
    private DiscordClaim? _claim;
    private volatile bool _discordWanted;
    private volatile bool _claimKnown;

    // Discord captures waiting for their answer, so it can reply under the message they came from.
    private readonly System.Collections.Concurrent.ConcurrentDictionary<long, DiscordReplyTo> _discordReplies = new();

    // Shared with Discord's button presses and with sends finishing in the background, so both sets are locked.
    private readonly HashSet<(ItemSource Source, long Id)> _activeReminders = [];
    private readonly HashSet<string> _leaveAlertsSent = [];
    private DateOnly? _backupCheckedOn;
    private DateTime? _backupFailedAt;
    private bool _backupProblemSaid;

    public WaypointWorker(WaypointDatabase database, WaypointSettings settings, string dataDirectory, IWorkerHost host, Action<Exception> logError, WorkerParts parts)
    {
        _database = database;
        _settings = settings;
        _dataDirectory = dataDirectory;
        _host = host;
        _logError = logError;
        _clock = parts.Clock ?? (() => DateTime.Now);
        _monthFirstRegion = parts.MonthFirstRegion ?? (() => true);
        var http = parts.Http ?? (() => new HttpClient());
        _http = http;
        _calendarHttp = parts.Http ?? CalendarLinkFetcher.CreateClient;
        _downloads = parts.Http is null ? () => new HttpClient(new SocketsHttpHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromMinutes(2) } : () => null;
        _readFile = parts.ReadFile ?? (path => TextRecognition.ReadFile(path, parts.TextRecognizer));
        _connectGateway = parts.ConnectGateway;
        _runner = parts.Runner;
        _hostName = parts.HostName ?? Environment.MachineName;
        _voice = parts.Voice;

        // The regular schedule is the only source once the classes of settings.json and the Settings page move into it,
        // the first time this version starts. Saving there, or the phone's changes, change this one in place.
        // A file that couldn't be read holds classes this can't see, so the move waits for a start that can read it.
        FileSchedule = settings.Schedule;
        if (!settings.CouldNotBeRead)
        {
            database.ImportClasses(FileSchedule, _clock());
        }

        Schedule = RegularSchedule.ToSchedule(database.GetRegularSchedule(), FileSchedule);

        // An entry that a calendar link also has counts once, as the calendar has it that day (plan 2.5).
        // Its events are read once and kept until the database says a calendar or an event changed.
        Schedule.Calendar = database.GetCalendarSlots;
        Schedule.CalendarStamp = database.CalendarChangeStamp;
        _briefingTime = settings.BriefingTime ?? DefaultBriefingTime;
        _weeklyResetTime = settings.WeeklyResetTime ?? DefaultWeeklyResetTime;
        database.DefaultCommuteMinutes = settings.WorkCommuteMinutes ?? WorkShift.DefaultCommuteMinutes;
        database.ScheduleCourses = ScheduleCourseNames(Schedule);

        // Always on, since typed work hours can set a morning with no class schedule at all.
        // The Settings page's bedtime choices live in preferences and sit on top of settings.json, which is never rewritten.
        FileBedtime = settings.Bedtime ?? new BedtimeSettings();
        if (!settings.CouldNotBeRead)
        {
            database.UpgradeWindDownSteps(FileBedtime);
            Sync.SyncSettingsCopy.CopyIfWaiting(database, FileBedtime);
            Sync.SyncSettingsCopy.CopyRemindersOff(database, FileBedtime);
        }

        BedtimeSchedule = new BedtimeSchedule(database.GetBedtime(FileBedtime), Schedule, database.GetFirstShift, database.GetFirstCalendarCommitment);

        // AI is off on a new install. One from before AI was optional is switched to the Claude plan once, as it was.
        AiSwitchOn.RunOnce(database);
        Ai = new AiGate(database, new AiRunners(dataDirectory, new AiKeys(parts.TokenStore, dataDirectory), parts.Http, database), _clock);
        var sorter = new AiSorter(Ai);
        Captures = new CaptureService(database, parts.CaptureSorter ?? sorter, Schedule, BedtimeSchedule, _clock);
        Views = new PinnedViews(database);
        Captures.Changed += () => _viewsDirty = true;
        Captures.Sorted += OnSortedForCard;
        _bedtime = new BedtimeReminders(BedtimeSchedule, database);
        UserIdle = parts.Idle;
        _lateCheckIns = new LateCheckIns(BedtimeSchedule, database, parts.Idle);

        // settings.json's calendar link is taken in once as a calendar, and links added in Settings are read straight away.
        _nudgePlanner = parts.NudgePlanner ?? sorter;
        StartCalendar();

        // Discord comes from settings.json and the Settings page together. It connects when the host calls StartDiscord.
        _fileDiscord = settings.Discord;
        _discordToken = parts.TokenStore(Path.Combine(dataDirectory, DiscordSetup.TokenFile));
        _fileTokenNotice = DiscordSetup.TakeInFileToken(_fileDiscord, _discordToken, logError);
        DiscordSettings = DiscordSetup.Combine(_fileDiscord, _discordToken.Load(), database);

        // Alert email comes from settings.json and the Settings page together, so it can be set up later too.
        _fileOutlook = settings.Outlook;
        _outlookToken = parts.TokenStore(Path.Combine(dataDirectory, "outlook.token"));
        _outlookHttp = http;
        if (OutlookSetup.Combine(_fileOutlook, database) is { } outlook)
        {
            Outlook = new OutlookMail(http(), database, outlook, _outlookToken);

            // "Check my email" in Ask reads it now instead of waiting for the timer. A host with a UI thread may replace this.
            Captures.CheckEmail = _ => CheckEmailNowAsync();
        }

        _classAlerts = new ClassAlertTracker(Schedule, database.GetCalendarLeaves);
    }

    /// <summary>The classes in use, changed in place when the Settings page saves them, so nothing needs a restart.</summary>
    public ClassSchedule Schedule { get; }

    /// <summary>The class schedule in settings.json, which the Settings page's classes sit on top of.</summary>
    public ClassSchedule? FileSchedule { get; }

    public BedtimeSettings FileBedtime { get; }

    /// <summary>settings.json couldn't be read, so what came from it here is only the defaults and isn't to be stored.</summary>
    public bool SettingsCouldNotBeRead => _settings.CouldNotBeRead;

    public BedtimeSchedule BedtimeSchedule { get; }

    public CaptureService Captures { get; }

    /// <summary>Whether each feature may use AI, and the runner to use. Sorting, nudges, notes and study all ask it.</summary>
    public AiGate Ai { get; }


    /// <summary>Set once Discord has been started, and cleared while it reconnects with new settings.</summary>
    public DiscordBridge? Discord { get; private set; }

    /// <summary>What Discord connects with, or null when it isn't set up.</summary>
    public DiscordSettings? DiscordSettings { get; private set; }

    /// <summary>Email, for noticing replies, or null until it has an app ID. Saving one on the Settings page sets it up straight away.</summary>
    public OutlookMail? Outlook { get; private set; }

    /// <summary>What email is set up with, for the Settings page. The app ID isn't a secret.</summary>
    public OutlookSettings? OutlookSettings => OutlookSetup.Combine(_fileOutlook, _database);

    /// <summary>
    /// Saves email's app ID from the Settings page and uses it straight away, so replies are noticed without a
    /// restart once it's signed in. A blank one falls back to settings.json.
    /// </summary>
    public string SaveAlertEmail(string? clientId)
    {
        if (OutlookSetup.Save(_database, clientId) is { } problem)
        {
            return problem;
        }

        if (OutlookSetup.Combine(_fileOutlook, _database) is not { } outlook)
        {
            Outlook = null;
            return "Saved. Email needs an app ID before it can sign in.";
        }

        Outlook = new OutlookMail(_outlookHttp(), _database, outlook, _outlookToken);
        Captures.CheckEmail ??= _ => CheckEmailNowAsync();
        return Outlook.IsConnected
            ? "Saved. Replies are noticed every few minutes."
            : "Saved. Choose Connect email in the tray menu to sign in.";
    }

    /// <summary>
    /// Runs every check. Each is separate, so a problem in one can't stop the alerts after it.
    /// </summary>
    public void CheckAlerts()
    {
        // Another copy sends the alerts, or Discord is still connecting here, so this one only keeps its own backups.
        // Anything due stays due and goes to Discord on a later round.
        if (DiscordRunsOn is not null || WaitingForDiscord)
        {
            Guarded(CheckBackup);
            return;
        }

        Guarded(CheckClassAlert);
        Guarded(() => _database.MoveOnPastDoses(_clock()));
        Guarded(CheckReminders);
        Guarded(CheckDoseAsks);
        Guarded(CheckBedtime);
        Guarded(CheckLateNight);
        Guarded(CheckWaitList);
        Guarded(CheckBriefing);
        Guarded(CheckPayCalendar);
        Guarded(CheckWeeklyReset);
        Guarded(CheckSessionPrompt);
        Guarded(CheckUnanswered);
        Guarded(CheckBackup);
    }

    /// <summary>
    /// Tries captures that couldn't be sorted again, when they're due. The host calls it about once a minute, and it does
    /// nothing in between. The answers go out as usual, so one from Discord is still answered there. It runs in the
    /// background, since what the sorter is shown is read from everything kept, and the host calls this on its window thread.
    /// </summary>
    public void RetryCaptures()
    {
        if (Captures.RetryDue)
        {
            _ = Tracked(() => Task.Run(() => Captures.RetryIfDueAsync(_workStop.Token)));
        }
    }

    private readonly Lock _alertRoundGate = new();
    private Task _alertRound = Task.CompletedTask;

    /// <summary>
    /// Starts a round of <see cref="CheckAlerts"/> on a background thread, for a host that would otherwise run it on
    /// its window thread, where the database work and the daily backup would hold up the window. What the round shows
    /// goes through <see cref="IWorkerHost"/>, which puts it back on the window thread. A round still running when the
    /// next is due is left to finish and no second one starts, since anything still due is found on the next round.
    /// Returns the round now running.
    /// </summary>
    public Task StartAlertRound()
    {
        lock (_alertRoundGate)
        {
            if (_alertRound.IsCompleted)
            {
                // Its own thread, not the pool's: a round blocks on the database and the backup, and a pool busy with
                // other blocked work is slow to add a thread, which can leave a round waiting a long time to start.
                _alertRound = Task.Factory.StartNew(() => Guarded(CheckAlerts), CancellationToken.None, TaskCreationOptions.LongRunning, TaskScheduler.Default);
            }

            return _alertRound;
        }
    }

    /// <summary>
    /// The round started by <see cref="StartAlertRound"/> that's still running, or a finished task when none is, so a
    /// restore or closing down can wait for it after stopping the timer that starts them.
    /// </summary>
    public Task AlertRoundInFlight()
    {
        lock (_alertRoundGate)
        {
            return _alertRound;
        }
    }

    /// <summary>
    /// Reads each calendar link that's due, so the hourly timer can run whether or not there are any. After failures
    /// in a row a calendar waits longer between reads. Calendars removed a month ago go for good here.
    /// </summary>
    public Task SyncCalendarAsync(CancellationToken cancellationToken = default) => Tracked(async () =>
    {
        _database.PurgeRemovedCalendars(_clock());
        using var stop = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, _workStop.Token);
        await Calendar.SyncDueAsync(stop.Token);
    });

    /// <summary>What a connection's status says before the error's own text, which the phone leaves out.</summary>
    private const string LastTryFailed = " The last try didn't work:";

    /// <summary>Status only, for the Settings page. Tokens and feed links are never shown.</summary>
    public IReadOnlyList<ConnectionStatus> DescribeConnections()
    {
        static string Problem(string? error) => error is null ? "" : $"{LastTryFailed} {error}";

        var discord = DescribeDiscord(Problem);
        var links = _database.GetCalendars().Count(found => found.HasLink);
        var calendar = links == 0
            ? "Not set up. Add a link under Settings, Schedule."
            : $"{(links == 1 ? "1 calendar link" : $"{links} calendar links")}, each read every hour.{Problem(Calendar.LastError)}";
        var email = Outlook is not { } outlook
            ? "Not set up. Add its app ID below."
            : outlook.IsConnected
                ? $"Connected. Replies from people you're waiting on are noticed every few minutes.{Problem(outlook.LastError)}"
                : outlook.NeedsSignIn
                    ? "Signed out. Microsoft ended the sign-in, so use Connect email in the tray menu to sign in again."
                    : "Set up, but not signed in yet. Use Connect email in the tray menu.";

        return
        [
            new ConnectionStatus("Discord", discord),
            new ConnectionStatus("Calendars", calendar),
            new ConnectionStatus("Email", email, CanDisconnect: Outlook?.HasSignIn == true),
        ];
    }

    private string DescribeDiscord(Func<string?, string> problem)
    {
        if (DiscordRunsOn is { } other)
        {
            return $"Running on {other}, so this copy sends no alerts and reads nothing from Discord. If that one stops for a few minutes, this one takes over.";
        }

        if (Discord is not { } bridge)
        {
            return DiscordSettings is null
                ? "Not set up. Fill it in below."
                : "Set up, but not connected yet. It connects within a minute or two of Waypoint starting.";
        }

        var problems = problem(_gateway?.LastError ?? bridge.LastError) + (bridge.PinProblem is { } pin ? $" {pin}" : "")
            + (bridge.ViewProblem is { } view ? $" {view}" : "") + (bridge.ThreadProblem is { } thread ? $" {thread}" : "")
            + (ForumNotice is { } forum ? $" {forum}" : "") + (ClaimProblem is { } claim ? $" {claim}" : "");
        return _gateway switch
        {
            { IsConnected: true, HasMessages: true } => $"Connected. Alerts go to Discord, and messages sent there arrive right away.{problems}",
            { IsConnected: true } => "Connected, but Message Content Intent is off for the bot in the Discord developer portal, so captures can't be read. Buttons and commands still work.",
            _ => $"Not connected right now. Alerts still try Discord first, then show on this PC.{problems}",
        };
    }

    private void Guarded(Action check)
    {
        try
        {
            check();
        }
        catch (Exception exception)
        {
            _logError(exception);
        }
    }

}

/// <summary>
/// Where a Discord capture's answer goes, and whether it was already told sorting is waiting. Heard is a voice
/// note's words, shown with the answer.
/// </summary>
internal sealed record DiscordReplyTo(string MessageId, bool ToldWaiting = false, string? Heard = null);
