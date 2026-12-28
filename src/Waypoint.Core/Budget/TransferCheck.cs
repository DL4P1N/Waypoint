using System.Globalization;
using System.Text.RegularExpressions;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Budget;

public enum TransferState
{
    Confirmed,
    NotSeenYet,
    Missed,
}

/// <summary>
/// Money seen moving: a checking export row going out, a checking row bank sync saw going out (with Teller's id), or
/// a brokerage deposit email coming in. Cents is positive.
/// </summary>
public sealed record TransferSighting(DateOnly Date, long Cents, string Description, bool FromEmail, string? BankSyncId = null)
{
    public bool FromBankSync => BankSyncId is not null;
}

/// <summary>One past scheduled transfer and whether it was seen happening, with what showed it when it was.</summary>
public sealed record TransferStatus(string Label, DateOnly Due, long Cents, TransferState State, string Note, bool Investing, TransferSighting? Seen = null);

/// <summary>
/// Checks past scheduled savings transfers and investing purchases against what Waypoint has actually seen: checking
/// exports, checking rows bank sync read, and brokerage deposit emails. Only a checking export that covers the days
/// after one can show it was missed, since an email that never came proves nothing. Without any source it says so
/// instead of guessing.
/// </summary>
public static partial class TransferCheck
{
    /// <summary>Days a transfer gets to show up before it counts as missed, since bank transfers take a few business days.</summary>
    public const int GraceDays = 4;

    public const int LookBackDays = 35;

    /// <summary>A transfer can post a little before its date, such as one sent early ahead of a weekend. A bill seen paid gets the same days.</summary>
    internal const int EarlyDays = 3;

    private const int LateDays = 7;
    private const long CloseCents = 100;

    /// <summary>A checking export row and a bank sync row this many days apart, for the same cents, are the same money.</summary>
    public const int SameMoneyDays = 2;

    /// <summary>A transfer bank sync confirms is announced only when it left checking this recently, so a first sync doesn't announce weeks of them.</summary>
    public const int AlertDays = LateDays;

    /// <summary>A brokerage deposit email and the checking row for the same transfer land within this many days of each other.</summary>
    public const int CushionMatchDays = 4;

    /// <summary>
    /// Each scheduled transfer that fell in the last few weeks, oldest first. AddedOn keeps one added today from
    /// reading as missed for dates before it existed. CheckingThrough is the last day a checking export covers.
    /// </summary>
    public static IReadOnlyList<TransferStatus> Check(
        DateOnly today,
        IReadOnlyList<ScheduledItem> schedule,
        IReadOnlyDictionary<long, DateOnly> addedOn,
        IReadOnlyList<TransferSighting> sightings,
        DateOnly? checkingThrough)
    {
        var unused = Join(sightings).ToList();
        var statuses = new List<TransferStatus>();
        foreach (var (item, day) in Past(today, schedule, addedOn))
        {
            var cents = -item.AmountOn(day);
            var investing = SavingsPlan.IsInvesting(item.Label);
            var seen = Take(unused, item, day);
            if (seen is not null)
            {
                unused.Remove(seen);
                var where = seen.FromEmail ? $"an older {BankProfiles.Current.Brokerage.Name} deposit email"
                    : seen.FromBankSync ? "bank sync"
                    : "the checking export";
                statuses.Add(new TransferStatus(item.Label, day, cents, TransferState.Confirmed, $"Seen in {where} {Short(seen.Date)}", investing, seen));
                continue;
            }

            var deadline = day.AddDays(GraceDays);
            if (today <= deadline)
            {
                statuses.Add(new TransferStatus(item.Label, day, cents, TransferState.NotSeenYet, "Transfers can take a few business days", investing));
            }
            else if (checkingThrough is { } through && through >= deadline)
            {
                statuses.Add(new TransferStatus(item.Label, day, cents, TransferState.Missed, $"Not in the checking export through {Short(through)}", investing));
            }
            else
            {
                var note = checkingThrough is { } last
                    ? $"Checking exports only go through {Short(last)}, so I can't tell yet"
                    : "No checking export shows it, so I can't tell";
                statuses.Add(new TransferStatus(item.Label, day, cents, TransferState.NotSeenYet, note, investing));
            }
        }

        return statuses;
    }

    /// <summary>Whether this is a transfer out of checking that's checked against what was seen.</summary>
    public static bool Watches(ScheduledItem item) => item.IsBill && item.Account is null && SavingsPlan.IsTransfer(item.Label);

    /// <summary>
    /// The dates of coming transfers that were already seen leaving checking, by schedule id: one sent a few days early,
    /// ahead of a weekend say, whose money is out of the checking balance before its date. The forecast leaves those
    /// dates out so the money isn't taken off twice. Past transfers take the rows that are theirs first, as
    /// <see cref="Check"/> gives them, and each row left stands for one date, the nearest. A deposit email doesn't
    /// count, since it shows money arriving at the brokerage and takes nothing off checking here.
    /// </summary>
    public static IReadOnlyDictionary<long, IReadOnlySet<DateOnly>> SeenEarly(
        DateOnly today,
        IReadOnlyList<ScheduledItem> schedule,
        IReadOnlyDictionary<long, DateOnly> addedOn,
        IReadOnlyList<TransferSighting> sightings)
    {
        var unused = Join(sightings).ToList();
        foreach (var (item, day) in Past(today, schedule, addedOn))
        {
            if (Take(unused, item, day) is { } taken)
            {
                unused.Remove(taken);
            }
        }

        unused.RemoveAll(sighting => sighting.FromEmail || sighting.Date > today);
        var early = new Dictionary<long, IReadOnlySet<DateOnly>>();
        for (var day = today; unused.Count > 0 && day <= today.AddDays(EarlyDays); day = day.AddDays(1))
        {
            foreach (var item in schedule.Where(item => Watches(item) && BudgetMath.Falls(item, day)))
            {
                if (Take(unused, item, day) is { } taken)
                {
                    unused.Remove(taken);
                    early[item.Id] = new HashSet<DateOnly>(early.TryGetValue(item.Id, out var days) ? days : []) { day };
                }
            }
        }

        return early;
    }

    /// <summary>Each watched transfer's dates in the last few weeks, before today and since it was added, oldest first.</summary>
    private static List<(ScheduledItem Item, DateOnly Day)> Past(DateOnly today, IReadOnlyList<ScheduledItem> schedule, IReadOnlyDictionary<long, DateOnly> addedOn)
    {
        var due = new List<(ScheduledItem Item, DateOnly Day)>();
        foreach (var item in schedule.Where(Watches))
        {
            var from = today.AddDays(-LookBackDays);
            if (addedOn.TryGetValue(item.Id, out var added) && added > from)
            {
                from = added;
            }

            for (var day = from; day < today; day = day.AddDays(1))
            {
                if (BudgetMath.Falls(item, day))
                {
                    due.Add((item, day));
                }
            }
        }

        return due.OrderBy(entry => entry.Day).ToList();
    }

    /// <summary>The unused sighting that fits a transfer's date, the nearest one, or null.</summary>
    private static TransferSighting? Take(List<TransferSighting> unused, ScheduledItem item, DateOnly day)
    {
        var cents = -item.AmountOn(day);
        return unused
            .Where(sighting => Fits(sighting, item.Label, day, cents))
            .OrderBy(sighting => Math.Abs(sighting.Date.DayNumber - day.DayNumber))
            .FirstOrDefault();
    }

    /// <summary>
    /// The sightings with each bank sync row that's the same money as a checking export row dropped: the same cents
    /// within <see cref="SameMoneyDays"/> days, nearest first, each export row standing in for one bank sync row. The
    /// export row stays, so a transfer it already showed is never confirmed again by bank sync.
    /// </summary>
    public static IReadOnlyList<TransferSighting> Join(IReadOnlyList<TransferSighting> sightings)
    {
        var exports = sightings.Where(sighting => !sighting.FromEmail && !sighting.FromBankSync).ToList();
        var dropped = new HashSet<TransferSighting>(ReferenceEqualityComparer.Instance);
        foreach (var synced in sightings.Where(sighting => sighting.FromBankSync))
        {
            var same = exports
                .Where(export => export.Cents == synced.Cents && Math.Abs(export.Date.DayNumber - synced.Date.DayNumber) <= SameMoneyDays)
                .OrderBy(export => Math.Abs(export.Date.DayNumber - synced.Date.DayNumber))
                .FirstOrDefault();
            if (same is not null)
            {
                exports.Remove(same);
                dropped.Add(synced);
            }
        }

        return sightings.Where(sighting => !dropped.Contains(sighting)).ToList();
    }

    /// <summary>
    /// Money moved to the cushion after the day its balance was set (<paramref name="after"/>), from sightings that
    /// already read as the brokerage: checking export rows, rows bank sync saw leave checking, and older deposit emails.
    /// A bank sync row that's the same money as an export row is dropped first (<see cref="Join"/>). Then each email,
    /// whose money was added to the cushion when it came, stands in for one remaining row of the same cents within
    /// <see cref="CushionMatchDays"/> days, nearest first, and that row isn't counted. Rows are taken by date, export
    /// rows before bank sync rows on the same day, and each email is taken in the order given.
    /// </summary>
    public static long CushionMoved(DateOnly after, IReadOnlyList<TransferSighting> sightings) =>
        CushionCounted(after, sightings).Sum(sighting => sighting.Cents);

    /// <summary>The rows <see cref="CushionMoved"/> adds to the cushion, in the order it takes them.</summary>
    public static IReadOnlyList<TransferSighting> CushionCounted(DateOnly after, IReadOnlyList<TransferSighting> sightings)
    {
        var emails = sightings.Where(sighting => sighting.FromEmail).ToList();
        var counted = new List<TransferSighting>();
        foreach (var row in Join(sightings).Where(sighting => !sighting.FromEmail).OrderBy(sighting => sighting.Date).ThenBy(sighting => sighting.FromBankSync))
        {
            var email = emails
                .Where(email => email.Cents == row.Cents && Math.Abs(email.Date.DayNumber - row.Date.DayNumber) <= CushionMatchDays)
                .OrderBy(email => Math.Abs(email.Date.DayNumber - row.Date.DayNumber))
                .FirstOrDefault();
            if (email is not null)
            {
                emails.Remove(email);
            }
            else if (row.Date > after)
            {
                counted.Add(row);
            }
        }

        return counted;
    }

    /// <summary>
    /// Money moved to savings after the day its balance was set (<paramref name="after"/>), less what came back, from
    /// sightings that already read as savings: checking export rows and rows bank sync saw, cents positive into savings
    /// and negative back out. A bank sync row that's the same money as an export row is dropped first
    /// (<see cref="Join"/>). No deposit email ever told of savings, so none stands in here.
    /// </summary>
    public static long SavingsMoved(DateOnly after, IReadOnlyList<TransferSighting> sightings) =>
        Join(sightings).Where(sighting => !sighting.FromEmail && sighting.Date > after).Sum(sighting => sighting.Cents);

    /// <summary>The alert for a transfer bank sync confirmed, as the brokerage deposit email's alert used to read.</summary>
    public static (string Title, string Text) Alert(TransferStatus status) =>
        ($"{Briefing.Money(status.Seen?.Cents ?? status.Cents)} deposit", "Added to your cushion");

    /// <summary>The statuses for the Until payday page, with where the checking comes from.</summary>
    public static ReportSection Section(IReadOnlyList<TransferStatus> statuses, DateOnly? checkingThrough, bool hasDepositEmails, DateOnly? bankSyncThrough = null)
    {
        if (statuses.Count == 0)
        {
            return new ReportSection("TRANSFERS", []);
        }

        var rows = statuses
            .OrderByDescending(status => status.Due)
            .Select(status => new ReportRow($"{status.Label}, {Short(status.Due)}: {StateText(status.State)}. {status.Note}.", Briefing.Money(status.Cents)))
            .ToList();

        var sources = new List<string>();
        if (checkingThrough is { } through)
        {
            sources.Add($"checking exports through {Short(through)}");
        }

        if (bankSyncThrough is { } synced)
        {
            sources.Add($"bank sync through {Short(synced)}");
        }

        if (hasDepositEmails)
        {
            sources.Add($"older {BankProfiles.Current.Brokerage.Name} deposit emails");
        }

        rows.Add(new ReportRow(sources.Count > 0
            ? $"Checked against {List(sources)}."
            : "Nothing to check these against yet. Import a checking CSV or link checking with bank sync.", ""));
        if (statuses.Any(status => status.Investing))
        {
            rows.Add(new ReportRow($"For investing, this shows the money moving. Purchases inside {BankProfiles.Current.Brokerage.Said} aren't read.", ""));
        }

        return new ReportSection("TRANSFERS", rows);
    }

    public static string StateText(TransferState state) => state switch
    {
        TransferState.Confirmed => "Confirmed",
        TransferState.Missed => "Not seen yet",
        _ => "Not seen yet",
    };

    /// <summary>
    /// Close to the amount, near the date, and plainly a transfer: a checking row needs transfer wording or a word from
    /// the transfer's name, so rent of the same amount can't count. A brokerage deposit email is a transfer by its nature.
    /// </summary>
    private static bool Fits(TransferSighting sighting, string label, DateOnly day, long cents)
    {
        if (!Close(sighting.Cents, cents)
            || sighting.Date < day.AddDays(-EarlyDays)
            || sighting.Date > day.AddDays(LateDays))
        {
            return false;
        }

        return sighting.FromEmail
            || BankProfiles.Current.TransferWording().IsMatch(sighting.Description)
            || SearchIndex.Words(label).Any(word => word.Length >= 4 && sighting.Description.Contains(word, StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>Whether money seen is about an expected amount: within a dollar, or a hundredth of it when that's more.</summary>
    internal static bool Close(long seenCents, long cents) => Math.Abs(seenCents - cents) <= Math.Max(CloseCents, cents / 100);

    private static string List(IReadOnlyList<string> parts) =>
        parts.Count == 1 ? parts[0] : $"{string.Join(", ", parts.Take(parts.Count - 1))} and {parts[^1]}";

    private static string Short(DateOnly date) => date.ToString("MMM d", CultureInfo.InvariantCulture);
}
