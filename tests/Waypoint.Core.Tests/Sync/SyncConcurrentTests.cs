using System.Text.Json.Nodes;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>When two values of a group count as made at once (docs/design/sync-design.md 2.7). Stamps are made up.</summary>
public sealed class SyncConcurrentTests
{
    private const string PcFirst = "1796742000000-0000-3f2a9c1b";
    private const string PcSecond = "1796745900000-0000-3f2a9c1b";
    private const string OtherPhone = "1796746200000-0000-9b41c7e3";
    private const string ThisPhone = "1796746100000-0000-77d0e1aa";
    private const string Merged = "1796745900000-0001-00000000";

    private static MergeGroup Group(string stamp, string? seen = null) => new(stamp, seen, new JsonObject());

    [Fact]
    public void AnEditOverALaterVersionByTheSameDeviceSawTheEarlierOne()
    {
        // This device still has the PC's first version. The edit that comes in was made over the PC's second.
        Assert.False(SyncMerger.Concurrent(Group(PcFirst), Group(OtherPhone, PcSecond)));
        Assert.False(SyncMerger.Concurrent(Group(OtherPhone, PcSecond), Group(PcFirst)));
    }

    [Fact]
    public void AnEditOverAnEarlierVersionDidNotSeeTheLaterOne()
    {
        // The other phone's edit was made over the PC's first version, and this device has the PC's second.
        Assert.True(SyncMerger.Concurrent(Group(PcSecond), Group(OtherPhone, PcFirst)));
    }

    [Fact]
    public void AnEditOverAnotherDevicesVersionSaysNothingAboutThisOne()
    {
        Assert.True(SyncMerger.Concurrent(Group(ThisPhone, PcFirst), Group(OtherPhone, PcSecond)));
    }

    [Fact]
    public void TheMergesOwnStampsNameNoDevice()
    {
        var earlier = "1796742000000-0001-00000000";
        Assert.True(SyncMerger.Concurrent(Group(earlier), Group(OtherPhone, Merged)));
    }
}
