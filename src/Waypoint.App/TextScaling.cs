using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using Waypoint.Core.Theme;

namespace Waypoint.App;

/// <summary>
/// Settings, Look, Text size. Everything in a window, a menu or a tip is laid out as usual and drawn
/// <see cref="Scale"/> times that size, by the TextScale resource in App.xaml's shared templates, so no page has to
/// know about it and text stays sharp. Only a window's own size on screen is worked out here and in ItemsWindow.
/// </summary>
internal static class TextScaling
{
    private const string ResourceKey = "TextScale";

    /// <summary>The width a dialog or card has at the normal text size.</summary>
    private static readonly DependencyProperty UsualWidthProperty = DependencyProperty.RegisterAttached(
        "UsualWidth", typeof(double), typeof(TextScaling), new PropertyMetadata(double.NaN));

    /// <summary>How many times its normal size everything is shown.</summary>
    public static double Scale { get; private set; } = 1;

    /// <summary>Raised after another size is picked, for what isn't a window.</summary>
    public static event Action? Changed;

    /// <summary>Shows every open window, and those opened after, at this size.</summary>
    public static void Apply(TextSize size)
    {
        if (Application.Current is not { } app || size.Scale == Scale)
        {
            return;
        }

        Scale = size.Scale;
        var transform = new ScaleTransform(Scale, Scale);
        transform.Freeze();
        app.Resources[ResourceKey] = transform;

        foreach (Window window in app.Windows)
        {
            if (window is ItemsWindow main)
            {
                main.FitTextSize();
            }
            else
            {
                Fit(window);
            }
        }

        CornerCards.PlaceAgain();
        Changed?.Invoke();
    }

    /// <summary>
    /// Keeps a dialog or card as wide as its text size needs, and no taller than its screen, past which it scrolls.
    /// A window that can be resized sees to its own size.
    /// </summary>
    public static void Follow(Window window)
    {
        if (window.ResizeMode != ResizeMode.NoResize)
        {
            return;
        }

        window.SetValue(UsualWidthProperty, window.Width);
        Fit(window);
        window.SourceInitialized += (_, _) => Fit(window);
    }

    private static void Fit(Window window)
    {
        if (window.ReadLocalValue(UsualWidthProperty) is not double usual)
        {
            return;
        }

        var screen = ItemsWindow.ScreenSizeOf(window);
        window.MaxHeight = window is ICornerCard ? Math.Max(0, screen.Height - (2 * CornerCards.ScreenMargin)) : screen.Height;
        if (double.IsNaN(usual))
        {
            return;
        }

        var width = Math.Min(usual * Scale, screen.Width);
        if (window.IsLoaded && window is not ICornerCard)
        {
            // Quick add is hidden rather than closed, so it keeps its middle where it was.
            window.Left -= (width - window.Width) / 2;
        }

        window.Width = width;
    }
}

/// <summary>
/// Holds what's in a dialog or card, and scrolls it only when it's taller than the screen has room for. It leaves the
/// arrow and page keys to the dialog, and moving to a part out of view brings it in.
/// </summary>
public sealed class DialogScroll : ScrollViewer
{
    protected override void OnKeyDown(KeyEventArgs e)
    {
    }
}
