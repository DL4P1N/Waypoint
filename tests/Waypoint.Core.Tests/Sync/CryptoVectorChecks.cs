using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.Core.Tests;

/// <summary>sync/vectors/crypto.json against <see cref="SyncCrypto"/>, <see cref="Base64Url"/> and the note copy uid.</summary>
internal static class CryptoVectorChecks
{
    public static void Run(SyncVectorCase vector)
    {
        var file = SyncVectors.Load(vector.File);
        var c = vector.Json;
        byte[] Hex(string key) => Convert.FromHexString(file[key]!.GetValue<string>());
        string Want(string key) => c[key]!.GetValue<string>();

        var deviceKey = Hex("deviceKey");
        var pairingKey = Hex("pairingKey");
        var pairingId = Hex("pairingId");
        var group = Hex("groupId");
        var deviceId = Hex("deviceId");
        var fingerprint = SyncCrypto.Fingerprint(Hex("certificate"));
        var verifier = SyncCrypto.Verifier(deviceKey);
        switch (vector.Id)
        {
            case "expect":
                Assert.Equal(Want("verifier"), SyncCrypto.Hex(verifier));
                Assert.Equal(Want("verifierBase64Url"), Base64Url.Encode(verifier));
                Assert.Equal(Want("fingerprint"), SyncCrypto.Hex(fingerprint));
                Assert.Equal(Want("fingerprintBase64Url"), Base64Url.Encode(fingerprint));
                Assert.Equal(Want("pairingKeyBase64Url"), Base64Url.Encode(pairingKey));
                Assert.Equal(Want("pairingIdBase64Url"), Base64Url.Encode(pairingId));
                Assert.Equal(Want("groupIdBase64Url"), Base64Url.Encode(group));
                Assert.Equal(Want("deviceKeyBase64Url"), Base64Url.Encode(deviceKey));
                Assert.Equal(Want("stampDevice"), file["deviceId"]!.GetValue<string>()[..8]);
                Assert.Equal(Want("groupHash"), SyncCrypto.GroupHash(group));
                Assert.Equal(Want("phoneMessage"), SyncCrypto.Hex(SyncCrypto.PhoneMessage(pairingId, group, fingerprint, deviceId, verifier)));
                Assert.Equal(Want("phoneProof"), SyncCrypto.Hex(SyncCrypto.PhoneProof(pairingKey, pairingId, group, fingerprint, deviceId, verifier)));
                Assert.Equal(Want("pcMessage"), SyncCrypto.Hex(SyncCrypto.PcMessage(pairingId, group, fingerprint, deviceId, verifier)));
                Assert.Equal(Want("pcAnswer"), SyncCrypto.Hex(SyncCrypto.PcAnswer(pairingKey, pairingId, group, fingerprint, deviceId, verifier)));

                // Every binary value reads back from its base64url.
                Assert.Equal(verifier, Base64Url.Decode(Want("verifierBase64Url"), 32));
                Assert.Equal(group, Base64Url.Decode(Want("groupIdBase64Url"), SyncCrypto.GroupIdBytes));
                break;
            case "typed":
                var code = Convert.FromHexString(Want("code"));
                var typed = SyncCrypto.Typed(code);
                Assert.Equal(Want("shown"), TypedCode.Format(code));
                Assert.Equal(Want("key"), SyncCrypto.Hex(typed.Key));
                Assert.Equal(Want("id"), SyncCrypto.Hex(typed.Id));
                Assert.Equal(Want("find"), typed.Find);
                Assert.Equal(Want("phoneMessage"), SyncCrypto.Hex(SyncCrypto.PhoneMessage(typed.Id, [], fingerprint, deviceId, verifier)));
                Assert.Equal(Want("phoneProof"), SyncCrypto.Hex(SyncCrypto.PhoneProof(typed.Key, typed.Id, [], fingerprint, deviceId, verifier)));
                Assert.Equal(Want("pcAnswer"), SyncCrypto.Hex(SyncCrypto.PcAnswer(typed.Key, typed.Id, [], fingerprint, deviceId, verifier)));
                break;
            default:
                if (vector.Id.StartsWith("fields[", StringComparison.Ordinal))
                {
                    var parts = c["parts"]!.AsArray().Select(part => Convert.FromHexString(part!.GetValue<string>())).ToArray();
                    Assert.Equal(Want("hex"), SyncCrypto.Hex(SyncCrypto.Fields(parts)));
                }
                else if (vector.Id.StartsWith("noteCopies[", StringComparison.Ordinal))
                {
                    Assert.Equal(Want("expect"), SyncMerger.NoteCopyUid(Want("uid"), Want("stamp")));
                }
                else
                {
                    throw new InvalidOperationException($"A crypto case this runner doesn't know: {vector.Id}");
                }

                break;
        }
    }
}
