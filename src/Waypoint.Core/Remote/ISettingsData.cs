using System.Globalization;
using Waypoint.Core.Background;
using Waypoint.Core.Budget;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Remote;

/// <summary>
/// Email's app ID, as the Settings page shows it. It isn't a secret. The sign-in itself is never shown or sent.
/// </summary>
public sealed record AlertEmailForm(string? ClientId);

/// <summary>
/// The Discord IDs shown on the Settings page. The token itself is never shown or sent back, only whether one is saved.
/// The two forums are where each note and each list gets its own post.
/// </summary>
public sealed record DiscordForm(string? OwnerUserId, string? CaptureChannelId, string? AlertsChannelId, string? BudgetChannelId, bool HasToken, string? NotesForumChannelId = null, string? ListsForumChannelId = null);

/// <summary>
/// The settings that belong to whatever runs reminders: work hours, pay rate, bedtime, classes, Discord, and the
/// calendar links.
/// </summary>
public interface ISettingsData
{
    IReadOnlyList<WeeklyHours> GetWeeklyHours();

    IReadOnlyList<WorkDate> GetWorkDates(DateOnly from);

    int GetCommuteMinutes();

    /// <summary>Null until the user sets one, so nothing is estimated from a made-up rate.</summary>
    decimal? GetHourlyRate();

    /// <summary>The take-home share, days to payday, checking minimum and cushion target in use.</summary>
    MoneyNumbers GetMoneyNumbers();

    /// <summary>The bedtime in use: settings.json with the page's choices laid over it.</summary>
    BedtimeSettings GetBedtime();

    /// <summary>Tonight's plan in a sentence, worked out where reminders run.</summary>
    string DescribeTonight(DateTime now);

    /// <summary>Returns why they weren't saved, or null once they are and reminders use them.</summary>
    string? SetBedtimeChoices(BedtimeChoices choices);

    /// <summary>Turns every bedtime reminder on or off, on the paired devices too.</summary>
    OpReply SetBedtimeReminders(bool on);

    OpReply SetWeeklyHours(IReadOnlyList<string> days, string? hours);

    OpReply RemoveWeeklyHours(IReadOnlyList<string> days);

    OpReply AddWorkShift(DateTime? start, DateTime? end);

    OpReply SetDayOff(DateTime? date);

    OpReply RemoveWorkDate(DateOnly date);

    OpReply SetCommute(string? minutes);

    OpReply SetHourlyRate(decimal? dollars);

    /// <summary>Saves what was typed for one of the money numbers. The reply is an answer when it can't be used.</summary>
    OpReply SetMoneyNumber(MoneyNumber which, string typed);

    DiscordForm GetDiscord();

    /// <summary>Saves the IDs and the token if one was typed, reconnects, and says how it went. A blank token keeps the one there is.</summary>
    string SaveDiscord(DiscordForm form, string? token);

    Task<string> TestDiscordAsync();

    /// <summary>The calendar links, each with its name, host and how its last read went. A link is never sent back.</summary>
    IReadOnlyList<CalendarLinkRow> GetCalendarLinks();

    /// <summary>Adds a pasted calendar link, reading it straight away, and says how it went.</summary>
    Task<string> AddCalendarLinkAsync(string? link);

    string RenameCalendarLink(long id, string? name);

    /// <summary>Removes a calendar and its events at once. <see cref="RestoreCalendarLink"/> is its Undo.</summary>
    string RemoveCalendarLink(long id);

    string RestoreCalendarLink(long id);

    /// <summary>Reads one calendar now, and says how it went.</summary>
    Task<string> RefreshCalendarLinkAsync(long id);

    AlertEmailForm GetAlertEmail();

    /// <summary>Saves email's app ID and uses it straight away, or says why not.</summary>
    string SaveAlertEmail(AlertEmailForm form);

    /// <summary>Takes email's sign-in off this PC, and says what that did.</summary>
    Task<string> DisconnectEmailAsync();

    /// <summary>The regular schedule, in its order. Each entry's Id is its row.</summary>
    IReadOnlyList<ClassMeeting> GetRegularSchedule();

    /// <summary>Adds an entry (Id 0) or changes one, used straight away, or says why not.</summary>
    ScheduleReply SaveRegularEntry(ClassMeeting entry);

    /// <summary>Deletes an entry. <see cref="RestoreRegularEntry"/> is its Undo.</summary>
    ScheduleReply RemoveRegularEntry(long id);

    ScheduleReply RestoreRegularEntry(long id);

    /// <summary>A calendar's own settings, or null when it's gone.</summary>
    CalendarOptions? GetCalendarOptions(long id);

    ScheduleReply SetCalendarOptions(long id, CalendarOptions options);

    /// <summary>Check these: series Waypoint wasn't sure about.</summary>
    IReadOnlyList<UnsureSeries> GetUnsureSeries();

    /// <summary>The Hidden list.</summary>
    IReadOnlyList<HiddenSeries> GetHiddenSeries();

    ScheduleReply ShowSeriesAgain(long ruleId);

    /// <summary>"What is this?" (a type) or Hide this series (hide) for a calendar event's whole series. Null when it's gone.</summary>
    TypeCorrection? CorrectSeries(long eventId, EventType? type, bool hide);

    /// <summary>Also for N like it, after <see cref="CorrectSeries"/>.</summary>
    TypeCorrection CorrectLikeIt(TypeCorrection series);

    void UndoCorrection(TypeCorrection correction);

    /// <summary>"Remind me before" for a calendar event's whole series (minutes, or -1 for the evening before); null takes it away.</summary>
    TypeCorrection? SetRemindBefore(long eventId, int? minutes);

    /// <summary>The series' "Remind me before", or null.</summary>
    int? GetRemindBefore(long eventId);
}

/// <summary>The settings where the worker runs, on this PC.</summary>
public sealed class LocalSettingsData(WaypointDatabase database, WaypointWorker worker) : ISettingsData
{
    public IReadOnlyList<WeeklyHours> GetWeeklyHours() => database.GetWeeklyHours();

    public IReadOnlyList<WorkDate> GetWorkDates(DateOnly from) => database.GetWorkDates(from);

    public int GetCommuteMinutes() => database.GetCommuteMinutes();

    public decimal? GetHourlyRate() => database.GetHourlyRate();

    public MoneyNumbers GetMoneyNumbers() => database.GetMoneyNumbers();

    public BedtimeSettings GetBedtime() => worker.BedtimeSchedule.Settings;

    public string DescribeTonight(DateTime now) => BedtimeRoutine.Describe(database, worker.BedtimeSchedule, now).Text;

    public string? SetBedtimeChoices(BedtimeChoices choices)
    {
        // The form is filled with defaults while settings.json can't be read, and those aren't choices.
        if (worker.SettingsCouldNotBeRead)
        {
            choices = choices.LeavingToFile(database.GetBedtimeChoices(), worker.BedtimeSchedule.Settings);
        }

        if (database.SetBedtimeChoices(choices) is { } problem)
        {
            return problem;
        }

        // Reminders use the new choices straight away, without a restart.
        worker.BedtimeSchedule.Settings = database.GetBedtime(worker.FileBedtime);
        return null;
    }

    public OpReply SetBedtimeReminders(bool on)
    {
        database.SetBedtimeReminders(on);
        worker.BedtimeSchedule.Settings = database.GetBedtime(worker.FileBedtime);
        return new OpReply(on ? "Bedtime reminders are on." : "Bedtime reminders are off.");
    }

    public OpReply SetWeeklyHours(IReadOnlyList<string> days, string? hours) => database.SetWeeklyHours(days, hours);

    public OpReply RemoveWeeklyHours(IReadOnlyList<string> days) => database.RemoveWeeklyHours(days);

    public OpReply AddWorkShift(DateTime? start, DateTime? end) => database.AddWorkShift(start, end);

    public OpReply SetDayOff(DateTime? date) => database.SetDayOff(date);

    public OpReply RemoveWorkDate(DateOnly date) => database.RemoveWorkDate(date);

    public OpReply SetCommute(string? minutes) => database.SetCommute(minutes);

    public OpReply SetHourlyRate(decimal? dollars) => database.SetHourlyRate(dollars);

    public OpReply SetMoneyNumber(MoneyNumber which, string typed) => database.SetMoneyNumber(which, typed);

    public DiscordForm GetDiscord() => new(
        worker.DiscordSettings?.OwnerUserId,
        worker.DiscordSettings?.CaptureChannelId,
        worker.DiscordSettings?.AlertsChannelId,
        worker.DiscordSettings?.BudgetChannelId,
        HasToken: worker.DiscordSettings is not null,
        worker.DiscordSettings?.NotesForumChannelId,
        worker.DiscordSettings?.ListsForumChannelId);

    public string SaveDiscord(DiscordForm form, string? token) =>
        worker.SaveDiscord(form.OwnerUserId, form.CaptureChannelId, form.AlertsChannelId, form.BudgetChannelId, token, form.NotesForumChannelId, form.ListsForumChannelId);

    public Task<string> TestDiscordAsync() => worker.TestDiscordAsync();

    public IReadOnlyList<CalendarLinkRow> GetCalendarLinks() => worker.GetCalendarLinks();

    public Task<string> AddCalendarLinkAsync(string? link) => worker.AddCalendarLinkAsync(link);

    public string RenameCalendarLink(long id, string? name) => worker.RenameCalendarLink(id, name);

    public string RemoveCalendarLink(long id) => worker.RemoveCalendarLink(id);

    public string RestoreCalendarLink(long id) => worker.RestoreCalendarLink(id);

    public Task<string> RefreshCalendarLinkAsync(long id) => worker.RefreshCalendarLinkAsync(id);

    public IReadOnlyList<ClassMeeting> GetRegularSchedule() => worker.GetRegularSchedule();

    public ScheduleReply SaveRegularEntry(ClassMeeting entry) => worker.SaveRegularEntry(entry);

    public ScheduleReply RemoveRegularEntry(long id) => worker.RemoveRegularEntry(id);

    public ScheduleReply RestoreRegularEntry(long id) => worker.RestoreRegularEntry(id);

    public CalendarOptions? GetCalendarOptions(long id) => worker.GetCalendarOptions(id);

    public ScheduleReply SetCalendarOptions(long id, CalendarOptions options) => worker.SetCalendarOptions(id, options);

    public IReadOnlyList<UnsureSeries> GetUnsureSeries() => worker.GetUnsureSeries();

    public IReadOnlyList<HiddenSeries> GetHiddenSeries() => worker.GetHiddenSeries();

    public ScheduleReply ShowSeriesAgain(long ruleId) => worker.ShowSeriesAgain(ruleId);

    public TypeCorrection? CorrectSeries(long eventId, EventType? type, bool hide) => worker.CorrectSeries(eventId, type, hide);

    public TypeCorrection CorrectLikeIt(TypeCorrection series) => worker.CorrectLikeIt(series);

    public void UndoCorrection(TypeCorrection correction) => worker.UndoCorrection(correction);

    public TypeCorrection? SetRemindBefore(long eventId, int? minutes) => worker.SetRemindBefore(eventId, minutes);

    public int? GetRemindBefore(long eventId) => worker.GetRemindBefore(eventId);

    public AlertEmailForm GetAlertEmail() => new(worker.OutlookSettings?.ClientId);

    public string SaveAlertEmail(AlertEmailForm form) => worker.SaveAlertEmail(form.ClientId);

    public Task<string> DisconnectEmailAsync() => worker.DisconnectEmailAsync();
}
