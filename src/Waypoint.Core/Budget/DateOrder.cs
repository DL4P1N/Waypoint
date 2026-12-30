using System.Globalization;

namespace Waypoint.Core.Budget;

/// <summary>Which comes first in a date of numbers, such as 01/03/2026.</summary>
public enum DateOrder
{
    MonthFirst,
    DayFirst,
}

/// <summary>
/// What's known about an account's dates before its file is read, for a file that doesn't show the order itself. The
/// phones' DateOrderKnown is the same (shared/budget/import-vectors.json).
/// </summary>
/// <param name="Remembered">What an earlier file of the account showed, or the person said about one.</param>
/// <param name="MonthFirstRegion">Whether the device's region writes the month first. Passed in, never read here.</param>
/// <param name="Answer">What the person said about this file.</param>
public sealed record DateOrderKnown(DateOrder? Remembered = null, bool MonthFirstRegion = true, DateOrder? Answer = null)
{
    /// <summary>What to remember for the account, once the file was read: what it showed itself, or the answer given for it.</summary>
    public DateOrder? Settled { get; internal set; }

    /// <summary>The same, with nothing settled, for a second look at the file that mustn't change what's remembered.</summary>
    internal DateOrderKnown Copy() => new(Remembered, MonthFirstRegion, Answer);
}

/// <summary>
/// A file whose dates read both ways, with nothing to settle it. Example is one of them, as written, and the day it is
/// each way. Callers that can't ask say the message, and nothing of the file is kept.
/// </summary>
public sealed class DateOrderUnclear(string example, DateOnly dayFirst, DateOnly monthFirst) : FormatException(
    "I can't tell whether the dates in that file put the day or the month first. Import it on Budget on the PC, which asks.")
{
    public const string Question = "Which comes first in this file's dates, the day or the month?";

    /// <summary>Said for a file left out because the question was closed.</summary>
    public const string NotPicked = "No order was picked for its dates.";

    /// <summary>The account whose files the answer is kept for.</summary>
    public string Account { get; internal set; } = "";

    public string Example => example;

    public DateOnly DayFirst => dayFirst;

    public DateOnly MonthFirst => monthFirst;

    /// <summary>The example both ways, and what the answer is kept for.</summary>
    public string Describe() => $"{Example} could be {Short(DayFirst)} or {Short(MonthFirst)}. The answer is remembered for {Account} files.";

    public string Label(DateOrder order) => order == DateOrder.DayFirst ? $"The day ({Short(DayFirst)})" : $"The month ({Short(MonthFirst)})";

    private static string Short(DateOnly day) => day.ToString("MMM d", CultureInfo.InvariantCulture);
}

/// <summary>Where each account's order is remembered, and how a region's own is told.</summary>
public static class DateOrders
{
    // One synced preference for each account a bank file can be for (sync/schema.json), so an answer for one never
    // takes the place of another's, and the same file reads the same on every device.
    public const string CheckingKey = "date_order_checking";
    public const string CardKey = "date_order_card";
    public const string RewardsCardKey = "date_order_rewards_card";
    public const string PaymentAppKey = "date_order_payment_app";

    private const string Day = "day";
    private const string Month = "month";

    /// <summary>What's kept, or null when nothing is or it can't be read.</summary>
    public static DateOrder? Read(string? kept) => kept switch
    {
        Day => DateOrder.DayFirst,
        Month => DateOrder.MonthFirst,
        _ => null,
    };

    public static string Write(DateOrder order) => order == DateOrder.DayFirst ? Day : Month;

    /// <summary>
    /// Whether a region's short date pattern, such as M/d/yyyy, starts with the month. One that starts with the year
    /// says nothing about how that region's banks write a date without the year in front.
    /// </summary>
    public static bool StartsWithMonth(string pattern) => pattern.FirstOrDefault(letter => letter is 'd' or 'M' or 'L' or 'y') is 'M' or 'L';
}
