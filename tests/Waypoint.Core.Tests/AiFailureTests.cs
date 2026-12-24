using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Ai;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>The real sorter request against made-up providers that answer the ways real ones go wrong. Nothing leaves this PC.</summary>
public sealed class AiFailureTests : IDisposable
{
    private const string MadeUpKey = "sk-madeup-0000-not-a-real-key";
    private const string BaseUrl = "https://ai.example.com/v1";

    private static readonly DateTime Now = new(2026, 11, 4, 9, 0, 0);

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-ai-failures-{Guid.NewGuid():N}");
    private readonly WaypointDatabase _database;

    public AiFailureTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    private sealed class FakeProvider(Func<string, (HttpStatusCode Status, string Body)> answer) : HttpMessageHandler
    {
        public List<string> Bodies { get; } = [];

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var body = request.Content is null ? "" : await request.Content.ReadAsStringAsync(cancellationToken);
            Bodies.Add(body);
            var (status, text) = answer(body);
            return new HttpResponseMessage(status) { Content = new StringContent(text, Encoding.UTF8, "application/json") };
        }
    }

    private sealed class NoKeys : Email.ITokenStore
    {
        public string? Load() => null;

        public void Save(string token)
        {
        }
    }

    private sealed class OneRunner(IAiRunner runner) : IAiRunnerFactory
    {
        public IAiRunner? Create(AiSettings settings) => runner;
    }

    private static AiRequest SorterRequest(AiSize size = AiSize.Quick) => new(AiFeature.Ask, AiSorter.SystemPrompt, "<note>\nbuy oat milk\n</note>", AiSorter.Schema, size);

    private static string Anthropic(string text, string stop = "end_turn") => JsonSerializer.Serialize(new
    {
        model = "claude-haiku-5-5",
        stop_reason = stop,
        content = new[] { new { type = "text", text } },
        usage = new { input_tokens = 100, output_tokens = 4000 },
    });

    private static string OpenAi(string content) => JsonSerializer.Serialize(new
    {
        choices = new[] { new { finish_reason = "stop", message = new { role = "assistant", content } } },
        usage = new { prompt_tokens = 300, completion_tokens = 25 },
    });

    private static AnthropicApiRunner AnthropicRunner(FakeProvider provider)
    {
        var client = new HttpClient(provider);
        return new AnthropicApiRunner(() => client, MadeUpKey) { Wait = (_, _) => Task.CompletedTask };
    }

    private OpenAiCompatibleRunner OpenAiRunner(FakeProvider provider, string? key = MadeUpKey)
    {
        var client = new HttpClient(provider);
        return new OpenAiCompatibleRunner(() => client, BaseUrl, key, "made-up-model", preferences: _database) { Wait = (_, _) => Task.CompletedTask };
    }

    private void TurnOn(AiProviderKind provider) => AiSettingsStore.Save(_database, new AiSettings { Enabled = true, Provider = provider, Features = AiSettings.DefaultFeatures });

    // The schema an Anthropic key gets

    private static void Count(JsonNode? node, ref int unions, ref int optional)
    {
        if (node is JsonArray array)
        {
            foreach (var one in array)
            {
                Count(one, ref unions, ref optional);
            }
        }

        if (node is not JsonObject schema)
        {
            return;
        }

        if (schema["type"] is JsonArray || schema["anyOf"] is JsonArray)
        {
            unions++;
        }

        if (schema["properties"] is JsonObject properties)
        {
            var required = (schema["required"] as JsonArray)?.Select(name => name!.GetValue<string>()).ToHashSet() ?? [];
            optional += properties.Count(property => !required.Contains(property.Key));
        }

        foreach (var (_, child) in schema)
        {
            Count(child, ref unions, ref optional);
        }
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task The_sorter_stays_inside_anthropics_published_schema_limits(bool money)
    {
        var provider = new FakeProvider(_ => (HttpStatusCode.OK, Anthropic("""{"items":[]}""")));

        await AnthropicRunner(provider).RunAsync(SorterRequest() with { Schema = money ? AiSorter.Schema : AiSorter.SchemaWithoutMoney }, CancellationToken.None);

        var schema = JsonNode.Parse(provider.Bodies.Single())!["output_config"]!["format"]!["schema"];
        int unions = 0, optional = 0;
        Count(schema, ref unions, ref optional);
        Assert.InRange(unions, 0, 16);
        Assert.InRange(optional, 0, 24);
    }

    [Fact]
    public async Task A_blank_from_an_anthropic_key_means_null_as_it_did()
    {
        const string Reply = """
            {"items":[{"kind":"task","title":"Buy oat milk","due_date":"","due_time":"","end_time":"","amount_cents":null,"reminders":[],"repeat_minutes":null,"steps":[],"recurrence":null,"category":"","one_off":false,"about":"","dose":false}],
             "changes":[],"answer":"","monthly_budget_cents":null,"budget_ops":[],"ops":[],"focus_ref":""}
            """;

        var reply = await AnthropicRunner(new FakeProvider(_ => (HttpStatusCode.OK, Anthropic(Reply)))).RunAsync(SorterRequest(), CancellationToken.None);

        Assert.Equal(JsonValueKind.Null, reply.Json.GetProperty("answer").ValueKind);
        Assert.Equal(JsonValueKind.Null, reply.Json.GetProperty("items")[0].GetProperty("due_date").ValueKind);
        Assert.Equal("Buy oat milk", reply.Json.GetProperty("items")[0].GetProperty("title").GetString());
        var item = SortedItemParser.ParseResult(reply.Json).Items.Single();
        Assert.Equal(new SortedItem(ItemKind.Task, "Buy oat milk", null, null), item);
    }

    // On, with nothing to use

    [Fact]
    public async Task Ask_says_what_is_missing_when_ai_is_on_with_no_key()
    {
        TurnOn(AiProviderKind.Anthropic);
        var gate = new AiGate(_database, new AiRunners(_folder, new AiKeys(_ => new NoKeys(), _folder), preferences: _database));
        var service = new CaptureService(_database, new AiSorter(gate), clock: () => Now);
        service.Capture("dentist tomorrow 3pm");

        await service.ProcessPendingAsync();

        Assert.Single(_database.GetPendingCaptures());
        Assert.Equal("AI is on but has no key. Add one in Settings > AI.", service.LastError);
        var notes = await Assert.ThrowsAsync<AiProviderException>(() => gate.Runner.RunAsync(SorterRequest() with { Feature = AiFeature.Notes }, CancellationToken.None));
        Assert.Equal("AI is on but has no key. Add one in Settings > AI.", notes.Message);
    }

    [Fact]
    public async Task Ask_says_when_no_model_is_picked()
    {
        AiSettingsStore.Save(_database, new AiSettings { Enabled = true, Provider = AiProviderKind.OpenAiCompatible, BaseUrl = BaseUrl, Features = AiSettings.DefaultFeatures });
        var gate = new AiGate(_database, new AiRunners(_folder, new AiKeys(_ => new NoKeys(), _folder), preferences: _database));

        var problem = await Assert.ThrowsAsync<AiProviderException>(() => new AiSorter(gate).SortAsync("dentist tomorrow 3pm", Now, new AssistantContext(Now, [], [])));

        Assert.Equal("AI is on but no model is picked. Pick one in Settings > AI.", problem.Message);
    }

    // Long answers

    [Fact]
    public async Task There_is_room_for_a_whole_syllabus_and_the_thinking_before_it()
    {
        var provider = new FakeProvider(_ => (HttpStatusCode.OK, Anthropic("""{"items":[]}""")));

        await AnthropicRunner(provider).RunAsync(SorterRequest(), CancellationToken.None);

        Assert.True(JsonNode.Parse(provider.Bodies.Single())!["max_tokens"]!.GetValue<int>() >= 16_000);
    }

    [Theory]
    [InlineData("max_tokens")]
    [InlineData("refusal")]
    [InlineData("end_turn")]
    public async Task An_answer_that_cannot_be_used_is_still_counted(string stop)
    {
        TurnOn(AiProviderKind.Anthropic);
        var gate = new AiGate(_database, new OneRunner(AnthropicRunner(new FakeProvider(_ => (HttpStatusCode.OK, Anthropic("{\"items\":[", stop))))), () => Now);

        await Assert.ThrowsAnyAsync<Exception>(() => gate.For(AiFeature.Ask)!.RunAsync(SorterRequest(), CancellationToken.None));

        Assert.Equal(new AiUsage(100, 4000), AiSettingsStore.GetUsage(_database, AiProviderKind.Anthropic, Now));
    }
}
