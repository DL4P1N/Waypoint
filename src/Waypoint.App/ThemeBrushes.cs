using System.Windows;
using System.Windows.Media;
using Waypoint.Core.Theme;

namespace Waypoint.App;

/// <summary>
/// Swaps every color resource for the picked background and accent. Anything using them as a DynamicResource follows
/// along at once, and rows built in code pick them up on the refresh that follows.
/// </summary>
internal static class ThemeBrushes
{
    /// <summary>Selawik, built into the app, the same as App.xaml's AppFont, for text made in code such as a note.</summary>
    public const string AppFontSource = "pack://application:,,,/Waypoint;component/Fonts/#Selawik";

    public static void Apply(ResourceDictionary resources, ThemePalette palette)
    {
        resources["WindowBackground"] = Brush(palette.Background);
        resources["Surface"] = Brush(palette.Surface);
        resources["SurfaceHover"] = Brush(palette.SurfaceHover);
        resources["Rule"] = Brush(palette.Rule);
        resources["InputBorder"] = Brush(palette.InputBorder);
        resources["PrimaryText"] = Brush(palette.PrimaryText);
        resources["QuietText"] = Brush(palette.QuietText);
        resources["FocusOutline"] = Brush(palette.FocusOutline);
        resources["OnAccent"] = Brush(palette.OnAccent);
        resources["ScrollThumb"] = Brush(palette.ScrollThumb);
        resources["ScrollThumbHover"] = Brush(palette.ScrollThumbHover);
        resources["Accent"] = Brush(palette.Accent);
        resources["Urgent"] = Brush(palette.Urgent);
        resources["Soon"] = Brush(palette.Soon);
        resources["MoneyMark"] = Brush(palette.Money);
        resources["QuietMark"] = Brush(palette.QuietMark);
        resources["SecondaryText"] = Brush(palette.SecondaryText);
        resources["FinishedText"] = Brush(palette.FinishedText);
        resources["FinishedDetail"] = Brush(palette.FinishedDetail);
    }

    /// <summary>For rows, which are rebuilt on every refresh and so pick up a new theme then.</summary>
    public static Brush For(ItemMark mark) => (Brush)Application.Current.Resources[mark switch
    {
        ItemMark.Urgent or ItemMark.Overdue => "Urgent",
        ItemMark.Soon => "Soon",
        ItemMark.School => "Accent",
        ItemMark.Money => "MoneyMark",
        _ => "QuietMark",
    }];

    /// <summary>
    /// A row's 3 px bar on To do: red for due today or late, the page's text color for an exam soon, and nothing on a plain row, so the
    /// few that matter stand out (docs/design/look.md).
    /// </summary>
    public static Brush RowBar(ItemMark mark) => ItemMarks.StandsOut(mark) ? For(mark) : Brushes.Transparent;

    private static SolidColorBrush Brush(string color)
    {
        var brush = new SolidColorBrush((Color)ColorConverter.ConvertFromString(color));
        brush.Freeze();
        return brush;
    }
}
