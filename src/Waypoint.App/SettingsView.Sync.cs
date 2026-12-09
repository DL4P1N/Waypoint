using System;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using Waypoint.Core;
using Waypoint.Core.Background;
using Waypoint.Core.Schedule;

namespace Waypoint.App;

/// <summary>
/// Settings, Sync (docs/sync-design.md 6.4): pairing a phone, this PC's name for it, each paired phone with when it
/// last synced and Remove, whether reminders still go to Discord, and Start over. Only on a PC that keeps its own
/// data: in server mode it says sync isn't available.
/// </summary>
public partial class SettingsView
{
    private PcSync? _sync;
    private bool _syncOnServer;
    private Func<ClassSchedule> _classesInUse = ClassSchedule.Empty;
    private bool _syncNameEdited;

    /// <summary>A phone's row: its name and when it last synced, a note when something needs saying, and Remove.</summary>
    public sealed record SyncPhoneRow(string Id, string Name, string Label, string? Note)
    {
        public string RemoveLabel => $"Remove {Name}";

        public Visibility NoteShown => Note is null ? Visibility.Collapsed : Visibility.Visible;
    }

    /// <summary>Opens the Pair a phone window. Tests replace it so nothing waits on a dialog.</summary>
    internal Action<PairPhoneWindow> ShowPairWindow { get; set; } = window => window.ShowDialog();

    /// <summary>Looks at Windows Firewall for the pairing window's help. Tests use a fake.</summary>
    internal IFirewallCheck SyncFirewall { get; set; } = WindowsFirewallCheck.ForThisApp();

    /// <summary>Asks before a phone is removed. Tests replace it.</summary>
    internal Func<string, bool> ConfirmSyncRemove { get; set; } = name => NoteConfirmWindow.Ask(
        Application.Current?.MainWindow, SyncWords.RemoveQuestion(name), SyncWords.RemoveQuestion(name), SyncWords.RemoveDetail, "Remove", "Cancel");

    /// <summary>Asks before Start over. Tests replace it.</summary>
    internal Func<bool> ConfirmSyncStartOver { get; set; } = () => NoteConfirmWindow.Ask(
        Application.Current?.MainWindow, "Start over", SyncWords.StartOverQuestion, SyncWords.StartOverDetail, "Start over", "Cancel");

    /// <summary>
    /// The page shows sync from this, or says it isn't available in server mode. <paramref name="classesInUse"/> gives
    /// the running classes, which are written into preferences when sync is turned on, with the file's bedtime.
    /// </summary>
    internal void ConnectSync(PcSync? sync, bool onServer, Func<ClassSchedule> classesInUse)
    {
        _sync = sync;
        _syncOnServer = onServer;
        _classesInUse = classesInUse;
        if (sync is not null)
        {
            sync.Changed += ShowSync;
            sync.Paired += _ => ShowSync();
        }

        ShowSync();
    }

    /// <summary>What sync says now, without touching a name being typed.</summary>
    private void ShowSync()
    {
        if (_sync is not { } sync || _syncOnServer)
        {
            SyncState.Text = SyncWords.ServerMode;
            SyncPhones.ItemsSource = null;
            SyncControls.Visibility = Visibility.Collapsed;
            return;
        }

        SyncControls.Visibility = Visibility.Visible;
        var phones = sync.Phones;
        var now = DateTime.Now;
        SyncState.Text = !sync.IsOn ? SyncWords.Off
            : sync.StartedOverOnOpen && phones.Count == 0 ? SyncWords.StartedOverOnOpen
            : SyncWords.Paired(phones.Select(phone => phone.Name).ToList());
        if (!sync.Listens)
        {
            SyncState.Text += $"\n\n{SyncWords.Trial}";
        }

        SyncPhones.ItemsSource = phones.Select(phone =>
        {
            var seen = sync.SeenOf(phone.Id);
            return new SyncPhoneRow(phone.Id, phone.Name, SyncWords.Row(phone.Name, seen.At, now), SyncWords.Note(phone.Name, seen));
        }).ToList();
        if (!_syncNameEdited)
        {
            SyncName.Text = sync.Name;
        }

        SyncPair.Content = phones.Count == 0 ? "Pair a phone" : "Pair another phone";
        SyncDiscord.Visibility = phones.Count > 0 && _settings is { OnServer: false } settings && settings.GetDiscord().HasToken ? Visibility.Visible : Visibility.Collapsed;
        SyncDiscord.IsChecked = _database?.GetPreference(WaypointWorker.PhoneOnlyPreference) != "1";
        SyncStartOverRow.Visibility = sync.IsOn ? Visibility.Visible : Visibility.Collapsed;
    }

    private void ShowSyncNote(string? text)
    {
        SyncNote.Text = text ?? "";
        SyncNote.Visibility = text is null ? Visibility.Collapsed : Visibility.Visible;
    }

    /// <summary>
    /// Pair a phone. The first time, sync is turned on first, off the window's thread since giving every row its uid
    /// can take a few seconds on a big database.
    /// </summary>
    private async void OnPairPhoneClicked(object sender, RoutedEventArgs e)
    {
        if (_sync is not { } sync)
        {
            return;
        }

        if (!sync.IsOn)
        {
            SyncPair.IsEnabled = false;
            ShowSyncNote(SyncWords.GettingReady);
            var name = PcSync.CleanName(SyncName.Text) ?? PcSync.DefaultName;
            var classes = _classesInUse();
            var bedtime = _fileBedtime;
            try
            {
                await Task.Run(() => sync.TurnOn(name, classes, bedtime));
            }
            catch (Exception exception) when (exception is InvalidOperationException or System.IO.IOException or UnauthorizedAccessException
                or Microsoft.Data.Sqlite.SqliteException or System.Security.Cryptography.CryptographicException)
            {
                PlainProblem.Log?.Invoke(exception);
                ShowSyncNote($"Sync couldn't be turned on. {PlainProblem.Report(exception)}");
                SyncPair.IsEnabled = true;
                return;
            }
            finally
            {
                SyncPair.IsEnabled = true;
            }

            _syncNameEdited = false;
            ShowSyncNote(null);
            ShowSync();
        }

        PairPhoneWindow window;
        try
        {
            window = new PairPhoneWindow(Window.GetWindow(this), sync, SyncFirewall);
        }
        catch (System.Net.Sockets.SocketException problem)
        {
            ShowSyncNote($"Couldn't start listening for your phone. {problem.Message}");
            return;
        }

        ShowPairWindow(window);
        ShowSync();
    }

    private void OnSyncNameSaved(object sender, RoutedEventArgs e)
    {
        if (_sync is not { } sync)
        {
            return;
        }

        if (!sync.IsOn)
        {
            // Kept in the box until sync is turned on, which takes it then.
            _syncNameEdited = true;
            ShowSyncNote(PcSync.CleanName(SyncName.Text) is null ? "Give this PC a name, like Desk PC." : "Saved. Your phone sees it when you pair.");
            return;
        }

        var problem = sync.Rename(SyncName.Text);
        _syncNameEdited = problem is not null;
        ShowSyncNote(problem ?? "Saved. Your phone sees the new name at its next sync.");
    }

    private async void OnSyncPhoneRemoved(object sender, RoutedEventArgs e)
    {
        if (_sync is not { } sync || (sender as FrameworkElement)?.DataContext is not SyncPhoneRow row || !ConfirmSyncRemove(row.Name))
        {
            return;
        }

        await sync.RemoveAsync(row.Id);
        ShowSyncNote($"Removed {row.Name}. It doesn't sync with this PC any more.");
        ShowSync();
    }

    private async void OnSyncStartOverClicked(object sender, RoutedEventArgs e)
    {
        if (_sync is not { IsOn: true } sync || !ConfirmSyncStartOver())
        {
            return;
        }

        await sync.StartOverAsync();
        ShowSyncNote("Started over. Pair each phone again to sync with it.");
        ShowSync();
    }

    private void OnSyncDiscordClicked(object sender, RoutedEventArgs e)
    {
        var also = SyncDiscord.IsChecked == true;
        _database?.SetPreference(WaypointWorker.PhoneOnlyPreference, also ? "0" : "1");
        ShowSyncNote(also ? "Reminders go to Discord too." : "Reminders show on this PC and your phone, not Discord.");
    }
}
