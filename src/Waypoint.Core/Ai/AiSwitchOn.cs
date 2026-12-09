using Waypoint.Core.Data;

namespace Waypoint.Core.Ai;

/// <summary>
/// AI is off on a new install. An install from before AI was optional was already sorting with the Claude plan, so on
/// its first start after the update it's switched to the Claude plan provider, once, with the features it was already
/// using ticked, and nothing changes for it. A copy given to someone else starts empty, so it starts with AI off.
/// </summary>
public static class AiSwitchOn
{
    /// <summary>
    /// Looks once. Returns true if it switched AI on. Whatever it finds, it notes that it looked, so a new install
    /// that later sorts captures without AI is never switched on by a later start.
    /// </summary>
    public static bool RunOnce(WaypointDatabase database)
    {
        if (database.GetPreference(AiSettingsStore.SwitchOnCheckedKey) is not null)
        {
            return false;
        }

        if (database.GetPreference(AiSettingsStore.EnabledKey) is not null || !database.HasSortedCaptures())
        {
            database.SetPreference(AiSettingsStore.SwitchOnCheckedKey, "true");
            return false;
        }

        var values = new List<(string Key, string Value)>
        {
            (AiSettingsStore.EnabledKey, "true"),
            (AiSettingsStore.ProviderKey, AiSettingsStore.ProviderName(AiProviderKind.ClaudeCli)),

            // The sorter has always been sent the budget numbers, so they still are.
            (AiSettingsStore.ShareBudgetKey, "true"),
            (AiSettingsStore.SwitchOnCheckedKey, "true"),
        };
        values.AddRange(Enum.GetValues<AiFeature>().Select(feature => (AiSettingsStore.FeatureKey(feature), UsedBefore(feature) ? "true" : "false")));
        AiSettingsStore.Write(database, values);
        return true;
    }

    /// <summary>What AI was already doing before it was optional. Assignment nudges ran after every calendar sync.</summary>
    private static bool UsedBefore(AiFeature feature) => feature is not (AiFeature.MorningPlan or AiFeature.WeeklyReview);
}
