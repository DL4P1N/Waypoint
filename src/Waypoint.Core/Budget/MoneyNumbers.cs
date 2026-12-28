using System.Globalization;
using System.Text.RegularExpressions;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Budget;

/// <summary>Which of the money numbers a box in Settings changes.</summary>
public enum MoneyNumber
{
    TakeHome,
    PayLag,
    CheckingMinimum,
    CushionTarget,
}

/// <summary>What typing a number came to: what to save, or null when it can't be used, and what to say either way.</summary>
public sealed record TypedNumber(string? Value, string Text);

/// <summary>
/// The money numbers a person can set, with what's used until they do. Two estimate paychecks: the share of gross pay
/// that's taken home, and the days from the end of a pay period to its payday. Two judge balances: the least to keep in
/// checking, and what the cushion should reach. Each is a synced setting, and one that's missing, blank or out of range
/// counts as not set. The phones read and save them the same way (budget/MoneyNumbers.kt), and
/// shared/budget/money-numbers-vectors.json holds both to it.
/// </summary>
/// <remarks>
/// The usual share assumes about 14% of gross pay is withheld, which fits federal and state withholding plus 7.65% for
/// Social Security and Medicare on hourly pay. It's an assumption, not a tax calculation, and a pay stub is the way to
/// check it.
/// </remarks>
public sealed partial record MoneyNumbers(decimal TakeHomeShare = 0.86m, int PayLagDays = 7, long CheckingMinimumCents = 15000, long CushionTargetCents = 50000)
{
    public static readonly MoneyNumbers Usual = new();

    public const string TakeHomeLabel = "Take-home share of your pay, in percent";
    public const string TakeHomeNote = "What's left after taxes. On a pay stub, it's take-home pay divided by gross pay.";
    public const string PayLagLabel = "Days from the end of a pay period to payday";
    public const string BalancesTitle = "Checking minimum and cushion";
    public const string CheckingMinimumLabel = "Checking minimum, the least you want in checking";
    public const string CushionTargetLabel = "Cushion target, what you want your cushion to reach";
    public const string CushionTargetNote = "Money more than a fifth past the target shows as ready to invest. With 0, there's no target.";

    private const int MaxLagDays = 31;
    private const long MaxCents = 100_000_000;

    /// <summary>Where the cushion holds more than it needs: a fifth past its target, so one just past it isn't called spare yet.</summary>
    public long CushionTopCents => CushionTargetCents + CushionTargetCents / 5;

    /// <summary>The preference each is kept under, which the phones share.</summary>
    public static string Key(MoneyNumber which) => which switch
    {
        MoneyNumber.TakeHome => "take_home_percent",
        MoneyNumber.PayLag => "pay_lag_days",
        MoneyNumber.CheckingMinimum => "checking_minimum_cents",
        _ => "cushion_target_cents",
    };

    /// <summary>The numbers in use, from what's saved under each <see cref="Key"/>.</summary>
    public static MoneyNumbers Read(Func<string, string?> saved) => new(
        Percent(saved(Key(MoneyNumber.TakeHome))) is { } percent ? percent / 100m : Usual.TakeHomeShare,
        Whole(saved(Key(MoneyNumber.PayLag)), MaxLagDays) is { } days ? (int)days : Usual.PayLagDays,
        Whole(saved(Key(MoneyNumber.CheckingMinimum)), MaxCents) ?? Usual.CheckingMinimumCents,
        Whole(saved(Key(MoneyNumber.CushionTarget)), MaxCents) ?? Usual.CushionTargetCents);

    /// <summary>A number as its box shows it: 86, 7 or 150.00.</summary>
    public string Box(MoneyNumber which) => which switch
    {
        MoneyNumber.TakeHome => (TakeHomeShare * 100m).ToString("0.##", CultureInfo.InvariantCulture),
        MoneyNumber.PayLag => PayLagDays.ToString(CultureInfo.InvariantCulture),
        MoneyNumber.CheckingMinimum => Amount(CheckingMinimumCents),
        _ => Amount(CushionTargetCents),
    };

    /// <summary>What was typed in a number's box. An emptied box goes back to the usual number, saved as a blank.</summary>
    public static TypedNumber Typed(MoneyNumber which, string text)
    {
        var typed = text.Trim();
        if (typed.Length == 0)
        {
            return new("", Usual.Said(which, "back to"));
        }

        if (which == MoneyNumber.TakeHome)
        {
            var number = typed.TrimEnd('%').TrimEnd().Replace(',', '.');
            // Someone who thinks of it as a share types 0.86, which as a percent would be next to nothing.
            return Percent(number) is not { } percent ? new(null, "Take-home share has to be above 0% and at most 100%, like 86.")
                : percent < 1 ? new(null, "Type it as a percent, like 86.")
                : Saved(percent.ToString("0.##", CultureInfo.InvariantCulture));
        }

        if (which == MoneyNumber.PayLag)
        {
            return Whole(typed, MaxLagDays) is { } days
                ? Saved(days.ToString(CultureInfo.InvariantCulture))
                : new(null, $"It has to be a whole number of days from 0 to {MaxLagDays}, like {Usual.PayLagDays}.");
        }

        var name = which == MoneyNumber.CheckingMinimum ? "Checking minimum" : "Cushion target";
        return typed.Replace("$", "", StringComparison.Ordinal).TrimStart().StartsWith('-') ? new(null, $"{name} can't be below {Briefing.Money(0)}.")
            : TypedMoney.ToCents(typed) is not { } cents ? new(null, TypedMoney.Problem(typed, $"Try an amount like {Usual.Box(which)}."))
            : cents > MaxCents ? new(null, $"{name} can be at most {Briefing.Money(MaxCents)}.")
            : Saved(cents.ToString(CultureInfo.InvariantCulture));

        TypedNumber Saved(string value) => new(value, Read(key => key == Key(which) ? value : null).Said(which, "now"));
    }

    /// <summary>The take-home share as it's said: 86% or 84.5%.</summary>
    public string TakeHomeText => $"{Box(MoneyNumber.TakeHome)}%";

    private string Said(MoneyNumber which, string how) => which switch
    {
        MoneyNumber.TakeHome => $"Take-home share is {how} {TakeHomeText}, for estimating paychecks from your shifts.",
        MoneyNumber.PayLag when PayLagDays == 0 => $"Payday is {how} the day a pay period ends.",
        MoneyNumber.PayLag => $"Payday is {how} {PayLagDays} {(PayLagDays == 1 ? "day" : "days")} after a pay period ends.",
        MoneyNumber.CheckingMinimum => $"Checking minimum is {how} {Briefing.Money(CheckingMinimumCents)}.",
        _ when CushionTargetCents == 0 => "There's no cushion target now.",
        _ => $"Cushion target is {how} {Briefing.Money(CushionTargetCents)}.",
    };

    private static string Amount(long cents) => (cents / 100m).ToString("0.00", CultureInfo.InvariantCulture);

    /// <summary>Above 0 and up to 100, with at most two decimals.</summary>
    private static decimal? Percent(string? text) =>
        text is not null && PercentText().IsMatch(text) && decimal.Parse(text, NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture) is > 0 and <= 100 and var percent ? percent : null;

    private static long? Whole(string? text, long most) =>
        text is not null && WholeText().IsMatch(text) && long.Parse(text, NumberStyles.None, CultureInfo.InvariantCulture) is var number && number <= most ? number : null;

    [GeneratedRegex(@"\A[0-9]{1,3}(\.[0-9]{1,2})?\z")]
    private static partial Regex PercentText();

    [GeneratedRegex(@"\A[0-9]{1,9}\z")]
    private static partial Regex WholeText();
}
