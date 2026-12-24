using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Ai;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;
using Waypoint.Core.Notes;

namespace Waypoint.Core.Tests;

/// <summary>
/// The Anthropic API and OpenAI-compatible runners, through a fake HTTP handler, so nothing real is ever called.
/// Every key here is made up.
/// </summary>
public sealed class AiProviderTests : IDisposable
{
    private const string MadeUpKey = "sk-madeup-0000-not-a-real-key";
    private const string Schema = """{"type":"object","additionalProperties":false,"required":["kind","title"],"properties":{"kind":{"type":"string","enum":["task","note"]},"title":{"type":["string","null"]}}}""";

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-ai-providers-{Guid.NewGuid():N}");
    private readonly WaypointDatabase _database;

    public AiProviderTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    /// <summary>One request as it was sent.</summary>
    private sealed record Sent(HttpMethod Method, Uri Uri, Dictionary<string, string> Headers, string? Body);

    /// <summary>Answers each request with the next scripted answer, and keeps what was sent.</summary>
    private sealed class FakeProvider(params (HttpStatusCode Status, string Body)[] answers) : HttpMessageHandler
    {
        public List<Sent> Requests { get; } = [];

        public Dictionary<string, string> ExtraHeaders { get; } = new(StringComparer.OrdinalIgnoreCase);

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var headers = request.Headers.ToDictionary(header => header.Key, header => string.Join(",", header.Value), StringComparer.OrdinalIgnoreCase);
            var body = request.Content is null ? null : await request.Content.ReadAsStringAsync(cancellationToken);
            Requests.Add(new Sent(request.Method, request.RequestUri!, headers, body));
            var (status, text) = answers[Math.Min(Requests.Count, answers.Length) - 1];
            var response = new HttpResponseMessage(status) { Content = new StringContent(text, Encoding.UTF8, "application/json") };
            foreach (var (name, value) in ExtraHeaders)
            {
                response.Headers.TryAddWithoutValidation(name, value);
            }

            return response;
        }
    }

    private sealed class MemoryTokens : ITokenStore
    {
        public string? Value;

        public string? Load() => Value;

        public void Save(string token) => Value = token;
    }

    private static Func<HttpClient> Client(FakeProvider provider)
    {
        var client = new HttpClient(provider);
        return () => client;
    }

    private static AiRequest Request(AiSize size = AiSize.Quick, string schema = Schema) => new(AiFeature.Ask, "You sort what's typed.", "<typed>buy oat milk</typed>", schema, size);

    private static string AnthropicAnswer(string text, string stop = "end_turn") => JsonSerializer.Serialize(new
    {
        id = "msg_madeup",
        type = "message",
        role = "assistant",
        model = "claude-haiku-5-5",
        stop_reason = stop,
        content = new[] { new { type = "text", text } },
        usage = new { input_tokens = 120, cache_read_input_tokens = 5000, cache_creation_input_tokens = 0, output_tokens = 40 },
    });

    private static string OpenAiAnswer(string? content, string finish = "stop") => JsonSerializer.Serialize(new
    {
        id = "chatcmpl-madeup",
        model = "made-up-model",
        choices = new[] { new { index = 0, finish_reason = finish, message = new { role = "assistant", content } } },
        usage = new { prompt_tokens = 300, completion_tokens = 25 },
    });

    private static AnthropicApiRunner Anthropic(FakeProvider provider, List<TimeSpan>? waits = null) =>
        new(Client(provider), MadeUpKey) { Wait = (delay, _) => { waits?.Add(delay); return Task.CompletedTask; } };

    // Anthropic

    [Fact]
    public async Task Anthropic_sends_the_planned_request_with_no_temperature()
    {
        var provider = new FakeProvider((HttpStatusCode.OK, AnthropicAnswer("""{"kind":"task","title":"Buy oat milk"}""")));

        var reply = await Anthropic(provider).RunAsync(Request(), CancellationToken.None);

        var sent = Assert.Single(provider.Requests);
        Assert.Equal(HttpMethod.Post, sent.Method);
        Assert.Equal("https://api.anthropic.com/v1/messages", sent.Uri.AbsoluteUri);
        Assert.Equal(MadeUpKey, sent.Headers["x-api-key"]);
        Assert.Equal("2026-10-21", sent.Headers["anthropic-version"]);
        var expected = JsonNode.Parse($$$"""
            {
              "model": "claude-haiku-5-5",
              "max_tokens": 16000,
              "system": [{"type": "text", "text": "You sort what's typed.", "cache_control": {"type": "ephemeral"}}],
              "messages": [{"role": "user", "content": "<typed>buy oat milk</typed>"}],
              "output_config": {"effort": "low", "format": {"type": "json_schema", "schema": {{{Schema}}}}}
            }
            """);
        Assert.True(JsonNode.DeepEquals(expected, JsonNode.Parse(sent.Body!)), sent.Body);
        Assert.DoesNotContain("temperature", sent.Body);
        Assert.DoesNotContain("thinking", sent.Body);

        Assert.Equal("Buy oat milk", reply.Json.GetProperty("title").GetString());
        Assert.Equal(new AiUsage(5120, 40), reply.Usage);
    }

    [Fact]
    public async Task Anthropic_writing_calls_get_more_room_and_the_writing_model()
    {
        var provider = new FakeProvider((HttpStatusCode.OK, AnthropicAnswer("""{"kind":"note","title":null}""")));
        var runner = new AnthropicApiRunner(Client(provider), MadeUpKey, null, AnthropicApiRunner.BetterWriting);

        await runner.RunAsync(Request(AiSize.Writing), CancellationToken.None);

        var body = JsonNode.Parse(provider.Requests[0].Body!)!;
        Assert.Equal("claude-sonnet-5-5", (string?)body["model"]);
        Assert.Equal(16000, (int?)body["max_tokens"]);
        Assert.Equal("claude-haiku-5-5", runner.ModelFor(AiSize.Quick));
    }

    [Theory]
    [InlineData("refusal", AiProblem.Refused)]
    [InlineData("max_tokens", AiProblem.CutOff)]
    public async Task Anthropic_refusals_and_cut_off_answers_are_plain_errors_that_are_not_asked_again(string stop, AiProblem expected)
    {
        var provider = new FakeProvider((HttpStatusCode.OK, AnthropicAnswer("{", stop)));

        var problem = await Assert.ThrowsAsync<AiProviderException>(() => AiJson.RunAsync(Anthropic(provider), Request(), json => json, CancellationToken.None));

        Assert.Equal(expected, problem.Problem);
        Assert.Single(provider.Requests);
        Assert.EndsWith(".", problem.Message);
    }

    [Fact]
    public async Task An_unusable_reply_is_asked_once_more_and_a_second_one_throws()
    {
        var provider = new FakeProvider(
            (HttpStatusCode.OK, AnthropicAnswer("Sure! Here it is.")),
            (HttpStatusCode.OK, AnthropicAnswer("""{"kind":"chore","title":"Buy oat milk"}""")));

        var problem = await Assert.ThrowsAsync<AiInvalidReplyException>(() => AiJson.RunAsync(Anthropic(provider), Request(), json => json, CancellationToken.None));

        Assert.Equal(2, provider.Requests.Count);
        var retried = JsonNode.Parse(provider.Requests[1].Body!)!["messages"]![0]!["content"]!.GetValue<string>();
        Assert.Contains("Your last reply wasn't valid: the answer wasn't valid JSON", retried);
        Assert.Contains("kind should be one of task, note", problem.Message);
    }

    [Fact]
    public async Task A_reply_that_breaks_the_schema_is_asked_again_with_the_problem_named()
    {
        var provider = new FakeProvider(
            (HttpStatusCode.OK, AnthropicAnswer("""{"kind":"task","title":["Buy oat milk"]}""")),
            (HttpStatusCode.OK, AnthropicAnswer("""{"kind":"task","title":"Buy oat milk"}""")));

        var reply = await AiJson.RunAsync(Anthropic(provider), Request(), json => json.GetProperty("title").GetString(), CancellationToken.None);

        Assert.Equal("Buy oat milk", reply);
        Assert.Contains("title should be text or null", provider.Requests[1].Body);
    }

    [Fact]
    public async Task Busy_answers_are_asked_again_twice_honouring_retry_after()
    {
        var provider = new FakeProvider(
            ((HttpStatusCode)529, """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""),
            ((HttpStatusCode)429, """{"type":"error","error":{"type":"rate_limit_error","message":"Slow down"}}"""),
            (HttpStatusCode.OK, AnthropicAnswer("""{"kind":"task","title":"Buy oat milk"}""")));
        provider.ExtraHeaders["retry-after"] = "3";
        var waits = new List<TimeSpan>();

        await Anthropic(provider, waits).RunAsync(Request(), CancellationToken.None);

        Assert.Equal(3, provider.Requests.Count);
        Assert.Equal([TimeSpan.FromSeconds(3), TimeSpan.FromSeconds(3)], waits);
    }

    [Fact]
    public async Task Still_busy_after_two_retries_says_so_plainly()
    {
        var provider = new FakeProvider(((HttpStatusCode)529, """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""));

        var problem = await Assert.ThrowsAsync<AiProviderException>(() => Anthropic(provider).RunAsync(Request(), CancellationToken.None));

        Assert.Equal(3, provider.Requests.Count);
        Assert.Equal(AiProblem.Busy, problem.Problem);
    }

    [Theory]
    [InlineData(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key sk-madeup-0000-not-a-real-key"}}""", AiProblem.BadKey, "That key wasn't accepted.")]
    [InlineData(400, """{"type":"error","error":{"type":"invalid_request_error","message":"Your credit balance is too low to access the Anthropic API."}}""", AiProblem.NoCredit, "The account has no credit left.")]
    [InlineData(402, """{"type":"error","error":{"type":"billing_error","message":"Payment needed"}}""", AiProblem.NoCredit, "The account has no credit left.")]
    [InlineData(404, """{"type":"error","error":{"type":"not_found_error","message":"model: claude-madeup"}}""", AiProblem.ModelNotFound, null)]
    public async Task Failed_answers_become_plain_sentences_without_the_key(int status, string body, AiProblem expected, string? message)
    {
        var provider = new FakeProvider(((HttpStatusCode)status, body));

        var problem = await Assert.ThrowsAsync<AiProviderException>(() => Anthropic(provider).RunAsync(Request(), CancellationToken.None));

        Assert.Equal(expected, problem.Problem);
        if (message is not null)
        {
            Assert.Equal(message, problem.Message);
        }

        Assert.Equal(problem.Message, PlainProblem.Describe(problem));
        Assert.DoesNotContain(MadeUpKey, problem.ToString());
        Assert.Single(provider.Requests);
    }

    [Fact]
    public async Task Anthropic_lists_the_models_the_key_can_use()
    {
        var provider = new FakeProvider((HttpStatusCode.OK, """{"data":[{"id":"claude-sonnet-5-5","type":"model"},{"id":"claude-haiku-5-5","type":"model"}],"has_more":false}"""));

        var models = await Anthropic(provider).ListModelsAsync(CancellationToken.None);

        Assert.Equal(["claude-sonnet-5-5", "claude-haiku-5-5"], models);
        Assert.Equal(HttpMethod.Get, provider.Requests[0].Method);
        Assert.Equal("/v1/models", provider.Requests[0].Uri.AbsolutePath);
    }

    [Fact]
    public async Task A_redirect_is_not_followed_so_a_key_cant_go_astray()
    {
        var provider = new FakeProvider((HttpStatusCode.TemporaryRedirect, ""));

        var problem = await Assert.ThrowsAsync<AiProviderException>(() => Anthropic(provider).RunAsync(Request(), CancellationToken.None));

        Assert.Equal(AiProblem.Redirected, problem.Problem);
        Assert.Single(provider.Requests);
    }

    // OpenAI-compatible

    [Fact]
    public async Task OpenAi_sends_only_model_messages_and_a_strict_schema_first()
    {
        var provider = new FakeProvider((HttpStatusCode.OK, OpenAiAnswer("""{"kind":"task","title":"Buy oat milk"}""")));
        var runner = new OpenAiCompatibleRunner(Client(provider), "https://api.openai.com/v1/", MadeUpKey, "made-up-model");

        var reply = await runner.RunAsync(Request(), CancellationToken.None);

        var sent = Assert.Single(provider.Requests);
        Assert.Equal("https://api.openai.com/v1/chat/completions", sent.Uri.AbsoluteUri);
        Assert.Equal($"Bearer {MadeUpKey}", sent.Headers["Authorization"]);
        var expected = JsonNode.Parse($$$"""
            {
              "model": "made-up-model",
              "messages": [
                {"role": "system", "content": "You sort what's typed."},
                {"role": "user", "content": "<typed>buy oat milk</typed>"}
              ],
              "response_format": {"type": "json_schema", "json_schema": {"name": "reply", "strict": true, "schema": {{{Schema}}}}}
            }
            """);
        Assert.True(JsonNode.DeepEquals(expected, JsonNode.Parse(sent.Body!)), sent.Body);
        Assert.Equal(new AiUsage(300, 25), reply.Usage);
        Assert.Equal(1, runner.LastRung);
    }

    [Fact]
    public async Task The_ladder_falls_from_rung_one_to_two_to_three_on_400s_and_remembers_where_it_landed()
    {
        var refused = (HttpStatusCode.BadRequest, """{"error":{"message":"response_format is not supported","type":"invalid_request_error"}}""");
        var provider = new FakeProvider(refused, refused, (HttpStatusCode.OK, OpenAiAnswer("Here you go:\n```json\n{\"kind\":\"task\",\"title\":\"Buy oat milk\"}\n```")));
        var runner = new OpenAiCompatibleRunner(Client(provider), "http://localhost:11434/v1", null, "made-up-local", null, _database);

        var reply = await runner.RunAsync(Request(), CancellationToken.None);

        Assert.Equal("Buy oat milk", reply.Json.GetProperty("title").GetString());
        var bodies = provider.Requests.Select(sent => JsonNode.Parse(sent.Body!)!).ToList();
        Assert.Equal("json_schema", (string?)bodies[0]["response_format"]!["type"]);
        Assert.Equal("json_object", (string?)bodies[1]["response_format"]!["type"]);
        Assert.Null(bodies[2]["response_format"]);
        Assert.Contains(OpenAiCompatibleRunner.JsonOnlyLine, (string?)bodies[2]["messages"]![0]!["content"]);
        Assert.Equal(3, AiSettingsStore.GetRung(_database, "http://localhost:11434/v1", "made-up-local"));

        // The next call starts where it worked.
        var again = new FakeProvider((HttpStatusCode.OK, OpenAiAnswer("""{"kind":"note","title":null}""")));
        await new OpenAiCompatibleRunner(Client(again), "http://localhost:11434/v1", null, "made-up-local", null, _database).RunAsync(Request(), CancellationToken.None);
        Assert.Null(JsonNode.Parse(Assert.Single(again.Requests).Body!)!["response_format"]);
    }

    [Fact]
    public async Task A_bad_key_doesnt_walk_down_the_ladder()
    {
        var provider = new FakeProvider((HttpStatusCode.Unauthorized, """{"error":{"message":"Incorrect API key provided","type":"invalid_request_error","code":"invalid_api_key"}}"""));
        var runner = new OpenAiCompatibleRunner(Client(provider), "https://api.openai.com/v1", MadeUpKey, "made-up-model");

        var problem = await Assert.ThrowsAsync<AiProviderException>(() => runner.RunAsync(Request(), CancellationToken.None));

        Assert.Equal(AiProblem.BadKey, problem.Problem);
        Assert.Single(provider.Requests);
    }

    [Fact]
    public async Task A_model_on_this_pc_gets_no_authorization_header()
    {
        var provider = new FakeProvider((HttpStatusCode.OK, OpenAiAnswer("""{"kind":"task","title":"Buy oat milk"}""")));

        await new OpenAiCompatibleRunner(Client(provider), "http://127.0.0.1:1234/v1", null, "made-up-local").RunAsync(Request(), CancellationToken.None);

        Assert.False(provider.Requests[0].Headers.ContainsKey("Authorization"));
    }

    [Fact]
    public async Task A_key_is_never_sent_over_plain_http_to_another_pc()
    {
        var provider = new FakeProvider((HttpStatusCode.OK, OpenAiAnswer("{}")));
        var runner = new OpenAiCompatibleRunner(Client(provider), "http://models.example.test/v1", MadeUpKey, "made-up-model");

        var problem = await Assert.ThrowsAsync<AiProviderException>(() => runner.RunAsync(Request(), CancellationToken.None));

        Assert.Empty(provider.Requests);
        Assert.Contains("https", problem.Message);
    }

    [Fact]
    public async Task A_saved_key_is_never_sent_to_a_different_host()
    {
        var tokens = new MemoryTokens();
        var keys = new AiKeys(_ => tokens, _folder);
        keys.SaveOpenAiKey("https://api.openai.com/v1", MadeUpKey);
        var provider = new FakeProvider((HttpStatusCode.OK, OpenAiAnswer("""{"kind":"task","title":"Buy oat milk"}""")));
        var runners = new AiRunners(_folder, keys, Client(provider));

        var elsewhere = runners.Create(new AiSettings { Enabled = true, Provider = AiProviderKind.OpenAiCompatible, BaseUrl = "https://elsewhere.example.test/v1", QuickModel = "made-up-model" })!;
        await elsewhere.RunAsync(Request(), CancellationToken.None);
        var home = runners.Create(new AiSettings { Enabled = true, Provider = AiProviderKind.OpenAiCompatible, BaseUrl = "https://api.openai.com/v1", QuickModel = "made-up-model" })!;
        await home.RunAsync(Request(), CancellationToken.None);

        Assert.False(provider.Requests[0].Headers.ContainsKey("Authorization"));
        Assert.Equal($"Bearer {MadeUpKey}", provider.Requests[1].Headers["Authorization"]);
    }

    [Fact]
    public void The_factory_makes_each_provider_only_when_it_has_what_it_needs()
    {
        var tokens = new Dictionary<string, MemoryTokens>();
        var keys = new AiKeys(path => tokens.TryGetValue(path, out var store) ? store : tokens[path] = new MemoryTokens(), _folder);
        var runners = new AiRunners(_folder, keys);
        var anthropic = new AiSettings { Enabled = true, Provider = AiProviderKind.Anthropic };

        Assert.Null(runners.Create(anthropic));
        keys.SaveAnthropicKey(MadeUpKey);
        Assert.IsType<AnthropicApiRunner>(runners.Create(anthropic));

        Assert.Null(runners.Create(new AiSettings { Enabled = true, Provider = AiProviderKind.OpenAiCompatible, BaseUrl = "http://localhost:11434/v1" }));
        Assert.IsType<OpenAiCompatibleRunner>(runners.Create(new AiSettings { Enabled = true, Provider = AiProviderKind.OpenAiCompatible, BaseUrl = "http://localhost:11434/v1", QuickModel = "made-up-local" }));
    }

    [Fact]
    public async Task OpenAi_refusals_and_cut_off_answers_are_plain_errors()
    {
        var cut = new FakeProvider((HttpStatusCode.OK, OpenAiAnswer("{\"kind\":", "length")));
        var runner = new OpenAiCompatibleRunner(Client(cut), "https://api.openai.com/v1", MadeUpKey, "made-up-model");
        Assert.Equal(AiProblem.CutOff, (await Assert.ThrowsAsync<AiProviderException>(() => runner.RunAsync(Request(), CancellationToken.None))).Problem);

        var filtered = new FakeProvider((HttpStatusCode.OK, OpenAiAnswer(null, "content_filter")));
        runner = new OpenAiCompatibleRunner(Client(filtered), "https://api.openai.com/v1", MadeUpKey, "made-up-model");
        Assert.Equal(AiProblem.Refused, (await Assert.ThrowsAsync<AiProviderException>(() => runner.RunAsync(Request(), CancellationToken.None))).Problem);
    }

    [Fact]
    public async Task Gemini_gets_type_arrays_as_anyOf()
    {
        var provider = new FakeProvider((HttpStatusCode.OK, OpenAiAnswer("""{"kind":"task","title":"Buy oat milk"}""")));
        var runner = new OpenAiCompatibleRunner(Client(provider), "https://generativelanguage.googleapis.com/v1beta/openai/", MadeUpKey, "made-up-gemini");

        await runner.RunAsync(Request(), CancellationToken.None);

        var sent = provider.Requests[0];
        Assert.Equal("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", sent.Uri.AbsoluteUri);
        var title = JsonNode.Parse(sent.Body!)!["response_format"]!["json_schema"]!["schema"]!["properties"]!["title"]!;
        Assert.True(JsonNode.DeepEquals(JsonNode.Parse("""{"anyOf":[{"type":"string"},{"type":"null"}]}"""), title), title.ToJsonString());
    }

    [Fact]
    public void Lowering_keeps_nested_objects_whole_in_their_option()
    {
        var lowered = JsonNode.Parse(SchemaLowering.Lower("""{"type":"object","properties":{"recurrence":{"type":["object","null"],"additionalProperties":false,"required":["unit"],"properties":{"unit":{"type":"string"}}},"at":{"type":["string","null"],"description":"YYYY-MM-DD"}}}"""))!;

        Assert.True(JsonNode.DeepEquals(
            JsonNode.Parse("""{"anyOf":[{"type":"object","additionalProperties":false,"required":["unit"],"properties":{"unit":{"type":"string"}}},{"type":"null"}]}"""),
            lowered["properties"]!["recurrence"]));
        Assert.Equal("YYYY-MM-DD", (string?)lowered["properties"]!["at"]!["description"]);
        Assert.False(SchemaLowering.Needed("https://api.openai.com/v1"));
        Assert.True(SchemaLowering.Needed("https://generativelanguage.googleapis.com/v1beta/openai/"));
    }

    // The schema subset

    [Fact]
    public void All_four_schemas_stay_inside_the_subset_every_provider_takes()
    {
        foreach (var (name, schema) in new[]
        {
            ("sorter", AiSorter.Schema),
            ("nudges", AiSorter.NudgeSchema),
            ("note writer", NoteWriter.Schema),
            ("study guide", StudyGuide.Schema),
        })
        {
            Assert.True(AiSchema.SubsetProblems(schema).Count == 0, $"{name}: {string.Join("; ", AiSchema.SubsetProblems(schema))}");
        }
    }

    [Fact]
    public void The_checker_finds_the_first_problem_in_plain_words()
    {
        using var wrongType = JsonDocument.Parse("""{"kind":"task","title":3}""");
        using var extra = JsonDocument.Parse("""{"kind":"task","title":null,"mood":"great"}""");
        using var fine = JsonDocument.Parse("""{"kind":"note","title":null}""");

        Assert.Equal("title should be text or null", AiSchema.Validate(wrongType.RootElement, Schema));
        Assert.Equal("the answer has a field that isn't allowed: \"mood\"", AiSchema.Validate(extra.RootElement, Schema));
        Assert.Null(AiSchema.Validate(fine.RootElement, Schema));
        using var missing = JsonDocument.Parse("""{"kind":"task"}""");
        Assert.Null(AiSchema.Validate(missing.RootElement, Schema));
        Assert.Equal("the answer is missing \"title\"", AiSchema.Validate(missing.RootElement, Schema, requireAll: true));
        Assert.Equal(["$ uses \"pattern\", which is outside the subset"], AiSchema.SubsetProblems("""{"type":"string","pattern":"x"}"""));
    }
}
