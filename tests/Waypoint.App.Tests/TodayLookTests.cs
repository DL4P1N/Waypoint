using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Shapes;
using Waypoint.App;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;

namespace Waypoint.App.Tests;

/// <summary>To do as docs/look.md describes it: marked rows, groups in panels, and the figures under "Up next".</summary>
public sealed class TodayLookTests
{
    private static DateOnly InDays(int days) => DateOnly.FromDateTime(DateTime.Now).AddDays(days);

    private static TodayView Make(UiTest ui)
    {
        var view = new TodayView();
        view.Connect(ui.Database, () => { }, _ => { }, _ => { }, () => { });
        ui.Host(view);
        view.Refresh(null);
        ui.Pump();
        return view;
    }

    private static TextBlock TitleOf(TodayView view, string title) =>
        UiTest.Descendants<TextBlock>(UiTest.Named<ItemsControl>(view, "Groups")).First(text => text.Text == title);

    private static Brush BarOf(TextBlock title)
    {
        DependencyObject at = title;
        while (at is not Grid grid || !grid.Children.OfType<Rectangle>().Any())
        {
            at = VisualTreeHelper.GetParent(at);
        }

        return ((Grid)at).Children.OfType<Rectangle>().First().Fill;
    }

    private static Color ColorOf(Brush brush) => ((SolidColorBrush)brush).Color;

    private static Color Resource(string key) => ((SolidColorBrush)Application.Current.Resources[key]).Color;

    [Fact]
    public void Late_and_due_today_rows_get_a_red_bar_an_exam_soon_a_white_one_and_SemiBold_titles_and_the_rest_stay_plain() => Ui.Run(ui =>
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Return the library books", InDays(-1)), DateTime.Now);
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Deadline, "Lab report", InDays(0)), DateTime.Now);
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Exam, "Calculus midterm", InDays(2)), DateTime.Now);
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", InDays(4)), DateTime.Now);
        var view = Make(ui);

        foreach (var (title, color) in new[] { ("Return the library books", "Urgent"), ("Lab report", "Urgent"), ("Calculus midterm", "Soon") })
        {
            var text = TitleOf(view, title);
            Assert.Equal(FontWeights.SemiBold, text.FontWeight);
            Assert.Equal(Resource(color), ColorOf(BarOf(text)));
        }

        Assert.Equal(Colors.White, Resource("Soon"));
        var plain = TitleOf(view, "Water the plants");
        Assert.Equal(FontWeights.Normal, plain.FontWeight);
        Assert.Equal(0, ColorOf(BarOf(plain)).A);
    });

    [Fact]
    public void A_done_row_is_grey_struck_through_and_Regular() => Ui.Run(ui =>
    {
        var item = ui.Database.AddByHand(new HandAddedItem(ItemKind.Deadline, "Lab report", InDays(0)), DateTime.Now).Item!;
        ui.Database.SetDone(item, true);
        var view = Make(ui);

        var title = TitleOf(view, "Lab report");
        Assert.Equal(FontWeights.Normal, title.FontWeight);
        Assert.Equal(Resource("FinishedText"), ColorOf(title.Foreground));
        Assert.Equal(TextDecorations.Strikethrough, title.TextDecorations);
        Assert.Equal(0, ColorOf(BarOf(title)).A);
    });

    [Fact]
    public void Each_group_has_its_heading_above_a_flat_panel_with_a_rule_round_it() => Ui.Run(ui =>
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", InDays(0)), DateTime.Now);
        var view = Make(ui);

        var heading = UiTest.Descendants<TextBlock>(UiTest.Named<ItemsControl>(view, "Groups")).First(text => text.Text == "Today");
        Assert.Equal(15, heading.FontSize);
        Assert.Equal(Resource("SecondaryText"), ColorOf(heading.Foreground));
        var panel = UiTest.Descendants<Border>(UiTest.Named<ItemsControl>(view, "Groups")).First(border => border.Style == Application.Current.Resources["GroupPanel"]);
        Assert.Equal(Resource("Surface"), ColorOf(panel.Background));
        Assert.Equal(Resource("Rule"), ColorOf(panel.BorderBrush));
        Assert.Equal(new Thickness(1), panel.BorderThickness);
        Assert.True(heading.TranslatePoint(default, view).Y < panel.TranslatePoint(default, view).Y);
    });

    [Fact]
    public void Up_next_is_a_Light_title_over_figures_and_a_figure_with_no_data_is_left_out() => Ui.Run(ui =>
    {
        ui.Database.AddByHand(new HandAddedItem(ItemKind.Task, "Water the plants", InDays(0)), DateTime.Now);
        var view = Make(ui);

        var title = UiTest.Named<TextBlock>(view, "PageTitle");
        Assert.Equal("Up next", title.Text);
        Assert.Equal(FontWeights.Light, title.FontWeight);
        Assert.Equal(Visibility.Visible, UiTest.Named<Border>(view, "Figures").Visibility);

        // No budget, no timed item and no bedtime schedule here, so only the count shows.
        var figures = UiTest.Named<ItemsControl>(view, "FigureCells").Items.Cast<UpNextFigure>().ToList();
        Assert.Equal([new UpNextFigure("1", "", "left today")], figures);
    });
}
