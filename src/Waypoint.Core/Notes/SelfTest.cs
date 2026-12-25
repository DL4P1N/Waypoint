using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Notes;

/// <summary>Something to explain from memory, with the part of the note to check it against.</summary>
public sealed record SelfTestPrompt(string Topic, string NoteTitle, string Answer, bool OnExam = false);

/// <summary>
/// Practice questions without AI (docs/design/ai-plan.md section 5, item 13): each "On the exam" line and each heading in
/// the notes becomes "Explain: ...", with that part of the note hidden under it as the answer.
/// </summary>
public static partial class SelfTest
{
    /// <summary>Said when one is made.</summary>
    public const string MadeLine = "Made from your headings. AI can write real questions (Settings > AI).";

    /// <summary>The part of a note the writer is asked to end with. It's chores, not something to explain.</summary>
    private const string ToDoHeading = "To do";

    private sealed record Section(string? Heading, List<string> Lines);

    /// <summary>A note's prompts, the exam lines first, then its headings in order. Text before any heading goes under the note's title.</summary>
    public static IReadOnlyList<SelfTestPrompt> Prompts(string title, string markdown)
    {
        var onExam = new List<SelfTestPrompt>();
        var headings = new List<SelfTestPrompt>();
        string? above = null;
        foreach (var section in Split(markdown))
        {
            var text = Text(section);
            var examHeading = section.Heading is { } named && StudyGuide.IsFlagHeading($"# {named}");
            var flags = StudyGuide.FindFlags(examHeading ? $"# {section.Heading}\n{text}" : text);

            // With nothing beside the exam lines themselves, showing them as their own answer says nothing.
            var onlyFlags = examHeading || text.Split('\n').All(line => line.Trim().Length == 0 || StudyGuide.FindFlags(line).Count > 0);
            onExam.AddRange(flags.Select(flag => new SelfTestPrompt(flag, title, onlyFlags ? $"Look back at your note {title}." : text, OnExam: true)));

            var numbered = section.Heading is { } heading && PartHeading().IsMatch(heading);
            if (!numbered)
            {
                above = section.Heading;
            }

            if (onlyFlags || string.Equals(section.Heading, ToDoHeading, StringComparison.OrdinalIgnoreCase))
            {
                continue;
            }

            var topic = numbered ? $"{above ?? title}, {section.Heading!.ToLowerInvariant()}" : section.Heading ?? title;
            headings.Add(new SelfTestPrompt(topic, title, text));
        }

        return [.. onExam, .. headings];
    }

    /// <summary>The study note: each thing to explain with its answer hidden in a quote, and the notes used, by name.</summary>
    public static string ToMarkdown(StudyExam exam, IReadOnlyList<SelfTestPrompt> prompts, IReadOnlyList<string> notes, string folderName)
    {
        var markdown = new StringBuilder();
        markdown.Append($"*Made from the headings of {(notes.Count == 1 ? "1 note" : $"{notes.Count} notes")} in {folderName}.*\n\n");
        if (exam.Date is { } date)
        {
            markdown.Append($"**Exam:** {exam.Title.Trim()}, {date.ToString("dddd, MMM d", CultureInfo.InvariantCulture)}\n\n");
        }

        markdown.Append("## Practice questions\n\n");
        markdown.Append("Explain each one from memory before you open its answer.\n\n");
        for (var index = 0; index < prompts.Count; index++)
        {
            var prompt = prompts[index];
            var from = string.Equals(prompt.Topic, prompt.NoteTitle, StringComparison.OrdinalIgnoreCase) ? "" : $" *({prompt.NoteTitle})*";
            markdown.Append($"**{index + 1}. Explain: {prompt.Topic}**{from}\n\n");
            markdown.Append($"> **{StudyGuide.AnswerLabel}**\n>\n");
            foreach (var line in prompt.Answer.Split('\n'))
            {
                markdown.Append(line.Trim().Length == 0 ? ">\n" : $"> {line.TrimEnd()}\n");
            }

            markdown.Append('\n');
        }

        markdown.Append("## Sources\n\n");
        foreach (var note in notes)
        {
            markdown.Append($"- {note}\n");
        }

        return markdown.ToString().TrimEnd() + "\n";
    }

    private static string Text(Section section) => string.Join('\n', section.Lines).Trim('\n').TrimEnd();

    /// <summary>The note split at its headings. A # in a block of code isn't one.</summary>
    private static List<Section> Split(string markdown)
    {
        var sections = new List<Section> { new(null, []) };
        string? fence = null;
        foreach (var line in markdown.Replace("\r\n", "\n", StringComparison.Ordinal).Split('\n'))
        {
            if (Fence().Match(line) is { Success: true } mark)
            {
                var found = mark.Groups["fence"].Value;
                fence = fence is null ? found : found[0] == fence[0] && found.Length >= fence.Length ? null : fence;
            }
            else if (fence is null && Heading().Match(line) is { Success: true } heading && Clean(heading.Groups["text"].Value) is { Length: > 0 } text)
            {
                sections.Add(new Section(text, []));
                continue;
            }

            sections[^1].Lines.Add(line);
        }

        return sections;
    }

    private static string Clean(string heading) =>
        heading.Replace("**", "", StringComparison.Ordinal).Replace("__", "", StringComparison.Ordinal).Trim().TrimEnd(':').TrimEnd();

    [GeneratedRegex(@"^ {0,3}#{1,6}\s+(?<text>.*?)\s*#*\s*$")]
    private static partial Regex Heading();

    [GeneratedRegex(@"^ {0,3}(?<fence>`{3,}|~{3,})")]
    private static partial Regex Fence();

    /// <summary>"Page 3" and "Slide 3" say nothing on their own, so they're named with the file they're from.</summary>
    [GeneratedRegex(@"^(?:Page|Slide) \d+$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex PartHeading();
}
