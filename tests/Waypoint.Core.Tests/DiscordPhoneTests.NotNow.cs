using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;

namespace Waypoint.Core.Tests;

/// <summary>Not now on a plain reminder's Discord card: back once, ten minutes later, the same as on the PC.</summary>
public sealed partial class DiscordPhoneTests
{
    [Fact]
    public void Not_now_pressed_on_a_plain_reminder_brings_it_back_once_ten_minutes_later()
    {
        var call = _database.AddByHand(new HandAddedItem(ItemKind.Reminder, "Call the dentist", Today), _now).Item!;
        var worker = Worker(toDo: null, lists: null);
        _database.TrackSentReminder("m-call", call.Id);

        Assert.Equal("Back in 10 minutes: Call the dentist", worker.OnButtonPressed("m-call", AlertActionKind.Snooze));

        Assert.DoesNotContain(_database.GetDueReminders(_now.AddMinutes(9)), due => due.Item.Id == call.Id && due.IsFollowUp);
        Assert.Contains(_database.GetDueReminders(_now.AddMinutes(10)), due => due.Item.Id == call.Id && due.IsFollowUp);
    }
}
