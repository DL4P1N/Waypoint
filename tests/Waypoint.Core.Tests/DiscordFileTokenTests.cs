using Microsoft.Data.Sqlite;
using Waypoint.Core.Background;
using Waypoint.Core.Budget;
using Waypoint.Core.Capture;
using Waypoint.Core.Data;
using Waypoint.Core.Discord;
using Waypoint.Core.Email;

namespace Waypoint.Core.Tests;

/// <summary>A bot token left in settings.json moves into the encrypted store, and the user hears once that its line can go. Tokens are made up.</summary>
public sealed class DiscordFileTokenTests : IDisposable
{
    private const string FileToken = "made-up-file-token";

    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-test-{Guid.NewGuid()}");
    private readonly WaypointDatabase _database;
    private readonly List<Exception> _logged = [];

    public DiscordFileTokenTests()
    {
        Directory.CreateDirectory(_folder);
        _database = new WaypointDatabase(Path.Combine(_folder, "waypoint.db"));
    }

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        Directory.Delete(_folder, recursive: true);
    }

    private sealed class Store(string? saved = null, bool works = true) : ITokenStore
    {
        public string? Value { get; private set; } = saved;

        public string? Load() => Value;

        public void Save(string token) => Value = works ? token : throw new IOException("The disk is full.");
    }

    private sealed class QuietHost : IWorkerHost
    {
        public void ShowNotice(string title, string text)
        {
        }

        public void ShowReminder(DueReminder reminder, Action closed)
        {
        }

        public void ShowWeeklyReset(string text)
        {
        }

        public void Changed()
        {
        }

        public void Post(Action action) => action();
    }

    private static DiscordSettings File(string token = FileToken) => new(token, "111111111111111111");

    private WaypointWorker Worker(ITokenStore store, DiscordSettings? file) =>
        new(_database, new WaypointSettings(Discord: file), _folder, new QuietHost(), _logged.Add, new WorkerParts(
            path => path.EndsWith(DiscordSetup.TokenFile, StringComparison.Ordinal) ? store : new Store(),
            ConnectGateway: false));

    [Fact]
    public void The_files_token_is_saved_and_the_user_is_told_once()
    {
        var store = new Store();
        var worker = Worker(store, File());

        Assert.Equal(FileToken, store.Value);
        Assert.Equal(FileToken, worker.DiscordSettings!.BotToken);
        Assert.Equal(DiscordSetup.FileTokenTakenIn, worker.TakeFileTokenNotice());
        Assert.Null(worker.TakeFileTokenNotice());

        // The next start, with the line still there, and then with it deleted.
        Assert.Null(Worker(store, File()).TakeFileTokenNotice());
        var without = WaypointSettings.Parse("""{ "discord": { "ownerUserId": "111111111111111111" } }""");
        Assert.Equal(FileToken, Worker(store, without.Discord).DiscordSettings!.BotToken);
    }

    [Fact]
    public void A_token_already_saved_in_settings_stays()
    {
        var store = new Store("made-up-settings-token");
        var worker = Worker(store, File());

        Assert.Equal("made-up-settings-token", store.Value);
        Assert.Equal("made-up-settings-token", worker.DiscordSettings!.BotToken);
        Assert.Equal(DiscordSetup.FileTokenUnused, worker.TakeFileTokenNotice());
    }

    [Fact]
    public void A_token_that_couldnt_be_saved_is_still_used_and_nothing_says_to_delete_it()
    {
        var worker = Worker(new Store(works: false), File());

        Assert.Equal(FileToken, worker.DiscordSettings!.BotToken);
        Assert.Null(worker.TakeFileTokenNotice());
        Assert.DoesNotContain(FileToken, Assert.Single(_logged).ToString());
    }

    [Fact]
    public void No_token_or_the_old_samples_words_are_left_alone()
    {
        var store = new Store();

        Assert.Null(Worker(store, null).TakeFileTokenNotice());
        Assert.Null(Worker(store, File("your bot token")).TakeFileTokenNotice());
        Assert.Null(store.Value);
    }
}
