using System.Text.RegularExpressions;
using Waypoint.Core.Data;

namespace Waypoint.Core.Budget.Teller;

/// <summary>What one account's transactions come to in the budget.</summary>
/// <param name="Purchases">Spending, pending or posted. A refund is a purchase with a negative amount, as in a card export.</param>
/// <param name="CardPayments">Posted card payments, by the card they paid: the card itself, or the card a checking row paid.</param>
/// <param name="AppMoney">Posted money that came into checking from the payment app, to ask what it was.</param>
/// <param name="Transfers">
/// Other posted money out of checking, for matching scheduled transfers to savings or the brokerage, and posted money
/// back from savings with negative cents.
/// </param>
/// <param name="Deposits">Other posted money into checking, to match with an expected paycheck as a checking export's rows are.</param>
/// <param name="Pending">
/// Money still waiting to leave checking that isn't a purchase: a bill or transfer, or a payment to a card. The bank's
/// balance is already down by it, so a bill or autopay due today that it shows paid isn't taken off again.
/// </param>
public sealed record TellerMapped(
    IReadOnlyList<BankRow> Purchases,
    IReadOnlyList<(string Card, string Id, ImportedTransaction Payment)> CardPayments,
    IReadOnlyList<PaymentAppRepayment> AppMoney,
    IReadOnlyList<BankTransferRow> Transfers,
    IReadOnlyList<CheckingRow> Deposits,
    IReadOnlyList<BankPendingRow> Pending);

/// <summary>
/// Turns Teller's accounts and transactions into the budget's own: cards, checking, and savings, with purchases,
/// refunds, and card payments landing the way a card or checking export lands them.
/// </summary>
public static partial class TellerMapping
{
    /// <summary>The kind of budget account a Teller account is, or null for one the budget doesn't follow.</summary>
    public static AccountKind? KindOf(TellerAccount account) => (account.Type.ToLowerInvariant(), account.Subtype?.ToLowerInvariant()) switch
    {
        ("credit", _) => AccountKind.Card,
        ("depository", "checking") => AccountKind.Checking,
        ("depository", _) => AccountKind.Savings,
        _ => null,
    };

    /// <summary>How an account is named in Settings, such as "Everyday Checking ending 1234".</summary>
    public static string Label(TellerAccount account) =>
        account.LastFour is { Length: > 0 } last ? $"{account.Name} ending {last}" : account.Name;

    /// <summary>
    /// The budget account a Teller account counts as, when the person hasn't picked one. An account of the same kind
    /// whose name has the bank's name or the last four digits in it, when there's just one, so purchases already
    /// read from email or a CSV are matched. Otherwise a new name made from the bank and the account.
    /// </summary>
    /// <param name="existing">Budget accounts, and the bank profiles' card and checking names, with their kinds.</param>
    /// <param name="taken">Names other Teller accounts already count as, which a new name stays clear of.</param>
    public static string DefaultName(TellerAccount account, AccountKind kind, IEnumerable<(string Name, AccountKind Kind)> existing, IReadOnlyCollection<string> taken)
    {
        var word = FirstWord(account.Institution);
        var fits = existing
            .Where(found => found.Kind == kind)
            .Select(found => found.Name)
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .Where(name => (word is not null && Regex.IsMatch(name, $@"\b{Regex.Escape(word)}\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant))
                || (account.LastFour is { Length: 4 } last && name.Contains(last, StringComparison.Ordinal)))
            .ToList();
        if (fits.Count == 1 && !taken.Contains(fits[0], StringComparer.OrdinalIgnoreCase))
        {
            return fits[0];
        }

        var name = account.Name.Contains(account.Institution, StringComparison.OrdinalIgnoreCase) ? account.Name : $"{account.Institution} {account.Name}";
        return taken.Contains(name, StringComparer.OrdinalIgnoreCase) && account.LastFour is { Length: > 0 } four ? $"{name} {four}" : name;
    }

    private static readonly string[] Filler = ["the", "bank", "of", "first", "national", "credit", "union", "federal", "financial"];

    /// <summary>The bank name's first word that says which bank it is, such as Fabrikam in "The Fabrikam Bank".</summary>
    private static string? FirstWord(string institution) =>
        Word().Matches(institution).Select(match => match.Value).FirstOrDefault(word => word.Length > 2 && !Filler.Contains(word, StringComparer.OrdinalIgnoreCase));

    [GeneratedRegex(@"[A-Za-z][A-Za-z'&]+")]
    private static partial Regex Word();

    /// <summary>Teller's categories, as the bank category names card exports use, so they find the same categories here.</summary>
    private static readonly Dictionary<string, string> BankCategory = new(StringComparer.OrdinalIgnoreCase)
    {
        ["groceries"] = "Groceries",
        ["dining"] = "Dining",
        ["bar"] = "Restaurants",
        ["fuel"] = "Fuel",
        ["accommodation"] = "Lodging",
        ["transport"] = "Travel",
        ["transportation"] = "Travel",
        ["shopping"] = "Shopping",
        ["clothing"] = "Shopping",
        ["electronics"] = "Shopping",
        ["entertainment"] = "Entertainment",
    };

    /// <summary>Teller's transaction types for money sent to pay something off, as opposed to a refund.</summary>
    private static readonly string[] PaymentTypes = ["payment", "transfer", "ach", "bill_payment", "digital_payment", "wire"];

    [GeneratedRegex(@"\b(?:PAYMENT|AUTOPAY|AUTO PAY|THANK YOU)\b", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex PaymentWording();

    /// <summary>
    /// One account's transactions in budget terms. A card's purchases are what was spent, its refunds come off, and
    /// a posted payment lowers it. Checking's card purchases are spending, less their refunds, and its card payments
    /// lower the card they paid. Everything else in checking moves only the balance, which bank sync sets outright, and
    /// savings has only a balance. Other posted money out of checking is also kept aside to confirm scheduled transfers with, and other
    /// posted money in to confirm paychecks with, the way a checking export's rows do.
    /// </summary>
    public static TellerMapped Map(AccountKind kind, string budgetName, IReadOnlyList<TellerTransaction> transactions)
    {
        var purchases = new List<BankRow>();
        var payments = new List<(string, string, ImportedTransaction)>();
        var appMoney = new List<PaymentAppRepayment>();
        var transfers = new List<BankTransferRow>();
        var deposits = new List<CheckingRow>();
        var pending = new List<BankPendingRow>();
        foreach (var transaction in transactions)
        {
            // One too big to be real is left out rather than overflowing.
            if (Cents.Of(transaction.Amount, MidpointRounding.AwayFromZero) is not { } cents || cents == 0)
            {
                continue;
            }

            switch (kind)
            {
                case AccountKind.Card when cents > 0 && IsPayment(transaction):
                    if (!transaction.Pending)
                    {
                        payments.Add((budgetName, transaction.Id, new ImportedTransaction(transaction.Date, transaction.Description, cents)));
                    }

                    break;
                case AccountKind.Card:
                    // A purchase is money out, so it's negative here and positive in the budget. A refund is the other way.
                    purchases.Add(new BankRow(transaction.Id, transaction.Pending, Purchase(transaction, -cents)));
                    break;
                case AccountKind.Checking when cents < 0 && BankProfiles.Current.CardPaidBy(transaction.Description, atStart: false) is { } card:
                    if (!transaction.Pending)
                    {
                        payments.Add((card.Name, transaction.Id, new ImportedTransaction(transaction.Date, transaction.Description, -cents)));
                    }
                    else
                    {
                        pending.Add(new BankPendingRow(transaction.Date, -cents, card.Name));
                    }

                    break;
                case AccountKind.Checking when cents < 0 && IsCheckingSpending(transaction):
                    purchases.Add(new BankRow(transaction.Id, transaction.Pending, Purchase(transaction with { Description = CheckingImport.PurchaseTitle(transaction.Description) }, -cents)));
                    break;
                case AccountKind.Checking when cents > 0 && !transaction.Pending && CheckingImport.IsPaymentAppMoney(transaction.Description, cents):
                    appMoney.Add(new PaymentAppRepayment(WaypointDatabase.BankSyncMoneyPrefix + transaction.Id, BankProfiles.Current.PaymentApp.Name, cents, null, transaction.Date));
                    break;
                case AccountKind.Checking when cents < 0 && !transaction.Pending:
                    transfers.Add(new BankTransferRow(transaction.Id, transaction.Date, -cents, transaction.Description));
                    break;
                case AccountKind.Checking when cents < 0:
                    // Still waiting to leave, and already off the balance the bank gives, so a bill due today isn't taken off again.
                    pending.Add(new BankPendingRow(transaction.Date, -cents));
                    break;
                case AccountKind.Checking when cents > 0 && !transaction.Pending && CheckingImport.IsSavingsTransfer(transaction.Description):
                    // Money back from savings, kept with negative cents so the savings balance comes down as an export's row brings it.
                    transfers.Add(new BankTransferRow(transaction.Id, transaction.Date, -cents, transaction.Description));
                    break;
                case AccountKind.Checking when cents > 0 && IsCheckingSpending(transaction):
                    // A debit card refund comes off spending. Payment app money is only ever asked about, once it posts.
                    if (!BankProfiles.Current.PaymentApp.Mentions(transaction.Description) && !CheckingImport.IsSavingsTransfer(transaction.Description))
                    {
                        purchases.Add(new BankRow(transaction.Id, transaction.Pending, Purchase(transaction with { Description = CheckingImport.PurchaseTitle(transaction.Description) }, -cents)));
                    }

                    break;
                case AccountKind.Checking when cents > 0 && !transaction.Pending:
                    deposits.Add(new CheckingRow(transaction.Date, transaction.Description, cents, CheckingKind.Other));
                    break;
            }
        }

        return new TellerMapped(purchases, payments, appMoney, transfers, deposits, pending);
    }

    private static ImportedTransaction Purchase(TellerTransaction transaction, long cents)
    {
        var bank = transaction.Category is { } category ? BankCategory.GetValueOrDefault(category) : null;
        return new ImportedTransaction(transaction.Date, transaction.Description, cents, null, CsvImport.SuggestedCategories(bank), RestaurantPurchases.IsBankRestaurant(bank));
    }

    private static bool IsPayment(TellerTransaction transaction) =>
        PaymentTypes.Contains(transaction.Type ?? "", StringComparer.OrdinalIgnoreCase)
        || PaymentWording().IsMatch(transaction.Description)
        || CsvImport.IsCardCredit(transaction.Description);

    /// <summary>
    /// A checking row that's spending: a card purchase by Teller's type, a row that reads like the checking profile's
    /// purchases, or a payment app payment, the same as a checking export counts.
    /// </summary>
    private static bool IsCheckingSpending(TellerTransaction transaction) =>
        string.Equals(transaction.Type, "card_payment", StringComparison.OrdinalIgnoreCase)
        || CheckingImport.IsPurchase(transaction.Description)
        || CheckingImport.IsPaymentAppPayment(transaction.Description);

    /// <summary>
    /// The balance the budget keeps for an account, in cents: what's owed on a card (Teller's ledger, since a card's
    /// available is the credit left), what can be spent in checking, and what's in savings.
    /// </summary>
    public static long? BalanceCents(AccountKind kind, TellerBalance balance)
    {
        var amount = kind switch
        {
            AccountKind.Card => balance.Ledger,
            AccountKind.Checking => balance.Available ?? balance.Ledger,
            _ => balance.Ledger ?? balance.Available,
        };
        return amount is { } value ? Cents.Of(value, MidpointRounding.AwayFromZero) : null;
    }
}
