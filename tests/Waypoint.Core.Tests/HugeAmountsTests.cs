using Waypoint.Core.Budget;
using Waypoint.Core.Budget.Teller;

namespace Waypoint.Core.Tests;

/// <summary>
/// An amount past a trillion dollars, or a file's exponent past 28 either way, is turned away instead of overflowing
/// the cents, the same as on the phones (core/money/Cents.kt). Everything here is made up.
/// </summary>
public sealed class HugeAmountsTests
{
    [Theory]
    [InlineData("1e20")]
    [InlineData("12345678901234567890")]
    [InlineData("-99999999999999999.99")]
    [InlineData("1e-40")]
    [InlineData("1e29")]
    public void A_card_file_row_with_a_huge_amount_counts_as_unreadable(string amount)
    {
        var export = CsvImport.Read($"""
            Posted On,Purchase Date,Category,Description,Amount
            10/30/2026,10/29/2026,Shopping,MADE UP STORE,{amount}
            10/31/2026,10/31/2026,Shopping,OTHER MADE UP STORE,15.00
            """);

        Assert.Equal(1, export.Unreadable);
        Assert.Equal([1500L], export.Purchases.Select(row => row.AmountCents));
    }

    [Fact]
    public void A_file_amount_right_at_a_trillion_dollars_is_still_read()
    {
        var export = CsvImport.Read("""
            Posted On,Purchase Date,Category,Description,Amount
            10/30/2026,10/29/2026,Shopping,MADE UP STORE,1000000000000.00
            """);

        Assert.Equal(0, export.Unreadable);
        Assert.Equal([100_000_000_000_000L], export.Purchases.Select(row => row.AmountCents));
    }

    [Fact]
    public void A_payment_app_row_with_a_huge_amount_counts_as_unreadable()
    {
        using var _ = BankProfiles.Use(BankProfiles.Parse("""
            { "paymentApp": { "csvColumns": { "date": "Datetime", "amount": "Amount (total)" } } }
            """));

        var (money, unreadable) = PaymentAppImport.Read("""
            Account Statement - (@made-up-user) ,,,,,,,
            ,ID,Datetime,Type,Status,Note,From,To,Amount (total)
            ,5001,2026-12-03T14:22:10,Payment,Complete,tacos,Alex Rivera,Made Up Me,+ $20.00
            ,5002,2026-12-04T09:05:00,Payment,Complete,huge,Sam Lee,Made Up Me,+ 1e20
            """);

        Assert.Equal(1, unreadable);
        Assert.Equal([2000L], money.Select(row => row.Cents));
    }

    [Fact]
    public void A_bank_transaction_or_balance_too_big_to_be_real_is_left_out()
    {
        var day = new DateOnly(2026, 11, 20);
        var mapped = TellerMapping.Map(AccountKind.Card, "Made up card",
        [
            new("tx-huge", "acct", day, "MADE UP HUGE", -1e20m, false),
            new("tx-ok", "acct", day, "MADE UP CAFE", -12.34m, false),
        ]);

        Assert.Equal([1234L], mapped.Purchases.Select(row => Math.Abs(row.Row.AmountCents)));
        Assert.Null(TellerMapping.BalanceCents(AccountKind.Checking, new TellerBalance("acct", 1e20m, null)));
        Assert.Equal(5000L, TellerMapping.BalanceCents(AccountKind.Checking, new TellerBalance("acct", 50m, null)));
    }
}
