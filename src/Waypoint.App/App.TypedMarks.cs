using System;
using System.Threading.Tasks;
using Waypoint.Core.Data;

namespace Waypoint.App;

/// <summary>Saying once in Ask what the repair of notes' typed headings, lists, and quotes changed.</summary>
public partial class App
{
    /// <summary>
    /// Says in Ask, once, what the repair changed. It's taken and cleared in one step, so it's never said twice.
    /// Nothing is said when nothing was repaired.
    /// </summary>
    private void SayTypedMarksRepair()
    {
        _ = Task.Run(() =>
        {
            var message = WaypointDatabase.TakeTypedMarksMessage(_database.TakePreference);
            if (message is not null)
            {
                Dispatcher.BeginInvoke(() => _itemsWindow.ShowReply(message));
            }
        });
    }
}
