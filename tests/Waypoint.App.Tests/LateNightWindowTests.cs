using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Waypoint.App;
using Waypoint.Core.Background;
using Waypoint.Core.Schedule;

namespace Waypoint.App.Tests;

public sealed class LateNightWindowTests
{
    private static readonly DateOnly Morning = new(2026, 11, 11);
    private static readonly DateTime Now = new(2026, 11, 10, 23, 32, 0);

    private static LateNightPrompt Prompt(bool stopTime = false, params string[] unmarked) =>
        new(Morning, stopTime, "It's 11:30 PM", "Tomorrow: work at 8:00 AM", unmarked);

    private static LateNightWindow Card(LateNightPrompt prompt, List<string> said, Func<bool>? current = null) => new(prompt, new LateNightActions(
        step =>
        {
            said.Add($"done {step}");
            return prompt with { Headline = "It's 11:32 PM", Unmarked = prompt.Unmarked.Where(left => left != step).ToList() };
        },
        () => said.Add("save"),
        () => LateCheckIns.StopAtChoices(Now),
        at => said.Add($"stop at {LateCheckIns.Clock(at)}"),
        () => said.Add("not tonight"),
        current ?? (() => true),
        () => said.Add("later")));

    private static List<Button> Buttons(LateNightWindow card) => UiTest.Named<WrapPanel>(card, "Buttons").Children.OfType<Button>().ToList();

    private static List<string> Labels(LateNightWindow card) => Buttons(card).Select(button => (string)button.Content).ToList();

    private static void Press(LateNightWindow card, string label)
    {
        var button = Buttons(card).Single(button => (string)button.Content == label);
        button.RaiseEvent(new RoutedEventArgs(Button.ClickEvent, button));
    }

    [Fact]
    public void A_step_checked_off_leaves_the_card_and_the_rest_stays() => Ui.Run(_ =>
    {
        var said = new List<string>();
        var card = Card(Prompt(false, "Evening step", "Wind-down step"), said);
        Assert.Equal(["Done: Evening step", "Done: Wind-down step", LateCheckIns.SaveAndStop, LateCheckIns.StopAtLabel, LateNightWindow.Later, LateCheckIns.NotTonight], Labels(card));

        Press(card, "Done: Evening step");

        Assert.Equal(["done Evening step"], said);
        Assert.Equal("It's 11:32 PM", UiTest.Named<TextBlock>(card, "Headline").Text);
        Assert.DoesNotContain("Done: Evening step", Labels(card));
        Assert.Contains("Done: Wind-down step", Labels(card));
        card.Close();
    });

    [Fact]
    public void Stop_at_swaps_the_buttons_for_times_and_Back_brings_them_back() => Ui.Run(_ =>
    {
        var said = new List<string>();
        var card = Card(Prompt(), said);
        var before = Labels(card);

        Press(card, LateCheckIns.StopAtLabel);
        Assert.Equal(["11:45 PM", "12:00 AM", "12:15 AM", "12:30 AM", LateNightWindow.Back], Labels(card));
        Press(card, LateNightWindow.Back);
        Assert.Equal(before, Labels(card));

        Press(card, LateCheckIns.StopAtLabel);
        Press(card, "12:00 AM");
        Assert.Equal(["stop at 12:00 AM"], said);
    });

    [Fact]
    public void Esc_decides_nothing_In_30_minutes_counts_from_the_press_and_each_stop_button_does_its_own() => Ui.Run(_ =>
    {
        var said = new List<string>();
        Card(Prompt(), said).Dismiss();
        Assert.Empty(said);
        Press(Card(Prompt(), said), LateNightWindow.Later);
        Assert.Equal(["later"], said);
        said.Clear();

        Press(Card(Prompt(), said), LateCheckIns.NotTonight);
        Press(Card(Prompt(), said), LateCheckIns.SaveAndStop);
        Assert.Equal(["not tonight", "save"], said);
    });

    [Fact]
    public void The_card_at_the_time_picked_has_nothing_to_put_off() => Ui.Run(_ =>
    {
        var card = Card(Prompt(true), []);
        Assert.Equal([LateNightWindow.GotIt, LateCheckIns.SaveAndStop], Labels(card));
        card.Close();
    });

    [Fact]
    public void A_card_left_up_goes_once_the_night_is_over() => Ui.Run(_ =>
    {
        var current = true;
        var closed = false;
        var card = Card(Prompt(), [], () => current);
        card.Closed += (_, _) => closed = true;

        card.CloseIfOver();
        Assert.False(closed);
        current = false;
        card.CloseIfOver();
        Assert.True(closed);
    });

    [Fact]
    public void The_card_keeps_its_foot_on_the_corner_when_its_buttons_change() => Ui.Run(ui =>
    {
        var card = Card(Prompt(false, "Evening step", "Wind-down step"), []);
        card.Show();
        ui.Pump();
        Picture(card, "pc-late-night.png");
        var (height, foot) = (card.ActualHeight, card.Top + card.ActualHeight);

        Press(card, LateCheckIns.StopAtLabel);
        ui.Pump();
        Picture(card, "pc-late-night-stop-at.png");

        Assert.NotEqual(height, card.ActualHeight);
        Assert.Equal(foot, card.Top + card.ActualHeight, 1.0);
        card.Close();
    });

    [Fact]
    public void A_card_that_grows_back_does_not_cover_the_card_that_came_above_it() => Ui.Run(ui =>
    {
        var late = Card(Prompt(false, "Evening step", "Wind-down step"), []);
        late.Show();
        ui.Pump();
        var foot = late.Top + late.ActualHeight;
        Press(late, LateCheckIns.StopAtLabel);
        ui.Pump();
        var shorter = late.ActualHeight;

        var item = ui.Database.AddByHand(new Waypoint.Core.Data.HandAddedItem(Waypoint.Core.Capture.ItemKind.Reminder, "Water the plants", DateOnly.FromDateTime(DateTime.Now)), DateTime.Now).Item!;
        var above = new ReminderWindow(new Waypoint.Core.Capture.DueReminder(1, item, null, null), "Done", 10, () => { }, () => { });
        above.Show();
        ui.Pump();
        Assert.Equal(late.Top - CornerCards.CardGap, above.Top + above.ActualHeight, 1.0);

        Press(late, LateNightWindow.Back);
        ui.Pump();

        Assert.True(late.ActualHeight > shorter);
        Assert.Equal(foot, late.Top + late.ActualHeight, 1.0);
        Assert.Equal(late.Top - CornerCards.CardGap, above.Top + above.ActualHeight, 1.0);
        above.Close();
        late.Close();
    });

    /// <summary>With WAYPOINT_SCREENSHOTS set, a picture of the card for looking at.</summary>
    private static void Picture(Window window, string name)
    {
        if (Environment.GetEnvironmentVariable("WAYPOINT_SCREENSHOTS") is not { Length: > 0 } folder)
        {
            return;
        }

        var picture = new RenderTargetBitmap((int)window.ActualWidth, (int)window.ActualHeight, 96, 96, PixelFormats.Pbgra32);
        picture.Render(window);
        var file = new PngBitmapEncoder();
        file.Frames.Add(BitmapFrame.Create(picture));
        using var stream = File.Create(Path.Combine(folder, name));
        file.Save(stream);
    }
}
