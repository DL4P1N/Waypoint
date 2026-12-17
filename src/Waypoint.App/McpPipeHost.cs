using System;
using System.ComponentModel;
using System.IO;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.Win32.SafeHandles;
using Waypoint.Core.Mcp;

namespace Waypoint.App;

/// <summary>
/// The app's end of waypoint-mcp.exe's pipe. It listens only while "Let AI apps use Waypoint" is on, and the pipe is
/// open only to this Windows user, on this PC (see <see cref="CreatePipe"/>): no port, no token, and nothing a web
/// page or another computer can reach. Calls run one at a time, each as one write, so the app stays the only thing
/// that writes the database. Each connection is one line in and one line out.
/// </summary>
internal sealed class McpPipeHost : IDisposable
{
    /// <summary>How many AI apps can be connecting at once. Their calls still run one at a time.</summary>
    private const int Instances = 4;

    /// <summary>The exe's end: CurrentUserOnly there means it only talks to a pipe this Windows user owns.</summary>
    internal const PipeOptions Options = PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly;

    private readonly string _name;
    private readonly Func<McpPipeRequest, McpPipeReply> _handle;
    private readonly Action<string> _log;
    private readonly SemaphoreSlim _oneAtATime = new(1, 1);
    private CancellationTokenSource? _running;

    /// <param name="handle">Runs one call. It's called off the window's thread, one call at a time.</param>
    public McpPipeHost(string name, Func<McpPipeRequest, McpPipeReply> handle, Action<string> log)
    {
        _name = name;
        _handle = handle;
        _log = log;
    }

    public bool IsListening => _running is not null;

    /// <summary>How long a caller has to send its one line. Shorter only in tests.</summary>
    internal TimeSpan CallTimeout { get; init; } = TimeSpan.FromSeconds(30);

    /// <summary>Starts listening, or stops, to match the switch.</summary>
    public void Listen(bool on)
    {
        if (on && _running is null)
        {
            _running = new CancellationTokenSource();
            for (var i = 0; i < Instances; i++)
            {
                _ = Task.Run(() => ServeAsync(_running.Token));
            }
        }
        else if (!on && _running is { } running)
        {
            // Canceled and left for the collector rather than disposed, since the listeners may still be reading its token.
            _running = null;
            running.Cancel();
        }
    }

    /// <summary>
    /// A new end of the pipe, open to this Windows user on this PC only. It's made the way
    /// <see cref="PipeOptions.CurrentUserOnly"/> makes one (owned by this user, who is the only one let in), and on top
    /// of that it turns away callers from other computers (PIPE_REJECT_REMOTE_CLIENTS) and anyone signed in over the
    /// network, which CurrentUserOnly alone doesn't. If another account made a pipe of this name first, its ends would
    /// carry that account's rules, so an end that isn't this user's is closed and refused.
    /// </summary>
    internal static NamedPipeServerStream CreatePipe(string name)
    {
        var me = WindowsIdentity.GetCurrent().User!;
        var security = new PipeSecurity();
        security.SetOwner(me);
        security.AddAccessRule(new PipeAccessRule(me, PipeAccessRights.FullControl, AccessControlType.Allow));
        security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.NetworkSid, null), PipeAccessRights.FullControl, AccessControlType.Deny));
        var descriptor = security.GetSecurityDescriptorBinaryForm();
        var pinned = GCHandle.Alloc(descriptor, GCHandleType.Pinned);
        SafePipeHandle handle;
        try
        {
            var attributes = new SecurityAttributes
            {
                Length = Marshal.SizeOf<SecurityAttributes>(),
                SecurityDescriptor = pinned.AddrOfPinnedObject(),
            };
            handle = CreateNamedPipe(
                @"\\.\pipe\" + name,
                PipeAccessDuplex | FileFlagOverlapped,
                PipeTypeByte | PipeRejectRemoteClients,
                Instances,
                0,
                0,
                0,
                ref attributes);
        }
        finally
        {
            pinned.Free();
        }

        if (handle.IsInvalid)
        {
            var error = Marshal.GetLastPInvokeError();
            handle.Dispose();
            var message = $"The pipe {name} couldn't be made. {new Win32Exception(error).Message}";
            throw error == AccessDenied ? new UnauthorizedAccessException(message) : new IOException(message);
        }

        var pipe = new NamedPipeServerStream(PipeDirection.InOut, isAsync: true, isConnected: false, handle);
        if (pipe.GetAccessControl().GetOwner(typeof(SecurityIdentifier)) is not SecurityIdentifier owner || owner != me)
        {
            pipe.Dispose();
            throw new UnauthorizedAccessException($"The pipe {name} belongs to another account, so it isn't used.");
        }

        return pipe;
    }

    private const uint PipeAccessDuplex = 0x00000003;
    private const uint FileFlagOverlapped = 0x40000000;
    private const uint PipeTypeByte = 0x00000000;
    private const uint PipeRejectRemoteClients = 0x00000008;
    private const int AccessDenied = 5;

    [StructLayout(LayoutKind.Sequential)]
    private struct SecurityAttributes
    {
        public int Length;
        public IntPtr SecurityDescriptor;
        public int InheritHandle;
    }

    [DllImport("kernel32.dll", EntryPoint = "CreateNamedPipeW", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafePipeHandle CreateNamedPipe(
        string name,
        uint openMode,
        uint pipeMode,
        uint maxInstances,
        uint outBufferSize,
        uint inBufferSize,
        uint defaultTimeout,
        ref SecurityAttributes securityAttributes);

    private async Task ServeAsync(CancellationToken stop)
    {
        while (!stop.IsCancellationRequested)
        {
            try
            {
                await using var pipe = CreatePipe(_name);
                await pipe.WaitForConnectionAsync(stop);
                await AnswerAsync(pipe, stop);
            }
            catch (OperationCanceledException) when (stop.IsCancellationRequested)
            {
                return;
            }
            catch (OperationCanceledException)
            {
                // A caller that sent nothing in time only loses its own call, and this end listens again.
            }
            catch (Exception problem) when (problem is IOException or UnauthorizedAccessException or ObjectDisposedException)
            {
                // A caller that went away partway only loses its own call. A pipe this user can't make, such as one
                // another copy already holds, is said once and given a moment before trying again.
                if (problem is UnauthorizedAccessException)
                {
                    _log($"AI apps: the pipe {_name} couldn't be opened. {problem.Message}");
                }

                try
                {
                    await Task.Delay(TimeSpan.FromSeconds(problem is UnauthorizedAccessException ? 30 : 0.2), stop);
                }
                catch (OperationCanceledException)
                {
                    return;
                }
            }
        }
    }

    private async Task AnswerAsync(NamedPipeServerStream pipe, CancellationToken stop)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop);
        timeout.CancelAfter(CallTimeout);
        var line = await ReadLineAsync(pipe, timeout.Token);
        McpPipeReply reply;
        if (line is null)
        {
            reply = new McpPipeReply(McpPipe.Version, false, "That call was too long or wasn't finished.");
        }
        else
        {
            reply = await Task.Run(() => Run(line), stop);
        }

        var bytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(reply, McpPipe.Json) + "\n");
        await pipe.WriteAsync(bytes, stop);
        await pipe.FlushAsync(stop);
        pipe.WaitForPipeDrain();
    }

    /// <summary>One call, after any call already running. A problem inside is logged and answered plainly.</summary>
    private McpPipeReply Run(string line)
    {
        McpPipeRequest? request;
        try
        {
            request = JsonSerializer.Deserialize<McpPipeRequest>(line, McpPipe.Json);
        }
        catch (JsonException)
        {
            request = null;
        }

        if (request is null || string.IsNullOrEmpty(request.Tool))
        {
            return new McpPipeReply(McpPipe.Version, false, McpPipe.UpdatedText, McpPipe.VersionCode);
        }

        _oneAtATime.Wait();
        try
        {
            return _handle(request);
        }
        catch (Exception problem)
        {
            _log($"AI apps: {request.Tool} failed.{Environment.NewLine}{problem}");
            return new McpPipeReply(McpPipe.Version, false, "Waypoint couldn't do that just now. Nothing was changed. Try again in a moment.");
        }
        finally
        {
            _oneAtATime.Release();
        }
    }

    /// <summary>One line, read byte by byte so nothing after it is taken, or null past the limit or at the end.</summary>
    private static async Task<string?> ReadLineAsync(Stream pipe, CancellationToken cancellationToken)
    {
        var bytes = new MemoryStream();
        var one = new byte[1];
        while (bytes.Length <= McpPipe.MaxLineLength)
        {
            if (await pipe.ReadAsync(one, cancellationToken) == 0)
            {
                return null;
            }

            if (one[0] == (byte)'\n')
            {
                return Encoding.UTF8.GetString(bytes.ToArray()).TrimEnd('\r');
            }

            bytes.WriteByte(one[0]);
        }

        return null;
    }

    public void Dispose() => Listen(false);
}
