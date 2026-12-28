using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>How a statement's dates are read. The phones' StatementCsvTest has the same cases.</summary>
public class CsvDatesTests
{
    [Theory]
    [InlineData("12/30", "2026-12-30")]
    [InlineData("Dec 30", "2026-12-30")]
    [InlineData("30-Dec", "2026-12-30")]
    [InlineData("12/30 14:35", "2026-12-30")]
    [InlineData("1/2", "2027-01-02")]
    [InlineData("1/10", "2027-01-10")]
    [InlineData("1/11", "2026-01-11")]
    [InlineData("12/30/26", "2026-12-30")]
    [InlineData("12/30/27", "2027-12-30")]
    [InlineData("Dec 30, 2027", "2027-12-30")]
    public void A_date_without_a_year_is_last_years_when_this_years_is_far_ahead(string cell, string expected)
    {
        Assert.True(CsvImport.TryReadDate(cell, new DateOnly(2027, 1, 3), out var day));
        Assert.Equal(DateOnly.Parse(expected), day);
    }

    [Theory]
    [InlineData("2/29")]
    [InlineData("Feb 29")]
    [InlineData("29-Feb")]
    public void February_29_without_a_year_is_that_day_or_nothing_never_the_28th(string cell)
    {
        Assert.False(CsvImport.TryReadDate(cell, new DateOnly(2028, 1, 3), out _));
        Assert.True(CsvImport.TryReadDate(cell, new DateOnly(2028, 2, 25), out var soon));
        Assert.Equal(new DateOnly(2028, 2, 29), soon);
        Assert.True(CsvImport.TryReadDate(cell, new DateOnly(2029, 1, 10), out var after));
        Assert.Equal(new DateOnly(2028, 2, 29), after);
        Assert.False(CsvImport.TryReadDate(cell, new DateOnly(2027, 3, 1), out _));
    }

    [Theory]
    [InlineData("Dec 999999999999")]
    [InlineData("Dec 9, 999999999999")]
    [InlineData("999999999999 Dec 9")]
    [InlineData("Dec 99999")]
    [InlineData("Dec 9, 10000")]
    public void A_year_too_long_to_be_one_is_an_unreadable_date_not_a_crash(string cell) =>
        Assert.False(CsvImport.TryReadDate(cell, new DateOnly(2026, 12, 10), out _));

    [Theory]
    [InlineData("12/27/2026 14:35")]
    [InlineData("12/27/2026 2:35 PM")]
    [InlineData("12/27/2026 12:00:00 AM")]
    [InlineData("2026-12-27 14:35:10")]
    [InlineData("Dec 27, 2026 2:35pm")]
    public void A_time_after_the_date_is_left_out(string cell)
    {
        Assert.True(CsvImport.TryReadDate(cell, new DateOnly(2026, 12, 27), out var day));
        Assert.Equal(new DateOnly(2026, 12, 27), day);

        var export = CsvImport.Read($"Purchase Date,Description,Amount\n\"{cell}\",CAFE,4.25\n");
        Assert.Equal((new DateOnly(2026, 12, 27), 425L), (export.Purchases.Single().Date, export.Purchases.Single().AmountCents));
        Assert.Equal(0, export.Unreadable);
    }

    [Theory]
    [InlineData("10:30")]
    [InlineData("13/40/2026")]
    [InlineData("12/27/2026 at 10:30")]
    public void What_is_not_a_date_is_still_not_read(string cell) =>
        Assert.False(CsvImport.TryReadDate(cell, new DateOnly(2026, 12, 27), out _));

    [Theory]
    [InlineData("Transaction Date,Description,Amount\n01/02,CORNER SHOP,25.00\n")]
    [InlineData("Date,Details,Amount,Balance\n01/02,PURCHASE CORNER SHOP,-25.00,100.00\n")]
    public void A_file_without_years_imported_again_after_New_Year_counts_once(string csv)
    {
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
        try
        {
            var database = new WaypointDatabase(path);
            database.ImportStatement(csv, today: new DateOnly(2026, 12, 31));
            var again = database.ImportStatement(csv, today: new DateOnly(2027, 1, 1));

            Assert.Equal(0, again.Added);
            var bought = Assert.Single(database.GetSpending(new DateOnly(2025, 1, 1), new DateOnly(2028, 1, 1)));
            Assert.Equal(new DateOnly(2026, 1, 2), bought.Date);
        }
        finally
        {
            SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    private static string Card(params string[] dates) => "Transaction Date,Description,Amount\n" + string.Concat(dates.Select(date => $"{date},CORNER SHOP,4.00\n"));

    private static string Dates(DateOrderKnown known, params string[] dates) =>
        string.Join(" ", CsvImport.Read(Card(dates), new DateOnly(2026, 3, 15), known).Purchases.Select(row => row.Date.ToString("yyyy-MM-dd")));

    private static readonly DateOrderKnown UnitedStates = new();
    private static readonly DateOrderKnown DayFirstRegion = new(MonthFirstRegion: false);

    [Theory]
    // A day past 12.
    [InlineData("2026-03-01 2026-02-13", "01/03/2026", "13/02/2026")]
    [InlineData("2026-03-01 2026-02-28", "01.03.26", "28.02.26 14:35")]
    // A date still to come, read month first, that has already been when the day is first.
    [InlineData("2026-03-01 2026-03-05", "01/03/2026", "05/03/2026")]
    public void A_file_that_shows_the_day_is_first_is_read_that_way_whatever_was_known(string expected, params string[] dates)
    {
        foreach (var known in new[] { new DateOrderKnown(), new(DateOrder.MonthFirst), new(DateOrder.DayFirst), new(MonthFirstRegion: false) })
        {
            Assert.Equal(expected, Dates(known, dates));
            Assert.Equal(DateOrder.DayFirst, known.Settled);
        }
    }

    [Theory]
    [InlineData("2026-02-01 2026-03-13", "02/01/2026", "03/13/2026")]
    // A date still to come, read day first.
    [InlineData("2026-03-02 2026-03-09", "03/02/2026", "03/09/2026")]
    public void A_file_that_shows_the_month_is_first_is_read_that_way_whatever_was_known(string expected, params string[] dates)
    {
        foreach (var known in new[] { new DateOrderKnown(), new(DateOrder.DayFirst), new(MonthFirstRegion: false) })
        {
            Assert.Equal(expected, Dates(known, dates));
            Assert.Equal(DateOrder.MonthFirst, known.Settled);
        }
    }

    [Theory]
    [InlineData("DD/MM/YYYY", "2026-02-01")]
    [InlineData("dd-mm-yy", "2026-02-01")]
    [InlineData("MM/DD/YYYY", "2026-01-02")]
    [InlineData("mm-dd-yy", "2026-01-02")]
    public void A_file_that_says_which_is_first_is_read_that_way(string stated, string expected)
    {
        foreach (var known in new[] { new DateOrderKnown(), new(DateOrder.MonthFirst), new(DateOrder.DayFirst), new(MonthFirstRegion: false) })
        {
            var export = CsvImport.Read($"Dates are {stated}\n" + Card("01/02/2026"), new DateOnly(2026, 3, 15), known);
            Assert.Equal(DateOnly.Parse(expected), Assert.Single(export.Purchases).Date);
        }
    }

    [Fact]
    public void Year_month_day_in_words_says_nothing_about_dates_without_the_year_first() =>
        Assert.Throws<DateOrderUnclear>(() => CsvImport.Read("Made on (YYYY-MM-DD) 2026-03-01\n" + Card("01/02/2026"), new DateOnly(2026, 3, 15), DayFirstRegion));

    [Fact]
    public void Dates_that_read_both_ways_are_asked_about_only_where_the_day_is_written_first()
    {
        var asked = Assert.Throws<DateOrderUnclear>(() => Dates(DayFirstRegion, "02/02/2026", "01/02/2026"));
        Assert.Equal(("01/02/2026", new DateOnly(2026, 2, 1), new DateOnly(2026, 1, 2)), (asked.Example, asked.DayFirst, asked.MonthFirst));

        Assert.Equal("2026-02-02 2026-01-02", Dates(UnitedStates, "02/02/2026", "01/02/2026"));
        Assert.Null(UnitedStates.Settled);
        Assert.Equal("2026-02-02 2026-02-01", Dates(new(DateOrder.DayFirst), "02/02/2026", "01/02/2026"));
        Assert.Equal("2026-02-02 2026-01-02", Dates(new(DateOrder.MonthFirst, MonthFirstRegion: false), "02/02/2026", "01/02/2026"));

        var answered = new DateOrderKnown(MonthFirstRegion: false, Answer: DateOrder.DayFirst);
        Assert.Equal("2026-02-02 2026-02-01", Dates(answered, "02/02/2026", "01/02/2026"));
        Assert.Equal(DateOrder.DayFirst, answered.Settled);
    }

    [Theory]
    [InlineData("03/03/2026", "02/02/2026")]
    [InlineData("2026-03-01", "2 Mar 2026")]
    public void Dates_that_are_the_same_day_either_way_are_never_asked_about(params string[] dates)
    {
        Assert.Equal(2, CsvImport.Read(Card(dates), new DateOnly(2026, 3, 15), DayFirstRegion).Purchases.Count);
        Assert.Null(DayFirstRegion.Settled);
    }

    [Theory]
    [InlineData("03/01/2025", "11/01/2025", "02/02/2025", "01/03/2025")]
    [InlineData("01/03/25", "02/02/25", "11/01/25", "03/01/25")]
    public void Dates_in_order_only_with_the_day_first_are_never_read_month_first(params string[] dates)
    {
        // Three or four dates can be in order by chance, so it isn't proof: where nobody is asked, nothing is imported.
        Assert.Contains("the day or the month first", Assert.Throws<FormatException>(() => Dates(new(), dates)).Message);
        Assert.Throws<FormatException>(() => Dates(new(DateOrder.MonthFirst), dates));
        Assert.Throws<DateOrderUnclear>(() => Dates(new(DateOrder.MonthFirst, MonthFirstRegion: false), dates));
        Assert.Contains("2025-01-11", Dates(new(DateOrder.DayFirst), dates));
    }

    [Theory]
    // One row puts a number past 12 first and another puts one second.
    [InlineData("13/02/2026", "02/13/2026")]
    // The year may be first: March 2026, not 2001 and 2002.
    [InlineData("26-03-01", "26-03-02")]
    [InlineData("25-12-30", "26-01-02")]
    public void Dates_that_cant_be_either_are_refused(params string[] dates)
    {
        foreach (var known in new[] { new DateOrderKnown(), new(DateOrder.MonthFirst), new(MonthFirstRegion: false) })
        {
            var refused = Assert.ThrowsAny<FormatException>(() => Dates(known, dates));
            Assert.IsNotType<DateOrderUnclear>(refused);
            Assert.Contains("the day or the month first", refused.Message);
        }
    }

    [Theory]
    [InlineData("30/12", "2026-12-30")]
    [InlineData("02/01", "2027-01-02")]
    [InlineData("29/2", null)]
    [InlineData("01.02.26 10:15", "2026-02-01")]
    [InlineData("2026-02-01", "2026-02-01")]
    [InlineData("30-Dec", "2026-12-30")]
    public void A_date_with_the_day_first(string cell, string? expected)
    {
        Assert.Equal(expected is not null, CsvImport.TryReadDate(cell, new DateOnly(2027, 1, 3), out var day, DateOrder.DayFirst));
        Assert.Equal(expected is null ? default : DateOnly.Parse(expected), day);
    }

    [Fact]
    public void A_day_first_file_without_years_imported_again_after_New_Year_counts_once()
    {
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
        try
        {
            var database = new WaypointDatabase(path);
            var csv = Card("30/01", "28/01");
            Assert.Equal(2, database.ImportStatement(csv, today: new DateOnly(2026, 12, 31)).Added);
            Assert.Equal(0, database.ImportStatement(csv, today: new DateOnly(2027, 1, 30)).Added);
        }
        finally
        {
            SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    [Theory]
    [InlineData("en-US", true)]
    [InlineData("en-GB", false)]
    [InlineData("de-DE", false)]
    // The year first says nothing about a date without it in front, so it's asked.
    [InlineData("en-CA", false)]
    [InlineData("ja-JP", false)]
    public void Only_a_region_whose_dates_start_with_the_month_reads_it_first_unasked(string region, bool monthFirst) =>
        Assert.Equal(monthFirst, DateOrders.StartsWithMonth(System.Globalization.CultureInfo.GetCultureInfo(region).DateTimeFormat.ShortDatePattern));

    [Theory]
    // Could be either, so it's read month first, as before.
    [InlineData("01/02/2026", "02/02/2026")]
    // Out of order both ways within one month.
    [InlineData("03/05/2026", "03/02/2026", "03/09/2026")]
    [InlineData("03/11/2026", "03/02/2026", "02/12/2026")]
    // A later row shows the month is first, so nothing else is asked.
    [InlineData("12/01/2026", "03/13/2026")]
    public void Dates_that_may_put_the_month_first_are_still_read(params string[] dates) =>
        Assert.Equal(dates.Length, CsvImport.Read(Card(dates), new DateOnly(2026, 3, 15)).Purchases.Count);
}
