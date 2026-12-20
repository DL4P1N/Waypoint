using System.Text.Json.Nodes;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>A clock that says what a test tells it.</summary>
internal sealed class FixedTime(DateTimeOffset now) : TimeProvider
{
    public DateTimeOffset Now { get; set; } = now;

    public static FixedTime AtMs(long ms) => new(DateTimeOffset.FromUnixTimeMilliseconds(ms));

    public override DateTimeOffset GetUtcNow() => Now;
}

/// <summary>Whether someone is at the PC, as a test sets it, and the cards it shows.</summary>
internal sealed class FakePresence : IPresence
{
    public long IdleSeconds { get; set; }
    public bool Locked { get; set; }
    public List<RingReminder> Showing { get; } = [];
    public List<RingReminder> Answered { get; } = [];
    public List<RingRequest> Shown { get; } = [];

    public PresenceReading Read() => new(IdleSeconds, Locked, Showing.ToList());

    public void Show(IReadOnlyList<RingRequest> reminders)
    {
        Shown.AddRange(reminders);
        foreach (var reminder in reminders)
        {
            var shown = new RingReminder(reminder.Item, reminder.At);
            if (!Showing.Contains(shown))
            {
                Showing.Add(shown);
            }
        }
    }

    public ReminderState StateOf(RingReminder reminder) =>
        Answered.Contains(reminder) ? ReminderState.Answered : Showing.Contains(reminder) ? ReminderState.Showing : ReminderState.NotShowing;
}

/// <summary>
/// A listener's feed and cursors held in memory, as the session vectors give them: records with their seq and via.
/// Merging counts what was staged and moves the cursor; the merge rules themselves are T1's and have their own vectors.
/// </summary>
internal sealed class MemoryFeedStore(string device, string epoch) : ISyncStore
{
    private readonly object _gate = new();
    private readonly Dictionary<string, List<SyncRecord>> _staged = [];

    public string Device { get; } = device;
    public string Epoch { get; } = epoch;
    public List<(long Seq, string? Via, SyncRecord Record)> Feed { get; } = [];
    public Dictionary<string, SyncCursor> Cursors { get; } = [];
    public List<SyncRecord> Merged { get; } = [];

    /// <summary>Runs after each page is staged, for something that happens between that and the merge.</summary>
    public Action? Staged { get; set; }

    public SyncPage ReadFeed(string peer, SyncCursor since, int maxRecords, int maxBytes)
    {
        lock (_gate)
        {
            var reset = since.Epoch != Epoch;
            var from = reset ? 0 : since.Seq;
            var through = from;
            var sent = new List<SyncRecord>();
            foreach (var (seq, via, record) in Feed.Where(entry => entry.Seq > from).OrderBy(entry => entry.Seq))
            {
                if (sent.Count == maxRecords)
                {
                    return new SyncPage(sent, through, More: true, reset);
                }

                through = seq;
                if (via != peer)
                {
                    sent.Add(record);
                }
            }

            return new SyncPage(sent, through, More: false, reset);
        }
    }

    public void Stage(string peer, IReadOnlyList<SyncRecord> records)
    {
        lock (_gate)
        {
            if (!_staged.TryGetValue(peer, out var list))
            {
                _staged[peer] = list = [];
            }

            list.AddRange(records);
        }

        Staged?.Invoke();
    }

    public void DropStaged(string peer)
    {
        lock (_gate)
        {
            _staged.Remove(peer);
        }
    }

    public SyncMergeResult MergeStaged(string peer, SyncCursor through, DateTimeOffset now)
    {
        lock (_gate)
        {
            var records = _staged.GetValueOrDefault(peer) ?? [];
            var latest = records.GroupBy(record => (record.Table, record.Uid)).Select(group => group.Last()).ToList();
            Merged.AddRange(latest);
            _staged.Remove(peer);
            Cursors[peer] = through;
            return new SyncMergeResult(latest.Count, latest.Select(record => $"{record.Table}/{record.Uid}").ToList(), null);
        }
    }

    public SyncCursor? CursorFor(string peer)
    {
        lock (_gate)
        {
            return Cursors.TryGetValue(peer, out var cursor) ? cursor : null;
        }
    }

    public static MemoryFeedStore From(JsonObject listener)
    {
        var store = new MemoryFeedStore(listener["device"]!.GetValue<string>(), listener["epoch"]!.GetValue<string>());
        foreach (var entry in listener["feed"]?.AsArray() ?? [])
        {
            store.Feed.Add((entry!["seq"]!.GetValue<long>(), entry["via"]?.GetValue<string>(), SyncJson.FromJson(entry["record"]!.AsObject())));
        }

        foreach (var (peer, cursor) in listener["cursors"]?.AsObject() ?? [])
        {
            store.Cursors[peer] = new SyncCursor(cursor!["epoch"]!.GetValue<string>(), cursor["seq"]!.GetValue<long>());
        }

        return store;
    }
}

/// <summary>JSON compared as values: key order doesn't matter, every key must match.</summary>
internal static class JsonSame
{
    public static string Canonical(JsonNode? node) => node switch
    {
        null => "null",
        JsonObject o => "{" + string.Join(",", o.OrderBy(p => p.Key, StringComparer.Ordinal).Select(p => System.Text.Json.JsonSerializer.Serialize(p.Key) + ":" + Canonical(p.Value))) + "}",
        JsonArray a => "[" + string.Join(",", a.Select(Canonical)) + "]",
        _ => node.ToJsonString(),
    };

    public static void Equal(JsonNode? expected, JsonNode? actual, string because = "") =>
        Assert.True(Canonical(expected) == Canonical(actual), $"{because}\nexpected: {Canonical(expected)}\nactual:   {Canonical(actual)}");
}

/// <summary>For tests that build the shape an older database had, which never had sync's triggers.</summary>
internal static class LegacyShape
{
    /// <summary>
    /// Drops the sync_ triggers on <paramref name="table"/>, so a column they read can be dropped, as an older copy
    /// lacked it. With sync on (WAYPOINT_SYNC_ALWAYS_ON=1) they're there; the next open makes them again.
    /// </summary>
    public static void DropSyncTriggers(Microsoft.Data.Sqlite.SqliteConnection connection, string table)
    {
        var names = new List<string>();
        using (var find = connection.CreateCommand())
        {
            find.CommandText = "SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = $table AND substr(name, 1, 5) = 'sync_'";
            find.Parameters.AddWithValue("$table", table);
            using var reader = find.ExecuteReader();
            while (reader.Read())
            {
                names.Add(reader.GetString(0));
            }
        }

        foreach (var name in names)
        {
            using var drop = connection.CreateCommand();
            drop.CommandText = $"DROP TRIGGER \"{name}\"";
            drop.ExecuteNonQuery();
        }
    }
}
