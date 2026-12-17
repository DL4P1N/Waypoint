using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>
/// On To do (docs/design/general-calendar-plan.md 2.5): the undo bar when a typed item follows its calendar event to a new
/// date, the quiet line when the calendars have nothing for a week, and a typed item standing in for an event sitting
/// under that event's calendar. Made-up events only.
/// </summary>
public sealed class CalendarFollowBarTests
{
    private static DateOnly Today => DateOnly.FromDateTime(DateTime.Now);

    private static TodayView MakeToday(UiTest ui)
    {
        var view = new TodayView { Corrections = new MemorySettings() };
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();
        return view;
    }

    private static string BarText(FrameworkElement view) => UiTest.Named<TextBlock>(UiTest.Named<UndoBar>(view, "Bar"), "Message").Text;

    private static void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));

    private static StoredItem Paper(UiTest ui) => ui.Database.GetOpenItems().Single(item => item.Title == "Paper 2");

    [Fact]
    public void A_typed_item_that_moved_with_its_calendar_gets_the_undo_bar_and_Undo_keeps_it_on_its_old_day() => Ui.Run(ui =>
    {
        ui.Database.CompleteCapture(ui.Database.AddCapture("paper 2"), [new SortedItem(ItemKind.Deadline, "Paper 2", Today.AddDays(1), null)]);
        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-paper-2", "Paper 2", "MADE 101", Today.AddDays(1), null)]);
        var view = MakeToday(ui);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<UndoBar>(view, "Bar").Visibility);

        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-paper-2", "Paper 2", "MADE 101", Today.AddDays(3), null)]);
        view.Refresh(null);
        ui.Pump();

        Assert.Equal(Today.AddDays(3), Paper(ui).DueDate);
        Assert.Equal($"Moved Paper 2 to {CalendarFollows.Day(Today.AddDays(3), Today)}, as Calendar says.", BarText(view));
        Click(UiTest.Named<Button>(UiTest.Named<UndoBar>(view, "Bar"), "UndoButton"));
        ui.Pump();
        Assert.Equal(Today.AddDays(1), Paper(ui).DueDate);

        // It stays there through later moves.
        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-paper-2", "Paper 2", "MADE 101", Today.AddDays(5), null)]);
        view.Refresh(null);
        ui.Pump();
        Assert.Equal(Today.AddDays(1), Paper(ui).DueDate);
    });

    [Fact]
    public void To_do_says_when_the_calendars_have_nothing_in_the_next_7_days_and_nothing_without_calendars() => Ui.Run(ui =>
    {
        var view = MakeToday(ui);
        var quiet = UiTest.Named<TextBlock>(view, "CalendarQuiet");
        Assert.Equal("Nothing from your calendars in the next 7 days.", quiet.Text);
        Assert.Equal(Visibility.Collapsed, quiet.Visibility);

        var id = ui.Database.AddCalendar("Made up school", "https://example.test/made-up.ics", EventType.Deadline, DateTime.Now);
        ui.Database.SaveCalendarRead(id, new CalendarFetchState(CheckedAt: DateTimeOffset.Now), DateTimeOffset.Now, found: 0);
        view.Refresh(null);
        ui.Pump();
        Assert.Equal(Visibility.Visible, quiet.Visibility);

        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-quiz", "Quiz 1", null, Today.AddDays(3), null)]);
        view.Refresh(null);
        ui.Pump();
        Assert.Equal(Visibility.Collapsed, quiet.Visibility);
    });

    [Fact]
    public void A_typed_item_standing_in_for_a_calendar_event_counts_under_that_calendar_and_course_not_Personal() => Ui.Run(ui =>
    {
        ui.Database.CompleteCapture(ui.Database.AddCapture("paper 2"), [new SortedItem(ItemKind.Deadline, "Paper 2", Today.AddDays(1), null)]);
        ui.Database.CompleteCapture(ui.Database.AddCapture("water plants"), [new SortedItem(ItemKind.Task, "water plants", Today.AddDays(2), null)]);
        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-paper-2", "Paper 2", "MADE 101", Today.AddDays(1), null)]);
        var view = MakeToday(ui);

        var entries = UiTest.Named<ListBox>(UiTest.Named<NestedColumn>(view, "Column"), "Entries").Items.Cast<ColumnEntry>();
        Assert.Equal(["All", "Calendar  ·  1", "MADE 101  ·  1", "Personal  ·  1"], entries.Where(entry => entry.Key != "waiting").Select(entry => entry.Label));
    });
}
