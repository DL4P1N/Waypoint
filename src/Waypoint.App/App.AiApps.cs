using System;
using System.IO;
using Waypoint.Core.Mcp;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;

namespace Waypoint.App;

/// <summary>
/// AI apps, through waypoint-mcp.exe. The exe relays each tool call over a pipe only this Windows user can open, and
/// this copy runs it, so it stays the only thing that writes the database. Nothing listens until "Let AI apps use
/// Waypoint" is on. In server mode the server keeps the data, and AI apps can't use Waypoint yet.
/// </summary>
public partial class App
{
    private McpPipeHost? _aiApps;

    private void StartAiApps()
    {
        var exe = Path.Combine(AppContext.BaseDirectory, "waypoint-mcp.exe");
        Func<string?> config = () => ClaudeDesktopConfig.FindConfig(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData));
        if (_server is not null)
        {
            _itemsWindow.SettingsPage.ConnectAiApps(new AiAppsSetup(exe, ChosenDataDirectory, null, config));
            return;
        }

        _aiApps = new McpPipeHost(McpPipe.PipeName(ChosenDataDirectory), AnswerAiApp, LogText);
        _itemsWindow.SettingsPage.ConnectAiApps(new AiAppsSetup(exe, ChosenDataDirectory, on => _aiApps?.Listen(on), config));
        _itemsWindow.HistoryPage.ConnectAppChanges(new LocalAppChanges(_database));
        _aiApps.Listen(McpSettings.Read(new LocalToDoData(_database)).Enabled);
    }

    /// <summary>
    /// One call, off the window's thread. A change and its line in History's AI apps view are one write, and the
    /// window catches up once it's in.
    /// </summary>
    private McpPipeReply AnswerAiApp(McpPipeRequest request)
    {
        var writes = WaypointTools.WriteTools.Contains(request.Tool);
        var reply = writes
            ? _database.InOneWrite(write => ToolsOn(write).Call(request, DateTime.Now))
            : ToolsOn(_database).Call(request, DateTime.Now);
        if (writes && reply.Ok)
        {
            Dispatcher.BeginInvoke(RefreshStatus);
        }

        return reply;
    }

    private static WaypointTools ToolsOn(Waypoint.Core.Data.WaypointDatabase database) => new(
        new LocalToDoData(database),
        new LocalListsData(database),
        new LocalNotesData(database),
        new LocalBudgetData(database),
        new LocalAppChanges(database));
}
