using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Animation;

namespace Waypoint.App;

/// <summary>
/// The app's motion, kept calm and short (docs/design/look.md, Motion): things ease out over 120 to 250 ms and never bounce.
/// Nothing moves when Windows' "Animation effects" is off, or when <see cref="Off"/> is set, as the UI tests do, so
/// every change lands at once.
/// </summary>
public static class Motion
{
    /// <summary>Hover and press fills.</summary>
    public static readonly Duration Quick = new(TimeSpan.FromMilliseconds(120));

    /// <summary>Rows, cards and the side list's mark.</summary>
    public static readonly Duration Medium = new(TimeSpan.FromMilliseconds(180));

    /// <summary>A page coming in, and a window opening.</summary>
    public static readonly Duration Slow = new(TimeSpan.FromMilliseconds(240));

    /// <summary>How far a page slides as it comes in.</summary>
    public const double PageSlide = 10;

    /// <summary>The one easing everything uses: fast at the start, settling gently, with no overshoot.</summary>
    public static IEasingFunction Ease { get; } = Frozen(new QuinticEase { EasingMode = EasingMode.EaseOut });

    /// <summary>Set by the UI tests, or by WAYPOINT_REDUCE_MOTION=1, so every change lands at once.</summary>
    public static bool Off { get; set; } = Environment.GetEnvironmentVariable("WAYPOINT_REDUCE_MOTION") == "1";

    /// <summary>
    /// Whether anything moves. Read each time, so turning off "Animation effects" in Windows' settings takes effect
    /// straight away: that switch is the one <see cref="SystemParameters.ClientAreaAnimation"/> reads.
    /// </summary>
    public static bool Enabled => !Off && SystemParameters.ClientAreaAnimation;

    private static IEasingFunction Frozen(EasingFunctionBase ease)
    {
        ease.Freeze();
        return ease;
    }

    /// <summary>An eased animation from <paramref name="from"/> to <paramref name="to"/> that lets go when done.</summary>
    public static DoubleAnimation Tween(double? from, double to, Duration duration) =>
        new() { From = from, To = to, Duration = duration, EasingFunction = Ease, FillBehavior = FillBehavior.Stop };

    /// <summary>
    /// A page coming in: it fades up and slides a little way in from the right. It lets go at the end, so the page is
    /// left exactly as it was laid out.
    /// </summary>
    public static void PageIn(UIElement page)
    {
        if (!Enabled)
        {
            return;
        }

        var shift = Shift(page);
        page.BeginAnimation(UIElement.OpacityProperty, Tween(0, 1, Slow));
        shift.BeginAnimation(TranslateTransform.XProperty, Tween(PageSlide, 0, Slow));
    }

    /// <summary>Fades and lifts an element in, such as a card that just appeared or a row that was just added.</summary>
    public static void FadeIn(UIElement element, double rise = 6, Duration? duration = null)
    {
        if (!Enabled)
        {
            return;
        }

        var length = duration ?? Medium;
        element.BeginAnimation(UIElement.OpacityProperty, Tween(0, 1, length));
        if (rise != 0)
        {
            Shift(element).BeginAnimation(TranslateTransform.YProperty, Tween(rise, 0, length));
        }
    }

    /// <summary>
    /// A row going away: it fades and folds up to nothing, and <paramref name="done"/> runs once it has. With motion
    /// off, <paramref name="done"/> runs straight away.
    /// </summary>
    public static void Fold(FrameworkElement element, Action done)
    {
        if (!Enabled || element.ActualHeight <= 0)
        {
            done();
            return;
        }

        element.ClipToBounds = true;
        var height = new DoubleAnimation(element.ActualHeight, 0, Medium) { EasingFunction = Ease, FillBehavior = FillBehavior.HoldEnd };
        height.Completed += (_, _) => done();
        element.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(0, Medium) { EasingFunction = Ease, FillBehavior = FillBehavior.HoldEnd });
        element.BeginAnimation(FrameworkElement.HeightProperty, height);
    }

    /// <summary>A window or popup opening: its content fades up from a touch smaller.</summary>
    public static void Open(FrameworkElement content)
    {
        if (!Enabled)
        {
            return;
        }

        // The transform's own scale is 1: the tween starts from a touch smaller and lets go at the end, so whatever it
        // holds afterwards is what's left showing. A base of 0.98 would leave the window slightly shrunk and blurry.
        var scale = new ScaleTransform();
        content.RenderTransformOrigin = new Point(0.5, 0.5);
        content.RenderTransform = scale;
        content.BeginAnimation(UIElement.OpacityProperty, Tween(0, 1, Medium));
        scale.BeginAnimation(ScaleTransform.ScaleXProperty, Tween(0.98, 1, Medium));
        scale.BeginAnimation(ScaleTransform.ScaleYProperty, Tween(0.98, 1, Medium));
    }

    /// <summary>Moves an element's offset to a new place, eased, or straight there with motion off.</summary>
    public static void MoveTo(TranslateTransform shift, double y)
    {
        if (!Enabled)
        {
            shift.BeginAnimation(TranslateTransform.YProperty, null);
            shift.Y = y;
            return;
        }

        var from = shift.Y;
        shift.Y = y;
        shift.BeginAnimation(TranslateTransform.YProperty, Tween(from, y, Medium));
    }

    /// <summary>The element's own translate, made once, so a slide never replaces a transform it already had.</summary>
    private static TranslateTransform Shift(UIElement element)
    {
        switch (element.RenderTransform)
        {
            case TranslateTransform shift when !shift.IsFrozen:
                return shift;
            case TransformGroup group when !group.IsFrozen:
                foreach (var child in group.Children)
                {
                    if (child is TranslateTransform found && !found.IsFrozen)
                    {
                        return found;
                    }
                }

                var added = new TranslateTransform();
                group.Children.Add(added);
                return added;
        }

        var made = new TranslateTransform();
        element.RenderTransform = element.RenderTransform is { } existing && existing != Transform.Identity
            ? new TransformGroup { Children = { existing, made } }
            : made;
        return made;
    }

    /// <summary>
    /// Set on a card, bar or panel that comes and goes: each time it's shown it fades and lifts in, rather than
    /// appearing all at once.
    /// </summary>
    public static readonly DependencyProperty FadeOnShowProperty = DependencyProperty.RegisterAttached(
        "FadeOnShow", typeof(bool), typeof(Motion), new PropertyMetadata(false, OnFadeOnShowChanged));

    public static bool GetFadeOnShow(DependencyObject element) => (bool)element.GetValue(FadeOnShowProperty);

    public static void SetFadeOnShow(DependencyObject element, bool value) => element.SetValue(FadeOnShowProperty, value);

    private static void OnFadeOnShowChanged(DependencyObject element, DependencyPropertyChangedEventArgs e)
    {
        if (element is UIElement shown)
        {
            shown.IsVisibleChanged -= OnShown;
            if ((bool)e.NewValue)
            {
                shown.IsVisibleChanged += OnShown;
            }
        }
    }

    private static void OnShown(object sender, DependencyPropertyChangedEventArgs e)
    {
        if (e.NewValue is true && sender is UIElement shown)
        {
            FadeIn(shown, rise: 4);
        }
    }

    /// <summary>
    /// Set on a window or a popup's content: it fades up from a touch smaller as it opens. Windows get it from the
    /// shared AppWindow style.
    /// </summary>
    public static readonly DependencyProperty OpensProperty = DependencyProperty.RegisterAttached(
        "Opens", typeof(bool), typeof(Motion), new PropertyMetadata(false, OnOpensChanged));

    public static bool GetOpens(DependencyObject element) => (bool)element.GetValue(OpensProperty);

    public static void SetOpens(DependencyObject element, bool value) => element.SetValue(OpensProperty, value);

    private static void OnOpensChanged(DependencyObject element, DependencyPropertyChangedEventArgs e)
    {
        if (element is FrameworkElement opening)
        {
            opening.Loaded -= OnOpened;
            if ((bool)e.NewValue)
            {
                opening.Loaded += OnOpened;
            }
        }
    }

    private static void OnOpened(object sender, RoutedEventArgs e)
    {
        // A window's own transform can't be animated, so its content opens instead.
        var content = sender is Window { Content: FrameworkElement inside } ? inside : sender as FrameworkElement;
        if (content is not null)
        {
            Open(content);
        }
    }

    /// <summary>Set by a row's data when the row was just added, so it fades in rather than popping into place.</summary>
    public static readonly DependencyProperty EntersProperty = DependencyProperty.RegisterAttached(
        "Enters", typeof(bool), typeof(Motion), new PropertyMetadata(false, OnEntersChanged));

    public static bool GetEnters(DependencyObject element) => (bool)element.GetValue(EntersProperty);

    public static void SetEnters(DependencyObject element, bool value) => element.SetValue(EntersProperty, value);

    private static void OnEntersChanged(DependencyObject element, DependencyPropertyChangedEventArgs e)
    {
        // Started as the row is made, before it's first drawn, so it never shows for a frame at full strength.
        if (e.NewValue is true && element is UIElement row)
        {
            FadeIn(row, rise: -6);
        }
    }
}

/// <summary>
/// An opacity animation for templates and styles, as XAML can't ask whether motion is on. With motion off it sits at
/// its end value from the first frame, so a hover or a selection still shows, just at once.
/// </summary>
public sealed class Fade : DoubleAnimation
{
    public Fade()
    {
        Duration = Motion.Quick;
        EasingFunction = Motion.Ease;
    }

    protected override Freezable CreateInstanceCore() => new Fade();

    protected override double GetCurrentValueCore(double defaultOriginValue, double defaultDestinationValue, AnimationClock animationClock) =>
        Motion.Enabled ? base.GetCurrentValueCore(defaultOriginValue, defaultDestinationValue, animationClock) : To ?? defaultDestinationValue;
}

/// <summary>A turn for templates, such as a section's chevron, that lands at once with motion off.</summary>
public sealed class Turn : DoubleAnimation
{
    public Turn()
    {
        Duration = Motion.Medium;
        EasingFunction = Motion.Ease;
    }

    protected override Freezable CreateInstanceCore() => new Turn();

    protected override double GetCurrentValueCore(double defaultOriginValue, double defaultDestinationValue, AnimationClock animationClock) =>
        Motion.Enabled ? base.GetCurrentValueCore(defaultOriginValue, defaultDestinationValue, animationClock) : To ?? defaultDestinationValue;
}

/// <summary>The side list's mark sliding between pages. Kept here so the window's code stays about pages.</summary>
internal static class SideMark
{
    /// <summary>Puts <paramref name="mark"/> beside <paramref name="row"/>, sliding it there, or hides it when no page is picked.</summary>
    public static void Follow(FrameworkElement mark, TranslateTransform shift, FrameworkElement? row, FrameworkElement within)
    {
        if (row is null || !row.IsVisible || row.ActualHeight <= 0)
        {
            var from = mark.Opacity;
            mark.Opacity = 0;
            mark.BeginAnimation(UIElement.OpacityProperty, Motion.Enabled && from > 0 ? Motion.Tween(from, 0, Motion.Quick) : null);
            return;
        }

        var top = row.TranslatePoint(new Point(0, 0), within).Y;
        var height = row.ActualHeight - 2;
        // Hidden is the mark's own value, not one part way through fading.
        var wasHidden = !(mark.ReadLocalValue(UIElement.OpacityProperty) is double local && local >= 1);
        mark.Height = height;
        if (wasHidden)
        {
            shift.BeginAnimation(TranslateTransform.YProperty, null);
            shift.Y = top;
            mark.Opacity = 1;
            mark.BeginAnimation(UIElement.OpacityProperty, Motion.Enabled ? Motion.Tween(0, 1, Motion.Quick) : null);
            return;
        }

        Motion.MoveTo(shift, top);
    }
}
