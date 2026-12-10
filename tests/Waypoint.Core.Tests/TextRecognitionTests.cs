using Waypoint.Core.Files;

namespace Waypoint.Core.Tests;

/// <summary>Reading a picture through whatever recognizes text here, with a fake in its place.</summary>
public sealed class TextRecognitionTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-ocr-{Guid.NewGuid()}");

    public TextRecognitionTests() => Directory.CreateDirectory(_folder);

    public void Dispose() => Directory.Delete(_folder, recursive: true);

    /// <summary>Reads every picture as the same text, or nothing with a reason when it isn't set up.</summary>
    private sealed class FakeRecognizer(string? text, string? unavailable = null) : ITextRecognizer
    {
        public string? ReadImage(string path) => text;

        public string? ReadPdfPage(string path, int index) => text;

        public string? Unavailable => unavailable;
    }

    private string WriteImage()
    {
        var path = Path.Combine(_folder, "board.png");
        File.WriteAllBytes(path, [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]);
        return path;
    }

    [Fact]
    public void A_picture_is_read_by_the_recognizer()
    {
        var file = TextRecognition.ReadFile(WriteImage(), new FakeRecognizer("Quiz on Friday"));

        Assert.Equal("Quiz on Friday", file.Text);
        Assert.Null(file.Problem);
    }

    [Fact]
    public void When_recognition_cant_run_the_reply_says_why()
    {
        var file = TextRecognition.ReadFile(WriteImage(), new FakeRecognizer(null, "text recognition isn't set up."));

        Assert.True(file.NoText);
        Assert.Equal("I couldn't read the text in board.png, because text recognition isn't set up. Type what matters from it and I'll take it from there.", file.Problem);
    }
}
