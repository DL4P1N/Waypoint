using Microsoft.Data.Sqlite;

namespace Waypoint.Core.Tests;

/// <summary>Takes a test's own folder away once it's done with it.</summary>
internal static class TempFolders
{
    /// <summary>
    /// Deletes the folder and what's in it. Work a test set going aside can still have the database open for a moment
    /// after the test has what it waited for, so a file in use is tried again for a while instead of failing the test.
    /// </summary>
    public static void Delete(string folder)
    {
        for (var attempt = 1; ; attempt++)
        {
            SqliteConnection.ClearAllPools();
            try
            {
                Directory.Delete(folder, recursive: true);
                return;
            }
            catch (Exception exception) when (exception is IOException or UnauthorizedAccessException && attempt < 100)
            {
                Thread.Sleep(100);
            }
        }
    }
}
