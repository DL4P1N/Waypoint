using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Windows;
using System.Windows.Threading;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Schedule;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App;

/// <summary>
/// Sync with a phone, peer to peer (docs/design/sync-design.md 3 and 7.2, T3): starting it, the cards a phone's ring shows,
/// closing a card once a merged change answered it, the Discord question, and refreshing the pages after a merge.
/// </summary>
public partial class App
{
    /// <summary>How long after a merge the open cards are looked at, so a ring's own card is in place first.</summary>
    private static readonly TimeSpan AnsweredCheckDelay = TimeSpan.FromSeconds(1);

    private PcSync? _phoneSync;
    private PcPresence? _presence;
    private OpenReminderCards? _openCards;
    private DispatcherTimer? _answeredCheck;

    /// <summary>
    /// Sets sync up at startup. A trial run opens it to show the page, but never listens or advertises.
    /// </summary>
    private void StartPhoneSync(string dataDirectory)
    {
        _presence = new PcPresence(PcIdle) { ShowCards = requests => Dispatcher.BeginInvoke(() => Guarded(() => ShowRingCards(requests))) };
        _openCards = new OpenReminderCards(_database, _presence, () => _phoneSync?.IsOn == true, () => _phoneSync?.HasPhone == true);
        var advertiser = Trial.Listens ? (ISyncAdvertiser)new DnsServiceAdvertiser(LogText) : new SilentAdvertiser();
        _phoneSync = new PcSync(dataDirectory, _database, Trial.Listens, _presence, advertiser, action => Dispatcher.BeginInvoke(() => Guarded(action)), LogText)
        {
            SettingsCouldNotBeRead = _worker.SettingsCouldNotBeRead,
        };
        _phoneSync.Merged += OnSyncMerged;
        _phoneSync.Paired += OnPhonePaired;
        try
        {
            _phoneSync.OpenIfOn();
            _worker.PhonePaired = () => _phoneSync.HasPhone;
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException or InvalidOperationException
            or System.Net.Sockets.SocketException or System.Security.Cryptography.CryptographicException or Microsoft.Data.Sqlite.SqliteException)
        {
            // Waypoint still opens. Settings, Sync shows what it can, and errors.log has the detail.
            LogError(exception);
        }

        _itemsWindow.ConnectSync(_phoneSync);
    }

    /// <summary>Stops listening, for a restore or closing.</summary>
    private void StopPhoneSync()
    {
        _answeredCheck?.Stop();
        if (_phoneSync is { } sync)
        {
            _ = sync.StopAsync();
        }
    }

    /// <summary>The restore's stop for phone sync, which waits for a session still writing what a phone sent.</summary>
    private async System.Threading.Tasks.Task<bool> StopPhoneSyncForRestoreAsync()
    {
        _answeredCheck?.Stop();
        if (_phoneSync is { } sync)
        {
            await sync.HoldForRestoreAsync();
        }

        return true;
    }

    private void ReleasePhoneSync()
    {
        _presence?.Dispose();
        if (_phoneSync is { } sync)
        {
            _ = sync.DisposeAsync().AsTask();
        }
    }

    /// <summary>
    /// A merge from a phone changed rows here: the regular schedule, calendars and their corrections, and bedtime are
    /// taken up again if they came with it, the pages show the change, and the open cards are looked at once a ring's
    /// own card is in place.
    /// </summary>
    private void OnSyncMerged(SyncChangedEventArgs change)
    {
        if (change.Written.Any(row => row.StartsWith("regular_schedule/", StringComparison.Ordinal)))
        {
            _worker.ScheduleChanged();
            _itemsWindow.ClassesChanged();
        }

        if (change.Written.Any(row => row.StartsWith("calendars/", StringComparison.Ordinal) || row.StartsWith("calendar_type_rules/", StringComparison.Ordinal)))
        {
            _database.ReplanSyncedRules(change.Written);
            _worker.CalendarRulesArrived(_database.CalendarsTouchedBySync(change.Written));
        }

        if (change.Written.Any(row => row is "preferences/pref:bedtime_choices" or "preferences/pref:" + BedtimeSwitch.PreferenceKey) && _bedtimeSchedule is { } bedtime)
        {
            bedtime.Settings = _database.GetBedtime(_worker.FileBedtime);
        }

        RefreshStatus();
        if (_answeredCheck is null)
        {
            _answeredCheck = new DispatcherTimer { Interval = AnsweredCheckDelay };
            _answeredCheck.Tick += (_, _) =>
            {
                _answeredCheck.Stop();
                Guarded(() => _openCards?.CloseAnswered());
            };
        }

        _answeredCheck.Stop();
        _answeredCheck.Start();
    }

    /// <summary>
    /// A phone's ring while someone is here: each reminder shows now, unless its card is already up. A reminder the
    /// phone already settled shows as a card for its item, and a dose's is for the day the phone's reminder was for.
    /// One with nothing left to answer here, such as a dose already taken for that day, shows no card, and the phone's
    /// check hears it was answered. One whose item isn't here yet can't show, so the check hears it isn't showing and
    /// the phone rings.
    /// </summary>
    private void ShowRingCards(IReadOnlyList<RingRequest> requests)
    {
        foreach (var request in requests)
        {
            if (_openCards?.ForRing(request) is not { } due)
            {
                continue;
            }

            if (due.Id == 0)
            {
                ShowReminderCard(due, () => { });
            }
            else if (!_worker.ShowNow(due) && _openCards?.IsUp(due) != true)
            {
                // On its way to Discord. That card answers it, and the phone keeps checking.
                _presence?.CardShown(new RingReminder(request.Item, request.At));
            }
        }
    }

    /// <summary>With a phone paired, a card makes its sound only while someone is at this PC. Otherwise the phone rings.</summary>
    private bool CardMakesSound => _openCards?.SoundAllowed != false;

    private void TrackCard(ReminderWindow window, DueReminder reminder) => _openCards?.Track(window, reminder);

    /// <summary>
    /// The first phone paired on a PC that sends reminders to Discord: asks once whether they still should go there.
    /// It can be changed later in Settings, Sync.
    /// </summary>
    private void OnPhonePaired(SyncMember phone)
    {
        if (_worker.DiscordSettings is null || _database.GetPreference(WaypointWorker.PhoneOnlyPreference) is not null)
        {
            return;
        }

        var owner = Windows.OfType<PairPhoneWindow>().FirstOrDefault(window => window.IsVisible) ?? (Window)_itemsWindow;
        var phoneOnly = NoteConfirmWindow.Ask(owner, "Reminders", SyncWords.DiscordQuestion, "You can change this later in Settings, then Sync.", SyncWords.PhoneOnly, SyncWords.KeepDiscord);
        _database.SetPreference(WaypointWorker.PhoneOnlyPreference, phoneOnly ? "1" : "0");
        _itemsWindow.SettingsPage.Refresh();
    }
}
