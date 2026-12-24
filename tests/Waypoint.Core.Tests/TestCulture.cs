using System.Globalization;
using System.Runtime.CompilerServices;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs these tests in US English whatever the PC's regional format is, since install.ps1 runs them on the PC being
/// set up and what they expect is written that way. <see cref="CultureTests"/> checks the other regions. To run
/// everything in another one, set WAYPOINT_TEST_REGION to its name, such as de-DE.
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
    }
}
