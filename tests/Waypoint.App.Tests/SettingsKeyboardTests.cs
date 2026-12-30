using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using Waypoint.App;
using Waypoint.Core.Background;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.App.Tests;

/// <summary>Settings used from the keyboard and with a screen reader: focus stays where it was, and what's said is read out.</summary>
public sealed class SettingsKeyboardTests
{
    private static SettingsView Open(UiTest ui, ISettingsData settings, string section, bool refreshes = false)
    {
        var view = new SettingsView();
        // In the app every change draws the whole window again, this page included.
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [new ConnectionStatus("Email", "Not set up.")], () =>
        {
            if (refreshes)
            {
                view.Refresh();
            }
        });
        ui.Host(view);
        view.Load();
        view.ShowSection(section);
        ui.Pump();
        return view;
    }

    private static MemorySettings WithHours()
    {
        var settings = new MemorySettings();
        settings.Weekly.Add(new(DayOfWeek.Monday, new(9, 0), new(17, 0)));
        settings.Weekly.Add(new(DayOfWeek.Tuesday, new(10, 0), new(15, 0)));
        settings.Weekly.Add(new(DayOfWeek.Friday, new(9, 0), new(12, 0)));
        return settings;
    }

    private static T Called<T>(DependencyObject view, string name) where T : FrameworkElement =>
        UiTest.Descendants<T>(view).Single(found => found.IsVisible && AutomationProperties.GetName(found) == name);

    private static void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));

    private static string? Focused() => Keyboard.FocusedElement is DependencyObject on and not Window ? AutomationProperties.GetName(on) : null;

    [Fact]
    public void A_refresh_leaves_the_keyboard_on_the_row_button_it_was_on() => Ui.Run(ui =>
    {
        var settings = WithHours();
        var view = Open(ui, settings, "work");
        var remove = Called<Button>(view, "Remove Tuesday");
        ui.Focus(remove);

        view.Refresh();
        ui.Pump();
        Assert.Same(remove, Keyboard.FocusedElement);

        // Hours that changed are drawn again, with the keyboard on the same row's button.
        settings.Weekly.Insert(0, new(DayOfWeek.Sunday, new(9, 0), new(10, 0)));
        view.Refresh();
        ui.Pump();
        Assert.Equal("Remove Tuesday", Focused());
        Assert.NotSame(remove, Keyboard.FocusedElement);
    });

    [Fact]
    public void Disconnect_shows_beside_email_only_while_it_is_signed_in_and_says_what_it_did() => Ui.Run(ui =>
    {
        var settings = new MemorySettings { EmailConnected = true };
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () =>
        [
            new ConnectionStatus("Calendars", "Not set up."),
            new ConnectionStatus("Email", settings.EmailConnected ? "Connected." : "Not signed in yet.", settings.EmailConnected),
        ], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("connections");
        ui.Pump();

        var disconnect = UiTest.Descendants<Button>(view).Single(button => button.IsVisible && Equals(button.Content, "Disconnect"));
        Assert.Equal("Disconnect Email", AutomationProperties.GetName(disconnect));
        ui.Focus(disconnect);
        Click(disconnect);
        ui.Pump();

        Assert.False(settings.EmailConnected);
        Assert.Equal("Email disconnected.", UiTest.Named<TextBlock>(view, "EmailNote").Text);
        Assert.DoesNotContain(UiTest.Descendants<Button>(view), button => button.IsVisible && Equals(button.Content, "Disconnect"));
        Assert.Equal("Email app ID", Focused());
    });

    [Fact]
    public void Removing_a_row_moves_the_keyboard_to_the_next_one_and_after_the_last_to_Undo() => Ui.Run(ui =>
    {
        var view = Open(ui, WithHours(), "work", refreshes: true);
        ui.Focus(Called<Button>(view, "Remove Monday"));
        Click(Called<Button>(view, "Remove Monday"));
        ui.Pump();
        Assert.Equal("Remove Tuesday", Focused());

        ui.Focus(Called<Button>(view, "Remove Friday"));
        Click(Called<Button>(view, "Remove Friday"));
        ui.Pump();
        Assert.Equal("Remove Tuesday", Focused());

        Click(Called<Button>(view, "Remove Tuesday"));
        ui.Pump();
        Assert.Same(UiTest.Named<Button>(UiTest.Named<UndoBar>(view, "WorkBar"), "UndoButton"), Keyboard.FocusedElement);
    });

    [Fact]
    public void A_deleted_schedule_entry_and_a_removed_calendar_leave_the_keyboard_on_Undo() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        settings.Entries.Add(new ClassMeeting("Swim practice", "", [DayOfWeek.Monday], new(17, 0), new(18, 0)) { Id = 1 });
        _ = settings.AddCalendarLinkAsync("https://example.test/made-up.ics");
        var view = Open(ui, settings, "classes", refreshes: true);

        ui.Focus(Called<Button>(view, "Delete Swim practice"));
        Click(Called<Button>(view, "Delete Swim practice"));
        ui.Pump();
        Assert.Same(UiTest.Named<Button>(UiTest.Named<UndoBar>(view, "ScheduleBar"), "UndoButton"), Keyboard.FocusedElement);

        ui.Focus(Called<Button>(view, "Remove Calendar"));
        Click(Called<Button>(view, "Remove Calendar"));
        ui.Pump();
        Assert.Same(UiTest.Named<Button>(UiTest.Named<UndoBar>(view, "CalendarBar"), "UndoButton"), Keyboard.FocusedElement);
    });

    [Fact]
    public void A_calendars_options_keep_the_keyboard_as_they_open_save_and_close() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        _ = settings.AddCalendarLinkAsync("https://example.test/made-up.ics");
        var view = Open(ui, settings, "classes", refreshes: true);

        ui.Focus(Called<Button>(view, "Options for Calendar"));
        Click(Called<Button>(view, "Options for Calendar"));
        ui.Pump();
        Assert.Equal("Options for Calendar", Focused());

        ui.Focus(Called<Button>(view, "Save options for Calendar"));
        Click(Called<Button>(view, "Save options for Calendar"));
        ui.Pump();
        Assert.Equal("Save options for Calendar", Focused());

        ui.Focus(Called<Button>(view, "Close options for Calendar"));
        Click(Called<Button>(view, "Close options for Calendar"));
        ui.Pump();
        Assert.Equal("Options for Calendar", Focused());

        // Rename's box goes away too, back to the button it came from.
        Click(Called<Button>(view, "Rename Calendar"));
        ui.Focus(Called<Button>(view, "Stop renaming"));
        Click(Called<Button>(view, "Stop renaming"));
        ui.Pump();
        Assert.Equal("Rename Calendar", Focused());
    });

    [Fact]
    public void A_calendars_unsaved_options_stay_when_the_calendars_are_drawn_again() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        settings.Calendars.Add((1, "Family", "https://example.test/family.ics", false, 1));
        settings.Calendars.Add((2, "Club", "https://example.test/club.ics", false, 1));
        var view = Open(ui, settings, "classes");
        Click(Called<Button>(view, "Options for Family"));
        ui.Pump();
        Called<ListBox>(view, "Usually, Family").SelectedItem = "Class";
        Called<TextBox>(view, "Minutes to get there, Family").Text = "20";
        Called<CheckBox>(view, "Reminders from this calendar, Family").IsChecked = false;
        var typing = Called<TextBox>(view, "Minutes to get there, Family");
        ui.Focus(typing);
        typing.Select(1, 1);

        Click(Called<Button>(view, "Refresh Club now"));
        ui.Pump();
        Check();
        Assert.Equal("Minutes to get there, Family", Focused());
        Assert.Equal((1, 1), (Called<TextBox>(view, "Minutes to get there, Family").SelectionStart, Called<TextBox>(view, "Minutes to get there, Family").SelectionLength));

        // Another page and back.
        view.Load();
        ui.Pump();
        Check();

        // Closed, they start from what's saved the next time.
        Click(Called<Button>(view, "Close options for Family"));
        ui.Pump();
        Click(Called<Button>(view, "Options for Family"));
        ui.Pump();
        Assert.Equal("Mixed", Called<ListBox>(view, "Usually, Family").SelectedItem);
        Assert.Equal("", Called<TextBox>(view, "Minutes to get there, Family").Text);

        void Check()
        {
            Assert.Equal("Class", Called<ListBox>(view, "Usually, Family").SelectedItem);
            Assert.Equal("20", Called<TextBox>(view, "Minutes to get there, Family").Text);
            Assert.False(Called<CheckBox>(view, "Reminders from this calendar, Family").IsChecked);
        }
    });

    [Fact]
    public void A_background_or_accent_picked_with_the_arrow_keys_keeps_the_keyboard_for_the_next_step() => Ui.Run(ui =>
    {
        var view = Open(ui, new EmptySettings(), "look", refreshes: true);
        foreach (var name in new[] { "Backgrounds", "Swatches" })
        {
            var list = UiTest.Named<ListBox>(view, name);
            list.SelectedIndex = 0;
            ui.Pump();
            ui.Focus((ListBoxItem)list.ItemContainerGenerator.ContainerFromIndex(0));
            for (var step = 1; step <= 2; step++)
            {
                ui.Press((UIElement)Keyboard.FocusedElement!, Key.Right);
                Assert.Equal(step, list.SelectedIndex);
                Assert.Same(list.ItemContainerGenerator.ContainerFromIndex(step), Keyboard.FocusedElement);
            }
        }

        // The accents are still each shown as they look on the picked background.
        var theme = ui.Database.GetTheme();
        Assert.Equal(Themes.Backgrounds[2].Label, theme.Page.Label);
        var shown = UiTest.Descendants<Border>(UiTest.Named<ListBox>(view, "Swatches")).Where(border => border.Width == 18).Select(border => border.Background.ToString());
        Assert.Equal(Themes.On(theme.Page).Select(accent => new SolidColorBrush((Color)ColorConverter.ConvertFromString(accent.Accent)).ToString()), shown);
    });

    [Fact]
    public void A_problem_under_a_field_is_read_out_and_takes_the_place_of_an_old_Saved() => Ui.Run(ui =>
    {
        var view = Open(ui, new MemorySettings
        {
            CommuteReply = minutes => int.TryParse(minutes, out _) ? new("Commute saved.") : new("How many minutes is your commute?", true),
            RateReply = dollars => dollars is null ? new("How much an hour?", true) : new("Pay saved."),
        }, "work");
        UiTest.Named<TextBox>(view, "Commute").Text = "20";
        UiTest.Call(view, "OnCommuteSaved", view, new RoutedEventArgs());
        var status = UiTest.Named<TextBlock>(view, "WorkStatus");
        Assert.Equal((Visibility.Visible, "Commute saved."), (status.Visibility, status.Text));

        UiTest.Named<TextBox>(view, "Commute").Text = "15 min";
        UiTest.Call(view, "OnCommuteSaved", view, new RoutedEventArgs());
        var hint = UiTest.Named<TextBlock>(view, "CommuteHint");
        Assert.Equal((Visibility.Visible, "Try a number of minutes, like 15."), (hint.Visibility, hint.Text));
        Assert.Equal(AutomationLiveSetting.Polite, AutomationProperties.GetLiveSetting(hint));
        Assert.Equal(Visibility.Collapsed, status.Visibility);

        UiTest.Named<TextBox>(view, "HourlyRate").Text = "abc";
        UiTest.Call(view, "OnHourlyRateSaved", view, new RoutedEventArgs());
        var rate = UiTest.Named<TextBlock>(view, "HourlyRateHint");
        Assert.Equal(Visibility.Visible, rate.Visibility);
        Assert.Equal(AutomationLiveSetting.Polite, AutomationProperties.GetLiveSetting(rate));
        // The commute isn't saved yet either, so its example stays.
        Assert.Equal(Visibility.Visible, hint.Visibility);

        // What was typed and not saved is said as the page opens.
        view.Load();
        Assert.Equal(SettingsView.NotSavedYet, status.Text);
        Assert.Equal(AutomationLiveSetting.Polite, AutomationProperties.GetLiveSetting(status));
    });

    [Fact]
    public void Add_calendar_has_the_keyboard_again_once_the_calendar_is_read() => Ui.Run(ui =>
    {
        var answers = new TaskCompletionSource();
        var settings = new MemorySettings { CalendarAnswers = answers.Task };
        var view = Open(ui, settings, "classes", refreshes: true);
        UiTest.Named<TextBox>(view, "CalendarLink").Text = "https://example.test/made-up.ics";
        var add = UiTest.Named<Button>(view, "CalendarAdd");
        ui.Focus(add);

        Click(add);
        ui.Pump();
        Assert.False(add.IsEnabled);
        answers.SetResult();
        ui.Pump();

        Assert.True(add.IsEnabled);
        Assert.Same(add, Keyboard.FocusedElement);
    });

    [Fact]
    public void A_button_that_was_busy_never_takes_the_keyboard_from_where_it_went_meanwhile() => Ui.Run(ui =>
    {
        var answers = new TaskCompletionSource();
        var view = Open(ui, new MemorySettings { CalendarAnswers = answers.Task }, "classes", refreshes: true);
        var link = UiTest.Named<TextBox>(view, "CalendarLink");
        link.Text = "https://example.test/made-up.ics";
        var add = UiTest.Named<Button>(view, "CalendarAdd");
        ui.Focus(add);
        Click(add);
        ui.Pump();
        ui.Focus(link);

        answers.SetResult();
        ui.Pump();

        Assert.True(add.IsEnabled);
        Assert.Same(link, Keyboard.FocusedElement);

        // Pressed with the mouse from somewhere else, it doesn't take the keyboard either.
        link.Text = "https://example.test/another.ics";
        Click(add);
        ui.Pump();
        Assert.Same(link, Keyboard.FocusedElement);
    });

    [Fact]
    public void Clearing_an_entrys_days_moves_the_keyboard_to_the_first_day() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        settings.Entries.Add(new ClassMeeting("Swim practice", "", [DayOfWeek.Monday], new(17, 0), new(18, 0)) { Id = 1, StartsOn = new(2026, 11, 2), EndsOn = new(2026, 12, 14) });
        var view = Open(ui, settings, "classes");
        Click(Called<Button>(view, "Change Swim practice"));
        ui.Pump();
        var clear = UiTest.Named<Button>(view, "EntryClearDays");
        ui.Focus(clear);

        Click(clear);
        ui.Pump();

        Assert.False(clear.IsVisible);
        Assert.Same(UiTest.Named<Button>(view, "EntryFirstButton"), Keyboard.FocusedElement);
    });
}
