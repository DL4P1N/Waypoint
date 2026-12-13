using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Budget.Teller;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Payment app money is a question with three equal answers: paid me back for a purchase, money earned or given, or my
/// own money moved. It's never matched without asking, and an answer can be changed.
/// </summary>
public sealed class PaymentAppTests : IDisposable
{
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly DateOnly _today = DateOnly.FromDateTime(DateTime.Now);

    public PaymentAppTests()
    {
        _database = new WaypointDatabase(_path);
        _database.SaveCategory(new BudgetCategory("Meals out", 8000));
        _database.SaveCategory(new BudgetCategory("Fun", 10000));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private long Spend(string title, long cents, string category = "Meals out", int daysAgo = 1)
    {
        var capture = _database.AddCapture(title);
        _database.CompleteCapture(capture, [new SortedItem(ItemKind.Expense, title, _today.AddDays(-daysAgo), cents, Category: category)]);
        return _database.GetSpending(_today.AddDays(-90), _today).Single(row => row.Title == title).Id;
    }

    private SpendingRow Row(string title) => _database.GetSpending(_today.AddDays(-90), _today).Single(row => row.Title == title);

    private long Repaid(string title) => Row(title).ReimbursedCents;

    private bool Add(string id, long cents, string? note = null, string payer = "Sam Lee", int daysAgo = 0) =>
        _database.AddPaymentAppMoney(new PaymentAppRepayment($"app|{id}", payer, cents, note, _today.AddDays(-daysAgo)));

    private PaymentAppRepayment Answered(string id) => _database.GetAnsweredRepayments(_today).Single(money => money.MessageId == $"app|{id}");

    private long IncomeThisYear() => _database.GetOtherIncome(_today.Year).Sum(income => income.AmountCents);

    [Fact]
    public void Money_that_came_in_is_never_matched_without_asking_even_with_one_food_purchase()
    {
        Spend("Chipotle", 3000);

        Assert.True(Add("m1", 1200));

        Assert.Equal(0, Repaid("Chipotle"));
        var waiting = Assert.Single(_database.GetWaitingRepayments());
        Assert.Equal(PaymentAppAnswers.Waiting, waiting.Answer);
        Assert.Empty(waiting.Shares ?? []);
        Assert.Empty(_database.GetAnsweredRepayments(_today));
    }

    [Fact]
    public void The_same_payment_is_kept_once()
    {
        Assert.True(Add("m1", 1200));

        Assert.False(Add("m1", 1200));
        Assert.Single(_database.GetWaitingRepayments());
    }

    [Fact]
    public void The_question_and_the_answers_read_the_same_everywhere()
    {
        var money = new PaymentAppRepayment("app|m1", "Alex Rivera", 2000, "tacos", new DateOnly(2026, 12, 3));

        Assert.Equal("$20.00 came in from Alex Rivera for tacos on Dec 3. What was it?", PaymentAppAnswers.Question(money));
        Assert.Equal("$20.00 came in from Alex Rivera on Dec 3. What was it?", PaymentAppAnswers.Question(money with { Note = null }));
        Assert.Equal("$20.00 from Alex Rivera, Dec 3: paid back Blue Plate", PaymentAppAnswers.Answered(money with { Answer = PaymentAppAnswers.PaidBack, Shares = [new RepaymentShare(7, "TST*BLUE PLATE", 2000)] }));
        Assert.Equal("$20.00 from Alex Rivera, Dec 3: money earned or given", PaymentAppAnswers.Answered(money with { Answer = PaymentAppAnswers.Income }));
        Assert.Equal("$20.00 from Alex Rivera, Dec 3: my own money moved", PaymentAppAnswers.Answered(money with { Answer = PaymentAppAnswers.Moved }));
    }

    [Fact]
    public void Paid_back_comes_off_that_purchase_and_shows_as_answered()
    {
        var chipotle = Spend("Chipotle", 3000);
        Spend("Thai Place", 3000);
        Add("m1", 1200);
        var before = _database.GetSpending(_today.AddDays(-5), _today).Sum(row => row.NetCents);

        var reply = _database.MatchRepaymentTo("app|m1", chipotle);

        Assert.Equal("Marked $12.00 from Sam Lee repaid on Chipotle", reply.Text);
        Assert.Equal(1200, Repaid("Chipotle"));
        Assert.Equal(0, Repaid("Thai Place"));
        Assert.Equal(before - 1200, _database.GetSpending(_today.AddDays(-5), _today).Sum(row => row.NetCents));
        Assert.Empty(_database.GetWaitingRepayments());
        var answered = Answered("m1");
        Assert.Equal(PaymentAppAnswers.PaidBack, answered.Answer);
        Assert.Equal([new RepaymentShare(chipotle, "Chipotle", 1200)], answered.Shares);
        Assert.Equal(0, IncomeThisYear());
    }

    [Fact]
    public void Paid_back_never_comes_off_past_what_the_purchase_cost()
    {
        var bakery = Spend("Corner Bakery", 1000);
        Add("m1", 600);
        Add("m2", 800, payer: "Alex Rivera");
        Add("m3", 300, payer: "Riley Park");

        Assert.Equal("Marked $6.00 from Sam Lee repaid on Corner Bakery", _database.MatchRepaymentTo("app|m1", bakery).Text);
        Assert.Equal("Marked $4.00 from Alex Rivera repaid on Corner Bakery. $4.00 is left. What was the rest?", _database.MatchRepaymentTo("app|m2", bakery).Text);

        Assert.Equal(1000, Repaid("Corner Bakery"));
        Assert.Equal(0, Row("Corner Bakery").NetCents);

        // Once nothing is left, it can't be picked.
        Assert.Equal("Couldn't find that purchase", _database.MatchRepaymentTo("app|m3", bakery).Text);
        Assert.Equal(["app|m2", "app|m3"], _database.GetWaitingRepayments().Select(money => money.MessageId));
    }

    [Fact]
    public void Paid_back_adds_to_a_repayment_recorded_on_the_purchase_without_counting_twice()
    {
        var bakery = Spend("Corner Bakery", 3000);
        _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.Reimburse, "Corner Bakery", 1000, null), _today);
        Assert.Equal(1000, Repaid("Corner Bakery"));
        Add("m1", 2500);

        _database.MatchRepaymentTo("app|m1", bakery);

        // Only what was left of the charge comes off, and reading it again doesn't add it again.
        Assert.Equal(3000, Repaid("Corner Bakery"));
        Assert.Equal(3000, Repaid("Corner Bakery"));
        Assert.Equal(0, Row("Corner Bakery").NetCents);
    }

    [Fact]
    public void Money_earned_or_given_counts_as_income_and_not_against_spending()
    {
        Spend("Chipotle", 3000);
        Add("m1", 4500, "dog sitting", payer: "Alex Rivera");

        var reply = _database.CountRepaymentAsIncome("app|m1");

        Assert.Equal("$45.00 from Alex Rivera counts as income", reply.Text);
        Assert.Equal(0, Repaid("Chipotle"));
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal(PaymentAppAnswers.Income, Answered("m1").Answer);
        var income = Assert.Single(_database.GetOtherIncome(_today.Year));
        Assert.Equal(("Alex Rivera", 4500L, _today), (income.Source, income.AmountCents, income.Date));
    }

    [Fact]
    public void Moved_my_own_money_isnt_counted_anywhere()
    {
        Spend("Chipotle", 3000);
        Add("m1", 1200);

        var reply = _database.ClearRepaymentById("app|m1");

        Assert.Equal("$12.00 from Sam Lee won't count in your budget", reply.Text);
        Assert.Equal(0, Repaid("Chipotle"));
        Assert.Equal(0, IncomeThisYear());
        Assert.Equal(PaymentAppAnswers.Moved, Answered("m1").Answer);
    }

    [Fact]
    public void An_answered_payment_cant_be_answered_again_until_its_reopened()
    {
        var chipotle = Spend("Chipotle", 3000);
        Add("m1", 1200);
        _database.ClearRepaymentById("app|m1");

        Assert.Equal(PaymentAppAnswers.AlreadyAnswered, _database.MatchRepaymentTo("app|m1", chipotle).Text);
        Assert.Equal(PaymentAppAnswers.AlreadyAnswered, _database.CountRepaymentAsIncome("app|m1").Text);
        Assert.Equal(PaymentAppAnswers.AlreadyAnswered, _database.ClearRepaymentById("app|m1").Text);
        Assert.Equal(0, Repaid("Chipotle"));
    }

    [Fact]
    public void Changing_a_paid_back_answer_puts_the_purchase_back()
    {
        var chipotle = Spend("Chipotle", 3000);
        Add("m1", 1200);
        _database.MatchRepaymentTo("app|m1", chipotle);

        var reply = _database.ReopenRepayment("app|m1");

        Assert.Equal("Asking again about $12.00 from Sam Lee", reply.Text);
        Assert.Equal(0, Repaid("Chipotle"));
        var waiting = Assert.Single(_database.GetWaitingRepayments());
        Assert.Empty(waiting.Shares ?? []);
        Assert.Empty(_database.GetAnsweredRepayments(_today));
        Assert.Equal("That payment is already waiting for an answer", _database.ReopenRepayment("app|m1").Text);

        // It can then be answered another way.
        _database.CountRepaymentAsIncome("app|m1");
        Assert.Equal(1200, IncomeThisYear());
        Assert.Equal(0, Repaid("Chipotle"));
    }

    [Fact]
    public void Changing_an_income_answer_takes_it_out_of_income()
    {
        Add("m1", 4500);
        _database.CountRepaymentAsIncome("app|m1");
        Assert.Equal(4500, IncomeThisYear());

        _database.ReopenRepayment("app|m1");

        Assert.Equal(0, IncomeThisYear());
        Assert.Single(_database.GetWaitingRepayments());
    }

    [Fact]
    public void Answered_ones_show_for_a_few_weeks_newest_first()
    {
        Add("old", 500, daysAgo: WaypointDatabase.AnsweredShownDays + 5);
        Add("older", 600, daysAgo: 10);
        Add("newer", 700, daysAgo: 2);
        foreach (var id in new[] { "old", "older", "newer" })
        {
            _database.ClearRepaymentById($"app|{id}");
        }

        Assert.Equal(["app|newer", "app|older"], _database.GetAnsweredRepayments(_today).Select(money => money.MessageId));
    }

    [Fact]
    public void A_typed_answer_settles_it_and_stops_at_the_charge()
    {
        Spend("Chipotle", 1000);
        Add("m1", 1200);

        var reply = _database.MatchRepayment(null, "chipotle", _today);

        Assert.Equal("Marked $10.00 from Sam Lee repaid on Chipotle. $2.00 is left. What was the rest?", reply.Text);
        Assert.Equal(1000, Repaid("Chipotle"));
        Assert.Equal(200, Assert.Single(_database.GetWaitingRepayments()).LeftCents);
    }

    [Fact]
    public void A_typed_answer_picks_the_right_payer()
    {
        Spend("Chipotle", 3000);
        Spend("Tacos", 3000);
        Add("m1", 1200, payer: "Sam Lee");
        Add("m2", 800, payer: "Alex Rivera");

        _database.MatchRepayment("alex", "tacos", _today);

        Assert.Equal(800, Repaid("Tacos"));
        Assert.Equal("Sam Lee", Assert.Single(_database.GetWaitingRepayments()).Payer);
    }

    [Fact]
    public void A_purchase_it_cant_find_leaves_the_repayment_waiting()
    {
        Add("m1", 1200);

        Assert.Contains("Couldn't find", _database.MatchRepayment(null, "nowhere", _today).Text);
        Assert.Single(_database.GetWaitingRepayments());
    }

    [Theory]
    [InlineData("Trader Joe's", "Trader Joes")]
    [InlineData("TRADER JOES #123", "Trader Joes")]
    [InlineData("Trader Joe's Marketplace", "Trader Joes")]
    [InlineData("TRADER JOES #123", "trader joe's")]
    [InlineData("Trader Joe's", "TRADER JOES")]
    [InlineData("Trader Joe's", "trader joes groceries")]
    [InlineData("TST* PANERA 0042", "panera")]
    public void Typed_names_match_without_case_punctuation_or_store_numbers(string title, string typed) =>
        Assert.True(WaypointDatabase.Names(title, typed));

    [Theory]
    [InlineData("Chipotle", "Trader Joes")]
    [InlineData("TRADER JOES #123", "123")]
    [InlineData("TRADER JOES #123", "  ")]
    public void Other_names_dont_match(string title, string typed) =>
        Assert.False(WaypointDatabase.Names(title, typed));

    [Fact]
    public void A_typed_name_finds_a_purchase_written_differently()
    {
        Spend("TRADER JOES #123", 2000, "Fun");
        Add("m1", 640, payer: "Riley Park");

        var reply = _database.MatchRepayment(null, "Trader Joes", _today);

        Assert.Equal("Marked $6.40 from Riley Park repaid on Trader Joes", reply.Text);
        Assert.Equal(640, Repaid("TRADER JOES #123"));
        Assert.Empty(_database.GetWaitingRepayments());
    }

    [Fact]
    public void Of_several_matches_one_the_money_fits_inside_wins_then_the_newest()
    {
        Spend("Trader Joe's small", 300, daysAgo: 1);
        Spend("Trader Joe's older", 2000, daysAgo: 5);
        Spend("Trader Joe's newer", 2000, daysAgo: 2);
        Add("m1", 640);

        _database.MatchRepayment(null, "trader joes", _today);

        Assert.Equal(640, Repaid("Trader Joe's newer"));
        Assert.Equal(0, Repaid("Trader Joe's older"));
        Assert.Equal(0, Repaid("Trader Joe's small"));
    }

    [Fact]
    public void A_name_it_cant_find_lists_the_purchases_it_could_be()
    {
        Spend("Movie night", 3000, "Fun");
        Add("m1", 1200);

        var reply = _database.MatchRepayment(null, "Trader Joes", _today);

        Assert.StartsWith("Couldn't find a recent Trader Joes purchase", reply.Text);
        Assert.Contains("Movie Night", reply.Text, StringComparison.OrdinalIgnoreCase);
        Assert.Contains("$30.00 left", reply.Text);
        Assert.Single(_database.GetWaitingRepayments());
    }

    [Fact]
    public void A_fully_repaid_purchase_isnt_offered_again()
    {
        var bakery = Spend("Corner Bakery", 1000, daysAgo: 2);
        Spend("Thai Place", 2000, daysAgo: 3);
        Add("m1", 1000);
        Add("m2", 500, payer: "Alex Rivera");
        _database.MatchRepaymentTo("app|m1", bakery);

        var candidates = _database.GetRepaymentCandidates(Assert.Single(_database.GetWaitingRepayments()));

        Assert.Equal(["Thai Place"], candidates.Select(candidate => candidate.Title));
    }

    [Fact]
    public void Moved_my_own_money_by_payer_leaves_spending_alone()
    {
        Spend("Chipotle", 3000);
        Spend("Tacos", 3000);
        Add("m1", 1200);

        _database.ClearRepayment(null);

        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal(0, Repaid("Chipotle"));
        Assert.Equal(PaymentAppAnswers.NoneWaiting, _database.ClearRepayment(null).Text);
    }

    [Fact]
    public void Ops_reach_the_repayments()
    {
        Spend("Chipotle", 3000);
        Spend("Tacos", 3000);
        Add("m1", 1200);

        var reply = AssistantOps.Apply(new AssistantOp(AssistantOpKind.RepaymentMatch, Name: "tacos"), _database, 0, DateTime.Now);

        Assert.Contains("Tacos", reply.Text);
        Assert.Equal(1200, Repaid("Tacos"));
    }

    [Fact]
    public void Waiting_repayments_reach_the_sorters_prompt()
    {
        var context = new AssistantContext(DateTime.Now, [], [], WaitingRepayments: [new PaymentAppRepayment("m1", "Sam Lee", 1200, "tacos", _today)]);

        var prompt = AiSorter.BuildPrompt("that was chipotle", DateTime.Now, context);

        Assert.Contains("Waiting repayments", prompt);
        Assert.Contains("Sam Lee", prompt);
    }

    [Fact]
    public void Money_in_from_the_app_in_checking_is_a_question_and_money_out_stays_spending()
    {
        var rows = CheckingImport.Parse("""
            Date,Details,Amount,Balance
            11/02/2026,TAILSPIN PAY TO BANK 261102,600.00,1588.00
            11/02/2026,TAILSPIN PAY PAYMENT 261102,-12.00,988.00
            11/02/2026,TAILSPIN PAY PAYMENT FROM ALEX,25.00,1013.00
            """);

        Assert.Equal(CheckingKind.Other, rows.Single(row => row.Cents == 60000).Kind);
        Assert.Equal(CheckingKind.Spending, rows.Single(row => row.Cents < 0).Kind);
        Assert.NotEqual(CheckingKind.Spending, rows.Single(row => row.Cents == 2500).Kind);
        Assert.True(CheckingImport.IsPaymentAppMoney("TAILSPIN PAY TO BANK 261102", 60000));
        Assert.False(CheckingImport.IsPaymentAppMoney("TAILSPIN PAY PAYMENT 261102", -1200));
        Assert.False(CheckingImport.IsPaymentAppMoney("PAYROLL TAILSPIN PAY", 60000));
    }

    [Fact]
    public void A_checking_export_asks_once_about_app_money_and_never_counts_it_as_spending()
    {
        _database.SaveBudgetAccount(new BudgetAccount(CheckingImport.CheckingAccount, AccountKind.Checking, 100000, _today.AddDays(-30)));
        var day = _today.AddDays(-2);
        var csv = $"""
            Date,Details,Amount,Balance
            {day:MM/dd/yyyy},TAILSPIN PAY PAYMENT FROM SAM,20.00,1020.00
            {day:MM/dd/yyyy},TAILSPIN PAY PAYMENT 1,-8.00,1012.00
            """;

        var first = _database.ImportStatement(csv);
        var again = _database.ImportStatement(csv);

        Assert.Equal((1, 1), (first.Added, first.Questions));
        Assert.Equal((0, 0), (again.Added, again.Questions));
        var waiting = Assert.Single(_database.GetWaitingRepayments());
        Assert.StartsWith(WaypointDatabase.CheckingMoneyPrefix, waiting.MessageId);
        Assert.Equal(("Tailspin Pay", 2000L, day), (waiting.Payer, waiting.Cents, waiting.ReceivedOn));
        Assert.Equal([800L], _database.GetSpending(day, _today).Select(row => row.AmountCents));
    }

    [Fact]
    public void A_transfer_to_the_bank_never_confirms_a_paycheck_even_at_the_same_amount()
    {
        _database.SaveBudgetAccount(new BudgetAccount(CheckingImport.CheckingAccount, AccountKind.Checking, 100000, _today));
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [_today.Day]));
        var day = _today.ToString("MM/dd/yyyy");

        _database.ImportChecking(CheckingImport.Parse($"Date,Details,Amount,Balance\n{day},TAILSPIN PAY TO BANK 1,850.00,1850.00\n"));

        Assert.Empty(_database.GetPayDeposits());
    }

    [Fact]
    public void Bank_sync_brings_posted_app_money_in_checking_to_ask_about()
    {
        var day = new DateOnly(2026, 12, 3);
        TellerTransaction[] transactions =
        [
            new("tx-in", "acct", day, "TAILSPIN PAY TRANSFER", 20.00m, false),
            new("tx-pending", "acct", day, "TAILSPIN PAY TRANSFER", 30.00m, true),
            new("tx-out", "acct", day, "TAILSPIN PAY PAYMENT", -15.00m, false),
            new("tx-pay", "acct", day, "PAYROLL CONTOSO", 900.00m, false),
        ];

        var mapped = TellerMapping.Map(AccountKind.Checking, "Northwind Bank checking", transactions);

        var money = Assert.Single(mapped.AppMoney);
        Assert.Equal(new PaymentAppRepayment("teller|tx-in", "Tailspin Pay", 2000, null, day), money);
        Assert.Equal([1500L], mapped.Purchases.Select(row => row.Row.AmountCents));
        Assert.Empty(TellerMapping.Map(AccountKind.Card, "Contoso Card", [new("tx-card", "acct", day, "TAILSPIN PAY TRANSFER", 20.00m, false)]).AppMoney);
    }

    [Fact]
    public void The_same_money_from_a_checking_export_and_bank_sync_is_asked_about_once()
    {
        var day = _today.AddDays(-3);

        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment($"checking|{day:O}|TAILSPIN PAY|2000|1", "Tailspin Pay", 2000, null, day)));
        Assert.False(_database.AddPaymentAppMoney(new PaymentAppRepayment("teller|tx-1", "Tailspin Pay", 2000, null, day.AddDays(1))));

        // That checking row is tx-1's now, so another bank sync payment of the same amount is another payment.
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("teller|tx-2", "Tailspin Pay", 2000, null, day.AddDays(-2))));

        // A different amount, or the same one days later, is other money.
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("teller|tx-3", "Tailspin Pay", 2100, null, day)));
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("teller|tx-4", "Tailspin Pay", 2000, null, day.AddDays(3))));

        // The other way round too.
        Assert.False(_database.AddPaymentAppMoney(new PaymentAppRepayment($"checking|{day:O}|TAILSPIN PAY|2100|1", "Tailspin Pay", 2100, null, day)));

        // The app's own export isn't a bank row, so it's kept beside them.
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("app|t-1", "Sam Lee", 2000, null, day)));
        Assert.Equal(5, _database.GetWaitingRepayments().Count);
    }

    [Fact]
    public void A_second_like_payment_a_day_later_is_asked_about_and_bank_sync_reading_again_asks_nothing()
    {
        var day = _today.AddDays(-4);
        PaymentAppRepayment Teller(string id, DateOnly on) => new($"teller|{id}", "Tailspin Pay", 3000, null, on);
        PaymentAppRepayment Checking(DateOnly on) => new($"checking|{on:O}|TAILSPIN PAY CASHOUT MADE UP ME|3000|1", "Tailspin Pay", 3000, null, on);

        // Bank sync read the first; the checking file's row that day is that one.
        Assert.True(_database.AddPaymentAppMoney(Teller("tx-1", day)));
        Assert.False(_database.AddPaymentAppMoney(Checking(day)));

        // Bank sync reads its last few days again each time: the same one is still the same money.
        Assert.False(_database.AddPaymentAppMoney(Teller("tx-1", day)));

        // A second payment of the same amount the next day, from the checking file: tx-1 has its row, so it's asked.
        Assert.True(_database.AddPaymentAppMoney(Checking(day.AddDays(1))));

        // Bank sync then reads that second one, and again: it's the checking row's, asked once.
        Assert.False(_database.AddPaymentAppMoney(Teller("tx-2", day.AddDays(1))));
        Assert.False(_database.AddPaymentAppMoney(Teller("tx-2", day.AddDays(1))));
        Assert.False(_database.AddPaymentAppMoney(Teller("tx-1", day)));
        Assert.Equal(2, _database.GetWaitingRepayments().Count);
    }

    [Fact]
    public void Money_a_bank_row_showed_gets_a_same_money_key_the_other_device_makes_the_same_way()
    {
        var day = _today.AddDays(-3);
        string SameMoney(string key)
        {
            using var connection = _database.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "SELECT same_money FROM repayments WHERE message_id = $key";
            command.Parameters.AddWithValue("$key", key);
            return (string)command.ExecuteScalar()!;
        }

        // Bank sync here; a checking file on the phone gives bank|date|cents|1 for the same money, so they join.
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("teller|tx-1", "Tailspin Pay", 2000, null, day)));
        Assert.Equal($"{WaypointDatabase.SameMoneyPrefix}{day:O}|2000|1", SameMoney("teller|tx-1"));

        // A second payment of the same amount that day is the second one, and a different amount starts again at 1.
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("teller|tx-2", "Tailspin Pay", 2000, null, day)));
        Assert.Equal($"bank|{day:O}|2000|2", SameMoney("teller|tx-2"));
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("teller|tx-3", "Tailspin Pay", 2500, null, day)));
        Assert.Equal($"bank|{day:O}|2500|1", SameMoney("teller|tx-3"));

        // The app's own export has its own ID, which is the same on every device.
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment("app|t-1", "Sam Lee", 2000, null, day)));
        Assert.Equal("app|t-1", SameMoney("app|t-1"));

        // The same key again is the same money.
        Assert.False(_database.AddPaymentAppMoney(new PaymentAppRepayment("teller|tx-1", "Tailspin Pay", 2000, null, day)));
    }

    [Fact]
    public void A_typed_reply_keeps_the_purchases_it_found_and_asks_about_the_rest()
    {
        Spend("Corner Bakery", 1500);
        Add("m1", 4000);

        var reply = _database.MatchRepayment(null, "bakery and made up bookshop", _today);

        Assert.StartsWith("Marked $15.00 from Sam Lee repaid on Corner Bakery. Couldn't find a recent made up bookshop purchase, so $25.00 is left. Pick a purchase or say what the rest was.", reply.Text);
        Assert.Equal(1500, Repaid("Corner Bakery"));
        var waiting = Assert.Single(_database.GetWaitingRepayments());
        Assert.Equal(2500, waiting.LeftCents);

        // Nothing found at all leaves it as it was.
        Assert.StartsWith("Couldn't find a recent made up bookshop and made up florist purchase.", _database.MatchRepayment(null, "made up bookshop and made up florist", _today).Text);
        Assert.Equal(2500, Assert.Single(_database.GetWaitingRepayments()).LeftCents);
    }

    [Fact]
    public void Only_the_shares_of_the_answer_that_stayed_count()
    {
        var bakery = Spend("Corner Bakery", 3000);
        Add("m1", 3000);
        _database.SharePayment("app|m1", [(bakery, 1200)], PaymentAppAnswers.Income);

        // The other device's answer, which lost to this one when they synced, left its share behind.
        using (var connection = _database.Open())
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "INSERT INTO repayment_shares (repayment_key, item_id, cents, answer_id) VALUES ('app|m1', $item, 3000, 'made-up-other-answer')";
            command.Parameters.AddWithValue("$item", bakery);
            command.ExecuteNonQuery();
        }

        Assert.Equal(1200, Repaid("Corner Bakery"));
        Assert.Equal(1800, IncomeThisYear());
        Assert.Equal([new RepaymentShare(bakery, "Corner Bakery", 1200)], Answered("m1").Shares);

        // Changing the answer takes every share off, the other device's too.
        _database.ReopenRepayment("app|m1");
        Assert.Equal(0, Repaid("Corner Bakery"));
        using var check = _database.Open();
        using var count = check.CreateCommand();
        count.CommandText = "SELECT COUNT(*) FROM repayment_shares";
        Assert.Equal(0L, count.ExecuteScalar());
    }

    private const string TailspinExport = """
        Account Statement - (@made-up-user) ,,,,,,,
        ,ID,Datetime,Type,Status,Note,From,To,Amount (total)
        ,4012,2026-12-03T14:22:10,Payment,Complete,tacos,Alex Rivera,Made Up Me,+ $20.00
        ,4013,2026-12-04T09:05:00,Payment,Complete,rent share,Made Up Me,Sam Lee,- $15.00
        ,4014,2026-12-05T18:40:31,Payment,Pending,movie,Sam Lee,Made Up Me,+ $12.00
        ,,,,,,,,$1050.00
        ,4015,not a date,Payment,Complete,lunch,Sam Lee,Made Up Me,+ $9.00
        ,4016,2026-12-06T08:00:00,Payment,Complete,,Sam Lee,Made Up Me,"+ $1,005.50"
        """;

    private static BankProfiles TailspinColumns() => BankProfiles.Parse("""
        { "paymentApp": { "csvColumns": { "date": "Datetime", "amount": "Amount (total)" } } }
        """);

    [Fact]
    public void The_payment_apps_own_export_brings_only_money_that_came_in()
    {
        using var _ = BankProfiles.Use(TailspinColumns());

        Assert.True(PaymentAppImport.IsExport(TailspinExport));
        Assert.False(PaymentAppImport.IsExport("Date,Details,Amount,Balance\n11/02/2026,SHOP,-1.00,1.00\n"));
        var (money, unreadable) = PaymentAppImport.Read(TailspinExport);

        Assert.Equal(1, unreadable);
        Assert.Equal(
        [
            new PaymentAppRepayment("app|4012", "Alex Rivera", 2000, "tacos", new DateOnly(2026, 12, 3)),
            new PaymentAppRepayment("app|4016", "Sam Lee", 100550, null, new DateOnly(2026, 12, 6)),
        ],
        money);
    }

    [Fact]
    public void Importing_the_payment_apps_export_asks_about_each_payment_once()
    {
        using var _ = BankProfiles.Use(TailspinColumns());

        var first = _database.ImportStatement(TailspinExport);
        var again = _database.ImportStatement(TailspinExport);

        Assert.Equal((0, 0, 1, 2), (first.Added, first.Skipped, first.Unreadable, first.Questions));
        Assert.Equal((0, 2, 0), (again.Added, again.Skipped, again.Questions));
        Assert.Equal(["app|4012", "app|4016"], _database.GetWaitingRepayments().Select(money => money.MessageId));
        Assert.Empty(_database.GetSpending(new DateOnly(2026, 12, 1), new DateOnly(2026, 12, 31)));
        Assert.Equal(
            "2 payments from Tailspin Pay are waiting on Budget to say what they were. 1 row couldn't be read, so it was left out.",
            ImportReply.Describe([first], []));
    }

    [Fact]
    public void One_payment_can_pay_back_three_purchases()
    {
        var noodles = Spend("Lantern Noodle Bar", 2400, daysAgo: 3);
        var grocery = Spend("Juniper Grocery", 5600, "Fun", daysAgo: 2);
        var pizza = Spend("Cedar Pizza Co", 3100, daysAgo: 1);
        Add("m1", 6000, "dinners and groceries", payer: "Alex Rivera");

        var reply = _database.SharePayment("app|m1", [(noodles, 1500), (grocery, 3000), (pizza, 1500)], null);

        Assert.Equal("Marked $60.00 from Alex Rivera repaid on Lantern Noodle Bar, Juniper Grocery and Cedar Pizza Co", reply.Text);
        Assert.Equal((1500, 3000, 1500), (Repaid("Lantern Noodle Bar"), Repaid("Juniper Grocery"), Repaid("Cedar Pizza Co")));
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal(0, IncomeThisYear());
        var answered = Answered("m1");
        Assert.Equal([noodles, grocery, pizza], answered.Shares!.Select(share => share.ItemId).Order());
        Assert.Equal(0, answered.LeftCents);
    }

    [Fact]
    public void What_a_split_leaves_over_can_be_income()
    {
        var noodles = Spend("Lantern Noodle Bar", 2400);
        var pizza = Spend("Cedar Pizza Co", 3100);
        Add("m1", 6000, payer: "Alex Rivera");

        var reply = _database.SharePayment("app|m1", [(noodles, 2400), (pizza, 1100)], PaymentAppAnswers.Income);

        Assert.Equal("Marked $35.00 from Alex Rivera repaid on Lantern Noodle Bar and Cedar Pizza Co. The other $25.00 counts as income", reply.Text);
        Assert.Equal((2400, 1100), (Repaid("Lantern Noodle Bar"), Repaid("Cedar Pizza Co")));
        var income = Assert.Single(_database.GetOtherIncome(_today.Year));
        Assert.Equal(("Alex Rivera", 2500L), (income.Source, income.AmountCents));
        Assert.Empty(_database.GetWaitingRepayments());
    }

    [Fact]
    public void What_a_split_leaves_over_can_be_moved_money()
    {
        var grocery = Spend("Juniper Grocery", 5600);
        Add("m1", 6000, payer: "Alex Rivera");

        var reply = _database.SharePayment("app|m1", [(grocery, 5600)], PaymentAppAnswers.Moved);

        Assert.Equal("Marked $56.00 from Alex Rivera repaid on Juniper Grocery. The other $4.00 won't count in your budget", reply.Text);
        Assert.Equal(5600, Repaid("Juniper Grocery"));
        Assert.Equal(0, IncomeThisYear());
        Assert.Equal("$60.00 from Alex Rivera, " + _today.ToString("MMM d", System.Globalization.CultureInfo.InvariantCulture) + ": paid back Juniper Grocery, and $4.00 was my own money moved",
            PaymentAppAnswers.Answered(Answered("m1")));
    }

    [Fact]
    public void A_partly_paid_back_payment_asks_what_the_rest_was_until_its_said()
    {
        var pizza = Spend("Cedar Pizza Co", 3100);
        var noodles = Spend("Lantern Noodle Bar", 2400, daysAgo: 2);
        Add("m1", 6000, payer: "Alex Rivera");

        Assert.Equal("Marked $31.00 from Alex Rivera repaid on Cedar Pizza Co. $29.00 is left. What was the rest?", _database.MatchRepaymentTo("app|m1", pizza).Text);

        var waiting = Assert.Single(_database.GetWaitingRepayments());
        Assert.Equal((PaymentAppAnswers.PaidBack, 2900L), (waiting.Answer, waiting.LeftCents));
        Assert.True(waiting.IsWaiting);
        Assert.Equal("$31.00 of Alex Rivera's $60.00 paid back Cedar Pizza Co. $29.00 is left. What was the rest?", PaymentAppAnswers.Ask(waiting));
        Assert.Equal(["Lantern Noodle Bar"], _database.GetRepaymentCandidates(waiting).Select(candidate => candidate.Title));

        // Another pick adds to it, and the rest is then said.
        _database.MatchRepaymentTo("app|m1", noodles);
        Assert.Equal("Marked $55.00 from Alex Rivera repaid on Cedar Pizza Co and Lantern Noodle Bar. The other $5.00 counts as income", _database.CountRepaymentAsIncome("app|m1").Text);
        Assert.Equal(500, IncomeThisYear());
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal((3100, 2400), (Repaid("Cedar Pizza Co"), Repaid("Lantern Noodle Bar")));
    }

    [Fact]
    public void Typed_names_share_the_money_over_each_in_the_order_named()
    {
        Spend("Lantern Noodle Bar", 2400);
        Spend("Juniper Grocery", 5600, "Fun");
        Spend("Cedar Pizza Co", 3100);
        Add("m1", 6000, payer: "Alex Rivera");

        var reply = _database.MatchRepaymentNamed("app|m1", "lantern noodle and juniper grocery", _today);

        Assert.Equal("Marked $60.00 from Alex Rivera repaid on Lantern Noodle Bar and Juniper Grocery", reply.Text);
        Assert.Equal((2400, 3600, 0), (Repaid("Lantern Noodle Bar"), Repaid("Juniper Grocery"), Repaid("Cedar Pizza Co")));
        Assert.Empty(_database.GetWaitingRepayments());
    }

    [Fact]
    public void Changing_a_split_answer_puts_every_purchase_back()
    {
        var noodles = Spend("Lantern Noodle Bar", 2400);
        var grocery = Spend("Juniper Grocery", 5600, "Fun");
        var pizza = Spend("Cedar Pizza Co", 3100);
        Add("m1", 6000, payer: "Alex Rivera");
        _database.SharePayment("app|m1", [(noodles, 1500), (grocery, 3000), (pizza, 1000)], PaymentAppAnswers.Income);
        Assert.Equal(500, IncomeThisYear());

        Assert.Equal("Asking again about $60.00 from Alex Rivera", _database.ReopenRepayment("app|m1").Text);

        Assert.Equal((0, 0, 0), (Repaid("Lantern Noodle Bar"), Repaid("Juniper Grocery"), Repaid("Cedar Pizza Co")));
        Assert.Equal(0, IncomeThisYear());
        var waiting = Assert.Single(_database.GetWaitingRepayments());
        Assert.Equal((PaymentAppAnswers.Waiting, 6000L), (waiting.Answer, waiting.LeftCents));
        Assert.Empty(waiting.Shares ?? []);
    }

    [Fact]
    public void Shares_that_cant_be_kept_are_turned_down_and_change_nothing()
    {
        var noodles = Spend("Lantern Noodle Bar", 2400);
        var grocery = Spend("Juniper Grocery", 5600, "Fun");
        Add("m1", 6000, payer: "Alex Rivera");

        Assert.Equal(new OpReply("The shares come to more than $60.00. Make them add up to that or less.", true), _database.SharePayment("app|m1", [(noodles, 2400), (grocery, 4000)], null));
        Assert.Equal(new OpReply("That's more than is left to pay back on Lantern Noodle Bar ($24.00).", true), _database.SharePayment("app|m1", [(noodles, 3000)], PaymentAppAnswers.Income));
        Assert.Equal(new OpReply("Pick at least one purchase, with a share above $0.00.", true), _database.SharePayment("app|m1", [(noodles, 0)], PaymentAppAnswers.Income));
        Assert.Equal(new OpReply("Pick at least one purchase, with a share above $0.00.", true), _database.SharePayment("app|m1", [], PaymentAppAnswers.Income));
        Assert.Equal(new OpReply(PaymentAppAnswers.SayTheRest, true), _database.SharePayment("app|m1", [(noodles, 1000)], null));
        Assert.Equal("Couldn't find that purchase", _database.SharePayment("app|m1", [(999, 1000)], PaymentAppAnswers.Income).Text);
        Assert.Throws<ArgumentException>(() => _database.SharePayment("app|m1", [(noodles, 1000)], PaymentAppAnswers.PaidBack));

        Assert.Equal((0, 0), (Repaid("Lantern Noodle Bar"), Repaid("Juniper Grocery")));
        Assert.Equal(6000, Assert.Single(_database.GetWaitingRepayments()).LeftCents);

        _database.ClearRepaymentById("app|m1");
        Assert.Equal(PaymentAppAnswers.AlreadyAnswered, _database.SharePayment("app|m1", [(noodles, 1000)], PaymentAppAnswers.Income).Text);
    }

    [Fact]
    public void The_usual_split_fills_each_purchase_in_the_order_picked()
    {
        Assert.Equal([(1L, 2400L), (2L, 3600L)], PaymentAppAnswers.Split(6000, [(1, 2400), (2, 5600), (3, 3100)]));
        Assert.Equal([(3L, 1000L)], PaymentAppAnswers.Split(1000, [(1, 0), (2, -5), (3, 3100)]));
        Assert.Empty(PaymentAppAnswers.Split(0, [(1, 2400)]));
        Assert.Equal([(3L, 3100L), (1L, 2400L)], PaymentAppAnswers.Split(9000, [(3, 3100), (1, 2400)]));
    }

    [Fact]
    public void The_import_reply_says_how_many_payments_are_waiting()
    {
        Assert.Equal("1 payment from Tailspin Pay is waiting on Budget to say what it was.", ImportReply.Describe([new ImportResult(0, 0, Questions: 1)], []));
        Assert.Equal("3 payments from Tailspin Pay are waiting on Budget to say what they were.", ImportReply.Describe([new ImportResult(0, 0, Questions: 3)], []));
        Assert.Equal(
            "Added 2 purchases to Budget. 1 was already counted. 1 payment from Tailspin Pay is waiting on Budget to say what it was.",
            ImportReply.Describe([new ImportResult(2, 1, Questions: 1)], []));
        Assert.Equal(
            "Nothing new. That one was already counted. 2 payments from Tailspin Pay are waiting on Budget to say what they were.",
            ImportReply.Describe([new ImportResult(0, 1), new ImportResult(0, 0, Questions: 2)], []));
        Assert.Equal("There was nothing to add from that file.", ImportReply.Describe([new ImportResult(0, 0)], []));
    }
}
