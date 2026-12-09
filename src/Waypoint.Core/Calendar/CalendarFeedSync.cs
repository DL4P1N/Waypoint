using Waypoint.Core.Data;

namespace Waypoint.Core.Calendar;

/// <summary>
/// Keeps stored events matched to the feed. A failed sync leaves them as they were. An unchanged feed costs no
/// database work, except for the first read of each day, which works out repeats again as the window moves on.
/// </summary>
public sealed class CalendarFeedSync(HttpClient http, WaypointDatabase database, string feedUrl, Func<DateTimeOffset>? clock = null)
{
    private readonly CalendarLinkFetcher _fetcher = new(http);
    private readonly Func<DateTimeOffset> _clock = clock ?? (() => DateTimeOffset.Now);

    /// <summary>The day the stored events were last worked out on, so a new day reads the whole feed again.</summary>
    private DateOnly? _readOn;

    /// <summary>Raised after a sync finishes, possibly on a background thread.</summary>
    public event Action? Changed;

    /// <summary>ETag, body hash, failures and the next time the feed is due. Kept in memory for the single feed.</summary>
    public CalendarFetchState State { get; private set; } = CalendarFetchState.New;

    /// <summary>Why the last sync failed, as a sentence that never includes the link, or null when it worked.</summary>
    public string? LastError => State.LastError is { Length: > 0 } reason ? char.ToUpperInvariant(reason[0]) + reason[1..] + "." : null;

    /// <summary>Syncs when the feed is due: an hour after a good read, or later after failures in a row.</summary>
    public Task SyncIfDueAsync(CancellationToken cancellationToken = default) =>
        State.IsDue(_clock()) ? SyncAsync(cancellationToken) : Task.CompletedTask;

    /// <summary>Reads the feed now, whenever it's due.</summary>
    public async Task SyncAsync(CancellationToken cancellationToken = default)
    {
        var now = _clock();
        var today = DateOnly.FromDateTime(now.LocalDateTime);
        var before = State;
        var asked = _readOn == today ? before : before with { ETag = null, LastModified = null, BodyHash = null };
        var fetch = await _fetcher.FetchAsync(feedUrl, asked, now, cancellationToken);
        State = fetch.State;

        if (fetch.Outcome == CalendarFetchOutcome.Changed)
        {
            try
            {
                database.ReplaceCalendarEvents(IcsParser.Parse(fetch.Body!, IcsReadOptions.For(now, TimeZoneInfo.Local)));
                _readOn = today;
            }
            catch (Exception exception) when (exception is not OperationCanceledException)
            {
                // Nothing was stored, so the next read mustn't take the same body as already handled.
                State = before.Failed(now, exception is FormatException ? "what it sent isn't a calendar" : "Waypoint couldn't save what it read", null);
            }
        }

        Changed?.Invoke();
    }
}
