using System.Globalization;
using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>
/// A class typed into the regular schedule that a calendar link also has (docs/design/general-calendar-plan.md 2.5):
/// it shows and counts once, as the calendar has it that day, and follows the calendar when it cancels or moves it.
/// A made-up class and a fake calendar only.
/// </summary>
public sealed class ClassAndCalendarTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    /// <summary>A Monday a few days off, with the calendar's lecture on the three Mondays before it and the four after.</summary>
    private readonly DateTime _monday;

    private readonly ClassSchedule _schedule;

    public ClassAndCalendarTests()
    {
        _database = new WaypointDatabase(_path);
        var today = DateTime.Today;
        _monday = today.AddDays(((int)DayOfWeek.Monday - (int)today.DayOfWeek + 7) % 7 + 7);
        _database.AddRegularEntry(new ClassMeeting("CS 220", "ABC 100", [DayOfWeek.Monday, DayOfWeek.Wednesday], new TimeOnly(9, 0), new TimeOnly(9, 50), 20), DateTime.Now);
        _schedule = RegularSchedule.ToSchedule(_database.GetRegularSchedule(), null);
        _schedule.Calendar = _database.GetCalendarSlots;
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class FakeCalendar(string body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(body) });
    }

    private static string Local(DateTime time) => time.ToString("yyyyMMdd'T'HHmmss", CultureInfo.InvariantCulture);

    /// <summary>The lecture every Monday from 9:05 to 9:55 in ABC 104, for eight weeks, with <paramref name="extra"/> lines in the series.</summary>
    private string Lecture(string extra = "") =>
        $"BEGIN:VEVENT\r\nUID:cs220\r\nDTSTART:{Local(_monday.AddDays(-21).AddHours(9).AddMinutes(5))}\r\nDTEND:{Local(_monday.AddDays(-21).AddHours(9).AddMinutes(55))}\r\n"
        + $"RRULE:FREQ=WEEKLY;COUNT=8\r\n{extra}SUMMARY:CS 220 Lecture\r\nLOCATION:ABC 104\r\nEND:VEVENT\r\n";

    private static string Once(string uid, string title, DateTime start, DateTime end, string extra = "") =>
        $"BEGIN:VEVENT\r\nUID:{uid}\r\n{extra}DTSTART:{Local(start)}\r\nDTEND:{Local(end)}\r\nSUMMARY:{title}\r\nLOCATION:Made up place\r\nEND:VEVENT\r\n";

    private long _calendar;

    /// <summary>Reads a made-up school calendar holding <paramref name="events"/>, again when it was read before.</summary>
    private async Task Read(string events)
    {
        if (_calendar == 0)
        {
            _calendar = _database.AddCalendar("Made up school", "https://example.test/made-up.ics", EventType.Class, DateTime.Now);
        }

        await new CalendarLinkSync(new HttpClient(new FakeCalendar($"BEGIN:VCALENDAR\r\n{events}END:VCALENDAR\r\n")), _database, readTime: TestLimits.CalendarRead).RefreshAsync(_calendar);
    }

    private long EventId(string uid, DateTime start)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT id FROM calendar_events WHERE event_uid = $uid AND due_date = $day";
        command.Parameters.AddWithValue("$uid", uid);
        command.Parameters.AddWithValue("$day", DateOnly.FromDateTime(start).ToString("O", CultureInfo.InvariantCulture));
        return (long)command.ExecuteScalar()!;
    }

    private DateOnly Day(int offset = 0) => DateOnly.FromDateTime(_monday.AddDays(offset));

    /// <summary>The blocks Week draws on a day: the regular schedule's and the calendars'.</summary>
    private List<WeekEntry> WeekBlocks(DateOnly day)
    {
        var start = WeekLayout.StartOf(day);
        var standIns = WeekLayout.StandIns(_schedule, start);
        return WeekLayout.ClassEntries(_schedule, start)
            .Concat(_database.GetCalendarWeek(start, start.AddDays(6)).Select(item => WeekLayout.CalendarEntry(item, standIns.GetValueOrDefault(item.Id))).OfType<WeekEntry>())
            .Where(entry => entry.Date == day)
            .ToList();
    }

    /// <summary>The same with a filter picked, as the Week page shows it.</summary>
    private List<WeekEntry> WeekBlocks(DateOnly day, ToDoFilter filter)
    {
        var start = WeekLayout.StartOf(day);
        var standIns = WeekLayout.StandIns(_schedule, start);
        return WeekLayout.ClassEntries(_schedule, start).Where(entry => WeekLayout.ShowsClass(filter, entry.Title))
            .Concat(_database.GetCalendarWeek(start, start.AddDays(6))
                .Where(item => WeekLayout.ShowsCalendar(filter, item, (picked, shown) => ToDoFilters.Matches(picked, shown, null, _ => _calendar), standIns))
                .Select(item => WeekLayout.CalendarEntry(item, standIns.GetValueOrDefault(item.Id))).OfType<WeekEntry>())
            .Where(entry => entry.Date == day)
            .ToList();
    }

    private List<DateTime> RemindersFor(long eventId)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT remind_at FROM calendar_reminders WHERE event_id = {eventId} ORDER BY remind_at";
        using var reader = command.ExecuteReader();
        var found = new List<DateTime>();
        while (reader.Read())
        {
            found.Add(DateTimeOffset.Parse(reader.GetString(0), CultureInfo.InvariantCulture).LocalDateTime);
        }

        return found;
    }

    private BedtimePlan Night(DateTime morning) =>
        new BedtimeSchedule(new BedtimeSettings(), _schedule, null, _database.GetFirstCalendarCommitment).GetPlan(morning.AddHours(-4));

    [Fact]
    public async Task A_class_typed_and_in_a_calendar_shows_and_counts_once_as_the_calendar_has_it()
    {
        await Read(Lecture());
        var seven = _monday.AddHours(7);

        // The regular schedule gives the calendar's lecture that day: its title, time and room.
        var only = Assert.Single(_schedule.GetClasses(Day()));
        Assert.Equal(("CS 220 Lecture", _monday.AddHours(9).AddMinutes(5), "ABC 104"), (only.Meeting.Course, only.Start, only.Meeting.Room));
        Assert.Equal(EventId("cs220", _monday), only.CalendarEvent);
        Assert.Equal("CS 220", only.Regular!.Course);

        // Week: one block, the calendar's. Wednesday, which the calendar doesn't have, is the typed class.
        var block = Assert.Single(WeekBlocks(Day()));
        Assert.Equal(("CS 220 Lecture", new TimeOnly(9, 5)), (block.Title, block.Start));
        Assert.Equal(("CS 220", new TimeOnly(9, 0)), (Assert.Single(WeekBlocks(Day(2))).Title, WeekBlocks(Day(2))[0].Start));

        // Next class and the top bar, bedtime, leave-by, busy time and the morning summary: once, at the calendar's time.
        Assert.Equal(_monday.AddHours(9).AddMinutes(5), _schedule.GetNextClass(seven)!.Start);
        var night = Night(_monday);
        Assert.Equal(_monday.AddHours(9).AddMinutes(5), night.FirstClass!.Start);
        Assert.Equal(_monday.AddHours(8).AddMinutes(45), new BedtimeSchedule(new BedtimeSettings(), _schedule).LeaveAt(night));
        var busy = NextAction.Commitments(seven, _schedule, [], [], calendar: _database.GetCalendarWeek(Day(), Day(1)));
        Assert.Equal((_monday.AddHours(8).AddMinutes(45), _monday.AddHours(9).AddMinutes(55)), (Assert.Single(busy).Starts, busy[0].Ends));
        Assert.Equal("Class: CS 220 Lecture at 9:05 AM", Briefing.Build(seven, [], _schedule, null));
        Assert.False(_schedule.IsInClass(_monday.AddHours(9).AddMinutes(2)));
        Assert.True(_schedule.IsInClass(_monday.AddHours(9).AddMinutes(52)));

        // A note started in class still goes to the class as it was typed, which is what its folder is called.
        Assert.Equal("CS 220", ClassLinking.CurrentClass(_schedule, _monday.AddHours(9).AddMinutes(10))!.Meeting.Course);
    }

    [Fact]
    public async Task A_class_only_the_calendar_has_is_on_the_morning_summary_until_its_done_or_shows_as_a_typed_item()
    {
        await Read(Lecture() + Once("lab", "BIO 110 Lab", _monday.AddHours(14), _monday.AddHours(16)));
        var seven = _monday.AddHours(7);
        const string Both = "Class: CS 220 Lecture at 9:05 AM, BIO 110 Lab at 2:00 PM";
        Assert.Equal(Both, Briefing.Build(seven, [], _schedule, null));

        // Typed as well, the item is listed instead, and the class comes back when the item goes.
        void Set(string change)
        {
            using var connection = new SqliteConnection($"Data Source={_path}");
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = $"UPDATE calendar_events SET {change} WHERE event_uid = 'lab'";
            Assert.Equal(1, command.ExecuteNonQuery());
        }

        const string OnlyLecture = "Class: CS 220 Lecture at 9:05 AM";
        var typed = _database.AddByHand(new HandAddedItem(ItemKind.Reminder, "BIO 110 Lab", Day()), DateTime.Now).Item!;
        Set($"matched_item_id = {typed.Id}, match_source = 'auto'");
        Assert.Equal(OnlyLecture, Briefing.Build(seven, [], _schedule, null));
        Set("match_source = 'refused'");
        Assert.Equal(Both, Briefing.Build(seven, [], _schedule, null));
        Set("done = 1");
        Assert.Equal(OnlyLecture, Briefing.Build(seven, [], _schedule, null));
    }

    [Fact]
    public async Task Week_with_the_class_filter_picked_shows_the_class_once_on_every_day_it_meets()
    {
        // The calendar's lecture has no group of its own, so only the typed class ties it to "CS 220".
        await Read(Lecture() + Once("fair", "Made up fair", _monday.AddHours(13), _monday.AddHours(14)));
        var own = new ToDoFilter(1, "CS 220", FilterSource.Group, "CS 220", 0);
        var school = new ToDoFilter(2, "Made up other school", FilterSource.Calendar, null, 1, Calendar: _calendar + 1, Groups: ["CS 220"]);
        var other = new ToDoFilter(3, "MATH 221", FilterSource.Group, "MATH 221", 2);
        var personal = new ToDoFilter(4, "Personal", FilterSource.Personal, null, 3);

        foreach (var filter in new[] { own, school })
        {
            var monday = Assert.Single(WeekBlocks(Day(), filter));
            Assert.Equal(("CS 220 Lecture", new TimeOnly(9, 5)), (monday.Title, monday.Start));
            var wednesday = Assert.Single(WeekBlocks(Day(2), filter));
            Assert.Equal(("CS 220", new TimeOnly(9, 0)), (wednesday.Title, wednesday.Start));
        }

        // Another class's filter and Personal show neither, as on the days the class is only typed.
        Assert.Empty(WeekBlocks(Day(), other));
        Assert.Empty(WeekBlocks(Day(2), other));
        Assert.Empty(WeekBlocks(Day(), personal));

        // An event that carries the group itself is still there once.
        await Read(Lecture().Replace("SUMMARY:CS 220 Lecture", "SUMMARY:Lecture [CS 220]", StringComparison.Ordinal));
        Assert.Equal("CS 220", _database.GetCalendarWeek(Day(), Day()).Single().Course);
        Assert.Single(WeekBlocks(Day(), own));
    }

    [Fact]
    public async Task One_time_to_leave_alert_for_the_class_using_the_longer_of_the_two_ways_there()
    {
        await Read(Lecture());

        // The calendar has no Time to leave: the typed class's 20 minutes are kept.
        var tracker = new ClassAlertTracker(_schedule, _database.GetCalendarLeaves);
        Assert.Null(tracker.Check(_monday.AddHours(8).AddMinutes(29)));
        var alert = tracker.Check(_monday.AddHours(8).AddMinutes(45))!;
        Assert.Equal((ClassAlertStage.LeaveNow, _monday.AddHours(8).AddMinutes(45)), (alert.Stage, alert.LeaveAt));
        tracker.Acknowledge(alert.Class);
        Assert.Null(tracker.Check(_monday.AddHours(8).AddMinutes(50)));

        // The calendar asks for 30: one alert still, for 8:35, and seeing it ends it.
        _database.SetCalendarOptions(_calendar, EventType.Class, 30, reminders: true, leaveAlerts: true);
        tracker = new ClassAlertTracker(_schedule, _database.GetCalendarLeaves);
        alert = tracker.Check(_monday.AddHours(8).AddMinutes(35))!;
        Assert.Equal((ClassAlertStage.LeaveNow, _monday.AddHours(8).AddMinutes(35)), (alert.Stage, alert.LeaveAt));
        tracker.Acknowledge(alert.Class);
        Assert.Null(tracker.Check(_monday.AddHours(8).AddMinutes(46)));
        Assert.Null(tracker.Check(_monday.AddHours(8).AddMinutes(59)));
    }

    [Fact]
    public async Task Each_overlapping_calendar_class_alerts_and_the_one_to_leave_for_first_comes_first()
    {
        // The seminar is 10 minutes away at 1:00. The lab starts later, at 1:20, but is an hour away.
        await Read(Once("seminar", "Made up seminar", _monday.AddHours(13), _monday.AddHours(14)));
        _database.SetCalendarOptions(_calendar, EventType.Class, 10, reminders: true, leaveAlerts: true);
        var other = _database.AddCalendar("Made up other school", "https://example.test/other.ics", EventType.Class, DateTime.Now);
        var lab = Once("lab", "Made up lab", _monday.AddHours(13).AddMinutes(20), _monday.AddHours(15));
        await new CalendarLinkSync(new HttpClient(new FakeCalendar($"BEGIN:VCALENDAR\r\n{lab}END:VCALENDAR\r\n")), _database, readTime: TestLimits.CalendarRead).RefreshAsync(other);
        _database.SetCalendarOptions(other, EventType.Class, 60, reminders: true, leaveAlerts: true);

        var tracker = new ClassAlertTracker(_schedule, _database.GetCalendarLeaves);
        var said = new List<(string, ClassAlertStage, DateTime)>();
        for (var now = _monday.AddHours(11); now < _monday.AddHours(14); now = now.AddMinutes(1))
        {
            if (tracker.Check(now) is { } alert)
            {
                said.Add((alert.Class.Meeting.Course, alert.Stage, now));
                if (alert.Stage == ClassAlertStage.LeaveNow)
                {
                    tracker.Acknowledge(alert.Class);
                }
            }
        }

        Assert.Equal(
            [
                ("Made up lab", ClassAlertStage.Warning, _monday.AddHours(12).AddMinutes(5)),
                ("Made up lab", ClassAlertStage.LeaveNow, _monday.AddHours(12).AddMinutes(20)),
                ("Made up seminar", ClassAlertStage.Warning, _monday.AddHours(12).AddMinutes(35)),
                ("Made up seminar", ClassAlertStage.LeaveNow, _monday.AddHours(12).AddMinutes(50)),
            ],
            said);
    }

    [Fact]
    public async Task An_appointment_keeps_time_to_leave_when_its_calendars_reminders_are_off()
    {
        var at = _monday.AddHours(14);
        await Read(Once("dentist", "Made up dentist", at, at.AddHours(1)));
        var dentist = EventId("dentist", _monday);
        _database.CorrectSeries(dentist, EventType.Appointment, hide: false, DateTime.Now);
        List<DateTime> Leaves()
        {
            var tracker = new ClassAlertTracker(_schedule, _database.GetCalendarLeaves);
            var found = new List<DateTime>();
            for (var now = at.AddHours(-2); now < at; now = now.AddMinutes(1))
            {
                if (tracker.Check(now) is { Stage: ClassAlertStage.LeaveNow } alert)
                {
                    found.Add(now);
                    tracker.Acknowledge(alert.Class);
                }
            }

            return found;
        }

        bool Reminded() => _database.GetDueReminders(at.AddMinutes(-1)).Any(due => due.Message == "Time to leave");

        // Reminders on: Time to leave is one of them, and the only one.
        _database.SetCalendarOptions(_calendar, EventType.Class, 30, reminders: true, leaveAlerts: true);
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        Assert.True(Reminded());
        Assert.Empty(Leaves());

        // Reminders off: it still comes, once.
        _database.SetCalendarOptions(_calendar, EventType.Class, 30, reminders: false, leaveAlerts: true);
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        Assert.False(Reminded());
        Assert.Equal([at.AddMinutes(-30)], Leaves());

        // In the regular schedule too, with a shorter way there: still once, for the longer way.
        _database.AddRegularEntry(new ClassMeeting("Made up dentist", "", [DayOfWeek.Monday], new TimeOnly(14, 0), new TimeOnly(15, 0), 20, EventType.Appointment), DateTime.Now);
        _schedule.Use(RegularSchedule.ToSchedule(_database.GetRegularSchedule(), null));
        Assert.Equal([at.AddMinutes(-30)], Leaves());

        // Time to leave off for both: nothing.
        _database.UpdateRegularEntry(_database.GetRegularSchedule().Single(entry => entry.Course == "Made up dentist") with { LeaveAlerts = false });
        _schedule.Use(RegularSchedule.ToSchedule(_database.GetRegularSchedule(), null));
        _database.SetCalendarOptions(_calendar, EventType.Class, 30, reminders: false, leaveAlerts: false);
        Assert.Empty(Leaves());
    }

    [Fact]
    public async Task A_typed_appointment_a_calendar_also_has_alerts_once_for_getting_there_and_once_for_time_to_leave()
    {
        var at = _monday.AddHours(15);
        var evening = _monday.AddDays(-1).AddHours(19);
        await Read(Once("physio", "Made up physio", at, at.AddMinutes(45)));
        var physio = EventId("physio", _monday);
        _database.CorrectSeries(physio, EventType.Appointment, hide: false, DateTime.Now);

        // Only in the calendar: the evening before, and 30 minutes before it starts.
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        Assert.Equal([evening, at.AddMinutes(-30)], RemindersFor(physio));

        // Typed too, 20 minutes away with Time to leave: the schedule says when to get going, so the calendar keeps only the evening before.
        _database.AddRegularEntry(new ClassMeeting("Made up physio", "Made up clinic", [DayOfWeek.Monday], new TimeOnly(15, 0), new TimeOnly(15, 45), 20, EventType.Appointment), DateTime.Now);
        _schedule.Use(RegularSchedule.ToSchedule(_database.GetRegularSchedule(), null));
        _database.RegularScheduleChanged();
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        Assert.Equal([evening], RemindersFor(physio));

        var tracker = new ClassAlertTracker(_schedule, _database.GetCalendarLeaves);
        Assert.Null(tracker.Check(at.AddMinutes(-36)));
        var warning = tracker.Check(at.AddMinutes(-35))!;
        Assert.Equal((ClassAlertStage.Warning, at.AddMinutes(-20)), (warning.Stage, warning.LeaveAt));
        Assert.Null(tracker.Check(at.AddMinutes(-30)));
        var leave = tracker.Check(at.AddMinutes(-20))!;
        Assert.Equal((ClassAlertStage.LeaveNow, "Made up physio"), (leave.Stage, leave.Class.Meeting.Course));

        // The calendar has its own, longer way there with Time to leave: still one alert, for the longer way.
        _database.SetCalendarOptions(_calendar, EventType.Class, 30, reminders: true, leaveAlerts: true);
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        Assert.Equal([evening], RemindersFor(physio));
        tracker = new ClassAlertTracker(_schedule, _database.GetCalendarLeaves);
        leave = tracker.Check(at.AddMinutes(-30))!;
        Assert.Equal((ClassAlertStage.LeaveNow, at.AddMinutes(-30)), (leave.Stage, leave.LeaveAt));

        // With Time to leave off for the typed one, the calendar's own comes back.
        var typed = _database.GetRegularSchedule().Single(entry => entry.Course == "Made up physio");
        _database.UpdateRegularEntry(typed with { LeaveAlerts = false });
        _schedule.Use(RegularSchedule.ToSchedule(_database.GetRegularSchedule(), null));
        _database.RegularScheduleChanged();
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        Assert.Equal([evening, at.AddMinutes(-30)], RemindersFor(physio));
        _database.UpdateRegularEntry(typed);
        _schedule.Use(RegularSchedule.ToSchedule(_database.GetRegularSchedule(), null));
        _database.RegularScheduleChanged();

        // A reminder whose time has come may be a card that's still up, so a schedule change leaves it for Remind me again.
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        _database.RegularScheduleChanged(evening.AddMinutes(1));
        Assert.Equal([evening], RemindersFor(physio));
        Write("DELETE FROM calendar_reminders");

        // Remind me before on the series is the user's own, and is never dropped.
        _database.SetRemindBefore(physio, 60, DateTime.Now);
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        Assert.Equal([at.AddMinutes(-60)], RemindersFor(physio));
        _database.RegularScheduleChanged();
        _database.PlanCalendarReminders(DateTime.Now, _schedule);
        Assert.Equal([at.AddMinutes(-60)], RemindersFor(physio));
    }

    [Fact]
    public async Task Week_draws_a_calendar_class_with_no_end_as_long_as_the_typed_class_and_the_morning_names_it_once()
    {
        // The lecture has only a start, and the midterm a week later is in the lecture's slot, also with only a start.
        var exam = _monday.AddDays(7).AddHours(9);
        await Read($"BEGIN:VEVENT\r\nUID:cs220\r\nDTSTART:{Local(_monday.AddHours(9).AddMinutes(5))}\r\nSUMMARY:CS 220 Lecture\r\nEND:VEVENT\r\n"
            + $"BEGIN:VEVENT\r\nUID:midterm\r\nDTSTART:{Local(exam)}\r\nSUMMARY:CS 220 Midterm\r\nEND:VEVENT\r\n"
            + Once("physio", "Made up physio", exam.AddHours(6), exam.AddHours(6).AddMinutes(45)));
        _database.CorrectSeries(EventId("midterm", exam), EventType.Exam, hide: false, DateTime.Now);
        _database.CorrectSeries(EventId("physio", exam), EventType.Appointment, hide: false, DateTime.Now);
        _database.AddRegularEntry(new ClassMeeting("Made up physio", "", [DayOfWeek.Monday], new TimeOnly(15, 0), new TimeOnly(15, 45), 0, EventType.Appointment), DateTime.Now);
        _schedule.Use(RegularSchedule.ToSchedule(_database.GetRegularSchedule(), null));

        // Everywhere else the lecture lasts the typed class's 50 minutes, and Week draws it so too.
        Assert.Equal(new TimeOnly(9, 55), Assert.Single(_schedule.GetClasses(Day()), found => found.CalendarEvent is not null).Meeting.End);
        var lecture = Assert.Single(WeekBlocks(Day()), block => block.Title == "CS 220 Lecture");
        Assert.Equal((new TimeOnly(9, 5), new TimeOnly(9, 55), WeekBlockKind.Class), (lecture.Start, lecture.End, lecture.Kind));
        var midterm = Assert.Single(WeekBlocks(Day(7)), block => block.Title == "CS 220 Midterm");
        Assert.Equal((new TimeOnly(9, 0), new TimeOnly(9, 50)), (midterm.Start, midterm.End));

        // The morning summary names the midterm and the appointment once each, where the schedule has them.
        Assert.Equal("Also on your schedule: CS 220 Midterm at 9:00 AM, Made up physio at 3:00 PM",
            Briefing.Build(_monday.AddDays(7).AddHours(7), _database.GetOpenItems(Day(7)), _schedule, null));

        // An event with no end that is nobody's class is still an hour.
        await Read($"BEGIN:VEVENT\r\nUID:talk\r\nDTSTART:{Local(_monday.AddHours(13))}\r\nSUMMARY:Made up talk\r\nEND:VEVENT\r\n");
        var talk = Assert.Single(WeekBlocks(Day()), block => block.Title == "Made up talk");
        Assert.Equal(new TimeOnly(14, 0), talk.End);
    }

    [Fact]
    public async Task A_dentist_appointment_during_class_leaves_both_side_by_side()
    {
        await Read(Once("dentist", "Made up dentist", _monday.AddHours(9).AddMinutes(15), _monday.AddHours(10)));
        _database.CorrectSeries(EventId("dentist", _monday), EventType.Appointment, hide: false, DateTime.Now);

        Assert.Equal("CS 220", Assert.Single(_schedule.GetClasses(Day())).Meeting.Course);
        var blocks = WeekBlocks(Day());
        Assert.Equal(["CS 220", "Made up dentist"], blocks.Select(block => block.Title).Order());
        var placed = WeekLayout.Place(blocks, TimeSpan.FromMinutes(30));
        Assert.All(placed, block => Assert.Equal(2, block.Columns));
        Assert.Equal([0, 1], placed.Select(block => block.Column).Order());
        Assert.Equal(2, NextAction.Commitments(_monday.AddHours(7), _schedule, [], [], calendar: _database.GetCalendarWeek(Day(), Day())).Count);
    }

    [Fact]
    public async Task A_class_the_calendar_cancels_is_gone_that_day_and_back_when_the_calendar_puts_it_back()
    {
        await Read(Lecture());
        Assert.Single(_schedule.GetClasses(Day()));

        // One Monday taken out of the series, as a calendar writes a canceled class.
        await Read(Lecture($"EXDATE:{Local(_monday.AddHours(9).AddMinutes(5))}\r\n"));

        Assert.Empty(_schedule.GetClasses(Day()));
        Assert.Empty(WeekBlocks(Day()));
        Assert.Equal(_monday.AddDays(2).AddHours(9), _schedule.GetNextClass(_monday.AddHours(7))!.Start);
        Assert.Null(Night(_monday).FirstClass);
        Assert.Empty(NextAction.Commitments(_monday.AddHours(7), _schedule, [], [], calendar: _database.GetCalendarWeek(Day(), Day())));
        Assert.Equal("Nothing on the schedule today.", Briefing.Build(_monday.AddHours(7), [], _schedule, null));
        Assert.Null(new ClassAlertTracker(_schedule, _database.GetCalendarLeaves).Check(_monday.AddHours(8).AddMinutes(45)));
        Assert.False(_schedule.IsInClass(_monday.AddHours(9).AddMinutes(20)));

        // The week after is untouched.
        Assert.Equal("CS 220 Lecture", Assert.Single(_schedule.GetClasses(Day(7))).Meeting.Course);

        // The same with the one meeting marked canceled.
        await Read(Lecture() + Once("cs220", "CS 220 Lecture", _monday.AddHours(9).AddMinutes(5), _monday.AddHours(9).AddMinutes(55),
            $"RECURRENCE-ID:{Local(_monday.AddHours(9).AddMinutes(5))}\r\nSTATUS:CANCELLED\r\n"));
        Assert.Empty(_schedule.GetClasses(Day()));

        await Read(Lecture());
        Assert.Equal("CS 220 Lecture", Assert.Single(_schedule.GetClasses(Day())).Meeting.Course);
    }

    [Fact]
    public async Task A_class_the_calendar_moves_shows_once_at_its_new_time()
    {
        // Monday's lecture is moved to Tuesday at 8.
        var tuesday = _monday.AddDays(1);
        await Read(Lecture() + Once("cs220", "CS 220 Lecture", tuesday.AddHours(8), tuesday.AddHours(8).AddMinutes(50),
            $"RECURRENCE-ID:{Local(_monday.AddHours(9).AddMinutes(5))}\r\n"));

        Assert.Empty(_schedule.GetClasses(Day()));
        Assert.Empty(WeekBlocks(Day()));
        Assert.Null(Night(_monday).FirstClass);
        var moved = Assert.Single(WeekBlocks(Day(1)));
        Assert.Equal(("CS 220 Lecture", new TimeOnly(8, 0), WeekBlockKind.Class), (moved.Title, moved.Start, moved.Kind));
        Assert.Equal(tuesday.AddHours(8), Night(tuesday).FirstClass!.Start);

        // The same feed under a second calendar link has the moved meeting twice. It's still one class.
        var once = _schedule.Calendar;
        _schedule.Calendar = (first, last) => _database.GetCalendarSlots(first, last).SelectMany(slot => new[] { slot, slot with { EventId = slot.EventId + 1000 } }).ToList();
        Assert.Single(_schedule.GetClasses(Day(1)));
        _schedule.Calendar = once;

        // It is still the typed class: its 20 minutes to get there count, and Time to leave comes at its new time.
        var busy = Assert.Single(NextAction.Commitments(_monday.AddHours(12), _schedule, [], [], calendar: _database.GetCalendarWeek(Day(), Day(1))));
        Assert.Equal((tuesday.AddHours(7).AddMinutes(40), tuesday.AddHours(8).AddMinutes(50)), (busy.Starts, busy.Ends));
        var only = Assert.Single(_schedule.GetClasses(Day(1)));
        Assert.Equal(("CS 220 Lecture", tuesday.AddHours(8), "CS 220", EventId("cs220", tuesday)), (only.Meeting.Course, only.Start, only.Regular!.Course, only.CalendarEvent));
        Assert.Equal(tuesday.AddHours(8), _schedule.GetNextClass(_monday.AddHours(7), meeting => meeting.GetsLeaveAlerts)!.Start);
        var tracker = new ClassAlertTracker(_schedule, _database.GetCalendarLeaves);
        Assert.Null(tracker.Check(_monday.AddHours(8).AddMinutes(45)));
        Assert.Equal(ClassAlertStage.Warning, tracker.Check(tuesday.AddHours(7).AddMinutes(25))!.Stage);
        var leave = tracker.Check(tuesday.AddHours(7).AddMinutes(40))!;
        Assert.Equal((ClassAlertStage.LeaveNow, tuesday.AddHours(7).AddMinutes(40)), (leave.Stage, leave.LeaveAt));
        Assert.Equal(tuesday.AddHours(7).AddMinutes(40), new BedtimeSchedule(new BedtimeSettings(), _schedule).LeaveAt(Night(tuesday)));
        Assert.True(_schedule.IsInClass(tuesday.AddHours(8).AddMinutes(20)));

        // The weeks around it are as before.
        Assert.Equal(_monday.AddDays(7).AddHours(9).AddMinutes(5), Assert.Single(_schedule.GetClasses(Day(7))).Start);
        Assert.Empty(_schedule.GetClasses(Day(8)));
    }

    [Fact]
    public void An_events_key_says_when_its_series_first_had_it()
    {
        Assert.Equal(new DateTime(2026, 12, 7, 9, 0, 0), SameCommitment.OriginalStart("20261207T090000"));
        Assert.Equal(new DateTime(2026, 12, 7, 15, 0, 0, DateTimeKind.Utc).ToLocalTime(), SameCommitment.OriginalStart("20261207T150000Z"));
        Assert.Null(SameCommitment.OriginalStart(""));
        Assert.Null(SameCommitment.OriginalStart(null));
        Assert.Null(SameCommitment.OriginalStart("20261207"));
        Assert.Null(SameCommitment.OriginalStart("made up"));
    }

    [Fact]
    public async Task Hiding_the_calendars_series_or_removing_the_calendar_brings_the_typed_class_back()
    {
        await Read(Lecture());
        Assert.Equal("CS 220 Lecture", Assert.Single(_schedule.GetClasses(Day())).Meeting.Course);

        var hidden = _database.CorrectSeries(EventId("cs220", _monday), null, hide: true, DateTime.Now)!;
        Assert.Equal("CS 220", Assert.Single(_schedule.GetClasses(Day())).Meeting.Course);
        Assert.Equal("CS 220", Assert.Single(WeekBlocks(Day())).Title);

        _database.UndoCorrection(hidden, DateTime.Now);
        Assert.Equal("CS 220 Lecture", Assert.Single(_schedule.GetClasses(Day())).Meeting.Course);

        _database.RemoveCalendar(_calendar, DateTime.Now);
        Assert.Equal("CS 220", Assert.Single(_schedule.GetClasses(Day())).Meeting.Course);
    }

    [Fact]
    public async Task A_calendar_event_marked_done_counts_for_nothing_and_the_typed_class_does_not_come_back_in_its_place()
    {
        await Read(Lecture());
        _database.SetDone(_database.GetCalendarWeek(Day(), Day()).Single(), true);

        Assert.True(Assert.Single(_database.GetCalendarSlots(Day(), Day())).Gone);
        Assert.Empty(_schedule.GetClasses(Day()));
        Assert.Empty(WeekBlocks(Day()).Where(block => block.Item?.Done != true));
        Assert.Null(Night(_monday).FirstClass);
    }

    [Fact]
    public async Task The_calendars_events_come_as_slots_without_deadlines_and_whole_day_events()
    {
        await Read(Lecture()
            + Once("paper", "Paper 2 due", _monday.AddHours(23).AddMinutes(59), _monday.AddHours(23).AddMinutes(59))
            + $"BEGIN:VEVENT\r\nUID:fair\r\nDTSTART;VALUE=DATE:{_monday:yyyyMMdd}\r\nSUMMARY:Made up fair\r\nEND:VEVENT\r\n");
        _database.CorrectSeries(EventId("paper", _monday), EventType.Deadline, hide: false, DateTime.Now);

        var slot = Assert.Single(_database.GetCalendarSlots(Day(), Day()));

        Assert.Equal(("CS 220 Lecture", _monday.AddHours(9).AddMinutes(5), _monday.AddHours(9).AddMinutes(55), "ABC 104", EventType.Class, false),
            (slot.Title, slot.Start, slot.End, slot.Place, slot.Type, slot.Gone));
        Assert.Equal(8, _database.GetCalendarSlots(Day(-30), Day(60)).Count);
    }

    [Fact]
    public async Task The_study_window_works_around_what_a_calendar_has_for_as_long_as_it_lasts()
    {
        var tuesday = _monday.AddDays(1);
        await Read(Once("lab", "Made up lab", tuesday.AddHours(10), tuesday.AddHours(13))
            + Once("desk", "Made up desk shift", tuesday.AddHours(13).AddMinutes(45), tuesday.AddHours(15))
            + Once("advising", "Made up advising", tuesday.AddHours(15), tuesday.AddHours(17)));
        _database.CorrectSeries(EventId("desk", tuesday), EventType.Shift, hide: false, DateTime.Now);
        _database.CorrectSeries(EventId("advising", tuesday), EventType.Appointment, hide: false, DateTime.Now);
        _database.SetCalendarOptions(_calendar, EventType.Class, travelMinutes: 15, reminders: true, leaveAlerts: false);
        var exam = new StoredItem(1, ItemKind.Exam, "Made up midterm", Day(3), null, false);

        (DateTime Start, DateTime End)? Window(DateTime now) =>
            StudyWindows.ForToday(now, [exam], _schedule, [], null) is { } study ? (study.Start, study.End) : null;

        // The lab is three hours with a quarter of an hour each way, and the shift, worked from home, has no way there.
        Assert.Equal((tuesday.AddHours(8), tuesday.AddHours(9)), Window(tuesday.AddHours(7)));
        Assert.Equal((tuesday.AddHours(13).AddMinutes(15), tuesday.AddHours(13).AddMinutes(45)), Window(tuesday.AddHours(9).AddMinutes(20)));
        Assert.Equal((tuesday.AddHours(17).AddMinutes(15), tuesday.AddHours(18).AddMinutes(15)), Window(tuesday.AddHours(14)));

        // One the user checked off is free time again.
        _database.SetDone(_database.GetCalendarWeek(Day(1), Day(1)).Single(item => item.Title == "Made up advising"), true);
        Assert.Equal((tuesday.AddHours(15), tuesday.AddHours(16)), Window(tuesday.AddHours(14)));
    }

    private int _reads;

    /// <summary>The schedule as the running app has it: the calendars' events kept until the database says they changed.</summary>
    private void KeepCalendar()
    {
        _schedule.Calendar = (first, last) =>
        {
            Interlocked.Increment(ref _reads);
            return _database.GetCalendarSlots(first, last);
        };
        _schedule.CalendarStamp = _database.CalendarChangeStamp;
    }

    private string? ClassOn(int offset = 0) => _schedule.GetClasses(Day(offset)).SingleOrDefault()?.Meeting.Course;

    private void Write(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        Assert.Equal(1, command.ExecuteNonQuery());
    }

    [Fact]
    public async Task The_calendars_events_are_read_once_for_every_schedule_question_until_something_changes()
    {
        await Read(Lecture());
        KeepCalendar();

        // What the top bar, the alert check, Week and bedtime ask, over and over.
        for (var round = 0; round < 20; round++)
        {
            Assert.True(_schedule.IsInClass(_monday.AddHours(9).AddMinutes(10)));
            Assert.Equal("CS 220 Lecture", _schedule.GetNextClass(_monday.AddHours(7))!.Meeting.Course);
            Assert.Equal("CS 220 Lecture", ClassOn());
            Assert.Equal("CS 220", _schedule.GetFirstClass(Day(2))!.Meeting.Course);
            Assert.Single(WeekBlocks(Day()));
            Assert.NotNull(Night(_monday).FirstClass);
            Assert.Null(new ClassAlertTracker(_schedule, _database.GetCalendarLeaves).Check(_monday.AddHours(7)));
        }

        Assert.Equal(1, _reads);

        // A change is read once more, and then kept again.
        _database.RenameCalendar(_calendar, "Made up college");
        Assert.Equal("CS 220 Lecture", ClassOn());
        Assert.Equal("CS 220 Lecture", ClassOn(7));
        Assert.Equal(2, _reads);
    }

    [Fact]
    public async Task The_kept_events_follow_a_matched_typed_item_being_cancelled_or_put_back()
    {
        await Read(Lecture() + Once("lab", "BIO 110 Lab", _monday.AddHours(14), _monday.AddHours(16)));
        var seven = _monday.AddHours(7);
        const string Both = "Class: CS 220 Lecture at 9:05 AM, BIO 110 Lab at 2:00 PM";
        const string OnlyLecture = "Class: CS 220 Lecture at 9:05 AM";
        var typed = _database.AddByHand(new HandAddedItem(ItemKind.Reminder, "BIO 110 Lab", Day()), DateTime.Now).Item!;
        var other = _database.AddByHand(new HandAddedItem(ItemKind.Reminder, "Made up errand", Day()), DateTime.Now).Item!;
        Write($"UPDATE calendar_events SET matched_item_id = {typed.Id}, match_source = 'auto' WHERE event_uid = 'lab'");
        KeepCalendar();
        Assert.Equal(OnlyLecture, Briefing.Build(seven, [], _schedule, null));
        var stamp = _database.CalendarChangeStamp();

        // Anything else on To do leaves the kept events alone.
        Write($"UPDATE items SET canceled = 1 WHERE id = {other.Id}");
        Write($"UPDATE items SET title = 'BIO 110 Lab, room 12' WHERE id = {typed.Id}");
        _database.DeleteItem(other, DateTime.Now);
        Assert.Equal(stamp, _database.CalendarChangeStamp());
        Assert.Equal(OnlyLecture, Briefing.Build(seven, [], _schedule, null));

        Write($"UPDATE items SET canceled = 1 WHERE id = {typed.Id}");
        Assert.Equal(Both, Briefing.Build(seven, [], _schedule, null));
        Write($"UPDATE items SET canceled = 0 WHERE id = {typed.Id}");
        Assert.Equal(OnlyLecture, Briefing.Build(seven, [], _schedule, null));
    }

    [Fact]
    public async Task Week_reads_the_calendars_once_even_when_nothing_says_whether_they_changed()
    {
        await Read(Lecture());
        KeepCalendar();
        _schedule.CalendarStamp = null;

        Assert.Equal("CS 220", Assert.Single(WeekLayout.ClassEntries(_schedule, WeekLayout.StartOf(Day()))).Title);
        Assert.Equal(1, _reads);
        Assert.Single(WeekLayout.StandIns(_schedule, WeekLayout.StartOf(Day())));
        Assert.Equal(2, _reads);

        // Nothing is kept on the word of a stamp that can't be read: each question reads for itself.
        _schedule.CalendarStamp = () => null;
        Assert.Equal("CS 220 Lecture", ClassOn());
        Assert.Equal("CS 220 Lecture", ClassOn());
        Assert.Equal(4, _reads);
    }

    [Fact]
    public async Task Kept_calendar_events_are_never_old_after_a_read_a_correction_done_a_setting_or_a_sync()
    {
        await Read(Lecture());
        KeepCalendar();
        Assert.Equal("CS 220 Lecture", ClassOn());

        // A calendar read: the lecture is renamed, and then called off that Monday.
        await Read(Lecture().Replace("SUMMARY:CS 220 Lecture", "SUMMARY:CS 220 Lecture B", StringComparison.Ordinal));
        Assert.Equal("CS 220 Lecture B", ClassOn());
        await Read(Lecture($"EXDATE:{Local(_monday.AddHours(9).AddMinutes(5))}\r\n"));
        Assert.Null(ClassOn());
        Assert.Equal("CS 220 Lecture", ClassOn(7));
        await Read(Lecture());
        Assert.Equal("CS 220 Lecture", ClassOn());

        // A correction, and taking it back.
        var hidden = _database.CorrectSeries(EventId("cs220", _monday), null, hide: true, DateTime.Now)!;
        Assert.Equal("CS 220", ClassOn());
        _database.UndoCorrection(hidden, DateTime.Now);
        Assert.Equal("CS 220 Lecture", ClassOn());

        // Done, and not done after all.
        _database.SetDone(_database.GetCalendarWeek(Day(), Day()).Single(), true);
        Assert.Null(ClassOn());
        Assert.False(_schedule.IsInClass(_monday.AddHours(9).AddMinutes(10)));
        _database.SetDone(_database.GetCalendarWeek(Day(), Day()).Single(), false);
        Assert.Equal("CS 220 Lecture", ClassOn());
        Assert.True(_schedule.IsInClass(_monday.AddHours(9).AddMinutes(10)));

        // Anything else that writes, as a sync from the phone does: straight to the tables on a connection of its own.
        var id = EventId("cs220", _monday);
        Write($"UPDATE calendar_events SET canceled = 1 WHERE id = {id}");
        Assert.Null(ClassOn());
        Write($"UPDATE calendar_events SET canceled = 0, title = 'CS 220 Lecture C' WHERE id = {id}");
        Assert.Equal("CS 220 Lecture C", ClassOn());
        Write($"DELETE FROM calendar_events WHERE id = {id}");
        Assert.Null(ClassOn());

        // The calendar taken away.
        _database.RemoveCalendar(_calendar, DateTime.Now);
        Assert.Equal("CS 220", ClassOn());
        _database.RestoreCalendar(_calendar);
        Assert.Null(ClassOn());
    }

    [Fact]
    public async Task Kept_calendar_events_follow_the_calendars_settings_and_the_typed_schedule()
    {
        var at = _monday.AddDays(1).AddHours(15);
        await Read(Once("physio", "Made up physio", at, at.AddMinutes(45)));
        _database.CorrectSeries(EventId("physio", at), EventType.Appointment, hide: false, DateTime.Now);
        KeepCalendar();
        Assert.Empty(_schedule.GetClasses(Day(1)));

        // Typed too, 20 minutes away: the kept events are matched to the schedule as it is now.
        _database.AddRegularEntry(new ClassMeeting("Made up physio", "Made up clinic", [DayOfWeek.Tuesday], new TimeOnly(15, 0), new TimeOnly(15, 45), 20, EventType.Appointment), DateTime.Now);
        _schedule.Use(RegularSchedule.ToSchedule(_database.GetRegularSchedule(), null));
        var physio = Assert.Single(_schedule.GetClasses(Day(1)));
        Assert.Equal((EventId("physio", at), 20), (physio.CalendarEvent, physio.Meeting.TravelMinutes));
        Assert.Equal(1, _reads);

        // The calendar's own, longer way there, with its Time to leave on.
        _database.SetCalendarOptions(_calendar, EventType.Class, travelMinutes: 35, reminders: true, leaveAlerts: true);
        Assert.Equal(35, Assert.Single(_schedule.GetClasses(Day(1))).Meeting.TravelMinutes);
        _database.SetCalendarOptions(_calendar, EventType.Class, travelMinutes: 35, reminders: true, leaveAlerts: false);
        Assert.Equal(20, Assert.Single(_schedule.GetClasses(Day(1))).Meeting.TravelMinutes);
    }

    [Fact]
    public async Task Kept_calendar_events_answer_for_each_new_day_as_midnight_passes()
    {
        var far = _monday.AddDays(140);
        await Read(Lecture() + Once("far", "CS 220 Lecture, made up extra", far.AddHours(9).AddMinutes(5), far.AddHours(9).AddMinutes(55)));
        KeepCalendar();

        // Monday, the night after it, and each day on: what's kept is asked about the day it is, never about the day it was read on.
        Assert.True(_schedule.IsInClass(_monday.AddHours(9).AddMinutes(10)));
        Assert.False(_schedule.IsInClass(_monday.AddDays(1).AddMinutes(1)));
        Assert.Null(ClassOn(1));
        Assert.Equal("CS 220", ClassOn(2));
        Assert.Equal(_monday.AddDays(2).AddHours(9), _schedule.GetNextClass(_monday.AddDays(1).AddMinutes(1))!.Start);
        Assert.Equal("CS 220 Lecture", ClassOn(7));
        Assert.True(_schedule.IsInClass(_monday.AddDays(7).AddHours(9).AddMinutes(10)));
        Assert.False(_schedule.IsInClass(_monday.AddDays(7).AddHours(9)));
        Assert.Equal(1, _reads);

        // Months on, past what the first question read: read once more, and both stretches are kept.
        Assert.Equal("CS 220 Lecture, made up extra", ClassOn(140));
        Assert.Equal("CS 220", ClassOn(142));
        Assert.Equal("CS 220 Lecture", ClassOn());
        Assert.Equal("CS 220 Lecture, made up extra", ClassOn(140));
        Assert.Equal(2, _reads);
    }

    [Fact]
    public async Task The_next_class_shown_can_be_one_only_a_calendar_has()
    {
        var now = _monday.AddDays(-1).AddHours(12);
        Assert.Equal("CS 220", _schedule.GetNextShown(now)?.Meeting.Course);

        // The calendar's own class at 8 comes before the typed one at 9, which the calendar has at 9:05.
        await Read(Lecture() + Once("art", "ART 110", _monday.AddHours(8), _monday.AddHours(8).AddMinutes(45)));
        var next = _schedule.GetNextShown(now)!;
        Assert.Equal(("ART 110", _monday.AddHours(8), "Made up place"), (next.Meeting.Course, next.Start, next.Meeting.Room));

        // Then the typed class, once, as the calendar has it.
        next = _schedule.GetNextShown(_monday.AddHours(8))!;
        Assert.Equal(("CS 220 Lecture", _monday.AddHours(9).AddMinutes(5)), (next.Meeting.Course, next.Start));
        Assert.NotNull(next.Regular);

        // With nothing typed at all, the calendar's classes are still named, but not one checked off.
        var none = RegularSchedule.ToSchedule([], null);
        Assert.Null(none.GetNextShown(now));
        none.Calendar = _database.GetCalendarSlots;
        Assert.Equal("ART 110", none.GetNextShown(now)?.Meeting.Course);
        _database.SetDone(_database.GetCalendarWeek(Day(), Day()).Single(item => item.Title == "ART 110"), true);
        Assert.Equal("CS 220 Lecture", none.GetNextShown(now)?.Meeting.Course);
    }
}
