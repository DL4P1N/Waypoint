using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Waypoint.App;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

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
        database.AddCategory("Meals out", 6000, BudgetPeriod.Week);
        database.AddCategory("Groceries", 9000, BudgetPeriod.Week);
        database.AddExpense("Made Up Diner", 3150, "Meals out", InDays(0), now);
        database.AddPaymentAppMoney(new PaymentAppRepayment("app|made-up-1", "Jordan Example", 2500, null, InDays(0)));
    }

    private static void Save(FrameworkElement root, string name)
    {
        var folder = Environment.GetEnvironmentVariable("WAYPOINT_SCREENSHOTS")!;
        Directory.CreateDirectory(folder);
        var bitmap = new RenderTargetBitmap((int)Math.Ceiling(root.ActualWidth), (int)Math.Ceiling(root.ActualHeight), 96, 96, PixelFormats.Pbgra32);
        var visual = new DrawingVisual();
        using (var context = visual.RenderOpen())
        {
            context.DrawRectangle(Brushes.Black, null, new Rect(0, 0, root.ActualWidth, root.ActualHeight));
            context.DrawRectangle(new VisualBrush(root), null, new Rect(0, 0, root.ActualWidth, root.ActualHeight));
        }

        bitmap.Render(visual);
        var encoder = new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(bitmap));
        using var file = File.Create(Path.Combine(folder, name));
        encoder.Save(file);
    }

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
        ui.Pump();
        Save(root, "home.png");

        menu.SelectedIndex = 1;
        ui.Pump();
        Save(root, "todo.png");

        window.Width = 1040;
        menu.SelectedIndex = 0;
        ui.Pump();
        Save(root, "home-narrow.png");
        window.Close();
    });
}
