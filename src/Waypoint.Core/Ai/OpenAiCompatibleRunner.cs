using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Ai;

/// <summary>
/// Any OpenAI-compatible endpoint (OpenAI, Gemini, OpenRouter, Ollama, LM Studio or a typed address), through
/// <c>POST {base}/chat/completions</c> with plain <see cref="HttpClient"/>. Only <c>model</c>, <c>messages</c> and
/// <c>response_format</c> are sent, since some reasoning models turn down a temperature or a token cap.
/// </summary>
/// <remarks>
/// Endpoints differ in how they hold an answer to a schema, so it tries a ladder of three rungs and remembers the
/// first that gave an answer in the right shape for each address and model: (1) a strict json_schema, (2) json_object with the schema in the
/// system prompt, (3) plain text asking for only the JSON, taking the first <c>{...}</c> from the reply. A key is
/// only sent over https, or over http to this PC.
/// </remarks>
/// <param name="http">Makes the client. It's never disposed here, so it can be shared.</param>
/// <param name="baseUrl">Such as https://api.openai.com/v1 or http://localhost:11434/v1.</param>
/// <param name="key">The API key, or null for a model on this PC that needs none. Never logged.</param>
/// <param name="preferences">Where the working rung is remembered. Null to start at the first rung each time.</param>
public sealed class OpenAiCompatibleRunner(
    Func<HttpClient> http,
    string baseUrl,
    string? key,
    string quickModel,
    string? writingModel = null,
    IPreferences? preferences = null) : IAiRunner
{
    public const string JsonOnlyLine = "Reply with only one JSON object that matches this JSON Schema, with no other words:";

    public AiProviderKind Kind => AiProviderKind.OpenAiCompatible;

    public string BaseUrl { get; } = baseUrl.Trim().TrimEnd('/');

    /// <summary>Stands in for waiting between busy retries. Tests replace it.</summary>
    internal AiHttp.Wait Wait { get; init; } = AiHttp.RealWait;

    /// <summary>The rung that worked on the last call, for Test it to report and remember.</summary>
    public int? LastRung { get; private set; }

    /// <summary>Where this one starts, once a reply showed the rung before it isn't held to.</summary>
    private int? _from;

    private bool Local => AiTimeouts.IsLocal(BaseUrl);

    public string ModelFor(AiSize size) =>
        size == AiSize.Writing && !string.IsNullOrWhiteSpace(writingModel) ? writingModel.Trim() : quickModel.Trim();

    public async Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken)
    {
        var model = ModelFor(request.Size);
        var rung = _from ?? (preferences is null ? 1 : AiSettingsStore.GetRung(preferences, BaseUrl, model) ?? 1);
        AiUsage? spent = null;
        var schema = SchemaLowering.Needed(BaseUrl) ? SchemaLowering.Lower(request.Schema) : request.Schema;
        while (true)
        {
            var (status, text) = await SendAsync("chat/completions", HttpMethod.Post, Body(request, model, rung, schema), AiTimeouts.For(request.Size, Local), cancellationToken);
            if (status == HttpStatusCode.OK)
            {
                AiReply reply;
                try
                {
                    reply = ReadReply(text, model);
                }
                catch (AiInvalidReplyException invalid) when (rung == 1)
                {
                    spent = AiUsage.Sum(spent, invalid.Usage);
                    _from = ++rung;
                    continue;
                }

                // An endpoint can take a strict schema and ignore it: OpenRouter passes one on to models that don't
                // support it (openrouter.ai/docs/guides/routing/provider-selection). The model never saw the schema
                // then, so it's asked again with it in the prompt.
                if (rung == 1 && AiSchema.Validate(reply.Json, request.Schema, requireAll: true) is not null)
                {
                    spent = AiUsage.Sum(spent, reply.Usage);
                    _from = ++rung;
                    continue;
                }

                if (AiJson.Check(reply.Json, request.Schema) is null)
                {
                    Remember(model, rung);
                }

                return reply with { Usage = AiUsage.Sum(spent, reply.Usage) };
            }

            if (rung < 3 && IsFormatRefused(status, text))
            {
                rung++;
                continue;
            }

            throw AiHttp.Problem(status, text, key, model);
        }
    }

    /// <summary>The models the endpoint lists. Some local servers list none, and a model can always be typed.</summary>
    public async Task<IReadOnlyList<string>> ListModelsAsync(CancellationToken cancellationToken)
    {
        var (status, text) = await SendAsync("models", HttpMethod.Get, null, TimeSpan.FromSeconds(30), cancellationToken);
        return status == HttpStatusCode.OK ? AiHttp.ReadModelIds(text) : throw AiHttp.Problem(status, text, key, ModelFor(AiSize.Quick));
    }

    /// <summary>The request body on <paramref name="rung"/>, kept apart so tests can compare it with the expected JSON.</summary>
    public static JsonObject Body(AiRequest request, string model, int rung, string schema)
    {
        var system = rung == 1 ? request.SystemPrompt : $"{request.SystemPrompt}\n\n{JsonOnlyLine}\n{schema}";
        var body = new JsonObject
        {
            ["model"] = model,
            ["messages"] = new JsonArray(
                new JsonObject { ["role"] = "system", ["content"] = system },
                new JsonObject { ["role"] = "user", ["content"] = request.Input }),
        };

        if (rung == 1)
        {
            body["response_format"] = new JsonObject
            {
                ["type"] = "json_schema",
                ["json_schema"] = new JsonObject
                {
                    ["name"] = "reply",
                    ["strict"] = true,
                    ["schema"] = JsonNode.Parse(schema),
                },
            };
        }
        else if (rung == 2)
        {
            body["response_format"] = new JsonObject { ["type"] = "json_object" };
        }

        return body;
    }

    /// <summary>
    /// The answer from a 200 reply. A refusal or a cut-off answer is a plain error that isn't asked again. The first
    /// <c>{...}</c> is taken on every rung, since some models wrap the JSON in a code fence even when asked not to.
    /// </summary>
    public static AiReply ReadReply(string body, string model)
    {
        using var document = JsonDocument.Parse(body);
        var root = document.RootElement;
        AiUsage? usage = root.TryGetProperty("usage", out var counts) && counts.ValueKind == JsonValueKind.Object
            ? new AiUsage(AiHttp.Count(counts, "prompt_tokens"), AiHttp.Count(counts, "completion_tokens"))
            : null;
        if (!root.TryGetProperty("choices", out var choices) || choices.ValueKind != JsonValueKind.Array || choices.GetArrayLength() == 0)
        {
            throw new AiInvalidReplyException("there was no answer") { Usage = usage };
        }

        var choice = choices[0];
        var finish = choice.TryGetProperty("finish_reason", out var reason) && reason.ValueKind == JsonValueKind.String ? reason.GetString() : null;
        var message = choice.TryGetProperty("message", out var said) && said.ValueKind == JsonValueKind.Object ? said : default;
        if (finish == "content_filter"
            || (message.ValueKind == JsonValueKind.Object && message.TryGetProperty("refusal", out var refusal) && refusal.ValueKind == JsonValueKind.String && refusal.GetString() is { Length: > 0 }))
        {
            throw new AiProviderException(AiProblem.Refused, "The AI declined to answer that one.", $"finish_reason {finish}") { Usage = usage };
        }

        if (finish == "length")
        {
            throw new AiProviderException(AiProblem.CutOff, "The answer was too long and got cut off. A model with a larger context may help.", "finish_reason length") { Usage = usage };
        }

        var text = message.ValueKind == JsonValueKind.Object && message.TryGetProperty("content", out var content) && content.ValueKind == JsonValueKind.String
            ? content.GetString()
            : null;
        var answer = AiHttp.ReadAnswer(text, findObject: true, usage);
        var answeredBy = root.TryGetProperty("model", out var named) && named.ValueKind == JsonValueKind.String && named.GetString() is { Length: > 0 } name ? name : model;
        return new AiReply(answer, answeredBy, usage);
    }

    /// <summary>A 400 or 422 that's about the format asked for, not the key, credit or length, so the next rung may work.</summary>
    private static bool IsFormatRefused(HttpStatusCode status, string body)
    {
        if (status is not (HttpStatusCode.BadRequest or HttpStatusCode.UnprocessableEntity))
        {
            return false;
        }

        var problem = AiHttp.Problem(status, body, null, "");
        return problem.Problem == AiProblem.Rejected;
    }

    private void Remember(string model, int rung)
    {
        LastRung = rung;
        if (preferences is not null && AiSettingsStore.GetRung(preferences, BaseUrl, model) != rung)
        {
            try
            {
                AiSettingsStore.SetRung(preferences, BaseUrl, model, rung);
            }
            catch (Exception exception) when (exception is not OutOfMemoryException)
            {
                // Only a shortcut for next time. The answer matters more.
            }
        }
    }

    private async Task<(HttpStatusCode Status, string Body)> SendAsync(string path, HttpMethod method, JsonObject? body, TimeSpan limit, CancellationToken cancellationToken)
    {
        if (!Uri.TryCreate($"{BaseUrl}/{path}", UriKind.Absolute, out var address) || address.Scheme is not ("http" or "https"))
        {
            throw new AiProviderException(AiProblem.Offline, "That address isn't a web address Waypoint can use. It should look like https://api.example.com/v1.");
        }

        if (key is not null && !AiKeys.MaySendKeyTo(address))
        {
            throw new AiProviderException(AiProblem.Rejected, "A key is only sent over https, or to a model on this PC. Check the address starts with https://.");
        }

        return await AiHttp.SendAsync(
            http(),
            () =>
            {
                var message = new HttpRequestMessage(method, address) { Content = body is null ? null : AiHttp.Json(body) };
                if (key is not null)
                {
                    message.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", key);
                }

                return message;
            },
            limit,
            Wait,
            key,
            cancellationToken);
    }
}
