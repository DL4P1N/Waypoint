using System.Globalization;
using System.Text;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

/// <summary>One saved copy of the database. BeforeRestore marks the copy taken just before a restore.</summary>
public sealed record BackupFile(string Path, DateTime At, bool BeforeRestore, bool BeforeNoteRepair = false, bool BeforeCalendars = false)
{
    /// <summary>A copy made for a reason of its own rather than the daily one, so it never counts as that day's.</summary>
    public bool KeptApart => BeforeRestore || BeforeNoteRepair || BeforeCalendars;
}

/// <summary>
/// What came of a restore. SafetyCopy is how things were just before, so the restore can be undone. Warning says what
/// didn't finish after the restored data was in, which leaves it restored.
/// </summary>
public sealed record RestoreResult(bool Restored, string? SafetyCopy, string? Problem = null, string? Warning = null);

/// <summary>The copy just made is damaged, which means the data it came from is. No copy was kept, and no older one was cleared out.</summary>
public sealed class BackupDamagedException() : Exception("Part of Waypoint's data is damaged, so no backup was made. The older ones are all kept.");

public sealed partial class WaypointDatabase
{
    /// <summary>Copies older than this many days go, but the newest this many always stay.</summary>
    public const int BackupsKept = 14;

    /// <summary>
    /// Copies taken just before a restore are kept apart from the daily ones: all of them for <see cref="BackupsKept"/>
    /// days, and the newest this many after that.
    /// </summary>
    public const int BeforeRestoreKept = 3;

    private const string BackupFolderName = "backups";
    private const string BackupPrefix = "waypoint-";
    private const string BeforeRestoreSuffix = "-before-restore";
    private const string BackupStamp = "yyyy-MM-dd-HHmmss";
    private const string UnfiledFolderName = "Unfiled";
    private const int MaxFileNameLength = 80;

    private static readonly HashSet<string> ReservedFileNames = new(StringComparer.OrdinalIgnoreCase)
    {
        "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    };

    public string DatabasePath => Path.GetFullPath(new SqliteConnectionStringBuilder(_connectionString).DataSource);

    /// <summary>A backups folder next to the database, so it follows WAYPOINT_DATA_DIR.</summary>
    public string BackupFolder => BackupFolderFor(DatabasePath);

    public static string BackupFolderFor(string databasePath) =>
        Path.Combine(Path.GetDirectoryName(Path.GetFullPath(databasePath))!, BackupFolderName);

    /// <summary>Saved copies, newest first.</summary>
    public IReadOnlyList<BackupFile> GetBackups() => BackupsIn(BackupFolder);

    private static IReadOnlyList<BackupFile> BackupsIn(string folder)
    {
        if (!Directory.Exists(folder))
        {
            return [];
        }

        var backups = new List<BackupFile>();
        foreach (var path in Directory.GetFiles(folder, $"{BackupPrefix}*.db"))
        {
            var name = Path.GetFileNameWithoutExtension(path);
            var stamp = name[BackupPrefix.Length..];
            var beforeRestore = stamp.EndsWith(BeforeRestoreSuffix, StringComparison.OrdinalIgnoreCase);
            var beforeNoteRepair = stamp.EndsWith(BeforeNoteRepairSuffix, StringComparison.OrdinalIgnoreCase);
            var beforeSchedule = stamp.EndsWith(BeforeScheduleSuffix, StringComparison.OrdinalIgnoreCase);
            // The copy from before payment app answers came in is kept the same way as the calendar ones.
            var beforePaymentApp = stamp.EndsWith(BeforePaymentAppSuffix, StringComparison.OrdinalIgnoreCase);
            var beforeCalendars = beforeSchedule || beforePaymentApp || stamp.EndsWith(BeforeCalendarsSuffix, StringComparison.OrdinalIgnoreCase);
            if (beforeSchedule)
            {
                stamp = stamp[..^BeforeScheduleSuffix.Length];
            }
            else if (beforePaymentApp)
            {
                stamp = stamp[..^BeforePaymentAppSuffix.Length];
            }
            else if (beforeRestore)
            {
                stamp = stamp[..^BeforeRestoreSuffix.Length];
            }
            else if (beforeNoteRepair)
            {
                stamp = stamp[..^BeforeNoteRepairSuffix.Length];
            }
            else if (beforeCalendars)
            {
                stamp = stamp[..^BeforeCalendarsSuffix.Length];
            }

            if (DateTime.TryParseExact(stamp, BackupStamp, CultureInfo.InvariantCulture, DateTimeStyles.None, out var at))
            {
                backups.Add(new BackupFile(path, at, beforeRestore, beforeNoteRepair, beforeCalendars));
            }
        }

        return backups.OrderByDescending(backup => backup.At).ThenBy(backup => backup.BeforeRestore).ToList();
    }

    /// <summary>The daily copy. Returns its path, or null if today already has one.</summary>
    public string? BackUpIfDue(DateTime now) =>
        GetBackups().Any(backup => !backup.KeptApart && backup.At.Date == now.Date) ? null : BackUpNow(now);

    /// <summary>
    /// Copies the database with SQLite's online backup, which is safe while the app has it open, then
    /// clears out old copies. Returns the new copy's path. A damaged copy isn't kept and clears nothing out, so the
    /// good ones from before the damage stay however long it lasts.
    /// </summary>
    /// <exception cref="BackupDamagedException">The copy, and so the data in use, is damaged.</exception>
    public string BackUpNow(DateTime now)
    {
        var path = SaveCopy(now, "", check: true);
        PruneBackups(now);
        return path;
    }

    /// <summary>
    /// Replaces everything with a saved copy. The file is checked first, and the current data is saved
    /// as a before-restore copy, so nothing is lost if it was the wrong one. The app should restart after.
    /// </summary>
    public RestoreResult RestoreBackup(string backupPath, DateTime now)
    {
        var source = Path.GetFullPath(backupPath);
        if (RestoreProblem(source) is { } problem)
        {
            return new RestoreResult(false, null, problem);
        }

        // Everything the backup needs is done on a working copy: brought up to date, and made ready for sync. Only then
        // does it go in, as one write. So a step that fails, or Waypoint being killed, leaves the current data as it was.
        var working = DatabasePath + WorkingCopySuffix;
        // Read from the data about to be replaced, which may be damaged: that never stops a restore.
        string? repaired = null;
        string? signedOut = null;
        ReadDespiteDamage(() => repaired = GetPreference(TypedMarksRepairedKey));
        ReadDespiteDamage(() => signedOut = GetPreference(Email.OutlookMail.SignedOutKey));
        var syncBefore = ReadSyncBeforeRestore();
        string safetyCopy;
        var marked = false;
        try
        {
            try
            {
                MakeReady(source, working, database =>
                {
                    // An older copy doesn't know its notes' typed marks were already repaired here, and would repair
                    // them and say so again. Whatever came of the repair carries over, and a copy that has its own
                    // answer keeps it.
                    Tried(() =>
                    {
                        if (repaired is not null && database.GetPreference(TypedMarksRepairedKey) is null)
                        {
                            database.SetPreference(TypedMarksRepairedKey, repaired);
                        }
                    });

                    // The email sign-in is in a file of its own, which a restore leaves alone. Whether Microsoft still
                    // takes it is as it was a moment ago, not as it was when the backup was made.
                    Tried(() => database.SetPreference(Email.OutlookMail.SignedOutKey, signedOut ?? ""));

                    // With sync on, the restored data wins on every device, and what the backup doesn't have stays
                    // on them and comes back here.
                    database.RestoreSync(syncBefore);

                    // The notes folder still holds the notes from before. Its next sync writes the restored ones over it.
                    marked = Tried(database.MarkNotesRestored);
                });
            }
            catch (Exception exception) when (exception is not OutOfMemoryException)
            {
                return new RestoreResult(false, null, $"That backup couldn't be made ready for this version of Waypoint, so nothing was changed. {PlainProblem.Report(exception)}");
            }

            safetyCopy = SaveCopy(now, BeforeRestoreSuffix);
            using var ready = OpenFile(working, SqliteOpenMode.ReadWrite);
            using (Connect(out var live))
            {
                ready.BackupDatabase(live);
            }
        }
        finally
        {
            DeleteWorkingCopy(working);
        }

        // From here the restored data is in, and a step after that failing doesn't take it back out, so the restore
        // is still told as done, with what didn't finish.
        ForgetChangeStamps();

        // The restored pages went through the log. Folding them into the file and emptying the log leaves nothing
        // from before the restore in it, so the file on its own is the restored copy.
        var tidied = Tried(() => Execute("PRAGMA wal_checkpoint(TRUNCATE)"));

        // Old copies go only once the restore is in, and never the one it came from, even when that's the oldest.
        tidied &= Tried(() => PruneBackups(now, keep: source));

        // Marking the notes matters most, so it's tried once more after the rest.
        marked = marked || Tried(MarkNotesRestored);

        return new RestoreResult(true, safetyCopy, Warning: !marked ? NotesNotMarked : !tidied ? TidyingNotDone : null);
    }

    /// <summary>The ending of the copy a restore is made ready in, beside the database. Never the only copy of anything.</summary>
    private const string WorkingCopySuffix = ".restoring";

    /// <summary>
    /// Copies a backup to <paramref name="working"/> and opens it there, which brings an older version's tables up to
    /// date and runs the one-time moves. Those have to come before sync is turned on, so only then does
    /// <paramref name="finish"/> do the rest. Throws when any of it fails, so a backup that couldn't be used never goes in.
    /// </summary>
    private static void MakeReady(string source, string working, Action<WaypointDatabase> finish)
    {
        DeleteWorkingCopy(working);
        using (var backup = OpenFile(source, SqliteOpenMode.ReadOnly))
        using (var copy = OpenFile(working, SqliteOpenMode.ReadWriteCreate))
        {
            backup.BackupDatabase(copy);
        }

        try
        {
            finish(new WaypointDatabase(working));
        }
        finally
        {
            // Lets go of the file, which also folds its log in.
            LetGo(working);
        }
    }

    private static bool Tried(Action step)
    {
        try
        {
            step();
            return true;
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            PlainProblem.Report(exception);
            return false;
        }
    }

    /// <summary>The database file, and what SQLite keeps beside it.</summary>
    private static readonly string[] FileEndings = ["", "-wal", "-shm", "-journal"];

    private static void DeleteWorkingCopy(string working)
    {
        foreach (var ending in FileEndings)
        {
            Platform.PartFiles.TryDelete(working + ending);
        }
    }

    private const string NotesNotMarked =
        "Waypoint couldn't mark the notes as restored, so the notes folder may still hold the notes from before. Check it before editing notes there.";

    private const string TidyingNotDone = "Waypoint couldn't tidy up after it, which doesn't change what was restored.";

    /// <summary>
    /// Writes each note as its own Markdown file, in a folder for each notes folder and Unfiled for the
    /// rest. Returns how many were written.
    /// </summary>
    public int ExportNotes(string destination)
    {
        var folders = Flatten(GetNoteFolders()).ToDictionary(folder => folder.Id);
        var used = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var written = 0;

        foreach (var note in GetNotes().OrderBy(note => note.Id))
        {
            var directory = Path.Combine([destination, .. FolderPath(note.FolderId, folders)]);
            Directory.CreateDirectory(directory);

            var baseName = SafeFileName(note.Title, UntitledNote);
            var path = Path.Combine(directory, $"{baseName}.md");
            for (var copy = 2; used.Contains(path) || File.Exists(path); copy++)
            {
                path = Path.Combine(directory, $"{baseName} ({copy}).md");
            }

            used.Add(path);
            File.WriteAllText(path, NoteMarkdown(note, GetNoteSources(note.Id)), new UTF8Encoding(encoderShouldEmitUTF8Identifier: false));
            File.SetLastWriteTime(path, note.At);
            written++;
        }

        // "This didn't help" notes go along as plain text, so they're kept with everything else exported.
        if (GetFeedback() is { Count: > 0 } feedback)
        {
            Directory.CreateDirectory(destination);
            File.WriteAllText(Path.Combine(destination, FeedbackFileName), Feedback.AsText(feedback), new UTF8Encoding(encoderShouldEmitUTF8Identifier: false));
        }

        return written;
    }

    /// <summary>The export's file of "This didn't help" notes.</summary>
    public const string FeedbackFileName = "Feedback.txt";

    /// <summary>
    /// The note, then its sources under a Sources heading: each transcript and file's text, unchanged, so the export
    /// holds everything the notes were written from and not only the notes.
    /// </summary>
    private static string NoteMarkdown(NoteDetail note, IReadOnlyList<Notes.NoteSource> sources)
    {
        var text = new StringBuilder();
        text.Append("# ").Append(note.Title).Append("\n\n");
        text.Append("Made ").Append(note.At.ToString("MMMM d, yyyy, h:mm tt", CultureInfo.InvariantCulture)).Append("\n\n");
        if (note.About is { Length: > 0 } about)
        {
            text.Append("About: ").Append(about).Append("\n\n");
        }

        text.Append(note.Body.TrimEnd()).Append('\n');
        if (sources.Count > 0)
        {
            text.Append("\n## Sources\n");
            foreach (var source in sources)
            {
                text.Append("\n### ").Append(source.Name).Append("\n\n");
                text.Append("Added ").Append(source.CreatedAt.ToString("MMMM d, yyyy, h:mm tt", CultureInfo.InvariantCulture)).Append("\n\n");
                text.Append(source.Text.Replace("\r\n", "\n").TrimEnd()).Append('\n');
            }
        }

        return text.ToString();
    }

    private static List<string> FolderPath(long? folderId, IReadOnlyDictionary<long, NoteFolder> folders)
    {
        var parts = new List<string>();
        var seen = new HashSet<long>();
        for (var at = folderId; at is { } id && folders.TryGetValue(id, out var folder) && seen.Add(id); at = folder.ParentId)
        {
            parts.Insert(0, SafeFileName(folder.Name, "Folder"));
        }

        return parts.Count > 0 ? parts : [UnfiledFolderName];
    }

    private static string SafeFileName(string name, string fallback)
    {
        var invalid = Path.GetInvalidFileNameChars();
        var clean = new string(name.Select(letter => invalid.Contains(letter) || char.IsControl(letter) ? '-' : letter).ToArray()).Trim().TrimEnd('.', ' ');
        if (clean.Length > MaxFileNameLength)
        {
            clean = clean[..MaxFileNameLength].TrimEnd('.', ' ');
        }

        if (clean.Length == 0)
        {
            return fallback;
        }

        return ReservedFileNames.Contains(clean) ? $"{clean} note" : clean;
    }

    /// <summary>
    /// Why that file can't be restored, or null when it can. Checked before anything is stopped for a restore, so a
    /// wrong file never makes Waypoint start again for nothing.
    /// </summary>
    public string? RestoreProblem(string backupPath)
    {
        var source = Path.GetFullPath(backupPath);
        if (!File.Exists(source))
        {
            return "That backup file is gone.";
        }

        return string.Equals(source, DatabasePath, StringComparison.OrdinalIgnoreCase)
            ? "That's the database Waypoint is using now, not a backup."
            : BackupProblem(source);
    }

    /// <summary>Null if the file is a readable Waypoint database of a version this Waypoint opens (<see cref="Version"/>).</summary>
    private static string? BackupProblem(string path)
    {
        try
        {
            using var connection = OpenFile(path, SqliteOpenMode.ReadOnly);
            using var check = connection.CreateCommand();
            check.CommandText = "PRAGMA integrity_check";
            if (check.ExecuteScalar() as string != "ok")
            {
                return "That backup is damaged, so nothing was changed.";
            }

            using var tables = connection.CreateCommand();
            tables.CommandText = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name IN ('captures', 'items')";
            if ((long)tables.ExecuteScalar()! != 2)
            {
                return "That file isn't a Waypoint backup, so nothing was changed.";
            }

            return Opens(ReadVersion(connection)) ? null : BackupTooNew;
        }
        catch (SqliteException)
        {
            return "That file isn't a Waypoint backup, so nothing was changed.";
        }
    }

    /// <summary>Writes to a partial file first, so a copy cut short never looks like a finished backup.</summary>
    /// <param name="check">
    /// Whether a damaged copy is refused. Not for the copy taken just before a restore: damaged data is a good reason to
    /// restore, and that copy is still the only one of how things were.
    /// </param>
    private string SaveCopy(DateTime now, string suffix, bool check = false)
    {
        Directory.CreateDirectory(BackupFolder);
        // Two copies in the same second get the next free second, so every name still reads as a time.
        var at = now;
        var path = BackupPath(at, suffix);
        while (File.Exists(path))
        {
            at = at.AddSeconds(1);
            path = BackupPath(at, suffix);
        }

        // A copy cut off by a crash before, at any time, is never finished, so it goes with its journal rather than fill the disk.
        Platform.PartFiles.SweepStale(BackupFolder, name => name.EndsWith(".partial", StringComparison.OrdinalIgnoreCase) || name.EndsWith(".partial-journal", StringComparison.OrdinalIgnoreCase), Platform.PartFiles.StaleAfter);
        // So is a restore's working copy left by a crash. The backup it came from is still there.
        Platform.PartFiles.SweepStale(Path.GetDirectoryName(DatabasePath)!, name => name.Contains($".db{WorkingCopySuffix}", StringComparison.OrdinalIgnoreCase), Platform.PartFiles.StaleAfter);
        var partial = $"{path}.partial";
        File.Delete(partial);
        try
        {
            using (Connect(out var source))
            using (var target = OpenFile(partial, SqliteOpenMode.ReadWriteCreate))
            {
                source.BackupDatabase(target);

                // The copy keeps a plain journal, so it's one file with no log beside it, and opening it to check it or
                // restore from it never leaves one behind in the backups folder.
                using var plain = target.CreateCommand();
                plain.CommandText = "PRAGMA journal_mode = DELETE";
                plain.ExecuteScalar();

                // SQLite copies pages without reading what's in them, so damage nothing has run into yet comes along.
                if (check && !IsSound(target))
                {
                    throw new BackupDamagedException();
                }
            }

            File.Move(partial, path);
            return path;
        }
        finally
        {
            // A copy that didn't finish, such as with the disk full, goes with its journal.
            Platform.PartFiles.TryDelete(partial);
            Platform.PartFiles.TryDelete(partial + "-journal");
        }
    }

    private static bool IsSound(SqliteConnection connection)
    {
        try
        {
            using var check = connection.CreateCommand();
            check.CommandText = "PRAGMA quick_check(1)";
            return check.ExecuteScalar() as string == "ok";
        }
        catch (SqliteException exception) when (exception.SqliteErrorCode is 11 or 26)
        {
            // SQLITE_CORRUPT and SQLITE_NOTADB: too damaged to even look through.
            return false;
        }
    }

    private string BackupPath(DateTime at, string suffix) =>
        Path.Combine(BackupFolder, $"{BackupPrefix}{at.ToString(BackupStamp, CultureInfo.InvariantCulture)}{suffix}.db");

    /// <summary>
    /// Daily copies and before-restore copies are counted apart, so restoring a few times never pushes out a daily
    /// one. Both go only by age: looking through several backups in a row leaves a before-restore copy each time, and
    /// the first of them is the only one holding how things really were.
    /// </summary>
    private void PruneBackups(DateTime now, string? keep = null)
    {
        var cutoff = now.Date.AddDays(-BackupsKept);
        var backups = GetBackups();
        // The copies from before the notes' typed marks were repaired, before calendars came in and before payment app answers are never cleared out,
        // so those changes can always be undone.
        var old = backups.Where(backup => !backup.KeptApart).Skip(BackupsKept)
            .Concat(backups.Where(backup => backup.BeforeRestore).Skip(BeforeRestoreKept))
            .Where(backup => backup.At.Date <= cutoff)
            .Where(backup => keep is null || !string.Equals(Path.GetFullPath(backup.Path), keep, StringComparison.OrdinalIgnoreCase))
            .ToList();
        foreach (var copy in old)
        {
            try
            {
                File.Delete(copy.Path);
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
            {
                // Left for the next day's pass.
            }
        }
    }

    /// <summary>Unpooled, so the file is let go as soon as the copy is done.</summary>
    private static SqliteConnection OpenFile(string path, SqliteOpenMode mode)
    {
        var connection = new SqliteConnection(new SqliteConnectionStringBuilder { DataSource = path, Mode = mode, Pooling = false }.ToString());
        connection.Open();
        return connection;
    }
}
