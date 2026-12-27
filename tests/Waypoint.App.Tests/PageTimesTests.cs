using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;

namespace Waypoint.App.Tests;

/// <summary>Runs only when WAYPOINT_PAGE_TIMES names a file, so the usual test run never times anything.</summary>
public sealed class PageTimesFactAttribute : FactAttribute
{
    public PageTimesFactAttribute()
    {
        if (string.IsNullOrEmpty(Environment.GetEnvironmentVariable("WAYPOINT_PAGE_TIMES")))
        {
            Skip = "Set WAYPOINT_PAGE_TIMES to a file to time the pages opening and refreshing on made-up data.";
        }
    }
}

/// <summary>
/// How long each page takes to open and to refresh, on made-up data of everyday and of very large sizes, written to
/// the file WAYPOINT_PAGE_TIMES names. For looking at by hand: nothing here passes or fails on a time.
/// </summary>
public sealed class PageTimesTests
{
    private static readonly string[] Courses = ["CHEM 110", "MATH 201", "HIST 105"];

    private static DateOnly InDays(int days) => DateOnly.FromDateTime(DateTime.Now).AddDays(days);

    private static void Write(string line) => File.AppendAllText(Environment.GetEnvironmentVariable("WAYPOINT_PAGE_TIMES")!, line + Environment.NewLine);

    /// <summary>
    /// How long the window is held up, which is the work and the drawing that follows it, then how long until
    /// everything left for later has been done too.
    /// </summary>
    private static string Time(UiTest ui, Action work)
    {
        var watch = Stopwatch.StartNew();
        work();
        var frame = new System.Windows.Threading.DispatcherFrame();
        System.Windows.Threading.Dispatcher.CurrentDispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Input, () => frame.Continue = false);
        System.Windows.Threading.Dispatcher.PushFrame(frame);
        var held = watch.ElapsedMilliseconds;
        ui.Pump();
        var all = watch.ElapsedMilliseconds;
        return all - held > 20 ? $"{held} ms (all drawn after {all} ms)" : $"{held} ms";
    }

    /// <summary>Picks an entry in a page's column, as clicking it would.</summary>
    private static void Pick(FrameworkElement view, string key)
    {
        var places = UiTest.Named<ListBox>(UiTest.Named<NestedColumn>(view, "Column"), "Entries");
        places.SelectedItem = places.Items.Cast<ColumnEntry>().Single(entry => entry.Key == key);
    }

    /// <summary>Open items the way a term leaves them: a few late, most in the coming weeks, some with no day, some with steps.</summary>
    internal static List<StoredItem> OpenItems(WaypointDatabase database, int count)
    {
        var now = DateTime.Now;
        var items = new List<StoredItem>();
        for (var index = 0; index < count; index++)
        {
            DateOnly? day = index % 5 == 4 ? null : InDays((index % 7 == 0 ? -3 : 0) + (index * 37 % 45));
            var kind = index % 11 == 0 ? ItemKind.Deadline : index % 17 == 0 ? ItemKind.Reminder : ItemKind.Task;
            TimeOnly? time = kind == ItemKind.Task || day is null ? null : new TimeOnly(9 + (index % 10), 0);
            var item = database.AddByHand(new HandAddedItem(kind, $"Made-up thing to do number {index + 1}", day, time, Course: index % 4 == 0 ? Courses[index % 3] : null), now).Item!;
            items.Add(item);
            if (index % 10 == 3)
            {
                database.AddSteps(item, ["Find the page", "Write the first line", "Check it over"], now);
            }
        }

        return items;
    }

    [PageTimesFact]
    public void To_do() => Ui.Run(_ =>
    {
        // The first, small one is only there so the later ones aren't timed making the page for the first time.
        foreach (var count in new[] { 20, 50, 200, 500, 2000 })
        {
            using var ui = new UiTest();
            var items = OpenItems(ui.Database, count);
            var read = Stopwatch.StartNew();
            ui.Database.GetOpenItems();
            ui.Database.GetFinishedForList(DateTime.Now);
            var reading = read.ElapsedMilliseconds;

            var view = new TodayView();
            view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
            ui.Host(view);
            var first = Time(ui, () => view.Refresh(null));
            var same = Time(ui, () => view.Refresh(null));
            ui.Database.SetDone(items[count / 2], true);
            var one = Time(ui, () => view.Refresh(null));
            var search = Time(ui, () => UiTest.Named<NestedColumn>(view, "Column").SetSearch("number 1"));
            var cleared = Time(ui, () => UiTest.Named<NestedColumn>(view, "Column").SetSearch(""));
            var filter = Time(ui, () => UiTest.Named<ListBox>(UiTest.Named<NestedColumn>(view, "Column"), "Entries").SelectedIndex = 2);
            var all = Time(ui, () => Pick(view, "all"));
            var week = Time(ui, () => UiTest.Call(view, "OnViewToggleClicked", view, new RoutedEventArgs()));
            var list = Time(ui, () => UiTest.Call(view, "OnViewToggleClicked", view, new RoutedEventArgs()));
            Write($"To do, {count} open: read {reading} ms, first show {first}, refresh unchanged {same}, refresh after one done {one}, search {search}, search cleared {cleared}, a filter picked {filter}, All picked {all}, week view {week}, back to the list {list}");
        }
    });

    private static readonly string[] Shops = ["Made Up Diner", "Corner Grocer", "Example Books", "Sample Pharmacy", "Placeholder Gas", "Imaginary Cafe"];
    private static readonly string[] Categories = ["Meals out", "Groceries", "School", "Health", "Car", "Coffee"];

    /// <summary>Purchases spread evenly over the last <paramref name="days"/> days.</summary>
    private static void Purchases(WaypointDatabase database, int count, int days = 365)
    {
        var now = DateTime.Now;
        foreach (var name in Categories)
        {
            database.AddCategory(name, 20000, BudgetPeriod.Month);
        }

        for (var index = 0; index < count; index++)
        {
            database.AddExpense($"{Shops[index % Shops.Length]} {index % 40}", 250 + (index * 37 % 4000), Categories[index % Categories.Length], InDays(-(index * days / count)), now);
        }
    }

    [PageTimesFact]
    public void Budget() => Ui.Run(_ =>
    {
        foreach (var (count, days) in new[] { (60, 365), (1500, 365), (10000, 365), (10000, 20) })
        {
            using var ui = new UiTest();
            Purchases(ui.Database, count, days);
            var data = new LocalBudgetData(ui.Database);
            var read = Stopwatch.StartNew();
            data.GetPage(new DateOnly(DateTime.Now.Year, DateTime.Now.Month, 1), DateOnly.FromDateTime(DateTime.Now));
            var reading = read.ElapsedMilliseconds;

            var view = new BudgetView();
            ui.Host(view);
            var first = Time(ui, () => view.Connect(data, () => { }));
            var same = Time(ui, view.Refresh);
            ui.Database.AddExpense("Made Up Diner 999", 1234, "Meals out", InDays(0), DateTime.Now);
            var one = Time(ui, view.Refresh);
            var column = UiTest.Named<NestedColumn>(view, "Column");
            var purchases = Time(ui, () => Pick(view, "purchases"));
            var search = Time(ui, () => column.SetSearch("grocer"));
            var cleared = Time(ui, () => column.SetSearch(""));
            ui.Database.AddExpense("Made Up Diner 998", 1234, "Meals out", InDays(0), DateTime.Now);
            var onePurchase = Time(ui, view.Refresh);
            var earlier = Time(ui, () => UiTest.Call(view, "OnPreviousMonth", view, new RoutedEventArgs()));
            var rows = UiTest.Descendants<FrameworkElement>(view).Count(element => element.Name == "PurchaseLine");
            Write($"Budget, {count} purchases over {days} days ({rows} rows drawn at the end): read {reading} ms, first show {first}, refresh unchanged {same}, refresh after one purchase {one}, Purchases opened {purchases}, search {search}, search cleared {cleared}, refresh after one purchase on Purchases {onePurchase}, month before {earlier}");
        }
    });

    [PageTimesFact]
    public void Notes_and_lists() => Ui.Run(_ =>
    {
        foreach (var (notes, entries) in new[] { (10, 10), (200, 100), (1000, 2000) })
        {
            using var ui = new UiTest();
            var now = DateTime.Now;
            var folders = Enumerable.Range(0, 6).Select(index => ui.Database.CreateNoteFolder($"Made-up folder {index + 1}", null, now).Id).ToList();
            var body = string.Join("\n\n", Enumerable.Range(0, 12).Select(index => $"## Part {index + 1}\n\nA made-up paragraph about nothing in particular, long enough to wrap once or twice on the page. - [ ] one thing\n- [x] another"));
            var ids = new List<long>();
            for (var index = 0; index < notes; index++)
            {
                ids.Add(ui.Database.CreateNote($"Made-up note {index + 1}", body, now.AddMinutes(-index), index % 7 == 0 ? null : folders[index % folders.Count]));
            }

            for (var list = 0; list < 6; list++)
            {
                ui.Database.CreateList($"Errands {list + 1}", now);
                for (var index = 0; index < 30; index++)
                {
                    ui.Database.AddListEntry($"Errands {list + 1}", $"Made-up entry {index + 1}", now);
                }
            }

            ui.Database.CreateList("Everything", now);
            for (var index = 0; index < entries; index++)
            {
                ui.Database.AddListEntry("Everything", $"Made-up entry {index + 1}", now);
            }

            var view = new NotesView();
            view.Connect(ui.Database);
            ui.Host(view);
            var first = Time(ui, () => view.Refresh(force: true));
            var same = Time(ui, () => view.Refresh());
            ui.Database.CreateNote("One more made-up note", body, now, null);
            var one = Time(ui, () => view.Refresh());
            var column = UiTest.Named<NestedColumn>(view, "Column");
            var search = Time(ui, () => column.SetSearch("paragraph"));
            var cleared = Time(ui, () => column.SetSearch(""));
            var pick = Time(ui, () => UiTest.Named<ListBox>(view, "NotesList").SelectedIndex = 5);
            Write($"Notes, {notes} notes: first show {first}, refresh unchanged {same}, refresh after one new note {one}, search {search}, search cleared {cleared}, another note picked {pick}");

            var list1 = Time(ui, () => Pick(view, "list:Everything"));
            var listSame = Time(ui, () => view.Refresh());
            ui.Database.AddListEntry("Everything", "One more made-up entry", now);
            var listOne = Time(ui, () => view.Refresh());
            var small = Time(ui, () => Pick(view, "list:Errands 1"));
            var back = Time(ui, () => Pick(view, "list:Everything"));
            var listSearch = Time(ui, () => column.SetSearch("entry 7"));
            Write($"Lists, a list of {entries}: opened again {back}, searched {listSearch}, opened {list1}, refresh unchanged {listSame}, refresh after one new entry {listOne}, a list of 30 opened {small}");
        }
    });

    [PageTimesFact]
    public void History_Home_and_Find() => Ui.Run(_ =>
    {
        foreach (var (done, open, purchases) in new[] { (20, 20, 20), (1500, 200, 1500), (6000, 2000, 10000) })
        {
            using var ui = new UiTest();
            var now = DateTime.Now;
            OpenItems(ui.Database, open);
            for (var index = 0; index < done; index++)
            {
                var item = ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, $"Made-up finished thing {index + 1}", InDays(-(index * 365 / done))), now).Item!;
                ui.Database.SetDone(item, true);
            }

            Purchases(ui.Database, purchases);
            for (var index = 0; index < 200; index++)
            {
                ui.Database.CreateNote($"Made-up note {index + 1}", "A made-up paragraph about nothing in particular.", now.AddMinutes(-index));
            }

            var history = new HistoryView();
            history.Connect(ui.Database, () => { });
            ui.Host(history);
            var first = Time(ui, history.Refresh);
            var same = Time(ui, history.Refresh);
            var extra = ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "One more made-up finished thing", InDays(0)), now).Item!;
            ui.Database.SetDone(extra, true);
            var one = Time(ui, history.Refresh);
            var column = UiTest.Named<NestedColumn>(history, "Column");
            var search = Time(ui, () => column.SetSearch("thing 12"));
            Write($"History, {done} finished: first show {first}, refresh unchanged {same}, refresh after one more {one}, search {search}");

            var home = new HomeView();
            home.Connect(new LocalToDoData(ui.Database), new LocalBudgetData(ui.Database), new LocalListsData(ui.Database), new LocalNotesData(ui.Database));
            ui.Host(home);
            var homeFirst = Time(ui, () => home.Refresh(null));
            var homeSame = Time(ui, () => home.Refresh(null));
            ui.Database.SetDone(ui.Database.GetOpenItems().First(item => !item.Done), true);
            var homeOne = Time(ui, () => home.Refresh(null));
            Write($"Home, {open} open, {purchases} purchases: first show {homeFirst}, refresh unchanged {homeSame}, refresh after one done {homeOne}");

            var sources = new FindSources(new LocalToDoData(ui.Database), new LocalListsData(ui.Database), new LocalNotesData(ui.Database), new LocalHistoryData(ui.Database), new LocalBudgetData(ui.Database));
            var looking = Stopwatch.StartNew();
            var found = FindAnywhere.Search("made-up", sources);
            var looked = looking.ElapsedMilliseconds;
            var find = new FindView();
            find.Connect(sources);
            ui.Host(find);
            UiTest.Named<TextBox>(find, "SearchBox").Text = "made-up";
            var shown = Time(ui, find.Search);
            UiTest.Named<TextBox>(find, "SearchBox").Text = "diner 7";
            var narrow = Time(ui, find.Search);
            Write($"Find, {done} finished, {open} open, {purchases} purchases: looking for a common word {looked} ms off the window ({found.Count} found), looked for and shown {shown}, a rarer one {narrow}");
        }
    });
}
