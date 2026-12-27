using Waypoint.Core.Budget;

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
}
