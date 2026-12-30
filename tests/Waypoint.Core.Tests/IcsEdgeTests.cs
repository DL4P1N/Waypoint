using System.Diagnostics;
using System.Text;
using Waypoint.Core.Calendar;
using Waypoint.Core.Platform;

namespace Waypoint.Core.Tests;

/// <summary>Smaller cases for the calendar reader, written inline. Now is noon on 2026-12-08 in Chicago.</summary>
public class IcsEdgeTests
{
    private static readonly TimeZoneInfo Chicago = IcsReadTests.Chicago;
    private static readonly IcsReadOptions Options = new(IcsReadTests.Now, Chicago);

    private static string Calendar(params string[] lines) =>
        string.Join("\r\n", ["BEGIN:VCALENDAR", "VERSION:2.0", .. lines, "END:VCALENDAR", ""]);

    private static IReadOnlyList<CalendarOccurrence> Read(params string[] lines) => IcsParser.Read(Calendar(lines), Options).Events;

    private static DateTimeOffset Utc(int year, int month, int day, int hour, int minute = 0) => new(year, month, day, hour, minute, 0, TimeSpan.Zero);

    [Fact]
    public void A_byte_order_mark_tab_folds_tabs_and_lowercase_names_are_read()
    {
        var text = "\uFEFF" + Calendar(
            "begin:vevent",
            "uid:a@example.test",
            "dtstart;value=date:20261218",
            "summary:Made-up\tlong",
            "\t title",
            "end:vevent");

        var occurrence = IcsParser.Read(text, Options).Events.Single();

        Assert.Equal("Made-up long title", occurrence.Title);
        Assert.True(occurrence.AllDay);
    }

    [Fact]
    public void Lines_ending_in_a_bare_newline_are_read_too()
    {
        var text = Calendar("BEGIN:VEVENT", "UID:a", "DTSTART:20261210T150000Z", "SUMMARY:Made-up", "END:VEVENT").Replace("\r\n", "\n");

        Assert.Equal(Utc(2026, 12, 10, 15), IcsParser.Read(text, Options).Events.Single().Start);
    }

    [Fact]
    public void Quoted_parameters_can_hold_colons_and_semicolons()
    {
        var occurrence = Read(
            "BEGIN:VEVENT",
            "UID:a",
            "DTSTART;TZID=\"America/Chicago\":20261210T090000",
            "ATTENDEE;CN=\"Made-up: Person; Two\":mailto:someone@example.test",
            "SUMMARY:Made-up",
            "END:VEVENT").Single();

        Assert.Equal(Utc(2026, 12, 10, 15), occurrence.Start);
    }

    [Fact]
    public void Escapes_are_undone_and_line_breaks_kept_only_in_descriptions()
    {
        var occurrence = Read(
            "BEGIN:VEVENT",
            "UID:a",
            "DTSTART;VALUE=DATE:20261218",
            @"SUMMARY:Essays\, drafts\; notes\\ more\nnext",
            @"DESCRIPTION:Line one\nLine two\, still two",
            "END:VEVENT").Single();

        Assert.Equal(@"Essays, drafts; notes\ more next", occurrence.Title);
        Assert.Equal("Line one\nLine two, still two", occurrence.Description);
    }

    [Fact]
    public void An_event_without_a_start_is_skipped_and_one_without_a_uid_gets_one_made_up()
    {
        var events = Read(
            "BEGIN:VEVENT", "DTSTART;VALUE=DATE:20261218", "SUMMARY:No uid", "END:VEVENT",
            "BEGIN:VEVENT", "UID:b", "SUMMARY:No start", "END:VEVENT");

        // The made-up UID is the event's start and title, as on the phone, so it's the same wherever the event is.
        Assert.Equal("no-uid-20261218-No uid", events.Single().Uid);
    }

    [Fact]
    public void An_untitled_event_is_read_as_no_title_but_left_out_of_the_single_feed()
    {
        var text = Calendar("BEGIN:VEVENT", "UID:a", "DTSTART;VALUE=DATE:20261218", "END:VEVENT");

        Assert.Equal("(No title)", IcsParser.Read(text, Options).Events.Single().Title);
        Assert.Empty(IcsParser.Parse(text, Options));
    }

    [Fact]
    public void A_cancelled_series_is_left_out_whole()
    {
        Assert.Empty(Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;TZID=America/Chicago:20261210T090000", "RRULE:FREQ=DAILY;COUNT=3", "STATUS:CANCELLED", "SUMMARY:Gone", "END:VEVENT",
            "BEGIN:VEVENT", "UID:a", "RECURRENCE-ID;TZID=America/Chicago:20261211T090000", "DTSTART;TZID=America/Chicago:20261211T100000", "SUMMARY:Still gone", "END:VEVENT"));
    }

    [Fact]
    public void Two_events_with_one_uid_are_both_kept_and_a_repeat_of_one_isnt()
    {
        string[] first = ["BEGIN:VEVENT", "UID:a", "DTSTART;VALUE=DATE:20261218", "SUMMARY:First", "END:VEVENT"];
        string[] second = ["BEGIN:VEVENT", "UID:a", "DTSTART;VALUE=DATE:20261219", "SUMMARY:Second", "END:VEVENT"];

        Assert.Equal([("a", "First"), ("a#20261219", "Second")], Read([.. first, .. second, .. first, .. second]).Select(occurrence => (occurrence.Uid, occurrence.Title)));
    }

    [Fact]
    public void The_newest_version_of_an_event_listed_twice_counts_even_when_it_was_cancelled()
    {
        Assert.Empty(Read(
            "BEGIN:VEVENT", "UID:a", "SEQUENCE:1", "DTSTART;VALUE=DATE:20261218", "SUMMARY:Shift", "END:VEVENT",
            "BEGIN:VEVENT", "UID:a", "SEQUENCE:2", "DTSTART;VALUE=DATE:20261218", "SUMMARY:Shift", "STATUS:CANCELLED", "END:VEVENT"));
    }

    /// <summary>A daily whole-day series from January 4 whose last day is January 6, by how its UNTIL is written.</summary>
    [Theory]
    [InlineData("America/Los_Angeles", "20270106T000000Z")]
    [InlineData("America/Los_Angeles", "20270106T080000Z")]
    [InlineData("America/Los_Angeles", "20270107T075959Z")]
    [InlineData("America/Los_Angeles", "20270106T000000")]
    [InlineData("Pacific/Honolulu", "20270106T000000Z")]
    [InlineData("Pacific/Honolulu", "20270106T235959Z")]
    [InlineData("UTC", "20270106T000000Z")]
    [InlineData("UTC", "20270106T235959Z")]
    [InlineData("Europe/Berlin", "20270106T000000Z")]
    [InlineData("Europe/Berlin", "20270105T230000Z")]
    [InlineData("Europe/Berlin", "20270106T225959Z")]
    [InlineData("Asia/Kolkata", "20270106T000000Z")]
    [InlineData("Asia/Kolkata", "20270105T183000Z")]
    [InlineData("Pacific/Auckland", "20270106T000000Z")]
    [InlineData("Pacific/Auckland", "20270105T110000Z")]
    [InlineData("Pacific/Auckland", "20270106T105959Z")]
    [InlineData("Pacific/Auckland", "20270106")]
    public void A_whole_day_series_ends_on_its_last_day_in_every_zone(string zone, string until)
    {
        var text = Calendar("BEGIN:VEVENT", "UID:a", "DTSTART;VALUE=DATE:20270104", "RRULE:FREQ=DAILY;UNTIL=" + until, "SUMMARY:Fair", "END:VEVENT");

        var read = IcsParser.Read(text, IcsReadTests.Now, TimeZones.Find(zone)!);

        Assert.Equal(["20270104", "20270105", "20270106"], read.Events.Select(occurrence => occurrence.Occurrence));
    }

    [Fact]
    public void An_override_is_matched_by_moment_even_when_written_in_utc()
    {
        var series = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;TZID=America/Chicago:20261210T090000", "RRULE:FREQ=DAILY;COUNT=3", "SUMMARY:Made-up", "END:VEVENT",
            "BEGIN:VEVENT", "UID:a", "RECURRENCE-ID:20261211T150000Z", "DTSTART;TZID=America/Chicago:20261211T130000", "SUMMARY:Made-up later", "END:VEVENT");

        Assert.Equal(["20261210T090000", "20261211T090000", "20261212T090000"], series.Select(occurrence => occurrence.Occurrence));
        Assert.Equal("Made-up later", series[1].Title);
        Assert.Equal(Utc(2026, 12, 11, 19), series[1].Start);
    }

    [Fact]
    public void An_override_is_read_from_its_own_lines_only()
    {
        // As in RFC 5545, a changed occurrence is a whole event: with no DTEND it has no length, and it borrows
        // nothing from the series. The phone reads it the same way.
        var moved = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;TZID=America/Chicago:20261210T090000", "DTEND;TZID=America/Chicago:20261210T093000", "RRULE:FREQ=DAILY;COUNT=2", "SUMMARY:Made-up", "LOCATION:Made-up room", "END:VEVENT",
            "BEGIN:VEVENT", "UID:a", "RECURRENCE-ID;TZID=America/Chicago:20261211T090000", "DTSTART;TZID=America/Chicago:20261211T110000", "END:VEVENT")[1];

        Assert.Equal("20261211T090000", moved.Occurrence);
        Assert.Equal(moved.Start, moved.End);
        Assert.Equal("(No title)", moved.Title);
        Assert.Null(moved.Location);
        Assert.Equal("FREQ=DAILY;COUNT=2", moved.Rule);
    }

    [Fact]
    public void An_override_of_a_one_off_event_makes_it_part_of_a_series()
    {
        var moved = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;TZID=America/Chicago:20261210T090000", "SUMMARY:Made-up", "END:VEVENT",
            "BEGIN:VEVENT", "UID:a", "RECURRENCE-ID;TZID=America/Chicago:20261210T090000", "DTSTART;TZID=America/Chicago:20261210T100000", "SUMMARY:Made-up later", "END:VEVENT").Single();

        Assert.Equal("20261210T090000", moved.Occurrence);
        Assert.True(moved.Repeats);
        Assert.Equal(Utc(2026, 12, 10, 16), moved.Start);
    }

    [Fact]
    public void Count_counts_occurrences_before_exdates_take_any_away()
    {
        var series = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;TZID=America/Chicago:20261210T090000", "RRULE:FREQ=DAILY;COUNT=3", "EXDATE;TZID=America/Chicago:20261211T090000", "SUMMARY:Made-up", "END:VEVENT");

        Assert.Equal(["20261210T090000", "20261212T090000"], series.Select(occurrence => occurrence.Occurrence));
    }

    [Fact]
    public void An_override_moved_out_of_the_window_drops_that_time_and_one_moved_in_is_kept()
    {
        var series = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;VALUE=DATE:20260101", "RRULE:FREQ=MONTHLY;BYMONTHDAY=1;COUNT=13", "SUMMARY:Made-up", "END:VEVENT",
            "BEGIN:VEVENT", "UID:a", "RECURRENCE-ID;VALUE=DATE:20261201", "DTSTART;VALUE=DATE:20280101", "SUMMARY:Far away", "END:VEVENT",
            "BEGIN:VEVENT", "UID:a", "RECURRENCE-ID;VALUE=DATE:20260301", "DTSTART;VALUE=DATE:20261220", "SUMMARY:Moved close", "END:VEVENT");

        Assert.Equal(["20260301", "20270101"], series.Select(occurrence => occurrence.Occurrence));
        Assert.Equal(new DateOnly(2026, 12, 20), series[0].Date);
        Assert.Equal("Moved close", series[0].Title);
    }

    [Fact]
    public void A_change_to_a_series_the_calendar_didnt_send_shows_on_its_own()
    {
        var occurrence = Read(
            "BEGIN:VEVENT", "UID:invite", "RECURRENCE-ID;TZID=America/Chicago:20261214T090000", "DTSTART;TZID=America/Chicago:20261214T100000", "SUMMARY:One made-up meeting", "END:VEVENT").Single();

        Assert.Equal("20261214T090000", occurrence.Occurrence);
        Assert.Equal(Utc(2026, 12, 14, 16), occurrence.Start);
    }

    [Fact]
    public void A_date_exdate_removes_that_day_from_a_timed_series()
    {
        var series = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;TZID=America/Chicago:20261210T090000", "RRULE:FREQ=DAILY;COUNT=3", "EXDATE;VALUE=DATE:20261211", "SUMMARY:Made-up", "END:VEVENT");

        Assert.Equal(["20261210T090000", "20261212T090000"], series.Select(occurrence => occurrence.Occurrence));
    }

    [Fact]
    public void Exdates_on_several_lines_all_count()
    {
        var series = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART:20261210T150000Z", "RRULE:FREQ=DAILY;COUNT=4",
            "EXDATE:20261211T150000Z", "EXDATE;TZID=America/Chicago:20261212T090000", "SUMMARY:Made-up", "END:VEVENT");

        Assert.Equal(["20261210T150000Z", "20261213T150000Z"], series.Select(occurrence => occurrence.Occurrence));
    }

    [Fact]
    public void Durations_in_days_and_weeks_follow_the_calendar()
    {
        var events = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;VALUE=DATE:20261218", "DURATION:P2D", "SUMMARY:Two days", "END:VEVENT",
            "BEGIN:VEVENT", "UID:b", "DTSTART;TZID=America/Chicago:20270310T090000", "DURATION:P1W", "SUMMARY:One week", "END:VEVENT");

        Assert.Equal(new DateOnly(2026, 12, 20), events.Single(occurrence => occurrence.Uid == "a").EndDate);

        // A week across the spring change is a week on the wall clock, so it's an hour short of 168 hours.
        var week = events.Single(occurrence => occurrence.Uid == "b");
        Assert.Equal(TimeSpan.FromHours(167), week.End - week.Start);
    }

    [Theory]
    [InlineData("PT1H30M", 0, 90)]
    [InlineData("P1D", 1, 0)]
    [InlineData("P2W", 14, 0)]
    [InlineData("P1DT2H", 1, 120)]
    [InlineData("-PT15M", 0, 0)]
    [InlineData("PT0S", 0, 0)]
    [InlineData("P", 0, 0)]
    public void Durations_are_read_and_a_negative_one_is_no_length(string text, int days, int minutes)
    {
        Assert.Equal(new IcsDuration(days, minutes * 60L), IcsDuration.Parse(text));
    }

    [Theory]
    [InlineData("")]
    [InlineData("1H")]
    [InlineData("PT1X")]
    [InlineData("PTH")]
    public void Broken_durations_are_not_read(string text)
    {
        Assert.Null(IcsDuration.Parse(text));
    }

    [Theory]
    [InlineData("America/Chicago")]
    [InlineData("Central Standard Time")]
    [InlineData("/mozilla.org/20050126_1/America/Chicago")]
    [InlineData("/citadel.org/20190914_1/America/Chicago")]
    public void Zones_are_found_by_any_of_their_names(string tzid)
    {
        Assert.True(TimeZones.SameZone(IcsZones.Find(tzid)!, "America/Chicago"));
    }

    [Theory]
    [InlineData("Eastern Standard Time", "America/New_York")]
    [InlineData("W. Europe Standard Time", "Europe/Berlin")]
    [InlineData("Pacific Standard Time", "America/Los_Angeles")]
    [InlineData("GMT Standard Time", "Europe/London")]
    [InlineData("AUS Eastern Standard Time", "Australia/Sydney")]
    public void Windows_zone_names_from_outlook_are_mapped(string windows, string iana)
    {
        Assert.True(TimeZones.SameZone(IcsZones.Find(windows)!, iana));
    }

    [Fact]
    public void Unknown_zones_are_not_found()
    {
        Assert.Null(IcsZones.Find("Made Up Standard Time"));
        Assert.Null(IcsZones.Find(""));
        Assert.Null(IcsZones.Find("IST"));
        Assert.Null(IcsZones.Find("GMT+1500"));
        Assert.Null(IcsZones.Find("tzone://Microsoft/Custom"));
    }

    [Fact]
    public void Wall_clock_times_in_gaps_move_forward_and_repeated_ones_take_the_earlier()
    {
        Assert.Equal(Utc(2027, 3, 14, 8, 30), IcsZones.ToInstant(new DateTime(2027, 3, 14, 2, 30, 0), Chicago));
        Assert.Equal(Utc(2026, 11, 1, 6, 30), IcsZones.ToInstant(new DateTime(2026, 11, 1, 1, 30, 0), Chicago));
        Assert.Equal(Utc(2026, 12, 10, 15), IcsZones.ToInstant(new DateTime(2026, 12, 10, 9, 0, 0), Chicago));
    }

    [Fact]
    public void A_missing_end_line_does_not_swallow_the_rest_of_the_file()
    {
        var events = Read(
            "BEGIN:VEVENT", "UID:a", "DTSTART;VALUE=DATE:20261218", "SUMMARY:First", "BEGIN:VALARM", "TRIGGER:-PT10M", "END:VEVENT",
            "BEGIN:VEVENT", "UID:b", "DTSTART;VALUE=DATE:20261219", "SUMMARY:Second", "END:VEVENT");

        Assert.Equal(["First", "Second"], events.Select(occurrence => occurrence.Title));
    }

    [Fact]
    public void Text_that_isnt_a_calendar_throws()
    {
        Assert.Throws<FormatException>(() => IcsParser.Read("<html>Sign in</html>", Options));
    }

    [Fact]
    public void A_5000_event_calendar_reads_in_under_a_second()
    {
        var builder = new StringBuilder("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nX-WR-TIMEZONE:America/Chicago\r\n");
        var first = new DateOnly(2026, 11, 10);
        for (var i = 0; i < 5000; i++)
        {
            var day = first.AddDays(i % 200);
            builder.Append("BEGIN:VEVENT\r\n")
                .Append("UID:made-up-").Append(i).Append("@example.test\r\n")
                .Append("DTSTART;TZID=America/Chicago:").Append(day.ToString("yyyyMMdd", System.Globalization.CultureInfo.InvariantCulture)).Append("T1")
                .Append(i % 10).Append("0000\r\n")
                .Append("DTEND;TZID=America/Chicago:").Append(day.ToString("yyyyMMdd", System.Globalization.CultureInfo.InvariantCulture)).Append("T1")
                .Append(i % 10).Append("3000\r\n")
                .Append("SUMMARY:Made-up event number ").Append(i).Append(" [MADE 10").Append(i % 7).Append("]\r\n")
                .Append("DESCRIPTION:A made-up description that runs on for a while\\, with escapes\\nand a second line\r\n")
                .Append("LOCATION:Room ").Append(i % 40).Append("\r\n")
                .Append("END:VEVENT\r\n");
        }

        var text = builder.Append("END:VCALENDAR\r\n").ToString();
        IcsParser.Read(text, Options);

        // The best of three, counting only the processor time this thread spent, so a busy machine doesn't fail the
        // test for the parser.
        var fastest = TimeSpan.MaxValue;
        CalendarRead? read = null;
        for (var run = 0; run < 3; run++)
        {
            var watch = Stopwatch.StartNew();
            var before = SyncRestoreTests.ThreadCpuTime();
            read = IcsParser.Read(text, Options);
            var took = SyncRestoreTests.ThreadCpuTime() - before ?? watch.Elapsed;
            fastest = took < fastest ? took : fastest;
        }

        Assert.Equal(5000, read!.Events.Count);
        Assert.True(fastest < TimeSpan.FromSeconds(1), $"Reading took {fastest}.");
    }
}
