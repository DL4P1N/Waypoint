using System.Text.Json;

namespace Waypoint.Core.Budget;

/// <summary>
/// The budget accounts bank sync counts, as the phones are told them: a JSON list of the accounts' names, which sync
/// sends with the accounts anyway, and nothing else about the bank. Bank sync writes it (<see cref="Teller.TellerSync"/>)
/// and the phones only read it, to say why such an account can't be taken off the budget.
/// </summary>
public static class LinkedAccounts
{
    public const string PreferenceKey = "bank_linked_accounts";

    /// <summary>No account is linked.</summary>
    public const string None = "[]";

    /// <summary>The names as sent: each once, whatever its case, in one order, so the same accounts are always the same text.</summary>
    public static string Write(IEnumerable<string> names) =>
        JsonSerializer.Serialize(names.Distinct(StringComparer.OrdinalIgnoreCase).Order(StringComparer.OrdinalIgnoreCase));

    /// <summary>Why one of them can't be taken off the budget. The phones say the same (LinkedAccounts.cantRemove).</summary>
    public static string CantRemove(string name) =>
        $"{name} is linked through bank sync, so the next sync would add it again. On the PC, under Settings, Budget, Change makes that bank account count as another one, and Remove takes the bank off.";
}
