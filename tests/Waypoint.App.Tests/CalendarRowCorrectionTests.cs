using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>
/// "What is this?", Hide this series and Not the same on To do's rows (docs/design/general-calendar-plan.md 2.5 and 3.4), with
/// the undo bar's Undo and Also for N like it.
/// </summary>
public sealed class CalendarRowCorrectionTests
{
    private static DateOnly Today => DateOnly.FromDateTime(DateTime.Now);

    private static TodayView MakeToday(UiTest ui, MemorySettings? settings)
    {
        var view = new TodayView { Corrections = settings };
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();
        return view;
    }

    private static CheckBox RowFor(FrameworkElement view, string title)
    {
        view.UpdateLayout();
        return UiTest.Descendants<CheckBox>(view)
            .First(box => box.DataContext is { } row && row.GetType().Name == "ItemRow" && UiTest.Prop<string>(row, "Title") == title);
    }

    private static string BarText(FrameworkElement view) => UiTest.Named<TextBlock>(UiTest.Named<UndoBar>(view, "Bar"), "Message").Text;

    private static void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));

    [Fact]
    public void A_calendar_row_asks_What_is_this_and_the_pick_comes_with_Undo_and_Also_for_the_ones_like_it() => Ui.Run(ui =>
    {
        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-lecture", "Made up lecture", "MADE 220", Today.AddDays(1), null)]);
        var item = ui.Database.GetOpenItems().Single(stored => stored.Title == "Made up lecture");
        Assert.Equal(ItemSource.Calendar, item.Source);
        var settings = new MemorySettings { LikeIt = 2 };
        settings.Events[item.Id] = (1, "made-up-lecture", "Made up lecture");
        var view = MakeToday(ui, settings);

        var menu = ui.RightClick(RowFor(view, "Made up lecture"))!;
        Assert.Contains(CorrectionWords.WhatIsThis, UiTest.Labels(menu));
        var whatIsThis = menu.Items.OfType<MenuItem>().Single(entry => (string)entry.Header == CorrectionWords.WhatIsThis);
        Assert.Equal(["Class", "Exam", "Deadline", "Work shift", "Appointment", "Event", "Hide this series"], UiTest.Labels(whatIsThis));
        Assert.IsType<Separator>(whatIsThis.Items[6]);

        ui.Choose(menu, CorrectionWords.WhatIsThis, "Class");
        var picked = Assert.Single(settings.Corrections);
        Assert.Equal((EventType.Class, false), (picked.Type, picked.Hidden));
        Assert.Equal("Every 'Made up lecture' is a class now.", BarText(view));

        var bar = UiTest.Named<UndoBar>(view, "Bar");
        var also = UiTest.Named<Button>(bar, "SecondButton");
        Assert.Equal("Also for 2 like it", also.Content);
        Click(also);
        Assert.Equal(2, settings.Corrections.Count);
        Assert.Equal("2 more like it are classes now.", BarText(view));
        Click(UiTest.Named<Button>(bar, "UndoButton"));
        Assert.Equal([picked], settings.Corrections);

        // Hide this series, and its Undo.
        ui.Pump();
        menu = ui.RightClick(RowFor(view, "Made up lecture"))!;
        ui.Choose(menu, CorrectionWords.WhatIsThis, CorrectionWords.HideSeries);
        Assert.True(settings.Corrections[^1].Hidden);
        Assert.Equal("Hid every 'Made up lecture'.", BarText(view));
        Click(UiTest.Named<Button>(bar, "UndoButton"));
        Assert.Equal([picked], settings.Corrections);
    });

    [Fact]
    public void No_one_like_it_means_no_Also_and_a_typed_row_has_no_What_is_this() => Ui.Run(ui =>
    {
        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-club", "Made up club", null, Today.AddDays(1), null)]);
        var item = ui.Database.GetOpenItems().Single();
        ui.Database.CompleteCapture(ui.Database.AddCapture("water plants"), [new SortedItem(ItemKind.Task, "water plants", Today.AddDays(2), null)]);
        var settings = new MemorySettings();
        settings.Events[item.Id] = (1, "made-up-club", "Made up club");
        var view = MakeToday(ui, settings);

        Assert.DoesNotContain(CorrectionWords.WhatIsThis, UiTest.Labels(ui.RightClick(RowFor(view, "water plants"))!));
        var menu = ui.RightClick(RowFor(view, "Made up club"))!;
        ui.Choose(menu, CorrectionWords.WhatIsThis, "Event");

        Assert.Equal("Every 'Made up club' is an event now.", BarText(view));
        Assert.Equal(Visibility.Collapsed, UiTest.Named<Button>(UiTest.Named<UndoBar>(view, "Bar"), "SecondButton").Visibility);
    });

    [Fact]
    public void Remind_me_before_on_a_calendar_row_sets_one_reminder_for_the_series_with_Undo() => Ui.Run(ui =>
    {
        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-dentist", "Made up dentist", null, Today.AddDays(1), null)]);
        var item = ui.Database.GetOpenItems().Single();
        var settings = new MemorySettings();
        settings.Events[item.Id] = (1, "made-up-dentist", "Made up dentist");
        var view = MakeToday(ui, settings);

        var menu = ui.RightClick(RowFor(view, "Made up dentist"))!;
        var remind = menu.Items.OfType<MenuItem>().Single(entry => (string)entry.Header == CorrectionWords.RemindBefore);
        Assert.Equal(["15 minutes", "1 hour", "The evening before"], UiTest.Labels(remind));

        ui.Choose(menu, CorrectionWords.RemindBefore, "1 hour");
        Assert.Equal(60, settings.GetRemindBefore(item.Id));
        Assert.Equal("Waypoint reminds you 1 hour before every 'Made up dentist'.", BarText(view));
        Click(UiTest.Named<Button>(UiTest.Named<UndoBar>(view, "Bar"), "UndoButton"));
        Assert.Null(settings.GetRemindBefore(item.Id));

        ui.Pump();
        settings.RemindBefore[item.Id] = CorrectionWords.EveningBefore;
        menu = ui.RightClick(RowFor(view, "Made up dentist"))!;
        ui.Choose(menu, CorrectionWords.RemindBefore, CorrectionWords.StopReminding);
        Assert.Null(settings.GetRemindBefore(item.Id));
        Assert.Equal("No reminders for every 'Made up dentist' now.", BarText(view));
    });

    [Fact]
    public void Each_calendar_is_a_filter_with_its_course_groups_one_step_in_and_Personal_keeps_typed_items() => Ui.Run(ui =>
    {
        ui.Database.ReplaceCalendarEvents([
            new CalendarEvent("made-up-paper", "Paper 2", "MADE 101", Today.AddDays(1), null),
            new CalendarEvent("made-up-reading", "Reading 3", null, Today.AddDays(2), null),
        ]);
        ui.Database.CompleteCapture(ui.Database.AddCapture("water plants"), [new SortedItem(ItemKind.Task, "water plants", Today.AddDays(2), null)]);
        var view = MakeToday(ui, new MemorySettings());
        var column = UiTest.Named<NestedColumn>(view, "Column");
        var calendar = Assert.Single(ui.Database.GetCalendarFilters());

        var entries = UiTest.Named<ListBox>(column, "Entries").Items.Cast<ColumnEntry>().ToList();
        Assert.Equal(["All", "Calendar  ·  2", "MADE 101  ·  1", "Personal  ·  1"], entries.Where(entry => entry.Key != "waiting").Select(entry => entry.Label));
        var school = entries.Single(entry => entry.Key == $"c{calendar.Id}");
        var group = entries.Single(entry => entry.Label.StartsWith("MADE 101", StringComparison.Ordinal));
        Assert.Equal((0, 1), (school.Depth, group.Depth));
        Assert.False(school.CanRename);
        Assert.True(school.RuleAbove);

        column.Select($"c{calendar.Id}");
        view.Refresh(null);
        ui.Pump();
        view.UpdateLayout();
        Assert.NotNull(RowFor(view, "Paper 2"));
        Assert.NotNull(RowFor(view, "Reading 3"));
        Assert.DoesNotContain(UiTest.Descendants<CheckBox>(view), box => box.DataContext is { } row && row.GetType().Name == "ItemRow" && UiTest.Prop<string>(row, "Title") == "water plants");
    });

    [Fact]
    public void A_typed_item_shown_with_its_calendar_event_can_be_split_with_Not_the_same() => Ui.Run(ui =>
    {
        var due = Today.AddDays(1);
        ui.Database.CompleteCapture(ui.Database.AddCapture("paper 2"), [new SortedItem(ItemKind.Deadline, "Paper 2", due, null)]);
        ui.Database.ReplaceCalendarEvents([new CalendarEvent("made-up-paper-2", "Paper 2", "MADE 101", due, null)]);
        var typed = Assert.Single(ui.Database.GetOpenItems());
        Assert.Equal(ItemSource.Capture, typed.Source);
        Assert.True(ui.Database.GetCalendarMatches().ContainsKey(typed.Id));
        var view = MakeToday(ui, new MemorySettings());

        var menu = ui.RightClick(RowFor(view, "Paper 2"))!;
        Assert.DoesNotContain(CorrectionWords.WhatIsThis, UiTest.Labels(menu));
        ui.Choose(menu, CorrectionWords.NotTheSame);

        Assert.Equal("Paper 2 and the calendar event show on their own now.", BarText(view));
        Assert.Empty(ui.Database.GetCalendarMatches());
        Assert.Equal(2, ui.Database.GetOpenItems().Count(stored => stored.Title == "Paper 2"));
    });
}
