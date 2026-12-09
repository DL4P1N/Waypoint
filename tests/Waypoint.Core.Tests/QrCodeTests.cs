using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>
/// <see cref="QrCode"/> against QrGolden.json, made by the segno library (byte mode, no error level boosting): a few
/// whole matrices, and a fingerprint of the matrix for the longest text at every version and error level.
/// </summary>
public sealed class QrCodeTests
{
    private static readonly JsonNode Golden = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "QrGolden.json")))!;

    public static IEnumerable<object[]> WholeCases() =>
        Golden["cases"]!.AsArray().Select(c => new object[] { c!["id"]!.GetValue<string>() });

    public static IEnumerable<object[]> SweepCases() =>
        Golden["sweep"]!.AsArray().Select(c => new object[] { c!["id"]!.GetValue<string>() });

    private static JsonNode Find(string list, string id) =>
        Golden[list]!.AsArray().Single(c => c!["id"]!.GetValue<string>() == id)!;

    private static QrErrorLevel Level(JsonNode node) => Enum.Parse<QrErrorLevel>(node["level"]!.GetValue<string>());

    /// <summary>The same text the generator made: a ramp of printable ASCII.</summary>
    private static string Ramp(int length) =>
        new(Enumerable.Range(0, length).Select(i => (char)(32 + (i * 31 + i / 7) % 95)).ToArray());

    [Fact]
    public void GoldenFileHasTheCasesTheAppNeeds()
    {
        var versions = Golden["cases"]!.AsArray().Select(c => c!["version"]!.GetValue<int>()).ToList();

        Assert.Contains(1, versions);
        Assert.Contains(versions, v => v >= 7);
        Assert.Contains(versions, v => v > 20);
        Assert.Equal(160, Golden["sweep"]!.AsArray().Count);
    }

    [Theory]
    [MemberData(nameof(WholeCases))]
    public void MatrixMatchesTheGoldenCase(string id)
    {
        var golden = Find("cases", id);
        var matrix = QrCode.Encode(golden["text"]!.GetValue<string>(), Level(golden));

        var expected = golden["rows"]!.AsArray().Select(r => r!.GetValue<string>()).ToArray();
        Assert.Equal(17 + 4 * golden["version"]!.GetValue<int>(), matrix.GetLength(0));
        Assert.Equal(string.Join('\n', expected), QrCode.ToText(matrix));
    }

    [Theory]
    [MemberData(nameof(SweepCases))]
    public void LongestTextAtEveryVersionMatchesTheGoldenFingerprint(string id)
    {
        var golden = Find("sweep", id);
        var matrix = QrCode.Encode(Ramp(golden["length"]!.GetValue<int>()), Level(golden));

        Assert.Equal(17 + 4 * golden["version"]!.GetValue<int>(), matrix.GetLength(0));
        var hash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(QrCode.ToText(matrix)))).ToLowerInvariant();
        Assert.Equal(golden["sha256"]!.GetValue<string>(), hash);
    }

    [Theory]
    [InlineData(QrErrorLevel.L, 17, 1)]
    [InlineData(QrErrorLevel.M, 14, 1)]
    [InlineData(QrErrorLevel.Q, 11, 1)]
    [InlineData(QrErrorLevel.H, 7, 1)]
    [InlineData(QrErrorLevel.L, 18, 2)]
    [InlineData(QrErrorLevel.M, 15, 2)]
    [InlineData(QrErrorLevel.Q, 12, 2)]
    [InlineData(QrErrorLevel.H, 8, 2)]
    public void PicksTheSmallestVersionThatFits(QrErrorLevel level, int bytes, int version)
    {
        var matrix = QrCode.Encode(new string('a', bytes), level);

        Assert.Equal(17 + 4 * version, matrix.GetLength(0));
        Assert.Equal(matrix.GetLength(0), matrix.GetLength(1));
    }

    [Fact]
    public void TextCountsInUtf8Bytes()
    {
        // Seven characters, fourteen bytes: too many for version 1 at level H but it fits version 1 at level M.
        var text = new string('é', 7);

        Assert.Equal(21, QrCode.Encode(text, QrErrorLevel.M).GetLength(0));
        Assert.Equal(25, QrCode.Encode(text, QrErrorLevel.H).GetLength(0));
    }

    [Theory]
    [InlineData(QrErrorLevel.L, 2953)]
    [InlineData(QrErrorLevel.M, 2331)]
    [InlineData(QrErrorLevel.Q, 1663)]
    [InlineData(QrErrorLevel.H, 1273)]
    public void LongestTextFitsVersion40AndOneMoreByteThrows(QrErrorLevel level, int bytes)
    {
        Assert.Equal(177, QrCode.Encode(new string('a', bytes), level).GetLength(0));
        Assert.Throws<ArgumentException>(() => QrCode.Encode(new string('a', bytes + 1), level));
    }

    [Fact]
    public void HasTheFixedPatterns()
    {
        var matrix = QrCode.Encode("HELLO");

        Assert.True(matrix[0, 0]);
        Assert.True(matrix[6, 6]);
        Assert.False(matrix[1, 1]);
        Assert.True(matrix[8, 21 - 8], "The dark module is always set.");
        Assert.True(matrix[8, 6] && !matrix[9, 6] && matrix[10, 6], "Timing alternates along row 6.");
    }
}
