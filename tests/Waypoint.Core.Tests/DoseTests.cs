using System.Net;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>Dose reminders: Took it kept once for its day from any card, local "did I take it?" answers, and pruning.</summary>
public sealed class DoseTests : IDisposable
{
    // Read once per test rather than once per run, so a run that goes past midnight still sees one day in each test.
    private readonly DateOnly Today = DateOnly.FromDateTime(DateTime.Now);

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-doses-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;

    public DoseTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        TempFolders.Delete(_folder);
    }

    private static DateTime At(DateOnly day, int hour, int minute) => day.ToDateTime(new TimeOnly(hour, minute));

    private StoredItem StoreDose(string title, DateOnly? day = null, TimeOnly? time = null, bool dose = true)
    {
        _database.CompleteCapture(_database.AddCapture(title), [new SortedItem(ItemKind.Reminder, title, day ?? Today, null, time ?? new TimeOnly(8, 0), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: dose)]);
        return _database.GetOpenItems().Single(item => item.Title == title);
    }

    private StoredItem Reload(StoredItem item) => _database.GetOpenItems().Single(open => open.Id == item.Id);

    private sealed class CountingSorter : ICaptureSorter
    {
        public int Calls { get; private set; }

        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default)
        {
            Calls++;
            return Task.FromResult<CaptureResult?>(new CaptureResult([], Answer: "from the sorter"));
        }
    }

    private async Task<(string? Answer, int SorterCalls)> Ask(string text, DateTime now)
    {
        var sorter = new CountingSorter();
        CaptureOutcome? outcome = null;
        var service = new CaptureService(_database, sorter, clock: () => now);
        service.Sorted += result => outcome = result;
        service.Capture(text);
        await service.ProcessPendingAsync();
        return (outcome?.Answer, sorter.Calls);
    }

    [Fact]
    public void A_repeating_medicine_reminder_is_sorted_into_a_dose()
    {
        var items = SortedItemParser.Parse("""
            {"items": [
                {"kind": "reminder", "title": "Take vitamin D", "due_date": "2026-11-18", "due_time": "09:00", "amount_cents": null,
                 "recurrence": {"unit": "day", "interval": 1}, "dose": true},
                {"kind": "reminder", "title": "Water the plants", "due_date": "2026-11-18", "amount_cents": null,
                 "recurrence": {"unit": "day", "interval": 1}, "dose": false}
            ]}
            """);

        Assert.True(items[0].Dose);
        Assert.False(items[1].Dose);
        Assert.Contains("Set dose true", AiSorter.SystemPrompt);
    }

    [Fact]
    public void Only_a_repeating_reminder_is_stored_as_a_dose_and_it_never_nags()
    {
        _database.CompleteCapture(_database.AddCapture("x"),
        [
            new SortedItem(ItemKind.Reminder, "Allergy pill", Today, null, new TimeOnly(22, 0), RepeatMinutes: 30, Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true),
            new SortedItem(ItemKind.Reminder, "Pick up the prescription", Today, null, new TimeOnly(15, 0), Dose: true),
        ]);

        var open = _database.GetOpenItems();
        Assert.True(open.Single(item => item.Title == "Allergy pill").Dose);
        Assert.False(open.Single(item => item.Title == "Pick up the prescription").Dose);
        Assert.Equal("Allergy pill", Assert.Single(_database.GetDoses()).Item.Title);
        Assert.All(_database.GetDueReminders(At(Today, 23, 0)).Where(due => due.Item.Title == "Allergy pill"), due => Assert.Null(due.RepeatMinutes));
    }

    [Fact]
    public void Took_it_just_after_midnight_counts_for_the_night_before_while_tonights_is_still_ahead()
    {
        var yesterday = Today.AddDays(-1);
        var dose = StoreDose("Made up allergy pill", yesterday, new TimeOnly(22, 0));
        var justAfterMidnight = At(Today, 0, 20);
        _database.MoveOnPastDoses(justAfterMidnight);
        Assert.Equal(Today, Reload(dose).DueDate);

        var reply = _database.TakeDose(Reload(dose), justAfterMidnight);

        Assert.True(reply.Recorded);
        Assert.Equal(Today, Reload(dose).DueDate);
        Assert.Equal(new DoseTaken(yesterday, justAfterMidnight), Assert.Single(Assert.Single(_database.GetDoses()).Taken));
        Assert.Contains(_database.GetHistory(), entry => entry.ItemId == dose.Id && entry.Action == HistoryAction.Done && entry.DueDate == yesterday);

        // Tonight's is still to take.
        Assert.True(_database.TakeDose(Reload(dose), At(Today, 22, 5)).Recorded);
        Assert.Equal(Today.AddDays(1), Reload(dose).DueDate);
    }

    [Fact]
    public async Task Did_I_take_it_after_a_late_Took_it_never_says_not_marked_today()
    {
        var yesterday = Today.AddDays(-1);
        var dose = StoreDose("Made up allergy pill", yesterday, new TimeOnly(22, 0));
        _database.MoveOnPastDoses(At(Today, 0, 2));
        Assert.True(_database.TakeDose(Reload(dose), At(Today, 0, 20)).Recorded);

        // Ten minutes later, the question is still about last night's.
        Assert.Equal("Yes, at 12:20 AM today, for yesterday's dose.", (await Ask("did I take my allergy pill?", At(Today, 0, 30))).Answer);
        // The next afternoon the mark made today still comes first, and tonight's is said to be open.
        Assert.Equal("Marked at 12:20 AM today, for yesterday's dose. Today's isn't marked.", (await Ask("did I take my allergy pill?", At(Today, 15, 0))).Answer);
        Assert.Equal("Last marked today at 12:20 AM, for yesterday's dose.", (await Ask("when did I last take my allergy pill?", At(Today, 15, 0))).Answer);

        // Tonight's on time, asked before and after the next midnight.
        Assert.True(_database.TakeDose(Reload(dose), At(Today, 22, 5)).Recorded);
        var tomorrow = Today.AddDays(1);
        Assert.Equal("Yes, at 10:05 PM today.", (await Ask("did I take my allergy pill?", At(Today, 23, 50))).Answer);
        Assert.Equal("Yes, at 10:05 PM yesterday.", (await Ask("did I take my allergy pill?", At(tomorrow, 0, 30))).Answer);
        Assert.Equal("Not marked today. Last marked yesterday at 10:05 PM.", (await Ask("did I take my allergy pill?", At(tomorrow, 15, 0))).Answer);
    }

    [Fact]
    public void A_second_Took_it_just_after_midnight_changes_nothing_and_leaves_tonights_dose()
    {
        var yesterday = Today.AddDays(-1);
        var dose = StoreDose("Made up allergy pill", yesterday, new TimeOnly(22, 0));
        _database.MoveOnPastDoses(At(Today, 0, 20));
        Assert.True(_database.TakeDose(Reload(dose), At(Today, 0, 40)).Recorded);

        var again = _database.TakeDose(Reload(dose), At(Today, 0, 41));

        Assert.False(again.Recorded);
        Assert.Equal("Already marked taken at 12:40 AM, for yesterday's dose.", again.Text);
        Assert.Equal(new DoseTaken(yesterday, At(Today, 0, 40)), Assert.Single(Assert.Single(_database.GetDoses()).Taken));
        Assert.Equal(Today, Reload(dose).DueDate);
        Assert.Contains(_database.GetDueReminders(At(Today, 22, 0)), due => due.Item.Id == dose.Id);
        Assert.True(_database.TakeDose(Reload(dose), At(Today, 22, 5)).Recorded);
    }

    [Fact]
    public void Took_it_just_after_midnight_when_last_nights_was_taken_on_time_leaves_tonights_dose()
    {
        var yesterday = Today.AddDays(-1);
        var dose = StoreDose("Made up allergy pill", yesterday, new TimeOnly(22, 0));
        Assert.True(_database.TakeDose(dose, At(yesterday, 22, 5)).Recorded);
        Assert.Equal(Today, Reload(dose).DueDate);

        var again = _database.TakeDose(Reload(dose), At(Today, 0, 40));

        Assert.False(again.Recorded);
        Assert.Equal(new DoseTaken(yesterday, At(yesterday, 22, 5)), Assert.Single(Assert.Single(_database.GetDoses()).Taken));
        Assert.Equal(Today, Reload(dose).DueDate);
        Assert.Contains(_database.GetDueReminders(At(Today, 22, 0)), due => due.Item.Id == dose.Id);
    }

    [Theory]
    [InlineData(3, 59, true)]
    [InlineData(4, 0, false)]
    public void The_late_window_ends_six_hours_after_the_dose_went_by_as_on_the_phone(int hour, int minute, bool countsForYesterday)
    {
        var yesterday = Today.AddDays(-1);
        var dose = StoreDose("Made up late pill", yesterday, new TimeOnly(22, 0));
        var now = At(Today, hour, minute);
        _database.MoveOnPastDoses(now);

        Assert.True(_database.TakeDose(Reload(dose), now).Recorded);

        Assert.Equal(countsForYesterday ? yesterday : Today, Assert.Single(Assert.Single(_database.GetDoses()).Taken).DueOn);
    }

    [Fact]
    public void Took_it_long_after_a_missed_dose_counts_for_today()
    {
        var yesterday = Today.AddDays(-1);
        var dose = StoreDose("Made up evening pill", yesterday, new TimeOnly(22, 0));
        var morning = At(Today, 9, 0);
        _database.MoveOnPastDoses(morning);

        Assert.True(_database.TakeDose(Reload(dose), morning).Recorded);

        Assert.Equal(new DoseTaken(Today, morning), Assert.Single(Assert.Single(_database.GetDoses()).Taken));
        Assert.Equal(Today.AddDays(1), Reload(dose).DueDate);
    }

    [Fact]
    public void Took_it_late_in_the_evening_counts_for_the_dose_due_just_after_midnight()
    {
        // 12:30 AM every day. Today's was marked on time, so the dose is waiting on tomorrow's.
        var dose = StoreDose("Made up night pill", Today, new TimeOnly(0, 30));
        Assert.True(_database.TakeDose(dose, At(Today, 0, 35)).Recorded);
        var tomorrow = Today.AddDays(1);

        var early = _database.TakeDose(Reload(dose), At(Today, 23, 50));

        Assert.True(early.Recorded);
        Assert.Equal("Made up night pill: marked taken at 11:50 PM, for tomorrow's dose.", early.Text);
        Assert.Equal(new[] { tomorrow, Today }, Assert.Single(_database.GetDoses()).Taken.Select(taken => taken.DueOn));
        // Tomorrow's 12:30 AM reminder doesn't come 40 minutes later: the dose is on the day after.
        Assert.Equal(tomorrow.AddDays(1), Reload(dose).DueDate);
        Assert.DoesNotContain(_database.GetDueReminders(At(tomorrow, 0, 30)), due => due.Item.Id == dose.Id);

        // Pressed again, before midnight or after, it keeps nothing more and leaves the day after alone.
        Assert.Equal("Already marked taken at 11:50 PM, for tomorrow's dose.", _database.TakeDose(Reload(dose), At(Today, 23, 51)).Text);
        Assert.Equal("Already marked taken yesterday at 11:50 PM, for today's dose.", _database.TakeDose(Reload(dose), At(tomorrow, 0, 10)).Text);
        Assert.Equal(tomorrow.AddDays(1), Reload(dose).DueDate);
        Assert.Equal(2, Assert.Single(_database.GetDoses()).Taken.Count);
    }

    [Fact]
    public void An_early_Took_it_never_marks_todays_missed_dose_as_taken()
    {
        // Today's 12:30 AM dose was never answered, and the pill is taken at 11:50 PM.
        var dose = StoreDose("Made up night pill", Today, new TimeOnly(0, 30));
        var tomorrow = Today.AddDays(1);

        var early = _database.TakeDose(dose, At(Today, 23, 50));

        Assert.Equal("Made up night pill: marked taken at 11:50 PM, for tomorrow's dose. Today's isn't marked.", early.Text);
        Assert.Equal(new DoseTaken(tomorrow, At(Today, 23, 50)), Assert.Single(Assert.Single(_database.GetDoses()).Taken));
        Assert.Contains(_database.GetHistory(), entry => entry.ItemId == dose.Id && entry.Action == HistoryAction.Past && entry.DueDate == Today);
        Assert.Contains(_database.GetHistory(), entry => entry.ItemId == dose.Id && entry.Action == HistoryAction.Done && entry.DueDate == tomorrow);
        Assert.Equal(tomorrow.AddDays(1), Reload(dose).DueDate);
        Assert.DoesNotContain(_database.GetDueReminders(At(tomorrow, 0, 30)), due => due.Item.Id == dose.Id);

        // Put back from History, tomorrow's dose and its reminder return, and today's stays unmarked.
        _database.SetDone(Reload(dose), false);
        Assert.Empty(Assert.Single(_database.GetDoses()).Taken);
        Assert.Equal(tomorrow, Reload(dose).DueDate);
        Assert.Contains(_database.GetDueReminders(At(tomorrow, 0, 30)), due => due.Item.Id == dose.Id);
    }

    [Fact]
    public void An_early_Took_it_works_before_the_days_that_went_by_have_moved_on()
    {
        // The PC was off for two days, and Took it is pressed before anything has moved the dose on.
        var dose = StoreDose("Made up night pill", Today.AddDays(-2), new TimeOnly(0, 30));
        var tomorrow = Today.AddDays(1);

        Assert.True(_database.TakeDose(dose, At(Today, 23, 50)).Recorded);

        Assert.Equal(new DoseTaken(tomorrow, At(Today, 23, 50)), Assert.Single(Assert.Single(_database.GetDoses()).Taken));
        Assert.Equal(tomorrow.AddDays(1), Reload(dose).DueDate);
        Assert.DoesNotContain(_database.GetHistory(), entry => entry.ItemId == dose.Id && entry.Action == HistoryAction.Done && entry.DueDate != tomorrow);
    }

    [Fact]
    public void Took_it_keeps_the_time_and_moves_on_to_the_next_day_like_Done()
    {
        var dose = StoreDose("Vitamin D");

        var reply = _database.AnswerDose(dose.Id, Today, DoseAnswer.Took, At(Today, 8, 12));

        Assert.Equal("Vitamin D: marked taken at 8:12 AM.", reply);
        Assert.Equal(Today.AddDays(1), Reload(dose).DueDate);
        var taken = Assert.Single(Assert.Single(_database.GetDoses()).Taken);
        Assert.Equal(new DoseTaken(Today, At(Today, 8, 12)), taken);
        Assert.Contains(_database.GetHistory(), entry => entry.ItemId == dose.Id && entry.Action == HistoryAction.Done && entry.DueDate == Today);
    }

    [Fact]
    public void A_second_Took_it_for_the_same_day_says_when_and_keeps_nothing_more()
    {
        var dose = StoreDose("Vitamin D");
        _database.AnswerDose(dose.Id, Today, DoseAnswer.Took, At(Today, 8, 12));

        // The PC card for the same day is clicked afterwards, then the row and Not now on the card.
        Assert.Equal("Already marked taken at 8:12 AM.", _database.AnswerDose(dose.Id, Today, DoseAnswer.Took, At(Today, 8, 30)));
        Assert.Equal("Already marked taken at 8:12 AM.", _database.AnswerDose(dose.Id, Today, DoseAnswer.NotNow, At(Today, 8, 31)));
        var row = _database.TakeDose(Reload(dose), At(Today, 9, 0));

        Assert.False(row.Recorded);
        Assert.Equal("Already marked taken at 8:12 AM.", row.Text);
        Assert.Single(Assert.Single(_database.GetDoses()).Taken);
        Assert.Equal(Today.AddDays(1), Reload(dose).DueDate);
    }

    [Fact]
    public void Typing_that_it_was_taken_counts_once_too()
    {
        var dose = StoreDose("Vitamin D");
        var first = _database.ChangeItem(new ItemChange(ItemSource.Capture, dose.Id, ChangeAction.Done), At(Today, 8, 5));
        var second = _database.ChangeItem(new ItemChange(ItemSource.Capture, dose.Id, ChangeAction.Done), At(Today, 8, 40));

        Assert.Equal("Vitamin D: marked taken at 8:05 AM.", ItemGroups.ChangeSummary(first));
        Assert.Equal("Already marked taken at 8:05 AM.", ItemGroups.ChangeSummary(second));
        Assert.Single(Assert.Single(_database.GetDoses()).Taken);
    }

    [Fact]
    public void Undoing_Took_it_takes_the_time_back()
    {
        var dose = StoreDose("Vitamin D");
        _database.TakeDose(dose, At(Today, 8, 5));

        _database.SetDone(Reload(dose), false);

        Assert.Empty(Assert.Single(_database.GetDoses()).Taken);
        Assert.Equal(Today, Reload(dose).DueDate);
    }

    [Fact]
    public void Undoing_the_delete_of_an_occurrence_moved_earlier_leaves_the_day_before_it_taken()
    {
        var dose = StoreDose("Vitamin D");
        _database.TakeDose(dose, At(Today, 8, 5));
        _database.SetDose(Reload(dose), false);
        Assert.True(_database.RescheduleItem(Reload(dose), Today.AddDays(-1), null, At(Today, 9, 0)).Applied);
        var moved = Reload(dose);
        Assert.True(_database.ChangeItem(new ItemChange(ItemSource.Capture, dose.Id, ChangeAction.Cancel), At(Today, 9, 5)).Applied);

        // The cancel is for the day the occurrence is usually on, as its Done would be.
        Assert.Equal(Today.AddDays(1).ToString("yyyy-MM-dd"), Scalar("SELECT usual_date FROM item_history WHERE action = 'Canceled'"));

        _database.SetDone(moved, false);

        Assert.Equal(Today.AddDays(-1), Reload(dose).DueDate);
        Assert.Equal(1L, Scalar("SELECT COUNT(*) FROM dose_taken"));
        Assert.Equal(Today.ToString("yyyy-MM-dd"), Scalar("SELECT due_on FROM dose_taken"));
    }

    [Fact]
    public void A_last_Done_with_no_date_is_the_one_Undo_takes_back_not_an_older_day()
    {
        _database.CompleteCapture(_database.AddCapture("Made up stretch"), [new SortedItem(ItemKind.Reminder, "Made up stretch", Today, null, Recurs: new Recurrence(RecurrenceUnit.Day))]);
        var task = _database.GetOpenItems().Single(item => item.Title == "Made up stretch");
        _database.SetDone(task, true);
        Assert.Equal(Today.AddDays(1), Reload(task).DueDate);

        // On the phone: Repeat, None and No date, which comes by sync.
        Scalar($"UPDATE items SET recurrence = NULL, due_date = NULL WHERE id = {task.Id}");
        _database.SetDone(Reload(task), true);

        var history = _database.GetHistory().Where(entry => entry.ItemId == task.Id).ToList();
        var last = history.Single(entry => entry.DueDate is null);
        var first = history.Single(entry => entry.DueDate == Today);
        Assert.Equal([last.Id], _database.ReopenableEntries(history));
        Assert.True(_database.CanReopen(last));
        Assert.False(_database.CanReopen(first));
        Assert.False(_database.ReopenEntry(first));

        Assert.True(_database.ReopenEntry(last));
        Assert.Null(Reload(task).DueDate);
    }

    [Fact]
    public void A_late_Took_it_marks_the_days_Past_that_stands_not_one_since_undone()
    {
        var yesterday = Today.AddDays(-1);
        var dose = StoreDose("Made up allergy pill", yesterday, new TimeOnly(22, 0));
        _database.MoveOnPastDoses(At(Today, 0, 2));
        var standing = (long)Scalar("SELECT id FROM item_history WHERE action = 'Past'")!;

        // A second Past for that day that was undone on a phone, written later by sync so its number is greater.
        var undone = (long)Scalar($"""
            INSERT INTO item_history (happened_at, action, source, item_id, kind, title, due_date, next_due_date)
            SELECT '{yesterday:yyyy-MM-dd}T23:00:00', action, source, item_id, kind, title, due_date, next_due_date FROM item_history WHERE id = {standing}
            RETURNING id
            """)!;
        Scalar($"""
            INSERT INTO item_history (happened_at, action, source, item_id, kind, title, due_date, undoes_id)
            SELECT '{yesterday:yyyy-MM-dd}T23:05:00', 'Reopened', source, item_id, kind, title, due_date, {undone} FROM item_history WHERE id = {standing}
            """);

        Assert.True(_database.TakeDose(Reload(dose), At(Today, 0, 20)).Recorded);

        Assert.Equal("Done", Scalar($"SELECT action FROM item_history WHERE id = {standing}"));
        Assert.Equal("Past", Scalar($"SELECT action FROM item_history WHERE id = {undone}"));
    }

    [Fact]
    public void A_Past_since_undone_no_longer_says_the_night_went_by()
    {
        var yesterday = Today.AddDays(-1);
        var dose = StoreDose("Made up allergy pill", yesterday, new TimeOnly(22, 0));
        _database.MoveOnPastDoses(At(Today, 0, 2));

        // Undone on a phone, as sync writes it.
        Scalar("""
            INSERT INTO item_history (happened_at, action, source, item_id, kind, title, due_date, undoes_id)
            SELECT happened_at, 'Reopened', source, item_id, kind, title, due_date, id FROM item_history WHERE action = 'Past'
            """);

        Assert.True(_database.TakeDose(Reload(dose), At(Today, 0, 20)).Recorded);

        Assert.Equal(Today, Assert.Single(Assert.Single(_database.GetDoses()).Taken).DueOn);
    }

    private object? Scalar(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={Path.Combine(_folder, "waypoint.db")};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return command.ExecuteScalar();
    }

    [Fact]
    public void Skip_lets_the_day_go_and_Not_now_comes_back_once()
    {
        var skipped = StoreDose("Allergy pill", time: new TimeOnly(22, 0));
        var later = StoreDose("Vitamin D");

        Assert.Equal("Skipped: Allergy pill", _database.AnswerDose(skipped.Id, Today, DoseAnswer.Skip, At(Today, 22, 1)));
        var card = Assert.Single(_database.GetDueReminders(At(Today, 8, 0)), due => due.Item.Id == later.Id);
        Assert.Equal("Back once in 10 minutes: Vitamin D", _database.AnswerDose(later.Id, Today, DoseAnswer.NotNow, At(Today, 8, 1), card));

        Assert.Equal(Today.AddDays(1), Reload(skipped).DueDate);
        Assert.All(_database.GetDoses(), dose => Assert.Empty(dose.Taken));
        var back = Assert.Single(_database.GetDueReminders(At(Today, 8, 11)), due => due.Item.Id == later.Id);
        Assert.True(back.IsFollowUp);

        // Took it on the skipped day's card afterwards still counts for that day, and History says so.
        Assert.Equal("Allergy pill: marked taken at 10:30 PM.", _database.AnswerDose(skipped.Id, Today, DoseAnswer.Took, At(Today, 22, 30)));
        Assert.Contains(_database.GetHistory(), entry => entry.ItemId == skipped.Id && entry.Action == HistoryAction.Done && entry.DueDate == Today);
        Assert.Equal(Today.AddDays(1), Reload(skipped).DueDate);
    }

    /// <summary>A 11:50 PM dose whose card got Not now at 11:53, after midnight has moved the dose on to the next night.</summary>
    private StoredItem NotNowAcrossMidnight()
    {
        var item = StoreDose("Made up night pill", Today, new TimeOnly(23, 50));
        var card = Assert.Single(_database.GetDueReminders(At(Today, 23, 50)), due => due.Item.Id == item.Id);
        Assert.Equal("Back once in 10 minutes: Made up night pill", _database.AnswerDose(item.Id, card.DoseDay!.Value, DoseAnswer.NotNow, At(Today, 23, 53), card));
        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        return item;
    }

    [Fact]
    public void Not_now_just_before_midnight_still_comes_back_and_answers_for_that_night()
    {
        var item = NotNowAcrossMidnight();

        var back = Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 0, 3)), due => due.Item.Id == item.Id);
        Assert.True(back.IsFollowUp);
        Assert.Equal(Today, back.DoseDay);

        _database.AnswerDose(item.Id, back.DoseDay!.Value, DoseAnswer.Took, At(Today.AddDays(1), 0, 4), back);

        // It's kept for the night it was set, tonight's is untouched, and the card doesn't come again.
        Assert.Equal(Today, Assert.Single(_database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken).DueOn);
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 12, 0)), due => due.Item.Id == item.Id);
        Assert.Equal(Today.AddDays(1), Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 23, 50)), due => due.Item.Id == item.Id).DoseDay);
    }

    /// <summary>A reminder an hour before the dose, as the phone's "Remind me" choice leaves on the PC after a sync.</summary>
    private void AddEarlyReminder(StoredItem item, DateTime at)
    {
        using var connection = new SqliteConnection($"Data Source={Path.Combine(_folder, "waypoint.db")};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO reminders (item_id, remind_at, message) VALUES ($item, $at, NULL)";
        command.Parameters.AddWithValue("$item", item.Id);
        command.Parameters.AddWithValue("$at", at.ToString("yyyy-MM-ddTHH:mm:ss", System.Globalization.CultureInfo.InvariantCulture));
        command.ExecuteNonQuery();
    }

    [Fact]
    public void Not_now_on_an_early_reminder_comes_back_for_todays_dose_not_yesterdays()
    {
        var item = StoreDose("Made up morning pill", Today, new TimeOnly(10, 0));
        AddEarlyReminder(item, At(Today, 9, 0));
        var early = Assert.Single(_database.GetDueReminders(At(Today, 9, 0)), due => due.Item.Id == item.Id);
        Assert.Equal(Today, early.DoseDay);

        _database.AnswerDose(item.Id, early.DoseDay!.Value, DoseAnswer.NotNow, At(Today, 9, 0), early);

        var back = Assert.Single(_database.GetDueReminders(At(Today, 9, 10)), due => due.Item.Id == item.Id);
        Assert.True(back.IsFollowUp);
        Assert.Equal(Today, back.DoseDay);
        Assert.Equal("Made up morning pill: marked taken at 9:10 AM.", _database.AnswerDose(item.Id, back.DoseDay!.Value, DoseAnswer.Took, At(Today, 9, 10), back));
        Assert.Equal(Today, Assert.Single(Assert.Single(_database.GetDoses()).Taken).DueOn);
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.DoesNotContain(_database.GetDueReminders(At(Today, 23, 0)), due => due.Item.Id == item.Id);
    }

    [Fact]
    public void The_day_a_Not_now_was_pressed_for_is_kept_with_it_whatever_the_clock_says()
    {
        // A 5 AM dose whose card stayed up all day and got Not now at 11:55 PM: it comes back at 12:05 AM, five hours
        // before the next one, and is still for the day it was set.
        var item = StoreDose("Made up early pill", Today, new TimeOnly(5, 0));
        var card = Assert.Single(_database.GetDueReminders(At(Today, 5, 0)), due => due.Item.Id == item.Id);
        _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today, 23, 55), card);
        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));

        var back = Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 0, 5)), due => due.Item.Id == item.Id);
        Assert.Equal(Today, back.DoseDay);
    }

    [Theory]
    [InlineData("10:00", 0, "09:10", 0)] // from a reminder an hour early: today's
    [InlineData("10:00", 0, "04:01", 0)] // less than six hours before: today's
    [InlineData("10:00", 0, "04:00", -1)] // six hours before or more: the night before
    [InlineData("23:50", 0, "00:03", -1)] // Not now at 11:53 PM, back after midnight moved the dose on
    [InlineData("22:00", 0, "00:40", -1)] // Not now at 12:30 AM on a phone that hadn't moved the dose on yet
    [InlineData("22:00", 0, "22:10", 0)] // after the dose's time, it's that day's
    [InlineData("22:00", 1, "22:10", 0)] // Not now at 10 PM where today wasn't over, with the dose already on tomorrow: today's
    [InlineData("22:00", 1, "21:59", -1)] // and before today's time, the night before
    public void A_follow_up_that_came_by_sync_with_no_day_goes_by_how_near_the_dose_is(string doseTime, int dueIn, string backAt, int expected)
    {
        var item = new StoredItem(1, ItemKind.Reminder, "Made up pill", Today.AddDays(dueIn), null, false, DueAt: new DateTimeOffset(Today.AddDays(dueIn).ToDateTime(TimeOnly.Parse(doseTime))), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true);
        var at = Today.ToDateTime(TimeOnly.Parse(backAt)).ToString("yyyy-MM-ddTHH:mm:ss", System.Globalization.CultureInfo.InvariantCulture);

        Assert.Equal(Today.AddDays(expected), new DueReminder(7, item, null, null, IsFollowUp: true, RemindAt: at).DoseDay);
        Assert.Equal(Today.AddDays(dueIn), new DueReminder(7, item, null, null, IsFollowUp: false, RemindAt: at).DoseDay);
    }

    [Fact]
    public void Answering_an_older_days_card_leaves_the_Not_now_set_for_todays()
    {
        var item = StoreDose("Made up morning pill", Today.AddDays(-1), new TimeOnly(10, 0));
        var old = Assert.Single(_database.GetDueReminders(At(Today.AddDays(-1), 10, 0)), due => due.Item.Id == item.Id);
        _database.MoveOnPastDoses(At(Today, 0, 0));
        AddEarlyReminder(item, At(Today, 9, 0));
        var early = Assert.Single(_database.GetDueReminders(At(Today, 9, 0)), due => due.Item.Id == item.Id && due.RemindAt != old.RemindAt);
        _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today, 9, 0), early);

        // Yesterday's card, still up, is answered at 9:05. The one coming back at 9:10 is about today's, so it stays.
        _database.AnswerDose(item.Id, Today.AddDays(-1), DoseAnswer.Took, At(Today, 9, 5), old);

        var back = Assert.Single(_database.GetDueReminders(At(Today, 9, 10)), due => due.Item.Id == item.Id);
        Assert.True(back.IsFollowUp);
        Assert.Equal(Today, back.DoseDay);
    }

    [Fact]
    public void Taking_it_from_the_list_before_the_late_card_comes_back_calls_the_card_off()
    {
        var item = NotNowAcrossMidnight();

        Assert.True(_database.TakeDose(Reload(item), At(Today.AddDays(1), 0, 1)).Recorded);

        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 12, 0)), due => due.Item.Id == item.Id);
        Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 23, 50)), due => due.Item.Id == item.Id);
    }

    [Fact]
    public void Skip_on_the_late_card_leaves_tonights_dose_and_ends_it()
    {
        var item = NotNowAcrossMidnight();
        var back = Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 0, 3)), due => due.Item.Id == item.Id);

        _database.AnswerDose(item.Id, back.DoseDay!.Value, DoseAnswer.Skip, At(Today.AddDays(1), 0, 4), back);

        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 12, 0)), due => due.Item.Id == item.Id);
        Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 23, 50)), due => due.Item.Id == item.Id);
    }

    [Fact]
    public void A_day_left_unanswered_is_simply_gone_and_today_still_comes()
    {
        var dose = StoreDose("Vitamin D", Today.AddDays(-2));

        _database.MoveOnPastDoses(At(Today, 9, 30));

        // Today's 8:00 has passed, but it still comes, and nothing was kept for the days that went by.
        Assert.Equal(Today, Reload(dose).DueDate);
        Assert.Contains(_database.GetDueReminders(At(Today, 9, 30)), due => due.Item.Id == dose.Id);
        Assert.Empty(Assert.Single(_database.GetDoses()).Taken);
    }

    /// <summary>
    /// A phone that hadn't synced yet marked today's 8 AM dose taken at 8:05, then Not now was pressed here at 8:06. The
    /// newer schedule is this PC's, so after the merge the dose is still on today with the taken time beside it.
    /// </summary>
    private StoredItem TakenOnAPhoneBeforeNotNowHere()
    {
        var dose = StoreDose("Made up morning pill", Today, new TimeOnly(8, 0));
        var card = Assert.Single(_database.GetDueReminders(At(Today, 8, 0)), due => due.Item.Id == dose.Id);
        _database.AnswerDose(dose.Id, Today, DoseAnswer.NotNow, At(Today, 8, 6), card);
        Assert.Contains(_database.GetDueReminders(At(Today, 8, 16)), due => due.Item.Id == dose.Id);
        Scalar($"INSERT INTO dose_taken (item_id, due_on, taken_at) VALUES ({dose.Id}, '{Today:yyyy-MM-dd}', '{Moment(At(Today, 8, 5))}')");
        return dose;
    }

    [Fact]
    public void Not_now_doesnt_ring_again_for_a_dose_a_phone_already_marked_taken()
    {
        var dose = TakenOnAPhoneBeforeNotNowHere();

        _database.MoveOnPastDoses(At(Today, 8, 10));

        Assert.DoesNotContain(_database.GetDueReminders(At(Today, 23, 59)), due => due.Item.Id == dose.Id);
        Assert.Equal(Today, Reload(dose).DueDate);
    }

    [Fact]
    public void A_day_a_phone_marked_taken_is_never_written_as_past_and_the_next_dose_still_comes()
    {
        var dose = TakenOnAPhoneBeforeNotNowHere();
        var tomorrow = Today.AddDays(1);

        _database.MoveOnPastDoses(At(tomorrow, 0, 0));

        Assert.Equal(tomorrow, Reload(dose).DueDate);
        Assert.Empty(HistoryOf(dose));
        Assert.DoesNotContain(_database.GetDueReminders(At(tomorrow, 7, 59)), due => due.Item.Id == dose.Id);
        Assert.Single(_database.GetDueReminders(At(tomorrow, 8, 0)), due => due.Item.Id == dose.Id);
        Assert.True(_database.TakeDose(Reload(dose), At(tomorrow, 8, 1)).Recorded);
    }

    /// <summary>A 10 PM dose whose night went by, with its card still up after midnight moved the dose on.</summary>
    private (StoredItem Item, DueReminder Card) LastNightsCard(string title = "Made up night pill")
    {
        var item = StoreDose(title, Today, new TimeOnly(22, 0));
        var card = Assert.Single(_database.GetDueReminders(At(Today, 22, 0)), due => due.Item.Id == item.Id);
        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        return (item, card);
    }

    [Fact]
    public void Not_now_just_after_midnight_on_last_nights_card_comes_back_once()
    {
        var (item, card) = LastNightsCard();

        Assert.Equal("Back once in 10 minutes: Made up night pill", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 0, 5), card));

        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 0, 14)), due => due.Item.Id == item.Id);
        var back = Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 0, 15)), due => due.Item.Id == item.Id);
        Assert.True(back.IsFollowUp);
        Assert.Equal(Today, back.DoseDay);
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);

        // Pressed again while it's on its way, it's still the one.
        Assert.Equal("Back once in 10 minutes: Made up night pill", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 0, 6), card));
        Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 0, 30)), due => due.Item.Id == item.Id);

        // Its answer counts for that night and leaves tonight's alone.
        Assert.Equal("Made up night pill: marked taken at 12:16 AM, for yesterday's dose.", _database.AnswerDose(item.Id, Today, DoseAnswer.Took, At(Today.AddDays(1), 0, 16), back));
        Assert.Equal(Today, Assert.Single(_database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken).DueOn);
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 12, 0)), due => due.Item.Id == item.Id);
        Assert.False(Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 22, 0)), due => due.Item.Id == item.Id).IsFollowUp);
        Assert.Equal([(Today, HistoryAction.Done)], HistoryOf(item));
    }

    [Fact]
    public void The_card_Not_now_brought_back_after_midnight_doesnt_come_back_again()
    {
        var (item, card) = LastNightsCard();
        _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 0, 5), card);
        var back = Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 0, 15)), due => due.Item.Id == item.Id);

        // It has no Not now; if one reached here anyway, nothing would come back.
        Assert.Equal("Made up night pill has already moved on to its next time.", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 0, 16), back));

        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 12, 0)), due => due.Item.Id == item.Id);
        Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 22, 0)), due => due.Item.Id == item.Id);
    }

    [Fact]
    public void Not_now_on_a_card_from_longer_ago_than_a_late_Took_it_reaches_says_it_moved_on()
    {
        var (item, card) = LastNightsCard();

        // Six hours after 10 PM a Took it from To do would be tonight's, so the card no longer comes back.
        Assert.Equal("Made up night pill has already moved on to its next time.", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 4, 0), card));
        Assert.Equal("Made up night pill has already moved on to its next time.", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 15, 0), card));
        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 21, 0)), due => due.Item.Id == item.Id);

        // A minute sooner it still did.
        Assert.Equal("Back once in 10 minutes: Made up night pill", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 3, 59), card));
    }

    [Fact]
    public void Not_now_after_midnight_on_a_night_already_answered_brings_nothing_back()
    {
        var skipped = StoreDose("Made up night pill", Today, new TimeOnly(22, 0));
        var taken = StoreDose("Made up drops", Today, new TimeOnly(22, 0));
        var cards = _database.GetDueReminders(At(Today, 22, 0));
        _database.AnswerDose(skipped.Id, Today, DoseAnswer.Skip, At(Today, 22, 30));
        _database.AnswerDose(taken.Id, Today, DoseAnswer.Took, At(Today, 22, 30));
        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));

        Assert.Equal("Made up night pill has already moved on to its next time.",
            _database.AnswerDose(skipped.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 0, 5), cards.Single(due => due.Item.Id == skipped.Id)));
        Assert.Equal("Already marked taken yesterday at 10:30 PM.",
            _database.AnswerDose(taken.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 0, 5), cards.Single(due => due.Item.Id == taken.Id)));
        Assert.Empty(_database.GetDueReminders(At(Today.AddDays(1), 12, 0)));
    }

    [Fact]
    public void Not_now_after_midnight_with_several_doses_only_brings_back_its_own()
    {
        var (item, card) = LastNightsCard();
        var other = StoreDose("Made up drops", Today.AddDays(1), new TimeOnly(21, 0));

        _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 0, 5), card);

        Assert.Equal(item.Id, Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 0, 15))).Item.Id);
        Assert.False(Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 21, 0)), due => due.Item.Id == other.Id).IsFollowUp);

        // The next midnight lets it go with its night, unanswered.
        _database.MoveOnPastDoses(At(Today.AddDays(2), 0, 0));
        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(2), 12, 0)), due => due.Item.Id == item.Id);
    }

    [Fact]
    public void Not_now_after_midnight_on_a_card_a_phone_handed_over_comes_back_for_its_night()
    {
        var (item, _) = LastNightsCard();

        // The card a phone's ring shows has no reminder of its own here, only the day the phone said.
        var handed = new DueReminder(0, Reload(item), null, null, false, At(Today, 22, 0).ToString("yyyy-MM-ddTHH:mm:ss", System.Globalization.CultureInfo.InvariantCulture), Today);
        Assert.Equal("Back once in 10 minutes: Made up night pill", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today.AddDays(1), 0, 5), handed));

        var back = Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 0, 15)), due => due.Item.Id == item.Id);
        Assert.True(back.IsFollowUp);
        Assert.Equal(Today, back.DoseDay);
        _database.AnswerDose(item.Id, Today, DoseAnswer.Took, At(Today.AddDays(1), 0, 16), back);
        Assert.Equal(Today, Assert.Single(_database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken).DueOn);
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
    }

    /// <summary>
    /// A 10 PM dose on a PC three hours behind a phone that travelled east. The phone's midnight, at 9 PM here, moved the
    /// dose on, and a sync brought that. The one database stands for both after that sync, read by two clocks.
    /// </summary>
    private StoredItem DayEndedElsewhere(string title = "Made up night pill", int hour = 22)
    {
        var item = StoreDose(title, Today, new TimeOnly(hour, 0));
        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        return item;
    }

    private static string Moment(DateTime at) => at.ToString("yyyy-MM-ddTHH:mm:ss", System.Globalization.CultureInfo.InvariantCulture);

    [Fact]
    public void A_day_another_devices_midnight_ended_is_still_asked_about_here()
    {
        var item = DayEndedElsewhere();

        // At 9:10 PM here the dose is on tomorrow with today gone by, and this PC's own look moves nothing.
        _database.MoveOnPastDoses(At(Today, 21, 10));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.Equal([(Today, HistoryAction.Past)], HistoryOf(item));

        // It still asks at 10 PM, with a card for today.
        var ask = Assert.Single(_database.GetDoseAsks(At(Today, 21, 10)));
        Assert.Equal(item.Id, ask.Item.Id);
        Assert.Equal(Today, ask.DoseDay);
        Assert.Equal(Moment(At(Today, 22, 0)), ask.RemindAt);
        Assert.False(ask.IsFollowUp);
        Assert.False(_database.DoseDayIsSettled(item.Id, Today));

        // The phone, where that day is over, asks nothing more.
        Assert.Empty(_database.GetDoseAsks(At(Today.AddDays(1), 0, 10)));
    }

    [Fact]
    public void Took_it_on_that_card_counts_for_its_day_and_leaves_one_line()
    {
        var item = DayEndedElsewhere();
        var ask = Assert.Single(_database.GetDoseAsks(At(Today, 22, 0)));

        Assert.Equal("Made up night pill: marked taken at 10:05 PM.", _database.AnswerDose(item.Id, ask.DoseDay!.Value, DoseAnswer.Took, At(Today, 22, 5), ask));

        Assert.Equal(Today, Assert.Single(_database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken).DueOn);
        Assert.Equal([(Today, HistoryAction.Done)], HistoryOf(item));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 22, 0)), due => due.Item.Id == item.Id);
        Assert.Empty(_database.GetDoseAsks(At(Today, 22, 6)));
        Assert.True(_database.DoseDayIsSettled(item.Id, Today));

        // Neither device's next look moves anything.
        _database.MoveOnPastDoses(At(Today.AddDays(1), 1, 6));
        _database.MoveOnPastDoses(At(Today, 22, 6));
        Assert.Equal([(Today, HistoryAction.Done)], HistoryOf(item));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
    }

    [Fact]
    public void Skip_on_that_card_settles_the_day_on_both()
    {
        var item = DayEndedElsewhere();
        var ask = Assert.Single(_database.GetDoseAsks(At(Today, 22, 0)));

        Assert.Equal("Skipped: Made up night pill", _database.AnswerDose(item.Id, Today, DoseAnswer.Skip, At(Today, 22, 5), ask));

        // Still one Past, now written on the day itself, which is how a Skip reads everywhere.
        var past = Assert.Single(_database.GetHistory(), entry => entry.ItemId == item.Id);
        Assert.Equal((HistoryAction.Past, Today, At(Today, 22, 5)), (past.Action, past.DueDate, past.At));
        Assert.True(_database.DoseDayIsSettled(item.Id, Today));
        Assert.Empty(_database.GetDoseAsks(At(Today, 22, 6)));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.Empty(_database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken);
    }

    [Fact]
    public void Not_now_on_that_card_comes_back_once_for_that_day()
    {
        var item = DayEndedElsewhere();
        var ask = Assert.Single(_database.GetDoseAsks(At(Today, 22, 0)));

        Assert.Equal("Back once in 10 minutes: Made up night pill", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today, 22, 0), ask));
        Assert.Equal("Back once in 10 minutes: Made up night pill", _database.AnswerDose(item.Id, Today, DoseAnswer.NotNow, At(Today, 22, 1), ask));

        var back = Assert.Single(_database.GetDueReminders(At(Today, 22, 10)), due => due.Item.Id == item.Id);
        Assert.True(back.IsFollowUp);
        Assert.Equal(Today, back.DoseDay);
        Assert.Equal("Made up night pill: marked taken at 10:11 PM.", _database.AnswerDose(item.Id, Today, DoseAnswer.Took, At(Today, 22, 11), back));
        Assert.Equal(Today, Assert.Single(_database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken).DueOn);
        Assert.Equal([(Today, HistoryAction.Done)], HistoryOf(item));
        Assert.DoesNotContain(_database.GetDueReminders(At(Today.AddDays(1), 21, 59)), due => due.Item.Id == item.Id);
        Assert.Single(_database.GetDueReminders(At(Today.AddDays(1), 22, 0)), due => due.Item.Id == item.Id);
    }

    [Fact]
    public void Unanswered_this_PCs_own_midnight_adds_nothing_and_a_late_Took_it_still_counts()
    {
        var item = DayEndedElsewhere();

        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 2));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.Equal([(Today, HistoryAction.Past)], HistoryOf(item));
        Assert.Empty(_database.GetDoseAsks(At(Today.AddDays(1), 0, 2)));

        Assert.True(_database.TakeDose(Reload(item), At(Today.AddDays(1), 0, 30)).Recorded);
        Assert.Equal(Today, Assert.Single(_database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken).DueOn);
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.Equal([(Today, HistoryAction.Done)], HistoryOf(item));
    }

    [Fact]
    public void Answered_here_before_the_other_midnight_it_is_never_asked_again()
    {
        var taken = StoreDose("Made up night pill", Today, new TimeOnly(22, 0));
        var skipped = StoreDose("Made up drops", Today, new TimeOnly(22, 0));
        Assert.True(_database.TakeDose(taken, At(Today, 20, 55)).Recorded);
        Assert.Equal("Skipped: Made up drops", _database.AnswerDose(skipped.Id, Today, DoseAnswer.Skip, At(Today, 20, 55)));

        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));

        Assert.Equal([(Today, HistoryAction.Done)], HistoryOf(taken));
        Assert.Equal([(Today, HistoryAction.Past)], HistoryOf(skipped));
        Assert.Empty(_database.GetDoseAsks(At(Today, 21, 10)));
    }

    [Fact]
    public void Took_it_on_To_do_is_for_today_while_today_isnt_over_here()
    {
        var item = StoreDose("Made up night pill", Today, new TimeOnly(22, 0));

        // Last night's was marked late, just after midnight here.
        _database.AnswerDose(item.Id, Today.AddDays(-1), DoseAnswer.Took, At(Today, 0, 20));
        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));

        var reply = _database.TakeDose(Reload(item), At(Today, 21, 30));
        Assert.True(reply.Recorded);
        Assert.Equal("Made up night pill: marked taken at 9:30 PM.", reply.Text);
        Assert.Equal([Today, Today.AddDays(-1)], _database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken.Select(mark => mark.DueOn));
        Assert.Equal(Today.AddDays(1), Reload(item).DueDate);
        Assert.Equal([(Today, HistoryAction.Done)], HistoryOf(item));
        Assert.Equal("Already marked taken at 9:30 PM.", _database.TakeDose(Reload(item), At(Today, 21, 31)).Text);
    }

    [Fact]
    public void Undoing_the_Took_it_puts_the_day_back()
    {
        var item = DayEndedElsewhere();
        _database.AnswerDose(item.Id, Today, DoseAnswer.Took, At(Today, 22, 5), Assert.Single(_database.GetDoseAsks(At(Today, 22, 0))));

        _database.SetDone(Reload(item), false);

        Assert.Empty(_database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken);
        Assert.Equal(Today, Reload(item).DueDate);

        // It's on its own day again, so there's nothing to ask on the side.
        Assert.Empty(_database.GetDoseAsks(At(Today, 22, 6)));
    }

    [Fact]
    public void Once_the_clock_says_the_day_is_over_here_nothing_is_asked()
    {
        var item = DayEndedElsewhere();
        Assert.Single(_database.GetDoseAsks(At(Today, 21, 10)));

        // This PC's clock goes on to the phone's time zone before 10 PM came here.
        Assert.Empty(_database.GetDoseAsks(At(Today.AddDays(1), 0, 10)));
        Assert.Equal([(Today, HistoryAction.Past)], HistoryOf(item));
    }

    [Fact]
    public void A_day_that_went_by_at_this_PCs_own_midnight_isnt_asked_about()
    {
        var item = StoreDose("Made up night pill", Today, new TimeOnly(22, 0));
        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 2));

        Assert.Equal([(Today, HistoryAction.Past)], HistoryOf(item));
        Assert.Empty(_database.GetDoseAsks(At(Today.AddDays(1), 0, 2)));
    }

    [Fact]
    public void The_PC_shows_each_ask_once_at_its_time_and_only_one_it_saw_coming()
    {
        var early = DayEndedElsewhere("Made up drops", hour: 20);
        var late = StoreDose("Made up night pill", Today, new TimeOnly(22, 0));
        _database.MoveOnPastDoses(At(Today.AddDays(1), 0, 0));
        var now = At(Today, 21, 10);
        var host = new Host();
        var worker = new WaypointWorker(_database, new WaypointSettings(), _folder, host, exception => throw exception, new WorkerParts(
            _ => new NoTokens(),
            Clock: () => now,
            CaptureSorter: new CountingSorter(),
            NudgePlanner: null,
            ConnectGateway: false));

        // Both days went by on the phone. The 8 PM one already had its time here; the 10 PM one is still ahead.
        worker.CheckAlerts();
        Assert.DoesNotContain(host.Shown, shown => shown.Item.Dose);

        now = At(Today, 22, 0);
        worker.CheckAlerts();
        var card = Assert.Single(host.Shown, shown => shown.Item.Dose);
        Assert.Equal((late.Id, Today), (card.Item.Id, card.DoseDay!.Value));

        // Not again a minute later, nor when the clock goes back an hour and 10 PM comes a second time.
        now = At(Today, 22, 1);
        worker.CheckAlerts();
        now = At(Today, 21, 30);
        worker.CheckAlerts();
        now = At(Today, 22, 0);
        worker.CheckAlerts();
        Assert.Single(host.Shown, shown => shown.Item.Dose);

        // Each answer is its own dose's.
        _database.AnswerDose(late.Id, Today, DoseAnswer.Took, At(Today, 22, 2), card);
        Assert.Equal([(Today, HistoryAction.Done)], HistoryOf(late));
        Assert.Equal([(Today, HistoryAction.Past)], HistoryOf(early));
        Assert.Equal(early.Id, Assert.Single(_database.GetDoseAsks(At(Today, 22, 3))).Item.Id);
    }

    private List<(DateOnly? Day, HistoryAction Action)> HistoryOf(StoredItem item) =>
        _database.GetHistory(500).Where(entry => entry.ItemId == item.Id).OrderBy(entry => entry.DueDate).Select(entry => (entry.DueDate, entry.Action)).ToList();

    [Fact]
    public void A_pc_off_across_two_midnights_keeps_each_night_and_a_late_Took_it_leaves_tonights()
    {
        // Off from two nights ago until 12:30 this morning: nothing looked at either midnight.
        var dose = StoreDose("Made up night pill", Today.AddDays(-2), new TimeOnly(22, 0));

        _database.MoveOnPastDoses(At(Today, 0, 30));

        Assert.Equal(Today, Reload(dose).DueDate);
        Assert.Equal([(Today.AddDays(-2), HistoryAction.Past), (Today.AddDays(-1), HistoryAction.Past)], HistoryOf(dose));

        // Last night's, taken 2 hours 40 minutes late, is last night's. Tonight's reminder still comes.
        Assert.True(_database.TakeDose(Reload(dose), At(Today, 0, 40)).Recorded);
        Assert.Equal(Today.AddDays(-1), Assert.Single(Assert.Single(_database.GetDoses()).Taken).DueOn);
        Assert.Equal(Today, Reload(dose).DueDate);
        Assert.Equal(Today, Assert.Single(_database.GetDueReminders(At(Today, 22, 0)), due => due.Item.Id == dose.Id).DoseDay);
        Assert.Equal([(Today.AddDays(-2), HistoryAction.Past), (Today.AddDays(-1), HistoryAction.Done)], HistoryOf(dose));
    }

    [Fact]
    public void After_a_long_absence_only_the_last_month_is_kept_night_by_night_and_last_nights_is_one_of_them()
    {
        var dose = StoreDose("Made up night pill", Today.AddDays(-45), new TimeOnly(22, 0));

        _database.MoveOnPastDoses(At(Today, 0, 30));

        // The night it was left on, then each of the last 30 nights: the two weeks between aren't written out.
        var history = HistoryOf(dose);
        Assert.Equal(Doses.KeepDays + 1, history.Count);
        Assert.Equal(Today.AddDays(-45), history[0].Day);
        Assert.Equal(Enumerable.Range(1, Doses.KeepDays).Select(back => (DateOnly?)Today.AddDays(-back)).Reverse(), history.Skip(1).Select(entry => entry.Day));
        Assert.All(history, entry => Assert.Equal(HistoryAction.Past, entry.Action));

        Assert.True(_database.TakeDose(Reload(dose), At(Today, 0, 40)).Recorded);
        Assert.Equal(Today.AddDays(-1), Assert.Single(Assert.Single(_database.GetDoses()).Taken).DueOn);
        Assert.Equal(Today, Reload(dose).DueDate);
        Assert.Single(_database.GetDueReminders(At(Today, 22, 0)), due => due.Item.Id == dose.Id);
    }

    [Fact]
    public void Catching_up_a_dose_every_other_day_only_keeps_the_days_it_was_due()
    {
        _database.CompleteCapture(_database.AddCapture("Made up patch"), [new SortedItem(ItemKind.Reminder, "Made up patch", Today.AddDays(-5), null, new TimeOnly(8, 0), Recurs: new Recurrence(RecurrenceUnit.Day, 2), Dose: true)]);
        var dose = _database.GetOpenItems().Single(item => item.Title == "Made up patch");

        _database.MoveOnPastDoses(At(Today, 9, 0));

        Assert.Equal(Today.AddDays(1), Reload(dose).DueDate);
        Assert.Equal([(Today.AddDays(-5), HistoryAction.Past), (Today.AddDays(-3), HistoryAction.Past), (Today.AddDays(-1), HistoryAction.Past)], HistoryOf(dose));
    }

    [Fact]
    public void Taken_times_are_pruned_after_about_a_month()
    {
        var dose = StoreDose("Vitamin D", Today.AddDays(-31));
        _database.AnswerDose(dose.Id, Today.AddDays(-31), DoseAnswer.Took, At(Today.AddDays(-31), 8, 0));
        _database.AnswerDose(dose.Id, Today.AddDays(-30), DoseAnswer.Took, At(Today.AddDays(-30), 8, 30));

        _database.MoveOnPastDoses(At(Today, 7, 0));

        var kept = Assert.Single(Assert.Single(_database.GetDoses()).Taken);
        Assert.Equal(Today.AddDays(-30), kept.DueOn);
    }

    [Fact]
    public void A_repeating_reminder_can_be_marked_as_a_dose_from_its_menu()
    {
        var fishOil = StoreDose("Fish oil", dose: false);
        var task = _database.AddByHand(new HandAddedItem(ItemKind.Task, "Laundry", Today), DateTime.Now).Item!;

        Assert.Contains(RowAction.Dose, RowActions.For(fishOil, Today, movedFromFeed: false));
        Assert.DoesNotContain(RowAction.Dose, RowActions.For(task, Today, movedFromFeed: false));
        Assert.True(_database.SetDose(fishOil, true));
        Assert.False(_database.SetDose(task, true));
        Assert.True(Reload(fishOil).Dose);

        Assert.True(_database.SetDose(Reload(fishOil), false));
        Assert.False(Reload(fishOil).Dose);
    }

    [Fact]
    public void Answers_say_only_what_was_marked()
    {
        var now = At(Today, 14, 0);
        var item = new StoredItem(1, ItemKind.Reminder, "Vitamin D", Today.AddDays(1), null, false, Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true);

        Assert.Equal("Yes, at 8:12 AM today.", Doses.Answer(new DoseRecord(item, [new DoseTaken(Today, At(Today, 8, 12))]), false, now));
        Assert.Equal(
            "Not marked today. Last marked yesterday at 8:05 AM.",
            Doses.Answer(new DoseRecord(item, [new DoseTaken(Today.AddDays(-1), At(Today.AddDays(-1), 8, 5))]), false, now));
        Assert.Equal("Not marked today. Nothing marked in the last 30 days.", Doses.Answer(new DoseRecord(item, []), false, now));
        Assert.Equal("Last marked yesterday at 8:05 AM.", Doses.Answer(new DoseRecord(item, [new DoseTaken(Today.AddDays(-1), At(Today.AddDays(-1), 8, 5))]), true, now));
    }

    [Fact]
    public void A_schedule_knows_which_days_it_comes_on()
    {
        var wednesday = new DateOnly(2026, 12, 9);
        var everyOther = new Recurrence(RecurrenceUnit.Day, 2);
        Assert.True(everyOther.Falls(wednesday, wednesday.AddDays(-2)));
        Assert.False(everyOther.Falls(wednesday, wednesday.AddDays(-1)));
        Assert.True(everyOther.Falls(wednesday, wednesday.AddDays(4)));
        Assert.True(new Recurrence(RecurrenceUnit.Day).Falls(wednesday, wednesday.AddDays(-1)));

        var weekly = new Recurrence(RecurrenceUnit.Week);
        Assert.True(weekly.Falls(wednesday, wednesday.AddDays(-7)));
        Assert.False(weekly.Falls(wednesday, wednesday.AddDays(-3)));
        Assert.False(new Recurrence(RecurrenceUnit.Week, 2).Falls(wednesday, wednesday.AddDays(-7)));
        Assert.True(new Recurrence(RecurrenceUnit.Week, 2).Falls(wednesday, wednesday.AddDays(-14)));

        // The 31st of each month comes on the last day of a shorter one.
        var monthEnd = new Recurrence(RecurrenceUnit.Month, 1, 31);
        Assert.True(monthEnd.Falls(new DateOnly(2027, 1, 31), new DateOnly(2026, 11, 30)));
        Assert.False(monthEnd.Falls(new DateOnly(2027, 1, 31), new DateOnly(2026, 11, 29)));
        Assert.True(monthEnd.Falls(new DateOnly(2027, 1, 31), new DateOnly(2026, 12, 31)));
        var quarterly = new Recurrence(RecurrenceUnit.Month, 3, 15);
        Assert.True(quarterly.Falls(new DateOnly(2027, 1, 15), new DateOnly(2026, 10, 15)));
        Assert.False(quarterly.Falls(new DateOnly(2027, 1, 15), new DateOnly(2026, 12, 15)));
    }

    [Fact]
    public async Task A_dose_that_is_not_due_today_is_not_called_not_marked()
    {
        // Every other day at 9: taken today, so tomorrow has none and the next is the day after.
        _database.CompleteCapture(_database.AddCapture("x"), [new SortedItem(ItemKind.Reminder, "Made up shot", Today, null, new TimeOnly(9, 0), Recurs: new Recurrence(RecurrenceUnit.Day, 2), Dose: true)]);
        var shot = _database.GetOpenItems().Single();
        Assert.True(_database.TakeDose(shot, At(Today, 9, 10)).Recorded);
        var tomorrow = Today.AddDays(1);
        _database.MoveOnPastDoses(At(tomorrow, 0, 1));

        Assert.Equal("Not due today. Last marked yesterday at 9:10 AM. Next is due tomorrow at 9:00 AM.", (await Ask("did I take my shot?", At(tomorrow, 15, 0))).Answer);
        Assert.Equal("Last marked yesterday at 9:10 AM.", (await Ask("when did I last take my shot?", At(tomorrow, 15, 0))).Answer);
        // On its own day, still waiting, it is the one that isn't marked.
        _database.MoveOnPastDoses(At(tomorrow.AddDays(1), 0, 1));
        Assert.StartsWith("Not marked today. Last marked", (await Ask("did I take my shot?", At(tomorrow.AddDays(1), 15, 0))).Answer, StringComparison.Ordinal);
    }

    [Theory]
    [InlineData("did I take my meds?", "meds", false)]
    [InlineData("Did I take vitamin D today?", "vitamin D", false)]
    [InlineData("have I taken my allergy pill yet", "allergy pill", false)]
    [InlineData("when did I last take my allergy pill?", "allergy pill", true)]
    public void Did_I_take_it_questions_are_read_locally(string text, string subject, bool asksWhen)
    {
        Assert.Equal(new DoseQuestion(subject, asksWhen), Doses.ParseQuestion(text));
    }

    [Fact]
    public async Task Did_I_take_it_is_answered_from_the_kept_times_without_the_sorter()
    {
        var vitamin = StoreDose("Vitamin D");
        StoreDose("Allergy pill", time: new TimeOnly(22, 0));
        _database.AnswerDose(vitamin.Id, Today, DoseAnswer.Took, At(Today, 8, 12));
        var now = At(Today, 15, 0);

        var one = await Ask("did I take vitamin D today?", now);
        var all = await Ask("did I take my meds?", now);
        var last = await Ask("when did I last take my allergy pill?", now);
        var other = await Ask("did I take out the trash?", now);

        Assert.Equal(("Yes, at 8:12 AM today.", 0), one);
        Assert.Equal(("Vitamin D: Yes, at 8:12 AM today.\nAllergy pill: Not marked today. Nothing marked in the last 30 days.", 0), all);
        Assert.Equal(("Nothing marked in the last 30 days.", 0), last);
        Assert.Equal(1, other.SorterCalls);
    }

    [Fact]
    public async Task With_no_doses_the_answer_says_so_instead_of_guessing()
    {
        Assert.Equal((Doses.NoneYet, 0), await Ask("did I take my meds?", At(Today, 9, 0)));
    }

    // A Monday morning, outside any quiet time.
    private static readonly DateTime Morning = new(2026, 11, 9, 10, 0, 0);

    private sealed class FakeDiscord : HttpMessageHandler
    {
        private int _posts;

        public List<(string Id, string Body)> Posts { get; } = [];

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var body = request.Content is null ? "" : await request.Content.ReadAsStringAsync(cancellationToken);
            if (request.Method == HttpMethod.Get)
            {
                return new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("[]") };
            }

            var id = request.Method == HttpMethod.Post ? $"m{Interlocked.Increment(ref _posts)}" : "x";
            if (request.Method == HttpMethod.Post)
            {
                lock (Posts)
                {
                    Posts.Add((id, body));
                }
            }

            return new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent($$"""{"id":"{{id}}"}""") };
        }
    }

    private sealed class Host : IWorkerHost
    {
        public List<DueReminder> Shown { get; } = [];

        public void ShowNotice(string title, string text)
        {
        }

        public void ShowReminder(DueReminder reminder, Action closed) => Shown.Add(reminder);

        public void ShowWeeklyReset(string text)
        {
        }

        public void Changed()
        {
        }

        public void Post(Action action) => action();
    }

    private sealed class NoTokens : ITokenStore
    {
        public string? Load() => null;

        public void Save(string token)
        {
        }
    }

    [Fact]
    public async Task On_Discord_the_card_reads_Took_it_Not_now_Skip_and_the_PC_card_after_says_it_was_already_taken()
    {
        var now = Morning;
        var discord = new FakeDiscord();
        var day = DateOnly.FromDateTime(Morning);
        var dose = StoreDose("Allergy pill", day, new TimeOnly(9, 0));
        var settings = new WaypointSettings(Discord: new DiscordSettings("token", "owner", "capture", "alerts", "budget"));
        var worker = new WaypointWorker(_database, settings, _folder, new Host(), exception => throw exception, new WorkerParts(
            _ => new NoTokens(),
            Clock: () => now,
            Http: () => new HttpClient(discord),
            CaptureSorter: new CountingSorter(),
            NudgePlanner: null,
            ConnectGateway: false))
        {
            RetryWait = _ => Task.CompletedTask,
        };
        worker.StartDiscord();

        worker.CheckAlerts();
        (string Id, string Body) card = default;
        await Waits.Until(() =>
        {
            lock (discord.Posts)
            {
                card = discord.Posts.FirstOrDefault(post => post.Body.Contains("Took it"));
            }

            return card.Id is not null;
        }, every: 50);

        Assert.NotNull(card.Id);
        Assert.NotNull(card.Body);
        var took = card.Body.IndexOf("\"Took it\"", StringComparison.Ordinal);
        var notNow = card.Body.IndexOf("\"Not now\"", StringComparison.Ordinal);
        var skip = card.Body.IndexOf("\"Skip\"", StringComparison.Ordinal);
        Assert.True(took < notNow && notNow < skip, card.Body);

        // The dose stays on its day until it's answered.
        Assert.Equal(day, Reload(dose).DueDate);

        now = Morning.AddMinutes(5);
        Assert.Equal("Allergy pill: marked taken at 10:05 AM.", worker.OnButtonPressed(card.Id, AlertActionKind.Done));
        Assert.Equal(day.AddDays(1), Reload(dose).DueDate);

        now = Morning.AddMinutes(20);
        Assert.Equal("Already marked taken at 10:05 AM.", _database.AnswerDose(dose.Id, day, DoseAnswer.Took, now));
        Assert.Contains("Already marked taken at 10:05 AM.", worker.OnDiscordCommand(new SlashCommand("took", new Dictionary<string, string>())).Card.Title);
        Assert.Single(Assert.Single(_database.GetDoses()).Taken);
        Assert.Equal(day.AddDays(1), Reload(dose).DueDate);
    }
}
