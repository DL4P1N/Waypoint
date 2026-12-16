using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;

namespace Waypoint.App.Tests;

/// <summary>Home, the page that opens first: the day at a glance, and the figures, money and tonight that left To do.</summary>
public sealed class HomeViewTests
{
    private static DateOnly InDays(int days) => DateOnly.FromDateTime(DateTime.Now).AddDays(days);

    private static HomeView Make(UiTest ui)
    {
        var view = new HomeView();
        view.Connect(new LocalToDoData(ui.Database), new LocalBudgetData(ui.Database), new LocalListsData(ui.Database), new LocalNotesData(ui.Database));
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();
        return view;
    }

    private static IReadOnlyList<string> UpNextTitles(HomeView view) =>
        UiTest.Named<ItemsControl>(view, "UpNextRows").Items.Cast<object>().Select(row => UiTest.Prop<string>(row, "Title")!).ToList();

    [Fact]
    public void It_greets_and_shows_the_figures_that_were_on_To_do() => Ui.Run(ui =>
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", InDays(0)), DateTime.Now);
        var view = Make(ui);

        Assert.Equal(HomeSummary.Greeting(DateTime.Now), UiTest.Named<TextBlock>(view, "Greeting").Text);
        Assert.Equal(FontWeights.Light, UiTest.Named<TextBlock>(view, "Greeting").FontWeight);
        Assert.StartsWith("1 left today · nothing overdue", UiTest.Named<TextBlock>(view, "DayLine").Text);
        Assert.Equal(Visibility.Visible, UiTest.Named<Border>(view, "Figures").Visibility);

        // No budget, no timed item and no bedtime schedule here, so only the count shows.
        var figures = UiTest.Named<ItemsControl>(view, "FigureCells").Items.Cast<UpNextFigure>().ToList();
        Assert.Equal([new UpNextFigure("1", "", "left today")], figures);
    });

    [Fact]
    public void Up_next_puts_overdue_first_then_today_and_leaves_out_what_has_no_date() => Ui.Run(ui =>
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", InDays(2)), DateTime.Now);
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Deadline, "Lab report", InDays(0)), DateTime.Now);
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Return the library books", InDays(-1)), DateTime.Now);
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Someday tidy the shed", null), DateTime.Now);
        var view = Make(ui);

        Assert.Equal(["Return the library books", "Lab report", "Water the plants"], UpNextTitles(view));
    });

    [Fact]
    public void Checking_a_row_marks_it_done_and_offers_undo() => Ui.Run(ui =>
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", InDays(0)), DateTime.Now);
        var view = Make(ui);

        var box = UiTest.Descendants<CheckBox>(UiTest.Named<ItemsControl>(view, "UpNextRows")).Single();
        box.IsChecked = true;
        ui.Pump();

        Assert.Empty(UpNextTitles(view));
        Assert.Contains(ui.Database.GetFinishedForList(DateTime.Now), item => item.Title == "Water the plants");
        var bar = UiTest.Named<UndoBar>(view, "Bar");
        Assert.Equal(Visibility.Visible, bar.Visibility);
    });

    [Fact]
    public void Checking_a_row_tells_the_window_once_after_up_next_has_caught_up() => Ui.Run(ui =>
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", InDays(0)), DateTime.Now);
        var view = Make(ui);
        var heard = new List<IReadOnlyList<string>>();
        view.Changed += () => heard.Add(UpNextTitles(view));

        UiTest.Descendants<CheckBox>(UiTest.Named<ItemsControl>(view, "UpNextRows")).Single().IsChecked = true;
        ui.Pump();

        Assert.Equal([[]], heard);
    });

    [Fact]
    public void Checking_a_dose_already_taken_changes_nothing_offers_no_undo_and_leaves_the_box_unchecked() => Ui.Run(ui =>
    {
        ui.Database.CompleteCapture(ui.Database.AddCapture("Vitamin D"), [new SortedItem(ItemKind.Reminder, "Vitamin D", InDays(0), null, new TimeOnly(9, 0), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true)]);
        ui.Database.TakeDose(ui.Database.GetOpenItems().Single(item => item.Title == "Vitamin D"), DateTime.Now);
        var view = Make(ui);
        var replies = new List<string>();
        view.Reply = replies.Add;

        // Taken today, so the dose shows for tomorrow, and checking it again changes nothing.
        CheckBox Box() => UiTest.Descendants<CheckBox>(UiTest.Named<ItemsControl>(view, "UpNextRows")).Single();
        Box().IsChecked = true;
        ui.Pump();

        Assert.Single(Assert.Single(ui.Database.GetDoses()).Taken);
        Assert.StartsWith("Already marked taken", Assert.Single(replies), StringComparison.Ordinal);
        Assert.Equal(["Vitamin D"], UpNextTitles(view));
        Assert.False(Box().IsChecked);
        var row = (FrameworkElement)UiTest.Named<ItemsControl>(view, "UpNextRows").ItemContainerGenerator.ContainerFromIndex(0);
        Assert.Equal(1, row.Opacity);
        Assert.True(row.ActualHeight > 0);
        Assert.NotEqual(Visibility.Visible, UiTest.Named<UndoBar>(view, "Bar").Visibility);
    });

    [Fact]
    public void After_midnight_up_next_reads_the_new_day_even_with_the_same_items() => Ui.Run(ui =>
    {
        var evening = DateTime.Today.AddHours(22);
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", InDays(1)), DateTime.Now);
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Return the library books", InDays(0)), DateTime.Now);
        var view = new HomeView { Clock = () => evening };
        view.Connect(new LocalToDoData(ui.Database), null, null, null);
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();

        string? Read(string title, string property) => UiTest.Named<ItemsControl>(view, "UpNextRows").Items.Cast<object>()
            .Where(row => UiTest.Prop<string>(row, "Title") == title).Select(row => UiTest.Prop<string>(row, property)).Single();
        Assert.Equal("Tomorrow", Read("Water the plants", "When"));
        Assert.Equal("Due today", Read("Return the library books", "MarkTip"));

        view.Clock = () => evening.AddHours(3);
        view.Refresh(null);
        ui.Pump();

        Assert.Equal("Today", Read("Water the plants", "When"));
        Assert.Equal("Past its date", Read("Return the library books", "MarkTip"));
    });

    [Fact]
    public void A_wait_to_do_hides_until_its_follow_up_day_stays_off_home_too() => Ui.Run(ui =>
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Lab report feedback", InDays(0)), DateTime.Now);
        var task = ui.Database.GetOpenItems().Single(item => item.Title == "Lab report feedback");
        Assert.Null(ui.Database.MarkWaitingByHand(task, "Prof. Quill", InDays(3), null, DateTime.Now));
        var view = Make(ui);

        Assert.Empty(UpNextTitles(view));
        Assert.StartsWith("Nothing left today · nothing overdue", UiTest.Named<TextBlock>(view, "DayLine").Text);
        Assert.Equal("0", UiTest.Named<ItemsControl>(view, "FigureCells").Items.Cast<UpNextFigure>().First().Number);
    });

    [Fact]
    public void With_no_budget_there_is_no_money_panel_and_a_list_and_a_note_have_theirs() => Ui.Run(ui =>
    {
        ui.Database.AddListEntry(WaypointDatabase.ShoppingList, "oat milk", DateTime.Now);
        ui.Database.AddListEntry(WaypointDatabase.ShoppingList, "bananas", DateTime.Now);
        ui.Database.CreateNote("Camping trip", "Tent, stove, two sleeping bags", DateTime.Now);
        var view = Make(ui);

        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "MoneyPanel").Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "WaitingPanel").Visibility);
        var shopping = Assert.IsType<HomeLine>(UiTest.Named<ContentControl>(view, "ShoppingLine").Content);
        Assert.Equal("2 left", shopping.Value);
        Assert.Contains("oat milk", shopping.Title);
        var note = Assert.IsType<HomeLine>(UiTest.Named<ContentControl>(view, "NoteLine").Content);
        Assert.Equal("Camping trip", note.Title);
        Assert.Equal("Tent, stove, two sleeping bags", note.Detail);
    });

    [Fact]
    public void A_panel_link_says_where_it_goes() => Ui.Run(ui =>
    {
        var view = Make(ui);
        var went = new List<HomeLink>();
        view.Go += went.Add;

        foreach (var name in new[] { "Open To do", "Open Budget", "Open the Shopping list" })
        {
            var link = UiTest.Descendants<Button>(view).Single(button => System.Windows.Automation.AutomationProperties.GetName(button) == name);
            link.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, link));
        }

        Assert.Equal([HomeLink.ToDo, HomeLink.Budget, HomeLink.Shopping], went);
    });

    [Fact]
    public void The_panels_sit_in_three_columns_in_a_normal_window_and_one_when_narrow() => Ui.Run(ui =>
    {
        var view = Make(ui);
        Assert.Contains(UiTest.Named<StackPanel>(view, "MoneyPanel"), UiTest.Named<StackPanel>(view, "Column3").Children.Cast<UIElement>());

        view.Width = 400;
        ui.Pump();
        var first = UiTest.Named<StackPanel>(view, "Column1").Children.Cast<UIElement>().ToList();
        Assert.Equal(6, first.Count);
        Assert.Empty(UiTest.Named<StackPanel>(view, "Column3").Children);
    });
}
