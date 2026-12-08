using System.Drawing;
using System.Windows.Forms;
using Waypoint.Core.Theme;

namespace Waypoint.App;

/// <summary>
/// The tray menu in the same solid colors as the app's own menus, with the theme's accent marking the item under
/// the mouse the way they do.
/// </summary>
public sealed class TrayMenuColors(ThemePalette palette) : ProfessionalColorTable
{
    public static readonly Color Background = ColorTranslator.FromHtml(ThemePalette.Surface);
    public static readonly Color Text = ColorTranslator.FromHtml(ThemePalette.PrimaryText);
    private static readonly Color Hover = ColorTranslator.FromHtml(ThemePalette.SurfaceHover);
    private static readonly Color Line = ColorTranslator.FromHtml(ThemePalette.Rule);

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
