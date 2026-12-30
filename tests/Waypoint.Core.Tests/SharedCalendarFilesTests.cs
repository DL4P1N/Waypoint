using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using Waypoint.Core.Calendar;
using Waypoint.Core.Platform;

namespace Waypoint.Core.Tests;

/// <summary>
/// The files in shared/calendar, which the Android app reads too. These check that every file has the shape
/// shared/calendar/README.md describes, and run the C# guesser over every guess vector. The ICS vectors are checked
/// for shape here, and <see cref="IcsVectorTests"/> runs the C# parser over them.
/// </summary>
public class SharedCalendarFilesTests
{
    private static readonly JsonSerializerOptions Strict = GuessRules.JsonOptions;

    private static string Shared(string path) => Path.Combine(AppContext.BaseDirectory, "shared", "calendar", path);

    private static T Read<T>(string path) =>
        JsonSerializer.Deserialize<T>(File.ReadAllText(Shared(path)), Strict) ?? throw new InvalidDataException(path);

    [Fact]
    public void The_rules_file_reads_strictly_and_matches_the_packed_copy()
    {
        var text = File.ReadAllText(Shared("runtime/rules.json"));
        var rules = GuessRules.FromJson(text);

        Assert.Equal(text, SharedCalendarFiles.Read("rules.json"));
        Assert.Equal(1, rules.Version);
        Assert.Equal(Enum.GetValues<EventType>().Order(), rules.Types.Order());
        Assert.InRange(rules.Threshold, 1, 100);
        Assert.True(rules.ConfidencePerPoint > 0);
        Assert.InRange(rules.UserRules.Series, rules.Threshold, 100);
        Assert.InRange(rules.UserRules.Title, rules.Threshold, 100);
        Assert.NotEmpty(rules.CourseCode.DatedTypes);
        _ = TimeOnly.ParseExact(rules.Shape.DeadlineLike.LateTime, "HH:mm", CultureInfo.InvariantCulture);

        foreach (var pattern in new[] { rules.GroupSuffix, rules.CourseCode.Pattern, rules.Shape.Address.Pattern })
        {
            _ = new Regex(pattern);
        }

        Assert.Contains("title", new Regex(rules.GroupSuffix).GetGroupNames());
        Assert.Contains("group", new Regex(rules.GroupSuffix).GetGroupNames());

        // Phrases and words are stored the way titles are read, so they can match at all.
        foreach (var list in rules.Phrases)
        {
            Assert.All(list.Match, phrase => Assert.Equal(phrase, string.Join(' ', EventGuesser.Tokens(phrase))));
        }

        var singleWords = rules.Words.SelectMany(list => list.Match.Concat(list.UnlessTitleHas ?? []))
            .Concat(rules.Calendar.WorkCalendar.NameWords)
            .Concat(rules.Calendar.HolidayCalendar.NameWords);
        Assert.All(singleWords, word => Assert.Equal([word], EventGuesser.Tokens(word)));
        Assert.All(rules.Calendar.WorkCalendar.HostContains.Concat(rules.Shape.VideoLink.Hosts), host => Assert.Equal(host.ToLowerInvariant(), host));
    }

    [Fact]
    public void The_rules_file_refuses_unknown_and_missing_fields()
    {
        var text = File.ReadAllText(Shared("runtime/rules.json"));

        Assert.ThrowsAny<JsonException>(() => GuessRules.FromJson(text.Replace("\"threshold\"", "\"treshold\"", StringComparison.Ordinal)));
        Assert.ThrowsAny<JsonException>(() => GuessRules.FromJson(text.Replace("\"lateTime\": \"23:59\"", "\"late\": \"23:59\"", StringComparison.Ordinal)));
    }

    [Fact]
    public void Windows_zone_names_map_to_zones_this_machine_knows()
    {
        var text = File.ReadAllText(Shared("runtime/windows-zones.json"));
        var file = JsonSerializer.Deserialize<WindowsZonesFile>(text, Strict)!;

        Assert.Equal(text, SharedCalendarFiles.Read("windows-zones.json"));
        Assert.Equal("America/New_York", file.Zones["Eastern Standard Time"]);
        Assert.Equal("America/Chicago", file.Zones["Central Standard Time"]);
        Assert.Equal("Australia/Sydney", file.Zones["AUS Eastern Standard Time"]);
        Assert.True(file.Zones.Count > 100);
        Assert.All(file.Zones.Values, zone => Assert.NotNull(TimeZones.Find(zone)));
    }

    [Fact]
    public void Guess_vectors_are_well_formed()
    {
        var file = Read<GuessVectorFile>("tests/guess-vectors.json");
        var rules = GuessRules.Packed;

        Assert.Equal(1, file.Version);
        Assert.NotNull(TimeZones.Find(file.TimeZone));
        Assert.Equal(file.Cases.Count, file.Cases.Select(item => item.Id).Distinct().Count());
        Assert.Equal(Enumerable.Range(1, 44), file.Cases.Where(item => item.PlanRow is not null).Select(item => item.PlanRow!.Value).Order());
        Assert.True(file.Cases.Count >= 80, "The plan's 44 examples plus edge cases.");

        foreach (var item in file.Cases)
        {
            Assert.True(file.Calendars.ContainsKey(item.Calendar), $"{item.Id}: no calendar {item.Calendar}");
            Assert.False(string.IsNullOrWhiteSpace(item.Note), $"{item.Id}: every case explains itself");
            _ = Times(item.Event, file.TimeZone);

            var expect = item.Expect;
            switch (expect.Source)
            {
                case TypeSource.User:
                    Assert.Equal((rules.UserRules.Series, expect.Guess), (expect.Confidence, expect.Type));
                    break;
                case TypeSource.Title:
                    Assert.Equal((rules.UserRules.Title, expect.Guess), (expect.Confidence, expect.Type));
                    break;
                default:
                    Assert.InRange(expect.Confidence, 0, 100);
                    Assert.Equal(0, expect.Confidence % rules.ConfidencePerPoint);
                    var unsureType = file.Calendars[item.Calendar].Usually ?? rules.Fallback;
                    Assert.True(
                        expect.Type == (expect.Confidence >= rules.Threshold ? expect.Guess : unsureType),
                        $"{item.Id}: the type used doesn't follow from the guess and confidence");
                    break;
            }
        }
    }

    public static TheoryData<string> GuessCaseIds() =>
        [.. Read<GuessVectorFile>("tests/guess-vectors.json").Cases.Select(item => item.Id)];

    [Theory]
    [MemberData(nameof(GuessCaseIds))]
    public void Each_guess_vector_gets_its_expected_type(string id)
    {
        var file = Read<GuessVectorFile>("tests/guess-vectors.json");
        var item = file.Cases.Single(entry => entry.Id == id);
        var calendar = file.Calendars[item.Calendar];
        var (start, end) = Times(item.Event, file.TimeZone);
        var calendarEvent = new GuessEvent(
            item.Event.Uid,
            item.Event.Title,
            start,
            end,
            item.Event.AllDay,
            item.Event.Rrule,
            item.Event.Location,
            item.Event.Description,
            item.Event.SeenWeekly);
        var userRules = item.Rules.Select(rule => new TypeRule(rule.Scope, rule.Key, rule.Type, rule.Hidden));

        var result = EventGuesser.Packed.Guess(calendarEvent, new GuessCalendar(calendar.Name, calendar.Host, calendar.Usually), userRules);

        Assert.Equal(
            (item.Expect.Type, item.Expect.Guess, item.Expect.Confidence, item.Expect.Source),
            (result.Type, result.Guess, result.Confidence, result.Source));
    }

    [Fact]
    public void Ics_vectors_are_well_formed_and_cover_every_fixture()
    {
        var file = Read<IcsVectorFile>("tests/ics-vectors.json");
        var device = TimeZones.Find(file.DeviceTimeZone)!;
        var windowStart = Instant(file.WindowStart);
        var windowEnd = Instant(file.WindowEnd);

        Assert.Equal(1, file.Version);
        Assert.Equal(Instant(file.Now).AddDays(-30), windowStart);
        Assert.Equal(Instant(file.Now).AddDays(180), windowEnd);

        var onDisk = Directory.GetFiles(Shared("tests/ics"), "*.ics").Select(path => "ics/" + Path.GetFileName(path)).Order();
        Assert.Equal(onDisk, file.Fixtures.Select(fixture => fixture.File).Order());

        foreach (var fixture in file.Fixtures)
        {
            var ics = File.ReadAllText(Shared("tests/" + fixture.File));
            Assert.StartsWith("BEGIN:VCALENDAR\r\n", ics, StringComparison.Ordinal);
            Assert.EndsWith("END:VCALENDAR\r\n", ics, StringComparison.Ordinal);
            Assert.DoesNotMatch("[^\r]\n", ics);
            Assert.False(string.IsNullOrWhiteSpace(fixture.Note));
            Assert.NotEmpty(fixture.Occurrences);
            Assert.Equal(
                fixture.Occurrences.Count,
                fixture.Occurrences.Select(occurrence => (occurrence.Uid, occurrence.Occurrence)).Distinct().Count());

            foreach (var occurrence in fixture.Occurrences)
            {
                var where = $"{fixture.File} {occurrence.Uid} {occurrence.Occurrence}";

                // One the reader made up has no line of its own, and one for a second event with a UID has its start after a #.
                var uid = occurrence.Uid.Split('#')[0];
                Assert.True(uid.StartsWith("no-uid-", StringComparison.Ordinal) || ics.Contains("UID:" + uid + "\r\n", StringComparison.Ordinal), $"{where}: UID not in the file");
                Assert.Matches(@"^$|^[0-9]{8}(T[0-9]{6}Z?)?$", occurrence.Occurrence);
                var date = DateOnly.ParseExact(occurrence.Date, "yyyy-MM-dd", CultureInfo.InvariantCulture);

                if (occurrence.AllDay)
                {
                    Assert.True(occurrence.Start is null && occurrence.End is null, $"{where}: all-day has no times");
                    var endDate = DateOnly.ParseExact(occurrence.EndDate!, "yyyy-MM-dd", CultureInfo.InvariantCulture);
                    Assert.True(endDate > date, $"{where}: the end date is exclusive");
                    Assert.Matches("^$|^[0-9]{8}$", occurrence.Occurrence);
                    var midnight = new DateTimeOffset(date.ToDateTime(TimeOnly.MinValue), device.GetUtcOffset(date.ToDateTime(TimeOnly.MinValue)));
                    Assert.InRange(midnight, windowStart, windowEnd);
                }
                else
                {
                    Assert.Null(occurrence.EndDate);
                    var start = Instant(occurrence.Start!);
                    Assert.True(Instant(occurrence.End!) >= start, $"{where}: ends before it starts");
                    Assert.Equal(DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(start, device).DateTime), date);
                    Assert.InRange(start, windowStart, windowEnd);
                }

                Assert.True(occurrence.Repeats || occurrence.Occurrence == "", $"{where}: only a series has occurrence keys");
            }
        }
    }

    private static DateTimeOffset Instant(string text) =>
        DateTimeOffset.ParseExact(text, "yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture, DateTimeStyles.AssumeUniversal);

    /// <summary>Local wall times in the vector file's zone, with the offset that zone has then.</summary>
    private static (DateTimeOffset Start, DateTimeOffset? End) Times(VectorEvent calendarEvent, string zoneName)
    {
        var zone = TimeZones.Find(zoneName)!;
        var format = calendarEvent.AllDay ? "yyyy-MM-dd" : "yyyy-MM-dd'T'HH:mm:ss";
        DateTimeOffset At(string text)
        {
            var local = DateTime.ParseExact(text, format, CultureInfo.InvariantCulture);
            return new DateTimeOffset(local, zone.GetUtcOffset(local));
        }

        return (At(calendarEvent.Start), calendarEvent.End is { } end ? At(end) : null);
    }

    internal sealed record WindowsZonesFile(int Version, string About, string Source, string License, Dictionary<string, string> Zones);

    internal sealed record GuessVectorFile(int Version, string About, string TimeZone, Dictionary<string, VectorCalendar> Calendars, List<GuessCase> Cases);

    internal sealed record VectorCalendar(string Name, string Host, EventType? Usually = null);

    internal sealed record GuessCase(string Id, string Calendar, string Note, VectorEvent Event, List<VectorRule> Rules, Expectation Expect, int? PlanRow = null);

    internal sealed record VectorEvent(
        string Uid,
        string Title,
        string Start,
        string? End,
        bool AllDay,
        string? Rrule,
        string? Location,
        string? Description = null,
        bool SeenWeekly = false);

    internal sealed record VectorRule(TypeRuleScope Scope, string Key, EventType? Type, bool Hidden = false);

    internal sealed record Expectation(EventType Type, EventType Guess, int Confidence, TypeSource Source);

    internal sealed record IcsVectorFile(
        int Version,
        string About,
        string DeviceTimeZone,
        string Now,
        string WindowStart,
        string WindowEnd,
        List<IcsFixture> Fixtures);

    internal sealed record IcsFixture(string File, string? CalendarName, List<string> UnknownZones, bool PartialRepeats, string Note, List<IcsOccurrence> Occurrences);

    internal sealed record IcsOccurrence(
        string Uid,
        string Occurrence,
        string Title,
        string? Group,
        bool AllDay,
        string? Start,
        string? End,
        string Date,
        string? EndDate,
        string? Location,
        string? Description,
        bool Repeats,
        string? Note = null);
}
