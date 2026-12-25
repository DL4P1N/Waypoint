using System.Globalization;
using System.Text.Json;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// Which calendar events To do lists and on what day (docs/design/general-calendar-plan.md 2.6), over
/// shared/calendar/tests/todo-vectors.json, which the Android app's CalendarTodo runs too. Made-up events only.
/// </summary>
public sealed class CalendarToDoVectorTests : IDisposable
{
    private static readonly Lazy<JsonElement> Vectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "calendar", "tests", "todo-vectors.json"))).RootElement);

    private static readonly DateOnly Today = Day("today", Vectors.Value)!.Value;

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public CalendarToDoVectorTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    public static TheoryData<string> Cases() =>
        [.. Vectors.Value.GetProperty("cases").EnumerateArray().Select(item => item.GetProperty("id").GetString()!)];

    private static JsonElement Case(string id) => Vectors.Value.GetProperty("cases").EnumerateArray().Single(item => item.GetProperty("id").GetString() == id);

    private static DateOnly? Day(string name, JsonElement from) =>
        from.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? DateOnly.Parse(value.GetString()!, CultureInfo.InvariantCulture) : null;

    private long AddEvent(EventType type, DateOnly date, DateOnly? endDate = null, bool done = false)
    {
        var calendar = _database.AddCalendar("Made up", $"https://example.test/{Guid.NewGuid()}.ics", type, DateTime.Now);
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO calendar_events (calendar_id, event_uid, title, due_date, end_date, type, done)
            VALUES ($calendar, 'made-up', 'Made up event', $date, $end, $type, $done) RETURNING id
            """;
        command.Parameters.AddWithValue("$calendar", calendar);
        command.Parameters.AddWithValue("$date", date.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$end", (object?)endDate?.ToString("O", CultureInfo.InvariantCulture) ?? DBNull.Value);
        command.Parameters.AddWithValue("$type", type.ToString());
        command.Parameters.AddWithValue("$done", done ? 1 : 0);
        return (long)command.ExecuteScalar()!;
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public void An_event_is_on_to_do_on_the_day_the_shared_case_says(string id)
    {
        var item = Case(id);
        var done = item.TryGetProperty("done", out var said) && said.GetBoolean();
        AddEvent(Enum.Parse<EventType>(item.GetProperty("type").GetString()!), Day("date", item)!.Value, Day("endDate", item), done);

        Assert.Equal(Day("shows", item) is { } shows ? [shows] : [], _database.GetOpenItems(Today).Select(open => open.DueDate!.Value));
    }

    [Fact]
    public void An_overdue_deadline_is_listed_once_with_its_steps_and_found_by_search_as_past()
    {
        var today = DateOnly.FromDateTime(DateTime.Now);
        var id = AddEvent(EventType.Deadline, today.AddDays(-2));
        var step = _database.AddByHand(new HandAddedItem(ItemKind.Task, "Made up step", today), DateTime.Now).Item!;
        Run($"UPDATE items SET parent_event_id = {id} WHERE id = {step.Id}");

        Assert.Equal(["Made up event", "Made up step"], _database.GetOpenItems().Select(item => item.Title));
        Assert.Empty(_database.GetFinishedForList(DateTime.Now));
        var found = Assert.Single(_database.SearchEverything(new SearchQuery("made up event"), DateTime.Now), doc => doc.Text == "Made up event");
        Assert.Equal(SearchIndex.Past, found.Bucket);

        // Checked off and back on, it's still one open row.
        _database.SetDone(_database.GetOpenItems()[0], true);
        Assert.True(Assert.Single(_database.GetFinishedForList(DateTime.Now), item => item.Source == ItemSource.Calendar).Done);
        _database.SetDone(_database.GetFinishedForList(DateTime.Now).Single(item => item.Source == ItemSource.Calendar), false);
        Assert.Single(_database.GetOpenItems(), item => item.Source == ItemSource.Calendar);
        Assert.Empty(_database.GetFinishedForList(DateTime.Now));
    }

    [Fact]
    public void What_to_do_now_passes_an_overdue_calendar_deadline_over_unless_its_named()
    {
        var today = DateOnly.FromDateTime(DateTime.Now);
        AddEvent(EventType.Deadline, today.AddDays(-2));
        _database.AddByHand(new HandAddedItem(ItemKind.Task, "Made up errand", today), DateTime.Now);
        var open = _database.GetOpenItems();

        Assert.Equal("Made up errand", Activation.PickTask(open, null)!.Title);
        Assert.Equal("Made up event", Activation.PickTask(open, "start the made up event")!.Title);
    }

    private void Run(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_path}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }
}
