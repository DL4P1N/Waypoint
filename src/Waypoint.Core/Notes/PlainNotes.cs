using System.Text;
using System.Text.RegularExpressions;
using Waypoint.Core.Data;
using Waypoint.Core.Files;
using Waypoint.Core.Recording;

namespace Waypoint.Core.Notes;

/// <summary>
/// Notes made without AI: the sources' own text, with a heading for each file and its pages or slides, and one for each
/// moment marked while recording, put where it was marked (docs/design/ai-plan.md section 5, items 10 and 12). Every word
/// of the text is kept.
/// </summary>
public static partial class PlainNotes
{
    /// <summary>Said once for a note, when it's first made this way.</summary>
    public const string MadeLine = "Made from the file's text as is. AI can write summarised notes (Settings > AI).";

    /// <summary>Said when text is added under what a note already has.</summary>
    public const string AddedLine = "Added the text from Sources that wasn't in the note yet, at the end.";

    public const string NothingNew = "Everything in Sources is already in this note.";

    public const string RewriteNeedsAi = "Rewriting notes needs AI (Settings > AI). The note was left as it is.";

    /// <summary>The sources as one note. The marks go in the last transcript, which is the recording they were made in.</summary>
    public static string Write(WaypointDatabase database, IReadOnlyList<NoteSource> sources, IReadOnlyList<RecordingMark> marks)
    {
        var recording = sources.LastOrDefault(source => source.Kind == NoteSourceKind.Transcript);
        var sections = sources.Select(source => Section(
            source,
            source.Kind == NoteSourceKind.Transcript ? MarkNotes.ReadLines(database.GetSourceTimestamps(source.Id)) : [],
            ReferenceEquals(source, recording) ? marks : []));
        return string.Join("\n\n", sections);
    }

    /// <summary>One source under a heading of its name. The user's own typed text has no heading, since it isn't from a file.</summary>
    public static string Section(NoteSource source, IReadOnlyList<(TimeSpan From, TimeSpan To, string Text)> said, IReadOnlyList<RecordingMark> marks)
    {
        if (source.Kind == NoteSourceKind.Typed)
        {
            return source.Text.Trim();
        }

        var body = source.Kind == NoteSourceKind.Transcript ? WithMarks(source.Text, said, marks) : WithParts(source);
        return $"## {OneLine(source.Name)}\n\n{body}";
    }

    /// <summary>The text with "Page 3" or "Slide 3" over each part. A file of one page needs none.</summary>
    private static string WithParts(NoteSource source)
    {
        var text = source.Text;
        if (source.Parts is not { Count: > 0 } parts || (parts.Count == 1 && parts[0].Number == 1) || !Fits(parts, text.Length))
        {
            return Tidy(text);
        }

        var word = source.Kind == NoteSourceKind.Slides ? "Slide" : "Page";
        var pieces = parts.Select((part, index) =>
            $"### {word} {part.Number}\n\n{Tidy(text[part.Start..(index + 1 < parts.Count ? parts[index + 1].Start : text.Length)])}");

        // Anything before the first part is kept too, though none is expected.
        return string.Join("\n\n", pieces.Prepend(Tidy(text[..parts[0].Start])).Where(piece => piece.Length > 0));
    }

    /// <summary>Whether the parts are in order and inside the text, so none of it can be cut off or said twice.</summary>
    private static bool Fits(IReadOnlyList<FilePart> parts, int length) =>
        parts[0].Start >= 0 && parts[^1].Start <= length && parts.Zip(parts.Skip(1)).All(pair => pair.First.Start <= pair.Second.Start);

    /// <summary>
    /// The transcript as it was heard, with a heading before the line being said at each marked moment. Marks whose
    /// place can't be found, such as with no timestamps, are listed above it with their times.
    /// </summary>
    private static string WithMarks(string transcript, IReadOnlyList<(TimeSpan From, TimeSpan To, string Text)> said, IReadOnlyList<RecordingMark> marks)
    {
        var text = transcript.Replace("\r\n", "\n", StringComparison.Ordinal).Trim();
        if (marks.Count == 0)
        {
            return text;
        }

        var starts = LineStarts(text, said);
        var body = new StringBuilder(text);
        var unplaced = new List<string>();
        foreach (var mark in marks.OrderByDescending(mark => mark.Offset).ThenByDescending(mark => mark.Id))
        {
            var heading = $"### Marked at {Recorder.Clock(mark.Offset)}{(string.IsNullOrWhiteSpace(mark.Text) ? "" : $": {OneLine(mark.Text)}")}";
            if (starts.Count == 0)
            {
                unplaced.Insert(0, heading);
                continue;
            }

            var at = starts.LastOrDefault(start => start.From <= mark.Offset, starts[0]).At;

            // From the last mark to the first, so the places of the ones before stay right.
            body.Insert(at, $"{(at == 0 ? "" : "\n\n")}{heading}\n\n");
        }

        var placed = BlankLines().Replace(body.ToString(), "\n\n").Trim();
        return unplaced.Count == 0 ? placed : string.Join("\n\n", unplaced.Append(text));
    }

    /// <summary>Where each timed line starts in the transcript. A line that can't be found is passed over.</summary>
    private static List<(TimeSpan From, int At)> LineStarts(string text, IReadOnlyList<(TimeSpan From, TimeSpan To, string Text)> said)
    {
        var starts = new List<(TimeSpan, int)>();
        var from = 0;
        foreach (var line in said)
        {
            var words = line.Text.Trim();
            if (words.Length > 0 && text.IndexOf(words, from, StringComparison.Ordinal) is >= 0 and var at)
            {
                starts.Add((line.From, at));
                from = at + words.Length;
            }
        }

        return starts;
    }

    /// <summary>Line ends and runs of blank lines are tidied. Spaces inside a line are kept, since code and tables need them.</summary>
    private static string Tidy(string text)
    {
        var lines = text.Replace("\r\n", "\n", StringComparison.Ordinal).Replace('\r', '\n').Replace('\f', '\n').Split('\n').Select(line => line.TrimEnd());
        return BlankLines().Replace(string.Join('\n', lines), "\n\n").Trim('\n');
    }

    private static string OneLine(string text) => Spaces().Replace(text, " ").Trim();

    [GeneratedRegex(@"\n{3,}")]
    private static partial Regex BlankLines();

    [GeneratedRegex(@"\s+")]
    private static partial Regex Spaces();
}
