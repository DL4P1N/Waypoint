using System.Net;
using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

// The PC's real sync service on loopback, over a temp database of made-up rows, for the phone engine's live interop
// test. It never opens the real database or the installed app's folder: everything is in a new temp folder, removed
// on quit. Every line on stdout is one JSON object; logs go to stderr.
//
// First line:  {"port", "pin", "qr"}: where to connect, the certificate pin, and a QR invite naming 127.0.0.1.
// Commands, one per line on stdin, each answered with one line:
//   typed            {"typed", "find"}: a new typed code and its mDNS t= value (the test's finder answers that with
//                    127.0.0.1). A pairing uses up every code that was live, as in the app, so each phone needs its own.
//   dump             the PC's items, preferences, and which preferences are in its change log
//   item <title>     adds a made-up open task, as a capture would
//   {"op": ...}      ordinary use of the PC for the random sync test (FuzzCommands.cs)
//   mem              this process's memory, for the first-pairing timing
//   quit             stops listening, removes the temp folder and exits
// Started with --big items,purchases,notes, the database is filled with that many made-up rows first (BigData.cs).
var folder = Path.Combine(Path.GetTempPath(), $"waypoint-sync-interop-{Guid.NewGuid():N}");
Directory.CreateDirectory(folder);
var dbPath = Path.Combine(folder, "waypoint.db");
var exit = 0;
try
{
    var database = new WaypointDatabase(dbPath);
    AddItem(database, "Made up PC errand");
    AddItem(database, "Made up PC library book");
    // Synced preferences (a pay rate and the look), and some that must never leave the PC: sync/schema.json's never_keys, and one in no list.
    database.SetPreference("hourly_rate", "11.25");
    database.SetTheme("amber");
    database.SetTheme("sepia");
    foreach (var key in new[] { "teller_setup", "pay_proposal", "bank_profiles_copied", "ai.base_url" })
    {
        database.SetPreference(key, $"made-up-pc-{key}");
    }

    // --big items,purchases,notes: a large made-up database, for timing a first pairing.
    long? fillMs = null;
    if (args is ["--big", var sizes])
    {
        var parts = sizes.Split(',').Select(int.Parse).ToArray();
        fillMs = BigData.Fill(database, parts[0], parts[1], parts[2]);
    }

    // A copy from before sync was ever on, as a PC's daily backups from before its first pairing are.
    var beforeSync = Path.Combine(folder, "kept-before-sync.db");
    File.Copy(database.BackUpNow(new DateTime(2026, 12, 9, 8, 0, 0)), beforeSync);

    var turnOn = System.Diagnostics.Stopwatch.StartNew();
    var device = Convert.ToHexString(System.Security.Cryptography.RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
    var store = new PcSyncStore(database, device, Path.Combine(folder, "sync-cursors.json")) { Log = Console.Error.WriteLine };
    var turnOnMs = turnOn.ElapsedMilliseconds;
    await using var service = SyncService.Open(folder, new SyncKeyFile(Path.Combine(folder, SyncKeyFile.FileName), null), store,
        new NobodyHere(), "Made up desk PC", log: Console.Error.WriteLine);
    service.SessionEnded += (_, report) => Console.Error.WriteLine($"session ended: device={report.Device} refused={report.Refused}");
    var port = service.StartListening(IPAddress.Loopback, ["127.0.0.1"], port: 0);
    var fuzz = new FuzzCommands(database, dbPath, store, service, beforeSync);
    Say(new JsonObject { ["port"] = port, ["pin"] = service.Identity.Self!.Pins[0], ["qr"] = service.NewQr(), ["fill_ms"] = fillMs, ["sync_on_ms"] = turnOnMs });

    while (Console.In.ReadLine() is { } line)
    {
        var command = line.Trim();
        if (command == "quit")
        {
            break;
        }

        if (command.StartsWith('{'))
        {
            // Ordinary use of the PC for the random sync test, as JSON (FuzzCommands).
            Say(fuzz.Run(JsonNode.Parse(command)!.AsObject()));
        }
        else if (command == "mem")
        {
            using var process = System.Diagnostics.Process.GetCurrentProcess();
            Say(new JsonObject { ["peak_working_set_mb"] = process.PeakWorkingSet64 / 1048576, ["working_set_mb"] = process.WorkingSet64 / 1048576, ["managed_mb"] = GC.GetTotalMemory(false) / 1048576, ["db_mb"] = new FileInfo(dbPath).Length / 1048576 });
        }
        else if (command == "dump")
        {
            Say(Dump(dbPath));
        }
        else if (command == "typed")
        {
            var (typed, find) = service.NewTypedCode();
            Say(new JsonObject { ["typed"] = typed, ["find"] = find });
        }
        else if (command.StartsWith("item ", StringComparison.Ordinal))
        {
            AddItem(database, command["item ".Length..]);
            Say(new JsonObject { ["ok"] = true });
        }
        else
        {
            Say(new JsonObject { ["error"] = $"unknown command {command}" });
        }
    }

    await service.StopListeningAsync();
}
catch (Exception exception)
{
    Console.Error.WriteLine(exception);
    exit = 1;
}
finally
{
    SqliteConnection.ClearAllPools();
    try
    {
        Directory.Delete(folder, recursive: true);
    }
    catch (IOException)
    {
    }
}

return exit;

static void AddItem(WaypointDatabase database, string title) =>
    database.CompleteCapture(database.AddCapture(title), [new SortedItem(ItemKind.Task, title, new DateOnly(2026, 12, 10), null)]);

static void Say(JsonObject line)
{
    Console.Out.WriteLine(line.ToJsonString());
    Console.Out.Flush();
}

static JsonObject Dump(string dbPath)
{
    using var connection = new SqliteConnection($"Data Source={dbPath};Mode=ReadOnly;Pooling=False");
    connection.Open();
    var items = new JsonArray();
    foreach (var row in Rows(connection, "SELECT uid, title, canceled FROM items ORDER BY id"))
    {
        items.Add(new JsonObject { ["uid"] = row[0], ["title"] = row[1], ["canceled"] = row[2] != "0" });
    }

    var prefs = new JsonObject();
    foreach (var row in Rows(connection, "SELECT key, value FROM preferences ORDER BY key"))
    {
        prefs[row[0]!] = row[1];
    }

    var logged = new JsonArray();
    foreach (var row in Rows(connection, "SELECT uid FROM sync_rows WHERE table_name = 'preferences' ORDER BY uid"))
    {
        logged.Add(row[0]);
    }

    return new JsonObject { ["items"] = items, ["prefs"] = prefs, ["logged_prefs"] = logged };
}

static List<string?[]> Rows(SqliteConnection connection, string sql)
{
    using var command = connection.CreateCommand();
    command.CommandText = sql;
    using var reader = command.ExecuteReader();
    var rows = new List<string?[]>();
    while (reader.Read())
    {
        var row = new string?[reader.FieldCount];
        for (var i = 0; i < row.Length; i++)
        {
            row[i] = reader.IsDBNull(i) ? null : Convert.ToString(reader.GetValue(i), System.Globalization.CultureInfo.InvariantCulture);
        }

        rows.Add(row);
    }

    return rows;
}

/// <summary>Nobody at this PC: ring answers phone, and no card is ever shown.</summary>
internal sealed class NobodyHere : IPresence
{
    public PresenceReading Read() => new(600, false, []);

    public void Show(IReadOnlyList<RingRequest> reminders)
    {
    }

    public ReminderState StateOf(RingReminder reminder) => ReminderState.NotShowing;
}
