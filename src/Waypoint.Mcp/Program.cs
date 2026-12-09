using ModelContextProtocol.Protocol;
using ModelContextProtocol.Server;
using Waypoint.Core.Mcp;
using Waypoint.Mcp;

// waypoint-mcp.exe: AI apps start this and talk MCP to it over stdin and stdout. Each tool call is relayed to the
// running Waypoint over a pipe only this Windows user can open. WAYPOINT_DATA_DIR picks a copy run on its own data
// folder, the same way it does for the app. Nothing is written to stdout but MCP, and nothing is logged.
var relay = PipeRelay.ForThisUser(Environment.GetEnvironmentVariable);
var tools = new WaypointMcpTools(relay);
var options = new McpServerOptions
{
    ServerInfo = new Implementation { Name = "waypoint", Title = "Waypoint", Version = typeof(McpPipe).Assembly.GetName().Version?.ToString(3) ?? "1.0.0" },
    ServerInstructions = WaypointMcpTools.Instructions,
    ToolCollection = [],
};

foreach (var tool in tools.Create())
{
    options.ToolCollection.Add(tool);
}

await using var transport = new StdioServerTransport(options);
await using var server = McpServer.Create(transport, options);
await server.RunAsync();
