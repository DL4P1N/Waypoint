using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in tests/vectors/quick-capture.json, the cases the phone's QuickCapture runs too, so both read a
/// line the same way.
/// </summary>
public sealed class LocalCaptureVectorsTests
{
    private static readonly HashSet<string> Fields =
        ["in", "now", "why", "empty", "hint", "kind", "title", "date", "time", "recurs", "repeatMinutes", "body", "confirmation"];

    private static readonly Lazy<JsonDocument> Vectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "vectors", "quick-capture.json"))));

    public static TheoryData<int, string> Cases()
    {
        var data = new TheoryData<int, string>();
        var index = 0;
        foreach (var item in Vectors.Value.RootElement.GetProperty("cases").EnumerateArray())
        {
            data.Add(index++, item.GetProperty("in").GetString()!);
        }

        return data;
    }

    [Fact]
    public void The_shared_file_holds_enough_cases() =>
        Assert.True(Vectors.Value.RootElement.GetProperty("cases").GetArrayLength() >= 50);

    [Theory]
    [MemberData(nameof(Cases))]
    public void Each_shared_case_reads_as_expected(int index, string input)
    {
        var root = Vectors.Value.RootElement;
        var item = root.GetProperty("cases")[index];
        var unknown = item.EnumerateObject().Select(field => field.Name).Where(name => !Fields.Contains(name)).ToList();
        Assert.True(unknown.Count == 0, $"Unknown fields: {string.Join(", ", unknown)}");

        // The moment is the wall clock in the file's zone, taken to an instant and back.
        var zone = TimeZoneInfo.FindSystemTimeZoneById(root.GetProperty("zone").GetString()!);
        var wall = DateTime.ParseExact(Text(item, "now") ?? root.GetProperty("now").GetString()!, "yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture);
        var now = new DateTimeOffset(wall, zone.GetUtcOffset(wall));
        var result = LocalCaptureParser.Parse(input, now, zone);

        if (item.TryGetProperty("empty", out var empty) && empty.GetBoolean())
        {
            Assert.IsType<LocalCaptureResult.Empty>(result);
            Assert.Empty(result.ToCaptureResult().Items);
            return;
        }

        if (Text(item, "hint") is { } hint)
        {
            Assert.Equal(new LocalCaptureResult.Hint(hint), result);
            Assert.Equal(hint, result.ToCaptureResult().Answer);
            return;
        }

        var capture = Assert.IsType<LocalCaptureResult.Added>(result).Capture;
        Assert.Equal(Text(item, "kind"), capture.Kind.ToString());
        Assert.Equal(Text(item, "title"), capture.Title);
        Assert.Equal(Text(item, "date"), capture.Date?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture));
        Assert.Equal(Text(item, "time"), capture.Time?.ToString("HH:mm", CultureInfo.InvariantCulture));
        Assert.Equal(Text(item, "recurs"), capture.Recurs?.Format());
        Assert.Equal(item.TryGetProperty("repeatMinutes", out var minutes) ? minutes.GetInt32() : null, capture.RepeatMinutes);
        Assert.Equal(Text(item, "body"), capture.Body);
        if (Text(item, "confirmation") is { } confirmation)
        {
            Assert.Equal(confirmation, capture.Confirmation);
        }

        // The sorter's shape carries the same item.
        var sorted = Assert.Single(result.ToCaptureResult().Items);
        Assert.Equal((capture.Kind, capture.Title, capture.Date, capture.Time, capture.Recurs, capture.RepeatMinutes), (sorted.Kind, sorted.Title, sorted.DueDate, sorted.DueTime, sorted.Recurs, sorted.RepeatMinutes));
    }

    [Fact]
    public void The_moment_is_read_in_the_given_zone()
    {
        // 03:30 UTC on Nov 3 is still 10:30 the evening before in New York, so "tomorrow" is Nov 3 there.
        var zone = TimeZoneInfo.FindSystemTimeZoneById("America/New_York");
        var result = LocalCaptureParser.Parse("call the made up bank tomorrow", new DateTimeOffset(2026, 11, 3, 3, 30, 0, TimeSpan.Zero), zone);

        Assert.Equal(new DateOnly(2026, 11, 3), Assert.IsType<LocalCaptureResult.Added>(result).Capture.Date);
    }

    private static string? Text(JsonElement item, string name) =>
        item.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() : null;
}
