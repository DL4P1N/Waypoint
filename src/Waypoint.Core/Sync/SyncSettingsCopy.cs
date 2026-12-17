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
    /// <summary>
    /// Fills every bedtime value the page left to the file. What the page already saved is kept as it is. Returns
    /// whether anything was written.
    /// </summary>
    public static bool Copy(WaypointDatabase database, BedtimeSettings fileBedtime)
    {
        var wrote = false;
        var saved = database.GetBedtimeChoices();
        var file = saved.ApplyTo(fileBedtime);
        var whole = new BedtimeChoices(
            saved.SleepHours ?? file.SleepHours,
            saved.ReadyMinutes ?? file.ReadyMinutes,
            saved.LatestBedtime ?? (file.LatestBedtime is { } latest ? BedtimeChoices.FormatTime(latest) : null),
            saved.EveningStep ?? file.EveningStepMinutes is not null,
            saved.WindDownStep ?? file.WindDownStepMinutes is not null,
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
