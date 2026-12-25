using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in tests/vectors/dose-marks.json on a real database: which day's dose a Took it is kept for, what it
/// says, and what "did I take it?" answers afterwards. The phones' DoseStore runs the same cases, so a dose marked
/// around midnight is kept for the same day on both.
/// </summary>
public sealed class DoseMarkVectorsTests : IDisposable
{
    private static readonly Lazy<JsonDocument> Vectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "vectors", "dose-marks.json"))));

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-dose-marks-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;

    public DoseMarkVectorsTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        TempFolders.Delete(_folder);
    }

    public static TheoryData<int, string> Cases()
    {
        var data = new TheoryData<int, string>();
        var index = 0;
        foreach (var item in Vectors.Value.RootElement.GetProperty("cases").EnumerateArray())
        {
            data.Add(index++, item.GetProperty("name").GetString()!);
        }

        return data;
    }

    [Fact]
    public void The_file_covers_early_and_late_marks_cards_and_questions()
    {
        var steps = Vectors.Value.RootElement.GetProperty("cases").EnumerateArray().SelectMany(item => item.GetProperty("steps").EnumerateArray()).ToList();
        string Reply(JsonElement step) => step.GetProperty("reply").GetString()!;
        Assert.True(steps.Count(step => Reply(step).Contains("for tomorrow's dose", StringComparison.Ordinal)) >= 5);
        Assert.True(steps.Count(step => Reply(step).Contains("for yesterday's dose", StringComparison.Ordinal)) >= 3);
        Assert.True(steps.Count(step => step.GetProperty("do").GetString() == "card") >= 3);
        Assert.True(steps.Count(step => step.GetProperty("do").GetString() == "ask") >= 10);
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public void Each_shared_case_keeps_and_says_what_it_should(int index, string name)
    {
        var item = Vectors.Value.RootElement.GetProperty("cases")[index];
        var dose = item.GetProperty("dose");
        var title = dose.GetProperty("title").GetString()!;
        var time = dose.TryGetProperty("time", out var at) ? TimeOnly.Parse(at.GetString()!, CultureInfo.InvariantCulture) : (TimeOnly?)null;
        _database.CompleteCapture(_database.AddCapture(title),
        [
            new SortedItem(ItemKind.Reminder, title, Day(dose.GetProperty("first")), null, time, Recurs: Recurrence.Parse(dose.GetProperty("every").GetString()!), Dose: true),
        ]);
        var id = _database.GetOpenItems().Single(open => open.Title == title).Id;
        StoredItem Stored() => _database.GetOpenItems().Single(open => open.Id == id);

        var number = 0;
        foreach (var step in item.GetProperty("steps").EnumerateArray())
        {
            var now = DateTime.Parse(step.GetProperty("at").GetString()!, CultureInfo.InvariantCulture);
            var where = $"{name}, step {++number} at {now:yyyy-MM-dd HH:mm}";
            // The worker does this every time it looks, so a day that's over has moved on before anything is pressed.
            _database.MoveOnPastDoses(now);

            string? reply;
            bool? recorded = null;
            switch (step.GetProperty("do").GetString())
            {
                case "took":
                    var took = _database.TakeDose(Stored(), now);
                    (reply, recorded) = (took.Text, took.Recorded);
                    break;
                case "card":
                    var answer = step.GetProperty("answer").GetString() switch
                    {
                        "took" => DoseAnswer.Took,
                        "skip" => DoseAnswer.Skip,
                        _ => DoseAnswer.NotNow,
                    };
                    reply = _database.AnswerDose(id, Day(step.GetProperty("day")), answer, now);
                    break;
                default:
                    reply = Doses.Reply(step.GetProperty("text").GetString()!, _database.GetDoses(), now);
                    break;
            }

            Assert.True(step.GetProperty("reply").GetString() == reply, $"{where}: said \"{reply}\", not \"{step.GetProperty("reply").GetString()}\"");
            if (step.TryGetProperty("recorded", out var expected))
            {
                Assert.True(expected.GetBoolean() == recorded, $"{where}: recorded {recorded}");
            }

            if (step.TryGetProperty("due", out var due))
            {
                Assert.True(Day(due) == Stored().DueDate, $"{where}: waiting on {Stored().DueDate:yyyy-MM-dd}, not {due.GetString()}");
            }

            if (step.TryGetProperty("taken", out var taken))
            {
                var kept = _database.GetDoses().Single().Taken.OrderBy(mark => mark.DueOn).Select(mark => $"{mark.DueOn:yyyy-MM-dd}={mark.TakenAt:yyyy-MM-ddTHH:mm:ss}");
                Assert.Equal(string.Join(" ", taken.EnumerateObject().Select(mark => $"{mark.Name}={mark.Value.GetString()}")), string.Join(" ", kept));
            }

            if (step.TryGetProperty("history", out var history))
            {
                var logged = _database.GetHistory()
                    .Where(entry => entry.ItemId == id && entry.Action is HistoryAction.Done or HistoryAction.Past)
                    .OrderBy(entry => entry.DueDate)
                    .Select(entry => $"{entry.DueDate:yyyy-MM-dd}={entry.Action}");
                Assert.Equal(string.Join(" ", history.EnumerateObject().Select(day => $"{day.Name}={day.Value.GetString()}")), string.Join(" ", logged));
            }

            if (step.TryGetProperty("reminders", out var reminders))
            {
                var set = _database.GetDueReminders(new DateTime(2100, 1, 1)).Where(reminder => reminder.Item.Id == id).Select(reminder => reminder.RemindAt).Order();
                Assert.Equal(string.Join(" ", reminders.EnumerateArray().Select(reminder => reminder.GetString())), string.Join(" ", set));
            }
        }
    }

    private static DateOnly Day(JsonElement text) => DateOnly.Parse(text.GetString()!, CultureInfo.InvariantCulture);
}
