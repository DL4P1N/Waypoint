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
        var now = DateTime.Parse(root.GetProperty("now").GetString()!, CultureInfo.InvariantCulture);
        var question = Doses.ParseQuestion(input);
        if (item.TryGetProperty("question", out var none) && none.ValueKind == JsonValueKind.Null)
        {
            Assert.Null(question);
            return;
        }

        Assert.Equal(new DoseQuestion(item.GetProperty("subject").GetString()!, item.GetProperty("asks_when").GetBoolean()), question);
        var list = item.TryGetProperty("doses", out var own) ? own : root.GetProperty("doses");
        var doses = list.EnumerateArray().Select((dose, i) => new DoseRecord(
            new StoredItem(i + 1, ItemKind.Reminder, dose.GetProperty("title").GetString()!, DateOnly.FromDateTime(now).AddDays(1), null, false, Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true),
            dose.GetProperty("taken").EnumerateArray().Select(taken => new DoseTaken(
                DateOnly.Parse(taken.GetProperty("due_on").GetString()!, CultureInfo.InvariantCulture),
                DateTime.Parse(taken.GetProperty("taken_at").GetString()!, CultureInfo.InvariantCulture))).ToList())).ToList();
        var expected = item.GetProperty("reply").ValueKind == JsonValueKind.Null ? null : item.GetProperty("reply").GetString();
        Assert.Equal(expected, Doses.Reply(input, doses, now));
    }
}
