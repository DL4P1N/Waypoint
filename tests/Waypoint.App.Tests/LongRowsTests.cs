using System.Windows;
using System.Windows.Controls;
using System.Windows.Threading;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>
/// A long list and History draw the rows that fill the screen first and the rest a few at a time, and a change to
/// one row draws that row, not all of them. These count rows drawn, never time.
/// </summary>
public sealed class LongRowsTests
{
    private const string Errands = "Errands";

    /// <summary>Lays out and draws what was asked for, without running the turns that draw the rest of the rows.</summary>
    private static void DrawOnly()
    {
        var frame = new DispatcherFrame();
        Dispatcher.CurrentDispatcher.BeginInvoke(DispatcherPriority.Input, () => frame.Continue = false);
        Dispatcher.PushFrame(frame);
    }

    /// <summary>Runs one turn of drawing more rows. The turn it queues for after itself waits behind this.</summary>
    private static void OneTurn()
    {
        var frame = new DispatcherFrame();
        Dispatcher.CurrentDispatcher.BeginInvoke(DispatcherPriority.Background, () => frame.Continue = false);
        Dispatcher.PushFrame(frame);
    }

    private static void AddEntries(UiTest ui, int count)
    {
        ui.Database.CreateList(Errands, DateTime.Now);
        for (var index = 0; index < count; index++)
        {
            ui.Database.AddListEntry(Errands, $"Made-up errand {index:000}", DateTime.Now.AddSeconds(index));
        }
    }

    /// <summary>Notes with the made-up list picked in its column, as clicking it would, and nothing that waits its turn run yet.</summary>
    private static (NotesView Notes, ListsView Lists, ItemsControl Entries) OpenList(UiTest ui, string list = Errands)
    {
        var notes = new NotesView();
        notes.Connect(ui.Database);
        ui.Host(notes);
        notes.Refresh(force: true);
        ui.Pump();
        var places = UiTest.Named<ListBox>(UiTest.Named<NestedColumn>(notes, "Column"), "Entries");
        places.SelectedItem = places.Items.Cast<ColumnEntry>().Single(entry => entry.Key == "list:" + list);
        var lists = UiTest.Named<ListsView>(notes, "ListsPanel");
        return (notes, lists, UiTest.Named<ItemsControl>(lists, "Entries"));
    }

    private static List<string> Texts(ItemsControl entries) => entries.Items.Cast<object>().Select(row => UiTest.Prop<string>(row, "Text")!).ToList();

    /// <summary>The drawn rows, each the control made for one entry, so a row drawn again is a different one.</summary>
    private static List<DependencyObject> Drawn(ItemsControl list)
    {
        list.UpdateLayout();
        return Enumerable.Range(0, list.Items.Count).Select(index => list.ItemContainerGenerator.ContainerFromIndex(index)).ToList();
    }

    private static CheckBox Box(ItemsControl list, int index)
    {
        list.UpdateLayout();
        return UiTest.Descendants<CheckBox>(list.ItemContainerGenerator.ContainerFromIndex(index)).First();
    }

    [Fact]
    public void A_long_list_draws_the_entries_that_fill_the_screen_and_then_the_rest_a_few_at_a_time() => Ui.Run(ui =>
    {
        AddEntries(ui, 150);
        var (_, lists, entries) = OpenList(ui);
        DrawOnly();

        var first = lists.RowsDrawn;
        Assert.InRange(first, 15, 60);
        Assert.Equal(first, entries.Items.Count);

        OneTurn();
        Assert.Equal(first + DrawnRows.RowsATurn, lists.RowsDrawn);

        ui.Pump();
        Assert.Equal(150, lists.RowsDrawn);
        Assert.Equal(Enumerable.Range(0, 150).Select(index => $"Made-up errand {index:000}"), Texts(entries));
    });

    [Fact]
    public void Adding_an_entry_to_a_long_list_draws_one_row() => Ui.Run(ui =>
    {
        AddEntries(ui, 150);
        var (notes, lists, entries) = OpenList(ui);
        ui.Pump();
        var before = Drawn(entries);

        // It goes at the end, far below the screen, so it's drawn in the turn after, and nothing else is.
        ui.Database.AddListEntry(Errands, "One more made-up errand", DateTime.Now.AddHours(1));
        notes.Refresh();
        DrawOnly();
        Assert.Equal(before, Drawn(entries));
        ui.Pump();

        var after = Drawn(entries);
        Assert.Equal(151, after.Count);
        Assert.Equal("One more made-up errand", Assert.Single(after.Except(before).Select(row => UiTest.Prop<string>(((FrameworkElement)row).DataContext, "Text"))));
        Assert.Empty(before.Except(after));
    });

    [Fact]
    public void Checking_an_entry_of_a_long_list_draws_its_row_again_and_no_other() => Ui.Run(ui =>
    {
        AddEntries(ui, 150);
        var (_, lists, entries) = OpenList(ui);
        ui.Pump();
        var before = Drawn(entries);

        Box(entries, 3).IsChecked = true;
        ui.Pump();

        var after = Drawn(entries);
        var again = Assert.Single(after.Except(before));
        Assert.Equal("Made-up errand 003", UiTest.Prop<string>(((FrameworkElement)again).DataContext, "Text"));
        Assert.True(UiTest.Descendants<CheckBox>(again).First().IsChecked);
        Assert.Single(before.Except(after));
        Assert.True(ui.Database.GetListEntries(Errands).Single(entry => entry.Text == "Made-up errand 003").Done);
    });

    [Fact]
    public void An_entrys_box_whose_change_was_not_kept_goes_back_to_how_it_was() => Ui.Run(ui =>
    {
        AddEntries(ui, 5);
        var (_, _, entries) = OpenList(ui);
        ui.Pump();
        using (var connection = new Microsoft.Data.Sqlite.SqliteConnection($"Data Source={ui.DatabasePath}"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "CREATE TRIGGER keep_open BEFORE UPDATE ON list_entries BEGIN SELECT RAISE(IGNORE); END";
            command.ExecuteNonQuery();
        }

        Box(entries, 1).IsChecked = true;
        ui.Pump();

        Assert.False(Box(entries, 1).IsChecked);
    });

    [Fact]
    public void Showing_an_entry_far_down_a_long_list_draws_down_to_it_and_puts_the_keyboard_on_it() => Ui.Run(ui =>
    {
        AddEntries(ui, 150);
        var (_, lists, entries) = OpenList(ui);
        DrawOnly();
        Assert.True(lists.RowsDrawn < 60);

        lists.Reveal(ui.Database.GetListEntries(Errands).Single(entry => entry.Text == "Made-up errand 120"));
        DrawOnly();

        var focused = Assert.IsType<CheckBox>(System.Windows.Input.Keyboard.FocusedElement);
        Assert.Equal("Made-up errand 120", UiTest.Prop<string>(focused.DataContext, "Text"));
        var scroll = UiTest.Named<ScrollViewer>(lists, "EntriesScroll");
        Assert.InRange(focused.TranslatePoint(new Point(0, 0), scroll).Y, 0, scroll.ViewportHeight - focused.ActualHeight);
    });

    [Fact]
    public void With_motion_on_an_entry_deleted_while_the_rest_are_still_being_drawn_folds_away_and_the_rest_follow() => Ui.Run(ui =>
    {
        if (!SystemParameters.ClientAreaAnimation)
        {
            return;
        }

        Motion.Off = false;
        try
        {
            AddEntries(ui, 150);
            var (_, lists, entries) = OpenList(ui);
            DrawOnly();
            Assert.True(lists.RowsDrawn < 60);

            var delete = UiTest.Descendants<Button>(entries.ItemContainerGenerator.ContainerFromIndex(2)).Single(button => (string)button.Content == "×");
            delete.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, delete));

            ui.PumpUntil(() => lists.RowsDrawn == 149, "the entry to fold away and the rest to be drawn");
            Assert.Equal(Enumerable.Range(0, 150).Where(index => index != 2).Select(index => $"Made-up errand {index:000}"), Texts(entries));
        }
        finally
        {
            Motion.Off = true;
        }
    });

    [Fact]
    public void Undo_while_a_checked_shopping_entry_folds_away_brings_it_back_unchecked() => Ui.Run(ui =>
    {
        if (!SystemParameters.ClientAreaAnimation)
        {
            return;
        }

        ui.Database.AddListEntry(WaypointDatabase.ShoppingList, "eggs", DateTime.Now);
        ui.Database.AddListEntry(WaypointDatabase.ShoppingList, "milk", DateTime.Now.AddSeconds(1));
        var (_, lists, entries) = OpenList(ui, WaypointDatabase.ShoppingList);
        ui.Pump();
        Motion.Off = false;
        try
        {
            Box(entries, 0).IsChecked = true;
            var undo = UiTest.Named<Button>(UiTest.Named<UndoBar>(lists, "Bar"), "UndoButton");
            undo.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, undo));
            var started = DateTime.UtcNow;
            ui.PumpUntil(() => DateTime.UtcNow - started > TimeSpan.FromMilliseconds(500), "the fold to finish");
        }
        finally
        {
            Motion.Off = true;
        }

        Assert.False(ui.Database.GetListEntries(WaypointDatabase.ShoppingList).Single(entry => entry.Text == "eggs").Done);
        Assert.Equal(["eggs", "milk"], Texts(entries));
        Assert.False(Box(entries, 0).IsChecked);
    });

    /// <summary>Asserts that something is wholly inside what its page shows.</summary>
    private static void AssertInView(FrameworkElement element, ScrollViewer scroll) =>
        Assert.InRange(element.TranslatePoint(new Point(0, 0), scroll).Y, -0.5, scroll.ViewportHeight - element.ActualHeight + 0.5);

    [Fact]
    public void Showing_an_entry_a_search_already_found_far_down_the_list_keeps_it_in_view() => Ui.Run(ui =>
    {
        AddEntries(ui, 150);
        var entry = ui.Database.GetListEntries(Errands).Single(found => found.Text == "Made-up errand 140");
        var (notes, lists, entries) = OpenList(ui);
        ui.Pump();
        UiTest.Named<NestedColumn>(notes, "Column").SetSearch("errand 140");
        ui.PumpUntil(() => entries.Items.Count == 1, "the search");

        notes.RevealListEntry(entry);
        DrawOnly();

        var scroll = UiTest.Named<ScrollViewer>(lists, "EntriesScroll");
        var focused = Assert.IsType<CheckBox>(System.Windows.Input.Keyboard.FocusedElement);
        Assert.Equal("Made-up errand 140", UiTest.Prop<string>(focused.DataContext, "Text"));
        AssertInView(focused, scroll);
        var where = focused.TranslatePoint(new Point(0, 0), scroll).Y;

        ui.Pump();
        Assert.Equal(150, lists.RowsDrawn);
        Assert.Same(focused, System.Windows.Input.Keyboard.FocusedElement);
        Assert.Equal(where, focused.TranslatePoint(new Point(0, 0), scroll).Y, 0.5);
    });

    [Fact]
    public void Add_item_stays_in_view_with_the_keyboard_in_it_while_the_rest_of_the_list_is_drawn() => Ui.Run(ui =>
    {
        AddEntries(ui, 200);
        var (_, lists, entries) = OpenList(ui);
        DrawOnly();
        Assert.True(lists.RowsDrawn < 60);

        var delete = UiTest.Descendants<Button>(entries.ItemContainerGenerator.ContainerFromIndex(2)).Single(button => (string)button.Content == "×");
        delete.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, delete));
        DrawOnly();
        var add = UiTest.Named<TextBox>(lists, "AddItem");
        var scroll = UiTest.Named<ScrollViewer>(lists, "EntriesScroll");
        Assert.True(add.IsKeyboardFocused);
        Assert.True(lists.RowsDrawn < 120);
        AssertInView(add, scroll);

        ui.Pump();
        Assert.Equal(199, lists.RowsDrawn);
        Assert.True(add.IsKeyboardFocused);
        AssertInView(add, scroll);
    });

    [Fact]
    public void Scrolling_away_from_add_item_is_left_alone_while_the_rest_of_the_list_is_drawn() => Ui.Run(ui =>
    {
        AddEntries(ui, 200);
        var (_, lists, _) = OpenList(ui);
        DrawOnly();
        var scroll = UiTest.Named<ScrollViewer>(lists, "EntriesScroll");
        UiTest.Named<TextBox>(lists, "AddItem").Focus();
        DrawOnly();
        scroll.ScrollToVerticalOffset(0);

        ui.Pump();
        Assert.Equal(200, lists.RowsDrawn);
        Assert.Equal(0, scroll.VerticalOffset);
    });

    [Fact]
    public void Deleting_a_history_row_while_rows_above_are_still_to_be_drawn_moves_the_keyboard_to_the_next_one() => Ui.Run(ui =>
    {
        // The newest is first, so number 19 is row 80 and number 4 is row 95.
        for (var index = 0; index < 100; index++)
        {
            Finish(ui, $"Made-up {(index is 19 or 4 ? "banjo" : "finished")} thing {index:000}");
        }

        var view = History(ui, 0);
        ui.Pump();
        var entries = UiTest.Named<ItemsControl>(view, "Entries");
        var column = UiTest.Named<NestedColumn>(view, "Column");
        column.SetSearch("banjo");
        ui.PumpUntil(() => entries.Items.Count == 2, "the search");
        var found = Drawn(entries)[0];

        column.SetSearch("");
        DrawOnly();
        var box = UiTest.Descendants<CheckBox>(found).First();
        Assert.Equal("Made-up banjo thing 019", UiTest.Prop<string>(box.DataContext, "Title"));
        Assert.True(box.Focus());
        var drawn = view.RowsDrawn;
        Assert.True(drawn < 80, $"{drawn} rows were drawn already");
        Assert.True(ui.Press(box, System.Windows.Input.Key.Delete));

        Assert.Equal(99, view.RowsDrawn);
        var focused = Assert.IsType<CheckBox>(System.Windows.Input.Keyboard.FocusedElement);
        Assert.Equal("Made-up finished thing 018", UiTest.Prop<string>(focused.DataContext, "Title"));
        AssertInView(focused, UiTest.Named<ScrollViewer>(view, "Scroll"));
    });

    private static HistoryView History(UiTest ui, int finished)
    {
        for (var index = 0; index < finished; index++)
        {
            Finish(ui, $"Made-up finished thing {index:000}");
        }

        var view = new HistoryView();
        view.Connect(ui.Database, () => { });
        ui.Host(view);
        view.Refresh();
        return view;
    }

    private static void Finish(UiTest ui, string title)
    {
        var item = ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, title, DateOnly.FromDateTime(DateTime.Now)), DateTime.Now).Item!;
        ui.Database.SetDone(item, true);
    }

    [Fact]
    public void History_draws_the_rows_that_fill_the_screen_and_then_the_rest() => Ui.Run(ui =>
    {
        var view = History(ui, 80);
        DrawOnly();

        Assert.InRange(view.RowsDrawn, 15, 60);

        ui.Pump();
        Assert.Equal(80, view.RowsDrawn);
    });

    [Fact]
    public void One_more_thing_finished_draws_one_row_of_history() => Ui.Run(ui =>
    {
        var view = History(ui, 80);
        ui.Pump();
        var entries = UiTest.Named<ItemsControl>(view, "Entries");
        var before = Drawn(entries);

        Finish(ui, "One more made-up finished thing");
        view.Refresh();
        DrawOnly();

        var after = Drawn(entries);
        Assert.Equal(81, after.Count);
        Assert.Equal("One more made-up finished thing", UiTest.Prop<string>(((FrameworkElement)Assert.Single(after.Except(before))).DataContext, "Title"));
        Assert.Same(after[0], Assert.Single(after.Except(before)));
        Assert.Empty(before.Except(after));
    });

    /// <summary>This PC's History, except that nothing can be put back, as when the item changed somewhere else meanwhile.</summary>
    private sealed class NothingReopens(WaypointDatabase database) : Waypoint.Core.Remote.IHistoryData
    {
        private readonly Waypoint.Core.Remote.LocalHistoryData _local = new(database);

        public string? GetPreference(string key) => _local.GetPreference(key);

        public void SetPreference(string key, string value) => _local.SetPreference(key, value);

        public IReadOnlyList<Waypoint.Core.Remote.HistoryRow> SearchHistory(string? words, int limit, HistoryFilter filter) => _local.SearchHistory(words, limit, filter);

        public DeletedItem? DeleteHistoryItem(HistoryEntry entry, DateTime now) => _local.DeleteHistoryItem(entry, now);

        public void UndoDelete(DeletedItem deleted, DateTime now) => _local.UndoDelete(deleted, now);

        public bool ReopenEntry(HistoryEntry entry) => false;
    }

    [Fact]
    public void A_history_box_unchecked_with_nothing_put_back_is_checked_when_the_rows_next_change() => Ui.Run(ui =>
    {
        foreach (var title in new[] { "Made-up finished thing 1", "Made-up finished thing 2", "Made-up finished thing 3" })
        {
            Finish(ui, title);
        }

        var view = new HistoryView();
        view.Connect(new NothingReopens(ui.Database), () => { });
        ui.Host(view);
        view.Refresh();
        ui.Pump();
        var entries = UiTest.Named<ItemsControl>(view, "Entries");

        Box(entries, 1).IsChecked = false;
        ui.Pump();
        Assert.Equal(3, entries.Items.Count);

        // Its row says what it said before, but its box doesn't, so it's drawn again along with the others' change.
        Finish(ui, "One more made-up finished thing");
        view.Refresh();
        ui.Pump();

        Assert.Equal(4, entries.Items.Count);
        Assert.All(Enumerable.Range(0, 4), index => Assert.True(Box(entries, index).IsChecked));
    });
}
