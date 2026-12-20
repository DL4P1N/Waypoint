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

    /// <summary>A made up reminder set to keep reminding every half hour, whose first card has just gone out to Discord.</summary>
    private async Task<(StoredItem Water, string Card, WaypointWorker Worker)> CardThatKeepsReminding()
    {
        _database.SetPreference("last_briefing", Today.ToString("O", System.Globalization.CultureInfo.InvariantCulture));
        _database.CompleteCapture(_database.AddCapture("Made up water break"),
            [new SortedItem(ItemKind.Reminder, "Made up water break", Today, null, Reminders: [new PlannedReminder(_now.AddMinutes(-1), null)], RepeatMinutes: 30)]);
        var water = _database.GetOpenItems().Single(item => item.Title == "Made up water break");

        // Only the one reminder, whatever else a plain one is given.
        using (var connection = _database.Open())
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"DELETE FROM reminders WHERE item_id = {water.Id} AND id <> (SELECT min(id) FROM reminders WHERE item_id = {water.Id})";
            command.ExecuteNonQuery();
        }

        var worker = Worker(toDo: null, lists: null);
        worker.CheckAlerts();
        await Until(() => Rows("sent_reminders") == 1);
        var card = Assert.Single(CardsAbout("Made up water break"));
        Assert.Contains("\"waypoint:snooze\"", card.Body);
        Assert.Equal([_now.AddMinutes(30)], RemindersOf(water));
        return (water, card.Id, worker);
    }

    private List<DateTime> RemindersOf(StoredItem item)
    {
        using var connection = _database.Open();
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT remind_at FROM reminders WHERE item_id = {item.Id} ORDER BY remind_at";
        using var reader = command.ExecuteReader();
        var times = new List<DateTime>();
        while (reader.Read())
        {
            times.Add(DateTime.Parse(reader.GetString(0), System.Globalization.CultureInfo.InvariantCulture));
        }

        return times;
    }

    private static string At(DateTime time) => time.ToString("h:mm tt", System.Globalization.CultureInfo.InvariantCulture);

    [Fact]
    public async Task Not_now_on_a_reminder_that_keeps_reminding_adds_nothing_and_says_when_it_next_comes()
    {
        var (water, card, worker) = await CardThatKeepsReminding();
        var next = _now.AddMinutes(30);
        _now = _now.AddMinutes(5);

        Assert.Equal($"Back at {At(next)}: Made up water break", worker.OnButtonPressed(card, AlertActionKind.Snooze));

        Assert.Equal([next], RemindersOf(water));
    }

    [Fact]
    public async Task A_snooze_reaction_on_a_reminder_that_keeps_reminding_adds_nothing()
    {
        var (water, card, worker) = await CardThatKeepsReminding();
        var next = _now.AddMinutes(30);

        await worker.Discord!.HandleEventAsync("MESSAGE_REACTION_ADD", JsonDocument.Parse(
            $$$"""{"user_id":"owner","channel_id":"alerts","message_id":"{{{card}}}","emoji":{"name":"\u23F0"}}""").RootElement);

        await _discord.Made(patch => patch.Method == HttpMethod.Patch && patch.Url.EndsWith($"/channels/alerts/messages/{card}")
            && patch.Body.Contains($"Back at {At(next)}"));
        Assert.Equal([next], RemindersOf(water));
    }

    [Fact]
    public async Task Snooze_with_minutes_moves_the_one_reminder_that_keeps_reminding()
    {
        var (water, _, worker) = await CardThatKeepsReminding();

        var reply = worker.OnDiscordCommand(new SlashCommand("snooze", Options(("minutes", "45"))));

        Assert.Equal("Back in 45 minutes: Made up water break", reply.Card.Title);
        Assert.Equal([_now.AddMinutes(45)], RemindersOf(water));
    }

    [Fact]
    public async Task Snooze_with_no_minutes_leaves_a_reminder_that_keeps_reminding_to_its_own_rhythm()
    {
        var (water, _, worker) = await CardThatKeepsReminding();

        var reply = worker.OnDiscordCommand(new SlashCommand("snooze", Options()));

        Assert.Equal($"Back at {At(_now.AddMinutes(30))}: Made up water break", reply.Card.Title);
        Assert.Equal([_now.AddMinutes(30)], RemindersOf(water));
    }

    [Fact]
    public async Task Not_now_just_as_a_reminder_that_keeps_reminding_is_due_again_puts_it_off_once()
    {
        var (water, card, worker) = await CardThatKeepsReminding();
        _now = _now.AddMinutes(30);

        Assert.Equal("Back in 30 minutes: Made up water break", worker.OnButtonPressed(card, AlertActionKind.Snooze));

        Assert.Equal([_now.AddMinutes(30)], RemindersOf(water));
    }
}
