namespace Waypoint.Core.Budget;

/// <summary>Words for taking back a repayment recorded on a purchase. The phone's BudgetOps says the same.</summary>
public static class RepaymentWords
{
    /// <summary>The purchase menu's entry, shown once anything is repaid on it.</summary>
    public const string TakeBack = "Take back repayment";

    /// <summary>
    /// Said when the only money repaid on a purchase came from the payment app, which is taken back where it was answered.
    /// </summary>
    public const string NothingRecorded = "That was paid back with payment app money. To take it back, use Change under Answered lately on Overview.";
}
