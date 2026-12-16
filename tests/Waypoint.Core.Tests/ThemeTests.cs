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

    /// <summary>Every accent on every background.</summary>
    public static TheoryData<ThemePalette> Palettes()
    {
        var data = new TheoryData<ThemePalette>();
        foreach (var page in Themes.Backgrounds)
        {
            foreach (var theme in Themes.On(page))
            {
                data.Add(theme);
            }
        }

        return data;
    }

    private static string Where(ThemePalette palette) => $"{palette.Name} on {palette.Page.Name}";

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Text_is_readable_on_the_page_the_panels_and_a_hovered_row(ThemePalette palette)
    {
        foreach (var behind in new[] { palette.Background, palette.Surface, palette.SurfaceHover })
        {
            foreach (var color in new[] { palette.PrimaryText, palette.SecondaryText, palette.QuietText, palette.Urgent, palette.FinishedText, palette.FinishedDetail, palette.QuietMark })
            {
                Assert.True(ThemePalette.Contrast(color, behind) >= TextContrast, $"{Where(palette)}: {color} on {behind}");
            }
        }
    }

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Marks_and_field_frames_show_on_the_page_and_the_panels(ThemePalette palette)
    {
        foreach (var behind in new[] { palette.Background, palette.Surface })
        {
            foreach (var color in new[] { palette.Accent, palette.InputBorder, palette.Soon, palette.Money, palette.Urgent })
            {
                Assert.True(ThemePalette.Contrast(color, behind) >= QuietContrast, $"{Where(palette)}: {color} on {behind}");
            }
        }
    }

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Text_on_an_accent_fill_is_readable(ThemePalette palette) =>
        Assert.True(ThemePalette.Contrast(palette.OnAccent, palette.Accent) >= TextContrast, Where(palette));

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Done_rows_are_quieter_than_what_is_still_to_do(ThemePalette palette)
    {
        Assert.Equal(palette.QuietText, palette.FinishedText);
        Assert.Equal(palette.QuietText, palette.FinishedDetail);
        Assert.True(ThemePalette.Contrast(palette.FinishedText, palette.Background) < ThemePalette.Contrast(palette.SecondaryText, palette.Background), Where(palette));
        Assert.True(ThemePalette.Contrast(palette.QuietText, palette.Surface) < ThemePalette.Contrast(palette.SecondaryText, palette.Surface), Where(palette));
    }

    [Fact]
    public void Every_background_is_solid_with_raised_things_a_step_away_from_the_page()
    {
        foreach (var page in Themes.Backgrounds)
        {
            var steps = new[] { page.Background, page.Surface, page.SurfaceHover, page.Rule };
            Assert.All(steps, color => Assert.Matches("^#[0-9A-F]{6}$", color));
            for (var i = 1; i < steps.Length; i++)
            {
                Assert.True(ThemePalette.Contrast(steps[i], page.PrimaryText) < ThemePalette.Contrast(steps[i - 1], page.PrimaryText), $"{page.Name}: {steps[i]} is a step past {steps[i - 1]}");
            }

            Assert.True(ThemePalette.Contrast(page.InputBorder, page.Surface) > ThemePalette.Contrast(page.Rule, page.Surface), $"{page.Name}: a field's frame stands out more than a rule");
            Assert.True(ThemePalette.Contrast(page.PrimaryText, page.Background) >= 12, page.Name);
        }
    }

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
        Assert.Contains("sepia", reply.Text);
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
    public void The_focus_outline_and_the_row_bars_show_against_the_page_and_the_panels(ThemePalette palette)
    {
        foreach (var behind in new[] { palette.Background, palette.Surface, palette.SurfaceHover })
        {
            Assert.True(ThemePalette.Contrast(palette.FocusOutline, behind) >= QuietContrast, $"{Where(palette)}: focus outline on {behind}");
            Assert.True(ThemePalette.Contrast(palette.Urgent, behind) >= QuietContrast, $"{Where(palette)}: red bar on {behind}");
            Assert.True(ThemePalette.Contrast(palette.Soon, behind) >= QuietContrast, $"{Where(palette)}: soon bar on {behind}");
        }
    }

    [Theory]
    [MemberData(nameof(Palettes))]
    public void Soon_is_the_page_text_color_and_no_theme_marks_rows_in_yellow(ThemePalette palette)
    {
        Assert.Equal(palette.PrimaryText, palette.Soon);
        Assert.NotEqual("#FFC857", palette.Urgent);
        Assert.NotEqual("#FFC857", palette.Accent);
    }

    [Fact]
    public void Black_is_the_default_page_with_panels_a_step_up()
    {
        var black = Themes.Default;
        Assert.Equal("black", black.Page.Name);
        Assert.Equal("#000000", black.Background);
        Assert.Equal("#121212", black.Surface);
        Assert.Equal("#1E1E1E", black.SurfaceHover);
        Assert.Equal("#2A2A2A", black.Rule);
        Assert.Equal("#7A7A7A", black.InputBorder);
    }

    [Fact]
    public void Mono_keeps_every_mark_in_the_page_text_color()
    {
        foreach (var page in Themes.Backgrounds)
        {
            var mono = Themes.For(page, "mono");
            Assert.Equal(page.PrimaryText, mono.Urgent);
            Assert.Equal(page.PrimaryText, mono.Soon);
            Assert.Equal(page.Accents["gray"], mono.Money);
        }
    }

    [Fact]
    public void A_saved_accent_stays_on_black_and_a_background_is_saved_beside_it()
    {
        _database.SetPreference("theme", "amber");

        Assert.Equal(Themes.For(Themes.Black, "amber"), _database.GetTheme());

        var reply = _database.SetTheme("the light theme");

        Assert.Contains("Light", reply.Text);
        Assert.Equal("light", _database.GetPreference("theme_background"));
        Assert.Equal("amber", _database.GetTheme().Name);
        Assert.Equal(Themes.Light.Accents["amber"], _database.GetTheme().Accent);
        Assert.Equal(Themes.Light.Background, _database.GetTheme().Background);
    }

    [Fact]
    public void Typing_sepia_picks_the_background()
    {
        AssistantOps.Apply(new AssistantOp(AssistantOpKind.ThemeSet, "sepia"), _database, 0, DateTime.Now);

        Assert.Equal(Themes.Sepia, _database.GetBackground());
        Assert.Equal("gray", _database.GetTheme().Name);
        Assert.Equal(Themes.Sepia, Themes.FindBackground("Sepia please"));
        Assert.Null(Themes.FindBackground("amber"));
        Assert.Null(Themes.FindAccent("light"));
    }

    [Fact]
    public void A_stale_saved_background_falls_back_to_black()
    {
        _database.SetPreference("theme_background", "gone");

        Assert.Equal(Themes.Black, _database.GetBackground());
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
