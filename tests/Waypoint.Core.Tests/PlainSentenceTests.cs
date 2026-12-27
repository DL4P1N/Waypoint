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

    /// <summary>The cases the phones' WantRules reads too.</summary>
    [Fact]
    public void Every_shared_want_case_reads_as_expected()
    {
        using var vectors = JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "vectors", "want-capture.json")));
        foreach (var item in vectors.RootElement.GetProperty("cases").EnumerateArray())
        {
            var typed = item.GetProperty("in").GetString()!;
            var expected = item.GetProperty("name").GetString() is { } name ? new WantRequest(name, item.GetProperty("cents").GetInt64()) : null;
            Assert.True(expected == LocalCaptureExtras.ReadWant(typed), $"\"{typed}\": expected {expected?.ToString() ?? "nothing"}");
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

    [Theory]
    [InlineData("I want headphones for $80", "headphones", 8000)]
    [InlineData("i want a new keyboard for $45.50.", "new keyboard", 4550)]
    [InlineData("I want tickets to the show for $1,200!", "tickets to the show", 120000)]
    [InlineData("I want some desk lamps for $ 30", "desk lamps", 3000)]
    public async Task Wanting_something_for_a_price_parks_it_on_the_wait_list(string typed, string name, long cents)
    {
        var outcome = await Say(typed);

        var wait = Assert.Single(_database.GetWaitList());
        Assert.Equal((name, cents, BudgetMath.WaitHours, Now), (wait.Description, wait.PriceCents, wait.Hours, wait.AddedAt));
        Assert.Equal($"{name} is on the wait list for 48 hours", Reply(outcome));
        Assert.Empty(_database.GetOpenItems());
    }

    [Fact]
    public async Task Undo_takes_the_purchase_off_the_wait_list_without_deciding_it()
    {
        var outcome = await Say("I want headphones for $80");

        Assert.Equal("Took headphones off the wait list", Undo(outcome));
        Assert.Empty(_database.GetWaitList());
        Assert.Equal("That's already off the wait list", Undo(outcome));
    }

    [Theory]
    [InlineData("I want to save $500 for a car")]
    [InlineData("I want to buy headphones for $80")]
    [InlineData("I want headphones")]
    [InlineData("I want headphones for 80")]
    [InlineData("I want headphones for $0")]
    [InlineData("I want headphones for $80 a month")]
    [InlineData("I want headphones for $80?")]
    [InlineData("I want headphones for $80 and shoes for $50")]
    [InlineData("I want headphones but not for $80")]
    [InlineData("I want Sam to pay me back for $20")]
    [InlineData("I want my money back for $30")]
    [InlineData("I want paid for $80")]
    [InlineData("I want this for $80")]
    [InlineData("I want them fixed for $40")]
    [InlineData("I want $20 for lunch")]
    [InlineData("I don't want headphones for $80")]
    [InlineData("Sam says I want headphones for $80")]
    [InlineData("I want an emergency fund for $1000")]
    [InlineData("I want pizza tonight for $20")]
    [InlineData("I want a class every week for $20")]
    public async Task A_line_that_is_only_maybe_about_a_purchase_is_read_as_before(string typed)
    {
        await Say(typed);

        Assert.Empty(_database.GetWaitList());
        Assert.Single(_database.GetOpenItems());
    }
}
