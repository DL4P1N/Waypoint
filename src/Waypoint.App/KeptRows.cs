using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

namespace Waypoint.App;

/// <summary>
/// Fills a list of rows without taking the keyboard away from it. New rows are new controls, so a list filled again
/// drops the button that had the keyboard, and Tab would start over from the top of the window. A list whose rows say
/// the same is left alone, and one that changed puts the keyboard back on the same button.
/// </summary>
internal static class KeptRows
{
    private static readonly DependencyProperty ShownProperty = DependencyProperty.RegisterAttached(
        "Shown", typeof(string), typeof(KeptRows), new PropertyMetadata(null));

    /// <summary>Shows the rows, unless the list already shows the same ones.</summary>
    /// <param name="says">Everything a row shows or acts on, so a row that changed is never left as it was.</param>
    /// <param name="whenEmpty">Where the keyboard goes when its row was the last one.</param>
    public static void Fill<T>(ItemsControl list, IReadOnlyList<T> rows, Func<T, string> says, Func<UIElement?>? whenEmpty = null)
        where T : class
    {
        var shown = string.Join('\u001e', rows.Select(says));
        if (list.ItemsSource is not null && (string?)list.GetValue(ShownProperty) == shown)
        {
            return;
        }

        Keep(list, () => list.ItemsSource = rows, whenEmpty);
        list.SetValue(ShownProperty, shown);
    }

    /// <summary>
    /// Runs <paramref name="fill"/>, which gives the list its rows, then puts the keyboard back if it was on one of
    /// them: on the same button of the same row, the nearest one before it when that's gone, or the row that took a
    /// removed row's place.
    /// </summary>
    public static void Keep(ItemsControl list, Action fill, Func<UIElement?>? whenEmpty = null)
    {
        if (!list.IsKeyboardFocusWithin || Keyboard.FocusedElement is not DependencyObject focused || RowOf(list, focused) is not { } row)
        {
            fill();
            return;
        }

        var index = list.ItemContainerGenerator.IndexFromContainer(row);
        var key = Motion.KeyOf(list.ItemContainerGenerator.ItemFromContainer(row));
        var stop = Stops(row).IndexOf(focused);
        var caret = focused is TextBox box ? (box.SelectionStart, box.SelectionLength) : default;
        fill();

        if (list.Items.Count == 0)
        {
            // Later, since what it goes to, such as Undo, may be shown only once the change is done.
            list.Dispatcher.BeginInvoke(() =>
            {
                if (!StillSomewhere(focused))
                {
                    whenEmpty?.Invoke()?.Focus();
                }
            }, DispatcherPriority.Loaded);
            return;
        }

        list.UpdateLayout();
        var rows = list.Items.Cast<object>().ToList();
        var same = rows.FindIndex(item => Equals(Motion.KeyOf(item), key));
        if (list.ItemContainerGenerator.ContainerFromIndex(same >= 0 ? same : Math.Min(index, rows.Count - 1)) is not { } now)
        {
            return;
        }

        var stops = Stops(now);
        for (var i = Math.Min(Math.Max(stop, 0), stops.Count - 1); i >= 0; i--)
        {
            if (stops[i] is Control { IsVisible: true, IsEnabled: true } control)
            {
                control.Focus();
                if (same >= 0 && i == stop && control is TextBox typing)
                {
                    typing.Select(Math.Min(caret.SelectionStart, typing.Text.Length), caret.SelectionLength);
                }

                return;
            }
        }
    }

    /// <summary>Whether the keyboard has gone to something that's still in a window, other than what had it.</summary>
    private static bool StillSomewhere(DependencyObject before) =>
        Keyboard.FocusedElement is DependencyObject now and not Window
        && !ReferenceEquals(now, before)
        && PresentationSource.FromDependencyObject(now) is not null;

    private static DependencyObject? RowOf(ItemsControl list, DependencyObject inside)
    {
        for (DependencyObject? at = inside; at is not null && !ReferenceEquals(at, list); at = VisualTreeHelper.GetParent(at))
        {
            if (list.ItemContainerGenerator.IndexFromContainer(at) >= 0)
            {
                return at;
            }
        }

        return null;
    }

    /// <summary>What can have the keyboard in a row, in order, showing or not.</summary>
    private static List<DependencyObject> Stops(DependencyObject row)
    {
        var found = new List<DependencyObject>();
        Collect(row);
        return found;

        void Collect(DependencyObject at)
        {
            if (at is ButtonBase or TextBoxBase or ListBoxItem)
            {
                found.Add(at);
            }

            for (var i = 0; i < VisualTreeHelper.GetChildrenCount(at); i++)
            {
                Collect(VisualTreeHelper.GetChild(at, i));
            }
        }
    }
}
