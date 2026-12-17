using System.Globalization;

namespace Waypoint.Core.Sync;

/// <summary>
/// One hybrid logical clock stamp (docs/design/sync-design.md 2.8): milliseconds since 1970 UTC, a counter, and the first 8
/// hex characters of the device that made it. Written with fixed widths, so string order is clock order.
/// </summary>
public readonly record struct HlcStamp(long Wall, int Counter, string Device) : IComparable<HlcStamp>
{
    /// <summary>The device part of a change the merge makes by itself, the same on every device.</summary>
    public const string Derived = "00000000";

    public const int MaxCounter = 0xffff;

    public override string ToString() =>
        $"{Wall.ToString("D13", CultureInfo.InvariantCulture)}-{Counter.ToString("x4", CultureInfo.InvariantCulture)}-{Device}";

    public int CompareTo(HlcStamp other) => string.CompareOrdinal(ToString(), other.ToString());

    /// <summary>Reads a stamp, or null when it isn't one: 13 digits, 4 lower case hex, 8 lower case hex, nothing more.</summary>
    public static HlcStamp? Parse(string? text)
    {
        if (text is not { Length: 27 } || text[13] != '-' || text[18] != '-')
        {
            return null;
        }

        for (var i = 0; i < 13; i++)
        {
            if (!char.IsAsciiDigit(text[i]))
            {
                return null;
            }
        }

        for (var i = 14; i < 27; i++)
        {
            if (i != 18 && !char.IsAsciiHexDigitLower(text[i]))
            {
                return null;
            }
        }

        return new HlcStamp(
            long.Parse(text.AsSpan(0, 13), CultureInfo.InvariantCulture),
            int.Parse(text.AsSpan(14, 4), NumberStyles.HexNumber, CultureInfo.InvariantCulture),
            text[19..]);
    }

    public static bool IsStamp(string? text) => Parse(text) is not null;

    /// <summary>Stamps compare as plain strings, so every device picks the same winner.</summary>
    public static int Compare(string? a, string? b) => string.CompareOrdinal(a, b);

    /// <summary>The higher of two stamps, either of which may be missing.</summary>
    public static string? Max(string? a, string? b) => a is null ? b : b is null ? a : Compare(a, b) >= 0 ? a : b;

    /// <summary>The device part of a stamp.</summary>
    public static string DeviceOf(string stamp) => stamp.Length == 27 ? stamp[19..] : "";

    /// <summary>The milliseconds part of a stamp.</summary>
    public static long WallOf(string stamp) => long.Parse(stamp.AsSpan(0, 13), CultureInfo.InvariantCulture);

    /// <summary>
    /// A change the merge makes by itself: one tick past the newest of <paramref name="read"/>, with the device
    /// 00000000, so every device that makes the same decision makes it with the same stamp.
    /// </summary>
    public static string DerivedFrom(IEnumerable<string> read)
    {
        string? newest = null;
        foreach (var stamp in read)
        {
            newest = Max(newest, stamp);
        }

        var parsed = Parse(newest) ?? throw new ArgumentException("A derived stamp needs at least one stamp to follow.", nameof(read));
        return (parsed.Counter >= MaxCounter
            ? new HlcStamp(parsed.Wall + 1, 0, Derived)
            : new HlcStamp(parsed.Wall, parsed.Counter + 1, Derived)).ToString();
    }
}

/// <summary>A device's clock: its wall and counter. It only moves forward.</summary>
public readonly record struct HlcClock(long Wall, int Counter)
{
    /// <summary>A day in milliseconds: the furthest apart two clocks, or a stamp and a clock, may be.</summary>
    public const long DayMs = 24L * 60 * 60 * 1000;

    /// <summary>Two minutes in milliseconds: further apart than this, both devices show the clock note.</summary>
    public const long NoteMs = 2L * 60 * 1000;

    /// <summary>A local change at <paramref name="nowMs"/>: the clock it leaves and the stamp it gives.</summary>
    public (HlcClock Clock, string Stamp) Tick(long nowMs, string device)
    {
        var next = nowMs > Wall ? new HlcClock(nowMs, 0) : Bump(Wall, Counter + 1);
        return (next, new HlcStamp(next.Wall, next.Counter, device).ToString());
    }

    /// <summary>Another device's stamp seen at <paramref name="nowMs"/>. No stamp is made.</summary>
    public HlcClock Receive(string stamp, long nowMs)
    {
        var incoming = HlcStamp.Parse(stamp) ?? throw new ArgumentException($"Not a stamp: {stamp}", nameof(stamp));
        var wall = Math.Max(Math.Max(Wall, incoming.Wall), nowMs);
        if (wall == Wall && wall == incoming.Wall)
        {
            return Bump(wall, Math.Max(Counter, incoming.Counter) + 1);
        }

        if (wall == Wall)
        {
            return Bump(wall, Counter + 1);
        }

        return wall == incoming.Wall ? Bump(wall, incoming.Counter + 1) : new HlcClock(wall, 0);
    }

    /// <summary>A merge receives once, the highest of every stamp it took in, so the order records came in can't matter.</summary>
    public HlcClock MergeReceive(IEnumerable<string> stamps, long nowMs)
    {
        string? highest = null;
        foreach (var stamp in stamps)
        {
            highest = HlcStamp.Max(highest, stamp);
        }

        return highest is null ? (nowMs > Wall ? new HlcClock(nowMs, 0) : this) : Receive(highest, nowMs);
    }

    /// <summary>This clock's row more than a day past the real clock: the clock was wrong and has been fixed.</summary>
    public bool AheadOf(long nowMs) => Wall - nowMs > DayMs;

    private static HlcClock Bump(long wall, int counter) =>
        counter > HlcStamp.MaxCounter ? new HlcClock(wall + 1, 0) : new HlcClock(wall, counter);

    /// <summary>How two devices' clocks in hello and welcome agree: fine, note (over 2 minutes), or refused (over a day).</summary>
    public static string Agreement(long ours, long theirs)
    {
        var apart = Math.Abs(ours - theirs);
        return apart > DayMs ? "refused" : apart > NoteMs ? "note" : "fine";
    }

    /// <summary>A record stamped more than a day past <paramref name="nowMs"/> stops a merge.</summary>
    public static bool TooFarAhead(string stamp, long nowMs) => HlcStamp.WallOf(stamp) - nowMs > DayMs;
}
