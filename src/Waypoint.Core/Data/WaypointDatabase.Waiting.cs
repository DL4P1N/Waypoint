using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

/// <summary>
/// Waiting on someone. The wait is a row beside an ordinary task, so the task keeps its search, reminders,
/// and history, and finishing it is the same Done as anything else. The one nudge is an ordinary reminder.
/// </summary>
public sealed partial class WaypointDatabase
{
    private const string WaitingColumns = """
        w.item_id, i.title, w.who, w.topic, w.since, w.follow_up_on, w.email, w.replied_at, w.reply_from, w.reply_subject
        """;

    private void CreateWaitingTables() => Execute("""
        CREATE TABLE IF NOT EXISTS waiting_on (
            item_id INTEGER PRIMARY KEY REFERENCES items(id),
            who TEXT NOT NULL,
            topic TEXT,
            since TEXT NOT NULL,
            follow_up_on TEXT NOT NULL,
            email TEXT,
            reminder_id INTEGER,
            replied_at TEXT,
            reply_from TEXT,
            reply_subject TEXT
        );
        """);

    /// <summary>
    /// Marks a listed item as waiting on someone, or adds a new one for it. The item is a task, so it can be
    /// searched and finished like any other. With no date given, it checks back in a few days.
    /// </summary>
    public OpReply MarkWaiting(string? who, string? title, string? itemRef, DateOnly? followUp, string? email, long? captureId, DateTime now)
    {
        var name = who?.Trim();
        if (string.IsNullOrEmpty(name))
        {
            return new OpReply("Who are you waiting on?", true);
        }

        // The task, the wait, and its nudge are one write, so a failure partway can't leave a task that waits on no one.
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var item = ItemRef.TryParse(itemRef, out var source, out var id) && source == ItemSource.Capture
            ? FindItem(connection, ItemSource.Capture, id)
            : null;
        var listed = item is { Done: false };
        if (!listed)
        {
            var newTitle = string.IsNullOrWhiteSpace(title) ? WaitingOn.TitleFor(name, null) : title.Trim();
            var itemId = InsertItem(connection, captureId ?? InsertHandTyped(connection, newTitle, now), new SortedItem(ItemKind.Task, newTitle, null, null), null, null);
            item = FindItem(connection, ItemSource.Capture, itemId)!;
        }

        var today = DateOnly.FromDateTime(now);
        var day = WaitingOn.FollowUpOr(followUp, today);
        var address = string.IsNullOrWhiteSpace(email) ? null : email.Trim();

        // A listed task is what the wait is about when its title doesn't say, as in "Refund for the headphones".
        var topic = WaitingOn.TopicOf(item!.Title) ?? (listed ? item.Title : null);

        var old = ReadWaiting(connection, item.Id);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = """
                INSERT INTO waiting_on (item_id, who, topic, since, follow_up_on, email)
                VALUES ($id, $who, $topic, $since, $day, $email)
                ON CONFLICT (item_id) DO UPDATE SET who = excluded.who, follow_up_on = excluded.follow_up_on,
                    email = COALESCE(excluded.email, waiting_on.email), replied_at = NULL, reply_from = NULL, reply_subject = NULL
                """;
            command.Parameters.AddWithValue("$id", item.Id);
            command.Parameters.AddWithValue("$who", name);
            command.Parameters.AddWithValue("$topic", (object?)topic ?? DBNull.Value);
            command.Parameters.AddWithValue("$since", FormatReminder(WhenTyped(connection, captureId, now)));
            command.Parameters.AddWithValue("$day", Day(day));
            command.Parameters.AddWithValue("$email", (object?)address ?? DBNull.Value);
            command.ExecuteNonQuery();
        }

        var waiting = ReadWaiting(connection, item.Id)!;
        PlanNudge(connection, old, waiting, new PlannedReminder(day.ToDateTime(WaitingOn.NudgeTime), WaitingOn.NudgeMessage(waiting)));
        transaction.Commit();
        return new OpReply($"Waiting on {name}: {item.Title}. I'll check in {WaitingOn.When(day, today)}.");
    }

    /// <summary>
    /// When a wait starts: when its message was typed, which is earlier than now when the sorter only got to it later.
    /// A reply can have come in between.
    /// </summary>
    private static DateTime WhenTyped(SqliteConnection connection, long? captureId, DateTime now)
    {
        if (captureId is not { } id)
        {
            return now;
        }

        using var command = connection.CreateCommand();
        command.CommandText = "SELECT created_at FROM captures WHERE id = $id";
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteScalar() is string text && DateTimeOffset.TryParse(text, CultureInfo.InvariantCulture, DateTimeStyles.None, out var typed) && typed.LocalDateTime < now
            ? typed.LocalDateTime
            : now;
    }

    /// <summary>The To do form's way in, for a new wait. It's stored the same way the sorter's op is.</summary>
    public HandAddResult AddWaitingByHand(string who, string? topic, DateOnly? followUp, string? email, DateTime now)
    {
        if (string.IsNullOrWhiteSpace(who))
        {
            return new HandAddResult(null, "Say who you're waiting on.");
        }

        var title = WaitingOn.TitleFor(who, topic);
        MarkWaiting(who, title, null, followUp, email, null, now);
        return new HandAddResult(GetOpenItems().LastOrDefault(item => item.Title == title));
    }

    /// <summary>The row menu's way in, for a task that's already listed. Only the user's own open items can wait.</summary>
    public string? MarkWaitingByHand(StoredItem item, string who, DateOnly? followUp, string? email, DateTime now)
    {
        if (item.Source != ItemSource.Capture || item.Done)
        {
            return "Only your own open items can wait on someone.";
        }

        var reply = MarkWaiting(who, null, ItemRef.Format(item), followUp, email, null, now);
        return reply.IsAnswer ? reply.Text : null;
    }

    /// <summary>"Still waiting": checks back again later, with one new nudge then. A reply that didn't settle it is let go.</summary>
    public OpReply StillWaiting(long? itemId, DateOnly? until, DateTime now)
    {
        var today = DateOnly.FromDateTime(now);
        if ((itemId is { } id ? GetWaiting().FirstOrDefault(found => found.ItemId == id) : LatestDue(today)) is not { } waiting)
        {
            return new OpReply("You're not waiting on anyone right now.", true);
        }

        var day = WaitingOn.FollowUpOr(until, today);
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "UPDATE waiting_on SET follow_up_on = $day, replied_at = NULL, reply_from = NULL, reply_subject = NULL WHERE item_id = $id";
            command.Parameters.AddWithValue("$day", Day(day));
            command.Parameters.AddWithValue("$id", waiting.ItemId);
            command.ExecuteNonQuery();
        }

        PlanNudge(connection, waiting, waiting, new PlannedReminder(day.ToDateTime(WaitingOn.NudgeTime), WaitingOn.NudgeMessage(waiting)));
        transaction.Commit();
        return new OpReply($"Still waiting on {waiting.Who}. I'll check in {WaitingOn.When(day, today)}.");
    }

    /// <summary>No longer waiting, but still something to do. The task stays and its nudge goes.</summary>
    public bool StopWaiting(long itemId)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        DropNudge(connection, ReadWaiting(connection, itemId), itemId);

        using var command = connection.CreateCommand();
        command.CommandText = "DELETE FROM waiting_on WHERE item_id = $id";
        command.Parameters.AddWithValue("$id", itemId);
        var stopped = command.ExecuteNonQuery() > 0;
        transaction.Commit();
        return stopped;
    }

    /// <summary>Every open item that's waiting, soonest follow-up first. Finished ones are left in the table for a reopen.</summary>
    public IReadOnlyList<WaitingItem> GetWaiting()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT {WaitingColumns} FROM waiting_on w JOIN items i ON i.id = w.item_id
            WHERE i.done = 0 ORDER BY w.follow_up_on, w.item_id
            """;
        var waiting = new List<WaitingItem>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            waiting.Add(ReadWaitingRow(reader));
        }

        return waiting;
    }

    /// <summary>Finds a wait by its ref, or by a word of who it's on.</summary>
    public WaitingItem? FindWaiting(string? text, DateOnly today)
    {
        var all = GetWaiting();
        if (ItemRef.TryParse(text, out var source, out var id) && source == ItemSource.Capture)
        {
            return all.FirstOrDefault(found => found.ItemId == id);
        }

        return string.IsNullOrWhiteSpace(text)
            ? LatestDue(today) ?? (all.Count == 1 ? all[0] : null)
            : all.FirstOrDefault(found => found.Who.Contains(text.Trim(), StringComparison.OrdinalIgnoreCase) || found.Title.Contains(text.Trim(), StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>A follow-up to copy, for the wait named or the one most recently due. Null when there's nothing waiting.</summary>
    public string? DraftFollowUp(string? text, DateOnly today) =>
        FindWaiting(text, today) is { } waiting ? WaitingOn.Draft(waiting) : null;

    public string DescribeWaiting(DateOnly today) => WaitingOn.Describe(GetWaiting(), today);

    /// <summary>
    /// An email came in. Each wait it answers is marked replied and gets a reminder saying so, due now. Nothing is
    /// finished for the user, since only they know if the reply settles it.
    /// </summary>
    /// <remarks>
    /// From the address the user gave, it's surely theirs, so that reminder takes the place of the planned one. Matched
    /// by name it could be someone else, so a follow-up planned for a later day stays until the user answers, and a
    /// later email that looks more like the reply takes this one's place. One planned for today or already due gives
    /// way, so there's only one thing to answer. Mail that was already matched to a wait never counts for it again,
    /// even when it's read a second time after Still waiting.
    /// </remarks>
    public IReadOnlyList<WaitingItem> NoticeReply(string address, string? name, string subject, DateTime received, DateTime? now = null)
    {
        if (WaitingOn.IsAutomatic(subject))
        {
            return [];
        }

        var theirs = GetWaiting().Where(waiting => waiting.Since < received && WaitingOn.IsReplyFrom(waiting, address, name)).ToList();
        if (theirs.Count == 0)
        {
            return [];
        }

        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var who = string.IsNullOrWhiteSpace(name) ? address : name.Trim();
        var today = DateOnly.FromDateTime(now ?? received);
        var heard = ReadHeard(connection);
        var answered = new List<WaitingItem>();
        foreach (var waiting in theirs)
        {
            var key = WaitKey(waiting.ItemId, waiting.Since);
            var last = heard.TryGetValue(key, out var before) ? before : DateTime.MinValue;
            if (received <= last || received <= waiting.RepliedAt)
            {
                continue;
            }

            heard[key] = received;
            if (!WaitingOn.IsBetterReply(waiting, subject))
            {
                continue;
            }

            using (var command = connection.CreateCommand())
            {
                command.CommandText = "UPDATE waiting_on SET replied_at = $at, reply_from = $from, reply_subject = $subject WHERE item_id = $id";
                command.Parameters.AddWithValue("$at", FormatReminder(received));
                command.Parameters.AddWithValue("$from", who);
                command.Parameters.AddWithValue("$subject", subject);
                command.Parameters.AddWithValue("$id", waiting.ItemId);
                command.ExecuteNonQuery();
            }

            var keepsFollowUp = waiting.Email is not { Length: > 0 } && waiting.FollowUpOn > today;
            PlanNudge(connection, waiting, waiting, new PlannedReminder(received, WaitingOn.ReplyMessage(waiting.Who, subject)), keepsFollowUp);
            answered.Add(waiting with { RepliedAt = received, ReplyFrom = who, ReplySubject = subject });
        }

        WriteHeard(connection, heard);
        transaction.Commit();
        return answered;
    }

    /// <summary>
    /// The user took a follow-up to send from the card saying someone wrote back, so the one planned for later would ask
    /// the same again, and goes. Any other wait keeps its reminder.
    /// </summary>
    public void FollowedUp(long itemId)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        if (ReadWaiting(connection, itemId) is { RepliedAt: not null } waiting)
        {
            DeleteReminders(connection, itemId, WaitingOn.NudgeMessage(waiting));
        }

        transaction.Commit();
    }

    /// <summary>
    /// On the follow-up day, a card saying someone wrote back that's still unanswered gives way to the follow-up, so the
    /// two are never up together.
    /// </summary>
    public void LetFollowUpsTakeOver(DateTime now)
    {
        using var lease = Connect(out var connection);
        var twice = new List<long>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = """
                SELECT w.item_id FROM waiting_on w JOIN reminders r ON r.item_id = w.item_id
                WHERE w.replied_at IS NOT NULL AND r.remind_at <= $now GROUP BY w.item_id HAVING COUNT(*) > 1
                """;
            command.Parameters.AddWithValue("$now", FormatReminder(now));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                twice.Add(reader.GetInt64(0));
            }
        }

        foreach (var itemId in twice)
        {
            using var transaction = Begin(connection);
            if (ReadWaiting(connection, itemId) is { } waiting && IsDueWith(connection, itemId, WaitingOn.NudgeMessage(waiting), now))
            {
                DeleteReminders(connection, itemId, WaitingOn.ReplyMessage(waiting.Who, waiting.ReplySubject ?? ""));
            }

            transaction.Commit();
        }
    }

    private static bool IsDueWith(SqliteConnection connection, long itemId, string message, DateTime now)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT EXISTS (SELECT 1 FROM reminders WHERE item_id = $item AND message = $message AND remind_at <= $now)";
        command.Parameters.AddWithValue("$item", itemId);
        command.Parameters.AddWithValue("$message", message);
        command.Parameters.AddWithValue("$now", FormatReminder(now));
        return command.ExecuteScalar() is 1L;
    }

    /// <summary>
    /// Every wait here, finished ones too, with a key that stays the same through Still waiting and sync, for keeping
    /// track of which ones the mailbox has been read for.
    /// </summary>
    public IReadOnlyList<WaitStart> GetWaitStarts()
    {
        using var lease = Connect(out var connection);
        return ReadWaitStarts(connection);
    }

    /// <summary>Takes every wait here as having had its mail up to <paramref name="readTo"/> looked at.</summary>
    public void TakeWaitsAsHeard(DateTime readTo)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var heard = ReadHeard(connection);
        foreach (var wait in ReadWaitStarts(connection))
        {
            heard[wait.Key] = heard.TryGetValue(wait.Key, out var before) && before > readTo ? before : readTo;
        }

        WriteHeard(connection, heard);
        transaction.Commit();
    }

    /// <summary>
    /// When the last email matched to each wait came in, a line for each: the wait's key, a space, and the time. Kept on
    /// this PC only, since only it reads email, and apart from how far the mailbox was read, so disconnecting email and
    /// connecting it again doesn't bring back a reply the user already said Still waiting to.
    /// </summary>
    private const string HeardKey = "waiting_heard";

    private static string WaitKey(long itemId, DateTime since) => $"{itemId.ToString(CultureInfo.InvariantCulture)}|{FormatReminder(since)}";

    private static List<WaitStart> ReadWaitStarts(SqliteConnection connection)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT w.item_id, w.since, i.done = 0 AND w.replied_at IS NULL FROM waiting_on w JOIN items i ON i.id = w.item_id ORDER BY w.item_id";
        var waits = new List<WaitStart>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            var since = DateTime.Parse(reader.GetString(1), CultureInfo.InvariantCulture);
            waits.Add(new WaitStart(WaitKey(reader.GetInt64(0), since), since, reader.GetInt64(2) != 0));
        }

        return waits;
    }

    private static Dictionary<string, DateTime> ReadHeard(SqliteConnection connection)
    {
        var heard = new Dictionary<string, DateTime>(StringComparer.Ordinal);
        foreach (var line in (ReadPreference(connection, HeardKey) ?? "").Split('\n', StringSplitOptions.RemoveEmptyEntries))
        {
            if (line.Split(' ') is [var key, var at] && DateTime.TryParse(at, CultureInfo.InvariantCulture, out var time))
            {
                heard[key] = time;
            }
        }

        return heard;
    }

    /// <summary>Lines for waits that are gone are left out, so the list never outgrows them.</summary>
    private static void WriteHeard(SqliteConnection connection, Dictionary<string, DateTime> heard)
    {
        var here = ReadWaitStarts(connection).Select(wait => wait.Key).ToHashSet(StringComparer.Ordinal);
        WritePreference(connection, HeardKey, string.Join('\n', heard.Where(entry => here.Contains(entry.Key)).Select(entry => $"{entry.Key} {FormatReminder(entry.Value)}")));
    }

    /// <summary>
    /// Takes out waits whose follow-up day hasn't come, for anything that picks what to do next.
    /// They still show on the Waiting on filter and in search.
    /// </summary>
    public IReadOnlyList<StoredItem> WithoutQuietWaiting(IEnumerable<StoredItem> items, DateOnly today)
    {
        var quiet = GetWaiting().Where(waiting => !waiting.IsDue(today)).Select(waiting => waiting.ItemId).ToHashSet();
        return items.Where(item => item.Source != ItemSource.Capture || !quiet.Contains(item.Id)).ToList();
    }

    /// <summary>The short replies to a nudge. Null when the word isn't one, or there's nothing waiting for it to answer.</summary>
    public OpReply? ApplyWaitingWord(WaitingWord word, DateTime now)
    {
        var today = DateOnly.FromDateTime(now);
        if (LatestDue(today) is not { } waiting)
        {
            return null;
        }

        if (word == WaitingWord.StillWaiting)
        {
            return StillWaiting(waiting.ItemId, null, now);
        }

        FollowedUp(waiting.ItemId);
        return new OpReply(WaitingOn.DraftReply(waiting), true);
    }

    /// <summary>The wait a reminder is the nudge for, so its card offers Follow up, Still waiting, and Done. Null for any other reminder.</summary>
    public WaitingItem? WaitingFor(DueReminder reminder) =>
        reminder.Item.Source == ItemSource.Capture ? GetWaiting().FirstOrDefault(waiting => waiting.ItemId == reminder.Item.Id) : null;

    /// <summary>The wait whose nudge came most recently, which is the one a short reply is about.</summary>
    private WaitingItem? LatestDue(DateOnly today) =>
        GetWaiting().Where(waiting => waiting.IsDue(today))
            .OrderByDescending(waiting => waiting.RepliedAt ?? waiting.FollowUpOn.ToDateTime(WaitingOn.NudgeTime))
            .FirstOrDefault();

    /// <summary>
    /// A new nudge replaces the last. With <paramref name="keepsFollowUp"/>, only the one about an earlier reply goes, and
    /// the follow-up planned for later stays beside the new one. The new one is added before the old one goes, so it
    /// can't be given the id of one whose card is still up.
    /// </summary>
    private static void PlanNudge(SqliteConnection connection, WaitingItem? old, WaitingItem waiting, PlannedReminder nudge, bool keepsFollowUp = false)
    {
        var last = NudgeRows(connection, old, waiting.ItemId, onlyReply: keepsFollowUp);
        AddReminder(connection, waiting.ItemId, nudge);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "UPDATE waiting_on SET reminder_id = last_insert_rowid() WHERE item_id = $id";
            command.Parameters.AddWithValue("$id", waiting.ItemId);
            command.ExecuteNonQuery();
        }

        foreach (var id in last)
        {
            DeleteReminder(connection, waiting.ItemId, id);
        }
    }

    private static void DropNudge(SqliteConnection connection, WaitingItem? waiting, long itemId)
    {
        foreach (var id in NudgeRows(connection, waiting, itemId))
        {
            DeleteReminder(connection, itemId, id);
        }
    }

    /// <summary>
    /// The wait's nudges, whichever device made them. The phone's nudge comes in through sync as a plain reminder, and a
    /// sync rewrites an item's reminders with new ids, so reminder_id only finds one the PC made and still holds. The
    /// rest are found as the phone finds them: the reminders that say the nudge's words. With
    /// <paramref name="onlyReply"/>, just those saying they wrote back.
    /// </summary>
    private static List<long> NudgeRows(SqliteConnection connection, WaitingItem? waiting, long itemId, bool onlyReply = false)
    {
        using var command = connection.CreateCommand();
        command.CommandText = onlyReply
            ? "SELECT id FROM reminders WHERE item_id = $item AND message = $reply"
            : "SELECT id FROM reminders WHERE item_id = $item AND (id = $held OR message IN ($nudge, $reply))";
        command.Parameters.AddWithValue("$item", itemId);
        command.Parameters.AddWithValue("$held", (object?)ReadReminderId(connection, itemId) ?? DBNull.Value);
        command.Parameters.AddWithValue("$nudge", waiting is null ? DBNull.Value : WaitingOn.NudgeMessage(waiting));
        command.Parameters.AddWithValue("$reply", waiting is null ? DBNull.Value : WaitingOn.ReplyMessage(waiting.Who, waiting.ReplySubject ?? ""));
        var rows = new List<long>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            rows.Add(reader.GetInt64(0));
        }

        return rows;
    }

    private static void DeleteReminders(SqliteConnection connection, long itemId, string message)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "DELETE FROM reminders WHERE item_id = $item AND message = $message";
        command.Parameters.AddWithValue("$item", itemId);
        command.Parameters.AddWithValue("$message", message);
        command.ExecuteNonQuery();
    }

    private static long? ReadReminderId(SqliteConnection connection, long itemId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT reminder_id FROM waiting_on WHERE item_id = $id";
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() is long id ? id : null;
    }

    /// <summary>Reminder ids are reused once freed, so the nudge is only taken if it's still this item's.</summary>
    private static void DeleteReminder(SqliteConnection connection, long itemId, long reminderId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "DELETE FROM reminders WHERE id = $id AND item_id = $item";
        command.Parameters.AddWithValue("$id", reminderId);
        command.Parameters.AddWithValue("$item", itemId);
        command.ExecuteNonQuery();
    }

    private static WaitingItem? ReadWaiting(SqliteConnection connection, long itemId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT {WaitingColumns} FROM waiting_on w JOIN items i ON i.id = w.item_id WHERE w.item_id = $id";
        command.Parameters.AddWithValue("$id", itemId);
        using var reader = command.ExecuteReader();
        return reader.Read() ? ReadWaitingRow(reader) : null;
    }

    private static WaitingItem ReadWaitingRow(SqliteDataReader reader) => new(
        reader.GetInt64(0),
        reader.GetString(1),
        reader.GetString(2),
        reader.IsDBNull(3) ? null : reader.GetString(3),
        DateTime.Parse(reader.GetString(4), CultureInfo.InvariantCulture),
        DateOnly.Parse(reader.GetString(5), CultureInfo.InvariantCulture),
        reader.IsDBNull(6) ? null : reader.GetString(6),
        reader.IsDBNull(7) ? null : DateTime.Parse(reader.GetString(7), CultureInfo.InvariantCulture),
        reader.IsDBNull(8) ? null : reader.GetString(8),
        reader.IsDBNull(9) ? null : reader.GetString(9));
}

/// <summary>When a wait started, and whether it's still open with no reply. The key names it from one check to the next.</summary>
public sealed record WaitStart(string Key, DateTime Since, bool Unanswered);
