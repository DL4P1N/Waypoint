using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;

namespace Waypoint.App;

/// <summary>
/// The cards up in the bottom-right corner, reminder cards and the record offer alike. Each new one takes the lowest
/// space free, counted from the real tops of the cards already up, so none ever covers another.
/// </summary>
public static class CornerCards
{
    public const double ScreenMargin = 16;
    public const double CardGap = 8;

    /// <summary>Whether a reminder card plays a sound as it comes up. On unless turned off in Settings.</summary>
    public const string SoundPreference = "reminder_card_sound";

    private static readonly List<Window> Placed = [];

    public static bool SoundOn(string? preference) => preference != "no";

    /// <summary>Raised when a card goes up in the corner or closes.</summary>
    public static event Action? Changed;

    /// <summary>The card put up last that's still open, or null.</summary>
    public static Window? Newest => Placed.LastOrDefault();

    public static int Count => Placed.Count;

    /// <summary>The shortcut that brings the newest card forward, as it's written on the cards.</summary>
    public const string KeyName = "Ctrl+Alt+R";

    /// <summary>What a card's header says when pointed at, so the keyboard way in can be found.</summary>
    public const string KeyHint = $"{KeyName} brings the newest card forward from anywhere. Esc answers it with the gentlest choice.";

    /// <summary>Brings the newest card forward with its main button focused, so Enter or Tab and Space answer it.</summary>
    public static void FocusNewest()
    {
        if (Newest is ICornerCard card)
        {
            card.TakeFocus();
        }
    }

    /// <summary>Places the card once it's laid out, and lets its space go when it closes.</summary>
    public static void Track(Window card)
    {
        card.Loaded += (_, _) => Place(card);
        card.Closed += (_, _) =>
        {
            if (Placed.Remove(card))
            {
                Changed?.Invoke();
            }
        };
    }

    /// <summary>Puts the cards already up back in the corner, in the order they came, after their size changed.</summary>
    public static void PlaceAgain()
    {
        var up = Placed.ToList();
        Placed.Clear();
        foreach (var card in up)
        {
            card.UpdateLayout();
            Put(card);
        }
    }

    /// <summary>
    /// A card whose height changed by <paramref name="growth"/> keeps its foot where it stands, and a card it now
    /// reaches moves to the nearest free space, so none is covered.
    /// </summary>
    public static void Resized(Window card, double growth)
    {
        card.Top -= growth;
        if (!Placed.Contains(card))
        {
            return;
        }

        var area = SystemParameters.WorkArea;
        foreach (var other in Placed.Where(other => other != card).ToList())
        {
            if (other.Top + other.ActualHeight + CardGap > card.Top && other.Top < card.Top + card.ActualHeight + CardGap)
            {
                other.Top = TopFor(other.ActualHeight, area.Top + ScreenMargin, area.Bottom - ScreenMargin,
                    Placed.Where(open => open != other).Select(open => (open.Top, open.Top + open.ActualHeight)));
            }
        }
    }

    private static void Place(Window card)
    {
        Put(card);
        Changed?.Invoke();
    }

    private static void Put(Window card)
    {
        var area = SystemParameters.WorkArea;
        card.Left = area.Right - card.ActualWidth - ScreenMargin;
        card.Top = TopFor(card.ActualHeight, area.Top + ScreenMargin, area.Bottom - ScreenMargin, Placed.Select(open => (open.Top, open.Top + open.ActualHeight)));
        Placed.Add(card);
    }

    /// <summary>
    /// Where a card this tall goes: the lowest space between <paramref name="lowest"/> and <paramref name="highest"/>
    /// that no card in <paramref name="taken"/> covers, with a gap between cards. A space left by a closed card is
    /// used again when the new one fits in it. With no room left at all, it goes back to the corner.
    /// </summary>
    public static double TopFor(double height, double highest, double lowest, IEnumerable<(double Top, double Bottom)> taken, double gap = CardGap)
    {
        var bottom = lowest;
        foreach (var card in taken.OrderByDescending(card => card.Bottom))
        {
            // Every card from here on ends higher than this one, so if this one is clear above, so are they.
            if (card.Bottom + gap <= bottom - height)
            {
                break;
            }

            bottom = Math.Min(bottom, card.Top - gap);
        }

        return bottom - height >= highest ? bottom - height : lowest - height;
    }
}

/// <summary>A card in the corner that can be brought forward from the keyboard.</summary>
public interface ICornerCard
{
    /// <summary>Activates the card and focuses its main button.</summary>
    void TakeFocus();

    /// <summary>What Esc does: the gentlest choice the card has.</summary>
    void Dismiss();
}
