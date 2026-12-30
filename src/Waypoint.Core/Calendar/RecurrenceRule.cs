using System.Globalization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Calendar;

/// <summary>How often an RRULE steps. SECONDLY to HOURLY aren't supported.</summary>
internal enum RecurrenceFrequency
{
    Daily,
    Weekly,
    Monthly,
    Yearly,
}

/// <summary>One BYDAY entry: a weekday, with an optional position such as 2 in <c>2TU</c> or -1 in <c>-1FR</c>.</summary>
internal readonly record struct ByDay(int? Position, DayOfWeek Day);

/// <summary>
/// The part of an RRULE Waypoint reads: FREQ DAILY to YEARLY, INTERVAL, COUNT, UNTIL, WKST, BYDAY (with positions for
/// MONTHLY and YEARLY), BYMONTHDAY (negative too), BYMONTH and BYSETPOS. BYHOUR, BYMINUTE and BYSECOND are left out
/// when they only repeat DTSTART's time. <see cref="Supported"/> is false when the rule has a part Waypoint can't read
/// (BYWEEKNO, BYYEARDAY, another BYHOUR, BYMINUTE or BYSECOND, or SECONDLY to HOURLY): then only the first occurrence
/// is kept. <see cref="Until"/> is the raw UNTIL value, read against the series by the parser.
/// <para>The phone's RecurrenceRule.kt works the same way, step for step, so both give the same dates.</para>
/// </summary>
internal sealed partial record RecurrenceRule(
    RecurrenceFrequency Frequency,
    int Interval = 1,
    int? Count = null,
    string? Until = null,
    DayOfWeek WeekStart = DayOfWeek.Monday,
    IReadOnlyList<ByDay>? ByDays = null,
    IReadOnlyList<int>? ByMonthDays = null,
    IReadOnlyList<int>? ByMonths = null,
    IReadOnlyList<int>? BySetPositions = null,
    bool Supported = true)
{
    /// <summary>A safety stop for rules that never make a date, such as BYMONTHDAY=30;BYMONTH=2.</summary>
    private const long MostPeriods = 100_000;

    private static readonly HashSet<string> UnsupportedParts = ["BYWEEKNO", "BYYEARDAY"];

    private static readonly Dictionary<string, DayOfWeek> Weekdays = new(StringComparer.Ordinal)
    {
        ["MO"] = DayOfWeek.Monday,
        ["TU"] = DayOfWeek.Tuesday,
        ["WE"] = DayOfWeek.Wednesday,
        ["TH"] = DayOfWeek.Thursday,
        ["FR"] = DayOfWeek.Friday,
        ["SA"] = DayOfWeek.Saturday,
        ["SU"] = DayOfWeek.Sunday,
    };

    public IReadOnlyList<ByDay> ByDay => ByDays ?? [];

    public IReadOnlyList<int> ByMonthDay => ByMonthDays ?? [];

    public IReadOnlyList<int> ByMonth => ByMonths ?? [];

    /// <summary>Which of a period's dates count, from the first (1) or the last (-1). All of them when empty.</summary>
    public IReadOnlyList<int> BySetPos => BySetPositions ?? [];

    /// <summary>Reads an RRULE value. A FREQ Waypoint can't read gives an unsupported rule, which keeps the first occurrence.</summary>
    /// <param name="time">DTSTART's time of day. Null for a whole day, which has no hour for BYHOUR to change.</param>
    public static RecurrenceRule Parse(string text, TimeOnly? time = null)
    {
        var parts = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var part in text.Split(';'))
        {
            var equals = part.IndexOf('=');
            if (equals > 0)
            {
                parts[part[..equals].Trim().ToUpperInvariant()] = part[(equals + 1)..].Trim();
            }
        }

        RecurrenceFrequency? frequency = parts.GetValueOrDefault("FREQ")?.ToUpperInvariant() switch
        {
            "DAILY" => RecurrenceFrequency.Daily,
            "WEEKLY" => RecurrenceFrequency.Weekly,
            "MONTHLY" => RecurrenceFrequency.Monthly,
            "YEARLY" => RecurrenceFrequency.Yearly,
            _ => null,
        };
        var until = parts.GetValueOrDefault("UNTIL");
        var interval = Integer(parts.GetValueOrDefault("INTERVAL")) is { } step && step > 0 ? step : 1;
        var count = Integer(parts.GetValueOrDefault("COUNT")) is { } times && times > 0 ? times : (int?)null;
        if (frequency is not { } freq)
        {
            return new RecurrenceRule(RecurrenceFrequency.Daily, interval, count, until, Supported: false);
        }

        var supported = !parts.Keys.Any(UnsupportedParts.Contains);

        List<int> Numbers(string name)
        {
            var numbers = new List<int>();
            if (parts.GetValueOrDefault(name) is not { } list)
            {
                return numbers;
            }

            foreach (var entry in list.Split(','))
            {
                if (Integer(entry.Trim()) is { } number)
                {
                    numbers.Add(number);
                }
                else
                {
                    supported = false;
                }
            }

            return numbers;
        }

        if (time is { } own)
        {
            var sameTime = Numbers("BYHOUR").All(hour => hour == own.Hour)
                & Numbers("BYMINUTE").All(minute => minute == own.Minute)
                & Numbers("BYSECOND").All(second => second == own.Second);
            supported &= sameTime;
        }

        var byDay = new List<ByDay>();
        if (parts.GetValueOrDefault("BYDAY") is { } days)
        {
            foreach (var entry in days.Split(','))
            {
                var match = ByDayPattern().Match(entry.Trim().ToUpperInvariant());
                if (!match.Success)
                {
                    supported = false;
                    continue;
                }

                int? position = match.Groups[1].Value is { Length: > 0 } written ? int.Parse(written.TrimStart('+'), NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture) : null;

                // A position only means something for MONTHLY and YEARLY.
                var kept = freq is RecurrenceFrequency.Monthly or RecurrenceFrequency.Yearly ? position : null;
                if (kept == 0)
                {
                    supported = false;
                    continue;
                }

                byDay.Add(new ByDay(kept, Weekdays[match.Groups[2].Value]));
            }
        }

        var byMonthDay = Numbers("BYMONTHDAY").Where(day => day != 0 && day is >= -31 and <= 31).Distinct().ToList();
        var byMonth = Numbers("BYMONTH").Where(month => month is >= 1 and <= 12).Distinct().ToList();
        var bySetPos = Numbers("BYSETPOS").Distinct().ToList();
        supported &= !bySetPos.Contains(0);
        var weekStart = Weekdays.TryGetValue(parts.GetValueOrDefault("WKST")?.ToUpperInvariant() ?? "", out var first) ? first : DayOfWeek.Monday;
        return new RecurrenceRule(freq, interval, count, until, weekStart, byDay.Distinct().ToList(), byMonthDay, byMonth, bySetPos, supported);
    }

    /// <summary>
    /// True when a rule with a COUNT has surely used it up before <paramref name="day"/>, at one date or more a period.
    /// Only for a rule that can't be read, to tell whether that still matters.
    /// </summary>
    public bool CountedOutBefore(DateOnly start, DateOnly day) => Count is { } count
        && start.DayNumber + ((long)count * Interval * Frequency switch
        {
            RecurrenceFrequency.Daily => 1,
            RecurrenceFrequency.Weekly => 7,
            RecurrenceFrequency.Monthly => 31,
            _ => 366,
        }) < day.DayNumber;

    /// <summary>An integer as Kotlin's toIntOrNull reads it: an optional sign, then digits only.</summary>
    private static int? Integer(string? text) =>
        text is { Length: > 0 } && int.TryParse(text, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var value) ? value : null;

    /// <summary>
    /// The dates this rule makes from <paramref name="start"/>, in order, starting with <paramref name="start"/>
    /// itself (DTSTART is always the first occurrence, as RFC 5545 says). <paramref name="accept"/> gets each date and
    /// returns false to stop. Stepping also stops once a period begins after <paramref name="lastDate"/>.
    /// <para>
    /// <paramref name="skipTo"/> lets a rule with no COUNT skip whole periods that end before it, so a weekly class
    /// from years ago isn't walked week by week. Those dates would be outside the window anyway, and UNTIL only ever
    /// stops a rule later, so the dates given from there on are the same.
    /// </para>
    /// <paramref name="spend"/> hears how much work each period takes before it's done, and may throw to stop.
    /// </summary>
    public void Dates(DateOnly start, DateOnly lastDate, Func<DateOnly, bool> accept, DateOnly? skipTo = null, Action<long>? spend = null)
    {
        var firstPeriod = Count is null && skipTo is { } skip ? FirstPeriod(start, skip) : 0;
        if (firstPeriod == 0 && !accept(start))
        {
            return;
        }

        if (!Supported)
        {
            return;
        }

        var weekZero = start.AddDays(-(((int)start.DayOfWeek - (int)WeekStart + 7) % 7));
        long step = Math.Max(1, Interval);

        // A year tries each BYDAY or BYMONTHDAY entry about 50 times.
        var cost = 1 + ((ByDay.Count + ByMonthDay.Count) * (Frequency == RecurrenceFrequency.Yearly ? 50L : 1L));
        for (var period = firstPeriod; period < firstPeriod + MostPeriods; period++)
        {
            spend?.Invoke(cost);
            DateOnly first;
            IEnumerable<DateOnly> candidates;
            try
            {
                switch (Frequency)
                {
                    case RecurrenceFrequency.Daily:
                        first = start.AddDays(checked((int)(period * step)));
                        candidates = MatchesFilters(first, weekdays: true) ? [first] : [];
                        break;
                    case RecurrenceFrequency.Weekly:
                    {
                        first = weekZero.AddDays(checked((int)(period * step * 7)));
                        IReadOnlyList<DayOfWeek> days = ByDay.Count > 0 ? ByDay.Select(entry => entry.Day).ToList() : [start.DayOfWeek];
                        var week = first;
                        candidates = Enumerable.Range(0, 7).Select(offset => week.AddDays(offset))
                            .Where(date => days.Contains(date.DayOfWeek) && MatchesFilters(date, weekdays: false))
                            .ToList();
                        break;
                    }

                    case RecurrenceFrequency.Monthly:
                    {
                        var months = checked((start.Year * 12L) + start.Month - 1 + (period * step));
                        var year = (int)(months / 12);
                        var month = (int)(months % 12) + 1;
                        if (year > 9999)
                        {
                            return;
                        }

                        first = new DateOnly(year, month, 1);
                        candidates = ByMonth.Count == 0 || ByMonth.Contains(month) ? MonthDates(year, month, start) : [];
                        break;
                    }

                    default:
                    {
                        var year = start.Year + (period * step);
                        if (year > 9999)
                        {
                            return;
                        }

                        first = new DateOnly((int)year, 1, 1);
                        candidates = YearDates((int)year, start);
                        break;
                    }
                }
            }
            catch (Exception exception) when (exception is OverflowException or ArgumentOutOfRangeException)
            {
                return;
            }

            if (first > lastDate)
            {
                return;
            }

            foreach (var date in AtPositions(candidates.Distinct().Order().ToList()))
            {
                if (date > start && !accept(date))
                {
                    return;
                }
            }
        }
    }

    /// <summary>The first period that can reach <paramref name="skipTo"/>, never past it.</summary>
    private long FirstPeriod(DateOnly start, DateOnly skipTo)
    {
        if (skipTo <= start)
        {
            return 0;
        }

        long step = Math.Max(1, Interval);
        var weekZero = start.AddDays(-(((int)start.DayOfWeek - (int)WeekStart + 7) % 7));
        var periods = Frequency switch
        {
            RecurrenceFrequency.Daily => (skipTo.DayNumber - start.DayNumber) / step,
            RecurrenceFrequency.Weekly => (skipTo.DayNumber - weekZero.DayNumber) / 7 / step,
            RecurrenceFrequency.Monthly => ((skipTo.Year * 12L) + skipTo.Month - (start.Year * 12L) - start.Month) / step,
            _ => (skipTo.Year - start.Year) / step,
        };

        // A step back keeps a period that straddles skipTo.
        return Math.Max(0, periods - 1);
    }

    private bool MatchesFilters(DateOnly date, bool weekdays)
    {
        if (ByMonth.Count > 0 && !ByMonth.Contains(date.Month))
        {
            return false;
        }

        if (ByMonthDay.Count > 0 && !ByMonthDay.Any(day => DayMatches(date, day)))
        {
            return false;
        }

        return !weekdays || ByDay.Count == 0 || ByDay.Any(entry => entry.Day == date.DayOfWeek);
    }

    private static bool DayMatches(DateOnly date, int monthDay)
    {
        var length = DateTime.DaysInMonth(date.Year, date.Month);
        return date.Day == (monthDay > 0 ? monthDay : length + 1 + monthDay);
    }

    /// <summary>The dates in one month from BYDAY and BYMONTHDAY, or DTSTART's day of the month when neither is given.</summary>
    private List<DateOnly> MonthDates(int year, int month, DateOnly start)
    {
        var length = DateTime.DaysInMonth(year, month);
        if (ByDay.Count > 0)
        {
            var days = new List<DateOnly>();
            foreach (var entry in ByDay)
            {
                var all = new List<DateOnly>();
                var firstOfMonth = new DateOnly(year, month, 1);
                for (var date = firstOfMonth.AddDays(((int)entry.Day - (int)firstOfMonth.DayOfWeek + 7) % 7); date.Month == month && date.Year == year; date = date.AddDays(7))
                {
                    all.Add(date);
                }

                days.AddRange(Positioned(all, entry.Position));
            }

            return ByMonthDay.Count == 0 ? days : days.Where(date => ByMonthDay.Any(day => DayMatches(date, day))).ToList();
        }

        var numbers = ByMonthDay.Count > 0 ? ByMonthDay.Select(day => day > 0 ? day : length + 1 + day) : [start.Day];
        return numbers.Where(day => day >= 1 && day <= length).Select(day => new DateOnly(year, month, day)).ToList();
    }

    private List<DateOnly> YearDates(int year, DateOnly start)
    {
        if (ByMonth.Count > 0)
        {
            return ByMonth.Where(month => month is >= 1 and <= 12).SelectMany(month => MonthDates(year, month, start)).ToList();
        }

        if (ByDay.Count > 0 && ByMonthDay.Count == 0)
        {
            var days = new List<DateOnly>();
            foreach (var entry in ByDay)
            {
                var all = new List<DateOnly>();
                var newYear = new DateOnly(year, 1, 1);
                for (var date = newYear.AddDays(((int)entry.Day - (int)newYear.DayOfWeek + 7) % 7); date.Year == year; date = date.AddDays(7))
                {
                    all.Add(date);
                }

                days.AddRange(Positioned(all, entry.Position));
            }

            return days;
        }

        if (ByMonthDay.Count > 0)
        {
            return Enumerable.Range(1, 12).SelectMany(month => MonthDates(year, month, start)).ToList();
        }

        return start.Day <= DateTime.DaysInMonth(year, start.Month) ? [new DateOnly(year, start.Month, start.Day)] : [];
    }

    /// <summary>The dates BYSETPOS keeps out of one period's, still in order.</summary>
    private IEnumerable<DateOnly> AtPositions(List<DateOnly> dates) => BySetPos.Count == 0
        ? dates
        : dates.Where((_, index) => BySetPos.Contains(index + 1) || BySetPos.Contains(index - dates.Count));

    private static IEnumerable<DateOnly> Positioned(List<DateOnly> all, int? position) => position switch
    {
        null => all,
        > 0 => position.Value <= all.Count ? [all[position.Value - 1]] : [],
        _ => all.Count + position.Value >= 0 ? [all[all.Count + position.Value]] : [],
    };

    [GeneratedRegex("^([+-]?[0-9]{1,2})?(MO|TU|WE|TH|FR|SA|SU)$")]
    private static partial Regex ByDayPattern();
}
