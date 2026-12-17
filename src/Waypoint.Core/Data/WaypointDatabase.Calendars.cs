using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;

namespace Waypoint.Core.Data;

/// <summary>
/// A calendar link as Waypoint keeps it (docs/design/general-calendar-plan.md 2.4 and 4.2), without its link: that is a
/// secret, read only by the code that fetches it. <paramref name="HasLink"/> is false for a calendar whose link isn't
/// on this PC: one kept from a link removed earlier, or one added on the phone.
/// </summary>
/// <param name="Usually">"Most events here are...", also the type used when the guesser is unsure.</param>
/// <param name="State">How reading it went: ETag, body hash, failures and when it's next due.</param>
/// <param name="TriedAt">When it was last tried, good or not.</param>
/// <param name="Found">How many events the last good read kept.</param>
/// <param name="Notes">Plain lines from the last read, such as a time zone Waypoint didn't know.</param>
/// <param name="ReadOn">The day its repeats were last worked out, so a new day reads it all again as the window moves.</param>
public sealed record StoredCalendar(
    long Id,
    string Name,
    string Host,
    EventType? Usually,
    int TravelMinutes,
    bool Reminders,
    bool LeaveAlerts,
    int Position,
    bool HasLink,
    bool FromSetupFile,
    DateTime AddedAt,
    DateTime? RemovedAt,
    CalendarFetchState State,
    DateTimeOffset? TriedAt,
    int Found,
    IReadOnlyList<string> Notes,
    DateOnly? ReadOn)
{
    public GuessCalendar ForGuesser() => new(Name, Host, Usually);
}

/// <summary>
/// The calendars table, the corrections table, and the one-time move from the single calendar feed to them
/// (docs/design/general-calendar-plan.md 4). The link of each calendar stays in this database, as the feed's did, but it is
/// never synced, logged or shown: only its host is.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>Set to 1 in the same write as the last step of the move to calendars, so it runs once.</summary>
    public const string CalendarsMigrationKey = "calendars_migration";

    /// <summary>
    /// The calendar the move made for events whose link isn't known on its own: a removed link, or one only in
    /// settings.json, which the database can't read. <see cref="AdoptSetupFileCalendar"/> gives it the file's link.
    /// </summary>
    private const string EarlierCalendarKey = "calendars_migration_earlier";

    /// <summary>Set once settings.json's calendarFeedUrl has been taken in as a calendar, so removing it sticks.</summary>
    private const string SetupFileAdoptedKey = "calendar_setup_file_adopted";

    /// <summary>The ending of the copy made just before the move, which is kept apart from the daily ones.</summary>
    private const string BeforeCalendarsSuffix = "-before-calendars";

    /// <summary>For tests only: called with the database's path and each step's name as the move runs, so a test can fail it partway.</summary>
    internal static Action<string, string>? CalendarMigrationStep;

    /// <summary>
    /// The title words that made the old feed count an event as scheduled rather than due (ItemGroups.FeedEventWords
    /// before calendars). The move gives those rows type Event and the rest Deadline, as before.
    /// </summary>
    private static readonly string[] OldFeedEventWords = ["Help Session", "Review Session", "Office Hours", "Holiday", "Fall Break", "Spring Break", "Lecture", "Meeting", "Appointment"];

    private const string CalendarColumns = """
        id, name, host, usually, travel_minutes, reminders, leave_alerts, position, url <> '', from_setup_file, added_at, removed_at,
        etag, last_modified, body_hash, checked_at, content_changed_at, last_error, failures, next_try_at, tried_at, found, notes, read_on
        """;

    private const string CalendarsTableSql = """
        CREATE TABLE IF NOT EXISTS calendars (
            id INTEGER PRIMARY KEY,
            name TEXT NOT NULL,
            host TEXT NOT NULL DEFAULT '',
            url TEXT NOT NULL DEFAULT '',
            usually TEXT,
            travel_minutes INTEGER NOT NULL DEFAULT 0,
            reminders INTEGER NOT NULL DEFAULT 1,
            leave_alerts INTEGER NOT NULL DEFAULT 0,
            position INTEGER NOT NULL DEFAULT 0,
            etag TEXT,
            last_modified TEXT,
            body_hash TEXT,
            checked_at TEXT,
            content_changed_at TEXT,
            last_error TEXT,
            failures INTEGER NOT NULL DEFAULT 0,
            next_try_at TEXT,
            tried_at TEXT,
            found INTEGER NOT NULL DEFAULT 0,
            notes TEXT,
            read_on TEXT,
            from_setup_file INTEGER NOT NULL DEFAULT 0,
            added_at TEXT NOT NULL,
            removed_at TEXT,
            uid TEXT
        );
        CREATE UNIQUE INDEX IF NOT EXISTS calendars_uid ON calendars (uid);
        CREATE TABLE IF NOT EXISTS calendar_type_rules (
            id INTEGER PRIMARY KEY,
            calendar_id INTEGER NOT NULL,
            scope TEXT NOT NULL,
            key TEXT NOT NULL,
            type TEXT,
            hidden INTEGER NOT NULL DEFAULT 0,
            remind_before INTEGER,
            created_at TEXT NOT NULL,
            removed_at TEXT,
            uid TEXT,
            UNIQUE (calendar_id, scope, key)
        );
        CREATE UNIQUE INDEX IF NOT EXISTS calendar_type_rules_uid ON calendar_type_rules (uid);
        """;

    /// <summary>
    /// calendar_events as the move leaves it: one row per occurrence, keyed by calendar, the calendar's own UID and
    /// the occurrence. <c>uid</c> is the row's sync uid: rows from the old feed keep theirs, which was the feed's UID.
    /// The calendar and the matched item aren't foreign keys, so a calendar removed on another device or a deleted
    /// item never blocks a write: reads join to them instead.
    /// </summary>
    private const string CalendarEventsTableSql = """
        CREATE TABLE {0} (
            id INTEGER PRIMARY KEY,
            calendar_id INTEGER,
            event_uid TEXT NOT NULL,
            occurrence TEXT NOT NULL DEFAULT '',
            title TEXT NOT NULL,
            course TEXT,
            due_date TEXT NOT NULL,
            due_at TEXT,
            ends_at TEXT,
            end_date TEXT,
            location TEXT,
            repeats INTEGER NOT NULL DEFAULT 0,
            type TEXT NOT NULL DEFAULT 'Deadline',
            guess TEXT,
            confidence INTEGER,
            type_source TEXT NOT NULL DEFAULT 'guess',
            hidden INTEGER NOT NULL DEFAULT 0,
            matched_item_id INTEGER,
            match_source TEXT,
            item_stays INTEGER NOT NULL DEFAULT 0,
            done INTEGER NOT NULL DEFAULT 0,
            done_at TEXT,
            nudges TEXT,
            canceled INTEGER NOT NULL DEFAULT 0,
            due_override TEXT,
            due_override_at TEXT,
            reopened INTEGER NOT NULL DEFAULT 0,
            uid TEXT,
            UNIQUE (calendar_id, event_uid, occurrence)
        )
        """;

    /// <summary>
    /// Moves the single calendar feed to calendars (plan 4.3), once. A copy of the database is made first. Everything
    /// else happens in one write, with the preference set last, so a failure anywhere leaves the old tables exactly as
    /// they were and the next start tries again. Old preferences stay, unread, for an older build.
    /// </summary>
    private void MoveToCalendars()
    {
        Execute(CalendarsTableSql);
        if (GetPreference(CalendarsMigrationKey) is not null)
        {
            return;
        }

        void Step(string name) => CalendarMigrationStep?.Invoke(DatabasePath, name);
        using var lease = Connect(out var connection);
        var rebuild = !ColumnExists(connection, "calendar_events", "event_uid");
        var link = CalendarFeedSetup.Saved(this);
        if (rebuild && (link is not null || ScalarLong(connection, "SELECT COUNT(*) FROM calendar_events") > 0))
        {
            try
            {
                // The copy is the old database as it was, so restoring it moves it again, with a copy of its own.
                SaveCopy(DateTime.Now, BeforeCalendarsSuffix);
                Step("copied");
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException or SqliteException)
            {
                // Nothing is dropped by the move, so it goes ahead without the copy rather than leave the old tables.
            }
        }

        RunSql(connection, "PRAGMA foreign_keys = OFF");
        try
        {
            using (var transaction = connection.BeginTransaction())
            {
                MoveToCalendars(connection, rebuild, link, Step);
                Step("check");
                using (var check = connection.CreateCommand())
                {
                    check.CommandText = "PRAGMA foreign_key_check";
                    using var reader = check.ExecuteReader();
                    if (reader.Read())
                    {
                        throw new InvalidOperationException("Moving to calendars would leave a row pointing at nothing, so nothing was changed.");
                    }
                }

                WritePreference(connection, CalendarsMigrationKey, "1");
                transaction.Commit();
            }
        }
        finally
        {
            RunSql(connection, "PRAGMA foreign_keys = ON");
        }
    }

    private static void MoveToCalendars(SqliteConnection connection, bool rebuild, string? link, Action<string> step)
    {
        step("calendar");
        var hasEvents = ScalarLong(connection, "SELECT COUNT(*) FROM calendar_events") > 0;
        long? calendarId = null;
        var added = Moment(DateTime.Now);
        if (link is not null)
        {
            var host = CalendarLinks.Host(link);
            calendarId = InsertCalendar(connection, CalendarLinks.DefaultName(null, host), link, host, EventType.Deadline, added, position: 0, fromSetupFile: false);
        }
        else if (hasEvents)
        {
            // The link was removed earlier and what it added stayed, or it's only in settings.json.
            calendarId = InsertCalendar(connection, CalendarLinks.EarlierName, "", "", EventType.Deadline, added, position: 0, fromSetupFile: false);
            WritePreference(connection, EarlierCalendarKey, calendarId.Value.ToString(CultureInfo.InvariantCulture));
        }

        if (!rebuild)
        {
            return;
        }

        step("rebuild");
        RunSql(connection, string.Format(CultureInfo.InvariantCulture, CalendarEventsTableSql, "calendar_events_new"));
        var scheduled = string.Join(" OR ", OldFeedEventWords.Select(word => $"instr(lower(title), '{word.ToLowerInvariant()}') > 0"));
        var hasUid = ColumnExists(connection, "calendar_events", "uid");
        using (var copy = connection.CreateCommand())
        {
            copy.CommandText = $"""
                INSERT INTO calendar_events_new (id, calendar_id, event_uid, occurrence, title, course, due_date, due_at, done, done_at,
                    nudges, canceled, due_override, due_override_at, reopened, type, guess, confidence, type_source, repeats, hidden, uid)
                SELECT id, $calendar, uid, '', title, course, due_date, due_at, done, done_at,
                    nudges, canceled, due_override, due_override_at, reopened,
                    CASE WHEN (instr(lower(title), 'signup') = 0 AND instr(lower(title), 'sign up') = 0) AND ({scheduled}) THEN 'Event' ELSE 'Deadline' END,
                    NULL, NULL, 'old', 0, 0, {(hasUid ? "uid" : "NULL")}
                FROM calendar_events
                """;
            copy.Parameters.AddWithValue("$calendar", (object?)calendarId ?? DBNull.Value);
            copy.ExecuteNonQuery();
        }

        step("swap");
        RunSql(connection, """
            DROP TABLE calendar_events;
            ALTER TABLE calendar_events_new RENAME TO calendar_events;
            CREATE UNIQUE INDEX IF NOT EXISTS calendar_events_uid ON calendar_events (uid);
            CREATE INDEX IF NOT EXISTS calendar_events_due ON calendar_events (due_date);
            """);
    }

    /// <summary>
    /// Takes settings.json's calendarFeedUrl in as a calendar, once (plan 4.3, from_setup_file). The calendar the move
    /// kept the feed's events in gets the link, so they carry on; otherwise a new calendar is added. A link already
    /// used by a calendar here, or one taken in before and removed since, is left alone.
    /// </summary>
    public void AdoptSetupFileCalendar(string? fileLink, DateTime now)
    {
        if (CalendarLinks.Clean(fileLink) is not { } link)
        {
            return;
        }

        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        if (ReadPreference(connection, SetupFileAdoptedKey) is not null)
        {
            return;
        }

        var host = CalendarLinks.Host(link);
        var taken = ScalarLong(connection, "SELECT COUNT(*) FROM calendars WHERE url = $v", link) > 0;
        if (!taken)
        {
            var earlier = long.TryParse(ReadPreference(connection, EarlierCalendarKey), CultureInfo.InvariantCulture, out var id)
                && ScalarLong(connection, "SELECT COUNT(*) FROM calendars WHERE id = $v AND url = '' AND removed_at IS NULL", id) > 0
                ? id : (long?)null;
            if (earlier is { } kept)
            {
                using var update = connection.CreateCommand();
                update.CommandText = "UPDATE calendars SET url = $url, host = $host, name = $name, from_setup_file = 1 WHERE id = $id";
                update.Parameters.AddWithValue("$url", link);
                update.Parameters.AddWithValue("$host", host);
                update.Parameters.AddWithValue("$name", CalendarLinks.DefaultName(null, host));
                update.Parameters.AddWithValue("$id", kept);
                update.ExecuteNonQuery();
            }
            else
            {
                InsertCalendar(connection, CalendarLinks.DefaultName(null, host), link, host, CalendarLinks.UsuallyFor(host), Moment(now), NextCalendarPosition(connection), fromSetupFile: true);
            }
        }

        WritePreference(connection, SetupFileAdoptedKey, "1");
        transaction.Commit();
    }

    /// <summary>Calendars in the order they're listed, the removed ones too when asked.</summary>
    public IReadOnlyList<StoredCalendar> GetCalendars(bool withRemoved = false)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT {CalendarColumns} FROM calendars {(withRemoved ? "" : "WHERE removed_at IS NULL")} ORDER BY position, id";
        var calendars = new List<StoredCalendar>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            calendars.Add(ReadCalendar(reader));
        }

        return calendars;
    }

    public StoredCalendar? GetCalendar(long id)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"SELECT {CalendarColumns} FROM calendars WHERE id = $id";
        command.Parameters.AddWithValue("$id", id);
        using var reader = command.ExecuteReader();
        return reader.Read() ? ReadCalendar(reader) : null;
    }

    /// <summary>
    /// The link of a calendar, for the code that reads it and nothing else: it's never shown, logged or synced. Null
    /// when the calendar has none on this PC.
    /// </summary>
    internal string? GetCalendarLink(long id)
    {
        using var lease = Connect(out var connection);
        return ScalarText(connection, "SELECT url FROM calendars WHERE id = $id AND url <> ''", id);
    }

    /// <summary>Whether a calendar in use already reads this cleaned link.</summary>
    public bool HasCalendarLink(string link)
    {
        using var lease = Connect(out var connection);
        return ScalarLong(connection, "SELECT COUNT(*) FROM calendars WHERE url = $v AND removed_at IS NULL", link) > 0;
    }

    /// <summary>Adds a calendar at the end of the list and returns its id.</summary>
    public long AddCalendar(string name, string link, EventType? usually, DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var id = InsertCalendar(connection, CalendarLinks.CleanName(name) ?? CalendarLinks.DefaultName(null, CalendarLinks.Host(link)), link, CalendarLinks.Host(link), usually, Moment(now), NextCalendarPosition(connection), fromSetupFile: false);
        transaction.Commit();
        return id;
    }

    public bool RenameCalendar(long id, string name)
    {
        if (CalendarLinks.CleanName(name) is not { } clean)
        {
            return false;
        }

        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE calendars SET name = $name WHERE id = $id AND removed_at IS NULL";
        command.Parameters.AddWithValue("$name", clean);
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteNonQuery() > 0;
    }

    /// <summary>
    /// A calendar's own settings (plan 2.4), from Settings → Schedule. They take effect straight away: a new Usually
    /// type re-types the events Waypoint wasn't sure about and reads the calendar again, and new travel, Time to leave
    /// or Reminders plan its exams' and appointments' reminders again.
    /// </summary>
    public bool SetCalendarOptions(long id, EventType? usually, int travelMinutes, bool reminders, bool leaveAlerts)
    {
        bool changed;
        bool usuallyChanged;
        using (Connect(out var connection))
        {
            using var transaction = Begin(connection);
            usuallyChanged = ScalarText(connection, "SELECT usually FROM calendars WHERE id = $id", id) != usually?.ToString();
            using var command = connection.CreateCommand();
            command.CommandText = """
                UPDATE calendars SET usually = $usually, travel_minutes = $travel, reminders = $reminders, leave_alerts = $leave
                WHERE id = $id AND removed_at IS NULL
                """;
            command.Parameters.AddWithValue("$usually", (object?)usually?.ToString() ?? DBNull.Value);
            command.Parameters.AddWithValue("$travel", Math.Clamp(travelMinutes, 0, 240));
            command.Parameters.AddWithValue("$reminders", reminders ? 1 : 0);
            command.Parameters.AddWithValue("$leave", leaveAlerts ? 1 : 0);
            command.Parameters.AddWithValue("$id", id);
            changed = command.ExecuteNonQuery() > 0;
            if (changed)
            {
                CalendarOptionsChanged(connection, id, usuallyChanged);
            }

            transaction.Commit();
        }

        if (changed && usuallyChanged)
        {
            AskToReadAgain(id);
        }

        return changed;
    }

    /// <summary>
    /// After a calendar's settings change, here or from the phone: the events take the new Usually type where the guesser
    /// wasn't sure, and the fixed reminders of its exams and appointments are planned again with the new settings.
    /// </summary>
    public void CalendarOptionsChanged(long id)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        CalendarOptionsChanged(connection, id, usuallyChanged: true);
        transaction.Commit();
    }

    private static void CalendarOptionsChanged(SqliteConnection connection, long id, bool usuallyChanged)
    {
        if (usuallyChanged)
        {
            using var retype = connection.CreateCommand();
            retype.CommandText = $"""
                UPDATE calendar_events SET type = COALESCE(
                    (SELECT CASE WHEN c.usually = 'Shift' THEN 'Shift' WHEN c.usually IS NULL THEN NULL ELSE c.usually END FROM calendars c WHERE c.id = calendar_events.calendar_id),
                    '{GuessRules.Packed.Fallback}')
                WHERE calendar_id = $id AND type_source = 'guess' AND COALESCE(confidence, 0) < {GuessRules.Packed.Threshold}
                """;
            retype.Parameters.AddWithValue("$id", id);
            retype.ExecuteNonQuery();
        }

        RunSql(connection, $"""
            DELETE FROM calendar_reminders WHERE event_id IN (
                SELECT id FROM calendar_events WHERE calendar_id = {id} AND nudges = 'planned' AND due_override IS NULL AND type IN ('Exam', 'Appointment'));
            UPDATE calendar_events SET nudges = NULL
            WHERE calendar_id = {id} AND nudges = 'planned' AND due_override IS NULL AND type IN ('Exam', 'Appointment');
            """);
    }

    /// <summary>
    /// Removes a calendar: it and its events go from every page at once, but its rows, done marks and all, stay for
    /// <see cref="CalendarLinks.KeptAfterRemoving"/> so <see cref="RestoreCalendar"/> brings everything back.
    /// </summary>
    public bool RemoveCalendar(long id, DateTime now)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE calendars SET removed_at = $at WHERE id = $id AND removed_at IS NULL";
        command.Parameters.AddWithValue("$at", Moment(now));
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteNonQuery() > 0;
    }

    public bool RestoreCalendar(long id)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE calendars SET removed_at = NULL WHERE id = $id AND removed_at IS NOT NULL";
        command.Parameters.AddWithValue("$id", id);
        return command.ExecuteNonQuery() > 0;
    }

    /// <summary>
    /// Deletes calendars removed more than <see cref="CalendarLinks.KeptAfterRemoving"/> ago, with their events, the
    /// events' reminders and the calendars' corrections. Returns how many calendars went.
    /// </summary>
    public int PurgeRemovedCalendars(DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var ids = new List<long>();
        using (var find = connection.CreateCommand())
        {
            find.CommandText = "SELECT id FROM calendars WHERE removed_at IS NOT NULL AND removed_at < $cutoff";
            find.Parameters.AddWithValue("$cutoff", Moment(now - CalendarLinks.KeptAfterRemoving));
            using var reader = find.ExecuteReader();
            while (reader.Read())
            {
                ids.Add(reader.GetInt64(0));
            }
        }

        if (ids.Count > 0)
        {
            var list = string.Join(',', ids);
            RunSql(connection, $"""
                DELETE FROM calendar_reminders WHERE event_id IN (SELECT id FROM calendar_events WHERE calendar_id IN ({list}));
                DELETE FROM calendar_events WHERE calendar_id IN ({list});
                DELETE FROM calendar_type_rules WHERE calendar_id IN ({list});
                DELETE FROM calendars WHERE id IN ({list});
                """);
        }

        transaction.Commit();
        return ids.Count;
    }

    /// <summary>Keeps how a read of a calendar went. The events themselves are kept by <see cref="ReplaceCalendarEvents(long, IReadOnlyList{TypedOccurrence}, CalendarWindow)"/>.</summary>
    public void SaveCalendarRead(long id, CalendarFetchState state, DateTimeOffset triedAt, int? found = null, IReadOnlyList<string>? notes = null, DateOnly? readOn = null)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            UPDATE calendars SET etag = $etag, last_modified = $modified, body_hash = $hash, checked_at = $checked,
                content_changed_at = $changed, last_error = $error, failures = $failures, next_try_at = $next, tried_at = $tried
                {(found is null ? "" : ", found = $found, notes = $notes")}{(readOn is null ? "" : ", read_on = $readOn")}
            WHERE id = $id
            """;
        command.Parameters.AddWithValue("$etag", (object?)state.ETag ?? DBNull.Value);
        command.Parameters.AddWithValue("$modified", (object?)state.LastModified ?? DBNull.Value);
        command.Parameters.AddWithValue("$hash", (object?)state.BodyHash ?? DBNull.Value);
        command.Parameters.AddWithValue("$checked", (object?)Instant(state.CheckedAt) ?? DBNull.Value);
        command.Parameters.AddWithValue("$changed", (object?)Instant(state.ChangedAt) ?? DBNull.Value);
        command.Parameters.AddWithValue("$error", (object?)state.LastError ?? DBNull.Value);
        command.Parameters.AddWithValue("$failures", state.Failures);
        command.Parameters.AddWithValue("$next", (object?)Instant(state.NextTryAt) ?? DBNull.Value);
        command.Parameters.AddWithValue("$tried", Instant(triedAt)!);
        command.Parameters.AddWithValue("$found", found ?? 0);
        command.Parameters.AddWithValue("$notes", notes is { Count: > 0 } ? string.Join('\n', notes) : DBNull.Value);
        command.Parameters.AddWithValue("$readOn", readOn?.ToString("O", CultureInfo.InvariantCulture) ?? (object)DBNull.Value);
        command.Parameters.AddWithValue("$id", id);
        command.ExecuteNonQuery();
    }

    /// <summary>The corrections in use for a calendar (plan 3.4), applied on every read.</summary>
    public IReadOnlyList<TypeRule> GetTypeRules(long calendarId)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT scope, key, type, hidden FROM calendar_type_rules WHERE calendar_id = $id AND removed_at IS NULL ORDER BY id";
        command.Parameters.AddWithValue("$id", calendarId);
        var rules = new List<TypeRule>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            if (!Enum.TryParse<TypeRuleScope>(reader.GetString(0), ignoreCase: true, out var scope))
            {
                continue;
            }

            EventType? type = !reader.IsDBNull(2) && Enum.TryParse<EventType>(reader.GetString(2), out var parsed) ? parsed : null;
            rules.Add(new TypeRule(scope, reader.GetString(1), type, reader.GetInt64(3) != 0));
        }

        return rules;
    }

    /// <summary>
    /// Saves a correction for a calendar, replacing any for the same series or title stem. The "What is this?" menu
    /// and Check these use it in the corrections follow-up; a read applies it straight away.
    /// </summary>
    public void SaveTypeRule(long calendarId, TypeRule rule, DateTime now)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO calendar_type_rules (calendar_id, scope, key, type, hidden, created_at) VALUES ($calendar, $scope, $key, $type, $hidden, $at)
            ON CONFLICT (calendar_id, scope, key) DO UPDATE SET type = excluded.type, hidden = excluded.hidden, removed_at = NULL
            """;
        command.Parameters.AddWithValue("$calendar", calendarId);
        command.Parameters.AddWithValue("$scope", rule.Scope.ToString().ToLowerInvariant());
        command.Parameters.AddWithValue("$key", rule.Key);
        command.Parameters.AddWithValue("$type", (object?)rule.Type?.ToString() ?? DBNull.Value);
        command.Parameters.AddWithValue("$hidden", rule.Hidden ? 1 : 0);
        command.Parameters.AddWithValue("$at", Moment(now));
        command.ExecuteNonQuery();
    }

    private static StoredCalendar ReadCalendar(SqliteDataReader reader)
    {
        string? Text(int index) => reader.IsDBNull(index) ? null : reader.GetString(index);
        DateTimeOffset? At(int index) => Text(index) is { } text ? DateTimeOffset.Parse(text, CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind) : null;
        var state = new CalendarFetchState(Text(12), Text(13), Text(14), At(15), At(16), Text(17), reader.GetInt32(18), At(19));
        return new StoredCalendar(
            reader.GetInt64(0),
            reader.GetString(1),
            reader.GetString(2),
            Text(3) is { } usually && Enum.TryParse<EventType>(usually, out var type) ? type : null,
            reader.GetInt32(4),
            reader.GetInt64(5) != 0,
            reader.GetInt64(6) != 0,
            reader.GetInt32(7),
            reader.GetInt64(8) != 0,
            reader.GetInt64(9) != 0,
            DateTime.Parse(reader.GetString(10), CultureInfo.InvariantCulture),
            Text(11) is { } removed ? DateTime.Parse(removed, CultureInfo.InvariantCulture) : null,
            state,
            At(20),
            reader.GetInt32(21),
            Text(22) is { Length: > 0 } notes ? notes.Split('\n') : [],
            Text(23) is { } readOn ? DateOnly.Parse(readOn, CultureInfo.InvariantCulture) : null);
    }

    private static long InsertCalendar(SqliteConnection connection, string name, string link, string host, EventType? usually, string addedAt, int position, bool fromSetupFile)
    {
        using var insert = connection.CreateCommand();
        insert.CommandText = """
            INSERT INTO calendars (name, host, url, usually, position, from_setup_file, added_at)
            VALUES ($name, $host, $url, $usually, $position, $setup, $added) RETURNING id
            """;
        insert.Parameters.AddWithValue("$name", name);
        insert.Parameters.AddWithValue("$host", host);
        insert.Parameters.AddWithValue("$url", link);
        insert.Parameters.AddWithValue("$usually", (object?)usually?.ToString() ?? DBNull.Value);
        insert.Parameters.AddWithValue("$position", position);
        insert.Parameters.AddWithValue("$setup", fromSetupFile ? 1 : 0);
        insert.Parameters.AddWithValue("$added", addedAt);
        return (long)insert.ExecuteScalar()!;
    }

    private static int NextCalendarPosition(SqliteConnection connection) =>
        (int)ScalarLong(connection, "SELECT COALESCE(MAX(position), -1) + 1 FROM calendars");

    private static bool ColumnExists(SqliteConnection connection, string table, string column) =>
        ScalarLong(connection, $"SELECT COUNT(*) FROM pragma_table_info('{table}') WHERE name = $v", column) > 0;

    private static long ScalarLong(SqliteConnection connection, string sql, object? value = null)
    {
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        if (value is not null)
        {
            command.Parameters.AddWithValue("$v", value);
        }

        return command.ExecuteScalar() is long count ? count : 0;
    }

    /// <summary>Local wall time, as moments are kept and synced.</summary>
    private static string Moment(DateTime at) => at.ToString("yyyy-MM-ddTHH:mm:ss", CultureInfo.InvariantCulture);

    private static string? Instant(DateTimeOffset? at) => at?.UtcDateTime.ToString("yyyy-MM-ddTHH:mm:ss.fffZ", CultureInfo.InvariantCulture);
}
