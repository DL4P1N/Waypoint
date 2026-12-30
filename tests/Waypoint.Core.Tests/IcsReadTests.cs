using Waypoint.Core.Calendar;
using Waypoint.Core.Platform;

namespace Waypoint.Core.Tests;

/// <summary>
/// The calendar reader against made-up files in the styles Canvas, Google, Outlook and iCloud write. Today is
/// 2026-12-08 at noon in Chicago unless a test says otherwise, so the window runs from noon on 2026-11-08 to 1 PM on
/// 2027-06-06.
/// </summary>
public class IcsReadTests
{
    internal static readonly TimeZoneInfo Chicago = TimeZones.Find("America/Chicago")!;
    private static readonly TimeZoneInfo Tokyo = TimeZones.Find("Asia/Tokyo")!;
    internal static readonly DateTimeOffset Now = new(2026, 12, 8, 18, 0, 0, TimeSpan.Zero);

    internal static string Fixture(string name) => File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "CalendarFixtures", name));

    private static CalendarRead Read(string name, DateTimeOffset? now = null, TimeZoneInfo? zone = null) =>
        IcsParser.Read(Fixture(name), new IcsReadOptions(now ?? Now, zone ?? Chicago));

    private static DateTimeOffset Utc(int year, int month, int day, int hour, int minute = 0) => new(year, month, day, hour, minute, 0, TimeSpan.Zero);

    private static List<CalendarOccurrence> Series(CalendarRead read, string uid) => read.Events.Where(occurrence => occurrence.Uid == uid).ToList();

    private static DateTime WallClock(DateTimeOffset instant, TimeZoneInfo zone) => TimeZoneInfo.ConvertTime(instant, zone).DateTime;

    [Fact]
    public void Canvas_deadlines_keep_their_course_and_utc_times()
    {
        var read = Read("canvas.ics");

        Assert.Equal("Made-up Student Calendar", read.Name);
        Assert.Equal(["Office hours", "Paper 2 outline", "Final project checklist"], read.Events.Select(occurrence => occurrence.Title));

        var paper = read.Events.Single(occurrence => occurrence.Uid == "event-assignment-90001");
        Assert.Equal("Paper 2 outline [ENGL 101-01 Fall 2026]", paper.Summary);
        Assert.Equal("ENGL 101-01 Fall 2026", paper.Group);
        Assert.Equal(Utc(2026, 12, 12, 5, 59), paper.Start);
        Assert.Equal(paper.Start, paper.End);
        Assert.Equal(new DateOnly(2026, 12, 11), paper.Date);
        Assert.Equal("", paper.Occurrence);
        Assert.False(paper.Repeats);
        Assert.False(paper.AllDay);
        Assert.Equal("Write a one-page outline, with three sources.\nUse the made-up template.", paper.Description);

        var checklist = read.Events.Single(occurrence => occurrence.Uid == "event-assignment-90002");
        Assert.True(checklist.AllDay);
        Assert.Null(checklist.Start);
        Assert.Equal(new DateOnly(2026, 12, 18), checklist.Date);
        Assert.Equal(new DateOnly(2026, 12, 19), checklist.EndDate);

        var hours = read.Events.Single(occurrence => occurrence.Uid == "event-calendar-event-70001");
        Assert.Equal(Utc(2026, 12, 10, 21), hours.End);
        Assert.Equal("Example Hall 3", hours.Location);
        Assert.Empty(read.Notes);
    }

    [Fact]
    public void Canvas_events_outside_the_window_are_left_out_of_a_read_but_kept_for_the_single_feed()
    {
        Assert.DoesNotContain(Read("canvas.ics").Events, occurrence => occurrence.Uid == "event-assignment-80001");

        var feed = IcsParser.Parse(Fixture("canvas.ics"), new IcsReadOptions(Now, Chicago));

        Assert.Equal(
            ["event-assignment-80001", "event-calendar-event-70001", "event-assignment-90001", "event-assignment-90002"],
            feed.Select(calendarEvent => calendarEvent.Uid));
        var paper = feed.Single(calendarEvent => calendarEvent.Uid == "event-assignment-90001");
        Assert.Equal(new CalendarEvent("event-assignment-90001", "Paper 2 outline", "ENGL 101-01 Fall 2026", new DateOnly(2026, 12, 11), Utc(2026, 12, 12, 5, 59)), paper);
    }

    [Fact]
    public void A_google_weekly_series_skips_its_exdate_moves_its_override_and_drops_its_cancelled_time()
    {
        var read = Read("google.ics");
        var group = Series(read, "study-group-1@google.com");

        Assert.Equal(
            [
                "20261109T090000", "20261111T090000", "20261116T090000", "20261118T090000", "20261123T090000",
                "20261125T090000", "20261130T090000", "20261202T090000", "20261207T090000", "20261214T090000",
                "20261221T090000", "20261223T090000", "20261228T090000", "20261230T090000",
            ],
            group.Select(occurrence => occurrence.Occurrence));

        foreach (var occurrence in group.Where(occurrence => occurrence.Occurrence != "20261214T090000"))
        {
            Assert.Equal(new TimeSpan(9, 0, 0), WallClock(occurrence.Start!.Value, Chicago).TimeOfDay);
            Assert.Equal(TimeSpan.FromMinutes(75), occurrence.End - occurrence.Start);
            Assert.Equal("Study group", occurrence.Title);
            Assert.Equal("Room 104, Example Hall", occurrence.Location);
            Assert.Equal("Bring the made-up workbook.\nRoom changes are posted online.", occurrence.Description);
            Assert.True(occurrence.Repeats);
            Assert.Equal("FREQ=WEEKLY;WKST=SU;UNTIL=20261230T150000Z;BYDAY=MO,WE", occurrence.Rule);
        }

        var moved = group.Single(occurrence => occurrence.Occurrence == "20261214T090000");
        Assert.Equal(new DateTimeOffset(2026, 12, 15, 10, 0, 0, TimeSpan.FromHours(-6)), moved.Start);
        Assert.Equal(new DateTimeOffset(2026, 12, 15, 11, 15, 0, TimeSpan.FromHours(-6)), moved.End);
        Assert.Equal(new DateOnly(2026, 12, 15), moved.Date);
        Assert.Equal("Study group (moved)", moved.Title);
        Assert.Equal("Room 210, Example Hall", moved.Location);

        Assert.Equal("Made-up Personal", read.Name);
        Assert.Empty(read.Notes);
    }

    [Fact]
    public void Google_all_day_and_zero_length_events_read_as_expected()
    {
        var read = Read("google.ics");

        var getaway = Series(read, "winter-break@google.com").Single();
        Assert.True(getaway.AllDay);
        Assert.Equal(new DateOnly(2026, 12, 24), getaway.Date);
        Assert.Equal(new DateOnly(2026, 12, 26), getaway.EndDate);

        var bill = Series(read, "pay-bill@google.com").Single();
        Assert.Equal(Utc(2026, 12, 18, 5, 30), bill.Start);
        Assert.Equal(bill.Start, bill.End);
        Assert.Equal(new DateOnly(2026, 12, 17), bill.Date);

        // The VTIMEZONE block's own DTSTART and RRULE lines don't make events.
        Assert.Equal(16, read.Events.Count);
    }

    [Fact]
    public void Outlook_windows_zone_names_count_and_comma_exdates_are_read()
    {
        var read = Read("outlook.ics");

        var shift = read.Events.Where(occurrence => occurrence.Title == "Shift at the made-up bookshop").ToList();
        Assert.Equal("040000008200E00074C5B7101A82E00800000000AAAA0000000000000000000000000001", shift[0].Uid);
        Assert.Equal(
            [Utc(2026, 12, 8, 22), Utc(2026, 12, 15, 22), Utc(2026, 12, 22, 22), Utc(2026, 12, 24, 22)],
            shift.Select(occurrence => occurrence.Start!.Value));
        Assert.All(shift, occurrence => Assert.Equal(TimeSpan.FromHours(4.5), occurrence.End - occurrence.Start));
        Assert.Equal("12 Example Street", shift[0].Location);
        Assert.Null(shift[0].Description);

        var checkIn = read.Events.Single(occurrence => occurrence.Title == "Team check-in");
        Assert.Equal(Utc(2026, 12, 11, 14), checkIn.Start);
        Assert.Equal(Utc(2026, 12, 11, 14, 30), checkIn.End);

        Assert.True(read.Events.Single(occurrence => occurrence.Title == "Inventory day").AllDay);
    }

    [Fact]
    public void An_unknown_zone_falls_back_to_the_device_zone_and_says_so()
    {
        var read = Read("outlook.ics");

        var planning = read.Events.Single(occurrence => occurrence.Title == "Planning");
        Assert.Equal(Utc(2026, 12, 14, 16), planning.Start);
        Assert.Equal(Utc(2026, 12, 14, 16, 45), planning.End);
        Assert.Equal(["Made Up Standard Time"], read.UnknownZones);
        Assert.Equal(["Some times may be off: the calendar uses a time zone Waypoint doesn't know (Made Up Standard Time)."], read.Notes);
    }

    [Fact]
    public void A_zone_map_can_name_zones_the_shared_file_doesnt_know()
    {
        var map = new Dictionary<string, string> { ["Made Up Standard Time"] = "America/Denver" };

        Assert.True(TimeZones.SameZone(IcsZones.Find("Made Up Standard Time", map)!, "America/Denver"));
        Assert.Null(IcsZones.Find("Made Up Standard Time"));
    }

    [Fact]
    public void ICloud_floating_times_use_the_calendars_own_zone()
    {
        var read = Read("icloud.ics");

        var dinner = read.Events.Single(occurrence => occurrence.Title == "Dinner at the made-up diner");
        Assert.Equal(Utc(2026, 12, 13, 2, 30), dinner.Start);
        Assert.Equal(Utc(2026, 12, 13, 4, 30), dinner.End);
        Assert.Equal(new DateOnly(2026, 12, 12), dinner.Date);
        Assert.Equal("400 Example Avenue Springfield", dinner.Location);

        var call = read.Events.Single(occurrence => occurrence.Title == "Video call with the made-up grandparents");
        Assert.Equal(Utc(2026, 12, 20, 17), call.Start);
        Assert.Empty(read.UnknownZones);
    }

    [Fact]
    public void ICloud_yearly_birthdays_and_second_tuesdays_repeat_on_their_own_wall_clock()
    {
        var read = Read("icloud.ics");

        var birthday = read.Events.Single(occurrence => occurrence.Title == "Made-up cousin's birthday");
        Assert.Equal("20270320", birthday.Occurrence);
        Assert.Equal(new DateOnly(2027, 3, 20), birthday.Date);
        Assert.Equal(new DateOnly(2027, 3, 21), birthday.EndDate);
        Assert.True(birthday.Repeats);

        var club = read.Events.Where(occurrence => occurrence.Title == "Book club").ToList();
        Assert.Equal(
            [Utc(2026, 12, 9, 3), Utc(2027, 1, 13, 3), Utc(2027, 2, 10, 3), Utc(2027, 3, 10, 3), Utc(2027, 4, 14, 2), Utc(2027, 5, 12, 2)],
            club.Select(occurrence => occurrence.Start!.Value));
        Assert.Equal(
            [new DateOnly(2026, 12, 8), new(2027, 1, 12), new(2027, 2, 9), new(2027, 3, 9), new(2027, 4, 13), new(2027, 5, 11)],
            club.Select(occurrence => occurrence.Date));
    }

    [Fact]
    public void A_daily_series_stays_at_nine_across_the_spring_change()
    {
        var swim = Series(Read("dst.ics"), "gym-daily@example.test");

        Assert.Equal(
            [Utc(2027, 3, 11, 15), Utc(2027, 3, 12, 15), Utc(2027, 3, 13, 15), Utc(2027, 3, 14, 14), Utc(2027, 3, 15, 14), Utc(2027, 3, 16, 14)],
            swim.Select(occurrence => occurrence.Start!.Value));
        Assert.All(swim, occurrence => Assert.Equal(TimeSpan.FromHours(1), occurrence.End - occurrence.Start));
    }

    [Fact]
    public void A_time_skipped_by_the_spring_change_moves_forward_an_hour()
    {
        var handover = Series(Read("dst.ics"), "gap@example.test").Single();

        Assert.Equal(Utc(2027, 3, 14, 8, 30), handover.Start);
        Assert.Equal(new DateTime(2027, 3, 14, 3, 30, 0), WallClock(handover.Start!.Value, Chicago));
    }

    [Fact]
    public void A_time_that_happens_twice_in_the_fall_takes_the_earlier_one()
    {
        var train = Series(Read("dst.ics", new DateTimeOffset(2026, 11, 1, 18, 0, 0, TimeSpan.Zero)), "overlap@example.test").Single();

        Assert.Equal(Utc(2026, 11, 1, 6, 30), train.Start);
    }

    [Fact]
    public void A_utc_series_keeps_its_utc_time_so_the_local_time_moves()
    {
        var call = Series(Read("dst.ics"), "utc-weekly@example.test");

        Assert.Equal([Utc(2027, 3, 8, 15), Utc(2027, 3, 15, 15), Utc(2027, 3, 22, 15)], call.Select(occurrence => occurrence.Start!.Value));
        Assert.Equal(["20270308T150000Z", "20270315T150000Z", "20270322T150000Z"], call.Select(occurrence => occurrence.Occurrence));
    }

    [Fact]
    public void Floating_times_without_a_calendar_zone_use_the_device_zone()
    {
        var inChicago = Read("floating.ics");
        var inTokyo = Read("floating.ics", zone: Tokyo);

        Assert.Equal(Utc(2026, 12, 10, 14), Series(inChicago, "floating-1@example.test").Single().Start);
        Assert.Equal(Utc(2026, 12, 9, 23), Series(inTokyo, "floating-1@example.test").Single().Start);
        Assert.Equal(new DateOnly(2026, 12, 10), Series(inTokyo, "floating-1@example.test").Single().Date);
        Assert.Empty(inChicago.UnknownZones);
    }

    [Fact]
    public void A_floating_exdate_removes_the_matching_floating_time()
    {
        var walks = Series(Read("floating.ics"), "floating-2@example.test");

        Assert.Equal(["20261214T070000", "20261216T070000"], walks.Select(occurrence => occurrence.Occurrence));
        Assert.Equal([Utc(2026, 12, 14, 13), Utc(2026, 12, 16, 13)], walks.Select(occurrence => occurrence.Start!.Value));
    }

    [Theory]
    [InlineData("last-day@example.test", "2026-11-30,2026-12-31,2027-01-31,2027-02-28,2027-03-31,2027-04-30,2027-05-31")]
    [InlineData("the-31st@example.test", "2026-12-31,2027-01-31,2027-03-31,2027-05-31")]
    [InlineData("last-friday@example.test", "2026-11-27,2026-12-25,2027-01-29,2027-02-26")]
    [InlineData("every-other-friday@example.test", "2026-12-04,2026-12-18,2027-01-01,2027-01-15")]
    [InlineData("second-sunday-of-march@example.test", "2027-03-14")]
    [InlineData("extra-dates@example.test", "2026-12-11,2026-12-18,2027-01-08")]
    [InlineData("weekdays@example.test", "2026-12-11,2026-12-14,2026-12-15,2026-12-16,2026-12-17")]
    public void Monthly_yearly_and_other_rules_give_the_right_days(string uid, string dates)
    {
        var series = Series(Read("repeats.ics"), uid);

        Assert.Equal(dates.Split(',').Select(date => DateOnly.Parse(date, System.Globalization.CultureInfo.InvariantCulture)), series.Select(occurrence => occurrence.Date));
        Assert.All(series, occurrence => Assert.True(occurrence.Repeats));
    }

    [Fact]
    public void Rdates_add_times_to_an_event_without_a_rule()
    {
        var lunches = Series(Read("repeats.ics"), "extra-dates@example.test");

        Assert.Equal(["20261211T120000", "20261218T120000", "20270108T120000"], lunches.Select(occurrence => occurrence.Occurrence));
        Assert.All(lunches, occurrence => Assert.Equal(TimeSpan.FromMinutes(30), occurrence.End - occurrence.Start));
        Assert.All(lunches, occurrence => Assert.Null(occurrence.Rule));
    }

    [Fact]
    public void A_series_from_years_ago_starts_at_the_window()
    {
        var newsletter = Series(Read("repeats.ics"), "since-2015@example.test");

        Assert.Equal(30, newsletter.Count);
        Assert.Equal(new DateOnly(2026, 11, 9), newsletter[0].Date);
        Assert.Equal(new DateOnly(2027, 5, 31), newsletter[^1].Date);
        Assert.All(newsletter, occurrence => Assert.Equal(new TimeSpan(8, 0, 0), WallClock(occurrence.Start!.Value, Chicago).TimeOfDay));
    }

    [Fact]
    public void A_series_with_no_end_stops_at_the_window_edges()
    {
        var journal = Series(Read("repeats.ics"), "every-day@example.test");

        // A whole day starts at midnight, so Nov 8 began before the window did, and Jun 6 began inside it.
        Assert.Equal(210, journal.Count);
        Assert.Equal(new DateOnly(2026, 11, 9), journal[0].Date);
        Assert.Equal(new DateOnly(2027, 6, 6), journal[^1].Date);
    }

    [Fact]
    public void One_series_gives_at_most_500_times()
    {
        // 600 extra times, one an hour from the start of the window.
        var first = new DateTime(2026, 11, 10, 0, 0, 0);
        var times = string.Join(',', Enumerable.Range(0, 600).Select(hour => first.AddHours(hour).ToString("yyyyMMdd'T'HHmmss'Z'", System.Globalization.CultureInfo.InvariantCulture)));
        var text = string.Join("\r\n", "BEGIN:VCALENDAR", "BEGIN:VEVENT", "UID:many", "DTSTART:20261110T000000Z", "RDATE:" + times, "SUMMARY:Made-up", "END:VEVENT", "END:VCALENDAR", "");

        var series = IcsParser.Read(text, new IcsReadOptions(Now, Chicago)).Events;

        Assert.Equal(500, series.Count);
        Assert.Equal(new DateTimeOffset(2026, 11, 10, 0, 0, 0, TimeSpan.Zero), series[0].Start);
        Assert.Equal(new DateTimeOffset(2026, 11, 30, 19, 0, 0, TimeSpan.Zero), series[^1].Start);
    }

    [Fact]
    public void A_calendar_gives_at_most_the_soonest_events_allowed()
    {
        var all = Read("repeats.ics").Events;
        var read = IcsParser.Read(Fixture("repeats.ics"), new IcsReadOptions(Now, Chicago) { MostEvents = 10 });

        Assert.True(read.TooManyEvents);
        Assert.Equal(all.Take(10), read.Events);
        Assert.Contains(read.Notes, note => note.StartsWith("This calendar has more than", StringComparison.Ordinal));
    }

    [Fact]
    public void A_series_on_the_last_workday_of_each_month_has_every_date()
    {
        var report = Series(Read("unsupported.ics"), "last-workday@example.test");

        Assert.Equal(
            ["20261130T170000", "20261231T170000", "20270129T170000", "20270226T170000", "20270331T170000", "20270430T170000", "20270531T170000"],
            report.Select(occurrence => occurrence.Occurrence));
    }

    [Fact]
    public void Rules_with_parts_waypoint_doesnt_follow_keep_only_their_first_time()
    {
        var read = Read("unsupported.ics");

        var hourly = Series(read, "hourly@example.test").Single();
        Assert.True(hourly.Repeats);
        Assert.Equal(Utc(2026, 12, 10, 15), hourly.Start);
        Assert.Single(Series(read, "fine@example.test"));
        Assert.True(read.RepeatsNotFullyRead);
        Assert.Equal([CalendarRead.RepeatsNote], read.Notes);
    }

    [Fact]
    public void Events_come_soonest_first_with_all_day_events_first_on_their_day()
    {
        var read = Read("google.ics");

        Assert.Equal(read.Events.OrderBy(occurrence => occurrence.Date).ThenBy(occurrence => occurrence.Start), read.Events);
        Assert.Equal(read.Events.Count, read.Events.Select(occurrence => (occurrence.Uid, occurrence.Occurrence)).Distinct().Count());
    }
}
