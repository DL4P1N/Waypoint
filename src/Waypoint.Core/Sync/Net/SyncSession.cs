using System.Globalization;
using System.Text.Json.Nodes;

namespace Waypoint.Core.Sync.Net;

/// <summary>What the listener does with one message: answer it (or not), and whether the session ends.</summary>
/// <param name="FailedLogin">A wrong key, an unknown device or a refused pairing code, for the per-address wait.</param>
public readonly record struct SessionStep(JsonObject? Answer, bool Close, bool FailedLogin = false)
{
    public static SessionStep Reply(JsonObject answer) => new(answer, false);

    /// <summary>Closes the session without an answer: a message out of turn, or one that doesn't follow the protocol.</summary>
    public static SessionStep Drop => new(null, true);

    public static SessionStep Refuse(JsonObject refusal, bool failedLogin = false) => new(refusal, true, failedLogin);
}

/// <summary>
/// The listener's side of one session (docs/design/sync-design.md 2.3 to 2.6, 3), apart from the connection: login or pairing
/// first, then members, push, pull, ring, check and leave in any order, until bye. Anything out of turn or badly
/// formed closes the session without an answer. Answers are exactly those in sync/vectors/session/listener.json.
/// The device's membership is checked again at each message and just before a merge, so removing it ends what it can do
/// even in a session it already has open.
/// </summary>
/// <param name="admit">Asked once a hello has proved its device: whether there's room for it. Null means always.</param>
public sealed class SyncSession(SyncListenerState state, Func<string, bool>? admit = null)
{
    public const int PageRecords = 500;
    public const int PageBytes = 1024 * 1024;
    private const long DayMs = 24L * 60 * 60 * 1000;
    private const long ClockNoteMs = 2L * 60 * 1000;
    private const int MaxNameLength = 64;
    private const int MaxReminders = 100;

    private enum Stage
    {
        Start,
        Paired,
        LoggedIn,
        Left,
        Closed,
    }

    private Stage _stage = Stage.Start;
    private string? _device;

    /// <summary>The verifier the device logged in with. One that has changed since means another key is the member's now.</summary>
    private string? _verifier;
    private string? _peerEpoch;
    private bool _holdsStaging;

    /// <summary>A push or a pull was asked for, so this session is a sync and not only a login, a ring or a check.</summary>
    private bool _exchanging;

    /// <summary>The last page sent said more was to come, and the device hasn't asked for it.</summary>
    private bool _pullMore;

    /// <summary>The last page sent was the feed's last, so the device has everything from here.</summary>
    private bool _pullEnded;

    /// <summary>How many records the answer just given holds, when it's a page of a pull. Null for any other answer.</summary>
    private int? _pageOut;

    /// <summary>This session paired its device, so it counts as the device's first sync even before anything is sent.</summary>
    private bool _paired;
    private bool _saidBye;
    private int _merged;
    private int _sent;
    private long? _clockApart;
    private string? _refused;
    private bool _clockFixed;

    /// <summary>The device that logged in, once one has.</summary>
    public string? Device => _stage is Stage.LoggedIn or Stage.Left ? _device : null;

    public bool Closed => _stage == Stage.Closed;

    private long NowMs => state.Time.GetUtcNow().ToUnixTimeMilliseconds();

    /// <summary>Handles one message. After a step that closes, the session takes nothing more.</summary>
    public SessionStep Handle(JsonObject message)
    {
        if (_stage == Stage.Closed)
        {
            return SessionStep.Drop;
        }

        SessionStep step;
        _pageOut = null;
        try
        {
            step = _stage == Stage.LoggedIn && NoLongerMember() is { } why ? Refused(why) : (Text(message, "type"), _stage) switch
            {
                ("pair", Stage.Start) => Pair(message),
                ("hello", Stage.Start or Stage.Paired) => Hello(message),
                ("members", Stage.LoggedIn) => Members(message),
                ("push", Stage.LoggedIn) => Push(message),
                ("pull", Stage.LoggedIn) => Pull(message),
                ("ring", Stage.LoggedIn) => Ring(message),
                ("check", Stage.LoggedIn) => Check(message),
                ("leave", Stage.LoggedIn) => Leave(),
                ("bye", Stage.LoggedIn or Stage.Left) => Bye(),
                _ => SessionStep.Drop,
            };
        }
        catch (Exception exception) when (exception is FormatException or InvalidOperationException or NullReferenceException or KeyNotFoundException or ArgumentException)
        {
            // A message that doesn't follow the protocol.
            step = SessionStep.Drop;
        }

        if (step.Close)
        {
            End();
        }

        return step;
    }

    /// <summary>
    /// The answer just given never reached the device: writing it failed. A page of a pull that didn't arrive wasn't
    /// sent, so a last page lost this way leaves the sync cut off, not finished.
    /// </summary>
    public void AnswerLost()
    {
        if (_stage == Stage.Closed || _pageOut is not { } records)
        {
            return;
        }

        _sent -= records;
        _pullEnded = false;
        _pageOut = null;
    }

    /// <summary>
    /// Ends the session: pages staged before the last one are dropped, so the next session starts again from the same
    /// cursor. Safe to call more than once.
    /// </summary>
    public void End()
    {
        if (_stage == Stage.Closed)
        {
            return;
        }

        // A session cut off because its device was removed says so in its report.
        _refused ??= _stage == Stage.LoggedIn ? NoLongerMember() : null;
        _stage = Stage.Closed;

        // A sync that stopped partway: a push still staged, a pull with pages left, or a push with no pull after it and
        // no bye. Once the last page of a pull has gone, what's left is the device's own merge, which can take longer
        // than this side waits, so no bye is asked for then.
        var interrupted = _refused is null && (_holdsStaging || _pullMore || (_exchanging && !_pullEnded && !_saidBye));
        if (_holdsStaging && _device is not null)
        {
            state.Store.DropStaged(_device);
            state.ReleaseStaging(_device);
            _holdsStaging = false;
        }

        state.RaiseEnded(new SyncSessionReport(_device, _merged, _sent, _clockApart, _refused, _clockFixed, interrupted, OnlyAsked: !_exchanging && !_paired));
    }

    private SessionStep Pair(JsonObject message)
    {
        if (Int(message, "protocol") != SyncListenerState.Protocol)
        {
            return Refused("update", new JsonObject { ["protocol"] = SyncListenerState.Protocol });
        }

        var identity = state.Identity;
        var device = Text(message, "device");
        var deviceBytes = SyncCrypto.DeviceIdBytesOf(device);
        var verifier = Base64Url.Decode(Text(message, "verifier"), 32);
        var id = Base64Url.Decode(Text(message, "pairing"), SyncCrypto.PairingIdBytes);
        var proof = Base64Url.Decode(Text(message, "proof"), 32);
        var kind = Text(message, "kind");
        var name = Clean(Text(message, "name"));
        if (deviceBytes is null || verifier is null || id is null || proof is null || device == identity.Device
            || kind is not ("phone" or "pc" or "server") || name is null)
        {
            return SessionStep.Drop;
        }

        var group = Base64Url.Decode(identity.Group)!;
        var verifierText = Base64Url.Encode(verifier);
        var refusal = state.Pairing.Check(
            id,
            proof,
            state.Time.GetUtcNow().ToUnixTimeSeconds(),
            code => SyncCrypto.PhoneProof(code.Key, code.Id, code.Typed ? [] : group, state.Fingerprint, deviceBytes, verifier),
            device!,
            verifierText,
            out var code,
            out var again);
        if (refusal is not null)
        {
            return Refused(refusal, failedLogin: true);
        }

        if (again)
        {
            // The phone this code paired asks again, since the answer never reached it. It's answered again only
            // while it's still the member that pairing made and hasn't logged in: nothing is added or changed.
            if (identity.Members.Find(device!) is not { Removed: false } known || known.Verifier != verifierText || !identity.Unconfirmed.Contains(device!))
            {
                return Refused("used", failedLogin: true);
            }
        }
        else
        {
            // A member from now on, with its key, but not shown as paired until its first hello: the answer below may
            // never reach it, and then no phone holds this key.
            var member = new SyncMember(device!, name.Length == 0 ? "Phone" : name, kind, verifierText, [], [], null, Removed: false);
            identity = state.Update(current => current.WithUnconfirmed(member));
        }

        _stage = Stage.Paired;
        _paired = true;
        return SessionStep.Reply(new JsonObject
        {
            ["type"] = "paired",
            ["group"] = identity.Group,
            ["members"] = identity.Members.ToJson(),
            ["answer"] = Base64Url.Encode(SyncCrypto.PcAnswer(code!.Key, code.Id, code.Typed ? [] : group, state.Fingerprint, deviceBytes, verifier)),
        });
    }

    private SessionStep Hello(JsonObject message)
    {
        if (Int(message, "protocol") is not { } protocol)
        {
            return SessionStep.Drop;
        }

        if (protocol != SyncListenerState.Protocol)
        {
            return Refused("update", new JsonObject { ["protocol"] = SyncListenerState.Protocol });
        }

        var device = Text(message, "device");
        var key = Text(message, "key");
        var epoch = Text(message, "epoch");
        var clock = Long(message, "clock");
        var membersVersion = Int(message, "members_version");
        if (!SyncCrypto.IsDeviceId(device) || key is null || epoch is null || clock is null || membersVersion is null
            || message["yours"] is not JsonObject yours || Text(yours, "epoch") is null || Long(yours, "seq") is null)
        {
            return SessionStep.Drop;
        }

        var identity = state.Identity;
        var member = device == identity.Device ? null : identity.Members.Find(device!);
        if (member is { Removed: true })
        {
            return Refused("removed");
        }

        var keyBytes = Base64Url.Decode(key, SyncCrypto.DeviceKeyBytes);
        var verifier = Base64Url.Decode(member?.Verifier, 32);
        if (member is null || keyBytes is null || verifier is null || !SyncCrypto.Same(SyncCrypto.Verifier(keyBytes), verifier))
        {
            // A wrong key reads the same as an unknown device, so a guess learns nothing.
            return Refused("unknown", failedLogin: true);
        }

        // Its first login since it paired: the phone did get the answer to pair, so from here it shows as paired.
        if (identity.Unconfirmed.Contains(device!))
        {
            identity = state.Update(current => current.Confirmed(device!));
            state.RaisePaired(member);
        }

        var now = NowMs;
        var apart = Math.Abs(clock.Value - now);
        if (apart > DayMs)
        {
            return Refused("clocks", new JsonObject { ["clock"] = now });
        }

        // Every login slot is taken: closed without an answer, and the phone tries again later.
        if (admit is not null && !admit(device!))
        {
            return SessionStep.Drop;
        }

        _device = device;
        _verifier = member.Verifier;
        _peerEpoch = epoch;
        _stage = Stage.LoggedIn;
        _clockApart = apart > ClockNoteMs ? (long)Math.Round(apart / 60_000.0) : null;

        // A clock row still days ahead from when this PC's clock was wrong: stamped again before anything is sent.
        _clockFixed = state.Store.FixClockAhead(state.Time.GetUtcNow());

        // How far this device has merged the feed here. Deleted records older than 400 days go once every paired
        // device has them (2.6), so one that was away longer still hears of each delete.
        state.Store.NoteMerged(device!, new SyncCursor(Text(yours, "epoch")!, Long(yours, "seq")!.Value));
        state.Store.DropOldDeletes(state.Time.GetUtcNow(), identity.Members.Devices
            .Where(other => other.Id != identity.Device && identity.HasLoggedIn(other.Id)).Select(other => other.Id).ToList());

        var cursor = state.Store.CursorFor(device!);

        // A feed that has started over: the phone restored a backup, or its data was damaged and it began again
        // empty. It may no longer have what it sent here, so that's offered to it again, as a phone does for a PC.
        // The same when nothing here says how far its feed was merged, as after a backup was put in place of this
        // PC's data: the phone may have restored one since, and this PC can't tell.
        if (cursor?.Epoch != epoch)
        {
            state.Store.OfferAgain(device!);
        }

        var welcome = new JsonObject
        {
            ["type"] = "welcome",
            ["protocol"] = SyncListenerState.Protocol,
            ["schema"] = SyncListenerState.Schema,
            ["device"] = identity.Device,
            ["epoch"] = state.Store.Epoch,
            ["clock"] = now,
            ["yours"] = Cursor(new SyncCursor(epoch, cursor is { } known && known.Epoch == epoch ? known.Seq : 0)),
            ["members_version"] = identity.Members.Version,
            ["presence"] = PresenceJson(state.Presence.Read()),
            ["sender"] = identity.Sender,
        };
        if (membersVersion != identity.Members.Version)
        {
            welcome["members"] = identity.Members.ToJson();
        }

        return SessionStep.Reply(welcome);
    }

    /// <summary>Why the logged-in device may not go on, as its next hello would be told, or null while it's still the member that logged in.</summary>
    private string? NoLongerMember()
    {
        var member = state.Identity.Members.Find(_device!);
        return member is { Removed: true } ? "removed" : member is null || member.Verifier != _verifier ? "unknown" : null;
    }

    /// <summary>A new member list, taken only from the admin's own session, and only when it's newer.</summary>
    private SessionStep Members(JsonObject message)
    {
        var identity = state.Identity;
        if (_device != identity.Members.Admin || message["members"] is not JsonObject json)
        {
            return SessionStep.Drop;
        }

        var members = SyncMemberList.FromJson(json);
        if (members.Admin != identity.Members.Admin)
        {
            return SessionStep.Drop;
        }

        state.Update(current => members.Version > current.Members.Version ? current with { Members = members } : current);
        return SessionStep.Reply(new JsonObject { ["type"] = "ok" });
    }

    /// <summary>A page of the client's changes, staged until the last one is in, then merged in one write.</summary>
    private SessionStep Push(JsonObject message)
    {
        if (message["records"] is not JsonArray list || list.Count > PageRecords || Long(message, "through") is not { } through
            || Bool(message, "more") is not { } more)
        {
            return SessionStep.Drop;
        }

        // A record that can't be read is skipped, so one bad record can't hold back the rest of the page.
        var records = new List<SyncRecord>();
        foreach (var item in list)
        {
            if (item is JsonObject json && SyncJson.TryFromJson(json, out var record))
            {
                records.Add(record);
            }
            else
            {
                state.Log?.Invoke("Sync skipped a record from another device that can't be read.");
            }
        }

        var device = _device!;
        _exchanging = true;
        if (!_holdsStaging)
        {
            if (!state.TryTakeStaging(device))
            {
                // Another session from this device is in the middle of a push.
                return SessionStep.Drop;
            }

            _holdsStaging = true;
        }

        state.Store.Stage(device, records);
        if (more)
        {
            return SessionStep.Reply(Took(through, 0));
        }

        // Removed while this page was being read: nothing it sent is merged.
        if (NoLongerMember() is { } why)
        {
            return Refused(why);
        }

        var result = state.Store.MergeStaged(device, new SyncCursor(_peerEpoch!, through), state.Time.GetUtcNow());
        state.Store.DropStaged(device);
        state.ReleaseStaging(device);
        _holdsStaging = false;
        if (result.Refused is not null)
        {
            return Refused(result.Refused, new JsonObject { ["clock"] = NowMs });
        }

        _merged += result.Merged;
        return SessionStep.Reply(Took(through, result.Merged));
    }

    /// <summary>A page of this device's feed, leaving out what came from the asking device and hasn't changed here since.</summary>
    private SessionStep Pull(JsonObject message)
    {
        if (Long(message, "since") is not { } since || Text(message, "epoch") is not { } epoch || Int(message, "max") is not { } max)
        {
            return SessionStep.Drop;
        }

        var page = state.Store.ReadFeed(_device!, new SyncCursor(epoch, since), Math.Clamp(max, 1, PageRecords), PageBytes);
        if (page.TooBig > 0)
        {
            state.Log?.Invoke($"Sync left out {page.TooBig} record(s) too big to send. They go once they're smaller.");
        }

        _sent += page.Records.Count;
        _pageOut = page.Records.Count;
        _exchanging = true;
        _pullMore = page.More;
        _pullEnded = !page.More;
        return SessionStep.Reply(new JsonObject
        {
            ["type"] = "changes",
            ["records"] = new JsonArray(page.Records.Select(record => (JsonNode?)SyncJson.ToJson(record)).ToArray()),
            ["through"] = page.Through,
            ["more"] = page.More,
            ["reset"] = page.Reset,
        });
    }

    /// <summary>
    /// A reminder came due on the phone (docs/design/sync-design.md 3). With someone at the PC, the records are merged, the
    /// cards shown now, and the answer is pc. Otherwise phone, and the phone rings.
    /// </summary>
    private SessionStep Ring(JsonObject message)
    {
        if (message["reminders"] is not JsonArray list || list.Count > MaxReminders)
        {
            return SessionStep.Drop;
        }

        var requests = new List<RingRequest>();
        foreach (var node in list)
        {
            var item = node!.AsObject();
            if (Reminder(item) is not { } reminder)
            {
                return SessionStep.Drop;
            }

            requests.Add(new RingRequest(reminder.Item, reminder.At, item["record"] is JsonObject record ? SyncJson.FromJson(record) : null, Day(item), FollowUp(item)));
        }

        var presence = state.Presence.Read();
        if (presence.InUse)
        {
            MergeRingRecords(requests.Select(request => request.Record).OfType<SyncRecord>().ToList());
            state.Presence.Show(requests);
        }

        return SessionStep.Reply(new JsonObject
        {
            ["type"] = "ring",
            ["answer"] = presence.InUse ? "pc" : "phone",
            ["in_use"] = presence.InUse,
            ["idle_seconds"] = presence.IdleSeconds,
        });
    }

    /// <summary>
    /// Takes in the records a ring carried, so a reminder the phone made a minute ago can be answered here. The cursor
    /// stays where it was. Skipped while this device has a push half staged; the card still shows from item and at.
    /// </summary>
    private void MergeRingRecords(IReadOnlyList<SyncRecord> records)
    {
        var device = _device!;
        if (records.Count == 0 || _holdsStaging || NoLongerMember() is not null || !state.TryTakeStaging(device))
        {
            return;
        }

        try
        {
            var cursor = state.Store.CursorFor(device) ?? new SyncCursor(_peerEpoch!, 0);
            state.Store.Stage(device, records);
            var result = state.Store.MergeStaged(device, cursor, state.Time.GetUtcNow());
            _merged += result.Merged;
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            // The card still shows from item and at; the record comes with the next sync.
        }
        finally
        {
            state.Store.DropStaged(device);
            state.ReleaseStaging(device);
        }
    }

    /// <summary>The 5-minute check: one word per reminder, in the order asked.</summary>
    private SessionStep Check(JsonObject message)
    {
        if (message["reminders"] is not JsonArray list || list.Count > MaxReminders)
        {
            return SessionStep.Drop;
        }

        var reminders = list.Select(node => Reminder(node!.AsObject())).ToList();
        if (reminders.Any(reminder => reminder is null))
        {
            return SessionStep.Drop;
        }

        var presence = state.Presence.Read();
        return SessionStep.Reply(new JsonObject
        {
            ["type"] = "check",
            ["each"] = new JsonArray(reminders.Select(reminder => (JsonNode?)(state.Presence.StateOf(reminder!) switch
            {
                ReminderState.Answered => "answered",
                ReminderState.Showing => "showing",
                _ => "not_showing",
            })).ToArray()),
            ["in_use"] = presence.InUse,
        });
    }

    /// <summary>Stop syncing on the phone: it's marked removed and its verifier dropped, so its key stops working.</summary>
    private SessionStep Leave()
    {
        var device = _device!;
        state.Update(current => current with { Members = current.Members.Without(device) });
        _stage = Stage.Left;
        return SessionStep.Reply(new JsonObject { ["type"] = "ok" });
    }

    /// <summary>The device is done. Nothing is answered, and the session closes as it did for any message it has no answer for.</summary>
    private SessionStep Bye()
    {
        _saidBye = true;
        return SessionStep.Drop;
    }

    private SessionStep Refused(string reason, JsonObject? more = null, bool failedLogin = false)
    {
        _refused = reason;
        var refusal = new JsonObject { ["type"] = "refused", ["reason"] = reason };
        foreach (var (key, value) in more ?? [])
        {
            refusal[key] = value?.DeepClone();
        }

        return SessionStep.Refuse(refusal, failedLogin);
    }

    private SessionStep Refused(string reason, bool failedLogin) => Refused(reason, null, failedLogin);

    private static JsonObject Took(long through, int merged) => new() { ["type"] = "took", ["through"] = through, ["merged"] = merged };

    private static JsonObject Cursor(SyncCursor cursor) => new() { ["epoch"] = cursor.Epoch, ["seq"] = cursor.Seq };

    private static JsonObject PresenceJson(PresenceReading presence) => new()
    {
        ["in_use"] = presence.InUse,
        ["idle_seconds"] = presence.IdleSeconds,
        ["showing"] = new JsonArray(presence.Showing.Select(reminder => (JsonNode?)new JsonObject { ["item"] = reminder.Item, ["at"] = reminder.At }).ToArray()),
    };

    private static RingReminder? Reminder(JsonObject json) =>
        Text(json, "item") is { Length: > 0 and <= 128 } item && Text(json, "at") is { Length: > 0 and <= 32 } at ? new RingReminder(item, at) : null;

    /// <summary>
    /// The day a ring's reminder is for, yyyy-MM-dd, which a phone from before it leaves out. One that can't be read
    /// counts as left out, like any key this version doesn't know.
    /// </summary>
    private static DateOnly? Day(JsonObject json) =>
        Text(json, "day") is { } text && DateOnly.TryParseExact(text, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var day) ? day : null;

    /// <summary>Whether a ring's reminder is the one Not now brought back, or null when the phone didn't say.</summary>
    private static bool? FollowUp(JsonObject json) =>
        json["follow_up"] is JsonValue value && value.TryGetValue<bool>(out var followUp) ? followUp : null;

    /// <summary>A device's name with control characters taken out, at most 64 characters, or null when it isn't text.</summary>
    private static string? Clean(string? name)
    {
        if (name is null)
        {
            return null;
        }

        var kept = new string(name.Where(c => !char.IsControl(c)).ToArray()).Trim();
        return kept.Length > MaxNameLength ? kept[..MaxNameLength] : kept;
    }

    private static string? Text(JsonObject json, string key) =>
        json[key] is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;

    private static long? Long(JsonObject json, string key) =>
        json[key] is JsonValue value && value.TryGetValue<long>(out var number) ? number : null;

    private static int? Int(JsonObject json, string key) =>
        json[key] is JsonValue value && value.TryGetValue<int>(out var number) ? number : null;

    private static bool? Bool(JsonObject json, string key) =>
        json[key] is JsonValue value && value.TryGetValue<bool>(out var flag) ? flag : null;
}
