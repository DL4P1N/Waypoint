using Waypoint.Core.Budget;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// bank-profiles.json going to the phone (docs/design/sync-design.md 1.9): the file on the PC is the source, its text is
/// copied into the synced bank_profiles preference only when it changes, and nothing from sync is written back to it.
/// Every bank here is made up.
/// </summary>
public sealed class BankProfilesSyncTests : IDisposable
{
    private const string Phone = "2f7ae4ac000000000000000000000000";

    private const string Northwind = """
        // Made-up banks.
        {
          "checking": { "name": "Northwind Bank checking", "shortName": "Checking", "savingsDescriptors": ["NORTHWIND SAVINGS"] },
          "card": { "name": "Contoso Card", "shortName": "Contoso" },
          "brokerage": { "name": "Fabrikam", "checkingDescriptors": ["FABRIKAM INV"] },
          "paymentApp": { "name": "Tailspin Pay" },
        }
        """;

    private readonly TempDatabase _temp = new();
    private readonly List<BankProfiles> _used = [];

    private string FilePath => Path.Combine(_temp.Folder, BankProfiles.FileName);

    public void Dispose() => _temp.Dispose();

    private string? Copy() => BankProfilesSync.Copy(_temp.Database, _temp.Folder, _used.Add);

    [Fact]
    public void With_no_file_nothing_is_copied()
    {
        Assert.Null(Copy());
        Assert.Null(_temp.Database.GetPreference(BankProfilesSync.PreferenceKey));
        Assert.Empty(_used);
    }

    [Fact]
    public void The_files_text_is_copied_once_and_used_here()
    {
        File.WriteAllText(FilePath, Northwind);

        Assert.NotNull(Copy());
        Assert.Equal(Northwind, _temp.Database.GetPreference(BankProfilesSync.PreferenceKey));
        Assert.Equal("Contoso", Assert.Single(_used).Card.ShortName);

        // Unchanged, it isn't copied again.
        Assert.Null(Copy());
        Assert.Single(_used);
    }

    [Fact]
    public void A_copy_that_was_deleted_from_another_device_is_made_again_from_the_file()
    {
        File.WriteAllText(FilePath, Northwind);
        Copy();
        _temp.Database.DeletePreference(BankProfilesSync.PreferenceKey);

        Copy();
        Assert.Equal(Northwind, _temp.Database.GetPreference(BankProfilesSync.PreferenceKey));
        Assert.Single(_used);
    }

    [Fact]
    public void An_edit_is_copied_and_one_that_cant_be_read_is_left_out()
    {
        File.WriteAllText(FilePath, Northwind);
        Copy();
        var edited = Northwind.Replace("\"Contoso\"", "\"Contoso Gold\"", StringComparison.Ordinal);
        File.WriteAllText(FilePath, edited);

        Assert.NotNull(Copy());
        Assert.Equal(edited, _temp.Database.GetPreference(BankProfilesSync.PreferenceKey));
        Assert.Equal("Contoso Gold", _used[^1].Card.ShortName);

        File.WriteAllText(FilePath, "{ \"checking\": { \"name\": \"\" } }");
        var said = Copy();
        Assert.Contains("stay as they were", said, StringComparison.Ordinal);
        Assert.Equal(edited, _temp.Database.GetPreference(BankProfilesSync.PreferenceKey));
        Assert.Equal(2, _used.Count);
    }

    [Fact]
    public void A_file_put_right_after_a_start_without_it_is_used_even_if_it_was_copied_before()
    {
        File.WriteAllText(FilePath, Northwind);
        Copy();

        // Broken, Waypoint started without it, and then it's put back exactly as it was.
        Assert.NotNull(BankProfilesSync.Copy(_temp.Database, _temp.Folder, _used.Add, held: true));
        Assert.Equal(2, _used.Count);
        Assert.Equal("Contoso", _used[^1].Card.ShortName);
        Assert.Null(_used[^1].Problem);
    }

    [Fact]
    public void Taking_the_file_away_takes_the_profiles_away()
    {
        File.WriteAllText(FilePath, Northwind);
        Copy();
        File.Delete(FilePath);

        Assert.NotNull(Copy());
        Assert.Null(_temp.Database.GetPreference(BankProfilesSync.PreferenceKey));
        Assert.Equal("Northwind Bank checking", _used[^1].Checking.Name);
        Assert.Equal("your brokerage", _used[^1].Brokerage.Said);
        Assert.Null(Copy());
    }

    [Fact]
    public void Profiles_that_came_through_sync_never_write_the_file()
    {
        // As if another device sent them: this PC has no file and never copied one.
        _temp.Database.SetPreference(BankProfilesSync.PreferenceKey, Northwind);

        Assert.Null(Copy());
        Assert.False(File.Exists(FilePath));
        Assert.Equal(Northwind, _temp.Database.GetPreference(BankProfilesSync.PreferenceKey));
    }

    [Fact]
    public void The_text_syncs_and_the_copy_mark_stays_here()
    {
        _temp.Database.TurnSyncOn("a1a1a1a1000000000000000000000000", DateTimeOffset.UtcNow);
        File.WriteAllText(FilePath, Northwind);
        Copy();

        var feed = _temp.Database.ReadSyncFeed(Phone, new SyncCursor("none", 0), 10_000, int.MaxValue);
        var record = Assert.Single(feed.Records, record => record.Table == "preferences" && record.Uid == $"pref:{BankProfilesSync.PreferenceKey}");
        Assert.Contains("NORTHWIND SAVINGS", SyncJson.ToJson(record).ToJsonString(), StringComparison.Ordinal);
        Assert.DoesNotContain(feed.Records, record => record.Uid == $"pref:{BankProfilesSync.CopiedKey}");

        var preferences = SyncSchema.Shared.Table("preferences")!;
        Assert.Contains(BankProfilesSync.PreferenceKey, preferences.OnlyKeys);
        Assert.DoesNotContain(BankProfilesSync.CopiedKey, preferences.OnlyKeys);
    }
}
