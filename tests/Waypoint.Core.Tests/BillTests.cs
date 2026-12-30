using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Bills with amounts, and how the forecast, Until payday, and "Can I afford this?" count them.</summary>
public sealed class BillTests : IDisposable
{
    // A Monday. The next paycheck lands Tuesday the 10th, and the one after on Wednesday the 25th.
    private static readonly DateOnly Today = new(2026, 11, 2);
    private static readonly DateTime Now = Today.ToDateTime(new TimeOnly(12, 0));
    private static readonly ScheduledItem Paycheck = new("Paycheck", 85000, [10, 25], true);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
    private readonly WaypointDatabase _database;

    public BillTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private static BudgetAccount Contoso(long balance = 30000) => new("Contoso Card", AccountKind.Card, balance, Today, 250000, 10, 20);

    private OpReply Say(string? name, long? cents, IReadOnlyList<string>? days = null, string? howOften = null, DateTime? at = null, string? account = null) =>
        AssistantOps.Apply(new AssistantOp(AssistantOpKind.BillSet, name, howOften, days ?? [], cents, at, Account: account), _database, 0, Now);

    private void SeedChecking()
    {
        _database.AddScheduledItem(Paycheck);
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 50000, Today));
    }

    [Fact]
    public void A_water_bill_on_the_8th_is_saved_as_a_monthly_bill_from_checking()
    {
        var reply = Say("Water bill", 5500, ["8"]);

        var bill = Assert.Single(_database.GetBills());
        Assert.Equal(("Water bill", -5500L, PayPattern.MonthDays, (string?)null), (bill.Label, bill.AmountCents, bill.Pattern, bill.Account));
        Assert.Equal([8], bill.Days);
        Assert.Contains("$55.00", reply.Text);
        Assert.Contains("Nov 8", reply.Text);
    }

    [Fact]
    public void Saying_the_same_bill_again_changes_it_instead_of_adding_another()
    {
        Say("Water bill", 5500, ["8"]);
        Say("water bill", 5000, ["15"]);

        var bill = Assert.Single(_database.GetBills());
        Assert.Equal((-5000L, 15), (bill.AmountCents, bill.Days.Single()));
    }

    [Fact]
    public void Anything_missing_is_asked_for_and_nothing_is_saved()
    {
        Assert.True(Say("Water bill", null, ["8"]).IsAnswer);
        Assert.Contains("day of the month", Say("Water bill", 5500, howOften: "monthly").Text);
        Assert.Contains("next due", Say("Gym", 1500, howOften: "weekly").Text);
        Assert.Contains("How often", Say("Gym", 1500, howOften: "yearly").Text);
        Assert.Empty(_database.GetBills());
    }

    [Fact]
    public void A_weekly_bill_starts_from_its_next_due_date()
    {
        Say("Bus pass", 1000, howOften: "weekly", at: new DateTime(2026, 11, 4));

        var bill = Assert.Single(_database.GetBills());
        Assert.Equal(new DateOnly(2026, 11, 11), BudgetMath.NextOccurrence(bill, new DateOnly(2026, 11, 5)));
    }

    [Theory]
    [InlineData("weekly")]
    [InlineData("biweekly")]
    public void A_bill_with_a_first_due_date_ahead_isnt_due_before_it(string howOften)
    {
        // Added on Monday Nov 2, first due Wednesday Nov 18: the Wednesdays before that aren't charged.
        var reply = Say("Bus pass", 10000, howOften: howOften, at: new DateTime(2026, 11, 18));

        var bill = Assert.Single(_database.GetBills());
        Assert.Contains("next due Nov 18", reply.Text);
        Assert.Equal(new DateOnly(2026, 11, 18), BudgetMath.NextOccurrence(bill, Today));
        Assert.False(BudgetMath.Falls(bill, new DateOnly(2026, 11, 4)));
        var flows = BudgetMath.Flows(Today, 30, [bill], []);
        Assert.Equal(new DateOnly(2026, 11, 18), flows[0].Date);
        Assert.Equal(howOften == "weekly" ? 3 : 2, flows.Count);
    }

    [Fact]
    public void A_payday_before_its_anchor_still_counts()
    {
        // Pay schedules are read backwards from their anchor too, for paychecks already received.
        var pay = new ScheduledItem("Paycheck", 85000, [], false, PayPattern.Biweekly, new DateOnly(2026, 11, 20));

        Assert.True(BudgetMath.Falls(pay, new DateOnly(2026, 11, 6)));
    }

    [Fact]
    public void A_bill_on_a_card_names_the_card_and_an_unknown_card_is_asked_about()
    {
        _database.SaveBudgetAccount(Contoso());

        Assert.Contains("Which card", Say("Streamco", 900, ["6"], account: "Amex").Text);
        Assert.Empty(_database.GetBills());

        Say("Streamco", 900, ["6"], account: "contoso card");
        Assert.Equal("Contoso Card", Assert.Single(_database.GetBills()).Account);

        Say("Streamco", 900, ["6"], account: "checking");
        Assert.Null(Assert.Single(_database.GetBills()).Account);
    }

    [Fact]
    public void Changing_a_bill_without_naming_its_card_keeps_the_card()
    {
        _database.SaveBudgetAccount(Contoso());
        Say("Phone plan", 4500, ["12"], account: "Contoso Card");

        var reply = Say("Phone plan", 5000, ["12"]);

        Assert.Equal("Phone plan is $50.00 on the 12th of each month on Contoso Card, next due Nov 12", reply.Text);
        Assert.Equal(("Contoso Card", -5000L), (Assert.Single(_database.GetBills()).Account, _database.GetBills()[0].AmountCents));
        // A new day with no card named keeps it too, and so does a blank name.
        Say("Phone plan", 5000, ["14"], account: " ");
        Assert.Equal(("Contoso Card", 14), (Assert.Single(_database.GetBills()).Account, _database.GetBills()[0].Days.Single()));
    }

    [Theory]
    [InlineData("checking")]
    [InlineData("Debit")]
    public void Saying_checking_or_debit_moves_a_bill_off_its_card(string account)
    {
        _database.SaveBudgetAccount(Contoso());
        Say("Phone plan", 4500, ["12"], account: "Contoso Card");

        var reply = Say("Phone plan", 5000, ["12"], account: account);

        Assert.Equal("Phone plan is $50.00 on the 12th of each month, next due Nov 12", reply.Text);
        Assert.Null(Assert.Single(_database.GetBills()).Account);
        // Once on checking it stays there until a card is named.
        Say("Phone plan", 5500, ["12"]);
        Assert.Null(Assert.Single(_database.GetBills()).Account);
    }

    [Fact]
    public void Bills_can_be_listed_and_removed()
    {
        Say("Water bill", 5500, ["8"]);
        Say("Internet", 6000, ["20"]);

        var shown = AssistantOps.Apply(new AssistantOp(AssistantOpKind.BillShow), _database, 0, Now);
        Assert.Contains("Water bill: $55.00", shown.Text);
        Assert.Contains("Internet: $60.00", shown.Text);

        Assert.Contains("Which bill", _database.RemoveBill("Gym").Text);
        _database.RemoveBill("water");
        Assert.Equal("Internet", Assert.Single(_database.GetBills()).Label);
    }

    [Fact]
    public void Removing_a_bill_never_touches_the_paycheck()
    {
        SeedChecking();

        _database.RemoveBill("Paycheck");

        Assert.Single(_database.GetSchedule());
    }

    [Fact]
    public void Can_I_afford_this_counts_a_bill_due_before_payday()
    {
        SeedChecking();
        Say("Water bill", 5500, ["4"]);

        var answer = _database.CheckAffordable(1000, null, Today);

        Assert.Contains("$435.00 before payday on Nov 10", answer.Text);
        Assert.Contains("Water bill $55.00 on Nov 4", answer.Text);
    }

    [Fact]
    public void A_card_in_credit_is_never_income_or_the_payday()
    {
        // A refund left Contoso Card $25.00 in credit. Its autopay on the 5th takes nothing, and pays nothing in.
        BudgetAccount[] cards = [new("Contoso Card", AccountKind.Card, -2500, Today, AutopayDay: 5)];
        ScheduledItem[] schedule = [Paycheck, new("Rent", -40000, [8])];

        Assert.DoesNotContain(BudgetMath.Flows(Today, BudgetMath.ForecastDays, schedule, cards), flow => flow.IsCard);
        var outlook = BudgetMath.UntilPayday(50000, Today, schedule, cards);
        Assert.Equal(new DateOnly(2026, 11, 10), outlook.Payday!.Date);
        Assert.Equal((10000L, new DateOnly(2026, 11, 8)), (outlook.LowestCents, outlook.LowestOn));
        Assert.Equal("Rent", Assert.Single(outlook.Bills).Label);

        // A bill charged to it is paid from the credit first.
        ScheduledItem[] charged = [Paycheck, new("Phone", -4000, [3], Account: "Contoso Card")];
        Assert.Equal(-1500, Assert.Single(BudgetMath.Flows(Today, 5, charged, cards)).Cents);
    }

    [Fact]
    public void Until_payday_and_lowest_ahead_include_bills()
    {
        SeedChecking();
        Say("Rent", 40000, ["5"]);

        var schedule = _database.GetForecastSchedule();
        var outlook = BudgetMath.UntilPayday(50000, Today, schedule, []);
        Assert.Equal((10000L, new DateOnly(2026, 11, 5)), (outlook.LowestCents, outlook.LowestOn));
        Assert.Equal("Rent", Assert.Single(outlook.Bills).Label);

        Assert.Equal((10000L, new DateOnly(2026, 11, 5)), BudgetMath.LowestAhead(50000, Today, BudgetMath.ForecastDays, schedule, [])!.Value);

        var report = _database.GetBudgetReport(Today);
        // Money going out shows with a minus, the same as under Coming up.
        Assert.Contains(report.Single(section => section.Title == "UNTIL PAYDAY").Rows, row => row.Label == "Rent, Nov 5" && row.Value == "-$400.00");
    }

    [Fact]
    public void A_card_bill_reaches_checking_through_the_autopay_for_its_statement()
    {
        // Contoso Card closes on the 10th and autopays on the 20th. A charge by the 10th makes the Nov 20 autopay,
        // and one after it waits for December's.
        var card = Contoso();
        ScheduledItem[] bills =
        [
            new("Streamco", -1200, [5], Account: "Contoso Card"),
            new("Gym", -3000, [15], Account: "Contoso Card"),
        ];

        var flows = BudgetMath.Flows(Today, BudgetMath.ForecastDays, bills, [card]);

        var autopay = Assert.Single(flows);
        Assert.Equal((new DateOnly(2026, 11, 20), -31200L, true), (autopay.Date, autopay.Cents, autopay.IsCard));
    }

    [Fact]
    public void A_card_bill_without_a_close_day_counts_until_the_day_before_autopay()
    {
        var card = Contoso() with { CloseDay = null };
        ScheduledItem[] bills = [new("Gym", -3000, [15], Account: "Contoso Card")];

        Assert.Equal(-33000, Assert.Single(BudgetMath.Flows(Today, BudgetMath.ForecastDays, bills, [card])).Cents);
    }

    [Fact]
    public void A_bill_on_a_card_with_no_autopay_day_counts_against_checking_on_its_due_date()
    {
        // Nothing says when this card is paid, so its bill can't wait for an autopay that never comes.
        var card = Contoso() with { CloseDay = null, AutopayDay = null };
        ScheduledItem[] bills = [new("Streamco", -1500, [8], Account: "Contoso Card")];

        var flow = Assert.Single(BudgetMath.Flows(Today, BudgetMath.ForecastDays, bills, [card]));
        Assert.Equal((new DateOnly(2026, 11, 8), "Streamco", -1500L, false), (flow.Date, flow.Label, flow.Cents, flow.IsCard));
        Assert.Equal((48500L, new DateOnly(2026, 11, 8)), BudgetMath.LowestAhead(50000, Today, BudgetMath.ForecastDays, bills, [card])!.Value);
    }

    [Fact]
    public void A_cards_closing_and_autopay_days_are_set_with_its_limit_and_its_bills_then_leave_with_the_autopay()
    {
        SeedChecking();
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 30000, Today));
        Say("Streamco", 1500, ["8"], account: "Contoso Card");
        Assert.Contains("I don't know when it's paid, so it's counted as coming out of checking now", _database.CheckAffordable(20000, "Contoso Card", Today).Text);

        var reply = _database.SetCardLimit("Contoso Card", 250000, Today, "10", "20th");

        Assert.Equal(new OpReply("Contoso Card limit is now $2,500.00. It closes on the 10th. Autopay is on the 20th"), reply);
        var card = _database.GetBudgetAccounts().Single(account => account.Kind == AccountKind.Card);
        Assert.Equal((250000L, 10, 20), (card.LimitCents!.Value, card.CloseDay!.Value, card.AutopayDay!.Value));
        // The card's balance and the bill charged by the close now leave checking on the 20th.
        var autopay = Assert.Single(BudgetMath.Flows(Today, BudgetMath.ForecastDays, _database.GetBills(), [card]));
        Assert.Equal((new DateOnly(2026, 11, 20), -31500L, true), (autopay.Date, autopay.Cents, autopay.IsCard));
        Assert.Contains("comes out with the Nov 20 autopay", _database.CheckAffordable(20000, "Contoso Card", Today).Text);
    }

    [Fact]
    public void A_cards_days_can_be_set_without_its_limit_and_cleared_again()
    {
        // An empty field keeps what's there, and 0 or none clears a day.
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 30000, Today, 250000));

        Assert.Equal(new OpReply("Contoso Card autopay is on the 3rd"), _database.SetCardLimit("Contoso Card", null, Today, "", "3"));
        Assert.Equal(new OpReply("Contoso Card closes on the 22nd"), _database.SetCardLimit("Contoso Card", null, Today, "22", null));
        var card = _database.GetBudgetAccounts().Single();
        Assert.Equal((250000L, 22, 3), (card.LimitCents!.Value, card.CloseDay!.Value, card.AutopayDay!.Value));

        Assert.Equal(new OpReply("Contoso Card has no closing day now. Autopay is off"), _database.SetCardLimit("Contoso Card", null, Today, "0", "None"));
        card = _database.GetBudgetAccounts().Single();
        Assert.Equal((250000L, (int?)null, (int?)null), (card.LimitCents!.Value, card.CloseDay, card.AutopayDay));
    }

    [Theory]
    [InlineData("32", "", "What day of the month does it close, such as 21?")]
    [InlineData("soon", "", "What day of the month does it close, such as 21?")]
    [InlineData("", "40", "What day of the month is autopay, such as 15?")]
    [InlineData("10", "the end", "What day of the month is autopay, such as 15?")]
    [InlineData("", "", "What's the card's limit?")]
    public void A_cards_day_that_isnt_a_day_of_the_month_is_asked_about_and_nothing_changes(string close, string autopay, string asked)
    {
        _database.SaveBudgetAccount(new BudgetAccount("Contoso Card", AccountKind.Card, 30000, Today, 250000, 9, 3));

        Assert.Equal(new OpReply(asked, true), _database.SetCardLimit("Contoso Card", null, Today, close, autopay));
        var card = _database.GetBudgetAccounts().Single();
        Assert.Equal((250000L, 9, 3), (card.LimitCents!.Value, card.CloseDay!.Value, card.AutopayDay!.Value));
    }

    [Fact]
    public void A_bill_on_a_card_thats_gone_counts_against_checking()
    {
        ScheduledItem[] bills = [new("Gym", -3000, [15], Account: "Old card")];

        var flow = Assert.Single(BudgetMath.Flows(Today, BudgetMath.ForecastDays, bills, []));
        Assert.Equal(("Gym", -3000L), (flow.Label, flow.Cents));
    }

    [Fact]
    public void A_recurring_to_do_with_the_same_name_as_a_bill_isnt_counted_twice()
    {
        _database.CompleteCapture(_database.AddCapture("x"), [new SortedItem(ItemKind.Task, "Water bill", Today.AddDays(10), 5500, Recurs: new Recurrence(RecurrenceUnit.Month))]);
        _database.CompleteCapture(_database.AddCapture("y"), [new SortedItem(ItemKind.Task, "Car insurance", Today.AddDays(8), 9000, Recurs: new Recurrence(RecurrenceUnit.Month))]);
        Say("Water bill", 5500, ["8"]);

        var schedule = _database.GetForecastSchedule();

        Assert.Single(schedule, item => item.Label == "Water bill");
        Assert.Single(schedule, item => item.Label == "Car insurance");
    }

    [Fact]
    public void An_older_schedule_reads_back_with_no_account()
    {
        _database.AddScheduledItem(new ScheduledItem("Savings transfer", -9500, [12, 28]));

        Assert.Null(Assert.Single(_database.GetSchedule()).Account);
    }

    [Fact]
    public void The_sorter_reads_the_account_on_an_op()
    {
        const string json = """
            {"items":[],"changes":[],"answer":null,"monthly_budget_cents":null,"budget_ops":[],"focus_ref":null,
             "ops":[{"op":"bill_set","name":"Water bill","text":null,"next":null,"account":"Contoso Card","entries":["8"],"amount_cents":5500,"at":null,"until":null}]}
            """;

        using var document = System.Text.Json.JsonDocument.Parse(json);
        var op = Assert.Single(SortedItemParser.ParseResult(document.RootElement).Ops!);
        Assert.Equal((AssistantOpKind.BillSet, "Contoso Card", 5500L), (op.Kind, op.Account, op.AmountCents!.Value));
        Assert.Contains("\"account\"", AiSorter.Schema);
        Assert.Contains("bill_set", AiSorter.Schema);
    }
}
