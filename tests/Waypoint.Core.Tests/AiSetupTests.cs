using System.ComponentModel;
using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Ai;
using Waypoint.Core.Data;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>Settings > AI's saving and Test it, on a made-up database with made-up keys and a fake provider.</summary>
public sealed class AiSetupTests : IDisposable
{
    private const string MadeUpKey = "sk-madeup-1111-not-a-real-key";
    private const string OtherKey = "sk-madeup-2222-not-a-real-key";

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-ai-setup-{Guid.NewGuid():N}");
    private readonly WaypointDatabase _database;
    private readonly Dictionary<string, MemoryTokens> _tokens = [];
    private readonly AiKeys _keys;

    public AiSetupTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
        _keys = new AiKeys(path => _tokens.TryGetValue(path, out var store) ? store : _tokens[path] = new MemoryTokens(path), _folder);
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    /// <summary>Keeps a token in memory, and marks its file so removing the key is seen.</summary>
    private sealed class MemoryTokens(string path) : ITokenStore
    {
        public string? Load() => File.Exists(path) ? File.ReadAllText(path) : null;

        public void Save(string token) => File.WriteAllText(path, token);
    }

    /// <summary>Answers by path: the model list, then each call with the next scripted body.</summary>
    private sealed class FakeProvider(Func<HttpRequestMessage, string?, (HttpStatusCode, string)> answer) : HttpMessageHandler
    {
        public List<(HttpRequestMessage Request, string? Body)> Requests { get; } = [];

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var body = request.Content is null ? null : await request.Content.ReadAsStringAsync(cancellationToken);
            Requests.Add((request, body));
            var (status, text) = answer(request, body);
            return new HttpResponseMessage(status) { Content = new StringContent(text, Encoding.UTF8, "application/json") };
        }
    }

    private AiSetup Setup(FakeProvider? provider = null, Func<CancellationToken, Task<string>>? claudeVersion = null)
    {
        var client = new HttpClient(provider ?? new FakeProvider((_, _) => (HttpStatusCode.NotFound, "{}")));
        return new AiSetup(_database, _keys, new AiRunners(_folder, _keys, () => client, _database), () => new DateTime(2026, 11, 2, 10, 0, 0), claudeVersion);
    }

    private static string AnthropicOk(string text) => JsonSerializer.Serialize(new
    {
        model = "claude-haiku-5-5",
        stop_reason = "end_turn",
        content = new[] { new { type = "text", text } },
        usage = new { input_tokens = 20, output_tokens = 5 },
    });

    private static string OpenAiOk(string content) => JsonSerializer.Serialize(new
    {
        choices = new[] { new { finish_reason = "stop", message = new { role = "assistant", content } } },
    });

    private const string Sorted = """{"items":[{"kind":"shopping","title":"Oat milk"}]}""";

    /// <summary>Whether a call is the made-up message Test it has sorted.</summary>
    private static bool Sorts(string? body) => body?.Contains("oat milk", StringComparison.Ordinal) == true;

    private IEnumerable<string> AllPreferences()
    {
        using var connection = new SqliteConnection($"Data Source={Path.Combine(_folder, "waypoint.db")}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT key || '=' || value FROM preferences";
        using var reader = command.ExecuteReader();
        var rows = new List<string>();
        while (reader.Read())
        {
            rows.Add(reader.GetString(0));
        }

        return rows;
    }

    [Fact]
    public void A_new_install_has_ai_off_and_turning_it_on_asks_for_a_provider()
    {
        var setup = Setup();

        Assert.False(setup.Load().Enabled);
        Assert.Equal("Pick a provider below and press Save. AI stays off until one is saved.", setup.SetEnabled(true));
        Assert.False(setup.Load().Allows(AiFeature.Ask));
    }

    [Fact]
    public void A_key_is_saved_encrypted_apart_and_never_in_preferences()
    {
        var setup = Setup();
        setup.SetEnabled(true);

        var reply = setup.Save(new AiProviderForm(AiProviderKind.Anthropic, null, null, null, AnthropicApiRunner.BetterWriting), MadeUpKey);

        Assert.Equal("Saved.", reply);
        Assert.Equal(MadeUpKey, _keys.AnthropicKey());
        Assert.True(setup.HasKey(AiProviderKind.Anthropic, null));
        Assert.DoesNotContain(AllPreferences(), row => row.Contains(MadeUpKey, StringComparison.Ordinal));
        var settings = setup.Load();
        Assert.Equal(AiProviderKind.Anthropic, settings.Provider);
        Assert.Equal("claude-sonnet-5-5", settings.WritingModel);
        Assert.True(settings.Allows(AiFeature.Ask));
    }

    [Fact]
    public void A_blank_key_field_keeps_the_saved_key()
    {
        var setup = Setup();
        setup.Save(new AiProviderForm(AiProviderKind.Anthropic, null, null, null, null), MadeUpKey);

        var reply = setup.Save(new AiProviderForm(AiProviderKind.Anthropic, null, null, "claude-haiku-5-5", null), "   ");

        Assert.StartsWith("Saved.", reply);
        Assert.Equal(MadeUpKey, _keys.AnthropicKey());
    }

    [Fact]
    public void Changing_the_address_host_clears_the_key_and_asks_for_it_again()
    {
        var setup = Setup();
        setup.SetEnabled(true);
        setup.Save(new AiProviderForm(AiProviderKind.OpenAiCompatible, "openai", "https://api.openai.com/v1", "made-up-model", null), MadeUpKey);
        Assert.True(setup.HasKey(AiProviderKind.OpenAiCompatible, "https://api.openai.com/v1"));

        var reply = setup.Save(new AiProviderForm(AiProviderKind.OpenAiCompatible, "openrouter", "https://openrouter.ai/api/v1", "made-up-model", null), null);

        Assert.Equal("Saved. The key saved for api.openai.com was removed, since the address changed. Paste the key for the new address.", reply);
        Assert.Null(_keys.OpenAiKeyHost());
        Assert.False(setup.HasKey(AiProviderKind.OpenAiCompatible, "https://openrouter.ai/api/v1"));

        // A new key typed with the new address is kept for it.
        setup.Save(new AiProviderForm(AiProviderKind.OpenAiCompatible, "openrouter", "https://openrouter.ai/api/v1", "made-up-model", null), OtherKey);
        Assert.Equal(OtherKey, _keys.OpenAiKeyFor("https://openrouter.ai/api/v1"));
    }

    [Fact]
    public void A_key_for_a_plain_http_address_on_another_pc_isnt_saved()
    {
        var setup = Setup();

        var reply = setup.Save(new AiProviderForm(AiProviderKind.OpenAiCompatible, "custom", "http://models.example.test/v1", "made-up-model", null), MadeUpKey);

        Assert.EndsWith("Nothing was saved.", reply);
        Assert.Null(_keys.OpenAiKeyHost());
        Assert.Null(setup.Load().Provider);
    }

    [Fact]
    public void Removing_a_key_forgets_it_and_closes_the_gate()
    {
        var setup = Setup();
        setup.SetEnabled(true);
        setup.Save(new AiProviderForm(AiProviderKind.Anthropic, null, null, null, null), MadeUpKey);
        var gate = new AiGate(_database, new AiRunners(_folder, _keys));
        Assert.NotNull(gate.For(AiFeature.Ask));

        setup.RemoveKey(AiProviderKind.Anthropic);

        Assert.False(_keys.HasAnthropicKey);
        Assert.Null(gate.For(AiFeature.Ask));
    }

    [Fact]
    public void Ticks_save_as_they_change_and_budget_sharing_starts_off()
    {
        var setup = Setup();
        Assert.False(setup.Load().ShareBudgetNumbers);
        Assert.DoesNotContain(AiFeature.Nudges, setup.Load().Features);

        setup.SetFeature(AiFeature.Nudges, true);
        setup.SetFeature(AiFeature.Study, false);
        setup.SetShareBudget(true);

        var settings = setup.Load();
        Assert.Contains(AiFeature.Nudges, settings.Features);
        Assert.DoesNotContain(AiFeature.Study, settings.Features);
        Assert.True(settings.ShareBudgetNumbers);
    }

    [Fact]
    public async Task Test_it_with_an_anthropic_key_lists_models_and_says_it_works()
    {
        var provider = new FakeProvider((request, body) => request.RequestUri!.AbsolutePath == "/v1/models"
            ? (HttpStatusCode.OK, """{"data":[{"id":"claude-haiku-5-5"},{"id":"claude-sonnet-5-5"}]}""")
            : (HttpStatusCode.OK, AnthropicOk(Sorts(body) ? Sorted : """{"ok":true}""")));

        var result = await Setup(provider).TestAsync(new AiProviderForm(AiProviderKind.Anthropic, null, null, null, null), MadeUpKey, CancellationToken.None);

        Assert.True(result.Working);
        Assert.Equal("Working. Took 1 second.", result.Line);
        Assert.Equal(["claude-haiku-5-5", "claude-sonnet-5-5"], result.Models);
        Assert.Null(_keys.AnthropicKey());
        Assert.Contains(provider.Requests, sent => Sorts(sent.Body));
    }

    [Theory]
    [InlineData(400, """{"type":"error","error":{"type":"invalid_request_error","message":"Schema is too complex for compilation."}}""")]
    [InlineData(200, null)]
    public async Task Test_it_doesnt_pass_a_model_that_cant_sort_a_message(int status, string? body)
    {
        var provider = new FakeProvider((request, sent) => request.Method == HttpMethod.Get
            ? (HttpStatusCode.OK, """{"data":[]}""")
            : Sorts(sent)
                ? ((HttpStatusCode)status, body ?? AnthropicOk("""{"thing":"oat milk"}"""))
                : (HttpStatusCode.OK, AnthropicOk("""{"ok":true}""")));

        var result = await Setup(provider).TestAsync(new AiProviderForm(AiProviderKind.Anthropic, null, null, null, null), MadeUpKey, CancellationToken.None);

        Assert.False(result.Working);
        if (status == 200)
        {
            Assert.Equal(AiSetup.CannotSort, result.Line);
        }
    }

    [Fact]
    public void Saving_a_key_says_so_to_whoever_waits_for_ai()
    {
        var setup = Setup();
        var changed = 0;
        setup.Changed += () => changed++;

        setup.SetEnabled(true);
        setup.Save(new AiProviderForm(AiProviderKind.Anthropic, null, null, null, null), MadeUpKey);
        setup.SetFeature(AiFeature.Nudges, true);

        Assert.Equal(3, changed);
    }

    [Theory]
    [InlineData(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""", "That key wasn't accepted.")]
    [InlineData(400, """{"type":"error","error":{"type":"invalid_request_error","message":"Your credit balance is too low to access the Anthropic API."}}""", "The account has no credit left.")]
    public async Task Test_it_says_plainly_what_went_wrong(int status, string body, string line)
    {
        var provider = new FakeProvider((_, _) => ((HttpStatusCode)status, body));

        var result = await Setup(provider).TestAsync(new AiProviderForm(AiProviderKind.Anthropic, null, null, null, null), MadeUpKey, CancellationToken.None);

        Assert.False(result.Working);
        Assert.Equal(line, result.Line);
    }

    [Fact]
    public async Task Test_it_without_any_key_asks_for_one()
    {
        var result = await Setup().TestAsync(new AiProviderForm(AiProviderKind.Anthropic, null, null, null, null), null, CancellationToken.None);

        Assert.Equal("Paste a key first.", result.Line);
    }

    [Fact]
    public async Task Test_it_on_a_local_model_finds_the_rung_and_checks_a_long_message_is_read_to_its_end()
    {
        string? word = null;
        var provider = new FakeProvider((request, body) =>
        {
            if (request.Method == HttpMethod.Get)
            {
                return (HttpStatusCode.OK, """{"data":[{"id":"made-up-local"}]}""");
            }

            var sent = JsonNode.Parse(body!)!;
            if (sent["response_format"]?["type"]?.GetValue<string>() == "json_schema")
            {
                return (HttpStatusCode.BadRequest, """{"error":{"message":"json_schema isn't supported"}}""");
            }

            var input = sent["messages"]![1]!["content"]!.GetValue<string>();
            if (input.Contains("The code word is ", StringComparison.Ordinal))
            {
                word = input[(input.LastIndexOf(' ') + 1)..].TrimEnd('.');
                return (HttpStatusCode.OK, OpenAiOk($$"""{"code":"{{word}}"}"""));
            }

            return (HttpStatusCode.OK, OpenAiOk(Sorts(body) ? Sorted : """{"ok":true}"""));
        });

        var result = await Setup(provider).TestAsync(new AiProviderForm(AiProviderKind.OpenAiCompatible, "ollama", "http://localhost:11434/v1", "made-up-local", null), null, CancellationToken.None);

        Assert.True(result.Working, result.Line);
        Assert.NotNull(word);
        Assert.Equal(2, AiSettingsStore.GetRung(_database, "http://localhost:11434/v1", "made-up-local"));
        Assert.Equal(["made-up-local"], result.Models);
        Assert.All(provider.Requests, sent => Assert.Null(sent.Request.Headers.Authorization));
    }

    [Fact]
    public async Task A_local_model_that_misses_the_end_of_a_long_message_is_told_to_raise_its_context()
    {
        var provider = new FakeProvider((request, body) => request.Method == HttpMethod.Get
            ? (HttpStatusCode.OK, """{"data":[]}""")
            : body!.Contains("The code word is", StringComparison.Ordinal)
                ? (HttpStatusCode.OK, OpenAiOk("""{"code":"line"}"""))
                : (HttpStatusCode.OK, OpenAiOk(Sorts(body) ? Sorted : """{"ok":true}""")));

        var result = await Setup(provider).TestAsync(new AiProviderForm(AiProviderKind.OpenAiCompatible, "lmstudio", "http://localhost:1234/v1", "made-up-local", null), null, CancellationToken.None);

        Assert.False(result.Working);
        Assert.Equal(AiSetup.ContextTooShort, result.Line);
    }

    [Fact]
    public async Task Test_it_for_the_claude_plan_says_when_claude_code_isnt_installed()
    {
        var setup = Setup(claudeVersion: _ => throw new Win32Exception(2, "The system cannot find the file specified"));

        var result = await setup.TestAsync(new AiProviderForm(AiProviderKind.ClaudeCli, null, null, null, null), null, CancellationToken.None);

        Assert.False(result.Working);
        Assert.Equal(AiSetup.ClaudeNotInstalled, result.Line);
    }

    [Theory]
    [InlineData("Invalid API key · Please run /login", AiSetup.ClaudeSignedOut)]
    [InlineData("Claude AI usage limit reached|1767225600", AiSetup.ClaudeLimit)]
    [InlineData("Something else", null)]
    public void Claude_codes_own_words_are_said_plainly(string message, string? line) =>
        Assert.Equal(line, AiSetup.ClaudeProblem(message));

    [Fact]
    public void This_months_tokens_are_shown_once_any_are_counted()
    {
        var setup = Setup();
        Assert.Null(setup.UsageLine(AiProviderKind.Anthropic));

        AiSettingsStore.AddUsage(_database, AiProviderKind.Anthropic, new AiUsage(212_000, 18_000), new DateTime(2026, 11, 2));

        Assert.Equal("Sent 212,000 tokens, received 18,000 tokens this month.", setup.UsageLine(AiProviderKind.Anthropic));
    }

    [Fact]
    public void Morning_plan_and_weekly_review_have_no_tick_yet_and_what_was_saved_for_them_stays()
    {
        Assert.DoesNotContain(AiChoices.Features, choice => choice.Feature is AiFeature.MorningPlan or AiFeature.WeeklyReview);

        _database.SetPreference(AiSettingsStore.FeatureKey(AiFeature.MorningPlan), "true");
        _database.SetPreference(AiSettingsStore.FeatureKey(AiFeature.WeeklyReview), "false");
        var setup = Setup();
        setup.SetFeature(AiFeature.Nudges, true);
        setup.SetEnabled(true);

        Assert.Equal("true", _database.GetPreference(AiSettingsStore.FeatureKey(AiFeature.MorningPlan)));
        Assert.Equal("false", _database.GetPreference(AiSettingsStore.FeatureKey(AiFeature.WeeklyReview)));
    }

    [Fact]
    public void The_words_have_no_em_dashes_and_the_presets_are_where_the_plan_says()
    {
        var words = new List<string> { AiChoices.Intro, AiChoices.ClaudePlanTerms, AiChoices.ClaudePlanPersonal, AiChoices.AnthropicTerms, AiChoices.CloudTerms, AiChoices.LocalTerms, AiChoices.ShareBudgetSends };
        words.AddRange(AiChoices.Features.SelectMany(feature => new[] { feature.Name, feature.Sends }));
        words.AddRange(AiChoices.Presets.SelectMany(preset => preset.Steps));
        Assert.DoesNotContain(words, line => line.Contains('\u2014'));
        Assert.Equal("http://localhost:11434/v1", AiChoices.Preset("ollama")!.BaseUrl);
        Assert.True(AiChoices.Preset("lmstudio")!.OnThisPc);
        Assert.Equal("gemini", AiChoices.PresetFor("https://generativelanguage.googleapis.com/v1beta/openai").Key);
        Assert.Equal("custom", AiChoices.PresetFor("https://models.example.test/v1").Key);
    }
}
