using System;
using System.Collections.Generic;
using System.Linq;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Threading;
using Waypoint.Core.Background;
using Waypoint.Core.Schedule;

namespace Waypoint.App;

/// <summary>
/// What a late-night card's buttons do. <paramref name="Done"/> checks off a wind-down step and gives the card as it is
/// after that, or null once the night is over. <paramref name="SaveAndStop"/> ends the night's check-ins and opens Save
/// my spot. <paramref name="StopChoices"/> are the times Stop at offers now. <paramref name="IsCurrent"/> is false once
/// the night is over, when nothing on the card would work any more. <paramref name="Later"/> puts the next check-in
/// 30 minutes from now.
/// </summary>
public sealed record LateNightActions(
    Func<string, LateNightPrompt?> Done,
    Action SaveAndStop,
    Func<IReadOnlyList<DateTime>> StopChoices,
    Action<DateTime> StopAt,
    Action NotTonight,
    Func<bool> IsCurrent,
    Action? Later = null);

/// <summary>
/// The corner card for a late-night check-in. Like a reminder card it doesn't take focus from what's running. It's
/// only a check-in: closing it decides nothing, and the next comes as usual. In 30 minutes puts the next one 30
/// minutes after the press. It goes by itself once the night is over.
/// </summary>
public partial class LateNightWindow : Window, ICornerCard
{
    public const string Later = "In 30 minutes";
    public const string GotIt = "Got it";
    public const string Back = "Back";

    private readonly LateNightActions _actions;
    private readonly DispatcherTimer _watch = new() { Interval = TimeSpan.FromMinutes(1) };
    private LateNightPrompt _prompt;

    public LateNightWindow(LateNightPrompt prompt, LateNightActions actions)
    {
        _prompt = prompt;
        _actions = actions;
        InitializeComponent();
        WindowStyling.Apply(this);
        Show(prompt);
        CornerCards.Track(this);
        Kind.ToolTip = CornerCards.KeyHint;
        AutomationProperties.SetHelpText(this, CornerCards.KeyHint);
        Loaded += (_, _) => LiveRegion.Announce(Headline);

        // The card stands on the corner, so when its buttons change it grows upward rather than off the screen, and a card above it makes room.
        SizeChanged += (_, e) =>
        {
            if (IsLoaded && e.HeightChanged && e.PreviousSize.Height > 0)
            {
                CornerCards.Resized(this, e.NewSize.Height - e.PreviousSize.Height);
            }
        };
        KeyDown += (_, e) =>
        {
            if (e.Key == Key.Escape && !e.Handled)
            {
                e.Handled = true;
                Dismiss();
            }
        };
        _watch.Tick += (_, _) => CloseIfOver();
        _watch.Start();
        Closed += (_, _) => _watch.Stop();
    }

    /// <summary>Keeps This didn't help for the check-in and returns its ID.</summary>
    public Func<long>? FeedbackKept
    {
        init => FeedbackLine.Kept = value;
    }

    public Action<long, string>? FeedbackNoted
    {
        init => FeedbackLine.Noted = value;
    }

    /// <summary>The card's main button: the first one on its row.</summary>
    public Button? MainButton => Buttons.Children.OfType<Button>().FirstOrDefault();

    public void TakeFocus()
    {
        Activate();
        MainButton?.Focus();
    }

    /// <summary>Esc: closes the card and decides nothing.</summary>
    public void Dismiss() => Close();

    /// <summary>Closes a card left up past its night.</summary>
    internal void CloseIfOver()
    {
        if (!_actions.IsCurrent())
        {
            Close();
        }
    }

    private void Show(LateNightPrompt prompt)
    {
        _prompt = prompt;
        Headline.Text = prompt.Headline;
        Lines.Text = prompt.Text;
        AutomationProperties.SetName(this, prompt.Text.Length > 0 ? $"{prompt.Headline}. {prompt.Text}" : prompt.Headline);

        var buttons = prompt.Unmarked.Select(step => (WaypointWorker.DoneLabel(step), (Action)(() => MarkDone(step)))).ToList();
        if (prompt.StopTime)
        {
            buttons.Add((GotIt, Close));
        }

        buttons.Add((LateCheckIns.SaveAndStop, SaveAndStop));
        if (!prompt.StopTime)
        {
            buttons.Add((LateCheckIns.StopAtLabel, ShowStopChoices));
            buttons.Add((Later, () => CloseThen(_actions.Later ?? (() => { }))));
            buttons.Add((LateCheckIns.NotTonight, () => CloseThen(_actions.NotTonight)));
        }

        SetButtons(buttons);
    }

    private void ShowStopChoices() => SetButtons(
    [
        .. _actions.StopChoices().Select(at => (LateCheckIns.Clock(at), (Action)(() => CloseThen(() => _actions.StopAt(at))))),
        (Back, () => Show(_prompt)),
    ]);

    private void MarkDone(string step)
    {
        if (_actions.Done(step) is { } next)
        {
            Show(next with { StopTime = _prompt.StopTime, Headline = _prompt.StopTime ? _prompt.Headline : next.Headline });
        }
        else
        {
            Close();
        }
    }

    /// <summary>The form opens over the card, so the card waits for it, and can't close under it when morning comes.</summary>
    private void SaveAndStop()
    {
        _watch.Stop();
        _actions.SaveAndStop();
        Close();
    }

    private void CloseThen(Action action)
    {
        Close();
        action();
    }

    private void SetButtons(IReadOnlyList<(string Label, Action Press)> buttons)
    {
        // Someone on the keyboard stays on the card when its buttons are swapped.
        var hadFocus = Buttons.IsKeyboardFocusWithin;
        Buttons.Children.Clear();
        foreach (var (label, press) in buttons)
        {
            var button = new Button { Content = label, Padding = new Thickness(12, 7, 12, 7), Margin = new Thickness(0, 4, 8, 0), IsDefault = Buttons.Children.Count == 0 };
            button.Click += (_, _) => press();
            Buttons.Children.Add(button);
        }

        if (hadFocus)
        {
            MainButton?.Focus();
        }
    }
}
