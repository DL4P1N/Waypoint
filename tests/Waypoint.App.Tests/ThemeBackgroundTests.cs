using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Waypoint.App;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.App.Tests;

/// <summary>A background swaps every color the app shows, at once, and Settings picks it.</summary>
public sealed class ThemeBackgroundTests
{
    private static readonly string[] Keys =
    [
        "WindowBackground", "Surface", "SurfaceHover", "Rule", "InputBorder", "PrimaryText", "QuietText", "FocusOutline",
        "SecondaryText", "OnAccent", "ScrollThumb", "ScrollThumbHover", "Accent", "Urgent", "Soon", "MoneyMark",
        "QuietMark", "FinishedText", "FinishedDetail",
    ];

    private static Color ColorOf(string hex) => (Color)ColorConverter.ConvertFromString(hex);

    [Fact]
    public void Every_brush_follows_the_background_and_what_is_showing_changes_without_a_restart() => Ui.Run(ui =>
    {
        var panel = ui.Host(new Border { Width = 20, Height = 20 });
        panel.SetResourceReference(Border.BackgroundProperty, "Surface");
        var resources = Application.Current.Resources;
        var sepia = Themes.For(Themes.Sepia, "teal");
        try
        {
            ThemeBrushes.Apply(resources, sepia);
            ui.Pump();

            var expected = new Dictionary<string, string>
            {
                ["WindowBackground"] = sepia.Background, ["Surface"] = sepia.Surface, ["SurfaceHover"] = sepia.SurfaceHover,
                ["Rule"] = sepia.Rule, ["InputBorder"] = sepia.InputBorder, ["PrimaryText"] = sepia.PrimaryText,
                ["QuietText"] = sepia.QuietText, ["FocusOutline"] = sepia.FocusOutline, ["SecondaryText"] = sepia.SecondaryText,
                ["OnAccent"] = sepia.OnAccent, ["ScrollThumb"] = sepia.ScrollThumb, ["ScrollThumbHover"] = sepia.ScrollThumbHover,
                ["Accent"] = sepia.Accent, ["Urgent"] = sepia.Urgent, ["Soon"] = sepia.Soon, ["MoneyMark"] = sepia.Money,
                ["QuietMark"] = sepia.QuietMark, ["FinishedText"] = sepia.FinishedText, ["FinishedDetail"] = sepia.FinishedDetail,
            };
            Assert.Equal(Keys.Order(), expected.Keys.Order());
            foreach (var (key, hex) in expected)
            {
                Assert.Equal(ColorOf(hex), ((SolidColorBrush)resources[key]).Color);
            }

            Assert.Equal(ColorOf(sepia.Surface), ((SolidColorBrush)panel.Background).Color);
        }
        finally
        {
            ThemeBrushes.Apply(resources, Themes.Default);
        }
    });

    [Fact]
    public void Light_and_sepia_get_a_light_title_bar_and_the_dark_ones_a_dark_one()
    {
        Assert.All(Themes.Backgrounds.Where(page => page.Name is "light" or "sepia"), page => Assert.False(page.Dark));
        Assert.All(Themes.Backgrounds.Where(page => page.Name is not ("light" or "sepia")), page => Assert.True(page.Dark));
    }

    [Fact]
    public void The_tray_menu_takes_the_background_s_surface() =>
        Assert.Equal(System.Drawing.ColorTranslator.FromHtml("#F2F2F2").ToArgb(), new TrayMenuColors(Themes.For(Themes.Light, "blue")).ToolStripDropDownBackground.ToArgb());

    [Fact]
    public void Settings_picks_a_background_next_to_the_accent_and_keeps_the_accent() => Ui.Run(ui =>
    {
        ui.Database.SetTheme("amber");
        var settings = new SettingsView();
        settings.Connect(new EmptySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(settings);
        settings.Load();
        ui.Pump();

        var backgrounds = UiTest.Named<ListBox>(settings, "Backgrounds");
        Assert.Equal(["Black", "Graphite", "Midnight", "Light", "Sepia"], backgrounds.Items.Cast<object>().Select(item => item.ToString()));
        Assert.Equal("Black", backgrounds.SelectedItem?.ToString());

        backgrounds.SelectedItem = backgrounds.Items.Cast<object>().Single(item => item.ToString() == "Sepia");
        ui.Pump();

        var theme = ui.Database.GetTheme();
        Assert.Equal("sepia", theme.Page.Name);
        Assert.Equal("amber", theme.Name);
        Assert.Equal(Themes.Sepia.Accents["amber"], theme.Accent);
        var swatches = UiTest.Named<ListBox>(settings, "Swatches");
        Assert.Equal("amber", swatches.SelectedItem?.ToString());
        Window.GetWindow(settings).Close();
    });
}
