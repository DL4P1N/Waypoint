using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

/// <summary>
/// The part of time one read of a calendar covers (docs/design/general-calendar-plan.md 2.2): stored occurrences that start
/// inside it and weren't in the read are deleted, and ones outside it are left alone, so done history isn't rewritten.
/// <paramref name="Today"/> is the day the read happened on, for telling past deadlines apart.
/// </summary>
public sealed record CalendarWindow(DateTimeOffset Start, DateTimeOffset End, DateOnly Today, TimeZoneInfo Zone)
{
    /// <summary>The moment of the read on the wall clock, to tell reminders already due.</summary>
    public DateTime Now { get; init; } = DateTime.Now;

    /// <summary>The window of a read at <paramref name="now"/>, as the parser keeps it.</summary>
    public static CalendarWindow For(DateTimeOffset now, TimeZoneInfo zone)
    {
        var options = IcsReadOptions.For(now, zone);
        return new(options.WindowStart, options.WindowEnd, DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(now, zone).DateTime), zone) { Now = TimeZoneInfo.ConvertTime(now, zone).DateTime };
    }

    /// <summary>
    /// The window of a read that reached its limit and kept only the soonest events. Such a read says nothing about the
    /// time from the last event it kept, so what's stored from then on stays, done marks and all, rather than counting
    /// as gone from the calendar.
    /// </summary>
    public CalendarWindow Within(CalendarRead read)
    {
        if (!read.TooManyEvents || read.Events.Count == 0)
        {
            return this;
        }

        var last = read.Events[^1];
        var cut = last.Start ?? IcsZones.ToInstant(last.Date.ToDateTime(TimeOnly.MinValue), Zone);
        return cut < End ? this with { End = cut } : this;
    }

    /// <summary>Every stored event counts as inside: whatever isn't in the read goes. Only the old single-feed call uses it.</summary>
    internal static CalendarWindow Everything(DateTime now) => new(DateTimeOffset.MinValue, DateTimeOffset.MaxValue, DateOnly.FromDateTime(now), TimeZoneInfo.Local);
}

/// <summary>
/// Calendar events (docs/design/general-calendar-plan.md 2): keeping each calendar's occurrences matched to its last read,
/// showing each event once, matching them to typed items, and the reminders each type gets.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>The days ahead an Exam from a calendar shows on To do (plan 2.6).</summary>
    public const int ExamShowsDaysAhead = 14;

    /// <summary>How far ahead reminders for calendar events are worked out.</summary>
    private const int ReminderDaysAhead = 14;

    /// <summary>A typed item from this many days back can still be matched to a calendar event (plan 2.5).</summary>
    private const int MatchDaysBack = 30;

    /// <summary>The preference holding the highest id a calendar event has had here.</summary>
    private const string LastEventIdKey = "calendar_event_last_id";

    /// <summary><see cref="EventLastDay"/> for a query that calls calendar_events e.</summary>
    private static readonly string EventLastDayOfE = EventLastDay.Replace("due_", "e.due_", StringComparison.Ordinal).Replace("end_date", "e.end_date", StringComparison.Ordinal);

    private const string MatchAuto = "auto";
    private const string MatchRefused = "refused";

    /// <summary>
    /// SQL that is true when calendar event row <paramref name="e"/> shows anywhere: its series isn't hidden, its
    /// calendar wasn't removed, the user's typed item doesn't stand in for it (2.5), and no calendar higher in the list
    /// has the same event (2.4: the same UID and occurrence, or the same title at the same start).
    /// </summary>
    private static string EventShows(string e) => $"""
        ({e}.hidden = 0
         AND NOT EXISTS (SELECT 1 FROM calendars c WHERE c.id = {e}.calendar_id AND c.removed_at IS NOT NULL)
         AND NOT ({e}.match_source = '{MatchAuto}' AND EXISTS (SELECT 1 FROM items i WHERE i.id = {e}.matched_item_id AND i.canceled = 0))
         AND NOT EXISTS (
            SELECT 1 FROM calendar_events d
            JOIN calendars dc ON dc.id = d.calendar_id AND dc.removed_at IS NULL
            JOIN calendars ec ON ec.id = {e}.calendar_id
            WHERE d.calendar_id <> {e}.calendar_id AND d.hidden = 0
              AND ((d.event_uid = {e}.event_uid AND d.occurrence = {e}.occurrence)
                OR (lower(d.title) = lower({e}.title) AND d.due_date = {e}.due_date AND d.due_at IS {e}.due_at))
              AND (dc.position < ec.position OR (dc.position = ec.position AND dc.id < ec.id))))
        """;

    /// <summary>
    /// SQL that is true when event <paramref name="e"/> may get reminders (plan 2.7): its calendar has reminders on,
    /// and the guesser was sure, or the calendar has a Usually type to fall back on.
    /// </summary>
    private static string EventReminds(string e) => $"""
        (NOT EXISTS (SELECT 1 FROM calendars c WHERE c.id = {e}.calendar_id AND c.reminders = 0)
         AND NOT ({e}.type_source = 'guess' AND COALESCE({e}.confidence, 0) < {GuessRules.Packed.Threshold}
                  AND NOT EXISTS (SELECT 1 FROM calendars c WHERE c.id = {e}.calendar_id AND c.usually IS NOT NULL)))
        """;

    /// <summary>
    /// Which calendar events To do shows, by type (plan 2.6): a deadline until it's done, an exam within
    /// <see cref="ExamShowsDaysAhead"/> days, an appointment or event today and tomorrow, and never a class or shift. One
    /// that covers several days shows until its last, which the query checks with <see cref="EventLastDay"/>.
    /// The query must set $today, $examLast and $tomorrow.
    /// </summary>
    private static string EventOnToDo(string e) => $"""
        ({e}.type = 'Deadline'
         OR ({e}.type = 'Exam' AND COALESCE({e}.due_override, {e}.due_date) <= $examLast)
         OR ({e}.type IN ('Appointment', 'Event') AND COALESCE({e}.due_override, {e}.due_date) <= $tomorrow))
        """;

    /// <summary>Deadlines from calendars that have no nudges yet, soonest first.</summary>
    public IReadOnlyList<StoredItem> GetEventsNeedingNudges(DateOnly today, DateOnly through, int limit)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT {EventColumns} FROM calendar_events
            WHERE done = 0 AND nudges IS NULL AND type = 'Deadline' AND {EventDueDate} >= $today AND {EventDueDate} <= $through
              AND {EventShows("calendar_events")} AND {EventReminds("calendar_events")}
            ORDER BY {EventDueDate}, id LIMIT $limit
            """;
        command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", through.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$limit", limit);

        var events = new List<StoredItem>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            events.Add(ReadEvent(reader));
        }

        return events;
    }

    /// <summary>
    /// SQL that is true for a reminder <paramref name="r"/> standing in on event <paramref name="e"/> until the AI has
    /// planned it: no words of its own, at 7 PM the evening before. Once the event moves to another day it no longer is.
    /// </summary>
    private static string StandsIn(string r, string e) => $"""
        ({r}.message IS NULL AND {r}.follow_up = 0 AND time({r}.remind_at) = '19:00:00'
         AND date({r}.remind_at) = date(COALESCE({e}.due_override, {e}.due_date), '-1 day'))
        """;

    /// <summary>
    /// Stores reminders for deadlines that aren't planned yet, so one the AI can't be reached for still gets something.
    /// They stay unplanned, and planning them replaces these. One that has a reminder already is left as it is.
    /// </summary>
    public void SaveStandInNudges(IReadOnlyList<EventNudges> plans)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        foreach (var plan in plans)
        {
            foreach (var reminder in plan.Reminders)
            {
                using var insert = connection.CreateCommand();
                insert.CommandText = """
                    INSERT INTO calendar_reminders (event_id, remind_at, message)
                    SELECT id, $remindAt, $message FROM calendar_events
                    WHERE id = $eventId AND nudges IS NULL AND NOT EXISTS (SELECT 1 FROM calendar_reminders r WHERE r.event_id = $eventId AND r.follow_up = 0)
                    """;
                insert.Parameters.AddWithValue("$eventId", plan.EventId);
                insert.Parameters.AddWithValue("$remindAt", FormatReminder(reminder.At));
                insert.Parameters.AddWithValue("$message", (object?)reminder.Message ?? DBNull.Value);
                insert.ExecuteNonQuery();
            }
        }

        transaction.Commit();
    }

    /// <summary>Stores planned nudges. An event the user skipped in the meantime stays skipped.</summary>
    public void SaveNudges(IReadOnlyList<EventNudges> plans)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        SaveNudges(connection, plans);
        transaction.Commit();
    }

    private static void SaveNudges(SqliteConnection connection, IReadOnlyList<EventNudges> plans)
    {
        foreach (var plan in plans)
        {
            using var mark = connection.CreateCommand();
            mark.CommandText = "UPDATE calendar_events SET nudges = $planned WHERE id = $id AND nudges IS NULL";
            mark.Parameters.AddWithValue("$planned", NudgesPlanned);
            mark.Parameters.AddWithValue("$id", plan.EventId);
            if (mark.ExecuteNonQuery() == 0)
            {
                continue;
            }

            using (var standIn = connection.CreateCommand())
            {
                standIn.CommandText = $"""
                    DELETE FROM calendar_reminders WHERE id IN (
                        SELECT r.id FROM calendar_reminders r JOIN calendar_events e ON e.id = r.event_id WHERE e.id = $id AND {StandsIn("r", "e")})
                    """;
                standIn.Parameters.AddWithValue("$id", plan.EventId);
                standIn.ExecuteNonQuery();
            }

            foreach (var reminder in plan.Reminders)
            {
                using var insert = connection.CreateCommand();
                insert.CommandText = "INSERT INTO calendar_reminders (event_id, remind_at, message) VALUES ($eventId, $remindAt, $message)";
                insert.Parameters.AddWithValue("$eventId", plan.EventId);
                insert.Parameters.AddWithValue("$remindAt", FormatReminder(reminder.At));
                insert.Parameters.AddWithValue("$message", (object?)reminder.Message ?? DBNull.Value);
                insert.ExecuteNonQuery();
            }
        }
    }

    /// <summary>
    /// Plans the fixed reminders of exams and appointments from calendars that are coming up (plan 2.7): an exam 1 day
    /// and 45 minutes before, an appointment the evening before and then before it starts. Deadlines are planned by
    /// AssignmentNudges, and classes, shifts and events get none here. Each event is planned once; a moved date plans
    /// it again. With <paramref name="schedule"/>, an appointment that stands in for a regular entry with Time to
    /// leave on keeps only the evening before. Returns how many events were planned.
    /// </summary>
    public int PlanCalendarReminders(DateTime now, Schedule.ClassSchedule? schedule = null)
    {
        var today = DateOnly.FromDateTime(now);

        // An appointment that stands in for a regular entry with Time to leave gets its heads-up and Time to leave
        // from the schedule (plan 2.5), so the calendar's reminder before it starts would be a second one.
        var leaveFromSchedule = schedule is null ? []
            : schedule.GetClasses(today, ReminderDaysAhead + 1)
                .Where(occurrence => occurrence is { CalendarEvent: not null, Regular.GetsLeaveAlerts: true })
                .Select(occurrence => occurrence.CalendarEvent!.Value)
                .ToHashSet();
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);

        // "Remind me before" first: it replaces the type's own reminders for its series, whatever the type.
        var asked = PlanAskedReminders(connection, now, today);
        SaveNudges(connection, asked);
        var plans = new List<EventNudges>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"""
                SELECT e.id, e.title, e.type, {EventDueAt.Replace("due_", "e.due_", StringComparison.Ordinal)}, COALESCE(c.travel_minutes, 0), COALESCE(c.leave_alerts, 0)
                FROM calendar_events e LEFT JOIN calendars c ON c.id = e.calendar_id
                WHERE e.done = 0 AND e.nudges IS NULL AND e.type IN ('Exam', 'Appointment') AND e.due_at IS NOT NULL
                  AND COALESCE(e.due_override, e.due_date) >= $today AND COALESCE(e.due_override, e.due_date) <= $through
                  AND {EventShows("e")} AND {EventReminds("e")}
                ORDER BY e.id
                """;
            command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
            command.Parameters.AddWithValue("$through", today.AddDays(ReminderDaysAhead).ToString("O", CultureInfo.InvariantCulture));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (reader.IsDBNull(3) || !Enum.TryParse<EventType>(reader.GetString(2), out var type))
                {
                    continue;
                }

                var start = DateTimeOffset.Parse(reader.GetString(3), CultureInfo.InvariantCulture).LocalDateTime;
                var reminders = ReminderPlan.ForCalendarEvent(type, reader.GetString(1), start, reader.GetInt32(4), reader.GetInt64(5) != 0, now, leaveFromSchedule.Contains(reader.GetInt64(0)));
                plans.Add(new EventNudges(reader.GetInt64(0), reminders));
            }
        }

        SaveNudges(connection, plans);
        transaction.Commit();
        return asked.Count + plans.Count;
    }

    /// <summary>
    /// After the regular schedule changes: the fixed reminders of the calendars' coming appointments are planned again,
    /// since which of them a typed entry stands for may have changed. Ones the user moved keep theirs, and so does one
    /// whose time has come: its card may still be up, and "Remind me again" needs the row to move.
    /// </summary>
    public void RegularScheduleChanged(DateTime? now = null)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        RunSql(connection, $"""
            DELETE FROM calendar_reminders WHERE follow_up = 0 AND remind_at > '{FormatReminder(now ?? DateTime.Now)}' AND event_id IN (
                SELECT id FROM calendar_events WHERE nudges = '{NudgesPlanned}' AND due_override IS NULL AND type = 'Appointment');
            UPDATE calendar_events SET nudges = NULL WHERE nudges = '{NudgesPlanned}' AND due_override IS NULL AND type = 'Appointment';
            """);
        transaction.Commit();
    }

    /// <summary>
    /// One reminder for each coming event whose series (or title stem) has "Remind me before" (plan 2.7, remind_before):
    /// that many minutes before it starts, or 7 PM the evening before (-1, and always for an all-day event). Never for a
    /// hidden series, a calendar with reminders off, or a done event.
    /// </summary>
    private static List<EventNudges> PlanAskedReminders(SqliteConnection connection, DateTime now, DateOnly today)
    {
        var rules = new Dictionary<long, List<(string Scope, string Key, int Minutes)>>();
        using (var read = connection.CreateCommand())
        {
            read.CommandText = "SELECT calendar_id, scope, key, remind_before FROM calendar_type_rules WHERE removed_at IS NULL AND remind_before IS NOT NULL";
            using var reader = read.ExecuteReader();
            while (reader.Read())
            {
                if (!rules.TryGetValue(reader.GetInt64(0), out var list))
                {
                    rules[reader.GetInt64(0)] = list = [];
                }

                list.Add((reader.GetString(1), reader.GetString(2), reader.GetInt32(3)));
            }
        }

        var plans = new List<EventNudges>();
        if (rules.Count == 0)
        {
            return plans;
        }

        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT e.id, e.calendar_id, e.event_uid, e.title, {EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal)}, {EventDueAt.Replace("due_", "e.due_", StringComparison.Ordinal)}
            FROM calendar_events e JOIN calendars c ON c.id = e.calendar_id AND c.reminders <> 0
            WHERE e.done = 0 AND e.canceled = 0 AND e.nudges IS NULL
              AND {EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal)} >= $today AND {EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal)} <= $through
              AND {EventShows("e")}
            ORDER BY e.id
            """;
        command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$through", today.AddDays(ReminderDaysAhead).ToString("O", CultureInfo.InvariantCulture));
        using var events = command.ExecuteReader();
        while (events.Read())
        {
            if (!rules.TryGetValue(events.GetInt64(1), out var list))
            {
                continue;
            }

            var stem = EventGuesser.Packed.TitleStem(events.GetString(3));
            var key = RuleInUse(connection, events.GetInt64(1), events.GetString(2))?.Key;
            var rule = list.FirstOrDefault(found => found.Scope == "series" && found.Key == key);
            if (rule.Key is null)
            {
                rule = list.FirstOrDefault(found => found.Scope == "title" && found.Key == stem);
            }

            if (rule.Key is null)
            {
                continue;
            }

            var day = DateOnly.Parse(events.GetString(4), CultureInfo.InvariantCulture);
            DateTime? start = events.IsDBNull(5) ? null : DateTimeOffset.Parse(events.GetString(5), CultureInfo.InvariantCulture).LocalDateTime;
            var at = start is { } timed && rule.Minutes > 0 ? Schedule.ClockTime.Before(timed, TimeSpan.FromMinutes(rule.Minutes)) : day.AddDays(-1).ToDateTime(new TimeOnly(19, 0));
            plans.Add(new EventNudges(events.GetInt64(0), at > now ? [new PlannedReminder(at, null)] : []));
        }

        return plans;
    }

    /// <summary>Ends all nudges for an assignment, and keeps them off if the feed moves its date.</summary>
    public void SkipNudges(long eventId)
    {
        using var lease = Connect(out var connection);
        SkipNudges(connection, eventId);
    }

    /// <summary>
    /// Matches stored events to a plain list, as the single calendar feed did, keeping what's already checked off.
    /// Every event is a deadline in the first calendar, which is made when there's none, and anything not in the list
    /// goes. Kept for callers that have no calendar of their own, such as tests of the rows a feed event makes.
    /// </summary>
    public void ReplaceCalendarEvents(IReadOnlyList<CalendarEvent> events)
    {
        long calendarId;
        using (Connect(out var connection))
        {
            calendarId = ScalarLong(connection, "SELECT COALESCE(MIN(id), 0) FROM calendars WHERE removed_at IS NULL");
        }

        if (calendarId == 0)
        {
            calendarId = AddCalendar("Calendar", "", EventType.Deadline, DateTime.Now);
        }

        var typed = events.Select(item => new TypedOccurrence(
            new CalendarOccurrence(item.Uid, "", item.Title, item.Title, item.Course, item.DueAt is null, item.DueDate, item.DueAt, null, item.DueAt, null, null, false, null),
            EventType.Deadline,
            EventType.Deadline,
            100,
            TypeSource.User)).ToList();
        ReplaceCalendarEvents(calendarId, typed, CalendarWindow.Everything(DateTime.Now));
    }

    /// <summary>
    /// Keeps one calendar's stored occurrences matched to a read (plan 2.2): ones still there keep their row, done
    /// mark, moved date and matched item; new ones are added; and ones that start inside the window and are gone are
    /// deleted. Ones outside the window are left alone. A past, not-done Deadline or Exam that went gets a Past line in
    /// History. Classes, shifts and events that pass aren't logged, since a weekly class would fill History. Typed
    /// items are then matched to the new and changed events.
    /// </summary>
    public void ReplaceCalendarEvents(long calendarId, IReadOnlyList<TypedOccurrence> events, CalendarWindow window)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var renamed = CarryToNewIds(connection, calendarId, events, window);
        var following = FollowingItems(connection, calendarId);

        RunSql(connection, """
            DROP TABLE IF EXISTS temp.current_events;
            CREATE TEMP TABLE current_events (event_uid TEXT NOT NULL, occurrence TEXT NOT NULL, PRIMARY KEY (event_uid, occurrence));

            -- Unplanned events with a stand-in put off by Not now, as they are before this read, to tell the ones it moves.
            DROP TABLE IF EXISTS temp.put_off_events;
            CREATE TEMP TABLE put_off_events AS
            SELECT id, due_date, due_at, due_override FROM calendar_events
            WHERE nudges IS NULL AND id IN (SELECT event_id FROM calendar_reminders WHERE follow_up = 1);
            """);

        var firstId = NextEventId(connection);
        var nextId = firstId;
        using (var upsert = connection.CreateCommand())
        {
            upsert.CommandText = """
                INSERT OR IGNORE INTO current_events (event_uid, occurrence) VALUES ($uid, $occurrence);
                INSERT INTO calendar_events (id, calendar_id, event_uid, occurrence, title, course, due_date, due_at, ends_at, end_date, location,
                    repeats, type, guess, confidence, type_source, hidden)
                VALUES ($id, $calendar, $uid, $occurrence, $title, $course, $dueDate, $dueAt, $endsAt, $endDate, $location,
                    $repeats, $type, $guess, $confidence, $source, $hidden)
                ON CONFLICT (calendar_id, event_uid, occurrence) DO UPDATE SET
                    title = excluded.title,
                    course = excluded.course,
                    nudges = CASE
                        WHEN calendar_events.nudges = 'planned' AND calendar_events.due_override IS NULL
                            AND (calendar_events.due_date <> excluded.due_date OR calendar_events.due_at IS NOT excluded.due_at
                                 OR calendar_events.type <> excluded.type
                                 -- Its reminder can have the old title in it. One already due, or put off, is left as it is.
                                 OR (calendar_events.title <> excluded.title AND NOT EXISTS (SELECT 1 FROM calendar_reminders r
                                     WHERE r.event_id = calendar_events.id AND (r.follow_up = 1 OR r.remind_at <= $now))))
                        THEN NULL ELSE calendar_events.nudges END,
                    due_date = excluded.due_date,
                    due_at = excluded.due_at,
                    ends_at = excluded.ends_at,
                    end_date = excluded.end_date,
                    location = excluded.location,
                    repeats = excluded.repeats,
                    type = excluded.type,
                    guess = excluded.guess,
                    confidence = excluded.confidence,
                    type_source = excluded.type_source,
                    hidden = excluded.hidden
                RETURNING id;
                """;
            var newId = upsert.Parameters.Add("$id", SqliteType.Integer);
            var parameters = new[] { "$calendar", "$uid", "$occurrence", "$title", "$course", "$dueDate", "$dueAt", "$endsAt", "$endDate", "$location", "$repeats", "$type", "$guess", "$confidence", "$source", "$hidden" }
                .ToDictionary(name => name, name => upsert.Parameters.Add(name, SqliteType.Text));
            upsert.Parameters.AddWithValue("$now", FormatReminder(window.Now));
            foreach (var typed in events)
            {
                var occurrence = typed.Occurrence;
                object Value(object? value) => value ?? DBNull.Value;
                string? Local(DateTimeOffset? at) => at is { } instant ? TimeZoneInfo.ConvertTime(instant, window.Zone).ToString("O", CultureInfo.InvariantCulture) : null;
                parameters["$calendar"].Value = calendarId;
                parameters["$uid"].Value = occurrence.Uid;
                parameters["$occurrence"].Value = occurrence.Occurrence;
                parameters["$title"].Value = occurrence.Title;
                parameters["$course"].Value = Value(occurrence.Group);
                parameters["$dueDate"].Value = occurrence.Date.ToString("O", CultureInfo.InvariantCulture);
                parameters["$dueAt"].Value = Value(occurrence.AllDay ? null : Local(occurrence.Start));
                parameters["$endsAt"].Value = Value(occurrence.AllDay ? null : Local(occurrence.End));
                parameters["$endDate"].Value = Value(occurrence.EndDate?.ToString("O", CultureInfo.InvariantCulture));
                parameters["$location"].Value = Value(occurrence.Location);
                parameters["$repeats"].Value = occurrence.Repeats ? 1 : 0;
                parameters["$type"].Value = typed.Type.ToString();
                parameters["$guess"].Value = typed.Guess.ToString();
                parameters["$confidence"].Value = typed.Confidence;
                parameters["$source"].Value = typed.Source.ToString().ToLowerInvariant();
                parameters["$hidden"].Value = typed.Hidden ? 1 : 0;
                newId.Value = nextId;
                if (upsert.ExecuteScalar() is long id && id == nextId)
                {
                    nextId++;
                }
            }
        }

        if (nextId > firstId)
        {
            WritePreference(connection, LastEventIdKey, (nextId - 1).ToString(CultureInfo.InvariantCulture));
        }

        using (var removeStale = connection.CreateCommand())
        {
            removeStale.CommandText = $"""
                CREATE TEMP TABLE IF NOT EXISTS gone_events (id INTEGER PRIMARY KEY);
                DELETE FROM gone_events;
                INSERT INTO gone_events (id)
                SELECT id FROM calendar_events
                WHERE calendar_id = $calendar AND {InWindow}
                  AND NOT EXISTS (SELECT 1 FROM current_events k WHERE k.event_uid = calendar_events.event_uid AND k.occurrence = calendar_events.occurrence);

                -- A past deadline or exam that leaves the calendar still happened, so the log keeps it.
                INSERT INTO item_history (happened_at, action, source, item_id, kind, title, course, due_date)
                SELECT {EventDueDate} || 'T00:00:00', 'Past', 'Calendar', id, CASE type WHEN 'Exam' THEN 'Exam' ELSE 'Deadline' END, title, course, {EventDueDate}
                FROM calendar_events
                WHERE id IN (SELECT id FROM gone_events) AND done = 0 AND type IN ('Deadline', 'Exam') AND {EventLastDay} < $today;
                -- What an unplanned event has is left from before it moved, unless it stands in until it's planned, or did
                -- and was put off, and this read left the event where it was.
                DELETE FROM calendar_reminders WHERE id IN (
                    SELECT r.id FROM calendar_reminders r JOIN calendar_events e ON e.id = r.event_id
                    WHERE e.calendar_id = $calendar
                      AND ((e.nudges IS NULL AND NOT {StandsIn("r", "e")}
                            AND NOT (r.follow_up = 1 AND EXISTS (SELECT 1 FROM put_off_events p WHERE p.id = e.id
                                AND p.due_date = e.due_date AND p.due_at IS e.due_at AND p.due_override IS e.due_override))) OR e.id IN (SELECT id FROM gone_events)));
                DELETE FROM calendar_events WHERE id IN (SELECT id FROM gone_events);
                DROP TABLE gone_events;
                DROP TABLE current_events;
                DROP TABLE put_off_events;
                """;
            AddWindow(removeStale, calendarId, window);
            removeStale.Parameters.AddWithValue("$today", window.Today.ToString("O", CultureInfo.InvariantCulture));
            removeStale.ExecuteNonQuery();
        }

        MoveRulesToNewIds(connection, calendarId, renamed);

        // The types were worked out before this write began. A pick made since then wins, rather than being written over.
        ApplyTypeRules(connection, calendarId);

        var follows = FollowMovedEvents(connection, calendarId, following);
        MatchTypedItems(connection, window.Today);
        transaction.Commit();
        if (follows.Count > 0)
        {
            lock (_root._calendarFollows)
            {
                _root._calendarFollows.AddRange(follows);
            }
        }
    }

    /// <summary>
    /// SQL for an event that starts inside $start to $end. Only those can have left a read. A whole day starts at
    /// midnight in the zone, so the day the window opens partway through is outside it, as it is for the parser, which no
    /// longer gives it.
    /// </summary>
    private const string InWindow = """
        (CASE WHEN due_at IS NULL THEN due_date >= $startDate AND due_date < $endDate
              ELSE julianday(due_at) >= julianday($start) AND julianday(due_at) < julianday($end) END)
        """;

    private static void AddWindow(SqliteCommand command, long calendarId, CalendarWindow window)
    {
        var zoneStart = window.Start == DateTimeOffset.MinValue ? DateOnly.MinValue : FirstDayFrom(window.Start, window.Zone);
        var zoneEnd = window.End == DateTimeOffset.MaxValue ? DateOnly.MaxValue : FirstDayFrom(window.End, window.Zone);
        command.Parameters.AddWithValue("$calendar", calendarId);
        command.Parameters.AddWithValue("$start", window.Start.UtcDateTime.ToString("yyyy-MM-ddTHH:mm:ss.fffZ", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$end", window.End.UtcDateTime.ToString("yyyy-MM-ddTHH:mm:ss.fffZ", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$startDate", zoneStart.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$endDate", zoneEnd.ToString("O", CultureInfo.InvariantCulture));
    }

    /// <summary>
    /// For a calendar that gives its events new ids: a stored event the read no longer has takes the id of the only new
    /// one with its title and start, when it's the only such stored one too. Its row stays, with its done mark, moved
    /// date, matched item and reminders, and nothing counts as gone. Returns each old UID with its new one.
    /// </summary>
    private static List<(string Old, string New)> CarryToNewIds(SqliteConnection connection, long calendarId, IReadOnlyList<TypedOccurrence> events, CalendarWindow window)
    {
        var read = events.Select(typed => (typed.Occurrence.Uid, typed.Occurrence.Occurrence)).ToHashSet();
        var stored = new HashSet<(string Uid, string Occurrence)>();
        var gone = new List<(long Id, string Uid, (string Title, string Start) Same)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"SELECT id, event_uid, occurrence, title, due_date, due_at, {InWindow} FROM calendar_events WHERE calendar_id = $calendar";
            AddWindow(command, calendarId, window);
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                var key = (reader.GetString(1), reader.GetString(2));
                stored.Add(key);
                if (reader.GetInt64(6) != 0 && !read.Contains(key))
                {
                    var start = reader.IsDBNull(5) ? reader.GetString(4) : StartKey(DateTimeOffset.Parse(reader.GetString(5), CultureInfo.InvariantCulture));
                    gone.Add((reader.GetInt64(0), key.Item1, (reader.GetString(3), start)));
                }
            }
        }

        var renamed = new List<(string Old, string New)>();
        if (gone.Count == 0)
        {
            return renamed;
        }

        var added = events.Select(typed => typed.Occurrence)
            .Where(occurrence => !stored.Contains((occurrence.Uid, occurrence.Occurrence)))
            .GroupBy(occurrence => (occurrence.Title, occurrence.Start is { } at ? StartKey(at) : occurrence.Date.ToString("O", CultureInfo.InvariantCulture)))
            .Where(same => same.Count() == 1)
            .ToDictionary(same => same.Key, same => same.Single());
        foreach (var same in gone.GroupBy(row => row.Same).Where(same => same.Count() == 1))
        {
            if (!added.TryGetValue(same.Key, out var occurrence))
            {
                continue;
            }

            var row = same.Single();
            using var move = connection.CreateCommand();
            move.CommandText = "UPDATE calendar_events SET event_uid = $uid, occurrence = $occurrence WHERE id = $id";
            move.Parameters.AddWithValue("$uid", occurrence.Uid);
            move.Parameters.AddWithValue("$occurrence", occurrence.Occurrence);
            move.Parameters.AddWithValue("$id", row.Id);
            move.ExecuteNonQuery();
            if (row.Uid != occurrence.Uid)
            {
                renamed.Add((row.Uid, occurrence.Uid));
            }
        }

        return renamed.Distinct().ToList();

        static string StartKey(DateTimeOffset at) => at.UtcDateTime.ToString("O", CultureInfo.InvariantCulture);
    }

    /// <summary>
    /// What the user said about a series (its type, hidden, "Remind me before") goes to its new id too, when that has no
    /// rule. The rule itself moves, so a calendar that gives new ids every time doesn't collect them, unless other events
    /// still go by it, such as ones from before the window: then it's copied. A series that came back as many separate
    /// events keeps its rule to itself.
    /// </summary>
    private static void MoveRulesToNewIds(SqliteConnection connection, long calendarId, List<(string Old, string New)> renamed)
    {
        foreach (var (old, now) in renamed.GroupBy(pair => pair.Old).Where(news => news.Count() == 1).Select(news => news.Single()))
        {
            if (RuleInUse(connection, calendarId, old) is not { } rule || ReadRule(connection, calendarId, TypeRuleScope.Series, now) is not null || RuleInUse(connection, calendarId, now) is not null)
            {
                continue;
            }

            var stillUsed = SeriesOfCalendar(connection, calendarId).Exists(series => Follows(connection, calendarId, series.Uid, rule.Key));
            using var command = connection.CreateCommand();
            command.CommandText = stillUsed
                ? """
                    INSERT INTO calendar_type_rules (calendar_id, scope, key, type, hidden, remind_before, title, created_at)
                    SELECT calendar_id, scope, $new, type, hidden, remind_before, title, created_at FROM calendar_type_rules
                    WHERE calendar_id = $calendar AND scope = 'series' AND key = $old
                    """
                : "UPDATE calendar_type_rules SET key = $new WHERE calendar_id = $calendar AND scope = 'series' AND key = $old";
            command.Parameters.AddWithValue("$calendar", calendarId);
            command.Parameters.AddWithValue("$old", rule.Key);
            command.Parameters.AddWithValue("$new", now);
            command.ExecuteNonQuery();
        }
    }

    /// <summary>The first day whose midnight in the zone is at or after a moment, which is how the parser places whole days.</summary>
    private static DateOnly FirstDayFrom(DateTimeOffset moment, TimeZoneInfo zone)
    {
        var day = DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(moment, zone).DateTime);
        return IcsZones.ToInstant(day.ToDateTime(TimeOnly.MinValue), zone) >= moment ? day : day.AddDays(1);
    }

    /// <summary>
    /// The id for the next new calendar event, above every one used before. SQLite would give a deleted event's id to
    /// the next one added, and the old one's History rows and steps still hold it, so they'd become the new one's.
    /// </summary>
    private static long NextEventId(SqliteConnection connection) =>
        Math.Max(LastEventId(connection), ScalarLong(connection, "SELECT COALESCE(MAX(id), 0) FROM calendar_events")) + 1;

    /// <summary>The same, remembered as used, for a caller that adds one event at a time.</summary>
    private static long TakeEventId(SqliteConnection connection)
    {
        var id = NextEventId(connection);
        WritePreference(connection, LastEventIdKey, id.ToString(CultureInfo.InvariantCulture));
        return id;
    }

    private static long LastEventId(SqliteConnection connection) =>
        long.TryParse(ReadPreference(connection, LastEventIdKey), CultureInfo.InvariantCulture, out var id) ? id : 0;

    /// <summary>As the database opens: counts every id in use, or still pointed at by History or a step, as used.</summary>
    private void KeepEventIdsUsed()
    {
        using var lease = Connect(out var connection);
        var highest = ScalarLong(connection, """
            SELECT MAX(
                (SELECT COALESCE(MAX(id), 0) FROM calendar_events),
                (SELECT COALESCE(MAX(item_id), 0) FROM item_history WHERE source = 'Calendar'),
                (SELECT COALESCE(MAX(parent_event_id), 0) FROM items))
            """);
        if (highest > LastEventId(connection))
        {
            WritePreference(connection, LastEventIdKey, highest.ToString(CultureInfo.InvariantCulture));
        }
    }

    /// <summary>Items moved by reads since To do last asked, for its undo bar. Each move is given once.</summary>
    private readonly List<CalendarFollow> _calendarFollows = [];

    /// <summary>The items reads moved with their calendar events since the last call (plan 2.5), for To do's undo bar.</summary>
    public IReadOnlyList<CalendarFollow> TakeCalendarFollows()
    {
        lock (_root._calendarFollows)
        {
            var follows = _root._calendarFollows.ToList();
            _root._calendarFollows.Clear();
            return follows;
        }
    }

    /// <summary>
    /// Undo on "Moved Paper 2 to Friday": each item goes back to its old day, if it's still where the calendar put it,
    /// and stops following its calendar event, so no later read moves it again.
    /// </summary>
    public void KeepItemDates(IReadOnlyList<CalendarFollow> follows, DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        foreach (var follow in follows)
        {
            using (var stays = connection.CreateCommand())
            {
                stays.CommandText = $"UPDATE calendar_events SET item_stays = 1 WHERE matched_item_id = $id AND match_source = '{MatchAuto}'";
                stays.Parameters.AddWithValue("$id", follow.ItemId);
                stays.ExecuteNonQuery();
            }

            if (OpenItemDate(connection, follow.ItemId) == follow.To)
            {
                ApplyChange(connection, 0, new ItemChange(ItemSource.Capture, follow.ItemId, ChangeAction.Update, DueDate: follow.From), now);
            }
        }

        transaction.Commit();
    }

    /// <summary>The day of an open, one-time typed item, or null when it's done, canceled, repeating or gone.</summary>
    private static DateOnly? OpenItemDate(SqliteConnection connection, long itemId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT due_date FROM items WHERE id = $id AND done = 0 AND canceled = 0 AND recurrence IS NULL AND due_date IS NOT NULL";
        command.Parameters.AddWithValue("$id", itemId);
        return command.ExecuteScalar() is string date ? DateOnly.Parse(date, CultureInfo.InvariantCulture) : null;
    }

    /// <summary>A calendar's events that a typed item stands in for and still follows, with the day each is on before a read.</summary>
    private static List<(string Uid, string Occurrence, DateOnly Date, long ItemId)> FollowingItems(SqliteConnection connection, long calendarId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT event_uid, occurrence, {EventDueDate}, matched_item_id FROM calendar_events
            WHERE calendar_id = $calendar AND match_source = '{MatchAuto}' AND matched_item_id IS NOT NULL AND item_stays = 0
            """;
        command.Parameters.AddWithValue("$calendar", calendarId);
        var rows = new List<(string, string, DateOnly, long)>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            rows.Add((reader.GetString(0), reader.GetString(1), DateOnly.Parse(reader.GetString(2), CultureInfo.InvariantCulture), reader.GetInt64(3)));
        }

        return rows;
    }

    /// <summary>
    /// Plan 2.5: when the calendar moved an event, the typed item standing in for it goes with it, as long as the user
    /// never moved the item: it's open, one-time, and still on the event's old day. Only the day changes.
    /// </summary>
    private static List<CalendarFollow> FollowMovedEvents(SqliteConnection connection, long calendarId, List<(string Uid, string Occurrence, DateOnly Date, long ItemId)> following)
    {
        var follows = new List<CalendarFollow>();
        if (following.Count == 0)
        {
            return follows;
        }

        var calendar = "";
        using (var name = connection.CreateCommand())
        {
            name.CommandText = "SELECT name FROM calendars WHERE id = $calendar";
            name.Parameters.AddWithValue("$calendar", calendarId);
            calendar = name.ExecuteScalar() as string ?? "";
        }

        foreach (var (uid, occurrence, before, itemId) in following)
        {
            using var command = connection.CreateCommand();
            command.CommandText = $"""
                SELECT {EventDueDate} FROM calendar_events
                WHERE calendar_id = $calendar AND event_uid = $uid AND occurrence = $occurrence AND match_source = '{MatchAuto}' AND matched_item_id = $item
                """;
            command.Parameters.AddWithValue("$calendar", calendarId);
            command.Parameters.AddWithValue("$uid", uid);
            command.Parameters.AddWithValue("$occurrence", occurrence);
            command.Parameters.AddWithValue("$item", itemId);
            if (command.ExecuteScalar() is not string text)
            {
                continue;
            }

            var after = DateOnly.Parse(text, CultureInfo.InvariantCulture);
            if (after == before || OpenItemDate(connection, itemId) != before || follows.Any(follow => follow.ItemId == itemId))
            {
                continue;
            }

            var applied = ApplyChange(connection, 0, new ItemChange(ItemSource.Capture, itemId, ChangeAction.Update, DueDate: after), DateTime.Now);
            if (applied.Applied)
            {
                follows.Add(new CalendarFollow(itemId, applied.Title, before, after, calendar));
            }
        }

        return follows;
    }

    /// <summary>
    /// True when To do should say "Nothing from your calendars in the next 7 days": a calendar this PC reads has been
    /// read, and no live calendar has an event, shown or stood in for by a typed item, from today through 6 days on.
    /// </summary>
    public bool CalendarWeekIsQuiet(DateOnly today)
    {
        if (!GetCalendars().Any(calendar => calendar.HasLink && calendar.State.CheckedAt is not null))
        {
            return false;
        }

        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        var day = EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal);
        command.CommandText = $"""
            SELECT EXISTS (SELECT 1 FROM calendar_events e JOIN calendars c ON c.id = e.calendar_id AND c.removed_at IS NULL
            WHERE e.hidden = 0 AND e.canceled = 0 AND {day} <= $last AND {EventLastDayOfE} >= $today)
            """;
        command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$last", today.AddDays(CalendarFollows.QuietWeekDays - 1).ToString("O", CultureInfo.InvariantCulture));
        return command.ExecuteScalar() is 0L;
    }

    /// <summary>
    /// Typed items that stand in for a calendar event, by item id, with that event's calendar and group, so filters put
    /// them under the calendar rather than Personal (plan 2.4, 2.5). An item matched in several goes with the first in Settings order.
    /// </summary>
    public IReadOnlyDictionary<long, CalendarStandIn> GetCalendarStandIns()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT e.matched_item_id, e.calendar_id, e.course FROM calendar_events e JOIN calendars c ON c.id = e.calendar_id AND c.removed_at IS NULL
            WHERE e.match_source = '{MatchAuto}' AND e.matched_item_id IS NOT NULL AND e.hidden = 0
            ORDER BY c.position, c.id, e.id
            """;
        var standIns = new Dictionary<long, CalendarStandIn>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            var course = reader.IsDBNull(2) || reader.GetString(2).Trim() is not { Length: > 0 } code ? null : ItemGroups.ShortCourse(code);
            standIns.TryAdd(reader.GetInt64(0), new CalendarStandIn(reader.GetInt64(1), course));
        }

        return standIns;
    }

    /// <summary>
    /// Matches typed items to the calendar events already stored (plan 2.5), for a read that found the calendar as it
    /// was: an item typed since the last read is still new to it, and would otherwise stay a second row until the
    /// calendar next changed.
    /// </summary>
    public void MatchTypedItems(DateOnly today)
    {
        using var lease = ConnectForWrite(out var connection);
        using var transaction = Begin(connection);
        MatchTypedItems(connection, today);
        transaction.Commit();
    }

    /// <summary>
    /// Matches open typed items to calendar events they're the same as (plan 2.5), so To do shows one row: the typed
    /// one, which carries the user's own reminders and steps. A pair the user split with "Not the same" stays split.
    /// </summary>
    private static void MatchTypedItems(SqliteConnection connection, DateOnly today)
    {
        var items = new List<(long Id, ItemKind Kind, string Title, DateOnly Date, TimeOnly? Time)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = """
                SELECT id, kind, title, due_date, due_time FROM items
                WHERE done = 0 AND canceled = 0 AND due_date IS NOT NULL AND due_date >= $from
                  AND kind IN ('Task', 'Deadline', 'Exam', 'Event', 'Reminder')
                  AND id NOT IN (SELECT matched_item_id FROM calendar_events WHERE matched_item_id IS NOT NULL)
                """;
            command.Parameters.AddWithValue("$from", today.AddDays(-MatchDaysBack).ToString("O", CultureInfo.InvariantCulture));
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (Enum.TryParse<ItemKind>(reader.GetString(1), out var kind))
                {
                    items.Add((reader.GetInt64(0), kind, reader.GetString(2), DateOnly.Parse(reader.GetString(3), CultureInfo.InvariantCulture),
                        reader.IsDBNull(4) ? null : TimeOnly.Parse(reader.GetString(4), CultureInfo.InvariantCulture)));
                }
            }
        }

        if (items.Count == 0)
        {
            return;
        }

        var matches = new List<(long EventId, long ItemId)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = $"""
                SELECT id, title, type, {EventDueDate}, {EventDueAt} FROM calendar_events
                WHERE matched_item_id IS NULL AND match_source IS NULL AND done = 0 AND {EventDueDate} >= $from
                ORDER BY id
                """;
            command.Parameters.AddWithValue("$from", today.AddDays(-MatchDaysBack).ToString("O", CultureInfo.InvariantCulture));
            using var reader = command.ExecuteReader();
            var taken = new HashSet<long>();
            while (reader.Read())
            {
                if (!Enum.TryParse<EventType>(reader.GetString(2), out var type))
                {
                    continue;
                }

                var date = DateOnly.Parse(reader.GetString(3), CultureInfo.InvariantCulture);
                TimeOnly? time = reader.IsDBNull(4) ? null : TimeOnly.FromDateTime(DateTimeOffset.Parse(reader.GetString(4), CultureInfo.InvariantCulture).LocalDateTime);
                var title = reader.GetString(1);
                var item = items.FirstOrDefault(candidate => !taken.Contains(candidate.Id) && CalendarMatching.IsSame(candidate.Kind, candidate.Title, candidate.Date, candidate.Time, type, title, date, time));
                if (item.Id != 0)
                {
                    taken.Add(item.Id);
                    matches.Add((reader.GetInt64(0), item.Id));
                }
            }
        }

        foreach (var (eventId, itemId) in matches)
        {
            using var update = connection.CreateCommand();
            update.CommandText = $"UPDATE calendar_events SET matched_item_id = $item, match_source = '{MatchAuto}' WHERE id = $id";
            update.Parameters.AddWithValue("$item", itemId);
            update.Parameters.AddWithValue("$id", eventId);
            update.ExecuteNonQuery();
        }
    }

    /// <summary>The typed item a calendar event is shown as, or null when it shows as itself.</summary>
    public long? GetMatchedItem(long eventId)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT matched_item_id FROM calendar_events WHERE id = $id AND match_source = '{MatchAuto}'";
        command.Parameters.AddWithValue("$id", eventId);
        return command.ExecuteScalar() is long id ? id : null;
    }

    /// <summary>
    /// The classes and exams from calendars with Time to leave on and minutes to get there (plan 2.7), that haven't
    /// started, within two days, as meetings for the Time to leave alerts. An appointment gets its Time to leave as a
    /// reminder, so it's here only when its calendar's reminders are off. A work shift never gets one. Hidden series and events shown as a typed item are left out.
    /// </summary>
    public IReadOnlyList<Schedule.ClassOccurrence> GetCalendarLeaves(DateTime now)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT e.title, e.location, e.type, {EventDueAt.Replace("due_", "e.due_", StringComparison.Ordinal)} AS starts, e.ends_at, c.travel_minutes
            FROM calendar_events e JOIN calendars c ON c.id = e.calendar_id
            WHERE (e.type IN ('Class', 'Exam') OR (e.type = 'Appointment' AND c.reminders = 0)) AND e.done = 0 AND e.canceled = 0 AND c.leave_alerts <> 0 AND c.travel_minutes > 0
              AND {EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal)} >= $today AND {EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal)} <= $last
              AND {EventShows("e")}
            """;
        command.Parameters.AddWithValue("$today", DateOnly.FromDateTime(now).ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$last", DateOnly.FromDateTime(now).AddDays(2).ToString("O", CultureInfo.InvariantCulture));
        var coming = new List<Schedule.ClassOccurrence>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (reader.IsDBNull(3) || !Enum.TryParse<EventType>(reader.GetString(2), out var type))
            {
                continue;
            }

            var start = DateTimeOffset.Parse(reader.GetString(3), CultureInfo.InvariantCulture).LocalDateTime;
            if (start <= now)
            {
                continue;
            }

            var end = reader.IsDBNull(4) ? start : DateTimeOffset.Parse(reader.GetString(4), CultureInfo.InvariantCulture).LocalDateTime;
            var meeting = new Schedule.ClassMeeting(reader.GetString(0), reader.IsDBNull(1) ? "" : reader.GetString(1), [start.DayOfWeek],
                TimeOnly.FromDateTime(start), TimeOnly.FromDateTime(end), reader.GetInt32(5), type, PlanNight: false,
                StartsOn: DateOnly.FromDateTime(start), EndsOn: DateOnly.FromDateTime(start));
            coming.Add(new Schedule.ClassOccurrence(meeting, start));
        }

        return coming;
    }

    /// <summary>
    /// The first calendar class, work shift, appointment or exam on a morning's day (plan 2.7), for bedtime: plain
    /// events and deadlines don't set the night. Its minutes to get there count only with Time to leave on, and never
    /// for a work shift, since the user works from home. Null when there's none.
    /// </summary>
    public Schedule.ClassOccurrence? GetFirstCalendarCommitment(DateOnly morning)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT e.title, e.location, e.type, {EventDueAt.Replace("due_", "e.due_", StringComparison.Ordinal)}, e.ends_at,
                CASE WHEN c.leave_alerts <> 0 AND e.type <> 'Shift' THEN c.travel_minutes ELSE 0 END
            FROM calendar_events e JOIN calendars c ON c.id = e.calendar_id
            WHERE e.type IN ('Class', 'Shift', 'Appointment', 'Exam') AND e.done = 0 AND e.canceled = 0
              AND {EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal)} = $day AND {EventShows("e")}
            """;
        command.Parameters.AddWithValue("$day", morning.ToString("O", CultureInfo.InvariantCulture));
        Schedule.ClassOccurrence? first = null;
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (reader.IsDBNull(3) || !Enum.TryParse<EventType>(reader.GetString(2), out var type))
            {
                continue;
            }

            var start = DateTimeOffset.Parse(reader.GetString(3), CultureInfo.InvariantCulture).LocalDateTime;
            if (DateOnly.FromDateTime(start) != morning || (first is not null && start >= first.Start))
            {
                continue;
            }

            var end = reader.IsDBNull(4) ? start : DateTimeOffset.Parse(reader.GetString(4), CultureInfo.InvariantCulture).LocalDateTime;
            var meeting = new Schedule.ClassMeeting(reader.GetString(0), reader.IsDBNull(1) ? "" : reader.GetString(1), [start.DayOfWeek],
                TimeOnly.FromDateTime(start), TimeOnly.FromDateTime(end), reader.GetInt32(5), type, LeaveAlerts: false,
                StartsOn: morning, EndsOn: morning);
            first = new Schedule.ClassOccurrence(meeting, start);
        }

        return first;
    }

    /// <summary>
    /// The calendars' timed events from <paramref name="first"/> through <paramref name="last"/> that a regular
    /// schedule entry could be the same as (plan 2.5, <see cref="Schedule.SameCommitment"/>): every type but a deadline,
    /// from calendars still in use, leaving out hidden series. One the user marked done or canceled is still given,
    /// marked gone, so the entry it stands in for doesn't come back in its place. The same event in two calendars comes
    /// twice, the calendar higher in Settings first.
    /// </summary>
    public IReadOnlyList<Schedule.CalendarSlot> GetCalendarSlots(DateOnly first, DateOnly last)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        var day = EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal);
        command.CommandText = $"""
            SELECT e.id, e.title, e.course, e.location, e.type, {EventDueAt.Replace("due_", "e.due_", StringComparison.Ordinal)},
                CASE WHEN e.due_override IS NULL THEN e.ends_at END, e.done, e.canceled,
                CASE WHEN e.type <> 'Shift' THEN c.travel_minutes ELSE 0 END, e.calendar_id || ':' || e.event_uid,
                CASE WHEN e.type <> 'Shift' AND c.leave_alerts <> 0 THEN c.travel_minutes ELSE 0 END, e.occurrence,
                COALESCE(e.match_source = '{MatchAuto}' AND EXISTS (SELECT 1 FROM items i WHERE i.id = e.matched_item_id AND i.canceled = 0), 0)
            FROM calendar_events e JOIN calendars c ON c.id = e.calendar_id AND c.removed_at IS NULL
            WHERE e.hidden = 0 AND e.type <> 'Deadline' AND {day} >= $first AND {day} <= $last
            ORDER BY c.position, c.id, e.id
            """;
        command.Parameters.AddWithValue("$first", first.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$last", last.ToString("O", CultureInfo.InvariantCulture));
        var slots = new List<Schedule.CalendarSlot>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (reader.IsDBNull(5) || !Enum.TryParse<EventType>(reader.GetString(4), out var type))
            {
                continue;
            }

            var start = DateTimeOffset.Parse(reader.GetString(5), CultureInfo.InvariantCulture).LocalDateTime;
            var end = reader.IsDBNull(6) ? start : DateTimeOffset.Parse(reader.GetString(6), CultureInfo.InvariantCulture).LocalDateTime;
            slots.Add(new Schedule.CalendarSlot(
                reader.GetInt64(0),
                start,
                end > start ? end : start,
                reader.GetString(1),
                reader.IsDBNull(2) ? null : reader.GetString(2),
                reader.IsDBNull(3) ? null : reader.GetString(3),
                type,
                Gone: reader.GetInt64(7) != 0 || reader.GetInt64(8) != 0,
                TravelMinutes: reader.GetInt32(9),
                Series: reader.IsDBNull(10) ? null : reader.GetString(10),
                LeaveMinutes: reader.GetInt32(11),
                Original: reader.IsDBNull(12) ? null : Schedule.SameCommitment.OriginalStart(reader.GetString(12)),
                ShownAsItem: reader.GetInt64(13) != 0));
        }

        return slots;
    }

    /// <summary>Typed items shown as one row with a calendar event: item id to the name of that event's calendar.</summary>
    public IReadOnlyDictionary<long, string> GetCalendarMatches()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT e.matched_item_id, MIN(COALESCE(c.name, '')) FROM calendar_events e LEFT JOIN calendars c ON c.id = e.calendar_id
            WHERE e.match_source = '{MatchAuto}' AND e.matched_item_id IS NOT NULL AND (c.id IS NULL OR c.removed_at IS NULL)
            GROUP BY e.matched_item_id
            """;
        var matches = new Dictionary<long, string>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            matches[reader.GetInt64(0)] = reader.GetString(1);
        }

        return matches;
    }

    /// <summary>
    /// "Not the same" (plan 2.5): splits a calendar event from the typed item it was matched to, for good. Both show
    /// again, and no read matches that event again. The calendar event's id or the typed item's id can be given.
    /// </summary>
    public bool SplitMatch(StoredItem item)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = item.Source == ItemSource.Calendar
            ? $"UPDATE calendar_events SET match_source = '{MatchRefused}' WHERE id = $id AND match_source = '{MatchAuto}'"
            : $"UPDATE calendar_events SET match_source = '{MatchRefused}' WHERE matched_item_id = $id AND match_source = '{MatchAuto}'";
        command.Parameters.AddWithValue("$id", item.Id);
        return command.ExecuteNonQuery() > 0;
    }

    /// <summary>Done on either side of a match marks both (plan 2.5). Only the flag moves, so History keeps one line.</summary>
    private static void MirrorDone(SqliteConnection connection, ItemSource source, long id, bool done, DateTime now)
    {
        using var command = connection.CreateCommand();
        command.CommandText = source == ItemSource.Calendar
            ? $"""
                UPDATE items SET done = $done, done_at = $doneAt
                WHERE id = (SELECT matched_item_id FROM calendar_events WHERE id = $id AND match_source = '{MatchAuto}') AND done <> $done
                """
            : $"""
                UPDATE calendar_events SET done = $done, done_at = $doneAt, reopened = 0
                WHERE matched_item_id = $id AND match_source = '{MatchAuto}' AND done <> $done
                """;
        command.Parameters.AddWithValue("$done", done ? 1 : 0);
        command.Parameters.AddWithValue("$doneAt", done ? FormatReminder(now) : DBNull.Value);
        command.Parameters.AddWithValue("$id", id);
        command.ExecuteNonQuery();
    }

    /// <summary>
    /// Calendar occurrences from <paramref name="first"/> to <paramref name="last"/> that aren't deadlines, for Week:
    /// classes, shifts, appointments, events and exams, each once, as rows with their type. An all-day event that
    /// covers any of those days is one of them, even when it started before the first.
    /// </summary>
    public IReadOnlyList<StoredItem> GetCalendarWeek(DateOnly first, DateOnly last)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT {EventColumns} FROM calendar_events
            WHERE type <> 'Deadline' AND canceled = 0 AND {EventLastDay} >= $first AND {EventDueDate} <= $last AND {EventShows("calendar_events")}
            ORDER BY {EventDueDate}, {EventDueAt}, id
            """;
        command.Parameters.AddWithValue("$first", first.ToString("O", CultureInfo.InvariantCulture));
        command.Parameters.AddWithValue("$last", last.ToString("O", CultureInfo.InvariantCulture));
        var events = new List<StoredItem>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            events.Add(ReadEvent(reader));
        }

        return events;
    }
}
