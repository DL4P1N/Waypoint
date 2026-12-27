using System.Security.Cryptography;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// One pairing code (docs/design/sync-design.md 2.3): its id and key, when it runs out (unix seconds), whether it was used,
/// and how many wrong proofs it has had. A typed code proves with an empty group, since the phone doesn't know it yet.
/// </summary>
public sealed class PairingCode(byte[] id, byte[] key, long expires, bool typed)
{
    public const int WrongProofsAllowed = 5;

    public byte[] Id { get; } = id;
    public byte[] Key { get; } = key;
    public long Expires { get; } = expires;

    /// <summary>A typed code: its proofs carry an empty group.</summary>
    public bool Typed { get; } = typed;

    public bool Used { get; internal set; }
    public int Wrong { get; internal set; }

    /// <summary>The device this code paired and its verifier (base64url), so the same phone can ask again when the answer was lost.</summary>
    public (string Device, string Verifier)? PairedWith { get; internal set; }
}

/// <summary>
/// The codes live now, held only in memory: closing the pairing window cancels them, and they never reach a file.
/// A code works once, for 10 minutes, and 5 wrong proofs burn it. A phone that pairs with one burns the others too,
/// since one window pairs one phone.
/// </summary>
public sealed class SyncPairing
{
    public static readonly TimeSpan Lifetime = TimeSpan.FromMinutes(10);

    private readonly object _gate = new();
    private readonly List<PairingCode> _codes = [];

    /// <summary>A new QR code's key and id, live for 10 minutes from <paramref name="now"/>. Codes shown before stop working.</summary>
    public PairingCode NewQr(DateTimeOffset now)
    {
        var code = new PairingCode(
            RandomNumberGenerator.GetBytes(SyncCrypto.PairingIdBytes),
            RandomNumberGenerator.GetBytes(SyncCrypto.PairingKeyBytes),
            now.Add(Lifetime).ToUnixTimeSeconds(),
            typed: false);
        Replace(code, typed: false);
        return code;
    }

    /// <summary>A new typed code, live for 10 minutes. Returns the 10 bytes to show and what they stand for.</summary>
    public (byte[] Code, TypedSecrets Secrets) NewTyped(DateTimeOffset now)
    {
        var bytes = RandomNumberGenerator.GetBytes(SyncCrypto.TypedCodeBytes);
        var secrets = SyncCrypto.Typed(bytes);
        Replace(new PairingCode(secrets.Id, secrets.Key, now.Add(Lifetime).ToUnixTimeSeconds(), typed: true), typed: true);
        return (bytes, secrets);
    }

    /// <summary>Puts a code in place as it is, for tests and the shared vectors.</summary>
    public void Put(PairingCode code)
    {
        lock (_gate)
        {
            _codes.RemoveAll(live => live.Typed == code.Typed);
            _codes.Add(code);
        }
    }

    /// <summary>The pairing window closed: every code stops working.</summary>
    public void Cancel()
    {
        lock (_gate)
        {
            _codes.Clear();
        }
    }

    /// <summary>Whether a code that hasn't been used or run out is live, for the mDNS t= and the window.</summary>
    public bool AnyLive(DateTimeOffset now)
    {
        lock (_gate)
        {
            return _codes.Any(code => !code.Used && now.ToUnixTimeSeconds() < code.Expires);
        }
    }

    /// <summary>Every code, as it stands.</summary>
    public IReadOnlyList<PairingCode> Codes
    {
        get
        {
            lock (_gate)
            {
                return _codes.ToList();
            }
        }
    }

    /// <summary>
    /// Checks a phone's proof against the code with <paramref name="id"/>, and burns it on success or on the fifth
    /// wrong proof. <paramref name="proofFor"/> gives the expected proof for a code. The answer is null on success,
    /// else the refusal reason: used (also for an id that isn't live, so a guess learns nothing), expired or proof.
    /// A code works once, but the answer to that one use can be lost on the way. So the device it paired, with the
    /// same verifier, may ask again while the code hasn't run out, and <paramref name="again"/> says it did. Nobody
    /// else can: the verifier is of a key only that phone holds.
    /// </summary>
    public string? Check(byte[] id, byte[] proof, long nowSeconds, Func<PairingCode, byte[]> proofFor, string device, string verifier, out PairingCode? matched, out bool again)
    {
        lock (_gate)
        {
            again = false;
            matched = _codes.FirstOrDefault(code => SyncCrypto.Same(code.Id, id));
            var same = matched?.PairedWith is { } with && with.Device == device && with.Verifier == verifier;
            if (matched is null || (matched.Used && !same))
            {
                return "used";
            }

            if (nowSeconds >= matched.Expires)
            {
                return "expired";
            }

            if (!SyncCrypto.Same(proofFor(matched), proof))
            {
                if (!matched.Used)
                {
                    matched.Wrong++;
                    if (matched.Wrong >= PairingCode.WrongProofsAllowed)
                    {
                        matched.Used = true;
                    }
                }

                return "proof";
            }

            again = matched.Used;
            foreach (var code in _codes)
            {
                code.Used = true;
            }

            matched.PairedWith = (device, verifier);
            return null;
        }
    }

    private void Replace(PairingCode code, bool typed)
    {
        lock (_gate)
        {
            _codes.RemoveAll(live => live.Typed == typed);
            _codes.Add(code);
        }
    }
}
