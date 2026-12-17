using System;
using System.Runtime.InteropServices;

namespace Waypoint.App;

/// <summary>What Windows Firewall makes of a phone reaching Waypoint (docs/design/sync-design.md 6.1).</summary>
public enum FirewallFinding
{
    /// <summary>Nothing found in the way, or it couldn't be told.</summary>
    Fine,

    /// <summary>A rule blocks Waypoint on private networks, such as one Windows added when its question was cancelled.</summary>
    Blocked,

    /// <summary>Windows treats the network in use as public, which keeps the phone out.</summary>
    PublicNetwork,
}

/// <summary>Looks at Windows Firewall for this app. Tests use a fake.</summary>
internal interface IFirewallCheck
{
    FirewallFinding Check();
}

/// <summary>
/// Reads Windows Firewall's rules and the profile in use through its own COM object (HNetCfg.FwPolicy2), which any user
/// can read. Nothing is changed: changing a rule needs an administrator, so the help says where to do it.
/// </summary>
internal sealed class WindowsFirewallCheck(string program) : IFirewallCheck
{
    private const int Inbound = 1;
    private const int Block = 0;
    private const int PrivateProfile = 2;
    private const int PublicProfile = 4;

    /// <summary>This app's own exe.</summary>
    public static WindowsFirewallCheck ForThisApp() => new(Environment.ProcessPath ?? "");

    public FirewallFinding Check()
    {
        try
        {
            var type = Type.GetTypeFromProgID("HNetCfg.FwPolicy2");
            if (type is null || Activator.CreateInstance(type) is not { } created)
            {
                return FirewallFinding.Fine;
            }

            dynamic policy = created;
            try
            {
                int current = policy.CurrentProfileTypes;
                foreach (dynamic rule in policy.Rules)
                {
                    string? app = rule.ApplicationName;
                    if (rule.Enabled && rule.Direction == Inbound && rule.Action == Block && (rule.Profiles & PrivateProfile) != 0
                        && app is not null && string.Equals(app, program, StringComparison.OrdinalIgnoreCase))
                    {
                        return FirewallFinding.Blocked;
                    }
                }

                return (current & PublicProfile) != 0 && (current & PrivateProfile) == 0 ? FirewallFinding.PublicNetwork : FirewallFinding.Fine;
            }
            finally
            {
                Marshal.FinalReleaseComObject(created);
            }
        }
        catch (Exception exception) when (exception is COMException or InvalidCastException or Microsoft.CSharp.RuntimeBinder.RuntimeBinderException or UnauthorizedAccessException)
        {
            return FirewallFinding.Fine;
        }
    }
}

/// <summary>Always the same answer, for trial runs and tests.</summary>
internal sealed class FixedFirewall(FirewallFinding finding) : IFirewallCheck
{
    public FirewallFinding Finding { get; set; } = finding;

    public FirewallFinding Check() => Finding;
}
