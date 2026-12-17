using System;
using System.Threading.Tasks;
using Waypoint.Core.Calendar;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;

namespace Waypoint.App;

/// <summary>
/// What the undo bar says after "What is this?", Hide this series or a pick under Check these
/// (docs/design/general-calendar-plan.md 3.4): Undo, and Also for N like it when other series in the calendar share the title.
/// To do, the Week grid and Settings all show it the same way.
/// </summary>
internal static class SeriesCorrections
{
    /// <param name="type">The type picked, or null for Hide this series.</param>
    /// <param name="run">Runs a change through the page's work, and says whether it went through.</param>
    /// <param name="changed">Shows the page again once a change is made.</param>
    public static void Show(UndoBar bar, ISettingsData settings, TypeCorrection correction, EventType? type, Func<Action, Task<bool>> run, Action changed)
    {
        bar.Show(
            type is { } picked ? CorrectionWords.Corrected(correction.Title, picked) : CorrectionWords.Hid(correction.Title),
            async () =>
            {
                if (await run(() => settings.UndoCorrection(correction)))
                {
                    changed();
                }
            },
            second: correction.LikeIt > 0 ? CorrectionWords.AlsoFor(correction.LikeIt) : null,
            secondRun: async () =>
            {
                TypeCorrection? more = null;
                if (!await run(() => more = settings.CorrectLikeIt(correction)) || more is null)
                {
                    return;
                }

                bar.Show(CorrectionWords.LikeIt(correction.LikeIt, type), async () =>
                {
                    if (await run(() => settings.UndoCorrection(more)))
                    {
                        changed();
                    }
                });
                changed();
            });
    }
}
