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

    // A file that's asked about where someone can be is refused where nobody can, with what it says here.
    private static string Refused(string csv) => Assert.ThrowsAny<FormatException>(() =>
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
        // One purchase beside one amount with a minus doesn't show which is the purchase, so the file is read as answered.
        var csv = $"Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,50.00\n03/03/2026,CORNER SHOP,{amount}\n";
        Assert.Equal(cents, CsvImport.Read(csv, minus: MinusIs.Refunds).Purchases[1].AmountCents);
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

    // Until the type column's own words were read, this file was refused: its plus amounts looked like money coming in.
    [Fact]
    public void A_type_column_file_with_plus_purchases_reads_them_by_what_the_type_says()
    {
        Assert.Equal("03-02 A 1000; 03-03 B 400; 03-04 C 800",
            Purchases("Date,Description,Type,Amount\n03/02/2026,A,Sale,10.00\n03/03/2026,B,Sale,4.00\n03/04/2026,C,Sale,8.00\n"));
    }

    [Fact]
    public void A_type_column_whose_rows_speak_against_each_other_is_refused()
    {
        Assert.Contains("which way the amounts", Refused("Date,Description,Type,Amount\n03/02/2026,A,Sale,-10.00\n03/03/2026,B,Sale,4.00\n"));
    }

    [Theory]
    [InlineData("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,-10.00\n")]
    [InlineData("Transaction Date,Description,Amount\n03/02/2026,CORNER SHOP,-10.00\n03/03/2026,CORNER CAFE,-4.00\n")]
    [InlineData("Transaction Date,Description,Amount\n03/02/2026,A,-10.00\n03/03/2026,B,-4.00\n03/04/2026,C,-8.00\n03/05/2026,D,2.00\n03/06/2026,E,1.00\n")]
    public void Minus_amounts_that_nothing_explains_are_asked_about_and_read_as_answered(string csv)
    {
        var asked = Assert.Throws<MinusUnclear>(() => CsvImport.Read(csv));
        Assert.Equal("-10.00", asked.Written);
        Assert.Equal(MinusIs.Purchases, asked.When(purchase: true));
        Assert.Equal(MinusIs.Refunds, asked.When(purchase: false));

        Assert.Equal(1000, CsvImport.Read(csv, minus: MinusIs.Purchases).Purchases[0].AmountCents);
        Assert.Equal(-1000, CsvImport.Read(csv, minus: MinusIs.Refunds).Purchases[0].AmountCents);
    }

    [Theory]
    [InlineData("03/02/2026,CORNER SHOP REFUND,-10.00\n")]
    [InlineData("03/02/2026,A,10.00\n03/03/2026,B,4.00\n03/05/2026,CORNER SHOP,-2.00\n")]
    [InlineData("03/02/2026,A,10.00\n03/05/2026,CORNER SHOP,-2.00\n03/06/2026,PAYMENT THANK YOU,-50.00\n")]
    public void Money_back_that_says_so_or_sits_among_purchases_or_beside_a_payment_isnt_asked_about(string rows)
    {
        Assert.Contains(CsvImport.Read("Transaction Date,Description,Amount\n" + rows).Purchases, row => row.AmountCents < 0);
    }

    [Fact]
    public void A_file_with_a_running_balance_is_a_cards_only_when_something_in_it_is()
    {
        const string Header = "Date,Description,Amount,Balance\n";
        Assert.Contains("bank account export", Refused(Header + "03/02/2026,DEPOSIT,200.00,1200.00\n03/03/2026,INTEREST,1.25,1201.25\n"));
        Assert.Equal("03-02 CORNER SHOP 1000", Purchases(Header + "03/02/2026,CORNER SHOP,10.00,110.00\n03/03/2026,PAYMENT THANK YOU,-100.00,10.00\n"));
        Assert.Equal("03-02 CORNER SHOP 1000", Purchases("Date,Description,Type,Amount,Running Total\n03/02/2026,CORNER SHOP,Sale,-10.00,110.00\n"));
    }

    [Fact]
    public void Checking_columns_are_found_by_name_and_the_first_three_only_when_none_is_named()
    {
        Assert.Equal("03-02 FEE -400", Checking("Date,Reference,Amount,Details,Balance\n03/02/2026,POS,-4.00,FEE,96.00\n"));
        Assert.Equal("03-02 FEE -400", Checking("Date,Details,Original Amount,Amount,Balance\n03/02/2026,FEE,-9.00,-4.00,96.00\n"));
        Assert.Equal("03-02 FEE -400", Checking("Posted,Details,Value,Balance\n03/02/2026,FEE,-4.00,96.00\n"));
        Assert.Contains("which column", Refused("Account,Details,Date,Balance\n1234,FEE,03/02/2026,96.00\n"));

        // As it read before, so a row kept then is still known.
        var row = Assert.Single(CheckingImport.Read("Date,Reference,Amount,Details,Balance\n03/02/2026,POS,-4.00,FEE,96.00\n").Rows);
        Assert.Equal(new OldRead(new DateOnly(2026, 3, 2), "POS", -400), row.Old);
    }

    [Fact]
    public void Unsigned_amounts_go_the_way_their_type_says_or_the_file_is_refused()
    {
        const string Header = "Date,Details,Type,Amount,Balance\n";
        Assert.Equal("03-02 RENT -5000; 03-03 CHECK 12 -4000; 03-04 PAY 90000",
            Checking(Header + "03/02/2026,RENT,Withdrawal,50.00,950.00\n03/03/2026,CHECK 12,Check,40.00,910.00\n03/04/2026,PAY,Deposit,900.00,1810.00\n"));
        Assert.Contains("The Type column in that file says which way some amounts go and not others",
            Refused(Header + "03/02/2026,RENT,Withdrawal,50.00,950.00\n03/03/2026,CASH,ATM,40.00,910.00\n"));

        // Money in on every row that says anything is how the file read before, so it still does.
        Assert.Equal("03-03 CASH 4000; 03-04 PAY 90000", Checking(Header + "03/03/2026,CASH,ATM,40.00,910.00\n03/04/2026,PAY,Deposit,900.00,1810.00\n"));
    }

    [Fact]
    public void A_very_long_line_is_read_in_a_moment()
    {
        // A quote every few characters, which once copied the cell so far each time.
        var line = string.Concat(Enumerable.Repeat("ab\"c ", 100_000));
        var clock = System.Diagnostics.Stopwatch.StartNew();
        var records = CsvImport.Records("Transaction Date,Description,Amount\n" + line + "\n").ToList();
        Assert.Equal(2, records.Count);
        Assert.True(clock.Elapsed < TimeSpan.FromSeconds(20), $"Took {clock.Elapsed}");
    }

    [Fact]
    public void Balance_lines_are_passed_over_and_rows_with_no_date_are_counted()
    {
        var export = CsvImport.Read("Transaction Date,Description,Amount\n03/01/2026,Opening balance,100.00\n03/02/2026,CORNER SHOP,10.00\nPending,CORNER CAFE,4.00\n,PIE SHOP,3.00\n03/09/2026,Total due,110.00\n,,\n");
        Assert.Equal(["CORNER SHOP"], export.Purchases.Select(row => row.Description));
        Assert.Equal(2, export.Unreadable);
    }

    [Fact]
    public void Dots_between_thousands_are_read_when_the_file_shows_thats_what_they_are()
    {
        Assert.Equal("03-02 SOFA 123400; 03-03 PIE 2500", Purchases("Transaction Date;Description;Amount\n2026-03-02;SOFA;1.234\n2026-03-03;PIE;25\n"));
        Assert.Equal("03-02 HOUSE 123456700", Purchases("Transaction Date;Description;Amount\n2026-03-02;HOUSE;1.234.567\n"));
        Assert.Equal("03-02 SOFA 123; 03-03 PIE 2550", Purchases("Transaction Date,Description,Amount\n2026-03-02,SOFA,1.234\n2026-03-03,PIE,25.50\n"));
        Assert.Contains("thousands or cents", Refused("Transaction Date;Description;Amount\n2026-03-02;SOFA;1.234\n"));
    }

    [Fact]
    public void Lines_that_end_with_a_carriage_return_alone_are_lines()
    {
        Assert.Equal("03-02 CORNER SHOP 1000; 03-03 PIE SHOP 300", Purchases("Transaction Date,Description,Amount\r03/02/2026,CORNER SHOP,10.00\r03/03/2026,PIE SHOP,3.00\r"));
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
