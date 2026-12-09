using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace Waypoint.Core.Sync.Net;

/// <summary>Where this PC can be reached, for the QR and the member list: home network addresses first, then Tailscale.</summary>
public static class SyncAddresses
{
    public static IReadOnlyList<string> Current()
    {
        var found = new List<IPAddress>();
        try
        {
            foreach (var network in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (network.OperationalStatus != OperationalStatus.Up || network.NetworkInterfaceType == NetworkInterfaceType.Loopback)
                {
                    continue;
                }

                found.AddRange(network.GetIPProperties().UnicastAddresses.Select(unicast => unicast.Address)
                    .Where(address => address.AddressFamily == AddressFamily.InterNetwork));
            }
        }
        catch (NetworkInformationException)
        {
        }

        return Order(found);
    }

    /// <summary>Private home addresses (10/8, 172.16/12, 192.168/16), then Tailscale's 100.64/10. Nothing else.</summary>
    public static IReadOnlyList<string> Order(IEnumerable<IPAddress> addresses)
    {
        var list = addresses.Distinct().ToList();
        return list.Where(IsHome).Concat(list.Where(IsTailscale)).Select(address => address.ToString()).ToList();
    }

    public static bool IsHome(IPAddress address)
    {
        var b = address.GetAddressBytes();
        return b.Length == 4 && (b[0] == 10 || (b[0] == 172 && b[1] is >= 16 and <= 31) || (b[0] == 192 && b[1] == 168));
    }

    public static bool IsTailscale(IPAddress address)
    {
        var b = address.GetAddressBytes();
        return b.Length == 4 && b[0] == 100 && b[1] is >= 64 and <= 127;
    }
}
