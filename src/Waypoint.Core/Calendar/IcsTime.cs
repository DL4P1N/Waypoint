using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using Waypoint.Core.Platform;

namespace Waypoint.Core.Calendar;

/// <summary>How a date or time in a calendar was written.</summary>
internal enum IcsForm
{
    /// <summary><c>20261218</c>: a whole day, with no time and no zone.</summary>
    Day,

    /// <summary><c>20261218T174500Z</c>: a moment in UTC.</summary>
    Utc,

    /// <summary><c>TZID=America/Chicago:20261218T090000</c>, read in that zone (or a fallback when it's unknown).</summary>
    Zoned,

    /// <summary><c>20261218T090000</c> with no zone, read in X-WR-TIMEZONE or the device's zone.</summary>
    Floating,
}

/// <summary>
/// A start, end or repeat date as the calendar wrote it. Times keep the zone they are read in, so repeats are worked
/// out on the wall clock of the event's own zone.
/// </summary>
/// <param name="Local">The date, or the wall-clock time in <paramref name="Zone"/>.</param>
/// <param name="Zone">The zone a time is read in: UTC for a Z time. Null for a whole day.</param>
internal readonly partial record struct IcsTime(IcsForm Form, DateTime Local, TimeZoneInfo? Zone)
{
    public bool IsDay => Form == IcsForm.Day;

    public DateOnly Date => DateOnly.FromDateTime(Local);

    /// <summary>The moment a time names. A time in a gap moves forward by the gap, and one that happens twice takes the earlier.</summary>
    public DateTimeOffset Instant => IsDay
        ? throw new InvalidOperationException("A whole day has no single moment.")
        : IcsZones.ToInstant(Local, Zone!);

    /// <summary>When it starts. A whole day starts at midnight in the device's zone.</summary>
    public DateTimeOffset StartInstant(TimeZoneInfo deviceZone) =>
        IsDay ? IcsZones.ToInstant(Local.Date, deviceZone) : Instant;

    /// <summary>The same time of day on another date, in the same zone and form.</summary>
    public IcsTime OnDate(DateOnly date) => this with { Local = date.ToDateTime(TimeOnly.FromTimeSpan(Local.TimeOfDay)) };

    /// <summary>A moment written in this time's zone and form, for keys and RDATEs.</summary>
    public IcsTime SameForm(DateTimeOffset instant) => this with { Local = IcsZones.WallClock(instant, Zone!) };

    /// <summary>As RECURRENCE-ID writes it: <c>yyyyMMdd</c>, <c>yyyyMMddTHHmmssZ</c> or <c>yyyyMMddTHHmmss</c>.</summary>
    public string Key => Form switch
    {
        IcsForm.Day => Local.ToString("yyyyMMdd", CultureInfo.InvariantCulture),
        IcsForm.Utc => Local.ToString("yyyyMMdd'T'HHmmss'Z'", CultureInfo.InvariantCulture),
        _ => Local.ToString("yyyyMMdd'T'HHmmss", CultureInfo.InvariantCulture),
    };

    public static IcsTime OnDay(DateOnly date) => new(IcsForm.Day, date.ToDateTime(TimeOnly.MinValue), null);

    /// <summary>Eight digits: a whole day, whatever VALUE says.</summary>
    internal static DateOnly? ParseDate(string text) =>
        DateOnlyPattern().IsMatch(text) && DateOnly.TryParseExact(text, "yyyyMMdd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date)
            ? date
            : null;

    /// <summary>A date and time with an optional Z, as <c>yyyyMMddTHHmmss</c>.</summary>
    internal static (DateTime Local, bool Utc)? ParseDateTime(string text)
    {
        var match = DateTimePattern().Match(text);
        if (!match.Success
            || !DateTime.TryParseExact(match.Groups[1].Value, "yyyyMMdd'T'HHmmss", CultureInfo.InvariantCulture, DateTimeStyles.None, out var local))
        {
            return null;
        }

        return (local, match.Groups[2].Value.Length > 0);
    }

    [GeneratedRegex("^[0-9]{8}$")]
    private static partial Regex DateOnlyPattern();

    [GeneratedRegex("^([0-9]{8}T[0-9]{6})(Z?)$")]
    private static partial Regex DateTimePattern();
}

/// <summary>Finds zones by the names calendars use, and turns wall-clock times into moments the way java.time does.</summary>
internal static class IcsZones
{
    private static readonly Lazy<IReadOnlyDictionary<string, string>> PackedWindowsNames = new(() =>
    {
        using var json = JsonDocument.Parse(SharedCalendarFiles.Read("windows-zones.json"));
        return json.RootElement.GetProperty("zones").EnumerateObject().ToDictionary(zone => zone.Name, zone => zone.Value.GetString()!, StringComparer.Ordinal);
    });

    /// <summary>Windows zone names, as Outlook writes them, to IANA names: the shared windows-zones.json.</summary>
    public static IReadOnlyDictionary<string, string> WindowsNames => PackedWindowsNames.Value;

    /// <summary>
    /// A zone from a TZID: an IANA name (America/Chicago), a Windows name (Eastern Standard Time, from Outlook), or
    /// either behind a path such as <c>/mozilla.org/20050126_1/America/New_York</c>. Null when none of those is known.
    /// </summary>
    public static TimeZoneInfo? Find(string tzid, IReadOnlyDictionary<string, string>? windowsNames = null)
    {
        windowsNames ??= WindowsNames;
        var candidates = new List<string> { tzid };
        if (tzid.StartsWith('/'))
        {
            var parts = tzid.Split('/', StringSplitOptions.RemoveEmptyEntries);
            for (var skip = 0; skip < parts.Length; skip++)
            {
                candidates.Add(string.Join('/', parts[skip..]));
            }
        }

        foreach (var candidate in candidates)
        {
            if (Iana(candidate) is { } zone)
            {
                return zone;
            }

            if (windowsNames.TryGetValue(candidate, out var mapped) && Iana(mapped) is { } fromWindows)
            {
                return fromWindows;
            }
        }

        return null;
    }

    /// <summary>
    /// An IANA name. A name with a space is a Windows name, which only the shared list maps, so the PC and the phone
    /// know the same names.
    /// </summary>
    private static TimeZoneInfo? Iana(string name) =>
        string.IsNullOrWhiteSpace(name) || name.Contains(' ') ? null : TimeZones.Find(name);

    /// <summary>
    /// The moment a wall-clock time names in a zone. A time skipped by a clock change moves forward by the gap
    /// (2:30 AM on the spring-forward night is 3:30 AM). A time that happens twice takes <paramref name="preferred"/>
    /// when it's one of the two offsets, else the earlier moment.
    /// </summary>
    public static DateTimeOffset ToInstant(DateTime wallClock, TimeZoneInfo zone, TimeSpan? preferred = null)
    {
        var local = DateTime.SpecifyKind(wallClock, DateTimeKind.Unspecified);
        if (zone.IsInvalidTime(local))
        {
            // In a gap the time is read with the offset from before the change, which moves it forward by the gap.
            return new DateTimeOffset(local, zone.GetUtcOffset(local.AddDays(-1)));
        }

        if (zone.IsAmbiguousTime(local))
        {
            var offsets = zone.GetAmbiguousTimeOffsets(local);
            return new DateTimeOffset(local, preferred is { } offset && offsets.Contains(offset) ? offset : offsets.Max());
        }

        return new DateTimeOffset(local, zone.GetUtcOffset(local));
    }

    /// <summary>The wall-clock time a moment shows in a zone.</summary>
    public static DateTime WallClock(DateTimeOffset instant, TimeZoneInfo zone) =>
        DateTime.SpecifyKind(TimeZoneInfo.ConvertTime(instant, zone).DateTime, DateTimeKind.Unspecified);
}

/// <summary>
/// A DURATION such as <c>PT1H30M</c>, <c>P1D</c> or <c>P1W</c>. Days follow the wall clock; hours and less are real
/// elapsed time. A negative one counts as no length.
/// </summary>
internal readonly partial record struct IcsDuration(long Days, long Seconds)
{
    public static IcsDuration? Parse(string text)
    {
        var match = Pattern().Match(text.Trim().ToUpperInvariant());
        if (!match.Success)
        {
            return null;
        }

        if (match.Groups[1].Value == "-")
        {
            return new IcsDuration(0, 0);
        }

        long Part(int index) => long.TryParse(match.Groups[index].Value, NumberStyles.None, CultureInfo.InvariantCulture, out var value) ? value : 0;
        return new IcsDuration((Part(2) * 7) + Part(3), (Part(4) * 3600) + (Part(5) * 60) + Part(6));
    }

    [GeneratedRegex("^([+-])?P(?:([0-9]+)W)?(?:([0-9]+)D)?(?:T(?:([0-9]+)H)?(?:([0-9]+)M)?(?:([0-9]+)S)?)?$")]
    private static partial Regex Pattern();
}
