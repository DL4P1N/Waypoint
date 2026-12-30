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

    /// <summary>
    /// Eight digits: a whole day, whatever VALUE says. A day past the month's end, such as April 31, is its last day,
    /// as the phone's IcsDates.kt reads it.
    /// </summary>
    internal static DateOnly? ParseDate(string text)
    {
        if (!DateOnlyPattern().IsMatch(text))
        {
            return null;
        }

        var (year, month, day) = (Number(text, 0, 4), Number(text, 4, 2), Number(text, 6, 2));
        return year < 1 || month is < 1 or > 12 || day is < 1 or > 31
            ? null
            : new DateOnly(year, month, Math.Min(day, DateTime.DaysInMonth(year, month)));
    }

    /// <summary>A date and time with an optional Z, as <c>yyyyMMddTHHmmss</c>. 24:00:00 is midnight at the end of the day.</summary>
    internal static (DateTime Local, bool Utc)? ParseDateTime(string text)
    {
        if (!DateTimePattern().IsMatch(text) || ParseDate(text[..8]) is not { } date)
        {
            return null;
        }

        var (hour, minute, second) = (Number(text, 9, 2), Number(text, 11, 2), Number(text, 13, 2));
        var endOfDay = hour == 24 && minute == 0 && second == 0 && date < DateOnly.MaxValue;
        if ((hour > 23 && !endOfDay) || minute > 59 || second > 59)
        {
            return null;
        }

        return (endOfDay ? date.AddDays(1).ToDateTime(TimeOnly.MinValue) : date.ToDateTime(new TimeOnly(hour, minute, second)), text.EndsWith('Z'));
    }

    private static int Number(string text, int start, int length) => int.Parse(text.AsSpan(start, length), NumberStyles.None, CultureInfo.InvariantCulture);

    [GeneratedRegex("^[0-9]{8}$")]
    private static partial Regex DateOnlyPattern();

    [GeneratedRegex("^[0-9]{8}T[0-9]{6}Z?$")]
    private static partial Regex DateTimePattern();
}

/// <summary>Finds zones by the names calendars use, and turns wall-clock times into moments the way java.time does.</summary>
internal static partial class IcsZones
{
    private static readonly Lazy<IReadOnlyDictionary<string, string>> PackedWindowsNames = new(() =>
    {
        using var json = JsonDocument.Parse(SharedCalendarFiles.Read("windows-zones.json"));
        return json.RootElement.GetProperty("zones").EnumerateObject().ToDictionary(zone => zone.Name, zone => zone.Value.GetString()!, StringComparer.Ordinal);
    });

    /// <summary>Windows zone names, as Outlook writes them, to IANA names: the shared windows-zones.json.</summary>
    public static IReadOnlyDictionary<string, string> WindowsNames => PackedWindowsNames.Value;

    /// <summary>
    /// A zone from a TZID: an IANA name (America/Chicago), a name from windows-zones.json (Eastern Standard Time, from
    /// Outlook, or Eastern Time (US &amp; Canada)), an offset (GMT-0500), or any of those behind a path such as
    /// <c>/mozilla.org/20050126_1/America/New_York</c>. Null when none of those is known.
    /// </summary>
    public static TimeZoneInfo? Find(string tzid, IReadOnlyDictionary<string, string>? windowsNames = null)
    {
        windowsNames ??= WindowsNames;
        var name = tzid.Trim().Trim('"').Trim();
        if (name.StartsWith(MicrosoftZone, StringComparison.OrdinalIgnoreCase))
        {
            // The other one, tzone://Microsoft/Custom, only means something with the file's own rules.
            return name[MicrosoftZone.Length..].Equals("Utc", StringComparison.OrdinalIgnoreCase) ? TimeZoneInfo.Utc : null;
        }

        var candidates = new List<string> { name };
        if (name.StartsWith('/'))
        {
            var parts = name.Split('/', StringSplitOptions.RemoveEmptyEntries);
            for (var skip = 0; skip < parts.Length; skip++)
            {
                candidates.Add(string.Join('/', parts[skip..]));
            }
        }

        foreach (var candidate in candidates)
        {
            // A short name is only what the shared list says: what else a system knows them as differs, and IST or BST
            // is more than one zone.
            var zone = IsShort(candidate) ? null : AtOffset(candidate) ?? Iana(candidate);
            if (zone is not null)
            {
                return zone;
            }

            var listed = IsShort(candidate) ? candidate.ToUpperInvariant() : ShownOffset().Replace(candidate, "");
            if (windowsNames.TryGetValue(listed, out var mapped) && Iana(mapped) is { } fromList)
            {
                return fromList;
            }
        }

        return null;
    }

    private const string MicrosoftZone = "tzone://Microsoft/";

    /// <summary>EST, UTC, NZ or Z. A file's own rules for one come before the shared list, since EST can be a place that never changes its clocks.</summary>
    public static bool IsShort(string name) => ShortName().IsMatch(name);

    /// <summary>A zone that is always this far from UTC. Null past 14 hours, which no real zone is.</summary>
    public static TimeZoneInfo? AtOffset(int minutes)
    {
        if (minutes == 0)
        {
            return TimeZoneInfo.Utc;
        }

        var name = $"UTC{(minutes < 0 ? '-' : '+')}{Math.Abs(minutes) / 60:00}:{Math.Abs(minutes) % 60:00}";
        return Math.Abs(minutes) > 14 * 60 ? null : TimeZoneInfo.CreateCustomTimeZone(name, TimeSpan.FromMinutes(minutes), name, name);
    }

    /// <summary>GMT-0500, UTC+2, UTC-05:00 or +02:00.</summary>
    private static TimeZoneInfo? AtOffset(string name)
    {
        var match = OffsetName().Match(name);
        if (!match.Success)
        {
            return null;
        }

        int Part(int group) => match.Groups[group].Value is { Length: > 0 } digits ? int.Parse(digits, NumberStyles.None, CultureInfo.InvariantCulture) : 0;
        return Part(3) > 59 ? null : AtOffset(((Part(2) * 60) + Part(3)) * (match.Groups[1].Value == "-" ? -1 : 1));
    }

    /// <summary>
    /// An IANA name. A name with a space is a Windows name, which only the shared list maps, so the PC and the phone
    /// know the same names.
    /// </summary>
    internal static TimeZoneInfo? Iana(string name) =>
        string.IsNullOrWhiteSpace(name) || name.Contains(' ') || OffsetLike().IsMatch(name) ? null : TimeZones.Find(name);

    [GeneratedRegex("^[A-Za-z]{1,3}$")]
    private static partial Regex ShortName();

    [GeneratedRegex("^(?:UTC|GMT)?([+-])([0-9]{1,2})(?::?([0-9]{2}))?$")]
    private static partial Regex OffsetName();

    /// <summary>What java.time takes as an offset and .NET doesn't, such as UT+2 or +02:00:30.</summary>
    [GeneratedRegex("^(?:UTC|GMT|UT)?[+-]")]
    private static partial Regex OffsetLike();

    /// <summary>The offset Windows shows in front of a zone's name: <c>(UTC-05:00) Eastern Time (US &amp; Canada)</c>.</summary>
    [GeneratedRegex("^\\((?:UTC|GMT)(?:[+-][0-9]{1,2}[:.][0-9]{2})?\\) *")]
    private static partial Regex ShownOffset();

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
