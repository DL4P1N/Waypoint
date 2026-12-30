using System.Globalization;
using Waypoint.Core.Background;
using Waypoint.Core.Budget;
using Waypoint.Core.Calendar;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;

namespace Waypoint.App.Tests;

/// <summary>Settings kept in memory, with the calendar feed's rules, so the page can be tried without a worker.</summary>
internal sealed class MemorySettings : ISettingsData
{
    public List<WeeklyHours> Weekly { get; } = [];

    public List<WorkDate> Dates { get; } = [];

    public IReadOnlyList<WeeklyHours> GetWeeklyHours() => Weekly.ToList();

    public IReadOnlyList<WorkDate> GetWorkDates(DateOnly from) => Dates.Where(date => date.Date >= from).OrderBy(date => date.Date).ToList();

    public int GetCommuteMinutes() => 15;

    public decimal? GetHourlyRate() => 20.00m;

    /// <summary>The money numbers saved, by key, read back as the database reads them.</summary>
    public Dictionary<string, string> Numbers { get; } = [];

    public MoneyNumbers GetMoneyNumbers() => MoneyNumbers.Read(key => Numbers.GetValueOrDefault(key));

    public OpReply SetMoneyNumber(MoneyNumber which, string typed)
    {
        var number = MoneyNumbers.Typed(which, typed);
        if (number.Value is { } value)
        {
            Numbers[MoneyNumbers.Key(which)] = value;
        }

        return new(number.Text, number.Value is null);
    }

    public BedtimeSettings GetBedtime() => new(Reminders: Reminders);

    public bool Reminders { get; private set; } = true;

    public OpReply SetBedtimeReminders(bool on)
    {
        Reminders = on;
        return new(on ? "Bedtime reminders are on." : "Bedtime reminders are off.");
    }

    public string DescribeTonight(DateTime now) => "";

    public BedtimeChoices? SavedBedtime { get; private set; }

    public string? SetBedtimeChoices(BedtimeChoices choices)
    {
        SavedBedtime = choices;
        return null;
    }

    public OpReply SetWeeklyHours(IReadOnlyList<string> days, string? hours)
    {
        if (hours is { Length: 11 } && hours[5] == '-')
        {
            foreach (var day in days.Select(Enum.Parse<DayOfWeek>))
            {
                Weekly.RemoveAll(found => found.Day == day);
                Weekly.Add(new WeeklyHours(day, TimeOnly.Parse(hours[..5], CultureInfo.InvariantCulture), TimeOnly.Parse(hours[6..], CultureInfo.InvariantCulture)));
            }
        }

        return new($"Work saved: {string.Join(", ", days)}, {hours}.");
    }

    public OpReply RemoveWeeklyHours(IReadOnlyList<string> days)
    {
        Weekly.RemoveAll(found => days.Contains(found.Day.ToString()));
        return new($"Removed {string.Join(", ", days)}.");
    }

    public OpReply AddWorkShift(DateTime? start, DateTime? end)
    {
        Dates.Add(new WorkDate(DateOnly.FromDateTime(start!.Value), TimeOnly.FromDateTime(start.Value), TimeOnly.FromDateTime(end!.Value)));
        return new("Shift added.");
    }

    public OpReply SetDayOff(DateTime? date)
    {
        Dates.Add(new WorkDate(DateOnly.FromDateTime(date!.Value), null, null));
        return new("Day off saved.");
    }

    public OpReply RemoveWorkDate(DateOnly date)
    {
        Dates.RemoveAll(found => found.Date == date);
        return new($"{date.ToString("dddd, MMM d", CultureInfo.InvariantCulture)} is back to the usual hours.");
    }

    /// <summary>What saving the commute and hourly pay answer. An answer is a question, so nothing was saved.</summary>
    public Func<string?, OpReply> CommuteReply { get; init; } = _ => new("");

    public Func<decimal?, OpReply> RateReply { get; init; } = _ => new("");

    public OpReply SetCommute(string? minutes) => CommuteReply(minutes);

    public OpReply SetHourlyRate(decimal? dollars) => RateReply(dollars);

    public DiscordForm GetDiscord() => new(null, null, null, null, false);

    /// <summary>What saving Discord answers, and each token it was given.</summary>
    public string DiscordReply { get; set; } = "";

    public List<string?> DiscordTokens { get; } = [];

    public string SaveDiscord(DiscordForm form, string? token)
    {
        DiscordTokens.Add(token);
        return DiscordReply;
    }

    public Task<string> TestDiscordAsync() => Task.FromResult("");

    public AlertEmailForm GetAlertEmail() => new(SavedEmail?.ClientId);

    /// <summary>The email form last saved from the page.</summary>
    public AlertEmailForm? SavedEmail { get; private set; }

    /// <summary>Whether a mailbox is signed in to, until Disconnect takes it off.</summary>
    public bool EmailConnected { get; set; }

    public Task<string> DisconnectEmailAsync()
    {
        EmailConnected = false;
        return Task.FromResult("Email disconnected.");
    }

    public string SaveAlertEmail(AlertEmailForm form)
    {
        SavedEmail = form;
        return "Saved. Choose Connect email in the tray menu to sign in.";
    }

    /// <summary>Calendars by id, with their links, which the page must never be given back.</summary>
    public List<(long Id, string Name, string Link, bool Removed, int Reads)> Calendars { get; } = [];

    public IReadOnlyList<CalendarLinkRow> GetCalendarLinks() =>
        Calendars.Where(calendar => !calendar.Removed)
            .Select(calendar => new CalendarLinkRow(calendar.Id, calendar.Name, CalendarLinks.Host(calendar.Link), $"Read {calendar.Reads} times.", true, OptionsOf(calendar.Id)))
            .ToList();

    /// <summary>When it's set, a calendar being added waits for this, as one from the web would.</summary>
    public Task? CalendarAnswers { get; set; }

    public async Task<string> AddCalendarLinkAsync(string? link)
    {
        if (CalendarAnswers is { } answers)
        {
            await answers;
        }

        if (CalendarLinks.Clean(link) is not { } clean)
        {
            return CalendarLinks.NotALink;
        }

        Calendars.Add((Calendars.Count + 1, "Calendar", clean, false, 1));
        return CalendarLinks.Added("Calendar", 3);
    }

    public string RenameCalendarLink(long id, string? name)
    {
        var at = Calendars.FindIndex(calendar => calendar.Id == id);
        Calendars[at] = Calendars[at] with { Name = name!.Trim() };
        return $"Renamed it {name.Trim()}.";
    }

    public string RemoveCalendarLink(long id)
    {
        var at = Calendars.FindIndex(calendar => calendar.Id == id);
        Calendars[at] = Calendars[at] with { Removed = true };
        return CalendarLinks.Removed(Calendars[at].Name);
    }

    public string RestoreCalendarLink(long id)
    {
        var at = Calendars.FindIndex(calendar => calendar.Id == id);
        Calendars[at] = Calendars[at] with { Removed = false };
        return $"Put {Calendars[at].Name} back.";
    }

    public Task<string> RefreshCalendarLinkAsync(long id)
    {
        var at = Calendars.FindIndex(calendar => calendar.Id == id);
        Calendars[at] = Calendars[at] with { Reads = Calendars[at].Reads + 1 };
        return Task.FromResult($"Read at 9:00 AM. 3 events.");
    }

    /// <summary>The regular schedule, each entry with its id.</summary>
    public List<ClassMeeting> Entries { get; } = [];

    private readonly Dictionary<long, ClassMeeting> _deletedEntries = [];

    public IReadOnlyList<ClassMeeting> GetRegularSchedule() => Entries.ToList();

    public ScheduleReply SaveRegularEntry(ClassMeeting entry)
    {
        var others = Entries.Count(other => other.Id != entry.Id);
        var travel = entry.TravelMinutes.ToString(CultureInfo.InvariantCulture);
        if (RegularSchedule.Problem(entry.Course, entry.Days, entry.Start, entry.End, travel, entry.StartsOn, entry.EndsOn, others) is { } problem)
        {
            return new(problem, false);
        }

        if (entry.Id == 0)
        {
            Entries.Add(entry with { Id = Entries.Concat(_deletedEntries.Values).Select(other => other.Id).DefaultIfEmpty().Max() + 1 });
        }
        else if (Entries.FindIndex(other => other.Id == entry.Id) is >= 0 and var at)
        {
            Entries[at] = entry;
        }
        else
        {
            return new("That isn't in your schedule anymore.", false);
        }

        return new(RegularSchedule.Saved(Entries.Count), true);
    }

    public ScheduleReply RemoveRegularEntry(long id)
    {
        if (Entries.FirstOrDefault(entry => entry.Id == id) is not { } entry)
        {
            return new("That isn't in your schedule anymore.", false);
        }

        Entries.Remove(entry);
        _deletedEntries[id] = entry;
        return new(RegularSchedule.Deleted(entry.Course), true);
    }

    public ScheduleReply RestoreRegularEntry(long id)
    {
        if (!_deletedEntries.Remove(id, out var entry))
        {
            return new("There's nothing to put back.", false);
        }

        Entries.Add(entry);
        Entries.Sort((first, second) => first.Id.CompareTo(second.Id));
        return new(RegularSchedule.Saved(Entries.Count), true);
    }

    /// <summary>Each calendar's own options, by its id. One not set has the defaults.</summary>
    public Dictionary<long, CalendarOptions> Options { get; } = [];

    private CalendarOptions OptionsOf(long id) => Options.GetValueOrDefault(id) ?? new CalendarOptions(null, 0, true, true);

    public CalendarOptions? GetCalendarOptions(long id) => Calendars.Any(calendar => calendar.Id == id && !calendar.Removed) ? OptionsOf(id) : null;

    public ScheduleReply SetCalendarOptions(long id, CalendarOptions options)
    {
        if (options.TravelMinutes is < 0 or > RegularSchedule.MaxTravel)
        {
            return new(CorrectionWords.TravelProblem, false);
        }

        Options[id] = options;
        return new(CorrectionWords.OptionsSaved(Calendars.Single(calendar => calendar.Id == id).Name), true);
    }

    /// <summary>Check these.</summary>
    public List<UnsureSeries> Unsure { get; } = [];

    /// <summary>The Hidden list.</summary>
    public List<HiddenSeries> Hidden { get; } = [];

    public IReadOnlyList<UnsureSeries> GetUnsureSeries() => Unsure.ToList();

    public IReadOnlyList<HiddenSeries> GetHiddenSeries() => Hidden.ToList();

    /// <summary>Calendar events "What is this?" can be asked about besides Check these's, by id: calendar, series and title.</summary>
    public Dictionary<long, (long CalendarId, string Uid, string Title)> Events { get; } = [];

    /// <summary>How many other series share a corrected one's title.</summary>
    public int LikeIt { get; set; }

    /// <summary>Every correction made, Also for N like it ones included, with the undone ones taken out.</summary>
    public List<TypeCorrection> Corrections { get; } = [];

    public ScheduleReply ShowSeriesAgain(long ruleId)
    {
        if (Hidden.FirstOrDefault(series => series.RuleId == ruleId) is not { } shown)
        {
            return new("That isn't hidden anymore.", false);
        }

        Hidden.Remove(shown);
        return new(CorrectionWords.ShowsAgain(shown.Title), true);
    }

    public TypeCorrection? CorrectSeries(long eventId, EventType? type, bool hide)
    {
        (long CalendarId, string Uid, string Title)? found = Unsure.FirstOrDefault(series => series.EventId == eventId) is { } unsure
            ? (unsure.CalendarId, unsure.EventUid, unsure.Title)
            : Events.TryGetValue(eventId, out var known) ? known : null;
        if (found is not { } series)
        {
            return null;
        }

        Unsure.RemoveAll(other => other.CalendarId == series.CalendarId && other.EventUid == series.Uid);
        var correction = new TypeCorrection(series.CalendarId, TypeRuleScope.Series, series.Uid, series.Title, hide ? null : type, hide, LikeIt, null);
        Corrections.Add(correction);
        if (hide)
        {
            Hidden.Add(new HiddenSeries(Corrections.Count, series.CalendarId, Calendars.FirstOrDefault(calendar => calendar.Id == series.CalendarId).Name ?? "", TypeRuleScope.Series, series.Uid, series.Title));
        }

        return correction;
    }

    public TypeCorrection CorrectLikeIt(TypeCorrection series)
    {
        var correction = series with { Scope = TypeRuleScope.Title, Key = series.Title.ToLowerInvariant(), LikeIt = 0 };
        Corrections.Add(correction);
        return correction;
    }

    public void UndoCorrection(TypeCorrection correction)
    {
        Corrections.Remove(correction);
        Hidden.RemoveAll(series => series.Scope == correction.Scope && series.Key == correction.Key);
        if (correction.Scope == TypeRuleScope.Series)
        {
            foreach (var (eventId, known) in Events.Where(pair => pair.Value.Item1 == correction.CalendarId && pair.Value.Item2 == correction.Key).ToList())
            {
                RemindBefore.Remove(eventId);
            }
        }
    }

    /// <summary>Remind me before choices by event id.</summary>
    public Dictionary<long, int> RemindBefore { get; } = [];

    public TypeCorrection? SetRemindBefore(long eventId, int? minutes)
    {
        if (!Events.TryGetValue(eventId, out var series))
        {
            return null;
        }

        if (minutes is { } chosen)
        {
            RemindBefore[eventId] = chosen;
        }
        else
        {
            RemindBefore.Remove(eventId);
        }

        var correction = new TypeCorrection(series.Item1, TypeRuleScope.Series, series.Item2, series.Item3, null, false, 0, null);
        Corrections.Add(correction);
        return correction;
    }

    public int? GetRemindBefore(long eventId) => RemindBefore.TryGetValue(eventId, out var minutes) ? minutes : null;
}
