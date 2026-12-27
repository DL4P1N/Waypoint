using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// An item dated at the very edge of the calendar, such as "dentist 12/31/9999 at 11pm" typed in Ask. In the zone's
/// own collection, since which edge has no moment depends on which side of UTC the PC is on.
/// </summary>
[Collection(nameof(ZoneChangeTests))]
public sealed class CalendarEdgeItemTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-edge-{Guid.NewGuid():N}");
    private readonly WaypointDatabase _database;

    public CalendarEdgeItemTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "test.db"));
    }

    public void Dispose()
    {
        TestCulture.SetZone();
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    [Theory]
    [InlineData("Mountain Standard Time", "9999-12-31", "23:00")]
    [InlineData("Tokyo Standard Time", "0001-01-01", "01:00")]
    public void One_item_at_the_edge_of_the_calendar_doesnt_stop_the_others_from_being_read(string zone, string date, string time)
    {
        TimeZoneInfo.ClearCachedData();
        TestCulture.UseZone(TimeZoneInfo.FindSystemTimeZoneById(zone));
        var day = DateOnly.ParseExact(date, "yyyy-MM-dd");
        _database.CompleteCapture(_database.AddCapture("call mom"), [new SortedItem(ItemKind.Task, "Call mom", null, null)]);

        _database.CompleteCapture(_database.AddCapture("dentist"), [new SortedItem(ItemKind.Event, "Dentist", day, null, TimeOnly.ParseExact(time, "HH:mm"))]);

        var open = _database.GetOpenItems();
        Assert.Equal(["Call mom", "Dentist"], open.Select(item => item.Title).Order());
        var dentist = open.Single(item => item.Title == "Dentist");
        Assert.Equal(day, dentist.DueDate);
        Assert.NotNull(dentist.DueAt);

        // The reminders due are still read too, whatever that item has among them.
        Assert.DoesNotContain(_database.GetDueReminders(new DateTime(2026, 12, 27, 10, 0, 0)), reminder => reminder.Item.Title == "Call mom");
    }
}
