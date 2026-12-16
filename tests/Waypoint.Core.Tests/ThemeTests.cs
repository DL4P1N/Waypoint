using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Schedule;
using Waypoint.Core.Theme;

namespace Waypoint.Core.Tests;

public sealed class ThemeTests : IDisposable
{
    private static readonly DateOnly Today = new(2026, 11, 2);
    private const double TextContrast = 4.5;
    private const double QuietContrast = 3;

    private readonly string _path = Path.Combine(Path.GetTempPath(), $"waypoint-{Guid.NewGuid():N}.db");
    private readonly WaypointDatabase _database;

    public ThemeTests() => _database = new WaypointDatabase(_path);

    public void Dispose()
    {
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        File.Delete(_path);
    }

    public static TheoryData<ThemePalette> Palettes()
    {
        var data = new TheoryData<ThemePalette>();
        foreach (var theme in Themes.All)
        {
            data.Add(theme);
        }

        return data;
    }

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Every_color_used_as_text_is_readable_on_both_backgrounds(ThemePalette palette)
    {
        foreach (var color in new[] { palette.Accent, palette.Urgent, palette.Soon, palette.Money, palette.SecondaryText })
        {
            Assert.True(ThemePalette.Contrast(color, ThemePalette.Background) >= TextContrast, $"{palette.Name} {color} on the window");
            Assert.True(ThemePalette.Contrast(color, ThemePalette.Surface) >= TextContrast, $"{palette.Name} {color} on surface");
        }
    }

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Text_stays_readable_on_a_hovered_row_or_menu_line(ThemePalette palette)
    {
        foreach (var color in new[] { ThemePalette.PrimaryText, palette.SecondaryText, ThemePalette.FinishedText, ThemePalette.FinishedDetail })
        {
            Assert.True(ThemePalette.Contrast(color, ThemePalette.SurfaceHover) >= TextContrast, $"{palette.Name} {color} on hover");
        }

        foreach (var color in new[] { palette.Accent, palette.Urgent, palette.Soon, palette.Money, palette.QuietMark })
        {
            Assert.True(ThemePalette.Contrast(color, ThemePalette.SurfaceHover) >= QuietContrast, $"{palette.Name} {color} mark on hover");
        }
    }

    [Fact]
    public void Every_background_is_solid_and_dark_with_raised_things_lighter()
    {
        var steps = new[] { ThemePalette.Background, ThemePalette.Surface, ThemePalette.SurfaceHover, ThemePalette.Rule };
        Assert.All(steps, color => Assert.Matches("^#[0-9A-F]{6}$", color));
        for (var i = 1; i < steps.Length; i++)
        {
            Assert.True(ThemePalette.Contrast(steps[i], ThemePalette.OnAccent) > ThemePalette.Contrast(steps[i - 1], ThemePalette.OnAccent), $"{steps[i]} is lighter than {steps[i - 1]}");
        }

        Assert.True(ThemePalette.Contrast(ThemePalette.PrimaryText, ThemePalette.Background) >= 15);
    }

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Finished_rows_and_quiet_marks_stay_readable(ThemePalette palette)
    {
        foreach (var color in new[] { ThemePalette.FinishedText, ThemePalette.FinishedDetail, palette.QuietMark })
        {
            Assert.True(ThemePalette.Contrast(color, ThemePalette.Background) >= TextContrast, $"{palette.Name} {color} on the window");
            Assert.True(ThemePalette.Contrast(color, ThemePalette.Surface) >= TextContrast, $"{palette.Name} {color} on surface");
        }

        foreach (var color in new[] { ThemePalette.FinishedText, ThemePalette.FinishedDetail })
        {
            Assert.True(ThemePalette.Contrast(color, ThemePalette.Surface) >= TextContrast, $"{color} on surface");
            Assert.True(ThemePalette.Contrast(color, ThemePalette.Background) < ThemePalette.Contrast(palette.SecondaryText, ThemePalette.Background), $"{color} is grayer than what's still to do");
        }
    }

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Black_text_on_a_hovered_button_is_readable(ThemePalette palette) =>
        Assert.True(ThemePalette.Contrast(ThemePalette.OnAccent, palette.Accent) >= TextContrast);

    [Fact]
    public void Contrast_matches_the_known_extreme() =>
        Assert.Equal(21, ThemePalette.Contrast("#FFFFFF", "#000000"), 3);

    [Fact]
    public void Gray_is_the_default() =>
        Assert.Equal("gray", _database.GetTheme().Name);

    [Fact]
    public void Typing_a_theme_saves_it()
    {
        var reply = AssistantOps.Apply(new AssistantOp(AssistantOpKind.ThemeSet, "Amber theme"), _database, 0, DateTime.Now);

        Assert.Contains("amber", reply.Text);
        Assert.Equal("amber", _database.GetTheme().Name);
    }

    [Fact]
    public void An_unknown_theme_lists_the_choices_and_changes_nothing()
    {
        _database.SetTheme("teal");

        var reply = _database.SetTheme("sparkly");

        Assert.Contains("mono", reply.Text);
        Assert.Equal("teal", _database.GetTheme().Name);
    }

    [Fact]
    public void A_stale_saved_theme_falls_back_to_the_default()
    {
        _database.SetPreference("theme", "gone");

        Assert.Equal("gray", _database.GetTheme().Name);
    }

    [Fact]
    public void An_exam_within_three_days_is_marked_soon()
    {
        var exam = Item(ItemKind.Exam, Today.AddDays(2));

        Assert.Equal(ItemMark.Soon, ItemMarks.For(exam, Today));
    }

    [Fact]
    public void A_far_off_exam_is_only_schoolwork() =>
        Assert.Equal(ItemMark.School, ItemMarks.For(Item(ItemKind.Exam, Today.AddDays(10)), Today));

    [Fact]
    public void Work_due_today_is_urgent() =>
        Assert.Equal(ItemMark.Urgent, ItemMarks.For(Item(ItemKind.Deadline, Today), Today));

    [Fact]
    public void Anything_open_past_its_date_gets_the_red_bar_and_done_rows_none()
    {
        Assert.Equal(ItemMark.Overdue, ItemMarks.For(Item(ItemKind.Deadline, Today.AddDays(-3)), Today));
        Assert.Equal(ItemMark.Overdue, ItemMarks.For(Item(ItemKind.Task, Today.AddDays(-1)), Today));
        Assert.Equal(ItemMark.Personal, ItemMarks.For(Item(ItemKind.Task, Today.AddDays(-1)) with { Done = true }, Today));
        Assert.Equal("Past its date", ItemMarks.Describe(ItemMark.Overdue));
    }

    [Fact]
    public void Only_due_today_late_and_an_exam_soon_stand_out()
    {
        Assert.All(new[] { ItemMark.Urgent, ItemMark.Overdue, ItemMark.Soon }, mark => Assert.True(ItemMarks.StandsOut(mark)));
        Assert.All(new[] { ItemMark.School, ItemMark.Money, ItemMark.Personal }, mark => Assert.False(ItemMarks.StandsOut(mark)));
    }

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Soon_is_white_now_and_no_theme_marks_rows_in_yellow(ThemePalette palette)
    {
        Assert.Equal(ThemePalette.PrimaryText, palette.Soon);
        Assert.NotEqual("#FFC857", palette.Urgent);
        Assert.NotEqual("#FFC857", palette.Accent);
    }

    [Fact]
    public void The_page_is_black_with_panels_a_step_up_and_rules_and_fields_lighter_again()
    {
        Assert.Equal("#000000", ThemePalette.Background);
        Assert.Equal("#121212", ThemePalette.Surface);
        Assert.Equal("#1E1E1E", ThemePalette.SurfaceHover);
        Assert.Equal("#2A2A2A", ThemePalette.Rule);
        Assert.Equal("#7A7A7A", ThemePalette.InputBorder);
        Assert.True(ThemePalette.Contrast(ThemePalette.InputBorder, ThemePalette.Background) >= 3.0, "an unfocused field frame meets 3:1 against black");
        Assert.True(ThemePalette.Contrast(ThemePalette.InputBorder, ThemePalette.Surface) > ThemePalette.Contrast(ThemePalette.Rule, ThemePalette.Surface), "a field's frame stands out more than a rule");
    }

    // The pairs the look adds (docs/look.md), each checked against WCAG AA: 4.5:1 for text, 3:1 for a bar or outline.
    [Theory]
    [InlineData(ThemePalette.PrimaryText, ThemePalette.Background)]
    [InlineData(ThemePalette.PrimaryText, ThemePalette.Surface)]
    [InlineData(ThemePalette.PrimaryText, ThemePalette.SurfaceHover)]
    [InlineData(ThemePalette.QuietText, ThemePalette.Background)]
    [InlineData(ThemePalette.QuietText, ThemePalette.Surface)]
    [InlineData(ThemePalette.QuietText, ThemePalette.SurfaceHover)]
    [InlineData("#B8B8B8", ThemePalette.Background)]
    [InlineData("#B8B8B8", ThemePalette.Surface)]
    [InlineData("#FF7A70", ThemePalette.Background)]
    [InlineData("#FF7A70", ThemePalette.Surface)]
    [InlineData(ThemePalette.OnAccent, "#D0D0D0")]
    public void New_text_pairs_meet_AA(string text, string behind) =>
        Assert.True(ThemePalette.Contrast(text, behind) >= TextContrast, $"{text} on {behind} is {ThemePalette.Contrast(text, behind):0.00}:1");

    [Theory]
    [MemberData(nameof(Palettes))]
    public void The_focus_outline_and_the_row_bars_show_against_the_page_and_the_panels(ThemePalette palette)
    {
        foreach (var behind in new[] { ThemePalette.Background, ThemePalette.Surface, ThemePalette.SurfaceHover })
        {
            Assert.True(ThemePalette.Contrast(ThemePalette.FocusOutline, behind) >= QuietContrast, $"focus outline on {behind}");
            Assert.True(ThemePalette.Contrast(palette.Urgent, behind) >= QuietContrast, $"{palette.Name} red bar on {behind}");
            Assert.True(ThemePalette.Contrast(palette.Soon, behind) >= QuietContrast, $"{palette.Name} white bar on {behind}");
        }
    }

    [Fact]
    public void Quiet_text_is_quieter_than_secondary_and_done_rows_use_it()
    {
        Assert.True(ThemePalette.Contrast(ThemePalette.QuietText, ThemePalette.Surface) < ThemePalette.Contrast(Themes.Default.SecondaryText, ThemePalette.Surface));
        Assert.Equal(ThemePalette.QuietText, ThemePalette.FinishedText);
        Assert.Equal(ThemePalette.QuietText, Themes.Default.QuietMark);
    }

    [Fact]
    public void A_daily_reminder_stays_calm()
    {
        var daily = Item(ItemKind.Reminder, Today) with { Recurs = new Recurrence(RecurrenceUnit.Day) };

        Assert.Equal(ItemMark.Personal, ItemMarks.For(daily, Today));
    }

    [Fact]
    public void Every_colored_mark_explains_itself_and_plain_rows_need_no_tip()
    {
        Assert.Equal("Due today", ItemMarks.Describe(ItemMarks.For(Item(ItemKind.Deadline, Today), Today)));
        Assert.Equal("Exam in the next 3 days", ItemMarks.Describe(ItemMark.Soon));
        Assert.All(new[] { ItemMark.School, ItemMark.Money }, mark => Assert.False(string.IsNullOrEmpty(ItemMarks.Describe(mark))));
        Assert.Null(ItemMarks.Describe(ItemMark.Personal));
    }

    [Fact]
    public void Shopping_gets_the_money_mark() =>
        Assert.Equal(ItemMark.Money, ItemMarks.For(Item(ItemKind.Shopping, null), Today));

    [Fact]
    public void The_palette_stays_the_same_during_the_wind_down()
    {
        var shift = new WorkShift(Today, new TimeOnly(8, 0), new TimeOnly(12, 0), 15);
        var morning = Today.ToDateTime(new TimeOnly(0, 0));
        WorkShift? Shift(DateOnly day) => day == Today ? shift : null;
        var schedule = new BedtimeSchedule(new BedtimeSettings(), null, Shift);
        var plan = schedule.GetPlan(morning.AddHours(-3));

        Assert.NotNull(schedule.GetWindDown(plan.Bedtime.AddMinutes(-30)));
        Assert.Equal(Themes.Default, _database.GetTheme());
        Assert.Null(typeof(ThemePalette).GetMethod("Dimmed"));
        Assert.Null(typeof(BedtimeSchedule).GetMethod("IsDimmed"));
    }

    [Fact]
    public void An_old_dim_at_night_setting_is_ignored()
    {
        var settings = WaypointSettings.Parse("""{"bedtime": {"sleepHours": 7, "dimAtNight": false}}""");
        var choices = BedtimeChoices.Parse("""{"SleepHours": 7.5, "DimAtNight": false}""");

        Assert.Equal(7, settings.Bedtime!.SleepHours);
        Assert.Equal(7.5, choices.SleepHours);
        Assert.Null(typeof(BedtimeSettings).GetProperty("DimAtNight"));
    }

    [Fact]
    public void An_old_less_see_through_setting_is_ignored()
    {
        _database.SetPreference("less_see_through", "yes");
        _database.SetTheme("amber");

        Assert.Equal(Themes.All.First(palette => palette.Name == "amber"), _database.GetTheme());
        Assert.Null(typeof(ThemePalette).GetProperty("LessSeeThrough"));
        Assert.Null(typeof(WaypointDatabase).GetMethod("SetLessSeeThrough"));
    }

    private static StoredItem Item(ItemKind kind, DateOnly? due) => new(1, kind, "Thing", due, null, false);
}
