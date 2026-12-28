using System.Globalization;
using System.Net;
using System.Net.Http;
using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Background;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.App.Tests;

public sealed class SettingsViewTests
{
    [Fact]
    public void Connections_always_list_Discord_first_with_a_short_line()
    {
        var rows = SettingsView.ConnectionRows(
        [
            new ConnectionStatus("Discord", "Not set up. Fill it in below."),
            new ConnectionStatus("Calendars", "Not set up. Add a link under Settings, Schedule."),
        ]);

        Assert.Equal(["Discord", "Calendars"], rows.Select(row => row.Name));
        Assert.Equal("Not set up. Details are under Discord.", rows[0].State);
    }

    [Fact]
    public void Discord_shows_even_when_nothing_reports_on_it()
    {
        var rows = SettingsView.ConnectionRows([new ConnectionStatus("Email", "Not set up.")]);

        Assert.Equal("Discord", rows[0].Name);
        Assert.StartsWith("Not set up.", rows[0].State);
    }

    private static SettingsView Open(UiTest ui, Action? changed = null)
    {
        var view = new SettingsView();
        view.Connect(new EmptySettings(), ui.Database, null, new BedtimeSettings(), () => [], changed ?? (() => { }));
        ui.Host(view);
        view.Load();
        ui.Pump();
        return view;
    }

    [Fact]
    public void Look_has_no_see_through_setting_since_windows_are_always_solid() => Ui.Run(ui =>
    {
        var view = Open(ui);

        Assert.Null(view.FindName("LessSeeThroughOn"));
        Assert.NotNull(view.FindName("CardSoundOn"));
    });

    [Fact]
    public void The_card_sound_is_on_until_turned_off_and_kept_on_this_pc() => Ui.Run(ui =>
    {
        var view = Open(ui);
        var box = UiTest.Named<CheckBox>(view, "CardSoundOn");
        Assert.True(box.IsChecked);

        box.IsChecked = false;

        Assert.False(CornerCards.SoundOn(ui.Database.GetPreference(CornerCards.SoundPreference)));
        view.Load();
        Assert.False(UiTest.Named<CheckBox>(view, "CardSoundOn").IsChecked);
    });

    [Fact]
    public void Work_hour_hints_fit_their_boxes_in_the_smallest_window() => Ui.Run(ui =>
    {
        var view = Open(ui);
        // At the window's smallest width, 1040, Settings beside the side menu and Ask is 650 wide.
        view.Width = 650;
        foreach (var (section, name) in new[]
        {
            ("work", "WeeklyStart"), ("work", "WeeklyEnd"), ("work", "ShiftStart"), ("work", "ShiftEnd"),
            ("classes", "EntryName"), ("classes", "EntryStart"), ("classes", "EntryEnd"), ("classes", "EntryPlace"), ("classes", "EntryTravel"),
        })
        {
            view.ShowSection(section);
            ui.Pump();
            var box = UiTest.Named<TextBox>(view, name);
            var hint = new System.Windows.Media.FormattedText(
                (string)box.Tag,
                System.Globalization.CultureInfo.CurrentCulture,
                FlowDirection.LeftToRight,
                new System.Windows.Media.Typeface(box.FontFamily, box.FontStyle, box.FontWeight, box.FontStretch),
                box.FontSize,
                System.Windows.Media.Brushes.Black,
                1);
            var room = box.ActualWidth - box.Padding.Left - box.Padding.Right - box.BorderThickness.Left - box.BorderThickness.Right;
            Assert.True(hint.Width <= room, $"{name}'s hint \"{box.Tag}\" needs {hint.Width:0} but has {room:0}");
        }
    });

    [Fact]
    public void Settings_open_on_Look_and_show_one_section_at_a_time() => Ui.Run(ui =>
    {
        var view = Open(ui);

        Assert.Equal("look", view.SectionShown);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "LookSection").Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "WorkSection").Visibility);
        Assert.Equal(["Look", "Work", "Schedule", "Bedtime", "Notes and recording", "AI", "Discord", "Connections", "Sync", "Budget", "Feedback"], SettingsView.Sections.Select(section => section.Label));

        view.ShowSection("bedtime");

        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "LookSection").Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "BedtimeSection").Visibility);
        Assert.Equal("bedtime", ui.Database.GetPreference("settings_section"));
    });

    [Fact]
    public void The_open_section_is_remembered() => Ui.Run(ui =>
    {
        var first = Open(ui);
        first.ShowSection("discord");
        Window.GetWindow(first).Close();

        var again = Open(ui);

        Assert.Equal("discord", again.SectionShown);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(again, "DiscordSection").Visibility);
    });

    [Theory]
    [InlineData("theme", "look")]
    [InlineData("see-through", "look")]
    [InlineData("commute", "work")]
    [InlineData("class schedule", "classes")]
    [InlineData("term", "classes")]
    [InlineData("wind-down step", "bedtime")]
    [InlineData("notes folder", "notes")]
    [InlineData("token", "discord")]
    [InlineData("calendar", "classes")]
    public void Search_finds_the_section_a_setting_is_in(string search, string section) =>
        Assert.Equal(section, SettingsView.Find(search)?.Key);

    [Fact]
    public void Searching_opens_the_section_and_says_when_nothing_fits() => Ui.Run(ui =>
    {
        var view = Open(ui);
        var column = UiTest.Named<NestedColumn>(view, "Column");
        var search = UiTest.Named<TextBox>(column, "SearchBox");

        search.Text = "commute";
        Assert.Equal("work", view.SectionShown);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "WorkSection").Visibility);

        search.Text = "zebra";
        Assert.Equal("No setting matches that.", UiTest.Named<TextBlock>(column, "Problem").Text);
        Assert.Equal("work", view.SectionShown);
    });

    [Fact]
    public void Every_save_button_says_Save_and_names_what_it_saves_for_a_screen_reader() => Ui.Run(ui =>
    {
        var view = Open(ui);
        var saves = UiTest.Descendants<Button>(view)
            .Where(button => (button.Content as string)?.StartsWith("Save", StringComparison.Ordinal) == true && button.Content as string != "Save my spot")
            .ToList();

        Assert.Equal(15, saves.Count);
        Assert.All(saves, button => Assert.Equal("Save", button.Content));
        Assert.Equal(
            ["Save regular hours", "Save commute", "Save hourly pay", "Save take-home share", "Save days to payday", "Save to your schedule", "Save calendar name", "Save bedtime", "Save AI provider", "Save Discord", "Save email", "Save checking minimum", "Save cushion target", "Save Teller application ID", "Save this PC's name"],
            saves.Select(System.Windows.Automation.AutomationProperties.GetName));
    });

    [Fact]
    public void A_work_change_is_answered_under_the_part_it_was_made_in() => Ui.Run(ui =>
    {
        var view = Open(ui);
        view.ShowSection("work");

        UiTest.Call(view, "OnWeeklySaved", view, new RoutedEventArgs());
        Assert.Equal("Pick at least one day.", UiTest.Named<TextBlock>(view, "WeeklyStatus").Text);
        Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(view, "WeeklyStatus").Visibility);

        UiTest.Call(view, "OnShiftAdded", view, new RoutedEventArgs());
        Assert.Equal("Try times like 9:00 AM and 5:00 PM, or 9-5 in the first box.", UiTest.Named<TextBlock>(view, "ShiftStatus").Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "WeeklyStatus").Visibility);

        UiTest.Call(view, "OnCommuteSaved", view, new RoutedEventArgs());
        Assert.Equal(EmptySettings.NotSaved, UiTest.Named<TextBlock>(view, "WorkStatus").Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "ShiftStatus").Visibility);
    });

    [Fact]
    public void Email_asks_only_for_its_app_id_since_money_never_comes_from_email() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        ui.Pump();

        Assert.Null(view.FindName("EmailOwnAddress"));
        Assert.Null(view.FindName("EmailOwnAddressLabel"));
        var box = UiTest.Named<TextBox>(view, "EmailClientId");
        Assert.Equal("Email app ID", System.Windows.Automation.AutomationProperties.GetName(box));
        Assert.Contains(UiTest.Descendants<TextBlock>(view), text => text.Text.Contains("never email", StringComparison.Ordinal));

        box.Text = "12345678-abcd-1234-abcd-1234567890ab";
        UiTest.Call(view, "OnAlertEmailSaved", view, new RoutedEventArgs());
        ui.PumpUntil(() => UiTest.Named<TextBlock>(view, "EmailNote").Text.Length > 0, "the email reply");

        Assert.Equal(new AlertEmailForm("12345678-abcd-1234-abcd-1234567890ab"), settings.SavedEmail);
        Assert.Equal("Saved. Choose Connect email in the tray menu to sign in.", UiTest.Named<TextBlock>(view, "EmailNote").Text);
    });

    [Fact]
    public void A_bot_token_stays_in_its_box_until_its_saved() => Ui.Run(ui =>
    {
        const string token = "made-up-token";
        var settings = new MemorySettings { DiscordReply = "Your user ID should be only digits." };
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        ui.Pump();
        var box = UiTest.Named<PasswordBox>(view, "DiscordToken");
        box.Password = token;

        UiTest.Call(view, "OnDiscordSaved", view, new RoutedEventArgs());
        ui.Pump();
        Assert.Equal("Your user ID should be only digits.", UiTest.Named<TextBlock>(view, "DiscordNote").Text);
        Assert.Equal(token, box.Password);

        settings.DiscordReply = "Saved. Connecting to Discord now.";
        UiTest.Call(view, "OnDiscordSaved", view, new RoutedEventArgs());
        ui.Pump();
        Assert.Equal([token, token], settings.DiscordTokens);
        Assert.Equal("", box.Password);
    });

    [Fact]
    public void Feedback_sits_last_and_lists_and_clears_what_was_kept() => Ui.Run(ui =>
    {
        ui.Database.AddFeedback(Feedback.Reminder, null, "too early", new DateTime(2026, 11, 11, 15, 5, 0));
        var view = new SettingsView { FeedbackData = new LocalFeedbackData(ui.Database) };
        view.Connect(new MemorySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.ShowSection("feedback");
        view.Refresh();
        ui.Pump();

        Assert.Equal("feedback", SettingsView.Sections[^1].Key);
        Assert.Equal("feedback", SettingsView.Find("didn't help")?.Key);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "FeedbackSection").Visibility);
        var rows = ((System.Collections.IEnumerable)UiTest.Named<ItemsControl>(view, "FeedbackRows").ItemsSource).Cast<string>().ToList();
        Assert.Equal(["Nov 11, 3:05 PM  ·  Reminder card: too early"], rows);

        var clear = UiTest.Named<Button>(view, "FeedbackClear");
        var before = ui.Database.GetFeedback();
        clear.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, clear));
        Assert.Empty(ui.Database.GetFeedback());
        Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(view, "NoFeedback").Visibility);

        // The usual undo bar puts them all back as they were.
        var bar = UiTest.Named<UndoBar>(view, "FeedbackBar");
        Assert.Equal(Visibility.Visible, bar.Visibility);
        Assert.Equal("Cleared 1 entry.", UiTest.Named<TextBlock>(bar, "Message").Text);
        var undo = UiTest.Named<Button>(bar, "UndoButton");
        undo.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, undo));
        ui.Pump();
        Assert.Equal(before, ui.Database.GetFeedback());
        Assert.Equal(["Nov 11, 3:05 PM  ·  Reminder card: too early"], ((System.Collections.IEnumerable)UiTest.Named<ItemsControl>(view, "FeedbackRows").ItemsSource).Cast<string>().ToList());
    });

    private static SettingsView OpenSchedule(UiTest ui, MemorySettings settings, Action? changed = null)
    {
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], changed ?? (() => { }));
        ui.Host(view);
        view.Load();
        view.ShowSection("classes");
        ui.Pump();
        return view;
    }

    private static List<string> EntryLines(SettingsView view) =>
        ((System.Collections.IEnumerable)UiTest.Named<ItemsControl>(view, "EntryRows").ItemsSource).Cast<object>().Select(row => row.ToString()!).ToList();

    private static Button ButtonNamed(FrameworkElement view, string name)
    {
        view.UpdateLayout();
        return UiTest.Descendants<Button>(view).Single(button => System.Windows.Automation.AutomationProperties.GetName(button) == name);
    }

    private static void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));

    private static string BarText(UndoBar bar) => UiTest.Named<TextBlock>(bar, "Message").Text;

    [Fact]
    public void The_regular_schedule_adds_changes_and_deletes_entries_with_Undo() => Ui.Run(ui =>
    {
        var changes = 0;
        var settings = new MemorySettings();
        var view = OpenSchedule(ui, settings, () => changes++);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "ClassesSection").Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(view, "NoEntries").Visibility);
        Assert.Equal(RegularSchedule.AddTitle, UiTest.Named<TextBlock>(view, "EntryFormTitle").Text);
        var type = UiTest.Named<ListBox>(view, "EntryType");
        Assert.Equal(["Class", "Work shift", "Appointment", "Event"], type.Items.Cast<string>());
        Assert.Equal("Class", type.SelectedItem);
        Assert.True(UiTest.Named<CheckBox>(view, "EntryPlanNight").IsChecked);
        Assert.Equal(Visibility.Visible, UiTest.Named<CheckBox>(view, "EntryLeave").Visibility);

        // Something left out is said under the form, in the phone's words, and nothing is saved.
        UiTest.Named<TextBox>(view, "EntryName").Text = "Made up 110";
        UiTest.Call(view, "OnEntrySaved", view, new RoutedEventArgs());
        Assert.Equal("Pick the days Made up 110 happens.", UiTest.Named<TextBlock>(view, "EntryStatus").Text);
        Assert.Empty(settings.Entries);

        var days = UiTest.Named<ListBox>(view, "EntryDays");
        days.SelectedItems.Add("Monday");
        days.SelectedItems.Add("Wednesday");
        UiTest.Named<TextBox>(view, "EntryStart").Text = "nine";
        UiTest.Call(view, "OnEntrySaved", view, new RoutedEventArgs());
        Assert.Equal("Try times like 9:00 AM and 10:15 AM, or 9-10:15 in the first box.", UiTest.Named<TextBlock>(view, "EntryStatus").Text);

        UiTest.Named<TextBox>(view, "EntryStart").Text = "9-10:15";
        UiTest.Named<TextBox>(view, "EntryPlace").Text = "Room 1";
        UiTest.Named<TextBox>(view, "EntryTravel").Text = "15";
        UiTest.Call(view, "OnEntrySaved", view, new RoutedEventArgs());

        var added = Assert.Single(settings.Entries);
        Assert.Equal((new TimeOnly(9, 0), new TimeOnly(10, 15), 15, EventType.Class, true, true), (added.Start, added.End, added.TravelMinutes, added.Type, added.LeaveAlerts, added.PlanNight));
        Assert.Equal(["Made up 110  Mon, Wed  9:00 AM to 10:15 AM  Room 1"], EntryLines(view));
        Assert.Equal("Saved. Waypoint uses it straight away.", UiTest.Named<TextBlock>(view, "EntryStatus").Text);
        Assert.Equal("", UiTest.Named<TextBox>(view, "EntryName").Text);
        Assert.Empty(days.SelectedItems);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "NoEntries").Visibility);
        Assert.Equal(1, changes);

        // Edit fills the form, and Save changes it rather than adding another. A work shift gets no Time to leave.
        ui.Pump();
        Click(ButtonNamed(view, "Change Made up 110"));
        Assert.Equal("Change Made up 110", UiTest.Named<TextBlock>(view, "EntryFormTitle").Text);
        Assert.Equal("9:00 AM", UiTest.Named<TextBox>(view, "EntryStart").Text);
        Assert.Equal(["Monday", "Wednesday"], days.SelectedItems.Cast<string>().OrderBy(day => day));
        type.SelectedItem = "Work shift";
        Assert.Equal(Visibility.Collapsed, UiTest.Named<CheckBox>(view, "EntryLeave").Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(view, "EntryWorkNote").Visibility);
        Assert.True(UiTest.Named<CheckBox>(view, "EntryPlanNight").IsChecked);
        UiTest.Named<TextBox>(view, "EntryEnd").Text = "10:30 AM";
        UiTest.Call(view, "OnEntrySaved", view, new RoutedEventArgs());
        var changed = Assert.Single(settings.Entries);
        Assert.Equal((added.Id, EventType.Shift, false, new TimeOnly(10, 30)), (changed.Id, changed.Type, changed.LeaveAlerts, changed.End));
        Assert.Equal(RegularSchedule.AddTitle, UiTest.Named<TextBlock>(view, "EntryFormTitle").Text);

        // Delete takes it out at once, and Undo puts it back as it was.
        ui.Pump();
        Click(ButtonNamed(view, "Delete Made up 110"));
        Assert.Empty(settings.Entries);
        Assert.Empty(EntryLines(view));
        var bar = UiTest.Named<UndoBar>(view, "ScheduleBar");
        Assert.Equal("Deleted Made up 110", BarText(bar));
        Click(UiTest.Named<Button>(bar, "UndoButton"));
        ui.Pump();
        Assert.Equal([changed], settings.Entries);
        Assert.Equal([RegularSchedule.Label(changed)], EntryLines(view));
        Assert.Equal(Visibility.Collapsed, bar.Visibility);
    });

    [Fact]
    public void An_entry_being_changed_that_is_deleted_is_added_again_from_what_was_typed() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        settings.Entries.Add(new ClassMeeting("Made up 101", "", [DayOfWeek.Monday], new TimeOnly(9, 0), new TimeOnly(10, 0), Id: 1));
        settings.Entries.Add(new ClassMeeting("Practice", "", [DayOfWeek.Friday], new TimeOnly(16, 0), new TimeOnly(17, 0), Type: EventType.Event, Id: 2));
        var view = OpenSchedule(ui, settings);
        Assert.Equal([RegularSchedule.Detail(settings.Entries[0]), RegularSchedule.Detail(settings.Entries[1])], ((System.Collections.IEnumerable)UiTest.Named<ItemsControl>(view, "EntryRows").ItemsSource).Cast<SettingsView.EntryRow>().Select(row => row.Detail));

        Click(ButtonNamed(view, "Change Practice"));
        Assert.Equal("Event", UiTest.Named<ListBox>(view, "EntryType").SelectedItem);
        UiTest.Named<TextBox>(view, "EntryName").Text = "Practice B";
        Click(ButtonNamed(view, "Delete Practice"));
        ui.Pump();
        view.Load();
        Assert.Equal("Practice B", UiTest.Named<TextBox>(view, "EntryName").Text);
        Assert.Equal(RegularSchedule.AddTitle, UiTest.Named<TextBlock>(view, "EntryFormTitle").Text);
        Assert.Equal(SettingsView.NotSavedYet, UiTest.Named<TextBlock>(view, "EntryStatus").Text);
        UiTest.Call(view, "OnEntrySaved", view, new RoutedEventArgs());
        Assert.Equal(["Made up 101", "Practice B"], settings.Entries.Select(entry => entry.Course));
        Assert.Equal(3, settings.Entries[1].Id);
    });

    [Fact]
    public void A_calendars_own_options_open_under_its_row_and_save() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        _ = settings.AddCalendarLinkAsync("https://example.test/made-up.ics");
        var view = OpenSchedule(ui, settings);
        Assert.DoesNotContain(UiTest.Descendants<Button>(view), button => button.IsVisible && System.Windows.Automation.AutomationProperties.GetName(button) == "Save options for Calendar");

        Click(ButtonNamed(view, "Options for Calendar"));
        ui.Pump();
        view.UpdateLayout();
        var usually = UiTest.Descendants<ListBox>(view).Single(box => System.Windows.Automation.AutomationProperties.GetName(box) == "Usually, Calendar");
        Assert.Equal(["Mixed", "Class", "Exam", "Deadline", "Work shift", "Appointment", "Event"], usually.Items.Cast<string>());
        Assert.Equal("Mixed", usually.SelectedItem);
        var travel = UiTest.Descendants<TextBox>(view).Single(box => System.Windows.Automation.AutomationProperties.GetName(box) == "Minutes to get there, Calendar");
        var reminders = UiTest.Descendants<CheckBox>(view).Single(box => System.Windows.Automation.AutomationProperties.GetName(box) == "Reminders from this calendar, Calendar");
        Assert.True(reminders.IsChecked);
        Assert.Contains(UiTest.Descendants<TextBlock>(view), block => block.Text == CorrectionWords.OptionsNote && block.IsVisible);

        // Too many minutes is said, and nothing is saved.
        travel.Text = "300";
        Click(ButtonNamed(view, "Save options for Calendar"));
        var bar = UiTest.Named<UndoBar>(view, "CalendarBar");
        Assert.Equal(CorrectionWords.TravelProblem, BarText(bar));
        Assert.Empty(settings.Options);

        usually.SelectedItem = "Class";
        travel.Text = "20";
        reminders.IsChecked = false;
        Click(ButtonNamed(view, "Save options for Calendar"));
        Assert.Equal(new CalendarOptions(EventType.Class, 20, false, true), settings.Options[1]);
        Assert.Equal("Saved. Calendar uses these straight away.", BarText(bar));

        // They stay open, showing what's saved now.
        ui.Pump();
        view.UpdateLayout();
        Assert.Equal("Class", UiTest.Descendants<ListBox>(view).Single(box => System.Windows.Automation.AutomationProperties.GetName(box) == "Usually, Calendar").SelectedItem);
        Assert.Equal("20", UiTest.Descendants<TextBox>(view).Single(box => System.Windows.Automation.AutomationProperties.GetName(box) == "Minutes to get there, Calendar").Text);
    });

    [Fact]
    public void Check_these_shows_its_count_and_a_pick_sticks_with_Also_for_the_ones_like_it() => Ui.Run(ui =>
    {
        var settings = new MemorySettings { LikeIt = 2 };
        settings.Calendars.Add((1, "Family", "https://example.test/family.ics", false, 1));
        settings.Unsure.Add(new UnsureSeries(11, 1, "Family", "book-club", "Book club", EventType.Event, EventType.Event));
        settings.Unsure.Add(new UnsureSeries(12, 1, "Family", "check-in", "Check-in", EventType.Appointment, EventType.Appointment));
        var view = OpenSchedule(ui, settings);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "HiddenPart").Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "CheckThesePart").Visibility);
        Assert.Equal("Check these · 2", UiTest.Named<TextBlock>(view, "CheckTheseTitle").Text);
        var rows = ((System.Collections.IEnumerable)UiTest.Named<ItemsControl>(view, "CheckRows").ItemsSource).Cast<SettingsView.CheckRow>().ToList();
        Assert.Equal(["Book club · Family · maybe Event", "Check-in · Family · maybe Appointment"], rows.Select(row => row.Line));
        Assert.Equal(["Class", "Exam", "Deadline", "Work shift", "Appointment", "Event", "Hide"], rows[0].Choices.Select(choice => choice.Label));

        Click(ButtonNamed(view, "Class, Book club"));
        var picked = Assert.Single(settings.Corrections);
        Assert.Equal((TypeRuleScope.Series, "book-club", EventType.Class, false), (picked.Scope, picked.Key, picked.Type, picked.Hidden));
        var bar = UiTest.Named<UndoBar>(view, "CalendarBar");
        Assert.Equal("Every 'Book club' is a class now.", BarText(bar));
        Assert.Equal("Check these · 1", UiTest.Named<TextBlock>(view, "CheckTheseTitle").Text);

        var also = UiTest.Named<Button>(bar, "SecondButton");
        Assert.Equal(Visibility.Visible, also.Visibility);
        Assert.Equal("Also for 2 like it", also.Content);
        Click(also);
        Assert.Equal(2, settings.Corrections.Count);
        Assert.Equal(TypeRuleScope.Title, settings.Corrections[1].Scope);
        Assert.Equal("2 more like it are classes now.", BarText(bar));
        Assert.Equal(Visibility.Collapsed, UiTest.Named<Button>(bar, "SecondButton").Visibility);

        Click(UiTest.Named<Button>(bar, "UndoButton"));
        Assert.Equal([picked], settings.Corrections);

        // Hide on the last one: Check these goes, and Hidden lists it.
        ui.Pump();
        Click(ButtonNamed(view, "Hide, Check-in"));
        Assert.Equal("Hid every 'Check-in'.", BarText(bar));
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "CheckThesePart").Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "HiddenPart").Visibility);
    });

    [Fact]
    public void Hidden_lists_each_hidden_series_and_Show_again_brings_it_back() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        settings.Calendars.Add((1, "Family", "https://example.test/family.ics", false, 1));
        settings.Hidden.Add(new HiddenSeries(5, 1, "Family", TypeRuleScope.Series, "soccer", "Soccer"));
        var view = OpenSchedule(ui, settings);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "CheckThesePart").Visibility);
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "HiddenPart").Visibility);
        Assert.Equal(["Soccer · Family"], ((System.Collections.IEnumerable)UiTest.Named<ItemsControl>(view, "HiddenRows").ItemsSource).Cast<object>().Select(row => row.ToString()));

        Click(ButtonNamed(view, "Show again, Soccer"));

        Assert.Empty(settings.Hidden);
        Assert.Equal("Soccer shows again.", BarText(UiTest.Named<UndoBar>(view, "CalendarBar")));
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "HiddenPart").Visibility);
    });

    [Fact]
    public void Nothing_on_Settings_points_at_settings_json() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        _ = settings.AddCalendarLinkAsync("https://example.test/feed.ics");
        var view = OpenSchedule(ui, settings);

        var words = UiTest.Descendants<TextBlock>(view).Select(block => block.Text)
            .Concat(UiTest.Descendants<Button>(view).Select(button => button.Content as string ?? ""));
        Assert.All(words, text => Assert.DoesNotContain("settings.json", text));
        Assert.Contains("setup file", UiTest.Named<TextBlock>(view, "SetUpElsewhere").Text);
        Assert.DoesNotContain("class schedule", UiTest.Named<TextBlock>(view, "SetUpElsewhere").Text);
    });

    [Fact]
    public void Bedtime_has_a_late_night_check_ins_switch_that_starts_off_and_no_dim_switch() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("bedtime");
        ui.Pump();

        // Off for a new setup, until turned on here.
        var lateCheckIns = UiTest.Named<CheckBox>(view, "LateCheckInsOn");
        Assert.False(lateCheckIns.IsChecked);
        Assert.Null(view.FindName("DimOn"));

        lateCheckIns.IsChecked = true;
        UiTest.Call(view, "OnBedtimeSaved", view, new RoutedEventArgs());
        Assert.True(settings.SavedBedtime!.LateCheckIns);
    });

    [Fact]
    public void Bedtime_names_the_wind_down_steps_and_Save_keeps_the_names() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("bedtime");
        ui.Pump();

        Assert.Equal(BedtimeSettings.DefaultEveningStepName, UiTest.Named<TextBox>(view, "EveningStepName").Text);
        Assert.Equal(BedtimeSettings.DefaultWindDownStepName, UiTest.Named<TextBox>(view, "WindDownStepName").Text);

        UiTest.Named<TextBox>(view, "EveningStepName").Text = "  Stretch ";
        UiTest.Named<TextBox>(view, "WindDownStepName").Text = "";
        UiTest.Call(view, "OnBedtimeSaved", view, new RoutedEventArgs());

        Assert.Equal("Stretch", settings.SavedBedtime!.EveningStepName);
        Assert.Null(settings.SavedBedtime.WindDownStepName);
    });

    [Fact]
    public void The_bedtime_reminders_switch_saves_at_once_and_touches_nothing_else() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("bedtime");
        ui.Pump();
        var reminders = UiTest.Named<CheckBox>(view, "BedtimeRemindersOn");
        Assert.True(reminders.IsChecked);

        UiTest.Named<TextBox>(view, "SleepHours").Text = "9";
        reminders.IsChecked = false;
        ui.Pump();
        Assert.False(settings.Reminders);
        Assert.Null(settings.SavedBedtime);
        Assert.Equal("9", UiTest.Named<TextBox>(view, "SleepHours").Text);
        Assert.Equal("Bedtime reminders are off.", UiTest.Named<TextBlock>(view, "BedtimeNote").Text);

        view.Load();
        Assert.False(reminders.IsChecked);
        reminders.IsChecked = true;
        ui.Pump();
        Assert.True(settings.Reminders);
    });

    [Fact]
    public void Bedtime_ticks_save_as_soon_as_they_are_clicked_and_leave_unsaved_boxes_alone() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("bedtime");
        ui.Pump();
        Assert.Null(settings.SavedBedtime);

        // Hours typed but not saved stay for Save; the tick is kept at once, with the hours as they were saved.
        UiTest.Named<TextBox>(view, "SleepHours").Text = "9";
        foreach (var name in new[] { "LateCheckInsOn", "EveningStepOn", "WindDownStepOn" })
        {
            UiTest.Named<CheckBox>(view, name).IsChecked = false;
        }

        UiTest.Named<CheckBox>(view, "QuietOn").IsChecked = true;
        var saved = settings.SavedBedtime!;
        Assert.False(saved.LateCheckIns);
        Assert.False(saved.EveningStep);
        Assert.False(saved.WindDownStep);
        Assert.True(saved.QuietAfterWrapUp);
        Assert.Equal(8, saved.SleepHours);
        Assert.Equal("9", UiTest.Named<TextBox>(view, "SleepHours").Text);

        view.Load();
        Assert.Same(saved, settings.SavedBedtime);
    });

    [Fact]
    public void Calendar_links_are_added_renamed_refreshed_and_removed_in_Schedule_and_never_shown_again() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("classes");
        ui.Pump();
        var box = UiTest.Named<TextBox>(view, "CalendarLink");
        var status = UiTest.Named<TextBlock>(view, "CalendarStatus");
        Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(view, "NoCalendars").Visibility);

        box.Text = "my calendar";
        UiTest.Call(view, "OnCalendarAdded", view, new RoutedEventArgs());
        ui.Pump();
        Assert.Equal(CalendarLinks.NotALink, status.Text);
        Assert.Equal("my calendar", box.Text);
        Assert.Empty(settings.Calendars);

        box.Text = "webcal://example.test/made-up.ics";
        UiTest.Call(view, "OnCalendarAdded", view, new RoutedEventArgs());
        ui.Pump();
        Assert.Equal("https://example.test/made-up.ics", settings.Calendars.Single().Link);
        Assert.Equal("", box.Text);
        Assert.StartsWith("Added Calendar", status.Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "NoCalendars").Visibility);

        // Only the host is ever shown, never the link.
        var words = UiTest.Descendants<TextBlock>(view).Select(block => block.Text).Concat(UiTest.Descendants<TextBox>(view).Select(text => text.Text));
        Assert.DoesNotContain(words, text => text.Contains("made-up.ics", StringComparison.Ordinal));
        Assert.Contains(UiTest.Descendants<TextBlock>(view), block => block.Text.StartsWith("example.test", StringComparison.Ordinal));

        var row = ((System.Collections.IEnumerable)UiTest.Named<ItemsControl>(view, "CalendarRows").ItemsSource).Cast<SettingsView.CalendarRowView>().Single();
        var sender = new Button { DataContext = row };
        UiTest.Call(view, "OnCalendarRenameStarted", sender, new RoutedEventArgs());
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(view, "CalendarRenameRow").Visibility);
        UiTest.Named<TextBox>(view, "CalendarNewName").Text = "Made Up Family";
        UiTest.Call(view, "OnCalendarRenamed", sender, new RoutedEventArgs());
        ui.Pump();
        Assert.Equal("Made Up Family", settings.Calendars.Single().Name);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "CalendarRenameRow").Visibility);

        UiTest.Call(view, "OnCalendarRefreshed", sender, new RoutedEventArgs());
        ui.Pump();
        Assert.Equal(2, settings.Calendars.Single().Reads);
        Assert.StartsWith("Read at", status.Text);

        UiTest.Call(view, "OnCalendarRemoved", sender, new RoutedEventArgs());
        ui.Pump();
        Assert.True(settings.Calendars.Single().Removed);
        var bar = UiTest.Named<UndoBar>(view, "CalendarBar");
        Assert.StartsWith("Removed Made Up Family", UiTest.Named<TextBlock>(bar, "Message").Text);
        Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(view, "NoCalendars").Visibility);

        var undo = UiTest.Named<Button>(bar, "UndoButton");
        undo.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, undo));
        ui.Pump();
        Assert.False(settings.Calendars.Single().Removed);
        Assert.StartsWith("Put", status.Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "NoCalendars").Visibility);
    });

    [Fact]
    public void Typing_left_unsaved_is_kept_when_the_page_is_filled_again_and_says_it_isnt_saved() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        ui.Pump();
        var rate = UiTest.Named<TextBox>(view, "HourlyRate");
        var commute = UiTest.Named<TextBox>(view, "Commute");
        var sleep = UiTest.Named<TextBox>(view, "SleepHours");
        var feed = UiTest.Named<TextBox>(view, "CalendarLink");
        var className = UiTest.Named<TextBox>(view, "EntryName");
        var workStatus = UiTest.Named<TextBlock>(view, "WorkStatus");
        Assert.Equal("20.00", rate.Text);

        rate.Text = "31.25";
        sleep.Text = "6";
        feed.Text = "https://example.test/half-pasted";
        className.Text = "Made Up 101";
        commute.Text = "15";

        // Another page and back fills the page again.
        view.Load();
        Assert.Equal("31.25", rate.Text);
        Assert.Equal("6", sleep.Text);
        Assert.Equal("https://example.test/half-pasted", feed.Text);
        Assert.Equal("Made Up 101", className.Text);
        Assert.Equal(SettingsView.NotSavedYet, workStatus.Text);
        Assert.Equal(Visibility.Visible, workStatus.Visibility);
        Assert.Equal(SettingsView.NotSavedYet, UiTest.Named<TextBlock>(view, "BedtimeNote").Text);
        Assert.Equal(SettingsView.NotSavedYet, UiTest.Named<TextBlock>(view, "CalendarStatus").Text);
        Assert.Equal(SettingsView.NotSavedYet, UiTest.Named<TextBlock>(view, "EntryStatus").Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "EmailNote").Visibility);

        // Typed back to what was saved is nothing unsaved.
        sleep.Text = new BedtimeSettings().SleepHours.ToString(System.Globalization.CultureInfo.CurrentCulture);
        className.Text = "";
        feed.Text = "";

        // Once saved, filling again shows what's saved.
        UiTest.Call(view, "OnHourlyRateSaved", view, new RoutedEventArgs());
        view.Load();
        Assert.Equal("20.00", rate.Text);
        Assert.Equal(Visibility.Collapsed, workStatus.Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "BedtimeNote").Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "CalendarStatus").Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "EntryStatus").Visibility);
    });

    [Fact]
    public void Removing_regular_hours_or_a_shift_can_be_undone() => Ui.Run(ui =>
    {
        var settings = new MemorySettings();
        var today = DateOnly.FromDateTime(DateTime.Now);
        settings.Weekly.Add(new WeeklyHours(DayOfWeek.Monday, new TimeOnly(9, 0), new TimeOnly(17, 0)));
        settings.Dates.Add(new WorkDate(today.AddDays(3), new TimeOnly(8, 0), new TimeOnly(12, 0)));
        settings.Dates.Add(new WorkDate(today.AddDays(3), new TimeOnly(13, 0), new TimeOnly(16, 30)));
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("work");
        ui.Pump();
        var bar = UiTest.Named<UndoBar>(view, "WorkBar");
        var undo = UiTest.Named<Button>(bar, "UndoButton");

        Remove(UiTest.Named<ItemsControl>(view, "WeeklyRows"));
        Assert.Empty(settings.Weekly);
        Assert.Equal("Removed Monday.", UiTest.Named<TextBlock>(bar, "Message").Text);
        undo.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, undo));
        ui.Pump();
        Assert.Equal([new WeeklyHours(DayOfWeek.Monday, new TimeOnly(9, 0), new TimeOnly(17, 0))], settings.Weekly);

        // Removing a date takes every shift it had, and Undo puts each back.
        Remove(UiTest.Named<ItemsControl>(view, "DateRows"));
        Assert.Empty(settings.Dates);
        Assert.EndsWith("is back to the usual hours.", UiTest.Named<TextBlock>(bar, "Message").Text);
        undo.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, undo));
        ui.Pump();
        Assert.Equal([new TimeOnly(8, 0), new TimeOnly(13, 0)], settings.Dates.Select(date => date.Start!.Value).Order());
        Assert.Equal(2, ((System.Collections.IEnumerable)UiTest.Named<ItemsControl>(view, "DateRows").ItemsSource).Cast<object>().Count());

        // Another work change ends the chance to undo, and Undo never replaces hours set since.
        Remove(UiTest.Named<ItemsControl>(view, "WeeklyRows"));
        Assert.Equal(Visibility.Visible, bar.Visibility);
        UiTest.Named<TextBox>(view, "ShiftStart").Text = "9-5";
        UiTest.Call(view, "OnShiftAdded", view, new RoutedEventArgs());
        ui.Pump();
        Assert.Equal(Visibility.Collapsed, bar.Visibility);

        settings.Weekly.Clear();
        settings.Weekly.Add(new WeeklyHours(DayOfWeek.Tuesday, new TimeOnly(9, 0), new TimeOnly(17, 0)));
        view.Refresh();
        Remove(UiTest.Named<ItemsControl>(view, "WeeklyRows"));
        settings.Weekly.Add(new WeeklyHours(DayOfWeek.Tuesday, new TimeOnly(10, 0), new TimeOnly(14, 0)));
        undo.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, undo));
        ui.Pump();
        Assert.Equal([new WeeklyHours(DayOfWeek.Tuesday, new TimeOnly(10, 0), new TimeOnly(14, 0))], settings.Weekly);
        Assert.Equal("Tuesday has other hours now, so those were kept.", UiTest.Named<TextBlock>(view, "WeeklyStatus").Text);

        void Remove(ItemsControl rows)
        {
            var row = ui.Container(rows, rows.Items[0]);
            var button = UiTest.Descendants<Button>(row).Single(found => (string)found.Content == "×");
            button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));
            ui.Pump();
        }
    });

    [Theory]
    [InlineData("9-5", "", "09:00", "17:00")]
    [InlineData("9 to 5", "", "09:00", "17:00")]
    [InlineData("9am-5pm", "", "09:00", "17:00")]
    [InlineData("9-5pm", "", "09:00", "17:00")]
    [InlineData("1-5pm", "", "13:00", "17:00")]
    [InlineData("1-5", "", "13:00", "17:00")]
    [InlineData("10:30 – 2", "", "10:30", "14:00")]
    [InlineData("8 am - 12", "", "08:00", "12:00")]
    [InlineData("13:00-17:30", "", "13:00", "17:30")]
    [InlineData("5pm-11pm", "", "17:00", "23:00")]
    [InlineData("9:00 AM", "5:00 PM", "09:00", "17:00")]
    public void Hours_can_be_typed_as_one_range_or_in_two_boxes(string start, string end, string from, string to) =>
        Assert.Equal((TimeOnly.Parse(from, System.Globalization.CultureInfo.InvariantCulture), TimeOnly.Parse(to, System.Globalization.CultureInfo.InvariantCulture)), SettingsView.ReadHours(start, end));

    [Theory]
    [InlineData("17-17", "")]
    [InlineData("whenever", "")]
    [InlineData("9-5", "6 PM")]
    [InlineData("25-5", "")]
    [InlineData("13pm-5", "")]
    public void Hours_that_cant_be_read_ask_again(string start, string end) =>
        Assert.Null(SettingsView.ReadHours(start, end));

    [Fact]
    public void Saving_regular_hours_keeps_the_days_picked() => Ui.Run(ui =>
    {
        var view = new SettingsView();
        view.Connect(new MemorySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("work");
        ui.Pump();
        var days = UiTest.Named<ListBox>(view, "Days");
        days.SelectedItems.Add("Monday");
        days.SelectedItems.Add("Wednesday");
        UiTest.Named<TextBox>(view, "WeeklyStart").Text = "9-5";

        UiTest.Call(view, "OnWeeklySaved", view, new RoutedEventArgs());

        Assert.Equal(["Monday", "Wednesday"], days.SelectedItems.Cast<string>());
        Assert.Equal("", UiTest.Named<TextBox>(view, "WeeklyStart").Text);
    });

    [Fact]
    public void Discord_on_this_pc_says_where_the_token_is_kept_without_pointing_at_settings_json() => Ui.Run(ui =>
    {
        var view = new SettingsView();
        view.Connect(new MemorySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        view.ShowSection("discord");
        ui.Pump();

        var where = UiTest.Named<TextBlock>(view, "DiscordWhere").Text;
        Assert.DoesNotContain("settings.json", where);
        Assert.Contains("encrypted", where);
    });
}

public sealed class SettingsFieldHintTests
{
    /// <summary>Settings that only know commute and hourly pay, on a test database. Nothing else is reached here.</summary>
    public class WorkOnlySettings : System.Reflection.DispatchProxy
    {
        public Waypoint.Core.Data.WaypointDatabase Database { get; set; } = null!;

        protected override object? Invoke(System.Reflection.MethodInfo? method, object?[]? args) => method!.Name switch
        {
            "SetCommute" => Database.SetCommute((string?)args![0]),
            "GetCommuteMinutes" => Database.GetCommuteMinutes(),
            "GetWeeklyHours" => Database.GetWeeklyHours(),
            "DescribeTonight" => "",
            "GetWorkDates" => Database.GetWorkDates((DateOnly)args![0]!),
            "SetHourlyRate" => Database.SetHourlyRate((decimal?)args![0]),
            "GetMoneyNumbers" => Database.GetMoneyNumbers(),
            "SetMoneyNumber" => Database.SetMoneyNumber((Waypoint.Core.Budget.MoneyNumber)args![0]!, (string)args[1]!),
            "GetUnsureSeries" => Array.Empty<Waypoint.Core.Data.UnsureSeries>(),
            "GetHiddenSeries" => Array.Empty<Waypoint.Core.Data.HiddenSeries>(),
            _ => throw new NotSupportedException(method.Name),
        };
    }

    [Fact]
    public void The_work_from_home_box_saves_a_commute_of_zero_and_clearing_it_goes_back_to_the_default() => Ui.Run(ui =>
    {
        var settings = System.Reflection.DispatchProxy.Create<Waypoint.Core.Remote.ISettingsData, WorkOnlySettings>();
        ((WorkOnlySettings)(object)settings).Database = ui.Database;
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new Waypoint.Core.Schedule.BedtimeSettings(), () => [], () => { });
        var box = UiTest.Named<System.Windows.Controls.CheckBox>(view, "WorkRemote");

        box.IsChecked = true;
        UiTest.Call(view, "OnWorkRemoteClicked", null, null);
        Assert.Equal(0, ui.Database.GetCommuteMinutes());
        Assert.Equal("0", UiTest.Named<System.Windows.Controls.TextBox>(view, "Commute").Text);

        box.IsChecked = false;
        UiTest.Call(view, "OnWorkRemoteClicked", null, null);
        Assert.Equal(15, ui.Database.GetCommuteMinutes());
    });

    [Fact]
    public void Bad_hourly_pay_and_commute_get_an_example_under_the_field() => Ui.Run(ui =>
    {
        var settings = System.Reflection.DispatchProxy.Create<Waypoint.Core.Remote.ISettingsData, WorkOnlySettings>();
        ((WorkOnlySettings)(object)settings).Database = ui.Database;
        var view = new SettingsView();
        view.Connect(settings, ui.Database, null, new Waypoint.Core.Schedule.BedtimeSettings(), () => [], () => { });

        UiTest.Named<System.Windows.Controls.TextBox>(view, "HourlyRate").Text = "abc";
        UiTest.Call(view, "OnHourlyRateSaved", null, null);
        var hint = UiTest.Named<System.Windows.Controls.TextBlock>(view, "HourlyRateHint");
        Assert.Equal("Try an amount like 20.00.", hint.Text);

        // Hourly pay reads as the budget's money boxes do: what could be two amounts is asked about, and a comma can be the decimal mark.
        UiTest.Named<System.Windows.Controls.TextBox>(view, "HourlyRate").Text = "15,500";
        UiTest.Call(view, "OnHourlyRateSaved", null, null);
        Assert.Equal("\"15,500\" could be $15,500.00 or $15.50. Type it as 15500 or 15,50.", hint.Text);
        Assert.Null(ui.Database.GetHourlyRate());
        UiTest.Named<System.Windows.Controls.TextBox>(view, "HourlyRate").Text = "15,50";
        UiTest.Call(view, "OnHourlyRateSaved", null, null);
        Assert.Equal(15.50m, ui.Database.GetHourlyRate());

        UiTest.Named<System.Windows.Controls.TextBox>(view, "HourlyRate").Text = "abc";
        UiTest.Call(view, "OnHourlyRateSaved", null, null);
        UiTest.Named<System.Windows.Controls.TextBox>(view, "Commute").Text = "abc";
        UiTest.Call(view, "OnCommuteSaved", null, null);

        var rate = UiTest.Named<System.Windows.Controls.TextBlock>(view, "HourlyRateHint");
        var commute = UiTest.Named<System.Windows.Controls.TextBlock>(view, "CommuteHint");
        Assert.Equal("Try an amount like 20.00.", rate.Text);
        Assert.Equal(System.Windows.Visibility.Visible, rate.Visibility);
        Assert.Equal("Try a number of minutes, like 15.", commute.Text);
        Assert.Equal(System.Windows.Visibility.Collapsed, UiTest.Named<System.Windows.Controls.TextBlock>(view, "WorkStatus").Visibility);
    });

    [Fact]
    public void The_money_numbers_save_from_their_boxes_and_an_emptied_one_goes_back_to_the_usual() => Ui.Run(ui =>
    {
        var view = new SettingsView();
        view.Connect(new MemorySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        ui.Pump();
        string Say(string box, string text, string note)
        {
            UiTest.Named<TextBox>(view, box).Text = text;
            UiTest.Call(view, $"On{box}Saved", view, new RoutedEventArgs());
            var said = UiTest.Named<TextBlock>(view, note);
            Assert.Equal(Visibility.Visible, said.Visibility);
            return said.Text;
        }

        Assert.Equal(
            ("86", "7", "150.00", "500.00"),
            (UiTest.Named<TextBox>(view, "TakeHome").Text, UiTest.Named<TextBox>(view, "PayLag").Text, UiTest.Named<TextBox>(view, "CheckingMinimum").Text, UiTest.Named<TextBox>(view, "CushionTarget").Text));

        Assert.Equal("Type it as a percent, like 86.", Say("TakeHome", "0.86", "TakeHomeHint"));
        Assert.Equal("Take-home share is now 84.5%, for estimating paychecks from your shifts.", Say("TakeHome", "84,5%", "WorkStatus"));
        Assert.Equal("84.5", UiTest.Named<TextBox>(view, "TakeHome").Text);
        Assert.Equal("It has to be a whole number of days from 0 to 31, like 7.", Say("PayLag", "32", "PayLagHint"));
        Assert.Equal("Payday is now the day a pay period ends.", Say("PayLag", "0", "WorkStatus"));
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(view, "PayLagHint").Visibility);
        Assert.Equal("Checking minimum is now $0.00.", Say("CheckingMinimum", "0", "BalancesStatus"));
        Assert.Equal("Cushion target can't be below $0.00.", Say("CushionTarget", "-5", "CushionTargetHint"));
        Assert.Equal("Cushion target is now $1,000.00.", Say("CushionTarget", "$1000", "BalancesStatus"));

        // One typed and not saved is kept when the page is filled again, and the rest show what's saved.
        UiTest.Named<TextBox>(view, "CheckingMinimum").Text = "75";
        view.Load();
        Assert.Equal(("84.5", "75", "1000.00"), (UiTest.Named<TextBox>(view, "TakeHome").Text, UiTest.Named<TextBox>(view, "CheckingMinimum").Text, UiTest.Named<TextBox>(view, "CushionTarget").Text));
        Assert.Equal(SettingsView.NotSavedYet, UiTest.Named<TextBlock>(view, "BalancesStatus").Text);

        Assert.Equal("Checking minimum is back to $150.00.", Say("CheckingMinimum", "", "BalancesStatus"));
        Assert.Equal("150.00", UiTest.Named<TextBox>(view, "CheckingMinimum").Text);
    });
}

public sealed class ShiftDateTests
{
    [Fact]
    public void The_shift_date_moves_on_with_the_clock_unless_another_day_was_picked() => Ui.Run(ui =>
    {
        var now = new DateTime(2026, 12, 16, 23, 0, 0);
        var settings = new MemorySettings();
        var view = new SettingsView { Now = () => now };
        view.Connect(settings, ui.Database, null, new BedtimeSettings(), () => [], () => { });
        ui.Host(view);
        view.Load();
        ui.Pump();
        var date = UiTest.Named<Button>(view, "ShiftDate");
        Assert.Equal("Wed, Dec 16", date.Content);

        // Left open overnight, a day off saved in the morning is for that morning.
        now = new DateTime(2026, 12, 17, 8, 0, 0);
        view.Refresh();
        Assert.Equal("Thu, Dec 17", date.Content);
        UiTest.Call(view, "OnDayOffAdded", view, new RoutedEventArgs());
        Assert.Contains(settings.Dates, day => day.Date == new DateOnly(2026, 12, 17) && day.IsDayOff);

        // A day picked by hand stays put.
        UiTest.Call(view, "UseShiftDate", new DateOnly(2026, 12, 24));
        now = new DateTime(2026, 12, 18, 8, 0, 0);
        view.Refresh();
        Assert.Equal("Thu, Dec 24", date.Content);
    });
}
