using System.Text.Json;
using Waypoint.Core.Background;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;

namespace Waypoint.Core.Tests;

/// <summary>
/// The Tailspin Pay card in Discord: it asks what money that came in was, with three equal answers. A reply to it,
/// and its buttons, answer the payment without sorting. No network.
/// </summary>
public sealed partial class DiscordPhoneTests
{
    /// <summary>Makes a note of anything it's given, as sorting did with the reply that started this.</summary>
    private sealed class NoteSorter : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(new CaptureResult([new SortedItem(ItemKind.Note, text, null, null)]));
    }

    private const string Payment = "app|payment-1";

    private void Spend(string title, long cents, int daysAgo = 1)
    {
        var capture = _database.AddCapture(title);
        _database.CompleteCapture(capture, [new SortedItem(ItemKind.Expense, title, Today.AddDays(-daysAgo), cents)]);
    }

    private long Repaid(string title) =>
        _database.GetSpending(Today.AddDays(-90), Today).Single(row => row.Title == title).ReimbursedCents;

    private void Owed(long cents = 640, string payer = "Riley Park", string id = Payment, int daysAgo = 0) =>
        Assert.True(_database.AddPaymentAppMoney(new PaymentAppRepayment(id, payer, cents, null, Today.AddDays(-daysAgo))));

    /// <summary>Asks about waiting money and hands back the last card's Discord ID, which the fake numbers in order.</summary>
    private async Task<string> PostCard(WaypointWorker worker)
    {
        await worker.AskAboutPaymentAppMoneyAsync();
        return $"m{_discord.Of(HttpMethod.Post).Count()}";
    }

    private List<(HttpMethod Method, string Url, string Body)> RepliesUnder(string messageId) =>
        _discord.Of(HttpMethod.Post).Where(request => request.Body.Contains($"\"message_id\":\"{messageId}\"")).ToList();

    /// <summary>What a sent card says, title, text and footer, with the JSON escapes undone.</summary>
    private static string Said(string body)
    {
        var embed = JsonDocument.Parse(body).RootElement.GetProperty("embeds")[0];
        return string.Join(" ", new[] { "title", "description" }.Select(name => embed.TryGetProperty(name, out var value) ? value.GetString() : null)
            .Append(embed.TryGetProperty("footer", out var footer) ? footer.GetProperty("text").GetString() : null)
            .Where(text => text is not null));
    }

    private List<(HttpMethod Method, string Url, string Body)> EditsOf(string messageId) =>
        _discord.Of(HttpMethod.Patch).Where(request => request.Url.EndsWith($"/channels/capture/messages/{messageId}")).ToList();

    private (HttpMethod Method, string Url, string Body) SentCard() =>
        _discord.Of(HttpMethod.Post).Single(request => request.Url.EndsWith("/channels/capture/messages") && request.Body.Contains("Tailspin Pay"));

    private static List<(string Label, string Id, int Style)> Buttons(string body) =>
        JsonDocument.Parse(body).RootElement.GetProperty("components").EnumerateArray()
            .SelectMany(row => row.GetProperty("components").EnumerateArray())
            .Select(button => (button.GetProperty("label").GetString()!, button.GetProperty("custom_id").GetString()!, button.GetProperty("style").GetInt32()))
            .ToList();

    private static ButtonPress Press(string action, string card) => new(DiscordBridge.ActionPrefix + action, null, card, "capture");

    private static string Key => WaypointDatabase.RepaymentKey(Payment);

    private long ItemId(string title) =>
        _database.GetRepaymentCandidates(_database.GetWaitingRepayments()[0], 10).Single(candidate => candidate.Title == title).ItemId;

    [Fact]
    public async Task The_card_asks_what_it_was_with_three_equal_answers_and_never_picks_a_purchase()
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();

        var card = await PostCard(worker);

        var sent = SentCard();
        Assert.Contains("$6.40 came in from Riley Park on Nov 9. What was it?", Said(sent.Body));
        Assert.Equal(
        [
            (PaymentAppAnswers.PaidBackChoice, DiscordBridge.ActionPrefix + WaypointWorker.PaymentAppBack + Key),
            (PaymentAppAnswers.IncomeChoice, DiscordBridge.ActionPrefix + WaypointWorker.PaymentAppIncome + Key),
            (PaymentAppAnswers.MovedChoice, DiscordBridge.ActionPrefix + WaypointWorker.PaymentAppNone + ":" + Key),
        ],
        Buttons(sent.Body).Select(button => (button.Label, button.Id)));
        Assert.Equal(Payment, _database.FindRepaymentForCard(card)?.Repayment.MessageId);
        Assert.Equal(0, Repaid("TRADER JOES #123"));
        Assert.Single(_database.GetWaitingRepayments());
    }

    [Fact]
    public async Task Each_payment_is_asked_about_once_and_old_ones_only_on_the_budget_page()
    {
        Owed();
        Owed(1500, "Sam Lee", "app|old-payment", daysAgo: 20);
        var worker = await Started();

        await worker.AskAboutPaymentAppMoneyAsync();
        await worker.AskAboutPaymentAppMoneyAsync();

        Assert.Single(_discord.Of(HttpMethod.Post), request => request.Url.EndsWith("/channels/capture/messages") && request.Body.Contains("Tailspin Pay"));
        Assert.Equal(2, _database.GetWaitingRepayments().Count);
        Assert.Empty(_database.GetUnaskedRepayments(Today.AddDays(-14)));
    }

    [Fact]
    public async Task Paid_me_back_shows_the_purchases_to_pick_with_the_other_two_answers()
    {
        Spend("TRADER JOES #123", 2000, daysAgo: 1);
        Spend("Chipotle", 3000, daysAgo: 2);
        Spend("Thai Place", 4000, daysAgo: 3);
        Spend("Panera", 1500, daysAgo: 4);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        var result = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppBack + Key, card));

        Assert.Null(result?.Outcome);
        Assert.Contains("Which purchases? Pick one below, then another if it paid back more. Or reply with their names, such as \"lunch and groceries\".", result!.Card!.Description);
        var actions = result.Card.Actions;
        Assert.Equal(WaypointDatabase.MaxCardCandidates + 2, actions.Count);
        Assert.Equal(["Trader Joes, Nov 8, $20.00 left", "Chipotle, Nov 7, $30.00 left", "Thai Place, Nov 6, $40.00 left"], actions.Take(3).Select(action => action.Label));
        Assert.All(actions.Take(3), action => Assert.StartsWith(WaypointWorker.PaymentAppPick, action.Id));
        Assert.All(actions.Take(3), action => Assert.EndsWith(":" + Key, action.Id));
        Assert.Equal([PaymentAppAnswers.IncomeChoice, PaymentAppAnswers.MovedChoice], actions.Skip(3).Select(action => action.Label));

        // Nothing is answered until a purchase is picked.
        Assert.Single(_database.GetWaitingRepayments());
    }

    [Fact]
    public async Task Paid_me_back_with_nothing_to_pick_asks_for_the_name()
    {
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        var result = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppBack + Key, card));

        Assert.Contains("No recent purchase has anything left to pay back. Reply with their names.", result!.Card!.Description);
        Assert.Equal([PaymentAppAnswers.IncomeChoice, PaymentAppAnswers.MovedChoice], result.Card.Actions.Select(action => action.Label));
    }

    [Fact]
    public async Task Pressing_a_purchase_answers_paid_back_there()
    {
        Spend("TRADER JOES #123", 2000);
        Spend("Chipotle", 3000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        var result = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppPick + ItemId("Chipotle") + ":" + Key, card));

        Assert.Equal("Marked $6.40 from Riley Park repaid on Chipotle", result?.Outcome);
        Assert.Equal(640, Repaid("Chipotle"));
        Assert.Equal(0, Repaid("TRADER JOES #123"));
        Assert.Empty(_database.GetWaitingRepayments());

        // A second press, or one after it was answered on the Budget page, changes nothing.
        var again = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppIncome + Key, card));
        Assert.Equal(PaymentAppAnswers.AlreadyAnswered, again?.Outcome);
        Assert.Equal(640, Repaid("Chipotle"));
        Assert.Empty(_database.GetOtherIncome(Today.Year));
    }

    [Fact]
    public async Task A_pick_that_leaves_money_over_redraws_the_card_and_income_answers_the_rest()
    {
        Spend("Cedar Pizza Co", 3100, daysAgo: 1);
        Spend("Lantern Noodle Bar", 2400, daysAgo: 2);
        var worker = await Started();
        Owed(6000, "Alex Rivera");
        var card = await PostCard(worker);

        var picked = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppPick + ItemId("Cedar Pizza Co") + ":" + Key, card));

        Assert.Null(picked?.Outcome);
        Assert.Equal("Marked $31.00 from Alex Rivera repaid on Cedar Pizza Co. $29.00 is left. What was the rest?\nPick another purchase, or say what the rest was.", picked!.Card!.Description);
        Assert.Equal(["Lantern Noodle Bar, Nov 7, $24.00 left", PaymentAppAnswers.IncomeChoice, PaymentAppAnswers.MovedChoice], picked.Card.Actions.Select(action => action.Label));
        var waiting = Assert.Single(_database.GetWaitingRepayments());
        Assert.Equal("$31.00 of Alex Rivera's $60.00 paid back Cedar Pizza Co. $29.00 is left. What was the rest?", PaymentAppAnswers.Ask(waiting));

        var rest = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppIncome + Key, card));

        Assert.Equal("Marked $31.00 from Alex Rivera repaid on Cedar Pizza Co. The other $29.00 counts as income", rest?.Outcome);
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal(3100, Repaid("Cedar Pizza Co"));
        Assert.Equal(2900, Assert.Single(_database.GetOtherIncome(Today.Year)).AmountCents);
    }

    [Fact]
    public async Task A_reply_naming_two_purchases_shares_the_money_over_both()
    {
        Spend("Lunch Counter", 1800, daysAgo: 2);
        Spend("Juniper Groceries", 4500, daysAgo: 1);
        var worker = await Started();
        Owed(4000, "Alex Rivera");
        var card = await PostCard(worker);

        worker.OnDiscordMessage(new DiscordMessage("r1", "lunch and groceries", _now, [], ReplyTo: card));
        await WaitFor(() => RepliesUnder("r1").Count > 0 && EditsOf(card).Count > 0);

        Assert.Contains("Marked $40.00 from Alex Rivera repaid on Lunch Counter and Juniper Groceries", Said(Assert.Single(RepliesUnder("r1")).Body));
        Assert.Equal((1800, 2200), (Repaid("Lunch Counter"), Repaid("Juniper Groceries")));
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Empty(_database.GetPendingCaptures());
    }

    [Fact]
    public async Task Pressing_money_earned_or_given_counts_it_as_income()
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        var result = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppIncome + Key, card));

        Assert.Equal("$6.40 from Riley Park counts as income", result?.Outcome);
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal(0, Repaid("TRADER JOES #123"));
        Assert.Equal(640, Assert.Single(_database.GetOtherIncome(Today.Year)).AmountCents);
    }

    [Fact]
    public async Task Pressing_moved_my_own_money_counts_it_nowhere()
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        var result = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppNone + ":" + Key, card));

        Assert.Equal("$6.40 from Riley Park won't count in your budget", result?.Outcome);
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal(0, Repaid("TRADER JOES #123"));
        Assert.Empty(_database.GetOtherIncome(Today.Year));
    }

    [Fact]
    public async Task Buttons_on_a_card_sent_before_keys_were_added_still_work()
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);
        var id = ItemId("Trader Joes");

        var result = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppPick + id, card));

        Assert.Equal("Marked $6.40 from Riley Park repaid on Trader Joes", result?.Outcome);
        Assert.Equal(PaymentAppAnswers.AlreadyAnswered, (await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppNone, card)))?.Outcome);
    }

    [Fact]
    public async Task A_button_found_by_its_key_works_even_when_the_cards_id_was_never_kept()
    {
        var worker = await Started();
        Owed();

        var result = await worker.OnButtonActedAsync(Press(WaypointWorker.PaymentAppNone + ":" + Key, "card-never-kept"));

        Assert.Equal("$6.40 from Riley Park won't count in your budget", result?.Outcome);
        Assert.NotNull(_database.FindRepaymentForCard("card-never-kept"));
    }

    [Fact]
    public async Task A_pressed_answer_turns_the_card_gray_with_what_was_done()
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);
        var id = ItemId("Trader Joes");

        await worker.Discord!.HandleInteractionAsync(Json($$$"""
            {"id":"9","token":"tok","type":3,"channel_id":"capture","data":{"custom_id":"{{{DiscordBridge.ActionPrefix}}}{{{WaypointWorker.PaymentAppPick}}}{{{id}}}:{{{Key}}}"},
             "member":{"user":{"id":"owner"}},
             "message":{"id":"{{{card}}}","embeds":[{"title":"Tailspin Pay","description":"$6.40 came in from Riley Park on Nov 9. What was it?"}]}}
            """), (_, _) => null);

        var answer = Assert.Single(_discord.All, request => request.Url.Contains("/callback"));
        Assert.Contains("\"type\":7", answer.Body);
        Assert.Contains("\"components\":[]", answer.Body);
        Assert.Contains("Marked $6.40 from Riley Park repaid on Trader Joes", Said(JsonDocument.Parse(answer.Body).RootElement.GetProperty("data").GetRawText()));
        Assert.Equal(640, Repaid("TRADER JOES #123"));
    }

    [Fact]
    public async Task A_reply_naming_a_purchase_answers_paid_back_and_grays_the_card()
    {
        Spend("TRADER JOES #123", 2000);
        Spend("Chipotle", 3000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        worker.OnDiscordMessage(new DiscordMessage("r1", "Trader Joes", _now, [], ReplyTo: card));
        await WaitFor(() => RepliesUnder("r1").Count > 0 && EditsOf(card).Count > 0);

        Assert.Equal(640, Repaid("TRADER JOES #123"));
        Assert.Equal(0, Repaid("Chipotle"));
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Contains("Marked $6.40 from Riley Park repaid on Trader Joes", Said(Assert.Single(RepliesUnder("r1")).Body));
        Assert.Contains("\"components\":[]", Assert.Single(EditsOf(card)).Body);
    }

    [Fact]
    public async Task A_reply_naming_no_recent_purchase_says_so_lists_them_and_keeps_waiting()
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        worker.OnDiscordMessage(new DiscordMessage("r1", "Megamart", _now, [], ReplyTo: card));
        await WaitFor(() => RepliesUnder("r1").Count > 0);

        var reply = Said(Assert.Single(RepliesUnder("r1")).Body);
        Assert.Contains("Couldn't find a recent Megamart purchase", reply);
        Assert.Contains("Trader Joes, Nov 8, $20.00 left", reply);
        Assert.Single(_database.GetWaitingRepayments());
        Assert.Empty(EditsOf(card));
        Assert.Empty(_database.GetPendingCaptures());
    }

    [Theory]
    [InlineData("moved my own money")]
    [InlineData("not a repayment")]
    [InlineData("Skip")]
    [InlineData("It wasn't a repayment.")]
    public async Task A_reply_saying_it_was_moved_money_counts_it_nowhere(string typed)
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        worker.OnDiscordMessage(new DiscordMessage("r1", typed, _now, [], ReplyTo: card));
        await WaitFor(() => RepliesUnder("r1").Count > 0 && EditsOf(card).Count > 0);

        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal(0, Repaid("TRADER JOES #123"));
        Assert.Contains("won't count in your budget", Said(Assert.Single(RepliesUnder("r1")).Body));
        Assert.Single(EditsOf(card));
    }

    [Theory]
    [InlineData("income")]
    [InlineData("It was a gift!")]
    [InlineData("Money I earned or was given")]
    public async Task A_reply_saying_it_was_earned_or_given_counts_it_as_income(string typed)
    {
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);

        worker.OnDiscordMessage(new DiscordMessage("r1", typed, _now, [], ReplyTo: card));
        await WaitFor(() => RepliesUnder("r1").Count > 0 && EditsOf(card).Count > 0);

        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Equal(640, Assert.Single(_database.GetOtherIncome(Today.Year)).AmountCents);
        Assert.Contains("counts as income", Said(Assert.Single(RepliesUnder("r1")).Body));
    }

    [Theory]
    [InlineData("income", true)]
    [InlineData("It's income.", true)]
    [InlineData("a gift", true)]
    [InlineData("for work", true)]
    [InlineData("Trader Joes", false)]
    [InlineData("not a repayment", false)]
    public void Typed_income_words_are_known(string typed, bool income) =>
        Assert.Equal(income, WaypointWorker.SaysIncome(typed));

    [Theory]
    [InlineData("Moved my own money", true)]
    [InlineData("a transfer", true)]
    [InlineData("nope", true)]
    [InlineData("income", false)]
    [InlineData("Chipotle", false)]
    public void Typed_moved_words_are_known(string typed, bool moved) =>
        Assert.Equal(moved, WaypointWorker.SaysNotARepayment(typed));

    [Fact]
    public async Task A_reply_to_the_card_never_becomes_a_note_or_task_even_when_sorting_would_make_one()
    {
        Spend("TRADER JOES #123", 2000);
        Owed();
        var worker = Worker(sorter: new NoteSorter());
        await worker.RefreshDiscordViewsAsync();
        await Settled(worker);
        var card = await PostCard(worker);
        var itemsBefore = _database.GetOpenItems().Count;

        worker.OnDiscordMessage(new DiscordMessage("r1", "Trader Joes", _now, [], ReplyTo: card));
        await WaitFor(() => RepliesUnder("r1").Count > 0);
        await Quiet(worker);

        Assert.Empty(_database.GetPendingCaptures());
        Assert.Equal(itemsBefore, _database.GetOpenItems().Count);
        Assert.Empty(_database.GetNotes());
        Assert.DoesNotContain("Notes", Said(Assert.Single(RepliesUnder("r1")).Body));

        // Anything else typed there is still sorted as usual.
        worker.OnDiscordMessage(new DiscordMessage("r2", "Trader Joes", _now, []));
        await WaitFor(() => _database.GetNotes().Count > 0);
        Assert.Single(_database.GetNotes());
    }

    [Fact]
    public async Task A_reply_to_a_card_sent_before_ids_were_kept_is_known_by_what_it_says()
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();

        // As Discord sends it live: the reply, with the old card it answers.
        await worker.Discord!.HandleEventAsync("MESSAGE_CREATE", Json("""
            {"id":"r1","channel_id":"capture","content":"Trader Joes","author":{"id":"owner"},
             "message_reference":{"message_id":"old-card","channel_id":"capture"},
             "referenced_message":{"id":"old-card","author":{"id":"bot","bot":true},"content":"",
               "embeds":[{"title":"Tailspin Pay","description":"Riley Park paid you $6.40. Which purchase was it for?\nReply here with the purchase, and it's matched."}]}}
            """));
        await WaitFor(() => RepliesUnder("r1").Count > 0 && EditsOf("old-card").Count > 0);

        Assert.Equal(640, Repaid("TRADER JOES #123"));
        Assert.Empty(_database.GetWaitingRepayments());
        Assert.Empty(_database.GetPendingCaptures());
        Assert.Single(EditsOf("old-card"));
    }

    [Fact]
    public async Task A_reply_to_any_other_message_is_captured_as_usual()
    {
        var worker = await Started();
        Owed();

        worker.OnDiscordMessage(new DiscordMessage("r1", "buy stamps", _now, [], ReplyTo: "some-reminder", ReplyToText: "Call mom"));

        Assert.Equal("buy stamps", Assert.Single(_database.GetPendingCaptures()).Text);
        Assert.Single(_database.GetWaitingRepayments());
    }

    [Fact]
    public async Task A_second_reply_to_an_answered_card_changes_nothing()
    {
        Spend("TRADER JOES #123", 2000);
        var worker = await Started();
        Owed();
        var card = await PostCard(worker);
        worker.OnDiscordMessage(new DiscordMessage("r1", "Trader Joes", _now, [], ReplyTo: card));

        worker.OnDiscordMessage(new DiscordMessage("r2", "income", _now, [], ReplyTo: card));
        await WaitFor(() => RepliesUnder("r2").Count > 0);

        Assert.Equal(640, Repaid("TRADER JOES #123"));
        Assert.Empty(_database.GetOtherIncome(Today.Year));
        Assert.Contains(PaymentAppAnswers.AlreadyAnswered, Said(Assert.Single(RepliesUnder("r2")).Body));
        Assert.Empty(_database.GetPendingCaptures());
    }
}
