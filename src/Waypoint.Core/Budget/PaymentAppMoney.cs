using System.Globalization;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Budget;

/// <summary>Part of a payment that paid back one purchase.</summary>
/// <param name="Title">The purchase's name, when it's still there.</param>
public sealed record RepaymentShare(long ItemId, string? Title, long Cents);

/// <summary>
/// Money that came in through the payment app, and what the person said it was. It's never assumed to be a
/// repayment: each one asks, with equal choices, and the answer can be changed later. One payment can pay back
/// several purchases, each with its own share, and what's left over is asked about too.
/// </summary>
/// <param name="MessageId">The payment's key: where it was read from, made the same way on every device.</param>
/// <param name="Payer">Who sent it, or the app's name when only a bank row showed it.</param>
/// <param name="Answer">One of <see cref="PaymentAppAnswers"/>.</param>
/// <param name="Shares">The purchases it paid back, for <see cref="PaymentAppAnswers.PaidBack"/>.</param>
/// <param name="Rest">What the money left after the shares was: income or moved, or null when not said yet.</param>
public sealed record PaymentAppRepayment(
    string MessageId,
    string Payer,
    long Cents,
    string? Note,
    DateOnly ReceivedOn,
    string Answer = PaymentAppAnswers.Waiting,
    IReadOnlyList<RepaymentShare>? Shares = null,
    string? Rest = null)
{
    public long SharedCents => Shares?.Sum(share => share.Cents) ?? 0;

    /// <summary>What isn't a share of a purchase.</summary>
    public long LeftCents => Cents - SharedCents;

    /// <summary>Not answered, or paid back in part with the rest not said yet.</summary>
    public bool IsWaiting => Answer == PaymentAppAnswers.Waiting || (Answer == PaymentAppAnswers.PaidBack && Rest is null && LeftCents > 0);
}

/// <summary>
/// The answers to "What was it?", as they're kept (repayments.status and rest) and synced, and the words for them.
/// The phone keeps the same words.
/// </summary>
public static class PaymentAppAnswers
{
    public const string Waiting = "pending";

    /// <summary>Paid me back for what I bought. Each share comes off its purchase's spending, never past what it cost.</summary>
    public const string PaidBack = "repaid";

    /// <summary>Money I earned or was given. It counts as income.</summary>
    public const string Income = "income";

    /// <summary>Moved my own money. It isn't counted anywhere.</summary>
    public const string Moved = "moved";

    /// <summary>
    /// Paid back before answers were kept this way: an older PC added the money straight onto one purchase's repaid
    /// amount, and it stays there exactly as it was. It counts nowhere else, and it can't be taken back here, since
    /// the purchase's repaid amount already holds it; that's changed on the purchase.
    /// </summary>
    public const string Settled = "matched";

    public const string PaidBackChoice = "Paid me back for what I bought";
    public const string IncomeChoice = "Money I earned or was given";
    public const string MovedChoice = "Moved my own money";

    /// <summary>The question, the same on the PC, the phone and Discord.</summary>
    public static string Question(PaymentAppRepayment money)
    {
        var reason = money.Note is { Length: > 0 } note ? $" for {note}" : "";
        return $"{Briefing.Money(money.Cents)} came in from {money.Payer}{reason} on {Day(money.ReceivedOn)}. What was it?";
    }

    /// <summary>What a waiting payment asks: the question, or once some of it paid back purchases, what the rest was.</summary>
    public static string Ask(PaymentAppRepayment money) => money.SharedCents > 0 ? RestQuestion(money) : Question(money);

    /// <summary>Asked once some of it paid back purchases and the rest isn't said yet.</summary>
    public static string RestQuestion(PaymentAppRepayment money) =>
        $"{Briefing.Money(money.SharedCents)} of {money.Payer}'s {Briefing.Money(money.Cents)} paid back {Titles(money.Shares ?? [])}. {Briefing.Money(money.LeftCents)} is left. What was the rest?";

    /// <summary>An answered one in a line, such as "$20.00 from Alex Rivera, Dec 3: paid back Blue Plate".</summary>
    public static string Answered(PaymentAppRepayment money)
    {
        var said = money.Answer switch
        {
            PaidBack => $"paid back {Titles(money.Shares ?? [])}{RestWords(money)}",
            Income => "money earned or given",
            Settled => "paid back a purchase (kept on the purchase from before)",
            _ => "my own money moved",
        };
        return $"{Briefing.Money(money.Cents)} from {money.Payer}, {Day(money.ReceivedOn)}: {said}";
    }

    private static string RestWords(PaymentAppRepayment money) => money.LeftCents <= 0 ? "" : money.Rest switch
    {
        Income => $", and {Briefing.Money(money.LeftCents)} was money earned or given",
        Moved => $", and {Briefing.Money(money.LeftCents)} was my own money moved",
        _ => "",
    };

    /// <summary>The reply once shares are kept, and what happened to the rest.</summary>
    public static string PaidBackReply(PaymentAppRepayment money)
    {
        var reply = $"Marked {Briefing.Money(money.SharedCents)} from {money.Payer} repaid on {Titles(money.Shares ?? [])}";
        if (money.LeftCents <= 0)
        {
            return reply;
        }

        return money.Rest switch
        {
            Income => $"{reply}. The other {Briefing.Money(money.LeftCents)} counts as income",
            Moved => $"{reply}. The other {Briefing.Money(money.LeftCents)} won't count in your budget",
            _ => $"{reply}. {Briefing.Money(money.LeftCents)} is left. What was the rest?",
        };
    }

    public static string CountsAsIncome(PaymentAppRepayment money) => $"{Briefing.Money(money.Cents)} from {money.Payer} counts as income";

    public static string NotCounted(PaymentAppRepayment money) => $"{Briefing.Money(money.Cents)} from {money.Payer} won't count in your budget";

    public static string AskedAgain(PaymentAppRepayment money) => $"Asking again about {Briefing.Money(money.Cents)} from {money.Payer}";

    public const string AlreadyAnswered = "That payment is already answered";

    /// <summary>When an answer from before can't be taken back, since it's part of the purchase's repaid amount.</summary>
    public const string SettledBefore = "That one was kept on the purchase before answers could be changed. Change what's repaid on the purchase instead.";

    /// <summary>Whether an answer can be taken back and asked again.</summary>
    public static bool CanChange(PaymentAppRepayment money) => money.Answer != Settled;

    public const string NoneWaiting = "No payment is waiting for an answer";

    /// <summary>Said above the purchases to pick from, or when there are none.</summary>
    public const string PickPurchase = "Which purchases? Pick one or more.";

    public const string NoPurchaseFits = "No recent purchase has anything left to pay back. Use Record repayment on the purchase instead.";

    /// <summary>When the shares come to more than the payment.</summary>
    public static string TooMuch(PaymentAppRepayment money) => $"The shares come to more than {Briefing.Money(money.Cents)}. Make them add up to that or less.";

    /// <summary>When the rest isn't said but has to be, such as on the Budget page.</summary>
    public const string SayTheRest = "Some of it is left. Say what the rest was: money earned or given, or your own money moved.";

    /// <summary>
    /// A typed reply where some names found purchases and some didn't: what was kept, which weren't found, and when
    /// money is left, what it could be for and that the rest can be said instead.
    /// </summary>
    public static string PartlyFound(PaymentAppRepayment money, string notFound, string? candidates)
    {
        var kept = $"Marked {Briefing.Money(money.SharedCents)} from {money.Payer} repaid on {Titles(money.Shares ?? [])}. Couldn't find a recent {notFound} purchase";
        return money.LeftCents <= 0
            ? $"{kept}, and nothing is left of the payment for it."
            : $"{kept}, so {Briefing.Money(money.LeftCents)} is left. Pick a purchase or say what the rest was. {candidates}".TrimEnd();
    }

    /// <summary>"A", "A and B", "A, B and C", for names as they were typed.</summary>
    public static string Names(IReadOnlyList<string> names) => names.Count switch
    {
        0 => "",
        1 => names[0],
        _ => $"{string.Join(", ", names.Take(names.Count - 1))} and {names[^1]}",
    };

    /// <summary>"A", "A and B", "A, B and C".</summary>
    public static string Titles(IEnumerable<RepaymentShare> shares)
    {
        var names = shares.Select(share => share.Title is { } title ? MerchantName.Clean(title) : "a purchase").ToList();
        return names.Count switch
        {
            0 => "nothing",
            1 => names[0],
            _ => $"{string.Join(", ", names.Take(names.Count - 1))} and {names[^1]}",
        };
    }

    /// <summary>
    /// The usual split of a payment across picked purchases: each filled up to what's left on it, in the order picked,
    /// until the money runs out. A purchase the money doesn't reach gets nothing.
    /// </summary>
    public static IReadOnlyList<(long ItemId, long Cents)> Split(long cents, IEnumerable<(long ItemId, long LeftCents)> picked)
    {
        var shares = new List<(long, long)>();
        var left = cents;
        foreach (var (item, room) in picked)
        {
            var share = Math.Min(left, Math.Max(room, 0));
            if (share > 0)
            {
                shares.Add((item, share));
                left -= share;
            }
        }

        return shares;
    }

    private static string Day(DateOnly day) => day.ToString("MMM d", CultureInfo.InvariantCulture);
}
