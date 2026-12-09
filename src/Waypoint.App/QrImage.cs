using System.Windows;
using System.Windows.Media;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App;

/// <summary>
/// Draws a pairing code from Waypoint's own encoder (<see cref="QrCode"/>), with the 4-module quiet zone scanners need.
/// A QR has to be dark on light to be read, so it uses the theme's text color as the light and the window's as the dark.
/// </summary>
internal static class QrImage
{
    public const int QuietZone = 4;

    public static DrawingImage Draw(string text, Brush light, Brush dark)
    {
        var matrix = QrCode.Encode(text, QrErrorLevel.M);
        var size = matrix.GetLength(0);
        var whole = size + (2 * QuietZone);
        var modules = new GeometryGroup { FillRule = FillRule.Nonzero };
        for (var y = 0; y < size; y++)
        {
            // Each run of dark modules on a row is one rectangle, so the drawing stays small and has no seams.
            var x = 0;
            while (x < size)
            {
                if (!matrix[x, y])
                {
                    x++;
                    continue;
                }

                var start = x;
                while (x < size && matrix[x, y])
                {
                    x++;
                }

                modules.Children.Add(new RectangleGeometry(new Rect(start + QuietZone, y + QuietZone, x - start, 1)));
            }
        }

        var drawing = new DrawingGroup();
        drawing.Children.Add(new GeometryDrawing(light, null, new RectangleGeometry(new Rect(0, 0, whole, whole))));
        drawing.Children.Add(new GeometryDrawing(dark, null, modules));
        RenderOptions.SetEdgeMode(drawing, EdgeMode.Aliased);
        var image = new DrawingImage(drawing);
        image.Freeze();
        return image;
    }
}
