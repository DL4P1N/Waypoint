using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;

namespace Waypoint.Core.Data;

/// <summary>
/// Whether scheduled savings transfers and investing purchases happened, from checking exports, what bank sync saw
/// leave checking, and brokerage deposit emails already read. Nothing new is fetched for it.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>Held while the bank sync transfers preference is read and written back, so two writers don't lose a row or a told mark.</summary>
    private readonly object _bankTransfersGate = new();

    private void CreateTransferTables()
    {
        Execute("""
            CREATE TABLE IF NOT EXISTS brokerage_deposits (
                id INTEGER PRIMARY KEY,
                received_on TEXT NOT NULL,
                cents INTEGER NOT NULL
            );
            """);

        // The email a deposit was read from, so reading it again after a crash doesn't count it twice.
        AddColumnIfMissing("brokerage_deposits", "message_id", "TEXT");
        Execute("CREATE UNIQUE INDEX IF NOT EXISTS brokerage_deposits_message ON brokerage_deposits (message_id) WHERE message_id IS NOT NULL");
    }

    /// <summary>Keeps a brokerage deposit read from email, so a scheduled transfer can be matched to it later.</summary>
    public void RecordBrokerageDeposit(long cents, DateOnly on)
    {
        using var lease = Connect(out var connection);
        RecordBrokerageDeposit(connection, cents, on, null);
    }

    /// <summary>False when the email with this id was already kept.</summary>
    private static bool RecordBrokerageDeposit(SqliteConnection connection, long cents, DateOnly on, string? messageId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT OR IGNORE INTO brokerage_deposits (received_on, cents, message_id) VALUES ($on, $cents, $message)";
        command.Parameters.AddWithValue("$on", on.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$cents", cents);
        command.Parameters.AddWithValue("$message", (object?)messageId ?? DBNull.Value);
        return command.ExecuteNonQuery() > 0;
    }

    public IReadOnlyList<TransferStatus> GetTransferStatuses(DateOnly today) =>
        TransferCheck.Check(today, GetSchedule(), GetScheduleAddedOn(), GetTransferSightings(today.AddDays(-TransferCheck.LookBackDays - 7)), CheckingExportThrough());

    public ReportSection GetTransferSection(DateOnly today) =>
        TransferCheck.Section(GetTransferStatuses(today), CheckingExportThrough(), HasBrokerageDeposits(), GetBankTransfers().Through);

    private BankTransfers GetBankTransfers() => BankTransfers.Parse(GetPreference(BankTransfers.PreferenceKey));

    /// <summary>
    /// Keeps what a bank sync saw leave checking through <paramref name="through"/>, so a scheduled transfer can be
    /// matched to it here and, once it syncs, on the phone. What it saw still waiting to leave takes the place of what
    /// was waiting before, or is kept when it isn't given.
    /// </summary>
    public void RecordBankTransfers(IReadOnlyList<BankTransferRow> rows, DateOnly through, IReadOnlyList<BankPendingRow>? pending = null)
    {
        lock (_bankTransfersGate)
        {
            // Written only when it changed, so a sync that saw nothing new sends the phone nothing.
            var before = GetPreference(BankTransfers.PreferenceKey);
            var after = BankTransfers.Parse(before).With(rows, through, BankTransfersMoveFrom(), pending).ToJson();
            if (after != before)
            {
                SetPreference(BankTransfers.PreferenceKey, after);
            }
        }
    }

    /// <summary>
    /// The first day whose bank sync rows the cushion or the first savings account is still worked out from: the day
    /// the older of their balances was set, less the days before it that <see cref="CushionCounted"/> and
    /// <see cref="SavingsActivity"/> read to pair up the same money. Null with neither account.
    /// </summary>
    private DateOnly? BankTransfersMoveFrom()
    {
        var accounts = GetBudgetAccounts();
        return accounts.Where(account => account.Kind == AccountKind.Cushion)
            .Concat(accounts.Where(account => account.Kind == AccountKind.Savings).Take(1))
            .Select(account => (DateOnly?)account.UpdatedOn.AddDays(-2 * CushionMatchDays))
            .Min();
    }

    /// <summary>
    /// Transfers bank sync has just confirmed and that haven't been announced: ones it saw leave checking in the last
    /// few days, not ones a checking export already showed, and only ones that raise the cushion, as the brokerage's
    /// deposit emails were the only ones that ever said so. A confirmed transfer to savings says nothing. Each is marked
    /// told, so it's returned once.
    /// </summary>
    public IReadOnlyList<TransferStatus> TakeTransferAlerts(DateOnly today)
    {
        lock (_bankTransfersGate)
        {
            var kept = GetBankTransfers();
            var told = kept.Rows.Where(row => row.Told).Select(row => row.Id).ToHashSet(StringComparer.Ordinal);
            var cushion = CushionBankSyncIds(today);
            var alerts = GetTransferStatuses(today)
                .Where(status => status.State == TransferState.Confirmed
                    && status.Seen is { BankSyncId: { } id } seen
                    && !told.Contains(id)
                    && cushion.Contains(id)
                    && seen.Date >= today.AddDays(-TransferCheck.AlertDays))
                .ToList();
            if (alerts.Count > 0)
            {
                var ids = alerts.Select(status => status.Seen!.BankSyncId!).ToHashSet(StringComparer.Ordinal);
                var marked = kept with { Rows = kept.Rows.Select(row => ids.Contains(row.Id) ? row with { Told = true } : row).ToList() };
                SetPreference(BankTransfers.PreferenceKey, marked.ToJson());
            }

            return alerts;
        }
    }

    /// <summary>When each schedule entry was added, for the ones added since that was kept.</summary>
    private IReadOnlyDictionary<long, DateOnly> GetScheduleAddedOn()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT id, added_on FROM budget_schedule WHERE added_on IS NOT NULL";

        var added = new Dictionary<long, DateOnly>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (DateOnly.TryParse(reader.GetString(1), CultureInfo.InvariantCulture, out var day))
            {
                added[reader.GetInt64(0)] = day;
            }
        }

        return added;
    }

    /// <summary>
    /// Money leaving checking in an export or seen by bank sync, and brokerage deposits from email. A typed paycheck isn't an export, and
    /// neither is a card payment read off a checking alert.
    /// </summary>
    private IReadOnlyList<TransferSighting> GetTransferSightings(DateOnly from)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT posted_on, -cents, description, 0 FROM checking_activity
            WHERE cents < 0 AND posted_on >= $from AND import_key NOT LIKE 'typed|%' AND import_key NOT LIKE 'alert|%'
            UNION ALL
            SELECT received_on, cents, $deposit, 1 FROM brokerage_deposits WHERE received_on >= $from
            """;
        command.Parameters.AddWithValue("$from", from.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$deposit", $"{BankProfiles.Current.Brokerage.Name} deposit");

        var sightings = new List<TransferSighting>();
        using (var reader = command.ExecuteReader())
        {
            while (reader.Read())
            {
                sightings.Add(new TransferSighting(DateOnly.Parse(reader.GetString(0), CultureInfo.InvariantCulture), reader.GetInt64(1), reader.GetString(2), reader.GetInt64(3) != 0));
            }
        }

        sightings.AddRange(GetBankTransfers().Sightings(from));
        return sightings;
    }

    /// <summary>The last day an imported checking export covers, or null if none was ever imported.</summary>
    private DateOnly? CheckingExportThrough()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT MAX(posted_on) FROM checking_activity WHERE import_key NOT LIKE 'typed|%' AND import_key NOT LIKE 'alert|%'";
        return command.ExecuteScalar() is string day ? DateOnly.Parse(day, CultureInfo.InvariantCulture) : null;
    }

    private bool HasBrokerageDeposits()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT EXISTS (SELECT 1 FROM brokerage_deposits)";
        return (long)command.ExecuteScalar()! != 0;
    }
}
