using System.Globalization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Capture;

/// <summary>An answer on a dose's card. Took it keeps the time, Not now brings it back once, and Skip lets the day go.</summary>
public enum DoseAnswer
{
    Took,
    NotNow,
    Skip,
}

/// <summary>One time a dose was marked taken. DueOn is the day of the reminder it answered.</summary>
public sealed record DoseTaken(DateOnly DueOn, DateTime TakenAt);

/// <summary>A dose reminder and the times it was marked taken in the last month, newest first.</summary>
public sealed record DoseRecord(StoredItem Item, IReadOnlyList<DoseTaken> Taken);

/// <summary>What Took it came to. Recorded is false when that day was already marked, so nothing was kept twice.</summary>
public sealed record DoseReply(string Text, bool Recorded);

/// <summary>"Did I take my meds?" read locally. Subject is what was asked about, and AsksWhen is "when did I last take it?".</summary>
public sealed record DoseQuestion(string Subject, bool AsksWhen);

/// <summary>
/// Doses are repeating reminders for taking medicine. Only the times Took it was pressed are kept, for a month, so
/// "did I take it?" can be answered. Answers only say what was marked. They never suggest taking one, and nothing
/// counts missed days.
/// </summary>
public static partial class Doses
{
    /// <summary>How long taken times are kept.</summary>
    public const int KeepDays = 30;

    /// <summary>
    /// How long after a dose went by untaken a Took it with no day given still counts for it, while the next one is
    /// still ahead, such as last night's 10 PM dose marked just after midnight.
    /// </summary>
    public static readonly TimeSpan LateTakeWindow = TimeSpan.FromHours(6);

    /// <summary>
    /// How long before a dose due tomorrow a Took it with no day given already counts for it, such as a 12:30 AM dose
    /// taken at 11:50 PM. The same length as <see cref="LateTakeWindow"/>.
    /// </summary>
    public static readonly TimeSpan EarlyTakeWindow = LateTakeWindow;

    /// <summary>
    /// The day a dose's reminder is for when it carries none of its own: the dose's day, except for the one Not now
    /// brings back (<paramref name="followUp"/>) when it goes off before the dose's time. Less than
    /// <see cref="EarlyTakeWindow"/> before, it's still for that dose: it came from a reminder set ahead of it, such as
    /// an hour before, and a Took it then would count for it anyway. Any earlier, the dose has moved on since Not now was
    /// pressed, so it's for the dose whose time had last come by then: Not now at 11:53 PM comes back at 12:03 AM for the
    /// night it was set, and one pressed at 10 PM on a phone whose day this PC's midnight had already ended comes back at
    /// 10:10 PM for that same day. Only a reminder that came by sync has no day of its own, since sync doesn't carry it.
    /// The phones' Doses.cardDay.
    /// </summary>
    public static DateOnly CardDay(DateOnly day, TimeOnly? time, bool followUp, DateTime at) =>
        !followUp || time is not { } clock || at >= day.ToDateTime(clock) || day.ToDateTime(clock) - at < EarlyTakeWindow
            ? day
            : DateOnly.FromDateTime(at).AddDays(TimeOnly.FromDateTime(at) < clock ? -1 : 0);

    /// <summary>
    /// Whether Not now on a card for <paramref name="day"/> still brings it back once the dose has moved on from that
    /// day: the day isn't over here, or its time went by less than <see cref="LateTakeWindow"/> ago, as long as a Took it
    /// with no day of its own would still count for it. Not now on last night's 10 PM card at 12:05 AM comes back at
    /// 12:15 AM; the next afternoon it doesn't. The phones' Doses.comesBack.
    /// </summary>
    public static bool ComesBack(DateOnly day, TimeOnly? time, DateTime now) =>
        day >= DateOnly.FromDateTime(now) || (time is { } clock && now - day.ToDateTime(clock) < LateTakeWindow);

    /// <summary>Said after a mark kept for another dose, when today's own has none.</summary>
    public const string TodayNotMarked = "Today's isn't marked.";

    public const string NoneYet = "No reminders are marked as doses yet, so there are no times to go by.";

    private static readonly HashSet<string> Generic = new(StringComparer.OrdinalIgnoreCase)
    {
        "it", "them", "everything", "med", "meds", "medicine", "medicines", "medication", "medications",
        "pill", "pills", "dose", "doses", "tablet", "tablets",
    };

    /// <summary>The question in <paramref name="text"/>, or null when it isn't one about taking something.</summary>
    public static DoseQuestion? ParseQuestion(string text)
    {
        var trimmed = text.Trim().TrimEnd('?', '.', '!', ' ');
        var match = Question().Match(trimmed);
        if (!match.Success)
        {
            return null;
        }

        var subject = match.Groups["what"].Value.Trim();
        for (var before = ""; before != subject;)
        {
            before = subject;
            subject = Trailing().Replace(subject, "").Trim();
            subject = Leading().Replace(subject, "").Trim();
        }

        return subject.Length == 0 ? null : new DoseQuestion(subject, match.Groups["when"].Success);
    }

    /// <summary>Whether the question names no dose in particular, such as "my meds", so it's about all of them.</summary>
    public static bool IsGeneric(string subject) => Generic.Contains(subject.Trim());

    /// <summary>The doses a question is about: all of them for "my meds", otherwise the ones whose names match it best.</summary>
    public static IReadOnlyList<DoseRecord> Matching(IReadOnlyList<DoseRecord> doses, string subject)
    {
        if (IsGeneric(subject))
        {
            return doses;
        }

        // Whole words, so "did I take out the trash?" can't match a "Workout supplement".
        var words = SearchIndex.Words(subject);
        var scored = doses
            .Select(dose => (Dose: dose, Score: words.Count(word => SearchIndex.Words(dose.Item.Title).Contains(word, StringComparer.OrdinalIgnoreCase))))
            .Where(hit => hit.Score > 0)
            .ToList();
        var best = scored.Count == 0 ? 0 : scored.Max(hit => hit.Score);
        return scored.Where(hit => hit.Score == best).Select(hit => hit.Dose).ToList();
    }

    /// <summary>
    /// The local answer to a did-I-take-it question, or null when <paramref name="text"/> isn't one, or names
    /// something that isn't a dose (such as "did I take out the trash?"), which is left for the sorter.
    /// </summary>
    public static string? Reply(string text, IReadOnlyList<DoseRecord> doses, DateTime now)
    {
        if (ParseQuestion(text) is not { } question)
        {
            return null;
        }

        if (doses.Count == 0)
        {
            return IsGeneric(question.Subject) ? NoneYet : null;
        }

        var matching = Matching(doses, question.Subject);
        return matching.Count switch
        {
            0 => null,
            1 => Answer(matching[0], question.AsksWhen, now),
            _ => string.Join("\n", matching.Select(dose => $"{dose.Item.Title}: {Answer(dose, question.AsksWhen, now)}")),
        };
    }

    /// <summary>
    /// "Yes, at 8:12 AM today." or "Not marked today. Last marked yesterday at 8:05 AM." Only what was marked.
    /// <para>
    /// A mark is kept for the day of the dose it answered, which isn't always the day it was made: last night's dose
    /// can be marked after midnight, one due just after midnight can be taken before it, and a card can be answered
    /// the next day. So:
    /// </para>
    /// <list type="bullet">
    /// <item>Just after midnight (<see cref="AskedNight"/>) the question is still about last night's dose, and a mark for it is a Yes.</item>
    /// <item>Late in the evening before a dose due just after midnight (<see cref="NightAhead"/>) a mark for that one is
    /// a Yes. Without one, a mark for today's isn't answered Yes, since the question may be about the one coming:
    /// "Marked at 12:35 AM today. Tomorrow's 12:30 AM dose isn't marked."</item>
    /// <item>A mark made on another day than its dose says which dose it was for: "Yes, at 12:20 AM today, for yesterday's dose."</item>
    /// <item>A mark made today is never answered with "Not marked today". When it was for an earlier dose and the
    /// question is about today's, it comes first: "Marked at 12:20 AM today, for yesterday's dose. Today's isn't marked."</item>
    /// <item>A dose that isn't due today (<see cref="DueToday"/>), such as one taken every other day or once a week, is
    /// never called not marked: "Not due today. Last marked yesterday at 9:10 AM. Next is due tomorrow at 9:00 AM."</item>
    /// </list>
    /// The phone's Doses.answer says the same, and tests/vectors/dose-questions.json and dose-marks.json hold both to it.
    /// </summary>
    public static string Answer(DoseRecord dose, bool asksWhen, DateTime now)
    {
        var today = DateOnly.FromDateTime(now);
        var latest = dose.Taken.MaxBy(taken => taken.TakenAt);
        var none = $"Nothing marked in the last {KeepDays} days.";
        if (asksWhen)
        {
            return latest is null ? none : $"Last marked {When(latest.TakenAt, now)} at {Time(latest.TakenAt)}{ForDose(latest, now)}.";
        }

        var time = dose.Item.DueAt is { } due ? TimeOnly.FromDateTime(due.DateTime) : (TimeOnly?)null;
        var todays = dose.Taken.FirstOrDefault(taken => taken.DueOn == today);
        if (NightAhead(time, now) is { } tomorrow)
        {
            if (dose.Taken.FirstOrDefault(taken => taken.DueOn == tomorrow) is { } early)
            {
                return Yes(early, now);
            }

            if (todays is not null && NextDay(dose.Item, today) == tomorrow)
            {
                return $"Marked at {Time(todays.TakenAt)} {When(todays.TakenAt, now)}{ForDose(todays, now)}. {NextNotMarked(time!.Value)}";
            }
        }

        var asked = todays ?? (AskedNight(time, now) is { } night ? dose.Taken.FirstOrDefault(taken => taken.DueOn == night) : null);
        if (asked is not null)
        {
            return Yes(asked, now);
        }

        // One that isn't due today has nothing unmarked: it says so, and when the next one is.
        var next = DueToday(dose.Item, today) ? null : NextDue(dose.Item, now);
        if (latest is null)
        {
            return next is null ? $"Not marked today. {none}" : $"Not due today. {none} {next}";
        }

        if (DateOnly.FromDateTime(latest.TakenAt) == today)
        {
            return $"Marked at {Time(latest.TakenAt)} today{ForDose(latest, now)}. {next ?? TodayNotMarked}";
        }

        var last = $"Last marked {When(latest.TakenAt, now)} at {Time(latest.TakenAt)}{ForDose(latest, now)}.";
        return next is null ? $"Not marked today. {last}" : $"Not due today. {last} {next}";
    }

    /// <summary>
    /// Whether the dose has one today: it's still waiting on today's or an earlier one, or today is one of its days and
    /// it has already moved on (taken, skipped). Every other day and weekly doses have days with none.
    /// </summary>
    public static bool DueToday(StoredItem item, DateOnly today) =>
        item is not { DueDate: { } due, Recurs: { } recurs } || due <= today || recurs.Falls(due, today);

    /// <summary>"Next is due tomorrow at 9:00 AM." or "Next is due on Dec 12." for a dose waiting on a later day.</summary>
    private static string? NextDue(StoredItem item, DateTime now)
    {
        if (item.DueDate is not { } due)
        {
            return null;
        }

        var day = due.DayNumber - DateOnly.FromDateTime(now).DayNumber == 1 ? "tomorrow" : "on " + due.ToString("MMM d", CultureInfo.InvariantCulture);
        return item.DueAt is { } at ? $"Next is due {day} at {Time(at.DateTime)}." : $"Next is due {day}.";
    }

    private static string Yes(DoseTaken taken, DateTime now) => $"Yes, at {Time(taken.TakenAt)} {When(taken.TakenAt, now)}{ForDose(taken, now)}.";

    /// <summary>
    /// Yesterday, while a question asked just after midnight is still about last night's dose: its time of day went by
    /// less than <see cref="LateTakeWindow"/> ago and today's is still ahead. Someone asking at 12:30 AM about a 10 PM
    /// dose means the one from two and a half hours ago, not tonight's. Null otherwise, and for a dose with no time
    /// of day.
    /// </summary>
    public static DateOnly? AskedNight(TimeOnly? doseTime, DateTime now)
    {
        if (doseTime is not { } time)
        {
            return null;
        }

        var today = DateOnly.FromDateTime(now);
        if (today.ToDateTime(time) <= now)
        {
            return null;
        }

        var yesterday = today.AddDays(-1);
        return now - yesterday.ToDateTime(time) < LateTakeWindow ? yesterday : null;
    }

    /// <summary>
    /// Tomorrow, while a dose due just after midnight is less than <see cref="EarlyTakeWindow"/> ahead: at 11:50 PM a
    /// 12:30 AM dose is the one in 40 minutes, not the one from 23 hours ago. Null otherwise, and for a dose with no
    /// time of day. Whether tomorrow has a dose at all is for the caller to check (<see cref="NextDay"/>).
    /// </summary>
    public static DateOnly? NightAhead(TimeOnly? doseTime, DateTime now)
    {
        if (doseTime is not { } time)
        {
            return null;
        }

        var tomorrow = DateOnly.FromDateTime(now).AddDays(1);
        return tomorrow.ToDateTime(time) - now < EarlyTakeWindow ? tomorrow : null;
    }

    /// <summary>
    /// The day of the dose's next one after <paramref name="today"/>: its own day while that is still ahead, else the
    /// one that follows by its schedule, counted from <paramref name="usual"/> when it was moved for once.
    /// </summary>
    public static DateOnly? NextDay(StoredItem item, DateOnly today, DateOnly? usual = null) =>
        item is not { DueDate: { } due, Recurs: { } recurs } ? null : due > today ? due : recurs.Next(usual ?? due, today);

    /// <summary>", for yesterday's dose" after the time of a mark made on another day than the dose it answered. Empty otherwise.</summary>
    private static string ForDose(DoseTaken taken, DateTime now)
    {
        if (taken.DueOn == DateOnly.FromDateTime(taken.TakenAt))
        {
            return "";
        }

        var day = (DateOnly.FromDateTime(now).DayNumber - taken.DueOn.DayNumber) switch
        {
            -1 => "tomorrow's",
            0 => "today's",
            1 => "yesterday's",
            > 1 and < 7 => taken.DueOn.ToString("dddd", CultureInfo.InvariantCulture) + "'s",
            _ => "the " + taken.DueOn.ToString("MMM d", CultureInfo.InvariantCulture),
        };
        return $", for {day} dose";
    }

    /// <summary>
    /// "Vitamin D: marked taken at 8:12 AM." When it's kept for another day's dose than the day it's pressed on, it
    /// says which: "..., for tomorrow's dose." or "..., for yesterday's dose."
    /// </summary>
    public static string Marked(string title, DateTime at, DateOnly? dueOn = null) =>
        $"{title}: marked taken at {Time(at)}{(dueOn is { } day ? ForDose(new DoseTaken(day, at), at) : "")}.";

    /// <summary>
    /// A card for today's dose answered late in the evening, with one due just after midnight still open: which was
    /// marked, and that the one coming isn't.
    /// </summary>
    public static string MarkedBeforeNext(string title, DateTime at, TimeOnly doseTime) =>
        $"{title}: marked taken at {Time(at)}, for today's dose. {NextNotMarked(doseTime)}";

    /// <summary>"Tomorrow's 12:30 AM dose isn't marked."</summary>
    public static string NextNotMarked(TimeOnly doseTime) => $"Tomorrow's {doseTime.ToString("h:mm tt", CultureInfo.InvariantCulture)} dose isn't marked.";

    /// <summary>
    /// "Already marked taken at 8:12 AM." Said instead of keeping the same day twice. A mark made on another day than
    /// its dose says which dose it was for: "Already marked taken at 11:50 PM, for tomorrow's dose."
    /// </summary>
    public static string AlreadyTaken(DoseTaken taken, DateTime now)
    {
        var day = When(taken.TakenAt, now);
        return $"Already marked taken {(day == "today" ? "" : day + " ")}at {Time(taken.TakenAt)}{ForDose(taken, now)}.";
    }

    /// <summary>"today", "yesterday", "on Monday" within a week, or "on Nov 9".</summary>
    public static string When(DateTime at, DateTime now) =>
        (DateOnly.FromDateTime(now).DayNumber - DateOnly.FromDateTime(at).DayNumber) switch
        {
            0 => "today",
            1 => "yesterday",
            > 1 and < 7 => "on " + at.ToString("dddd", CultureInfo.InvariantCulture),
            _ => "on " + at.ToString("MMM d", CultureInfo.InvariantCulture),
        };

    public static string Time(DateTime at) => at.ToString("h:mm tt", CultureInfo.InvariantCulture);

    [GeneratedRegex(@"^(?:(?<when>when)\s+(?:did|have)\s+i\s+(?:last\s+)?|(?:did|have|had)\s+i\s+(?:already\s+|actually\s+)?)(?:take|taken|took)\s+(?<what>.+?)(?:\s+last)?$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Question();

    [GeneratedRegex(@"\s+(?:today|yet|already|this morning|this afternoon|this evening|tonight)$", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Trailing();

    [GeneratedRegex(@"^(?:all of my|all my|my|the|a|an)\s+", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex Leading();
}
