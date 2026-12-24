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

    /// <summary>What Ctrl+C puts on the clipboard for the selection, as far as pasting it back here goes.</summary>
    private static DataObject Copied(MarkdownBox box)
    {
        var data = Clip(text: box.Selection.Text);
        data.SetData(MarkdownBox.MarkdownFormat, box.SelectionMarkdown());
        return data;
    }

    private const string ThreeLines = "```\na = 1\n    b = __2__\nc = 3\n```";

    [Fact]
    public void Part_of_a_line_of_code_pastes_into_a_sentence_as_just_that_text() => Ui.Run(ui =>
    {
        var box = Open(ui, ThreeLines + "\n\nSet  first.");
        Select(box, 0, 10, 19);
        Assert.Equal("b = __2__", box.Selection.Text);
        var copied = Copied(box);
        Caret(box, 2, 4);

        box.Paste(copied, plain: false);

        Assert.StartsWith(ThreeLines + "\n\nSet b = ", Md(box), StringComparison.Ordinal);
        var line = Open(ui, box.Text).Document.Blocks.LastBlock;
        Assert.Equal("Set b = __2__ first.", new TextRange(line.ContentStart, line.ContentEnd).Text);
    });

    [Fact]
    public void Some_lines_of_a_code_block_paste_elsewhere_as_a_code_block_of_those_lines() => Ui.Run(ui =>
    {
        var box = Open(ui, "```python\na = 1\n    b = __2__\nc = 3\n```\n\n");
        Select(box, 0, 6, 25);
        var copied = Copied(box);
        AtEnd(box);

        box.Paste(copied, plain: false);

        Assert.Equal("```python\na = 1\n    b = __2__\nc = 3\n```\n\n```python\n    b = __2__\nc = 3\n```", Md(box).TrimEnd('\n'));
    });

    [Fact]
    public void A_line_cut_from_a_code_block_and_pasted_lower_down_moves_only_that_line() => Ui.Run(ui =>
    {
        var box = Open(ui, "```\na = 1\nb = 2\nc = 3\nd = 4\n```");
        Select(box, 0, 6, 12);
        var copied = Copied(box);
        box.Selection.Text = "";
        Assert.Equal("```\na = 1\nc = 3\nd = 4\n```", Md(box));
        Caret(box, 0, 12);

        box.Paste(copied, plain: false);

        Assert.Equal("```\na = 1\nc = 3\nb = 2\nd = 4\n```", Md(box));
    });

    [Fact]
    public void A_copy_that_starts_or_ends_inside_code_carries_only_the_lines_selected() => Ui.Run(ui =>
    {
        var box = Open(ui, ThreeLines + "\n\nbetween\n\n" + ThreeLines);
        var paragraphs = box.Document.Blocks.SelectMany(Paragraphs).ToList();
        box.Selection.Select(MarkdownBox.PointerAt(paragraphs[0], 20), MarkdownBox.PointerAt(paragraphs[^1], 5));

        Assert.Equal("```\nc = 3\n```\n\nbetween\n\n```\na = 1\n```", box.SelectionMarkdown());

        box.Selection.Select(paragraphs[0].ContentStart, paragraphs[0].ContentEnd);
        Assert.Equal(ThreeLines, box.SelectionMarkdown());
    });

    [Theory]
    [InlineData("def __init__(self):\n    # set up\n    self.x = 1")]
    [InlineData("    # set up\n    self.x = 1")]
    [InlineData("# comment")]
    [InlineData("- x")]
    [InlineData("| a | b |\n| - | - |\n| 1 | 2 |")]
    public void Pasting_into_a_code_block_puts_the_text_in_as_it_is(string code) => Ui.Run(ui =>
    {
        foreach (var html in new[] { null, "<pre><b>formatted</b> another way</pre>" })
        {
            var box = Open(ui, "```\nfirst\n\nlast\n```");
            Caret(box, 0, 6);

            box.Paste(Clip(html, code.Replace("\n", "\r\n", StringComparison.Ordinal)), plain: false);
            Assert.Equal($"```\nfirst\n{code}\nlast\n```", Md(box));

            Type(box, "!");
            Assert.Equal($"```\nfirst\n{code}!\nlast\n```", Md(box));
        }
    });

    [Fact]
    public void A_copied_line_of_code_keeps_its_indent_in_another_code_block() => Ui.Run(ui =>
    {
        var box = Open(ui, ThreeLines + "\n\n```\n\n```");
        Select(box, 0, 6, 19);
        var copied = Copied(box);
        Caret(box, 2, 0);

        box.Paste(copied, plain: false);

        Assert.Equal(ThreeLines + "\n\n```\n    b = __2__\n```", Md(box));
    });

    /// <summary>The plain text of these has a bullet drawn in it and nothing for the table, so they go in from their Markdown.</summary>
    [Fact]
    public void A_list_and_a_table_copied_from_a_note_paste_into_code_with_their_text() => Ui.Run(ui =>
    {
        var box = Open(ui, "- one\n- two\n\n| a |\n| - |\n| 1 |\n\nend");
        box.SelectAll();
        var copied = Copied(box);
        box = Open(ui, "```\n\n```");
        Caret(box, 0, 0);

        box.Paste(copied, plain: false);

        Assert.Equal("```\none\ntwo\n\n| a |\n| - |\n| 1 |\n\nend\n```", Md(box));
    });
}
