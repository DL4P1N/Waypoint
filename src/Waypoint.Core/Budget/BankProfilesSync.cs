using System.Security.Cryptography;
using System.Text;
using Waypoint.Core.Data;

namespace Waypoint.Core.Budget;

/// <summary>
/// Sends bank-profiles.json to the phone (docs/design/sync-design.md 1.9). The file on this PC is the source: its text is
/// copied into the synced preference bank_profiles whenever it changes, and the phone only reads it. Sync never
/// writes to the file on its own: only the person can have a missing file made from the copy.
/// </summary>
/// <remarks>
/// Only a change to the file here is copied: the hash of the text last copied is kept in bank_profiles_copied, which
/// never syncs. So a value that arrived from another device isn't sent back over and over, and the file's own text,
/// comments and all, is what travels. A file that can't be read as profiles isn't copied, and the profiles in use stay
/// as they were. A file that's taken away takes the preference away too, and the phone goes back to its own wording.
/// <para>
/// Taken away means this PC had the file and now doesn't. The mark names the device that copied it, since a backup
/// holds the mark and the copy but never the file: a PC set up from a backup hasn't lost a file, it never had one.
/// There the copy is left as it is for the phones, Settings says so (<see cref="Waits"/>), and
/// <see cref="WriteBack"/> makes the file from the copy when asked.
/// </para>
/// </remarks>
public static class BankProfilesSync
{
    public const string PreferenceKey = "bank_profiles";

    /// <summary>
    /// The device that last copied the file and the hash of its text, as device:hash, or empty after a file was taken
    /// away. Older copies kept the hash alone, which doesn't say whose it is. Stays on this PC.
    /// </summary>
    public const string CopiedKey = "bank_profiles_copied";

    /// <summary>Said in Settings while the copy is kept and this PC has no file.</summary>
    public const string WaitsNote =
        "This PC has no bank-profiles.json, so it reads bank files with the built-in profiles. The copy your phones use is still kept.";

    public const string WriteBackLabel = "Put the file back";

    public const string WroteBack = "bank-profiles.json is back, made from the copy. It's used from now on.";

    public const string AlreadyThere = "bank-profiles.json is already there, so it was left as it is.";

    public const string NoCopy = "There's no copy to make the file from.";

    /// <summary>
    /// Copies the file's text into the synced preference when it changed since the last copy, and uses the new
    /// profiles here too. Returns what happened, for the log, or null when nothing changed.
    /// </summary>
    /// <param name="use">Takes the profiles now in use. Tests pass their own, so the profiles every other test reads stay put.</param>
    /// <param name="held">The file couldn't be used at the start, so it's taken up again even if its text was copied before.</param>
    /// <param name="device">This PC's sync device, which the mark is kept under.</param>
    public static string? Copy(WaypointDatabase database, string directory, string device, Action<BankProfiles>? use = null, bool? held = null)
    {
        held ??= BankProfiles.Current.Problem is not null;
        use ??= BankProfiles.Adopt;
        var path = Path.Combine(directory, BankProfiles.FileName);
        string? text;
        try
        {
            text = File.Exists(path) ? File.ReadAllText(path) : null;
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            // Still being written. The next look picks it up.
            return null;
        }

        var copied = database.GetPreference(CopiedKey);
        var (copiedBy, copiedHash) = Mark(copied);
        if (text is null)
        {
            // Only a file this PC has itself seen can be taken away from it. A mark from a backup isn't that.
            if (string.IsNullOrEmpty(copied) || copiedBy != device)
            {
                if (held.Value)
                {
                    use(new BankProfiles());
                }

                return null;
            }

            database.DeletePreference(PreferenceKey);
            database.SetPreference(CopiedKey, "");
            use(new BankProfiles());
            return $"{BankProfiles.FileName} was taken away, so the built-in bank profiles are used and the phone goes back to its own.";
        }

        var hash = Hash(text);
        if (hash == copiedHash && !held.Value)
        {
            // Gone though the file hasn't changed: a phone deleted it, as restoring a backup there once did.
            if (database.GetPreference(PreferenceKey) is null)
            {
                database.SetPreference(PreferenceKey, text);
            }

            // The same text another PC copied, or this one before marks named a device: seen here now.
            if (copiedBy != device)
            {
                database.SetPreference(CopiedKey, $"{device}:{hash}");
            }

            return null;
        }

        BankProfiles profiles;
        try
        {
            profiles = BankProfiles.Parse(text);
        }
        catch (InvalidDataException exception)
        {
            return $"{exception.Message} The bank profiles in use stay as they were.";
        }

        database.SetPreferences((PreferenceKey, text), (CopiedKey, $"{device}:{hash}"));
        use(profiles);
        return $"{BankProfiles.FileName} changed, so the new bank profiles are used here and go to the phone at its next sync.";
    }

    /// <summary>
    /// The copy for the phones is kept and this PC has no file of its own, as after setting it up from a backup.
    /// </summary>
    public static bool Waits(WaypointDatabase database, string directory) =>
        !File.Exists(Path.Combine(directory, BankProfiles.FileName)) && !string.IsNullOrEmpty(database.GetPreference(PreferenceKey));

    /// <summary>
    /// Makes bank-profiles.json from the kept copy and uses it, never over a file that's there. Says what happened,
    /// and never what the copy holds.
    /// </summary>
    /// <param name="device">This PC's sync device, or null while sync is off: the mark is left for when it's turned on.</param>
    public static string WriteBack(WaypointDatabase database, string directory, string? device, Action<BankProfiles>? use = null)
    {
        use ??= BankProfiles.Adopt;
        var path = Path.Combine(directory, BankProfiles.FileName);
        if (File.Exists(path))
        {
            return AlreadyThere;
        }

        var text = database.GetPreference(PreferenceKey);
        if (string.IsNullOrEmpty(text))
        {
            return NoCopy;
        }

        BankProfiles profiles;
        try
        {
            profiles = BankProfiles.Parse(text);
        }
        catch (InvalidDataException)
        {
            return "The copy can't be read as bank profiles, so no file was made.";
        }

        try
        {
            // CreateNew fails rather than write over a file that appeared meanwhile.
            using var file = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None);
            file.Write(new UTF8Encoding(false).GetBytes(text));
        }
        catch (IOException) when (File.Exists(path))
        {
            return AlreadyThere;
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            return $"{BankProfiles.FileName} couldn't be made: {exception.Message}";
        }

        if (device is not null)
        {
            database.SetPreference(CopiedKey, $"{device}:{Hash(text)}");
        }

        use(profiles);
        return WroteBack;
    }

    /// <summary>A mark's device and hash. A mark from before devices were named has no device.</summary>
    private static (string? Device, string? Hash) Mark(string? copied)
    {
        if (string.IsNullOrEmpty(copied))
        {
            return (null, null);
        }

        var colon = copied.IndexOf(':', StringComparison.Ordinal);
        return colon < 0 ? (null, copied) : (copied[..colon], copied[(colon + 1)..]);
    }

    private static string Hash(string text) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(text)));
}
