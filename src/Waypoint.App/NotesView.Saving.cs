using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows.Controls;
using System.Windows.Input;
using System.Threading;
using System.Threading.Tasks;
using Waypoint.Core;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Notes;
using Waypoint.Core.Transcription;

namespace Waypoint.App;

/// <summary>Saving the open note: writing the draft.</summary>
public partial class NotesView
{
    // Editor

    private void Save()
    {
        var was = _draft.Id;
        _copyKept = false;
        if (Flush())
        {
            // Only this note changed, so the others aren't read again, which takes a moment once there are thousands.
            Refresh(force: false, onlySaved: was == _draft.Id && !_copyKept ? was : null);
        }
    }

    /// <summary>Set when a save kept another version of the note as a note of its own.</summary>
    private bool _copyKept;

    /// <summary>Once typing stops.</summary>
    private void SaveSoon()
    {
        _saveTimer.Stop();
        Save();
    }

    /// <summary>Writes the draft without touching the rows, so it's safe in the middle of a click.</summary>
    private bool Flush()
    {
        _saveTimer.Stop();
        if (!_draft.ShouldSave)
        {
            return false;
        }

        var now = DateTime.Now;

        // A note changed elsewhere while this editor held it, such as its .md file edited while typing here or a reply
        // added from Discord, would be lost under this save. The save only goes over the text the editor loaded, and
        // any other version is kept as its own note first, as the file sync does. A note removed while it was being
        // typed in comes back as a new one, so the text isn't lost.
        long id;
        if (_draft.Id is { } existing && NoteSaving.SaveKeepingOther(_notes, existing, _draft.Title, _draft.Body, _draft.ExpectedStoredBody, now, _draft.ExpectedStoredTitle, () => _copyKept = true))
        {
            id = existing;
        }
        else
        {
            // A new note started during class goes in that class's folder, titled with the course and date
            // unless a title was typed. The folder is only made once there's a note to put in it.
            var title = _draft.Title;
            if (_draft.Id is null && _draftPlacement is { Course: not null } placement && _maker is { } maker)
            {
                _draftFolder ??= maker.FolderFor(placement, now);
                if (string.IsNullOrWhiteSpace(title) && placement.Title is { } classTitle)
                {
                    title = classTitle;
                }

                _draftPlacement = null;
                TitleBox.Tag = TitleHint;
            }

            id = _notes.CreateNote(title, _draft.Body, now, _draftFolder);
            if (title != _draft.Title)
            {
                _loading = true;
                TitleBox.Text = title;
                _loading = false;
                _draft.Edit(title, _draft.Body);
            }
        }

        _draft.MarkSaved(id);
        Bar.Changed();
        SavedLabel.Text = "Saved";
        return true;
    }
}
