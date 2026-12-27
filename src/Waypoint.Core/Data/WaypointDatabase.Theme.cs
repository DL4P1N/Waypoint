using Waypoint.Core.Capture;
using Waypoint.Core.Theme;

namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    // The accent, as it has always been kept, so a saved "amber" stays amber.
    private const string ThemeKey = "theme";

    // The background, black unless picked.
    private const string BackgroundKey = "theme_background";

    // How big text is. Not in sync/schema.json's only_keys, so it stays on this PC: a size that suits this screen needn't suit a phone.
    private const string TextSizeKey = "text_size";

    /// <summary>
    /// The saved look: the saved accent on the saved background. Windows are always solid now, so an old
    /// "less_see_through" preference is left alone and changes nothing.
    /// </summary>
    public ThemePalette GetTheme() =>
        Themes.For(GetBackground(), Themes.FindAccent(GetPreference(ThemeKey)) ?? Themes.Default.Name);

    public ThemeBackground GetBackground() => Themes.FindBackground(GetPreference(BackgroundKey)) ?? Themes.DefaultBackground;

    public TextSize GetTextSize() => TextSizes.Find(GetPreference(TextSizeKey));

    public void SetTextSize(TextSize size) => SetPreference(TextSizeKey, size.Name);

    /// <summary>
    /// Takes a size's name, or "bigger" and "smaller" for the next one up or down, as Ask sends them. Anything else
    /// says what the sizes are and changes nothing.
    /// </summary>
    public OpReply SetTextSize(string? name)
    {
        var current = GetTextSize();
        if (TextSizes.Asked(name, current) is not { } asked)
        {
            return new OpReply($"The text sizes are {TextSizes.Labels}. It's {current.Label} now.", true);
        }

        if (asked == current)
        {
            return new OpReply(
                TextSizes.Find(name?.Trim().ToLowerInvariant().Replace(' ', '_')) == current && TextSizes.Step(name) == 0
                    ? $"Text size is already {current.Label}."
                    : $"Text size is already {current.Label}, the {(current == TextSizes.All[0] ? "smallest" : "largest")} there is.",
                true);
        }

        SetTextSize(asked);
        return new OpReply($"Text size is {asked.Label} now. You can change it under Settings, Look.");
    }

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
