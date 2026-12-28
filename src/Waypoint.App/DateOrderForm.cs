using System;
using System.Windows;
using Waypoint.Core.Budget;

namespace Waypoint.App;

/// <summary>Asks whether a bank file's dates put the day or the month first, when nothing settles it.</summary>
internal static class DateOrderForm
{
    private const string First = "first";

    /// <summary>The order picked, or null when the file is left out.</summary>
    public static DateOrder? Ask(Window owner, DateOrderUnclear file, DateOnly today)
    {
        var form = Make(owner, file, today);
        return form.ShowDialog() == true ? Picked(form) : null;
    }

    internal static BudgetFormWindow Make(Window? owner, DateOrderUnclear file, DateOnly today)
    {
        var form = new BudgetFormWindow(owner!, DateOrderUnclear.Question, "Import", today);
        form.AddNote(file.Describe());
        form.AddChoice(First, "Comes first", [
            new FormChoice(file.Label(DateOrder.DayFirst), DateOrder.DayFirst),
            new FormChoice(file.Label(DateOrder.MonthFirst), DateOrder.MonthFirst),
        ]);
        return form;
    }

    internal static DateOrder? Picked(BudgetFormWindow form) => form.Choice(First) as DateOrder?;
}
