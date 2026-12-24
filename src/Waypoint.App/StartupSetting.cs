using System;
using System.IO;
using Microsoft.Win32;

namespace Waypoint.App;

public static class StartupSetting
{
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string ValueName = "Waypoint";

    /// <summary>Passed when Windows starts Waypoint at sign-in, so it can leave background work until things settle.</summary>
    public const string AtLoginArgument = "--at-login";

    public static bool IsEnabled
    {
        get
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKey);
            return key?.GetValue(ValueName) is not null;
        }
    }

    /// <summary>
    /// Keeps the sign-in entry pointing at the installed copy, with the argument, when it's turned on. A copy run from
    /// anywhere else, such as <c>dotnet run</c> from the repo, leaves it alone: otherwise Windows would start that
    /// build at the next sign-in, and nothing at all once the build folder was cleaned or moved.
    /// </summary>
    public static void Refresh()
    {
        if (IsEnabled && IsInstalledCopy(Environment.ProcessPath, Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData)))
        {
            Set(true);
        }
    }

    /// <summary>
    /// Whether <paramref name="exe"/> is the copy install.ps1 put in place: one under Programs\Waypoint in
    /// <paramref name="localAppData"/>, where a real install always goes.
    /// </summary>
    public static bool IsInstalledCopy(string? exe, string localAppData)
    {
        if (string.IsNullOrWhiteSpace(exe) || string.IsNullOrWhiteSpace(localAppData))
        {
            return false;
        }

        var root = Path.GetFullPath(Path.Combine(localAppData, "Programs", "Waypoint")) + Path.DirectorySeparatorChar;
        return Path.GetFullPath(exe).StartsWith(root, StringComparison.OrdinalIgnoreCase);
    }

    public static void Set(bool enabled)
    {
        using var key = Registry.CurrentUser.CreateSubKey(RunKey);
        if (enabled)
        {
            key.SetValue(ValueName, $"\"{Environment.ProcessPath}\" {AtLoginArgument}");
        }
        else
        {
            key.DeleteValue(ValueName, throwOnMissingValue: false);
        }
    }
}
