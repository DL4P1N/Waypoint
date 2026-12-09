namespace Waypoint.Core.Calendar;

/// <summary>
/// What Waypoint remembers about reading one calendar link between reads. The fields match the planned
/// <c>calendars</c> columns of the same names, so storage can keep it as it is.
/// </summary>
/// <param name="ETag">The ETag of the last good read, sent back as If-None-Match.</param>
/// <param name="LastModified">The Last-Modified of the last good read, sent back as If-Modified-Since.</param>
/// <param name="BodyHash">The SHA-256 of the last good body, in lowercase hex. Many calendars ignore ETags, so this is what really saves work.</param>
/// <param name="CheckedAt">When the link was last read without a problem, changed or not.</param>
/// <param name="ChangedAt">When the link last sent something different.</param>
/// <param name="LastError">Why the last try failed, in plain words that never include the link, or null when it worked.</param>
/// <param name="Failures">Tries that failed in a row since the last good read.</param>
/// <param name="NextTryAt">When the link is next due to be read.</param>
public sealed record CalendarFetchState(
    string? ETag = null,
    string? LastModified = null,
    string? BodyHash = null,
    DateTimeOffset? CheckedAt = null,
    DateTimeOffset? ChangedAt = null,
    string? LastError = null,
    int Failures = 0,
    DateTimeOffset? NextTryAt = null)
{
    /// <summary>A link is read an hour after its last good read.</summary>
    public static readonly TimeSpan ReadEvery = TimeSpan.FromHours(1);

    /// <summary>After this long without a good read, the user gets one note to check the link.</summary>
    public static readonly TimeSpan QuietTooLong = TimeSpan.FromDays(7);

    /// <summary>
    /// A timer that runs every hour can fire a little before the hour is up. A link due within this much is read
    /// now rather than an hour later.
    /// </summary>
    public static readonly TimeSpan Slack = TimeSpan.FromMinutes(5);

    /// <summary>The longest a Retry-After can hold reading off, so a mistaken one can't stop a calendar for good.</summary>
    public static readonly TimeSpan LongestWait = TimeSpan.FromDays(7);

    public static CalendarFetchState New { get; } = new();

    /// <summary>True when the link should be read now. A link never read, or with no time set, is always due.</summary>
    public bool IsDue(DateTimeOffset now) => NextTryAt is not { } next || now >= next - Slack;

    /// <summary>
    /// True when the link has failed for <see cref="QuietTooLong"/> since its last good read, or since it was added
    /// when it never had one.
    /// </summary>
    public bool FailingTooLong(DateTimeOffset now, DateTimeOffset addedAt) =>
        Failures > 0 && now - (CheckedAt ?? addedAt) >= QuietTooLong;

    /// <summary>How long to wait after this many failures in a row: 1, 2, 4 and 8 hours, then a day each time.</summary>
    public static TimeSpan RetryAfterFailures(int failures) => failures switch
    {
        <= 1 => TimeSpan.FromHours(1),
        2 => TimeSpan.FromHours(2),
        3 => TimeSpan.FromHours(4),
        4 => TimeSpan.FromHours(8),
        _ => TimeSpan.FromHours(24),
    };

    /// <summary>A good read: the failures are cleared and the next read is due in an hour.</summary>
    internal CalendarFetchState Succeeded(DateTimeOffset now, bool changed, string? etag, string? lastModified, string? bodyHash) => this with
    {
        ETag = etag,
        LastModified = lastModified,
        BodyHash = bodyHash,
        CheckedAt = now,
        ChangedAt = changed ? now : ChangedAt,
        LastError = null,
        Failures = 0,
        NextTryAt = now + ReadEvery,
    };

    /// <summary>
    /// A failed read keeps everything from the last good one. The wait grows with each failure in a row, and is never
    /// shorter than the calendar's own Retry-After.
    /// </summary>
    internal CalendarFetchState Failed(DateTimeOffset now, string error, TimeSpan? retryAfter)
    {
        var failures = Failures + 1;
        var wait = RetryAfterFailures(failures);
        if (retryAfter is { } asked && asked > wait)
        {
            wait = asked < LongestWait ? asked : LongestWait;
        }

        return this with { LastError = error, Failures = failures, NextTryAt = now + wait };
    }
}
