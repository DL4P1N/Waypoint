namespace Waypoint.Core.Schedule;

/// <summary>
/// The Bedtime reminders switch in Settings, on the PC and both phones. It's a synced preference of its own rather than
/// a field of <c>bedtime_choices</c>, which an app from before the switch rewrites whole and would drop it from. Off
/// means no bedtime stage, snooze or late-night check-in anywhere.
/// </summary>
public static class BedtimeSwitch
{
    /// <summary>The phones keep it under the same key (BedtimeSwitch.kt).</summary>
    public const string PreferenceKey = "bedtime_reminders";

    public const string OffReply = "Bedtime reminders are off. Turn them on in Settings, Bedtime.";

    private const string On = "on";
    private const string Off = "off";

    private static readonly BedtimeSettings Defaults = new();

    /// <summary>What was picked, or null when nothing was, or the value is one no version writes.</summary>
    public static bool? Read(string? stored) => stored switch
    {
        On => true,
        Off => false,
        _ => null,
    };

    public static string Write(bool on) => on ? On : Off;

    /// <summary>
    /// The bedtime in use: settings.json, with the Settings page's choices and this switch on top. Until the switch is
    /// picked, a file with every reminder's minutes set to nothing means off, whatever steps are ticked. Turning it on
    /// brings back the usual times for a file like that, so the switch always does something.
    /// </summary>
    public static BedtimeSettings Apply(bool? picked, BedtimeChoices choices, BedtimeSettings file)
    {
        var settings = choices.ApplyTo(file);
        var allOff = NothingSet(file);
        if (allOff)
        {
            // The steps keep their own ticks in Settings while everything is off, so they come back as they were left.
            settings = settings with
            {
                EveningStepMinutes = choices.EveningStep == false ? null : Defaults.EveningStepMinutes,
                WindDownStepMinutes = choices.WindDownStep == false ? null : Defaults.WindDownStepMinutes,
            };
        }

        if (picked != true)
        {
            return settings with { Reminders = picked is null && settings.Reminders && !allOff && !NothingSet(settings) };
        }

        return !NoStages(file) ? settings with { Reminders = true } : settings with
        {
            Reminders = true,
            HeadsUpMinutes = Defaults.HeadsUpMinutes,
            SaveSpotMinutes = Defaults.SaveSpotMinutes,
            RoutineMinutes = Defaults.RoutineMinutes,
            WrapUpMinutes = Defaults.WrapUpMinutes,
            BedMinutes = Defaults.BedMinutes,
        };
    }

    private static bool NoStages(BedtimeSettings settings) =>
        settings is { HeadsUpMinutes: null, SaveSpotMinutes: null, RoutineMinutes: null, WrapUpMinutes: null, BedMinutes: null };

    /// <summary>Whether every reminder's minutes are set to nothing.</summary>
    public static bool NothingSet(BedtimeSettings settings) =>
        NoStages(settings) && settings is { EveningStepMinutes: null, WindDownStepMinutes: null };
}
