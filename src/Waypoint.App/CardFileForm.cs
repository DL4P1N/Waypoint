using System;
using System.Globalization;
using System.Linq;
using System.Windows;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;

namespace Waypoint.App;

/// <summary>Asks which card a card file is for, when what's already kept can't settle it.</summary>
internal static class CardFileForm
{
    private const string Card = "card";

    /// <summary>The card picked, or null when the file is left out.</summary>
    public static string? Ask(Window owner, CardFileUnclear file, DateOnly today)
    {
        var form = Make(owner, file, today);
        return form.ShowDialog() == true ? Picked(form) : null;
    }

    internal static BudgetFormWindow Make(Window? owner, CardFileUnclear file, DateOnly today)
    {
        var form = new BudgetFormWindow(owner!, "Which card is this file for?", "Import", today);
        form.AddNote(Describe(file));
        var cards = file.Cards.Select(card => new FormChoice(card, card)).ToList();
        if (!file.Cards.Contains(file.ProfileCard))
        {
            cards.Add(new FormChoice($"Another card, kept as {file.ProfileCard}", file.ProfileCard));
        }

        form.AddChoice(Card, "Card", cards);
        return form;
    }

    internal static string? Picked(BudgetFormWindow form) => form.Choice(Card) as string;

    /// <summary>What's in the file, so it can be told apart from others picked with it.</summary>
    internal static string Describe(CardFileUnclear file)
    {
        if (file.Purchases.Count == 0)
        {
            return "It has no purchases, only payments.";
        }

        var days = file.Purchases.Select(row => row.Date).ToList();
        var last = file.Purchases.OrderByDescending(row => row.Date).First();
        var count = file.Purchases.Count == 1 ? "1 purchase" : $"{file.Purchases.Count} purchases";
        var span = days.Min() == days.Max() ? $"on {Day(days.Min())}" : $"from {Day(days.Min())} to {Day(days.Max())}";
        return $"{count} {span}. The last is {MerchantName.Clean(last.Description)}, {Briefing.Money(last.AmountCents)}.";
    }

    private static string Day(DateOnly day) => day.ToString("MMM d", CultureInfo.InvariantCulture);
}
