using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Budget;

/// <summary>
/// The banks the importers and alert readers know, one for each part they play: checking, two cards, a brokerage,
/// and a payment app. The built-in values describe example banks. A bank-profiles.json file next to settings.json
/// maps each one to your own bank's names, sender domains, and statement wording, and is read once at startup.
/// Names are also the account names purchases are kept under, so a profile's names must match the accounts already
/// in the database.
/// </summary>
public sealed class BankProfiles
{
    public const string FileName = "bank-profiles.json";

    private static readonly JsonSerializerOptions Options = new()
    {
        PropertyNameCaseInsensitive = true,
        ReadCommentHandling = JsonCommentHandling.Skip,
        AllowTrailingCommas = true,
    };

    private static readonly AsyncLocal<BankProfiles?> Scoped = new();
    private static BankProfiles _loaded = new();

    private Regex? _transferWording;
    private Regex? _savingWords;

    public CheckingProfile Checking { get; init; } = new();

    /// <summary>The card whose exports have no type column.</summary>
    public AlertCardProfile Card { get; init; } = new();

    /// <summary>The card whose exports have a type column (DEBIT or CREDIT).</summary>
    public RewardsCardProfile RewardsCard { get; init; } = new();

    public BrokerageProfile Brokerage { get; init; } = new();

    public PaymentAppProfile PaymentApp { get; init; } = new();

    /// <summary>
    /// Readable names for merchants, each a pair of the text a statement has (case ignored) and the name to show,
    /// such as ["BLUEPLATE*", "Blue Plate"]. They're tried before the built-in ones, in order, and the first match wins.
    /// </summary>
    public IReadOnlyList<IReadOnlyList<string>> MerchantNames { get; init; } = [];

    /// <summary>The profiles in use: those read at startup, or the built-in ones when there's no file.</summary>
    public static BankProfiles Current => Scoped.Value ?? Volatile.Read(ref _loaded);

    /// <summary>
    /// Why bank-profiles.json couldn't be used at the start, or null. While it's set these are only the built-in example
    /// banks, so bank files and bank sync wait: they'd put purchases under the wrong account names.
    /// </summary>
    [JsonIgnore]
    public string? Problem { get; init; }

    /// <summary>What an import or a sync says while it waits for the file to be fixed.</summary>
    public const string Waits = $"Waiting for {FileName} to be fixed, so nothing goes under the wrong account. Fix it and restart Waypoint, then try again.";

    /// <summary>The cards by account name, alert card first.</summary>
    public IEnumerable<CardProfile> Cards => [Card, RewardsCard];

    /// <summary>
    /// Reads bank-profiles.json from the data folder and uses it from now on. Without one, the built-in profiles are
    /// used. A file that can't be read is left as it is and never stops the start: <see cref="Problem"/> says plainly
    /// where it went wrong, and importing waits rather than file purchases under the wrong names.
    /// </summary>
    public static BankProfiles Load(string directory)
    {
        var profiles = Read(directory);
        Volatile.Write(ref _loaded, profiles);
        return profiles;
    }

    internal static BankProfiles Read(string directory)
    {
        var path = Path.Combine(directory, FileName);
        string problem;
        try
        {
            return File.Exists(path) ? Parse(File.ReadAllText(path)) : new BankProfiles();
        }
        catch (InvalidDataException exception)
        {
            problem = exception.InnerException is JsonException json
                ? $"{FileName} couldn't be read{(json.LineNumber is { } line ? $" near line {line + 1}, position {(json.BytePositionInLine ?? 0) + 1}" : "")}."
                : exception.Message.TrimEnd('.') + ".";
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            problem = $"{FileName} couldn't be opened ({exception.Message.TrimEnd('.')}).";
        }

        return new BankProfiles
        {
            Problem = $"{problem} Waypoint started without it, and bank files and bank sync wait until it's fixed, so nothing goes under the wrong account. The file wasn't changed: fix it at {path} and restart Waypoint.",
        };
    }

    /// <summary>Uses these profiles from now on, for a file that changed while Waypoint runs (<see cref="BankProfilesSync"/>).</summary>
    internal static void Adopt(BankProfiles profiles) => Volatile.Write(ref _loaded, profiles);

    /// <summary>Profiles from JSON. Anything left out keeps its built-in value. Comments and trailing commas are allowed.</summary>
    public static BankProfiles Parse(string json)
    {
        BankProfiles? profiles;
        try
        {
            profiles = JsonSerializer.Deserialize<BankProfiles>(json, Options);
        }
        catch (JsonException exception)
        {
            throw new InvalidDataException($"{FileName} couldn't be read: {exception.Message}", exception);
        }

        profiles ??= new BankProfiles();
        if (new object?[] { profiles.Checking, profiles.Card, profiles.RewardsCard, profiles.Brokerage, profiles.PaymentApp }.Contains(null))
        {
            throw new InvalidDataException($"A profile in {FileName} is null. Leave it out to keep the built-in one.");
        }

        var names = new[] { profiles.Checking.Name, profiles.Card.Name, profiles.RewardsCard.Name, profiles.Brokerage.Name, profiles.PaymentApp.Name };
        if (names.Any(string.IsNullOrWhiteSpace))
        {
            throw new InvalidDataException($"Every profile in {FileName} needs a name.");
        }

        var accounts = new[] { profiles.Checking.Name, profiles.Card.Name, profiles.RewardsCard.Name };
        if (accounts.Distinct(StringComparer.OrdinalIgnoreCase).Count() != accounts.Length)
        {
            throw new InvalidDataException($"The checking and card names in {FileName} must each be different.");
        }

        if (string.IsNullOrWhiteSpace(profiles.RewardsCard.TypeColumn))
        {
            throw new InvalidDataException($"The rewards card's typeColumn in {FileName} can't be empty.");
        }

        if (profiles.MerchantNames is null || profiles.MerchantNames.Any(pair => pair is not { Count: 2 } || pair.Any(string.IsNullOrWhiteSpace)))
        {
            throw new InvalidDataException($"Each of the merchantNames in {FileName} needs to be a pair: the statement's text, then the name to show.");
        }

        var columns = profiles.PaymentApp.CsvColumns;
        if (columns is null || new[] { columns.Id, columns.Date, columns.From, columns.Amount }.Any(string.IsNullOrWhiteSpace) || profiles.PaymentApp.CsvDoneStatuses is null)
        {
            throw new InvalidDataException($"The payment app's csvColumns in {FileName} need id, date, from and amount.");
        }

        // A list set to null is an empty one, as on the phones. One holding null can't be used.
        IEnumerable<string?>[] lists =
        [
            profiles.Checking.CsvHeaders, profiles.Checking.SavingsDescriptors, profiles.Brokerage.CheckingDescriptors, profiles.PaymentApp.CheckingDescriptors,
            profiles.PaymentApp.CsvDoneStatuses,
            .. new CardProfile[] { profiles.Card, profiles.RewardsCard }.SelectMany(card =>
                new[] { card.PaymentDescriptors, card.CreditDescriptors, card.ExportPaymentDescriptors, card.CsvDateHeaders }),
        ];
        if (lists.Any(list => list.Contains(null)))
        {
            throw new InvalidDataException($"A list in {FileName} holds null. Take it out, or put text in its place.");
        }

        profiles.Checking.Validate();
        return profiles;
    }

    /// <summary>Uses these profiles in this flow of work only, until disposed. For tests.</summary>
    public static IDisposable Use(BankProfiles profiles)
    {
        var before = Scoped.Value;
        Scoped.Value = profiles;
        return new Restore(() => Scoped.Value = before);
    }

    /// <summary>The short name a purchase's source is shown by, from the account it was imported to.</summary>
    public string ShortNameOf(string account)
    {
        if (string.Equals(account, Checking.Name, StringComparison.OrdinalIgnoreCase))
        {
            return Checking.ShortName ?? account;
        }

        return Cards.FirstOrDefault(card => string.Equals(account, card.Name, StringComparison.OrdinalIgnoreCase))?.ShortName ?? account;
    }

    /// <summary>The card a checking row pays, from its description, or null when it isn't one of the cards.</summary>
    public CardProfile? CardPaidBy(string description, bool atStart) =>
        Cards.FirstOrDefault(card => card.PaymentDescriptors.Any(text => atStart
            ? description.StartsWith(text, StringComparison.OrdinalIgnoreCase)
            : description.Contains(text, StringComparison.OrdinalIgnoreCase)));

    /// <summary>Wording in a checking row that says money moved to savings or investing.</summary>
    public Regex TransferWording() => _transferWording ??= new Regex(
        string.Join('|', new[] { "TRANSFER", "SAVINGS", "INVEST", "BROKERAGE", Brokerage.Name }.Concat(Brokerage.CheckingDescriptors).Select(Regex.Escape)),
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    /// <summary>Words that make a scheduled bill a savings transfer or investing purchase.</summary>
    public Regex SavingWords() => _savingWords ??= new Regex(
        $@"\b(sav(e|es|ing|ings)|transfer\w*|invest\w*|{Regex.Escape(Brokerage.Name)}|cushion|brokerage|roth|ira|etf|index fund)\b",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    /// <summary>A wording setting as a regular expression, or why it can't be used.</summary>
    internal static Regex CompileSetting(string pattern, string setting, RegexOptions options)
    {
        try
        {
            return new Regex(pattern, options | RegexOptions.CultureInvariant, TimeSpan.FromSeconds(1));
        }
        catch (ArgumentException exception)
        {
            throw new InvalidDataException($"The {setting} in {FileName} isn't a regular expression that can be used: {exception.Message}", exception);
        }
    }

    private sealed class Restore(Action undo) : IDisposable
    {
        public void Dispose() => undo();
    }
}

/// <summary>The checking account, its export, and its alert emails.</summary>
public sealed class CheckingProfile
{
    private Regex? _purchasePrefix;
    private Regex? _referenceSuffix;

    /// <summary>The account name checking rows and purchases are kept under.</summary>
    public string Name { get; init; } = "Northwind Bank checking";

    /// <summary>How a purchase from checking is labeled in lists.</summary>
    public string? ShortName { get; init; } = "Checking";

    /// <summary>Column names that are all in the first line of a checking export.</summary>
    public IReadOnlyList<string> CsvHeaders { get; init => field = value ?? []; } = ["Details", "Balance"];

    /// <summary>
    /// A regular expression for the wording a card purchase starts with in a checking export, ignoring case. A row it
    /// matches at the start is spending, and what it matched is taken off to leave the merchant.
    /// </summary>
    public string PurchasePrefix { get; init; } = @"^(?:CARD )?PURCHASE(?: RETURN)?(?:\s+\d{2}/\d{2})?\s*";

    /// <summary>
    /// A regular expression for the reference number and anything after it at the end of a checking purchase,
    /// taken off to leave the merchant. Case matters here.
    /// </summary>
    public string ReferenceSuffix { get; init; } = @"\s+REF\s?\d{6,}.*$";

    /// <summary>
    /// How a transfer between checking and the savings account reads in a checking export, ignoring case. Money moved
    /// to savings raises the first savings account by the same amount, and money moved back lowers it.
    /// </summary>
    public IReadOnlyList<string> SavingsDescriptors { get; init => field = value ?? []; } = ["NORTHWIND SAVINGS"];

    public Regex PurchasePrefixPattern() => _purchasePrefix ??= Compile(PurchasePrefix, nameof(PurchasePrefix), RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    public Regex ReferenceSuffixPattern() => _referenceSuffix ??= Compile(ReferenceSuffix, nameof(ReferenceSuffix), RegexOptions.None);

    /// <summary>Checks that every wording setting is a regular expression that can be used.</summary>
    internal void Validate()
    {
        PurchasePrefixPattern();
        ReferenceSuffixPattern();
    }

    private static Regex Compile(string pattern, string setting, RegexOptions options) =>
        BankProfiles.CompileSetting(pattern, $"checking {setting}", options);
}

/// <summary>A credit card: its account name, and how its export and checking describe paying it.</summary>
public abstract class CardProfile
{
    public string Name { get; init; } = "";

    /// <summary>How a purchase on the card is labeled in lists. Null shows the name.</summary>
    public string? ShortName { get; init; }

    /// <summary>How a payment to this card starts in a checking export, and appears in a checking summary email.</summary>
    public IReadOnlyList<string> PaymentDescriptors { get; init => field = value ?? []; } = [];

    /// <summary>How the card's rewards credits read in its export. Like payments, they lower the balance but aren't refunds.</summary>
    public IReadOnlyList<string> CreditDescriptors { get; init => field = value ?? []; } = [];

    /// <summary>
    /// How paying the card reads in its own export, besides PAYMENT, AUTOPAY, and STATEMENT CREDIT, which always count.
    /// A row with any of these lowers the balance and isn't spending.
    /// </summary>
    public IReadOnlyList<string> ExportPaymentDescriptors { get; init => field = value ?? []; } = [];

    /// <summary>The name of the purchase date column in the card's export, besides "Transaction Date" and "Date".</summary>
    public IReadOnlyList<string> CsvDateHeaders { get; init => field = value ?? []; } = [];
}

/// <summary>The card whose exports have no type column. Older copies also read its alert emails, so it keeps that name in code.</summary>
public sealed class AlertCardProfile : CardProfile
{
    public AlertCardProfile()
    {
        Name = "Contoso Card";
        PaymentDescriptors = ["CONTOSO CARD"];
        CreditDescriptors = ["REWARD CREDIT"];
        CsvDateHeaders = ["Purchase Date"];
    }
}

/// <summary>The card whose exports have a type column.</summary>
public sealed class RewardsCardProfile : CardProfile
{
    public RewardsCardProfile()
    {
        Name = "Lucerne Card";
        ShortName = "Lucerne Card";
        PaymentDescriptors = ["LUCERNE CARD"];
    }

    /// <summary>
    /// The name of the column in the card's export, ignoring case, that says DEBIT or CREDIT. A file with it is this
    /// card's, and shows purchases as negative amounts. Its date, description, and amount columns are found by their
    /// usual names.
    /// </summary>
    public string TypeColumn { get; init; } = "Type";
}

/// <summary>Where savings transfers and investing go.</summary>
public sealed class BrokerageProfile
{
    /// <summary>What it's called until bank-profiles.json names it. The other built-in names are made up, and this one is said on the page.</summary>
    public const string NotNamed = "brokerage";

    public string Name { get; init; } = NotNamed;

    /// <summary>Its name where a sentence needs one, or "your brokerage".</summary>
    [JsonIgnore]
    public string Said => Name == NotNamed ? $"your {NotNamed}" : Name;

    /// <summary>How money moved to it appears in a checking export.</summary>
    public IReadOnlyList<string> CheckingDescriptors { get; init => field = value ?? []; } = ["FABRIKAM INV"];
}

/// <summary>
/// The payment app people send money through: how its rows read in checking, and its own export. Money that comes in
/// through it is never assumed to be a repayment; the Budget page asks what it was.
/// </summary>
public sealed class PaymentAppProfile
{
    public string Name { get; init; } = "Tailspin Pay";

    /// <summary>How the app's rows start in a checking export.</summary>
    public IReadOnlyList<string> CheckingDescriptors { get; init => field = value ?? []; } = ["TAILSPIN PAY"];

    /// <summary>The columns of the app's own export, by what they hold. A file with all of them is the app's.</summary>
    public PaymentAppColumns CsvColumns { get; init; } = new();

    /// <summary>
    /// What the status column says for money that really arrived (case ignored). Rows with another status, such as
    /// one still pending, are left out. Empty counts every row.
    /// </summary>
    public IReadOnlyList<string> CsvDoneStatuses { get; init; } = ["Complete"];

    /// <summary>Whether a checking row is the app's, anywhere in its description.</summary>
    public bool Mentions(string description) =>
        CheckingDescriptors.Any(text => description.Contains(text, StringComparison.OrdinalIgnoreCase));

    /// <summary>Whether a checking row starts as the app's.</summary>
    public bool Starts(string description) =>
        CheckingDescriptors.Any(text => description.StartsWith(text, StringComparison.OrdinalIgnoreCase));
}

/// <summary>The column names (case ignored) in the payment app's own export.</summary>
public sealed class PaymentAppColumns
{
    public string Id { get; init; } = "ID";

    public string Date { get; init; } = "Date";

    public string From { get; init; } = "From";

    public string Note { get; init; } = "Note";

    public string Amount { get; init; } = "Amount";

    public string Status { get; init; } = "Status";
}
