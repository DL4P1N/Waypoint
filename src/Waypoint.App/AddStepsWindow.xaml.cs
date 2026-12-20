using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using Waypoint.Core.Capture;

namespace Waypoint.App;

/// <summary>
/// Break down without AI: a few lines to type the steps in, with + for another. They're handed to the page, which saves
/// them the way breaking something down does.
/// </summary>
public partial class AddStepsWindow : Window
{
    private const int FirstLines = 3;

    /// <summary>Said once every line there can be is shown.</summary>
    internal static readonly string NoMore = $"{ReminderPlan.MaxSteps} steps is the most at a time. Add these, then choose Break down again for more.";

    private readonly Func<IReadOnlyList<string>, Task<string?>> _save;

    /// <param name="save">Saves the steps. What it gives back is a problem to show, with the form kept open, or null when they're saved.</param>
    public AddStepsWindow(Window owner, string title, Func<IReadOnlyList<string>, Task<string?>> save)
    {
        InitializeComponent();
        WindowStyling.Apply(this);
        Owner = owner;
        _save = save;
        ItemTitle.Text = title;
        for (var line = 0; line < FirstLines; line++)
        {
            AddLine();
        }

        Loaded += (_, _) => Boxes.First().Focus();
    }

    private IEnumerable<TextBox> Boxes => Lines.Children.OfType<TextBox>();

    /// <summary>What's typed, in order, without the empty lines.</summary>
    public IReadOnlyList<string> Steps => Boxes.Select(box => box.Text.Trim()).Where(text => text.Length > 0).ToList();

    private TextBox AddLine()
    {
        var number = Lines.Children.Count + 1;
        var box = new TextBox { Margin = new Thickness(0, 8, 0, 0), Tag = number == 1 ? "The first small thing to do" : $"Step {number}" };
        box.SetResourceReference(StyleProperty, "FieldBox");
        AutomationProperties.SetName(box, $"Step {number}");
        box.TextChanged += (_, _) =>
        {
            if (box.Text.Trim().Length > 0)
            {
                Problem.Visibility = Visibility.Collapsed;
            }
        };
        Lines.Children.Add(box);
        return box;
    }

    private void OnMoreClicked(object sender, RoutedEventArgs e)
    {
        var box = AddLine();
        Motion.FadeIn(box);

        // Focused before the button goes, so the keyboard is never left nowhere.
        box.Focus();
        if (Lines.Children.Count >= ReminderPlan.MaxSteps)
        {
            MoreButton.IsEnabled = false;
            Say(NoMore);
        }
    }

    private void OnSaveClicked(object sender, RoutedEventArgs e)
    {
        var steps = Steps;
        if (steps.Count == 0)
        {
            Say("Type at least one step first.");
            Boxes.First().Focus();
            return;
        }

        FormSaving.Then(this, Save, _save(steps), problem =>
        {
            if (problem is null)
            {
                DialogResult = true;
                return;
            }

            Say(problem);
        });
    }

    private void Say(string problem)
    {
        Problem.Text = problem;
        Problem.Visibility = Visibility.Visible;
        LiveRegion.Announce(Problem);
    }
}
