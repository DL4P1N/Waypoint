using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text.Json;
using System.Threading;
using System.Windows;
using System.Windows.Threading;
using Waypoint.Core;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Remote;
using Waypoint.Core.Theme;
using Forms = System.Windows.Forms;

namespace Waypoint.App;

/// <summary>Backing up and restoring on this PC, exporting notes, and importing bank files.</summary>
public partial class App
{
    private const string RestoreTitle = "Restore a backup";
    private const string RecordingBlocksRestore = "A lecture is recording. Stop the recording first, then restore.";

    private void BackUpNow()
    {
        try
        {
            _itemsWindow.SaveDrafts();
            var path = _database.BackUpNow(DateTime.Now);
            ShowToast("Backed up", $"Saved a copy in {Path.GetDirectoryName(path)}");
        }
        catch (BackupDamagedException exception)
        {
            ShowToast("Backup didn't work", $"{PlainProblem.Report(exception)} To go back to one from before the damage, choose Restore a backup...");
        }
        catch (Exception exception)
        {
            ShowToast("Backup didn't work", $"{PlainProblem.Report(exception)} Try Back up now again in a moment.");
        }
    }

    /// <summary>
    /// Asks first, and saves how things are now before replacing anything. Everything that writes is stopped before the
    /// copy goes in, so nothing started against the old data finishes against the restored one, and Waypoint then
    /// starts again straight away, since what was stopped isn't started again in this run.
    /// </summary>
    private async void RestoreBackup()
    {
        if (_restoring)
        {
            return;
        }

        Directory.CreateDirectory(_database.BackupFolder);
        using var dialog = new Forms.OpenFileDialog
        {
            Filter = "Waypoint backups (*.db)|*.db",
            Title = "Choose a backup to restore",
            InitialDirectory = _database.BackupFolder,
        };
        if (FileDialogs.Shared.Show(dialog.ShowDialog, Forms.DialogResult.Cancel) != Forms.DialogResult.OK)
        {
            return;
        }

        var when = File.GetLastWriteTime(dialog.FileName).ToString("dddd, MMM d 'at' h:mm tt", CultureInfo.CurrentCulture);
        if (!NoteConfirmWindow.Ask(
            _itemsWindow,
            RestoreTitle,
            $"Replace everything in Waypoint with the backup from {when}?",
            ExclusiveRestore.Detail(paired: _phoneSync?.HasPhone == true),
            "Restore",
            "Cancel"))
        {
            return;
        }

        // Turned down before anything is stopped, so Waypoint doesn't start again for nothing.
        var path = dialog.FileName;
        var problem = _recorder?.IsRecording == true
            ? RecordingBlocksRestore
            : _database.RestoreProblem(path);
        if (problem is not null)
        {
            NoteConfirmWindow.Tell(null, RestoreTitle, problem);
            return;
        }

        _restoring = true;
        string said;
        try
        {
            _itemsWindow.SaveDrafts();
            var stopped = await ExclusiveRestore.StopWritersAsync(RestoreStops(), ExclusiveRestore.StopLimit, LogError);
            if (!stopped)
            {
                said = ExclusiveRestore.StillBusy;
            }
            else
            {
                // The notes folder sync waits too, so it can't undo the restore with the files from before it.
                var now = DateTime.Now;
                var result = _noteSync is { } sync
                    ? await sync.WhileHeldAsync(() => System.Threading.Tasks.Task.FromResult(_database.RestoreBackup(path, now)))
                    : _database.RestoreBackup(path, now);
                if (result.Restored)
                {
                    // Drafts were saved above, into the copy taken before the restore. What the pages still hold is
                    // from before it, so it must not be written into the restored data on the way out.
                    _itemsWindow.DiscardDrafts();
                    said = $"Restored. How things were before is saved as {Path.GetFileName(result.SafetyCopy)} in the backups folder.{(result.Warning is { } warning ? $" {warning}" : "")}";
                }
                else
                {
                    said = result.Problem ?? "Nothing was changed.";
                }
            }
        }
        catch (Exception exception)
        {
            said = $"The restore didn't work, so nothing was changed. {PlainProblem.Report(exception)} Try again, or pick another backup.";
        }

        RestartWith(said);
    }

    /// <summary>Into a new dated folder, so an earlier export is never written over.</summary>
    private void ExportNotes()
    {
        using var dialog = new Forms.FolderBrowserDialog { Description = "Choose where to save your notes", UseDescriptionForTitle = true };
        if (FileDialogs.Shared.Show(dialog.ShowDialog, Forms.DialogResult.Cancel) != Forms.DialogResult.OK)
        {
            return;
        }

        try
        {
            _itemsWindow.SaveDrafts();
            var name = string.Create(CultureInfo.InvariantCulture, $"Waypoint notes {DateTime.Now:yyyy-MM-dd HHmm}");
            var destination = Path.Combine(dialog.SelectedPath, name);
            var count = _database.ExportNotes(destination);
            ShowToast("Notes exported", $"Saved {count} {(count == 1 ? "note" : "notes")} in {name}");
        }
        catch (Exception exception)
        {
            ShowToast("Export didn't work", $"{PlainProblem.Report(exception)} Try again, or pick another folder.");
        }
    }

    private void ImportCsv()
    {
        using var dialog = new Forms.OpenFileDialog { Filter = "CSV files (*.csv)|*.csv", Title = "Import card or bank CSV", Multiselect = true };
        if (FileDialogs.Shared.Show(dialog.ShowDialog, Forms.DialogResult.Cancel) != Forms.DialogResult.OK)
        {
            return;
        }

        ImportStatements(dialog.FileNames.Select(Waypoint.Core.Budget.StatementText.Read));
    }

    /// <summary>Read and saved in the background, so a long file doesn't hold up the window. Which card it's for, and which way round its dates are, is asked on the window.</summary>
    private async void ImportStatements(IEnumerable<Waypoint.Core.Budget.BankFile> statements) =>
        ShowImported(await System.Threading.Tasks.Task.Run(() => _worker.ImportStatementsReply(
            statements, file => Dispatcher.Invoke(() => AskWhichCard(file)), file => Dispatcher.Invoke(() => AskWhichOrder(file)), file => Dispatcher.Invoke(() => AskWhichMinus(file)))));

    /// <summary>Asked over Budget, which may not be open yet when the file came from the tray.</summary>
    private string? AskWhichCard(Waypoint.Core.Budget.CardFileUnclear file)
    {
        _itemsWindow.ShowPurchases();
        return CardFileForm.Ask(_itemsWindow, file, DateOnly.FromDateTime(DateTime.Now));
    }

    private Waypoint.Core.Budget.DateOrder? AskWhichOrder(Waypoint.Core.Budget.DateOrderUnclear file)
    {
        _itemsWindow.ShowPurchases();
        return DateOrderForm.Ask(_itemsWindow, file, DateOnly.FromDateTime(DateTime.Now));
    }

    private Waypoint.Core.Budget.MinusIs? AskWhichMinus(Waypoint.Core.Budget.MinusUnclear file)
    {
        _itemsWindow.ShowPurchases();
        return MinusForm.Ask(_itemsWindow, file, DateOnly.FromDateTime(DateTime.Now));
    }

    /// <summary>What an import said, then Purchases, when it added any, so they're seen where they went.</summary>
    private void ShowImported(string reply)
    {
        _itemsWindow.ShowReply(reply);
        if (reply.StartsWith("Added ", StringComparison.Ordinal))
        {
            _itemsWindow.ShowPurchases();
        }
    }
}
