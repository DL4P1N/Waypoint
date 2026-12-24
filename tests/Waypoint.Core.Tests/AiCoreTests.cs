using System.Text.Json;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Ai;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;
using Waypoint.Core.Files;
using Waypoint.Core.Notes;

namespace Waypoint.Core.Tests;

/// <summary>The shared AI layer: the gate, the one-time switch-on, the retry-once guard, settings and keys.</summary>
public sealed class AiCoreTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 11, 2, 10, 0, 0);

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-ai-{Guid.NewGuid():N}");
    private readonly WaypointDatabase _database;

    public AiCoreTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    /// <summary>Answers each call with the next reply, as JSON text, and keeps every request it gets.</summary>
    private sealed class ScriptedRunner(params string[] replies) : IAiRunner
    {
        public List<AiRequest> Requests { get; } = [];

        public Exception? Throw { get; set; }

        public AiProviderKind Kind => AiProviderKind.ClaudeCli;

        public Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken)
        {
            Requests.Add(request);
            if (Throw is { } problem)
            {
                throw problem;
            }

            var reply = replies[Math.Min(Requests.Count, replies.Length) - 1];
            if (reply == "no answer")
            {
                throw new AiInvalidReplyException("there was no JSON answer");
            }

            using var document = JsonDocument.Parse(reply);
            return Task.FromResult(new AiReply(document.RootElement.Clone(), "test-model", new AiUsage(100, 20)));
        }
    }

    private sealed class OneRunner(IAiRunner runner) : IAiRunnerFactory
    {
        public List<AiSettings> Asked { get; } = [];

        public IAiRunner? Create(AiSettings settings)
        {
            Asked.Add(settings);
            return runner;
        }
    }

    /// <summary>Plain files in the test folder, standing in for the encrypted store.</summary>
    private sealed class PlainTokens(string path) : ITokenStore
    {
        public string? Load() => File.Exists(path) ? File.ReadAllText(path) : null;

        public void Save(string token) => File.WriteAllText(path, token);
    }

    private void TurnOn(params AiFeature[] features) =>
        AiSettingsStore.Save(_database, new AiSettings
        {
            Enabled = true,
            Provider = AiProviderKind.ClaudeCli,
            Features = features.Length > 0 ? features.ToHashSet() : AiSettings.DefaultFeatures,
        });

    private AiGate Gate(IAiRunner runner) => new(_database, new OneRunner(runner), () => Now);

    private static AiRequest Request(string input = "dentist tomorrow") => new(AiFeature.Ask, "system", input, """{"type":"object"}""", AiSize.Quick);

    // The gate

    [Fact]
    public void A_new_install_has_ai_off_for_every_feature()
    {
        AiSwitchOn.RunOnce(_database);
        var gate = Gate(new ScriptedRunner("{}"));

        Assert.All(Enum.GetValues<AiFeature>(), feature => Assert.Null(gate.For(feature)));
        Assert.False(gate.Settings.Enabled);
        Assert.Null(_database.GetPreference(AiSettingsStore.EnabledKey));
        Assert.False(gate.SharesBudgetNumbers);
    }

    [Fact]
    public void Turned_on_the_gate_opens_only_for_ticked_features()
    {
        TurnOn();
        var gate = Gate(new ScriptedRunner("{}"));

        Assert.NotNull(gate.For(AiFeature.Ask));
        Assert.NotNull(gate.For(AiFeature.Notes));
        Assert.Null(gate.For(AiFeature.Nudges));
        Assert.Null(gate.For(AiFeature.MorningPlan));
        Assert.False(gate.SharesBudgetNumbers);
    }

    [Fact]
    public void Turning_ai_off_or_picking_no_provider_closes_the_gate_on_the_next_call()
    {
        TurnOn();
        var gate = Gate(new ScriptedRunner("{}"));
        Assert.NotNull(gate.For(AiFeature.Ask));

        _database.SetPreference(AiSettingsStore.EnabledKey, "false");
        Assert.Null(gate.For(AiFeature.Ask));

        _database.SetPreference(AiSettingsStore.EnabledKey, "true");
        _database.SetPreference(AiSettingsStore.ProviderKey, "");
        Assert.Null(gate.For(AiFeature.Ask));
    }

    [Fact]
    public async Task The_gated_runner_says_ai_is_off_and_never_calls_the_provider()
    {
        var runner = new ScriptedRunner("{}");
        var gate = Gate(runner);

        var off = await Assert.ThrowsAsync<AiOffException>(() => gate.Runner.RunAsync(Request() with { Feature = AiFeature.Notes }, CancellationToken.None));

        Assert.Equal(AiFeature.Notes, off.Feature);
        Assert.Empty(runner.Requests);
        Assert.Equal("AI is off for this. It can be turned on in Settings > AI.", PlainProblem.Describe(off));
    }

    [Fact]
    public async Task The_gated_runner_passes_calls_through_when_on_and_counts_the_tokens()
    {
        TurnOn();
        var runner = new ScriptedRunner("""{"notes":"# Cells"}""");
        var gate = Gate(runner);

        var reply = await gate.Runner.RunAsync(Request() with { Feature = AiFeature.Notes }, CancellationToken.None);
        await gate.Runner.RunAsync(Request() with { Feature = AiFeature.Notes }, CancellationToken.None);

        Assert.Equal("# Cells", reply.Json.GetProperty("notes").GetString());
        Assert.Equal(new AiUsage(200, 40), AiSettingsStore.GetUsage(_database, AiProviderKind.ClaudeCli, Now));
        Assert.Equal(new AiUsage(0, 0), AiSettingsStore.GetUsage(_database, AiProviderKind.ClaudeCli, Now.AddMonths(1)));
    }

    [Fact]
    public async Task With_ai_off_a_capture_is_read_the_plain_way_without_a_call()
    {
        var runner = new ScriptedRunner("""{"items":[]}""");
        var service = new CaptureService(_database, new AiSorter(Gate(runner)));

        service.Capture("dentist tomorrow at 3");
        await service.ProcessPendingAsync();

        Assert.Empty(runner.Requests);
        Assert.Empty(_database.GetPendingCaptures());
        Assert.Equal("Dentist", _database.GetOpenItems().Single().Title);
        Assert.Null(service.LastError);
    }

    [Fact]
    public async Task With_ai_on_the_sorter_sorts_through_the_runner_as_before()
    {
        TurnOn();
        var runner = new ScriptedRunner("""{"items":[{"kind":"shopping","title":"shampoo","due_date":null,"amount_cents":null}],"changes":[],"answer":null}""");
        var service = new CaptureService(_database, new AiSorter(Gate(runner)));

        service.Capture("buy shampoo");
        await service.ProcessPendingAsync();

        var request = Assert.Single(runner.Requests);
        Assert.Equal(AiFeature.Ask, request.Feature);
        Assert.Equal(AiSize.Quick, request.Size);
        Assert.Equal(AiSorter.SystemPromptWithoutNumbers, request.SystemPrompt);
        Assert.Equal(AiSorter.Schema, request.Schema);
        Assert.EndsWith("<note>\nbuy shampoo\n</note>", request.Input);
        Assert.Empty(_database.GetPendingCaptures());
        Assert.Contains(_database.GetOpenItems(), item => item.Title == "shampoo");
    }

    [Fact]
    public async Task Each_capture_asks_the_gate_for_its_own_feature()
    {
        TurnOn(AiFeature.Ask);
        var runner = new ScriptedRunner("""{"items":[]}""");
        var sorter = new AiSorter(Gate(runner));
        var context = new AssistantContext(Now, [], []);

        Assert.Equal(AiFeature.Sessions, AiSorter.FeatureFor("break down Paper #2", context));
        Assert.Equal(AiFeature.Sessions, AiSorter.FeatureFor("I can't start", context));
        Assert.Equal(AiFeature.Ask, AiSorter.FeatureFor("$12 lunch", context));

        // A file's own words never say what to do, so it's Ask's tick that lets one go, and not Start with me's.
        var syllabus = FileNote.Wrap("made-up syllabus.txt", "Students cannot start the exam late. Help me start.");
        Assert.Equal(AiFeature.Ask, AiSorter.FeatureFor(syllabus, context));
        Assert.Equal(AiFeature.Sessions, AiSorter.FeatureFor("A file named x is open and I can't start", context));

        Assert.Null(await sorter.SortAsync("break down Paper #2", Now, context));
        Assert.NotNull(await sorter.SortAsync("buy milk", Now, context));
        Assert.Single(runner.Requests);
    }

    private static AssistantContext FullContext() => MoneyContext() with
    {
        OpenItems =
        [
            new StoredItem(1, ItemKind.Task, "Water the ferns", null, null, false),
            new StoredItem(8, ItemKind.Deadline, "Kite essay", new DateOnly(2026, 11, 9), null, false),
            new StoredItem(9, ItemKind.Task, "Outline the essay", null, null, false, ParentRef: "item:8"),
            new StoredItem(5, ItemKind.Expense, "Typed Noodles", new DateOnly(2026, 11, 2), 4321, false),
        ],
        Lists = ["Packing"],
        EditedNotes = [new NoteDetail(20, "Private thoughts", "Nobody else's business", null, Now)],
        Activation = new ActivationSession(1, "item:1", "Water the ferns", "Fill the can", SessionStatus.Active, Now, null, null, null, "typed", null, [], null, 0),
    };

    [Theory]
    [InlineData("break down Kite essay", "Kite essay")]
    [InlineData("break down my essay about kites", "Kite essay")]
    [InlineData("smaller", null)]
    [InlineData("I can't start the essay", "Kite essay")]
    public async Task With_ask_unticked_a_session_sends_only_its_item_and_what_is_being_worked_on(string text, string? about)
    {
        TurnOn(AiFeature.Sessions, AiFeature.Money);
        var runner = new ScriptedRunner("""{"items":[],"changes":[{"ref":"item:9","action":"done"},{"ref":"item:1","action":"done"}]}""");
        var context = FullContext();

        var result = await new AiSorter(Gate(runner)).SortAsync(text, Now, context);

        var input = Assert.Single(runner.Requests).Input;
        Assert.Contains("Water the ferns", input);
        Assert.Contains("Fill the can", input);
        if (about is not null)
        {
            Assert.Contains($"\"title\":\"{about}\"", input);
        }
        else
        {
            Assert.DoesNotContain("Kite essay", input);
        }

        foreach (var other in new[] { "Outline the essay", "Typed Noodles", "Fold the kite", "Packing", "Private thoughts", "Budget categories", "Safe to spend", "remind me about the ferns", "Lantern" })
        {
            Assert.DoesNotContain(other, input);
        }

        // It can't change something it wasn't shown.
        Assert.DoesNotContain(result!.Changes ?? [], change => change.ItemId == 9);
    }

    [Fact]
    public async Task With_ask_ticked_a_session_is_sent_the_list_as_before()
    {
        TurnOn(AiFeature.Sessions, AiFeature.Ask);
        var runner = new ScriptedRunner("""{"items":[]}""");
        var context = FullContext();

        await new AiSorter(Gate(runner)).SortAsync("break down Kite essay", Now, context);

        Assert.Equal(AiSorter.BuildPrompt("break down Kite essay", Now, context, withMoney: false, withNumbers: false), Assert.Single(runner.Requests).Input);
    }

    [Fact]
    public async Task With_money_unticked_no_money_is_sent_and_none_in_the_reply_is_kept()
    {
        TurnOn(AiFeature.Ask);
        // Expenses and money ops are out of the schema, so a reply can't hold them. The parts it still can are dropped.
        var runner = new ScriptedRunner("""
            {"items":[{"kind":"task","title":"call mom","due_date":null,"amount_cents":null}],
             "changes":[],"answer":null,"monthly_budget_cents":50000,
             "budget_ops":[{"op":"set_cap","name":"Food","amount_cents":20000,"category":null,"hours":null,"reason":null}],
             "ops":[{"op":"list_add","name":"Shopping","text":null,"next":null,"account":null,"entries":["milk"],"amount_cents":null,"at":null,"until":null}]}
            """);
        var sorter = new AiSorter(Gate(runner));
        var context = MoneyContext();

        var result = await sorter.SortAsync("$12 lunch, call mom, add milk", Now, context);

        var request = Assert.Single(runner.Requests);
        AssertNoNumbers(request.Input);
        Assert.DoesNotContain("Wants", request.Input);
        Assert.DoesNotContain("Typed Noodles", request.Input);
        Assert.Equal(AiFeature.Ask, request.Feature);
        Assert.DoesNotContain("Budget categories", request.Input);
        Assert.DoesNotContain("Made up note about money", request.Input);
        Assert.DoesNotContain("Safe to spend", request.Input);
        Assert.DoesNotContain("\"expense\"", request.Schema);
        Assert.DoesNotContain("\"bill_set\"", request.Schema);
        Assert.Contains("\"list_add\"", request.Schema);
        Assert.Equal(["call mom"], result!.Items.Select(item => item.Title));
        Assert.Null(result.MonthlyBudgetCents);
        Assert.Empty(result.BudgetOps ?? []);
        Assert.Equal([AssistantOpKind.ListAdd], (result.Ops ?? []).Select(op => op.Kind));

        // Anything about money that came some other way is dropped too.
        var leftover = AiSorter.WithoutMoney(new CaptureResult(
            [new SortedItem(ItemKind.Expense, "lunch", null, 1200), new SortedItem(ItemKind.Task, "call mom", null, null)],
            Ops: [new AssistantOp(AssistantOpKind.BillSet, "Rent", AmountCents: 90000), new AssistantOp(AssistantOpKind.ListAdd, "Shopping", Entries: ["milk"])]));
        Assert.Equal(["call mom"], leftover.Items.Select(item => item.Title));
        Assert.Equal([AssistantOpKind.ListAdd], leftover.Ops!.Select(op => op.Kind));

        // Ticked, money goes as before.
        TurnOn(AiFeature.Ask, AiFeature.Money);
        await sorter.SortAsync("$12 lunch", Now, context);
        Assert.Equal(AiSorter.Schema, runner.Requests[^1].Schema);
        Assert.Contains("Budget categories: Food, Wants", runner.Requests[^1].Input);
    }

    /// <summary>Everything about money the sorter can be shown, all made up, beside a task and a chat that aren't.</summary>
    private static AssistantContext MoneyContext() => new(
        Now,
        [
            new StoredItem(1, ItemKind.Task, "Water the ferns", null, null, false),
            new StoredItem(2, ItemKind.Expense, "Made Up Diner", new DateOnly(2026, 11, 1), 1234, false, Account: "Lantern Card"),
            new StoredItem(5, ItemKind.Expense, "Typed Noodles", new DateOnly(2026, 11, 2), 4321, false),
            new StoredItem(6, ItemKind.Expense, "Old Kiosk", new DateOnly(2026, 10, 1), 8765, false),
            new StoredItem(7, ItemKind.Reminder, "Call the landlord", null, 9999, false, Account: "Lantern Card"),
        ],
        [
            new StoredItem(3, ItemKind.Task, "Fold the kite", null, null, true),
            new StoredItem(4, ItemKind.Expense, "Pretend Grocer", new DateOnly(2026, 11, 2), 5678, true, Account: "Lantern Card"),
        ],
        SafeToSpendCents: 4000,
        Categories: ["Food", "Wants"],
        Accounts: ["Lantern Card"],
        MoneyNotes: ["Made up note about money"],
        Conversation:
        [
            new Exchange(Now, "what is lantern card at", "Lantern Card: $321.45 as of Nov 1", []),
            new Exchange(Now, "that one was a gift", "Marked it one time", ["item:4"]),
            new Exchange(Now, "pretend grocer again", "Noted", []),
            new Exchange(Now, "remind me about the ferns", "Added Water the ferns to To do", ["item:1"]),
        ],
        WaitingRepayments: [new PaymentAppRepayment("made-up-1", "Invented Friend", 2200, "tacos", DateOnly.FromDateTime(Now))],
        Balances: ["Lantern Card: $321.45"]);

    private static void AssertNoNumbers(string input)
    {
        foreach (var leak in new[] { "Made Up Diner", "Pretend Grocer", "pretend grocer", "12.34", "56.78", "Lantern", "lantern", "321", "Made up note about money", "Safe to spend", "that one was a gift", "Invented Friend", "22.00", "43.21", "4321", "Old Kiosk", "99.99", "9999" })
        {
            Assert.DoesNotContain(leak, input);
        }

        Assert.Contains("Water the ferns", input);
        Assert.Contains("Fold the kite", input);
        Assert.Contains("remind me about the ferns", input);
    }

    [Fact]
    public async Task With_budget_numbers_not_shared_only_category_names_go_and_shared_everything_does()
    {
        TurnOn(AiFeature.Ask, AiFeature.Money);
        var runner = new ScriptedRunner("""{"items":[],"changes":[],"answer":null}""");
        var sorter = new AiSorter(Gate(runner));

        await sorter.SortAsync("call mom", Now, MoneyContext());

        AssertNoNumbers(runner.Requests[^1].Input);
        Assert.Contains("Budget categories: Food, Wants", runner.Requests[^1].Input);
        Assert.Contains("Typed Noodles", runner.Requests[^1].Input);
        Assert.Equal(AiSorter.SystemPromptWithoutNumbers, runner.Requests[^1].SystemPrompt);

        AiSettingsStore.Save(_database, AiSettingsStore.Load(_database) with { ShareBudgetNumbers = true });
        await sorter.SortAsync("call mom", Now, MoneyContext());

        var shared = runner.Requests[^1];
        Assert.Equal(AiSorter.SystemPrompt, shared.SystemPrompt);
        Assert.Equal(AiSorter.BuildPrompt("call mom", Now, MoneyContext()), shared.Input);
        Assert.Contains("Safe to spend", shared.Input);
        Assert.Contains("Made Up Diner", shared.Input);
        Assert.Contains("Pretend Grocer", shared.Input);
        Assert.Contains("Lantern Card: $321.45 as of Nov 1", shared.Input);
        Assert.Contains("Invented Friend", shared.Input);
    }

    /// <summary>
    /// A field added to what the sorter is shown fails here until it's put in one of these lists, and, if it's about
    /// money, filled in <see cref="MoneyContext"/> and left out by AiSorter.WithoutNumbers.
    /// </summary>
    [Fact]
    public void Every_field_the_sorter_is_shown_is_known_to_be_about_money_or_not()
    {
        string[] money = ["SafeToSpendCents", "Categories", "Accounts", "MoneyNotes", "WaitingRepayments", "Balances"];
        string[] mixed = ["OpenItems", "RecentlyFinished", "Conversation"];
        string[] other = ["About", "Now", "NextClass", "Bedtime", "Lists", "Activation", "WaitingHandoff", "NextShift", "EditedNotes", "Waiting"];

        var fields = typeof(AssistantContext).GetProperties().ToDictionary(field => field.Name);

        Assert.Equal(money.Concat(mixed).Concat(other).Order(), fields.Keys.Order());
        Assert.All(money, name => Assert.NotNull(fields[name].GetValue(MoneyContext())));
    }

    [Theory]
    [InlineData(true, false)]
    [InlineData(false, true)]
    public async Task With_numbers_not_shared_a_question_about_them_is_answered_here_without_a_call(bool money, bool share)
    {
        TurnOn(money ? [AiFeature.Ask, AiFeature.Money] : [AiFeature.Ask]);
        AiSettingsStore.Save(_database, AiSettingsStore.Load(_database) with { ShareBudgetNumbers = share });
        var runner = new ScriptedRunner("""{"items":[],"changes":[],"answer":"Made up by AI"}""");
        var service = new CaptureService(_database, new AiSorter(Gate(runner)), clock: () => Now);
        var answers = new List<string?>();
        service.Sorted += outcome => answers.Add(outcome.Answer);

        service.Capture("can I afford this?");
        service.Capture("can I afford $65?");
        service.Capture("what's my checking balance?");
        await service.ProcessPendingAsync();

        Assert.Empty(runner.Requests);
        Assert.Equal([CaptureService.AskWithPrice, CaptureService.NoBalance, CaptureService.NoBalance], answers);
        Assert.Empty(_database.GetOpenItems());
    }

    [Fact]
    public async Task With_numbers_shared_a_question_about_them_goes_to_ai_as_before()
    {
        TurnOn(AiFeature.Ask, AiFeature.Money);
        AiSettingsStore.Save(_database, AiSettingsStore.Load(_database) with { ShareBudgetNumbers = true });
        var runner = new ScriptedRunner("""{"items":[],"changes":[],"answer":"From AI"}""");
        var service = new CaptureService(_database, new AiSorter(Gate(runner)), clock: () => Now);

        service.Capture("can I afford $65?");
        await service.ProcessPendingAsync();

        Assert.Single(runner.Requests);
    }

    [Fact]
    public async Task With_money_unticked_a_purchase_is_read_the_plain_way_and_the_rest_still_goes_to_ai()
    {
        TurnOn(AiFeature.Ask);
        var runner = new ScriptedRunner("""{"items":[{"kind":"task","title":"call mom","due_date":null,"amount_cents":null}],"changes":[],"answer":null}""");
        var service = new CaptureService(_database, new AiSorter(Gate(runner)));

        service.Capture("$12 lunch");
        await service.ProcessPendingAsync();
        Assert.Empty(runner.Requests);
        Assert.Contains(_database.GetOpenItems(), item => item is { Kind: ItemKind.Expense, AmountCents: 1200 });

        service.Capture("call mom");
        await service.ProcessPendingAsync();
        Assert.DoesNotContain("Lunch", Assert.Single(runner.Requests).Input);
    }

    [Fact]
    public async Task Nudges_are_planned_only_when_ticked()
    {
        TurnOn();
        var runner = new ScriptedRunner("""{"plans":[]}""");
        var sorter = new AiSorter(Gate(runner));

        Assert.Null(await sorter.PlanAsync([], Now, null));
        Assert.Empty(runner.Requests);

        TurnOn(AiFeature.Nudges);
        Assert.NotNull(await sorter.PlanAsync([], Now, null));
        Assert.Equal(AiFeature.Nudges, Assert.Single(runner.Requests).Feature);
    }

    [Fact]
    public async Task Notes_are_written_through_the_gate_as_a_writing_call()
    {
        TurnOn();
        var runner = new ScriptedRunner("""{"notes":"# Cells\n- The unit of life","suggestions":[]}""");
        var writer = new NoteWriter(Gate(runner).Runner);

        var written = await writer.WriteAsync([new NoteSource(1, 1, "file", "cells.txt", "Cells are the unit of life.", null, Now)], new NoteWriteContext("BIO 101", null, Now));

        Assert.Equal("# Cells\n- The unit of life", written.Markdown);
        Assert.Equal((AiFeature.Notes, AiSize.Writing), (runner.Requests.Single().Feature, runner.Requests.Single().Size));
    }

    // The one-time switch-on

    [Fact]
    public void An_install_that_was_already_sorting_is_switched_to_the_claude_plan_once()
    {
        _database.CompleteCapture(_database.AddCapture("dentist tomorrow"), [new SortedItem(ItemKind.Reminder, "Dentist", null, null)]);

        Assert.True(AiSwitchOn.RunOnce(_database));

        var settings = AiSettingsStore.Load(_database);
        Assert.True(settings.Enabled);
        Assert.Equal(AiProviderKind.ClaudeCli, settings.Provider);
        Assert.True(settings.ShareBudgetNumbers);
        Assert.Equal(
            [AiFeature.Ask, AiFeature.Money, AiFeature.Sessions, AiFeature.Notes, AiFeature.Study, AiFeature.Nudges],
            settings.Features.Order());
        Assert.IsType<ClaudeCliRunner>(new AiRunners(_folder).Create(settings));

        // Turned off later on the Settings page, it stays off through every later start.
        _database.SetPreference(AiSettingsStore.EnabledKey, "false");
        Assert.False(AiSwitchOn.RunOnce(_database));
        Assert.False(AiSettingsStore.Load(_database).Enabled);
    }

    [Fact]
    public void A_new_install_stays_off_even_after_it_sorts_captures_later()
    {
        Assert.False(AiSwitchOn.RunOnce(_database));
        _database.CompleteCapture(_database.AddCapture("dentist tomorrow"), [new SortedItem(ItemKind.Reminder, "Dentist", null, null)]);

        Assert.False(AiSwitchOn.RunOnce(_database));
        Assert.Null(_database.GetPreference(AiSettingsStore.EnabledKey));
    }

    [Fact]
    public void Captures_typed_straight_into_a_page_or_still_waiting_dont_count_as_sorted()
    {
        _database.CreateNote("Cells", "Typed by hand.", Now);
        _database.AddCapture("never sorted");

        Assert.False(_database.HasSortedCaptures());
        Assert.False(AiSwitchOn.RunOnce(_database));
    }

    // The retry-once guard

    [Fact]
    public async Task An_unreadable_reply_is_asked_once_more_with_the_problem_said()
    {
        var runner = new ScriptedRunner("""{"notes":" "}""", """{"notes":"# Cells"}""");

        var notes = await AiJson.RunAsync(runner, Request("the material"), json => NoteWriter.ParseResult(json, Now), CancellationToken.None);

        Assert.Equal("# Cells", notes.Markdown);
        Assert.Equal(2, runner.Requests.Count);
        Assert.Equal("the material", runner.Requests[0].Input);
        Assert.Equal("the material\n\nYour last reply wasn't valid: Claude sent back empty notes. Reply with only the JSON object.", runner.Requests[1].Input);
        Assert.Equal(runner.Requests[0] with { Input = "" }, runner.Requests[1] with { Input = "" });
    }

    [Fact]
    public async Task A_reply_that_isnt_an_object_or_has_no_answer_is_asked_once_more()
    {
        var notObject = new ScriptedRunner("[1, 2]", """{"ok":true}""");
        var noAnswer = new ScriptedRunner("no answer", """{"ok":true}""");

        Assert.True(await AiJson.RunAsync(notObject, Request(), json => json.GetProperty("ok").GetBoolean(), CancellationToken.None));
        Assert.True(await AiJson.RunAsync(noAnswer, Request(), json => json.GetProperty("ok").GetBoolean(), CancellationToken.None));

        Assert.Contains("the answer wasn't a JSON object", notObject.Requests[1].Input);
        Assert.Contains("there was no JSON answer", noAnswer.Requests[1].Input);
    }

    [Fact]
    public async Task A_second_bad_reply_throws_the_features_own_error_after_one_retry()
    {
        var runner = new ScriptedRunner("""{"notes":" "}""");

        var problem = await Assert.ThrowsAsync<InvalidOperationException>(
            () => AiJson.RunAsync(runner, Request(), json => NoteWriter.ParseResult(json, Now), CancellationToken.None));

        Assert.Equal("Claude sent back empty notes.", problem.Message);
        Assert.Equal(2, runner.Requests.Count);
    }

    [Fact]
    public async Task Two_replies_with_no_answer_throw_a_plain_problem()
    {
        var runner = new ScriptedRunner("no answer");

        var problem = await Assert.ThrowsAsync<AiInvalidReplyException>(
            () => AiJson.RunAsync(runner, Request(), json => json, CancellationToken.None));

        Assert.Equal(2, runner.Requests.Count);
        Assert.Equal("What came back couldn't be read.", PlainProblem.Describe(problem));
    }

    [Fact]
    public async Task A_runner_that_fails_outright_is_not_asked_again()
    {
        var runner = new ScriptedRunner("{}") { Throw = new TimeoutException("Claude Code took too long to respond.") };

        await Assert.ThrowsAsync<TimeoutException>(() => AiJson.RunAsync(runner, Request(), json => json, CancellationToken.None));

        Assert.Single(runner.Requests);
    }

    [Fact]
    public async Task The_sorter_retries_a_reply_its_parser_turns_down()
    {
        TurnOn();
        var runner = new ScriptedRunner("""{"items":[{"kind":"shopping"}]}""", """{"items":[]}""");

        var result = await new AiSorter(Gate(runner)).SortAsync("buy milk", Now, new AssistantContext(Now, [], []));

        Assert.NotNull(result);
        Assert.Equal(2, runner.Requests.Count);
        Assert.Contains("Your last reply wasn't valid:", runner.Requests[1].Input);
    }

    [Fact]
    public void The_cli_reply_reads_the_structured_answer_and_its_tokens()
    {
        var reply = ClaudeCliRunner.ReadReply("""
            {"is_error": false, "structured_output": {"ok": true},
             "usage": {"input_tokens": 10, "cache_read_input_tokens": 5000, "cache_creation_input_tokens": 0, "output_tokens": 40}}
            """);

        Assert.True(reply.Json.GetProperty("ok").GetBoolean());
        Assert.Equal(ClaudeCliRunner.Model, reply.Model);
        Assert.Equal(new AiUsage(5010, 40), reply.Usage);
        Assert.Throws<AiInvalidReplyException>(() => ClaudeCliRunner.ReadReply("""{"is_error": false, "result": "no thanks"}"""));
        Assert.Equal("usage limit reached", Assert.Throws<InvalidOperationException>(() => ClaudeCliRunner.ReadReply("""{"is_error": true, "result": "usage limit reached"}""")).Message);
    }

    [Fact]
    public void The_cli_uses_the_chosen_models_and_haiku_by_default()
    {
        var plain = new ClaudeCliRunner(_folder);
        var chosen = new ClaudeCliRunner(_folder, "claude-haiku-5-5", "claude-sonnet-5-5");

        Assert.Equal(("claude-haiku-5-5", "claude-haiku-5-5"), (plain.ModelFor(AiSize.Quick), plain.ModelFor(AiSize.Writing)));
        Assert.Equal("claude-sonnet-5-5", chosen.ModelFor(AiSize.Writing));
        var arguments = chosen.CreateStartInfo("system", "{}", chosen.ModelFor(AiSize.Writing)).ArgumentList;
        Assert.Equal("claude-sonnet-5-5", arguments[arguments.IndexOf("--model") + 1]);
        Assert.Equal(TimeSpan.FromMinutes(2), AiTimeouts.For(AiSize.Quick, local: false));
        Assert.Equal(TimeSpan.FromMinutes(4), AiTimeouts.For(AiSize.Writing, local: false));
        Assert.Equal(TimeSpan.FromMinutes(10), AiTimeouts.For(AiSize.Writing, local: true));
    }

    // Settings and keys

    [Fact]
    public void Settings_round_trip_through_preferences_and_never_hold_a_key()
    {
        var settings = new AiSettings
        {
            Enabled = true,
            Provider = AiProviderKind.OpenAiCompatible,
            Preset = "ollama",
            BaseUrl = "http://localhost:11434/v1",
            QuickModel = "llama3.2",
            Features = new HashSet<AiFeature> { AiFeature.Ask, AiFeature.MorningPlan },
            ShareBudgetNumbers = true,
            McpEnabled = true,
        };

        AiSettingsStore.Save(_database, settings);
        var loaded = AiSettingsStore.Load(_database);

        Assert.Equal(settings with { Features = loaded.Features }, loaded);
        Assert.Equal([AiFeature.Ask, AiFeature.MorningPlan], loaded.Features.Order());
        Assert.Equal("llama3.2", loaded.WritingModelOrQuick);
        Assert.Equal("openai", _database.GetPreference(AiSettingsStore.ProviderKey));

        AiSettingsStore.SetRung(_database, "http://localhost:11434/v1/", "llama3.2", 2);
        Assert.Equal(2, AiSettingsStore.GetRung(_database, "http://LOCALHOST:11434/v1", "llama3.2"));
        Assert.Null(AiSettingsStore.GetRung(_database, "http://localhost:11434/v1", "qwen3"));
    }

    [Fact]
    public void A_key_is_only_given_back_for_the_host_it_was_saved_with()
    {
        var keys = new AiKeys(path => new PlainTokens(path), _folder);

        keys.SaveOpenAiKey("https://api.openai.com/v1", " sk-test ");

        Assert.Equal("sk-test", keys.OpenAiKeyFor("https://api.openai.com/v1"));
        Assert.Equal("api.openai.com", keys.OpenAiKeyHost());
        Assert.Null(keys.OpenAiKeyFor("https://example.com/v1"));
        Assert.Null(keys.OpenAiKeyFor("http://api.openai.com/v1"));
        Assert.Throws<ArgumentException>(() => keys.SaveOpenAiKey("http://example.com/v1", "sk-test"));

        keys.SaveOpenAiKey("http://127.0.0.1:1234/v1", "local");
        Assert.Equal("local", keys.OpenAiKeyFor("http://127.0.0.1:1234/v1"));
        Assert.True(AiTimeouts.IsLocal("http://[::1]:11434/v1"));

        keys.SaveAnthropicKey("sk-ant-test");
        Assert.Equal("sk-ant-test", keys.AnthropicKey());
        Assert.True(File.Exists(Path.Combine(_folder, AiKeys.AnthropicFile)));
        keys.RemoveAnthropicKey();
        Assert.False(keys.HasAnthropicKey);
    }
}
