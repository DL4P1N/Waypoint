using System.Text.Json;
using Waypoint.Core.Background;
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

    /// <summary>A made up task whose reminder has already come back once, sent to Discord with no Not now.</summary>
    private async Task<(StoredItem Call, string Card, WaypointWorker Worker)> CardThatCameBack()
    {
        var (call, _) = DueReminderFor("Made up dentist call");
        using (var connection = _database.Open())
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"UPDATE reminders SET follow_up = 1 WHERE id = (SELECT max(id) FROM reminders WHERE item_id = {call.Id})";
            command.ExecuteNonQuery();
        }

        var worker = Worker(toDo: null, lists: null);
        worker.CheckAlerts();
        await Until(() => Rows("sent_reminders") == 1);
        var card = Assert.Single(CardsAbout("Made up dentist call"));
        Assert.DoesNotContain("\"waypoint:snooze\"", card.Body);
        return (call, card.Id, worker);
    }

    [Fact]
    public async Task A_snooze_reaction_on_a_card_that_already_came_back_says_so_and_doesnt_bring_it_back_again()
    {
        var (call, card, worker) = await CardThatCameBack();

        await worker.Discord!.HandleEventAsync("MESSAGE_REACTION_ADD", JsonDocument.Parse(
            $$$"""{"user_id":"owner","channel_id":"alerts","message_id":"{{{card}}}","emoji":{"name":"⏰"}}""").RootElement);

        await _discord.Made(patch => patch.Method == HttpMethod.Patch && patch.Url.EndsWith($"/channels/alerts/messages/{card}")
            && patch.Body.Contains("already came back once"));
        Assert.DoesNotContain(_database.GetDueReminders(_now.AddMinutes(30)), due => due.Item.Id == call.Id && due.IsFollowUp);
        Assert.Contains(_database.GetOpenItems(), item => item.Id == call.Id);
    }

    [Fact]
    public async Task Typed_snooze_on_a_card_that_already_came_back_answers_plainly()
    {
        var (call, _, _) = await CardThatCameBack();

        // A typed answer with no card in mind is about the newest one.
        Assert.Equal("Made up dentist call already came back once, so it won't again. It's still on your list.",
            _database.ApplyAlertAction(new AlertAction(null, AlertActionKind.Snooze), _now, TransitionAssist.FollowUpMinutes));

        Assert.DoesNotContain(_database.GetDueReminders(_now.AddMinutes(30)), due => due.Item.Id == call.Id && due.IsFollowUp);
        Assert.Contains(_database.GetOpenItems(), item => item.Id == call.Id);
    }

    [Fact]
    public async Task Snooze_with_minutes_still_moves_a_card_that_already_came_back()
    {
        var (call, _, worker) = await CardThatCameBack();

        var reply = worker.OnDiscordCommand(new SlashCommand("snooze", Options(("minutes", "30"))));

        Assert.Contains("Made up dentist call", reply.Card.Title);
        Assert.Contains(_database.GetDueReminders(_now.AddMinutes(30)), due => due.Item.Id == call.Id);
    }
}
