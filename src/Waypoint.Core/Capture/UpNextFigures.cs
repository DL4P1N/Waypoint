using System.Globalization;

namespace Waypoint.Core.Capture;

/// <summary>One figure in the strip at the top of To do: a big number, a small unit after it, and a label under it.</summary>
public sealed record UpNextFigure(string Number, string Unit, string Label)
{
    /// <summary>The unit as it follows the number, a thin space apart, or nothing.</summary>
    public string UnitShown => Unit.Length > 0 ? "\u2009" + Unit : "";

    /// <summary>What a screen reader says for the figure, such as "2:30 PM, next: Study group".</summary>
    public override string ToString() => Unit.Length > 0 ? $"{Number} {Unit}, {Label}" : $"{Number}, {Label}";
}

/// <summary>
/// The figures on Home (and under the phones' "Up next"): how many are left today, what's next and when, money left this week, and
/// bedtime. Each comes from what the app already knows, and a figure with nothing behind it is left out rather than
/// shown as a guess.
/// </summary>
public static class UpNextFigures
{
    public static IReadOnlyList<UpNextFigure> For(IEnumerable<StoredItem> items, DateTime now, long? leftThisWeekCents, DateTime? bedtime)
    {
        var today = DateOnly.FromDateTime(now);
        var open = items.Where(item => !item.Done && item.ParentRef is null && ItemGroups.IsToDo(item)).ToList();
        var figures = new List<UpNextFigure>
        {
            new(open.Count(item => item.DueDate == today).ToString(CultureInfo.InvariantCulture), "", "left today"),
        };

        var next = open
            .Where(item => item.DueDate == today && item.DueAt is { } at && at.LocalDateTime >= now)
            .OrderBy(item => item.DueAt)
            .FirstOrDefault();
        if (next?.DueAt is { } nextAt)
        {
            var (number, unit) = Clock(nextAt.LocalDateTime);
            figures.Add(new(number, unit, $"next: {next.Title}"));
        }

        if (leftThisWeekCents is { } cents)
        {
            figures.Add(new(Briefing.Money(cents), "", "left this week"));
        }

        if (bedtime is { } bed)
        {
            var (number, unit) = Clock(bed);
            figures.Add(new(number, unit, "bedtime"));
        }

        return figures;
    }

    /// <summary>"2:30" and "PM": the time big, and the half of the day small beside it.</summary>
    private static (string Number, string Unit) Clock(DateTime time) =>
        (time.ToString("h:mm", CultureInfo.InvariantCulture), time.ToString("tt", CultureInfo.InvariantCulture));
}
