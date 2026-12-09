using System.Diagnostics;
using System.IO;
using System.Text.Json;
using System.Text.Json.Nodes;
using Waypoint.App;
using Waypoint.Core.Data;
using Waypoint.Core.Mcp;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;

namespace Waypoint.App.Tests;

/// <summary>
/// Drives the built waypoint-mcp.exe over stdio, as an AI app does: initialize, tools/list, and tools/call. Each test
/// gives the exe a made-up data folder of its own, so it looks for that copy's pipe and never the installed one's.
/// The app's end is the real pipe host and tools over a temporary database.
/// </summary>
public sealed class McpExeSmokeTests : IDisposable
{
    private readonly string _data = Directory.CreateTempSubdirectory("waypoint-mcp-smoke-").FullName;

    public void Dispose()
    {
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        Directory.Delete(_data, recursive: true);
    }

    [Fact]
    public async Task The_exe_lists_its_tools_and_relays_a_call_to_the_app()
    {
        var database = new WaypointDatabase(Path.Combine(_data, "waypoint.db"));
        McpSettings.Set(new LocalToDoData(database), McpSettings.EnabledKey, true);
        database.CreateToDoFilter("Errands");
        database.CompleteCapture(database.AddCapture("Paper"), [new Waypoint.Core.Capture.SortedItem(Waypoint.Core.Capture.ItemKind.Task, "Paper", null, null)]);
        using var host = new McpPipeHost(McpPipe.PipeName(_data), request => new WaypointTools(
            new LocalToDoData(database), new LocalListsData(database), new LocalNotesData(database), new LocalBudgetData(database), new LocalAppChanges(database))
            .Call(request, DateTime.Now), _ => { });
        host.Listen(true);

        await using var exe = await McpExe.StartAsync(_data);
        var tools = await exe.RequestAsync("tools/list", new JsonObject());

        Assert.Equal(
            WaypointTools.Names.Order(),
            tools["tools"]!.AsArray().Select(tool => tool!["name"]!.GetValue<string>()).Order());

        var listed = await exe.CallAsync("list_todo");
        Assert.False(listed.IsError, listed.Text);
        Assert.Equal("Paper", JsonDocument.Parse(listed.Text).RootElement.GetProperty("items")[0].GetProperty("title").GetString());

        // Changes are off until the user turns them on, and the AI app is told so plainly.
        var refused = await exe.CallAsync("add_item", new JsonObject { ["text"] = "Dentist" });
        Assert.True(refused.IsError);
        Assert.Equal(WaypointTools.ChangesOffText, refused.Text);

        Assert.Equal("Last used by smoke test", McpSettings.DescribeLastUse(database.GetPreference(McpSettings.LastUsedKey), DateTime.Now)![..23]);
    }

    [Fact]
    public async Task With_no_app_running_a_call_gets_one_plain_line()
    {
        await using var exe = await McpExe.StartAsync(_data);

        var answer = await exe.CallAsync("list_todo");

        Assert.True(answer.IsError);
        Assert.Equal(McpPipe.NotRunningText, answer.Text);
    }

    [Fact]
    public async Task With_the_app_open_but_AI_apps_off_it_says_where_to_turn_them_on()
    {
        // The app holds this name while it runs. Nothing is listening on the pipe, as when the switch is off.
        using var running = new Mutex(initiallyOwned: false, McpPipe.InstanceName(_data));
        await using var exe = await McpExe.StartAsync(_data);

        var answer = await exe.CallAsync("list_todo");

        Assert.True(answer.IsError);
        Assert.Equal(McpPipe.TurnedOffText, answer.Text);
    }

    /// <summary>The built exe, spoken to in newline-delimited JSON-RPC over stdin and stdout.</summary>
    private sealed class McpExe : IAsyncDisposable
    {
        private readonly Process _process;
        private int _id;

        private McpExe(Process process) => _process = process;

        public static async Task<McpExe> StartAsync(string dataDirectory)
        {
            var start = new ProcessStartInfo(FindExe())
            {
                RedirectStandardInput = true,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true,
            };
            start.Environment[McpPipe.DataDirectoryVariable] = dataDirectory;
            var exe = new McpExe(Process.Start(start)!);
            var initialized = await exe.RequestAsync("initialize", new JsonObject
            {
                ["protocolVersion"] = "2025-06-18",
                ["capabilities"] = new JsonObject(),
                ["clientInfo"] = new JsonObject { ["name"] = "smoke test", ["version"] = "1.0" },
            });
            Assert.Equal("waypoint", initialized["serverInfo"]!["name"]!.GetValue<string>());
            await exe.SendAsync(new JsonObject { ["jsonrpc"] = "2.0", ["method"] = "notifications/initialized" });
            return exe;
        }

        public async Task<(bool IsError, string Text)> CallAsync(string tool, JsonObject? arguments = null)
        {
            var result = await RequestAsync("tools/call", new JsonObject { ["name"] = tool, ["arguments"] = arguments ?? new JsonObject() });
            return (result["isError"]?.GetValue<bool>() == true, result["content"]![0]!["text"]!.GetValue<string>());
        }

        public async Task<JsonNode> RequestAsync(string method, JsonObject parameters)
        {
            var id = ++_id;
            await SendAsync(new JsonObject { ["jsonrpc"] = "2.0", ["id"] = id, ["method"] = method, ["params"] = parameters });
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));
            while (true)
            {
                var line = await _process.StandardOutput.ReadLineAsync(timeout.Token)
                    ?? throw new InvalidOperationException($"waypoint-mcp.exe closed: {await _process.StandardError.ReadToEndAsync()}");
                var message = JsonNode.Parse(line)!;
                if (message["id"]?.GetValue<int>() == id)
                {
                    return message["result"] ?? throw new InvalidOperationException(line);
                }
            }
        }

        private async Task SendAsync(JsonObject message)
        {
            await _process.StandardInput.WriteLineAsync(message.ToJsonString());
            await _process.StandardInput.FlushAsync();
        }

        public async ValueTask DisposeAsync()
        {
            _process.StandardInput.Close();
            if (!_process.WaitForExit(5000))
            {
                _process.Kill();
            }

            await _process.WaitForExitAsync();
            _process.Dispose();
        }

        /// <summary>waypoint-mcp.exe as built beside these tests, in the same configuration.</summary>
        private static string FindExe()
        {
            var here = new DirectoryInfo(AppContext.BaseDirectory);
            var configuration = here.Parent!.Name;
            for (var folder = here; folder is not null; folder = folder.Parent)
            {
                var exe = Path.Combine(folder.FullName, "src", "Waypoint.Mcp", "bin", configuration, "net10.0", "waypoint-mcp.exe");
                if (File.Exists(exe))
                {
                    return exe;
                }
            }

            throw new FileNotFoundException("waypoint-mcp.exe wasn't built beside the tests.");
        }
    }
}
