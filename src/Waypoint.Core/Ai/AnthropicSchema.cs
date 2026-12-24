using System.Collections.Concurrent;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Ai;

/// <summary>
/// Fits a schema inside Anthropic's limits. Claude 5.5 and earlier turn down a request with more than 16 parameters
/// that take more than one type, and every <c>["string", "null"]</c> is one of those
/// (platform.claude.com/docs/en/build-with-claude/structured-outputs/earlier-models, "Complexity limits"). A schema over
/// the limit is sent with its nullable text as plain text, where blank stands for null, and the reply is turned back,
/// so what the model can say and what the features read stay the same. Fields stay required, since an optional one can be
/// skipped and is counted too.
/// </summary>
public static class AnthropicSchema
{
    public const int MostUnions = 16;

    /// <summary>Added to the rules when blanks stand for nulls, since those talk about null.</summary>
    public const string BlankLine = "Where a field should be null but the format only takes text, give an empty string.";

    private static readonly ConcurrentDictionary<string, string> Fitted = new(StringComparer.Ordinal);

    /// <summary><paramref name="schema"/> as it's sent. The same text when it's already inside the limit.</summary>
    public static string Fit(string schema) => Fitted.GetOrAdd(schema, static text =>
    {
        if (JsonNode.Parse(text) is not JsonObject root || Unions(root) <= MostUnions)
        {
            return text;
        }

        Lower(root);
        return root.ToJsonString();
    });

    /// <summary><paramref name="answer"/> with the blanks that stood for null made null, going by the schema as it was.</summary>
    public static JsonElement Restore(JsonElement answer, string schema)
    {
        if (ReferenceEquals(Fit(schema), schema) || Fit(schema) == schema)
        {
            return answer;
        }

        using var document = JsonDocument.Parse(schema);
        return JsonSerializer.SerializeToElement(Raise(JsonNode.Parse(answer.GetRawText()), document.RootElement));
    }

    /// <summary>How many parameters take more than one type.</summary>
    public static int Unions(JsonNode? node) => node switch
    {
        JsonObject schema => (schema["type"] is JsonArray || schema["anyOf"] is JsonArray ? 1 : 0) + schema.Sum(field => Unions(field.Value)),
        JsonArray array => array.Sum(Unions),
        _ => 0,
    };

    private static void Lower(JsonNode? node)
    {
        if (node is JsonArray array)
        {
            foreach (var one in array)
            {
                Lower(one);
            }
        }

        if (node is not JsonObject schema)
        {
            return;
        }

        foreach (var (_, value) in schema.ToList())
        {
            Lower(value);
        }

        if (schema["type"] is JsonArray types && schema["enum"] is null && types.Count == 2
            && types.Select(type => type?.ToString()).ToHashSet().SetEquals(["string", "null"]))
        {
            schema["type"] = "string";
            schema["description"] = schema["description"] is { } said ? $"{said}, or empty for null" : "Empty for null";
        }
    }

    private static JsonNode? Raise(JsonNode? value, JsonElement schema)
    {
        switch (value)
        {
            case JsonObject answer when schema.TryGetProperty("properties", out var properties):
                foreach (var (name, field) in answer.ToList())
                {
                    if (properties.TryGetProperty(name, out var expected))
                    {
                        answer[name] = Raise(field, expected)?.DeepClone();
                    }
                }

                return answer;
            case JsonArray list when schema.TryGetProperty("items", out var items):
                return new JsonArray([.. list.Select(item => Raise(item, items)?.DeepClone())]);
            case JsonValue text when text.TryGetValue<string>(out var words) && TakesNull(schema)
                && (string.IsNullOrWhiteSpace(words) || words.Trim().Equals("null", StringComparison.OrdinalIgnoreCase)):
                return null;
            default:
                return value;
        }
    }

    private static bool TakesNull(JsonElement schema) =>
        schema.TryGetProperty("type", out var type) && type.ValueKind == JsonValueKind.Array && type.EnumerateArray().Any(one => one.GetString() == "null");
}
