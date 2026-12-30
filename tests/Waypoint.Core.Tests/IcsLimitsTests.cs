using System.Diagnostics;
using System.Text;
using Waypoint.Core.Calendar;
using Waypoint.Core.Platform;

namespace Waypoint.Core.Tests;

/// <summary>A broken or hostile calendar is turned away quickly instead of freezing the app. Everything here is made up.</summary>
public sealed class IcsLimitsTests
{
    private static readonly IcsReadOptions Options = new(new DateTimeOffset(2026, 12, 8, 18, 0, 0, TimeSpan.Zero), TimeZones.Find("America/Chicago")!);

    private static string Calendar(string inside) => "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n" + inside + "END:VCALENDAR\r\n";

    private static string Event(string uid, string lines) => $"BEGIN:VEVENT\r\nUID:{uid}\r\nDTSTART:20261210T150000Z\r\n{lines}\r\nEND:VEVENT\r\n";

    /// <summary>Counts this thread's own processor time where it can, since the clock also counts whatever else the machine is doing.</summary>
    private static Func<TimeSpan> StartTiming()
    {
        var watch = Stopwatch.StartNew();
        var before = SyncRestoreTests.ThreadCpuTime();
        return () => SyncRestoreTests.ThreadCpuTime() - before ?? watch.Elapsed;
    }

    [Fact]
    public void A_line_in_900000_folds_is_joined_in_moments()
    {
        var folds = new StringBuilder("DESCRIPTION:a");
        for (var i = 1; i < 900_000; i++)
        {
            folds.Append("\r\n a");
        }

        var text = Calendar(Event("folded", folds + "\r\nSUMMARY:Made up"));
        var took = StartTiming();
        var found = IcsParser.Read(text, Options).Events.Single();

        // Copying the whole line for each fold took minutes.
        Assert.True(took() < TimeSpan.FromSeconds(10), $"Reading took {took()}.");
        Assert.Equal(900_000, found.Description!.Length);
        Assert.Equal("Made up", found.Title);
    }

    [Fact]
    public void A_line_or_a_file_past_the_limits_is_refused()
    {
        Assert.Throws<CalendarTooBigException>(() => IcsParser.Read(Calendar(Event("long", "DESCRIPTION:" + new string('a', IcsLimits.LineLength))), Options));
        Assert.Throws<CalendarTooBigException>(() => IcsParser.Read(Calendar(string.Concat(Enumerable.Repeat("A:\r\n", IcsLimits.Lines))), Options));
        Assert.Throws<CalendarTooBigException>(() => IcsParser.Read(Calendar(string.Concat(Enumerable.Repeat("BEGIN:X\r\n", IcsLimits.Depth))), Options));
    }

    [Fact]
    public void Up_to_the_most_events_are_read_and_one_more_is_refused()
    {
        var most = string.Concat(Enumerable.Repeat("BEGIN:VEVENT\r\nEND:VEVENT\r\n", IcsLimits.Events));

        // None has an id, a start or a title, so each is numbered after the last. Counting up from 2 for every one took minutes.
        var took = StartTiming();
        Assert.Empty(IcsParser.Read(Calendar(most), Options).Events);
        Assert.True(took() < TimeSpan.FromSeconds(20), $"Reading took {took()}.");
        Assert.Throws<CalendarTooBigException>(() => IcsParser.Read(Calendar(most + "BEGIN:VEVENT\r\nEND:VEVENT\r\n"), Options));
    }

    [Fact]
    public void Rules_that_take_too_many_steps_are_refused_soon()
    {
        var old = "BEGIN:VEVENT\r\nUID:{0}\r\nDTSTART;VALUE=DATE:17600101\r\nRRULE:FREQ=DAILY;COUNT=2000000000;BYDAY=MO,TU,WE,TH,FR,SA,SU\r\nSUMMARY:Made up\r\nEND:VEVENT\r\n";
        var text = Calendar(string.Concat(Enumerable.Range(0, 5_000).Select(index => old.Replace("{0}", $"old-{index}"))));

        var took = StartTiming();
        Assert.Throws<CalendarTooBigException>(() => IcsParser.Read(text, Options));
        Assert.True(took() < TimeSpan.FromSeconds(20), $"Refusing it took {took()}.");
    }

    [Fact]
    public void A_long_text_repeated_many_times_is_refused()
    {
        var events = Enumerable.Range(0, 2).Select(index => Event($"daily-{index}", "RRULE:FREQ=DAILY\r\nDESCRIPTION:" + new string('a', 200_000)));
        Assert.Throws<CalendarTooBigException>(() => IcsParser.Read(Calendar(string.Concat(events)), Options));
    }

    [Fact]
    public void A_busy_calendar_is_well_inside_the_limits()
    {
        // 2,000 weekly meetings that began years ago and are counted, each with an ordinary description.
        var events = Enumerable.Range(0, 2_000).Select(index =>
            $"BEGIN:VEVENT\r\nUID:weekly-{index}\r\nDTSTART:20220103T150000Z\r\nRRULE:FREQ=WEEKLY;COUNT=999\r\nSUMMARY:Made up {index}\r\nDESCRIPTION:{new string('a', 400)}\r\nEND:VEVENT\r\n");

        var read = IcsParser.Read(Calendar(string.Concat(events)), Options with { MostWork = IcsLimits.Work / 2 });

        Assert.True(read.TooManyEvents);
        Assert.Equal(IcsParser.MostOccurrences, read.Events.Count);
    }

    [Fact]
    public void A_title_is_cut_rather_than_refused_and_many_unknown_zones_show_as_a_few()
    {
        var zones = string.Concat(Enumerable.Range(0, 50).Select(index =>
            $"BEGIN:VEVENT\r\nUID:zone-{index}\r\nDTSTART;TZID=Made Up {index}{new string('x', 300)}:20261210T090000\r\nSUMMARY:{new string('[', 5_000)}\r\nEND:VEVENT\r\n"));

        var read = IcsParser.Read(Calendar(zones), Options);

        Assert.Equal(50, read.Events.Count);
        Assert.All(read.Events, found => Assert.Equal(IcsLimits.TitleLength, found.Title.Length));
        Assert.Equal(IcsLimits.ShownZones, read.UnknownZones.Count);
        Assert.All(read.UnknownZones, name => Assert.Equal(IcsLimits.ShownZoneName, name.Length));
    }

    [Fact]
    public void Reading_stops_when_asked()
    {
        using var stop = new CancellationTokenSource();
        stop.Cancel();
        Assert.Throws<OperationCanceledException>(() => IcsParser.Read(Calendar(Event("a", "SUMMARY:Made up")), Options with { Stop = stop.Token }));
    }
}
