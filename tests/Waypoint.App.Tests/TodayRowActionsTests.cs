using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Waypoint.App;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>What a To do row does when it's finished, changed, or deleted by click or key: each says so on the page's bar, with Undo where there's a way back.</summary>
public sealed class TodayRowActionsTests
{
    private static DateOnly InDays(int days) => DateOnly.FromDateTime(DateTime.Now).AddDays(days);

    private static StoredItem Add(UiTest ui, string title, int inDays) =>
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, title, InDays(inDays)), DateTime.Now).Item!;

    private static (TodayView View, List<string> Replies) Make(UiTest ui)
    {
        var replies = new List<string>();
        var view = new TodayView();
        view.Connect(ui.Database, () => { }, _ => { }, replies.Add, () => { });
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();
        return (view, replies);
    }

    private static CheckBox Row(TodayView view, string title)
    {
        view.UpdateLayout();
        return UiTest.Descendants<CheckBox>(UiTest.Named<ScrollViewer>(view, "ItemsScroll"))
            .Single(box => box.DataContext is { } row && row.GetType().Name == "ItemRow" && UiTest.Prop<string>(row, "Title") == title);
    }

    private static UndoBar Bar(TodayView view) => UiTest.Named<UndoBar>(view, "Bar");

    private static string BarText(TodayView view) => UiTest.Named<TextBlock>(Bar(view), "Message").Text;

    private static Button UndoButton(TodayView view) => UiTest.Named<Button>(Bar(view), "UndoButton");

    private static void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));

    private static StoredItem Stored(UiTest ui, long id) => ui.Database.GetOpenItems().Single(item => item.Id == id);

    [Fact]
    public void Checking_a_box_draws_only_its_own_day_again() => Ui.Run(ui =>
    {
        Add(ui, "Return library books", 1);
        Add(ui, "Email advisor", 1);
        var call = Add(ui, "Call the clinic", 5);
        Add(ui, "Sweep the porch", 5);
        var (view, _) = Make(ui);
        var other = Row(view, "Call the clinic");

        Row(view, "Return library books").IsChecked = true;
        ui.Pump();

        Assert.True(Row(view, "Return library books").IsChecked);
        Assert.False(Row(view, "Email advisor").IsChecked);
        Assert.Same(other, Row(view, "Call the clinic"));

        // A day that did change, one that's new and one that's gone all show, in order.
        ui.Database.ChangeItem(new ItemChange(ItemSource.Capture, call.Id, ChangeAction.Update, "Call the dentist"), DateTime.Now);
        Add(ui, "Water the plants", 3);
        view.Refresh(null);
        ui.Pump();

        Assert.Equal(["Email advisor", "Return library books", "Water the plants", "Call the dentist", "Sweep the porch"], Titles(view));

        ui.Database.DeleteItem(ui.Database.GetOpenItems().Single(item => item.Title == "Water the plants"), DateTime.Now);
        view.Refresh(null);
        ui.Pump();

        Assert.Equal(["Email advisor", "Return library books", "Call the dentist", "Sweep the porch"], Titles(view));
    });

    [Fact]
    public void A_box_whose_change_was_not_kept_goes_back_to_how_it_was() => Ui.Run(ui =>
    {
        Add(ui, "Return library books", 1);
        var (view, _) = Make(ui);
        using (var connection = new Microsoft.Data.Sqlite.SqliteConnection($"Data Source={ui.DatabasePath}"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "CREATE TRIGGER keep_open BEFORE UPDATE OF done ON items BEGIN SELECT RAISE(IGNORE); END";
            command.ExecuteNonQuery();
        }

        Row(view, "Return library books").IsChecked = true;
        ui.Pump();

        Assert.False(Row(view, "Return library books").IsChecked);
    });

    private static List<string> Titles(TodayView view) =>
        UiTest.Descendants<CheckBox>(UiTest.Named<ScrollViewer>(view, "ItemsScroll"))
            .Where(box => box.DataContext is { } row && row.GetType().Name == "ItemRow").Select(box => UiTest.Prop<string>(box.DataContext, "Title")!).ToList();

    [Fact]
    public void Checking_a_box_says_so_with_undo_even_when_done_rows_are_hidden() => Ui.Run(ui =>
    {
        var task = Add(ui, "Return library books", 1);
        var (view, _) = Make(ui);
        UiTest.Named<CheckBox>(view, "HideFinished").IsChecked = true;
        ui.Pump();

        Row(view, "Return library books").IsChecked = true;
        ui.Pump();

        Assert.DoesNotContain(ui.Database.GetOpenItems(), item => item.Id == task.Id);
        Assert.Equal(Visibility.Visible, Bar(view).Visibility);
        Assert.Equal("Marked Return library books done", BarText(view));
        Assert.Equal(Visibility.Visible, UndoButton(view).Visibility);

        Click(UndoButton(view));
        ui.Pump();
        Assert.False(Stored(ui, task.Id).Done);
        Assert.False(Row(view, "Return library books").IsChecked);
    });

    [Fact]
    public void A_click_on_a_rows_words_picks_it_and_only_the_box_marks_it_done() => Ui.Run(ui =>
    {
        var task = Add(ui, "Water the ferns", 1);
        var (view, _) = Make(ui);
        var row = Row(view, "Water the ferns");
        var words = UiTest.Descendants<TextBlock>(row).First(block => block.Text == "Water the ferns");

        var press = new MouseButtonEventArgs(Mouse.PrimaryDevice, 0, MouseButton.Left) { RoutedEvent = UIElement.PreviewMouseDownEvent };
        words.RaiseEvent(press);
        ui.Pump();

        Assert.True(press.Handled);
        Assert.False(Stored(ui, task.Id).Done);
        Assert.True(UiTest.Prop<bool>(Row(view, "Water the ferns").DataContext, "IsSelected"));

        // A second click on the same words lets it go again.
        words.RaiseEvent(new MouseButtonEventArgs(Mouse.PrimaryDevice, 0, MouseButton.Left) { RoutedEvent = UIElement.PreviewMouseDownEvent });
        Assert.False(UiTest.Prop<bool>(row.DataContext, "IsSelected"));

        // The box itself isn't held back.
        var onBox = new MouseButtonEventArgs(Mouse.PrimaryDevice, 0, MouseButton.Left) { RoutedEvent = UIElement.PreviewMouseDownEvent };
        row.RaiseEvent(onBox);
        Assert.False(onBox.Handled);
    });

    [Fact]
    public void Rename_from_the_menu_says_so_on_the_bar_and_undo_puts_the_old_name_back() => Ui.Run(ui =>
    {
        var task = Add(ui, "Call the dentist", 2);
        var (view, replies) = Make(ui);
        ui.RenameAnswer = "Call the dentist about Friday";

        ui.Choose(ui.RightClick(Row(view, "Call the dentist"))!, "Rename");
        ui.Pump();

        Assert.Equal("Call the dentist about Friday", Stored(ui, task.Id).Title);
        Assert.Equal("Renamed to Call the dentist about Friday", BarText(view));
        Assert.Empty(replies);

        Click(UndoButton(view));
        ui.Pump();
        Assert.Equal("Call the dentist", Stored(ui, task.Id).Title);
    });

    [Fact]
    public void Reschedule_from_the_menu_says_so_on_the_bar_and_undo_moves_it_back() => Ui.Run(ui =>
    {
        var task = Add(ui, "Pick up the parcel", 3);
        var (view, replies) = Make(ui);

        ui.Choose(ui.RightClick(Row(view, "Pick up the parcel"))!, "Reschedule", "Tomorrow");
        ui.Pump();

        Assert.Equal(InDays(1), Stored(ui, task.Id).DueDate);
        Assert.StartsWith("Moved Pick up the parcel to ", BarText(view), StringComparison.Ordinal);
        Assert.Equal(Visibility.Visible, UndoButton(view).Visibility);
        Assert.Empty(replies);

        Click(UndoButton(view));
        ui.Pump();
        Assert.Equal(InDays(3), Stored(ui, task.Id).DueDate);
    });

    [Fact]
    public void A_move_that_cant_be_put_back_says_why_and_offers_no_undo() => Ui.Run(ui =>
    {
        var undated = new StoredItem(1, ItemKind.Task, "Sort the drawer", null, null, false);
        Assert.Contains("no date before", TodayView.MoveBack(undated, null).Why, StringComparison.Ordinal);

        var dated = undated with { DueDate = InDays(2) };
        Assert.Contains("no time before", TodayView.MoveBack(dated, new TimeOnly(9, 0)).Why, StringComparison.Ordinal);
        Assert.Equal((InDays(2), (TimeOnly?)null, (string?)null), TodayView.MoveBack(dated, null));
    });

    [Fact]
    public void Stop_reminders_says_so_on_the_bar() => Ui.Run(ui =>
    {
        Add(ui, "Renew the bus pass", 2);
        var (view, replies) = Make(ui);

        ui.Choose(ui.RightClick(Row(view, "Renew the bus pass"))!, "Stop reminders");
        ui.Pump();

        Assert.Equal("No more reminders for Renew the bus pass", BarText(view));
        Assert.Empty(replies);
    });

    [Fact]
    public void Delete_on_a_focused_row_deletes_it_with_undo() => Ui.Run(ui =>
    {
        var task = Add(ui, "Book the hall", 2);
        var (view, _) = Make(ui);
        var row = Row(view, "Book the hall");
        ui.Focus(row);

        Assert.True(ui.Press(row, Key.Delete));

        Assert.DoesNotContain(ui.Database.GetOpenItems(), item => item.Id == task.Id && !item.Done);
        Assert.Equal("Deleted Book the hall", BarText(view));
        Click(UndoButton(view));
        ui.Pump();
        Assert.False(Stored(ui, task.Id).Done);
    });

    [Fact]
    public void Done_is_the_one_word_for_a_finished_item_on_to_do_and_history() => Ui.Run(ui =>
    {
        var task = Add(ui, "Mail the form", 0);
        ui.Database.SetDone(task, true);
        var (view, _) = Make(ui);
        Assert.Equal("Hide 1 done", UiTest.Named<TextBlock>(view, "HideFinishedText").Text);

        var history = new HistoryView();
        history.Connect(ui.Database, () => { });
        ui.Host(history);
        history.Refresh();
        ui.Pump();
        var filters = UiTest.Named<ListBox>(UiTest.Named<NestedColumn>(history, "Column"), "Entries").Items.Cast<ColumnEntry>();
        Assert.Contains(filters, entry => entry.Key == nameof(HistoryFilter.Completed) && entry.Label == "Done");
        Assert.Contains(UiTest.Descendants<TextBlock>(history), block => block.Text.StartsWith("Done ", StringComparison.Ordinal));
    });

    [Fact]
    public void Checking_a_dose_already_taken_today_changes_nothing_and_offers_no_undo() => Ui.Run(ui =>
    {
        var today = InDays(0);
        ui.Database.CompleteCapture(ui.Database.AddCapture("Vitamin D"), [new SortedItem(ItemKind.Reminder, "Vitamin D", today, null, new TimeOnly(9, 0), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true)]);
        var dose = ui.Database.GetOpenItems().Single(item => item.Title == "Vitamin D");
        ui.Database.TakeDose(dose, DateTime.Now);
        var (view, replies) = Make(ui);

        Row(view, "Vitamin D").IsChecked = true;
        ui.Pump();

        Assert.Single(Assert.Single(ui.Database.GetDoses()).Taken);
        Assert.StartsWith("Already marked taken", replies.Last(), StringComparison.Ordinal);
        Assert.False(Bar(view).Visibility == Visibility.Visible && UndoButton(view).Visibility == Visibility.Visible, "a dose offered Undo");
        Assert.False(Row(view, "Vitamin D").IsChecked);
    });

    [Fact]
    public void Undoing_a_feed_items_move_puts_it_back_on_its_feed_date() => Ui.Run(ui =>
    {
        ui.Database.ReplaceCalendarEvents([new CalendarEvent("essay", "Essay draft", "ENG 102", InDays(3), null)]);
        var essay = ui.Database.GetOpenItems().Single(item => item.Title == "Essay draft");
        Assert.False(ui.Database.IsMovedFromFeed(essay));
        var (view, _) = Make(ui);

        ui.Choose(ui.RightClick(Row(view, "Essay draft"))!, "Reschedule", "Tomorrow");
        ui.Pump();
        essay = ui.Database.GetOpenItems().Single(item => item.Title == "Essay draft");
        Assert.Equal(InDays(1), essay.DueDate);
        Assert.True(ui.Database.IsMovedFromFeed(essay));

        Click(UndoButton(view));
        ui.Pump();
        essay = ui.Database.GetOpenItems().Single(item => item.Title == "Essay draft");
        Assert.Equal(InDays(3), essay.DueDate);
        Assert.False(ui.Database.IsMovedFromFeed(essay));
    });

    [Fact]
    public void An_undo_leaves_an_item_that_changed_since_as_it_is() => Ui.Run(ui =>
    {
        var task = Add(ui, "Call the dentist", 2);
        var (view, _) = Make(ui);
        ui.RenameAnswer = "Call the dentist about Friday";
        ui.Choose(ui.RightClick(Row(view, "Call the dentist"))!, "Rename");
        ui.Pump();

        // Renamed again elsewhere, such as from Discord, before Undo is pressed.
        ui.Database.ChangeItem(new ItemChange(ItemSource.Capture, task.Id, ChangeAction.Update, "Call the dentist on Monday"), DateTime.Now);
        Click(UndoButton(view));
        ui.Pump();

        Assert.Equal("Call the dentist on Monday", Stored(ui, task.Id).Title);
        Assert.Equal("Call the dentist has changed since, so it was left as it is.", BarText(view));
    });

    [Fact]
    public void Each_row_has_a_more_button_that_opens_its_menu() => Ui.Run(ui =>
    {
        Add(ui, "Clean the oven", 2);
        var (view, _) = Make(ui);
        var more = UiTest.Descendants<Button>(UiTest.Named<ScrollViewer>(view, "ItemsScroll"))
            .Single(button => System.Windows.Automation.AutomationProperties.GetName(button) == "More for Clean the oven");

        // Shown while the row is pointed at or focused, and never a stop of its own for Tab.
        Assert.False(more.Focusable);
        Assert.Equal(0, more.Opacity);
        ui.Focus(Row(view, "Clean the oven"));
        Assert.Equal(1, more.Opacity);

        var before = ui.Menus.Count;
        Click(more);
        ui.Pump();
        Assert.True(ui.Menus.Count > before);
        Assert.Contains("Mark done", UiTest.Labels(ui.Menus[^1]));
        ui.Close(ui.Menus[^1]);
    });

    [Fact]
    public void Every_part_of_a_row_and_its_steps_counts_as_pointed_at_so_the_menu_button_stays() => Ui.Run(ui =>
    {
        ui.Database.CompleteCapture(ui.Database.AddCapture("Made up trip"),
            [new SortedItem(ItemKind.Task, "Made up trip", InDays(1), null, Steps: [new PlannedStep("Made up packing", null)])]);
        var (view, _) = Make(ui);
        view.UpdateLayout();
        var buttons = UiTest.Descendants<Button>(UiTest.Named<ScrollViewer>(view, "ItemsScroll")).Where(button => button.ToolTip as string == "More").ToList();
        Assert.Equal(2, buttons.Count);

        foreach (var button in buttons)
        {
            // The button shows while the mouse is over the nearest Border around it.
            DependencyObject parent = button;
            while (parent is not Border)
            {
                parent = System.Windows.Media.VisualTreeHelper.GetParent(parent);
            }

            var row = (Border)parent;
            Assert.True(row.ActualWidth > 100 && row.ActualHeight > 10);
            for (double x = 1; x < row.ActualWidth; x += 4)
            {
                for (double y = 1; y < row.ActualHeight; y += 2)
                {
                    Assert.True(row.InputHitTest(new Point(x, y)) is not null, $"Nothing at {x}, {y} of {row.ActualWidth} by {row.ActualHeight}");
                }
            }
        }
    });
}
