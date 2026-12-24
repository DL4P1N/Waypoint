namespace Waypoint.App.Tests;

/// <summary>
/// Which copy the "Start with Windows" entry follows. Only the pure rule is tested, so the real sign-in entry in the
/// registry is never touched.
/// </summary>
public sealed class StartupSettingTests
{
    private const string LocalAppData = @"C:\Users\made-up\AppData\Local";

    [Theory]
    [InlineData(@"C:\Users\made-up\AppData\Local\Programs\Waypoint\Waypoint.exe")]
    [InlineData(@"c:\users\MADE-UP\appdata\local\programs\waypoint\Waypoint.exe")]
    public void The_installed_copy_keeps_the_sign_in_entry_pointing_at_itself(string exe)
    {
        Assert.True(StartupSetting.IsInstalledCopy(exe, LocalAppData));
    }

    [Theory]
    // dotnet run from the repo, which the guides suggest for trying a change.
    [InlineData(@"C:\Users\made-up\source\Waypoint\src\Waypoint.App\bin\Debug\net10.0-windows10.0.19041.0\Waypoint.exe")]
    // A folder that only starts with the same name.
    [InlineData(@"C:\Users\made-up\AppData\Local\Programs\Waypoint Trial\Waypoint.exe")]
    [InlineData(@"C:\Users\made-up\AppData\Local\Programs\Waypoint.exe")]
    [InlineData("")]
    [InlineData(null)]
    public void A_copy_run_from_anywhere_else_leaves_the_sign_in_entry_alone(string? exe)
    {
        Assert.False(StartupSetting.IsInstalledCopy(exe, LocalAppData));
    }

    [Fact]
    public void With_no_local_app_data_folder_known_nothing_counts_as_installed()
    {
        Assert.False(StartupSetting.IsInstalledCopy(@"C:\Programs\Waypoint\Waypoint.exe", ""));
    }
}
