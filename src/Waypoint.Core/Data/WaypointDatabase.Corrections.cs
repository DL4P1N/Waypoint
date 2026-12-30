using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Calendar;

namespace Waypoint.Core.Data;

/// <summary>
/// A correction just made with "What is this?" or Check these, for its undo bar. <see cref="LikeIt"/> is how many other
/// series in the same calendar share the title stem, for "Also for N like it". <see cref="Before"/> is the rule as it
/// was, or null when there was none, so Undo puts it back.
/// </summary>
public sealed record TypeCorrection(
    long CalendarId,
    TypeRuleScope Scope,
    string Key,
    string Title,
    EventType? Type,
    bool Hidden,
    int LikeIt,
    TypeRuleState? Before);

/// <summary>A rule's own values, to put back on Undo.</summary>
public sealed record TypeRuleState(EventType? Type, bool Hidden, string? RemovedAt, int? RemindBefore = null);

/// <summary>A series Waypoint wasn't sure about, for Check these. <see cref="EventId"/> is one of its occurrences.</summary>
public sealed record UnsureSeries(long EventId, long CalendarId, string CalendarName, string EventUid, string Title, EventType Guess, EventType Type);

/// <summary>A hidden series or title, for the Hidden list.</summary>
public sealed record HiddenSeries(long RuleId, long CalendarId, string CalendarName, TypeRuleScope Scope, string Key, string Title);

/// <summary>
/// Corrections to calendar event types (docs/design/general-calendar-plan.md 3.4): "What is this?", Hide this series, Also for
/// N like it, Check these and Hidden. A correction is a rule in calendar_type_rules, which syncs, and it is applied to
/// the stored events straight away as well as on every read. Only the type, where it came from and hidden change: the
/// guess and its confidence stay, so taking a rule away gives the guessed type back.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>
    /// Says what a calendar event is (<paramref name="type"/>), or hides its series (<paramref name="hide"/>), for every
    /// occurrence of its series. Null when the event isn't a calendar event any more.
    /// </summary>
    public TypeCorrection? CorrectSeries(long eventId, EventType? type, bool hide, DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        using var find = connection.CreateCommand();
        find.CommandText = "SELECT calendar_id, event_uid, title FROM calendar_events WHERE id = $id AND calendar_id IS NOT NULL";
        find.Parameters.AddWithValue("$id", eventId);
        long calendarId;
        string eventUid, title;
        using (var reader = find.ExecuteReader())
        {
            if (!reader.Read())
            {
                return null;
            }

            (calendarId, eventUid, title) = (reader.GetInt64(0), reader.GetString(1), reader.GetString(2));
        }

        var before = SaveRule(connection, calendarId, TypeRuleScope.Series, eventUid, type, hide, title, now);
        ApplyTypeRules(connection, calendarId);
        var stem = EventGuesser.Packed.TitleStem(title);
        var likeIt = SeriesOfCalendar(connection, calendarId).Where(series => !Follows(connection, calendarId, series.Uid, eventUid) && EventGuesser.Packed.TitleStem(series.Title) == stem).Select(series => series.Uid).Distinct().Count();
        transaction.Commit();
        return new TypeCorrection(calendarId, TypeRuleScope.Series, eventUid, title, type, hide, likeIt, before);
    }

    /// <summary>
    /// "Also for N like it": the same pick for every series in the calendar with the same title stem, now and later,
    /// as a title rule. Returns the correction for its own Undo, with <see cref="TypeCorrection.LikeIt"/> the count.
    /// </summary>
    public TypeCorrection CorrectLikeIt(TypeCorrection series, DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var stem = EventGuesser.Packed.TitleStem(series.Title);
        var before = SaveRule(connection, series.CalendarId, TypeRuleScope.Title, stem, series.Type, series.Hidden, series.Title, now);
        ApplyTypeRules(connection, series.CalendarId);
        transaction.Commit();
        return series with { Scope = TypeRuleScope.Title, Key = stem, Before = before };
    }

    /// <summary>Undo: the rule goes back to what it was, or away when there was none, and the events follow.</summary>
    public void UndoCorrection(TypeCorrection correction, DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        using (var command = connection.CreateCommand())
        {
            command.CommandText = """
                UPDATE calendar_type_rules SET type = $type, hidden = $hidden, removed_at = $removed, remind_before = $remind
                WHERE calendar_id = $calendar AND scope = $scope AND key = $key
                """;
            command.Parameters.AddWithValue("$type", (object?)correction.Before?.Type?.ToString() ?? DBNull.Value);
            command.Parameters.AddWithValue("$hidden", correction.Before?.Hidden == true ? 1 : 0);
            command.Parameters.AddWithValue("$remind", (object?)correction.Before?.RemindBefore ?? DBNull.Value);
            command.Parameters.AddWithValue("$removed", correction.Before is { } before ? (object?)before.RemovedAt ?? DBNull.Value : Moment(now));
            command.Parameters.AddWithValue("$calendar", correction.CalendarId);
            command.Parameters.AddWithValue("$scope", ScopeText(correction.Scope));
            command.Parameters.AddWithValue("$key", correction.Key);
            command.ExecuteNonQuery();
        }

        ApplyTypeRules(connection, correction.CalendarId);
        ReplanSeries(connection, correction.CalendarId, null);
        transaction.Commit();
        AskToReadAgain(correction.CalendarId);
    }

    /// <summary>
    /// "Remind me before" on a calendar row (plan 2.7): one reminder that many minutes before every occurrence of its
    /// series, or the evening before (<see cref="CorrectionWords.EveningBefore"/>), in place of the type's own; null
    /// takes it away. The rule's type and hiding stay. Null when the event isn't a calendar event any more.
    /// </summary>
    public TypeCorrection? SetRemindBefore(long eventId, int? minutes, DateTime now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        using var find = connection.CreateCommand();
        find.CommandText = "SELECT calendar_id, event_uid, title FROM calendar_events WHERE id = $id AND calendar_id IS NOT NULL";
        find.Parameters.AddWithValue("$id", eventId);
        long calendarId;
        string eventUid, title;
        using (var reader = find.ExecuteReader())
        {
            if (!reader.Read())
            {
                return null;
            }

            (calendarId, eventUid, title) = (reader.GetInt64(0), reader.GetString(1), reader.GetString(2));
        }

        var before = ReadRule(connection, calendarId, TypeRuleScope.Series, eventUid);

        // A part split off a series keeps the type it had from there when it gets a rule of its own.
        var inUse = RuleInUse(connection, calendarId, eventUid)?.Rule;
        using (var command = connection.CreateCommand())
        {
            command.CommandText = """
                INSERT INTO calendar_type_rules (calendar_id, scope, key, type, hidden, remind_before, title, created_at) VALUES ($calendar, 'series', $key, $type, $hidden, $remind, $title, $at)
                ON CONFLICT (calendar_id, scope, key) DO UPDATE SET remind_before = excluded.remind_before, title = excluded.title,
                    type = CASE WHEN removed_at IS NULL THEN type ELSE excluded.type END, hidden = CASE WHEN removed_at IS NULL THEN hidden ELSE excluded.hidden END, removed_at = NULL
                """;
            command.Parameters.AddWithValue("$type", (object?)inUse?.Type?.ToString() ?? DBNull.Value);
            command.Parameters.AddWithValue("$hidden", inUse?.Hidden == true ? 1 : 0);
            command.Parameters.AddWithValue("$calendar", calendarId);
            command.Parameters.AddWithValue("$key", eventUid);
            command.Parameters.AddWithValue("$remind", (object?)minutes ?? DBNull.Value);
            command.Parameters.AddWithValue("$title", title);
            command.Parameters.AddWithValue("$at", Moment(now));
            command.ExecuteNonQuery();
        }

        ReplanSeries(connection, calendarId, eventUid);
        transaction.Commit();
        return new TypeCorrection(calendarId, TypeRuleScope.Series, eventUid, title, null, false, 0, before);
    }

    /// <summary>The series' "Remind me before" in minutes, or null when it has none.</summary>
    public int? GetRemindBefore(long eventId)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT calendar_id, event_uid FROM calendar_events WHERE id = $id AND calendar_id IS NOT NULL";
        command.Parameters.AddWithValue("$id", eventId);
        using var reader = command.ExecuteReader();
        return reader.Read() ? RuleInUse(connection, reader.GetInt64(0), reader.GetString(1))?.Rule.RemindBefore : null;
    }

    /// <summary>The series rule that counts for an event with this UID, and its key (<see cref="SeriesRules"/>). Null when there's none.</summary>
    private static (string Key, TypeRuleState Rule)? RuleInUse(SqliteConnection connection, long calendarId, string eventUid)
    {
        TypeRuleState? Live(string key) => ReadRule(connection, calendarId, TypeRuleScope.Series, key) is { RemovedAt: null } rule ? rule : null;
        var key = SeriesRules.KeyFor(eventUid, uid => Live(uid) is not null);
        return Live(key) is { } found ? (key, found) : null;
    }

    /// <summary>True when a rule for the series <paramref name="key"/> counts for the series <paramref name="uid"/>: it's the same one, or a part split off it with no rule of its own.</summary>
    private static bool Follows(SqliteConnection connection, long calendarId, string uid, string key) =>
        uid == key || (SeriesRules.BaseOf(uid) == key && ReadRule(connection, calendarId, TypeRuleScope.Series, uid) is null or { RemovedAt: not null });

    /// <summary>
    /// Planned reminders of a series and the parts split off it that follow its rule (or of every series in a calendar)
    /// go, so they're planned again with the rules as they are now.
    /// </summary>
    private static void ReplanSeries(SqliteConnection connection, long calendarId, string? eventUid)
    {
        if (eventUid is not null)
        {
            foreach (var (uid, _) in SeriesOfCalendar(connection, calendarId).Where(series => series.Uid != eventUid && Follows(connection, calendarId, series.Uid, eventUid)))
            {
                ReplanOne(connection, calendarId, uid);
            }
        }

        ReplanOne(connection, calendarId, eventUid);
    }

    private static void ReplanOne(SqliteConnection connection, long calendarId, string? eventUid)
    {
        var which = $"calendar_id = $calendar {(eventUid is null ? "" : "AND event_uid = $uid")} AND nudges = 'planned' AND due_override IS NULL";
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            DELETE FROM calendar_reminders WHERE event_id IN (SELECT id FROM calendar_events WHERE {which});
            UPDATE calendar_events SET nudges = NULL WHERE {which};
            """;
        command.Parameters.AddWithValue("$calendar", calendarId);
        command.Parameters.AddWithValue("$uid", (object?)eventUid ?? DBNull.Value);
        command.ExecuteNonQuery();
    }

    private static TypeRuleState? ReadRule(SqliteConnection connection, long calendarId, TypeRuleScope scope, string key)
    {
        using var read = connection.CreateCommand();
        read.CommandText = "SELECT type, hidden, removed_at, remind_before FROM calendar_type_rules WHERE calendar_id = $calendar AND scope = $scope AND key = $key";
        read.Parameters.AddWithValue("$calendar", calendarId);
        read.Parameters.AddWithValue("$scope", ScopeText(scope));
        read.Parameters.AddWithValue("$key", key);
        using var reader = read.ExecuteReader();
        return reader.Read()
            ? new TypeRuleState(
                !reader.IsDBNull(0) && Enum.TryParse<EventType>(reader.GetString(0), out var old) ? old : null,
                reader.GetInt64(1) != 0,
                reader.IsDBNull(2) ? null : reader.GetString(2),
                reader.IsDBNull(3) ? null : reader.GetInt32(3))
            : null;
    }

    /// <summary>
    /// Check these (plan 3.4): series the guesser wasn't sure about, one line each, from calendars in use, that still have
    /// an occurrence today or later.
    /// </summary>
    public IReadOnlyList<UnsureSeries> GetUnsureSeries(DateOnly today)
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = $"""
            SELECT MIN(e.id), e.calendar_id, c.name, e.event_uid, e.title, e.guess, e.type
            FROM calendar_events e JOIN calendars c ON c.id = e.calendar_id AND c.removed_at IS NULL
            WHERE e.type_source = 'guess' AND COALESCE(e.confidence, 0) < {GuessRules.Packed.Threshold} AND e.hidden = 0 AND e.canceled = 0
              AND {EventLastDayOfE} >= $today
            GROUP BY e.calendar_id, e.event_uid
            ORDER BY c.position, c.id, MIN({EventDueDate.Replace("due_", "e.due_", StringComparison.Ordinal)}), e.title
            """;
        command.Parameters.AddWithValue("$today", today.ToString("O", CultureInfo.InvariantCulture));
        var series = new List<UnsureSeries>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            var guess = !reader.IsDBNull(5) && Enum.TryParse<EventType>(reader.GetString(5), out var parsed) ? parsed : EventType.Event;
            var type = Enum.TryParse<EventType>(reader.GetString(6), out var used) ? used : EventType.Event;
            series.Add(new UnsureSeries(reader.GetInt64(0), reader.GetInt64(1), reader.GetString(2), reader.GetString(3), reader.GetString(4), guess, type));
        }

        return series;
    }

    /// <summary>The Hidden list: every live hiding rule of a calendar in use, with the title the user saw.</summary>
    public IReadOnlyList<HiddenSeries> GetHiddenSeries()
    {
        using var lease = Connect(out var connection);
        var rules = new List<(long Id, long Calendar, string Name, TypeRuleScope Scope, string Key, string? Title)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = """
                SELECT r.id, r.calendar_id, c.name, r.scope, r.key, r.title
                FROM calendar_type_rules r JOIN calendars c ON c.id = r.calendar_id AND c.removed_at IS NULL
                WHERE r.hidden <> 0 AND r.removed_at IS NULL
                ORDER BY c.position, c.id, r.id
                """;
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (Enum.TryParse<TypeRuleScope>(reader.GetString(3), ignoreCase: true, out var scope))
                {
                    rules.Add((reader.GetInt64(0), reader.GetInt64(1), reader.GetString(2), scope, reader.GetString(4), reader.IsDBNull(5) ? null : reader.GetString(5)));
                }
            }
        }

        return rules.Select(rule => new HiddenSeries(rule.Id, rule.Calendar, rule.Name, rule.Scope, rule.Key,
            rule.Title ?? SeriesOfCalendar(connection, rule.Calendar).FirstOrDefault(series => rule.Scope == TypeRuleScope.Series
                ? series.Uid == rule.Key
                : EventGuesser.Packed.TitleStem(series.Title) == rule.Key).Title ?? rule.Key)).ToList();
    }

    /// <summary>
    /// Show again: the rule stops hiding, and goes when it did nothing else. The events show straight away, and the
    /// calendar is read again so their types are worked out afresh. Returns the title, or null when there's no such rule.
    /// </summary>
    public string? ShowSeriesAgain(long ruleId, DateTime now)
    {
        var hidden = GetHiddenSeries().FirstOrDefault(series => series.RuleId == ruleId);
        if (hidden is null)
        {
            return null;
        }

        using (Connect(out var connection))
        {
            using var transaction = Begin(connection);

            // A part split off a hidden series keeps a rule that says nothing, or the series' own would hide it again.
            var split = hidden.Scope == TypeRuleScope.Series && SeriesRules.BaseOf(hidden.Key) is { } whole && RuleInUse(connection, hidden.CalendarId, whole) is not null;
            using (var command = connection.CreateCommand())
            {
                command.CommandText = """
                    UPDATE calendar_type_rules SET hidden = 0,
                        removed_at = CASE WHEN type IS NULL AND remind_before IS NULL AND $split = 0 THEN $now ELSE removed_at END
                    WHERE id = $id
                    """;
                command.Parameters.AddWithValue("$split", split ? 1 : 0);
                command.Parameters.AddWithValue("$now", Moment(now));
                command.Parameters.AddWithValue("$id", ruleId);
                command.ExecuteNonQuery();
            }

            ApplyTypeRules(connection, hidden.CalendarId);
            transaction.Commit();
        }

        AskToReadAgain(hidden.CalendarId);
        return hidden.Title;
    }

    /// <summary>
    /// Applies a calendar's live rules to its stored events: after rules arrive from the phone, and after any change
    /// here. A series rule wins over a title rule; without either, the type is the guess when it was sure enough, else
    /// the calendar's Usually type, else Event, and a guessed shift is never used (CalendarTyping). Returns how many events
    /// changed.
    /// </summary>
    public int ApplyTypeRules(long calendarId)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var changed = ApplyTypeRules(connection, calendarId);
        transaction.Commit();
        return changed;
    }

    /// <summary>
    /// Makes the next read of a calendar take the whole calendar again, as the first read of a day does, and makes it due
    /// now. Used when its rules or its Usually type change, so every type is worked out afresh.
    /// </summary>
    public void AskToReadAgain(long calendarId)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "UPDATE calendars SET read_on = NULL, next_try_at = NULL WHERE id = $id";
        command.Parameters.AddWithValue("$id", calendarId);
        command.ExecuteNonQuery();
    }

    private static int ApplyTypeRules(SqliteConnection connection, long calendarId)
    {
        var rules = new List<(TypeRuleScope Scope, string Key, EventType? Type, bool Hidden)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT scope, key, type, hidden FROM calendar_type_rules WHERE calendar_id = $id AND removed_at IS NULL";
            command.Parameters.AddWithValue("$id", calendarId);
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                if (Enum.TryParse<TypeRuleScope>(reader.GetString(0), ignoreCase: true, out var scope))
                {
                    rules.Add((scope, reader.GetString(1), !reader.IsDBNull(2) && Enum.TryParse<EventType>(reader.GetString(2), out var type) ? type : null, reader.GetInt64(3) != 0));
                }
            }
        }

        var usually = ScalarText(connection, "SELECT usually FROM calendars WHERE id = $id", calendarId) is { } text && Enum.TryParse<EventType>(text, out var calendarType) ? calendarType : (EventType?)null;
        var rows = new List<(long Id, string Uid, string Title, string Type, string? Guess, int Confidence, string Source, bool Hidden)>();
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "SELECT id, event_uid, title, type, guess, COALESCE(confidence, 0), type_source, hidden FROM calendar_events WHERE calendar_id = $id";
            command.Parameters.AddWithValue("$id", calendarId);
            using var reader = command.ExecuteReader();
            while (reader.Read())
            {
                rows.Add((reader.GetInt64(0), reader.GetString(1), reader.GetString(2), reader.GetString(3), reader.IsDBNull(4) ? null : reader.GetString(4),
                    reader.GetInt32(5), reader.GetString(6), reader.GetInt64(7) != 0));
            }
        }

        var guesser = EventGuesser.Packed;
        var ruled = rules.Where(rule => rule.Scope == TypeRuleScope.Series).Select(rule => rule.Key).ToHashSet(StringComparer.Ordinal);
        var changed = 0;
        foreach (var row in rows)
        {
            // Rows from the old single feed keep the type they were given until their next read.
            if (row.Source == "old")
            {
                continue;
            }

            var stem = guesser.TitleStem(row.Title);
            var key = SeriesRules.KeyFor(row.Uid, ruled.Contains);
            var series = rules.FirstOrDefault(rule => rule.Scope == TypeRuleScope.Series && rule.Key == key && rule.Type is not null);
            var title = rules.FirstOrDefault(rule => rule.Scope == TypeRuleScope.Title && rule.Key == stem && rule.Type is not null);
            var hidden = rules.Any(rule => rule.Hidden && (rule.Scope == TypeRuleScope.Series ? rule.Key == key : rule.Key == stem));
            string type, source;
            if (series.Type is { } seriesType)
            {
                (type, source) = (seriesType.ToString(), "user");
            }
            else if (title.Type is { } titleType)
            {
                (type, source) = (titleType.ToString(), "title");
            }
            else if (row.Source is "user" or "title")
            {
                var guess = Enum.TryParse<EventType>(row.Guess, out var parsed) ? parsed : guesser.Rules.Fallback;
                var used = row.Confidence >= guesser.Rules.Threshold ? guess : usually ?? guesser.Rules.Fallback;
                if (used == EventType.Shift && usually != EventType.Shift)
                {
                    used = usually is { } other && other != EventType.Shift ? other : guesser.Rules.Fallback;
                }

                (type, source) = (used.ToString(), "guess");
            }
            else
            {
                (type, source) = (row.Type, row.Source);
            }

            if (type == row.Type && source == row.Source && hidden == row.Hidden)
            {
                continue;
            }

            using var update = connection.CreateCommand();
            update.CommandText = $"""
                UPDATE calendar_events SET type = $type, type_source = $source, hidden = $hidden,
                    nudges = CASE WHEN type <> $type AND nudges = 'planned' AND due_override IS NULL THEN NULL ELSE nudges END
                WHERE id = $id;
                DELETE FROM calendar_reminders WHERE event_id = $id AND $otherwise = 1 AND (SELECT nudges FROM calendar_events WHERE id = $id) IS NULL;
                """;
            update.Parameters.AddWithValue("$type", type);
            update.Parameters.AddWithValue("$source", source);
            update.Parameters.AddWithValue("$hidden", hidden ? 1 : 0);
            update.Parameters.AddWithValue("$id", row.Id);
            // Who gave it the same type changes nothing its reminders were made for.
            update.Parameters.AddWithValue("$otherwise", type != row.Type || hidden != row.Hidden ? 1 : 0);
            update.ExecuteNonQuery();
            changed++;
        }

        return changed;
    }

    /// <summary>Saves or replaces one rule, and returns what it was before (null when there was none).</summary>
    private static TypeRuleState? SaveRule(SqliteConnection connection, long calendarId, TypeRuleScope scope, string key, EventType? type, bool hidden, string title, DateTime now)
    {
        var before = ReadRule(connection, calendarId, scope, key);

        // Hiding keeps a type picked before; picking a type keeps the series hidden only if it was. A part split off a
        // series starts from that one's rule.
        var inUse = scope == TypeRuleScope.Series ? RuleInUse(connection, calendarId, key)?.Rule : before is { RemovedAt: null } ? before : null;
        var keepType = hidden ? inUse?.Type : null;
        var keepHidden = !hidden && inUse is { Hidden: true };
        using var command = connection.CreateCommand();
        command.CommandText = """
            INSERT INTO calendar_type_rules (calendar_id, scope, key, type, hidden, remind_before, title, created_at) VALUES ($calendar, $scope, $key, $type, $hidden, $remind, $title, $at)
            ON CONFLICT (calendar_id, scope, key) DO UPDATE SET type = excluded.type, hidden = excluded.hidden, title = excluded.title,
                remind_before = CASE WHEN removed_at IS NULL THEN remind_before ELSE excluded.remind_before END, removed_at = NULL
            """;
        command.Parameters.AddWithValue("$calendar", calendarId);
        command.Parameters.AddWithValue("$scope", ScopeText(scope));
        command.Parameters.AddWithValue("$key", key);
        command.Parameters.AddWithValue("$type", (object?)(type ?? keepType)?.ToString() ?? DBNull.Value);
        command.Parameters.AddWithValue("$hidden", hidden || keepHidden ? 1 : 0);
        command.Parameters.AddWithValue("$remind", (object?)inUse?.RemindBefore ?? DBNull.Value);
        command.Parameters.AddWithValue("$title", title);
        command.Parameters.AddWithValue("$at", Moment(now));
        command.ExecuteNonQuery();
        return before;
    }

    /// <summary>Each series of a calendar once, with its latest title.</summary>
    private static List<(string Uid, string Title)> SeriesOfCalendar(SqliteConnection connection, long calendarId)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT event_uid, title FROM calendar_events WHERE calendar_id = $id AND id IN (SELECT MAX(id) FROM calendar_events WHERE calendar_id = $id GROUP BY event_uid)";
        command.Parameters.AddWithValue("$id", calendarId);
        var series = new List<(string, string)>();
        using var reader = command.ExecuteReader();
        while (reader.Read())
        {
            series.Add((reader.GetString(0), reader.GetString(1)));
        }

        return series;
    }

    /// <summary>
    /// The calendars a sync merge touched, from its written "table/uid" keys: calendars themselves and the calendars
    /// of corrections, so their events can follow.
    /// </summary>
    public IReadOnlyList<long> CalendarsTouchedBySync(IEnumerable<string> written)
    {
        using var lease = Connect(out var connection);
        var ids = new HashSet<long>();
        foreach (var key in written)
        {
            var slash = key.IndexOf('/', StringComparison.Ordinal);
            if (slash < 0)
            {
                continue;
            }

            var (table, uid) = (key[..slash], key[(slash + 1)..]);
            var sql = table switch
            {
                "calendars" => "SELECT id FROM calendars WHERE uid = $v",
                "calendar_type_rules" => "SELECT calendar_id FROM calendar_type_rules WHERE uid = $v",
                _ => null,
            };
            if (sql is not null && ScalarLong(connection, sql, uid) is var id and > 0)
            {
                ids.Add(id);
            }
        }

        return [.. ids];
    }

    /// <summary>
    /// After a sync merge brings corrections: the reminders already planned for those series go, so a "Remind me before"
    /// changed or taken away on the phone is planned again here, whatever the series' type, as it is when it's changed
    /// on this PC. It's only ever set on a series, so other rules are left to <see cref="ApplyTypeRules(long)"/>.
    /// </summary>
    public void ReplanSyncedRules(IEnumerable<string> written)
    {
        const string Rules = "calendar_type_rules/";
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        foreach (var uid in written.Where(key => key.StartsWith(Rules, StringComparison.Ordinal)).Select(key => key[Rules.Length..]))
        {
            const string Rule = "FROM calendar_type_rules WHERE uid = $id AND scope = 'series'";
            if (ScalarText(connection, $"SELECT key {Rule}", uid) is { } series)
            {
                ReplanSeries(connection, ScalarLong(connection, "SELECT calendar_id FROM calendar_type_rules WHERE uid = $v", uid), series);
            }
        }

        transaction.Commit();
    }

    private static string ScopeText(TypeRuleScope scope) => scope.ToString().ToLowerInvariant();
}
