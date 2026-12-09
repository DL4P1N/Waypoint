using System.IO;
using System.Text;
using Waypoint.Core.Sync.Net;
using Xunit;

namespace Waypoint.App.Tests;

public sealed class SyncKeysTests : IDisposable
{
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-synckeys-{Guid.NewGuid()}");

    public SyncKeysTests() => Directory.CreateDirectory(_folder);

    public void Dispose() => Directory.Delete(_folder, recursive: true);

    [Fact]
    public void Sync_secrets_are_kept_encrypted_to_this_user_and_read_back()
    {
        var keys = SyncKeys.ForThisUser(_folder);
        Assert.Null(keys.Load());

        var secrets = SyncSecrets.Create();
        keys.Save(secrets);
        var read = keys.Load()!;

        Assert.Equal(secrets.DeviceKey, read.DeviceKey);
        Assert.Equal(secrets.CertificatePfx, read.CertificatePfx);
        var path = Path.Combine(_folder, SyncKeyFile.FileName);
        Assert.Equal([path], Directory.GetFiles(_folder));

        // The file on disk holds neither secret in the clear.
        var stored = File.ReadAllBytes(path);
        Assert.DoesNotContain(Base64Url.Encode(secrets.DeviceKey), Encoding.UTF8.GetString(stored));
        Assert.False(stored.AsSpan().IndexOf(secrets.DeviceKey) >= 0);
    }

    [Fact]
    public void A_damaged_key_file_reads_as_none()
    {
        File.WriteAllBytes(Path.Combine(_folder, SyncKeyFile.FileName), [1, 2, 3]);
        Assert.Null(SyncKeys.ForThisUser(_folder).Load());
    }

    [Fact]
    public void The_certificate_loads_with_its_key_for_the_listener()
    {
        using var certificate = SyncCertificate.Load(SyncSecrets.Create().CertificatePfx);
        Assert.True(certificate.HasPrivateKey);
        Assert.Equal("CN=Waypoint", certificate.Subject);
        Assert.True(certificate.NotAfter > DateTime.UtcNow.AddYears(99));
    }
}
