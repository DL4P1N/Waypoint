using System.Globalization;
using System.Net.Http.Headers;
using System.Text.Json;
using Waypoint.Core.Data;

namespace Waypoint.Core.Email;

/// <summary>The app registration's ID. This isn't a secret, and sign-in happens on Microsoft's own page.</summary>
public sealed record OutlookSettings(string ClientId);

public sealed record DeviceCode(string UserCode, string VerificationUri, string Code, int IntervalSeconds, int ExpiresSeconds);

/// <summary>
/// Microsoft turned the sign-in down for a reason trying again won't fix, most often a setting of the app registered
/// in Azure. The message is ready to show, and says what to change when that's known.
/// </summary>
public sealed class EmailSignInException(string message) : Exception(message);

/// <summary>Keeps the sign-in between runs. The app encrypts it, so Core never touches the disk for it.</summary>
public interface ITokenStore
{
    string? Load();

    void Save(string token);

    /// <summary>Forgets the sign-in. A blank one is read as none, and a store with a file takes the file away.</summary>
    void Clear() => Save("");
}

public enum MailCheckOutcome
{
    /// <summary>The mailbox was read, though <see cref="OutlookMail.LastError"/> may name an email that was skipped.</summary>
    Read,

    /// <summary>Nobody has signed in, or email was disconnected.</summary>
    NotSignedIn,

    /// <summary>Microsoft no longer takes the kept sign-in.</summary>
    SignInEnded,

    /// <summary>Another check was already going, so this one did nothing and knows nothing of how that one goes.</summary>
    AlreadyChecking,

    /// <summary>The mailbox couldn't be read. <see cref="OutlookMail.LastError"/> says why.</summary>
    Failed,
}

/// <summary>What one check did. More means there was too much new mail for one check, and the next one carries on.</summary>
public sealed record MailCheck(MailCheckOutcome Outcome, int Read = 0, bool More = false);

/// <summary>
/// Reads the inbox with read-only access, only to notice a reply from someone a task is waiting on. No password is
/// seen or stored, and only who sent a message and its subject are used. Money is never read from email: bank sync
/// and bank files bring it in.
/// </summary>
public sealed class OutlookMail(HttpClient http, WaypointDatabase database, OutlookSettings settings, ITokenStore tokens)
{
    private const string LoginBase = "https://login.microsoftonline.com/consumers/oauth2/v2.0";
    private const string MailHost = "graph.microsoft.com";
    private const string MailPath = "/v1.0/me/";
    private const string MessagesUrl = $"https://{MailHost}{MailPath}mailFolders/inbox/messages";
    private const string Scope = "Mail.Read offline_access";
    private const string LastMailKey = "outlook_last_received";
    private const string SeenMailKey = "outlook_seen_at_last";

    /// <summary>The waits this has started reading for, so mail from before one that's new here is looked at once.</summary>
    private const string KnownWaitsKey = "outlook_waits_known";

    /// <summary>
    /// Whether Microsoft turned the kept sign-in down. The sign-in itself is in a file of its own, so a restored
    /// backup keeps the value from before the restore.
    /// </summary>
    internal const string SignedOutKey = "outlook_signed_out";

    private const int FirstLookBackDays = 7;

    /// <summary>The furthest back mail is read for a wait that started before it got here.</summary>
    private const int LongestLookBackDays = 14;

    private const int PageSize = 50;

    /// <summary>The most pages read in one check, so a huge backlog is spread over a few of them.</summary>
    private const int MaxPages = 20;

    private readonly SemaphoreSlim _polling = new(1, 1);
    private CancellationTokenSource _disconnecting = new();

    public string? LastError { get; private set; }

    /// <summary>Signed in, with a sign-in Microsoft still takes.</summary>
    public bool IsConnected => HasSignIn && !NeedsSignIn;

    /// <summary>A sign-in is kept on this PC, whether or not Microsoft still takes it.</summary>
    public bool HasSignIn => SignIn is not null;

    private string? SignIn => tokens.Load() is { Length: > 0 } token ? token : null;

    /// <summary>
    /// Microsoft turned the kept sign-in down, as when it expires or the password changes, so it has to be done
    /// again. Kept in the database, so it still shows after a restart, and cleared by signing in.
    /// </summary>
    public bool NeedsSignIn => HasSignIn && database.GetPreference(SignedOutKey) == "1";

    /// <summary>
    /// Asks Microsoft for a code to sign in with. Throws <see cref="EmailSignInException"/> when Microsoft turns the
    /// app itself down, which is how a registration with the wrong account types or an unknown app ID shows.
    /// </summary>
    public async Task<DeviceCode> BeginSignInAsync(CancellationToken cancellationToken = default)
    {
        using var document = await PostFormAsync($"{LoginBase}/devicecode", new() { ["client_id"] = settings.ClientId, ["scope"] = Scope }, cancellationToken, allowErrors: true);
        var root = document.RootElement;
        if (Text(root, "error") is not null)
        {
            throw new EmailSignInException(SignInProblem(Text(root, "error_description")));
        }

        return new DeviceCode(
            root.GetProperty("user_code").GetString()!,
            root.GetProperty("verification_uri").GetString()!,
            root.GetProperty("device_code").GetString()!,
            root.GetProperty("interval").GetInt32(),
            root.GetProperty("expires_in").GetInt32());
    }

    /// <summary>
    /// Waits for the user to approve on Microsoft's page. Returns false if they said no or it ran out of time. A try
    /// that doesn't get through, as when the Wi-Fi drops for a moment, is made again until the code runs out. Throws
    /// <see cref="EmailSignInException"/> when Microsoft turns it down for another reason, such as public client
    /// flows left off in the app's registration, which only shows once the code has been entered.
    /// </summary>
    public async Task<bool> FinishSignInAsync(DeviceCode code, CancellationToken cancellationToken = default)
    {
        var deadline = DateTime.UtcNow.AddSeconds(code.ExpiresSeconds);
        while (DateTime.UtcNow < deadline)
        {
            await Task.Delay(TimeSpan.FromSeconds(code.IntervalSeconds), cancellationToken);
            JsonDocument answer;
            try
            {
                answer = await PostFormAsync($"{LoginBase}/token", new()
                {
                    ["grant_type"] = "urn:ietf:params:oauth:grant-type:device_code",
                    ["client_id"] = settings.ClientId,
                    ["device_code"] = code.Code,
                }, cancellationToken, allowErrors: true);
            }
            catch (Exception exception) when (exception is HttpRequestException or TaskCanceledException or JsonException && !cancellationToken.IsCancellationRequested)
            {
                continue;
            }

            using var document = answer;
            if (document.RootElement.TryGetProperty("refresh_token", out var refresh))
            {
                // Cleared first, so a new sign-in can never be kept with the old one's signed-out mark still on it.
                database.SetPreference(SignedOutKey, "");
                tokens.Save(refresh.GetString()!);
                return true;
            }

            switch (Text(document.RootElement, "error"))
            {
                case "authorization_pending" or "slow_down":
                    continue;
                case "authorization_declined" or "expired_token" or "bad_verification_code" or null:
                    return false;
                default:
                    throw new EmailSignInException(SignInProblem(Text(document.RootElement, "error_description")));
            }
        }

        return false;
    }

    /// <summary>
    /// Why Microsoft turned a sign-in down, in words that say what to change. Its own first line otherwise, without
    /// the trace lines it adds. Sign-in here goes to Microsoft's personal-accounts address, so the app registered in
    /// Azure has to take personal accounts, and signing in with a code needs public client flows allowed.
    /// </summary>
    public static string SignInProblem(string? description)
    {
        var said = (description ?? "").Split('\r', '\n')[0].Trim();
        return said switch
        {
            _ when said.Contains("/consumers", StringComparison.OrdinalIgnoreCase) => NeedsPersonalAccounts,
            _ when said.Contains("AADSTS7000218", StringComparison.OrdinalIgnoreCase) || said.Contains("client_secret", StringComparison.OrdinalIgnoreCase) => NeedsPublicClientFlows,
            _ when said.Contains("AADSTS700016", StringComparison.OrdinalIgnoreCase) => UnknownAppId,
            "" => "Microsoft turned the sign-in down without saying why.",
            _ => $"Microsoft said: {said}",
        };
    }

    /// <summary>Reads what came in since last time and notices replies. Returns how many messages were read.</summary>
    public async Task<int> PollAsync(CancellationToken cancellationToken = default) => (await CheckAsync(cancellationToken)).Read;

    /// <summary>The same as <see cref="PollAsync"/>, saying what came of it.</summary>
    public async Task<MailCheck> CheckAsync(CancellationToken cancellationToken = default)
    {
        // A sign-in Microsoft turned down isn't tried again until it's done afresh.
        if (!HasSignIn)
        {
            return new MailCheck(MailCheckOutcome.NotSignedIn);
        }

        if (NeedsSignIn)
        {
            return new MailCheck(MailCheckOutcome.SignInEnded);
        }

        if (!await _polling.WaitAsync(0, cancellationToken))
        {
            return new MailCheck(MailCheckOutcome.AlreadyChecking);
        }

        var read = 0;
        try
        {
            using var stop = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, _disconnecting.Token);
            if (SignIn is not { } refreshToken)
            {
                return new MailCheck(MailCheckOutcome.NotSignedIn);
            }

            using var tokenDocument = await PostFormAsync($"{LoginBase}/token", new()
            {
                ["grant_type"] = "refresh_token",
                ["client_id"] = settings.ClientId,
                ["refresh_token"] = refreshToken,
                ["scope"] = Scope,
            }, stop.Token, allowErrors: true);
            var tokenRoot = tokenDocument.RootElement;
            if (Text(tokenRoot, "error") is { } error)
            {
                // An expired or withdrawn sign-in shows as needing sign-in, not as connected. Anything else is a
                // problem with this try, and the next one goes ahead as usual.
                if (error is "invalid_grant" or "interaction_required")
                {
                    database.SetPreference(SignedOutKey, "1");
                    LastError = SignInEnded;
                    return new MailCheck(MailCheckOutcome.SignInEnded);
                }

                throw new HttpRequestException(Text(tokenRoot, "error_description") ?? $"Microsoft sign-in said {error}.");
            }

            tokens.Save(Text(tokenRoot, "refresh_token") ?? throw new HttpRequestException("Microsoft sign-in sent no token."));
            var accessToken = Text(tokenRoot, "access_token") ?? throw new HttpRequestException("Microsoft sign-in sent no token.");

            var since = StartReading(DateTimeOffset.UtcNow);
            var filter = Uri.EscapeDataString($"receivedDateTime gt {since}");
            var url = $"{MessagesUrl}?$select=id,subject,from,receivedDateTime&$orderby=receivedDateTime&$top={PageSize}&$filter={filter}";

            // Graph gives whole seconds but filters on the full time, so the last message comes back
            // every poll until a newer one arrives. The ones already read at that second are skipped.
            var seen = (database.GetPreference(SeenMailKey) ?? "").Split('\n', StringSplitOptions.RemoveEmptyEntries).ToHashSet();
            string? problem = null;
            var more = false;
            for (var page = 1; ; page++)
            {
                using var document = await GetPageAsync(url, accessToken, stop.Token);
                foreach (var message in document.RootElement.GetProperty("value").EnumerateArray())
                {
                    // One without an ID or time can't be marked as read, so it's passed over rather than stopping the rest.
                    if (Text(message, "id") is not { } id || Text(message, "receivedDateTime") is not { } received
                        || !DateTimeOffset.TryParse(received, CultureInfo.InvariantCulture, DateTimeStyles.None, out var receivedAt))
                    {
                        problem = UnreadableEmail;
                        continue;
                    }

                    if (seen.Contains(id))
                    {
                        continue;
                    }

                    // One email that can't be read doesn't stop the ones after it, and the read mark still moves past it,
                    // so it isn't read again every few minutes. Trouble saving is different: the round stops there, and
                    // the email is read again next time.
                    try
                    {
                        Read(message, receivedAt.ToLocalTime());
                        read++;
                    }
                    catch (Exception exception) when (exception is not (OperationCanceledException or Microsoft.Data.Sqlite.SqliteException))
                    {
                        problem = UnreadableEmail;
                    }

                    if (received != since)
                    {
                        seen.Clear();
                        since = received;
                    }

                    seen.Add(id);

                    // Both together, so the time read to and the messages already read at that time always agree.
                    database.SetPreferences((LastMailKey, received), (SeenMailKey, string.Join('\n', seen)));
                }

                if (Text(document.RootElement, "@odata.nextLink") is not { } next)
                {
                    break;
                }

                if (!IsMailPage(next))
                {
                    problem = OddNextPage;
                    break;
                }

                if (page == MaxPages)
                {
                    more = true;
                    break;
                }

                url = next;
            }

            LastError = problem;
            return new MailCheck(MailCheckOutcome.Read, read, more);
        }
        catch (OperationCanceledException) when (_disconnecting.IsCancellationRequested && !cancellationToken.IsCancellationRequested)
        {
            return new MailCheck(MailCheckOutcome.NotSignedIn, read);
        }
        catch (Exception exception) when (exception is not OperationCanceledException || !cancellationToken.IsCancellationRequested)
        {
            LastError = exception.Message;
            return new MailCheck(MailCheckOutcome.Failed, read);
        }
        finally
        {
            _polling.Release();
        }
    }

    /// <summary>
    /// Takes the sign-in off this PC, with how far the mailbox was read, so another mailbox can be connected afresh. A
    /// check that's going is stopped first, since it would save the sign-in again. Replies already noticed stay.
    /// </summary>
    public async Task DisconnectAsync()
    {
        _disconnecting.Cancel();
        await _polling.WaitAsync();
        try
        {
            tokens.Clear();
            foreach (var key in new[] { SignedOutKey, LastMailKey, SeenMailKey, KnownWaitsKey })
            {
                database.DeletePreference(key);
            }

            LastError = null;
        }
        finally
        {
            _disconnecting = new CancellationTokenSource();
            _polling.Release();
        }
    }

    /// <summary>
    /// The time to read from: where the last check got to. A wait can start before it gets here, as when it's marked on
    /// the phone and synced later, or typed while the sorter was down. Then the mark goes back to when that wait
    /// started, once, so a reply that was already read past is still found. No further back than two weeks.
    /// </summary>
    private string StartReading(DateTimeOffset now)
    {
        var waits = database.GetWaitStarts();
        var known = (database.GetPreference(KnownWaitsKey) ?? "").Split('\n', StringSplitOptions.RemoveEmptyEntries).ToHashSet();
        var allKnown = string.Join('\n', waits.Select(wait => wait.Key));
        var mark = database.GetPreference(LastMailKey);
        if (string.IsNullOrEmpty(mark))
        {
            database.SetPreference(KnownWaitsKey, allKnown);
            return Stamp(EarliestStart(waits, now) is { } first && first < now.AddDays(-FirstLookBackDays) ? first : now.AddDays(-FirstLookBackDays));
        }

        // From a version that didn't keep this. The waits here have had their mail read, and one put off with Still
        // waiting mustn't have its old reply found again, so they're taken as read up to now.
        if (database.GetPreference(KnownWaitsKey) is null)
        {
            if (DateTimeOffset.TryParse(mark, CultureInfo.InvariantCulture, DateTimeStyles.None, out var readTo))
            {
                database.TakeWaitsAsHeard(readTo.LocalDateTime);
            }

            database.SetPreference(KnownWaitsKey, allKnown);
            return mark;
        }

        if (EarliestStart(waits.Where(wait => !known.Contains(wait.Key)), now) is { } start
            && DateTimeOffset.TryParse(mark, CultureInfo.InvariantCulture, DateTimeStyles.None, out var last) && start < last)
        {
            mark = Stamp(start);
            database.SetPreferences((LastMailKey, mark), (SeenMailKey, ""), (KnownWaitsKey, allKnown));
        }
        else if (!known.SetEquals(waits.Select(wait => wait.Key)))
        {
            database.SetPreference(KnownWaitsKey, allKnown);
        }

        return mark;
    }

    /// <summary>When the earliest of the waits still to be answered started, or two weeks ago if that's later. Null with none.</summary>
    private static DateTimeOffset? EarliestStart(IEnumerable<WaitStart> waits, DateTimeOffset now)
    {
        var starts = waits.Where(wait => wait.Unanswered).Select(wait => new DateTimeOffset(DateTime.SpecifyKind(wait.Since, DateTimeKind.Local))).ToList();
        if (starts.Count == 0)
        {
            return null;
        }

        var furthest = now.AddDays(-LongestLookBackDays);
        return starts.Min() is var first && first > furthest ? first : furthest;
    }

    private static string Stamp(DateTimeOffset time) => time.UtcDateTime.ToString("yyyy-MM-ddTHH:mm:ssZ", CultureInfo.InvariantCulture);

    /// <summary>The access token only ever goes to Microsoft's mail address, so a next page anywhere else isn't followed.</summary>
    private static bool IsMailPage(string next) =>
        Uri.TryCreate(next, UriKind.Absolute, out var uri)
        && uri.Scheme == Uri.UriSchemeHttps
        && uri.Host == MailHost
        && uri.IsDefaultPort
        && uri.UserInfo.Length == 0
        && uri.AbsolutePath.StartsWith(MailPath, StringComparison.OrdinalIgnoreCase);

    private async Task<JsonDocument> GetPageAsync(string url, string accessToken, CancellationToken cancellationToken)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, url);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", accessToken);
        using var response = await http.SendAsync(request, cancellationToken);
        response.EnsureSuccessStatusCode();
        return JsonDocument.Parse(await response.Content.ReadAsStringAsync(cancellationToken));
    }

    /// <summary>Said when Microsoft no longer takes the kept sign-in.</summary>
    public const string SignInEnded = "Microsoft ended the sign-in, so email needs to be connected again.";

    /// <summary>The app is registered for one organization, or for work and school accounts only. Sign-in here is for personal mailboxes.</summary>
    public const string NeedsPersonalAccounts =
        "The app registered in Azure doesn't take personal Microsoft accounts. Set its supported account types to personal accounts, then try Connect email again.";

    /// <summary>Signing in with a code is a public client flow, which a new registration has turned off.</summary>
    public const string NeedsPublicClientFlows =
        "The app registered in Azure has public client flows turned off. Under Authentication, set Allow public client flows to Yes, then try Connect email again.";

    public const string UnknownAppId = "Microsoft doesn't know that app ID. Check the Email app ID on the Settings page.";

    /// <summary>Said when an email came back in a shape that couldn't be read. It's passed over, and the rest are read.</summary>
    public const string UnreadableEmail = "An email couldn't be read, so it was skipped.";

    /// <summary>Said when the next page of mail was at an address that isn't Microsoft's mail service.</summary>
    public const string OddNextPage = "Microsoft gave an address for the rest of the mail that Waypoint doesn't know, so the rest wasn't read this time.";

    /// <summary>A string found by following property names, or null when one is missing or isn't text.</summary>
    private static string? Text(JsonElement element, params string[] path)
    {
        foreach (var name in path)
        {
            if (element.ValueKind != JsonValueKind.Object || !element.TryGetProperty(name, out element))
            {
                return null;
            }
        }

        return element.ValueKind == JsonValueKind.String ? element.GetString() : null;
    }

    /// <summary>A reply from someone a task is waiting on brings that task back. Only who sent it and the subject are used.</summary>
    private void Read(JsonElement message, DateTimeOffset received)
    {
        // Mail with no sender or subject, such as a draft or a bounce, is read as blank rather than stopping here.
        var from = Text(message, "from", "emailAddress", "address") ?? "";
        var subject = Text(message, "subject") ?? "";
        var sender = Text(message, "from", "emailAddress", "name");
        database.NoticeReply(from, sender, subject, received.DateTime, DateTime.Now);
    }

    private async Task<JsonDocument> PostFormAsync(string url, Dictionary<string, string> form, CancellationToken cancellationToken, bool allowErrors = false)
    {
        using var response = await http.PostAsync(url, new FormUrlEncodedContent(form), cancellationToken);
        if (!allowErrors)
        {
            response.EnsureSuccessStatusCode();
        }

        var text = await response.Content.ReadAsStringAsync(cancellationToken);
        try
        {
            return JsonDocument.Parse(text);
        }
        catch (JsonException) when (!response.IsSuccessStatusCode)
        {
            // An error page that isn't JSON, such as from a proxy, is reported by its status instead.
            response.EnsureSuccessStatusCode();
            throw;
        }
    }
}
