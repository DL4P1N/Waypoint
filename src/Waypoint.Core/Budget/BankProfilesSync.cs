using System.Security.Cryptography;
using System.Text;
using Waypoint.Core.Data;

namespace Waypoint.Core.Budget;

/// <summary>
/// Sends bank-profiles.json to the phone (docs/design/sync-design.md 1.9). The file on this PC is the source: its text is
/// copied into the synced preference bank_profiles whenever it changes, and the phone only reads it. Nothing that
/// comes back through sync is ever written to the file.
/// </summary>
/// <remarks>
/// Only a change to the file here is copied: the hash of the text last copied is kept in bank_profiles_copied, which
/// never syncs. So a value that arrived from another device isn't sent back over and over, and the file's own text,
/// comments and all, is what travels. A file that can't be read as profiles isn't copied, and the profiles in use stay
/// as they were. A file that's taken away takes the preference away too, and the phone goes back to its own wording.
/// </remarks>
public static class BankProfilesSync
{
    public const string PreferenceKey = "bank_profiles";

    /// <summary>The hash of the text last copied, or empty after a file was taken away. Stays on this PC.</summary>
    public const string CopiedKey = "bank_profiles_copied";

    /// <summary>
    /// Copies the file's text into the synced preference when it changed since the last copy, and uses the new
    /// profiles here too. Returns what happened, for the log, or null when nothing changed.
    /// </summary>
    /// <param name="use">Takes the profiles now in use. Tests pass their own, so the profiles every other test reads stay put.</param>
    /// <param name="held">The file couldn't be used at the start, so it's taken up again even if its text was copied before.</param>
    public static string? Copy(WaypointDatabase database, string directory, Action<BankProfiles>? use = null, bool? held = null)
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
        if (text is null)
        {
            if (string.IsNullOrEmpty(copied))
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
        if (hash == copied && !held.Value)
        {
            // Gone though the file hasn't changed: a phone deleted it, as restoring a backup there once did.
            if (database.GetPreference(PreferenceKey) is null)
            {
                database.SetPreference(PreferenceKey, text);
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

        database.SetPreferences((PreferenceKey, text), (CopiedKey, hash));
        use(profiles);
        return $"{BankProfiles.FileName} changed, so the new bank profiles are used here and go to the phone at its next sync.";
    }

    private static string Hash(string text) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(text)));
}
