using System.Globalization;

namespace Waypoint.Core.Budget;

public enum CheckingKind
{
    /// <summary>Changes the balance only: pay, transfers, fees, and cash.</summary>
    Other,
    CardPayment,
    Spending,
}

/// <summary>
/// A row from a checking export. Cents is signed, as the bank shows it. Card is set for card payments. Old is how the
/// row read before, when that differs: one kept under its old key is this one, already counted.
/// </summary>
public sealed record CheckingRow(DateOnly Date, string Description, long Cents, CheckingKind Kind, string? Card = null, OldRead? Old = null);

/// <summary>
/// Reads checking exports, as the checking profile describes them. Only purchases and payment app payments count as
/// spending, so fees or a transfer doesn't land on a weekly cap.
/// </summary>
public static class CheckingImport
{
    /// <summary>The account checking rows are kept under, from the checking profile.</summary>
    public static string CheckingAccount => BankProfiles.Current.Checking.Name;

    /// <summary>Whether a checking row is money moved to the brokerage.</summary>
    public static bool IsBrokerageDeposit(string description) =>
        BankProfiles.Current.Brokerage.CheckingDescriptors.Any(text => description.Contains(text, StringComparison.OrdinalIgnoreCase));

    /// <summary>Whether a checking row is money moved to or from savings, case ignored as the savings balance reads it.</summary>
    public static bool IsSavingsTransfer(string description) =>
        BankProfiles.Current.Checking.SavingsDescriptors.Any(text => text.Trim().Length > 0 && description.Contains(text, StringComparison.OrdinalIgnoreCase));

    public static bool IsChecking(string csv) => HasHeaders(StatementText.Lines(csv)[0]) || HasHeaders(StatementShape.Of(csv).HeaderLine);

    /// <summary>Whether a line has all the checking profile's column names. A profile that names none matches no file, not every one.</summary>
    internal static bool HasHeaders(string line)
    {
        var headers = BankProfiles.Current.Checking.CsvHeaders.Where(header => header.Trim().Length > 0).ToList();
        return headers.Count > 0 && headers.All(header => line.Contains(header, StringComparison.OrdinalIgnoreCase));
    }

    public static IReadOnlyList<CheckingRow> Parse(string csv) => Read(csv).Rows;

    /// <summary>A checking export's rows, and how many couldn't be read (no date or amount), so those are counted.</summary>
    /// <param name="dates">What's known about which comes first in checking's dates, and where what the file showed is put.</param>
    /// <param name="before">The file's text as it read before files that aren't UTF-8 were told apart, when that differs.</param>
    public static (IReadOnlyList<CheckingRow> Rows, int Unreadable) Read(string csv, DateOnly? today = null, DateOrderKnown? dates = null, string? before = null)
    {
        var readOn = today ?? DateOnly.FromDateTime(DateTime.Now);
        var known = dates ?? new();
        var now = ReadAs(csv, readOn, known, old: false);

        // What the same rows were kept as before the columns were found by name and the direction words were known.
        Dictionary<int, CheckingRow>? earlier = null;
        try
        {
            var was = ReadAs(before ?? csv, readOn, known.Copy(), old: true);
            earlier = was.Records == now.Records ? was.Rows.ToDictionary(found => found.Record, found => found.Row) : null;
        }
        catch (FormatException)
        {
            // Refused then, so nothing of it was kept.
        }

        var rows = now.Rows.Select(found =>
            earlier?.GetValueOrDefault(found.Record) is { } was && (was.Date, was.Description, was.Cents) != (found.Row.Date, found.Row.Description, found.Row.Cents)
                ? found.Row with { Old = new OldRead(was.Date, was.Description, was.Cents) }
                : found.Row).ToList();
        return (rows, now.Unreadable);
    }

    /// <param name="old">Reads the file as it was read before, for the keys its rows were kept under then.</param>
    private static (List<(int Record, CheckingRow Row)> Rows, int Unreadable, int Records) ReadAs(string csv, DateOnly readOn, DateOrderKnown dates, bool old)
    {
        var shape = StatementShape.Of(csv, old);
        var (date, text, amount) = shape.CheckingColumns();
        var (records, amountColumn, bankSigned, order, dots) = shape.Amounts(date, text, amount, readOn, dates);
        var rows = new List<(int Record, CheckingRow Row)>();
        var unreadable = 0;
        foreach (var (at, record) in records.Index())
        {
            // Totals and summary lines are passed over without counting as unreadable.
            switch (CsvImport.ReadRow(record, date, amountColumn, text, readOn, order, out var day, out var value, dots, countUndated: !old))
            {
                case CsvImport.RowRead.Transaction:
                    rows.Add((at, Classify(day, record.Cells[text].Trim(), Cents.Of(value, MidpointRounding.ToEven)!.Value)));
                    break;
                case CsvImport.RowRead.Unreadable:
                    unreadable++;
                    break;
            }
        }

        // With nothing going out and card purchases coming in, the file leaves the minus off what was spent.
        if (!bankSigned && rows.All(found => found.Row.Cents >= 0)
            && rows.Count(found => found.Row.Cents > 0 && IsPurchase(found.Row.Description) && !CsvImport.IsReversal(found.Row.Description)) >= 2)
        {
            throw new FormatException("Card purchases show as money coming in in that file, so I can't tell which way its amounts go. Nothing was imported from it.");
        }

        return (rows, unreadable, records.Count);
    }

    /// <summary>A purchase's description without the purchase wording and reference number around the merchant.</summary>
    public static string PurchaseTitle(string description)
    {
        var app = BankProfiles.Current.PaymentApp;
        if (app.Mentions(description))
        {
            return app.Name;
        }

        var checking = BankProfiles.Current.Checking;
        var prefix = checking.PurchasePrefixPattern().Match(description);
        var rest = prefix is { Success: true, Index: 0 } ? description[prefix.Length..] : description;
        return checking.ReferenceSuffixPattern().Replace(rest, "").Trim();
    }

    /// <summary>Whether a checking row starts with the checking profile's purchase wording.</summary>
    public static bool IsPurchase(string description) =>
        BankProfiles.Current.Checking.PurchasePrefixPattern().Match(description) is { Success: true, Index: 0, Length: > 0 };

    private static CheckingRow Classify(DateOnly day, string text, long cents)
    {
        var profiles = BankProfiles.Current;
        if (cents < 0 && profiles.CardPaidBy(text, atStart: true) is { } card)
        {
            return new CheckingRow(day, text, cents, CheckingKind.CardPayment, card.Name);
        }

        // Money that came in from the payment app is never spending, even when its wording says PAYMENT.
        return !IsPaymentAppMoney(text, cents) && (IsPurchase(text) || IsPaymentAppPayment(text))
            ? new CheckingRow(day, text, cents, CheckingKind.Spending)
            : new CheckingRow(day, text, cents, CheckingKind.Other);
    }

    /// <summary>A payment sent through the payment app, which counts as spending.</summary>
    public static bool IsPaymentAppPayment(string description) =>
        BankProfiles.Current.PaymentApp.Starts(description) && description.Contains("PAYMENT", StringComparison.OrdinalIgnoreCase);

    /// <summary>Money that came into checking from the payment app. It's asked about, never assumed to be a repayment.</summary>
    public static bool IsPaymentAppMoney(string description, long cents) => cents > 0 && BankProfiles.Current.PaymentApp.Starts(description);
}
