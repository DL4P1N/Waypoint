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

    public static IEnumerable<object[]> NotesWithOddLists() =>
    [
        ["- a\n  ```\n  x\n  ```\n  <div>\n  y\n  </div>\n- b\n"],
        ["-   wide\n\n      still its text\n    - under\nlazy\n\n        code\n-\n  - under an empty one\n"],
        ["-\ttab\n\t- under\n\t\t1. deeper\n\n\t\t   text\n"],
        ["9. nine\n   - under\n10. ten\n    - under\n\n    > quote\n"],
    ];

    /// <summary>What's typed is on one line, and every other line is exactly as it was loaded.</summary>
    [Theory]
    [MemberData(nameof(NotesWithLinkDefinitions))]
    [MemberData(nameof(NotesWithOddLists))]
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

    [Theory]
    [InlineData("The red apple fell.", 7, 13, "The red apple fell.", 3, "The apple red apple fell.")]
    [InlineData("The red apple fell.", 4, 8, "One two.", 4, "One red two.")]
    [InlineData("The **red** apple.", 3, 7, "One two.", 3, "One **red** two.")]
    [InlineData("- The red apple", 3, 7, "One two.", 3, "One red two.")]
    [InlineData("The red apple.", 3, 4, "Onetwo.", 3, "One two.")]
    [InlineData("The red apple.", 4, 7, "One two.", 4, "One redtwo.")]
    public void A_space_at_the_edge_of_what_was_copied_is_pasted_too(string from, int start, int end, string into, int at, string expected) => Ui.Run(ui =>
    {
        var source = Open(ui, from);
        Select(source, 0, start, end);
        var copied = Copied(source);
        var box = Open(ui, into);
        Caret(box, 0, at);

        box.Paste(copied, plain: false);

        Assert.Equal(expected, Md(box));
    });

    [Fact]
    public void Two_lines_copied_from_inside_each_keep_the_spaces_at_both_ends() => Ui.Run(ui =>
    {
        var box = Open(ui, "One two\n\nthree four\n\nab");
        var lines = box.Document.Blocks.SelectMany(Paragraphs).ToList();
        Paragraph Line(string text) => lines.Single(line => new TextRange(line.ContentStart, line.ContentEnd).Text == text);
        box.Selection.Select(MarkdownBox.PointerAt(Line("One two"), 3), MarkdownBox.PointerAt(Line("three four"), 6));
        var copied = Copied(box);
        box.CaretPosition = MarkdownBox.PointerAt(Line("ab"), 1);

        box.Paste(copied, plain: false);

        Assert.EndsWith("a two\n\nthree b", Md(box), StringComparison.Ordinal);
    });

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

    private static string Levels(MarkdownBox box) =>
        string.Join(" ", box.Document.Blocks.Select(MarkdownBox.Info).Where(info => info.Kind is LineKind.Item or LineKind.More or LineKind.Raw)
            .Select(info => $"{info.Kind}{(info.Kind == LineKind.Raw ? "" : info.Level)}"));

    /// <summary>The note as saved and read again has the same lines under the same items as the editor showed.</summary>
    private static void ReadsAsShown(UiTest ui, MarkdownBox box) => Assert.Equal(Levels(box), Levels(Open(ui, box.Text)));

    [Fact]
    public void Numbering_a_bullet_keeps_its_sub_items_under_it() => Ui.Run(ui =>
    {
        var box = Open(ui, "- Fruit\n  - Apple\n    - __Red__\n  - Pear\n- Veg");
        Caret(box, 0, 2);

        Press(box, Key.D7, ModifierKeys.Control | ModifierKeys.Shift);
        Assert.Equal("1. Fruit\n   - Apple\n     - __Red__\n   - Pear\n- Veg", Md(box));
        ReadsAsShown(ui, box);

        ApplicationCommands.Undo.Execute(null, box);
        Assert.Equal("- Fruit\n  - Apple\n    - __Red__\n  - Pear\n- Veg", Md(box));
    });

    [Fact]
    public void Making_it_a_bullet_again_gives_its_sub_items_their_own_indent_back() => Ui.Run(ui =>
    {
        const string note = "- Fruit\n  - Apple\n- Veg";
        var box = Open(ui, note);
        Caret(box, 0, 2);

        Press(box, Key.D7, ModifierKeys.Control | ModifierKeys.Shift);
        Press(box, Key.D8, ModifierKeys.Control | ModifierKeys.Shift);

        Assert.Equal(note, Md(box));
    });

    [Fact]
    public void Numbering_a_whole_nested_list_keeps_it_nested() => Ui.Run(ui =>
    {
        var box = Open(ui, "- Fruit\n  - Apple\n  - Pear\n- Veg");
        box.SelectAll();

        Press(box, Key.D7, ModifierKeys.Control | ModifierKeys.Shift);

        Assert.Equal("1. Fruit\n   1. Apple\n   2. Pear\n2. Veg", Md(box));
        ReadsAsShown(ui, box);
    });

    [Fact]
    public void Numbering_a_list_typed_just_now_keeps_its_sub_items_under_it() => Ui.Run(ui =>
    {
        var box = Open(ui, "");
        Type(box, "- Fruit\n");
        Press(box, Key.Tab);
        Type(box, "Apple");
        Press(box, Key.Enter, ModifierKeys.Shift);
        Type(box, "green");
        Assert.Equal("- Fruit\n  - Apple\n    green", Md(box));
        Caret(box, 0, 2);

        Press(box, Key.D7, ModifierKeys.Control | ModifierKeys.Shift);

        Assert.Equal("1. Fruit\n   - Apple\n     green", Md(box));
        ReadsAsShown(ui, box);
    });

    [Fact]
    public void An_item_that_goes_from_9_to_10_keeps_its_sub_items_under_it() => Ui.Run(ui =>
    {
        var box = Open(ui, string.Join("\n", Enumerable.Range(1, 9).Select(n => $"{n}. item {n}")) + "\n   - under nine\n\n     more of it");
        Caret(box, 0, 6);

        Type(box, "\nnew");

        Assert.EndsWith("\n9. item 8\n10. item 9\n    - under nine\n\n      more of it", Md(box), StringComparison.Ordinal);
        ReadsAsShown(ui, box);
    });

    [Fact]
    public void Code_and_paragraphs_inside_an_item_stay_inside_it_when_its_marker_gets_wider() => Ui.Run(ui =>
    {
        var box = Open(ui, "- Fruit\nlazy line\n\n  second paragraph\n  ```\n  code\n    more\n\n  ```\n  - Apple\n\n        indented code\n- Veg");
        var before = Levels(box);
        Caret(box, 0, 2);

        Press(box, Key.D7, ModifierKeys.Control | ModifierKeys.Shift);

        Assert.Equal("1. Fruit\nlazy line\n\n   second paragraph\n   ```\n   code\n     more\n\n   ```\n   - Apple\n\n         indented code\n- Veg", Md(box));
        Assert.Equal(before, Levels(box));
        ReadsAsShown(ui, box);
    });

    [Theory]
    [InlineData("-\ttabbed\n\t- under it")]
    [InlineData("-   wide\n    - under it")]
    [InlineData("10. ten\n    - under it")]
    [InlineData(" - odd\n    - under it")]
    public void Changing_an_item_leaves_a_line_that_is_still_under_it_as_it_was(string note) => Ui.Run(ui =>
    {
        var box = Open(ui, note);
        Caret(box, 0, 2);

        Press(box, Key.D8, ModifierKeys.Control | ModifierKeys.Shift);
        Press(box, Key.D7, ModifierKeys.Control | ModifierKeys.Shift);

        Assert.Equal(note.Split('\n')[1], Md(box).Split('\n')[1]);
        ReadsAsShown(ui, box);
    });

    [Fact]
    public void Enter_at_the_start_of_a_ticked_item_adds_an_open_one_above_and_leaves_it_ticked() => Ui.Run(ui =>
    {
        var box = Open(ui, "- [x] pay __rent__\n- [ ] call bank");
        Caret(box, 0, 0);

        Press(box, Key.Enter);
        Assert.Equal("- [ ] \n- [x] pay __rent__\n- [ ] call bank", Md(box));
        Type(box, "!");
        Assert.Equal("- [ ] \n- [x] !pay **rent**\n- [ ] call bank", Md(box));

        Caret(box, 0, 0);
        Type(box, "new");
        Assert.Equal("- [ ] new\n- [x] !pay **rent**\n- [ ] call bank", Md(box));
    });

    [Theory]
    [InlineData("pay __rent__")]
    [InlineData("> pay __rent__")]
    [InlineData("-   pay __rent__")]
    [InlineData("## pay __rent__")]
    public void Enter_or_a_paste_at_the_start_of_a_line_leaves_the_line_as_it_was_written(string line) => Ui.Run(ui =>
    {
        var box = Open(ui, line);
        Caret(box, 0, 0);

        Press(box, Key.Enter);

        Assert.EndsWith("\n" + line, Md(box), StringComparison.Ordinal);

        box = Open(ui, line);
        Caret(box, 0, 0);
        box.Paste(Clip(text: "# One\n\n- two"), plain: false);
        Assert.Contains("# One\n\n- two\n", Md(box), StringComparison.Ordinal);
        Assert.EndsWith("\n" + line, Md(box), StringComparison.Ordinal);
    });

    [Fact]
    public void Enter_at_the_start_of_a_numbered_item_numbers_the_new_line_and_keeps_sub_items_under_the_text() => Ui.Run(ui =>
    {
        var box = Open(ui, "3. three\n   - under it\n4. four");
        Caret(box, 0, 0);

        Press(box, Key.Enter);

        Assert.Equal("3.\n4. three\n   - under it\n5. four", Md(box));
        ReadsAsShown(ui, box);
    });

    [Fact]
    public void Shift_enter_and_enter_inside_a_ticked_item_leave_its_first_part_ticked() => Ui.Run(ui =>
    {
        var box = Open(ui, "- [x] pay rent");
        Caret(box, 0, 4);
        Press(box, Key.Enter);
        Assert.Equal("- [x] pay\n- [ ] rent", Md(box));

        box = Open(ui, "- [x] pay rent");
        Caret(box, 0, 4);
        Press(box, Key.Enter, ModifierKeys.Shift);
        Assert.Equal("- [x] pay\n  rent", Md(box));
    });

    [Theory]
    [InlineData("one\ntwo ", "- [ ] one\n- [x] twopay rent")]
    [InlineData("- one\n- two", "- one\n- two\n- [x] pay rent")]
    [InlineData("- [ ] one\n- [ ] two\n", "- [ ] one\n- [ ] two\n- [x] pay rent")]
    [InlineData("## One\ntwo\n\n", "## One\ntwo\n\n- [x] pay rent")]
    public void Pasting_lines_at_the_start_of_a_ticked_item_leaves_it_ticked(string pasted, string expected) => Ui.Run(ui =>
    {
        var box = Open(ui, "- [ ] first\n- [x] pay rent\n- [ ] call bank");
        Caret(box, 1, 0);

        box.Paste(Clip(text: pasted), plain: false);

        Assert.Equal($"- [ ] first\n{expected}\n- [ ] call bank", Md(box));
    });
}
