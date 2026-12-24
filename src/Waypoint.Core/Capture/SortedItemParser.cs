using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Budget;

namespace Waypoint.Core.Capture;

public static class SortedItemParser
{
    public static IReadOnlyList<SortedItem> Parse(string json)
    {
        using var document = JsonDocument.Parse(json);
        return Parse(document.RootElement);
    }

    /// <summary>
    /// Reads the items. Only a kind and a title are needed: a weaker model that isn't held to the schema leaves out what
    /// would be null, so anything else that's missing is read as null.
    /// </summary>
    public static IReadOnlyList<SortedItem> Parse(JsonElement root)
    {
        var items = new List<SortedItem>();
        if (!root.TryGetProperty("items", out var elements) || elements.ValueKind != JsonValueKind.Array)
        {
            return OtherParts.Any(part => root.TryGetProperty(part, out _)) ? items : throw Missing("the answer", "items");
        }

        foreach (var (index, element) in elements.EnumerateArray().Index())
        {
            var title = Needed(element, "title", "items", index)?.Trim();
            if (string.IsNullOrEmpty(title))
            {
                continue;
            }

            items.Add(new SortedItem(
                ParseKind(Needed(element, "kind", "items", index)),
                title,
                ParseDate(element, "due_date"),
                ParseAmount(element, "amount_cents"),
                ParseTime(element),
                ParseReminders(element),
                ParseRepeat(element),
                ParseSteps(element),
                ParseRecurrence(element),
                ParseText(element, "category"),
                element.TryGetProperty("one_off", out var oneOff) && oneOff.ValueKind == JsonValueKind.True,
                ParseText(element, "about"),
                EndTime: ParseTime(element, "end_time"),
                Dose: element.TryGetProperty("dose", out var dose) && dose.ValueKind == JsonValueKind.True));
        }

        return items;
    }

    /// <summary>What a reply can say without any items.</summary>
    private static readonly string[] OtherParts = ["answer", "changes", "ops", "budget_ops"];

    /// <summary>The text of a field that has to be there. The retry repeats the problem, so it names the field.</summary>
    private static string? Needed(JsonElement element, string name, string list, int index)
    {
        if (element.ValueKind != JsonValueKind.Object || !element.TryGetProperty(name, out var value))
        {
            throw Missing(string.Create(CultureInfo.InvariantCulture, $"{list}[{index}]"), name);
        }

        return value.ValueKind == JsonValueKind.String ? value.GetString() : null;
    }

    private static Ai.AiInvalidReplyException Missing(string where, string name) => new($"{where} is missing \"{name}\"");

    /// <summary>Reads the changes and answer alongside the items.</summary>
    public static CaptureResult ParseResult(JsonElement root) =>
        new(Parse(root), ParseChanges(root), ParseText(root, "answer"), ParseBudget(root), ParseBudgetOps(root), ParseOps(root), ParseText(root, "focus_ref"));

    /// <summary>Reads a nudge plan, skipping events it can't place.</summary>
    public static IReadOnlyList<EventNudges> ParseNudges(JsonElement root)
    {
        var plans = new List<EventNudges>();
        if (!root.TryGetProperty("plans", out var elements) || elements.ValueKind != JsonValueKind.Array)
        {
            throw Missing("the answer", "plans");
        }

        foreach (var (index, plan) in elements.EnumerateArray().Index())
        {
            if (ItemRef.TryParse(Needed(plan, "ref", "plans", index), out var source, out var id) && source == ItemSource.Calendar)
            {
                plans.Add(new EventNudges(id, ParseReminders(plan) ?? []));
            }
        }

        return plans;
    }

    private static IReadOnlyList<ItemChange> ParseChanges(JsonElement root)
    {
        var changes = new List<ItemChange>();
        if (!root.TryGetProperty("changes", out var elements) || elements.ValueKind != JsonValueKind.Array)
        {
            return changes;
        }

        foreach (var (index, element) in elements.EnumerateArray().Index())
        {
            if (ItemRef.TryParse(Needed(element, "ref", "changes", index), out var source, out var id)
                && Enum.TryParse<ChangeAction>(Needed(element, "action", "changes", index)?.Replace("_", ""), ignoreCase: true, out var action))
            {
                changes.Add(new ItemChange(
                    source,
                    id,
                    action,
                    ParseText(element, "title"),
                    ParseDate(element, "due_date"),
                    ParseTime(element),
                    ParseSteps(element)));
            }
        }

        return changes;
    }

    private static IReadOnlyList<PlannedStep>? ParseSteps(JsonElement item)
    {
        if (!item.TryGetProperty("steps", out var steps) || steps.ValueKind != JsonValueKind.Array)
        {
            return null;
        }

        var parsed = new List<PlannedStep>();
        foreach (var step in steps.EnumerateArray())
        {
            if (ParseText(step, "title") is { } title)
            {
                var hasTime = DateTime.TryParseExact(ParseText(step, "at"), "yyyy-MM-ddTHH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var at);
                parsed.Add(new PlannedStep(title, hasTime ? at : null));
            }
        }

        return parsed.Count > 0 ? parsed : null;
    }

    private static Recurrence? ParseRecurrence(JsonElement item) =>
        item.TryGetProperty("recurrence", out var element)
        && element.ValueKind == JsonValueKind.Object
        && Enum.TryParse<RecurrenceUnit>(ParseText(element, "unit"), ignoreCase: true, out var unit)
            ? new Recurrence(unit, ParseNumber(element, "interval") ?? 1)
            : null;

    private static long? ParseBudget(JsonElement root) => ParseAmount(root, "monthly_budget_cents");

    private static IReadOnlyList<BudgetOp> ParseBudgetOps(JsonElement root)
    {
        var ops = new List<BudgetOp>();
        if (!root.TryGetProperty("budget_ops", out var elements) || elements.ValueKind != JsonValueKind.Array)
        {
            return ops;
        }

        foreach (var (index, element) in elements.EnumerateArray().Index())
        {
            if (Enum.TryParse<BudgetOpKind>(Needed(element, "op", "budget_ops", index)?.Replace("_", ""), ignoreCase: true, out var kind)
                && ParseText(element, "name") is { } name)
            {
                ops.Add(new BudgetOp(
                    kind,
                    name,
                    ParseAmount(element, "amount_cents"),
                    ParseText(element, "category"),
                    ParseNumber(element, "hours"),
                    ParseText(element, "reason")));
            }
        }

        return ops;
    }

    /// <summary>Reads assistant ops, skipping any kind this version doesn't know.</summary>
    private static IReadOnlyList<AssistantOp> ParseOps(JsonElement root)
    {
        var ops = new List<AssistantOp>();
        if (!root.TryGetProperty("ops", out var elements) || elements.ValueKind != JsonValueKind.Array)
        {
            return ops;
        }

        foreach (var (index, element) in elements.EnumerateArray().Index())
        {
            if (AssistantOps.TryParseKind(Needed(element, "op", "ops", index), out var kind))
            {
                ops.Add(new AssistantOp(
                    kind,
                    ParseText(element, "name"),
                    ParseText(element, "text"),
                    ParseEntries(element),
                    ParseAmount(element, "amount_cents"),
                    ParseMoment(element, "at"),
                    ParseMoment(element, "until"),
                    ParseText(element, "next"),
                    ParseText(element, "account")));
            }
        }

        return ops;
    }

    private static IReadOnlyList<string>? ParseEntries(JsonElement element) =>
        element.TryGetProperty("entries", out var entries) && entries.ValueKind == JsonValueKind.Array
            ? entries.EnumerateArray().Where(entry => entry.ValueKind == JsonValueKind.String).Select(entry => entry.GetString()!).ToList()
            : null;

    private static DateTime? ParseMoment(JsonElement element, string name) =>
        DateTime.TryParseExact(ParseText(element, name), "yyyy-MM-ddTHH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var moment) ? moment : null;

    private static string? ParseText(JsonElement element, string name) =>
        element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String && !string.IsNullOrWhiteSpace(value.GetString())
            ? value.GetString()!.Trim()
            : null;

    private static IReadOnlyList<PlannedReminder>? ParseReminders(JsonElement item)
    {
        if (!item.TryGetProperty("reminders", out var reminders) || reminders.ValueKind != JsonValueKind.Array)
        {
            return null;
        }

        var parsed = new List<PlannedReminder>();
        foreach (var reminder in reminders.EnumerateArray())
        {
            if (DateTime.TryParseExact(
                ParseText(reminder, "at"),
                "yyyy-MM-ddTHH:mm",
                CultureInfo.InvariantCulture,
                DateTimeStyles.None,
                out var at))
            {
                parsed.Add(new PlannedReminder(at, ParseText(reminder, "message")));
            }
        }

        return parsed.Count > 0 ? parsed : null;
    }

    private static int? ParseRepeat(JsonElement item) => ParseNumber(item, "repeat_minutes");

    private static int? ParseNumber(JsonElement item, string name) =>
        item.TryGetProperty(name, out var element) && element.ValueKind == JsonValueKind.Number && element.TryGetInt32(out var number) ? number : null;

    private static TimeOnly? ParseTime(JsonElement item, string name = "due_time") =>
        item.TryGetProperty(name, out var element)
        && element.ValueKind == JsonValueKind.String
        && TimeOnly.TryParseExact(element.GetString(), "HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var time)
            ? time
            : null;

    private static ItemKind ParseKind(string? kind) =>
        Enum.TryParse<ItemKind>(kind, ignoreCase: true, out var parsed) ? parsed : ItemKind.Note;

    private static DateOnly? ParseDate(JsonElement item, string name) =>
        item.TryGetProperty(name, out var element)
        && element.ValueKind == JsonValueKind.String
        && DateOnly.TryParseExact(element.GetString(), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date)
            ? date
            : null;

    private static long? ParseAmount(JsonElement item, string name) =>
        item.TryGetProperty(name, out var element) && element.ValueKind == JsonValueKind.Number && element.TryGetInt64(out var cents) ? cents : null;
}
