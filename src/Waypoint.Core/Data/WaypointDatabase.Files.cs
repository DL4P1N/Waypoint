using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    private const string PayProposalKey = "pay_proposal";
    private const string PayCalendarNoticeKey = "pay_calendar_notice";
    private const int PayCalendarNoticeDays = 30;

    /// <summary>The day each statement with a date without a year was first read, by the file's hash. Stays on this PC.</summary>
    private const string ReadDaysKey = "statement_read_days";
    private const int ReadDaysKept = 100;

    private static readonly TimeSpan PayProposalLife = TimeSpan.FromDays(7);

    /// <summary>Imports a card or checking export, skipping anything already counted.</summary>
    /// <param name="card">The card a card file is for, once the person said.</param>
    /// <param name="today">The day the file is read on, for tests. Today otherwise.</param>
    /// <param name="monthFirstRegion">Whether this PC's region writes the month first in a date, as the US does. Then nothing is asked about a file's dates.</param>
    /// <param name="order">Which comes first in the file's dates, once the person said. It's remembered for the file's account.</param>
    /// <param name="minus">What a card file's minus amounts are, once the person said.</param>
    /// <param name="before">The file's text as it read before files that aren't UTF-8 were told apart, when that differs (<see cref="BankFile.Before"/>).</param>
    /// <exception cref="CardFileUnclear">The file could be for more than one card, so nothing of it was kept.</exception>
    /// <exception cref="DateOrderUnclear">The file's dates read both ways and nothing settles it, so nothing of it was kept.</exception>
    /// <exception cref="MinusUnclear">A card file doesn't show whether its amounts are purchases or refunds, so nothing of it was kept.</exception>
    public ImportResult ImportStatement(string csv, string? card = null, DateOnly? today = null, bool monthFirstRegion = true, DateOrder? order = null, MinusIs? minus = null, string? before = null)
    {
        // A spreadsheet, or UTF-16 with no byte order mark. Its numbers could be cut short where a NUL falls.
        if (csv.Contains('\0'))
        {
            throw new FormatException(StatementText.NotText);
        }

        // A date with no year is read as of the day its file was first imported, so the same file imported again after
        // New Year gives the same dates, and nothing in it is counted twice. The day is kept by the file's text, and
        // found by how the text read before as well.
        static string Hash(string text) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text)));
        var yearless = CsvImport.HasYearlessDates(csv) ? Hash(csv) : null;
        var readDays = (GetPreference(ReadDaysKey) ?? "").Split(',', StringSplitOptions.RemoveEmptyEntries).ToList();
        var first = yearless is null ? null
            : readDays.FirstOrDefault(entry => entry.StartsWith($"{yearless}:", StringComparison.Ordinal))
                ?? (before is null ? null : readDays.FirstOrDefault(entry => entry.StartsWith($"{Hash(before)}:", StringComparison.Ordinal)));
        var readOn = first is null
            ? today ?? DateOnly.FromDateTime(DateTime.Now)
            : DateOnly.ParseExact(first[(yearless!.Length + 1)..], "yyyy-MM-dd", CultureInfo.InvariantCulture);
        var result = ImportStatementOn(csv, card, readOn, monthFirstRegion, order, minus, before);
        if (yearless is not null && (first is null || !first.StartsWith($"{yearless}:", StringComparison.Ordinal)))
        {
            readDays.Add(string.Create(CultureInfo.InvariantCulture, $"{yearless}:{readOn:yyyy-MM-dd}"));
            SetPreference(ReadDaysKey, string.Join(',', readDays.TakeLast(ReadDaysKept)));
        }

        return result;
    }

    private ImportResult ImportStatementOn(string csv, string? card, DateOnly readOn, bool monthFirstRegion, DateOrder? order, MinusIs? minus, string? before)
    {
        // Reads the file with what's known about its account's dates, and remembers what it showed for the next one. The
        // account is the bank profile's for a file of this shape: which card it's filed under can hang on its dates.
        T Dated<T>(string key, string account, Func<DateOrderKnown, T> read)
        {
            var remembered = DateOrders.Read(GetPreference(key));
            var known = new DateOrderKnown(remembered, monthFirstRegion, order);
            T found;
            try
            {
                found = read(known);
            }
            catch (DateOrderUnclear unclear)
            {
                unclear.Account = account;
                throw;
            }

            if (known.Settled is { } settled && settled != remembered)
            {
                SetPreference(key, DateOrders.Write(settled));
            }

            return found;
        }

        var profiles = BankProfiles.Current;
        // The payment app's own export only brings money that came in, to ask what each was.
        if (PaymentAppImport.IsExport(csv))
        {
            var (money, unreadableMoney) = Dated(DateOrders.PaymentAppKey, profiles.PaymentApp.Name, known => PaymentAppImport.Read(csv, readOn, known));
            using var keep = Connect(out var keeping);
            using var write = Begin(keeping);
            var asked = money.Count(found => AddPaymentAppMoney(keeping, found));
            write.Commit();
            return new ImportResult(0, money.Count - asked, Unreadable: unreadableMoney, Questions: asked);
        }

        if (CheckingImport.IsChecking(csv))
        {
            var (rows, unreadable) = Dated(DateOrders.CheckingKey, profiles.Checking.Name, known => CheckingImport.Read(csv, readOn, known, before));
            return ImportChecking(rows) with { Unreadable = unreadable };
        }

        var rewards = CsvImport.IsTypeColumnExport(csv);
        var profileCard = rewards ? profiles.RewardsCard.Name : profiles.Card.Name;
        var export = Dated(rewards ? DateOrders.RewardsCardKey : DateOrders.CardKey, profileCard, known => ReadCard(csv, readOn, known, minus, before, profileCard));
        var account = card ?? CardOf(profileCard, export.Purchases);
        var waiting = GetWaitList().ToList();

        // The purchases and the payments are one write, so a failure partway leaves neither and the file can be imported again.
        // A payment came out of checking, so checking stands it in until its own export shows it, under the profile's
        // name, which is what a checking export calls the card it paid.
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var result = ImportTransactions(connection, account, export.Purchases, waiting, profileCard);
        AddCardPayments(connection, account, export.Payments);
        AddExportPaymentStandIns(connection, profileCard, export.Payments);
        transaction.Commit();
        return result with { Unreadable = export.Unreadable };
    }

    /// <summary>
    /// A card file's rows. When nothing in it shows whether its amounts are purchases or refunds, what's kept from
    /// earlier card files can: purchases of this file already kept read one way, and none read the other. Only money
    /// spent counts, since money back kept before could be a purchase that was read the wrong way round then.
    /// Otherwise it asks by throwing.
    /// </summary>
    private CardExport ReadCard(string csv, DateOnly readOn, DateOrderKnown known, MinusIs? minus, string? before, string profileCard)
    {
        try
        {
            return CsvImport.Read(csv, readOn, known, minus, before);
        }
        catch (MinusUnclear) when (minus is null)
        {
            // A file the person filed under another card is kept under that card's name.
            var kept = GetFiledPurchases();
            var keys = kept.Select(row => row.Key).ToHashSet();
            var accounts = kept.Select(row => row.Account).Append(profileCard).Distinct().ToList();
            int Kept(CardExport export) => accounts.Max(account => export.Purchases.Zip(ImportKeys(account, export.Purchases))
                .Count(found => found.First.AmountCents > 0
                    && (keys.Contains(found.Second.Key)
                        || (found.First.Old?.Cents == found.First.AmountCents && found.Second.OldKey is not null && keys.Contains(found.Second.OldKey)))));
            var asPurchases = CsvImport.Read(csv, readOn, known, MinusIs.Purchases, before);
            var asRefunds = CsvImport.Read(csv, readOn, known, MinusIs.Refunds, before);
            var (purchases, refunds) = (Kept(asPurchases), Kept(asRefunds));
            if (purchases > 0 == refunds > 0)
            {
                throw;
            }

            return purchases > 0 ? asPurchases : asRefunds;
        }
    }

    /// <summary>The card a card file is for, by what's already kept (<see cref="CardFile"/>), or asks by throwing.</summary>
    private string CardOf(string profileCard, IReadOnlyList<ImportedTransaction> purchases)
    {
        var kept = GetFiledPurchases();
        var accounts = GetBudgetAccounts();
        bool IsCard(string name) => name != CheckingImport.CheckingAccount && accounts.FirstOrDefault(account => account.Name == name) is null or { Kind: AccountKind.Card };
        var linked = kept.Where(row => row.Key.StartsWith(BankKeyPrefix, StringComparison.Ordinal)).Select(row => row.Account).Distinct().Where(IsCard).ToList();
        // A row kept under the key it had before is known by that one.
        var known = kept.Select(row => row.Key).ToHashSet();
        var keys = ImportKeys(profileCard, purchases)
            .Select(found => found.OldKey is not null && !known.Contains(found.Key) && known.Contains(found.OldKey) ? found.OldKey : found.Key).ToList();
        if (CardFile.For(profileCard, purchases, keys, kept, linked) is { } card)
        {
            return card;
        }

        var cards = linked
            .Concat(accounts.Where(account => account.Kind == AccountKind.Card).Select(account => account.Name))
            .Concat(kept.Where(row => row.Account == profileCard).Select(row => row.Account))
            .Distinct().Order(StringComparer.Ordinal).ToList();
        throw new CardFileUnclear(cards, profileCard, purchases);
    }

    /// <summary>Every imported purchase, deleted ones too, since a file that has them was still imported.</summary>
    private List<FiledPurchase> GetFiledPurchases()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT c.text, i.import_key, i.title, i.due_date, i.amount_cents, i.canceled FROM items i JOIN captures c ON c.id = i.capture_id
            WHERE i.kind = 'Expense' AND i.import_key IS NOT NULL AND i.due_date IS NOT NULL AND i.amount_cents IS NOT NULL
              AND substr(c.text, 1, length($prefix)) = $prefix
            """;
        command.Parameters.AddWithValue("$prefix", SpendingRow.ImportedPrefix);
        var kept = new List<FiledPurchase>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            kept.Add(new FiledPurchase(
                reader.GetString(0)[SpendingRow.ImportedPrefix.Length..],
                reader.GetString(1),
                reader.GetString(2),
                DateOnly.Parse(reader.GetString(3), CultureInfo.InvariantCulture),
                reader.GetInt64(4),
                reader.GetInt64(5) != 0));
        }

        return kept;
    }

    /// <summary>Holds pay dates until the user says yes, since they replace what the forecast expects.</summary>
    public OpReply ProposePayDates(PayProposal proposal, DateTime now)
    {
        if (proposal.Dates.Count == 0)
        {
            return new OpReply("I didn't find any pay dates in that.", true);
        }

        var sorted = proposal with { Dates = proposal.Dates.Distinct().Order().ToList() };
        SetPreference(PayProposalKey, JsonSerializer.Serialize(sorted));
        return new OpReply(DescribeProposal(sorted, now), true);
    }

    /// <summary>The sorter's reading of a calendar, for files the local parser couldn't place.</summary>
    public OpReply ProposePayDates(IReadOnlyList<string> entries, long? cents, DateTime now) => ProposePayDates(
        new PayProposal(
            entries.Select(entry => DateOnly.TryParseExact(entry, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date) ? date : (DateOnly?)null).OfType<DateOnly>().ToList(),
            cents,
            now),
        now);

    public PayProposal? GetPayProposal(DateTime now)
    {
        var saved = GetPreference(PayProposalKey);
        return string.IsNullOrEmpty(saved) || JsonSerializer.Deserialize<PayProposal>(saved) is not { } proposal || now - proposal.CreatedAt > PayProposalLife
            ? null
            : proposal;
    }

    public string DescribeProposal(PayProposal proposal, DateTime now)
    {
        var today = DateOnly.FromDateTime(now);
        var next = proposal.Dates.Where(date => date >= today).Select(date => $" Next: {date.ToString("ddd MMM d", CultureInfo.InvariantCulture)}.").FirstOrDefault() ?? "";
        var amount = proposal.AmountCents is { } cents ? $"Use {Briefing.Money(cents)} per check?"
            : MainPaycheck() is { } pay ? $"Keep amount {Briefing.Money(pay.AmountCents)}?"
            : "About how much is each paycheck?";
        return $"Found {proposal.Dates.Count} pay dates, {LongDate(proposal.Dates[0])} to {LongDate(proposal.Dates[^1])}.{next} {amount}";
    }

    public OpReply CancelPayProposal()
    {
        SetPreference(PayProposalKey, "");
        return new OpReply("Okay, your pay dates stay as they were", true);
    }

    /// <summary>Puts the dates on the main paycheck. Earlier dates stay, so past deposits still match.</summary>
    public OpReply ApplyPayProposal(DateTime now)
    {
        if (GetPayProposal(now) is not { } proposal)
        {
            return new OpReply("I don't have any pay dates waiting.", true);
        }

        var current = MainPaycheck();
        if ((proposal.AmountCents ?? current?.AmountCents) is not { } amount)
        {
            return new OpReply("About how much is each paycheck?", true);
        }

        SavePaycheck((current ?? new ScheduledItem(MainPayLabel, amount, [], true)) with { AmountCents = amount });
        var paycheck = MainPaycheck()!;

        using (Connect(out var connection))
        using (var transaction = Begin(connection))
        {
            using (var clear = connection.CreateCommand())
            {
                clear.CommandText = "DELETE FROM pay_calendar WHERE schedule_id = $id AND pay_on >= $first";
                clear.Parameters.AddWithValue("$id", paycheck.Id);
                clear.Parameters.AddWithValue("$first", proposal.Dates[0].ToString("O", CultureInfo.InvariantCulture));
                clear.ExecuteNonQuery();
            }

            foreach (var date in proposal.Dates)
            {
                using var insert = connection.CreateCommand();
                insert.CommandText = "INSERT OR IGNORE INTO pay_calendar (schedule_id, pay_on) VALUES ($id, $date)";
                insert.Parameters.AddWithValue("$id", paycheck.Id);
                insert.Parameters.AddWithValue("$date", date.ToString("O", CultureInfo.InvariantCulture));
                insert.ExecuteNonQuery();
            }

            transaction.Commit();
        }

        SetPreference(PayProposalKey, "");
        var today = DateOnly.FromDateTime(now);
        var next = BudgetMath.NextOccurrence(MainPaycheck()!, today, GetPayDeposits()) is { } day ? $" Next expected {ShortDate(day)}, about {Briefing.Money(amount)}." : "";
        return new OpReply($"Using {proposal.Dates.Count} pay dates through {LongDate(proposal.Dates[^1])}.{next}", true);
    }

    /// <summary>Said once, about a month before the listed dates run out.</summary>
    public string? TakePayCalendarNotice(DateOnly today)
    {
        if (MainPaycheck()?.Dates is not { Count: > 0 } dates)
        {
            return null;
        }

        var last = dates[^1];
        var lastText = last.ToString("O", CultureInfo.InvariantCulture);
        if (last.DayNumber - today.DayNumber > PayCalendarNoticeDays || GetPreference(PayCalendarNoticeKey) == lastText)
        {
            return null;
        }

        SetPreference(PayCalendarNoticeKey, lastText);
        return $"Your pay calendar runs through {LongDate(last)}. Drop next year's into the Ask window when you have it. Until then, forecasts go back to your usual pattern.";
    }

    private Dictionary<long, List<DateOnly>> ReadPayCalendar()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT schedule_id, pay_on FROM pay_calendar ORDER BY pay_on";

        var dates = new Dictionary<long, List<DateOnly>>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            var id = reader.GetInt64(0);
            if (!dates.TryGetValue(id, out var list))
            {
                dates[id] = list = [];
            }

            list.Add(DateOnly.Parse(reader.GetString(1), CultureInfo.InvariantCulture));
        }

        return dates;
    }

    private static void ClearPayCalendar(SqliteConnection connection, long scheduleId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "DELETE FROM pay_calendar WHERE schedule_id = $id";
        command.Parameters.AddWithValue("$id", scheduleId);
        command.ExecuteNonQuery();
    }

    private static string LongDate(DateOnly date) => date.ToString("MMM d yyyy", CultureInfo.InvariantCulture);
}
