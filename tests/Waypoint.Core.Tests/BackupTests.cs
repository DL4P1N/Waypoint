using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

public sealed class BackupTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 11, 3, 10, 0, 0);

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-backup-test-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;

    public BackupTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        TempFolders.Delete(_folder);
    }

    [Fact]
    public void BackupsGoInAFolderNextToTheDatabase()
    {
        var path = _database.BackUpNow(Now);

        Assert.Equal(Path.Combine(_folder, "backups"), Path.GetDirectoryName(path));
        Assert.True(File.Exists(path));
        Assert.Empty(Directory.GetFiles(_database.BackupFolder, "*.partial"));
    }

    [Fact]
    public void ACopyCutOffBeforeIsSweptByTheNextBackup()
    {
        Directory.CreateDirectory(_database.BackupFolder);
        var stale = Path.Combine(_database.BackupFolder, "waypoint-2026-11-01-100000.db.partial");
        File.WriteAllText(stale, "half a copy");
        File.SetLastWriteTimeUtc(stale, DateTime.UtcNow.AddDays(-2));
        var journal = stale + "-journal";
        File.WriteAllText(journal, "its journal");
        File.SetLastWriteTimeUtc(journal, DateTime.UtcNow.AddDays(-2));

        _database.BackUpNow(Now);

        Assert.False(File.Exists(stale));
        Assert.False(File.Exists(journal));
        Assert.Single(_database.GetBackups());
    }

    [Fact]
    public void ABackupHoldsTheNotesAtThatTime()
    {
        _database.CreateNote("Lecture 1", "Recursion basics", Now);
        var path = _database.BackUpNow(Now);

        var copy = new WaypointDatabase(path);
        Assert.Equal("Lecture 1", Assert.Single(copy.GetNotes()).Title);
    }

    [Fact]
    public void TheDailyBackupHappensOncePerDay()
    {
        Assert.NotNull(_database.BackUpIfDue(Now));
        Assert.Null(_database.BackUpIfDue(Now.AddHours(5)));
        Assert.NotNull(_database.BackUpIfDue(Now.AddDays(1)));
        Assert.Equal(2, _database.GetBackups().Count);
    }

    [Fact]
    public void TwoBackupsInTheSameSecondBothStay()
    {
        var first = _database.BackUpNow(Now);
        var second = _database.BackUpNow(Now);

        Assert.NotEqual(first, second);
        Assert.Equal(2, _database.GetBackups().Count);
    }

    [Fact]
    public void OldBackupsAreClearedAfterAboutTwoWeeks()
    {
        for (var day = 0; day < 20; day++)
        {
            _database.BackUpIfDue(Now.AddDays(day));
        }

        var backups = _database.GetBackups();
        Assert.Equal(WaypointDatabase.BackupsKept, backups.Count);
        Assert.Equal(Now.AddDays(19), backups[0].At);
        Assert.Equal(Now.AddDays(6), backups[^1].At);
    }

    [Fact]
    public void OldBackupsStayWhenThereAreFewOfThem()
    {
        _database.BackUpNow(Now.AddDays(-60));
        _database.BackUpNow(Now);

        Assert.Equal(2, _database.GetBackups().Count);
    }

    [Fact]
    public void RestoreBringsBackTheBackupAndSavesWhatWasThereFirst()
    {
        _database.CreateNote("Kept", "from before", Now);
        var backup = _database.BackUpNow(Now);
        _database.CreateNote("Added later", "after the backup", Now.AddHours(1));

        var result = _database.RestoreBackup(backup, Now.AddHours(2));

        Assert.True(result.Restored);
        Assert.Equal("Kept", Assert.Single(_database.GetNotes()).Title);
        Assert.NotNull(result.SafetyCopy);
        Assert.Contains("before-restore", Path.GetFileName(result.SafetyCopy));
        Assert.Equal(2, new WaypointDatabase(result.SafetyCopy).GetNotes().Count);
        Assert.Contains(_database.GetBackups(), file => file.BeforeRestore && file.Path == result.SafetyCopy);
    }

    [Fact]
    public void ARestoreThatFailsAfterTheCopyIsInIsToldAsRestoredWithAWarning()
    {
        _database.CreateNote("Kept", "from before", Now);

        // The backup carries a trigger that turns down marking the notes as restored, so the step after the copy fails.
        using (var connection = _database.Open())
        using (var command = connection.CreateCommand())
        {
            command.CommandText = "CREATE TRIGGER no_restore_mark BEFORE INSERT ON preferences WHEN NEW.key = 'notes_restored' BEGIN SELECT RAISE(ABORT, 'made to fail'); END";
            command.ExecuteNonQuery();
        }

        var backup = _database.BackUpNow(Now);
        _database.CreateNote("Added later", "after the backup", Now.AddHours(1));

        var result = _database.RestoreBackup(backup, Now.AddHours(2));

        Assert.True(result.Restored);
        Assert.Null(result.Problem);
        Assert.Contains("notes folder", result.Warning);
        Assert.Equal("Kept", Assert.Single(_database.GetNotes()).Title);
        Assert.DoesNotContain("—", result.Warning);
    }

    [Fact]
    public void BeforeRestoreCopiesDoNotPushOutDailyBackups()
    {
        var restoreFrom = Path.Combine(_folder, "saved.db");
        File.Move(_database.BackUpNow(Now.AddDays(-30)), restoreFrom);
        for (var day = 0; day < 20; day++)
        {
            _database.BackUpIfDue(Now.AddDays(day));
            if (day % 4 == 0)
            {
                Assert.True(_database.RestoreBackup(restoreFrom, Now.AddDays(day).AddHours(1)).Restored);
            }
        }

        var backups = _database.GetBackups();
        var daily = backups.Where(backup => !backup.BeforeRestore).ToList();
        Assert.Equal(WaypointDatabase.BackupsKept, daily.Count);
        Assert.Equal(Now.AddDays(6), daily[^1].At);
        var safety = backups.Where(backup => backup.BeforeRestore).ToList();
        Assert.Equal(WaypointDatabase.BeforeRestoreKept, safety.Count);
        Assert.Equal(Now.AddDays(16).AddHours(1), safety[0].At);
    }

    [Fact]
    public void RestoringTheOldestBeforeRestoreCopyReadsItInsteadOfDeletingItFirst()
    {
        // Three restores leave three before-restore copies, the oldest holding only the first note.
        var restoreFrom = _database.BackUpNow(Now.AddDays(-1));
        for (var restore = 0; restore < WaypointDatabase.BeforeRestoreKept; restore++)
        {
            _database.CreateNote($"Made up lecture {restore + 1}", "Made up notes", Now);
            Assert.True(_database.RestoreBackup(restoreFrom, Now.AddHours(restore + 1)).Restored);
        }

        var oldest = _database.GetBackups().Where(backup => backup.BeforeRestore).ToList()[^1];
        var result = _database.RestoreBackup(oldest.Path, Now.AddHours(5));

        Assert.True(result.Restored);
        Assert.Equal("Made up lecture 1", Assert.Single(_database.GetNotes()).Title);
        Assert.True(File.Exists(oldest.Path));

        // It's cleared out once it's as old as the daily ones get, now that it isn't being restored from.
        _database.BackUpNow(Now.AddDays(WaypointDatabase.BackupsKept + 1));
        Assert.False(File.Exists(oldest.Path));
        Assert.Equal(WaypointDatabase.BeforeRestoreKept, _database.GetBackups().Count(backup => backup.BeforeRestore));
    }

    [Fact]
    public void LookingThroughSeveralBackupsKeepsTheCopyFromBeforeTheFirstRestore()
    {
        var older = _database.BackUpNow(Now.AddDays(-1));
        _database.CreateNote("Made up lecture from today", "Made up notes", Now);

        for (var restore = 1; restore <= WaypointDatabase.BeforeRestoreKept + 3; restore++)
        {
            Assert.True(_database.RestoreBackup(older, Now.AddMinutes(restore)).Restored);
        }

        // The daily copies of the next two weeks leave it too.
        for (var day = 1; day < WaypointDatabase.BackupsKept; day++)
        {
            _database.BackUpIfDue(Now.AddDays(day));
        }

        var first = _database.GetBackups().Where(backup => backup.BeforeRestore).ToList()[^1];
        Assert.Equal(Now.AddMinutes(1), first.At);
        Assert.True(_database.RestoreBackup(first.Path, Now.AddDays(WaypointDatabase.BackupsKept - 1)).Restored);
        Assert.Equal("Made up lecture from today", Assert.Single(_database.GetNotes()).Title);
    }

    [Fact]
    public void ABeforeRestoreCopyDoesNotCountAsTheDailyBackup()
    {
        var backup = _database.BackUpNow(Now.AddDays(-1));
        _database.RestoreBackup(backup, Now);

        Assert.NotNull(_database.BackUpIfDue(Now.AddMinutes(1)));
    }

    [Fact]
    public void RestoreRefusesAFileThatIsNotABackup()
    {
        _database.CreateNote("Safe", "body", Now);
        var junk = Path.Combine(_folder, "junk.db");
        File.WriteAllText(junk, "not a database at all, just some text that is long enough to have a header");

        var result = _database.RestoreBackup(junk, Now);

        Assert.False(result.Restored);
        Assert.NotNull(result.Problem);
        Assert.Null(result.SafetyCopy);
        Assert.Single(_database.GetNotes());
    }

    [Fact]
    public void RestoreRefusesAnUnrelatedDatabase()
    {
        var other = Path.Combine(_folder, "other.db");
        using (var connection = new SqliteConnection($"Data Source={other};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "CREATE TABLE things (id INTEGER)";
            command.ExecuteNonQuery();
        }

        Assert.False(_database.RestoreBackup(other, Now).Restored);
    }

    [Fact]
    public void RestoreRefusesTheLiveDatabaseAndMissingFiles()
    {
        Assert.False(_database.RestoreBackup(_database.DatabasePath, Now).Restored);
        Assert.False(_database.RestoreBackup(Path.Combine(_folder, "missing.db"), Now).Restored);
        Assert.Empty(_database.GetBackups());
    }

    [Fact]
    public void ExportWritesOneMarkdownFilePerNoteGroupedByFolder()
    {
        var school = _database.CreateNoteFolder("School", null, Now).Id;
        var cs = _database.CreateNoteFolder("CS 101", school, Now).Id;
        _database.CreateNote("Recursion", "A function that calls itself.", Now, cs);
        _database.CreateNote("Groceries", "eggs", Now);
        _database.CreateNote("Groceries", "milk", Now);
        var gone = _database.CreateNote("Deleted", "x", Now);
        _database.DeleteNote(gone, Now);
        var output = Path.Combine(_folder, "export");

        var written = _database.ExportNotes(output);

        Assert.Equal(3, written);
        var recursion = File.ReadAllText(Path.Combine(output, "School", "CS 101", "Recursion.md"));
        Assert.StartsWith("# Recursion\n", recursion);
        Assert.Contains("A function that calls itself.", recursion);
        Assert.True(File.Exists(Path.Combine(output, "Unfiled", "Groceries.md")));
        Assert.True(File.Exists(Path.Combine(output, "Unfiled", "Groceries (2).md")));
    }

    [Fact]
    public void ExportIncludesEachNotesTranscriptsAndFileText()
    {
        var note = _database.CreateNote("Lecture 4", "# Mitosis\n- phases", Now);
        _database.AddTranscriptSource(note, "Transcript of lecture 4.m4a", "Today we cover mitosis.", null, Now);
        _database.AddNoteSource(note, Waypoint.Core.Notes.NoteSourceKind.Pdf, "slides.pdf", "Prophase, metaphase.", Now);
        _database.CreateNote("Plain", "no sources", Now);
        var output = Path.Combine(_folder, "export");

        _database.ExportNotes(output);

        var lecture = File.ReadAllText(Path.Combine(output, "Unfiled", "Lecture 4.md"));
        Assert.Contains("# Mitosis\n- phases", lecture);
        Assert.Contains("## Sources", lecture);
        Assert.Contains("### Transcript of lecture 4.m4a", lecture);
        Assert.Contains("Today we cover mitosis.", lecture);
        Assert.Contains("### slides.pdf", lecture);
        Assert.Contains("Prophase, metaphase.", lecture);
        Assert.True(lecture.IndexOf("phases", StringComparison.Ordinal) < lecture.IndexOf("## Sources", StringComparison.Ordinal));
        Assert.DoesNotContain("## Sources", File.ReadAllText(Path.Combine(output, "Unfiled", "Plain.md")));
    }

    [Fact]
    public void ExportMakesTitlesSafeForFileNames()
    {
        _database.CreateNote("What? A/B: test", "body", Now);
        _database.CreateNote("CON", "body", Now);
        var output = Path.Combine(_folder, "export");

        _database.ExportNotes(output);

        var names = Directory.GetFiles(Path.Combine(output, "Unfiled")).Select(Path.GetFileName).ToList();
        Assert.Contains("What- A-B- test.md", names);
        Assert.Contains("CON note.md", names);
    }

    /// <summary>Damages a table nothing reads, as a bad spot on the disk would.</summary>
    private void Damage()
    {
        long page, size;
        using (var connection = new SqliteConnection($"Data Source={_database.DatabasePath};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "CREATE TABLE made_up_rows (text TEXT); INSERT INTO made_up_rows VALUES ('made up'); SELECT rootpage FROM sqlite_master WHERE name = 'made_up_rows'";
            page = (long)command.ExecuteScalar()!;
            command.CommandText = "PRAGMA page_size";
            size = (long)command.ExecuteScalar()!;
        }

        SqliteConnection.ClearAllPools();
        using (var connection = new SqliteConnection($"Data Source={_database.DatabasePath};Pooling=False"))
        {
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "PRAGMA wal_checkpoint(TRUNCATE)";
            command.ExecuteNonQuery();
        }

        using var file = new FileStream(_database.DatabasePath, FileMode.Open, FileAccess.Write, FileShare.ReadWrite);
        file.Position = (page - 1) * size;
        file.Write(new byte[] { 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF });
    }

    [Fact]
    public void ADamagedDatabaseMakesNoCopyAndClearsNoGoodOneOut()
    {
        var good = Enumerable.Range(0, WaypointDatabase.BackupsKept + 2).Select(day => _database.BackUpNow(Now.AddDays(day).AddYears(1))).ToList();
        Damage();
        var kept = _database.GetBackups().Count;

        Assert.Throws<BackupDamagedException>(() => _database.BackUpNow(Now.AddYears(2)));

        Assert.Equal(kept, _database.GetBackups().Count);
        Assert.Empty(Directory.GetFiles(_database.BackupFolder, "*.partial*"));

        // The way out is still open: a restore saves how things are first, damaged or not.
        Assert.True(_database.RestoreBackup(good[^1], Now.AddYears(2)).Restored);
        Assert.NotNull(_database.BackUpNow(Now.AddYears(2).AddMinutes(1)));
    }

    private readonly List<string> _said = [];
    private readonly List<Exception> _logged = [];
    private DateTime _clock = Now;

    private WaypointWorker Worker() =>
        new(_database, new WaypointSettings(), _folder, new Host(_said), _logged.Add, new WorkerParts(
            _ => new NoTokens(), Clock: () => _clock, CaptureSorter: new NullSorter(), ConnectGateway: false));

    /// <summary>A file where the backups folder goes, so no copy can be made.</summary>
    private void Block() => File.WriteAllText(_database.BackupFolder, "in the way");

    [Fact]
    public void ADailyBackupThatFailedIsTriedAgainTheSameDay()
    {
        Block();
        var worker = Worker();
        worker.CheckAlerts();
        Assert.Single(_logged);

        File.Delete(_database.BackupFolder);
        _clock = Now.AddMinutes(5);
        worker.CheckAlerts();
        Assert.Empty(_database.GetBackups());

        _clock = Now.AddMinutes(61);
        worker.CheckAlerts();
        Assert.Single(_database.GetBackups());
        Assert.Empty(_said);
    }

    [Fact]
    public void BackupsThatKeepFailingAreSaidOnceWhenTheNewestIsDaysOld()
    {
        var worker = Worker();
        worker.CheckAlerts();
        Assert.Single(_database.GetBackups());

        // The folder can still be read here, but no copy can be written: a folder has the name of each partial file.
        void BlockAt(DateTime at)
        {
            _clock = at;
            Directory.CreateDirectory(Path.Combine(_database.BackupFolder, $"waypoint-{at:yyyy-MM-dd-HHmmss}.db.partial"));
            worker.CheckAlerts();
        }

        for (var day = 1; day <= 6; day++)
        {
            BlockAt(Now.AddDays(day));
            BlockAt(Now.AddDays(day).AddHours(2));
            Assert.Equal(day < 4 ? 0 : 1, _said.Count);
        }

        Assert.Contains("Tuesday, Nov 3", Assert.Single(_said));

        // Working again, and then failing again for days, is a new thing to say.
        _clock = Now.AddDays(7);
        worker.CheckAlerts();
        Assert.Equal(2, _database.GetBackups().Count);
        BlockAt(Now.AddDays(12));
        BlockAt(Now.AddDays(12).AddHours(2));
        Assert.Equal(2, _said.Count);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void FailingBackupsAreSaidEvenWhenEachRunOnlyTriesOnce(bool notingItFailsToo)
    {
        Worker().CheckAlerts();
        Assert.Single(_database.GetBackups());
        if (notingItFailsToo)
        {
            // As on a full disk, where the failure can't be written down either.
            using var connection = new SqliteConnection($"Data Source={_database.DatabasePath};Pooling=False");
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = "CREATE TRIGGER made_up_full BEFORE INSERT ON preferences WHEN NEW.key LIKE 'backup%' BEGIN SELECT RAISE(ABORT, 'made-up full disk'); END";
            command.ExecuteNonQuery();
        }

        // A short run each day, with one try each.
        for (var day = 1; day <= 6; day++)
        {
            _clock = Now.AddDays(day);
            Directory.CreateDirectory(Path.Combine(_database.BackupFolder, $"waypoint-{_clock:yyyy-MM-dd-HHmmss}.db.partial"));
            Worker().CheckAlerts();

            // Where the telling can't be written down either, each later run says it again.
            Assert.Equal(day < 4 ? 0 : notingItFailsToo ? day - 3 : 1, _said.Count);
        }
    }

    [Fact]
    public void OneFailureAfterDaysAwayIsNotSaidYet()
    {
        _database.BackUpNow(Now.AddDays(-10));
        void TryBlockedAt(DateTime at)
        {
            _clock = at;
            Directory.CreateDirectory(Path.Combine(_database.BackupFolder, $"waypoint-{at:yyyy-MM-dd-HHmmss}.db.partial"));
            Worker().CheckAlerts();
        }

        TryBlockedAt(Now);
        Assert.Empty(_said);

        TryBlockedAt(Now.AddHours(1));
        Assert.Single(_said);
    }

    [Fact]
    public void DamagedDataIsSaidOnceAndStraightAway()
    {
        _database.BackUpNow(Now.AddDays(-1));
        Damage();
        var worker = Worker();
        worker.CheckAlerts();
        _clock = Now.AddHours(2);
        worker.CheckAlerts();

        // Not again after a restart either.
        _clock = Now.AddDays(1);
        Worker().CheckAlerts();

        Assert.Contains("damaged", Assert.Single(_said));
        Assert.Single(_database.GetBackups());
    }

    private sealed class Host(List<string> said) : IWorkerHost
    {
        public void ShowNotice(string title, string text)
        {
        }

        public void ShowBackupProblem(string text) => said.Add(text);

        public void ShowReminder(DueReminder reminder, Action closed)
        {
        }

        public void ShowWeeklyReset(string text)
        {
        }

        public void Changed()
        {
        }

        public void Post(Action action) => action();
    }

    [Theory]
    [InlineData("1", "")]
    [InlineData("", "1")]
    public void Whether_Microsoft_ended_the_email_sign_in_is_as_it_was_before_the_restore(string inBackup, string before)
    {
        _database.SetPreference("outlook_signed_out", inBackup);
        var path = _database.BackUpNow(Now);
        _database.SetPreference("outlook_signed_out", before);

        Assert.True(_database.RestoreBackup(path, Now.AddMinutes(1)).Restored);

        Assert.Equal(before, _database.GetPreference("outlook_signed_out"));
    }

    private sealed class NoTokens : ITokenStore
    {
        public string? Load() => null;

        public void Save(string token)
        {
        }
    }

    private sealed class NullSorter : ICaptureSorter
    {
        public Task<CaptureResult?> SortAsync(string text, DateTime writtenAt, AssistantContext context, CancellationToken cancellationToken = default) =>
            Task.FromResult<CaptureResult?>(null);
    }
}
