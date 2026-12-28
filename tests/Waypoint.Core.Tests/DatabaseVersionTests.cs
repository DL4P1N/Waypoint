using System.Security.Cryptography;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.Core.Tests;

/// <summary>
/// The database says which version of Waypoint's tables it holds (PRAGMA user_version), so an older Waypoint, such as
/// one the installer went back to, knows when it can't open it, and a restore knows a backup it can't use. Every value
/// is made up.
/// </summary>
public sealed class DatabaseVersionTests : IDisposable
{
    private static readonly DateTime Now = new(2026, 12, 8, 9, 0, 0);

    /// <summary>The first version an older Waypoint can't open: the next thousand.</summary>
    private const int NotOpenable = ((WaypointDatabase.Version / WaypointDatabase.VersionsOlderCanOpen) + 1) * WaypointDatabase.VersionsOlderCanOpen;

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-version-{Guid.NewGuid():N}");
    private readonly string _path;

    public DatabaseVersionTests()
    {
        Directory.CreateDirectory(_folder);
        _path = Path.Combine(_folder, "waypoint.db");
    }

    public void Dispose() => TempFolders.Delete(_folder);

    private static void AddTask(WaypointDatabase database, string title) =>
        database.CompleteCapture(database.AddCapture(title), [new SortedItem(ItemKind.Task, title, new DateOnly(2026, 12, 10), null)]);

    private static List<string> Titles(WaypointDatabase database) => database.GetOpenItems().Select(item => item.Title).Order(StringComparer.Ordinal).ToList();

    private static long VersionOf(string path) => (long)Scalar(path, "PRAGMA user_version")!;

    private static object? Scalar(string path, string sql)
    {
        using var connection = new SqliteConnection(new SqliteConnectionStringBuilder { DataSource = path, Pooling = false }.ToString());
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return command.ExecuteScalar();
    }

    /// <summary>The file as a newer Waypoint would leave it: its own version, and a table and a column this one doesn't know.</summary>
    private static void MadeByNewer(string path, int version)
    {
        SqliteConnection.ClearAllPools();
        Scalar(path, $"""
            CREATE TABLE made_up_later (id INTEGER PRIMARY KEY, words TEXT NOT NULL);
            INSERT INTO made_up_later (words) VALUES ('Made up later words');
            ALTER TABLE items ADD COLUMN made_up_later TEXT;
            PRAGMA user_version = {version};
            """);
    }

    private static string Hash(string path)
    {
        SqliteConnection.ClearAllPools();
        return Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(path)));
    }

    [Fact]
    public void A_new_database_has_this_version()
    {
        _ = new WaypointDatabase(_path);

        Assert.Equal(WaypointDatabase.Version, VersionOf(_path));
    }

    [Fact]
    public void One_from_before_versions_opens_as_it_always_did_and_gets_this_version()
    {
        AddTask(new WaypointDatabase(_path), "Made up errand");
        SqliteConnection.ClearAllPools();
        Scalar(_path, "PRAGMA user_version = 0");

        var database = new WaypointDatabase(_path);

        Assert.Equal(["Made up errand"], Titles(database));
        Assert.Equal(WaypointDatabase.Version, VersionOf(_path));
    }

    [Fact]
    public void One_a_newer_version_only_added_to_opens_and_keeps_its_version()
    {
        AddTask(new WaypointDatabase(_path), "Made up errand");
        MadeByNewer(_path, NotOpenable - 1);

        var database = new WaypointDatabase(_path);
        AddTask(database, "Made up call");

        Assert.Equal(["Made up call", "Made up errand"], Titles(database));
        Assert.Equal(NotOpenable - 1, VersionOf(_path));
        Assert.Equal("Made up later words", Scalar(_path, "SELECT words FROM made_up_later"));
    }

    [Fact]
    public void One_marked_as_not_for_older_versions_is_refused_in_plain_words_and_left_as_it_is()
    {
        AddTask(new WaypointDatabase(_path), "Made up errand");
        MadeByNewer(_path, NotOpenable);
        var before = Hash(_path);

        // Twice: being refused changes nothing, so the next start says the same, and never worse.
        for (var start = 1; start <= 2; start++)
        {
            var refused = Assert.Throws<DatabaseTooNewException>(() => new WaypointDatabase(_path));

            Assert.Equal(before, Hash(_path));
            var problem = OpenProblem.From(refused);
            Assert.Equal(
                "Your data was last used by a newer version of Waypoint, and this version can't open it. Install the newer version again, or put back a backup from before it.",
                problem.Text);
            Assert.True(problem.BackupHelps);
        }

        Assert.Equal(NotOpenable, VersionOf(_path));
    }

    [Fact]
    public void A_backup_carries_the_version_and_an_older_one_restored_is_brought_up_to_this_one()
    {
        var database = new WaypointDatabase(_path);
        AddTask(database, "Made up errand");
        var backup = database.BackUpNow(Now);
        Assert.Equal(WaypointDatabase.Version, VersionOf(backup));

        // A backup from before versions.
        Scalar(backup, "PRAGMA user_version = 0");
        AddTask(database, "Made up call");

        Assert.True(database.RestoreBackup(backup, Now.AddHours(1)).Restored);
        Assert.Equal(["Made up errand"], Titles(database));
        Assert.Equal(WaypointDatabase.Version, VersionOf(_path));
    }

    [Fact]
    public void A_backup_from_a_newer_version_this_one_cant_open_is_refused_before_anything_is_replaced()
    {
        var database = new WaypointDatabase(_path);
        AddTask(database, "Made up errand");
        var backup = database.BackUpNow(Now);
        MadeByNewer(backup, NotOpenable);
        AddTask(database, "Made up call");

        const string Words = "That backup is from a newer Waypoint. Update Waypoint, then restore it. Nothing was changed.";
        Assert.Equal(Words, database.RestoreProblem(backup));
        var result = database.RestoreBackup(backup, Now.AddHours(1));

        Assert.False(result.Restored);
        Assert.Equal(Words, result.Problem);
        Assert.Null(result.SafetyCopy);
        Assert.Equal(["Made up call", "Made up errand"], Titles(database));
        Assert.DoesNotContain(database.GetBackups(), copy => copy.BeforeRestore);
        Assert.Empty(Directory.GetFiles(_folder, "*.restoring*"));

        // Nor is it the backup offered when the data can't be opened.
        Assert.Null(WaypointDatabase.NewestGoodBackup(_path));
    }

    [Fact]
    public void A_backup_a_newer_version_only_added_to_restores_and_keeps_its_version()
    {
        var database = new WaypointDatabase(_path);
        AddTask(database, "Made up errand");
        var backup = database.BackUpNow(Now);
        MadeByNewer(backup, NotOpenable - 1);
        AddTask(database, "Made up call");

        Assert.Null(database.RestoreProblem(backup));
        Assert.True(database.RestoreBackup(backup, Now.AddHours(1)).Restored);

        Assert.Equal(["Made up errand"], Titles(database));
        Assert.Equal(NotOpenable - 1, VersionOf(_path));
        Assert.Equal("Made up later words", Scalar(_path, "SELECT words FROM made_up_later"));
    }
}
