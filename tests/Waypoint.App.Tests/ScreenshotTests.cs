using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Waypoint.App;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Calendar;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.App.Tests;

/// <summary>Runs only when WAYPOINT_SCREENSHOTS names a folder, so the usual test run never writes pictures.</summary>
public sealed class ScreenshotFactAttribute : FactAttribute
{
    public ScreenshotFactAttribute()
    {
        if (string.IsNullOrEmpty(Environment.GetEnvironmentVariable("WAYPOINT_SCREENSHOTS")))
        {
            Skip = "Set WAYPOINT_SCREENSHOTS to a folder to take screenshots of the main window.";
        }
    }
}

/// <summary>
/// Pictures of the main window's pages, drawn off screen from made-up data, for checking the look against the
/// mockups: <c>$env:WAYPOINT_SCREENSHOTS="C:\some\folder"; dotnet test --filter ScreenshotTests</c>.
/// </summary>
public sealed class ScreenshotTests
{
    private static DateOnly InDays(int days) => DateOnly.FromDateTime(DateTime.Now).AddDays(days);

    private static void MadeUp(WaypointDatabase database)
    {
        var now = DateTime.Now;
        database.AddByHand(new HandAddedItem(ItemKind.Task, "Return the library books", InDays(-1)), now);
        database.AddByHand(new HandAddedItem(ItemKind.Deadline, "Lab report for Chemistry", InDays(0), new TimeOnly(23, 59), Course: "CHEM 110"), now);
        database.AddByHand(new HandAddedItem(ItemKind.Event, "Study group", InDays(0), new TimeOnly(Math.Min(now.Hour + 1, 23), 30), new TimeOnly(Math.Min(now.Hour + 2, 23), 45)), now);
        database.AddByHand(new HandAddedItem(ItemKind.Exam, "Calculus midterm", InDays(2), new TimeOnly(10, 0), Course: "MATH 201"), now);
        database.AddByHand(new HandAddedItem(ItemKind.Task, "Email the advisor about next term", InDays(3)), now);
        database.AddByHand(new HandAddedItem(ItemKind.Task, "Take out the recycling", InDays(0)), now);
        database.AddWaitingByHand("Prof. Made Up", "next term", InDays(1), null, now.AddDays(-4));
        database.AddListEntry(WaypointDatabase.ShoppingList, "Oat milk", now);
        database.AddListEntry(WaypointDatabase.ShoppingList, "Bananas", now);
        database.AddListEntry(WaypointDatabase.ShoppingList, "Coffee filters", now);
        database.CreateNote("Camping trip", "Tent, stove, two sleeping bags, and the blue cooler.", now.AddDays(-2));
        database.AddCategory("Meals out", 20000, BudgetPeriod.Week);
        database.AddCategory("Groceries", 40000, BudgetPeriod.Week);
        database.AddExpense("Made Up Diner", 3150, "Meals out", InDays(0), now);
        database.AddPaymentAppMoney(new PaymentAppRepayment("app|made-up-1", "Jordan Example", 2500, null, InDays(0)));
    }

    /// <summary>Lets the layout and the Ask column's slide settle before a picture.</summary>
    private static void Settle(UiTest ui)
    {
        for (var turn = 0; turn < 8; turn++)
        {
            Thread.Sleep(60);
            ui.Pump();
        }
    }

    private static void Save(FrameworkElement root, string name, Brush? ground = null)
    {
        var folder = Environment.GetEnvironmentVariable("WAYPOINT_SCREENSHOTS")!;
        Directory.CreateDirectory(folder);
        // Drawn at the larger size so nothing is cramped, then scaled down to the README's 800x600.
        var width = (int)Math.Ceiling(root.ActualWidth);
        var height = (int)Math.Ceiling(root.ActualHeight);
        var big = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
        var visual = new DrawingVisual();
        using (var context = visual.RenderOpen())
        {
            context.DrawRectangle(ground ?? Brushes.Black, null, new Rect(0, 0, width, height));
            context.DrawRectangle(new VisualBrush(root) { Stretch = Stretch.None, AlignmentX = AlignmentX.Left, AlignmentY = AlignmentY.Top, ViewboxUnits = BrushMappingMode.Absolute, Viewbox = new Rect(0, 0, root.ActualWidth, root.ActualHeight) }, null, new Rect(0, 0, root.ActualWidth, root.ActualHeight));
        }

        big.Render(visual);
        var small = new RenderTargetBitmap(ReadmeWidth, ReadmeHeight, 96, 96, PixelFormats.Pbgra32);
        var shrunk = new DrawingVisual();
        RenderOptions.SetBitmapScalingMode(shrunk, BitmapScalingMode.Fant);
        using (var context = shrunk.RenderOpen())
        {
            context.DrawImage(big, new Rect(0, 0, ReadmeWidth, ReadmeHeight));
        }

        small.Render(shrunk);
        var encoder = new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(small));
        using var file = File.Create(Path.Combine(folder, name));
        encoder.Save(file);
    }

    private const int ReadmeWidth = 800;
    private const int ReadmeHeight = 600;
    // The window is laid out at 3:2 times the README's size, then scaled down.
    private const double DrawnWidth = 1200;
    private const double DrawnHeight = 900;

    private static ClassSchedule MadeUpClasses() => new(
        InDays(-60), InDays(60),
        [
            new ClassMeeting("CHEM 110", "Room 204", [DayOfWeek.Monday, DayOfWeek.Wednesday, DayOfWeek.Friday], new TimeOnly(9, 0), new TimeOnly(9, 50), 15),
            new ClassMeeting("MATH 201", "Room 118", [DayOfWeek.Tuesday, DayOfWeek.Thursday], new TimeOnly(11, 0), new TimeOnly(12, 15), 10),
            new ClassMeeting("Work", "", [DayOfWeek.Saturday], new TimeOnly(10, 0), new TimeOnly(16, 0), 0, EventType.Shift),
        ],
        []);

    private static ItemsWindow OpenWindow(UiTest ui, ClassSchedule classes)
    {
        var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { })
        {
            ShowActivated = false,
            WindowStartupLocation = WindowStartupLocation.Manual,
            Left = -20000,
            Top = -20000,
            Width = DrawnWidth,
            Height = DrawnHeight,
            Classes = classes,
        };
        var bedtime = new BedtimeSchedule(new BedtimeSettings(), null);
        window.ConnectSettings(new EmptySettings(), bedtime, new BedtimeSettings(), () => []);
        window.ShowAsk(false, remember: false);
        window.Width = DrawnWidth;
        window.Height = DrawnHeight;
        window.Show();
        var now = DateTime.Now;
        var next = classes.Meetings[0];
        window.Refresh(0, null, null, null, null, new ClassOccurrence(next, DateOnly.FromDateTime(now).ToDateTime(next.Start)));
        ui.Pump();
        return window;
    }

    /// <summary>
    /// The six pictures the README shows (docs/images/pc-*.png, 800x600) from a fresh temp database of made-up data:
    /// <c>scripts/screenshots-pc.ps1</c> runs this and fails if one is missing.
    /// </summary>
    [ScreenshotFact]
    public void Readme_pictures() => Ui.Run(ui =>
    {
        MadeUp(ui.Database);
        ui.Database.AddCategory("Gas", 15000, BudgetPeriod.Week);
        ui.Database.AddCategory("Fun", 10000, BudgetPeriod.Month);
        ui.Database.AddExpense("Made Up Cinema", 1400, "Fun", InDays(0), DateTime.Now);
        ui.Database.SetSavingsGoal(600000, DateTime.Now.AddMonths(6), DateOnly.FromDateTime(DateTime.Now));
        var window = OpenWindow(ui, MadeUpClasses());
        window.ShowAsk(false, remember: false);
        window.Width = DrawnWidth;
        window.Height = DrawnHeight;
        Settle(ui);
        var root = (FrameworkElement)window.Content;
        var menu = UiTest.Named<ListBox>(window, "Menu");
        var resources = Application.Current.Resources;
        try
        {
            menu.SelectedIndex = 0;
            Settle(ui);
            Save(root, "pc-home.png");

            menu.SelectedIndex = 1;
            Settle(ui);
            Save(root, "pc-todo.png");

            var toggle = UiTest.Named<Button>(UiTest.Descendants<TodayView>(window).Single(), "ViewToggle");
            toggle.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, toggle));
            Settle(ui);
            // The week opens scrolled to the hour it is now, which at night hides the classes; show it from the top.
            UiTest.Named<ScrollViewer>(UiTest.Named<WeekView>(UiTest.Descendants<TodayView>(window).Single(), "WeekPage"), "GridScroll").ScrollToTop();
            Settle(ui);
            Save(root, "pc-week.png");
            toggle.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, toggle));

            menu.SelectedIndex = 3;
            Settle(ui);
            Save(root, "pc-budget.png");

            menu.SelectedIndex = 0;
            ThemeBrushes.Apply(resources, Themes.For(Themes.Light, "gray"));
            window.Refresh(0, null, null, null, null, null);
            Settle(ui);
            Save(root, "pc-home-light.png", window.Background);

            ThemeBrushes.Apply(resources, Themes.For(Themes.Sepia, "gray"));
            window.Refresh(0, null, null, null, null, null);
            Settle(ui);
            Save(root, "pc-home-sepia.png", window.Background);
        }
        finally
        {
            ThemeBrushes.Apply(resources, Themes.Default);
            window.Close();
        }
    });

    [ScreenshotFact]
    public void Home_and_To_do() => Ui.Run(ui =>
    {
        MadeUp(ui.Database);
        var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { })
        {
            ShowActivated = false,
            WindowStartupLocation = WindowStartupLocation.Manual,
            Left = -20000,
            Top = -20000,
            Width = 1280,
            Height = 780,
        };
        var bedtime = new BedtimeSchedule(new BedtimeSettings(), null);
        window.ConnectSettings(new EmptySettings(), bedtime, new BedtimeSettings(), () => []);
        window.Show();
        window.Refresh(0, null, null, null, null, null);
        ui.Pump();
        var root = (FrameworkElement)window.Content;
        var menu = UiTest.Named<ListBox>(window, "Menu");

        menu.SelectedIndex = 0;
        Settle(ui);
        Save(root, "home.png");

        menu.SelectedIndex = 1;
        Settle(ui);
        Save(root, "todo.png");

        window.Width = 1040;
        menu.SelectedIndex = 0;
        Settle(ui);
        Save(root, "home-narrow.png");
        window.Close();
    });
}
