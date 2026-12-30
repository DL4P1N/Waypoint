using System.Globalization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Calendar;

/// <summary>
/// One VTIMEZONE block: a zone's name, and its STANDARD and DAYLIGHT parts, each saying when the clocks change and to
/// what. Only read for a name Waypoint doesn't know, since a known zone's own rules are better. The phone's
/// IcsZoneRules.kt works the same way.
/// </summary>
internal sealed partial class IcsZoneRules
{
    /// <summary>The rules are checked this far on both sides of the window, so a yearly change is always among them.</summary>
    private const int DaysAround = 200;

    public string Name { get; set; } = "";

    public List<IcsComponent> Parts { get; } = [];

    /// <summary>One time the clocks change, in UTC, with the offsets from UTC before and after it in minutes.</summary>
    private readonly record struct Change(DateTime At, int Before, int After);

    /// <summary>
    /// The zone these rules describe from <paramref name="from"/> to <paramref name="to"/>: a fixed offset, or the first
    /// zone in <paramref name="known"/> whose clocks do the same all that time. Null when the block has more in it than
    /// plain offsets with yearly rules, or no known zone does the same.
    /// </summary>
    public TimeZoneInfo? Find(DateTimeOffset from, DateTimeOffset to, IEnumerable<string> known, Action<long> spend)
    {
        var first = from.UtcDateTime.AddDays(-DaysAround);
        var last = to.UtcDateTime.AddDays(DaysAround);
        if (Changes(first, last, spend) is not { Count: > 0 } changes)
        {
            return null;
        }

        // Each week, and just before and after each change.
        var moments = new List<DateTime>();
        for (var at = first; at <= last; at = at.AddDays(7))
        {
            moments.Add(at);
        }

        foreach (var change in changes.Where(change => change.At > first && change.At < last))
        {
            moments.Add(change.At.AddMinutes(-1));
            moments.Add(change.At);
        }

        var expected = moments.Select(at => OffsetAt(changes, at)).ToList();
        if (expected.Distinct().Count() == 1)
        {
            return IcsZones.AtOffset(expected[0]);
        }

        foreach (var name in known.Distinct())
        {
            spend(moments.Count);
            if (IcsZones.Iana(name) is { } zone
                && !moments.Where((at, index) => zone.GetUtcOffset(new DateTimeOffset(at, TimeSpan.Zero)) != TimeSpan.FromMinutes(expected[index])).Any())
            {
                return zone;
            }
        }

        return null;
    }

    private static int OffsetAt(List<Change> changes, DateTime at)
    {
        var index = changes.FindLastIndex(change => change.At <= at);
        return index < 0 ? changes[0].Before : changes[index].After;
    }

    /// <summary>Every change that matters between the two, soonest first, or null when a part can't be read.</summary>
    private List<Change>? Changes(DateTime first, DateTime last, Action<long> spend)
    {
        var changes = new List<Change>();
        foreach (var part in Parts)
        {
            if (IcsTime.ParseDateTime(part.Value("DTSTART")?.Trim() ?? "") is not { } start
                || start.Local.Year < 1000
                || Offset(part.Value("TZOFFSETFROM")) is not { } before
                || Offset(part.Value("TZOFFSETTO")) is not { } after)
            {
                return null;
            }

            void Add(DateTime local) => changes.Add(new Change(local.AddMinutes(-before), before, after));
            if (part.Value("RRULE")?.Trim() is not { Length: > 0 } text)
            {
                Add(start.Local);
            }
            else
            {
                var rule = RecurrenceRule.Parse(text, TimeOnly.FromDateTime(start.Local));
                (DateTime Local, bool Utc)? until = null;
                if (rule.Until is { } written)
                {
                    until = IcsTime.ParseDate(written) is { } day ? (day.ToDateTime(new TimeOnly(23, 59, 59)), false) : IcsTime.ParseDateTime(written);
                    if (until is null)
                    {
                        return null;
                    }
                }

                if (!rule.Supported || rule.Frequency != RecurrenceFrequency.Yearly || rule.Count is not null)
                {
                    return null;
                }

                // Rules that ended keep their last change, which can be the one still in force.
                var from = until is { } end && end.Local < first ? end.Local : first;
                rule.Dates(DateOnly.FromDateTime(start.Local), DateOnly.FromDateTime(last), date =>
                {
                    var local = date.ToDateTime(TimeOnly.FromDateTime(start.Local));
                    if (until is { } stop && (stop.Utc ? local.AddMinutes(-before) : local) > stop.Local)
                    {
                        return false;
                    }

                    Add(local);
                    return true;
                }, DateOnly.FromDateTime(from).AddDays(-400), spend);
            }

            foreach (var value in part.All("RDATE").SelectMany(property => property.Value.Split(',')))
            {
                spend(1);
                if (IcsTime.ParseDateTime(value.Trim()) is not { } added || added.Local.Year < 1000)
                {
                    return null;
                }

                Add(added.Local);
            }
        }

        return changes.OrderBy(change => change.At).ToList();
    }

    /// <summary>TZOFFSETFROM or TZOFFSETTO, such as -0500, in minutes.</summary>
    private static int? Offset(string? text)
    {
        var match = OffsetPattern().Match(text?.Trim() ?? "");
        if (!match.Success)
        {
            return null;
        }

        int Part(int group) => int.Parse(match.Groups[group].Value, NumberStyles.None, CultureInfo.InvariantCulture);
        var minutes = (Part(2) * 60) + Part(3);
        return Part(3) > 59 || minutes > 14 * 60 ? null : match.Groups[1].Value == "-" ? -minutes : minutes;
    }

    [GeneratedRegex("^([+-])([0-9]{2})([0-9]{2})(?:00)?$")]
    private static partial Regex OffsetPattern();
}
