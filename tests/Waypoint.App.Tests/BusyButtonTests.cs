using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using Waypoint.App;
using Waypoint.Core.Notes;

namespace Waypoint.App.Tests;

/// <summary>A button that switches off while its work runs has the keyboard again once it's done.</summary>
public sealed class BusyButtonTests
{
    [Fact]
    public void A_forms_save_button_has_the_keyboard_again_when_it_could_not_save() => Ui.Run(ui =>
    {
        var save = new Button { Content = "Save" };
        var form = Window.GetWindow(ui.Host(save))!;
        ui.Focus(save);
        var saving = new TaskCompletionSource<string>();
        string? said = null;

        FormSaving.Then(form, save, saving.Task, answer => said = answer);
        ui.Pump();
        Assert.False(save.IsEnabled);
        Assert.Equal("Saving...", save.Content);
        saving.SetResult("That name is taken");
        ui.PumpUntil(() => said is not null, "the answer");
        ui.Pump();

        Assert.Equal("Save", save.Content);
        Assert.Same(save, Keyboard.FocusedElement);
    });

    [Fact]
    public void A_form_that_moves_on_from_its_save_keeps_the_keyboard_where_it_put_it() => Ui.Run(ui =>
    {
        var (save, name) = (new Button { Content = "Save" }, new TextBox());
        var form = Window.GetWindow(ui.Host(new StackPanel { Children = { name, save } }))!;
        ui.Focus(save);
        var saving = new TaskCompletionSource<string>();

        FormSaving.Then(form, save, saving.Task, _ => name.Focus());
        ui.Pump();
        saving.SetResult("");
        ui.PumpUntil(() => save.IsEnabled, "the save");
        ui.Pump();

        Assert.Same(name, Keyboard.FocusedElement);
    });

    [Fact]
    public void Keep_this_notes_audio_has_the_keyboard_again_once_it_is_kept() => Ui.Run(ui =>
    {
        var id = ui.Database.CreateNote("Lecture 14", "malloc and free", DateTime.Now);
        var audio = new SlowAudio();
        var view = new NotesView();
        view.Connect(new LocalNotesData(ui.Database, new NoteMaker(ui.Database, new NoWriter(), null, () => false), null, () => false));
        view.ConnectStudy(audio);
        ui.Host(view);
        view.Refresh(force: true);
        ui.Pump();
        var notes = UiTest.Named<ListBox>(view, "NotesList");
        notes.SelectedItem = notes.Items.Cast<object>().Single(row => UiTest.Prop<long>(row, "Id") == id);
        ui.Pump();
        var button = UiTest.Named<Button>(view, "AudioButton");
        Assert.Equal((Visibility.Visible, "Keep this note's audio"), (button.Visibility, (string)button.Content));
        ui.Focus(button);

        button.RaiseEvent(new RoutedEventArgs(ButtonBase.ClickEvent, button));
        ui.Pump();
        Assert.False(button.IsEnabled);
        audio.Kept.SetResult();
        ui.PumpUntil(() => button.IsEnabled, "the audio kept");
        ui.Pump();

        Assert.Equal("Delete this note's audio", button.Content);
        Assert.Same(button, Keyboard.FocusedElement);
    });

    private sealed class NoWriter : INoteWriter
    {
        public Task<WrittenNotes> WriteAsync(IReadOnlyList<NoteSource> sources, NoteWriteContext context, CancellationToken cancellationToken = default) =>
            throw new InvalidOperationException("Nothing should be written in this test.");
    }

    private sealed class SlowAudio : INoteAudio
    {
        public TaskCompletionSource Kept { get; } = new();

        public IReadOnlyList<NoteRecording> For(long noteId) =>
            [new NoteRecording(1, "Lecture.wav", Kept.Task.IsCompleted ? "kept.wav" : null, "Lecture.wav", [])];

        public async Task<NoteAudioResult> KeepAsync(long noteId, CancellationToken cancellationToken = default)
        {
            await Kept.Task;
            return new NoteAudioResult(true, "Kept.");
        }

        public NoteAudioResult Delete(long noteId) => new(true, "Deleted.");
    }
}
