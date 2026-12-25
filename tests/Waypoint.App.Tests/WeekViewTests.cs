using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.App.Tests;

public sealed class WeekViewTests
{
    private static void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));

    [Fact]
    public void The_no_date_line_opens_the_list_where_those_items_are() => Ui.Run(ui =>
    {
        ui.Database.CompleteCapture(ui.Database.AddCapture("laundry"), [new SortedItem(ItemKind.Task, "laundry", null, null)]);
        var view = new TodayView();
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();

        Click(UiTest.Named<Button>(view, "ViewToggle"));
        var week = UiTest.Named<WeekView>(view, "WeekPage");
        var line = UiTest.Named<Button>(week, "UndatedLine");
        Assert.Equal(Visibility.Visible, week.Visibility);
        Assert.Equal(Visibility.Visible, line.Visibility);
        Assert.Equal("1 item with no date is in the list.", UiTest.Named<TextBlock>(week, "Undated").Text);

        Click(line);
        ui.Pump();

        Assert.Equal(Visibility.Collapsed, week.Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<ScrollViewer>(view, "ItemsScroll").Visibility);
        Assert.Contains(UiTest.Descendants<TextBlock>(view), text => text.Text == "laundry" && text.IsVisible);
    });

    [Fact]
    public void Blocks_are_reached_from_the_keyboard_read_out_by_name_and_open_their_menu_on_Enter() => Ui.Run(ui =>
    {
        var today = DateOnly.FromDateTime(DateTime.Now);
        ui.Database.CompleteCapture(ui.Database.AddCapture("paper"), [new SortedItem(ItemKind.Deadline, "Paper two", today, null, new TimeOnly(23, 59))]);
        var view = new TodayView();
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();
        Click(UiTest.Named<Button>(view, "ViewToggle"));
        ui.Pump();
        var week = UiTest.Named<WeekView>(view, "WeekPage");

        var block = UiTest.Descendants<Border>(week).Single(border => System.Windows.Automation.AutomationProperties.GetName(border).StartsWith("Paper two", StringComparison.Ordinal));
        Assert.True(block.Focusable);
        Assert.Equal("Paper two, 11:59 PM", System.Windows.Automation.AutomationProperties.GetName(block));
        Assert.Same(Application.Current.Resources["FocusRing"], block.FocusVisualStyle);

        ui.Focus(block);
        var before = ui.Menus.Count;

        // Left showing as held from earlier in the run, a modifier would make a plain Enter read as Shift+Enter.
        UiTest.SetModifiersShownHeld(true);
        Assert.True(ui.Press(block, System.Windows.Input.Key.Enter));
        Assert.Equal(before + 1, ui.Menus.Count);
        Assert.NotNull(ui.RightClick(block));

        var labels = UiTest.Descendants<Button>(week).Select(button => button.Content as string).ToList();
        Assert.Contains("Previous week", labels);
        Assert.Contains("Next week", labels);
        Assert.DoesNotContain("Back", labels);
    });

    [Fact]
    public void The_week_starts_on_Sunday() => Ui.Run(ui =>
    {
        var week = new WeekView();
        Assert.Equal(DayOfWeek.Sunday, week.Start.DayOfWeek);
        Assert.True(week.Start <= DateOnly.FromDateTime(DateTime.Now) && DateOnly.FromDateTime(DateTime.Now) < week.Start.AddDays(7));
    });

    [Fact]
    public void A_free_block_drops_the_word_when_its_column_is_narrow() => Ui.Run(ui =>
    {
        var typeface = new System.Windows.Media.Typeface("Segoe UI");
        var length = TimeSpan.FromMinutes(100);

        Assert.Equal("Free 1h 40m", WeekView.FreeLabel(length, 200, typeface, 11, 1));
        Assert.Equal("1h 40m", WeekView.FreeLabel(length, 50, typeface, 11, 1));
    });

    [Fact]
    public void A_dated_item_on_top_shows_its_time_under_the_title_and_the_window_hears_of_the_switch() => Ui.Run(ui =>
    {
        var today = DateOnly.FromDateTime(DateTime.Now);
        ui.Database.CompleteCapture(ui.Database.AddCapture("paper"), [new SortedItem(ItemKind.Deadline, "Paper two", today, null, new TimeOnly(23, 59))]);
        var view = new TodayView();
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        var switches = 0;
        view.WeekShownChanged += () => switches++;
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();

        Click(UiTest.Named<Button>(view, "ViewToggle"));
        ui.Pump();

        Assert.True(view.WeekShown);
        Assert.Equal(1, switches);
        var week = UiTest.Named<WeekView>(view, "WeekPage");
        Assert.Contains(UiTest.Descendants<TextBlock>(week), text => text.Text == "Paper two");
        Assert.Contains(UiTest.Descendants<TextBlock>(week), text => text.Text == "11:59 PM");
    });

    [Fact]
    public void All_seven_days_fit_in_the_to_do_page_of_the_smallest_window() => Ui.Run(ui =>
    {
        // At the window's smallest width, 1040, To do beside the side menu and Ask is 650 wide, and the week gets about 440.
        var view = new TodayView { Width = 650 };
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();

        Click(UiTest.Named<Button>(view, "ViewToggle"));
        ui.Pump();

        var week = UiTest.Named<WeekView>(view, "WeekPage");
        var header = UiTest.Named<Grid>(week, "Header");
        var right = header.TranslatePoint(new Point(header.ColumnDefinitions.Sum(column => column.ActualWidth), 0), week).X;
        Assert.Equal(8, header.ColumnDefinitions.Count);
        Assert.True(right <= week.ActualWidth, $"The last day ends at {right:0}, past the page's {week.ActualWidth:0}");
    });

    [Fact]
    public void Two_things_at_the_same_time_are_side_by_side_and_readable_in_the_smallest_window() => Ui.Run(ui =>
    {
        // A dentist's appointment during a class, on the Wednesday of this week, in To do at its narrowest (650, the week about 440).
        var wednesday = WeekLayout.StartOf(DateOnly.FromDateTime(DateTime.Now)).AddDays(3);
        ui.Database.CompleteCapture(ui.Database.AddCapture("dentist"), [new SortedItem(ItemKind.Event, "Dentist", wednesday, null, new TimeOnly(9, 30))]);
        var view = new TodayView { Width = 650 };
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        view.Classes = new ClassSchedule(wednesday.AddDays(-30), wednesday.AddDays(30),
            [new ClassMeeting("CS 220", "ABC 100", [DayOfWeek.Wednesday], new TimeOnly(9, 0), new TimeOnly(10, 15), 0)], []);
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();
        Click(UiTest.Named<Button>(view, "ViewToggle"));
        ui.Pump();
        var week = UiTest.Named<WeekView>(view, "WeekPage");

        Border Block(string name) => UiTest.Descendants<Border>(week).Single(border => System.Windows.Automation.AutomationProperties.GetName(border).StartsWith(name, StringComparison.Ordinal));
        var lecture = Block("CS 220");
        var dentist = Block("Dentist");

        // Side by side: the same day, one beside the other, neither over the other.
        var left = lecture.TranslatePoint(new Point(0, 0), week).X;
        var right = dentist.TranslatePoint(new Point(0, 0), week).X;
        Assert.True(left + lecture.ActualWidth <= right + 0.5, $"The class ends at {left + lecture.ActualWidth:0.#} and the appointment starts at {right:0.#}");

        // Readable: each has room for its name. "CS 220" is one line and "Dentist" may break in two, and neither is cut short.
        foreach (var block in new[] { lecture, dentist })
        {
            var title = UiTest.Descendants<TextBlock>(block).First();
            var room = block.ActualWidth - block.Padding.Left - block.Padding.Right - block.BorderThickness.Left;
            Assert.True(room >= 22, $"{title.Text} has {room:0.#} to be read in");
            Assert.Equal(TextWrapping.Wrap, title.TextWrapping);
            Assert.True(title.ActualHeight <= block.ActualHeight, $"{title.Text} is {title.ActualHeight:0.#} tall in a block of {block.ActualHeight:0.#}");
            Assert.Single(UiTest.Descendants<TextBlock>(block), text => text.IsVisible);
        }

        // The day took its room from the others, which keep their least width, and all seven still fit.
        var header = UiTest.Named<Grid>(week, "Header");
        var hours = UiTest.Named<Grid>(week, "Hours");
        var widths = hours.ColumnDefinitions.Skip(1).Select(column => column.ActualWidth).ToList();
        Assert.True(widths[3] >= widths[2] + 15, $"Wednesday is {widths[3]:0.#} wide beside a Tuesday of {widths[2]:0.#}");
        Assert.All(widths, width => Assert.True(width >= 43.5, $"A day is {width:0.#} wide"));
        Assert.Equal(widths.Select(width => Math.Round(width)), header.ColumnDefinitions.Skip(1).Select(column => Math.Round(column.ActualWidth)));
        var end = header.TranslatePoint(new Point(header.ColumnDefinitions.Sum(column => column.ActualWidth), 0), week).X;
        Assert.True(end <= week.ActualWidth, $"The last day ends at {end:0}, past the page's {week.ActualWidth:0}");
    });

    [Fact]
    public void The_week_moves_on_with_the_clock_unless_another_week_was_picked() => Ui.Run(ui =>
    {
        var now = new DateTime(2026, 12, 19, 23, 0, 0);
        var week = new WeekView { Now = () => now };
        Assert.Equal(new DateOnly(2026, 12, 13), week.Start);

        // Left open overnight into Sunday, it's on the new week.
        now = new DateTime(2026, 12, 20, 8, 0, 0);
        Assert.Equal(new DateOnly(2026, 12, 20), week.Start);

        // A week picked by hand stays put.
        UiTest.Call(week, "OnBackClicked", week, new RoutedEventArgs());
        Assert.Equal(new DateOnly(2026, 12, 13), week.Start);
        now = new DateTime(2026, 12, 28, 8, 0, 0);
        Assert.Equal(new DateOnly(2026, 12, 13), week.Start);

        // Back on this week, it follows the clock again.
        Click(UiTest.Named<Button>(week, "ThisWeekButton"));
        Assert.Equal(new DateOnly(2026, 12, 27), week.Start);
        now = new DateTime(2027, 1, 3, 8, 0, 0);
        Assert.Equal(new DateOnly(2027, 1, 3), week.Start);
    });

    [Fact]
    public void An_event_of_several_days_is_on_each_of_them_across_the_weeks() => Ui.Run(ui =>
    {
        var sunday = WeekLayout.StartOf(DateOnly.FromDateTime(DateTime.Now));
        var id = ui.Database.AddCalendar("Made up family", "", EventType.Event, DateTime.Now);

        // Friday through Monday: two days in this week, two in the next.
        var trip = new CalendarOccurrence("trip", "", "Made up trip", "Made up trip", null, true, sunday.AddDays(5), null, sunday.AddDays(9), null, null, null, false, null);
        ui.Database.ReplaceCalendarEvents(id, [new TypedOccurrence(trip, EventType.Event, EventType.Event, 100, TypeSource.User)], CalendarWindow.For(DateTimeOffset.Now, TimeZoneInfo.Local));
        var view = new TodayView();
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        Click(UiTest.Named<Button>(view, "ViewToggle"));
        ui.Pump();
        var week = UiTest.Named<WeekView>(view, "WeekPage");
        List<int> Columns() => UiTest.Descendants<Border>(week)
            .Where(border => System.Windows.Automation.AutomationProperties.GetName(border).StartsWith("Made up trip", StringComparison.Ordinal))
            .Select(border => Grid.GetColumn((UIElement)border.Parent)).ToList();

        Assert.Equal([6, 7], Columns());

        Click(UiTest.Descendants<Button>(week).Single(button => button.Content as string == "Next week"));
        ui.Pump();
        Assert.Equal([1, 2], Columns());
    });

    [Fact]
    public void A_calendar_event_checked_off_stays_crossed_out() => Ui.Run(ui =>
    {
        var today = DateOnly.FromDateTime(DateTime.Now);
        var id = ui.Database.AddCalendar("Made up family", "", EventType.Event, DateTime.Now);
        var noon = new DateTimeOffset(today.ToDateTime(new TimeOnly(12, 0)));
        TypedOccurrence Event(string uid, string title, bool allDay) => new(
            new CalendarOccurrence(uid, "", title, title, null, allDay, today, allDay ? null : noon, null, allDay ? null : noon.AddHours(1), null, null, false, null),
            EventType.Event, EventType.Event, 100, TypeSource.User);
        ui.Database.ReplaceCalendarEvents(id, [Event("lunch", "Made up lunch", false), Event("fair", "Made up fair", true)], CalendarWindow.For(DateTimeOffset.Now, TimeZoneInfo.Local));
        var view = new TodayView();
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        Click(UiTest.Named<Button>(view, "ViewToggle"));
        ui.Pump();
        var week = UiTest.Named<WeekView>(view, "WeekPage");
        bool IsCrossedOut(string title) => UiTest.Descendants<TextBlock>(week).Single(text => text.Text.EndsWith(title, StringComparison.Ordinal)).TextDecorations is { Count: > 0 };
        Assert.False(IsCrossedOut("Made up lunch"));
        Assert.False(IsCrossedOut("Made up fair"));

        foreach (var item in ui.Database.GetCalendarWeek(today, today))
        {
            ui.Database.SetDone(item, true);
        }

        view.Refresh(null);
        ui.Pump();
        Assert.True(IsCrossedOut("Made up lunch"));
        Assert.True(IsCrossedOut("Made up fair"));
    });
}
