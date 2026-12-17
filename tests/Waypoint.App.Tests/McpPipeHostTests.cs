using System.IO;
using System.IO.Pipes;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.Json;
using Waypoint.App;
using Waypoint.Core.Mcp;

namespace Waypoint.App.Tests;

/// <summary>
/// The app's end of the AI apps pipe: open to this Windows user only, one line in and one line out, and nothing
/// listening while the switch is off. Each test uses a pipe name of its own, never the installed copy's.
/// </summary>
public sealed class McpPipeHostTests
{
    private readonly string _name = $"Waypoint-test-{Guid.NewGuid():N}-mcp";

    [Fact]
    public void The_pipe_is_made_for_this_Windows_user_only()
    {
        // Another Windows user's token can't be made here, so the guard is checked where it's set: the pipe is owned by
        // this user, lets in no one else, and turns away anyone signed in over the network. The exe's end asks for
        // CurrentUserOnly, so it only talks to a pipe this user owns.
        Assert.True(McpPipeHost.Options.HasFlag(PipeOptions.CurrentUserOnly));

        using var pipe = McpPipeHost.CreatePipe(_name);
        var security = pipe.GetAccessControl();
        var me = WindowsIdentity.GetCurrent().User!;
        var rules = security.GetAccessRules(includeExplicit: true, includeInherited: true, typeof(SecurityIdentifier)).Cast<PipeAccessRule>().ToList();

        var allowed = rules.Where(rule => rule.AccessControlType == AccessControlType.Allow).ToList();
        Assert.NotEmpty(allowed);
        Assert.All(allowed, rule => Assert.Equal(me, rule.IdentityReference));
        Assert.Equal(me, security.GetOwner(typeof(SecurityIdentifier)));
        Assert.Contains(rules, rule => rule.AccessControlType == AccessControlType.Deny && rule.IdentityReference == new SecurityIdentifier(WellKnownSidType.NetworkSid, null));
        foreach (var other in new[] { WellKnownSidType.WorldSid, WellKnownSidType.AuthenticatedUserSid, WellKnownSidType.AnonymousSid, WellKnownSidType.BuiltinUsersSid })
        {
            Assert.DoesNotContain(allowed, rule => rule.IdentityReference == new SecurityIdentifier(other, null));
        }
    }

    [Fact]
    public async Task A_caller_from_another_computer_is_turned_away()
    {
        // Through this PC's own name the call goes the way one from another computer does. A plain CurrentUserOnly pipe
        // lets it in, which is why the app's pipe also rejects remote callers. Where file sharing is off, nothing can
        // come in that way at all, and the comparison has nothing to show.
        var plainName = _name + "-plain";
        await using (var plain = new NamedPipeServerStream(plainName, PipeDirection.InOut, 1, PipeTransmissionMode.Byte, McpPipeHost.Options))
        {
            var waiting = plain.WaitForConnectionAsync();
            if (!TryConnectFromAfar(plainName))
            {
                return;
            }
        }

        using var host = new McpPipeHost(_name, _ => new McpPipeReply(McpPipe.Version, true, "{}"), _ => { });
        host.Listen(true);
        await Until(PipeIsOpen);

        Assert.False(TryConnectFromAfar(_name));
        Assert.True((await SendAsync(new McpPipeRequest(McpPipe.Version, "list_todo"))).Ok);
    }

    /// <summary>Whether any end of this test's pipe is open, read from the list of pipes, which connects to none of them.</summary>
    private bool PipeIsOpen() => Directory.GetFiles(@"\\.\pipe\").Contains(@"\\.\pipe\" + _name, StringComparer.OrdinalIgnoreCase);

    /// <summary>Checks again until it's true. The limit is only so a hung test fails rather than hangs.</summary>
    private static async Task Until(Func<bool> done)
    {
        var waited = System.Diagnostics.Stopwatch.StartNew();
        while (!done())
        {
            Assert.True(waited.Elapsed < TimeSpan.FromMinutes(2), "It never happened.");
            await Task.Delay(10);
        }
    }

    private static bool TryConnectFromAfar(string name)
    {
        try
        {
            using var client = new NamedPipeClientStream(Environment.MachineName, name, PipeDirection.InOut, PipeOptions.None);
            client.Connect(3000);
            return true;
        }
        catch (Exception problem) when (problem is IOException or UnauthorizedAccessException or TimeoutException)
        {
            return false;
        }
    }

    [Fact]
    public async Task A_call_goes_round_trip_one_line_each_way()
    {
        McpPipeRequest? seen = null;
        using var host = new McpPipeHost(_name, request =>
        {
            seen = request;
            return new McpPipeReply(McpPipe.Version, true, "{\"said\":\"hello\"}");
        }, _ => { });
        host.Listen(true);

        var reply = await SendAsync(new McpPipeRequest(McpPipe.Version, "list_todo", JsonSerializer.SerializeToElement(new { date = "2026-11-02" }), "claude-ai"));

        Assert.True(reply.Ok);
        Assert.Equal("{\"said\":\"hello\"}", reply.Text);
        Assert.Equal("list_todo", seen!.Tool);
        Assert.Equal("claude-ai", seen.Client);
        Assert.Equal("2026-11-02", seen.Args!.Value.GetProperty("date").GetString());

        // Each connection is one call, and the next is answered just the same.
        Assert.True((await SendAsync(new McpPipeRequest(McpPipe.Version, "list_todo"))).Ok);
    }

    [Fact]
    public async Task A_problem_inside_a_call_is_answered_plainly_and_logged()
    {
        var logged = new List<string>();
        using var host = new McpPipeHost(_name, _ => throw new InvalidOperationException("made-up failure"), logged.Add);
        host.Listen(true);

        var reply = await SendAsync(new McpPipeRequest(McpPipe.Version, "add_item"));

        Assert.False(reply.Ok);
        Assert.StartsWith("Waypoint couldn't do that just now.", reply.Text);
        Assert.Contains(logged, line => line.Contains("made-up failure"));
    }

    [Fact]
    public async Task Something_that_isnt_a_call_is_told_to_restart()
    {
        using var host = new McpPipeHost(_name, _ => throw new InvalidOperationException("never called"), _ => { });
        host.Listen(true);

        var reply = await SendLineAsync("not json at all");

        Assert.False(reply.Ok);
        Assert.Equal(McpPipe.VersionCode, reply.Code);
    }

    [Fact]
    public async Task Nothing_listens_while_the_switch_is_off()
    {
        using var host = new McpPipeHost(_name, _ => new McpPipeReply(McpPipe.Version, true, "{}"), _ => { });
        await Assert.ThrowsAnyAsync<Exception>(() => SendAsync(new McpPipeRequest(McpPipe.Version, "list_todo"), TimeSpan.FromMilliseconds(500)));

        host.Listen(true);
        Assert.True((await SendAsync(new McpPipeRequest(McpPipe.Version, "list_todo"))).Ok);

        host.Listen(false);
        await Until(() => !PipeIsOpen());
        await Assert.ThrowsAnyAsync<Exception>(() => SendAsync(new McpPipeRequest(McpPipe.Version, "list_todo"), TimeSpan.FromMilliseconds(500)));
    }

    private Task<McpPipeReply> SendAsync(McpPipeRequest request, TimeSpan? connect = null) =>
        SendLineAsync(JsonSerializer.Serialize(request, McpPipe.Json), connect);

    private async Task<McpPipeReply> SendLineAsync(string line, TimeSpan? connect = null)
    {
        await using var pipe = new NamedPipeClientStream(".", _name, PipeDirection.InOut, PipeOptions.Asynchronous);
        using (var connecting = new CancellationTokenSource(connect ?? TimeSpan.FromSeconds(10)))
        {
            await pipe.ConnectAsync(connecting.Token);
        }

        Assert.True(McpPipe.OwnedByThisUser(pipe));

        await pipe.WriteAsync(Encoding.UTF8.GetBytes(line + "\n"));
        await pipe.FlushAsync();
        using var reader = new StreamReader(pipe, Encoding.UTF8, false, 1024, leaveOpen: true);
        using var answering = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        return JsonSerializer.Deserialize<McpPipeReply>((await reader.ReadLineAsync(answering.Token))!, McpPipe.Json)!;
    }

    [Fact]
    public async Task A_caller_that_sends_nothing_is_let_go_and_the_pipe_keeps_answering()
    {
        using var host = new McpPipeHost(_name, _ => new McpPipeReply(McpPipe.Version, true, "{}"), _ => { }) { CallTimeout = TimeSpan.FromMilliseconds(200) };
        host.Listen(true);

        // More silent callers than the pipe has ends, one after another, so every end has timed one out.
        for (var i = 0; i < 6; i++)
        {
            await using var silent = new NamedPipeClientStream(".", _name, PipeDirection.InOut, PipeOptions.Asynchronous);
            using (var connecting = new CancellationTokenSource(TimeSpan.FromSeconds(10)))
            {
                await silent.ConnectAsync(connecting.Token);
            }

            // Let go, the caller's end reads as closed.
            using var waiting = new CancellationTokenSource(TimeSpan.FromSeconds(10));
            try
            {
                Assert.Equal(0, await silent.ReadAsync(new byte[1], waiting.Token));
            }
            catch (IOException)
            {
                // A broken pipe says the same.
            }
        }

        Assert.True((await SendAsync(new McpPipeRequest(McpPipe.Version, "list_todo"))).Ok);
    }
}
