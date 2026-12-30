using System.IO;
using System.Net;
using System.Net.Http;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using Waypoint.App;
using Waypoint.Core.Background;
using Waypoint.Core.Capture;
using Waypoint.Core.Remote;
using Waypoint.Core.Schedule;
using Waypoint.Core.Sync;
using Waypoint.Core.Sync.Net;

namespace Waypoint.App.Tests;

/// <summary>
/// Settings, Sync, the Pair a phone window, and the PC's side of the reminder hand-off (docs/design/sync-design.md 3, 6.1,
/// 6.4), driven through the real listener's session code with a made-up phone. Nothing listens beyond loopback.
/// </summary>
public sealed class SyncViewTests : IDisposable
{
    private const string PhoneId = "1a2b3c4d5e6f708192a3b4c5d6e7f801";
    private const string PhoneEpoch = "UFFSU1RVVldYWVpbXF1eXw";
    private static readonly byte[] PhoneKey = Enumerable.Range(1, 32).Select(i => (byte)i).ToArray();
    private readonly string _folder = Path.Combine(Path.GetTempPath(), $"waypoint-sync-ui-{Guid.NewGuid():N}");

    public SyncViewTests() => Directory.CreateDirectory(_folder);

    public void Dispose()
    {
        try
        {
            Directory.Delete(_folder, recursive: true);
        }
        catch (IOException)
        {
        }
    }

    private sealed class FakeIdle : IUserIdle
    {
        public TimeSpan? Idle { get; set; } = TimeSpan.FromSeconds(5);

        public TimeSpan? IdleFor(DateTime now) => Idle;
    }

    /// <summary>
    /// Runs PcSync's work on the window's thread, as the app does. Work from that thread runs at once, so a test sees it
    /// without pumping. The file watcher's and the listener's comes from other threads, and may not touch the window there.
    /// </summary>
    private static Action<Action> Post()
    {
        var window = System.Windows.Threading.Dispatcher.CurrentDispatcher;
        return action =>
        {
            if (window.CheckAccess())
            {
                action();
            }
            else
            {
                window.BeginInvoke(action);
            }
        };
    }

    private PcSync Sync(UiTest ui, bool listens = false, PcPresence? presence = null, ISyncAdvertiser? advertiser = null) =>
        new(_folder, ui.Database, listens, presence ?? new PcPresence(new FakeIdle(), watchLock: false), advertiser ?? new SilentAdvertiser(), Post(),
            keys: () => new SyncKeyFile(Path.Combine(_folder, SyncKeyFile.FileName), null))
        {
            ListenAddress = IPAddress.Loopback,
            ListenPort = 0,
        };

    private static SettingsView Open(UiTest ui, PcSync sync)
    {
        var view = new SettingsView { SyncFirewall = new FixedFirewall(FirewallFinding.Fine), ShowPairWindow = window => window.Show() };
        view.Connect(new EmptySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        view.ConnectSync(sync);
        ui.Host(view);
        view.Load();
        view.ShowSection("sync");
        ui.Pump();
        return view;
    }

    /// <summary>Pumps the window's thread until it's true. The limit is only so a hung test fails rather than hangs.</summary>
    private static void Until(UiTest ui, Func<bool> done)
    {
        var waited = System.Diagnostics.Stopwatch.StartNew();
        while (!done() && waited.Elapsed < TimeSpan.FromMinutes(2))
        {
            ui.Pump();
            Thread.Sleep(10);
        }

        Assert.True(done());
    }

    /// <summary>Waits for work that comes back to the window's thread, pumping it meanwhile.</summary>
    private static void Wait(UiTest ui, Task task)
    {
        Until(ui, () => task.IsCompleted);
        task.GetAwaiter().GetResult();
    }

    /// <summary>The phone pairs with the code the window shows, the way the phone app does, on the listener's own session code.</summary>
    /// <param name="hello">False for a pairing cut off before the phone heard the answer, so it never logs in.</param>
    private static SyncSession PairPhone(PcSync sync, string qr, string name = "Made up phone", bool hello = true)
    {
        var invite = PairInvite.Parse(qr, DateTimeOffset.UtcNow.ToUnixTimeSeconds()).Invite!;
        var key = Base64Url.Decode(invite.Key)!;
        var id = Base64Url.Decode(invite.Id)!;
        var verifier = SyncCrypto.Verifier(PhoneKey);
        var proof = SyncCrypto.PhoneProof(key, id, Base64Url.Decode(invite.Group)!, Base64Url.Decode(invite.Fingerprint)!, Convert.FromHexString(PhoneId), verifier);
        var session = new SyncSession(sync.Service!.State);
        var paired = session.Handle(new JsonObject
        {
            ["type"] = "pair",
            ["protocol"] = 1,
            ["device"] = PhoneId,
            ["name"] = name,
            ["kind"] = "phone",
            ["verifier"] = Base64Url.Encode(verifier),
            ["pairing"] = Base64Url.Encode(id),
            ["proof"] = Base64Url.Encode(proof),
        });
        Assert.Equal("paired", paired.Answer!["type"]!.GetValue<string>());
        if (hello)
        {
            Assert.Equal("welcome", session.Handle(Hello(sync)).Answer!["type"]!.GetValue<string>());
        }

        return session;
    }

    private static JsonObject Hello(PcSync sync) => new()
    {
        ["type"] = "hello",
        ["protocol"] = 1,
        ["schema"] = 1,
        ["device"] = PhoneId,
        ["key"] = Base64Url.Encode(PhoneKey),
        ["epoch"] = PhoneEpoch,
        ["clock"] = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
        ["yours"] = new JsonObject { ["epoch"] = "", ["seq"] = 0L },
        ["members_version"] = sync.Service!.Identity.Members.Version,
        ["app"] = "1.0",
    };

    /// <summary>A paired phone's short session to ask about reminders: hello, welcome, then the ask.</summary>
    private static SyncSession LogIn(PcSync sync)
    {
        var session = new SyncSession(sync.Service!.State);
        Assert.Equal("welcome", session.Handle(Hello(sync)).Answer!["type"]!.GetValue<string>());
        return session;
    }

    private static JsonObject Ask(string type, params (string Item, string At)[] reminders) => new()
    {
        ["type"] = type,
        ["reminders"] = new JsonArray(reminders.Select(reminder => (JsonNode?)new JsonObject { ["item"] = reminder.Item, ["at"] = reminder.At }).ToArray()),
    };

    private PcSync Paired(UiTest ui, PcPresence? presence = null, bool listens = false)
    {
        var sync = Sync(ui, listens, presence);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        var session = PairPhone(sync, sync.BeginPairing());
        session.End();
        Wait(ui, sync.EndPairingAsync());
        return sync;
    }

    [Fact]
    public void Sync_is_a_settings_section_found_by_its_words()
    {
        Assert.Equal("sync", SettingsView.Find("sync")?.Key);
        Assert.Equal("sync", SettingsView.Find("pair")?.Key);
        Assert.Equal("sync", SettingsView.Find("start over")?.Key);
        Assert.Equal("budget", SettingsView.Find("bank sync")?.Key);
        Assert.Equal("feedback", SettingsView.Sections[^1].Key);
    }

    [Fact]
    public void Off_says_everything_stays_here_and_offers_pair_a_phone() => Ui.Run(ui =>
    {
        var view = Open(ui, Sync(ui, listens: true));

        Assert.Equal("Sync is off. Waypoint keeps everything on this PC.", UiTest.Named<TextBlock>(view, "SyncState").Text);
        Assert.Equal("Pair a phone", UiTest.Named<Button>(view, "SyncPair").Content);
        Assert.Equal(PcSync.DefaultName, UiTest.Named<TextBox>(view, "SyncName").Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "SyncStartOverRow").Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<CheckBox>(view, "SyncDiscord").Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(view, "SyncBankProfilesRow").Visibility);
        Assert.False(File.Exists(Path.Combine(_folder, SyncIdentity.FileName)));
        Assert.False(ui.Database.SyncIsOn);
    });

    // A PC set up from a backup has the copy of the bank profiles its phones use, and no bank-profiles.json.
    [Fact]
    public void A_pc_with_the_phones_bank_profiles_and_no_file_says_so_and_puts_the_file_back() => Ui.Run(ui =>
    {
        const string Profiles = """{ "card": { "name": "Contoso Card", "shortName": "Contoso" } }""";
        var file = Path.Combine(_folder, Waypoint.Core.Budget.BankProfiles.FileName);
        ui.Database.SetPreference(Waypoint.Core.Budget.BankProfilesSync.PreferenceKey, Profiles);
        var sync = Sync(ui, listens: true);
        var used = new List<Waypoint.Core.Budget.BankProfiles>();
        sync.UseBankProfiles = used.Add;
        var view = Open(ui, sync);

        var row = UiTest.Named<StackPanel>(view, "SyncBankProfilesRow");
        Assert.Equal(Visibility.Visible, row.Visibility);
        Assert.Equal(Waypoint.Core.Budget.BankProfilesSync.WaitsNote, UiTest.Named<TextBlock>(view, "SyncBankProfilesNote").Text);
        var button = UiTest.Named<Button>(view, "SyncBankProfilesBack");
        Assert.Equal("Put the file back", button.Content);

        // Turning sync on leaves the copy alone: this PC never had the file, so it wasn't taken away.
        sync.TurnOn("Made up desk", new BedtimeSettings());
        Assert.Equal(Profiles, ui.Database.GetPreference(Waypoint.Core.Budget.BankProfilesSync.PreferenceKey));
        Assert.False(File.Exists(file));

        button.RaiseEvent(new RoutedEventArgs(System.Windows.Controls.Primitives.ButtonBase.ClickEvent));
        Assert.Equal(Profiles, File.ReadAllText(file));
        Assert.Equal("Contoso", Assert.Single(used).Card.ShortName);
        Assert.Equal(Visibility.Collapsed, row.Visibility);
        Assert.Equal(Waypoint.Core.Budget.BankProfilesSync.WroteBack, UiTest.Named<TextBlock>(view, "SyncNote").Text);
    });

    [Fact]
    public void A_trial_run_says_it_doesnt_listen() => Ui.Run(ui =>
    {
        var view = Open(ui, Sync(ui, listens: false));

        Assert.Equal($"{SyncWords.Off}\n\n{SyncWords.Trial}", UiTest.Named<TextBlock>(view, "SyncState").Text);
    });

    [Fact]
    public void Pair_a_phone_turns_sync_on_with_the_name_and_shows_the_code_window() => Ui.Run(ui =>
    {
        var sync = Sync(ui, listens: false);
        var view = new SettingsView { SyncFirewall = new FixedFirewall(FirewallFinding.Fine) };
        PairPhoneWindow? shown = null;
        object? keyboard = null;
        view.ShowPairWindow = window =>
        {
            // Where it is as the window opens is where it goes back to when the window closes.
            keyboard = System.Windows.Input.Keyboard.FocusedElement;
            shown = window;
            window.Show();
        };
        view.Connect(new EmptySettings(), ui.Database, null, new BedtimeSettings(), () => [], () => { });
        view.ConnectSync(sync);
        ui.Host(view);
        view.ShowSection("sync");
        ui.Pump();

        UiTest.Named<TextBox>(view, "SyncName").Text = "  Made up desk ";
        ui.Focus(UiTest.Named<Button>(view, "SyncPair"));
        UiTest.Call(view, "OnPairPhoneClicked", view, new RoutedEventArgs());
        Until(ui, () => shown is not null);

        Assert.Same(UiTest.Named<Button>(view, "SyncPair"), keyboard);
        Assert.True(sync.IsOn);
        Assert.Equal("Made up desk", sync.Name);
        Assert.Equal(SyncWords.NoPhone, UiTest.Named<TextBlock>(view, "SyncState").Text.Split('\n')[0]);

        var window = shown!;
        try
        {
            Assert.Equal("On your phone, open Waypoint, go to Settings, then Sync with your PC, and scan this code.", UiTest.Named<TextBlock>(window, "Steps").Text);
            Assert.Equal("This code works once, for the next 10 minutes.", UiTest.Named<TextBlock>(window, "Once").Text);
            Assert.Equal(SyncWords.PairTrial, UiTest.Named<TextBlock>(window, "Network").Text);
            Assert.NotNull(UiTest.Named<Image>(window, "Qr").Source);
            Assert.Matches(@"^\d+:\d\d left\.$", UiTest.Named<TextBlock>(window, "Countdown").Text);
            Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBox>(window, "Typed").Visibility);
            Assert.True(sync.Service!.Pairing.AnyLive(DateTimeOffset.UtcNow));

            // A trial run shows the code but never listens.
            Assert.False(sync.IsListening);
        }
        finally
        {
            window.Close();
        }

        ui.Pump();
        Assert.False(sync.Service!.Pairing.AnyLive(DateTimeOffset.UtcNow));
    });

    [Fact]
    public void Show_the_code_as_text_gives_sixteen_characters_and_the_window_says_when_it_runs_out() => Ui.Run(ui =>
    {
        var sync = Sync(ui);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        var now = DateTimeOffset.UtcNow;
        var window = new PairPhoneWindow(null, sync, new FixedFirewall(FirewallFinding.Fine), () => now);
        window.Show();
        try
        {
            Assert.Equal("10:00 left.", UiTest.Named<TextBlock>(window, "Countdown").Text);
            UiTest.Call(window, "OnShowTextClicked", window, new RoutedEventArgs());
            var typed = UiTest.Named<TextBox>(window, "Typed");
            Assert.Equal(Visibility.Visible, typed.Visibility);
            Assert.Matches(new Regex("^[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}-[0-9A-HJKMNP-TV-Z]{4}$"), typed.Text);
            Assert.NotNull(TypedCode.Parse(typed.Text));
            Assert.Equal(SyncWords.TypedSteps, UiTest.Named<TextBlock>(window, "TypedSteps").Text);
            Assert.Equal(Visibility.Collapsed, UiTest.Named<Button>(window, "ShowText").Visibility);

            now = now.AddMinutes(3).AddSeconds(18);
            window.Tick();
            Assert.Equal("6:42 left.", UiTest.Named<TextBlock>(window, "Countdown").Text);

            now = now.AddMinutes(7);
            window.Tick();
            Assert.Equal(SyncWords.RanOut, UiTest.Named<TextBlock>(window, "Countdown").Text);
            Assert.Equal(Visibility.Collapsed, UiTest.Named<Border>(window, "QrFrame").Visibility);
            Assert.Equal(Visibility.Visible, UiTest.Named<Button>(window, "NewCode").Visibility);

            UiTest.Call(window, "OnNewCodeClicked", window, new RoutedEventArgs());
            Assert.Equal("10:00 left.", UiTest.Named<TextBlock>(window, "Countdown").Text);
            Assert.Equal(Visibility.Visible, UiTest.Named<Border>(window, "QrFrame").Visibility);
        }
        finally
        {
            window.Close();
        }
    });

    [Fact]
    public void A_restore_ends_every_phone_session_before_it_goes_on_and_none_starts_after() => Ui.Run(ui =>
    {
        var sync = Sync(ui, listens: true);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        PairPhone(sync, sync.BeginPairing()).End();
        var port = sync.Service!.Port;
        using var phone = new System.Net.Sockets.TcpClient();
        phone.Connect(IPAddress.Loopback, port);

        Wait(ui, sync.HoldForRestoreAsync());

        Assert.False(sync.IsListening);
        // The session that was running is over: its connection is closed.
        phone.ReceiveTimeout = 10_000;
        int read;
        try
        {
            read = phone.GetStream().ReadByte();
        }
        catch (IOException)
        {
            read = -1;
        }

        Assert.Equal(-1, read);
        sync.BeginPairing();
        Assert.False(sync.IsListening);
    });

    [Fact]
    public void The_restore_stops_phone_sync_before_it_reads_whats_there()
    {
        // The app's own list of stops can't be run without the app, so where phone sync is in it is read from the source.
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !File.Exists(Path.Combine(folder.FullName, "Waypoint.slnx")))
        {
            folder = folder.Parent;
        }

        var exit = File.ReadAllText(Path.Combine(folder!.FullName, "src", "Waypoint.App", "App.Exit.cs"));
        var stops = exit[exit.IndexOf("RestoreStops() =>", StringComparison.Ordinal)..exit.IndexOf("StopWorkerWorkAsync(TimeSpan", StringComparison.Ordinal)];
        Assert.Contains("StopPhoneSyncForRestoreAsync()", stops);
    }

    [Theory]
    [InlineData(FirewallFinding.Blocked, "Windows Firewall is blocking Waypoint. Open Windows Security, then Firewall & network protection, then Allow an app through firewall, and tick Private for Waypoint. Changing it needs an administrator's password on this PC.", "windowsdefender://network")]
    [InlineData(FirewallFinding.PublicNetwork, "Windows treats this Wi-Fi as a public network, so it blocks your phone. If this is your home Wi-Fi, set it to Private in Settings, then Network & internet.", "ms-settings:network")]
    public void Two_minutes_without_a_phone_checks_the_firewall_and_says_whats_in_the_way(FirewallFinding finding, string said, string opens) => Ui.Run(ui =>
    {
        var sync = Sync(ui, listens: true);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        var now = DateTimeOffset.UtcNow;
        var firewall = new FixedFirewall(finding);
        var window = new PairPhoneWindow(null, sync, firewall, () => now);
        var opened = new List<string>();
        window.OpenTarget = opened.Add;
        window.Show();
        try
        {
            Assert.True(sync.IsListening);
            Assert.Equal(SyncWords.PairFirewall, UiTest.Named<TextBlock>(window, "Network").Text);
            Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(window, "Help").Visibility);

            now = now.AddSeconds(119);
            window.Tick();
            Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(window, "Help").Visibility);

            now = now.AddSeconds(2);
            window.Tick();
            Assert.Equal(said, UiTest.Named<TextBlock>(window, "Help").Text);
            Assert.Equal(Visibility.Visible, UiTest.Named<TextBlock>(window, "Help").Visibility);
            UiTest.Call(window, "OnOpenHelpClicked", window, new RoutedEventArgs());
            Assert.Equal(opens, Assert.Single(opened));
        }
        finally
        {
            window.Close();
        }

        ui.Pump();
        Until(ui, () => !sync.IsListening);
    });

    [Fact]
    public void Nothing_in_the_way_shows_no_firewall_help() => Ui.Run(ui =>
    {
        var sync = Sync(ui, listens: true);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        var now = DateTimeOffset.UtcNow;
        var window = new PairPhoneWindow(null, sync, new FixedFirewall(FirewallFinding.Fine), () => now);
        window.Show();
        now = now.AddMinutes(3);
        window.Tick();
        Assert.Equal(Visibility.Collapsed, UiTest.Named<TextBlock>(window, "Help").Visibility);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<Button>(window, "OpenHelp").Visibility);
        window.Close();
    });

    [Fact]
    public void A_phone_pairing_shows_in_the_window_and_on_the_page_with_its_row() => Ui.Run(ui =>
    {
        var sync = Sync(ui);
        var view = Open(ui, sync);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        var window = new PairPhoneWindow(null, sync, new FixedFirewall(FirewallFinding.Fine));
        window.Show();
        // The window drew this code; the phone scans the same one.
        var session = PairPhone(sync, sync.Service!.NewQr(), hello: false);
        ui.Pump();

        // The PC has answered, but nothing says the phone heard it, so nothing says paired yet.
        Assert.Equal(Visibility.Visible, UiTest.Named<StackPanel>(window, "CodePanel").Visibility);
        Assert.Null(window.PairedPhone);
        Assert.Empty(UiTest.Named<ItemsControl>(view, "SyncPhones").Items);

        // The phone logs in on the same connection, as its first sync starts.
        var syncedFrom = DateTime.Now;
        Assert.Equal("welcome", session.Handle(Hello(sync)).Answer!["type"]!.GetValue<string>());
        ui.Pump();

        Assert.Equal("Paired with Made up phone. Your phone and this PC now keep the same To do list, reminders and History.", UiTest.Named<TextBlock>(window, "Done").Text);
        Assert.Equal(Visibility.Collapsed, UiTest.Named<StackPanel>(window, "CodePanel").Visibility);
        Assert.Equal("Done", UiTest.Named<Button>(window, "CloseButton").Content);
        Assert.Equal("Made up phone", window.PairedPhone!.Name);

        Assert.Equal("Paired with Made up phone. Your phone and this PC now keep the same To do list, reminders and History.", UiTest.Named<TextBlock>(view, "SyncState").Text.Split('\n')[0]);
        var row = Assert.IsType<SettingsView.SyncPhoneRow>(Assert.Single(UiTest.Named<ItemsControl>(view, "SyncPhones").Items));
        Assert.Equal("Made up phone · Not synced yet", row.Label);
        Assert.Equal("Remove Made up phone", row.RemoveLabel);
        Assert.Equal("Pair another phone", UiTest.Named<Button>(view, "SyncPair").Content);

        // The first sync after pairing goes on in the same session, and the row says when. The clock can tick over a
        // minute (or midnight) between the sync and the check, so the row is one of the words for a time in between.
        session.Handle(new JsonObject { ["type"] = "bye" });
        session.End();
        ui.Pump();
        row = Assert.IsType<SettingsView.SyncPhoneRow>(Assert.Single(UiTest.Named<ItemsControl>(view, "SyncPhones").Items));
        var checkedAt = DateTime.Now;
        Assert.Contains(row.Label, new[] { syncedFrom, checkedAt }.SelectMany(at => new[] { syncedFrom, checkedAt }.Select(now => SyncWords.Row("Made up phone", new DateTimeOffset(at), now))));
        Assert.Null(row.Note);
        window.Close();
    });

    [Fact]
    public void A_pairing_cut_off_before_the_phone_heard_lists_no_phone_and_offers_a_new_code() => Ui.Run(ui =>
    {
        var sync = Sync(ui, listens: true);
        var view = Open(ui, sync);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        var now = DateTimeOffset.UtcNow;
        var window = new PairPhoneWindow(null, sync, new FixedFirewall(FirewallFinding.Fine), () => now);
        window.Show();
        try
        {
            PairPhone(sync, sync.Service!.NewQr(), hello: false).End();
            ui.Pump();

            Assert.Null(window.PairedPhone);
            Assert.Empty(sync.Phones);
            Assert.False(sync.HasPhone);
            Assert.Empty(UiTest.Named<ItemsControl>(view, "SyncPhones").Items);
            Assert.Equal("Pair a phone", UiTest.Named<Button>(view, "SyncPair").Content);

            // The code is used up for any other phone, so before long the window offers a new one.
            window.Tick();
            Assert.Equal(Visibility.Collapsed, UiTest.Named<Button>(window, "NewCode").Visibility);
            now = now.AddSeconds(PairPhoneWindow.NewCodeAfterUse.TotalSeconds + 1);
            window.Tick();
            Assert.Equal(Visibility.Visible, UiTest.Named<Button>(window, "NewCode").Visibility);
        }
        finally
        {
            window.Close();
        }

        // That phone may have heard the answer all the same, so the PC goes on listening for it, and it can log in.
        ui.Pump();
        Thread.Sleep(200);
        ui.Pump();
        Assert.True(sync.IsListening);
        var later = new SyncSession(sync.Service!.State);
        Assert.Equal("welcome", later.Handle(Hello(sync)).Answer!["type"]!.GetValue<string>());
        ui.Pump();
        Assert.Equal("Made up phone", Assert.Single(sync.Phones).Name);
        Assert.Single(UiTest.Named<ItemsControl>(view, "SyncPhones").Items);
        Wait(ui, sync.StopAsync());
    });

    [Fact]
    public void A_sync_cut_off_partway_isnt_said_to_have_synced() => Ui.Run(ui =>
    {
        var sync = Sync(ui);
        var view = Open(ui, sync);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        SettingsView.SyncPhoneRow Row()
        {
            ui.Pump();
            return Assert.IsType<SettingsView.SyncPhoneRow>(Assert.Single(UiTest.Named<ItemsControl>(view, "SyncPhones").Items));
        }

        // The phone sends the first of several pages and the Wi-Fi drops: nothing arrived, so nothing says it synced.
        var first = PairPhone(sync, sync.Service!.NewQr());
        Assert.Equal("took", first.Handle(Push(1, more: true)).Answer!["type"]!.GetValue<string>());
        first.End();
        Assert.Equal("Made up phone · Not synced yet", Row().Label);
        Assert.Equal("The latest sync with Made up phone didn't finish. Nothing is lost: it starts again next time.", Row().Note);
        Assert.Null(sync.SeenOf(PhoneId).At);

        // A whole sync: the row says when.
        var whole = new SyncSession(sync.Service!.State);
        Assert.Equal("welcome", whole.Handle(Hello(sync)).Answer!["type"]!.GetValue<string>());
        Assert.Equal("took", whole.Handle(Push(1, more: false)).Answer!["type"]!.GetValue<string>());
        whole.Handle(new JsonObject { ["type"] = "bye" });
        var syncedAt = Assert.NotNull(sync.SeenOf(PhoneId).At);
        Assert.StartsWith("Made up phone · Synced ", Row().Label);
        Assert.Null(Row().Note);

        // Cut off again: the time is still the last sync that finished.
        var third = new SyncSession(sync.Service!.State);
        Assert.Equal("welcome", third.Handle(Hello(sync)).Answer!["type"]!.GetValue<string>());
        Assert.Equal("took", third.Handle(Push(2, more: true)).Answer!["type"]!.GetValue<string>());
        third.End();
        Assert.Equal(syncedAt, sync.SeenOf(PhoneId).At);
        Assert.StartsWith("Made up phone · Synced ", Row().Label);
        Assert.Equal(SyncWords.CutOff("Made up phone"), Row().Note);

        // The phone gets in to ring a reminder or ask whether the PC is in use, and leaves. That isn't a sync: the
        // time and the note stay as they were.
        var ask = new SyncSession(sync.Service!.State);
        Assert.Equal("welcome", ask.Handle(Hello(sync)).Answer!["type"]!.GetValue<string>());
        ask.Handle(new JsonObject { ["type"] = "bye" });
        Assert.Equal(syncedAt, sync.SeenOf(PhoneId).At);
        Assert.Equal(SyncWords.CutOff("Made up phone"), Row().Note);

        // What it says outlasts a restart, as the time does.
        Assert.True(sync.SeenOf(PhoneId).CutOff);
        Wait(ui, sync.StopAsync());
    });

    private static JsonObject Push(long through, bool more) => new() { ["type"] = "push", ["records"] = new JsonArray(), ["through"] = through, ["more"] = more };

    [Fact]
    public void Rows_and_notes_say_when_it_synced_and_what_needs_fixing()
    {
        var now = new DateTime(2026, 12, 9, 16, 0, 0);
        Assert.Equal("Pixel · Synced at 3:15 PM", SyncWords.Row("Pixel", new DateTimeOffset(new DateTime(2026, 12, 9, 15, 15, 0)), now));
        Assert.Equal("Pixel · Synced yesterday at 3:15 PM", SyncWords.Row("Pixel", new DateTimeOffset(new DateTime(2026, 12, 8, 15, 15, 0)), now));
        Assert.Equal("Pixel · Synced Dec 2 at 3:15 PM", SyncWords.Row("Pixel", new DateTimeOffset(new DateTime(2026, 12, 2, 15, 15, 0)), now));
        Assert.Equal("This PC's clock and Pixel's are 7 minutes apart. Sync still works, but which change is newest may come out wrong until they agree. Turn on Set time automatically on both.",
            SyncWords.Note("Pixel", new PhoneSeen(null, 7, null)));
        Assert.Equal("This PC's clock and Pixel's are more than a day apart, so they won't sync until the clocks are right.",
            SyncWords.Note("Pixel", new PhoneSeen(null, null, "clocks")));
        Assert.Null(SyncWords.Note("Pixel", new PhoneSeen(null, null, null)));
        Assert.Equal("This PC's clock was more than a day ahead. Changes made while it was wrong now count as made just now, so Pixel takes them.",
            SyncWords.Note("Pixel", new PhoneSeen(null, 7, null, ClockFixed: true)));
        Assert.Equal("The latest sync with Pixel didn't finish. Nothing is lost: it starts again next time.",
            SyncWords.Note("Pixel", new PhoneSeen(null, 7, null, CutOff: true)));
        Assert.Equal("Update Waypoint on this PC or on Pixel so they can sync again.", SyncWords.Note("Pixel", new PhoneSeen(null, null, "update", CutOff: true)));
        Assert.Equal("Paired with Pixel and Made up tablet. Your phones and this PC now keep the same To do list, reminders and History.", SyncWords.Paired(["Pixel", "Made up tablet"]));
    }

    [Fact]
    public void Remove_asks_then_cuts_the_phone_off_at_once() => Ui.Run(ui =>
    {
        var sync = Paired(ui);
        var view = Open(ui, sync);
        string? asked = null;
        view.ConfirmSyncRemove = name =>
        {
            asked = name;
            return true;
        };

        var row = Assert.IsType<SettingsView.SyncPhoneRow>(Assert.Single(UiTest.Named<ItemsControl>(view, "SyncPhones").Items));
        UiTest.Call(view, "OnSyncPhoneRemoved", new Button { DataContext = row }, new RoutedEventArgs());
        Until(ui, () => !sync.HasPhone);

        Assert.Equal("Made up phone", asked);
        Assert.Equal("Remove Made up phone?", SyncWords.RemoveQuestion("Made up phone"));
        Assert.Equal("It stops syncing with this PC right away. What's already on the phone stays there. If the phone is lost, this is the way to cut it off.", SyncWords.RemoveDetail);
        Assert.Empty(UiTest.Named<ItemsControl>(view, "SyncPhones").Items);
        Assert.StartsWith(SyncWords.NoPhone, UiTest.Named<TextBlock>(view, "SyncState").Text);
        Assert.Equal("Removed Made up phone. It doesn't sync with this PC any more.", UiTest.Named<TextBlock>(view, "SyncNote").Text);

        // Its key no longer logs in.
        var session = new SyncSession(sync.Service!.State);
        Assert.Equal("refused", session.Handle(Hello(sync)).Answer!["type"]!.GetValue<string>());
    });

    [Fact]
    public void Start_over_asks_then_makes_a_new_group_with_every_phone_removed() => Ui.Run(ui =>
    {
        var sync = Paired(ui);
        var view = Open(ui, sync);
        var group = sync.Service!.Identity.Group;
        var asked = 0;
        view.ConfirmSyncStartOver = () =>
        {
            asked++;
            return asked > 1;
        };

        UiTest.Call(view, "OnSyncStartOverClicked", view, new RoutedEventArgs());
        ui.Pump();
        Assert.Equal(group, sync.Service.Identity.Group);

        UiTest.Call(view, "OnSyncStartOverClicked", view, new RoutedEventArgs());
        Until(ui, () => sync.Service.Identity.Group != group);
        Assert.False(sync.HasPhone);
        Assert.Equal("Started over. Pair each phone again to sync with it.", UiTest.Named<TextBlock>(view, "SyncNote").Text);
        Assert.Equal("Start over? Every paired phone stops syncing until you pair it again. Nothing is deleted.", $"{SyncWords.StartOverQuestion} {SyncWords.StartOverDetail}");
    });

    [Fact]
    public void Renaming_the_pc_reaches_the_member_list() => Ui.Run(ui =>
    {
        var sync = Paired(ui);
        var view = Open(ui, sync);

        UiTest.Named<TextBox>(view, "SyncName").Text = "Made up study PC";
        UiTest.Call(view, "OnSyncNameSaved", view, new RoutedEventArgs());

        Assert.Equal("Made up study PC", sync.Name);
        Assert.Equal("Made up study PC", sync.Service!.Identity.Self!.Name);
        Assert.Equal("Saved. Your phone sees the new name at its next sync.", UiTest.Named<TextBlock>(view, "SyncNote").Text);

        UiTest.Named<TextBox>(view, "SyncName").Text = "   ";
        UiTest.Call(view, "OnSyncNameSaved", view, new RoutedEventArgs());
        Assert.Equal("Give this PC a name, like Desk PC.", UiTest.Named<TextBlock>(view, "SyncNote").Text);
        Assert.Equal("Made up study PC", sync.Name);
    });

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void A_pc_name_being_typed_is_never_replaced_until_its_saved(bool paired) => Ui.Run(ui =>
    {
        var sync = paired ? Paired(ui) : Sync(ui);
        var view = Open(ui, sync);
        var box = UiTest.Named<TextBox>(view, "SyncName");
        var saved = sync.Name;
        Assert.Equal(saved, box.Text);

        // The minute's refresh, and a phone's session ending, while a name is half typed.
        box.Text = "Made up stu";
        view.Refresh();
        UiTest.Call(view, "ShowSync");
        Assert.Equal("Made up stu", box.Text);

        // Another page and back keeps it, and says it isn't saved.
        view.Load();
        Assert.Equal("Made up stu", box.Text);
        var note = UiTest.Named<TextBlock>(view, "SyncNote");
        Assert.Equal((Visibility.Visible, SettingsView.NotSavedYet), (note.Visibility, note.Text));

        // One that's turned away stays to be fixed.
        box.Text = "  ";
        UiTest.Call(view, "OnSyncNameSaved", view, new RoutedEventArgs());
        view.Refresh();
        Assert.Equal("  ", box.Text);
        Assert.Equal(System.Windows.Automation.AutomationLiveSetting.Polite, System.Windows.Automation.AutomationProperties.GetLiveSetting(note));

        box.Text = "Made up study PC";
        UiTest.Call(view, "OnSyncNameSaved", view, new RoutedEventArgs());
        view.Load();
        Assert.Equal("Made up study PC", box.Text);
        Assert.NotEqual(SettingsView.NotSavedYet, note.Text);
        if (!paired)
        {
            sync.TurnOn("Made up study PC", new BedtimeSettings());
        }

        Assert.Equal("Made up study PC", sync.Name);
    });

    [Fact]
    public void The_discord_choice_is_kept_on_this_pc() => Ui.Run(ui =>
    {
        var view = Open(ui, Paired(ui));
        var box = UiTest.Named<CheckBox>(view, "SyncDiscord");
        Assert.True(box.IsChecked);

        box.IsChecked = false;
        UiTest.Call(view, "OnSyncDiscordClicked", box, new RoutedEventArgs());
        Assert.Equal("1", ui.Database.GetPreference(WaypointWorker.PhoneOnlyPreference));
        Assert.Equal("Reminders show on this PC and your phone, not Discord.", UiTest.Named<TextBlock>(view, "SyncNote").Text);

        box.IsChecked = true;
        UiTest.Call(view, "OnSyncDiscordClicked", box, new RoutedEventArgs());
        Assert.Equal("0", ui.Database.GetPreference(WaypointWorker.PhoneOnlyPreference));
        Assert.Equal("Your phone will ring for reminders now. Keep sending them to Discord too?", SyncWords.DiscordQuestion);
        Assert.Equal(("Keep Discord", "Phone only"), (SyncWords.KeepDiscord, SyncWords.PhoneOnly));
    });

    [Theory]
    [InlineData(5, false, "pc", true)]
    [InlineData(119, false, "pc", true)]
    [InlineData(121, false, "phone", false)]
    [InlineData(5, true, "phone", false)]
    public void A_ring_answers_pc_only_with_input_in_the_last_two_minutes_and_not_locked(int idleSeconds, bool locked, string answer, bool shows) => Ui.Run(ui =>
    {
        var idle = new FakeIdle { Idle = TimeSpan.FromSeconds(idleSeconds) };
        var shown = new List<RingRequest>();
        var presence = new PcPresence(idle, watchLock: false) { Locked = locked, ShowCards = shown.AddRange };
        var sync = Paired(ui, presence);

        var rang = LogIn(sync).Handle(Ask("ring", ("1a000000-0000-4000-8000-0000000000aa", "2026-12-09T16:00:00"))).Answer!;

        Assert.Equal(answer, rang["answer"]!.GetValue<string>());
        Assert.Equal(shows, rang["in_use"]!.GetValue<bool>());
        Assert.Equal(idleSeconds, rang["idle_seconds"]!.GetValue<long>());
        Assert.Equal(shows ? 1 : 0, shown.Count);
    });

    [Fact]
    public void Checks_hear_showing_while_the_card_is_up_and_answered_once_its_button_was_pressed() => Ui.Run(ui =>
    {
        var presence = new PcPresence(new FakeIdle(), watchLock: false);
        var sync = Paired(ui, presence);
        var shown = new RingReminder("1a000000-0000-4000-8000-0000000000aa", "2026-12-09T16:00:00");
        var other = ("1a000000-0000-4000-8000-0000000000bb", "2026-12-09T16:00:00");

        presence.CardShown(shown);
        var check = LogIn(sync).Handle(Ask("check", (shown.Item, shown.At), other)).Answer!;
        Assert.Equal(["showing", "not_showing"], check["each"]!.AsArray().Select(word => word!.GetValue<string>()));

        presence.CardClosed(shown, answered: true);
        check = LogIn(sync).Handle(Ask("check", (shown.Item, shown.At))).Answer!;
        Assert.Equal("answered", Assert.Single(check["each"]!.AsArray())!.GetValue<string>());

        presence.CardClosed(shown, answered: false);
        check = LogIn(sync).Handle(Ask("check", (shown.Item, shown.At))).Answer!;
        Assert.Equal("not_showing", Assert.Single(check["each"]!.AsArray())!.GetValue<string>());
    });

    [Fact]
    public void A_card_closes_when_a_merged_change_from_the_phone_answers_it() => Ui.Run(ui =>
    {
        var presence = new PcPresence(new FakeIdle(), watchLock: false);
        var sync = Paired(ui, presence);
        var at = DateTime.Now.AddMinutes(5);
        ui.Database.CompleteCapture(ui.Database.AddCapture("Made up errand"),
            [new SortedItem(ItemKind.Task, "Made up errand", DateOnly.FromDateTime(at), null, Reminders: [new PlannedReminder(at, null)])]);
        var due = Assert.Single(ui.Database.GetDueReminders(at.AddMinutes(1)));
        var cards = new OpenReminderCards(ui.Database, presence, () => sync.IsOn, () => sync.HasPhone);
        var window = new ReminderWindow(due, "Done", 10, () => { }, () => { });
        cards.Track(window, due);
        window.Show();
        var uid = ui.Database.ItemUid(due.Item.Id)!;
        var key = new RingReminder(uid, due.RemindAt!);
        Assert.Equal(ReminderState.Showing, presence.StateOf(key));

        // A merge that only clears the reminder, as the phone does when it asks this PC to show it, leaves it up.
        Merge(sync, uid, record => record.Groups["schedule"].Value["reminders"] = new JsonArray());
        Assert.Equal(0, cards.CloseAnswered());
        Assert.True(window.IsVisible);

        // Done on the phone closes it, as answered.
        Merge(sync, uid, record => record.Groups["close"].Value["done"] = true);
        Assert.Equal(1, cards.CloseAnswered());
        ui.Pump();
        Assert.False(window.IsVisible);
        Assert.True(window.Answered);
        Assert.Equal(0, cards.Count);
        Assert.Equal(ReminderState.Answered, presence.StateOf(key));
    });

    [Fact]
    public void A_better_reply_closes_the_card_about_the_first_and_an_unanswered_reminder_keeps_its_own() => Ui.Run(ui =>
    {
        var now = DateTime.Now;
        ui.Database.AddWaitingByHand("Sam", "the extension", DateOnly.FromDateTime(now).AddDays(5), null, now.AddDays(-1));
        ui.Database.NoticeReply("sam.reed@shop.example", "Sam Reed", "Our sale", now.AddHours(-2));
        var first = Assert.Single(ui.Database.GetDueReminders(now));
        var cards = new OpenReminderCards(ui.Database, null, () => false, () => false);
        var window = new ReminderWindow(first, "Done", 10, () => { }, () => { });
        cards.Track(window, first);
        window.Show();

        // Still due itself, so nothing takes its place.
        Assert.Equal(0, cards.MakeWayFor(first, now));
        Assert.True(window.IsVisible);

        ui.Database.NoticeReply("sam.lee@school.example", "Sam Lee", "Re: Extension", now.AddHours(-1));
        var better = Assert.Single(ui.Database.GetDueReminders(now));
        Assert.NotEqual(first.Id, better.Id);
        Assert.Equal(1, cards.MakeWayFor(better, now));
        ui.Pump();
        Assert.False(window.IsVisible);
        Assert.True(window.Answered);
    });

    [Fact]
    public void Not_now_on_the_phone_closes_the_card_too() => Ui.Run(ui =>
    {
        var sync = Paired(ui);
        var at = DateTime.Now.AddMinutes(5);
        ui.Database.CompleteCapture(ui.Database.AddCapture("Made up call"),
            [new SortedItem(ItemKind.Task, "Made up call", DateOnly.FromDateTime(at), null, Reminders: [new PlannedReminder(at, null)])]);
        var due = Assert.Single(ui.Database.GetDueReminders(at.AddMinutes(1)));
        var cards = new OpenReminderCards(ui.Database, null, () => sync.IsOn, () => sync.HasPhone);
        var window = new ReminderWindow(due, "Done", 10, () => { }, () => { });
        cards.Track(window, due);
        window.Show();

        var later = at.AddMinutes(10).ToString("yyyy-MM-ddTHH:mm:ss");
        Merge(sync, ui.Database.ItemUid(due.Item.Id)!, record => record.Groups["schedule"].Value["reminders"] = new JsonArray(new JsonObject { ["at"] = later, ["message"] = null, ["follow_up"] = false }));
        Assert.Equal(1, cards.CloseAnswered());
        ui.Pump();
        Assert.False(window.IsVisible);
    });

    private static StoredItem Dose(UiTest ui, string title, DateOnly day, int hour, int minute)
    {
        ui.Database.CompleteCapture(ui.Database.AddCapture(title),
            [new SortedItem(ItemKind.Reminder, title, day, null, new TimeOnly(hour, minute), Recurs: new Recurrence(RecurrenceUnit.Day), Dose: true)]);
        return ui.Database.GetOpenItems().Single(item => item.Title == title);
    }

    /// <summary>The item's record as a phone that hasn't synced since still has it, on <paramref name="day"/>.</summary>
    private static JsonObject PhonesRecord(PcSync sync, string uid, DateOnly day)
    {
        var store = sync.Store!;
        var record = SyncJson.ToJson(store.ReadFeed("someone else", new SyncCursor(store.Epoch, 0), 500, 1 << 20).Records.Last(record => record.Table == "items" && record.Uid == uid));
        record["g"]!["schedule"]!["v"]!["due_date"] = day.ToString("yyyy-MM-dd");
        return record;
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void A_ring_about_a_dose_already_taken_here_puts_no_card_up_and_the_check_hears_answered(bool phoneSendsTheDay) => Ui.Run(ui =>
    {
        var presence = new PcPresence(new FakeIdle(), watchLock: false);
        var sync = Paired(ui, presence);
        var cards = new OpenReminderCards(ui.Database, presence, () => sync.IsOn, () => sync.HasPhone);
        var shown = new List<DueReminder>();
        presence.ShowCards = requests => shown.AddRange(requests.Select(cards.ForRing).OfType<DueReminder>());
        var today = DateOnly.FromDateTime(DateTime.Now);
        var taken = Dose(ui, "Made up morning pill", today, 8, 0);
        var open = Dose(ui, "Made up vitamin", today, 8, 0);
        ui.Database.TakeDose(taken, today.ToDateTime(new TimeOnly(7, 50)));
        var at = today.ToString("yyyy-MM-dd") + "T08:00:00";
        var (takenUid, openUid) = (ui.Database.ItemUid(taken.Id)!, ui.Database.ItemUid(open.Id)!);

        // The phone hasn't heard of the Took it, so both alarms ring this PC. A phone from before the day was sent
        // says neither it nor the follow-up mark, and its records still have both doses on today.
        JsonObject Rung(string uid)
        {
            var reminder = new JsonObject { ["item"] = uid, ["at"] = at, ["record"] = PhonesRecord(sync, uid, today) };
            if (phoneSendsTheDay)
            {
                reminder["day"] = today.ToString("yyyy-MM-dd");
                reminder["follow_up"] = false;
            }

            return reminder;
        }

        var rang = LogIn(sync).Handle(new JsonObject { ["type"] = "ring", ["reminders"] = new JsonArray(Rung(takenUid), Rung(openUid)) }).Answer!;

        Assert.Equal("pc", rang["answer"]!.GetValue<string>());
        var card = Assert.Single(shown);
        Assert.Equal(open.Id, card.Item.Id);
        Assert.Equal(today, card.DoseDay);
        var check = LogIn(sync).Handle(Ask("check", (takenUid, at), (openUid, at))).Answer!;
        Assert.Equal(["answered", "showing"], check["each"]!.AsArray().Select(word => word!.GetValue<string>()));

        // Tomorrow's is where it was, and nothing more is marked.
        Assert.Equal(today.AddDays(1), ui.Database.GetOpenItems().Single(item => item.Id == taken.Id).DueDate);
        Assert.Equal([today], ui.Database.GetDoses().Single(dose => dose.Item.Id == taken.Id).Taken.Select(mark => mark.DueOn));
    });

    [Fact]
    public void A_dose_card_closes_once_a_sync_brings_its_days_answer_and_not_for_going_past_at_midnight() => Ui.Run(ui =>
    {
        var presence = new PcPresence(new FakeIdle(), watchLock: false);
        var sync = Paired(ui, presence);
        var cards = new OpenReminderCards(ui.Database, presence, () => sync.IsOn, () => sync.HasPhone);
        var today = DateOnly.FromDateTime(DateTime.Now);
        var yesterday = today.AddDays(-1);
        var dose = Dose(ui, "Made up night pill", yesterday, 23, 50);
        ui.Database.MoveOnPastDoses(today.ToDateTime(TimeOnly.MinValue));
        var uid = ui.Database.ItemUid(dose.Id)!;
        var at = yesterday.ToString("yyyy-MM-dd") + "T23:50:00";

        // The phone's late ring for last night's, which nobody answered.
        var due = cards.ForRing(new RingRequest(uid, at, null, yesterday, false))!;
        Assert.Equal(yesterday, due.DoseDay);
        var window = new ReminderWindow(due, "Took it", 10, () => { }, () => { });
        cards.Track(window, due);
        window.Show();
        Assert.Equal(0, cards.CloseAnswered());
        Assert.True(window.IsVisible);

        // Took it for last night on the phone, as its sync writes it: the time kept, and the reminders as they were.
        ui.Database.AnswerDose(dose.Id, yesterday, DoseAnswer.Took, today.ToDateTime(new TimeOnly(0, 10)));
        Assert.Equal(1, cards.CloseAnswered());
        ui.Pump();
        Assert.False(window.IsVisible);
        Assert.Equal(ReminderState.Answered, presence.StateOf(new RingReminder(uid, at)));

        // Rung about again, it stays down.
        Assert.Null(cards.ForRing(new RingRequest(uid, at, null, yesterday, false)));
        Assert.Equal(ReminderState.Answered, presence.StateOf(new RingReminder(uid, at)));
    });

    [Fact]
    public void With_a_phone_paired_a_card_is_quiet_while_nobody_is_here() => Ui.Run(ui =>
    {
        var idle = new FakeIdle { Idle = TimeSpan.FromMinutes(10) };
        var presence = new PcPresence(idle, watchLock: false);
        var hasPhone = false;
        var cards = new OpenReminderCards(ui.Database, presence, () => true, () => hasPhone);

        Assert.True(cards.SoundAllowed);
        hasPhone = true;
        Assert.False(cards.SoundAllowed);
        idle.Idle = TimeSpan.FromSeconds(30);
        Assert.True(cards.SoundAllowed);
        presence.Locked = true;
        Assert.False(cards.SoundAllowed);
    });

    [Fact]
    public void A_trial_run_never_listens_or_advertises_even_when_paired() => Ui.Run(ui =>
    {
        var advertiser = new SilentAdvertiser();
        var sync = Sync(ui, listens: false, advertiser: advertiser);
        sync.TurnOn("Made up desk", new BedtimeSettings());
        var session = PairPhone(sync, sync.BeginPairing());
        session.End();
        sync.NewTypedCode();
        Assert.False(sync.IsListening);
        Assert.Null(advertiser.Current);

        // Opened again, as at the next start, with a phone paired.
        var again = Sync(ui, listens: false, advertiser: advertiser);
        again.OpenIfOn();
        Assert.True(again.HasPhone);
        Assert.False(again.IsListening);
        Assert.Null(advertiser.Current);
        Assert.False(TrialRun.From(_folder, name => name == TrialRun.TrialVariable ? "1" : null).Listens);
        Assert.True(TrialRun.Off.Listens);
    });

    [Fact]
    public void A_paired_pc_listens_and_advertises_its_group_and_a_live_typed_code() => Ui.Run(ui =>
    {
        var advertiser = new SilentAdvertiser();
        var first = Sync(ui, listens: false);
        first.TurnOn("Made up desk", new BedtimeSettings());
        PairPhone(first, first.BeginPairing()).End();

        var sync = Sync(ui, listens: true, advertiser: advertiser);
        sync.OpenIfOn();
        try
        {
            Assert.True(sync.IsListening);
            var advert = advertiser.Current!;
            Assert.Equal($"Waypoint {sync.Service!.Identity.Device[..4]}", advert.Instance);
            Assert.Equal(sync.Service.Port, advert.Port);
            Assert.Equal(["v=1", $"g={SyncCrypto.GroupHash(Base64Url.Decode(sync.Service.Identity.Group))}"], advert.Text.Select(pair => $"{pair.Key}={pair.Value}"));

            sync.BeginPairing();
            sync.NewTypedCode();
            Assert.Contains(advertiser.Current!.Text, pair => pair.Key == "t");

            Wait(ui, sync.EndPairingAsync());
            Assert.DoesNotContain(advertiser.Current!.Text, pair => pair.Key == "t");
            Assert.True(sync.IsListening);
        }
        finally
        {
            Wait(ui, sync.StopAsync());
        }

        Assert.Null(advertiser.Current);
    });

    [Fact]
    public void A_pc_that_moves_to_another_network_tells_its_phones_its_new_address() => Ui.Run(ui =>
    {
        var advertiser = new SilentAdvertiser();
        var first = Sync(ui, listens: false);
        first.TurnOn("Made up desk", new BedtimeSettings());
        PairPhone(first, first.BeginPairing()).End();

        IReadOnlyList<string> addresses = ["10.0.0.7"];
        var sync = Sync(ui, listens: true, advertiser: advertiser);
        sync.Addresses = () => addresses;
        sync.OpenIfOn();
        try
        {
            Assert.Equal(["10.0.0.7"], sync.Service!.Identity.Self!.Addresses);
            Assert.Equal("10.0.0.7", advertiser.Current!.Address);
            var version = sync.Service.Identity.Members.Version;

            // On the way there's no network at all, and nothing is thrown away for that.
            addresses = [];
            sync.AddressesChanged();
            Assert.Equal(["10.0.0.7"], sync.Service.Identity.Self!.Addresses);

            addresses = ["192.168.4.20", "100.101.102.103"];
            sync.AddressesChanged();
            Assert.Equal(addresses, sync.Service.Identity.Self!.Addresses);
            Assert.Equal("192.168.4.20", advertiser.Current!.Address);
            // Phones take a member list only when it's newer than theirs.
            Assert.True(sync.Service.Identity.Members.Version > version);

            // A code shown after another move has the address of that moment, however soon.
            addresses = ["192.168.8.8"];
            var invite = PairInvite.Parse(sync.BeginPairing(), DateTimeOffset.UtcNow.ToUnixTimeSeconds()).Invite!;
            Assert.Equal(addresses, invite.Addresses);
        }
        finally
        {
            Wait(ui, sync.DisposeAsync().AsTask());
        }
    });

    [Fact]
    public void The_real_firewall_check_reads_without_changing_anything()
    {
        // Reading rules needs no administrator; a program with no rules at all is never called blocked.
        Assert.True(Enum.IsDefined(WindowsFirewallCheck.ForThisApp().Check()));
        Assert.NotEqual(FirewallFinding.Blocked, new WindowsFirewallCheck("made-up-nothing.exe").Check());
    }

    /// <summary>The phone's version of an item: its record here, changed, stamped a moment later by the phone.</summary>
    private static void Merge(PcSync sync, string uid, Action<SyncRecord> change)
    {
        var store = sync.Store!;
        var page = store.ReadFeed("someone else", new SyncCursor(store.Epoch, 0), 500, 1 << 20);
        var mine = page.Records.Last(record => record.Table == "items" && record.Uid == uid);
        var json = SyncJson.ToJson(mine);
        var record = SyncJson.FromJson(json);
        change(record);
        var stamp = $"{DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + 1000:D13}-0000-{PhoneId[..8]}";
        var groups = record.Groups.ToDictionary(group => group.Key, group => group.Value with { Stamp = stamp });
        store.Stage(PhoneId, [record with { Groups = groups }]);
        var merged = store.MergeStaged(PhoneId, new SyncCursor(PhoneEpoch, 1), DateTimeOffset.UtcNow);
        Assert.Null(merged.Refused);
    }

    [Fact]
    public void Turning_sync_on_while_the_settings_file_cant_be_read_stores_no_defaults_as_bedtime() => Ui.Run(ui =>
    {
        var sync = new PcSync(_folder, ui.Database, false, new PcPresence(new FakeIdle(), watchLock: false), new SilentAdvertiser(), Post(),
            keys: () => new SyncKeyFile(Path.Combine(_folder, SyncKeyFile.FileName), null))
        {
            SettingsCouldNotBeRead = true,
        };

        sync.TurnOn("Made up desk", new BedtimeSettings());
        Assert.Null(ui.Database.GetBedtimeChoices().SleepHours);

        // The next start that can read the file makes the copy, with sync already on.
        Waypoint.Core.Sync.SyncSettingsCopy.CopyIfWaiting(ui.Database, new BedtimeSettings(SleepHours: 7.5));
        Assert.Equal(7.5, ui.Database.GetBedtimeChoices().SleepHours);
        Wait(ui, sync.StopAsync());
    });
}
