using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Threading;

namespace Waypoint.App;

/// <summary>
/// Shows a long list of rows without drawing more of them than it has to. Drawing a row takes a few milliseconds, so
/// a list drawn whole holds the window up for as long as it is. Here a row that says just what one on screen says
/// stays as it is, the rows that fill the screen are drawn at once, and the rest follow a few at a time, each turn
/// waiting behind anything typed or clicked. Rows still come and go as <see cref="Motion.Change"/> has them.
/// </summary>
internal static class DrawnRows
{
    /// <summary>How many rows are drawn in one turn once the screen is full: few enough that a turn is never felt.</summary>
    public const int RowsATurn = 10;

    private sealed class State
    {
        /// <summary>The rows on screen, which the list shows.</summary>
        public ObservableCollection<object> Shown = [];

        /// <summary>Every row the list has, in order, drawn or not.</summary>
        public IReadOnlyList<object> Rows = [];

        public ScrollViewer? Scroll;
        public double LeastRowHeight;

        /// <summary>Whether a turn at drawing more rows is already waiting.</summary>
        public bool Waiting;
        public bool Watching;

        /// <summary>The keys of rows whose control was changed by hand since they were drawn (<see cref="Touch"/>).</summary>
        public readonly HashSet<object> Touched = [];
    }

    private static readonly DependencyProperty StateProperty = DependencyProperty.RegisterAttached(
        "State", typeof(State), typeof(DrawnRows), new PropertyMetadata(null));

    private static State StateOf(ItemsControl list)
    {
        if (list.GetValue(StateProperty) is State state)
        {
            return state;
        }

        state = new State();
        list.SetValue(StateProperty, state);
        return state;
    }

    /// <summary>The rows on screen so far, for the tests to count.</summary>
    public static int Drawn(ItemsControl list) => StateOf(list).Shown.Count;

    /// <summary>Every row the list has, in order, whether it's been drawn yet or not.</summary>
    public static IReadOnlyList<object> All(ItemsControl list) => StateOf(list).Rows;

    /// <summary>
    /// Notes that a row's control may not show what its data says, such as a box just clicked, so the row is drawn
    /// again when the list next changes rather than left as it is.
    /// </summary>
    public static void Touch(ItemsControl list, object row) => StateOf(list).Touched.Add(Motion.KeyOf(row));

    /// <summary>
    /// How many rows from the top it takes to fill a list down to the bottom of the screen, when it's scrolled to
    /// <paramref name="offset"/> and no row is shorter than <paramref name="leastRowHeight"/>.
    /// </summary>
    public static int RowsToFill(ScrollViewer scroll, double offset, double leastRowHeight)
    {
        var height = scroll.ViewportHeight;
        if (height <= 0)
        {
            // Not laid out yet, as when the page is first opened, so it goes by the window, or a tall screen.
            height = (Window.GetWindow(scroll) is { ActualHeight: > 0 } window ? window.ActualHeight : 1200) / Math.Min(1, TextScaling.Scale);
        }

        return (int)Math.Ceiling((offset + height) / leastRowHeight) + 1;
    }

    /// <summary>
    /// Shows <paramref name="rows"/> in the list, which scrolls in <paramref name="scroll"/>.
    /// </summary>
    /// <param name="leastRowHeight">No row is shorter than this, so that many rows to a screen is never too few.</param>
    /// <param name="same">
    /// Whether a row on screen shows and does just what a new one with its key would, so it can stay. Anything done to a
    /// row's control that isn't in its data, such as a box ticked by hand, is for <see cref="Touch"/>.
    /// </param>
    /// <param name="animate">As for <see cref="Motion.Show"/>: false for another view, which just draws.</param>
    public static void Show<T>(ItemsControl list, ScrollViewer scroll, double leastRowHeight, IReadOnlyList<T> rows, Func<T, T, bool> same, bool animate = true, Action? after = null)
        where T : class
    {
        var state = StateOf(list);
        state.Scroll = scroll;
        state.LeastRowHeight = leastRowHeight;
        if (!state.Watching)
        {
            // Rows left to draw wait while the list is out of sight, and carry on when it's back.
            state.Watching = true;
            list.IsVisibleChanged += (_, _) => DrawRestLater(list, state);
        }

        var onScreen = new Dictionary<object, T>();
        if (ReferenceEquals(list.ItemsSource, state.Shown))
        {
            foreach (var row in state.Shown.OfType<T>())
            {
                onScreen.TryAdd(Motion.KeyOf(row), row);
            }
        }

        // Touched rows stay touched until these rows are really on screen. That can be a moment later, once other rows
        // have folded away, and an Undo in that moment asks for the same rows again.
        var touched = state.Touched.ToHashSet();
        var target = rows.Select(row => Motion.KeyOf(row) is var key && onScreen.TryGetValue(key, out var shown) && !touched.Contains(key) && same(shown, row) ? (object)shown : row).ToList();
        Motion.Change(list, target, () =>
        {
            state.Touched.ExceptWith(touched);
            state.Rows = target;
            var count = RowsToFill(scroll, scroll.VerticalOffset, leastRowHeight);
            var kept = new HashSet<object>(state.Shown, ReferenceEqualityComparer.Instance);
            if (ReferenceEquals(list.ItemsSource, state.Shown) && target.Any(kept.Contains))
            {
                KeepFocusInView(scroll, () => PutInPlace(state, count));
            }
            else
            {
                // Nothing stays, as with another list or the first rows, so the list starts again.
                state.Shown = new ObservableCollection<object>(target.Take(count));
                list.ItemsSource = state.Shown;
            }

            DrawRestLater(list, state);
        }, animate, after);
    }

    /// <summary>
    /// Draws the rows down to the one <paramref name="isRow"/> picks, and a screen more, for showing a row that may be
    /// further down than has been drawn yet. Gives that row, or null when the list has none.
    /// </summary>
    public static T? DrawThrough<T>(ItemsControl list, Func<T, bool> isRow)
        where T : class
    {
        var state = StateOf(list);
        for (var index = 0; index < state.Rows.Count; index++)
        {
            if (state.Rows[index] is T row && isRow(row))
            {
                // It can be on screen already with rows above it still to come, as after a search that found it. Those
                // are drawn too, or they'd push it out of sight as they came in.
                if (state.Scroll is { } scroll && DrawnWithoutGap(state) is { } drawn && drawn <= index)
                {
                    Motion.AddQuietly(list, () => PutInPlace(state, index + 1 + RowsToFill(scroll, 0, state.LeastRowHeight)));
                }

                return row;
            }
        }

        return null;
    }

    /// <summary>
    /// Draws rows, and when they come in above whatever has the keyboard, such as Add item under a list, scrolls by as
    /// much so it stays where it was. Something scrolled out of sight already is left there.
    /// </summary>
    private static void KeepFocusInView(ScrollViewer? scroll, Action draw)
    {
        if (scroll is null || Keyboard.FocusedElement is not FrameworkElement focused || !scroll.IsAncestorOf(focused))
        {
            draw();
            return;
        }

        var before = Top();
        draw();
        if (before <= -focused.ActualHeight || before >= scroll.ViewportHeight)
        {
            return;
        }

        scroll.UpdateLayout();
        if (scroll.IsAncestorOf(focused) && Top() - before is > 0 and var moved)
        {
            scroll.ScrollToVerticalOffset(scroll.VerticalOffset + moved);
        }

        double Top() => focused.TranslatePoint(new Point(0, 0), scroll).Y;
    }

    /// <summary>
    /// Makes the rows on screen the first <paramref name="count"/> of the list's rows and any further down that are
    /// drawn already, in order, leaving the ones that are there as they are.
    /// </summary>
    private static void PutInPlace(State state, int count)
    {
        var shown = state.Shown;
        var staying = new HashSet<object>(state.Rows, ReferenceEqualityComparer.Instance);
        for (var index = shown.Count - 1; index >= 0; index--)
        {
            if (!staying.Contains(shown[index]))
            {
                shown.RemoveAt(index);
            }
        }

        var drawn = new HashSet<object>(shown, ReferenceEqualityComparer.Instance);
        var at = 0;
        for (var index = 0; index < state.Rows.Count; index++)
        {
            var row = state.Rows[index];
            if (drawn.Contains(row))
            {
                if (!ReferenceEquals(shown[at], row))
                {
                    shown.Move(shown.IndexOf(row), at);
                }

                at++;
            }
            else if (index < count)
            {
                shown.Insert(at++, row);
            }
        }
    }

    /// <summary>How many rows from the top are drawn without a gap, or null when they all are.</summary>
    private static int? DrawnWithoutGap(State state)
    {
        if (state.Shown.Count == state.Rows.Count)
        {
            return null;
        }

        var index = 0;
        while (index < state.Shown.Count && ReferenceEquals(state.Shown[index], state.Rows[index]))
        {
            index++;
        }

        return index;
    }

    /// <summary>Draws the rows that are left a few at a time. It stops while the list is out of sight and picks up when it's back.</summary>
    private static void DrawRestLater(ItemsControl list, State state)
    {
        if (state.Waiting || !list.IsVisible || DrawnWithoutGap(state) is null)
        {
            return;
        }

        state.Waiting = true;
        list.Dispatcher.BeginInvoke(() =>
        {
            state.Waiting = false;

            // While rows are folding away the list is about to change, and what it changes to carries on from there.
            if (list.IsVisible && DrawnWithoutGap(state) is { } drawn && Motion.AddQuietly(list, () => KeepFocusInView(state.Scroll, () => PutInPlace(state, drawn + RowsATurn))))
            {
                DrawRestLater(list, state);
            }
        }, DispatcherPriority.Background);
    }
}
