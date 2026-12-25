using System.Windows;
using System.Windows.Controls;
using System.Windows.Shapes;
using Waypoint.App;

namespace Waypoint.App.Tests;

/// <summary>Ask can be put to the side for a narrower window, and stays that way next time.</summary>
public sealed class AskHideTests
{
    private static ItemsWindow Shown(UiTest ui, bool atKeptPlace = false)
    {
        var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { }) { ShowActivated = false };
        if (!atKeptPlace)
        {
            window.WindowStartupLocation = WindowStartupLocation.Manual;
            window.Left = -20000;
        }

        window.Show();
        ui.Pump();
        return window;
    }

    private static void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));

    [Fact]
    public void Hiding_Ask_leaves_a_strip_lets_the_window_be_narrower_and_is_remembered() => Ui.Run(ui =>
    {
        var window = Shown(ui);
        Assert.Equal(ItemsWindow.AskOpenMinWidth, window.MinWidth);

        Click(UiTest.Named<Button>(window, "AskHide"));
        ui.Pump();

        Assert.False(window.AskShown);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<Border>(window, "AskColumn").Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<Border>(window, "AskStrip").Visibility);
        Assert.Equal(780, window.MinWidth);
        Assert.True(UiTest.Named<Button>(window, "AskShow").IsKeyboardFocused);
        window.Close();

        // The next window opens with Ask still to the side.
        var again = Shown(ui);
        Assert.False(again.AskShown);
        Assert.Equal(780, again.MinWidth);

        Click(UiTest.Named<Button>(again, "AskShow"));
        ui.Pump();
        Assert.True(again.AskShown);
        Assert.Equal(ItemsWindow.AskOpenMinWidth, again.MinWidth);
        Assert.True(UiTest.Named<TextBox>(again, "Input").IsKeyboardFocused);
        again.Close();

        var third = Shown(ui);
        Assert.True(third.AskShown);
        third.Close();
    });

    [Theory]
    // 1366 x 768 at 150%, and 1920 x 1080 at 200%, less the taskbar.
    [InlineData(911, 464)]
    [InlineData(960, 492)]
    public void On_a_screen_too_narrow_for_Ask_it_starts_to_the_side_and_the_window_never_passes_the_screen(double width, double height) => Ui.Run(ui =>
    {
        var usual = ItemsWindow.ScreenSizeOf;
        ItemsWindow.ScreenSizeOf = _ => new Size(width, height);
        try
        {
            var window = Shown(ui);
            Assert.False(window.AskShown);
            // Less than one over is Windows rounding to whole pixels.
            Assert.True(window.ActualWidth < width + 1, $"{window.ActualWidth} wide");
            Assert.True(window.ActualHeight < height + 1, $"{window.ActualHeight} high");
            Assert.Equal(780, window.MinWidth);

            Click(UiTest.Named<Button>(window, "AskShow"));
            ui.Pump();
            Assert.Equal(width, window.MinWidth);
            Assert.Equal(width, window.ActualWidth, 1.0);

            // All of Ask is inside the window.
            var ask = UiTest.Named<Border>(window, "AskColumn");
            Assert.True(ask.TranslatePoint(new Point(ask.ActualWidth, 0), window).X <= window.ActualWidth);
            window.Close();

            // Opened there once, it's open there next time.
            var again = Shown(ui);
            Assert.True(again.AskShown);
            again.Close();
        }
        finally
        {
            ItemsWindow.ScreenSizeOf = usual;
        }
    });

    [Fact]
    public void On_a_1366_by_768_screen_the_whole_window_fits_with_Ask_open() => Ui.Run(ui =>
    {
        var usual = ItemsWindow.ScreenSizeOf;
        ItemsWindow.ScreenSizeOf = _ => new Size(1366, 728);
        try
        {
            var window = Shown(ui);
            Assert.True(window.AskShown);
            // Windows itself keeps a window about as wide as the real screen, which is 1024 on GitHub's machines.
            var widest = Math.Min(1280, SystemParameters.MaximumWindowTrackWidth);
            Assert.Equal(new Size(widest, 728), new Size(window.ActualWidth, window.ActualHeight));
            Assert.Equal(ItemsWindow.AskOpenMinWidth, window.MinWidth);
            window.Close();
        }
        finally
        {
            ItemsWindow.ScreenSizeOf = usual;
        }
    });

    [Theory]
    [InlineData("0,0,1600,900")]
    [InlineData("400,300,1600,900")]
    public void A_place_kept_on_a_bigger_screen_is_made_to_fit_this_one(string kept) => Ui.Run(ui =>
    {
        var usual = ItemsWindow.ScreenSizeOf;
        ItemsWindow.ScreenSizeOf = _ => new Size(1000, 560);
        ui.Database.SetPreference("items_window_place", kept);
        try
        {
            var window = Shown(ui, atKeptPlace: true);
            Assert.True(window.ActualWidth < 1001, $"{window.ActualWidth} wide");
            Assert.True(window.ActualHeight < 561, $"{window.ActualHeight} high");
            Assert.True(window.Left + window.ActualWidth < SystemParameters.WorkArea.Left + 1001, $"starts {window.Left} across");
            Assert.True(window.Top + window.ActualHeight < SystemParameters.WorkArea.Top + 561, $"starts {window.Top} down");
            window.Close();
        }
        finally
        {
            ItemsWindow.ScreenSizeOf = usual;
        }
    });

    [Fact]
    public void A_maximized_window_kept_on_a_bigger_screen_goes_back_to_a_size_that_fits_this_one() => Ui.Run(ui =>
    {
        var usual = ItemsWindow.ScreenSizeOf;
        ItemsWindow.ScreenSizeOf = _ => new Size(1000, 560);
        ui.Database.SetPreference("items_window_place", "0,0,1600,900,max");
        try
        {
            // Not shown, since Windows gives a maximized window the keyboard.
            var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { });
            new System.Windows.Interop.WindowInteropHelper(window).EnsureHandle();
            Assert.Equal(WindowState.Maximized, window.WindowState);
            Assert.True(window.RestoreBounds.Width < 1001, $"{window.RestoreBounds} when put back");
            Assert.True(window.RestoreBounds.Height < 561, $"{window.RestoreBounds} when put back");
            window.Close();
        }
        finally
        {
            ItemsWindow.ScreenSizeOf = usual;
        }
    });

    [Fact]
    public void A_kept_place_that_fits_opens_there_again() => Ui.Run(ui =>
    {
        ui.Database.SetPreference("items_window_place", "20,30,900,500");
        ui.Database.SetPreference("ask_hidden", "1");
        var window = Shown(ui, atKeptPlace: true);
        Assert.Equal(new Rect(20, 30, 900, 500), new Rect(Math.Round(window.Left), Math.Round(window.Top), Math.Round(window.ActualWidth), Math.Round(window.ActualHeight)));
        window.Close();
    });

    [Fact]
    public void A_reply_while_Ask_is_to_the_side_marks_its_strip_until_it_opens() => Ui.Run(ui =>
    {
        var window = Shown(ui);
        window.ShowAsk(false);
        ui.Pump();
        var news = UiTest.Named<Ellipse>(window, "AskNews");
        var strip = UiTest.Named<Button>(window, "AskShow");
        Assert.Equal(Visibility.Collapsed, news.Visibility);

        window.ShowReply("Added Call the bank for Friday.");
        ui.Pump();

        Assert.Equal(Visibility.Visible, news.Visibility);
        Assert.Contains("new reply", System.Windows.Automation.AutomationProperties.GetName(strip), StringComparison.Ordinal);

        window.ShowAsk(true);
        ui.Pump();
        Assert.Equal(Visibility.Collapsed, news.Visibility);
        Assert.Equal("Show Ask", System.Windows.Automation.AutomationProperties.GetName(strip));
        window.Close();
    });

    [Fact]
    public void Opening_Ask_in_a_window_at_the_right_edge_moves_it_left_to_stay_on_screen()
    {
        // 800 wide at the right edge of a 1920 screen grows to 1040, so it moves left by 240.
        Assert.Equal(880, ItemsWindow.LeftOnScreen(1120, 1040, 0, 1920));

        // Room already: it stays put. Wider than the screen: it keeps to the screen's left edge.
        Assert.Equal(100, ItemsWindow.LeftOnScreen(100, 1040, 0, 1920));
        Assert.Equal(1920, ItemsWindow.LeftOnScreen(2400, 1040, 1920, 2880));
    }

    [Fact]
    public void The_new_reply_dot_takes_the_strip_buttons_text_color_so_it_shows_over_the_hover_fill() => Ui.Run(ui =>
    {
        var window = Shown(ui);
        window.ShowAsk(false);
        window.ShowReply("Added Call the bank for Friday.");
        ui.Pump();

        var news = UiTest.Named<Ellipse>(window, "AskNews");
        var strip = UiTest.Named<Button>(window, "AskShow");
        Assert.Equal(((System.Windows.Media.SolidColorBrush)strip.Foreground).Color, ((System.Windows.Media.SolidColorBrush)news.Fill).Color);
        window.ShowAsk(true);
        window.Close();
    });
}
