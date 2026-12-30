using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

public sealed class PayScheduleTests : IDisposable
{
    private static readonly DateOnly Today = new(2026, 11, 2);
    private static readonly ScheduledItem Paycheck = new("Paycheck", 85000, [10, 25], true);
    private static readonly ScheduledItem Transfer = new("Savings transfer", -9500, [12, 28]);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
    private readonly WaypointDatabase _database;

    public PayScheduleTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private void SeedLive()
    {
        _database.AddScheduledItem(Paycheck);
        _database.AddScheduledItem(Transfer);
        _database.SaveBudgetAccount(new BudgetAccount("Northwind Bank checking", AccountKind.Checking, 50000, Today));
    }

    [Fact]
    public void Existing_schedule_rows_read_back_as_they_were()
    {
        SeedLive();

        var rows = _database.GetSchedule();
        Assert.Equal([10, 25], rows[0].Days);
        Assert.True(rows[0].EarlierOnWeekend);
        Assert.Equal(PayPattern.MonthDays, rows[0].Pattern);
        Assert.False(rows[1].EarlierOnWeekend);
    }

    [Fact]
    public void A_database_from_before_pay_schedules_upgrades_in_place()
    {
        var path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
        try
        {
            using (var connection = new Microsoft.Data.Sqlite.SqliteConnection($"Data Source={path}"))
            {
                connection.Open();
                using var command = connection.CreateCommand();
                command.CommandText = """
                    CREATE TABLE budget_schedule (id INTEGER PRIMARY KEY, label TEXT NOT NULL, amount_cents INTEGER NOT NULL, days TEXT NOT NULL, earlier_on_weekend INTEGER NOT NULL DEFAULT 0);
                    INSERT INTO budget_schedule (label, amount_cents, days, earlier_on_weekend) VALUES ('Paycheck', 85000, '10,25', 1), ('Savings transfer', -9500, '12,28', 0);
                    CREATE TABLE wait_list (id INTEGER PRIMARY KEY, description TEXT NOT NULL, price_cents INTEGER NOT NULL, added_at TEXT NOT NULL, decision TEXT);
                    INSERT INTO wait_list (description, price_cents, added_at) VALUES ('Keyboard', 6000, '2026-11-01T12:00:00');
                    """;
                command.ExecuteNonQuery();
            }

            var upgraded = new WaypointDatabase(path);
            var rows = upgraded.GetSchedule();

            Assert.Equal(2, rows.Count);
            Assert.Equal(PayPattern.MonthDays, rows[0].Pattern);
            Assert.Equal([10, 25], rows[0].Days);
            Assert.Equal(new DateOnly(2026, 11, 10), BudgetMath.NextOccurrence(rows[0], Today));
            Assert.Equal(48, upgraded.GetWaitList().Single().Hours);
        }
        finally
        {
            Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
            File.Delete(path);
        }
    }

    [Fact]
    public void Live_schedule_forecast_is_unchanged_on_non_holiday_dates()
    {
        // A Monday, so the window holds two paydays moved for a weekend.
        // Worked out by hand: Jan 9 (the 10th is a Saturday), Jan 12, Jan 23 (the 25th is a Sunday), Jan 28, Feb 10.
        var start = new DateOnly(2026, 1, 5);
        var flows = BudgetMath.Flows(start, 36, [Paycheck, Transfer], []);

        Assert.Equal(
            [
                (new DateOnly(2026, 1, 9), 85000L),
                (new DateOnly(2026, 1, 12), -9500L),
                (new DateOnly(2026, 1, 23), 85000L),
                (new DateOnly(2026, 1, 28), -9500L),
                (new DateOnly(2026, 2, 10), 85000L),
            ],
            flows.Select(flow => (flow.Date, flow.Cents)));

        var forecast = BudgetMath.Forecast(50000, start, 35, [Paycheck, Transfer], []);
        Assert.Equal(50000, forecast.LowestCents);
        Assert.Equal(50000 + (85000 * 2) - (9500 * 2), forecast.EndCents);
    }

    [Theory]
    [InlineData(2026, 11, 11, "2026-11-10")] // Veterans Day, a Wednesday.
    [InlineData(2026, 12, 25, "2026-12-24")] // Christmas, a Friday.
    [InlineData(2027, 9, 6, "2027-09-03")] // Labor Day, a Monday, so back over the weekend.
    [InlineData(2027, 7, 5, "2027-07-02")] // July 4 is a Sunday, observed Monday.
    public void Paydays_move_earlier_for_bank_holidays(int year, int month, int day, string expected)
    {
        var item = new ScheduledItem("Paycheck", 100, [day], true);
        var nominal = new DateOnly(year, month, day);

        Assert.True(BankHolidays.IsHoliday(nominal));
        Assert.True(BudgetMath.Falls(item, DateOnly.Parse(expected)));
        Assert.False(BudgetMath.Falls(item, nominal));
    }

    [Fact]
    public void Items_that_do_not_move_ignore_holidays()
    {
        Assert.True(BudgetMath.Falls(new ScheduledItem("Rent", -100, [11]), new DateOnly(2026, 11, 11)));
    }

    [Fact]
    public void Biweekly_and_weekly_land_on_their_cycle_and_before_it()
    {
        var biweekly = new ScheduledItem("Paycheck", 85000, [], true, PayPattern.Biweekly, new DateOnly(2026, 11, 5));
        var dates = BudgetMath.Flows(Today, 40, [biweekly], []).Select(flow => flow.Date).ToList();
        Assert.Equal([new DateOnly(2026, 11, 5), new DateOnly(2026, 11, 19), new DateOnly(2026, 12, 3)], dates);

        // Christmas 2026 is a Friday, so that week's pay lands Thursday.
        var weekly = new ScheduledItem("Paycheck", 30000, [], true, PayPattern.Weekly, new DateOnly(2026, 11, 27));
        Assert.True(BudgetMath.Falls(weekly, new DateOnly(2026, 12, 24)));
        Assert.False(BudgetMath.Falls(weekly, new DateOnly(2026, 12, 25)));
    }

    [Fact]
    public void Typing_a_new_schedule_replaces_the_paycheck_rather_than_adding_one()
    {
        SeedLive();

        var reply = _database.SetPaySchedule("biweekly", [], 85000, new DateTime(2026, 11, 12));

        var income = _database.GetSchedule().Where(item => item.AmountCents > 0).ToList();
        Assert.Equal(85000, Assert.Single(income).AmountCents);
        Assert.Equal(PayPattern.Biweekly, income[0].Pattern);
        Assert.Equal(new DateOnly(2026, 11, 12), income[0].Anchor);
        Assert.Empty(income[0].Days);
        Assert.Contains("every other week", reply.Text);
        Assert.Equal(2, _database.GetSchedule().Count);
    }

    [Fact]
    public void A_new_schedule_whose_pay_dates_cant_be_cleared_keeps_the_old_paycheck()
    {
        SeedLive();
        var pay = _database.GetSchedule()[0];
        Run($"INSERT INTO pay_calendar (schedule_id, pay_on) VALUES ({pay.Id}, '2026-11-14')");
        Run("CREATE TRIGGER fail_partway BEFORE DELETE ON pay_calendar BEGIN SELECT RAISE(ABORT, 'made to fail partway'); END");

        Assert.ThrowsAny<Microsoft.Data.Sqlite.SqliteException>(() => _database.SetPaySchedule("biweekly", [], 90000, new DateTime(2026, 11, 12)));

        var kept = _database.GetSchedule()[0];
        Assert.Equal(85000, kept.AmountCents);
        Assert.Equal(PayPattern.MonthDays, kept.Pattern);
        Assert.Equal([10, 25], kept.Days);
    }

    private void Run(string sql)
    {
        using var connection = _database.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    private ScheduledItem SaveFormUnchanged(DateOnly today, long cents)
    {
        var form = _database.GetPayScheduleForm(today)!;
        _database.SetPaySchedule(form.Pattern, [], cents, form.Next!.Value.ToDateTime(TimeOnly.MinValue));
        return _database.GetSchedule().Single(item => item.AmountCents > 0);
    }

    [Theory]
    [InlineData(PayPattern.Biweekly, "2027-01-08")]
    [InlineData(PayPattern.Weekly, "2026-12-31")]
    public void Saving_the_pay_form_with_only_a_new_amount_keeps_paydays_on_their_weekday(PayPattern pattern, string after)
    {
        // Fridays from Dec 11. Christmas is a Friday, so the form shows Thursday Dec 24 as the next payday.
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [], true, pattern, new DateOnly(2026, 12, 11)));
        var today = new DateOnly(2026, 12, 20);
        Assert.Equal(new DateOnly(2026, 12, 24), _database.GetPayScheduleForm(today)!.Next);

        var pay = SaveFormUnchanged(today, 90000);

        Assert.Equal(90000, pay.AmountCents);
        Assert.Equal(DayOfWeek.Friday, pay.Anchor!.Value.DayOfWeek);
        Assert.Equal(new DateOnly(2026, 12, 24), BudgetMath.NextOccurrence(pay, today));
        // The one after is a Friday again, except that New Year's Day moves a weekly one to Thursday Dec 31.
        Assert.Equal(DateOnly.Parse(after), BudgetMath.NextOccurrence(pay, new DateOnly(2026, 12, 26)));
    }

    [Fact]
    public void Saving_the_pay_form_in_a_short_month_keeps_the_31st()
    {
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [31], true));
        var today = new DateOnly(2028, 2, 10);
        Assert.Equal(new DateOnly(2028, 2, 29), _database.GetPayScheduleForm(today)!.Next);

        var pay = SaveFormUnchanged(today, 90000);

        Assert.Equal([31], pay.Days);
        Assert.Equal(new DateOnly(2028, 3, 31), BudgetMath.NextOccurrence(pay, new DateOnly(2028, 3, 1)));
    }

    [Fact]
    public void A_payday_the_person_changed_becomes_the_new_schedule()
    {
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [], true, PayPattern.Biweekly, new DateOnly(2026, 12, 11)));

        // Moved to Wednesdays, and a monthly one moved from the 31st to the 28th.
        _database.SetPaySchedule("biweekly", [], null, new DateTime(2026, 12, 23));
        Assert.Equal(new DateOnly(2026, 12, 23), _database.GetSchedule().Single().Anchor);

        _database.SetPaySchedule("monthly", [], null, new DateTime(2027, 1, 31));
        _database.SetPaySchedule("monthly", [], null, new DateTime(2027, 2, 27));
        Assert.Equal([27], _database.GetSchedule().Single().Days);
    }

    [Fact]
    public void Changing_the_amount_keeps_the_schedule()
    {
        SeedLive();

        _database.SetPayAmount(70000);

        var pay = _database.GetSchedule()[0];
        Assert.Equal(70000, pay.AmountCents);
        Assert.Equal([10, 25], pay.Days);
    }

    [Theory]
    [InlineData(null, "How often")]
    [InlineData("biweekly", "next payday")]
    [InlineData("twice_monthly", "two days")]
    [InlineData("monthly", "day of the month")]
    public void Vague_schedules_ask_one_question_and_change_nothing(string? pattern, string question)
    {
        SeedLive();

        var reply = _database.SetPaySchedule(pattern, [], 85000, null);

        Assert.True(reply.IsAnswer);
        Assert.Contains(question, reply.Text);
        Assert.Equal(85000, _database.GetSchedule()[0].AmountCents);
    }

    [Fact]
    public void One_off_deposits_land_once_and_then_stop()
    {
        var day = new DateOnly(2026, 11, 14);
        _database.AddExpectedDeposit("Refund", 5000, day.ToDateTime(TimeOnly.MinValue));
        var item = _database.GetSchedule().Single();

        Assert.Equal(day, BudgetMath.NextOccurrence(item, Today));
        Assert.Null(BudgetMath.NextOccurrence(item, day.AddDays(1)));
    }

    private static CheckingRow Deposit(DateOnly date, long cents, string text = "ACME PAYROLL DIR DEP") =>
        new(date, text, cents, CheckingKind.Other);

    [Fact]
    public void A_real_deposit_confirms_the_paycheck_and_is_not_counted_twice()
    {
        SeedLive();
        var early = new DateOnly(2026, 11, 9);

        _database.ImportChecking([Deposit(early, 85000)]);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal(new DateOnly(2026, 11, 10), deposit.DueOn);
        Assert.False(deposit.Typed);

        var flows = BudgetMath.Flows(Today, 10, _database.GetSchedule(), [], _database.GetPayDeposits());
        Assert.DoesNotContain(flows, flow => flow.Cents > 0);
    }

    [Fact]
    public void Importing_the_same_export_twice_changes_nothing()
    {
        SeedLive();
        var rows = new[] { Deposit(new DateOnly(2026, 11, 10), 85000) };

        _database.ImportChecking(rows);
        var balance = _database.GetCurrentAccounts(new DateOnly(2026, 11, 12)).Single(account => account.Kind == AccountKind.Checking).BalanceCents;
        _database.ImportChecking(rows);

        Assert.Single(_database.GetPayDeposits());
        Assert.Equal(balance, _database.GetCurrentAccounts(new DateOnly(2026, 11, 12)).Single(account => account.Kind == AccountKind.Checking).BalanceCents);
    }

    [Theory]
    [InlineData("SAVINGS TRANSFER IN NORTHWIND 1234", 85000)]
    [InlineData("ACME PAYROLL DIR DEP", 20000)]
    [InlineData("MADE UP INSURANCE REFUND", 42400)]
    [InlineData("ONLINE TRANSFER FROM SAVINGS", 64000)]
    [InlineData("ACME PAYROLL DIR DEP", 170100)]
    public void Transfers_and_odd_amounts_do_not_confirm_a_paycheck(string text, long cents)
    {
        SeedLive();

        _database.ImportChecking([Deposit(new DateOnly(2026, 11, 10), cents, text)]);

        Assert.Empty(_database.GetPayDeposits());
    }

    [Fact]
    public void A_paycheck_that_lands_early_and_short_is_that_paycheck_and_not_counted_twice()
    {
        SeedLive();
        var early = new DateOnly(2026, 11, 9);

        // $640.00 the day before an $850.00 payday: over the 20% a close match allows, and still most of a paycheck.
        _database.ImportChecking([Deposit(early, 64000)]);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((new DateOnly(2026, 11, 10), early, 64000L, false), (deposit.DueOn, deposit.ReceivedOn, deposit.Cents, deposit.Typed));
        Assert.DoesNotContain(BudgetMath.Flows(early, 10, _database.GetSchedule(), [], _database.GetPayDeposits()), flow => flow.Cents > 0);
        Assert.Equal(114000, CheckingOn(early));
        Assert.Equal(new DateOnly(2026, 11, 25), BudgetMath.UntilPayday(CheckingOn(early), early, _database.GetSchedule(), [], _database.GetPayDeposits()).Payday?.Date);
    }

    [Theory]
    [InlineData(42500, true)]
    [InlineData(170000, true)]
    [InlineData(42499, false)]
    [InlineData(170001, false)]
    public void A_deposit_is_plausibly_the_paycheck_from_half_of_it_to_double(long cents, bool plausible)
    {
        var payday = new DateOnly(2026, 11, 10);

        Assert.Equal(plausible ? payday : null, BudgetMath.ExpectedAbout(Paycheck, payday.AddDays(-3), cents));
        Assert.Null(BudgetMath.ExpectedAbout(Paycheck, payday.AddDays(-4), 85000));
        Assert.Null(BudgetMath.ExpectedAbout(Transfer, new DateOnly(2026, 11, 12), 9500));
    }

    [Fact]
    public void A_close_deposit_takes_the_payday_back_from_one_that_only_might_have_been_pay()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);

        // $500.00 two days early could be a short paycheck, so it's taken as one: the forecast is never too high.
        _database.ImportChecking([Deposit(payday.AddDays(-2), 50000, "MADE UP REFUND")]);
        Assert.Equal(50000, Assert.Single(_database.GetPayDeposits()).Cents);

        // Then the real one comes. It's the paycheck, the first was other money, and both are in checking once.
        var rows = new[] { Deposit(payday.AddDays(-2), 50000, "MADE UP REFUND"), Deposit(payday, 85000) };
        _database.ImportChecking(rows);
        _database.ImportChecking(rows);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((payday, payday, 85000L), (deposit.DueOn, deposit.ReceivedOn, deposit.Cents));
        Assert.Equal(185000, CheckingOn(payday.AddDays(4)));

        // Another one that's only plausible doesn't take it back.
        _database.ImportChecking([Deposit(payday.AddDays(1), 60000, "MADE UP REFUND")]);
        Assert.Equal(85000, Assert.Single(_database.GetPayDeposits()).Cents);
    }

    [Fact]
    public void Bank_sync_reading_the_same_days_again_keeps_the_paycheck_it_settled_on()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        var refund = Deposit(payday.AddDays(-2), 50000, "MADE UP REFUND");

        _database.ConfirmBankDeposits([refund]);
        Assert.Equal(50000, Assert.Single(_database.GetPayDeposits()).Cents);

        // Each sync reads the last days again. The refund, no longer the paycheck, doesn't take the payday back.
        for (var sync = 0; sync < 3; sync++)
        {
            _database.ConfirmBankDeposits([refund, Deposit(payday, 85000)]);

            var deposit = Assert.Single(_database.GetPayDeposits());
            Assert.Equal((payday, payday, 85000L), (deposit.DueOn, deposit.ReceivedOn, deposit.Cents));
        }
    }

    [Fact]
    public void In_one_file_the_close_deposit_is_the_paycheck_whichever_comes_first()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);

        _database.ImportChecking([Deposit(payday.AddDays(-1), 50000, "MADE UP REFUND"), Deposit(payday, 85000), Deposit(payday.AddDays(1), 60000, "MADE UP REFUND")]);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((payday, 85000L), (deposit.ReceivedOn, deposit.Cents));
    }

    [Fact]
    public void Of_two_deposits_that_might_be_pay_the_one_nearest_the_amount_is_the_paycheck()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);

        _database.ImportChecking([Deposit(payday.AddDays(-1), 45000, "MADE UP REFUND"), Deposit(payday, 64000)]);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((payday, 64000L), (deposit.ReceivedOn, deposit.Cents));
    }

    [Fact]
    public void A_typed_paycheck_and_a_real_one_under_half_of_it_count_once()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        _database.ConfirmPayTyped(85000, payday);
        Assert.Equal(135000, CheckingOn(payday.AddDays(2)));

        _database.ImportChecking([Deposit(payday, 42000)]);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((false, 42000L), (deposit.Typed, deposit.Cents));
        Assert.Equal(92000, CheckingOn(payday.AddDays(2)));
    }

    [Theory]
    [InlineData(21250, false)]
    [InlineData(21249, true)]
    public void A_real_deposit_under_a_quarter_of_a_typed_paycheck_leaves_it(long cents, bool typed)
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        _database.ConfirmPayTyped(85000, payday);

        _database.ImportChecking([Deposit(payday, cents)]);

        Assert.Equal(typed, Assert.Single(_database.GetPayDeposits()).Typed);
        Assert.Equal(50000 + cents + (typed ? 85000 : 0), CheckingOn(payday.AddDays(2)));
    }

    [Fact]
    public void A_typed_paycheck_is_replaced_by_the_real_deposit_without_counting_twice()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        var after = payday.AddDays(2);

        _database.ConfirmPayTyped(85000, payday);
        Assert.True(Assert.Single(_database.GetPayDeposits()).Typed);
        Assert.Equal(135000, _database.GetCurrentAccounts(after).Single(account => account.Kind == AccountKind.Checking).BalanceCents);

        _database.ImportChecking([Deposit(payday, 85000)]);

        Assert.False(Assert.Single(_database.GetPayDeposits()).Typed);
        Assert.Equal(135000, _database.GetCurrentAccounts(after).Single(account => account.Kind == AccountKind.Checking).BalanceCents);
    }

    private long CheckingOn(DateOnly day) => _database.GetCurrentAccounts(day).Single(account => account.Kind == AccountKind.Checking).BalanceCents;

    [Fact]
    public void A_paycheck_typed_before_payday_and_deposited_after_it_counts_once()
    {
        // Typed two days before the 10th, deposited two days after: each within three days of payday, four apart.
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        _database.ConfirmPayTyped(85000, payday.AddDays(-2));
        Assert.Equal(135000, CheckingOn(payday.AddDays(4)));

        _database.ImportChecking([Deposit(payday.AddDays(2), 85000)]);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((false, 85000L, payday.AddDays(2)), (deposit.Typed, deposit.Cents, deposit.ReceivedOn));
        Assert.Equal(135000, CheckingOn(payday.AddDays(4)));
    }

    [Fact]
    public void A_second_real_deposit_near_payday_takes_nothing_away()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        _database.ConfirmPayTyped(85000, payday.AddDays(-2));
        _database.ImportChecking([Deposit(payday.AddDays(-1), 85000)]);
        Assert.Equal(135000, CheckingOn(payday.AddDays(4)));

        // The same amount again two days after payday is other money: the payday keeps its deposit, and both count.
        _database.ImportChecking([Deposit(payday.AddDays(2), 85000)]);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((false, payday.AddDays(-1)), (deposit.Typed, deposit.ReceivedOn));
        Assert.Equal(220000, CheckingOn(payday.AddDays(4)));
    }

    [Fact]
    public void Money_received_under_a_name_doesnt_hide_a_bill_with_the_same_name()
    {
        // A $500.00 deposit expected as "Rent" came in early, and a $1,000.00 bill called Rent is due the same day.
        var due = new DateOnly(2026, 11, 4);
        var bill = new ScheduledItem("Rent", -100000, [4]);
        var received = new[] { new PayDeposit("Rent", due, Today.AddDays(1), 50000, false) };

        var flow = Assert.Single(BudgetMath.Flows(Today, 3, [bill], [], received));

        Assert.Equal((due, -100000L), (flow.Date, flow.Cents));
        Assert.Equal(due, BudgetMath.NextOccurrence(bill, Today, received));
    }

    [Fact]
    public void Another_deposit_the_day_before_is_not_taken_as_the_typed_paycheck()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        _database.ConfirmPayTyped(85000, payday);

        _database.ImportChecking([Deposit(payday.AddDays(-1), 50000, "MADE UP REFUND"), Deposit(payday, 85000)]);

        var deposit = Assert.Single(_database.GetPayDeposits());
        Assert.Equal((false, 85000L, payday), (deposit.Typed, deposit.Cents, deposit.ReceivedOn));
    }

    [Fact]
    public void Typed_pay_with_nothing_expected_asks_instead_of_guessing()
    {
        SeedLive();

        var reply = _database.ConfirmPayTyped(85000, new DateOnly(2026, 11, 14));

        Assert.True(reply.IsAnswer);
        Assert.Empty(_database.GetPayDeposits());
    }

    [Fact]
    public void Report_keeps_expected_and_confirmed_apart()
    {
        SeedLive();
        _database.ImportChecking([Deposit(new DateOnly(2026, 10, 22), 85000)]);

        var section = _database.GetBudgetReport(Today).Single(report => report.Title == "UNTIL PAYDAY");

        Assert.Contains(section.Rows, row => row.Label == "Paycheck, expected Nov 10");
        Assert.Contains(section.Rows, row => row.Label == "Last paycheck, confirmed Oct 22");
        Assert.Contains(_database.GetBudgetReport(Today).Single(report => report.Title == "COMING UP").Rows, row => row.Label == "Paycheck, expected Nov 10");
    }

    [Fact]
    public void Until_payday_lists_bills_before_the_deposit_and_its_low_point()
    {
        var cards = new[] { new BudgetAccount("Contoso Card", AccountKind.Card, 20000, Today, AutopayDay: 4) };

        var outlook = BudgetMath.UntilPayday(50000, Today, [Paycheck, Transfer], cards);

        Assert.Equal(new DateOnly(2026, 11, 10), outlook.Payday!.Date);
        Assert.Equal(30000, outlook.LowestCents);
        Assert.Equal(new DateOnly(2026, 11, 4), outlook.LowestOn);
        Assert.Equal("Contoso Card autopay", Assert.Single(outlook.Bills).Label);
    }

    private AffordRequest Request(long price, long checking = 50000, string? card = null, IReadOnlyList<BudgetAccount>? cards = null, DateOnly? seen = null, long? safe = null, BudgetAccount? cushion = null) => new(
        price,
        Today,
        new BudgetAccount("Northwind Bank checking", AccountKind.Checking, checking, Today),
        seen ?? Today,
        [Paycheck, Transfer],
        cards ?? [],
        CardName: card,
        Cushion: cushion,
        SafeToSpendCents: safe);

    [Fact]
    public void Afford_shows_the_consequence_and_what_it_assumes()
    {
        var answer = AffordCheck.Check(Request(6500));

        Assert.Equal(43500, answer.LowestCents);
        Assert.False(answer.UnderFloor);
        Assert.Contains("checking would be about $435.00 before payday on Nov 10", answer.Text);
        Assert.Contains("Paycheck $850.00 expected Nov 10", answer.Text);
        Assert.DoesNotContain("under your", answer.Text);
    }

    [Fact]
    public void Afford_says_when_it_goes_under_the_checking_minimum_or_the_cushion_is_short()
    {
        var cushion = new BudgetAccount("Cushion fund", AccountKind.Cushion, 40000, Today);
        var answer = AffordCheck.Check(Request(40000, cushion: cushion, safe: 2000));

        Assert.True(answer.UnderFloor);
        Assert.Contains("$50.00 under your $150.00 checking minimum", answer.Text);
        Assert.Contains("cushion is $100.00 short of $500.00", answer.Text);
        Assert.DoesNotContain("floor", answer.Text);
        Assert.DoesNotContain("checking cushion", answer.Text);
        Assert.Contains("today's $20.00 safe to spend", answer.Text);
    }

    [Fact]
    public void Afford_leads_with_yes_or_no_then_short_facts_then_what_it_assumes()
    {
        var yes = AffordCheck.Check(Request(6500)).Text.Split('\n');
        Assert.Equal("Yes. Checking stays above your $150.00 checking minimum.", yes[0]);
        Assert.StartsWith("• If you buy it", yes[1]);
        Assert.Equal("", yes[^2]);
        Assert.StartsWith("That assumes these happen", yes[^1]);

        var tight = AffordCheck.Check(Request(6500, safe: 2000)).Text;
        Assert.StartsWith("Yes, but it's tight. It's more than today's $20.00 safe to spend.\n", tight);

        var no = AffordCheck.Check(Request(40000, safe: 2000)).Text;
        Assert.StartsWith("No, not comfortably. Checking would go $50.00 under your $150.00 checking minimum.\n", no);
        Assert.Single(System.Text.RegularExpressions.Regex.Matches(no, "safe to spend"));
    }

    [Fact]
    public void Afford_flags_stale_balances_and_missing_ones()
    {
        Assert.Contains("last confirmed Oct 20", AffordCheck.Check(Request(100, seen: new DateOnly(2026, 10, 20))).Text);

        var answer = AffordCheck.Check(Request(100) with { Checking = null });
        Assert.Null(answer.LowestCents);
        Assert.Contains("checking balance", answer.Text);
    }

    [Fact]
    public void Card_purchases_reach_checking_at_the_autopay()
    {
        var card = new BudgetAccount("Contoso Card", AccountKind.Card, 10000, Today, CloseDay: 25, AutopayDay: 4);

        // The Nov 25 close comes after the Nov 4 autopay, so this waits for the next statement.
        Assert.Contains("next statement", AffordCheck.Check(Request(6500, card: "contoso card", cards: [card])).Text);

        var late = card with { CloseDay = 3 };
        var answer = AffordCheck.Check(Request(6500, card: "contoso card", cards: [late]));
        Assert.Contains("comes out with the Nov 4 autopay", answer.Text);
        Assert.Equal(50000 - 10000 - 6500, answer.LowestCents);
    }

    [Fact]
    public void A_card_purchase_says_what_it_does_to_that_cards_share_before_it_closes()
    {
        var card = new BudgetAccount("Contoso Card", AccountKind.Card, 70000, Today, 250000, CloseDay: 15, AutopayDay: 4);

        var high = AffordCheck.Check(Request(10000, card: "contoso card", cards: [card])).Text;
        Assert.Contains("• On Contoso Card that's 32% of its limit when it closes Nov 15, up from 28%. Paying $50.00 before then keeps it at 30%.", high);

        var low = AffordCheck.Check(Request(2000, card: "contoso card", cards: [card])).Text;
        Assert.Contains("• On Contoso Card that's 29% of its limit when it closes Nov 15, up from 28%.\n", low);

        Assert.DoesNotContain("of its limit", AffordCheck.Check(Request(2000)).Text);
        Assert.DoesNotContain("of its limit", AffordCheck.Check(Request(2000, card: "contoso card", cards: [card with { LimitCents = null }])).Text);
    }

    [Fact]
    public void Afford_never_gives_investing_debt_or_credit_advice()
    {
        var text = AffordCheck.Check(Request(40000)).Text.ToLowerInvariant();

        Assert.DoesNotContain("invest", text);
        Assert.DoesNotContain("debt", text);
        Assert.DoesNotContain("credit", text);
    }

    [Fact]
    public void Wait_time_can_be_chosen_per_item_or_by_default()
    {
        _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.AddWait, "Keyboard", 6000, null, 24, "mine is broken"), Today);
        Assert.Equal(24, _database.GetWaitList().Single().Hours);
        Assert.Equal("mine is broken", _database.GetWaitList().Single().Reason);

        _database.SetDefaultWaitHours("72");
        Assert.Equal("Mouse is on the wait list for 72 hours", _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.AddWait, "Mouse", 3500, null), Today));
    }

    [Fact]
    public void A_wait_is_a_year_at_most_and_a_longer_one_already_saved_can_still_be_read()
    {
        var added = new DateTime(2026, 11, 2, 12, 0, 0);
        _database.AddWaitItem("Keyboard", 6000, added, 999_999_999);
        Assert.Equal(added.AddHours(8760), _database.GetWaitList().Single().ReadyAt);

        Assert.Equal("It can wait up to 8760 hours, which is a year.", _database.SetDefaultWaitHours("999999999").Text);
        Assert.Equal(48, _database.GetDefaultWaitHours());
        Assert.Equal("Mouse is on the wait list for 8760 hours", _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.AddWait, "Mouse", 3500, null, 999_999_999), Today));
    }

    [Fact]
    public void A_wait_checks_in_once_when_it_ends()
    {
        var added = new DateTime(2026, 11, 2, 12, 0, 0);
        _database.AddWaitItem("Keyboard", 6000, added, 24);

        Assert.Empty(_database.TakeWaitCheckIns(added.AddHours(23)));
        Assert.Equal("Keyboard", Assert.Single(_database.TakeWaitCheckIns(added.AddHours(25))).Description);
        Assert.Empty(_database.TakeWaitCheckIns(added.AddHours(26)));
        Assert.Single(_database.GetWaitList());
    }

    [Fact]
    public void A_parked_purchase_imported_later_is_settled_not_duplicated()
    {
        var added = new DateTime(2026, 11, 2, 12, 0, 0);
        _database.AddWaitItem("Sony headphones", 8000, added);

        var rows = new[] { new ImportedTransaction(new DateOnly(2026, 11, 5), "SONY STORE 1234", 8600) };
        var first = _database.ImportTransactions("Contoso Card", rows);
        var second = _database.ImportTransactions("Contoso Card", rows);

        Assert.Equal(new ImportResult(1, 0, 1), first);
        Assert.Equal(new ImportResult(0, 1), second);
        Assert.Empty(_database.GetWaitList());
        Assert.Single(_database.GetSpending(new DateOnly(2026, 11, 1), new DateOnly(2026, 11, 30)));
    }

    [Theory]
    [InlineData("MEGAMART 1234", 8000, "2026-11-05")] // No word in common.
    [InlineData("SONY STORE", 12000, "2026-11-05")] // Far off the price.
    [InlineData("SONY STORE", 8000, "2026-10-30")] // Before it was parked.
    [InlineData("SONY STORE", 8000, "2027-01-05")] // Long after.
    public void Unsure_matches_leave_the_wait_list_alone(string merchant, long cents, string date)
    {
        _database.AddWaitItem("Sony headphones", 8000, new DateTime(2026, 11, 2, 12, 0, 0));

        var result = _database.ImportTransactions("Contoso Card", [new ImportedTransaction(DateOnly.Parse(date), merchant, cents)]);

        Assert.Equal(0, result.WaitsResolved);
        Assert.Single(_database.GetWaitList());
    }

    [Fact]
    public void Two_parked_purchases_that_both_fit_are_left_alone()
    {
        var added = new DateTime(2026, 11, 2, 12, 0, 0);
        _database.AddWaitItem("Sony headphones", 8000, added);
        _database.AddWaitItem("Sony speaker", 8000, added);

        var result = _database.ImportTransactions("Contoso Card", [new ImportedTransaction(new DateOnly(2026, 11, 5), "SONY STORE", 8000)]);

        Assert.Equal(0, result.WaitsResolved);
        Assert.Equal(2, _database.GetWaitList().Count);
    }

    [Fact]
    public void A_typed_purchase_of_a_parked_item_is_not_imported_again()
    {
        var added = new DateTime(2026, 11, 2, 12, 0, 0);
        _database.AddWaitItem("Sony headphones", 8000, added);
        var capture = _database.AddCapture("bought the headphones");
        _database.CompleteCapture(capture, [new SortedItem(ItemKind.Expense, "Sony headphones", new DateOnly(2026, 11, 5), 8000)]);
        _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.ResolveWait, "headphones", null, "bought"), Today);

        var result = _database.ImportTransactions("Contoso Card", [new ImportedTransaction(new DateOnly(2026, 11, 5), "SONY STORE", 8000)]);

        Assert.Equal(0, result.Added);
        Assert.Single(_database.GetSpending(new DateOnly(2026, 11, 1), new DateOnly(2026, 11, 30)));
    }

    [Fact]
    public void Waiting_purchases_can_be_found()
    {
        _database.AddWaitItem("Sony headphones", 8000, DateTime.Now);

        Assert.Contains(_database.SearchEverything(new SearchQuery("headphones", null, null, null), DateTime.Now), doc => doc.Text == "Sony headphones");
    }

    private static SpendingRow Row(DateOnly date, long cents, TimeOnly? at = null, string category = "Food", string source = SpendingRow.TypedSource) =>
        new(date, "Cafe", cents, category, false, 0, source, at);

    [Fact]
    public void Patterns_use_only_the_times_that_exist()
    {
        var rows = new[]
        {
            Row(Today, 2000, new TimeOnly(23, 10)),
            Row(Today, 2000, new TimeOnly(1, 15)),
            Row(Today, 2000, new TimeOnly(22, 30)),
            Row(Today, 2000, new TimeOnly(12, 0)),
            Row(Today, 9000, null, source: "Contoso Card"),
        };

        var lines = BudgetCoach.Patterns(Today, [], rows);

        Assert.Contains(lines, line => line.StartsWith("3 of your 4 typed purchases"));
        Assert.Contains(lines, line => line.Contains("only carry dates"));
    }

    [Fact]
    public void Patterns_note_small_purchases_and_overages_without_judging()
    {
        var rows = Enumerable.Range(0, 8).Select(_ => Row(Today, 600)).ToList();

        var lines = BudgetCoach.Patterns(Today, [new BudgetCategory("Food", 1000)], rows);

        Assert.Contains(lines, line => line.StartsWith("8 purchases under $10.00") && line.Contains("$48.00"));
        Assert.Contains(lines, line => line == "Food is at $48.00 of $10.00 this month.");
        Assert.DoesNotContain(lines, line => line.Contains("too", StringComparison.OrdinalIgnoreCase) || line.Contains("should", StringComparison.OrdinalIgnoreCase));
    }

    [Fact]
    public void Patterns_are_quiet_when_nothing_stands_out()
    {
        Assert.Contains("Nothing stands out", BudgetCoach.Patterns(Today, [], [])[0]);
    }

    [Fact]
    public void Typed_purchases_carry_their_time_and_imports_do_not()
    {
        var capture = _database.AddCapture("spent $20 at cafe", new DateTimeOffset(new DateTime(2026, 11, 2, 23, 30, 0)));
        _database.CompleteCapture(capture, [new SortedItem(ItemKind.Expense, "Cafe", new DateOnly(2026, 11, 2), 2000)]);
        _database.ImportTransactions("Contoso Card", [new ImportedTransaction(new DateOnly(2026, 11, 2), "SHOP", 3000)]);

        var rows = _database.GetSpending(Today, Today);

        Assert.Equal(new TimeOnly(23, 30), rows.Single(row => row.Title == "Cafe").At);
        Assert.Null(rows.Single(row => row.Title == "SHOP").At);
    }

    [Fact]
    public void Sorter_reads_wait_hours_and_pay_ops()
    {
        var json = """
            {"structured_output":{"items":[],"changes":[],"answer":null,"monthly_budget_cents":null,
             "budget_ops":[{"op":"add_wait","name":"Keyboard","amount_cents":6000,"category":null,"hours":24,"reason":"mine broke"}],
             "ops":[{"op":"afford_check","name":null,"text":null,"next":null,"entries":null,"amount_cents":6500,"at":null,"until":null}]}}
            """;

        var result = AiSorter.ParseResult(json)!;

        Assert.Equal(new BudgetOp(BudgetOpKind.AddWait, "Keyboard", 6000, null, 24, "mine broke"), result.BudgetOps!.Single());
        Assert.Equal(AssistantOpKind.AffordCheck, result.Ops!.Single().Kind);
    }

    [Fact]
    public void A_paycheck_typed_after_the_balance_was_set_that_day_stays_counted_once_its_deposit_is_imported()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        var checking = _database.GetBudgetAccounts().Single(account => account.Kind == AccountKind.Checking);
        var set = payday.ToDateTime(new TimeOnly(9, 0));
        _database.SaveBudgetAccount(checking with { BalanceCents = 50000, UpdatedOn = payday, SetAt = new DateTimeOffset(set) });
        _database.ConfirmPayTyped(85000, payday, set.AddHours(1));
        Assert.Equal(135000, CheckingOn(payday));

        // The real amount, which the typed one only rounded.
        _database.ImportChecking([Deposit(payday, 85612)]);
        _database.ImportChecking([Deposit(payday, 85612)]);

        Assert.False(Assert.Single(_database.GetPayDeposits()).Typed);
        Assert.Equal(135612, CheckingOn(payday));
        Assert.Equal(135612, CheckingOn(payday.AddDays(3)));

        // A balance set again holds it.
        _database.SaveBudgetAccount(checking with { BalanceCents = 135612, UpdatedOn = payday, SetAt = new DateTimeOffset(set.AddHours(5)) });
        Assert.Equal(135612, CheckingOn(payday.AddDays(3)));
    }

    [Fact]
    public void A_deposit_from_before_the_day_the_balance_was_set_is_in_the_balance_already()
    {
        SeedLive();
        var payday = new DateOnly(2026, 11, 10);
        var checking = _database.GetBudgetAccounts().Single(account => account.Kind == AccountKind.Checking);
        var set = payday.AddDays(1).ToDateTime(new TimeOnly(9, 0));
        _database.SaveBudgetAccount(checking with { BalanceCents = 135000, UpdatedOn = payday.AddDays(1), SetAt = new DateTimeOffset(set) });
        _database.ConfirmPayTyped(85000, payday.AddDays(1), set.AddHours(1));

        _database.ImportChecking([Deposit(payday, 85000)]);

        Assert.Equal(135000, CheckingOn(payday.AddDays(3)));
    }
}
