using System.Text.Json.Nodes;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>sync/vectors/qr.json against <see cref="PairInvite"/> and <see cref="TypedCode"/>.</summary>
internal static class QrVectorChecks
{
    public static void Run(SyncVectorCase vector)
    {
        var now = SyncVectors.Load(vector.File)["now"]!.GetValue<long>();
        var c = vector.Json;
        var kind = vector.Id[..vector.Id.IndexOf('[')];
        switch (kind)
        {
            case "format":
                Assert.Equal(c["expect"]!.GetValue<string>(), Invite(c["fields"]!.AsObject()).Format());
                break;
            case "parse":
                var read = PairInvite.Parse(c["text"]!.GetValue<string>(), now);
                if (c["error"] is { } error)
                {
                    Assert.Null(read.Invite);
                    Assert.Equal(error.GetValue<string>(), read.Error);
                }
                else
                {
                    Assert.Null(read.Error);
                    Assert.Equal(Invite(c["expect"]!.AsObject()), read.Invite!, InviteComparer.Instance);
                }

                break;
            case "typed.format":
                Assert.Equal(c["expect"]!.GetValue<string>(), TypedCode.Format(Convert.FromHexString(c["code"]!.GetValue<string>())));
                break;
            case "typed.parse":
                var code = TypedCode.Parse(c["text"]!.GetValue<string>());
                if (c["error"] is not null)
                {
                    Assert.Null(code);
                }
                else
                {
                    Assert.Equal(c["expect"]!.GetValue<string>(), Convert.ToHexString(code!).ToLowerInvariant());
                }

                break;
            default:
                throw new InvalidOperationException($"A qr case this runner doesn't know: {vector.Id}");
        }
    }

    private static PairInvite Invite(JsonObject f) => new(
        f["v"]!.GetValue<int>(),
        f["group"]!.GetValue<string>(),
        f["device"]!.GetValue<string>(),
        f["name"]!.GetValue<string>(),
        f["fingerprint"]!.GetValue<string>(),
        f["key"]!.GetValue<string>(),
        f["id"]!.GetValue<string>(),
        f["addresses"]!.AsArray().Select(a => a!.GetValue<string>()).ToArray(),
        f["port"]!.GetValue<int>(),
        f["expires"]!.GetValue<long>());

    private sealed class InviteComparer : IEqualityComparer<PairInvite>
    {
        public static readonly InviteComparer Instance = new();
        private static readonly string[] None = [];

        public bool Equals(PairInvite? x, PairInvite? y) =>
            x is not null && y is not null && x with { Addresses = None } == y with { Addresses = None } && x.Addresses.SequenceEqual(y.Addresses);

        public int GetHashCode(PairInvite obj) => obj.Device.GetHashCode();
    }
}
