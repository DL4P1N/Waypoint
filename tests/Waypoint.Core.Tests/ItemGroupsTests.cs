using System.Collections;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Tests;

public class ItemGroupsTests
{
    private static readonly DateOnly Sunday = new(2026, 11, 1);

    private static StoredItem Item(string title, DateOnly? date) => new(1, ItemKind.Task, title, date, null, false);

    /// <summary>A list that counts how often it's read from the start, to tell one pass from one for every row.</summary>
    private sealed class CountedList(IReadOnlyList<StoredItem> items) : IReadOnlyList<StoredItem>
    {
        public int Reads { get; private set; }

        public StoredItem this[int index] => items[index];

        public int Count => items.Count;

        public IEnumerator<StoredItem> GetEnumerator()
        {
            Reads++;
            return items.GetEnumerator();
        }

        IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
    }

    /// <summary>Made-up tasks, every tenth with two steps, and a calendar entry that shares an id with a task.</summary>
    private static List<StoredItem> ManyWithSteps(int count)
    {
        var items = new List<StoredItem>();
        for (var id = 1; id <= count; id++)
        {
            var parent = new StoredItem(id, ItemKind.Task, $"Made up task {id}", id % 3 == 0 ? null : Sunday.AddDays(id % 20), null, false);
            items.Add(parent);
            if (id % 10 == 0)
            {
                items.Add(new StoredItem(count + id * 2 + 1, ItemKind.Task, $"Second step of {id}", null, null, false, ParentRef: ItemRef.Format(parent)));
                items.Add(new StoredItem(count + id * 2, ItemKind.Task, $"First step of {id}", null, null, false, ParentRef: ItemRef.Format(parent)));
            }
        }

        items.Add(new StoredItem(10, ItemKind.Deadline, "Made up calendar entry", Sunday, null, false, ItemSource.Calendar));
        return items;
    }

    [Fact]
    public void The_steps_finder_gives_every_item_the_steps_it_has_after_reading_the_items_once()
    {
        var plain = ManyWithSteps(200);
        var counted = new CountedList(plain);

        var stepsOf = ItemGroups.StepsFinder(counted);

        foreach (var parent in plain)
        {
            Assert.Equal(ItemGroups.StepsOf(parent, plain), stepsOf(parent));
        }

        Assert.Equal(["First step of 10", "Second step of 10"], stepsOf(plain[9]).Select(step => step.Title));
        Assert.Empty(stepsOf(plain[^1]));
        Assert.Equal(1, counted.Reads);
    }

    /// <summary>
    /// To do asks for the steps of every row. Writing the parent's ref out again for each item it was compared with
    /// made 2,000 open tasks take a second to show and 10,000 take half a minute, every time the page refreshed.
    /// </summary>
    [Fact]
    public void Finding_an_items_steps_in_a_long_list_doesnt_write_its_ref_out_for_every_item()
    {
        var items = ManyWithSteps(2000);
        ItemGroups.StepsOf(items[0], items);

        var before = GC.GetAllocatedBytesForCurrentThread();
        foreach (var parent in items)
        {
            ItemGroups.StepsOf(parent, items);
        }

        var used = GC.GetAllocatedBytesForCurrentThread() - before;
        Assert.True(used < 20_000_000, $"Finding the steps of {items.Count} items used {used:N0} bytes.");
    }

    [Fact]
    public void Picking_what_to_start_on_reads_a_long_list_a_few_times_and_not_once_for_every_item()
    {
        var now = Sunday.ToDateTime(new TimeOnly(10, 0));
        var open = new CountedList(ManyWithSteps(300));

        Assert.NotNull(NextAction.Pick(open, [], now, []));
        Assert.InRange(open.Reads, 1, 10);

        var again = new CountedList(ManyWithSteps(300));
        Assert.NotNull(EnergyPicks.Pick(again, EnergyLevel.FifteenMinutes, Sunday));
        Assert.InRange(again.Reads, 1, 10);
    }

    [Theory]
    [InlineData(-1, "Overdue")]
    [InlineData(-30, "Overdue")]
    [InlineData(0, "Today")]
    [InlineData(1, "Tomorrow")]
    [InlineData(6, "Saturday")]
    [InlineData(7, "Sun, Nov 8")]
    public void Labels_days_relative_to_today(int offset, string expected)
    {
        Assert.Equal(expected, ItemGroups.DayLabel(Sunday.AddDays(offset), Sunday));
    }

    [Fact]
    public void Items_without_a_date_get_their_own_label()
    {
        Assert.Equal("No date", ItemGroups.DayLabel(null, Sunday));
    }

    [Fact]
    public void Groups_items_by_day_in_order()
    {
        var groups = ItemGroups.ByDay(
            [Item("a", Sunday), Item("b", Sunday), Item("c", Sunday.AddDays(1)), Item("d", null)],
            Sunday);

        Assert.Equal(["Today", "Tomorrow", "No date"], groups.Select(group => group.Label));
        Assert.Equal(2, groups[0].Items.Count);
    }

    [Fact]
    public void Summarizes_what_was_added()
    {
        var summary = ItemGroups.AddedSummary(
        [
            new SortedItem(ItemKind.Reminder, "Call mom", null, null),
            new SortedItem(ItemKind.Shopping, "Coffee", null, null),
        ]);

        Assert.Equal("Added Call mom to To do, with no date. Added Coffee to Shopping", summary);
    }

    [Fact]
    public void Says_where_each_thing_went_and_for_when()
    {
        var summary = ItemGroups.AddedSummary(
        [
            new SortedItem(ItemKind.Task, "Call the bank about the card", null, null),
            new SortedItem(ItemKind.Reminder, "Dentist", new DateOnly(2026, 11, 12), null, new TimeOnly(15, 0)),
            new SortedItem(ItemKind.Deadline, "Paper", new DateOnly(2026, 11, 13), null),
            new SortedItem(ItemKind.Shopping, "printer ink", null, null),
            new SortedItem(ItemKind.Shopping, "milk", null, null),
            new SortedItem(ItemKind.Expense, "Blue Plate", new DateOnly(2026, 11, 10), 1240),
            new SortedItem(ItemKind.Note, "Gift ideas", null, null),
        ]);

        Assert.Equal(
            "Added Call the bank about the card to To do, with no date. Added Dentist to To do, for Thu, Nov 12 at 3:00 PM. "
            + "Added Paper to To do, due Fri, Nov 13. Added printer ink and milk to Shopping. Added $12.40 at Blue Plate to Budget. "
            + "Added Gift ideas to Notes",
            summary);
        Assert.DoesNotContain("(task)", summary);
    }

    [Theory]
    [InlineData("CS 220-01 Term 1", "CS 220")]
    [InlineData("ENGL 110-01 Term 1", "ENGL 110")]
    [InlineData("ABC 1000-01 Term 1", "ABC 1000")]
    [InlineData("Term 1 Start", "Term 1 Start")]
    public void Shortens_course_names(string course, string expected)
    {
        Assert.Equal(expected, ItemGroups.ShortCourse(course));
    }
}
