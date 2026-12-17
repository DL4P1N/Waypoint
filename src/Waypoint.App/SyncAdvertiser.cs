using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Runtime.InteropServices;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App;

/// <summary>What a phone finds on the home network: the service's instance name, port and TXT values.</summary>
internal sealed record SyncAdvert(string Instance, int Port, IReadOnlyList<KeyValuePair<string, string>> Text)
{
    public const string Service = "_waypoint-sync._tcp";

    /// <summary>
    /// "Waypoint 3f2a", never the PC's or the user's name. TXT v=1, g= the group's hash so a phone finds its own PC
    /// among several, and t= while a typed code is live (docs/design/sync-design.md 2.2).
    /// </summary>
    public static SyncAdvert For(SyncIdentity identity, int port, string? typedFind)
    {
        var group = Base64Url.Decode(identity.Group) ?? [];
        var text = new List<KeyValuePair<string, string>> { new("v", "1"), new("g", SyncCrypto.GroupHash(group)) };
        if (!string.IsNullOrEmpty(typedFind))
        {
            text.Add(new("t", typedFind));
        }

        return new SyncAdvert($"Waypoint {identity.Device[..4]}", port, text);
    }
}

/// <summary>Says on the home network that this PC is there for its phones, or stops saying it.</summary>
internal interface ISyncAdvertiser : IDisposable
{
    /// <summary>Starts, or changes what's said. Returns false when Windows wouldn't take it.</summary>
    bool Advertise(SyncAdvert advert);

    void Stop();
}

/// <summary>For trial runs and tests: says nothing, and remembers what it was asked.</summary>
internal sealed class SilentAdvertiser : ISyncAdvertiser
{
    public SyncAdvert? Current { get; private set; }

    public bool Advertise(SyncAdvert advert)
    {
        Current = advert;
        return true;
    }

    public void Stop() => Current = null;

    public void Dispose() => Stop();
}

/// <summary>
/// mDNS through Windows' own responder (DnsServiceRegister in dnsapi.dll, Windows 10 and later), so no package or
/// extra service is needed. A changed advert is taken back and registered again.
/// </summary>
internal sealed class DnsServiceAdvertiser : ISyncAdvertiser
{
    private const uint RequestVersion1 = 1;
    private const int RequestPending = 9506;

    private readonly object _gate = new();
    private readonly RegisterComplete _callback;
    private Registration? _current;
    private readonly List<(IntPtr Request, IntPtr Instance)> _retired = [];

    public DnsServiceAdvertiser(Action<string>? log = null)
    {
        Log = log ?? (_ => { });
        _callback = (status, _, instance) =>
        {
            if (status != 0)
            {
                Log($"mDNS registration finished with {status}.");
            }

            if (instance != IntPtr.Zero)
            {
                DnsServiceFreeInstance(instance);
            }
        };
    }

    private Action<string> Log { get; }

    public bool Advertise(SyncAdvert advert)
    {
        lock (_gate)
        {
            if (_current?.Advert == advert)
            {
                return true;
            }

            StopLocked();
            try
            {
                _current = Register(advert);
                return _current is not null;
            }
            catch (Exception exception) when (exception is DllNotFoundException or EntryPointNotFoundException)
            {
                Log($"mDNS isn't available here: {exception.Message}");
                return false;
            }
        }
    }

    public void Stop()
    {
        lock (_gate)
        {
            StopLocked();
        }
    }

    public void Dispose()
    {
        lock (_gate)
        {
            StopLocked();
            foreach (var (request, instance) in _retired)
            {
                Marshal.FreeHGlobal(request);
                DnsServiceFreeInstance(instance);
            }

            _retired.Clear();
        }
    }

    private Registration? Register(SyncAdvert advert)
    {
        var keys = advert.Text.Select(pair => pair.Key).ToArray();
        var values = advert.Text.Select(pair => pair.Value).ToArray();
        var host = $"{Environment.MachineName}.local";
        var address = Ipv4Address();
        var addressBox = IntPtr.Zero;
        if (address is not null)
        {
            addressBox = Marshal.AllocHGlobal(sizeof(uint));
            Marshal.WriteInt32(addressBox, BitConverter.ToInt32(address.GetAddressBytes()));
        }

        try
        {
            var instance = DnsServiceConstructInstance(
                $"{advert.Instance}.{SyncAdvert.Service}.local", host, addressBox, IntPtr.Zero, (ushort)advert.Port, 0, 0, (uint)keys.Length, keys, values);
            if (instance == IntPtr.Zero)
            {
                Log("mDNS couldn't make the service record.");
                return null;
            }

            var request = new RegisterRequest
            {
                Version = RequestVersion1,
                InterfaceIndex = 0,
                ServiceInstance = instance,
                Complete = Marshal.GetFunctionPointerForDelegate(_callback),
            };
            // Kept in place until it's taken back, since Windows works from it after this call returns.
            var held = Marshal.AllocHGlobal(Marshal.SizeOf<RegisterRequest>());
            Marshal.StructureToPtr(request, held, false);
            var status = DnsServiceRegister(held, IntPtr.Zero);
            if (status != RequestPending)
            {
                Log($"mDNS registration was turned down with {status}.");
                Marshal.FreeHGlobal(held);
                DnsServiceFreeInstance(instance);
                return null;
            }

            return new Registration(advert, held, instance);
        }
        finally
        {
            if (addressBox != IntPtr.Zero)
            {
                Marshal.FreeHGlobal(addressBox);
            }
        }
    }

    private void StopLocked()
    {
        if (_current is not { } current)
        {
            return;
        }

        _current = null;
        try
        {
            DnsServiceDeRegister(current.Request, IntPtr.Zero);
        }
        catch (Exception exception) when (exception is DllNotFoundException or EntryPointNotFoundException)
        {
        }

        // Taking it back may finish later, so what Windows works from is kept until Waypoint closes. It's a few
        // bytes for each change of advert.
        _retired.Add((current.Request, current.Instance));
    }

    /// <summary>The PC's home network address, for the record's A entry. Null leaves it to Windows.</summary>
    private static IPAddress? Ipv4Address() =>
        SyncAddresses.Current().Select(IPAddress.Parse).FirstOrDefault(SyncAddresses.IsHome);

    private sealed record Registration(SyncAdvert Advert, IntPtr Request, IntPtr Instance);

    [UnmanagedFunctionPointer(CallingConvention.Winapi)]
    private delegate void RegisterComplete(uint status, IntPtr context, IntPtr instance);

    [StructLayout(LayoutKind.Sequential)]
    private struct RegisterRequest
    {
        public uint Version;
        public uint InterfaceIndex;
        public IntPtr ServiceInstance;
        public IntPtr Complete;
        public IntPtr Context;
        public IntPtr Credentials;
        public int UnicastEnabled;
    }

    [DllImport("dnsapi.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr DnsServiceConstructInstance(
        string serviceName,
        string hostName,
        IntPtr ip4,
        IntPtr ip6,
        ushort port,
        ushort priority,
        ushort weight,
        uint propertiesCount,
        [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] keys,
        [MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] values);

    [DllImport("dnsapi.dll")]
    private static extern void DnsServiceFreeInstance(IntPtr instance);

    [DllImport("dnsapi.dll")]
    private static extern int DnsServiceRegister(IntPtr request, IntPtr cancel);

    [DllImport("dnsapi.dll")]
    private static extern int DnsServiceDeRegister(IntPtr request, IntPtr cancel);
}
