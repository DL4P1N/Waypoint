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
using Waypoint.Core.Background;
using Waypoint.Core.Budget;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.App;

/// <summary>
/// Work hours, the regular schedule, bedtime, theme, and what's connected. Every change goes through the same database methods
/// as typing it, so nothing here calls the sorter. Bedtime values are kept in preferences, laid over settings.json, and
/// the regular schedule in its own table.
/// </summary>
public partial class SettingsView : UserControl
{
    private static readonly DayOfWeek[] Week =
        [DayOfWeek.Monday, DayOfWeek.Tuesday, DayOfWeek.Wednesday, DayOfWeek.Thursday, DayOfWeek.Friday, DayOfWeek.Saturday, DayOfWeek.Sunday];

    private const string DiscordName = "Discord";
    private const string NotSetUp = "Not set up.";
    private const string SectionKey = "settings_section";

    /// <summary>
    /// The column's entries, Look first since it's what's changed most, with words a search should find each by.
    /// Searching opens the first section that has the word, rather than hiding entries.
    /// </summary>
    public static readonly IReadOnlyList<SettingsSection> Sections =
    [
        new("look", "Look", "theme color colour accent gray grey blue amber teal mono dark see-through blur transparent solid text size font letters bigger larger smaller zoom"),
        new("work", "Work", "work hours shifts shift day off commute remote home from home hourly pay rate paycheck take-home share tax withholding payday period"),
        new("classes", "Schedule", "schedule calendar calendars link links ics webcal google outlook icloud canvas feed class classes course courses term semester days start end time place room travel leave regular weekly practice shift appointment event usually reminders check these hidden show again"),
        new("bedtime", "Bedtime", "sleep ready dim wind-down steps name quiet evening routine"),
        new("notes", "Notes and recording", "notes folder obsidian markdown files record recording class lecture"),
        new("ai", "AI", "ai claude model openai gemini ollama lm studio openrouter anthropic api key mcp apps claude desktop claude code chatgpt model context protocol tools snippet"),
        new("discord", "Discord", "bot token user id channel capture alerts budget test message phone"),
        new("connections", "Connections", "email outlook app id replies waiting"),
        new("sync", "Sync", "sync phone pair pairing android pixel qr code typed code remove start over firewall wi-fi network"),
        new("budget", "Budget", "checking minimum cushion target goal bank sync teller link bank card checking savings balance certificate teller.zip application id"),
        new("feedback", "Feedback", "this didn't help didnt feedback notes clear"),
    ];

    private ISettingsData _settings = null!;
    private WaypointDatabase _database = null!;
    private BedtimeSchedule? _bedtime;
    private BedtimeSettings _fileBedtime = new();
    private Func<IReadOnlyList<ConnectionStatus>> _connections = () => [];
    private Action _changed = () => { };
    private Func<string> _notesFolder = () => "";
    private Action<string> _moveNotesFolder = _ => { };
    private DateOnly _pickedShiftDate;
    private bool _shiftDateIsToday = true;

    /// <summary>The time now. Only tests set it.</summary>
    internal Func<DateTime> Now { get; set; } = () => DateTime.Now;

    /// <summary>
    /// The day a one-off shift or day off is for. Left on today, it moves on with the clock, so a page open for days
    /// never saves to an old day. One picked by hand stays put.
    /// </summary>
    private DateOnly ShiftDay => _shiftDateIsToday ? DateOnly.FromDateTime(Now()) : _pickedShiftDate;
    private bool _loading;

    /// <summary>Said by a section's Save when what's typed there was kept over what's saved, since it isn't saved yet.</summary>
    public const string NotSavedYet = "Not saved yet. Press Save to keep what's typed here.";

    private readonly Unsaved _commuteEdits;
    private readonly Unsaved _rateEdits;
    private readonly Unsaved _bedtimeEdits;
    private readonly IReadOnlyList<NumberBox> _numbers;
    private readonly Unsaved _entryEdits;
    private readonly Unsaved _discordEdits;
    private readonly Unsaved _feedEdits;
    private readonly Unsaved _emailEdits;
    private readonly Unsaved _syncNameEdits;

    public SettingsView()
    {
        InitializeComponent();
        Days.ItemsSource = Week.Select(day => day.ToString()).ToList();
        EntryDays.ItemsSource = Week.Select(day => day.ToString()).ToList();
        EntryType.ItemsSource = RegularSchedule.Types.Select(RegularSchedule.TypeName).ToList();
        ShowShiftDate();
        _commuteEdits = new(WorkStatus, () => Commute.Text);
        _rateEdits = new(WorkStatus, () => HourlyRate.Text);
        _numbers =
        [
            new(MoneyNumber.TakeHome, TakeHome, TakeHomeHint, new(WorkStatus, () => TakeHome.Text)),
            new(MoneyNumber.PayLag, PayLag, PayLagHint, new(WorkStatus, () => PayLag.Text)),
            new(MoneyNumber.CheckingMinimum, CheckingMinimum, CheckingMinimumHint, new(BalancesStatus, () => CheckingMinimum.Text)),
            new(MoneyNumber.CushionTarget, CushionTarget, CushionTargetHint, new(BalancesStatus, () => CushionTarget.Text)),
        ];
        _bedtimeEdits = new(BedtimeNote, () => Unsaved.Join(SleepHours.Text, ReadyMinutes.Text, LatestBedtime.Text, RoutineSteps.Text, EveningStepName.Text, WindDownStepName.Text));
        _entryEdits = new(EntryStatus, EntryState);
        _discordEdits = new(DiscordNote, () => Unsaved.Join(
            DiscordOwner.Text, DiscordCapture.Text, DiscordAlerts.Text, DiscordBudget.Text, DiscordNotesForum.Text, DiscordListsForum.Text, DiscordToken.Password));
        _feedEdits = new(CalendarStatus, () => Unsaved.Join(CalendarLink.Text, CalendarRenameRow.Visibility == Visibility.Visible ? CalendarNewName.Text : ""));
        _emailEdits = new(EmailNote, () => Unsaved.Join(EmailClientId.Text));
        _syncNameEdits = new(SyncNote, () => SyncName.Text);

        // After a row's Remove the keyboard goes to the next row's, so Enter held down would remove that one too.
        PreviewKeyDown += (_, e) => e.Handled |= e.Key == Key.Enter && e.IsRepeat && e.OriginalSource is ButtonBase;
        Column.SelectionChanged += entry => ShowSection(entry.Key);
        Column.SearchChanged += OnSearched;
    }

    /// <summary>
    /// This PC's running class schedule. A save here is copied into it, the way bedtime is, so the week view,
    /// recording, and class start offer here use the new classes straight away.
    /// </summary>
    public ClassSchedule? Classes { get; set; }

    private FrameworkElement? SectionPanel(string key) => key switch
    {
        "look" => LookSection,
        "work" => WorkSection,
        "classes" => ClassesSection,
        "bedtime" => BedtimeSection,
        "notes" => NotesSection,
        "ai" => AiSection,
        "discord" => DiscordSection,
        "connections" => ConnectionsSection,
        "budget" => BudgetSection,
        "sync" => SyncSection,
        "feedback" => FeedbackSection,
        _ => null,
    };

    /// <summary>The section open now.</summary>
    public string? SectionShown => Column.SelectedKey;

    /// <summary>Shows one section, as the other pages show one entry. The page scrolls back to its top.</summary>
    public void ShowSection(string key)
    {
        if (Sections.All(section => section.Key != key))
        {
            key = Sections[0].Key;
        }

        if (Column.SelectedKey != key)
        {
            Column.Select(key);
        }

        var before = Sections.Select(section => SectionPanel(section.Key)).FirstOrDefault(panel => panel?.Visibility == Visibility.Visible);
        LookSection.Visibility = Shown("look");
        WorkSection.Visibility = Shown("work");
        ClassesSection.Visibility = Shown("classes");
        BedtimeSection.Visibility = Shown("bedtime");
        NotesSection.Visibility = Shown("notes");
        AiSection.Visibility = Shown("ai");
        DiscordSection.Visibility = Shown("discord");
        ConnectionsSection.Visibility = Shown("connections");
        BudgetSection.Visibility = Shown("budget");
        SyncSection.Visibility = Shown("sync");
        FeedbackSection.Visibility = Shown("feedback");
        Scroll.ScrollToTop();

        // Another section comes in like a page.
        if (SectionPanel(key) is { } shown && before is not null && !ReferenceEquals(before, shown) && IsVisible)
        {
            Motion.PageIn(shown);
        }

        Visibility Shown(string section) => section == key ? Visibility.Visible : Visibility.Collapsed;
    }

    /// <summary>The first section a search's words fit, by its name or what's in it, or null when none does.</summary>
    public static SettingsSection? Find(string search)
    {
        var words = search.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        return words.Length == 0
            ? null
            : Sections.FirstOrDefault(section => words.All(word => $"{section.Label} {section.Words}".Contains(word, StringComparison.OrdinalIgnoreCase)));
    }

    private void OnSearched(string search)
    {
        if (search.Trim().Length == 0)
        {
            Column.ShowProblem(null);
            return;
        }

        if (Find(search) is not { } found)
        {
            Column.ShowProblem("No setting matches that.");
            return;
        }

        Column.ShowProblem(null);
        ShowSection(found.Key);
    }

    /// <param name="settings">Work hours, pay, bedtime, and Discord, all on this PC.</param>
    /// <param name="database">This PC's database, for the theme and recording, which stay on this PC.</param>
    /// <param name="bedtime">This PC's bedtime schedule, kept up to date so the wind-down dims the window on time.</param>
    /// <param name="fileBedtime">The bedtime values from settings.json, which the page's choices sit on top of.</param>
    /// <param name="changed">Runs after anything is saved, so the rest of the window and the theme catch up.</param>
    public void Connect(ISettingsData settings, WaypointDatabase database, BedtimeSchedule? bedtime, BedtimeSettings fileBedtime, Func<IReadOnlyList<ConnectionStatus>> connections, Action changed)
    {
        _settings = settings;
        _database = database;
        _bedtime = bedtime;
        _fileBedtime = fileBedtime;
        _connections = connections;
        _changed = changed;
        Column.Connect(database, SectionKey);
        Column.SetEntries(Sections.Select(section => new ColumnEntry(section.Key, section.Label)).ToList(), force: true);
        ShowSection(Column.SelectedKey ?? Sections[0].Key);
        DiscordWhere.Text = "What's saved here is used on this PC, and the token is kept encrypted to your Windows user.";
    }

    private void LoadDiscord()
    {
        var form = _settings.GetDiscord();
        DiscordTokenNote.Visibility = form.HasToken ? Visibility.Visible : Visibility.Collapsed;
        DiscordNote.Visibility = Visibility.Collapsed;
        if (_discordEdits.Edited)
        {
            return;
        }

        DiscordOwner.Text = form.OwnerUserId ?? "";
        DiscordCapture.Text = form.CaptureChannelId ?? "";
        DiscordAlerts.Text = form.AlertsChannelId ?? "";
        DiscordBudget.Text = form.BudgetChannelId ?? "";
        DiscordNotesForum.Text = form.NotesForumChannelId ?? "";
        DiscordListsForum.Text = form.ListsForumChannelId ?? "";
        DiscordToken.Clear();
        _discordEdits.Filled();
    }

    /// <summary>Saving starts Discord again. The worker does that itself, so the window isn't held up waiting.</summary>
    private async void OnDiscordSaved(object sender, RoutedEventArgs e)
    {
        var form = new DiscordForm(DiscordOwner.Text, DiscordCapture.Text, DiscordAlerts.Text, DiscordBudget.Text, false, DiscordNotesForum.Text, DiscordListsForum.Text);
        var token = DiscordToken.Password;
        var settings = _settings;
        ShowDiscord("Saving...");
        var reply = settings.SaveDiscord(form, token);

        ShowDiscord(reply);
        if (reply.StartsWith("Saved", StringComparison.Ordinal))
        {
            // Cleared only once it's saved. Discord shows a token once, so one that wasn't is still there to save again.
            DiscordToken.Clear();
            _discordEdits.Filled();
        }

        var hasToken = await Work.Read(() => settings.GetDiscord().HasToken);
        DiscordTokenNote.Visibility = hasToken ? Visibility.Visible : Visibility.Collapsed;
        ShowAfterChanges();
    }

    private async void OnDiscordTested(object sender, RoutedEventArgs e)
    {
        using var busy = new BusyButton(DiscordTest);
        ShowDiscord("Sending...");
        try
        {
            ShowDiscord(await _settings.TestDiscordAsync());
        }
        finally
        {
            Refresh();
        }
    }

    private void ShowDiscord(string text) => ShowNote(DiscordNote, text);

    private void LoadAlertEmail()
    {
        var form = _settings.GetAlertEmail();
        EmailNote.Visibility = Visibility.Collapsed;
        if (!_emailEdits.Edited)
        {
            EmailClientId.Text = form.ClientId ?? "";
            _emailEdits.Filled();
        }
    }

    /// <summary>Saved where email is read, on this PC. The app ID isn't a secret.</summary>
    private async void OnAlertEmailSaved(object sender, RoutedEventArgs e)
    {
        var form = new AlertEmailForm(EmailClientId.Text);
        var (ok, reply) = await Change(() => _settings.SaveAlertEmail(form), text => ShowNote(EmailNote, text));
        if (!ok)
        {
            return;
        }

        ShowNote(EmailNote, reply);
        if (reply.StartsWith("Saved", StringComparison.Ordinal))
        {
            _emailEdits.Filled();
        }

        ShowAfterChanges();
    }

    /// <summary>Email is the only connection with this button. What it did is said under Email's own Save.</summary>
    private async void OnEmailDisconnected(object sender, RoutedEventArgs e)
    {
        var button = (Button)sender;
        var hadKeyboard = button.IsKeyboardFocused;
        using (new BusyButton(button))
        {
            ShowNote(EmailNote, await _settings.DisconnectEmailAsync());
        }

        ShowAfterChanges();
        if (hadKeyboard && !button.IsVisible)
        {
            // The button went away with the sign-in.
            EmailClientId.Focus();
        }
    }

    /// <summary>
    /// One section's note at a time: saving or testing in one section replaces what another section last said,
    /// so an old "saved" or problem isn't left on screen next to the new one. An example under a field stays until that
    /// field is saved, since what's typed there still isn't.
    /// </summary>
    private void ShowNote(TextBlock note, string text)
    {
        foreach (var other in new[] { WeeklyStatus, ShiftStatus, WorkStatus, EntryStatus, BedtimeNote, AiNote, AiAppsNote, DiscordNote, CalendarStatus, EmailNote, TellerNote, SyncNote })
        {
            if (!ReferenceEquals(other, note))
            {
                other.Visibility = Visibility.Collapsed;
            }
        }

        Motion.Retext(note, text);
        note.Visibility = text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
        if (text.Length > 0)
        {
            LiveRegion.Announce(note);
        }
    }

    /// <param name="current">Where the notes are kept as .md files right now.</param>
    /// <param name="move">Switches to another folder. Every note is written there.</param>
    public void ConnectNotesFolder(Func<string> current, Action<string> move)
    {
        _notesFolder = current;
        _moveNotesFolder = move;
        NotesFolderPath.Text = current();
    }

    /// <summary>How the page reads and changes its data: straight away on this PC's database.</summary>
    internal PageWork Work { get; set; } = PageWork.Local;

    /// <summary>The lists and status lines again once this page's changes are done.</summary>
    private void ShowAfterChanges() => Work.ShowAfterChanges(nameof(Refresh), Refresh);

    /// <summary>
    /// Fills the page, or only refreshes the lists and status lines if something on the page has the keyboard, so
    /// what's being typed is never replaced.
    /// </summary>
    public void LoadSoon() => Work.Show(Load, () =>
    {
        if (IsKeyboardFocusWithin)
        {
            Refresh();
        }
        else
        {
            Load();
        }
    });

    /// <summary>Only lists and status lines, so a refresh never replaces something being typed.</summary>
    public void Refresh()
    {
        if (_settings is null)
        {
            return;
        }

        var today = DateOnly.FromDateTime(DateTime.Now);
        ShowShiftDate();
        var weekly = _settings.GetWeeklyHours();
        KeptRows.Fill(
            WeeklyRows,
            weekly.Select(hours => new WorkRow($"{hours.Day}  {Hours(hours.Start, hours.End)}", $"Remove {hours.Day}", weekly: hours)).ToList(),
            row => row.Label,
            () => WorkBar.ShownUndo ?? WeeklyStart);
        NoWeekly.Visibility = weekly.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

        var dates = _settings.GetWorkDates(today);
        KeptRows.Fill(
            DateRows,
            dates.Select(date => new WorkRow(
                $"{date.Date.ToString("ddd, MMM d", CultureInfo.InvariantCulture)}  {(date.IsDayOff ? "off" : Hours(date.Start!.Value, date.End!.Value))}",
                $"Remove {date.Date.ToString("MMM d", CultureInfo.InvariantCulture)}",
                dates: dates.Where(other => other.Date == date.Date).ToList())).ToList(),
            row => $"{row.Label} {row.Dates![0].Date:o}",
            () => WorkBar.ShownUndo ?? ShiftDate);
        NoDates.Visibility = dates.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

        Tonight.Text = _settings.DescribeTonight(DateTime.Now);
        var connections = _connections();
        KeptRows.Fill(Connections, ConnectionRows(connections), row => row.ToString());
        DiscordState.Text = connections.FirstOrDefault(connection => connection.Name == DiscordName)?.State ?? NotSetUp;
        NotesFolderPath.Text = _notesFolder();
        ShowTheme();
        ShowFeedback();
        ShowBankSync();
        ShowAiStatus();
        ShowSync();
        ShowCorrections();
    }

    /// <summary>Where This didn't help is kept. The window sets it, to this PC's.</summary>
    public IFeedbackData? FeedbackData { get; set; }

    private void ShowFeedback()
    {
        var entries = FeedbackData?.GetFeedback() ?? [];
        KeptRows.Fill(FeedbackRows, entries.Select(Feedback.Describe).ToList(), line => line);
        NoFeedback.Visibility = entries.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        FeedbackClear.Visibility = entries.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
    }

    /// <summary>
    /// Clears the list, with the usual Undo to put it all back. Clear can't be pressed again until it's done, so what
    /// Undo puts back is what was cleared.
    /// </summary>
    private async void OnFeedbackCleared(object sender, RoutedEventArgs e)
    {
        var feedback = FeedbackData;
        IReadOnlyList<FeedbackEntry> cleared;
        using (new BusyButton(FeedbackClear))
        {
            cleared = await Work.Run(() =>
            {
                var cleared = feedback?.GetFeedback() ?? [];
                feedback?.ClearFeedback();
                return cleared;
            });
        }

        NoFeedback.Text = "Nothing yet.";
        var hadKeyboard = FeedbackClear.IsKeyboardFocused;
        Work.Show(ShowFeedback);
        if (cleared.Count > 0)
        {
            FeedbackBar.Show(cleared.Count == 1 ? "Cleared 1 entry." : $"Cleared {cleared.Count} entries.", () => RestoreFeedback(cleared));
            if (hadKeyboard)
            {
                // Clear all went away with the list.
                FeedbackBar.ShownUndo?.Focus();
            }
        }
    }

    private async void RestoreFeedback(IReadOnlyList<FeedbackEntry> cleared)
    {
        var feedback = FeedbackData;
        await Work.Run(() => feedback?.RestoreFeedback(cleared));

        Work.Show(ShowFeedback);
    }

    /// <summary>
    /// The Connections list, with a Discord line always first, set up or not. Its full status and form are in the
    /// Discord section, so here it's the first sentence and where to find the rest, as short as the other lines.
    /// </summary>
    public static IReadOnlyList<ConnectionStatus> ConnectionRows(IReadOnlyList<ConnectionStatus> connections)
    {
        var state = connections.FirstOrDefault(connection => connection.Name == DiscordName)?.State;
        var end = state?.IndexOf(". ", StringComparison.Ordinal) ?? -1;
        var first = string.IsNullOrEmpty(state) ? NotSetUp : end >= 0 ? state[..(end + 1)] : state;
        return connections
            .Where(connection => connection.Name != DiscordName)
            .Prepend(new ConnectionStatus(DiscordName, $"{first} Details are under Discord."))
            .ToList();
    }

    private void OnNotesFolderOpened(object sender, RoutedEventArgs e)
    {
        var folder = _notesFolder();
        if (System.IO.Directory.Exists(folder))
        {
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo("explorer.exe", $"\"{folder}\"") { UseShellExecute = true });
        }
    }

    /// <summary>The old folder is left as it is, so nothing in it is lost.</summary>
    private void OnNotesFolderChanged(object sender, RoutedEventArgs e)
    {
        var dialog = new Microsoft.Win32.OpenFolderDialog { Title = "Keep notes in this folder", InitialDirectory = _notesFolder() };
        if (FileDialogs.Shared.Show(() => dialog.ShowDialog(Window.GetWindow(this)), false) == true && dialog.FolderName != _notesFolder())
        {
            _moveNotesFolder(dialog.FolderName);
            NotesFolderPath.Text = _notesFolder();
        }
    }

    /// <summary>
    /// Fills the boxes from what's saved, for when the page is opened. A section with something typed and not saved
    /// keeps it, and says by its Save that it isn't saved yet, rather than having it quietly replaced.
    /// </summary>
    public void Load()
    {
        if (_settings is null)
        {
            return;
        }

        var kept = new[] { _commuteEdits, _rateEdits, _bedtimeEdits, _entryEdits, _discordEdits, _feedEdits, _emailEdits, _syncNameEdits }.Concat(_numbers.Select(number => number.Edits)).Where(part => part.Edited).ToList();
        if (_commuteEdits.Edited)
        {
            WorkRemote.IsChecked = _settings.GetCommuteMinutes() == 0;
        }
        else
        {
            ShowCommute();
        }

        if (!_rateEdits.Edited)
        {
            HourlyRate.Text = _settings.GetHourlyRate()?.ToString("0.00", CultureInfo.InvariantCulture) ?? "";
            _rateEdits.Filled();
        }

        var numbers = _settings.GetMoneyNumbers();
        foreach (var number in _numbers.Where(number => !number.Edits.Edited))
        {
            number.Fill(numbers);
        }

        var settings = _settings.GetBedtime();
        var keepBedtime = _bedtimeEdits.Edited;
        if (!keepBedtime)
        {
            SleepHours.Text = settings.SleepHours.ToString(CultureInfo.CurrentCulture);
            ReadyMinutes.Text = settings.ReadyMinutes.ToString(CultureInfo.CurrentCulture);
            LatestBedtime.Text = settings.LatestBedtime is { } latest ? latest.ToString("h:mm tt", CultureInfo.InvariantCulture) : "";
        }

        _loading = true;
        BedtimeRemindersOn.IsChecked = settings.Reminders;
        EveningStepOn.IsChecked = settings.EveningStepMinutes is not null;
        WindDownStepOn.IsChecked = settings.WindDownStepMinutes is not null;
        QuietOn.IsChecked = settings.QuietAfterWrapUp;
        LateCheckInsOn.IsChecked = settings.LateCheckIns;
        _loading = false;
        if (!keepBedtime)
        {
            RoutineSteps.Text = string.Join(Environment.NewLine, settings.RoutineSteps ?? []);
            EveningStepName.Text = settings.EveningStepLabel();
            WindDownStepName.Text = settings.WindDownStepLabel();
            _bedtimeEdits.Filled();
        }

        WeeklyStatus.Visibility = Visibility.Collapsed;
        ShiftStatus.Visibility = Visibility.Collapsed;
        WorkStatus.Visibility = Visibility.Collapsed;
        BalancesStatus.Visibility = Visibility.Collapsed;
        BedtimeNote.Visibility = Visibility.Collapsed;
        _loading = true;
        OfferRecordOn.IsChecked = Waypoint.Core.Recording.ClassStartOffer.IsOn(_database.GetPreference(Waypoint.Core.Recording.ClassStartOffer.Preference));
        _loading = false;
        LoadAiApps();
        LoadSchedule();
        LoadDiscord();
        if (!_feedEdits.Edited)
        {
            CalendarLink.Clear();
            CalendarRenameRow.Visibility = Visibility.Collapsed;
            _feedEdits.Filled();
        }

        CalendarStatus.Visibility = Visibility.Collapsed;
        ShowCalendars();
        LoadAlertEmail();
        if (_aiEdits?.Edited == true)
        {
            kept.Add(_aiEdits);
        }

        LoadAi();
        Refresh();
        foreach (var part in kept)
        {
            part.Note.Text = NotSavedYet;
            part.Note.Visibility = Visibility.Visible;
            LiveRegion.Announce(part.Note);
        }
    }

    /// <summary>One calendar in the Calendar links list: its name, its host and how its last read went, never its link.</summary>
    /// <remarks>
    /// <see cref="Options"/> is what its own options are set to while they're being changed, shown under the row when
    /// <see cref="OptionsOpen"/>.
    /// </remarks>
    public sealed record CalendarRowView(long Id, string Name, string Detail, bool HasLink, CalendarOptionsDraft? Options = null, bool OptionsOpen = false)
    {
        public string RemoveLabel => $"Remove {Name}";

        public string RefreshLabel => $"Refresh {Name} now";

        public string RenameLabel => $"Rename {Name}";

        public string OptionsLabel => $"Options for {Name}";

        public Visibility OptionsVisibility => OptionsOpen ? Visibility.Visible : Visibility.Collapsed;

        public string UsuallyLabel => $"{CorrectionWords.Usually}, {Name}";

        public string TravelLabel => $"{CorrectionWords.Travel}, {Name}";

        public string RemindersLabel => $"{CorrectionWords.Reminders}, {Name}";

        public string LeaveLabel => $"{CorrectionWords.Leave}, {Name}";

        public string SaveLabel => $"Save options for {Name}";

        public string CloseLabel => $"Close options for {Name}";
    }

    /// <summary>The calendar being renamed, while the rename box is open.</summary>
    private long? _renamingCalendar;

    /// <summary>The calendar links, each with its host and status. The links themselves are never read back.</summary>
    private void ShowCalendars()
    {
        var rows = _settings.GetCalendarLinks()
            .Select(row => new CalendarRowView(
                row.Id,
                row.Name,
                row.Host.Length > 0 ? $"{row.Host} · {row.Status}" : row.Status,
                row.HasLink,
                row.Id == _calendarOptionsOpen ? _calendarOptions ??= Draft(row) : Draft(row),
                row.Id == _calendarOptionsOpen))
            .ToList();
        // A link removed folds away, and one added fades in.
        Motion.Change(CalendarRows, rows, () => KeptRows.Keep(CalendarRows, () => CalendarRows.ItemsSource = rows, () => CalendarBar.ShownUndo ?? CalendarLink));
        NoCalendars.Visibility = rows.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        if (_renamingCalendar is { } renaming && rows.All(row => row.Id != renaming))
        {
            StopRenamingCalendar();
        }

        if (_calendarOptionsOpen is { } open && rows.All(row => row.Id != open))
        {
            OpenCalendarOptions(null);
        }

        ShowCorrections();

        static CalendarOptionsDraft Draft(CalendarLinkRow row) => CalendarOptionsDraft.Of(row.Options ?? new CalendarOptions(null, 0, true, true));
    }

    /// <summary>Reads the pasted link once straight away. One that was taken is cleared, since it's never shown again.</summary>
    private async void OnCalendarAdded(object sender, RoutedEventArgs e)
    {
        CalendarBar.Changed();
        var link = CalendarLink.Text;
        using var busy = new BusyButton(CalendarAdd);
        ShowCalendar("Reading that calendar...");
        var reply = await _settings.AddCalendarLinkAsync(link);
        if (reply.StartsWith("Added", StringComparison.Ordinal))
        {
            CalendarLink.Clear();
            _feedEdits.Filled();
        }

        CalendarsChanged(reply);
    }

    /// <summary>Removed straight away, events and all, with an Undo that brings them back as they were.</summary>
    private async void OnCalendarRemoved(object sender, RoutedEventArgs e)
    {
        var row = (CalendarRowView)((FrameworkElement)sender).DataContext;
        CalendarBar.Changed();
        var (ok, reply) = await Change(() => _settings.RemoveCalendarLink(row.Id), ShowCalendar);
        if (ok)
        {
            CalendarsChanged("");
            CalendarBar.Show(reply, () => PutCalendarBack(row.Id));
        }
    }

    private async void PutCalendarBack(long id)
    {
        var (ok, reply) = await Change(() => _settings.RestoreCalendarLink(id), ShowCalendar);
        if (ok)
        {
            CalendarsChanged(reply);
        }
    }

    private async void OnCalendarRefreshed(object sender, RoutedEventArgs e)
    {
        var row = (CalendarRowView)((FrameworkElement)sender).DataContext;
        CalendarBar.Changed();
        ShowCalendar($"Reading {row.Name}...");
        CalendarsChanged(await _settings.RefreshCalendarLinkAsync(row.Id));
    }

    private void OnCalendarRenameStarted(object sender, RoutedEventArgs e)
    {
        var row = (CalendarRowView)((FrameworkElement)sender).DataContext;
        _renamingCalendar = row.Id;
        CalendarRenameLabel.Text = $"New name for {row.Name}";
        CalendarNewName.Text = row.Name;
        CalendarRenameRow.Visibility = Visibility.Visible;
        CalendarNewName.Focus();
        CalendarNewName.SelectAll();
    }

    private async void OnCalendarRenamed(object sender, RoutedEventArgs e)
    {
        if (_renamingCalendar is not { } id)
        {
            return;
        }

        var name = CalendarNewName.Text;
        var (ok, reply) = await Change(() => _settings.RenameCalendarLink(id, name), ShowCalendar);
        if (ok)
        {
            if (reply.StartsWith("Renamed", StringComparison.Ordinal))
            {
                StopRenamingCalendar();
            }

            CalendarsChanged(reply);
        }
    }

    private void OnCalendarRenameCanceled(object sender, RoutedEventArgs e) => StopRenamingCalendar();

    private void StopRenamingCalendar()
    {
        // The box goes away, so the keyboard goes back to the Rename it came from.
        if (CalendarRenameRow.IsKeyboardFocusWithin && _renamingCalendar is { } id)
        {
            Buttons(CalendarRows).FirstOrDefault(button => button.DataContext is CalendarRowView row && row.Id == id && button.Content is "Rename")?.Focus();
        }

        _renamingCalendar = null;
        CalendarRenameRow.Visibility = Visibility.Collapsed;
        CalendarNewName.Clear();
    }

    private void CalendarsChanged(string reply)
    {
        ShowCalendar(reply);
        Work.Peek(ShowCalendars);
        ShowAfterChanges();
        _changed();
    }

    private void ShowCalendar(string text) => ShowNote(CalendarStatus, text);

    /// <summary>Off unless turned on here. Even on, the card only asks.</summary>
    private void OnOfferRecordChanged(object sender, RoutedEventArgs e)
    {
        if (_loading || _database is null)
        {
            return;
        }

        _database.SetPreference(Waypoint.Core.Recording.ClassStartOffer.Preference, OfferRecordOn.IsChecked == true ? "yes" : "no");
    }

    private void ShowTheme()
    {
        var current = _database.GetTheme();
        // Filled again only when a shade changed, so picking one with the arrow keys can go on to the next.
        var pages = Themes.Backgrounds.Select(page => new Swatch(page.Label, page.Background)).ToList();
        // Each accent as it looks on the picked background, since each background has its own shade of it.
        var swatches = Themes.On(current.Page).Select(theme => new Swatch(theme.Name, theme.Accent)).ToList();
        _loading = true;
        KeptRows.Fill(Backgrounds, pages, swatch => $"{swatch.Name} {swatch.Fill}");
        Backgrounds.SelectedItem = Backgrounds.Items.Cast<Swatch>().FirstOrDefault(swatch => swatch.Name == current.Page.Label);
        KeptRows.Fill(Swatches, swatches, swatch => $"{swatch.Name} {swatch.Fill}");
        Swatches.SelectedItem = Swatches.Items.Cast<Swatch>().FirstOrDefault(swatch => swatch.Name == current.Name);
        TextSizeChoices.ItemsSource ??= TextSizes.All;
        TextSizeChoices.SelectedItem = _database.GetTextSize();
        CardSoundOn.IsChecked = CornerCards.SoundOn(_database.GetPreference(CornerCards.SoundPreference));
        _loading = false;
    }

    /// <summary>Kept on this PC. On unless turned off here.</summary>
    private void OnCardSoundChanged(object sender, RoutedEventArgs e)
    {
        if (_loading || _database is null)
        {
            return;
        }

        _database.SetPreference(CornerCards.SoundPreference, CardSoundOn.IsChecked == true ? "yes" : "no");
    }

    /// <summary>The same call as typing "use the amber theme".</summary>
    private void OnThemePicked(object sender, SelectionChangedEventArgs e)
    {
        if (_loading || Swatches.SelectedItem is not Swatch swatch)
        {
            return;
        }

        _database.SetTheme(swatch.Name);
        _changed();
    }

    /// <summary>The same call as typing "use the light theme".</summary>
    private void OnBackgroundPicked(object sender, SelectionChangedEventArgs e)
    {
        if (_loading || Backgrounds.SelectedItem is not Swatch swatch)
        {
            return;
        }

        _database.SetTheme(swatch.Name);
        ShowTheme();
        _changed();
    }

    /// <summary>Kept on this PC, as the size that suits its screen needn't suit another's.</summary>
    private void OnTextSizePicked(object sender, SelectionChangedEventArgs e)
    {
        if (_loading || TextSizeChoices.SelectedItem is not TextSize size)
        {
            return;
        }

        _database.SetTextSize(size);
        TextScaling.Apply(size);

        // Everything above it changed height, so the choice just made is brought back into view.
        TextSizeChoices.BringIntoView();
    }

    private async void OnWeeklySaved(object sender, RoutedEventArgs e)
    {
        WorkBar.Changed();
        var days = Days.SelectedItems.Cast<string>().ToList();
        if (days.Count == 0)
        {
            ShowWeekly("Pick at least one day.");
            return;
        }

        if (ReadHours(WeeklyStart.Text, WeeklyEnd.Text) is not ({ } start, { } end))
        {
            ShowWeekly(TimesHint);
            return;
        }

        var (ok, reply) = await Change(() => _settings.SetWeeklyHours(days, $"{Clock(start)}-{Clock(end)}"), ShowWeekly);
        if (!ok)
        {
            return;
        }

        // The days stay picked, so the same days can be given other hours straight after.
        if (!reply.IsAnswer)
        {
            WeeklyStart.Clear();
            WeeklyEnd.Clear();
        }

        WorkSaved(reply, ShowWeekly);
    }

    private void OnShiftDateClicked(object sender, RoutedEventArgs e)
    {
        var picker = new PickDateWindow(Window.GetWindow(this), "Work", ShiftDay, null, asksForTime: false, action: "Choose");
        if (picker.ShowDialog() == true)
        {
            UseShiftDate(picker.Date);
        }
    }

    private void UseShiftDate(DateOnly date)
    {
        _pickedShiftDate = date;
        _shiftDateIsToday = date == DateOnly.FromDateTime(Now());
        ShowShiftDate();
    }

    private async void OnShiftAdded(object sender, RoutedEventArgs e)
    {
        WorkBar.Changed();
        if (ReadHours(ShiftStart.Text, ShiftEnd.Text) is not ({ } start, { } end))
        {
            ShowShift(TimesHint);
            return;
        }

        var day = ShiftDay.ToDateTime(TimeOnly.MinValue);
        var (ok, reply) = await Change(() => _settings.AddWorkShift(day.Add(start.ToTimeSpan()), day.Add(end.ToTimeSpan())), ShowShift);
        if (!ok)
        {
            return;
        }

        if (!reply.IsAnswer)
        {
            ShiftStart.Clear();
            ShiftEnd.Clear();
        }

        WorkSaved(reply, ShowShift);
    }

    private void OnDayOffAdded(object sender, RoutedEventArgs e)
    {
        var day = ShiftDay.ToDateTime(TimeOnly.MinValue);
        WorkSaved(() => _settings.SetDayOff(day), ShowShift);
    }

    private async void OnCommuteSaved(object sender, RoutedEventArgs e)
    {
        var commute = Commute.Text;
        // A number past the limit gets the limit, since "like 15" says nothing about what was wrong with it.
        var tryThis = int.TryParse(commute.Trim(), NumberStyles.None, CultureInfo.InvariantCulture, out var typed) && typed > RegularSchedule.MaxTravel
            ? $"Commute has to be between 0 and {RegularSchedule.MaxTravel} minutes."
            : "Try a number of minutes, like 15.";
        await FieldSaved(() => _settings.SetCommute(commute), CommuteHint, tryThis, _commuteEdits);
        WorkRemote.IsChecked = Work.Peek(() => _settings.GetCommuteMinutes()) == 0;
    }

    /// <summary>Working from home is a commute of 0, so the box and the checkbox are two views of the one saved number.</summary>
    private async void OnWorkRemoteClicked(object sender, RoutedEventArgs e)
    {
        var minutes = WorkRemote.IsChecked == true ? 0 : WorkShift.DefaultCommuteMinutes;
        await FieldSaved(() => _settings.SetCommute(minutes.ToString(CultureInfo.InvariantCulture)), CommuteHint, "Try a number of minutes, like 15.", _commuteEdits);
        Work.Peek(ShowCommute);
    }

    private void ShowCommute()
    {
        var minutes = _settings.GetCommuteMinutes();
        Commute.Text = minutes.ToString(CultureInfo.CurrentCulture);
        WorkRemote.IsChecked = minutes == 0;
        _commuteEdits.Filled();
    }

    private async void OnHourlyRateSaved(object sender, RoutedEventArgs e)
    {
        var typed = HourlyRate.Text;
        var rate = TypedMoney.ToCents(typed) is { } cents ? cents / 100m : (decimal?)null;
        await FieldSaved(() => _settings.SetHourlyRate(rate), HourlyRateHint, TypedMoney.Problem(typed, "Try an amount like 20.00."), _rateEdits);
    }

    private async void OnTakeHomeSaved(object sender, RoutedEventArgs e) => await NumberSaved(MoneyNumber.TakeHome);

    private async void OnPayLagSaved(object sender, RoutedEventArgs e) => await NumberSaved(MoneyNumber.PayLag);

    private async void OnCheckingMinimumSaved(object sender, RoutedEventArgs e) => await NumberSaved(MoneyNumber.CheckingMinimum);

    private async void OnCushionTargetSaved(object sender, RoutedEventArgs e) => await NumberSaved(MoneyNumber.CushionTarget);

    /// <summary>Saves a money number's box, then fills it from what's in use, so an emptied one shows the usual number again.</summary>
    private async Task NumberSaved(MoneyNumber which)
    {
        var number = _numbers.Single(found => found.Which == which);
        var typed = number.Box.Text;
        if (await FieldSaved(() => _settings.SetMoneyNumber(which, typed), number.Hint, null, number.Edits, text => ShowNote(number.Edits.Note, text)))
        {
            number.Fill(Work.Peek(() => _settings.GetMoneyNumbers()));
        }
    }

    /// <summary>
    /// Something the field can't use is answered under it with an example, the way the other forms do, rather than
    /// with the question the chat would ask, or with the reply itself when <paramref name="tryThis"/> is null.
    /// True when it was saved.
    /// </summary>
    private async Task<bool> FieldSaved(Func<OpReply> change, TextBlock hint, string? tryThis, Unsaved part, Action<string>? show = null)
    {
        show ??= ShowWork;
        WorkBar.Changed();
        hint.Visibility = Visibility.Collapsed;
        var (ok, reply) = await Change(change, show);
        if (!ok)
        {
            return false;
        }

        // The setters only answer with a question when what was typed couldn't be used, and then nothing is saved.
        if (reply.IsAnswer)
        {
            ShowNote(hint, tryThis ?? reply.Text);
            return false;
        }

        part.Filled();
        WorkSaved(reply, show);
        return true;
    }

    /// <summary>
    /// Removed straight away, like a class, with an Undo that sets the same hours again: a day's regular hours, or
    /// every shift or the day off that date had, since removing one takes the whole date back to the usual hours.
    /// </summary>
    private async void OnWorkRowRemoved(object sender, RoutedEventArgs e)
    {
        var row = (WorkRow)((FrameworkElement)sender).DataContext;
        WorkBar.Changed();
        if (row.Weekly is { } hours)
        {
            var (ok, reply) = await Change(() => _settings.RemoveWeeklyHours([hours.Day.ToString()]), ShowWeekly);
            if (ok)
            {
                WorkRemoved(reply, ShowWeekly, () => WorkSaved(() => PutWeeklyHoursBack(hours), ShowWeekly));
            }
        }
        else if (row.Dates is [{ Date: var date }, ..] dates)
        {
            var (ok, reply) = await Change(() => _settings.RemoveWorkDate(date), ShowShift);
            if (ok)
            {
                WorkRemoved(reply, ShowShift, () => WorkSaved(() => PutWorkDateBack(dates), ShowShift));
            }
        }
    }

    /// <summary>The message goes in the Undo bar rather than under the list, so there's one place that says it.</summary>
    private void WorkRemoved(OpReply reply, Action<string> show, Action undo)
    {
        if (reply.IsAnswer)
        {
            WorkSaved(reply, show);
            return;
        }

        show("");
        WorkBar.Show(reply.Text, undo);
        ShowAfterChanges();
        _changed();
    }

    /// <summary>Only into a day that's still empty, so Undo never replaces hours set since the remove.</summary>
    private OpReply PutWeeklyHoursBack(WeeklyHours hours) =>
        _settings.GetWeeklyHours().Any(found => found.Day == hours.Day)
            ? new OpReply($"{hours.Day} has other hours now, so those were kept.", true)
            : _settings.SetWeeklyHours([hours.Day.ToString()], $"{Clock(hours.Start)}-{Clock(hours.End)}");

    /// <summary>Only onto a date that's still back to the usual hours, so Undo never adds to what was set since.</summary>
    private OpReply PutWorkDateBack(IReadOnlyList<WorkDate> dates)
    {
        var removed = dates[0].Date;
        if (_settings.GetWorkDates(removed).Any(found => found.Date == removed))
        {
            return new OpReply($"{removed.ToString("dddd, MMM d", CultureInfo.InvariantCulture)} has something else set now, so that was kept.", true);
        }

        var reply = new OpReply("");
        foreach (var date in dates)
        {
            var day = date.Date.ToDateTime(TimeOnly.MinValue);
            reply = date is { Start: { } start, End: { } end }
                ? _settings.AddWorkShift(day.Add(start.ToTimeSpan()), day.Add(end.ToTimeSpan()))
                : _settings.SetDayOff(day);
        }

        return reply;
    }

    /// <summary>Runs a work change and says how it went under the part of the section it was made in.</summary>
    private async void WorkSaved(Func<OpReply> change, Action<string> show)
    {
        WorkBar.Changed();
        var (ok, reply) = await Change(change, show);
        if (ok)
        {
            WorkSaved(reply, show);
        }
    }

    private void WorkSaved(OpReply reply, Action<string> show)
    {
        show(reply.Text);
        ShowAfterChanges();
        _changed();
    }

    private void ShowWeekly(string text) => ShowNote(WeeklyStatus, text);

    private void ShowShift(string text) => ShowNote(ShiftStatus, text);

    private void ShowWork(string text) => ShowNote(WorkStatus, text);

    private async void OnBedtimeSaved(object sender, RoutedEventArgs e)
    {
        double? sleep = null;
        if (SleepHours.Text.Trim().Length > 0)
        {
            if (!double.TryParse(SleepHours.Text.Trim(), NumberStyles.Float, CultureInfo.CurrentCulture, out var hours))
            {
                ShowBedtime("Hours of sleep should be a number, like 8 or 7.5.");
                return;
            }

            sleep = hours;
        }

        int? ready = null;
        if (ReadyMinutes.Text.Trim().Length > 0)
        {
            if (!int.TryParse(ReadyMinutes.Text.Trim(), NumberStyles.None, CultureInfo.CurrentCulture, out var minutes))
            {
                ShowBedtime("Minutes to get ready should be a whole number, like 45.");
                return;
            }

            ready = minutes;
        }

        string? latest = null;
        if (LatestBedtime.Text.Trim().Length > 0)
        {
            if (ParseTime(LatestBedtime.Text) is not { } time)
            {
                ShowBedtime("Try a latest bedtime like 1:00 AM.");
                return;
            }

            latest = BedtimeChoices.FormatTime(time);
        }

        var choices = new BedtimeChoices(
            sleep,
            ready,
            latest,
            EveningStepOn.IsChecked == true,
            WindDownStepOn.IsChecked == true,
            BedtimeChoices.CleanSteps(RoutineSteps.Text.Split('\n')),
            QuietOn.IsChecked == true,
            LateCheckInsOn.IsChecked == true,
            BedtimeChoices.CleanName(EveningStepName.Text),
            BedtimeChoices.CleanName(WindDownStepName.Text));

        if (await SaveBedtime(choices))
        {
            _bedtimeEdits.Filled();
            ShowBedtime("Bedtime saved.");
        }
    }

    /// <summary>
    /// A tick saves straight away, like the card sound, so leaving the page never drops one. It goes with the
    /// times and steps as they were saved, so anything typed above still waits for Save.
    /// </summary>
    private async void OnBedtimeTicked(object sender, RoutedEventArgs e)
    {
        if (_loading || _settings is null)
        {
            return;
        }

        // What was last saved, read where the change is made, so two quick ticks each keep the other's.
        var (evening, windDown, quiet, late) = (EveningStepOn.IsChecked == true, WindDownStepOn.IsChecked == true, QuietOn.IsChecked == true, LateCheckInsOn.IsChecked == true);
        var saved = await Work.Read(() => _settings.GetBedtime());
        var choices = new BedtimeChoices(
            saved.SleepHours,
            saved.ReadyMinutes,
            saved.LatestBedtime is { } latest ? BedtimeChoices.FormatTime(latest) : null,
            evening,
            windDown,
            saved.RoutineSteps ?? [],
            quiet,
            late,
            saved.EveningStepName,
            saved.WindDownStepName);
        if (await SaveBedtime(choices))
        {
            BedtimeNote.Visibility = Visibility.Collapsed;
        }
    }

    /// <summary>Bedtime reminders saves straight away, on its own, so the boxes and the other ticks stay as they are.</summary>
    private async void OnBedtimeRemindersTicked(object sender, RoutedEventArgs e)
    {
        if (_loading || _settings is null)
        {
            return;
        }

        var on = BedtimeRemindersOn.IsChecked == true;
        var (ok, reply) = await Change(() => _settings.SetBedtimeReminders(on), ShowBedtime);
        if (!ok)
        {
            return;
        }

        ShowAfterChanges();
        _changed();
        ShowBedtime(reply.Text);
    }

    /// <summary>Saves the bedtime choices and has reminders use them. False, with why shown, if they weren't saved.</summary>
    private async Task<bool> SaveBedtime(BedtimeChoices choices)
    {
        var (ok, problem) = await Change(() => _settings.SetBedtimeChoices(choices), ShowBedtime);
        if (!ok)
        {
            return false;
        }

        if (problem is not null)
        {
            ShowBedtime(problem);
            return false;
        }

        if (_bedtime is not null)
        {
            _bedtime.Settings = BedtimeSwitch.Apply(_database.GetBedtimeReminders(), choices, _fileBedtime);
        }

        ShowAfterChanges();
        _changed();
        return true;
    }

    private void ShowBedtime(string text) => ShowNote(BedtimeNote, text);

    /// <summary>Runs a change through the page's work.</summary>
    private async Task<(bool Ok, T Result)> Change<T>(Func<T> change, Action<string> show, [System.Runtime.CompilerServices.CallerMemberName] string what = "")
    {
        return (true, await Work.Run(change, what));
    }

    private void ShowShiftDate() => ShiftDate.Content = ShiftDay.ToString("ddd, MMM d", CultureInfo.InvariantCulture);

    private const string TimesHint = "Try times like 9:00 AM and 5:00 PM, or 9-5 in the first box.";

    /// <summary>
    /// The hours typed in a start and end box. The start box can also hold the whole range, such as "9-5",
    /// "9am-5pm", "10:30 to 2" or "13:00-17:00", with the end box left empty.
    /// </summary>
    public static (TimeOnly Start, TimeOnly End)? ReadHours(string startText, string endText)
    {
        if (endText.Trim().Length == 0 && ReadRange(startText) is { } range)
        {
            return range;
        }

        return ParseTime(startText) is { } start && ParseTime(endText) is { } end ? (start, end) : null;
    }

    /// <summary>
    /// A range in one box. Without AM or PM it's read as work hours: a start from 1 to 6 is in the afternoon, and an
    /// end that would come before the start is in the afternoon too, so "9-5" is 9:00 AM to 5:00 PM.
    /// </summary>
    private static (TimeOnly Start, TimeOnly End)? ReadRange(string text)
    {
        var parts = System.Text.RegularExpressions.Regex.Split(text.Trim(), @"\s*(?:-|\u2013|\bto\b|\buntil\b|\btil\b)\s*", System.Text.RegularExpressions.RegexOptions.IgnoreCase | System.Text.RegularExpressions.RegexOptions.CultureInvariant);
        if (parts.Length != 2 || ReadClock(parts[0]) is not { } first || ReadClock(parts[1]) is not { } second)
        {
            return null;
        }

        var start = first.Time;
        var end = second.Time;
        if (first.Meridiem is null && second.Meridiem is null)
        {
            if (start.Hour is >= 1 and <= 6)
            {
                start = start.AddHours(12);
            }

            if (end <= start && end.Hour < 12)
            {
                end = end.AddHours(12);
            }
        }
        else if (first.Meridiem is null && start.Hour < 12 && start.AddHours(12) < end)
        {
            // "1-5pm" is 1 PM to 5 PM, while "9-5pm" stays 9 AM to 5 PM.
            start = start.AddHours(12);
        }
        else if (second.Meridiem is null && end <= start && end.Hour < 12)
        {
            end = end.AddHours(12);
        }

        return start == end ? null : (start, end);
    }

    /// <summary>One time from a range: "9", "9:30", "9am", "5 pm" or "17:00", and whether it said AM or PM.</summary>
    private static (TimeOnly Time, string? Meridiem)? ReadClock(string text)
    {
        var match = System.Text.RegularExpressions.Regex.Match(text.Trim(), @"^(\d{1,2})(?::(\d{2}))?\s*([ap])?\.?\s*m?\.?$", System.Text.RegularExpressions.RegexOptions.IgnoreCase | System.Text.RegularExpressions.RegexOptions.CultureInvariant);
        if (!match.Success)
        {
            return null;
        }

        var hour = int.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture);
        var minute = match.Groups[2].Success ? int.Parse(match.Groups[2].Value, CultureInfo.InvariantCulture) : 0;
        var meridiem = match.Groups[3].Success ? match.Groups[3].Value.ToUpperInvariant() : null;
        if (minute > 59 || hour > 23 || (meridiem is not null && hour is < 1 or > 12))
        {
            return null;
        }

        if (meridiem == "P" && hour < 12)
        {
            hour += 12;
        }
        else if (meridiem == "A" && hour == 12)
        {
            hour = 0;
        }

        return (new TimeOnly(hour, minute), meridiem);
    }

    private static TimeOnly? ParseTime(string text) =>
        TimeOnly.TryParseExact(text.Trim().ToUpperInvariant(), PickDateWindow.TimeFormats, CultureInfo.InvariantCulture, DateTimeStyles.None, out var time) ? time : null;

    private static string Clock(TimeOnly time) => time.ToString("HH:mm", CultureInfo.InvariantCulture);

    private static string Hours(TimeOnly start, TimeOnly end) =>
        $"{start.ToString("h:mm tt", CultureInfo.InvariantCulture)} to {end.ToString("h:mm tt", CultureInfo.InvariantCulture)}";

    /// <summary>One entry in the Settings column. Words are what a search finds it by, besides its label.</summary>
    public sealed record SettingsSection(string Key, string Label, string Words);

    /// <summary>
    /// What a part of the page with its own Save showed when last filled from what's saved, or just saved. When it
    /// shows something else now, something was typed there and not saved, and filling the page again leaves it.
    /// </summary>
    private sealed class Unsaved(TextBlock note, Func<string> state)
    {
        private string? _filled;

        /// <summary>Where the section says how saving went, which is where "Not saved yet" goes.</summary>
        public TextBlock Note => note;

        public bool Edited => _filled is not null && state() != _filled;

        public void Filled() => _filled = state();

        public static string Join(params IEnumerable<string> parts) => string.Join('\u001f', parts);
    }

    /// <summary>One of the money numbers' boxes, with the line under it for what can't be used.</summary>
    private sealed record NumberBox(MoneyNumber Which, TextBox Box, TextBlock Hint, Unsaved Edits)
    {
        public void Fill(MoneyNumbers numbers)
        {
            Box.Text = numbers.Box(Which);
            Edits.Filled();
        }
    }

    private sealed class WorkRow(string label, string removeLabel, WeeklyHours? weekly = null, IReadOnlyList<WorkDate>? dates = null)
    {
        public string Label => label;

        public string RemoveLabel => removeLabel;

        public WeeklyHours? Weekly => weekly;

        /// <summary>Which row it is when the list is filled again, whatever its hours are now.</summary>
        public object Key => weekly is not null ? weekly.Day : dates![0].Date;

        /// <summary>Everything set for the row's date, since removing it takes them all away.</summary>
        public IReadOnlyList<WorkDate>? Dates => dates;

        /// <summary>What a screen reader says for the row, rather than the class name.</summary>
        public override string ToString() => Label;
    }

    private sealed class Swatch(string name, string accent)
    {
        public string Name => name;

        public string Key => name;

        public Brush Fill { get; } = new SolidColorBrush((Color)ColorConverter.ConvertFromString(accent));

        /// <summary>What a screen reader says for the swatch, rather than the class name.</summary>
        public override string ToString() => Name;
    }
}
