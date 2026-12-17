using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// The byte layouts of pairing and login (docs/design/sync-design.md 2.2 to 2.4, sync/vectors/crypto.json). Only platform
/// crypto: SHA-256, HMAC-SHA256 and a constant-time compare.
/// </summary>
public static class SyncCrypto
{
    public const int DeviceKeyBytes = 32;
    public const int PairingKeyBytes = 32;
    public const int PairingIdBytes = 8;
    public const int GroupIdBytes = 16;
    public const int DeviceIdBytes = 16;
    public const int TypedCodeBytes = 10;

    private static readonly byte[] DeviceLabel = Encoding.UTF8.GetBytes("waypoint device v1");
    private static readonly byte[] GroupLabel = Encoding.UTF8.GetBytes("waypoint group v1");

    /// <summary>SHA-256("waypoint device v1" then the device key): what the member list keeps instead of the key.</summary>
    public static byte[] Verifier(ReadOnlySpan<byte> deviceKey) => SHA256.HashData([.. DeviceLabel, .. deviceKey]);

    /// <summary>The SHA-256 of a certificate's DER bytes, the pin.</summary>
    public static byte[] Fingerprint(ReadOnlySpan<byte> certificateDer) => SHA256.HashData(certificateDer);

    /// <summary>The mDNS TXT g=: the first 8 hex characters of SHA-256("waypoint group v1" then the group id).</summary>
    public static string GroupHash(ReadOnlySpan<byte> group) => Hex(SHA256.HashData([.. GroupLabel, .. group]))[..8];

    /// <summary>Each part as a 4-byte big-endian length, then its bytes.</summary>
    public static byte[] Fields(params byte[][] parts)
    {
        var all = new byte[parts.Sum(part => 4 + part.Length)];
        var at = 0;
        foreach (var part in parts)
        {
            BinaryPrimitives.WriteInt32BigEndian(all.AsSpan(at), part.Length);
            part.CopyTo(all, at + 4);
            at += 4 + part.Length;
        }

        return all;
    }

    /// <summary>What the phone signs to show it holds the code: the code's id, the group (empty for a typed code), the pin, its id and its verifier.</summary>
    public static byte[] PhoneMessage(byte[] pairingId, byte[] group, byte[] fingerprint, byte[] deviceId, byte[] verifier) =>
        Fields(Encoding.UTF8.GetBytes("waypoint pair v1 phone"), pairingId, group, fingerprint, deviceId, verifier);

    /// <summary>The PC's answer covers the same fields under its own label.</summary>
    public static byte[] PcMessage(byte[] pairingId, byte[] group, byte[] fingerprint, byte[] deviceId, byte[] verifier) =>
        Fields(Encoding.UTF8.GetBytes("waypoint pair v1 pc"), pairingId, group, fingerprint, deviceId, verifier);

    public static byte[] PhoneProof(byte[] pairingKey, byte[] pairingId, byte[] group, byte[] fingerprint, byte[] deviceId, byte[] verifier) =>
        HMACSHA256.HashData(pairingKey, PhoneMessage(pairingId, group, fingerprint, deviceId, verifier));

    public static byte[] PcAnswer(byte[] pairingKey, byte[] pairingId, byte[] group, byte[] fingerprint, byte[] deviceId, byte[] verifier) =>
        HMACSHA256.HashData(pairingKey, PcMessage(pairingId, group, fingerprint, deviceId, verifier));

    /// <summary>The key, id and mDNS find value a typed code stands for.</summary>
    public static TypedSecrets Typed(byte[] code)
    {
        var key = SHA256.HashData(Fields(Encoding.UTF8.GetBytes("waypoint typed code v1 key"), code));
        var id = SHA256.HashData(Fields(Encoding.UTF8.GetBytes("waypoint typed code v1 id"), code))[..PairingIdBytes];
        var find = Hex(SHA256.HashData(Fields(Encoding.UTF8.GetBytes("waypoint typed code v1 find"), code)))[..8];
        return new TypedSecrets(key, id, find);
    }

    /// <summary>Compares two secrets in time that doesn't depend on where they differ.</summary>
    public static bool Same(ReadOnlySpan<byte> a, ReadOnlySpan<byte> b) => CryptographicOperations.FixedTimeEquals(a, b);

    public static string Hex(ReadOnlySpan<byte> bytes) => Convert.ToHexString(bytes).ToLowerInvariant();

    /// <summary>32 lowercase hex characters to 16 bytes, or null.</summary>
    public static byte[]? DeviceIdBytesOf(string? device) => IsDeviceId(device) ? Convert.FromHexString(device!) : null;

    /// <summary>A device id: exactly 32 lowercase hex characters.</summary>
    public static bool IsDeviceId(string? text) =>
        text is { Length: 32 } && text.All(c => c is >= '0' and <= '9' or >= 'a' and <= 'f');

    /// <summary>A new random device id, 32 lowercase hex characters.</summary>
    public static string NewDeviceId() => Hex(RandomNumberGenerator.GetBytes(DeviceIdBytes));
}

/// <summary>What a typed code stands for: the pairing key and id, and the mDNS TXT t= while it's live.</summary>
public sealed record TypedSecrets(byte[] Key, byte[] Id, string Find);

/// <summary>Base64url without padding, read strictly: no padding, no + or /, and only the one spelling of each value.</summary>
public static class Base64Url
{
    public static string Encode(ReadOnlySpan<byte> bytes) =>
        Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');

    /// <summary>The bytes, or null for anything that isn't canonical base64url without padding.</summary>
    public static byte[]? Decode(string? text)
    {
        if (text is null || text.Length % 4 == 1 || !text.All(c => c is >= 'A' and <= 'Z' or >= 'a' and <= 'z' or >= '0' and <= '9' or '-' or '_'))
        {
            return null;
        }

        var standard = text.Replace('-', '+').Replace('_', '/');
        standard = standard.PadRight(standard.Length + (4 - standard.Length % 4) % 4, '=');
        try
        {
            var bytes = Convert.FromBase64String(standard);
            return Encode(bytes) == text ? bytes : null;
        }
        catch (FormatException)
        {
            return null;
        }
    }

    /// <summary>The bytes when they are exactly <paramref name="length"/> long, else null.</summary>
    public static byte[]? Decode(string? text, int length) => Decode(text) is { } bytes && bytes.Length == length ? bytes : null;
}
