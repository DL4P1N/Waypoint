using System.IO.Compression;
using System.Net.Security;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using Waypoint.Core.Email;

namespace Waypoint.Core.Budget.Teller;

/// <summary>
/// The parts of bank sync that are secret: the certificate and private key from teller.zip, and each linked bank's
/// access token. They're kept together in one <see cref="ITokenStore"/>, which the PC encrypts to the Windows user,
/// and never in settings.json or the database. Nothing here logs or shows any of it.
/// </summary>
public sealed class TellerSecrets(ITokenStore store)
{
    /// <summary>The file in the data folder the secrets are kept in. It's encrypted, and *.token is never committed.</summary>
    public const string FileName = "teller.token";

    private readonly Lock _gate = new();

    private sealed class Stored
    {
        public string? Certificate { get; set; }

        public string? PrivateKey { get; set; }

        public Dictionary<string, string> Tokens { get; set; } = [];
    }

    private Stored Read()
    {
        if (store.Load() is not { Length: > 0 } text)
        {
            return new Stored();
        }

        try
        {
            return JsonSerializer.Deserialize<Stored>(text) ?? new Stored();
        }
        catch (JsonException)
        {
            return new Stored();
        }
    }

    private void Change(Action<Stored> change)
    {
        lock (_gate)
        {
            var stored = Read();
            change(stored);
            store.Save(JsonSerializer.Serialize(stored));
        }
    }

    public bool HasCertificate
    {
        get
        {
            lock (_gate)
            {
                var stored = Read();
                return stored.Certificate is { Length: > 0 } && stored.PrivateKey is { Length: > 0 };
            }
        }
    }

    public void SaveCertificate(TellerCertificatePair pair) => Change(stored =>
    {
        stored.Certificate = pair.CertificatePem;
        stored.PrivateKey = pair.PrivateKeyPem;
    });

    /// <summary>The certificate and key, or null when none is kept.</summary>
    public TellerCertificatePair? Certificate()
    {
        lock (_gate)
        {
            var stored = Read();
            return stored.Certificate is { Length: > 0 } certificate && stored.PrivateKey is { Length: > 0 } key ? new TellerCertificatePair(certificate, key) : null;
        }
    }

    public string? Token(string enrollmentId)
    {
        lock (_gate)
        {
            return Read().Tokens.GetValueOrDefault(enrollmentId);
        }
    }

    public void SaveToken(string enrollmentId, string accessToken) => Change(stored => stored.Tokens[enrollmentId] = accessToken);

    public void RemoveToken(string enrollmentId) => Change(stored => stored.Tokens.Remove(enrollmentId));
}

/// <summary>The certificate and private key from teller.zip, as PEM text. Kept only in <see cref="TellerSecrets"/>.</summary>
public sealed record TellerCertificatePair(string CertificatePem, string PrivateKeyPem)
{
    /// <summary>Kept short, so a record printed by mistake never shows the key.</summary>
    public override string ToString() => "Teller certificate";
}

/// <summary>A problem with the teller.zip that was picked, said plainly.</summary>
public sealed class TellerSetupException(string message, Exception? inner = null) : Exception(message, inner);

/// <summary>Reads teller.zip and makes the client certificate Teller's API asks for.</summary>
public static class TellerCertificate
{
    // A certificate or key is a few kilobytes. Anything far bigger isn't one.
    private const long MaxEntryBytes = 64 * 1024;

    /// <summary>
    /// Finds certificate.pem and private_key.pem in the zip Teller's dashboard downloads, wherever they sit in it,
    /// and checks they go together and haven't run out.
    /// </summary>
    public static (TellerCertificatePair Pair, DateTime Until) ReadZip(Stream zip, DateTime now)
    {
        string? certificate = null;
        string? key = null;
        try
        {
            using var archive = new ZipArchive(zip, ZipArchiveMode.Read, leaveOpen: true);
            foreach (var entry in archive.Entries)
            {
                var name = Path.GetFileName(entry.FullName);
                if (!name.Equals("certificate.pem", StringComparison.OrdinalIgnoreCase) && !name.Equals("private_key.pem", StringComparison.OrdinalIgnoreCase))
                {
                    continue;
                }

                if (entry.Length > MaxEntryBytes)
                {
                    throw new TellerSetupException(NotTellerZip);
                }

                using var reader = new StreamReader(entry.Open(), Encoding.UTF8);
                var text = reader.ReadToEnd();
                if (name.Equals("certificate.pem", StringComparison.OrdinalIgnoreCase))
                {
                    certificate = text;
                }
                else
                {
                    key = text;
                }
            }
        }
        catch (InvalidDataException exception)
        {
            throw new TellerSetupException("That file isn't a zip that can be opened. Pick the teller.zip you downloaded from Teller.", exception);
        }

        if (certificate is null || key is null)
        {
            throw new TellerSetupException(NotTellerZip);
        }

        var pair = new TellerCertificatePair(certificate, key);
        return (pair, Check(pair, now));
    }

    private const string NotTellerZip = "That zip doesn't have certificate.pem and private_key.pem in it. Pick the teller.zip you downloaded from Teller.";

    /// <summary>When the certificate runs out, after checking the key goes with it and it's in date.</summary>
    public static DateTime Check(TellerCertificatePair pair, DateTime now)
    {
        try
        {
            using var certificate = X509Certificate2.CreateFromPem(pair.CertificatePem, pair.PrivateKeyPem);
            if (certificate.NotAfter < now)
            {
                throw new TellerSetupException($"That certificate ran out on {certificate.NotAfter:MMM d, yyyy}. Make a new one in the Teller dashboard and pick its teller.zip.");
            }

            if (certificate.NotBefore > now.AddDays(1))
            {
                throw new TellerSetupException("That certificate isn't good yet. Check the date on this PC, then try again.");
            }

            return certificate.NotAfter;
        }
        catch (CryptographicException exception)
        {
            throw new TellerSetupException("The certificate and private key in that zip couldn't be read together. Download teller.zip again and pick the new one.", exception);
        }
        catch (ArgumentException exception)
        {
            throw new TellerSetupException("The certificate and private key in that zip couldn't be read together. Download teller.zip again and pick the new one.", exception);
        }
    }

    /// <summary>
    /// The certificate with its key, ready for a TLS client. On Windows the key is loaded through PKCS #12 first,
    /// since Windows' TLS can't use a key that only lives in memory. It isn't kept: it goes when this is disposed.
    /// </summary>
    public static X509Certificate2 Load(TellerCertificatePair pair)
    {
        var certificate = X509Certificate2.CreateFromPem(pair.CertificatePem, pair.PrivateKeyPem);
        if (!OperatingSystem.IsWindows())
        {
            return certificate;
        }

        using (certificate)
        {
            return X509CertificateLoader.LoadPkcs12(certificate.Export(X509ContentType.Pkcs12), null, X509KeyStorageFlags.UserKeySet);
        }
    }

    /// <summary>An HTTP client that shows Teller this certificate. The caller disposes both.</summary>
    public static HttpClient CreateHttp(X509Certificate2 certificate) => new(new SocketsHttpHandler
    {
        SslOptions = new SslClientAuthenticationOptions
        {
            ClientCertificates = [certificate],

            // Offered whatever the server lists as acceptable, so Windows doesn't quietly leave it out.
            LocalCertificateSelectionCallback = (_, _, _, _, _) => certificate,
        },
        PooledConnectionLifetime = TimeSpan.FromMinutes(10),
    })
    {
        Timeout = TimeSpan.FromSeconds(60),
    };
}
