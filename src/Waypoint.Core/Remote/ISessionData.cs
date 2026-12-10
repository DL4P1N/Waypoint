using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Remote;

/// <summary>
/// The cards above Ask: the session that's going, pay dates waiting for a yes, and tonight's checklist. Most of the
/// session card's buttons are typed words, so they go wherever typing goes. The rest call here, through the same
/// methods the assistant's ops use, so a button never needs Claude.
/// </summary>
public interface ISessionData
{
    ActivationSession? GetActiveSession(DateTime now);

    OpReply PauseSession(DateTime until, DateTime now);

    /// <summary>The session that was put off, if any, so To do can offer to pick it back up.</summary>
    ActivationSession? GetPausedSession();

    OpReply ResumeSession();

    /// <summary>Ends the session that's going, or the paused one, without marking anything done.</summary>
    OpReply CancelSession(DateTime now);

    /// <summary>Checks or unchecks a step on tonight's checklist, and says what's left.</summary>
    OpReply MarkRoutineStep(string step, bool done, DateTime now);

    /// <summary>Brings tonight's bedtime reminder back later, the same as Not now on its card.</summary>
    OpReply SnoozeBedtime(DateTime now);

    /// <summary>No more bedtime reminders tonight.</summary>
    OpReply SkipBedtime(DateTime now);

    /// <summary>What the pay card asks, or null when nothing is waiting for a yes.</summary>
    string? DescribePayProposal(DateTime now);

    BedtimeStatus? GetTonight(DateTime now);

    /// <summary>
    /// The one item held from earlier for "after this", taken so it shows only once. Null when there's none, since
    /// it's only ever a reminder riding on something already showing.
    /// </summary>
    StoredItem? TakeAfterThis(DateTime now);
}

/// <summary>Today's behavior: every call goes to the database on this PC.</summary>
public sealed class LocalSessionData(WaypointDatabase database, BedtimeSchedule? bedtime = null) : ISessionData
{
    public ActivationSession? GetActiveSession(DateTime now) => database.GetActiveSession(now);

    public OpReply PauseSession(DateTime until, DateTime now) => database.PauseSession(null, until, now);

    public ActivationSession? GetPausedSession() => database.GetPausedSession();

    public OpReply ResumeSession() => database.ResumeSession();

    public OpReply CancelSession(DateTime now) => database.CancelSession(now);

    public OpReply MarkRoutineStep(string step, bool done, DateTime now) => BedtimeRoutine.Mark(database, bedtime, step, done, now);

    public OpReply SnoozeBedtime(DateTime now) => BedtimeRoutine.Snooze(database, bedtime, now);

    public OpReply SkipBedtime(DateTime now) => BedtimeRoutine.Dismiss(database, bedtime, now);

    public string? DescribePayProposal(DateTime now) => ReadPayProposal(database, now);

    public BedtimeStatus? GetTonight(DateTime now) => bedtime is null ? null : BedtimeRoutine.GetStatus(database, bedtime, now);

    public StoredItem? TakeAfterThis(DateTime now) => database.TakeAfterThis(now);

    public static string? ReadPayProposal(WaypointDatabase database, DateTime now) =>
        database.GetPayProposal(now) is { } proposal ? database.DescribeProposal(proposal, now) : null;
}
