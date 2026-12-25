using System.Globalization;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>The column's search in an open list.</summary>
public sealed class ListsSearchTests
{
    /// <summary>In Turkish a capital I isn't an i, but "IRON" still finds "iron", as well as a capital of its own.</summary>
    [Theory]
    [InlineData("en-US", "IRON", "iron pills")]
    [InlineData("tr-TR", "IRON", "iron pills")]
    [InlineData("tr-TR", "\u0130NC\u0130R", "incir")]
    public void A_search_in_capitals_finds_the_entry_in_every_region(string region, string search, string entry) => Ui.Run(ui =>
    {
        var before = CultureInfo.CurrentCulture;
        CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(region);
        try
        {
            ui.Database.AddListEntry(WaypointDatabase.ShoppingList, entry, DateTime.Now);
            ui.Database.AddListEntry(WaypointDatabase.ShoppingList, "eggs", DateTime.Now);
            var view = new ListsView();
            view.Connect(ui.Database);
            ui.Host(view);
            view.Refresh(force: true);

            view.SetSearch(search);
            ui.Pump();

            Assert.Equal([entry], UiTest.Named<ItemsControl>(view, "Entries").Items.Cast<object>().Select(row => UiTest.Prop<string>(row, "Text")));
        }
        finally
        {
            CultureInfo.CurrentCulture = before;
        }
    });
}
