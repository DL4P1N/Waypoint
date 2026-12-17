using System.Globalization;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// What the pairing QR carries (docs/design/sync-design.md 2.3, sync/vectors/qr.json). Binary values are base64url without
/// padding; the device id is 32 lowercase hex.
/// </summary>
public sealed record PairInvite(
    int Version,
    string Group,
    string Device,
    string Name,
    string Fingerprint,
    string Key,
    string Id,
    IReadOnlyList<string> Addresses,
    int Port,
    long Expires)
{
    public const string Prefix = "waypoint://pair?";

    /// <summary>The QR's text, with v, g, d, n, f, k, i, a, p, e in that order.</summary>
    public string Format() =>
        $"{Prefix}v={Version}&g={Group}&d={Device}&n={PercentEncode(Name)}&f={Fingerprint}&k={Key}&i={Id}"
        + $"&a={string.Join(',', Addresses)}&p={Port.ToString(CultureInfo.InvariantCulture)}&e={Expires.ToString(CultureInfo.InvariantCulture)}";

    /// <summary>
    /// Reads a QR's text. Any missing, repeated, empty or badly formed value is malformed, a version this code doesn't
    /// know is update, and a code at or past its expiry is expired. Unknown parameters are ignored.
    /// </summary>
    public static PairInviteRead Parse(string text, long nowSeconds)
    {
        if (!text.StartsWith(Prefix, StringComparison.Ordinal))
        {
            return PairInviteRead.Fail("malformed");
        }

        var values = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var pair in text[Prefix.Length..].Split('&'))
        {
            var equals = pair.IndexOf('=');
            if (equals <= 0)
            {
                return PairInviteRead.Fail("malformed");
            }

            var key = pair[..equals];
            if (key is not ("v" or "g" or "d" or "n" or "f" or "k" or "i" or "a" or "p" or "e"))
            {
                continue;
            }

            if (!values.TryAdd(key, pair[(equals + 1)..]) || values[key].Length == 0)
            {
                return PairInviteRead.Fail("malformed");
            }
        }

        if (!values.TryGetValue("v", out var v) || !TryDigits(v, out var version))
        {
            return PairInviteRead.Fail("malformed");
        }

        if (version != 1)
        {
            return PairInviteRead.Fail("update");
        }

        if (values.Count != 10
            || Base64Url.Decode(values["g"], SyncCrypto.GroupIdBytes) is null
            || !SyncCrypto.IsDeviceId(values["d"])
            || PercentDecode(values["n"]) is not { Length: > 0 } name
            || Base64Url.Decode(values["f"], 32) is null
            || Base64Url.Decode(values["k"], SyncCrypto.PairingKeyBytes) is null
            || Base64Url.Decode(values["i"], SyncCrypto.PairingIdBytes) is null
            || values["a"].Split(',') is var addresses && !addresses.All(IsAddress)
            || !TryDigits(values["p"], out var port) || port is < 1 or > 65535
            || !TryDigits(values["e"], out var expires))
        {
            return PairInviteRead.Fail("malformed");
        }

        if (nowSeconds >= expires)
        {
            return PairInviteRead.Fail("expired");
        }

        return new PairInviteRead(
            new PairInvite(1, values["g"], values["d"], name, values["f"], values["k"], values["i"], addresses, (int)port, expires),
            null);
    }

    /// <summary>An IPv4 address as four dotted numbers, or an IPv6 address. Never a host name.</summary>
    public static bool IsAddress(string text)
    {
        if (text.Contains(':'))
        {
            return IPAddress.TryParse(text, out var six) && six.AddressFamily == AddressFamily.InterNetworkV6;
        }

        var parts = text.Split('.');
        return parts.Length == 4
            && parts.All(part => part.Length is >= 1 and <= 3 && part.All(char.IsAsciiDigit) && int.Parse(part, CultureInfo.InvariantCulture) <= 255);
    }

    private static bool TryDigits(string text, out long value)
    {
        value = 0;
        return text.Length is >= 1 and <= 18 && text.All(char.IsAsciiDigit) && long.TryParse(text, NumberStyles.None, CultureInfo.InvariantCulture, out value);
    }

    /// <summary>UTF-8, with only A-Z a-z 0-9 - . _ ~ left as they are, and %XX in upper case.</summary>
    public static string PercentEncode(string text)
    {
        var built = new StringBuilder();
        foreach (var b in Encoding.UTF8.GetBytes(text))
        {
            if (b is >= (byte)'A' and <= (byte)'Z' or >= (byte)'a' and <= (byte)'z' or >= (byte)'0' and <= (byte)'9' or (byte)'-' or (byte)'.' or (byte)'_' or (byte)'~')
            {
                built.Append((char)b);
            }
            else
            {
                built.Append('%').Append(b.ToString("X2", CultureInfo.InvariantCulture));
            }
        }

        return built.ToString();
    }

    /// <summary>Undoes %XX, or null when an escape is broken or the bytes aren't UTF-8.</summary>
    public static string? PercentDecode(string text)
    {
        var bytes = new List<byte>();
        for (var i = 0; i < text.Length; i++)
        {
            if (text[i] == '%')
            {
                if (i + 2 >= text.Length || !byte.TryParse(text.AsSpan(i + 1, 2), NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out var b))
                {
                    return null;
                }

                bytes.Add(b);
                i += 2;
            }
            else if (text[i] > 0x7f)
            {
                return null;
            }
            else
            {
                bytes.Add((byte)text[i]);
            }
        }

        try
        {
            return new UTF8Encoding(false, throwOnInvalidBytes: true).GetString(bytes.ToArray());
        }
        catch (DecoderFallbackException)
        {
            return null;
        }
    }
}

/// <summary>A read QR, or why not: malformed, update or expired.</summary>
public sealed record PairInviteRead(PairInvite? Invite, string? Error)
{
    public static PairInviteRead Fail(string error) => new(null, error);
}

/// <summary>
/// The typed pairing code for phones without the code scanner (qr.json typed): 10 random bytes as 16 Crockford base32
/// characters, shown as four groups of four.
/// </summary>
public static class TypedCode
{
    private const string Alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    public static string Format(byte[] code)
    {
        if (code.Length != SyncCrypto.TypedCodeBytes)
        {
            throw new ArgumentException("A typed code is 10 bytes.", nameof(code));
        }

        var bits = new System.Numerics.BigInteger(code, isUnsigned: true, isBigEndian: true);
        var chars = new char[16];
        for (var i = 15; i >= 0; i--)
        {
            chars[i] = Alphabet[(int)(bits & 31)];
            bits >>= 5;
        }

        var text = new string(chars);
        return $"{text[..4]}-{text[4..8]}-{text[8..12]}-{text[12..]}";
    }

    /// <summary>Reads a typed code, ignoring case, spaces and hyphens, with O as 0 and I or L as 1. Null when it isn't one.</summary>
    public static byte[]? Parse(string? text)
    {
        if (text is null)
        {
            return null;
        }

        var bits = System.Numerics.BigInteger.Zero;
        var count = 0;
        foreach (var raw in text)
        {
            if (raw is ' ' or '-')
            {
                continue;
            }

            var c = char.ToUpperInvariant(raw) switch
            {
                'O' => '0',
                'I' or 'L' => '1',
                var other => other,
            };
            var value = Alphabet.IndexOf(c);
            if (value < 0 || ++count > 16)
            {
                return null;
            }

            bits = (bits << 5) | value;
        }

        if (count != 16)
        {
            return null;
        }

        var bytes = bits.ToByteArray(isUnsigned: true, isBigEndian: true);
        var code = new byte[SyncCrypto.TypedCodeBytes];
        bytes.CopyTo(code, code.Length - bytes.Length);
        return code;
    }
}
