using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Calendar;
using Waypoint.Core.Platform;
using static Waypoint.Core.Tests.SharedCalendarFilesTests;

namespace Waypoint.Core.Tests;

/// <summary>
/// Reads every made-up calendar in shared/calendar/tests/ics and checks it against ics-vectors.json, one test per
/// fixture: the same files and expectations the phone's parser must meet (IcsVectorsTest.kt).
/// </summary>
public class IcsVectorTests
{
    private static string Shared(string path) => Path.Combine(AppContext.BaseDirectory, "shared", "calendar", path);

    private static readonly Lazy<IcsVectorFile> File = new(() =>
        JsonSerializer.Deserialize<IcsVectorFile>(System.IO.File.ReadAllText(Shared("tests/ics-vectors.json")), GuessRules.JsonOptions)!);

    public static TheoryData<string> Fixtures() => [.. File.Value.Fixtures.Select(fixture => fixture.File)];

    [Theory]
    [MemberData(nameof(Fixtures))]
    public void Reads_every_occurrence(string fileName)
    {
        var file = File.Value;
        var fixture = file.Fixtures.Single(fixture => fixture.File == fileName);
        var now = DateTimeOffset.Parse(file.Now, CultureInfo.InvariantCulture);

        var read = IcsParser.Read(System.IO.File.ReadAllText(Shared("tests/" + fixture.File)), now, TimeZones.Find(file.DeviceTimeZone)!);

        Assert.Equal(fixture.CalendarName, read.Name);
        Assert.Equal(fixture.UnknownZones, read.UnknownZones);
        Assert.Equal(fixture.PartialRepeats, read.RepeatsNotFullyRead);
        var expected = fixture.Occurrences.Select(occurrence => Line(occurrence with { Note = null }));
        var actual = read.Events.Select(occurrence => Line(new IcsOccurrence(
            occurrence.Uid,
            occurrence.Occurrence,
            occurrence.Title,
            occurrence.Group,
            occurrence.AllDay,
            occurrence.Start is { } start ? Utc(start) : null,
            occurrence.End is { } end ? Utc(end) : null,
            occurrence.Date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
            occurrence.EndDate?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
            occurrence.Location,
            occurrence.Description,
            occurrence.Repeats)));
        Assert.Equal(string.Join("\n", expected.Order(StringComparer.Ordinal)), string.Join("\n", actual.Order(StringComparer.Ordinal)));
    }

    private static string Utc(DateTimeOffset instant) => instant.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss'Z'", CultureInfo.InvariantCulture);

    private static string Line(IcsOccurrence occurrence) => JsonSerializer.Serialize(occurrence);
}
