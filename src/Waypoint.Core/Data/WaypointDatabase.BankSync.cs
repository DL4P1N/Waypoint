using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;

namespace Waypoint.Core.Data;

/// <summary>One transaction from bank sync: the bank's own ID, whether it's still pending, and the purchase it reads as.</summary>
public sealed record BankRow(string Id, bool Pending, ImportedTransaction Row);

/// <summary>
/// Where bank sync lands. Purchases go in as imported expenses, the same as alert emails and CSV rows, under a key
/// made from the bank's transaction ID, so the same one read again adds nothing and one that also came by email or
/// CSV counts once. Balances are set the way a checking alert sets one, and card payments the way an export adds them.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>Starts the key of every row from bank sync.</summary>
    public const string BankKeyPrefix = "teller|";

    private const string BankPendingPrefix = "teller|pending|";

    // A pending charge that posts under a new ID lands within a few days of it, often on the day it posted.
    private const int PendingMatchDays = 5;

    /// <summary>The key a bank row is kept under. A pending one has its own, so it can be told apart once it posts.</summary>
    public static string BankKey(string id, bool pending) => pending ? $"{BankPendingPrefix}{id}" : $"{BankKeyPrefix}{id}";

    /// <summary>
    /// Adds purchases from bank sync to one account, in one write. Pending ones are added straight away, as an alert
    /// email would be. When one posts under the same ID, or under a new ID at the same amount within a few days of a
    /// pending one that's gone from the bank, the row already kept is moved over to it, so it isn't counted twice. A
    /// pending one the bank no longer lists, dated on or after <paramref name="windowFrom"/> (the first day the bank
    /// was asked about), was dropped or declined, so it's taken off the budget.
    /// </summary>
    public ImportResult ImportBankPurchases(string account, IReadOnlyList<BankRow> rows, DateOnly windowFrom)
    {
        var waiting = GetWaitList().ToList();
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var fetched = rows.Select(row => row.Id).ToHashSet(StringComparer.Ordinal);
        var vanished = StoredPending(connection, account)
            .Where(stored => !fetched.Contains(stored.Key[BankPendingPrefix.Length..]) && stored.Date >= windowFrom)
            .ToList();

        var fresh = new List<ImportedTransaction>();
        var posted = new List<BankRow>();
        var skipped = 0;
        foreach (var row in rows)
        {
            var postedKey = BankKey(row.Id, pending: false);
            var pendingKey = BankKey(row.Id, pending: true);
            if (ImportExists(connection, postedKey))
            {
                skipped++;
                continue;
            }

            if (row.Pending)
            {
                if (ImportExists(connection, pendingKey))
                {
                    skipped++;
                }
                else
                {
                    fresh.Add(row.Row with { Key = pendingKey });
                }

                continue;
            }

            if (ImportExists(connection, pendingKey))
            {
                Rekey(connection, pendingKey, postedKey, row.Row.AmountCents);
                skipped++;
                continue;
            }

            posted.Add(row);
        }

        foreach (var row in posted)
        {
            var key = BankKey(row.Id, pending: false);
            var partner = vanished
                .Where(stored => stored.Cents == row.Row.AmountCents && Math.Abs(stored.Date.DayNumber - row.Row.Date.DayNumber) <= PendingMatchDays)
                .OrderBy(stored => Math.Abs(stored.Date.DayNumber - row.Row.Date.DayNumber))
                .FirstOrDefault();
            if (partner is not null)
            {
                Rekey(connection, partner.Key, key, row.Row.AmountCents);
                vanished.Remove(partner);
                skipped++;
                continue;
            }

            fresh.Add(row.Row with { Key = key });
        }

        // An empty answer drops nothing, so a bank that lists nothing for a moment can't take pending charges away.
        foreach (var dropped in rows.Count == 0 ? [] : vanished)
        {
            DropPending(connection, dropped.Id, dropped.Key);
        }

        var result = ImportTransactions(connection, account, fresh, waiting);
        transaction.Commit();
        return result with { Skipped = result.Skipped + skipped };
    }

    private sealed record PendingRow(long Id, string Key, DateOnly Date, long Cents);

    private static List<PendingRow> StoredPending(SqliteConnection connection, string account)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT i.id, i.import_key, i.due_date, i.amount_cents FROM items i JOIN captures c ON c.id = i.capture_id
            WHERE c.text = $source AND i.kind = 'Expense' AND i.canceled = 0 AND substr(i.import_key, 1, length($prefix)) = $prefix
            """;
        command.Parameters.AddWithValue("$source", $"{SpendingRow.ImportedPrefix}{account}");
        command.Parameters.AddWithValue("$prefix", BankPendingPrefix);
        var rows = new List<PendingRow>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            rows.Add(new PendingRow(reader.GetInt64(0), reader.GetString(1), DateOnly.Parse(reader.GetString(2), CultureInfo.InvariantCulture), reader.GetInt64(3)));
        }

        return rows;
    }

    /// <summary>
    /// Moves a kept row over to the key it posted under, at the amount it posted for, such as a meal with the tip
    /// added. Its date, name, and category stay as they were, and so does anything it was matched with.
    /// </summary>
    private static void Rekey(SqliteConnection connection, string from, string to, long cents)
    {
        using var item = connection.CreateCommand();
        item.CommandText = "UPDATE items SET import_key = $to, amount_cents = $cents WHERE import_key = $from";
        item.Parameters.AddWithValue("$from", from);
        item.Parameters.AddWithValue("$to", to);
        item.Parameters.AddWithValue("$cents", cents);
        item.ExecuteNonQuery();

        using var match = connection.CreateCommand();
        match.CommandText = "UPDATE import_matches SET import_key = $to WHERE import_key = $from";
        match.Parameters.AddWithValue("$from", from);
        match.Parameters.AddWithValue("$to", to);
        match.ExecuteNonQuery();
    }

    /// <summary>
    /// Takes a pending charge the bank dropped off the budget. Rows it stood in for count again, since they're no
    /// longer covered by it.
    /// </summary>
    private static void DropPending(SqliteConnection connection, long itemId, string key)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            UPDATE items SET canceled = 1 WHERE id = $id;
            DELETE FROM import_matches WHERE (item_id = $id AND typed = 0) OR import_key = $key;
            """;
        command.Parameters.AddWithValue("$id", itemId);
        command.Parameters.AddWithValue("$key", key);
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Records card payments from bank sync, keyed by the bank's ID. One already known, from an export or a checking
    /// alert, or from the other side of the same payment (checking's row and the card's), isn't added again.
    /// Returns how many were added.
    /// </summary>
    public int AddBankCardPayments(string account, IReadOnlyList<(string Id, ImportedTransaction Payment)> payments)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var added = 0;
        foreach (var (id, payment) in payments)
        {
            var key = BankKey(id, pending: false);
            using (var exists = connection.CreateCommand())
            {
                exists.CommandText = "SELECT COUNT(*) FROM card_payments WHERE import_key = $key";
                exists.Parameters.AddWithValue("$key", key);
                if ((long)exists.ExecuteScalar()! > 0)
                {
                    continue;
                }
            }

            if (PaymentSeen(connection, account, payment, key))
            {
                continue;
            }

            using var command = connection.CreateCommand();
            command.CommandText = "INSERT OR IGNORE INTO card_payments (import_key, account, paid_on, cents) VALUES ($key, $account, $date, $cents)";
            command.Parameters.AddWithValue("$key", key);
            command.Parameters.AddWithValue("$account", account);
            command.Parameters.AddWithValue("$date", payment.Date.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$cents", payment.AmountCents);
            added += command.ExecuteNonQuery();
        }

        transaction.Commit();
        return added;
    }

    /// <summary>
    /// Sets an account's balance from bank sync, as of <paramref name="at"/>, keeping its limit and days. An account
    /// that isn't here yet is added. Like a balance typed in, it already holds everything up to that moment, so only
    /// later activity is added to it. Read and saved in one write, so a balance saved from the Budget page meanwhile
    /// isn't mixed with it.
    /// </summary>
    public void SetBalanceFromBank(string name, AccountKind kind, long cents, DateTimeOffset at)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var on = DateOnly.FromDateTime(at.LocalDateTime);
        var existing = ReadBudgetAccounts(connection).FirstOrDefault(account => Same(account.Name, name));
        var account = existing is null
            ? new BudgetAccount(name.Trim(), kind, cents, on, SetAt: at)
            : existing with { BalanceCents = cents, UpdatedOn = on, SetAt = at };
        SaveBudgetAccount(connection, account);
        transaction.Commit();
    }
}
