using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    private const string ItemColumns = "id, kind, title, due_date, amount_cents, done, due_time, parent_item_id, parent_event_id, recurrence, dose";
    // The whole text kept under a shortened title, read after ItemColumns for To do. A note's body is the note itself, so it stays behind.
    private const string ItemBody = "CASE WHEN kind = 'Note' THEN NULL ELSE body END";
    // A date the user set wins over the feed's, which keeps updating underneath it.
    private const string EventDueDate = "COALESCE(due_override, due_date)";
    private const string EventDueAt = "CASE WHEN due_override IS NULL THEN due_at ELSE due_override_at END";
    // The last day an event covers. end_date is the day after it, as in iCalendar. One the user moved is on that one day.
    private const string EventLastDay = "CASE WHEN due_override IS NULL AND due_at IS NULL AND end_date > due_date THEN date(end_date, '-1 day') ELSE COALESCE(due_override, due_date) END";
    // The type is always sixth, so a reader of these columns finds it by name whatever comes after.
    private const string EventColumns = $"id, title, course, {EventDueDate}, {EventDueAt}, done, type, CASE WHEN due_override IS NULL THEN ends_at END AS ends_at, {EventLastDay} AS last_day";
    private const string NudgesPlanned = "planned";
    private const string NudgesSkipped = "skipped";
    private const string MonthlyBudgetKey = "monthly_budget_cents";
    private const int MaxRecentlyFinished = 15;

    // Whether an event not done yet can still be on To do: through its last day, and a deadline until it's done, for as
    // far back as a calendar read looks (plan 2.6). Android's CalendarTodo keeps the same days.
    private const string EventStillOn = $"({EventLastDay} >= $today OR (type = 'Deadline' AND {EventLastDay} >= date($today, '-30 day')))";

    // A step stays out of sight once its parent is closed or past, and comes back if the parent reopens.
    private const string StepIsLive = $"""
        (parent_item_id IS NULL OR parent_item_id IN (SELECT id FROM items WHERE done = 0))
        AND (parent_event_id IS NULL OR parent_event_id IN (SELECT id FROM calendar_events WHERE done = 0 AND {EventStillOn}))
        """;

    private static readonly TimeOnly EndOfDay = new(23, 59);

    public void SetMonthlyBudget(long cents) => SetPreference(MonthlyBudgetKey, cents.ToString(CultureInfo.InvariantCulture));

    /// <summary>Today's spending room, or null until a budget has been set.</summary>
    public long? GetSafeToSpend(DateOnly today) =>
        SpendingSoFar(today) is { } spent ? Briefing.SafeToSpendToday(spent.Budget, spent.Before, spent.Today, today) : null;

    /// <summary>Why safe to spend is $0.00 today, or null when there's room or no budget.</summary>
    public string? GetSafeToSpendReason(DateOnly today) =>
        SpendingSoFar(today) is { } spent ? Briefing.SafeToSpendReason(spent.Budget, spent.Before, spent.Today, today) : null;

    private (long Budget, long Before, long Today)? SpendingSoFar(DateOnly today)
    {
        if (GetPreference(MonthlyBudgetKey) is not { } budget)
        {
            return null;
        }

        var monthStart = new DateOnly(today.Year, today.Month, 1);
        var spentToday = GetSpentCents(today, today);
        var spentBefore = today > monthStart ? GetSpentCents(monthStart, today.AddDays(-1)) : 0;
        return (long.Parse(budget, CultureInfo.InvariantCulture), spentBefore, spentToday);
    }

    /// <summary>Total expenses in a date range. Checked-off expenses count, and canceled ones don't.</summary>
    private long GetSpentCents(DateOnly from, DateOnly through)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT COALESCE(SUM(i.amount_cents - {RepaidSql("i")}), 0) FROM items i JOIN captures c ON c.id = i.capture_id
            WHERE i.kind = 'Expense' AND i.canceled = 0 AND i.one_off = 0 AND {CountedSql("i")}
              AND {SpentInRange}
            """;
        command.Parameters.AddWithValue("$from", from.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", through.ToString("O", CultureInfo.InvariantCulture));
        return (long)command.ExecuteScalar()!;
    }

    /// <summary>Open items, soonest first. Calendar events from past days are left out, except a deadline that isn't done.</summary>
    public IReadOnlyList<StoredItem> GetOpenItems() => GetOpenItems(DateOnly.FromDateTime(DateTime.Now));

    /// <summary>The open items as they are on <paramref name="today"/>, which decides the calendar events that show.</summary>
    public IReadOnlyList<StoredItem> GetOpenItems(DateOnly today)
    {
        using var lease = Connect(out var connection);
        var items = new List<StoredItem>();

        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {ItemColumns}, {ItemBody} FROM items WHERE done = 0 AND {StepIsLive} ORDER BY id";
            command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (ReadItemWithBody(reader) is { } item)
                {
                    items.Add(item);
                }
            }
        }

        using (var command = connection.CreateCommand())
        {
            // Each type shows for its own stretch of days (plan 2.6), each event once, and classes and shifts never.
            command.CommandText = $"""
                SELECT {EventColumns} FROM calendar_events
                WHERE done = 0 AND {EventStillOn} AND {EventOnToDo("calendar_events")} AND {EventShows("calendar_events")}
                ORDER BY id
                """;
            command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$examLast", today.AddDays(ExamShowsDaysAhead).ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$tomorrow", today.AddDays(1).ToString("O", CultureInfo.InvariantCulture));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                items.Add(OnItsDay(ReadEvent(reader), today));
            }
        }

        return ItemGroups.InDueOrder(items);
    }

    /// <summary>Items finished since <paramref name="since"/>, newest first, so they can be undone.</summary>
    public IReadOnlyList<StoredItem> GetRecentlyFinished(DateTime since)
    {
        using var lease = Connect(out var connection);
        var finished = new List<(string At, StoredItem Item)>();

        using (var command = connection.CreateCommand())
        {
            // An expense carries the card it came in on, so the sorter can tell same-named charges apart.
            command.CommandText = $"SELECT {ItemColumns}, done_at, (SELECT text FROM captures WHERE id = items.capture_id) FROM items WHERE done = 1 AND done_at >= $since AND {CountedSql("items")}";
            command.Parameters.AddWithValue("$since", FormatReminder(since));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (ReadItem(reader) is not { } item)
                {
                    continue;
                }

                finished.Add((reader.GetString(11), item.Kind == ItemKind.Expense && !reader.IsDBNull(12) && reader.GetString(12).StartsWith(SpendingRow.ImportedPrefix, StringComparison.Ordinal)
                    ? item with { Account = reader.GetString(12)[SpendingRow.ImportedPrefix.Length..] }
                    : item));
            }
        }

        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT {EventColumns}, done_at FROM calendar_events WHERE done = 1 AND done_at >= $since AND {EventShows("calendar_events")}";
            command.Parameters.AddWithValue("$since", FormatReminder(since));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                finished.Add((reader.GetString(9), ReadEvent(reader)));
            }
        }

        finished.AddRange(GetRecentRepeats(connection, since));

        return finished
            .OrderByDescending(entry => entry.At, StringComparer.Ordinal)
            .Take(MaxRecentlyFinished)
            .Select(entry => entry.Item)
            .ToList();
    }

    /// <summary>
    /// Finished items that stay on the list a while, so they can be unchecked. One stays while its
    /// date is ahead, or otherwise through the day after it was finished. Canceled ones go to history.
    /// A past feed event that was unchecked comes along open, unless it's a deadline still
    /// among the open items, since nothing else lists it until it's rechecked.
    /// </summary>
    public IReadOnlyList<StoredItem> GetFinishedForList(DateTime now)
    {
        using var lease = Connect(out var connection);
        var today = DateOnly.FromDateTime(now);
        var items = new List<StoredItem>();

        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"""
                SELECT {ItemColumns}, {ItemBody} FROM items
                WHERE done = 1 AND canceled = 0 AND kind NOT IN ('Expense', 'Note', 'Shopping') AND {StepIsLive}
                  AND (due_date >= $today OR done_at >= $since)
                ORDER BY id
                """;
            command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$since", FormatReminder(today.AddDays(-1).ToDateTime(TimeOnly.MinValue)));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (ReadItemWithBody(reader) is { } item)
                {
                    items.Add(item);
                }
            }
        }

        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"""
                SELECT {EventColumns} FROM calendar_events
                WHERE ((done = 1 AND canceled = 0 AND ({EventLastDay} >= $today OR done_at >= $since))
                   OR (done = 0 AND reopened = 1 AND NOT {EventStillOn}))
                  AND {EventShows("calendar_events")}
                ORDER BY id
                """;
            command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$since", FormatReminder(today.AddDays(-1).ToDateTime(TimeOnly.MinValue)));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                items.Add(OnItsDay(ReadEvent(reader), today));
            }
        }

        return items;
    }

    /// <summary>
    /// To do lists an event of several days once, on the day it's on: today while it goes on, and its last day once it's
    /// over. Its own first day stays in the database, so nothing is changed by showing it.
    /// </summary>
    private static StoredItem OnItsDay(StoredItem item, DateOnly today) =>
        item.LastDay is { } last && item.DueDate < today ? item with { DueDate = last < today ? last : today } : item;

    /// <summary>Checks an item off or back on. The change and its History entry are one write.</summary>
    public void SetDone(StoredItem item, bool done)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        if (done)
        {
            // A dose is marked taken instead, and only once for its day.
            if (TakeDose(connection, item, null, DateTime.Now) is null)
            {
                Finish(connection, item, DateTime.Now);
            }
        }
        else
        {
            Reopen(connection, FindItem(connection, item.Source, item.Id) ?? item, DateTime.Now);
        }

        transaction.Commit();
    }

    /// <summary>True if the date on this feed item is one the user gave.</summary>
    public bool IsMovedFromFeed(StoredItem item)
    {
        if (item.Source != ItemSource.Calendar)
        {
            return false;
        }

        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT due_override IS NOT NULL FROM calendar_events WHERE id = $id";
        command.Parameters.AddWithValue("$id", item.Id);
        return command.ExecuteScalar() is 1L;
    }

    private static DateOnly? ReadUsualDate(SqliteConnection connection, long itemId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT usual_date FROM items WHERE id = $id";
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() is string date ? DateOnly.Parse(date, CultureInfo.InvariantCulture) : null;
    }

    /// <summary>
    /// Closes an item, or sends a recurring one on to its next date. Past means it moved on without
    /// anyone saying it was done.
    /// </summary>
    /// <param name="keepToday">Moves an earlier day's on to today's, if today has one, even once today's time has passed.</param>
    /// <param name="asOf">When the day was over, if that was before <paramref name="now"/>: the next date counts from then, so catching up afterwards stops on each day between.</param>
    /// <param name="log">False when the day already has its answer from another device, so nothing is added to History.</param>
    private static void Finish(SqliteConnection connection, StoredItem item, DateTime now, HistoryAction action = HistoryAction.Done, bool keepToday = false, DateTime? asOf = null, bool log = true)
    {
        ForgetAfterThis(connection, item.Source, item.Id);
        if (item.Recurs is not { } recurs)
        {
            SetDone(connection, item.Source, item.Id, true, now);
            LogHistory(connection, action, item, now);
            return;
        }

        var today = DateOnly.FromDateTime(asOf ?? now);
        var time = item.DueAt is { } dueAt ? TimeOnly.FromDateTime(dueAt.DateTime) : (TimeOnly?)null;

        // Finishing yesterday's late doesn't use up today's, if today's hasn't come yet.
        var isOverdue = item.DueDate < today;
        var todayIsAhead = isOverdue && (asOf ?? now) < ReminderPlan.DueMoment(today, time);
        var usual = ReadUsualDate(connection, item.Id);
        var next = recurs.Next(usual ?? item.DueDate ?? today, todayIsAhead || (keepToday && isOverdue) ? today.AddDays(-1) : today);

        CloseSteps(connection, item.Id, null, now);
        if (log)
        {
            LogHistory(connection, action, item, now, next, ReadReminders(connection, item.Id), usualDate: usual);
        }

        using (var command = connection.CreateCommand())
        {
            // A dose whose day is simply over keeps the one Not now is still bringing back, for the night it was set.
            command.CommandText = """
                UPDATE items SET due_date = $dueDate, usual_date = NULL WHERE id = $id;
                DELETE FROM reminders WHERE item_id = $id AND NOT ($keepNotNow AND follow_up = 1 AND remind_at > $now);
                """;
            command.Parameters.AddWithValue("$keepNotNow", item.Dose && keepToday && log && action == HistoryAction.Past ? 1 : 0);
            command.Parameters.AddWithValue("$now", FormatReminder(now));
            command.Parameters.AddWithValue("$dueDate", next.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$id", item.Id);
            command.ExecuteNonQuery();
        }

        var planned = ReminderPlan.Build(new SortedItem(item.Kind, item.Title, next, null, time), now);
        foreach (var reminder in planned.Concat(PhonesRemindMe(connection, item.Id, ReminderPlan.DueMoment(next, time), now)).DistinctBy(reminder => reminder.At))
        {
            AddReminder(connection, item.Id, reminder);
        }
    }

    private static void SetCanceled(SqliteConnection connection, StoredItem item, bool canceled)
    {
        var table = item.Source == ItemSource.Calendar ? "calendar_events" : "items";

        using var command = connection.CreateCommand();
        command.CommandText = $"UPDATE {table} SET canceled = $canceled WHERE id = $id";
        command.Parameters.AddWithValue("$canceled", canceled ? 1 : 0);
        command.Parameters.AddWithValue("$id", item.Id);
        command.ExecuteNonQuery();
    }

    private static void SetDone(SqliteConnection connection, ItemSource source, long id, bool done, DateTime now)
    {
        var table = source == ItemSource.Calendar ? "calendar_events" : "items";

        using var command = connection.CreateCommand();
        var clearReopened = source == ItemSource.Calendar && done ? ", reopened = 0" : "";
        command.CommandText = $"UPDATE {table} SET done = $done, done_at = $doneAt{clearReopened} WHERE id = $id";
        command.Parameters.AddWithValue("$done", done ? 1 : 0);
        command.Parameters.AddWithValue("$doneAt", done ? FormatReminder(now) : DBNull.Value);
        command.Parameters.AddWithValue("$id", id);
        command.ExecuteNonQuery();
        MirrorDone(connection, source, id, done, now);
    }

    private static StoredItem? FindItem(SqliteConnection connection, ItemSource source, long id)
    {
        // A list entry's id belongs to list_entries, so it must never be looked up as an item.
        if (source == ItemSource.List)
        {
            return null;
        }

        using var command = connection.CreateCommand();
        command.CommandText = source == ItemSource.Calendar
            ? $"SELECT {EventColumns} FROM calendar_events WHERE id = $id"
            : $"SELECT {ItemColumns} FROM items WHERE id = $id";
        command.Parameters.AddWithValue("$id", id);

        using var reader = command.ExecuteReader();
        return !reader.Read() ? null : source == ItemSource.Calendar ? ReadEvent(reader) : ReadItem(reader);
    }

    private static string ReminderTable(StoredItem item) =>
        item.Source == ItemSource.Calendar ? "calendar_reminders" : "reminders";

    /// <summary>
    /// A calendar event as a row: a Deadline or Exam keeps that kind, and every other type is an Event with its type
    /// alongside (plan 1.1). The type is read from the column named type, after the first six. A reader without one
    /// reads as a deadline, as the feed always was.
    /// </summary>
    private static StoredItem ReadEvent(SqliteDataReader reader)
    {
        int Column(string name) => Enumerable.Range(6, Math.Max(0, reader.FieldCount - 6)).FirstOrDefault(index => reader.GetName(index) == name, -1);
        var at = Column("type");
        var type = at >= 0 && !reader.IsDBNull(at) && Enum.TryParse<Calendar.EventType>(reader.GetString(at), out var read)
            ? read
            : Calendar.EventType.Deadline;
        var ends = Column("ends_at");
        var last = Column("last_day");
        var date = DateOnly.Parse(reader.GetString(3), CultureInfo.InvariantCulture);
        return new(
            reader.GetInt64(0),
            type switch { Calendar.EventType.Deadline => ItemKind.Deadline, Calendar.EventType.Exam => ItemKind.Exam, _ => ItemKind.Event },
            reader.GetString(1),
            date,
            null,
            reader.GetInt64(5) != 0,
            ItemSource.Calendar,
            reader.IsDBNull(2) ? null : reader.GetString(2),
            reader.IsDBNull(4) ? null : DateTimeOffset.Parse(reader.GetString(4), CultureInfo.InvariantCulture),
            EventType: type,
            EndsAt: ends >= 0 && !reader.IsDBNull(ends) ? DateTimeOffset.Parse(reader.GetString(ends), CultureInfo.InvariantCulture) : null,
            LastDay: last >= 0 && DateOnly.Parse(reader.GetString(last), CultureInfo.InvariantCulture) is var through && through > date ? through : null);
    }

    /// <summary>
    /// A local date and time as a moment. One in the last hours of year 9999, or the first of year 1, has no moment
    /// in this PC's time zone, so it's taken as it stands: one item typed with such a date must never stop every
    /// other item from being read.
    /// </summary>
    private static DateTimeOffset LocalMoment(DateTime local)
    {
        try
        {
            return new DateTimeOffset(local);
        }
        catch (ArgumentOutOfRangeException)
        {
            return new DateTimeOffset(local, TimeSpan.Zero);
        }
    }

    /// <summary>
    /// A stored name as one of <typeparamref name="T"/>'s values, or false when this version doesn't know it: a later
    /// version wrote it, on another device or on this PC before Waypoint was rolled back (docs/design/sync-design.md
    /// 1.2). Whatever was being read leaves that row out. It's never read as some other value, and the row stays as it
    /// is, so the version that knows it finds it whole.
    /// </summary>
    private static bool Knows<T>(string name, out T value)
        where T : struct, Enum => Enum.TryParse(name, out value) && Enum.IsDefined(value) && value.ToString() == name;

    /// <summary>An item's row, or null when its kind or its way of repeating is one this version doesn't know (<see cref="Knows"/>).</summary>
    private static StoredItem? ReadItem(SqliteDataReader reader)
    {
        Recurrence? recurs = null;
        if (!Knows<ItemKind>(reader.GetString(1), out var kind) || (!reader.IsDBNull(9) && (recurs = Recurrence.TryParse(reader.GetString(9))) is null))
        {
            return null;
        }

        DateOnly? date = reader.IsDBNull(3) ? null : DateOnly.Parse(reader.GetString(3), CultureInfo.InvariantCulture);
        TimeOnly? time = reader.IsDBNull(6) ? null : TimeOnly.Parse(reader.GetString(6), CultureInfo.InvariantCulture);

        return new StoredItem(
            reader.GetInt64(0),
            kind,
            reader.GetString(2),
            date,
            reader.IsDBNull(4) ? null : reader.GetInt64(4),
            reader.GetInt64(5) != 0,
            DueAt: date is { } day && time is { } clock ? LocalMoment(day.ToDateTime(clock)) : null,
            ParentRef: reader.IsDBNull(7)
                ? reader.IsDBNull(8) ? null : ItemRef.Format(ItemSource.Calendar, reader.GetInt64(8))
                : ItemRef.Format(ItemSource.Capture, reader.GetInt64(7)),
            Recurs: recurs,
            Dose: reader.GetInt64(10) != 0);
    }

    /// <summary>An item read with <see cref="ItemBody"/> after its columns. A blank body is the same as none.</summary>
    private static StoredItem? ReadItemWithBody(SqliteDataReader reader)
    {
        var item = ReadItem(reader);
        return item is null || reader.IsDBNull(11) || string.IsNullOrWhiteSpace(reader.GetString(11)) ? item : item with { Body = reader.GetString(11) };
    }

    private static string FormatReminder(DateTime time) => time.ToString("yyyy-MM-ddTHH:mm:ss", CultureInfo.InvariantCulture);
}
