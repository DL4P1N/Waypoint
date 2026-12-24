using System.Text;

namespace Waypoint.Core.Notes;

/// <summary>
/// A note file's bytes as text and back. Note files are UTF-8, but one from an older program can be in the PC's own
/// older encoding, such as Windows-1252. Read as UTF-8, each of its accented letters would be lost.
/// </summary>
internal static class NoteFileText
{
    private static readonly UTF8Encoding Utf8 = new(encoderShouldEmitUTF8Identifier: false, throwOnInvalidBytes: true);

    /// <summary>The PC's older encoding, then the Western one, then one in which every byte is a character of its own.</summary>
    private static readonly Encoding[] Older =
    [
        .. new[] { CodePagesEncodingProvider.Instance.GetEncoding(0), CodePagesEncodingProvider.Instance.GetEncoding(1252) }.OfType<Encoding>(),
        Encoding.Latin1,
    ];

    public static string Read(byte[] bytes) => Decode(bytes).Text;

    /// <summary>
    /// <paramref name="text"/> as it goes over a file that holds <paramref name="before"/>: in the older encoding the
    /// file was in, so the text nobody touched stays byte for byte, or else in UTF-8. It's UTF-8 too when the older
    /// encoding can't hold the text, or it would be read back as something else.
    /// </summary>
    public static byte[] Write(string text, byte[]? before)
    {
        if (before is not null && Decode(before).Older is { } older && older.GetBytes(text) is var bytes && Read(bytes) == text)
        {
            return bytes;
        }

        return NoteFiles.Utf8.GetBytes(text);
    }

    private static (string Text, Encoding? Older) Decode(byte[] bytes)
    {
        try
        {
            using var reader = new StreamReader(new MemoryStream(bytes), Utf8, detectEncodingFromByteOrderMarks: true);
            return (reader.ReadToEnd(), null);
        }
        catch (DecoderFallbackException)
        {
            var older = Older.First(encoding => encoding == Encoding.Latin1 || encoding.GetBytes(encoding.GetString(bytes)).AsSpan().SequenceEqual(bytes));
            return (older.GetString(bytes), older);
        }
    }
}
