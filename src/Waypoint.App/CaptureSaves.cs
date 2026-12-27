using System;
using System.Threading;
using System.Threading.Tasks;

namespace Waypoint.App;

/// <summary>
/// Saves what was typed into an Ask box off the window's own thread, since a write can wait half a minute on a database
/// another program is holding. One at a time, in the order typed. Called from the window's thread only.
/// </summary>
internal sealed class CaptureSaves(Action<Exception> logError)
{
    /// <summary>Ends once nothing typed is still waiting to be saved. It doesn't fail when a save did.</summary>
    public Task Pending { get; private set; } = Task.CompletedTask;

    /// <summary>False when it couldn't be saved, so the words can go back to the box they came from.</summary>
    public async Task<bool> Save(Action save)
    {
        var saving = Pending.ContinueWith(_ => save(), CancellationToken.None, TaskContinuationOptions.None, TaskScheduler.Default);
        Pending = saving.ContinueWith(_ => { }, TaskScheduler.Default);
        try
        {
            await saving;
            return true;
        }
        catch (Exception exception)
        {
            logError(exception);
            return false;
        }
    }
}
