using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Media;
using System.Windows.Shell;
using Waypoint.App;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.App.Tests;

/// <summary>Settings, Look, Text size makes everything bigger or smaller at once, in every window, menu and tip.</summary>
public sealed class TextSizeTests
{
    private static readonly DateOnly Today = new(2026, 11, 10);

    /// <summary>Puts the size back to Normal however the test ends, since every test shares the one app.</summary>
    private static void Sized(UiTest ui, Action body)
    {
        var screen = ItemsWindow.ScreenSizeOf;
        try
        {
            body();
        }
        finally
        {
            ItemsWindow.ScreenSizeOf = screen;
            TextScaling.Apply(TextSizes.Normal);
            ui.Pump();
        }
    }

    private static T OffScreen<T>(UiTest ui, T window) where T : Window
    {
        window.ShowActivated = false;
        window.WindowStartupLocation = WindowStartupLocation.Manual;
        window.Left = -20000;
        window.Top = -20000;
        window.Show();
        ui.Pump();
        return window;
    }

    private static ItemsWindow Main(UiTest ui)
    {
        var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { });
        window.ConnectSettings(new EmptySettings(), null, new BedtimeSettings(), () => []);
        return OffScreen(ui, window);
    }

    /// <summary>How many times its own size a part is drawn in what it's shown in.</summary>
    private static double DrawnAt(Visual part)
    {
        var root = PresentationSource.FromVisual(part)!.RootVisual;
        var drawn = part.TransformToAncestor(root).TransformBounds(new Rect(0, 0, 100, 100));
        return Math.Round(drawn.Width / 100, 3);
    }

    [Fact]
    public void A_size_picked_in_Settings_is_saved_and_shows_at_once() => Ui.Run(ui => Sized(ui, () =>
    {
        var window = Main(ui);
        UiTest.Named<ListBox>(window, "Menu").SelectedIndex = 5;
        var settings = UiTest.Named<SettingsView>(window, "SettingsPage");
        settings.ShowSection("look");
        ui.Pump();
        var sizes = UiTest.Named<ListBox>(settings, "TextSizeChoices");
        Assert.Equal(["Small", "Normal", "Large", "Extra large"], sizes.Items.Cast<object>().Select(item => item.ToString()));
        Assert.Equal(TextSizes.Normal, sizes.SelectedItem);
        var today = UiTest.Named<TextBlock>(window, "TodayLabel");
        Assert.Equal(1, DrawnAt(today));

        foreach (var size in TextSizes.All.Reverse())
        {
            sizes.SelectedItem = size;
            ui.Pump();
            Assert.Equal(size, ui.Database.GetTextSize());
            Assert.Equal(size.Scale, DrawnAt(today));
            Assert.Equal(size.Scale, DrawnAt(sizes));
        }

        window.Close();
    }));

    [Fact]
    public void Settings_opens_on_the_saved_size_and_finds_it_by_search() => Ui.Run(ui =>
    {
        ui.Database.SetTextSize(TextSizes.Large);
        var settings = new SettingsView();
        settings.Connect(new EmptySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(settings);
        settings.Load();
        ui.Pump();
        Assert.Equal(TextSizes.Large, UiTest.Named<ListBox>(settings, "TextSizeChoices").SelectedItem);
        Window.GetWindow(settings).Close();
    });

    [Fact]
    public void At_Normal_the_window_is_as_it_always_was() => Ui.Run(ui => Sized(ui, () =>
    {
        TextScaling.Apply(TextSizes.Normal);
        var window = Main(ui);
        Assert.Equal((1040d, 480d), (window.MinWidth, window.MinHeight));

        // Windows itself lets no window be bigger than a screen as small as GitHub's.
        var (widest, tallest) = (Math.Min(1280, SystemParameters.MaximumWindowTrackWidth), Math.Min(780, SystemParameters.MaximumWindowTrackHeight));
        Assert.Equal((Math.Round(widest), Math.Round(tallest)), (Math.Round(window.Width), Math.Round(window.Height)));
        Assert.Equal(64, WindowChrome.GetWindowChrome(window).CaptionHeight);
        window.Close();
    }));

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void Going_back_to_Normal_gives_the_width_from_before_unless_it_was_resized(bool resized) => Ui.Run(ui => Sized(ui, () =>
    {
        // Narrow enough for any screen: Ask is to the side, and even the widest here is under 1024.
        ui.Database.SetPreference("ask_hidden", "1");
        var window = Main(ui);
        window.Width = 800;
        ui.Pump();
        TextScaling.Apply(TextSizes.Large);
        TextScaling.Apply(TextSizes.Find("extra_large"));
        ui.Pump();
        Assert.Equal(Math.Round(window.MinWidth), Math.Round(window.Width));
        Assert.True(window.Width > 1000);

        if (resized)
        {
            window.Width = 1020;
            ui.Pump();
        }

        TextScaling.Apply(TextSizes.Normal);
        ui.Pump();
        Assert.Equal(resized ? 1020 : 800, Math.Round(window.Width));
        window.Close();
    }));

    [Fact]
    public void A_size_picked_while_maximized_widens_the_window_once_it_is_restored() => Ui.Run(ui => Sized(ui, () =>
    {
        ui.Database.SetPreference("ask_hidden", "1");
        var window = Main(ui);
        window.Width = 800;
        ui.Pump();
        window.WindowState = WindowState.Maximized;
        ui.Pump();
        TextScaling.Apply(TextSizes.Find("extra_large"));
        ui.Pump();

        window.WindowState = WindowState.Normal;
        ui.Pump();
        Assert.True(window.MinWidth > 1000);
        Assert.Equal(Math.Round(window.MinWidth), Math.Round(window.Width));
        Assert.Equal(Math.Round(window.MinWidth), Math.Round(window.ActualWidth));

        window.WindowState = WindowState.Maximized;
        ui.Pump();
        TextScaling.Apply(TextSizes.Normal);
        ui.Pump();
        window.WindowState = WindowState.Normal;
        ui.Pump();
        Assert.Equal(800, Math.Round(window.Width));
        window.Close();
    }));

    [Theory]
    [InlineData("small")]
    [InlineData("large")]
    [InlineData("extra_large")]
    public void The_smallest_size_and_the_strip_to_drag_by_follow_the_text(string name) => Ui.Run(ui => Sized(ui, () =>
    {
        var window = Main(ui);
        var scale = TextSizes.Find(name).Scale;
        TextScaling.Apply(TextSizes.Find(name));
        ui.Pump();

        Assert.Equal(1040 * scale, window.MinWidth, 3);
        Assert.Equal(480 * scale, window.MinHeight, 3);
        Assert.True(window.ActualWidth > window.MinWidth - 1, $"{window.ActualWidth} wide");
        var bar = UiTest.Named<Border>(window, "TopBar");
        Assert.Equal(bar.TransformToAncestor(window).TransformBounds(new Rect(bar.RenderSize)).Height, WindowChrome.GetWindowChrome(window).CaptionHeight, 1.0);
        window.Close();
    }));

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(2)]
    [InlineData(3)]
    [InlineData(4)]
    [InlineData(5)]
    public void On_a_1366_by_768_screen_Extra_large_keeps_every_page_and_Ask_inside_the_window(int page) => Ui.Run(ui => Sized(ui, () =>
    {
        ItemsWindow.ScreenSizeOf = _ => new Size(1366, 728);
        TextScaling.Apply(TextSizes.ExtraLarge);
        var window = Main(ui);
        UiTest.Named<ListBox>(window, "Menu").SelectedIndex = page;
        ui.Pump();

        Assert.True(window.AskShown);
        Assert.True(window.MinWidth <= 1366 && window.MinHeight <= 728);
        Assert.True(window.ActualHeight < 729, $"{window.ActualHeight} high");
        if (SystemParameters.MaximumWindowTrackWidth >= 1366)
        {
            Assert.True(window.ActualWidth < 1367, $"{window.ActualWidth} wide");
            var ask = UiTest.Named<Border>(window, "AskColumn");
            Assert.True(ask.TranslatePoint(new Point(ask.ActualWidth, 0), window).X <= window.ActualWidth, "Ask goes past the window");
        }

        var find = UiTest.Named<Button>(window, "FindButton");
        Assert.True(find.TranslatePoint(new Point(0, find.ActualHeight), window).Y <= window.ActualHeight, "The side list goes past the window");
        window.Close();
    }));

    [Fact]
    public void On_that_screen_a_busy_day_in_the_week_still_leaves_room_for_the_hours() => Ui.Run(ui => Sized(ui, () =>
    {
        ItemsWindow.ScreenSizeOf = _ => new Size(1366, 728);
        for (var item = 1; item <= 8; item++)
        {
            ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, $"Made up task {item}", DateOnly.FromDateTime(DateTime.Now)), DateTime.Now);
        }

        TextScaling.Apply(TextSizes.ExtraLarge);
        var window = Main(ui);
        UiTest.Named<ListBox>(window, "Menu").SelectedIndex = 1;
        ui.Pump();
        var toggle = UiTest.Named<Button>(UiTest.Descendants<TodayView>(window).Single(), "ViewToggle");
        toggle.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, toggle));
        ui.Pump();

        var week = UiTest.Descendants<WeekView>(window).Single();
        var header = UiTest.Named<ScrollViewer>(week, "HeaderScroll");
        Assert.True(header.ScrollableHeight > 0);
        var hours = UiTest.Named<ScrollViewer>(week, "GridScroll").ActualHeight;
        Assert.True(hours >= WeekView.HoursLeast - 1, $"The hours are {hours:0} high");

        // The day names still sit over their columns.
        var (names, grid) = (UiTest.Named<Grid>(week, "Header"), UiTest.Named<Grid>(week, "Hours"));
        Assert.Equal(grid.ActualWidth, names.ActualWidth, 1.0);
        window.Close();
    }));

    [Fact]
    public void A_dialog_is_wider_by_the_same_amount_and_one_taller_than_the_screen_scrolls() => Ui.Run(ui => Sized(ui, () =>
    {
        var owner = OffScreen(ui, new Window { ShowInTaskbar = false });
        AddItemWindow Form() => OffScreen(ui, new AddItemWindow(owner, ItemKind.Task, Today, [new FormPlace("Personal")], null, _ => null));
        var usual = Form();
        var (width, height) = (usual.ActualWidth, usual.ActualHeight);
        Assert.Equal(420, width, 1.0);
        Assert.Equal(ScrollBarVisibility.Auto, UiTest.Descendants<DialogScroll>(usual).Single().VerticalScrollBarVisibility);
        Assert.Equal(0, UiTest.Descendants<DialogScroll>(usual).Single().ScrollableHeight, 0.5);
        usual.Close();

        TextScaling.Apply(TextSizes.ExtraLarge);
        var big = Form();
        Assert.Equal(546, big.ActualWidth, 1.0);
        Assert.Equal(height * 1.3, big.ActualHeight, 3.0);
        Assert.Equal(1.3, DrawnAt((Visual)big.Content));
        big.Close();

        ItemsWindow.ScreenSizeOf = _ => new Size(1366, 300);
        var squeezed = Form();
        Assert.Equal(300, squeezed.ActualHeight, 1.0);
        Assert.True(UiTest.Descendants<DialogScroll>(squeezed).Single().ScrollableHeight > 0);
        squeezed.Close();
        owner.Close();
    }));

    [Fact]
    public void Cards_already_up_grow_and_stay_in_the_corner_without_covering_each_other() => Ui.Run(ui => Sized(ui, () =>
    {
        ReminderWindow Card(string title)
        {
            var item = ui.Database.AddByHand(new HandAddedItem(ItemKind.Reminder, title, Today), DateTime.Now).Item!;
            var card = new ReminderWindow(new DueReminder(1, item, null, null), "Done", 10, () => { }, () => { });
            card.Show();
            ui.Pump();
            return card;
        }

        var (first, second) = (Card("Water the plants"), Card("Call the bank"));
        var area = SystemParameters.WorkArea;
        foreach (var size in new[] { TextSizes.ExtraLarge, TextSizes.Small, TextSizes.Normal })
        {
            TextScaling.Apply(size);
            ui.Pump();
            Assert.Equal(440 * size.Scale, first.ActualWidth, 1.0);
            foreach (var card in new[] { first, second })
            {
                Assert.Equal(area.Right - CornerCards.ScreenMargin, card.Left + card.ActualWidth, 1.0);
            }

            Assert.Equal(area.Bottom - CornerCards.ScreenMargin, first.Top + first.ActualHeight, 1.0);
            Assert.Equal(first.Top - CornerCards.CardGap, second.Top + second.ActualHeight, 1.0);
        }

        second.Close();
        first.Close();
    }));

    [Fact]
    public void A_late_night_card_keeps_its_foot_on_the_corner_as_the_size_and_its_buttons_change() => Ui.Run(ui => Sized(ui, () =>
    {
        var prompt = new LateNightPrompt(Today, false, "It's 11:30 PM", "Tomorrow: work at 8:00 AM", ["Evening step", "Wind-down step"]);
        var card = new LateNightWindow(prompt, new LateNightActions(_ => null, () => { }, () => LateCheckIns.StopAtChoices(new DateTime(2026, 11, 10, 23, 32, 0)), _ => { }, () => { }, () => true));
        card.Show();
        ui.Pump();
        var area = SystemParameters.WorkArea;
        void Press(string label)
        {
            var button = UiTest.Descendants<Button>(card).Single(button => (button.Content as string) == label);
            button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));
            ui.Pump();
        }

        void InTheCorner(TextSize size)
        {
            Assert.Equal(440 * size.Scale, card.ActualWidth, 1.0);
            Assert.Equal(area.Right - CornerCards.ScreenMargin, card.Left + card.ActualWidth, 1.0);
            Assert.Equal(area.Bottom - CornerCards.ScreenMargin, card.Top + card.ActualHeight, 1.5);
            Assert.Equal(0, UiTest.Descendants<DialogScroll>(card).Single().ScrollableHeight, 0.5);
        }

        foreach (var size in new[] { TextSizes.ExtraLarge, TextSizes.Small, TextSizes.Normal })
        {
            TextScaling.Apply(size);
            ui.Pump();
            InTheCorner(size);
            Press(LateCheckIns.StopAtLabel);
            InTheCorner(size);
            Press(LateNightWindow.Back);
            InTheCorner(size);
        }

        card.Close();
    }));

    [Fact]
    public void Quick_add_hidden_while_the_size_changes_opens_at_the_new_one() => Ui.Run(ui => Sized(ui, () =>
    {
        var quick = OffScreen(ui, new CaptureWindow(_ => { }, _ => { }));
        var middle = quick.Left + (quick.ActualWidth / 2);
        quick.Hide();
        TextScaling.Apply(TextSizes.Large);
        quick.Show();
        ui.Pump();
        Assert.Equal(690, quick.ActualWidth, 1.0);
        Assert.Equal(middle, quick.Left + (quick.ActualWidth / 2), 1.0);
        quick.Close();
    }));

    [Fact]
    public void Menus_their_submenus_and_tips_are_drawn_at_the_picked_size() => Ui.Run(ui => Sized(ui, () =>
    {
        TextScaling.Apply(TextSizes.ExtraLarge);
        var window = Main(ui);
        var target = UiTest.Named<TextBlock>(window, "TodayLabel");

        // The other tests' menus draw nothing, so this one is given App.xaml's own style.
        var child = new MenuItem { Header = "Tomorrow" };
        var parent = new MenuItem { Header = "Move to" };
        parent.Items.Add(child);
        var menu = new ContextMenu { PlacementTarget = target, Placement = PlacementMode.Bottom, Style = (Style)Ui.ReadAppXaml()[typeof(ContextMenu)] };
        menu.Items.Add(parent);
        menu.IsOpen = true;
        ui.Pump();
        Assert.Equal(1.3, DrawnAt(parent));
        parent.IsSubmenuOpen = true;
        ui.Pump();
        Assert.Equal(1.3, DrawnAt(child));
        menu.IsOpen = false;

        var words = new TextBlock { Text = "Previous month" };
        var tip = new ToolTip { Content = words, PlacementTarget = target, IsOpen = true };
        ui.Pump();
        Assert.Equal(1.3, DrawnAt(words));
        tip.IsOpen = false;
        window.Close();
    }));

    [Fact]
    public void Every_window_uses_the_shared_style_that_follows_the_size()
    {
        var windows = typeof(ItemsWindow).Assembly.GetTypes().Where(type => typeof(Window).IsAssignableFrom(type)).Select(type => type.Name).ToList();
        Assert.Contains("ItemsWindow", windows);
        Ui.Run(ui =>
        {
            foreach (var type in typeof(ItemsWindow).Assembly.GetTypes().Where(type => typeof(Window).IsAssignableFrom(type)))
            {
                // Read from the markup each window is built from, without making one.
                using var stream = Application.GetResourceStream(new Uri($"/Waypoint;component/{type.Name.ToLowerInvariant()}.xaml", UriKind.Relative)).Stream;
                using var copy = new MemoryStream();
                stream.CopyTo(copy);
                Assert.Contains("AppWindow", System.Text.Encoding.UTF8.GetString(copy.ToArray()), StringComparison.Ordinal);
            }
        });
    }
}
