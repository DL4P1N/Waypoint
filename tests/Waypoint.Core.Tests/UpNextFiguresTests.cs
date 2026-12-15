using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Tests;

public sealed class UpNextFiguresTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 11, 2, 13, 0, 0);
    private static DateOnly Today => DateOnly.FromDateTime(Now);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");

    public void Dispose()
    {
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private static StoredItem Item(long id, string title, DateOnly? due, int? hour = null, ItemKind kind = ItemKind.Task, bool done = false) =>
        new(id, kind, title, due, null, done, DueAt: hour is { } h ? new DateTimeOffset(due!.Value.ToDateTime(new TimeOnly(h, 30)), TimeZoneInfo.Local.GetUtcOffset(Now)) : null);

    [Fact]
    public void All_four_show_when_there_is_something_behind_each()
    {
        var items = new[]
        {
            Item(1, "Study group", Today, 14, ItemKind.Event),
            Item(2, "Lab report", Today, 23, ItemKind.Deadline),
            Item(3, "Recycling", Today, done: true),
            Item(4, "Midterm", Today.AddDays(2), 10, ItemKind.Exam),
            Item(5, "Morning class", Today, 9, ItemKind.Event),
        };

        var figures = UpNextFigures.For(items, Now, 21200, Today.ToDateTime(new TimeOnly(23, 30)));

        Assert.Equal(
            [new("3", "", "left today"), new("2:30", "PM", "next: Study group"), new("$212.00", "", "left this week"), new UpNextFigure("11:30", "PM", "bedtime")],
            figures);
        Assert.Equal("2:30 PM, next: Study group", figures[1].ToString());
    }

    [Fact]
    public void A_figure_with_nothing_behind_it_is_left_out_rather_than_guessed()
    {
        var figures = UpNextFigures.For([Item(1, "Water the plants", Today)], Now, null, null);

        Assert.Equal([new UpNextFigure("1", "", "left today")], figures);
    }

    [Fact]
    public void Steps_notes_and_purchases_are_not_counted()
    {
        var items = new[]
        {
            Item(1, "Paper", Today),
            Item(2, "Outline", Today) with { ParentRef = "i1" },
            Item(3, "Milk", Today, kind: ItemKind.Shopping),
        };

        Assert.Equal("1", UpNextFigures.For(items, Now, null, null)[0].Number);
    }

    [Fact]
    public void Money_left_this_week_comes_from_the_weekly_categories_and_is_null_without_one()
    {
        var database = new WaypointDatabase(_path);
        var today = DateOnly.FromDateTime(DateTime.Now);
        Assert.Null(LocalToDoData.ReadSpendSummary(database, today).LeftThisWeek);

        database.SaveCategory(new BudgetCategory("Meals out", 20000, BudgetPeriod.Week));
        var details = database.GetCategoryDetails(new DateOnly(today.Year, today.Month, 1), today);

        Assert.Equal(BudgetReport.LeftThisWeek(details), LocalToDoData.ReadSpendSummary(database, today).LeftThisWeek);
        Assert.True(LocalToDoData.ReadSpendSummary(database, today).LeftThisWeek > 0);
    }
}
