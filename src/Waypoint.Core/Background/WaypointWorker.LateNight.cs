using System.Globalization;
using Waypoint.Core.Discord;
using Waypoint.Core.Schedule;

namespace Waypoint.Core.Background;

/// <summary>
/// Late-night check-ins, past bedtime on nights with a wind-down, while the PC is still in use: a card on this PC, or
/// on Discord when it's connected. Buttons:
/// Done for each wind-down step still unchecked, Save my spot and stop, Stop at..., and Not tonight. Every Discord button
/// carries the night it was sent for, so an old card can't change another night.
/// </summary>
public sealed partial class WaypointWorker
{
    /// <summary>The check-in buttons. The night follows as yyyyMMdd, and a Stop at pick adds the time as HHmm on that date or the next.</summary>
    public const string LateSaveAndStop = "late-save:";
    public const string LateStopAt = "late-stop-at:";
    public const string LateStopAtPick = "late-stop-pick:";
    public const string LateNotTonight = "late-not-tonight:";
    public const string LateWindDownStepDone = "late-done:";
    public const string LateEveningStepDone = "late-evening-step:";

    private const string NightFormat = "yyyyMMdd";
    private const string PickedTimeFormat = "yyyyMMddHHmm";

    /// <summary>What the PC's idle time comes from, if anything.</summary>
    public IUserIdle? UserIdle { get; }

    /// <summary>Clears any check-in times saved for a night that's over, such as at app exit.</summary>
    public void ForgetLateNight() => _lateCheckIns.Forget(_clock());

    /// <summary>
    /// The check-in due now, if any. <see cref="CheckAlerts"/> only comes here once this copy is the one that alerts, so
    /// without Discord it shows on this PC.
    /// </summary>
    private void CheckLateNight()
    {
        var now = _clock();
        if (_lateCheckIns.Check(now) is not { } checkIn)
        {
            return;
        }

        if (Discord is null)
        {
            _host.ShowLateNight(LateNightPrompt(checkIn));
            _host.Changed();
            return;
        }

        var (headline, text, actions) = LateNightCard(checkIn);
        _ = NotifyAsync(headline, text, actions: actions, saveSpot: checkIn.StopTime, feedback: Capture.Feedback.LateNight);
        _host.Changed();
    }

    private LateNightPrompt LateNightPrompt(LateCheckIn checkIn)
    {
        var unmarked = _lateCheckIns.Unmarked(_database.GetRoutineMarks(checkIn.Plan.Morning));
        var (headline, text) = _lateCheckIns.Describe(checkIn, unmarked);
        return new LateNightPrompt(checkIn.Plan.Morning, checkIn.StopTime, headline, text, unmarked);
    }

    /// <summary>Whether a PC card for this night still has anything to do: only while that night goes on.</summary>
    public bool LateNightIsCurrent(DateOnly morning) => _lateCheckIns.IsCurrent(morning, _clock());

    /// <summary>A wind-down step's Done on the PC card: the card as it is after that, or null once the night is over.</summary>
    public LateNightPrompt? LateNightStepDone(DateOnly morning, string step)
    {
        var now = _clock();
        if (LateCheckIns.Window(BedtimeSchedule, now) is not { } plan || plan.Morning != morning)
        {
            return null;
        }

        BedtimeRoutine.Mark(_database, BedtimeSchedule, step, true, now);
        _host.Changed();
        return LateNightPrompt(new LateCheckIn(plan, now));
    }

    /// <summary>Not tonight, and Save my spot and stop, on the PC card. Says what happened.</summary>
    public string StopLateNight(DateOnly morning)
    {
        var said = _lateCheckIns.StopTonight(morning, _clock());
        _host.Changed();
        return said;
    }

    /// <summary>In 30 minutes on the PC card: the next one comes 30 minutes from now.</summary>
    public void LateNightLater(DateOnly morning) => _lateCheckIns.Later(morning, _clock());

    /// <summary>The times Stop at offers on the PC card, from now.</summary>
    public IReadOnlyList<DateTime> LateNightStopChoices() => LateCheckIns.StopAtChoices(_clock());

    /// <summary>A time picked with Stop at on the PC card. Says what happened.</summary>
    public string StopLateNightAt(DateOnly morning, DateTime at) => _lateCheckIns.StopAt(morning, at, _clock());

    /// <summary>A check-in's lines and buttons, with the wind-down steps first while they're unchecked.</summary>
    private (string Headline, string Text, IReadOnlyList<CardAction> Actions) LateNightCard(LateCheckIn checkIn)
    {
        var night = Night(checkIn.Plan.Morning);
        var unmarked = _lateCheckIns.Unmarked(_database.GetRoutineMarks(checkIn.Plan.Morning));
        var (headline, text) = _lateCheckIns.Describe(checkIn, unmarked);
        var actions = new List<CardAction>();
        var settings = BedtimeSchedule.Settings;
        if (unmarked.Contains(settings.EveningStepLabel()))
        {
            actions.Add(new CardAction(DoneLabel(settings.EveningStepLabel()), LateEveningStepDone + night));
        }

        if (unmarked.Contains(settings.WindDownStepLabel()))
        {
            actions.Add(new CardAction(DoneLabel(settings.WindDownStepLabel()), LateWindDownStepDone + night));
        }

        if (!checkIn.StopTime)
        {
            actions.Add(new CardAction(LateCheckIns.SaveAndStop, LateSaveAndStop + night));
            actions.Add(new CardAction(LateCheckIns.StopAtLabel, LateStopAt + night, ButtonRole.Other));
            actions.Add(new CardAction(LateCheckIns.NotTonight, LateNotTonight + night, ButtonRole.Skip));
        }

        return (headline, text, actions);
    }

    /// <summary>Save my spot and stop ends that night's check-ins, then the bridge opens the Save my spot form.</summary>
    private bool OpensSpotFormForLateNight(string action)
    {
        if (TakeNight(action, LateSaveAndStop) is not { } morning || !_lateCheckIns.IsCurrent(morning, _clock()))
        {
            return false;
        }

        _lateCheckIns.StopTonight(morning, _clock());
        _host.Changed();
        return true;
    }

    /// <summary>A check-in's buttons, or null for any other button. A press after its night's window says it has run out.</summary>
    private ButtonResult? OnLateNightButton(string action)
    {
        var now = _clock();
        if (TakeNight(action, LateSaveAndStop) is { } toSave)
        {
            // Only reached without the form, so the session going now is saved as it is.
            if (!_lateCheckIns.IsCurrent(toSave, now))
            {
                return new ButtonResult(Outcome: LateCheckIns.RunOut);
            }

            var stopped = _lateCheckIns.StopTonight(toSave, now);
            return _database.GetActiveSession(now)?.TaskTitle is { } title
                ? new ButtonResult(Outcome: $"{_database.SaveSpotByHand(title, null, null, null, null, now).Text} {stopped}")
                : new ButtonResult(Outcome: stopped);
        }

        if (TakeNight(action, LateNotTonight) is { } notTonight)
        {
            return new ButtonResult(Outcome: _lateCheckIns.StopTonight(notTonight, now));
        }

        if (TakeNight(action, LateStopAt) is { } stopAtNight)
        {
            if (!_lateCheckIns.IsCurrent(stopAtNight, now))
            {
                return new ButtonResult(Outcome: LateCheckIns.RunOut);
            }

            var night = Night(stopAtNight);
            var picks = LateCheckIns.StopAtChoices(now)
                .Select(at => new CardAction(LateCheckIns.Clock(at), $"{LateStopAtPick}{night}:{at.ToString(PickedTimeFormat, CultureInfo.InvariantCulture)}", ButtonRole.Other))
                .Append(new CardAction(LateCheckIns.NotTonight, LateNotTonight + night, ButtonRole.Skip))
                .ToArray();
            return new ButtonResult(DiscordText.Reply("Stop at what time?") with { Actions = picks });
        }

        if (action.StartsWith(LateStopAtPick, StringComparison.Ordinal))
        {
            var parts = action[LateStopAtPick.Length..].Split(':');
            return parts.Length == 2
                && DateOnly.TryParseExact(parts[0], NightFormat, CultureInfo.InvariantCulture, DateTimeStyles.None, out var pickNight)
                && DateTime.TryParseExact(parts[1], PickedTimeFormat, CultureInfo.InvariantCulture, DateTimeStyles.None, out var at)
                    ? new ButtonResult(Outcome: _lateCheckIns.StopAt(pickNight, at, now))
                    : new ButtonResult(Outcome: LateCheckIns.RunOut);
        }

        var step = TakeNight(action, LateEveningStepDone) is { } eveningNight ? (Night: eveningNight, Step: BedtimeSchedule.Settings.EveningStepLabel())
            : TakeNight(action, LateWindDownStepDone) is { } windDownNight ? (Night: windDownNight, Step: BedtimeSchedule.Settings.WindDownStepLabel())
            : ((DateOnly Night, string Step)?)null;
        if (step is { } mark)
        {
            return MarkFromCheckIn(mark.Night, mark.Step, now);
        }

        return null;
    }

    /// <summary>A wind-down step's Done, marked the same way as the routine card. The card is drawn again without it.</summary>
    private ButtonResult MarkFromCheckIn(DateOnly morning, string step, DateTime now)
    {
        if (!_lateCheckIns.IsCurrent(morning, now))
        {
            return new ButtonResult(Outcome: LateCheckIns.RunOut);
        }

        var reply = BedtimeRoutine.Mark(_database, BedtimeSchedule, step, true, now);
        _host.Changed();
        if (LateCheckIns.Window(BedtimeSchedule, now) is not { } plan || _database.WasSent(morning, BedtimeTask.LateCheckIns))
        {
            return new ButtonResult(Outcome: reply.Text);
        }

        var (headline, text, actions) = LateNightCard(new LateCheckIn(plan, now));
        return new ButtonResult(DiscordText.Notice(headline, $"{reply.Text}\n{text}") with { Actions = actions, FeedbackFeature = Capture.Feedback.LateNight });
    }

    /// <summary>A wind-down step's button, such as "Done: Stretch".</summary>
    public static string DoneLabel(string step) => $"Done: {step}";

    private static string Night(DateOnly morning) => morning.ToString(NightFormat, CultureInfo.InvariantCulture);

    private static DateOnly? TakeNight(string action, string prefix) =>
        action.StartsWith(prefix, StringComparison.Ordinal)
        && DateOnly.TryParseExact(action[prefix.Length..], NightFormat, CultureInfo.InvariantCulture, DateTimeStyles.None, out var morning)
            ? morning
            : null;
}
