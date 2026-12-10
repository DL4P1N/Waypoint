namespace Waypoint.Core.Files;

/// <summary>
/// Finds the text in pictures and scanned PDF pages. The PC app uses Windows' own reader, so this is all the file
/// reading needs to know about it.
/// </summary>
public interface ITextRecognizer
{
    /// <summary>The text in a picture. Null when it can't be read at all.</summary>
    string? ReadImage(string path);

    /// <summary>The text on one PDF page, numbered from zero. Null when the page can't be drawn or read.</summary>
    string? ReadPdfPage(string path, int index);

    /// <summary>Why nothing can be read here, such as a missing program, or null when it's ready.</summary>
    string? Unavailable { get; }
}

public static class TextRecognition
{
    /// <summary>
    /// Reads a file with text recognition for pictures and scanned pages. When a picture comes back empty because
    /// recognition can't run here, the reply says so, rather than suggesting the picture had no text.
    /// </summary>
    public static FileText ReadFile(string path, ITextRecognizer? recognizer)
    {
        var file = FileReader.Read(path, recognizer is null ? null : recognizer.ReadImage, recognizer is null ? null : recognizer.ReadPdfPage);
        return file.NoText && recognizer?.Unavailable is { } why
            ? file with { Problem = $"I couldn't read the text in {file.Name}, because {why} Type what matters from it and I'll take it from there." }
            : file;
    }
}
