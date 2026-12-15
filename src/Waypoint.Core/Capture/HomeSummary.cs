using System.Globalization;
using Waypoint.Core.Budget;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Capture;

/// <summary>One line in a Home panel: what it is, a quiet line under it, and a short value on the right.</summary>
public sealed record HomeLine(string Title, string? Detail, string? Value);

/// <summary>
/// The words on Home, the page that opens first: a greeting, one line on the day, and a few short panels that each
/// link to their own page. Everything comes from what the pages already know, and a panel with nothing behind it is
/// left out rather than guessed at.
/// </summary>
public static class HomeSummary
{
    /// <summary>How many things the Up next panel shows.</summary>
    public const int UpNextCount = 4;

    /// <summary>How far ahead Up next looks when today is clear.</summary>
    public const int UpNextDays = 7;

    public static string Greeting(DateTime now) => now.Hour switch
    {
        >= 5 and < 12 => "Good morning",
        >= 12 and < 17 => "Good afternoon",
        _ => "Good evening",
    };

    /// <summary>"2 left today · nothing overdue · $57.37 safe to spend today", leaving out the money with no budget.</summary>
    public static string DayLine(IEnumerable<StoredItem> items, DateTime now, long? safeToSpendCents)
    {
        var today = DateOnly.FromDateTime(now);
        var open = OpenToDo(items).ToList();
        var left = open.Count(item => item.DueDate == today);
        var overdue = open.Count(item => item.DueDate < today);
        var parts = new List<string>
        {
            left == 0 ? "nothing left today" : $"{left} left today",
            overdue == 0 ? "nothing overdue" : $"{overdue} overdue",
        };
        if (safeToSpendCents is { } cents && cents > 0)
        {
            parts.Add($"{Briefing.Money(cents)} safe to spend today");
        }

        var line = string.Join(" · ", parts);
        return char.ToUpperInvariant(line[0]) + line[1..];
    }

    /// <summary>
    /// What's next: anything overdue, then today's by time, then the coming week's, at most
    /// <see cref="UpNextCount"/>. Things with no date stay on To do.
    /// </summary>
    public static IReadOnlyList<StoredItem> UpNext(IEnumerable<StoredItem> items, DateTime now)
    {
        var today = DateOnly.FromDateTime(now);
        var last = today.AddDays(UpNextDays - 1);
        return OpenToDo(items)
            .Where(item => item.DueDate is { } date && date <= last)
            .OrderBy(item => item.DueDate)
            .ThenBy(item => item.DueAt is null)
            .ThenBy(item => item.DueAt)
            .ThenBy(item => item.Id)
            .Take(UpNextCount)
            .ToList();
    }

    /// <summary>When an Up next row is: its time today, a weekday this week, or the date it was due.</summary>
    public static string When(StoredItem item, DateOnly today)
    {
        if (item.DueDate is not { } date)
        {
            return "";
        }

        if (date == today)
        {
            return item.DueAt is { } at ? at.LocalDateTime.ToString("h:mm tt", CultureInfo.InvariantCulture) : "Today";
        }

        return (date.DayNumber - today.DayNumber) switch
        {
            1 => "Tomorrow",
            > 1 and < 7 => date.ToString("ddd", CultureInfo.InvariantCulture),
            _ => date.ToString("MMM d", CultureInfo.InvariantCulture),
        };
    }

    /// <summary>The line under an Up next row: what kind it is, unless it's a plain task, and its class.</summary>
    public static string? Detail(StoredItem item)
    {
        var parts = new[] { item.Kind is ItemKind.Task ? null : item.Kind.ToString(), item.Course }.Where(part => !string.IsNullOrWhiteSpace(part));
        var line = string.Join(" · ", parts);
        return line.Length > 0 ? line : null;
    }

    /// <summary>A wait: who and what, how long it's been, and when to nudge or that they wrote back.</summary>
    public static HomeLine Waiting(WaitingItem waiting, DateOnly today)
    {
        var title = waiting.Topic is { Length: > 0 } topic ? $"{waiting.Who} about {topic}" : waiting.Title;
        var days = today.DayNumber - DateOnly.FromDateTime(waiting.Since).DayNumber;
        var since = days <= 0 ? "today" : days == 1 ? "1 day" : $"{days} days";
        var detail = waiting.RepliedAt is not null ? $"{waiting.Who} wrote back"
            : waiting.FollowUpOn <= today ? "Nudge today"
            : waiting.FollowUpOn == today.AddDays(1) ? "Nudge tomorrow"
            : $"Nudge {waiting.FollowUpOn.ToString("ddd", CultureInfo.InvariantCulture)}";
        return new HomeLine(title, detail, since);
    }

    /// <summary>
    /// Money's lines: safe to spend today, what's left of each weekly category, and the payments waiting for an
    /// answer. Empty when there's no budget at all.
    /// </summary>
    /// <remarks>
    /// A safe to spend of $0.00 is left to Budget, which explains it, rather than being the first thing read each
    /// morning. <paramref name="safeToSpendReason"/> is the line under it, when there is one.
    /// </remarks>
    public static IReadOnlyList<HomeLine> Money(long? safeToSpendCents, string? safeToSpendReason, IEnumerable<CategoryDetail> categories, IReadOnlyList<(string Payer, long Cents)> toSortOut)
    {
        var lines = new List<HomeLine>();
        if (safeToSpendCents is { } safe && safe > 0)
        {
            lines.Add(new HomeLine("Safe to spend today", safeToSpendReason, Briefing.Money(safe)));
        }

        foreach (var category in categories.Where(category => category.WeekCapCents is not null).Take(3))
        {
            var left = category.WeekCapCents!.Value - (category.WeekCents ?? 0);
            lines.Add(new HomeLine(category.Name, null, left >= 0 ? $"{Briefing.Money(left)} left" : $"{Briefing.Money(-left)} over"));
        }

        if (toSortOut.Count > 0)
        {
            var first = toSortOut[0];
            var title = toSortOut.Count == 1 ? "1 payment to sort out" : $"{toSortOut.Count} payments to sort out";
            var detail = toSortOut.Count == 1 ? $"{Briefing.Money(first.Cents)} from {first.Payer}" : $"{Briefing.Money(first.Cents)} from {first.Payer}, and more";
            lines.Add(new HomeLine(title, detail, null));
        }

        return lines;
    }

    /// <summary>The Shopping list in one line, such as "Oat milk, Bananas, Coffee filters", and how many are left.</summary>
    public static HomeLine? Shopping(IEnumerable<string> open)
    {
        var left = open.ToList();
        if (left.Count == 0)
        {
            return null;
        }

        var shown = string.Join(", ", left.Take(3));
        return new HomeLine(left.Count > 3 ? shown + ", ..." : shown, null, $"{left.Count} left");
    }

    /// <summary>The latest note: its title, its first words, and the day it changed.</summary>
    public static HomeLine Note(string title, string body, DateTime at, DateOnly today)
    {
        var first = body.Split('\n').Select(line => line.Trim().TrimStart('#', '-', '*', '>', ' ').Trim())
            .FirstOrDefault(line => line.Length > 0 && !string.Equals(line, title.Trim(), StringComparison.Ordinal));
        if (first is { Length: > 60 })
        {
            first = first[..57].TrimEnd() + "...";
        }

        var day = DateOnly.FromDateTime(at);
        var when = day == today ? at.ToString("h:mm tt", CultureInfo.InvariantCulture) : day.ToString("MMM d", CultureInfo.InvariantCulture);
        return new HomeLine(title.Trim().Length > 0 ? title.Trim() : "Untitled", first, when);
    }

    /// <summary>Tonight: "Bed by 11:30 PM", what the morning is for and when, and when winding down starts.</summary>
    public static HomeLine Tonight(BedtimePlan plan, DateTime? windDownFrom)
    {
        var morning = plan.Shift is { } shift ? $"work at {Time(shift.Date.ToDateTime(shift.Start))}"
            : plan.FirstClass is { } first ? $"{plan.Commitment ?? "class"} at {Time(first.Start)}"
            : null;
        return new HomeLine($"Bed by {Time(plan.Bedtime)}", windDownFrom is { } from ? $"Wind down from {Time(from)}" : null, morning);
    }

    private static string Time(DateTime time) => time.ToString("h:mm tt", CultureInfo.InvariantCulture);

    private static IEnumerable<StoredItem> OpenToDo(IEnumerable<StoredItem> items) =>
        items.Where(item => !item.Done && item.ParentRef is null && ItemGroups.IsToDo(item));
}
