using System.IO.Compression;
using Microsoft.Data.Sqlite;
using UglyToad.PdfPig.Content;
using UglyToad.PdfPig.Core;
using UglyToad.PdfPig.Fonts.Standard14Fonts;
using UglyToad.PdfPig.Writer;
using Waypoint.Core.Ai;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Files;
using Waypoint.Core.Notes;
using Waypoint.Core.Recording;

namespace Waypoint.Core.Tests;

/// <summary>
/// Notes and practice questions while AI is off or not ticked (docs/design/ai-plan.md section 5, items 10 to 13): made
/// from the files' own text and the notes' own headings, with nothing the user has ever replaced or left out.
/// </summary>
public sealed class NotesWithoutAiTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 11, 3, 10, 0, 0);

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}.db");
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-files-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;
    private readonly FakeWriter _writer = new();
    private bool _ai;

    public NotesWithoutAiTests()
    {
        _database = new WaypointDatabase(_path);
        Directory.CreateDirectory(_folder);
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        File.Delete(_path);
        Directory.Delete(_folder, recursive: true);
    }

    private sealed class FakeWriter : INoteWriter
    {
        public int Calls { get; private set; }

        public Func<WrittenNotes> Write { get; set; } = () => new WrittenNotes("# Written by AI", [new SuggestedItem(ItemKind.Task, "Read chapter 4", null)]);

        public Task<WrittenNotes> WriteAsync(IReadOnlyList<NoteSource> sources, NoteWriteContext context, CancellationToken cancellationToken = default)
        {
            Calls++;
            return Task.FromResult(Write());
        }
    }

    private sealed class NeverRunner : IAiRunner
    {
        public AiProviderKind Kind => AiProviderKind.ClaudeCli;

        public Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken) => throw new InvalidOperationException("AI was asked while it was off.");
    }

    private NoteMaker Maker() => new(_database, _writer, null, () => _ai);

    private string Body(long id) => _database.GetNote(id)!.Body.Replace("\r\n", "\n");

    private static FileText Text(string name, string text) => new(name, text);

    // Page and slide numbers

    [Fact]
    public void A_pdfs_pages_keep_their_numbers_and_its_text_is_the_same_as_ever()
    {
        var file = FileReader.Read(WritePdf("cells.pdf", "Cells", null, "Mitosis"));

        Assert.Equal("Cells\nMitosis", file.Text);
        Assert.Equal([new FilePart(1, 0), new FilePart(3, 6)], file.Parts);
    }

    [Fact]
    public void A_decks_slides_keep_their_numbers()
    {
        const string a = "http://schemas.openxmlformats.org/drawingml/2006/main";
        string Slide(string text) => $"<s xmlns:a=\"{a}\">{text}</s>";
        var path = Path.Combine(_folder, "talk.pptx");
        using (var zip = ZipFile.Open(path, ZipArchiveMode.Create))
        {
            foreach (var (part, xml) in new[] { ("slide1", Slide("<a:t>Cell parts</a:t><a:t>Nucleus</a:t>")), ("slide2", Slide("")), ("slide3", Slide("<a:t>Mitosis</a:t>")) })
            {
                using var writer = new StreamWriter(zip.CreateEntry($"ppt/slides/{part}.xml").Open());
                writer.Write(xml);
            }
        }

        var file = FileReader.Read(path);

        Assert.Equal("Cell parts\nNucleus\nMitosis", file.Text);
        Assert.Equal([new FilePart(1, 0), new FilePart(3, 19)], file.Parts);
    }

    [Fact]
    public void Pages_still_start_in_the_right_place_after_a_sensitive_number_is_taken_out()
    {
        var file = FileReader.Read(WritePdf("form.pdf", "SSN 123-45-6789", "Second page"));

        Assert.Equal("Second page", file.Text![file.Parts![1].Start..]);
        Assert.DoesNotContain("6789", file.Text);
    }

    // Notes from files

    [Fact]
    public async Task A_files_text_becomes_the_note_under_its_name_with_its_pages_and_the_source_stays()
    {
        const string first = "Cells divide.  \n\n\n\nOften.\n";
        var file = new FileText("Lecture 4.pdf", first + "Big-O of  sorting", Parts: [new FilePart(1, 0), new FilePart(3, first.Length)]);
        var maker = Maker();
        var id = maker.StartFromFile(file, null, false, Now).NoteId;

        var outcome = await maker.WriteAsync(id, null, false, Now);

        Assert.Equal(NoteWriteStatus.Written, outcome.Status);
        Assert.Equal(PlainNotes.MadeLine, outcome.Message);
        Assert.Equal("## Lecture 4.pdf\n\n### Page 1\n\nCells divide.\n\nOften.\n\n### Page 3\n\nBig-O of  sorting", Body(id));
        Assert.Equal(0, _writer.Calls);
        Assert.Equal(file.Text, Assert.Single(_database.GetNoteSources(id)).Text);
        var made = _database.GetNoteGeneration(id)!;
        Assert.Equal((true, false, true), (made.WasGenerated, made.EditedSince, made.Plain));
    }

    [Fact]
    public async Task Text_already_typed_stays_where_it_is_with_the_file_under_it_and_can_be_undone()
    {
        var id = _database.CreateNote("Cells", "My own notes", Now);
        var maker = Maker();
        maker.AttachFile(id, Text("slides.txt", "Slide text"), Now);

        // Nothing is replaced, so nothing is asked first.
        var outcome = await maker.WriteAsync(id, null, replaceEdits: false, Now);

        Assert.Equal(NoteWriteStatus.Written, outcome.Status);
        Assert.Equal("My own notes\n\n## slides.txt\n\nSlide text", Body(id));

        // Kept as a source too, so AI writing this note later uses it.
        Assert.Contains(_database.GetNoteSources(id), source => source.Kind == NoteSourceKind.Typed && source.Text == "My own notes");

        Assert.True(_database.RestoreNoteBody(id, outcome.Before!, Now));
        Assert.Equal("My own notes", Body(id));
        Assert.False(_database.GetNoteGeneration(id)!.WasGenerated);
    }

    [Fact]
    public async Task Notes_ai_wrote_are_kept_and_only_a_file_added_since_goes_under_them()
    {
        _ai = true;
        var maker = Maker();
        var id = maker.StartFromFile(Text("week 1.txt", "First file"), null, false, Now).NoteId;
        await maker.WriteAsync(id, null, false, Now);
        _database.SaveNote(id, "week 1", "# Written by AI\nand my line", Now.AddMinutes(1));
        _ai = false;

        var nothing = await maker.WriteAsync(id, null, false, Now.AddMinutes(2));
        Assert.Equal((NoteWriteStatus.NothingToWriteFrom, PlainNotes.NothingNew), (nothing.Status, nothing.Message));
        Assert.Equal("# Written by AI\nand my line", Body(id));

        maker.AttachFile(id, Text("week 2.txt", "Second file"), Now.AddMinutes(3));
        var added = await maker.WriteAsync(id, null, false, Now.AddMinutes(4));
        Assert.Equal((NoteWriteStatus.Written, PlainNotes.AddedLine), (added.Status, added.Message));

        Assert.Equal("# Written by AI\nand my line\n\n## week 2.txt\n\nSecond file", Body(id));
        Assert.Equal("Read chapter 4", Assert.Single(_database.GetNoteSuggestions(id)).Item.Title);
        Assert.Equal(NoteWriteStatus.NothingToWriteFrom, (await maker.WriteAsync(id, null, false, Now.AddMinutes(5))).Status);
    }

    [Fact]
    public async Task A_rewrite_asked_for_without_ai_changes_nothing()
    {
        var maker = Maker();
        var id = maker.StartFromFile(Text("week 1.txt", "First file"), null, false, Now).NoteId;
        await maker.WriteAsync(id, null, false, Now);

        var outcome = await maker.WriteAsync(id, "make it shorter", true, Now);

        Assert.Equal(PlainNotes.RewriteNeedsAi, outcome.Message);
        Assert.Equal("## week 1.txt\n\nFirst file", Body(id));
    }

    [Fact]
    public async Task A_call_that_failed_before_ai_was_turned_off_still_gets_its_note()
    {
        _ai = true;
        _writer.Write = () => throw new TimeoutException();
        var maker = Maker();
        var id = maker.StartFromFile(Text("week 1.txt", "First file"), null, false, Now).NoteId;
        Assert.Equal(NoteWriteStatus.Failed, (await maker.WriteAsync(id, null, false, Now)).Status);

        // Turned off while a second try is being written.
        _writer.Write = () =>
        {
            _ai = false;
            throw new AiOffException(AiFeature.Notes);
        };

        Assert.Equal(NoteWriteStatus.Written, (await maker.WriteAsync(id, null, false, Now)).Status);
        Assert.Equal("## week 1.txt\n\nFirst file", Body(id));
    }

    [Fact]
    public async Task With_ai_on_a_provider_that_cant_be_made_still_says_so_and_can_be_tried_again()
    {
        _ai = true;
        _writer.Write = () => throw new AiOffException(AiFeature.Notes);
        var maker = Maker();
        var id = maker.StartFromFile(Text("week 1.txt", "First file"), null, false, Now).NoteId;

        Assert.Equal(NoteWriteStatus.Failed, (await maker.WriteAsync(id, null, false, Now)).Status);
        Assert.Equal("", Body(id));
    }

    [Fact]
    public async Task Ai_turned_on_later_writes_over_the_plain_note_from_the_same_source()
    {
        var maker = Maker();
        var id = maker.StartFromFile(Text("week 1.txt", "First file"), null, false, Now).NoteId;
        await maker.WriteAsync(id, null, false, Now);
        _ai = true;

        Assert.Equal(NoteWriteStatus.Written, (await maker.WriteAsync(id, null, false, Now)).Status);

        Assert.Equal("# Written by AI", Body(id));
        Assert.False(_database.GetNoteGeneration(id)!.Plain);
    }

    // Recordings

    private static NoteSource Transcript(string text) => new(1, 1, NoteSourceKind.Transcript, "Transcript of lecture.wav", text, null, Now);

    private static readonly (TimeSpan, TimeSpan, string)[] Said =
    [
        (TimeSpan.FromSeconds(0), TimeSpan.FromSeconds(9), " Welcome back."),
        (TimeSpan.FromSeconds(9), TimeSpan.FromSeconds(20), " Recursion calls itself."),
        (TimeSpan.FromSeconds(20), TimeSpan.FromSeconds(30), " Every call needs a base case."),
    ];

    [Fact]
    public void A_transcript_is_the_note_with_each_marked_moment_over_the_line_being_said()
    {
        var note = PlainNotes.Section(
            Transcript("Welcome back.\nRecursion calls itself.\nEvery call needs a base case."),
            Said,
            [new RecordingMark(1, 1, TimeSpan.FromSeconds(12), null), new RecordingMark(2, 1, TimeSpan.FromSeconds(95), "base case\nmatters")]);

        Assert.Equal(
            "## Transcript of lecture.wav\n\nWelcome back.\n\n### Marked at 0:12\n\nRecursion calls itself.\n\n### Marked at 1:35: base case matters\n\nEvery call needs a base case.",
            note);
    }

    [Fact]
    public void Marks_with_no_timestamps_to_go_by_are_listed_above_the_transcript()
    {
        var note = PlainNotes.Section(Transcript("Welcome back."), [], [new RecordingMark(1, 1, TimeSpan.FromSeconds(12), null), new RecordingMark(2, 1, TimeSpan.FromSeconds(40), "this")]);

        Assert.Equal("## Transcript of lecture.wav\n\n### Marked at 0:12\n\n### Marked at 0:40: this\n\nWelcome back.", note);
    }

    // Practice questions

    private StudyMaker Study() => new(_database, new NeverRunner(), () => _ai);

    private static readonly StudyExam Midterm = new("Midterm 1", "BIO 101", new DateOnly(2026, 11, 12));

    [Fact]
    public async Task Each_exam_line_and_heading_becomes_something_to_explain_with_its_part_of_the_note_under_it()
    {
        var folder = _database.CreateClassFolder("BIO 101", Now).Id;
        _database.CreateNote("Lecture 1", """
            Welcome.

            # Recursion
            Calls itself.

            ```
            # not a heading
            ```

            ## Base case
            **On the exam:** why it stops
            It stops the calls.

            ## Empty

            ## To do
            - Read chapter 4
            """, Now, folder);
        _database.CreateNote("Lecture 2", "## On the exam\n- Osmosis", Now, folder);

        var outcome = await Study().MakeAsync(Midterm, folder, false, Now);

        Assert.Equal(StudyStatus.Made, outcome.Status);
        Assert.Equal($"Made Study: Midterm 1 with 5 practice questions. {SelfTest.MadeLine}", outcome.Message);
        var body = Body(outcome.NoteId!.Value);
        Assert.Equal(
            ["**1. Explain: why it stops** *(Lecture 1)*", "**2. Explain: Osmosis** *(Lecture 2)*", "**3. Explain: Lecture 1**", "**4. Explain: Recursion** *(Lecture 1)*", "**5. Explain: Base case** *(Lecture 1)*"],
            body.Split('\n').Where(line => line.Contains("Explain: ", StringComparison.Ordinal)));
        Assert.Contains("> **Answer:**\n>\n> Calls itself.\n>\n> ```\n> # not a heading\n> ```\n", body);
        Assert.Contains("**Exam:** Midterm 1", body);
        Assert.Contains("> Look back at your note Lecture 2.", body);
        Assert.DoesNotContain("Read chapter 4", body);
        Assert.True(_database.GetNoteGeneration(outcome.NoteId!.Value)!.Plain);
    }

    [Fact]
    public void A_page_is_named_with_the_file_it_is_from()
    {
        var prompts = SelfTest.Prompts("Lecture 4", "## Lecture 4.pdf\n\n### Page 1\n\nCells\n\n### Page 2\n\nMitosis");

        Assert.Equal([("Lecture 4.pdf, page 1", "Cells"), ("Lecture 4.pdf, page 2", "Mitosis")], prompts.Select(prompt => (prompt.Topic, prompt.Answer)));
    }

    [Fact]
    public async Task A_note_not_written_yet_goes_by_its_files_text()
    {
        var folder = _database.CreateClassFolder("BIO 101", Now).Id;
        var id = _database.CreateNote("Week 3", "", Now, folder);
        _database.AddNoteSource(id, NoteSourceKind.ForFile("week3.txt"), "week3.txt", "Cells have a membrane.", Now);

        var outcome = await Study().MakeAsync(Midterm, folder, false, Now);

        Assert.Contains("> Cells have a membrane.", Body(outcome.NoteId!.Value));
    }

    [Fact]
    public async Task Changes_to_the_study_note_are_asked_about_and_questions_ai_wrote_are_kept()
    {
        var folder = _database.CreateClassFolder("BIO 101", Now).Id;
        _database.CreateNote("Lecture 1", "# Cells\nSmall.", Now, folder);
        var made = (await Study().MakeAsync(Midterm, folder, false, Now)).NoteId!.Value;
        _database.SaveNote(made, "Study: Midterm 1", "My answers", Now);

        Assert.Equal(StudyStatus.NeedsConfirm, (await Study().MakeAsync(Midterm, folder, false, Now)).Status);
        Assert.Equal("My answers", Body(made));
        var again = await Study().MakeAsync(Midterm, folder, true, Now);
        Assert.Equal("My answers", again.Before!.Body);

        _database.SaveGeneratedNotes(made, "Questions from AI", _database.GetNote(made)!.Body, Now);
        var kept = await Study().MakeAsync(Midterm, folder, true, Now);

        Assert.Equal((StudyStatus.Made, (long?)made), (kept.Status, kept.NoteId));
        Assert.Contains("still has the questions AI wrote", kept.Message);
        Assert.Equal("Questions from AI", Body(made));
    }

    [Fact]
    public async Task A_folder_with_nothing_in_it_says_so()
    {
        var folder = _database.CreateClassFolder("BIO 101", Now).Id;

        Assert.Equal(StudyStatus.NothingToStudy, (await Study().MakeAsync(Midterm, folder, false, Now)).Status);
        Assert.Empty(_database.GetNotes());
    }

    private string WritePdf(string name, params string?[] pages)
    {
        var builder = new PdfDocumentBuilder();
        var font = builder.AddStandard14Font(Standard14Font.Helvetica);
        foreach (var text in pages)
        {
            var page = builder.AddPage(PageSize.Letter);
            if (text is not null)
            {
                page.AddText(text, 12, new PdfPoint(72, 700), font);
            }
        }

        var path = Path.Combine(_folder, name);
        File.WriteAllBytes(path, builder.Build());
        return path;
    }
}
