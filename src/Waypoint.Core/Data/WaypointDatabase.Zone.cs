using System.Globalization;
using Microsoft.Data.Sqlite;

namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    /// <summary>
    /// A calendar's timed event is a moment, kept with the clock of the zone it was read in, and its reminders are times
    /// on that clock. After the PC moves to another zone both are moved to this zone's clock here, without waiting for
    /// the calendar to be read again: a reminder stays as long before the event as it was. The one the evening before
    /// stays at 7 PM. Returns how many events moved.
    /// </summary>
    public int MoveCalendarTimesToThisZone(DateTimeOffset now)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        var events = new List<(long Id, DateTimeOffset Then, DateTimeOffset Here, string?[] Values)>();
        using (var read = connection.CreateCommand())
        {
            read.CommandText = """
                SELECT id, due_date, due_at, ends_at, end_date, due_override, due_override_at FROM calendar_events
                WHERE due_at IS NOT NULL OR due_override_at IS NOT NULL
                """;
            using var reader = read.ExecuteReader();
            while (reader.Read())
            {
                var values = Enumerable.Range(1, 6).Select(i => reader.IsDBNull(i) ? null : reader.GetString(i)).ToArray();
                // The time in use: the one the user moved it to, or the calendar's.
                if ((values[4] is null ? values[1] : values[5]) is { } stored && Moment(stored) is { } then
                    && TimeZoneInfo.ConvertTime(then, TimeZoneInfo.Local) is var here && here.Offset != then.Offset)
                {
                    events.Add((reader.GetInt64(0), then, here, values));
                }
            }
        }

        foreach (var (id, then, here, values) in events)
        {
            var delta = here.DateTime - then.DateTime;
            var days = DateOnly.FromDateTime(here.DateTime).DayNumber - DateOnly.FromDateTime(then.DateTime).DayNumber;
            using (var update = connection.CreateCommand())
            {
                update.CommandText = """
                    UPDATE calendar_events SET due_date = $dueDate, due_at = $dueAt, ends_at = $endsAt, end_date = $endDate,
                        due_override = $override, due_override_at = $overrideAt
                    WHERE id = $id
                    """;
                string? Time(string? text) => text is not null && Moment(text) is { } at ? TimeZoneInfo.ConvertTime(at, TimeZoneInfo.Local).ToString("O", CultureInfo.InvariantCulture) : text;
                string? Day(string? text) => text is null ? null : DateOnly.Parse(text, CultureInfo.InvariantCulture).AddDays(days).ToString("O", CultureInfo.InvariantCulture);
                var written = new (string Name, string? Value)[]
                {
                    // All day in the calendar and given a time by the user: the calendar's day is just a day.
                    ("$dueDate", values[1] is null ? values[0] : Day(values[0])),
                    ("$dueAt", Time(values[1])),
                    ("$endsAt", Time(values[2])),
                    ("$endDate", values[1] is null ? values[3] : Day(values[3])),
                    ("$override", Day(values[4])),
                    ("$overrideAt", Time(values[5])),
                };
                foreach (var (name, value) in written)
                {
                    update.Parameters.AddWithValue(name, (object?)value ?? DBNull.Value);
                }

                update.Parameters.AddWithValue("$id", id);
                update.ExecuteNonQuery();
            }

            MoveReminderClock(connection, id, then, delta, days, now);
        }

        transaction.Commit();
        return events.Count;
    }

    private static void MoveReminderClock(SqliteConnection connection, long eventId, DateTimeOffset then, TimeSpan delta, int days, DateTimeOffset now)
    {
        var reminders = new List<(long Id, DateTime At, bool FollowUp)>();
        using (var read = connection.CreateCommand())
        {
            read.CommandText = "SELECT id, remind_at, follow_up FROM calendar_reminders WHERE event_id = $event";
            read.Parameters.AddWithValue("$event", eventId);
            using var reader = read.ExecuteReader();
            while (reader.Read())
            {
                reminders.Add((reader.GetInt64(0), DateTime.Parse(reader.GetString(1), CultureInfo.InvariantCulture), reader.GetInt64(2) != 0));
            }
        }

        foreach (var (id, at, followUp) in reminders)
        {
            var eveningBefore = !followUp && at.TimeOfDay == new TimeSpan(19, 0, 0) && at.Date == then.Date.AddDays(-1);
            var moved = eveningBefore ? at.AddDays(days) : at + delta;
            // One whose time had already come isn't put back ahead of now, or it would be said twice.
            if (moved == at || (moved > at && new DateTimeOffset(DateTime.SpecifyKind(at, DateTimeKind.Unspecified), then.Offset) <= now))
            {
                continue;
            }

            using var update = connection.CreateCommand();
            update.CommandText = "UPDATE calendar_reminders SET remind_at = $at WHERE id = $id";
            update.Parameters.AddWithValue("$at", FormatReminder(moved));
            update.Parameters.AddWithValue("$id", id);
            update.ExecuteNonQuery();
        }
    }

    private static DateTimeOffset? Moment(string text) =>
        DateTimeOffset.TryParse(text, CultureInfo.InvariantCulture, DateTimeStyles.None, out var at) ? at : null;
}
