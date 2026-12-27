using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Documents;
using System.Windows.Media;
using Waypoint.App;

namespace Waypoint.App.Tests;

/// <summary>
/// Motion.cs's helpers for rows, parts, bars and the look (docs/design/look.md, Motion). With motion off every change
/// lands at once; with it on, each movement ends exactly where the page would be without it.
/// </summary>
public sealed class MotionHelperTests
{
    private static void WithMotion(Action body)
    {
        Motion.Off = false;
        try
        {
            body();
        }
        finally
        {
            Motion.Off = true;
        }
    }

    private static bool CanMove => SystemParameters.ClientAreaAnimation;

    private sealed record Line(long Id, string Text);

    private static void Wait(UiTest ui, int milliseconds)
    {
        var started = DateTime.UtcNow;
        ui.PumpUntil(() => DateTime.UtcNow - started > TimeSpan.FromMilliseconds(milliseconds), "the movement to settle");
    }

    /// <summary>Waits for a movement to end. A busy PC can take longer than the movement itself, so it goes by where it ends up.</summary>
    private static void Settle(UiTest ui, Func<bool> isThere)
    {
        Wait(ui, 400);
        ui.PumpUntil(isThere, "the movement to settle");
    }

    private static ItemsControl Lines(UiTest ui, params Line[] lines)
    {
        var words = new FrameworkElementFactory(typeof(TextBlock));
        words.SetBinding(TextBlock.TextProperty, new System.Windows.Data.Binding(nameof(Line.Text)));
        var list = ui.Host(new ItemsControl { ItemTemplate = new DataTemplate { VisualTree = words } });
        Motion.Show(list, lines.ToList());
        ui.Pump();
        return list;
    }

    private static IEnumerable<FrameworkElement> Rows(ItemsControl list) =>
        list.Items.Cast<object>().Select(row => list.ItemContainerGenerator.ContainerFromItem(row)).OfType<FrameworkElement>();

    [Fact]
    public void With_motion_off_rows_change_at_once_and_what_follows_runs_straight_away() => Ui.Run(ui =>
    {
        var list = Lines(ui, new Line(1, "Milk"), new Line(2, "Eggs"));
        var next = new List<Line> { new(2, "Eggs") };
        var after = false;

        Motion.Show(list, next, after: () => after = true);

        Assert.Same(next, list.ItemsSource);
        Assert.True(after);
    });

    [Fact]
    public void Rows_are_matched_by_their_key_or_id() => Ui.Run(_ =>
    {
        Assert.Equal(Motion.KeyOf(new Line(4, "Milk")), Motion.KeyOf(new Line(4, "Oat milk")));
        Assert.NotEqual(Motion.KeyOf(new Line(4, "Milk")), Motion.KeyOf(new Line(5, "Milk")));
        Assert.Equal("plain", Motion.KeyOf("plain"));
    });

    [Fact]
    public void A_row_deleted_folds_away_before_the_rows_change_and_the_rest_end_at_full_size() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var list = Lines(ui, new Line(1, "Milk"), new Line(2, "Eggs"), new Line(3, "Bread"));
            var next = new List<Line> { new(1, "Milk"), new(3, "Bread") };

            Motion.Show(list, next);

            // Still showing the old rows while the deleted one folds.
            Assert.Equal(3, list.Items.Count);
            ui.PumpUntil(() => ReferenceEquals(list.ItemsSource, next), "the fold to finish");
            ui.Pump();
            Assert.All(Rows(list), row =>
            {
                Assert.Equal(1, row.Opacity);
                Assert.True(row.ActualHeight > 0);
                Assert.False(row.HasAnimatedProperties);
            });
        });
    });

    [Fact]
    public void A_new_row_fades_in_and_settles_where_it_was_laid_out() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var list = Lines(ui, new Line(1, "Milk"));
            Motion.Show(list, new List<Line> { new(1, "Milk"), new(2, "Eggs") });
            ui.Pump();

            var added = Rows(list).Last();
            Assert.True(added.HasAnimatedProperties, "the new row didn't fade in");
            Assert.False(Rows(list).First().HasAnimatedProperties, "a row that stayed moved");
            Settle(ui, () => added.Opacity == 1 && ((TranslateTransform)added.RenderTransform).Y == 0);
            Assert.Equal(1, added.Opacity);
            Assert.Equal(0, ((TranslateTransform)added.RenderTransform).Y);
        });
    });

    [Fact]
    public void Another_list_or_a_new_search_just_draws() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var list = Lines(ui, new Line(1, "Milk"), new Line(2, "Eggs"));

            // Every row different: another list.
            Motion.Show(list, new List<Line> { new(7, "Screws"), new(8, "Glue") });
            ui.Pump();
            Assert.All(Rows(list), row => Assert.False(row.HasAnimatedProperties));

            // A search narrowing the rows: no fold, no fade.
            var narrowed = new List<Line> { new(7, "Screws") };
            Motion.Show(list, narrowed, animate: false);
            Assert.Same(narrowed, list.ItemsSource);
            ui.Pump();
            Assert.All(Rows(list), row => Assert.False(row.HasAnimatedProperties));
        });
    });

    [Fact]
    public void With_motion_off_a_row_fold_runs_its_change_at_once() => Ui.Run(ui =>
    {
        var list = Lines(ui, new Line(1, "Milk"));
        var done = false;

        Motion.FoldRow(list, row => row is Line { Id: 1 }, () => done = true);

        Assert.True(done);
        Assert.All(Rows(list), row => Assert.False(row.HasAnimatedProperties));
    });

    [Fact]
    public void A_row_folded_whose_change_didnt_happen_comes_back() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var list = Lines(ui, new Line(1, "Milk"));
            var done = false;
            Motion.FoldRow(list, row => row is Line { Id: 1 }, () => done = true);

            ui.PumpUntil(() => done, "the fold to finish");
            var row = Rows(list).Single();
            ui.PumpUntil(() => !row.HasAnimatedProperties, "the row to be put back");
            Assert.Equal(1, row.Opacity);
            Assert.True(row.ActualHeight > 0);
        });
    });

    [Fact]
    public void A_row_folded_and_put_back_no_longer_clips_what_it_holds() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var list = Lines(ui, new Line(1, "Milk"));
            var row = Rows(list).Single();
            Assert.False(row.ClipToBounds);
            var done = false;
            Motion.FoldRow(list, line => line is Line { Id: 1 }, () => done = true);

            ui.PumpUntil(() => done, "the fold to finish");
            ui.PumpUntil(() => !row.HasAnimatedProperties, "the row to be put back");
            Assert.False(row.ClipToBounds);
        });
    });

    [Fact]
    public void Rows_folding_away_are_put_back_even_when_the_change_after_them_fails() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var list = Lines(ui, new Line(1, "Milk"), new Line(2, "Eggs"), new Line(3, "Bread"));
            var eggs = Rows(list).ElementAt(1);
            var tried = false;

            Motion.Change(list, [new Line(1, "Milk"), new Line(3, "Bread")], () =>
            {
                tried = true;
                throw new InvalidOperationException("Made-up failure");
            });

            ui.PumpUntil(() => tried, "the fold to finish");
            ui.Pump();
            Assert.Single(Ui.TakeUnhandled());
            Assert.False(eggs.HasAnimatedProperties);
            Assert.Equal(1, eggs.Opacity);
            Assert.True(eggs.ActualHeight > 0);
            Assert.False(eggs.ClipToBounds);
        });
    });

    [Fact]
    public void With_motion_off_a_part_hides_and_shows_at_once() => Ui.Run(ui =>
    {
        var part = ui.Host(new Border { Height = 30 });

        Motion.Hide(part);
        Assert.Equal(Visibility.Collapsed, part.Visibility);
        Motion.Reveal(part);
        Assert.Equal(Visibility.Visible, part.Visibility);
        Assert.Equal(1, part.Opacity);
    });

    [Fact]
    public void A_part_fading_out_can_be_brought_back_at_full_strength() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var part = ui.Host(new Border { Height = 30 });
            Motion.Hide(part);
            Assert.Equal(Visibility.Visible, part.Visibility);
            Motion.Reveal(part);
            Settle(ui, () => part.Visibility == Visibility.Visible && part.Opacity == 1);
            Assert.Equal(Visibility.Visible, part.Visibility);
            Assert.Equal(1, part.Opacity);

            Motion.Hide(part);
            ui.PumpUntil(() => part.Visibility == Visibility.Collapsed, "the part to fade out");
            Assert.False(part.HasAnimatedProperties);
        });
    });

    [Fact]
    public void A_bar_glides_to_its_value_and_ends_there() => Ui.Run(ui =>
    {
        var bar = ui.Host(new ProgressBar { Maximum = 1, Width = 100 });
        Motion.Glide(bar, 0.4);
        Assert.Equal(0.4, bar.Value);
        Assert.False(bar.HasAnimatedProperties);

        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            Motion.Glide(bar, 0.9);
            Assert.True(bar.HasAnimatedProperties);
            Settle(ui, () => bar.Value == 0.9);
            Assert.Equal(0.9, bar.Value);
        });
    });

    [Fact]
    public void A_changed_figure_fades_its_new_words_in_and_the_same_words_stay_still() => Ui.Run(ui =>
    {
        var figure = ui.Host(new TextBlock { Text = "$12.00" });
        Motion.Retext(figure, "$10.00");
        Assert.Equal("$10.00", figure.Text);
        Assert.False(figure.HasAnimatedProperties);

        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            Motion.Retext(figure, "$10.00");
            Assert.False(figure.HasAnimatedProperties);
            Motion.Retext(figure, "$8.00");
            Assert.True(figure.HasAnimatedProperties);
            Settle(ui, () => figure.Opacity == 1);
            Assert.Equal(1, figure.Opacity);
        });
    });

    [Fact]
    public void A_new_look_changes_at_once_with_motion_off_and_fades_over_with_it_on() => Ui.Run(ui =>
    {
        var page = ui.Host(new Border { Background = Brushes.Black });
        AdornerLayer Layer() => AdornerLayer.GetAdornerLayer(page)!;

        Motion.Crossfade(page, () => page.Background = Brushes.Gray);
        Assert.Equal(Brushes.Gray, page.Background);
        Assert.Null(Layer().GetAdorners(page));

        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            Motion.Crossfade(page, () => page.Background = Brushes.White);
            Assert.Equal(Brushes.White, page.Background);
            Assert.Single(Layer().GetAdorners(page)!);
            ui.PumpUntil(() => Layer().GetAdorners(page) is null or { Length: 0 }, "the old look to fade away");
        });
    });

    [Fact]
    public void A_lit_fill_is_set_at_once_while_made_and_fades_afterwards() => Ui.Run(ui =>
    {
        var fill = new Border();
        Motion.SetLit(fill, false);
        Assert.Equal(0, fill.Opacity);
        ui.Host(fill);
        Motion.SetLit(fill, true);
        Assert.Equal(1, fill.Opacity);
        Assert.False(fill.HasAnimatedProperties);

        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            Motion.SetLit(fill, false);
            Assert.True(fill.HasAnimatedProperties);
            Settle(ui, () => fill.Opacity == 0);
            Assert.Equal(0, fill.Opacity);
            Motion.SetLit(fill, true);
            Settle(ui, () => fill.Opacity == 1);
            Assert.Equal(1, fill.Opacity);
        });
    });

    [Fact]
    public void A_part_shown_on_a_page_already_up_fades_in_but_not_one_hidden_and_shown_in_one_go() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var part = new Border { Height = 30, Visibility = Visibility.Collapsed };
            Motion.SetFadeOnShow(part, true);
            ui.Host(new StackPanel { Children = { part } });

            part.Visibility = Visibility.Visible;
            Assert.True(part.HasAnimatedProperties, "it didn't fade in");
            Settle(ui, () => part.Opacity == 1 && ((TranslateTransform)part.RenderTransform).Y == 0);
            Assert.Equal(1, part.Opacity);
            Assert.Equal(0, ((TranslateTransform)part.RenderTransform).Y);

            // Hidden and shown again before it's drawn, as a page does when it redraws: it stays still.
            part.BeginAnimation(UIElement.OpacityProperty, null);
            part.Visibility = Visibility.Collapsed;
            part.Visibility = Visibility.Visible;
            Assert.False(part.HasAnimatedProperties, "a redraw made it fade");
        });
    });

    [Fact]
    public void A_check_box_ticked_shows_its_fill_at_once_with_motion_off() => Ui.Run(ui =>
    {
        var box = ui.Host(new CheckBox { Content = "Water the plants" });
        var fill = UiTest.Descendants<Border>(box).Single(border => Motion.GetLit(border) is not null && border.Background is not null);
        Assert.Equal(0, fill.Opacity);

        box.IsChecked = true;

        Assert.Equal(1, fill.Opacity);
        Assert.False(fill.HasAnimatedProperties);
    });

    [Fact]
    public void A_week_or_month_from_before_slides_in_from_the_left_and_ends_in_place() => Ui.Run(ui =>
    {
        if (!CanMove)
        {
            return;
        }

        WithMotion(() =>
        {
            var page = ui.Host(new Border { Height = 30 });
            Motion.PageIn(page, back: true);
            var shift = (TranslateTransform)page.RenderTransform;

            // Every place it's drawn at is noted, since a busy PC can be past the whole slide by any set moment.
            var places = new List<double> { shift.X };
            shift.Changed += (_, _) => places.Add(shift.X);
            Settle(ui, () => shift.X == 0 && page.Opacity == 1);
            Assert.True(places.Min() < 0, "it didn't start on the left");
            Assert.True(places.Max() <= 0, "it was on the right at some point");
            Assert.Equal(0, shift.X);
            Assert.Equal(1, page.Opacity);
        });
    });

    [Fact]
    public void Every_part_a_window_starts_with_hidden_fades_in_when_shown() => Ui.Run(ui =>
    {
        var hidden = new TextBlock { Visibility = Visibility.Collapsed };
        var own = new TextBlock { Visibility = Visibility.Collapsed };
        Motion.SetAppears(own, true);
        var root = new StackPanel { Children = { new TextBlock(), hidden, new Border { Child = own } } };

        Motion.FadeCollapsedParts(root);

        Assert.True(Motion.GetFadeOnShow(hidden));
        Assert.False(Motion.GetFadeOnShow(own));
        Assert.False(Motion.GetFadeOnShow(root.Children[0]));
    });
}
