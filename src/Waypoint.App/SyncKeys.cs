using System.IO;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App;

/// <summary>
/// Where the PC keeps its sync secrets: sync.key in the data folder, encrypted to this Windows user with DPAPI, as the
/// sign-ins are (docs/design/sync-design.md 1.5). Backups copy only the database, so it's never in one.
/// </summary>
internal static class SyncKeys
{
    public static ISyncKeyStore ForThisUser(string dataDirectory) =>
        new SyncKeyFile(Path.Combine(dataDirectory, SyncKeyFile.FileName), UserProtection.Instance);
}
