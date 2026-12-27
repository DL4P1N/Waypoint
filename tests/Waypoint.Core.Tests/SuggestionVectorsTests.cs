using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in shared/suggest/vectors.json, the cases the phones' shared suggest package runs too
/// (SuggestionVectorsTest.kt), so the PC and both phones suggest the same thing for the same reason, pick the same
/// thing for a short or tired stretch, and keep and learn the same.
/// </summary>
public sealed class SuggestionVectorsTests
{
    private static readonly HashSet<string> PickFields = ["name", "now", "items", "busy", "bedtime", "skipped", "declined", "habits", "suggest", "busyLine", "fifteen", "lowEnergy"];
    private static readonly HashSet<string> ItemFields = ["id", "kind", "title", "due", "time", "end", "parent", "repeats", "done"];
    private static readonly HashSet<string> HabitFields = ["step", "task", "sitting", "day", "runsLate", "hardBlocks"];
    private static readonly HashSet<string> KeptFields = ["name", "stored", "today", "now", "read", "add", "added"];
    private static readonly HashSet<string> LearnFields = ["name", "now", "sittings", "finishes", "answers", "learned"];

    private static readonly Lazy<JsonElement> Vectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "suggest", "vectors.json"))).RootElement);

    public static TheoryData<int, string> Picks() => Named("picks");

    public static TheoryData<int, string> Skips() => Named("skips");

    public static TheoryData<int, string> Declines() => Named("declines");

    public static TheoryData<int, string> Learns() => Named("learns");

    private static TheoryData<int, string> Named(string section)
    {
        var data = new TheoryData<int, string>();
        var index = 0;
        foreach (var item in Vectors.Value.GetProperty(section).EnumerateArray())
        {
            data.Add(index++, item.GetProperty("name").GetString()!);
        }

        return data;
    }

    [Fact]
    public void The_shared_file_holds_enough_cases()
    {
        Assert.True(Vectors.Value.GetProperty("picks").GetArrayLength() >= 40);
        Assert.True(Vectors.Value.GetProperty("skips").GetArrayLength() >= 5);
        Assert.True(Vectors.Value.GetProperty("declines").GetArrayLength() >= 5);
        Assert.True(Vectors.Value.GetProperty("learns").GetArrayLength() >= 5);
    }

    [Theory]
    [MemberData(nameof(Picks))]
    public void Each_shared_pick_is_suggested_for_the_same_reason(int index, string name)
    {
        var item = Case("picks", index, PickFields);
        var now = Moment(item.TryGetProperty("now", out var own) ? own.GetString()! : Vectors.Value.GetProperty("now").GetString()!);
        var today = DateOnly.FromDateTime(now);
        var ends = new Dictionary<long, TimeOnly>();
        var open = item.GetProperty("items").EnumerateArray().Select(entry => Item(entry, ends)).ToList();
        var declined = Strings(item, "declined").ToHashSet(StringComparer.Ordinal);

        // What else work has to stop for goes in front of the items' own events and exams, as the phones list them.
        var others = !item.TryGetProperty("busy", out var busy)
            ? []
            : busy.EnumerateArray().Select(entry => new Commitment(Moment(entry.GetProperty("starts").GetString()!), Moment(entry.GetProperty("ends").GetString()!), entry.GetProperty("label").GetString()!)).ToList();
        DateTime? bedtime = item.TryGetProperty("bedtime", out var bed) ? Moment(bed.GetString()!) : null;
        var commitments = others
            .Concat(NextAction.Commitments(now, null, [], open, stored => ends.TryGetValue(stored.Id, out var end) ? end : null, bedtime))
            .Where(commitment => commitment.Ends > now)
            .OrderBy(commitment => commitment.Starts)
            .ToList();

        var pick = NextAction.Pick(open, commitments, now, Strings(item, "skipped").ToList(), Habits(item.TryGetProperty("habits", out var habits) ? habits : null), declined);
        var busyLine = pick is null ? NextAction.BusyLine(commitments, now) : null;
        var fifteen = EnergyPicks.Pick(open, EnergyLevel.FifteenMinutes, today, declined);
        var lowEnergy = EnergyPicks.Pick(open, EnergyLevel.LowEnergy, today, declined);

        Assert.Equal(Expected(item.GetProperty("suggest")), pick is null ? null : (pick.Item.Id, pick.Reason));
        Assert.Equal(item.TryGetProperty("busyLine", out var line) ? line.GetString() : null, busyLine);
        Assert.Equal(Expected(item.GetProperty("fifteen")), fifteen is null ? null : (fifteen.Item.Id, fifteen.Reason));
        Assert.Equal(Expected(item.GetProperty("lowEnergy")), lowEnergy is null ? null : (lowEnergy.Item.Id, lowEnergy.Reason));
        Assert.False(string.IsNullOrEmpty(name));
    }

    [Theory]
    [MemberData(nameof(Skips))]
    public void Each_shared_skip_is_kept_the_same(int index, string name)
    {
        var item = Case("skips", index, KeptFields);
        var stored = item.GetProperty("stored").GetString();
        var today = DateOnly.ParseExact(item.GetProperty("today").GetString()!, "yyyy-MM-dd", CultureInfo.InvariantCulture);

        Assert.Equal(Strings(item, "read").Order(StringComparer.Ordinal), NextAction.ReadSkipped(stored, today).Order(StringComparer.Ordinal));
        Assert.Equal(item.GetProperty("added").GetString(), NextAction.AddSkipped(stored, today, item.GetProperty("add").GetString()!));
        Assert.False(string.IsNullOrEmpty(name));
    }

    [Theory]
    [MemberData(nameof(Declines))]
    public void Each_shared_decline_is_kept_the_same(int index, string name)
    {
        var item = Case("declines", index, KeptFields);
        var stored = item.GetProperty("stored").GetString();
        var now = Moment(item.GetProperty("now").GetString()!);

        Assert.Equal(Strings(item, "read").Order(StringComparer.Ordinal), NotNowDeclines.Read(stored, now).Order(StringComparer.Ordinal));
        Assert.Equal(item.GetProperty("added").GetString(), NotNowDeclines.Add(stored, item.GetProperty("add").GetString()!, now));
        Assert.False(string.IsNullOrEmpty(name));
    }

    [Theory]
    [MemberData(nameof(Learns))]
    public void Each_shared_history_teaches_the_same(int index, string name)
    {
        var item = Case("learns", index, LearnFields);
        var learned = SuggestionHabits.Learn(
            item.GetProperty("sittings").EnumerateArray().Select(entry => new PastSitting(Kind(entry), entry.GetProperty("onSteps").GetBoolean(), Moment(entry.GetProperty("endedAt").GetString()!), entry.GetProperty("minutes").GetDouble())),
            item.GetProperty("finishes").EnumerateArray().Select(entry => new PastFinish(Kind(entry), Day(entry.GetProperty("due").GetString()!), Day(entry.GetProperty("doneOn").GetString()!))),
            item.GetProperty("answers").EnumerateArray().Select(entry => new PastAnswer(Moment(entry.GetProperty("at").GetString()!), Enum.Parse<ReminderAnswer>(entry.GetProperty("answer").GetString()!))),
            Moment(item.GetProperty("now").GetString()!));
        var expected = Habits(item.GetProperty("learned"));

        Assert.Equal(expected.LearnedStepMinutes, learned.LearnedStepMinutes);
        Assert.Equal(expected.LearnedTaskMinutes, learned.LearnedTaskMinutes);
        Assert.Equal(expected.LearnedSittingMinutes, learned.LearnedSittingMinutes);
        Assert.Equal(expected.LearnedDayMinutes, learned.LearnedDayMinutes);
        Assert.Equal(expected.RunsLate ?? [], learned.RunsLate ?? []);
        Assert.Equal(expected.HardBlocks ?? [], learned.HardBlocks ?? []);
        Assert.False(string.IsNullOrEmpty(name));
    }

    private static JsonElement Case(string section, int index, HashSet<string> fields)
    {
        var item = Vectors.Value.GetProperty(section)[index];
        Unknown(item, fields);
        return item;
    }

    private static void Unknown(JsonElement item, HashSet<string> fields)
    {
        var unknown = item.EnumerateObject().Select(field => field.Name).Where(name => !fields.Contains(name)).ToList();
        Assert.True(unknown.Count == 0, $"Unknown fields: {string.Join(", ", unknown)}");
    }

    /// <summary>One made-up item, as the PC keeps a typed one. An event's end is kept beside it, as the database does.</summary>
    private static StoredItem Item(JsonElement entry, Dictionary<long, TimeOnly> ends)
    {
        Unknown(entry, ItemFields);
        var id = entry.GetProperty("id").GetInt64();
        DateOnly? due = entry.TryGetProperty("due", out var day) ? Day(day.GetString()!) : null;
        TimeOnly? time = entry.TryGetProperty("time", out var at) ? Time(at.GetString()!) : null;
        if (entry.TryGetProperty("end", out var end))
        {
            ends[id] = Time(end.GetString()!);
        }

        return new StoredItem(
            id,
            Kind(entry),
            entry.GetProperty("title").GetString()!,
            due,
            null,
            entry.TryGetProperty("done", out var done) && done.GetBoolean(),
            DueAt: due is { } date && time is { } clock ? new DateTimeOffset(date.ToDateTime(clock)) : null,
            ParentRef: entry.TryGetProperty("parent", out var parent) ? ItemRef.Format(ItemSource.Capture, parent.GetInt64()) : null,
            Recurs: entry.TryGetProperty("repeats", out var repeats) && repeats.GetBoolean() ? new Recurrence(RecurrenceUnit.Week) : null);
    }

    private static SuggestionHabits Habits(JsonElement? entry)
    {
        if (entry is not { } habits)
        {
            return SuggestionHabits.Defaults;
        }

        Unknown(habits, HabitFields);
        return new SuggestionHabits(
            Number(habits, "step"),
            Number(habits, "task"),
            Number(habits, "sitting"),
            Number(habits, "day"),
            habits.TryGetProperty("runsLate", out var late) ? late.EnumerateArray().Select(kind => Enum.Parse<ItemKind>(kind.GetString()!)).ToList() : null,
            habits.TryGetProperty("hardBlocks", out var hard) ? hard.EnumerateArray().Select(block => block.GetInt32()).ToList() : null);
    }

    private static int? Number(JsonElement item, string name) =>
        item.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.Number ? value.GetInt32() : null;

    private static (long Id, string Why)? Expected(JsonElement expected) =>
        expected.ValueKind == JsonValueKind.Null ? null : (expected.GetProperty("id").GetInt64(), expected.GetProperty("why").GetString()!);

    private static IEnumerable<string> Strings(JsonElement item, string name) =>
        item.TryGetProperty(name, out var list) ? list.EnumerateArray().Select(entry => entry.GetString()!).ToList() : [];

    private static ItemKind Kind(JsonElement entry) => Enum.Parse<ItemKind>(entry.GetProperty("kind").GetString()!);

    private static DateTime Moment(string text) => DateTime.ParseExact(text, "yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture);

    private static DateOnly Day(string text) => DateOnly.ParseExact(text, "yyyy-MM-dd", CultureInfo.InvariantCulture);

    private static TimeOnly Time(string text) => TimeOnly.ParseExact(text, "HH:mm", CultureInfo.InvariantCulture);
}
