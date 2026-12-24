using System.Globalization;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;

namespace Waypoint.Core.Data;

/// <summary>
/// The optional savings goal, kept as preferences. Progress counts money added to savings, cushion, and invested
/// accounts since the goal was set, so it only moves when those balances do. An account first written down after
/// the goal was set starts from what it held then.
/// </summary>
public sealed partial class WaypointDatabase
{
    private const string GoalCentsKey = "savings_goal_cents";
    private const string GoalByKey = "savings_goal_by";
    private const string GoalSetOnKey = "savings_goal_set_on";
    private const string GoalStartKey = "savings_goal_start_cents";
    private const long MaxGoalCents = 100_000_000;

    public SavingsGoal? GetSavingsGoal()
    {
        if (!long.TryParse(GetPreference(GoalCentsKey), NumberStyles.Integer, CultureInfo.InvariantCulture, out var cents) || cents <= 0
            || !DateOnly.TryParse(GetPreference(GoalSetOnKey), CultureInfo.InvariantCulture, out var setOn))
        {
            return null;
        }

        var by = DateOnly.TryParse(GetPreference(GoalByKey), CultureInfo.InvariantCulture, out var date) ? date : (DateOnly?)null;
        var start = long.TryParse(GetPreference(GoalStartKey), NumberStyles.Integer, CultureInfo.InvariantCulture, out var held) ? held : 0;
        return new SavingsGoal(cents, by, setOn, start);
    }

    /// <summary>
    /// Sets the goal, or changes the amount or date of the one there is. Changing it keeps the day it started, so
    /// money already saved toward it still counts. The date is optional.
    /// </summary>
    public OpReply SetSavingsGoal(long? cents, DateTime? by, DateOnly today)
    {
        if (cents is not > 0 || cents > MaxGoalCents)
        {
            return new OpReply("How much do you want to save?", true);
        }

        var date = by is { } given ? DateOnly.FromDateTime(given) : (DateOnly?)null;
        if (date is { } end && end <= today)
        {
            return new OpReply("What date do you want to reach it by? It needs to be after today.", true);
        }

        var existing = GetSavingsGoal();
        var setOn = existing?.SetOn ?? today;
        var start = existing?.StartCents ?? SavingsPlan.SavedBalance(GetCurrentAccounts(today));
        SetPreferences(
            (GoalCentsKey, cents.Value.ToString(CultureInfo.InvariantCulture)),
            (GoalByKey, date?.ToString("O", CultureInfo.InvariantCulture) ?? ""),
            (GoalSetOnKey, setOn.ToString("O", CultureInfo.InvariantCulture)),
            (GoalStartKey, start.ToString(CultureInfo.InvariantCulture)));
        return new OpReply(DescribeSavingsGoal(today));
    }

    /// <summary>
    /// A savings, cushion or invested account written down for the first time while a goal is running, from Set a
    /// balance or bank sync. What it already holds wasn't saved toward the goal, so the goal's start rises by it and
    /// only money added afterwards counts. Without this an $800 cushion typed in after a $500 goal met the goal at once.
    /// </summary>
    private static void StartGoalAfter(SqliteConnection connection, BudgetAccount added)
    {
        if (!SavingsPlan.IsSavings(added)
            || !long.TryParse(ReadPreference(connection, GoalCentsKey), NumberStyles.Integer, CultureInfo.InvariantCulture, out var goal) || goal <= 0)
        {
            return;
        }

        var start = long.TryParse(ReadPreference(connection, GoalStartKey), NumberStyles.Integer, CultureInfo.InvariantCulture, out var held) ? held : 0;
        WritePreference(connection, GoalStartKey, (start + added.BalanceCents).ToString(CultureInfo.InvariantCulture));
    }

    /// <summary>
    /// Moves a running goal's start by an amount, when an account that counts toward it is removed or put back, and
    /// returns what it moved by: zero with no goal. Removing an account takes what it holds off the start, so what's
    /// been saved toward the goal reads the same afterwards.
    /// </summary>
    private static long MoveGoalStart(SqliteConnection connection, long cents)
    {
        if (cents == 0
            || !long.TryParse(ReadPreference(connection, GoalCentsKey), NumberStyles.Integer, CultureInfo.InvariantCulture, out var goal) || goal <= 0)
        {
            return 0;
        }

        var start = long.TryParse(ReadPreference(connection, GoalStartKey), NumberStyles.Integer, CultureInfo.InvariantCulture, out var held) ? held : 0;
        WritePreference(connection, GoalStartKey, (start + cents).ToString(CultureInfo.InvariantCulture));
        return cents;
    }

    public OpReply ClearSavingsGoal()
    {
        if (GetSavingsGoal() is null)
        {
            return new OpReply("There's no savings goal to remove.", true);
        }

        SetPreferences((GoalCentsKey, ""), (GoalByKey, ""), (GoalSetOnKey, ""), (GoalStartKey, ""));
        return new OpReply("Removed your savings goal");
    }

    public SavingsGoalStatus? GetSavingsGoalStatus(DateOnly today) =>
        GetSavingsGoal() is { } goal
            ? SavingsPlan.Status(goal, GetCurrentAccounts(today), today, GetForecastSchedule(today), GetPayDeposits())
            : null;

    public string DescribeSavingsGoal(DateOnly today) =>
        GetSavingsGoalStatus(today) is { } status
            ? SavingsPlan.Describe(status, today)
            : "There's no savings goal yet. Tell me one, such as \"I want to save $500 by March\".";
}
