using System.Globalization;
using Waypoint.Core.Data;

namespace Waypoint.Core.Calendar;

/// <summary>What adding or refreshing a calendar link came to, in a sentence that never includes the link.</summary>
/// <param name="CalendarId">The calendar that was added or read, or null when nothing was added.</param>
public sealed record CalendarLinkReply(string Text, bool Ok, long? CalendarId = null);

/// <summary>
/// Reads every calendar link on this PC (docs/design/general-calendar-plan.md 2.1), each on its own: a calendar is due an
/// hour after its last good read, or later after failures in a row, and a failed read keeps the last good events.
/// Requests send back the last ETag and Last-Modified, and a body with the same hash as last time costs no database
/// work. The first read of each day reads the whole calendar again, so repeats are worked out for the window as it
/// moves on. The link is read from the database here and nowhere else, and never goes into a message or a log.
/// The HTTP client is only made on the first read, so a PC with no calendar links never makes one. Working a calendar
/// out and storing it run off the caller's thread, which is often the window's, and one that reaches a limit
/// (<see cref="IcsLimits"/>) or takes longer than <see cref="ReadTime"/> is a failed read.
/// </summary>
public sealed class CalendarLinkSync(
    Func<HttpClient> http,
    WaypointDatabase database,
    Func<DateTimeOffset>? clock = null,
    TimeZoneInfo? zone = null,
    EventGuesser? guesser = null,
    TimeSpan? readTime = null,
    TimeProvider? timers = null)
{
    /// <summary>How long working out one calendar may take. A 5,000 event calendar takes well under a second.</summary>
    public static readonly TimeSpan ReadTime = TimeSpan.FromSeconds(30);

    private readonly TimeSpan _readTime = readTime ?? ReadTime;
    private readonly Lazy<CalendarLinkFetcher> _fetcher = new(() => new CalendarLinkFetcher(http()));
    private readonly Func<DateTimeOffset> _clock = clock ?? (() => DateTimeOffset.Now);
    private readonly System.Collections.Concurrent.ConcurrentDictionary<long, string> _readIn = new();
    private readonly string _startedIn = (zone ?? TimeZoneInfo.Local).Id;
    private readonly EventGuesser _guesser = guesser ?? EventGuesser.Packed;
    private readonly SemaphoreSlim _reading = new(1, 1);

    public CalendarLinkSync(HttpClient http, WaypointDatabase database, Func<DateTimeOffset>? clock = null, TimeZoneInfo? zone = null, EventGuesser? guesser = null, TimeSpan? readTime = null, TimeProvider? timers = null)
        : this(() => http, database, clock, zone, guesser, readTime, timers)
    {
    }

    /// <summary>The PC's zone is looked up each time, as it can change while Waypoint runs.</summary>
    internal TimeZoneInfo Zone => zone ?? TimeZoneInfo.Local;

    /// <summary>Raised after a calendar was read or added, possibly on a background thread.</summary>
    public event Action? Changed;

    /// <summary>The last failure of any calendar, as a sentence that never includes a link, or null when all read fine.</summary>
    public string? LastError => database.GetCalendars().Where(calendar => calendar.HasLink).Select(calendar => calendar.State.LastError).FirstOrDefault(error => error is not null) is { } reason
        ? char.ToUpperInvariant(reason[0]) + reason[1..] + "."
        : null;

    /// <summary>Reads each calendar with a link here that's due. Returns how many were read.</summary>
    public async Task<int> SyncDueAsync(CancellationToken cancellationToken = default)
    {
        var read = 0;
        foreach (var calendar in database.GetCalendars().Where(calendar => calendar.HasLink && calendar.State.IsDue(_clock())))
        {
            await ReadAsync(calendar.Id, cancellationToken);
            read++;
        }

        return read;
    }

    /// <summary>Refresh now: reads one calendar whether or not it's due, and says how it went.</summary>
    public async Task<CalendarLinkReply> RefreshAsync(long calendarId, CancellationToken cancellationToken = default)
    {
        if (database.GetCalendar(calendarId) is not { RemovedAt: null, HasLink: true })
        {
            return new("This calendar's link isn't on this PC, so it can't be read here.", false, calendarId);
        }

        await ReadAsync(calendarId, cancellationToken);
        return database.GetCalendar(calendarId) is { } after
            ? new(Status(after), after.State.LastError is null, calendarId)
            : new("", false);
    }

    /// <summary>
    /// Adds a pasted link (plan 2.1): it's read once straight away and kept only when that worked, named from the
    /// calendar itself or its host. A Canvas link starts as Usually: Deadline.
    /// </summary>
    public async Task<CalendarLinkReply> AddAsync(string? text, CancellationToken cancellationToken = default)
    {
        if (string.IsNullOrWhiteSpace(text))
        {
            return new(CalendarLinks.NoLink, false);
        }

        if (CalendarLinks.Clean(text) is not { } link)
        {
            return new(CalendarLinks.NotALink, false);
        }

        if (database.GetCalendars().Count >= CalendarLinks.MaxCalendars)
        {
            return new(CalendarLinks.TooMany, false);
        }

        if (database.HasCalendarLink(link))
        {
            return new(CalendarLinks.AlreadyAdded, false);
        }

        var now = _clock();
        var fetch = await _fetcher.Value.FetchAsync(link, CalendarFetchState.New, now, cancellationToken);
        if (fetch.Outcome == CalendarFetchOutcome.Failed || fetch.Body is null)
        {
            return new($"Couldn't read that link: {fetch.State.LastError ?? "it didn't answer"}. Check it and try again.", false);
        }

        var host = CalendarLinks.Host(link);
        var usually = CalendarLinks.UsuallyFor(host);
        CalendarRead read;
        IReadOnlyList<TypedOccurrence> typed;
        try
        {
            (read, typed) = await WorkOutAsync(fetch.Body, now, found => new GuessCalendar(CalendarLinks.DefaultName(found.Name, host), host, usually), [], cancellationToken);
        }
        catch (CalendarTooBigException exception)
        {
            return new($"Couldn't read that link: {exception.Message}.", false);
        }
        catch (FormatException)
        {
            return new(CalendarLinks.NotACalendar, false);
        }

        await _reading.WaitAsync(cancellationToken);
        try
        {
            var id = database.AddCalendar(CalendarLinks.DefaultName(read.Name, host), link, usually, now.LocalDateTime);
            await StoreAsync(id, read, typed, now);
            database.SaveCalendarRead(id, fetch.State, now, typed.Count, read.Notes, Today(now));
            Changed?.Invoke();
            return new(CalendarLinks.Added(database.GetCalendar(id)!.Name, typed.Count), true, id);
        }
        finally
        {
            _reading.Release();
        }
    }

    /// <summary>"Read at 10:42 AM. 12 events.", or why the last try didn't work and when it tries again. Never the link.</summary>
    public string Status(StoredCalendar calendar)
    {
        if (!calendar.HasLink)
        {
            return calendar.Found > 0 || calendar.State.CheckedAt is not null
                ? "Its link isn't on this PC, so Waypoint keeps what it has."
                : "Its link isn't on this PC.";
        }

        string At(DateTimeOffset? at) => at is { } time ? TimeZoneInfo.ConvertTime(time, Zone).ToString("h:mm tt", CultureInfo.InvariantCulture) : "the next hour";
        if (calendar.State.LastError is { } error)
        {
            var quiet = calendar.State.FailingTooLong(_clock(), new DateTimeOffset(calendar.AddedAt))
                ? $" {calendar.Name} hasn't updated for a week. Check the link."
                : "";
            return $"Couldn't read it at {At(calendar.TriedAt ?? calendar.State.CheckedAt)}: {error}. Waypoint keeps what it had and tries again at {At(calendar.State.NextTryAt)}.{quiet}";
        }

        if (calendar.State.CheckedAt is null)
        {
            return "Not read yet.";
        }

        var events = calendar.Found == 1 ? "1 event" : $"{calendar.Found} events";
        return string.Join(' ', new[] { $"Read at {At(calendar.State.CheckedAt)}. {events}." }.Concat(calendar.Notes));
    }

    private async Task ReadAsync(long calendarId, CancellationToken cancellationToken)
    {
        await _reading.WaitAsync(cancellationToken);
        try
        {
            if (database.GetCalendar(calendarId) is not { RemovedAt: null } calendar || database.GetCalendarLink(calendarId) is not { } link)
            {
                return;
            }

            var now = _clock();
            var today = Today(now);
            var before = calendar.State;

            // The first read of a day asks for the whole calendar, so repeats are worked out again for the moved window.
            // So does the first one in another time zone, as the days events are kept under go by the zone.
            var zoneNow = Zone.Id;
            var asked = calendar.ReadOn == today && _readIn.GetValueOrDefault(calendarId, _startedIn) == zoneNow ? before : before with { ETag = null, LastModified = null, BodyHash = null };
            var fetch = await _fetcher.Value.FetchAsync(link, asked, now, cancellationToken);
            if (fetch.Outcome != CalendarFetchOutcome.Changed)
            {
                database.SaveCalendarRead(calendarId, fetch.State, now);

                // The calendar is as it was, but an item typed since the last read may be one of its events (plan 2.5).
                database.MatchTypedItems(today);
                return;
            }

            try
            {
                var (read, typed) = await WorkOutAsync(fetch.Body!, now, _ => calendar.ForGuesser(), database.GetTypeRules(calendarId), cancellationToken);
                if (typed.Count == 0 && calendar.Found > 0)
                {
                    // A calendar can come back empty by mistake, and clearing it would lose every check-off. Found is 0
                    // from here on, so a second empty read in a row clears it, and nothing is kept that would let that
                    // read count as unchanged.
                    var again = fetch.State with { ETag = null, LastModified = null, BodyHash = null };
                    database.SaveCalendarRead(calendarId, again, now, 0, [CalendarRead.EmptyNote]);
                    return;
                }

                await StoreAsync(calendarId, read, typed, now);

                // Usually changed while this was worked out, so the next read still takes the whole calendar again.
                var sameUsually = database.GetCalendar(calendarId)?.Usually == calendar.Usually;
                database.SaveCalendarRead(calendarId, fetch.State, now, typed.Count, read.Notes, sameUsually ? today : null);
                _readIn[calendarId] = zoneNow;
            }
            catch (Exception exception) when (exception is not OperationCanceledException)
            {
                // Nothing was stored, so the next read mustn't take the same body as already handled.
                var reason = exception switch
                {
                    CalendarTooBigException => exception.Message,
                    FormatException => "what it sent isn't a calendar",
                    _ => "Waypoint couldn't save what it read",
                };
                database.SaveCalendarRead(calendarId, before.Failed(now, reason, null), now);
            }
        }
        finally
        {
            _reading.Release();
            Changed?.Invoke();
        }
    }

    /// <summary>
    /// Reads a downloaded calendar and types its occurrences with the corrections, off the caller's thread. The work
    /// looks at the time as it goes, so one that runs out of it really ends rather than carrying on unseen.
    /// </summary>
    private async Task<(CalendarRead Read, IReadOnlyList<TypedOccurrence> Typed)> WorkOutAsync(
        string body, DateTimeOffset now, Func<CalendarRead, GuessCalendar> calendar, IReadOnlyList<TypeRule> rules, CancellationToken cancellationToken)
    {
        using var limit = new CancellationTokenSource(_readTime, timers ?? TimeProvider.System);
        using var either = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, limit.Token);
        var stop = either.Token;
        var here = Zone;
        try
        {
            return await Task.Run(
                () =>
                {
                    var read = IcsParser.Read(body, IcsReadOptions.For(now, here) with { Stop = stop });
                    return (read, CalendarTyping.Type(read.Events, calendar(read), here, _guesser, rules, stop));
                },
                stop);
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
        {
            throw new CalendarTooBigException(CalendarTooBigException.TooSlow);
        }
    }

    /// <summary>Keeps one read's occurrences, off the caller's thread.</summary>
    private Task StoreAsync(long calendarId, CalendarRead read, IReadOnlyList<TypedOccurrence> typed, DateTimeOffset now) =>
        Task.Run(() => database.ReplaceCalendarEvents(calendarId, typed, CalendarWindow.For(now, Zone).Within(read)));

    private DateOnly Today(DateTimeOffset now) => DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(now, Zone).DateTime);
}
