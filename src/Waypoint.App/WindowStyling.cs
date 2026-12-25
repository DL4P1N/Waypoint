using System;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;

namespace Waypoint.App;

/// <summary>
/// Turns off Windows 11's rounded corners and its own border, and uses a dark title bar on a dark background. Every
/// window and menu is solid: nothing behind it shows through.
/// </summary>
public static class WindowStyling
{
    /// <summary>Whether the picked background is dark, so Windows draws its own frame and title bar dark to match.</summary>
    public static bool Dark { get; private set; } = true;

    private const int UseImmersiveDarkMode = 20;
    private const int WindowCornerPreference = 33;
    private const int BorderColor = 34;
    private const int DoNotRound = 1;
    private const uint NoBorder = 0xFFFFFFFE;

    private const int StyleIndex = -16;
    private const long ResizeFrame = 0x00040000;
    private const int NonClientLeftButtonDown = 0x00A1;
    private const int CaptureChanged = 0x0215;
    private const int SetCursorMessage = 0x0020;
    private const int MouseMove = 0x0200;
    private const int LeftButtonUp = 0x0202;
    private const int HitLeft = 10;
    private const int HitBottomRight = 17;
    private const uint KeepPlaceAndRedrawFrame = 0x0001 | 0x0002 | 0x0004 | 0x0010 | 0x0020 | 0x0200;
    private const uint KeepOrderAndFocus = 0x0004 | 0x0010;

    public static void Apply(Window window)
    {
        TextScaling.Follow(window);
        window.SourceInitialized += (_, _) =>
        {
            var handle = new WindowInteropHelper(window).Handle;
            Apply(handle);
            Solid(window, handle);
            if (window.ResizeMode is ResizeMode.CanResize or ResizeMode.CanResizeWithGrip)
            {
                ResizeWithoutFrame(window, handle);
            }
        };
    }

    public static void Apply(IntPtr handle)
    {
        var enabled = Dark ? 1 : 0;
        var corners = DoNotRound;
        DwmSetWindowAttribute(handle, UseImmersiveDarkMode, ref enabled, sizeof(int));
        DwmSetWindowAttribute(handle, WindowCornerPreference, ref corners, sizeof(int));
    }

    /// <summary>
    /// Follows a new background in every open window: Windows' dark mode only on a dark one, and the fill shown before
    /// WPF draws in the new page color.
    /// </summary>
    public static void Restyle(bool dark)
    {
        Dark = dark;
        if (Application.Current is not { } app)
        {
            return;
        }

        foreach (Window window in app.Windows)
        {
            var handle = new WindowInteropHelper(window).Handle;
            if (handle != IntPtr.Zero)
            {
                Apply(handle);
                Solid(window, handle);
            }
        }
    }

    /// <summary>
    /// Fills what Windows shows before WPF has drawn, such as while the window grows, with the window's own
    /// background rather than white, and leaves off Windows 11's border so the window's own rule is the only edge.
    /// </summary>
    private static void Solid(Window window, IntPtr handle)
    {
        if (handle == IntPtr.Zero)
        {
            return;
        }

        if (HwndSource.FromHwnd(handle) is { CompositionTarget: { } target } && window.Background is SolidColorBrush background)
        {
            target.BackgroundColor = background.Color;
        }

        HideSystemBorder(handle);
    }

    /// <summary>Leaves off the thin border Windows 11 draws around windows and menus, which have their own.</summary>
    public static void HideSystemBorder(IntPtr handle)
    {
        if (handle == IntPtr.Zero)
        {
            return;
        }

        var border = unchecked((int)NoBorder);
        DwmSetWindowAttribute(handle, BorderColor, ref border, sizeof(int));
    }

    /// <summary>
    /// Windows 11 paints its own frame color, in a lighter gray, around any window with a resize frame, so this window
    /// never has one. Moving works without it. Windows' own resizing doesn't, so dragging an edge or corner is done
    /// here, and so are the resize cursors Windows only shows on windows with the frame.
    /// </summary>
    private static void ResizeWithoutFrame(Window owner, IntPtr handle)
    {
        SetResizeFrame(handle, false);
        var edge = 0;
        var start = default(NativePoint);
        var bounds = default(NativeRect);
        HwndSource.FromHwnd(handle)?.AddHook((IntPtr window, int message, IntPtr wParam, IntPtr lParam, ref bool handled) =>
        {
            switch (message)
            {
                case NonClientLeftButtonDown when (int)wParam is >= HitLeft and <= HitBottomRight:
                    edge = (int)wParam;
                    GetCursorPos(out start);
                    GetWindowRect(window, out bounds);
                    SetCapture(window);
                    handled = true;
                    break;
                case MouseMove when edge != 0:
                    GetCursorPos(out var now);
                    Resize(owner, window, edge, bounds, now.X - start.X, now.Y - start.Y);
                    handled = true;
                    break;
                case LeftButtonUp when edge != 0:
                    edge = 0;
                    ReleaseCapture();
                    handled = true;
                    break;
                case CaptureChanged when edge != 0:
                    edge = 0;
                    break;
                case SetCursorMessage when ResizeCursor((short)(lParam.ToInt64() & 0xFFFF)) is { } cursor:
                    SetCursor(LoadCursor(IntPtr.Zero, cursor));
                    handled = true;
                    return 1;
            }

            return IntPtr.Zero;
        });
    }

    private static void Resize(Window owner, IntPtr handle, int edge, NativeRect bounds, int dx, int dy)
    {
        var scale = VisualTreeHelper.GetDpi(owner);
        var minWidth = (int)Math.Ceiling((double.IsNaN(owner.MinWidth) ? 0 : owner.MinWidth) * scale.DpiScaleX);
        var minHeight = (int)Math.Ceiling((double.IsNaN(owner.MinHeight) ? 0 : owner.MinHeight) * scale.DpiScaleY);
        var (left, top, right, bottom) = Resized(edge, (bounds.Left, bounds.Top, bounds.Right, bounds.Bottom), dx, dy, minWidth, minHeight);
        SetWindowPos(handle, IntPtr.Zero, left, top, right - left, bottom - top, KeepOrderAndFocus);
    }

    /// <summary>
    /// The window's edges after dragging <paramref name="edge"/> (a hit-test code: 10 left, 11 right, 12 top,
    /// 13 to 17 the corners and bottom) by the pointer's movement, never smaller than the minimum size.
    /// </summary>
    internal static (int Left, int Top, int Right, int Bottom) Resized(int edge, (int Left, int Top, int Right, int Bottom) bounds, int dx, int dy, int minWidth, int minHeight)
    {
        var (left, top, right, bottom) = bounds;
        if (edge is 10 or 13 or 16)
        {
            left = Math.Min(bounds.Left + dx, right - minWidth);
        }

        if (edge is 11 or 14 or 17)
        {
            right = Math.Max(bounds.Right + dx, left + minWidth);
        }

        if (edge is 12 or 13 or 14)
        {
            top = Math.Min(bounds.Top + dy, bottom - minHeight);
        }

        if (edge is 15 or 16 or 17)
        {
            bottom = Math.Max(bounds.Bottom + dy, top + minHeight);
        }

        return (left, top, right, bottom);
    }

    /// <summary>The arrow for an edge or corner, from the standard cursor ids. Null anywhere else.</summary>
    private static int? ResizeCursor(int hit) => hit switch
    {
        10 or 11 => 32644,
        12 or 15 => 32645,
        13 or 17 => 32642,
        14 or 16 => 32643,
        _ => null,
    };

    private static void SetResizeFrame(IntPtr handle, bool on)
    {
        var style = (long)GetWindowLongPtr(handle, StyleIndex);
        var wanted = on ? style | ResizeFrame : style & ~ResizeFrame;
        if (wanted == style)
        {
            return;
        }

        SetWindowLongPtr(handle, StyleIndex, (IntPtr)wanted);
        if (!on)
        {
            SetWindowPos(handle, IntPtr.Zero, 0, 0, 0, 0, KeepPlaceAndRedrawFrame);
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct NativePoint
    {
        public int X;
        public int Y;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct NativeRect
    {
        public int Left;
        public int Top;
        public int Right;
        public int Bottom;
    }

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);

    [DllImport("user32.dll", EntryPoint = "GetWindowLongPtrW")]
    private static extern IntPtr GetWindowLongPtr(IntPtr hwnd, int index);

    [DllImport("user32.dll", EntryPoint = "SetWindowLongPtrW")]
    private static extern IntPtr SetWindowLongPtr(IntPtr hwnd, int index, IntPtr value);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetCursorPos(out NativePoint point);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetWindowRect(IntPtr hwnd, out NativeRect rect);

    [DllImport("user32.dll")]
    private static extern IntPtr SetCapture(IntPtr hwnd);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool ReleaseCapture();

    [DllImport("user32.dll")]
    private static extern IntPtr LoadCursor(IntPtr instance, int cursor);

    [DllImport("user32.dll")]
    private static extern IntPtr SetCursor(IntPtr cursor);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool SetWindowPos(IntPtr hwnd, IntPtr after, int x, int y, int width, int height, uint flags);
}
