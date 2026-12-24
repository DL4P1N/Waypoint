using System.Text.RegularExpressions;

namespace Waypoint.Core.Budget;

/// <summary>An imported purchase as it's kept, for telling which card a file is for.</summary>
public sealed record FiledPurchase(string Account, string Key, string Title, DateOnly Date, long Cents, bool Canceled);

/// <summary>
/// A card file that could be for more than one card: Cards, or one that isn't kept yet, whose purchases would go under
/// ProfileCard. Purchases is what's in it. Callers that can't ask say the message, and nothing of the file is kept.
/// </summary>
public sealed class CardFileUnclear(IReadOnlyList<string> cards, string profileCard, IReadOnlyList<ImportedTransaction> purchases) : FormatException(
    $"That card file could be for {string.Join(", ", cards)} or another card. Import it on Budget on the PC, which asks which card it's for.")
{
    public string ProfileCard => profileCard;

    public IReadOnlyList<string> Cards => cards;

    public IReadOnlyList<ImportedTransaction> Purchases => purchases;
}

/// <summary>
/// Which card a card file is for. A file doesn't say, and the bank profile's name for files of its shape may not be
/// what the card is called here: bank sync names a card after the bank when no name fits. Filed under the wrong name,
/// every purchase bank sync also has would count twice, so what's already kept has to settle it, or the person does.
/// It only reads what syncs, and the phone's CardFile decides the same (shared/budget/import-vectors.json).
/// </summary>
public static partial class CardFile
{
    private const int SameDays = 3;

    /// <summary>
    /// A file's keys start with the profile's card name whichever card it's filed under, so purchases filed before
    /// under another name are still known, and so that the card a file was filed under can be read back from them.
    /// </summary>
    public static bool IsFileKey(string key) => FileKey().IsMatch(key);

    [GeneratedRegex(@"\|\d{4}-\d{2}-\d{2}\|", RegexOptions.CultureInvariant)]
    private static partial Regex FileKey();

    /// <param name="profileCard">The bank profile's card for a file of this shape.</param>
    /// <param name="purchases">The file's purchases.</param>
    /// <param name="keys">The key each of them has or would have.</param>
    /// <param name="kept">Every imported purchase, deleted ones too.</param>
    /// <param name="linked">The cards among them that bank sync reads.</param>
    /// <returns>The card, or null when it isn't certain.</returns>
    public static string? For(string profileCard, IReadOnlyList<ImportedTransaction> purchases, IReadOnlyList<string> keys, IReadOnlyList<FiledPurchase> kept, IReadOnlyList<string> linked)
    {
        if (linked.Count == 0)
        {
            return profileCard;
        }

        var filed = kept.Where(row => IsFileKey(row.Key) && row.Key.StartsWith($"{profileCard}|", StringComparison.Ordinal)).ToList();
        var filedUnder = filed.Select(row => row.Account).Distinct().ToList();
        var known = keys.ToHashSet();
        var sameFile = filed.Where(row => known.Contains(row.Key)).ToList();
        var sameFileUnder = sameFile.Select(row => row.Account).Distinct().ToList();

        // Imported before, so it adds nothing, and it stays where it was filed.
        if (known.Count > 0 && sameFile.Select(row => row.Key).Distinct().Count() == known.Count)
        {
            return sameFileUnder.Count == 1 ? sameFileUnder[0] : profileCard;
        }

        // The card whose bank sync purchases the file shows. Another card can have one or two alike, by chance.
        var synced = kept.Where(row => linked.Contains(row.Account) && !IsFileKey(row.Key) && !row.Canceled).ToLookup(row => row.Cents);
        var shown = purchases
            .SelectMany(purchase => synced[purchase.AmountCents].Where(row => Same(row, purchase.Date, purchase.Description)).Select(row => row.Account).Distinct())
            .GroupBy(account => account).ToDictionary(account => account.Key, account => account.Count());
        if (shown.Count > 0)
        {
            var most = shown.MaxBy(pair => pair.Value);
            return most.Value * 2 > shown.Values.Sum() && (most.Key == profileCard || filedUnder.Contains(most.Key)) ? most.Key : null;
        }

        // Part of it was filed before.
        if (sameFileUnder.Count == 1 && sameFileUnder[0] != profileCard)
        {
            return sameFileUnder[0];
        }

        if (linked.Contains(profileCard))
        {
            return profileCard;
        }

        if (filedUnder.All(account => account == profileCard))
        {
            // The profile's card has purchases of its own, and none of them are on a linked card, so it's another card.
            var own = kept.Where(row => row.Account == profileCard && !row.Canceled).ToList();
            return own.Count > 0 && !own.Any(row => synced[row.Cents].Any(other => Same(other, row.Date, row.Title))) ? profileCard : null;
        }

        return filedUnder.Count == 1 && linked.Count == 1 && filedUnder[0] == linked[0] ? linked[0] : null;
    }

    private static bool Same(FiledPurchase row, DateOnly date, string title) =>
        Math.Abs(row.Date.DayNumber - date.DayNumber) <= SameDays && MerchantName.Same(row.Title, title);
}
