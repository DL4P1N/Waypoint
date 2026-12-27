using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;

namespace Waypoint.App.Tests;

/// <summary>What was typed into an Ask box is kept when it can't be saved.</summary>
public sealed class CaptureSaveTests
{
    [Fact]
    public void Saving_doesnt_hold_up_the_window_keeps_the_order_and_says_when_it_failed()
    {
        var errors = new List<Exception>();
        var saves = new CaptureSaves(errors.Add);
        var saved = new List<string>();
        using var held = new ManualResetEventSlim();

        var first = saves.Save(() =>
        {
            held.Wait();
            throw new IOException("made-up lock");
        });
        var second = saves.Save(() => saved.Add("two"));

        Assert.False(first.IsCompleted);
        Assert.False(saves.Pending.IsCompleted);
        Assert.Empty(saved);

        held.Set();

        Assert.False(first.GetAwaiter().GetResult());
        Assert.True(second.GetAwaiter().GetResult());
        Assert.True(saves.Pending.Wait(TimeSpan.FromSeconds(10)));
        Assert.Equal(["two"], saved);
        Assert.Equal("made-up lock", Assert.Single(errors).Message);
    }

    [Fact]
    public void Words_that_couldnt_be_saved_come_back_to_the_quick_box_with_a_line_saying_so() => Ui.Run(ui =>
    {
        var sent = new List<string>();
        var window = new CaptureWindow(sent.Add, _ => { }) { ShowActivated = false };
        window.WindowStartupLocation = WindowStartupLocation.Manual;
        window.Left = -20000;
        window.Show();
        var input = UiTest.Named<TextBox>(window, "Input");
        var problem = UiTest.Named<TextBlock>(window, "Problem");
        input.Text = "submit the application at 9pm";
        ui.Press(input, Key.Enter);
        Assert.False(window.IsVisible);

        window.GiveBack(Assert.Single(sent));
        ui.Pump();

        Assert.True(window.IsVisible);
        Assert.Equal("submit the application at 9pm", input.Text);
        Assert.Equal(Visibility.Visible, problem.Visibility);

        // Something typed meanwhile isn't written over.
        input.Text = "milk";
        window.GiveBack("submit the application at 9pm");
        Assert.Equal("submit the application at 9pm\nmilk", input.Text);

        ui.Press(input, Key.Enter);
        Assert.Equal(Visibility.Collapsed, problem.Visibility);
    });

    [Fact]
    public void Words_that_couldnt_be_saved_come_back_to_ask_with_a_line_saying_so() => Ui.Run(ui =>
    {
        var window = new ItemsWindow(ui.Database, _ => { }, () => { }, _ => { })
        {
            ShowActivated = false,
            WindowStartupLocation = WindowStartupLocation.Manual,
            Left = -20000,
        };
        window.ShowPrompt("submit the application at 9pm");

        window.GiveBack("submit the application at 9pm");
        ui.Pump();

        Assert.True(window.IsVisible);
        Assert.Equal("submit the application at 9pm", UiTest.Named<TextBox>(window, "Input").Text);
        var said = UiTest.Descendants<TextBox>(UiTest.Named<ItemsControl>(window, "Chat")).Where(box => box.Name == "RowText").Select(box => box.Text);
        Assert.Contains(said, line => line.Contains("didn't save"));
        window.Hide();
    });
}
