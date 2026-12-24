using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Ai;

/// <summary>
/// An Anthropic API key, through <c>POST /v1/messages</c> with plain <see cref="HttpClient"/>. The fixed system prompt
/// is marked for caching, the answer is held to the schema with structured outputs, and effort is low. The key is
/// sent only to api.anthropic.com and is never part of an error or the log.
/// </summary>
/// <param name="http">Makes the client. It's never disposed here, so it can be shared.</param>
/// <param name="key">The API key. Never logged.</param>
/// <param name="quickModel">The model for Quick calls. Null means <see cref="QuickDefault"/>.</param>
/// <param name="writingModel">The model for Writing calls. Null means the Quick model.</param>
public sealed class AnthropicApiRunner(Func<HttpClient> http, string key, string? quickModel = null, string? writingModel = null) : IAiRunner
{
    public const string BaseUrl = "https://api.anthropic.com/v1/";
    public const string Version = "2026-10-21";

    /// <summary>The model for Quick calls when none is chosen: cheap and quick.</summary>
    public const string QuickDefault = "claude-haiku-5-5";

    /// <summary>The model offered for Writing, for better notes at a higher price.</summary>
    public const string BetterWriting = "claude-sonnet-5-5";

    /// <summary>
    /// The most one answer may be, thinking included, since Claude Haiku 5.5 thinks by default and that counts too. Only
    /// what's used is paid for, so a short note costs the same. A syllabus needs the room.
    /// </summary>
    public const int MaxTokens = 16_000;

    public AiProviderKind Kind => AiProviderKind.Anthropic;

    /// <summary>Stands in for waiting between busy retries. Tests replace it.</summary>
    internal AiHttp.Wait Wait { get; init; } = AiHttp.RealWait;

    public string ModelFor(AiSize size)
    {
        var quick = string.IsNullOrWhiteSpace(quickModel) ? QuickDefault : quickModel.Trim();
        return size == AiSize.Writing && !string.IsNullOrWhiteSpace(writingModel) ? writingModel.Trim() : quick;
    }

    public async Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken)
    {
        var model = ModelFor(request.Size);
        var body = Body(request, model);
        var (status, text) = await AiHttp.SendAsync(
            http(),
            () => Message(HttpMethod.Post, "messages", AiHttp.Json(body)),
            AiTimeouts.For(request.Size, local: false),
            Wait,
            key,
            cancellationToken);
        if (status != HttpStatusCode.OK)
        {
            throw AiHttp.Problem(status, text, key, model);
        }

        var reply = ReadReply(text, model);
        return reply with { Json = AnthropicSchema.Restore(reply.Json, request.Schema) };
    }

    /// <summary>The models this key can use, newest first as the API lists them.</summary>
    public async Task<IReadOnlyList<string>> ListModelsAsync(CancellationToken cancellationToken)
    {
        var (status, text) = await AiHttp.SendAsync(
            http(),
            () => Message(HttpMethod.Get, "models?limit=100", null),
            TimeSpan.FromSeconds(30),
            Wait,
            key,
            cancellationToken);
        return status == HttpStatusCode.OK ? AiHttp.ReadModelIds(text) : throw AiHttp.Problem(status, text, key, ModelFor(AiSize.Quick));
    }

    /// <summary>The request body, kept apart so tests can compare it with the expected JSON.</summary>
    public static JsonObject Body(AiRequest request, string model)
    {
        var schema = AnthropicSchema.Fit(request.Schema);
        return Body(request, model, schema, schema == request.Schema ? request.SystemPrompt : $"{request.SystemPrompt}\n\n{AnthropicSchema.BlankLine}");
    }

    private static JsonObject Body(AiRequest request, string model, string schema, string system) => new()
    {
        ["model"] = model,
        ["max_tokens"] = MaxTokens,
        ["system"] = new JsonArray(new JsonObject
        {
            ["type"] = "text",
            ["text"] = system,
            ["cache_control"] = new JsonObject { ["type"] = "ephemeral" },
        }),
        ["messages"] = new JsonArray(new JsonObject
        {
            ["role"] = "user",
            ["content"] = request.Input,
        }),
        ["output_config"] = new JsonObject
        {
            ["effort"] = "low",
            ["format"] = new JsonObject
            {
                ["type"] = "json_schema",
                ["schema"] = JsonNode.Parse(schema),
            },
        },
    };

    private HttpRequestMessage Message(HttpMethod method, string path, HttpContent? content)
    {
        var message = new HttpRequestMessage(method, new Uri(new Uri(BaseUrl), path)) { Content = content };
        message.Headers.Add("x-api-key", key);
        message.Headers.Add("anthropic-version", Version);
        return message;
    }

    /// <summary>
    /// The answer from a 200 reply. A refusal or a cut-off answer is a plain error that isn't asked again. Text that
    /// isn't a JSON object is asked once more by the guard.
    /// </summary>
    public static AiReply ReadReply(string body, string model)
    {
        using var document = JsonDocument.Parse(body);
        var root = document.RootElement;
        var usage = ReadUsage(root);
        var stop = root.TryGetProperty("stop_reason", out var reason) ? reason.GetString() : null;
        switch (stop)
        {
            case "refusal":
                throw new AiProviderException(AiProblem.Refused, "The AI declined to answer that one.", "stop_reason refusal") { Usage = usage };
            case "max_tokens":
                throw new AiProviderException(AiProblem.CutOff, "The answer was too long and got cut off.", "stop_reason max_tokens") { Usage = usage };
        }

        var text = root.TryGetProperty("content", out var content) && content.ValueKind == JsonValueKind.Array
            ? string.Concat(content.EnumerateArray()
                .Where(block => block.TryGetProperty("type", out var type) && type.GetString() == "text")
                .Select(block => block.TryGetProperty("text", out var words) ? words.GetString() : null))
            : null;
        var answer = AiHttp.ReadAnswer(text, findObject: false, usage);
        var answeredBy = root.TryGetProperty("model", out var named) && named.GetString() is { Length: > 0 } name ? name : model;
        return new AiReply(answer, answeredBy, usage);
    }

    private static AiUsage? ReadUsage(JsonElement root)
    {
        if (!root.TryGetProperty("usage", out var counts) || counts.ValueKind != JsonValueKind.Object)
        {
            return null;
        }

        var sent = AiHttp.Count(counts, "input_tokens") + AiHttp.Count(counts, "cache_creation_input_tokens") + AiHttp.Count(counts, "cache_read_input_tokens");
        return new AiUsage(sent, AiHttp.Count(counts, "output_tokens"));
    }
}
