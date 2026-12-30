using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    private const int ImportMatchDays = 2;

    // An alert email is dated when it arrives, and a CSV row by the day of the purchase or when it posted.
    private const int AlertMatchDays = 3;
    private const int PaymentMatchDays = 3;

    // A brokerage deposit email and the checking row for the same transfer land within a few days of each other.
    private const int CushionMatchDays = TransferCheck.CushionMatchDays;
    private const string BudgetPeriodsKey = "budget_periods_separated";
    private const string CheckingKeyPrefix = "checking|";

    // Money an email or a card export shows leaving checking stands in on checking until checking's own export brings
    // the real row. Card payments are kept per card, under "alert|<card>|", and brokerage deposits under "alert|deposit|".
    private const string StandInKeyPrefix = "alert|";
    private const string DepositStandIn = "alert|deposit|";

    public IReadOnlyList<BudgetCategory> GetCategories()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT name, monthly_cents, period FROM budget_categories ORDER BY position, name";

        var categories = new List<BudgetCategory>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            categories.Add(new BudgetCategory(reader.GetString(0), reader.IsDBNull(1) ? null : reader.GetInt64(1), Enum.Parse<BudgetPeriod>(reader.GetString(2))));
        }

        return categories;
    }

    public void SaveCategory(BudgetCategory category)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO budget_categories (name, monthly_cents, position, period)
            VALUES ($name, $monthly, (SELECT COALESCE(MAX(position), 0) + 1 FROM budget_categories), $period)
            ON CONFLICT (name) DO UPDATE SET monthly_cents = excluded.monthly_cents, period = excluded.period
            """;
        command.Parameters.AddWithValue("$name", category.Name);
        command.Parameters.AddWithValue("$monthly", (object?)category.MonthlyCents ?? DBNull.Value);
        command.Parameters.AddWithValue("$period", category.Period.ToString());
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Runs once on a database from before weekly and monthly caps were separate. The flag means
    /// periods the user sets later are left alone.
    /// </summary>
    private void SeparateBudgetPeriods()
    {
        if (GetPreference(BudgetPeriodsKey) is not null)
        {
            return;
        }

        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);

        using (var weekly = connection.CreateCommand())
        {
            weekly.CommandText = "UPDATE budget_categories SET period = 'Week' WHERE name IN ('Groceries', 'Meals out')";
            weekly.ExecuteNonQuery();
        }

        using (var flag = connection.CreateCommand())
        {
            flag.CommandText = "INSERT INTO preferences (key, value) VALUES ($key, '1')";
            flag.Parameters.AddWithValue("$key", BudgetPeriodsKey);
            flag.ExecuteNonQuery();
        }

        transaction.Commit();
    }

    private static string? FindCategoryName(SqliteConnection connection, string name)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT name FROM budget_categories WHERE lower(name) = lower($name)";
        command.Parameters.AddWithValue("$name", name.Trim());
        return command.ExecuteScalar() as string;
    }

    /// <summary>Moves a category's purchases and merchant rules to a new name. If that name exists, they merge and its cap wins.</summary>
    private static void MoveCategory(SqliteConnection connection, string from, string to)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            UPDATE items SET category = $to WHERE lower(category) = lower($from);
            UPDATE merchant_rules SET category = $to WHERE lower(category) = lower($from);
            UPDATE budget_categories SET monthly_cents = COALESCE(monthly_cents, (SELECT monthly_cents FROM budget_categories WHERE name = $from)) WHERE name = $to;
            UPDATE budget_categories SET name = $to WHERE name = $from AND NOT EXISTS (SELECT 1 FROM budget_categories WHERE name = $to);
            DELETE FROM budget_categories WHERE name = $from AND $from <> $to;
            """;
        command.Parameters.AddWithValue("$from", from);
        command.Parameters.AddWithValue("$to", to);
        command.ExecuteNonQuery();
    }

    private string SetPeriod(BudgetCategory category, string? period)
    {
        var chosen = period?.Trim().ToLowerInvariant() switch
        {
            "week" or "weekly" => BudgetPeriod.Week,
            "month" or "monthly" => BudgetPeriod.Month,
            _ => (BudgetPeriod?)null,
        };
        if (chosen is not { } value)
        {
            return $"Couldn't update {category.Name}";
        }

        SaveCategory(category with { Period = value });
        return $"{category.Name} is now {(value == BudgetPeriod.Week ? "weekly" : "monthly")}";
    }

    private string RenameCategory(string from, string to)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        MoveCategory(connection, from, FindCategoryName(connection, to) ?? to.Trim());
        transaction.Commit();
        return $"{from} is now {to.Trim()}";
    }

    public IReadOnlyList<BudgetAccount> GetBudgetAccounts()
    {
        using var lease = Connect(out var connection);
        return ReadBudgetAccounts(connection);
    }

    private static List<BudgetAccount> ReadBudgetAccounts(SqliteConnection connection)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT name, kind, balance_cents, updated_on, limit_cents, close_day, autopay_day, alert_cents, set_at FROM budget_accounts ORDER BY position, name";

        var accounts = new List<BudgetAccount>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            accounts.Add(new BudgetAccount(
                reader.GetString(0),
                Enum.Parse<AccountKind>(reader.GetString(1)),
                reader.GetInt64(2),
                DateOnly.Parse(reader.GetString(3), CultureInfo.InvariantCulture),
                reader.IsDBNull(4) ? null : reader.GetInt64(4),
                reader.IsDBNull(5) ? null : reader.GetInt32(5),
                reader.IsDBNull(6) ? null : reader.GetInt32(6),
                reader.IsDBNull(7) ? null : reader.GetInt64(7),
                reader.IsDBNull(8) ? null : DateTimeOffset.Parse(reader.GetString(8), CultureInfo.InvariantCulture)));
        }

        return accounts;
    }

    public void SaveBudgetAccount(BudgetAccount account)
    {
        using var lease = ConnectForWrite(out var connection);
        SaveBudgetAccount(connection, account);
    }

    private static void SaveBudgetAccount(SqliteConnection connection, BudgetAccount account)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO budget_accounts (name, kind, balance_cents, updated_on, limit_cents, close_day, autopay_day, alert_cents, set_at, position)
            VALUES ($name, $kind, $balance, $updated, $limit, $close, $autopay, $alert, $setAt, (SELECT COALESCE(MAX(position), 0) + 1 FROM budget_accounts))
            ON CONFLICT (name) DO UPDATE SET
                kind = excluded.kind, balance_cents = excluded.balance_cents, updated_on = excluded.updated_on,
                limit_cents = excluded.limit_cents, close_day = excluded.close_day, autopay_day = excluded.autopay_day,
                alert_cents = excluded.alert_cents, set_at = excluded.set_at
            """;
        command.Parameters.AddWithValue("$name", account.Name);
        command.Parameters.AddWithValue("$kind", account.Kind.ToString());
        command.Parameters.AddWithValue("$balance", account.BalanceCents);
        command.Parameters.AddWithValue("$updated", account.UpdatedOn.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$limit", (object?)account.LimitCents ?? DBNull.Value);
        command.Parameters.AddWithValue("$close", (object?)account.CloseDay ?? DBNull.Value);
        command.Parameters.AddWithValue("$autopay", (object?)account.AutopayDay ?? DBNull.Value);
        command.Parameters.AddWithValue("$alert", (object?)account.AlertCents ?? DBNull.Value);
        command.Parameters.AddWithValue("$setAt", (object?)account.SetAt?.ToString("O", CultureInfo.InvariantCulture) ?? DBNull.Value);
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Stores a checking export. Its card payments and purchases also go where they belong. It's all one write, so
    /// a failure partway leaves nothing behind and the same export can simply be imported again.
    /// </summary>
    public ImportResult ImportChecking(IReadOnlyList<CheckingRow> rows)
    {
        var waiting = GetWaitList().ToList();

        // A row kept before under how it read then is this row, already counted. It stays as it was kept, and brings
        // no payment, purchase or paycheck now.
        var keptBefore = KeptBefore(rows);
        var fresh = rows.Where((_, at) => !keptBefore.Contains(at)).ToList();
        var deposits = PlanDeposits(fresh);

        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var repeats = new Dictionary<string, int>();
        var spending = new List<ImportedTransaction>();
        var repeatsKept = 0;
        var questions = 0;
        foreach (var (at, row) in rows.Index())
        {
            var key = string.Create(CultureInfo.InvariantCulture, $"{row.Date:O}|{row.Description}|{row.Cents}");
            repeats[key] = repeats.GetValueOrDefault(key) + 1;
            if (keptBefore.Contains(at))
            {
                repeatsKept += row.Kind == CheckingKind.Spending ? 1 : 0;
                continue;
            }

            using var command = connection.CreateCommand();
            command.CommandText = "INSERT OR IGNORE INTO checking_activity (import_key, posted_on, description, cents) VALUES ($key, $date, $description, $cents)";
            command.Parameters.AddWithValue("$key", $"{key}|{repeats[key]}");
            command.Parameters.AddWithValue("$date", row.Date.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$description", row.Description);
            command.Parameters.AddWithValue("$cents", row.Cents);
            var isNew = command.ExecuteNonQuery() > 0;

            // The first of like rows has no number in its key, as before they were told apart. A later one already in
            // checking was imported then, so it isn't added now.
            if (row.Kind == CheckingKind.Spending)
            {
                if (repeats[key] == 1 || isNew)
                {
                    var number = repeats[key] == 1 ? "" : string.Create(CultureInfo.InvariantCulture, $"|{repeats[key]}");
                    spending.Add(new ImportedTransaction(row.Date, CheckingImport.PurchaseTitle(row.Description), -row.Cents, $"{CheckingKeyPrefix}{key}{number}"));
                }
                else
                {
                    repeatsKept++;
                }
            }

            if (!isNew)
            {
                continue;
            }

            // Money in from the payment app is asked about on the Budget page. Only a row new to checking asks.
            if (CheckingImport.IsPaymentAppMoney(row.Description, row.Cents)
                && AddPaymentAppMoney(connection, new PaymentAppRepayment($"{CheckingMoneyPrefix}{key}|{repeats[key]}", BankProfiles.Current.PaymentApp.Name, row.Cents, null, row.Date)))
            {
                questions++;
            }

            // A new real row for money a card export (or, in older copies, an email) already took out of checking replaces its stand-in.
            // One imported before already did, so an export imported again leaves other stand-ins alone.
            if (row.Kind == CheckingKind.CardPayment && row.Card is not null)
            {
                RemoveStandIn(connection, CardStandIn(row.Card), row.Date, row.Cents, PaymentMatchDays);
            }
            else if (CheckingImport.IsBrokerageDeposit(row.Description))
            {
                RemoveStandIn(connection, DepositStandIn, row.Date, row.Cents, CushionMatchDays);
            }
        }

        foreach (var payments in fresh.Where(row => row.Kind == CheckingKind.CardPayment).GroupBy(row => row.Card!))
        {
            AddCardPayments(connection, payments.Key, payments.Select(row => new ImportedTransaction(row.Date, row.Description, -row.Cents)).ToList());
        }

        var result = ImportTransactions(connection, CheckingImport.CheckingAccount, spending, waiting);
        ConfirmDeposits(connection, deposits, fromExport: true);
        transaction.Commit();
        return result with { Skipped = result.Skipped + repeatsKept, Questions = questions };
    }

    /// <summary>
    /// Which of a checking file's rows, by where they are in it, are kept already under the key they had when the file
    /// read differently (<see cref="OldRead"/>). That key is numbered as the file's rows were then, among the rows
    /// that read alike.
    /// </summary>
    private HashSet<int> KeptBefore(IReadOnlyList<CheckingRow> rows)
    {
        var found = new HashSet<int>();
        if (rows.All(row => row.Old is null))
        {
            return found;
        }

        var keys = new HashSet<string>(StringComparer.Ordinal);
        using (Connect(out var connection))
        {
            using var command = connection.CreateCommand();
            command.CommandText = "SELECT import_key FROM checking_activity";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                keys.Add(reader.GetString(0));
            }
        }

        var repeats = new Dictionary<string, int>();
        foreach (var (at, row) in rows.Index())
        {
            var was = row.Old ?? new OldRead(row.Date, row.Description, row.Cents);
            var key = string.Create(CultureInfo.InvariantCulture, $"{was.Date:O}|{was.Description}|{was.Cents}");
            repeats[key] = repeats.GetValueOrDefault(key) + 1;
            if (row.Old is not null && keys.Contains($"{key}|{repeats[key]}"))
            {
                found.Add(at);
            }
        }

        return found;
    }

    /// <summary>Records card payments. The same payment seen twice, even from two exports a few days apart, adds nothing.</summary>
    public void AddCardPayments(string account, IReadOnlyList<ImportedTransaction> payments)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        AddCardPayments(connection, account, payments);
        transaction.Commit();
    }

    /// <summary>
    /// The payments in a card's own export that came out of checking, so checking can stand them in too. Rewards
    /// and statement credits lower the card without any money leaving checking, so they're left out.
    /// </summary>
    private static void AddExportPaymentStandIns(SqliteConnection connection, string account, IReadOnlyList<ImportedTransaction> payments)
    {
        var repeats = new Dictionary<string, int>();
        foreach (var payment in payments.Where(payment => !CsvImport.IsCardCredit(payment.Description)))
        {
            var key = string.Create(CultureInfo.InvariantCulture, $"export|{payment.Date:O}|{payment.Description}|{payment.AmountCents}");
            repeats[key] = repeats.GetValueOrDefault(key) + 1;
            AddStandIn(connection, CardStandIn(account), $"{key}|{repeats[key]}", payment.Date, payment.Description, -payment.AmountCents, PaymentMatchDays, repeats[key]);
        }
    }

    /// <summary>Where the stand-ins for payments to one card are kept, so they're matched only with that card's.</summary>
    private static string CardStandIn(string account) => $"{StandInKeyPrefix}{account}|";

    /// <summary>
    /// Takes money out of (or puts it into) checking for something an email or a card export showed before checking's
    /// own export did. It's only added after the day checking's balance was set, since a balance set that day or
    /// later already holds it, and only when checking doesn't already have it: an exported row of the same amount a
    /// few days either side, or a stand-in under the same prefix. When <paramref name="occurrence"/> payments of this
    /// amount are known nearby (identical rows in one file, or several deposit emails), it takes that many rows in
    /// checking, real or standing in, for this one to be left out.
    /// </summary>
    private static void AddStandIn(SqliteConnection connection, string prefix, string key, DateOnly date, string description, long cents, int matchDays, int occurrence = 1)
    {
        if (ReadBudgetAccounts(connection).FirstOrDefault(account => account.Kind == AccountKind.Checking) is not { } checking
            || date <= checking.UpdatedOn)
        {
            return;
        }

        // An exported row only counts when it reads like this kind of payment, so another of the same amount (rent, a
        // payment app) can't hide it. With no wording known, the amount and the days have to do.
        var wording = (prefix == DepositStandIn
                ? BankProfiles.Current.Brokerage.CheckingDescriptors
                : BankProfiles.Current.Cards.FirstOrDefault(card => CardStandIn(card.Name) == prefix)?.PaymentDescriptors ?? [])
            .Where(text => text.Trim().Length > 0)
            .ToList();
        var reads = wording.Count == 0 ? "1" : string.Join(" OR ", wording.Select((_, i) => $"instr(upper(description), upper($word{i})) > 0"));
        using (var count = connection.CreateCommand())
        {
            count.CommandText = $"""
                SELECT COUNT(*) FROM checking_activity
                WHERE cents = $cents AND posted_on BETWEEN $from AND $through AND import_key <> $key
                  AND ((substr(import_key, 1, length($any)) <> $any AND ({reads})) OR substr(import_key, 1, length($prefix)) = $prefix)
                """;
            AddStandInWindow(count, prefix, date, cents, matchDays);
            count.Parameters.AddWithValue("$key", $"{prefix}{key}");
            for (var i = 0; i < wording.Count; i++)
            {
                count.Parameters.AddWithValue($"$word{i}", wording[i]);
            }

            if ((long)count.ExecuteScalar()! >= occurrence)
            {
                return;
            }
        }

        using var insert = connection.CreateCommand();
        insert.CommandText = "INSERT OR IGNORE INTO checking_activity (import_key, posted_on, description, cents) VALUES ($key, $date, $description, $cents)";
        insert.Parameters.AddWithValue("$key", $"{prefix}{key}");
        insert.Parameters.AddWithValue("$date", date.ToString("O", CultureInfo.InvariantCulture));
        insert.Parameters.AddWithValue("$description", description);
        insert.Parameters.AddWithValue("$cents", cents);
        insert.ExecuteNonQuery();
    }

    /// <summary>Takes away the stand-in under this prefix nearest an exported checking row, if there is one.</summary>
    private static void RemoveStandIn(SqliteConnection connection, string prefix, DateOnly date, long cents, int matchDays)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            DELETE FROM checking_activity WHERE import_key = (
                SELECT import_key FROM checking_activity
                WHERE cents = $cents AND posted_on BETWEEN $from AND $through AND substr(import_key, 1, length($prefix)) = $prefix
                ORDER BY abs(julianday(posted_on) - julianday($date)) LIMIT 1)
            """;
        AddStandInWindow(command, prefix, date, cents, matchDays);
        command.ExecuteNonQuery();
    }

    private static void AddStandInWindow(SqliteCommand command, string prefix, DateOnly date, long cents, int matchDays)
    {
        command.Parameters.AddWithValue("$cents", cents);
        command.Parameters.AddWithValue("$date", date.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$from", date.AddDays(-matchDays).ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", date.AddDays(matchDays).ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$any", StandInKeyPrefix);
        command.Parameters.AddWithValue("$prefix", prefix);
    }

    private static void AddCardPayments(SqliteConnection connection, string account, IReadOnlyList<ImportedTransaction> payments)
    {
        var repeats = new Dictionary<string, int>();
        foreach (var payment in payments)
        {
            var key = string.Create(CultureInfo.InvariantCulture, $"{account}|{payment.Date:O}|{payment.Description}|{payment.AmountCents}");
            repeats[key] = repeats.GetValueOrDefault(key) + 1;
            if (PaymentSeen(connection, account, payment, $"{key}|{repeats[key]}"))
            {
                continue;
            }

            using var command = connection.CreateCommand();
            command.CommandText = "INSERT OR IGNORE INTO card_payments (import_key, account, paid_on, cents) VALUES ($key, $account, $date, $cents)";
            command.Parameters.AddWithValue("$key", $"{key}|{repeats[key]}");
            command.Parameters.AddWithValue("$account", account);
            command.Parameters.AddWithValue("$date", payment.Date.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$cents", payment.AmountCents);
            command.ExecuteNonQuery();
        }
    }

    private static bool PaymentSeen(SqliteConnection connection, string account, ImportedTransaction payment, string key)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT COUNT(*) FROM card_payments
            WHERE account = $account AND import_key <> $key AND cents = $cents
              AND paid_on BETWEEN $from AND $through AND import_key NOT LIKE $sameFile
            """;
        command.Parameters.AddWithValue("$account", account);
        command.Parameters.AddWithValue("$key", key);
        command.Parameters.AddWithValue("$cents", payment.AmountCents);
        command.Parameters.AddWithValue("$from", payment.Date.AddDays(-PaymentMatchDays).ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", payment.Date.AddDays(PaymentMatchDays).ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$sameFile", string.Create(CultureInfo.InvariantCulture, $"{account}|{payment.Date:O}|{payment.Description}|{payment.AmountCents}|%"));
        return (long)command.ExecuteScalar()! > 0;
    }

    /// <summary>
    /// A card's balance on a day, worked out from its last confirmed balance plus the purchases and
    /// payments on either side of it. Only known activity counts, so a typed balance resets the base.
    /// </summary>
    public long GetCardBalance(BudgetAccount card, DateOnly on)
    {
        var anchor = card.UpdatedOn;
        var late = LateAlerts(card);
        return on >= anchor
            ? card.BalanceCents + CardActivity(card.Name, anchor, on) + late
            : card.BalanceCents - (CardActivity(card.Name, on, anchor) - late);
    }

    /// <summary>
    /// Alert emails that came in on the day a card's balance was set, after the moment it was set, so the balance
    /// couldn't have held them. Only alerts carry a time. A CSV row has only its date, so it keeps the day rule, and
    /// so does a bank sync row: it's written down when the sync ran, which says nothing of when the card was charged,
    /// and a balance typed that day may well hold it.
    /// </summary>
    private long LateAlerts(BudgetAccount card)
    {
        if (card.SetAt is not { } setAt || DateOnly.FromDateTime(setAt.LocalDateTime) != card.UpdatedOn)
        {
            return 0;
        }

        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT COALESCE(SUM(i.amount_cents), 0) FROM items i JOIN captures c ON c.id = i.capture_id
            WHERE c.text = $source AND i.kind = 'Expense' AND i.canceled = 0 AND i.due_date = $day AND {OnCardSql("i")}
              AND i.import_key NOT GLOB $file AND i.import_key NOT LIKE $synced
              AND julianday(c.created_at) > julianday($setAt)
            """;
        command.Parameters.AddWithValue("$source", $"{SpendingRow.ImportedPrefix}{card.Name}");
        command.Parameters.AddWithValue("$day", card.UpdatedOn.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$file", "*|[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]|*");
        command.Parameters.AddWithValue("$synced", $"{BankKeyPrefix}%");
        command.Parameters.AddWithValue("$setAt", setAt.ToString("O", CultureInfo.InvariantCulture));
        return (long)command.ExecuteScalar()!;
    }

    /// <summary>Accounts as they stand today, with card balances brought up to date.</summary>
    /// <remarks>
    /// Activity counts after the day a balance was set (posted_on &gt; UpdatedOn), for cards, checking, and the cushion
    /// alike. A balance read off the bank's site already holds that day's posted and pending charges, and CSV rows
    /// carry only a date, so a same-day row can't be told apart from one the balance has, and counting it would count
    /// it twice. The one exception is a card alert email that came in after the moment the balance was typed
    /// (<see cref="BudgetAccount.SetAt"/>), which the balance can't have held, so it counts. A bank sync row isn't one:
    /// the time it has is when the sync ran. "I got paid" typed after
    /// that moment counts for checking the same way. When either moment isn't known, nothing can say which came
    /// first, so the paycheck is left out: the balance may be low until it's set again, and never too high.
    /// A card whose autopay fell today, or since the balances were set, with no payment seen is marked as still owing
    /// it (<see cref="DueNow.Autopays"/>).
    /// </remarks>
    public IReadOnlyList<BudgetAccount> GetCurrentAccounts(DateOnly today)
    {
        var accounts = DueNow.Autopays(today, GetBudgetAccounts(), GetPaidRows(today));

        // Transfers to savings can't say which savings account they went to, so only the first one follows them.
        var savings = accounts.FirstOrDefault(account => account.Kind == AccountKind.Savings);
        return accounts
            .Select(account => account.Kind switch
            {
                AccountKind.Card => account with { BalanceCents = GetCardBalance(account, today) },
                AccountKind.Checking => account with { BalanceCents = account.BalanceCents + CheckingActivity(account.UpdatedOn, today) + LateTypedPay(account, today) },
                AccountKind.Cushion => account with { BalanceCents = account.BalanceCents + CushionActivity(account.UpdatedOn, today) },
                AccountKind.Savings when account == savings => account with { BalanceCents = account.BalanceCents + SavingsActivity(account.UpdatedOn, today) },
                _ => account,
            })
            .ToList();
    }

    /// <summary>
    /// Money moved from checking to savings after one day, through another, less what came back: rows that read as
    /// savings in checking's export, and in what bank sync saw move between checking and savings. It's the same money
    /// checking counts, the other way round, so the move leaves net worth where it was. The same transfer in both counts
    /// once (<see cref="TransferCheck.SavingsMoved"/>).
    /// </summary>
    private long SavingsActivity(DateOnly after, DateOnly through)
    {
        var descriptors = BankProfiles.Current.Checking.SavingsDescriptors.Where(text => text.Trim().Length > 0).ToList();
        if (descriptors.Count == 0)
        {
            return 0;
        }

        // Rows from a little before the balance day too, so a bank sync row that's one of theirs isn't counted again.
        var from = after.AddDays(-TransferCheck.SameMoneyDays);
        using var lease = Connect(out var connection);
        var sightings = new List<TransferSighting>();
        using (var command = connection.CreateCommand())
        {
            var anyDescriptor = string.Join(" OR ", descriptors.Select((_, i) => $"instr(upper(description), upper($text{i})) > 0"));
            command.CommandText = $"""
                SELECT posted_on, -cents, description FROM checking_activity
                WHERE posted_on >= $from AND posted_on <= $through AND ({anyDescriptor}) AND import_key NOT LIKE 'alert|%' AND import_key NOT LIKE 'typed|%'
                ORDER BY posted_on
                """;
            command.Parameters.AddWithValue("$from", from.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$through", through.ToString("O", CultureInfo.InvariantCulture));
            for (var i = 0; i < descriptors.Count; i++)
            {
                command.Parameters.AddWithValue($"$text{i}", descriptors[i]);
            }

            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                sightings.Add(new TransferSighting(DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture), reader.GetInt64(1), reader.GetString(2), false));
            }
        }

        sightings.AddRange(BankTransfers.Parse(ReadPreference(connection, BankTransfers.PreferenceKey)).Rows
            .Where(row => row.On >= from && row.On <= through && CheckingImport.IsSavingsTransfer(row.Description))
            .Select(row => new TransferSighting(row.On, row.Cents, row.Description, false, row.Id)));
        return TransferCheck.SavingsMoved(after, sightings);
    }

    /// <summary>Checking and card balances last set more than a week ago, in one line, or null.</summary>
    public string? GetStaleBalances(DateOnly today) => BudgetReport.StaleLine(GetBudgetAccounts(), today);

    /// <summary>
    /// Paychecks typed ("I got paid") on the day checking's balance was set, after the moment it was set, which the
    /// balance can't have held. Setting the balance again, the same day or later, leaves them out, so one is never
    /// counted on top of a balance that has it.
    /// </summary>
    private long LateTypedPay(BudgetAccount checking, DateOnly today)
    {
        if (checking.UpdatedOn > today || checking.SetAt is not { } setAt || DateOnly.FromDateTime(setAt.LocalDateTime) != checking.UpdatedOn)
        {
            return 0;
        }

        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT description, cents FROM checking_activity WHERE posted_on = $day AND import_key LIKE 'typed|%'";
        command.Parameters.AddWithValue("$day", checking.UpdatedOn.ToString("O", CultureInfo.InvariantCulture));
        var late = 0L;
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (BudgetMath.TypedPayAt(reader.GetString(0)) is { } typed && typed > setAt.LocalDateTime)
            {
                late += reader.GetInt64(1);
            }
        }

        return late;
    }

    /// <summary>The net of checking activity after one day, through another.</summary>
    private long CheckingActivity(DateOnly after, DateOnly through)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT COALESCE(SUM(cents), 0) FROM checking_activity WHERE posted_on > $after AND posted_on <= $through";
        command.Parameters.AddWithValue("$after", after.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", through.ToString("O", CultureInfo.InvariantCulture));
        return (long)command.ExecuteScalar()!;
    }

    /// <summary>
    /// Charges minus payments after one day, through another. A card row that matched a typed purchase counts here,
    /// since the typed one can't say which card it was on, and a second copy of an alert or CSV row doesn't.
    /// </summary>
    private long CardActivity(string account, DateOnly after, DateOnly through)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT COALESCE((SELECT SUM(i.amount_cents) FROM items i JOIN captures c ON c.id = i.capture_id
                             WHERE c.text = $source AND i.kind = 'Expense' AND i.canceled = 0 AND i.due_date > $after AND i.due_date <= $through
                               AND {OnCardSql("i")}), 0)
                 - COALESCE((SELECT SUM(cents) FROM card_payments
                             WHERE account = $account AND paid_on > $after AND paid_on <= $through), 0)
            """;
        command.Parameters.AddWithValue("$source", $"{SpendingRow.ImportedPrefix}{account}");
        command.Parameters.AddWithValue("$account", account);
        command.Parameters.AddWithValue("$after", after.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", through.ToString("O", CultureInfo.InvariantCulture));
        return (long)command.ExecuteScalar()!;
    }

    public IReadOnlyList<ScheduledItem> GetSchedule()
    {
        using var lease = Connect(out var connection);
        // A bill keeps the name of a card taken off the budget, so putting the card back puts the bill back on it. Until
        // then it comes out of checking, and reads that way.
        var cards = ReadBudgetAccounts(connection).Where(account => account.Kind == AccountKind.Card).Select(account => account.Name).ToHashSet(StringComparer.OrdinalIgnoreCase);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT label, amount_cents, days, earlier_on_weekend, pattern, anchor, id, account FROM budget_schedule ORDER BY id";

        var items = new List<ScheduledItem>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            items.Add(new ScheduledItem(
                reader.GetString(0),
                reader.GetInt64(1),
                reader.GetString(2).Split(',', StringSplitOptions.RemoveEmptyEntries).Select(int.Parse).ToArray(),
                reader.GetInt64(3) != 0,
                Enum.Parse<PayPattern>(reader.GetString(4)),
                reader.IsDBNull(5) ? null : DateOnly.Parse(reader.GetString(5), CultureInfo.InvariantCulture),
                reader.GetInt64(6),
                Account: reader.IsDBNull(7) || !cards.Contains(reader.GetString(7)) ? null : reader.GetString(7)));
        }

        var calendar = ReadPayCalendar();
        if (calendar.Count > 0)
        {
            items = items.Select(item => calendar.TryGetValue(item.Id, out var dates) ? item with { Dates = dates } : item).ToList();
        }

        return items;
    }

    /// <summary>Adds to the schedule. AddedOn is kept so a transfer isn't checked for dates before it was added.</summary>
    public void AddScheduledItem(ScheduledItem item, DateOnly? addedOn = null)
    {
        using var lease = Connect(out var connection);
        AddScheduledItem(connection, item, addedOn);
    }

    private static void AddScheduledItem(SqliteConnection connection, ScheduledItem item, DateOnly? addedOn = null)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO budget_schedule (label, amount_cents, days, earlier_on_weekend, pattern, anchor, account, added_on) VALUES ($label, $amount, $days, $earlier, $pattern, $anchor, $account, $added)";
        command.Parameters.AddWithValue("$added", (addedOn ?? DateOnly.FromDateTime(DateTime.Now)).ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$label", item.Label);
        command.Parameters.AddWithValue("$amount", item.AmountCents);
        command.Parameters.AddWithValue("$days", string.Join(',', item.Days));
        command.Parameters.AddWithValue("$earlier", item.EarlierOnWeekend ? 1 : 0);
        command.Parameters.AddWithValue("$pattern", item.Pattern.ToString());
        command.Parameters.AddWithValue("$anchor", (object?)item.Anchor?.ToString("O", CultureInfo.InvariantCulture) ?? DBNull.Value);
        command.Parameters.AddWithValue("$account", (object?)item.Account ?? DBNull.Value);
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Money moved to the brokerage after one day, through another: rows that read as the brokerage in a checking
    /// export, and in what bank sync saw leave checking. The same transfer in both counts once, and one whose deposit
    /// email was already added to the cushion is left out (<see cref="TransferCheck.CushionMoved"/>).
    /// </summary>
    private long CushionActivity(DateOnly after, DateOnly through)
    {
        using var lease = Connect(out var connection);
        return CushionActivity(connection, after, through);
    }

    /// <summary>
    /// The bank sync rows that raise the cushion today, by Teller's id: none without a cushion account, and none from
    /// before its balance was set.
    /// </summary>
    private IReadOnlySet<string> CushionBankSyncIds(DateOnly today)
    {
        if (GetBudgetAccounts().FirstOrDefault(account => account.Kind == AccountKind.Cushion) is not { } cushion)
        {
            return new HashSet<string>(StringComparer.Ordinal);
        }

        using var lease = Connect(out var connection);
        return CushionCounted(connection, cushion.UpdatedOn, today).Select(sighting => sighting.BankSyncId).OfType<string>().ToHashSet(StringComparer.Ordinal);
    }

    private static long CushionActivity(SqliteConnection connection, DateOnly after, DateOnly through) =>
        CushionCounted(connection, after, through).Sum(sighting => sighting.Cents);

    /// <summary>The rows <see cref="CushionActivity(DateOnly, DateOnly)"/> adds to the cushion.</summary>
    private static IReadOnlyList<TransferSighting> CushionCounted(SqliteConnection connection, DateOnly after, DateOnly through)
    {
        var rowsFrom = after.AddDays(-2 * CushionMatchDays);
        var sightings = new List<TransferSighting>();
        using (var command = connection.CreateCommand())
        {
            var descriptors = BankProfiles.Current.Brokerage.CheckingDescriptors;
            var anyDescriptor = descriptors.Count == 0 ? "0" : string.Join(" OR ", descriptors.Select((_, i) => $"instr(description, $text{i}) > 0"));
            command.CommandText = $"SELECT posted_on, -cents, description FROM checking_activity WHERE posted_on > $from AND posted_on <= $through AND ({anyDescriptor}) AND import_key NOT LIKE 'alert|%' ORDER BY posted_on";
            command.Parameters.AddWithValue("$from", rowsFrom.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$through", through.ToString("O", CultureInfo.InvariantCulture));
            for (var i = 0; i < descriptors.Count; i++)
            {
                command.Parameters.AddWithValue($"$text{i}", descriptors[i]);
            }
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                sightings.Add(new TransferSighting(DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture), reader.GetInt64(1), reader.GetString(2), false));
            }
        }

        // Teller writes its own wording, so bank sync rows match the brokerage ignoring case, as an import does.
        sightings.AddRange(BankTransfers.Parse(ReadPreference(connection, BankTransfers.PreferenceKey)).Rows
            .Where(row => row.Cents > 0 && row.On > rowsFrom && row.On <= through && CheckingImport.IsBrokerageDeposit(row.Description))
            .Select(row => new TransferSighting(row.On, row.Cents, row.Description, false, row.Id)));

        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT received_on, cents FROM brokerage_deposits WHERE received_on BETWEEN $from AND $through ORDER BY received_on, id";
            command.Parameters.AddWithValue("$from", after.AddDays(-3 * CushionMatchDays).ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$through", through.AddDays(CushionMatchDays).ToString("O", CultureInfo.InvariantCulture));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                sightings.Add(new TransferSighting(DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture), reader.GetInt64(1), "", true));
            }
        }

        return TransferCheck.CushionCounted(after, sightings);
    }

    /// <summary>Teaches which category a merchant belongs to, by text found in its name.</summary>
    public void SaveMerchantRule(string match, string category)
    {
        using var lease = Connect(out var connection);
        SaveMerchantRule(connection, match, category);
    }

    private static void SaveMerchantRule(SqliteConnection connection, string match, string category)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO merchant_rules (match, category) VALUES ($match, $category)
            ON CONFLICT (match) DO UPDATE SET category = excluded.category
            """;
        command.Parameters.AddWithValue("$match", match.ToLowerInvariant());
        command.Parameters.AddWithValue("$category", category);
        command.ExecuteNonQuery();
    }

    public IReadOnlyList<SpendingRow> GetSpending(DateOnly from, DateOnly through) => ReadSpending(from, through, newestFirst: false).ToList();

    /// <summary>The purchases in a date range, oldest first or newest first, read one at a time as they're asked for.</summary>
    private IEnumerable<SpendingRow> ReadSpending(DateOnly from, DateOnly through, bool newestFirst)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT {SpendDay}, i.title, i.amount_cents, CASE WHEN i.category = $none THEN $uncategorized ELSE COALESCE(i.category, $default) END, i.one_off, {RepaidSql("i")}, c.text, c.created_at, i.id
            FROM items i JOIN captures c ON c.id = i.capture_id
            WHERE i.kind = 'Expense' AND i.canceled = 0 AND i.amount_cents IS NOT NULL AND {SpentInRange}
              AND {CountedSql("i")}
            ORDER BY {(newestFirst ? "1 DESC, i.id DESC" : "1, i.id")}
            """;
        command.Parameters.AddWithValue("$default", BudgetMath.DefaultCategory);
        command.Parameters.AddWithValue("$none", BudgetMath.Uncategorized);
        command.Parameters.AddWithValue("$uncategorized", BudgetMath.UncategorizedLabel);
        command.Parameters.AddWithValue("$from", from.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", through.ToString("O", CultureInfo.InvariantCulture));

        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            var date = DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture);
            var source = SpendingRow.SourceOf(reader.GetString(6));
            var written = DateTimeOffset.TryParse(reader.GetString(7), CultureInfo.InvariantCulture, DateTimeStyles.None, out var stamp) ? stamp.LocalDateTime : (DateTime?)null;

            yield return new SpendingRow(
                date,
                reader.GetString(1),
                reader.GetInt64(2),
                reader.GetString(3),
                reader.GetInt64(4) != 0,
                reader.GetInt64(5),
                source,
                source == SpendingRow.TypedSource && written is { } at && DateOnly.FromDateTime(at) == date ? TimeOnly.FromDateTime(at) : null,
                reader.GetInt64(8));
        }
    }

    public IReadOnlyList<WaitItem> GetWaitList()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT description, price_cents, added_at, hours, reason, id FROM wait_list WHERE decision IS NULL ORDER BY added_at";

        var items = new List<WaitItem>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            items.Add(new WaitItem(
                reader.GetString(0),
                reader.GetInt64(1),
                DateTime.Parse(reader.GetString(2), CultureInfo.InvariantCulture),
                reader.GetInt32(3),
                reader.IsDBNull(4) ? null : reader.GetString(4),
                reader.GetInt64(5)));
        }

        return items;
    }

    /// <summary>Returns the new row's ID, for an Undo.</summary>
    public long AddWaitItem(string description, long priceCents, DateTime now, int hours = BudgetMath.WaitHours, string? reason = null)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO wait_list (description, price_cents, added_at, hours, reason) VALUES ($description, $price, $added, $hours, $reason) RETURNING id";
        command.Parameters.AddWithValue("$hours", hours);
        command.Parameters.AddWithValue("$reason", (object?)reason ?? DBNull.Value);
        command.Parameters.AddWithValue("$description", description);
        command.Parameters.AddWithValue("$price", priceCents);
        command.Parameters.AddWithValue("$added", FormatReminder(now));
        return (long)command.ExecuteScalar()!;
    }

    /// <summary>
    /// Undo for one just parked: it goes without a decision, so it doesn't count as bought or let go. Null when it has
    /// been decided or removed since.
    /// </summary>
    public string? RemoveWaitItem(long id)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "DELETE FROM wait_list WHERE id = $id AND decision IS NULL RETURNING description";
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteScalar() as string;
    }

    public IReadOnlyList<OtherIncome> GetOtherIncome(int year)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        // Payment app money answered as earned or given counts as income too.
        command.CommandText = $"""
            SELECT received_on, source, amount_cents FROM other_income WHERE substr(received_on, 1, 4) = $year
            UNION ALL
            SELECT * FROM ({MoneyIncomeSql}) WHERE substr(received_on, 1, 4) = $year
            ORDER BY 1
            """;
        command.Parameters.AddWithValue("$year", year.ToString(CultureInfo.InvariantCulture));

        var income = new List<OtherIncome>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            income.Add(new OtherIncome(DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture), reader.GetString(1), reader.GetInt64(2)));
        }

        return income;
    }

    public IReadOnlyList<CategoryDetail> GetCategoryDetails(DateOnly month, DateOnly today)
    {
        var last = month.AddMonths(1).AddDays(-1);
        var weekStart = BudgetMath.WeekStart(today);
        var from = weekStart < month ? weekStart : month;
        var through = today > last ? today : last;
        return BudgetReport.Categories(month, today, GetCategories(), GetSpending(from, through));
    }

    /// <summary>Feedback on recent months against the caps.</summary>
    public ReportSection GetSpendingReview(DateOnly today)
    {
        var from = new DateOnly(today.Year, today.Month, 1).AddMonths(-3);
        return BudgetCoach.Review(today, GetCategories(), GetSpending(from, today));
    }

    public string? GetSpendingTip(DateOnly today)
    {
        var from = new DateOnly(today.Year, today.Month, 1).AddMonths(-3);
        return BudgetCoach.Tip(today, GetCategories(), GetSpending(from, today));
    }

    /// <summary>Everything the Budget window shows.</summary>
    public IReadOnlyList<ReportSection> GetBudgetReport(DateOnly today)
    {
        var weekStart = BudgetMath.WeekStart(today);
        var monthStart = new DateOnly(today.Year, today.Month, 1);
        var from = weekStart < monthStart ? weekStart : monthStart;
        var rows = GetSpending(from, today).Where(row => row.Date >= monthStart || row.Date >= weekStart).ToList();
        var schedule = GetForecastSchedule(today);
        var received = GetPayDeposits();

        // The extras follow the day asked for, and use the time of day only when that day is today.
        var isToday = DateOnly.FromDateTime(DateTime.Now) == today;
        var now = isToday ? DateTime.Now : today.ToDateTime(TimeOnly.MinValue);
        var accounts = GetCurrentAccounts(today);

        // Working out today's budget is also when net worth is kept for the day, so the trend needs no job of its own.
        if (isToday)
        {
            RecordNetWorthSnapshot(today, accounts);
        }

        var transfers = GetTransferStatuses(today);
        return BudgetReport.Build(today, GetCategories(), rows, accounts, schedule, received, GetMoneyNumbers())
            .Concat(BudgetReport.Extras(now, GetWaitList(), schedule, GetOtherIncome(today.Year), received, transfers))
            .Append(TransferCheck.Section(transfers, CheckingExportThrough(), HasBrokerageDeposits(), GetBankTransfers().Through))
            .ToList();
    }

    /// <summary>
    /// Adds card purchases as finished expenses. The same purchase twice adds nothing. One already counted another
    /// way isn't counted again: an alert email and a CSV row for the same purchase on the same card, or one typed in
    /// within a couple of days at the same amount. Each counted purchase stands in for at most one row, and one
    /// whose merchant name matches is picked first.
    /// </summary>
    public ImportResult ImportTransactions(string account, IReadOnlyList<ImportedTransaction> transactions)
    {
        var waiting = GetWaitList().ToList();
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var result = ImportTransactions(connection, account, transactions, waiting);
        transaction.Commit();
        return result;
    }

    /// <summary>The import itself, inside the caller's write. The wait list is read beforehand, so nothing else opens meanwhile.</summary>
    /// <param name="fileCard">The bank profile's name for the card a file is for, which starts its keys whichever card it's filed under.</param>
    private static ImportResult ImportTransactions(SqliteConnection connection, string account, IReadOnlyList<ImportedTransaction> transactions, List<WaitItem> waiting, string? fileCard = null)
    {
        using var capture = connection.CreateCommand();
        capture.CommandText = "INSERT INTO captures (text, created_at, sorted_at) VALUES ($text, $now, $now) RETURNING id";
        capture.Parameters.AddWithValue("$text", $"{SpendingRow.ImportedPrefix}{account}");
        capture.Parameters.AddWithValue("$now", DateTimeOffset.Now.ToString("O", CultureInfo.InvariantCulture));
        var captureId = (long)capture.ExecuteScalar()!;

        var added = 0;
        var skipped = 0;
        var waitsResolved = 0;
        var keyed = transactions.Zip(ImportKeys(fileCard ?? account, transactions)).ToList();

        // Every new row is kept, so a match can be let go later. One that matched a purchase already counted is
        // kept out of the budget by its match. Merchant matches go first, so a row with only the amount in common
        // can't take a match another row fits better.
        var left = new List<(ImportedTransaction Row, string Key, long Id)>();
        foreach (var (row, (importKey, oldKey)) in keyed)
        {
            // Kept before under the key it had then, it's the same purchase, already counted.
            if (ImportExists(connection, importKey) || (oldKey is not null && ImportExists(connection, oldKey)))
            {
                skipped++;
                continue;
            }

            var id = InsertImported(connection, captureId, row, importKey);
            if (Absorb(connection, account, row, importKey, id, merchantOnly: true, backfill: false))
            {
                skipped++;
                continue;
            }

            left.Add((row, importKey, id));
        }

        foreach (var (row, importKey, id) in left)
        {
            if (Absorb(connection, account, row, importKey, id, merchantOnly: false, backfill: false))
            {
                skipped++;
                continue;
            }

            added++;

            // A parked purchase isn't spending yet, so this settles the wait without adding a second expense.
            if (WaitItem.MatchImport(waiting, row) is { } parked)
            {
                SettleWait(connection, parked.Id, "bought");
                waiting.Remove(parked);
                waitsResolved++;
            }
        }

        return new ImportResult(added, skipped, waitsResolved);
    }

    /// <summary>
    /// The key of each row: its own, or one made from its card and fields, with like rows numbered. OldKey is the key
    /// it had when its file's row read differently (<see cref="OldRead"/>), numbered among the rows that read alike then.
    /// </summary>
    private static List<(string Key, string? OldKey)> ImportKeys(string account, IReadOnlyList<ImportedTransaction> transactions)
    {
        var repeats = new Dictionary<string, int>();
        var oldRepeats = new Dictionary<string, int>();
        var keys = new List<(string, string?)>();
        foreach (var row in transactions)
        {
            var key = string.Create(CultureInfo.InvariantCulture, $"{account}|{row.Date:O}|{row.Description}|{row.AmountCents}");
            repeats[key] = repeats.GetValueOrDefault(key) + 1;
            var was = row.Old ?? new OldRead(row.Date, row.Description, row.AmountCents);
            var oldKey = string.Create(CultureInfo.InvariantCulture, $"{account}|{was.Date:O}|{was.Description}|{was.Cents}");
            oldRepeats[oldKey] = oldRepeats.GetValueOrDefault(oldKey) + 1;
            keys.Add(row.Key is not null ? (row.Key, null) : ($"{key}|{repeats[key]}", row.Old is null ? null : $"{oldKey}|{oldRepeats[oldKey]}"));
        }

        return keys;
    }

    private static long InsertImported(SqliteConnection connection, long captureId, ImportedTransaction row, string importKey)
    {
        using var insert = connection.CreateCommand();
        insert.CommandText = """
            INSERT INTO items (capture_id, kind, title, due_date, amount_cents, done, done_at, category, import_key)
            VALUES ($captureId, 'Expense', $title, $date, $amount, 1, $doneAt, $category, $key)
            RETURNING id
            """;
        insert.Parameters.AddWithValue("$captureId", captureId);
        insert.Parameters.AddWithValue("$title", row.Description);
        insert.Parameters.AddWithValue("$date", row.Date.ToString("O", CultureInfo.InvariantCulture));
        insert.Parameters.AddWithValue("$amount", row.AmountCents);
        insert.Parameters.AddWithValue("$doneAt", FormatReminder(DateTime.Now));
        // A bank's category only counts if a category here goes by it, or the purchase would sit outside every cap.
        var suggested = (row.SuggestedCategories ?? []).Select(name => FindCategoryName(connection, name)).FirstOrDefault(name => name is not null);
        insert.Parameters.AddWithValue("$category", MatchCategory(connection, row.Description) ?? suggested ?? Fallback(connection, row));
        insert.Parameters.AddWithValue("$key", importKey);
        return (long)insert.ExecuteScalar()!;
    }

    /// <summary>
    /// The Budget page's Set a card limit, for one card: its limit, and the days of the month its statement closes
    /// and its autopay comes out of checking. A field left empty keeps what the card has, and 0 or "none" clears a
    /// day. With only a limit, the reply is the same as setting it in Ask.
    /// </summary>
    public OpReply SetCardLimit(string? card, long? cents, DateOnly today, string? closeDay = null, string? autopayDay = null)
    {
        if (string.IsNullOrWhiteSpace(card))
        {
            return new OpReply("Which card?", true);
        }

        if (!CardDay.TryRead(closeDay, out var close))
        {
            return new OpReply("What day of the month does it close, such as 21?", true);
        }

        if (!CardDay.TryRead(autopayDay, out var autopay))
        {
            return new OpReply("What day of the month is autopay, such as 15?", true);
        }

        if (cents is <= 0 || (cents is null && close is null && autopay is null))
        {
            return new OpReply("What's the card's limit?", true);
        }

        if (close is null && autopay is null)
        {
            return new OpReply(ApplyBudgetOp(new BudgetOp(BudgetOpKind.SetLimit, card, cents, null), today));
        }

        if (FindAccount(card) is not { } found)
        {
            return new OpReply(BudgetAccount.Named(GetBudgetAccounts(), card) is { Count: > 1 } several
                ? $"Which account: {string.Join(", ", several.Select(account => account.Name))}?"
                : $"Couldn't update {card}");
        }

        SaveBudgetAccount(found with
        {
            LimitCents = cents ?? found.LimitCents,
            CloseDay = close is { } closes ? closes.Day : found.CloseDay,
            AutopayDay = autopay is { } pays ? pays.Day : found.AutopayDay,
        });
        return new OpReply(CardDay.Describe(found.Name, cents, close, autopay));
    }

    /// <summary>
    /// Applies a typed budget update, with what <see cref="UndoCategorizeMerchant"/> puts back when it was "Target was
    /// groceries", which can reach months back. Null for anything else.
    /// </summary>
    public (string Text, MerchantMove? Moved) ApplyTypedBudgetOp(BudgetOp op, DateOnly today) =>
        op is { Kind: BudgetOpKind.Categorize, Category: { } name } && GetCategories().FirstOrDefault(category => Same(category.Name, name)) is { } target
            ? Categorize(op.Name, target.Name)
            : (ApplyBudgetOp(op, today), null);

    /// <summary>Applies a typed budget update and returns what to tell the user.</summary>
    public string ApplyBudgetOp(BudgetOp op, DateOnly today)
    {
        switch (op.Kind)
        {
            case BudgetOpKind.SetCap when op.AmountCents is { } cents:
                var existing = GetCategories().FirstOrDefault(category => Same(category.Name, op.Name));
                SaveCategory(new BudgetCategory(existing?.Name ?? op.Name, cents, existing?.Period ?? BudgetPeriod.Month));
                return $"{existing?.Name ?? op.Name} budget is now {Briefing.Money(cents)} a month";

            case BudgetOpKind.SetPeriod when GetCategories().FirstOrDefault(category => Same(category.Name, op.Name)) is { } timed:
                return SetPeriod(timed, op.Category);

            case BudgetOpKind.RenameCategory when op.Category is { } newName && GetCategories().FirstOrDefault(category => Same(category.Name, op.Name)) is { } renamed:
                return RenameCategory(renamed.Name, newName);

            case BudgetOpKind.SetBalance when op.AmountCents is { } cents && FindAccount(op.Name) is { } account:
                SaveBudgetAccount(account with { BalanceCents = cents, UpdatedOn = today, SetAt = SetMoment(today) });
                return $"{account.Name} is now {Briefing.Money(cents)}";

            case BudgetOpKind.AddAccount when op.AmountCents is { } opening && Enum.TryParse<AccountKind>(op.Category, true, out var kind):
                return AddAccount(op.Name, kind, opening, today);

            case BudgetOpKind.SetLimit when op.AmountCents is { } cents && FindAccount(op.Name) is { } card:
                SaveBudgetAccount(card with { LimitCents = cents });
                return $"{card.Name} limit is now {Briefing.Money(cents)}";

            case BudgetOpKind.SetBalance or BudgetOpKind.SetLimit when op.AmountCents is not null && BudgetAccount.Named(GetBudgetAccounts(), op.Name) is { Count: > 1 } several:
                return $"Which account: {string.Join(", ", several.Select(account => account.Name))}?";

            case BudgetOpKind.Reimburse when op.AmountCents is { } cents:
                return Reimburse(op.Name, cents, today);

            case BudgetOpKind.Categorize when op.Category is { } name && GetCategories().FirstOrDefault(category => Same(category.Name, name)) is { } target:
                return Categorize(op.Name, target.Name).Text;

            case BudgetOpKind.AddWait when op.AmountCents is { } cents:
                var hours = Math.Min(op.Hours is > 0 ? op.Hours.Value : GetDefaultWaitHours(), BudgetMath.MaxWaitHours);
                AddWaitItem(op.Name, cents, DateTime.Now, hours, op.Reason);
                return $"{op.Name} is on the wait list for {hours} hours";

            case BudgetOpKind.ResolveWait:
                return ResolveWait(op.Name, op.Category ?? "decided");

            case BudgetOpKind.AddIncome when op.AmountCents is { } cents:
                AddIncome(op.Name, cents, today);
                return $"Logged {Briefing.Money(cents)} from {op.Name}. Set aside about {Briefing.Money((long)(cents * BudgetMath.FreelanceTaxShare))} for taxes";

            case BudgetOpKind.MarkOneOff:
                return MarkOneOff(op.Name, today);

            default:
                return $"Couldn't update {op.Name}";
        }
    }

    private const string SpendDay = "COALESCE(i.due_date, substr(c.created_at, 1, 10))";

    /// <summary>
    /// True for an expense i spent from $from through $through. The ones with a day in range, and the few with none, are
    /// found by index first, since SQLite can't use one for <see cref="SpendDay"/> and would read every item kept.
    /// </summary>
    private const string SpentInRange = $"""
        (i.id IN (SELECT id FROM items WHERE kind = 'Expense' AND due_date BETWEEN $from AND $through
                  UNION ALL SELECT id FROM items WHERE kind = 'Expense' AND due_date IS NULL)
         AND {SpendDay} BETWEEN $from AND $through)
        """;

    private static bool Same(string left, string right) => string.Equals(left.Trim(), right.Trim(), StringComparison.OrdinalIgnoreCase);

    /// <summary>A new account and its balance. The same name again sets that account's balance instead.</summary>
    private string AddAccount(string name, AccountKind kind, long cents, DateOnly today)
    {
        var trimmed = name.Trim();
        if (trimmed.Length == 0)
        {
            return "What's the account called?";
        }

        if (GetBudgetAccounts().FirstOrDefault(account => Same(account.Name, trimmed)) is { } existing)
        {
            SaveBudgetAccount(existing with { BalanceCents = cents, UpdatedOn = today, SetAt = SetMoment(today) });
            return $"{existing.Name} is now {Briefing.Money(cents)}";
        }

        // One write, so a savings goal's start can't be left behind the account it has to follow.
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var added = new BudgetAccount(trimmed, kind, cents, today, SetAt: SetMoment(today));
        SaveBudgetAccount(connection, added);
        StartGoalAfter(connection, added);
        transaction.Commit();
        return $"Added {trimmed} at {Briefing.Money(cents)}";
    }

    /// <summary>
    /// Takes an account off the budget, from Set a balance's Remove an account: one typed by mistake, a closed card,
    /// or the one bank sync made before Change pointed the bank at another. Only the balance goes. Its purchases,
    /// payments and bills stay, and a bill charged to a card that's gone counts against checking. A savings, cushion
    /// or invested account leaves a running savings goal's progress where it was. One a linked bank still counts as
    /// isn't removed, since the next sync would add it again. Removed is what <see cref="RestoreAccount"/> puts back.
    /// </summary>
    public (OpReply Reply, RemovedAccount? Removed) RemoveAccount(string? name, DateOnly today)
    {
        if (string.IsNullOrWhiteSpace(name))
        {
            return (new OpReply("Which account?", true), null);
        }

        if (FindAccount(name) is not { } account)
        {
            return (new OpReply(BudgetAccount.Named(GetBudgetAccounts(), name) is { Count: > 1 } several
                ? $"Which account: {string.Join(", ", several.Select(found => found.Name))}?"
                : $"There's no account called {name.Trim()}.", true), null);
        }

        if (Waypoint.Core.Budget.Teller.TellerSync.LinkedNames(GetPreference(Waypoint.Core.Budget.Teller.TellerSync.StateKey)).Contains(account.Name, StringComparer.OrdinalIgnoreCase))
        {
            return (new OpReply(LinkedAccounts.CantRemove(account.Name), true), null);
        }

        // What it holds today, the way the goal counts it, so taking it away leaves what's been saved as it was.
        var held = GetCurrentAccounts(today).FirstOrDefault(found => found.Name == account.Name)?.BalanceCents ?? account.BalanceCents;
        var bills = GetBills().Where(bill => bill.Account is { } card && Same(card, account.Name)).Select(bill => bill.Label).ToList();
        RemovedAccount removed;
        using (Connect(out var connection))
        using (var transaction = Begin(connection))
        {
            int position;
            using (var command = connection.CreateCommand())
            {
                command.CommandText = "DELETE FROM budget_accounts WHERE name = $name RETURNING position";
                command.Parameters.AddWithValue("$name", account.Name);
                if (command.ExecuteScalar() is not long at)
                {
                    return (new OpReply($"There's no account called {name.Trim()}.", true), null);
                }

                position = (int)at;
            }

            var goal = SavingsPlan.IsSavings(account) ? MoveGoalStart(connection, -held) : 0;
            removed = new RemovedAccount(account, position, -goal);
            transaction.Commit();
        }

        var counted = bills.Count == 0 ? "" : $" {Listed(bills)} now {(bills.Count == 1 ? "counts" : "count")} against checking.";
        return (new OpReply($"Removed {account.Name}. Its purchases stay.{counted}"), removed);
    }

    /// <summary>Undo for <see cref="RemoveAccount"/>: the account is back where it stood, with what it held.</summary>
    public OpReply RestoreAccount(RemovedAccount removed)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var account = removed.Account;
        if (ReadBudgetAccounts(connection).Any(found => Same(found.Name, account.Name)))
        {
            return new OpReply($"There's already an account called {account.Name}.");
        }

        SaveBudgetAccount(connection, account);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "UPDATE budget_accounts SET position = $position WHERE name = $name";
            command.Parameters.AddWithValue("$position", removed.Position);
            command.Parameters.AddWithValue("$name", account.Name);
            command.ExecuteNonQuery();
        }

        MoveGoalStart(connection, removed.GoalStartCents);
        transaction.Commit();
        return new OpReply($"Put {account.Name} back");
    }

    /// <summary>Names as a sentence lists them: "Rent", "Rent and Gym", "Rent, Gym and Phone plan".</summary>
    private static string Listed(IReadOnlyList<string> names) =>
        names.Count <= 1 ? string.Concat(names) : $"{string.Join(", ", names.Take(names.Count - 1))} and {names[^1]}";

    /// <summary>When a typed balance was set, kept only when it's set for today, since a time on another day means nothing.</summary>
    private static DateTimeOffset? SetMoment(DateOnly day) => DateOnly.FromDateTime(DateTime.Now) == day ? DateTimeOffset.Now : null;

    /// <summary>The account a name means, or null when there's none, or more than one it could be.</summary>
    private BudgetAccount? FindAccount(string name) => BudgetAccount.Named(GetBudgetAccounts(), name) is [var only] ? only : null;

    private string Reimburse(string merchant, long cents, DateOnly today)
    {
        using var lease = Connect(out var connection);
        return RecentCharge(connection, merchant, today.AddDays(-60), onlyCounted: false) is { } id && AddRepaid(connection, id, cents) is { } title
            ? $"Marked {Briefing.Money(cents)} repaid on {MerchantName.Clean(title)}"
            : $"Couldn't find a recent {merchant} charge";
    }

    private string MarkOneOff(string merchant, DateOnly today)
    {
        using var lease = Connect(out var connection);
        return RecentCharge(connection, merchant, today.AddDays(-90), onlyCounted: true) is { } id && SetOneOff(connection, id, true) is { } title
            ? $"{MerchantName.Clean(title)} won't count against your budgets"
            : $"Couldn't find a recent {merchant} charge";
    }

    /// <summary>
    /// The charge a ref names, when the sorter picked one out of several, or else the newest charge since
    /// <paramref name="from"/> whose name holds the merchant, which is what typing one means.
    /// </summary>
    private static long? RecentCharge(SqliteConnection connection, string merchant, DateOnly from, bool onlyCounted)
    {
        if (ItemRef.TryParse(merchant.Trim(), out var source, out var itemId))
        {
            return source == ItemSource.Capture ? itemId : null;
        }

        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT i.id, i.title FROM items i JOIN captures c ON c.id = i.capture_id
            WHERE i.kind = 'Expense' AND i.canceled = 0 AND ($all = 1 OR i.one_off = 0) AND {SpendDay} >= $from
              AND {CountedSql("i")}
            ORDER BY {SpendDay} DESC, i.id DESC
            """;
        command.Parameters.AddWithValue("$all", onlyCounted ? 0 : 1);
        command.Parameters.AddWithValue("$from", from.ToString("O", CultureInfo.InvariantCulture));
        return Naming(command, merchant).Select(id => (long?)id).FirstOrDefault();
    }

    /// <summary>
    /// The ids, from a query for ids and names, of the rows whose name holds a text in any case. SQLite's lower() only
    /// knows A to Z, so "CAFÉ" would never be found by "café" there. The phone's BudgetText.fold reads letters the same.
    /// </summary>
    private static IEnumerable<long> Naming(SqliteCommand command, string text)
    {
        var match = text.Trim().ToLowerInvariant();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (reader.GetString(1).ToLowerInvariant().Contains(match, StringComparison.Ordinal))
            {
                yield return reader.GetInt64(0);
            }
        }
    }

    /// <summary>Adds repaid money to one charge, never past what it cost. Returns its title, or null if it isn't a purchase.</summary>
    private static string? AddRepaid(SqliteConnection connection, long itemId, long cents)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            UPDATE items SET reimbursed_cents = MIN(amount_cents, reimbursed_cents + $cents)
            WHERE id = $id AND kind = 'Expense' AND canceled = 0
            RETURNING title
            """;
        command.Parameters.AddWithValue("$cents", cents);
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() as string;
    }

    private static string? SetOneOff(SqliteConnection connection, long itemId, bool oneOff)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE items SET one_off = $oneOff WHERE id = $id AND kind = 'Expense' AND canceled = 0 RETURNING title";
        command.Parameters.AddWithValue("$oneOff", oneOff ? 1 : 0);
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() as string;
    }

    /// <summary>Money paid back on one purchase, from its right-click menu. Typed repayments use the same update.</summary>
    public OpReply RecordRepayment(long itemId, long? cents)
    {
        if (cents is not > 0)
        {
            return new OpReply("How much was paid back?", true);
        }

        using var lease = Connect(out var connection);
        return AddRepaid(connection, itemId, cents.Value) is { } title
            ? new OpReply($"Marked {Briefing.Money(cents.Value)} repaid on {MerchantName.Clean(title)}")
            : new OpReply("Couldn't find that purchase");
    }

    /// <summary>
    /// What's recorded as repaid on one purchase, by Record repayment or typing. Payment app money answered as paying
    /// it back isn't part of it, since that's taken back by changing the answer. Null if it isn't a purchase.
    /// </summary>
    public long? GetRecordedRepayment(long itemId)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT reimbursed_cents FROM items WHERE id = $id AND kind = 'Expense' AND canceled = 0";
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() is long cents ? cents : null;
    }

    /// <summary>
    /// Sets what's recorded as repaid on one purchase, never past what it cost. It's how a repayment is undone: with
    /// what was recorded before it, or 0 for none.
    /// </summary>
    public OpReply SetRecordedRepayment(long itemId, long cents)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = """
            UPDATE items SET reimbursed_cents = MAX(0, MIN(COALESCE(amount_cents, 0), $cents))
            WHERE id = $id AND kind = 'Expense' AND canceled = 0
            RETURNING title, reimbursed_cents
            """;
        command.Parameters.AddWithValue("$cents", cents);
        command.Parameters.AddWithValue("$id", itemId);
        using var reader = command.ExecuteReader();
        if (!reader.Read())
        {
            return new OpReply("Couldn't find that purchase");
        }

        var name = MerchantName.Clean(reader.GetString(0));
        return new OpReply(reader.GetInt64(1) is > 0 and var kept
            ? $"{Briefing.Money(kept)} is marked repaid on {name}"
            : $"Nothing is marked repaid on {name} now");
    }

    /// <summary>
    /// Takes back what was recorded as repaid on one purchase, from its menu, so it counts in full again. Money from
    /// the payment app that was answered as paying it back stays, since changing that answer is what takes it back.
    /// </summary>
    public OpReply TakeBackRepayment(long itemId)
    {
        if (GetRecordedRepayment(itemId) is not { } recorded)
        {
            return new OpReply("Couldn't find that purchase");
        }

        if (recorded <= 0)
        {
            return new OpReply(RepaymentWords.NothingRecorded);
        }

        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE items SET reimbursed_cents = 0 WHERE id = $id AND kind = 'Expense' AND canceled = 0 RETURNING title";
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() is string title
            ? new OpReply($"Took back {Briefing.Money(recorded)} repaid on {MerchantName.Clean(title)}")
            : new OpReply("Couldn't find that purchase");
    }

    /// <summary>A one-off doesn't count against the caps. Turning it off counts it again.</summary>
    public OpReply MarkPurchaseOneOff(long itemId, bool oneOff = true)
    {
        using var lease = Connect(out var connection);
        if (SetOneOff(connection, itemId, oneOff) is not { } title)
        {
            return new OpReply("Couldn't find that purchase");
        }

        var name = MerchantName.Clean(title);
        return new OpReply(oneOff ? $"{name} won't count against your budgets" : $"{name} counts against your budgets again");
    }

    /// <summary>
    /// Takes one purchase off the budget, from its right-click menu. It's canceled the way any item is deleted, so
    /// undo can bring it back. An imported one keeps its import key, so the next CSV import or email poll still
    /// knows it and doesn't add it again. Null if there's no such purchase.
    /// </summary>
    public DeletedItem? DeletePurchase(long itemId, DateTime now)
    {
        StoredItem? purchase;
        using (Connect(out var connection))
        {
            purchase = FindItem(connection, ItemSource.Capture, itemId);
            if (purchase is not { Kind: ItemKind.Expense } || IsCanceled(connection, purchase))
            {
                return null;
            }
        }

        return DeleteItem(purchase, now);
    }

    /// <summary>
    /// Moves one purchase to a category, from its menu's Change category. Only that purchase moves and nothing is
    /// taught, so the merchant's other purchases, in this month and every other, stay where they are.
    /// </summary>
    public OpReply CategorizePurchase(long itemId, string category)
    {
        if (GetCategories().FirstOrDefault(found => Same(found.Name, category)) is not { } target)
        {
            return new OpReply($"There's no {category.Trim()} category");
        }

        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE items SET category = $category WHERE id = $id AND kind = 'Expense' RETURNING title";
        command.Parameters.AddWithValue("$category", target.Name);
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() is string title
            ? new OpReply($"Moved this {MerchantName.Clean(title)} purchase to {target.Name}")
            : new OpReply("Couldn't find that purchase");
    }

    /// <summary>
    /// Moves every purchase from one purchase's merchant to a category and teaches the merchant, the same as typing
    /// "Target was groceries". It's the menu's Change category for every one of a merchant, so it's asked for by
    /// name and says how many moved. The rule uses the merchant's clean name when the raw name holds it, so later
    /// charges with new store numbers still match. Moved is what <see cref="UndoCategorizeMerchant"/> puts back.
    /// </summary>
    public (OpReply Reply, MerchantMove? Moved) CategorizeMerchant(long itemId, string category)
    {
        if (GetCategories().FirstOrDefault(found => Same(found.Name, category)) is not { } target)
        {
            return (new OpReply($"There's no {category.Trim()} category"), null);
        }

        // The rule and the purchases it moves are one write, so a failure between can't leave a rule nothing follows.
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        string? title;
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT title FROM items WHERE id = $id AND kind = 'Expense'";
            command.Parameters.AddWithValue("$id", itemId);
            title = command.ExecuteScalar() as string;
        }

        if (title is null)
        {
            return (new OpReply("Couldn't find that purchase"), null);
        }

        var clean = MerchantName.Clean(title);
        var match = title.Contains(clean, StringComparison.OrdinalIgnoreCase) ? clean : title;
        var (oldRule, covered) = Categorize(connection, match, target.Name, itemId);
        transaction.Commit();

        var (text, moved) = MovedTo(clean, target.Name, match, oldRule, covered);
        return (new OpReply(text), moved);
    }

    /// <summary>
    /// Undo for <see cref="CategorizeMerchant"/>: each purchase goes back to its own category and the merchant to the
    /// rule it had, or to none. One moved somewhere else since then stays where it was put.
    /// </summary>
    public OpReply UndoCategorizeMerchant(MerchantMove moved)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "UPDATE items SET category = $old WHERE id = $id AND category = $category";
            command.Parameters.AddWithValue("$category", moved.Category);
            var id = command.Parameters.Add("$id", SqliteType.Integer);
            var old = command.Parameters.Add("$old", SqliteType.Text);
            foreach (var (itemId, category) in moved.Purchases)
            {
                id.Value = itemId;
                old.Value = (object?)category ?? DBNull.Value;
                command.ExecuteNonQuery();
            }
        }

        using (var command = connection.CreateCommand())
        {
            command.CommandText = moved.OldRuleCategory is null
                ? "DELETE FROM merchant_rules WHERE match = $match AND category = $category"
                : "UPDATE merchant_rules SET category = $old WHERE match = $match AND category = $category";
            command.Parameters.AddWithValue("$match", moved.Rule);
            command.Parameters.AddWithValue("$category", moved.Category);
            command.Parameters.AddWithValue("$old", (object?)moved.OldRuleCategory ?? DBNull.Value);
            command.ExecuteNonQuery();
        }

        transaction.Commit();
        return new OpReply($"{moved.Merchant} is back as it was");
    }

    /// <summary>
    /// A purchase typed into the Budget page's form. It's stored like a sorted note, so with no category picked
    /// the merchant rule places it. A category picked in the form wins over any merchant rule. One no rule places,
    /// or whose category isn't one of the budget's, is left under Uncategorized so the page asks for a category,
    /// rather than going quietly into Buffer.
    /// </summary>
    public OpReply AddExpense(string title, long? cents, string? category, DateOnly date, DateTime now)
    {
        var clean = title.Trim();
        if (clean.Length == 0)
        {
            return new OpReply("What was it for?", true);
        }

        if (cents is not > 0)
        {
            return new OpReply("How much was it?", true);
        }

        var chosen = string.IsNullOrWhiteSpace(category) ? null : GetCategories().FirstOrDefault(found => Same(found.Name, category))?.Name;

        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var captureId = InsertHandTyped(connection, clean, now);
        CompleteCapture(connection, captureId, [new SortedItem(ItemKind.Expense, clean, date, cents, Category: chosen ?? BudgetMath.Uncategorized)], null);
        if (chosen is not null)
        {
            using var command = connection.CreateCommand();
            command.CommandText = "UPDATE items SET category = $category WHERE capture_id = $captureId AND kind = 'Expense'";
            command.Parameters.AddWithValue("$category", chosen);
            command.Parameters.AddWithValue("$captureId", captureId);
            command.ExecuteNonQuery();
        }

        using var find = connection.CreateCommand();
        find.CommandText = "SELECT id FROM items WHERE capture_id = $captureId AND kind = 'Expense' LIMIT 1";
        find.Parameters.AddWithValue("$captureId", captureId);
        var itemId = find.ExecuteScalar() as long?;
        transaction.Commit();
        return new OpReply($"Added {Briefing.Money(cents.Value)} for {clean}", ItemId: itemId);
    }

    /// <summary>A new category from the Budget page. A cap is optional, and a weekly one keeps its monthly amount.</summary>
    public OpReply AddCategory(string name, long? monthlyCents, BudgetPeriod period)
    {
        var clean = name.Trim();
        if (clean.Length == 0)
        {
            return new OpReply("It needs a name.", true);
        }

        if (GetCategories().Any(found => Same(found.Name, clean)))
        {
            return new OpReply($"There's already a {clean} category.", true);
        }

        SaveCategory(new BudgetCategory(clean, monthlyCents, period));
        var cap = monthlyCents is { } cents ? $" with {Briefing.Money(cents)} a month" : "";
        return new OpReply($"Added {clean}{cap}");
    }

    /// <summary>Takes one purchase off the wait list, from its right-click menu, with what was decided.</summary>
    public OpReply ResolveWaitItem(long id, string decision)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE wait_list SET decision = $decision WHERE id = $id AND decision IS NULL RETURNING description";
        command.Parameters.AddWithValue("$decision", decision);
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteScalar() is string description
            ? new OpReply($"{description} is off the wait list")
            : new OpReply("That's already off the wait list");
    }

    private string ResolveWait(string name, string decision)
    {
        using var lease = Connect(out var connection);
        using var find = connection.CreateCommand();
        find.CommandText = "SELECT id, description FROM wait_list WHERE decision IS NULL ORDER BY added_at";
        if (Naming(find, name).Select(found => (long?)found).FirstOrDefault() is not { } id)
        {
            return $"Couldn't find {name} on the wait list";
        }

        SettleWait(connection, id, decision);
        return $"{name} is off the wait list";
    }

    private void AddIncome(string source, long cents, DateOnly today)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO other_income (received_on, source, amount_cents) VALUES ($date, $source, $amount)";
        command.Parameters.AddWithValue("$date", today.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$source", source);
        command.Parameters.AddWithValue("$amount", cents);
        command.ExecuteNonQuery();
    }

    private (string Text, MerchantMove Moved) Categorize(string merchant, string category)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var (oldRule, covered) = Categorize(connection, merchant, category);
        transaction.Commit();
        return MovedTo(merchant, category, merchant, oldRule, covered);
    }

    private static (string Text, MerchantMove Moved) MovedTo(string shown, string category, string match, string? oldRule, List<(long Id, string? Category, bool Counts)> covered) =>
        ($"{shown} now counts as {category} ({covered.Count(purchase => purchase.Counts)} moved)",
            new MerchantMove(shown, category, match.ToLowerInvariant(), oldRule, covered.Where(purchase => purchase.Category != category).Select(purchase => (purchase.Id, purchase.Category)).ToList()));

    /// <summary>
    /// Teaches a merchant its category and moves every purchase the rule covers, and <paramref name="also"/>. Returns
    /// the category the rule had, null for a new one, and each purchase it covers with the category it had. One that's
    /// deleted, or another copy of one already counted, moves too but doesn't count, since Budget doesn't show it.
    /// </summary>
    private static (string? OldRule, List<(long Id, string? Category, bool Counts)> Covered) Categorize(SqliteConnection connection, string merchant, string category, long? also = null)
    {
        string? oldRule;
        using (var had = connection.CreateCommand())
        {
            had.CommandText = "SELECT category FROM merchant_rules WHERE match = $match";
            had.Parameters.AddWithValue("$match", merchant.ToLowerInvariant());
            oldRule = had.ExecuteScalar() as string;
        }

        SaveMerchantRule(connection, merchant, category);

        var rule = merchant.Trim().ToLowerInvariant();
        var found = new List<(long Id, string? Category, bool Counts)>();
        using (var find = connection.CreateCommand())
        {
            find.CommandText = $"SELECT i.id, i.title, i.category, i.canceled = 0 AND {CountedSql("i")} FROM items i WHERE i.kind = 'Expense'";
            using var reader = find.ExecuteReader();
            while (reader.Read())
            {
                if (reader.GetInt64(0) == also || MerchantName.RuleCovers(reader.GetString(1).ToLowerInvariant(), rule))
                {
                    found.Add((reader.GetInt64(0), reader.IsDBNull(2) ? null : reader.GetString(2), reader.GetBoolean(3)));
                }
            }
        }

        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE items SET category = $category WHERE id = $id";
        command.Parameters.AddWithValue("$category", category);
        var id = command.Parameters.Add("$id", SqliteType.Integer);
        foreach (var purchase in found)
        {
            id.Value = purchase.Id;
            command.ExecuteNonQuery();
        }

        return (oldRule, found);
    }

    /// <summary>
    /// For an imported purchase no rule or bank category placed. Eating out goes in a food category if there is one,
    /// and is otherwise left uncategorized, never put in Buffer. A grocery store goes in a groceries category if there
    /// is one. Anything else goes in Buffer as before.
    /// </summary>
    private static string Fallback(SqliteConnection connection, ImportedTransaction row)
    {
        var eatingOut = row.Restaurant || (row.SuggestedCategories is null && RestaurantPurchases.LooksLikeRestaurant(row.Description));
        var grocery = !row.Restaurant && GroceryPurchases.LooksLikeGrocery(row.Description);
        if (!eatingOut && !grocery)
        {
            return BudgetMath.DefaultCategory;
        }

        var names = CategoryNames(connection);
        return eatingOut
            ? RestaurantPurchases.FoodCategory(names) ?? BudgetMath.Uncategorized
            : GroceryPurchases.GroceryCategory(names) ?? BudgetMath.DefaultCategory;
    }

    private static List<string> CategoryNames(SqliteConnection connection)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT name FROM budget_categories ORDER BY name";
        var names = new List<string>();
        using (var reader = command.ExecuteReader())
        {
            while (reader.Read())
            {
                names.Add(reader.GetString(0));
            }
        }

        return names;
    }

    /// <summary>
    /// The merchant rule that covers a title (<see cref="MerchantName.RuleCovers"/>), the longest first. Rules are
    /// kept in .NET's lower case, so the title is read that way too.
    /// </summary>
    private static string? MatchCategory(SqliteConnection connection, string title)
    {
        var lower = title.ToLowerInvariant();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT match, category FROM merchant_rules ORDER BY length(match) DESC";
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (MerchantName.RuleCovers(lower, reader.GetString(0)))
            {
                return reader.GetString(1);
            }
        }

        return null;
    }
}
