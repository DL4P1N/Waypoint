using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in tests/vectors/dose-questions.json, the cases the phone's Doses runs too, so "did I take my
/// meds?" is read and answered the same way on both.
/// </summary>
public sealed class DoseQuestionVectorsTests
{
    private static readonly Lazy<JsonDocument> Vectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "vectors", "dose-questions.json"))));

    public static TheoryData<int, string> Cases()
    {
        var data = new TheoryData<int, string>();
        var index = 0;
        foreach (var item in Vectors.Value.RootElement.GetProperty("cases").EnumerateArray())
        {
            data.Add(index++, item.GetProperty("in").GetString()!);
        }

        return data;
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public void Each_shared_case_reads_and_answers_as_expected(int index, string input)
    {
        var root = Vectors.Value.RootElement;
        var item = root.GetProperty("cases")[index];
        // A case's own "now" is when it's asked, so the hours around midnight are covered. Otherwise the file's.
        var now = DateTime.Parse((item.TryGetProperty("now", out var asked) ? asked : root.GetProperty("now")).GetString()!, CultureInfo.InvariantCulture);
        var question = Doses.ParseQuestion(input);
        if (item.TryGetProperty("question", out var none) && none.ValueKind == JsonValueKind.Null)
        {
            Assert.Null(question);
            return;
        }

        Assert.Equal(new DoseQuestion(item.GetProperty("subject").GetString()!, item.GetProperty("asks_when").GetBoolean()), question);
        var list = item.TryGetProperty("doses", out var own) ? own : root.GetProperty("doses");
        var doses = list.EnumerateArray().Select((dose, i) => new DoseRecord(
            new StoredItem(i + 1, ItemKind.Reminder, dose.GetProperty("title").GetString()!, DateOnly.FromDateTime(now).AddDays(1), null, false, DueAt: DueAt(dose, now), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true),
            dose.GetProperty("taken").EnumerateArray().Select(taken => new DoseTaken(
                DateOnly.Parse(taken.GetProperty("due_on").GetString()!, CultureInfo.InvariantCulture),
                DateTime.Parse(taken.GetProperty("taken_at").GetString()!, CultureInfo.InvariantCulture))).ToList())).ToList();
        var expected = item.GetProperty("reply").ValueKind == JsonValueKind.Null ? null : item.GetProperty("reply").GetString();
        Assert.Equal(expected, Doses.Reply(input, doses, now));
    }

    [Fact]
    public void Some_cases_are_asked_at_their_own_time_with_a_mark_made_the_day_after_its_dose()
    {
        // Without these the file can't tell a right answer just after midnight from a wrong one.
        var late = Vectors.Value.RootElement.GetProperty("cases").EnumerateArray()
            .Where(item => item.TryGetProperty("now", out _) && item.TryGetProperty("doses", out var doses) && doses.EnumerateArray()
                .SelectMany(dose => dose.GetProperty("taken").EnumerateArray())
                .Any(taken => !taken.GetProperty("taken_at").GetString()!.StartsWith(taken.GetProperty("due_on").GetString()!, StringComparison.Ordinal)));
        Assert.True(late.Count() >= 3);
    }

    /// <summary>The dose's next time, tomorrow at its "time", as a stored reminder has it. Null when it has no time of day.</summary>
    private static DateTimeOffset? DueAt(JsonElement dose, DateTime now) =>
        dose.TryGetProperty("time", out var time)
            ? new DateTimeOffset(DateOnly.FromDateTime(now).AddDays(1).ToDateTime(TimeOnly.Parse(time.GetString()!, CultureInfo.InvariantCulture)))
            : null;
}
