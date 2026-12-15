using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;

namespace Waypoint.App.Tests;

/// <summary>The side menu, now that the lists are in Notes, and everything that used to open the Lists page.</summary>
public sealed class SideMenuTests
{
    private static ItemsWindow Shown(UiTest ui, bool lastPage = false)
    {
        var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { })
        {
            ShowActivated = false,
            WindowStartupLocation = WindowStartupLocation.Manual,
            Left = -20000,
        };
        if (lastPage)
        {
            window.ShowLastPage();
        }
        else
        {
            window.ShowList();
        }

        ui.Pump();
        return window;
    }

    private static ListsView Lists(ItemsWindow window) => UiTest.Named<ListsView>(window.NotesPage, "ListsPanel");

    [Fact]
    public void The_menu_starts_with_Home_has_no_lists_page_and_ctrl_numbers_follow_it() => Ui.Run(ui =>
    {
        var window = Shown(ui);
        var menu = UiTest.Named<ListBox>(window, "Menu");
        var items = menu.Items.Cast<ListBoxItem>().ToList();

        Assert.Equal(["Home", "To do", "Notes", "Budget", "History", "Settings"], items.Select(item => (string)item.Content));
        Assert.Equal(["Ctrl+1", "Ctrl+2", "Ctrl+3", "Ctrl+4", "Ctrl+5", "Ctrl+6"], items.Select(AutomationProperties.GetAcceleratorKey));
        Assert.All(items, item => Assert.EndsWith($"({AutomationProperties.GetAcceleratorKey(item)})", (string)item.ToolTip, StringComparison.Ordinal));

        // Each page has its line icon.
        Assert.All(items, item => Assert.IsAssignableFrom<System.Windows.Media.Geometry>(item.Tag));

        // The third entry is Notes, which Ctrl+3 picks.
        menu.SelectedIndex = 2;
        ui.Pump();
        Assert.Equal(Visibility.Visible, window.NotesPage.Visibility);
        Assert.Equal("Notes", ui.Database.GetPreference("last_page"));
        window.Hide();
    });

    [Fact]
    public void A_fresh_window_opens_on_Home_and_one_left_on_a_page_opens_there() => Ui.Run(ui =>
    {
        var window = Shown(ui, lastPage: true);
        Assert.Equal(Visibility.Visible, UiTest.Named<HomeView>(window, "HomePage").Visibility);
        Assert.Equal(0, UiTest.Named<ListBox>(window, "Menu").SelectedIndex);
        window.Hide();

        ui.Database.SetPreference("last_page", "ToDo");
        var again = Shown(ui, lastPage: true);
        Assert.Equal(Visibility.Visible, again.TodayPage.Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<HomeView>(again, "HomePage").Visibility);
        again.Hide();
    });

    [Fact]
    public void The_tray_opens_on_Home_and_a_balloon_about_To_do_opens_there() => Ui.Run(ui =>
    {
        ui.Database.SetPreference("last_page", "ToDo");
        ItemsWindow Hidden() => new(ui.Database, _ => { }, () => { }, _ => { })
        {
            ShowActivated = false,
            WindowStartupLocation = WindowStartupLocation.Manual,
            Left = -20000,
        };

        var window = Hidden();
        App.OpenFromTray(window, aboutToDo: false);
        ui.Pump();
        Assert.Equal(Visibility.Visible, UiTest.Named<HomeView>(window, "HomePage").Visibility);
        Assert.Equal(Visibility.Collapsed, window.TodayPage.Visibility);

        // Already up on another page, it stays there.
        UiTest.Named<ListBox>(window, "Menu").SelectedIndex = 2;
        ui.Pump();
        App.OpenFromTray(window, aboutToDo: false);
        ui.Pump();
        Assert.Equal(Visibility.Visible, window.NotesPage.Visibility);
        window.Hide();

        var about = Hidden();
        App.OpenFromTray(about, aboutToDo: true);
        ui.Pump();
        Assert.Equal(Visibility.Visible, about.TodayPage.Visibility);
        about.Hide();
    });

    [Fact]
    public void The_latest_note_on_Home_opens_it_and_Notes_is_kept_as_the_last_page() => Ui.Run(ui =>
    {
        var id = ui.Database.CreateNote("Camping trip", "Tent, stove, two sleeping bags", DateTime.Now);
        var window = Shown(ui, lastPage: true);
        var home = UiTest.Named<HomeView>(window, "HomePage");
        home.Refresh(null);
        ui.Pump();

        var note = UiTest.Named<Button>(home, "NoteRow");
        note.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, note));
        ui.Pump();

        Assert.Equal(Visibility.Visible, window.NotesPage.Visibility);
        Assert.Equal("Notes", ui.Database.GetPreference("last_page"));
        window.Hide();
    });

    [Fact]
    public void Budget_gets_a_red_dot_while_a_payment_waits_for_an_answer() => Ui.Run(ui =>
    {
        var window = Shown(ui);
        var budget = UiTest.Named<ListBoxItem>(window, "BudgetEntry");
        Assert.False(SideEntry.GetAlert(budget));
        Assert.Equal("Budget", AutomationProperties.GetName(budget));

        ui.Database.AddPaymentAppMoney(new Waypoint.Core.Budget.PaymentAppRepayment("app|made-up-1", "Made Up Friend", 2500, null, DateOnly.FromDateTime(DateTime.Now)));
        window.Refresh(0, null, null, null, null, null);
        ui.Pump();

        Assert.True(SideEntry.GetAlert(budget));
        Assert.Equal("Budget, a payment to sort out", AutomationProperties.GetName(budget));
        var dot = (System.Windows.Shapes.Ellipse)budget.Template.FindName("Alert", budget);
        Assert.Equal(Visibility.Visible, dot.Visibility);
        window.Hide();
    });

    [Fact]
    public void A_found_list_entry_opens_notes_on_that_list() => Ui.Run(ui =>
    {
        ui.Database.AddToList("Errands", ["dentist forms", "post office"], 0, DateTime.Now);
        var window = Shown(ui);
        var entry = ui.Database.GetListEntries("Errands").Single(found => found.Text == "post office");

        UiTest.Call(window, "ShowFound", new FoundThing(FoundPage.Lists, entry.Text, "Notes, Errands list") { Entry = entry });
        ui.Pump();

        Assert.Equal(Visibility.Visible, window.NotesPage.Visibility);
        Assert.Equal(Visibility.Visible, Lists(window).Visibility);
        Assert.Equal("Errands", UiTest.Named<TextBlock>(Lists(window), "ListTitle").Text);
        Assert.Equal("list:Errands", UiTest.Named<NestedColumn>(window.NotesPage, "Column").SelectedKey);
        window.Hide();
    });

    [Fact]
    public void A_replys_shopping_link_opens_notes_on_shopping() => Ui.Run(ui =>
    {
        ui.Database.AddListEntry(WaypointDatabase.ShoppingList, "milk", DateTime.Now);
        var window = Shown(ui);

        UiTest.Call(window, "Reveal", new StoredItem(1, ItemKind.Shopping, "milk", null, null, false));
        ui.Pump();

        Assert.Equal(Visibility.Visible, window.NotesPage.Visibility);
        Assert.Equal(Visibility.Visible, Lists(window).Visibility);
        Assert.Equal(WaypointDatabase.ShoppingList, UiTest.Named<TextBlock>(Lists(window), "ListTitle").Text);
        window.Hide();
    });

    [Fact]
    public void Left_on_the_old_lists_page_it_opens_notes_on_the_list_that_was_open() => Ui.Run(ui =>
    {
        ui.Database.AddToList("Packing", ["charger"], 0, DateTime.Now);
        ui.Database.SetPreference("last_page", "Lists");
        ui.Database.SetPreference("lists_open", "Packing");

        var window = Shown(ui, lastPage: true);

        Assert.Equal(Visibility.Visible, window.NotesPage.Visibility);
        Assert.Equal(Visibility.Visible, Lists(window).Visibility);
        Assert.Equal("Packing", UiTest.Named<TextBlock>(Lists(window), "ListTitle").Text);
        Assert.Equal("Notes", ui.Database.GetPreference("last_page"));
        window.Hide();
    });
}
