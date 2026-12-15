using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Tests;

/// <summary>Home's words: the greeting, the day line, Up next, and each panel's lines.</summary>
public class HomeSummaryTests
{
    // 2026-12-15 is a Tuesday.
    private static readonly DateTime Now = new(2026, 12, 15, 13, 0, 0);
    private static readonly DateOnly Today = DateOnly.FromDateTime(Now);

    private static StoredItem Item(long id, string title, DateOnly? due, ItemKind kind = ItemKind.Task, int? hour = null, bool done = false) =>
        new(id, kind, title, due, null, done, DueAt: hour is { } h && due is { } d ? new DateTimeOffset(d.ToDateTime(new TimeOnly(h, 0))) : null);

    [Theory]
    [InlineData(6, "Good morning")]
    [InlineData(13, "Good afternoon")]
    [InlineData(20, "Good evening")]
    [InlineData(2, "Good evening")]
    public void The_greeting_follows_the_time_of_day(int hour, string greeting) =>
        Assert.Equal(greeting, HomeSummary.Greeting(Today.ToDateTime(new TimeOnly(hour, 0))));

    [Fact]
    public void The_day_line_counts_today_and_overdue_and_adds_money_only_when_there_is_some()
    {
        StoredItem[] items = [Item(1, "Lab report", Today), Item(2, "Study group", Today), Item(3, "Library books", Today.AddDays(-1)), Item(4, "Done one", Today, done: true)];

        Assert.Equal("2 left today · 1 overdue · $57.37 safe to spend today", HomeSummary.DayLine(items, Now, 5737));
        Assert.Equal("Nothing left today · nothing overdue", HomeSummary.DayLine([], Now, null));
        Assert.Equal("Nothing left today · nothing overdue", HomeSummary.DayLine([], Now, 0));
    }

    [Fact]
    public void Up_next_is_overdue_then_today_by_time_then_the_week_and_at_most_four()
    {
        StoredItem[] items =
        [
            Item(1, "Next week", Today.AddDays(9)),
            Item(2, "Thursday exam", Today.AddDays(2), ItemKind.Exam),
            Item(3, "Lab report", Today, ItemKind.Deadline, hour: 23),
            Item(4, "Study group", Today, ItemKind.Event, hour: 14),
            Item(5, "Library books", Today.AddDays(-1)),
            Item(6, "No date", null),
            Item(7, "Groceries", Today, ItemKind.Shopping),
            Item(8, "Friday thing", Today.AddDays(3)),
        ];

        Assert.Equal(["Library books", "Study group", "Lab report", "Thursday exam"], HomeSummary.UpNext(items, Now).Select(item => item.Title));
    }

    [Fact]
    public void When_is_a_time_today_a_weekday_this_week_and_a_date_otherwise()
    {
        Assert.Equal("2:00 PM", HomeSummary.When(Item(1, "a", Today, hour: 14), Today));
        Assert.Equal("Today", HomeSummary.When(Item(1, "a", Today), Today));
        Assert.Equal("Tomorrow", HomeSummary.When(Item(1, "a", Today.AddDays(1)), Today));
        Assert.Equal("Thu", HomeSummary.When(Item(1, "a", Today.AddDays(2)), Today));
        Assert.Equal("Dec 14", HomeSummary.When(Item(1, "a", Today.AddDays(-1)), Today));
    }

    [Fact]
    public void A_wait_says_who_how_long_and_when_to_nudge()
    {
        var wait = new WaitingItem(1, "Advisor", "Prof. Made Up", "next term", Now.AddDays(-4), Today.AddDays(1));
        Assert.Equal(new HomeLine("Prof. Made Up about next term", "Nudge tomorrow", "4 days"), HomeSummary.Waiting(wait, Today));
        Assert.Equal("Prof. Made Up wrote back", HomeSummary.Waiting(wait with { RepliedAt = Now }, Today).Detail);
    }

    [Fact]
    public void Money_has_safe_to_spend_the_weekly_categories_and_payments_to_sort_out()
    {
        CategoryDetail[] categories =
        [
            new("Meals out", 20000, 5000, 6000, 3150, []),
            new("Rent", 90000, 90000, null, null, []),
            new("Fun", 5000, 6000, 2000, 2500, []),
        ];

        var lines = HomeSummary.Money(5737, null, categories, [("Made Up Friend", 2500)]);

        Assert.Equal(
        [
            new HomeLine("Safe to spend today", null, "$57.37"),
            new HomeLine("Meals out", null, "$28.50 left"),
            new HomeLine("Fun", null, "$5.00 over"),
            new HomeLine("1 payment to sort out", "$25.00 from Made Up Friend", null),
        ], lines);
        Assert.Empty(HomeSummary.Money(null, null, [], []));
        Assert.Empty(HomeSummary.Money(0, "Spent more than today's share", [], []));
    }

    [Fact]
    public void Shopping_and_the_latest_note_read_in_one_line_each()
    {
        Assert.Null(HomeSummary.Shopping([]));
        Assert.Equal(new HomeLine("Oat milk, Bananas, Coffee filters, ...", null, "4 left"), HomeSummary.Shopping(["Oat milk", "Bananas", "Coffee filters", "Eggs"]));
        Assert.Equal(new HomeLine("Camping trip", "Tent, stove, two sleeping bags", "Dec 8"), HomeSummary.Note("Camping trip", "# Camping trip\n\n- Tent, stove, two sleeping bags", new DateTime(2026, 12, 8, 9, 0, 0), Today));
    }

    [Fact]
    public void Tonight_says_bedtime_what_the_morning_is_for_and_when_to_wind_down()
    {
        var meeting = new ClassMeeting("CS 101", "ABC 100", [DayOfWeek.Wednesday], new TimeOnly(9, 0), new TimeOnly(10, 0));
        var plan = new BedtimePlan(Today.ToDateTime(new TimeOnly(23, 30)), Today.AddDays(1).ToDateTime(new TimeOnly(7, 30)), new ClassOccurrence(meeting, Today.AddDays(1).ToDateTime(new TimeOnly(9, 0))));

        Assert.Equal(new HomeLine("Bed by 11:30 PM", "Wind down from 10:45 PM", "CS 101 at 9:00 AM"), HomeSummary.Tonight(plan, Today.ToDateTime(new TimeOnly(22, 45))));
    }
}
