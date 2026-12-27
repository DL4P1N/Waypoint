using Microsoft.Data.Sqlite;
using Waypoint.Core.Ai;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Captures typed while the provider is away, which must be kept for it rather than given up on.</summary>
public sealed class CaptureOutageTests : IDisposable
{
    // A Wednesday morning.
    private static readonly DateTime Start = new(2026, 11, 4, 9, 0, 0);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-outage-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public CaptureOutageTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private sealed class Sorter(Func<string, CaptureResult> sort) : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(sort(text));
    }

    public static TheoryData<string> Outages => ["offline", "limited", "busy", "key", "credit", "model", "signed out", "plan limit", "not installed"];

    private static Exception Outage(string kind) => kind switch
    {
        "offline" => new AiProviderException(AiProblem.Offline, "The AI provider couldn't be reached."),
        "limited" => new AiProviderException(AiProblem.RateLimited, "The AI provider says to slow down for now."),
        "busy" => new AiProviderException(AiProblem.Busy, "The AI provider is busy right now."),
        "key" => new AiProviderException(AiProblem.BadKey, "That key wasn't accepted."),
        "credit" => new AiProviderException(AiProblem.NoCredit, "The account has no credit left."),
        "model" => new AiProviderException(AiProblem.ModelNotFound, "The model isn't one this key can use."),
        "signed out" => new InvalidOperationException("Not logged in. Please run /login"),
        "slow" => new TimeoutException(),
        "plan limit" => new InvalidOperationException("Claude usage limit reached. Your limit will reset at 3pm."),
        _ => new System.ComponentModel.Win32Exception(2),
    };

    [Theory]
    [MemberData(nameof(Outages))]
    public async Task A_capture_waits_out_a_provider_that_is_away_however_often_it_is_tried(string kind)
    {
        var away = true;
        var service = new CaptureService(_database, new Sorter(text => away ? throw Outage(kind) : new CaptureResult([new SortedItem(ItemKind.Task, "Submit the lab", null, null)])), clock: () => Start);
        service.Capture("submit the lab");

        for (var round = 0; round < 6; round++)
        {
            await service.ProcessPendingAsync();
        }

        Assert.Single(_database.GetPendingCaptures());
        Assert.Empty(_database.GetOpenItems());

        away = false;
        await service.ProcessPendingAsync();

        Assert.Empty(_database.GetPendingCaptures());
        Assert.Equal("Submit the lab", _database.GetOpenItems().Single().Title);
    }

    [Theory]
    [MemberData(nameof(Outages))]
    [InlineData("slow")]
    public async Task A_reminder_typed_while_the_provider_is_away_is_set_at_once_and_never_sorted_again(string kind)
    {
        var away = true;
        var asked = 0;
        CaptureOutcome? said = null;
        var service = new CaptureService(_database, new Sorter(_ =>
        {
            asked++;
            return away ? throw Outage(kind) : new CaptureResult([new SortedItem(ItemKind.Reminder, "Lab hand-in", new DateOnly(2026, 11, 4), null, new TimeOnly(21, 0))]);
        }), clock: () => Start);
        service.Sorted += outcome => said = outcome;
        service.Capture("remind me to submit the lab at 9pm", new DateTimeOffset(Start));

        await service.ProcessPendingAsync();

        var due = _database.GetDueReminders(new DateTime(2026, 11, 4, 21, 0, 0)).Single();
        Assert.Equal("Submit the lab", due.Item.Title);
        Assert.Contains("Submit the lab", ItemGroups.OutcomeSummary(said!));
        Assert.EndsWith("I set this without it. Check that it's right.", said!.Answer);
        Assert.Empty(_database.GetPendingCaptures());

        // Nothing waits, so nothing says something is still to go through.
        Assert.Null(service.LastProblem);

        // Deleted by hand meanwhile, and it stays deleted once AI is back.
        away = false;
        _database.DeleteItem(due.Item, Start);
        await service.ProcessPendingAsync();

        Assert.Equal(1, asked);
        Assert.Empty(_database.GetOpenItems());
    }

    [Fact]
    public async Task Whatever_waits_beside_a_reminder_still_waits_and_is_tried_again()
    {
        var service = new CaptureService(_database, new Sorter(_ => throw Outage("offline")), clock: () => Start);
        service.Capture("remind me to submit the lab at 9pm", new DateTimeOffset(Start));
        service.Capture("email the advisor");
        service.Capture("dentist friday 3pm", new DateTimeOffset(Start));

        await service.ProcessPendingAsync();

        Assert.Equal("email the advisor", _database.GetPendingCaptures().Single().Text);
        Assert.Equal(2, _database.GetOpenItems().Count);
        Assert.NotNull(service.LastProblem);
        Assert.NotNull(service.RetryAt);
    }

    [Theory]
    [InlineData("make it 9pm")]
    [InlineData("actually 5pm instead")]
    [InlineData("move my shift to 5pm")]
    [InlineData("took my meds at 8am")]
    [InlineData("don't remind me at 9pm")]
    [InlineData("when is the lab due friday at 5pm?")]
    [InlineData("email the advisor friday")]
    [InlineData("So today I want to clean the kitchen, write two pages of the paper, call the bank about the card, then get to the dentist at 3pm and after that buy a birthday present")]
    [InlineData("remind me to take out the trash at 7pm, and the essay is due friday")]
    [InlineData("remind me to call mom at 5pm and add milk to the shopping list")]
    [InlineData("remind me to submit the lab at 9pm. also I spent $12 on lunch")]
    [InlineData("remind me at 6pm to start dinner and delete the dentist reminder")]
    [InlineData("I paid rent, remind me tomorrow at 9am to email the landlord the receipt, and cancel the gym task")]
    [InlineData("remind me to call mom at 5pm add milk to the shopping list")]
    [InlineData("remind me at 6pm to start dinner delete the dentist reminder")]
    [InlineData("remind me to call mom at 5 p.m. Add milk to the shopping list")]
    [InlineData("remind me to call mom at 5pm and text dad")]
    [InlineData("remind me to call mom at 5pm; dentist friday")]
    [InlineData("remind me at 6pm to buy milk and pay rent")]
    [InlineData("remind me at 6pm to buy milk, rent is due")]
    [InlineData("remind me to call mom at 5pm and remind me to pay rent at 6pm")]
    [InlineData("gym at 5 remind me friday to bring shoes")]
    [InlineData("remind me to take my meds every day at 8am and 8pm")]
    [InlineData("dentist friday 3pm and add milk to the shopping list")]
    [InlineData("call mom at 5pm, buy milk")]
    [InlineData("remind me at 6 to walk the dog/pay rent")]
    [InlineData("remind me at 6 to buy eggs the essay is due friday")]
    [InlineData("remind me at 6pm to eat dinner note: the wifi is Lantern")]
    [InlineData("remind me to study at 7pm for the exam on friday")]
    [InlineData("remind me at 7pm to study for the exam friday")]
    [InlineData("remind me to pack at 9pm before the trip saturday")]
    public async Task What_is_not_clearly_a_reminder_waits_for_the_provider(string typed)
    {
        var service = new CaptureService(_database, new Sorter(_ => throw Outage("offline")), clock: () => Start);
        service.Capture(typed, new DateTimeOffset(Start));

        await service.ProcessPendingAsync();

        Assert.Equal(typed, _database.GetPendingCaptures().Single().Text);
        Assert.Empty(_database.GetOpenItems());
    }

    [Theory]
    [InlineData("remind me to call mom at 5pm", "Call mom")]
    [InlineData("remind me to buy milk and eggs at 6pm", "Buy milk and eggs")]
    [InlineData("call mom and dad at 4", "Call mom and dad")]
    [InlineData("remind me to take my meds every day at 8am", "Take my meds")]
    [InlineData("remind me to pick up milk, eggs, and oat bread at 6pm", "Pick up milk, eggs, and oat bread")]
    [InlineData("remind me at 6pm to clean the kitchen and the bathroom", "Clean the kitchen and the bathroom")]
    [InlineData("remind me to call Dr. Quill at 5pm about the form", "Call Dr. Quill about the form")]
    [InlineData("tomorrow at 5pm, remind me to call mom", "Call mom")]
    [InlineData("remind me tomorrow to call mom at 5 p.m.", "Call mom")]
    [InlineData("remind me friday to call mom at 5pm", "Call mom")]
    [InlineData("remind me friday to study for the exam at 7pm", "Study for the exam")]
    [InlineData("study at 7pm for friday's exam", "Study for friday's exam")]
    [InlineData("friday dentist at 3pm", "Dentist")]
    [InlineData("remind me at 7pm to call mom tomorrow", "Call mom")]
    [InlineData("remind me to take my meds at 8pm and keep reminding me until it's done", "Take my meds")]
    [InlineData("remind me to add milk to the shopping list at 6pm", "Add milk to the shopping list")]
    [InlineData("dentist friday 3pm", "Dentist")]
    [InlineData("take my daily pill at 8am", "Take my daily pill")]
    [InlineData("finish today's reading at 3pm", "Finish today's reading")]
    [InlineData("hey can you remind me to call mom at 5pm", "Call mom")]
    [InlineData("remind me to call mom at 5pm. Thanks!", "Call mom")]
    [InlineData("remind me in 20 minutes", "Remind me in 20 minutes")]
    [InlineData("take out trash every thursday night", "Take out trash night")]
    [InlineData("remind me that rent is due tomorrow at 9am", "Rent is due")]
    [InlineData("remind me to turn in the essay and lab report by friday at 5pm", "Turn in the essay and lab report")]
    public async Task One_request_is_set_at_once_however_it_is_put(string typed, string title)
    {
        var service = new CaptureService(_database, new Sorter(_ => throw Outage("offline")), clock: () => Start);
        service.Capture(typed, new DateTimeOffset(Start));

        await service.ProcessPendingAsync();

        Assert.Empty(_database.GetPendingCaptures());
        Assert.Equal((ItemKind.Reminder, title), (_database.GetOpenItems().Single().Kind, _database.GetOpenItems().Single().Title));
    }

    [Fact]
    public async Task A_message_with_several_parts_is_all_read_once_the_provider_is_back()
    {
        const string Typed = "remind me to call mom at 5pm and add milk to the shopping list";
        var away = true;
        var service = new CaptureService(_database, new Sorter(_ => away ? throw new TimeoutException() : new CaptureResult(
            [new SortedItem(ItemKind.Reminder, "Call mom", new DateOnly(2026, 11, 4), null, new TimeOnly(17, 0)), new SortedItem(ItemKind.Shopping, "milk", null, null)])), clock: () => Start);
        service.Capture(Typed, new DateTimeOffset(Start));
        await service.ProcessPendingAsync();

        // It's said to be waiting, and why, and it's tried again.
        Assert.Equal(Typed, _database.GetPendingCaptures().Single().Text);
        Assert.NotNull(service.LastProblem);
        Assert.NotNull(service.RetryAt);

        away = false;
        await service.ProcessPendingAsync();

        Assert.Empty(_database.GetPendingCaptures());
        Assert.Equal(["Call mom", "milk"], _database.GetOpenItems().Select(item => item.Title).Order(StringComparer.Ordinal));
    }

    [Fact]
    public async Task With_ai_on_and_no_key_a_message_with_several_parts_waits_and_the_reason_is_said()
    {
        const string NoKey = "AI is on but has no key. Add one in Settings > AI.";
        var service = new CaptureService(_database, new Sorter(_ => throw new AiProviderException(AiProblem.NotSetUp, NoKey)), clock: () => Start);
        service.Capture("remind me to call mom at 5pm and add milk to the shopping list", new DateTimeOffset(Start));
        service.Capture("remind me to submit the lab at 9pm", new DateTimeOffset(Start));

        await service.ProcessPendingAsync();

        // The reminder set at once doesn't take the reason away from the one still waiting.
        Assert.Single(_database.GetPendingCaptures());
        Assert.Equal(NoKey, service.LastProblem);
        Assert.NotNull(service.RetryAt);
    }

    [Fact]
    public async Task With_ai_off_a_message_with_several_parts_is_read_at_once_with_all_its_words()
    {
        var service = new CaptureService(_database, new OffSorter(), clock: () => Start);
        service.Capture("remind me to call mom at 5pm and add milk to the shopping list", new DateTimeOffset(Start));

        await service.ProcessPendingAsync();

        Assert.Empty(_database.GetPendingCaptures());
        Assert.Equal("Call mom and add milk to the shopping list", _database.GetOpenItems().Single().Title);
        Assert.Equal("remind me to call mom at 5pm and add milk to the shopping list", _database.GetOpenItems().Single().Body);
    }

    /// <summary>What's typed on Wednesday, Nov 4 at 10 AM, with AI off.</summary>
    private async Task<IReadOnlyList<StoredItem>> ReadWithAiOff(string typed)
    {
        var service = new CaptureService(_database, new OffSorter(), clock: () => Start);
        service.Capture(typed, new DateTimeOffset(Start));
        await service.ProcessPendingAsync();
        Assert.Empty(_database.GetPendingCaptures());
        return _database.GetOpenItems();
    }

    [Theory]
    [InlineData("take out the trash at 7pm, and the essay is due friday", "Reminder: Take out the trash (Nov 4 19:00) | Deadline: The essay (Nov 6)")]
    [InlineData("the essay is due friday. remind me to call mom and dad tomorrow at 5pm", "Deadline: The essay (Nov 6) | Reminder: Call mom and dad (Nov 5 17:00)")]
    [InlineData("dentist friday 3pm and gym saturday at 9am", "Reminder: Dentist (Nov 6 15:00) | Reminder: Gym (Nov 7 09:00)")]
    [InlineData("dentist friday 3pm\ngym saturday at 9am\npaper due monday", "Reminder: Dentist (Nov 6 15:00) | Reminder: Gym (Nov 7 09:00) | Deadline: Paper (Nov 9)")]
    public async Task With_ai_off_things_that_each_say_when_are_added_one_by_one(string typed, string added)
    {
        var items = await ReadWithAiOff(typed);

        Assert.Equal(added, string.Join(" | ", items.OrderBy(item => item.Id).Select(item => $"{item.Kind}: {item.Title} ({item.DueDate:MMM d}{(item.DueAt is { } at ? $" {at.LocalDateTime:HH:mm}" : "")})")));
        Assert.All(items, item => Assert.Null(item.Body));
    }

    [Theory]
    [InlineData("remind me to call mom at 5pm and add milk to the shopping list")]
    [InlineData("dentist friday at 3 and gym at 5")]
    [InlineData("call mom at 5pm and dad at 6pm")]
    [InlineData("call mom at 5pm and tell her the party is friday at 9pm")]
    [InlineData("dentist friday 3pm, no wait, gym saturday at 9am")]
    [InlineData("take out the trash at 7pm but the essay is due friday")]
    public async Task With_ai_off_what_cannot_be_told_apart_is_one_item_with_every_word(string typed)
    {
        var item = Assert.Single(await ReadWithAiOff(typed));

        Assert.Equal(typed, item.Body);
    }

    // A Monday morning three days before the year ends.
    private static readonly DateTime YearEnd = new(2026, 12, 28, 10, 0, 0);

    /// <summary>What's typed on Monday, Dec 28 at 10 AM with AI off: each item on a line, and what was said back.</summary>
    private async Task<(string Added, IReadOnlyList<StoredItem> Items, string? Reply)> ReadAtYearEnd(string typed)
    {
        var service = new CaptureService(_database, new OffSorter(), clock: () => YearEnd);
        string? reply = null;
        service.Sorted += outcome => reply = outcome.Answer;
        service.Capture(typed, new DateTimeOffset(YearEnd));
        await service.ProcessPendingAsync();
        Assert.Empty(_database.GetPendingCaptures());
        var items = _database.GetOpenItems().OrderBy(item => item.Id).ToList();
        return (string.Join(" | ", items.Select(item => $"{item.Kind}: {item.Title} ({item.DueDate:MMM d}{(item.DueAt is { } at ? $" {at.LocalDateTime:HH:mm}" : "")})")), items, reply);
    }

    [Theory]
    [InlineData("remind me to call mom at 5pm and to pay rent on the 1st", "Reminder: Call mom (Dec 28 17:00) | Reminder: Pay rent (Jan 1)")]
    [InlineData("call mom at 5pm and pay rent on the 1st", "Reminder: Call mom (Dec 28 17:00) | Task: Pay rent (Jan 1)")]
    [InlineData("remind me to water the plants at 6pm and to feed the cat at 7pm", "Reminder: Water the plants (Dec 28 18:00) | Reminder: Feed the cat (Dec 28 19:00)")]
    [InlineData("meds at 8am and 8pm", "Reminder: Meds (Dec 29 08:00) | Reminder: Meds (Dec 28 20:00)")]
    [InlineData("remind me to take my meds at 8am, 2pm and 8pm", "Reminder: Take my meds (Dec 29 08:00) | Reminder: Take my meds (Dec 28 14:00) | Reminder: Take my meds (Dec 28 20:00)")]
    [InlineData("dentist friday at 3pm and 5pm", "Reminder: Dentist (Jan 1 15:00) | Reminder: Dentist (Jan 1 17:00)")]
    [InlineData("meds at 8am and 8pm tomorrow", "Reminder: Meds (Dec 29 08:00) | Reminder: Meds (Dec 29 20:00)")]
    [InlineData("stretch at noon and midnight on friday", "Reminder: Stretch (Jan 1 12:00) | Reminder: Stretch (Jan 1 00:00)")]
    // The ones that were told apart before still are.
    [InlineData("take out the trash at 7pm, and the essay is due friday", "Reminder: Take out the trash (Dec 28 19:00) | Deadline: The essay (Jan 1)")]
    [InlineData("lunch with mom at noon and dinner with dad at 6", "Reminder: Lunch with mom (Dec 28 12:00) | Reminder: Dinner with dad (Dec 28 18:00)")]
    [InlineData("essay due friday, lab report due monday, quiz wednesday at 2pm", "Deadline: Essay (Jan 1) | Deadline: Lab report (Dec 28) | Reminder: Quiz (Dec 30 14:00)")]
    [InlineData("flight at 6am friday, hotel checkout at 11am sunday", "Reminder: Flight (Jan 1 06:00) | Reminder: Hotel checkout (Jan 3 11:00)")]
    [InlineData("essay due dec 31 and party jan 1 at 8pm", "Deadline: Essay (Dec 31) | Reminder: Party (Jan 1 20:00)")]
    [InlineData("trip dec 30 - jan 2 and dentist jan 4 at 3pm", "Task: Trip (Dec 30) | Reminder: Dentist (Jan 4 15:00)")]
    public async Task With_ai_off_each_thing_that_says_when_for_itself_is_added_with_its_own_day_and_time(string typed, string added)
    {
        var read = await ReadAtYearEnd(typed);

        Assert.Equal(added, read.Added);
        Assert.All(read.Items, item => Assert.Null(item.Body));
        Assert.Null(read.Reply);
    }

    [Theory]
    [InlineData("trash at 7pm, and the essay due friday, and gym at 6am tomorrow", "Reminder: Trash, and the essay friday, and gym at 6am (Dec 28 19:00)")]
    [InlineData("work 9 to 5 tomorrow and dentist at 6", "Task: Work 9 to 5 and dentist (Dec 29)")]
    [InlineData("take out the trash at 7pm but the essay is due friday", "Reminder: Take out the trash but the essay (Dec 28 19:00)")]
    [InlineData("call mom at 5pm and tell her the party is friday at 9pm", "Reminder: Call mom and tell her the party is at 9pm (Dec 28 17:00)")]
    [InlineData("dentist friday at 3 and gym at 5", "Reminder: Dentist and gym at 5 (Jan 1 15:00)")]
    [InlineData("call mom at 5pm and dad at 6pm", "Reminder: Call mom and dad at 6pm (Dec 28 17:00)")]
    [InlineData("gym at 8am and lunch at 12 on friday", "Reminder: Gym and lunch at 12 (Dec 29 08:00)")]
    [InlineData("lunch at 12 and dinner on friday", "Reminder: Lunch and dinner (Dec 28 12:00)")]
    public async Task With_ai_off_what_cannot_be_told_apart_keeps_the_first_things_own_day_and_time_and_says_so(string typed, string added)
    {
        var read = await ReadAtYearEnd(typed);

        Assert.Equal(added, read.Added);
        Assert.Equal(typed, Assert.Single(read.Items).Body);
        Assert.Equal(LocalCaptureExtras.MaybeSeveral, read.Reply);
    }

    [Theory]
    [InlineData("buy eggs, milk and bread tomorrow", "Task: Buy eggs, milk and bread (Dec 29)")]
    [InlineData("meeting with alex and sam friday at 2pm", "Reminder: Meeting with alex and sam (Jan 1 14:00)")]
    [InlineData("rock and roll concert saturday at 8pm", "Reminder: Rock and roll concert (Jan 2 20:00)")]
    [InlineData("read chapters 3 and 4 by thursday", "Deadline: Read chapters 3 and 4 (Dec 31)")]
    [InlineData("remind me to call mom and dad tomorrow at 5pm", "Reminder: Call mom and dad (Dec 29 17:00)")]
    [InlineData("remind me to call mom at 5pm and add milk to the shopping list", "Reminder: Call mom and add milk to the shopping list (Dec 28 17:00)")]
    public async Task With_ai_off_one_thing_with_an_and_in_it_stays_one_and_nothing_is_said(string typed, string added)
    {
        var read = await ReadAtYearEnd(typed);

        Assert.Equal(added, read.Added);
        Assert.Null(read.Reply);
    }

    [Theory]
    [InlineData("remind me to pick up milk, eggs, and oat bread at 6pm")]
    [InlineData("dentist friday 3pm")]
    [InlineData("call mom and dad at 4")]
    [InlineData("$12 lunch")]
    [InlineData("buy milk and eggs")]
    [InlineData("gym every monday and wednesday")]
    public async Task With_ai_off_one_thing_has_no_note_of_its_own_words(string typed) => Assert.Null(Assert.Single(await ReadWithAiOff(typed)).Body);

    private sealed class OffSorter : ICaptureSorter
    {
        public bool CanSort(string text, AssistantContext context) => false;

        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }

    [Fact]
    public async Task A_message_with_several_parts_the_sorter_can_never_read_keeps_every_word()
    {
        const string Typed = "remind me to take out the trash at 7pm, and the essay is due friday";
        _database.AddCapture(Typed, new DateTimeOffset(Start));
        var service = new CaptureService(_database, new Sorter(_ => throw new AiInvalidReplyException("there was no JSON answer")), clock: () => Start);

        for (var round = 0; round <= CaptureService.MaxFailures; round++)
        {
            await service.ProcessPendingAsync();
        }

        Assert.Empty(_database.GetPendingCaptures());
        Assert.Equal(Typed, _database.GetOpenItems().Single().Body);
    }

    [Fact]
    public async Task An_outage_stops_the_round_at_the_first_capture()
    {
        var asked = 0;
        var service = new CaptureService(_database, new Sorter(_ =>
        {
            asked++;
            throw Outage("credit");
        }), clock: () => Start);
        service.Capture("email the advisor");
        service.Capture("call the dentist");

        await service.ProcessPendingAsync();

        Assert.Equal(1, asked);
    }

    [Fact]
    public async Task A_dated_note_the_sorter_can_never_read_still_becomes_a_reminder()
    {
        // Kept by an earlier run at the hour it was written, so the day it means doesn't depend on when this test runs.
        _database.AddCapture("remind me to submit the lab tomorrow at 9pm", new DateTimeOffset(Start));
        var service = new CaptureService(_database, new Sorter(_ => throw new AiInvalidReplyException("there was no JSON answer")), clock: () => Start);

        for (var round = 0; round <= CaptureService.MaxFailures; round++)
        {
            await service.ProcessPendingAsync();
        }

        Assert.Empty(_database.GetPendingCaptures());
        var item = _database.GetOpenItems().Single();
        Assert.Equal(ItemKind.Reminder, item.Kind);
        Assert.Equal(new DateTime(2026, 11, 5, 21, 0, 0), item.DueAt!.Value.LocalDateTime);
    }

    [Fact]
    public async Task A_question_the_sorter_can_never_read_is_kept_as_a_note_and_not_as_a_task()
    {
        _database.AddCapture("what's due friday?", new DateTimeOffset(Start));
        var service = new CaptureService(_database, new Sorter(_ => throw new AiInvalidReplyException("there was no JSON answer")), clock: () => Start);

        for (var round = 0; round <= CaptureService.MaxFailures; round++)
        {
            await service.ProcessPendingAsync();
        }

        Assert.Equal(ItemKind.Note, _database.GetOpenItems().Single().Kind);
    }

    [Fact]
    public async Task An_answer_too_long_for_the_model_is_not_paid_for_again()
    {
        var asked = 0;
        var service = new CaptureService(_database, new Sorter(_ =>
        {
            asked++;
            throw new AiProviderException(AiProblem.CutOff, "The answer was too long and got cut off.");
        }), clock: () => Start);
        service.Capture("a very long list");

        await service.ProcessPendingAsync();
        await service.ProcessPendingAsync();

        Assert.Equal(1, asked);
        Assert.Empty(_database.GetPendingCaptures());
    }
}
