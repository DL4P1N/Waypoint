using System.Globalization;
using System.Reflection;
using System.Runtime.CompilerServices;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs these tests in US English whatever the PC's regional format is, since install.ps1 runs them on the PC being
/// set up and what they expect is written that way. <see cref="CultureTests"/> checks the other regions. To run
/// everything in another one, set WAYPOINT_TEST_REGION to its name, such as de-DE.
/// <para>
/// The time zone is the PC's own, as it is for the person installing. To run everything as another zone would, set
/// WAYPOINT_TEST_ZONE to its id, such as "Tokyo Standard Time" on Windows or "Asia/Tokyo" elsewhere. CI runs in UTC,
/// so this is the only way a test that only passes west of some line is found before someone there installs.
/// </para>
/// </summary>
internal static class TestCulture
{
    [ModuleInitializer]
    internal static void Set()
    {
        var region = Environment.GetEnvironmentVariable("WAYPOINT_TEST_REGION");
        var culture = CultureInfo.GetCultureInfo(string.IsNullOrWhiteSpace(region) ? "en-US" : region);
        CultureInfo.DefaultThreadCurrentCulture = culture;
        CultureInfo.DefaultThreadCurrentUICulture = culture;
        CultureInfo.CurrentCulture = culture;
        CultureInfo.CurrentUICulture = culture;

        if (Environment.GetEnvironmentVariable("WAYPOINT_TEST_ZONE") is { Length: > 0 } zone)
        {
            UseZone(TimeZoneInfo.FindSystemTimeZoneById(zone));
        }
    }

    /// <summary>
    /// .NET has no way to set the local zone of a process on Windows, so this puts it where TimeZoneInfo.Local keeps
    /// it. It stops with a plain message if a later .NET keeps it somewhere else, rather than running in the PC's zone
    /// and passing for the wrong reason.
    /// </summary>
    private static void UseZone(TimeZoneInfo zone)
    {
        const BindingFlags Hidden = BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance;
        var cache = typeof(TimeZoneInfo).GetField("s_cachedData", Hidden)?.GetValue(null);
        cache?.GetType().GetField("_localTimeZone", Hidden)?.SetValue(cache, zone);
        if (TimeZoneInfo.Local.Id != zone.Id || new DateTimeOffset(new DateTime(2026, 1, 15, 12, 0, 0)).Offset != zone.GetUtcOffset(new DateTime(2026, 1, 15, 12, 0, 0)))
        {
            throw new InvalidOperationException($"WAYPOINT_TEST_ZONE couldn't make {zone.Id} this run's time zone. This .NET keeps the local zone somewhere TestCulture doesn't know.");
        }
    }
}
