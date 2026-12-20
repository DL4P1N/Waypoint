using System.Text.Json.Nodes;
using Microsoft.Data.Sqlite;
using Waypoint.Core.Data;
using Waypoint.Core.Sync;

namespace Waypoint.Core.Tests;

/// <summary>
/// A paired phone can't reach the PC's own settings (docs/design/sync-design.md 1.8): only the preferences in
/// sync/schema.json's only_keys are taken in or sent. Every value is made up.
/// </summary>
public sealed class SyncRefusedPreferenceTests : IDisposable
{
    private const string Device = "aaaaaaaa000000000000000000000000";
    private const string Phone = "2f7ae4ac000000000000000000000000";
    private const long NowMs = 1796754660000;
    private static readonly string[] Own = ["ai.base_url", "ai.mcp.enabled", "notes_files_root", "discord_owner_id", "teller_setup"];

    private readonly TempDatabase _place = new();
    private readonly List<string> _log = [];
    private readonly PcSyncStore _store;

    public SyncRefusedPreferenceTests()
    {
        _place.Database.TurnSyncOn(Device, DateTimeOffset.FromUnixTimeMilliseconds(NowMs - 60_000));
        foreach (var key in Own)
        {
            _place.Database.SetPreference(key, $"mine {key}");
        }

        _store = new PcSyncStore(_place.Database, Device, Path.Combine(_place.Folder, "sync-cursors.json"), PcMergeVectorChecks.Zone)
        {
            Log = _log.Add,
        };
    }

    public void Dispose() => _place.Dispose();

    private static string Stamp(int second) => $"{NowMs - 60_000 + (second * 1000):D13}-0000-2f7ae4ac";

    private static SyncRecord Pref(string uid, string stamp, string value) => new("preferences", uid, stamp, null,
        new Dictionary<string, SyncGroup> { ["value"] = new(stamp, null, new JsonObject { ["value"] = value }) });

    private static SyncRecord Gone(string uid, string stamp) => new("preferences", uid, stamp, stamp, new Dictionary<string, SyncGroup>());

    private SyncMergeResult Merge(params SyncRecord[] records)
    {
        _store.Stage(Phone, records);
        return _store.MergeStaged(Phone, new SyncCursor("e", 1), DateTimeOffset.FromUnixTimeMilliseconds(NowMs));
    }

    private void Run(string sql)
    {
        using var connection = new SqliteConnection($"Data Source={_place.Path_}");
        connection.Open();
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        command.ExecuteNonQuery();
    }

    private void OwnSettingsAreUntouched() => Assert.All(Own, key => Assert.Equal($"mine {key}", _place.Database.GetPreference(key)));

    [Fact]
    public void A_phone_cannot_change_or_delete_the_pcs_own_settings()
    {
        var result = Merge([.. Own.Select(key => Pref($"pref:{key}", Stamp(1), "planted")), Pref("pref:wait_hours", Stamp(1), "36")]);

        Assert.Null(result.Refused);
        Assert.Equal(1, result.Merged);
        Assert.Equal(["preferences/pref:wait_hours"], result.Written);
        Assert.Equal("36", _place.Database.GetPreference("wait_hours"));
        OwnSettingsAreUntouched();

        Merge([.. Own.Select(key => Gone($"pref:{key}", Stamp(50))), .. Own.Select(key => Pref(key, Stamp(50), "planted"))]);

        OwnSettingsAreUntouched();
        Assert.Empty(_store.LastSendBack);
        Assert.Empty(_place.Database.ReadSyncHeld());
        Assert.Equal(["pref:wait_hours"], _place.Database.ReadAllSyncRecords().Where(record => record.Table == "preferences").Select(record => record.Uid));
        Assert.NotEmpty(_log);
        Assert.DoesNotContain(_log, line => line.Contains("planted", StringComparison.Ordinal) || Own.Any(key => line.Contains(key, StringComparison.Ordinal)));

        // The cursor moves past them, so the phone has nothing to send again, and a later change still wins.
        Assert.Equal(new SyncCursor("e", 1), _store.CursorFor(Phone));
        Merge(Pref("pref:wait_hours", Stamp(55), "48"));
        Assert.Equal("48", _place.Database.GetPreference("wait_hours"));
    }

    [Fact]
    public void One_an_older_version_took_in_is_neither_passed_on_nor_let_out_of_sync_held()
    {
        var planted = SyncJson.ToJson(Pref("pref:ai.base_url", Stamp(1), "planted")).ToJsonString();
        Run($"""
            INSERT INTO sync_rows (table_name, uid, born, hlc, gone, seq, via) VALUES ('preferences', 'pref:discord_owner_id', '{Stamp(1)}', '{Stamp(1)}', NULL, 900, '{Phone}');
            UPDATE sync_clock SET seq = 900;
            INSERT INTO sync_held (table_name, uid, record, waiting_for) VALUES ('preferences', 'pref:ai.base_url', '{planted}', 'write:19');
            """);

        var page = _store.ReadFeed("bbbbbbbb000000000000000000000000", new SyncCursor("", 0), 500, int.MaxValue);
        Assert.DoesNotContain(page.Records, record => record.Table == "preferences");
        Assert.Equal(900, page.Through);

        Assert.Null(Merge().Refused);
        Assert.Empty(_place.Database.ReadSyncHeld());
        OwnSettingsAreUntouched();
    }

    [Fact]
    public void The_list_is_the_contracts()
    {
        var preferences = SyncVectors.Schema["tables"]!.AsArray().Single(table => table!["name"]!.GetValue<string>() == "preferences")!;
        var only = preferences["only_keys"]!.AsArray().Select(key => key!.GetValue<string>()).ToList();
        Assert.Equal(only, SyncSchema.Shared.Table("preferences")!.OnlyKeys);
        Assert.All(only, key => Assert.True(SyncSchema.Shared.Syncs("preferences", $"pref:{key}")));
        Assert.All(preferences["never_keys"]!.AsObject(), pair => Assert.False(SyncSchema.Shared.Syncs("preferences", $"pref:{pair.Key}")));
        Assert.All(Own, key => Assert.False(SyncSchema.Shared.Syncs("preferences", $"pref:{key}")));
        Assert.True(SyncSchema.Shared.Syncs("items", "1a000000-0000-4000-8000-000000000001"));
    }
}
