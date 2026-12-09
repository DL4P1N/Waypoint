namespace Waypoint.Core.Data;

public sealed partial class WaypointDatabase
{
    /// <summary>
    /// Whether any capture went through the sorting queue and was finished there. Things typed straight into a page
    /// and imported statements get a capture that's sorted the moment it's made, so those don't count.
    /// </summary>
    public bool HasSortedCaptures()
    {
        using var lease = Connect(out var connection);
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT EXISTS (SELECT 1 FROM captures WHERE sorted_at IS NOT NULL AND sorted_at <> created_at)";
        return Convert.ToInt64(command.ExecuteScalar(), System.Globalization.CultureInfo.InvariantCulture) == 1;
    }
}
