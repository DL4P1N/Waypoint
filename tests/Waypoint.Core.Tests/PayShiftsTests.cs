using System.Globalization;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Calendar;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>Estimated pay counts the shifts in calendars set to Usually Work shift, each once, and no other calendar's.</summary>
public sealed class PayShiftsTests : IDisposable
{
    // A Monday. Paydays are the 10th and 25th; the 25th pays for Nov 4 to Nov 18.
    private static readonly DateOnly Today = new(2026, 11, 2);
    private static readonly DateOnly Payday = new(2026, 11, 25);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
    private readonly WaypointDatabase _database;

    public PayShiftsTests()
    {
        _database = new WaypointDatabase(_path);
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [10, 25], true));
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 50000, Today));
        _database.SetHourlyRate(20.00m);
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    [Fact]
    public void Every_shared_case_counts_as_expected()
    {
        var root = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "budget", "pay-shift-vectors.json")))!;
        var cases = root["cases"]!.AsArray();
        Assert.True(cases.Count >= 14, $"The shared file should hold at least 14 cases, has {cases.Count}");
        var failures = new List<string>();
        foreach (var node in cases.Select(node => node!))
        {
            static string?[][] Rows(JsonNode? rows) => rows!.AsArray().Select(row => row!.AsArray().Select(cell => cell?.GetValue<string>()).ToArray()).ToArray();
            var weekly = Rows(node["weekly"]);
            var dates = Rows(node["dates"]);
            var calendar = Rows(node["calendar"]).Select(row => new WorkCalendarShift(row[0]!, At(row[1]!), At(row[2]!))).ToList();
            var shiftsOn = PayShifts.Join(calendar, date =>
            {
                var dated = dates.Where(row => Day(row[0]!) == date).ToList();
                var hours = dated.Count > 0 ? dated : weekly.Where(row => row[0] == date.DayOfWeek.ToString()).ToList();
                return (hours.Where(row => row[1] is not null).Select(row => new WorkShift(date, Time(row[1]!), Time(row[2]!))).ToList(), dated.Count > 0);
            });
            var counted = new List<string>();
            for (var date = Day(node["from"]!.GetValue<string>()); date <= Day(node["through"]!.GetValue<string>()); date = date.AddDays(1))
            {
                counted.AddRange(shiftsOn(date).Select(shift => $"{shift.Date:yyyy-MM-dd} {shift.Start:HH:mm} {shift.End:HH:mm} {shift.Calendar}"));
            }

            var expected = Rows(node["expected"]).Select(row => string.Join(' ', row)).ToList();
            if (!expected.SequenceEqual(counted))
            {
                failures.Add($"{node["name"]}:\n  expected {string.Join(" | ", expected)}\n  actual   {string.Join(" | ", counted)}");
            }
        }

        Assert.True(failures.Count == 0, string.Join("\n", failures));

        static DateTime At(string text) => DateTime.Parse(text, CultureInfo.InvariantCulture);
        static DateOnly Day(string text) => DateOnly.Parse(text, CultureInfo.InvariantCulture);
        static TimeOnly Time(string text) => TimeOnly.Parse(text, CultureInfo.InvariantCulture);
    }

    [Fact]
    public void Only_a_calendar_set_to_usually_work_shift_counts()
    {
        // The user calls this one's event a work shift, which alone doesn't make it the work calendar.
        var other = Calendar("Made up life", null, Shift(4, 9, 17));
        Assert.Equal(85000, Estimate());

        Assert.True(_database.SetCalendarOptions(other, EventType.Shift, 0, true, false));
        Assert.Equal(13760, Estimate());

        Assert.True(_database.SetCalendarOptions(other, EventType.Event, 0, true, false));
        Assert.Equal(85000, Estimate());
    }

    [Fact]
    public void A_removed_calendars_shifts_dont_count()
    {
        var rota = Calendar("Rota", EventType.Shift, Shift(4, 9, 17));
        Assert.Equal(13760, Estimate());

        _database.RemoveCalendar(rota, DateTime.Now);
        Assert.Equal(85000, Estimate());
    }

    [Fact]
    public void Canceled_hidden_all_day_and_other_types_dont_count_and_a_shift_checked_off_does()
    {
        Calendar(
            "Rota",
            EventType.Shift,
            Shift(4, 9, 17, "Worked"),
            Shift(5, 9, 17, "Called off"),
            Shift(6, 9, 17) with { Hidden = true },
            Shift(9, 9, 17) with { Type = EventType.Event },
            AllDay(10));
        Run("UPDATE calendar_events SET canceled = 1 WHERE title = 'Called off'; UPDATE calendar_events SET done = 1 WHERE title = 'Worked'");

        // 8 hours at $20.00, and 86% of that.
        Assert.Equal(13760, Estimate());
    }

    [Fact]
    public void A_shift_counts_in_the_period_it_starts_in_and_a_night_across_a_clock_change_has_its_typed_hours()
    {
        // Oct 31 into Nov 1 is when US clocks go back. Nov 3 is the last day the check on the 10th pays for.
        Calendar("Rota", EventType.Shift, Night(new DateOnly(2026, 10, 31)), Night(new DateOnly(2026, 11, 3)));

        var pay = _database.GetForecastSchedule(Today).Single(item => item.Label == "Paycheck");
        Assert.Equal(27520, pay.AmountOn(new DateOnly(2026, 11, 10)));
        Assert.Equal(85000, pay.AmountOn(Payday));
    }

    [Fact]
    public void The_same_shift_in_the_work_hours_counts_once_and_the_estimate_names_the_calendar()
    {
        _database.SetWeeklyHours(["Wednesday"], "09:00-17:00");
        Assert.Contains("It pays for Oct 19 to Nov 3: 16 hours on your schedule × $20.00", _database.DescribePay(Today));

        Calendar("Rota", EventType.Shift, Shift(4, 9, 17), Shift(5, 9, 13));

        // Three Wednesdays, one of them in the calendar too, and Thursday's four hours.
        Assert.Contains(
            "How this is worked out: from your shifts at $20.00 an hour. It pays for Nov 4 to Nov 18: 28 hours on your schedule (12 of them from shifts in the calendar Rota) × $20.00 × 86% take-home",
            _database.DescribePay(new DateOnly(2026, 11, 10)));
        Assert.Contains("It pays for Oct 19 to Nov 3: 16 hours on your schedule × $20.00", _database.DescribePay(Today));
    }

    [Fact]
    public void A_paycheck_that_came_in_keeps_its_amount()
    {
        _database.ConfirmPayTyped(70000, new DateOnly(2026, 11, 10));

        Calendar("Rota", EventType.Shift, Shift(2, 9, 17), Shift(4, 9, 17));

        Assert.Equal(70000, Assert.Single(_database.GetPayDeposits()).Cents);
        Assert.Contains("Last confirmed Nov 10, $700.00.", _database.DescribePay(new DateOnly(2026, 11, 11)));
    }

    private long Estimate() => _database.GetForecastSchedule(Today).Single(item => item.Label == "Paycheck").AmountOn(Payday);

    private long Calendar(string name, EventType? usually, params TypedOccurrence[] events)
    {
        var id = _database.AddCalendar(name, $"https://example.test/{Guid.NewGuid()}.ics", usually, DateTime.Now);
        // Whatever isn't the calendar's usual type, or is hidden, is the user's own correction, as a read would find it.
        foreach (var typed in events.Where(typed => typed.Type != usually || typed.Hidden))
        {
            _database.SaveTypeRule(id, new TypeRule(TypeRuleScope.Series, typed.Occurrence.Uid, typed.Type, typed.Hidden), DateTime.Now);
        }

        var now = new DateTimeOffset(Today.ToDateTime(new TimeOnly(12, 0)));
        _database.ReplaceCalendarEvents(id, events, CalendarWindow.For(now, TimeZoneInfo.Local));
        return id;
    }

    private static TypedOccurrence Shift(int day, int from, int to, string title = "Made up shift") =>
        Timed(new DateTime(2026, 11, day, from, 0, 0), new DateTime(2026, 11, day, to, 0, 0), title);

    private static TypedOccurrence Night(DateOnly day) => Timed(day.ToDateTime(new TimeOnly(22, 0)), day.AddDays(1).ToDateTime(new TimeOnly(6, 0)), "Made up night shift");

    private static TypedOccurrence Timed(DateTime start, DateTime end, string title) => new(
        new CalendarOccurrence(Guid.NewGuid().ToString(), "", title, title, null, false, DateOnly.FromDateTime(start), new DateTimeOffset(start), null, new DateTimeOffset(end), null, null, false, null),
        EventType.Shift,
        EventType.Shift,
        100,
        TypeSource.User);

    private static TypedOccurrence AllDay(int day)
    {
        var date = new DateOnly(2026, 11, day);
        return new TypedOccurrence(
            new CalendarOccurrence(Guid.NewGuid().ToString(), "", "On call", "On call", null, true, date, null, date.AddDays(1), null, null, null, false, null),
            EventType.Shift,
            EventType.Shift,
            100,
            TypeSource.User);
    }

    private void Run(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }
}
