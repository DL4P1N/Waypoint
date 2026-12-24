using System.Windows;
using System.Windows.Documents;
using System.Windows.Input;
using Waypoint.App;

namespace Waypoint.App.Tests;

/// <summary>An edit, a copy, or a paste changes what it was made on, and never the text around it.</summary>
public sealed partial class MarkdownBoxTests
{
    public static IEnumerable<object[]> NotesWithLinkDefinitions() =>
    [
        ["| Term | Link |\n| --- | --- |\n| ATP | [wiki][1] |\n\nSome text.\n\n[1]: https://example.com/atp\n"],
        ["```\nvar first = 1;\nvar second = 2;\nvar third = 3;\n```\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n"],
        ["<!--\na comment that goes on\nfor more than a line\n-->\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n"],
        ["A longer setext title\n=====================\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n[2]: https://example.com/more \"More\"\n"],
        ["# Title\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n"],
        ["- one\n- [1]: https://example.com/docs\n- see [it][1]\n"],
        ["- one\n\n  [1]: https://example.com/docs\n- see [it][1]\n"],
        ["> [1]: https://example.com/docs\n\nsee [it][1]\n"],
        ["[1]: https://example.com/docs\nText right under it, see [it][1]\n"],
        ["Text\n\n[1]:\n  https://example.com/docs\n  \"A title\"\n\nsee [it][1]\n"],
    ];

    /// <summary>What's typed is on one line, and every other line is exactly as it was loaded.</summary>
    [Theory]
    [MemberData(nameof(NotesWithLinkDefinitions))]
    [MemberData(nameof(Corpus))]
    [MemberData(nameof(OddNotes))]
    public void Typing_on_a_line_leaves_every_other_line_as_it_was(string note) => Ui.Run(ui =>
    {
        var before = Lf(note).Split('\n');
        var lines = Open(ui, note).Document.Blocks.SelectMany(Paragraphs).Count();
        for (var line = 0; line < lines; line++)
        {
            var box = Open(ui, note);
            box.CaretPosition = box.Document.Blocks.SelectMany(Paragraphs).ElementAt(line).ContentEnd.GetInsertionPosition(LogicalDirection.Backward);
            Type(box, "x");

            // A line typed right against another block can get the blank line Markdown needs between them.
            var after = Md(box).Split('\n');
            var changed = before.Zip(after).TakeWhile(pair => pair.First == pair.Second).Count();
            var rest = before.Skip(changed + 1).ToArray();
            Assert.Equal(rest, after.TakeLast(rest.Length));
            Assert.InRange(after.Length - before.Length, 0, 2);
        }
    });

    [Fact]
    public void A_title_above_link_definitions_is_still_a_title() => Ui.Run(ui =>
    {
        var box = Open(ui, "# Title\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n");

        Assert.Equal(LineKind.Heading, MarkdownBox.Info(box.Document.Blocks.FirstBlock).Kind);
        Caret(box, 0, 5);
        Type(box, "!");
        Assert.Equal("# Title!\n\nSee [the docs][1].\n\n[1]: https://example.com/docs\n", Md(box));
    });

    [Fact]
    public void A_list_item_holding_only_a_link_definition_keeps_it_when_the_list_is_typed_in() => Ui.Run(ui =>
    {
        var box = Open(ui, "- one\n- [1]: https://example.com/docs");
        AtEnd(box);

        Type(box, "x");

        Assert.Contains("- [1]: https://example.com/docs", Md(box).Split('\n'));
    });

    [Fact]
    public void Pasting_an_answer_with_link_definitions_keeps_its_whole_table() => Ui.Run(ui =>
    {
        const string answer = "| Term | Link |\n| --- | --- |\n| ATP | [wiki][1] |\n\nSome text.\n\n[1]: https://example.com/atp";
        var box = Open(ui, "");

        box.Paste(Clip(text: answer), plain: false);

        Assert.StartsWith(answer, Md(box), StringComparison.Ordinal);
    });
}
