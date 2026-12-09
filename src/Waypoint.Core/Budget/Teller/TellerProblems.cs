using System.Net;

namespace Waypoint.Core.Budget.Teller;

/// <summary>What kind of trouble bank sync ran into, which decides what the person is asked to do.</summary>
public enum TellerProblemKind
{
    /// <summary>The bank wants the person to log in again, so the link needs Link again.</summary>
    LinkAgain,

    /// <summary>Teller turned down the certificate: revoked, from another account, or not the one Teller expects.</summary>
    Certificate,

    /// <summary>Teller couldn't be reached at all.</summary>
    Offline,

    /// <summary>Teller asked Waypoint to slow down.</summary>
    Busy,

    /// <summary>The bank behind Teller isn't answering.</summary>
    BankDown,

    /// <summary>The free development account has used all 100 bank logins it gets.</summary>
    LoginLimit,

    /// <summary>The account is closed at the bank.</summary>
    Closed,

    Other,
}

/// <summary>A problem from Teller, with its kind and Teller's own code. The message never holds a token or a key.</summary>
public sealed class TellerException(TellerProblemKind kind, string? code, string message, Exception? inner = null) : Exception(message, inner)
{
    public TellerProblemKind Kind { get; } = kind;

    /// <summary>Teller's error code, such as enrollment.disconnected.user_action.mfa_required, or null.</summary>
    public string? Code { get; } = code;
}

/// <summary>Sorts Teller's answers into kinds, and says each one plainly.</summary>
public static class TellerProblems
{
    /// <summary>How many bank logins a free Teller development account can make, ever.</summary>
    public const int DevelopmentLoginLimit = 100;

    public static TellerProblemKind Classify(HttpStatusCode status, string? code, string? message)
    {
        var text = $"{code} {message}";
        if (code is not null && code.StartsWith("enrollment.disconnected", StringComparison.OrdinalIgnoreCase))
        {
            return TellerProblemKind.LinkAgain;
        }

        if (text.Contains("certificate", StringComparison.OrdinalIgnoreCase))
        {
            return TellerProblemKind.Certificate;
        }

        if (text.Contains("enrollment limit", StringComparison.OrdinalIgnoreCase) || text.Contains("enrollment_limit", StringComparison.OrdinalIgnoreCase))
        {
            return TellerProblemKind.LoginLimit;
        }

        return status switch
        {
            // An access token that's missing, revoked, or no longer known means the bank has to be linked again.
            HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden => TellerProblemKind.LinkAgain,
            HttpStatusCode.Gone => TellerProblemKind.Closed,
            HttpStatusCode.TooManyRequests => TellerProblemKind.Busy,
            HttpStatusCode.BadGateway or HttpStatusCode.ServiceUnavailable or HttpStatusCode.GatewayTimeout => TellerProblemKind.BankDown,
            _ => TellerProblemKind.Other,
        };
    }

    /// <summary>One or two plain sentences for a problem with one bank, ending in a period.</summary>
    public static string Describe(TellerProblemKind kind, string? code, string bank) => kind switch
    {
        TellerProblemKind.LinkAgain => LinkAgain(code, bank),
        TellerProblemKind.Certificate => CertificateTurnedDown,
        TellerProblemKind.Offline => Offline,
        TellerProblemKind.Busy => "Teller asked Waypoint to slow down. It tries again later.",
        TellerProblemKind.BankDown => $"{bank} isn't answering right now. Waypoint tries again later.",
        TellerProblemKind.LoginLimit => LoginLimitReached,
        TellerProblemKind.Closed => $"{bank} says an account is closed, so it's skipped.",
        _ => $"Something went wrong reading {bank}. Waypoint tries again later.",
    };

    public const string Offline = "Couldn't reach Teller. Waypoint tries again once you're back online.";

    public const string CertificateTurnedDown =
        "Teller didn't take your certificate. It may have been revoked, or it's from another Teller account. Pick your newest teller.zip again, or make a new certificate in the Teller dashboard.";

    public const string LoginLimitReached =
        "Your Teller account has used all 100 bank logins it gets for free. Link again still works for banks that are already linked.";

    private static string LinkAgain(string? code, string bank) => code?.ToLowerInvariant() switch
    {
        "enrollment.disconnected.user_action.mfa_required" => $"{bank} wants a security code. Choose Link again to enter it.",
        "enrollment.disconnected.credentials_invalid" => $"{bank} says the password changed. Choose Link again to log in.",
        "enrollment.disconnected.account_locked" => $"{bank} has locked the account. Unlock it on the bank's site, then choose Link again.",
        "enrollment.disconnected.user_action.web_login_required" => $"{bank} wants you to log in on its own site first. Then choose Link again.",
        "enrollment.disconnected.user_action.captcha_required" => $"{bank} wants you to prove you're a person. Choose Link again.",
        "enrollment.disconnected.user_action.contact_information_required" => $"{bank} wants you to update your contact details on its site. Then choose Link again.",
        "enrollment.disconnected.enrollment_inactive" => $"{bank} stopped the link after a while without use. Choose Link again.",
        _ => $"{bank} needs you to log in again. Choose Link again.",
    };
}
