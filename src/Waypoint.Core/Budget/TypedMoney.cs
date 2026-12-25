using System.Globalization;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Budget;

/// <summary>
/// Reads a money box in a form: the budget forms and hourly pay. A comma or a point can be either mark, told apart by
/// where it stands, so "12,50" is $12.50 and not $1,250.00, and an amount that could be two is asked about
/// (<see cref="Question"/>) instead of guessed. The phones read their boxes the same way (budget/TypedMoney.kt), and
/// shared/budget/typed-money-vectors.json holds both to it. Typed Ask lines and bank files have their own readers.
/// </summary>
public static class TypedMoney
{
    /// <summary>What a form says when a money box holds something that isn't an amount.</summary>
    public const string BadMoney = "Try an amount like 12.50.";

    /// <summary>The amount in cents when it has one reading. Null when it isn't an amount, or could be two.</summary>
    public static long? ToCents(string text) => Read(text) is { Decimal: null, Text: { } amount } ? Parse(amount) : null;

    /// <summary>
    /// What to ask when the amount could be two, or null when it couldn't: "1,250" could be $1,250.00 or $1.25. Type it
    /// as 1250 or 1,25.
    /// </summary>
    public static string? Question(string text)
    {
        if (Read(text) is not { Text: { } thousands, Decimal: { } small } || Parse(thousands) is not { } largeCents || Parse(small) is not { } smallCents)
        {
            return null;
        }

        var typed = Strip(text);
        var mark = typed.Contains(',') ? ',' : '.';
        var smallTyped = string.Create(CultureInfo.InvariantCulture, $"{smallCents / 100}{mark}{smallCents % 100:00}");
        return $"\"{typed}\" could be {Briefing.Money(largeCents)} or {Briefing.Money(smallCents)}. Type it as {thousands} or {smallTyped}.";
    }

    /// <summary>What a form says about a box it can't save: the question when the amount could be two, or its usual example.</summary>
    public static string Problem(string text, string example = BadMoney) => Question(text) ?? example;

    /// <summary>
    /// The amount with a point before the cents and no thousands marks, or no text when it isn't an amount. With both
    /// marks, the last is the decimal mark ("1,250.50", "1.250,50"). A mark typed more than once groups thousands. One
    /// mark is the decimal mark, unless exactly three digits follow it and one to three stand before it, not starting
    /// with 0: then it could be either, and <c>Decimal</c> holds the second reading.
    /// </summary>
    private static (string? Text, string? Decimal) Read(string text)
    {
        var typed = Strip(text);
        if (!typed.Any(char.IsAsciiDigit) || typed.Any(c => !char.IsAsciiDigit(c) && c is not (',' or '.')))
        {
            return default;
        }

        var commas = typed.Count(c => c == ',');
        var points = typed.Count(c => c == '.');
        if (commas + points == 0)
        {
            return (typed, null);
        }

        if (commas > 0 && points > 0)
        {
            var last = Math.Max(typed.LastIndexOf(','), typed.LastIndexOf('.'));
            var isComma = typed[last] == ',';
            return (isComma ? commas : points) == 1 && Grouped(typed[..last], isComma ? '.' : ',') is { } whole
                ? ($"{whole}.{typed[(last + 1)..]}", null)
                : default;
        }

        var mark = commas > 0 ? ',' : '.';
        if (commas + points > 1)
        {
            return (Grouped(typed, mark), null);
        }

        var at = typed.IndexOf(mark);
        var (before, after) = (typed[..at], typed[(at + 1)..]);
        return after.Length == 3 && before.Length is >= 1 and <= 3 && before[0] != '0'
            ? (before + after, $"{before}.{after}")
            : ($"{before}.{after}", null);
    }

    private static long? Parse(string amount) =>
        decimal.TryParse(amount, NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var dollars) ? Cents.Of(dollars, MidpointRounding.AwayFromZero) : null;

    /// <summary>What was typed, without the spaces around it or a dollar sign.</summary>
    private static string Strip(string text) => text.Trim().Replace("$", "", StringComparison.Ordinal);

    /// <summary>The digits of a number whose thousands are split by <paramref name="mark"/>, or null when they aren't in threes after the first group.</summary>
    private static string? Grouped(string text, char mark)
    {
        var groups = text.Split(mark);
        return groups[0].Length is >= 1 and <= 3 && groups.Skip(1).All(group => group.Length == 3) ? string.Concat(groups) : null;
    }
}
