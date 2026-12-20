using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>Break down without AI: steps typed by hand, kept beside any the item has, and taken away again by Undo.</summary>
public sealed class AddStepsTests : IDisposable
{
    private static readonly DateTime Now = DateTime.Now;

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;
    private readonly StoredItem _paper;

    public AddStepsTests()
    {
        _database = new WaypointDatabase(_path);
        _paper = _database.AddByHand(new HandAddedItem(ItemKind.Task, "Paper #2", DateOnly.FromDateTime(Now).AddDays(3)), Now).Item!;
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private IReadOnlyList<string> Steps() => ItemGroups.StepsOf(_paper, _database.GetOpenItems()).Select(step => step.Title).ToList();

    [Fact]
    public void Typed_steps_go_under_the_item_in_order_without_the_empty_lines()
    {
        var added = _database.AddSteps(_paper, [" Outline ", "", "Draft"], Now);

        Assert.True(added.Change.Applied);
        Assert.Equal("Added 2 steps to Paper #2", ItemGroups.ChangeSummary(added.Change));
        Assert.Equal(["Outline", "Draft"], Steps());
        Assert.Empty(_database.GetPendingCaptures());
    }

    [Fact]
    public void Steps_it_already_has_stay_and_undo_takes_away_only_the_new_ones()
    {
        _database.AddSteps(_paper, ["Outline"], Now);
        var added = _database.AddSteps(_paper, ["Draft", "Proofread"], Now);
        Assert.Equal(["Outline", "Draft", "Proofread"], Steps());

        Assert.True(_database.UndoAddSteps(added, Now));

        Assert.Equal(["Outline"], Steps());
    }

    [Fact]
    public void Undo_leaves_them_all_when_one_was_finished_since()
    {
        var added = _database.AddSteps(_paper, ["Draft", "Proofread"], Now);
        _database.SetDone(added.Steps[0], true);

        Assert.False(_database.UndoAddSteps(added, Now));
        Assert.Contains("Proofread", Steps());
    }

    [Fact]
    public void A_step_a_gone_item_and_empty_lines_add_nothing()
    {
        var step = _database.AddSteps(_paper, ["Outline"], Now).Steps[0];
        var before = _database.GetOpenItems().Count;

        Assert.False(_database.AddSteps(step, ["Smaller"], Now).Change.Applied);
        Assert.False(_database.AddSteps(_paper, ["  "], Now).Change.Applied);
        Assert.False(_database.AddSteps(_paper with { Id = 9999 }, ["Outline"], Now).Change.Applied);
        Assert.Equal(before, _database.GetOpenItems().Count);
    }
}
