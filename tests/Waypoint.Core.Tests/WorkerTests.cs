using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Email;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>The background work moved out of the PC app. It must do the same thing whichever host runs it.</summary>
public sealed class WorkerTests : IDisposable
{
    // A Wednesday morning, outside any quiet time.
    private static readonly DateTime Morning = new(2026, 11, 4, 10, 0, 0);

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-worker-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;
    private readonly FakeHost _host = new();
    private DateTime _now = Morning;

    public WorkerTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        TempFolders.Delete(_folder);
    }

    private sealed class FakeHost : IWorkerHost
    {
        public List<(string Title, string Text)> Notices { get; } = [];

        public List<(DueReminder Reminder, Action Closed)> Reminders { get; } = [];

        public List<string> Resets { get; } = [];

        public int Changes { get; private set; }

        public void ShowNotice(string title, string text)
        {
            lock (Notices)
            {
                Notices.Add((title, text));
            }
        }

        public void ShowReminder(DueReminder reminder, Action closed) => Reminders.Add((reminder, closed));

        public void ShowWeeklyReset(string text) => Resets.Add(text);

        public void Changed() => Changes++;

        public void Post(Action action) => action();
    }

    private sealed class NoTokens : ITokenStore
    {
        public string? Load() => null;

        public void Save(string token)
        {
        }
    }

    private sealed class NullSorter : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }

    /// <summary>Stands in for Discord. Every message posted gets the next ID, or fails if told to.</summary>
    private sealed class FakeDiscord(bool works) : HttpMessageHandler
    {
        public int Posts { get; private set; }

        public List<string> PostedTo { get; } = [];

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            if (request.Method == HttpMethod.Post)
            {
                Posts++;
                lock (PostedTo)
                {
                    PostedTo.Add(request.RequestUri!.ToString());
                }
            }

            return Task.FromResult(works
                ? new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent($$"""{"id":"m{{Posts}}"}""") }
                : new HttpResponseMessage(HttpStatusCode.InternalServerError));
        }
    }

    private WaypointWorker Worker(WaypointSettings? settings = null, HttpMessageHandler? http = null) =>
        new(_database, settings ?? new WaypointSettings(), _folder, _host, exception => throw exception, new WorkerParts(
            _ => new NoTokens(),
            Clock: () => _now,
            Http: () => new HttpClient(http ?? new FakeDiscord(works: false)),
            CaptureSorter: new NullSorter(),
            NudgePlanner: null,
            ConnectGateway: false))
        {
            RetryWait = _ => Task.CompletedTask,
        };

    private sealed class AwaySorter : ICaptureSorter
    {
        public bool Away { get; set; } = true;

        public int Asked { get; private set; }

        public bool InBackground { get; private set; }

        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default)
        {
            Asked++;
            InBackground = Thread.CurrentThread.IsThreadPoolThread;
            return Away
                ? throw new Ai.AiProviderException(Ai.AiProblem.NoCredit, "The account has no credit left.")
                : Task.FromResult<CaptureResult?>(new CaptureResult([new SortedItem(ItemKind.Task, text, null, null)]));
        }
    }

    [Fact]
    public async Task What_was_typed_while_the_provider_was_away_is_sorted_by_the_minute_check_once_it_is_back()
    {
        var sorter = new AwaySorter();
        var worker = new WaypointWorker(_database, new WaypointSettings(), _folder, _host, exception => throw exception, new WorkerParts(
            _ => new NoTokens(),
            Clock: () => _now,
            Http: () => new HttpClient(new FakeDiscord(works: false)),
            CaptureSorter: sorter,
            NudgePlanner: null,
            ConnectGateway: false));
        worker.Captures.Capture("Call the garage");
        await worker.Captures.ProcessPendingAsync();

        // Checked again straight away, it does nothing.
        worker.RetryCaptures();
        await worker.WorkSettledAsync();
        Assert.Equal(1, sorter.Asked);

        sorter.Away = false;
        _now = _now.AddMinutes(1);

        // From a thread of its own, as a window has. Nothing of the retry may hold it up.
        var window = new Thread(worker.RetryCaptures);
        window.Start();
        window.Join();
        await worker.WorkSettledAsync();

        Assert.Equal(2, sorter.Asked);
        Assert.True(sorter.InBackground);
        Assert.Equal("Call the garage", _database.GetOpenItems().Single().Title);
        Assert.False(worker.Captures.RetryDue);
    }

    private static readonly WaypointSettings WithDiscord = new(Discord: new DiscordSettings("token", "owner", "capture", "alerts", "budget"));

    private void AddReminder(string title, DateTime at) =>
        _database.CompleteCapture(_database.AddCapture(title), [new SortedItem(ItemKind.Reminder, title, DateOnly.FromDateTime(at), null, TimeOnly.FromDateTime(at))]);

    [Fact]
    public void Without_Discord_a_due_reminder_shows_on_the_host_once_until_it_is_closed()
    {
        AddReminder("call the bank", Morning.AddMinutes(-5));
        var worker = Worker();

        worker.CheckAlerts();
        worker.CheckAlerts();

        var shown = Assert.Single(_host.Reminders);
        Assert.Equal("call the bank", shown.Reminder.Item.Title);

        // Closed without being answered, so it's still due and comes back.
        shown.Closed();
        worker.CheckAlerts();
        Assert.Equal(2, _host.Reminders.Count);
    }

    [Fact]
    public async Task With_Discord_a_reminder_goes_there_and_is_settled()
    {
        AddReminder("call the bank", Morning.AddMinutes(-5));
        var discord = new FakeDiscord(works: true);
        var worker = Worker(WithDiscord, discord);
        worker.StartDiscord();

        worker.CheckAlerts();
        await WaitFor(() => _database.GetDueReminders(_now).Count == 0);

        Assert.Empty(_host.Reminders);
        Assert.True(discord.Posts >= 1);
    }

    [Fact]
    public async Task When_Discord_cannot_be_reached_the_reminder_falls_back_to_the_host()
    {
        AddReminder("call the bank", Morning.AddMinutes(-5));
        var worker = Worker(WithDiscord, new FakeDiscord(works: false));
        worker.StartDiscord();

        worker.CheckAlerts();
        await WaitFor(() => _host.Reminders.Count == 1);

        Assert.Equal("call the bank", _host.Reminders[0].Reminder.Item.Title);
    }

    [Fact]
    public async Task Phone_only_counts_only_while_a_phone_is_paired()
    {
        _database.SetPreference(WaypointWorker.PhoneOnlyPreference, "1");
        var paired = true;
        var discord = new FakeDiscord(works: true);
        var worker = Worker(WithDiscord, discord);
        worker.PhonePaired = () => paired;
        worker.StartDiscord();

        AddReminder("call the bank", Morning.AddMinutes(-5));
        worker.CheckAlerts();
        Assert.Equal("call the bank", Assert.Single(_host.Reminders).Reminder.Item.Title);

        // The last phone is removed: nothing else would reach the user away from the PC.
        paired = false;
        AddReminder("water the plants", Morning.AddMinutes(-4));
        worker.CheckAlerts();
        await WaitFor(() => _database.GetDueReminders(_now).Count == 1);
        Assert.Single(_host.Reminders);
        lock (discord.PostedTo)
        {
            Assert.Contains(discord.PostedTo, url => url.Contains("/channels/alerts/"));
        }
    }

    [Fact]
    public void Time_to_leave_goes_out_once_per_class()
    {
        var meeting = new ClassMeeting("Biology", "B 2", [DayOfWeek.Wednesday], new TimeOnly(10, 30), new TimeOnly(11, 45), 15);
        var schedule = new ClassSchedule(new DateOnly(2026, 9, 14), new DateOnly(2026, 12, 18), [meeting], []);
        var worker = Worker(new WaypointSettings(Schedule: schedule));

        _now = new DateTime(2026, 11, 4, 10, 15, 0);
        worker.CheckAlerts();
        _now = _now.AddMinutes(2);
        worker.CheckAlerts();

        var leave = Assert.Single(_host.Notices, notice => notice.Title == "Time to leave");
        Assert.Contains("Biology", leave.Text);
    }

    [Fact]
    public void Time_to_leave_still_goes_out_once_when_noting_it_fails()
    {
        var meeting = new ClassMeeting("Biology", "B 2", [DayOfWeek.Wednesday], new TimeOnly(10, 30), new TimeOnly(11, 45), 15);
        var schedule = new ClassSchedule(new DateOnly(2026, 9, 14), new DateOnly(2026, 12, 18), [meeting], []);
        var worker = Worker(new WaypointSettings(Schedule: schedule));
        using (var connection = new SqliteConnection($"Data Source={Path.Combine(_folder, "waypoint.db")};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "CREATE TRIGGER made_up_failure BEFORE INSERT ON preferences WHEN NEW.key = 'last_leave_alert' BEGIN SELECT RAISE(ABORT, 'made-up lock'); END";
            command.ExecuteNonQuery();
        }

        _now = new DateTime(2026, 11, 4, 10, 15, 0);
        // The failure is still reported, as this worker's errors are thrown.
        Assert.Throws<SqliteException>(worker.CheckAlerts);
        for (var minute = 1; minute <= 6; minute++)
        {
            _now = _now.AddMinutes(1);
            worker.CheckAlerts();
        }

        Assert.Single(_host.Notices, notice => notice.Title == "Time to leave");
    }

    [Fact]
    public void A_restart_after_time_to_leave_went_out_does_not_send_it_again()
    {
        var meeting = new ClassMeeting("Biology", "B 2", [DayOfWeek.Wednesday, DayOfWeek.Friday], new TimeOnly(10, 30), new TimeOnly(11, 45), 15);
        var schedule = new ClassSchedule(new DateOnly(2026, 9, 14), new DateOnly(2026, 12, 18), [meeting], []);
        int Sent() => _host.Notices.Count(notice => notice.Title == "Time to leave");

        _now = new DateTime(2026, 11, 4, 10, 15, 0);
        Worker(new WaypointSettings(Schedule: schedule)).CheckAlerts();
        Assert.Equal(1, Sent());

        _now = _now.AddMinutes(5);
        Worker(new WaypointSettings(Schedule: schedule)).CheckAlerts();
        Assert.Equal(1, Sent());

        // Friday's is another one.
        _now = new DateTime(2026, 11, 6, 10, 15, 0);
        Worker(new WaypointSettings(Schedule: schedule)).CheckAlerts();
        Assert.Equal(2, Sent());
    }

    [Fact]
    public void A_restart_after_time_to_leave_went_out_for_two_at_once_sends_neither_again()
    {
        var near = new ClassMeeting("Biology", "B 2", [DayOfWeek.Wednesday], new TimeOnly(10, 30), new TimeOnly(11, 45), 15);
        var far = new ClassMeeting("Made up lab", "C 3", [DayOfWeek.Wednesday], new TimeOnly(10, 50), new TimeOnly(11, 45), 36);
        var schedule = new ClassSchedule(new DateOnly(2026, 9, 14), new DateOnly(2026, 12, 18), [near, far], []);
        int Sent() => _host.Notices.Count(notice => notice.Title == "Time to leave");

        _now = new DateTime(2026, 11, 4, 10, 16, 0);
        var worker = Worker(new WaypointSettings(Schedule: schedule));
        worker.CheckAlerts();
        worker.CheckAlerts();
        Assert.Equal(2, Sent());

        _now = _now.AddMinutes(5);
        worker = Worker(new WaypointSettings(Schedule: schedule));
        worker.CheckAlerts();
        worker.CheckAlerts();
        Assert.Equal(2, Sent());
    }

    [Theory]
    [InlineData("15:00", 14, 59, 15, 1)]
    [InlineData("13:45", 13, 44, 18, 0)]
    [InlineData("23:00", 22, 59, 23, 30)]
    public void An_afternoon_briefing_time_works_too(string set, int beforeHour, int beforeMinute, int hour, int minute)
    {
        var settings = new WaypointSettings(BriefingTime: TimeOnly.Parse(set, System.Globalization.CultureInfo.InvariantCulture));
        _now = new DateTime(2026, 11, 4, beforeHour, beforeMinute, 0);
        Worker(settings).CheckAlerts();
        Assert.DoesNotContain(_host.Notices, notice => notice.Title == "Today");

        _now = new DateTime(2026, 11, 4, hour, minute, 0);
        Worker(settings).CheckAlerts();
        Assert.Single(_host.Notices, notice => notice.Title == "Today");
    }

    [Fact]
    public void Only_deadline_nudges_wait_out_the_quiet_part_of_the_night()
    {
        var early = new ClassMeeting("Biology", "B 2", [DayOfWeek.Thursday], new TimeOnly(8, 0), new TimeOnly(9, 0), 15);
        var schedule = new ClassSchedule(new DateOnly(2026, 9, 14), new DateOnly(2026, 12, 18), [early], []);
        var worker = Worker(new WaypointSettings(Schedule: schedule, Bedtime: new BedtimeSettings(QuietAfterWrapUp: true)));
        _now = new DateTime(2026, 11, 4, 23, 50, 0);
        Assert.True(worker.BedtimeSchedule.IsQuiet(_now));
        using (var connection = new SqliteConnection($"Data Source={Path.Combine(_folder, "waypoint.db")}"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = """
                INSERT INTO calendar_events (id, calendar_id, event_uid, title, due_date, due_at, type) VALUES
                  (901, (SELECT MIN(id) FROM calendars), 'made-up-901', 'Made up essay', '2026-11-05', '2026-11-05T12:00:00.0000000', 'Deadline'),
                  (902, (SELECT MIN(id) FROM calendars), 'made-up-902', 'Made up exam', '2026-11-05', '2026-11-05T12:00:00.0000000', 'Exam'),
                  (903, (SELECT MIN(id) FROM calendars), 'made-up-903', 'Made up airport pickup', '2026-11-05', '2026-11-05T00:30:00.0000000', 'Appointment');
                INSERT INTO calendar_reminders (event_id, remind_at) VALUES (901, '2026-11-04T23:45:00'), (902, '2026-11-04T23:45:00'), (903, '2026-11-04T23:45:00');
                """;
            command.ExecuteNonQuery();
        }

        for (var check = 0; check < 4; check++)
        {
            worker.CheckAlerts();
        }

        Assert.Equal(["Made up airport pickup", "Made up exam"], _host.Reminders.Select(shown => shown.Reminder.Item.Title).Order());
    }

    [Fact]
    public void A_deadline_reminder_the_user_asked_for_doesnt_wait_out_the_night()
    {
        var early = new ClassMeeting("Biology", "B 2", [DayOfWeek.Thursday], new TimeOnly(8, 0), new TimeOnly(9, 0), 15);
        var schedule = new ClassSchedule(new DateOnly(2026, 9, 14), new DateOnly(2026, 12, 18), [early], []);
        var worker = Worker(new WaypointSettings(Schedule: schedule, Bedtime: new BedtimeSettings(QuietAfterWrapUp: true)));
        _now = new DateTime(2026, 11, 4, 23, 50, 0);
        using (var connection = new SqliteConnection($"Data Source={Path.Combine(_folder, "waypoint.db")}"))
        {
            connection.Open();
            using var command = connection.CreateCommand();

            // "Remind me before" was chosen for the form. The essay's is one of Waypoint's own nudges.
            command.CommandText = """
                INSERT INTO calendars (id, name, added_at) VALUES (90, 'Made up calendar', '2026-11-01T09:00:00');
                INSERT INTO calendar_events (id, calendar_id, event_uid, title, due_date, due_at, type, nudges) VALUES
                  (901, 90, 'made-up-901', 'Made up essay', '2026-11-05', '2026-11-05T00:30:00.0000000', 'Deadline', 'planned'),
                  (904, 90, 'made-up-904', 'Made up form', '2026-11-05', '2026-11-05T00:30:00.0000000', 'Deadline', 'planned');
                INSERT INTO calendar_type_rules (calendar_id, scope, key, hidden, remind_before, title, created_at)
                VALUES (90, 'series', 'made-up-904', 0, 45, 'Made up form', '2026-11-04T12:00:00');
                INSERT INTO calendar_reminders (event_id, remind_at) VALUES (901, '2026-11-04T23:45:00'), (904, '2026-11-04T23:45:00');
                """;
            command.ExecuteNonQuery();
        }

        Assert.True(worker.BedtimeSchedule.IsQuiet(_now));
        for (var check = 0; check < 3; check++)
        {
            worker.CheckAlerts();
        }

        Assert.Equal("Made up form", Assert.Single(_host.Reminders).Reminder.Item.Title);
    }

    [Fact]
    public void The_briefing_goes_out_once_a_day_and_not_before_its_time()
    {
        var worker = Worker();

        _now = new DateTime(2026, 11, 4, 7, 0, 0);
        worker.CheckAlerts();
        Assert.DoesNotContain(_host.Notices, notice => notice.Title == "Today");

        _now = new DateTime(2026, 11, 4, 8, 0, 0);
        worker.CheckAlerts();
        worker.CheckAlerts();
        Assert.Single(_host.Notices, notice => notice.Title == "Today");

        // A second worker, as after a restart, still knows it went out today.
        Worker().CheckAlerts();
        Assert.Single(_host.Notices, notice => notice.Title == "Today");
    }

    [Fact]
    public async Task The_morning_briefing_is_one_ping_with_safe_to_spend_in_it()
    {
        _database.SetMonthlyBudget(60000);
        var discord = new FakeDiscord(works: true);
        var worker = Worker(WithDiscord, discord);
        worker.StartDiscord();
        _now = new DateTime(2026, 11, 4, 8, 0, 0);

        worker.CheckAlerts();
        await WaitFor(() => discord.PostedTo.Any(url => url.Contains("/channels/alerts/")));
        await worker.WorkSettledAsync().WaitAsync(Waits.Hung);
        await worker.ThreadsSettledAsync().WaitAsync(Waits.Hung);

        lock (discord.PostedTo)
        {
            Assert.Single(discord.PostedTo, url => url.Contains("/channels/alerts/"));
            Assert.DoesNotContain(discord.PostedTo, url => url.Contains("/channels/budget/"));
        }
    }

    [Theory]
    [InlineData(2026, 11, 4, 8, "Today")]
    [InlineData(2026, 11, 8, 18, "Your week")]
    public void A_briefing_that_fails_to_build_is_not_marked_sent_and_goes_out_once_it_can(int year, int month, int day, int hour, string title)
    {
        // Problems are kept rather than thrown, as the app logs them, so every check still runs each round.
        var problems = new List<Exception>();
        var worker = new WaypointWorker(_database, new WaypointSettings(), _folder, _host, problems.Add, new WorkerParts(
            _ => new NoTokens(),
            Clock: () => _now,
            Http: () => new HttpClient(new FakeDiscord(works: false)),
            CaptureSorter: new NullSorter(),
            NudgePlanner: null,
            ConnectGateway: false));
        _now = new DateTime(year, month, day, hour, 30, 0);
        _database.AddByHand(new HandAddedItem(ItemKind.Task, "Made up essay", new DateOnly(2026, 11, 20)), _now);
        SetDueDate("not a date");

        worker.CheckAlerts();
        Assert.DoesNotContain(_host.Notices, notice => notice.Title == title);
        Assert.NotEmpty(problems);

        SetDueDate("2026-11-20");
        worker.CheckAlerts();
        worker.CheckAlerts();
        Assert.Single(_host.Notices, notice => notice.Title == title);

        void SetDueDate(string value)
        {
            using var connection = new SqliteConnection($"Data Source={Path.Combine(_folder, "waypoint.db")};Pooling=False");
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "UPDATE items SET due_date = $value";
            command.Parameters.AddWithValue("$value", value);
            command.ExecuteNonQuery();
        }
    }

    [Fact]
    public void The_weekly_reset_shows_on_the_host_and_goes_out_on_Sunday_evening()
    {
        var worker = Worker();
        _now = new DateTime(2026, 11, 8, 18, 30, 0);

        worker.CheckAlerts();
        worker.CheckAlerts();

        Assert.Single(_host.Resets);
        Assert.Single(_host.Notices, notice => notice.Title == "Your week");
    }

    [Fact]
    public void A_daily_backup_is_made_on_the_first_check()
    {
        var worker = Worker();

        worker.CheckAlerts();

        Assert.NotEmpty(_database.GetBackups());
    }

    [Fact]
    public void A_session_button_is_typed_as_its_words()
    {
        var worker = Worker(WithDiscord, new FakeDiscord(works: true));
        worker.StartDiscord();

        Assert.Equal("Got it", worker.OnButtonPressed("m1", AlertActionKind.DidIt));

        Assert.Contains(_database.GetPendingCaptures(), capture => capture.Text == "did it");
    }

    [Fact]
    public void Discord_waits_for_the_host_to_start_it()
    {
        var worker = Worker(WithDiscord, new FakeDiscord(works: true));

        Assert.NotNull(worker.DiscordSettings);
        Assert.Null(worker.Discord);
        worker.StartDiscord();
        Assert.NotNull(worker.Discord);
        worker.StopDiscord();
        Assert.Null(worker.Discord);
    }

    [Fact]
    public void A_message_from_Discord_is_captured_as_from_Discord()
    {
        var worker = Worker(WithDiscord, new FakeDiscord(works: true));
        worker.StartDiscord();

        worker.OnDiscordMessage(new DiscordMessage("123", "buy stamps", new DateTimeOffset(_now), []));

        var capture = Assert.Single(_database.GetPendingCaptures());
        Assert.Equal("buy stamps", capture.Text);
        Assert.Equal(CaptureOrigin.Discord, capture.Origin);
    }

    [Fact]
    public void The_now_command_offers_the_most_pressing_thing_with_a_start_button()
    {
        AddReminder("call the bank", Morning.AddHours(2));
        var worker = Worker();

        var reply = worker.OnDiscordCommand(new SlashCommand("now", new Dictionary<string, string>()));

        Assert.True(reply.Card.HasStartNext);
        Assert.Contains("call the bank", reply.Card.Title);
    }

    [Fact]
    public void An_unknown_command_answers_privately()
    {
        Assert.True(Worker().OnDiscordCommand(new SlashCommand("nope", new Dictionary<string, string>())).Private);
    }

    [Fact]
    public void Saving_Discord_with_a_bad_id_changes_nothing()
    {
        var worker = Worker();

        var reply = worker.SaveDiscord("not an id", null, null, null, "token");

        Assert.Null(worker.DiscordSettings);
        Assert.DoesNotContain("Saved", reply);
    }

    [Fact]
    public void Connections_say_what_is_not_set_up()
    {
        var connections = Worker().DescribeConnections();

        Assert.Equal(["Discord", "Calendars", "Email"], connections.Select(connection => connection.Name));
        Assert.All(connections, connection => Assert.StartsWith("Not set up", connection.State));

        // The server describes these for the PC's Settings page too, so they point at the page, not a file.
        Assert.Equal("Not set up. Fill it in below.", connections[0].State);
        Assert.Equal("Not set up. Add its app ID below.", connections[2].State);
    }

    [Fact]
    public void Email_set_up_on_the_settings_page_is_used_straight_away()
    {
        var worker = Worker();
        Assert.Null(worker.Outlook);

        var reply = worker.SaveAlertEmail("12345678-abcd-1234-abcd-1234567890ab");

        Assert.Equal("Saved. Choose Connect email in the tray menu to sign in.", reply);
        Assert.NotNull(worker.Outlook);
        Assert.Equal("12345678-abcd-1234-abcd-1234567890ab", worker.OutlookSettings?.ClientId);
        Assert.Equal("Set up, but not signed in yet. Use Connect email in the tray menu.", worker.DescribeConnections()[2].State);

        // A worker started later finds it too, laid over settings.json.
        Assert.Equal("12345678-abcd-1234-abcd-1234567890ab", Worker(new WaypointSettings(Outlook: new OutlookSettings("from-the-file"))).OutlookSettings?.ClientId);
    }

    [Fact]
    public void A_bad_email_app_id_is_turned_down()
    {
        var worker = Worker();

        Assert.Contains("Application (client) ID", worker.SaveAlertEmail("not an id"));
        Assert.Null(worker.Outlook);

        // Cleared on the page, settings.json is used again.
        Assert.Equal("from-the-file", Worker(new WaypointSettings(Outlook: new OutlookSettings("from-the-file"))).OutlookSettings?.ClientId);
    }

    [Fact]
    public async Task Email_is_read_only_once_it_is_set_up()
    {
        var worker = Worker();

        await worker.PollEmailAsync();
        Assert.Equal("Email isn't set up yet. Add its app ID on the Settings page.", await worker.CheckEmailNowAsync());
    }

    private static async Task WaitFor(Func<bool> condition) => Assert.True(await Waits.Until(condition));

    /// <summary>What Waypoint starts on when settings.json is there but has a slip in it.</summary>
    private WaypointSettings BrokenFile()
    {
        var path = Path.Combine(_folder, "settings.json");
        File.WriteAllText(path, "{ \"briefingTime\": ");
        var settings = WaypointSettings.Load(path, out var problem);
        Assert.NotNull(problem);
        return settings;
    }

    [Fact]
    public void Classes_in_a_settings_file_that_cant_be_read_are_taken_in_once_its_repaired()
    {
        Worker(BrokenFile());
        Assert.Null(_database.GetPreference(WaypointDatabase.ScheduleMigrationKey));

        var classes = new ClassSchedule(new DateOnly(2026, 8, 24), new DateOnly(2026, 12, 18),
            [new ClassMeeting("CS 101", "ABC 100", [DayOfWeek.Monday], new TimeOnly(9, 0), new TimeOnly(10, 15), 20)], [], 15);
        var worker = Worker(new WaypointSettings(Schedule: classes));

        Assert.Equal("CS 101", Assert.Single(_database.GetRegularSchedule()).Course);
        Assert.Equal("CS 101", Assert.Single(worker.Schedule.Meetings).Course);
    }

    [Fact]
    public void Wind_down_steps_wait_for_a_settings_file_that_can_be_read()
    {
        // Saved under a step's own name, from before steps had slots. "Evening step" is the other step's name in the file.
        const string Saved = """{"Evening step":false}""";
        _database.SetPreference("bedtime_choices", Saved);

        Worker(BrokenFile());
        Assert.Equal(Saved, _database.GetPreference("bedtime_choices"));

        Worker(new WaypointSettings(Bedtime: new BedtimeSettings(EveningStepName: "Made up tea", WindDownStepName: "Evening step")));
        Assert.Null(_database.GetBedtimeChoices().EveningStep);
        Assert.False(_database.GetBedtimeChoices().WindDownStep);
    }

    [Fact]
    public void The_bedtime_copy_for_a_phone_waits_for_a_settings_file_that_can_be_read()
    {
        Waypoint.Core.Sync.SyncSettingsCopy.Wait(_database);

        Worker(BrokenFile());
        Assert.Null(_database.GetBedtimeChoices().SleepHours);

        Worker(new WaypointSettings(Bedtime: new BedtimeSettings(SleepHours: 7.5)));
        Assert.Equal(7.5, _database.GetBedtimeChoices().SleepHours);

        // Once only, so what's changed in the file later stays the file's to say.
        _database.SetBedtimeChoices(new BedtimeChoices());
        Worker(new WaypointSettings(Bedtime: new BedtimeSettings(SleepHours: 6)));
        Assert.Null(_database.GetBedtimeChoices().SleepHours);
    }

    [Fact]
    public void The_bedtime_reminders_switch_is_used_straight_away_and_after_a_restart()
    {
        var file = new WaypointSettings(Bedtime: new BedtimeSettings(SleepHours: 7));
        var worker = Worker(file);
        var settings = new Waypoint.Core.Remote.LocalSettingsData(_database, worker);
        Assert.True(settings.GetBedtime().Reminders);

        Assert.Equal("Bedtime reminders are off.", settings.SetBedtimeReminders(false).Text);
        Assert.False(worker.BedtimeSchedule.Settings.Reminders);

        // Saving the rest of the section leaves the switch as it is.
        Assert.Null(settings.SetBedtimeChoices(new BedtimeChoices(SleepHours: 8.5)));
        Assert.False(worker.BedtimeSchedule.Settings.Reminders);
        Assert.False(Worker(file).BedtimeSchedule.Settings.Reminders);
    }

    [Fact]
    public void Saving_bedtime_while_the_settings_file_cant_be_read_keeps_only_what_was_changed()
    {
        _database.SetBedtimeChoices(new BedtimeChoices(ReadyMinutes: 45));
        var worker = Worker(BrokenFile());
        var shown = worker.BedtimeSchedule.Settings;

        // The page sends its whole form, filled with the defaults, with only the late check-ins ticked.
        Assert.Null(new Waypoint.Core.Remote.LocalSettingsData(_database, worker).SetBedtimeChoices(new BedtimeChoices(
            shown.SleepHours, shown.ReadyMinutes, null, true, true, [], shown.QuietAfterWrapUp, true, shown.EveningStepName, shown.WindDownStepName)));

        Assert.True(worker.BedtimeSchedule.Settings.LateCheckIns);
        Assert.Equal(new BedtimeChoices(ReadyMinutes: 45, LateCheckIns: true), _database.GetBedtimeChoices());
    }
}
