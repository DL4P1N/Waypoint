using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;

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

        await outlook.PollAsync();
        _host.Changed();
        return outlook.LastError is { } error ? $"Couldn't read email: {error}" : "Checked email for replies.";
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
