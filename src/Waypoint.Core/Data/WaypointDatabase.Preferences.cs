using Microsoft.Data.Sqlite;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Data;

/// <summary>Preferences are read through <see cref="IPreferences"/>, so a page can be given another source, such as one made up in a test.</summary>
public sealed partial class WaypointDatabase : IPreferences
{
    public string? GetPreference(string key)
    {
        using var lease = Connect(out var connection);
        return ReadPreference(connection, key);
    }

    public void SetPreference(string key, string value)
    {
        using var lease = ConnectForWrite(out var connection);
        WritePreference(connection, key, value);
    }

    public void DeletePreference(string key)
    {
        using var lease = ConnectForWrite(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "DELETE FROM preferences WHERE key = $key";
        command.Parameters.AddWithValue("$key", key);
        command.ExecuteNonQuery();
    }

    /// <summary>Sets several preferences in one write, for values that only make sense together.</summary>
    public void SetPreferences(params (string Key, string Value)[] values)
    {
        using var lease = Connect(out var connection);
        using var transaction = Begin(connection);
        foreach (var (key, value) in values)
        {
            WritePreference(connection, key, value);
        }

        transaction.Commit();
    }

    /// <summary>
    /// Stamps a synced preference as if just set, though its value is the same, so the next sync sends it again.
    /// Nothing happens while sync is off, or for a key that isn't kept or doesn't sync.
    /// </summary>
    internal void SendPreferenceAgain(string key)
    {
        using var lease = Connect(out var connection);
        if (!SyncIsOnIn(connection) || Sync.Table("preferences") is not { } spec || !spec.OnlyKeys.Contains(key))
        {
            return;
        }

        using var transaction = Begin(connection);
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO sync_touch (t, u, g) SELECT 'preferences', 'pref:' || key, 'value' FROM preferences WHERE key = $key";
        command.Parameters.AddWithValue("$key", key);
        command.ExecuteNonQuery();
        transaction.Commit();
    }

    private static string? ReadPreference(SqliteConnection connection, string key)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT value FROM preferences WHERE key = $key";
        command.Parameters.AddWithValue("$key", key);
        return command.ExecuteScalar() as string;
    }

    private static void WritePreference(SqliteConnection connection, string key, string value)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "INSERT INTO preferences (key, value) VALUES ($key, $value) ON CONFLICT (key) DO UPDATE SET value = excluded.value";
        command.Parameters.AddWithValue("$key", key);
        command.Parameters.AddWithValue("$value", value);
        command.ExecuteNonQuery();
    }
}
