using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Waypoint.Core.Budget.Teller;

/// <summary>What Teller Connect hands back once a bank is linked. The access token is a secret.</summary>
public sealed record TellerEnrollment(string AccessToken, string EnrollmentId, string Institution)
{
    /// <summary>Kept short, so a record printed by mistake never shows the token.</summary>
    public override string ToString() => $"Teller enrollment {EnrollmentId} at {Institution}";
}

public enum TellerConnectEnd
{
    Linked,

    /// <summary>The person closed Teller Connect without linking a bank.</summary>
    Closed,

    /// <summary>Teller Connect itself didn't load, or said it couldn't go on.</summary>
    Failed,

    /// <summary>Nothing came back in time, so the page stopped listening.</summary>
    TimedOut,

    /// <summary>Waypoint stopped it, such as when it was closing.</summary>
    Stopped,
}

/// <summary>How linking ended. Detail is what the page said when Connect failed, with nothing secret in it.</summary>
public sealed record TellerConnectResult(TellerConnectEnd End, TellerEnrollment? Enrollment = null, string? Detail = null);

/// <summary>
/// The small page Teller Connect runs in, in the person's own browser. It's served only on this PC's loopback
/// address, on a port picked at random, and only under a one-time random token. The page loads Teller's connect.js
/// with the person's application ID, and sends the enrollment back here once a bank is linked. The first answer
/// ends it, the listener closes, and nothing more is taken.
/// </summary>
public sealed class TellerConnectServer : IAsyncDisposable
{
    public static readonly TimeSpan Limit = TimeSpan.FromMinutes(20);

    private const int MaxHeadBytes = 16 * 1024;
    private const int MaxBodyBytes = 64 * 1024;

    private readonly TcpListener _listener;
    private readonly TcpListener? _listenerV6;
    private readonly CancellationTokenSource _stop = new();
    private readonly TaskCompletionSource<TellerConnectResult> _result = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly TellerConnectHandler _handler;
    private readonly Task _accepting;

    private TellerConnectServer(TcpListener listener, TcpListener? listenerV6, TellerConnectHandler handler, TimeSpan limit)
    {
        _listener = listener;
        _listenerV6 = listenerV6;
        _handler = handler;
        // Off the caller's thread, so a window thread that's busy, or waiting, never holds up the browser's requests.
        _accepting = Task.WhenAll(new[] { listener, listenerV6 }.OfType<TcpListener>().Select(each => Task.Run(() => AcceptAsync(each))));
        _ = Task.Delay(limit, _stop.Token).ContinueWith(_ => Finish(new TellerConnectResult(TellerConnectEnd.TimedOut)), TaskContinuationOptions.OnlyOnRanToCompletion);
    }

    /// <summary>
    /// Starts listening on 127.0.0.1 at a random free port, and on ::1 at the same port when it's free, so
    /// http://localhost works too whichever address the browser tries first.
    /// </summary>
    /// <param name="enrollmentId">Set for Link again, so Connect goes straight to the bank's login.</param>
    public static TellerConnectServer Start(string applicationId, string? enrollmentId, TimeSpan? limit = null, string environment = "development")
    {
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        TcpListener? listenerV6 = null;
        try
        {
            listenerV6 = new TcpListener(IPAddress.IPv6Loopback, port);
            listenerV6.Start();
        }
        catch (SocketException)
        {
            // No IPv6 loopback here, or the port is taken on it. Browsers fall back to 127.0.0.1 for localhost.
            listenerV6 = null;
        }

        var token = Convert.ToHexString(RandomNumberGenerator.GetBytes(24)).ToLowerInvariant();
        return new TellerConnectServer(listener, listenerV6, new TellerConnectHandler(port, token, applicationId, enrollmentId, environment), limit ?? Limit);
    }

    public int Port => _handler.Port;

    /// <summary>The page's address on 127.0.0.1, with its one-time token.</summary>
    public Uri Address => new($"http://127.0.0.1:{Port}/connect/{_handler.Token}");

    /// <summary>The same page on localhost, in case Teller only takes that name.</summary>
    public Uri LocalhostAddress => new($"http://localhost:{Port}/connect/{_handler.Token}");

    /// <summary>Finishes once, when a bank is linked, Connect is closed or fails, time runs out, or it's stopped.</summary>
    public Task<TellerConnectResult> Result => _result.Task;

    /// <summary>Whether the listener is still taking connections.</summary>
    public bool IsListening => !_stop.IsCancellationRequested;

    private void Finish(TellerConnectResult result)
    {
        if (_result.TrySetResult(result))
        {
            _stop.Cancel();
            _listener.Stop();
            _listenerV6?.Stop();
        }
    }

    private async Task AcceptAsync(TcpListener listener)
    {
        while (!_stop.IsCancellationRequested)
        {
            TcpClient client;
            try
            {
                client = await listener.AcceptTcpClientAsync(_stop.Token).ConfigureAwait(false);
            }
            // Stopped before this loop got going, the listener says it was never started (InvalidOperationException).
            catch (Exception exception) when (exception is OperationCanceledException or ObjectDisposedException or SocketException or InvalidOperationException)
            {
                return;
            }

            _ = Task.Run(() => ServeAsync(client));
        }
    }

    private async Task ServeAsync(TcpClient client)
    {
        using (client)
        {
            await ServeAsync(client.GetStream()).ConfigureAwait(false);
        }
    }

    /// <summary>One request on one connection, and its answer.</summary>
    internal async Task ServeAsync(Stream stream)
    {
        try
        {
            using var timeout = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
            timeout.CancelAfter(TimeSpan.FromSeconds(30));
            var request = await ReadRequestAsync(stream, timeout.Token).ConfigureAwait(false);
            var response = request is null ? TellerConnectHandler.BadRequest : _handler.Handle(request);

            // Kept before the answer goes out, since the handler has already used the token up: a browser that's gone
            // by then can't lose the enrollment.
            if (response.Ends is { } end)
            {
                Finish(end);
            }

            await WriteAsync(stream, response, CancellationToken.None).ConfigureAwait(false);
        }
        catch (Exception exception) when (exception is IOException or SocketException or OperationCanceledException or ObjectDisposedException)
        {
            // A browser that went away mid-request. The page can simply try again.
        }
    }

    private static async Task<TellerRequest?> ReadRequestAsync(Stream stream, CancellationToken cancellationToken)
    {
        var buffer = new byte[MaxHeadBytes + MaxBodyBytes];
        var read = 0;
        var headEnd = -1;
        while (headEnd < 0)
        {
            if (read >= MaxHeadBytes)
            {
                return null;
            }

            var count = await stream.ReadAsync(buffer.AsMemory(read, MaxHeadBytes - read), cancellationToken).ConfigureAwait(false);
            if (count == 0)
            {
                return null;
            }

            read += count;
            headEnd = buffer.AsSpan(0, read).IndexOf("\r\n\r\n"u8);
        }

        var head = Encoding.ASCII.GetString(buffer, 0, headEnd).Split("\r\n");
        var first = head[0].Split(' ');
        if (first.Length < 3)
        {
            return null;
        }

        var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (var line in head.Skip(1))
        {
            var colon = line.IndexOf(':');
            if (colon > 0)
            {
                headers[line[..colon].Trim()] = line[(colon + 1)..].Trim();
            }
        }

        var length = headers.TryGetValue("Content-Length", out var text) && int.TryParse(text, out var parsed) ? parsed : 0;
        if (length is < 0 or > MaxBodyBytes)
        {
            return null;
        }

        var bodyStart = headEnd + 4;
        while (read - bodyStart < length)
        {
            var count = await stream.ReadAsync(buffer.AsMemory(read, bodyStart + length - read), cancellationToken).ConfigureAwait(false);
            if (count == 0)
            {
                return null;
            }

            read += count;
        }

        return new TellerRequest(
            first[0],
            first[1],
            headers.GetValueOrDefault("Host"),
            headers.GetValueOrDefault("Origin"),
            Encoding.UTF8.GetString(buffer, bodyStart, length));
    }

    private static async Task WriteAsync(Stream stream, TellerResponse response, CancellationToken cancellationToken)
    {
        var body = Encoding.UTF8.GetBytes(response.Body);
        var head = new StringBuilder()
            .Append($"HTTP/1.1 {response.Status} {Reason(response.Status)}\r\n")
            .Append($"Content-Type: {response.ContentType}\r\n")
            .Append($"Content-Length: {body.Length}\r\n")
            .Append("Cache-Control: no-store\r\n")
            // The token is in the page's address, so it's never sent on to Teller's script host as a referrer.
            .Append("Referrer-Policy: no-referrer\r\n")
            .Append("X-Content-Type-Options: nosniff\r\n")
            .Append("Connection: close\r\n\r\n")
            .ToString();
        await stream.WriteAsync(Encoding.ASCII.GetBytes(head), cancellationToken).ConfigureAwait(false);
        await stream.WriteAsync(body, cancellationToken).ConfigureAwait(false);
        await stream.FlushAsync(cancellationToken).ConfigureAwait(false);
    }

    private static string Reason(int status) => status switch
    {
        200 => "OK",
        400 => "Bad Request",
        403 => "Forbidden",
        404 => "Not Found",
        405 => "Method Not Allowed",
        410 => "Gone",
        _ => "Error",
    };

    /// <summary>Stops listening, if it hasn't already, and ends it as stopped.</summary>
    public async ValueTask DisposeAsync()
    {
        Finish(new TellerConnectResult(TellerConnectEnd.Stopped));
        await _accepting.ConfigureAwait(false);
        _stop.Dispose();
    }
}

/// <summary>A request to the connect page, as much of it as the page needs.</summary>
public sealed record TellerRequest(string Method, string Path, string? Host, string? Origin, string Body);

/// <summary>What the page answers. Ends is set when this answer finishes linking.</summary>
public sealed record TellerResponse(int Status, string ContentType, string Body, TellerConnectResult? Ends = null);

/// <summary>
/// The connect page's rules, apart from the sockets, so they can be tested on their own. Only requests addressed to
/// this PC's loopback names, at this port, under the one-time token are answered. The enrollment is taken once.
/// </summary>
public sealed class TellerConnectHandler(int port, string token, string applicationId, string? enrollmentId, string environment = "development")
{
    private const string Json = "application/json; charset=utf-8";
    private const string Text = "text/plain; charset=utf-8";

    private int _finished;

    public int Port { get; } = port;

    public string Token { get; } = token;

    /// <summary>Whether an answer has already been taken, so nothing more will be.</summary>
    public bool Finished => Volatile.Read(ref _finished) == 1;

    internal static readonly TellerResponse BadRequest = new(400, Text, "Bad request");

    private static readonly TellerResponse NotFound = new(404, Text, "Not found");

    public TellerResponse Handle(TellerRequest request)
    {
        // Another site's page can't reach in by pointing a name of its own at 127.0.0.1, or post here from elsewhere.
        if (!IsOwnHost(request.Host) || (request.Origin is { } origin && !IsOwnOrigin(origin)))
        {
            return new TellerResponse(403, Text, "Forbidden");
        }

        var path = request.Path.Split('?')[0];
        var parts = path.Trim('/').Split('/');
        if (parts.Length != 2 || !SameToken(parts[1]))
        {
            return NotFound;
        }

        return (request.Method.ToUpperInvariant(), parts[0]) switch
        {
            ("GET", "connect") => Finished ? Done("This link was already used. Go back to Waypoint to start again.") : new TellerResponse(200, "text/html; charset=utf-8", Page()),
            ("POST", "done") => Take(() => Enrollment(request.Body) is { } enrollment
                ? new TellerConnectResult(TellerConnectEnd.Linked, enrollment)
                : null),
            ("POST", "exit") => Take(() => new TellerConnectResult(TellerConnectEnd.Closed)),
            ("POST", "failed") => Take(() => new TellerConnectResult(TellerConnectEnd.Failed, Detail: Short(request.Body))),
            ("GET" or "POST", "done" or "exit" or "failed" or "connect") => new TellerResponse(405, Text, "Method not allowed"),
            _ => NotFound,
        };
    }

    private static TellerResponse Done(string text) => new(410, Text, text);

    /// <summary>The first answer is taken. Any after it is turned away, so the token works once.</summary>
    private TellerResponse Take(Func<TellerConnectResult?> read)
    {
        if (Finished)
        {
            return Done("Already done.");
        }

        if (read() is not { } result)
        {
            return BadRequest;
        }

        if (Interlocked.Exchange(ref _finished, 1) == 1)
        {
            return Done("Already done.");
        }

        return new TellerResponse(200, Json, "{\"ok\":true}", result);
    }

    private bool IsOwnHost(string? host) =>
        host is not null && new[] { $"127.0.0.1:{Port}", $"localhost:{Port}", $"[::1]:{Port}" }.Contains(host.Trim(), StringComparer.OrdinalIgnoreCase);

    private bool IsOwnOrigin(string origin) =>
        new[] { $"http://127.0.0.1:{Port}", $"http://localhost:{Port}", $"http://[::1]:{Port}" }.Contains(origin.Trim(), StringComparer.OrdinalIgnoreCase);

    private bool SameToken(string given) =>
        CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(given), Encoding.ASCII.GetBytes(Token));

    /// <summary>The enrollment Teller Connect gave the page's onSuccess, or null when it isn't one.</summary>
    public static TellerEnrollment? Enrollment(string body)
    {
        try
        {
            using var document = JsonDocument.Parse(body);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object
                || !root.TryGetProperty("accessToken", out var token) || token.ValueKind != JsonValueKind.String || token.GetString() is not { Length: > 0 } accessToken
                || !root.TryGetProperty("enrollment", out var enrollment) || enrollment.ValueKind != JsonValueKind.Object
                || !enrollment.TryGetProperty("id", out var id) || id.ValueKind != JsonValueKind.String || id.GetString() is not { Length: > 0 } enrollmentId)
            {
                return null;
            }

            var institution = enrollment.TryGetProperty("institution", out var found) && found.ValueKind == JsonValueKind.Object
                && found.TryGetProperty("name", out var name) && name.ValueKind == JsonValueKind.String && name.GetString() is { Length: > 0 } named
                ? named
                : "Your bank";
            return new TellerEnrollment(accessToken, enrollmentId, institution.Trim());
        }
        catch (JsonException)
        {
            return null;
        }
    }

    private static string? Short(string text)
    {
        var trimmed = text.Trim();
        return trimmed.Length == 0 ? null : trimmed.Length > 200 ? trimmed[..200] : trimmed;
    }

    /// <summary>The page. Its values go in as JSON, so nothing in them can end the script early.</summary>
    public string Page()
    {
        var options = JsonSerializer.Serialize(new { applicationId, environment, enrollmentId, token = Token });
        return $$"""
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="utf-8">
            <meta name="referrer" content="no-referrer">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Link a bank to Waypoint</title>
            <style>
              body { margin: 0; background: #121212; color: #ffffff; font: 15px/1.5 "Segoe UI", system-ui, sans-serif; }
              main { max-width: 520px; margin: 12vh auto; padding: 0 24px; }
              h1 { font-size: 22px; font-weight: 600; margin: 0 0 12px; }
              p { color: #b8b8b8; margin: 0 0 16px; }
              button { background: #d0d0d0; color: #000000; border: 0; border-radius: 4px; padding: 8px 18px; font: inherit; cursor: pointer; }
            </style>
            </head>
            <body>
            <main>
              <h1 id="title">Link a bank to Waypoint</h1>
              <p id="note">Teller Connect opens here. Pick your bank and log in. Your login goes to Teller and your bank, not to Waypoint.</p>
              <button id="open" type="button">Open Teller Connect</button>
            </main>
            <script>
              const options = {{options}};
              const title = document.getElementById("title");
              const note = document.getElementById("note");
              const button = document.getElementById("open");
              let sent = false;
              function send(what, body) {
                if (sent) return Promise.resolve();
                sent = true;
                button.hidden = true;
                return fetch("/" + what + "/" + options.token, { method: "POST", headers: { "Content-Type": "application/json" }, body: body || "" });
              }
              function say(heading, text) { title.textContent = heading; note.textContent = text; }
            </script>
            <script src="https://cdn.teller.io/connect/connect.js"></script>
            <script>
              if (typeof TellerConnect === "undefined") {
                say("Teller Connect didn't load", "Check that this PC is online, then go back to Waypoint and choose the link button again.");
                send("failed", "connect.js didn't load");
              } else {
                const setup = {
                  applicationId: options.applicationId,
                  environment: options.environment,
                  products: ["transactions", "balance"],
                  selectAccount: "disabled",
                  onSuccess: function (enrollment) {
                    say("Linking", "Handing it to Waypoint. Keep this tab open for a moment.");
                    send("done", JSON.stringify(enrollment)).then(function (response) {
                      if (!response || !response.ok) throw new Error("not taken");
                      say("Linked", "Waypoint has it. You can close this tab and go back to Waypoint.");
                    }).catch(function () {
                      say("Waypoint didn't get it", "Go back to Waypoint and choose the link button again.");
                    });
                  },
                  onExit: function () {
                    say("Closed", "No bank was linked. You can close this tab.");
                    send("exit");
                  },
                  onFailure: function (failure) {
                    say("Teller Connect stopped", "Go back to Waypoint to see what to do next.");
                    send("failed", (failure && (failure.code || failure.message)) || "failed");
                  }
                };
                if (options.enrollmentId) setup.enrollmentId = options.enrollmentId;
                const connect = TellerConnect.setup(setup);
                button.addEventListener("click", function () { connect.open(); });
                connect.open();
              }
            </script>
            </body>
            </html>
            """;
    }
}
