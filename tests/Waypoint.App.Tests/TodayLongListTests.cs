using System.Windows;
using System.Windows.Controls;
using System.Windows.Threading;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>
/// A long To do draws the rows that fill the screen at once and the rest a few at a time, so opening it, searching
/// it and changing a row never wait on every row. These count rows drawn, never time.
/// </summary>
public sealed class TodayLongListTests
{
    private static DateOnly InDays(int days) => DateOnly.FromDateTime(DateTime.Now).AddDays(days);

    private static StoredItem Add(UiTest ui, string title, int? inDays) =>
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, title, inDays is { } days ? InDays(days) : null), DateTime.Now).Item!;

    /// <summary>Ten tasks a day, numbered in the order they show.</summary>
    private static List<StoredItem> AddDays(UiTest ui, int days) =>
        Enumerable.Range(0, days * 10).Select(index => Add(ui, $"Made-up task {index:000}", index / 10)).ToList();

    /// <summary>The page in a window, with its rows asked for but nothing that waits its turn run yet.</summary>
    private static TodayView Shown(UiTest ui)
    {
        var view = new TodayView();
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        return view;
    }

    /// <summary>Lays out and draws what was asked for, without running the turns that draw the rest of the rows.</summary>
    private static void DrawOnly()
    {
        var frame = new DispatcherFrame();
        Dispatcher.CurrentDispatcher.BeginInvoke(DispatcherPriority.Input, () => frame.Continue = false);
        Dispatcher.PushFrame(frame);
    }

    /// <summary>Runs one turn of drawing more rows. The turn it queues for after itself waits behind this.</summary>
    private static void OneTurn()
    {
        var frame = new DispatcherFrame();
        Dispatcher.CurrentDispatcher.BeginInvoke(DispatcherPriority.Background, () => frame.Continue = false);
        Dispatcher.PushFrame(frame);
    }

    private static ScrollViewer Scroll(TodayView view) => UiTest.Named<ScrollViewer>(view, "ItemsScroll");

    private static List<CheckBox> Boxes(TodayView view) =>
        UiTest.Descendants<CheckBox>(Scroll(view)).Where(box => box.DataContext is { } row && row.GetType().Name == "ItemRow").ToList();

    private static List<string> Titles(TodayView view) => Boxes(view).Select(box => UiTest.Prop<string>(box.DataContext!, "Title")!).ToList();

    /// <summary>How far down the list's window something is, in its own units. Between 0 and the window's height, it's on screen.</summary>
    private static double Top(TodayView view, UIElement element) => element.TranslatePoint(new Point(0, 0), Scroll(view)).Y;

    [Fact]
    public void A_long_list_draws_what_fills_the_screen_and_then_the_rest_a_few_at_a_time() => Ui.Run(ui =>
    {
        AddDays(ui, 30);
        var view = Shown(ui);
        DrawOnly();

        // The window is 900 high, which is about twenty rows, and 300 are waiting.
        var first = view.RowsDrawn;
        Assert.InRange(first, 15, 60);
        Assert.Equal(first, Boxes(view).Count);
        Assert.True(Scroll(view).ExtentHeight > Scroll(view).ViewportHeight, "the rows drawn first don't fill the screen");

        OneTurn();
        Assert.Equal(first + TodayView.RowsATurn, view.RowsDrawn);
        OneTurn();
        Assert.Equal(first + (2 * TodayView.RowsATurn), view.RowsDrawn);

        ui.Pump();
        Assert.Equal(300, view.RowsDrawn);
        Assert.Equal(Enumerable.Range(0, 300).Select(index => $"Made-up task {index:000}"), Titles(view));
    });

    [Fact]
    public void A_short_list_is_drawn_all_at_once() => Ui.Run(ui =>
    {
        AddDays(ui, 1);
        var view = Shown(ui);

        Assert.Equal(10, view.RowsDrawn);
    });

    [Fact]
    public void The_rows_left_wait_while_the_list_is_out_of_sight() => Ui.Run(ui =>
    {
        AddDays(ui, 30);
        var view = Shown(ui);
        DrawOnly();
        var first = view.RowsDrawn;

        view.Visibility = Visibility.Collapsed;
        ui.Pump();
        Assert.Equal(first, view.RowsDrawn);

        view.Visibility = Visibility.Visible;
        ui.Pump();
        Assert.Equal(300, view.RowsDrawn);
    });

    [Fact]
    public void A_search_draws_a_screen_of_what_it_finds_and_none_of_what_it_does_not() => Ui.Run(ui =>
    {
        AddDays(ui, 20);
        for (var index = 0; index < 100; index++)
        {
            Add(ui, $"Made-up errand {index:000}", index / 5);
        }

        var view = Shown(ui);
        ui.Pump();
        Assert.Equal(300, view.RowsDrawn);

        UiTest.Named<NestedColumn>(view, "Column").SetSearch("errand");
        DrawOnly();

        Assert.InRange(view.RowsDrawn, 15, 60);
        Assert.Equal(view.RowsDrawn, Boxes(view).Count);
        Assert.All(Titles(view), title => Assert.StartsWith("Made-up errand", title));

        ui.Pump();
        Assert.Equal(100, view.RowsDrawn);
    });

    [Fact]
    public void A_change_to_a_long_day_at_the_top_draws_a_screen_of_it_again_and_leaves_the_other_days() => Ui.Run(ui =>
    {
        var undated = Enumerable.Range(0, 120).Select(index => Add(ui, $"Sometime {index:000}", null)).ToList();
        AddDays(ui, 5);
        var view = Shown(ui);
        ui.Pump();
        Assert.Equal(170, view.RowsDrawn);
        var kept = Boxes(view).First();

        // The list is at the top, and the day that changes is the last one, far below the screen.
        ui.Database.ChangeItem(new ItemChange(ItemSource.Capture, undated[3].Id, ChangeAction.Update, "Sometime, renamed"), DateTime.Now);
        view.Refresh(null);
        DrawOnly();

        Assert.Equal(50, view.RowsDrawn);
        Assert.Same(kept, Boxes(view).First());

        ui.Pump();
        Assert.Equal(170, view.RowsDrawn);
        Assert.Contains("Sometime, renamed", Titles(view));
    });

    [Fact]
    public void A_change_above_where_the_list_is_scrolled_to_keeps_the_place() => Ui.Run(ui =>
    {
        var items = AddDays(ui, 30);
        var view = Shown(ui);
        ui.Pump();
        Scroll(view).ScrollToVerticalOffset(Scroll(view).ScrollableHeight - 200);
        ui.Pump();
        var offset = Scroll(view).VerticalOffset;
        Assert.True(offset > 5000, $"the list is only scrolled to {offset}");
        var onScreen = Boxes(view).First(box => Top(view, box) > 100);
        var where = Top(view, onScreen);

        // A row in the first day, far above the screen, is renamed, so that day is drawn again in full straight away.
        ui.Database.ChangeItem(new ItemChange(ItemSource.Capture, items[2].Id, ChangeAction.Update, "Made-up task, renamed"), DateTime.Now);
        view.Refresh(null);
        DrawOnly();

        Assert.Equal(300, view.RowsDrawn);
        Assert.Equal(offset, Scroll(view).VerticalOffset, 0.5);
        Assert.Equal(where, Top(view, onScreen), 0.5);
    });

    [Fact]
    public void Showing_an_item_far_down_draws_the_rows_down_to_it_and_scrolls_there() => Ui.Run(ui =>
    {
        var items = AddDays(ui, 30);
        var view = Shown(ui);
        DrawOnly();
        Assert.True(view.RowsDrawn < 60);

        view.Reveal(items[250]);
        DrawOnly();
        // The scroll it asked for lands with the next layout, which can still be waiting for a frame late in a long run.
        view.UpdateLayout();

        var box = Boxes(view).Single(found => UiTest.Prop<string>(found.DataContext!, "Title") == "Made-up task 250");
        Assert.InRange(Top(view, box), 0, Scroll(view).ViewportHeight - box.ActualHeight);
        Assert.True(UiTest.Prop<bool>(box.DataContext!, "IsSelected"));

        // The rows after it come in below, so it stays where it is.
        var where = Top(view, box);
        ui.Pump();
        Assert.Equal(300, view.RowsDrawn);
        Assert.Equal(where, Top(view, box), 0.5);
    });

    [Fact]
    public void Showing_an_item_near_the_top_of_a_long_day_does_not_draw_the_whole_day_first() => Ui.Run(ui =>
    {
        var items = Enumerable.Range(0, 300).Select(index => Add(ui, $"Sometime {index:000}", null)).ToList();
        var view = Shown(ui);
        DrawOnly();

        view.Reveal(items[0]);
        DrawOnly();
        Assert.InRange(view.RowsDrawn, 15, 60);
        Assert.True(UiTest.Prop<bool>(Boxes(view)[0].DataContext!, "IsSelected"));

        // One in the middle draws the rows above it and a screen more.
        view.Reveal(items[150]);
        DrawOnly();
        Assert.InRange(view.RowsDrawn, 151, 210);
        var box = Boxes(view)[150];
        Assert.InRange(Top(view, box), 0, Scroll(view).ViewportHeight - box.ActualHeight);
    });

    /// <summary>A click on a row with Ctrl and Shift held, which selects from the last row clicked, or just it when there's none.</summary>
    private static void ShiftClick(CheckBox box)
    {
        UiTest.SetModifiersShownHeld(true);
        try
        {
            box.RaiseEvent(new System.Windows.Input.MouseButtonEventArgs(System.Windows.Input.Mouse.PrimaryDevice, Environment.TickCount, System.Windows.Input.MouseButton.Left)
            {
                RoutedEvent = UIElement.PreviewMouseLeftButtonDownEvent,
            });
        }
        finally
        {
            UiTest.SetModifiersShownHeld(false);
        }
    }

    [Fact]
    public void Shift_click_across_rows_not_drawn_yet_selects_and_deletes_only_the_ones_on_the_page() => Ui.Run(ui =>
    {
        var today = Enumerable.Range(0, 300).Select(index => Add(ui, $"Made-up task {index:000}", 0)).ToList();
        Add(ui, "Made-up task tomorrow", 1);
        var view = Shown(ui);
        ui.Pump();
        Assert.Equal(301, view.RowsDrawn);

        // Today changes and is drawn again from the top, while tomorrow stays, so for a moment it's right under a part of today.
        ui.Database.ChangeItem(new ItemChange(ItemSource.Capture, today[2].Id, ChangeAction.Update, "Made-up task, renamed"), DateTime.Now);
        view.Refresh(null);
        DrawOnly();
        var boxes = Boxes(view);
        Assert.InRange(boxes.Count, 15, 60);
        Assert.Equal("Made-up task tomorrow", UiTest.Prop<string>(boxes[^1].DataContext!, "Title"));

        ShiftClick(boxes[^3]);
        ShiftClick(boxes[^1]);
        var seen = boxes.TakeLast(3).Select(box => UiTest.Prop<string>(box.DataContext!, "Title")!).ToList();
        Assert.True(ui.Press(boxes[^1], System.Windows.Input.Key.Delete));

        var open = ui.Database.GetOpenItems().Select(item => item.Title).ToList();
        Assert.Equal(298, open.Count);
        Assert.Empty(open.Intersect(seen));
    });

    [Fact]
    public void Shift_click_on_a_list_drawn_in_full_selects_every_row_between() => Ui.Run(ui =>
    {
        AddDays(ui, 5);
        var view = Shown(ui);
        ui.Pump();

        ShiftClick(Boxes(view)[3]);
        ShiftClick(Boxes(view)[42]);

        Assert.Equal(Enumerable.Range(3, 40), Boxes(view).Select((box, index) => (box, index)).Where(found => UiTest.Prop<bool>(found.box.DataContext!, "IsSelected")).Select(found => found.index));
    });

    [Fact]
    public void The_weeks_no_date_link_goes_to_that_day_at_the_end_of_a_long_list() => Ui.Run(ui =>
    {
        AddDays(ui, 30);
        Add(ui, "Sometime", null);
        var view = Shown(ui);
        DrawOnly();
        Assert.True(view.RowsDrawn < 60);

        UiTest.Call(view, "ShowUndated");
        DrawOnly();
        view.UpdateLayout();

        var heading = UiTest.Descendants<TextBlock>(UiTest.Named<ItemsControl>(view, "Groups")).Single(text => text.Text == "No date");
        Assert.InRange(Top(view, heading), -1, Scroll(view).ViewportHeight - 40);
        Assert.Contains("Sometime", Titles(view));
    });

    [Fact]
    public void With_motion_on_a_row_done_while_the_rest_are_still_being_drawn_folds_away_and_the_rest_follow() => Ui.Run(ui =>
    {
        if (!SystemParameters.ClientAreaAnimation)
        {
            return;
        }

        Motion.Off = false;
        try
        {
            AddDays(ui, 30);
            ui.Database.SetPreference("todo_hide_finished", "1");
            var view = Shown(ui);
            DrawOnly();
            Assert.True(view.RowsDrawn < 60);

            Boxes(view)[2].IsChecked = true;

            ui.PumpUntil(() => view.RowsDrawn == 299, "the row to fold away and the rest to be drawn");
            Assert.Equal(Enumerable.Range(0, 300).Where(index => index != 2).Select(index => $"Made-up task {index:000}"), Titles(view));
        }
        finally
        {
            Motion.Off = true;
        }
    });
}
