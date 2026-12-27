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

    // One the bank dropped, apart from one the person deleted, which stays deleted if the bank lists it again.
    private const string BankDroppedPrefix = "teller|dropped|";

    // A pending charge that posts under a new ID lands within a few days of it, often on the day it posted.
    private const int PendingMatchDays = 5;

    /// <summary>The key a bank row is kept under. A pending one has its own, so it can be told apart once it posts.</summary>
    public static string BankKey(string id, bool pending) => pending ? $"{BankPendingPrefix}{id}" : $"{BankKeyPrefix}{id}";

    /// <summary>
    /// Adds purchases from bank sync to one account, in one write. Pending ones are added straight away, as an alert
    /// email would be. When one posts under the same ID, or under a new ID at the same amount within a few days of a
    /// pending one that's gone from the bank, the row already kept is moved over to it, so it isn't counted twice. A
    /// pending one the bank no longer lists, dated on or after <paramref name="windowFrom"/> (the first day the bank
    /// was asked about), was dropped or declined, so it's taken off the budget. If the bank lists it again, it counts again.
    /// A pending one the person deleted stays deleted when it posts, under the same ID or a new one: under a new ID the
    /// posted row takes the deleted one's place when the amount, the days and the merchant's name all fit.
    /// </summary>
    /// <param name="elsewhere">
    /// The IDs of pending charges on other bank accounts, which this one's list never has. Null when those of an account that
    /// counts as this same one aren't known, such as while it can't be read. Then only one in
    /// <paramref name="own"/> is taken as dropped, since any other missing here may still be pending there, but a posted
    /// row still takes the place of a missing pending one it fits, so it isn't counted twice.
    /// </param>
    /// <param name="own">
    /// The IDs of pending charges this same bank account listed last time, which are its own for certain. They're looked
    /// after wherever they were kept, since it may have counted as another account then.
    /// </param>
    public ImportResult ImportBankPurchases(string account, IReadOnlyList<BankRow> rows, DateOnly windowFrom, IReadOnlyCollection<string>? elsewhere, IReadOnlyCollection<string>? own = null)
    {
        var waiting = GetWaitList().ToList();
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var fetched = rows.Select(row => row.Id).ToHashSet(StringComparer.Ordinal);
        var vanished = StoredPending(connection, account, own)
            .Where(stored => stored.Key[BankPendingPrefix.Length..] is var id && !fetched.Contains(id) && elsewhere?.Contains(id) != true && stored.Date >= windowFrom)
            .ToList();

        // Pending charges the person deleted that the bank no longer lists. One of them posting under a new ID is
        // the same purchase, so it mustn't come back as a new one.
        var deleted = StoredPending(connection, account, own, deleted: true)
            .Where(stored => stored.Key[BankPendingPrefix.Length..] is var id && !fetched.Contains(id) && elsewhere?.Contains(id) != true && stored.Date >= windowFrom)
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

            if (ImportExists(connection, $"{BankDroppedPrefix}{row.Id}"))
            {
                Restore(connection, account, $"{BankDroppedPrefix}{row.Id}", row.Row with { Key = BankKey(row.Id, row.Pending) });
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

        // The name has to fit as well for a deleted one, since a wrong match would hide a purchase rather than keep one.
        foreach (var (row, partner) in Pair(posted, vanished, sameName: false).Concat(Pair(posted, deleted, sameName: true)))
        {
            Rekey(connection, partner.Key, BankKey(row.Id, pending: false), row.Row.AmountCents);
            skipped++;
        }

        fresh.AddRange(posted.Select(row => row.Row with { Key = BankKey(row.Id, pending: false) }));

        // An empty answer drops nothing, so a bank that lists nothing for a moment can't take pending charges away.
        // Nor is one dropped while another account's pending charges aren't known, since it may be one of those, unless
        // this account listed it itself: a charge is only ever on one bank account.
        foreach (var dropped in rows.Count == 0 ? [] : vanished.Where(stored => elsewhere is not null || own?.Contains(stored.Key[BankPendingPrefix.Length..]) == true))
        {
            DropPending(connection, dropped);
        }

        var result = ImportTransactions(connection, account, fresh, waiting);
        transaction.Commit();
        return result with { Skipped = result.Skipped + skipped };
    }

    /// <summary>
    /// Matches posted rows to missing pending ones at the same amount within a few days, and takes the matched ones out
    /// of both lists. The best fit goes first, whatever order the bank lists them in: the same merchant, then the nearest
    /// day, then the one that posted after rather than before.
    /// </summary>
    private static List<(BankRow Row, PendingRow Partner)> Pair(List<BankRow> posted, List<PendingRow> pending, bool sameName)
    {
        var fits = from row in posted
                   from stored in pending
                   let days = row.Row.Date.DayNumber - stored.Date.DayNumber
                   where stored.Cents == row.Row.AmountCents && Math.Abs(days) <= PendingMatchDays
                   let isSame = MerchantName.Same(stored.Title, row.Row.Description)
                   where isSame || !sameName
                   orderby isSame descending, Math.Abs(days), days < 0
                   select (Row: row, Partner: stored);
        var pairs = new List<(BankRow Row, PendingRow Partner)>();
        foreach (var (row, partner) in fits.ToList())
        {
            if (posted.Contains(row) && pending.Contains(partner))
            {
                posted.Remove(row);
                pending.Remove(partner);
                pairs.Add((row, partner));
            }
        }

        return pairs;
    }

    private sealed record PendingRow(long Id, string Key, DateOnly Date, long Cents, string Title);

    /// <summary>
    /// The pending charges kept for an account, and those in <paramref name="own"/> kept for any other: the ones that
    /// count, or with <paramref name="deleted"/> the ones the person deleted. One the bank dropped has a key of its own, so it's in neither.
    /// </summary>
    private static List<PendingRow> StoredPending(SqliteConnection connection, string account, IReadOnlyCollection<string>? own, bool deleted = false)
    {
        using var command = connection.CreateCommand();
        var keys = (own ?? []).Select((id, index) => (Name: $"$own{index}", Key: BankKey(id, pending: true))).ToList();
        command.CommandText = $"""
            SELECT i.id, i.import_key, i.due_date, i.amount_cents, i.title FROM items i JOIN captures c ON c.id = i.capture_id
            WHERE (c.text = $source OR i.import_key IN ({string.Join(", ", keys.Select(key => key.Name))})) AND i.kind = 'Expense' AND i.canceled = $canceled AND substr(i.import_key, 1, length($prefix)) = $prefix
            """;
        command.Parameters.AddWithValue("$source", $"{SpendingRow.ImportedPrefix}{account}");
        command.Parameters.AddWithValue("$prefix", BankPendingPrefix);
        command.Parameters.AddWithValue("$canceled", deleted ? 1 : 0);
        foreach (var (name, key) in keys)
        {
            command.Parameters.AddWithValue(name, key);
        }

        var rows = new List<PendingRow>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            rows.Add(new PendingRow(reader.GetInt64(0), reader.GetString(1), DateOnly.Parse(reader.GetString(2), CultureInfo.InvariantCulture), reader.GetInt64(3), reader.GetString(4)));
        }

        return rows;
    }

    /// <summary>
    /// Moves a kept row over to the key it posted under, at the amount it posted for, such as a meal with the tip
    /// added. Its date, name, and category stay as they were, and so does anything it was matched with. A purchase it
    /// was matched with is the one spending counts, so that one takes the posted amount too, and keeps its own name,
    /// category and what was paid back. One whose amount no longer equals the pending amount was changed by the
    /// person since, and is left as they have it.
    /// </summary>
    private static void Rekey(SqliteConnection connection, string from, string to, long cents)
    {
        using var counted = connection.CreateCommand();
        counted.CommandText = """
            UPDATE items SET amount_cents = $cents
            WHERE kind = 'Expense' AND canceled = 0
              AND id IN (SELECT item_id FROM import_matches WHERE import_key = $from)
              AND amount_cents = (SELECT amount_cents FROM items WHERE import_key = $from)
            """;
        counted.Parameters.AddWithValue("$from", from);
        counted.Parameters.AddWithValue("$cents", cents);
        counted.ExecuteNonQuery();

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
    private static void DropPending(SqliteConnection connection, PendingRow dropped)
    {
        using var command = connection.CreateCommand();
        command.CommandText = """
            UPDATE items SET canceled = 1, import_key = $dropped WHERE id = $id;
            DELETE FROM import_matches WHERE (item_id = $id AND typed = 0) OR import_key = $key;
            """;
        command.Parameters.AddWithValue("$id", dropped.Id);
        command.Parameters.AddWithValue("$key", dropped.Key);
        command.Parameters.AddWithValue("$dropped", $"{BankDroppedPrefix}{dropped.Key[BankPendingPrefix.Length..]}");
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Counts a dropped charge again, since the bank lists it after all, at the amount it's listed at now. The same
    /// purchase may have come another way meanwhile, such as a card file, so it's matched the way a new row is.
    /// </summary>
    private static void Restore(SqliteConnection connection, string account, string droppedKey, ImportedTransaction row)
    {
        Rekey(connection, droppedKey, row.Key!, row.AmountCents);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE items SET canceled = 0 WHERE import_key = $key";
        command.Parameters.AddWithValue("$key", row.Key!);
        command.ExecuteNonQuery();
        if (!Absorb(connection, account, row, row.Key!, long.MaxValue, merchantOnly: true, backfill: false))
        {
            Absorb(connection, account, row, row.Key!, long.MaxValue, merchantOnly: false, backfill: false);
        }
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
        if (existing is null)
        {
            StartGoalAfter(connection, account);
        }

        transaction.Commit();
    }
}
