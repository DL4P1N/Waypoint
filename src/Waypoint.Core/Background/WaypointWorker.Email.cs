using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Email;

namespace Waypoint.Core.Background;

/// <summary>Email replies, and asking in Discord what payment app money was.</summary>
public sealed partial class WaypointWorker
{
    /// <summary>
    /// Payment app money from further back than this isn't asked about in Discord, so the first bank file or bank sync
    /// doesn't bring a pile of cards. It's still asked about on the Budget page.
    /// </summary>
    private const int AskInDiscordDays = 14;

    private int _askingAboutMoney;

    /// <summary>
    /// Notices email replies, once email is set up, and asks in Discord about payment app money that came in. The
    /// timer runs either way.
    /// </summary>
    public Task PollEmailAsync() => Tracked(PollEmailOnceAsync);

    private async Task PollEmailOnceAsync()
    {
        await AskAboutPaymentAppMoneyAsync();
        if (Outlook is not { } outlook)
        {
            return;
        }

        await outlook.PollAsync();
        _host.Changed();
    }

    /// <summary>The same read as the timer's, for when it's asked for in Ask.</summary>
    public Task<string> CheckEmailNowAsync() => Tracked(CheckEmailOnceAsync, "Waypoint is stopping, so email wasn't checked this time.");

    private async Task<string> CheckEmailOnceAsync()
    {
        if (Outlook is not { } outlook)
        {
            return "Email isn't set up yet. Add its app ID on the Settings page.";
        }

        var check = await outlook.CheckAsync();
        _host.Changed();
        return check.Outcome switch
        {
            MailCheckOutcome.NotSignedIn => "Email isn't signed in, so nothing was checked. Choose Connect email in the tray menu to sign in.",
            MailCheckOutcome.SignInEnded => "Microsoft ended the sign-in, so nothing was checked. Choose Connect email in the tray menu to sign in again.",
            MailCheckOutcome.AlreadyChecking => "Email is being checked right now. A reply shows on To do once it's found.",
            MailCheckOutcome.Failed => $"Couldn't read email: {outlook.LastError}",
            _ when check.More => "Checked some of your new email for replies. There's a lot of it, so the rest is read over the next few minutes.",
            _ when outlook.LastError is { } problem => $"Checked email for replies. {problem}",
            _ => "Checked email for replies.",
        };
    }

    /// <summary>
    /// Signs in to the mailbox and says how it went. <paramref name="showCode"/> shows the code and opens Microsoft's
    /// page once there is one.
    /// </summary>
    public async Task<string> ConnectEmailAsync(Action<DeviceCode> showCode)
    {
        if (Outlook is not { } outlook)
        {
            return "Email isn't set up yet. Add its app ID on the Settings page first.";
        }

        try
        {
            var code = await outlook.BeginSignInAsync();
            showCode(code);
            return await outlook.FinishSignInAsync(code) ? EmailConnected : "That sign-in didn't finish. Try Connect email again.";
        }
        catch (EmailSignInException refused)
        {
            // Microsoft turned the app down, so trying again changes nothing: say what it said.
            return $"Couldn't connect email. {refused.Message}";
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            return $"Couldn't connect email. {PlainProblem.Report(exception)} Try Connect email again in a moment.";
        }
    }

    public const string EmailConnected = "Email connected.";

    /// <summary>Signs this PC out of the mailbox, and says what that did.</summary>
    public async Task<string> DisconnectEmailAsync()
    {
        if (Outlook is not { HasSignIn: true } outlook)
        {
            return "Email isn't connected.";
        }

        try
        {
            await outlook.DisconnectAsync();
        }
        catch (Exception exception) when (exception is not OutOfMemoryException)
        {
            return $"Couldn't disconnect email. {PlainProblem.Report(exception)} Try again in a moment.";
        }

        _host.Changed();
        return "Email disconnected. The saved sign-in is gone from this PC, and email isn't read anymore. Replies already noticed stay on your list.";
    }

    /// <summary>
    /// One Discord card for each payment app payment that came in lately and hasn't been asked about, wherever it was
    /// read: bank sync, a bank file here, or the phone. The card's ID is kept with the payment, so a reply to it or a
    /// button on it is about that payment. Only one round runs at a time, so a card is never sent twice.
    /// </summary>
    public async Task AskAboutPaymentAppMoneyAsync()
    {
        if (Discord is null || Interlocked.Exchange(ref _askingAboutMoney, 1) == 1)
        {
            return;
        }

        try
        {
            var since = DateOnly.FromDateTime(_clock()).AddDays(-AskInDiscordDays);
            foreach (var money in _database.GetUnaskedRepayments(since))
            {
                var card = await SendNoticeAsync(BankProfiles.Current.PaymentApp.Name, PaymentAppAnswers.Ask(money), CardTone.Attention, toCaptureChannel: true, actions: PaymentAppButtons(money.MessageId, null));
                if (card is null)
                {
                    return;
                }

                _database.SetRepaymentCard(money.MessageId, card);
            }
        }
        finally
        {
            Volatile.Write(ref _askingAboutMoney, 0);
        }
    }
}
