using System.IO;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Media;
using Waypoint.App;
using Waypoint.Core.Ai;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Files;
using Waypoint.Core.Notes;
using Waypoint.Core.Recording;

namespace Waypoint.App.Tests;

/// <summary>What the pages offer while AI is off or a feature isn't ticked: the Add steps box, and notes with no Rewrite.</summary>
public sealed class WithoutAiViewTests
{
    private static Action<AddStepsWindow>? _stepsShown;

    private static readonly Lazy<bool> StepsWatched = new(() =>
    {
        EventManager.RegisterClassHandler(typeof(AddStepsWindow), FrameworkElement.LoadedEvent, new RoutedEventHandler((sender, _) => _stepsShown?.Invoke((AddStepsWindow)sender)));
        return true;
    });

    private static void Click(Button button) => button.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent, button));

    private static List<TextBox> Lines(AddStepsWindow form) => UiTest.Named<StackPanel>(form, "Lines").Children.OfType<TextBox>().ToList();

    /// <summary>Runs <paramref name="open"/>, with each Add steps box it opens handed to <paramref name="answer"/> and then closed.</summary>
    private static int WithStepsBox(Action open, Action<AddStepsWindow> answer)
    {
        _ = StepsWatched.Value;
        var shown = 0;
        _stepsShown = form =>
        {
            shown++;
            try
            {
                answer(form);
            }
            finally
            {
                if (form.IsVisible && form.DialogResult is null)
                {
                    form.Close();
                }
            }
        };
        try
        {
            open();
        }
        finally
        {
            _stepsShown = null;
        }

        return shown;
    }

    private static CheckBox Row(TodayView view, string title)
    {
        view.UpdateLayout();
        return UiTest.Descendants<CheckBox>(UiTest.Named<ScrollViewer>(view, "ItemsScroll"))
            .Single(box => box.DataContext is { } row && row.GetType().Name == "ItemRow" && UiTest.Prop<string>(row, "Title") == title);
    }

    private static (TodayView View, List<string> Sent) ToDo(UiTest ui, bool ai)
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Paper", DateOnly.FromDateTime(DateTime.Now)), DateTime.Now);
        var sent = new List<string>();
        var view = new TodayView { BreaksDownWithAi = () => ai };
        view.Connect(ui.Database, () => { }, sent.Add, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();
        return (view, sent);
    }

    [Fact]
    public void Break_down_without_ai_opens_three_lines_and_saves_what_is_typed_with_undo() => Ui.Run(ui =>
    {
        var (view, sent) = ToDo(ui, ai: false);

        var shown = WithStepsBox(() => ui.Choose(ui.RightClick(Row(view, "Paper"))!, "Break down"), form =>
        {
            var lines = Lines(form);
            Assert.Equal(["Step 1", "Step 2", "Step 3"], lines.Select(AutomationProperties.GetName));
            Assert.Equal("Paper", UiTest.Named<TextBlock>(form, "ItemTitle").Text);
            lines[0].Text = "Outline";
            Click(UiTest.Named<Button>(form, "MoreButton"));
            Lines(form)[3].Text = "Draft";
            Click(UiTest.Named<Button>(form, "Save"));
        });
        ui.Pump();

        Assert.Equal(1, shown);
        Assert.Empty(sent);
        Assert.Equal(["Outline", "Draft"], ui.Database.GetOpenItems().Where(item => item.ParentRef is not null).Select(item => item.Title));
        var bar = UiTest.Named<UndoBar>(view, "Bar");
        Assert.Equal("Added 2 steps to Paper", UiTest.Named<TextBlock>(bar, "Message").Text);

        Click(UiTest.Named<Button>(bar, "UndoButton"));
        ui.Pump();
        Assert.DoesNotContain(ui.Database.GetOpenItems(), item => item.ParentRef is not null);
    });

    [Fact]
    public void The_steps_box_says_when_nothing_is_typed_and_stays_open_when_it_cant_save() => Ui.Run(ui =>
    {
        var owner = Window.GetWindow(ui.Host(new Grid()));
        var saves = 0;
        var shown = WithStepsBox(() => new AddStepsWindow(owner, "Paper", _ =>
        {
            saves++;
            return Task.FromResult<string?>("Paper isn't on To do any more.");
        }).ShowDialog(), form =>
        {
            var problem = UiTest.Named<TextBlock>(form, "Problem");
            Assert.Equal(AutomationLiveSetting.Polite, AutomationProperties.GetLiveSetting(problem));
            Click(UiTest.Named<Button>(form, "Save"));
            Assert.Equal((0, "Type at least one step first."), (saves, problem.Text));

            Lines(form)[1].Text = "Outline";
            Assert.Equal(Visibility.Collapsed, problem.Visibility);
            Click(UiTest.Named<Button>(form, "Save"));
            Assert.Equal((1, "Paper isn't on To do any more."), (saves, problem.Text));
            Assert.True(form.IsVisible);
            Assert.Equal(["Outline"], form.Steps);

            // As many lines as can be saved at once, and no more, so none is ever dropped.
            var more = UiTest.Named<Button>(form, "MoreButton");
            for (var press = 0; press < 20 && more.IsEnabled; press++)
            {
                Click(more);
            }

            Assert.Equal(ReminderPlan.MaxSteps, Lines(form).Count);
            Assert.Equal(AddStepsWindow.NoMore, problem.Text);
        });

        Assert.Equal(1, shown);
    });

    [Fact]
    public void Break_down_with_ai_is_still_typed_for_the_sorter() => Ui.Run(ui =>
    {
        var (view, sent) = ToDo(ui, ai: true);

        Assert.Equal(0, WithStepsBox(() => ui.Choose(ui.RightClick(Row(view, "Paper"))!, "Break down"), _ => { }));

        Assert.Equal(["break down Paper"], sent);
    });

    [Fact]
    public void Only_break_down_and_an_items_own_name_open_the_box_from_ask() => Ui.Run(ui =>
    {
        var paper = ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Paper", DateOnly.FromDateTime(DateTime.Now)), DateTime.Now).Item!;
        ui.Database.AddSteps(paper, ["Outline"], DateTime.Now);
        var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { });

        Assert.False(window.AddStepsFor("break down the boxes"));
        Assert.False(window.AddStepsFor("Paper"));
        Assert.False(window.AddStepsFor("break down Outline"));
    });

    [Fact]
    public void Make_it_smaller_names_claude_only_while_ai_writes_the_step() => Ui.Run(ui =>
    {
        var paper = ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Paper", DateOnly.FromDateTime(DateTime.Now)), DateTime.Now).Item!;
        ui.Database.StartActivation(ItemRef.Format(paper), "Open the doc", null, Activation.TypedMethod, DateTime.Now);
        var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { });
        var smaller = UiTest.Named<Button>(window, "SmallerButton");

        window.Refresh(0, null, null, null, null, null);
        Assert.Contains("Claude", (string)smaller.ToolTip);

        UiTest.Named<TodayView>(window, "TodayPage").BreaksDownWithAi = () => false;
        window.Refresh(0, null, null, null, null, null);
        Assert.Equal("Gives a smaller step.", smaller.ToolTip);
    });

    private sealed class FakeWriter : INoteWriter
    {
        public Task<WrittenNotes> WriteAsync(IReadOnlyList<NoteSource> sources, NoteWriteContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult(new WrittenNotes("# Written by AI", []));
    }

    private sealed class NoAi : IAiRunner
    {
        public AiProviderKind Kind => AiProviderKind.ClaudeCli;

        public Task<AiReply> RunAsync(AiRequest request, CancellationToken cancellationToken) => throw new InvalidOperationException("AI was asked while it was off.");
    }

    [Fact]
    public void Rewrite_shows_only_while_ai_writes_notes_and_a_plain_note_never_says_ai_wrote_it() => Ui.Run(ui =>
    {
        var ai = false;
        var maker = new NoteMaker(ui.Database, new FakeWriter(), null, () => ai);
        var view = new NotesView();
        view.Connect(new LocalNotesData(ui.Database, maker, new NoAi(), () => ai));
        ui.Host(view);
        view.Refresh(force: true);
        var id = maker.StartFromFile(new FileText("cells.txt", "Cells divide."), null, false, DateTime.Now).NoteId;
        view.ShowNote(id);
        ui.Pump();
        var status = UiTest.Named<TextBlock>(view, "StatusText");
        var button = UiTest.Named<Button>(view, "StatusButton");
        var change = UiTest.Named<DockPanel>(view, "ChangePanel");
        Assert.Equal("Write notes", button.Content);

        Click(button);
        ui.PumpUntil(() => status.Text.StartsWith("Text from Sources", StringComparison.Ordinal), "the plain note");

        Assert.Equal("## cells.txt\n\nCells divide.", ui.Database.GetNote(id)!.Body.Replace("\r\n", "\n"));
        Assert.Contains(PlainNotes.MadeLine, UiTest.Named<TextBlock>(UiTest.Named<UndoBar>(view, "Bar"), "Message").Text);
        Assert.DoesNotContain("Claude", status.Text);
        Assert.Equal(Visibility.Collapsed, change.Visibility);
        Assert.Equal(Visibility.Collapsed, button.Visibility);

        // Turned on in Settings, the page offers it when it's next shown, and off again takes it away.
        ai = true;
        view.Refresh();
        ui.Pump();
        Assert.Equal(Visibility.Visible, change.Visibility);
        Assert.Equal((Visibility.Visible, "Write notes"), (button.Visibility, (string)button.Content));
        ai = false;
        view.Refresh();
        ui.Pump();
        Assert.Equal(Visibility.Collapsed, change.Visibility);
    });

    [Fact]
    public void Studying_without_ai_makes_the_note_and_opens_it() => Ui.Run(ui =>
    {
        var folder = ui.Database.CreateClassFolder("BIO 101", DateTime.Now).Id;
        ui.Database.CreateNote("Lecture 1", "# Cells\nSmall.", DateTime.Now, folder);
        var view = new NotesView();
        view.Connect(new LocalNotesData(ui.Database, new NoteMaker(ui.Database, new FakeWriter(), null, () => false), new NoAi(), () => false));
        view.ConnectStudy(new NoteAudio(ui.Database, Path.GetTempPath()));
        ui.Host(view);
        view.Refresh(force: true);
        ui.Pump();

        view.StudyForExam(new StoredItem(5, ItemKind.Exam, "Midterm", null, null, false, Course: "BIO 101"));
        var title = UiTest.Named<TextBox>(view, "TitleBox");
        ui.PumpUntil(() => title.Text == "Study: Midterm", "the study note");

        Assert.Contains(SelfTest.MadeLine, UiTest.Named<TextBlock>(UiTest.Named<UndoBar>(view, "Bar"), "Message").Text);
        Assert.StartsWith("Practice questions made from the headings", UiTest.Named<TextBlock>(view, "StatusText").Text, StringComparison.Ordinal);
        Assert.Equal("Make them again", UiTest.Named<Button>(view, "StatusButton").Content);
    });

    [Fact]
    public void Recording_without_ai_says_nothing_is_sent() => Ui.Run(ui =>
    {
        var owner = Window.GetWindow(ui.Host(new Grid()));

        Assert.DoesNotContain("Claude", UiTest.Named<TextBlock>(new RecordWindow(owner, null, AudioInput.Microphone, false, withAi: false), "Privacy").Text);
        Assert.Contains("Claude", UiTest.Named<TextBlock>(new RecordWindow(owner, null, AudioInput.Microphone, false), "Privacy").Text);
        Assert.DoesNotContain("Claude", UiTest.Named<TextBlock>(new AudioImportWindow(owner, ["a.wav"], null, withAi: false), "Detail").Text);
    });

    [Fact]
    public void The_gap_in_a_list_row_counts_as_the_row() => Ui.Run(ui =>
    {
        ui.Database.AddToList("packing", ["milk"], 0, DateTime.Now);
        var view = new NotesView();
        view.Connect(ui.Database);
        ui.Host(view);
        view.OpenList("packing");
        ui.Pump();
        var delete = UiTest.Descendants<Button>(view).Single(button => AutomationProperties.GetName(button) == "Delete milk");
        var row = (Grid)VisualTreeHelper.GetParent(delete);

        // A point in the words' right margin, where nothing else is drawn.
        var gap = new Point(delete.TranslatePoint(new Point(0, 0), row).X - 4, row.ActualHeight / 2);

        Assert.Same(row, row.InputHitTest(gap));
    });
}
