using System.Globalization;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

/// <summary>
/// Ordinary use of the PC, one JSON command a line, for the phone engine's random sync test (SyncFuzzTest.kt): each
/// does what a page of the PC app does, through the same WaypointDatabase method, and names rows by their sync uid so
/// the test can ask every device for the same thing. A row that isn't here (not synced yet, or deleted) is skipped.
/// </summary>
internal sealed class FuzzCommands(WaypointDatabase database, string dbPath, PcSyncStore store, SyncService service, string beforeSync)
{
    private readonly Dictionary<string, DeletedItem> _deleted = [];
    private readonly Dictionary<string, IReadOnlyList<long>> _startedOver = [];

    public JsonObject Run(JsonObject command)
    {
        try
        {
            return Do(command);
        }
        catch (Exception exception)
        {
            return new JsonObject { ["error"] = exception.ToString() };
        }
    }

    private static JsonObject Ok(string? uid = null) => uid is null ? new JsonObject { ["ok"] = true } : new JsonObject { ["ok"] = true, ["uid"] = uid };

    private static JsonObject Skip(string why) => new() { ["skip"] = why };

    private JsonObject Do(JsonObject c)
    {
        string? Text(string key) => c[key]?.GetValue<string>();
        var now = Text("now") is { } at ? DateTime.Parse(at, CultureInfo.InvariantCulture) : DateTime.Now;
        DateOnly? Date(string key) => Text(key) is { } d ? DateOnly.ParseExact(d, "yyyy-MM-dd", CultureInfo.InvariantCulture) : null;
        TimeOnly? Time(string key) => Text(key) is { } t ? TimeOnly.ParseExact(t, "HH:mm", CultureInfo.InvariantCulture) : null;

        switch (Text("op"))
        {
            case "addTask":
            {
                var added = database.AddByHand(new HandAddedItem(ItemKind.Task, Text("title")!, Date("date"), Time("time")), now);
                return added.Item is { } item ? Ok(UidOf("items", item.Id)) : Skip(added.Problem ?? "not added");
            }

            case "addRepeating":
            {
                var title = Text("title")!;
                var sorted = new SortedItem(ItemKind.Reminder, title, Date("date"), null, Time("time"), Recurs: Recurrence.Parse(Text("every") ?? "Day/1/"), Dose: c["dose"]?.GetValue<bool>() == true);
                database.CompleteCapture(database.AddCapture(title), [sorted]);
                return Ok(Scalar("SELECT uid FROM items WHERE title = $a ORDER BY id DESC LIMIT 1", title));
            }

            case "rename":
            {
                    return Item(Text("uid")!) is { } item ? Applied(database.ChangeItem(new ItemChange(ItemSource.Capture, item.Id, ChangeAction.Update, Title: Text("title")), now)) : Skip("no item");
            }

            case "reschedule":
            {
                    return Item(Text("uid")!) is { } item ? Applied(database.RescheduleItem(item, Date("date")!.Value, Time("time"), now)) : Skip("no item");
            }

            case "done":
            {
                    return Item(Text("uid")!) is { } item ? Applied(database.ChangeItem(new ItemChange(ItemSource.Capture, item.Id, ChangeAction.Done), now)) : Skip("no item");
            }

            case "reopen":
            {
                    return Item(Text("uid")!) is { } item ? Applied(database.ChangeItem(new ItemChange(ItemSource.Capture, item.Id, ChangeAction.Reopen), now)) : Skip("no item");
            }

            case "delete":
            {
                if (Item(Text("uid")!) is not { } item)
                {
                    return Skip("no item");
                }

                if (database.DeleteItem(item, now) is not { } deleted)
                {
                    return Skip("not deleted");
                }

                _deleted[Text("uid")!] = deleted;
                return Ok();
            }

            case "undoDelete":
            {
                if (!_deleted.Remove(Text("uid")!, out var deleted))
                {
                    return Skip("nothing to undo");
                }

                database.UndoDelete(deleted, now);
                return Ok();
            }

            case "takeDose":
            {
                if (Item(Text("uid")!) is not { } item)
                {
                    return Skip("no item");
                }

                var reply = database.TakeDose(item, now);
                return reply.Recorded ? Ok() : Skip(reply.Text);
            }

            case "tick":
            {
                // Time passed with nobody answering: what the worker does on its own.
                database.MoveOnPastDoses(now);
                var settled = 0;
                foreach (var reminder in database.GetDueReminders(now))
                {
                    database.SettleSentReminder(reminder, now);
                    settled++;
                }

                return new JsonObject { ["ok"] = true, ["settled"] = settled };
            }

            case "listCreate":
            {
                    return database.CreateList(Text("name")!, now) is { Problem: { } problem } ? Skip(problem) : Ok(Scalar("SELECT uid FROM lists WHERE name = $a COLLATE NOCASE", Text("name")!));
            }

            case "listAdd":
            {
                database.AddListEntry(Text("name")!, Text("text")!, now);
                return Ok(Scalar("SELECT e.uid FROM list_entries e JOIN lists l ON l.id = e.list_id WHERE l.name = $a COLLATE NOCASE AND e.text = $b ORDER BY e.id DESC LIMIT 1", Text("name")!, Text("text")!));
            }

            case "listCheck":
            {
                if (Entry(Text("uid")!) is not { } entry)
                {
                    return Skip("no entry");
                }

                database.SetEntryDone(entry, c["done"]!.GetValue<bool>(), now);
                return Ok();
            }

            case "listEdit":
            {
                if (Entry(Text("uid")!) is not { } entry)
                {
                    return Skip("no entry");
                }

                database.EditEntry(entry, Text("text")!);
                return Ok();
            }

            case "listRemove":
            {
                if (Entry(Text("uid")!) is not { } entry)
                {
                    return Skip("no entry");
                }

                database.DeleteEntry(entry, now);
                return Ok();
            }

            case "listRestore":
            {
                if (Entry(Text("uid")!, removed: true) is not { } entry)
                {
                    return Skip("no entry");
                }

                database.RestoreEntry(entry, now);
                return Ok();
            }

            case "listRename":
            {
                if (ListName(Text("uid")!) is not { } name)
                {
                    return Skip("no list");
                }

                return database.RenameList(name, Text("name")!, now) is { Problem: { } problem } ? Skip(problem) : Ok();
            }

            case "listDelete":
            {
                if (ListName(Text("uid")!) is not { } name)
                {
                    return Skip("no list");
                }

                database.DeleteList(name, now);
                return Ok();
            }

            case "listStartOver":
            {
                if (ListName(Text("uid")!) is not { } name)
                {
                    return Skip("no list");
                }

                _startedOver[Text("uid")!] = database.GetListEntries(name).Where(entry => entry.Done).Select(entry => entry.Id).ToList();
                database.StartList(name);
                return Ok();
            }

            case "listUndoStartOver":
            {
                if (ListName(Text("uid")!) is not { } name || !_startedOver.Remove(Text("uid")!, out var ids))
                {
                    return Skip("nothing to undo");
                }

                database.UndoStartList(name, ids, now);
                return Ok();
            }

            case "noteCreate":
            {
                var folder = Text("folder") is { } f ? Id("note_folders", f) : null;
                var id = database.CreateNote(Text("title")!, Text("body")!, now, folder);
                return Ok(UidOf("items", id));
            }

            case "noteSave":
            {
                    return Shown(Text("uid")!) is { } id && database.SaveNote(id, Text("title")!, Text("body")!, now) ? Ok() : Skip("no note");
            }

            case "noteDelete":
            {
                if (Shown(Text("uid")!) is not { } id)
                {
                    return Skip("no note");
                }

                database.DeleteNote(id, now);
                return Ok();
            }

            case "noteRestore":
            {
                if (Id("items", Text("uid")!) is not { } id)
                {
                    return Skip("no note");
                }

                database.RestoreNote(id, now);
                return Ok();
            }

            case "noteMove":
            {
                if (Shown(Text("uid")!) is not { } id)
                {
                    return Skip("no note");
                }

                var folder = Text("folder") is { } f ? Id("note_folders", f) : null;
                if (Text("folder") is not null && folder is null)
                {
                    return Skip("no folder");
                }

                return database.MoveNoteToFolder(id, folder) ? Ok() : Skip("not moved");
            }

            case "folderCreate":
            {
                var parent = Text("parent") is { } p ? Id("note_folders", p) : null;
                var edit = database.CreateNoteFolder(Text("name")!, parent, now);
                return edit.Problem is { } problem ? Skip(problem) : Ok(UidOf("note_folders", edit.Id));
            }

            case "folderRename":
            {
                if (Id("note_folders", Text("uid")!) is not { } id)
                {
                    return Skip("no folder");
                }

                return database.RenameNoteFolder(id, Text("name")!) is { Problem: { } problem } ? Skip(problem) : Ok();
            }

            case "folderDelete":
            {
                if (Id("note_folders", Text("uid")!) is not { } id)
                {
                    return Skip("no folder");
                }

                var result = database.DeleteNoteFolder(id, c["toParent"]?.GetValue<bool>() == true ? NotesInFolder.MoveToParent : NotesInFolder.MoveToUnfiled);
                return new JsonObject { ["ok"] = true, ["result"] = result.ToString() };
            }

            case "expenseAdd":
            {
                var reply = database.AddExpense(Text("title")!, c["cents"]!.GetValue<long>(), Text("category"), Date("date")!.Value, now);
                return reply.ItemId is { } id ? Ok(UidOf("items", id)) : Skip(reply.Text);
            }

            case "expenseCategorize":
            {
                    return Shown(Text("uid")!) is { } id ? new JsonObject { ["ok"] = true, ["said"] = database.CategorizePurchase(id, Text("category")!).Text } : Skip("no purchase");
            }

            case "expenseDelete":
            {
                if (Shown(Text("uid")!) is not { } id)
                {
                    return Skip("no purchase");
                }

                if (database.DeletePurchase(id, now) is not { } deleted)
                {
                    return Skip("not deleted");
                }

                _deleted[Text("uid")!] = deleted;
                return Ok();
            }

            case "categoryAdd":
            {
                var reply = database.AddCategory(Text("name")!, c["cents"]?.GetValue<long>(), BudgetPeriod.Month);
                return new JsonObject { ["ok"] = true, ["said"] = reply.Text, ["uid"] = Scalar("SELECT uid FROM budget_categories WHERE name = $a COLLATE NOCASE", Text("name")!) };
            }

            case "pref":
            {
                    database.SetPreference(Text("key")!, Text("value")!);
                    return Ok();
            }

            case "backup":
            {
                // Kept under a name of its own, so clearing out old copies never takes it.
                var kept = Path.Combine(Path.GetDirectoryName(dbPath)!, $"kept-{Guid.NewGuid():N}.db");
                File.Copy(database.BackUpNow(now), kept);
                return new JsonObject { ["ok"] = true, ["path"] = kept };
            }

            case "restore":
            {
                var result = database.RestoreBackup(Text("path") == "before-sync" ? beforeSync : Text("path")!, now);
                _deleted.Clear();
                _startedOver.Clear();
                return result.Restored ? Ok() : Skip(result.Problem ?? "not restored");
            }

            case "remove":
            {
                    service.Remove(Text("device")!);
                    return Ok();
            }

            case "members":
            {
                return new JsonObject { ["ok"] = true, ["members"] = string.Join(", ", service.Identity.Members.Devices.Select(member => $"{member.Name}{(member.Removed ? " (removed)" : "")}")) };
            }

            case "qr":
            {
                    return new JsonObject { ["ok"] = true, ["qr"] = service.NewQr() };
            }

            case "clockAhead":
            {
                    Write("UPDATE sync_clock SET wall = wall + $a", c["ms"]!.GetValue<long>());
                    return Ok();
            }

            case "records":
            {
                // Everything this PC would send a device it has never met: its whole feed, as wire records.
                var page = store.ReadFeed("ffffffffffffffffffffffffffffffff", new SyncCursor("none", 0), int.MaxValue, int.MaxValue);
                var held = new JsonArray();
                foreach (var row in Rows("SELECT table_name, uid, waiting_for FROM sync_held ORDER BY table_name, uid"))
                {
                    held.Add(new JsonObject { ["t"] = row[0], ["u"] = row[1], ["waiting"] = row[2] });
                }

                var clock = Rows("SELECT device, wall, counter, seq, epoch, applying FROM sync_clock")[0];
                return new JsonObject
                {
                    ["ok"] = true,
                    ["records"] = new JsonArray(page.Records.Select(record => (JsonNode?)SyncJson.ToJson(record)).ToArray()),
                    ["held"] = held,
                    ["device"] = clock[0],
                    ["wall"] = clock[1],
                    ["seq"] = clock[3],
                    ["epoch"] = clock[4],
                };
            }

            case "sql":
            {
                // Read only: for the test's own checks.
                var rows = new JsonArray();
                foreach (var row in Rows(Text("query")!))
                {
                    rows.Add(new JsonArray(row.Select(value => (JsonNode?)value).ToArray()));
                }

                return new JsonObject { ["ok"] = true, ["rows"] = rows };
            }

            case "history":
            {
                var rows = new JsonArray();
                foreach (var entry in database.GetHistory())
                {
                    rows.Add(new JsonObject
                    {
                        ["id"] = entry.Id,
                        ["action"] = entry.Action.ToString(),
                        ["title"] = entry.Title,
                        ["item"] = UidOf("items", entry.ItemId),
                        ["can_reopen"] = database.CanReopen(entry),
                    });
                }

                return new JsonObject { ["ok"] = true, ["rows"] = rows };
            }

            case "historyReopen":
            {
                var entry = database.GetHistory().FirstOrDefault(row => row.Id == c["id"]!.GetValue<long>());
                return entry is not null && database.ReopenEntry(entry) ? Ok() : Skip("not reopened");
            }

            default:
                return new JsonObject { ["error"] = $"unknown op {Text("op")}" };
        }
    }

    private static JsonObject Applied(AppliedChange change) => change.Applied ? Ok() : Skip(change.Note ?? "not applied");

    /// <summary>An item the pages still show: one deleted here is out of To do and History, so nothing but Undo reaches it.</summary>
    private StoredItem? Item(string uid) => Shown(uid) is { } id ? database.FindItems([$"item:{id}"]).FirstOrDefault() : null;

    private long? Shown(string uid) =>
        Scalar("SELECT 1 FROM sync_rows WHERE table_name = 'items' AND uid = $a AND gone IS NOT NULL", uid) is null
        && Scalar("SELECT 1 FROM items WHERE uid = $a AND kind = 'Note' AND canceled = 1", uid) is null
            ? Id("items", uid)
            : null;

    private ListEntry? Entry(string uid, bool removed = false)
    {
        var rows = Rows("SELECT e.id, l.name, e.text FROM list_entries e JOIN lists l ON l.id = e.list_id WHERE e.uid = $a AND l.archived_at IS NULL", uid);
        if (rows.Count == 0)
        {
            return null;
        }

        var id = long.Parse(rows[0][0]!, CultureInfo.InvariantCulture);
        if (removed)
        {
            return new ListEntry(id, rows[0][1]!, rows[0][2]!, false, DateTime.MinValue);
        }

        return database.GetListEntries(rows[0][1]!).FirstOrDefault(entry => entry.Id == id);
    }

    private string? ListName(string uid) => Scalar("SELECT name FROM lists WHERE uid = $a AND archived_at IS NULL", uid);

    private long? Id(string table, string uid) => Scalar($"SELECT id FROM {table} WHERE uid = $a", uid) is { } id ? long.Parse(id, CultureInfo.InvariantCulture) : null;

    private string? UidOf(string table, long id) => Scalar($"SELECT uid FROM {table} WHERE id = $a", id);

    private string? Scalar(string sql, params object[] args) => Rows(sql, args).FirstOrDefault()?[0];

    private List<string?[]> Rows(string sql, params object[] args)
    {
        using var connection = new SqliteConnection($"Data Source={dbPath};Mode=ReadOnly;Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        for (var i = 0; i < args.Length; i++)
        {
            command.Parameters.AddWithValue("$" + (char)('a' + i), args[i]);
        }

        using var reader = command.ExecuteReader();
        var rows = new List<string?[]>();
        while (reader.Read())
        {
            var row = new string?[reader.FieldCount];
            for (var i = 0; i < row.Length; i++)
            {
                row[i] = reader.IsDBNull(i) ? null : Convert.ToString(reader.GetValue(i), CultureInfo.InvariantCulture);
            }

            rows.Add(row);
        }

        return rows;
    }

    private void Write(string sql, params object[] args)
    {
        using var connection = new SqliteConnection($"Data Source={dbPath};Pooling=False");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        for (var i = 0; i < args.Length; i++)
        {
            command.Parameters.AddWithValue("$" + (char)('a' + i), args[i]);
        }

        command.ExecuteNonQuery();
    }
}
