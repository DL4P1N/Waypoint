using Waypoint.Core.Capture;

namespace Waypoint.Core.Theme;

public enum ItemMark
{
    Urgent,
    Soon,
    School,
    Money,
    Personal,
    Overdue,
}

/// <summary>
/// Picks the mark beside a row. Only three things are marked, each with a 3 px bar and a SemiBold title (docs/design/look.md):
/// work due today and anything open past its date get a red bar, and an exam in the next few days a white one.
/// Every other row is plain. The category is still worked out, for the week's blocks and Budget's bars.
/// </summary>
public static class ItemMarks
{
    private const int ExamSoonDays = 3;

    public static ItemMark For(StoredItem item, DateOnly today)
    {
        if (item.Done)
        {
            return ItemMark.Personal;
        }

        if ((item.LastDay ?? item.DueDate) is { } due && due < today && ItemGroups.IsToDo(item))
        {
            return ItemMark.Overdue;
        }

        if (item.DueDate == today && item.Recurs is null && item.Kind is ItemKind.Deadline or ItemKind.Exam or ItemKind.Task)
        {
            return ItemMark.Urgent;
        }

        if (item.Kind == ItemKind.Exam && item.DueDate is { } date && date > today && date.DayNumber - today.DayNumber <= ExamSoonDays)
        {
            return ItemMark.Soon;
        }

        return item.Kind switch
        {
            ItemKind.Deadline or ItemKind.Exam => ItemMark.School,
            ItemKind.Shopping or ItemKind.Expense => ItemMark.Money,
            _ => ItemMark.Personal,
        };
    }

    /// <summary>Whether a row shows its mark: a bar beside it and a SemiBold title. Every other row is plain.</summary>
    public static bool StandsOut(ItemMark mark) => mark is ItemMark.Urgent or ItemMark.Overdue or ItemMark.Soon;

    /// <summary>What a mark means, for the tip on hover. Plain rows have no mark to explain.</summary>
    public static string? Describe(ItemMark mark) => mark switch
    {
        ItemMark.Urgent => "Due today",
        ItemMark.Overdue => "Past its date",
        ItemMark.Soon => "Exam in the next 3 days",
        ItemMark.School => "Schoolwork",
        ItemMark.Money => "Shopping or money",
        _ => null,
    };
}
