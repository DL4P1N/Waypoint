using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Money due today, or since a balance was set, that no bank has shown paid: the forecast starts tomorrow, so it has to
/// be counted as still to come out. And "Can I afford this?" judged against the whole forecast, a card purchase against
/// the autopay that takes it, and a one-off deposit that isn't payday.
/// </summary>
public sealed class DueNowTests : IDisposable
{
    // A Monday. $850 every other week, next on Friday, Jan 8.
    private static readonly DateOnly Today = new(2026, 12, 28);
    private static readonly ScheduledItem Paycheck = new("Paycheck", 85000, [], true, PayPattern.Biweekly, new DateOnly(2027, 1, 8));

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
    private readonly WaypointDatabase _database;

    public DueNowTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private static BudgetAccount Checking(long cents, int setDaysAgo = 0) => new("Northwind Bank checking", AccountKind.Checking, cents, Today.AddDays(-setDaysAgo));

    private static BudgetAccount Contoso(long cents, int setDaysAgo = 8, int? close = null, int? autopay = 28) =>
        new("Contoso Card", AccountKind.Card, cents, Today.AddDays(-setDaysAgo), 1000000, close, autopay);

    private static ScheduledItem Rent(int day = 28, long cents = -120000) => new("Rent", cents, [day], Id: 2);

    private static PaidRows Exported(params (int Day, long Cents)[] rows) =>
        new(rows.Select(row => new PaidRow(new DateOnly(2026, 12, row.Day), row.Cents)).ToList(), [], [], []);

    private static IReadOnlySet<DateOnly>? Owed(IReadOnlyList<ScheduledItem> marked, string label = "Rent") => marked.Single(item => item.Label == label).Owed;

    private static AffordAnswer Afford(long price, BudgetAccount checking, IReadOnlyList<ScheduledItem> schedule, IReadOnlyList<BudgetAccount>? cards = null, string? card = null, PaidRows? rows = null)
    {
        var accounts = DueNow.Autopays(Today, [checking, .. cards ?? []], rows ?? PaidRows.None);
        return AffordCheck.Check(new AffordRequest(price, Today, checking, checking.UpdatedOn, DueNow.Bills(Today, schedule, accounts, rows ?? PaidRows.None),
            accounts.Where(account => account.Kind == AccountKind.Card).ToList(), CardName: card));
    }

    [Fact]
    public void A_bill_due_today_is_counted_as_still_to_come_out()
    {
        var checking = Checking(140000, setDaysAgo: 1);
        var schedule = DueNow.Bills(Today, [Paycheck, Rent()], [checking], PaidRows.None);

        Assert.Equal([Today], Owed(schedule));
        var flows = BudgetMath.Flows(Today, BudgetMath.ForecastDays, schedule, []);
        Assert.Equal(new CashFlow(Today, "Rent", -120000, DueOn: Today), flows[0]);
        Assert.Equal((20000L, Today), BudgetMath.Lowest(140000, flows, Today, Today));
        Assert.Equal(20000, BudgetMath.UntilPayday(140000, Today, schedule, []).LowestCents);

        var answer = Afford(10000, checking, [Paycheck, Rent()]);
        Assert.Equal(10000, answer.LowestCents);
        Assert.StartsWith("No, not comfortably. Checking would go $50.00 under your $150.00 checking minimum.\n", answer.Text);
        Assert.Contains("• If you buy it, checking would be about $100.00 before payday on Jan 8.\n", answer.Text);
        Assert.Contains("• Due today and counted as still to come out: Rent $1,200.00.\n", answer.Text);
    }

    [Theory]
    [InlineData(0, 28, true)] // Today's counts even when the balance was typed today.
    [InlineData(1, 28, true)]
    [InlineData(1, 27, false)] // Due on the day the balance was set, so it's taken to be in it.
    [InlineData(2, 27, true)]
    [InlineData(2, 25, false)] // Due before the balance was set.
    [InlineData(9, 25, true)] // Three days back still counts.
    [InlineData(9, 24, false)] // Four doesn't.
    [InlineData(1, 29, false)] // Tomorrow's is in the forecast as it always was.
    public void A_bill_counts_today_and_since_the_balance_was_set_up_to_three_days_back(int setDaysAgo, int billDay, bool counted)
    {
        var schedule = DueNow.Bills(Today, [Paycheck, Rent(billDay)], [Checking(140000, setDaysAgo)], PaidRows.None);

        Assert.Equal(counted, Owed(schedule) is { Count: 1 } owed && owed.Contains(new DateOnly(2026, 12, billDay)));
        Assert.Equal(counted ? 20000 : 140000, BudgetMath.Lowest(140000, BudgetMath.Flows(Today, 0, schedule, []), Today, Today).Cents);
    }

    [Theory]
    [InlineData(28, 120000, true)]
    [InlineData(28, 119900, true)] // Within a dollar.
    [InlineData(28, 121200, true)] // Within a hundredth of it.
    [InlineData(28, 118700, false)]
    [InlineData(25, 120000, true)] // Paid a few days early, before the balance was set.
    [InlineData(24, 120000, false)]
    [InlineData(29, 120000, false)] // A row dated after today hasn't happened.
    public void A_row_of_about_the_amount_out_of_checking_shows_a_bill_paid(int rowDay, long rowCents, bool paid)
    {
        var schedule = DueNow.Bills(Today, [Paycheck, Rent()], [Checking(140000, setDaysAgo: 1)], Exported((rowDay, rowCents)));

        Assert.Equal(paid, Owed(schedule) is null);
    }

    [Fact]
    public void One_row_shows_one_of_two_bills_of_the_same_amount_paid()
    {
        ScheduledItem[] bills = [Paycheck, Rent(cents: -60000), new("Car loan", -60000, [28], Id: 3)];

        var one = DueNow.Bills(Today, bills, [Checking(200000, setDaysAgo: 1)], Exported((28, 60000)));
        Assert.Null(Owed(one));
        Assert.Equal([Today], Owed(one, "Car loan"));

        var both = DueNow.Bills(Today, bills, [Checking(200000, setDaysAgo: 1)], Exported((28, 60000), (27, 60000)));
        Assert.All(both, item => Assert.Null(item.Owed));
    }

    [Fact]
    public void A_bill_from_before_the_balance_keeps_the_row_that_paid_it()
    {
        // Rent left on the 26th, before the balance was set on the 27th. Its row is rent's, so the car loan due today is still to come out.
        ScheduledItem[] bills = [Rent(26, -60000), new("Car loan", -60000, [28], Id: 3)];
        var apart = DueNow.Bills(Today, bills, [Checking(200000, setDaysAgo: 1)], Exported((26, 60000)));
        Assert.Null(Owed(apart));
        Assert.Equal([Today], Owed(apart, "Car loan"));

        // An older bill with no row of its own doesn't take the one that paid today's.
        ScheduledItem[] older = [Rent(22, -60000), new("Car loan", -60000, [28], Id: 3)];
        Assert.All(DueNow.Bills(Today, older, [Checking(200000, setDaysAgo: 1)], Exported((28, 60000))), item => Assert.Null(item.Owed));
        Assert.All(DueNow.Bills(Today, older, [Checking(200000, setDaysAgo: 1)], Exported((26, 60000))), item => Assert.Null(item.Owed));
    }

    [Fact]
    public void The_same_money_in_an_export_and_bank_sync_shows_one_bill_paid()
    {
        ScheduledItem[] bills = [Rent(cents: -60000), new("Car loan", -60000, [28], Id: 3)];
        var export = new PaidRow(Today, 60000);

        var same = DueNow.Bills(Today, bills, [Checking(200000, setDaysAgo: 1)], new PaidRows([export], [new PaidRow(Today.AddDays(-1), 60000)], [], []));
        Assert.Equal([Today], Owed(same, "Car loan"));

        // Three days apart they're two payments.
        var apart = DueNow.Bills(Today, bills, [Checking(200000, setDaysAgo: 1)], new PaidRows([export], [new PaidRow(Today.AddDays(-3), 60000)], [], []));
        Assert.All(apart, item => Assert.Null(item.Owed));

        var synced = DueNow.Bills(Today, [Rent()], [Checking(200000, setDaysAgo: 1)], new PaidRows([], [new PaidRow(Today, 120000)], [], []));
        Assert.Null(Owed(synced));
    }

    [Fact]
    public void A_row_that_was_a_transfer_sent_early_doesnt_show_a_bill_paid_too()
    {
        var transfer = new ScheduledItem("Savings transfer", -10000, [30], Id: 3, Sent: new HashSet<DateOnly> { Today.AddDays(2) });
        var water = new ScheduledItem("Water", -10000, [28], Id: 4);

        var schedule = DueNow.Bills(Today, [transfer, water], [Checking(200000, setDaysAgo: 1)], Exported((27, 10000)));

        Assert.Equal([Today], Owed(schedule, "Water"));
    }

    [Fact]
    public void Income_that_was_due_and_hasnt_arrived_isnt_added()
    {
        var due = Paycheck with { Anchor = Today };
        var schedule = DueNow.Bills(Today, [due], [Checking(40000, setDaysAgo: 1)], PaidRows.None);

        Assert.Null(schedule[0].Owed);
        Assert.Equal(new DateOnly(2027, 1, 11), BudgetMath.Flows(Today, BudgetMath.ForecastDays, schedule, [])[0].Date);
        Assert.Equal(40000, BudgetMath.Forecast(40000, Today, 5, schedule, []).EndCents);
    }

    [Theory]
    [InlineData(28, 1, 8, false, true)] // Today, no payment seen.
    [InlineData(28, 0, 0, false, true)] // Today counts even with both balances set today.
    [InlineData(28, 1, 8, true, false)] // The card's payment shows it paid.
    [InlineData(27, 2, 8, false, true)] // Yesterday, after both balances.
    [InlineData(27, 1, 8, false, false)] // Checking was set that day, so it's in that balance.
    [InlineData(27, 2, 0, false, false)] // The card's balance was set since, so it shows the payment.
    [InlineData(24, 9, 9, false, false)] // More than three days back.
    [InlineData(29, 1, 8, false, false)] // Tomorrow's is the next autopay, as it always was.
    public void An_autopay_counts_until_a_payment_or_a_newer_balance_shows_it(int autopayDay, int checkingSetDaysAgo, int cardSetDaysAgo, bool paid, bool counted)
    {
        var rows = paid ? new PaidRows([], [], [new PaidRow(Today.AddDays(-1), 43210, "contoso card")], []) : PaidRows.None;
        var accounts = DueNow.Autopays(Today, [Checking(140000, checkingSetDaysAgo), Contoso(50000, cardSetDaysAgo, autopay: autopayDay)], rows);

        var card = accounts[1];
        Assert.Equal(counted ? new DateOnly(2026, 12, autopayDay) : null, card.AutopayOwedOn);
        var first = BudgetMath.Flows(Today, BudgetMath.ForecastDays, [], [card])[0];
        Assert.Equal(counted ? new CashFlow(Today, "Contoso Card autopay", -50000, true, DueOn: card.AutopayOwedOn) : first with { Date = BudgetMath.NextMonthDay(Today.AddDays(1), autopayDay) }, first);
    }

    [Theory]
    [InlineData(2, 5000, true)] // $50 paid by hand doesn't stop the autopay for the rest.
    [InlineData(2, 50000, false)]
    [InlineData(0, 5000, false)] // On the day itself it's the autopay.
    public void A_small_payment_made_early_doesnt_hide_the_autopay(int daysAgo, long cents, bool counted)
    {
        var rows = new PaidRows([], [], [new PaidRow(Today.AddDays(-daysAgo), cents, "Contoso Card")], []);
        var accounts = DueNow.Autopays(Today, [Checking(140000, 1), Contoso(50000)], rows);
        Assert.Equal(counted ? Today : null, accounts[1].AutopayOwedOn);
    }

    [Fact]
    public void An_autopay_due_today_takes_nothing_from_a_card_the_bank_owes()
    {
        var accounts = DueNow.Autopays(Today, [Checking(30000, 1), Contoso(-5000)], PaidRows.None);

        Assert.Empty(BudgetMath.Flows(Today, BudgetMath.ForecastDays, [], [accounts[1]]));
    }

    [Fact]
    public void A_bill_on_a_card_due_today_reaches_its_autopay_once()
    {
        var card = Contoso(30000, setDaysAgo: 1, autopay: 10);
        ScheduledItem[] bills = [new("Streamco", -1500, [28], Account: "Contoso Card", Id: 3)];

        // Not on the card yet, so the Jan 10 autopay takes it with what the card owes, and it never leaves checking by itself.
        var unseen = DueNow.Bills(Today, bills, [Checking(140000), card], PaidRows.None);
        var autopay = Assert.Single(BudgetMath.Flows(Today, BudgetMath.ForecastDays, unseen, [card]), flow => flow.Date <= new DateOnly(2027, 1, 10));
        Assert.Equal((new DateOnly(2027, 1, 10), -31500L, true), (autopay.Date, autopay.Cents, autopay.IsCard));

        // Already among the card's purchases, so its balance has it and it isn't added again.
        var charged = card with { BalanceCents = 31500 };
        var seen = DueNow.Bills(Today, bills, [Checking(140000), charged], new PaidRows([], [], [], [new PaidRow(Today, 1500, "Contoso Card")]));
        Assert.Null(Owed(seen, "Streamco"));
        Assert.Equal(-31500, BudgetMath.Flows(Today, BudgetMath.ForecastDays, seen, [charged])[0].Cents);

        // A row out of checking says nothing about a card's bill.
        Assert.Equal([Today], Owed(DueNow.Bills(Today, bills, [Checking(140000), card], Exported((28, 1500))), "Streamco"));
    }

    [Fact]
    public void An_autopay_after_the_next_takes_the_bills_charged_since()
    {
        // Closes on the 5th, autopay on the 30th. Dec 30 takes what the card owes. A bill on Jan 4 is on the statement
        // that closes Jan 5, which the Jan 30 autopay pays, and one on Jan 6 waits for February's.
        var card = Contoso(30000, close: 5, autopay: 30);
        ScheduledItem[] bills = [new("Streamco", -1500, [4], Account: "Contoso Card"), new("Gym", -3000, [6], Account: "Contoso Card")];

        var flows = BudgetMath.Flows(Today, BudgetMath.ForecastDays, bills, [card]);

        Assert.Equal([(new DateOnly(2026, 12, 30), -30000L), (new DateOnly(2027, 1, 30), -1500L)], flows.Select(flow => (flow.Date, flow.Cents)));
    }

    [Fact]
    public void A_card_purchase_on_the_next_statement_is_set_against_the_autopay_that_takes_it()
    {
        // Closes on the 20th, autopay on the 15th: bought today, it's on the statement that closes Jan 20 and leaves
        // checking on Feb 15, past the usual forecast. Three paychecks come first.
        var card = Contoso(0, setDaysAgo: 0, close: 20, autopay: 15);
        Assert.Equal(new DateOnly(2027, 2, 15), BudgetMath.AutopayFor(card, Today, Today));

        var no = Afford(500000, Checking(70000), [Paycheck], [card], "Contoso Card");
        Assert.Equal((-175000L, true), (no.LowestCents, no.UnderFloor));
        Assert.StartsWith("No, not comfortably. Checking would go $1,900.00 under your $150.00 checking minimum on Feb 15.\n", no.Text);
        Assert.Contains("• On Contoso Card it lands on the next statement and comes out with the Feb 15 autopay, and checking would get as low as about -$1,750.00 on Feb 15.\n", no.Text);

        var yes = Afford(10000, Checking(70000), [Paycheck], [card], "Contoso Card");
        Assert.Equal((315000L, false), (yes.LowestCents, yes.UnderFloor));
        Assert.StartsWith("Yes. Checking stays above your $150.00 checking minimum.\n", yes.Text);
    }

    [Fact]
    public void A_card_with_no_autopay_day_has_the_price_counted_as_coming_out_of_checking()
    {
        var card = Contoso(0, setDaysAgo: 0, autopay: null);

        var no = Afford(500000, Checking(70000), [Paycheck], [card], "Contoso Card");
        Assert.Equal((-430000L, true), (no.LowestCents, no.UnderFloor));
        Assert.StartsWith("No, not comfortably. Checking would go $4,450.00 under your $150.00 checking minimum.\n", no.Text);
        Assert.Contains("• On Contoso Card I don't know when it's paid, so it's counted as coming out of checking now. Checking would get as low as about -$4,300.00. Set the card's autopay day under Set a card limit to count it on the right day.\n", no.Text);

        Assert.StartsWith("Yes.", Afford(10000, Checking(70000), [Paycheck], [card], "Contoso Card").Text);
    }

    [Fact]
    public void A_card_purchase_that_fits_says_so_when_checking_dips_before_it_comes_out()
    {
        var card = Contoso(0, setDaysAgo: 0, autopay: 15);

        var answer = Afford(10000, Checking(130000), [Paycheck, Rent(1)], [card], "Contoso Card");

        Assert.False(answer.UnderFloor);
        Assert.StartsWith("Yes, but it's tight. Checking already dips to $100.00 on Jan 1, under your $150.00 checking minimum, before it comes out.\n", answer.Text);
    }

    [Fact]
    public void A_purchase_is_judged_past_payday_when_the_paycheck_is_already_spoken_for()
    {
        // Payday is Dec 31 and rent of $1,400 is due Jan 1.
        ScheduledItem[] schedule = [Paycheck with { Anchor = new DateOnly(2026, 12, 31) }, Rent(1, -140000)];

        var fits = Afford(20000, Checking(80000), schedule);
        Assert.Equal((5000L, true), (fits.LowestCents, fits.UnderFloor));
        Assert.StartsWith("No, not comfortably. It fits before payday, but checking would go $100.00 under your $150.00 checking minimum on Jan 1.\n", fits.Text);
        Assert.Contains("• If you buy it, checking would be about $600.00 before payday on Dec 31, then about $50.00 on Jan 1 after Rent.\n", fits.Text);
        Assert.Contains("That assumes these happen: Paycheck $850.00 expected Dec 31, Rent $1,400.00 on Jan 1.", fits.Text);

        // Checking was heading under without it, so the purchase isn't what's blamed.
        var already = Afford(10000, Checking(60000), schedule);
        Assert.Equal((-5000L, true), (already.LowestCents, already.UnderFloor));
        Assert.StartsWith("No. Checking already dips to $50.00 on Jan 1, under your $150.00 checking minimum, without it.\n", already.Text);

        var under = Afford(1000, Checking(10000), [Paycheck]);
        Assert.StartsWith("No. Checking is already under your $150.00 checking minimum without it.\n", under.Text);

        // An ordinary amount still fits.
        Assert.StartsWith("Yes. Checking stays above your $150.00 checking minimum.\n", Afford(5000, Checking(80000), schedule).Text);
    }

    [Fact]
    public void A_one_off_deposit_is_money_in_on_its_day_and_not_payday()
    {
        ScheduledItem[] schedule = [Paycheck, Rent(1), new("Refund", 2000, [], Pattern: PayPattern.Once, Anchor: Today.AddDays(1), Id: 3)];

        var outlook = BudgetMath.UntilPayday(130000, Today, schedule, []);
        Assert.Equal((new DateOnly(2027, 1, 8), 12000L, new DateOnly(2027, 1, 1)), (outlook.Payday!.Date, outlook.LowestCents, outlook.LowestOn));

        var answer = Afford(10000, Checking(130000), schedule);
        Assert.Equal((2000L, true), (answer.LowestCents, answer.UnderFloor));
        Assert.Contains("• If you buy it, checking would be about $20.00 before payday on Jan 8.\n", answer.Text);
        Assert.Contains("Refund $20.00 expected Dec 29, Rent $1,200.00 on Jan 1, Paycheck $850.00 expected Jan 8.", answer.Text);

        // With no income that repeats there's no payday, and the deposit still counts on its day.
        var only = BudgetMath.UntilPayday(130000, Today, schedule[1..], []);
        Assert.Null(only.Payday);
        Assert.Equal(130000 - 120000 + 2000 - 120000, BudgetMath.Forecast(130000, Today, BudgetMath.ForecastDays, schedule[1..], []).LowestCents);
    }

    [Fact]
    public void A_savings_goal_is_paced_by_paychecks_and_not_one_off_deposits()
    {
        var goal = new SavingsGoal(60000, new DateOnly(2027, 1, 25), Today.AddDays(-27), 20000);
        BudgetAccount[] accounts = [Checking(180000), new("Rainy Day Savings", AccountKind.Savings, 20000, Today)];
        var refund = new ScheduledItem("Refund", 2000, [], Pattern: PayPattern.Once, Anchor: Today.AddDays(2), Id: 3);

        // Paychecks on Jan 8 and Jan 22, and the refund isn't a third.
        var status = SavingsPlan.Status(goal, accounts, Today, [Paycheck, refund]);
        Assert.Equal((30000L, new DateOnly(2027, 1, 8)), (status.PerPaycheckCents!.Value, status.NextPayday!.Value));

        // With only one-off income there's no paycheck to pace by, so it's by the month.
        var only = SavingsPlan.Status(goal, accounts, Today, [refund]);
        Assert.Equal((null, 60000L, null), (only.PerPaycheckCents, only.PerMonthCents!.Value, only.NextPayday));
    }

    [Fact]
    public void The_page_says_what_is_due_today_and_where_that_leaves_checking()
    {
        var checking = Checking(140000, setDaysAgo: 1);
        var schedule = DueNow.Bills(Today, [Paycheck, Rent()], [checking], PaidRows.None);

        var sections = BudgetReport.Build(Today, [], [], [checking], schedule);
        var coming = BudgetReport.Extras(Today.ToDateTime(TimeOnly.MinValue), [], schedule, []).Single(section => section.Title == "COMING UP");

        Assert.Equal(new ReportRow("After what's due today", "$200.00", false, "Checking drops to $200.00 after what's due today, under your $150.00 checking minimum."),
            sections.Single(section => section.Title == "CHECKING").Rows[1]);
        Assert.Equal(["Paycheck, expected Jan 8", "Lowest before then, Dec 28", "Rent, due today"], sections.Single(section => section.Title == "UNTIL PAYDAY").Rows.Select(row => row.Label));
        Assert.Equal(["Rent, due today", "Paycheck, expected Jan 8"], coming.Rows.Select(row => row.Label));

        // Under the minimum only once it's out, which is worth a look.
        var low = BudgetReport.Build(Today, [], [], [checking with { BalanceCents = 130000 }], schedule);
        Assert.Contains("Checking drops to $100.00 after what's due today, under your $150.00 checking minimum.", BudgetReport.Attention(low));

        // Seen paid, it gives way to next month's, and nothing is left to come out today.
        var paid = DueNow.Bills(Today, [Paycheck, Rent()], [checking], Exported((28, 120000)));
        Assert.Equal(3, BudgetReport.Build(Today, [], [], [checking], paid).Single(section => section.Title == "CHECKING").Rows.Count);
        Assert.Equal(["Paycheck, expected Jan 8", "Rent, Jan 28"],
            BudgetReport.Extras(Today.ToDateTime(TimeOnly.MinValue), [], paid, []).Single(section => section.Title == "COMING UP").Rows.Select(row => row.Label));

        // One from the day before reads as due then.
        var earlier = DueNow.Bills(Today, [Paycheck, Rent(27)], [Checking(140000, setDaysAgo: 2)], PaidRows.None);
        var page = BudgetReport.Build(Today, [], [], [Checking(140000, setDaysAgo: 2)], earlier);
        Assert.Equal("After what's due by today", page.Single(section => section.Title == "CHECKING").Rows[1].Label);
        Assert.Equal("Rent, due Dec 27", page.Single(section => section.Title == "UNTIL PAYDAY").Rows[^1].Label);
    }

    [Fact]
    public void The_budget_counts_rent_due_today_until_checkings_export_shows_it()
    {
        _database.SaveBudgetAccount(Checking(140000, setDaysAgo: 1));
        _database.AddScheduledItem(Paycheck);
        _database.AddScheduledItem(Rent());

        Assert.Equal([Today], Owed(_database.GetForecastSchedule(Today)));
        Assert.StartsWith("No, not comfortably. Checking would go $50.00 under", _database.CheckAffordable(10000, null, Today).Text);
        var before = _database.GetBudgetReport(Today);
        Assert.Equal("$200.00", before.Single(section => section.Title == "CHECKING").Rows.Single(row => row.Label == "After what's due today").Value);
        Assert.Contains(before.Single(section => section.Title == "COMING UP").Rows, row => row.Label == "Rent, due today");

        // The export brings the row, so checking is down by it and it isn't taken off again.
        _database.ImportChecking([new CheckingRow(Today, "OAKHAVEN PROPERTY RENT", -120000, CheckingKind.Other)]);

        Assert.Null(Owed(_database.GetForecastSchedule(Today)));
        Assert.Equal(20000, _database.GetCurrentAccounts(Today).Single().BalanceCents);
        var answer = _database.CheckAffordable(4000, null, Today).Text;
        Assert.StartsWith("Yes.", answer);
        Assert.Contains("checking would be about $160.00 before payday on Jan 8", answer);
        var after = _database.GetBudgetReport(Today);
        Assert.DoesNotContain(after.Single(section => section.Title == "CHECKING").Rows, row => row.Label.StartsWith("After", StringComparison.Ordinal));
        Assert.Contains(after.Single(section => section.Title == "COMING UP").Rows, row => row.Label == "Rent, Jan 28");
    }

    [Fact]
    public void An_open_to_do_with_an_amount_that_is_overdue_always_counts()
    {
        _database.SaveBudgetAccount(Checking(200000));
        _database.AddScheduledItem(Paycheck);
        _database.CompleteCapture(_database.AddCapture("x"), [new SortedItem(ItemKind.Task, "Pay rent", Today.AddDays(-8), 120000, Recurs: new Recurrence(RecurrenceUnit.Month))]);
        _database.CompleteCapture(_database.AddCapture("y"), [new SortedItem(ItemKind.Task, "Storage unit", Today.AddDays(-2), 9000, Recurs: new Recurrence(RecurrenceUnit.Month))]);
        _database.ImportChecking([new CheckingRow(Today.AddDays(-2), "HARBOR STORAGE 0042", -9000, CheckingKind.Other)]);

        var schedule = _database.GetForecastSchedule(Today);

        // The balance was set today, after both were due: a to-do still open is unpaid whatever the balance says.
        Assert.Equal([Today.AddDays(-8)], Owed(schedule, "Pay rent"));
        Assert.Null(Owed(schedule, "Storage unit"));
        var answer = _database.CheckAffordable(10000, null, Today).Text;
        Assert.Contains("• Due and counted as still to come out: Pay rent $1,200.00 (Dec 20).\n", answer);
        Assert.Contains("checking would be about $700.00 before payday on Jan 8", answer);
    }

    private void Run(string sql)
    {
        using var connection = _database.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    private void AddToDo(string title, DateOnly due, long cents, Recurrence recurs) =>
        _database.CompleteCapture(_database.AddCapture(title), [new SortedItem(ItemKind.Task, title, due, cents, Recurs: recurs)]);

    private List<DateOnly> Counted(string label, int days) =>
        BudgetMath.Flows(Today, days, _database.GetForecastSchedule(Today), []).Where(flow => flow.Label == label).Select(flow => flow.DueOn ?? flow.Date).ToList();

    [Fact]
    public void A_repeating_to_do_with_an_amount_counts_each_time_it_repeats()
    {
        _database.SaveBudgetAccount(Checking(100000));
        _database.AddScheduledItem(Paycheck);
        AddToDo("Pay the sitter", new DateOnly(2027, 1, 1), 6000, new Recurrence(RecurrenceUnit.Week));
        AddToDo("Piano lessons", new DateOnly(2027, 1, 5), 8000, new Recurrence(RecurrenceUnit.Month, 1, 5));

        // $60.00 a week is $300.00 by the end of January, and not $60.00 once.
        Assert.Equal([new(2027, 1, 1), new(2027, 1, 8), new(2027, 1, 15), new(2027, 1, 22), new(2027, 1, 29)], Counted("Pay the sitter", 34));
        Assert.Equal([new(2027, 1, 5), new(2027, 2, 5)], Counted("Piano lessons", 40));
        // $1,000.00, two paychecks, five weeks of the sitter and one piano lesson.
        Assert.Equal("$2,320.00", _database.GetBudgetReport(Today).Single(section => section.Title == "CHECKING").Rows.Single(row => row.Label == "Projected Feb 1").Value);
    }

    [Fact]
    public void An_overdue_repeating_to_do_counts_its_due_day_and_then_from_today_on()
    {
        _database.SaveBudgetAccount(Checking(100000));
        _database.AddScheduledItem(Paycheck);
        AddToDo("Pay the sitter", Today.AddDays(-14), 6000, new Recurrence(RecurrenceUnit.Week));
        AddToDo("Trash pickup", Today.AddDays(-2), 2500, new Recurrence(RecurrenceUnit.Week));

        // The day it has been open since, today's, and each week after. The week missed in between doesn't pile up.
        Assert.Equal([Today.AddDays(-14), Today, Today.AddDays(7), Today.AddDays(14)], Counted("Pay the sitter", 15));
        Assert.Equal([Today.AddDays(-2), Today.AddDays(5), Today.AddDays(12)], Counted("Trash pickup", 15));
        Assert.Equal("$855.00", _database.GetBudgetReport(Today).Single(section => section.Title == "CHECKING").Rows.Single(row => row.Label == "After what's due by today").Value);
    }

    [Fact]
    public void A_to_do_moved_off_its_day_repeats_from_its_usual_day()
    {
        var wednesday = new DateOnly(2026, 12, 30);
        var every2Weeks = new Recurrence(RecurrenceUnit.Week, 2);

        Assert.Equal([wednesday.AddDays(3), wednesday.AddDays(14), wednesday.AddDays(28)], BudgetMath.RepeatDates(every2Weeks, wednesday.AddDays(3), wednesday, Today).Take(3));
        Assert.Equal([wednesday, wednesday.AddDays(14)], BudgetMath.RepeatDates(every2Weeks, wednesday, null, Today).Take(2));
        // It looks 400 days ahead, as far as the forecast can, and no further.
        var all = BudgetMath.RepeatDates(new Recurrence(RecurrenceUnit.Day), Today, null, Today);
        Assert.Equal((Today, Today.AddDays(400), 401), (all[0], all[^1], all.Count));
        // Overdue by a month: the due day, then today's on, never the days between.
        Assert.Equal([Today.AddDays(-30), Today, Today.AddDays(1)], BudgetMath.RepeatDates(new Recurrence(RecurrenceUnit.Day), Today.AddDays(-30), null, Today).Take(3));
    }

    [Fact]
    public void A_shopping_item_a_note_or_a_deleted_to_do_with_an_amount_is_no_bill()
    {
        _database.SaveBudgetAccount(Checking(100000));
        _database.AddScheduledItem(Paycheck);
        foreach (var title in new[] { "Dog food", "Sitter rates", "Old gym", "Pay the sitter" })
        {
            AddToDo(title, Today.AddDays(2), 6000, new Recurrence(RecurrenceUnit.Week));
        }

        // What the phones leave out: they count only to-dos that are open and weren't deleted.
        Run("UPDATE items SET kind = 'Shopping' WHERE title = 'Dog food'; UPDATE items SET kind = 'Note' WHERE title = 'Sitter rates'; UPDATE items SET canceled = 1 WHERE title = 'Old gym'");

        var bills = _database.GetForecastSchedule(Today).Where(item => item.IsBill).Select(item => item.Label).ToList();
        Assert.Equal(["Pay the sitter"], bills);
    }

    [Fact]
    public void A_cards_autopay_due_today_counts_until_its_payment_shows()
    {
        _database.SaveBudgetAccount(Checking(140000, setDaysAgo: 1));
        _database.SaveBudgetAccount(Contoso(50000, close: 3));
        _database.AddScheduledItem(Paycheck);

        Assert.Equal(Today, _database.GetCurrentAccounts(Today).Single(account => account.Kind == AccountKind.Card).AutopayOwedOn);
        Assert.Contains("• Due today and counted as still to come out: Contoso Card autopay $500.00.\n", _database.CheckAffordable(80000, null, Today).Text);
        Assert.StartsWith("No, not comfortably.", _database.CheckAffordable(80000, null, Today).Text);

        // The payment in checking's export lowers the card and checking once each, and the autopay isn't counted on top.
        _database.ImportChecking([new CheckingRow(Today, "CONTOSO CARD AUTOPAY", -50000, CheckingKind.CardPayment, "Contoso Card")]);

        var accounts = _database.GetCurrentAccounts(Today);
        Assert.Equal((90000L, 0L, (DateOnly?)null), (accounts[0].BalanceCents, accounts[1].BalanceCents, accounts[1].AutopayOwedOn));
        Assert.StartsWith("Yes.", _database.CheckAffordable(70000, null, Today).Text);
    }

    [Fact]
    public void A_card_payment_in_checking_doesnt_show_a_bill_of_the_same_amount_paid()
    {
        _database.SaveBudgetAccount(Checking(200000, setDaysAgo: 1));
        _database.SaveBudgetAccount(Contoso(50000, close: 3));
        _database.AddScheduledItem(new ScheduledItem("Car loan", -50000, [28]));
        _database.ImportChecking([new CheckingRow(Today, "CONTOSO CARD AUTOPAY", -50000, CheckingKind.CardPayment, "Contoso Card")]);

        Assert.Equal([Today], Owed(_database.GetForecastSchedule(Today), "Car loan"));
        Assert.Null(_database.GetCurrentAccounts(Today)[1].AutopayOwedOn);
    }

    [Fact]
    public void A_bill_charged_to_a_card_today_is_added_to_its_autopay_until_the_card_shows_it()
    {
        _database.SaveBudgetAccount(Checking(140000));
        _database.SaveBudgetAccount(Contoso(30000, setDaysAgo: 1, autopay: 10));
        _database.AddScheduledItem(new ScheduledItem("Streamco", -1500, [28], Account: "Contoso Card"));

        long Autopay() => BudgetMath.Flows(Today, BudgetMath.ForecastDays, _database.GetForecastSchedule(Today), _database.GetCurrentAccounts(Today).Where(account => account.Kind == AccountKind.Card).ToList())[0].Cents;
        Assert.Equal(-31500, Autopay());

        // The card's export has the charge now, so the card's balance holds it once.
        _database.ImportTransactions("Contoso Card", [new ImportedTransaction(Today, "STREAMCO", 1500, "Contoso Card|2026-12-28|STREAMCO|1500")]);

        Assert.Equal(-31500, Autopay());
    }
}
