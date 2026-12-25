using System.IO;
using System.Text.Json.Nodes;
using System.Windows.Input;
using Waypoint.App;

namespace Waypoint.App.Tests;

/// <summary>
/// Lists edited in the formatted editor against shared/notes/list-vectors.json, which the phones' editor runs too
/// (ListVectorsTest.kt). Everything in it is made up.
/// </summary>
public sealed partial class MarkdownBoxTests
{
    [Fact]
    public void Every_shared_list_case_is_written_as_expected_and_reads_as_shown() => Ui.Run(ui =>
    {
        var root = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "notes", "list-vectors.json")))!;
        var cases = root["cases"]!.AsArray();
        Assert.True(cases.Count >= 12, $"The shared file should hold at least 12 cases, has {cases.Count}");

        foreach (var testCase in cases.Select(node => node!))
        {
            var name = testCase["name"]!.GetValue<string>();
            var box = Open(ui, testCase["note"]!.GetValue<string>());
            foreach (var step in testCase["steps"]!.AsArray().Select(node => node!))
            {
                if (step["caret"] is JsonArray caret)
                {
                    Caret(box, caret[0]!.GetValue<int>(), caret[1]!.GetValue<int>());
                }

                if (step["type"] is { } typed)
                {
                    Type(box, typed.GetValue<string>());
                }

                if (step["paste"] is { } pasted)
                {
                    box.Paste(Clip(text: pasted.GetValue<string>()), plain: false);
                }

                switch (step["do"]?.GetValue<string>())
                {
                    case null:
                        break;
                    case "number":
                        Press(box, Key.D7, ModifierKeys.Control | ModifierKeys.Shift);
                        break;
                    case "bullet":
                        Press(box, Key.D8, ModifierKeys.Control | ModifierKeys.Shift);
                        break;
                    case "indent":
                        Press(box, Key.Tab);
                        break;
                    case "outdent":
                        Press(box, Key.Tab, ModifierKeys.Shift);
                        break;
                    case "soft-enter":
                        Press(box, Key.Enter, ModifierKeys.Shift);
                        break;
                    case var other:
                        Assert.Fail($"{name}: {other} isn't a step");
                        break;
                }
            }

            Assert.Equal((name, testCase["expected"]!.GetValue<string>()), (name, Md(box)));
            Assert.Equal((name, Levels(box)), (name, Levels(Open(ui, box.Text))));
        }
    });
}
