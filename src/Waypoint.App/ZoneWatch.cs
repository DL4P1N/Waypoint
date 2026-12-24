using System;
using Microsoft.Win32;

namespace Waypoint.App;

/// <summary>
/// Notices Windows moving to another time zone while Waypoint runs, such as a laptop opened in another city. .NET
/// reads the zone once and keeps it, so without this every reminder would go by the old one until a restart.
/// It's only read again when Windows' own setting has changed, since doing that under work in progress on another
/// thread can fail that work.
/// </summary>
internal sealed class ZoneWatch : IDisposable
{
    private readonly Func<string> _windowsZone;
    private readonly Action _readAgain;
    private readonly Action _changed;
    private readonly bool _watches;
    private readonly object _gate = new();
    private string _zone;

    /// <param name="changed">Run once .NET has the new zone. It may be on another thread.</param>
    /// <param name="windowsZone">What Windows is set to now. Tests give their own.</param>
    /// <param name="readAgain">Has .NET read the zone again.</param>
    /// <param name="watch">Follows Windows' own word that the clock changed. Tests call <see cref="Check"/> instead.</param>
    public ZoneWatch(Action changed, Func<string>? windowsZone = null, Action? readAgain = null, bool watch = true)
    {
        _changed = changed;
        _windowsZone = windowsZone ?? ReadWindowsZone;
        _readAgain = readAgain ?? TimeZoneInfo.ClearCachedData;
        _watches = watch;
        _zone = _windowsZone();
        if (watch)
        {
            SystemEvents.TimeChanged += OnTimeChanged;
        }
    }

    /// <summary>Also asked every minute, for a change Windows never told of, such as one made while the PC slept.</summary>
    public void Check()
    {
        lock (_gate)
        {
            var now = _windowsZone();
            if (now == _zone)
            {
                return;
            }

            _zone = now;
            _readAgain();
        }

        _changed();
    }

    public void Dispose()
    {
        if (_watches)
        {
            SystemEvents.TimeChanged -= OnTimeChanged;
        }
    }

    private void OnTimeChanged(object? sender, EventArgs e) => Check();

    /// <summary>The zone's name, and whether it follows daylight saving, as Windows keeps them.</summary>
    private static string ReadWindowsZone()
    {
        using var key = Registry.LocalMachine.OpenSubKey(@"SYSTEM\CurrentControlSet\Control\TimeZoneInformation");
        return $"{key?.GetValue("TimeZoneKeyName")}|{key?.GetValue("DynamicDaylightTimeDisabled")}";
    }
}
