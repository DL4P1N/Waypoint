using System.Globalization;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Background;

/// <summary>The timed checks CheckAlerts runs, other than reminders and held notices.</summary>
public sealed partial class WaypointWorker
{
    private void CheckBedtime()
    {
        var now = _clock();
        if (!BedtimeSchedule.IsQuiet(now))
        {
            foreach (var notice in TakeHeldToSend())
            {
                _ = SendHeldNoticeAsync(notice);
            }
        }

        if (_bedtime.Check(now) is not { } reminder)
        {
            return;
        }

        // A spot saved during tonight's wind-down means the save-your-spot stage has nothing left to ask.
        var spotSaved = BedtimeRoutine.GetStatus(_database, BedtimeSchedule, now)?.Steps.Any(step => step.Label == BedtimeRoutine.SaveProject && step.Done) == true;
        if (BedtimeRoutine.Skips(reminder, spotSaved))
        {
            _host.Changed();
            return;
        }

        var (headline, details) = BedtimeRoutine.Describe(reminder, spotSaved, _database.GetActiveSession(now)?.TaskTitle, BedtimeSchedule.Settings);
        var button = reminder.Task switch
        {
            BedtimeTask.EveningStep => AlertActionKind.EveningStepDone,
            BedtimeTask.WindDownStep => AlertActionKind.WindDownStepDone,
            BedtimeTask.Bed => AlertActionKind.SnoozeBedtime,
            _ => (AlertActionKind?)null,
        };
        // The heads-up is a natural point to bring back something put off earlier, on the card already going out.
        var held = reminder.Task == BedtimeTask.HeadsUp ? TakeAfterThisLine() : default;
        var stepName = BedtimeRoutine.StepName(reminder.Task, BedtimeSchedule.Settings);
        _ = NotifyAsync(headline, held.Line is { } line ? $"{details}\n{line}" : details, bedtimeButton: button, actions: held.Actions, saveSpot: BedtimeRoutine.OffersSaveSpot(reminder, spotSaved), bedtimeLabel: stepName is null ? null : DoneLabel(stepName));
        _host.Changed();
    }


    private void CheckSessionPrompt()
    {
        if (_database.TakeDuePrompt(_clock()) is { } prompt)
        {
            _ = NotifyAsync(prompt.Headline, prompt.Text);
            _host.Changed();
        }
    }

    /// <summary>
    /// Each one is marked as it goes out, so a wait only checks in once. Bought it and Let it go are on the card, since
    /// typing only works in the capture channel. They wait out the quiet part of the night, buttons and all.
    /// </summary>
    private void CheckWaitList()
    {
        var now = _clock();
        if (BedtimeSchedule.IsQuiet(now))
        {
            return;
        }

        foreach (var item in _database.TakeWaitCheckIns(now))
        {
            var why = item.Reason is { } reason ? $"You wanted it: {reason}\n" : "";
            var id = item.Id.ToString(CultureInfo.InvariantCulture);
            _ = NotifyAsync($"Wait's over: {item.Description}", $"{why}Price: {Briefing.Money(item.PriceCents)}\nStill want it?", CardTone.Money, toBudgetChannel: true,
                actions: [new CardAction("Bought it", WaitBought + id), new CardAction("Let it go", WaitSkip + id, ButtonRole.Skip)]);
        }
    }

    private void CheckPayCalendar()
    {
        if (_database.TakePayCalendarNotice(DateOnly.FromDateTime(_clock())) is { } notice)
        {
            _ = NotifyAsync("Pay calendar", notice, CardTone.Money, toBudgetChannel: true, canWait: true);
        }
    }

    /// <summary>
    /// How late a briefing may still come, when the PC was off at its time: until 2 PM, or for as long after a later
    /// time as that is after the usual one, within the day.
    /// </summary>
    private TimeOnly BriefingEnds
    {
        get
        {
            var ends = _briefingTime.Add(BriefingCutoff - DefaultBriefingTime, out var daysOver);
            return daysOver > 0 ? TimeOnly.MaxValue : ends > BriefingCutoff ? ends : BriefingCutoff;
        }
    }

    private void CheckBriefing()
    {
        var now = _clock();
        var time = TimeOnly.FromDateTime(now);
        var today = DateOnly.FromDateTime(now).ToString("O", CultureInfo.InvariantCulture);
        if (BedtimeSchedule.IsQuiet(now) || time < _briefingTime || time > BriefingEnds || _database.GetPreference(LastBriefingKey) == today)
        {
            return;
        }

        // Built before it's marked sent, so one that fails partway is tried again on the next check instead of
        // leaving the day without one. Marking it and taking the held item are one write, then it goes out, so it
        // can't go out twice.
        var safeToSpend = _database.GetSafeToSpend(DateOnly.FromDateTime(now));
        var attention = BudgetReport.Attention(_database.GetBudgetReport(DateOnly.FromDateTime(now)));
        var open = _database.GetOpenItems();
        var study = StudyWindows.ForToday(now, open, Schedule, WorkShift.Around(DateOnly.FromDateTime(now), _database.GetShifts), BedtimeSchedule)?.Line;
        var body = Briefing.Build(now, open, Schedule, safeToSpend, _database.GetStaleBalances(DateOnly.FromDateTime(now)));
        var held = _database.InOneWrite(write =>
        {
            write.SetPreference(LastBriefingKey, today);
            return TakeAfterThisLine(write);
        });
        var briefing = string.Join("\n", new[] { body, study, held.Line }.OfType<string>().Concat(attention));

        // One ping a morning. Safe to spend is already a line in it, and the Budget view keeps the number too.
        _ = NotifyAsync("Today", briefing, actions: held.Actions);
    }

    /// <summary>Sunday evening, or Monday morning if the PC was off for it.</summary>
    private void CheckWeeklyReset()
    {
        var now = _clock();
        var time = TimeOnly.FromDateTime(now);
        var today = DateOnly.FromDateTime(now);
        var isDue = (today.DayOfWeek == DayOfWeek.Sunday && time >= _weeklyResetTime)
            || (today.DayOfWeek == DayOfWeek.Monday && time < WeeklyResetCutoff);
        var week = (today.DayOfWeek == DayOfWeek.Monday ? today.AddDays(-1) : today).ToString("O", CultureInfo.InvariantCulture);
        if (BedtimeSchedule.IsQuiet(now) || !isDue || _database.GetPreference(LastWeeklyResetKey) == week)
        {
            return;
        }

        // Built before it's marked sent, so one that fails partway is tried again on the next check, and marked
        // before it goes out, so it can't go out twice.
        var attention = BudgetReport.Attention(_database.GetBudgetReport(today));
        var review = _database.GetSpendingReview(today).Rows.Take(ReviewLinesInReset).Select(row => row.Label);
        var reset = string.Join("\n", new[] { Briefing.BuildWeek(now, _database.GetOpenItems()) }.Concat(attention).Concat(review));
        _database.SetPreference(LastWeeklyResetKey, week);
        _host.ShowWeeklyReset(reset);
        _ = NotifyAsync("Your week", reset);
    }

    private const string BackupProblemToldKey = "backup_problem_told";
    private const string BackupFailingKey = "backup_failing";
    private static readonly TimeSpan BackupRetry = TimeSpan.FromHours(1);
    private const int BackupLateAfterDays = 3;

    /// <summary>
    /// Once a day. One that fails is logged and tried again an hour later. When they keep failing until the newest copy
    /// is days old, or the data itself turns out to be damaged, it's said here once, until a backup works again. A
    /// failure is noted in the database, so one in an earlier run counts: a copy that's only open a short while at a time
    /// never gets as far as a second try.
    /// </summary>
    private void CheckBackup()
    {
        var now = _clock();
        var today = DateOnly.FromDateTime(now);
        if (_backupCheckedOn == today || (_backupFailedAt is { } failed && now >= failed && now - failed < BackupRetry))
        {
            return;
        }

        try
        {
            _database.BackUpIfDue(now);
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            // Said by this PC itself, never on Discord: it's this copy's own backup, whichever one sends the alerts.
            // One failure alone is often another program holding the file for a moment.
            var failedBefore = _database.GetPreference(BackupFailingKey) == "1";
            // If even that can't be written, as on a full disk, it's no passing hold on a file.
            var noted = TrySetPreference(BackupFailingKey, "1");
            var problem = exception is BackupDamagedException
                ? $"{exception.Message} To go back to one from before the damage, choose Restore a backup... in the tray menu."
                : failedBefore || !noted ? LateBackup(today, exception) : null;
            _backupFailedAt = now;
            if (problem is not null && !BedtimeSchedule.IsQuiet(now) && !_backupProblemSaid && _database.GetPreference(BackupProblemToldKey) != "1")
            {
                _host.ShowBackupProblem(problem);
                _backupProblemSaid = true;
                TrySetPreference(BackupProblemToldKey, "1");
            }

            throw;
        }

        _backupCheckedOn = today;
        _backupFailedAt = null;
        _backupProblemSaid = false;
        foreach (var key in new[] { BackupProblemToldKey, BackupFailingKey })
        {
            if (_database.GetPreference(key) == "1")
            {
                _database.SetPreference(key, "0");
            }
        }
    }

    /// <summary>False when it couldn't be written. For notes about a problem, which mustn't hide the problem itself.</summary>
    private bool TrySetPreference(string key, string value)
    {
        try
        {
            _database.SetPreference(key, value);
            return true;
        }
        catch (Microsoft.Data.Sqlite.SqliteException)
        {
            return false;
        }
    }

    /// <summary>What to say once the newest daily copy is days old, or null while there's a recent one.</summary>
    private string? LateBackup(DateOnly today, Exception exception)
    {
        DateOnly? newest;
        try
        {
            newest = _database.GetBackups().FirstOrDefault(backup => !backup.KeptApart) is { } backup ? DateOnly.FromDateTime(backup.At) : null;
        }
        catch (Exception unread) when (unread is IOException or UnauthorizedAccessException)
        {
            newest = null;
        }

        if (newest is { } day && today.DayNumber - day.DayNumber <= BackupLateAfterDays)
        {
            return null;
        }

        var last = newest is { } at ? $"The newest backup is from {at.ToString("dddd, MMM d", CultureInfo.InvariantCulture)}, and new ones aren't working." : "Waypoint can't make its daily backup.";
        return $"{last} {PlainProblem.Describe(exception)} Check the backups folder in Waypoint's data folder, then choose Back up now in the tray menu.";
    }

}
