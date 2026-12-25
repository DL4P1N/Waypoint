using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Sync;

/// <summary>
/// Bedtime has a base in settings.json with the Settings page's choices laid over it in preferences
/// (docs/design/sync-design.md 1.8). Only preferences sync, so when sync is turned on the PC writes the bedtime in use into
/// them, and the phone gets it even if it was only ever in the file. Classes need no copy: they're in the regular
/// schedule table, which syncs itself.
/// </summary>
public static class SyncSettingsCopy
{
    /// <summary>Set when sync was turned on while settings.json couldn't be read, so the copy is still to come. Never synced.</summary>
    private const string WaitingKey = "sync_bedtime_copy_waiting";

    /// <summary>Puts the copy off until a start that can read settings.json, so defaults are never stored as its values.</summary>
    public static void Wait(WaypointDatabase database) => database.SetPreference(WaitingKey, "1");

    /// <summary>Makes a copy put off by <see cref="Wait"/>, once settings.json can be read again.</summary>
    public static void CopyIfWaiting(WaypointDatabase database, BedtimeSettings fileBedtime)
    {
        if (database.GetPreference(WaitingKey) == "1")
        {
            Copy(database, fileBedtime);
            database.SetPreference(WaitingKey, "");
        }
    }

    /// <summary>
    /// At each start with sync on: a settings.json with every bedtime reminder's minutes set to nothing means off, which
    /// the phones can't read, so it's written as the Bedtime reminders switch. A switch already picked is left as it is.
    /// When the minutes are back in the file, an off written here that way is taken back, so bedtime is on again here
    /// and on the phones. An off the user picked, in Settings or on a phone, is a later write and stays.
    /// </summary>
    public static void CopyRemindersOff(WaypointDatabase database, BedtimeSettings fileBedtime)
    {
        if (database.BedtimeRemindersOffForFile() && BedtimeSwitch.Apply(null, database.GetBedtimeChoices(), fileBedtime).Reminders)
        {
            database.ClearBedtimeRemindersOffForFile();
        }

        if (database.SyncIsOn)
        {
            WriteRemindersOff(database, fileBedtime);
        }
    }

    private static bool WriteRemindersOff(WaypointDatabase database, BedtimeSettings fileBedtime)
    {
        if (database.GetBedtimeReminders() is not null || database.GetBedtime(fileBedtime).Reminders)
        {
            return false;
        }

        database.SetBedtimeRemindersOffForFile();
        return true;
    }

    /// <summary>
    /// Fills every bedtime value the page left to the file. What the page already saved is kept as it is. Returns
    /// whether anything was written.
    /// </summary>
    public static bool Copy(WaypointDatabase database, BedtimeSettings fileBedtime)
    {
        var wrote = WriteRemindersOff(database, fileBedtime);
        var saved = database.GetBedtimeChoices();
        var file = saved.ApplyTo(fileBedtime);

        // Steps with no minutes because everything is off weren't turned off themselves, so they come back with the rest.
        var off = BedtimeSwitch.NothingSet(fileBedtime);
        var whole = new BedtimeChoices(
            saved.SleepHours ?? file.SleepHours,
            saved.ReadyMinutes ?? file.ReadyMinutes,
            saved.LatestBedtime ?? (file.LatestBedtime is { } latest ? BedtimeChoices.FormatTime(latest) : null),
            saved.EveningStep ?? (off ? null : file.EveningStepMinutes is not null),
            saved.WindDownStep ?? (off ? null : file.WindDownStepMinutes is not null),
            saved.RoutineSteps ?? file.RoutineSteps ?? [],
            saved.QuietAfterWrapUp ?? file.QuietAfterWrapUp,
            saved.LateCheckIns ?? file.LateCheckIns,
            saved.EveningStepName ?? file.EveningStepName,
            saved.WindDownStepName ?? file.WindDownStepName);

        // Values the page wouldn't take stay in the file, rather than stopping sync from being turned on.
        if (whole.Serialize() != saved.Serialize() && whole.Problem() is null)
        {
            wrote |= database.SetBedtimeChoices(whole) is null;
        }

        return wrote;
    }
}
