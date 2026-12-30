using Waypoint.Core.Background;
using Waypoint.Core.Budget;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.App.Tests;

/// <summary>
/// Settings with nothing in them, for opening the Settings page without a worker. Reads come back empty, and a change
/// says it wasn't saved, so only what this PC keeps itself, such as the theme, really changes.
/// </summary>
internal sealed class EmptySettings : ISettingsData
{
    public const string NotSaved = "Not saved in this test.";

    /// <summary>The work hours read back, so a test can fill the rows without a worker.</summary>
    public IReadOnlyList<WeeklyHours> Weekly { get; init; } = [];

    public IReadOnlyList<WorkDate> Dates { get; init; } = [];

    public decimal Rate { get; init; }

    public string Tonight { get; init; } = "";

    public IReadOnlyList<WeeklyHours> GetWeeklyHours() => Weekly;

    public IReadOnlyList<WorkDate> GetWorkDates(DateOnly from) => Dates;

    public int GetCommuteMinutes() => 0;

    public decimal? GetHourlyRate() => Rate;

    public MoneyNumbers GetMoneyNumbers() => MoneyNumbers.Usual;

    public BedtimeSettings GetBedtime() => new();

    public string DescribeTonight(DateTime now) => Tonight;

    public string? SetBedtimeChoices(BedtimeChoices choices) => NotSaved;

    public OpReply SetBedtimeReminders(bool on) => new(NotSaved, true);

    public OpReply SetWeeklyHours(IReadOnlyList<string> days, string? hours) => new(NotSaved);

    public OpReply RemoveWeeklyHours(IReadOnlyList<string> days) => new(NotSaved);

    public OpReply AddWorkShift(DateTime? start, DateTime? end) => new(NotSaved);

    public OpReply SetDayOff(DateTime? date) => new(NotSaved);

    public OpReply RemoveWorkDate(DateOnly date) => new(NotSaved);

    public OpReply SetCommute(string? minutes) => new(NotSaved);

    public OpReply SetHourlyRate(decimal? dollars) => new(NotSaved);

    public OpReply SetMoneyNumber(MoneyNumber which, string typed) => new(NotSaved);

    public DiscordForm GetDiscord() => new(null, null, null, null, false);

    public string SaveDiscord(DiscordForm form, string? token) => NotSaved;

    public Task<string> TestDiscordAsync() => Task.FromResult(NotSaved);

    public IReadOnlyList<CalendarLinkRow> GetCalendarLinks() => [];

    public Task<string> AddCalendarLinkAsync(string? link) => Task.FromResult(NotSaved);

    public string RenameCalendarLink(long id, string? name) => NotSaved;

    public string RemoveCalendarLink(long id) => NotSaved;

    public string RestoreCalendarLink(long id) => NotSaved;

    public Task<string> RefreshCalendarLinkAsync(long id) => Task.FromResult(NotSaved);

    public AlertEmailForm GetAlertEmail() => new(null);

    public string SaveAlertEmail(AlertEmailForm form) => NotSaved;

    public Task<string> DisconnectEmailAsync() => Task.FromResult(NotSaved);

    public IReadOnlyList<ClassMeeting> GetRegularSchedule() => [];

    public ScheduleReply SaveRegularEntry(ClassMeeting entry) => new(NotSaved, false);

    public ScheduleReply RemoveRegularEntry(long id) => new(NotSaved, false);

    public ScheduleReply RestoreRegularEntry(long id) => new(NotSaved, false);

    public CalendarOptions? GetCalendarOptions(long id) => null;

    public ScheduleReply SetCalendarOptions(long id, CalendarOptions options) => new(NotSaved, false);

    public IReadOnlyList<UnsureSeries> GetUnsureSeries() => [];

    public IReadOnlyList<HiddenSeries> GetHiddenSeries() => [];

    public ScheduleReply ShowSeriesAgain(long ruleId) => new(NotSaved, false);

    public TypeCorrection? CorrectSeries(long eventId, EventType? type, bool hide) => null;

    public TypeCorrection CorrectLikeIt(TypeCorrection series) => series;

    public void UndoCorrection(TypeCorrection correction)
    {
    }

    public TypeCorrection? SetRemindBefore(long eventId, int? minutes) => null;

    public int? GetRemindBefore(long eventId) => null;
}
