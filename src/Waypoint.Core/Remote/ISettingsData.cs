using System.Globalization;
using Waypoint.Core.Background;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Remote;

/// <summary>
/// Alert email's app ID and the address Tailspin Pay emails are forwarded from, as the Settings page shows them. Neither is
/// a secret. The sign-in itself is never shown or sent.
/// </summary>
public sealed record AlertEmailForm(string? ClientId, string? OwnAddress);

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

    decimal GetHourlyRate();

    /// <summary>The bedtime in use: settings.json with the page's choices laid over it.</summary>
    BedtimeSettings GetBedtime();

    /// <summary>Tonight's plan in a sentence, worked out where reminders run.</summary>
    string DescribeTonight(DateTime now);

    /// <summary>Returns why they weren't saved, or null once they are and reminders use them.</summary>
    string? SetBedtimeChoices(BedtimeChoices choices);

    /// <summary>The classes in use and the term dates: the setup file's, with what the page saved laid over them.</summary>
    ClassesForm GetClasses();

    /// <summary>Saves the whole list of classes and the term dates, uses them straight away, and says how it went.</summary>
    string SaveClasses(ClassesForm form);

    OpReply SetWeeklyHours(IReadOnlyList<string> days, string? hours);

    OpReply RemoveWeeklyHours(IReadOnlyList<string> days);

    OpReply AddWorkShift(DateTime? start, DateTime? end);

    OpReply SetDayOff(DateTime? date);

    OpReply RemoveWorkDate(DateOnly date);

    OpReply SetCommute(string? minutes);

    OpReply SetHourlyRate(decimal? dollars);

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

    /// <summary>Saves alert email's app ID and forwarding address and uses them straight away, or says why not.</summary>
    string SaveAlertEmail(AlertEmailForm form);
}

/// <summary>The settings where the worker runs, on this PC.</summary>
public sealed class LocalSettingsData(WaypointDatabase database, WaypointWorker worker) : ISettingsData
{
    public IReadOnlyList<WeeklyHours> GetWeeklyHours() => database.GetWeeklyHours();

    public IReadOnlyList<WorkDate> GetWorkDates(DateOnly from) => database.GetWorkDates(from);

    public int GetCommuteMinutes() => database.GetCommuteMinutes();

    public decimal GetHourlyRate() => database.GetHourlyRate();

    public BedtimeSettings GetBedtime() => worker.BedtimeSchedule.Settings;

    public string DescribeTonight(DateTime now) => BedtimeRoutine.Describe(database, worker.BedtimeSchedule, now).Text;

    public string? SetBedtimeChoices(BedtimeChoices choices)
    {
        if (database.SetBedtimeChoices(choices) is { } problem)
        {
            return problem;
        }

        // Reminders use the new choices straight away, without a restart.
        worker.BedtimeSchedule.Settings = choices.ApplyTo(worker.FileBedtime);
        return null;
    }

    public ClassesForm GetClasses() => worker.GetClasses();

    public string SaveClasses(ClassesForm form) => worker.SaveClasses(form);

    public OpReply SetWeeklyHours(IReadOnlyList<string> days, string? hours) => database.SetWeeklyHours(days, hours);

    public OpReply RemoveWeeklyHours(IReadOnlyList<string> days) => database.RemoveWeeklyHours(days);

    public OpReply AddWorkShift(DateTime? start, DateTime? end) => database.AddWorkShift(start, end);

    public OpReply SetDayOff(DateTime? date) => database.SetDayOff(date);

    public OpReply RemoveWorkDate(DateOnly date) => database.RemoveWorkDate(date);

    public OpReply SetCommute(string? minutes) => database.SetCommute(minutes);

    public OpReply SetHourlyRate(decimal? dollars) => database.SetHourlyRate(dollars);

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

    public AlertEmailForm GetAlertEmail() => new(worker.OutlookSettings?.ClientId, worker.OutlookSettings?.OwnAddress);

    public string SaveAlertEmail(AlertEmailForm form) => worker.SaveAlertEmail(form.ClientId, form.OwnAddress);
}
