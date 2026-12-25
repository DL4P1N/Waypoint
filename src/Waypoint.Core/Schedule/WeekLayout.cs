using System.Globalization;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Schedule;

public enum WeekBlockKind
{
    Class,
    Work,
    Event,

    /// <summary>A reminder or exam: a moment rather than a stretch, so it never takes up free time.</summary>
    Marker,
}

/// <summary>
/// Something at a time on one day. End is null for a marker. An end at or before the start
/// means it runs past midnight, so this day shows it until the end of the day.
/// </summary>
public sealed record WeekEntry(DateOnly Date, TimeOnly Start, TimeOnly? End, string Title, WeekBlockKind Kind, StoredItem? Item = null, string? Detail = null)
{
    public bool IsBusy => Kind != WeekBlockKind.Marker;
}

/// <summary>An entry with its place in the day: From and To are offsets from midnight, and Column is out of Columns side by side.</summary>
public sealed record PlacedBlock(WeekEntry Entry, TimeSpan From, TimeSpan To, int Column, int Columns);

/// <summary>Time with nothing on it, as offsets from midnight.</summary>
public sealed record FreeGap(DateOnly Date, TimeSpan From, TimeSpan To)
{
    public TimeSpan Length => To - From;
}

public sealed record WeekDay(DateOnly Date, IReadOnlyList<PlacedBlock> Blocks, IReadOnlyList<StoredItem> AllDay, IReadOnlyList<FreeGap> Free);

/// <summary>Sunday to Saturday, with the hours worth showing. LastHour is exclusive, so 22 means the grid ends at 10 PM.</summary>
public sealed record WeekPlan(DateOnly Start, IReadOnlyList<WeekDay> Days, int FirstHour, int LastHour);

/// <summary>
/// Free time only counts inside the waking window, and only stretches of at least MinimumFree.
/// A marker is drawn as if it took MarkerLength, so two close ones sit side by side instead of on top of each other.
/// A block is never drawn shorter than MinimumBlockLength, so one that is drawn taller than it lasts shares the width
/// with the next one instead of covering it.
/// </summary>
public sealed record WeekOptions(
    int FirstHour = 8,
    int LastHour = 22,
    TimeSpan? FreeFrom = null,
    TimeSpan? FreeUntil = null,
    TimeSpan? MinimumFree = null,
    TimeSpan? MarkerLength = null,
    TimeSpan? MinimumBlockLength = null)
{
    public TimeSpan FreeStart => FreeFrom ?? TimeSpan.FromHours(8);

    public TimeSpan FreeEnd => FreeUntil ?? TimeSpan.FromHours(22);

    public TimeSpan ShortestFree => MinimumFree ?? TimeSpan.FromMinutes(30);

    public TimeSpan MarkerSpan => MarkerLength ?? TimeSpan.FromMinutes(30);

    public TimeSpan ShortestBlock => MinimumBlockLength ?? TimeSpan.Zero;
}

/// <summary>The week view's math: which day an entry is on, how overlapping ones share the width, and where the free time is.</summary>
public static class WeekLayout
{
    private static readonly TimeSpan EndOfDay = TimeSpan.FromHours(24);

    /// <summary>The Sunday a week starts on.</summary>
    public static DateOnly StartOf(DateOnly date) => date.AddDays(-(int)date.DayOfWeek);

    /// <summary>"Nov 1 to 7", or "Nov 29 to Dec 5" when the week crosses a month when the week crosses a month.</summary>
    public static string Label(DateOnly start)
    {
        var last = start.AddDays(6);
        var first = start.ToString("MMM d", CultureInfo.InvariantCulture);
        var end = last.Month == start.Month ? last.Day.ToString(CultureInfo.InvariantCulture) : last.ToString("MMM d", CultureInfo.InvariantCulture);
        var year = last.Year == start.Year ? "" : $", {last.Year}";
        return $"{first} to {end}{year}";
    }

    /// <summary>"1h 30m", "45m", "2h".</summary>
    public static string Length(TimeSpan length)
    {
        var hours = (int)length.TotalHours;
        var minutes = length.Minutes;
        return hours == 0 ? $"{minutes}m" : minutes == 0 ? $"{hours}h" : $"{hours}h {minutes}m";
    }

    /// <summary>
    /// Every class meeting in the week starting on this day, skipping days with no class. One that a calendar event
    /// stands in for is left out: that event is drawn as the calendar's own block (plan 2.5).
    /// </summary>
    public static IReadOnlyList<WeekEntry> ClassEntries(ClassSchedule? schedule, DateOnly start) =>
        schedule is null ? []
        : Enumerable.Range(0, 7)
            .SelectMany(offset => schedule.GetClasses(start.AddDays(offset)))
            .Where(occurrence => occurrence.CalendarEvent is null)
            .Select(occurrence => new WeekEntry(
                DateOnly.FromDateTime(occurrence.Start),
                occurrence.Meeting.Start,
                occurrence.Meeting.End,
                ItemGroups.ShortCourse(occurrence.Meeting.Course.Trim()),
                occurrence.Meeting.Type == Calendar.EventType.Shift ? WeekBlockKind.Work : WeekBlockKind.Class,
                Detail: string.IsNullOrWhiteSpace(occurrence.Meeting.Room) ? null : occurrence.Meeting.Room))
            .ToList();

    /// <summary>Whether Week shows a typed class under a filter: under All, the class's own group, and a calendar that has that group under it.</summary>
    public static bool ShowsClass(ToDoFilter? filter, string course) =>
        filter is null
        || (filter.Source == FilterSource.Group && filter.Course == course)
        || (filter.Source == FilterSource.Calendar && (filter.Groups ?? []).Contains(course));

    /// <summary>
    /// The calendar events that stand in for a typed class in the week starting on this day, each with the class as
    /// it is that day. Week shows such an event wherever it shows the class, so the class is under its own filter on
    /// every day it meets, once (plan 2.5), and draws one with no end as long as the class (<see cref="CalendarEntry"/>).
    /// </summary>
    public static IReadOnlyDictionary<long, ClassOccurrence> StandIns(ClassSchedule? schedule, DateOnly start) =>
        schedule is null ? new Dictionary<long, ClassOccurrence>()
        : Enumerable.Range(0, 7)
            .SelectMany(offset => schedule.GetClasses(start.AddDays(offset)))
            .Where(occurrence => occurrence is { CalendarEvent: not null, Regular: not null })
            .GroupBy(occurrence => occurrence.CalendarEvent!.Value)
            .ToDictionary(group => group.Key, group => group.First());

    /// <summary>
    /// Whether Week shows a calendar's block or strip entry under a filter: when the filter holds it
    /// (<paramref name="matches"/>), or it stands in for a typed class the filter shows (<paramref name="standIns"/>,
    /// from <see cref="StandIns"/>).
    /// </summary>
    public static bool ShowsCalendar(ToDoFilter? filter, StoredItem item, Func<ToDoFilter, StoredItem, bool> matches, IReadOnlyDictionary<long, ClassOccurrence> standIns) =>
        filter is null || matches(filter, item)
        || (standIns.TryGetValue(item.Id, out var standIn) && ShowsClass(filter, ItemGroups.ShortCourse(standIn.Regular!.Course.Trim())));

    public static IReadOnlyList<WeekEntry> ShiftEntries(IEnumerable<WorkShift> shifts) =>
        shifts.Select(shift => new WeekEntry(shift.Date, shift.Start, shift.End, "Work", WeekBlockKind.Work)).ToList();

    /// <summary>
    /// An item with a day and a time becomes a block or a marker. Events get a block, an hour long unless
    /// they have an end. Reminders and exams are markers. Anything else, timed or not, belongs in the day's top strip, so this gives null.
    /// </summary>
    public static WeekEntry? ItemEntry(StoredItem item, TimeOnly? end)
    {
        if (item.DueDate is not { } date || item.DueAt is not { } dueAt)
        {
            return null;
        }

        var start = TimeOnly.FromDateTime(dueAt.LocalDateTime);
        if (item.Kind is ItemKind.Reminder or ItemKind.Exam)
        {
            return new WeekEntry(date, start, null, item.Title, WeekBlockKind.Marker, item);
        }

        return item.Kind == ItemKind.Event || ItemGroups.IsScheduled(item)
            ? new WeekEntry(date, start, end ?? start.Add(EventTimes.DefaultLength), item.Title, WeekBlockKind.Event, item)
            : null;
    }

    /// <summary>
    /// A timed calendar occurrence that isn't a deadline (docs/design/general-calendar-plan.md 2.6): a class in the class
    /// color, a shift in the work color, and an appointment or event as an event block, each until its own end, or an
    /// hour when it has none that day. An exam with no length is a marker. A whole-day one gives null, for the strip.
    /// One with no end that stands in for a typed class (<paramref name="standIn"/>, from <see cref="StandIns"/>) is
    /// as long as that class, as it is everywhere else.
    /// </summary>
    public static WeekEntry? CalendarEntry(StoredItem item, ClassOccurrence? standIn = null)
    {
        if (item.DueDate is not { } date || item.DueAt is not { } dueAt)
        {
            return null;
        }

        var start = TimeOnly.FromDateTime(dueAt.LocalDateTime);
        var end = item.EndsAt is { } endsAt && endsAt > dueAt
            ? DateOnly.FromDateTime(endsAt.LocalDateTime) == date ? TimeOnly.FromDateTime(endsAt.LocalDateTime) : TimeOnly.MaxValue
            : standIn is not null && DateOnly.FromDateTime(standIn.Start) == date && standIn.Meeting.End > start ? standIn.Meeting.End
            : (TimeOnly?)null;
        var kind = item.EventType switch
        {
            Calendar.EventType.Class => WeekBlockKind.Class,
            Calendar.EventType.Shift => WeekBlockKind.Work,
            Calendar.EventType.Exam when end is null => WeekBlockKind.Marker,
            _ => WeekBlockKind.Event,
        };

        return kind == WeekBlockKind.Marker
            ? new WeekEntry(date, start, null, item.Title, kind, item)
            : new WeekEntry(date, start, end ?? start.Add(EventTimes.DefaultLength), item.Title, kind, item, item.Course);
    }

    /// <summary>True for a dated item that goes in the top strip rather than the grid.</summary>
    public static bool IsAllDay(StoredItem item) => item.DueDate is not null && ItemEntry(item, null) is null;

    /// <summary>True when an item is on this day: its own, or any day of an all-day event that covers several.</summary>
    public static bool IsOn(StoredItem item, DateOnly date) => item.DueDate is { } first && first <= date && date <= (item.LastDay ?? first);

    /// <summary>
    /// Lays out one day's entries. Entries that overlap, directly or through a chain of others, form a cluster
    /// and share its width: each takes the leftmost column that's free when it starts. A block shorter than
    /// <paramref name="minimumLength"/> is drawn that tall, so it counts as that long here: a block starting under it
    /// goes beside it rather than beneath it. From and To stay the block's real times.
    /// </summary>
    public static IReadOnlyList<PlacedBlock> Place(IEnumerable<WeekEntry> entries, TimeSpan markerLength, TimeSpan minimumLength = default)
    {
        var spans = entries
            .Select(entry => (Entry: entry, Span: Span(entry, markerLength)))
            .OrderBy(item => item.Span.From)
            .ThenByDescending(item => item.Span.To)
            .ThenBy(item => item.Entry.Title, StringComparer.Ordinal)
            .ToList();

        var placed = new List<PlacedBlock>();
        var cluster = new List<(WeekEntry Entry, TimeSpan From, TimeSpan To, int Column)>();
        var columnEnds = new List<TimeSpan>();
        var clusterEnd = TimeSpan.MinValue;

        void Flush()
        {
            placed.AddRange(cluster.Select(item => new PlacedBlock(item.Entry, item.From, item.To, item.Column, columnEnds.Count)));
            cluster.Clear();
            columnEnds.Clear();
        }

        foreach (var (entry, (from, to)) in spans)
        {
            var drawnTo = DrawnEnd(from, to, minimumLength);
            if (cluster.Count > 0 && from >= clusterEnd)
            {
                Flush();
            }

            var column = columnEnds.FindIndex(end => end <= from);
            if (column < 0)
            {
                column = columnEnds.Count;
                columnEnds.Add(drawnTo);
            }
            else
            {
                columnEnds[column] = drawnTo;
            }

            cluster.Add((entry, from, to, column));
            clusterEnd = cluster.Count == 1 || drawnTo > clusterEnd ? drawnTo : clusterEnd;
        }

        Flush();
        return placed;
    }

    /// <summary>The stretch a placed block covers on screen: its own times, or longer when it is drawn at least <paramref name="minimumLength"/> tall.</summary>
    public static (TimeSpan From, TimeSpan To) Drawn(PlacedBlock block, TimeSpan minimumLength) => (block.From, DrawnEnd(block.From, block.To, minimumLength));

    private static TimeSpan DrawnEnd(TimeSpan from, TimeSpan to, TimeSpan minimumLength) => to - from < minimumLength ? from + minimumLength : to;

    /// <summary>
    /// Where a free gap's label goes: the earliest time in the gap with <paramref name="labelLength"/> clear of every
    /// <paramref name="drawn"/> block after it, still inside the gap. A reminder or exam takes no free time, so it can sit
    /// inside a gap, and the label moves below it rather than being written over it. Null when no spot is long enough,
    /// so a short gap, or one a mark fills, shows only its shade.
    /// </summary>
    public static TimeSpan? FreeLabelAt(FreeGap gap, IEnumerable<(TimeSpan From, TimeSpan To)> drawn, TimeSpan labelLength)
    {
        var at = gap.From;
        foreach (var (from, to) in drawn.Where(span => span.To > gap.From && span.From < gap.To).OrderBy(span => span.From))
        {
            if (from >= at + labelLength)
            {
                break;
            }

            if (to > at)
            {
                at = to;
            }
        }

        return at + labelLength <= gap.To ? at : null;
    }

    /// <summary>The gaps between busy stretches inside the window, leaving out any shorter than the minimum.</summary>
    public static IReadOnlyList<FreeGap> FreeGaps(DateOnly date, IEnumerable<(TimeSpan From, TimeSpan To)> busy, TimeSpan windowStart, TimeSpan windowEnd, TimeSpan minimum)
    {
        var gaps = new List<FreeGap>();
        var cursor = windowStart;
        foreach (var (from, to) in busy.Where(span => span.To > windowStart && span.From < windowEnd).OrderBy(span => span.From))
        {
            if (from > cursor)
            {
                Add(cursor, from);
            }

            if (to > cursor)
            {
                cursor = to;
            }
        }

        Add(cursor, windowEnd);
        return gaps;

        void Add(TimeSpan from, TimeSpan to)
        {
            if (to > from && to - from >= minimum)
            {
                gaps.Add(new FreeGap(date, from, to));
            }
        }
    }

    /// <summary>
    /// Builds the week. <paramref name="shown"/> is what the filter and search let through. Free time comes from
    /// <paramref name="busy"/>, which should hold everything with a time whether shown or not, because a class
    /// filtered out of view still fills that hour. Past days get no free time, and today's starts from now.
    /// </summary>
    public static WeekPlan Build(DateOnly start, IEnumerable<WeekEntry> shown, IEnumerable<StoredItem> allDay, IEnumerable<WeekEntry> busy, DateTime now, WeekOptions? options = null)
    {
        options ??= new WeekOptions();
        var shownList = shown.ToList();
        var allDayList = allDay.ToList();
        var busyList = busy.Where(entry => entry.IsBusy).ToList();
        var today = DateOnly.FromDateTime(now);

        var days = Enumerable.Range(0, 7).Select(offset =>
        {
            var date = start.AddDays(offset);
            var blocks = Place(shownList.Where(entry => entry.Date == date), options.MarkerSpan, options.ShortestBlock);

            // An event of several days is in the strip on each of them, dated that day.
            var strip = allDayList.Where(item => IsOn(item, date)).Select(item => item.DueDate == date ? item : item with { DueDate = date }).ToList();

            var windowStart = options.FreeStart;
            if (date == today)
            {
                var rounded = TimeSpan.FromMinutes(Math.Ceiling(now.TimeOfDay.TotalMinutes / 15) * 15);
                windowStart = rounded > windowStart ? rounded : windowStart;
            }

            var free = date < today ? []
                : FreeGaps(date, busyList.Where(entry => entry.Date == date).Select(entry => Span(entry, options.MarkerSpan)), windowStart, options.FreeEnd, options.ShortestFree);
            return new WeekDay(date, blocks, strip, free);
        }).ToList();

        var spans = days.SelectMany(day => day.Blocks).ToList();
        var first = spans.Count == 0 ? options.FirstHour : Math.Min(options.FirstHour, spans.Min(block => (int)block.From.TotalHours));
        var last = spans.Count == 0 ? options.LastHour : Math.Max(options.LastHour, spans.Max(block => (int)Math.Ceiling(block.To.TotalHours)));
        return new WeekPlan(start, days, first, Math.Min(last, 24));
    }

    /// <summary>
    /// How wide each day is drawn, out of <paramref name="width"/> for all of them. Days are the same width while every
    /// block has <paramref name="readable"/> to itself. A day whose blocks side by side
    /// (<paramref name="sideBySide"/>, 1 for a day with none) would be narrower than that takes the room it needs from
    /// the other days, which never go under <paramref name="minimum"/>; when they can't spare enough, the crowded days
    /// split what there is, more to the one with more side by side. With every day crowded, or no room to give, the
    /// days stay even.
    /// </summary>
    public static double[] DayShares(IReadOnlyList<int> sideBySide, double width, double readable, double minimum)
    {
        var count = sideBySide.Count;
        var even = width > 0 ? width / count : 1;
        var shares = Enumerable.Repeat(even, count).ToArray();
        var wants = sideBySide.Select(columns => columns * readable).ToArray();
        var crowded = Enumerable.Range(0, count).Where(day => sideBySide[day] > 1 && wants[day] > even).ToList();
        var others = count - crowded.Count;
        if (width <= 0 || crowded.Count == 0 || others == 0 || even <= minimum)
        {
            return shares;
        }

        var wanted = crowded.Sum(day => wants[day]);
        var left = (width - wanted) / others;
        if (left >= minimum)
        {
            crowded.ForEach(day => shares[day] = wants[day]);
        }
        else
        {
            // Each crowded day starts from an even share and they split the rest by how much more each asked for.
            left = minimum;
            var spare = width - others * minimum - crowded.Count * even;
            var asked = crowded.Sum(day => wants[day] - even);
            crowded.ForEach(day => shares[day] = even + spare * (wants[day] - even) / asked);
        }

        foreach (var day in Enumerable.Range(0, count).Except(crowded))
        {
            shares[day] = left;
        }

        return shares;
    }

    private static (TimeSpan From, TimeSpan To) Span(WeekEntry entry, TimeSpan markerLength)
    {
        var from = entry.Start.ToTimeSpan();
        var to = entry.End is not { } end ? from + markerLength
            : end > entry.Start ? end.ToTimeSpan()
            : EndOfDay;
        return (from, to > EndOfDay ? EndOfDay : to);
    }
}
