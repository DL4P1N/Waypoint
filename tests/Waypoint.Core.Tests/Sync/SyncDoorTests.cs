using System.Net;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>Who keeps a place when connections that never log in pile up (docs/design/sync-design.md 2.1).</summary>
public sealed class SyncDoorTests
{
    private static readonly SyncListenerOptions Small = new() { MaxSessions = 1, MaxWaiting = 5, MaxWaitingPerAddress = 2 };

    private static IPAddress Address(int last) => IPAddress.Parse($"192.168.1.{last}");

    private static bool Over(SyncDoor.Visit visit) => visit.Cancel.IsCancellationRequested;

    [Fact]
    public void One_address_only_pushes_out_its_own_oldest()
    {
        var door = new SyncDoor(Small);
        var slow = door.Enter(Address(10), default);
        var idle = Enumerable.Range(0, 20).Select(_ => door.Enter(Address(66), default)).ToList();

        Assert.False(Over(slow));
        Assert.All(idle.Take(18), visit => Assert.True(Over(visit)));
        Assert.All(idle.Skip(18), visit => Assert.False(Over(visit)));
        Assert.Equal(3, door.Waiting);
        Assert.True(door.Received(slow));
        Assert.False(door.Received(idle[0]));
    }

    [Fact]
    public void A_full_pool_takes_the_place_of_the_address_with_the_most()
    {
        var door = new SyncDoor(Small);
        var slow = door.Enter(Address(10), default);
        var idle = new[] { 66, 66, 67, 67 }.Select(last => door.Enter(Address(last), default)).ToList();
        var next = door.Enter(Address(11), default);

        Assert.True(Over(idle[0]));
        Assert.False(Over(slow));
        Assert.False(Over(next));
        Assert.Equal(5, door.Waiting);
    }

    [Fact]
    public void Waiting_takes_no_session_slot_and_a_session_frees_its_own()
    {
        var door = new SyncDoor(Small);
        var first = door.Enter(Address(10), default);
        var second = door.Enter(Address(11), default);
        Assert.True(door.Received(first) && door.LogIn(first, "a"));
        Assert.True(door.Received(second));
        Assert.False(door.LogIn(second, "b"));

        door.End("b");
        Assert.False(Over(first));
        door.End("a");
        Assert.True(Over(first) && first.Removed);
        door.Leave(first);
        Assert.Equal(0, door.LoggedIn);
        Assert.True(door.LogIn(second, "b"));
    }
}
