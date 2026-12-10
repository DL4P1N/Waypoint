using System.Net;
using System.Net.Http;
using System.Reflection;
using System.Text;
using System.Text.Json;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Remote;

namespace Waypoint.App.Tests;

/// <summary>
/// A reply added from Discord, or an edit from another PC, landing after the note editor loaded a note and just
/// before its save arrives. It's kept as a note of its own rather than overwritten.
/// </summary>
public sealed class NoteSaveRaceTests
{
    private const long NoteId = 7;

    private const string Kept = "Seed list" + NoteDraft.ElsewhereSuffix;

    private static void Type(MarkdownBox body, string text)
    {
        body.SelectAll();
        body.Selection.Text = text;
        body.CaretIndex = body.Text.Length;
    }

    private static MarkdownBox Open(UiTest ui, NotesView view, long id)
    {
        ui.Host(view);
        view.Refresh(force: true);
        ui.Pump();
        var notes = UiTest.Named<ListBox>(view, "NotesList");
        notes.SelectedItem = notes.Items.Cast<object>().Single(row => UiTest.Prop<long>(row, "Id") == id);
        ui.Pump();
        return UiTest.Named<MarkdownBox>(view, "BodyBox");
    }

    /// <summary>This PC's notes, with a reply from Discord added the way the Discord worker adds one, just before a save arrives.</summary>
    public class AppendBeforeSave : DispatchProxy
    {
        public INotesData Inner { get; set; } = null!;

        public WaypointDatabase Database { get; set; } = null!;

        public string? Reply { get; set; }

        /// <summary>When set, a reply lands before every save.</summary>
        public bool KeepsReplying { get; set; }

        private int _replies;

        protected override object? Invoke(MethodInfo? targetMethod, object?[]? args)
        {
            if (targetMethod!.Name is nameof(INotesData.SaveNote) or nameof(INotesData.SaveNoteIfUnchanged)
                && (Reply ?? (KeepsReplying ? $"reply {++_replies}" : null)) is { } reply)
            {
                Reply = null;
                var id = (long)args![0]!;
                var note = Database.GetNote(id)!;
                Assert.True(Database.SaveNoteIfUnchanged(id, note.Title, $"{note.Body}\n\n{reply}", note.Body, DateTime.Now));
            }

            try
            {
                return targetMethod.Invoke(Inner, args);
            }
            catch (TargetInvocationException exception) when (exception.InnerException is { } inner)
            {
                throw inner;
            }
        }
    }

    [Fact]
    public void On_this_PC_a_reply_landing_just_before_the_save_is_kept() => Ui.Run(ui =>
    {
        var id = ui.Database.CreateNote("Seed list", "radish", DateTime.Now);
        var notes = DispatchProxy.Create<INotesData, AppendBeforeSave>();
        var line = (AppendBeforeSave)(object)notes;
        line.Inner = new LocalNotesData(ui.Database);
        line.Database = ui.Database;
        var view = new NotesView();
        view.Connect(notes);
        var body = Open(ui, view, id);

        Type(body, "radish, kale");
        line.Reply = "beets too";
        view.Leave();

        Assert.Equal("radish, kale", ui.Database.GetNote(id)!.Body);
        var kept = Assert.Single(ui.Database.GetNotes(), note => note.Id != id);
        Assert.Equal(Kept, kept.Title);
        Assert.Equal("radish\n\nbeets too", kept.Body);
    });

    private const string AllReplies = "radish\n\nreply 1\n\nreply 2\n\nreply 3";

    [Fact]
    public void On_this_PC_a_note_changed_again_before_every_try_keeps_both_texts() => Ui.Run(ui =>
    {
        var id = ui.Database.CreateNote("Seed list", "radish", DateTime.Now);
        var notes = DispatchProxy.Create<INotesData, AppendBeforeSave>();
        var line = (AppendBeforeSave)(object)notes;
        line.Inner = new LocalNotesData(ui.Database);
        line.Database = ui.Database;
        var view = new NotesView();
        view.Connect(notes);
        var body = Open(ui, view, id);

        Type(body, "radish, kale");
        line.KeepsReplying = true;
        view.Leave();
        line.KeepsReplying = false;

        // The note keeps every reply, and what was typed is a note of its own beside it.
        Assert.Equal(AllReplies, ui.Database.GetNote(id)!.Body);
        var typed = Assert.Single(ui.Database.GetNotes(), note => note.Id != id && note.Title == "Seed list");
        Assert.Equal("radish, kale", typed.Body);
        Assert.Equal(3, ui.Database.GetNotes().Count(note => note.Title == Kept));
    });
}
