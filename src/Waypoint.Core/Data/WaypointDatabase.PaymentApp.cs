using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

/// <summary>
/// Money that came in through the payment app (repayments), and the purchases it paid back (repayment_shares). Each
/// payment asks what it was: paid me back for what I bought (one or more purchases, each with a share), money earned
/// or given, or my own money moved. Money left after the shares is asked about too, never dropped. Nothing is matched
/// without asking, and an answer can be changed later. A purchase's repaid part is worked out from the shares each
/// time it's read, so changing an answer, or the same answer arriving from the phone, never counts money twice.
/// </summary>
public sealed partial class WaypointDatabase
{
    // Older copies settled a payment straight onto the purchase (matched, with item_id), which stays as it was
    // (PaymentAppAnswers.Settled), or dropped it (cleared), which UpgradeOldRepayments calls moved once.
    private const string OldCleared = "cleared";

    /// <summary>The preference set last by UpgradeOldRepayments, so it runs once.</summary>
    public const string PaymentAppUpgradeKey = "payment_app_upgrade";

    private const string BeforePaymentAppSuffix = "-before-payment-app";
    private const int RepaymentLookBackDays = 21;
    private const int TypedMatchLookBackDays = 60;

    /// <summary>A bank row and a bank sync row this many days apart, for the same amount, are the same money.</summary>
    private const int SameMoneyDays = 2;

    /// <summary>Answered ones stay on the Budget page this long, so an answer can be changed.</summary>
    public const int AnsweredShownDays = 30;

    /// <summary>A card has room for three purchases beside the other two answers.</summary>
    public const int MaxCardCandidates = 3;

    /// <summary>A whole merchant name found inside what was typed has to be this long, so "Deli" counts but "Ax" doesn't.</summary>
    private const int MinWholeName = 4;

    /// <summary>Keys of money read from a checking export, from bank sync, and from the payment app's own export.</summary>
    public const string CheckingMoneyPrefix = "checking|";
    public const string BankSyncMoneyPrefix = "teller|";
    public const string AppExportMoneyPrefix = "app|";

    /// <summary>
    /// The start of a payment's same-money key when a bank row showed it (a checking export or bank sync):
    /// bank|date|cents|n, with n counting payments already kept for that day and amount. The same money read from a
    /// checking file on one device and from bank sync on the other gets the same one, so they join when they sync.
    /// </summary>
    public const string SameMoneyPrefix = "bank|";

    // A share counts only for its payment's current answer (answer_id), so when both devices answered before they synced,
    // the answer that stayed brings only its own shares and the other's are left out.
    private const string SharedSql = "(SELECT COALESCE(SUM(s.cents), 0) FROM repayment_shares s WHERE s.answer_id = r.answer_id)";

    /// <summary>SQL that's true for a payment under r still waiting: not answered, or paid back in part with the rest not said.</summary>
    private static readonly string WaitingSql =
        $"(r.status = '{PaymentAppAnswers.Waiting}' OR (r.status = '{PaymentAppAnswers.PaidBack}' AND r.rest IS NULL AND r.cents > {SharedSql}))";

    /// <summary>
    /// SQL for the repaid part of the purchase under <paramref name="alias"/>: what was recorded on it, plus shares of
    /// payment app money that paid it back, never past what's left of the charge.
    /// </summary>
    internal static string RepaidSql(string alias) =>
        $"({alias}.reimbursed_cents + MIN(MAX(COALESCE({alias}.amount_cents, 0) - {alias}.reimbursed_cents, 0), "
        + $"COALESCE((SELECT SUM(s.cents) FROM repayment_shares s JOIN repayments r ON r.answer_id = s.answer_id "
        + $"WHERE s.item_id = {alias}.id AND r.status = '{PaymentAppAnswers.PaidBack}'), 0)))";

    /// <summary>SQL for other income from payment app money: whole payments earned or given, and the rest of ones partly paid back.</summary>
    internal static string MoneyIncomeSql =>
        $"""
        SELECT r.received_on, r.payer, CASE WHEN r.status = '{PaymentAppAnswers.Income}' THEN r.cents ELSE r.cents - {SharedSql} END
        FROM repayments r
        WHERE r.status = '{PaymentAppAnswers.Income}' OR (r.status = '{PaymentAppAnswers.PaidBack}' AND r.rest = '{PaymentAppAnswers.Income}' AND r.cents > {SharedSql})
        """;

    private const string SharesTableSql = """
        CREATE TABLE IF NOT EXISTS repayment_shares (
            id INTEGER PRIMARY KEY,
            repayment_key TEXT NOT NULL,
            item_id INTEGER NOT NULL,
            cents INTEGER NOT NULL,
            answer_id TEXT
        );
        CREATE INDEX IF NOT EXISTS repayment_shares_key ON repayment_shares (repayment_key);
        CREATE INDEX IF NOT EXISTS repayment_shares_item ON repayment_shares (item_id);
        """;

    /// <summary>A new answer's ID, which its shares carry.</summary>
    private static string NewAnswerId() => Guid.NewGuid().ToString();

    /// <summary>Keeps one payment to ask about, unless it's already kept. True when it's new.</summary>
    public bool AddPaymentAppMoney(PaymentAppRepayment money)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var added = AddPaymentAppMoney(connection, money);
        transaction.Commit();
        return added;
    }

    /// <summary>
    /// In the caller's write. Already kept is false: the same key, or a read another payment already took as its other
    /// read (also_key). A checking export row or a bank sync row is also the same money as a payment read the other way,
    /// the same amount within a couple of days, that has no other read yet: that payment takes it (the nearest day, then
    /// the first kept), so it's asked once. One that already has its other read is another payment's, so a second like
    /// payment is always asked about, never dropped.
    /// </summary>
    internal static bool AddPaymentAppMoney(SqliteConnection connection, PaymentAppRepayment money)
    {
        using (var known = connection.CreateCommand())
        {
            known.CommandText = "SELECT EXISTS (SELECT 1 FROM repayments WHERE message_id = $id OR also_key = $id)";
            known.Parameters.AddWithValue("$id", money.MessageId);
            if ((long)known.ExecuteScalar()! == 1)
            {
                return false;
            }
        }

        var other = money.MessageId.StartsWith(CheckingMoneyPrefix, StringComparison.Ordinal) ? BankSyncMoneyPrefix
            : money.MessageId.StartsWith(BankSyncMoneyPrefix, StringComparison.Ordinal) ? CheckingMoneyPrefix
            : null;
        if (other is not null)
        {
            using var seen = connection.CreateCommand();
            seen.CommandText = """
                UPDATE repayments SET also_key = $id WHERE rowid = (
                  SELECT rowid FROM repayments WHERE substr(message_id, 1, length($other)) = $other AND cents = $cents AND also_key IS NULL
                    AND julianday(received_on) BETWEEN julianday($day) - $days AND julianday($day) + $days
                  ORDER BY abs(julianday(received_on) - julianday($day)), rowid LIMIT 1)
                """;
            seen.Parameters.AddWithValue("$id", money.MessageId);
            seen.Parameters.AddWithValue("$other", other);
            seen.Parameters.AddWithValue("$cents", money.Cents);
            seen.Parameters.AddWithValue("$day", money.ReceivedOn.ToString("O", CultureInfo.InvariantCulture));
            seen.Parameters.AddWithValue("$days", SameMoneyDays);
            if (seen.ExecuteNonQuery() == 1)
            {
                return false;
            }
        }

        var day = money.ReceivedOn.ToString("O", CultureInfo.InvariantCulture);
        string sameMoney;
        if (other is null)
        {
            sameMoney = money.MessageId;
        }
        else
        {
            using var count = connection.CreateCommand();
            count.CommandText = "SELECT COUNT(*) FROM repayments WHERE substr(same_money, 1, length($start)) = $start";
            count.Parameters.AddWithValue("$start", string.Create(CultureInfo.InvariantCulture, $"{SameMoneyPrefix}{day}|{money.Cents}|"));
            sameMoney = string.Create(CultureInfo.InvariantCulture, $"{SameMoneyPrefix}{day}|{money.Cents}|{(long)count.ExecuteScalar()! + 1}");
        }

        using var insert = connection.CreateCommand();
        insert.CommandText = """
            INSERT OR IGNORE INTO repayments (message_id, payer, cents, note, received_on, status, same_money)
            VALUES ($id, $payer, $cents, $note, $received, $status, $same)
            """;
        insert.Parameters.AddWithValue("$same", sameMoney);
        insert.Parameters.AddWithValue("$id", money.MessageId);
        insert.Parameters.AddWithValue("$payer", money.Payer);
        insert.Parameters.AddWithValue("$cents", money.Cents);
        insert.Parameters.AddWithValue("$note", (object?)money.Note ?? DBNull.Value);
        insert.Parameters.AddWithValue("$received", money.ReceivedOn.ToString("O", CultureInfo.InvariantCulture));
        insert.Parameters.AddWithValue("$status", PaymentAppAnswers.Waiting);
        return insert.ExecuteNonQuery() == 1;
    }

    /// <summary>Oldest first, so they're answered in the order they came. One paid back in part waits for the rest.</summary>
    public IReadOnlyList<PaymentAppRepayment> GetWaitingRepayments()
    {
        using var lease = Connect(out var connection);
        return ReadMoney(connection, WaitingSql, "r.received_on, r.rowid", null);
    }

    /// <summary>Answered ones from the last few weeks, newest first, so an answer can be changed.</summary>
    public IReadOnlyList<PaymentAppRepayment> GetAnsweredRepayments(DateOnly today)
    {
        using var lease = Connect(out var connection);
        return ReadMoney(connection, $"NOT {WaitingSql} AND r.received_on >= $from", "r.received_on DESC, r.rowid DESC", today.AddDays(-AnsweredShownDays));
    }

    /// <summary>Waiting payments no Discord card has asked about yet, oldest first.</summary>
    public IReadOnlyList<PaymentAppRepayment> GetUnaskedRepayments(DateOnly since)
    {
        using var lease = Connect(out var connection);
        return ReadMoney(connection, $"{WaitingSql} AND r.card_message_id IS NULL AND r.received_on >= $from", "r.received_on, r.rowid", since);
    }

    private static PaymentAppRepayment? ReadOne(SqliteConnection connection, string messageId) =>
        ReadMoney(connection, "r.message_id = $key", "r.rowid", null, ("$key", messageId)).FirstOrDefault();

    private static List<PaymentAppRepayment> ReadMoney(SqliteConnection connection, string where, string order, DateOnly? from, params (string Name, object Value)[] extra)
    {
        var shares = new Dictionary<string, List<RepaymentShare>>(StringComparer.Ordinal);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT r.message_id, s.item_id, i.title, s.cents FROM repayment_shares s JOIN repayments r ON r.answer_id = s.answer_id LEFT JOIN items i ON i.id = s.item_id ORDER BY s.id";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                var key = reader.GetString(0);
                if (!shares.TryGetValue(key, out var list))
                {
                    shares[key] = list = [];
                }

                list.Add(new RepaymentShare(reader.GetInt64(1), reader.IsDBNull(2) ? null : reader.GetString(2), reader.GetInt64(3)));
            }
        }

        using var read = connection.CreateCommand();
        read.CommandText = $"SELECT r.message_id, r.payer, r.cents, r.note, r.received_on, r.status, r.rest FROM repayments r WHERE {where} ORDER BY {order}";
        if (from is { } day)
        {
            read.Parameters.AddWithValue("$from", day.ToString("O", CultureInfo.InvariantCulture));
        }

        foreach (var (name, value) in extra)
        {
            read.Parameters.AddWithValue(name, value);
        }

        var found = new List<PaymentAppRepayment>();
        using var rows = read.ExecuteReader();
        while (rows.Read())
        {
            var key = rows.GetString(0);
            found.Add(new PaymentAppRepayment(key, rows.GetString(1), rows.GetInt64(2), rows.IsDBNull(3) ? null : rows.GetString(3),
                DateOnly.Parse(rows.GetString(4), CultureInfo.InvariantCulture), rows.GetString(5),
                shares.GetValueOrDefault(key) ?? [], rows.IsDBNull(6) ? null : rows.GetString(6)));
        }

        return found;
    }

    /// <summary>Keeps which Discord card asks about a payment, so a reply to it or a button on it is about that payment, even after a restart.</summary>
    public void SetRepaymentCard(string messageId, string cardMessageId)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE repayments SET card_message_id = $card WHERE message_id = $id";
        command.Parameters.AddWithValue("$card", cardMessageId);
        command.Parameters.AddWithValue("$id", messageId);
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// The payment a Discord card asks about, by the card's ID. A card sent before IDs were kept is known by what it
    /// says, for a payment that's still waiting, and its ID is kept from then on. Null when the card isn't about a payment.
    /// </summary>
    public RepaymentCard? FindRepaymentForCard(string cardMessageId, string? cardText = null)
    {
        using var lease = Connect(out var connection);
        if (ReadMoney(connection, "r.card_message_id = $card", "r.rowid", null, ("$card", cardMessageId)).FirstOrDefault() is { } found)
        {
            return new RepaymentCard(found, found.IsWaiting);
        }

        // Discord shows names with formatting marks escaped, so they're taken out before comparing.
        if (cardText?.Replace("\\", "", StringComparison.Ordinal) is not { Length: > 0 } said)
        {
            return null;
        }

        var waiting = ReadMoney(connection, WaitingSql, "r.received_on, r.rowid", null)
            .FirstOrDefault(repayment => (said.Contains(PaymentAppAnswers.Question(repayment), StringComparison.OrdinalIgnoreCase)
                    || said.Contains($"{repayment.Payer} paid you {Briefing.Money(repayment.Cents)}", StringComparison.OrdinalIgnoreCase))
                && CardOf(connection, repayment.MessageId) is null);
        if (waiting is null)
        {
            return null;
        }

        SetRepaymentCard(waiting.MessageId, cardMessageId);
        return new RepaymentCard(waiting, true);
    }

    /// <summary>
    /// A short key for a payment that fits on a Discord button. It's worked out from the payment's own key, so it's
    /// known before the card goes out and never needs saving.
    /// </summary>
    public static string RepaymentKey(string messageId) =>
        Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(messageId)))[..16].ToLowerInvariant();

    /// <summary>
    /// The payment a card's button is about, by the key it carries. The card's ID is kept with it if it wasn't yet,
    /// such as when Waypoint stopped right after sending the card, so a reply to the card finds it too.
    /// </summary>
    public RepaymentCard? FindRepaymentByKey(string key, string cardMessageId)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        string? messageId = null;
        string? card = null;
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT message_id, card_message_id FROM repayments";
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (RepaymentKey(reader.GetString(0)) == key)
                {
                    messageId = reader.GetString(0);
                    card = reader.IsDBNull(1) ? null : reader.GetString(1);
                    break;
                }
            }
        }

        if (messageId is null || ReadOne(connection, messageId) is not { } found)
        {
            return null;
        }

        if (card is null)
        {
            using var keep = connection.CreateCommand();
            keep.CommandText = "UPDATE repayments SET card_message_id = $card WHERE message_id = $id AND card_message_id IS NULL";
            keep.Parameters.AddWithValue("$card", cardMessageId);
            keep.Parameters.AddWithValue("$id", messageId);
            keep.ExecuteNonQuery();
        }

        transaction.Commit();
        return new RepaymentCard(found, found.IsWaiting);
    }

    private static string? CardOf(SqliteConnection connection, string messageId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT card_message_id FROM repayments WHERE message_id = $id";
        command.Parameters.AddWithValue("$id", messageId);
        return command.ExecuteScalar() as string;
    }

    /// <summary>Paid me back, for the waiting payment from this payer (or the oldest), and the purchases that were named.</summary>
    public OpReply MatchRepayment(string? payer, string? purchase, DateOnly today)
    {
        if (FindWaiting(payer) is not { } repayment)
        {
            return new OpReply(PaymentAppAnswers.NoneWaiting);
        }

        return MatchNamed(repayment, purchase, today);
    }

    /// <summary>The same typed match, for one exact payment, such as a reply to its card.</summary>
    public OpReply MatchRepaymentNamed(string messageId, string? purchase, DateOnly today) =>
        FindWaitingByKey(messageId) is { } repayment
            ? MatchNamed(repayment, purchase, today)
            : new OpReply(PaymentAppAnswers.AlreadyAnswered);

    /// <summary>Words between purchase names typed together, as in "lunch and groceries" or "Deli, Pizza".</summary>
    private static readonly string[] NameSeparators = [" and ", ",", "&", "+", ";", " plus "];

    /// <summary>
    /// One or more purchases named in what was typed, each split from the next by "and", a comma, or the like. Each
    /// name finds its own purchase, and the money is shared out over them in the order named.
    /// </summary>
    private OpReply MatchNamed(PaymentAppRepayment repayment, string? purchase, DateOnly today)
    {
        if (string.IsNullOrWhiteSpace(purchase))
        {
            return new OpReply($"Which purchases was {repayment.Payer}'s {Briefing.Money(repayment.Cents)} for?", true);
        }

        var names = purchase.Split(NameSeparators, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).ToList();
        List<(long Id, string Title, string? Category, long LeftCents, DateOnly Date)> recent;
        using (Connect(out var connection))
        {
            recent = Purchases(connection, today.AddDays(-TypedMatchLookBackDays), today);
        }

        var picked = new List<(long Id, string Title, long LeftCents)>();
        var missing = new List<string>();
        foreach (var name in names.Count == 0 ? [purchase] : names)
        {
            // A purchase whose name holds what was typed beats one whose name is only inside it. Then one the money
            // fits inside comes first, then the newest, which is the order they're read in. One already picked is skipped.
            var named = Squash(name);
            var match = recent
                .Where(row => picked.All(already => already.Id != row.Id))
                .Select(row => (Row: row, Fit: NameFit(row.Title, named)))
                .Where(found => found.Fit > 0)
                .OrderByDescending(found => found.Fit)
                .ThenByDescending(found => found.Row.LeftCents >= repayment.LeftCents)
                .Select(found => found.Row)
                .FirstOrDefault();
            if (match.Title is null)
            {
                missing.Add(name.Trim());
                continue;
            }

            picked.Add((match.Id, match.Title, match.LeftCents));
        }

        var notFound = PaymentAppAnswers.Names(missing);
        if (picked.Count == 0)
        {
            return new OpReply($"Couldn't find a recent {notFound} purchase. {DescribeCandidates(repayment)}");
        }

        // The ones found are kept, and the rest is asked about, rather than turning the whole reply down for one name.
        var reply = SharePayment(repayment.MessageId, PaymentAppAnswers.Split(repayment.LeftCents, picked.Select(row => (row.Id, row.LeftCents))), null, requireRest: false);
        if (missing.Count == 0)
        {
            return reply;
        }

        using (Connect(out var connection))
        {
            // Shares turned down leave it as it was, and that reply says why.
            if (ReadOne(connection, repayment.MessageId) is not { Answer: PaymentAppAnswers.PaidBack } after || after.SharedCents == repayment.SharedCents)
            {
                return reply;
            }

            return new OpReply(PaymentAppAnswers.PartlyFound(after, notFound, after.LeftCents > 0 ? DescribeCandidates(after) : null));
        }
    }

    /// <summary>The purchases it could be for, so a name that didn't match can be typed again or picked.</summary>
    private string DescribeCandidates(PaymentAppRepayment repayment)
    {
        var candidates = GetRepaymentCandidates(repayment, MaxCardCandidates);
        return candidates.Count == 0
            ? "There are no unrepaid purchases from the few weeks before it."
            : $"Recent ones: {string.Join("; ", candidates.Select(Describe))}.";
    }

    /// <summary>A candidate in a few words: the merchant, the day, and what's still unrepaid on it.</summary>
    public static string Describe(RepaymentCandidate candidate) =>
        $"{candidate.Title}, {candidate.Date.ToString("MMM d", CultureInfo.InvariantCulture)}, {Briefing.Money(candidate.LeftCents)} left";

    /// <summary>
    /// Whether a typed name is this purchase. Case, apostrophes, spaces, punctuation and store numbers don't count,
    /// so "Trader Joes" is "Trader Joe's" and "TRADER JOES #123". The merchant's clean name counts too, and a longer typed
    /// name such as "trader joe's groceries" still finds "Trader Joe's".
    /// </summary>
    public static bool Names(string title, string typed) => NameFit(title, Squash(typed)) > 0;

    /// <summary>2 when the purchase's name holds what was typed, 1 when the typed words hold its whole name, 0 when neither.</summary>
    private static int NameFit(string title, string named)
    {
        if (named.Length == 0)
        {
            return 0;
        }

        var shown = new[] { Squash(title), Squash(MerchantName.Clean(title)) }.Where(name => name.Length > 0).ToList();
        if (shown.Any(name => name.Contains(named, StringComparison.Ordinal)))
        {
            return 2;
        }

        return shown.Any(name => name.Length >= MinWholeName && named.Contains(name, StringComparison.Ordinal)) ? 1 : 0;
    }

    /// <summary>Letters only, in lower case.</summary>
    private static string Squash(string text) =>
        string.Concat(text.Where(char.IsLetter).Select(char.ToLowerInvariant));

    /// <summary>
    /// Purchases a waiting payment could have paid back, for the Budget page to offer: unrepaid charges from the few
    /// weeks before it came, ones what's left of it fits inside first, newest first within that. Ones it already paid
    /// back part of aren't offered again.
    /// </summary>
    public IReadOnlyList<RepaymentCandidate> GetRepaymentCandidates(PaymentAppRepayment repayment, int limit = 5)
    {
        using var lease = Connect(out var connection);
        var shared = (repayment.Shares ?? []).Select(share => share.ItemId).ToHashSet();
        return Purchases(connection, repayment.ReceivedOn.AddDays(-RepaymentLookBackDays), repayment.ReceivedOn)
            .Where(row => !shared.Contains(row.Id))
            .OrderByDescending(row => row.LeftCents >= repayment.LeftCents)
            .Take(limit)
            .Select(row => new RepaymentCandidate(row.Id, MerchantName.Clean(row.Title), row.Date, row.LeftCents))
            .ToList();
    }

    /// <summary>One purchase picked on a card's button: it gets what's left of the payment, up to what's left on it.</summary>
    public OpReply MatchRepaymentTo(string messageId, long itemId)
    {
        if (FindWaitingByKey(messageId) is not { } repayment)
        {
            return new OpReply(PaymentAppAnswers.AlreadyAnswered);
        }

        (long Id, string Title, string? Category, long LeftCents, DateOnly Date) match;
        using (Connect(out var connection))
        {
            match = Purchases(connection, DateOnly.MinValue, DateOnly.MaxValue).FirstOrDefault(row => row.Id == itemId);
        }

        return match.Title is null
            ? new OpReply("Couldn't find that purchase")
            : SharePayment(messageId, PaymentAppAnswers.Split(repayment.LeftCents, [(match.Id, match.LeftCents)]), null, requireRest: false);
    }

    /// <summary>
    /// Paid me back for what I bought, with a share for each purchase, as the Budget page confirms them. Shares can't
    /// come to more than the payment, nor one to more than what's left on its purchase. When money is left over,
    /// <paramref name="rest"/> says what it was (income or moved); the Budget page has to say, and a Discord pick can
    /// leave it to be asked next.
    /// </summary>
    public OpReply SharePayment(string messageId, IReadOnlyList<(long ItemId, long Cents)> shares, string? rest, bool requireRest = true)
    {
        if (rest is not (null or PaymentAppAnswers.Income or PaymentAppAnswers.Moved))
        {
            throw new ArgumentException($"The rest can only be {PaymentAppAnswers.Income} or {PaymentAppAnswers.Moved}.", nameof(rest));
        }

        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        if (ReadOne(connection, messageId) is not { IsWaiting: true } repayment)
        {
            return new OpReply(PaymentAppAnswers.AlreadyAnswered);
        }

        var asked = shares.Where(share => share.Cents > 0).GroupBy(share => share.ItemId).Select(group => (ItemId: group.Key, Cents: group.Sum(share => share.Cents))).ToList();
        if (asked.Count == 0)
        {
            return new OpReply("Pick at least one purchase, with a share above $0.00.", true);
        }

        if (asked.Sum(share => share.Cents) > repayment.LeftCents)
        {
            return new OpReply(PaymentAppAnswers.TooMuch(repayment), true);
        }

        var open = Purchases(connection, DateOnly.MinValue, DateOnly.MaxValue).ToDictionary(row => row.Id);
        foreach (var (item, cents) in asked)
        {
            if (!open.TryGetValue(item, out var row))
            {
                return new OpReply("Couldn't find that purchase");
            }

            if (cents > row.LeftCents)
            {
                return new OpReply($"That's more than is left to pay back on {MerchantName.Clean(row.Title)} ({Briefing.Money(row.LeftCents)}).", true);
            }
        }

        var leftAfter = repayment.LeftCents - asked.Sum(share => share.Cents);
        if (leftAfter > 0 && rest is null && requireRest)
        {
            return new OpReply(PaymentAppAnswers.SayTheRest, true);
        }

        // More shares for one partly paid back keep its answer; otherwise this is a new answer with its own ID.
        var answerId = repayment.SharedCents > 0 ? AnswerIdOf(connection, messageId)! : NewAnswerId();
        foreach (var (item, cents) in asked)
        {
            using var add = connection.CreateCommand();
            add.CommandText = """
                UPDATE repayment_shares SET cents = cents + $cents WHERE answer_id = $answer AND item_id = $item;
                INSERT INTO repayment_shares (repayment_key, item_id, cents, answer_id)
                SELECT $key, $item, $cents, $answer WHERE changes() = 0;
                """;
            add.Parameters.AddWithValue("$key", messageId);
            add.Parameters.AddWithValue("$answer", answerId);
            add.Parameters.AddWithValue("$item", item);
            add.Parameters.AddWithValue("$cents", cents);
            add.ExecuteNonQuery();
        }

        using (var answer = connection.CreateCommand())
        {
            answer.CommandText = "UPDATE repayments SET status = $answer, rest = $rest, answer_id = $id, item_id = NULL WHERE message_id = $key";
            answer.Parameters.AddWithValue("$answer", PaymentAppAnswers.PaidBack);
            answer.Parameters.AddWithValue("$id", answerId);
            answer.Parameters.AddWithValue("$rest", leftAfter > 0 && rest is not null ? rest : DBNull.Value);
            answer.Parameters.AddWithValue("$key", messageId);
            answer.ExecuteNonQuery();
        }

        var after = ReadOne(connection, messageId)!;
        transaction.Commit();
        return new OpReply(PaymentAppAnswers.PaidBackReply(after));
    }

    /// <summary>Moved my own money, for the waiting payment from this payer (or the oldest). Typed or asked for in Ask.</summary>
    public OpReply ClearRepayment(string? payer) =>
        FindWaiting(payer) is { } repayment ? AnswerById(repayment.MessageId, PaymentAppAnswers.Moved) : new OpReply(PaymentAppAnswers.NoneWaiting);

    /// <summary>Moved my own money, for one exact payment, or for the rest of one partly paid back.</summary>
    public OpReply ClearRepaymentById(string messageId) => AnswerById(messageId, PaymentAppAnswers.Moved);

    /// <summary>Money I earned or was given, for one exact payment, or for the rest of one partly paid back.</summary>
    public OpReply CountRepaymentAsIncome(string messageId) => AnswerById(messageId, PaymentAppAnswers.Income);

    /// <summary>Only a payment still waiting is answered, so one answered meanwhile keeps its answer.</summary>
    private OpReply AnswerById(string messageId, string answer)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        if (ReadOne(connection, messageId) is not { IsWaiting: true } repayment)
        {
            return new OpReply(PaymentAppAnswers.AlreadyAnswered);
        }

        using (var command = connection.CreateCommand())
        {
            // Partly paid back, it's the rest that's answered; otherwise the whole payment.
            command.CommandText = repayment.Answer == PaymentAppAnswers.PaidBack && repayment.SharedCents > 0
                ?"UPDATE repayments SET rest = $answer WHERE message_id = $key"
                : "UPDATE repayments SET status = $answer, rest = NULL, answer_id = NULL, item_id = NULL WHERE message_id = $key";
            command.Parameters.AddWithValue("$answer", answer);
            command.Parameters.AddWithValue("$key", messageId);
            command.ExecuteNonQuery();
        }

        var after = ReadOne(connection, messageId)!;
        transaction.Commit();
        return new OpReply(after.Answer == PaymentAppAnswers.PaidBack && after.SharedCents > 0 ? PaymentAppAnswers.PaidBackReply(after)
            : answer == PaymentAppAnswers.Income ? PaymentAppAnswers.CountsAsIncome(after)
            : PaymentAppAnswers.NotCounted(after));
    }

    /// <summary>Takes an answer back, so the payment is asked about again. Every share comes off its purchase with it.</summary>
    public OpReply ReopenRepayment(string messageId)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        if (ReadOne(connection, messageId) is not { } repayment || repayment.Answer == PaymentAppAnswers.Waiting && repayment.SharedCents == 0)
        {
            return new OpReply("That payment is already waiting for an answer");
        }

        if (!PaymentAppAnswers.CanChange(repayment))
        {
            return new OpReply(PaymentAppAnswers.SettledBefore);
        }

        using (var command = connection.CreateCommand())
        {
            command.CommandText = """
                DELETE FROM repayment_shares WHERE repayment_key = $key OR answer_id = (SELECT answer_id FROM repayments WHERE message_id = $key);
                UPDATE repayments SET status = $waiting, rest = NULL, answer_id = NULL, item_id = NULL WHERE message_id = $key;
                """;
            command.Parameters.AddWithValue("$waiting", PaymentAppAnswers.Waiting);
            command.Parameters.AddWithValue("$key", messageId);
            command.ExecuteNonQuery();
        }

        transaction.Commit();
        return new OpReply(PaymentAppAnswers.AskedAgain(repayment));
    }

    private static string? AnswerIdOf(SqliteConnection connection, string messageId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT answer_id FROM repayments WHERE message_id = $key";
        command.Parameters.AddWithValue("$key", messageId);
        return command.ExecuteScalar() as string;
    }

    private PaymentAppRepayment? FindWaitingByKey(string messageId) =>
        GetWaitingRepayments().FirstOrDefault(waiting => waiting.MessageId == messageId);

    private PaymentAppRepayment? FindWaiting(string? payer)
    {
        var waiting = GetWaitingRepayments();
        return string.IsNullOrWhiteSpace(payer)
            ? waiting.FirstOrDefault()
            : waiting.FirstOrDefault(repayment => repayment.Payer.Contains(payer.Trim(), StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>Charges with money still unrepaid, newest first.</summary>
    private static List<(long Id, string Title, string? Category, long LeftCents, DateOnly Date)> Purchases(SqliteConnection connection, DateOnly from, DateOnly through)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT i.id, i.title, i.category, i.amount_cents - {RepaidSql("i")}, {SpendDay}
            FROM items i JOIN captures c ON c.id = i.capture_id
            WHERE i.kind = 'Expense' AND i.canceled = 0 AND i.one_off = 0 AND i.amount_cents > {RepaidSql("i")}
              AND {SpendDay} BETWEEN $from AND $through AND {CountedSql("i")}
            ORDER BY {SpendDay} DESC, i.id DESC
            """;
        command.Parameters.AddWithValue("$from", from.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", through.ToString("O", CultureInfo.InvariantCulture));

        var rows = new List<(long, string, string?, long, DateOnly)>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            rows.Add((reader.GetInt64(0), reader.GetString(1), reader.IsDBNull(2) ? null : reader.GetString(2), reader.GetInt64(3),
                DateOnly.Parse(reader.GetString(4), CultureInfo.InvariantCulture)));
        }

        return rows;
    }

    /// <summary>The shares table and the columns answers need.</summary>
    private void AddPaymentAppColumns()
    {
        Execute(SharesTableSql);
        AddColumnIfMissing("repayments", "rest", "TEXT");
        AddColumnIfMissing("repayments", "answer_id", "TEXT");
        AddColumnIfMissing("repayments", "same_money", "TEXT");
        AddColumnIfMissing("repayments", "also_key", "TEXT");
        AddColumnIfMissing("repayment_shares", "answer_id", "TEXT");
    }

    /// <summary>
    /// Once, payments answered before answers were kept this way.
    /// Nothing about money changes: a payment matched to a purchase added its money to the purchase's repaid amount,
    /// which stays exactly as it was, and the payment stays matched (<see cref="PaymentAppAnswers.Settled"/>), counted
    /// nowhere else. Only cleared ones ("Not a repayment", counted nowhere) are called moved, which is the same.
    /// A copy of the database is made first, kept apart from the daily ones, and it's all one write with the
    /// preference set last, so a failure leaves everything as it was and the next start tries again.
    /// </summary>
    private void UpgradeOldRepayments(DateTime now)
    {
        if (GetPreference(PaymentAppUpgradeKey) is not null)
        {
            return;
        }

        using var lease = Connect(out var connection);
        if (ScalarLong(connection, $"SELECT COUNT(*) FROM repayments WHERE status IN ('{OldCleared}', '{PaymentAppAnswers.Settled}')") > 0)
        {
            try
            {
                SaveCopy(now, BeforePaymentAppSuffix);
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException or SqliteException)
            {
                // Nothing about money changes, so it goes ahead without the copy.
            }
        }

        using var transaction = Begin(connection);
        if (ReadPreference(connection, PaymentAppUpgradeKey) is not null)
        {
            return;
        }

        RunSql(connection, $"UPDATE repayments SET status = '{PaymentAppAnswers.Moved}', item_id = NULL WHERE status = '{OldCleared}'");
        WritePreference(connection, PaymentAppUpgradeKey, "1");
        transaction.Commit();
    }
}

/// <summary>The payment a Discord card asks about, and whether it's still waiting for an answer.</summary>
public sealed record RepaymentCard(PaymentAppRepayment Repayment, bool Waiting);

/// <summary>A purchase a waiting payment might have paid back. LeftCents is what's still unrepaid on it.</summary>
public sealed record RepaymentCandidate(long ItemId, string Title, DateOnly Date, long LeftCents);
