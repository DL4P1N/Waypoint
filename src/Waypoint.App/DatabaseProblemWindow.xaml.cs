using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Automation;
using Waypoint.Core;
using Waypoint.Core.Data;

namespace Waypoint.App;

/// <summary>
/// Shown at start when the database can't be opened, in place of closing without a word: what happened, where the data
/// is, and the newest good backup to put back. Enter only tries again, so nothing is put back by a stray key, and the
/// file that couldn't be opened is renamed rather than deleted.
/// </summary>
public partial class DatabaseProblemWindow : Window
{
    private readonly string _databasePath;
    private readonly HashSet<string> _tried = new(StringComparer.OrdinalIgnoreCase);
    private BackupFile? _backup;
    private bool _working;

    public DatabaseProblemWindow(string databasePath, OpenProblem problem)
    {
        InitializeComponent();
        WindowStyling.Apply(this);
        _databasePath = databasePath;
        What.Text = $"{problem.Text} Nothing has been deleted.";
        Where.Text = $"Your data is in {Path.GetDirectoryName(databasePath)}, with the details of the problem in errors.log.";
        Status.Visibility = Visibility.Collapsed;
        Loaded += async (_, _) =>
        {
            AgainButton.Focus();
            if (problem.BackupHelps)
            {
                await LookAsync();
            }
        };
        Closing += OnClosing;
    }

    /// <summary>Open the database again: a backup was put back, or the person asked to try again. False closes Waypoint.</summary>
    public bool Again { get; private set; }

    /// <summary>What to say once Waypoint is open, when a backup was put back.</summary>
    public string? Said { get; private set; }

    /// <summary>Looks for the newest good backup that hasn't been tried, off the window's thread since each is read whole.</summary>
    internal async Task LookAsync(string before = "")
    {
        Busy(true, $"{before}Looking for a good backup...");
        try
        {
            _backup = await Task.Run(() => WaypointDatabase.NewestGoodBackup(_databasePath, _tried));
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            _backup = null;
            before = $"{before}The backups couldn't be read. {PlainProblem.Report(exception)} ";
        }

        Busy(false, _backup is { } backup
            ? $"{before}The newest good backup is from {When(backup)}. Putting it back brings back your data as it was then. The file Waypoint can't open is kept beside it under another name."
            : $"{before}There's no {(_tried.Count > 0 ? "other " : "")}good backup in {WaypointDatabase.BackupFolderFor(_databasePath)}.");
    }

    internal async Task PutBackAsync()
    {
        if (_working || _backup is not { } backup)
        {
            return;
        }

        Busy(true, $"Putting back the backup from {When(backup)}...");
        try
        {
            var result = await Task.Run(() => WaypointDatabase.PutBack(_databasePath, backup));
            Said = SaidOf(When(backup), result);
        }
        catch (BackupNotUsableException exception)
        {
            PlainProblem.Report(exception);
            _tried.Add(backup.Path);
            await LookAsync($"The backup from {When(backup)} couldn't be used, so nothing was changed. ");
            return;
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            Busy(false, $"The backup from {When(backup)} isn't back yet. {PlainProblem.Report(exception)} Nothing was lost. Try again in a moment.");
            return;
        }

        Finish(again: true);
    }

    internal static string SaidOf(string? when, PutBackResult result)
    {
        var said = when is null ? "Your data is back from a backup." : $"Your data is back as it was on {when}.";
        if (result.SetAside is { } aside)
        {
            said += $" The file Waypoint couldn't open is kept as {Path.GetFileName(aside)} in the data folder.";
        }

        return result.SyncTurnedOff
            ? $"{said} That backup is from before your phone was paired, so sync is off. If you pair the phone again, what's on both will be there twice."
            : said;
    }

    private static string When(BackupFile backup) => backup.At.ToString("dddd, MMM d 'at' h:mm tt", CultureInfo.CurrentCulture);

    private void Busy(bool working, string status)
    {
        _working = working;
        Status.Text = status;
        Status.Visibility = Visibility.Visible;
        LiveRegion.Announce(Status);
        PutBackButton.Visibility = _backup is not null ? Visibility.Visible : Visibility.Collapsed;
        PutBackButton.IsEnabled = !working;
        AgainButton.IsEnabled = !working;
        CloseButton.IsEnabled = !working;
        if (_backup is { } backup)
        {
            AutomationProperties.SetName(PutBackButton, $"Put back the backup from {When(backup)}");
        }

        // A button turned off loses the keyboard, so it goes back to the safe one once there's something to choose.
        if (!working && IsLoaded && !IsKeyboardFocusWithin)
        {
            AgainButton.Focus();
        }
    }

    private void Finish(bool again)
    {
        Again = again;
        _working = false;
        Close();
    }

    /// <summary>Closed partway it would still be put back at the next start, but the person should see it done.</summary>
    private void OnClosing(object? sender, CancelEventArgs e) => e.Cancel = _working;

    private async void OnPutBackClicked(object sender, RoutedEventArgs e) => await PutBackAsync();

    private void OnAgainClicked(object sender, RoutedEventArgs e) => Finish(again: true);

    private void OnCloseClicked(object sender, RoutedEventArgs e) => Finish(again: false);

    private void OnFolderClicked(object sender, RoutedEventArgs e)
    {
        try
        {
            Process.Start(new ProcessStartInfo(Path.GetDirectoryName(_databasePath)!) { UseShellExecute = true });
        }
        catch (Exception exception) when (exception is Win32Exception or InvalidOperationException or IOException)
        {
            Busy(_working, $"The folder couldn't be opened. {PlainProblem.Report(exception)}");
        }
    }
}
