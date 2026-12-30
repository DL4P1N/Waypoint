using System.Globalization;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// What a phone's ring comes to on the PC (docs/design/sync-design.md 3): a dose's card is for the day the phone's reminder
/// was for, a day already answered here shows no card, and an answer never lands on another day. All made up.
/// </summary>
public sealed class RingCardTests : IDisposable
{
    // Read once per test rather than once per run, so a run that goes past midnight still sees one day in each test.
    private readonly DateOnly Today = DateOnly.FromDateTime(DateTime.Now);
    private readonly TempDatabase _place = new();

    public RingCardTests() => _place.Database.TurnSyncOn(new string('a', 32), DateTimeOffset.UtcNow);

    public void Dispose() => _place.Dispose();

    private WaypointDatabase Database => _place.Database;

    private DateOnly Tomorrow => Today.AddDays(1);

    private static DateTime At(DateOnly day, int hour, int minute) => day.ToDateTime(new TimeOnly(hour, minute));

    /// <summary>A moment as ring carries it.</summary>
    private static string Wire(DateOnly day, int hour, int minute) => At(day, hour, minute).ToString("yyyy-MM-ddTHH:mm:ss", CultureInfo.InvariantCulture);

    private StoredItem Store(string title, int hour, int minute, bool dose = true, Recurrence? recurs = null, bool repeats = true)
    {
        Database.CompleteCapture(Database.AddCapture(title),
            [new SortedItem(ItemKind.Reminder, title, Today, null, new TimeOnly(hour, minute), Recurs: repeats ? recurs ?? new Recurrence(RecurrenceUnit.Day) : null, Dose: dose)]);
        return Database.GetOpenItems().Single(item => item.Title == title);
    }

    private StoredItem Reload(StoredItem item) => Database.GetOpenItems().Single(open => open.Id == item.Id);

    private string Uid(StoredItem item) => Database.ItemUid(item.Id)!;

    private IReadOnlyList<DateOnly> TakenDays(StoredItem item) =>
        Database.GetDoses().Single(dose => dose.Item.Id == item.Id).Taken.Select(taken => taken.DueOn).Order().ToList();

    /// <summary>The phone settled its reminder before it rang, and the ring's record cleared it here too.</summary>
    private void ClearedByTheRing(StoredItem item, DateTime now)
    {
        foreach (var due in Database.GetDueReminders(now).Where(due => due.Item.Id == item.Id))
        {
            Database.DismissReminder(due);
        }
    }

    private void Run(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    [Fact]
    public void A_dose_taken_here_before_the_phone_rings_shows_no_card_and_tomorrows_stays()
    {
        var dose = Store("Made up morning pill", 8, 0);
        Assert.True(Database.TakeDose(dose, At(Today, 7, 50)).Recorded);
        Assert.Equal(Tomorrow, Reload(dose).DueDate);

        // The phone hasn't synced, so its 8:00 alarm rings this PC about today's.
        var ring = Database.FindRingCard(Uid(dose), Wire(Today, 8, 0), Today, followUp: false);

        Assert.Equal(RingCardState.Answered, ring.State);
        Assert.Null(ring.Reminder);
        Assert.Equal([Today], TakenDays(dose));
        Assert.Equal(Tomorrow, Reload(dose).DueDate);
    }

    [Fact]
    public void A_phone_from_before_the_day_was_sent_is_told_the_same()
    {
        var dose = Store("Made up morning pill", 8, 0);
        Database.TakeDose(dose, At(Today, 7, 50));

        // It says no day, but its record still has the dose on today.
        Assert.Equal(RingCardState.Answered, Database.FindRingCard(Uid(dose), Wire(Today, 8, 0), phoneDay: Today).State);
    }

    [Fact]
    public void A_dose_nobody_answered_shows_its_card_for_the_day_the_phone_said()
    {
        var dose = Store("Made up morning pill", 8, 0);
        ClearedByTheRing(dose, At(Today, 8, 0));

        foreach (var ring in new[]
                 {
                     Database.FindRingCard(Uid(dose), Wire(Today, 8, 0), Today, followUp: false),
                     Database.FindRingCard(Uid(dose), Wire(Today, 8, 0), phoneDay: Today),
                 })
        {
            Assert.Equal(RingCardState.Show, ring.State);
            Assert.Equal(0, ring.Reminder!.Id);
            Assert.Equal(Today, ring.Reminder.DoseDay);
            Assert.False(ring.Reminder.IsFollowUp);
        }
    }

    [Fact]
    public void A_skipped_day_shows_no_card_and_an_undone_one_shows_again()
    {
        var skipped = Store("Made up allergy pill", 8, 0);
        var undone = Store("Made up vitamin", 8, 0);
        Database.AnswerDose(skipped.Id, Today, DoseAnswer.Skip, At(Today, 8, 5));
        Database.TakeDose(undone, At(Today, 8, 5));

        Assert.Equal(RingCardState.Answered, Database.FindRingCard(Uid(skipped), Wire(Today, 8, 0), Today, followUp: false).State);
        Assert.Equal(RingCardState.Answered, Database.FindRingCard(Uid(undone), Wire(Today, 8, 0), Today, followUp: false).State);

        // Took it and Skip taken back in History: the day is to answer again.
        Database.SetDone(Reload(undone), false);
        Database.SetDone(Reload(skipped), false);

        foreach (var dose in new[] { skipped, undone })
        {
            var ring = Database.FindRingCard(Uid(dose), Wire(Today, 8, 0), Today, followUp: false);
            Assert.Equal(RingCardState.Show, ring.State);
            Assert.Equal(Today, ring.Reminder!.DoseDay);
            Assert.Equal(Today, Reload(dose).DueDate);
        }
    }

    [Fact]
    public void Several_doses_in_one_ring_are_each_told_apart()
    {
        var taken = Store("Made up morning pill", 8, 0);
        var open = Store("Made up vitamin", 8, 0);
        var skipped = Store("Made up allergy pill", 8, 0);
        var errand = Store("Made up errand", 8, 0, dose: false, repeats: false);
        Database.TakeDose(taken, At(Today, 7, 50));
        Database.AnswerDose(skipped.Id, Today, DoseAnswer.Skip, At(Today, 7, 55));

        var states = new[] { taken, open, skipped, errand }.Select(item => Database.FindRingCard(Uid(item), Wire(Today, 8, 0), Today, followUp: false).State);

        Assert.Equal([RingCardState.Answered, RingCardState.Show, RingCardState.Answered, RingCardState.Show], states);
    }

    [Fact]
    public void A_late_ring_for_days_taken_here_while_the_phone_was_off_shows_nothing()
    {
        var dose = Store("Made up morning pill", 8, 0);
        Database.TakeDose(dose, At(Today, 8, 5));
        Database.TakeDose(Reload(dose), At(Tomorrow, 8, 1));

        // Back on at 10:00 the next day, the phone rings about that morning's.
        Assert.Equal(RingCardState.Answered, Database.FindRingCard(Uid(dose), Wire(Tomorrow, 8, 0), Tomorrow, followUp: false).State);
        Assert.Equal(RingCardState.Answered, Database.FindRingCard(Uid(dose), Wire(Tomorrow, 8, 0), phoneDay: Tomorrow).State);
        Assert.Equal(Tomorrow.AddDays(1), Reload(dose).DueDate);
        Assert.Equal([Today, Tomorrow], TakenDays(dose));
    }

    [Fact]
    public void A_day_that_only_went_past_at_midnight_still_gets_its_late_card_and_its_answer_is_for_that_day()
    {
        var dose = Store("Made up night pill", 23, 50);
        Database.MoveOnPastDoses(At(Tomorrow, 0, 0));
        Assert.Equal(Tomorrow, Reload(dose).DueDate);

        var ring = Database.FindRingCard(Uid(dose), Wire(Today, 23, 50), Today, followUp: false);

        Assert.Equal(RingCardState.Show, ring.State);
        Assert.Equal(Today, ring.Reminder!.DoseDay);

        // Skip has no day left to let go, so it changes nothing.
        Assert.Equal("Made up night pill has already moved on to its next time.", Database.AnswerDose(dose.Id, Today, DoseAnswer.Skip, At(Tomorrow, 0, 8), ring.Reminder));
        Assert.Empty(TakenDays(dose));
        Assert.Equal(Tomorrow, Reload(dose).DueDate);

        Assert.Equal("Made up night pill: marked taken at 12:10 AM, for yesterday's dose.", Database.AnswerDose(dose.Id, ring.Reminder.DoseDay!.Value, DoseAnswer.Took, At(Tomorrow, 0, 10), ring.Reminder));
        Assert.Equal([Today], TakenDays(dose));
        Assert.Equal(Tomorrow, Reload(dose).DueDate);
        Assert.Contains(Database.GetDueReminders(At(Tomorrow, 23, 50)), due => due.Item.Id == dose.Id && due.DoseDay == Tomorrow);

        // Rung about again, it has nothing left to answer.
        Assert.Equal(RingCardState.Answered, Database.FindRingCard(Uid(dose), Wire(Today, 23, 50), Today, followUp: false).State);
    }

    [Fact]
    public void Not_now_back_after_midnight_is_for_the_night_it_was_set_and_has_no_not_now()
    {
        // Not now on the phone at 11:53 PM, back at 12:03 AM. Midnight moved the dose on here, and the ring's record
        // took the reminder that was coming back off this PC.
        var dose = Store("Made up night pill", 23, 50);
        Database.MoveOnPastDoses(At(Tomorrow, 0, 0));

        var ring = Database.FindRingCard(Uid(dose), Wire(Tomorrow, 0, 3), Today, followUp: true);

        Assert.Equal(RingCardState.Show, ring.State);
        var card = ring.Reminder!;
        Assert.True(card.IsFollowUp);
        Assert.Equal(Today, card.DoseDay);

        Database.AnswerDose(dose.Id, card.DoseDay!.Value, DoseAnswer.Took, At(Tomorrow, 0, 4), card);

        // Last night's is the one marked, and tonight's reminder still comes.
        Assert.Equal([Today], TakenDays(dose));
        Assert.Equal(Tomorrow, Reload(dose).DueDate);
        Assert.Contains(Database.GetDueReminders(At(Tomorrow, 23, 50)), due => due.Item.Id == dose.Id && due.DoseDay == Tomorrow);
    }

    [Fact]
    public void Not_now_back_after_midnight_from_a_phone_that_names_no_day_isnt_guessed()
    {
        var dose = Store("Made up night pill", 23, 50);
        Database.MoveOnPastDoses(At(Tomorrow, 0, 0));

        // The phone's record has the dose on tonight by then. Whether 12:03 AM is last night's Not now or a reminder set
        // long ahead of tonight's, nothing here says: no card, and the phone rings.
        var ring = Database.FindRingCard(Uid(dose), Wire(Tomorrow, 0, 3), phoneDay: Tomorrow);

        Assert.Equal(RingCardState.NotHere, ring.State);
        Assert.Empty(TakenDays(dose));
        Assert.Equal(Tomorrow, Reload(dose).DueDate);
    }

    [Fact]
    public void A_reminder_row_still_here_says_what_a_ring_without_a_day_is_for()
    {
        // Not now on this PC's own card, kept with its night. A ring without a day finds that row.
        var dose = Store("Made up night pill", 23, 50);
        var first = Assert.Single(Database.GetDueReminders(At(Today, 23, 50)), due => due.Item.Id == dose.Id);
        Database.AnswerDose(dose.Id, Today, DoseAnswer.NotNow, At(Today, 23, 53), first);
        Database.MoveOnPastDoses(At(Tomorrow, 0, 0));

        var ring = Database.FindRingCard(Uid(dose), Wire(Tomorrow, 0, 3), phoneDay: Tomorrow);

        Assert.Equal(RingCardState.Show, ring.State);
        Assert.NotEqual(0, ring.Reminder!.Id);
        Assert.True(ring.Reminder.IsFollowUp);
        Assert.Equal(Today, ring.Reminder.DoseDay);
    }

    [Fact]
    public void A_reminder_set_ahead_of_a_dose_due_just_after_midnight_is_for_that_dose()
    {
        // 12:30 AM tomorrow, with a reminder an hour ahead: the phone's card at 11:30 PM is for tomorrow's.
        var dose = Store("Made up late pill", 0, 30);
        Database.TakeDose(dose, At(Today, 0, 35));
        Assert.Equal(Tomorrow, Reload(dose).DueDate);

        foreach (var ring in new[]
                 {
                     Database.FindRingCard(Uid(dose), Wire(Today, 23, 30), Tomorrow, followUp: false),
                     Database.FindRingCard(Uid(dose), Wire(Today, 23, 30), phoneDay: Tomorrow),
                 })
        {
            Assert.Equal(RingCardState.Show, ring.State);
            Assert.Equal(Tomorrow, ring.Reminder!.DoseDay);
        }

        // Today's being taken doesn't answer tomorrow's.
        Assert.Equal([Today], TakenDays(dose));
    }

    [Fact]
    public void A_plain_reminder_back_from_not_now_keeps_its_mark_so_not_now_isnt_offered_twice()
    {
        var errand = Store("Made up errand", 16, 0, dose: false, repeats: false);
        ClearedByTheRing(errand, At(Today, 16, 0));

        var first = Database.FindRingCard(Uid(errand), Wire(Today, 16, 0), Today, followUp: false).Reminder!;
        var back = Database.FindRingCard(Uid(errand), Wire(Today, 16, 10), Today, followUp: true).Reminder!;
        var older = Database.FindRingCard(Uid(errand), Wire(Today, 16, 10)).Reminder!;

        Assert.True(TransitionAssist.OffersNotNow(first));
        Assert.False(TransitionAssist.OffersNotNow(back));
        Assert.Null(back.DoseDay);
        // A phone from before the mark: as it always was.
        Assert.True(TransitionAssist.OffersNotNow(older));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void Done_on_a_repeating_reminders_card_is_for_the_day_it_rang_and_never_uses_up_the_next(bool pastIsHere)
    {
        // The phone moves a repeating reminder on as it goes out, and the ring's record does the same here.
        var bins = Store("Made up bins", 9, 0, dose: false);
        var due = Assert.Single(Database.GetDueReminders(At(Today, 9, 0)));
        Database.SettleSentReminder(due, At(Today, 9, 0));
        Assert.Equal(Tomorrow, Reload(bins).DueDate);
        if (!pastIsHere)
        {
            // The phone's own History hasn't come yet.
            Run("DELETE FROM item_history");
        }

        var card = Database.FindRingCard(Uid(bins), due.RemindAt!, Today, followUp: false).Reminder!;
        Database.FinishFromCard(card);

        Assert.Equal(Tomorrow, Reload(bins).DueDate);
        Assert.Contains(Database.GetDueReminders(At(Tomorrow, 23, 59)), next => next.Item.Id == bins.Id);
        var history = Database.GetHistory().Where(entry => entry.ItemId == bins.Id).Select(entry => (entry.Action, entry.DueDate));
        // With the phone's Past still to come, the answer is kept as a Done of its own, which the merge joins with it.
        Assert.Equal([(HistoryAction.Done, (DateOnly?)Today)], history);
    }

    [Fact]
    public void Done_on_a_ring_card_reads_done_after_the_phones_past_for_that_day_arrives()
    {
        // The phone moves a repeating reminder on as it goes out and rings straight away. Its ring's record moves the
        // item on here too, but the Past it wrote only comes at its next sync, after the card is up and answered.
        var bins = Store("Made up bins", 9, 0, dose: false);
        var due = Assert.Single(Database.GetDueReminders(At(Today, 9, 0)));
        Run($"DELETE FROM reminders WHERE item_id = {bins.Id}; UPDATE items SET due_date = '{Tomorrow:yyyy-MM-dd}' WHERE id = {bins.Id}");

        Database.FinishFromCard(Database.FindRingCard(Uid(bins), due.RemindAt!, Today, followUp: false).Reminder!);

        const string phone = "2f7ae4ac000000000000000000000000";
        var stamp = $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - 30_000:D13}-0000-2f7ae4ac";
        var past = new JsonObject
        {
            ["t"] = "item_history",
            ["u"] = "1f000000-0000-4000-8000-0000000000c3",
            ["born"] = stamp,
            ["gone"] = null,
            ["g"] = new JsonObject
            {
                ["entry"] = new JsonObject
                {
                    ["s"] = stamp,
                    ["v"] = new JsonObject
                    {
                        ["happened_at"] = Wire(Today, 9, 0), ["action"] = "Past", ["item"] = Uid(bins), ["kind"] = "Reminder", ["title"] = "Made up bins",
                        ["due_date"] = Today.ToString("O"), ["next_due_date"] = Tomorrow.ToString("O"), ["usual_date"] = null, ["reminders"] = null, ["undoes"] = null,
                    },
                },
                ["shown"] = new JsonObject { ["s"] = stamp, ["v"] = new JsonObject { ["hidden"] = false } },
            },
        };
        var store = new PcSyncStore(Database, new string('a', 32), Path.Combine(_place.Folder, "sync-cursors.json"), PcMergeVectorChecks.Zone);
        store.Stage(phone, [SyncJson.FromJson(past)]);
        Assert.Null(store.MergeStaged(phone, new SyncCursor("e", 1), DateTimeOffset.UtcNow).Refused);

        // Answered Done on this PC, so History says Done, and the next time is untouched.
        var history = Database.GetHistory().Where(entry => entry.ItemId == bins.Id).Select(entry => (entry.Action, entry.DueDate));
        Assert.Equal([(HistoryAction.Done, (DateOnly?)Today)], history);
        Assert.Equal(Tomorrow, Reload(bins).DueDate);
    }

    [Fact]
    public void Done_on_a_card_whose_item_is_still_on_its_day_finishes_it_as_ever()
    {
        var bins = Store("Made up bins", 9, 0, dose: false);
        var errand = Store("Made up errand", 9, 0, dose: false, repeats: false);

        Database.FinishFromCard(Database.FindRingCard(Uid(bins), Wire(Today, 9, 0), Today, followUp: false).Reminder!);
        Database.FinishFromCard(Database.FindRingCard(Uid(errand), Wire(Today, 9, 0), Today, followUp: false).Reminder!);

        Assert.Equal(Tomorrow, Reload(bins).DueDate);
        Assert.DoesNotContain(Database.GetOpenItems(), item => item.Id == errand.Id);
        Assert.Contains(Database.GetHistory(), entry => entry.ItemId == bins.Id && entry.Action == HistoryAction.Done && entry.DueDate == Today);
    }

    [Fact]
    public void An_item_done_or_deleted_here_is_answered_and_one_that_isnt_here_isnt()
    {
        var done = Store("Made up errand", 16, 0, dose: false, repeats: false);
        var deleted = Store("Made up call", 16, 0, dose: false, repeats: false);
        Database.SetDone(done, true);
        Run($"UPDATE items SET canceled = 1 WHERE id = {deleted.Id}");

        Assert.Equal(RingCardState.Answered, Database.FindRingCard(Database.ItemUid(done.Id)!, Wire(Today, 16, 0)).State);
        Assert.Equal(RingCardState.Answered, Database.FindRingCard(Database.ItemUid(deleted.Id)!, Wire(Today, 16, 0), Today, followUp: false).State);
        Assert.Equal(RingCardState.NotHere, Database.FindRingCard("no-such-uid", Wire(Today, 16, 0)).State);
    }

    [Fact]
    public void A_not_now_still_coming_back_goes_once_a_phone_marked_that_night_taken()
    {
        var taken = Store("Made up night pill", 23, 50);
        var open = Store("Made up evening pill", 23, 50);
        foreach (var dose in new[] { taken, open })
        {
            var card = Assert.Single(Database.GetDueReminders(At(Today, 23, 50)), due => due.Item.Id == dose.Id);
            Database.AnswerDose(dose.Id, Today, DoseAnswer.NotNow, At(Today, 23, 53), card);
        }

        Database.MoveOnPastDoses(At(Tomorrow, 0, 0));
        Assert.Equal(2, Database.GetDueReminders(At(Tomorrow, 0, 3)).Count(due => due.IsFollowUp));

        // The phone's Took it for last night comes by sync and leaves the reminders as they were.
        Run($"INSERT INTO dose_taken (item_id, due_on, taken_at) VALUES ({taken.Id}, '{Today:yyyy-MM-dd}', '{Wire(Tomorrow, 0, 1)}')");
        Database.MoveOnPastDoses(At(Tomorrow, 0, 2));

        var back = Assert.Single(Database.GetDueReminders(At(Tomorrow, 0, 3)));
        Assert.Equal(open.Id, back.Item.Id);
        Assert.Equal(Today, back.DoseDay);
        // Tonight's own reminders are untouched.
        Assert.Equal(2, Database.GetDueReminders(At(Tomorrow, 23, 50)).Count(due => !due.IsFollowUp));
    }
}
