using Waypoint.Core.Data;
using Waypoint.Core.Email;

namespace Waypoint.Core.Discord;

/// <summary>
/// Discord can be set up in settings.json or on the Settings page. What's saved on the page sits on top of the file,
/// the same way bedtime choices do, so settings.json keeps working and is never rewritten. The token entered on the
/// page is kept encrypted beside the database, never in preferences. One an older settings.json has is taken in there
/// once (<see cref="TakeInFileToken"/>), so the file doesn't need it anymore.
/// </summary>
public static class DiscordSetup
{
    public const string OwnerKey = "discord_owner_id";
    public const string CaptureKey = "discord_capture_channel";
    public const string AlertsKey = "discord_alerts_channel";
    public const string BudgetKey = "discord_budget_channel";
    public const string NotesForumKey = "discord_notes_forum";
    public const string ListsForumKey = "discord_lists_forum";
    public const string TokenFile = "discord.token";

    /// <summary>Set once the user has been told the token in settings.json can go.</summary>
    public const string FileTokenToldKey = "discord_file_token_told";

    public const string FileTokenTakenIn =
        "The Discord bot token in settings.json is now saved encrypted, as one typed in Settings is. You can delete the botToken line from settings.json: Waypoint doesn't need it anymore. To change the token later, use Settings, Discord.";

    public const string FileTokenUnused =
        "settings.json has a Discord bot token in plain text. Waypoint uses the one saved in Settings, Discord, so you can delete the botToken line from settings.json.";

    /// <summary>
    /// Saves settings.json's token encrypted when none is saved yet. A saved one is never replaced, and the file is never
    /// changed. Returns what to tell the user, or null when the file has no token or it couldn't be saved, since then the
    /// file's copy is still the one in use. The token itself is never in the text or an error.
    /// </summary>
    public static string? TakeInFileToken(DiscordSettings? file, ITokenStore store, Action<Exception> logError)
    {
        // Words with spaces are an example left in the file, not a token.
        if (Clean(file?.BotToken) is not { } token || token.Any(char.IsWhiteSpace))
        {
            return null;
        }

        if (Clean(store.Load()) is { } saved)
        {
            return saved == token ? FileTokenTakenIn : FileTokenUnused;
        }

        try
        {
            store.Save(token);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException or System.Security.Cryptography.CryptographicException)
        {
            logError(exception);
            return null;
        }

        // Only once it reads back is it safe to say the line can go.
        return Clean(store.Load()) == token ? FileTokenTakenIn : null;
    }

    /// <summary>Null when there's no token or owner, since nothing would work without both.</summary>
    public static DiscordSettings? Combine(DiscordSettings? file, string? savedToken, WaypointDatabase database)
    {
        var token = Clean(savedToken) ?? Clean(file?.BotToken);
        var owner = Saved(database, OwnerKey) ?? Clean(file?.OwnerUserId);
        if (token is null || owner is null)
        {
            return null;
        }

        return new DiscordSettings(
            token,
            owner,
            Saved(database, CaptureKey) ?? Clean(file?.CaptureChannelId),
            Saved(database, AlertsKey) ?? Clean(file?.AlertsChannelId),
            Saved(database, BudgetKey) ?? Clean(file?.BudgetChannelId),
            Clean(file?.ToDoChannelId),
            Clean(file?.ListsChannelId),
            Clean(file?.NotesChannelId),
            Clean(file?.HistoryChannelId),
            Saved(database, NotesForumKey) ?? Clean(file?.NotesForumChannelId),
            Saved(database, ListsForumKey) ?? Clean(file?.ListsForumChannelId));
    }

    /// <summary>Saves the page's IDs. Each must be a Discord ID, which is all digits. A blank one falls back to settings.json.</summary>
    public static string? SaveIds(WaypointDatabase database, string? owner, string? capture, string? alerts, string? budget, string? notesForum = null, string? listsForum = null)
    {
        var values = new[]
        {
            (OwnerKey, owner, "Your user ID"),
            (CaptureKey, capture, "The capture channel ID"),
            (AlertsKey, alerts, "The alerts channel ID"),
            (BudgetKey, budget, "The budget channel ID"),
            (NotesForumKey, notesForum, "The notes forum ID"),
            (ListsForumKey, listsForum, "The lists forum ID"),
        };
        foreach (var (_, value, label) in values)
        {
            if (Clean(value) is { } id && !IsId(id))
            {
                return $"{label} should be only digits. Turn on Developer Mode in Discord, then right-click and choose Copy ID.";
            }
        }

        foreach (var (key, value, _) in values)
        {
            database.SetPreference(key, Clean(value) ?? "");
        }

        return null;
    }

    public static bool IsId(string text) => text.Length is >= 15 and <= 22 && text.All(char.IsAsciiDigit);

    private static string? Saved(WaypointDatabase database, string key) => Clean(database.GetPreference(key));

    private static string? Clean(string? text) => string.IsNullOrWhiteSpace(text) ? null : text.Trim();
}
