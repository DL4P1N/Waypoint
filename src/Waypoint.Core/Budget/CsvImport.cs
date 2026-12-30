using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Budget;

/// <summary>Turns a card statement's merchant text into a readable name, so one store groups as one.</summary>
public static partial class MerchantName
{
    /// <summary>Big national chains whose statement text varies by store. A bank profile's merchantNames come first.</summary>
    private static readonly (string Match, string Name)[] Known =
    [
        ("DOMINO'S", "Domino's"), ("DOMINOS", "Domino's"), ("TACO BELL", "Taco Bell"), ("BURGER KING", "Burger King"),
        ("POPEYES", "Popeyes"), ("FIVE GUYS", "Five Guys"), ("SHAKE SHACK", "Shake Shack"), ("DUNKIN", "Dunkin'"),
        ("JIMMY JOHN", "Jimmy John's"), ("JERSEY MIKE", "Jersey Mike's"), ("ARBY'S", "Arby's"), ("POSTMATES", "Postmates"),
        ("INSTACART", "Instacart"), ("KROGER", "Kroger"), ("SAFEWAY", "Safeway"), ("PUBLIX", "Publix"),
        ("WHOLEFDS", "Whole Foods"), ("WHOLE FOODS", "Whole Foods"), ("H-E-B", "H-E-B"), ("MEIJER", "Meijer"), ("WEGMANS", "Wegmans"),
    ];

    public static string Clean(string raw)
    {
        foreach (var pair in BankProfiles.Current.MerchantNames)
        {
            if (raw.Contains(pair[0], StringComparison.OrdinalIgnoreCase))
            {
                return pair[1];
            }
        }

        foreach (var (match, name) in Known)
        {
            if (raw.Contains(match, StringComparison.OrdinalIgnoreCase))
            {
                return name;
            }
        }

        var text = Prefix().Replace(Tail().Replace(ColumnGap().Split(raw.Trim())[0], ""), "").Trim();
        if (text.Length == 0)
        {
            return raw.Trim();
        }

        return text.Any(char.IsLower) ? text : CultureInfo.InvariantCulture.TextInfo.ToTitleCase(text.ToLowerInvariant());
    }

    /// <summary>
    /// Whether a merchant rule covers a purchase's name, both in lower case: the name holds the rule's text where a
    /// word starts. So "art" covers "art supply co" and "arts and crafts" but not "walmart" or "instacart", which
    /// only happen to have those letters inside them, and "trader joe" still covers "trader joes". An empty rule
    /// covers nothing. The phone's MerchantName.ruleCovers is the same.
    /// </summary>
    public static bool RuleCovers(string lowerTitle, string rule)
    {
        if (rule.Length == 0)
        {
            return false;
        }

        for (var at = lowerTitle.IndexOf(rule, StringComparison.Ordinal); at >= 0; at = lowerTitle.IndexOf(rule, at + 1, StringComparison.Ordinal))
        {
            if (at == 0 || !char.IsLetter(lowerTitle[at - 1]) || !char.IsLetter(rule[0]))
            {
                return true;
            }
        }

        return false;
    }

    /// <summary>Whether two names for one purchase share a word, such as "Target" and "TARGET #12".</summary>
    public static bool Same(string one, string other) =>
        SearchIndex.Mentions(other, Clean(one)) || SearchIndex.Mentions(one, Clean(other));

    [GeneratedRegex(@"\s{2,}")]
    private static partial Regex ColumnGap();

    [GeneratedRegex(@"\s*(?:#\s?\d.*|\d{3}-\d{3}-\d{4}.*|\s\d{5,}.*|\s[A-Z][A-Za-z]+\s[A-Z]{2}$|\s[A-Z]{2}$)")]
    private static partial Regex Tail();

    [GeneratedRegex(@"^(?:TST\*|SQ\s?\*|PRC\*|PAYPAL\s?\*|PP\*|SP\s)\s*")]
    private static partial Regex Prefix();
}

/// <summary>
/// Reads card exports by their column names. A file with the rewards card's type column (DEBIT or CREDIT) shows
/// purchases as negative, and other files show them as positive. Card payments are left out.
/// </summary>
public static partial class CsvImport
{
    /// <summary>Paying a card, or its rewards, isn't spending or a refund. The card profiles can add their own wording.</summary>
    private static readonly string[] NotSpendingWords = ["PAYMENT", "AUTOPAY", "STATEMENT CREDIT"];

    private static bool IsNotSpending(string text) =>
        NotSpendingWords.Concat(BankProfiles.Current.Cards.SelectMany(card => card.ExportPaymentDescriptors.Concat(card.CreditDescriptors)))
            .Any(word => text.Contains(word, StringComparison.OrdinalIgnoreCase));

    /// <summary>
    /// A rewards or statement credit in a card's export. It lowers the card like a payment, but no money left checking for it.
    /// </summary>
    public static bool IsCardCredit(string text) =>
        BankProfiles.Current.Cards.SelectMany(card => card.CreditDescriptors).Append("STATEMENT CREDIT")
            .Any(word => text.Contains(word, StringComparison.OrdinalIgnoreCase));

    /// <summary>Wording for a payment sent back, such as one returned unpaid or reversed.</summary>
    internal static bool IsReversal(string text) => Reversal().IsMatch(text);

    [GeneratedRegex(@"\b(?:RETURN(?:ED)?|REVERS(?:AL|ED|E))\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Reversal();

    /// <summary>The purchase date column's possible names, lower case: the card profiles' own, then the usual ones.</summary>
    internal static string[] DateHeaders() =>
        BankProfiles.Current.Cards.SelectMany(card => card.CsvDateHeaders).Select(header => header.Trim().ToLowerInvariant())
            .Where(header => header.Length > 0).Append("transaction date").Distinct().ToArray();

    // Card issuers name the same categories differently, so each group is the names cards use, then the names it
    // may have here, best first. "Meals out" is the default name for eating out and is often renamed.
    private static readonly (string[] Bank, string[] Here)[] CategoryGroups =
    [
        (["Groceries", "Grocery", "Grocery Stores", "Supermarkets", "Supermarket"], ["Groceries", "Grocery"]),
        (RestaurantPurchases.BankNames, ["Meals out", "Food", "Restaurants", "Eating out", "Dining"]),
        (["Gas", "Gas Stations", "Gasoline", "Fuel"], ["Gas", "Fuel"]),
        (["Travel", "Airlines", "Lodging", "Hotels"], ["Travel"]),
        (["Merchandise", "Shopping", "Department Stores", "General Merchandise"], ["Shopping"]),
        (["Entertainment"], ["Entertainment"]),
    ];

    private static readonly Dictionary<string, string[]> BankCategories = CategoryGroups
        .SelectMany(group => group.Bank.Select(bank => (bank, group.Here)))
        .ToDictionary(pair => pair.bank, pair => pair.Here, StringComparer.OrdinalIgnoreCase);

    /// <summary>
    /// A bank's category as the names it might go by here, best first, or null when it isn't one of the known
    /// groups. Bank sync uses the same groups as card exports.
    /// </summary>
    public static IReadOnlyList<string>? SuggestedCategories(string? bank) => bank is null ? null : BankCategories.GetValueOrDefault(bank.Trim());

    /// <summary>
    /// The rewards card profile's type column is how that card's exports differ from the other card's.
    /// </summary>
    public static bool IsTypeColumnExport(string csv) => HasTypeColumn(Headers(csv));

    private static bool HasTypeColumn(List<string> headers) =>
        headers.Contains(BankProfiles.Current.RewardsCard.TypeColumn.Trim().ToLowerInvariant());

    /// <summary>The first record's cells, trimmed and lower case.</summary>
    private static List<string> Headers(string csv) => StatementShape.Of(csv).Headers;

    /// <summary>A bank or card export, which the import reads, rather than a CSV that's just a file.</summary>
    public static bool IsStatement(string csv) => CheckingImport.IsChecking(csv) || IsCardExport(csv) || PaymentAppImport.IsExport(csv);

    /// <summary>Every record of a file, its header included.</summary>
    internal static IEnumerable<CsvRecord> AllRecords(string csv) => Records(csv);

    /// <summary>Only a real card export is imported. Any other CSV with a date and an amount is just a file.</summary>
    public static bool IsCardExport(string csv)
    {
        var shape = StatementShape.Of(csv);
        var headers = shape.Headers;
        return Find(headers, "description", "name", "merchant") >= 0
            && (Find(headers, "amount") >= 0 || shape.HasPair)
            && (HasTypeColumn(headers) || Find(headers, DateHeaders()) >= 0);
    }

    public static IReadOnlyList<ImportedTransaction> Parse(string csv) => Read(csv).Purchases;

    /// <summary>
    /// Payments and rewards credits, as positive amounts, which lower a card's balance. A payment sent back is negative,
    /// so it puts the balance back up.
    /// </summary>
    public static IReadOnlyList<ImportedTransaction> ParsePayments(string csv) => Read(csv).Payments;

    /// <summary>
    /// A card export's purchases, its payments and rewards credits, and how many rows couldn't be read (no date or
    /// amount where the columns say), so those are counted rather than quietly left out.
    /// </summary>
    /// <param name="dates">What's known about which comes first in the account's dates, and where what the file showed is put.</param>
    /// <param name="minus">What the file's minus amounts are, once the person said.</param>
    /// <param name="before">The file's text as it read before files that aren't UTF-8 were told apart, when that differs.</param>
    /// <exception cref="MinusUnclear">Nothing in the file shows whether its amounts are purchases or refunds.</exception>
    public static CardExport Read(string csv, DateOnly? today = null, DateOrderKnown? dates = null, MinusIs? minus = null, string? before = null)
    {
        var readOn = today ?? DateOnly.FromDateTime(DateTime.Now);
        var known = dates ?? new();
        var now = ReadAs(csv, readOn, known, minus, old: false);
        var earlier = Earlier(now.Records, () => ReadAs(before ?? csv, readOn, known.Copy(), null, old: true));
        var purchases = now.Purchases.Select(found =>
            earlier?.GetValueOrDefault(found.Record) is { } was && (was.Date, was.Description, was.AmountCents) != (found.Row.Date, found.Row.Description, found.Row.AmountCents)
                ? found.Row with { Old = new OldRead(was.Date, was.Description, was.AmountCents) }
                : found.Row).ToList();
        return new CardExport(purchases, now.Payments, now.Unreadable);
    }

    /// <summary>A card file's rows, each purchase with the record it came from.</summary>
    private sealed record CardReading(List<(int Record, ImportedTransaction Row)> Purchases, List<ImportedTransaction> Payments, int Unreadable, int Records);

    /// <summary>
    /// The purchases a file gave before it was read as it is now, by record, or null when it gave none: it was refused
    /// then, or its lines fell differently.
    /// </summary>
    private static Dictionary<int, ImportedTransaction>? Earlier(int records, Func<CardReading> read)
    {
        try
        {
            var was = read();
            return was.Records == records ? was.Purchases.ToDictionary(found => found.Record, found => found.Row) : null;
        }
        catch (FormatException)
        {
            return null;
        }
    }

    /// <param name="old">Reads the file as it was read before, for the keys its rows were kept under then.</param>
    private static CardReading ReadAs(string csv, DateOnly readOn, DateOrderKnown dates, MinusIs? minus, bool old)
    {
        var shape = StatementShape.Of(csv, old);
        if (shape.IsEmpty)
        {
            // Said outright, so an empty export isn't mistaken for one whose purchases were all counted already.
            throw new FormatException("That file is empty.");
        }

        var headers = shape.Headers;
        var date = Find(headers, [.. DateHeaders(), "date"]);
        var description = Find(headers, "description", "name", "merchant");
        var amount = Find(headers, "amount");
        var category = Find(headers, "category");
        if (date < 0 || description < 0 || (amount < 0 && !shape.HasPair))
        {
            throw new FormatException("That CSV doesn't have date, description, and amount columns.");
        }

        // A running balance is a bank account's, where a deposit isn't a refund. Beside one amount column it's only
        // read as a card when something in the file is a card's own.
        if (old
            ? shape.HasPair && headers.Any(header => header.Contains("balance") || header.Contains("running bal"))
            : headers.Any(StatementShape.IsBalance) && (shape.HasPair || !ShowsCard(shape, description)))
        {
            throw new FormatException(BankAccountExport);
        }

        var (rows, amountColumn, bankSigned, order, dots) = shape.Amounts(date, description, amount, readOn, dates, card: true);
        var typed = HasTypeColumn(headers);

        // Which way the amounts go: said by the columns, by the type column's words, or by the person. Otherwise a
        // file with the type column shows purchases as minus and any other shows them as plus, and what's in it has
        // to bear that out below.
        bool? told = bankSigned ? true : typed && !old ? TypeSays(rows, headers.IndexOf(TypeColumn()), date, amountColumn, description, readOn, order, dots) : null;
        var negativeIsSpending = told ?? (minus is { } said ? said == MinusIs.Purchases : typed);
        var transactions = new List<(int Record, ImportedTransaction Row)>();
        var payments = new List<ImportedTransaction>();
        var unreadable = 0;
        var paymentsAsPurchases = 0;
        var plainPayment = false;
        (string Title, string Written, DateOnly Date)? example = null;

        foreach (var (at, record) in rows.Index())
        {
            switch (ReadRow(record, date, amountColumn, description, readOn, order, out var day, out var value, dots, countUndated: !old))
            {
                case RowRead.Skip:
                    continue;
                case RowRead.Unreadable:
                    unreadable++;
                    continue;
            }

            var cells = record.Cells;
            var text = cells[description].Trim();
            // Read whole by TryReadAmount, so it's within a trillion dollars.
            var cents = Cents.Of(value, MidpointRounding.ToEven)!.Value;

            // Payment wording only counts on money coming in, in the file's own sign convention: a type column file
            // shows purchases as negative and the others show them as positive. A purchase whose name happens to say
            // PAYMENT is still a purchase. A payment sent back, such as one returned unpaid, puts the balance back up
            // without being spending.
            var isCredit = negativeIsSpending ? cents > 0 : cents < 0;
            var paying = IsNotSpending(text) || (bankSigned && ShortPayment().IsMatch(text));
            if (paying && (isCredit || IsReversal(text)))
            {
                plainPayment |= isCredit && IsPlainPayment(text);
                payments.Add(new ImportedTransaction(day, text, isCredit ? Math.Abs(cents) : -Math.Abs(cents)));
                continue;
            }

            if (paying)
            {
                paymentsAsPurchases++;
            }

            if (isCredit && example is null && !SaysRefund().IsMatch(text))
            {
                example = (text, cells[amountColumn].Trim(), day);
            }

            var bank = category >= 0 && category < cells.Count ? cells[category].Trim() : null;
            var suggested = bank is null ? null : BankCategories.GetValueOrDefault(bank);
            transactions.Add((at, new ImportedTransaction(day, text, negativeIsSpending ? -cents : cents, null, suggested, RestaurantPurchases.IsBankRestaurant(bank))));
        }

        // Purchases are positive by here, whatever the file's way round. Mostly money coming in, or a payment that
        // reads as a purchase, says the file goes the other way, and every purchase would be taken for a refund.
        var comingIn = transactions.Count(found => found.Row.AmountCents < 0);
        var unexplained = transactions.Count(found => found.Row.AmountCents < 0 && !SaysRefund().IsMatch(found.Row.Description));
        var goingOut = transactions.Count(found => found.Row.AmountCents > 0);
        var otherWay = (comingIn >= 3 && comingIn > 2 * goingOut) || (paymentsAsPurchases > 0 && unexplained > goingOut - paymentsAsPurchases);
        if (old)
        {
            if (!bankSigned && otherWay)
            {
                throw new FormatException(OtherWayRound);
            }
        }
        else if (told is null && minus is null)
        {
            // Money coming in that doesn't say it's a refund could be a purchase written the other way round. Fewer
            // of those than purchases are refunds, as a card has more purchases than money back, and so are they
            // beside a payment to the card that reads the file's way. With less to go on than that, the person is
            // asked.
            var purchases = goingOut - paymentsAsPurchases;
            var shown = plainPayment || purchases > comingIn;
            if (otherWay || (unexplained > 0 && !shown))
            {
                var (title, written, on) = example ?? transactions.Select(found => (found.Row.Description, Written(found.Row.AmountCents, negativeIsSpending), found.Row.Date)).First();
                throw new MinusUnclear(title, written, on, otherWay ? OtherWayRound : MinusUnclear.CantTell);
            }
        }

        return new CardReading(transactions, payments, unreadable, rows.Count);
    }

    /// <summary>An amount as its file had it, for a row whose cell isn't to hand.</summary>
    private static string Written(long cents, bool negativeIsSpending) =>
        ((negativeIsSpending ? -cents : cents) / 100m).ToString("0.00", CultureInfo.InvariantCulture);

    private static string TypeColumn() => BankProfiles.Current.RewardsCard.TypeColumn.Trim().ToLowerInvariant();

    /// <summary>
    /// Whether a type column file's purchases are its minus amounts, by the rows whose type says what they are: a sale
    /// is money spent and a return is money back. Null when no row says. Payments say nothing, as one sent back has the
    /// other sign, and nor does credit, which could be the kind of card. Rows that speak against each other can't be
    /// read either way.
    /// </summary>
    private static bool? TypeSays(List<CsvRecord> rows, int type, int date, int amountColumn, int description, DateOnly readOn, DateOrder order, bool dots)
    {
        var (spentMinus, spentPlus, backMinus, backPlus) = (false, false, false, false);
        foreach (var record in rows)
        {
            if (ReadRow(record, date, amountColumn, description, readOn, order, out _, out var value, dots) != RowRead.Transaction || value == 0 || type >= record.Cells.Count)
            {
                continue;
            }

            var word = record.Cells[type].Trim().ToLowerInvariant();
            if (word is "sale" or "purchase" or "debit")
            {
                spentMinus |= value < 0;
                spentPlus |= value > 0;
            }
            else if (word is "return" or "refund")
            {
                backMinus |= value < 0;
                backPlus |= value > 0;
            }
        }

        if ((spentMinus && spentPlus) || (backMinus && backPlus) || (spentMinus && backMinus) || (spentPlus && backPlus))
        {
            throw new FormatException(AmountsUnclear);
        }

        return spentMinus || backPlus ? true : spentPlus || backMinus ? false : null;
    }

    /// <summary>
    /// Whether a file with a running balance column is still a card's: its date column is one a card profile names, a
    /// row's type is a sale or a return, or a row reads as paying the card in the card's own words. Without any of
    /// those it can't be told from a savings or checking account, whose money in would be taken for refunds.
    /// </summary>
    private static bool ShowsCard(StatementShape shape, int description)
    {
        var headers = shape.Headers;
        if (BankProfiles.Current.Cards.SelectMany(card => card.CsvDateHeaders).Select(header => header.Trim().ToLowerInvariant()).Any(header => header.Length > 0 && headers.Contains(header)))
        {
            return true;
        }

        var type = headers.IndexOf(TypeColumn());
        var words = BankProfiles.Current.Cards.SelectMany(card => card.ExportPaymentDescriptors.Concat(card.CreditDescriptors))
            .Where(word => word.Trim().Length > 0).Append("PAYMENT THANK YOU").Append("STATEMENT CREDIT").ToList();
        string Cell(CsvRecord row, int column) => column >= 0 && column < row.Cells.Count ? row.Cells[column].Trim() : "";
        return shape.Rows.Any(row =>
            Cell(row, type).ToLowerInvariant() is "sale" or "return"
            || words.Any(word => Cell(row, description).Contains(word, StringComparison.OrdinalIgnoreCase)));
    }

    private static readonly HashSet<string> PaymentWords = new(StringComparer.OrdinalIgnoreCase)
    {
        "PAYMENT", "PYMT", "PMT", "AUTOPAY", "ONLINE", "MOBILE", "WEB", "INTERNET", "ELECTRONIC", "AUTOMATIC", "AUTO", "RECEIVED", "THANK", "YOU", "FOR", "YOUR", "ACH", "E",
    };

    /// <summary>
    /// A payment to the card with no shop's name in it, such as ONLINE PAYMENT or PAYMENT THANK YOU, or in a card
    /// profile's own words. A shop whose name says PAYMENT or AUTOPAY isn't one.
    /// </summary>
    private static bool IsPlainPayment(string text) =>
        NotLetters().Split(text).All(word => word.Length == 0 || PaymentWords.Contains(word))
        || BankProfiles.Current.Cards.SelectMany(card => card.ExportPaymentDescriptors.Concat(card.CreditDescriptors))
            .Append("STATEMENT CREDIT").Any(word => word.Trim().Length > 0 && text.Contains(word, StringComparison.OrdinalIgnoreCase));

    [GeneratedRegex("[^A-Za-z]+")]
    private static partial Regex NotLetters();

    private const string BankAccountExport =
        "That looks like a bank account export, not a card's, so nothing was imported from it. If it's your checking account, put two of its column names in checking's csvHeaders in bank-profiles.json.";

    private const string OtherWayRound =
        "Most amounts in that file look like money coming in, so I can't tell purchases from refunds. Nothing was imported from it.";

    private const string AmountsUnclear = "I can't tell which way the amounts in that file go, so nothing was imported from it.";

    /// <summary>Money back that says so is no sign of the file going the other way.</summary>
    [GeneratedRegex(@"\b(?:REFUND(?:ED)?|RETURN(?:ED)?)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex SaysRefund();

    /// <summary>How a payment is often cut short, read only in files whose columns say the direction.</summary>
    [GeneratedRegex(@"\b(?:PYMT|PMT)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex ShortPayment();

    /// <summary>What a data row turned out to be.</summary>
    internal enum RowRead
    {
        Transaction,

        /// <summary>Not a transaction at all, such as a total, a summary line, or a line with no amount.</summary>
        Skip,

        /// <summary>Looks like a transaction, but its date or amount can't be read, or the line itself was broken.</summary>
        Unreadable,
    }

    /// <summary>
    /// Reads a row's date and amount. Totals, summary blocks and lines with no amount are passed over without counting
    /// as unreadable: a row counts as unreadable when it has an amount and a date that can't be read, when it has an
    /// amount and a name but no date at all, as a row still pending has, or when its line was broken, such as by a
    /// stray quote.
    /// </summary>
    /// <param name="dots">The file's dots are between thousands (<see cref="StatementShape.Amounts"/>).</param>
    /// <param name="countUndated">Counts a row with an amount and a name but no date. Off for reading a file as it was read before.</param>
    internal static RowRead ReadRow(CsvRecord record, int dateColumn, int amountColumn, int textColumn, DateOnly today, DateOrder order, out DateOnly day, out decimal value, bool dots = false, bool countUndated = false)
    {
        day = default;
        value = 0;
        if (record.Broken)
        {
            return RowRead.Unreadable;
        }

        var cells = record.Cells;
        var dateCell = dateColumn < cells.Count ? cells[dateColumn].Trim() : "";
        var amountCell = amountColumn < cells.Count ? cells[amountColumn].Trim() : "";
        if (amountCell.Length == 0 || (textColumn < cells.Count && IsSummary(cells[textColumn])))
        {
            return RowRead.Skip;
        }

        if (!dateCell.Any(char.IsAsciiDigit))
        {
            return countUndated && textColumn < cells.Count && cells[textColumn].Trim().Length > 0 && TryReadAmount(amountCell, out _, dots)
                ? RowRead.Unreadable
                : RowRead.Skip;
        }

        return textColumn < cells.Count && TryReadDate(dateCell, today, out day, order) && TryReadAmount(amountCell, out value, dots)
            ? RowRead.Transaction
            : RowRead.Unreadable;
    }

    /// <summary>
    /// A line that sums others up, such as "Total" or "Total purchases", or says what the account held, such as
    /// "Opening balance", and not a shop with total in its name.
    /// </summary>
    internal static bool IsSummary(string description) => Summary().IsMatch(description.Trim()) || BalanceLine().IsMatch(description.Trim());

    [GeneratedRegex(@"^(?:(?:opening|closing|beginning|ending|starting|previous|new|statement|current|available) +balance|balance +(?:brought +|carried +)?forward|total +(?:amount +)?due) *:?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex BalanceLine();

    [GeneratedRegex(@"^(?:(?:grand|statement|sub)[ -]?)?totals?(?: +(?:purchases?|payments?|debits?|credits?|charges?|fees?|amount|spent|spending|deposits?|withdrawals?|transactions?))?(?: +for +(?:the +)?(?:period|month|statement))? *:?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Summary();

    private static readonly Regex TimeAfterDate = new(@"[ \t]+[0-9]{1,2}:[0-9]{2}(?::[0-9]{2}(?:\.[0-9]+)?)?(?:[ \t]*[AP]M)?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    /// <summary>How far ahead a date with no year may be and still be this year's.</summary>
    internal const int DaysAhead = 7;

    private static readonly string[] MonthNames = ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"];
    private static readonly string[] WeekdayNames = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"];

    /// <summary>
    /// A row's date, month first unless <paramref name="order"/> says the day is, with or without a time after it:
    /// "12/09/2026", "12-9-26", "12.09.2026", year first ("2026-12-09", "2026/12/09"), or with the month's name
    /// ("Dec 9, 2026", "9 Dec 2026", "Wed, 09 Dec 2026", "Sept 9 2026"). A date without a year ("12/30") is this
    /// year's, or last year's when that would be more than a week ahead, since a statement tells what has happened: in
    /// January, December is last year's. It's spelled out here and not left to .NET, so the phones' StatementCsv.readDate
    /// reads every date the same.
    /// </summary>
    internal static bool TryReadDate(string cell, DateOnly today, out DateOnly day, DateOrder order = DateOrder.MonthFirst)
    {
        var text = WithoutTime(cell);
        var found = ReadDate(order == DateOrder.DayFirst ? StatementShape.Swapped(text) : text, today);
        day = found ?? default;
        return found is not null;
    }

    private static DateOnly? ReadDate(string text, DateOnly today)
    {
        static int Number(Group group) => int.Parse(group.Value, NumberStyles.None, CultureInfo.InvariantCulture);
        if (IsoDate().Match(text) is { Success: true } iso)
        {
            return On(Number(iso.Groups[1]), Number(iso.Groups[2]), iso.Groups[3].Success ? Number(iso.Groups[3]) : 1);
        }

        if (NumberDate().Match(text) is { Success: true } match)
        {
            var (first, second, third) = (match.Groups[1], Number(match.Groups[3]), match.Groups[4]);
            return first.Length switch
            {
                4 => On(Number(first), second, third.Success ? Number(third) : 1),
                > 2 => null,
                _ when !third.Success => WithoutYear(Number(first), second, today),
                _ => Year(third.Value) is { } year ? On(year, Number(first), second) : null,
            };
        }

        return NamedDate(text, today);
    }

    /// <summary>A date with its month named: "Dec 9, 2026", "9-Dec-2026", "December 9 2026", "Dec 2026".</summary>
    private static DateOnly? NamedDate(string text, DateOnly today)
    {
        var parts = DateMarks().Split(text).Where(part => part.Length > 0).ToList();
        if (parts.Count is 0 or > 4)
        {
            return null;
        }

        int? month = null;
        var weekday = false;
        var numbers = new List<string>();
        foreach (var part in parts)
        {
            var lower = part.ToLowerInvariant();
            var named = lower.Length >= 3 ? Array.FindIndex(MonthNames, name => name.StartsWith(lower, StringComparison.Ordinal)) : -1;
            if (lower.All(char.IsAsciiDigit))
            {
                numbers.Add(part);
            }
            else if (named >= 0 && month is null)
            {
                month = named + 1;
            }
            else if (lower.Length >= 3 && !weekday && WeekdayNames.Any(name => name.StartsWith(lower, StringComparison.Ordinal)))
            {
                weekday = true;
            }
            else
            {
                return null;
            }
        }

        if (month is not { } m || numbers.Count is 0 or > 2)
        {
            return null;
        }

        // A long run of digits is no year, and one too long for a number at all must not end the whole import.
        var written = numbers.FirstOrDefault(number => number.Length >= 3);
        int? year = null;
        if (written is not null)
        {
            if (!int.TryParse(written, NumberStyles.None, CultureInfo.InvariantCulture, out var value) || value > MaxYear)
            {
                return null;
            }

            year = value;
        }

        var rest = numbers.Where(number => number != written).ToList();
        static int Small(string number) => int.Parse(number, NumberStyles.None, CultureInfo.InvariantCulture);
        return (year, rest.Count) switch
        {
            ({ } y, 0) => On(y, m, 1),
            ({ } y, 1) when rest[0].Length <= 2 => On(y, m, Small(rest[0])),
            (null, 1) => WithoutYear(m, Small(numbers[0]), today),
            (null, 2) => Year(numbers[1]) is { } y ? On(y, m, Small(numbers[0])) : null,
            _ => null,
        };
    }

    /// <summary>A year as written: two digits are 1950 to 2049.</summary>
    private static int? Year(string text)
    {
        var value = int.Parse(text, NumberStyles.None, CultureInfo.InvariantCulture);
        return text.Length <= 2 ? value <= 49 ? 2000 + value : 1900 + value : value >= 1 ? value : null;
    }

    private const int MaxYear = 9999;

    /// <summary>The year is picked first and the date made in it, so February 29 is never moved to the 28th.</summary>
    private static DateOnly? WithoutYear(int month, int day, DateOnly today) =>
        On(today.Year, month, day) is { } thisYear && thisYear <= today.AddDays(DaysAhead) ? thisYear : On(today.Year - 1, month, day);

    private static DateOnly? On(int year, int month, int day) =>
        year is >= 1 and <= MaxYear && month is >= 1 and <= 12 && day >= 1 && day <= DateTime.DaysInMonth(year, month) ? new DateOnly(year, month, day) : null;

    [GeneratedRegex(@"^([0-9]{4})-([0-9]{1,2})(?:-([0-9]{1,2}))?(?:T[0-9]{1,2}:[0-9]{2}(?::[0-9]{2}(?:\.[0-9]+)?)?)?$")]
    private static partial Regex IsoDate();

    [GeneratedRegex(@"^([0-9]{1,4})([/.-])([0-9]{1,2})(?:\2([0-9]{1,4}))?$")]
    private static partial Regex NumberDate();

    /// <summary>What stands between the parts of a date with its month named.</summary>
    [GeneratedRegex(@"[ \t,/.-]+")]
    private static partial Regex DateMarks();

    /// <summary>"12/30" and "Dec 30" have no year, and .NET gives them the current one. "12/30/26" and "Dec 30 26" have one.</summary>
    private static bool IsYearless(string text)
    {
        var numbers = Regex.Matches(text, @"\d+");
        return numbers.All(number => number.Length <= 2) && numbers.Count == (text.Any(char.IsAsciiLetter) ? 1 : 2);
    }

    /// <summary>Whether any date in a statement has no year, so what it's read as depends on the day it's read, whichever comes first in it.</summary>
    internal static bool HasYearlessDates(string csv)
    {
        var today = DateOnly.FromDateTime(DateTime.Now);
        return StatementShape.Of(csv).DateCells().Select(WithoutTime)
            .Any(text => IsYearless(text) && (TryReadDate(text, today, out _) || TryReadDate(text, today, out _, DateOrder.DayFirst)));
    }

    /// <summary>
    /// A date cell without a time after it, and without spaces around the marks in a date of numbers ("03 / 02 / 2026").
    /// Spaces that don't break a line count as spaces, and numbers with only spaces between them ("03 02 2026") read as
    /// if a mark were there.
    /// </summary>
    internal static string WithoutTime(string cell)
    {
        var text = TimeAfterDate.Replace(cell.Replace('\u00A0', ' ').Replace('\u202F', ' ').Replace('\u2007', ' ').Trim(), "").Trim();
        return SpacedNumbers().IsMatch(text) ? text.Replace(" ", "")
            : OnlySpaces().IsMatch(text) ? Spaces().Replace(text, "/")
            : text;
    }

    [GeneratedRegex(@"^[0-9]{1,4} *([/.-]) *[0-9]{1,2}(?: *\1 *[0-9]{1,4})?$")]
    private static partial Regex SpacedNumbers();

    [GeneratedRegex("^[0-9]{1,4} +[0-9]{1,2} +[0-9]{1,4}$")]
    private static partial Regex OnlySpaces();

    [GeneratedRegex(" +")]
    private static partial Regex Spaces();

    /// <summary>A sign with the dollar or pound sign after it, as in "- $12.00".</summary>
    [GeneratedRegex(@"([-+])\s*[$£]\s*")]
    private static partial Regex SignThenDollar();

    /// <summary>
    /// A cell's amount, with a dollar or pound sign or neither, as a plain number: nothing is converted. One past a trillion dollars, or with an exponent past 28, can't be read, and nor
    /// can one with a comma for the cents, which would read a hundred times over.
    /// </summary>
    /// <param name="dots">The file's dots are between thousands, so 1.234 is 1234.</param>
    internal static bool TryReadAmount(string cell, out decimal value, bool dots = false)
    {
        value = 0;
        var text = SignThenDollar().Replace(cell, "$1").Replace("$", "").Replace("£", "").Replace(",", "");
        return !StatementShape.CommaForCents().IsMatch(cell.Trim())
            && Cents.TryParse(dots && StatementShape.DotGroups().IsMatch(cell.Trim()) ? text.Replace(".", "") : text, NumberStyles.Any, out value)
            && Cents.Of(value, MidpointRounding.ToEven) is not null;
    }

    private static int Find(List<string> headers, params string[] names) =>
        names.Select(name => headers.IndexOf(name)).FirstOrDefault(index => index >= 0, -1);

    /// <summary>The most line breaks a quoted cell can hold before its opening quote is taken as a stray one.</summary>
    private const int MaxQuotedLines = 5;

    /// <summary>The longest a quoted cell can run over several lines before its opening quote is taken as a stray one.</summary>
    private const int MaxQuotedLength = 2000;

    /// <summary>
    /// The file's records, each split into cells. A quote opens a quoted cell only as the cell's first character, and
    /// anywhere else it's just a character, as in 12" SUB. A line break inside a quoted cell stays in it, and two
    /// quotes inside one are one quote. A quoted cell that runs over more lines or text than a cell plausibly holds,
    /// a record over several lines without the header's number of cells, or one whose later lines would each make a
    /// whole row on their own, is taken as a stray quote: that line is read on its own and marked broken, and reading
    /// carries on from the next line. Blank records are left out.
    /// </summary>
    internal static IEnumerable<CsvRecord> Records(string csv, char delimiter = ',') => Records(StatementText.Lines(csv), delimiter);

    internal static IEnumerable<CsvRecord> Records(string[] lines, char delimiter)
    {
        int? columns = null;
        var start = 0;
        while (start < lines.Length)
        {
            var (cells, used, closed) = ParseRecord(lines, start, MaxQuotedLines + 1, delimiter);
            var broken = false;
            if (used > 1 && (!closed
                || (columns is { } count && (cells.Count != count || lines.Skip(start + 1).Take(used - 1).Any(line => line.Count(c => c == delimiter) >= count - 1)))))
            {
                (cells, _, _) = ParseRecord(lines, start, 1, delimiter);
                used = 1;
                broken = true;
            }

            start += used;
            if (!cells.Any(text => text.Trim().Length > 0))
            {
                continue;
            }

            columns ??= cells.Count;
            yield return new CsvRecord(cells, broken);
        }
    }

    /// <summary>One line's cells.</summary>
    internal static List<string> Cells(string line, char delimiter) => ParseRecord([line], 0, 1, delimiter).Cells;

    /// <summary>
    /// One record from <paramref name="start"/>, over at most <paramref name="maxLines"/> lines. Closed is false when
    /// a quoted cell was still open where it had to stop.
    /// </summary>
    private static (List<string> Cells, int Used, bool Closed) ParseRecord(string[] lines, int start, int maxLines, char delimiter)
    {
        var cells = new List<string>();
        var cell = new StringBuilder();
        var quoted = false;
        var justClosed = false;
        var cellWasQuoted = false;
        // Whether the cell so far holds nothing but spaces, kept as it goes: looking through the cell at every quote
        // made one very long line take minutes.
        var blank = true;
        var quotedLength = 0;
        var used = 0;
        while (start + used < lines.Length && used < maxLines)
        {
            var line = lines[start + used];
            used++;
            foreach (var character in line)
            {
                if (quoted)
                {
                    quotedLength++;
                    if (character == '"')
                    {
                        quoted = false;
                        justClosed = true;
                    }
                    else
                    {
                        cell.Append(character);
                    }

                    continue;
                }

                if (character == '"' && justClosed)
                {
                    // Two quotes inside a quoted cell are one quote, and the cell carries on quoted.
                    cell.Append('"');
                    quoted = true;
                    justClosed = false;
                    continue;
                }

                justClosed = false;
                if (character == delimiter)
                {
                    cells.Add(cell.ToString());
                    cell.Clear();
                    cellWasQuoted = false;
                    blank = true;
                    quotedLength = 0;
                    continue;
                }

                switch (character)
                {
                    case '"' when !cellWasQuoted && blank:
                        cell.Clear();
                        quoted = true;
                        cellWasQuoted = true;
                        break;
                    case '\r':
                        break;
                    default:
                        cell.Append(character);
                        blank &= char.IsWhiteSpace(character);
                        break;
                }
            }

            if (!quoted)
            {
                cells.Add(cell.ToString());
                return (cells, used, true);
            }

            if (quotedLength > MaxQuotedLength)
            {
                break;
            }

            cell.Append('\n');
        }

        cells.Add(cell.ToString());
        return (cells, used, !quoted);
    }
}

/// <summary>A record's cells. Broken is set when its line had to be read on its own, such as after a stray quote.</summary>
public sealed record CsvRecord(List<string> Cells, bool Broken);

/// <summary>What a card export holds. Unreadable counts the rows with no date or amount that could be read.</summary>
public sealed record CardExport(IReadOnlyList<ImportedTransaction> Purchases, IReadOnlyList<ImportedTransaction> Payments, int Unreadable);
