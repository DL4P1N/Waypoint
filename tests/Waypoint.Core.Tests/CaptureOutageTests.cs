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
    public async Task What_is_not_clearly_a_reminder_waits_for_the_provider(string typed)
    {
        var service = new CaptureService(_database, new Sorter(_ => throw Outage("offline")), clock: () => Start);
        service.Capture(typed, new DateTimeOffset(Start));

        await service.ProcessPendingAsync();

        Assert.Equal(typed, _database.GetPendingCaptures().Single().Text);
        Assert.Empty(_database.GetOpenItems());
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
