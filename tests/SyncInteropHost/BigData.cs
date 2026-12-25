using System.Diagnostics;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

/// <summary>
/// A large made-up database, for timing a phone's first pairing: months of To do items (some done, some repeating),
/// purchases, notes with real bodies in folders, and lists. Made through the same methods the pages use, before sync
/// is turned on, so turning it on is timed over all of it.
/// </summary>
internal static class BigData
{
    public static long Fill(WaypointDatabase database, int items, int purchases, int notes)
    {
        var watch = Stopwatch.StartNew();
        var random = new Random(20261225);
        var start = new DateTime(2026, 3, 1, 9, 0, 0);
        for (var i = 0; i < items; i++)
        {
            var at = start.AddMinutes(i * 40);
            var day = DateOnly.FromDateTime(at).AddDays(random.Next(0, 6));
            TimeOnly? time = random.Next(3) == 0 ? new TimeOnly(random.Next(7, 22), 15 * random.Next(4)) : null;
            if (i % 50 == 7)
            {
                var title = $"Made up chore {i}";
                database.CompleteCapture(database.AddCapture(title, at), [new SortedItem(ItemKind.Reminder, title, day, null, time ?? new TimeOnly(9, 0), Recurs: new Recurrence(RecurrenceUnit.Week))]);
                continue;
            }

            var added = database.AddByHand(new HandAddedItem(i % 9 == 0 ? ItemKind.Deadline : ItemKind.Task, $"Made up errand {i}", day, time), at);
            if (added.Item is { } item && random.Next(10) < 7)
            {
                database.ChangeItem(new ItemChange(ItemSource.Capture, item.Id, ChangeAction.Done), at.AddHours(3));
            }
        }

        string[] categories = ["Food", "Fun", "Made up", "Hobby", "Transit"];
        foreach (var category in categories)
        {
            database.AddCategory(category, 20000, BudgetPeriod.Month);
        }

        for (var i = 0; i < purchases; i++)
        {
            var at = start.AddMinutes(i * 80);
            database.AddExpense($"Made up shop {i % 400}", random.Next(150, 9000), categories[random.Next(categories.Length)], DateOnly.FromDateTime(at), at);
        }

        var folders = new List<long?> { null };
        for (var i = 0; i < 12; i++)
        {
            folders.Add(database.CreateNoteFolder($"Made up folder {i}", null, start).Id);
        }

        var words = string.Join(' ', Enumerable.Repeat("Made up words for a note that goes on for a while.", 40));
        for (var i = 0; i < notes; i++)
        {
            database.CreateNote($"Made up note {i}", words[..random.Next(200, words.Length)], start.AddHours(i * 6), folders[random.Next(folders.Count)]);
        }

        for (var i = 0; i < 20; i++)
        {
            for (var j = 0; j < 25; j++)
            {
                database.AddListEntry($"Made up list {i}", $"Made up entry {i}-{j}", start.AddDays(i));
            }
        }

        return watch.ElapsedMilliseconds;
    }
}
