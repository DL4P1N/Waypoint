using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Budget.Teller;
using Waypoint.Core.Data;
using Waypoint.Core.Email;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// Budget sync on the PC (phase 3, docs/design/sync-design.md 1.9): every budget table goes row to record to a fresh database
/// and back to the same row, keyed rows join one made here under another uid, references land on the right rows, a
/// purchase's account travels in its capture's text, and nothing of Teller's setup or secrets ever syncs. All data is
/// made up.
/// </summary>
public sealed class SyncBudgetTests : IDisposable
{
    private const string PcA = "a1a1a1a1000000000000000000000000";
    private const string PcB = "b2b2b2b2000000000000000000000000";
    private const string Phone = "2f7ae4ac000000000000000000000000";

    private static readonly string[] BudgetTables =
    [
        "budget_categories", "budget_accounts", "merchant_rules", "wait_list", "other_income", "checking_activity", "card_payments",
        "budget_schedule", "pay_calendar", "pay_deposits", "credit_scores", "net_worth_snapshots", "brokerage_deposits", "import_matches",
    ];

    private readonly TempDatabase _a = new();
    private readonly TempDatabase _b = new();

    public SyncBudgetTests()
    {
        _a.Database.TurnSyncOn(PcA, DateTimeOffset.UtcNow);
        _b.Database.TurnSyncOn(PcB, DateTimeOffset.UtcNow);
    }

    public void Dispose()
    {
        _a.Dispose();
        _b.Dispose();
    }

    /// <summary>One of every budget row, with every column given, plus a purchase read from a card and one typed in.</summary>
    private const string Seed = """
        INSERT INTO captures (id, text, created_at) VALUES
          (1, 'Imported: Made-up Card', '2026-12-08T09:00:00.0000000-06:00'),
          (2, 'Made up lunch', '2026-12-08T12:00:00.0000000-06:00');
        INSERT INTO items (id, capture_id, kind, title, due_date, amount_cents, category, done, one_off, reimbursed_cents, import_key) VALUES
          (1, 1, 'Expense', 'MADE UP GROCER', '2026-12-08', 4200, 'Groceries', 1, 0, 0, 'made-up-card|1'),
          (2, 2, 'Expense', 'Made up lunch', '2026-12-08', 1250, 'Food', 1, 1, 500, NULL);
        INSERT INTO budget_categories (name, monthly_cents, period, position) VALUES ('Groceries', 40000, 'Month', 1), ('Food', 5000, 'Week', 2);
        INSERT INTO budget_accounts (name, kind, balance_cents, updated_on, limit_cents, close_day, autopay_day, position, alert_cents, set_at) VALUES
          ('Made-up Card', 'Card', -4200, '2026-12-08', 100000, 20, 25, 1, 50000, '2026-12-08T09:00:00.0000000-06:00'),
          ('Made-up Checking', 'Checking', 250000, '2026-12-08', NULL, NULL, NULL, 0, NULL, NULL);
        INSERT INTO merchant_rules (match, category) VALUES ('MADE UP GROCER', 'Groceries');
        INSERT INTO wait_list (description, price_cents, added_at, decision, hours, reason, checked_in) VALUES ('Made up lamp', 4500, '2026-12-08T09:00:00', NULL, 72, 'Made up reason', 1);
        INSERT INTO other_income (received_on, source, amount_cents) VALUES ('2026-12-05', 'Made up sale', 2000);
        INSERT INTO checking_activity (import_key, posted_on, description, cents) VALUES ('made-up-chk|1', '2026-12-07', 'MADE UP DEPOSIT', 85000);
        INSERT INTO card_payments (import_key, account, paid_on, cents) VALUES ('made-up-pay|1', 'Made-up Card', '2026-12-06', 3000);
        INSERT INTO budget_schedule (id, label, amount_cents, days, earlier_on_weekend, pattern, anchor, account, added_on) VALUES
          (5, 'Made up paycheck', 85000, '1,15', 1, 'MonthDays', NULL, 'Made-up Checking', '2026-12-01'),
          (6, 'Made up rent', 90000, '', 0, 'EveryTwoWeeks', '2026-12-04', NULL, NULL);
        INSERT INTO pay_calendar (schedule_id, pay_on) VALUES (5, '2026-12-15'), (5, '2027-01-01'), (6, '2026-12-18');
        INSERT INTO pay_deposits (label, due_on, received_on, cents, typed_key) VALUES ('Made up paycheck', '2026-12-15', '2026-12-15', 85000, 'made-up-typed|1');
        INSERT INTO credit_scores (on_date, score, source, note, added_at) VALUES ('2026-12-01', 712, 'Made up bureau', 'Made up note', '2026-12-01T08:00:00.0000000-06:00');
        INSERT INTO net_worth_snapshots (day, assets_cents, owed_cents, parts) VALUES ('2026-12-08', 250000, 4200, '[{"Name":"Made-up Checking"}]');
        INSERT INTO brokerage_deposits (received_on, cents, message_id) VALUES ('2026-12-03', 10000, 'made-up-message-1');
        INSERT INTO import_matches (import_key, item_id, typed, backfilled) VALUES ('made-up-chk|2', 2, 1, 0), ('made-up-card|1', 1, 0, 1);
        """;

    [Fact]
    public void Every_budget_table_is_in_the_schema_with_its_pc_table()
    {
        foreach (var name in BudgetTables)
        {
            var table = SyncSchema.Shared.Table(name);
            Assert.NotNull(table);
            Assert.Equal(name, table!.Pc);
            Assert.Equal(3, table.Phase);
        }
    }

    [Fact]
    public void Every_budget_row_goes_to_a_fresh_database_and_comes_back_the_same()
    {
        Run(_a, Seed);

        // Rows here already, so ids on B differ from A's and references have to be found by uid.
        Run(_b, """
            INSERT INTO captures (id, text, created_at) VALUES (1, 'Made up walk', '2026-12-08T09:00:00.0000000-06:00');
            INSERT INTO items (id, capture_id, kind, title) VALUES (1, 1, 'Task', 'Made up walk');
            INSERT INTO budget_schedule (label, amount_cents, days) VALUES ('Made up gym', 3000, '3');
            """);

        var result = Send(_a, _b, PcA);
        Assert.Null(result.Refused);
        Assert.Empty(_b.Database.ReadSyncHeld());

        foreach (var table in BudgetTables)
        {
            var sent = Rows(_a, table);
            Assert.NotEmpty(sent);
            var uids = sent.Select(row => row["uid"]!.GetValue<string>()).ToHashSet(StringComparer.Ordinal);
            var landed = Rows(_b, table).Where(row => uids.Contains(row["uid"]!.GetValue<string>())).ToList();
            Assert.Equal(sent.Select(Text).Order(StringComparer.Ordinal), landed.Select(Text).Order(StringComparer.Ordinal));
        }

        // Every record reads the same on both, stamps and all.
        foreach (var record in _a.Database.ReadAllSyncRecords().Where(record => BudgetTables.Contains(record.Table) || record.Table == "items"))
        {
            var copy = _b.Database.ReadSyncRecord(record.Table, record.Uid);
            Assert.NotNull(copy);
            MergeVectorChecks.AssertJson(SyncJson.ToJson(record.ToRecord()), SyncJson.ToJson(copy!.ToRecord()), $"{record.Table}/{record.Uid}");
        }

        // pay_calendar and import_matches point at B's own ids for the same rows.
        Assert.Equal(
            Strings(_a, "SELECT s.uid || ' ' || c.pay_on FROM pay_calendar c JOIN budget_schedule s ON s.id = c.schedule_id ORDER BY 1"),
            Strings(_b, "SELECT s.uid || ' ' || c.pay_on FROM pay_calendar c JOIN budget_schedule s ON s.id = c.schedule_id ORDER BY 1"));
        Assert.Equal(
            Strings(_a, "SELECT i.uid || ' ' || m.import_key FROM import_matches m JOIN items i ON i.id = m.item_id ORDER BY 1"),
            Strings(_b, "SELECT i.uid || ' ' || m.import_key FROM import_matches m JOIN items i ON i.id = m.item_id ORDER BY 1"));
        Assert.NotEqual(Strings(_a, "SELECT schedule_id FROM pay_calendar ORDER BY 1"), Strings(_b, "SELECT schedule_id FROM pay_calendar ORDER BY 1"));
    }

    [Fact]
    public void A_purchase_from_a_card_keeps_its_account_and_a_typed_one_has_none()
    {
        Run(_a, Seed);
        var imported = Uid(_a, "SELECT uid FROM items WHERE id = 1");
        var typed = Uid(_a, "SELECT uid FROM items WHERE id = 2");

        Assert.Equal("Made-up Card", Account(_a, imported));
        Assert.Null(Account(_a, typed));

        Send(_a, _b, PcA);

        Assert.Equal("Made-up Card", Account(_b, imported));
        Assert.Null(Account(_b, typed));
        Assert.Equal("Imported: Made-up Card", CaptureText(_b, imported));
        Assert.Equal("Made up lunch", CaptureText(_b, typed));
    }

    [Fact]
    public void A_purchase_whose_account_changes_elsewhere_gets_its_own_capture_and_leaves_the_others()
    {
        // One import's purchases share a capture.
        Run(_b, """
            INSERT INTO captures (id, text, created_at) VALUES (7, 'Imported: Made-up Card', '2026-12-08T09:00:00.0000000-06:00');
            INSERT INTO items (id, capture_id, kind, title, due_date, amount_cents, category, done) VALUES
              (1, 7, 'Expense', 'MADE UP CAFE', '2026-12-08', 800, 'Food', 1),
              (2, 7, 'Expense', 'MADE UP BAKERY', '2026-12-08', 600, 'Food', 1);
            """);
        var moved = Uid(_b, "SELECT uid FROM items WHERE id = 1");
        var stays = Uid(_b, "SELECT uid FROM items WHERE id = 2");

        Merge(_b, WithAccount(_b.Database.ReadSyncRecord("items", moved)!, "Made-up Visa", 1));

        Assert.Equal("Imported: Made-up Visa", CaptureText(_b, moved));
        Assert.Equal("Imported: Made-up Card", CaptureText(_b, stays));
        Assert.Equal("Made-up Visa", Account(_b, moved));
        Assert.Equal("Made-up Card", Account(_b, stays));
        Assert.Equal("2026-12-08T09:00:00.0000000-06:00", Uid(_b, "SELECT c.created_at FROM captures c JOIN items i ON i.capture_id = c.id WHERE i.id = 1"));

        // Typed in after all: the capture reads as the item's title, as one typed here would.
        Merge(_b, WithAccount(_b.Database.ReadSyncRecord("items", moved)!, null, 2));

        Assert.Equal("MADE UP CAFE", CaptureText(_b, moved));
        Assert.Null(Account(_b, moved));
        Assert.Equal("Made-up Card", Account(_b, stays));
    }

    [Fact]
    public void Changing_an_imports_capture_text_here_stamps_each_purchases_money_group()
    {
        Run(_b, """
            INSERT INTO captures (id, text, created_at) VALUES (7, 'Imported: Made-up Card', '2026-12-08T09:00:00.0000000-06:00');
            INSERT INTO items (id, capture_id, kind, title, amount_cents) VALUES (1, 7, 'Expense', 'MADE UP CAFE', 800), (2, 7, 'Expense', 'MADE UP BAKERY', 600);
            """);

        Run(_b, "UPDATE captures SET text = 'Imported: Made-up Debit' WHERE id = 7");

        foreach (var uid in new[] { Uid(_b, "SELECT uid FROM items WHERE id = 1"), Uid(_b, "SELECT uid FROM items WHERE id = 2") })
        {
            var record = _b.Database.ReadSyncRecord("items", uid)!;
            Assert.Equal("Made-up Debit", record.Groups["money"].Value["account"]!.GetValue<string>());
            Assert.NotEqual(record.Born, record.Groups["money"].Stamp);
            Assert.Equal(record.Born, record.Groups["text"].Stamp);
        }
    }

    [Fact]
    public void A_category_made_on_both_with_one_name_joins_into_the_lower_uid_whichever_side_has_it()
    {
        const string low = "00000000-0000-4000-8000-000000000001";
        const string high = "ffffffff-0000-4000-8000-000000000001";

        // B's own row has the higher uid: it gives up its name, and the incoming one takes it.
        Run(_a, $"INSERT INTO budget_categories (uid, name, monthly_cents) VALUES ('{low}', 'Groceries', 40000)");
        Run(_b, $"INSERT INTO budget_categories (uid, name, monthly_cents) VALUES ('{high}', 'groceries', 30000)");
        Assert.Null(Send(_a, _b, PcA).Refused);

        Assert.Equal([low], Strings(_b, "SELECT uid FROM budget_categories"));
        Assert.Equal("groceries", Strings(_b, "SELECT lower(name) FROM budget_categories").Single());
        Assert.NotNull(_b.Database.ReadSyncRecord("budget_categories", high)!.Gone);
        Assert.Empty(_b.Database.ReadSyncHeld());
    }

    [Fact]
    public void A_category_here_with_the_lower_uid_keeps_its_row_when_the_same_name_comes_in()
    {
        const string low = "00000000-0000-4000-8000-000000000002";
        const string high = "ffffffff-0000-4000-8000-000000000002";

        Run(_a, $"INSERT INTO budget_categories (uid, name, monthly_cents) VALUES ('{high}', 'Food', 5000)");
        Run(_b, $"INSERT INTO budget_categories (uid, name, monthly_cents) VALUES ('{low}', 'FOOD', 7000)");
        Assert.Null(Send(_a, _b, PcA).Refused);

        Assert.Equal([low], Strings(_b, "SELECT uid FROM budget_categories"));
        Assert.Empty(Strings(_b, "SELECT name FROM budget_categories WHERE instr(name, char(1)) > 0"));
        Assert.NotNull(_b.Database.ReadSyncRecord("budget_categories", high)!.Gone);
    }

    [Fact]
    public void The_same_bank_row_read_on_both_is_one_row()
    {
        Run(_a, "INSERT INTO checking_activity (uid, import_key, posted_on, description, cents) VALUES ('00000000-0000-4000-8000-000000000003', 'made-up-chk|9', '2026-12-07', 'MADE UP DEPOSIT', 85000)");
        Run(_b, "INSERT INTO checking_activity (uid, import_key, posted_on, description, cents) VALUES ('ffffffff-0000-4000-8000-000000000003', 'made-up-chk|9', '2026-12-07', 'MADE UP DEPOSIT', 85000)");
        Assert.Null(Send(_a, _b, PcA).Refused);

        Assert.Equal(["00000000-0000-4000-8000-000000000003"], Strings(_b, "SELECT uid FROM checking_activity"));
        Assert.Equal(["made-up-chk|9"], Strings(_b, "SELECT import_key FROM checking_activity"));
    }

    [Fact]
    public void A_purchase_deleted_on_a_phone_stays_deleted_when_the_bank_or_a_file_lists_it_again()
    {
        var day = new DateOnly(2026, 12, 8);
        ImportedTransaction[] file = [new(day, "MADE UP GROCER", 4200)];
        BankRow[] bank = [new("made-up-1", false, new ImportedTransaction(day, "MADE UP BAKERY", 900)), new("made-up-2", true, new ImportedTransaction(day, "MADE UP DINER", 1800))];
        _b.Database.ImportTransactions("Made-up Card", file);
        _b.Database.ImportBankPurchases("Made-up Card", bank, day.AddDays(-10), []);
        Assert.Equal(3, _b.Database.GetSpending(day, day).Count);

        var records = _b.Database.ReadAllSyncRecords().Where(record => record.Table == "items").ToList();
        Assert.Equal(3, records.Count);
        // Delete in the phone's Budget cancels it. Restoring an older backup there then says it's gone.
        var deleted = $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 50:D13}-0000-2f7ae4ac";
        Assert.Null(Merge(_b, Phone, [.. records.Select(record => Canceled(record, deleted))]).Refused);
        Assert.Empty(_b.Database.GetSpending(day, day));
        var gone = $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 100:D13}-0000-2f7ae4ac";
        Assert.Null(Merge(_b, Phone, [.. records.Select(record => Gone(record, gone))]).Refused);
        Assert.Empty(_b.Database.GetSpending(day, day));

        // The pending one posts meanwhile.
        bank[1] = bank[1] with { Pending = false };
        Assert.Equal(0, _b.Database.ImportTransactions("Made-up Card", file).Added);
        Assert.Equal(0, _b.Database.ImportBankPurchases("Made-up Card", bank, day.AddDays(-10), []).Added);
        Assert.Empty(_b.Database.GetSpending(day, day));
        Assert.All(records, record => Assert.Equal(gone, _b.Database.ReadSyncRecord("items", record.Uid)!.Gone));

        // Undo on the phone sends one again, born anew, and it's the same row here.
        var grocer = records.Single(record => record.Groups["text"].Value["title"]!.GetValue<string>() == "MADE UP GROCER");
        var again = grocer.Clone();
        again.Born = $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 200:D13}-0000-2f7ae4ac";
        foreach (var (name, group) in grocer.Groups)
        {
            again.Groups[name] = new MergeGroup(again.Born, null, group.Value.DeepClone().AsObject());
        }

        Merge(_b, again.ToRecord());
        Assert.Equal("MADE UP GROCER", Assert.Single(_b.Database.GetSpending(day, day)).Title);
        Assert.Equal(0, _b.Database.ImportTransactions("Made-up Card", file).Added);
        Assert.Single(_b.Database.GetSpending(day, day));
    }

    [Fact]
    public void An_account_removed_here_goes_from_the_other_device_and_undo_brings_it_back()
    {
        var day = new DateOnly(2026, 12, 8);
        _a.Database.SaveBudgetAccount(new BudgetAccount("Made-up Checking", AccountKind.Checking, 250000, day));
        _a.Database.SaveBudgetAccount(new BudgetAccount("Made-up Card", AccountKind.Card, 4200, day, 100000, 20, 25));
        Assert.Null(Send(_a, _b, PcA).Refused);
        Assert.Equal(["Made-up Checking", "Made-up Card"], _b.Database.GetBudgetAccounts().Select(account => account.Name));

        var (_, removed) = _a.Database.RemoveAccount("Made-up Card", day);
        Assert.Null(Send(_a, _b, PcA).Refused);
        Assert.Equal(["Made-up Checking"], _b.Database.GetBudgetAccounts().Select(account => account.Name));

        _a.Database.RestoreAccount(removed!);
        Assert.Null(Send(_a, _b, PcA).Refused);
        var back = _b.Database.GetBudgetAccounts();
        Assert.Equal(["Made-up Checking", "Made-up Card"], back.Select(account => account.Name));
        Assert.Equal((4200L, 100000L, 20, 25), (back[1].BalanceCents, back[1].LimitCents!.Value, back[1].CloseDay!.Value, back[1].AutopayDay!.Value));
    }

    [Fact]
    public void Purchases_a_restored_phone_backup_never_had_come_back_from_the_bank_and_the_file()
    {
        var day = new DateOnly(2026, 12, 8);
        ImportedTransaction[] file = [new(day, "MADE UP GROCER", 4200)];
        BankRow[] bank = [new("made-up-1", false, new ImportedTransaction(day, "MADE UP BAKERY", 900))];
        _b.Database.ImportTransactions("Made-up Card", file);
        _b.Database.ImportBankPurchases("Made-up Card", bank, day.AddDays(-10), []);
        var records = _b.Database.ReadAllSyncRecords().Where(record => record.Table == "items").ToList();

        // Nobody deleted them: they came after the backup was made, and the phone that restored it is on a version
        // from before 2026-12-28, whose restore says they're gone.
        var gone = $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 100:D13}-0000-2f7ae4ac";
        Assert.Null(Merge(_b, Phone, [.. records.Select(record => Gone(record, gone))]).Refused);
        Assert.Empty(_b.Database.GetSpending(day, day));

        Assert.Equal(1, _b.Database.ImportTransactions("Made-up Card", file).Added);
        Assert.Equal(1, _b.Database.ImportBankPurchases("Made-up Card", bank, day.AddDays(-10), []).Added);
        Assert.Equal(5100, _b.Database.GetSpending(day, day).Sum(purchase => purchase.AmountCents));
        Assert.Equal(0, _b.Database.ImportTransactions("Made-up Card", file).Added);
    }

    private static SyncRecord Gone(MergeRecord record, string stamp) => new("items", record.Uid, record.Born, stamp, new Dictionary<string, SyncGroup>());

    private static SyncRecord Canceled(MergeRecord record, string stamp)
    {
        var canceled = record.Clone();
        var close = record.Groups["close"].Value.DeepClone().AsObject();
        close["canceled"] = true;
        canceled.Groups["close"] = new MergeGroup(stamp, record.Groups["close"].Stamp, close);
        return canceled.ToRecord();
    }

    [Fact]
    public void A_pay_date_waits_for_its_schedule_and_lands_on_it()
    {
        Run(_a, """
            INSERT INTO budget_schedule (id, label, amount_cents, days) VALUES (5, 'Made up paycheck', 85000, '1,15');
            INSERT INTO pay_calendar (schedule_id, pay_on) VALUES (5, '2026-12-15');
            """);
        var records = _a.Database.ReadAllSyncRecords().Select(record => record.ToRecord()).ToList();

        Merge(_b, PcA, records.Where(record => record.Table == "pay_calendar").ToArray());
        Assert.Single(_b.Database.ReadSyncHeld());
        Assert.Empty(Strings(_b, "SELECT pay_on FROM pay_calendar"));

        Merge(_b, PcA, records.Where(record => record.Table == "budget_schedule").ToArray());
        Assert.Empty(_b.Database.ReadSyncHeld());
        Assert.Equal(["Made up paycheck 2026-12-15"], Strings(_b, "SELECT s.label || ' ' || c.pay_on FROM pay_calendar c JOIN budget_schedule s ON s.id = c.schedule_id"));
    }

    // ---- Teller never syncs ----

    [Fact]
    public void Tellers_setup_and_a_pay_proposal_are_never_synced_keys()
    {
        var preferences = SyncSchema.Shared.Table("preferences")!;
        Assert.DoesNotContain(TellerSync.StateKey, preferences.OnlyKeys);
        Assert.DoesNotContain("pay_proposal", preferences.OnlyKeys);
        var neverKeys = SyncVectors.Schema["tables"]!.AsArray().Single(table => table!["name"]!.GetValue<string>() == "preferences")!["never_keys"]!.AsObject();
        Assert.True(neverKeys.ContainsKey(TellerSync.StateKey));
        Assert.True(neverKeys.ContainsKey("pay_proposal"));
        Assert.Contains("monthly_budget_cents", preferences.OnlyKeys);
        Assert.Contains("savings_goal_cents", preferences.OnlyKeys);

        // What bank sync saw leave checking goes to the phone, so its transfer check confirms the same ones.
        Assert.Contains(BankTransfers.PreferenceKey, preferences.OnlyKeys);
    }

    [Fact]
    public void A_database_with_tellers_setup_and_a_pay_proposal_sends_neither()
    {
        // Set before sync is on and after, so both the first births and the triggers are checked.
        using var before = new TempDatabase();
        before.Database.SetPreference(TellerSync.StateKey, "{\"made_up\":\"enr_madeup_one\"}");
        before.Database.SetPreference("pay_proposal", "{\"made_up\":1}");
        before.Database.SetMonthlyBudget(50000);
        before.Database.TurnSyncOn(PcA, DateTimeOffset.UtcNow);
        _b.Database.SetPreference(TellerSync.StateKey, "{\"made_up\":\"enr_madeup_two\"}");
        _b.Database.SetPreference("pay_proposal", "{\"made_up\":2}");
        _b.Database.SetMonthlyBudget(60000);
        _b.Database.SetPreference(TellerSync.StateKey, "{\"made_up\":\"enr_madeup_three\"}");

        foreach (var database in new[] { before.Database, _b.Database })
        {
            var preferences = database.ReadAllSyncRecords().Where(record => record.Table == "preferences").Select(record => record.Uid).ToList();
            Assert.Contains("pref:monthly_budget_cents", preferences);
            Assert.DoesNotContain($"pref:{TellerSync.StateKey}", preferences);
            Assert.DoesNotContain("pref:pay_proposal", preferences);
            var feed = database.ReadSyncFeed(Phone, new SyncCursor("none", 0), 10_000, int.MaxValue);
            Assert.DoesNotContain(feed.Records, record => SyncJson.ToJson(record).ToJsonString().Contains("enr_madeup", StringComparison.Ordinal));
        }
    }

    [Fact]
    public void No_synced_table_group_or_field_is_named_like_a_secret()
    {
        var secret = new Regex("token|secret|certificate|enrollment|access|password|private_key", RegexOptions.IgnoreCase);
        var names = new List<string>();
        foreach (var table in SyncVectors.Schema["tables"]!.AsArray().Select(node => node!.AsObject()))
        {
            names.Add(table["name"]!.GetValue<string>());
            names.AddRange(new[] { table["pc"], table["android"] }.OfType<JsonValue>().Select(value => value.GetValue<string>()));
            names.AddRange((table["only_keys"]?.AsArray() ?? []).Select(key => key!.GetValue<string>()));
            foreach (var group in table["groups"]!.AsArray().Select(node => node!.AsObject()))
            {
                names.Add(group["name"]!.GetValue<string>());
                foreach (var field in group["fields"]!.AsArray().Select(node => node!.AsObject()))
                {
                    names.Add(field["name"]!.GetValue<string>());
                    names.AddRange(new[] { field["pc"], field["android"] }.OfType<JsonValue>().Select(value => value.GetValue<string>()));
                }
            }

            foreach (var child in table["embedded"]?.AsArray() ?? [])
            {
                names.Add(child!["name"]!.GetValue<string>());
                names.AddRange(child["element"]!.AsArray().Select(field => field!["name"]!.GetValue<string>()));
            }
        }

        Assert.NotEmpty(names);
        Assert.DoesNotContain(names, name => secret.IsMatch(name));
    }

    [Fact]
    public void What_bank_sync_writes_reaches_sync_only_as_budget_data()
    {
        var database = _b.Database;
        var setup = "{\"enrollments\":[{\"id\":\"enr_madeup_secret\",\"token\":\"tok_madeup_secret\"}]}";
        database.SetPreference(TellerSync.StateKey, setup);
        database.ImportBankPurchases("Made-up Card", [new BankRow("txn_madeup_1", false, new ImportedTransaction(new DateOnly(2026, 12, 8), "MADE UP CAFE", 800))], new DateOnly(2026, 12, 1), []);
        database.AddBankCardPayments("Made-up Card", [("txn_madeup_2", new ImportedTransaction(new DateOnly(2026, 12, 7), "MADE UP PAYMENT", 3000))]);
        database.SetBalanceFromBank("Made-up Card", AccountKind.Card, -800, DateTimeOffset.Now);

        var records = database.ReadAllSyncRecords();
        var budget = BudgetTables.ToHashSet(StringComparer.Ordinal);
        Assert.All(records, record => Assert.True(budget.Contains(record.Table) || (record.Table == "items" && record.Text("kind") == "Expense"), $"{record.Table} {record.Text("kind")}"));
        Assert.Contains(records, record => record.Table == "card_payments");
        Assert.Contains(records, record => record.Table == "budget_accounts");
        Assert.Contains(records, record => record.Table == "items" && record.Groups["money"].Value["account"]?.GetValue<string>() == "Made-up Card");
        var wire = string.Join("\n", database.ReadSyncFeed(Phone, new SyncCursor("none", 0), 10_000, int.MaxValue).Records.Select(record => SyncJson.ToJson(record).ToJsonString()));
        Assert.DoesNotContain("madeup_secret", wire, StringComparison.Ordinal);
        Assert.DoesNotContain(TellerSync.StateKey, wire, StringComparison.Ordinal);
    }

    [Fact]
    public void Teller_secrets_are_kept_only_in_the_token_store()
    {
        // The constructor takes the token store and nothing else, and nothing in it can reach the database.
        var constructor = Assert.Single(typeof(TellerSecrets).GetConstructors());
        Assert.Equal([typeof(ITokenStore)], constructor.GetParameters().Select(parameter => parameter.ParameterType));
        var fields = typeof(TellerSecrets).GetFields(System.Reflection.BindingFlags.Instance | System.Reflection.BindingFlags.NonPublic | System.Reflection.BindingFlags.Public);
        Assert.DoesNotContain(fields, field => field.FieldType == typeof(WaypointDatabase) || field.FieldType == typeof(SqliteConnection));

        var store = new MemoryTokenStore();
        var secrets = new TellerSecrets(store);
        var seq = _b.Database.SyncClock.Seq;
        secrets.SaveToken("enr_madeup", "tok_madeup");

        Assert.Contains("tok_madeup", store.Text, StringComparison.Ordinal);
        Assert.Equal("tok_madeup", secrets.Token("enr_madeup"));
        Assert.Equal(seq, _b.Database.SyncClock.Seq);
    }

    private sealed class MemoryTokenStore : ITokenStore
    {
        public string Text { get; private set; } = "";

        public string? Load() => Text;

        public void Save(string token) => Text = token;
    }

    // ---- Helpers ----

    /// <summary>Everything <paramref name="from"/> knows, merged into <paramref name="to"/> as from that device.</summary>
    private static SyncMergeResult Send(TempDatabase from, TempDatabase to, string peer) =>
        Merge(to, peer, from.Database.ReadAllSyncRecords().Select(record => record.ToRecord()).ToArray());

    private static SyncMergeResult Merge(TempDatabase to, string peer, params SyncRecord[] records)
    {
        var store = new PcSyncStore(to.Database, PcB, Path.Combine(to.Folder, $"cursors-{Guid.NewGuid():N}.json"), PcMergeVectorChecks.Zone);
        store.Stage(peer, records);
        return store.MergeStaged(peer, new SyncCursor("e", 1), DateTimeOffset.UtcNow.AddSeconds(5));
    }

    private static void Merge(TempDatabase to, SyncRecord record) => Assert.Null(Merge(to, Phone, record).Refused);

    /// <summary>The record with its account changed on the phone, stamped just after everything here.</summary>
    private static SyncRecord WithAccount(MergeRecord record, string? account, int tick)
    {
        var copy = record.Clone();
        var money = copy.Groups["money"];
        var value = money.Value.DeepClone().AsObject();
        value["account"] = account;
        var stamp = $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + tick:D13}-0000-2f7ae4ac";
        copy.Groups["money"] = new MergeGroup(stamp, money.Stamp, value);
        return copy.ToRecord();
    }

    private static string? Account(TempDatabase place, string uid) =>
        place.Database.ReadSyncRecord("items", uid)!.Groups["money"].Value["account"]?.GetValue<string>();

    private static string? CaptureText(TempDatabase place, string uid) =>
        Strings(place, $"SELECT c.text FROM captures c JOIN items i ON i.capture_id = c.id WHERE i.uid = '{uid}'").SingleOrDefault();

    private static string Uid(TempDatabase place, string sql) => Strings(place, sql).Single();

    private static void Run(TempDatabase place, string sql)
    {
        using var connection = new SqliteConnection($"Data Source={place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    private static List<string> Strings(TempDatabase place, string sql)
    {
        using var connection = new SqliteConnection($"Data Source={place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        using var reader = command.ExecuteReader();
        var list = new List<string>();
        while (reader.Read())
        {
            list.Add(Convert.ToString(reader.GetValue(0), System.Globalization.CultureInfo.InvariantCulture)!);
        }

        return list;
    }

    /// <summary>A table's rows, with this database's own ids left out and ids it points with given as the uid they name.</summary>
    private static List<JsonObject> Rows(TempDatabase place, string table)
    {
        using var connection = new SqliteConnection($"Data Source={place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = table switch
        {
            "pay_calendar" => "SELECT t.*, (SELECT uid FROM budget_schedule WHERE id = t.schedule_id) AS schedule_uid FROM pay_calendar t",
            "import_matches" => "SELECT t.*, (SELECT uid FROM items WHERE id = t.item_id) AS item_uid FROM import_matches t",
            _ => $"SELECT * FROM {table}",
        };
        using var reader = command.ExecuteReader();
        var rows = new List<JsonObject>();
        while (reader.Read())
        {
            var row = new JsonObject();
            for (var i = 0; i < reader.FieldCount; i++)
            {
                var name = reader.GetName(i);
                if (name is "id" or "schedule_id" or "item_id")
                {
                    continue;
                }

                row[name] = reader.IsDBNull(i) ? null : reader.GetValue(i) switch
                {
                    long number => JsonValue.Create(number),
                    var other => JsonValue.Create(Convert.ToString(other, System.Globalization.CultureInfo.InvariantCulture)),
                };
            }

            rows.Add(row);
        }

        return rows;
    }

    private static string Text(JsonObject row) => MergeVectorChecks.Normal(row)!.ToJsonString();
}
