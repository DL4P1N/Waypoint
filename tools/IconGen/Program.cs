using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Text;
using System.Xml.Linq;

// Makes every Waypoint icon from assets/icon/waypoint.svg, the single source:
//   src/Waypoint.App/Assets/waypoint.png and waypoint.ico for the PC app,
//   assets/icon/waypoint-512.png for Discord or a store listing,
//   and the Android launcher, themed and status bar icons as vector drawables.
// The SVG's pin path is drawn here by its own rasterizer and copied into the Android drawables
// with only a scale and a shift, so every icon has the same shape.
// Run from the repo: dotnet run --project tools/IconGen
namespace IconGen;

internal static class Program
{
    private static readonly int[] IcoSizes = [16, 20, 24, 32, 40, 48, 64, 256];

    private static int Main(string[] args)
    {
        try
        {
            string root = args.Length > 0 ? Path.GetFullPath(args[0]) : FindRepoRoot();
            Generate(root);
            return 0;
        }
        catch (Exception error) when (error is IOException or FormatException or InvalidDataException)
        {
            Console.Error.WriteLine(error.Message);
            return 1;
        }
    }

    private static string FindRepoRoot()
    {
        foreach (string start in new[] { Directory.GetCurrentDirectory(), AppContext.BaseDirectory })
        {
            for (DirectoryInfo? dir = new(start); dir != null; dir = dir.Parent)
            {
                if (File.Exists(Path.Combine(dir.FullName, "Waypoint.slnx")))
                {
                    return dir.FullName;
                }
            }
        }

        throw new IOException("Couldn't find the repo (a folder with Waypoint.slnx). Pass its path as the first argument.");
    }

    private static void Generate(string root)
    {
        string svgPath = Path.Combine(root, "assets", "icon", "waypoint.svg");
        Icon icon = Icon.Load(svgPath);

        string pcAssets = Path.Combine(root, "src", "Waypoint.App", "Assets");
        Write(Path.Combine(pcAssets, "waypoint.png"), Png.Encode(icon.Render(256), 256));
        Write(Path.Combine(pcAssets, "waypoint.ico"), Ico.Encode(IcoSizes.Select(size => (size, Png.Encode(icon.Render(size), size)))));
        Write(Path.Combine(root, "assets", "icon", "waypoint-512.png"), Png.Encode(icon.Render(512), 512));

        string drawables = Path.Combine(root, "android", "app", "src", "main", "res", "drawable");

        // An adaptive icon shows the middle 72dp of its 108dp layers. The whole 256 square maps onto that
        // middle, so the launcher icon is the PC icon in the launcher's mask shape. The pin then lies well
        // inside the 66dp safe zone.
        double launcherScale = 72.0 / icon.Size;
        string launcherPin = PathData.Transform(icon.PinCommands, launcherScale, 18, 18);
        Write(Path.Combine(drawables, "ic_launcher_background.xml"), Android.Vector(108,
            "The black square behind the pin.", Android.Color(icon.BackgroundColor), "M0,0h108v108h-108z", evenOdd: false));
        Write(Path.Combine(drawables, "ic_launcher_foreground.xml"), Android.Vector(108,
            "The white map pin, placed as on the PC icon.", Android.Color(icon.PinColor), launcherPin, evenOdd: true));
        Write(Path.Combine(drawables, "ic_launcher_monochrome.xml"), Android.Vector(108,
            "The map pin as one color, for themed icons.", "#FFFFFFFF", launcherPin, evenOdd: true));

        // The status bar icon is the pin alone, 20dp tall and centered in 24dp.
        (double minX, double minY, double maxX, double maxY) = icon.PinBounds;
        double notificationScale = 20 / (maxY - minY);
        string notificationPin = PathData.Transform(icon.PinCommands, notificationScale,
            12 - (minX + maxX) / 2 * notificationScale, 12 - (minY + maxY) / 2 * notificationScale);
        Write(Path.Combine(drawables, "ic_notification.xml"), Android.Vector(24,
            "The map pin, white on transparent, for the status bar.", "#FFFFFFFF", notificationPin, evenOdd: true));
    }

    private static void Write(string path, byte[] bytes)
    {
        File.WriteAllBytes(path, bytes);
        Console.WriteLine($"Wrote {path}");
    }

    private static void Write(string path, string text) => Write(path, new UTF8Encoding(false).GetBytes(text));
}

/// <summary>The icon as the SVG describes it: a square background and one pin path.</summary>
internal sealed class Icon
{
    private readonly List<List<(double X, double Y)>> _outlines;

    private Icon(double size, uint backgroundColor, uint pinColor, IReadOnlyList<PathCommand> pinCommands)
    {
        Size = size;
        BackgroundColor = backgroundColor;
        PinColor = pinColor;
        PinCommands = pinCommands;
        _outlines = PathData.Flatten(pinCommands);
        IEnumerable<(double X, double Y)> points = _outlines.SelectMany(outline => outline);
        PinBounds = (points.Min(p => p.X), points.Min(p => p.Y), points.Max(p => p.X), points.Max(p => p.Y));
    }

    public double Size { get; }

    public uint BackgroundColor { get; }

    public uint PinColor { get; }

    public IReadOnlyList<PathCommand> PinCommands { get; }

    public (double MinX, double MinY, double MaxX, double MaxY) PinBounds { get; }

    public static Icon Load(string path)
    {
        XDocument doc = XDocument.Load(path);
        XNamespace svg = "http://www.w3.org/2000/svg";
        XElement root = doc.Root ?? throw new InvalidDataException($"{path} is empty.");
        double[] viewBox = (root.Attribute("viewBox")?.Value ?? "").Split([' ', ','], StringSplitOptions.RemoveEmptyEntries)
            .Select(n => double.Parse(n, CultureInfo.InvariantCulture)).ToArray();
        if (viewBox.Length != 4 || viewBox[0] != 0 || viewBox[1] != 0 || viewBox[2] != viewBox[3])
        {
            throw new InvalidDataException($"{path} needs a square viewBox starting at 0 0.");
        }

        XElement background = FindById(root, svg + "rect", "background", path);
        XElement pin = FindById(root, svg + "path", "pin", path);
        if (pin.Attribute("fill-rule")?.Value != "evenodd")
        {
            throw new InvalidDataException($"The pin in {path} must use fill-rule=\"evenodd\", which the generator draws with.");
        }

        return new Icon(viewBox[2], ParseColor(background.Attribute("fill")?.Value), ParseColor(pin.Attribute("fill")?.Value),
            PathData.Parse(pin.Attribute("d")?.Value ?? ""));
    }

    /// <summary>Draws the icon at size x size, with 16 x 16 samples a pixel, as RGBA.</summary>
    public byte[] Render(int pixels)
    {
        const int Samples = 16;
        double scale = pixels / Size;
        var edges = new List<(double X0, double Y0, double X1, double Y1)>();
        foreach (List<(double X, double Y)> outline in _outlines)
        {
            for (int i = 0; i < outline.Count; i++)
            {
                (double X, double Y) a = outline[i];
                (double X, double Y) b = outline[(i + 1) % outline.Count];
                if (a.Y != b.Y)
                {
                    edges.Add((a.X * scale, a.Y * scale, b.X * scale, b.Y * scale));
                }
            }
        }

        // Even-odd scanlines through the middle of each row of samples, counting the samples in each pixel.
        var hits = new int[pixels * pixels];
        var crossings = new List<double>();
        for (int sampleRow = 0; sampleRow < pixels * Samples; sampleRow++)
        {
            double y = (sampleRow + 0.5) / Samples;
            crossings.Clear();
            foreach ((double x0, double y0, double x1, double y1) in edges)
            {
                if ((y0 <= y && y < y1) || (y1 <= y && y < y0))
                {
                    crossings.Add(x0 + (y - y0) * (x1 - x0) / (y1 - y0));
                }
            }

            crossings.Sort();
            int rowStart = sampleRow / Samples * pixels;
            for (int i = 0; i + 1 < crossings.Count; i += 2)
            {
                int from = Math.Clamp((int)Math.Ceiling(crossings[i] * Samples - 0.5), 0, pixels * Samples);
                int to = Math.Clamp((int)Math.Ceiling(crossings[i + 1] * Samples - 0.5), 0, pixels * Samples);
                for (int sample = from; sample < to; sample++)
                {
                    hits[rowStart + sample / Samples]++;
                }
            }
        }

        var rgba = new byte[pixels * pixels * 4];
        for (int i = 0; i < hits.Length; i++)
        {
            double coverage = hits[i] / (double)(Samples * Samples);
            for (int channel = 0; channel < 3; channel++)
            {
                int shift = 16 - channel * 8;
                double from = (BackgroundColor >> shift) & 0xFF;
                double to = (PinColor >> shift) & 0xFF;
                rgba[i * 4 + channel] = (byte)Math.Round(from + (to - from) * coverage, MidpointRounding.AwayFromZero);
            }

            rgba[i * 4 + 3] = 255;
        }

        return rgba;
    }

    private static XElement FindById(XElement root, XName name, string id, string path) =>
        root.Descendants(name).FirstOrDefault(e => e.Attribute("id")?.Value == id)
        ?? throw new InvalidDataException($"{path} has no <{name.LocalName} id=\"{id}\">.");

    private static uint ParseColor(string? value)
    {
        if (value is { Length: 7 } && value[0] == '#'
            && uint.TryParse(value.AsSpan(1), NumberStyles.HexNumber, CultureInfo.InvariantCulture, out uint rgb))
        {
            return rgb;
        }

        throw new InvalidDataException($"Colors in the SVG must be written #RRGGBB, not \"{value}\".");
    }
}

/// <summary>One absolute path command: M x y, L x y, A rx ry rotation large-arc sweep x y, or Z.</summary>
internal sealed record PathCommand(char Kind, double[] Args);

internal static class PathData
{
    private static readonly Dictionary<char, int> ArgCounts = new() { ['M'] = 2, ['L'] = 2, ['A'] = 7, ['Z'] = 0 };

    public static List<PathCommand> Parse(string d)
    {
        var commands = new List<PathCommand>();
        var tokens = Tokenize(d).ToList();
        int i = 0;
        while (i < tokens.Count)
        {
            if (tokens[i].Length != 1 || !char.IsLetter(tokens[i][0]))
            {
                throw new FormatException($"Expected a path command at \"{tokens[i]}\".");
            }

            char kind = tokens[i++][0];
            if (!ArgCounts.TryGetValue(kind, out int count))
            {
                throw new FormatException($"The pin path may only use absolute M, L, A and Z commands, not {kind}.");
            }

            do
            {
                double[] args = tokens.Skip(i).Take(count).Select(t => double.Parse(t, CultureInfo.InvariantCulture)).ToArray();
                if (args.Length != count)
                {
                    throw new FormatException($"{kind} needs {count} numbers.");
                }

                i += count;
                commands.Add(new PathCommand(kind, args));
                kind = kind == 'M' ? 'L' : kind; // Extra pairs after M are lines.
            }
            while (count > 0 && i < tokens.Count && !char.IsLetter(tokens[i][0]));
        }

        return commands;
    }

    /// <summary>Scales the path by a positive factor and shifts it, keeping its arcs as arcs.</summary>
    public static string Transform(IEnumerable<PathCommand> commands, double scale, double dx, double dy)
    {
        var text = new StringBuilder();
        foreach (PathCommand c in commands)
        {
            text.Append(c.Kind);
            double[] a = c.Args;
            switch (c.Kind)
            {
                case 'M' or 'L':
                    text.Append($"{N(a[0] * scale + dx)},{N(a[1] * scale + dy)}");
                    break;
                case 'A':
                    text.Append($"{N(a[0] * scale)},{N(a[1] * scale)} {N(a[2])} {N(a[3])} {N(a[4])} {N(a[5] * scale + dx)},{N(a[6] * scale + dy)}");
                    break;
            }
        }

        return text.ToString();
    }

    /// <summary>Turns the path into closed outlines of points, with arcs cut into steps of a quarter degree.</summary>
    public static List<List<(double X, double Y)>> Flatten(IEnumerable<PathCommand> commands)
    {
        var outlines = new List<List<(double X, double Y)>>();
        List<(double X, double Y)>? current = null;
        (double X, double Y) at = (0, 0);
        foreach (PathCommand c in commands)
        {
            double[] a = c.Args;
            switch (c.Kind)
            {
                case 'M':
                    current = [];
                    outlines.Add(current);
                    at = (a[0], a[1]);
                    current.Add(at);
                    break;
                case 'L':
                    at = (a[0], a[1]);
                    Require(current).Add(at);
                    break;
                case 'A':
                    Require(current).AddRange(ArcPoints(at, a[0], a[1], a[2], a[3] != 0, a[4] != 0, (a[5], a[6])));
                    at = (a[5], a[6]);
                    break;
                case 'Z':
                    current = null;
                    break;
            }
        }

        return outlines;
    }

    private static List<(double X, double Y)> Require(List<(double X, double Y)>? outline) =>
        outline ?? throw new FormatException("Each part of the pin path must start with M.");

    // The SVG spec's endpoint to center conversion (SVG 1.1, appendix F.6.5 and F.6.6).
    private static IEnumerable<(double X, double Y)> ArcPoints((double X, double Y) from, double rx, double ry, double degrees,
        bool largeArc, bool sweep, (double X, double Y) to)
    {
        rx = Math.Abs(rx);
        ry = Math.Abs(ry);
        if (rx == 0 || ry == 0)
        {
            yield return to;
            yield break;
        }

        double phi = degrees * Math.PI / 180, cos = Math.Cos(phi), sin = Math.Sin(phi);
        double hx = (from.X - to.X) / 2, hy = (from.Y - to.Y) / 2;
        double x1 = cos * hx + sin * hy, y1 = -sin * hx + cos * hy;
        double lambda = x1 * x1 / (rx * rx) + y1 * y1 / (ry * ry);
        if (lambda > 1)
        {
            rx *= Math.Sqrt(lambda);
            ry *= Math.Sqrt(lambda);
        }

        double num = rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1;
        double den = rx * rx * y1 * y1 + ry * ry * x1 * x1;
        double factor = Math.Sqrt(Math.Max(0, num / den)) * (largeArc == sweep ? -1 : 1);
        double cx1 = factor * rx * y1 / ry, cy1 = -factor * ry * x1 / rx;
        double cx = cos * cx1 - sin * cy1 + (from.X + to.X) / 2, cy = sin * cx1 + cos * cy1 + (from.Y + to.Y) / 2;

        double start = Math.Atan2((y1 - cy1) / ry, (x1 - cx1) / rx);
        double delta = Math.Atan2((-y1 - cy1) / ry, (-x1 - cx1) / rx) - start;
        if (sweep && delta < 0)
        {
            delta += 2 * Math.PI;
        }
        else if (!sweep && delta > 0)
        {
            delta -= 2 * Math.PI;
        }

        int steps = Math.Max(1, (int)Math.Ceiling(Math.Abs(delta) / (Math.PI / 720)));
        for (int i = 1; i < steps; i++)
        {
            double t = start + delta * i / steps;
            double ex = rx * Math.Cos(t), ey = ry * Math.Sin(t);
            yield return (cos * ex - sin * ey + cx, sin * ex + cos * ey + cy);
        }

        yield return to;
    }

    private static IEnumerable<string> Tokenize(string d)
    {
        int i = 0;
        while (i < d.Length)
        {
            char ch = d[i];
            if (char.IsWhiteSpace(ch) || ch == ',')
            {
                i++;
            }
            else if (char.IsLetter(ch) && ch != 'e' && ch != 'E')
            {
                yield return ch.ToString();
                i++;
            }
            else
            {
                int start = i++;
                while (i < d.Length && (char.IsDigit(d[i]) || d[i] == '.' || d[i] == 'e' || d[i] == 'E'
                    || ((d[i] == '-' || d[i] == '+') && (d[i - 1] == 'e' || d[i - 1] == 'E'))))
                {
                    i++;
                }

                yield return d[start..i];
            }
        }
    }

    private static string N(double value)
    {
        string text = Math.Round(value, 3).ToString("0.###", CultureInfo.InvariantCulture);
        return text == "-0" ? "0" : text;
    }
}

internal static class Android
{
    public static string Color(uint rgb) => $"#{rgb:X6}";

    public static string Vector(int size, string comment, string color, string pathData, bool evenOdd) =>
        $"""
        <?xml version="1.0" encoding="utf-8"?>
        <!-- {comment} Made from assets/icon/waypoint.svg by tools/IconGen. Don't edit by hand. -->
        <vector xmlns:android="http://schemas.android.com/apk/res/android"
            android:width="{size}dp"
            android:height="{size}dp"
            android:viewportWidth="{size}"
            android:viewportHeight="{size}">
            <path
                android:fillColor="{color}"{(evenOdd ? "\n        android:fillType=\"evenOdd\"" : "")}
                android:pathData="{pathData}" />
        </vector>

        """.Replace("\r\n", "\n");
}

internal static class Png
{
    private static readonly uint[] CrcTable = Enumerable.Range(0, 256).Select(n =>
    {
        uint c = (uint)n;
        for (int k = 0; k < 8; k++)
        {
            c = (c & 1) != 0 ? 0xEDB88320u ^ (c >> 1) : c >> 1;
        }

        return c;
    }).ToArray();

    /// <summary>Encodes 8-bit RGBA as a PNG, picking each row's filter by the smallest sum of bytes.</summary>
    public static byte[] Encode(byte[] rgba, int size)
    {
        int stride = size * 4;
        var filtered = new MemoryStream();
        var candidate = new byte[stride];
        var best = new byte[stride];
        for (int y = 0; y < size; y++)
        {
            long bestScore = long.MaxValue;
            byte bestFilter = 0;
            for (byte filter = 0; filter <= 4; filter++)
            {
                long score = 0;
                for (int x = 0; x < stride; x++)
                {
                    int raw = rgba[y * stride + x];
                    int left = x >= 4 ? rgba[y * stride + x - 4] : 0;
                    int up = y > 0 ? rgba[(y - 1) * stride + x] : 0;
                    int upLeft = x >= 4 && y > 0 ? rgba[(y - 1) * stride + x - 4] : 0;
                    int predicted = filter switch
                    {
                        1 => left,
                        2 => up,
                        3 => (left + up) / 2,
                        4 => Paeth(left, up, upLeft),
                        _ => 0,
                    };
                    candidate[x] = (byte)(raw - predicted);
                    score += Math.Abs((int)(sbyte)candidate[x]);
                }

                if (score < bestScore)
                {
                    bestScore = score;
                    bestFilter = filter;
                    Array.Copy(candidate, best, stride);
                }
            }

            filtered.WriteByte(bestFilter);
            filtered.Write(best);
        }

        var compressed = new MemoryStream();
        using (var zlib = new ZLibStream(compressed, CompressionLevel.SmallestSize, leaveOpen: true))
        {
            zlib.Write(filtered.ToArray());
        }

        var png = new MemoryStream();
        png.Write([0x89, (byte)'P', (byte)'N', (byte)'G', 0x0D, 0x0A, 0x1A, 0x0A]);
        var header = new byte[13];
        WriteBigEndian(header, 0, (uint)size);
        WriteBigEndian(header, 4, (uint)size);
        header[8] = 8; // bits per channel
        header[9] = 6; // RGBA
        Chunk(png, "IHDR", header);
        Chunk(png, "IDAT", compressed.ToArray());
        Chunk(png, "IEND", []);
        return png.ToArray();
    }

    private static int Paeth(int a, int b, int c)
    {
        int p = a + b - c, pa = Math.Abs(p - a), pb = Math.Abs(p - b), pc = Math.Abs(p - c);
        return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
    }

    private static void Chunk(Stream png, string type, byte[] data)
    {
        var four = new byte[4];
        WriteBigEndian(four, 0, (uint)data.Length);
        png.Write(four);
        byte[] typeAndData = [.. Encoding.ASCII.GetBytes(type), .. data];
        png.Write(typeAndData);
        uint crc = 0xFFFFFFFFu;
        foreach (byte b in typeAndData)
        {
            crc = CrcTable[(crc ^ b) & 0xFF] ^ (crc >> 8);
        }

        WriteBigEndian(four, 0, crc ^ 0xFFFFFFFFu);
        png.Write(four);
    }

    private static void WriteBigEndian(byte[] buffer, int offset, uint value)
    {
        buffer[offset] = (byte)(value >> 24);
        buffer[offset + 1] = (byte)(value >> 16);
        buffer[offset + 2] = (byte)(value >> 8);
        buffer[offset + 3] = (byte)value;
    }
}

internal static class Ico
{
    /// <summary>Packs PNG images into an .ico, which Windows reads since Vista.</summary>
    public static byte[] Encode(IEnumerable<(int Size, byte[] Png)> images)
    {
        var list = images.ToList();
        var ico = new MemoryStream();
        var writer = new BinaryWriter(ico);
        writer.Write((ushort)0);
        writer.Write((ushort)1); // icon
        writer.Write((ushort)list.Count);
        int offset = 6 + 16 * list.Count;
        foreach ((int size, byte[] png) in list)
        {
            writer.Write((byte)(size >= 256 ? 0 : size));
            writer.Write((byte)(size >= 256 ? 0 : size));
            writer.Write((byte)0); // no palette
            writer.Write((byte)0);
            writer.Write((ushort)1); // planes
            writer.Write((ushort)32); // bits per pixel
            writer.Write((uint)png.Length);
            writer.Write((uint)offset);
            offset += png.Length;
        }

        foreach ((_, byte[] png) in list)
        {
            writer.Write(png);
        }

        writer.Flush();
        return ico.ToArray();
    }
}
