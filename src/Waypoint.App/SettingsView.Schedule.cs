using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using Waypoint.Core.Background;
using Waypoint.Core.Calendar;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.App;

/// <summary>
/// Settings, Schedule (docs/design/general-calendar-plan.md 1.3, 2.4 and 3.4): the regular schedule, anything that happens
/// every week, with its form; each calendar's own options under its row; and Check these and Hidden. The words are the
/// phone's, from <see cref="RegularSchedule"/> and <see cref="CorrectionWords"/>.
/// </summary>
public partial class SettingsView
{
    private const string EntryTimesHint = "Try times like 9:00 AM and 10:15 AM, or 9-10:15 in the first box.";

    private List<ClassMeeting> _entries = [];

    /// <summary>The entry the form is changing, found again by its id, or null while it adds a new one.</summary>
    private ClassMeeting? _editingEntry;

    private DateOnly? _entryFirst;
    private DateOnly? _entryLast;

    /// <summary>The calendar whose own options are open under its row.</summary>
    private long? _calendarOptionsOpen;

    /// <summary>What's picked in the open options and not saved, kept while the rows are filled again.</summary>
    private CalendarOptionsDraft? _calendarOptions;

    private void OpenCalendarOptions(long? id)
    {
        _calendarOptionsOpen = id;
        _calendarOptions = null;
    }

    private static IEnumerable<Button> Buttons(DependencyObject within)
    {
        for (var i = 0; i < System.Windows.Media.VisualTreeHelper.GetChildrenCount(within); i++)
        {
            var child = System.Windows.Media.VisualTreeHelper.GetChild(within, i);
            foreach (var button in child is Button found ? [found] : Buttons(child))
            {
                yield return button;
            }
        }
    }

    /// <summary>One line of the regular schedule: what, when and where, then its type, days and how early to leave.</summary>
    public sealed class EntryRow(ClassMeeting entry)
    {
        public long Id => entry.Id;

        public string Label => RegularSchedule.Label(entry);

        public string Detail => RegularSchedule.Detail(entry);

        public string EditLabel => RegularSchedule.ChangeTitle(entry.Course);

        public string DeleteLabel => $"Delete {entry.Course}";

        /// <summary>What a screen reader says for the row, rather than the class name.</summary>
        public override string ToString() => Label;
    }

    /// <summary>A series under Check these, with the six types and Hide.</summary>
    public sealed record CheckRow(UnsureSeries Series, string Line, IReadOnlyList<CheckChoice> Choices)
    {
        /// <summary>Which row it is when the list is filled again.</summary>
        public object Key => (Series.CalendarId, Series.EventUid);

        public override string ToString() => Line;
    }

    /// <summary>One of Check these's buttons. <see cref="Type"/> null is Hide. The guess stands out.</summary>
    public sealed record CheckChoice(UnsureSeries Series, EventType? Type, string Label, string Name, FontWeight Weight)
    {
        public override string ToString() => Label;
    }

    /// <summary>A hidden series, with Show again.</summary>
    public sealed record HiddenRow(HiddenSeries Series, string Line)
    {
        public long Key => Series.RuleId;

        public string ShowLabel => $"{CorrectionWords.ShowAgain}, {Series.Title}";

        public override string ToString() => Line;
    }

    private EventType SelectedEntryType =>
        EntryType.SelectedIndex is >= 0 and var index && index < RegularSchedule.Types.Count ? RegularSchedule.Types[index] : EventType.Class;

    /// <summary>Everything in the form, so a fill can tell what was typed and not saved.</summary>
    private string EntryState() => Unsaved.Join(
    [
        EntryName.Text, EntryStart.Text, EntryEnd.Text, EntryPlace.Text, EntryTravel.Text,
        EntryType.SelectedIndex.ToString(CultureInfo.InvariantCulture), $"{EntryLeave.IsChecked}", $"{EntryPlanNight.IsChecked}",
        $"{_entryFirst}", $"{_entryLast}", $"{_editingEntry?.Id}",
        .. EntryDays.SelectedItems.Cast<string>(),
    ]);

    /// <summary>Shows the regular schedule, with the form empty unless something is typed there and not saved.</summary>
    private void LoadSchedule()
    {
        _entries = _settings.GetRegularSchedule().ToList();
        if (!_entryEdits.Edited)
        {
            ClearEntryForm();
            _entryEdits.Filled();
            EntryStatus.Visibility = Visibility.Collapsed;
        }

        ShowEntries();
    }

    private void ShowEntries()
    {
        // An entry being changed that's gone now: what's typed stays, and Save adds it as a new one.
        if (_editingEntry is { } editing && _entries.All(entry => entry.Id != editing.Id))
        {
            _editingEntry = null;
            EntryFormTitle.Text = RegularSchedule.AddTitle;
            EntryEditCancel.Visibility = Visibility.Collapsed;
        }

        KeptRows.Fill(
            EntryRows,
            _entries.Select(entry => new EntryRow(entry)).ToList(),
            row => $"{row.Id} {row.Label} {row.Detail} {row.EditLabel}",
            () => ScheduleBar.ShownUndo ?? EntryName);
        NoEntries.Visibility = _entries.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void ClearEntryForm()
    {
        _editingEntry = null;
        EntryName.Clear();
        EntryDays.SelectedItems.Clear();
        EntryStart.Clear();
        EntryEnd.Clear();
        EntryPlace.Clear();
        EntryTravel.Clear();
        EntryType.SelectedIndex = -1;
        EntryType.SelectedIndex = 0;
        EntryLeave.IsChecked = true;
        _entryFirst = null;
        _entryLast = null;
        ShowEntryDays();
        EntryFormTitle.Text = RegularSchedule.AddTitle;
        EntryEditCancel.Visibility = Visibility.Collapsed;
    }

    /// <summary>A type picked: Plan my night starts as the type has it, and a work shift gets no Time to leave.</summary>
    private void OnEntryTypePicked(object sender, SelectionChangedEventArgs e)
    {
        if (EntryType.SelectedIndex < 0)
        {
            return;
        }

        EntryPlanNight.IsChecked = RegularSchedule.PlansNightByDefault(SelectedEntryType);
        ShowEntryLeave();
    }

    private void ShowEntryLeave()
    {
        var offers = RegularSchedule.OffersLeave(SelectedEntryType);
        EntryLeave.Visibility = offers ? Visibility.Visible : Visibility.Collapsed;
        EntryWorkNote.Visibility = offers ? Visibility.Collapsed : Visibility.Visible;
    }

    private void ShowEntryDays()
    {
        EntryFirstButton.Content = $"{RegularSchedule.FirstDay}: {(_entryFirst is { } first ? first.ToString("MMM d, yyyy", CultureInfo.InvariantCulture) : "not set")}";
        EntryLastButton.Content = $"{RegularSchedule.LastDay}: {(_entryLast is { } last ? last.ToString("MMM d, yyyy", CultureInfo.InvariantCulture) : "not set")}";
        EntryClearDays.Visibility = _entryFirst is not null || _entryLast is not null ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnEntryFirstDayClicked(object sender, RoutedEventArgs e)
    {
        if (PickEntryDay(RegularSchedule.FirstDay, _entryFirst) is { } day)
        {
            _entryFirst = day;
            ShowEntryDays();
        }
    }

    private void OnEntryLastDayClicked(object sender, RoutedEventArgs e)
    {
        if (PickEntryDay(RegularSchedule.LastDay, _entryLast ?? _entryFirst) is { } day)
        {
            _entryLast = day;
            ShowEntryDays();
        }
    }

    private void OnEntryDaysCleared(object sender, RoutedEventArgs e)
    {
        _entryFirst = null;
        _entryLast = null;
        if (EntryClearDays.IsKeyboardFocused)
        {
            // Moved before the button goes, so the keyboard is never left nowhere.
            EntryFirstButton.Focus();
        }

        ShowEntryDays();
    }

    private DateOnly? PickEntryDay(string title, DateOnly? current)
    {
        var picker = new PickDateWindow(Window.GetWindow(this), title, current ?? DateOnly.FromDateTime(DateTime.Now), null, asksForTime: false, action: "Choose");
        return picker.ShowDialog() == true ? picker.Date : null;
    }

    /// <summary>The entry in the form, or null after saying what to fix, in the phone's words.</summary>
    private ClassMeeting? ReadEntry()
    {
        var name = EntryName.Text.Trim();
        var days = Week.Where(day => EntryDays.SelectedItems.Contains(day.ToString())).ToArray();
        var typedTimes = (EntryStart.Text + EntryEnd.Text).Trim().Length > 0;
        var hours = typedTimes ? ReadHours(EntryStart.Text, EntryEnd.Text) : null;
        var travel = EntryTravel.Text;
        var others = _entries.Count(entry => entry.Id != (_editingEntry?.Id ?? 0));
        if (RegularSchedule.Problem(name, days, hours?.Start, hours?.End, travel, _entryFirst, _entryLast, others) is { } problem)
        {
            // Times that were typed but can't be read get the same hint as everywhere else on Settings.
            var timesOnly = hours is null && typedTimes
                && RegularSchedule.Problem(name, days, new TimeOnly(9, 0), new TimeOnly(10, 0), travel, _entryFirst, _entryLast, others) is null;
            ShowEntryStatus(timesOnly ? EntryTimesHint : problem);
            return null;
        }

        var type = SelectedEntryType;
        return (_editingEntry ?? new ClassMeeting("", "", [], default, default)) with
        {
            Course = name,
            Room = EntryPlace.Text.Trim(),
            Days = days,
            Start = hours!.Value.Start,
            End = hours.Value.End,
            TravelMinutes = RegularSchedule.Travel(travel) ?? 0,
            Type = type,
            LeaveAlerts = RegularSchedule.OffersLeave(type) && EntryLeave.IsChecked == true,
            PlanNight = EntryPlanNight.IsChecked == true,
            StartsOn = _entryFirst,
            EndsOn = _entryLast,
        };
    }

    /// <summary>Adds the entry in the form, or changes the one being changed. It's used straight away.</summary>
    private async void OnEntrySaved(object sender, RoutedEventArgs e)
    {
        if (ReadEntry() is not { } entry)
        {
            return;
        }

        ScheduleBar.Changed();
        var (ok, reply) = await Change(() => _settings.SaveRegularEntry(entry), ShowEntryStatus);
        if (!ok)
        {
            return;
        }

        if (!reply.Ok)
        {
            ShowEntryStatus(reply.Text);
            return;
        }

        ClearEntryForm();
        _entryEdits.Filled();
        ScheduleSaved(reply.Text);
    }

    private void ScheduleSaved(string reply)
    {
        Work.Peek(() =>
        {
            _entries = _settings.GetRegularSchedule().ToList();
            ShowEntries();
        });
        ShowEntryStatus(reply);
        ShowAfterChanges();
        _changed();
    }

    private void OnEntryEdited(object sender, RoutedEventArgs e)
    {
        var row = (EntryRow)((FrameworkElement)sender).DataContext;
        if (_entries.FirstOrDefault(entry => entry.Id == row.Id) is not { } entry)
        {
            return;
        }

        ClearEntryForm();
        _editingEntry = entry;
        EntryName.Text = entry.Course;
        EntryType.SelectedIndex = Math.Max(0, RegularSchedule.Types.ToList().IndexOf(entry.Type));
        foreach (var day in entry.Days.Select(day => day.ToString()))
        {
            EntryDays.SelectedItems.Add(day);
        }

        EntryStart.Text = entry.Start.ToString("h:mm tt", CultureInfo.InvariantCulture);
        EntryEnd.Text = entry.End.ToString("h:mm tt", CultureInfo.InvariantCulture);
        EntryPlace.Text = entry.Room ?? "";
        EntryTravel.Text = entry.TravelMinutes > 0 ? entry.TravelMinutes.ToString(CultureInfo.InvariantCulture) : "";
        EntryLeave.IsChecked = entry.LeaveAlerts;
        EntryPlanNight.IsChecked = entry.PlanNight;
        ShowEntryLeave();
        _entryFirst = entry.StartsOn;
        _entryLast = entry.EndsOn;
        ShowEntryDays();
        EntryFormTitle.Text = RegularSchedule.ChangeTitle(entry.Course);
        EntryEditCancel.Visibility = Visibility.Visible;
        EntryStatus.Visibility = Visibility.Collapsed;
        EntryName.Focus();
    }

    private void OnEntryEditCancelled(object sender, RoutedEventArgs e)
    {
        // Cancel goes away with the change, so the keyboard goes back to the top of the form.
        if (EntryEditCancel.IsKeyboardFocused)
        {
            EntryName.Focus();
        }

        ClearEntryForm();
        _entryEdits.Filled();
    }

    /// <summary>Deleted straight away, with an Undo that puts it back as it was.</summary>
    private async void OnEntryDeleted(object sender, RoutedEventArgs e)
    {
        var row = (EntryRow)((FrameworkElement)sender).DataContext;
        ScheduleBar.Changed();
        var (ok, reply) = await Change(() => _settings.RemoveRegularEntry(row.Id), ShowEntryStatus);
        if (!ok)
        {
            return;
        }

        if (!reply.Ok)
        {
            ShowEntryStatus(reply.Text);
            return;
        }

        ScheduleSaved("");
        ScheduleBar.Show(reply.Text, () => PutEntryBack(row.Id));
    }

    private async void PutEntryBack(long id)
    {
        var (ok, reply) = await Change(() => _settings.RestoreRegularEntry(id), ShowEntryStatus);
        if (ok)
        {
            ScheduleSaved(reply.Text);
        }
    }

    private void ShowEntryStatus(string text) => ShowNote(EntryStatus, text);

    private void OnCalendarOptionsOpened(object sender, RoutedEventArgs e)
    {
        var row = (CalendarRowView)((FrameworkElement)sender).DataContext;
        OpenCalendarOptions(_calendarOptionsOpen == row.Id ? null : row.Id);
        ShowCalendars();
    }

    private void OnCalendarOptionsClosed(object sender, RoutedEventArgs e)
    {
        OpenCalendarOptions(null);
        ShowCalendars();
    }

    /// <summary>Saves a calendar's own options, used straight away, and says so above the calendars.</summary>
    private async void OnCalendarOptionsSaved(object sender, RoutedEventArgs e)
    {
        var row = (CalendarRowView)((FrameworkElement)sender).DataContext;
        if (row.Options is not { } draft)
        {
            return;
        }

        CalendarBar.Changed();
        var travel = RegularSchedule.Travel(draft.Travel);
        if (travel is not (>= 0 and <= RegularSchedule.MaxTravel))
        {
            CalendarBar.Show(CorrectionWords.TravelProblem);
            return;
        }

        var options = new CalendarOptions(draft.UsuallyType, travel.Value, draft.Reminders, draft.Leave);
        var (ok, reply) = await Change(() => _settings.SetCalendarOptions(row.Id, options), ShowCalendar);
        if (!ok)
        {
            return;
        }

        CalendarBar.Show(reply.Text);
        if (reply.Ok)
        {
            _calendarOptions = null;
            Work.Peek(ShowCalendars);
            ShowAfterChanges();
            _changed();
        }
    }

    /// <summary>Check these and Hidden, each shown only when there's something in it.</summary>
    private void ShowCorrections()
    {
        if (_settings is null)
        {
            return;
        }

        var unsure = _settings.GetUnsureSeries();
        CheckThesePart.Visibility = unsure.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        CheckTheseTitle.Text = CorrectionWords.CheckTheseTitle(unsure.Count);
        var checks = unsure.Select(series => new CheckRow(
            series,
            CorrectionWords.CheckLine(series.Title, series.CalendarName, series.Guess),
            [
                .. CorrectionWords.Types.Select(type => new CheckChoice(
                    series,
                    type,
                    CorrectionWords.Name(type),
                    $"{CorrectionWords.Name(type)}, {series.Title}",
                    type == series.Guess ? FontWeights.SemiBold : FontWeights.Normal)),
                new CheckChoice(series, null, CorrectionWords.Hide, $"{CorrectionWords.Hide}, {series.Title}", FontWeights.Normal),
            ])).ToList();
        KeptRows.Fill(CheckRows, checks, row => $"{row.Series}", () => CalendarBar.ShownUndo ?? CalendarLink);

        var hidden = _settings.GetHiddenSeries();
        HiddenPart.Visibility = hidden.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        KeptRows.Fill(
            HiddenRows,
            hidden.Select(series => new HiddenRow(series, CorrectionWords.HiddenLine(series.Title, series.CalendarName))).ToList(),
            row => $"{row.Series}",
            () => CalendarBar.ShownUndo ?? CalendarLink);
    }

    /// <summary>A pick under Check these: it sticks for the whole series, with Undo and Also for N like it.</summary>
    private async void OnCheckPicked(object sender, RoutedEventArgs e)
    {
        var choice = (CheckChoice)((FrameworkElement)sender).DataContext;
        CalendarBar.Changed();
        var (ok, correction) = await Change(() => _settings.CorrectSeries(choice.Series.EventId, choice.Type, choice.Type is null), ShowCalendar);
        if (!ok)
        {
            return;
        }

        if (correction is not null)
        {
            SeriesCorrections.Show(CalendarBar, _settings, correction, choice.Type, RunCorrection, CorrectionsChanged);
        }

        CorrectionsChanged();
    }

    private async void OnShowAgain(object sender, RoutedEventArgs e)
    {
        var row = (HiddenRow)((FrameworkElement)sender).DataContext;
        CalendarBar.Changed();
        var (ok, reply) = await Change(() => _settings.ShowSeriesAgain(row.Series.RuleId), ShowCalendar);
        if (!ok)
        {
            return;
        }

        CalendarBar.Show(reply.Text);
        CorrectionsChanged();
    }

    private async Task<bool> RunCorrection(Action change) => (await Change(() =>
    {
        change();
        return true;
    }, ShowCalendar)).Ok;

    private void CorrectionsChanged()
    {
        Work.Peek(ShowCorrections);
        ShowAfterChanges();
        _changed();
    }
}

/// <summary>
/// What a calendar's own options are set to while they're being changed, bound to the boxes under its row.
/// <see cref="Usually"/> is the place in <see cref="Choices"/>: 0 is Mixed.
/// </summary>
public sealed class CalendarOptionsDraft
{
    private static readonly IReadOnlyList<string> UsuallyChoices = [CorrectionWords.Mixed, .. CorrectionWords.Types.Select(CorrectionWords.Name)];

    public IReadOnlyList<string> Choices => UsuallyChoices;

    public int Usually { get; set; }

    public string Travel { get; set; } = "";

    public bool Reminders { get; set; } = true;

    public bool Leave { get; set; } = true;

    public EventType? UsuallyType => Usually > 0 && Usually <= CorrectionWords.Types.Count ? CorrectionWords.Types[Usually - 1] : null;

    public static CalendarOptionsDraft Of(CalendarOptions options) => new()
    {
        Usually = options.Usually is { } type ? CorrectionWords.Types.ToList().IndexOf(type) + 1 : 0,
        Travel = options.TravelMinutes > 0 ? options.TravelMinutes.ToString(CultureInfo.InvariantCulture) : "",
        Reminders = options.Reminders,
        Leave = options.LeaveAlerts,
    };
}
