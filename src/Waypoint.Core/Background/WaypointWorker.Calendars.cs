using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Background;

/// <summary>A calendar as Settings lists it: its name and host, never its link, and how the last read went.</summary>
public sealed record CalendarLinkRow(long Id, string Name, string Host, string Status, bool HasLink, CalendarOptions? Options = null);

/// <summary>
/// Calendar links (docs/design/general-calendar-plan.md 2): any number of them, each read on its own, added, renamed, removed
/// with Undo and refreshed from Settings. settings.json's calendarFeedUrl is taken in once as a calendar.
/// </summary>
public sealed partial class WaypointWorker
{
    /// <summary>
    /// Set by whatever runs the hourly sync, so calendar links are read. A trial run never sets it, so nothing is
    /// read or added there.
    /// </summary>
    public bool SyncsCalendar { get; set; }

    /// <summary>Reads every calendar link on this PC.</summary>
    public CalendarLinkSync Calendar { get; private set; } = null!;

    /// <summary>Plans deadline reminders as deadlines come into view.</summary>
    public AssignmentNudges? Nudges { get; private set; }

    /// <summary>Calendars in the order they're listed, with how each last read went.</summary>
    public IReadOnlyList<CalendarLinkRow> GetCalendarLinks() =>
        _database.GetCalendars().Select(calendar => new CalendarLinkRow(calendar.Id, calendar.Name, calendar.Host, Calendar.Status(calendar), calendar.HasLink, new CalendarOptions(calendar.Usually, calendar.TravelMinutes, calendar.Reminders, calendar.LeaveAlerts))).ToList();

    /// <summary>Adds a pasted link: it's read straight away, and kept only when that worked.</summary>
    public async Task<string> AddCalendarLinkAsync(string? link)
    {
        if (!SyncsCalendar)
        {
            return CalendarLinks.Clean(link) is null ? CalendarLinks.NotALink : "Calendar links aren't read in a trial run, so nothing was added.";
        }

        using var stop = CancellationTokenSource.CreateLinkedTokenSource(_workStop.Token);
        var reply = await Calendar.AddAsync(link, stop.Token);
        return reply.Text;
    }

    public string RenameCalendarLink(long id, string? name)
    {
        if (CalendarLinks.CleanName(name) is not { } clean)
        {
            return "Give it a name first.";
        }

        if (!_database.RenameCalendar(id, clean))
        {
            return "That calendar isn't here anymore.";
        }

        _host.Changed();
        return $"Renamed it {clean}.";
    }

    /// <summary>Removes a calendar and hides its events at once. <see cref="RestoreCalendarLink"/> is the Undo.</summary>
    public string RemoveCalendarLink(long id)
    {
        if (_database.GetCalendar(id) is not { RemovedAt: null } calendar || !_database.RemoveCalendar(id, _clock()))
        {
            return "That calendar isn't here anymore.";
        }

        _host.Changed();
        return CalendarLinks.Removed(calendar.Name);
    }

    public string RestoreCalendarLink(long id)
    {
        if (!_database.RestoreCalendar(id) || _database.GetCalendar(id) is not { } calendar)
        {
            return "There's nothing to put back.";
        }

        _host.Changed();
        return $"Put {calendar.Name} back.";
    }

    /// <summary>Refresh now on one calendar.</summary>
    public async Task<string> RefreshCalendarLinkAsync(long id)
    {
        if (!SyncsCalendar)
        {
            return "Calendar links aren't read in a trial run.";
        }

        using var stop = CancellationTokenSource.CreateLinkedTokenSource(_workStop.Token);
        return (await Calendar.RefreshAsync(id, stop.Token)).Text;
    }

    /// <summary>
    /// Sets up reading calendars, taking settings.json's link in as a calendar the first time. After each read the
    /// deadline nudges and the reminders of exams and appointments are planned.
    /// </summary>
    private void StartCalendar()
    {
        _database.AdoptSetupFileCalendar(_settings.CalendarFeedUrl, _clock());
        var calendar = new CalendarLinkSync(_calendarHttp, _database, () => new DateTimeOffset(_clock()));
        var nudges = new AssignmentNudges(_database, _nudgePlanner, Schedule);
        nudges.Changed += _host.Changed;
        calendar.Changed += () =>
        {
            _host.Changed();
            _ = Tracked(() =>
            {
                _database.PlanCalendarReminders(_clock(), Schedule);
                return nudges.PlanAsync(_clock(), _workStop.Token);
            });
        };

        Calendar = calendar;
        Nudges = nudges;
    }
}
