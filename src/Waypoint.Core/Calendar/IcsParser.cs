using System.Globalization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Calendar;

/// <summary>An assignment or event from the calendar feed.</summary>
public sealed record CalendarEvent(string Uid, string Title, string? Course, DateOnly DueDate, DateTimeOffset? DueAt);

/// <summary>
/// Reads iCalendar (.ics) documents from Canvas, Google, Outlook, iCloud and others, and expands repeats itself, with
/// no libraries, so the PC and the phone can be checked against the same files in shared/calendar/tests. The phone's
/// IcsParser.kt makes the same choices step for step. It never goes on the internet: <see cref="CalendarLinkFetcher"/>
/// hands it the downloaded text. See docs/design/general-calendar-plan.md sections 2.2 and 2.3.
/// <list type="bullet">
/// <item>Occurrences are kept from 30 days before now to 180 days after: a start on or after the first and before the
/// second. A whole day starts at midnight in the device's zone.</item>
/// <item>Repeats are expanded in the event's own zone, so 9:00 stays 9:00 across a clock change. A time in a gap moves
/// forward by the gap and a time that happens twice takes the earlier one.</item>
/// <item>A TZID is an IANA name, a name from windows-zones.json, an offset such as GMT-0500, one whose VTIMEZONE has
/// plain yearly rules (<see cref="IcsZoneRules"/>), or unknown: then X-WR-TIMEZONE, else the device's zone. A floating
/// time uses X-WR-TIMEZONE, else the device's zone.</item>
/// </list>
/// </summary>
public static partial class IcsParser
{
    public const int DaysBefore = 30;

    public const int DaysAfter = 180;

    /// <summary>The most occurrences one series gives in the window.</summary>
    public const int MostPerSeries = 500;

    /// <summary>The most occurrences one calendar gives in the window. The soonest are kept.</summary>
    public const int MostOccurrences = 5000;

    /// <summary>What an event without a title is called.</summary>
    public const string NoTitle = "(No title)";

    private static readonly Lazy<Regex> GroupSuffix = new(() => new Regex(GuessRules.Packed.GroupSuffix, RegexOptions.CultureInvariant));

    /// <summary>
    /// Reads the events in an iCalendar document for the single calendar feed, skipping cancelled, untitled or
    /// malformed ones. One-off events are kept however far back or ahead they are, as they always were, now with the
    /// right times for any zone.
    /// <para>
    /// Repeating events are left out. The single feed shows every row as something due, so a weekly class would fill
    /// To do with a row a week, and each one leaving the window would be logged as missed. Calendar links store them
    /// by occurrence and by type instead (docs/design/general-calendar-plan.md, task P3).
    /// </para>
    /// </summary>
    public static IReadOnlyList<CalendarEvent> Parse(string ics) =>
        Parse(ics, IcsReadOptions.For(DateTimeOffset.Now, TimeZoneInfo.Local));

    /// <summary>The same, for a given now and zone.</summary>
    public static IReadOnlyList<CalendarEvent> Parse(string ics, IcsReadOptions options) =>
        Read(ics, options with { WindowOneOffs = false, MostEvents = int.MaxValue }).Events
            .Where(occurrence => !occurrence.Repeats && occurrence.Title != NoTitle)
            .Select(occurrence => new CalendarEvent(
                occurrence.Uid,
                occurrence.Title,
                occurrence.Group,
                occurrence.Date,
                occurrence.Start))
            .ToList();

    /// <summary>Reads a calendar at <paramref name="now"/> on a device in <paramref name="zone"/>.</summary>
    public static CalendarRead Read(string ics, DateTimeOffset now, TimeZoneInfo zone) => Read(ics, IcsReadOptions.For(now, zone));

    /// <summary>
    /// Reads a calendar: every event and repeat that starts in the window, soonest first. Throws
    /// <see cref="FormatException"/> when the text isn't a calendar, such as a sign-in page, and
    /// <see cref="CalendarTooBigException"/> when it reaches one of <see cref="IcsLimits"/>.
    /// </summary>
    public static CalendarRead Read(string ics, IcsReadOptions options) => new Reader(IcsDocument.Read(ics, options.Stop), options).Read();

    /// <summary>Splits a Canvas-style suffix off a title: "Paper 2 [ENGL 101]" is "Paper 2" in "ENGL 101". Spaces are collapsed.</summary>
    public static (string Title, string? Group) SplitGroup(string summary)
    {
        var match = GroupSuffix.Value.Match(summary);
        var title = Collapse(match.Success ? match.Groups["title"].Value : summary);
        var group = match.Success ? Collapse(match.Groups["group"].Value) : "";
        return (title, group.Length > 0 ? group : null);
    }

    /// <summary>Runs of spaces, tabs and line breaks become one space, trimmed.</summary>
    internal static string Collapse(string text) => Spaces().Replace(text, " ").Trim();

    [GeneratedRegex("[ \t\n\u000B\f\r]+")]
    private static partial Regex Spaces();

    private sealed class Reader(IcsDocument document, IcsReadOptions options)
    {
        private readonly TimeZoneInfo _device = options.Zone;
        private readonly DateTimeOffset _windowStart = options.WindowStart;
        private readonly DateTimeOffset _windowEnd = options.WindowEnd;
        private readonly Dictionary<string, TimeZoneInfo?> _zones = new(StringComparer.Ordinal);
        private readonly List<string> _unknown = [];
        private TimeZoneInfo? _calendarZone;
        private readonly Dictionary<IcsComponent, EventText> _texts = [];
        private bool _partial;
        private long _work;
        private long _characters;

        /// <summary>One event's own words, worked out once and shared by all its repeats.</summary>
        private sealed record EventText(string Summary, string Title, string? Group, string? Location, string? Description)
        {
            public long Length => (long)Summary.Length + Title.Length + (Group?.Length ?? 0) + (Location?.Length ?? 0) + (Description?.Length ?? 0);
        }

        /// <summary>Counts work before it's done, and stops the read at <see cref="IcsLimits.Work"/> or when it's asked to stop.</summary>
        private void Spend(long steps)
        {
            options.Stop.ThrowIfCancellationRequested();
            _work += steps;
            if (_work > options.MostWork)
            {
                throw new CalendarTooBigException();
            }
        }

        private TimeZoneInfo FloatingZone => _calendarZone ?? _device;

        public CalendarRead Read()
        {
            if (document.CalendarProperties.GetValueOrDefault("X-WR-TIMEZONE")?.Value.Trim() is { Length: > 0 } calendarZone)
            {
                _calendarZone = KnownZone(calendarZone);
                if (_calendarZone is null)
                {
                    AddUnknown(calendarZone);
                }
            }

            var byUid = new Dictionary<string, List<IcsComponent>>(StringComparer.Ordinal);
            var order = new List<string>();
            var numbered = new Dictionary<string, int>(StringComparer.Ordinal);
            foreach (var component in document.Events)
            {
                var uid = component.Value("UID")?.Trim() is { Length: > 0 } written ? written : NameFor(component, byUid, numbered);
                if (!byUid.TryGetValue(uid, out var list))
                {
                    byUid[uid] = list = [];
                    order.Add(uid);
                }

                list.Add(component);
            }

            var found = new List<CalendarOccurrence>();
            foreach (var uid in order)
            {
                found.AddRange(Series(uid, byUid[uid]));
            }

            var sorted = found
                .OrderBy(occurrence => occurrence.Start ?? DayStart(occurrence.Date))
                .ThenBy(occurrence => occurrence.Uid, StringComparer.Ordinal)
                .ThenBy(occurrence => occurrence.Occurrence, StringComparer.Ordinal)
                .ToList();
            var tooMany = sorted.Count > options.MostEvents;
            var name = document.CalendarProperties.GetValueOrDefault("X-WR-CALNAME") is { } calendarName
                ? IcsDocument.Unescape(calendarName.Value, " ").Trim()
                : "";
            return new CalendarRead(
                name.Length > 0 ? name : null,
                tooMany ? sorted.Take(options.MostEvents).ToList() : sorted,
                [.. _unknown],
                _partial,
                tooMany);
        }

        /// <summary>
        /// The id for an event the calendar gave none: its start and title, so it stays the same wherever the event is
        /// in the file, with a number when another has both. <paramref name="numbered"/> holds the last number each name
        /// got, so a file of thousands of them doesn't count up from 2 for every one.
        /// </summary>
        private static string NameFor(IcsComponent component, Dictionary<string, List<IcsComponent>> taken, Dictionary<string, int> numbered)
        {
            var name = $"no-uid-{component.Value("DTSTART")?.Trim()}-{ShortTitle(component)}";
            var unique = name;
            var number = numbered.GetValueOrDefault(name, 1);
            while (taken.ContainsKey(unique))
            {
                unique = $"{name}-{++number}";
            }

            numbered[name] = number;

            return unique;
        }

        /// <summary>The start of an event's title, for an id.</summary>
        private static string ShortTitle(IcsComponent component) =>
            IcsLimits.Cut(Collapse(IcsLimits.Cut(IcsDocument.Unescape(component.Value("SUMMARY") ?? "", " "), IcsLimits.TitleLength)), 100);

        private void AddUnknown(string name)
        {
            var shown = IcsLimits.Cut(name, IcsLimits.ShownZoneName);
            if (_unknown.Count < IcsLimits.ShownZones && !_unknown.Contains(shown))
            {
                _unknown.Add(shown);
            }
        }

        private TimeZoneInfo? KnownZone(string name)
        {
            if (!_zones.TryGetValue(name, out var zone))
            {
                Spend(IcsLimits.ZoneCost);
                if (name.Length <= IcsLimits.ZoneName)
                {
                    zone = (IcsZones.IsShort(name) ? FileZone(name) : null) ?? IcsZones.Find(name) ?? FileZone(name);
                }

                _zones[name] = zone;
            }

            return zone;
        }

        /// <summary>The zone the file's own VTIMEZONE of this name describes, when that's plain enough to tell.</summary>
        private TimeZoneInfo? FileZone(string name)
        {
            var written = name.Trim('"');
            if (document.Zones.FirstOrDefault(zone => zone.Name == written) is not { } rules)
            {
                return null;
            }

            Spend(IcsLimits.ZoneRulesCost);
            return rules.Find(_windowStart, _windowEnd, IcsZones.WindowsNames.Values, Spend);
        }

        private TimeZoneInfo ZoneFor(string tzid)
        {
            if (KnownZone(tzid) is { } zone)
            {
                return zone;
            }

            AddUnknown(tzid);
            return FloatingZone;
        }

        /// <summary>A DATE or DATE-TIME value, with the zone its TZID or form gives. Null when it can't be read. A PERIOD keeps its start.</summary>
        private IcsTime? Time(string value, IcsProperty property)
        {
            var text = value.Trim();
            var slash = text.IndexOf('/');
            if (slash >= 0)
            {
                text = text[..slash];
            }

            if (IcsTime.ParseDate(text) is { } date)
            {
                return IcsTime.OnDay(date);
            }

            if (IcsTime.ParseDateTime(text) is not { } dateTime)
            {
                return null;
            }

            if (dateTime.Utc)
            {
                return new IcsTime(IcsForm.Utc, dateTime.Local, TimeZoneInfo.Utc);
            }

            return property.Parameter("TZID")?.Trim() is { Length: > 0 } tzid
                ? new IcsTime(IcsForm.Zoned, dateTime.Local, ZoneFor(tzid))
                : new IcsTime(IcsForm.Floating, dateTime.Local, FloatingZone);
        }

        private IcsTime? Time(IcsProperty? property) => property is null ? null : Time(property.Value, property);

        /// <summary>The values of RDATE or EXDATE lines, each of which can be a comma list.</summary>
        private List<IcsTime> Times(IEnumerable<IcsProperty> properties)
        {
            var times = new List<IcsTime>();
            foreach (var property in properties)
            {
                foreach (var value in property.Value.Split(','))
                {
                    Spend(1);
                    if (Time(value, property) is { } time)
                    {
                        times.Add(time);
                    }
                }
            }

            return times;
        }

        private bool InWindow(DateTimeOffset instant) => instant >= _windowStart && instant < _windowEnd;

        private DateTimeOffset DayStart(DateOnly date) => IcsZones.ToInstant(date.ToDateTime(TimeOnly.MinValue), _device);

        /// <summary>
        /// Every occurrence of one UID. A calendar that gives several events one UID has only its newest version kept,
        /// by SEQUENCE. Different events of the same version are all kept, the later ones under an id of their own
        /// with their start in it, and the same one listed again counts once.
        /// </summary>
        private List<CalendarOccurrence> Series(string uid, List<IcsComponent> events)
        {
            var masters = events.Where(component => component.First("RECURRENCE-ID") is null).ToList();
            var changes = events.Where(component => component.First("RECURRENCE-ID") is not null).ToList();
            if (masters.Count > 1)
            {
                var newest = masters.Max(Sequence);
                masters.RemoveAll(component => Sequence(component) < newest);
            }

            if (masters.Count <= 1)
            {
                return One(uid, masters.FirstOrDefault(), changes);
            }

            // Changes belong to the one that repeats.
            var changed = masters.Find(component => component.First("RRULE") is not null || component.First("RDATE") is not null) ?? masters[0];
            var ids = new HashSet<string>(StringComparer.Ordinal) { uid };
            var listed = new HashSet<(string, DateTimeOffset)>();
            var seen = new HashSet<(string, DateTimeOffset)>();
            var found = new List<CalendarOccurrence>();
            foreach (var master in masters)
            {
                Spend(1);
                if (Time(master.First("DTSTART")) is not { } start || !listed.Add((ShortTitle(master), start.StartInstant(_device))))
                {
                    continue;
                }

                var id = uid;
                if (listed.Count > 1)
                {
                    id = $"{uid}#{start.Key}";
                    id = ids.Add(id) ? id : $"{id}-{ShortTitle(master)}";
                }

                // One listed for each date of a series that has them already isn't another event.
                found.AddRange(One(id, master, ReferenceEquals(master, changed) ? changes : [])
                    .Where(occurrence => seen.Add((occurrence.Summary, occurrence.Start ?? DayStart(occurrence.Date)))));
            }

            return found;
        }

        /// <summary>SEQUENCE: how many times the event was changed. 0 when it doesn't say.</summary>
        private static int Sequence(IcsComponent component) =>
            int.TryParse(component.Value("SEQUENCE")?.Trim(), NumberStyles.None, CultureInfo.InvariantCulture, out var sequence) ? sequence : 0;

        /// <summary>One event, its repeats, and the changes that replace some of them.</summary>
        private List<CalendarOccurrence> One(string uid, IcsComponent? master, List<IcsComponent> changes)
        {
            if (master is { Cancelled: true })
            {
                return [];
            }

            // Kept in insertion order, as the phone's LinkedHashMap is.
            var kept = new Dictionary<string, CalendarOccurrence>(StringComparer.Ordinal);
            var keys = new List<string>();
            void Keep(string key, CalendarOccurrence occurrence)
            {
                if (kept.TryAdd(key, occurrence))
                {
                    keys.Add(key);
                }
                else
                {
                    kept[key] = occurrence;
                }
            }

            void Drop(string key)
            {
                if (kept.Remove(key))
                {
                    keys.Remove(key);
                }
            }

            // Where the series put each occurrence, before any change moves one.
            var originals = new Dictionary<string, IcsTime>(StringComparer.Ordinal);
            var keyAt = new Dictionary<DateTimeOffset, string>();
            var ruleText = master?.Value("RRULE")?.Trim() is { Length: > 0 } text ? text : null;
            var masterStart = master is null ? null : Time(master.First("DTSTART"));
            if (master is not null && masterStart is { } start)
            {
                var isSeries = ruleText is not null || master.First("RDATE") is not null || changes.Count > 0;
                if (!isSeries)
                {
                    if (Build(uid, "", master, start, repeats: false, rule: null, windowed: options.WindowOneOffs) is { } once)
                    {
                        Keep("", once);
                    }
                }
                else
                {
                    foreach (var (key, time) in Expand(master, start, ruleText))
                    {
                        if (Build(uid, key, master, time, repeats: true, ruleText) is { } occurrence)
                        {
                            Keep(key, occurrence);
                            originals[key] = time;
                            keyAt.TryAdd(time.StartInstant(_device), key);
                        }
                    }
                }
            }

            // "This and all future" comes first, a cancel before a move, so a change to one later occurrence still
            // counts. Of two changes to the same one, the newer version does.
            static bool ChangesTheRest(IcsComponent change) =>
                string.Equals(change.First("RECURRENCE-ID")!.Parameter("RANGE"), "THISANDFUTURE", StringComparison.OrdinalIgnoreCase);
            var ordered = changes
                .Select(change => (Change: change, Id: Time(change.First("RECURRENCE-ID")), Onward: ChangesTheRest(change)))
                .OrderBy(entry => !entry.Onward ? 2 : entry.Change.Cancelled ? 0 : 1)
                .ThenBy(entry => entry.Onward && entry.Id is { } id ? id.StartInstant(_device) : DateTimeOffset.MinValue)
                .ThenBy(entry => Sequence(entry.Change));
            foreach (var (change, written, onward) in ordered)
            {
                // Finding what it replaces looks through the occurrences kept so far.
                Spend(1 + keys.Count);
                if (written is not { } id)
                {
                    continue;
                }

                var from = masterStart is { IsDay: false } timed ? ReplacedInstant(id, timed) : (DateTimeOffset?)null;
                bool FromThere(string k) => originals.TryGetValue(k, out var original)
                    && (from is { } moment ? original.Instant >= moment : original.Date >= id.Date);
                if (masterStart is not null && onward && change.Cancelled)
                {
                    keys.Where(FromThere).ToList().ForEach(Drop);
                    continue;
                }

                var changedStart = change.Cancelled ? null : Time(change.First("DTSTART"));
                if (masterStart is { } series && onward && changedStart is { } moved)
                {
                    // The later ones move by as many days, to the same time of day as this one.
                    var first = from is { } named ? DateOnly.FromDateTime(IcsZones.WallClock(named, series.Zone!)) : id.Date;
                    moved = moved.IsDay || series.IsDay ? moved : series.SameForm(moved.Instant);
                    var days = moved.Date.DayNumber - first.DayNumber;
                    foreach (var later in keys.Where(FromThere).ToList())
                    {
                        Drop(later);
                        if (Build(uid, later, change, moved.OnDate(originals[later].Date.AddDays(days)), repeats: true, ruleText) is { } shifted)
                        {
                            Keep(later, shifted);
                        }
                    }
                }

                var key = masterStart switch
                {
                    null => id.Key,
                    { IsDay: true } => IcsTime.OnDay(id.Date).Key,
                    { } seriesStart => keyAt.GetValueOrDefault(from!.Value) ?? seriesStart.SameForm(from.Value).Key,
                };
                Drop(key);
                if (changedStart is { } at && Build(uid, key, change, at, repeats: true, ruleText) is { } replaced)
                {
                    Keep(key, replaced);
                }
            }

            return keys.Select(key => kept[key]).ToList();
        }

        /// <summary>The moment a RECURRENCE-ID names in a timed series: a whole day means the series' own time that day.</summary>
        private static DateTimeOffset ReplacedInstant(IcsTime id, IcsTime seriesStart) => id.IsDay
            ? IcsZones.ToInstant(id.Date.ToDateTime(TimeOnly.FromTimeSpan(seriesStart.Local.TimeOfDay)), seriesStart.Zone!)
            : id.Instant;

        /// <summary>
        /// The series' starts in the window, keyed, from its RRULE and RDATEs, less its EXDATEs. COUNT counts the
        /// rule's own dates before any EXDATE takes one away.
        /// </summary>
        private List<(string Key, IcsTime Time)> Expand(IcsComponent master, IcsTime start, string? ruleText)
        {
            var found = new List<(string Key, IcsTime Time)>();
            var foundKeys = new HashSet<string>(StringComparer.Ordinal);
            void Add(IcsTime time)
            {
                if (foundKeys.Add(time.Key))
                {
                    found.Add((time.Key, time));
                }
            }

            if (ruleText is null)
            {
                if (InWindow(start.StartInstant(_device)))
                {
                    Add(start);
                }
            }
            else
            {
                var rule = RecurrenceRule.Parse(ruleText, start.IsDay ? null : TimeOnly.FromDateTime(start.Local));
                var until = rule.Until is { } untilText ? UntilCheck(untilText, start) : null;
                var lastDate = DateOnly.FromDateTime(_windowEnd.UtcDateTime).AddDays(2);
                var skipTo = DateOnly.FromDateTime(_windowStart.UtcDateTime).AddDays(-2);

                // One that ended before the window, or starts after it, has nothing missing from it.
                var ended = (until is not null && !until(start.OnDate(skipTo))) || rule.CountedOutBefore(start.Date, skipTo);
                if (!rule.Supported && !ended && start.StartInstant(_device) < _windowEnd)
                {
                    _partial = true;
                }

                var made = 0;
                var inWindow = 0;
                rule.Dates(start.Date, lastDate, date =>
                {
                    if (rule.Count is { } count && made >= count)
                    {
                        return false;
                    }

                    var time = start.OnDate(date);
                    if (until is not null && !until(time))
                    {
                        return false;
                    }

                    made++;
                    var instant = time.StartInstant(_device);
                    if (instant >= _windowEnd)
                    {
                        return false;
                    }

                    if (InWindow(instant))
                    {
                        Add(time);
                        inWindow++;
                    }

                    return inWindow < MostPerSeries;
                }, skipTo, Spend);
            }

            foreach (var added in Times(master.All("RDATE")))
            {
                var time = start.IsDay
                    ? IcsTime.OnDay(added.Date)
                    : added.IsDay ? start.OnDate(added.Date) : start.SameForm(added.Instant);
                if (InWindow(time.StartInstant(_device)))
                {
                    Add(time);
                }
            }

            var removed = Times(master.All("EXDATE"));
            var removedInstants = removed.Where(time => !time.IsDay).Select(time => time.Instant).ToHashSet();
            var removedDates = removed.Select(time => time.Date).ToHashSet();
            var removedDays = removed.Where(time => time.IsDay).Select(time => time.Date).ToHashSet();
            return found
                .Where(entry => entry.Time.IsDay
                    ? !removedDates.Contains(entry.Time.Date)
                    : !removedInstants.Contains(entry.Time.Instant) && !removedDays.Contains(entry.Time.Date))
                .Take(MostPerSeries)
                .ToList();
        }

        /// <summary>UNTIL as a test: a date, a UTC moment, or a time with no Z read in the series' zone. Inclusive.</summary>
        private Func<IcsTime, bool>? UntilCheck(string value, IcsTime start)
        {
            var text = value.Trim();
            if (IcsTime.ParseDate(text) is { } lastDate)
            {
                return time => time.Date <= lastDate;
            }

            if (IcsTime.ParseDateTime(text) is not { } dateTime)
            {
                return null;
            }

            if (start.IsDay)
            {
                var lastDay = LastDay(dateTime.Local, dateTime.Utc);
                return time => time.Date <= lastDay;
            }

            var last = IcsZones.ToInstant(dateTime.Local, dateTime.Utc ? TimeZoneInfo.Utc : start.Zone!);
            return time => time.Instant <= last;
        }

        /// <summary>
        /// The last day of a whole-day series whose UNTIL has a time. That's its date as written, unless it's a UTC time
        /// that is the very start or end of a day in the calendar's zone or this device's: then it's that day there.
        /// </summary>
        private DateOnly LastDay(DateTime until, bool utc)
        {
            static bool IsEdge(DateTime time) => time.TimeOfDay == TimeSpan.Zero || time.TimeOfDay == new TimeSpan(23, 59, 59);
            if (utc && !IsEdge(until))
            {
                var instant = new DateTimeOffset(until, TimeSpan.Zero);
                foreach (var zone in new[] { FloatingZone, _device })
                {
                    if (IcsZones.WallClock(instant, zone) is var local && IsEdge(local))
                    {
                        return DateOnly.FromDateTime(local);
                    }
                }
            }

            return DateOnly.FromDateTime(until);
        }

        /// <summary>One occurrence from an event's own lines and a start. Null when it starts outside the window.</summary>
        private CalendarOccurrence? Build(string uid, string key, IcsComponent component, IcsTime start, bool repeats, string? rule, bool windowed = true)
        {
            if (windowed && !InWindow(start.StartInstant(_device)))
            {
                return null;
            }

            Spend(IcsLimits.OccurrenceCost + component.Properties.Count);
            if (!_texts.TryGetValue(component, out var text))
            {
                _texts[component] = text = TextOf(component);
            }

            _characters += uid.Length + (rule?.Length ?? 0) + text.Length;
            if (_characters > IcsLimits.Text)
            {
                throw new CalendarTooBigException();
            }

            if (start.IsDay)
            {
                return new CalendarOccurrence(
                    uid, key, text.Summary, text.Title, text.Group, true, start.Date, null, start.Date.AddDays(AllDayLength(component, start)), null,
                    text.Location, text.Description, repeats, rule);
            }

            var at = start.Instant;
            var end = TimedEnd(component, start, at);
            return new CalendarOccurrence(
                uid, key, text.Summary, text.Title, text.Group, false, DateOnly.FromDateTime(IcsZones.WallClock(at, _device)), at, null, end,
                text.Location, text.Description, repeats, rule);
        }

        private static EventText TextOf(IcsComponent component)
        {
            var summary = IcsLimits.Cut(IcsDocument.Unescape(component.Value("SUMMARY") ?? "", " "), IcsLimits.TitleLength);
            var (title, group) = SplitGroup(summary);
            var location = component.Value("LOCATION") is { } where ? IcsDocument.Unescape(where, " ").Trim() : "";
            var description = component.Value("DESCRIPTION") is { } about ? IcsDocument.Unescape(about, "\n").Trim() : "";
            return new EventText(Collapse(summary) is { Length: > 0 } whole ? whole : NoTitle, title.Length > 0 ? title : NoTitle, group, location.Length > 0 ? location : null, description.Length > 0 ? description : null);
        }

        /// <summary>How many days a whole-day event covers: from DTEND or DURATION, at least one.</summary>
        private int AllDayLength(IcsComponent component, IcsTime start)
        {
            if (Time(component.First("DTEND")) is { IsDay: true } end)
            {
                // Counted from the event's own first day, so every repeat is as long as the first one.
                var first = Time(component.First("DTSTART")) is { IsDay: true } own ? own.Date : start.Date;
                return Math.Max(1, end.Date.DayNumber - first.DayNumber);
            }

            if (component.Value("DURATION") is { } text && IcsDuration.Parse(text) is { } length)
            {
                return (int)Math.Clamp(length.Days + (length.Seconds / 86_400), 1, 36_500);
            }

            return 1;
        }

        /// <summary>
        /// When an occurrence starting at <paramref name="at"/> ends: the event's own DTEND minus DTSTART in real
        /// time, or its DURATION (days on the wall clock, the rest in real time). With neither, it ends as it starts.
        /// </summary>
        private DateTimeOffset TimedEnd(IcsComponent component, IcsTime start, DateTimeOffset at)
        {
            var ownStart = Time(component.First("DTSTART"));
            var end = Time(component.First("DTEND"));
            if (ownStart is { IsDay: false } from && end is { IsDay: false } to)
            {
                var length = to.Instant - from.Instant;
                return length < TimeSpan.Zero ? at : at + length;
            }

            if (component.Value("DURATION") is not { } text || IcsDuration.Parse(text) is not { } duration)
            {
                return at;
            }

            // Days follow the wall clock in the event's zone, keeping the start's offset when the new time falls twice.
            var zone = start.Zone!;
            var wall = IcsZones.WallClock(at, zone).AddDays(duration.Days);
            return IcsZones.ToInstant(wall, zone, zone.GetUtcOffset(at)).AddSeconds(duration.Seconds);
        }
    }
}
