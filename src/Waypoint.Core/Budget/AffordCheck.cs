using System.Globalization;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Budget;

/// <summary>Everything needed to work out a purchase. CheckingSeenOn is the last day the balance was known for sure, and Numbers the checking minimum and cushion target in use.</summary>
public sealed record AffordRequest(
    long PriceCents,
    DateOnly Today,
    BudgetAccount? Checking,
    DateOnly? CheckingSeenOn,
    IReadOnlyList<ScheduledItem> Schedule,
    IReadOnlyList<BudgetAccount> Cards,
    IReadOnlyList<PayDeposit>? Received = null,
    string? CardName = null,
    BudgetAccount? Cushion = null,
    long? SafeToSpendCents = null,
    SavingsGoalStatus? Goal = null,
    MoneyNumbers? Numbers = null);

/// <summary>
/// LowestCents is the low point from the day the purchase reaches checking to the end of the forecast, or null
/// without a checking balance. OffGoal is true when what's left after the savings goal's share would be under the
/// checking minimum.
/// </summary>
public sealed record AffordAnswer(long? LowestCents, DateOnly? Payday, bool UnderFloor, string Text, bool OffGoal = false);

/// <summary>
/// Answers yes or no in its first line, then shows what a purchase would do to checking. Assumptions come last,
/// after a blank line, so they can be shown smaller. It sticks to the user's own
/// balances, minimums, and the 30% card share, and never touches investing, debt, or credit decisions.
/// The price is always set against money: checking's lowest point from the day the purchase reaches it, which is
/// today, or the autopay that takes it for one on a card, through the whole forecast and not only up to payday.
/// </summary>
public static class AffordCheck
{
    private const int MaxAssumptions = 4;

    /// <summary>
    /// A checking balance older than this many days makes the answer rough. A bill that fell due is counted as
    /// still to come out for the same days (<see cref="DueNow"/>).
    /// </summary>
    public const int StaleDays = 3;

    public static AffordAnswer Check(AffordRequest request)
    {
        if (request.Checking is not { } checking)
        {
            return new AffordAnswer(null, null, false, "I don't have a checking balance yet. Type one, such as \"checking is at $400\", and I can work it out.");
        }

        var today = request.Today;
        var card = request.CardName is { } name
            ? BudgetAccount.Named(request.Cards, name).FirstOrDefault()
            : null;

        // The purchase as the forecast sees it: out of checking today, or on its card today, which its autopay then takes.
        var purchase = new ScheduledItem("This purchase", -request.PriceCents, [], Pattern: PayPattern.Once, Anchor: today, Account: card?.Name, Owed: new HashSet<DateOnly> { today });
        var reaches = card is null ? today : BudgetMath.AutopayFor(card, today, today) ?? today;
        var days = Math.Max(BudgetMath.ForecastDays, reaches.DayNumber - today.DayNumber);
        var end = today.AddDays(days);
        var expected = BudgetMath.Flows(today, days, request.Schedule, request.Cards, request.Received);
        var bought = BudgetMath.Flows(today, days, [.. request.Schedule, purchase], request.Cards, request.Received);
        var low = BudgetMath.Lowest(checking.BalanceCents, bought, reaches, end);
        var already = BudgetMath.Lowest(checking.BalanceCents, expected, reaches, end);
        var outlook = BudgetMath.UntilPayday(checking.BalanceCents, today, request.Schedule, request.Cards, request.Received);
        var beforePayday = outlook.LowestCents - request.PriceCents;
        var lowest = low.Cents;

        var numbers = request.Numbers ?? MoneyNumbers.Usual;
        var minimumCents = numbers.CheckingMinimumCents;
        var minimum = Briefing.Money(minimumCents);
        var overSafe = request.SafeToSpendCents is { } safe && request.PriceCents > safe;
        var safeLine = $"It's more than today's {Briefing.Money(Math.Max(request.SafeToSpendCents ?? 0, 0))} safe to spend.";
        var goalLine = request.Goal is { } goal ? GoalLine(goal, lowest, minimumCents, today) : null;
        var offGoal = request.Goal is { } pace && goalLine is not null
            && lowest >= minimumCents && lowest - pace.SetAsideCents < minimumCents;

        // The answer comes first, in one line, then a few short facts, then what it rests on.
        string verdict;
        var facts = new List<string> { card is null ? InCash(outlook, beforePayday, low, bought) : OnCard(card, today, reaches, low) };
        if (DueLine(expected, today) is { } due)
        {
            facts.Add(due);
        }

        if (card is not null && CardShare(card, request.PriceCents, today) is { } share)
        {
            facts.Add(share);
        }

        if (lowest < minimumCents)
        {
            if (already.Cents < minimumCents)
            {
                // Checking was heading under without it, so the purchase isn't what's blamed.
                verdict = already.On == today
                    ? $"No. Checking is already under your {minimum} checking minimum without it."
                    : $"No. Checking already dips to {Briefing.Money(already.Cents)} on {Short(already.On)}, under your {minimum} checking minimum, without it.";
            }
            else
            {
                var afterPayday = card is null && outlook.Payday is not null && lowest < beforePayday;
                var fits = afterPayday && beforePayday >= minimumCents ? "It fits before payday, but checking" : "Checking";
                var on = low.On > today && (card is not null || afterPayday) ? $" on {Short(low.On)}" : "";
                verdict = $"No, not comfortably. {fits} would go {Briefing.Money(minimumCents - lowest)} under your {minimum} checking minimum{on}.";
            }

            if (overSafe)
            {
                facts.Add(safeLine);
            }
        }
        else if (reaches > today && BudgetMath.Lowest(checking.BalanceCents, expected, today, reaches.AddDays(-1)) is var dip && dip.Cents < minimumCents)
        {
            verdict = dip.On == today
                ? $"Yes, but it's tight. Checking is already under your {minimum} checking minimum, before it comes out."
                : $"Yes, but it's tight. Checking already dips to {Briefing.Money(dip.Cents)} on {Short(dip.On)}, under your {minimum} checking minimum, before it comes out.";
        }
        else if (overSafe)
        {
            verdict = $"Yes, but it's tight. {safeLine}";
        }
        else if (offGoal)
        {
            verdict = "Yes, but it's tight. It leaves less than the savings goal needs.";
        }
        else
        {
            verdict = $"Yes. Checking stays above your {minimum} checking minimum.";
        }

        if (request.Cushion is { } cushion && numbers.CushionTargetCents > 0 && cushion.BalanceCents < numbers.CushionTargetCents)
        {
            facts.Add($"Your cushion is {Briefing.Money(numbers.CushionTargetCents - cushion.BalanceCents)} short of {Briefing.Money(numbers.CushionTargetCents)}.");
        }

        if (goalLine is not null)
        {
            facts.Add(goalLine);
        }

        // What it rests on runs to payday, or to the low point when that's later. With no payday it's the whole forecast.
        var through = outlook.Payday is { } payday ? (payday.Date > low.On ? payday.Date : low.On) : end;
        var details = $"{Assumptions(expected, through)} {Incomplete(request)}";
        var text = $"{verdict}\n{string.Join("\n", facts.Select(fact => $"• {fact}"))}\n\n{details}";
        return new AffordAnswer(lowest, outlook.Payday?.Date, lowest < minimumCents, text, offGoal);
    }

    /// <summary>
    /// What the savings goal's share does to the low point. Nothing is said without a date to pace it by, or once
    /// it's met, and the minimum line above already covers a purchase that's under the checking minimum by itself.
    /// </summary>
    private static string? GoalLine(SavingsGoalStatus goal, long lowest, long minimumCents, DateOnly today)
    {
        if (goal.IsMet || goal.SetAsideCents <= 0 || goal.Goal.By is not { } by)
        {
            return null;
        }

        var when = by <= today ? "now"
            : goal.NextPayday is { } payday ? $"before payday on {Short(payday)}"
            : "this month";
        var after = lowest - goal.SetAsideCents;
        var line = $"To stay on track for {Briefing.Money(goal.Goal.TargetCents)} saved by {Short(by)}, about {Briefing.Money(goal.SetAsideCents)} would go to savings {when}, leaving checking at about {Briefing.Money(after)}.";
        return lowest >= minimumCents && after < minimumCents
            ? $"{line} That's under your checking minimum, so buying it would push the savings goal back."
            : line;
    }

    /// <summary>Checking before payday, and the lower point after it when a bill takes the paycheck.</summary>
    private static string InCash(PaydayOutlook outlook, long beforePayday, (long Cents, DateOnly On) low, IReadOnlyList<CashFlow> flows)
    {
        if (outlook.Payday is not { } payday)
        {
            return $"If you buy it, checking would get as low as about {Briefing.Money(low.Cents)}. I don't have a paycheck in the next {BudgetMath.ForecastDays} days.";
        }

        var before = $"If you buy it, checking would be about {Briefing.Money(beforePayday)} before payday on {Short(payday.Date)}";
        return low.Cents < beforePayday
            ? $"{before}, then about {Briefing.Money(low.Cents)} on {Short(low.On)}{After(flows, low.On)}."
            : $"{before}.";
    }

    /// <summary>
    /// A card charge reaches checking at the autopay for the statement it lands on, and the low point is taken from
    /// then on. A card with no autopay day has no such day, so the price is counted as coming out of checking now.
    /// </summary>
    private static string OnCard(BudgetAccount card, DateOnly today, DateOnly reaches, (long Cents, DateOnly On) low)
    {
        if (card.AutopayDay is null)
        {
            var on = low.On == today ? "" : $" on {Short(low.On)}";
            return $"On {card.Name} I don't know when it's paid, so it's counted as coming out of checking now. Checking would get as low as about {Briefing.Money(low.Cents)}{on}. Set the card's autopay day under Set a card limit to count it on the right day.";
        }

        var statement = reaches == BudgetMath.AutopayFor(card, today, DateOnly.MinValue) ? "it" : "it lands on the next statement and";
        return $"On {card.Name} {statement} comes out with the {Short(reaches)} autopay, and checking would get as low as about {Briefing.Money(low.Cents)} on {Short(low.On)}.";
    }

    /// <summary>The biggest thing leaving checking on a day, to say what takes it to its low point.</summary>
    private static string After(IReadOnlyList<CashFlow> flows, DateOnly day) =>
        flows.Where(flow => flow.Date == day && flow.Cents < 0 && flow.DueOn is null).MinBy(flow => flow.Cents) is { } biggest ? $" after {biggest.Label}" : "";

    /// <summary>The bills and autopays that fell due and are counted as still to come out, said plainly.</summary>
    private static string? DueLine(IReadOnlyList<CashFlow> flows, DateOnly today)
    {
        var due = flows.Where(flow => flow.DueOn is not null).ToList();
        if (due.Count == 0)
        {
            return null;
        }

        var allToday = due.All(flow => flow.DueOn == today);
        var shown = due.Take(MaxAssumptions).Select(flow => allToday
            ? $"{flow.Label} {Briefing.Money(-flow.Cents)}"
            : $"{flow.Label} {Briefing.Money(-flow.Cents)} ({(flow.DueOn == today ? "today" : Short(flow.DueOn!.Value))})");
        var more = due.Count > MaxAssumptions ? $", and {due.Count - MaxAssumptions} more" : "";
        return $"{(allToday ? "Due today" : "Due")} and counted as still to come out: {string.Join(", ", shown)}{more}.";
    }

    /// <summary>
    /// What the charge does to the card's share of its limit by the statement close, since that balance is the one
    /// reported. Over 30%, it says what paying before the close takes to stay at 30%. Null without a limit.
    /// </summary>
    private static string? CardShare(BudgetAccount card, long priceCents, DateOnly today)
    {
        if (card.LimitCents is not { } limit || limit <= 0)
        {
            return null;
        }

        var after = card.BalanceCents + priceCents;
        var when = card.CloseDay is { } closeDay ? $" when it closes {Short(BudgetMath.NextMonthDay(today, closeDay))}" : "";
        var line = $"On {card.Name} that's {Percent(after, limit)}% of its limit{when}, up from {Percent(card.BalanceCents, limit)}%.";
        var pay = BudgetMath.PayDownTo(after, limit, 0.30m);
        return pay > 0
            ? $"{line} Paying {Briefing.Money(pay)} {(when.Length > 0 ? "before then" : "first")} keeps it at 30%."
            : line;
    }

    private static int Percent(long cents, long limit) => (int)Math.Round(cents * 100m / limit);

    /// <summary>What's expected after today, through a day. What fell due and is counted has its own line.</summary>
    private static string Assumptions(IReadOnlyList<CashFlow> expected, DateOnly through)
    {
        var flows = expected.Where(flow => flow.DueOn is null && flow.Date <= through).ToList();
        if (flows.Count == 0)
        {
            return "Nothing else is scheduled before then.";
        }

        var shown = flows.Take(MaxAssumptions).Select(flow => flow.Cents > 0
            ? $"{flow.Label} {Briefing.Money(flow.Cents)} expected {Short(flow.Date)}"
            : $"{flow.Label} {Briefing.Money(-flow.Cents)} on {Short(flow.Date)}");
        var more = flows.Count > MaxAssumptions ? $", and {flows.Count - MaxAssumptions} more" : "";
        return $"That assumes these happen: {string.Join(", ", shown)}{more}.";
    }

    private static string Incomplete(AffordRequest request) =>
        request.CheckingSeenOn is { } seen && request.Today.DayNumber - seen.DayNumber > StaleDays
            ? $"Checking was last confirmed {Short(seen)}, and I only know the bills and purchases that reached me, so treat this as rough."
            : "I only know the bills and purchases that reached me.";

    private static string Short(DateOnly date) => date.ToString("MMM d", CultureInfo.InvariantCulture);
}
