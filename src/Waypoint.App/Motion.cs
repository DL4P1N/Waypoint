using System;
using System.Collections;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Collections.Specialized;
using System.Linq;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Documents;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;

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

    /// <summary>A hover or a pick fading back out, a touch slower than it came in.</summary>
    public static readonly Duration Out = new(TimeSpan.FromMilliseconds(200));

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
    /// A page coming in: it fades up and slides a little way in from the right, or from the left with
    /// <paramref name="back"/>, such as last week or last month. It lets go at the end, so the page is left exactly as
    /// it was laid out. Used for the window's pages and for the sections and views within them.
    /// </summary>
    public static void PageIn(UIElement page, bool back = false)
    {
        if (!Enabled)
        {
            return;
        }

        var shift = Shift(page);

        // It takes over from a card's lift, if the page was one that fades in on its own as well.
        shift.BeginAnimation(TranslateTransform.YProperty, null);
        page.BeginAnimation(UIElement.OpacityProperty, Tween(0, 1, Slow));
        shift.BeginAnimation(TranslateTransform.XProperty, Tween(back ? -PageSlide : PageSlide, 0, Slow));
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

        // What it clipped before is kept, so putting it back restores that rather than leaving it clipped.
        if (element.ReadLocalValue(ClippedBeforeProperty) == DependencyProperty.UnsetValue)
        {
            element.SetValue(ClippedBeforeProperty, element.ReadLocalValue(UIElement.ClipToBoundsProperty) is bool own ? own : NotSetHere);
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
        if (element is FrameworkElement shown)
        {
            shown.IsVisibleChanged -= OnShown;
            shown.Loaded -= OnReady;
            shown.Unloaded -= OnGone;
            if ((bool)e.NewValue)
            {
                shown.IsVisibleChanged += OnShown;
                shown.Loaded += OnReady;
                shown.Unloaded += OnGone;
            }
        }
    }

    /// <summary>
    /// Set once the element has been loaded, so it fades only when it's shown on a page that's already up. A part
    /// that's visible from the moment it's made, such as a row's details when the rows are drawn again, comes in with
    /// its row instead of fading on every redraw.
    /// </summary>
    private static readonly DependencyProperty ReadyProperty = DependencyProperty.RegisterAttached(
        "Ready", typeof(bool), typeof(Motion), new PropertyMetadata(false));

    private static void OnReady(object sender, RoutedEventArgs e) => ((DependencyObject)sender).SetValue(ReadyProperty, true);

    private static void OnGone(object sender, RoutedEventArgs e) => ((DependencyObject)sender).SetValue(ReadyProperty, false);

    /// <summary>
    /// Set while a part that was just hidden hasn't been drawn hidden yet, so a page that hides a part and shows it
    /// again in one go, as it redraws, doesn't make it fade.
    /// </summary>
    private static readonly DependencyProperty BlinkProperty = DependencyProperty.RegisterAttached(
        "Blink", typeof(object), typeof(Motion), new PropertyMetadata(null));

    private static void OnShown(object sender, DependencyPropertyChangedEventArgs e)
    {
        if (sender is not UIElement shown)
        {
            return;
        }

        if (e.NewValue is false)
        {
            var blink = new object();
            shown.SetValue(BlinkProperty, blink);
            shown.Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Render, () =>
            {
                if (shown.GetValue(BlinkProperty) == blink)
                {
                    shown.ClearValue(BlinkProperty);
                }
            });
            return;
        }

        var blinked = shown.GetValue(BlinkProperty) is not null;
        shown.ClearValue(BlinkProperty);
        if ((bool)shown.GetValue(ReadyProperty) && !blinked)
        {
            if (GetAppears(shown))
            {
                FadeIn(shown, rise: 0, Quick);
            }
            else
            {
                FadeIn(shown, rise: 4);
            }
        }
    }

    /// <summary>
    /// Set on a small mark that comes and goes, such as a check box's tick or a picked choice's dot: it fades in
    /// over 120 ms when shown, without moving.
    /// </summary>
    public static readonly DependencyProperty AppearsProperty = DependencyProperty.RegisterAttached(
        "Appears", typeof(bool), typeof(Motion), new PropertyMetadata(false, OnAppearsChanged));

    public static bool GetAppears(DependencyObject element) => (bool)element.GetValue(AppearsProperty);

    public static void SetAppears(DependencyObject element, bool value) => element.SetValue(AppearsProperty, value);

    private static void OnAppearsChanged(DependencyObject element, DependencyPropertyChangedEventArgs e) =>
        OnFadeOnShowChanged(element, e);

    /// <summary>
    /// For a fill or highlight in a template, such as a picked row's or a checked box's: bound to whether it shows,
    /// it fades in over 120 ms and out over 200 ms. While the control is being made it's simply set, so rows drawn
    /// again don't all fade.
    /// </summary>
    public static readonly DependencyProperty LitProperty = DependencyProperty.RegisterAttached(
        "Lit", typeof(bool?), typeof(Motion), new PropertyMetadata(null, OnLitChanged));

    public static bool? GetLit(DependencyObject element) => (bool?)element.GetValue(LitProperty);

    public static void SetLit(DependencyObject element, bool? value) => element.SetValue(LitProperty, value);

    private static void OnLitChanged(DependencyObject element, DependencyPropertyChangedEventArgs e)
    {
        if (element is not FrameworkElement lit)
        {
            return;
        }

        if (e.OldValue is null)
        {
            lit.Loaded += OnReady;
            lit.Unloaded += OnGone;
        }

        double to = e.NewValue is true ? 1 : 0;
        var from = lit.Opacity;
        lit.BeginAnimation(UIElement.OpacityProperty, null);
        lit.Opacity = to;
        if (Enabled && (bool)lit.GetValue(ReadyProperty) && lit.IsVisible && from != to)
        {
            lit.BeginAnimation(UIElement.OpacityProperty, Tween(from, to, to > 0 ? Quick : Out));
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
            opening.IsVisibleChanged -= OnShownAgain;
            if ((bool)e.NewValue)
            {
                opening.Loaded += OnOpened;
                // A window that's hidden rather than closed, such as the main window or Quick capture, opens again
                // each time it's shown, not only the first time.
                if (opening is Window)
                {
                    opening.IsVisibleChanged += OnShownAgain;
                }
            }
        }
    }

    private static void OnShownAgain(object sender, DependencyPropertyChangedEventArgs e)
    {
        if (e.NewValue is true && sender is Window { IsLoaded: true } window)
        {
            OnOpened(window, new RoutedEventArgs());
        }
    }

    private static void OnOpened(object sender, RoutedEventArgs e)
    {
        if (sender is Window { IsLoaded: true } first && e.RoutedEvent == FrameworkElement.LoadedEvent)
        {
            FadeCollapsedParts(first);
        }

        // A window's own transform can't be animated, so its content opens instead.
        var content = sender is Window { Content: FrameworkElement inside } ? inside : sender as FrameworkElement;
        if (content is not null)
        {
            Open(content);
        }
    }

    /// <summary>
    /// Gives every part under <paramref name="root"/> that starts out hidden, such as a problem note, an empty list's
    /// words or a button shown only sometimes, <see cref="FadeOnShowProperty"/>, so it fades and lifts in whenever
    /// it's shown. Every window does this as it opens. A part with FadeOnShow or Appears set already keeps its own.
    /// </summary>
    public static void FadeCollapsedParts(DependencyObject root)
    {
        foreach (var child in LogicalTreeHelper.GetChildren(root).OfType<DependencyObject>())
        {
            if (child is FrameworkElement { Visibility: Visibility.Collapsed } part and not Window
                && part.ReadLocalValue(FadeOnShowProperty) == DependencyProperty.UnsetValue
                && part.ReadLocalValue(AppearsProperty) == DependencyProperty.UnsetValue)
            {
                SetFadeOnShow(part, true);
            }

            FadeCollapsedParts(child);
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

    /// <summary>More rows than this coming or going at once is a big change, such as a new filter, and just redraws.</summary>
    public const int MaxRowsMoving = 8;

    /// <summary>
    /// Set on a list whose rows come and go: a row that wasn't there the last time the list was drawn fades in and
    /// settles 6 px into place. Rows are matched by their Key or Id, or else by the row itself. The first time the
    /// list is filled, and a change to most of it, such as another list picked, just draw.
    /// <see cref="Show(ItemsControl, IEnumerable?, bool, Action?)"/> turns it on, and folds rows that go away.
    /// </summary>
    public static readonly DependencyProperty RowsEnterProperty = DependencyProperty.RegisterAttached(
        "RowsEnter", typeof(bool), typeof(Motion), new PropertyMetadata(false, OnRowsEnterChanged));

    public static bool GetRowsEnter(DependencyObject element) => (bool)element.GetValue(RowsEnterProperty);

    public static void SetRowsEnter(DependencyObject element, bool value) => element.SetValue(RowsEnterProperty, value);

    /// <summary>
    /// How far a new row in a <see cref="RowsEnterProperty"/> list settles as it fades in: -6, from just above, for
    /// rows; 0 for a figure that just fades.
    /// </summary>
    public static readonly DependencyProperty RowRiseProperty = DependencyProperty.RegisterAttached(
        "RowRise", typeof(double), typeof(Motion), new PropertyMetadata(-6.0));

    public static double GetRowRise(DependencyObject element) => (double)element.GetValue(RowRiseProperty);

    public static void SetRowRise(DependencyObject element, double value) => element.SetValue(RowRiseProperty, value);

    /// <summary>
    /// What a list's rows are matched by between drawings, for rows with no Key or Id of their own, such as Home's
    /// lines by their title, so a line whose amount changed is the same line.
    /// </summary>
    public static void SetRowKey(ItemsControl list, Func<object, object> key) => StateOf(list).Key = key;

    private static object KeyOf(ItemsControl list, object? row) =>
        row is not null && list.GetValue(RowStateProperty) is RowState { Key: { } key } ? key(row) : KeyOf(row);

    /// <summary>What a list remembers between drawings: the rows it last showed, and any fold under way.</summary>
    private sealed class RowState
    {
        public Func<object, object>? Key;
        public HashSet<object>? Shown;
        public bool Pending;
        public bool Quiet;
        public NotifyCollectionChangedEventHandler? Changed;
        public EventHandler? Laid;
        public bool Folding;
        public Action? Waiting;
        public Action? After;
    }

    private static readonly DependencyProperty RowStateProperty = DependencyProperty.RegisterAttached(
        "RowState", typeof(RowState), typeof(Motion), new PropertyMetadata(null));

    private static RowState StateOf(ItemsControl list)
    {
        if (list.GetValue(RowStateProperty) is RowState state)
        {
            return state;
        }

        state = new RowState();
        list.SetValue(RowStateProperty, state);
        return state;
    }

    private static void OnRowsEnterChanged(DependencyObject element, DependencyPropertyChangedEventArgs e)
    {
        if (element is not ItemsControl list)
        {
            return;
        }

        var state = StateOf(list);
        if (state.Changed is not null)
        {
            ((INotifyCollectionChanged)list.Items).CollectionChanged -= state.Changed;
            state.Changed = null;
        }

        if ((bool)e.NewValue)
        {
            state.Changed = (_, _) => RowsChanged(list, state);
            ((INotifyCollectionChanged)list.Items).CollectionChanged += state.Changed;
        }
    }

    /// <summary>
    /// The rows changed. They're compared once the list has been laid out again, so a list emptied and refilled row
    /// by row is compared as one change, and new rows start fading before they're first drawn.
    /// </summary>
    private static void RowsChanged(ItemsControl list, RowState state)
    {
        if (state.Pending)
        {
            return;
        }

        state.Pending = true;
        state.Laid = (_, _) => Settle(list, state);
        list.LayoutUpdated += state.Laid;
    }

    private static void Settle(ItemsControl list, RowState state)
    {
        list.LayoutUpdated -= state.Laid;
        state.Laid = null;
        state.Pending = false;

        var before = state.Shown;
        var rows = list.Items.Cast<object>().ToList();
        state.Shown = new HashSet<object>(rows.Select(row => KeyOf(list, row)));
        var quiet = state.Quiet;
        state.Quiet = false;
        if (before is null || quiet || !Enabled || !list.IsVisible)
        {
            return;
        }

        var entering = rows.Where(row => !before.Contains(KeyOf(list, row))).ToList();
        // Every row new where there were rows is another list, such as another folder picked, and just draws. Rows
        // where there were none, such as the first lines of a chat or a page's rows once loaded, fade in.
        var everything = entering.Count == rows.Count && before.Count > 0;
        if (entering.Count == 0 || entering.Count > MaxRowsMoving || everything)
        {
            return;
        }

        foreach (var row in entering)
        {
            if (list.ItemContainerGenerator.ContainerFromItem(row) is UIElement shown)
            {
                FadeIn(shown, rise: GetRowRise(list));
            }
        }
    }

    /// <summary>
    /// Shows <paramref name="rows"/> in the list. Rows that are going, such as one just deleted, fold up first and
    /// the new rows go in once they have; rows that are new fade in. With <paramref name="animate"/> false, such as
    /// for a new filter or search, or with motion off, the rows just change. <paramref name="after"/> runs once they
    /// have.
    /// </summary>
    public static void Show(ItemsControl list, IEnumerable? rows, bool animate = true, Action? after = null) =>
        Change(list, rows?.Cast<object>().ToList() ?? [], () => list.ItemsSource = rows, animate, after);

    /// <summary>
    /// As <see cref="Show(ItemsControl, IEnumerable?, bool, Action?)"/>, for a list whose rows are changed in place:
    /// <paramref name="apply"/> makes the list hold <paramref name="rows"/>, once any rows going have folded up.
    /// </summary>
    public static void Change(ItemsControl list, IReadOnlyCollection<object> rows, Action apply, bool animate = true, Action? after = null)
    {
        if (!GetRowsEnter(list))
        {
            SetRowsEnter(list, true);
        }

        var state = StateOf(list);
        if (state.Folding)
        {
            // Rows are folding already: these go in instead of the ones that were waiting, once they're done.
            state.Waiting = apply;
            state.After += after;
            state.Quiet |= !animate;
            return;
        }

        state.Quiet |= !animate;
        var leaving = animate && Enabled && list.IsVisible ? Leaving(list, rows) : [];
        if (leaving.Count == 0)
        {
            apply();
            state.Quiet &= state.Pending;
            after?.Invoke();
            return;
        }

        state.Folding = true;
        state.Waiting = apply;
        state.After = after;
        var left = leaving.Count;
        foreach (var row in leaving)
        {
            Fold(row, () =>
            {
                if (--left > 0)
                {
                    return;
                }

                state.Folding = false;
                var waiting = state.Waiting;
                var then = state.After;
                state.Waiting = null;
                state.After = null;
                try
                {
                    waiting?.Invoke();
                    state.Quiet &= state.Pending;
                }
                finally
                {
                    // The folded rows are let go, so if the list kept one, or reuses it, it's back at full size. That
                    // holds even when the change failed and the rows stay.
                    foreach (var folded in leaving)
                    {
                        Unfold(folded);
                    }
                }

                then?.Invoke();
            });
        }
    }

    /// <summary>
    /// Adds rows to a list with none of them fading in, for a long list that draws its later rows after the ones on
    /// screen (<see cref="DrawnRows"/>). False, with nothing added, while rows are folding away, since the list is
    /// about to change.
    /// </summary>
    internal static bool AddQuietly(ItemsControl list, Action add)
    {
        var state = StateOf(list);
        if (state.Folding)
        {
            return false;
        }

        state.Quiet = true;
        add();
        state.Quiet &= state.Pending;
        return true;
    }

    /// <summary>The drawn rows that aren't among <paramref name="rows"/>, when few enough go to fold them.</summary>
    private static List<FrameworkElement> Leaving(ItemsControl list, IReadOnlyCollection<object> rows)
    {
        var staying = new HashSet<object>(rows.Select(row => KeyOf(list, row)));
        var going = list.Items.Cast<object>().Where(row => !staying.Contains(KeyOf(list, row))).ToList();

        // Everything going and other rows coming is another list, not rows deleted.
        if (going.Count == 0 || going.Count > MaxRowsMoving || (going.Count == list.Items.Count && rows.Count > 0))
        {
            return [];
        }

        return going
            .Select(row => list.ItemContainerGenerator.ContainerFromItem(row))
            .OfType<FrameworkElement>()
            .Where(shown => shown.IsVisible && shown.ActualHeight > 0)
            .ToList();
    }

    /// <summary>
    /// Folds the row under <paramref name="within"/> whose data <paramref name="isRow"/> picks, such as a purchase
    /// inside a category, then runs <paramref name="done"/>, which goes on to change the data and draw the rows again
    /// without it. With motion off, or no such row showing, <paramref name="done"/> runs at once. A row still showing
    /// a moment later, as when the change didn't happen, is put back.
    /// </summary>
    public static void FoldRow(DependencyObject within, Func<object?, bool> isRow, Action done)
    {
        var shown = Enabled ? RowShowing(within, isRow) : null;
        if (shown is null)
        {
            done();
            return;
        }

        Fold(shown, () =>
        {
            done();
            var check = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
            check.Tick += (_, _) =>
            {
                check.Stop();
                if (PresentationSource.FromVisual(shown) is not null)
                {
                    Unfold(shown);
                }
            };
            check.Start();
        });
    }

    /// <summary>The outermost element under <paramref name="within"/> drawn for the row <paramref name="isRow"/> picks.</summary>
    private static FrameworkElement? RowShowing(DependencyObject within, Func<object?, bool> isRow)
    {
        var count = VisualTreeHelper.GetChildrenCount(within);
        for (var i = 0; i < count; i++)
        {
            var child = VisualTreeHelper.GetChild(within, i);
            if (child is FrameworkElement { IsVisible: true } shown && isRow(shown.DataContext))
            {
                return shown;
            }

            if (RowShowing(child, isRow) is { } found)
            {
                return found;
            }
        }

        return null;
    }

    /// <summary>Puts a folded row back as it was laid out, clipping only what it clipped before.</summary>
    private static void Unfold(FrameworkElement row)
    {
        row.BeginAnimation(FrameworkElement.HeightProperty, null);
        row.BeginAnimation(UIElement.OpacityProperty, null);
        var before = row.ReadLocalValue(ClippedBeforeProperty);
        if (before == DependencyProperty.UnsetValue)
        {
            return;
        }

        if (before is bool own)
        {
            row.ClipToBounds = own;
        }
        else
        {
            row.ClearValue(UIElement.ClipToBoundsProperty);
        }

        row.ClearValue(ClippedBeforeProperty);
    }

    /// <summary>Whether a row being folded clipped what it holds before, or <see cref="NotSetHere"/> when that wasn't set on it.</summary>
    private static readonly DependencyProperty ClippedBeforeProperty = DependencyProperty.RegisterAttached(
        "ClippedBefore", typeof(object), typeof(Motion), new PropertyMetadata(null));

    private static readonly object NotSetHere = new();

    private static readonly object NoRow = new();

    private static readonly ConcurrentDictionary<Type, PropertyInfo?> KeyProperties = new();

    /// <summary>What a row is matched by between drawings: its Key or Id when it has one, else the row itself.</summary>
    public static object KeyOf(object? row)
    {
        if (row is null)
        {
            return NoRow;
        }

        var type = row.GetType();
        var key = KeyProperties.GetOrAdd(type, found =>
            new[] { "Key", "Id" }
                .Select(name => found.GetProperty(name, BindingFlags.Public | BindingFlags.Instance))
                .FirstOrDefault(property => property is { CanRead: true } && property.GetIndexParameters().Length == 0));
        return key?.GetValue(row) is { } value ? (type, value) : row;
    }

    /// <summary>
    /// Moves a bar, such as a goal's progress, to <paramref name="value"/>, eased, or straight there with motion off.
    /// It ends on the bar's own value.
    /// </summary>
    public static void Glide(RangeBase bar, double value)
    {
        var from = bar.Value;
        bar.BeginAnimation(RangeBase.ValueProperty, null);
        bar.Value = value;
        if (Enabled && bar.IsVisible && from != bar.Value)
        {
            bar.BeginAnimation(RangeBase.ValueProperty, Tween(from, bar.Value, Medium));
        }
    }

    /// <summary>
    /// Sets the words of a figure that's changed, such as a total, fading the new one in. Words that are the same
    /// stay still.
    /// </summary>
    public static void Retext(TextBlock text, string words)
    {
        if (text.Text == words)
        {
            return;
        }

        var had = !string.IsNullOrEmpty(text.Text);
        text.Text = words;
        if (had && Enabled && text.IsVisible)
        {
            text.BeginAnimation(UIElement.OpacityProperty, Tween(0, 1, Medium));
        }
    }

    /// <summary>
    /// A part going away, such as the undo bar: it fades out, then is collapsed. With motion off it goes at once.
    /// <see cref="Reveal"/> brings it back, part way through or after.
    /// </summary>
    public static void Hide(UIElement element)
    {
        if (!Enabled || !element.IsVisible)
        {
            element.SetValue(HidingProperty, null);
            element.BeginAnimation(UIElement.OpacityProperty, null);
            element.Visibility = Visibility.Collapsed;
            return;
        }

        if (element.GetValue(HidingProperty) is not null)
        {
            return;
        }

        var fade = new DoubleAnimation(0, Quick) { EasingFunction = Ease, FillBehavior = FillBehavior.HoldEnd };
        element.SetValue(HidingProperty, fade);
        fade.Completed += (_, _) =>
        {
            if (element.GetValue(HidingProperty) != fade)
            {
                return;
            }

            element.SetValue(HidingProperty, null);
            element.Visibility = Visibility.Collapsed;
            element.BeginAnimation(UIElement.OpacityProperty, null);
        };
        element.BeginAnimation(UIElement.OpacityProperty, fade);
    }

    /// <summary>Shows a part, stopping it going if <see cref="Hide"/> had started to fade it out.</summary>
    public static void Reveal(UIElement element)
    {
        if (element.GetValue(HidingProperty) is not null)
        {
            element.SetValue(HidingProperty, null);
            var from = element.Opacity;
            element.BeginAnimation(UIElement.OpacityProperty, Enabled ? Tween(from, 1, Quick) : null);
        }

        element.Visibility = Visibility.Visible;
    }

    private static readonly DependencyProperty HidingProperty = DependencyProperty.RegisterAttached(
        "Hiding", typeof(object), typeof(Motion), new PropertyMetadata(null));

    /// <summary>
    /// A change to the whole look, such as another background: what was showing fades away over the new look, rather
    /// than every colour snapping at once. With motion off, or nothing showing, it just changes.
    /// </summary>
    public static void Crossfade(FrameworkElement? root, Action change)
    {
        var layer = root is { IsVisible: true, ActualWidth: >= 1, ActualHeight: >= 1 } && Enabled ? AdornerLayer.GetAdornerLayer(root) : null;
        if (root is null || layer is null)
        {
            change();
            return;
        }

        var dpi = VisualTreeHelper.GetDpi(root);
        var size = new Size(root.ActualWidth, root.ActualHeight);
        // Drawn at the picked text size too, so the old look is as sharp as the new one under it.
        var scale = TextScaling.Scale;
        var picture = new RenderTargetBitmap(
            Math.Max(1, (int)Math.Ceiling(size.Width * dpi.DpiScaleX * scale)),
            Math.Max(1, (int)Math.Ceiling(size.Height * dpi.DpiScaleY * scale)),
            dpi.PixelsPerInchX * scale,
            dpi.PixelsPerInchY * scale,
            PixelFormats.Pbgra32);
        var drawing = new DrawingVisual();
        using (var context = drawing.RenderOpen())
        {
            context.DrawRectangle(new VisualBrush(root) { Stretch = Stretch.None, AlignmentX = AlignmentX.Left, AlignmentY = AlignmentY.Top }, null, new Rect(size));
        }

        picture.Render(drawing);
        picture.Freeze();
        change();

        var cover = new Snapshot(root, picture, size);
        layer.Add(cover);
        var fade = new DoubleAnimation(1, 0, Slow) { EasingFunction = Ease, FillBehavior = FillBehavior.HoldEnd };
        fade.Completed += (_, _) => layer.Remove(cover);
        cover.BeginAnimation(UIElement.OpacityProperty, fade);
    }

    /// <summary>A picture of the old look, laid over the new one while it fades.</summary>
    private sealed class Snapshot(UIElement over, ImageSource picture, Size size) : Adorner(over)
    {
        protected override void OnRender(DrawingContext context) => context.DrawImage(picture, new Rect(size));

        protected override HitTestResult? HitTestCore(PointHitTestParameters hitTestParameters) => null;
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

/// <summary>
/// True when any of its bindings is, such as a row being pointed at or having the keyboard, for
/// <see cref="Motion.LitProperty"/>.
/// </summary>
public sealed class AnyTrue : System.Windows.Data.IMultiValueConverter
{
    public static readonly AnyTrue Instance = new();

    public object Convert(object[] values, Type targetType, object parameter, System.Globalization.CultureInfo culture) =>
        values.Any(value => value is true);

    public object[] ConvertBack(object value, Type[] targetTypes, object parameter, System.Globalization.CultureInfo culture) =>
        throw new NotSupportedException();
}
