using Waypoint.Core.Capture;
using Waypoint.Core.Theme;

namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    private const string ThemeKey = "theme";

    /// <summary>
    /// The saved theme. Windows are always solid now, so an old "less_see_through" preference is left alone and
    /// changes nothing.
    /// </summary>
    public ThemePalette GetTheme() => Themes.Find(GetPreference(ThemeKey)) ?? Themes.Default;

    public OpReply SetTheme(string? name)
    {
        if (Themes.Find(name) is not { } theme)
        {
            return new OpReply($"The themes are {Themes.Names}.", true);
        }

        SetPreference(ThemeKey, theme.Name);
        return new OpReply($"Using the {theme.Name} theme.");
    }
}
