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
    public static CardExport Read(string csv, DateOnly? today = null, DateOrderKnown? dates = null)
    {
        var readOn = today ?? DateOnly.FromDateTime(DateTime.Now);
        var shape = StatementShape.Of(csv);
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

        // A running balance beside money out and money in is a bank account, where a deposit isn't a refund.
        if (shape.HasPair && headers.Any(header => header.Contains("balance") || header.Contains("running bal")))
        {
            throw new FormatException(BankAccountExport);
        }

        var (rows, amountColumn, bankSigned, order) = shape.Amounts(date, description, amount, readOn, dates ?? new());
        var negativeIsSpending = bankSigned || HasTypeColumn(headers);
        var transactions = new List<ImportedTransaction>();
        var payments = new List<ImportedTransaction>();
        var unreadable = 0;
        var paymentsAsPurchases = 0;

        foreach (var record in rows)
        {
            switch (ReadRow(record, date, amountColumn, description, readOn, order, out var day, out var value))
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
                payments.Add(new ImportedTransaction(day, text, isCredit ? Math.Abs(cents) : -Math.Abs(cents)));
                continue;
            }

            if (paying)
            {
                paymentsAsPurchases++;
            }

            var bank = category >= 0 && category < cells.Count ? cells[category].Trim() : null;
            var suggested = bank is null ? null : BankCategories.GetValueOrDefault(bank);
            transactions.Add(new ImportedTransaction(day, text, negativeIsSpending ? -cents : cents, null, suggested, RestaurantPurchases.IsBankRestaurant(bank)));
        }

        // Purchases are positive by here, whatever the file's way round. Mostly money coming in, or a payment that
        // reads as a purchase, says the file goes the other way, and every purchase would be taken for a refund.
        var comingIn = transactions.Count(transaction => transaction.AmountCents < 0);
        var unexplained = transactions.Count(transaction => transaction.AmountCents < 0 && !SaysRefund().IsMatch(transaction.Description));
        var goingOut = transactions.Count(transaction => transaction.AmountCents > 0);
        if (!bankSigned && ((comingIn >= 3 && comingIn > 2 * goingOut) || (paymentsAsPurchases > 0 && unexplained > goingOut - paymentsAsPurchases)))
        {
            throw new FormatException(OtherWayRound);
        }

        return new CardExport(transactions, payments, unreadable);
    }

    private const string BankAccountExport =
        "That looks like a bank account export, not a card's, so nothing was imported from it. If it's your checking account, put two of its column names in checking's csvHeaders in bank-profiles.json.";

    private const string OtherWayRound =
        "Most amounts in that file look like money coming in, so I can't tell purchases from refunds. Nothing was imported from it.";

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
    /// as unreadable: a row only counts as unreadable when it has an amount and something date-like that can't be read,
    /// or when its line was broken, such as by a stray quote.
    /// </summary>
    internal static RowRead ReadRow(CsvRecord record, int dateColumn, int amountColumn, int textColumn, DateOnly today, DateOrder order, out DateOnly day, out decimal value)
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
        if (amountCell.Length == 0 || !dateCell.Any(char.IsAsciiDigit) || (textColumn < cells.Count && IsSummary(cells[textColumn])))
        {
            return RowRead.Skip;
        }

        return textColumn < cells.Count && TryReadDate(dateCell, today, out day, order) && TryReadAmount(amountCell, out value)
            ? RowRead.Transaction
            : RowRead.Unreadable;
    }

    /// <summary>A line that sums others up, such as "Total" or "Total purchases", and not a shop with total in its name.</summary>
    internal static bool IsSummary(string description) => Summary().IsMatch(description.Trim());

    [GeneratedRegex(@"^(?:(?:grand|statement|sub)[ -]?)?totals?(?: +(?:purchases?|payments?|debits?|credits?|charges?|fees?|amount|spent|spending|deposits?|withdrawals?|transactions?))?(?: +for +(?:the +)?(?:period|month|statement))? *:?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Summary();

    private static readonly Regex TimeAfterDate = new(@"\s+\d{1,2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:\s*[AP]M)?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    private static readonly Regex TwentyNine = new(@"(?<!\d)29(?!\d)", RegexOptions.CultureInvariant);

    /// <summary>How far ahead a date with no year may be and still be this year's.</summary>
    internal const int DaysAhead = 7;

    /// <summary>
    /// A row's date, month first unless <paramref name="order"/> says the day is, with or without a time after it. A date without a year ("12/30") is this year's, or
    /// last year's when that would be more than a week ahead, since a statement tells what has happened: in January,
    /// December is last year's.
    /// </summary>
    internal static bool TryReadDate(string cell, DateOnly today, out DateOnly day, DateOrder order = DateOrder.MonthFirst)
    {
        var text = WithoutTime(cell);
        if (order == DateOrder.DayFirst)
        {
            text = StatementShape.Swapped(text);
        }

        var numbers = Regex.Matches(text, @"\d+");
        var named = text.Any(char.IsAsciiLetter);
        var yearless = IsYearless(text);

        // For the same reason .NET refuses February 29 with no year outside a leap year, so the 28th is read for its month.
        if (!DateOnly.TryParse(text, CultureInfo.InvariantCulture, out day)
            && !(yearless && DateOnly.TryParse(TwentyNine.Replace(text, "28"), CultureInfo.InvariantCulture, out day)))
        {
            return false;
        }

        if (!yearless)
        {
            return true;
        }

        // .NET takes "30-Dec" for December 2030, so the number beside a month's name is taken as the day here.
        var dayOfMonth = int.Parse(numbers[named ? 0 : 1].Value, CultureInfo.InvariantCulture);
        var month = day.Month;
        DateOnly? In(int year) => dayOfMonth >= 1 && dayOfMonth <= DateTime.DaysInMonth(year, month) ? new DateOnly(year, month, dayOfMonth) : null;

        // The year is picked first and the date made in it, so February 29 is never moved to the 28th.
        var found = In(today.Year) is { } thisYear && thisYear <= today.AddDays(DaysAhead) ? thisYear : In(today.Year - 1);
        day = found ?? default;
        return found is not null;
    }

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

    /// <summary>A date cell without a time after it, and without spaces around the marks in a date of numbers ("03 / 02 / 2026").</summary>
    internal static string WithoutTime(string cell)
    {
        var text = TimeAfterDate.Replace(cell.Trim(), "");
        return SpacedNumbers().IsMatch(text) ? text.Replace(" ", "") : text;
    }

    [GeneratedRegex(@"^[0-9]{1,4} *([/.-]) *[0-9]{1,2}(?: *\1 *[0-9]{1,4})?$")]
    private static partial Regex SpacedNumbers();

    /// <summary>A sign with the dollar or pound sign after it, as in "- $12.00".</summary>
    [GeneratedRegex(@"([-+])\s*[$£]\s*")]
    private static partial Regex SignThenDollar();

    /// <summary>
    /// A cell's amount, with a dollar or pound sign or neither, as a plain number: nothing is converted. One past a trillion dollars, or with an exponent past 28, can't be read, and nor
    /// can one with a comma for the cents, which would read a hundred times over.
    /// </summary>
    internal static bool TryReadAmount(string cell, out decimal value)
    {
        value = 0;
        return !StatementShape.CommaForCents().IsMatch(cell.Trim())
            && Cents.TryParse(SignThenDollar().Replace(cell, "$1").Replace("$", "").Replace("£", "").Replace(",", ""), NumberStyles.Any, out value)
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
    internal static IEnumerable<CsvRecord> Records(string csv, char delimiter = ',')
    {
        var lines = csv.Split('\n');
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
                    quotedLength = 0;
                    continue;
                }

                switch (character)
                {
                    case '"' when !cellWasQuoted && cell.ToString().Trim().Length == 0:
                        cell.Clear();
                        quoted = true;
                        cellWasQuoted = true;
                        break;
                    case '\r':
                        break;
                    default:
                        cell.Append(character);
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
