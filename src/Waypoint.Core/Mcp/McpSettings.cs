using System.Globalization;
using Waypoint.Core.Ai;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Mcp;

/// <summary>
/// The three switches for AI apps, kept with the other AI settings in this PC's preferences (see
/// <see cref="AiSettingsStore"/>). All start off: nothing can reach Waypoint until "Let AI apps use Waypoint" is on,
/// nothing can change until "Let them make changes" is on, and no budget numbers (safe to spend, spending, bills or
/// account balances) go to an AI app until "Share budget numbers" is on.
/// </summary>
public sealed record McpSettings(bool Enabled, bool Changes, bool Budget)
{
    public const string EnabledKey = AiSettingsStore.McpEnabledKey;
    public const string ChangesKey = AiSettingsStore.McpWritesKey;
    public const string BudgetKey = AiSettingsStore.McpBalancesKey;

    /// <summary>When an AI app last used Waypoint and which one, as "time|name".</summary>
    public const string LastUsedKey = "ai.mcp.last_used";

    public static McpSettings Read(IPreferences preferences)
    {
        var settings = AiSettingsStore.Load(preferences);
        return new(settings.McpEnabled, settings.McpWrites, settings.McpBalances);
    }

    public static void Set(IPreferences preferences, string key, bool on) => preferences.SetPreference(key, on ? "true" : "false");

    public static void NoteUse(IPreferences preferences, string? client, DateTime now) =>
        preferences.SetPreference(LastUsedKey, $"{now.ToString("O", CultureInfo.InvariantCulture)}|{Clean(client)}");

    /// <summary>"Last used by Claude Desktop, 3 minutes ago.", or null when no AI app has used it yet.</summary>
    public static string? DescribeLastUse(string? saved, DateTime now)
    {
        if (saved?.Split('|', 2) is not [var at, var client]
            || !DateTime.TryParse(at, CultureInfo.InvariantCulture, DateTimeStyles.RoundtripKind, out var when))
        {
            return null;
        }

        var ago = now - when;
        var span = ago < TimeSpan.FromMinutes(1) ? "just now"
            : ago < TimeSpan.FromHours(1) ? Count((int)ago.TotalMinutes, "minute")
            : ago < TimeSpan.FromDays(1) ? Count((int)ago.TotalHours, "hour")
            : Count((int)ago.TotalDays, "day");
        return $"Last used by {(client.Length == 0 ? "an AI app" : client)}, {span}.";

        static string Count(int n, string unit) => $"{n} {unit}{(n == 1 ? "" : "s")} ago";
    }

    /// <summary>The name people know an AI app by, from the name it gives itself, or that name kept short and on one line.</summary>
    public static string? Friendly(string? client) => Clean(client) switch
    {
        "" => null,
        "claude-ai" => "Claude Desktop",
        "claude-code" => "Claude Code",
        var name => name,
    };

    /// <summary>An AI app's name as it gave it, kept short and on one line.</summary>
    public static string Clean(string? client)
    {
        var text = new string((client ?? "").Where(c => !char.IsControl(c) && c != '|').ToArray()).Trim();
        return text.Length > 60 ? text[..60] : text;
    }
}
