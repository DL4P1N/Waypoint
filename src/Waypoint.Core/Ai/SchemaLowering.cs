using System.Text.Json.Nodes;

namespace Waypoint.Core.Ai;

/// <summary>
/// Rewrites a schema for endpoints that turn down type arrays such as <c>["string", "null"]</c>, by spelling each one
/// as an <c>anyOf</c> of single types. Gemini's OpenAI-compatible endpoint is the one known to need it. The meaning is
/// the same, so <see cref="AiSchema.Validate"/> checks the answer against the original either way.
/// </summary>
public static class SchemaLowering
{
    /// <summary>Whether the endpoint at <paramref name="baseUrl"/> needs type arrays rewritten.</summary>
    public static bool Needed(string? baseUrl) =>
        Uri.TryCreate(baseUrl, UriKind.Absolute, out var uri)
        && uri.Host.EndsWith("generativelanguage.googleapis.com", StringComparison.OrdinalIgnoreCase);

    public static string Lower(string schema) =>
        JsonNode.Parse(schema) is JsonObject root ? LowerNode(root).ToJsonString() : schema;

    private static JsonObject LowerNode(JsonObject schema)
    {
        var lowered = new JsonObject();
        foreach (var (name, value) in schema)
        {
            lowered[name] = name switch
            {
                "properties" when value is JsonObject properties => LowerProperties(properties),
                "items" when value is JsonObject items => LowerNode(items),
                "anyOf" when value is JsonArray choices => new JsonArray([.. choices.Select(option => option is JsonObject one ? LowerNode(one) : option?.DeepClone())]),
                _ => value?.DeepClone(),
            };
        }

        if (lowered["type"] is not JsonArray types)
        {
            return lowered;
        }

        // Each type becomes its own option, carrying what belongs to it. The description stays on the outside.
        var options = new JsonArray();
        foreach (var type in types.Select(type => type?.GetValue<string>()).OfType<string>())
        {
            var option = new JsonObject { ["type"] = type };
            if (type != "null")
            {
                foreach (var (name, value) in lowered)
                {
                    if (name is not ("type" or "description"))
                    {
                        option[name] = value?.DeepClone();
                    }
                }
            }

            options.Add(option);
        }

        var outside = new JsonObject { ["anyOf"] = options };
        if (lowered["description"] is { } description)
        {
            outside["description"] = description.DeepClone();
        }

        return outside;
    }

    private static JsonObject LowerProperties(JsonObject properties)
    {
        var lowered = new JsonObject();
        foreach (var (name, value) in properties)
        {
            lowered[name] = value is JsonObject property ? LowerNode(property) : value?.DeepClone();
        }

        return lowered;
    }
}
