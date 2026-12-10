using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using Waypoint.App;

namespace Waypoint.App.Tests;

public sealed class RenameWindowTests
{
    [Fact]
    public void Rename_has_a_heading_like_the_other_forms() => Ui.Run(ui =>
    {
        var owner = Window.GetWindow(ui.Host(new Grid()));

        var rename = new RenameWindow(owner, "Email advisor");
        var heading = (TextBlock)rename.FindName("Heading");
        Assert.Equal("Rename", heading.Text);
        Assert.Equal("Rename", rename.Title);
        Assert.Equal(16, heading.FontSize);
        Assert.Equal(FontWeights.Light, heading.FontWeight);

        var add = new RenameWindow(owner, "", "Add", "Filter name, such as Work", "New filter");
        Assert.Equal("New filter", ((TextBlock)add.FindName("Heading")).Text);
        Assert.Equal("New filter", add.Title);
    });

    [Fact]
    public void An_empty_name_says_what_is_missing_and_keeps_the_form_open() => Ui.Run(ui =>
    {
        var owner = Window.GetWindow(ui.Host(new Grid()));
        string? said = null;
        var shown = false;
        bool? stillOpen = null;
        ui.RenameOpened = form =>
        {
            form.NameBox.Text = "   ";
            form.DoneButton.RaiseEvent(new RoutedEventArgs(System.Windows.Controls.Primitives.ButtonBase.ClickEvent));
            var problem = (TextBlock)form.FindName("Problem");
            said = problem.Text;
            shown = problem.Visibility == Visibility.Visible;
            stillOpen = form.IsVisible;
            form.NameBox.Text = "Groceries";
            Assert.Equal(Visibility.Collapsed, problem.Visibility);
        };

        Assert.NotEqual(true, new RenameWindow(owner, "Email advisor").ShowDialog());

        Assert.Equal("Type a name first.", said);
        Assert.True(shown);
        Assert.True(stillOpen);
        Assert.Equal(AutomationLiveSetting.Polite, AutomationProperties.GetLiveSetting(new RenameWindow(owner, "x").FindName("Problem") as TextBlock));
    });

}
