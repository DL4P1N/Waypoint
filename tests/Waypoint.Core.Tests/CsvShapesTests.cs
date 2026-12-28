using System.Text;
using Waypoint.Core.Budget;

namespace Waypoint.Core.Tests;

/// <summary>
/// The shapes bank and card CSV files come in. A file read wrongly is worse than one refused, so where the direction
/// of an amount or the order of a date can't be told, nothing is read and the reason is said. Made-up files only.
/// The phones' CsvShapesTest has the same cases.
/// </summary>
public sealed class CsvShapesTests
{
    private static string Purchases(string csv) =>
        string.Join("; ", CsvImport.Read(csv).Purchases.Select(p => $"{p.Date:MM-dd} {p.Description} {p.AmountCents}"));

    private static string Checking(string csv) =>
        string.Join("; ", CheckingImport.Read(csv).Rows.Select(r => $"{r.Date:MM-dd} {r.Description} {r.Cents}"));

    private static string Refused(string csv) => Assert.Throws<FormatException>(() =>
    {
        if (CheckingImport.IsChecking(csv))
        {
            CheckingImport.Read(csv);
        }
        else
        {
            CsvImport.Read(csv);
        }
    }).Message;

    [Theory]
    [InlineData("Debit", "Credit")]
    [InlineData("Withdrawals", "Deposits")]
    [InlineData("Money out", "Money in")]
    [InlineData("Debit Amount", "Credit Amount")]
    public void Separate_columns_for_money_out_and_in(string moneyOut, string moneyIn)
    {
        var csv = $"Transaction Date,Description,{moneyOut},{moneyIn}\n03/02/2026,PINECREST GROCER,42.18,\n"
            + "03/03/2026,ONLINE PYMT,,100.00\n03/04/2026,PINECREST GROCER RETURN,0.00,5.00\nTotal,,42.18,105.00\n";

        Assert.True(CsvImport.IsStatement(csv));
        var export = CsvImport.Read(csv);
        Assert.Equal("03-02 PINECREST GROCER 4218; 03-04 PINECREST GROCER RETURN -500", Purchases(csv));
        Assert.Equal(10000, Assert.Single(export.Payments).AmountCents);
        Assert.Equal(0, export.Unreadable);
    }

    [Fact]
    public void A_minus_in_the_column_itself_changes_nothing_but_a_mix_of_both_is_refused()
    {
        Assert.Equal(
            "03-02 CORNER SHOP 1000; 03-03 CORNER SHOP RETURN -200",
            Purchases("Date,Description,Debit,Credit\n03/02/2026,CORNER SHOP,-10.00,\n03/03/2026,CORNER SHOP RETURN,,-2.00\n"));
        Assert.Contains("both plus and minus", Refused("Date,Description,Debit,Credit\n03/02/2026,CORNER SHOP,10.00,\n03/03/2026,CORNER SHOP,-2.00,\n"));
    }

    [Fact]
    public void A_row_with_money_both_ways_is_left_out_and_counted()
    {
        var export = CsvImport.Read("Date,Description,Debit,Credit\n03/02/2026,CORNER SHOP,10.00,3.00\n03/03/2026,CORNER SHOP,4.00,\n");
        Assert.Equal(1, export.Unreadable);
        Assert.Equal(400, Assert.Single(export.Purchases).AmountCents);
    }

    [Fact]
    public void A_bank_account_with_its_balance_isnt_read_as_a_card()
    {
        Assert.Contains("bank account", Refused("Date,Description,Withdrawals,Deposits,Balance\n03/02/2026,PAYCHECK,,900.00,1000.00\n"));
    }

    [Fact]
    public void Lines_about_the_account_before_the_column_names()
    {
        var card = "Contoso Card\nAccount ending,0000\n\nTransaction Date,Description,Amount\n03/02/2026,CORNER SHOP,10.00\n";
        Assert.True(CsvImport.IsStatement(card));
        Assert.Equal("03-02 CORNER SHOP 1000", Purchases(card));

        var checking = "Northwind Bank\nBeginning balance,\"1,000.00\"\nDate,Details,Amount,Balance\n03/02/2026,CORNER SHOP,-10.00,990.00\n";
        Assert.True(CheckingImport.IsChecking(checking));
        Assert.Equal("03-02 CORNER SHOP -1000", Checking(checking));
    }

    [Theory]
    [InlineData(";")]
    [InlineData("\t")]
    public void Semicolons_or_tabs_between_cells(string between)
    {
        var card = "Transaction Date|Description|Amount\n03/02/2026|CORNER SHOP, MAIN ST|10.00\n03/25/2026|CORNER SHOP|\"1,234.50\"\n".Replace("|", between);
        Assert.Equal("03-02 CORNER SHOP, MAIN ST 1000; 03-25 CORNER SHOP 123450", Purchases(card));

        var checking = "Date|Details|Amount|Balance\n2026-03-02|CORNER SHOP|-10.00|990.00\n".Replace("|", between);
        Assert.Equal("03-02 CORNER SHOP -1000", Checking(checking));
    }

    [Fact]
    public void A_semicolon_file_whose_dates_could_be_either_way_is_refused()
    {
        Assert.Contains("day or the month first", Refused("Date;Description;Amount\n03/02/2026;CORNER SHOP;10.00\n"));
    }

    [Theory]
    [InlineData("31/03/2026")]
    [InlineData("31.03.2026")]
    [InlineData("31-03-26")]
    public void Dates_with_the_day_first_are_read_that_way_whole(string late)
    {
        // The first row alone would read as March 2nd, though it's February 3rd.
        Assert.Equal("02-03 CORNER SHOP 1000; 03-31 CORNER SHOP 1000", Purchases($"Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,10.00\n{late},CORNER SHOP,10.00\n"));
        Assert.Equal("03-31 CORNER SHOP -1000", Checking($"Date,Details,Amount,Balance\n{late},CORNER SHOP,-10.00,990.00\n"));
    }

    [Theory]
    [InlineData("\"12,34\"")]
    [InlineData("\"1.234,56\"")]
    [InlineData("\"-12,5\"")]
    public void A_comma_for_the_cents_is_refused_not_read_a_hundred_times_over(string amount)
    {
        Assert.Contains("comma for the cents", Refused($"Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,{amount}\n"));
    }

    [Theory]
    [InlineData("$10.00", 1000)]
    [InlineData("\"$1,234.56\"", 123456)]
    [InlineData("- $10.00", -1000)]
    [InlineData("10.00-", -1000)]
    [InlineData("($10.00)", -1000)]
    public void Amounts_with_signs_and_commas(string amount, long cents)
    {
        var csv = $"Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,50.00\n03/03/2026,CORNER SHOP,{amount}\n";
        Assert.Equal(cents, CsvImport.Read(csv).Purchases[1].AmountCents);
    }

    [Theory]
    [InlineData("utf-8")]
    [InlineData("utf-16")]
    [InlineData("utf-16BE")]
    public void A_byte_order_mark_and_utf_16(string name)
    {
        var encoding = Encoding.GetEncoding(name);
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-shape-{Guid.NewGuid()}.csv");
        try
        {
            File.WriteAllBytes(path, [.. encoding.GetPreamble(), .. encoding.GetBytes("Transaction Date,Description,Amount\r\n03/02/2026,CAFÉ,10.00\r\n")]);
            Assert.Equal("03-02 CAFÉ 1000", Purchases(File.ReadAllText(path)));
        }
        finally
        {
            File.Delete(path);
        }
    }

    [Fact]
    public void A_line_break_inside_quotes_and_a_totals_row()
    {
        var export = CsvImport.Read("Transaction Date,Description,Amount\n03/02/2026,\"CORNER SHOP\nMAIN ST\",10.00\nTotal,,10.00\n,Total,10.00\n");
        Assert.Equal(1000, Assert.Single(export.Purchases).AmountCents);
        Assert.Equal(0, export.Unreadable);
    }

    [Fact]
    public void Checking_columns_are_found_by_name_when_they_arent_date_details_amount()
    {
        var typeFirst = "Details,Posting Date,Description,Amount,Type,Balance,Check or Slip #\nDEBIT,03/02/2026,CORNER SHOP,-10.00,ACH,990.00,\n";
        Assert.Equal("03-02 CORNER SHOP -1000", Checking(typeFirst));
        Assert.Equal("03-02 CORNER SHOP -1000", Checking("Date,Details,Reference,Amount,Balance\n03/02/2026,CORNER SHOP,55501,-10.00,990.00\n"));
        Assert.Equal(
            "03-02 CORNER SHOP -1000; 03-03 PAYCHECK 90000",
            Checking("Date,Details,Debit,Credit,Balance\n03/02/2026,CORNER SHOP,10.00,,990.00\n03/03/2026,PAYCHECK,,900.00,1890.00\n"));
    }

    [Theory]
    [InlineData("Date,Details,Balance,Value\n03/02/2026,CORNER SHOP,990.00,-10.00\n")]
    [InlineData("Date,Details,Debit,Balance\n03/02/2026,CORNER SHOP,10.00,990.00\n")]
    [InlineData("Date,Details,Reference,Value,Balance\n03/02/2026,CORNER SHOP,55501,-10.00,990.00\n")]
    public void A_checking_file_whose_amounts_cant_be_told_is_refused(string csv)
    {
        Assert.Contains("which column", Refused(csv));
    }

    [Fact]
    public void Amounts_with_no_sign_take_it_from_a_debit_or_credit_column()
    {
        Assert.Equal(
            "03-02 CORNER SHOP -1000; 03-03 PAYCHECK 90000",
            Checking("Date,Details,Amount,Type,Balance\n03/02/2026,CORNER SHOP,10.00,DEBIT,990.00\n03/03/2026,PAYCHECK,900.00,CREDIT,1890.00\n"));
        Assert.Equal(
            "03-02 CORNER SHOP 1000; 03-03 CORNER SHOP RETURN -200",
            Purchases("Date,Description,Type,Amount\n03/02/2026,CORNER SHOP,DEBIT,10.00\n03/03/2026,CORNER SHOP RETURN,CREDIT,2.00\n"));
    }

    [Fact]
    public void A_card_file_with_purchases_as_minus_amounts_and_no_type_column_is_refused()
    {
        const string head = "Transaction Date,Description,Amount\n";
        Assert.Contains("money coming in", Refused(head + "03/02/2026,CORNER SHOP,-10.00\n03/03/2026,CORNER CAFE,-4.00\n03/04/2026,BOOKS,-8.00\n"));
        Assert.Contains("money coming in", Refused(head + "03/02/2026,CORNER SHOP,-10.00\n03/03/2026,ONLINE PAYMENT,100.00\n"));

        // A refund or two on their own still read, and so does a payment among ordinary purchases.
        Assert.Equal("03-02 CORNER SHOP -1000", Purchases(head + "03/02/2026,CORNER SHOP,-10.00\n03/03/2026,ONLINE PAYMENT,-100.00\n"));
    }

    [Fact]
    public void A_refund_beside_a_shop_that_sounds_like_a_payment_still_reads()
    {
        Assert.Equal(
            "03-02 STREAMCO AUTOPAY 1299; 03-03 CORNER SHOP REFUND -999",
            Purchases("Transaction Date,Description,Amount\n03/02/2026,STREAMCO AUTOPAY,12.99\n03/03/2026,CORNER SHOP REFUND,-9.99\n"));
    }

    [Fact]
    public void An_account_with_an_amount_beside_its_debit_and_credit_isnt_read_as_a_card()
    {
        Assert.Contains("bank account export", Refused("Transaction Date,Description,Amount,Debit,Credit,Balance\n03/02/2026,PAYCHECK,900.00,,900.00,1900.00\n"));
    }

    [Fact]
    public void A_direction_column_counts_when_every_row_is_a_credit()
    {
        var export = CsvImport.Read("Transaction Date,Description,Direction,Amount\n03/02/2026,ONLINE PAYMENT,CREDIT,150.00\n");
        Assert.Empty(export.Purchases);
        Assert.Equal(15000, Assert.Single(export.Payments).AmountCents);
    }

    [Fact]
    public void Spaces_in_a_date_of_numbers_change_nothing()
    {
        Assert.Contains("put the day or the month first", Refused("Transaction Date;Description;Amount\n03 / 02 / 2026;CORNER SHOP;10.00\n"));
        Assert.Equal("03-02 CORNER SHOP 1000", Purchases("Transaction Date,Description,Amount\n03 / 02 / 2026,CORNER SHOP,10.00\n"));
    }

    [Fact]
    public void A_type_column_file_with_plus_purchases_is_refused()
    {
        Assert.Contains("money coming in", Refused("Date,Description,Type,Amount\n03/02/2026,A,Sale,10.00\n03/03/2026,B,Sale,4.00\n03/04/2026,C,Sale,8.00\n"));
    }

    [Fact]
    public void A_checking_file_with_purchases_as_plus_amounts_is_refused()
    {
        Assert.Contains("which way", Refused("Date,Details,Amount,Balance\n03/02/2026,CARD PURCHASE CORNER SHOP,10.00,990.00\n03/03/2026,CARD PURCHASE CORNER CAFE,4.00,986.00\n"));
    }

    [Theory]
    [InlineData("Total")]
    [InlineData("TOTALS:")]
    [InlineData("Total purchases")]
    [InlineData("Grand Total")]
    [InlineData("Total for period")]
    public void A_total_with_a_date_is_no_purchase(string words) =>
        Assert.Equal("03-02 SHOP 1000", Purchases($"Date,Description,Amount\n03/02/2026,SHOP,10.00\n03/31/2026,{words},10.00\n"));

    [Theory]
    [InlineData("TOTAL WINE 123")]
    [InlineData("Total Fitness")]
    [InlineData("TOTAL 00123 MADE UP RD")]
    [InlineData("THE TOTAL LOOK")]
    public void A_shop_with_total_in_its_name_is_still_a_purchase(string name) =>
        Assert.Equal($"03-02 {name} 1000", Purchases($"Date,Description,Amount\n03/02/2026,{name},10.00\n"));

    [Theory]
    [InlineData("£12.50", 1250)]
    [InlineData("£ 1,012.50", 101250)]
    [InlineData("-£12.50", -1250)]
    [InlineData("- £12.50", -1250)]
    [InlineData("£-12.50", -1250)]
    [InlineData("(£12.50)", -1250)]
    public void Amounts_with_a_pound_sign_are_plain_numbers(string amount, long cents)
    {
        Assert.True(CsvImport.TryReadAmount(amount, out var value));
        Assert.Equal(cents, (long)(value * 100));
    }

    [Fact]
    public void Pound_signs_in_columns_for_money_out_and_in_and_beside_a_direction_column()
    {
        Assert.Equal("03-02 SHOP 1000; 03-03 SHOP -500", Purchases("Date,Description,Debit,Credit\n03/02/2026,SHOP,£10.00,\n03/03/2026,SHOP,,£5.00\n"));
        Assert.Equal("03-02 SHOP 1000", Purchases("Date,Description,Amount,Direction\n03/02/2026,SHOP,£10.00,DEBIT\n"));
    }
}
