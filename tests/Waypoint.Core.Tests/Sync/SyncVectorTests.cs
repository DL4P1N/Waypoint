namespace Waypoint.Core.Tests;

/// <summary>
/// Runs a sync set only once it's built. Until then each set is skipped as "not built", so the suite stays green.
/// To run them anyway, and see each case fail as not built: set WAYPOINT_SYNC_VECTORS to all, or to a list of sets
/// such as hlc,wire,merge, then run dotnet test --filter Category=SyncVectors.
/// </summary>
public sealed class SyncVectorTheoryAttribute : TheoryAttribute
{
    public const string Switch = "WAYPOINT_SYNC_VECTORS";

    public SyncVectorTheoryAttribute(string set)
    {
        if (!SyncVectorRunner.Built.Contains(set) && !SwitchedOn(set))
        {
            Skip = $"Sync isn't built yet: the {set} vectors are pending. Set {Switch}=all to run them.";
        }
    }

    private static bool SwitchedOn(string set) =>
        (Environment.GetEnvironmentVariable(Switch) ?? "").Split(',', StringSplitOptions.TrimEntries) is var sets
        && (sets.Contains("all") || sets.Contains(set));
}

/// <summary>
/// Where each vector set meets the code it checks. T1 (hlc, wire, merge) and T2 (crypto, qr, session) fill these in
/// and add the set to <see cref="Built"/>, which turns its tests on for good.
/// </summary>
public static class SyncVectorRunner
{
    public static readonly IReadOnlySet<string> Built = new HashSet<string> { "hlc", "wire", "merge", "crypto", "qr", "session" };

    public static void Run(SyncVectorCase vector)
    {
        switch (vector.Set)
        {
            case "hlc":
                HlcVectorChecks.Run(vector);
                break;
            case "wire":
                WireVectorChecks.Run(vector);
                break;
            case "merge":
                MergeVectorChecks.Run(vector);
                break;
            case "crypto":
                CryptoVectorChecks.Run(vector);
                break;
            case "qr":
                QrVectorChecks.Run(vector);
                break;
            case "session":
                SessionVectorChecks.Run(vector);
                break;
            default:
                throw new NotImplementedException(
                    $"Not built yet: sync/{vector.File} {vector.Id} ({vector.Name}). {Task(vector.Set)} builds what it checks.");
        }
    }

    private static string Task(string set) => set is "hlc" or "wire" or "merge" ? "T1, the PC data layer," : "T2, the PC listener and pairing,";
}

/// <summary>Every case in sync/vectors, run against the PC's code once that code exists (docs/design/sync-design.md 7).</summary>
[Trait("Category", "SyncVectors")]
public sealed class SyncVectorTests
{
    public static TheoryData<string, string, string> Hlc => SyncVectors.Data("hlc");
    public static TheoryData<string, string, string> Wire => SyncVectors.Data("wire");
    public static TheoryData<string, string, string> Merge => SyncVectors.Data("merge");
    public static TheoryData<string, string, string> Crypto => SyncVectors.Data("crypto");
    public static TheoryData<string, string, string> Qr => SyncVectors.Data("qr");
    public static TheoryData<string, string, string> Session => SyncVectors.Data("session");

    [SyncVectorTheory("hlc")]
    [MemberData(nameof(Hlc))]
    public void Clock(string set, string file, string id) => SyncVectorRunner.Run(SyncVectors.Find(set, file, id));

    [SyncVectorTheory("wire")]
    [MemberData(nameof(Wire))]
    public void Records(string set, string file, string id) => SyncVectorRunner.Run(SyncVectors.Find(set, file, id));

    [SyncVectorTheory("merge")]
    [MemberData(nameof(Merge))]
    public void Merging(string set, string file, string id) => SyncVectorRunner.Run(SyncVectors.Find(set, file, id));

    [SyncVectorTheory("crypto")]
    [MemberData(nameof(Crypto))]
    public void Pairing(string set, string file, string id) => SyncVectorRunner.Run(SyncVectors.Find(set, file, id));

    [SyncVectorTheory("qr")]
    [MemberData(nameof(Qr))]
    public void Codes(string set, string file, string id) => SyncVectorRunner.Run(SyncVectors.Find(set, file, id));

    [SyncVectorTheory("session")]
    [MemberData(nameof(Session))]
    public void Sessions(string set, string file, string id) => SyncVectorRunner.Run(SyncVectors.Find(set, file, id));
}
