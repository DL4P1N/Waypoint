using System.IO;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Microsoft.Data.Sqlite;
using Waypoint.App;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>The window in place of a start that ended without a word. Every value is made up.</summary>
public sealed class DatabaseProblemWindowTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 12, 8, 9, 0, 0);
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-problem-{Guid.NewGuid():N}");
    private readonly string _path;

    public DatabaseProblemWindowTests()
    {
        Directory.CreateDirectory(_folder);
        _path = Path.Combine(_folder, "waypoint.db");
        var database = new WaypointDatabase(_path);
        database.CreateNote("Made up lecture", "Made up notes", Now);
        database.BackUpNow(Now);
        SqliteConnection.ClearAllPools();
        File.WriteAllText(_path, "This was a database once, and now it is only made up words.");
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    private OpenProblem Problem()
    {
        try
        {
            _ = new WaypointDatabase(_path);
        }
        catch (SqliteException exception)
        {
            return OpenProblem.From(exception);
        }

        throw new InvalidOperationException("It opened.");
    }

    private static void WaitFor(UiTest ui, Func<bool> done)
    {
        for (var turn = 0; turn < 400 && !done(); turn++)
        {
            Thread.Sleep(25);
            ui.Pump();
        }

        Assert.True(done());
    }

    private DatabaseProblemWindow Show(UiTest ui, OpenProblem? problem = null)
    {
        var window = new DatabaseProblemWindow(_path, problem ?? Problem())
        {
            WindowStartupLocation = WindowStartupLocation.Manual,
            Left = -20000,
            ShowActivated = false,
            ShowInTaskbar = false,
        };
        window.Show();
        ui.Pump();
        return window;
    }

    [Fact]
    public void It_says_what_happened_and_puts_the_newest_good_backup_back() => Ui.Run(ui =>
    {
        var window = Show(ui);
        var status = UiTest.Named<TextBlock>(window, "Status");
        var putBack = UiTest.Named<Button>(window, "PutBackButton");
        WaitFor(ui, () => putBack is { IsVisible: true, IsEnabled: true });
        Assert.Contains("damaged", UiTest.Named<TextBlock>(window, "What").Text);
        Assert.Contains(_folder, UiTest.Named<TextBlock>(window, "Where").Text);
        Assert.Contains("newest good backup", status.Text);
        Picture(window);

        // Nothing is put back by a stray Enter or Esc, and a screen reader hears which backup the button means.
        Assert.False(putBack.IsDefault);
        Assert.True(UiTest.Named<Button>(window, "AgainButton").IsDefault);
        Assert.True(UiTest.Named<Button>(window, "CloseButton").IsCancel);
        Assert.StartsWith("Put back the backup from", AutomationProperties.GetName(putBack));
        Assert.Equal(AutomationLiveSetting.Polite, AutomationProperties.GetLiveSetting(status));

        var closed = false;
        window.Closed += (_, _) => closed = true;
        putBack.RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
        WaitFor(ui, () => closed);

        Assert.True(window.Again);
        Assert.Contains("waypoint-unreadable-", window.Said);
        Assert.Equal("Made up lecture", Assert.Single(new WaypointDatabase(_path).GetNotes()).Title);
        Assert.Single(Directory.GetFiles(_folder, "waypoint-unreadable-*.db"));
    });

    [Fact]
    public void With_no_good_backup_it_says_so_and_offers_none() => Ui.Run(ui =>
    {
        foreach (var backup in Directory.GetFiles(WaypointDatabase.BackupFolderFor(_path)))
        {
            File.WriteAllText(backup, "a made up damaged backup, long enough to have a header");
        }

        var window = Show(ui);
        var status = UiTest.Named<TextBlock>(window, "Status");
        WaitFor(ui, () => status.Text.StartsWith("There's no good backup", StringComparison.Ordinal));

        Assert.False(UiTest.Named<Button>(window, "PutBackButton").IsVisible);
        Assert.True(UiTest.Named<Button>(window, "AgainButton").IsEnabled);
        window.Close();
        Assert.False(window.Again);
    });

    [Fact]
    public void When_another_program_has_the_file_only_trying_again_is_offered() => Ui.Run(ui =>
    {
        var window = Show(ui, OpenProblem.From(new SqliteException("made up", 5)));

        Assert.Contains("Another program", UiTest.Named<TextBlock>(window, "What").Text);
        Assert.False(UiTest.Named<Button>(window, "PutBackButton").IsVisible);
        UiTest.Named<Button>(window, "AgainButton").RaiseEvent(new RoutedEventArgs(Button.ClickEvent));
        Assert.True(window.Again);
        Assert.Null(window.Said);
    });

    /// <summary>With WAYPOINT_SCREENSHOTS set, a picture of the window for looking at.</summary>
    private static void Picture(Window window)
    {
        if (Environment.GetEnvironmentVariable("WAYPOINT_SCREENSHOTS") is not { Length: > 0 } folder)
        {
            return;
        }

        var picture = new RenderTargetBitmap((int)window.ActualWidth, (int)window.ActualHeight, 96, 96, PixelFormats.Pbgra32);
        picture.Render(window);
        var file = new PngBitmapEncoder();
        file.Frames.Add(BitmapFrame.Create(picture));
        using var stream = File.Create(Path.Combine(folder, "pc-database-problem.png"));
        file.Save(stream);
    }
}
