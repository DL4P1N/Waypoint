using System.Globalization;
using System.Text.RegularExpressions;

namespace Waypoint.Core.Capture;

/// <summary>
/// An item that's waiting on someone else, such as a reply from a professor. It stays out of the picks
/// until its follow-up day, or until a reply from them shows up in email.
/// </summary>
public sealed record WaitingItem(
    long ItemId,
    string Title,
    string Who,
    string? Topic,
    DateTime Since,
    DateOnly FollowUpOn,
    string? Email = null,
    DateTime? RepliedAt = null,
    string? ReplyFrom = null,
    string? ReplySubject = null)
{
    /// <summary>Its follow-up day came, or they wrote back, so it's worth seeing again.</summary>
    public bool IsDue(DateOnly today) => RepliedAt is not null || FollowUpOn <= today;
}

/// <summary>The short replies to a follow-up nudge, which work offline the same way session words do.</summary>
public enum WaitingWord
{
    StillWaiting,
    Draft,
}

/// <summary>The fixed rules for waiting items: when to check back, what the nudge says, and the draft it offers.</summary>
public static partial class WaitingOn
{
    public const int DefaultFollowUpDays = 3;

    /// <summary>The one nudge comes mid-morning, when an email is easy to send.</summary>
    public static readonly TimeOnly NudgeTime = new(10, 0);

    private static readonly HashSet<string> Titles = new(StringComparer.OrdinalIgnoreCase)
    {
        "prof", "professor", "dr", "mr", "mrs", "ms", "mx", "the", "my", "a", "an", "from", "to", "on", "at", "of", "and",
        "jr", "sr", "ii", "iii", "phd", "md",
    };

    /// <summary>Words any office's or company's mail carries, so one of them alone says nothing about who wrote.</summary>
    private static readonly HashSet<string> Generic = new(StringComparer.OrdinalIgnoreCase)
    {
        "support", "help", "helpdesk", "desk", "service", "services", "customer", "care", "office", "team", "aid", "billing", "sales", "info",
        "admin", "contact", "department", "dept", "center", "centre", "group", "company", "bank", "card", "store", "shop", "school", "university",
        "college", "student", "students", "financial", "finance", "account", "accounts", "payment", "payments", "order", "orders", "returns",
        "noreply", "reply", "mail", "email", "news", "newsletter", "notification", "notifications", "alerts", "update", "updates",
        "someone", "somebody", "person", "people", "boss", "manager", "advisor", "adviser",
    };

    private static readonly string[] StillWords = ["still waiting", "still waiting on it", "still waiting on them", "no reply yet", "nothing yet"];
    private static readonly string[] DraftWords = ["draft follow up", "draft a follow up", "follow up draft", "draft the follow up", "write a follow up", "draft it"];

    /// <summary>A few days on, moved to Monday when that lands on a weekend, since that's when people answer.</summary>
    public static DateOnly DefaultFollowUp(DateOnly from)
    {
        var day = from.AddDays(DefaultFollowUpDays);
        return day.DayOfWeek switch
        {
            DayOfWeek.Saturday => day.AddDays(2),
            DayOfWeek.Sunday => day.AddDays(1),
            _ => day,
        };
    }

    /// <summary>A date the user gave, unless it's already gone by, in which case the usual few days.</summary>
    public static DateOnly FollowUpOr(DateOnly? asked, DateOnly today) =>
        asked is { } date && date > today ? date : DefaultFollowUp(today);

    public static string TitleFor(string who, string? topic) =>
        string.IsNullOrWhiteSpace(topic) ? $"Hear back from {who.Trim()}" : $"Hear back from {who.Trim()} about {topic.Trim()}";

    /// <summary>What the wait is about, from a title like "Hear back from Prof. Quill about the extension".</summary>
    public static string? TopicOf(string title)
    {
        var at = title.LastIndexOf(" about ", StringComparison.OrdinalIgnoreCase);
        var topic = at >= 0 ? title[(at + " about ".Length)..].Trim().TrimEnd('.') : null;
        return string.IsNullOrWhiteSpace(topic) ? null : topic;
    }

    public static string NudgeMessage(WaitingItem waiting) =>
        $"Follow up with {waiting.Who}? Say \"still waiting\" to check again in a few days, or \"draft follow up\" for a short note.";

    /// <summary>What Follow up and "draft follow up" answer with: the note to copy, and nothing sent.</summary>
    public static string DraftReply(WaitingItem waiting) =>
        $"Here's a follow-up for {waiting.Who} to copy into an email:\n\n{Draft(waiting)}";

    public static string ReplyMessage(string who, string subject) =>
        string.IsNullOrWhiteSpace(subject)
            ? $"{who} wrote back. Mark this done if that settles it."
            : $"{who} wrote back: \"{subject.Trim()}\". Mark this done if that settles it.";

    /// <summary>
    /// A short, polite follow-up to copy into an email. It's only ever text: nothing here sends anything.
    /// </summary>
    public static string Draft(WaitingItem waiting)
    {
        var topic = waiting.Topic ?? TopicOf(waiting.Title);
        var about = topic is null ? "" : $" about {LowerFirst(topic)}";
        var when = waiting.Since.ToString("dddd, MMMM d", CultureInfo.InvariantCulture);
        return $"""
            {Greeting(waiting.Who)}

            I wanted to follow up on my message from {when}{about}. When you have a moment, could you let me know where things stand?

            Thank you,
            """;
    }

    /// <summary>"Hi Prof. Quill," for a name, and "Hello," for an office like HR or something vague like "my professor".</summary>
    public static string Greeting(string who)
    {
        var name = who.Trim();
        var letters = name.Where(char.IsLetter).ToList();
        var isName = letters.Count > 0 && char.IsUpper(name[0]) && !(letters.All(char.IsUpper) && letters.Count <= 4);
        return isName ? $"Hi {name}," : "Hello,";
    }

    /// <summary>
    /// Whether an email could be their reply. The address they gave matches outright, and only that one. Otherwise it
    /// goes by name, leaving out titles like "Prof.": one name has to be a whole word of the sender's name or the front
    /// of their address, and a first and last name both have to be there. "Dana from HR" is Dana, and "Dana or Sam" is
    /// either of them. A word any office uses, like "support", isn't enough on its own.
    /// </summary>
    public static bool IsReplyFrom(WaitingItem waiting, string address, string? name)
    {
        if (waiting.Email is { Length: > 0 } email)
        {
            return string.Equals(email.Trim(), address.Trim(), StringComparison.OrdinalIgnoreCase);
        }

        var at = address.IndexOf('@');
        var front = at < 0 ? address : address[..at];
        var sender = Words(name ?? "").Concat(Words(front)).ToHashSet(StringComparer.OrdinalIgnoreCase);
        var domain = at < 0 ? [] : Words(address[(at + 1)..]).SkipLast(1).ToHashSet(StringComparer.OrdinalIgnoreCase);
        return EitherPattern().Split(waiting.Who).Any(who => Carries(who, sender, domain, front));
    }

    private static bool Carries(string who, HashSet<string> sender, HashSet<string> domain, string front)
    {
        // Where someone is, as in "Dana from HR", isn't part of their name, unless that's all there is to go by.
        var names = Telling(PlacePattern().Split(who)[0]);
        if (names.Count == 0)
        {
            names = Telling(who);
        }

        if (names.Count == 0)
        {
            var generic = NameWords(who).ToList();
            return generic.Count > 1 && generic.All(sender.Contains);
        }

        if (names.Count == 1)
        {
            return sender.Contains(names[0]);
        }

        // The first and last names. The address can carry them run together, or one of them as the domain.
        var (first, last) = (names[0], names[^1]);
        var letters = string.Concat(front.Where(char.IsLetter));
        return sender.Contains(first) && (sender.Contains(last) || domain.Contains(last))
            || sender.Contains(last) && domain.Contains(first)
            || letters.Equals(first + last, StringComparison.OrdinalIgnoreCase)
            || letters.Equals(last + first, StringComparison.OrdinalIgnoreCase);
    }

    private static List<string> Telling(string who) => NameWords(who).Where(word => !Generic.Contains(word)).ToList();

    /// <summary>An out-of-office note or another reply sent by a machine, going by how its subject starts.</summary>
    public static bool IsAutomatic(string subject) => AutomaticPattern().IsMatch(subject);

    /// <summary>
    /// Whether an email is worth telling the user about: the first one matched to a wait, or one that looks more like
    /// the reply than the one already found by name. One from the address they gave needs nothing better.
    /// </summary>
    public static bool IsBetterReply(WaitingItem waiting, string subject) =>
        waiting.RepliedAt is null
        || waiting.Email is not { Length: > 0 } && Likeness(waiting, subject) > Likeness(waiting, waiting.ReplySubject ?? "");

    /// <summary>How much a subject looks like the reply: naming what the wait is about says the most, then answering something at all.</summary>
    private static int Likeness(WaitingItem waiting, string subject)
    {
        var who = NameWords(waiting.Who).ToHashSet(StringComparer.OrdinalIgnoreCase);
        var topic = Words(waiting.Topic ?? TopicOf(waiting.Title) ?? "").Where(word => word.Length > 3 && !who.Contains(word) && !Generic.Contains(word));
        var said = Words(subject).ToHashSet(StringComparer.OrdinalIgnoreCase);
        return (topic.Any(said.Contains) ? 2 : 0) + (subject.TrimStart().StartsWith("re:", StringComparison.OrdinalIgnoreCase) ? 1 : 0);
    }

    public static WaitingWord? ParseWord(string text)
    {
        var clean = string.Join(' ', Words(text.Replace("-", " ")).Select(word => word.ToLowerInvariant()));
        return StillWords.Contains(clean) ? WaitingWord.StillWaiting
            : DraftWords.Contains(clean) ? WaitingWord.Draft
            : null;
    }

    /// <summary>One line per item, for "what am I waiting on".</summary>
    public static string Describe(IReadOnlyList<WaitingItem> waiting, DateOnly today)
    {
        if (waiting.Count == 0)
        {
            return "You're not waiting on anyone right now.";
        }

        var lines = waiting.OrderBy(item => item.FollowUpOn).Select(item => item.RepliedAt is not null
            ? $"{item.Title}: {item.Who} wrote back."
            : item.FollowUpOn <= today ? $"{item.Title}: time to follow up."
            : $"{item.Title}: follow up {When(item.FollowUpOn, today)}.");
        return string.Join("\n", lines.Prepend("Waiting on:"));
    }

    /// <summary>"today", "tomorrow", or the day's name, to sit in the middle of a sentence.</summary>
    public static string When(DateOnly day, DateOnly today) => (day.DayNumber - today.DayNumber) switch
    {
        <= 0 => "today",
        1 => "tomorrow",
        _ => ItemGroups.DayLabel(day, today),
    };

    private static IEnumerable<string> NameWords(string who) =>
        Words(who).Where(word => word.Length >= 2 && !Titles.Contains(word));

    private static IEnumerable<string> Words(string text) =>
        WordPattern().Matches(text).Select(match => match.Value);

    private static string LowerFirst(string text) =>
        text.Length > 1 && char.IsUpper(text[0]) && char.IsLower(text[1]) ? char.ToLowerInvariant(text[0]) + text[1..] : text;

    [GeneratedRegex(@"[\p{L}\p{N}']+")]
    private static partial Regex WordPattern();

    [GeneratedRegex(@"\s+(?:and|or)\s+|\s*[&/]\s*", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex EitherPattern();

    [GeneratedRegex(@"\s+(?:from|at|in|with)\s+|\s*\(", RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex PlacePattern();

    [GeneratedRegex(
        @"^\W*(?:auto(?:matic|mated)?[\s-]?(?:reply|response)\b|auto:|out of (?:the )?office\b|ooo\b|automatische antwort\b|r[eé]ponse automatique\b|respuesta autom[aá]tica\b|risposta automatica\b|resposta autom[aá]tica\b|automatisch antwoord\b)",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex AutomaticPattern();
}
