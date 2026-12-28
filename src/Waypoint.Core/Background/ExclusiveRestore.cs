using System.Diagnostics;

namespace Waypoint.Core.Background;

/// <summary>
/// A restore replaces the database under everything else, so whatever writes to it is stopped first. Otherwise work
/// started against the old data could finish against the restored copy. Waypoint always starts again afterwards,
/// since what was stopped isn't started again here.
/// </summary>
public static class ExclusiveRestore
{
    /// <summary>How long the stops may take between them before the restore is given up.</summary>
    public static readonly TimeSpan StopLimit = TimeSpan.FromSeconds(30);

    /// <summary>Said when something was still writing when the time ran out.</summary>
    public const string StillBusy = "Waypoint was still finishing other work, so nothing was changed. Try the restore again once Waypoint has started again.";

    /// <summary>
    /// Said under the question before a restore, only while a phone is paired: the restore puts the backup back on
    /// every device (docs/design/sync-design.md 2.9) and takes nothing off them, so what was added since is gone
    /// here only until a phone sends it back. The phones say the same before their own restore
    /// (BackupWords.OTHER_DEVICES).
    /// </summary>
    public const string OtherDevices = "Changes made since the backup are undone on your other devices too. Anything added since then comes back from them at the next sync.";

    /// <summary>What's said under the question before a restore. <paramref name="paired"/> is whether a phone is paired.</summary>
    public static string Detail(bool paired) =>
        (paired ? OtherDevices + " " : "")
        + "A copy of how things are right now is saved in the backups folder first, so you can switch back. Waypoint starts again once it's done.";

    /// <summary>
    /// Runs each stop in order, each given what's left of <paramref name="limit"/>. True only once all of them say
    /// they stopped. A stop that says it didn't, throws, or runs past the time left ends it there with false, so the
    /// database is never replaced while something may still be writing.
    /// </summary>
    /// <remarks>Each stop starts on the caller's thread, so a stop that has to run on the window thread can.</remarks>
    public static async Task<bool> StopWritersAsync(IEnumerable<Func<TimeSpan, Task<bool>>> stops, TimeSpan limit, Action<Exception>? failed = null)
    {
        var waited = Stopwatch.StartNew();
        foreach (var stop in stops)
        {
            var left = limit - waited.Elapsed;
            if (left <= TimeSpan.Zero)
            {
                return false;
            }

            try
            {
                var stopping = stop(left);
                if (await Task.WhenAny(stopping, Task.Delay(left)) != stopping || !await stopping)
                {
                    return false;
                }
            }
            catch (Exception exception)
            {
                failed?.Invoke(exception);
                return false;
            }
        }

        return true;
    }
}
