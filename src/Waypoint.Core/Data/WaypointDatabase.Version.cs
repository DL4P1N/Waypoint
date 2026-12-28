using Microsoft.Data.Sqlite;

namespace Waypoint.Core.Data;

/// <summary>The database was last changed by a newer Waypoint in a way this version can't open. Nothing was changed.</summary>
public sealed class DatabaseTooNewException(int version)
    : Exception($"The database is version {version}, which Waypoint's version {WaypointDatabase.Version} can't open.")
{
    /// <summary>The database's version.</summary>
    public int Version { get; } = version;
}

/// <summary>
/// The version of the tables, kept in the file as PRAGMA user_version, as the phones keep Room's. A database from
/// before this has 0 there and opens as it always did.
/// </summary>
public sealed partial class WaypointDatabase
{
    /// <summary>
    /// This Waypoint's version of the tables. It goes up by one whenever the tables change in a way an older Waypoint
    /// can still open: a table, a column or an index added, which <see cref="WaypointDatabase(string)"/> makes on every
    /// open and an older version never looks at. So going back to the version before (install.ps1 -Rollback, or the
    /// installer putting it back by itself) keeps working. A change an older Waypoint must not open, such as a column
    /// that means something else from now on, moves this to the next multiple of <see cref="VersionsOlderCanOpen"/>
    /// instead, and should save a copy first the way the calendars change did (<see cref="BeforeCalendarsSuffix"/>),
    /// since going back then needs a backup.
    /// </summary>
    public const int Version = 1;

    /// <summary>
    /// Versions come in thousands. A Waypoint opens any database in its own thousand or an earlier one, whatever was
    /// added since, and refuses one from a later thousand.
    /// </summary>
    public const int VersionsOlderCanOpen = 1000;

    /// <summary>Whether this Waypoint opens a database of that version: any but one from a later thousand.</summary>
    internal static bool Opens(int version) => version / VersionsOlderCanOpen <= Version / VersionsOlderCanOpen;

    internal static int ReadVersion(SqliteConnection connection)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "PRAGMA user_version";
        return Convert.ToInt32(command.ExecuteScalar(), System.Globalization.CultureInfo.InvariantCulture);
    }

    /// <summary>
    /// Before anything is made or changed on open: a database from a later thousand is left exactly as it is, and
    /// opening it fails with <see cref="DatabaseTooNewException"/>, which the window at start puts in plain words.
    /// </summary>
    private void RefuseTooNew()
    {
        using var lease = Connect(out var connection);
        if (ReadVersion(connection) is var version && !Opens(version))
        {
            throw new DatabaseTooNewException(version);
        }
    }

    /// <summary>
    /// Once the tables are up to date, the file says so. A higher version stays: a newer Waypoint added to it, and
    /// what it added is still there.
    /// </summary>
    private void KeepVersion()
    {
        using var lease = Connect(out var connection);
        if (ReadVersion(connection) < Version)
        {
            RunSql(connection, $"PRAGMA user_version = {Version}");
        }
    }

    /// <summary>What Restore says of a backup from a later thousand, in the phones' words.</summary>
    private const string BackupTooNew = "That backup is from a newer Waypoint. Update Waypoint, then restore it. Nothing was changed.";
}
