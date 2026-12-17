using System.Globalization;

namespace Waypoint.Core.Theme;

/// <summary>
/// One background: every surface and text colour, and its own shade of each accent so the accent reads on it. The
/// values are the ones in shared/look/themes.json, which the phones use too, and a Core test checks they match.
/// </summary>
public sealed record ThemeBackground(
    string Name,
    string Label,
    bool Dark,
    // Behind every window and corner card: the page itself.
    string Background,
    // Panels: groups of rows, fields, menus, tooltips, cards, figures and the picked row.
    string Surface,
    // A row, choice or menu line under the mouse.
    string SurfaceHover,
    // Thin lines: panel borders, dividers between rows and empty tracks.
    string Rule,
    // The 1 px frame of a box to type in, a step past a rule so it reads as a place to type.
    string InputBorder,
    string PrimaryText,
    string SecondaryText,
    // The least important words: hints, empty lists, counts, done rows.
    string QuietText,
    // The 2 px outline around whatever has keyboard focus.
    string FocusOutline,
    string ScrollThumb,
    string ScrollThumbHover,
    string Urgent,
    // The bar for an exam in the next few days: the page's text colour, like urgent's red bar without the alarm.
    string Soon,
    string Money,
    // Text and ticks on a fill of the accent, such as the button Enter presses.
    string OnAccent,
    IReadOnlyDictionary<string, string> Accents);

/// <summary>
/// What's shown: a background with one accent on it. The app turns these into its brushes, so the contrast tests check
/// what's really shown. Name is the accent's name, which is what the "theme" preference has always kept.
/// </summary>
public sealed record ThemePalette(string Name, string Accent, string Urgent, string Soon, string Money, string QuietMark, string SecondaryText, ThemeBackground Page)
{
    public string Background => Page.Background;
    public string Surface => Page.Surface;
    public string SurfaceHover => Page.SurfaceHover;
    public string Rule => Page.Rule;
    public string InputBorder => Page.InputBorder;
    public string PrimaryText => Page.PrimaryText;
    public string QuietText => Page.QuietText;
    public string FocusOutline => Page.FocusOutline;
    public string OnAccent => Page.OnAccent;
    public string ScrollThumb => Page.ScrollThumb;
    public string ScrollThumbHover => Page.ScrollThumbHover;

    // Done rows are the quiet text and struck through: quieter than anything still to do, but readable, at 4.5:1 or
    // better even on a hovered row.
    public string FinishedText => Page.QuietText;
    public string FinishedDetail => Page.QuietText;

    /// <summary>The WCAG contrast ratio between two colors, from 1 to 21.</summary>
    public static double Contrast(string first, string second)
    {
        var (light, dark) = (Luminance(first), Luminance(second));
        return (Math.Max(light, dark) + 0.05) / (Math.Min(light, dark) + 0.05);
    }

    private static int Channel(string color, int index) =>
        int.Parse(color.AsSpan(1 + (index * 2), 2), NumberStyles.HexNumber, CultureInfo.InvariantCulture);

    private static double Luminance(string color) =>
        (0.2126 * Linear(Channel(color, 0))) + (0.7152 * Linear(Channel(color, 1))) + (0.0722 * Linear(Channel(color, 2)));

    private static double Linear(int channel)
    {
        var value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.Pow((value + 0.055) / 1.055, 2.4);
    }
}

public static class Themes
{
    /// <summary>The accents, in the order Settings shows them. Each background has its own shade of each.</summary>
    public static readonly IReadOnlyList<string> AccentNames = ["gray", "blue", "amber", "teal", "mono"];

    private static Dictionary<string, string> Accents(string gray, string blue, string amber, string teal, string mono) =>
        new() { ["gray"] = gray, ["blue"] = blue, ["amber"] = amber, ["teal"] = teal, ["mono"] = mono };

    // The look is written up in docs/design/look.md. The values are shared/look/themes.json's.
    public static readonly ThemeBackground Black = new(
        "black", "Black", true, "#000000", "#121212", "#1E1E1E", "#2A2A2A", "#7A7A7A", "#FFFFFF", "#B8B8B8", "#9A9A9A",
        "#FFFFFF", "#484848", "#666666", "#FF7A70", "#FFFFFF", "#6FD08C", "#000000",
        Accents("#D0D0D0", "#6CB2FF", "#FFB547", "#4FD1C5", "#FFFFFF"));

    public static readonly ThemeBackground Graphite = new(
        "graphite", "Graphite", true, "#1C1C1E", "#2A2A2D", "#353539", "#3A3A3E", "#808086", "#F2F2F2", "#C2C2C7", "#A3A3A9",
        "#FFFFFF", "#55555A", "#707076", "#FF8A80", "#F2F2F2", "#74D592", "#000000",
        Accents("#D0D0D0", "#7DBBFF", "#FFBB55", "#5AD6CA", "#F2F2F2"));

    public static readonly ThemeBackground Midnight = new(
        "midnight", "Midnight", true, "#0B1220", "#152033", "#1D2A41", "#24324A", "#7586A6", "#EAF0FA", "#B4C0D4", "#97A5BD",
        "#FFFFFF", "#3A4A66", "#55678A", "#FF8A80", "#EAF0FA", "#74D592", "#000000",
        Accents("#C8D0DC", "#7DBBFF", "#FFBB55", "#5AD6CA", "#EAF0FA"));

    public static readonly ThemeBackground Light = new(
        "light", "Light", false, "#FFFFFF", "#F2F2F2", "#E6E6E6", "#D6D6D6", "#8A8A8A", "#111111", "#4A4A4A", "#5E5E5E",
        "#000000", "#BDBDBD", "#9E9E9E", "#C62828", "#111111", "#1B7F3B", "#FFFFFF",
        Accents("#555555", "#1F5FBF", "#8A5A00", "#00756B", "#111111"));

    public static readonly ThemeBackground Sepia = new(
        "sepia", "Sepia", false, "#F5EEDC", "#EDE3CC", "#E4D8BC", "#D8CBB0", "#8C7A62", "#2B2118", "#54453A", "#5E4E3E",
        "#2B2118", "#C7B794", "#A89773", "#A8231B", "#2B2118", "#2E6B35", "#FFFFFF",
        Accents("#5A4E42", "#2A5A9E", "#7A4E00", "#0F6B61", "#2B2118"));

    public static readonly IReadOnlyList<ThemeBackground> Backgrounds = [Black, Graphite, Midnight, Light, Sepia];

    public static readonly ThemeBackground DefaultBackground = Black;

    /// <summary>
    /// An accent on a background. Mono keeps every mark in the page's text colour, with money in the page's gray
    /// accent, so nothing is coloured at all.
    /// </summary>
    public static ThemePalette For(ThemeBackground page, string accent)
    {
        var name = AccentNames.Contains(accent) ? accent : AccentNames[0];
        return name == "mono"
            ? new(name, page.Accents[name], page.PrimaryText, page.PrimaryText, page.Accents["gray"], page.QuietText, page.SecondaryText, page)
            : new(name, page.Accents[name], page.Urgent, page.Soon, page.Money, page.QuietText, page.SecondaryText, page);
    }

    /// <summary>Every accent on one background, in Settings' order.</summary>
    public static IReadOnlyList<ThemePalette> On(ThemeBackground page) => [.. AccentNames.Select(accent => For(page, accent))];

    /// <summary>Gray on black, what a new install shows.</summary>
    public static readonly ThemePalette Default = For(Black, "gray");

    /// <summary>Every accent on the default black background.</summary>
    public static readonly IReadOnlyList<ThemePalette> All = On(Black);

    public static string Names => string.Join(", ", AccentNames);

    public static string BackgroundNames => string.Join(", ", Backgrounds.Select(page => page.Name));

    /// <summary>Finds an accent in what was typed, so "the amber theme" works as well as "amber". On black.</summary>
    public static ThemePalette? Find(string? text) =>
        FindAccent(text) is { } accent ? For(Black, accent) : null;

    /// <summary>Finds an accent's name in what was typed.</summary>
    public static string? FindAccent(string? text) =>
        text is null ? null : AccentNames.FirstOrDefault(accent => text.Contains(accent, StringComparison.OrdinalIgnoreCase));

    /// <summary>Finds a background in what was typed, so "light theme" or "sepia" works.</summary>
    public static ThemeBackground? FindBackground(string? text) =>
        text is null ? null : Backgrounds.FirstOrDefault(page => text.Contains(page.Name, StringComparison.OrdinalIgnoreCase));
}
