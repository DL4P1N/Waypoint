namespace Waypoint.Core.Schedule;

/// <summary>One stretch of work on a day, in local time.</summary>
public sealed record WorkShift(DateOnly Date, TimeOnly Start, TimeOnly End, int CommuteMinutes = WorkShift.DefaultCommuteMinutes)
{
    public const int DefaultCommuteMinutes = 15;

    private static readonly TimeOnly Noon = new(12, 0);

    /// <summary>The calendar it was read from, for how a pay estimate was worked out, or null for typed hours.</summary>
    public string? Calendar { get; init; }

    public DateTime Starts => Date.ToDateTime(Start);

    /// <summary>One that ends at or before the time it starts runs past midnight.</summary>
    public DateTime Ends => (End > Start ? Date : Date.AddDays(1)).ToDateTime(End);

    public DateTime LeaveAt => Starts.AddMinutes(-CommuteMinutes);

    /// <summary>Working from home: no commute, so there is nothing to leave for.</summary>
    public bool IsRemote => CommuteMinutes == 0;

    public bool IsMorning => Start < Noon;

    /// <summary>Every shift that can touch <paramref name="today"/> or tomorrow, starting with yesterday's, since a night shift ends the next morning.</summary>
    public static List<WorkShift> Around(DateOnly today, Func<DateOnly, IEnumerable<WorkShift>> on) => Enumerable.Range(-1, 3).SelectMany(offset => on(today.AddDays(offset))).ToList();
}
