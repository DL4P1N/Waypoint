using System.Globalization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Budget;

/// <summary>
/// Whole cents from an amount in dollars, typed into a money box, sent with a command, or read from a bank file or
/// bank sync. An amount past <see cref="Max"/> either way is turned away (null) instead of overflowing a long: no real
/// amount comes near it, and seventeen typed digits would otherwise crash Waypoint. The phones do the same
/// (core/money/Cents.kt).
/// </summary>
public static partial class Cents
{
    /// <summary>A trillion dollars, in cents.</summary>
    public const long Max = 100_000_000_000_000L;

    /// <summary>The largest exponent a file's amount may have either way, such as 1e28. Past it the row can't be read.</summary>
    public const int MaxExponent = 28;

    private const decimal MaxDollars = Max / 100m;

    /// <summary>
    /// <paramref name="dollars"/> in cents, rounded by <paramref name="halves"/>: away from zero as the forms round,
    /// to even as the imports do. Null past a trillion dollars.
    /// </summary>
    public static long? Of(decimal dollars, MidpointRounding halves)
    {
        // Checked in dollars first, so multiplying by 100 can't overflow a decimal either.
        if (Math.Abs(dollars) > MaxDollars)
        {
            return null;
        }

        var cents = Math.Round(dollars * 100m, halves);
        return Math.Abs(cents) > Max ? null : (long)cents;
    }

    /// <summary>
    /// A file's or a command's amount as a decimal, with any exponent kept within <see cref="MaxExponent"/> either way. False for
    /// anything that can't be read that way.
    /// </summary>
    public static bool TryParse(string text, NumberStyles styles, out decimal value)
    {
        if (Exponent().Match(text) is { Success: true } match
            && (!int.TryParse(match.Groups["power"].Value, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var power) || power is < -MaxExponent or > MaxExponent))
        {
            value = 0;
            return false;
        }

        return decimal.TryParse(text, styles, CultureInfo.InvariantCulture, out value);
    }

    [GeneratedRegex(@"[eE](?<power>[+-]?\d+)")]
    private static partial Regex Exponent();
}
