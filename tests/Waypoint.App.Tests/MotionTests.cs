using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>
/// The app's motion (docs/look.md, Motion). The other UI tests run with it off, so every change lands at once; these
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

            // Part way in, then settled.
            var started = DateTime.UtcNow;
            ui.PumpUntil(() => DateTime.UtcNow - started > TimeSpan.FromMilliseconds(400), "the page to come in");
            Assert.Equal(1, window.NotesPage.Opacity);
            Assert.Equal(0, ((TranslateTransform)window.NotesPage.RenderTransform).X);

            // The picked page's bar has slid beside Notes.
            var mark = UiTest.Named<FrameworkElement>(window, "MenuMark");
            var notes = (FrameworkElement)menu.ItemContainerGenerator.ContainerFromIndex(2);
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
}
