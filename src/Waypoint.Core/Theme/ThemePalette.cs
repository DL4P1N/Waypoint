using System.Globalization;

namespace Waypoint.Core.Theme;

/// <summary>One look. The app turns these into its brushes, so the contrast tests check what's really shown.</summary>
public sealed record ThemePalette(string Name, string Accent, string Urgent, string Soon, string Money, string QuietMark, string SecondaryText)
{
    // The solid dark colors every theme shares. Nothing behind a window or menu shows through, so these are what's
    // really under the text. The Android app uses the same ones.

    // The look is written up in docs/look.md: a black page, flat panels with a thin rule, white text and grey for
    // everything secondary. Red only marks what's due or late.

    /// <summary>Behind every window and corner card: the page itself.</summary>
    public const string Background = "#000000";

    /// <summary>Panels: groups of rows, fields, menus, tooltips, cards, figures and the picked row.</summary>
    public const string Surface = "#121212";

    /// <summary>A row, choice or menu line under the mouse.</summary>
    public const string SurfaceHover = "#1E1E1E";

    /// <summary>Thin lines: panel borders, dividers between rows and empty tracks.</summary>
    public const string Rule = "#2A2A2A";

    /// <summary>The 1 px frame of a box to type in, a step lighter than a rule so it reads as a place to type.</summary>
    public const string InputBorder = "#444444";

    public const string PrimaryText = "#FFFFFF";

    /// <summary>The least important words: hints, empty lists, counts. Readable, but quieter than secondary text.</summary>
    public const string QuietText = "#9A9A9A";

    /// <summary>The 2 px outline around whatever has keyboard focus, the same in every theme.</summary>
    public const string FocusOutline = "#FFFFFF";

    /// <summary>Text and ticks on a fill of the accent, such as the button Enter presses.</summary>
    public const string OnAccent = "#000000";

    /// <summary>The scroll bar's thumb, and the same under the mouse or while dragged.</summary>
    public const string ScrollThumb = "#484848";
    public const string ScrollThumbHover = "#666666";

    // Done rows are the quiet grey and struck through: grayer than anything still to do, but light enough to read, at
    // 4.5:1 or better even on a hovered row.
    public const string FinishedText = QuietText;
    public const string FinishedDetail = QuietText;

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
    private const string SharedUrgent = "#FF7A70";
    // Soon is a white bar, like urgent's red one but without the alarm: an exam in the next few days.
    private const string SharedSoon = ThemePalette.PrimaryText;
    private const string SharedMoney = "#6FD08C";
    private const string SharedQuiet = ThemePalette.QuietText;
    private const string SharedSecondary = "#B8B8B8";

    public static readonly ThemePalette Default = new("gray", "#D0D0D0", SharedUrgent, SharedSoon, SharedMoney, SharedQuiet, SharedSecondary);

    public static readonly IReadOnlyList<ThemePalette> All =
    [
        Default,
        Default with { Name = "blue", Accent = "#6CB2FF" },
        Default with { Name = "amber", Accent = "#FFB547" },
        Default with { Name = "teal", Accent = "#4FD1C5" },
        new("mono", "#FFFFFF", "#FFFFFF", "#FFFFFF", "#C8C8C8", SharedQuiet, SharedSecondary),
    ];

    public static string Names => string.Join(", ", All.Select(theme => theme.Name));

    /// <summary>Finds a theme in what was typed, so "the amber theme" works as well as "amber".</summary>
    public static ThemePalette? Find(string? text) =>
        text is null ? null : All.FirstOrDefault(theme => text.Contains(theme.Name, StringComparison.OrdinalIgnoreCase));
}
