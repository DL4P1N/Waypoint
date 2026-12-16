using System.Text.Json;
using Waypoint.Core.Theme;

namespace Waypoint.Core.Tests;

/// <summary>
/// shared/look/themes.json holds the backgrounds every app uses. These check the PC's values are the file's, for every
/// background and accent, and run the contrast rules its _about sets out on the file itself.
/// </summary>
public sealed class SharedThemeFileTests
{
    private static readonly string[] Colors =
    [
        "background", "surface", "surfaceHover", "rule", "inputBorder", "primaryText", "secondaryText", "quietText",
        "focusOutline", "scrollThumb", "scrollThumbHover", "urgent", "soon", "money", "onAccent",
    ];

    private static JsonElement File()
    {
        using var document = JsonDocument.Parse(System.IO.File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "look", "themes.json")));
        return document.RootElement.Clone();
    }

    private static IEnumerable<JsonElement> Backgrounds() => File().GetProperty("backgrounds").EnumerateArray();

    private static string Of(JsonElement page, string key) => page.GetProperty(key).GetString()!;

    private static string PcValue(ThemeBackground page, string key) => key switch
    {
        "background" => page.Background,
        "surface" => page.Surface,
        "surfaceHover" => page.SurfaceHover,
        "rule" => page.Rule,
        "inputBorder" => page.InputBorder,
        "primaryText" => page.PrimaryText,
        "secondaryText" => page.SecondaryText,
        "quietText" => page.QuietText,
        "focusOutline" => page.FocusOutline,
        "scrollThumb" => page.ScrollThumb,
        "scrollThumbHover" => page.ScrollThumbHover,
        "urgent" => page.Urgent,
        "soon" => page.Soon,
        "money" => page.Money,
        "onAccent" => page.OnAccent,
        _ => throw new ArgumentOutOfRangeException(nameof(key), key),
    };

    [Fact]
    public void The_pc_has_the_same_backgrounds_in_the_same_order_and_the_same_default()
    {
        Assert.Equal(Backgrounds().Select(page => Of(page, "name")), Themes.Backgrounds.Select(page => page.Name));
        Assert.Equal(File().GetProperty("default").GetString(), Themes.DefaultBackground.Name);
        Assert.Equal(Themes.DefaultBackground, Themes.Default.Page);
    }

    [Fact]
    public void Every_pc_color_and_accent_matches_the_file()
    {
        foreach (var json in Backgrounds())
        {
            var page = Themes.Backgrounds.Single(found => found.Name == Of(json, "name"));
            Assert.Equal(Of(json, "label"), page.Label);
            Assert.Equal(json.GetProperty("dark").GetBoolean(), page.Dark);
            foreach (var key in Colors)
            {
                Assert.Equal(Of(json, key), PcValue(page, key));
            }

            var accents = json.GetProperty("accents").EnumerateObject().ToDictionary(accent => accent.Name, accent => accent.Value.GetString()!);
            Assert.Equal(accents.Keys, Themes.AccentNames);
            foreach (var (name, hex) in accents)
            {
                Assert.Equal(hex, page.Accents[name]);
                Assert.Equal(hex, Themes.For(page, name).Accent);
            }
        }
    }

    [Fact]
    public void The_file_meets_its_own_contrast_rules()
    {
        foreach (var page in Backgrounds())
        {
            var name = Of(page, "name");
            var behindText = new[] { "background", "surface", "surfaceHover" };
            foreach (var text in new[] { "primaryText", "secondaryText", "quietText", "urgent" })
            {
                foreach (var behind in behindText)
                {
                    var ratio = ThemePalette.Contrast(Of(page, text), Of(page, behind));
                    Assert.True(ratio >= 4.5, $"{name}: {text} on {behind} is {ratio:0.00}:1");
                }
            }

            var marks = page.GetProperty("accents").EnumerateObject().Select(accent => (accent.Name, accent.Value.GetString()!))
                .Concat(new[] { "inputBorder", "soon", "money" }.Select(key => (key, Of(page, key))));
            foreach (var (mark, hex) in marks)
            {
                foreach (var behind in new[] { "background", "surface" })
                {
                    var ratio = ThemePalette.Contrast(hex, Of(page, behind));
                    Assert.True(ratio >= 3, $"{name}: {mark} on {behind} is {ratio:0.00}:1");
                }
            }

            foreach (var accent in page.GetProperty("accents").EnumerateObject())
            {
                var ratio = ThemePalette.Contrast(Of(page, "onAccent"), accent.Value.GetString()!);
                Assert.True(ratio >= 4.5, $"{name}: onAccent on {accent.Name} is {ratio:0.00}:1");
            }
        }
    }
}
