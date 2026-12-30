using System.Globalization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Budget;

/// <summary>
/// The shape of a bank or card CSV: the line with the column names, what's between the cells, and how the amounts are
/// written. A file read wrongly is worse than one refused, so where the direction of an amount, the order of a date or
/// what a comma means can't be told, it's refused and the reason is said, or the person is asked which way round the
/// dates are. The phones' StatementShape is the same.
/// </summary>
internal sealed partial class StatementShape
{
    /// <summary>How far down the column names are looked for, past lines about the account.</summary>
    private const int HeaderSearchLines = 15;

    private const string UnclearDates = "I can't tell whether the dates in that file put the day or the month first, so nothing was imported from it.";
    private const string CentsComma = "The amounts in that file use a comma for the cents, which I can't read, so nothing was imported from it.";
    private const string NoAmountColumn = "I can't tell which column in that file holds the amounts, so nothing was imported from it.";
    private const string DotsUnclear = "I can't tell whether the dots in that file's amounts mark thousands or cents, so nothing was imported from it.";

    private static readonly char[] Delimiters = [',', ';', '\t'];
    private static readonly string[] DateNames = ["date", "posting date", "posted date", "transaction date", "posted"];
    private static readonly string[] DescriptionNames = ["description", "payee", "narrative", "transaction details", "details", "name", "merchant", "memo"];

    /// <summary>The names of a column that says which way each amount goes.</summary>
    private static readonly string[] DirectionNames = ["direction", "debit/credit", "credit/debit", "dr/cr", "cr/dr", "transaction type"];

    /// <summary>More of them, known since.</summary>
    private static readonly string[] LaterDirectionNames = ["credit debit indicator", "debit credit indicator", "indicator"];

    /// <summary>What such a column says for money out, lower case.</summary>
    private static readonly string[] OutWords = ["debit", "dr", "withdrawal", "check", "cheque", "purchase", "sale", "charge", "fee", "money out", "paid out", "out"];

    /// <summary>What it says for money in.</summary>
    private static readonly string[] InWords = ["credit", "cr", "deposit", "refund", "money in", "paid in", "in"];

    /// <summary>What it says for money in on a card, where a payment pays the card. In a bank account a payment could go either way.</summary>
    private static readonly string[] CardInWords = ["payment", "return"];

    /// <summary>The names of a column for money out and the column for money in beside it.</summary>
    private static readonly (string Out, string In)[] Pairs =
    [
        ("debit", "credit"), ("debits", "credits"), ("debit amount", "credit amount"), ("withdrawal", "deposit"),
        ("withdrawals", "deposits"), ("money out", "money in"), ("paid out", "paid in"),
    ];

    /// <summary>The column names' line and the lines about the account above it.</summary>
    private readonly string _top;

    /// <summary>Reads the file as it was read before, for the keys its rows were kept under then (<see cref="OldRead"/>).</summary>
    private readonly bool _old;

    private StatementShape(string[] lines, string top, string headerLine, char delimiter, bool old)
    {
        _top = top;
        _old = old;
        HeaderLine = headerLine;
        Delimiter = delimiter;
        var records = CsvImport.Records(lines, delimiter).ToList();
        IsEmpty = records.Count == 0;
        Headers = IsEmpty ? [] : Names(records[0].Cells);
        Rows = records.Skip(1).ToList();
    }

    public bool IsEmpty { get; }

    /// <summary>The line the column names are on, as written.</summary>
    public string HeaderLine { get; }

    public char Delimiter { get; }

    /// <summary>The column names, trimmed and lower case.</summary>
    public List<string> Headers { get; }

    /// <summary>The records after the column names.</summary>
    public List<CsvRecord> Rows { get; }

    /// <param name="old">Reads the file as it was read before: lines end only at a line feed, and the rules that changed since are the old ones.</param>
    public static StatementShape Of(string csv, bool old = false)
    {
        var lines = old ? csv.Split('\n') : StatementText.Lines(csv);

        // Column names that are known come first, then a line with the checking profile's own.
        foreach (var known in new[] { true, false })
        {
            for (var at = 0; at < Math.Min(lines.Length, HeaderSearchLines); at++)
            {
                foreach (var delimiter in Delimiters)
                {
                    var cells = CsvImport.Cells(lines[at], delimiter);
                    if (cells.Count >= 3 && (known ? IsHeader(Names(cells)) : CheckingImport.HasHeaders(lines[at])))
                    {
                        return new StatementShape(lines[at..], string.Join('\n', lines[..(at + 1)]), lines[at], delimiter, old);
                    }
                }
            }
        }

        return new StatementShape(lines, lines[0], lines[0], ',', old);
    }

    private static List<string> Names(List<string> cells) => cells.Select(cell => cell.Trim().Trim('\uFEFF').ToLowerInvariant()).ToList();

    private static bool IsHeader(List<string> names) =>
        names.Any(name => DateNames.Contains(name) || CsvImport.DateHeaders().Contains(name))
        && names.Any(DescriptionNames.Contains)
        && (names.Contains("amount") || FindPair(names) is not null);

    public int Find(IEnumerable<string> names) => names.Select(name => Headers.IndexOf(name)).FirstOrDefault(index => index >= 0, -1);

    /// <summary>Every cell of the columns named for a date, or of the first column when none is.</summary>
    public IEnumerable<string> DateCells()
    {
        var names = DateNames.Concat(CsvImport.DateHeaders()).ToList();
        var columns = Enumerable.Range(0, Headers.Count).Where(column => names.Contains(Headers[column])).DefaultIfEmpty(0).ToList();
        return Rows.SelectMany(row => columns.Select(column => Cell(row, column)));
    }

    private static (int Out, int In)? FindPair(List<string> names) =>
        Pairs.Select(pair => (Out: names.IndexOf(pair.Out), In: names.IndexOf(pair.In)))
            .Where(found => found.Out >= 0 && found.In >= 0).Select(found => ((int, int)?)found).FirstOrDefault();

    public bool HasPair => FindPair(Headers) is not null;

    /// <summary>A running balance column, which a bank account's export has.</summary>
    public static bool IsBalance(string header) => header.Contains("balance") || header.Contains("running bal") || header.Contains("running total");

    /// <summary>
    /// A checking export's date, description and amount columns, by their names: a column called Amount, or a column
    /// each for money out and money in (amount is -1). A file that names none of them has them first, second and third.
    /// </summary>
    public (int Date, int Text, int Amount) CheckingColumns()
    {
        var date = Math.Max(Find(DateNames.Concat(CsvImport.DateHeaders())), 0);
        var named = Find(DescriptionNames);
        var text = named >= 0 ? named : 1;
        var amount = Headers.IndexOf("amount");
        if (amount < 0 && HasPair)
        {
            return (date, text, -1);
        }

        var third = Headers.Count > 2 ? Headers[2] : "";
        if (_old)
        {
            // Before, a third column with amount in its name was taken with the first two, whatever the names said.
            if (amount >= 0 && amount != 2 && !third.Contains("amount"))
            {
                return (date, text, amount);
            }
        }
        else if (amount >= 0)
        {
            return (date, text, amount);
        }

        if (third.Contains("balance") || (!third.Contains("amount") && NotMoney().IsMatch(third)) || Pairs.Any(pair => third == pair.Out || third == pair.In)
            || (!_old && (date == 2 || text == 2)))
        {
            throw new FormatException(NoAmountColumn);
        }

        return _old ? (0, 1, 2) : (date, text, 2);
    }

    /// <summary>
    /// The rows with each amount in one column, and which comes first in their dates, after refusing a file that can't
    /// be read right. BankSigned is set when the direction came from the columns, so money out is negative however the
    /// file's own numbers are signed. With an amount column of -1, the file has a column for money out and one for
    /// money in. Dots is set when the file's dots are between thousands, as in 1.234 (<see cref="DotsAreThousands"/>).
    /// </summary>
    /// <param name="card">The file is a card's, where a payment is money in.</param>
    public (List<CsvRecord> Rows, int Amount, bool BankSigned, DateOrder Order, bool Dots) Amounts(int date, int text, int amount, DateOnly today, DateOrderKnown known, bool card = false)
    {
        var pair = amount < 0 ? FindPair(Headers) : null;
        var dated = Rows.Where(row => !row.Broken && Cell(row, date).Any(char.IsAsciiDigit) && !CsvImport.IsSummary(Cell(row, text))).ToList();
        var order = OrderOf(dated.Select(row => Cell(row, date)), Delimiter, today, _top, known);
        var amountColumns = pair is { } found ? [found.Out, found.In] : new[] { amount };
        var written = dated.SelectMany(row => amountColumns.Select(column => Cell(row, column))).Where(cell => cell.Length > 0).ToList();
        if (written.Any(cell => CommaForCents().IsMatch(cell)))
        {
            throw new FormatException(CentsComma);
        }

        var dots = !_old && DotsAreThousands(written);
        if (pair is { } both)
        {
            AssertOneSign(dated, both.Out);
            AssertOneSign(dated, both.In);
            return Appended(row => Signed(row, date, both.Out, both.In), order, dots);
        }

        return Indicator(dated, date, text, amount, card) is { } indicator
            ? Appended(row => IsOut(Cell(row, indicator)) && Cell(row, amount).Length > 0 ? "-" + Cell(row, amount).Trim('+', '$', '£', ' ') : Cell(row, amount), order, dots)
            : (Rows, amount, false, order, dots);
    }

    /// <summary>
    /// Whether the dots in a file's amounts are between thousands, as in 1.234 for one thousand two hundred and
    /// thirty-four. They are when every amount with a dot is written in threes that way and something shows it's no
    /// decimal point: an amount with two dots, or one with no dot at all. An amount such as 12.50 or 0.500 shows the
    /// dot is a decimal point. A file whose every amount could be either is refused.
    /// </summary>
    private static bool DotsAreThousands(List<string> written)
    {
        if (!written.Any(cell => DotGroups().IsMatch(cell)) || written.Any(cell => cell.Contains('.') && !DotGroups().IsMatch(cell)))
        {
            return false;
        }

        return written.Any(cell => cell.Count(character => character == '.') > 1 || (!cell.Contains('.') && cell.Any(char.IsAsciiDigit)))
            ? true
            : throw new FormatException(DotsUnclear);
    }

    private (List<CsvRecord>, int, bool, DateOrder, bool) Appended(Func<CsvRecord, string> value, DateOrder order, bool dots)
    {
        var width = Rows.Select(row => row.Cells.Count).Append(Headers.Count).Max();
        var rows = Rows.Select(row =>
        {
            var cells = row.Cells.Concat(Enumerable.Repeat("", width - row.Cells.Count)).Append(value(row)).ToList();
            return row with { Cells = cells };
        }).ToList();
        return (rows, width, true, order, dots);
    }

    private static string Cell(CsvRecord row, int column) => column >= 0 && column < row.Cells.Count ? row.Cells[column].Trim() : "";

    /// <summary>A column for money out or in may write its amounts with a minus or without, but not both.</summary>
    private void AssertOneSign(List<CsvRecord> rows, int column)
    {
        var values = rows.Select(row => CsvImport.TryReadAmount(Cell(row, column), out var value) ? value : 0).ToList();
        if (values.Any(value => value > 0) && values.Any(value => value < 0))
        {
            var name = CultureInfo.InvariantCulture.TextInfo.ToTitleCase(Headers[column]);
            throw new FormatException($"The {name} column in that file has both plus and minus amounts, so I can't tell which way they go. Nothing was imported from it.");
        }
    }

    /// <summary>One signed amount from the money out and money in columns: "" for no money, "?" when it can't be told.</summary>
    private string Signed(CsvRecord row, int date, int outColumn, int inColumn)
    {
        var (moneyOut, moneyIn) = (Cell(row, outColumn), Cell(row, inColumn));
        if (_old && !Cell(row, date).Any(char.IsAsciiDigit))
        {
            return "";
        }

        decimal left = 0, came = 0;
        if ((moneyOut.Length > 0 && !CsvImport.TryReadAmount(moneyOut, out left)) || (moneyIn.Length > 0 && !CsvImport.TryReadAmount(moneyIn, out came))
            || (left != 0 && came != 0))
        {
            return "?";
        }

        char[] signs = ['-', '+', '(', ')', '$', '£', ' '];
        return left != 0 ? "-" + moneyOut.Trim(signs) : came != 0 ? moneyIn.Trim(signs) : "";
    }

    /// <summary>Whether a direction column's cell says money out. Before, only debit and credit were known.</summary>
    private bool IsOut(string cell) => _old
        ? cell.Equals("debit", StringComparison.OrdinalIgnoreCase) || cell.Equals("dr", StringComparison.OrdinalIgnoreCase)
        : OutWords.Contains(cell.ToLowerInvariant());

    private bool IsIn(string cell, bool card) => _old
        ? cell.Equals("credit", StringComparison.OrdinalIgnoreCase) || cell.Equals("cr", StringComparison.OrdinalIgnoreCase)
        : InWords.Contains(cell.ToLowerInvariant()) || (card && CardInWords.Contains(cell.ToLowerInvariant()));

    /// <summary>
    /// The column that says which way each amount goes, when the amounts have no sign of their own: every row says so
    /// there in a word that's known (debit or credit, withdrawal or deposit, check, sale and the like), some say money
    /// out (or the column is named for the direction, since a column of only credits could be a kind of card), and no
    /// amount is written as a minus. A column named for the direction that says money out for some rows and nothing
    /// that's known for others would leave those read as money in, so that file is refused.
    /// </summary>
    private int? Indicator(List<CsvRecord> dated, int date, int text, int amount, bool card)
    {
        var rows = dated.Where(row => Cell(row, amount).Length > 0).ToList();
        if (rows.Count == 0 || rows.Any(row => Cell(row, amount).Contains('-') || Cell(row, amount).Contains('(')))
        {
            return null;
        }

        // A column called Type could say the kind of card on every row, so it only counts when some row says money out.
        var named = _old ? DirectionNames : [.. DirectionNames, .. LaterDirectionNames];
        string[] typed = [.. named, "type", BankProfiles.Current.RewardsCard.TypeColumn.Trim().ToLowerInvariant()];
        bool Says(CsvRecord row, int column) => IsOut(Cell(row, column)) || IsIn(Cell(row, column), card);
        var columns = Enumerable.Range(0, Headers.Count).Where(column => column != date && column != text && column != amount).ToList();
        foreach (var column in columns)
        {
            if (rows.All(row => Says(row, column)) && (named.Contains(Headers[column]) || rows.Any(row => IsOut(Cell(row, column)))))
            {
                return column;
            }
        }

        if (!_old && columns.FirstOrDefault(column => typed.Contains(Headers[column]) && rows.Any(row => IsOut(Cell(row, column))) && !rows.All(row => Says(row, column)), -1) is >= 0 and var partly)
        {
            var name = CultureInfo.InvariantCulture.TextInfo.ToTitleCase(Headers[partly]);
            throw new FormatException($"The {name} column in that file says which way some amounts go and not others, so I can't tell them all. Nothing was imported from it.");
        }

        return null;
    }

    /// <summary>
    /// Which comes first in a file's dates. What the file shows itself always counts: a number past 12, "DD/MM/YYYY" or
    /// "MM/DD/YYYY" on or above its column names, or a date still to come one way and none the other. When it shows
    /// nothing, it's the order known for the account, then the month in a region that writes it first, except between
    /// semicolons, where the day often comes first. Three or more dates in order only the other way speak against
    /// that, but by chance they could be, so the file isn't read on either. What's left is asked about
    /// (<see cref="DateOrderUnclear"/>), or refused where the region writes the month first.
    /// </summary>
    public static DateOrder OrderOf(IEnumerable<string> cells, char delimiter, DateOnly today, string top, DateOrderKnown known)
    {
        var numeric = new List<Match>();
        var (dayShown, monthShown) = (false, false);
        foreach (var cell in cells)
        {
            var match = NumericDate().Match(CsvImport.WithoutTime(cell));
            if (!match.Success)
            {
                continue;
            }

            var first = int.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture);
            var second = int.Parse(match.Groups[3].Value, CultureInfo.InvariantCulture);
            dayShown |= first is > 12 and <= 31 && second <= 12;
            monthShown |= first <= 12 && second is > 12 and <= 31;
            numeric.Add(match);
        }

        if ((dayShown && monthShown) || (dayShown && known.Remembered != DateOrder.DayFirst && MayStartWithYear(numeric, today)))
        {
            throw new FormatException(UnclearDates);
        }

        if (dayShown || monthShown)
        {
            return Settle(known, dayShown ? DateOrder.DayFirst : DateOrder.MonthFirst);
        }

        var dates = new List<(string Text, DateOnly MonthFirst, DateOnly DayFirst)>();
        foreach (var match in numeric)
        {
            if (CsvImport.TryReadDate(match.Value, today, out var one) && CsvImport.TryReadDate(match.Value, today, out var other, DateOrder.DayFirst))
            {
                dates.Add((match.Value, one, other));
            }
        }

        // Dates like 03/03 are the same day either way, so a file of only those says nothing and needs nothing.
        if (dates.All(date => date.MonthFirst == date.DayFirst))
        {
            return DateOrder.MonthFirst;
        }

        var (monthFirst, dayFirst) = (dates.Select(date => date.MonthFirst).ToList(), dates.Select(date => date.DayFirst).ToList());
        if ((Stated(top) ?? OnlyOneIsPast(monthFirst, dayFirst, today)) is { } shown)
        {
            return Settle(known, shown);
        }

        if (known.Answer is { } answer)
        {
            return Settle(known, answer);
        }

        var assumed = known.Remembered ?? (known.MonthFirstRegion && delimiter != ';' ? DateOrder.MonthFirst : null);
        if (assumed is { } order && (OnlyOneInOrder(monthFirst, dayFirst) ?? order) == order)
        {
            return order;
        }

        if (known.MonthFirstRegion)
        {
            throw new FormatException(UnclearDates);
        }

        var example = dates.First(date => date.MonthFirst != date.DayFirst);
        throw new DateOrderUnclear(example.Text, example.DayFirst, example.MonthFirst);
    }

    private static DateOrder Settle(DateOrderKnown known, DateOrder order)
    {
        known.Settled = order;
        return order;
    }

    /// <summary>The order the file says in words, such as "DD/MM/YYYY", or null when it says neither or both.</summary>
    private static DateOrder? Stated(string top) => (SaysDayFirst().IsMatch(top), SaysMonthFirst().IsMatch(top)) switch
    {
        (true, false) => DateOrder.DayFirst,
        (false, true) => DateOrder.MonthFirst,
        _ => null,
    };

    /// <summary>A statement tells what has happened, so the way with a date still to come isn't it when the other has none.</summary>
    private static DateOrder? OnlyOneIsPast(List<DateOnly> monthFirst, List<DateOnly> dayFirst, DateOnly today)
    {
        var latest = today.AddDays(CsvImport.DaysAhead);
        return (monthFirst.Any(day => day > latest), dayFirst.Any(day => day > latest)) switch
        {
            (true, false) => DateOrder.DayFirst,
            (false, true) => DateOrder.MonthFirst,
            _ => null,
        };
    }

    /// <summary>The way in which three or more dates are in order, when they're only in order one way.</summary>
    private static DateOrder? OnlyOneInOrder(List<DateOnly> monthFirst, List<DateOnly> dayFirst) =>
        monthFirst.Distinct().Count() < 3 ? null : (InOrder(monthFirst), InOrder(dayFirst)) switch
        {
            (false, true) => DateOrder.DayFirst,
            (true, false) => DateOrder.MonthFirst,
            _ => null,
        };

    /// <summary>
    /// Whether dates such as 26-03-01 could put the year first: a year of two digits, and first numbers that are one
    /// year of the last ten, or two in a row. Read as days they'd be of another year, so they aren't.
    /// </summary>
    private static bool MayStartWithYear(List<Match> dates, DateOnly today)
    {
        var firsts = dates.Select(match => int.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture)).ToList();
        var year = today.Year % 100;
        return dates.All(match => match.Groups[4].Length == 2) && firsts.Max() <= year && firsts.Min() >= year - 10 && firsts.Max() - firsts.Min() <= 1;
    }

    /// <summary>A date of numbers with its first two swapped, so one with the day first reads month first. Any other is left as it is.</summary>
    public static string Swapped(string text) =>
        NumericDate().Match(text) is { Success: true } match
            ? $"{match.Groups[3].Value}/{match.Groups[1].Value}{(match.Groups[4].Length > 0 ? $"/{match.Groups[4].Value}" : "")}"
            : text;

    /// <summary>Oldest first or newest first all the way down.</summary>
    private static bool InOrder(List<DateOnly> days) =>
        days.SequenceEqual(days.Order()) || days.SequenceEqual(days.OrderDescending());

    [GeneratedRegex(@"(?<![a-z])dd *[/.-] *mm(?: *[/.-] *(?:yy){1,2})?(?![a-z])", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex SaysDayFirst();

    /// <summary>"MM/DD/YYYY", and not the end of "YYYY-MM-DD".</summary>
    [GeneratedRegex(@"(?<![a-z])(?<!y[/.-])mm *[/.-] *dd(?: *[/.-] *(?:yy){1,2})?(?![a-z])", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex SaysMonthFirst();

    /// <summary>A column whose name says it holds something other than money, such as a reference number.</summary>
    [GeneratedRegex(@"\b(?:ref|reference|number|no|id|code|type|category|check)\b|#")]
    private static partial Regex NotMoney();

    /// <summary>A date of numbers that doesn't start with the year.</summary>
    [GeneratedRegex(@"^([0-9]{1,2})([/.-])([0-9]{1,2})(?:\2([0-9]{2,4}))?$")]
    private static partial Regex NumericDate();

    /// <summary>A comma with one or two digits to the end of the number, as in 12,34 or 1.234,56.</summary>
    [GeneratedRegex(@",[0-9]{1,2}[^0-9.,]*$")]
    internal static partial Regex CommaForCents();

    /// <summary>A whole amount with dots between its thousands, as in 1.234 or 12.345.678.</summary>
    [GeneratedRegex(@"^[^0-9.,]*[1-9][0-9]{0,2}(?:\.[0-9]{3})+[^0-9.,]*$")]
    internal static partial Regex DotGroups();
}
