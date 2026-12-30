using System;
using System.Windows;
using Waypoint.Core.Budget;

namespace Waypoint.App;

/// <summary>Asks whether a card file's amounts are purchases or refunds, about one of its rows, when nothing settles it.</summary>
internal static class MinusForm
{
    private const string Kind = "kind";

    /// <summary>What the file's minus amounts are, or null when the file is left out.</summary>
    public static MinusIs? Ask(Window owner, MinusUnclear file, DateOnly today)
    {
        var form = Make(owner, file, today);
        return form.ShowDialog() == true ? Picked(form, file) : null;
    }

    internal static BudgetFormWindow Make(Window? owner, MinusUnclear file, DateOnly today)
    {
        var form = new BudgetFormWindow(owner!, MinusUnclear.Question, "Import", today);
        form.AddNote(file.Describe());
        form.AddChoice(Kind, MinusUnclear.Asked, [
            new FormChoice(MinusUnclear.Purchase, true),
            new FormChoice(MinusUnclear.Refund, false),
        ]);
        return form;
    }

    internal static MinusIs? Picked(BudgetFormWindow form, MinusUnclear file) => form.Choice(Kind) is bool purchase ? file.When(purchase) : null;
}
