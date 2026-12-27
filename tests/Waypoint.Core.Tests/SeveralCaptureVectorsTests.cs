using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Tests;

/// <summary>
/// Runs every case in tests/vectors/quick-capture-several.json, the cases the phones' QuickCapture.parseApart runs too,
/// so all three cut a line that holds several things in the same places, or leave it whole.
/// </summary>
public sealed class SeveralCaptureVectorsTests
{
    private static readonly HashSet<string> Fields = ["in", "now", "why", "items", "one", "kept", "maybe"];

    private static readonly Lazy<JsonDocument> Vectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "vectors", "quick-capture-several.json"))));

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
        Assert.True(Vectors.Value.RootElement.GetProperty("cases").GetArrayLength() >= 30);

    [Theory]
    [MemberData(nameof(Cases))]
    public void Each_shared_case_is_cut_as_expected(int index, string input)
    {
        var root = Vectors.Value.RootElement;
        var item = root.GetProperty("cases")[index];
        var unknown = item.EnumerateObject().Select(field => field.Name).Where(name => !Fields.Contains(name)).ToList();
        Assert.True(unknown.Count == 0, $"Unknown fields: {string.Join(", ", unknown)}");

        var now = DateTime.ParseExact(
            item.TryGetProperty("now", out var own) ? own.GetString()! : root.GetProperty("now").GetString()!, "yyyy-MM-dd'T'HH:mm:ss", CultureInfo.InvariantCulture);
        var read = LocalCaptureExtras.ReadApart(input, now)?.Select(Line).ToList();

        if (item.TryGetProperty("one", out var one) && one.GetBoolean())
        {
            Assert.Null(read);
            if (item.TryGetProperty("kept", out var kept))
            {
                var (whole, hint) = LocalCaptureExtras.AsOne(LocalCaptureExtras.Read(input, now).Item!, input, now);
                Assert.Equal(kept.GetString(), Line(whole));
                Assert.Equal(item.TryGetProperty("maybe", out var maybe) && maybe.GetBoolean() ? LocalCaptureExtras.MaybeSeveral : null, hint);
            }

            return;
        }

        Assert.Equal(item.GetProperty("items").EnumerateArray().Select(expected => expected.GetString()!).ToList(), read);
    }

    private static string Line(SortedItem thing) =>
        $"{thing.Kind}: {thing.Title} ({thing.DueDate:yyyy-MM-dd}{(thing.DueTime is { } time ? $" {time:HH:mm}" : "")})";
}
