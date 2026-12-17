using System.Net;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// After 10 failed logins in a minute from one address, that address waits a minute (docs/design/sync-design.md 2.1): its
/// connections are closed at once. A wrong key, an unknown device and a refused pairing code count. A connection that
/// ends before saying anything doesn't, such as a phone learning the certificate for a typed code.
/// </summary>
public sealed class LoginWaits(TimeProvider time)
{
    public const int FailuresAllowed = 10;
    public static readonly TimeSpan Window = TimeSpan.FromMinutes(1);
    public static readonly TimeSpan Wait = TimeSpan.FromMinutes(1);

    private readonly object _gate = new();
    private readonly Dictionary<IPAddress, Queue<DateTimeOffset>> _failures = [];
    private readonly Dictionary<IPAddress, DateTimeOffset> _waiting = [];

    public bool IsWaiting(IPAddress address)
    {
        lock (_gate)
        {
            if (_waiting.TryGetValue(address, out var until))
            {
                if (time.GetUtcNow() < until)
                {
                    return true;
                }

                _waiting.Remove(address);
            }

            return false;
        }
    }

    public void Failed(IPAddress address)
    {
        lock (_gate)
        {
            var now = time.GetUtcNow();
            if (!_failures.TryGetValue(address, out var times))
            {
                _failures[address] = times = new Queue<DateTimeOffset>();
            }

            times.Enqueue(now);
            while (times.Count > 0 && now - times.Peek() >= Window)
            {
                times.Dequeue();
            }

            if (times.Count >= FailuresAllowed)
            {
                _waiting[address] = now + Wait;
                times.Clear();
            }

            // Old addresses don't pile up.
            foreach (var stale in _failures.Where(pair => pair.Value.Count == 0 || now - pair.Value.Last() >= Window).Select(pair => pair.Key).ToList())
            {
                _failures.Remove(stale);
            }
        }
    }
}
