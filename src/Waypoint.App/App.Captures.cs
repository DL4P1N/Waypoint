using System;
using System.IO;
using System.Linq;
using System.Text.Json;
using System.Threading;
using System.Windows;
using System.Windows.Threading;
using Waypoint.Core;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Discord;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;
using Forms = System.Windows.Forms;

namespace Waypoint.App;

/// <summary>What's typed, dropped, and replied: showing a capture's outcome, toasts, dropped files, and submitting a capture.</summary>
public partial class App
{
    /// <summary>Replies where the capture was typed, so the same reply never shows up in both places.</summary>
    private void ShowOutcome(CaptureOutcome outcome)
    {
        var reply = string.Join("\n", new[] { ItemGroups.OutcomeSummary(outcome), outcome.Answer }.Where(text => !string.IsNullOrWhiteSpace(text)));

        if (outcome.Origin == CaptureOrigin.Discord)
        {
            _worker.ReplyInDiscord(outcome, reply);
            return;
        }

        var made = outcome.CaptureId is { } capture ? _database.GetItemsFromCapture(capture) : [];
        _itemsWindow.ShowReply(reply, made, outcome.Moved, outcome.Undo is { } undo ? () => _captures.Undo(undo) : null);
        if (_itemsWindow.IsVisible)
        {
            return;
        }

        // The buttons live on the session card, so a new session opens the window.
        if (outcome.Activation is not null)
        {
            _itemsWindow.ShowList();
            return;
        }

        // App prompts don't reply in Discord, so an answer opens the window instead of a toast.
        if (_worker.Discord is null)
        {
            ShowToast("Waypoint", reply);
        }
        else if (!string.IsNullOrWhiteSpace(outcome.Answer) || outcome.Changes.Any(change => change.Applied && change.Change.Action == ChangeAction.BreakDown))
        {
            _itemsWindow.ShowList();
        }
    }

    /// <summary>The worker's fallbacks shown on this PC: a tray toast, a reminder card, and the status refresh.</summary>
    private sealed class WindowHost(App app, PostedWork posted) : IWorkerHost
    {
        public void ShowNotice(string title, string text) => OnUiThread(() => app.ShowToast(title, text));

        public void ShowBackupProblem(string text) => OnUiThread(() =>
        {
            app._itemsWindow.ShowNotice(text);
            app.ShowToast("Backup didn't work", text);
        });

        public void ShowReminder(DueReminder reminder, Action closed) => OnUiThread(() =>
        {
            // A dose's day still to ask about here has no reminder of its own (id 0). When a phone's ring already put
            // that day's card up, it isn't shown a second time.
            if (reminder is { Id: 0, DoseDay: { } day } && app._openCards?.IsUpFor(reminder.Item.Id, day) == true)
            {
                closed();
                return;
            }

            app.ShowReminderCard(reminder, closed);
        });

        public void ShowLateNight(LateNightPrompt prompt) => OnUiThread(() => app.ShowLateNightCard(prompt));

        public void ShowWeeklyReset(string text) => OnUiThread(() => app._itemsWindow.ShowReply(text));

        public void Changed() => OnUiThread(app.RefreshStatus);

        public void Post(Action action) => posted.Post(action);

        private void OnUiThread(Action action)
        {
            if (app.Dispatcher.CheckAccess())
            {
                action();
            }
            else
            {
                app.Dispatcher.BeginInvoke(action);
            }
        }
    }

    /// <summary>A tray balloon. Clicking it opens Home, or To do when it's <paramref name="aboutToDo"/>.</summary>
    private void ShowToast(string title, string text, bool aboutToDo = false)
    {
        _balloonAboutToDo = aboutToDo;
        _tray?.ShowBalloonTip(10000, title, text.Length > MaxBalloonTextLength ? text[..MaxBalloonTextLength] : text, Forms.ToolTipIcon.None);
    }

    /// <summary>Files are only ever read, one at a time in the background. A bank export goes to the import.</summary>
    private void OnFilesDropped(string[] paths)
    {
        // Recordings become notes, so they go to the Notes page. Everything else is read here as before.
        var recordings = paths.Where(Waypoint.Core.Transcription.TranscriptionQueue.IsAudioFile).ToList();
        if (recordings.Count > 0)
        {
            _itemsWindow.ShowNotes();
            _itemsWindow.NotesPage.ImportAudio(recordings);
            paths = paths.Except(recordings).ToArray();
            if (paths.Length == 0)
            {
                return;
            }
        }

        _itemsWindow.ShowList();
        foreach (var path in paths)
        {
            _itemsWindow.ShowPrompt(Path.GetFileName(path.TrimEnd('\\', '/')));
            _ = ReadDroppedAsync(path);
        }
    }

    private async System.Threading.Tasks.Task ReadDroppedAsync(string path)
    {
        var statement = await System.Threading.Tasks.Task.Run(() => WaypointWorker.ReadStatement(path));
        if (statement is not null)
        {
            ImportStatements([statement]);
            return;
        }

        var file = await System.Threading.Tasks.Task.Run(() => ImageText.ReadFile(path));
        if (file.Problem is { } problem)
        {
            _itemsWindow.ShowReply(problem);
            return;
        }

        if (!await _captureSaves.Save(() => _captures.CaptureFile(file)))
        {
            _itemsWindow.ShowReply("That file didn't save. Drop it here again to retry.");
            return;
        }

        SortPending();
    }

    /// <summary>Break down on a row. It's about that item whatever its title says, so the title isn't sent as a request.</summary>
    private void OnBreakDown(StoredItem item)
    {
        _itemsWindow.ShowPrompt($"break down {item.Title}");
        _captures.BreakDown(item);
        SortPending();
    }

    /// <summary>
    /// Sorts what's waiting in the background, since what the sorter is shown is read from everything kept, and that
    /// would hold up the window before the message just typed even shows. What comes of it is put back on the window.
    /// </summary>
    private void SortPending() => _ = System.Threading.Tasks.Task.Run(() => _captures.ProcessPendingAsync());

    private readonly CaptureSaves _captureSaves = new(LogError);

    /// <summary>What was typed into an Ask box. Words that can't be saved go back to the box they came from.</summary>
    private async void Submit(string text, Action<string> giveBack)
    {
        if (!await OnCaptureSubmitted(text))
        {
            giveBack(text);
        }
    }

    /// <summary>False when the words couldn't be saved.</summary>
    private async System.Threading.Tasks.Task<bool> OnCaptureSubmitted(string text)
    {
        // Without AI, "break down Paper #2" opens the same box as the row's Break down, rather than a reply saying to.
        if (!_worker.Ai.Allows(Waypoint.Core.Ai.AiFeature.Sessions) && _itemsWindow.AddStepsFor(text))
        {
            return true;
        }

        if (!string.IsNullOrWhiteSpace(text))
        {
            _itemsWindow.ShowPrompt(text);
        }

        var typedAt = DateTimeOffset.Now;
        if (!await _captureSaves.Save(() => _captures.Capture(text, typedAt)))
        {
            return false;
        }

        SortPending();
        return true;
    }
}
