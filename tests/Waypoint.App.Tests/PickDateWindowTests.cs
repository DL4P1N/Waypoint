using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Waypoint.App;

namespace Waypoint.App.Tests;

public sealed class PickDateWindowTests
{
    [Theory]
    [InlineData("2026-11-10", "2026-11-11", "2026-11-14", "2026-11-16")] // a Tuesday
    [InlineData("2026-11-14", "2026-11-15", "2026-11-14", "2026-11-16")] // a Saturday is already the weekend
    [InlineData("2026-11-15", "2026-11-16", "2026-11-15", "2026-11-16")] // so is a Sunday, and Monday is tomorrow
    [InlineData("2026-11-16", "2026-11-17", "2026-11-21", "2026-11-23")] // on a Monday, next week is the Monday after
    public void Quick_picks_land_on_the_days_they_say(string today, string tomorrow, string weekend, string nextWeek)
    {
        var picks = PickDateWindow.QuickDates(DateOnly.Parse(today));

        Assert.Equal(["Today", "Tomorrow", "This weekend", "Next week"], picks.Select(pick => pick.Label));
        Assert.Equal([DateOnly.Parse(today), DateOnly.Parse(tomorrow), DateOnly.Parse(weekend), DateOnly.Parse(nextWeek)], picks.Select(pick => pick.Day));
    }

    [Fact]
    public void The_button_says_Move_only_when_something_is_moved() => Ui.Run(ui =>
    {
        var move = new PickDateWindow(null!, "Paper", DateOnly.FromDateTime(DateTime.Now), null, asksForTime: true);
        var pick = new PickDateWindow(null!, "Due", DateOnly.FromDateTime(DateTime.Now), null, asksForTime: false, action: "Choose");

        Assert.Equal("Move", UiTest.Named<System.Windows.Controls.Button>(move, "GoButton").Content);
        Assert.Equal("Choose", UiTest.Named<System.Windows.Controls.Button>(pick, "GoButton").Content);
        move.Close();
        pick.Close();
    });

    /// <summary>The days before and after the month are quiet, and turn with the rest as they're pointed at.</summary>
    [Fact]
    public void A_day_of_another_month_is_readable_as_its_pointed_at() => Ui.Run(ui =>
    {
        var window = new PickDateWindow(null!, "Paper", new DateOnly(2026, 11, 10), null, asksForTime: false);
        window.Show();
        ui.Pump();
        var days = UiTest.Named<System.Windows.Controls.Primitives.UniformGrid>(window, "Days").Children.Cast<Button>().ToList();
        var other = days.Last();
        Assert.Equal("December 12", System.Windows.Automation.AutomationProperties.GetName(other));
        Assert.Same(window.FindResource("FinishedDetail"), other.Foreground);

        UiTest.PointAt(other);

        Assert.Same(window.FindResource("OnAccent"), other.Foreground);
        window.Close();
    });

    [Fact]
    public void Picking_a_day_keeps_the_keyboard_on_it() => Ui.Run(ui =>
    {
        var window = new PickDateWindow(null!, "Paper", new DateOnly(2026, 11, 10), null, asksForTime: false);
        window.Show();
        ui.Pump();
        var day = UiTest.Named<System.Windows.Controls.Primitives.UniformGrid>(window, "Days").Children.Cast<Button>().Last();
        ui.Focus(day);

        day.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, day));
        ui.Pump();

        Assert.Equal(new DateOnly(2026, 12, 12), window.Date);
        Assert.Equal("December 12", Keyboard.FocusedElement is Button on ? System.Windows.Automation.AutomationProperties.GetName(on) : null);
        window.Close();
    });
}
