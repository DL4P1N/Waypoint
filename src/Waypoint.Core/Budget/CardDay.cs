using System.Globalization;
using System.Text.RegularExpressions;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Budget;

/// <summary>
/// A card's closing or autopay day as Set a card limit takes it: a day of the month, or cleared. The phone's
/// BudgetOps.setCardLimit reads the same text and says the same words.
/// </summary>
public readonly partial record struct CardDay(int? Day)
{
    /// <summary>
    /// Reads a field. Empty leaves the day as it is (null). "0", "none", "off" and "no" clear it, and 1 to 31 set
    /// it, with or without an ending such as 21st. Anything else isn't a day, and false is returned.
    /// </summary>
    public static bool TryRead(string? text, out CardDay? day)
    {
        day = null;
        var typed = text?.Trim().ToLowerInvariant() ?? "";
        if (typed.Length == 0)
        {
            return true;
        }

        if (typed is "0" or "none" or "off" or "no")
        {
            day = new CardDay(null);
            return true;
        }

        if (Number().Match(typed) is { Success: true } match && int.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture) is >= 1 and <= 31 and var number)
        {
            day = new CardDay(number);
            return true;
        }

        return false;
    }

    /// <summary>Said under the form's day fields.</summary>
    public const string FormNote = "Autopay is the day the card's balance comes out of checking. An empty field stays as it is, and 0 clears a day.";

    /// <summary>A day of the month as it's said: 1st, 2nd, 3rd, 11th, 22nd.</summary>
    public static string Ordinal(int day) => WaypointDatabase.Ordinal(day);

    /// <summary>What Set a card limit says it changed: the limit, the closing day, and autopay, each only when given.</summary>
    public static string Describe(string card, long? limitCents, CardDay? close, CardDay? autopay)
    {
        var said = new List<string>();
        if (limitCents is { } cents)
        {
            said.Add($"{card} limit is now {Briefing.Money(cents)}");
        }

        if (close is { } closes)
        {
            var who = said.Count == 0 ? card : "It";
            said.Add(closes.Day is { } day ? $"{who} closes on the {Ordinal(day)}" : $"{who} has no closing day now");
        }

        if (autopay is { } pays)
        {
            var who = said.Count == 0 ? $"{card} autopay" : "Autopay";
            said.Add(pays.Day is { } day ? $"{who} is on the {Ordinal(day)}" : $"{who} is off");
        }

        return string.Join(". ", said);
    }

    [GeneratedRegex(@"^(\d{1,2})(?:st|nd|rd|th)?$")]
    private static partial Regex Number();
}
