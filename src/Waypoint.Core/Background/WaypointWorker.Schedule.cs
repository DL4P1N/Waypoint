using Waypoint.Core.Calendar;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Background;

/// <summary>A calendar's own settings (docs/design/general-calendar-plan.md 2.4). <see cref="Usually"/> null is "Mixed".</summary>
public sealed record CalendarOptions(EventType? Usually, int TravelMinutes, bool Reminders, bool LeaveAlerts);

/// <summary>What a change said, and whether it was made.</summary>
public sealed record ScheduleReply(string Text, bool Ok);

/// <summary>
/// The regular schedule, each calendar's own settings, and corrections to calendar event types, as Settings and the
/// To do and Week rows use them. Every change is used straight away: the schedule in place, and calendars that need a
/// fresh read are read again now.
/// </summary>
public sealed partial class WaypointWorker
{
    /// <summary>The regular schedule's entries, in their order, with their ids.</summary>
    public IReadOnlyList<ClassMeeting> GetRegularSchedule() => _database.GetRegularSchedule();

    /// <summary>Adds an entry (<see cref="ClassMeeting.Id"/> 0) or changes one, or says why it can't.</summary>
    public ScheduleReply SaveRegularEntry(ClassMeeting entry)
    {
        var others = _database.GetRegularSchedule().Count(other => other.Id != entry.Id);
        var travel = entry.TravelMinutes.ToString(System.Globalization.CultureInfo.InvariantCulture);
        if (RegularSchedule.Problem(entry.Course, entry.Days, entry.Start, entry.End, travel, entry.StartsOn, entry.EndsOn, others) is { } problem)
        {
            return new ScheduleReply(problem, false);
        }

        var clean = entry with
        {
            Course = entry.Course.Trim(),
            Room = entry.Room?.Trim() ?? "",
            LeaveAlerts = RegularSchedule.OffersLeave(entry.Type) && entry.LeaveAlerts,
        };
        if (entry.Id == 0)
        {
            _database.AddRegularEntry(clean, _clock());
        }
        else if (!_database.UpdateRegularEntry(clean))
        {
            return new ScheduleReply("That isn't in your schedule anymore.", false);
        }

        ScheduleChanged();
        return new ScheduleReply(RegularSchedule.Saved(_database.GetRegularSchedule().Count), true);
    }

    /// <summary>Deletes an entry. <see cref="RestoreRegularEntry"/> is its Undo.</summary>
    public ScheduleReply RemoveRegularEntry(long id)
    {
        var entry = _database.GetRegularSchedule().FirstOrDefault(found => found.Id == id);
        if (entry is null || !_database.RemoveRegularEntry(id, _clock()))
        {
            return new ScheduleReply("That isn't in your schedule anymore.", false);
        }

        ScheduleChanged();
        return new ScheduleReply(RegularSchedule.Deleted(entry.Course), true);
    }

    public ScheduleReply RestoreRegularEntry(long id)
    {
        if (!_database.RestoreRegularEntry(id))
        {
            return new ScheduleReply("There's nothing to put back.", false);
        }

        ScheduleChanged();
        return new ScheduleReply(RegularSchedule.Saved(_database.GetRegularSchedule().Count), true);
    }

    /// <summary>
    /// Uses the regular schedule as it is in the database now, in place, so bedtime, Time to leave, Week and the
    /// briefing follow it without a restart. Call after the phone's changes come in too. The calendars' appointments
    /// have their reminders planned again, since an entry with Time to leave takes the place of the one before it starts.
    /// </summary>
    public void ScheduleChanged()
    {
        Schedule.Use(RegularSchedule.ToSchedule(_database.GetRegularSchedule(), FileSchedule));
        _database.ScheduleCourses = ScheduleCourseNames(Schedule);
        _database.RegularScheduleChanged();
        _host.Changed();
        _ = Tracked(() =>
        {
            _database.PlanCalendarReminders(_clock(), Schedule);
            return Task.CompletedTask;
        });
    }

    /// <summary>Class entries are groups, as classes were: their names make To do filters.</summary>
    internal static List<string> ScheduleCourseNames(ClassSchedule schedule) =>
        schedule.Meetings.Where(meeting => meeting.Type == EventType.Class).Select(meeting => meeting.Course).ToList();

    /// <summary>A calendar's own settings, as Settings shows them.</summary>
    public CalendarOptions? GetCalendarOptions(long id) =>
        _database.GetCalendar(id) is { RemovedAt: null } calendar
            ? new CalendarOptions(calendar.Usually, calendar.TravelMinutes, calendar.Reminders, calendar.LeaveAlerts)
            : null;

    /// <summary>Saves a calendar's own settings, used straight away, or says why they weren't saved.</summary>
    public ScheduleReply SetCalendarOptions(long id, CalendarOptions options)
    {
        if (options.TravelMinutes is < 0 or > ClassSetup.MaxTravelMinutes)
        {
            return new ScheduleReply(CorrectionWords.TravelProblem, false);
        }

        if (_database.GetCalendar(id) is not { RemovedAt: null } calendar
            || !_database.SetCalendarOptions(id, options.Usually, options.TravelMinutes, options.Reminders, options.LeaveAlerts))
        {
            return new ScheduleReply("That calendar isn't here anymore.", false);
        }

        CalendarsNeedWork();
        return new ScheduleReply(CorrectionWords.OptionsSaved(calendar.Name), true);
    }

    /// <summary>"What is this?" or Hide this series on a calendar row, for its whole series.</summary>
    public TypeCorrection? CorrectSeries(long eventId, EventType? type, bool hide)
    {
        var correction = _database.CorrectSeries(eventId, type, hide, _clock());
        if (correction is not null)
        {
            CalendarsNeedWork();
        }

        return correction;
    }

    /// <summary>Also for N like it, after <see cref="CorrectSeries"/>.</summary>
    public TypeCorrection CorrectLikeIt(TypeCorrection series)
    {
        var correction = _database.CorrectLikeIt(series, _clock());
        CalendarsNeedWork();
        return correction;
    }

    /// <summary>"Remind me before" on a calendar row, for its whole series; null takes it away.</summary>
    public TypeCorrection? SetRemindBefore(long eventId, int? minutes)
    {
        var correction = _database.SetRemindBefore(eventId, minutes, _clock());
        if (correction is not null)
        {
            CalendarsNeedWork();
        }

        return correction;
    }

    public int? GetRemindBefore(long eventId) => _database.GetRemindBefore(eventId);

    public void UndoCorrection(TypeCorrection correction)
    {
        _database.UndoCorrection(correction, _clock());
        CalendarsNeedWork();
    }

    /// <summary>Check these: series Waypoint wasn't sure about.</summary>
    public IReadOnlyList<UnsureSeries> GetUnsureSeries() => _database.GetUnsureSeries(DateOnly.FromDateTime(_clock()));

    public IReadOnlyList<HiddenSeries> GetHiddenSeries() => _database.GetHiddenSeries();

    /// <summary>Show again on the Hidden list. Says what came back.</summary>
    public ScheduleReply ShowSeriesAgain(long ruleId)
    {
        if (_database.ShowSeriesAgain(ruleId, _clock()) is not { } title)
        {
            return new ScheduleReply("That isn't hidden anymore.", false);
        }

        CalendarsNeedWork();
        return new ScheduleReply(CorrectionWords.ShowsAgain(title), true);
    }

    /// <summary>
    /// After the phone's changes to calendars and their corrections come in: the corrections apply to this PC's events
    /// straight away, reminders are planned again, and each calendar is read afresh so every type is worked out again.
    /// </summary>
    public void CalendarRulesArrived(IEnumerable<long> calendarIds)
    {
        foreach (var id in calendarIds.Distinct())
        {
            _database.CalendarOptionsChanged(id);
            _database.ApplyTypeRules(id);
            _database.AskToReadAgain(id);
        }

        CalendarsNeedWork();
    }

    /// <summary>Plans reminders again with what changed, and reads now any calendar that asked to be read again.</summary>
    private void CalendarsNeedWork()
    {
        _host.Changed();
        _ = Tracked(() =>
        {
            _database.PlanCalendarReminders(_clock(), Schedule);
            return Task.CompletedTask;
        });
        if (SyncsCalendar)
        {
            _ = SyncCalendarAsync();
        }
    }
}
