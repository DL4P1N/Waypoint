using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;

namespace Waypoint.App.Tests;

/// <summary>
/// The app's motion (docs/design/look.md, Motion). The other UI tests run with it off, so every change lands at once; these
/// turn it on and check each movement ends exactly where the page would be without it.
/// </summary>
public sealed class MotionTests
{
    private static void WithMotion(Action body)
    {
        Motion.Off = false;
        try
        {
            body();
        }
        finally
        {
            Motion.Off = true;
        }
    }

    [Fact]
    public void Motion_is_off_when_asked_and_with_Windows_animation_effects_off() => Ui.Run(_ =>
    {
        Assert.False(Motion.Enabled);
        WithMotion(() => Assert.Equal(SystemParameters.ClientAreaAnimation, Motion.Enabled));
    });

    [Fact]
    public void Every_move_is_calm_and_short()
    {
        foreach (var duration in new[] { Motion.Quick, Motion.Medium, Motion.Slow })
        {
            Assert.InRange(duration.TimeSpan.TotalMilliseconds, 100, 250);
        }

        Assert.IsType<System.Windows.Media.Animation.QuinticEase>(Motion.Ease);
        Assert.Equal(System.Windows.Media.Animation.EasingMode.EaseOut, ((System.Windows.Media.Animation.QuinticEase)Motion.Ease).EasingMode);
    }

    [Fact]
    public void With_motion_off_a_fold_finishes_at_once() => Ui.Run(ui =>
    {
        var row = ui.Host(new Border { Height = 40 });
        var done = false;

        Motion.Fold(row, () => done = true);

        Assert.True(done);
    });

    [Fact]
    public void A_page_comes_in_and_ends_where_it_was_laid_out() => Ui.Run(ui =>
    {
        if (!SystemParameters.ClientAreaAnimation)
        {
            return;
        }

        WithMotion(() =>
        {
            var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { })
            {
                ShowActivated = false,
                WindowStartupLocation = WindowStartupLocation.Manual,
                Left = -20000,
            };
            window.ShowList();
            ui.Pump();
            var menu = UiTest.Named<ListBox>(window, "Menu");
            menu.SelectedIndex = 2;
            ui.Pump();

            // Part way in, then settled, however long a busy PC takes over it.
            var mark = UiTest.Named<FrameworkElement>(window, "MenuMark");
            var notes = (FrameworkElement)menu.ItemContainerGenerator.ContainerFromIndex(2);
            ui.PumpUntil(
                () => window.NotesPage.Opacity == 1 && ((TranslateTransform)window.NotesPage.RenderTransform).X == 0 && mark.Opacity == 1
                    && Math.Abs(notes.TranslatePoint(default, menu).Y - ((TranslateTransform)mark.RenderTransform).Y) < 0.05,
                "the page to come in");
            Assert.Equal(1, window.NotesPage.Opacity);
            Assert.Equal(0, ((TranslateTransform)window.NotesPage.RenderTransform).X);

            // The picked page's bar has slid beside Notes.
            Assert.Equal(1, mark.Opacity);
            Assert.Equal(notes.TranslatePoint(default, menu).Y, ((TranslateTransform)mark.RenderTransform).Y, 1);
            window.Close();
        });
    });

    [Fact]
    public void A_row_done_with_hide_done_on_folds_away_and_the_list_is_read_again() => Ui.Run(ui =>
    {
        if (!SystemParameters.ClientAreaAnimation)
        {
            return;
        }

        WithMotion(() =>
        {
            var today = DateOnly.FromDateTime(DateTime.Now);
            ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", today), DateTime.Now);
            ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Laundry", today), DateTime.Now);
            ui.Database.SetPreference("todo_hide_finished", "1");
            var view = new TodayView();
            view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
            ui.Host(view);
            view.Refresh(null);
            ui.Pump();

            IReadOnlyList<string> Titles() => UiTest.Descendants<CheckBox>(UiTest.Named<ItemsControl>(view, "Groups"))
                .Where(box => box.DataContext?.GetType().Name == "ItemRow")
                .Select(box => UiTest.Prop<string>(box.DataContext!, "Title")!)
                .ToList();

            Assert.Equal(2, Titles().Count);
            var plants = UiTest.Descendants<CheckBox>(view).First(box => box.DataContext is { } row && row.GetType().Name == "ItemRow" && UiTest.Prop<string>(row, "Title") == "Water the plants");
            plants.IsChecked = true;
            view.Refresh(null);

            ui.PumpUntil(() => Titles().SequenceEqual(["Laundry"]), "the done row to fold away");
        });
    });

    [Fact]
    public void A_window_or_popup_opens_and_ends_at_full_size() => Ui.Run(ui =>
    {
        if (!SystemParameters.ClientAreaAnimation)
        {
            return;
        }

        WithMotion(() =>
        {
            var content = ui.Host(new Border { Width = 200, Height = 100 });
            Motion.Open(content);
            var scale = Assert.IsType<ScaleTransform>(content.RenderTransform);

            var started = DateTime.UtcNow;
            ui.PumpUntil(() => DateTime.UtcNow - started > TimeSpan.FromMilliseconds(400), "the opening to settle");
            Assert.Equal(1, scale.ScaleX);
            Assert.Equal(1, scale.ScaleY);
            Assert.Equal(1, content.Opacity);
        });
    });

    private static HomeView HomeWithOneRow(UiTest ui, List<string> heard)
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", DateOnly.FromDateTime(DateTime.Now)), DateTime.Now);
        var view = new HomeView();
        view.Connect(new LocalToDoData(ui.Database), null, null, null);
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();

        // As the window does: what Home changed is read again at once, which replaces Up next's rows.
        view.Changed += () =>
        {
            heard.Add("changed");
            view.Refresh(null);
        };
        return view;
    }

    private static ItemsControl UpNextRows(HomeView view) => UiTest.Named<ItemsControl>(view, "UpNextRows");

    [Fact]
    public void A_row_done_on_Home_folds_away_before_the_window_reads_it_again() => Ui.Run(ui =>
    {
        if (!SystemParameters.ClientAreaAnimation)
        {
            return;
        }

        WithMotion(() =>
        {
            var heard = new List<string>();
            var view = HomeWithOneRow(ui, heard);
            var row = (FrameworkElement)UpNextRows(view).ItemContainerGenerator.ContainerFromIndex(0);
            var height = row.ActualHeight;

            UiTest.Descendants<CheckBox>(UpNextRows(view)).Single().IsChecked = true;

            // Still on screen and folding, and the window hasn't been told yet.
            Assert.Empty(heard);
            Assert.Single(UpNextRows(view).Items);
            ui.PumpUntil(() => heard.Count > 0, "the fold to finish");
            Assert.Equal(["changed"], heard);
            Assert.Empty(UpNextRows(view).Items);
            Assert.True(height > 0);
        });
    });

    [Fact]
    public void Undo_while_a_row_folds_brings_it_back_at_full_height() => Ui.Run(ui =>
    {
        if (!SystemParameters.ClientAreaAnimation)
        {
            return;
        }

        WithMotion(() =>
        {
            var heard = new List<string>();
            var view = HomeWithOneRow(ui, heard);

            UiTest.Descendants<CheckBox>(UpNextRows(view)).Single().IsChecked = true;
            var undo = UiTest.Named<Button>(UiTest.Named<UndoBar>(view, "Bar"), "UndoButton");
            undo.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, undo));

            var started = DateTime.UtcNow;
            ui.PumpUntil(() => DateTime.UtcNow - started > TimeSpan.FromMilliseconds(500), "the fold to finish");
            Assert.Contains(ui.Database.GetOpenItems(), item => item.Title == "Water the plants" && !item.Done);
            var row = (FrameworkElement)UpNextRows(view).ItemContainerGenerator.ContainerFromIndex(0);
            Assert.True(row.ActualHeight > 0, "the row was left folded");
            Assert.Equal(1, row.Opacity);
            Assert.False(UiTest.Descendants<CheckBox>(UpNextRows(view)).Single().IsChecked);
        });
    });
}
