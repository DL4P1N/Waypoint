using System.Text;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Budget;

/// <summary>
/// A bank file as text. Before is how the same bytes read when every file was taken for UTF-8, set only when that
/// differs, so rows kept from then are still known (<see cref="OldRead"/>).
/// </summary>
public sealed record BankFile(string Text, string? Before = null);

/// <summary>
/// Turns a bank file's bytes into text. A byte order mark says UTF-8, UTF-16 or UTF-32 and isn't part of the text.
/// Without one the bytes are UTF-8 when they're valid UTF-8, and Windows-1252 otherwise, which is what banks that
/// don't write UTF-8 mostly write. It's the same table on every PC, never the PC's own code page, and the phones'
/// StatementText reads the same.
/// </summary>
public static partial class StatementText
{
    /// <summary>Said for a file with a NUL in it, such as a spreadsheet, or UTF-16 with no byte order mark.</summary>
    public const string NotText = "That file isn't plain text, so nothing was imported from it.";

    private static readonly UTF8Encoding Strict = new(encoderShouldEmitUTF8Identifier: false, throwOnInvalidBytes: true);

    /// <summary>What bytes 0x80 to 0x9F are in Windows-1252. The five it leaves out stay as they are, as Windows reads them.</summary>
    private const string High =
        "\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F"
        + "\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178";

    public static BankFile Read(string path) => Decode(File.ReadAllBytes(path));

    public static BankFile Decode(byte[] bytes)
    {
        if (HasMark(bytes))
        {
            using var reader = new StreamReader(new MemoryStream(bytes), Encoding.UTF8, detectEncodingFromByteOrderMarks: true);
            return new BankFile(reader.ReadToEnd());
        }

        try
        {
            return new BankFile(Strict.GetString(bytes));
        }
        catch (DecoderFallbackException)
        {
            return new BankFile(Windows1252(bytes), Encoding.UTF8.GetString(bytes));
        }
    }

    private static bool HasMark(byte[] bytes)
    {
        bool Starts(params byte[] mark) => bytes.AsSpan().StartsWith(mark);
        return Starts(0xEF, 0xBB, 0xBF) || Starts(0xFF, 0xFE) || Starts(0xFE, 0xFF) || Starts(0x00, 0x00, 0xFE, 0xFF);
    }

    internal static string Windows1252(byte[] bytes) => string.Create(bytes.Length, bytes, static (text, from) =>
    {
        for (var i = 0; i < from.Length; i++)
        {
            text[i] = from[i] is >= 0x80 and <= 0x9F ? High[from[i] - 0x80] : (char)from[i];
        }
    });

    /// <summary>
    /// A file's lines. A line ends at a line feed, and at a carriage return with no line feed after it, as files from
    /// some older programs end theirs. A carriage return before a line feed is left in its line, as it always was.
    /// </summary>
    internal static string[] Lines(string csv) => (LoneReturn().IsMatch(csv) ? LoneReturn().Replace(csv, "\n") : csv).Split('\n');

    [GeneratedRegex(@"\r(?!\n)")]
    private static partial Regex LoneReturn();
}
