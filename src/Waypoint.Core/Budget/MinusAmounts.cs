using System.Globalization;

namespace Waypoint.Core.Budget;

/// <summary>What a card file's minus amounts are. Most cards write purchases as plus amounts, and some write them as minus.</summary>
public enum MinusIs
{
    Refunds,
    Purchases,
}

/// <summary>
/// How a row was read before bank files were read as they are now, when that differs: by other columns, with another
/// sign, or with the marks that stood in for letters that aren't UTF-8. A row kept under its old key is known by it,
/// so a file imported before doesn't add its rows again. The phones' OldRead is the same.
/// </summary>
public sealed record OldRead(DateOnly Date, string Description, long Cents);

/// <summary>
/// A card file that doesn't show whether its amounts are purchases or refunds: nothing in it says, and what's kept
/// from earlier files doesn't either. Title and Written are one of its rows, as the file has it. Callers that can't
/// ask say the message, and nothing of the file is kept. The phones' MinusUnclear is the same.
/// </summary>
public sealed class MinusUnclear(string title, string written, DateOnly date, string message) : FormatException(message)
{
    public const string Question = "Is this a purchase or a refund?";

    /// <summary>Said where nobody can be asked.</summary>
    public const string CantTell = "I can't tell purchases from refunds in that file, so nothing was imported from it. Import it on Budget, which asks about one of its rows.";

    /// <summary>Said for a file left out because the question was closed.</summary>
    public const string NotPicked = "Purchase or refund wasn't picked for it.";

    /// <summary>The two answers.</summary>
    public const string Purchase = "A purchase";

    public const string Refund = "A refund";

    /// <summary>What the two answers are for.</summary>
    public const string Asked = "This row is";

    public string Title => title;

    /// <summary>The row's amount as the file writes it, such as -12.50.</summary>
    public string Written => written;

    public DateOnly Date => date;

    /// <summary>The row asked about, and what the answer is for.</summary>
    public string Describe() =>
        $"{Title}, {Written} on {Date.ToString("MMM d", CultureInfo.InvariantCulture)}. The rest of the file is read the same way.";

    /// <summary>What the file's minus amounts are when the row asked about is a purchase, or a refund.</summary>
    public MinusIs When(bool purchase) => purchase == IsMinus ? MinusIs.Purchases : MinusIs.Refunds;

    private bool IsMinus => Written.Contains('-') || Written.Contains('(');
}
