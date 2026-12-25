using System.Globalization;
using System.Text.Json;
using Waypoint.Core.Background;
using Waypoint.Core.Schedule;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// The Bedtime reminders switch: the cases both phones run too (shared/evening/bedtime-switch-vectors.json), and what
/// settings.json adds on the PC. Made-up shift from home, Tuesday December 8 2026 at 8 AM, so bedtime is 11:15 PM.
/// </summary>
public sealed class BedtimeSwitchTests : IDisposable
{
    private static readonly Lazy<JsonElement> Vectors = new(() =>
        JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shared", "evening", "bedtime-switch-vectors.json"))).RootElement);

    private static readonly DateTime RoutineTime = new(2026, 12, 7, 22, 31, 0);

    /// <summary>settings.json with every reminder's minutes set to nothing.</summary>
    private static readonly BedtimeSettings NothingInFile = new(
        EveningStepMinutes: null, WindDownStepMinutes: null, HeadsUpMinutes: null, SaveSpotMinutes: null, RoutineMinutes: null, WrapUpMinutes: null, BedMinutes: null);

    private readonly TempDatabase _place = new();

    public void Dispose() => _place.Dispose();

    private static BedtimeSchedule Schedule(BedtimeSettings settings) =>
        new(settings, null, day => day == new DateOnly(2026, 12, 8) ? new WorkShift(day, new TimeOnly(8, 0), new TimeOnly(16, 0), 0) : null);

    private BedtimeTask? Reminds(BedtimeSettings file, DateTime now) =>
        new BedtimeReminders(Schedule(_place.Database.GetBedtime(file)), _place.Database).Check(now)?.Task;

    public static TheoryData<string> Cases() => [.. Vectors.Value.GetProperty("cases").EnumerateArray().Select(item => item.GetProperty("name").GetString()!)];

    [Theory]
    [MemberData(nameof(Cases))]
    public void Every_shared_case_gives_the_same_reminders(string name)
    {
        var item = Vectors.Value.GetProperty("cases").EnumerateArray().Single(found => found.GetProperty("name").GetString() == name);
        var now = item.GetProperty("now").GetDateTime();
        if (item.GetProperty("pick").GetString() is { } pick)
        {
            _place.Database.SetPreference("bedtime_reminders", pick);
        }

        if (item.GetProperty("choices") is { ValueKind: JsonValueKind.Object } choices)
        {
            _place.Database.SetPreference("bedtime_choices", choices.GetRawText());
        }

        if (item.GetProperty("snoozed_until").GetString() is { } snoozed)
        {
            _place.Database.BedtimeSnoozedUntil = DateTime.Parse(snoozed, CultureInfo.InvariantCulture);
        }

        var schedule = Schedule(_place.Database.GetBedtime(new BedtimeSettings()));
        Assert.Equal(item.GetProperty("wind_down").GetBoolean(), schedule.GetWindDown(now) is not null);
        Assert.Equal(item.GetProperty("reminds").GetString(), new BedtimeReminders(schedule, _place.Database).Check(now)?.Task.ToString());
        Assert.Equal(item.GetProperty("snooze_says").GetString(), BedtimeRoutine.Snooze(_place.Database, schedule, now).Text);
    }

    [Fact]
    public void A_file_with_no_minutes_stays_off_until_the_switch_is_turned_on()
    {
        Assert.False(_place.Database.GetBedtime(NothingInFile).Reminders);
        Assert.Null(Reminds(NothingInFile, RoutineTime));

        // Steps ticked in Settings before the file was emptied, as turning sync on writes them, don't bring any back.
        _place.Database.SetBedtimeChoices(new BedtimeChoices(EveningStep: true, WindDownStep: true));
        Assert.Null(Reminds(NothingInFile, RoutineTime));

        _place.Database.SetBedtimeReminders(true);
        Assert.Equal(BedtimeTask.Routine, Reminds(NothingInFile, RoutineTime));
        Assert.Equal(new BedtimeSettings(), _place.Database.GetBedtime(NothingInFile));

        _place.Database.SetBedtimeReminders(false);
        Assert.Null(Reminds(NothingInFile, new DateTime(2026, 12, 7, 23, 16, 0)));
    }

    [Fact]
    public void Turned_on_a_step_turned_off_in_Settings_and_one_time_set_to_nothing_stay_off()
    {
        _place.Database.SetBedtimeReminders(true);
        _place.Database.SetBedtimeChoices(new BedtimeChoices(EveningStep: false));
        Assert.Null(_place.Database.GetBedtime(NothingInFile).EveningStepMinutes);

        var settings = _place.Database.GetBedtime(new BedtimeSettings(HeadsUpMinutes: null, WrapUpMinutes: 20));
        Assert.Null(settings.HeadsUpMinutes);
        Assert.Equal(20, settings.WrapUpMinutes);
    }

    [Fact]
    public void Off_ends_late_night_check_ins_too()
    {
        var late = new DateTime(2026, 12, 7, 23, 50, 0);
        var file = new BedtimeSettings(LateCheckIns: true);
        Assert.NotNull(LateCheckIns.Window(Schedule(_place.Database.GetBedtime(file)), late));

        _place.Database.SetBedtimeReminders(false);
        Assert.Null(LateCheckIns.Window(Schedule(_place.Database.GetBedtime(file)), late));
    }

    [Fact]
    public void A_file_with_no_minutes_turns_the_phones_off_once_sync_is_on_and_never_undoes_a_pick()
    {
        // A file with its usual times has nothing to say: the phones start out on.
        SyncSettingsCopy.Copy(_place.Database, new BedtimeSettings());
        Assert.Null(_place.Database.GetBedtimeReminders());

        // Not while sync is off, so the file is still the only place it's said.
        SyncSettingsCopy.CopyRemindersOff(_place.Database, NothingInFile);
        Assert.Null(_place.Database.GetBedtimeReminders());

        _place.Database.TurnSyncOn(new string('a', 32), DateTimeOffset.UtcNow);
        SyncSettingsCopy.CopyRemindersOff(_place.Database, NothingInFile);
        Assert.False(_place.Database.GetBedtimeReminders());

        _place.Database.SetBedtimeReminders(true);
        SyncSettingsCopy.CopyRemindersOff(_place.Database, NothingInFile);
        Assert.True(_place.Database.GetBedtimeReminders());
    }

    [Fact]
    public void Minutes_put_back_in_the_file_turn_bedtime_on_again_when_the_app_wrote_the_off()
    {
        _place.Database.TurnSyncOn(new string('a', 32), DateTimeOffset.UtcNow);
        SyncSettingsCopy.CopyRemindersOff(_place.Database, NothingInFile);
        Assert.False(_place.Database.GetBedtimeReminders());
        Assert.Null(Reminds(NothingInFile, RoutineTime));

        // Another start with the file still empty changes nothing.
        SyncSettingsCopy.CopyRemindersOff(_place.Database, NothingInFile);
        Assert.False(_place.Database.GetBedtimeReminders());

        // The minutes are back: the switch is as if never picked, here and on the phones, and the file is followed.
        SyncSettingsCopy.CopyRemindersOff(_place.Database, new BedtimeSettings());
        Assert.Null(_place.Database.GetBedtimeReminders());
        Assert.Equal("", _place.Database.GetPreference(BedtimeSwitch.PreferenceKey));
        Assert.Equal(BedtimeTask.Routine, Reminds(new BedtimeSettings(), RoutineTime));

        // And emptied again, off again.
        SyncSettingsCopy.CopyRemindersOff(_place.Database, NothingInFile);
        Assert.False(_place.Database.GetBedtimeReminders());
    }

    [Theory]
    [InlineData("settings")]
    [InlineData("phone, off again")]
    [InlineData("phone, on then off")]
    public void Minutes_put_back_in_the_file_never_undo_an_off_the_user_picked(string picked)
    {
        _place.Database.TurnSyncOn(new string('a', 32), DateTimeOffset.UtcNow);
        SyncSettingsCopy.CopyRemindersOff(_place.Database, NothingInFile);
        Assert.False(_place.Database.GetBedtimeReminders());

        // The user's own off, in Settings here or written by a sync from a phone, which goes straight to the table.
        if (picked == "settings")
        {
            _place.Database.SetBedtimeReminders(false);
        }
        else
        {
            using var connection = new Microsoft.Data.Sqlite.SqliteConnection($"Data Source={_place.Path_}");
            connection.Open();
            using var command = connection.CreateCommand();
            command.CommandText = (picked.Contains("on then", StringComparison.Ordinal) ? "INSERT OR REPLACE INTO preferences (key, value) VALUES ('bedtime_reminders', 'on');" : "")
                + "INSERT OR REPLACE INTO preferences (key, value) VALUES ('bedtime_reminders', 'off');";
            command.ExecuteNonQuery();
        }

        SyncSettingsCopy.CopyRemindersOff(_place.Database, new BedtimeSettings());

        Assert.False(_place.Database.GetBedtimeReminders());
        Assert.Null(Reminds(new BedtimeSettings(), RoutineTime));
    }

    [Fact]
    public void Turning_sync_on_with_a_file_with_no_minutes_writes_off()
    {
        SyncSettingsCopy.Copy(_place.Database, NothingInFile);

        Assert.False(_place.Database.GetBedtimeReminders());
    }
}
