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
        foreach (var count in new[] { 50, 200, 500, 2000 })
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
            Write($"To do, {count} open: read {reading} ms, first show {first}, refresh unchanged {same}, refresh after one done {one}, search {search}, search cleared {cleared}");
        }
    });
}
