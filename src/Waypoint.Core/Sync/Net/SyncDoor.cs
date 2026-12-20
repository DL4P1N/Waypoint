using System.Net;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// Who is connected to the listener (docs/design/sync-design.md 2.1). A connection waits in a pool of its own until its first
/// message is in, and takes one of the few session slots only once it has logged in, so connections that say nothing
/// can't keep a paired phone out. The pool never turns a newcomer away: when it's full, or one address has its share, the
/// oldest waiting connection of the address with the most gives up its place. So idle connections only push out each
/// other, and a slow phone, with one connection of its own, is the last to lose its place.
/// </summary>
internal sealed class SyncDoor(SyncListenerOptions options)
{
    private readonly object _gate = new();

    /// <summary>Oldest first.</summary>
    private readonly List<Visit> _waiting = [];
    private readonly List<Visit> _loggedIn = [];

    /// <summary>One connection. <see cref="Cancel"/> ends it, and belongs to the door: <see cref="Leave"/> disposes it.</summary>
    internal sealed class Visit(IPAddress address, CancellationTokenSource cancel)
    {
        public IPAddress Address { get; } = address;
        public CancellationTokenSource Cancel { get; } = cancel;
        public string? Device { get; set; }

        /// <summary>Its device was removed while it was logged in.</summary>
        public bool Removed { get; set; }
    }

    public int Waiting
    {
        get
        {
            lock (_gate)
            {
                return _waiting.Count;
            }
        }
    }

    public int LoggedIn
    {
        get
        {
            lock (_gate)
            {
                return _loggedIn.Count;
            }
        }
    }

    /// <summary>A new connection starts to wait, in place of an older one when there's no room.</summary>
    public Visit Enter(IPAddress address, CancellationToken stopping)
    {
        var visit = new Visit(address, CancellationTokenSource.CreateLinkedTokenSource(stopping));
        lock (_gate)
        {
            var givesUp = _waiting.Count(other => other.Address.Equals(address)) >= options.MaxWaitingPerAddress
                ? _waiting.First(other => other.Address.Equals(address))
                : _waiting.Count >= options.MaxWaiting
                    ? _waiting.GroupBy(other => other.Address).MaxBy(group => group.Count())!.First()
                    : null;
            if (givesUp is not null)
            {
                _waiting.Remove(givesUp);
                End(givesUp);
            }

            _waiting.Add(visit);
        }

        return visit;
    }

    /// <summary>The connection's first message is in. False when it had already given up its place.</summary>
    public bool Received(Visit visit)
    {
        lock (_gate)
        {
            return _waiting.Remove(visit);
        }
    }

    /// <summary>The connection logged in as <paramref name="device"/>. False when every session slot is taken.</summary>
    public bool LogIn(Visit visit, string device)
    {
        lock (_gate)
        {
            if (_loggedIn.Count >= options.MaxSessions)
            {
                return false;
            }

            visit.Device = device;
            _loggedIn.Add(visit);
            return true;
        }
    }

    /// <summary>Ends every session <paramref name="device"/> has open.</summary>
    public void End(string device)
    {
        lock (_gate)
        {
            foreach (var visit in _loggedIn.Where(visit => visit.Device == device))
            {
                visit.Removed = true;
                End(visit);
            }
        }
    }

    /// <summary>The connection is over, however it ended.</summary>
    public void Leave(Visit visit)
    {
        lock (_gate)
        {
            _waiting.Remove(visit);
            _loggedIn.Remove(visit);
            visit.Cancel.Dispose();
        }
    }

    /// <summary>Cancelled under the lock, so never after <see cref="Leave"/>, with what that wakes run on another thread.</summary>
    private static void End(Visit visit) => _ = visit.Cancel.CancelAsync();
}
