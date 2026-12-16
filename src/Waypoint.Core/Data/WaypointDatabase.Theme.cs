using Waypoint.Core.Capture;
using Waypoint.Core.Theme;

namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    // The accent, as it has always been kept, so a saved "amber" stays amber.
    private const string ThemeKey = "theme";

    // The background, black unless picked.
    private const string BackgroundKey = "theme_background";

    /// <summary>
    /// The saved look: the saved accent on the saved background. Windows are always solid now, so an old
    /// "less_see_through" preference is left alone and changes nothing.
    /// </summary>
    public ThemePalette GetTheme() =>
        Themes.For(GetBackground(), Themes.FindAccent(GetPreference(ThemeKey)) ?? Themes.Default.Name);

    public ThemeBackground GetBackground() => Themes.FindBackground(GetPreference(BackgroundKey)) ?? Themes.DefaultBackground;

    /// <summary>Takes an accent or a background, so "amber", "the light theme" and "sepia" all work.</summary>
    public OpReply SetTheme(string? name)
    {
        if (Themes.FindBackground(name) is { } page)
        {
            SetPreference(BackgroundKey, page.Name);
            return new OpReply($"Using the {page.Label} background.");
        }

        if (Themes.FindAccent(name) is not { } accent)
        {
            return new OpReply($"The accents are {Themes.Names}, and the backgrounds are {Themes.BackgroundNames}.", true);
        }

        SetPreference(ThemeKey, accent);
        return new OpReply($"Using the {accent} theme.");
    }
}
