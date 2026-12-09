using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Waypoint.Core.Remote;

namespace Waypoint.Core.Sync.Net;

/// <summary>
/// This device's sync secrets: its device key, for logging in to other listeners, and its TLS certificate with the
/// private key, as PFX bytes. They never sync and never go in the database or a backup.
/// </summary>
public sealed record SyncSecrets(byte[] DeviceKey, byte[] CertificatePfx)
{
    /// <summary>A new device key and a new certificate.</summary>
    public static SyncSecrets Create() => new(RandomNumberGenerator.GetBytes(SyncCrypto.DeviceKeyBytes), SyncCertificate.CreatePfx());

    public byte[] ToBytes() => Encoding.UTF8.GetBytes(new JsonObject
    {
        ["v"] = 1,
        ["device_key"] = Base64Url.Encode(DeviceKey),
        ["certificate"] = Base64Url.Encode(CertificatePfx),
    }.ToJsonString());

    public static SyncSecrets? FromBytes(byte[] bytes)
    {
        try
        {
            var json = JsonNode.Parse(bytes)!.AsObject();
            var key = Base64Url.Decode(json["device_key"]!.GetValue<string>(), SyncCrypto.DeviceKeyBytes);
            var pfx = Base64Url.Decode(json["certificate"]!.GetValue<string>());
            return key is null || pfx is null ? null : new SyncSecrets(key, pfx);
        }
        catch (Exception exception) when (exception is JsonException or InvalidOperationException or NullReferenceException)
        {
            return null;
        }
    }
}

/// <summary>Where sync.key lives: DPAPI to the Windows user in the PC app, an owner-only file on the server.</summary>
public interface ISyncKeyStore
{
    /// <summary>The secrets, or null when there are none or they can't be read here (another user, another PC, damaged).</summary>
    SyncSecrets? Load();

    void Save(SyncSecrets secrets);
}

/// <summary>
/// sync.key in the data folder. With an <see cref="IFileProtection"/> (the PC app's DPAPI <c>UserProtection</c>, as the
/// sign-ins are kept) it's encrypted to the Windows user. Without one it's an owner-only file, for the server
/// (docs/sync-design.md 1.5).
/// </summary>
public sealed class SyncKeyFile(string path, IFileProtection? protection) : ISyncKeyStore
{
    public const string FileName = "sync.key";

    public SyncSecrets? Load()
    {
        if (!File.Exists(path))
        {
            return null;
        }

        try
        {
            if (protection is not null)
            {
                return SyncSecrets.FromBytes(protection.Unprotect(File.ReadAllBytes(path)));
            }

            return Base64Url.Decode(File.ReadAllText(path).Trim()) is { } bytes ? SyncSecrets.FromBytes(bytes) : null;
        }
        catch (CryptographicException)
        {
            return null;
        }
    }

    public void Save(SyncSecrets secrets)
    {
        if (protection is not null)
        {
            Platform.DurableFile.WriteAllBytes(path, protection.Protect(secrets.ToBytes()));
        }
        else
        {
            Platform.FileTokenStore.WriteOwnerOnly(path, Base64Url.Encode(secrets.ToBytes()));
        }
    }
}

/// <summary>
/// The listener's certificate (docs/sync-design.md 2.4): ECDSA P-256, self-signed, valid for 100 years. The pin is the
/// only trust, so its dates and name don't matter.
/// </summary>
public static class SyncCertificate
{
    public static byte[] CreatePfx()
    {
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var request = new CertificateRequest("CN=Waypoint", key, HashAlgorithmName.SHA256);
        var now = DateTimeOffset.UtcNow.AddDays(-1);
        using var certificate = request.CreateSelfSigned(now, now.AddYears(100));
        return certificate.Export(X509ContentType.Pfx);
    }

    /// <summary>
    /// Loads the certificate with its key. SChannel can't serve a certificate whose key is ephemeral, so the key goes
    /// in the user's key set for as long as the certificate is open.
    /// </summary>
    public static X509Certificate2 Load(byte[] pfx) =>
        X509CertificateLoader.LoadPkcs12(pfx, null, X509KeyStorageFlags.UserKeySet);

    public static byte[] FingerprintOf(X509Certificate2 certificate) => SyncCrypto.Fingerprint(certificate.RawData);
}
