using System.Text.Json;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>The sentences the app and the docs suggest that work with AI off too: a list add and a wait-list purchase.</summary>
public sealed partial class PlainCaptureTests
{
    private static readonly Lazy<JsonDocument> ListVectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "vectors", "list-capture.json"))));

    /// <summary>The cases the phones' ListCaptureRules reads too.</summary>
    [Fact]
    public void Every_shared_list_case_reads_as_expected()
    {
        var root = ListVectors.Value.RootElement;
        var lists = root.GetProperty("lists").EnumerateArray().Select(list => list.GetString()!).ToList();
        foreach (var item in root.GetProperty("cases").EnumerateArray())
        {
            var typed = item.GetProperty("in").GetString()!;
            var expected = item.GetProperty("list").GetString() is { } list
                ? $"{list}: {string.Join(" | ", item.GetProperty("entries").EnumerateArray().Select(entry => entry.GetString()))}"
                : null;
            var read = LocalCaptureExtras.ReadListAdd(typed, lists) is { } add ? $"{add.List}: {string.Join(" | ", add.Entries)}" : null;
            Assert.True(expected == read, $"\"{typed}\": expected {expected ?? "nothing"}, got {read ?? "nothing"}");
        }
    }

    private IReadOnlyList<string> On(string list) => _database.GetListEntries(list).Select(entry => entry.Text).ToList();

    [Fact]
    public async Task Add_to_shopping_goes_on_shopping()
    {
        var outcome = await Say("add milk, eggs to my shopping list");

        Assert.Equal(["milk", "eggs"], On("Shopping"));
        Assert.Equal("Added milk, eggs to Shopping", Reply(outcome));
        Assert.All(_database.GetOpenItems(), item => Assert.Equal(ItemKind.Shopping, item.Kind));
    }

    [Fact]
    public async Task Add_to_a_list_that_exists_goes_on_it()
    {
        _database.AddListEntry("Packing", "hat", Now);

        var outcome = await Say("Add socks to packing.");

        Assert.Equal(["hat", "socks"], On("Packing"));
        Assert.Equal("Added socks to Packing", Reply(outcome));
        Assert.Empty(_database.GetOpenItems());
    }

    private string Undo(CaptureOutcome outcome) => Service().Undo(outcome.Undo!);

    [Fact]
    public async Task A_shopping_add_can_be_undone_and_leaves_what_was_there()
    {
        _database.AddListEntry("Shopping", "bread", Now);

        var outcome = await Say("add milk, bread to shopping");

        Assert.Equal("Took milk off Shopping", Undo(outcome));
        Assert.Equal(["bread"], On("Shopping"));
    }

    [Fact]
    public async Task Undoing_a_list_add_takes_off_what_it_added_and_checks_again_what_it_put_back()
    {
        _database.AddListEntry("Packing", "hat", Now);
        _database.SetEntryDone(_database.GetListEntries("Packing").Single(), true, Now);

        var outcome = await Say("add hat, socks to packing");

        Assert.Equal("Added socks to Packing. hat is back on Packing", Reply(outcome));
        Assert.Equal("Took socks off Packing. hat is checked off on Packing again", Undo(outcome));
        var hat = Assert.Single(_database.GetListEntries("Packing"));
        Assert.Equal(("hat", true), (hat.Text, hat.Done));
    }

    [Fact]
    public async Task Undo_leaves_something_bought_since_in_history()
    {
        var outcome = await Say("add milk to shopping");
        _database.SetEntryDone(_database.GetListEntries("Shopping").Single(), true, Now);

        Assert.Equal("That's already been changed, so nothing was taken back.", Undo(outcome));
        Assert.Empty(On("Shopping"));
    }

    [Theory]
    [InlineData("add socks to camping", "Add socks to camping")]
    [InlineData("add notes to the report", "Add notes to the report")]
    public async Task Add_to_a_list_that_doesnt_exist_is_a_to_do_as_before(string typed, string title)
    {
        await Say(typed);

        var item = Assert.Single(_database.GetOpenItems());
        Assert.Equal((ItemKind.Task, title), (item.Kind, item.Title));
        Assert.Equal(["Shopping"], _database.GetListOverview(includeEmptyShopping: true).Select(list => list.Name));
    }
}
