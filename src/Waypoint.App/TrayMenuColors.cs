using System.Drawing;
using System.Windows.Forms;
using Waypoint.Core.Theme;

namespace Waypoint.App;

/// <summary>
/// The tray menu in the same solid colors, from the picked background, as the app's own menus, with the theme's accent marking the item under
/// the mouse the way they do.
/// </summary>
public sealed class TrayMenuColors(ThemePalette palette) : ProfessionalColorTable
{
    public Color Background { get; } = ColorTranslator.FromHtml(palette.Surface);
    public Color Text { get; } = ColorTranslator.FromHtml(palette.PrimaryText);
    private Color Hover { get; } = ColorTranslator.FromHtml(palette.SurfaceHover);
    private Color Line { get; } = ColorTranslator.FromHtml(palette.Rule);

    private readonly Color _accent = ColorTranslator.FromHtml(palette.Accent);

    public override Color ToolStripDropDownBackground => Background;
    public override Color MenuBorder => Line;
    public override Color MenuItemBorder => _accent;
    public override Color MenuItemSelected => Hover;
    public override Color ImageMarginGradientBegin => Background;
    public override Color ImageMarginGradientMiddle => Background;
    public override Color ImageMarginGradientEnd => Background;
    public override Color SeparatorDark => Line;
    public override Color SeparatorLight => Line;
    public override Color CheckBackground => _accent;
    public override Color CheckSelectedBackground => _accent;
    public override Color CheckPressedBackground => _accent;
}
