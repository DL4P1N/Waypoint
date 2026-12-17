using System.Collections.Concurrent;
using System.Globalization;
using System.Text.Json;

namespace Waypoint.Core.Ai;

/// <summary>
/// An in-house checker for the JSON Schema subset in docs/design/ai-plan.md 3.4, so no package is needed. Every AI reply is
/// checked with <see cref="Validate"/> before the feature reads it, and <see cref="SubsetProblems"/> keeps the
/// schemas themselves inside the subset that every provider can take.
/// </summary>
/// <remarks>
/// The subset: <c>type</c> (one type, or a type array for nullable values), <c>enum</c>, <c>properties</c>,
/// <c>required</c> listing every property, <c>additionalProperties: false</c>, <c>items</c> and <c>description</c>.
/// <c>anyOf</c> is only made by <see cref="SchemaLowering"/>, so the checker reads it but the subset leaves it out.
/// </remarks>
public static class AiSchema
{
    private static readonly HashSet<string> SubsetKeywords = ["type", "enum", "properties", "required", "additionalProperties", "items", "description"];

    private static readonly HashSet<string> SubsetTypes = ["object", "array", "string", "integer", "number", "boolean", "null"];

    private static readonly ConcurrentDictionary<string, JsonElement?> Parsed = new(StringComparer.Ordinal);

    /// <summary>
    /// Null when <paramref name="json"/> fits <paramref name="schema"/>, otherwise one short problem to send back to
    /// the model, such as "items[0].kind should be one of task, deadline". A schema that can't be read checks nothing.
    /// </summary>
    /// <param name="requireAll">
    /// Whether a field the schema requires but the answer leaves out is a problem. Off for replies: each feature's
    /// parser already fills in what's missing, so a reply isn't asked again for a field the feature can do without.
    /// A wrong type, a value outside an enum, or a field that isn't allowed is always a problem.
    /// </param>
    public static string? Validate(JsonElement json, string schema, bool requireAll = false) =>
        Parse(schema) is { } root ? Check(json, root, "", requireAll) : null;

    /// <summary>Everything in <paramref name="schema"/> that's outside the subset. Empty when it fits.</summary>
    public static IReadOnlyList<string> SubsetProblems(string schema)
    {
        var problems = new List<string>();
        try
        {
            using var document = JsonDocument.Parse(schema);
            Walk(document.RootElement, "$", problems);
        }
        catch (JsonException exception)
        {
            problems.Add($"the schema isn't JSON: {exception.Message}");
        }

        return problems;
    }

    private static JsonElement? Parse(string schema) => Parsed.GetOrAdd(schema, static text =>
    {
        try
        {
            using var document = JsonDocument.Parse(text);
            return document.RootElement.ValueKind == JsonValueKind.Object ? document.RootElement.Clone() : null;
        }
        catch (JsonException)
        {
            return null;
        }
    });

    private static string? Check(JsonElement value, JsonElement schema, string path, bool requireAll)
    {
        if (schema.ValueKind != JsonValueKind.Object)
        {
            return null;
        }

        if (schema.TryGetProperty("anyOf", out var anyOf) && anyOf.ValueKind == JsonValueKind.Array)
        {
            string? first = null;
            foreach (var option in anyOf.EnumerateArray())
            {
                if (Check(value, option, path, requireAll) is not { } problem)
                {
                    first = null;
                    break;
                }

                first ??= problem;
            }

            if (first is not null)
            {
                return first;
            }
        }

        if (schema.TryGetProperty("type", out var type) && !Matches(value, type))
        {
            return $"{Name(path)} should be {Describe(type)}";
        }

        if (schema.TryGetProperty("enum", out var choices) && choices.ValueKind == JsonValueKind.Array
            && value.ValueKind != JsonValueKind.Null && !choices.EnumerateArray().Any(choice => JsonElement.DeepEquals(choice, value)))
        {
            var listed = string.Join(", ", choices.EnumerateArray().Where(choice => choice.ValueKind != JsonValueKind.Null).Select(choice => choice.ToString()));
            return $"{Name(path)} should be one of {listed}";
        }

        return value.ValueKind switch
        {
            JsonValueKind.Object => CheckObject(value, schema, path, requireAll),
            JsonValueKind.Array when schema.TryGetProperty("items", out var items) => CheckArray(value, items, path, requireAll),
            _ => null,
        };
    }

    private static string? CheckObject(JsonElement value, JsonElement schema, string path, bool requireAll)
    {
        var properties = schema.TryGetProperty("properties", out var listed) && listed.ValueKind == JsonValueKind.Object ? listed : (JsonElement?)null;

        if (requireAll && schema.TryGetProperty("required", out var required) && required.ValueKind == JsonValueKind.Array)
        {
            foreach (var name in required.EnumerateArray())
            {
                if (name.GetString() is { } field && !value.TryGetProperty(field, out _))
                {
                    return $"{Name(path)} is missing \"{field}\"";
                }
            }
        }

        var closed = schema.TryGetProperty("additionalProperties", out var extra) && extra.ValueKind == JsonValueKind.False;
        foreach (var property in value.EnumerateObject())
        {
            if (properties is { } known && known.TryGetProperty(property.Name, out var fieldSchema))
            {
                if (Check(property.Value, fieldSchema, Join(path, property.Name), requireAll) is { } problem)
                {
                    return problem;
                }
            }
            else if (closed)
            {
                return $"{Name(path)} has a field that isn't allowed: \"{property.Name}\"";
            }
        }

        return null;
    }

    private static string? CheckArray(JsonElement value, JsonElement items, string path, bool requireAll)
    {
        var index = 0;
        foreach (var item in value.EnumerateArray())
        {
            if (Check(item, items, $"{path}[{index.ToString(CultureInfo.InvariantCulture)}]", requireAll) is { } problem)
            {
                return problem;
            }

            index++;
        }

        return null;
    }

    private static bool Matches(JsonElement value, JsonElement type) => type.ValueKind switch
    {
        JsonValueKind.String => IsType(value, type.GetString()),
        JsonValueKind.Array => type.EnumerateArray().Any(one => IsType(value, one.GetString())),
        _ => true,
    };

    private static bool IsType(JsonElement value, string? type) => type switch
    {
        "object" => value.ValueKind == JsonValueKind.Object,
        "array" => value.ValueKind == JsonValueKind.Array,
        "string" => value.ValueKind == JsonValueKind.String,
        "integer" => value.ValueKind == JsonValueKind.Number && value.TryGetInt64(out _),
        "number" => value.ValueKind == JsonValueKind.Number,
        "boolean" => value.ValueKind is JsonValueKind.True or JsonValueKind.False,
        "null" => value.ValueKind == JsonValueKind.Null,
        _ => true,
    };

    private static string Describe(JsonElement type) => type.ValueKind == JsonValueKind.Array
        ? string.Join(" or ", type.EnumerateArray().Select(one => Article(one.GetString())))
        : Article(type.GetString());

    private static string Article(string? type) => type switch
    {
        "object" => "an object",
        "array" => "a list",
        "string" => "text",
        "integer" => "a whole number",
        "number" => "a number",
        "boolean" => "true or false",
        "null" => "null",
        _ => type ?? "something else",
    };

    private static string Join(string path, string name) => path.Length == 0 ? name : $"{path}.{name}";

    private static string Name(string path) => path.Length == 0 ? "the answer" : path;

    private static void Walk(JsonElement schema, string path, List<string> problems)
    {
        if (schema.ValueKind != JsonValueKind.Object)
        {
            problems.Add($"{path} isn't a schema object");
            return;
        }

        foreach (var keyword in schema.EnumerateObject())
        {
            if (!SubsetKeywords.Contains(keyword.Name))
            {
                problems.Add($"{path} uses \"{keyword.Name}\", which is outside the subset");
            }
        }

        if (!schema.TryGetProperty("type", out var type))
        {
            problems.Add($"{path} has no type");
            return;
        }

        var types = type.ValueKind == JsonValueKind.Array ? type.EnumerateArray().Select(one => one.GetString()).ToList() : [type.GetString()];
        foreach (var name in types.Where(name => name is null || !SubsetTypes.Contains(name)))
        {
            problems.Add($"{path} has the type \"{name}\", which is outside the subset");
        }

        if (types.Contains("object"))
        {
            WalkObject(schema, path, problems);
        }

        if (types.Contains("array"))
        {
            if (schema.TryGetProperty("items", out var items))
            {
                Walk(items, path + "[]", problems);
            }
            else
            {
                problems.Add($"{path} is a list with no items schema");
            }
        }
    }

    private static void WalkObject(JsonElement schema, string path, List<string> problems)
    {
        if (!schema.TryGetProperty("additionalProperties", out var extra) || extra.ValueKind != JsonValueKind.False)
        {
            problems.Add($"{path} needs \"additionalProperties\": false");
        }

        var names = new List<string>();
        if (schema.TryGetProperty("properties", out var properties) && properties.ValueKind == JsonValueKind.Object)
        {
            foreach (var property in properties.EnumerateObject())
            {
                names.Add(property.Name);
                Walk(property.Value, $"{path}.{property.Name}", problems);
            }
        }

        var required = schema.TryGetProperty("required", out var listed) && listed.ValueKind == JsonValueKind.Array
            ? listed.EnumerateArray().Select(name => name.GetString()).ToHashSet()
            : [];
        foreach (var name in names.Where(name => !required.Contains(name)))
        {
            problems.Add($"{path}.{name} isn't listed in \"required\"");
        }

        foreach (var name in required.Where(name => name is null || !names.Contains(name)))
        {
            problems.Add($"{path} requires \"{name}\", which isn't a property");
        }
    }
}
