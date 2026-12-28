namespace Waypoint.Core.Budget;

/// <summary>
/// Money a bank showed moving: a row going out of checking, a payment to a card, or a charge on a card. Cents is
/// positive, and Card is the card for the last two.
/// </summary>
public sealed record PaidRow(DateOnly Date, long Cents, string? Card = null);

/// <summary>
/// What the banks have shown lately. Exported are rows going out in checking's exports and Synced what bank sync saw
/// leave checking, pending ones and debit card purchases included, both without payments to a card. CardPayments are
/// payments to each card from any source, and CardCharges the purchases on each card.
/// </summary>
public sealed record PaidRows(IReadOnlyList<PaidRow> Exported, IReadOnlyList<PaidRow> Synced, IReadOnlyList<PaidRow> CardPayments, IReadOnlyList<PaidRow> CardCharges)
{
    public static readonly PaidRows None = new([], [], [], []);
}

/// <summary>
/// Finds the bills and card autopays that fell due today, or since a balance was set, and that no bank has shown paid.
/// The forecast starts tomorrow, so without this money due today would be counted nowhere: not in a balance from
/// before it left, and not in what's still to come.
/// </summary>
public static class DueNow
{
    /// <summary>How many days back a bill or autopay still counts, the same days a balance stays fresh for "can I afford this?".</summary>
    public const int BackDays = AffordCheck.StaleDays;

    /// <summary>How far back bank rows are read, which is as far back as an overdue to-do can be seen paid.</summary>
    public const int RowDays = TransferCheck.LookBackDays;

    /// <summary>
    /// How many more days back a bill that isn't counted still takes the row that paid it: a row that could show a
    /// counted bill paid is at most a few days older than the oldest of them, and belongs to a bill a few days either side.
    /// </summary>
    private const int ClaimDays = 2 * TransferCheck.EarlyDays;

    /// <summary>
    /// The schedule with each bill's <see cref="ScheduledItem.Owed"/> dates. A bill counts on today's date, even when
    /// its balance was set today, and on a date after the day its balance was set, up to <see cref="BackDays"/> back.
    /// One on the day a balance was set earlier is taken to be in that balance. The balance is checking's, or the
    /// card's for a bill charged to a card with an autopay day. A date already in Owed, as an open to-do's is, always
    /// counts. Income never does: money that was due and hasn't arrived isn't added.
    /// A bill is left out when a row shows it paid: about its amount, from a few days before its date to today, out
    /// of checking, or on its card for one charged to a card. Each row shows one bill paid, earlier dates first. A
    /// bill from the days before that isn't counted takes the row that paid it too, when one is within a few days of
    /// its date, so that row can't show a later bill of the same amount paid.
    /// </summary>
    public static IReadOnlyList<ScheduledItem> Bills(DateOnly today, IReadOnlyList<ScheduledItem> items, IReadOnlyList<BudgetAccount> accounts, PaidRows rows)
    {
        var checking = accounts.FirstOrDefault(account => account.Kind == AccountKind.Checking);
        var fromChecking = Joined(rows.Exported, rows.Synced);
        var onCards = Ordered(rows.CardCharges);

        // A transfer seen leaving early already has its row, which can't show a bill paid as well.
        foreach (var item in items.Where(item => item.Sent is { Count: > 0 }))
        {
            foreach (var day in item.Sent!.Order())
            {
                Take(fromChecking, null, day, -item.AmountOn(day), today);
            }
        }

        var due = new List<(int Index, DateOnly Day, BudgetAccount? Card, bool Counts)>();
        for (var index = 0; index < items.Count; index++)
        {
            var item = items[index];
            if (!item.IsBill)
            {
                continue;
            }

            var card = item.Account is { } name
                ? accounts.FirstOrDefault(account => account is { Kind: AccountKind.Card, AutopayDay: not null } && account.Name.Equals(name, StringComparison.OrdinalIgnoreCase))
                : null;
            var since = (card ?? checking)?.UpdatedOn;
            var days = new SortedDictionary<DateOnly, bool>();
            for (var day = today.AddDays(-BackDays - ClaimDays); day <= today; day = day.AddDays(1))
            {
                if (item.Sent?.Contains(day) != true && BudgetMath.Falls(item, day))
                {
                    days[day] = day >= today.AddDays(-BackDays) && (day == today || day > since);
                }
            }

            foreach (var day in item.Owed ?? (IEnumerable<DateOnly>)[])
            {
                days[day] = true;
            }

            due.AddRange(days.Select(day => (index, day.Key, card, day.Value)));
        }

        var owed = new Dictionary<int, HashSet<DateOnly>>();
        foreach (var (index, day, card, counts) in due.OrderBy(entry => entry.Day).ThenBy(entry => entry.Index))
        {
            // One that isn't counted only takes a row close to its own date, which leaves a later bill's row alone.
            var near = day.AddDays(TransferCheck.EarlyDays);
            var through = counts || near > today ? today : near;
            var seen = card is null
                ? Take(fromChecking, null, day, -items[index].AmountOn(day), through)
                : Take(onCards, card.Name, day, -items[index].AmountOn(day), through);
            if (counts && !seen)
            {
                (owed.TryGetValue(index, out var days) ? days : owed[index] = []).Add(day);
            }
        }

        return items.Select((item, index) => owed.TryGetValue(index, out var days) ? item with { Owed = days } : item.Owed is null ? item : item with { Owed = null }).ToList();
    }

    /// <summary>
    /// The accounts with each card's <see cref="BudgetAccount.AutopayOwedOn"/>. An autopay counts when its day is
    /// today, or after the days checking's and the card's balances were set, up to <see cref="BackDays"/> back: a
    /// balance set since is taken to show it. It's left out when the card has a payment from
    /// the autopay's day to today, whatever the amount, since the card's balance is already down by it. Payments from the
    /// few days before leave it out only when they come to half of what the card owes: a small one made by hand doesn't stop the autopay.
    /// </summary>
    public static IReadOnlyList<BudgetAccount> Autopays(DateOnly today, IReadOnlyList<BudgetAccount> accounts, PaidRows rows)
    {
        if (accounts.FirstOrDefault(account => account.Kind == AccountKind.Checking) is not { } checking)
        {
            return accounts;
        }

        return accounts.Select(card =>
        {
            if (card is not { Kind: AccountKind.Card, AutopayDay: { } autopayDay })
            {
                return card;
            }

            for (var day = today; day >= today.AddDays(-BackDays); day = day.AddDays(-1))
            {
                if (BudgetMath.OnDay(day.Year, day.Month, autopayDay) != day)
                {
                    continue;
                }

                var counts = (day == today || (day > checking.UpdatedOn && day > card.UpdatedOn))
                    && !AutopaySeen(card, day, today, rows.CardPayments);
                return counts ? card with { AutopayOwedOn = day } : card;
            }

            return card;
        }).ToList();
    }

    private static bool AutopaySeen(BudgetAccount card, DateOnly day, DateOnly today, IReadOnlyList<PaidRow> payments)
    {
        var near = payments.Where(row => SameCard(row, card.Name) && row.Date >= day.AddDays(-TransferCheck.EarlyDays) && row.Date <= today).ToList();
        return near.Any(row => row.Date >= day) || (near.Count > 0 && near.Sum(row => row.Cents) * 2 >= card.BalanceCents);
    }

    /// <summary>
    /// Takes the row that shows a bill paid, the nearest its date and no later than a day, out of the rows still unused. False with none.
    /// </summary>
    private static bool Take(List<PaidRow> unused, string? card, DateOnly day, long cents, DateOnly through)
    {
        var seen = unused
            .Where(row => (card is null || SameCard(row, card)) && row.Date >= day.AddDays(-TransferCheck.EarlyDays) && row.Date <= through && TransferCheck.Close(row.Cents, cents))
            .OrderBy(row => Math.Abs(row.Date.DayNumber - day.DayNumber))
            .ThenBy(row => row.Date)
            .ThenBy(row => row.Cents)
            .FirstOrDefault();
        return seen is not null && unused.Remove(seen);
    }

    /// <summary>
    /// Checking's rows with each bank sync row that's the same money as an export row dropped, as
    /// <see cref="TransferCheck.Join"/> drops them: the same cents within a couple of days, each export row standing
    /// in for one.
    /// </summary>
    private static List<PaidRow> Joined(IReadOnlyList<PaidRow> exported, IReadOnlyList<PaidRow> synced)
    {
        var rows = Ordered(exported);
        var spare = rows.ToList();
        foreach (var row in Ordered(synced))
        {
            var same = spare
                .Where(export => export.Cents == row.Cents && Math.Abs(export.Date.DayNumber - row.Date.DayNumber) <= TransferCheck.SameMoneyDays)
                .OrderBy(export => Math.Abs(export.Date.DayNumber - row.Date.DayNumber))
                .FirstOrDefault();
            if (same is null)
            {
                rows.Add(row);
            }
            else
            {
                spare.Remove(same);
            }
        }

        return rows;
    }

    /// <summary>Rows by date, then amount, then card, so the same rows are taken whatever order they were read in.</summary>
    private static List<PaidRow> Ordered(IReadOnlyList<PaidRow> rows) =>
        rows.OrderBy(row => row.Date).ThenBy(row => row.Cents).ThenBy(row => row.Card, StringComparer.Ordinal).ToList();

    private static bool SameCard(PaidRow row, string card) => string.Equals(row.Card, card, StringComparison.OrdinalIgnoreCase);
}
