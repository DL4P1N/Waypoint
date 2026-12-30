using System.Globalization;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Budget;

public enum AccountKind
{
    Checking,
    Savings,
    Card,
    Cushion,
    Invested,
}

/// <summary>Whether a category is watched week by week or only over the whole month.</summary>
public enum BudgetPeriod
{
    Month,
    Week,
}

/// <summary>A spending category. MonthlyCents is null if it's tracked but has no cap. A weekly one gets its week cap from it.</summary>
public sealed record BudgetCategory(string Name, long? MonthlyCents, BudgetPeriod Period = BudgetPeriod.Month);

/// <summary>
/// A balance the user keeps up to date. Limit, close day, and autopay day are only for cards. SetAt is the moment a
/// balance was typed, when it was typed for that day, or for checking the time of the alert it came from, and null
/// for one from before it was kept. AutopayOwedOn is the day of a card's autopay that fell today or in the last few
/// days and that no bank has shown paid (<see cref="DueNow"/>), so the forecast still takes it out of checking. It's
/// worked out each time and never kept.
/// </summary>
public sealed record BudgetAccount(
    string Name,
    AccountKind Kind,
    long BalanceCents,
    DateOnly UpdatedOn,
    long? LimitCents = null,
    int? CloseDay = null,
    int? AutopayDay = null,
    long? AlertCents = null,
    DateTimeOffset? SetAt = null,
    DateOnly? AutopayOwedOn = null)
{
    /// <summary>
    /// The accounts a name could mean: the one it's the whole name of (case ignored), as a pick in a form always is,
    /// or else every one whose name holds it, as in "visa is at $200". So Savings is never Vacation Savings.
    /// </summary>
    public static IReadOnlyList<BudgetAccount> Named(IReadOnlyList<BudgetAccount> accounts, string name)
    {
        var wanted = name.Trim();
        return accounts.FirstOrDefault(account => string.Equals(account.Name.Trim(), wanted, StringComparison.OrdinalIgnoreCase)) is { } whole
            ? [whole]
            : accounts.Where(account => account.Name.Contains(wanted, StringComparison.OrdinalIgnoreCase)).ToList();
    }
}

/// <summary>
/// An account taken off the budget, as Undo needs it to put it back: the account as it was kept, where it stood in
/// the list, and what it took off a running savings goal's start (zero when it didn't count toward one).
/// </summary>
public sealed record RemovedAccount(BudgetAccount Account, int Position, long GoalStartCents);

/// <summary>
/// Every purchase of a merchant moved to a category, as Undo needs it to put them back: the merchant as it's shown,
/// the category they went to, the rule that taught it and the category that rule had before (null for a new rule),
/// and each purchase that changed with the category it had.
/// </summary>
public sealed record MerchantMove(string Merchant, string Category, string Rule, string? OldRuleCategory, IReadOnlyList<(long ItemId, string? Category)> Purchases);

/// <summary>How a scheduled item comes around. MonthDays covers both monthly and twice a month.</summary>
public enum PayPattern
{
    MonthDays,
    Weekly,
    Biweekly,
    Once,
}

/// <summary>
/// Money that moves on a schedule. Days are for MonthDays, and Anchor is any one date for Weekly and
/// Biweekly, or the date for Once. Paydays land earlier when the day is on a weekend or bank holiday.
/// Dates are exact ones from a pay calendar, or the days a repeating to-do comes on, which win over the pattern for
/// the span they cover.
/// A bill has a negative amount. Account is the card it's charged to, or null when it comes out of checking, which a
/// bill whose card was taken off the budget does.
/// Amounts are estimates for particular dates, such as a paycheck worked out from the shifts in its period,
/// and AmountCents covers every other date.
/// Sent are dates of a transfer already seen leaving checking ahead of time, which the forecast leaves out.
/// Owed are dates up to today when a bill fell due and no bank has shown it paid (<see cref="DueNow"/>), which the
/// forecast counts as still to come out today.
/// </summary>
public sealed record ScheduledItem(
    string Label,
    long AmountCents,
    int[] Days,
    bool EarlierOnWeekend = false,
    PayPattern Pattern = PayPattern.MonthDays,
    DateOnly? Anchor = null,
    long Id = 0,
    IReadOnlyList<DateOnly>? Dates = null,
    string? Account = null,
    IReadOnlyDictionary<DateOnly, long>? Amounts = null,
    IReadOnlySet<DateOnly>? Sent = null,
    IReadOnlySet<DateOnly>? Owed = null)
{
    public bool IsBill => AmountCents < 0;

    public long AmountOn(DateOnly day) => Amounts is not null && Amounts.TryGetValue(day, out var cents) ? cents : AmountCents;
}

/// <summary>
/// The main paycheck as the pay schedule form starts out. Pattern is the form's choice, or null when none fits.
/// HourlyRate is set when paychecks are estimated from shifts, and CalendarThrough when a pay calendar sets the dates.
/// </summary>
public sealed record PayScheduleForm(string? Pattern, int[] Days, DateOnly? Next, long Cents, decimal? HourlyRate, DateOnly? CalendarThrough);

/// <summary>An expected deposit that really arrived. DueOn is the date it was expected, as it lands.</summary>
public sealed record PayDeposit(string Label, DateOnly DueOn, DateOnly ReceivedOn, long Cents, bool Typed);

/// <summary>
/// One movement of money the forecast expects. Once is set for a one-off, which is never a payday. DueOn is the day
/// a bill or autopay counted today fell due: today, or a day or two back.
/// </summary>
public sealed record CashFlow(DateOnly Date, string Label, long Cents, bool IsCard = false, bool Once = false, DateOnly? DueOn = null);

/// <summary>
/// What happens between now and the next expected paycheck: the next income that repeats, since a one-off deposit is
/// money in on its day and nothing more. Payday is null if none is scheduled.
/// </summary>
public sealed record PaydayOutlook(CashFlow? Payday, long LowestCents, DateOnly LowestOn, IReadOnlyList<CashFlow> Bills);

/// <summary>One expense as it counts against the budget.</summary>
public sealed record SpendingRow(DateOnly Date, string Title, long AmountCents, string Category, bool OneOff, long ReimbursedCents, string Source = SpendingRow.TypedSource, TimeOnly? At = null, long Id = 0)
{
    public const string TypedSource = "Typed";

    /// <summary>Starts the capture text of a purchase read from a bank or card, followed by the account.</summary>
    public const string ImportedPrefix = "Imported: ";

    /// <summary>Where a purchase came from, in a short name, from the text of its capture.</summary>
    public static string SourceOf(string captureText)
    {
        if (!captureText.StartsWith(ImportedPrefix, StringComparison.Ordinal))
        {
            return TypedSource;
        }

        return BankProfiles.Current.ShortNameOf(captureText[ImportedPrefix.Length..]);
    }

    public long NetCents => AmountCents - ReimbursedCents;
}

/// <summary>A purchase that didn't come from typing. Key keeps it from counting twice.</summary>
/// <summary>
/// One purchase from an export. SuggestedCategories are the bank's category as names it might go by here, best first.
/// Only one that exists is used, since categories can be renamed.
/// </summary>
/// Restaurant is set when the bank files it as eating out (<see cref="RestaurantPurchases"/>).
/// Old is how its file's row read before, when that differs: a purchase kept under the key it had then is this one,
/// already counted.
public sealed record ImportedTransaction(
    DateOnly Date, string Description, long AmountCents, string? Key = null, IReadOnlyList<string>? SuggestedCategories = null, bool Restaurant = false,
    OldRead? Old = null);

/// <summary>A non-essential purchase waiting out its cooling-off time.</summary>
public sealed record WaitItem(string Description, long PriceCents, DateTime AddedAt, int Hours = BudgetMath.WaitHours, string? Reason = null, long Id = 0)
{
    /// <summary>Held to the limit, so a longer wait saved before there was one can't overflow the date.</summary>
    public DateTime ReadyAt => AddedAt.AddHours(Math.Min(Hours, BudgetMath.MaxWaitHours));

    /// <summary>
    /// The one parked purchase this imported row clearly is: a word from its name in the merchant, at about
    /// its price, soon after it was parked. Anything less sure, or two that fit, returns null.
    /// </summary>
    public static WaitItem? MatchImport(IReadOnlyList<WaitItem> waiting, ImportedTransaction row)
    {
        var matches = waiting.Where(item =>
            row.AmountCents >= item.PriceCents * 0.9m
            && row.AmountCents <= item.PriceCents * 1.15m
            && row.Date >= DateOnly.FromDateTime(item.AddedAt)
            && row.Date <= DateOnly.FromDateTime(item.AddedAt).AddDays(BudgetMath.WaitMatchDays)
            && SearchIndex.Words(item.Description).Any(word => row.Description.Contains(word, StringComparison.OrdinalIgnoreCase))).ToList();
        return matches.Count == 1 ? matches[0] : null;
    }
}

/// <summary>Money from something other than the main paycheck.</summary>
public sealed record OtherIncome(DateOnly Date, string Source, long AmountCents);

/// <summary>What an import did. Unreadable counts the rows that had no date or amount that could be read.</summary>
/// <param name="Questions">Payment app money that came in, now waiting on the Budget page to say what it was.</param>
public sealed record ImportResult(int Added, int Skipped, int WaitsResolved = 0, int Unreadable = 0, int Questions = 0);

public enum BudgetOpKind
{
    SetCap,
    SetBalance,
    SetLimit,
    Reimburse,
    Categorize,
    AddWait,
    ResolveWait,
    AddIncome,
    MarkOneOff,
    SetPeriod,
    RenameCategory,

    /// <summary>A new account with its balance, from the Budget page. Category is the account kind. Never sorted from typing.</summary>
    AddAccount,
}

/// <summary>A typed update to the budget.</summary>
public sealed record BudgetOp(BudgetOpKind Kind, string Name, long? AmountCents, string? Category, int? Hours = null, string? Reason = null);

public sealed record ForecastResult(long LowestCents, DateOnly LowestOn, long EndCents, DateOnly EndOn);

/// <summary>One category's month, with its purchases. The week cap is only there for weekly categories, in the current month.</summary>
public sealed record CategoryDetail(string Name, long? CapCents, long MonthCents, long? WeekCapCents, long? WeekCents, IReadOnlyList<SpendingRow> Rows, BudgetPeriod Period = BudgetPeriod.Month)
{
    public bool IsOver => (CapCents is { } cap && MonthCents > cap) || (WeekCapCents is { } weekCap && WeekCents > weekCap);
}

/// <summary>One line of a report. Note is how a flagged row reads in a short list of what's worth a look: what it is and what would help.</summary>
public sealed record ReportRow(string Label, string Value, bool Flagged = false, string? Note = null);

public sealed record ReportSection(string Title, IReadOnlyList<ReportRow> Rows);

public static class BudgetMath
{
    public const string DefaultCategory = "Buffer";

    /// <summary>Stored for a purchase left uncategorized on purpose, such as eating out with no category for it. Never a category itself.</summary>
    public const string Uncategorized = "";

    /// <summary>What an uncategorized purchase is listed under.</summary>
    public const string UncategorizedLabel = "Uncategorized";
    public const int WaitHours = 48;

    /// <summary>A year. No wait is longer.</summary>
    public const int MaxWaitHours = 8760;
    public const string WaitTooLong = "It can wait up to 8760 hours, which is a year.";
    public const int WaitMatchDays = 30;
    public const int PayMatchDays = 3;

    public const int TypedPayRatio = 2;

    /// <summary>A real deposit as small as this share of a typed paycheck, a quarter, is still that paycheck.</summary>
    public const int TypedPayFloor = 4;

    /// <summary>
    /// A deposit near a payday that isn't close to the amount expected still counts as that paycheck from half of
    /// it to double it. Less than half could be a refund, and more than double isn't a paycheck that came in short or long.
    /// </summary>
    public const int PlausiblePayRatio = 2;
    public const int ForecastDays = 35;
    public const decimal PayMatchShare = 0.2m;
    public const decimal FreelanceTaxShare = 0.25m;

    private const int LongestMove = 4;
    private const int LookAheadDays = 400;

    /// <summary>
    /// What a typed paycheck's checking row is called: the label, and the moment it was typed as local wall time when
    /// that's known. The moment is what lets it count on the day checking's balance was set.
    /// </summary>
    public static string TypedPay(string label, DateTime? at) =>
        at is { } moment ? $"{label} (typed {moment.ToString("yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture)})" : $"{label} (typed)";

    /// <summary>When a typed paycheck's row says it was typed, or null when it doesn't say.</summary>
    public static DateTime? TypedPayAt(string description) =>
        description.EndsWith(')') && description.LastIndexOf("(typed ", StringComparison.Ordinal) is >= 0 and var start
            && DateTime.TryParseExact(description[(start + 7)..^1], "yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture, DateTimeStyles.None, out var at)
            ? at
            : null;

    /// <summary>
    /// A monthly cap as a weekly one (twelve months over 52 weeks), rounded up to a whole dollar. Worked out in whole
    /// cents, so a cap whose week is already a whole dollar, such as $286.00 a month, stays there ($66.00).
    /// </summary>
    public static long WeeklyCap(long monthlyCents) => (long)Math.Ceiling(monthlyCents * 12 / 5200m) * 100;

    public static DateOnly WeekStart(DateOnly day) => day.AddDays(-(((int)day.DayOfWeek + 6) % 7));

    /// <summary>The next date this day of the month comes around, today included.</summary>
    public static DateOnly NextMonthDay(DateOnly today, int day)
    {
        var date = OnDay(today.Year, today.Month, day);
        if (date < today)
        {
            var next = today.AddMonths(1);
            date = OnDay(next.Year, next.Month, day);
        }

        return date;
    }

    /// <summary>What to pay so the balance lands at this share of the limit. Zero if it's already there.</summary>
    public static long PayDownTo(long balanceCents, long limitCents, decimal share) =>
        Math.Max(balanceCents - (long)(limitCents * share), 0);

    /// <summary>The next date a scheduled item lands, today included, skipping any that already arrived. Null if it's done.</summary>
    public static DateOnly? NextOccurrence(ScheduledItem item, DateOnly today, IReadOnlyList<PayDeposit>? received = null)
    {
        for (var day = today; day <= today.AddDays(LookAheadDays); day = day.AddDays(1))
        {
            if (Falls(item, day) && !Arrived(item, day, received))
            {
                return day;
            }
        }

        return null;
    }

    /// <summary>
    /// What's still to come out today, then what's expected after today, in date order. Anything already received is
    /// left out, so it can't count twice. A bill that fell due and that no bank has shown paid (<see cref="ScheduledItem.Owed"/>)
    /// comes out today, and so does a card's autopay in the same state (<see cref="BudgetAccount.AutopayOwedOn"/>).
    /// A bill charged to a card doesn't touch checking itself. It's added to the autopay for the statement it lands
    /// on: the first autopay still to come also takes what the card owes now, and each one after it takes the bills
    /// charged since. A card with no autopay day has no day its bills reach checking, so each counts against checking
    /// the day it's due, rather than being left out of every forecast.
    /// </summary>
    public static IReadOnlyList<CashFlow> Flows(DateOnly today, int days, IReadOnlyList<ScheduledItem> items, IReadOnlyList<BudgetAccount> cards, IReadOnlyList<PayDeposit>? received = null)
    {
        var flows = new List<CashFlow>();
        var last = today.AddDays(days);

        // Each card's autopays from the first still to come, with what's charged to each. The card's own balance goes
        // with the first, and a credit left over (the bank owes money) carries to the next.
        var autopays = cards.Where(card => card.AutopayDay is not null).Select(card =>
        {
            var dates = new List<DateOnly> { card.AutopayOwedOn ?? NextMonthDay(today.AddDays(1), card.AutopayDay!.Value) };
            while (dates[^1] <= last)
            {
                dates.Add(NextMonthDay(dates[^1].AddDays(1), card.AutopayDay!.Value));
            }

            return (Card: card, Dates: dates, Charged: new long[dates.Count]);
        }).ToList();

        void Charge(BudgetAccount card, DateOnly day, long cents)
        {
            var (_, dates, charged) = autopays.First(autopay => ReferenceEquals(autopay.Card, card));
            if (dates.FindIndex(date => StatementCutoff(card, date) >= day) is >= 0 and var index)
            {
                charged[index] += cents;
            }
        }

        foreach (var item in items.Where(item => item.Owed is { Count: > 0 }))
        {
            foreach (var due in item.Owed!.Order())
            {
                if (ChargedTo(item, cards) is not { AutopayDay: not null } card)
                {
                    flows.Add(new CashFlow(today, item.Label, item.AmountOn(due), Once: item.Pattern == PayPattern.Once, DueOn: due));
                }
                else
                {
                    Charge(card, due, -item.AmountOn(due));
                }
            }
        }

        var carried = autopays.Select(autopay => autopay.Card.BalanceCents).ToArray();
        void Pay(int index, int number, DateOnly day, DateOnly? due = null)
        {
            // A card the bank owes money on (a refund left a credit) has nothing to take, and never pays checking.
            var (card, _, charged) = autopays[index];
            var owed = carried[index] + charged[number];
            if (owed > 0)
            {
                flows.Add(new CashFlow(day, $"{card.Name} autopay", -owed, true, DueOn: due));
            }

            carried[index] = Math.Min(owed, 0);
        }

        for (var index = 0; index < autopays.Count; index++)
        {
            if (autopays[index].Card.AutopayOwedOn is { } due)
            {
                Pay(index, 0, today, due);
            }
        }

        for (var offset = 1; offset <= days; offset++)
        {
            var day = today.AddDays(offset);
            foreach (var item in items.Where(item => Falls(item, day) && !Arrived(item, day, received)))
            {
                if (ChargedTo(item, cards) is not { AutopayDay: not null } card)
                {
                    flows.Add(new CashFlow(day, item.Label, item.AmountOn(day), Once: item.Pattern == PayPattern.Once));
                }
                else
                {
                    Charge(card, day, -item.AmountOn(day));
                }
            }

            for (var index = 0; index < autopays.Count; index++)
            {
                if (autopays[index].Dates.IndexOf(day) is >= 0 and var number)
                {
                    Pay(index, number, day);
                }
            }
        }

        return flows;
    }

    /// <summary>The card a bill is charged to, or null when it comes out of checking or its card is gone.</summary>
    private static BudgetAccount? ChargedTo(ScheduledItem item, IReadOnlyList<BudgetAccount> cards) =>
        item.Account is { } name ? cards.FirstOrDefault(card => card.Name.Equals(name, StringComparison.OrdinalIgnoreCase)) : null;

    /// <summary>
    /// The last day a charge still makes a card's autopay: the statement close before it, or the day before the
    /// autopay when the close day isn't known.
    /// </summary>
    private static DateOnly StatementCutoff(BudgetAccount card, DateOnly autopay)
    {
        if (card.CloseDay is not { } closeDay)
        {
            return autopay.AddDays(-1);
        }

        var close = OnDay(autopay.Year, autopay.Month, closeDay);
        if (close >= autopay)
        {
            var before = autopay.AddMonths(-1);
            close = OnDay(before.Year, before.Month, closeDay);
        }

        return close;
    }

    /// <summary>
    /// The autopay that takes a charge made on a day: the first one still to come whose statement the day lands on.
    /// Null for a card with no autopay day.
    /// </summary>
    public static DateOnly? AutopayFor(BudgetAccount card, DateOnly today, DateOnly day)
    {
        if (card.AutopayDay is not { } autopayDay)
        {
            return null;
        }

        var autopay = card.AutopayOwedOn ?? NextMonthDay(today.AddDays(1), autopayDay);
        while (StatementCutoff(card, autopay) < day)
        {
            autopay = NextMonthDay(autopay.AddDays(1), autopayDay);
        }

        return autopay;
    }

    /// <summary>
    /// The lowest a balance gets from one day through another, and when, given what moves it. Each day counts as it
    /// ends, and the first of equal lows is the one named. With nothing moving in that time it's the balance on the first day.
    /// </summary>
    public static (long Cents, DateOnly On) Lowest(long startCents, IReadOnlyList<CashFlow> flows, DateOnly from, DateOnly through)
    {
        var balance = startCents + flows.Where(flow => flow.Date <= from).Sum(flow => flow.Cents);
        var lowest = (Cents: balance, On: from);
        foreach (var day in flows.Where(flow => flow.Date > from && flow.Date <= through).GroupBy(flow => flow.Date).OrderBy(day => day.Key))
        {
            balance += day.Sum(flow => flow.Cents);
            if (balance < lowest.Cents)
            {
                lowest = (balance, day.Key);
            }
        }

        return lowest;
    }

    public static ForecastResult Forecast(long startCents, DateOnly today, int days, IReadOnlyList<ScheduledItem> items, IReadOnlyList<BudgetAccount> cards, IReadOnlyList<PayDeposit>? received = null)
    {
        var flows = Flows(today, days, items, cards, received);
        var end = today.AddDays(days);
        var (lowest, lowestOn) = Lowest(startCents, flows, today, end);
        return new ForecastResult(lowest, lowestOn, startCents + flows.Sum(flow => flow.Cents), end);
    }

    /// <summary>
    /// The lowest the balance gets on a day still to come, and when. Today isn't counted, so a balance that only
    /// rises shows the dip that's actually ahead rather than repeating today's number. What's still to come out today
    /// is taken off first. Null with nothing ahead.
    /// </summary>
    public static (long Cents, DateOnly On)? LowestAhead(long startCents, DateOnly today, int days, IReadOnlyList<ScheduledItem> items, IReadOnlyList<BudgetAccount> cards, IReadOnlyList<PayDeposit>? received = null)
    {
        var flows = Flows(today, days, items, cards, received);
        return flows.FirstOrDefault(flow => flow.Date > today) is { } first ? Lowest(startCents, flows, first.Date, today.AddDays(days)) : null;
    }

    /// <summary>
    /// The bills and low point before the next expected paycheck lands. A one-off deposit before it counts as money in
    /// on its day, and isn't the payday.
    /// </summary>
    public static PaydayOutlook UntilPayday(long startCents, DateOnly today, IReadOnlyList<ScheduledItem> items, IReadOnlyList<BudgetAccount> cards, IReadOnlyList<PayDeposit>? received = null)
    {
        var flows = Flows(today, ForecastDays, items, cards, received);
        var payday = flows.FirstOrDefault(flow => flow.Cents > 0 && !flow.IsCard && !flow.Once);
        var before = flows.Where(flow => payday is null || flow.Date < payday.Date).ToList();
        var (lowest, lowestOn) = Lowest(startCents, before, today, today.AddDays(ForecastDays));
        return new PaydayOutlook(payday, lowest, lowestOn, before.Where(flow => flow.Cents < 0).ToList());
    }

    /// <summary>
    /// The expected date a real deposit belongs to, nearest first. Null if it's too far off in date or amount. The
    /// amount may be near the estimate for that payday or the flat amount, since either could be the closer guess.
    /// </summary>
    public static DateOnly? ExpectedNear(ScheduledItem item, DateOnly date, long? cents) =>
        Enumerable.Range(-PayMatchDays, (PayMatchDays * 2) + 1)
            .OrderBy(Math.Abs)
            .Select(offset => date.AddDays(offset))
            .Where(day => Falls(item, day))
            .Where(day => cents is not { } amount || Near(amount, item.AmountCents) || Near(amount, item.AmountOn(day)))
            .Cast<DateOnly?>()
            .FirstOrDefault();

    private static bool Near(long amount, long expected) => Math.Abs(amount - expected) <= expected * PayMatchShare;

    /// <summary>Whether an amount is close to what a payday was expected to bring: its estimate, or the flat amount.</summary>
    public static bool NearPay(ScheduledItem item, DateOnly day, long cents) => Near(cents, item.AmountCents) || Near(cents, item.AmountOn(day));

    /// <summary>
    /// The expected date a real deposit is plausibly the pay of, when its amount isn't close (<see cref="ExpectedNear"/>):
    /// the nearest payday in the same days that it's at least half of and no more than double
    /// (<see cref="PlausiblePayRatio"/>). A paycheck that lands early and short is still that paycheck, and counting
    /// it as one keeps the forecast from adding the expected one on top. Erring this way can leave a paycheck out
    /// for a few days, when some other deposit of that size came first. It never adds money that isn't there.
    /// </summary>
    public static DateOnly? ExpectedAbout(ScheduledItem item, DateOnly date, long cents) =>
        Enumerable.Range(-PayMatchDays, (PayMatchDays * 2) + 1)
            .OrderBy(Math.Abs)
            .Select(offset => date.AddDays(offset))
            .Where(day => Falls(item, day))
            .Where(day => About(cents, item.AmountCents) || About(cents, item.AmountOn(day)))
            .Cast<DateOnly?>()
            .FirstOrDefault();

    private static bool About(long amount, long expected) => amount * PlausiblePayRatio >= expected && amount <= expected * PlausiblePayRatio;

    /// <summary>
    /// The days a repeating to-do with an amount comes on, for the forecast: the day it's due now, then each repeat by
    /// its own rule, through the days the forecast looks ahead. The repeats count on from the usual date when the
    /// to-do was moved, as checking it off does. One that's overdue has its due day and then the repeats from today
    /// on: the ones missed in between don't pile up, as they don't on To do.
    /// </summary>
    public static IReadOnlyList<DateOnly> RepeatDates(Recurrence recurs, DateOnly due, DateOnly? usual, DateOnly today)
    {
        var dates = new List<DateOnly> { due };
        var last = today.AddDays(LookAheadDays);
        var yesterday = today.AddDays(-1);
        for (var next = recurs.Next(usual ?? due, due > yesterday ? due : yesterday); next <= last; next = recurs.Next(next, next))
        {
            dates.Add(next);
        }

        return dates;
    }

    public static bool Falls(ScheduledItem item, DateOnly day)
    {
        if (item.Dates is { Count: > 0 } dates && day >= dates[0] && day <= dates[^1])
        {
            return dates.Contains(day);
        }

        switch (item.Pattern)
        {
            case PayPattern.Once:
                return item.Anchor == day;
            case PayPattern.Weekly:
            case PayPattern.Biweekly:
                var cycle = item.Pattern == PayPattern.Weekly ? 7 : 14;
                return item.Anchor is { } anchor && Enumerable.Range(0, LongestMove + 1)
                    .Select(offset => day.AddDays(offset))
                    .Any(date => ((date.DayNumber - anchor.DayNumber) % cycle + cycle) % cycle == 0 && Moved(date, item) == day
                        // A bill starts on the date it was given as next due. A payday is counted back from its anchor too.
                        && (!item.IsBill || date >= anchor));
            default:
                var next = day.AddMonths(1);
                return item.Days.Any(target => Moved(OnDay(day.Year, day.Month, target), item) == day || Moved(OnDay(next.Year, next.Month, target), item) == day);
        }
    }

    /// <summary>
    /// The day a payday is set for, before it moved earlier for a weekend or a bank holiday: the 15th for one paid on
    /// Friday the 13th. A day from a pay calendar, and one that didn't move, is itself.
    /// </summary>
    public static DateOnly SetFor(ScheduledItem item, DateOnly payday)
    {
        if (!item.EarlierOnWeekend || (item.Dates is { Count: > 0 } dates && payday >= dates[0] && payday <= dates[^1]))
        {
            return payday;
        }

        switch (item.Pattern)
        {
            case PayPattern.Once:
                return payday;
            case PayPattern.Weekly:
            case PayPattern.Biweekly:
                var cycle = item.Pattern == PayPattern.Weekly ? 7 : 14;
                return item.Anchor is { } anchor
                    ? Enumerable.Range(0, LongestMove + 1)
                        .Select(offset => payday.AddDays(offset))
                        .Where(date => ((date.DayNumber - anchor.DayNumber) % cycle + cycle) % cycle == 0 && Moved(date, item) == payday)
                        .DefaultIfEmpty(payday)
                        .First()
                    : payday;
            default:
                var next = payday.AddMonths(1);
                return item.Days
                    .SelectMany(target => new[] { OnDay(payday.Year, payday.Month, target), OnDay(next.Year, next.Month, target) })
                    .Where(date => Moved(date, item) == payday)
                    .DefaultIfEmpty(payday)
                    .Min();
        }
    }

    /// <summary>
    /// Whether money expected on a day already came, or a transfer due that day was already seen leaving checking.
    /// Only income arrives: a bill that shares its name, such as Rent, is still to pay.
    /// </summary>
    private static bool Arrived(ScheduledItem item, DateOnly day, IReadOnlyList<PayDeposit>? received) =>
        item.Sent?.Contains(day) == true
        || (item.AmountCents > 0 && received?.Any(deposit => deposit.Label == item.Label && (deposit.DueOn == day || CalendarMoved(item, deposit, day))) == true);

    /// <summary>A deposit matched before a calendar came in may sit a few days off the calendar's date for it.</summary>
    private static bool CalendarMoved(ScheduledItem item, PayDeposit deposit, DateOnly day) =>
        item.Dates is { Count: > 0 } dates && !dates.Contains(deposit.DueOn) && Math.Abs(deposit.DueOn.DayNumber - day.DayNumber) <= PayMatchDays;

    private static DateOnly Moved(DateOnly date, ScheduledItem item)
    {
        if (!item.EarlierOnWeekend)
        {
            return date;
        }

        while (date.DayOfWeek is DayOfWeek.Saturday or DayOfWeek.Sunday || BankHolidays.IsHoliday(date))
        {
            date = date.AddDays(-1);
        }

        return date;
    }

    internal static DateOnly OnDay(int year, int month, int day) =>
        new(year, month, Math.Min(day, DateTime.DaysInMonth(year, month)));
}

public static class BudgetReport
{
    /// <summary>
    /// Each account as it stands, for the chat and for its reply after checking email. Pass accounts brought up to
    /// date, so a card already counts the purchases emailed since its balance was confirmed.
    /// </summary>
    public static IReadOnlyList<string> BalanceLines(IReadOnlyList<BudgetAccount> accounts) =>
        accounts.Select(account => account.Kind switch
        {
            AccountKind.Card => $"{account.Name}: {Briefing.Money(account.BalanceCents)} owed"
                + (account.LimitCents is > 0 and var limit ? $" of {Briefing.Money(limit)}" : "")
                + $", confirmed {Short(account.UpdatedOn)} plus purchases since",
            _ => $"{account.Name}: {Briefing.Money(account.BalanceCents)} as of {Short(account.UpdatedOn)}",
        }).ToList();

    public static IReadOnlyList<ReportSection> Build(
        DateOnly today,
        IReadOnlyList<BudgetCategory> categories,
        IReadOnlyList<SpendingRow> monthSpending,
        IReadOnlyList<BudgetAccount> accounts,
        IReadOnlyList<ScheduledItem> schedule,
        IReadOnlyList<PayDeposit>? received = null,
        MoneyNumbers? numbers = null)
    {
        numbers ??= MoneyNumbers.Usual;
        var minimumCents = numbers.CheckingMinimumCents;
        var sections = new List<ReportSection>();
        var counted = monthSpending.Where(row => !row.OneOff).ToList();
        var weekStart = BudgetMath.WeekStart(today);
        var monthStart = new DateOnly(today.Year, today.Month, 1);

        sections.Add(new ReportSection("THIS WEEK", categories.Where(category => category.Period == BudgetPeriod.Week).Select(category =>
        {
            var spent = counted.Where(row => row.Category == category.Name && row.Date >= weekStart).Sum(row => row.NetCents);
            return CapRow(category, spent, category.MonthlyCents is { } monthly ? BudgetMath.WeeklyCap(monthly) : null);
        }).ToList()));

        sections.Add(new ReportSection("THIS MONTH", categories.Where(category => category.Period == BudgetPeriod.Month).Select(category =>
            CapRow(category, counted.Where(row => row.Category == category.Name && row.Date >= monthStart).Sum(row => row.NetCents), category.MonthlyCents)).ToList()));

        var cards = accounts.Where(account => account.Kind == AccountKind.Card).ToList();
        if (cards.Count > 0)
        {
            sections.Add(new ReportSection("CARDS", cards.SelectMany(card => CardRows(card, today)).Concat(AllCards(cards)).ToList()));
        }

        if (accounts.FirstOrDefault(account => account.Kind == AccountKind.Checking) is { } checking)
        {
            var forecast = BudgetMath.Forecast(checking.BalanceCents, today, BudgetMath.ForecastDays, schedule, cards, received);
            var ahead = BudgetMath.LowestAhead(checking.BalanceCents, today, BudgetMath.ForecastDays, schedule, cards, received);

            // What fell due and no bank has shown paid is still to come out, so the page says where that leaves checking.
            var due = BudgetMath.Flows(today, 0, schedule, cards, received);
            var afterDue = checking.BalanceCents + due.Sum(flow => flow.Cents);
            var dueWhen = due.All(flow => flow.DueOn == today) ? "what's due today" : "what's due by today";
            sections.Add(new ReportSection("CHECKING", [
                new ReportRow($"{checking.Name} (as of {Short(checking.UpdatedOn)})", Briefing.Money(checking.BalanceCents), checking.BalanceCents < minimumCents,
                    $"{checking.Name} is at {Briefing.Money(checking.BalanceCents)}, under your {Briefing.Money(minimumCents)} checking minimum."),
                .. due.Count > 0
                    ? [new ReportRow($"After {dueWhen}", Briefing.Money(afterDue), checking.BalanceCents >= minimumCents && afterDue < minimumCents,
                        $"Checking drops to {Briefing.Money(afterDue)} after {dueWhen}, under your {Briefing.Money(minimumCents)} checking minimum.")]
                    : Array.Empty<ReportRow>(),
                ahead is { } low
                    ? new ReportRow($"Lowest ahead, {Short(low.On)}", Briefing.Money(low.Cents), low.Cents < minimumCents,
                        $"Checking dips to {Briefing.Money(low.Cents)} on {Short(low.On)}, under your {Briefing.Money(minimumCents)} checking minimum.")
                    : new ReportRow("Lowest ahead", "Nothing scheduled"),
                new ReportRow($"Projected {Short(forecast.EndOn)}", Briefing.Money(forecast.EndCents)),
            ]));

            // A one-off deposit is no payday, so with no income that repeats there's nothing to count the days until.
            if (schedule.Any(item => item.AmountCents > 0 && item.Pattern != PayPattern.Once))
            {
                sections.Add(UntilPayday(BudgetMath.UntilPayday(checking.BalanceCents, today, schedule, cards, received), received, today));
            }
        }

        if (accounts.FirstOrDefault(account => account.Kind == AccountKind.Cushion) is { } cushion)
        {
            var short_ = numbers.CushionTargetCents - cushion.BalanceCents;
            var over = cushion.BalanceCents - numbers.CushionTopCents;
            var target = Briefing.Money(numbers.CushionTargetCents);
            var top = Briefing.Money(numbers.CushionTopCents);
            var rows = new List<ReportRow>
            {
                new($"{cushion.Name} (as of {Short(cushion.UpdatedOn)})", Briefing.Money(cushion.BalanceCents), numbers.CushionTargetCents > 0 && short_ > 0,
                    $"Cushion is {Briefing.Money(short_)} short of {target}."),
            };

            // A target of $0 is no target, so there's nothing to reach and nothing past it.
            if (numbers.CushionTargetCents > 0)
            {
                rows.Add(new($"{target} cushion goal", short_ > 0 ? $"{Briefing.Money(short_)} to go" : "Met"));
                if (over > 0)
                {
                    rows.Add(new ReportRow($"Past {top}, ready to invest", Briefing.Money(over), true,
                        $"Cushion has {Briefing.Money(over)} more than {top}, ready to invest when you're ready."));
                }
            }

            sections.Add(new ReportSection("CUSHION", rows));
        }

        var assets = accounts.Where(account => account.Kind != AccountKind.Card).Sum(account => account.BalanceCents);
        var owed = cards.Sum(card => card.BalanceCents);
        // With no accounts yet, net worth is only a row of zeros, so it waits until there's a balance.
        if (accounts.Count == 0)
        {
            return sections;
        }

        sections.Add(new ReportSection("NET WORTH", [
            new ReportRow("Assets", Briefing.Money(assets)),
            new ReportRow("Owed", Briefing.Money(owed)),
            new ReportRow("Net worth", Briefing.Money(assets - owed)),
        ]));

        return sections;
    }

    /// <summary>
    /// Estimates are labeled as expected, and only a real deposit reads as confirmed. A bill that fell due and is
    /// counted as still to come out says so in place of its date.
    /// </summary>
    private static ReportSection UntilPayday(PaydayOutlook outlook, IReadOnlyList<PayDeposit>? received, DateOnly today)
    {
        var rows = new List<ReportRow>();
        if (outlook.Payday is { } payday)
        {
            rows.Add(new ReportRow($"{payday.Label}, expected {Short(payday.Date)}", Briefing.Money(payday.Cents)));
            rows.Add(new ReportRow($"Lowest before then, {Short(outlook.LowestOn)}", Briefing.Money(outlook.LowestCents)));
        }

        rows.AddRange(outlook.Bills.Select(bill => new ReportRow($"{bill.Label}, {(bill.DueOn is { } due ? Due(due, today) : Short(bill.Date))}", Briefing.Money(bill.Cents))));

        if (received?.MaxBy(deposit => deposit.ReceivedOn) is { } last)
        {
            rows.Add(new ReportRow($"Last {last.Label.ToLowerInvariant()}, {(last.Typed ? "typed" : "confirmed")} {Short(last.ReceivedOn)}", Briefing.Money(last.Cents)));
        }

        return new ReportSection("UNTIL PAYDAY", rows);
    }

    /// <summary>How a bill counted as still to come out reads in place of its date: "due today", or "due Dec 27".</summary>
    private static string Due(DateOnly due, DateOnly today) => due == today ? "due today" : $"due {Short(due)}";

    /// <summary>
    /// One row per category for a month, in budget order. Anything filed under a category that's
    /// since been removed still shows, so no spending goes missing.
    /// </summary>
    public static IReadOnlyList<CategoryDetail> Categories(
        DateOnly month, DateOnly today, IReadOnlyList<BudgetCategory> categories, IReadOnlyList<SpendingRow> spending)
    {
        var last = month.AddMonths(1).AddDays(-1);
        var isCurrent = today >= month && today <= last;
        var weekStart = BudgetMath.WeekStart(today);
        var names = categories.Select(category => category.Name)
            .Concat(spending.Select(row => row.Category))
            .Distinct(StringComparer.OrdinalIgnoreCase);

        return names.Select(name =>
        {
            var category = categories.FirstOrDefault(category => category.Name.Equals(name, StringComparison.OrdinalIgnoreCase));
            var cap = category?.MonthlyCents;
            var period = category?.Period ?? BudgetPeriod.Month;
            var rows = spending.Where(row => row.Category.Equals(name, StringComparison.OrdinalIgnoreCase)).ToList();
            var monthRows = rows.Where(row => row.Date >= month && row.Date <= last).ToList();
            var week = rows.Where(row => !row.OneOff && row.Date >= weekStart && row.Date <= today).Sum(row => row.NetCents);

            return new CategoryDetail(
                name,
                cap,
                monthRows.Where(row => !row.OneOff).Sum(row => row.NetCents),
                isCurrent && period == BudgetPeriod.Week && cap is { } monthly ? BudgetMath.WeeklyCap(monthly) : null,
                isCurrent ? week : null,
                monthRows,
                period);
        }).ToList();
    }

    /// <summary>What's left this week across the weekly categories. One with no weekly cap adds nothing, even when a refund puts its week below zero.</summary>
    public static long LeftThisWeek(IReadOnlyList<CategoryDetail> details) =>
        details.Sum(detail => detail.WeekCapCents is { } cap ? Math.Max(cap - (detail.WeekCents ?? 0), 0) : 0);

    /// <summary>What's left this month across the monthly categories with a cap, which weekly ones never add to.</summary>
    public static long LeftThisMonth(IReadOnlyList<CategoryDetail> details) =>
        details.Sum(detail => detail.Period == BudgetPeriod.Month && detail.CapCents is { } cap ? Math.Max(cap - detail.MonthCents, 0) : 0);

    /// <summary>Where the money went this month, biggest first.</summary>
    public static ReportSection TopMerchants(IReadOnlyList<CategoryDetail> details)
    {
        const int shown = 6;
        var rows = details
            .SelectMany(detail => detail.Rows)
            .Where(row => !row.OneOff)
            .GroupBy(row => MerchantName.Clean(row.Title), StringComparer.OrdinalIgnoreCase)
            .Select(group => (Name: group.Key, Cents: group.Sum(row => row.NetCents), Count: group.Count()))
            .Where(merchant => merchant.Cents > 0)
            .OrderByDescending(merchant => merchant.Cents)
            .Take(shown)
            .Select(merchant => new ReportRow(merchant.Count > 1 ? $"{merchant.Name} ({merchant.Count})" : merchant.Name, Briefing.Money(merchant.Cents)))
            .ToList();

        return new ReportSection("TOP MERCHANTS", rows);
    }

    /// <summary>
    /// The wait list, what's coming up, and any set-aside for other income. A transfer coming up says whether the last
    /// one was seen happening. A bill that fell due and is counted as still to come out says it's due, and one due
    /// today that a bank has shown paid gives way to its next date.
    /// </summary>
    public static IReadOnlyList<ReportSection> Extras(DateTime now, IReadOnlyList<WaitItem> waiting, IReadOnlyList<ScheduledItem> schedule, IReadOnlyList<OtherIncome> income, IReadOnlyList<PayDeposit>? received = null, IReadOnlyList<TransferStatus>? transfers = null)
    {
        var sections = new List<ReportSection>();
        var today = DateOnly.FromDateTime(now);

        if (waiting.Count > 0)
        {
            sections.Add(new ReportSection("WAIT LIST", waiting.Select(item => item.ReadyAt <= now
                ? new ReportRow($"{item.Description} is ready to decide on", Briefing.Money(item.PriceCents), true,
                    $"{item.Description} ({Briefing.Money(item.PriceCents)}): your wait is over. Bought it, or let it go? Waiting purchases has both.")
                : new ReportRow(item.Description, $"{Briefing.Money(item.PriceCents)}, ready {item.ReadyAt.ToString("MMM d, h:mm tt", System.Globalization.CultureInfo.InvariantCulture)}")).ToList()));
        }

        if (schedule.Count > 0)
        {
            sections.Add(new ReportSection("COMING UP", schedule
                .Select(item => (Item: item, Owed: item.Owed is { Count: > 0 }, Date: item.Owed is { Count: > 0 } days ? days.Min() : BudgetMath.NextOccurrence(item, item.IsBill ? today.AddDays(1) : today, received)))
                .Where(next => next.Date is not null)
                .OrderBy(next => next.Date)
                .Select(next => (next.Item, Date: next.Date!.Value, When: next.Owed ? Due(next.Date!.Value, today) : Short(next.Date!.Value)))
                .Select(next => new ReportRow(
                    (next.Item.AmountCents > 0 ? $"{next.Item.Label}, expected {next.When}"
                        : next.Item.Account is { } card ? $"{next.Item.Label} on {card}, {next.When}"
                        : $"{next.Item.Label}, {next.When}") + LastTransfer(next.Item, transfers),
                    Briefing.Money(next.Item.AmountOn(next.Date))))
                .ToList()));
        }

        if (income.Count > 0)
        {
            var total = income.Sum(entry => entry.AmountCents);
            sections.Add(new ReportSection("OTHER INCOME", [
                new ReportRow($"This year, from {income.Count} payments", Briefing.Money(total)),
                new ReportRow("Suggested tax set-aside, about 25%", Briefing.Money((long)(total * BudgetMath.FreelanceTaxShare))),
            ]));
        }

        return sections;
    }

    private static string LastTransfer(ScheduledItem item, IReadOnlyList<TransferStatus>? transfers) =>
        transfers?.LastOrDefault(status => status.Label == item.Label) is { } last
            ? $" (last one, {Short(last.Due)}: {TransferCheck.StateText(last.State).ToLowerInvariant()})"
            : "";

    /// <summary>
    /// The money picture for a "what do I do now" answer: card close dates and pay-down amounts,
    /// plus anything flagged, like cushion money that's ready to invest.
    /// </summary>
    public static IReadOnlyList<string> MoneyNotes(IReadOnlyList<ReportSection> sections)
    {
        var cards = sections.Where(section => section.Title == "CARDS").SelectMany(section => section.Rows)
            .Select(row => row.Value.Length > 0 ? $"{ShortAttention(row.Label.Trim())}: {row.Value}" : ShortAttention(row.Label.Trim()));
        return cards.Concat(Attention(sections).Select(ShortAttention)).Distinct().ToList();
    }

    /// <summary>An attention line without the as-of date, to read quickly.</summary>
    public static string ShortAttention(string line)
    {
        var start = Math.Max(line.IndexOf(" (as of ", StringComparison.Ordinal), line.IndexOf(" (confirmed ", StringComparison.Ordinal));
        var end = line.IndexOf(')', Math.Max(start, 0));
        return start >= 0 && end > start ? line[..start] + line[(end + 1)..] : line;
    }

    /// <summary>A balance is stale once it was last set more than this many days ago.</summary>
    public const int StaleDays = 7;

    /// <summary>
    /// Checking and card balances last set more than a week ago, in one plain line such as "Checking last set 12 days
    /// ago, Contoso Card 9 days ago", oldest first. Null when they're all recent. It's only said, never sent on its own.
    /// </summary>
    public static string? StaleLine(IReadOnlyList<BudgetAccount> accounts, DateOnly today)
    {
        var stale = accounts
            .Where(account => account.Kind is AccountKind.Checking or AccountKind.Card)
            .Select(account => (Name: account.Kind == AccountKind.Checking ? "Checking" : account.Name, Days: today.DayNumber - account.UpdatedOn.DayNumber))
            .Where(account => account.Days > StaleDays)
            .OrderByDescending(account => account.Days)
            .Select((account, index) => index == 0 ? $"{account.Name} last set {account.Days} days ago" : $"{account.Name} {account.Days} days ago")
            .ToList();
        return stale.Count > 0 ? string.Join(", ", stale) : null;
    }

    /// <summary>Only what needs attention, for the briefing and the Sunday reset.</summary>
    public static IReadOnlyList<string> Attention(IReadOnlyList<ReportSection> sections) =>
        sections
            .SelectMany(section => section.Rows)
            .Where(row => row.Flagged)
            .Select(row => row.Note ?? $"{row.Label}: {row.Value}")
            .ToList();

    private static ReportRow CapRow(BudgetCategory category, long spent, long? cap)
    {
        if (cap is not { } limit)
        {
            return new ReportRow(category.Name, Briefing.Money(spent));
        }

        var left = limit - spent;
        var status = left >= 0 ? $"{Briefing.Money(left)} left" : $"{Briefing.Money(-left)} over";
        return new ReportRow(category.Name, $"{Briefing.Money(spent)} of {Briefing.Money(limit)}, {status}", left < 0,
            $"{category.Name} is {Briefing.Money(-left)} over {(category.Period == BudgetPeriod.Week ? "this week's" : "this month's")} {Briefing.Money(limit)} budget.");
    }

    /// <summary>How close a statement close has to be for paying before it to be the thing to do.</summary>
    public const int CloseSoonDays = 3;

    /// <summary>Utilization across every card with a limit, which counts toward the score along with each card's own. Only with two or more.</summary>
    private static IEnumerable<ReportRow> AllCards(IReadOnlyList<BudgetAccount> cards)
    {
        var limited = cards.Where(card => card.LimitCents is > 0).ToList();
        if (limited.Count < 2)
        {
            yield break;
        }

        var owed = limited.Sum(card => card.BalanceCents);
        var limit = limited.Sum(card => card.LimitCents!.Value);
        yield return new ReportRow("All cards", $"{Briefing.Money(owed)} of {Briefing.Money(limit)}, {Percent((decimal)owed / limit)}");
    }

    /// <summary>
    /// A share as a whole percent, such as 35%, the same in every regional format. Windows set to German or French
    /// writes "35 %" with a space of its own, which the phones never do. Halves round away from zero, as the phone's
    /// BudgetText.percent does.
    /// </summary>
    private static string Percent(decimal share) =>
        Math.Round(share * 100, 0, MidpointRounding.AwayFromZero).ToString("0", System.Globalization.CultureInfo.InvariantCulture) + "%";

    private static IEnumerable<ReportRow> CardRows(BudgetAccount card, DateOnly today)
    {
        var limit = card.LimitCents ?? 0;
        var used = limit > 0 ? (decimal)card.BalanceCents / limit : 0;
        var label = $"{card.Name} (confirmed {Short(card.UpdatedOn)})";
        var pay30 = limit > 0 ? BudgetMath.PayDownTo(card.BalanceCents, limit, 0.30m) : 0;
        var closesIn = card.CloseDay is { } day ? BudgetMath.NextMonthDay(today, day).DayNumber - today.DayNumber : (int?)null;

        // The balance on the statement is what's reported, so with the close a few days off, paying before it is what helps.
        var note = used >= 0.30m && pay30 > 0
            ? closesIn is { } soon and <= CloseSoonDays
                ? soon == 0
                    ? $"{card.Name} closes today. Pay {Briefing.Money(pay30)} today to get to 30%."
                    : $"{card.Name} closes {(soon == 1 ? "tomorrow" : today.AddDays(soon).DayOfWeek.ToString())}. Pay {Briefing.Money(pay30)} before then to get to 30%."
                : $"{card.Name} is at {(int)Math.Round(used * 100)}%. Paying {Briefing.Money(pay30)} brings it down to 30%."
            : card.AlertCents is { } alert && card.BalanceCents > alert
                ? $"{card.Name} is at {Briefing.Money(card.BalanceCents)}, above the {Briefing.Money(alert)} you set to hear about."

                // Exactly at 30% there's nothing to pay to get there, and with no alert set there's none to name.
                : limit > 0 ? $"{card.Name} is at {(int)Math.Round(used * 100)}%." : null;

        // With no limit set there's no share of it to show, only what's owed.
        var value = limit > 0 ? $"{Briefing.Money(card.BalanceCents)} of {Briefing.Money(limit)}, {Percent(used)}" : $"{Briefing.Money(card.BalanceCents)} owed";
        yield return new ReportRow(label, value, used >= 0.30m || card.BalanceCents > card.AlertCents, note);

        if (card.CloseDay is { } closeDay)
        {
            var close = BudgetMath.NextMonthDay(today, closeDay);
            var days = close.DayNumber - today.DayNumber;
            yield return new ReportRow(days switch
            {
                0 => "  Closes today",
                1 => "  Closes tomorrow",
                _ => $"  Closes {Short(close)}, in {days} days",
            }, "");

            // A card already under a share has nothing to pay for it, so that line is left out.
            foreach (var share in new[] { 0.30m, 0.10m })
            {
                if (limit > 0 && BudgetMath.PayDownTo(card.BalanceCents, limit, share) is > 0 and var pay)
                {
                    yield return new ReportRow($"  Pay {Briefing.Money(pay)} to get down to {(int)(share * 100)}%", "");
                }
            }
        }
    }

    private static string Short(DateOnly date) => date.ToString("MMM d", System.Globalization.CultureInfo.InvariantCulture);
}
