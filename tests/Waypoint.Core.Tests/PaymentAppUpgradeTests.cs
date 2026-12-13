using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// The one-time upgrade of payment app money kept before answers had shares, on a made-up database left the way an
/// older PC left it: no shares table, no rest, answer_id or same_money, and payments matched straight onto purchases,
/// cleared, or waiting. Every purchase's repaid amount and the spending totals have to come out exactly the same, with
/// a copy first, one write, once.
/// </summary>
public sealed class PaymentAppUpgradeTests : IDisposable
{
    private static readonly DateOnly Today = DateOnly.FromDateTime(DateTime.Now);
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-payment-upgrade-{Guid.NewGuid()}");
    private readonly string _path;

    public PaymentAppUpgradeTests()
    {
        Directory.CreateDirectory(_folder);
        _path = Path.Combine(_folder, "waypoint.db");
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    private void Run(string sql, params (string Name, object Value)[] values)
    {
        using var connection = new SqliteConnection($"Data Source={_path};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        foreach (var (name, value) in values)
        {
            command.Parameters.AddWithValue(name, value);
        }

        command.ExecuteNonQuery();
    }

    private string Dump(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        using var reader = command.ExecuteReader();
        var text = new System.Text.StringBuilder();
        while (reader.Read())
        {
            for (var i = 0; i < reader.FieldCount; i++)
            {
                text.Append(reader.IsDBNull(i) ? "null" : reader.GetValue(i)).Append('|');
            }

            text.Append('\n');
        }

        return text.ToString();
    }

    private static long Spend(WaypointDatabase database, string title, long cents)
    {
        var capture = database.AddCapture(title);
        database.CompleteCapture(capture, [new SortedItem(ItemKind.Expense, title, Today.AddDays(-2), cents, Category: "Meals out")]);
        return database.GetSpending(Today.AddDays(-90), Today).Single(row => row.Title == title).Id;
    }

    /// <summary>
    /// Purchases in every state an older PC could leave them, and its payments, written the way it wrote them: a match
    /// added the payment to the purchase as MIN(amount, reimbursed + cents), Record repayment added to it by hand, and
    /// nothing kept which part came from where. The tables are then put back to the older shape.
    /// </summary>
    private void OldDatabase()
    {
        var database = new WaypointDatabase(_path);
        database.SaveCategory(new BudgetCategory("Meals out", 20000));
        var byHand = Spend(database, "Made Up Diner", 3000);
        var matched = Spend(database, "Made Up Noodles", 2000);
        var overCap = Spend(database, "Made Up Tacos", 1000);
        var partly = Spend(database, "Made Up Grocery", 5000);
        var undone = Spend(database, "Made Up Bakery", 1800);
        var twice = Spend(database, "Made Up Pizza", 4000);
        var canceled = Spend(database, "Made Up Cinema", 1500);
        Spend(database, "Made Up Books", 2500);
        SqliteConnection.ClearAllPools();

        var day = Today.AddDays(-1).ToString("O", CultureInfo.InvariantCulture);
        Run("""
            DROP TABLE IF EXISTS repayment_shares;
            DELETE FROM preferences WHERE key = 'payment_app_upgrade';
            CREATE TABLE old_repayments (message_id TEXT PRIMARY KEY, payer TEXT NOT NULL, cents INTEGER NOT NULL, note TEXT,
              received_on TEXT NOT NULL, status TEXT NOT NULL, item_id INTEGER, card_message_id TEXT);
            DROP TABLE repayments;
            ALTER TABLE old_repayments RENAME TO repayments;

            -- Record repayment by hand only.
            UPDATE items SET reimbursed_cents = 500 WHERE id = $byHand;
            -- Matched once.
            UPDATE items SET reimbursed_cents = MIN(amount_cents, reimbursed_cents + 1200) WHERE id = $matched;
            -- By hand, then a match bigger than what was left, which stopped at the charge.
            UPDATE items SET reimbursed_cents = 600 WHERE id = $overCap;
            UPDATE items SET reimbursed_cents = MIN(amount_cents, reimbursed_cents + 1500) WHERE id = $overCap;
            -- Matched for part of it.
            UPDATE items SET reimbursed_cents = MIN(amount_cents, reimbursed_cents + 2000) WHERE id = $partly;
            -- Matched, then taken back off the purchase by hand.
            UPDATE items SET reimbursed_cents = MIN(amount_cents, reimbursed_cents + 1800) WHERE id = $undone;
            UPDATE items SET reimbursed_cents = 0 WHERE id = $undone;
            -- Two payments matched to one purchase.
            UPDATE items SET reimbursed_cents = MIN(amount_cents, reimbursed_cents + 1000) WHERE id = $twice;
            UPDATE items SET reimbursed_cents = MIN(amount_cents, reimbursed_cents + 1500) WHERE id = $twice;
            -- Matched, then the purchase canceled.
            UPDATE items SET reimbursed_cents = MIN(amount_cents, reimbursed_cents + 700) WHERE id = $canceled;
            UPDATE items SET canceled = 1 WHERE id = $canceled;

            INSERT INTO repayments (message_id, payer, cents, note, received_on, status, item_id, card_message_id) VALUES
              ('made-up-email-1', 'Sam Lee', 1200, NULL, $day, 'matched', $matched, 'made-up-card-1'),
              ('made-up-email-2', 'Alex Rivera', 1500, 'tacos', $day, 'matched', $overCap, NULL),
              ('made-up-email-3', 'Riley Park', 2000, NULL, $day, 'matched', $partly, NULL),
              ('made-up-email-4', 'Pat Morgan', 1800, NULL, $day, 'matched', $undone, NULL),
              ('made-up-email-5', 'Sam Lee', 1000, NULL, $day, 'matched', $twice, NULL),
              ('made-up-email-6', 'Alex Rivera', 1500, NULL, $day, 'matched', $twice, NULL),
              ('made-up-email-7', 'Riley Park', 700, NULL, $day, 'matched', $canceled, NULL),
              ('made-up-email-8', 'Jordan Lee', 900, NULL, $day, 'cleared', NULL, NULL),
              ('made-up-email-9', 'Casey Kim', 650, 'concert', $day, 'pending', NULL, NULL);
            """,
            ("$byHand", byHand), ("$matched", matched), ("$overCap", overCap), ("$partly", partly), ("$undone", undone),
            ("$twice", twice), ("$canceled", canceled), ("$day", day));
    }

    /// <summary>What the older PC counted: each purchase's repaid amount as kept on it, and the spending left.</summary>
    private string OldTotals() =>
        Dump("SELECT id, title, amount_cents, reimbursed_cents, canceled FROM items WHERE kind = 'Expense' ORDER BY id")
        + Dump("SELECT SUM(amount_cents - reimbursed_cents) FROM items WHERE kind = 'Expense' AND canceled = 0 AND one_off = 0");

    /// <summary>The same, as this PC counts them now: the repaid part worked out with the shares.</summary>
    private string NewTotals() =>
        Dump($"SELECT id, title, amount_cents, {WaypointDatabase.RepaidSql("i")}, canceled FROM items i WHERE kind = 'Expense' ORDER BY id")
        + Dump($"SELECT SUM(amount_cents - {WaypointDatabase.RepaidSql("i")}) FROM items i WHERE kind = 'Expense' AND canceled = 0 AND one_off = 0");

    private static string Spending(WaypointDatabase database) =>
        string.Join("\n", database.GetSpending(Today.AddDays(-90), Today).OrderBy(row => row.Id).Select(row => $"{row.Title}|{row.AmountCents}|{row.ReimbursedCents}"));

    [Fact]
    public void Every_purchases_repaid_amount_and_the_spending_are_exactly_the_same_after()
    {
        OldDatabase();
        var before = OldTotals();
        var repaidBefore = Dump("SELECT title, reimbursed_cents FROM items WHERE kind = 'Expense' AND canceled = 0 ORDER BY id");

        var database = new WaypointDatabase(_path);

        Assert.Equal(before, NewTotals());
        Assert.Equal(before, OldTotals());
        Assert.Equal(repaidBefore, string.Concat(database.GetSpending(Today.AddDays(-90), Today).OrderBy(row => row.Id).Select(row => $"{row.Title}|{row.ReimbursedCents}|\n")));
        Assert.Empty(database.GetOtherIncome(Today.Year));
        Assert.Equal(["made-up-email-9"], database.GetWaitingRepayments().Select(money => money.MessageId));

        var answered = database.GetAnsweredRepayments(Today).ToDictionary(money => money.MessageId);
        Assert.Equal(8, answered.Count);
        Assert.All(Enumerable.Range(1, 7), n => Assert.Equal(PaymentAppAnswers.Settled, answered[$"made-up-email-{n}"].Answer));
        Assert.All(Enumerable.Range(1, 7), n => Assert.Empty(answered[$"made-up-email-{n}"].Shares ?? []));
        Assert.Equal(PaymentAppAnswers.Moved, answered["made-up-email-8"].Answer);
        Assert.Equal("$12.00 from Sam Lee, " + Today.AddDays(-1).ToString("MMM d", CultureInfo.InvariantCulture) + ": paid back a purchase (kept on the purchase from before)",
            PaymentAppAnswers.Answered(answered["made-up-email-1"]));
        Assert.Equal("", Dump("SELECT * FROM repayment_shares"));
        // The Discord card a payment was asked on, and the purchase it was matched to, stay as they were.
        Assert.Equal("made-up-card-1|", Dump("SELECT card_message_id FROM repayments WHERE message_id = 'made-up-email-1'").TrimEnd('\n'));
        Assert.Equal("7|", Dump("SELECT COUNT(*) FROM repayments WHERE item_id IS NOT NULL").TrimEnd('\n'));
    }

    [Fact]
    public void An_answer_from_before_cant_be_asked_again_and_trying_changes_nothing()
    {
        OldDatabase();
        var database = new WaypointDatabase(_path);
        var before = NewTotals();
        var spending = Spending(database);

        foreach (var n in Enumerable.Range(1, 7))
        {
            Assert.Equal(PaymentAppAnswers.SettledBefore, database.ReopenRepayment($"made-up-email-{n}").Text);
            Assert.Equal(PaymentAppAnswers.AlreadyAnswered, database.CountRepaymentAsIncome($"made-up-email-{n}").Text);
        }

        Assert.Equal(before, NewTotals());
        Assert.Equal(spending, Spending(database));

        // A cleared one, now moved, can be asked again, since it never touched a purchase.
        Assert.Equal("Asking again about $9.00 from Jordan Lee", database.ReopenRepayment("made-up-email-8").Text);
        Assert.Equal(before, NewTotals());
    }

    [Fact]
    public void A_copy_is_made_first_and_kept_apart()
    {
        OldDatabase();
        var database = new WaypointDatabase(_path);

        var copy = Assert.Single(database.GetBackups());
        Assert.EndsWith("-before-payment-app.db", copy.Path);
        Assert.True(copy.KeptApart);
        // The copy is the database as it was, before anything was called moved.
        using var connection = new SqliteConnection($"Data Source={copy.Path};Pooling=False;Mode=ReadOnly");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT status FROM repayments WHERE message_id = 'made-up-email-8'";
        Assert.Equal("cleared", command.ExecuteScalar());
    }

    [Fact]
    public void Running_it_again_changes_nothing()
    {
        OldDatabase();
        var first = new WaypointDatabase(_path);
        var totals = NewTotals();
        var rows = Dump("SELECT * FROM repayments ORDER BY message_id");
        SqliteConnection.ClearAllPools();

        var again = new WaypointDatabase(_path);

        Assert.Equal(totals, NewTotals());
        Assert.Equal(rows, Dump("SELECT * FROM repayments ORDER BY message_id"));
        Assert.Single(again.GetBackups());
        Assert.Equal("1", again.GetPreference(WaypointDatabase.PaymentAppUpgradeKey));
        Assert.NotNull(first);
    }

    [Fact]
    public void A_failure_partway_changes_nothing_and_the_next_start_works()
    {
        OldDatabase();
        var before = OldTotals();
        var rows = Dump("SELECT message_id, status, item_id FROM repayments ORDER BY message_id");
        Run("CREATE TRIGGER made_up_failure BEFORE UPDATE ON repayments BEGIN SELECT RAISE(ABORT, 'made up failure'); END;");

        Assert.ThrowsAny<SqliteException>(() => new WaypointDatabase(_path));
        SqliteConnection.ClearAllPools();

        Assert.Equal(before, OldTotals());
        Assert.Equal(rows, Dump("SELECT message_id, status, item_id FROM repayments ORDER BY message_id"));
        Assert.Equal("", Dump("SELECT value FROM preferences WHERE key = 'payment_app_upgrade'"));

        Run("DROP TRIGGER made_up_failure;");
        var database = new WaypointDatabase(_path);
        Assert.Equal(before, NewTotals());
        Assert.Equal(PaymentAppAnswers.Moved, database.GetAnsweredRepayments(Today).Single(money => money.MessageId == "made-up-email-8").Answer);
        Assert.Equal("1", database.GetPreference(WaypointDatabase.PaymentAppUpgradeKey));
    }

    [Fact]
    public void A_new_database_has_nothing_to_upgrade_and_makes_no_copy()
    {
        var database = new WaypointDatabase(_path);

        Assert.Empty(database.GetBackups());
        Assert.Equal("1", database.GetPreference(WaypointDatabase.PaymentAppUpgradeKey));
    }
}
