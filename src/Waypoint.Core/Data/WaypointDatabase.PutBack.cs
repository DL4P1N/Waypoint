using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Data;

/// <summary>Why the database couldn't be opened, in words for the person, and whether putting a backup back would help.</summary>
public sealed record OpenProblem(string Text, bool BackupHelps)
{
    public static OpenProblem From(Exception exception) => exception switch
    {
        // SQLite's own codes: busy and locked, then full, then not allowed to read or write, then damaged.
        SqliteException { SqliteErrorCode: 5 or 6 } => new("Another program is using Waypoint's data. Close it, then try again.", false),
        SqliteException { SqliteErrorCode: 13 } => new("The disk is full. Free up some space, then try again.", false),
        SqliteException { SqliteErrorCode: 3 or 8 or 23 } => new("Windows didn't let Waypoint read or write its data. Check the folder, then try again.", false),
        SqliteException { SqliteErrorCode: 11 or 26 } => new("The file with your data is damaged, so it can't be read.", true),
        IOException or UnauthorizedAccessException => new($"{PlainProblem.Describe(exception)} Try again in a moment.", false),
        // Going back to an older Waypoint after a newer one changed the data in a way it can't open. The backups from
        // before that are still ones it can.
        DatabaseTooNewException => new("Your data was last used by a newer version of Waypoint, and this version can't open it. Install the newer version again, or put back a backup from before it.", true),
        _ => new("The file with your data couldn't be read or brought up to date.", true),
    };
}

/// <summary>That backup couldn't be made ready to use, so nothing was changed.</summary>
public sealed class BackupNotUsableException(Exception inner) : Exception("The backup couldn't be made ready.", inner);

/// <param name="SetAside">Where the file that couldn't be opened is kept now.</param>
/// <param name="SyncTurnedOff">The backup is from before the phone was paired, so it has to be paired again.</param>
public sealed record PutBackResult(string? SetAside, bool SyncTurnedOff);

/// <summary>
/// Putting a backup in place of a database that can't be opened, before there's a <see cref="WaypointDatabase"/> to ask.
/// The backup is made ready beside the database first and then renamed to waypoint.db.putback, which is the point the
/// change is decided. From there only files are renamed, and <see cref="FinishPutBack"/>, run at every start before the
/// database is opened, picks up wherever it was cut off. So there's never a start that finds no database and makes an
/// empty one, or one that puts the old file's log beside the new file.
/// </summary>
public sealed partial class WaypointDatabase
{
    private const string PutBackSuffix = ".putback";

    /// <summary>The newest backup that passes the same check a restore makes, or null when none does. Can take a while.</summary>
    /// <param name="leaveOut">Paths already tried.</param>
    public static BackupFile? NewestGoodBackup(string databasePath, IReadOnlyCollection<string>? leaveOut = null) =>
        BackupsIn(BackupFolderFor(databasePath))
            .FirstOrDefault(backup => leaveOut?.Contains(backup.Path) != true && BackupProblem(backup.Path) is null);

    /// <summary>
    /// Puts the backup in place. The file that couldn't be opened is renamed, with its log, never deleted. Throws
    /// <see cref="BackupNotUsableException"/> when that backup can't be used, with nothing changed.
    /// </summary>
    public static PutBackResult PutBack(string databasePath, BackupFile backup)
    {
        PreparePutBack(databasePath, backup);
        return FinishPutBack(databasePath)!;
    }

    internal static void PreparePutBack(string databasePath, BackupFile backup)
    {
        var working = databasePath + WorkingCopySuffix;
        var device = SyncIdentity.Load(IdentityPath(databasePath))?.Device;
        try
        {
            try
            {
                MakeReady(backup.Path, working, database =>
                {
                    database.StartFeedOver(device);

                    // The notes folder is as it was a moment ago, newer than a daily copy, so what's in it comes in.
                    // After a restore the folder holds what was restored instead, and is written over from the copy
                    // from before it, with its files put aside.
                    if (backup.BeforeRestore)
                    {
                        database.MarkNotesRestored();
                    }
                });

                // Then one file with no log beside it, which a rename moves whole.
                using var ready = OpenFile(working, SqliteOpenMode.ReadWrite);
                using var plain = ready.CreateCommand();
                plain.CommandText = "PRAGMA journal_mode = DELETE";
                if (plain.ExecuteScalar() as string != "delete")
                {
                    throw new IOException("The backup's working copy is still in use.");
                }
            }
            catch (Exception exception) when (exception is SqliteException { SqliteErrorCode: not 13 } or InvalidOperationException or FormatException)
            {
                throw new BackupNotUsableException(exception);
            }

            File.Move(working, databasePath + PutBackSuffix, overwrite: true);
        }
        finally
        {
            DeleteWorkingCopy(working);
        }
    }

    /// <summary>
    /// Finishes putting a backup back, if one was decided on: the old file and its log are renamed, and the backup takes
    /// its place. Null when there's nothing to finish. Can be run again after being cut off anywhere.
    /// </summary>
    public static PutBackResult? FinishPutBack(string databasePath)
    {
        var ready = databasePath + PutBackSuffix;
        if (!File.Exists(ready))
        {
            return null;
        }

        LetGo(databasePath);
        var aside = SetAsidePath(databasePath);
        foreach (var ending in FileEndings.Reverse())
        {
            if (File.Exists(databasePath + ending))
            {
                File.Move(databasePath + ending, aside + ending);
            }
        }

        // Sync turned on afresh for a backup from before it would give every row a new uid, and the phone would then
        // have everything twice. So sync stays off until the person pairs the phone again.
        var identity = IdentityPath(databasePath);
        var turnedOff = File.Exists(identity) && !HasSync(ready);
        if (turnedOff)
        {
            File.Move(identity, Path.Combine(Path.GetDirectoryName(identity)!, $"sync-unpaired-{PutBackStamp(ready)}.json"), overwrite: true);
        }

        File.Move(ready, databasePath);
        return new PutBackResult(File.Exists(aside) ? aside : null, turnedOff);
    }

    /// <summary>
    /// Where the old file goes. It's named after the time the backup was made ready, so being cut off between the file
    /// and its log still leaves both with one name.
    /// </summary>
    internal static string SetAsidePath(string databasePath)
    {
        var folder = Path.GetDirectoryName(Path.GetFullPath(databasePath))!;
        var name = $"{BackupPrefix}unreadable-{PutBackStamp(databasePath + PutBackSuffix)}";
        var path = Path.Combine(folder, $"{name}.db");
        for (var copy = 2; FileEndings.Any(ending => File.Exists(databasePath + ending) && File.Exists(path + ending)); copy++)
        {
            path = Path.Combine(folder, $"{name}-{copy}.db");
        }

        return path;
    }

    private static string PutBackStamp(string ready) => File.GetLastWriteTime(ready).ToString(BackupStamp, CultureInfo.InvariantCulture);

    private static string IdentityPath(string databasePath) =>
        Path.Combine(Path.GetDirectoryName(Path.GetFullPath(databasePath))!, SyncIdentity.FileName);

    private static bool HasSync(string path)
    {
        using var connection = OpenFile(path, SqliteOpenMode.ReadOnly);
        return SyncIsOnIn(connection);
    }
}
