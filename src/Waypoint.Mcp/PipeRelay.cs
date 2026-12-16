using System.Diagnostics;
using System.IO.Pipes;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Waypoint.Core.Mcp;

namespace Waypoint.Mcp;

/// <summary>
/// Sends one tool call to the running app over its pipe and reads the answer. The exe never opens Waypoint's data
/// itself. When the app isn't open, Waypoint.exe beside this exe is started and given up to 15 seconds. When it still
/// isn't there, or isn't letting AI apps in, the answer is one plain line saying so.
/// </summary>
/// <param name="appPath">Waypoint.exe to start when it isn't open, or null to never start it.</param>
public sealed class PipeRelay(string pipeName, string instanceName, string? appPath, TimeSpan? connectTimeout = null, TimeSpan? replyTimeout = null, TimeSpan? startTimeout = null)
{
    private readonly TimeSpan _connect = connectTimeout ?? TimeSpan.FromSeconds(3);
    private readonly TimeSpan _reply = replyTimeout ?? TimeSpan.FromSeconds(90);
    private readonly TimeSpan _start = startTimeout ?? TimeSpan.FromSeconds(15);

    /// <summary>The relay for this data folder, starting the Waypoint.exe installed beside this exe when it's there.</summary>
    public static PipeRelay ForThisUser(Func<string, string?> environment)
    {
        var chosen = McpPipe.ChosenDataDirectory(environment);
        var app = Path.Combine(AppContext.BaseDirectory, "Waypoint.exe");
        return new PipeRelay(McpPipe.PipeName(chosen), McpPipe.InstanceName(chosen), File.Exists(app) ? app : null);
    }

    /// <summary>Ok is false for a refusal or a problem, which the AI app shows as the tool's error.</summary>
    public async Task<(bool Ok, string Text)> CallAsync(string tool, JsonObject args, string? client, CancellationToken cancellationToken)
    {
        NamedPipeClientStream? connected;
        try
        {
            // Open but not letting AI apps in: starting it again wouldn't change that, so it's only started when closed.
            connected = await ConnectAsync(_connect, cancellationToken)
                ?? (!AppIsRunning() && StartApp() ? await ConnectAsync(_start, cancellationToken) : null);
        }
        catch (UnauthorizedAccessException)
        {
            return (false, "Something other than Waypoint answered, so nothing was sent. Restart Waypoint and try again.");
        }

        if (connected is null)
        {
            return (false, AppIsRunning() ? McpPipe.TurnedOffText : McpPipe.NotRunningText);
        }

        await using var pipe = connected;

        var request = new McpPipeRequest(McpPipe.Version, tool, JsonSerializer.SerializeToElement(args, McpPipe.Json), client);
        try
        {
            using var answering = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            answering.CancelAfter(_reply);
            var line = JsonSerializer.Serialize(request, McpPipe.Json) + "\n";
            await pipe.WriteAsync(Encoding.UTF8.GetBytes(line), answering.Token);
            await pipe.FlushAsync(answering.Token);

            using var reader = new StreamReader(pipe, Encoding.UTF8, detectEncodingFromByteOrderMarks: false, leaveOpen: true);
            var answer = await reader.ReadLineAsync(answering.Token);
            if (answer is null || JsonSerializer.Deserialize<McpPipeReply>(answer, McpPipe.Json) is not { } reply)
            {
                return (false, "Waypoint closed before it answered. Try again.");
            }

            return reply.Code == McpPipe.VersionCode || reply.V != McpPipe.Version ? (false, McpPipe.UpdatedText) : (reply.Ok, reply.Text);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            return (false, "Waypoint took too long to answer. Try again in a moment.");
        }
        catch (Exception problem) when (problem is IOException or JsonException)
        {
            return (false, "Waypoint closed before it answered. Try again.");
        }
    }

    /// <summary>
    /// The pipe once it's open, or null if it wasn't there in time. The app's end must be owned by this
    /// Windows user too, so nothing else can pose as Waypoint. One that doesn't throws UnauthorizedAccessException.
    /// </summary>
    private async Task<NamedPipeClientStream?> ConnectAsync(TimeSpan wait, CancellationToken cancellationToken)
    {
        var pipe = new NamedPipeClientStream(".", pipeName, PipeDirection.InOut, PipeOptions.Asynchronous);
        try
        {
            using var connecting = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            connecting.CancelAfter(wait);
            await pipe.ConnectAsync(connecting.Token);
            if (!McpPipe.OwnedByThisUser(pipe))
            {
                throw new UnauthorizedAccessException("The pipe isn't owned by the current user.");
            }

            return pipe;
        }
        catch (Exception problem) when (problem is TimeoutException or OperationCanceledException && !cancellationToken.IsCancellationRequested)
        {
            await pipe.DisposeAsync();
            return null;
        }
        catch
        {
            await pipe.DisposeAsync();
            throw;
        }
    }

    /// <summary>Starts Waypoint.exe for this data folder, which it reads from the same environment. False if it can't be.</summary>
    private bool StartApp()
    {
        if (appPath is null)
        {
            return false;
        }

        try
        {
            // Through the shell, so the app doesn't take this exe's stdin and stdout with it: the AI app would wait on
            // them for as long as Waypoint stays open. It still gets this environment, data folder included.
            using var started = Process.Start(new ProcessStartInfo(appPath) { UseShellExecute = true, WorkingDirectory = Path.GetDirectoryName(appPath)! });
            return started is not null;
        }
        catch (Exception problem) when (problem is System.ComponentModel.Win32Exception or InvalidOperationException or IOException)
        {
            return false;
        }
    }

    /// <summary>Whether this data folder's Waypoint is open, from the single-instance name it holds while it runs.</summary>
    private bool AppIsRunning()
    {
        if (!OperatingSystem.IsWindows() || !Mutex.TryOpenExisting(instanceName, out var held))
        {
            return false;
        }

        held.Dispose();
        return true;
    }
}
