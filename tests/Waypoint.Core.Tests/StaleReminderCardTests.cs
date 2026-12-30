using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// A card that's been up a while holds its reminder's id, and ids are used again once a reminder is gone. So an
/// answer on an old card only touches the reminder it was shown for, never a later one that got the same id.
/// </summary>
public sealed class StaleReminderCardTests : IDisposable
{
    private readonly DateOnly Today = DateOnly.FromDateTime(DateTime.Now);
    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-stale-card-{Guid.NewGuid()}.db");
    private readonly WaypointDatabase _database;

    public StaleReminderCardTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    private static DateTime At(DateOnly day, int hour, int minute) => day.ToDateTime(new TimeOnly(hour, minute));

    private StoredItem StoreNightly(string title, bool dose)
    {
        _database.CompleteCapture(_database.AddCapture(title), [new SortedItem(ItemKind.Reminder, title, Today, null, new TimeOnly(22, 0), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: dose)]);
        return _database.GetOpenItems().Single(item => item.Title == title);
    }

    private DueReminder CardFor(StoredItem item, DateTime at) => Assert.Single(_database.GetDueReminders(at), due => due.Item.Source == item.Source && due.Item.Id == item.Id);

    /// <summary>Tonight's card is left up, and the reminder moves on to tomorrow night's, which gets the same id.</summary>
    private (StoredItem Item, DueReminder Old, DueReminder Next) MovedOnUnderTheCard(bool dose)
    {
        var item = StoreNightly("Made up night pill", dose);
        var old = CardFor(item, At(Today, 22, 0));
        if (dose)
        {
            _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));
        }
        else
        {
            _database.SettleSentReminder(old, At(Today, 22, 0));
        }

        var next = CardFor(item, At(Today.AddDays(1), 22, 0));
        Assert.Equal(old.Id, next.Id);
        Assert.NotEqual(old.RemindAt, next.RemindAt);
        return (item, old, next);
    }

    [Fact]
    public void Took_it_on_last_nights_card_keeps_tonights_reminder()
    {
        var (item, old, next) = MovedOnUnderTheCard(dose: true);

        Assert.Equal(Today, old.DoseDay);
        _database.AnswerDose(item.Id, Today, DoseAnswer.Took, At(Today.AddDays(1), 0, 5), old);

        Assert.Equal(Today, Assert.Single(Assert.Single(_database.GetDoses()).Taken).DueOn);
        Assert.Equal(next.RemindAt, CardFor(item, At(Today.AddDays(1), 22, 0)).RemindAt);
    }

    [Theory]
    [InlineData(DoseAnswer.Skip)]
    [InlineData(DoseAnswer.NotNow)]
    public void Any_other_answer_on_last_nights_dose_card_keeps_tonights_reminder(DoseAnswer answer)
    {
        var (item, old, next) = MovedOnUnderTheCard(dose: true);

        _database.AnswerDose(item.Id, Today, answer, At(Today.AddDays(1), 0, 5), old);

        // Not now, five minutes past midnight, brings last night's card back once. Tonight's own is as it was either way.
        var due = _database.GetDueReminders(At(Today.AddDays(1), 22, 0)).Where(reminder => reminder.Item.Id == item.Id).ToList();
        Assert.Equal(next.RemindAt, Assert.Single(due, reminder => !reminder.IsFollowUp).RemindAt);
        DateOnly?[] back = answer == DoseAnswer.NotNow ? [Today] : [];
        Assert.Equal(back, due.Where(reminder => reminder.IsFollowUp).Select(reminder => reminder.DoseDay).ToArray());
    }

    [Fact]
    public void Got_it_on_an_old_card_keeps_the_next_reminder()
    {
        var (item, old, next) = MovedOnUnderTheCard(dose: false);

        _database.DismissReminder(old);

        Assert.Equal(next.RemindAt, CardFor(item, At(Today.AddDays(1), 22, 0)).RemindAt);
    }

    [Fact]
    public void Not_now_on_an_old_card_doesnt_move_the_next_reminder()
    {
        var (item, old, next) = MovedOnUnderTheCard(dose: false);

        _database.NotNowReminder(old, At(Today, 22, 30));

        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 12, 0)), due => due.Item.Id == item.Id);
        var still = CardFor(item, At(Today.AddDays(1), 22, 0));
        Assert.Equal(next.RemindAt, still.RemindAt);
        Assert.False(still.IsFollowUp);
    }

    [Fact]
    public void Ten_more_minutes_on_an_old_card_doesnt_move_the_next_reminder()
    {
        var (item, old, next) = MovedOnUnderTheCard(dose: false);

        _database.FollowUpReminder(old, At(Today, 22, 30));

        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 12, 0)), due => due.Item.Id == item.Id);
        var still = CardFor(item, At(Today.AddDays(1), 22, 0));
        Assert.Equal(next.RemindAt, still.RemindAt);
        Assert.False(still.IsFollowUp);
    }

    [Fact]
    public void An_old_card_for_one_calendar_deadline_never_clears_anothers_nudge()
    {
        var day = Today.AddDays(2);
        var far = At(day, 23, 0);
        _database.ReplaceCalendarEvents([new CalendarEvent("made-up-lab", "Made up lab report", "CS 101", day, null)]);
        var lab = _database.GetOpenItems().Single(item => item.Source == ItemSource.Calendar);
        _database.SaveStandInNudges([new EventNudges(lab.Id, [new PlannedReminder(At(Today.AddDays(1), 19, 0), null)])]);
        var old = CardFor(lab, far);

        // The lab report's nudges are turned off from To do, which clears this one, and a quiz arrives whose nudge gets its id.
        _database.SkipNudges(lab.Id);
        _database.ReplaceCalendarEvents([
            new CalendarEvent("made-up-lab", "Made up lab report", "CS 101", day, null),
            new CalendarEvent("made-up-quiz", "Made up quiz", "CS 101", day, null)]);
        var quiz = _database.GetOpenItems().Single(item => item.Source == ItemSource.Calendar && item.Title == "Made up quiz");
        _database.SaveStandInNudges([new EventNudges(quiz.Id, [new PlannedReminder(At(Today.AddDays(1), 18, 0), null)])]);
        var before = CardFor(quiz, far);
        Assert.Equal(old.Id, before.Id);

        _database.NotNowReminder(old, At(Today.AddDays(1), 19, 5));
        Assert.Equal(before, CardFor(quiz, far));

        _database.DismissReminder(old);
        Assert.Equal(before, CardFor(quiz, far));
    }
}
