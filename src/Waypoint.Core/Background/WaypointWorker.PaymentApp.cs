using System.Globalization;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;

namespace Waypoint.Core.Background;

/// <summary>
/// Answers to a payment app card in Discord: Paid me back for a purchase, Money I earned or was given, or Moved my own
/// money, as equal choices. A reply to the card naming a purchase is matched straight away, without sorting, so it can
/// never be read as a note or a task.
/// </summary>
public sealed partial class WaypointWorker
{
    /// <summary>
    /// A purchase button on a payment app card. The purchase's ID follows, then the payment's key after a colon. Cards
    /// sent before keys were added have none, and the card's own ID says which payment.
    /// </summary>
    public const string PaymentAppPick = "repay-pick:";

    /// <summary>Moved my own money (Not a repayment on older cards), with the payment's key after a colon on newer cards.</summary>
    public const string PaymentAppNone = "repay-none";

    /// <summary>Paid me back for a purchase, with the payment's key after it. The card then shows the purchases to pick from.</summary>
    public const string PaymentAppBack = "repay-back:";

    /// <summary>Money I earned or was given, with the payment's key after it.</summary>
    public const string PaymentAppIncome = "repay-income:";

    /// <summary>
    /// The three answers, or once Paid me back was chosen, a button for each purchase it could be for (merchant, day
    /// and what's left) with the other two answers after them. Each carries the payment's key, which is known before
    /// the card is sent, so the buttons work even if Waypoint stopped before the card's ID was saved with the payment.
    /// </summary>
    private static List<CardAction> PaymentAppButtons(string payment, IReadOnlyList<RepaymentCandidate>? candidates)
    {
        var key = WaypointDatabase.RepaymentKey(payment);
        var first = candidates is null
            ? [new CardAction(PaymentAppAnswers.PaidBackChoice, PaymentAppBack + key)]
            : candidates.Select(candidate => new CardAction(WaypointDatabase.Describe(candidate), PaymentAppPick + candidate.ItemId.ToString(CultureInfo.InvariantCulture) + ":" + key));
        return first
            .Append(new CardAction(PaymentAppAnswers.IncomeChoice, PaymentAppIncome + key))
            .Append(new CardAction(PaymentAppAnswers.MovedChoice, PaymentAppNone + ":" + key))
            .ToList();
    }

    private enum PaymentAppPress
    {
        Pick,
        Back,
        Income,
        Moved,
    }

    /// <summary>Which answer a button gives, the purchase it picks if any, and the payment's key if it has one. Null when it isn't one of these.</summary>
    private static (PaymentAppPress Press, long? Picked, string? Key)? ReadPaymentAppButton(string action)
    {
        if (action.StartsWith(PaymentAppPick, StringComparison.Ordinal))
        {
            var parts = action[PaymentAppPick.Length..].Split(':', 2);
            return long.TryParse(parts[0], NumberStyles.None, CultureInfo.InvariantCulture, out var item) ? (PaymentAppPress.Pick, item, parts.Length > 1 ? parts[1] : null) : null;
        }

        if (action.StartsWith(PaymentAppBack, StringComparison.Ordinal))
        {
            return (PaymentAppPress.Back, null, action[PaymentAppBack.Length..]);
        }

        if (action.StartsWith(PaymentAppIncome, StringComparison.Ordinal))
        {
            return (PaymentAppPress.Income, null, action[PaymentAppIncome.Length..]);
        }

        if (action == PaymentAppNone)
        {
            return (PaymentAppPress.Moved, null, null);
        }

        return action.StartsWith(PaymentAppNone + ":", StringComparison.Ordinal) ? (PaymentAppPress.Moved, null, action[(PaymentAppNone.Length + 1)..]) : null;
    }

    /// <summary>
    /// A button on a payment app card, answered the same way as on the Budget page. Null when the button isn't one of
    /// these. Once answered, the card turns gray and says what was done.
    /// </summary>
    private ButtonResult? OnPaymentAppButton(string action, string card)
    {
        if (ReadPaymentAppButton(action) is not { } button)
        {
            return null;
        }

        // Newer cards carry their payment's key. Older ones are known by the card's ID kept with the payment.
        var (press, picked, key) = button;
        if (((key is null ? null : _database.FindRepaymentByKey(key, card)) ?? _database.FindRepaymentForCard(card)) is not { } asked)
        {
            return new ButtonResult(Outcome: "Couldn't tell which payment this card is about. Answer it on the Budget page.");
        }

        if (!asked.Waiting)
        {
            return new ButtonResult(Outcome: PaymentAppAnswers.AlreadyAnswered);
        }

        var payment = asked.Repayment.MessageId;
        if (press == PaymentAppPress.Back)
        {
            var offered = _database.GetRepaymentCandidates(asked.Repayment, WaypointDatabase.MaxCardCandidates);
            var ask = offered.Count > 0
                ? "Which purchases? Pick one below, then another if it paid back more. Or reply with their names, such as \"lunch and groceries\"."
                : "No recent purchase has anything left to pay back. Reply with their names.";
            return new ButtonResult(DiscordText.Notice(BankProfiles.Current.PaymentApp.Name, $"{PaymentAppAnswers.Ask(asked.Repayment)}\n{ask}", CardTone.Attention) with { Actions = PaymentAppButtons(payment, offered) });
        }

        var reply = press switch
        {
            PaymentAppPress.Pick => _database.MatchRepaymentTo(payment, picked!.Value),
            PaymentAppPress.Income => _database.CountRepaymentAsIncome(payment),
            _ => _database.ClearRepaymentById(payment),
        };
        _host.Changed();
        if (_database.GetWaitingRepayments().FirstOrDefault(waiting => waiting.MessageId == payment) is not { } still)
        {
            return new ButtonResult(Outcome: reply.Text);
        }

        // That purchase was paid back meanwhile, so the card is drawn again with what's left to pick.
        var candidates = _database.GetRepaymentCandidates(still, WaypointDatabase.MaxCardCandidates);
        return new ButtonResult(DiscordText.Notice(BankProfiles.Current.PaymentApp.Name, $"{reply.Text}\nPick another purchase, or say what the rest was.", CardTone.Attention) with { Actions = PaymentAppButtons(payment, candidates) });
    }

    /// <summary>Typed replies that mean the money was the person's own, moved. Apostrophes and end marks are taken off first.</summary>
    private static readonly HashSet<string> MovedWords = new(StringComparer.OrdinalIgnoreCase)
    {
        "moved my own money", "my own money", "my money", "moved money", "transfer", "a transfer", "it was a transfer",
        "not a repayment", "not repayment", "no repayment", "wasnt a repayment", "it wasnt a repayment", "isnt a repayment",
        "skip", "skip it", "none", "none of them", "none of these", "neither", "no", "nope", "ignore", "ignore it", "not one",
    };

    /// <summary>Typed replies that mean the money was earned or a gift.</summary>
    private static readonly HashSet<string> IncomeWords = new(StringComparer.OrdinalIgnoreCase)
    {
        "money i earned or was given", "money i earned", "i earned it", "earned", "earned it", "income", "its income", "it was income",
        "a gift", "gift", "it was a gift", "given", "was given", "money i was given", "pay", "work", "for work",
    };

    /// <summary>Whether a typed reply to a payment app card says it was the person's own money, moved.</summary>
    public static bool SaysNotARepayment(string text) => MovedWords.Contains(Plain(text));

    /// <summary>Whether a typed reply to a payment app card says it was earned or given.</summary>
    public static bool SaysIncome(string text) => IncomeWords.Contains(Plain(text));

    private static string Plain(string text) =>
        string.Join(' ', text.Replace("'", "", StringComparison.Ordinal).Replace("’", "", StringComparison.Ordinal)
            .Split(' ', StringSplitOptions.RemoveEmptyEntries)).Trim().TrimEnd('.', '!');

    /// <summary>
    /// Answers the card's payment with what was typed, and says so under the reply. Once it's answered, the card
    /// turns gray like any handled card. A name that isn't found leaves it waiting and lists what it could be.
    /// </summary>
    private void AnswerPaymentAppReply(DiscordMessage message, string card, RepaymentCard asked)
    {
        var payment = asked.Repayment.MessageId;
        OpReply reply;
        if (!asked.Waiting)
        {
            reply = new OpReply(PaymentAppAnswers.AlreadyAnswered);
        }
        else if (SaysNotARepayment(message.Text))
        {
            reply = _database.ClearRepaymentById(payment);
        }
        else if (SaysIncome(message.Text))
        {
            reply = _database.CountRepaymentAsIncome(payment);
        }
        else
        {
            reply = _database.MatchRepaymentNamed(payment, message.Text.Trim(), DateOnly.FromDateTime(_clock()));
        }

        var settled = asked.Waiting && !_database.GetWaitingRepayments().Any(waiting => waiting.MessageId == payment);
        _viewsDirty = true;
        _host.Changed();
        ViewsChanged();
        if (Discord is not { } discord)
        {
            return;
        }

        _ = Tracked(() => discord.ReplyAsync(message.Id, DiscordText.Reply(reply.Text, settled ? CardTone.Finished : CardTone.Attention)), null);
        if (settled)
        {
            _ = Tracked(() => discord.MarkCaptureCardHandledAsync(card, reply.Text), false);
        }
    }
}
