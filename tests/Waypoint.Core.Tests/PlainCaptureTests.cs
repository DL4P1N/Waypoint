using System.Globalization;
using System.Text.Json;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Ai;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Files;

namespace Waypoint.Core.Tests;

/// <summary>What's typed, spoken or dropped while AI is off: read the plain way at once, and never lost or left waiting.</summary>
public sealed partial class PlainCaptureTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 11, 2, 10, 0, 0);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly List<CaptureOutcome> _outcomes = [];

    public PlainCaptureTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    /// <summary>A sorter whose AI can be switched off, and which fails the test if it's asked while it is.</summary>
    private sealed class Switched : ICaptureSorter
    {
        public bool On { get; set; }

        public int Calls { get; private set; }

        public Func<CaptureResult?> Sort { get; set; } = () => null;

        public bool CanSort(string text, AssistantContext context) => On;

        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default)
        {
            Assert.True(On, "The sorter was asked with AI off.");
            Calls++;
            return Task.FromResult(Sort());
        }
    }

    private CaptureService Service(ICaptureSorter? sorter = null)
    {
        var service = new CaptureService(_database, sorter ?? new Switched(), clock: () => Now);
        service.Sorted += _outcomes.Add;
        return service;
    }

    private async Task<CaptureOutcome> Say(string text, DateTime? at = null, CaptureOrigin origin = CaptureOrigin.App)
    {
        var service = Service();
        service.Capture(text, new DateTimeOffset(at ?? Now), origin);
        await service.ProcessPendingAsync();
        Assert.Empty(_database.GetPendingCaptures());
        Assert.Null(service.LastError);
        return _outcomes[^1];
    }

    private static string Reply(CaptureOutcome outcome) =>
        string.Join("\n", new[] { ItemGroups.OutcomeSummary(outcome), outcome.Answer }.Where(text => !string.IsNullOrWhiteSpace(text)));

    private StoredItem Add(string title, DateOnly? date = null, DateTime? at = null) =>
        _database.AddByHand(new HandAddedItem(ItemKind.Task, title, date), at ?? Now).Item!;

    private void Waiting(string text, DateTime at, CaptureOrigin origin = CaptureOrigin.App) =>
        _database.AddCapture(text, new DateTimeOffset(at), origin);

    // The rules, as data

    private static readonly HashSet<string> Fields = ["in", "reads", "words", "kind", "title", "date", "time", "cents", "body", "noItem", "hint", "why"];

    private static readonly Lazy<JsonDocument> Vectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "vectors", "quick-capture-pc.json"))));

    public static TheoryData<int, string> Cases()
    {
        var data = new TheoryData<int, string>();
        var index = 0;
        foreach (var item in Vectors.Value.RootElement.GetProperty("cases").EnumerateArray())
        {
            data.Add(index++, item.GetProperty("in").GetString()!);
        }

        return data;
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public void Each_pc_case_reads_as_expected(int index, string input)
    {
        var root = Vectors.Value.RootElement;
        var item = root.GetProperty("cases")[index];
        Assert.DoesNotContain(item.EnumerateObject(), field => !Fields.Contains(field.Name));
        var now = DateTime.ParseExact(root.GetProperty("now").GetString()!, "yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture);

        var reading = LocalCaptureExtras.Read(input, now);

        Assert.Equal(Text(item, "reads"), reading.Kind.ToString());
        Assert.Equal(Text(item, "words"), reading.Words);
        Assert.Equal(Text(item, "hint"), reading.Hint);
        if (item.TryGetProperty("noItem", out _))
        {
            Assert.Null(reading.Item);
            return;
        }

        var kept = reading.Item!;
        Assert.Equal(Text(item, "kind"), kept.Kind.ToString());
        Assert.Equal(Text(item, "title"), kept.Title);
        Assert.Equal(Text(item, "date"), kept.DueDate?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture));
        Assert.Equal(Text(item, "time"), kept.DueTime?.ToString("HH:mm", CultureInfo.InvariantCulture));
        Assert.Equal(item.TryGetProperty("cents", out var cents) ? cents.GetInt64() : null, kept.AmountCents);
        Assert.Equal(Text(item, "body"), kept.Body);
    }

    private static string? Text(JsonElement item, string name) => item.TryGetProperty(name, out var value) ? value.GetString() : null;

    // 1. New items

    [Fact]
    public async Task A_new_item_is_added_and_said_without_the_sorter()
    {
        var outcome = await Say("dentist tomorrow at 3");

        var item = Assert.Single(_database.GetOpenItems());
        Assert.Equal(("Dentist", ItemKind.Reminder, new DateOnly(2026, 11, 3)), (item.Title, item.Kind, item.DueDate));
        Assert.Equal("Added Dentist to To do, for Tue, Nov 3 at 3:00 PM", Reply(outcome));
    }

    [Fact]
    public async Task A_long_capture_keeps_its_whole_text()
    {
        const string text = "Email the made up registrar tomorrow about the form. They said the office closes early this month, so ask whether "
            + "it can be sent online, and whether the second signature still has to be on paper. Also ask about the fee.";

        await Say(text);

        var item = Assert.Single(_database.GetOpenItems());
        Assert.Equal(new DateOnly(2026, 11, 3), item.DueDate);
        Assert.StartsWith("Email the made up registrar", item.Title);
        Assert.Equal(text, item.Body);
    }

    [Fact]
    public async Task A_date_that_cannot_be_is_kept_as_typed_with_the_hint()
    {
        var outcome = await Say("party 13/45");

        var item = Assert.Single(_database.GetOpenItems());
        Assert.Equal(("party 13/45", (DateOnly?)null), (item.Title, item.DueDate));
        Assert.Contains("Added party 13/45 to To do", Reply(outcome));
        Assert.Equal(LocalCaptureParser.DateHint, outcome.Answer);
    }

    [Fact]
    public async Task A_repeat_on_several_days_is_kept_as_typed_with_the_hint()
    {
        var outcome = await Say("gym every monday and wednesday");

        Assert.Equal("gym every monday and wednesday", Assert.Single(_database.GetOpenItems()).Title);
        Assert.Equal(LocalCaptureParser.RepeatDaysHint, outcome.Answer);
    }

    [Fact]
    public async Task A_repeat_on_the_31st_stays_the_31st_after_a_short_month()
    {
        await Say("pay the made up club on the 31st of each month");

        var item = Assert.Single(_database.GetOpenItems());
        Assert.Equal((new DateOnly(2026, 11, 30), 31), (item.DueDate, item.Recurs!.DayOfMonth));
        Assert.Equal(new DateOnly(2026, 12, 31), item.Recurs.Next(item.DueDate!.Value, item.DueDate.Value));
    }

    [Fact]
    public async Task Something_to_buy_goes_to_shopping()
    {
        var outcome = await Say("buy milk");

        Assert.Equal(ItemKind.Shopping, Assert.Single(_database.GetOpenItems()).Kind);
        Assert.Equal("Added milk to Shopping", Reply(outcome));
    }

    // 2. Changes

    [Theory]
    [InlineData("done paper")]
    [InlineData("I finished the paper")]
    [InlineData("I did paper #2.")]
    public async Task Done_marks_the_one_open_item_it_names_and_can_be_undone(string text)
    {
        Add("Paper #2");
        Add("Call the bank");

        var outcome = await Say(text);

        Assert.Equal("Finished Paper #2", Reply(outcome));
        Assert.Equal("Call the bank", Assert.Single(_database.GetOpenItems()).Title);
        var entry = Assert.Single(_database.GetHistory(), entry => entry.Title == "Paper #2");
        Assert.Equal(HistoryAction.Done, entry.Action);
        Assert.True(_database.ChangeItem(new ItemChange(entry.Source, entry.ItemId, ChangeAction.Reopen), Now).Applied);
        Assert.Contains(_database.GetOpenItems(), item => item.Title == "Paper #2");
    }

    [Fact]
    public async Task Done_naming_several_items_or_none_is_added_with_the_line()
    {
        Add("Paper #2");
        Add("Paper #3");

        var several = await Say("done paper");
        var none = await Say("finished laundry");

        Assert.Equal(CaptureService.ChangeNeedsAi, several.Answer);
        Assert.Equal(CaptureService.ChangeNeedsAi, none.Answer);
        Assert.Equal(["Paper #2", "Paper #3", "Done paper", "Finished laundry"], _database.GetOpenItems().Select(item => item.Title));
    }

    [Fact]
    public async Task Another_change_to_an_open_item_is_added_with_the_line_but_a_plain_task_has_none()
    {
        Add("Midterm");

        Assert.Equal(CaptureService.ChangeNeedsAi, (await Say("move the midterm to friday")).Answer);
        Assert.Null((await Say("move the boxes")).Answer);
        Assert.Equal(3, _database.GetOpenItems().Count);
    }

    [Fact]
    public async Task Break_down_where_no_box_can_open_says_where_to_type_the_steps_and_adds_nothing()
    {
        Add("Paper #2");

        Assert.Equal(CaptureService.StepsByHand("Paper #2"), (await Say("break down Paper #2")).Answer);
        Assert.Single(_database.GetOpenItems());
    }

    [Theory]
    [InlineData("done")]
    [InlineData("yes")]
    [InlineData("not now")]
    public async Task A_bare_reply_with_nothing_to_answer_is_not_added_as_a_task(string text)
    {
        Assert.Equal(CaptureService.NothingToAnswer, (await Say(text)).Answer);
        Assert.Empty(_database.GetOpenItems());
    }

    // 3. Questions

    private sealed class FakeCalendar(string body) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(System.Net.HttpStatusCode.OK) { Content = new StringContent(body) });
    }

    [Fact]
    public async Task A_question_finds_a_calendar_event_that_is_not_on_to_do()
    {
        // Far enough off that To do doesn't list it yet, so only Week has it.
        var day = DateTime.Today.AddDays(40);
        var id = _database.AddCalendar("Made-up calendar", "https://example.test/made-up.ics", null, DateTime.Now);
        var events = $"BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nDTSTART;VALUE=DATE:{day:yyyyMMdd}\r\nDTEND;VALUE=DATE:{day.AddDays(1):yyyyMMdd}\r\nUID:made-up-zine-fair\r\nSUMMARY:Made-up zine fair\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
        await new Waypoint.Core.Calendar.CalendarLinkSync(new HttpClient(new FakeCalendar(events)), _database, readTime: TestLimits.CalendarRead).RefreshAsync(id);

        var outcome = await Say("when is the zine fair?");

        Assert.StartsWith("- Made-up zine fair (Week, ", outcome.Answer);
        Assert.EndsWith(CaptureService.MatchesOnly, outcome.Answer);
    }

    [Fact]
    public async Task A_question_shows_what_find_has_and_the_line()
    {
        Add("Made up recital", new DateOnly(2026, 11, 20));

        var outcome = await Say("when is the recital?");

        Assert.Equal($"- Made up recital (To do, Nov 20)\n{CaptureService.MatchesOnly}", outcome.Answer);
        Assert.Single(_database.GetOpenItems());
    }

    [Fact]
    public async Task A_question_shows_five_at_most()
    {
        for (var week = 1; week <= 7; week++)
        {
            Add($"Recital practice {week}");
        }

        Assert.Equal(5, (await Say("what about recital practice?")).Answer!.Split('\n').Count(line => line.StartsWith("- ", StringComparison.Ordinal)));
    }

    [Fact]
    public async Task A_question_with_nothing_holding_every_word_shows_the_closest()
    {
        Add("Renew passport");

        Assert.Contains("- Renew passport", (await Say("where did I leave my passport?")).Answer);
    }

    [Fact]
    public async Task A_question_nothing_matches_says_so()
    {
        Assert.Equal(CaptureService.NoMatches, (await Say("where is the made up umbrella?")).Answer);
        Assert.Empty(_database.GetOpenItems());
    }

    [Fact]
    public async Task Text_that_only_starts_like_a_question_is_kept_when_nothing_matches()
    {
        await Say("when I get home call the bank");

        Assert.Equal("When I get home call the bank", Assert.Single(_database.GetOpenItems()).Title);
    }

    [Fact]
    public async Task What_next_names_the_next_thing_and_a_dose_that_is_not_marked_says_so()
    {
        Add("Paper #2", new DateOnly(2026, 11, 3));

        Assert.Equal("Next: Paper #2 (Tomorrow).", (await Say("What do I do now?")).Answer);
        Assert.Equal(CaptureService.NoSuchDose, (await Say("did I take my vitamin?")).Answer);
    }

    // 4. Money

    [Theory]
    [InlineData("$12 lunch", 1200, "Lunch")]
    [InlineData("12.50 gas", 1250, "Gas")]
    [InlineData("spent 12 on lunch", 1200, "Lunch")]
    public async Task Money_spent_is_added_with_no_category(string text, long cents, string title)
    {
        var outcome = await Say(text);

        var spent = Assert.Single(_database.GetSpending(new DateOnly(2026, 11, 1), new DateOnly(2026, 11, 30)));
        Assert.Equal((title, cents, new DateOnly(2026, 11, 2), BudgetMath.UncategorizedLabel), (spent.Title, spent.AmountCents, spent.Date, spent.Category));
        Assert.Contains($"at {title} to Budget", Reply(outcome));
    }

    [Fact]
    public async Task An_amount_past_the_limit_is_kept_as_text()
    {
        await Say("$99999999999999999 lunch");

        Assert.Equal(("$99999999999999999 lunch", ItemKind.Task), (_database.GetOpenItems().Single().Title, _database.GetOpenItems().Single().Kind));
    }

    [Fact]
    public async Task Budget_questions_are_answered_from_the_saved_figures()
    {
        _database.ApplyBudgetOp(new BudgetOp(BudgetOpKind.AddAccount, "Checking", 40000, nameof(AccountKind.Checking)), DateOnly.FromDateTime(Now));

        Assert.Equal(_database.CheckAffordable(6500, null, DateOnly.FromDateTime(Now)).Text, (await Say("can I afford $65?")).Answer);
        Assert.Contains("$400.00", (await Say("how much money do I have?")).Answer);
    }

    [Theory]
    [InlineData("can I afford $65", 6500L, null)]
    [InlineData("Can I spend 40 on lunch?", 4000L, null)]
    [InlineData("can I spend $30 on chem supplies?", 3000L, null)]
    [InlineData("can I spend any money this week?", null, null)]
    [InlineData("can I still spend?", null, null)]
    [InlineData("can I afford 2 tickets at $40?", 4000L, null)]
    [InlineData("can I afford 2 tickets?", null, null)]
    [InlineData("can I afford $65 on my Fabrikam card?", 6500L, "Fabrikam")]
    public void What_can_be_afforded_is_read_with_its_price(string text, long? cents, string? card) =>
        Assert.Equal(new FigureQuestion(true, cents, card), LocalCaptureExtras.ReadFigureQuestion(text));

    [Theory]
    [InlineData("can I move the dentist?")]
    [InlineData("what's due friday?")]
    [InlineData("how much reading is left?")]
    [InlineData("balance the made up books")]
    [InlineData("How much time can I spend on the essay tonight?")]
    [InlineData("how much more time can I spend on this?")]
    [InlineData("Can I spend 30 minutes on chem before bed?")]
    [InlineData("can I spend the weekend at home?")]
    [InlineData("how many hours can I spend on the lab?")]
    public void Anything_else_is_not_a_budget_question(string text) => Assert.Null(LocalCaptureExtras.ReadFigureQuestion(text));

    [Theory]
    [InlineData("how much can I spend this week?")]
    [InlineData("how much money do I have?")]
    [InlineData("what's my checking balance?")]
    [InlineData("what's safe to spend today?")]
    public void A_question_about_money_still_is(string text) => Assert.Equal(new FigureQuestion(false), LocalCaptureExtras.ReadFigureQuestion(text));

    // 6. Files

    [Fact]
    public async Task A_dropped_file_becomes_a_note_with_its_text()
    {
        var service = Service();
        service.CaptureFile(new FileText("made-up-syllabus.txt", "Week 1: lanterns\nWeek 2: kites"));
        await service.ProcessPendingAsync();

        Assert.Empty(_database.GetPendingCaptures());
        var note = Assert.Single(_database.GetNotes());
        Assert.Equal(("File: made-up-syllabus.txt", "Week 1: lanterns\nWeek 2: kites"), (note.Title, note.Body));
        Assert.Equal("Kept made-up-syllabus.txt in Notes with its text.", Assert.Single(_outcomes).Answer);
    }

    [Fact]
    public async Task A_pay_calendar_is_still_read_here()
    {
        _database.AddScheduledItem(new ScheduledItem("Paycheck", 85000, [10, 25], true));
        var service = Service();
        service.CaptureFile(new FileText("pay.txt", "Payday\nNovember 4, 2026\nNovember 18, 2026\nDecember 2, 2026\nDecember 16, 2026\nJanuary 6, 2027\nJanuary 20, 2027\n"));
        await service.ProcessPendingAsync();

        Assert.Empty(_database.GetPendingCaptures());
        Assert.NotNull(_database.GetPayProposal(Now));
    }

    // A call that fails, against AI that's off

    [Fact]
    public async Task A_failed_or_declined_call_still_waits_and_turning_ai_off_then_reads_it()
    {
        var sorter = new Switched { On = true, Sort = () => throw new InvalidOperationException("offline") };
        var service = Service(sorter);
        service.Capture("dentist tomorrow at 3", new DateTimeOffset(Now));
        await service.ProcessPendingAsync();
        Assert.Single(_database.GetPendingCaptures());
        Assert.Equal("offline", service.LastError);

        sorter.Sort = () => null;
        await service.ProcessPendingAsync();
        Assert.Single(_database.GetPendingCaptures());
        Assert.Equal(2, sorter.Calls);
        Assert.Empty(_outcomes);

        sorter.On = false;
        await service.ProcessPendingAsync();
        Assert.Empty(_database.GetPendingCaptures());
        Assert.Null(service.LastError);
        Assert.Equal("Dentist", Assert.Single(_database.GetOpenItems()).Title);
    }

    [Fact]
    public async Task The_real_sorter_waits_for_a_provider_that_cannot_be_made_but_not_for_ai_that_is_off()
    {
        var service = Service(new AiSorter(new AiGate(_database, new NoRunner())));
        AiSettingsStore.Save(_database, new AiSettings { Enabled = true, Provider = AiProviderKind.Anthropic, Features = AiSettings.DefaultFeatures });
        service.Capture("the shed key is with the neighbor", new DateTimeOffset(Now));
        await service.ProcessPendingAsync();
        Assert.Single(_database.GetPendingCaptures());

        AiSettingsStore.Save(_database, new AiSettings { Enabled = true, Provider = AiProviderKind.Anthropic, Features = new HashSet<AiFeature> { AiFeature.Money } });
        await service.ProcessPendingAsync();
        Assert.Empty(_database.GetPendingCaptures());
    }

    private sealed class NoRunner : IAiRunnerFactory
    {
        public IAiRunner? Create(AiSettings settings) => null;
    }

    // Captures stuck from before

    [Fact]
    public async Task Stuck_captures_are_read_as_of_when_they_were_written_and_answered_once()
    {
        var then = new DateTime(2026, 10, 12, 9, 0, 0);
        Waiting("dentist tomorrow at 3", then);
        Waiting("water the plants every day at 8", then);
        Waiting("$12 lunch", then);
        Waiting("party 13/45", then);
        Waiting("where is the umbrella?", then);
        var service = Service();

        await service.ProcessPendingAsync();

        Assert.Empty(_database.GetPendingCaptures());
        var open = _database.GetOpenItems();
        Assert.Equal(new DateOnly(2026, 10, 13), open.Single(item => item.Title == "Dentist").DueDate);
        Assert.Equal(new DateOnly(2026, 11, 3), open.Single(item => item.Title == "Water the plants").DueDate);
        Assert.Contains(open, item => item.Title == "party 13/45");
        Assert.Equal(new DateOnly(2026, 10, 12), Assert.Single(_database.GetSpending(new DateOnly(2026, 10, 1), new DateOnly(2026, 11, 30))).Date);
        Assert.Equal("where is the umbrella?", Assert.Single(_database.GetNotes()).Title);

        // Nothing whose time has gone pops up now, and there's one answer for all five.
        Assert.Empty(_database.GetDueReminders(Now));
        var said = Reply(Assert.Single(_outcomes));
        Assert.StartsWith("5 messages from earlier were still waiting:\n- Added Dentist to To do", said);
        Assert.Equal(6, said.Split('\n').Length);
    }

    [Fact]
    public async Task Stuck_discord_captures_get_one_reply_and_one_alone_gets_its_own()
    {
        var then = new DateTime(2026, 10, 12, 9, 0, 0);
        for (var number = 1; number <= 12; number++)
        {
            Waiting($"call made up shop {number}", then, CaptureOrigin.Discord);
        }

        Waiting("renew passport", then);
        await Service().ProcessPendingAsync();

        Assert.Equal(13, _database.GetOpenItems().Count);
        var discord = Assert.Single(_outcomes, outcome => outcome.Origin == CaptureOrigin.Discord);
        Assert.EndsWith("\nand 2 more", Reply(discord));
        Assert.Null(discord.CaptureId);
        Assert.Equal("Added Renew passport to To do, with no date", Reply(Assert.Single(_outcomes, outcome => outcome.Origin == CaptureOrigin.App)));
    }

    [Fact]
    public async Task A_stuck_done_never_finishes_something_added_since_or_todays_repeat()
    {
        var then = new DateTime(2026, 10, 12, 9, 0, 0);
        Add("Essay draft", at: then.AddDays(-1));
        Waiting("done essay", then);
        Waiting("done paper", then);
        Waiting("done vitamins", then);
        Add("Paper #3", at: Now.AddDays(-1));
        _database.CompleteCapture(_database.AddCapture("vitamins", new DateTimeOffset(then.AddDays(-2))), [new SortedItem(ItemKind.Reminder, "Vitamins", new DateOnly(2026, 11, 2), null, new TimeOnly(8, 0), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true)]);

        await Service().ProcessPendingAsync();

        var open = _database.GetOpenItems().Select(item => item.Title).ToList();
        Assert.DoesNotContain("Essay draft", open);
        Assert.Contains("Paper #3", open);
        Assert.Contains("Done paper", open);
        Assert.Contains("Done vitamins", open);
        Assert.Empty(_database.GetDoses().Single().Taken);
    }

    [Fact]
    public async Task With_ai_on_stuck_captures_are_sorted_and_answered_one_by_one_as_before()
    {
        Waiting("one", Now.AddDays(-3));
        Waiting("two", Now.AddDays(-3));
        var sorter = new Switched { On = true, Sort = () => new CaptureResult([new SortedItem(ItemKind.Task, "Sorted", null, null)]) };

        await Service(sorter).ProcessPendingAsync();

        Assert.Equal(2, sorter.Calls);
        Assert.Equal(2, _outcomes.Count);
        Assert.All(_outcomes, outcome => Assert.NotNull(outcome.CaptureId));
    }
}
